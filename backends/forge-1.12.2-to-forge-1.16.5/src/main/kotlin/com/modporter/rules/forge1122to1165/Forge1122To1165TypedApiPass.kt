package com.modporter.rules.forge1122to1165

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Whole-project typed AST pass for `--sdk-lock` Forge 1.12.2 -> 1.16.5 migrations.
 * Uses JavaParser + JdkClassFileTypeSolver + paired Forge 1.12.2/1.16.5 SDK bytecode indices
 * (zero reflection, zero mod-specific hardcodes).
 */
internal class Forge1122To1165TypedApiPass(
    private val sdkContext: Forge1122SdkContext? = null,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 to 1.16.5 typed API migration"
    override val order = 30
    override val migratesBuildRoot = false
    override val registeredRuleIds = setOf(
        RULE_TYPE_RENAMES,
        RULE_MEMBER_RENAMES,
        RULE_SUBSYSTEM_CONTRACTS,
    )

    companion object {
        const val RULE_TYPE_RENAMES = "forge1122-1165.typed-api-types"
        const val RULE_MEMBER_RENAMES = "forge1122-1165.typed-api-members"
        const val RULE_SUBSYSTEM_CONTRACTS = "forge1122-1165.typed-api-subsystems"
    }

    override fun isApplicable(projectDir: Path): Boolean = Forge1122ProjectMetadata.javaFiles(projectDir).isNotEmpty()
    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, apply: Boolean): PassResult {
        val modDir = projectDir.toAbsolutePath().normalize()
        val metadata = Forge1122ProjectMetadata.inspect(modDir, modDir)
        sdkContext?.bindProject(modDir, metadata)
        val sourceRoots = Forge1122ProjectMetadata.sourceRoots(modDir)
        val solver = sdkContext?.createSourceSolver(sourceRoots)
        val config = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        if (solver != null) config.setSymbolResolver(JavaSymbolSolver(solver))
        StaticJavaParser.setConfiguration(config)

        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        val files = Forge1122ProjectMetadata.javaFiles(modDir)
        val parsedUnitsWithNorm = files.map { f ->
            val (before, normalizedEncoding) = Forge1122ProjectMetadata.readJavaTextNormalized(f)
            Triple(f, before, StaticJavaParser.parse(before)) to normalizedEncoding
        }
        val normalizedEncodingByFile = parsedUnitsWithNorm.associate { (triple, norm) -> triple.first to norm }
        val parsedUnits = parsedUnitsWithNorm.map { it.first }
        val parsedUnitsList = parsedUnits.map { (f, _, cu) -> f to cu }
        val projectStringConstants = collectProjectStringConstants(parsedUnits.map { it.third })
        var needsSafeResourceLocations = false
        var needsDistCompat = false
        var needsWorldCompat = false
        val configCollected = Forge1122ConfigAndLegacyFmlRewriter.scanProject(
            parsedUnitsList,
            metadata,
        )
        val registryCollected = Forge1122RegistryWiringRewriter.scanProject(
            parsedUnitsList,
            metadata,
            sdkContext,
        )
        val networkCollected = Forge1122NetworkGuiConfigCommandRewriter.scanProject(parsedUnitsList)
        val clientResourceMethods = parsedUnits.flatMap { (_, text, unit) ->
            if ("IResourceManager" !in text || "ResourceReloadListener" !in text) emptyList() else
                unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).flatMap { cls ->
                    if (cls.implementedTypes.none { it.nameAsString in setOf("ISelectiveResourceReloadListener", "IResourceManagerReloadListener") })
                        emptyList() else cls.methods.filter { m ->
                            m.isStatic && m.type.isVoidType && m.parameters.size == 1 &&
                                Forge1122BlockAndItemRewriter.resolveTypeFqn(unit, m.getParameter(0).type) in setOf(
                                    "net.minecraft.client.resources.IResourceManager", "net.minecraft.resources.IResourceManager") &&
                                m.findAll(MethodCallExpr::class.java).any { c ->
                                    c.nameAsString == "getResource" && c.scope.orElse(null)?.toString() == m.getParameter(0).nameAsString
                                }
                        }.map { unit.packageDeclaration.get().nameAsString + "." + cls.nameAsString + "." + it.nameAsString }
                }
        }.toSet()
        val dimensionCalls = Forge1122Dimensions.registrations(parsedUnitsList)
        val dynamicDimensions = dimensionCalls.isNotEmpty()
        if (dynamicDimensions && listOf("ModporterLegacyLoader", "ModporterLegacyWorldCompat").any {
                sdkContext?.isProvidedByCatalog(it) == true
            }) return PassResult(name, emptyList(), listOf("Dimension registration requires project-owned loader and world bridges"))
        val modelFluidCollected = Forge1122LegacyModelAndFluidRewriter.scanProject(parsedUnitsList, sdkContext).let {
            if (dynamicDimensions) it.copy(needsWorldRecipeBridge = true) else it
        }
        val lwjglCollected = Forge1122LegacyLwjglRewriter.scanProject(parsedUnitsList).let {
            if (modelFluidCollected.hasLwjglBridge) it.copy(needsLwjglBridge = true) else it
        }
        var needsItemGroupAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(MethodCallExpr::class.java).any { it.nameAsString == "setCreativeTab" } ||
                cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any { it.identifier == "setCreativeTab" }
        }
        val needsMaxStackSizeAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "setMaxStackSize" && it.arguments.size == 1 &&
                    it.scope.isPresent && it.scope.get() !is com.github.javaparser.ast.expr.ThisExpr
            }
        }
        val needsMaxDamageAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "setMaxDamage" && it.arguments.size == 1 && (
                    (it.scope.isPresent && it.scope.get() !is com.github.javaparser.ast.expr.ThisExpr) ||
                        it.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).isPresent ||
                        it.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.ExpressionStmt ||
                        (it.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt)?.parentNode?.orElse(null) !is com.github.javaparser.ast.stmt.BlockStmt ||
                        ((it.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt)?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt)?.parentNode?.orElse(null) !is com.github.javaparser.ast.body.ConstructorDeclaration
                    )
            }
        }
        val needsFramebufferTexAt = parsedUnits.any { (_, before, cu) ->
            "framebufferTexture" in before || "framebufferTexture" in cu.toString()
        }
        val needsWorkbenchCraftMatrixAt = parsedUnits.any { (_, before, cu) ->
            "craftMatrix" in before || "craftMatrix" in cu.toString()
        }
        val needsProfilerAt = modelFluidCollected.needsProfilerBridge
        val needsFireInfoAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "setFireInfo" && it.arguments.size == 3
            }
        }
        val needsContainerListenersAt = parsedUnits.any { (_, _, cu) ->
            val importsListener = cu.imports.any { it.nameAsString.endsWith(".IContainerListener") || it.nameAsString.endsWith(".ICrafting") }
            cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { c ->
                val hasOwnListenersField = c.fields.any { f -> f.variables.any { v -> v.nameAsString == "listeners" } }
                val extendsContainerLike = c.extendedTypes.any {
                    val n = it.nameAsString
                    n in setOf("Container", "net.minecraft.inventory.Container", "net.minecraft.inventory.container.Container") ||
                        n.startsWith("Container") || n.endsWith("Container")
                }
                !hasOwnListenersField && (extendsContainerLike || importsListener) && "listeners" in c.toString()
            }
        }
        val needsTextureHistoryAt = parsedUnits.any { (_, before, _) ->
            "blurLast" in before || "mipmapLast" in before
        }
        var needsIsterAt = modelFluidCollected.needsModelBridge || parsedUnits.any { (_, _, cu) ->
            cu.findAll(MethodCallExpr::class.java).any { it.nameAsString == "setTileEntityItemStackRenderer" && it.arguments.size == 1 }
        }
        val needsModelChickenAt = parsedUnits.any { (_, _, cu) ->
            cu.imports.any { it.nameAsString in setOf("net.minecraft.client.model.ModelChicken", "net.minecraft.client.renderer.entity.model.ChickenModel") }
        }
        val needsQuadrupedModelAt = parsedUnits.any { (_, _, cu) ->
            cu.imports.any {
                it.nameAsString in setOf(
                    "net.minecraft.client.model.ModelQuadruped",
                    "net.minecraft.client.renderer.entity.model.QuadrupedModel",
                    "net.minecraft.client.model.ModelSheep1",
                    "net.minecraft.client.model.ModelSheep2",
                    "net.minecraft.client.renderer.entity.model.SheepModel",
                    "net.minecraft.client.renderer.entity.model.SheepWoolModel",
                    "net.minecraft.client.model.ModelCow",
                    "net.minecraft.client.renderer.entity.model.CowModel",
                    "net.minecraft.client.model.ModelPig",
                    "net.minecraft.client.renderer.entity.model.PigModel",
                    "net.minecraft.client.model.ModelPolarBear",
                    "net.minecraft.client.renderer.entity.model.PolarBearModel",
                )
            } || cu.findAll(FieldAccessExpr::class.java).any { it.nameAsString in setOf("head", "body", "leg1", "leg2", "leg3", "leg4") }
        }
        val needsScreenButtonsAt = parsedUnits.any { (_, before, _) -> "buttonList" in before } &&
            parsedUnits.any { (_, before, _) -> Regex("""\bbuttons\b""").containsMatchIn(before) }
        val needsModelRendererAt = parsedUnits.any { (_, before, _) ->
            ".cubeList" in before || ".childModels" in before || "textureWidth" in before || "textureHeight" in before || "ModelBox" in before
        }
        val needsEntityRandAt = parsedUnits.any { (_, before, _) ->
            ".rand" in before || "this.rand" in before || "super.rand" in before || Regex("""\brand\b""").containsMatchIn(before)
        }
        val needsCaughtEntityAt = parsedUnits.any { (_, before, _) -> "caughtEntity" in before }
        val needsCraftResultAt = parsedUnits.any { (_, before, _) -> "craftResult" in before }
        val needsContainerScreenContainerAt = parsedUnits.any { (_, before, _) ->
            "this.inventorySlots" in before || "inventorySlots =" in before || "this.container =" in before
        }
        val needsSlipperinessAt = parsedUnits.any { (_, before, _) -> "slipperiness" in before }
        val needsMouseHelperAt = parsedUnits.any { (_, before, _) -> "mouseHelper" in before || "inGameHasFocus" in before }
        val needsLidAngleAt = parsedUnits.any { (_, before, _) -> "lidAngle" in before || "prevLidAngle" in before }
        val needsSignTextAt = parsedUnits.any { (_, before, _) -> "signText" in before }
        val needsTeRenderersAt = parsedUnits.any { (_, before, _) -> "TileEntityRendererDispatcher" in before && ".renderers" in before }
        val needsArrowInGroundAt = parsedUnits.any { (_, before, _) -> "inGround" in before }
        val needsAtlasSpritesAt = parsedUnits.any { (_, before, _) -> "mapRegisteredSprites" in before }
        val needsScreenMcAt = parsedUnits.any { (_, before, _) -> ".mc" in before }
        val needsMeleeCooldownAt = parsedUnits.any { (_, before, _) -> "attackTick" in before }
        var needsBiomeAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { c ->
                !c.isInterface && c.extendedTypes.any { ext ->
                    ext.nameAsString in setOf("Biome", "LegacyBiome") ||
                        ext.nameWithScope in setOf("net.minecraft.world.biome.Biome")
                }
            }
        }
        val needsFlameParticleAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { c ->
                !c.isInterface && c.extendedTypes.any { ext ->
                    ext.nameAsString in setOf("ParticleFlame", "FlameParticle")
                }
            }
        }

        val projectEntityFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            Forge1122EntityAndRenderRewriter.knownEntityBaseClasses,
            "net.minecraft.entity.Entity",
            sdkContext,
        )
        val projectSoundFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.audio.MovingSound",
                "net.minecraft.client.audio.TickableSound",
                "net.minecraft.client.audio.PositionedSound",
                "net.minecraft.client.audio.LocatableSound",
            ),
            "net.minecraft.client.audio.LocatableSound",
            sdkContext,
        )
        val projectPartEntityFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.entity.MultiPartEntityPart",
                "ModporterLegacyWorldCompat.MultiPartEntityPart",
                "net.minecraftforge.entity.PartEntity",
            ),
            "net.minecraft.entity.MultiPartEntityPart",
            sdkContext,
        )
        val projectEntitySupers = LinkedHashMap<String, String>()
        val projectAttrEntityFqns = run {
            val seeds = LinkedHashSet<String>()
            for ((_, _, cu) in parsedUnits) {
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                for (c in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    if (c.isInterface) continue
                    val fqn = if (pkg.isEmpty()) c.nameAsString else "$pkg.${c.nameAsString}"
                    if (fqn !in projectEntityFqns) continue
                    c.extendedTypes.firstOrNull()?.let { projectEntitySupers[fqn] = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
                    if (c.methods.any { it.nameAsString == "applyEntityAttributes" || it.nameAsString == "createAttributes" }) {
                        seeds += fqn
                    }
                }
            }
            var changedAttr = true
            while (changedAttr) {
                changedAttr = false
                for ((fqn, sup) in projectEntitySupers) {
                    if (fqn !in seeds && sup in seeds) {
                        seeds += fqn
                        changedAttr = true
                    }
                }
            }
            seeds
        }
        val projectMobEntityFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            Forge1122EntityAndRenderRewriter.knownMobBaseClasses,
            "net.minecraft.entity.MobEntity",
            sdkContext,
        ) + collectProjectSubtypes(
            parsedUnits.map { it.third },
            Forge1122EntityAndRenderRewriter.knownMobBaseClasses,
            "net.minecraft.entity.EntityLiving",
            sdkContext,
        )
        val projectInitialSpawnEntityFqns = run {
            val seeds = LinkedHashSet<String>()
            for ((_, _, cu) in parsedUnits) {
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                for (c in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    if (c.isInterface) continue
                    val fqn = if (pkg.isEmpty()) c.nameAsString else "$pkg.${c.nameAsString}"
                    if (fqn !in projectEntityFqns || fqn !in projectMobEntityFqns) continue
                    val hasInitialSpawn = c.methods.any { m ->
                        !m.isStatic && !m.isPrivate &&
                            m.nameAsString == "onInitialSpawn" &&
                            m.parameters.size in setOf(2, 5)
                    }
                    if (hasInitialSpawn) seeds += fqn
                }
            }
            var changedInit = true
            while (changedInit) {
                changedInit = false
                for ((fqn, sup) in projectEntitySupers) {
                    if (fqn in projectEntityFqns && fqn !in seeds && sup in seeds) {
                        seeds += fqn
                        changedInit = true
                    }
                }
            }
            seeds
        }
        val projectGlResourceClasses = run {
            val clientPkgSegments = setOf(
                "client", "render", "renderer", "renderers", "gui",
                "shader", "shaders", "model", "models", "particle", "particles",
            )
            val commonGameSuperNames = setOf(
                "Block", "Item", "Entity", "LivingEntity", "MobEntity",
                "TileEntity", "Effect", "Potion", "Biome", "LegacyBiome", "Container",
            )
            val names = LinkedHashSet<String>()
            for ((_, _, cu) in parsedUnits) {
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val pkgIsClient = pkg.split('.').any { it.lowercase() in clientPkgSegments }
                for (c in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    if (c.isInterface) continue
                    val fqn = if (pkg.isEmpty()) c.nameAsString else "$pkg.${c.nameAsString}"
                    if (fqn in projectEntityFqns || c.extendedTypes.any { it.nameAsString.substringAfterLast('.') in commonGameSuperNames }) {
                        continue
                    }
                    val cIsClient = pkgIsClient ||
                        c.annotations.any { it.nameAsString in setOf("OnlyIn", "SideOnly") } ||
                        c.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                            .map { anc -> anc.annotations.any { it.nameAsString in setOf("OnlyIn", "SideOnly") } }
                            .orElse(false)
                    val hasActualGlAlloc = c.findAll(MethodCallExpr::class.java).any { call ->
                        if (call.nameAsString !in Forge1122EntityAndRenderRewriter.glResourceMethodNames) return@any false
                        if (call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) != c) return@any false
                        if (!cIsClient) {
                            val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                            if (encMethod != null && encMethod.annotations.any { it.nameAsString in setOf("OnlyIn", "SideOnly") }) {
                                return@any false
                            }
                        }
                        true
                    }
                    if (hasActualGlAlloc) names += c.nameAsString
                }
            }
            names
        }
        val projectModelFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.model.ModelBase",
                "net.minecraft.client.renderer.entity.model.EntityModel",
                "net.minecraft.client.model.ModelBiped",
                "net.minecraft.client.renderer.entity.model.BipedModel",
                "net.minecraft.client.model.ModelQuadruped",
                "net.minecraft.client.renderer.entity.model.QuadrupedModel",
                "net.minecraft.client.model.ModelPlayer",
                "net.minecraft.client.renderer.entity.model.PlayerModel",
                "net.minecraft.client.model.ModelChicken",
                "net.minecraft.client.renderer.entity.model.ChickenModel",
            ),
            "net.minecraft.client.model.ModelBase",
            sdkContext,
        )
        val projectModelRendererFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.model.ModelRenderer",
                "net.minecraft.client.renderer.model.ModelRenderer",
                "ModelRenderer",
            ),
            "net.minecraft.client.model.ModelRenderer",
            sdkContext,
        )
        val projectBipedModelFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.model.ModelBiped",
                "net.minecraft.client.renderer.entity.model.BipedModel",
                "net.minecraft.client.model.ModelPlayer",
                "net.minecraft.client.renderer.entity.model.PlayerModel",
            ),
            "net.minecraft.client.model.ModelBiped",
            sdkContext,
        )
        val projectQuadrupedModelFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.model.ModelQuadruped",
                "net.minecraft.client.renderer.entity.model.QuadrupedModel",
                "net.minecraft.client.model.ModelSheep1",
                "net.minecraft.client.model.ModelSheep2",
                "net.minecraft.client.renderer.entity.model.SheepModel",
                "net.minecraft.client.renderer.entity.model.SheepWoolModel",
                "net.minecraft.client.model.ModelCow",
                "net.minecraft.client.renderer.entity.model.CowModel",
                "net.minecraft.client.model.ModelPig",
                "net.minecraft.client.renderer.entity.model.PigModel",
                "net.minecraft.client.model.ModelPolarBear",
                "net.minecraft.client.renderer.entity.model.PolarBearModel",
            ),
            "net.minecraft.client.model.ModelQuadruped",
            sdkContext,
        )
        val projectGoalFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.entity.ai.EntityAIBase",
                "net.minecraft.entity.ai.goal.Goal",
                "net.minecraft.entity.ai.EntityAITarget",
                "net.minecraft.entity.ai.goal.TargetGoal",
                "net.minecraft.entity.ai.EntityAINearestAttackableTarget",
                "net.minecraft.entity.ai.goal.NearestAttackableTargetGoal",
                "net.minecraft.entity.ai.EntityAIWander",
                "net.minecraft.entity.ai.goal.RandomWalkingGoal",
                "net.minecraft.entity.ai.goal.RandomSwimmingGoal",
                "net.minecraft.entity.ai.EntityAIHurtByTarget",
                "net.minecraft.entity.ai.goal.HurtByTargetGoal",
                "net.minecraft.entity.ai.EntityAIOwnerHurtByTarget",
                "net.minecraft.entity.ai.goal.OwnerHurtByTargetGoal",
                "net.minecraft.entity.ai.EntityAIOwnerHurtTarget",
                "net.minecraft.entity.ai.goal.OwnerHurtTargetGoal",
                "net.minecraft.entity.ai.EntityAIFollowOwner",
                "net.minecraft.entity.ai.goal.FollowOwnerGoal",
                "net.minecraft.entity.ai.EntityAIAttackMelee",
                "net.minecraft.entity.ai.goal.MeleeAttackGoal",
                "net.minecraft.entity.ai.EntityAINearestAttackableTarget",
                "net.minecraft.entity.ai.goal.NearestAttackableTargetGoal",
            ),
            "net.minecraft.entity.ai.EntityAIBase",
            sdkContext,
        )
        val projectEffectFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.potion.Potion", "net.minecraft.potion.Effect"),
            "net.minecraft.potion.Potion",
            sdkContext,
        )
        val projectPathNavigatorFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.pathfinding.PathNavigate",
                "net.minecraft.pathfinding.PathNavigator",
                "net.minecraft.pathfinding.PathNavigateGround",
                "net.minecraft.pathfinding.GroundPathNavigator",
            ),
            "net.minecraft.pathfinding.PathNavigate",
            sdkContext,
        )
        val projectNodeProcessorFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.pathfinding.NodeProcessor",
                "net.minecraft.pathfinding.WalkNodeProcessor",
                "net.minecraft.pathfinding.FlyNodeProcessor",
                "net.minecraft.pathfinding.SwimNodeProcessor",
            ),
            "net.minecraft.pathfinding.NodeProcessor",
            sdkContext,
        )
        val projectMoveControllerFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.entity.ai.EntityMoveHelper", "net.minecraft.entity.ai.controller.MovementController"),
            "net.minecraft.entity.ai.EntityMoveHelper",
            sdkContext,
        )
        val projectTargetGoalFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.entity.ai.EntityAITarget",
                "net.minecraft.entity.ai.goal.TargetGoal",
                "net.minecraft.entity.ai.EntityAINearestAttackableTarget",
                "net.minecraft.entity.ai.goal.NearestAttackableTargetGoal",
                "net.minecraft.entity.ai.EntityAIHurtByTarget",
                "net.minecraft.entity.ai.goal.HurtByTargetGoal",
                "net.minecraft.entity.ai.EntityAIOwnerHurtByTarget",
                "net.minecraft.entity.ai.goal.OwnerHurtByTargetGoal",
                "net.minecraft.entity.ai.EntityAIOwnerHurtTarget",
                "net.minecraft.entity.ai.goal.OwnerHurtTargetGoal",
            ),
            "net.minecraft.entity.ai.EntityAITarget",
            sdkContext,
        )
        val projectThrowableFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.entity.projectile.EntityThrowable", "net.minecraft.entity.projectile.ThrowableEntity"),
            "net.minecraft.entity.projectile.EntityThrowable",
            sdkContext,
        )
        val projectUsesDataParam = parsedUnits.any { (_, _, u) ->
            u.imports.any {
                it.nameAsString in setOf(
                    "net.minecraft.network.datasync.DataSerializers",
                    "net.minecraft.network.datasync.DataParameter",
                    "net.minecraft.network.datasync.EntityDataManager",
                )
            }
        }
        val projectGuavaOptionalFiles: Set<Path> = if (!projectUsesDataParam) {
            emptySet()
        } else {
            val allProjectTypeFqns = HashSet<String>()
            val typesByFile = LinkedHashMap<Path, Set<String>>()
            for ((f, _, u) in parsedUnits) {
                val uPkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
                val uTypes = HashSet<String>()
                for (cls in u.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    val fqn = cls.fullyQualifiedName.orElse(if (uPkg.isEmpty()) cls.nameAsString else "$uPkg.${cls.nameAsString}")
                    allProjectTypeFqns += fqn
                    if ("Optional" in cls.toString()) {
                        uTypes += fqn
                    }
                }
                typesByFile[f] = uTypes
            }
            fun importsGuavaOpt(u: CompilationUnit): Boolean = u.imports.any {
                !it.isStatic && !it.isAsterisk && it.nameAsString == "com.google.common.base.Optional"
            }
            fun directlyUsesDataSync(u: CompilationUnit): Boolean {
                val txt = u.toString()
                return u.imports.any {
                    it.nameAsString in setOf(
                        "net.minecraft.network.datasync.DataSerializers",
                        "net.minecraft.network.datasync.DataParameter",
                        "net.minecraft.network.datasync.EntityDataManager",
                    )
                } || "DataSerializers." in txt ||
                    "DataParameter<" in txt ||
                    "dataManager" in txt ||
                    "getDataManager(" in txt
            }
            val guavaKeepingFiles = LinkedHashSet<Path>()
            val guavaKeepingTypeFqns = LinkedHashSet<String>()
            for ((f, _, u) in parsedUnits) {
                if (!importsGuavaOpt(u) || directlyUsesDataSync(u)) continue
                val usesGuavaOnlyApi = u.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString in setOf("transform", "asSet") && it.scope.isPresent
                }
                val callsExternalGuavaOpt = if (usesGuavaOnlyApi) false else (
                    u.findAll(ObjectCreationExpr::class.java).any { oce ->
                        oce.arguments.any { "Optional" in it.toString() } && run {
                            val ctor = runCatching { oce.resolve() }.getOrNull() ?: return@any false
                            val owner = runCatching { ctor.declaringType().qualifiedName }.getOrNull().orEmpty()
                            if (owner.startsWith("net.minecraft.") || owner.startsWith("net.minecraftforge.") || owner in allProjectTypeFqns) return@any false
                            (0 until ctor.numberOfParams).any { idx ->
                                runCatching { ctor.getParam(idx).describeType() }.getOrNull()
                                    ?.startsWith("com.google.common.base.Optional") == true
                            }
                        }
                    } || u.findAll(MethodCallExpr::class.java).any { mc ->
                        val m = runCatching { mc.resolve() }.getOrNull() ?: return@any false
                        val owner = runCatching { m.declaringType().qualifiedName }.getOrNull().orEmpty()
                        if (owner.startsWith("net.minecraft.") || owner.startsWith("net.minecraftforge.") || owner in allProjectTypeFqns) return@any false
                        val retGuava = runCatching { m.returnType.describe() }.getOrNull()
                            ?.startsWith("com.google.common.base.Optional") == true
                        val paramGuava = mc.arguments.any { "Optional" in it.toString() } &&
                            (0 until m.numberOfParams).any { idx ->
                                runCatching { m.getParam(idx).describeType() }.getOrNull()
                                    ?.startsWith("com.google.common.base.Optional") == true
                            }
                        retGuava || paramGuava
                    }
                    )
                if (usesGuavaOnlyApi || callsExternalGuavaOpt) {
                    guavaKeepingFiles.add(f)
                    guavaKeepingTypeFqns += typesByFile[f].orEmpty()
                }
            }
            var changedProp = true
            while (changedProp && guavaKeepingTypeFqns.isNotEmpty()) {
                changedProp = false
                for ((f, _, u) in parsedUnits) {
                    if (f in guavaKeepingFiles || !importsGuavaOpt(u) || directlyUsesDataSync(u)) continue
                    val uPkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
                    val refsGuavaType = u.findAll(ClassOrInterfaceType::class.java).any { cit ->
                        val simple = cit.nameAsString
                        guavaKeepingTypeFqns.any { known ->
                            val knownPkg = known.substringBeforeLast('.', "")
                            val knownSimple = known.substringAfterLast('.')
                            simple == knownSimple && (
                                knownPkg == uPkg ||
                                    cit.nameWithScope == known ||
                                    u.imports.any { imp ->
                                        !imp.isStatic && (imp.nameAsString == known || (imp.isAsterisk && imp.nameAsString == knownPkg))
                                    }
                                )
                        }
                    }
                    if (refsGuavaType) {
                        guavaKeepingFiles.add(f)
                        guavaKeepingTypeFqns += typesByFile[f].orEmpty()
                        changedProp = true
                    }
                }
            }
            guavaKeepingFiles
        }
        val projectUsesIsNonBoss = parsedUnits.any { (_, _, u) ->
            u.findAll(MethodCallExpr::class.java).any { it.nameAsString == "isNonBoss" && it.arguments.isEmpty() }
        }
        val projectTileFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.tileentity.TileEntity",
                "net.minecraft.tileentity.TileEntityLockable",
                "net.minecraft.tileentity.LockableTileEntity",
                "net.minecraft.tileentity.TileEntityLockableLoot",
                "net.minecraft.tileentity.LockableLootTileEntity",
                "net.minecraft.tileentity.TileEntityChest",
                "net.minecraft.tileentity.ChestTileEntity",
                "net.minecraft.tileentity.TileEntityHopper",
                "net.minecraft.tileentity.HopperTileEntity",
                "net.minecraft.tileentity.TileEntityDispenser",
                "net.minecraft.tileentity.DispenserTileEntity",
                "net.minecraft.tileentity.TileEntityFurnace",
                "net.minecraft.tileentity.FurnaceTileEntity",
                "net.minecraft.tileentity.TileEntityBrewingStand",
                "net.minecraft.tileentity.BrewingStandTileEntity",
                "net.minecraft.tileentity.TileEntityEnderChest",
                "net.minecraft.tileentity.EnderChestTileEntity",
                "net.minecraft.tileentity.TileEntityBeacon",
                "net.minecraft.tileentity.BeaconTileEntity",
                "net.minecraft.tileentity.TileEntitySign",
                "net.minecraft.tileentity.SignTileEntity",
                "net.minecraft.tileentity.TileEntityMobSpawner",
                "net.minecraft.tileentity.MobSpawnerTileEntity",
            ),
            "net.minecraft.tileentity.TileEntity",
            sdkContext,
        )
        val projectBlockFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            Forge1122BlockAndItemRewriter.blockBaseClasses,
            "net.minecraft.block.Block",
            sdkContext,
        )
        val projectBedFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.block.BlockBed", "net.minecraft.block.BedBlock"),
            "net.minecraft.block.BlockBed",
            sdkContext,
        )
        val projectStairsFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.block.BlockStairs", "net.minecraft.block.StairsBlock"),
            "net.minecraft.block.BlockStairs",
            sdkContext,
        )
        val projectRotatedPillarFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.block.BlockLog",
                "net.minecraft.block.BlockRotatedPillar",
                "net.minecraft.block.RotatedPillarBlock",
            ),
            "net.minecraft.block.RotatedPillarBlock",
            sdkContext,
        )
        val projectMaterialSubFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.block.material.Material", "net.minecraft.block.material.MaterialLiquid"),
            "net.minecraft.block.material.Material",
            sdkContext,
        )
        val projectArmorItemFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.item.ItemArmor", "net.minecraft.item.ArmorItem"),
            "net.minecraft.item.ArmorItem",
            sdkContext,
        )
        val projectPathFinderFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.pathfinding.PathFinder"),
            "net.minecraft.pathfinding.PathFinder",
            sdkContext,
        )
        val projectOnFoodEatenFqns = linkedSetOf<String>()
        val projectCanBlockStayFqns = linkedSetOf<String>()
        val projectGetActualStateFqns = linkedSetOf<String>()
        val projectCollisionRayTraceFqns = linkedSetOf<String>()
        val projectGetSilkTouchDropFqns = linkedSetOf<String>()
        for ((_, _, u) in parsedUnits) {
            val uPkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
            for (c in u.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                val fqn = c.fullyQualifiedName.orElse(if (uPkg.isEmpty()) c.nameAsString else "$uPkg.${c.nameAsString}")
                for (m in c.methods) {
                    when (m.nameAsString) {
                        "onFoodEaten" -> if (m.parameters.size == 3) projectOnFoodEatenFqns += fqn
                        "canBlockStay" -> if (m.parameters.size == 3) projectCanBlockStayFqns += fqn
                        "getActualState" -> if (m.parameters.size == 3) projectGetActualStateFqns += fqn
                        "collisionRayTrace" -> if (m.parameters.size == 5) projectCollisionRayTraceFqns += fqn
                        "getSilkTouchDrop" -> if (m.parameters.size == 1) projectGetSilkTouchDropFqns += fqn
                    }
                }
            }
        }
        val needsLootTableCtorAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { c ->
                c.extendedTypes.any { it.nameAsString == "LootTable" || it.nameWithScope in setOf("net.minecraft.loot.LootTable", "net.minecraft.world.storage.loot.LootTable") }
            }
        }
        val projectToolItemFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.item.ItemTool",
                "net.minecraft.item.ToolItem",
                "net.minecraft.item.TieredItem",
                "net.minecraft.item.ItemPickaxe",
                "net.minecraft.item.PickaxeItem",
                "net.minecraft.item.ItemAxe",
                "net.minecraft.item.AxeItem",
                "net.minecraft.item.ItemSpade",
                "net.minecraft.item.ShovelItem",
                "net.minecraft.item.ItemHoe",
                "net.minecraft.item.HoeItem",
            ),
            "net.minecraft.item.ItemTool",
            sdkContext,
        )
        val projectLootTableFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.loot.LootTable", "net.minecraft.world.storage.loot.LootTable"),
            "net.minecraft.loot.LootTable",
            sdkContext,
        )
        val b31lLayerRendererFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.renderer.entity.layers.LayerRenderer",
                "LayerRenderer",
            ),
            "net.minecraft.client.renderer.entity.layers.LayerRenderer",
            sdkContext,
            includeInterfaces = true,
        )
        val projectLivingRendererFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.renderer.entity.RenderLiving",
                "net.minecraft.client.renderer.entity.RenderLivingBase",
                "net.minecraft.client.renderer.entity.LivingRenderer",
                "net.minecraft.client.renderer.entity.MobRenderer",
                "RenderLiving",
                "RenderLivingBase",
                "LivingRenderer",
                "MobRenderer",
            ),
            "net.minecraft.client.renderer.entity.LivingRenderer",
            sdkContext,
        )
        val goalBoolTargetSeedFqns = LinkedHashSet<String>()
        val cropCanGrowUpWorldSeedFqns = LinkedHashSet<String>()
        val projectSingletonEnumNames = LinkedHashSet<String>()
        val projectSingletonPropFieldsByOwner = LinkedHashMap<String, MutableSet<String>>()
        val projectSingletonPropQualified = LinkedHashSet<String>()
        for ((_, _, u) in parsedUnits) {
            val uPkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
            for (ed in u.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java)) {
                if (ed.entries.size <= 1) {
                    val edFqn = ed.fullyQualifiedName.orElse(if (uPkg.isEmpty()) ed.nameAsString else "$uPkg.${ed.nameAsString}")
                    projectSingletonEnumNames += edFqn
                    projectSingletonEnumNames += ed.nameAsString
                }
            }
            for (c in u.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                val cFqn = c.fullyQualifiedName.orElse(if (uPkg.isEmpty()) c.nameAsString else "$uPkg.${c.nameAsString}")
                if (c.methods.any { m -> m.nameAsString == "isSuitableTarget" && m.parameters.size == 2 && m.getParameter(1).typeAsString == "boolean" }) {
                    goalBoolTargetSeedFqns += cFqn
                    goalBoolTargetSeedFqns += c.nameAsString
                }
                if (c.methods.any { m -> m.nameAsString == "canGrowUp" && m.parameters.size == 4 && m.getParameter(0).typeAsString.substringAfterLast('.') == "World" }) {
                    cropCanGrowUpWorldSeedFqns += cFqn
                    cropCanGrowUpWorldSeedFqns += c.nameAsString
                }
            }
        }
        if (projectSingletonEnumNames.isNotEmpty() || parsedUnits.isNotEmpty()) {
            for ((_, _, u) in parsedUnits) {
                val uPkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
                for (c in u.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    val cFqn = c.fullyQualifiedName.orElse(if (uPkg.isEmpty()) c.nameAsString else "$uPkg.${c.nameAsString}")
                    for (f in c.fields) {
                        val baseType = (f.commonType as? ClassOrInterfaceType)
                        val baseName = baseType?.nameAsString?.substringAfterLast('.')
                        val typeArgMatches = baseName in setOf("EnumProperty", "PropertyEnum", "Property", "IProperty") &&
                            baseType?.typeArguments?.orElse(null)?.any { ta ->
                                val rawTa = ta.asString().substringBefore('<')
                                val resolvedTa = Forge1122BlockAndItemRewriter.resolveTypeFqn(u, ta)
                                rawTa.substringAfterLast('.') in projectSingletonEnumNames || resolvedTa in projectSingletonEnumNames
                            } == true
                        for (v in f.variables) {
                            val init = v.initializer.orElse(null)
                            val initCreatesSingletonEnum = init != null && init.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { ce ->
                                val ceSimple = ce.type.asString().substringAfterLast('.')
                                val ceFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(u, ce.type)
                                (ceSimple in projectSingletonEnumNames || ceFqn in projectSingletonEnumNames) && "create(" in init.toString()
                            }
                            val initCreatesSingletonInt = init != null && init.findAll(MethodCallExpr::class.java).any { mc ->
                                mc.nameAsString == "create" &&
                                    mc.arguments.size == 3 &&
                                    mc.scope.map { it.toString().substringAfterLast('.') in setOf("IntegerProperty", "PropertyInteger") }.orElse(false) &&
                                    mc.getArgument(1).toString() == mc.getArgument(2).toString()
                            }
                            if (typeArgMatches || initCreatesSingletonEnum || initCreatesSingletonInt) {
                                val vName = v.nameAsString
                                projectSingletonPropFieldsByOwner.getOrPut(cFqn) { LinkedHashSet() } += vName
                                projectSingletonPropFieldsByOwner.getOrPut(c.nameAsString) { LinkedHashSet() } += vName
                                projectSingletonPropQualified += "${c.nameAsString}.$vName"
                                projectSingletonPropQualified += "$cFqn.$vName"
                            }
                        }
                    }
                }
            }
        }
        val projectGoalBoolTargetFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            goalBoolTargetSeedFqns,
            "__project_only__",
            null,
            includeInterfaces = true,
        ) + goalBoolTargetSeedFqns
        val projectCropCanGrowUpWorldFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            cropCanGrowUpWorldSeedFqns,
            "__project_only__",
            null,
        ) + cropCanGrowUpWorldSeedFqns
        val projectLeavesSubFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.block.BlockLeaves", "net.minecraft.block.LeavesBlock", "BlockLeaves", "LeavesBlock"),
            "net.minecraft.block.LeavesBlock",
            sdkContext,
        )
        val projectRenderSkyIfaces = linkedSetOf<String>()
        for ((_, _, u) in parsedUnits) {
            for (c in u.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                if (c.isInterface) continue
                val hasRenderHandler = c.extendedTypes.any { it.nameAsString.substringAfterLast('.') == "IRenderHandler" } ||
                    c.implementedTypes.any { it.nameAsString.substringAfterLast('.') == "IRenderHandler" }
                if (hasRenderHandler) {
                    c.implementedTypes.mapNotNull { it.nameAsString.substringAfterLast('.').takeIf { n -> n != "IRenderHandler" } }
                        .forEach { projectRenderSkyIfaces += it }
                }
            }
        }
        val projectLayerCtorArities = LinkedHashMap<String, Set<Int>>()
        val projectLivingFloatMovementSpeedFqns = LinkedHashSet<String>()
        val projectLivingCandidates = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.entity.EntityLivingBase",
                "net.minecraft.entity.LivingEntity",
                "net.minecraft.entity.EntityLiving",
                "net.minecraft.entity.MobEntity",
                "net.minecraft.entity.EntityCreature",
                "net.minecraft.entity.CreatureEntity",
            ),
            "net.minecraft.entity.EntityLivingBase",
            sdkContext,
        )
        val guavaPredicateParamMethods = LinkedHashMap<Pair<String, Int>, LinkedHashSet<Int>>()
        val stringParamCtors = LinkedHashMap<Pair<String, Int>, LinkedHashSet<Int>>()
        val projectDistanceMethodClasses = LinkedHashSet<String>()
        for ((_, _, u) in parsedUnits) {
            val uPkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
            val hasGuavaPredImp = u.imports.any { it.nameAsString == "com.google.common.base.Predicate" }
            for (c in u.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                val cFqn = c.fullyQualifiedName.orElse(if (uPkg.isEmpty()) c.nameAsString else "$uPkg.${c.nameAsString}")
                if (c.methods.any { it.nameAsString == "getDistance" && it.parameters.size == 3 } &&
                    c.methods.none { it.nameAsString == "getDistanceSq" && it.parameters.size == 3 }
                ) {
                    projectDistanceMethodClasses += cFqn
                    projectDistanceMethodClasses += c.nameAsString
                }
                for (ctor in c.constructors) {
                    val strIndices = LinkedHashSet<Int>()
                    ctor.parameters.forEachIndexed { i, p ->
                        val pType = p.typeAsString.substringBefore('<')
                        if (pType == "String" || pType == "java.lang.String") strIndices += i
                    }
                    if (strIndices.isNotEmpty()) {
                        stringParamCtors.getOrPut(c.nameAsString to ctor.parameters.size) { LinkedHashSet() }.addAll(strIndices)
                    }
                    if (hasGuavaPredImp) {
                        val indices = LinkedHashSet<Int>()
                        ctor.parameters.forEachIndexed { i, p ->
                            val tStr = p.typeAsString.substringBefore('<').substringAfterLast('.')
                            if (tStr == "Predicate" && "java.util.function" !in p.typeAsString) indices += i
                        }
                        if (indices.isNotEmpty()) {
                            guavaPredicateParamMethods.getOrPut(c.nameAsString to ctor.parameters.size) { LinkedHashSet() }.addAll(indices)
                        }
                    }
                }
                if (hasGuavaPredImp) {
                    for (m in c.methods) {
                        val indices = LinkedHashSet<Int>()
                        m.parameters.forEachIndexed { i, p ->
                            val tStr = p.typeAsString.substringBefore('<').substringAfterLast('.')
                            if (tStr == "Predicate" && "java.util.function" !in p.typeAsString) indices += i
                        }
                        if (indices.isNotEmpty()) {
                            guavaPredicateParamMethods.getOrPut(m.nameAsString to m.parameters.size) { LinkedHashSet() }.addAll(indices)
                        }
                    }
                }
                if (cFqn in b31lLayerRendererFqns) {
                    val hasIncompatGetEntityModel = c.methods.any { m ->
                        m.nameAsString == "getEntityModel" && m.parameters.isEmpty() &&
                            m.typeAsString.substringBefore('<').substringAfterLast('.') !in setOf(
                                "ModelBase", "EntityModel", "ModelBiped", "BipedModel",
                                "ModelPlayer", "PlayerModel", "ModelQuadruped", "QuadrupedModel", "M",
                            )
                    }
                    if (!hasIncompatGetEntityModel) {
                        val arities = if (c.constructors.isEmpty()) {
                            setOf(1)
                        } else {
                            c.constructors.mapTo(LinkedHashSet()) { ctor ->
                                if (ctor.parameters.any { "IEntityRenderer" in it.typeAsString || "Render" in it.typeAsString }) {
                                    ctor.parameters.size
                                } else {
                                    ctor.parameters.size + 1
                                }
                            }
                        }
                        if (arities.isNotEmpty()) {
                            projectLayerCtorArities[c.nameAsString] = arities
                            projectLayerCtorArities[cFqn] = arities
                        }
                    }
                }
                if (cFqn in projectLivingCandidates) {
                    val hasFloatMoveSpeed = c.methods.any { m ->
                        m.nameAsString == "getMovementSpeed" && m.parameters.isEmpty() && m.typeAsString.substringAfterLast('.') != "boolean"
                    }
                    if (hasFloatMoveSpeed) {
                        projectLivingFloatMovementSpeedFqns += cFqn
                        projectLivingFloatMovementSpeedFqns += c.nameAsString
                    }
                }
            }
        }
        var grownLivingSpeed = true
        while (grownLivingSpeed) {
            grownLivingSpeed = false
            for ((_, _, u) in parsedUnits) {
                val uPkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
                for (c in u.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    val cFqn = c.fullyQualifiedName.orElse(if (uPkg.isEmpty()) c.nameAsString else "$uPkg.${c.nameAsString}")
                    if (cFqn !in projectLivingFloatMovementSpeedFqns &&
                        c.extendedTypes.any { ext ->
                            val ef = Forge1122BlockAndItemRewriter.resolveTypeFqn(u, ext)
                            ef in projectLivingFloatMovementSpeedFqns || ext.nameAsString in projectLivingFloatMovementSpeedFqns
                        }
                    ) {
                        projectLivingFloatMovementSpeedFqns += cFqn
                        projectLivingFloatMovementSpeedFqns += c.nameAsString
                        grownLivingSpeed = true
                    }
                }
            }
        }
        val batch31IIndex = Batch31IProjectIndex(
            rotatedPillarFqns = projectRotatedPillarFqns,
            materialSubFqns = projectMaterialSubFqns,
            armorItemFqns = projectArmorItemFqns,
            pathFinderFqns = projectPathFinderFqns,
            onFoodEatenFqns = projectOnFoodEatenFqns,
            canBlockStayFqns = projectCanBlockStayFqns,
            getActualStateFqns = projectGetActualStateFqns,
            collisionRayTraceFqns = projectCollisionRayTraceFqns,
            getSilkTouchDropFqns = projectGetSilkTouchDropFqns,
            toolItemFqns = projectToolItemFqns,
            lootTableFqns = projectLootTableFqns,
            guavaPredicateParamMethods = guavaPredicateParamMethods,
            stringParamCtors = stringParamCtors,
            distanceMethodClasses = projectDistanceMethodClasses,
            effectFqns = projectEffectFqns,
            layerRendererFqns = b31lLayerRendererFqns,
            layerCtorArities = projectLayerCtorArities,
            livingFloatMovementSpeedFqns = projectLivingFloatMovementSpeedFqns,
            livingRendererFqns = projectLivingRendererFqns,
            goalBoolTargetFqns = projectGoalBoolTargetFqns,
            leavesSubFqns = projectLeavesSubFqns,
            renderSkyIfaces = projectRenderSkyIfaces,
            cropCanGrowUpWorldFqns = projectCropCanGrowUpWorldFqns,
            singletonEnumNames = projectSingletonEnumNames,
            singletonPropFieldsByOwner = projectSingletonPropFieldsByOwner,
            singletonPropQualified = projectSingletonPropQualified,
        )
        val projectHorizontalBlockFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.block.BlockHorizontal",
                "net.minecraft.block.HorizontalBlock",
                "net.minecraft.block.BlockBed",
                "net.minecraft.block.BedBlock",
            ),
            "net.minecraft.block.BlockHorizontal",
            sdkContext,
        )
        val projectTickableInterfaceFqns = run {
            val ifaceSupers = LinkedHashMap<String, List<String>>()
            for ((_, _, cu) in parsedUnits) {
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    if (!cls.isInterface) continue
                    val fqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
                    ifaceSupers[fqn] = cls.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
                }
            }
            val seeds = setOf(
                "net.minecraft.util.ITickable",
                "net.minecraft.tileentity.ITickableTileEntity",
                "ITickable",
                "ITickableTileEntity",
            )
            val res = linkedSetOf<String>()
            var grew = true
            while (grew) {
                grew = false
                for ((fqn, supers) in ifaceSupers) {
                    if (fqn !in res && supers.any { it in seeds || it in res }) {
                        res += fqn
                        grew = true
                    }
                }
            }
            res
        }
        val projectTickableClassFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            projectTickableInterfaceFqns + setOf(
                "net.minecraft.util.ITickable",
                "net.minecraft.tileentity.ITickableTileEntity",
                "net.minecraft.client.audio.ITickableSound",
                "ITickable",
                "ITickableTileEntity",
                "ITickableSound",
            ),
            "net.minecraft.util.ITickable",
            sdkContext,
            includeInterfaces = true,
        )
        batch31IIndex.tickableClassFqns.addAll(projectTickableInterfaceFqns + projectTickableClassFqns)
        val projectGuiButtonFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.gui.GuiButton",
                "net.minecraft.client.gui.widget.Widget",
                "net.minecraft.client.gui.widget.button.Button",
                "net.minecraft.client.gui.widget.button.AbstractButton",
                "net.minecraftforge.fml.client.config.GuiButtonExt",
                "net.minecraftforge.fml.client.config.GuiCheckBox",
                "net.minecraftforge.fml.client.config.GuiSlider",
            ),
            "net.minecraft.client.gui.GuiButton",
            sdkContext,
        )
        val projectTextFieldFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.gui.GuiTextField",
                "net.minecraft.client.gui.widget.TextFieldWidget",
            ),
            "net.minecraft.client.gui.GuiTextField",
            sdkContext,
        )
        val projectItemFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            Forge1122BlockAndItemRewriter.itemBaseClasses,
            "net.minecraft.item.Item",
            sdkContext,
        )
        val projectBlockItemFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.item.ItemBlock", "net.minecraft.item.BlockItem"),
            "net.minecraft.item.ItemBlock",
            sdkContext,
        )
        val projectGuiContainerFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.client.gui.inventory.GuiContainer", "net.minecraft.client.gui.screen.inventory.ContainerScreen"),
            "net.minecraft.client.gui.inventory.GuiContainer",
            sdkContext,
        )
        val projectGuiScreenFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.client.gui.GuiScreen", "net.minecraft.client.gui.screen.Screen"),
            "net.minecraft.client.gui.GuiScreen",
            sdkContext,
        )
        val projectAbstractGuiFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.gui.Gui",
                "net.minecraft.client.gui.AbstractGui",
                "net.minecraft.client.gui.GuiScreen",
                "net.minecraft.client.gui.screen.Screen",
                "net.minecraft.client.gui.inventory.GuiContainer",
                "net.minecraft.client.gui.screen.inventory.ContainerScreen",
            ),
            "net.minecraft.client.gui.Gui",
            sdkContext,
        )
        val projectContainerFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.inventory.Container", "net.minecraft.inventory.container.Container"),
            "net.minecraft.inventory.Container",
            sdkContext,
        )
        val projectWorldSavedDataFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.world.storage.WorldSavedData"),
            "net.minecraft.world.storage.WorldSavedData",
            sdkContext,
        )
        val projectRecipeFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.item.crafting.IRecipe", "net.minecraft.item.crafting.ICraftingRecipe"),
            "net.minecraft.item.crafting.IRecipe",
            sdkContext,
            includeInterfaces = true,
        )
        val projectLegacyProfessionFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraftforge.fml.common.registry.VillagerRegistry.VillagerProfession",
                "ModporterLegacyWorldCompat.VillagerRegistry.VillagerProfession",
                "VillagerRegistry.VillagerProfession",
                "VillagerProfession",
            ),
            "ModporterLegacyWorldCompat.VillagerRegistry.VillagerProfession",
            sdkContext,
        )
        val projectParticleFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.client.particle.Particle", "net.minecraft.client.particle.SpriteTexturedParticle"),
            "net.minecraft.client.particle.Particle",
            sdkContext,
        )
        val projectTesrFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer",
                "net.minecraft.client.renderer.tileentity.TileEntityRenderer",
                "net.minecraftforge.client.model.animation.FastTESR",
                "ModporterLegacyModels.FastTESR",
            ),
            "net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer",
            sdkContext,
        )
        val projectRendererFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf(
                "net.minecraft.client.renderer.entity.Render",
                "net.minecraft.client.renderer.entity.RenderLivingBase",
                "net.minecraft.client.renderer.entity.RenderLiving",
                "net.minecraft.client.renderer.entity.RenderBiped",
                "net.minecraft.client.renderer.entity.EntityRenderer",
                "net.minecraft.client.renderer.entity.LivingRenderer",
                "net.minecraft.client.renderer.entity.MobRenderer",
                "net.minecraft.client.renderer.entity.BipedRenderer",
            ),
            "net.minecraft.client.renderer.entity.Render",
            sdkContext,
        )
        val directLayerImplFqns = parsedUnits.flatMap { (_, _, cu) ->
            val p = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).mapNotNull { c ->
                if (c.implementedTypes.any { it.nameAsString == "LayerRenderer" || it.nameWithScope == "net.minecraft.client.renderer.entity.layers.LayerRenderer" }) {
                    if (p.isEmpty()) c.nameAsString else "$p.${c.nameAsString}"
                } else null
            }
        }.toSet()
        val projectLayerRendererFqns = collectProjectSubtypes(
            parsedUnits.map { it.third },
            setOf("net.minecraft.client.renderer.entity.layers.LayerRenderer") + directLayerImplFqns,
            "net.minecraft.client.renderer.entity.layers.LayerRenderer",
            sdkContext,
        ) + directLayerImplFqns
        val projectTileGetTypeFqns = parsedUnits.flatMap { (_, _, cu) ->
            val p = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).mapNotNull { c ->
                val f = if (p.isEmpty()) c.nameAsString else "$p.${c.nameAsString}"
                if (f in projectTileFqns && c.methods.any { it.nameAsString == "getType" && it.parameters.isEmpty() && "TileEntityType" !in it.typeAsString }) f else null
            }
        }.toSet()
        val projectEntityGetTypeFqns = parsedUnits.flatMap { (_, _, cu) ->
            val p = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).mapNotNull { c ->
                val f = if (p.isEmpty()) c.nameAsString else "$p.${c.nameAsString}"
                if (f in projectEntityFqns && c.methods.any { it.nameAsString == "getType" && it.parameters.isEmpty() && "EntityType" !in it.typeAsString }) f else null
            }
        }.toSet()
        val spriteRenderedEntitySimpleNames = buildSet {
            for ((_, _, cu) in parsedUnits) {
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString == "registerEntityRenderingHandler" && mc.arguments.size == 2 &&
                        ("RenderSnowball" in mc.getArgument(1).toString() || "SpriteRenderer" in mc.getArgument(1).toString())
                    ) {
                        val arg0 = mc.getArgument(0).toString()
                        when {
                            arg0.endsWith(".class") -> add(arg0.removeSuffix(".class").substringAfterLast('.'))
                            arg0.endsWith(".TYPE") -> add(arg0.removeSuffix(".TYPE").substringAfterLast('.'))
                        }
                    }
                }
                for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    for (ext in cls.extendedTypes) {
                        if (ext.nameAsString in setOf("RenderSnowball", "SpriteRenderer")) {
                            ext.typeArguments.ifPresent { tas ->
                                tas.firstOrNull()?.let { ta ->
                                    add(ta.asString().substringBefore('<').substringAfterLast('.'))
                                }
                            }
                        }
                    }
                }
            }
        }
        val gameObjectFqns = projectEntityFqns + projectTileFqns + projectBlockFqns + projectItemFqns
        val eventSubscriberGameObjectFqns = collectEventSubscriberGameObjects(parsedUnits.map { it.third }, gameObjectFqns)
        val (pureModBusSubscriberFqns, mixedBusSubscriberFqns, mixedBusWithOwnHandlersFqns) = collectEventBusSubscriberKinds(parsedUnits.map { it.third })
        val projectFieldTypeFqns = collectProjectFieldTypeFqns(parsedUnits.map { it.third })
        val projectClassSupers = LinkedHashMap<String, List<String>>()
        for ((_, _, cu) in parsedUnits) {
            val p = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (c in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                if (c.isInterface) continue
                val fqn = c.fullyQualifiedName.orElse(if (p.isEmpty()) c.nameAsString else "$p.${c.nameAsString}")
                val supers = c.extendedTypes.flatMap { ext ->
                    val raw = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext)
                    val renamed = Forge1122TypeAndMemberMap.renameFqn(raw)
                    if (renamed != raw) listOf(raw, renamed) else listOf(raw)
                }
                if (supers.isNotEmpty()) {
                    projectClassSupers[fqn] = supers
                }
            }
        }
        val projectInterfaces = LinkedHashMap<String, com.github.javaparser.ast.body.ClassOrInterfaceDeclaration>()
        for ((_, _, cu) in parsedUnits) {
            val p = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (iface in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                if (!iface.isInterface) continue
                val fqn = if (p.isEmpty()) iface.nameAsString else "$p.${iface.nameAsString}"
                projectInterfaces[fqn] = iface
                projectInterfaces.putIfAbsent(iface.nameAsString, iface)
            }
        }

        val projectCallsWithCallerClass = parsedUnits.flatMap { (file, _, cu) ->
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            cu.findAll(MethodCallExpr::class.java).map { mc ->
                val callerCls = mc.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val callerKey = if (callerCls != null) "$pkg.${callerCls.nameAsString}" else file.toString()
                callerKey to mc.nameAsString
            }
        }
        val projectStringListParamMethods = HashMap<Pair<String, Int>, MutableSet<Int>>()
        for ((_, _, cu) in parsedUnits) {
            for (m in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
                if (m.nameAsString == "addInformation") continue
                m.parameters.forEachIndexed { idx, p ->
                    val compactType = p.typeAsString.replace(" ", "")
                    if (compactType in setOf("List<String>", "java.util.List<String>", "List<java.lang.String>", "java.util.List<java.lang.String>")) {
                        projectStringListParamMethods.getOrPut(m.nameAsString to m.parameters.size) { mutableSetOf() } += idx
                    }
                }
            }
        }
        val projectStringSerializableFqns = linkedSetOf("net.minecraft.util.IStringSerializable", "IStringSerializable")
        run {
            var ssProgressed = true
            while (ssProgressed) {
                ssProgressed = false
                for ((_, _, cu) in parsedUnits) {
                    val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                    for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                        val fqn = cls.fullyQualifiedName.orElse(if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}")
                        if (fqn in projectStringSerializableFqns) continue
                        val refs = cls.extendedTypes + cls.implementedTypes
                        val inherits = refs.any { ref ->
                            val rFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ref)
                            rFqn in projectStringSerializableFqns ||
                                Forge1122TypeAndMemberMap.renameFqn(rFqn) in projectStringSerializableFqns ||
                                ref.nameWithScope in projectStringSerializableFqns ||
                                ref.nameAsString in projectStringSerializableFqns
                        }
                        if (inherits) {
                            projectStringSerializableFqns += fqn
                            projectStringSerializableFqns += cls.nameAsString
                            ssProgressed = true
                        }
                    }
                    for (enm in cu.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java)) {
                        val fqn = enm.fullyQualifiedName.orElse(if (pkg.isEmpty()) enm.nameAsString else "$pkg.${enm.nameAsString}")
                        if (fqn in projectStringSerializableFqns) continue
                        val inherits = enm.implementedTypes.any { ref ->
                            val rFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ref)
                            rFqn in projectStringSerializableFqns ||
                                Forge1122TypeAndMemberMap.renameFqn(rFqn) in projectStringSerializableFqns ||
                                ref.nameWithScope in projectStringSerializableFqns ||
                                ref.nameAsString in projectStringSerializableFqns
                        }
                        if (inherits) {
                            projectStringSerializableFqns += fqn
                            projectStringSerializableFqns += enm.nameAsString
                            ssProgressed = true
                        }
                    }
                }
            }
        }
        val discoveredReflectionAts = LinkedHashSet<String>()
        val discoveredReflectionAtMethods = LinkedHashSet<Triple<String, String, Int>>()
        val cuPkgByUnit = parsedUnits.associate { (file, _, cu) ->
            file to cu.packageDeclaration.map { it.nameAsString }.orElse("")
        }
        val projectMethodsByFqn = LinkedHashMap<String, Set<String>>()
        val projectSuperFqnsByFqn = LinkedHashMap<String, List<String>>()
        for ((file, _, cu) in parsedUnits) {
            val p = cuPkgByUnit[file].orEmpty()
            for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                val f = if (p.isEmpty()) cls.nameAsString else "$p.${cls.nameAsString}"
                projectMethodsByFqn[f] = cls.methods.map { it.nameAsString }.toSet()
                projectSuperFqnsByFqn[f] = (cls.extendedTypes + cls.implementedTypes).map {
                    Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it)
                }
            }
        }
        for ((file, before, parsed) in parsedUnits) {
            val migratedBiome = "field_76791_y" in before && migrateBiomeNameReader(parsed) { handle ->
                parsedUnits.any { (_, source, other) -> other !== parsed && handle in source }
            }
            val originalImportedBySimple = buildImportedSimpleMap(parsed)
            val resolvedTypeEdits = collectResolvedTypeEdits(parsed, sdkContext)
            val resolvedFieldEdits = collectResolvedFieldEdits(parsed, originalImportedBySimple)
            val resolvedMethodEdits = collectResolvedMethodEdits(parsed, sdkContext, originalImportedBySimple)
            val cuPkg = cuPkgByUnit[file].orEmpty()

            var modified = migratedBiome
            if ("CapabilityInject" in before) {
                val capability = "net.minecraftforge.common.capabilities.Capability"
                for (field in parsed.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)) {
                    val slot = field.variables.singleOrNull() ?: continue
                    if (!field.isStatic || !field.isFinal || slot.initializer.orElse(null)?.isNullLiteralExpr != true ||
                        Forge1122BlockAndItemRewriter.resolveTypeFqn(parsed, slot.type).substringBefore('<') != capability) continue
                    val marker = field.annotations.singleOrNull {
                        it.nameAsString == "${capability}Inject" || (it.nameAsString == "CapabilityInject" &&
                            parsed.imports.any { imp -> imp.nameAsString == "${capability}Inject" })
                    } ?: continue
                    if (!marker.isSingleMemberAnnotationExpr || !marker.asSingleMemberAnnotationExpr().memberValue.isClassExpr) continue
                    val token = marker.asSingleMemberAnnotationExpr().memberValue.asClassExpr().type
                    if (slot.type.asClassOrInterfaceType().typeArguments.orElse(null)?.singleOrNull()?.asString() != token.asString()) continue
                    // The Forge injector writes exactly this annotated null slot after registration.
                    field.removeModifier(com.github.javaparser.ast.Modifier.Keyword.FINAL)
                    modified = true
                }
            }
            if ("KeyBinding" in before && migrateUnboundKeys(parsed)) modified = true
            if ("getResourceManager" in before && clientResourceMethods.isNotEmpty() &&
                deferClientResources(parsed, clientResourceMethods)) modified = true
            if (dynamicDimensions) {
                for (call in parsed.findAll(MethodCallExpr::class.java).filter { it in dimensionCalls }) {
                    val provider = call.getArgument(3).asClassExpr().type.asString()
                    val pkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
                    call.setScope(StaticJavaParser.parseExpression("$pkg.ModporterDimensions"))
                    call.setName("declare")
                    call.setArgument(3, StaticJavaParser.parseExpression("$provider::new"))
                    modified = true
                }
            }
            if (("field_192139_s" in before || "field_178811_e" in before) && migrateRegistryAndCameraReads(parsed)) modified = true

            // 0. Strip removed FML 1.12.2 @Optional.Interface / @Optional.Method contracts for absent runtime dependencies
            if (stripInactiveOptionalContracts(parsed, sdkContext, cuPkg, projectCallsWithCallerClass, projectMethodsByFqn, projectSuperFqnsByFqn)) modified = true

            // 1. Apply pre-resolved member/constant rewrites BEFORE structural rewriters clone/parse subtrees
            for ((expr, newName) in resolvedFieldEdits) {
                expr.setName(newName)
                modified = true
            }
            for ((call, newName) in resolvedMethodEdits) {
                call.setName(newName)
                modified = true
            }

            // 2. Rename 0-arg MethodDeclaration overrides whose superclass contract was renamed (e.g. onUpdate -> tick)
            if (rewriteMethodDeclarationOverrides(parsed, sdkContext, projectEntityFqns + projectPartEntityFqns, projectSoundFqns, projectParticleFqns, projectTickableClassFqns)) modified = true

            // 3. Cross-project legacy config, model/fluid, registration, & subsystem structural rewrites
            if (Forge1122ConfigAndLegacyFmlRewriter.rewriteUnit(parsed, metadata, configCollected, sdkContext)) modified = true
            if (Forge1122LegacyModelAndFluidRewriter.rewriteUnit(parsed, metadata, modelFluidCollected, sdkContext, projectEntityFqns = projectEntityFqns)) modified = true
            if (Forge1122LegacyLwjglRewriter.rewriteUnit(parsed, metadata, lwjglCollected, sdkContext)) modified = true
            if (Forge1122RegistryWiringRewriter.rewriteUnitRegistrations(parsed, metadata, registryCollected)) modified = true
            if (Forge1122BlockAndItemRewriter.rewriteUnit(
                    parsed,
                    sdkContext,
                    metadata,
                    projectTileFqns = projectTileFqns,
                    projectBlockFqns = projectBlockFqns,
                    projectItemFqns = projectItemFqns,
                    projectBlockItemFqns = projectBlockItemFqns,
                    projectWorldSavedDataFqns = projectWorldSavedDataFqns,
                    projectTileGetTypeFqns = projectTileGetTypeFqns,
                    projectHorizontalBlockFqns = projectHorizontalBlockFqns,
                    projectTickableInterfaceFqns = projectTickableInterfaceFqns,
                    projectStringListParamMethods = projectStringListParamMethods,
                    onNeedsWorldCompat = { needsWorldCompat = true },
                    onItemGroupSetterUsed = { needsItemGroupAt = true },
                    projectRotatedPillarFqns = projectRotatedPillarFqns,
                )
            ) modified = true
            if (Forge1122EntityAndRenderRewriter.rewriteUnit(
                    parsed,
                    sdkContext,
                    projectEntityFqns + projectPartEntityFqns,
                    metadata,
                    registryCollected.needsRegistrar(),
                    projectParticleFqns = projectParticleFqns,
                    spriteRenderedEntitySimpleNames = spriteRenderedEntitySimpleNames,
                    projectTesrFqns = projectTesrFqns,
                    projectRendererFqns = projectRendererFqns,
                    projectLayerRendererFqns = projectLayerRendererFqns,
                    projectPartEntityFqns = projectPartEntityFqns,
                    projectModelFqns = projectModelFqns,
                    projectModelRendererFqns = projectModelRendererFqns,
                    projectBipedModelFqns = projectBipedModelFqns,
                    projectQuadrupedModelFqns = projectQuadrupedModelFqns,
                    projectGoalFqns = projectGoalFqns,
                    projectEffectFqns = projectEffectFqns,
                    projectPathNavigatorFqns = projectPathNavigatorFqns,
                    projectNodeProcessorFqns = projectNodeProcessorFqns,
                    projectMoveControllerFqns = projectMoveControllerFqns,
                    projectTargetGoalFqns = projectTargetGoalFqns,
                    projectThrowableFqns = projectThrowableFqns,
                    projectEntityGetTypeFqns = projectEntityGetTypeFqns,
                    projectFieldTypeFqns = projectFieldTypeFqns,
                    projectInterfaces = projectInterfaces,
                    projectUsesIsNonBoss = projectUsesIsNonBoss,
                    projectAttrEntityFqns = projectAttrEntityFqns,
                    projectEntitySupers = projectEntitySupers,
                    projectInitialSpawnEntityFqns = projectInitialSpawnEntityFqns,
                    projectGlResourceClasses = projectGlResourceClasses,
                )
            ) modified = true
            if (Forge1122NetworkGuiConfigCommandRewriter.rewriteUnit(
                    parsed,
                    metadata,
                    sdkContext,
                    networkCollected,
                    projectGuiContainerFqns = projectGuiContainerFqns,
                    projectGuiScreenFqns = projectGuiScreenFqns,
                    projectAbstractGuiFqns = projectAbstractGuiFqns,
                    projectContainerFqns = projectContainerFqns,
                    projectGuiButtonFqns = projectGuiButtonFqns,
                    projectTextFieldFqns = projectTextFieldFqns,
                )
            ) modified = true

            // 4. Catch any method calls inside newly synthesized AST subtrees (e.g. lambdas/builders)
            for ((call, newName) in collectResolvedMethodEdits(parsed, sdkContext, originalImportedBySimple)) {
                call.setName(newName)
                modified = true
            }

            // 5. Rewrite annotations (`@SideOnly` -> `@OnlyIn(Dist.*)`), `@ObjectHolder` case safety, dynamic ResourceLocation escaping, PlayerEntity.sendMessage(comp), qualified enums/static scopes, 1-arg setRegistryName, IStringSerializable
            if (rewriteCommonApiNodes(parsed, metadata, sdkContext, originalImportedBySimple, projectStringConstants, projectEntityFqns, { needsSafeResourceLocations = true }, { needsDistCompat = true }, eventSubscriberGameObjectFqns, projectFieldTypeFqns, projectItemFqns, projectBlockFqns, projectTileFqns, projectInterfaces, projectBedFqns, pureModBusSubscriberFqns, mixedBusSubscriberFqns, projectHorizontalBlockFqns, projectUsesDataParam, projectStringSerializableFqns, projectStringListParamMethods, { needsWorldCompat = true }, projectStairsFqns, batch31IIndex, projectGoalFqns, keepGuavaOptional = file in projectGuavaOptionalFiles)) modified = true

            // 6. Rewrite imports + type nodes using resolved 1.12.2 FQNs (plus newly synthesized subtree types)
            if (applyTypeAndImportRenames(parsed, resolvedTypeEdits, originalImportedBySimple)) modified = true

            // 6.1 Clean up any leftover `.toAxis()` on `Direction.Axis` and `Direction.Axis.NONE` produced after Step 6 renames
            if (stripRedundantDirectionToAxis(parsed)) modified = true

            // 6.2 Batch 31AO generic post-rename API normalizations
            val batch31AOCompatPkg = sdkContext?.bridgePackage("ModporterLegacyWorldCompat", Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata))
                ?: Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
            if (rewriteBatch31AONodes(
                    parsed,
                    batch31AOCompatPkg,
                    projectWorldSavedDataFqns,
                    projectTileFqns,
                    projectBlockFqns,
                    projectRecipeFqns,
                    projectLegacyProfessionFqns,
                    sdkContext,
                ) { needsWorldCompat = true }
            ) modified = true

            if (modelFluidCollected.indexedIcons && sdkContext?.isProvidedByCatalog("ModporterLegacyModels") != true &&
                migrateIndexedEffect(parsed, Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata))) modified = true

            // 6a. Ensure overridden fillStateContainer() preserves vanilla superclass properties and deduplicates builder.add(...)
            if (normalizeFillStateContainers(parsed, projectClassSupers)) modified = true

            // 6b. Validate @Mixin @Shadow and injection hooks against 1.16.5 target bytecode
            if (pruneIncompatibleMixinMembers(parsed, sdkContext)) modified = true

            // 6c. De-reflect statically resolvable ReflectionHelper / ObfuscationReflectionHelper handles into AT-backed direct accesses
            if (deReflectReflectionHelperHandles(parsed, sdkContext, discoveredReflectionAts, discoveredReflectionAtMethods)) modified = true
            val privateValCompatPkg = metadata.mainModClassFqn?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "com.modporter.${metadata.modId.lowercase()}"
            if (deReflectPrivateValues(parsed, privateValCompatPkg, discoveredReflectionAts) { needsWorldCompat = true }) modified = true

            // 7. Propagate @OnlyIn(Dist.CLIENT) to client-only handlers, methods with client parameter/return types, and private helpers called only from client methods on common classes
            if (propagateClientDistAnnotations(parsed, sdkContext)) modified = true

            // 7b. Synthesize split MOD/FORGE event adapters for non-@EventBusSubscriber mixed-bus handlers
            if (generateMixedBusEventAdapters(parsed, mixedBusSubscriberFqns, mixedBusWithOwnHandlersFqns)) modified = true

            val usesUnqualifiedParticleTypes = parsed.findAll(FieldAccessExpr::class.java).any {
                it.scope.toString() == "ParticleTypes"
            } || parsed.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).any {
                it.nameAsString == "ParticleTypes" &&
                    (it.parentNode.orElse(null) as? FieldAccessExpr)?.name !== it &&
                    (it.parentNode.orElse(null) as? MethodCallExpr)?.name !== it
            }
            if (usesUnqualifiedParticleTypes &&
                parsed.imports.none { !it.isStatic && (it.nameAsString == "net.minecraft.particles.ParticleTypes" || (it.isAsterisk && it.nameAsString == "net.minecraft.particles")) }
            ) {
                parsed.addImport("net.minecraft.particles.ParticleTypes")
                modified = true
            }
            val usesUnqualifiedAttributes = parsed.findAll(FieldAccessExpr::class.java).any {
                it.scope.toString() == "Attributes"
            } || parsed.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).any {
                it.nameAsString == "Attributes" &&
                    (it.parentNode.orElse(null) as? FieldAccessExpr)?.name !== it &&
                    (it.parentNode.orElse(null) as? MethodCallExpr)?.name !== it
            }
            if (usesUnqualifiedAttributes &&
                parsed.imports.none { !it.isStatic && (it.nameAsString == "net.minecraft.entity.ai.attributes.Attributes" || (it.isAsterisk && it.nameAsString == "net.minecraft.entity.ai.attributes")) }
            ) {
                parsed.addImport("net.minecraft.entity.ai.attributes.Attributes")
                modified = true
            }
            val autoImportStaticHolders = listOf(
                "Items" to "net.minecraft.item.Items",
                "Blocks" to "net.minecraft.block.Blocks",
                "Potions" to "net.minecraft.potion.Potions",
                "SoundEvents" to "net.minecraft.util.SoundEvents",
                "Enchantments" to "net.minecraft.enchantment.Enchantments",
                "Biomes" to "net.minecraft.world.biome.Biomes",
                "Effects" to "net.minecraft.potion.Effects",
            )
            for ((simple, fqn) in autoImportStaticHolders) {
                if (parsed.types.none { it.nameAsString == simple } &&
                    parsed.imports.none { !it.isStatic && (it.nameAsString == fqn || (!it.isAsterisk && it.name.identifier == simple) || (it.isAsterisk && it.nameAsString == fqn.substringBeforeLast('.'))) } &&
                    parsed.findAll(FieldAccessExpr::class.java).any {
                        val sc = it.scope
                        sc is com.github.javaparser.ast.expr.NameExpr && sc.nameAsString == simple
                    }
                ) {
                    parsed.addImport(fqn)
                    modified = true
                }
            }

            val normalizedEncoding = normalizedEncodingByFile[file] == true
            if (modified || normalizedEncoding) {
                val after = if (modified) parsed.toString() else before
                if (after != before || normalizedEncoding) {
                    val desc = if (modified) "Migrate 1.12.2 API types and contracts to 1.16.5" else "Normalize Java source encoding to UTF-8"
                    changes += Change(file, 1, desc, before, after, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
                    if (apply) Files.writeString(file, after, UTF_8)
                }
            }
        }

        if (discoveredReflectionAtMethods.isNotEmpty()) {
            val localClassFqns = LinkedHashSet<String>()
            for ((_, _, parsed) in parsedUnits) {
                val pkg = parsed.packageDeclaration.map { it.nameAsString }.orElse("")
                for (cls in parsed.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    if (cls.isInterface) continue
                    val nestedName = generateSequence(cls as com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>) { n ->
                        (n as com.github.javaparser.ast.Node).parentNode
                            .filter { it is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration }
                            .map { it as com.github.javaparser.ast.body.ClassOrInterfaceDeclaration }
                            .orElse(null)
                    }.toList().asReversed().joinToString(".") { it.nameAsString }
                    val fqn = if (pkg.isBlank()) nestedName else "$pkg.$nestedName"
                    localClassFqns += fqn
                    if (pkg.isNotBlank()) localClassFqns += "$pkg.${cls.nameAsString}"
                }
            }
            fun resolvePostTypeFqn(cu: CompilationUnit, type: com.github.javaparser.ast.type.Type): String {
                var resolved = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, type)
                if ('.' !in resolved) {
                    val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                    if (sdkContext != null) {
                        for (imp in cu.imports) {
                            if (!imp.isAsterisk) continue
                            val candidate = "${imp.nameAsString}.$resolved"
                            if (sdkContext.targetIndex.hasClass(candidate)) {
                                resolved = candidate
                                break
                            }
                        }
                    }
                    if ('.' !in resolved && pkg.isNotBlank()) {
                        val samePkg = "$pkg.$resolved"
                        if (samePkg in localClassFqns || sdkContext?.targetIndex?.hasClass(samePkg) == true) {
                            resolved = samePkg
                        }
                    }
                }
                return Forge1122TypeAndMemberMap.fqnRenames[resolved] ?: resolved
            }
            val postSupersByFqn = LinkedHashMap<String, List<String>>()
            for ((_, _, parsed) in parsedUnits) {
                val pkg = parsed.packageDeclaration.map { it.nameAsString }.orElse("")
                for (cls in parsed.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    if (cls.isInterface) continue
                    val nestedName = generateSequence(cls as com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>) { n ->
                        (n as com.github.javaparser.ast.Node).parentNode
                            .filter { it is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration }
                            .map { it as com.github.javaparser.ast.body.ClassOrInterfaceDeclaration }
                            .orElse(null)
                    }.toList().asReversed().joinToString(".") { it.nameAsString }
                    val fqn = if (pkg.isBlank()) nestedName else "$pkg.$nestedName"
                    val supers = cls.extendedTypes.map { ext -> resolvePostTypeFqn(parsed, ext) }
                    if (supers.isNotEmpty()) {
                        postSupersByFqn[fqn] = supers
                        if ('.' in nestedName && pkg.isNotBlank()) {
                            postSupersByFqn.putIfAbsent("$pkg.${cls.nameAsString}", supers)
                        }
                    }
                }
            }
            fun inheritsFromTarget(directSupers: List<String>, targetOwner: String): Boolean {
                val visited = HashSet<String>()
                val queue = ArrayDeque(directSupers)
                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    if (!visited.add(cur)) continue
                    if (cur == targetOwner) return true
                    if (sdkContext != null) {
                        if (sdkContext.targetIndex.isSubtype(cur, targetOwner)) return true
                    } else if (cur.substringAfterLast('.') == targetOwner.substringAfterLast('.')) {
                        return true
                    }
                    postSupersByFqn[cur]?.forEach { queue.addLast(it) }
                }
                return false
            }
            for ((file, before, parsed) in parsedUnits) {
                var widened = false
                fun widenMethod(method: com.github.javaparser.ast.body.MethodDeclaration) {
                    method.removeModifier(com.github.javaparser.ast.Modifier.Keyword.PROTECTED)
                    method.addModifier(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                    widened = true
                }
                for (cls in parsed.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    if (cls.isInterface) continue
                    val directSupers = cls.extendedTypes.map { ext -> resolvePostTypeFqn(parsed, ext) }
                    if (directSupers.isEmpty()) continue
                    val matchingMethods = discoveredReflectionAtMethods.filter { (owner, _, _) ->
                        inheritsFromTarget(directSupers, owner)
                    }
                    if (matchingMethods.isEmpty()) continue
                    for (method in cls.methods) {
                        if (method.isStatic || method.isPrivate || method.isPublic) continue
                        if (matchingMethods.any { (_, mName, arity) -> method.nameAsString == mName && method.parameters.size == arity }) {
                            widenMethod(method)
                        }
                    }
                }
                for (oce in parsed.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)) {
                    val anonBody = oce.anonymousClassBody.orElse(null) ?: continue
                    val baseFqn = resolvePostTypeFqn(parsed, oce.type)
                    val matchingMethods = discoveredReflectionAtMethods.filter { (owner, _, _) ->
                        inheritsFromTarget(listOf(baseFqn), owner)
                    }
                    if (matchingMethods.isEmpty()) continue
                    for (member in anonBody) {
                        if (member is com.github.javaparser.ast.body.MethodDeclaration) {
                            if (member.isStatic || member.isPrivate || member.isPublic) continue
                            if (matchingMethods.any { (_, mName, arity) -> member.nameAsString == mName && member.parameters.size == arity }) {
                                widenMethod(member)
                            }
                        }
                    }
                }
                if (widened) {
                    val after = parsed.toString()
                    val existingIdx = changes.indexOfFirst { it.file == file }
                    val origBefore = if (existingIdx >= 0) changes[existingIdx].before else before
                    val newChange = Change(file, 1, "Widen AT-publicized method overrides to public", origBefore, after, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
                    if (existingIdx >= 0) {
                        changes[existingIdx] = newChange
                    } else {
                        changes += newChange
                    }
                    if (apply) Files.writeString(file, after, UTF_8)
                }
            }
        }

        Forge1122RegistryWiringRewriter.emitRegistrarIfNeeded(modDir, metadata, registryCollected, apply)?.let { (regFile, regBody) ->
            changes += Change(regFile, 1, "Emit 1.16.5 TileEntityType/EntityType/Attributes/SpawnEgg MOD bus registrations", "", regBody, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
        }
        for ((eggModelFile, eggModelBody) in Forge1122RegistryWiringRewriter.emitSpawnEggItemModels(modDir, metadata, registryCollected, apply)) {
            changes += Change(eggModelFile, 1, "Emit 1.16.5 template_spawn_egg item model", "", eggModelBody, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
        }
        for ((cfgFile, cfgBody) in Forge1122ConfigAndLegacyFmlRewriter.emitArtifactsIfNeeded(modDir, metadata, configCollected, apply, sdkContext, dynamicDimensions)) {
            changes += Change(cfgFile, 1, "Emit 1.16.5 legacy config/loader/ASM/datafixer adapter or datapack", "", cfgBody, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
        }
        for ((netFile, netBody) in Forge1122NetworkGuiConfigCommandRewriter.emitArtifactsIfNeeded(modDir, metadata, networkCollected, apply, sdkContext, dynamicDimensions)) {
            changes += Change(netFile, 1, "Emit 1.16.5 legacy command or channel bridge", "", netBody, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
        }
        val effectiveModelFluidCollected = if (needsWorldCompat) modelFluidCollected.copy(needsWorldRecipeBridge = true) else modelFluidCollected
        for ((mfFile, mfBody) in Forge1122LegacyModelAndFluidRewriter.emitArtifactsIfNeeded(modDir, metadata, effectiveModelFluidCollected, apply, sdkContext, dynamicDimensions)) {
            changes += Change(mfFile, 1, "Emit 1.16.5 legacy model, extended blockstate, or fluid bridge", "", mfBody, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
        }
        for ((glFile, glBody) in Forge1122LegacyLwjglRewriter.emitArtifactsIfNeeded(modDir, metadata, lwjglCollected, apply, sdkContext)) {
            changes += Change(glFile, 1, "Emit 1.16.5 LWJGL 3 compatibility bridge", "", glBody, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
        }
        if (needsSafeResourceLocations && sdkContext?.isProvidedByCatalog("ModporterLegacyResourceLocations") != true) {
            val helperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
            val rlPath = modDir.resolve("src/main/java/${helperPkg.replace('.', '/')}/ModporterLegacyResourceLocations.java")
            val rlBody = renderLegacyResourceLocationsClass(helperPkg)
            if (apply) {
                Files.createDirectories(rlPath.parent)
                Files.writeString(rlPath, rlBody, UTF_8)
            }
            changes += Change(rlPath, 1, "Emit 1.16.5 legacy ResourceLocation sanitizer helper", "", rlBody, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
        }
        if (needsDistCompat && sdkContext?.isProvidedByCatalog("ModporterLegacyDistCompat") != true) {
            val helperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
            val distPath = modDir.resolve("src/main/java/${helperPkg.replace('.', '/')}/ModporterLegacyDistCompat.java")
            val distBody = renderLegacyDistCompatClass(helperPkg)
            if (apply) {
                Files.createDirectories(distPath.parent)
                Files.writeString(distPath, distBody, UTF_8)
            }
            changes += Change(distPath, 1, "Emit 1.16.5 dist-safe common-to-client bridge", "", distBody, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
        }
        if (needsWorldCompat || modelFluidCollected.needsWorldRecipeBridge) needsBiomeAt = true
        if (modelFluidCollected.needsModelBridge) needsIsterAt = true
        if (registryCollected.needsRegistrar()) needsItemGroupAt = true
        val needsMinecraftRenderFieldsAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any {
                val t = it.target as? FieldAccessExpr ?: return@any false
                t.nameAsString in setOf("worldRenderer", "particles")
            }
        }
        val needsMainWindowSizeAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any {
                val t = it.target as? FieldAccessExpr ?: return@any false
                t.nameAsString in setOf("width", "height") && "getMainWindow()" in t.scope.toString()
            }
        }
        val needsParticleAlphaAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(MethodCallExpr::class.java).any { call ->
                call.nameAsString == "setAlphaF" && call.arguments.size == 1 &&
                    call.scope.map { it.toString() !in setOf("this", "super") }.orElse(true)
            }
        }
        val needsFireworkSparkAt = parsedUnits.any { (_, _, cu) ->
            val t = cu.toString()
            "FireworkParticle.Spark" in t || "ParticleFirework.Spark" in t
        }
        val needsTickableSoundDonePlayingAt = parsedUnits.any { (_, _, cu) ->
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val hasDonePlaying = "donePlaying" in cu.toString()
            hasDonePlaying && (
                "MovingSound" in cu.toString() || "TickableSound" in cu.toString() ||
                    cu.imports.any { "MovingSound" in it.nameAsString || "TickableSound" in it.nameAsString } ||
                    cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { c ->
                        val fqn = if (pkg.isEmpty()) c.nameAsString else "$pkg.${c.nameAsString}"
                        fqn in projectSoundFqns
                    }
                )
        }
        val needsBossMapAt = parsedUnits.any { (_, _, cu) -> "mapBossInfos" in cu.toString() }
        val needsModelBoxQuadsAt = parsedUnits.any { (_, _, cu) ->
            val t = cu.toString()
            "quadList" in t || ".quads" in t
        }
        val needsMapDecorationsAt = parsedUnits.any { (_, _, cu) -> "mapDecorations" in cu.toString() }
        val needsLootFunctionsAt = parsedUnits.any { (_, _, cu) ->
            val t = cu.toString()
            "ItemLootEntry" in t || "LootEntryItem" in t
        }
        val needsLootTableFieldAt = parsedUnits.any { (_, _, cu) ->
            val t = cu.toString()
            "TableLootEntry" in t || "LootEntryTable" in t
        }
        val needsSetCountRangeAt = parsedUnits.any { (_, _, cu) -> "SetCount" in cu.toString() }
        val needsBubbleParticleAt = parsedUnits.any { (_, _, cu) ->
            cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { c ->
                c.extendedTypes.any { it.nameAsString in setOf("BubbleParticle", "ParticleBubble") }
            }
        }
        if (dynamicDimensions || needsItemGroupAt || needsMaxStackSizeAt || needsMaxDamageAt || needsFramebufferTexAt || needsWorkbenchCraftMatrixAt || needsProfilerAt || needsFireInfoAt || needsContainerListenersAt || needsTextureHistoryAt || needsIsterAt || needsModelChickenAt || needsQuadrupedModelAt || needsScreenButtonsAt || needsModelRendererAt || needsEntityRandAt || needsCaughtEntityAt || needsCraftResultAt || needsContainerScreenContainerAt || needsSlipperinessAt || needsMouseHelperAt || needsLidAngleAt || needsSignTextAt || needsTeRenderersAt || needsArrowInGroundAt || needsAtlasSpritesAt || needsScreenMcAt || needsMeleeCooldownAt || needsBiomeAt || needsFlameParticleAt || needsMinecraftRenderFieldsAt || needsMainWindowSizeAt || needsParticleAlphaAt || needsFireworkSparkAt || needsTickableSoundDonePlayingAt || needsLootTableCtorAt || needsBossMapAt || needsModelBoxQuadsAt || needsMapDecorationsAt || needsLootFunctionsAt || needsLootTableFieldAt || needsSetCountRangeAt || needsBubbleParticleAt || modelFluidCollected.needsModelBridge || discoveredReflectionAts.isNotEmpty()) {
            val atFile = modDir.resolve("src/main/resources/META-INF/accesstransformer.cfg")
            var updatedAt = if (Files.isRegularFile(atFile)) atFile.readText() else ""
            val beforeAt = updatedAt
            if (needsMinecraftRenderFieldsAt) {
                val mcLines = listOf(
                    "public-f net.minecraft.client.Minecraft field_71438_f # worldRenderer",
                    "public-f net.minecraft.client.Minecraft field_71452_i # particles",
                ).filter { it.substringAfter(' ').substringBefore(" #") !in updatedAt }
                if (mcLines.isNotEmpty()) {
                    val joined = mcLines.joinToString("\n")
                    updatedAt = if (updatedAt.isBlank()) "$joined\n" else "${updatedAt.trimEnd()}\n$joined\n"
                }
            }
            if (needsMainWindowSizeAt) {
                val mwLines = listOf(
                    "public-f net.minecraft.client.MainWindow field_198129_p # width",
                    "public-f net.minecraft.client.MainWindow field_198130_q # height",
                ).filter { it.substringAfter(' ').substringBefore(" #") !in updatedAt }
                if (mwLines.isNotEmpty()) {
                    val joined = mwLines.joinToString("\n")
                    updatedAt = if (updatedAt.isBlank()) "$joined\n" else "${updatedAt.trimEnd()}\n$joined\n"
                }
            }
            if (needsBiomeAt && "public-f net.minecraft.world.biome.Biome\n" !in "$updatedAt\n") {
                val biomeLines = listOf(
                    "public-f net.minecraft.world.biome.Biome",
                    "public net.minecraft.world.biome.Biome <init>(Lnet/minecraft/world/biome/Biome\$Climate;Lnet/minecraft/world/biome/Biome\$Category;FFLnet/minecraft/world/biome/BiomeAmbience;Lnet/minecraft/world/biome/BiomeGenerationSettings;Lnet/minecraft/world/biome/MobSpawnInfo;)V",
                ).joinToString("\n")
                updatedAt = if (updatedAt.isBlank()) "$biomeLines\n" else "${updatedAt.trimEnd()}\n$biomeLines\n"
            }
            if (needsFlameParticleAt && "net.minecraft.client.particle.FlameParticle <init>" !in updatedAt) {
                val fpLine = "public net.minecraft.client.particle.FlameParticle <init>(Lnet/minecraft/client/world/ClientWorld;DDDDDD)V"
                updatedAt = if (updatedAt.isBlank()) "$fpLine\n" else "${updatedAt.trimEnd()}\n$fpLine\n"
            }
            if (needsParticleAlphaAt && "func_82338_g" !in updatedAt) {
                val alphaLine = "public net.minecraft.client.particle.Particle func_82338_g(F)V # setAlphaF"
                updatedAt = if (updatedAt.isBlank()) "$alphaLine\n" else "${updatedAt.trimEnd()}\n$alphaLine\n"
            }
            if (needsFireworkSparkAt && "FireworkParticle\$Spark" !in updatedAt) {
                val fwLine = "public net.minecraft.client.particle.FireworkParticle\$Spark"
                updatedAt = if (updatedAt.isBlank()) "$fwLine\n" else "${updatedAt.trimEnd()}\n$fwLine\n"
            }
            if (needsTickableSoundDonePlayingAt && "field_147668_j" !in updatedAt) {
                val dpLine = "public-f net.minecraft.client.audio.TickableSound field_147668_j # donePlaying"
                updatedAt = if (updatedAt.isBlank()) "$dpLine\n" else "${updatedAt.trimEnd()}\n$dpLine\n"
            }
            if (needsModelRendererAt) {
                val mrLines = listOf(
                    "public-f net.minecraft.client.renderer.model.ModelRenderer field_78804_l # cubeList",
                    "public-f net.minecraft.client.renderer.model.ModelRenderer field_78805_m # childModels",
                    "public-f net.minecraft.client.renderer.model.ModelRenderer field_78801_a # textureWidth",
                    "public-f net.minecraft.client.renderer.model.ModelRenderer field_78799_b # textureHeight",
                ).filter { it.substringAfter(' ').substringBefore(" #") !in updatedAt }
                if (mrLines.isNotEmpty()) {
                    val joined = mrLines.joinToString("\n")
                    updatedAt = if (updatedAt.isBlank()) "$joined\n" else "${updatedAt.trimEnd()}\n$joined\n"
                }
            }
            val dynamicSingleAts = listOfNotNull(
                "public net.minecraft.server.MinecraftServer field_71310_m # anvilConverterForAnvilFile".takeIf { dynamicDimensions },
                "public net.minecraft.entity.Entity field_70146_Z # rand".takeIf { needsEntityRandAt },
                "public net.minecraft.entity.projectile.FishingBobberEntity field_146043_c # caughtEntity".takeIf { needsCaughtEntityAt },
                "public-f net.minecraft.inventory.container.WorkbenchContainer field_75160_f # craftResult".takeIf { needsCraftResultAt },
                "public-f net.minecraft.client.gui.screen.inventory.ContainerScreen field_147002_h # container".takeIf { needsContainerScreenContainerAt },
                "public-f net.minecraft.block.AbstractBlock field_149765_K # slipperiness".takeIf { needsSlipperinessAt },
                "public-f net.minecraft.client.Minecraft field_71417_B # mouseHelper".takeIf { needsMouseHelperAt },
                "public net.minecraft.tileentity.ChestTileEntity field_145986_n # prevLidAngle".takeIf { needsLidAngleAt },
                "public net.minecraft.tileentity.ChestTileEntity field_145989_m # lidAngle".takeIf { needsLidAngleAt },
                "public net.minecraft.tileentity.EnderChestTileEntity field_145975_i # prevLidAngle".takeIf { needsLidAngleAt },
                "public net.minecraft.tileentity.EnderChestTileEntity field_145972_a # lidAngle".takeIf { needsLidAngleAt },
                "public-f net.minecraft.tileentity.SignTileEntity field_145915_a # signText".takeIf { needsSignTextAt },
                "public-f net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher field_147559_m # renderers".takeIf { needsTeRenderersAt },
                "public net.minecraft.entity.projectile.AbstractArrowEntity field_70254_i # inGround".takeIf { needsArrowInGroundAt },
                "public-f net.minecraft.client.renderer.texture.AtlasTexture field_94252_e # mapUploadedSprites".takeIf { needsAtlasSpritesAt || modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.gui.screen.Screen field_230706_i_ # minecraft".takeIf { needsScreenMcAt },
                "public net.minecraft.world.server.ChunkManager func_223491_f()Ljava/lang/Iterable; # getLoadedChunksIterable".takeIf { needsWorldCompat || modelFluidCollected.needsWorldRecipeBridge },
                "public net.minecraft.entity.ai.goal.MeleeAttackGoal field_234037_i_ # swingCooldown".takeIf { needsMeleeCooldownAt },
                "public net.minecraft.client.gui.overlay.BossOverlayGui field_184060_g # mapBossInfos".takeIf { needsBossMapAt },
                "public net.minecraft.client.renderer.model.ModelRenderer\$ModelBox field_78254_i # quads".takeIf { needsModelBoxQuadsAt || modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.model.ModelRenderer\$TexturedQuad".takeIf { needsModelBoxQuadsAt || modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.model.ModelRenderer\$PositionTextureVertex".takeIf { needsModelBoxQuadsAt || modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.BufferBuilder field_179001_a # byteBuffer".takeIf { modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.BufferBuilder field_179006_k # drawMode".takeIf { modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.BufferBuilder field_178997_d # vertexCount".takeIf { modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.BufferBuilder field_227821_i_ # drawStates".takeIf { modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.BufferBuilder field_227822_j_ # drawStateIndex".takeIf { modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.BufferBuilder field_227823_k_ # renderedBytes".takeIf { modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.BufferBuilder field_227824_l_ # nextElementBytes".takeIf { modelFluidCollected.needsModelBridge },
                "public net.minecraft.client.renderer.BufferBuilder field_227825_m_ # uploadedBytes".takeIf { modelFluidCollected.needsModelBridge },
                "public-f net.minecraft.world.storage.MapData field_76203_h # mapDecorations".takeIf { needsMapDecorationsAt },
                "public net.minecraft.loot.StandaloneLootEntry field_216160_g # functions".takeIf { needsLootFunctionsAt },
                "public net.minecraft.loot.TableLootEntry field_186371_a # table".takeIf { needsLootTableFieldAt },
                "public net.minecraft.loot.functions.SetCount field_186568_a # countRange".takeIf { needsSetCountRangeAt },
                "public net.minecraft.client.particle.BubbleParticle <init>(Lnet/minecraft/client/world/ClientWorld;DDDDDD)V # <init>".takeIf { needsBubbleParticleAt },
            ).filter { it.substringAfter(' ').substringBefore(" #") !in updatedAt }
            if (dynamicSingleAts.isNotEmpty()) {
                val joined = dynamicSingleAts.joinToString("\n")
                updatedAt = if (updatedAt.isBlank()) "$joined\n" else "${updatedAt.trimEnd()}\n$joined\n"
            }
            val newReflectionAts = discoveredReflectionAts.filter {
                it.substringAfter(' ').substringBefore(" #") !in updatedAt
            }
            if (newReflectionAts.isNotEmpty()) {
                val joined = newReflectionAts.joinToString("\n")
                updatedAt = if (updatedAt.isBlank()) "$joined\n" else "${updatedAt.trimEnd()}\n$joined\n"
            }
            if (needsModelChickenAt && "field_78142_a" !in updatedAt) {
                val chickenLines = listOf(
                    "public-f net.minecraft.client.renderer.entity.model.ChickenModel field_78142_a # head",
                    "public-f net.minecraft.client.renderer.entity.model.ChickenModel field_78140_b # body",
                    "public-f net.minecraft.client.renderer.entity.model.ChickenModel field_78141_c # rightLeg",
                    "public-f net.minecraft.client.renderer.entity.model.ChickenModel field_78138_d # leftLeg",
                    "public-f net.minecraft.client.renderer.entity.model.ChickenModel field_78139_e # rightWing",
                    "public-f net.minecraft.client.renderer.entity.model.ChickenModel field_78136_f # leftWing",
                    "public-f net.minecraft.client.renderer.entity.model.ChickenModel field_78137_g # bill",
                    "public-f net.minecraft.client.renderer.entity.model.ChickenModel field_78143_h # chin",
                ).joinToString("\n")
                updatedAt = if (updatedAt.isBlank()) "$chickenLines\n" else "${updatedAt.trimEnd()}\n$chickenLines\n"
            }
            if (needsQuadrupedModelAt && "net.minecraft.client.renderer.entity.model.QuadrupedModel" !in updatedAt) {
                val quadLines = listOf(
                    "public-f net.minecraft.client.renderer.entity.model.QuadrupedModel field_78150_a # headModel",
                    "public-f net.minecraft.client.renderer.entity.model.QuadrupedModel field_78148_b # body",
                    "public-f net.minecraft.client.renderer.entity.model.QuadrupedModel field_78149_c # legBackRight",
                    "public-f net.minecraft.client.renderer.entity.model.QuadrupedModel field_78146_d # legBackLeft",
                    "public-f net.minecraft.client.renderer.entity.model.QuadrupedModel field_78147_e # legFrontRight",
                    "public-f net.minecraft.client.renderer.entity.model.QuadrupedModel field_78144_f # legFrontLeft",
                ).joinToString("\n")
                updatedAt = if (updatedAt.isBlank()) "$quadLines\n" else "${updatedAt.trimEnd()}\n$quadLines\n"
            }
            if (needsScreenButtonsAt && "field_230710_m_" !in updatedAt) {
                val screenLine = "public net.minecraft.client.gui.screen.Screen field_230710_m_ # buttons"
                updatedAt = if (updatedAt.isBlank()) "$screenLine\n" else "${updatedAt.trimEnd()}\n$screenLine\n"
            }
            if (needsIsterAt && "net.minecraft.item.Item ister" !in updatedAt) {
                val ruleLine = "public-f net.minecraft.item.Item ister"
                updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
            }
            if (needsItemGroupAt && "field_77701_a" !in updatedAt) {
                val ruleLine = "public-f net.minecraft.item.Item field_77701_a # group"
                updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
            }
            if (needsMaxStackSizeAt && "field_77777_bU" !in updatedAt) {
                val ruleLine = "public-f net.minecraft.item.Item field_77777_bU # maxStackSize"
                updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
            }
            if (needsMaxDamageAt && "field_77699_b" !in updatedAt) {
                val ruleLine = "public-f net.minecraft.item.Item field_77699_b # maxDamage"
                updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
            }
            if (needsFramebufferTexAt && "field_147617_g" !in updatedAt) {
                val ruleLine = "public-f net.minecraft.client.shader.Framebuffer field_147617_g # framebufferTexture"
                updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
            }
            if (needsWorkbenchCraftMatrixAt && "field_75162_e" !in updatedAt) {
                val ruleLine = "public-f net.minecraft.inventory.container.WorkbenchContainer field_75162_e # craftMatrix"
                updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
            }
            if (needsProfilerAt) {
                if ("field_219915_i" !in updatedAt) {
                    val ruleLine = "public-f net.minecraft.profiler.Profiler field_219915_i # currentSectionName"
                    updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
                }
                if ("field_219916_j" !in updatedAt) {
                    val ruleLine = "public-f net.minecraft.profiler.Profiler field_219916_j # tickStarted"
                    updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
                }
            }
            if (needsFireInfoAt && "func_180686_a" !in updatedAt) {
                val ruleLine = "public net.minecraft.block.FireBlock func_180686_a(Lnet/minecraft/block/Block;II)V # setFireInfo"
                updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
            }
            if (needsContainerListenersAt && "field_75149_d" !in updatedAt) {
                val ruleLine = "public net.minecraft.inventory.container.Container field_75149_d # listeners"
                updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
            }
            if (needsTextureHistoryAt) {
                if ("lastBlur" !in updatedAt) {
                    val ruleLine = "public-f net.minecraft.client.renderer.texture.Texture lastBlur"
                    updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
                }
                if ("lastMipmap" !in updatedAt) {
                    val ruleLine = "public-f net.minecraft.client.renderer.texture.Texture lastMipmap"
                    updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
                }
            }
            if (needsLootTableCtorAt && "net.minecraft.loot.LootTable <init>" !in updatedAt) {
                val ruleLine = "public net.minecraft.loot.LootTable <init>(Lnet/minecraft/loot/LootParameterSet;[Lnet/minecraft/loot/LootPool;[Lnet/minecraft/loot/functions/ILootFunction;)V # <init>"
                updatedAt = if (updatedAt.isBlank()) "$ruleLine\n" else "${updatedAt.trimEnd()}\n$ruleLine\n"
            }
            if (updatedAt != beforeAt) {
                changes += Change(atFile, 1, "Update META-INF/accesstransformer.cfg for 1.16.5 field access", beforeAt, updatedAt, Confidence.HIGH, RULE_SUBSYSTEM_CONTRACTS)
                if (apply) {
                    Files.createDirectories(atFile.parent)
                    Files.writeString(atFile, updatedAt, UTF_8)
                }
            }
        }

        return PassResult(name, changes, errors)
    }

    private fun buildImportedSimpleMap(cu: CompilationUnit): Map<String, String> {
        val explicit = cu.imports
            .filter { !it.isStatic && !it.isAsterisk }
            .associate { it.name.identifier to it.nameAsString }
        val result = LinkedHashMap<String, String>()
        for (imp in cu.imports) {
            if (imp.isStatic || !imp.isAsterisk) continue
            val pkg = imp.nameAsString
            for (fqn in Forge1122TypeAndMemberMap.fqnRenames.keys) {
                if (fqn.substringBeforeLast('.', "") == pkg) {
                    result.putIfAbsent(fqn.substringAfterLast('.'), fqn)
                }
            }
        }
        result.putAll(explicit)
        return result
    }

    private fun collectResolvedTypeEdits(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
    ): List<Pair<ClassOrInterfaceType, String>> {
        val importedBySimple = buildImportedSimpleMap(cu)
        val result = mutableListOf<Pair<ClassOrInterfaceType, String>>()
        for (type in cu.findAll(ClassOrInterfaceType::class.java)) {
            val resolvedFqn = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
                ?: if (type.scope.isPresent) {
                    val sc = type.scope.get().nameWithScope
                    val expanded = importedBySimple[sc]?.let { "$it.${type.nameAsString}" }
                    val full = type.nameWithScope
                    when {
                        expanded != null && expanded in Forge1122TypeAndMemberMap.fqnRenames -> expanded
                        full in Forge1122TypeAndMemberMap.fqnRenames -> full
                        else -> null
                    }
                } else {
                    importedBySimple[type.nameAsString]
                }
            if (resolvedFqn != null) {
                val target = if (resolvedFqn == "net.minecraft.util.EnumParticleTypes") {
                    "net.minecraft.particles.IParticleData"
                } else {
                    Forge1122TypeAndMemberMap.renameFqn(resolvedFqn)
                }
                if (target != resolvedFqn) {
                    result += type to target
                }
            }
        }
        return result
    }

    private fun collectProjectSubtypes(
        units: List<CompilationUnit>,
        seeds: Set<String>,
        sdkBaseFqn: String,
        sdkContext: Forge1122SdkContext?,
        includeInterfaces: Boolean = false,
    ): Set<String> {
        val supersByClass = LinkedHashMap<String, List<String>>()
        for (cu in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                if (cls.isInterface) continue
                val flatFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
                val fullFqn = cls.fullyQualifiedName.orElse(flatFqn)
                val rawList = cls.extendedTypes + if (includeInterfaces) cls.implementedTypes else emptyList()
                val mappedSupers = rawList.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
                supersByClass[fullFqn] = mappedSupers
                if (flatFqn != fullFqn) {
                    supersByClass.putIfAbsent(flatFqn, mappedSupers)
                }
            }
        }
        val result = linkedSetOf<String>()
        var changed = true
        while (changed) {
            changed = false
            for ((fqn, supers) in supersByClass) {
                if (fqn in result) continue
                val matches = supers.any { s ->
                    s in seeds ||
                        s in result ||
                        sdkContext?.sourceIndex?.isSubtype(s, sdkBaseFqn) == true ||
                        sdkContext?.targetIndex?.isSubtype(s, sdkBaseFqn) == true
                }
                if (matches) {
                    result += fqn
                    changed = true
                }
            }
        }
        return result
    }

    private fun collectResolvedFieldEdits(
        cu: CompilationUnit,
        importedBySimple: Map<String, String>,
    ): List<Pair<FieldAccessExpr, String>> {
        val result = mutableListOf<Pair<FieldAccessExpr, String>>()
        for (field in cu.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString !in Forge1122TypeAndMemberMap.constantFieldRenameNames) continue
            val ownerFqn = runCatching { field.resolve().asField().declaringType().qualifiedName }.getOrNull()
                ?: run {
                    val scopeStr = field.scope.toString()
                    importedBySimple[scopeStr] ?: if ('.' in scopeStr) scopeStr else null
                }
                ?: continue
            val newFieldName = Forge1122TypeAndMemberMap.constantFieldRenames[ownerFqn to field.nameAsString] ?: continue
            if (newFieldName != field.nameAsString) {
                result += field to newFieldName
            }
        }
        return result
    }

    private fun collectResolvedMethodEdits(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
        importedBySimple: Map<String, String>,
    ): List<Pair<MethodCallExpr, String>> {
        val result = mutableListOf<Pair<MethodCallExpr, String>>()
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in Forge1122TypeAndMemberMap.methodRenameNames) continue
            val ownerFqn = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                ?: inferMethodOwnerFqn(cu, call, importedBySimple)
                ?: continue
            val candidates = if (sdkContext != null) {
                sdkContext.sourceIndex.ancestors(ownerFqn)
            } else {
                listOf(ownerFqn)
            }
            val newName = candidates.firstNotNullOfOrNull { owner ->
                Forge1122TypeAndMemberMap.methodRenamesByOwner[owner to call.nameAsString]
            } ?: continue
            if (call.nameAsString == "spawnEntity" && newName == "addEntity" && call.arguments.size == 1 &&
                call.scope.map { it.toString() !in setOf("this", "super") }.orElse(false)
            ) {
                continue
            }
            if (newName != call.nameAsString) {
                result += call to newName
            }
        }
        return result
    }

    private fun inferMethodOwnerFqn(
        cu: CompilationUnit,
        call: MethodCallExpr,
        importedBySimple: Map<String, String>,
    ): String? {
        val scope = call.scope.orElse(null)
        if (scope == null || scope.toString() == "this" || scope.toString() == "super") {
            val cls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                ?: return null
            val firstSuper = cls.extendedTypes.firstOrNull() ?: return null
            return importedBySimple[firstSuper.nameAsString]
                ?: Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, firstSuper)
        }
        val resolvedScope = runCatching { scope.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
        if (resolvedScope != null) return resolvedScope
        // Fallback for chained `.getTagCompound().hasKey(...)` when getTagCompound wasn't yet renamed in 1.16 context
        if (scope is MethodCallExpr && scope.nameAsString in setOf("getTagCompound", "getTag", "getCompoundTag", "getCompound")) {
            return "net.minecraft.nbt.NBTTagCompound"
        }
        val scopeStr = scope.toString()
        importedBySimple[scopeStr]?.let { return it }
        if ('.' in scopeStr) return scopeStr
        // Check local/param/field declarations in enclosing method or class
        val simpleVar = scopeStr.substringAfterLast('.')
        val method = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
        val paramType = method?.parameters?.firstOrNull { it.nameAsString == simpleVar }?.typeAsString
            ?: method?.body?.orElse(null)?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                ?.firstOrNull { it.nameAsString == simpleVar }?.typeAsString
            ?: call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                ?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == simpleVar }?.typeAsString
        if (paramType != null) {
            return importedBySimple[paramType] ?: Forge1122TypeAndMemberMap.fqnRenames.entries.firstOrNull {
                it.key.substringAfterLast('.') == paramType || it.value.substringAfterLast('.') == paramType
            }?.key
        }
        return null
    }

    private fun rewriteMethodDeclarationOverrides(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
        projectEntityFqns: Set<String> = emptySet(),
        projectSoundFqns: Set<String> = emptySet(),
        projectParticleFqns: Set<String> = emptySet(),
        projectTickableClassFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val overrideRenames = mapOf(
            "onUpdate" to listOf("net.minecraft.entity.Entity" to "tick", "net.minecraft.client.particle.Particle" to "tick"),
            "onLivingUpdate" to listOf("net.minecraft.entity.EntityLivingBase" to "livingTick"),
            "onUpdateMoveHelper" to listOf("net.minecraft.entity.ai.EntityMoveHelper" to "tick"),
            "playLivingSound" to listOf("net.minecraft.entity.EntityLiving" to "playAmbientSound"),
            "updateTask" to listOf("net.minecraft.entity.ai.EntityAIBase" to "tick"),
            "update" to listOf(
                "net.minecraft.client.audio.MovingSound" to "tick",
                "net.minecraft.client.audio.TickableSound" to "tick",
                "net.minecraft.util.ITickable" to "tick",
                "net.minecraft.tileentity.ITickableTileEntity" to "tick",
            ),
            "createCopy" to listOf(
                "net.minecraft.util.text.StringTextComponent" to "copyRaw",
                "net.minecraft.util.text.TextComponentString" to "copyRaw",
                "net.minecraft.util.text.TextComponentBase" to "copyRaw",
                "net.minecraft.util.text.TranslationTextComponent" to "copyRaw",
                "net.minecraft.util.text.TextComponent" to "copyRaw",
                "net.minecraft.util.text.IFormattableTextComponent" to "copyRaw",
            ),
        )
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
            val superFqns = cls.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
            val ancestors = buildSet {
                if (clsFqn in projectEntityFqns) {
                    add("net.minecraft.entity.Entity")
                    add("net.minecraft.entity.EntityLivingBase")
                    add("net.minecraft.entity.EntityLiving")
                }
                if (clsFqn in projectSoundFqns) {
                    add("net.minecraft.client.audio.MovingSound")
                    add("net.minecraft.client.audio.TickableSound")
                }
                if (clsFqn in projectParticleFqns) {
                    add("net.minecraft.client.particle.Particle")
                }
                if (clsFqn in projectTickableClassFqns ||
                    cls.implementedTypes.any { it.nameAsString in setOf("ITickable", "ITickableTileEntity", "ITickableSound") }
                ) {
                    add("net.minecraft.util.ITickable")
                    add("net.minecraft.tileentity.ITickableTileEntity")
                }
                for (s in superFqns) {
                    add(s)
                    if (s in projectEntityFqns) {
                        add("net.minecraft.entity.Entity")
                        add("net.minecraft.entity.EntityLivingBase")
                        add("net.minecraft.entity.EntityLiving")
                    }
                    if (s in projectSoundFqns) {
                        add("net.minecraft.client.audio.MovingSound")
                        add("net.minecraft.client.audio.TickableSound")
                    }
                    if (s in projectParticleFqns) {
                        add("net.minecraft.client.particle.Particle")
                    }
                    if (s in projectTickableClassFqns) {
                        add("net.minecraft.util.ITickable")
                        add("net.minecraft.tileentity.ITickableTileEntity")
                    }
                    sdkContext?.sourceIndex?.ancestors(s)?.let(::addAll)
                }
            }
            val isTickableSoundSub = clsFqn in projectSoundFqns ||
                "net.minecraft.client.audio.MovingSound" in ancestors ||
                "net.minecraft.client.audio.TickableSound" in ancestors ||
                matchesKnownOwner(superFqns, "net.minecraft.client.audio.MovingSound") ||
                matchesKnownOwner(superFqns, "net.minecraft.client.audio.TickableSound")
            if (isTickableSoundSub) {
                for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.scope is com.github.javaparser.ast.expr.ThisExpr && fa.nameAsString in setOf("xPosF", "yPosF", "zPosF")) {
                        val mapped = when (fa.nameAsString) {
                            "xPosF" -> "x"
                            "yPosF" -> "y"
                            else -> "z"
                        }
                        fa.replace(StaticJavaParser.parseExpression("super.$mapped"))
                        changed = true
                    }
                }
                for (ne in cls.findAll(NameExpr::class.java).toList()) {
                    val p = ne.parentNode.orElse(null)
                    if (p is MethodCallExpr && p.name === ne) continue
                    if (p is FieldAccessExpr && p.name === ne) continue
                    if (ne.nameAsString in setOf("xPosF", "yPosF", "zPosF")) {
                        val mapped = when (ne.nameAsString) {
                            "xPosF" -> "x"
                            "yPosF" -> "y"
                            else -> "z"
                        }
                        ne.replace(StaticJavaParser.parseExpression("super.$mapped"))
                        changed = true
                    }
                }
            }
            for (method in cls.methods.toList()) {
                if (method.findCompilationUnit().isEmpty) continue
                if (cls.implementedTypes.any { it.nameAsString == "ISound" || it.nameWithScope == "net.minecraft.client.audio.ISound" } &&
                    method.parameters.isEmpty() && method.nameAsString in setOf("getXPosF", "getYPosF", "getZPosF")
                ) {
                    val mapped = when (method.nameAsString) {
                        "getXPosF" -> "getX"
                        "getYPosF" -> "getY"
                        else -> "getZ"
                    }
                    method.setName(mapped)
                    if (method.typeAsString == "float") method.setType("double")
                    changed = true
                    continue
                }
                if (cls.extendedTypes.any { it.nameAsString in setOf("InventoryCrafting", "CraftingInventory") } &&
                    method.nameAsString in setOf("getStackInRowAndColumn", "getName", "getDisplayName", "hasCustomName")
                ) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                if (clsFqn in projectEntityFqns && method.nameAsString == "getParts" && method.parameters.isEmpty() && method.typeAsString in setOf("Entity[]", "net.minecraft.entity.Entity[]")) {
                    method.setType("net.minecraftforge.entity.PartEntity<?>[]")
                    if (cls.methods.none { it.nameAsString == "isMultipartEntity" && it.parameters.isEmpty() }) {
                        cls.addMember(StaticJavaParser.parseBodyDeclaration("@Override public boolean isMultipartEntity() { net.minecraftforge.entity.PartEntity<?>[] p = this.getParts(); return p != null && p.length > 0; }"))
                    }
                    changed = true
                    continue
                }
                if (!method.parameters.isEmpty()) continue
                val rules = overrideRenames[method.nameAsString] ?: continue
                val targetName = rules.firstOrNull { (reqOwner, _) ->
                    reqOwner in ancestors || matchesKnownOwner(superFqns, reqOwner)
                }?.second ?: continue
                if (method.nameAsString != targetName) {
                    val conflictingTarget = cls.methods.firstOrNull { it !== method && it.nameAsString == targetName && it.parameters.isEmpty() }
                    method.setName(targetName)
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString in overrideRenames.keys && it.arguments.isEmpty() && it.scope.map { s -> s is com.github.javaparser.ast.expr.SuperExpr }.orElse(false) }
                        .forEach { sup ->
                            val superTarget = overrideRenames[sup.nameAsString]?.firstOrNull { (reqOwner, _) ->
                                reqOwner in ancestors || matchesKnownOwner(superFqns, reqOwner)
                            }?.second
                            if (superTarget != null) sup.setName(superTarget)
                        }
                    if (conflictingTarget != null) {
                        val mergedBody = method.body.orElse(null)
                        conflictingTarget.body.ifPresent { extraBody ->
                            if (mergedBody != null) {
                                extraBody.statements.forEach { mergedBody.addStatement(it.clone()) }
                            }
                        }
                        conflictingTarget.remove()
                    }
                    changed = true
                }
            }
        }
        return changed
    }

    private fun matchesKnownOwner(superFqns: List<String>, reqOwner: String): Boolean = when (reqOwner) {
        "net.minecraft.entity.Entity", "net.minecraft.entity.EntityLivingBase", "net.minecraft.entity.EntityLiving" ->
            superFqns.any { it in Forge1122EntityAndRenderRewriter.knownEntityBaseClasses || it.startsWith("net.minecraft.entity.") }
        "net.minecraft.entity.ai.EntityMoveHelper" ->
            superFqns.any { it in setOf("net.minecraft.entity.ai.EntityMoveHelper", "net.minecraft.entity.ai.controller.MovementController", "EntityMoveHelper", "MovementController") }
        "net.minecraft.entity.ai.EntityAIBase" ->
            superFqns.any { it in setOf("net.minecraft.entity.ai.EntityAIBase", "net.minecraft.entity.ai.goal.Goal", "EntityAIBase", "Goal") }
        "net.minecraft.client.particle.Particle" ->
            superFqns.any { it in setOf("net.minecraft.client.particle.Particle", "net.minecraft.client.particle.SpriteTexturedParticle", "Particle", "SpriteTexturedParticle") }
        else -> false
    }

    private fun collectProjectStringConstants(units: List<CompilationUnit>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (cu in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (field in cu.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)) {
                if (!field.isStatic || !field.isFinal || field.commonType.asString().substringAfterLast('.') != "String") continue
                val cls = field.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null) ?: continue
                val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
                for (v in field.variables) {
                    val init = v.initializer.orElse(null) as? com.github.javaparser.ast.expr.StringLiteralExpr ?: continue
                    val value = init.asString()
                    out["$clsFqn.${v.nameAsString}"] = value
                    out["${cls.nameAsString}.${v.nameAsString}"] = value
                }
            }
        }
        return out
    }

    private fun collectEventSubscriberGameObjects(
        units: List<CompilationUnit>,
        gameObjectFqns: Set<String>,
    ): Set<String> {
        val out = LinkedHashSet<String>()
        for (cu in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                if (cls.isInterface) continue
                val fqn = cls.fullyQualifiedName.orElse(if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}")
                val isGameObj = fqn in gameObjectFqns || cls.extendedTypes.any { it.nameAsString in setOf("Enchantment", "Item", "Block", "TileEntity", "Entity") }
                if (!isGameObj) continue
                val hasSubscriber = cls.methods.any { m ->
                    !m.isStatic && m.parameters.size == 1 &&
                        m.annotations.any { a -> a.nameAsString == "SubscribeEvent" || a.nameAsString.endsWith(".SubscribeEvent") }
                }
                if (hasSubscriber) out += fqn
            }
        }
        return out
    }

    private fun isModBusEventType(cu: CompilationUnit, paramType: com.github.javaparser.ast.type.Type): Boolean {
        val modBusSimpleNames = setOf(
            "RegistryEvent",
            "Register",
            "NewRegistry",
            "ModelRegistryEvent",
            "TextureStitchEvent",
            "ColorHandlerEvent",
            "ParticleFactoryRegisterEvent",
            "ModelBakeEvent",
            "EntityAttributeCreationEvent",
            "EntityAttributeModificationEvent",
            "FMLClientSetupEvent",
            "FMLCommonSetupEvent",
            "FMLDedicatedServerSetupEvent",
            "FMLLoadCompleteEvent",
            "InterModEnqueueEvent",
            "InterModProcessEvent",
            "GatherDataEvent",
            "ModConfigEvent",
        )
        val fqn = if (paramType is ClassOrInterfaceType) {
            Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, paramType)
        } else {
            paramType.asString()
        }
        val head = fqn.substringBefore('<')
        val simple = head.substringAfterLast('.')
        if ("MissingMappings" in head) return false
        if (simple in modBusSimpleNames) return true
        if ("RegistryEvent." in head || "TextureStitchEvent." in head || "ColorHandlerEvent." in head || "ModConfig." in head) return true
        return head.startsWith("net.minecraftforge.event.RegistryEvent") ||
            head.startsWith("net.minecraftforge.client.event.TextureStitchEvent") ||
            head.startsWith("net.minecraftforge.client.event.ColorHandlerEvent")
    }

    private fun collectEventBusSubscriberKinds(units: List<CompilationUnit>): Triple<Set<String>, Set<String>, Set<String>> {
        val parentsByCls = LinkedHashMap<String, MutableList<String>>()
        val childrenByCls = LinkedHashMap<String, MutableList<String>>()
        val ownModBusCount = LinkedHashMap<String, Int>()
        val ownForgeBusCount = LinkedHashMap<String, Int>()
        val staticBusAnnotatedFqns = LinkedHashSet<String>()
        val simpleToFqns = LinkedHashMap<String, MutableSet<String>>()

        for (cu in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                if (cls.isInterface) continue
                val fqn = cls.fullyQualifiedName.orElse(if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}")
                simpleToFqns.getOrPut(cls.nameAsString) { LinkedHashSet() } += fqn
                if (cls.nameAsString in setOf("ModporterModBusRegistrations", "ModporterModBusSubscriber") ||
                    cls.annotations.any {
                        val n = it.nameAsString
                        n == "EventBusSubscriber" || n == "Mod.EventBusSubscriber" || n.endsWith(".Mod.EventBusSubscriber")
                    }
                ) {
                    staticBusAnnotatedFqns += fqn
                }
                for (ext in cls.extendedTypes) {
                    val pFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext)
                    parentsByCls.getOrPut(fqn) { ArrayList() } += pFqn
                    childrenByCls.getOrPut(pFqn) { ArrayList() } += fqn
                }
                for (m in cls.methods) {
                    if (m.parameters.size != 1) continue
                    val hasSub = m.annotations.any { it.nameAsString == "SubscribeEvent" || it.nameAsString.endsWith(".SubscribeEvent") }
                    if (!hasSub) continue
                    if (isModBusEventType(cu, m.getParameter(0).type)) {
                        ownModBusCount[fqn] = (ownModBusCount[fqn] ?: 0) + 1
                    } else {
                        ownForgeBusCount[fqn] = (ownForgeBusCount[fqn] ?: 0) + 1
                    }
                }
            }
        }
        // Resolve simple-name inheritance edges
        for ((fqn, ps) in parentsByCls) {
            for (p in ps.toList()) {
                if ('.' !in p) {
                    simpleToFqns[p]?.singleOrNull()?.let { resolved ->
                        if (resolved != p) {
                            ps += resolved
                            childrenByCls.getOrPut(resolved) { ArrayList() } += fqn
                        }
                    }
                }
            }
        }
        fun collectAncestors(start: String): Set<String> {
            val res = LinkedHashSet<String>()
            val q = ArrayDeque<String>()
            q.add(start)
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                if (!res.add(cur)) continue
                parentsByCls[cur]?.forEach { q.add(it) }
            }
            return res
        }
        fun collectDescendants(start: String): Set<String> {
            val res = LinkedHashSet<String>()
            val q = ArrayDeque<String>()
            q.add(start)
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                if (!res.add(cur)) continue
                childrenByCls[cur]?.forEach { q.add(it) }
            }
            return res
        }

        val pureModBus = LinkedHashSet<String>()
        val mixedBus = LinkedHashSet<String>()
        val withOwnHandlers = LinkedHashSet<String>()
        for (fqn in parentsByCls.keys + ownModBusCount.keys + ownForgeBusCount.keys + childrenByCls.keys) {
            val family = collectAncestors(fqn) + collectDescendants(fqn)
            val totalMod = family.sumOf { ownModBusCount[it] ?: 0 }
            val totalForge = family.sumOf { ownForgeBusCount[it] ?: 0 }
            if (totalMod > 0 && totalForge == 0) {
                pureModBus += fqn
            } else if (totalMod > 0 && totalForge > 0 && fqn !in staticBusAnnotatedFqns) {
                mixedBus += fqn
                if ((ownModBusCount[fqn] ?: 0) + (ownForgeBusCount[fqn] ?: 0) > 0) {
                    withOwnHandlers += fqn
                }
            }
        }
        return Triple(pureModBus, mixedBus, withOwnHandlers)
    }

    private fun generateMixedBusEventAdapters(
        cu: CompilationUnit,
        mixedBusSubscriberFqns: Set<String>,
        mixedBusWithOwnHandlersFqns: Set<String>,
    ): Boolean {
        if (mixedBusSubscriberFqns.isEmpty()) return false
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        var changed = false
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val fqn = cls.fullyQualifiedName.orElse(if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}")
            if (fqn !in mixedBusSubscriberFqns) continue
            if (cls.methods.any { it.nameAsString == "modporterRegisterSplitEventBuses" && it.parameters.isEmpty() }) continue

            val subMethods = cls.methods.filter { m ->
                m.parameters.size == 1 &&
                    m.annotations.any { a -> a.nameAsString == "SubscribeEvent" || a.nameAsString.endsWith(".SubscribeEvent") }
            }
            val modMethods = subMethods.filter { isModBusEventType(cu, it.getParameter(0).type) }
            val forgeMethods = subMethods.filterNot { isModBusEventType(cu, it.getParameter(0).type) }
            if (modMethods.isEmpty() && forgeMethods.isEmpty()) continue

            // Ensure class and any enclosing type are public so ASMEventHandler in external package can load the adapter class
            var walk: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration? = cls
            while (walk != null) {
                if (!walk.isPublic) {
                    walk.removeModifier(
                        com.github.javaparser.ast.Modifier.Keyword.PRIVATE,
                        com.github.javaparser.ast.Modifier.Keyword.PROTECTED,
                    )
                    walk.addModifier(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                    changed = true
                }
                walk = walk.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
            }

            val hasMixedSuper = cls.extendedTypes.any { ext ->
                val pFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext)
                pFqn in mixedBusWithOwnHandlersFqns
            }
            val isNonStaticInner = cls.isNestedType && !cls.isStatic
            val rawSelfSuppress = if (cls.typeParameters.isNotEmpty()) "@SuppressWarnings({\"unchecked\", \"rawtypes\"}) " else ""

            fun emitAdapterClass(
                adapterName: String,
                methods: List<com.github.javaparser.ast.body.MethodDeclaration>,
            ) {
                val usedNames = HashSet<String>()
                val methodDecls = methods.joinToString("\n        ") { m ->
                    var fwdName = m.nameAsString
                    var suffix = 1
                    while (!usedNames.add(fwdName)) {
                        fwdName = "${m.nameAsString}_$suffix"
                        suffix++
                    }
                    val annStr = m.annotations
                        .filter { a ->
                            val n = a.nameAsString
                            n == "SubscribeEvent" || n.endsWith(".SubscribeEvent") ||
                                n == "OnlyIn" || n.endsWith(".OnlyIn")
                        }
                        .joinToString(" ") { it.toString() }
                    val p = m.getParameter(0)
                    val recv = when {
                        m.isStatic -> cls.nameAsString
                        isNonStaticInner -> "${cls.nameAsString}.this"
                        else -> "modporterSelf"
                    }
                    val throwsClause = if (m.thrownExceptions.isNonEmpty) {
                        " throws " + m.thrownExceptions.joinToString(", ") { it.toString() }
                    } else {
                        ""
                    }
                    "$annStr public void $fwdName(${p.type} ${p.nameAsString})$throwsClause { $recv.${m.nameAsString}(${p.nameAsString}); }"
                }
                val bodyDecl = if (isNonStaticInner) {
                    """
                    ${rawSelfSuppress}public final class $adapterName {
                        $methodDecls
                    }
                    """.trimIndent()
                } else {
                    """
                    ${rawSelfSuppress}public static final class $adapterName {
                        private final ${cls.nameAsString} modporterSelf;
                        public $adapterName(${cls.nameAsString} modporterSelf) {
                            this.modporterSelf = modporterSelf;
                        }
                        $methodDecls
                    }
                    """.trimIndent()
                }
                cls.addMember(StaticJavaParser.parseBodyDeclaration(bodyDecl))
            }

            if (forgeMethods.isNotEmpty()) {
                emitAdapterClass("ModporterForgeEventAdapter", forgeMethods)
                if (cls.fields.none { f -> f.variables.any { it.nameAsString == "modporterForgeEventListener" } }) {
                    cls.addField(
                        "Object",
                        "modporterForgeEventListener",
                        com.github.javaparser.ast.Modifier.Keyword.PRIVATE,
                        com.github.javaparser.ast.Modifier.Keyword.TRANSIENT,
                    )
                }
                val newExpr = if (isNonStaticInner) "new ModporterForgeEventAdapter()" else "new ModporterForgeEventAdapter(this)"
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        """
                        public Object modporterAsForgeEventListener() {
                            if (this.modporterForgeEventListener == null) {
                                this.modporterForgeEventListener = $newExpr;
                            }
                            return this.modporterForgeEventListener;
                        }
                        """.trimIndent()
                    )
                )
            }

            if (modMethods.isNotEmpty()) {
                emitAdapterClass("ModporterModBusEventAdapter", modMethods)
                if (cls.fields.none { f -> f.variables.any { it.nameAsString == "modporterModBusEventListener" } }) {
                    cls.addField(
                        "Object",
                        "modporterModBusEventListener",
                        com.github.javaparser.ast.Modifier.Keyword.PRIVATE,
                        com.github.javaparser.ast.Modifier.Keyword.TRANSIENT,
                    )
                }
                val newExpr = if (isNonStaticInner) "new ModporterModBusEventAdapter()" else "new ModporterModBusEventAdapter(this)"
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        """
                        public Object modporterAsModBusEventListener() {
                            if (this.modporterModBusEventListener == null) {
                                this.modporterModBusEventListener = $newExpr;
                            }
                            return this.modporterModBusEventListener;
                        }
                        """.trimIndent()
                    )
                )
            }

            val regLines = ArrayList<String>()
            val unregLines = ArrayList<String>()
            if (hasMixedSuper) {
                regLines += "super.modporterRegisterSplitEventBuses();"
                unregLines += "super.modporterUnregisterSplitEventBuses();"
            }
            if (forgeMethods.isNotEmpty()) {
                regLines += "net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(this.modporterAsForgeEventListener());"
                unregLines += "if (this.modporterForgeEventListener != null) { net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(this.modporterForgeEventListener); }"
            }
            if (modMethods.isNotEmpty()) {
                regLines += "if (net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get() != null) { net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().register(this.modporterAsModBusEventListener()); }"
                unregLines += "if (this.modporterModBusEventListener != null && net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get() != null) { net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().unregister(this.modporterModBusEventListener); }"
            }
            cls.addMember(
                StaticJavaParser.parseBodyDeclaration(
                    """
                    public void modporterRegisterSplitEventBuses() {
                        ${regLines.joinToString("\n                        ")}
                    }
                    """.trimIndent()
                )
            )
            cls.addMember(
                StaticJavaParser.parseBodyDeclaration(
                    """
                    public void modporterUnregisterSplitEventBuses() {
                        ${unregLines.joinToString("\n                        ")}
                    }
                    """.trimIndent()
                )
            )
            changed = true
        }
        return changed
    }

    private fun normalizeFillStateContainers(
        cu: CompilationUnit,
        projectClassSupers: Map<String, List<String>>,
    ): Boolean {
        val vanillaSuperProps: Map<String, Set<String>> = mapOf(
            "net.minecraft.block.SlabBlock" to setOf("TYPE", "WATERLOGGED"),
            "net.minecraft.block.LeavesBlock" to setOf("DISTANCE", "PERSISTENT"),
            "net.minecraft.block.RotatedPillarBlock" to setOf("AXIS"),
            "net.minecraft.block.StairsBlock" to setOf("FACING", "HALF", "SHAPE", "WATERLOGGED"),
            "net.minecraft.block.FenceBlock" to setOf("NORTH", "EAST", "SOUTH", "WEST", "WATERLOGGED"),
            "net.minecraft.block.PaneBlock" to setOf("NORTH", "EAST", "SOUTH", "WEST", "WATERLOGGED"),
            "net.minecraft.block.WallBlock" to setOf("UP", "WALL_HEIGHT_NORTH", "WALL_HEIGHT_EAST", "WALL_HEIGHT_SOUTH", "WALL_HEIGHT_WEST", "WATERLOGGED"),
            "net.minecraft.block.TrapDoorBlock" to setOf("HORIZONTAL_FACING", "OPEN", "HALF", "POWERED", "WATERLOGGED"),
            "net.minecraft.block.DoorBlock" to setOf("FACING", "OPEN", "HINGE", "POWERED", "HALF"),
            "net.minecraft.block.FenceGateBlock" to setOf("HORIZONTAL_FACING", "OPEN", "POWERED", "IN_WALL"),
            "net.minecraft.block.LadderBlock" to setOf("FACING", "WATERLOGGED"),
            "net.minecraft.block.ChestBlock" to setOf("FACING", "TYPE", "WATERLOGGED"),
            "net.minecraft.block.FireBlock" to setOf("AGE", "NORTH", "EAST", "SOUTH", "WEST", "UP"),
            "net.minecraft.block.SaplingBlock" to setOf("STAGE"),
            "net.minecraft.block.PressurePlateBlock" to setOf("POWERED"),
            "net.minecraft.block.WeightedPressurePlateBlock" to setOf("POWER"),
            "net.minecraft.block.AbstractButtonBlock" to setOf("FACE", "HORIZONTAL_FACING", "POWERED"),
            "net.minecraft.block.WoodButtonBlock" to setOf("FACE", "HORIZONTAL_FACING", "POWERED"),
            "net.minecraft.block.StoneButtonBlock" to setOf("FACE", "HORIZONTAL_FACING", "POWERED"),
            "net.minecraft.block.StandingSignBlock" to setOf("ROTATION", "WATERLOGGED"),
            "net.minecraft.block.WallSignBlock" to setOf("FACING", "WATERLOGGED"),
            "ModporterLegacyFluids.BlockFluidClassic" to setOf("LEVEL"),
        )
        var changed = false
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val method = cls.methods.firstOrNull {
                it.nameAsString == "fillStateContainer" && it.parameters.size == 1 && it.body.isPresent
            } ?: continue
            val paramName = method.getParameter(0).nameAsString
            val body = method.body.get()
            val ownDeclaredFields = cls.fields.flatMap { it.variables }.mapTo(HashSet()) { it.nameAsString }

            val superProps = LinkedHashSet<String>()
            val visited = HashSet<String>()
            val queue = ArrayDeque<String>()
            cls.extendedTypes.forEach { queue.add(Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it)) }
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                val renamed = Forge1122TypeAndMemberMap.renameFqn(cur)
                vanillaSuperProps[cur]?.let { superProps += it }
                vanillaSuperProps[renamed]?.let { superProps += it }
                projectClassSupers[cur]?.forEach { queue.add(it) }
                if (renamed != cur) projectClassSupers[renamed]?.forEach { queue.add(it) }
            }

            val alreadyCallsSuper = body.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "fillStateContainer" && it.scope.map { s -> s.toString() == "super" }.orElse(false)
            }
            val stripSuperProps = superProps.isNotEmpty() && !alreadyCallsSuper

            fun shouldDropProp(expr: com.github.javaparser.ast.expr.Expression): Boolean {
                if (!stripSuperProps) return false
                val s = expr.toString().trim()
                val propSimple = s.substringAfterLast('.')
                val ownerPart = s.substringBeforeLast('.', "")
                return propSimple in superProps && ((ownerPart.isNotEmpty() && ownerPart != cls.nameAsString) || propSimple !in ownDeclaredFields)
            }

            for (addCall in body.findAll(MethodCallExpr::class.java).toList()) {
                if (addCall.findCompilationUnit().isEmpty) continue
                if (addCall.nameAsString != "add" || !addCall.scope.map { it.toString() == paramName }.orElse(false)) continue
                val seen = HashSet<String>()
                val newArgs = NodeList<com.github.javaparser.ast.expr.Expression>()
                var mutatedArgs = false
                for (arg in addCall.arguments) {
                    if (arg is com.github.javaparser.ast.expr.ArrayCreationExpr && arg.initializer.isPresent) {
                        val init = arg.initializer.get()
                        val kept = NodeList<com.github.javaparser.ast.expr.Expression>()
                        var arrMutated = false
                        for (el in init.values) {
                            val norm = el.toString().replace(Regex("\\s+"), "")
                            if (shouldDropProp(el) || !seen.add(norm)) {
                                arrMutated = true
                            } else {
                                kept.add(el.clone())
                            }
                        }
                        if (arrMutated) mutatedArgs = true
                        if (kept.isNotEmpty()) {
                            if (arrMutated) init.setValues(kept)
                            newArgs.add(arg)
                        } else {
                            mutatedArgs = true
                        }
                    } else {
                        val norm = arg.toString().replace(Regex("\\s+"), "")
                        if (shouldDropProp(arg) || !seen.add(norm)) {
                            mutatedArgs = true
                        } else {
                            newArgs.add(arg)
                        }
                    }
                }
                if (mutatedArgs) {
                    addCall.setArguments(newArgs)
                    changed = true
                }
                if (addCall.arguments.isEmpty()) {
                    val stmt = addCall.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === addCall) {
                        if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                            stmt.remove()
                        } else {
                            stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                        }
                        changed = true
                    }
                }
            }

            if (stripSuperProps) {
                body.addStatement(0, StaticJavaParser.parseStatement("super.fillStateContainer($paramName);"))
                changed = true
            }
        }
        return changed
    }

    private fun collectProjectFieldTypeFqns(units: List<CompilationUnit>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (cu in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (field in cu.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)) {
                val ft = field.elementType as? ClassOrInterfaceType ?: continue
                val chainTypes = generateSequence(field.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null)) { t ->
                    t.parentNode.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*>
                }.toList().reversed()
                if (chainTypes.isEmpty()) continue
                val resolvedBoundType = if (!ft.scope.isPresent) {
                    chainTypes.asReversed().firstNotNullOfOrNull { td ->
                        (td as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration)
                            ?.typeParameters
                            ?.firstOrNull { it.nameAsString == ft.nameAsString }
                            ?.typeBound
                            ?.firstOrNull()
                    }
                } else null
                val fqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, resolvedBoundType ?: ft)
                val chain = chainTypes.map { it.nameAsString }
                val shortChain = chain.joinToString(".")
                val fullChain = if (pkg.isEmpty()) shortChain else "$pkg.$shortChain"
                for (v in field.variables) {
                    out["$fullChain.${v.nameAsString}"] = fqn
                    out["$shortChain.${v.nameAsString}"] = fqn
                    out["${chain.last()}.${v.nameAsString}"] = fqn
                }
            }
        }
        return out
    }

    private data class Batch31IProjectIndex(
        val rotatedPillarFqns: Set<String> = emptySet(),
        val materialSubFqns: Set<String> = emptySet(),
        val armorItemFqns: Set<String> = emptySet(),
        val pathFinderFqns: Set<String> = emptySet(),
        val onFoodEatenFqns: Set<String> = emptySet(),
        val canBlockStayFqns: Set<String> = emptySet(),
        val getActualStateFqns: Set<String> = emptySet(),
        val collisionRayTraceFqns: Set<String> = emptySet(),
        val getSilkTouchDropFqns: Set<String> = emptySet(),
        val toolItemFqns: Set<String> = emptySet(),
        val lootTableFqns: Set<String> = emptySet(),
        val guavaPredicateParamMethods: Map<Pair<String, Int>, Set<Int>> = emptyMap(),
        val stringParamCtors: Map<Pair<String, Int>, Set<Int>> = emptyMap(),
        val distanceMethodClasses: Set<String> = emptySet(),
        val effectFqns: Set<String> = emptySet(),
        val layerRendererFqns: Set<String> = emptySet(),
        val layerCtorArities: Map<String, Set<Int>> = emptyMap(),
        val livingFloatMovementSpeedFqns: Set<String> = emptySet(),
        val livingRendererFqns: Set<String> = emptySet(),
        val goalBoolTargetFqns: Set<String> = emptySet(),
        val leavesSubFqns: Set<String> = emptySet(),
        val renderSkyIfaces: Set<String> = emptySet(),
        val cropCanGrowUpWorldFqns: Set<String> = emptySet(),
        val singletonEnumNames: Set<String> = emptySet(),
        val singletonPropFieldsByOwner: Map<String, Set<String>> = emptyMap(),
        val singletonPropQualified: Set<String> = emptySet(),
        val tickableClassFqns: MutableSet<String> = LinkedHashSet(),
    )

    private data class CommonApiEnv(
        val cu: CompilationUnit,
        val metadata: Forge1122ModMetadata,
        val sdkContext: Forge1122SdkContext?,
        val compatPkg: String,
        val modelCompatPkg: String,
        val distCompatPkg: String,
        val rlHelperPkg: String,
        val validNsRegex: Regex,
        val validPathRegex: Regex,
        val cuPkg: String,
        val originalImportedBySimple: Map<String, String>,
        val projectStringConstants: Map<String, String>,
        val projectEntityFqns: Set<String>,
        val onSafeResourceLocationUsed: () -> Unit,
        val onNeedsDistCompat: () -> Unit,
        val eventSubscriberGameObjectFqns: Set<String>,
        val projectFieldTypeFqns: Map<String, String>,
        val projectItemFqns: Set<String>,
        val projectBlockFqns: Set<String>,
        val projectTileFqns: Set<String>,
        val projectInterfaces: Map<String, com.github.javaparser.ast.body.ClassOrInterfaceDeclaration>,
        val projectBedFqns: Set<String>,
        val pureModBusSubscriberFqns: Set<String>,
        val mixedBusSubscriberFqns: Set<String>,
        val projectHorizontalBlockFqns: Set<String>,
        val projectUsesDataParam: Boolean,
        val projectStringSerializableFqns: Set<String> = emptySet(),
        val projectStringListParamMethods: Map<Pair<String, Int>, Set<Int>> = emptyMap(),
        val onNeedsWorldCompat: () -> Unit = {},
        val projectStairsFqns: Set<String> = emptySet(),
        val batch31I: Batch31IProjectIndex = Batch31IProjectIndex(),
        val projectGoalFqns: Set<String> = emptySet(),
        val keepGuavaOptional: Boolean = false,
    )

    private fun rewriteCommonApiNodes(
        cu: CompilationUnit,
        metadata: Forge1122ModMetadata,
        sdkContext: Forge1122SdkContext?,
        originalImportedBySimple: Map<String, String> = emptyMap(),
        projectStringConstants: Map<String, String> = emptyMap(),
        projectEntityFqns: Set<String> = emptySet(),
        onSafeResourceLocationUsed: () -> Unit = {},
        onNeedsDistCompat: () -> Unit = {},
        eventSubscriberGameObjectFqns: Set<String> = emptySet(),
        projectFieldTypeFqns: Map<String, String> = emptyMap(),
        projectItemFqns: Set<String> = emptySet(),
        projectBlockFqns: Set<String> = emptySet(),
        projectTileFqns: Set<String> = emptySet(),
        projectInterfaces: Map<String, com.github.javaparser.ast.body.ClassOrInterfaceDeclaration> = emptyMap(),
        projectBedFqns: Set<String> = emptySet(),
        pureModBusSubscriberFqns: Set<String> = emptySet(),
        mixedBusSubscriberFqns: Set<String> = emptySet(),
        projectHorizontalBlockFqns: Set<String> = emptySet(),
        projectUsesDataParam: Boolean = false,
        projectStringSerializableFqns: Set<String> = emptySet(),
        projectStringListParamMethods: Map<Pair<String, Int>, Set<Int>> = emptyMap(),
        onNeedsWorldCompat: () -> Unit = {},
        projectStairsFqns: Set<String> = emptySet(),
        batch31I: Batch31IProjectIndex = Batch31IProjectIndex(),
        projectGoalFqns: Set<String> = emptySet(),
        keepGuavaOptional: Boolean = false,
    ): Boolean {
        val localHelperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val env = CommonApiEnv(
            cu = cu,
            metadata = metadata,
            sdkContext = sdkContext,
            compatPkg = sdkContext?.bridgePackage("ModporterLegacyWorldCompat", localHelperPkg) ?: localHelperPkg,
            modelCompatPkg = sdkContext?.bridgePackage("ModporterLegacyModels", localHelperPkg) ?: localHelperPkg,
            distCompatPkg = sdkContext?.bridgePackage("ModporterLegacyDistCompat", localHelperPkg) ?: localHelperPkg,
            rlHelperPkg = sdkContext?.bridgePackage("ModporterLegacyResourceLocations", localHelperPkg) ?: localHelperPkg,
            validNsRegex = Regex("[a-z0-9_.-]+"),
            validPathRegex = Regex("[a-z0-9/._-]+"),
            cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse(""),
            originalImportedBySimple = originalImportedBySimple,
            projectStringConstants = projectStringConstants,
            projectEntityFqns = projectEntityFqns,
            onSafeResourceLocationUsed = onSafeResourceLocationUsed,
            onNeedsDistCompat = onNeedsDistCompat,
            eventSubscriberGameObjectFqns = eventSubscriberGameObjectFqns,
            projectFieldTypeFqns = projectFieldTypeFqns,
            projectItemFqns = projectItemFqns,
            projectBlockFqns = projectBlockFqns,
            projectTileFqns = projectTileFqns,
            projectInterfaces = projectInterfaces,
            projectBedFqns = projectBedFqns,
            pureModBusSubscriberFqns = pureModBusSubscriberFqns,
            mixedBusSubscriberFqns = mixedBusSubscriberFqns,
            projectHorizontalBlockFqns = projectHorizontalBlockFqns,
            projectUsesDataParam = projectUsesDataParam,
            projectStringSerializableFqns = projectStringSerializableFqns,
            projectStringListParamMethods = projectStringListParamMethods,
            onNeedsWorldCompat = onNeedsWorldCompat,
            projectStairsFqns = projectStairsFqns,
            batch31I = batch31I,
            projectGoalFqns = projectGoalFqns,
            keepGuavaOptional = keepGuavaOptional,
        )
        var changed = false
        if (rewriteCommonApiTypesAndLoops(env)) changed = true
        if (rewriteCommonApiCoreMethodCalls(env)) changed = true
        if (rewriteCommonApiExtendedMethodCalls(env)) changed = true
        if (rewriteCommonApiFieldsAndStructure(env)) changed = true
        if (rewriteBatch31FApiCalls(env)) changed = true
        if (rewriteBatch31GApiCalls(env)) changed = true
        if (rewriteBatch31HApiCalls(env)) changed = true
        if (rewriteBatch31IApiCalls(env)) changed = true
        if (rewriteBatch31JApiCalls(env)) changed = true
        if (rewriteBatch31KApiCalls(env)) changed = true
        if (rewriteBatch31LApiCalls(env)) changed = true
        if (rewriteBatch31MApiCalls(env)) changed = true
        return changed
    }

    private fun rewriteBatch31FApiCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val metadata = env.metadata
        val sdkContext = env.sdkContext
        val modelCompatPkg = env.modelCompatPkg
        val localHelperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val netCompatPkg = sdkContext?.bridgePackage("ModporterLegacyNetworkBridge", localHelperPkg) ?: localHelperPkg
        var changed = false

        val hasLocalTexGen = cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
            .any { it.nameAsString == "TexGen" }
        for (imp in cu.imports.toList()) {
            if (imp.nameAsString in setOf(
                    "net.minecraft.client.renderer.GlStateManager.TexGen",
                    "GlStateManager.TexGen",
                    "com.mojang.blaze3d.systems.RenderSystem.TexGen",
                )
            ) {
                imp.setName("com.mojang.blaze3d.platform.GlStateManager.TexGen")
                changed = true
            }
        }
        for (stmt in cu.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val expr = stmt.expression
            if (expr is MethodCallExpr && expr.nameAsString == "setupCameraTransform" && expr.arguments.size == 2) {
                val sc = expr.scope.orElse(null)?.toString().orEmpty()
                if ("gamerenderer" in sc.lowercase() || "entityrenderer" in sc.lowercase()) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                    else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    changed = true
                }
            } else if (expr is com.github.javaparser.ast.expr.AssignExpr) {
                val t = expr.target as? com.github.javaparser.ast.expr.FieldAccessExpr
                if (t != null && t.nameAsString == "fboEnable" && "gamesettings" in t.scope.toString().lowercase()) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                    else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val p = fa.parentNode.orElse(null)
            if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) continue
            val scStr = fa.scope.toString()
            when (fa.nameAsString) {
                "fboEnable" -> if ("gamesettings" in scStr.lowercase()) {
                    fa.replace(StaticJavaParser.parseExpression("true"))
                    changed = true
                }
                "MUSIC_NETHER" -> if (scStr.substringAfterLast('.') == "SoundEvents") {
                    fa.setName("MUSIC_NETHER_NETHER_WASTES")
                    changed = true
                }
                "EnumType" -> if (scStr.substringAfterLast('.') == "VertexFormatElement") {
                    fa.setName("Type")
                    changed = true
                }
                "EnumUsage" -> if (scStr.substringAfterLast('.') == "VertexFormatElement") {
                    fa.setName("Usage")
                    changed = true
                }
                "playerViewY", "playerViewX" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    if (sType in setOf(
                            "net.minecraft.client.renderer.entity.EntityRendererManager",
                            "net.minecraft.client.renderer.entity.RenderManager",
                        ) || "rendermanager" in scStr.lowercase() || "getrendermanager" in scStr.lowercase()
                    ) {
                        val fn = if (fa.nameAsString == "playerViewY") "getYaw()" else "getPitch()"
                        fa.replace(StaticJavaParser.parseExpression("(($scStr).info != null ? ($scStr).info.$fn : 0.0F)"))
                        changed = true
                    }
                }
                else -> if (!hasLocalTexGen && scStr == "TexGen" && fa.nameAsString in setOf("S", "T", "R", "Q")) {
                    fa.setScope(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.TexGen"))
                    changed = true
                }
            }
        }
        val methodsTakingScaledRes = cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)
            .mapNotNull { md ->
                val idxs = md.parameters.mapIndexedNotNull { idx, param ->
                    if (param.typeAsString.substringAfterLast('.') == "ScaledResolution") idx else null
                }
                if (idxs.isNotEmpty()) md.nameAsString to idxs else null
            }.toMap()
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val scStr = sc?.toString().orEmpty()
            val scSimple = scStr.substringAfterLast('.')
            val scaledArgIdxs = methodsTakingScaledRes[call.nameAsString]
            if (scaledArgIdxs != null && netCompatPkg.isNotEmpty()) {
                for (idx in scaledArgIdxs) {
                    if (idx < call.arguments.size) {
                        val arg = call.getArgument(idx)
                        if (arg is MethodCallExpr && arg.nameAsString == "getWindow" && arg.arguments.isEmpty()) {
                            call.setArgument(
                                idx,
                                StaticJavaParser.parseExpression("new $netCompatPkg.ModporterLegacyNetworkBridge.ScaledResolution(net.minecraft.client.Minecraft.getInstance())")
                            )
                            changed = true
                        }
                    }
                }
            }
            when (call.nameAsString) {
                "glTexParameteri" -> if (call.arguments.size == 3 && scSimple in setOf("RenderSystem", "GlStateManager")) {
                    call.setName("texParameter")
                    changed = true
                }
                "setFogStart", "setFogEnd", "setFogDensity" -> if (call.arguments.size == 1 && scSimple in setOf("RenderSystem", "GlStateManager")) {
                    call.setName(
                        when (call.nameAsString) {
                            "setFogStart" -> "fogStart"
                            "setFogEnd" -> "fogEnd"
                            else -> "fogDensity"
                        }
                    )
                    changed = true
                }
                "getFloat" -> if (call.arguments.size == 2 && scSimple in setOf("RenderSystem", "GlStateManager")) {
                    call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.getMatrix(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "renderClouds" -> if (call.arguments.size == 5 &&
                    ("worldrenderer" in scStr.lowercase() || "renderglobal" in scStr.lowercase()) &&
                    "MatrixStack" !in call.getArgument(0).toString()
                ) {
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$scStr.renderClouds(new com.mojang.blaze3d.matrix.MatrixStack(), ${call.getArgument(0)}, ${call.getArgument(2)}, ${call.getArgument(3)}, ${call.getArgument(4)})"
                        )
                    )
                    changed = true
                }
                "getBlockStateAtEntityViewpoint" -> if (call.arguments.size == 3 && scSimple == "ActiveRenderInfo") {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getActiveRenderInfo().getBlockAtCamera()"))
                    changed = true
                }
                "getBlockLiquidHeight" -> if (call.arguments.size == 3 && scSimple in setOf("BlockLiquid", "FlowingFluidBlock")) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).getFluidState().getActualHeight(${call.getArgument(1)}, ${call.getArgument(2)})"))
                    changed = true
                }
                "getLiquidHeightPercent" -> if (call.arguments.size == 1 && scSimple in setOf("BlockLiquid", "FlowingFluidBlock")) {
                    call.replace(StaticJavaParser.parseExpression("(((float) (${call.getArgument(0)}) + 1.0F) / 9.0F)"))
                    changed = true
                }
                "setLookDirection" -> if (call.arguments.size == 3 && sc != null) {
                    val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                    if (sType?.let { "Look" in it } == true || "look" in scStr.lowercase()) {
                        call.setName("setLookPosition")
                        changed = true
                    }
                }
                "setKeyBindState", "onTick" -> if (scSimple == "KeyBinding" && call.arguments.size in 1..2) {
                    val a0 = call.getArgument(0)
                    val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a0)
                    val isInputType = a0Type != null && ("Input" in a0Type)
                    if (!isInputType && (a0Type in setOf("int", "java.lang.Integer") || (a0Type == null && "InputMappings" !in a0.toString() && !a0.toString().endsWith(".getKey()")))) {
                        call.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.client.util.InputMappings.getInputByCode($a0, 0)"))
                        changed = true
                    }
                }
            }
        }
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString == "MouseHelper" && oce.arguments.isEmpty() && !oce.anonymousClassBody.isPresent) {
                oce.addArgument(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance()"))
                changed = true
            } else if (oce.type.nameAsString == "Factory" && oce.arguments.isEmpty() && !oce.anonymousClassBody.isPresent &&
                oce.type.scope.map { scType ->
                    val resolved = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, scType)
                    resolved.startsWith("net.minecraft.client.particle.") &&
                        (scType.nameAsString.endsWith("Particle") || (scType.nameAsString.startsWith("Particle") && scType.nameAsString != "Particle"))
                }.orElse(false) && modelCompatPkg.isNotEmpty()
            ) {
                oce.addArgument(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.dummyAnimatedSprite()"))
                changed = true
            } else if (oce.type.nameAsString == "EnumMap" && oce.arguments.size == 1 &&
                ("RenderType.class" in oce.getArgument(0).toString() || "BlockRenderLayer.class" in oce.getArgument(0).toString())
            ) {
                val tArgs = oce.type.typeArguments.map { if (it.isEmpty()) "<>" else "<${it.joinToString(", ")}>" }.orElse("<>")
                oce.replace(StaticJavaParser.parseExpression("new java.util.HashMap$tArgs()"))
                changed = true
            }
        }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.findCompilationUnit().isEmpty) continue
            if (t.nameAsString == "EnumMap" && t.typeArguments.map { args ->
                    args.firstOrNull()?.asString()?.substringAfterLast('.') in setOf("RenderType", "BlockRenderLayer")
                }.orElse(false)
            ) {
                val argsStr = t.typeArguments.get().joinToString(", ")
                t.replace(StaticJavaParser.parseClassOrInterfaceType("java.util.HashMap<$argsStr>"))
                changed = true
            }
        }
        return changed
    }

    private fun rewriteBatch31GApiCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val metadata = env.metadata
        val sdkContext = env.sdkContext
        val compatPkg = env.compatPkg
        val localHelperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val enumCompatPkg = sdkContext?.bridgePackage("ModporterLegacyBlockEnums", localHelperPkg) ?: localHelperPkg
        var changed = false

        for (stmt in cu.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val assign = stmt.expression as? com.github.javaparser.ast.expr.AssignExpr ?: continue
            val tName = (assign.target as? FieldAccessExpr)?.nameAsString ?: (assign.target as? NameExpr)?.nameAsString
            val tScope = (assign.target as? FieldAccessExpr)?.scope?.toString()
            if (tName == "captureDrops" && (tScope == null || tScope in setOf("this", "super"))) {
                val rhs = assign.value.toString()
                val recv = tScope ?: "this"
                if (rhs == "true") {
                    stmt.replace(StaticJavaParser.parseStatement("$recv.captureDrops(new java.util.ArrayList<>());"))
                    changed = true
                } else if (rhs == "false") {
                    stmt.replace(StaticJavaParser.parseStatement("$recv.captureDrops(null);"))
                    changed = true
                }
            }
        }

        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val faScopeStr = fa.scope.toString()
            when (fa.nameAsString) {
                "capturedDrops" -> {
                    fa.replace(StaticJavaParser.parseExpression("$faScopeStr.captureDrops()"))
                    changed = true
                }
                "SWIM_SPEED" -> if ("ForgeMod" !in faScopeStr && faScopeStr.substringAfterLast('.') in setOf("EntityLivingBase", "LivingEntity")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraftforge.common.ForgeMod.SWIM_SPEED.get()"))
                    changed = true
                }
                "moveHelper" -> {
                    val p = fa.parentNode.orElse(null)
                    if (faScopeStr !in setOf("this", "super") && !(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                        val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull().orEmpty()
                        if (sType.isEmpty() || sType.endsWith("Entity") || "MobEntity" in sType || "EntityLiving" in sType ||
                            sType in env.projectEntityFqns || env.projectEntityFqns.any { it.substringAfterLast('.') == sType.substringAfterLast('.') }
                        ) {
                            fa.replace(StaticJavaParser.parseExpression("$faScopeStr.getMoveHelper()"))
                            changed = true
                        }
                    }
                }
            }
        }

        for (arr in cu.findAll(com.github.javaparser.ast.expr.ArrayAccessExpr::class.java).toList()) {
            if (arr.findCompilationUnit().isEmpty) continue
            val nameExpr = arr.name
            val arrName = (nameExpr as? NameExpr)?.nameAsString ?: (nameExpr as? FieldAccessExpr)?.nameAsString
            if (arrName == "DESTROY_STAGES") {
                val encCls = arr.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val hasOwn = encCls?.fields?.any { f -> f.variables.any { it.nameAsString == "DESTROY_STAGES" } } == true
                if (!hasOwn) {
                    arr.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.model.ModelBakery.DESTROY_STAGES.get(${arr.index})"))
                    changed = true
                }
            }
        }

        for (bin in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (bin.findCompilationUnit().isEmpty) continue
            if (bin.operator !in setOf(
                    com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS,
                    com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS,
                    com.github.javaparser.ast.expr.BinaryExpr.Operator.LESS,
                    com.github.javaparser.ast.expr.BinaryExpr.Operator.GREATER,
                    com.github.javaparser.ast.expr.BinaryExpr.Operator.LESS_EQUALS,
                    com.github.javaparser.ast.expr.BinaryExpr.Operator.GREATER_EQUALS,
                )
            ) continue
            val opCall = (bin.left as? MethodCallExpr)?.takeIf { it.nameAsString == "getOperation" && it.arguments.isEmpty() }
                ?: (bin.right as? MethodCallExpr)?.takeIf { it.nameAsString == "getOperation" && it.arguments.isEmpty() }
                ?: continue
            val other = if (opCall === bin.left) bin.right else bin.left
            val oType = runCatching { other.calculateResolvedType().describe() }.getOrNull().orEmpty()
            if (other is com.github.javaparser.ast.expr.IntegerLiteralExpr || oType in setOf("int", "java.lang.Integer", "long")) {
                opCall.replace(StaticJavaParser.parseExpression("$opCall.getId()"))
                changed = true
            }
        }

        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scopeExpr = call.scope.orElse(null)
            val scopeStr = scopeExpr?.toString()
            when (call.nameAsString) {
                "enableNormalize" -> if (call.arguments.isEmpty() && scopeStr?.substringAfterLast('.') in setOf("GlStateManager", "RenderSystem")) {
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_NORMALIZE)"))
                    changed = true
                }
                "disableNormalize" -> if (call.arguments.isEmpty() && scopeStr?.substringAfterLast('.') in setOf("GlStateManager", "RenderSystem")) {
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_NORMALIZE)"))
                    changed = true
                }
                "glFog" -> if (call.arguments.size == 2 && scopeStr?.substringAfterLast('.') in setOf("GlStateManager", "RenderSystem")) {
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glFogfv(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "enableLightmap" -> if (call.arguments.isEmpty() && scopeExpr != null && "getLightTexture" !in scopeStr.orEmpty()) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (sType.isEmpty() || "GameRenderer" in sType || "EntityRenderer" in sType || "renderer" in scopeStr.orEmpty().lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getLightTexture().enableLightmap()"))
                        changed = true
                    }
                }
                "disableLightmap" -> if (call.arguments.isEmpty() && scopeExpr != null && "getLightTexture" !in scopeStr.orEmpty()) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (sType.isEmpty() || "GameRenderer" in sType || "EntityRenderer" in sType || "renderer" in scopeStr.orEmpty().lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getLightTexture().disableLightmap()"))
                        changed = true
                    }
                }
                "checkForSurroundingChests" -> if (call.arguments.size == 3 && scopeStr != null) {
                    call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call && stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                            stmt.remove()
                            changed = true
                        }
                    }
                }
                "getChestType" -> if (call.arguments.isEmpty() && scopeStr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if ("Chest" in sType || sType.endsWith("TileEntity") || "te" in scopeStr.lowercase() || "chest" in scopeStr.lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$enumCompatPkg.ModporterLegacyBlockEnums.getChestType($scopeStr)"))
                        changed = true
                    }
                }
                "getJumpHelper" -> if (call.arguments.isEmpty()) {
                    call.setName("getJumpController")
                    changed = true
                }
                "isEntityAlive" -> if (call.arguments.isEmpty()) {
                    call.setName("isAlive")
                    changed = true
                }
                "distanceSqToCenter" -> if (call.arguments.size == 3 && scopeStr != null) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.distanceSq(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}, true)"))
                    changed = true
                }
                "getDistanceSq" -> if (call.arguments.size == 3 && scopeExpr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                        ?: ""
                    if (sType in env.projectTileFqns || sType.endsWith("TileEntity") || "TileEntity" in sType) {
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.getPos().distanceSq(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}, true)"))
                        changed = true
                    }
                }
                "handleUpdateTag" -> if (call.arguments.size == 1) {
                    val recv = scopeStr ?: "this"
                    call.replace(StaticJavaParser.parseExpression("$recv.handleUpdateTag(($recv).getBlockState(), ${call.getArgument(0)})"))
                    changed = true
                }
                "dropBlockAsItemWithChance" -> if (call.arguments.size == 5 && scopeStr != null) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.block.Block.spawnDrops(${call.getArgument(2)}, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "setMaxY" -> if (call.arguments.size == 1 && scopeStr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (sType.endsWith("AxisAlignedBB") || "aabb" in scopeStr.lowercase() || "bb" in scopeStr.lowercase() || "box" in scopeStr.lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.AxisAlignedBB(($scopeStr).minX, ($scopeStr).minY, ($scopeStr).minZ, ($scopeStr).maxX, ${call.getArgument(0)}, ($scopeStr).maxZ)"))
                        changed = true
                    }
                }
                "getBlock" -> if (call.arguments.isEmpty() && scopeExpr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                        ?: ""
                    if ("StateContainer" in sType || "ExtendedBlockState" in sType || "BlockStateContainer" in sType) {
                        call.setName("getOwner")
                        changed = true
                    }
                }
                "getBiome" -> if (call.arguments.size == 1 && scopeExpr != null && compatPkg.isNotEmpty()) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                        ?: ""
                    if (sType in setOf("net.minecraft.world.IBlockReader", "net.minecraft.world.IBlockAccess")) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getBiome($scopeStr, ${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "setPosition" -> if (call.arguments.size == 3 && scopeExpr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                        ?: ""
                    if ("ClippingHelper" in sType || "Frustum" in sType || "frustum" in scopeStr.orEmpty().lowercase()) {
                        call.setName("setCameraPosition")
                        changed = true
                    }
                }
                "getMeta", "getMetadata" -> if (call.arguments.isEmpty() && scopeStr != null) {
                    when (scopeStr.substringAfter("EnumType.")) {
                        "DEAD_BUSH" -> if ("TallGrass" in scopeStr) { call.replace(StaticJavaParser.parseExpression("0")); changed = true }
                        "GRASS" -> if ("TallGrass" in scopeStr) { call.replace(StaticJavaParser.parseExpression("1")); changed = true }
                        "FERN" -> if ("TallGrass" in scopeStr) { call.replace(StaticJavaParser.parseExpression("2")); changed = true }
                    }
                }
            }
        }

        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tName = oce.type.nameAsString
            if ((tName == "RayTraceResult" || oce.type.nameWithScope.endsWith(".RayTraceResult")) &&
                oce.arguments.size == 3 && !oce.anonymousClassBody.isPresent
            ) {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.BlockRayTraceResult(${oce.getArgument(0)}, ${oce.getArgument(1)}, ${oce.getArgument(2)}, false)"))
                changed = true
            } else if (tName == "FluidTank" && oce.arguments.size == 2 && oce.getArgument(0).toString() == "null") {
                oce.setArguments(NodeList(oce.getArgument(1).clone()))
                changed = true
            } else if (tName in setOf("Pre", "Post") &&
                oce.type.scope.map { it.toString().substringAfterLast('.') == "RenderLivingEvent" }.orElse(false) &&
                oce.arguments.size == 6 && !oce.anonymousClassBody.isPresent
            ) {
                val a3Type = runCatching { oce.getArgument(3).calculateResolvedType().describe() }.getOrNull().orEmpty()
                if ("MatrixStack" !in a3Type && "MatrixStack" !in oce.getArgument(3).toString()) {
                    val encMethod = oce.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val msParam = encMethod?.parameters?.firstOrNull { "MatrixStack" in it.typeAsString }?.nameAsString
                    val bufParam = encMethod?.parameters?.firstOrNull { "IRenderTypeBuffer" in it.typeAsString }?.nameAsString
                    val lightParam = encMethod?.parameters?.firstOrNull { it.typeAsString == "int" && "light" in it.nameAsString.lowercase() }?.nameAsString
                    val msExpr = msParam ?: "new com.mojang.blaze3d.matrix.MatrixStack()"
                    val bufExpr = bufParam ?: "net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource()"
                    val lightExpr = lightParam ?: "15728880"
                    oce.setArgument(3, StaticJavaParser.parseExpression(msExpr))
                    oce.setArgument(4, StaticJavaParser.parseExpression(bufExpr))
                    oce.setArgument(5, StaticJavaParser.parseExpression(lightExpr))
                    changed = true
                }
            }
        }
        return changed
    }

    private fun rewriteBatch31HApiCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val modelCompatPkg = env.modelCompatPkg
        var changed = false

        var hadStaticLogAxis = false
        for (imp in cu.imports.toList()) {
            if (imp.isStatic && imp.nameAsString in setOf("net.minecraft.block.BlockLog.LOG_AXIS", "net.minecraft.block.RotatedPillarBlock.LOG_AXIS", "net.minecraft.block.BlockRotatedPillar.LOG_AXIS")) {
                imp.setName("net.minecraft.block.RotatedPillarBlock.AXIS")
                hadStaticLogAxis = true
                changed = true
            }
        }
        val usesAxisEnums = hadStaticLogAxis || cu.imports.any { "RotatedPillarBlock" in it.nameAsString || "BlockLog" in it.nameAsString || "BlockLogEnumAxis" in it.nameAsString }
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            if (ne.nameAsString == "LOG_AXIS" && (ne.parentNode.orElse(null) as? FieldAccessExpr)?.name !== ne &&
                (ne.parentNode.orElse(null) as? MethodCallExpr)?.name !== ne
            ) {
                val cls = ne.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val clsFqn = cls?.let { c -> c.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) c.nameAsString else "${env.cuPkg}.${c.nameAsString}") }
                val inPropertyCall = (ne.parentNode.orElse(null) as? MethodCallExpr)?.let { mc ->
                    mc.nameAsString in setOf("get", "with", "getValue", "withProperty") && mc.arguments.firstOrNull() === ne
                } == true
                if (cls?.fields?.none { f -> f.variables.any { it.nameAsString == "LOG_AXIS" } } != false &&
                    (hadStaticLogAxis || clsFqn in env.batch31I.rotatedPillarFqns || inPropertyCall)
                ) {
                    ne.replace(StaticJavaParser.parseExpression("net.minecraft.block.RotatedPillarBlock.AXIS"))
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val sc = fa.scope.toString()
            when (fa.nameAsString) {
                "LOG_AXIS" -> if (sc.substringAfterLast('.') in setOf("BlockLog", "BlockRotatedPillar", "RotatedPillarBlock", "this", "super")) {
                    val cls = fa.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (sc !in setOf("this", "super") || cls?.fields?.none { f -> f.variables.any { it.nameAsString == "LOG_AXIS" } } != false) {
                        fa.replace(StaticJavaParser.parseExpression("net.minecraft.block.RotatedPillarBlock.AXIS"))
                        changed = true
                    }
                }
                "block" -> {
                    val p = fa.parentNode.orElse(null)
                    if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                        val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull().orEmpty()
                        val anonOce = if (sc == "this") fa.findAncestor(ObjectCreationExpr::class.java).orElse(null)?.takeIf { it.anonymousClassBody.isPresent } else null
                        val enclosingCls = if (sc == "this" && anonOce == null) fa.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) else null
                        val inAnonBlockItem = anonOce != null &&
                            anonOce.anonymousClassBody.get().filterIsInstance<com.github.javaparser.ast.body.FieldDeclaration>().none { f -> f.variables.any { it.nameAsString == "block" } } &&
                            (anonOce.type.nameAsString in setOf("BlockItem", "ItemBlock", "TallBlockItem") || anonOce.type.nameAsString.startsWith("ItemBlock") || anonOce.type.nameAsString.endsWith("BlockItem"))
                        val inBlockItemClass = enclosingCls != null &&
                            enclosingCls.fields.none { f -> f.variables.any { it.nameAsString == "block" } } &&
                            enclosingCls.extendedTypes.any { it.nameAsString in setOf("BlockItem", "ItemBlock", "TallBlockItem") || it.nameAsString.startsWith("ItemBlock") || it.nameAsString.endsWith("BlockItem") }
                        if ("BlockItem" in sType || "ItemBlock" in sType || inAnonBlockItem || inBlockItemClass) {
                            fa.replace(StaticJavaParser.parseExpression("$sc.getBlock()"))
                            changed = true
                        }
                    }
                }
                "mapRegisteredSprites" -> if (modelCompatPkg.isNotEmpty()) {
                    fa.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.getMapRegisteredSprites($sc)"))
                    changed = true
                }
                "mc" -> if (sc !in setOf("this", "super", "Minecraft")) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                        ?: ""
                    if ("Screen" in sType || "Gui" in sType || sType.endsWith("Background")) {
                        fa.setName("minecraft")
                        changed = true
                    }
                }
                "NONE", "XZ", "XYZ" -> if (sc == "EnumOffsetType" || sc.endsWith(".EnumOffsetType")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.block.AbstractBlock.OffsetType.${fa.nameAsString}"))
                    changed = true
                }
            }
        }

        if ((usesAxisEnums && cu.findAll(FieldAccessExpr::class.java).any { "Direction.Axis" in it.toString() }) ||
            cu.findAll(MethodCallExpr::class.java).any { it.nameAsString == "fromFacingAxis" } ||
            cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { c ->
                c.extendedTypes.any { it.nameAsString in setOf("RotatedPillarBlock", "BlockLog", "BlockRotatedPillar") } &&
                    ("AXIS" in c.toString() || "LOG_AXIS" in c.toString() || "EnumAxis" in c.toString())
            }
        ) {
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                if (call.nameAsString == "toAxis" && call.arguments.isEmpty() && call.scope.isPresent) {
                    val inner = call.scope.get()
                    val unwrapped = generateSequence(inner) { (it as? com.github.javaparser.ast.expr.EnclosedExpr)?.inner }.last()
                    val unwrappedType = runCatching { unwrapped.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, unwrapped)
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val rootName = unwrapped.toString().substringBefore('.').substringBefore('[').trim()
                    val declType = encM?.parameters?.firstOrNull { it.nameAsString == rootName }?.typeAsString
                        ?: encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == rootName }?.typeAsString
                    val alreadyAxis = (unwrapped is MethodCallExpr && unwrapped.nameAsString == "fromFacingAxis" && unwrapped.arguments.size == 1) ||
                        "Direction.Axis." in unwrapped.toString() ||
                        unwrappedType?.endsWith("Direction.Axis") == true ||
                        unwrappedType?.endsWith("EnumFacing.Axis") == true ||
                        (declType != null && declType.endsWith("Axis") && "BlockLogEnumAxis" !in declType && "EnumAxis" !in declType)
                    if (unwrapped is MethodCallExpr && unwrapped.nameAsString == "fromFacingAxis" && unwrapped.arguments.size == 1) {
                        call.replace(unwrapped.getArgument(0).clone())
                        changed = true
                    } else if (alreadyAxis) {
                        call.replace(unwrapped.clone())
                        changed = true
                    }
                } else if (call.nameAsString == "fromFacingAxis" && call.arguments.size == 1 &&
                    call.scope.map { "BlockLogEnumAxis" in it.toString() || "EnumAxis" in it.toString() }.orElse(false)
                ) {
                    call.replace(call.getArgument(0).clone())
                    changed = true
                }
            }
            var replacedBlockLogEnumAxisType = false
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                val ts = t.toString()
                if (ts == "BlockLogEnumAxis" || ts.endsWith(".BlockLogEnumAxis") || ts.endsWith("BlockLog.EnumAxis") || ts == "EnumAxis") {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.util.Direction.Axis"))
                    replacedBlockLogEnumAxisType = true
                    changed = true
                }
            }
            for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                val isAxisSub = cls.extendedTypes.any { it.nameAsString in setOf("RotatedPillarBlock", "BlockLog", "BlockRotatedPillar") } ||
                    ("RotatedPillarBlock" in cls.toString() && ("LOG_AXIS" in cls.toString() || "AXIS" in cls.toString()))
                if (isAxisSub || (replacedBlockLogEnumAxisType && cls.nameAsString != "ModporterLegacyBlockEnums")) {
                    for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                        if (fa.nameAsString in setOf("X", "Y", "Z", "NONE") &&
                            fa.scope.toString().substringAfterLast('.') in setOf("EnumAxis", "BlockLogEnumAxis")
                        ) {
                            val mapped = if (fa.nameAsString == "NONE") "Y" else fa.nameAsString
                            fa.replace(StaticJavaParser.parseExpression("net.minecraft.util.Direction.Axis.$mapped"))
                            changed = true
                        }
                    }
                }
            }
        }

        // Convert `switch (plantType)` on PlantType -> if / else if / else chain
        for (sw in cu.findAll(com.github.javaparser.ast.stmt.SwitchStmt::class.java).toList()) {
            if (sw.findCompilationUnit().isEmpty) continue
            val selType = runCatching { sw.selector.calculateResolvedType().describe() }.getOrNull().orEmpty()
            val entryNames = sw.entries.flatMap { it.labels }.map { it.toString().substringAfterLast('.') }.toSet()
            val plantConsts = mapOf(
                "Beach" to "BEACH", "BEACH" to "BEACH",
                "Plains" to "PLAINS", "PLAINS" to "PLAINS",
                "Desert" to "DESERT", "DESERT" to "DESERT",
                "Nether" to "NETHER", "NETHER" to "NETHER",
                "Crop" to "CROP", "CROP" to "CROP",
                "Cave" to "CAVE", "CAVE" to "CAVE",
                "Water" to "WATER", "WATER" to "WATER",
            )
            if (selType.endsWith("PlantType") || (entryNames.isNotEmpty() && entryNames.all { it in plantConsts })) {
                val sel = sw.selector.clone()
                val clauses = mutableListOf<Pair<String?, com.github.javaparser.ast.stmt.BlockStmt>>()
                var pendingConds = mutableListOf<String>()
                for (entry in sw.entries) {
                    if (entry.labels.isEmpty()) {
                        if (entry.statements.isNotEmpty()) {
                            val b = com.github.javaparser.ast.stmt.BlockStmt()
                            entry.statements.filterNot { it is com.github.javaparser.ast.stmt.BreakStmt }.forEach { b.addStatement(it.clone()) }
                            clauses += null to b
                            pendingConds.clear()
                        }
                    } else {
                        for (lbl in entry.labels) {
                            val c = plantConsts[lbl.toString().substringAfterLast('.')] ?: lbl.toString().substringAfterLast('.').uppercase()
                            pendingConds += "net.minecraftforge.common.PlantType.$c.equals($sel)"
                        }
                        if (entry.statements.isNotEmpty()) {
                            val b = com.github.javaparser.ast.stmt.BlockStmt()
                            entry.statements.filterNot { it is com.github.javaparser.ast.stmt.BreakStmt }.forEach { b.addStatement(it.clone()) }
                            clauses += pendingConds.joinToString(" || ") to b
                            pendingConds = mutableListOf()
                        }
                    }
                }
                if (clauses.isNotEmpty()) {
                    var topIf: com.github.javaparser.ast.stmt.IfStmt? = null
                    var curIf: com.github.javaparser.ast.stmt.IfStmt? = null
                    for ((cond, blk) in clauses) {
                        if (cond == null) {
                            curIf?.setElseStmt(blk)
                        } else {
                            val nextIf = com.github.javaparser.ast.stmt.IfStmt(StaticJavaParser.parseExpression(cond), blk, null)
                            if (topIf == null) {
                                topIf = nextIf
                            } else {
                                curIf?.setElseStmt(nextIf)
                            }
                            curIf = nextIf
                        }
                    }
                    if (topIf != null) {
                        sw.replace(topIf)
                        changed = true
                    }
                }
            }
        }

        // Unscoped `SWIM_SPEED` inside LivingEntity subclasses + BlockItem `block`
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty) continue
            val p = ne.parentNode.orElse(null)
            if ((p is FieldAccessExpr && p.name === ne) || (p is MethodCallExpr && p.name === ne)) continue
            if (ne.nameAsString == "SWIM_SPEED") {
                val enc = ne.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (enc?.fields?.none { f -> f.variables.any { it.nameAsString == "SWIM_SPEED" } } != false) {
                    ne.replace(StaticJavaParser.parseExpression("net.minecraftforge.common.ForgeMod.SWIM_SPEED.get()"))
                    changed = true
                }
            } else if (ne.nameAsString == "block") {
                val isAssignTgt = p is com.github.javaparser.ast.expr.AssignExpr && p.target === ne
                val encCallable = ne.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                val isStaticContext = (encCallable as? com.github.javaparser.ast.body.MethodDeclaration)?.isStatic == true
                val inExplicitCtor = ne.findAncestor(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).isPresent
                val shadowed = encCallable?.parameters?.any { it.nameAsString == "block" } == true ||
                    encCallable?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.any { it.nameAsString == "block" } == true
                val enc = ne.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val inAnonBlockItem = ne.findAncestor(ObjectCreationExpr::class.java).orElse(null)?.let { oce ->
                    oce.anonymousClassBody.isPresent &&
                        (oce.type.nameAsString in setOf("BlockItem", "ItemBlock", "TallBlockItem") || oce.type.nameAsString.startsWith("ItemBlock") || oce.type.nameAsString.endsWith("BlockItem"))
                } == true
                if (!isAssignTgt && !isStaticContext && !inExplicitCtor && !shadowed && (inAnonBlockItem || (enc != null && enc.fields.none { f -> f.variables.any { it.nameAsString == "block" } } &&
                    enc.extendedTypes.any { it.nameAsString in setOf("BlockItem", "ItemBlock", "TallBlockItem") || it.nameAsString.startsWith("ItemBlock") || it.nameAsString.endsWith("BlockItem") }))
                ) {
                    ne.replace(StaticJavaParser.parseExpression("this.getBlock()"))
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.nameAsString == "moveHelper" && fa.scope.toString() !in setOf("this", "super")) {
                val p = fa.parentNode.orElse(null)
                if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                    val r = runCatching { fa.scope.calculateResolvedType() }.getOrNull()
                    if (r != null && r.isTypeVariable) {
                        val matchesMob = r.asTypeVariable().asTypeParameter().bounds.any { b ->
                            val d = b.type.describe()
                            "MobEntity" in d || "EntityLiving" in d || d in env.projectEntityFqns
                        }
                        if (matchesMob) {
                            fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getMoveHelper()"))
                            changed = true
                        }
                    }
                }
            }
        }

        // MethodCallExpr cleanups for Batch 31H
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val sStr = sc?.toString()
            when (call.nameAsString) {
                "getAttributeInstance" -> if (call.arguments.size == 1 && sStr != null &&
                    ("getAttributeManager()" in sStr || "getAttributeMap()" in sStr ||
                        (runCatching { sc.calculateResolvedType().describe() }.getOrNull() ?: "").let { "AttributeModifierManager" in it || "AbstractAttributeMap" in it })
                ) {
                    call.setName("createInstanceIfAbsent")
                    changed = true
                }
                "setBoxName" -> if (call.arguments.size == 1 && sc != null && ("newModelBox" in sStr.orEmpty() || "ModelBox" in (runCatching { sc.calculateResolvedType().describe() }.getOrNull().orEmpty()))) {
                    call.replace(sc.clone())
                    changed = true
                }
                "render" -> if (call.arguments.size == 2 && modelCompatPkg.isNotEmpty() && sc != null) {
                    val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (sType.endsWith("ModelBox") || "ModelBox" in sStr.orEmpty()) {
                        call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.renderModelBox($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "performWorldGenSpawning" -> if (call.arguments.size == 7 && sStr?.substringAfterLast('.') == "WorldEntitySpawner") {
                    val w = call.getArgument(0)
                    val bio = call.getArgument(1)
                    val bx = call.getArgument(2)
                    val bz = call.getArgument(3)
                    val rand = call.getArgument(6)
                    call.setArguments(
                        NodeList(
                            StaticJavaParser.parseExpression("(net.minecraft.world.IServerWorld) ($w)"),
                            bio.clone(),
                            bx.clone(),
                            bz.clone(),
                            rand.clone(),
                        )
                    )
                    changed = true
                }
                "canEntitySpawnSpawner" -> if (call.arguments.size == 5 && sStr?.substringAfterLast('.') == "ForgeEventFactory") {
                    val enc = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val spawnerExpr = if (enc?.extendedTypes?.any { "Spawner" in it.nameAsString } == true) "this" else "null"
                    call.addArgument(spawnerExpr)
                    changed = true
                }
                "doSpecialSpawn", "canEntitySpawn" -> if (call.arguments.size == 5 && sStr?.substringAfterLast('.') == "ForgeEventFactory") {
                    val enc = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val spawnerExpr = if (enc?.extendedTypes?.any { "Spawner" in it.nameAsString } == true) "this" else "null"
                    call.addArgument(spawnerExpr)
                    call.addArgument("net.minecraft.entity.SpawnReason.SPAWNER")
                    changed = true
                }
                "getSkyColor" -> if (call.arguments.size == 2 && sc != null) {
                    val a0 = call.getArgument(0)
                    val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a0)
                        ?: ""
                    if ("Entity" in a0Type || "getRenderViewEntity()" in a0.toString()) {
                        call.setArgument(0, StaticJavaParser.parseExpression("($a0).getPosition()"))
                        changed = true
                    }
                }
                "renderParticle" -> if (call.arguments.size == 8 && sc != null && sStr != "super") {
                    val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (sType.endsWith("Particle") || "particle" in sStr.orEmpty().lowercase()) {
                        val buf = call.getArgument(0).clone()
                        val pt = call.getArgument(2).clone()
                        call.setArguments(
                            NodeList(
                                buf,
                                StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getActiveRenderInfo()"),
                                pt,
                            )
                        )
                        changed = true
                    }
                }
                "onUpdate" -> if (call.arguments.isEmpty() && sc != null && sStr != "super") {
                    val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (sType.endsWith("Particle") || sStr == "particle") {
                        call.setName("tick")
                        changed = true
                    }
                }
                "onGuiClosed" -> if (call.arguments.isEmpty() && sc != null) {
                    val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                        ?: ""
                    if ("Screen" in sType || "Gui" in sType || sType.endsWith("Background")) {
                        call.setName("onClose")
                        changed = true
                    }
                }
                "updateScreen" -> if (call.arguments.isEmpty() && sc != null) {
                    val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                        ?: ""
                    if ("Screen" in sType || "Gui" in sType || sType.endsWith("Background")) {
                        call.setName("tick")
                        changed = true
                    }
                }
                "getOwner" -> if (call.arguments.isEmpty() && sc != null) {
                    val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                        ?: ""
                    if (sType == "net.minecraft.state.StateContainer" && call.parentNode.orElse(null) !is com.github.javaparser.ast.expr.CastExpr) {
                        call.replace(StaticJavaParser.parseExpression("((net.minecraft.block.Block) ($sStr.getOwner()))"))
                        changed = true
                    }
                }
                "attachToFence" -> if (call.arguments.size == 3 && sStr?.substringAfterLast('.') in setOf("LeadItem", "ItemLead")) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.item.LeadItem.bindPlayerMobs(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}).isSuccessOrConsume()"))
                    changed = true
                }
                "setAlwaysEdible" -> if (call.arguments.isEmpty()) {
                    val pStmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    if (pStmt != null && pStmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        pStmt.remove()
                        changed = true
                    } else if (sc != null) {
                        call.replace(sc.clone())
                        changed = true
                    }
                }
                "renderMap" -> if (call.arguments.size == 2 && sc != null) {
                    call.setArguments(
                        NodeList(
                            StaticJavaParser.parseExpression("new com.mojang.blaze3d.matrix.MatrixStack()"),
                            StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource()"),
                            call.getArgument(0).clone(),
                            call.getArgument(1).clone(),
                            StaticJavaParser.parseExpression("15728880"),
                        )
                    )
                    changed = true
                }
            }
        }

        // Anonymous FluidTank / FluidTankTile subclasses: canFillFluidType -> isFluidValid, canFill -> true
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (!oce.anonymousClassBody.isPresent) continue
            val typeSimple = oce.type.nameAsString
            if ("FluidTank" in typeSimple && "Properties" !in typeSimple) {
                val bodyMembers = oce.anonymousClassBody.get()
                for (m in bodyMembers.filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>()) {
                    if (m.nameAsString == "canFillFluidType" && m.parameters.size == 1) {
                        m.setName("isFluidValid")
                        changed = true
                    }
                    for (c in m.findAll(MethodCallExpr::class.java).toList()) {
                        if (c.nameAsString == "canFill" && c.arguments.isEmpty() && c.scope.map { it is com.github.javaparser.ast.expr.ThisExpr }.orElse(true)) {
                            c.replace(StaticJavaParser.parseExpression("true"))
                            changed = true
                        }
                    }
                }
            }
        }

        return changed
    }

    private fun rewriteBatch31IApiCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val compatPkg = env.compatPkg
        val modelCompatPkg = env.modelCompatPkg
        val sdkContext = env.sdkContext
        val idx = env.batch31I
        var changed = false

        fun resolvedOrInferred(expr: com.github.javaparser.ast.expr.Expression): String? {
            var e = expr
            while (e is com.github.javaparser.ast.expr.EnclosedExpr) e = e.inner
            if (e is com.github.javaparser.ast.expr.CastExpr) {
                return (e.type as? ClassOrInterfaceType)?.let { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
                    ?: e.typeAsString
            }
            return runCatching { e.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, e)
                ?: run {
                    val ident = when {
                        e is NameExpr -> e.nameAsString
                        e is FieldAccessExpr && e.scope is com.github.javaparser.ast.expr.ThisExpr -> e.nameAsString
                        else -> return null
                    }
                    val m = e.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val cls = e.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val t = m?.parameters?.firstOrNull { it.nameAsString == ident }?.typeAsString
                        ?: m?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == ident }?.typeAsString
                        ?: cls?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == ident }?.typeAsString
                    t?.substringBefore('<')?.trim()?.let { shortT ->
                        env.originalImportedBySimple[shortT] ?: shortT
                    }
                }
        }

        // 1. Custom Material subclasses -> LegacyMaterial + MaterialLiquid + .toMaterial() wrapping
        var usesMaterialBridge = false
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            for (ext in cls.extendedTypes) {
                if (ext.nameAsString == "Material" || ext.nameWithScope == "net.minecraft.block.material.Material") {
                    ext.replace(StaticJavaParser.parseClassOrInterfaceType("$compatPkg.ModporterLegacyWorldCompat.LegacyMaterial"))
                    usesMaterialBridge = true
                    changed = true
                }
            }
        }
        val legacyMatSimpleNames = idx.materialSubFqns.map { it.substringAfterLast('.') }.toSet()
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tName = oce.type.nameAsString
            val tFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, oce.type)
            if (tName == "MaterialLiquid" || tFqn == "net.minecraft.block.material.MaterialLiquid") {
                if (!oce.anonymousClassBody.isPresent && oce.arguments.size == 1) {
                    oce.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.createLiquidMaterial(${oce.getArgument(0)})"))
                    usesMaterialBridge = true
                    changed = true
                }
            } else if (tName in legacyMatSimpleNames || tFqn in idx.materialSubFqns || tName == "LegacyMaterial") {
                var outer: com.github.javaparser.ast.Node = oce
                while (true) {
                    val p = outer.parentNode.orElse(null)
                    if (p is MethodCallExpr && p.scope.orElse(null) === outer) outer = p else break
                }
                val parent = outer.parentNode.orElse(null)
                val expectsMaterial = (parent as? com.github.javaparser.ast.body.VariableDeclarator)?.type?.let {
                    it.asString().substringAfterLast('.') == "Material"
                } == true || (parent as? com.github.javaparser.ast.stmt.ReturnStmt)?.let { ret ->
                    ret.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.type?.asString()?.substringAfterLast('.') == "Material"
                } == true || (parent as? com.github.javaparser.ast.expr.AssignExpr)?.let { ae ->
                    resolvedOrInferred(ae.target)?.substringAfterLast('.') == "Material"
                } == true
                if (expectsMaterial && outer is com.github.javaparser.ast.expr.Expression && !(outer is MethodCallExpr && outer.nameAsString == "toMaterial")) {
                    outer.replace(StaticJavaParser.parseExpression("($outer).toMaterial()"))
                    usesMaterialBridge = true
                    changed = true
                }
            }
        }
        if (usesMaterialBridge) {
            env.onNeedsWorldCompat()
            cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
            cu.imports.removeIf { it.nameAsString == "net.minecraft.block.material.MaterialLiquid" }
        }

        // 2. Removed enum switch constants: Direction.Axis.NONE, BlockRenderType.LIQUID
        for (sw in cu.findAll(com.github.javaparser.ast.stmt.SwitchStmt::class.java).toList()) {
            val selStr = sw.selector.toString()
            val selType = resolvedOrInferred(sw.selector).orEmpty()
            val isAxisSwitch = selType.endsWith("Direction.Axis") || selType.endsWith("EnumAxis") ||
                "LOG_AXIS" in selStr || ".AXIS" in selStr || "(AXIS)" in selStr || selStr.endsWith(".getAxis()")
            val hasAxisConstants = sw.entries.flatMap { it.labels }.map { it.toString() }.toSet().let {
                "NONE" in it && ("X" in it || "Y" in it || "Z" in it)
            }
            if (isAxisSwitch && hasAxisConstants) {
                val hasDefault = sw.entries.any { it.labels.isEmpty() }
                for (entry in sw.entries.toList()) {
                    val noneLabel = entry.labels.firstOrNull { it.toString() == "NONE" } ?: continue
                    if (entry.labels.size == 1 && !hasDefault) {
                        entry.labels.clear()
                    } else if (entry.labels.size > 1) {
                        entry.labels.remove(noneLabel)
                    } else {
                        sw.entries.remove(entry)
                    }
                    changed = true
                }
            }
            val isRenderTypeSwitch = selType.endsWith("BlockRenderType") || selType.endsWith("EnumBlockRenderType") ||
                sw.entries.flatMap { it.labels }.map { it.toString() }.toSet().let { "LIQUID" in it && "MODEL" in it }
            if (isRenderTypeSwitch) {
                for (entry in sw.entries.toList()) {
                    val liqLabel = entry.labels.firstOrNull { it.toString() == "LIQUID" } ?: continue
                    if (entry.labels.size > 1) entry.labels.remove(liqLabel) else sw.entries.remove(entry)
                    changed = true
                }
            }
        }
        for (bin in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (bin.findCompilationUnit().isEmpty) continue
            if (bin.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS || bin.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) {
                val isLiq = bin.left.toString().endsWith("BlockRenderType.LIQUID") || bin.right.toString().endsWith("BlockRenderType.LIQUID")
                if (isLiq) {
                    val v = bin.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS
                    bin.replace(com.github.javaparser.ast.expr.BooleanLiteralExpr(v))
                    changed = true
                } else {
                    val isAi = "attackIndicator" in bin.left.toString() || "attackIndicator" in bin.right.toString()
                    val numSide = (bin.right as? com.github.javaparser.ast.expr.IntegerLiteralExpr)
                        ?: (bin.left as? com.github.javaparser.ast.expr.IntegerLiteralExpr)
                    if (isAi && numSide != null) {
                        val enumConst = when (numSide.asNumber().toInt()) {
                            0 -> "OFF"
                            1 -> "CROSSHAIR"
                            2 -> "HOTBAR"
                            else -> null
                        }
                        if (enumConst != null) {
                            numSide.replace(StaticJavaParser.parseExpression("net.minecraft.client.settings.AttackIndicatorStatus.$enumConst"))
                            changed = true
                        }
                    }
                }
            }
        }

        // 3. Per-class checks: Material/PathFinder/Block/Item/Container contracts
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val clsFqn = cls.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) cls.nameAsString else "${env.cuPkg}.${cls.nameAsString}")
            val supers = cls.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
            val immediateSuperFqn = supers.firstOrNull()
            val immediateSuperSimple = cls.extendedTypes.firstOrNull()?.nameAsString

            if (clsFqn in env.projectItemFqns || immediateSuperSimple in setOf("Item", "BlockNamedItem", "ItemSeeds", "ArmorItem", "ItemArmor")) {
                if (immediateSuperFqn != null && immediateSuperFqn !in idx.onFoodEatenFqns) {
                    for (stmt in cls.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
                        val c = stmt.expression as? MethodCallExpr ?: continue
                        if (c.nameAsString == "onFoodEaten" && c.scope.map { it.toString() == "super" }.orElse(false)) {
                            if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                            else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                            changed = true
                        }
                    }
                }
            }
            if (clsFqn in env.projectBlockFqns) {
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.findCompilationUnit().isEmpty) continue
                    val sc = mc.scope.map { it.toString() }.orElse(null)
                    if (mc.nameAsString == "canBlockStay" && mc.arguments.size == 3 && sc in setOf(null, "this", "super")) {
                        val targetHas = if (sc == "super") immediateSuperFqn in idx.canBlockStayFqns
                        else (clsFqn in idx.canBlockStayFqns || immediateSuperFqn in idx.canBlockStayFqns)
                        if (!targetHas) {
                            mc.replace(StaticJavaParser.parseExpression("(${mc.getArgument(2)}).isValidPosition(${mc.getArgument(0)}, ${mc.getArgument(1)})"))
                            changed = true
                        }
                    } else if (mc.nameAsString == "getActualState" && mc.arguments.size == 3 && sc in setOf(null, "this", "super")) {
                        val targetHas = if (sc == "super") immediateSuperFqn in idx.getActualStateFqns
                        else (clsFqn in idx.getActualStateFqns || immediateSuperFqn in idx.getActualStateFqns)
                        if (!targetHas) {
                            mc.replace(mc.getArgument(0).clone())
                            changed = true
                        }
                    } else if (mc.nameAsString == "collisionRayTrace" && mc.arguments.size == 5 && sc == "super") {
                        if (immediateSuperFqn !in idx.collisionRayTraceFqns) {
                            val st = mc.getArgument(0)
                            val w = mc.getArgument(1)
                            val pos = mc.getArgument(2)
                            mc.replace(StaticJavaParser.parseExpression("($st).getShape($w, $pos).rayTrace(${mc.getArgument(3)}, ${mc.getArgument(4)}, $pos)"))
                            changed = true
                        }
                    } else if (mc.nameAsString == "getSilkTouchDrop" && mc.arguments.size == 1 && sc in setOf(null, "this", "super")) {
                        val targetHas = if (sc == "super") immediateSuperFqn in idx.getSilkTouchDropFqns
                        else (clsFqn in idx.getSilkTouchDropFqns || immediateSuperFqn in idx.getSilkTouchDropFqns)
                        if (!targetHas) {
                            mc.replace(StaticJavaParser.parseExpression("new net.minecraft.item.ItemStack(this)"))
                            changed = true
                        }
                    }
                }
            }
            if (clsFqn in idx.armorItemFqns || immediateSuperSimple in setOf("ArmorItem", "ItemArmor")) {
                val hasOwnArmorType = cls.fields.any { f -> f.variables.any { it.nameAsString == "armorType" } }
                for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.findCompilationUnit().isEmpty) continue
                    if (!hasOwnArmorType && fa.nameAsString == "armorType" && fa.scope.toString() in setOf("this", "super")) {
                        fa.replace(StaticJavaParser.parseExpression("this.getEquipmentSlot()"))
                        changed = true
                    }
                }
                for (ne in cls.findAll(NameExpr::class.java).toList()) {
                    val p = ne.parentNode.orElse(null)
                    if (ne.nameAsString == "armorType" && !(p is FieldAccessExpr && p.name === ne) && !(p is MethodCallExpr && p.name === ne) &&
                        !hasOwnArmorType
                    ) {
                        ne.replace(StaticJavaParser.parseExpression("this.getEquipmentSlot()"))
                        changed = true
                    }
                }
            }
            if (clsFqn in idx.pathFinderFqns || immediateSuperSimple == "PathFinder") {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (sup != null && !sup.isThis && sup.arguments.size == 1) {
                        sup.addArgument("200")
                        changed = true
                    }
                }
                var findPosMethod: String? = null
                for (m in cls.methods) {
                    if (m.nameAsString == "findPath" && m.parameters.size == 4) {
                        if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                        val p2Type = m.getParameter(2).typeAsString.substringAfterLast('.')
                        if (p2Type == "BlockPos") findPosMethod = m.nameAsString
                    }
                }
                if (findPosMethod != null && cls.methods.none { it.nameAsString == "getNewPath" && it.parameters.size == 6 }) {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            """
                            @Override
                            @javax.annotation.Nullable
                            public net.minecraft.pathfinding.Path getNewPath(
                                net.minecraft.world.Region region,
                                net.minecraft.entity.MobEntity mob,
                                java.util.Set<net.minecraft.util.math.BlockPos> targets,
                                float maxRange,
                                int accuracy,
                                float searchDepthMultiplier
                            ) {
                                if (targets == null || targets.isEmpty()) return null;
                                net.minecraft.util.math.BlockPos first = targets.iterator().next();
                                return this.findPath(region, mob, first, maxRange);
                            }
                            """.trimIndent()
                        )
                    )
                    changed = true
                }
            }
            if (immediateSuperSimple in setOf("WorkbenchContainer", "ContainerWorkbench")) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (sup != null && !sup.isThis && sup.arguments.size == 3 &&
                        "IWorldPosCallable" !in sup.getArgument(2).toString()
                    ) {
                        val inv = sup.getArgument(0).clone()
                        val w = sup.getArgument(1).clone()
                        val pos = sup.getArgument(2).clone()
                        sup.setArguments(NodeList(StaticJavaParser.parseExpression("0"), inv, StaticJavaParser.parseExpression("net.minecraft.util.IWorldPosCallable.of($w, $pos)")))
                        changed = true
                    }
                }
            }
        }

        // 4. FieldAccessExprs (PathPoint fields, ArmorItem.armorType, Sorter)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val sc = fa.scope.toString()
            val p = fa.parentNode.orElse(null)
            when (fa.nameAsString) {
                "armorType" -> if (p !is com.github.javaparser.ast.expr.AssignExpr || p.target !== fa) {
                    val encCls = fa.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val encDefinesArmorType = sc in setOf("this", "super") &&
                        encCls?.fields?.any { f -> f.variables.any { it.nameAsString == "armorType" } } == true
                    val sType = resolvedOrInferred(fa.scope).orEmpty()
                    val sSimple = sType.substringAfterLast('.')
                    val encIsArmor = sc in setOf("this", "super") && encCls != null && run {
                        val cFqn = encCls.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) encCls.nameAsString else "${env.cuPkg}.${encCls.nameAsString}")
                        cFqn in idx.armorItemFqns || encCls.extendedTypes.any { it.nameAsString in setOf("ArmorItem", "ItemArmor") }
                    }
                    if (!encDefinesArmorType && (
                        sType in setOf("net.minecraft.item.ArmorItem", "net.minecraft.item.ItemArmor") ||
                            sType in idx.armorItemFqns ||
                            (sSimple.isNotEmpty() && idx.armorItemFqns.any { it.substringAfterLast('.') == sSimple }) ||
                            encIsArmor
                        )
                    ) {
                        fa.replace(StaticJavaParser.parseExpression("$sc.getEquipmentSlot()"))
                        changed = true
                    }
                }
                "totalPathDistance", "distanceToNext", "distanceToTarget", "distanceFromOrigin" -> {
                    val sType = resolvedOrInferred(fa.scope).orEmpty()
                    if (sType.endsWith("PathPoint") || "point" in sc.lowercase() || "path" in sc.lowercase()) {
                        val newName = when (fa.nameAsString) {
                            "totalPathDistance" -> "accumulatedCost"
                            "distanceToNext" -> "costToTarget"
                            "distanceToTarget" -> "totalCost"
                            else -> "field_222861_j"
                        }
                        fa.setName(newName)
                        changed = true
                    }
                }
                "cost" -> {
                    val sType = resolvedOrInferred(fa.scope).orEmpty()
                    if (sType.endsWith("PathPoint") || "point" in sc.lowercase()) {
                        if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa && p.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                            p.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setPathPointCost($sc, ${p.value})"))
                            env.onNeedsWorldCompat()
                            cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                            changed = true
                        } else if (p !is com.github.javaparser.ast.expr.AssignExpr || p.target !== fa) {
                            fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getPathPointCost($sc)"))
                            env.onNeedsWorldCompat()
                            cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                            changed = true
                        }
                    }
                }
            }
        }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val ts = t.toString()
            if (ts == "NearestAttackableTargetGoal.Sorter" || ts.endsWith(".NearestAttackableTargetGoal.Sorter") ||
                ts == "EntityAINearestAttackableTarget.Sorter" || ts.endsWith(".EntityAINearestAttackableTarget.Sorter")
            ) {
                t.replace(StaticJavaParser.parseClassOrInterfaceType("$compatPkg.ModporterLegacyWorldCompat.NearestAttackableTargetGoalSorter"))
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                changed = true
            }
        }

        // 5. ObjectCreationExprs (SSpawnPositionPacket, Path, AvoidEntityGoal, FluidTank, RayTraceResult, RenderLivingEvent)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tName = oce.type.nameAsString
            val tFull = oce.type.toString()
            when {
                tName in setOf("SSpawnPositionPacket", "SWorldSpawnChangedPacket", "SPacketSpawnPosition") && oce.arguments.size == 1 -> {
                    oce.setType("net.minecraft.network.play.server.SWorldSpawnChangedPacket")
                    oce.addArgument("0.0F")
                    changed = true
                }
                tName == "Path" && !oce.anonymousClassBody.isPresent && oce.arguments.size == 1 -> {
                    oce.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.createPath(${oce.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                tName in setOf("AvoidEntityGoal", "EntityAIAvoidEntity") && oce.arguments.size == 6 -> {
                    val a2Type = resolvedOrInferred(oce.getArgument(2)).orEmpty()
                    if ("Predicate" in a2Type || oce.getArgument(2) is com.github.javaparser.ast.expr.LambdaExpr) {
                        oce.addArgument("net.minecraft.util.EntityPredicates.IS_LIVING_ALIVE")
                        changed = true
                    }
                }
                tName in setOf("AvoidEntityGoal", "EntityAIAvoidEntity") && oce.arguments.size == 7 -> {
                    val a6 = oce.getArgument(6)
                    val a6Str = a6.toString()
                    if (a6Str.substringAfterLast('.') in setOf("CAN_AI_TARGET", "NOT_SPECTATING", "IS_ALIVE", "CAN_HOSTILE_AI_TARGET") &&
                        "adaptEntityPredicate" !in a6Str
                    ) {
                        oce.setArgument(6, StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.adaptEntityPredicate($a6)"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                tName == "FluidTank" && !oce.anonymousClassBody.isPresent && oce.arguments.size == 3 -> {
                    oce.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.createFluidTank(${oce.getArgument(0)}, ${oce.getArgument(1)}, ${oce.getArgument(2)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                tName == "RayTraceResult" && oce.arguments.size == 2 -> {
                    val a0Type = resolvedOrInferred(oce.getArgument(0)).orEmpty()
                    if ("Vector3d" !in a0Type && "Vec3d" !in a0Type) {
                        oce.setType("net.minecraft.util.math.EntityRayTraceResult")
                        changed = true
                    }
                }
                (tFull.startsWith("RenderLivingEvent.Pre") || tFull.startsWith("net.minecraftforge.client.event.RenderLivingEvent.Pre") ||
                    tFull.startsWith("RenderLivingEvent.Post") || tFull.startsWith("net.minecraftforge.client.event.RenderLivingEvent.Post")) &&
                    oce.type.typeArguments.isPresent && oce.arguments.size == 6
                -> {
                    val typeArgs = oce.type.typeArguments.get()
                    if (typeArgs.size == 2 && "EntityModel<" in typeArgs[1].toString() && oce.getArgument(1) is com.github.javaparser.ast.expr.ThisExpr) {
                        oce.type.setTypeArguments(NodeList())
                        changed = true
                    }
                }
            }
        }

        // 6. MethodCallExprs (PathFinder/NodeProcessor, ItemFood, Event, World/Chunk, Render/Client) — post-order so nested calls rewrite first
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val sStr = sc?.toString()
            when (call.nameAsString) {
                "distanceManhattan" -> if (call.arguments.size == 1 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("PathPoint") || "point" in sStr.orEmpty().lowercase() || sc.parentNode.orElse(null) != null) {
                        call.setName("func_224757_c")
                        changed = true
                    }
                }
                "init" -> if (call.arguments.size == 2 && sc != null && (sStr.orEmpty().endsWith("nodeProcessor") || resolvedOrInferred(sc)?.endsWith("NodeProcessor") == true)) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.initNodeProcessor($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getPathPointToCoords" -> if (call.arguments.size == 3 && sc != null &&
                    !(sStr in setOf(null, "this") && call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).map { it.nameAsString == "func_224768_a" }.orElse(false))
                ) {
                    call.setName("func_224768_a")
                    changed = true
                }
                "findPathOptions", "func_222859_a" -> if (call.arguments.size == 4 && sc != null) {
                    call.setName("func_222859_a")
                    call.setArguments(NodeList(call.getArgument(0).clone(), call.getArgument(1).clone()))
                    changed = true
                }
                "getPathNodeType" -> if (call.arguments.size == 10 && sc != null &&
                    !(sStr in setOf(null, "this") && call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).map { it.nameAsString == "determineNodeType" }.orElse(false))
                ) {
                    call.setName("determineNodeType")
                    changed = true
                }
                "lookup" -> if (call.arguments.size == 1 && sc != null && sStr.orEmpty().endsWith("pointMap")) {
                    call.setName("get")
                    changed = true
                }
                "getHealAmount", "getSaturationModifier" -> if (call.arguments.size == 1 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType == "net.minecraft.item.Item" || sType == "Item" || sType in env.projectItemFqns || ".getItem()" in sStr.orEmpty()) {
                        val fn = call.nameAsString
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.$fn($sStr, ${call.getArgument(0)})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "getPlayer" -> if (call.arguments.isEmpty() && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("EntityPlaceEvent") || sType.endsWith("EntityMultiPlaceEvent") || sType.endsWith("PlaceEvent")) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getEventPlayer($sStr)"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "getHand" -> if (call.arguments.isEmpty() && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("EntityPlaceEvent") || sType.endsWith("EntityMultiPlaceEvent") || sType.endsWith("PlaceEvent")) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getEventHand($sStr)"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "getHitVec" -> if (call.arguments.isEmpty() && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("LeftClickBlock")) {
                        call.replace(StaticJavaParser.parseExpression("net.minecraft.util.math.vector.Vector3d.copyCentered($sStr.getPos())"))
                        changed = true
                    }
                }
                "getPersistentChunkIterable" -> if (call.arguments.size == 1 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getPersistentChunkIterable($sStr, ${call.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getBlockLightOpacity" -> if (call.arguments.size == 1 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getBlockLightOpacity($sStr, ${call.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "isMaterialInBB" -> if (call.arguments.size == 2 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.isMaterialInBB($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "isSpawnForced" -> if (call.arguments.size == 1 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.isSpawnForced($sStr, ${call.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getBedSpawnLocation" -> if (call.arguments.size == 3 && sStr?.substringAfterLast('.') in setOf("PlayerEntity", "EntityPlayer")) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getBedSpawnLocation(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getHeight" -> if (call.arguments.size == 3 && sc != null && ("chunk" in sStr.orEmpty().lowercase() || resolvedOrInferred(sc)?.endsWith("Chunk") == true)) {
                    call.setName("getTopBlockY")
                    changed = true
                }
                "canBeConnectedTo" -> if (call.arguments.size == 3 && sc != null && (sStr.orEmpty() == "block" || resolvedOrInferred(sc)?.substringAfterLast('.') == "Block")) {
                    call.replace(StaticJavaParser.parseExpression("($sStr instanceof net.minecraft.block.FenceBlock || $sStr instanceof net.minecraft.block.WallBlock || $sStr instanceof net.minecraft.block.PaneBlock)"))
                    changed = true
                }
                "canPlaceTorchOnTop" -> if (call.arguments.size == 3 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.block.Block.hasEnoughSolidSide(${call.getArgument(1)}, ${call.getArgument(2)}, net.minecraft.util.Direction.UP)"))
                    changed = true
                }
                "convertMobOwnerIfNeeded" -> if (call.arguments.size == 2 && sStr?.substringAfterLast('.') == "PreYggdrasilConverter") {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.convertMobOwnerToString(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "drawBoundingBox", "drawSelectionBoundingBox" -> if (call.arguments.size == 10 && sStr?.substringAfterLast('.') in setOf("WorldRenderer", "RenderGlobal")) {
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.drawBoundingBox(${call.arguments.joinToString(", ")})"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "shouldRenderItemIn3D" -> if (call.arguments.size == 1 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$sStr.getItemModelWithOverrides(${call.getArgument(0)}, null, null).isGui3d()"))
                    changed = true
                }
                "setOverlayMessage" -> if (call.arguments.size == 2 && sc != null && "ingameGUI" in sStr.orEmpty()) {
                    val a0 = call.getArgument(0)
                    val a0Type = resolvedOrInferred(a0).orEmpty()
                    if (a0.isStringLiteralExpr || a0Type == "java.lang.String" || ("TextComponent" !in a0.toString() && a0Type != "net.minecraft.util.text.ITextComponent")) {
                        call.setArgument(0, StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($a0)"))
                        changed = true
                    }
                }
                "isSpectator" -> if (call.arguments.isEmpty() && sc != null && "playerController" in sStr.orEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("($sStr.getCurrentGameType() == net.minecraft.world.GameType.SPECTATOR)"))
                    changed = true
                }
            }
        }

        // Remove standalone MethodReferenceExpr usages for Stream<BlockEntity>/World queries where 1.16.5 predicate differs if simple
        // 7. getBiome 1-arg wrapper on BlockRenderProxyWorld-style IBlockReader receivers
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.findCompilationUnit().isEmpty) continue
            if (mc.nameAsString == "getBiome" && mc.arguments.size == 1 && mc.scope.isPresent) {
                val sc = mc.scope.get()
                val sType = resolvedOrInferred(sc).orEmpty()
                if (sType.endsWith("IBlockReader") || sType == "net.minecraft.world.chunk.ChunkCache" || sType == "net.minecraft.world.IBlockAccess") {
                    mc.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getBiome($sc, ${mc.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
            }
        }

        return changed
    }

    private fun rewriteBatch31JApiCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val compatPkg = env.compatPkg
        val modelCompatPkg = env.modelCompatPkg
        val idx = env.batch31I
        var changed = false

        fun resolvedOrInferred(expr: com.github.javaparser.ast.expr.Expression): String? =
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, expr)

        val usesGuavaPredicate = cu.imports.any { it.nameAsString == "com.google.common.base.Predicate" }

        // 1. GameRules.ValueType type nodes & IRecipe/Ingredient/TileEntity/BlockItem method signatures & @Override strips
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val ts = t.toString()
            if (ts == "GameRules.ValueType" || ts == "net.minecraft.world.GameRules.ValueType") {
                t.replace(StaticJavaParser.parseClassOrInterfaceType("$compatPkg.ModporterLegacyWorldCompat.LegacyGameRuleValueType"))
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                changed = true
            } else if (ts == "BlockShulkerBox" || ts == "net.minecraft.block.BlockShulkerBox") {
                t.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.block.ShulkerBoxBlock"))
                changed = true
            }
        }
        for (imp in cu.imports.toList()) {
            if (imp.nameAsString == "net.minecraft.block.BlockShulkerBox") {
                imp.setName("net.minecraft.block.ShulkerBoxBlock")
                changed = true
            }
        }

        // Anonymous ProjectileDispenseBehavior & BlockItem overrides
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val members = oce.anonymousClassBody.orElse(null) ?: continue
            val tName = oce.type.nameAsString.substringAfterLast('.')
            if (tName in setOf("ProjectileDispenseBehavior", "BehaviorProjectileDispense")) {
                for (m in members.filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>()) {
                    if (m.nameAsString == "getProjectileEntity" && "IProjectile" in m.typeAsString) {
                        m.setType("net.minecraft.entity.projectile.ProjectileEntity")
                        changed = true
                    }
                }
            }
            if (tName in setOf("BlockItem", "ItemBlock", "TallBlockItem") || tName.startsWith("ItemBlock") || tName.endsWith("BlockItem")) {
                for (m in members.filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>()) {
                    if (m.nameAsString == "placeBlockAt" && m.annotations.removeIf { it.nameAsString == "Override" }) {
                        changed = true
                    }
                }
            }
        }
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val superSimples = cls.extendedTypes.map { it.nameAsString.substringAfterLast('.') }
            val implSimples = cls.implementedTypes.map { it.nameAsString.substringAfterLast('.') }
            val clsFqn = cls.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) cls.nameAsString else "${env.cuPkg}.${cls.nameAsString}")
            val isToolCls = clsFqn in idx.toolItemFqns || superSimples.any {
                it in setOf("ToolItem", "ItemTool", "TieredItem", "PickaxeItem", "AxeItem", "ShovelItem", "HoeItem", "ItemPickaxe", "ItemAxe", "ItemSpade", "ItemHoe")
            }
            val isBlockItemCls = superSimples.any { it in setOf("BlockItem", "ItemBlock", "TallBlockItem") || it.startsWith("ItemBlock") || it.endsWith("BlockItem") }
            val isWorldProviderCls = superSimples.any { it in setOf("WorldProvider") }
            val isMapGenCls = superSimples.any { it.startsWith("MapGen") || it == "MapGenBase" }
            val isLootTableCls = superSimples.any { it == "LootTable" }
            val isIngredientCls = superSimples.any { it == "Ingredient" } || implSimples.any { it == "Predicate" }
            val isEffectCls = clsFqn in idx.effectFqns || superSimples.any { it in setOf("Effect", "Potion") }

            for (m in cls.methods) {
                if (isBlockItemCls && m.nameAsString == "placeBlockAt" && m.annotations.removeIf { it.nameAsString == "Override" }) {
                    changed = true
                }
                if (isWorldProviderCls && m.nameAsString in setOf("getSunBrightness", "getRandomizedSpawnPoint") && m.annotations.removeIf { it.nameAsString == "Override" }) {
                    changed = true
                }
                if (isMapGenCls && m.nameAsString == "isOceanBlock" && m.annotations.removeIf { it.nameAsString == "Override" }) {
                    changed = true
                }
                if (isLootTableCls && m.nameAsString == "generateLootForPools" && m.annotations.removeIf { it.nameAsString == "Override" }) {
                    changed = true
                }
                if (isIngredientCls && superSimples.any { it == "Ingredient" } && m.nameAsString == "apply" && m.parameters.size == 1 &&
                    "ItemStack" in m.getParameter(0).typeAsString && m.typeAsString == "boolean"
                ) {
                    if (!m.annotations.any { it.nameAsString == "Override" }) m.addAnnotation("Override")
                    m.setName("test")
                    changed = true
                }
                if (m.annotations.any { it.nameAsString == "SubscribeEvent" } && m.nameAsString == "onFillBucket" &&
                    m.annotations.removeIf { it.nameAsString == "Override" }
                ) {
                    changed = true
                }
                if (isEffectCls) {
                    for (stmt in cls.constructors.flatMap { it.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java) }.toList()) {
                        val mc = stmt.expression as? MethodCallExpr ?: continue
                        if (mc.nameAsString == "setIconIndex" && mc.arguments.size == 2 && mc.scope.map { it is com.github.javaparser.ast.expr.ThisExpr }.orElse(true)) {
                            if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                                stmt.remove()
                                changed = true
                            }
                        }
                    }
                }
                if (isEffectCls && m.nameAsString != "setIconIndex") {
                    for (stmt in m.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
                        val mc = stmt.expression as? MethodCallExpr ?: continue
                        if (mc.nameAsString == "setIconIndex" && mc.arguments.size == 2 && mc.scope.map { it is com.github.javaparser.ast.expr.ThisExpr }.orElse(true)) {
                            if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                                stmt.remove()
                                changed = true
                            }
                        }
                    }
                }
            }
            if (isToolCls) {
                val hasOwnToolMat = cls.fields.any { f -> f.variables.any { it.nameAsString == "toolMaterial" } }
                val hasOwnAtkDmg = cls.fields.any { f -> f.variables.any { it.nameAsString == "attackDamage" } }
                if (!hasOwnToolMat) {
                    for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                        if (fa.findCompilationUnit().isEmpty) continue
                        val p = fa.parentNode.orElse(null)
                        if (fa.nameAsString == "toolMaterial" && fa.scope.toString() in setOf("this", "super") &&
                            !(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)
                        ) {
                            fa.replace(StaticJavaParser.parseExpression("this.getTier()"))
                            changed = true
                        }
                    }
                    for (ne in cls.findAll(NameExpr::class.java).toList()) {
                        val p = ne.parentNode.orElse(null)
                        if (ne.nameAsString == "toolMaterial" && !(p is FieldAccessExpr && p.name === ne) && !(p is MethodCallExpr && p.name === ne) &&
                            !(p is com.github.javaparser.ast.expr.AssignExpr && p.target === ne)
                        ) {
                            ne.replace(StaticJavaParser.parseExpression("this.getTier()"))
                            changed = true
                        }
                    }
                }
                if (!hasOwnAtkDmg) {
                    for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                        if (fa.findCompilationUnit().isEmpty) continue
                        val p = fa.parentNode.orElse(null)
                        if (fa.nameAsString == "attackDamage" && fa.scope.toString() in setOf("this", "super") &&
                            !(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)
                        ) {
                            fa.replace(StaticJavaParser.parseExpression("this.getAttackDamage()"))
                            changed = true
                        }
                    }
                }
            }
        }

        // 2. FieldAccessExprs & ArrayAccess assignments (GameRules.ValueType, FenceBlock.PILLAR_AABB, world.provider, TextureUtil.MISSING_TEXTURE, instance.mapTextureData[i] = val)
        for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            val tgt = assign.target
            if (tgt is com.github.javaparser.ast.expr.ArrayAccessExpr) {
                val fa = tgt.name as? FieldAccessExpr ?: continue
                if (fa.nameAsString == "mapTextureData") {
                    assign.replace(
                        StaticJavaParser.parseExpression(
                            "$modelCompatPkg.ModporterLegacyModels.setMapTexturePixel(${fa.scope}.mapTexture, ${tgt.index}, ${assign.value})"
                        )
                    )
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val sc = fa.scope.toString()
            val p = fa.parentNode.orElse(null)
            when (fa.nameAsString) {
                "BOOLEAN_VALUE", "NUMERICAL_VALUE", "FUNCTION", "ANY_VALUE" -> if (sc.endsWith("GameRules.ValueType") || sc == "ValueType") {
                    fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.LegacyGameRuleValueType.${fa.nameAsString}"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "PILLAR_AABB" -> if (sc.substringAfterLast('.') in setOf("FenceBlock", "BlockFence")) {
                    fa.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.AxisAlignedBB(0.375D, 0.0D, 0.375D, 0.625D, 1.0D, 0.625D)"))
                    changed = true
                }
                "provider" -> if (sc !in setOf("this", "super") && !(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                    val sType = resolvedOrInferred(fa.scope).orEmpty()
                    if (sType.endsWith("World") || sType.endsWith("ServerWorld") || sType.endsWith("ClientWorld") ||
                        sc == "world" || sc == "worldIn" || sc.endsWith(".world") || sc.endsWith(".getWorld()")
                    ) {
                        fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.worldProvider($sc)"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "toolMaterial" -> if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) &&
                    resolvedOrInferred(fa.scope)?.let { it in idx.toolItemFqns || it.endsWith("ToolItem") } == true
                ) {
                    fa.replace(StaticJavaParser.parseExpression("$sc.getTier()"))
                    changed = true
                }
                "attackDamage" -> if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) &&
                    resolvedOrInferred(fa.scope)?.let { it in idx.toolItemFqns || it.endsWith("ToolItem") } == true
                ) {
                    fa.replace(StaticJavaParser.parseExpression("$sc.getAttackDamage()"))
                    changed = true
                }
                "RECORD_PLAYED" -> if (sc.substringAfterLast('.') in setOf("Stats", "StatList")) {
                    fa.setName("PLAY_RECORD")
                    changed = true
                }
                "MISSING_TEXTURE" -> if (sc.substringAfterLast('.') == "TextureUtil") {
                    val parentCall = p as? MethodCallExpr
                    if (parentCall != null && parentCall.scope.orElse(null) === fa && parentCall.nameAsString == "getTextureData" && parentCall.arguments.isEmpty()) {
                        parentCall.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.getMissingTextureData()"))
                        cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                        changed = true
                    }
                }
            }
        }

        // Fix impossible instanceof/cast when checking Minecraft.getInstance().world instanceof ServerWorld
        for (ioe in cu.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).toList()) {
            if (ioe.findCompilationUnit().isEmpty) continue
            if ("Minecraft.getInstance().world" in ioe.expression.toString() && ioe.type.asString().endsWith("ServerWorld") &&
                "(World)" !in ioe.expression.toString() && "(net.minecraft.world.World)" !in ioe.expression.toString()
            ) {
                ioe.setExpression(StaticJavaParser.parseExpression("((net.minecraft.world.World) (${ioe.expression}))"))
                changed = true
            }
        }
        for (cast in cu.findAll(com.github.javaparser.ast.expr.CastExpr::class.java).toList()) {
            if (cast.findCompilationUnit().isEmpty) continue
            if ("Minecraft.getInstance().world" in cast.expression.toString() && cast.type.asString().endsWith("ServerWorld") &&
                "(World)" !in cast.expression.toString() && "(net.minecraft.world.World)" !in cast.expression.toString()
            ) {
                cast.setExpression(StaticJavaParser.parseExpression("((net.minecraft.world.World) (${cast.expression}))"))
                changed = true
            }
        }

        // 3. Post-order MethodCallExprs for Batch 31J
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val sStr = sc?.toString()
            when (call.nameAsString) {
                "forBlock" -> if (call.arguments.size == 1 && sStr?.substringAfterLast('.') == "BlockMatcher") {
                    val p = call.parentNode.orElse(null)
                    val argIdxGuava = when (p) {
                        is ObjectCreationExpr -> {
                            val idxArg = p.arguments.indexOfFirst { it === call }
                            idxArg >= 0 && idx.guavaPredicateParamMethods[p.type.nameAsString to p.arguments.size]?.contains(idxArg) == true
                        }
                        is MethodCallExpr -> {
                            val idxArg = p.arguments.indexOfFirst { it === call }
                            idxArg >= 0 && idx.guavaPredicateParamMethods[p.nameAsString to p.arguments.size]?.contains(idxArg) == true
                        }
                        else -> false
                    }
                    if ((usesGuavaPredicate || argIdxGuava) && (p !is MethodCallExpr || p.nameAsString != "toGuavaPredicate")) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.toGuavaPredicate(net.minecraft.block.pattern.BlockMatcher.forBlock(${call.getArgument(0)}))"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "getCanSpawnHere" -> if (call.arguments.isEmpty() && sc != null && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getCanSpawnHere($sStr)"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getSeed" -> if (call.arguments.isEmpty() && sc is MethodCallExpr && sc.nameAsString == "getWorldInfo" && sc.arguments.isEmpty() && sc.scope.isPresent) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getWorldSeed(${sc.scope.get()})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getHeight" -> if (call.arguments.size == 2 && sc != null && ("Heightmap.Type" in call.getArgument(0).toString() || "Heightmap" in call.getArgument(0).toString())) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    val isChunk = sType.substringAfterLast('.') in setOf("Chunk", "IChunk") ||
                        (sType.isEmpty() && "chunk" in sStr.orEmpty().lowercase())
                    if (isChunk) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getChunkHeight($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "getRolls", "getBonusRolls" -> if (call.arguments.isEmpty() && sc != null && (sStr == "pool" || resolvedOrInferred(sc)?.endsWith("LootPool") == true)) {
                    val p = call.parentNode.orElse(null)
                    val expectsRvr = (p is com.github.javaparser.ast.body.VariableDeclarator && p.typeAsString.substringAfterLast('.') == "RandomValueRange") ||
                        (p is MethodCallExpr && p.nameAsString in setOf("generateInt", "generateFloat", "getMin", "getMax"))
                    if (expectsRvr && (p !is MethodCallExpr || p.nameAsString != "asRandomValueRange")) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.asRandomValueRange(${call.clone()})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "getLootedEntity" -> if (call.arguments.isEmpty() && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$sStr.get(net.minecraft.loot.LootParameters.THIS_ENTITY)"))
                    changed = true
                }
                "getEffectiveWeight" -> if (call.arguments.size == 1 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("LootEntry") || "Entry" in sType || "entry" in sStr.orEmpty().lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getLootEntryEffectiveWeight($sStr, ${call.getArgument(0)})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "addLoot" -> if (call.arguments.size == 3 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("LootEntry") || "Entry" in sType || "entry" in sStr.orEmpty().lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.addLootFromEntry($sStr, ${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "onSheared" -> if (call.arguments.size == 4 && sc != null) {
                    val args = call.arguments.toList()
                    call.setArguments(NodeList(StaticJavaParser.parseExpression("((net.minecraft.entity.player.PlayerEntity) null)"), args[0].clone(), args[1].clone(), args[2].clone(), args[3].clone()))
                    changed = true
                }
                "handleHookRetraction" -> if (call.arguments.isEmpty() && sc != null && ("fishingBobber" in sStr.orEmpty() || resolvedOrInferred(sc)?.endsWith("FishingBobberEntity") == true)) {
                    call.addArgument(StaticJavaParser.parseExpression("net.minecraft.item.ItemStack.EMPTY"))
                    changed = true
                }
                "isTopSolid" -> if (call.arguments.isEmpty() && sc != null) {
                    call.setName("isSolid")
                    changed = true
                }
                "notifyNeighborsRespectDebug" -> if (call.arguments.size == 3 && sc != null) {
                    call.setName("notifyNeighborsOfStateChange")
                    call.setArguments(NodeList(call.getArgument(0).clone(), call.getArgument(1).clone()))
                    changed = true
                }
                "scheduleBlockUpdate" -> if (call.arguments.size == 4 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$sStr.getPendingBlockTicks().scheduleTick(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                    changed = true
                }
                "getPotionDurationString" -> if (call.arguments.size == 2 && sStr?.substringAfterLast('.') in setOf("Effect", "Potion")) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.potion.EffectUtils.getPotionDurationString(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "writeBaseAttributeMapToNBT" -> if (call.arguments.size == 1 && sStr?.substringAfterLast('.') in setOf("Attributes", "SharedMonsterAttributes")) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).serialize()"))
                    changed = true
                }
                "placeDoor" -> if (call.arguments.size == 5 && sStr?.substringAfterLast('.') in setOf("TallBlockItem", "ItemDoor")) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.placeDoor(${call.arguments.joinToString(", ")})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "grow" -> if (call.arguments.size == 4 && sc != null && sStr !in setOf("this", "super")) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    val a0Type = resolvedOrInferred(call.getArgument(0)).orEmpty()
                    if (("IGrowable" in sType || "growable" in sStr.orEmpty().lowercase()) && "ServerWorld" !in a0Type) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.growBlock($sStr, ${call.arguments.joinToString(", ")})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "getProperties" -> if (call.arguments.isEmpty() && sc != null) {
                    val p = call.parentNode.orElse(null) as? MethodCallExpr
                    if (p != null && p.nameAsString == "newLinkedHashMap" && p.scope.map { it.toString().substringAfterLast('.') == "Maps" }.orElse(false)) {
                        call.setName("getValues")
                        changed = true
                    }
                }
                "getPropertyString" -> if (call.arguments.size == 1 && sc is com.github.javaparser.ast.expr.ThisExpr) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getBlockPropertyString(${call.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "setHarvestLevel" -> if (call.arguments.size == 2 && sStr == "super") {
                    val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    if (stmt != null && stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "beginLeavesDecay" -> if (call.arguments.size == 3 && sStr == "super") {
                    val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    if (stmt != null && stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "canSustainLeaves" -> if (call.arguments.size == 3 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).isIn(net.minecraft.tags.BlockTags.LOGS)"))
                    changed = true
                }
                "setSpeed" -> if (call.arguments.size == 1 && sc is MethodCallExpr && sc.nameAsString == "getLookController" && sc.arguments.isEmpty()) {
                    val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    if (stmt != null && stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "update" -> if (call.arguments.isEmpty() && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("ITickableTileEntity") || sType.endsWith("ITickable") || "furnace" in sStr.orEmpty().lowercase()) {
                        call.setName("tick")
                        changed = true
                    }
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "getEntityWorld" && call.arguments.isEmpty() && call.scope.isPresent) {
                val sc = call.scope.get()
                val sType = resolvedOrInferred(sc).orEmpty()
                if (sType.endsWith("MinecraftServer") || "server" in sc.toString().lowercase() || "ServerLifecycleHooks" in sc.toString()) {
                    call.setName("func_241755_D_")
                    changed = true
                }
            } else if (call.nameAsString == "getAngler" && call.arguments.isEmpty() && call.scope.isPresent) {
                val sc = call.scope.get()
                val sType = resolvedOrInferred(sc).orEmpty()
                if (sType.endsWith("FishingBobberEntity") || "bobber" in sc.toString().lowercase() || "fishHook" in sc.toString()) {
                    call.setName("func_234606_i_")
                    changed = true
                }
            } else if (call.nameAsString == "safeWrite" && call.arguments.size == 2 && call.scope.map { it.toString().substringAfterLast('.') == "CompressedStreamTools" }.orElse(false)) {
                call.setName("write")
                changed = true
            } else if (call.nameAsString == "addExperience" && call.arguments.size == 1 && call.scope.isPresent) {
                val sc = call.scope.get()
                val sType = resolvedOrInferred(sc).orEmpty()
                if (sType.endsWith("PlayerEntity") || sType.endsWith("ServerPlayerEntity") || "player" in sc.toString().lowercase()) {
                    call.setName("giveExperiencePoints")
                    changed = true
                }
            }
        }

        return changed
    }

    private fun rewriteBatch31KApiCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val compatPkg = env.compatPkg
        val modelCompatPkg = env.modelCompatPkg
        val idx = env.batch31I
        var changed = false

        fun resolvedOrInferred(expr: com.github.javaparser.ast.expr.Expression): String? =
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, expr)

        // 1. Class-level Batch 31K fixes: LootTable subclasses, CraftingScreen ctors, BiomeDecorator.getProfiler, ISound.isGlobal
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val superSimples = cls.extendedTypes.map { it.nameAsString.substringAfterLast('.') }
            val implSimples = cls.implementedTypes.map { it.nameAsString.substringAfterLast('.') }
            val clsFqn = cls.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) cls.nameAsString else "${env.cuPkg}.${cls.nameAsString}")

            if (clsFqn in idx.lootTableFqns || superSimples.any { it == "LootTable" }) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (sup != null && !sup.isThis && sup.arguments.size == 1) {
                        val pools = sup.getArgument(0).clone()
                        sup.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("net.minecraft.loot.LootParameterSets.GENERIC"),
                                pools,
                                StaticJavaParser.parseExpression("new net.minecraft.loot.functions.ILootFunction[0]"),
                            )
                        )
                        changed = true
                    }
                }
                for (m in cls.methods) {
                    if (m.nameAsString == "generateLootForPools" && m.annotations.removeIf { it.nameAsString == "Override" }) {
                        changed = true
                    }
                }
            }
            if (superSimples.any { it in setOf("CraftingScreen", "GuiCrafting") }) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                    if (!sup.isThis && sup.arguments.size == 2) {
                        val containerAssign = ctor.body.statements.filterIsInstance<com.github.javaparser.ast.stmt.ExpressionStmt>().firstOrNull { st ->
                            val a = st.expression as? com.github.javaparser.ast.expr.AssignExpr ?: return@firstOrNull false
                            (a.target.toString() == "this.container" || a.target.toString() == "container")
                        }
                        val playerArg = sup.getArgument(0).clone()
                        val containerExpr = if (containerAssign != null) {
                            (containerAssign.expression as com.github.javaparser.ast.expr.AssignExpr).value.clone()
                        } else {
                            StaticJavaParser.parseExpression("new net.minecraft.inventory.container.WorkbenchContainer(0, $playerArg)")
                        }
                        sup.setArguments(
                            NodeList(
                                containerExpr,
                                playerArg,
                                StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent(\"Crafting\")"),
                            )
                        )
                        containerAssign?.remove()
                        changed = true
                    }
                }
            }
            if ("ISound" in implSimples && cls.methods.none { it.nameAsString == "isGlobal" && it.parameters.isEmpty() }) {
                val hasParentField = cls.fields.any { f -> f.variables.any { it.nameAsString == "parent" } }
                val retExpr = if (hasParentField) "this.parent != null && this.parent.isGlobal()" else "false"
                val m = cls.addMethod("isGlobal", com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("boolean")
                m.setBody(StaticJavaParser.parseBlock("{ return $retExpr; }"))
                changed = true
            }
            for (m in cls.methods) {
                if (m.nameAsString == "getProfiler" && m.parameters.isEmpty() && m.typeAsString.substringAfterLast('.') == "Profiler") {
                    m.setType("net.minecraft.profiler.IProfiler")
                    changed = true
                }
            }
        }

        // 2. Ambiguous ShapedOreRecipe / ShapelessOreRecipe(null, ...)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tSimple = oce.type.nameAsString.substringAfterLast('.')
            if (tSimple in setOf("ShapedOreRecipe", "ShapelessOreRecipe") && oce.arguments.size >= 2 && oce.getArgument(0).isNullLiteralExpr) {
                oce.setArgument(0, StaticJavaParser.parseExpression("((net.minecraft.util.ResourceLocation) null)"))
                changed = true
            } else if (idx.stringParamCtors[tSimple to oce.arguments.size] != null) {
                for (strIdx in idx.stringParamCtors[tSimple to oce.arguments.size]!!) {
                    if (strIdx < oce.arguments.size && oce.getArgument(strIdx).toString().endsWith(".getDisplayName()")) {
                        oce.setArgument(strIdx, StaticJavaParser.parseExpression("(${oce.getArgument(strIdx)}).getString()"))
                        changed = true
                    }
                }
            } else if (tSimple in setOf("ImageButton", "GuiButtonImage") && oce.arguments.size == 9) {
                val a0Type = resolvedOrInferred(oce.getArgument(0)).orEmpty()
                val a8Type = resolvedOrInferred(oce.getArgument(8)).orEmpty()
                val looksLegacyId = (a0Type in setOf("int", "java.lang.Integer", "") || oce.getArgument(0).isIntegerLiteralExpr) &&
                    ("ResourceLocation" in a8Type || oce.getArgument(8).toString().endsWith("_TEXTURES") || "GUI" in oce.getArgument(8).toString())
                if (looksLegacyId) {
                    val x = oce.getArgument(1)
                    val y = oce.getArgument(2)
                    val w = oce.getArgument(3)
                    val h = oce.getArgument(4)
                    val tx = oce.getArgument(5)
                    val ty = oce.getArgument(6)
                    val diffY = oce.getArgument(7)
                    val tex = oce.getArgument(8)
                    val pressAction = "modporterBtn -> { try { this.actionPerformed(modporterBtn); } catch (java.io.IOException modporterEx) { throw new RuntimeException(modporterEx); } }"
                    oce.setArguments(
                        NodeList(x.clone(), y.clone(), w.clone(), h.clone(), tx.clone(), ty.clone(), diffY.clone(), tex.clone(), StaticJavaParser.parseExpression(pressAction))
                    )
                    changed = true
                }
            }
        }

        // 3. FieldAccessExprs (FluidStack.tag, Biome.topBlock/fillerBlock, GuiContainer.inventorySlots, ParticleTypes.ITEM_CRACK)
        for (stmt in cu.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
            val assign = stmt.expression as? com.github.javaparser.ast.expr.AssignExpr ?: continue
            val fa = assign.target as? FieldAccessExpr ?: continue
            if (fa.nameAsString in setOf("topBlock", "fillerBlock")) {
                val sType = resolvedOrInferred(fa.scope).orEmpty()
                if (sType.endsWith("Biome") || "biome" in fa.scope.toString().lowercase()) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val sc = fa.scope.toString()
            val p = fa.parentNode.orElse(null)
            when (fa.nameAsString) {
                "tag" -> if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                    val sType = resolvedOrInferred(fa.scope).orEmpty()
                    val encM = fa.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val declT = encM?.parameters?.firstOrNull { it.nameAsString == sc }?.typeAsString
                        ?: encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == sc }?.typeAsString
                    if (sType.endsWith("FluidStack") || sType.endsWith("ItemStack") || declT in setOf("FluidStack", "ItemStack")) {
                        fa.replace(StaticJavaParser.parseExpression("$sc.getTag()"))
                        changed = true
                    }
                }
                "inventorySlots" -> if (sc !in setOf("this", "super")) {
                    val sType = resolvedOrInferred(fa.scope).orEmpty()
                    if ("ContainerScreen" in sType || "getGuiContainer" in sc) {
                        fa.replace(StaticJavaParser.parseExpression("$sc.getContainer()"))
                        changed = true
                    }
                }
                "ITEM_CRACK" -> if (sc.substringAfterLast('.') in setOf("ParticleTypes", "EnumParticleTypes")) {
                    fa.setName("ITEM")
                    changed = true
                }
            }
        }

        // 4. Wrap `List<String> toolTip = event.getToolTip();` (or VariableDeclarator) cleanly
        for (vd in cu.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).toList()) {
            if (vd.typeAsString in setOf("List<String>", "java.util.List<String>", "List<java.lang.String>") &&
                vd.initializer.isPresent && vd.initializer.get().toString().endsWith(".getToolTip()")
            ) {
                val init = vd.initializer.get()
                vd.setInitializer(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.asStringTooltipList($init)"))
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                changed = true
            }
        }

        // 5. Rewrite `return manager.loadTexture(...)` where loadTexture returns void -> statement + return true;
        for (ret in cu.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).toList()) {
            val mc = ret.expression.orElse(null) as? MethodCallExpr ?: continue
            if (mc.nameAsString == "loadTexture" && mc.arguments.size == 2 && mc.scope.isPresent) {
                val block = ret.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: continue
                val i = block.statements.indexOf(ret)
                if (i >= 0) {
                    val callCopy = mc.clone()
                    ret.replace(com.github.javaparser.ast.stmt.ExpressionStmt(callCopy))
                    block.statements.add(i + 1, StaticJavaParser.parseStatement("return true;"))
                    changed = true
                }
            }
        }

        // 6. Post-order MethodCallExprs for Batch 31K
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val sStr = sc?.toString()
            when (call.nameAsString) {
                "hasTagCompound" -> if (call.arguments.isEmpty() && sc != null && sc !is com.github.javaparser.ast.expr.ThisExpr) {
                    val sSimple = resolvedOrInferred(sc)?.substringAfterLast('.')
                    if (sSimple == null || sSimple in setOf("ItemStack", "Object")) {
                        call.setName("hasTag")
                        changed = true
                    }
                }
                "getTagCompound" -> if (call.arguments.isEmpty() && sc != null && sc !is com.github.javaparser.ast.expr.ThisExpr) {
                    val sSimple = resolvedOrInferred(sc)?.substringAfterLast('.')
                    if (sSimple == null || sSimple in setOf("ItemStack", "Object")) {
                        call.setName("getTag")
                        changed = true
                    }
                }
                "apply" -> if (call.arguments.size == 1 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("BlockStateMatcher") || sType.endsWith("BlockMatcher")) {
                        call.setName("test")
                        changed = true
                    }
                }
                "getName" -> if (call.arguments.isEmpty() && sc != null) {
                    if (sc is MethodCallExpr && sc.nameAsString == "getDimensionType" && sc.arguments.isEmpty() && sc.scope.isPresent) {
                        val inner = sc.scope.get()
                        if ("worldProvider" in inner.toString() || resolvedOrInferred(inner)?.endsWith("WorldProvider") == true) {
                            call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getDimensionName($inner)"))
                            env.onNeedsWorldCompat()
                            cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                            changed = true
                        }
                    } else if (sc !is com.github.javaparser.ast.expr.ClassExpr) {
                        val scType = resolvedOrInferred(sc).orEmpty()
                        if (!scType.startsWith("java.lang.Class") && ("ModContainer" in scType || "findModContainer" in sStr.orEmpty())) {
                            call.replace(StaticJavaParser.parseExpression("$sStr.getModInfo().getDisplayName()"))
                            changed = true
                        }
                    }
                }
                "setBlockState" -> if (call.arguments.size == 4 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("ChunkPrimer") || "primer" in sStr.orEmpty().lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$sStr.setBlockState(new net.minecraft.util.math.BlockPos(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}), ${call.getArgument(3)}, false)"))
                        changed = true
                    }
                }
                "canFillFluidType" -> if (call.arguments.size == 1 && sStr == "super") {
                    call.setName("isFluidValid")
                    changed = true
                }
                "setTileEntity" -> if (call.arguments.size == 1 && sc != null && ("Tank" in resolvedOrInferred(sc).orEmpty() || "tank" in sStr.orEmpty().lowercase())) {
                    val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    if (stmt != null && stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "drainInternal" -> if (call.arguments.size == 2 && sc != null) {
                    val act = if (call.getArgument(1).toString() == "false") {
                        "net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE"
                    } else if (call.getArgument(1).toString() == "true") {
                        "net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE"
                    } else {
                        "((${call.getArgument(1)}) ? net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE : net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE)"
                    }
                    call.replace(StaticJavaParser.parseExpression("$sStr.drain(${call.getArgument(0)}, $act)"))
                    changed = true
                }
                "renderRightArm", "renderLeftArm" -> if (call.arguments.size == 1 && sc != null) {
                    val pArg = call.getArgument(0)
                    call.setArguments(
                        NodeList(
                            StaticJavaParser.parseExpression("new com.mojang.blaze3d.matrix.MatrixStack()"),
                            StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource()"),
                            StaticJavaParser.parseExpression("15728880"),
                            pArg.clone(),
                        )
                    )
                    changed = true
                }
                "setIngameFocus" -> if (call.arguments.isEmpty() && sc != null) {
                    call.setName("setGameFocused")
                    call.addArgument("true")
                    changed = true
                }
                "setItemFrame" -> if (call.arguments.size == 1 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType.endsWith("ItemStack") || "stack" in sStr.orEmpty().lowercase()) {
                        val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                        if (stmt != null && stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                            stmt.remove()
                            changed = true
                        }
                    }
                }
                "dropItemWithOffset" -> if (call.arguments.size == 3) {
                    val item = call.getArgument(0)
                    val count = call.getArgument(1)
                    val yOff = call.getArgument(2)
                    val prefix = if (sStr != null) "$sStr." else "this."
                    call.replace(StaticJavaParser.parseExpression("${prefix}entityDropItem(new net.minecraft.item.ItemStack($item, $count), $yOff)"))
                    changed = true
                }
                "slotChangedCraftingGrid" -> if (call.arguments.size == 4 && sc == null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.slotChangedCraftingGrid(${call.arguments.joinToString(", ")})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "setParticleTexture" -> if (call.arguments.size == 1 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.setParticleSprite($sStr, ${call.getArgument(0)})"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "canEntitySpawn", "doSpecialSpawn" -> if (call.arguments.size == 6 && sStr?.substringAfterLast('.') == "ForgeEventFactory") {
                    call.addArgument("net.minecraft.entity.SpawnReason.NATURAL")
                    changed = true
                }
                "getNearestAttackablePlayer" -> if (call.arguments.size == 3 && sc != null) {
                    call.setName("getClosestPlayer")
                    call.setArguments(NodeList(call.getArgument(0).clone(), call.getArgument(1).clone()))
                    changed = true
                }
                "handleMaterialAcceleration" -> if (call.arguments.size == 3 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.handleMaterialAcceleration($sStr, ${call.arguments.joinToString(", ")})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "drawGuiContainerBackgroundLayer" -> if (call.arguments.size == 3 && sc == null) {
                    val args = call.arguments.toList()
                    call.setArguments(NodeList(StaticJavaParser.parseExpression("new com.mojang.blaze3d.matrix.MatrixStack()"), args[0].clone(), args[1].clone(), args[2].clone()))
                    changed = true
                }
                "initVisuals" -> if (call.arguments.size == 2 && "recipeBook" in sStr.orEmpty()) {
                    val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    if (stmt != null && stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "keyPressed" -> if (call.arguments.size == 2 && "recipeBook" in sStr.orEmpty()) {
                    call.setArguments(NodeList(call.getArgument(1).clone(), StaticJavaParser.parseExpression("0"), StaticJavaParser.parseExpression("0")))
                    changed = true
                }
                "getWorldInfo" -> if (call.arguments.size == 1 && sc != null && ("SaveFormat" in resolvedOrInferred(sc).orEmpty() || "save" in sStr.orEmpty().lowercase())) {
                    call.replace(StaticJavaParser.parseExpression("((net.minecraft.world.storage.IWorldInfo) null)"))
                    changed = true
                }
                "launchIntegratedServer" -> if (call.arguments.size == 3 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$sStr.loadWorld(${call.getArgument(0)})"))
                    changed = true
                }
                "getItemToolTip" -> if (call.arguments.size == 1) {
                    val prefix = if (sStr != null) "$sStr." else "this."
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.asStringTooltipList(${prefix}getTooltipFromItem(${call.getArgument(0)}))"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getDistanceSq" -> if (call.arguments.size == 3 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    if (sType in idx.distanceMethodClasses || sType.substringAfterLast('.') in idx.distanceMethodClasses) {
                        call.setName("getDistance")
                        changed = true
                    }
                }
                "makeFromResource" -> if (call.arguments.size == 1 && sStr?.substringAfterLast('.') == "PngSizeInfo") {
                    val res = call.getArgument(0)
                    call.replace(StaticJavaParser.parseExpression("new net.minecraft.client.renderer.texture.PngSizeInfo(($res).getLocation().toString(), ($res).getInputStream())"))
                    changed = true
                }
                "loadSprite", "loadSpriteFrames" -> if (call.arguments.size == 2 && "sprite" in sStr.orEmpty().lowercase()) {
                    val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    if (stmt != null && stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "getMissingSprite" -> if (call.arguments.isEmpty() && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$sStr.getSprite(net.minecraft.client.renderer.texture.MissingTextureSprite.getLocation())"))
                    changed = true
                }
                "glGenTextures" -> if (call.arguments.isEmpty() && sStr?.substringAfterLast('.') == "TextureUtil") {
                    call.setName("generateTextureId")
                    changed = true
                }
                "getMusicRecord" -> if (call.arguments.size == 1 && sStr?.substringAfterLast('.') in setOf("SimpleSound", "PositionedSoundRecord")) {
                    call.setName("music")
                    changed = true
                }
            }
        }

        return changed
    }

    private fun rewriteBatch31LApiCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val compatPkg = env.compatPkg
        val modelCompatPkg = env.modelCompatPkg
        val metadata = env.metadata
        val sdkContext = env.sdkContext
        val localHelperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val netCompatPkg = sdkContext?.bridgePackage("ModporterLegacyNetworkBridge", localHelperPkg) ?: localHelperPkg
        val lwjglPkg = sdkContext?.bridgePackage("ModporterLegacyLwjgl", localHelperPkg) ?: localHelperPkg
        val idx = env.batch31I
        var changed = false

        fun resolvedOrInferred(expr: com.github.javaparser.ast.expr.Expression): String? =
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, expr)

        fun isDeclTypeMatch(expr: com.github.javaparser.ast.expr.Expression, targets: Set<String>): Boolean {
            val res = resolvedOrInferred(expr)
            if (res != null && (res in targets || res.substringAfterLast('.') in targets)) return true
            val ident = expr.toString().substringAfterLast('.').substringBefore('[').trim()
            val encM = expr.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
            val encC = expr.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
            val decl = encM?.parameters?.firstOrNull { it.nameAsString == ident }?.typeAsString
                ?: encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == ident }?.typeAsString
                ?: encC?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == ident }?.typeAsString
            return decl != null && (decl in targets || decl.substringAfterLast('.').substringBefore('<') in targets)
        }

        val tickableSimples = idx.tickableClassFqns.mapTo(HashSet()) { it.substringAfterLast('.') } +
            setOf("ITickable", "ITickableTileEntity")

        // 0. Ensure BufferBuilder / Mutable imports when referenced directly
        if (cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "BufferBuilder" && !it.scope.isPresent } &&
            cu.imports.none { !it.isAsterisk && it.nameAsString == "net.minecraft.client.renderer.BufferBuilder" }
        ) {
            cu.addImport("net.minecraft.client.renderer.BufferBuilder")
            changed = true
        }

        // 1. Class-level fixes: MouseHelper, EntityModel, LivingRenderer, TileEntityRenderer, Ingredient, FluidTank, HurtByTargetGoal, RangedAttribute, getMovementSpeed, LayerRenderer
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val superSimples = cls.extendedTypes.map { it.nameAsString.substringAfterLast('.') }
            val clsFqn = cls.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) cls.nameAsString else "${env.cuPkg}.${cls.nameAsString}")

            if ("MouseHelper" in superSimples) {
                if (cls.constructors.isEmpty()) {
                    val c = cls.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                    c.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(net.minecraft.client.Minecraft.getInstance());"))
                    changed = true
                } else {
                    for (c in cls.constructors) {
                        val first = c.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                        if (first == null) {
                            c.body.addStatement(0, StaticJavaParser.parseExplicitConstructorInvocationStmt("super(net.minecraft.client.Minecraft.getInstance());"))
                            changed = true
                        }
                    }
                }
            }

            if (superSimples.any { it in setOf("EntityModel", "ModelBase") }) {
                for (stmt in cls.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
                    val mc = stmt.expression as? MethodCallExpr ?: continue
                    if (mc.nameAsString == "setRotationAngles" && mc.scope.map { it.toString() == "super" }.orElse(false)) {
                        if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                            stmt.remove()
                            changed = true
                        }
                    }
                }
            }

            if (superSimples.any { it in setOf("LivingRenderer", "MobRenderer", "RenderLiving", "RenderLivingBase") } ||
                clsFqn in idx.livingRendererFqns
            ) {
                for (stmt in cls.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
                    val ex = stmt.expression
                    val mc = ex as? MethodCallExpr
                    if (mc != null && mc.nameAsString in setOf("setDoRenderBrightness", "renderLeash", "doRenderShadowAndFire", "renderLivingLabel") &&
                        mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)
                    ) {
                        if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                            stmt.remove()
                            changed = true
                        }
                    }
                }
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.findCompilationUnit().isEmpty) continue
                    if (mc.nameAsString == "setDoRenderBrightness" && mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)) {
                        mc.replace(StaticJavaParser.parseExpression("false"))
                        changed = true
                    }
                }
            }

            if (superSimples.any { it in setOf("TileEntityRenderer", "TileEntitySpecialRenderer") }) {
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.findCompilationUnit().isEmpty) continue
                    if (mc.nameAsString == "getWorld" && mc.arguments.isEmpty() && mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)) {
                        mc.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().world"))
                        changed = true
                    }
                }
            }

            if (clsFqn in idx.livingFloatMovementSpeedFqns || cls.nameAsString in idx.livingFloatMovementSpeedFqns) {
                for (m in cls.methods) {
                    if (m.nameAsString == "getMovementSpeed" && m.parameters.isEmpty() && m.typeAsString.substringAfterLast('.') != "boolean") {
                        m.annotations.removeIf { it.nameAsString == "Override" }
                        m.setName("getLegacyMovementSpeed")
                        changed = true
                    }
                }
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "getMovementSpeed" && mc.arguments.isEmpty() && mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)) {
                        mc.setName("getLegacyMovementSpeed")
                        changed = true
                    }
                }
            }

            if ("Ingredient" in superSimples) {
                for (c in cls.constructors) {
                    val sup = c.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                    if (!sup.isThis && sup.arguments.size == 1) {
                        val a0 = sup.getArgument(0)
                        val a0Type = resolvedOrInferred(a0).orEmpty()
                        if ("Stream" !in a0Type) {
                            if (a0.isIntegerLiteralExpr || a0.toString() == "0") {
                                sup.setArgument(0, StaticJavaParser.parseExpression("java.util.stream.Stream.empty()"))
                                changed = true
                            } else if ("ItemStack" in a0Type || "stack" in a0.toString().lowercase()) {
                                sup.setArgument(0, StaticJavaParser.parseExpression("java.util.stream.Stream.of(new net.minecraft.item.crafting.Ingredient.SingleItemList($a0))"))
                                changed = true
                            }
                        }
                    }
                }
            }

            if ("FluidTank" in superSimples) {
                for (c in cls.constructors) {
                    val sup = c.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                    if (!sup.isThis && sup.arguments.size == 3) {
                        val fluidArg = sup.getArgument(0).clone()
                        val amtArg = sup.getArgument(1).clone()
                        val capArg = sup.getArgument(2).clone()
                        sup.setArguments(NodeList(capArg))
                        c.body.statements.add(1, StaticJavaParser.parseStatement("if ($fluidArg != null && $amtArg > 0) this.setFluid(new net.minecraftforge.fluids.FluidStack($fluidArg, $amtArg));"))
                        changed = true
                    }
                }
            }

            if (superSimples.any { it in setOf("HurtByTargetGoal", "EntityAIHurtByTarget") }) {
                for (c in cls.constructors) {
                    val sup = c.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                    if (!sup.isThis && sup.arguments.size == 2) {
                        val a1 = sup.getArgument(1)
                        val a1Type = resolvedOrInferred(a1).orEmpty()
                        if (a1 is com.github.javaparser.ast.expr.BooleanLiteralExpr || a1Type == "boolean") {
                            val callsHelp = (a1 as? com.github.javaparser.ast.expr.BooleanLiteralExpr)?.value ?: true
                            sup.setArguments(NodeList(sup.getArgument(0).clone()))
                            if (callsHelp) {
                                c.body.statements.add(1, StaticJavaParser.parseStatement("this.setCallsForHelp();"))
                            }
                            changed = true
                        }
                    }
                }
            }

            if ("RangedAttribute" in superSimples) {
                for (c in cls.constructors) {
                    val sup = c.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                    if (!sup.isThis && sup.arguments.size == 5) {
                        sup.setArguments(NodeList(sup.getArgument(1).clone(), sup.getArgument(2).clone(), sup.getArgument(3).clone(), sup.getArgument(4).clone()))
                        changed = true
                    }
                }
            }

            if (cls.methods.any { "LootEntry.Serializer" in it.toString() } || cls.fields.any { "LootEntry.Serializer" in it.toString() }) {
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.findCompilationUnit().isEmpty) continue
                    if (mc.nameAsString == "create" && mc.arguments.isEmpty() && "GsonBuilder" in mc.toString() && "LootEntry.Serializer" in mc.toString()) {
                        mc.replace(StaticJavaParser.parseExpression("net.minecraft.loot.LootSerializers.func_237388_c_().create()"))
                        changed = true
                    }
                }
            }

            if (superSimples.any { it in setOf("LivingRenderer", "MobRenderer", "EntityRenderer", "RenderLiving", "RenderLivingBase", "PlayerRenderer", "RenderPlayer") }) {
                for (oce in cls.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.findCompilationUnit().isEmpty) continue
                    val tName = oce.type.nameAsString.substringAfterLast('.')
                    val arities = idx.layerCtorArities[tName] ?: continue
                    if ((oce.arguments.size + 1) in arities) {
                        val a0Str = oce.getArgument(0)?.toString().orEmpty()
                        if (a0Str != "this" && "renderer" !in a0Str.lowercase()) {
                            oce.arguments.add(0, StaticJavaParser.parseExpression("this"))
                            changed = true
                        }
                    }
                }
            }
        }

        // 2. Replace 2-arg PlayerEntity(world, gameProfile), 3-arg Framebuffer, 0-arg CritParticle.MagicFactory, 0-arg WorldVertexBufferUploader, 4-arg FontRenderer, 1-arg VertexFormat, 1-arg LootTableManager, 6-arg LootContext, 2-arg RenderItemInFrameEvent, 1-arg GoalSelector
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tSimple = oce.type.nameAsString.substringAfterLast('.')
            when (tSimple) {
                "WorldVertexBufferUploader" -> if (oce.arguments.isEmpty()) {
                    oce.replace(StaticJavaParser.parseExpression("((net.minecraft.client.renderer.WorldVertexBufferUploader) null)"))
                    changed = true
                }
                "FontRenderer" -> if (oce.arguments.size == 4) {
                    oce.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.createLegacyFontRenderer()"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "Framebuffer" -> if (oce.arguments.size == 3) {
                    oce.addArgument(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.IS_RUNNING_ON_MAC"))
                    changed = true
                }
                "MagicFactory" -> if (oce.arguments.isEmpty() && ("CritParticle" in oce.type.toString() || "ParticleCrit" in oce.type.toString())) {
                    oce.addArgument(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.dummyAnimatedSprite()"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "VertexFormat" -> if (oce.arguments.size == 1) {
                    val a0 = oce.getArgument(0)
                    if ("getElements" !in a0.toString() && (resolvedOrInferred(a0)?.endsWith("VertexFormat") == true || "format" in a0.toString().lowercase())) {
                        oce.setArgument(0, StaticJavaParser.parseExpression("($a0).getElements()"))
                        changed = true
                    }
                }
                "PlayerEntity", "EntityPlayer" -> if (oce.arguments.size == 2) {
                    val w = oce.getArgument(0).clone()
                    val gp = oce.getArgument(1).clone()
                    oce.setArguments(NodeList(w, StaticJavaParser.parseExpression("net.minecraft.util.math.BlockPos.ZERO"), StaticJavaParser.parseExpression("0.0F"), gp))
                    changed = true
                }
                "RenderItemInFrameEvent" -> if (oce.arguments.size == 2) {
                    oce.addArgument(StaticJavaParser.parseExpression("new com.mojang.blaze3d.matrix.MatrixStack()"))
                    oce.addArgument(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource()"))
                    oce.addArgument(StaticJavaParser.parseExpression("15728880"))
                    changed = true
                }
                "GoalSelector", "EntityAITasks" -> if (oce.arguments.size == 1 && "::" !in oce.getArgument(0).toString() && "->" !in oce.getArgument(0).toString()) {
                    val a0 = oce.getArgument(0)
                    if (a0 is MethodCallExpr && a0.nameAsString == "getProfiler" && a0.scope.isPresent) {
                        oce.setArgument(0, StaticJavaParser.parseExpression("${a0.scope.get()}::getProfiler"))
                    } else {
                        oce.setArgument(0, StaticJavaParser.parseExpression("() -> $a0"))
                    }
                    changed = true
                }
                "LootTableManager" -> if (oce.arguments.size == 1 && ("File" in oce.getArgument(0).toString() || "saveHandler" in oce.getArgument(0).toString())) {
                    oce.setArgument(0, StaticJavaParser.parseExpression("new net.minecraft.loot.LootPredicateManager()"))
                    changed = true
                }
                "LootContext" -> if (oce.arguments.size == 6) {
                    oce.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.createLootContext(${oce.getArgument(0)}, ${oce.getArgument(1)}, ${oce.getArgument(2)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "StringTextComponent" -> if (oce.arguments.size == 1 && oce.getArgument(0) is com.github.javaparser.ast.expr.ConditionalExpr) {
                    val cond = oce.getArgument(0) as com.github.javaparser.ast.expr.ConditionalExpr
                    var condChanged = false
                    if ("getName()" in cond.thenExpr.toString() && !cond.thenExpr.toString().endsWith(".getString()")) {
                        cond.setThenExpr(StaticJavaParser.parseExpression("(${cond.thenExpr}).getString()"))
                        condChanged = true
                    }
                    if ("getName()" in cond.elseExpr.toString() && !cond.elseExpr.toString().endsWith(".getString()")) {
                        cond.setElseExpr(StaticJavaParser.parseExpression("(${cond.elseExpr}).getString()"))
                        condChanged = true
                    }
                    if (condChanged) changed = true
                }
            }
        }
        // Framebuffer subclass 3-arg super(...)
        for (sup in cu.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).toList()) {
            if (!sup.isThis && sup.arguments.size == 3) {
                val encCls = sup.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (encCls?.extendedTypes?.any { it.nameAsString.substringAfterLast('.') == "Framebuffer" } == true) {
                    sup.addArgument(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.IS_RUNNING_ON_MAC"))
                    changed = true
                }
            }
        }

        // 3. IShapedRecipe<CraftingInventory> generic param & Iterable/Iterator<Mutable> -> <BlockPos>
        if (cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ICraftingRecipe" }) {
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.nameAsString == "IShapedRecipe" && t.typeArguments.isEmpty &&
                    t.parentNode.orElse(null) !is com.github.javaparser.ast.expr.InstanceOfExpr
                ) {
                    t.setTypeArguments(StaticJavaParser.parseType("net.minecraft.inventory.CraftingInventory"))
                    changed = true
                }
            }
        }
        for (vd in cu.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).toList()) {
            val initStr = vd.initializer.orElse(null)?.toString().orEmpty()
            if ("getAllInBoxMutable" in initStr && "Mutable" in vd.typeAsString) {
                val t = vd.type as? ClassOrInterfaceType
                if (t != null && t.nameAsString in setOf("Iterable", "Iterator")) {
                    t.setTypeArguments(StaticJavaParser.parseType("net.minecraft.util.math.BlockPos"))
                    changed = true
                }
            } else if (vd.typeAsString.substringAfterLast('.').substringBefore('<') == "ItemRenderer" && "itemRenderer" in initStr && "gameRenderer" in initStr) {
                vd.setType("net.minecraft.client.renderer.FirstPersonRenderer")
                changed = true
            } else if ("getWindow()" in initStr && vd.typeAsString.substringAfterLast('.') == "ScaledResolution") {
                vd.setInitializer(StaticJavaParser.parseExpression("new $netCompatPkg.ModporterLegacyNetworkBridge.ScaledResolution(net.minecraft.client.Minecraft.getInstance())"))
                cu.addImport("$netCompatPkg.ModporterLegacyNetworkBridge")
                changed = true
            }
        }

        // 4. ForEachStmt over IForgeRegistry<IRecipeSerializer<?>> -> getLegacyRecipes(registry)
        for (fe in cu.findAll(com.github.javaparser.ast.stmt.ForEachStmt::class.java).toList()) {
            val vType = fe.variable.commonType.asString().substringAfterLast('.').substringBefore('<')
            if (vType == "ICraftingRecipe") {
                val iterType = resolvedOrInferred(fe.iterable).orEmpty()
                if ("IForgeRegistry" in iterType || isDeclTypeMatch(fe.iterable, setOf("IForgeRegistry"))) {
                    fe.setIterable(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getLegacyRecipes(${fe.iterable})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
            }
        }

        // 5. Remove obsolete statements & handle Matrix4f.transform(Vector4f)
        for (stmt in cu.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val ex = stmt.expression
            if (ex is com.github.javaparser.ast.expr.AssignExpr) {
                val tStr = ex.target.toString()
                if (tStr.endsWith(".scheduledTasks") || tStr == "Particle.cameraViewDir" || tStr.endsWith("Particle.cameraViewDir")) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                    continue
                }
            }
            val mc = ex as? MethodCallExpr ?: continue
            val sStr = mc.scope.orElse(null)?.toString()
            when (mc.nameAsString) {
                "renderHand", "setupOverlayRendering" -> if (sStr != null && ("gameRenderer" in sStr || "GameRenderer" in resolvedOrInferred(mc.scope.get()).orEmpty())) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "renderItemInFirstPerson" -> if (mc.arguments.size == 7 && sStr != null && ("ItemRenderer" in sStr || "getItemRenderer" in sStr)) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "setBidiFlag", "setOutsideBorder", "addEventListener", "removeEventListener", "setDirty" -> if (mc.arguments.size == 1) {
                    val drop = when (mc.nameAsString) {
                        "setBidiFlag" -> "FontRenderer" in resolvedOrInferred(mc.scope.get()).orEmpty() || isDeclTypeMatch(mc.scope.get(), setOf("FontRenderer")) || "language" in mc.getArgument(0).toString().lowercase()
                        "setOutsideBorder" -> true
                        "addEventListener", "removeEventListener" -> isDeclTypeMatch(mc.scope.get(), setOf("World", "ServerWorld", "ClientWorld"))
                        "setDirty" -> "getDataManager" in sStr.orEmpty() || isDeclTypeMatch(mc.scope.get(), setOf("EntityDataManager"))
                        else -> false
                    }
                    if (drop && stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "checkAndDropBlock" -> if (mc.arguments.size == 3 && mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)) {
                    stmt.replace(StaticJavaParser.parseStatement("if (!(${mc.getArgument(2)}).isValidPosition(${mc.getArgument(0)}, ${mc.getArgument(1)})) { (${mc.getArgument(0)}).destroyBlock(${mc.getArgument(1)}, true); }"))
                    changed = true
                }
                "transform" -> if (mc.arguments.size == 1 && sStr != null && "getMatrixVec" !in sStr &&
                    resolvedOrInferred(mc.scope.get()) != "javax.vecmath.Matrix4f" &&
                    ("getMatrix" in sStr || resolvedOrInferred(mc.scope.get()) == "net.minecraft.util.math.vector.Matrix4f")
                ) {
                    val v = mc.getArgument(0)
                    val mat = mc.scope.get()
                    stmt.replace(StaticJavaParser.parseStatement("{ net.minecraft.util.math.vector.Vector4f modporterVec = new net.minecraft.util.math.vector.Vector4f($v.x, $v.y, $v.z, $v.w); modporterVec.transform($mat); $v.set(modporterVec.getX(), modporterVec.getY(), modporterVec.getZ(), modporterVec.getW()); }"))
                    changed = true
                }
            }
        }

        // 6. DimensionType & LogicalSide vs Dist comparisons
        for (be in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (be.findCompilationUnit().isEmpty) continue
            if (be.operator !in setOf(com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS, com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS)) continue
            val lStr = be.left.toString()
            val rStr = be.right.toString()
            val dimIdMap = mapOf("OVERWORLD" to 0, "THE_NETHER" to -1, "THE_END" to 1)
            val dimConst = dimIdMap.entries.firstOrNull { (k, _) -> rStr == "DimensionType.$k" || rStr.endsWith("DimensionType.$k") }
            if (dimConst != null && "getDimensionType" in lStr) {
                val op = if (be.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS) "==" else "!="
                be.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getDimensionTypeId(${be.left}) $op ${dimConst.value}"))
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                changed = true
                continue
            }
            if ((rStr == "Dist.DEDICATED_SERVER" || rStr == "net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER" ||
                    rStr == "Dist.CLIENT" || rStr == "net.minecraftforge.api.distmarker.Dist.CLIENT") &&
                ("getSide()" in lStr || resolvedOrInferred(be.left)?.endsWith("LogicalSide") == true)
            ) {
                val sideVal = if ("CLIENT" in rStr) "CLIENT" else "SERVER"
                be.setRight(StaticJavaParser.parseExpression("net.minecraftforge.fml.LogicalSide.$sideVal"))
                changed = true
            }
        }

        // 7. Cast fixes: (DyeColor) state.get(COLOR).getMapColor(), (NonLazy) getCapability(...), SetCount.countRange
        for (cast in cu.findAll(com.github.javaparser.ast.expr.CastExpr::class.java).toList()) {
            if (cast.findCompilationUnit().isEmpty) continue
            val cType = cast.typeAsString.substringAfterLast('.')
            if (cType in setOf("DyeColor", "EnumDyeColor") && cast.expression is MethodCallExpr) {
                val inner = cast.expression as MethodCallExpr
                if (inner.nameAsString == "getMapColor" && inner.arguments.isEmpty() && inner.scope.isPresent) {
                    val sc = inner.scope.get()
                    cast.replace(StaticJavaParser.parseExpression("((net.minecraft.item.DyeColor) $sc).getMapColor()"))
                    changed = true
                    continue
                }
            }
            if (cType != "LazyOptional" && cast.expression is MethodCallExpr) {
                val inner = cast.expression as MethodCallExpr
                if (inner.nameAsString == "getCapability" && inner.arguments.size in 1..2 && inner.scope.isPresent) {
                    val a0 = inner.getArgument(0)
                    val a0Str = a0.toString()
                    val a0Type = resolvedOrInferred(a0).orEmpty()
                    val isDirectionArg = inner.arguments.size == 1 && (
                        a0Type.substringAfterLast('.') in setOf("Direction", "EnumFacing") ||
                            a0Str in setOf("facing", "side", "dir", "direction") ||
                            a0Str.substringBefore('.').substringAfterLast('.') in setOf("Direction", "EnumFacing") ||
                            inner.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                                ?.parameters?.firstOrNull { it.nameAsString == a0Str }?.typeAsString?.substringAfterLast('.') in setOf("Direction", "EnumFacing")
                        )
                    if (!isDirectionArg) {
                        cast.setExpression(StaticJavaParser.parseExpression("($inner).orElse(null)"))
                        changed = true
                    }
                }
            }
        }
        // Return getCapability(...) from non-LazyOptional method
        for (ret in cu.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).toList()) {
            val inner = ret.expression.orElse(null) as? MethodCallExpr ?: continue
            if (inner.nameAsString == "getCapability" && inner.arguments.size in 1..2 && inner.scope.isPresent) {
                val encM = ret.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null) ?: continue
                if ("LazyOptional" !in encM.typeAsString) {
                    val sType = resolvedOrInferred(inner.scope.get()).orEmpty()
                    if ("World" in sType || "Entity" in sType || "TileEntity" in sType || "ItemStack" in sType || isDeclTypeMatch(inner.scope.get(), setOf("World", "ServerWorld", "Entity", "TileEntity", "ItemStack"))) {
                        ret.setExpression(StaticJavaParser.parseExpression("($inner).orElse(null)"))
                        changed = true
                    }
                }
            }
        }

        // 8. Unqualified NameExpr & FieldAccessExpr rewrites
        for (ne in cu.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty) continue
            if (ne.nameAsString != "jumpHelper") continue
            val p = ne.parentNode.orElse(null)
            if ((p is FieldAccessExpr && p.name === ne) || (p is MethodCallExpr && p.name === ne)) continue
            val encCls = ne.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val encFqn = encCls.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) encCls.nameAsString else "${env.cuPkg}.${encCls.nameAsString}")
            if ((encFqn in env.projectEntityFqns || encCls.extendedTypes.any { it.nameAsString.substringAfterLast('.') in setOf("MobEntity", "EntityLiving", "CreatureEntity", "EntityCreature", "AnimalEntity", "EntityAnimal", "MonsterEntity", "EntityMob", "WaterMobEntity") }) &&
                encCls.fields.none { f -> f.variables.any { it.nameAsString == "jumpHelper" } }
            ) {
                val encM = ne.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                val shadowed = encM?.parameters?.any { it.nameAsString == "jumpHelper" } == true ||
                    encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.any { it.nameAsString == "jumpHelper" } == true
                if (!shadowed) {
                    ne.setName("jumpController")
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val sc = fa.scope
            val scStr = sc.toString()
            val p = fa.parentNode.orElse(null)
            when (fa.nameAsString) {
                "FULL_BLOCK_AABB" -> if (scStr.substringAfterLast('.') in setOf("Block", "AbstractBlock")) {
                    fa.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.AxisAlignedBB(0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D)"))
                    changed = true
                }
                "provider" -> if (resolvedOrInferred(sc)?.endsWith("World") == true || isDeclTypeMatch(sc, setOf("World", "ServerWorld", "ClientWorld", "WorldServer", "WorldClient"))) {
                    fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.worldProvider($sc)"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "countRange" -> if (scStr.contains("SetCount") && !(p is com.github.javaparser.ast.expr.InstanceOfExpr)) {
                    val vd = p as? com.github.javaparser.ast.body.VariableDeclarator
                    if (vd?.typeAsString?.substringAfterLast('.') == "RandomValueRange") {
                        fa.replace(StaticJavaParser.parseExpression("(($fa) instanceof net.minecraft.loot.RandomValueRange ? (net.minecraft.loot.RandomValueRange) ($fa) : null)"))
                        changed = true
                    }
                }
                "lineBeingEdited" -> {
                    val encR = fa.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val inTeRenderer = encR?.extendedTypes?.any { it.nameAsString.substringAfterLast('.') in setOf("TileEntityRenderer", "TileEntitySpecialRenderer") } == true
                    if (inTeRenderer || isDeclTypeMatch(sc, setOf("SignTileEntity", "TileEntitySign")) || resolvedOrInferred(sc)?.endsWith("SignTileEntity") == true) {
                        fa.replace(StaticJavaParser.parseExpression("-1"))
                        changed = true
                    }
                }
                "VISIBLE_MOB_SELECTOR", "MOB_SELECTOR" -> if (scStr.substringAfterLast('.') == "IMob") {
                    fa.replace(StaticJavaParser.parseExpression("((com.google.common.base.Predicate<net.minecraft.entity.Entity>) (modporterE -> modporterE instanceof net.minecraft.entity.monster.IMob))"))
                    changed = true
                }
                "boxName" -> if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) &&
                    (scStr in setOf("this", "super") || resolvedOrInferred(sc)?.endsWith("ModelRenderer") == true)
                ) {
                    fa.replace(StaticJavaParser.parseExpression("\"\""))
                    changed = true
                }
                "captureDrops" -> if (scStr in setOf("this", "super") && !(p is MethodCallExpr && p.name === fa.name)) {
                    val encC = fa.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (encC?.fields?.none { f -> f.variables.any { it.nameAsString == "captureDrops" } } == true) {
                        fa.replace(StaticJavaParser.parseExpression("(${scStr}.captureDrops() != null)"))
                        changed = true
                    }
                }
            }
        }

        // 9. MethodCallExpr rewrites (bottom-up for nested calls)
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val sStr = sc?.toString()
            val p = call.parentNode.orElse(null)
            when (call.nameAsString) {
                "update" -> if (call.arguments.isEmpty() && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val encFqn = encCls?.let { c -> if (env.cuPkg.isEmpty()) c.nameAsString else "${env.cuPkg}.${c.nameAsString}" }
                    val matchesTickable = sType in idx.tickableClassFqns || sType.substringAfterLast('.') in tickableSimples ||
                        isDeclTypeMatch(sc, tickableSimples) ||
                        (sStr == "super" && encFqn in idx.tickableClassFqns)
                    if (matchesTickable) {
                        call.setName("tick")
                        changed = true
                    }
                }
                "updateTask" -> if (call.arguments.isEmpty() && sc != null) {
                    val sType = resolvedOrInferred(sc)
                    val sSimple = sType?.substringAfterLast('.')
                    val isKnownGoal = sStr == "super" ||
                        (sType != null && (
                            sType in env.projectGoalFqns ||
                                sType.startsWith("net.minecraft.entity.ai.") ||
                                sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.entity.ai.EntityAIBase") == true ||
                                sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.entity.ai.goal.Goal") == true
                            )) ||
                        (sSimple != null && (sSimple.endsWith("Goal") || sSimple == "EntityAIBase"))
                    if (sType == null || isKnownGoal) {
                        call.setName("tick")
                        changed = true
                    }
                }
                "onUpdateLook" -> if (call.arguments.isEmpty() && sc != null && ("look" in sStr.orEmpty().lowercase() || "LookHelper" in resolvedOrInferred(sc).orEmpty())) {
                    call.setName("tick")
                    changed = true
                }
                "getMovementSpeed" -> if (call.arguments.isEmpty() && sc != null && (resolvedOrInferred(sc).orEmpty() in idx.livingFloatMovementSpeedFqns || resolvedOrInferred(sc).orEmpty().substringAfterLast('.') in idx.livingFloatMovementSpeedFqns || isDeclTypeMatch(sc, idx.livingFloatMovementSpeedFqns))) {
                    call.setName("getLegacyMovementSpeed")
                    changed = true
                }
                "callFromMainThread" -> if (call.arguments.size == 1 && sc != null) {
                    call.setName("execute")
                    changed = true
                }
                "getValue" -> if (call.arguments.size == 1 && sc != null && (p as? com.github.javaparser.ast.body.VariableDeclarator)?.typeAsString?.substringAfterLast('.') == "ICraftingRecipe") {
                    if ("IForgeRegistry" in resolvedOrInferred(sc).orEmpty() || isDeclTypeMatch(sc, setOf("IForgeRegistry"))) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getLegacyRecipe($sStr, ${call.getArgument(0)})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
                "getRegistryType" -> if (call.arguments.isEmpty() && sc != null && isDeclTypeMatch(sc, setOf("ICraftingRecipe"))) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getRecipeRegistryType($sStr)"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getProperties" -> if (call.arguments.isEmpty() && sc != null) {
                    val vd = p as? com.github.javaparser.ast.body.VariableDeclarator
                    val vdRawSimple = vd?.typeAsString?.substringBefore('<')?.substringAfterLast('.')
                    val sType = resolvedOrInferred(sc)
                    if (vdRawSimple in setOf("Map", "ImmutableMap", "HashMap", "LinkedHashMap") &&
                        sType != "com.mojang.authlib.GameProfile" &&
                        (sType == null || "BlockState" in sType || "IBlockState" in sType || "StateHolder" in sType)
                    ) {
                        call.setName("getValues")
                        changed = true
                    }
                }
                "getHeight" -> if (call.arguments.size == 1 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    val a0Type = resolvedOrInferred(call.getArgument(0)).orEmpty()
                    if ("Chunk" !in sType && ("BlockPos" in a0Type || isDeclTypeMatch(call.getArgument(0), setOf("BlockPos"))) &&
                        ("World" in sType || "IWorldReader" in sType || isDeclTypeMatch(sc, setOf("World", "ServerWorld", "ClientWorld", "IWorldReader")))
                    ) {
                        call.setArguments(NodeList(StaticJavaParser.parseExpression("net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE"), call.getArgument(0).clone()))
                        changed = true
                    }
                }
                "getSpawnPoint" -> if (call.arguments.isEmpty() && sc != null &&
                    "worldProvider(" !in sStr.orEmpty() &&
                    resolvedOrInferred(sc)?.contains("WorldProvider") != true && (
                        resolvedOrInferred(sc)?.endsWith("World") == true ||
                            isDeclTypeMatch(sc, setOf("World", "ServerWorld", "ClientWorld", "WorldServer", "WorldClient")) ||
                            "world" in sStr.orEmpty().lowercase()
                        )
                ) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getWorldSpawnPoint($sStr)"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getGameType" -> if (call.arguments.isEmpty() && sStr != null && "getWorldInfo()" in sStr) {
                    val worldExpr = if (sStr.endsWith(".getWorldInfo()")) sStr.substringBeforeLast(".getWorldInfo()") else sStr
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getWorldGameType($worldExpr)"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getSpawnCoordinate" -> if (call.arguments.isEmpty() && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getSpawnCoordinate($sStr)"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getModdedBiomeSize" -> if (call.arguments.size == 2 && sc == null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getModdedBiomeSize(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getString" -> if (call.arguments.size == 1 && sc != null && ("getGameRules" in sStr.orEmpty() || "GameRules" in resolvedOrInferred(sc).orEmpty())) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getGameRuleString($sStr, ${call.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getStrongPower" -> if (call.arguments.size == 2 && sc != null && isDeclTypeMatch(sc, setOf("IBlockReader", "IBlockAccess")) && "World" !in resolvedOrInferred(sc).orEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("($sStr instanceof net.minecraft.world.World ? ((net.minecraft.world.World) $sStr).getStrongPower(${call.getArgument(0)}, ${call.getArgument(1)}) : 0)"))
                    changed = true
                }
                "isDedicatedServer" -> if (call.arguments.isEmpty() && sc != null && (
                        "LogicalSide" in resolvedOrInferred(sc).orEmpty() ||
                            isDeclTypeMatch(sc, setOf("LogicalSide")) ||
                            (sc is FieldAccessExpr && sc.nameAsString == "side" &&
                                resolvedOrInferred(sc.scope)?.let { "TickEvent" in it || "PlayerTickEvent" in it } == true)
                        )
                ) {
                    call.setName("isServer")
                    changed = true
                }
                "getAttacker", "getOriginalAttacker" -> if (call.arguments.isEmpty() && sc != null && ("LivingKnockBackEvent" in resolvedOrInferred(sc).orEmpty() || isDeclTypeMatch(sc, setOf("LivingKnockBackEvent")))) {
                    call.replace(StaticJavaParser.parseExpression("$sStr.getEntityLiving().getRevengeTarget()"))
                    changed = true
                }
                "isInsideWorldBorder" -> if (call.arguments.size == 1 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$sStr.getWorldBorder().contains((${call.getArgument(0)}).getBoundingBox())"))
                    changed = true
                }
                "isOutsideBorder" -> if (call.arguments.isEmpty() && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
                "draw" -> if (call.arguments.size == 1 && sc != null && (resolvedOrInferred(sc)?.endsWith("WorldVertexBufferUploader") == true || isDeclTypeMatch(sc, setOf("WorldVertexBufferUploader")))) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.WorldVertexBufferUploader.draw(${call.getArgument(0)})"))
                    changed = true
                }
                "getDwheel" -> if (call.arguments.isEmpty() && sc != null && ("MouseEvent" in resolvedOrInferred(sc).orEmpty() || isDeclTypeMatch(sc, setOf("MouseEvent", "RawMouseEvent", "InputEvent.RawMouseEvent")))) {
                    call.replace(StaticJavaParser.parseExpression("0"))
                    changed = true
                }
                "getKeyCode" -> if (call.arguments.isEmpty() && sc == null) {
                    val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (encCls?.extendedTypes?.any { it.nameAsString.substringAfterLast('.') == "KeyBinding" } == true) {
                        call.replace(StaticJavaParser.parseExpression("this.getKey().getKeyCode()"))
                        changed = true
                    }
                }
                "isCurrentLanguageBidirectional" -> if (call.arguments.isEmpty() && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
                "rotatef" -> if (call.arguments.size == 1 && sStr?.substringAfterLast('.') == "RenderSystem") {
                    call.replace(StaticJavaParser.parseExpression("$lwjglPkg.ModporterLegacyLwjgl.rotateQuaternion(${call.getArgument(0)})"))
                    cu.addImport("$lwjglPkg.ModporterLegacyLwjgl")
                    changed = true
                }
                "glDrawArrays", "glFogi" -> if (sStr?.substringAfterLast('.') == "RenderSystem") {
                    call.setScope(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11"))
                    changed = true
                }
                "postDraw" -> if (call.arguments.size == 4 && sc != null && "postDraw" !in sStr.orEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.client.ForgeHooksClient.postDraw($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "setPosition" -> if (call.arguments.size == 3 && sc != null && ("ClippingHelper" in resolvedOrInferred(sc).orEmpty() || "ICamera" in resolvedOrInferred(sc).orEmpty() || isDeclTypeMatch(sc, setOf("ClippingHelper", "ICamera")))) {
                    call.setName("setCameraPosition")
                    changed = true
                }
                "isMultipass" -> if (call.arguments.isEmpty() && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
                "splitText" -> if (call.arguments.size == 5 && sStr?.substringAfterLast('.') == "RenderComponentsUtil") {
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.splitText(${call.arguments.joinToString(", ")})"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "renderModel" -> if (call.arguments.size == 7 && sc != null && ("BlockModelRenderer" in resolvedOrInferred(sc).orEmpty() || "getBlockModelRenderer" in sStr.orEmpty())) {
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.renderBlockModelLegacy($sStr, ${call.arguments.joinToString(", ")})"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "renderItem" -> if (call.arguments.size == 4 && sc != null && ("ItemRenderer" in resolvedOrInferred(sc).orEmpty() || "getItemRenderer" in sStr.orEmpty())) {
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.renderHeldItem($sStr, ${call.arguments.joinToString(", ")})"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "getSkyBlendColour" -> if (call.arguments.size == 2 && sStr?.substringAfterLast('.') == "ForgeHooksClient") {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getSkyBlendColour(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "renderSpecificFirstPersonHand" -> if (call.arguments.size == 6 && sStr?.substringAfterLast('.') == "ForgeHooksClient") {
                    val args = call.arguments.toList()
                    call.setArguments(
                        NodeList(
                            args[0].clone(),
                            StaticJavaParser.parseExpression("new com.mojang.blaze3d.matrix.MatrixStack()"),
                            StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource()"),
                            StaticJavaParser.parseExpression("15728880"),
                            args[1].clone(), args[2].clone(), args[3].clone(), args[4].clone(), args[5].clone(),
                        )
                    )
                    changed = true
                }
                "createEntityByID" -> if (call.arguments.size == 2 && sStr?.substringAfterLast('.') == "EntityList") {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.createEntityByID(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.entity.EntityList" }
                    changed = true
                }
                "fillInternal" -> if (call.arguments.size == 2 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.fillTankInternal($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "isBlockNormalCube" -> if (call.arguments.isEmpty() && sc != null && ("BlockState" in resolvedOrInferred(sc).orEmpty() || "getBlockState" in sStr.orEmpty())) {
                    call.setName("isSolid")
                    changed = true
                }
                "isOpaqueCube" -> if (call.arguments.size == 1 && sc != null && (resolvedOrInferred(sc)?.endsWith("Block") == true || isDeclTypeMatch(sc, setOf("Block")))) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).isSolid()"))
                    changed = true
                }
                "getLightOpacity" -> if (call.arguments.isEmpty() && sc != null) {
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val wArg = encM?.parameters?.firstOrNull { it.typeAsString.substringAfterLast('.') in setOf("World", "ServerWorld", "IBlockReader", "IWorldReader", "IBlockDisplayReader") }?.nameAsString ?: "worldIn"
                    val posArg = encM?.parameters?.firstOrNull { it.typeAsString.substringAfterLast('.') == "BlockPos" }?.nameAsString ?: "pos"
                    call.setName("getOpacity")
                    call.setArguments(NodeList(StaticJavaParser.parseExpression(wArg), StaticJavaParser.parseExpression(posArg)))
                    changed = true
                }
                "tickRate" -> if (call.arguments.size == 1 && (sc == null || sc is com.github.javaparser.ast.expr.ThisExpr)) {
                    val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (encCls?.methods?.none { it.nameAsString == "tickRate" && it.parameters.size == 1 } == true) {
                        call.replace(StaticJavaParser.parseExpression("2"))
                        changed = true
                    }
                }
                "hasTileEntity" -> if (call.arguments.isEmpty() && sc is MethodCallExpr && sc.nameAsString == "getBlock" && sc.arguments.isEmpty() && sc.scope.isPresent) {
                    call.setScope(sc.scope.get().clone())
                    changed = true
                }
                "isExceptBlockForAttaching", "isExceptionBlockForAttaching", "isExceptBlockForAttachWithPiston" -> if (call.arguments.size == 1 &&
                    (sc == null || sc is com.github.javaparser.ast.expr.ThisExpr || sc.toString().substringAfterLast('.') == "Block")
                ) {
                    val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val isLocalMethod = sc == null && encCls?.methods?.any { it.nameAsString == call.nameAsString && it.parameters.size == 1 } == true
                    if (!isLocalMethod) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.cannotAttach(${call.getArgument(0)})"))
                        env.onNeedsWorldCompat()
                        changed = true
                    }
                }
                "getBoundingBox" -> if (call.arguments.size == 3 && sStr == "super") {
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    if (encM?.nameAsString == "getShape" && p is MethodCallExpr && p.nameAsString == "create" && p.arguments.size == 1) {
                        val ctxArg = encM.parameters.getOrNull(3)?.nameAsString ?: "context"
                        p.replace(StaticJavaParser.parseExpression("super.getShape(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}, $ctxArg)"))
                        changed = true
                    }
                }
                "canBeConnectedTo" -> if (call.arguments.size == 3 && sc is com.github.javaparser.ast.expr.ThisExpr) {
                    val w = call.getArgument(0)
                    val bp = call.getArgument(1)
                    val dir = call.getArgument(2)
                    call.replace(StaticJavaParser.parseExpression("this.canAttachTo(($w).getBlockState($bp), ($w).getBlockState($bp).isSolidSide($w, $bp, ($dir).getOpposite()))"))
                    changed = true
                }
                "getCollisionBoundingBox" -> if (call.arguments.size == 3 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getCollisionBox(${call.arguments.joinToString(", ")})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "isBurning" -> if (call.arguments.size == 2 && sc == null) {
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val stParam = encM?.parameters?.firstOrNull { it.typeAsString.substringAfterLast('.') in setOf("BlockState", "IBlockState") }?.nameAsString
                    if (stParam != null) {
                        call.arguments.add(0, StaticJavaParser.parseExpression(stParam))
                        changed = true
                    }
                }
                "fall" -> if (call.arguments.size == 2 && sc != null && (resolvedOrInferred(sc)?.endsWith("Entity") == true || isDeclTypeMatch(sc, setOf("Entity", "LivingEntity", "PlayerEntity")))) {
                    call.setName("onLivingFall")
                    changed = true
                }
                "canGrow" -> if (call.arguments.size == 3 && (sc == null || sc is com.github.javaparser.ast.expr.ThisExpr)) {
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val encC = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val wArg = call.getArgument(0)
                    if (encM?.parameters?.firstOrNull { it.nameAsString == wArg.toString() }?.typeAsString?.substringAfterLast('.') in setOf("IBlockReader", "IBlockAccess") &&
                        encC?.methods?.any { it.nameAsString == "canGrow" && it.parameters.size == 3 && it.getParameter(0).typeAsString.substringAfterLast('.') == "World" } == true
                    ) {
                        call.setArgument(0, StaticJavaParser.parseExpression("(($wArg instanceof net.minecraft.world.World) ? (net.minecraft.world.World) $wArg : null)"))
                        changed = true
                    }
                }
                "canGrowUp" -> if (call.arguments.size == 4 && (sc == null || sc is com.github.javaparser.ast.expr.ThisExpr)) {
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val encC = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val encFqn = encC?.let { c ->
                        c.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) c.nameAsString else "${env.cuPkg}.${c.nameAsString}")
                    }
                    val wArg = call.getArgument(0)
                    val isIBlockReaderParam = encM?.parameters?.firstOrNull { it.nameAsString == wArg.toString() }?.typeAsString?.substringAfterLast('.') in setOf("IBlockReader", "IBlockAccess")
                    val hasWorldCanGrowUp = (encC?.methods?.any { it.nameAsString == "canGrowUp" && it.parameters.size == 4 && it.getParameter(0).typeAsString.substringAfterLast('.') == "World" } == true) ||
                        ((encFqn in idx.cropCanGrowUpWorldFqns || encC?.nameAsString in idx.cropCanGrowUpWorldFqns) &&
                            encC?.methods?.none { it.nameAsString == "canGrowUp" && it.parameters.size == 4 && it.getParameter(0).typeAsString.substringAfterLast('.') in setOf("IBlockReader", "IBlockAccess") } == true)
                    if (isIBlockReaderParam && hasWorldCanGrowUp) {
                        call.replace(StaticJavaParser.parseExpression("($wArg instanceof net.minecraft.world.World && this.canGrowUp((net.minecraft.world.World) $wArg, ${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)}))"))
                        changed = true
                    }
                }
                "setBiomeArray" -> if (call.arguments.size == 1 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setBiomeArray($sStr, ${call.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "writeToNBT" -> if (call.arguments.size == 1 && sc is com.github.javaparser.ast.expr.ThisExpr) {
                    val encC = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (encC?.methods?.none { it.nameAsString == "writeToNBT" } == true && (resolvedOrInferred(sc)?.endsWith("Entity") == true || cu.imports.any { "entity" in it.nameAsString })) {
                        call.setName("writeWithoutTypeId")
                        changed = true
                    }
                }
                "readFromNBT", "readEntityFromNBT" -> if (call.arguments.size == 1 && sc != null && resolvedOrInferred(sc)?.let { "NBT" !in it && "FluidTank" !in it && "WorldSavedData" !in it } != false) {
                    if (call.nameAsString == "readEntityFromNBT" || "entity" in sStr.orEmpty().lowercase()) {
                        call.setName("read")
                        changed = true
                    }
                }
                "isNotColliding" -> if (call.arguments.isEmpty() && sc is com.github.javaparser.ast.expr.ThisExpr) {
                    call.addArgument(StaticJavaParser.parseExpression("this.world"))
                    changed = true
                }
                "itemInteractionForEntity" -> if (call.arguments.size == 4) {
                    val encTernary = p as? com.github.javaparser.ast.expr.ConditionalExpr
                    val innerCond = (p as? com.github.javaparser.ast.expr.EnclosedExpr)?.parentNode?.orElse(null) as? com.github.javaparser.ast.expr.ConditionalExpr
                    if (encTernary != null && encTernary.condition === call || innerCond != null) {
                        call.replace(StaticJavaParser.parseExpression("($call).isSuccessOrConsume()"))
                        changed = true
                    }
                }
                "dropItem" -> if (call.arguments.size == 1 && sc != null && (resolvedOrInferred(call.getArgument(0)) == "boolean" || call.getArgument(0) is com.github.javaparser.ast.expr.BooleanLiteralExpr)) {
                    call.setName("drop")
                    changed = true
                }
                "getCollisionBox" -> if (call.arguments.size == 1 && sc != null) {
                    if (sStr == "super") {
                        call.replace(StaticJavaParser.parseExpression("((net.minecraft.util.math.AxisAlignedBB) null)"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getEntityCollisionBox($sStr, ${call.getArgument(0)})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    }
                    changed = true
                }
                "canAttackClass" -> if (call.arguments.size == 1 && sc != null) {
                    if (sStr == "super") {
                        call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)} != net.minecraft.entity.monster.GhastEntity.class)"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.canMobAttackClass($sStr, ${call.getArgument(0)})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    }
                    changed = true
                }
                "getEnchantmentByLocation" -> if (call.arguments.size == 1 && sStr?.substringAfterLast('.') == "Enchantment") {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.registries.ForgeRegistries.ENCHANTMENTS.getValue(new net.minecraft.util.ResourceLocation(${call.getArgument(0)}))"))
                    changed = true
                }
                "getRecursivePassengersByType" -> if (call.arguments.size == 1 && sc != null) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getRecursivePassengersByType($sStr, ${call.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
                "getNearestPlayerNotCreative" -> if (call.arguments.size == 2 && sc != null) {
                    call.setName("getClosestPlayer")
                    changed = true
                }
                "getNearestAttackablePlayer" -> if (call.arguments.size == 7 && sc != null) {
                    val x = call.getArgument(0)
                    val y = call.getArgument(1)
                    val z = call.getArgument(2)
                    val maxXZ = call.getArgument(3)
                    val pred = call.getArgument(6)
                    call.replace(StaticJavaParser.parseExpression("$sStr.getClosestPlayer($x, $y, $z, $maxXZ, modporterE -> modporterE instanceof net.minecraft.entity.player.PlayerEntity && (($pred) == null || ($pred).apply((net.minecraft.entity.player.PlayerEntity) modporterE)))"))
                    changed = true
                }
                "getPacketFrom" -> if (call.arguments.size == 1 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    val isSimpleChannel = sType.isEmpty() || "SimpleChannel" in sType || "SimpleNetworkWrapper" in sType ||
                        isDeclTypeMatch(sc, setOf("SimpleChannel", "SimpleNetworkWrapper")) ||
                        "networkWrapper" in sStr.orEmpty()
                    if (isSimpleChannel) {
                        call.setName("toVanillaPacket")
                        call.addArgument(StaticJavaParser.parseExpression("net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_CLIENT"))
                        changed = true
                    }
                }
                "registerMessage" -> if (call.arguments.size in 5..6 && sc != null) {
                    val clsArg = call.getArgument(1)
                    if (clsArg !is com.github.javaparser.ast.expr.ClassExpr) {
                        val sType = resolvedOrInferred(sc).orEmpty()
                        if ("SimpleChannel" in sType || "SimpleNetworkWrapper" in sType || isDeclTypeMatch(sc, setOf("SimpleChannel", "SimpleNetworkWrapper")) || "networkWrapper" in sStr.orEmpty()) {
                            call.replace(StaticJavaParser.parseExpression("$netCompatPkg.ModporterLegacyNetworkBridge.registerLegacyMessage($sStr, ${call.arguments.joinToString(", ")})"))
                            cu.addImport("$netCompatPkg.ModporterLegacyNetworkBridge")
                            changed = true
                        }
                    }
                }
            }
        }

        return changed
    }

    private fun rewriteBatch31MApiCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val compatPkg = env.compatPkg
        val modelCompatPkg = env.modelCompatPkg
        val metadata = env.metadata
        val sdkContext = env.sdkContext
        val localHelperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val cfgPkg = sdkContext?.bridgePackage("ModporterLegacyConfiguration", localHelperPkg) ?: localHelperPkg
        val idx = env.batch31I
        var changed = false

        fun resolvedOrInferred(expr: com.github.javaparser.ast.expr.Expression): String? =
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, expr)

        fun isDeclTypeMatch(expr: com.github.javaparser.ast.expr.Expression, targets: Set<String>): Boolean {
            val res = resolvedOrInferred(expr)
            if (res != null && (res in targets || res.substringAfterLast('.') in targets)) return true
            val ident = expr.toString().substringAfterLast('.').substringBefore('[').trim()
            val encM = expr.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
            val encC = expr.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
            val decl = encM?.parameters?.firstOrNull { it.nameAsString == ident }?.typeAsString
                ?: encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == ident }?.typeAsString
                ?: encC?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == ident }?.typeAsString
            return decl != null && (decl in targets || decl.substringAfterLast('.').substringBefore('<') in targets)
        }

        // 1. Class/Interface declarations (IRenderHandler peer interfaces, MapData, ShapelessOverrideDummyRecipe, FilledMapItem.getMapData, Particle emit helpers)
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            val superSimples = cls.extendedTypes.map { it.nameAsString.substringAfterLast('.') }
            val clsFqn = cls.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) cls.nameAsString else "${env.cuPkg}.${cls.nameAsString}")

            if (cls.isInterface && cls.nameAsString in idx.renderSkyIfaces) {
                for (m in cls.methods) {
                    if (m.nameAsString == "render" && m.parameters.size == 3 && !m.isDefault && m.body.isEmpty) {
                        m.setDefault(true)
                        m.setBody(com.github.javaparser.ast.stmt.BlockStmt())
                        changed = true
                    }
                }
                continue
            }
            if (cls.isInterface) continue

            // Strip `this.boxName = ...;` assignments
            for (stmt in cls.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
                val assign = stmt.expression as? com.github.javaparser.ast.expr.AssignExpr ?: continue
                val tgtStr = assign.target.toString().removePrefix("this.")
                if (tgtStr == "boxName" && cls.fields.none { f -> f.variables.any { it.nameAsString == "boxName" } }) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
            }

            // LightningBoltEntity 6-arg super(type, world, x, y, z, eff) -> super(type, world); setPosition; setEffectOnly;
            if (superSimples.any { it in setOf("LightningBoltEntity", "EntityLightningBolt") }) {
                for (c in cls.constructors) {
                    val sup = c.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                    if (!sup.isThis && sup.arguments.size == 6) {
                        val tArg = sup.getArgument(0).clone()
                        val wArg = sup.getArgument(1).clone()
                        val px = sup.getArgument(2).clone()
                        val py = sup.getArgument(3).clone()
                        val pz = sup.getArgument(4).clone()
                        val ef = sup.getArgument(5).clone()
                        sup.setArguments(NodeList(tArg, wArg))
                        c.body.statements.add(1, StaticJavaParser.parseStatement("this.setPosition($px, $py, $pz);"))
                        c.body.statements.add(2, StaticJavaParser.parseStatement("this.setEffectOnly($ef);"))
                        changed = true
                    }
                }
            }

            // MapDecoration 4-arg super(type, x, y, rot) -> 5-arg adding null custom name
            if (superSimples.any { it == "MapDecoration" }) {
                for (c in cls.constructors) {
                    val sup = c.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                    if (!sup.isThis && sup.arguments.size == 4) {
                        sup.addArgument(StaticJavaParser.parseExpression("((net.minecraft.util.text.ITextComponent) null)"))
                        changed = true
                    }
                }
            }

            // FilledMapItem / ItemMap non-static `getMapData(ItemStack, World)` -> `getCustomMapData(...)`
            if (superSimples.any { it in setOf("FilledMapItem", "ItemMap") }) {
                var renamedGetMapData = false
                for (m in cls.methods) {
                    if (!m.isStatic && m.nameAsString == "getMapData" && m.parameters.size == 2) {
                        m.annotations.removeIf { it.nameAsString == "Override" }
                        m.setName("getCustomMapData")
                        renamedGetMapData = true
                        changed = true
                    }
                }
                if (renamedGetMapData) {
                    for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                        if (mc.nameAsString == "getMapData" && mc.arguments.size == 2 && mc.scope.map { it is com.github.javaparser.ast.expr.ThisExpr }.orElse(true)) {
                            mc.setName("getCustomMapData")
                            changed = true
                        }
                    }
                }
            }

            // Dummy / override recipe bridges (`getRegistryType()`, `original` field/ctor param when Shaped subclass passes `IShapedRecipe`)
            val isRecipeWrapper = cls.methods.any { it.nameAsString == "getRegistryType" && it.parameters.isEmpty() } &&
                cls.implementedTypes.any { it.nameAsString.substringAfterLast('.') == "ICraftingRecipe" }
            if (isRecipeWrapper) {
                for (m in cls.methods) {
                    if (m.nameAsString == "getRegistryType" && m.parameters.isEmpty()) {
                        m.body.ifPresent { b ->
                            for (ret in b.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).toList()) {
                                val ex = ret.expression.orElse(null) ?: continue
                                if (!ex.toString().startsWith("((Class)")) {
                                    ret.setExpression(StaticJavaParser.parseExpression("((Class) ($ex))"))
                                    changed = true
                                }
                            }
                        }
                    }
                }
                val hasShapedChild = cls.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { inner ->
                    inner.implementedTypes.any { it.nameAsString.substringAfterLast('.') == "IShapedRecipe" }
                }
                if (hasShapedChild) {
                    for (f in cls.fields) {
                        if (f.variables.any { it.nameAsString == "original" } && "ICraftingRecipe" in f.commonType.asString()) {
                            f.variables.forEach { it.setType("net.minecraft.item.crafting.IRecipe<net.minecraft.inventory.CraftingInventory>") }
                            changed = true
                        }
                    }
                    for (c in cls.constructors) {
                        for (p in c.parameters) {
                            if (p.nameAsString == "original" && "ICraftingRecipe" in p.typeAsString) {
                                p.setType("net.minecraft.item.crafting.IRecipe<net.minecraft.inventory.CraftingInventory>")
                                changed = true
                            }
                        }
                    }
                }
            }

            // Particle / IVertexBuilder helper methods taking `BufferBuilder` called with `IVertexBuilder`
            val hasIvbMethod = cls.methods.any { m -> m.parameters.any { p -> p.typeAsString.substringAfterLast('.') == "IVertexBuilder" } }
            if (hasIvbMethod || superSimples.any { it in setOf("Particle", "SpriteTexturedParticle", "TexturedParticle") }) {
                val bufferHelpers = cls.methods.filter { m ->
                    m.parameters.any { p -> p.typeAsString.substringAfterLast('.') == "BufferBuilder" }
                }
                if (bufferHelpers.isNotEmpty()) {
                    for (m in bufferHelpers) {
                        val mName = m.nameAsString
                        val calledWithIvb = cls.findAll(MethodCallExpr::class.java).any { mc ->
                            mc.nameAsString == mName && mc.arguments.any { a ->
                                resolvedOrInferred(a)?.endsWith("IVertexBuilder") == true || isDeclTypeMatch(a, setOf("IVertexBuilder"))
                            }
                        }
                        if (calledWithIvb) {
                            for (p in m.parameters) {
                                if (p.typeAsString.substringAfterLast('.') == "BufferBuilder") {
                                    p.setType("com.mojang.blaze3d.vertex.IVertexBuilder")
                                    changed = true
                                }
                            }
                        }
                    }
                }
            }

            // BlockLeaves transitive subclass bare DECAYABLE / CHECK_DECAY -> LeavesBlock.PERSISTENT
            if (clsFqn in idx.leavesSubFqns || superSimples.any { it in setOf("LeavesBlock", "BlockLeaves") }) {
                for (ne in cls.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).toList()) {
                    if (ne.nameAsString in setOf("DECAYABLE", "CHECK_DECAY") && cls.fields.none { f -> f.variables.any { it.nameAsString == ne.nameAsString } }) {
                        val np = ne.parentNode.orElse(null)
                        if (!(np is FieldAccessExpr && np.name === ne) && !(np is MethodCallExpr && np.name === ne)) {
                            ne.replace(StaticJavaParser.parseExpression("net.minecraft.block.LeavesBlock.PERSISTENT"))
                            changed = true
                        }
                    }
                }
            }

            // Project Goal subclass calling `isSuitableTarget(e, EntityPredicate.DEFAULT)` where project class/ancestor declares `(LivingEntity, boolean)`
            val superHasBoolTarget = superSimples.any { sup -> idx.goalBoolTargetFqns.any { it.substringAfterLast('.') == sup } }
            val selfHasBoolTarget = clsFqn in idx.goalBoolTargetFqns
            if (superHasBoolTarget || selfHasBoolTarget) {
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "isSuitableTarget" && mc.arguments.size == 2 && "EntityPredicate.DEFAULT" in mc.getArgument(1).toString()) {
                        val isSuperCall = mc.scope.orElse(null) is com.github.javaparser.ast.expr.SuperExpr
                        if (if (isSuperCall) superHasBoolTarget else (superHasBoolTarget || selfHasBoolTarget)) {
                            mc.setArgument(1, StaticJavaParser.parseExpression("false"))
                            changed = true
                        }
                    }
                }
            }
        }

        // 2. MethodReferenceExpr `IMob.MOB_SELECTOR::apply` / `IMob.VISIBLE_MOB_SELECTOR::apply`
        for (mr in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).toList()) {
            if (mr.findCompilationUnit().isEmpty) continue
            if (mr.identifier == "apply" && mr.scope.toString().let { it.endsWith(".MOB_SELECTOR") || it.endsWith(".VISIBLE_MOB_SELECTOR") || ("IMob" in it && "SELECTOR" in it) }) {
                mr.replace(StaticJavaParser.parseExpression("(modporterE -> modporterE instanceof net.minecraft.entity.monster.IMob)"))
                changed = true
            }
        }

        // 3. `Iterator<LayerRenderer<P, ?>>` from `layerRenderers.iterator()`, `List<CreatureEntity>` from `getEntitiesWithinAABB(x.getClass(), ...)`, `Mutable` loop var / local over `Iterable<BlockPos>` / `Iterator<BlockPos>`
        val widenedBlockPosVars = mutableListOf<Pair<com.github.javaparser.ast.Node, String>>()
        for (vd in cu.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).toList()) {
            val init = vd.initializer.orElse(null) ?: continue
            val initStr = init.toString()
            if ("layerRenderers.iterator()" in initStr) {
                val t = vd.type as? ClassOrInterfaceType
                if (t != null && t.nameAsString.substringAfterLast('.') == "Iterator" && t.typeArguments.isPresent && t.typeArguments.get().size == 1) {
                    val argT = t.typeArguments.get()[0]
                    if (argT is ClassOrInterfaceType && argT.nameAsString.substringAfterLast('.') == "LayerRenderer") {
                        t.setTypeArguments(com.github.javaparser.ast.type.WildcardType(argT.clone()))
                        changed = true
                    }
                }
            } else if ("getEntitiesWithinAABB" in initStr && ".getClass()" in initStr) {
                val t = vd.type as? ClassOrInterfaceType
                if (t != null && t.nameAsString.substringAfterLast('.') == "List" && t.typeArguments.isPresent &&
                    t.typeArguments.get()[0].toString().substringAfterLast('.') in setOf("CreatureEntity", "EntityCreature")
                ) {
                    t.setTypeArguments(
                        com.github.javaparser.ast.type.WildcardType(
                            StaticJavaParser.parseClassOrInterfaceType("net.minecraft.entity.MobEntity")
                        )
                    )
                    val encBlock = vd.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null)
                    encBlock?.findAll(com.github.javaparser.ast.stmt.ForEachStmt::class.java)?.forEach { fe ->
                        if (fe.iterable.toString() == vd.nameAsString && fe.variable.commonType.asString().substringAfterLast('.') in setOf("CreatureEntity", "EntityCreature")) {
                            fe.variable.variables.forEach { v -> v.setType("net.minecraft.entity.MobEntity") }
                        }
                    }
                    changed = true
                }
            } else if (vd.typeAsString.substringAfterLast('.') in setOf("Mutable", "MutableBlockPos") && ".next()" in initStr) {
                val recStr = initStr.substringBefore(".next()")
                val encM = vd.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val hasBlockPosDecl = encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.any {
                    it.nameAsString == recStr && "BlockPos" in it.typeAsString && "Mutable" !in it.typeAsString
                } == true
                if (hasBlockPosDecl) {
                    vd.setType("net.minecraft.util.math.BlockPos")
                    if (encM != null) widenedBlockPosVars += encM to vd.nameAsString
                    changed = true
                }
            }
        }
        for (fe in cu.findAll(com.github.javaparser.ast.stmt.ForEachStmt::class.java).toList()) {
            if (fe.variable.commonType.asString().substringAfterLast('.') in setOf("Mutable", "MutableBlockPos")) {
                val iterName = fe.iterable.toString()
                val encM = fe.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val hasBlockPosDecl = encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.any {
                    it.nameAsString == iterName && "BlockPos" in it.typeAsString && "Mutable" !in it.typeAsString
                } == true
                if (hasBlockPosDecl || "getAllInBoxMutable" in iterName) {
                    fe.variable.variables.forEach { v ->
                        v.setType("net.minecraft.util.math.BlockPos")
                        widenedBlockPosVars += fe.body to v.nameAsString
                    }
                    changed = true
                }
            }
        }
        for ((scopeNode, varName) in widenedBlockPosVars) {
            val encCls = scopeNode.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            for (mc in scopeNode.findAll(MethodCallExpr::class.java)) {
                val argIdx = mc.arguments.indexOfFirst { it.toString() == varName }
                if (argIdx < 0) continue
                if (!mc.scope.map { it is com.github.javaparser.ast.expr.ThisExpr }.orElse(true)) continue
                for (helper in encCls.methods) {
                    if (helper.nameAsString == mc.nameAsString && helper.parameters.size == mc.arguments.size) {
                        val p = helper.getParameter(argIdx)
                        if (p.typeAsString.substringAfterLast('.') in setOf("Mutable", "MutableBlockPos")) {
                            val mutatesParam = helper.findAll(MethodCallExpr::class.java).any { hm ->
                                hm.scope.map { it.toString() == p.nameAsString }.orElse(false) &&
                                    hm.nameAsString in setOf("setPos", "set", "move", "setX", "setY", "setZ", "setAndMove")
                            }
                            if (!mutatesParam) {
                                p.setType("net.minecraft.util.math.BlockPos")
                                changed = true
                            }
                        }
                    }
                }
            }
        }

        // 4. `ObjectCreationExpr` for `new StateContainer(...)` -> `ModporterLegacyWorldCompat.createStateContainer(...)`, and 10-arg `new SimpleSound(rl, ...)` -> 11-arg adding `false`
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tSimple = oce.type.nameAsString.substringAfterLast('.')
            if (tSimple in setOf("StateContainer", "BlockStateContainer") && oce.arguments.size >= 1 &&
                "::" !in oce.getArgument(0).toString() && "->" !in oce.getArgument(0).toString()
            ) {
                val explicitImport = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == tSimple }?.nameAsString
                val resolvedFqn = runCatching { oce.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?: if (oce.type.scope.isPresent) oce.type.nameWithScope else explicitImport
                val isForeignStateContainer = resolvedFqn != null &&
                    resolvedFqn !in setOf("net.minecraft.state.StateContainer", "net.minecraft.block.state.BlockStateContainer")
                if (!isForeignStateContainer) {
                    oce.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.createStateContainer(${oce.arguments.joinToString(", ")})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
            } else if (tSimple in setOf("SimpleSound", "PositionedSoundRecord", "PositionedSound") && oce.arguments.size == 10) {
                oce.addArgument(StaticJavaParser.parseExpression("false"))
                changed = true
            }
        }

        // 5. FieldAccessExpr for `modelBox.quads` -> `ModporterLegacyModels.toLegacyQuads(modelBox.quads)` when assigned to `TexturedQuad[]`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.nameAsString in setOf("quads", "quadList")) {
                val pNode = fa.parentNode.orElse(null)
                val declT = when {
                    pNode is com.github.javaparser.ast.expr.AssignExpr && pNode.value === fa -> {
                        val tStr = pNode.target.toString()
                        val encM = fa.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == tStr }?.typeAsString
                    }
                    pNode is com.github.javaparser.ast.body.VariableDeclarator && pNode.initializer.orElse(null) === fa -> pNode.typeAsString
                    else -> null
                }
                val isOwnField = (fa.scope is com.github.javaparser.ast.expr.ThisExpr) &&
                    fa.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                        .map { cls -> cls.fields.any { f -> f.variables.any { v -> v.nameAsString == fa.nameAsString } } }
                        .orElse(false)
                if (!isOwnField && declT != null && ("ModporterLegacyModels" in declT || "TexturedQuad" in declT || isDeclTypeMatch(fa.scope, setOf("ModelBox")))) {
                    fa.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.toLegacyQuads(${fa.scope}.quads)"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
            }
        }

        // 6. MethodCallExpr: `harvesters.get()`, `FieldWrapper.hasWrapperFor()`, `sound.getSoundName()`, `entity.setDirectionAndMovement(...)`
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val sStr = sc?.toString()
            when (call.nameAsString) {
                "get" -> if (call.arguments.isEmpty() && sStr == "harvesters") {
                    val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (encCls?.fields?.none { f -> f.variables.any { it.nameAsString == "harvesters" } } == true) {
                        val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        val pName = encM?.parameters?.firstOrNull { it.typeAsString.substringAfterLast('.') in setOf("PlayerEntity", "EntityPlayer") }?.nameAsString
                        call.replace(StaticJavaParser.parseExpression(pName ?: "((net.minecraft.entity.player.PlayerEntity) null)"))
                        changed = true
                    }
                }
                "hasWrapperFor" -> if (call.arguments.size == 1 && sStr?.substringAfterLast('.') == "FieldWrapper") {
                    call.replace(StaticJavaParser.parseExpression("$cfgPkg.ModporterLegacyConfiguration.FieldWrapper.hasWrapperFor(${call.getArgument(0)})"))
                    cu.addImport("$cfgPkg.ModporterLegacyConfiguration")
                    cu.imports.removeIf { it.nameAsString == "net.minecraftforge.common.config.FieldWrapper" }
                    changed = true
                }
                "getSoundName" -> if (call.arguments.isEmpty() && sc != null && (isDeclTypeMatch(sc, setOf("SoundEvent")) || "sound" in sStr.orEmpty().lowercase())) {
                    call.setName("getName")
                    changed = true
                }
                "setDirectionAndMovement" -> if (call.arguments.size == 6 && sc != null) {
                    val sType = resolvedOrInferred(sc).orEmpty()
                    val isNonProjectileEntity = isDeclTypeMatch(sc, env.projectEntityFqns + env.projectEntityFqns.map { it.substringAfterLast('.') }.toSet()) &&
                        "Projectile" !in sType && "Arrow" !in sType && "Throwable" !in sType && "Throwable" !in sStr.orEmpty()
                    if (isNonProjectileEntity) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setDirectionAndMovement($sStr, ${call.arguments.joinToString(", ")})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
            }
        }

        // 7. Unwrap `try { ... PacketBuffer.readCompoundTag()/readItemStack() ... } catch (IOException e) { ... }` since 1.16.5 PacketBuffer no longer throws IOException
        for (ts in cu.findAll(com.github.javaparser.ast.stmt.TryStmt::class.java).toList()) {
            if (ts.findCompilationUnit().isEmpty) continue
            if (ts.resources.isEmpty() && ts.finallyBlock.isEmpty && ts.catchClauses.size == 1 &&
                ts.catchClauses[0].parameter.typeAsString.substringAfterLast('.') == "IOException"
            ) {
                val calls = ts.tryBlock.findAll(MethodCallExpr::class.java)
                val isNonThrowingBufRead = { c: MethodCallExpr ->
                    c.nameAsString in setOf("readCompoundTag", "readItemStack") &&
                        c.scope.map { isDeclTypeMatch(it, setOf("PacketBuffer", "ByteBuf")) }.orElse(false)
                }
                val hasBufRead = calls.any(isNonThrowingBufRead)
                val hasThrowingCall = calls.any { c ->
                    !isNonThrowingBufRead(c) && (
                        c.nameAsString in setOf("writePacketData", "readPacketData", "serialize", "deserialize") ||
                            runCatching {
                                c.resolve().specifiedExceptions.any { ex ->
                                    ex.describe() in setOf("java.io.IOException", "java.lang.Exception", "java.lang.Throwable")
                                }
                            }.getOrDefault(false)
                        )
                }
                if (hasBufRead && !hasThrowingCall) {
                    val parentBlock = ts.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt
                    if (parentBlock != null) {
                        val idxPos = parentBlock.statements.indexOf(ts)
                        if (idxPos >= 0) {
                            ts.tryBlock.statements.forEachIndexed { offset, st ->
                                parentBlock.statements.add(idxPos + offset, st.clone())
                            }
                            ts.remove()
                            changed = true
                        }
                    }
                }
            }
        }

        // 8. Guard singleton properties (<= 1 allowed values) against 1.16.5 StateContainer$Builder.validateProperty IAE
        if (idx.singletonPropQualified.isNotEmpty() || idx.singletonEnumNames.isNotEmpty()) {
            fun isSingletonPropExpr(expr: com.github.javaparser.ast.expr.Expression): Boolean {
                when (expr) {
                    is com.github.javaparser.ast.expr.NameExpr -> {
                        val encC = expr.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                        if (encC != null) {
                            val encFqn = encC.fullyQualifiedName.orElse(if (env.cuPkg.isEmpty()) encC.nameAsString else "${env.cuPkg}.${encC.nameAsString}")
                            if (idx.singletonPropFieldsByOwner[encFqn]?.contains(expr.nameAsString) == true ||
                                idx.singletonPropFieldsByOwner[encC.nameAsString]?.contains(expr.nameAsString) == true
                            ) return true
                        }
                    }
                    is FieldAccessExpr -> {
                        val scName = expr.scope.toString().substringAfterLast('.')
                        if ("$scName.${expr.nameAsString}" in idx.singletonPropQualified ||
                            "${expr.scope}.${expr.nameAsString}" in idx.singletonPropQualified
                        ) return true
                    }
                }
                val rType = resolvedOrInferred(expr).orEmpty()
                if ('<' in rType && '>' in rType) {
                    val inner = rType.substringAfter('<').substringBeforeLast('>').trim()
                    if (inner in idx.singletonEnumNames || inner.substringAfterLast('.') in idx.singletonEnumNames) {
                        return true
                    }
                }
                return false
            }

            for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
                if (call.findCompilationUnit().isEmpty) continue
                val sc = call.scope.orElse(null) ?: continue
                when (call.nameAsString) {
                    "add" -> {
                        val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        if (encM != null && encM.nameAsString in setOf("fillStateContainer", "createBlockState") &&
                            call.arguments.isNotEmpty() && call.arguments.any { isSingletonPropExpr(it) }
                        ) {
                            val argsStr = call.arguments.joinToString(", ")
                            call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.addValidProperties($sc, $argsStr)"))
                            env.onNeedsWorldCompat()
                            cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                            changed = true
                        }
                    }
                    "with", "withProperty" -> if (call.arguments.size == 2 && isSingletonPropExpr(call.getArgument(0))) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.withPropertySafe($sc, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                    "get", "getValue" -> if (call.arguments.size == 1 && isSingletonPropExpr(call.getArgument(0))) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getPropertySafe($sc, ${call.getArgument(0)})"))
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        changed = true
                    }
                }
            }
        }

        return changed
    }

    private fun rewriteBatch31AONodes(
        cu: CompilationUnit,
        compatPkg: String,
        projectWorldSavedDataFqns: Set<String>,
        projectTileFqns: Set<String>,
        projectBlockFqns: Set<String>,
        projectRecipeFqns: Set<String>,
        projectLegacyProfessionFqns: Set<String>,
        sdkContext: Forge1122SdkContext?,
        onNeedsWorldCompat: () -> Unit,
    ): Boolean {
        var changed = false
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val recipeSimpleNames = projectRecipeFqns.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        val legacyProfSimpleNames = projectLegacyProfessionFqns.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        val wsdSimpleNames = projectWorldSavedDataFqns.mapTo(mutableSetOf()) { it.substringAfterLast('.') }

        fun resolvedOrInferred(expr: com.github.javaparser.ast.expr.Expression): String? =
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, expr)

        fun isStringListExpr(expr: com.github.javaparser.ast.expr.Expression, ctxNode: com.github.javaparser.ast.Node): Boolean {
            val rType = resolvedOrInferred(expr)
            if (rType != null && "List<java.lang.String>" in rType) return true
            if (rType != null && "List<String>" in rType) return true
            val name = expr.toString().removePrefix("this.").trim()
            val encMethod = ctxNode.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
            val paramType = encMethod?.parameters?.firstOrNull { it.nameAsString == name }?.typeAsString
            if (paramType != null && "List<String>" in paramType) return true
            val ctor = ctxNode.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
            val ctorParamType = ctor?.parameters?.firstOrNull { it.nameAsString == name }?.typeAsString
            if (ctorParamType != null && "List<String>" in ctorParamType) return true
            val localType = encMethod?.body?.orElse(null)?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                ?.firstOrNull { it.nameAsString == name }?.typeAsString
            if (localType != null && "List<String>" in localType) return true
            val encCls = ctxNode.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
            val fieldType = encCls?.fields?.firstOrNull { f -> f.variables.any { it.nameAsString == name } }?.elementType?.asString()
            if (fieldType != null && "List<String>" in fieldType) return true
            return false
        }

        fun needsCompat() {
            onNeedsWorldCompat()
            cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
        }

        // 1. Class-level structural fixes: Block.getFogColor, TileEntity.tileEntityInvalid, ConfirmScreen, Container, ChunkPrimer, ItemTooltipEvent subclasses
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val clsFqn = if (cuPkg.isEmpty()) cls.nameAsString else "$cuPkg.${cls.nameAsString}"
            val superNames = cls.extendedTypes.map { it.nameAsString.substringAfterLast('.') }.toSet()

            // Block.getFogColor signature reorder: (World, BlockPos, BlockState, Entity, Vector3d, float) -> (BlockState, IWorldReader, BlockPos, Entity, Vector3d, float)
            if (clsFqn in projectBlockFqns || superNames.any { it in setOf("Block", "FlowingFluidBlock", "ContainerBlock") }) {
                for (m in cls.methods) {
                    if (m.nameAsString == "getFogColor" && m.parameters.size == 6) {
                        val t0 = m.getParameter(0).typeAsString.substringAfterLast('.')
                        val t2 = m.getParameter(2).typeAsString.substringAfterLast('.')
                        if (t0 in setOf("World", "IWorld", "IWorldReader") && t2 == "BlockState") {
                            val p0 = m.getParameter(0).clone()
                            val p1 = m.getParameter(1).clone()
                            val p2 = m.getParameter(2).clone()
                            p0.setType("net.minecraft.world.IWorldReader")
                            m.setParameter(0, p2)
                            m.setParameter(1, p0)
                            m.setParameter(2, p1)
                            changed = true
                        }
                    }
                }
            }

            // TileEntity.tileEntityInvalid -> removed
            if (clsFqn in projectTileFqns || superNames.any { it in setOf("TileEntity", "LockableTileEntity", "TileEntityBase") }) {
                for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString == "tileEntityInvalid" && fa.scope is com.github.javaparser.ast.expr.ThisExpr) {
                        fa.setName("removed")
                        changed = true
                    }
                }
                for (ne in cls.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).toList()) {
                    val p = ne.parentNode.orElse(null)
                    if (ne.nameAsString == "tileEntityInvalid" &&
                        !((p is FieldAccessExpr && p.name === ne) || (p is MethodCallExpr && p.name === ne))
                    ) {
                        ne.setName("removed")
                        changed = true
                    }
                }
            }

            // ConfirmScreen subclass: 4-arg super(parent, l1, l2, id) + String -> ITextComponent button fields
            if ("ConfirmScreen" in superNames || "GuiYesNo" in superNames) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (sup != null && !sup.isThis && sup.arguments.size == 4) {
                        val p0 = sup.getArgument(0)
                        val p1 = sup.getArgument(1)
                        val p2 = sup.getArgument(2)
                        val cb = if (p0.isNullLiteralExpr) {
                            "(boolean modporterAccepted) -> {}"
                        } else {
                            "(boolean modporterAccepted) -> net.minecraft.client.Minecraft.getInstance().displayGuiScreen(($p0) instanceof net.minecraft.client.gui.screen.Screen ? (net.minecraft.client.gui.screen.Screen) ($p0) : null)"
                        }
                        sup.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression(cb),
                                StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($p1)"),
                                StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($p2)"),
                            )
                        )
                        changed = true
                    }
                }
                for (assign in cls.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
                    val fa = assign.target as? FieldAccessExpr ?: continue
                    if (fa.nameAsString in setOf("confirmButtonText", "cancelButtonText")) {
                        val rhs = assign.value
                        val rStr = rhs.toString()
                        if ("TextComponent" !in rStr && "ITextComponent" !in rStr) {
                            assign.setValue(StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($rStr)"))
                            changed = true
                        }
                    }
                }
            }

            // Container subclass: drop stale @Override on getSlotFromInventory(IInventory, int)
            if ("Container" in superNames || cls.nameAsString.startsWith("Container")) {
                for (m in cls.methods) {
                    if (m.nameAsString == "getSlotFromInventory" && m.parameters.size == 2) {
                        if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    }
                }
            }

            // ItemTooltipEvent subclass: convert List<String> arg 2 in super(...)
            if ("ItemTooltipEvent" in superNames) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (sup != null && !sup.isThis && sup.arguments.size == 4) {
                        val a2 = sup.getArgument(2)
                        if (isStringListExpr(a2, sup) && "toTextComponentList" !in a2.toString()) {
                            needsCompat()
                            sup.setArgument(2, StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.toTextComponentList($a2)"))
                            changed = true
                        }
                    }
                }
            }

            // ChunkPrimer subclass: add super(new ChunkPos(0, 0), UpgradeData.EMPTY) + drop stale @Override on 4-arg setBlockState
            if (!cls.isAbstract && "ChunkPrimer" in superNames) {
                if (cls.constructors.isEmpty()) {
                    val ctor = cls.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                    ctor.body.addStatement(StaticJavaParser.parseStatement("super(new net.minecraft.util.math.ChunkPos(0, 0), net.minecraft.util.palette.UpgradeData.EMPTY);"))
                    changed = true
                } else {
                    for (ctor in cls.constructors) {
                        val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                        if (first == null) {
                            ctor.body.addStatement(0, StaticJavaParser.parseStatement("super(new net.minecraft.util.math.ChunkPos(0, 0), net.minecraft.util.palette.UpgradeData.EMPTY);"))
                            changed = true
                        }
                    }
                }
                for (m in cls.methods) {
                    if (m.nameAsString == "setBlockState" && m.parameters.size == 4) {
                        if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    }
                }
            }
        }

        // 2. FieldAccessExpr renames: ForgeRegistries.VILLAGER_PROFESSIONS -> PROFESSIONS
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.nameAsString == "VILLAGER_PROFESSIONS" && fa.scope.toString().substringAfterLast('.') == "ForgeRegistries") {
                fa.setName("PROFESSIONS")
                changed = true
            }
        }

        // 3. ObjectCreationExpr: new ItemTooltipEvent(stack, player, listOfString, flags)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString == "ItemTooltipEvent" && oce.arguments.size == 4 && !oce.anonymousClassBody.isPresent) {
                val a2 = oce.getArgument(2)
                if (isStringListExpr(a2, oce)) {
                    needsCompat()
                    oce.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.createItemTooltipEvent(${oce.arguments.joinToString(", ")})"))
                    changed = true
                }
            }
        }

        // 4. MethodCallExpr normalizations
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val sStr = sc?.toString()
            when (call.nameAsString) {
                "writeToNBT", "readFromNBT" -> if (call.arguments.size == 1 && sc != null && sStr !in setOf("this", "super")) {
                    val sType = resolvedOrInferred(sc)
                    val sSimple = sType?.substringAfterLast('.')
                    val isWsd = sType in projectWorldSavedDataFqns ||
                        sSimple in wsdSimpleNames ||
                        (sType != null && sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.world.storage.WorldSavedData") == true) ||
                        sStr.orEmpty().contains("WorldSavedData") ||
                        sStr.orEmpty().lowercase().let { "agedata" in it || "saveddata" in it }
                    if (isWsd) {
                        call.setName(if (call.nameAsString == "writeToNBT") "write" else "read")
                        changed = true
                    }
                }
                "getFogColor" -> if (call.arguments.size == 6) {
                    val a0 = call.getArgument(0)
                    val a2 = call.getArgument(2)
                    val a0Type = resolvedOrInferred(a0)?.substringAfterLast('.')
                    val a2Type = resolvedOrInferred(a2)?.substringAfterLast('.')
                    if ((a0Type in setOf("World", "IWorld", "IWorldReader") || a0.toString() == "world") &&
                        (a2Type == "BlockState" || "state" in a2.toString().lowercase())
                    ) {
                        val orig0 = a0.clone()
                        val orig1 = call.getArgument(1).clone()
                        val orig2 = a2.clone()
                        call.setArgument(0, orig2)
                        call.setArgument(1, orig0)
                        call.setArgument(2, orig1)
                        changed = true
                    }
                }
                "createTileEntity" -> if (call.arguments.size == 2) {
                    val a0 = call.getArgument(0)
                    val a1 = call.getArgument(1)
                    val a0Type = resolvedOrInferred(a0)?.substringAfterLast('.')
                    val a1Type = resolvedOrInferred(a1)?.substringAfterLast('.')
                    val a0IsWorld = a0Type in setOf("World", "ServerWorld", "ClientWorld", "IWorld", "IBlockReader") ||
                        a0.toString().lowercase().startsWith("world")
                    val a1IsState = a1Type == "BlockState" || "state" in a1.toString().lowercase()
                    if (a0IsWorld && a1IsState) {
                        val tmp = a0.clone()
                        call.setArgument(0, a1.clone())
                        call.setArgument(1, tmp)
                        changed = true
                    }
                }
                "getBiome" -> if (call.arguments.size == 1 && sc != null && sStr !in setOf("this", "super")) {
                    val sType = resolvedOrInferred(sc)
                    val sSimple = sType?.substringAfterLast('.')
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val declParam = encM?.parameters?.firstOrNull { it.nameAsString == sStr }?.typeAsString?.substringAfterLast('.')
                    val isDisplayReader = sSimple in setOf("IBlockDisplayReader", "IBlockReader") || declParam in setOf("IBlockDisplayReader", "IBlockReader")
                    if (isDisplayReader) {
                        val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                        if (stmt != null && stmt.expression === call) {
                            stmt.replace(StaticJavaParser.parseStatement("if ($sStr instanceof net.minecraft.world.IWorldReader) { ((net.minecraft.world.IWorldReader) $sStr).getBiome(${call.getArgument(0)}); }"))
                        } else {
                            call.replace(StaticJavaParser.parseExpression("($sStr instanceof net.minecraft.world.IWorldReader ? ((net.minecraft.world.IWorldReader) $sStr).getBiome(${call.getArgument(0)}) : null)"))
                        }
                        changed = true
                    }
                }
                "isHere" -> if (call.arguments.size == 2 && sc != null) {
                    val sType = resolvedOrInferred(sc)?.substringAfterLast('.')
                    if (sType == "Slot" || "slot" in sStr.orEmpty().lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("(($sStr).inventory == (${call.getArgument(0)}) && ($sStr).getSlotIndex() == (${call.getArgument(1)}))"))
                        changed = true
                    }
                }
                "onItemTooltip" -> if (call.arguments.size == 4 && sStr?.substringAfterLast('.') == "ForgeEventFactory") {
                    val a2 = call.getArgument(2)
                    if (isStringListExpr(a2, call)) {
                        needsCompat()
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.onItemTooltip(${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                }
                "getColor" -> if (call.arguments.size == 2 && sc != null && sStr !in setOf("this", "super")) {
                    val sType = resolvedOrInferred(sc)
                    val sSimple = sType?.substringAfterLast('.')
                    if (sSimple in setOf("Fluid", "LegacyFluid", "FlowingFluid", "ForgeFlowingFluid") ||
                        (sType != null && sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.fluid.Fluid") == true)
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$sStr.getAttributes().getColor(${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "queueForRegistration" -> if (call.arguments.size == 1) {
                    val arg0 = call.getArgument(0)
                    val oce = arg0 as? ObjectCreationExpr
                    val aType = if (oce != null) oce.type.nameAsString.substringAfterLast('.') else resolvedOrInferred(arg0)?.substringAfterLast('.')
                    val aFqn = resolvedOrInferred(arg0)
                    if (aType in recipeSimpleNames || aFqn in projectRecipeFqns) {
                        needsCompat()
                        call.setArgument(0, StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.asRecipeSerializer($arg0)"))
                        changed = true
                    }
                }
                "add" -> if (call.arguments.size == 1 && sc is FieldAccessExpr && sc.nameAsString == "weatherEffects") {
                    call.replace(StaticJavaParser.parseExpression("${sc.scope}.addEntity(${call.getArgument(0)})"))
                    changed = true
                }
                "getBlockReachDistance" -> if (call.arguments.isEmpty() && sc is FieldAccessExpr && sc.nameAsString == "interactionManager") {
                    call.replace(StaticJavaParser.parseExpression("(${sc.scope}).getAttributeValue(net.minecraftforge.common.ForgeMod.REACH_DISTANCE.get())"))
                    changed = true
                }
                "getWorld" -> if (call.arguments.size == 1 && sc != null) {
                    val sType = resolvedOrInferred(sc)?.substringAfterLast('.')
                    val a0 = call.getArgument(0)
                    val a0Type = resolvedOrInferred(a0)
                    val a0Str = a0.toString()
                    val isServer = sType == "MinecraftServer" || sStr.orEmpty().endsWith("getCurrentServer()") || sStr.orEmpty().endsWith("getServer()")
                    val isKey = a0Type?.contains("RegistryKey") == true || "worldKeyForDimensionId" in a0Str || a0Str.startsWith("World.") || a0Str.startsWith("net.minecraft.world.World.")
                    if (isServer && !isKey) {
                        needsCompat()
                        call.setArgument(0, StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.worldKeyForDimensionId($a0Str)"))
                        changed = true
                    }
                }
                "getPermissionLevel" -> if (call.arguments.size == 1 && sc is MethodCallExpr && sc.nameAsString == "getOppedPlayers" && sc.arguments.isEmpty()) {
                    val plCall = sc.scope.orElse(null) as? MethodCallExpr
                    if (plCall != null && plCall.nameAsString == "getPlayerList" && plCall.arguments.isEmpty() && plCall.scope.isPresent) {
                        call.replace(StaticJavaParser.parseExpression("${plCall.scope.get()}.getPermissionLevel(${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "setWorldTime" -> if (call.arguments.size == 1 && sc != null && sStr !in setOf("this", "super")) {
                    val sType = resolvedOrInferred(sc)?.substringAfterLast('.')
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val declLocal = encM?.body?.orElse(null)?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        ?.firstOrNull { it.nameAsString == sStr }?.typeAsString?.substringAfterLast('.')
                    if (sType in setOf("ServerWorld", "World", "ClientWorld") || declLocal in setOf("ServerWorld", "World", "ClientWorld")) {
                        call.setName("setDayTime")
                        changed = true
                    }
                }
                "register" -> if (call.arguments.size == 1 && sStr?.endsWith("ForgeRegistries.PROFESSIONS") == true) {
                    val a0 = call.getArgument(0)
                    val aFqn = resolvedOrInferred(a0)
                    val aName = a0.toString().removePrefix("this.").trim()
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val declType = encM?.parameters?.firstOrNull { it.nameAsString == aName }?.typeAsString
                        ?: encM?.body?.orElse(null)?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                            ?.firstOrNull { it.nameAsString == aName }?.typeAsString
                        ?: encCls?.fields?.firstOrNull { f -> f.variables.any { it.nameAsString == aName } }?.elementType?.asString()
                    val aSimple = aFqn?.substringAfterLast('.') ?: declType?.substringAfterLast('.')
                    if (aFqn in projectLegacyProfessionFqns ||
                        aSimple in legacyProfSimpleNames ||
                        declType?.contains("VillagerRegistry") == true ||
                        aFqn?.contains("VillagerRegistry") == true
                    ) {
                        needsCompat()
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.registerVillagerProfession($a0)"))
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun stripRedundantDirectionToAxis(cu: CompilationUnit): Boolean {
        var changed = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "toAxis" && call.arguments.isEmpty() && call.scope.isPresent) {
                val inner = call.scope.get()
                val unwrapped = generateSequence(inner) { (it as? com.github.javaparser.ast.expr.EnclosedExpr)?.inner }.last()
                val uStr = unwrapped.toString()
                val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val rootName = uStr.substringBefore('.').substringBefore('[').trim()
                val declType = encM?.parameters?.firstOrNull { it.nameAsString == rootName }?.typeAsString
                    ?: encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == rootName }?.typeAsString
                    ?: encCls?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == rootName }?.typeAsString
                val isDirAxis = "Direction.Axis" in uStr ||
                    (declType != null && (declType == "Axis" || declType.endsWith(".Axis")) && "BlockLogEnumAxis" !in declType)
                if (isDirAxis) {
                    val replacement = if (uStr.endsWith(".Axis.NONE")) {
                        StaticJavaParser.parseExpression(uStr.removeSuffix("NONE") + "Y")
                    } else {
                        unwrapped.clone()
                    }
                    call.replace(replacement)
                    changed = true
                }
            }
        }
        return changed
    }

    // The old coal item had two subtypes. In a guarded registry lookup, keep the
    // constructor and the immediately following metadata readback in agreement.
    private fun preserveCoalVariant(cu: CompilationUnit, creation: ObjectCreationExpr) {
        if (creation.arguments.size != 3 || !creation.getArgument(0).isNameExpr ||
            !creation.getArgument(2).isNameExpr ||
            Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, creation.type) != "net.minecraft.item.ItemStack") return
        val assignment = creation.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr ?: return
        if (!assignment.target.isNameExpr || assignment.operator != com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) return
        val stmt = assignment.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: return
        val block = stmt.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: return
        val i = block.statements.indexOfFirst { it === stmt }
        if (i < 0 || i + 1 != block.statements.lastIndex) return
        val guard = block.statements[i + 1] as? com.github.javaparser.ast.stmt.IfStmt ?: return
        val test = guard.condition as? com.github.javaparser.ast.expr.BinaryExpr ?: return
        if (test.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) return
        val stack = assignment.target.asNameExpr().nameAsString
        val item = creation.getArgument(0).asNameExpr().nameAsString
        val metadata = creation.getArgument(2).asNameExpr().nameAsString
        fun readsMeta(c: MethodCallExpr) = c.scope.orElse(null)?.toString() == stack &&
            c.arguments.isEmpty() && c.nameAsString in setOf("getDamage", "getMetadata")
        if (!test.left.isMethodCallExpr || !readsMeta(test.left.asMethodCallExpr()) ||
            test.right.toString() != metadata) return
        val method = creation.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null) ?: return
        if (method.parameters.none { it.nameAsString == metadata && it.typeAsString == "int" && it.isFinal }) return
        val variables = method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
        fun declared(name: String, type: String): com.github.javaparser.ast.body.VariableDeclarator? {
            val variable = variables.singleOrNull { it.nameAsString == name } ?: return null
            val decl = variable.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: return null
            return variable.takeIf { decl.isFinal && Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) == type }
        }
        declared(stack, "net.minecraft.item.ItemStack") ?: return
        val lookup = declared(item, "net.minecraft.item.Item")?.initializer?.orElse(null) as? MethodCallExpr ?: return
        if (lookup.nameAsString != "getObject" || lookup.arguments.size != 1 ||
            !lookup.scope.orElse(null).toString().endsWith("ModporterLegacyRegistries.items()")) return
        val coal = "net.minecraft.item.Items.COAL"
        val charcoal = "net.minecraft.item.Items.CHARCOAL"
        creation.setArgument(0, StaticJavaParser.parseExpression("($item == $coal && $metadata == 1 ? $charcoal : $item)"))
        for (read in guard.findAll(MethodCallExpr::class.java).filter(::readsMeta)) {
            read.replace(StaticJavaParser.parseExpression("($item == $coal && $stack.getItem() == $charcoal ? 1 : $stack.getDamage())"))
        }
    }

    private fun rewriteCommonApiTypesAndLoops(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val metadata = env.metadata
        val compatPkg = env.compatPkg
        val distCompatPkg = env.distCompatPkg
        val rlHelperPkg = env.rlHelperPkg
        val validNsRegex = env.validNsRegex
        val validPathRegex = env.validPathRegex
        val cuPkg = env.cuPkg
        val projectEntityFqns = env.projectEntityFqns
        val eventSubscriberGameObjectFqns = env.eventSubscriberGameObjectFqns
        val onSafeResourceLocationUsed = env.onSafeResourceLocationUsed
        val projectUsesDataParam = env.projectUsesDataParam
        var changed = false

        // Migrate Guava Optional -> java.util.Optional in CUs using 1.16.5 DataSerializers / DataParameter
        val cuTextForOpt = cu.toString()
        val cuDirectlyUsesDataSync = cu.imports.any {
            it.nameAsString in setOf(
                "net.minecraft.network.datasync.DataSerializers",
                "net.minecraft.network.datasync.DataParameter",
                "net.minecraft.network.datasync.EntityDataManager",
            )
        } || "DataSerializers." in cuTextForOpt ||
            "DataParameter<" in cuTextForOpt ||
            "dataManager" in cuTextForOpt ||
            "getDataManager(" in cuTextForOpt
        val cuUsesGuavaOnlyOptionalApi = !cuDirectlyUsesDataSync && cu.findAll(MethodCallExpr::class.java).any {
            it.nameAsString in setOf("transform", "asSet") && it.scope.isPresent
        }
        val cuCallsExternalGuavaOptional = !cuDirectlyUsesDataSync && (
            cu.findAll(ObjectCreationExpr::class.java).any { oce ->
                oce.arguments.any { "Optional" in it.toString() } && run {
                    val ctor = runCatching { oce.resolve() }.getOrNull() ?: return@any false
                    (0 until ctor.numberOfParams).any { idx ->
                        runCatching { ctor.getParam(idx).describeType() }.getOrNull()
                            ?.startsWith("com.google.common.base.Optional") == true
                    }
                }
            } || cu.findAll(MethodCallExpr::class.java).any { mc ->
                mc.arguments.any { "Optional" in it.toString() } && run {
                    val m = runCatching { mc.resolve() }.getOrNull() ?: return@any false
                    (0 until m.numberOfParams).any { idx ->
                        runCatching { m.getParam(idx).describeType() }.getOrNull()
                            ?.startsWith("com.google.common.base.Optional") == true
                    }
                }
            }
            )
        val usesDataParam = cuDirectlyUsesDataSync || (projectUsesDataParam && !env.keepGuavaOptional && !cuUsesGuavaOnlyOptionalApi && !cuCallsExternalGuavaOptional)
        if (usesDataParam) {
            val guavaOptImp = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == "com.google.common.base.Optional" }
            if (guavaOptImp != null) {
                guavaOptImp.setName("java.util.Optional")
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null)?.toString()
                    if (sc == "Optional" || sc == "com.google.common.base.Optional") {
                        when (mc.nameAsString) {
                            "absent" -> if (mc.arguments.isEmpty()) mc.setName("empty")
                            "fromNullable" -> if (mc.arguments.size == 1) mc.setName("ofNullable")
                        }
                    } else if (mc.nameAsString == "orNull" && mc.arguments.isEmpty() && mc.scope.isPresent) {
                        mc.setName("orElse")
                        mc.addArgument("null")
                    } else if (mc.nameAsString == "or" && mc.arguments.size == 1 && mc.scope.isPresent) {
                        mc.setName("orElse")
                    }
                }
                changed = true
            }
        }

        // Strip `throws IOException` from 1.16.5 `IDataSerializer.read(PacketBuffer)` implementations
        for (method in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
            if (method.nameAsString == "read" && method.parameters.size == 1 &&
                method.getParameter(0).typeAsString.substringAfterLast('.') == "PacketBuffer" &&
                method.thrownExceptions.any { it.asString().substringAfterLast('.') == "IOException" }
            ) {
                val enc = method.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val encAnon = method.findAncestor(ObjectCreationExpr::class.java).orElse(null)
                val isDataSerializer = enc?.implementedTypes?.any { it.nameAsString in setOf("DataSerializer", "IDataSerializer") } == true ||
                    encAnon?.type?.nameAsString in setOf("DataSerializer", "IDataSerializer") ||
                    cu.imports.any { it.nameAsString in setOf("net.minecraft.network.datasync.DataSerializer", "net.minecraft.network.datasync.IDataSerializer") }
                if (isDataSerializer && method.body.isPresent) {
                    method.thrownExceptions.removeIf { it.asString().substringAfterLast('.') == "IOException" }
                    val oldBody = method.body.get().toString()
                    method.setBody(
                        StaticJavaParser.parseBlock(
                            "{ try $oldBody catch (RuntimeException modporterRe) { throw modporterRe; } catch (Exception modporterEx) { throw new RuntimeException(modporterEx); } }"
                        )
                    )
                    changed = true
                }
            }
        }

        // Upgrade `EnumMap<EntityPainting.EnumArt, V>` -> `HashMap<PaintingType, V>` since 1.16.5 PaintingType is a ForgeRegistryEntry, not an enum
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.findCompilationUnit().isEmpty) continue
            if (t.nameAsString == "EnumMap" && t.typeArguments.map { args -> args.firstOrNull()?.toString()?.let { a -> "EnumArt" in a || "PaintingType" in a } == true }.orElse(false)) {
                val argsStr = t.typeArguments.get().joinToString(", ")
                t.replace(StaticJavaParser.parseClassOrInterfaceType("java.util.HashMap<$argsStr>"))
                changed = true
            }
        }
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString == "EnumMap" && oce.arguments.size == 1 &&
                ("EnumArt.class" in oce.getArgument(0).toString() || "PaintingType.class" in oce.getArgument(0).toString())
            ) {
                val tArgs = oce.type.typeArguments.map { if (it.isEmpty()) "<>" else "<${it.joinToString(", ")}>" }.orElse("")
                oce.replace(StaticJavaParser.parseExpression("new java.util.HashMap$tArgs()"))
                changed = true
            } else if ((oce.type.nameAsString == "EntityAIFindEntityNearestPlayer" ||
                    oce.type.nameWithScope == "net.minecraft.entity.ai.EntityAIFindEntityNearestPlayer") &&
                oce.arguments.size == 1
            ) {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.entity.ai.goal.NearestAttackableTargetGoal<>(${oce.getArgument(0)}, net.minecraft.entity.player.PlayerEntity.class, true)"))
                changed = true
            } else if (oce.type.nameAsString in setOf("Inventory", "InventoryBasic") && oce.arguments.size == 3) {
                val arg2 = oce.getArgument(2).clone()
                oce.setArguments(NodeList(arg2))
                changed = true
            } else if (!oce.anonymousClassBody.isPresent && oce.type.nameAsString in setOf("ConfirmScreen", "GuiYesNo") && oce.arguments.size == 6) {
                val p0 = oce.getArgument(0)
                val p1 = oce.getArgument(1)
                val p2 = oce.getArgument(2)
                val p3 = oce.getArgument(3)
                val p4 = oce.getArgument(4)
                val p5 = oce.getArgument(5)
                val encCls = oce.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val hasConfirm = p0.toString().trim() != "this" ||
                    encCls?.methods?.any { it.nameAsString == "confirmClicked" && it.parameters.size == 2 } == true
                val cb = if (hasConfirm) {
                    "(boolean modporterAccepted) -> ($p0).confirmClicked(modporterAccepted, $p5)"
                } else {
                    "(boolean modporterAccepted) -> net.minecraft.client.Minecraft.getInstance().displayGuiScreen(($p0) instanceof net.minecraft.client.gui.screen.Screen ? (net.minecraft.client.gui.screen.Screen) ($p0) : null)"
                }
                oce.replace(
                    StaticJavaParser.parseExpression(
                        "new net.minecraft.client.gui.screen.ConfirmScreen($cb, new net.minecraft.util.text.StringTextComponent($p1), new net.minecraft.util.text.StringTextComponent($p2), new net.minecraft.util.text.StringTextComponent($p3), new net.minecraft.util.text.StringTextComponent($p4))"
                    )
                )
                changed = true
            }
        }
        // Handle mc.inGameHasFocus, GameSettings.Options, Biome.Attributes collision, and EnumAxis on custom log blocks
        for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            val fa = assign.target as? FieldAccessExpr ?: continue
            if (fa.nameAsString == "inGameHasFocus" && assign.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                val stmt = assign.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                val vStr = assign.value.toString().trim()
                val fn = if (vStr == "false") "ungrabMouse" else if (vStr == "true") "grabMouse" else null
                if (stmt != null && stmt.expression === assign && fn != null) {
                    stmt.replace(StaticJavaParser.parseStatement("${fa.scope}.mouseHelper.$fn();"))
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val p = fa.parentNode.orElse(null)
            if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) continue
            val scStr = fa.scope.toString()
            when (fa.nameAsString) {
                "inGameHasFocus" -> {
                    fa.replace(StaticJavaParser.parseExpression("($scStr.mouseHelper.isMouseGrabbed())"))
                    changed = true
                }
                "renderPosX", "renderPosY", "renderPosZ" -> if ("RenderManager" in scStr || "renderManager" in scStr) {
                    val fn = "get" + fa.nameAsString.replaceFirstChar { it.uppercaseChar() }
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.$fn($scStr)"))
                    changed = true
                }
                "Options" -> if (scStr.substringAfterLast('.') in setOf("GameSettings", "gameSettings")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.client.AbstractOption"))
                    changed = true
                }
                "EnumAxis" -> if (scStr !in setOf("BlockLog", "BlockLogEnumAxis") && !scStr.endsWith(".BlockLogEnumAxis")) {
                    val cls = cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                        .firstOrNull { it.nameAsString == scStr.substringAfterLast('.') }
                    val definesOwn = cls?.members?.any { (it as? com.github.javaparser.ast.body.EnumDeclaration)?.nameAsString == "EnumAxis" } == true
                    if (!definesOwn) {
                        cu.addImport("$compatPkg.ModporterLegacyBlockEnums")
                        fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyBlockEnums.BlockLogEnumAxis"))
                        changed = true
                    }
                }
            }
        }
        // Disambiguate Attributes.MOVEMENT_SPEED etc. inside Biome subclasses where Biome.Attributes shadows Attributes
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            val isBiomeCls = cls.extendedTypes.any { it.nameAsString in setOf("Biome", "LegacyBiome") || it.nameWithScope == "net.minecraft.world.biome.Biome" }
            if (!isBiomeCls) continue
            for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.scope.toString() in setOf("Attributes", "SharedMonsterAttributes")) {
                    fa.setScope(StaticJavaParser.parseExpression("net.minecraft.entity.ai.attributes.Attributes"))
                    changed = true
                }
            }
        }
        // Fix ConditionalExpr mixing getDisplayName() ITEXTCOMPONENT with a String literal branch
        for (cond in cu.findAll(com.github.javaparser.ast.expr.ConditionalExpr::class.java).toList()) {
            if (cond.findCompilationUnit().isEmpty) continue
            val t = cond.thenExpr
            val e = cond.elseExpr
            fun isStringExpr(ex: com.github.javaparser.ast.expr.Expression): Boolean {
                if (ex.isStringLiteralExpr) return true
                val r = runCatching { ex.calculateResolvedType().describe() }.getOrNull()
                if (r == "java.lang.String") return true
                return ex is MethodCallExpr && ex.nameAsString in setOf("format", "getString", "translateToLocal", "translateToLocalFormatted", "getTranslationKey", "getUnlocalizedName", "toString")
            }
            fun isMcTextComponentDisplayName(ex: com.github.javaparser.ast.expr.Expression): Boolean {
                if (ex !is MethodCallExpr || ex.nameAsString != "getDisplayName" || ex.arguments.isNotEmpty()) return false
                val sc = ex.scope.orElse(null) ?: return false
                val scType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                return (scType != null && (
                    scType.startsWith("net.minecraft.") ||
                        scType.startsWith("net.minecraftforge.") ||
                        scType in env.projectItemFqns ||
                        scType in env.projectBlockFqns ||
                        scType in env.projectTileFqns ||
                        scType in env.projectEntityFqns
                    )) || (scType == null && sc.toString().lowercase().let {
                    "stack" in it || "item" in it || "player" in it || "entity" in it || "block" in it || "tile" in it
                })
            }
            val tIsDisplay = isMcTextComponentDisplayName(t)
            val eIsDisplay = isMcTextComponentDisplayName(e)
            if (tIsDisplay && isStringExpr(e)) {
                cond.setThenExpr(StaticJavaParser.parseExpression("($t).getString()"))
                changed = true
            } else if (eIsDisplay && isStringExpr(t)) {
                cond.setElseExpr(StaticJavaParser.parseExpression("($e).getString()"))
                changed = true
            }
        }
        if (cu.imports.removeIf { it.nameAsString == "net.minecraft.entity.ai.EntityAIFindEntityNearestPlayer" || it.nameAsString == "net.minecraftforge.fml.common.Mod.InstanceFactory" }) {
            changed = true
        }
        for (ann in cu.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).toList()) {
            val n = ann.nameAsString
            if (n == "InstanceFactory" || n == "Mod.InstanceFactory" || n == "net.minecraftforge.fml.common.Mod.InstanceFactory") {
                ann.remove()
                changed = true
            }
        }

        // Rename `getCapabilities()` declared with a non-CapabilityDispatcher return type only on CapabilityProvider subclasses
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val supers = cls.extendedTypes.map { it.nameAsString }
            if (supers.any { "Event" in it }) continue
            val mayExtendCapabilityProvider = supers.any {
                it in setOf("CapabilityProvider", "TileEntity", "Entity", "LivingEntity", "MobEntity", "World", "ServerWorld", "ClientWorld", "Chunk") ||
                    it.startsWith("TileEntity") || it.startsWith("Entity")
            }
            if (!mayExtendCapabilityProvider) continue
            for (method in cls.methods) {
                if (method.nameAsString == "getCapabilities" && method.parameters.isEmpty() && "CapabilityDispatcher" !in method.typeAsString) {
                    method.setName("getLegacyCapabilities")
                    changed = true
                }
            }
        }

        // Normalize invalid `(TargetType) this` self-casts inside `@Mixin` classes -> `((TargetType) (Object) this)`
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.annotations.none { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }) continue
            for (cast in cls.findAll(com.github.javaparser.ast.expr.CastExpr::class.java).toList()) {
                if (cast.expression is com.github.javaparser.ast.expr.ThisExpr) {
                    val tStr = cast.type.asString()
                    if (tStr != "Object" && tStr != "java.lang.Object") {
                        cast.setExpression(StaticJavaParser.parseExpression("(Object) this"))
                        changed = true
                    }
                }
            }
        }

        // Wrap non-static @SubscribeEvent handlers on Item/Block/TileEntity/Entity classes into lightweight listener adapters
        // so EVENT_BUS.register(gameObjectInstance) does not inspect IForgeItem/Item client-only method descriptors on DEDICATED_SERVER.
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val fqn = cls.fullyQualifiedName.orElse(if (cuPkg.isEmpty()) cls.nameAsString else "$cuPkg.${cls.nameAsString}")
            if (fqn !in eventSubscriberGameObjectFqns) continue
            if (cls.methods.any { it.nameAsString == "modporterAsEventListener" && it.parameters.isEmpty() }) continue
            val subMethods = cls.methods.filter { m ->
                !m.isStatic && m.parameters.size == 1 &&
                    m.annotations.any { a -> a.nameAsString == "SubscribeEvent" || a.nameAsString.endsWith(".SubscribeEvent") }
            }
            if (subMethods.isEmpty()) continue
            val forwards = subMethods.joinToString("\n            ") { m ->
                val annStr = m.annotations
                    .filter { a ->
                        val n = a.nameAsString
                        n == "SubscribeEvent" || n.endsWith(".SubscribeEvent") || n == "OnlyIn" || n.endsWith(".OnlyIn")
                    }
                    .joinToString(" ") { it.toString() }
                val p = m.getParameter(0)
                "$annStr public void ${m.nameAsString}(${p.typeAsString} ${p.nameAsString}) { modporterSelf.${m.nameAsString}(${p.nameAsString}); }"
            }
            if (cls.fields.none { f -> f.variables.any { it.nameAsString == "modporterEventListener" } }) {
                cls.addField("Object", "modporterEventListener", com.github.javaparser.ast.Modifier.Keyword.PRIVATE, com.github.javaparser.ast.Modifier.Keyword.TRANSIENT)
            }
            val adapterMethod = StaticJavaParser.parseBodyDeclaration(
                """
                public Object modporterAsEventListener() {
                    if (this.modporterEventListener == null) {
                        final ${cls.nameAsString} modporterSelf = this;
                        this.modporterEventListener = new Object() {
                            $forwards
                        };
                    }
                    return this.modporterEventListener;
                }
                """.trimIndent()
            )
            cls.addMember(adapterMethod)
            changed = true
        }

        // Rewrite `ICapabilityProvider` (`hasCapability` strip + `getCapability -> LazyOptional`)
        for (method in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
            if (method.nameAsString == "hasCapability" && method.parameters.size == 2) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            } else if (!method.isStatic && method.nameAsString == "getCapability" && method.parameters.size == 2 && "LazyOptional" !in method.typeAsString &&
                (method.annotations.any { it.nameAsString == "Override" } ||
                    "Capability" in method.getParameter(0).typeAsString ||
                    method.typeParameters.any { it.nameAsString == "T" })
            ) {
                val hasTypeParamT = method.typeParameters.any { it.nameAsString == "T" }
                method.setType("net.minecraftforge.common.util.LazyOptional<T>")
                method.body.ifPresent { body ->
                    for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                        if (mc.nameAsString == "cast" && mc.arguments.size == 1 && mc.scope.isPresent && "LazyOptional" !in mc.scope.get().toString()) {
                            val arg = mc.getArgument(0)
                            val rep = if (hasTypeParamT) "((T) (Object) ($arg))" else "($arg)"
                            mc.replace(StaticJavaParser.parseExpression(rep))
                        }
                    }
                    fun wrapLazy(e: com.github.javaparser.ast.expr.Expression): String = when {
                        e.isNullLiteralExpr -> "net.minecraftforge.common.util.LazyOptional.empty()"
                        e is com.github.javaparser.ast.expr.EnclosedExpr -> wrapLazy(e.inner)
                        e is com.github.javaparser.ast.expr.ConditionalExpr -> "((${e.condition}) ? ${wrapLazy(e.thenExpr)} : ${wrapLazy(e.elseExpr)})"
                        e is MethodCallExpr && e.nameAsString == "getCapability" && e.scope.map { it.toString() == "super" }.orElse(false) -> e.toString()
                        "LazyOptional." in e.toString() -> e.toString()
                        else -> {
                            val inner = if (e is com.github.javaparser.ast.expr.CastExpr) e.expression else e
                            "net.minecraftforge.common.util.LazyOptional.of(() -> $inner).cast()"
                        }
                    }
                    for (ret in body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)) {
                        val e = ret.expression.orElse(null) ?: continue
                        ret.setExpression(StaticJavaParser.parseExpression(wrapLazy(e)))
                    }
                    val capParamName = method.getParameter(0).nameAsString
                    if ("$capParamName == null" !in body.toString()) {
                        body.addStatement(0, StaticJavaParser.parseStatement("if ($capParamName == null) { return net.minecraftforge.common.util.LazyOptional.empty(); }"))
                    }
                }
                changed = true
            }
        }

        // Ensure classes implementing IStringSerializable (directly or transitively) define getString() delegating to getName() if missing
        for (enm in cu.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java)) {
            val enmFqn = enm.fullyQualifiedName.orElse(if (cuPkg.isEmpty()) enm.nameAsString else "$cuPkg.${enm.nameAsString}")
            val isSerializable = enmFqn in env.projectStringSerializableFqns ||
                enm.implementedTypes.any { it.nameAsString == "IStringSerializable" || it.nameWithScope in env.projectStringSerializableFqns || Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) in env.projectStringSerializableFqns }
            if (isSerializable &&
                enm.methods.none { it.nameAsString == "getString" && it.parameters.isEmpty() } &&
                enm.methods.any { it.nameAsString == "getName" && it.parameters.isEmpty() }
            ) {
                enm.methods.firstOrNull { it.nameAsString == "getName" }?.annotations?.removeIf { it.nameAsString == "Override" }
                val m = enm.addMethod("getString", com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("String")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return getName().toLowerCase(java.util.Locale.ROOT);")) }
                changed = true
            }
        }
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val clsFqn = cls.fullyQualifiedName.orElse(if (cuPkg.isEmpty()) cls.nameAsString else "$cuPkg.${cls.nameAsString}")
            val isSerializable = clsFqn in env.projectStringSerializableFqns ||
                (cls.extendedTypes + cls.implementedTypes).any {
                    it.nameAsString == "IStringSerializable" ||
                        it.nameWithScope in env.projectStringSerializableFqns ||
                        Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) in env.projectStringSerializableFqns
                }
            if (isSerializable &&
                cls.methods.none { it.nameAsString == "getString" && it.parameters.isEmpty() } &&
                cls.methods.any { it.nameAsString == "getName" && it.parameters.isEmpty() }
            ) {
                cls.methods.firstOrNull { it.nameAsString == "getName" }?.annotations?.removeIf { it.nameAsString == "Override" }
                val m = cls.addMethod("getString", com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("String")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return getName().toLowerCase(java.util.Locale.ROOT);")) }
                changed = true
            }
        }

        // Remove 3rd numeric metadata arg in `new ItemStack(itemOrBlock, count, metaInt)` when not CompoundNBT/Optional
        // Also normalize non-literal or mixed-case/legacy-char `new ResourceLocation(...)` calls for 1.16.5 validation
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if ((oce.type.nameAsString == "RenderGlobal" || oce.type.nameAsString == "WorldRenderer" ||
                    oce.type.nameWithScope == "net.minecraft.client.renderer.WorldRenderer" ||
                    oce.type.nameWithScope == "net.minecraft.client.renderer.RenderGlobal") &&
                oce.arguments.size == 1
            ) {
                oce.addArgument(StaticJavaParser.parseExpression("${oce.getArgument(0)}.getRenderTypeBuffers()"))
                changed = true
            } else if ((oce.type.nameAsString == "ItemStack" || oce.type.nameWithScope == "net.minecraft.item.ItemStack") &&
                oce.arguments.size in 3..4
            ) {
                val third = oce.getArgument(2)
                val thirdType = runCatching { third.calculateResolvedType().describe() }.getOrNull()
                if (thirdType == null || thirdType in setOf("int", "java.lang.Integer", "short", "byte")) {
                    if (thirdType != "net.minecraft.nbt.CompoundNBT" && thirdType?.startsWith("java.util.Optional") != true) {
                        preserveCoalVariant(cu, oce)
                        val savedIndex = third.toString()
                        oce.arguments.removeAt(2)
                        // An indexed atlas item reads its selector from ItemStack damage.
                        // Preserve both integer and char-to-index factories, evaluating once.
                        val ret = oce.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ReturnStmt
                        val factory = ret?.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java)?.orElse(null)
                        val cls = factory?.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)?.orElse(null)
                        if (ret != null && factory != null && factory.isStatic && cls != null &&
                            cls.extendedTypes.any { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) == "net.minecraft.item.Item" } &&
                            cls.fields.any { f -> f.isStatic && f.isFinal && f.variables.any { it.typeAsString == "char[]" } } &&
                            cls.methods.any { m -> m.isStatic && m.typeAsString == "int" &&
                                m.parameters.size == 1 && m.getParameter(0).typeAsString == "ItemStack" &&
                                m.body.orElse(null)?.statements?.singleOrNull()?.toString() in listOf(
                                    "return ${m.getParameter(0).nameAsString}.getDamage();",
                                    "return ${m.getParameter(0).nameAsString}.getItemDamage();",
                                    "return ${m.getParameter(0).nameAsString}.getMetadata();") } &&
                            (factory.parameters.any { it.nameAsString == savedIndex && it.typeAsString == "int" } ||
                                third.isMethodCallExpr && cls.methods.any { m -> m.isStatic && m.typeAsString == "int" &&
                                    m.nameAsString == third.asMethodCallExpr().nameAsString && m.parameters.singleOrNull()?.typeAsString == "char" }) &&
                            !factory.toString().contains("modporterIndexedStack")
                        ) {
                            ret.replace(StaticJavaParser.parseStatement("""
                                {
                                    net.minecraft.item.ItemStack modporterIndexedStack = $oce;
                                    modporterIndexedStack.setDamage($savedIndex);
                                    return modporterIndexedStack;
                                }
                            """.trimIndent()))
                        }
                        changed = true
                    }
                }
            } else if (oce.type.nameAsString == "AttributeModifier" && oce.arguments.size in 3..4) {
                val lastIdx = oce.arguments.size - 1
                val lastArg = oce.getArgument(lastIdx)
                val lastType = runCatching { lastArg.calculateResolvedType().describe() }.getOrNull()
                if ("Operation" !in lastArg.toString() && (lastType == "int" || lastArg.isIntegerLiteralExpr)) {
                    oce.setArgument(lastIdx, StaticJavaParser.parseExpression("net.minecraft.entity.ai.attributes.AttributeModifier.Operation.byId($lastArg)"))
                    changed = true
                }
            } else if (oce.type.nameAsString == "BlockSnapshot" && oce.arguments.size in 3..4) {
                val w = oce.getArgument(0)
                val pos = oce.getArgument(1)
                val extra = if (oce.arguments.size == 4) ", ${oce.getArgument(3)}" else ""
                oce.replace(StaticJavaParser.parseExpression("net.minecraftforge.common.util.BlockSnapshot.create(($w).getDimensionKey(), $w, $pos$extra)"))
                changed = true
            } else if (oce.type.nameAsString == "ModelRenderer" && oce.arguments.size == 2) {
                val a1 = oce.getArgument(1)
                val a1Type = runCatching { a1.calculateResolvedType().describe() }.getOrNull()
                if (a1Type == "java.lang.String" || a1.isStringLiteralExpr) {
                    oce.arguments.removeAt(1)
                    changed = true
                }
            } else if ((oce.type.nameAsString == "GuiConfirmOpenLink" || oce.type.nameAsString == "ConfirmOpenLinkScreen") && oce.arguments.size == 4) {
                val parentArg = oce.getArgument(0)
                val urlArg = oce.getArgument(1)
                val idArg = oce.getArgument(2)
                val trustedArg = oce.getArgument(3)
                val encCls = oce.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val hasConfirm = parentArg.toString().trim() != "this" ||
                    encCls?.methods?.any { it.nameAsString == "confirmClicked" && it.parameters.size == 2 } == true
                val cb = if (hasConfirm) {
                    "(boolean modporterAccepted) -> ($parentArg).confirmClicked(modporterAccepted, $idArg)"
                } else {
                    "(boolean modporterAccepted) -> net.minecraft.client.Minecraft.getInstance().displayGuiScreen(($parentArg) instanceof net.minecraft.client.gui.screen.Screen ? (net.minecraft.client.gui.screen.Screen) ($parentArg) : null)"
                }
                oce.setArguments(
                    NodeList(
                        StaticJavaParser.parseExpression(cb),
                        urlArg.clone(),
                        trustedArg.clone(),
                    )
                )
                changed = true
            } else if ((oce.type.nameAsString == "NoiseGeneratorPerlin" || oce.type.nameAsString == "PerlinNoiseGenerator") && oce.arguments.size == 2) {
                val octaves = oce.getArgument(1)
                oce.setArguments(
                    NodeList(
                        StaticJavaParser.parseExpression("new net.minecraft.util.SharedSeedRandom(0L)"),
                        StaticJavaParser.parseExpression("java.util.stream.IntStream.rangeClosed(-($octaves) + 1, 0)"),
                    )
                )
                changed = true
            } else if (oce.type.nameAsString in setOf("NBTTagInt", "IntNBT", "NBTTagByte", "ByteNBT", "NBTTagShort", "ShortNBT", "NBTTagLong", "LongNBT", "NBTTagFloat", "FloatNBT", "NBTTagDouble", "DoubleNBT", "NBTTagString", "StringNBT") && oce.arguments.size == 1) {
                val clsTarget = when (oce.type.nameAsString) {
                    "NBTTagInt", "IntNBT" -> "net.minecraft.nbt.IntNBT"
                    "NBTTagByte", "ByteNBT" -> "net.minecraft.nbt.ByteNBT"
                    "NBTTagShort", "ShortNBT" -> "net.minecraft.nbt.ShortNBT"
                    "NBTTagLong", "LongNBT" -> "net.minecraft.nbt.LongNBT"
                    "NBTTagFloat", "FloatNBT" -> "net.minecraft.nbt.FloatNBT"
                    "NBTTagDouble", "DoubleNBT" -> "net.minecraft.nbt.DoubleNBT"
                    else -> "net.minecraft.nbt.StringNBT"
                }
                oce.replace(StaticJavaParser.parseExpression("$clsTarget.valueOf(${oce.getArgument(0)})"))
                changed = true
            } else if (oce.type.nameAsString == "BlockPos" && oce.arguments.size == 1) {
                val a0 = oce.getArgument(0)
                val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a0)
                val inEntity = a0 is com.github.javaparser.ast.expr.ThisExpr && cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any {
                    val f = if (cuPkg.isEmpty()) it.nameAsString else "$cuPkg.${it.nameAsString}"
                    f in projectEntityFqns
                }
                if (inEntity || (a0Type != null && (a0Type in projectEntityFqns || "Entity" in a0Type || "Player" in a0Type))) {
                    oce.replace(StaticJavaParser.parseExpression("($a0).getPosition()"))
                    changed = true
                }
            } else if (oce.type.nameAsString == "Style" && oce.arguments.isEmpty() && !oce.anonymousClassBody.isPresent &&
                (oce.type.nameWithScope == "net.minecraft.util.text.Style" || cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.util.text.Style" })
            ) {
                oce.replace(StaticJavaParser.parseExpression("net.minecraft.util.text.Style.EMPTY"))
                changed = true
            } else if (oce.type.nameAsString in setOf("Mutable", "MutableBlockPos") && oce.arguments.size == 1 && !oce.anonymousClassBody.isPresent &&
                ("BlockPos" in oce.type.nameWithScope || cu.imports.any { it.nameAsString.endsWith(".BlockPos") || it.nameAsString.endsWith(".Mutable") || it.nameAsString.endsWith(".MutableBlockPos") })
            ) {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.BlockPos.Mutable().setPos(${oce.getArgument(0)})"))
                changed = true
            } else if (oce.type.nameAsString == "Explosion" && oce.arguments.size == 8 && !oce.anonymousClassBody.isPresent) {
                val a7 = oce.getArgument(7)
                val a7Str = a7.toString().trim()
                val modeExpr = if ("Mode." !in a7Str) {
                    when (a7Str) {
                        "true" -> "net.minecraft.world.Explosion.Mode.DESTROY"
                        "false" -> "net.minecraft.world.Explosion.Mode.NONE"
                        else -> "(($a7Str) ? net.minecraft.world.Explosion.Mode.DESTROY : net.minecraft.world.Explosion.Mode.NONE)"
                    }
                } else {
                    a7Str
                }
                oce.replace(
                    StaticJavaParser.parseExpression(
                        "new net.minecraft.world.Explosion(${oce.getArgument(0)}, ${oce.getArgument(1)}, (net.minecraft.util.DamageSource) null, (net.minecraft.world.ExplosionContext) null, ${oce.getArgument(2)}, ${oce.getArgument(3)}, ${oce.getArgument(4)}, ${oce.getArgument(5)}, ${oce.getArgument(6)}, $modeExpr)"
                    )
                )
                changed = true
            } else if (oce.type.nameAsString in setOf("SPacketChangeGameState", "SChangeGameStatePacket") && oce.arguments.size == 2) {
                val codeExpr = oce.getArgument(0)
                if (codeExpr.isIntegerLiteralExpr) {
                    val stateField = when (codeExpr.asIntegerLiteralExpr().asNumber().toInt()) {
                        0 -> "SPAWN_NOT_VALID"
                        1 -> "RAINING"
                        2 -> "CLEAR"
                        3 -> "CHANGE_GAMETYPE"
                        4 -> "PERFORM_RESPAWN"
                        5 -> "CHANGE_SETTINGS"
                        6 -> "HIT_PLAYER_ARROW"
                        7 -> "SET_RAIN_STRENGTH"
                        8 -> "SET_THUNDER_STRENGTH"
                        9 -> "STING_PLAYER_PUFFERFISH"
                        10 -> "CURSE_PLAYER_ELDER_GUARDIAN"
                        else -> "SHOW_DEATH_SCREEN"
                    }
                    oce.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.network.play.server.SChangeGameStatePacket.$stateField"))
                    changed = true
                }
            } else if ((oce.type.nameAsString == "ResourceLocation" || oce.type.nameWithScope == "net.minecraft.util.ResourceLocation") &&
                oce.arguments.size in 1..2 &&
                !oce.anonymousClassBody.isPresent
            ) {
                val rewriteLegacyTextureLiteral = { raw: String ->
                    when {
                        raw.startsWith("textures/items/") -> "textures/item/" + raw.removePrefix("textures/items/")
                        raw.startsWith("textures/blocks/") -> "textures/block/" + raw.removePrefix("textures/blocks/")
                        else -> raw
                    }
                }
                val isAlreadyValidLiteral = when (oce.arguments.size) {
                    1 -> {
                        val a0 = oce.getArgument(0)
                        if (a0.isStringLiteralExpr) {
                            val s = a0.asStringLiteralExpr().asString()
                            val colon = s.indexOf(':')
                            val nsPart = if (colon >= 0) s.substring(0, colon) else null
                            val rawPath = if (colon >= 0) s.substring(colon + 1) else s
                            val normPath = rewriteLegacyTextureLiteral(rawPath)
                            if (normPath != rawPath && (nsPart == null || validNsRegex.matches(nsPart)) && validPathRegex.matches(normPath)) {
                                val updated = if (nsPart != null) "$nsPart:$normPath" else normPath
                                a0.asStringLiteralExpr().setValue(updated)
                                changed = true
                                true
                            } else if (nsPart != null) {
                                validNsRegex.matches(nsPart) && validPathRegex.matches(rawPath)
                            } else {
                                validPathRegex.matches(rawPath)
                            }
                        } else {
                            false
                        }
                    }
                    else -> {
                        val a0 = oce.getArgument(0)
                        val a1 = oce.getArgument(1)
                        if (a0.isStringLiteralExpr && a1.isStringLiteralExpr) {
                            val rawNs = a0.asStringLiteralExpr().asString()
                            val rawPath = a1.asStringLiteralExpr().asString()
                            val normPath = rewriteLegacyTextureLiteral(rawPath)
                            if (normPath != rawPath && validNsRegex.matches(rawNs) && validPathRegex.matches(normPath)) {
                                a1.asStringLiteralExpr().setValue(normPath)
                                changed = true
                            }
                            validNsRegex.matches(rawNs) && validPathRegex.matches(normPath)
                        } else {
                            false
                        }
                    }
                }
                if (!isAlreadyValidLiteral) {
                    val argsText = oce.arguments.joinToString(", ") { it.toString() }
                    oce.replace(StaticJavaParser.parseExpression("$rlHelperPkg.ModporterLegacyResourceLocations.of($argsText)"))
                    onSafeResourceLocationUsed()
                    changed = true
                }
            } else if ((oce.type.nameAsString == "ModelResourceLocation" || oce.type.nameWithScope.endsWith(".ModelResourceLocation")) &&
                oce.arguments.size == 2 &&
                !oce.anonymousClassBody.isPresent
            ) {
                val a0 = oce.getArgument(0)
                val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a0)
                val alreadyRl = a0Type == "net.minecraft.util.ResourceLocation" || "ModporterLegacyResourceLocations.of" in a0.toString()
                val alreadyValidLit = a0.isStringLiteralExpr && a0.asStringLiteralExpr().asString().let { s ->
                    val colon = s.indexOf(':')
                    if (colon >= 0) validNsRegex.matches(s.substring(0, colon)) && validPathRegex.matches(s.substring(colon + 1))
                    else validPathRegex.matches(s)
                }
                if (!alreadyRl && !alreadyValidLit) {
                    oce.setArgument(0, StaticJavaParser.parseExpression("$rlHelperPkg.ModporterLegacyResourceLocations.of($a0)"))
                    onSafeResourceLocationUsed()
                    changed = true
                }
            }
        }

        // Handle `BlockPos.getAllInBox` (returns Stream in 1.16.5) and `getAllInBoxMutable` (returns Iterable<BlockPos>) in enhanced for-loops
        for (fe in cu.findAll(com.github.javaparser.ast.stmt.ForEachStmt::class.java).toList()) {
            if (fe.findCompilationUnit().isEmpty) continue
            val mc = fe.iterable as? MethodCallExpr ?: continue
            val scName = mc.scope.map { it.toString().substringAfterLast('.') }.orElse("")
            if (scName == "BlockPos" && mc.nameAsString == "getAllInBox") {
                fe.setIterable(StaticJavaParser.parseExpression("((java.lang.Iterable<net.minecraft.util.math.BlockPos>) $mc::iterator)"))
                changed = true
            } else if (scName in setOf("BlockPos", "Mutable", "MutableBlockPos", "BlockPos.Mutable", "BlockPos.MutableBlockPos") && mc.nameAsString == "getAllInBoxMutable") {
                val v = fe.variable.variables.firstOrNull()
                if (v != null && v.type.asString().substringAfterLast('.') in setOf("Mutable", "MutableBlockPos")) {
                    val origName = v.nameAsString
                    val usedNames = fe.body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                    var loopVar = "modporterMutPos"
                    while (loopVar in usedNames || loopVar == origName) {
                        loopVar += "_"
                    }
                    v.setName(loopVar)
                    v.setType("net.minecraft.util.math.BlockPos")
                    val bodyBlock = (fe.body as? com.github.javaparser.ast.stmt.BlockStmt)
                        ?: com.github.javaparser.ast.stmt.BlockStmt().apply {
                            addStatement(fe.body.clone())
                            fe.setBody(this)
                        }
                    bodyBlock.addStatement(
                        0,
                        StaticJavaParser.parseStatement(
                            "net.minecraft.util.math.BlockPos.Mutable $origName = (net.minecraft.util.math.BlockPos.Mutable) $loopVar;"
                        ),
                    )
                    changed = true
                }
            }
        }
        if (rewriteBatch31ETypesAndReads(env)) changed = true
        return changed
    }

    private fun rewriteBatch31ETypesAndReads(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val projectEntityFqns = env.projectEntityFqns
        var changed = false
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString == "BlockPos" && oce.arguments.size == 1) {
                val a0 = oce.getArgument(0)
                val a0Resolved = runCatching { a0.calculateResolvedType() }.getOrNull()
                val a0Type = a0Resolved?.describe()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a0)
                val a0BoundEntity = a0Resolved != null && a0Resolved.isTypeVariable &&
                    a0Resolved.asTypeVariable().asTypeParameter().bounds.any { b ->
                        val bf = b.type.describe()
                        bf in projectEntityFqns || "Entity" in bf || "Player" in bf
                    }
                val encCls = oce.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val isGoalOrNavEntityField = a0.toString() in setOf("this.entity", "entity", "this.goalOwner", "goalOwner", "this.mob", "mob") &&
                    encCls?.extendedTypes?.any { "Goal" in it.nameAsString || "EntityAI" in it.nameAsString || "PathNavigat" in it.nameAsString || "NodeProcessor" in it.nameAsString } == true
                val matchesProjectEntitySimple = a0Type != null && projectEntityFqns.any { it.substringAfterLast('.') == a0Type.substringBefore('<').substringAfterLast('.') }
                if (a0BoundEntity || isGoalOrNavEntityField || matchesProjectEntitySimple) {
                    oce.replace(StaticJavaParser.parseExpression("($a0).getPosition()"))
                    changed = true
                }
            } else if (oce.type.nameAsString in setOf("ClippingHelper", "Frustum") && oce.arguments.isEmpty() && !oce.anonymousClassBody.isPresent && env.modelCompatPkg.isNotEmpty()) {
                oce.replace(StaticJavaParser.parseExpression("${env.modelCompatPkg}.ModporterLegacyModels.createClippingHelper()"))
                changed = true
            } else if (!oce.anonymousClassBody.isPresent &&
                (oce.type.nameAsString in projectEntityFqns.map { it.substringAfterLast('.') } ||
                    (oce.type.nameAsString.startsWith("Entity") && oce.type.nameAsString != "EntityType"))
            ) {
                val encCls = oce.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                for (i in 0 until oce.arguments.size) {
                    val arg = oce.getArgument(i)
                    val rType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, arg)
                    val rSimple = rType?.substringBefore('<')?.substringAfterLast('.')
                    if (rSimple in setOf("IWorld", "IWorldReader", "ISeedReader", "IServerWorld")) {
                        oce.setArgument(i, StaticJavaParser.parseExpression("(($arg) instanceof net.minecraft.world.World ? (net.minecraft.world.World) ($arg) : null)"))
                        changed = true
                    }
                }
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.findCompilationUnit().isEmpty) continue
            val scName = mc.scope.map { it.toString().substringAfterLast('.') }.orElse("")
            if (scName == "BlockPos" && mc.nameAsString == "getAllInBox" &&
                mc.parentNode.orElse(null) !is com.github.javaparser.ast.expr.MethodReferenceExpr
            ) {
                val p = mc.parentNode.orElse(null)
                val needsIterable = when (p) {
                    is com.github.javaparser.ast.body.VariableDeclarator -> "Iterable" in p.typeAsString && "Stream" !in p.typeAsString
                    is com.github.javaparser.ast.stmt.ReturnStmt -> {
                        val mRet = mc.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.typeAsString.orEmpty()
                        "Iterable" in mRet && "Stream" !in mRet
                    }
                    is com.github.javaparser.ast.expr.AssignExpr -> if (p.value === mc) {
                        val tType = runCatching { p.target.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, p.target).orEmpty()
                        "Iterable" in tType && "Stream" !in tType
                    } else false
                    else -> false
                }
                if (needsIterable) {
                    mc.replace(StaticJavaParser.parseExpression("((java.lang.Iterable<net.minecraft.util.math.BlockPos>) $mc::iterator)"))
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "rand") continue
            val p = fa.parentNode.orElse(null)
            if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) continue
            val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
            val sSimple = sType?.substringBefore('<')?.substringAfterLast('.')
            if (sSimple in setOf("IWorld", "IWorldReader", "ISeedReader", "IServerWorld")) {
                fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getRandom()"))
                changed = true
            }
        }
        return changed
    }

    private fun rewriteCommonApiCoreMethodCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val metadata = env.metadata
        val sdkContext = env.sdkContext
        val compatPkg = env.compatPkg
        val modelCompatPkg = env.modelCompatPkg
        val distCompatPkg = env.distCompatPkg
        val rlHelperPkg = env.rlHelperPkg
        val validNsRegex = env.validNsRegex
        val validPathRegex = env.validPathRegex
        val cuPkg = env.cuPkg
        val originalImportedBySimple = env.originalImportedBySimple
        val projectStringConstants = env.projectStringConstants
        val projectEntityFqns = env.projectEntityFqns
        val eventSubscriberGameObjectFqns = env.eventSubscriberGameObjectFqns
        val pureModBusSubscriberFqns = env.pureModBusSubscriberFqns
        val mixedBusSubscriberFqns = env.mixedBusSubscriberFqns
        val onSafeResourceLocationUsed = env.onSafeResourceLocationUsed
        val onNeedsDistCompat = env.onNeedsDistCompat
        val projectItemFqns = env.projectItemFqns
        val projectBlockFqns = env.projectBlockFqns
        val projectTileFqns = env.projectTileFqns
        val projectFieldTypeFqns = env.projectFieldTypeFqns
        var changed = false
        for (imp in cu.imports.toList()) {
            if (imp.nameAsString == "net.minecraft.util.ChatAllowedCharacters") {
                imp.setName("net.minecraft.util.SharedConstants")
                changed = true
            }
        }
        for (m in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
            if (m.nameAsString == "getColorFromItemstack" && m.parameters.size == 2) {
                m.setName("getColor")
                changed = true
            }
        }
        for (ne in cu.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).toList()) {
            if (ne.nameAsString == "ChatAllowedCharacters") {
                ne.replace(StaticJavaParser.parseExpression("net.minecraft.util.SharedConstants"))
                changed = true
            }
        }

        // EntityPlayer.sendMessage(ITextComponent) -> PlayerEntity.sendMessage(ITextComponent, Util.DUMMY_UUID)
        // Unqualified 1-arg setRegistryName("path") -> setRegistryName("modid", "path")
        // Plus common 1.12 -> 1.16 call upgrades (Style.setColor, Color/RenderSystem.color4f, Fluid.getStill, StatList, ForgeHooks.onRightClickBlock, etc.)
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scopeExpr = call.scope.orElse(null)
            val scopeStr = scopeExpr?.toString()
            if (call.nameAsString == "sendMessage" && call.arguments.size == 1) {
                val scopeType = scopeExpr?.let {
                    runCatching { it.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it)
                }
                val isPlayer = scopeType == "net.minecraft.entity.player.EntityPlayer" ||
                    scopeType == "net.minecraft.entity.player.EntityPlayerMP" ||
                    scopeType == "net.minecraft.entity.player.PlayerEntity" ||
                    scopeType == "net.minecraft.entity.player.ServerPlayerEntity" ||
                    (scopeType != null && (sdkContext?.sourceIndex?.isSubtype(scopeType, "net.minecraft.entity.player.EntityPlayer") == true ||
                        sdkContext?.targetIndex?.isSubtype(scopeType, "net.minecraft.entity.Entity") == true)) ||
                    (scopeStr != null && (scopeStr.endsWith(".player") || scopeStr == "player" || scopeStr == "playerIn" || scopeStr == "entityplayer" || scopeStr == "entityPlayer" || scopeStr.endsWith("Player") || scopeStr.endsWith("Player()")))
                val isServer = scopeType == "net.minecraft.server.MinecraftServer" ||
                    (scopeType != null && (sdkContext?.sourceIndex?.isSubtype(scopeType, "net.minecraft.server.MinecraftServer") == true ||
                        sdkContext?.targetIndex?.isSubtype(scopeType, "net.minecraft.server.MinecraftServer") == true))
                if (isPlayer || isServer) {
                    call.addArgument(StaticJavaParser.parseExpression("net.minecraft.util.Util.DUMMY_UUID"))
                    changed = true
                }
            } else if (call.nameAsString == "enableColorLogic" && call.arguments.isEmpty() &&
                scopeStr?.substringAfterLast('.') in setOf("RenderSystem", "GlStateManager")
            ) {
                call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.systems.RenderSystem.enableColorLogicOp()"))
                changed = true
            } else if (call.nameAsString == "disableColorLogic" && call.arguments.isEmpty() &&
                scopeStr?.substringAfterLast('.') in setOf("RenderSystem", "GlStateManager")
            ) {
                call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.systems.RenderSystem.disableColorLogicOp()"))
                changed = true
            } else if (call.nameAsString == "colorLogicOp" && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') in setOf("RenderSystem", "GlStateManager")
            ) {
                val opExpr = call.getArgument(0).toString()
                    .replace(Regex("""\b(?:com\.mojang\.blaze3d\.systems\.)?RenderSystem\.LogicOp\b"""), "com.mojang.blaze3d.platform.GlStateManager.LogicOp")
                    .replace(Regex("""\b(?:net\.minecraft\.client\.renderer\.)?GlStateManager\.LogicOp\b"""), "com.mojang.blaze3d.platform.GlStateManager.LogicOp")
                call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.systems.RenderSystem.logicOp($opExpr)"))
                changed = true
            } else if (call.nameAsString == "getClipboardString" && call.arguments.isEmpty() &&
                (scopeStr == null || scopeStr.substringAfterLast('.') in setOf("GuiScreen", "Screen"))
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().keyboardListener.getClipboardString()"))
                changed = true
            } else if (call.nameAsString == "setClipboardString" && call.arguments.size == 1 &&
                (scopeStr == null || scopeStr.substringAfterLast('.') in setOf("GuiScreen", "Screen"))
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().keyboardListener.setClipboardString(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "trimStringToWidth" && call.arguments.size == 3 && scopeStr != null) {
                call.setName("getLineScrollOffset")
                changed = true
            } else if (call.nameAsString == "getMapData" && call.arguments.size == 2 &&
                scopeStr != null && "FILLED_MAP" in scopeStr
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.item.FilledMapItem.getMapData(${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "getUpdatePacket" && call.arguments.size == 3 &&
                scopeStr != null && "FILLED_MAP" in scopeStr
            ) {
                call.replace(StaticJavaParser.parseExpression("((net.minecraft.item.FilledMapItem) net.minecraft.item.Items.FILLED_MAP).getUpdatePacket(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                changed = true
            } else if (call.nameAsString == "getCurrentTimeMillis" && call.arguments.isEmpty() &&
                scopeStr?.substringAfterLast('.') == "MinecraftServer"
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.util.Util.milliTime()"))
                changed = true
            } else if (call.nameAsString == "firePlayerCraftingEvent" && call.arguments.size == 3 &&
                scopeStr != null && "FMLCommonHandler" in scopeStr
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.hooks.BasicEventHooks.firePlayerCraftingEvent(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                changed = true
            } else if (call.nameAsString == "defaultRecipeGetRemainingItems" && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') == "ForgeHooks"
            ) {
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.defaultRecipeGetRemainingItems(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "loadWorld" && call.arguments.size == 1 &&
                call.getArgument(0) is com.github.javaparser.ast.expr.NullLiteralExpr
            ) {
                call.setArgument(0, StaticJavaParser.parseExpression("((net.minecraft.client.world.ClientWorld) null)"))
                changed = true
            } else if (call.nameAsString == "getColorFromItemstack" && call.arguments.size == 2) {
                call.setName("getColor")
                changed = true
            } else if (call.nameAsString == "setRegistryName" && call.arguments.size in 1..2) {
                if (call.arguments.size == 1) {
                    val arg = call.getArgument(0)
                    if (arg.isStringLiteralExpr) {
                        val literal = arg.asStringLiteralExpr().value
                        if (':' !in literal && literal.isNotBlank()) {
                            call.setArgument(0, com.github.javaparser.ast.expr.StringLiteralExpr(metadata.modId.lowercase()))
                            call.addArgument(com.github.javaparser.ast.expr.StringLiteralExpr(literal.lowercase()))
                            changed = true
                        } else if (':' in literal) {
                            val ns = literal.substringBefore(':')
                            val pth = literal.substringAfter(':')
                            if (!validNsRegex.matches(ns) || !validPathRegex.matches(pth)) {
                                call.setArgument(0, StaticJavaParser.parseExpression("$rlHelperPkg.ModporterLegacyResourceLocations.of($arg)"))
                                onSafeResourceLocationUsed()
                                changed = true
                            }
                        }
                    } else {
                        val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, arg)
                        val isStringConcat = arg is com.github.javaparser.ast.expr.BinaryExpr &&
                            arg.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS
                        if ((aType == "java.lang.String" || isStringConcat) && "ModporterLegacyResourceLocations.of" !in arg.toString()) {
                            call.setArgument(
                                0,
                                StaticJavaParser.parseExpression(
                                    "(String.valueOf($arg).contains(\":\") ? $rlHelperPkg.ModporterLegacyResourceLocations.of($arg) : $rlHelperPkg.ModporterLegacyResourceLocations.of(\"${metadata.modId.lowercase()}\", $arg))"
                                )
                            )
                            onSafeResourceLocationUsed()
                            changed = true
                        }
                    }
                } else {
                    val a0 = call.getArgument(0)
                    val a1 = call.getArgument(1)
                    val validPair = a0.isStringLiteralExpr && a1.isStringLiteralExpr &&
                        validNsRegex.matches(a0.asStringLiteralExpr().asString()) &&
                        validPathRegex.matches(a1.asStringLiteralExpr().asString())
                    if (!validPair && "ModporterLegacyResourceLocations.of" !in call.toString()) {
                        call.setArgument(0, StaticJavaParser.parseExpression("$rlHelperPkg.ModporterLegacyResourceLocations.of($a0, $a1)"))
                        call.arguments.removeAt(1)
                        onSafeResourceLocationUsed()
                        changed = true
                    }
                }
            } else if (call.nameAsString == "values" && call.arguments.isEmpty() && scopeStr != null &&
                scopeStr.substringAfterLast('.') in setOf("EnumCreatureAttribute", "CreatureAttribute")
            ) {
                call.replace(
                    StaticJavaParser.parseExpression(
                        "new net.minecraft.entity.CreatureAttribute[]{net.minecraft.entity.CreatureAttribute.UNDEFINED, net.minecraft.entity.CreatureAttribute.UNDEAD, net.minecraft.entity.CreatureAttribute.ARTHROPOD, net.minecraft.entity.CreatureAttribute.ILLAGER, net.minecraft.entity.CreatureAttribute.WATER}.clone()"
                    )
                )
                changed = true
            } else if (call.nameAsString == "name" && call.arguments.isEmpty() && scopeExpr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.entity.EnumCreatureAttribute", "net.minecraft.entity.CreatureAttribute")) {
                    call.replace(StaticJavaParser.parseExpression("String.valueOf($scopeStr)"))
                    changed = true
                }
            } else if (call.nameAsString == "setColor" && call.arguments.size == 1 &&
                ("TextFormatting" in call.getArgument(0).toString() || "getStyle()" in scopeStr.orEmpty())
            ) {
                call.setName("setFormatting")
                changed = true
            } else if (call.nameAsString == "color4f" && call.arguments.size == 3 &&
                scopeStr?.substringAfterLast('.') in setOf("GlStateManager", "RenderSystem")
            ) {
                call.addArgument("1.0F")
                changed = true
            } else if (call.nameAsString == "generateTexture" && call.arguments.isEmpty() &&
                scopeStr?.substringAfterLast('.') in setOf("GlStateManager", "RenderSystem")
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.texture.TextureUtil.generateTextureId()"))
                changed = true
            } else if (call.nameAsString in setOf("glTexParameterf", "glTexImage2D") &&
                scopeStr?.substringAfterLast('.') in setOf("GlStateManager", "RenderSystem")
            ) {
                call.setScope(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11"))
                if (call.nameAsString == "glTexImage2D" && call.arguments.size == 9 &&
                    call.getArgument(8) is com.github.javaparser.ast.expr.NullLiteralExpr
                ) {
                    call.setArgument(8, StaticJavaParser.parseExpression("(java.nio.ByteBuffer) null"))
                }
                changed = true
            } else if (call.nameAsString == "glTexImage2D" && call.arguments.size == 9 &&
                scopeStr?.substringAfterLast('.') == "GL11" &&
                call.getArgument(8) is com.github.javaparser.ast.expr.NullLiteralExpr
            ) {
                call.setArgument(8, StaticJavaParser.parseExpression("(java.nio.ByteBuffer) null"))
                changed = true
            } else if (call.nameAsString == "texGen" && call.arguments.size in 2..3 &&
                scopeStr?.substringAfterLast('.') in setOf("GlStateManager", "RenderSystem")
            ) {
                call.setScope(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager"))
                call.setName(if (call.arguments.size == 2) "texGenMode" else "texGenParam")
                changed = true
            } else if (call.nameAsString in setOf("enableTexGenCoord", "disableTexGenCoord") && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') in setOf("GlStateManager", "RenderSystem")
            ) {
                call.setScope(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager"))
                call.setName(if (call.nameAsString == "enableTexGenCoord") "enableTexGen" else "disableTexGen")
                changed = true
            } else if (call.nameAsString == "clear" && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') in setOf("GlStateManager", "RenderSystem")
            ) {
                call.addArgument(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.IS_RUNNING_ON_MAC"))
                changed = true
            } else if (call.nameAsString == "renderWorld" && call.arguments.size == 2 && scopeStr != null) {
                call.addArgument(StaticJavaParser.parseExpression("new com.mojang.blaze3d.matrix.MatrixStack()"))
                changed = true
            } else if (call.nameAsString == "isFramerateLimitBelowMax" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("($scopeStr.gameSettings.framerateLimit < 260)"))
                changed = true
            } else if ((call.nameAsString == "getStill" || call.nameAsString == "getFlowing") && call.arguments.size == 1 && scopeStr != null) {
                val fn = if (call.nameAsString == "getStill") "getStillTexture" else "getFlowingTexture"
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getAttributes().$fn(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "getObjectUseStats" && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') in setOf("StatList", "Stats")
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.stats.Stats.ITEM_USED.get(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "getBlockStats" && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') in setOf("StatList", "Stats")
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.stats.Stats.BLOCK_MINED.get(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "onRightClickBlock" && call.arguments.size == 5 &&
                scopeStr?.substringAfterLast('.') == "ForgeHooks"
            ) {
                call.arguments.removeAt(4)
                changed = true
            } else if (call.nameAsString == "fireBlockHarvesting" &&
                scopeStr?.substringAfterLast('.') == "ForgeEventFactory"
            ) {
                val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    stmt.remove()
                } else {
                    call.replace(StaticJavaParser.parseExpression("1.0F"))
                }
                changed = true
            } else if (call.nameAsString == "getDisplayName" && call.arguments.isEmpty() && scopeStr != null) {
                val p = call.parentNode.orElse(null)
                val enclosingCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val parentCall = p as? MethodCallExpr
                val tailIdent = scopeStr.substringAfterLast('.')
                val projFieldType = env.projectFieldTypeFqns[scopeStr] ?: env.projectFieldTypeFqns[tailIdent]
                val isKeyBindingScope = sType == "net.minecraft.client.settings.KeyBinding" ||
                    projFieldType == "net.minecraft.client.settings.KeyBinding" ||
                    "keybind" in scopeStr.lowercase() ||
                    cu.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java).any { f ->
                        "KeyBinding" in f.commonType.asString() && f.variables.any { it.nameAsString == tailIdent }
                    }
                if (isKeyBindingScope) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.func_238171_j_().getString()"))
                    changed = true
                } else if (p is ObjectCreationExpr && p.type.nameAsString in setOf("TextComponentString", "StringTextComponent") &&
                    p.arguments.size == 1 && p.getArgument(0) === call
                ) {
                    p.replace(
                        StaticJavaParser.parseExpression(
                            "(((Object) ($scopeStr.getDisplayName())) instanceof net.minecraft.util.text.ITextComponent ? (net.minecraft.util.text.ITextComponent) (Object) ($scopeStr.getDisplayName()) : new net.minecraft.util.text.StringTextComponent(String.valueOf($scopeStr.getDisplayName())))"
                        )
                    )
                    changed = true
                } else {
                    val parentCallExpectsString = parentCall != null && parentCall.arguments.any { it === call } && sType == "net.minecraft.item.ItemStack" && run {
                        val idx = parentCall.arguments.indexOfFirst { it === call }
                        runCatching { parentCall.resolve().getParam(idx).describeType() == "java.lang.String" }.getOrDefault(false) ||
                            parentCall.nameAsString == "clearEntry" ||
                            (parentCall.nameAsString == "setCustomName" && parentCall.scope.map { ps ->
                                val psType = runCatching { ps.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, ps)
                                psType != null && (psType in projectTileFqns || sdkContext?.sourceIndex?.isSubtype(psType, "net.minecraft.tileentity.TileEntity") == true)
                            }.orElse(false))
                    }
                    val isImmutableListStringCtx = p is com.github.javaparser.ast.expr.MethodCallExpr &&
                        p.nameAsString == "of" &&
                        p.scope.map { "ImmutableList" in it.toString() }.orElse(false) &&
                        run {
                            val listParent = p.parentNode.orElse(null)
                            val isTextComponentList = when (listParent) {
                                is com.github.javaparser.ast.body.VariableDeclarator -> "ITextComponent" in listParent.typeAsString
                                is com.github.javaparser.ast.expr.AssignExpr -> runCatching { listParent.target.calculateResolvedType().describe() }.getOrNull()?.contains("ITextComponent") == true
                                is com.github.javaparser.ast.stmt.ReturnStmt -> call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.typeAsString?.contains("ITextComponent") == true
                                else -> false
                            }
                            !isTextComponentList
                        }
                    val isStringCtx = (p is com.github.javaparser.ast.stmt.ReturnStmt &&
                        call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.typeAsString == "String") ||
                        (p is com.github.javaparser.ast.expr.BinaryExpr && p.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS) ||
                        (p is com.github.javaparser.ast.body.VariableDeclarator && p.typeAsString.substringAfterLast('.') == "String") ||
                        (p is com.github.javaparser.ast.expr.AssignExpr && p.value === call && run {
                            val tgtType = runCatching { p.target.calculateResolvedType().describe() }.getOrNull()
                                ?: p.target.let { t ->
                                    val tName = (t as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString
                                        ?: (t as? FieldAccessExpr)?.nameAsString
                                    if (tName != null) {
                                        call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.let { md ->
                                            md.parameters.firstOrNull { it.nameAsString == tName }?.typeAsString
                                                ?: md.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                                                    .firstOrNull { it.nameAsString == tName }?.typeAsString
                                        } ?: enclosingCls?.fields?.flatMap { it.variables }
                                            ?.firstOrNull { it.nameAsString == tName }?.typeAsString
                                    } else null
                                }
                            tgtType?.substringAfterLast('.') == "String"
                        }) ||
                        isImmutableListStringCtx ||
                        (p is com.github.javaparser.ast.expr.MethodCallExpr &&
                            p.arguments.indexOf(call).let { idx ->
                                idx >= 0 && enclosingCls?.methods?.any { m ->
                                    m.nameAsString == p.nameAsString && m.parameters.size == p.arguments.size &&
                                        m.getParameter(idx).typeAsString.substringAfterLast('.') == "String"
                                } == true
                            })
                    val isMcDisplayNameOwner = (sType != null && (
                        sType.startsWith("net.minecraft.") ||
                            sType.startsWith("net.minecraftforge.") ||
                            sType in projectItemFqns ||
                            sType in projectBlockFqns ||
                            sType in projectTileFqns ||
                            sType in projectEntityFqns ||
                            sType in env.projectInterfaces.keys
                        )) || (sType == null && (
                        "stack" in scopeStr.lowercase() ||
                            "item" in scopeStr.lowercase() ||
                            "player" in scopeStr.lowercase() ||
                            "entity" in scopeStr.lowercase() ||
                            "fluid" in scopeStr.lowercase() ||
                            "world" in scopeStr.lowercase() ||
                            "block" in scopeStr.lowercase() ||
                            "tile" in scopeStr.lowercase()
                        ))
                    if (parentCallExpectsString || (isStringCtx && isMcDisplayNameOwner)) {
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.getDisplayName().getString()"))
                        changed = true
                    }
                }
            } else if (call.nameAsString == "getTextureMapBlocks" && call.arguments.isEmpty() && scopeStr != null) {
                val p = call.parentNode.orElse(null)
                var innerNode: com.github.javaparser.ast.Node = call
                var parentNode = p
                while (parentNode is com.github.javaparser.ast.expr.EnclosedExpr) {
                    innerNode = parentNode
                    parentNode = parentNode.parentNode.orElse(null)
                }
                fun unwrapExpr(e: com.github.javaparser.ast.expr.Expression?): com.github.javaparser.ast.expr.Expression? {
                    var cur = e
                    while (cur is com.github.javaparser.ast.expr.EnclosedExpr) cur = cur.inner
                    return cur
                }
                if (p is MethodCallExpr && p.nameAsString == "getAtlasSprite" && p.arguments.size == 1) {
                    val arg = p.getArgument(0).toString()
                    val rl = if (arg.endsWith(".toString()")) arg.removeSuffix(".toString()") else "new net.minecraft.util.ResourceLocation($arg)"
                    p.replace(StaticJavaParser.parseExpression("$scopeStr.getAtlasSpriteGetter(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE).apply($rl)"))
                    changed = true
                } else if (modelCompatPkg.isNotEmpty() &&
                    parentNode is com.github.javaparser.ast.expr.BinaryExpr &&
                    (parentNode.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS ||
                        parentNode.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) &&
                    unwrapExpr(if (parentNode.left === innerNode) parentNode.right else parentNode.left) !is com.github.javaparser.ast.expr.NullLiteralExpr
                ) {
                    val other = if (parentNode.left === innerNode) parentNode.right else parentNode.left
                    val check = "$modelCompatPkg.ModporterLegacyModels.isBlocksTextureAtlas($other)"
                    val expr = if (parentNode.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) "(!$check)" else check
                    parentNode.replace(StaticJavaParser.parseExpression(expr))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                } else if (modelCompatPkg.isNotEmpty() &&
                    parentNode is MethodCallExpr && parentNode.nameAsString == "equals" && parentNode.arguments.size == 1 &&
                    unwrapExpr(if (parentNode.scope.orElse(null) === innerNode) parentNode.getArgument(0) else parentNode.scope.orElse(null))
                        .let { it != null && it !is com.github.javaparser.ast.expr.NullLiteralExpr }
                ) {
                    val other = if (parentNode.scope.orElse(null) === innerNode) parentNode.getArgument(0) else parentNode.scope.orElse(null)!!
                    parentNode.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.isBlocksTextureAtlas($other)"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                } else {
                    call.replace(StaticJavaParser.parseExpression("((net.minecraft.client.renderer.texture.AtlasTexture) $scopeStr.getTextureManager().getTexture(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE))"))
                    changed = true
                }
            } else if (call.nameAsString == "getUnlocalizedName" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.item.ItemStack" || "stack" in scopeStr.lowercase()) {
                    call.setName("getTranslationKey")
                    changed = true
                } else if (sType == "net.minecraftforge.fluids.Fluid" || sType == "net.minecraft.fluid.Fluid" || "fluid" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getAttributes().getTranslationKey()"))
                    changed = true
                }
            } else if ((call.nameAsString == "getStill" || call.nameAsString == "getFlowing") && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == null || "Fluid" in sType || "fluid" in scopeStr.lowercase()) {
                    val fn = if (call.nameAsString == "getStill") "getStillTexture" else "getFlowingTexture"
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getAttributes().$fn()"))
                    changed = true
                }
            } else if (call.nameAsString == "getLocalizedName" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == null || "Fluid" in sType || "fluid" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getAttributes().getDisplayName(${call.getArgument(0)}).getString()"))
                    changed = true
                }
            } else if (call.nameAsString == "getRarity" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == null || "Fluid" in sType || "fluid" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getAttributes().getRarity(${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString in setOf("getPlayer", "getEntityPlayer") && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val enclosingParams = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    ?.parameters?.joinToString(" ") { it.typeAsString } ?: ""
                if (sType in setOf("net.minecraftforge.event.entity.living.LivingDropsEvent", "net.minecraftforge.event.entity.player.PlayerDropsEvent", "net.minecraftforge.event.entity.player.SleepingLocationCheckEvent", "LivingDropsEvent", "SleepingLocationCheckEvent") ||
                    (sType == null && ("LivingDropsEvent" in enclosingParams || "PlayerDropsEvent" in enclosingParams || "SleepingLocationCheckEvent" in enclosingParams ||
                        "LivingDropsEvent" in cu.imports.toString() || "SleepingLocationCheckEvent" in cu.imports.toString()))
                ) {
                    val methodDecl = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val hasVoidEventParam = methodDecl != null && methodDecl.type.isVoidType &&
                        methodDecl.parameters.any { it.nameAsString == scopeStr }
                    if (hasVoidEventParam && methodDecl!!.body.isPresent) {
                        val guardStmt = "if (!($scopeStr.getEntityLiving() instanceof net.minecraft.entity.player.PlayerEntity)) return;"
                        val b = methodDecl.body.get()
                        if (guardStmt !in b.toString()) {
                            b.statements.add(0, StaticJavaParser.parseStatement(guardStmt))
                        }
                        call.replace(StaticJavaParser.parseExpression("((net.minecraft.entity.player.PlayerEntity) $scopeStr.getEntityLiving())"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("($scopeStr.getEntityLiving() instanceof net.minecraft.entity.player.PlayerEntity ? (net.minecraft.entity.player.PlayerEntity) $scopeStr.getEntityLiving() : null)"))
                    }
                    changed = true
                } else if (sType == "net.minecraftforge.client.event.DrawHighlightEvent" || "HighlightEvent" in sType.orEmpty() ||
                    (sType == null && ("DrawBlockHighlightEvent" in cu.imports.toString() || "DrawHighlightEvent" in cu.imports.toString()))
                ) {
                    call.replace(StaticJavaParser.parseExpression("$distCompatPkg.ModporterLegacyDistCompat.getClientPlayer()"))
                    onNeedsDistCompat()
                    changed = true
                } else if (call.nameAsString == "getEntityPlayer" &&
                    (sType == null || "Event" in sType || "evt" in scopeStr.lowercase() || "event" in scopeStr.lowercase())
                ) {
                    call.setName("getPlayer")
                    changed = true
                }
            } else if (call.nameAsString == "getDrops" && call.arguments.isEmpty() && scopeStr != null) {
                val p = call.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
                if (p != null && "List<" in p.typeAsString && "new java.util.ArrayList" !in p.toString()) {
                    call.replace(StaticJavaParser.parseExpression("new java.util.ArrayList<>($scopeStr.getDrops())"))
                    changed = true
                }
            } else if (call.nameAsString == "getBlockPos" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.util.math.RayTraceResult" || sType == "net.minecraft.util.math.MovingObjectPosition") {
                    call.replace(StaticJavaParser.parseExpression("((net.minecraft.util.math.BlockRayTraceResult) $scopeStr).getPos()"))
                    changed = true
                }
            } else if (call.nameAsString == "getDimension" && call.arguments.isEmpty() && scopeStr?.endsWith(".provider") == true) {
                val worldExpr = scopeStr.removeSuffix(".provider")
                if (worldExpr != "this" && worldExpr != "super") {
                    env.onNeedsWorldCompat()
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.dimensionId($worldExpr.getDimensionKey())"))
                    changed = true
                }
            } else if (call.nameAsString == "setRecordPlayingMessage" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.setOverlayMessage(new net.minecraft.util.text.StringTextComponent(${call.getArgument(0)}), true)"))
                changed = true
            } else if (call.nameAsString == "create" && call.arguments.size == 1 && scopeStr != null &&
                (scopeStr == "PropertyDirection" || scopeStr == "DirectionProperty" ||
                    scopeStr.endsWith(".PropertyDirection") || scopeStr.endsWith(".DirectionProperty"))
            ) {
                call.addArgument(StaticJavaParser.parseExpression("net.minecraft.util.Direction.values()"))
                changed = true
            } else if ((call.nameAsString == "register" || call.nameAsString == "unregister") && call.arguments.size == 1 && scopeStr != null &&
                ("EVENT_BUS" in scopeStr || "EventBus" in scopeStr) &&
                (eventSubscriberGameObjectFqns.isNotEmpty() || pureModBusSubscriberFqns.isNotEmpty() || mixedBusSubscriberFqns.isNotEmpty())
            ) {
                val arg = call.getArgument(0)
                if ("modporterAsEventListener" !in arg.toString() && "modporterRegisterSplitEventBuses" !in arg.toString()) {
                    val argStr = arg.toString()
                    val argFqn = when (arg) {
                        is com.github.javaparser.ast.expr.ThisExpr ->
                            arg.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                                .map { c -> c.fullyQualifiedName.orElse(if (cuPkg.isEmpty()) c.nameAsString else "$cuPkg.${c.nameAsString}") }
                                .orElse(null)
                        is com.github.javaparser.ast.expr.ObjectCreationExpr ->
                            Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, arg.type)
                        is com.github.javaparser.ast.expr.ClassExpr ->
                            Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, arg.type)
                        else -> runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, arg)
                            ?: projectFieldTypeFqns[argStr]
                            ?: projectFieldTypeFqns[argStr.substringAfter('.')]
                            ?: projectFieldTypeFqns[argStr.split('.').takeLast(2).joinToString(".")]
                            ?: if ('.' !in argStr) {
                                arg.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                                    .map { c -> projectFieldTypeFqns["${c.nameAsString}.$argStr"] }
                                    .orElse(null)
                            } else null
                    }
                    fun matchesSubscriberSet(fqn: String, set: Set<String>): Boolean =
                        fqn in set || set.any { sub ->
                            val simple = sub.substringAfterLast('.')
                            fqn == simple ||
                                (fqn.endsWith(".$simple") && sub.startsWith(fqn.substringBeforeLast('.') + "."))
                        }
                    val isMixedBus = argFqn != null && matchesSubscriberSet(argFqn, mixedBusSubscriberFqns)
                    val isPureModBus = argFqn != null && matchesSubscriberSet(argFqn, pureModBusSubscriberFqns)
                    if (isMixedBus && "EVENT_BUS" in scopeStr && arg !is com.github.javaparser.ast.expr.ClassExpr) {
                        val recv = if (arg is com.github.javaparser.ast.expr.ThisExpr) "this" else "($argStr)"
                        val methodName = if (call.nameAsString == "register") {
                            "modporterRegisterSplitEventBuses"
                        } else {
                            "modporterUnregisterSplitEventBuses"
                        }
                        call.replace(StaticJavaParser.parseExpression("$recv.$methodName()"))
                        changed = true
                    } else if (call.nameAsString == "register" && isPureModBus && "EVENT_BUS" in scopeStr) {
                        val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val encStmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                        val isModCls = encCls?.annotations?.any { it.nameAsString == "Mod" || it.nameAsString.endsWith(".Mod") } == true
                        val paramNames = encMethod?.parameters?.mapTo(HashSet()) { it.nameAsString }.orEmpty()
                        val refsParam = arg.findAll(NameExpr::class.java).any { it.nameAsString in paramNames }
                        val ctor = if (isModCls && encMethod != null && encStmt != null && encStmt.expression === call && !refsParam) {
                            encCls!!.constructors.firstOrNull { it.parameters.isEmpty() } ?: encCls.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                        } else null
                        if (ctor != null) {
                            val regStmtText = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().register($argStr);"
                            if (ctor.body.statements.none { it.toString() == regStmtText }) {
                                ctor.body.addStatement(StaticJavaParser.parseStatement(regStmtText))
                            }
                            encStmt!!.remove()
                            changed = true
                        } else {
                            call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().register($argStr)"))
                            changed = true
                        }
                    } else if (call.nameAsString == "register" && arg !is com.github.javaparser.ast.expr.ClassExpr && argFqn != null && argFqn in eventSubscriberGameObjectFqns) {
                        val repl = if (arg is com.github.javaparser.ast.expr.ThisExpr) {
                            "this.modporterAsEventListener()"
                        } else {
                            "(($argStr) != null ? ($argStr).modporterAsEventListener() : new Object())"
                        }
                        call.setArgument(0, StaticJavaParser.parseExpression(repl))
                        changed = true
                    } else if (call.nameAsString == "register" && argFqn != null) {
                        fun inSubtypeSet(subFqn: String, set: Set<String>): Boolean {
                            if (subFqn in set) return true
                            val simple = subFqn.substringAfterLast('.')
                            return set.any { entry ->
                                (entry == simple || entry.endsWith(".$simple")) &&
                                    subFqn.startsWith(entry.substringBeforeLast('.', ""))
                            }
                        }
                        val normArgFqn = when (argFqn) {
                            "Item", "ItemBlock", "BlockItem", "net.minecraft.item.ItemBlock", "net.minecraft.item.BlockItem" -> "net.minecraft.item.Item"
                            "Block", "BlockContainer", "ContainerBlock" -> "net.minecraft.block.Block"
                            "TileEntity" -> "net.minecraft.tileentity.TileEntity"
                            "Entity" -> "net.minecraft.entity.Entity"
                            "Object" -> "java.lang.Object"
                            else -> argFqn
                        }
                        val matchingSubs = eventSubscriberGameObjectFqns.filter { sub ->
                            normArgFqn == "java.lang.Object" ||
                                sdkContext?.sourceIndex?.isSubtype(sub, normArgFqn) == true ||
                                (normArgFqn == "net.minecraft.item.Item" && inSubtypeSet(sub, projectItemFqns)) ||
                                (normArgFqn == "net.minecraft.block.Block" && inSubtypeSet(sub, projectBlockFqns)) ||
                                (normArgFqn == "net.minecraft.tileentity.TileEntity" && inSubtypeSet(sub, projectTileFqns)) ||
                                (normArgFqn == "net.minecraft.entity.Entity" && inSubtypeSet(sub, projectEntityFqns))
                        }
                        if (matchingSubs.isNotEmpty()) {
                            val topCls = cu.types.firstOrNull { it is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration && !it.isInterface } as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
                            if (topCls != null) {
                                if (topCls.methods.none { it.nameAsString == "modporterUnwrapEventListener" && it.parameters.size == 1 }) {
                                    val checks = matchingSubs.joinToString("\n        ") { sub ->
                                        "if (modporterTarget instanceof $sub) return (($sub) modporterTarget).modporterAsEventListener();"
                                    }
                                    val unwrapDecl = StaticJavaParser.parseBodyDeclaration(
                                        """
                                        private static Object modporterUnwrapEventListener(Object modporterTarget) {
                                            if (modporterTarget == null) return new Object();
                                            $checks
                                            return modporterTarget;
                                        }
                                        """.trimIndent()
                                    )
                                    topCls.members.add(unwrapDecl)
                                }
                                call.setArgument(0, StaticJavaParser.parseExpression("${topCls.nameAsString}.modporterUnwrapEventListener($argStr)"))
                                changed = true
                            }
                        }
                    }
                }
            } else if (call.nameAsString == "register" && call.arguments.size == 3 && scopeStr != null && "mesher" in scopeStr.lowercase()) {
                call.arguments.removeAt(1)
                changed = true
            } else if (call.nameAsString == "newResult" && call.arguments.size == 2 && scopeStr?.substringAfterLast('.') == "ActionResult") {
                call.replace(StaticJavaParser.parseExpression("new net.minecraft.util.ActionResult<>(${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "hasCapability" && call.arguments.size in setOf(1, 2) && scopeStr != null) {
                val a0 = call.getArgument(0)
                val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a0)
                    ?: ""
                val a0Str = a0.toString()
                val isDirectionArg = call.arguments.size == 1 && (
                    a0Type.substringAfterLast('.') in setOf("Direction", "EnumFacing") ||
                        a0Str in setOf("facing", "side", "dir", "direction") ||
                        a0Str.substringBefore('.').substringAfterLast('.') in setOf("Direction", "EnumFacing") ||
                        call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                            ?.parameters?.firstOrNull { it.nameAsString == a0Str }?.typeAsString?.substringAfterLast('.') in setOf("Direction", "EnumFacing")
                    )
                if (!isDirectionArg) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getCapability(${call.arguments.joinToString(", ")}).isPresent()"))
                    changed = true
                }
            } else if (call.nameAsString == "getCapability" && call.arguments.size in setOf(1, 2) && scopeStr != null && scopeStr != "super") {
                val p = call.parentNode.orElse(null)
                val alreadyLazy = p is MethodCallExpr && p.scope.orElse(null) === call &&
                    p.nameAsString in setOf("isPresent", "orElse", "orElseThrow", "ifPresent", "map", "cast", "resolve")
                val enclosingName = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.nameAsString
                val isStaticTypeScope = scopeExpr is NameExpr &&
                    scopeExpr.nameAsString.firstOrNull()?.isUpperCase() == true &&
                    scopeExpr.nameAsString.any { it.isLowerCase() }
                val a0 = call.getArgument(0)
                val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a0)
                    ?: ""
                val a0Str = a0.toString()
                val isWorldOrEntityArg = call.arguments.size == 1 &&
                    a0Type.substringAfterLast('.') in setOf("World", "IWorld", "ServerWorld", "ClientWorld", "Chunk", "Entity", "TileEntity", "ItemStack")
                val isDirectionArg = call.arguments.size == 1 && (
                    a0Type.substringAfterLast('.') in setOf("Direction", "EnumFacing") ||
                        a0Str in setOf("facing", "side", "dir", "direction") ||
                        a0Str.substringBefore('.').substringAfterLast('.') in setOf("Direction", "EnumFacing") ||
                        call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                            ?.parameters?.firstOrNull { it.nameAsString == a0Str }?.typeAsString?.substringAfterLast('.') in setOf("Direction", "EnumFacing")
                    )
                if (!alreadyLazy && enclosingName != "getCapability" && !isStaticTypeScope && !isWorldOrEntityArg && !isDirectionArg) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getCapability(${call.arguments.joinToString(", ")}).orElse(null)"))
                    changed = true
                }
            } else if (call.nameAsString == "hasNoTags" && call.arguments.isEmpty() && scopeStr != null) {
                call.setName("isEmpty")
                changed = true
            } else if (call.nameAsString == "canRenderInLayer" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderTypeLookup.canRenderInLayer(${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "setTranslation" && call.arguments.size == 3 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.client.renderer.BufferBuilder" || sType == "net.minecraft.client.renderer.WorldRenderer" || scopeStr in setOf("wr", "buffer", "worldrenderer", "builder")) {
                    call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) {
                            stmt.remove()
                            changed = true
                        }
                    }
                }
            } else if (call.nameAsString == "renderItem" && call.arguments.size == 2 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == "net.minecraft.client.renderer.ItemRenderer" ||
                    sType == "net.minecraft.client.renderer.RenderItem" ||
                    "itemrenderer" in scopeStr.lowercase() ||
                    "renderitem" in scopeStr.lowercase()
                ) {
                    val arg1 = call.getArgument(1)
                    val isTransformType = "TransformType" in arg1.toString() ||
                        runCatching { arg1.calculateResolvedType().describe() }.getOrNull()?.endsWith("TransformType") == true
                    val rep = if (isTransformType) {
                        "$scopeStr.renderItem(${call.getArgument(0)}, $arg1, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, new com.mojang.blaze3d.matrix.MatrixStack(), net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource())"
                    } else {
                        "$scopeStr.renderItem(${call.getArgument(0)}, net.minecraft.client.renderer.model.ItemCameraTransforms.TransformType.NONE, false, new com.mojang.blaze3d.matrix.MatrixStack(), net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource(), 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, $arg1)"
                    }
                    call.replace(StaticJavaParser.parseExpression(rep))
                    changed = true
                }
            } else if (call.nameAsString == "setBlockToAir" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.removeBlock(${call.getArgument(0)}, false)"))
                changed = true
            } else if (call.nameAsString == "getBlockSnapshot" && call.arguments.size == 2 && scopeStr?.substringAfterLast('.') == "BlockSnapshot") {
                val w = call.getArgument(0)
                val pos = call.getArgument(1)
                call.replace(StaticJavaParser.parseExpression("net.minecraftforge.common.util.BlockSnapshot.create(($w).getDimensionKey(), $w, $pos)"))
                changed = true
            } else if (call.nameAsString == "onPlayerBlockPlace" && call.arguments.size == 4 && scopeStr?.substringAfterLast('.') == "ForgeEventFactory") {
                val p = call.parentNode.orElse(null)
                val placeExpr = "net.minecraftforge.event.ForgeEventFactory.onBlockPlace(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"
                if (p is MethodCallExpr && p.nameAsString == "isCanceled" && p.arguments.isEmpty()) {
                    p.replace(StaticJavaParser.parseExpression(placeExpr))
                } else {
                    call.replace(StaticJavaParser.parseExpression(placeExpr))
                }
                changed = true
            } else if (call.nameAsString == "getEnchantPower" && call.arguments.size == 2 && scopeStr?.substringAfterLast('.') == "ForgeHooks") {
                val w = call.getArgument(0)
                val pos = call.getArgument(1)
                call.replace(StaticJavaParser.parseExpression("($w).getBlockState($pos).getEnchantPowerBonus($w, $pos)"))
                changed = true
            } else if (call.nameAsString == "getWorldName" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("(($scopeStr instanceof net.minecraft.world.storage.IServerWorldInfo) ? ((net.minecraft.world.storage.IServerWorldInfo) $scopeStr).getWorldName() : \"\")"))
                changed = true
            } else if (call.nameAsString == "playSound" && call.arguments.size == 1 && call.scope.isPresent) {
                call.setName("play")
                changed = true
            } else if (call.nameAsString == "isBlockIndirectlyGettingPowered" && call.arguments.size == 1 && scopeStr != null) {
                call.setName("getRedstonePowerFromNeighbors")
                changed = true
            } else if (call.nameAsString == "applyBonemeal" && call.arguments.size == 5) {
                call.arguments.removeAt(4)
                changed = true
            } else if (call.nameAsString == "updateGameprofile" && call.arguments.size == 1) {
                call.setName("updateGameProfile")
                changed = true
            } else if (call.nameAsString == "getElementCount" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.client.renderer.vertex.VertexFormat" || "format" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getElements().size()"))
                    changed = true
                }
            } else if (call.nameAsString == "getElement" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.client.renderer.vertex.VertexFormat" || "format" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getElements().get(${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "contains" && call.arguments.size == 2 && scopeStr?.substringAfterLast('.') == "ArrayUtils") {
                val arg0 = call.getArgument(0)
                val a0Str = arg0.toString()
                val a0Type = runCatching { arg0.calculateResolvedType().describe() }.getOrNull()
                if (a0Str.endsWith("getCreativeTabs()") || a0Type?.startsWith("java.util.Collection") == true) {
                    call.replace(StaticJavaParser.parseExpression("($a0Str).contains(${call.getArgument(1)})"))
                    changed = true
                }
            } else if (call.nameAsString == "getKey" && call.arguments.size == 1 && scopeStr?.substringAfterLast('.') == "TileEntity") {
                val arg0 = call.getArgument(0)
                if (arg0 is MethodCallExpr && arg0.nameAsString == "getClass" && arg0.arguments.isEmpty() && arg0.scope.isPresent) {
                    call.replace(StaticJavaParser.parseExpression("((${arg0.scope.get()}).getType().getRegistryName())"))
                    changed = true
                }
            } else if (call.nameAsString == "setTag" && call.arguments.size == 2 && scopeExpr != null) {
                val pStmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                val notExprLambda = pStmt != null && pStmt.parentNode.orElse(null) !is com.github.javaparser.ast.expr.LambdaExpr
                if (notExprLambda) {
                    call.setName("put")
                    changed = true
                }
            } else if (call.nameAsString == "registerSprite" && call.arguments.size == 1 &&
                scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getMap" && scopeExpr.arguments.isEmpty() && scopeExpr.scope.isPresent
            ) {
                call.replace(StaticJavaParser.parseExpression("${scopeExpr.scope.get()}.addSprite($modelCompatPkg.ModporterLegacyModels.normalizeSpriteLocation(${call.getArgument(0)}))"))
                changed = true
            } else if (call.nameAsString == "getMapColor" && call.arguments.size == 2 && scopeStr != null) {
                call.setName("getMaterialColor")
                changed = true
            } else if (call.nameAsString == "getChunkFromBlockCoords" && call.arguments.size == 1 && scopeStr != null) {
                call.setName("getChunkAt")
                changed = true
            } else if (call.nameAsString == "notifyNeighborsOfStateChange" && call.arguments.size == 3 && scopeStr != null) {
                call.arguments.removeAt(2)
                changed = true
            } else if (call.nameAsString == "getLoadedChunk" && call.arguments.size == 2 && scopeStr != null) {
                call.setName("getChunk")
                call.addArgument("false")
                changed = true
            } else if (call.nameAsString == "getBoolean" && call.arguments.size == 1 &&
                scopeStr != null && ("getGameRules()" in scopeStr || "rules" in scopeStr.lowercase())
            ) {
                if (call.getArgument(0).isStringLiteralExpr) {
                    val ruleField = when (call.getArgument(0).asStringLiteralExpr().value) {
                        "doMobLoot" -> "DO_MOB_LOOT"
                        "keepInventory" -> "KEEP_INVENTORY"
                        "mobGriefing" -> "MOB_GRIEFING"
                        "doTileDrops" -> "DO_TILE_DROPS"
                        "doDaylightCycle" -> "DO_DAYLIGHT_CYCLE"
                        "doFireTick" -> "DO_FIRE_TICK"
                        "naturalRegeneration" -> "NATURAL_REGENERATION"
                        "commandBlockOutput" -> "COMMAND_BLOCK_OUTPUT"
                        else -> null
                    }
                    if (ruleField != null) {
                        call.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.world.GameRules.$ruleField"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getLegacyGameRuleBoolean($scopeStr, ${call.getArgument(0)})"))
                    }
                } else {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getLegacyGameRuleBoolean($scopeStr, ${call.getArgument(0)})"))
                }
                changed = true
            } else if (call.nameAsString == "hasRule" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.hasLegacyGameRule($scopeStr, ${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "addGameRule" && call.arguments.size >= 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.addLegacyGameRule($scopeStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "getGameRules" && call.arguments.isEmpty() && scopeStr != null) {
                val enclosing = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                if (enclosing?.parameters?.any { "WorldEvent" in it.typeAsString } == true) {
                    call.replace(StaticJavaParser.parseExpression("(($scopeStr instanceof net.minecraft.world.World) ? ((net.minecraft.world.World) $scopeStr).getGameRules() : new net.minecraft.world.GameRules())"))
                    changed = true
                }
            } else if (call.nameAsString == "scheduleUpdate" && call.arguments.size == 3 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getPendingBlockTicks().scheduleTick(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                changed = true
            } else if (call.nameAsString == "isUltrawarm" && call.arguments.isEmpty() && scopeStr != null) {
                // ignore if already migrated
            } else if (call.nameAsString == "doesWaterVaporize" && call.arguments.isEmpty() && scopeStr?.endsWith(".provider") == true) {
                val wExpr = scopeStr.removeSuffix(".provider")
                call.replace(StaticJavaParser.parseExpression("$wExpr.getDimensionType().isUltrawarm()"))
                changed = true
            } else if (call.nameAsString == "isNether" && call.arguments.isEmpty() && scopeStr?.endsWith(".provider") == true) {
                val wExpr = scopeStr.removeSuffix(".provider")
                call.replace(StaticJavaParser.parseExpression("($wExpr.getDimensionKey() == net.minecraft.world.World.THE_NETHER)"))
                changed = true
            } else if (call.nameAsString == "getWorldType" && call.arguments.isEmpty() && scopeStr != null) {
                if (scopeStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getWorldType($scopeExpr)"))
                    changed = true
                }
            } else if (call.nameAsString == "getFormat" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == "net.minecraft.client.renderer.model.BakedQuad" || "quad" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.vertex.DefaultVertexFormats.BLOCK"))
                    changed = true
                }
            } else if (call.nameAsString == "componentToJson" && call.arguments.size == 1 && scopeStr?.endsWith("Serializer") == true) {
                call.setName("toJson")
                changed = true
            } else if (call.nameAsString == "jsonToComponent" && call.arguments.size == 1 && scopeStr?.endsWith("Serializer") == true) {
                call.setName("getComponentFromJson")
                changed = true
            } else if (call.nameAsString == "isNotColliding" && call.arguments.isEmpty() && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.addArgument("$scopeStr.world")
                changed = true
            } else if (call.nameAsString == "withProperty" && call.arguments.size == 2 && scopeStr != null &&
                ("State" in scopeStr || "state" in scopeStr || "getStateFromMeta" in scopeStr || "getDefaultState" in scopeStr || "getBlockState" in scopeStr)
            ) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val mcStateTypes = setOf("net.minecraft.block.state.IBlockState", "net.minecraft.block.BlockState")
                val customStateImported = cu.imports.any { imp ->
                    !imp.isStatic && !imp.isAsterisk && !imp.nameAsString.startsWith("net.minecraft.") &&
                        sdkContext?.targetIndex?.declaredMethods(imp.nameAsString)?.any { it.name == "withProperty" } == true
                }
                if ((sType == null || sType in mcStateTypes) && !customStateImported) {
                    call.setName("with")
                    changed = true
                }
            } else if (call.nameAsString in setOf("getInteger", "setBoolean", "setInteger", "setString", "setFloat", "setDouble", "setLong", "setByte", "setShort", "getCompoundTag", "hasKey", "removeTag") && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.nbt.NBTTagCompound", "net.minecraft.nbt.CompoundNBT") ||
                    (sType == null && ("tag" in scopeStr.lowercase() || "nbt" in scopeStr.lowercase()))
                ) {
                    val mapped = when (call.nameAsString) {
                        "getInteger" -> if (call.arguments.size == 1) "getInt" else null
                        "setBoolean" -> if (call.arguments.size == 2) "putBoolean" else null
                        "setInteger" -> if (call.arguments.size == 2) "putInt" else null
                        "setString" -> if (call.arguments.size == 2) "putString" else null
                        "setFloat" -> if (call.arguments.size == 2) "putFloat" else null
                        "setDouble" -> if (call.arguments.size == 2) "putDouble" else null
                        "setLong" -> if (call.arguments.size == 2) "putLong" else null
                        "setByte" -> if (call.arguments.size == 2) "putByte" else null
                        "setShort" -> if (call.arguments.size == 2) "putShort" else null
                        "getCompoundTag" -> if (call.arguments.size == 1) "getCompound" else null
                        "hasKey" -> if (call.arguments.size in 1..2) "contains" else null
                        "removeTag" -> if (call.arguments.size == 1) "remove" else null
                        else -> null
                    }
                    if (mapped != null) {
                        call.setName(mapped)
                        changed = true
                    }
                }
            } else if (call.nameAsString == "getMapFileFromName" && call.arguments.size == 1 && scopeStr?.endsWith(".getSaveHandler()") == true) {
                call.replace(StaticJavaParser.parseExpression("new java.io.File(net.minecraftforge.fml.loading.FMLPaths.GAMEDIR.get().toFile(), \"data/\" + (${call.getArgument(0)}) + \".dat\")"))
                changed = true
            } else if (call.nameAsString == "getUniqueDataId" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getUniqueDataId($scopeStr, ${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "loadData" && call.arguments.size == 2 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val isMapStorage = "MapStorage" in sType || "getMapStorage" in scopeStr || "getPerWorldStorage" in scopeStr ||
                    "storage" == scopeStr.substringAfterLast('.').lowercase() ||
                    encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        ?.any { it.nameAsString == scopeStr && "MapStorage" in it.typeAsString } == true
                if (!isMapStorage) {
                    call.replace(StaticJavaParser.parseExpression("($scopeStr instanceof net.minecraft.world.server.ServerWorld ? ((net.minecraft.world.server.ServerWorld) $scopeStr).getSavedData().get(() -> null, ${call.getArgument(1)}) : null)"))
                    changed = true
                }
            } else if (call.nameAsString == "setData" && call.arguments.size == 2 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val isMapStorage = "MapStorage" in sType || "getMapStorage" in scopeStr || "getPerWorldStorage" in scopeStr ||
                    "storage" == scopeStr.substringAfterLast('.').lowercase() ||
                    encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        ?.any { it.nameAsString == scopeStr && "MapStorage" in it.typeAsString } == true
                val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (!isMapStorage && stmt != null && stmt.expression === call) {
                    stmt.replace(StaticJavaParser.parseStatement("if ($scopeStr instanceof net.minecraft.world.server.ServerWorld) ((net.minecraft.world.server.ServerWorld) $scopeStr).getSavedData().set(${call.getArgument(1)});"))
                    changed = true
                }
            } else if (call.nameAsString == "addStat" && call.arguments.size == 2 && scopeStr != null) {
                val a0Type = runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull()
                if (a0Type == null || ("ResourceLocation" !in a0Type && "Stat<" !in a0Type)) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.addStat($scopeStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
            } else if (call.nameAsString == "add" && call.arguments.size in 1..2 && scopeStr != null && scopeStr.endsWith(".getToolTip()")) {
                val strIdx = call.arguments.size - 1
                val arg = call.getArgument(strIdx)
                if ("TextComponent" !in arg.toString()) {
                    call.setArgument(strIdx, StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($arg)"))
                    changed = true
                }
            } else if (call.nameAsString == "create" && call.arguments.size == 2 && scopeStr?.substringAfterLast('.') == "TileEntity") {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.createTileEntity(${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "isBadEffect" && call.arguments.isEmpty() && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.replace(StaticJavaParser.parseExpression("(($scopeStr).getEffectType() == net.minecraft.potion.EffectType.HARMFUL)"))
                changed = true
            } else if (call.nameAsString == "setModelAttributes" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(
                    StaticJavaParser.parseExpression(
                        "((net.minecraft.client.renderer.entity.model.EntityModel) (${call.getArgument(0)})).copyModelAttributesTo((net.minecraft.client.renderer.entity.model.EntityModel) ($scopeStr))"
                    )
                )
                changed = true
            } else if (call.nameAsString == "render" && call.arguments.size == 7 && scopeStr != null && scopeStr !in setOf("this", "super") &&
                "geo" !in scopeStr.lowercase() && "entityRenderer" !in scopeStr &&
                "model" !in call.getArgument(0).toString().lowercase()
            ) {
                val args1to6 = (1..6).map { call.getArgument(it) }
                val looksNumeric = args1to6.none { a ->
                    val s = a.toString().lowercase()
                    "stack" in s || "buffer" in s || "slot" in s || "matrix" in s || "renderer" in s || "model" in s
                }
                if (looksNumeric) {
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$modelCompatPkg.ModporterLegacyModels.renderLegacyEntityModel($scopeStr, ${call.arguments.joinToString(", ")})"
                        )
                    )
                    changed = true
                }
            } else if (call.nameAsString in setOf("hasOverlay", "hasColor", "getColor", "setColor", "removeColor") && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val varType = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.let { m ->
                    m.parameters.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString
                        ?: m.body.orElse(null)?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                            ?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString
                }
                val isArmorItem = sType in setOf("net.minecraft.item.ItemArmor", "net.minecraft.item.ArmorItem") ||
                    varType?.substringAfterLast('.') in setOf("ItemArmor", "ArmorItem")
                if (isArmorItem) {
                    when (call.nameAsString) {
                        "hasOverlay" -> if (call.arguments.size == 1) {
                            call.replace(StaticJavaParser.parseExpression("(($scopeStr) instanceof net.minecraft.item.IDyeableArmorItem)"))
                            changed = true
                        }
                        "hasColor" -> if (call.arguments.size == 1) {
                            call.replace(StaticJavaParser.parseExpression("((($scopeStr) instanceof net.minecraft.item.IDyeableArmorItem) && ((net.minecraft.item.IDyeableArmorItem) ($scopeStr)).hasColor(${call.getArgument(0)}))"))
                            changed = true
                        }
                        "getColor" -> if (call.arguments.size == 1) {
                            call.replace(StaticJavaParser.parseExpression("((($scopeStr) instanceof net.minecraft.item.IDyeableArmorItem) ? ((net.minecraft.item.IDyeableArmorItem) ($scopeStr)).getColor(${call.getArgument(0)}) : -1)"))
                            changed = true
                        }
                        "setColor" -> if (call.arguments.size == 2) {
                            call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { stmt ->
                                if (stmt.expression === call) {
                                    stmt.replace(StaticJavaParser.parseStatement("if (($scopeStr) instanceof net.minecraft.item.IDyeableArmorItem) ((net.minecraft.item.IDyeableArmorItem) ($scopeStr)).setColor(${call.getArgument(0)}, ${call.getArgument(1)});"))
                                    changed = true
                                }
                            }
                        }
                        "removeColor" -> if (call.arguments.size == 1) {
                            call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { stmt ->
                                if (stmt.expression === call) {
                                    stmt.replace(StaticJavaParser.parseStatement("if (($scopeStr) instanceof net.minecraft.item.IDyeableArmorItem) ((net.minecraft.item.IDyeableArmorItem) ($scopeStr)).removeColor(${call.getArgument(0)});"))
                                    changed = true
                                }
                            }
                        }
                    }
                }
            } else if (call.nameAsString == "getTooltip" && call.arguments.size == 2 && scopeStr != null) {
                val p = call.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
                if (p != null && ("List<String>" in p.typeAsString || "List<java.lang.String>" in p.typeAsString)) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getTooltip(${call.getArgument(0)}, ${call.getArgument(1)}).stream().map(net.minecraft.util.text.ITextComponent::getString).collect(java.util.stream.Collectors.toList())"))
                    changed = true
                }
            } else if (call.nameAsString == "spawnEffectParticle" && call.arguments.size == 7 && scopeStr != null) {
                val a0 = call.getArgument(0)
                val pExpr = if (a0 is MethodCallExpr && a0.nameAsString == "getParticleID" && a0.scope.isPresent) {
                    a0.scope.get().toString()
                } else a0.toString()
                val rest = (1..6).joinToString(", ") { call.getArgument(it).toString() }
                call.replace(StaticJavaParser.parseExpression("$scopeStr.addParticle($pExpr, $rest)"))
                changed = true
            } else if (call.nameAsString == "setRBGColorF" && call.arguments.size == 3 && scopeStr != null) {
                call.setName("setColor")
                changed = true
            } else if (call.nameAsString == "getAtlasSprite" && call.arguments.size == 1 && scopeStr != null) {
                val arg = call.getArgument(0)
                val rl = if (arg.toString().endsWith(".toString()")) arg.toString().removeSuffix(".toString()") else "new net.minecraft.util.ResourceLocation($arg)"
                if (scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getTextureMapBlocks" && scopeExpr.arguments.isEmpty() && scopeExpr.scope.isPresent) {
                    call.replace(StaticJavaParser.parseExpression("${scopeExpr.scope.get()}.getAtlasSpriteGetter(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE).apply($rl)"))
                } else {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getSprite($rl)"))
                }
                changed = true
            } else if (call.nameAsString == "getBlockColor" && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') in setOf("MapColor", "MaterialColor")
            ) {
                call.replace(StaticJavaParser.parseExpression("${call.getArgument(0)}.getMapColor()"))
                changed = true
            } else if (call.nameAsString == "getRandomWithSeed" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("new java.util.Random((${call.getArgument(0)}) ^ (((long) $scopeStr.getPos().x) * 341873128712L + ((long) $scopeStr.getPos().z) * 132897987541L))"))
                changed = true
            } else if (call.nameAsString == "showGuiScreen" && call.arguments.size == 1 && scopeStr?.contains("FMLCommonHandler") == true) {
                call.replace(StaticJavaParser.parseExpression("$distCompatPkg.ModporterLegacyDistCompat.showGuiScreen(() -> ${call.getArgument(0)})"))
                onNeedsDistCompat()
                changed = true
            } else if (call.nameAsString == "trySleep" && call.arguments.size == 1 && scopeStr != null) {
                val p = call.parentNode.orElse(null)
                val vd = p as? com.github.javaparser.ast.body.VariableDeclarator
                if (vd != null && "SleepResult" in vd.typeAsString) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.trySleep(${call.getArgument(0)}).left().orElse(null)"))
                    changed = true
                }
            } else if (call.nameAsString == "getStackInRowAndColumn" && call.arguments.size == 2 && scopeStr != null) {
                val cArg = call.getArgument(0)
                val rArg = call.getArgument(1)
                call.replace(StaticJavaParser.parseExpression("((($cArg) >= 0 && ($rArg) >= 0 && ($cArg) < $scopeStr.getWidth() && ($rArg) < $scopeStr.getHeight()) ? $scopeStr.getStackInSlot(($cArg) + ($rArg) * $scopeStr.getWidth()) : net.minecraft.item.ItemStack.EMPTY)"))
                changed = true
            } else if (call.nameAsString == "getMetadata" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.item.ItemBlock", "net.minecraft.item.BlockItem") || "block" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("0"))
                    changed = true
                }
            } else if (call.nameAsString == "getToolClasses" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("${call.getArgument(0)}.getToolTypes().stream().map(net.minecraftforge.common.ToolType::getName).collect(java.util.stream.Collectors.toSet())"))
                changed = true
            } else if (call.nameAsString == "setName" && call.arguments.size == 1 && !call.scope.isPresent) {
                if (cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { c -> c.extendedTypes.any { "Enchantment" in it.nameAsString } }) {
                    call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) { stmt.remove(); changed = true }
                    }
                }
            } else if (call.nameAsString == "canPlaceBlockAt" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getDefaultState().isValidPosition(${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "recolorBlock" && call.arguments.size == 4 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("false"))
                changed = true
            } else if (call.nameAsString == "damageDropped" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("0"))
                changed = true
            } else if ((call.nameAsString == "getLightOpacity" && call.arguments.size in setOf(1, 2, 3) && scopeStr != null) ||
                (call.nameAsString == "getOpacity" && call.arguments.size == 2 && scopeStr != null)
            ) {
                when (call.arguments.size) {
                    3 -> {
                        call.setName("getOpacity")
                        val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                        if (sType.endsWith("BlockState") || sType.endsWith("IBlockState")) {
                            call.arguments.removeAt(0)
                        }
                        changed = true
                    }
                    2 -> {
                        val w = call.getArgument(0)
                        val pos = call.getArgument(1)
                        val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr).orEmpty()
                        val alreadyState = sType.endsWith("BlockState") || sType.endsWith("IBlockState") ||
                            (sType.isEmpty() && ("state" in scopeStr.lowercase() || ".getBlockState(" in scopeStr))
                        if (alreadyState) {
                            if (call.nameAsString != "getOpacity") {
                                call.setName("getOpacity")
                                changed = true
                            }
                        } else if (scopeStr.endsWith(".getBlock()")) {
                            val stExpr = scopeStr.removeSuffix(".getBlock()")
                            call.replace(StaticJavaParser.parseExpression("($stExpr).getOpacity($w, $pos)"))
                            changed = true
                        } else {
                            call.replace(StaticJavaParser.parseExpression("($w).getBlockState($pos).getOpacity($w, $pos)"))
                            changed = true
                        }
                    }
                    else -> {
                        val sArg = call.getArgument(0)
                        call.replace(StaticJavaParser.parseExpression("$sArg.getOpacity(net.minecraft.world.EmptyBlockReader.INSTANCE, net.minecraft.util.math.BlockPos.ZERO)"))
                        changed = true
                    }
                }
            } else if (call.nameAsString == "setPotionName" && call.arguments.size == 1 && scopeStr != null) {
                val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove() else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    changed = true
                } else {
                    call.replace(scopeExpr.clone())
                    changed = true
                }
            } else if (call.nameAsString == "getLightValue" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("${call.getArgument(0)}.getLightValue()"))
                changed = true
            } else if (call.nameAsString == "isNormalCube" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.isNormalCube(net.minecraft.world.EmptyBlockReader.INSTANCE, net.minecraft.util.math.BlockPos.ZERO)"))
                changed = true
            } else if (call.nameAsString == "getCollisionBoundingBox" && call.arguments.size == 2 && scopeStr != null) {
                val w = call.getArgument(0); val pos = call.getArgument(1)
                call.replace(StaticJavaParser.parseExpression("($scopeStr.getCollisionShape($w, $pos).isEmpty() ? null : $scopeStr.getCollisionShape($w, $pos).getBoundingBox())"))
                changed = true
            } else if (call.nameAsString == "getBoundingBox" && call.arguments.size == 2 && scopeStr != null) {
                val w = call.getArgument(0); val pos = call.getArgument(1)
                call.replace(StaticJavaParser.parseExpression("($scopeStr.getShape($w, $pos).isEmpty() ? new net.minecraft.util.math.AxisAlignedBB(0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D) : $scopeStr.getShape($w, $pos).getBoundingBox())"))
                changed = true
            } else if (call.nameAsString == "getSelectedBoundingBox" && call.arguments.size == 2 && scopeStr != null) {
                val w = call.getArgument(0); val pos = call.getArgument(1)
                call.replace(StaticJavaParser.parseExpression("($scopeStr.getShape($w, $pos).isEmpty() ? new net.minecraft.util.math.AxisAlignedBB(0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D).offset($pos) : $scopeStr.getShape($w, $pos).getBoundingBox().offset($pos))"))
                changed = true
            } else if (call.nameAsString == "getPackedLightmapCoords" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("15728880"))
                changed = true
            } else if (call.nameAsString == "collisionRayTrace" && call.arguments.size == 4 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getShape(${call.getArgument(0)}, ${call.getArgument(1)}).rayTrace(${call.getArgument(2)}, ${call.getArgument(3)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "shouldSideBeRendered" && call.arguments.size == 3 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.block.Block.shouldSideBeRendered($scopeStr, ${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                changed = true
            } else if (call.nameAsString == "doesSideBlockRendering" && call.arguments.size == 3 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.isSolid()"))
                changed = true
            } else if (call.nameAsString == "addCollisionBoxToList" && call.arguments.size == 6 && scopeStr != null) {
                val w = call.getArgument(0); val pos = call.getArgument(1); val box = call.getArgument(2); val list = call.getArgument(3)
                call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { stmt ->
                    if (stmt.expression === call) {
                        stmt.replace(StaticJavaParser.parseStatement("{ net.minecraft.util.math.shapes.VoxelShape _vs = $scopeStr.getCollisionShape($w, $pos); if (!_vs.isEmpty() && _vs.getBoundingBox().offset($pos).intersects($box)) $list.add(_vs.getBoundingBox().offset($pos)); }"))
                        changed = true
                    }
                }
                continue
            }
            if (scopeStr?.endsWith(".getBlock()") == true) {
                val stateExpr = scopeStr.removeSuffix(".getBlock()")
                var forwardedToState = true
                when (call.nameAsString) {
                    "isPassable" -> if (call.arguments.size == 2) {
                        call.replace(StaticJavaParser.parseExpression("$stateExpr.allowsMovement(${call.getArgument(0)}, ${call.getArgument(1)}, net.minecraft.pathfinding.PathType.LAND)"))
                        changed = true
                    } else forwardedToState = false
                    "canSustainLeaves" -> if (call.arguments.size == 3) {
                        call.replace(StaticJavaParser.parseExpression("${call.getArgument(0)}.isIn(net.minecraft.tags.BlockTags.LEAVES)"))
                        changed = true
                    } else forwardedToState = false
                    "getExplosionResistance" -> if (call.arguments.size == 4) {
                        call.replace(StaticJavaParser.parseExpression("$stateExpr.getExplosionResistance(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(3)})"))
                        changed = true
                    } else forwardedToState = false
                    "getEnchantPowerBonus", "getFlammability", "getFireSpreadSpeed", "isFlammable", "isBurning", "isFireSource", "isFertile" -> {
                        call.replace(StaticJavaParser.parseExpression("$stateExpr.${call.nameAsString}(${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                    else -> forwardedToState = false
                }
                if (forwardedToState) continue
            }
        }
        return changed
    }

    private fun rewriteBatch31EExtendedCall(call: MethodCallExpr, env: CommonApiEnv): Boolean {
        val cu = env.cu
        val sdkContext = env.sdkContext
        val scopeExpr = call.scope.orElse(null)
        val scopeStr = scopeExpr?.toString()
        return when (call.nameAsString) {
            "createLegacyParticle" -> if (call.arguments.size >= 2) {
                val a1 = call.getArgument(1)
                if (a1 is MethodCallExpr && a1.nameAsString == "getParticleID" && a1.arguments.isEmpty() && a1.scope.isPresent) {
                    call.setArgument(1, a1.scope.get().clone())
                    true
                } else false
            } else false
            "setDescription" -> if (call.arguments.size == 1 && scopeExpr != null) {
                val isAttr = (scopeExpr is com.github.javaparser.ast.expr.ObjectCreationExpr &&
                    scopeExpr.type.nameAsString in setOf("RangedAttribute", "Attribute", "ModifiableAttributeInstance")) ||
                    (runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()?.let { "Attribute" in it } == true)
                if (isAttr) {
                    call.replace(scopeExpr.clone())
                    true
                } else false
            } else false
            "getX", "getY", "getZ" -> if (call.arguments.isEmpty() && scopeExpr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType != null && "RenderPlayerEvent" in sType) {
                    call.replace(StaticJavaParser.parseExpression("0.0D"))
                    true
                } else false
            } else false
            "onHit" -> if (call.arguments.size == 1 && scopeStr == "super") {
                val enc = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val isProj = enc != null && enc.extendedTypes.any { ext ->
                    val eSimple = ext.nameAsString
                    val eFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext)
                    eSimple in setOf(
                        "AbstractArrowEntity", "EntityArrow", "ArrowEntity", "SpectralArrowEntity",
                        "ProjectileEntity", "ThrowableEntity", "EntityThrowable", "DamagingProjectileEntity",
                        "AbstractFireballEntity", "EntityFireball", "FireballEntity",
                    ) || sdkContext?.targetIndex?.isSubtype(eFqn, "net.minecraft.entity.projectile.ProjectileEntity") == true
                }
                if (isProj) {
                    call.setName("onImpact")
                    true
                } else false
            } else false
            else -> false
        }
    }

    private fun rewriteCommonApiExtendedMethodCalls(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val metadata = env.metadata
        val sdkContext = env.sdkContext
        val compatPkg = env.compatPkg
        val modelCompatPkg = env.modelCompatPkg
        val distCompatPkg = env.distCompatPkg
        val projectEntityFqns = env.projectEntityFqns
        val onSafeResourceLocationUsed = env.onSafeResourceLocationUsed
        val onNeedsDistCompat = env.onNeedsDistCompat
        val onNeedsWorldCompat = env.onNeedsWorldCompat
        val projectFieldTypeFqns = env.projectFieldTypeFqns
        val projectTileFqns = env.projectTileFqns
        var changed = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val strParamIdxs = env.projectStringListParamMethods[call.nameAsString to call.arguments.size]
            if (strParamIdxs != null) {
                for (idx in strParamIdxs) {
                    if (idx < call.arguments.size) {
                        val argStr = call.getArgument(idx).toString()
                        if (argStr.endsWith(".getToolTip()") && "asStringTooltipList(" !in argStr) {
                            call.setArgument(idx, StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.asStringTooltipList($argStr)"))
                            onNeedsWorldCompat()
                            cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                            changed = true
                        }
                    }
                }
            }
            val scopeExpr = call.scope.orElse(null)
            val scopeStr = scopeExpr?.toString()
        if (rewriteBatch31EExtendedCall(call, env)) {
            changed = true
            continue
        }
        when (call.nameAsString) {
                "spawnAlwaysVisibleParticle" -> if (call.arguments.size >= 7 && scopeStr != null && scopeStr != "super" && compatPkg.isNotEmpty()) {
                    val a0 = call.getArgument(0)
                    val unwrappedA0 = if (a0 is MethodCallExpr && a0.nameAsString == "getParticleID" && a0.arguments.isEmpty() && a0.scope.isPresent) {
                        a0.scope.get().toString()
                    } else {
                        a0.toString()
                    }
                    val rest = (1 until call.arguments.size).joinToString(", ") { call.getArgument(it).toString() }
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.spawnAlwaysVisibleParticle($scopeStr, $unwrappedA0, $rest)"))
                    changed = true
                    continue
                }
                "getPathNodeType" -> if (call.arguments.size == 4) {
                    val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val hasOwnEntityOverload = (scopeStr == null || scopeStr == "this") && encCls?.methods?.any { m ->
                        m.nameAsString == "getPathNodeType" && m.parameters.size == 4 &&
                            m.getParameter(0).typeAsString.substringAfterLast('.') in setOf("Entity", "EntityLiving", "MobEntity", "LivingEntity")
                    } == true
                    if (hasOwnEntityOverload || (scopeStr in setOf(null, "this") && call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).map { it.nameAsString == "getFloorNodeType" }.orElse(false))) {
                        // Preserve call to enclosing NodeProcessor subclass's own (MobEntity, int, int, int) method or bridge delegation
                    } else if (scopeStr == "super") {
                        call.setName("getFloorNodeType")
                        changed = true
                        continue
                    } else if (compatPkg.isNotEmpty()) {
                        val recv = scopeStr ?: "this"
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getPathNodeType($recv, ${call.arguments.joinToString(", ")})"))
                        changed = true
                        continue
                    }
                }
            }
            if (call.nameAsString == "getWorld" && call.arguments.size == 1 && call.getArgument(0).toString() == "0" && scopeStr != null) {
                call.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.world.World.OVERWORLD"))
                changed = true
            } else if (call.nameAsString == "getName" && call.arguments.isEmpty() && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.ClassExpr) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraftforge.fml.ModContainer" || sType == "net.minecraftforge.fml.common.ModContainer" ||
                    scopeStr == "container" || scopeStr.endsWith(".getActiveContainer()") || scopeStr.endsWith(".activeModContainer()")
                ) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getModInfo().getDisplayName()"))
                    changed = true
                }
            } else if (call.nameAsString == "getInt" && call.arguments.size == 3 &&
                (scopeStr == "MathHelper" || scopeStr == "net.minecraft.util.math.MathHelper")
            ) {
                val a0 = call.getArgument(0)
                val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                if (!a0.isStringLiteralExpr && a0Type != "java.lang.String") {
                    call.setName("nextInt")
                    changed = true
                }
            } else if (call.nameAsString == "getKeyCode" && call.arguments.isEmpty() && scopeStr != null &&
                !(scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getKey")
            ) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isKeyBinding = sType == "net.minecraft.client.settings.KeyBinding" ||
                    (sType == null && ("keybind" in scopeStr.lowercase() || scopeStr.substringAfterLast('.').startsWith("keyBind")))
                if (isKeyBinding) {
                    val p = call.parentNode.orElse(null)
                    val inSetKeyBindState = p is MethodCallExpr && p.nameAsString == "setKeyBindState" && p.arguments.firstOrNull() === call
                    call.replace(StaticJavaParser.parseExpression(if (inSetKeyBindState) "$scopeStr.getKey()" else "$scopeStr.getKey().getKeyCode()"))
                    changed = true
                }
            } else if (call.nameAsString in setOf("deferTask", "addScheduledTask") && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.world.WorldServer", "net.minecraft.world.server.ServerWorld") ||
                    "WorldServer" in scopeStr || "ServerWorld" in scopeStr
                ) {
                    call.replace(StaticJavaParser.parseExpression("($scopeStr).getServer().execute(${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "isServer" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isDistOrSide = sType in setOf("net.minecraftforge.fml.relauncher.Side", "net.minecraftforge.api.distmarker.Dist") ||
                    "FMLEnvironment.dist" in scopeStr ||
                    scopeStr.endsWith(".side()") ||
                    "Dist" in scopeStr ||
                    (sType == null && ("side" in scopeStr.lowercase() || "dist" in scopeStr.lowercase()) &&
                        cu.imports.any { it.nameAsString in setOf("net.minecraftforge.fml.relauncher.Side", "net.minecraftforge.api.distmarker.Dist", "net.minecraftforge.fml.loading.FMLEnvironment") })
                if (isDistOrSide) {
                    call.setName("isDedicatedServer")
                    changed = true
                }
            } else if (call.nameAsString == "getMetadata" && call.arguments.isEmpty() && scopeStr != null) {
                val p = call.parentNode.orElse(null) as? FieldAccessExpr
                if (p != null && p.nameAsString == "authorList") {
                    p.replace(StaticJavaParser.parseExpression("java.util.Collections.<String>emptyList()"))
                    changed = true
                } else {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    if (sType in setOf("net.minecraft.item.EnumDyeColor", "net.minecraft.item.DyeColor") ||
                        ".COLOR)" in scopeStr || "BlockColored.COLOR" in scopeStr
                    ) {
                        call.setName("getId")
                        changed = true
                    }
                }
            } else if (call.nameAsString == "modid" && call.arguments.isEmpty() && scopeStr != null && "getAnnotation(Mod.class)" in scopeStr) {
                call.setName("value")
                changed = true
            } else if (call.nameAsString == "getCurrentDate" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("java.util.Calendar.getInstance()"))
                changed = true
            } else if (call.nameAsString == "getValue" && call.arguments.size == 2 && scopeStr != null && "noise" in scopeStr.lowercase()) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                    ?: ""
                if (sType.substringAfterLast('.') !in setOf("SimplexNoiseGenerator", "NoiseGeneratorSimplex")) {
                    call.setName("noiseAt")
                    call.addArgument("false")
                    changed = true
                }
            } else if (call.nameAsString == "getValue" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isState = sType in setOf(
                    "net.minecraft.block.state.IBlockState",
                    "net.minecraft.block.BlockState",
                    "net.minecraft.state.StateHolder",
                ) || (sType == null &&
                    ("state" in scopeStr.lowercase() || scopeStr.endsWith(".getBlockState)") || ".getBlockState(" in scopeStr) &&
                    "config" !in scopeStr.lowercase() && "prop" !in scopeStr.lowercase() && "map" !in scopeStr.lowercase())
                if (isState) {
                    call.setName("get")
                    changed = true
                }
            } else if (call.nameAsString == "createExplosion" && call.arguments.size == 6 && scopeStr != null) {
                val last = call.getArgument(5)
                if ("Explosion.Mode" !in last.toString()) {
                    val repl = if (last.toString() == "true") {
                        "net.minecraft.world.Explosion.Mode.BREAK"
                    } else if (last.toString() == "false") {
                        "net.minecraft.world.Explosion.Mode.NONE"
                    } else {
                        "(($last) ? net.minecraft.world.Explosion.Mode.BREAK : net.minecraft.world.Explosion.Mode.NONE)"
                    }
                    call.setArgument(5, StaticJavaParser.parseExpression(repl))
                    changed = true
                }
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val declaredIWorld = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    ?.parameters?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }
                    ?.typeAsString?.substringAfterLast('.') == "IWorld"
                if ((sType == "net.minecraft.world.IWorld" || declaredIWorld) && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                    val argsText = call.arguments.joinToString(", ")
                    val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call) {
                        stmt.replace(StaticJavaParser.parseStatement("if (($scopeStr) instanceof net.minecraft.world.World) { ((net.minecraft.world.World) ($scopeStr)).createExplosion($argsText); }"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("((($scopeStr) instanceof net.minecraft.world.World) ? ((net.minecraft.world.World) ($scopeStr)).createExplosion($argsText) : null)"))
                    }
                    changed = true
                }
            } else if (call.nameAsString in setOf("setThunderTime", "setRainTime", "setThundering", "setRaining") && call.arguments.size == 1 && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType in setOf("net.minecraft.world.storage.WorldInfo", "net.minecraft.world.storage.IWorldInfo") || "worldInfo" in scopeStr || scopeStr.endsWith(".getWorldInfo()")) {
                    val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call && sType != "net.minecraft.world.storage.IServerWorldInfo") {
                        stmt.replace(StaticJavaParser.parseStatement("if (($scopeStr) instanceof net.minecraft.world.storage.IServerWorldInfo) ((net.minecraft.world.storage.IServerWorldInfo) ($scopeStr)).${call.nameAsString}(${call.getArgument(0)});"))
                        changed = true
                    } else {
                        call.setScope(StaticJavaParser.parseExpression("((net.minecraft.world.storage.IServerWorldInfo) $scopeStr)"))
                        changed = true
                    }
                }
            } else if (call.nameAsString == "isSideSolid" && call.arguments.size == 2 && scopeStr != null) {
                val p0 = call.getArgument(0)
                val side = call.getArgument(1)
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == null || "World" in sType || "IBlock" in sType || "world" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("($scopeStr).getBlockState($p0).isSolidSide($scopeStr, $p0, $side)"))
                    changed = true
                }
            } else if (call.nameAsString == "getGroundAboveSeaLevel" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == null || "World" in sType || "world" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getGroundAboveSeaLevel($scopeStr, ${call.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    changed = true
                }
            } else if (call.nameAsString == "checkLight" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getChunkProvider().getLightManager().checkBlock(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "getCombinedLight" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$distCompatPkg.ModporterLegacyDistCompat.getCombinedLight($scopeStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                onNeedsDistCompat()
                changed = true
            } else if (call.nameAsString == "processRightClickBlock" && call.arguments.size == 9 && scopeStr != null) {
                val pl = call.getArgument(0)
                val w = call.getArgument(1)
                val st = call.getArgument(2)
                val hd = call.getArgument(3)
                val ps = call.getArgument(4)
                val sd = call.getArgument(5)
                val hx = call.getArgument(6)
                val hy = call.getArgument(7)
                val hz = call.getArgument(8)
                val brt = "new net.minecraft.util.math.BlockRayTraceResult(new net.minecraft.util.math.vector.Vector3d(($ps).getX() + ($hx), ($ps).getY() + ($hy), ($ps).getZ() + ($hz)), $sd, $ps, false)"
                call.replace(StaticJavaParser.parseExpression("$scopeStr.func_219441_a($pl, $w, $st, $hd, $brt)"))
                changed = true
            } else if (call.nameAsString == "tex" && call.arguments.size == 2 && scopeStr != null) {
                val a0 = call.getArgument(0)
                val a1 = call.getArgument(1)
                if (!a0.toString().startsWith("(float)")) {
                    call.setArgument(0, StaticJavaParser.parseExpression("(float) ($a0)"))
                    changed = true
                }
                if (!a1.toString().startsWith("(float)")) {
                    call.setArgument(1, StaticJavaParser.parseExpression("(float) ($a1)"))
                    changed = true
                }
            } else if (call.nameAsString == "spawnParticle" && call.arguments.size >= 7 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                val isServerWorld = sType == "net.minecraft.world.server.ServerWorld" || "ServerWorld" in scopeStr || "WorldServer" in scopeStr
                val arg1 = call.getArgument(1)
                val arg1Bool = arg1.isBooleanLiteralExpr || runCatching { arg1.calculateResolvedType().describe() }.getOrNull() == "boolean"
                val arg2 = call.arguments.getOrNull(2)
                val arg2Bool = arg2 != null && (arg2.isBooleanLiteralExpr || runCatching { arg2.calculateResolvedType().describe() }.getOrNull() == "boolean")
                if (isServerWorld && call.arguments.size >= 9) {
                    if (arg2Bool && call.arguments.size >= 11) {
                        // Valid 11-arg ServerWorld.spawnParticle(ServerPlayerEntity, T, boolean, x, y, z, count, dx, dy, dz, speed); preserve verbatim
                        if (call.arguments.size > 11) {
                            val trimmed = (0..10).joinToString(", ") { call.getArgument(it).toString() }
                            call.replace(StaticJavaParser.parseExpression("$scopeStr.spawnParticle($trimmed)"))
                            changed = true
                        }
                    } else if (arg1Bool) {
                        val trimmed = listOf(0, 2, 3, 4, 5, 6, 7, 8, 9).filter { it < call.arguments.size }.joinToString(", ") { call.getArgument(it).toString() }
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.spawnParticle($trimmed)"))
                        changed = true
                    } else if (!arg2Bool && call.arguments.size > 9) {
                        val trimmed = (0..8).joinToString(", ") { call.getArgument(it).toString() }
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.spawnParticle($trimmed)"))
                        changed = true
                    }
                } else if (!isServerWorld && call.arguments.size in setOf(7, 8) && (sType == null || "World" in sType || "world" in scopeStr.lowercase())) {
                    val pType = call.getArgument(0).toString()
                    if (call.arguments.size == 8 && "BLOCK_DUST" in pType) {
                        val a1 = call.getArgument(1); val a2 = call.getArgument(2); val a3 = call.getArgument(3)
                        val a4 = call.getArgument(4); val a5 = call.getArgument(5); val a6 = call.getArgument(6)
                        val stateId = call.getArgument(7)
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.addParticle(new net.minecraft.particles.BlockParticleData(net.minecraft.particles.ParticleTypes.BLOCK, net.minecraft.block.Block.getStateById($stateId)), $a1, $a2, $a3, $a4, $a5, $a6)"))
                    } else if (call.arguments.size == 8 && arg1Bool) {
                        val args = call.arguments.joinToString(", ") { it.toString() }
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.addParticle($args)"))
                    } else {
                        val args = (0..6).joinToString(", ") { call.getArgument(it).toString() }
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.addParticle($args)"))
                    }
                    changed = true
                }
            } else if (call.nameAsString == "markBlockRangeForRenderUpdate" && call.arguments.size == 2 && scopeStr != null) {
                val p1 = call.getArgument(0)
                call.replace(StaticJavaParser.parseExpression("$scopeStr.markBlockRangeForRenderUpdate($p1, $scopeStr.getBlockState($p1), $scopeStr.getBlockState($p1))"))
                changed = true
            } else if (call.nameAsString == "getCapabilities" && call.arguments.isEmpty()) {
                val enc = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val isSuperCap = scopeStr == "super" && enc != null && "CapabilityDispatcher" in enc.typeAsString
                val sType = scopeExpr?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
                val declParam = enc?.parameters?.firstOrNull { it.nameAsString == scopeStr }?.typeAsString
                    ?: enc?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == scopeStr }?.typeAsString
                val isEventScope = sType?.contains("Event") == true || declParam?.contains("Event") == true
                val isGlContext = scopeStr?.substringAfterLast('.') == "GLContext"
                if (!isSuperCap && !isEventScope && !isGlContext && sType != "net.minecraftforge.common.capabilities.CapabilityDispatcher") {
                    call.setName("getLegacyCapabilities")
                    changed = true
                }
            } else if (call.nameAsString == "addVector" && call.arguments.size == 3 && scopeStr != null) {
                call.setName("add")
                changed = true
            } else if (call.nameAsString in setOf("getFirst", "getSecond") && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                    ?: projectFieldTypeFqns[scopeStr]
                    ?: projectFieldTypeFqns[scopeStr.substringAfterLast('.')]
                val varType = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.let { m ->
                    m.parameters.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString
                        ?: m.body.orElse(null)?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                            ?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString
                } ?: call.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null)
                    ?.parameters?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString
                if (sType?.substringBefore('<') in setOf("net.minecraft.util.Tuple", "Tuple") ||
                    varType?.substringBefore('<')?.substringAfterLast('.') == "Tuple"
                ) {
                    call.setName(if (call.nameAsString == "getFirst") "getA" else "getB")
                    changed = true
                }
            } else if (call.nameAsString == "ordinal" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val varType = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.let { m ->
                    m.parameters.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString
                        ?: m.body.orElse(null)?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                            ?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString
                }
                if (sType in setOf("net.minecraft.util.BlockRenderLayer", "net.minecraft.client.renderer.RenderType") ||
                    varType?.substringAfterLast('.') in setOf("BlockRenderLayer", "RenderType")
                ) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderType.getBlockRenderTypes().indexOf($scopeStr)"))
                    changed = true
                }
            } else if (call.nameAsString == "setWorld" && call.arguments.size == 1 && scopeStr != null && scopeStr != "super") {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isDispatcher = sType?.endsWith("TileEntityRendererDispatcher") == true ||
                    "dispatcher" in scopeStr.lowercase() || "TileEntityRendererDispatcher" in scopeStr
                val isTile = !isDispatcher && (sType == "net.minecraft.tileentity.TileEntity" ||
                    sType in projectTileFqns ||
                    sdkContext?.sourceIndex?.isSubtype(sType.orEmpty(), "net.minecraft.tileentity.TileEntity") == true ||
                    "tile" in scopeStr.lowercase())
                if (isTile) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.setWorldAndPos(${call.getArgument(0)}, $scopeStr.getPos())"))
                    changed = true
                }
            } else if (call.nameAsString == "hasFastRenderer" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("false"))
                changed = true
            } else if (call.nameAsString == "shouldRenderInPass" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("((${call.getArgument(0)}) == 0)"))
                changed = true
            } else if (call.nameAsString == "isCollidable" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("(!($scopeStr instanceof net.minecraft.block.AirBlock))"))
                changed = true
            } else if (call.nameAsString == "createTileEntity" && call.arguments.size == 2 && scopeStr != null && scopeStr !in setOf("this", "super") && !scopeStr.endsWith("ModporterLegacyWorldCompat")) {
                val a0 = call.getArgument(0)
                val a1 = call.getArgument(1)
                val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a0)
                val a1Type = runCatching { a1.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a1)
                if (a1Type?.contains("NBT") != true) {
                    val firstIsWorld = (a0 is com.github.javaparser.ast.expr.ThisExpr && cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { c -> c.extendedTypes.any { "World" in it.nameAsString } }) ||
                        (a0Type != null && ("World" in a0Type || "BlockReader" in a0Type || "IBlockAccess" in a0Type)) ||
                        (a1Type != null && ("IBlockState" in a1Type || "BlockState" in a1Type)) ||
                        ("world" in a0.toString().lowercase() && "state" in a1.toString().lowercase())
                    if (firstIsWorld) {
                        call.setArguments(NodeList(a1.clone(), a0.clone()))
                        changed = true
                    }
                }
            } else if (call.nameAsString == "getMaterial" && call.arguments.size == 1 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).getMaterial()"))
                changed = true
            } else if (call.nameAsString == "dropBlockAsItem" && call.arguments.size == 4 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.block.Block.spawnDrops(${call.getArgument(2)}, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "getLocalizedName" && call.arguments.isEmpty() && scopeStr != null && scopeExpr != null && (
                    scopeStr.endsWith(".getBlock()") ||
                        scopeStr.substringAfterLast('.').let { "block" in it.lowercase() } ||
                        (runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr))
                            .let { it == "Block" || it == "net.minecraft.block.Block" || it in env.projectBlockFqns }
                    )
            ) {
                call.replace(StaticJavaParser.parseExpression("new net.minecraft.util.text.TranslationTextComponent($scopeStr.getTranslationKey()).getString()"))
                changed = true
            } else if (call.nameAsString == "getLocalizedName" && call.arguments.isEmpty() && scopeStr != null && scopeExpr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraftforge.fluids.FluidStack", "FluidStack") ||
                    (sType == null && "fluid" in scopeStr.lowercase() && "block" !in scopeStr.lowercase() && "biome" !in scopeStr.lowercase())
                ) {
                    call.replace(StaticJavaParser.parseExpression("($scopeStr).getDisplayName().getString()"))
                    changed = true
                }
            } else if (call.nameAsString == "setStyle" && call.arguments.size == 1 && scopeExpr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.util.text.ITextComponent", "ITextComponent")) {
                    onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setStyle($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString in setOf("createShallowCopy", "createDeepCopy") && call.arguments.isEmpty() && scopeExpr != null && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.util.text.Style", "Style") ||
                    scopeStr.endsWith(".getStyle()") ||
                    "style" in scopeStr.lowercase()
                ) {
                    call.replace(scopeExpr.clone())
                    changed = true
                }
            } else if (call.nameAsString == "isBlockLoaded" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.isBlockLoaded(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "setSeaLevel" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isWorldScope = if (sType != null) {
                    sType.substringAfterLast('.') in setOf("World", "ServerWorld", "ClientWorld", "IWorld")
                } else {
                    "world" in scopeStr.lowercase()
                }
                if (isWorldScope) {
                    onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setSeaLevel($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "sendToAllNearExcept" && call.arguments.size == 7 && scopeStr != null) {
                val dimArg = call.getArgument(5)
                val dType = runCatching { dimArg.calculateResolvedType().describe() }.getOrNull().orEmpty()
                val dStr = dimArg.toString()
                if ("RegistryKey" !in dType && "worldKeyForDimensionId" !in dStr && !dStr.endsWith(".getDimensionKey()") && !dStr.startsWith("World.") && !dStr.startsWith("net.minecraft.world.World.")) {
                    onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.setArgument(5, StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.worldKeyForDimensionId($dStr)"))
                    changed = true
                }
            } else if (call.nameAsString == "keySet" && call.arguments.isEmpty() &&
                scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getProperties" && scopeExpr.arguments.isEmpty() &&
                scopeExpr.scope.isPresent && run {
                    val innerScope = scopeExpr.scope.get()
                    val innerType = runCatching { innerScope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, innerScope)
                    innerType != "com.mojang.authlib.GameProfile" &&
                        innerType?.endsWith(".GameProfile") != true &&
                        "profile" !in innerScope.toString().lowercase()
                }
            ) {
                call.replace(scopeExpr.clone())
                changed = true
            } else if (call.nameAsString == "get" && call.arguments.size == 1 &&
                scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getProperties" && scopeExpr.arguments.isEmpty() &&
                scopeExpr.scope.isPresent && run {
                    val innerScope = scopeExpr.scope.get()
                    val innerType = runCatching { innerScope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, innerScope)
                    innerType != "com.mojang.authlib.GameProfile" &&
                        innerType?.endsWith(".GameProfile") != true &&
                        "profile" !in innerScope.toString().lowercase()
                }
            ) {
                call.replace(StaticJavaParser.parseExpression("${scopeExpr.scope.get()}.getValues().get(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "getActualHeight" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getDimensionType().getLogicalHeight()"))
                changed = true
            } else if (call.nameAsString == "getEntityFromUuid" && call.arguments.size == 1 && scopeStr != null) {
                call.setName("getEntityByUuid")
                changed = true
            } else if (call.nameAsString == "getWorld" && call.arguments.isEmpty() && scopeStr != null) {
                val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val eventParamNode = encMethod?.parameters?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }
                val eventParam = eventParamNode?.let { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) } ?: eventParamNode?.typeAsString.orEmpty()
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                val isUseHoeEvent = sType == "net.minecraftforge.event.entity.player.UseHoeEvent" || "UseHoeEvent" in eventParam
                if (isUseHoeEvent) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getContext().getWorld()"))
                    changed = true
                } else {
                    val isIWorldEvent = "WorldEvent" in eventParam || "BlockEvent" in eventParam || "ChunkEvent" in eventParam || "ChunkDataEvent" in eventParam || "LivingSpawnEvent" in eventParam
                    val p = call.parentNode.orElse(null)
                    val isScopeOfMember = (p is FieldAccessExpr && p.scope === call && p.nameAsString in setOf("isRemote")) ||
                        (p is MethodCallExpr && p.scope.orElse(null) === call && p.nameAsString in setOf("isRemote", "getBlockState", "setBlockState", "getDimensionKey", "createExplosion"))
                    if (isIWorldEvent && !isScopeOfMember && p !is com.github.javaparser.ast.expr.CastExpr && p !is com.github.javaparser.ast.expr.InstanceOfExpr) {
                        val inNestedCallable = call.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isPresent ||
                            call.findAncestor(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)
                                .map { it.anonymousClassBody.isPresent }.orElse(false)
                        if (eventParamNode != null && encMethod?.typeAsString == "void" && !inNestedCallable) {
                            encMethod.body.ifPresent { body ->
                                val guardCheck = "$scopeStr.getWorld() instanceof net.minecraft.world.World"
                                if (guardCheck !in body.toString()) {
                                    body.addStatement(0, StaticJavaParser.parseStatement("if (!($guardCheck)) return;"))
                                }
                            }
                        }
                        call.replace(StaticJavaParser.parseExpression("((net.minecraft.world.World) ($call))"))
                        changed = true
                    }
                }
            } else if (call.nameAsString == "setFireInfo" && call.arguments.size == 3 &&
                scopeStr in setOf("Blocks.FIRE", "net.minecraft.block.Blocks.FIRE")
            ) {
                call.setScope(StaticJavaParser.parseExpression("((net.minecraft.block.FireBlock) $scopeStr)"))
                changed = true
            } else if (call.nameAsString == "newExplosion" && call.arguments.size == 7 && scopeStr != null) {
                val a6 = call.getArgument(6)
                val modeExpr = when (a6.toString()) {
                    "true" -> "net.minecraft.world.Explosion.Mode.BREAK"
                    "false" -> "net.minecraft.world.Explosion.Mode.NONE"
                    else -> "(($a6) ? net.minecraft.world.Explosion.Mode.BREAK : net.minecraft.world.Explosion.Mode.NONE)"
                }
                call.replace(
                    StaticJavaParser.parseExpression(
                        "$scopeStr.createExplosion(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)}, ${call.getArgument(4)}, ${call.getArgument(5)}, $modeExpr)"
                    )
                )
                changed = true
            } else if (call.nameAsString == "canRespawnHere" && call.arguments.isEmpty() && scopeStr != null) {
                if (scopeStr.endsWith(".provider")) {
                    call.replace(StaticJavaParser.parseExpression("${scopeStr.removeSuffix(".provider")}.getDimensionType().doesBedWork()"))
                    changed = true
                } else {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    if (sType in setOf("net.minecraft.world.WorldProvider", "net.minecraft.world.DimensionType") || "provider" in scopeStr.lowercase()) {
                        call.setName("doesBedWork")
                        changed = true
                    }
                }
            } else if (call.nameAsString == "getItemBurnTime" && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') in setOf("TileEntityFurnace", "FurnaceTileEntity", "ForgeEventFactory")
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraftforge.common.ForgeHooks.getBurnTime(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "spawnEntity" && call.arguments.size == 1 && scopeStr != null &&
                scopeStr !in setOf("this", "super") &&
                !scopeStr.endsWith("ModporterLegacyWorldCompat") &&
                !scopeStr.endsWith("AnvilChunkLoader")
            ) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isWorldScope = (sType == null && ("world" in scopeStr.lowercase() || scopeStr.endsWith(".getEntityWorld()") || scopeStr.endsWith(".getWorld()"))) ||
                    sType in setOf(
                        "net.minecraft.world.World",
                        "net.minecraft.world.WorldServer",
                        "net.minecraft.world.server.ServerWorld",
                        "net.minecraft.client.multiplayer.WorldClient",
                        "net.minecraft.client.world.ClientWorld",
                        "net.minecraft.world.IWorld",
                        "net.minecraft.world.IWorldWriter",
                        "net.minecraft.world.IServerWorld",
                    ) ||
                    (sType != null && (sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.world.World") == true ||
                        sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.world.IWorldWriter") == true))
                if (isWorldScope) {
                    onNeedsWorldCompat()
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.spawnEntity($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString in setOf("isFullBlock", "isFullCube") && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.block.state.IBlockState", "net.minecraft.block.BlockState") ||
                    "state" in scopeStr.lowercase() || scopeStr.endsWith(".getBlockState)") || ".getBlockState(" in scopeStr
                ) {
                    call.setName("isSolid")
                    changed = true
                }
            } else if (call.nameAsString == "getSoundType" && call.arguments.isEmpty() && scopeStr != null &&
                scopeStr !in setOf("this", "super")
            ) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isBlock = sType == "net.minecraft.block.Block" ||
                    (sType != null && sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.block.Block") == true) ||
                    (sType == null && "block" in scopeStr.lowercase() && "state" !in scopeStr.lowercase())
                if (isBlock) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getSoundType($scopeStr.getDefaultState())"))
                    changed = true
                }
            } else if (call.nameAsString == "getExplosionResistance" && call.arguments.size == 1 && scopeStr != null &&
                scopeStr !in setOf("this", "super")
            ) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isBlock = sType == "net.minecraft.block.Block" ||
                    (sType != null && sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.block.Block") == true) ||
                    (sType == null && ("block" in scopeStr.lowercase() || scopeStr.startsWith("Blocks.")) && "state" !in scopeStr.lowercase())
                if (isBlock) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getExplosionResistance()"))
                    changed = true
                }
            } else if (call.nameAsString == "getExplosionResistance" && call.arguments.size == 4 && scopeStr != null &&
                scopeStr !in setOf("this", "super")
            ) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isBlock = sType == "net.minecraft.block.Block" ||
                    (sType != null && sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.block.Block") == true) ||
                    (sType == null && ("block" in scopeStr.lowercase() || scopeStr.startsWith("Blocks.")) && "state" !in scopeStr.lowercase())
                if (isBlock) {
                    call.replace(StaticJavaParser.parseExpression("($scopeStr).getDefaultState().getExplosionResistance(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(3)})"))
                    changed = true
                }
            } else if (call.nameAsString == "startsWith" && call.arguments.size == 1 && scopeStr != null &&
                !scopeStr.endsWith(".getString()") &&
                (".getLines().get(" in scopeStr ||
                    runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()?.substringAfterLast('.') == "ITextProperties")
            ) {
                call.setScope(StaticJavaParser.parseExpression("($scopeStr).getString()"))
                changed = true
            } else if (call.nameAsString == "getUnlocalizedName" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == "net.minecraft.fluid.Fluid" || sType == "net.minecraftforge.fluids.Fluid") {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getAttributes().getTranslationKey()"))
                    changed = true
                } else if (sType != null && (
                        sType.startsWith("net.minecraft.") ||
                            sType.startsWith("net.minecraftforge.") ||
                            sType in env.projectBlockFqns ||
                            sType in env.projectItemFqns ||
                            sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.block.Block") == true ||
                            sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.item.Item") == true ||
                            sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.item.Item") == true ||
                            sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.block.Block") == true
                        )
                ) {
                    call.setName("getTranslationKey")
                    changed = true
                } else if (sType == null) {
                    val low = scopeStr.lowercase()
                    if ("item" in low || "block" in low || "stack" in low || "potion" in low || "effect" in low || "enchant" in low || "biome" in low || "tab" in low || "group" in low) {
                        call.setName("getTranslationKey")
                        changed = true
                    }
                }
            } else if (call.nameAsString == "getHasSubtypes" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val low = scopeStr.lowercase()
                if (sType in setOf("net.minecraft.item.Item", "net.minecraft.item.ItemStack") ||
                    "itemstack" in low || "stack" in low || ".getItem()" in scopeStr
                ) {
                    call.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
            } else if (call.nameAsString == "getGrassColorAtPos" && call.arguments.size == 1 && scopeStr != null) {
                val posArg = call.getArgument(0)
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getGrassColor(($posArg).getX(), ($posArg).getZ())"))
                changed = true
            } else if (call.nameAsString == "getFoliageColorAtPos" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getFoliageColor()"))
                changed = true
            } else if (call.nameAsString in setOf("getUnformattedText", "getUnformattedComponentText") && call.arguments.isEmpty() && scopeStr != null) {
                call.setName("getString")
                changed = true
            } else if (call.nameAsString == "getMinecraftServer" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                val looksMinecraftWorldOrServer = (sType != null && ("World" in sType || "Entity" in sType || "Server" in sType || "FML" in sType)) ||
                    (sType == null && (scopeStr.firstOrNull()?.isLowerCase() == true || "FML" in scopeStr || "Minecraft" in scopeStr || scopeStr == "this"))
                if (looksMinecraftWorldOrServer) {
                    call.setName("getServer")
                    changed = true
                }
            } else if (call.nameAsString == "getChunk" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == "net.minecraft.world.World" || (sType == null && "world" in scopeStr.lowercase())) {
                    call.setName("getChunkAt")
                    changed = true
                }
            } else if (call.nameAsString == "removeEntity" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == null || "World" in sType || "world" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).remove()"))
                    changed = true
                }
            } else if (call.nameAsString == "checkLightFor" && call.arguments.size == 2 && scopeStr != null) {
                val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                    else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                } else {
                    call.replace(StaticJavaParser.parseExpression("true"))
                }
                changed = true
            } else if (call.nameAsString == "markAndNotifyBlock" && call.arguments.size == 5 && scopeStr != null) {
                call.addArgument("512")
                changed = true
            } else if (call.nameAsString == "isBlockNormalCube" && call.arguments.size in 1..2 && scopeStr != null) {
                if (call.arguments.size == 2) {
                    val pos = call.getArgument(0)
                    call.replace(StaticJavaParser.parseExpression("($scopeStr).getBlockState($pos).isNormalCube($scopeStr, $pos)"))
                } else {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).isNormalCube(net.minecraft.world.EmptyBlockReader.INSTANCE, net.minecraft.util.math.BlockPos.ZERO)"))
                }
                changed = true
            } else if (call.nameAsString == "isBlockFullCube" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val aType = runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull()
                val isWorldRecv = sType in setOf("net.minecraft.world.World", "net.minecraft.world.IWorld", "net.minecraft.world.IBlockReader", "net.minecraft.world.server.ServerWorld") ||
                    "world" in scopeStr.lowercase() ||
                    aType?.endsWith("BlockPos") == true
                if (isWorldRecv) {
                    call.replace(StaticJavaParser.parseExpression("($scopeStr).getBlockState(${call.getArgument(0)}).isSolid()"))
                } else {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).isSolid()"))
                }
                changed = true
            } else if (call.nameAsString == "isPassable" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("($scopeStr).getDefaultState().allowsMovement(${call.getArgument(0)}, ${call.getArgument(1)}, net.minecraft.pathfinding.PathType.LAND)"))
                changed = true
            } else if (call.nameAsString == "breakBlock" && call.arguments.size == 3 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("(${call.getArgument(2)}).onReplaced(${call.getArgument(0)}, ${call.getArgument(1)}, net.minecraft.block.Blocks.AIR.getDefaultState(), false)"))
                changed = true
            } else if (call.nameAsString == "updateTick" && call.arguments.size == 4 &&
                scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getBlock" &&
                scopeExpr.arguments.isEmpty() && call.getArgument(2).isNameExpr &&
                scopeExpr.scope.orElse(null) == call.getArgument(2) && call.getArgument(0).isNameExpr
            ) {
                // The same state supplies both the receiver and the state argument.
                // The legacy block tick is a server operation, unlike animateTick.
                val state = call.getArgument(2)
                val world = call.getArgument(0)
                val worldType = Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, world)
                val stateType = Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, state)
                if (stateType in setOf("net.minecraft.block.BlockState", "net.minecraft.block.state.IBlockState") &&
                    worldType in setOf("net.minecraft.world.World", "net.minecraft.world.server.ServerWorld")
                ) {
                    val server = if (worldType == "net.minecraft.world.World") "(net.minecraft.world.server.ServerWorld) $world" else world.toString()
                    call.replace(StaticJavaParser.parseExpression("$state.tick($server, ${call.getArgument(1)}, ${call.getArgument(3)})"))
                    changed = true
                }
            } else if (call.nameAsString == "getTickRandomly" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("($scopeStr).getDefaultState().ticksRandomly()"))
                changed = true
            } else if (call.nameAsString == "shouldRefresh" && call.arguments.size == 4 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("((${call.getArgument(2)}).getBlock() != (${call.getArgument(3)}).getBlock())"))
                changed = true
            } else if (call.nameAsString == "setSaved" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType?.endsWith("AttributeModifier") == true || "AttributeModifier" in scopeStr || "modifier" in scopeStr.lowercase()) {
                    val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call) {
                        if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                        else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    } else {
                        call.replace(scopeExpr.clone())
                    }
                    changed = true
                }
            } else if (call.nameAsString == "withLootedEntity" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.withNullableParameter(net.minecraft.loot.LootParameters.THIS_ENTITY, ${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "withDamageSource" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.withNullableParameter(net.minecraft.loot.LootParameters.DAMAGE_SOURCE, ${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "withPlayer" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.withNullableParameter(net.minecraft.loot.LootParameters.LAST_DAMAGE_PLAYER, ${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "build" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType?.contains("LootContext") == true || "lootcontext" in scopeStr.lowercase()) {
                    call.addArgument("$compatPkg.ModporterLegacyWorldCompat.LEGACY_LOOT_PARAMETER_SET")
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                }
            } else if (call.nameAsString == "generateLootForPools" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.generate(${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "apply" && call.arguments.size == 1 && scopeStr != null) {
                if (scopeStr.startsWith("EntityPredicates.") || scopeStr.startsWith("EntitySelectors.") || ".EntityPredicates." in scopeStr) {
                    call.setName("test")
                    changed = true
                }
            } else if (call.nameAsString == "and" && call.arguments.size >= 1 &&
                scopeStr?.substringAfterLast('.') == "Predicates"
            ) {
                val argStrs = call.arguments.map { it.toString() }
                if (call.arguments.size >= 2 && argStrs.any { it.startsWith("EntityPredicates.") || it.startsWith("EntitySelectors.") || ".EntityPredicates." in it }) {
                    val parentCall = call.parentNode.orElse(null) as? MethodCallExpr
                    val clsExpr = if (parentCall != null &&
                        parentCall.nameAsString in setOf("getEntitiesWithinAABB", "getEntitiesInAABBexcluding") &&
                        parentCall.arguments.isNotEmpty()
                    ) {
                        parentCall.getArgument(0) as? com.github.javaparser.ast.expr.ClassExpr
                    } else {
                        null
                    }
                    val varDeclType = call.findAncestor(com.github.javaparser.ast.body.VariableDeclarator::class.java).orElse(null)?.typeAsString
                    val wantsGuava = varDeclType != null &&
                        cu.imports.any { it.nameAsString == "com.google.common.base.Predicate" } &&
                        parentCall == null
                    if (clsExpr != null) {
                        val clsType = clsExpr.type.asString()
                        val joined = call.arguments.joinToString(" && ") { arg ->
                            val a = arg.toString()
                            when {
                                arg is com.github.javaparser.ast.expr.LambdaExpr || ("->" in a && "Predicate" !in a) ->
                                    "((java.util.function.Predicate<$clsType>) ($a)).test(modporterE)"
                                "EntityPredicates." in a || "EntitySelectors." in a -> "($a).test(modporterE)"
                                else -> "((java.util.function.Predicate<$clsType>) ($a)).test(modporterE)"
                            }
                        }
                        call.replace(StaticJavaParser.parseExpression("((java.util.function.Predicate<$clsType>) (modporterE -> $joined))"))
                    } else if (wantsGuava) {
                        val joined = call.arguments.joinToString(" && ") { arg ->
                            val a = arg.toString()
                            when {
                                arg is com.github.javaparser.ast.expr.LambdaExpr || ("->" in a && "Predicate" !in a) ->
                                    "((com.google.common.base.Predicate<net.minecraft.entity.Entity>) ($a)).apply(modporterE)"
                                "EntityPredicates." in a || "EntitySelectors." in a -> "($a).test(modporterE)"
                                else -> "($a).apply(modporterE)"
                            }
                        }
                        call.replace(StaticJavaParser.parseExpression("((com.google.common.base.Predicate<net.minecraft.entity.Entity>) (modporterE -> $joined))"))
                    } else {
                        val clsArgExpr = if (parentCall != null && parentCall.nameAsString == "getEntitiesWithinAABB" && parentCall.arguments.isNotEmpty()) {
                            parentCall.getArgument(0)
                        } else null
                        val hasGuavaPredImp = cu.imports.any { it.nameAsString == "com.google.common.base.Predicate" }
                        val joined = call.arguments.joinToString(" && ") { arg ->
                            val a = arg.toString()
                            val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull().orEmpty()
                            when {
                                "::" in a || arg is com.github.javaparser.ast.expr.LambdaExpr || ("->" in a && "Predicate" !in a) ->
                                    "((java.util.function.Predicate<net.minecraft.entity.Entity>) ($a)).test(modporterE)"
                                "EntityPredicates." in a || "EntitySelectors." in a -> "($a).test(modporterE)"
                                "com.google.common.base.Predicate" in aType || (hasGuavaPredImp && "Predicates." !in a && clsArgExpr != null) ->
                                    if (clsArgExpr != null) "($clsArgExpr.isInstance(modporterE) && ((com.google.common.base.Predicate) ($a)).apply(modporterE))"
                                    else "((com.google.common.base.Predicate) ($a)).apply(modporterE)"
                                else -> "($a).test(modporterE)"
                            }
                        }
                        call.replace(StaticJavaParser.parseExpression("((java.util.function.Predicate<net.minecraft.entity.Entity>) (modporterE -> $joined))"))
                    }
                    changed = true
                } else if (call.arguments.size == 1 && (argStrs[0].startsWith("EntityPredicates.") || argStrs[0].startsWith("EntitySelectors.") || ".EntityPredicates." in argStrs[0])) {
                    call.replace(StaticJavaParser.parseExpression("(${argStrs[0]})"))
                    changed = true
                }
            } else if (call.nameAsString == "forEach" && call.arguments.size == 1 && scopeStr != null) {
                val arg0 = call.getArgument(0)
                if (arg0 is com.github.javaparser.ast.expr.LambdaExpr || arg0 is com.github.javaparser.ast.expr.MethodReferenceExpr) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                    if (sType != null && sType.startsWith("it.unimi.dsi.fastutil.ints.")) {
                        call.setArgument(0, StaticJavaParser.parseExpression("(java.util.function.IntConsumer) ($arg0)"))
                        changed = true
                    }
                }
            } else if (call.nameAsString == "setHorseSaddled" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.replaceItemInInventory(400, (${call.getArgument(0)}) ? new net.minecraft.item.ItemStack(net.minecraft.item.Items.SADDLE) : net.minecraft.item.ItemStack.EMPTY)"))
                changed = true
            } else if (call.nameAsString in setOf("distanceSq", "getDistanceSq", "getDistance") && call.arguments.size == 3 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val tailIdent = scopeStr.substringAfterLast('.')
                val declLocalType = encMethod?.parameters?.firstOrNull { it.nameAsString == tailIdent }?.typeAsString
                    ?: encMethod?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        ?.firstOrNull { it.nameAsString == tailIdent }?.typeAsString
                val declFieldType = projectFieldTypeFqns[tailIdent]
                    ?: encCls?.let { projectFieldTypeFqns["${it.nameAsString}.$tailIdent"] }
                val blockPosSimples = setOf("BlockPos", "Vec3i", "Vector3i", "Mutable", "MutableBlockPos")
                val isBlockPos = sType?.substringBefore('<')?.substringAfterLast('.') in blockPosSimples ||
                    declLocalType?.substringBefore('<')?.substringAfterLast('.') in blockPosSimples ||
                    declFieldType?.substringBefore('<')?.substringAfterLast('.') in blockPosSimples ||
                    scopeStr.endsWith(".getPosition()") ||
                    ("pos" in scopeStr.lowercase() && "entity" !in sType.orEmpty().lowercase())
                if (call.nameAsString == "getDistance") {
                    val distCall = if (isBlockPos) {
                        "$scopeStr.distanceSq(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}, false)"
                    } else {
                        "$scopeStr.getDistanceSq(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"
                    }
                    call.replace(StaticJavaParser.parseExpression("Math.sqrt($distCall)"))
                    changed = true
                } else if (isBlockPos) {
                    call.setName("distanceSq")
                    call.addArgument("false")
                    changed = true
                }
            } else if (call.nameAsString == "attemptTeleport" && call.arguments.size == 3 && scopeStr != null) {
                call.addArgument("true")
                changed = true
            } else if (call.nameAsString == "isInsideOfMaterial" && call.arguments.size == 1 && scopeStr != null) {
                val mat = call.getArgument(0)
                call.replace(StaticJavaParser.parseExpression("($scopeStr.world.getBlockState(new net.minecraft.util.math.BlockPos($scopeStr.getPosX(), $scopeStr.getPosYEye(), $scopeStr.getPosZ())).getMaterial() == ($mat))"))
                changed = true
            } else if (call.nameAsString == "onLivingKnockBack" && call.arguments.size == 5 && scopeStr?.substringAfterLast('.') == "ForgeHooks") {
                call.arguments.removeAt(1)
                changed = true
            } else if (call.nameAsString == "knockBack" && call.arguments.size == 4 && scopeStr != null) {
                call.setName("applyKnockback")
                call.arguments.removeAt(0)
                changed = true
            } else if (call.nameAsString == "renderItem" && call.arguments.size == 3 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType?.endsWith("ItemRenderer") == true || scopeStr.lowercase().let { "itemrenderer" in it || "renderitem" in it }) {
                    val a0 = call.getArgument(0); val a1 = call.getArgument(1); val a2 = call.getArgument(2)
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$scopeStr.renderItem($a0, $a1, $a2, false, new com.mojang.blaze3d.matrix.MatrixStack(), net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource(), null, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY)"
                        )
                    )
                    changed = true
                }
            } else if (call.nameAsString == "putObject" && call.arguments.size == 2 &&
                scopeStr != null && (scopeStr.endsWith(".DISPENSE_BEHAVIOR_REGISTRY") || scopeStr == "DISPENSE_BEHAVIOR_REGISTRY")
            ) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.block.DispenserBlock.registerDispenseBehavior(${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString in setOf("setupFogColor", "setRenderOutlines", "disableLight", "enableLight") && call.arguments.size == 1 && scopeStr != null) {
                val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                    else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    changed = true
                }
            } else if (call.nameAsString == "setName" && call.arguments.size == 1) {
                val enc = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val inEnchantment = enc != null && enc.extendedTypes.any { "Enchantment" in it.nameAsString }
                val sType = scopeExpr?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
                if (inEnchantment && (scopeStr == null || scopeStr in setOf("this", "super")) || sType == "net.minecraft.enchantment.Enchantment") {
                    val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call) {
                        if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                        else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                        changed = true
                    } else if (scopeExpr != null) {
                        call.replace(scopeExpr.clone())
                        changed = true
                    }
                }
            } else if (call.nameAsString == "hasMetadata" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.resources.IResource" || "resource" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("true"))
                    changed = true
                }
            } else if (call.nameAsString == "getMetadata" && call.arguments.size == 1 && scopeStr != null) {
                val arg0 = call.getArgument(0)
                val argStr = arg0.toString()
                if (argStr == "\"texture\"") {
                    call.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.client.resources.data.TextureMetadataSection.SERIALIZER"))
                    changed = true
                } else if (argStr == "\"animation\"") {
                    call.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.client.resources.data.AnimationMetadataSection.SERIALIZER"))
                    changed = true
                } else if (arg0.isStringLiteralExpr || runCatching { arg0.calculateResolvedType().describe() }.getOrNull() == "java.lang.String") {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                    if (sType?.substringAfterLast('.') == "IResource" || "resource" in scopeStr.lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.getMetadataSection($scopeStr, $argStr)"))
                        changed = true
                    }
                }
            } else if (call.nameAsString == "reloadResourcePack" && call.arguments.size == 1 && scopeStr != null) {
                call.setName("addResourcePack")
                changed = true
            } else if (call.nameAsString == "uploadTextureImageAllocate" && call.arguments.size == 4 && scopeStr?.substringAfterLast('.') == "TextureUtil") {
                call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.uploadTextureImageAllocate(${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "setParticle" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.entity.EntityAreaEffectCloud", "net.minecraft.entity.AreaEffectCloudEntity") || "cloud" in scopeStr.lowercase()) {
                    call.setName("setParticleData")
                    changed = true
                }
            } else if (call.nameAsString == "clearRegionFileReferences" && call.arguments.isEmpty() && scopeStr?.substringAfterLast('.') == "RegionFileCache") {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.clearRegionFileReferences()"))
                changed = true
            } else if (call.nameAsString == "getChunkInputStream" && call.arguments.size == 3 && scopeStr?.substringAfterLast('.') == "RegionFileCache") {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getChunkInputStream(${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "getEntityClass" && call.arguments.isEmpty() && scopeStr != null && scopeStr != "this") {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == null || "EntityType" in sType || "EntityEntry" in sType || "entry" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getEntityClass($scopeStr)"))
                    changed = true
                }
            } else if (call.nameAsString == "isMapFeaturesEnabled" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.isMapFeaturesEnabled($scopeStr)"))
                changed = true
            } else if (call.nameAsString == "onInitialSpawn" && call.arguments.size == 2 && scopeStr != null && scopeStr != "super") {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.onInitialSpawn($scopeStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "getPathToXYZ" && call.arguments.size == 3 && scopeStr != null) {
                call.setName("pathfind")
                call.addArgument("0")
                changed = true
            } else if (call.nameAsString == "getPathToEntityLiving" && call.arguments.size == 1 && scopeStr != null) {
                call.setName("pathfind")
                call.addArgument("0")
                changed = true
            } else if (call.nameAsString == "toggleDoor" && call.arguments.size == 3 && scopeStr != null) {
                val w = call.getArgument(0); val p = call.getArgument(1); val o = call.getArgument(2)
                call.replace(StaticJavaParser.parseExpression("$scopeStr.openDoor($w, ($w).getBlockState($p), $p, $o)"))
                changed = true
            } else if (call.nameAsString == "getDimensionKey" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val declaredIWorld = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    ?.parameters?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }
                    ?.typeAsString?.substringAfterLast('.') == "IWorld"
                if (sType == "net.minecraft.world.IWorld" || declaredIWorld || scopeStr.endsWith(".getWorld()")) {
                    call.replace(StaticJavaParser.parseExpression("((($scopeStr) instanceof net.minecraft.world.World) ? ((net.minecraft.world.World) ($scopeStr)).getDimensionKey() : net.minecraft.world.World.OVERWORLD)"))
                    changed = true
                }
            } else if (call.nameAsString == "with" && call.arguments.size == 2 && scopeStr != null) {
                val propStr = call.getArgument(0).toString()
                val valStr = call.getArgument(1).toString()
                when {
                    propStr.endsWith("HugeMushroomBlock.VARIANT") || propStr.endsWith("BlockHugeMushroom.VARIANT") -> {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.BlockHugeMushroom.apply($scopeStr, $valStr)"))
                        changed = true
                    }
                    "BlockLeverEnumOrientation" in valStr && (propStr.endsWith(".HORIZONTAL_FACING") || propStr.endsWith(".FACING") || propStr == "HORIZONTAL_FACING" || propStr == "FACING") -> {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyBlockEnums.BlockLeverEnumOrientation.withLeverOrientation($scopeStr, $valStr)"))
                        changed = true
                    }
                }
            } else if (call.nameAsString == "getFacing" && call.arguments.isEmpty() && scopeExpr is MethodCallExpr &&
                scopeExpr.nameAsString == "get" && scopeExpr.arguments.size == 1 &&
                scopeExpr.getArgument(0).toString().let {
                    it.endsWith("LeverBlock.HORIZONTAL_FACING") || it.endsWith("BlockLever.HORIZONTAL_FACING") ||
                        it.endsWith("LeverBlock.FACING") || it.endsWith("BlockLever.FACING")
                }
            ) {
                call.replace(scopeExpr.clone())
                changed = true
            } else if (call.nameAsString == "get" && call.arguments.size == 1 && scopeStr != null &&
                call.getArgument(0).toString().let { it == "SkullBlock.FACING" || it.endsWith(".SkullBlock.FACING") || it == "BlockSkull.FACING" || it.endsWith(".BlockSkull.FACING") }
            ) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getSkullFacing($scopeStr)"))
                changed = true
            } else if (call.nameAsString == "setEntityId" && call.arguments.size == 1 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType in setOf("net.minecraft.world.spawner.AbstractSpawner", "net.minecraft.tileentity.MobSpawnerBaseLogic") ||
                    "spawner" in scopeStr.lowercase() || "logic" in scopeStr.lowercase()
                ) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setSpawnerEntityId($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "getClassFromName" && call.arguments.size == 1 && scopeStr?.substringAfterLast('.') == "EntityList") {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getEntityClassFromName(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "collidesWithAnyBlock" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("(!$scopeStr.hasNoCollisions(${call.getArgument(0)}))"))
                changed = true
            } else if (call.nameAsString == "getSeed" && call.arguments.isEmpty() && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == "net.minecraft.world.World" || sType == "net.minecraft.client.world.ClientWorld" || (sType == null && "world" in scopeStr.lowercase() && "server" !in scopeStr.lowercase() && "info" !in scopeStr.lowercase())) {
                    val isClientWorld = sType == "net.minecraft.client.world.ClientWorld" || ("Minecraft" in scopeStr && scopeStr.endsWith(".world")) || scopeStr == "mc.world"
                    val expr = if (isClientWorld) {
                        "((((Object) ($scopeStr)) instanceof net.minecraft.world.server.ServerWorld) ? ((net.minecraft.world.server.ServerWorld) (Object) ($scopeStr)).getSeed() : 0L)"
                    } else {
                        "((($scopeStr) instanceof net.minecraft.world.server.ServerWorld) ? ((net.minecraft.world.server.ServerWorld) ($scopeStr)).getSeed() : 0L)"
                    }
                    call.replace(StaticJavaParser.parseExpression(expr))
                    changed = true
                }
            } else if (call.nameAsString in setOf("withRotation", "withMirror") && call.arguments.size == 1 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.setName(if (call.nameAsString == "withRotation") "rotate" else "mirror")
                changed = true
            } else if (call.nameAsString == "setSkullRotation" && call.arguments.size == 1 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setSkullRotation($scopeStr, ${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "writeToNBT" && call.arguments.size == 1 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in projectTileFqns ||
                    sdkContext?.sourceIndex?.isSubtype(sType.orEmpty(), "net.minecraft.tileentity.TileEntity") == true ||
                    sdkContext?.sourceIndex?.isSubtype(sType.orEmpty(), "net.minecraft.tileentity.MobSpawnerBaseLogic") == true ||
                    sType in setOf(
                        "net.minecraft.tileentity.MobSpawnerBaseLogic",
                        "net.minecraft.world.spawner.AbstractSpawner",
                        "net.minecraft.tileentity.TileEntityMobSpawner",
                        "net.minecraft.tileentity.MobSpawnerTileEntity",
                    ) ||
                    sType?.substringAfterLast('.') in setOf("MobSpawnerBaseLogic", "AbstractSpawner", "MobSpawnerTileEntity", "TileEntityMobSpawner") ||
                    (sType == null && "spawner" in scopeStr.lowercase()) ||
                    "tile" in scopeStr.lowercase()
                ) {
                    call.setName("write")
                    changed = true
                }
            } else if (call.nameAsString == "preDraw" && call.arguments.size == 4 && scopeStr?.endsWith(".getUsage()") == true) {
                call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.preDrawVertexElement(${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "createParticle" && call.arguments.size >= 8 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == "net.minecraft.client.particle.IParticleFactory" || "factory" in scopeStr.lowercase()) {
                    val a0 = call.getArgument(0)
                    val unwrappedA0 = if (a0 is MethodCallExpr && a0.nameAsString == "getParticleID" && a0.arguments.isEmpty() && a0.scope.isPresent) {
                        a0.scope.get().toString()
                    } else a0.toString()
                    val rest = (1 until call.arguments.size).joinToString(", ") { call.getArgument(it).toString() }
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.createLegacyParticle($scopeStr, $unwrappedA0, $rest)"))
                    changed = true
                }
            } else if (call.nameAsString == "uploadTextureImage" && call.arguments.size == 2 && scopeStr?.substringAfterLast('.') == "TextureUtil") {
                call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.uploadTextureImage(${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "getStaticShaderLinkHelper" && call.arguments.isEmpty() && scopeStr?.substringAfterLast('.') == "ShaderLinkHelper") {
                call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.getStaticShaderLinkHelper()"))
                changed = true
            } else if (call.nameAsString == "setNewStaticShaderLinkHelper" && call.arguments.isEmpty() && scopeStr?.substringAfterLast('.') == "ShaderLinkHelper") {
                call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.setNewStaticShaderLinkHelper()"))
                changed = true
            } else if (call.nameAsString == "framebufferClear" && call.arguments.isEmpty() && scopeStr != null) {
                call.addArgument("net.minecraft.client.Minecraft.IS_RUNNING_ON_MAC")
                changed = true
            } else if (call.nameAsString == "handleCameraTransforms" && call.arguments.size == 3 && scopeStr?.substringAfterLast('.') == "ForgeHooksClient") {
                call.replace(StaticJavaParser.parseExpression("net.minecraftforge.client.ForgeHooksClient.handleCameraTransforms(new com.mojang.blaze3d.matrix.MatrixStack(), ${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "renderBlockBrightness" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.renderBlockBrightness($scopeStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "getResourceLocation" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType?.substringAfterLast('.') == "IResource" || "resource" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.getResourceLocation($scopeStr)"))
                    changed = true
                }
            } else if (call.nameAsString == "render" && call.arguments.size == 3 && scopeStr != null &&
                ("TileEntityRendererDispatcher" in scopeStr ||
                    (runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr))?.endsWith("TileEntityRendererDispatcher") == true)
            ) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.renderTileEntity(${call.getArgument(0)}, ${call.getArgument(1)}, new com.mojang.blaze3d.matrix.MatrixStack(), net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource())"))
                changed = true
            } else if (call.nameAsString == "renderEntityStatic" && call.arguments.size == 3 && scopeStr != null &&
                ("renderManager" in scopeStr.lowercase() || "getRenderManager()" in scopeStr ||
                    (runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr))?.substringAfterLast('.') in setOf("RenderManager", "EntityRendererManager"))
            ) {
                call.replace(
                    StaticJavaParser.parseExpression(
                        "$scopeStr.renderEntityStatic(${call.getArgument(0)}, 0.0D, 0.0D, 0.0D, 0.0F, ${call.getArgument(1)}, new com.mojang.blaze3d.matrix.MatrixStack(), net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource(), 15728880)"
                    )
                )
                changed = true
            } else if (call.nameAsString in setOf("renderEntity", "renderEntityStatic") && call.arguments.size in setOf(6, 7) && scopeStr != null &&
                ("renderManager" in scopeStr.lowercase() || "getRenderManager()" in scopeStr ||
                    (runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr))?.substringAfterLast('.') in setOf("RenderManager", "EntityRendererManager"))
            ) {
                val args6 = (0..5).joinToString(", ") { call.getArgument(it).toString() }
                call.replace(StaticJavaParser.parseExpression("$scopeStr.renderEntityStatic($args6, new com.mojang.blaze3d.matrix.MatrixStack(), net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource(), 15728880)"))
                changed = true
            } else if (call.nameAsString == "setLastLightningBolt" && call.arguments.size == 1 && scopeStr != null) {
                call.setName("setTimeLightningFlash")
                changed = true
            } else if (call.nameAsString == "setCanFloat" && call.arguments.size == 1 && scopeStr != null) {
                call.setName("setCanSwim")
                changed = true
            } else if (call.nameAsString == "getBiome" && call.arguments.isNotEmpty() && scopeExpr is MethodCallExpr &&
                scopeExpr.nameAsString == "getBiomeProvider" && scopeExpr.arguments.isEmpty() && scopeExpr.scope.isPresent
            ) {
                call.replace(StaticJavaParser.parseExpression("${scopeExpr.scope.get()}.getBiome(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "setRandomSeed" && call.arguments.size == 3 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setRandomSeed($scopeStr, ${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "getCollisionBoxes" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getCollisionBoxes($scopeStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "checkBlockCollision" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.checkBlockCollision($scopeStr, ${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "setLightFor" && call.arguments.size == 3 && scopeStr != null) {
                val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                    else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    changed = true
                }
            } else if (call.nameAsString in setOf("getHeight", "getHeightValue") && call.arguments.size == 2 && scopeStr != null &&
                "Heightmap" !in call.getArgument(0).toString()
            ) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == "net.minecraft.world.chunk.Chunk" || "chunk" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getTopBlockY(net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                } else {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getHeight(net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
            } else if (call.nameAsString == "getHeight" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isChunk = sType in setOf("net.minecraft.world.chunk.Chunk", "net.minecraft.world.chunk.IChunk") ||
                    (sType == null && "chunk" in scopeStr.lowercase())
                val isWorld = sType in setOf(
                    "net.minecraft.world.World",
                    "net.minecraft.world.server.ServerWorld",
                    "net.minecraft.client.world.ClientWorld",
                    "net.minecraft.world.IWorld",
                    "net.minecraft.world.IWorldReader",
                ) || (sType == null && "world" in scopeStr.lowercase())
                val aType = runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull()
                if (isChunk && (aType == null || "Heightmap" !in aType)) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getChunkHeight($scopeStr, net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE, ${call.getArgument(0)})"))
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    changed = true
                } else if (isWorld && (aType == null || "Heightmap" !in aType)) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getHeight(net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "getHeightMap" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getChunkHeightMap($scopeStr)"))
                changed = true
            } else if (call.nameAsString == "getBlockState" && call.arguments.size == 3 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType?.startsWith("net.minecraft.") == true ||
                    (sType == null && ("world" in scopeStr.lowercase() || "chunk" in scopeStr.lowercase()))
                ) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getBlockState(new net.minecraft.util.math.BlockPos(${call.arguments.joinToString(", ")}))"))
                    changed = true
                }
            } else if (call.nameAsString == "getChunk" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val evtParamNode = encMethod?.parameters?.firstOrNull { it.nameAsString == scopeStr }
                val evtParam = evtParamNode?.let { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) } ?: evtParamNode?.typeAsString.orEmpty()
                val parent = call.parentNode.orElse(null)
                val isIChunkMemberAccess =
                    (parent is MethodCallExpr && parent.scope.orElse(null) === call && parent.nameAsString in setOf(
                        "getPos", "getBlockState", "getFluidState", "getTileEntity", "setBlockState",
                        "getTopBlockY", "getHeightmap", "getBiomes", "getSections", "getStatus",
                        "getWorldForge", "setModified", "isModified", "getInhabitedTime", "setInhabitedTime",
                    )) ||
                        (parent is com.github.javaparser.ast.expr.FieldAccessExpr && parent.scope === call && parent.nameAsString in setOf("x", "z"))
                if (("ChunkEvent" in sType.orEmpty() || "ChunkEvent" in evtParam || "ChunkDataEvent" in sType.orEmpty() || "ChunkDataEvent" in evtParam) &&
                    !isIChunkMemberAccess &&
                    parent !is com.github.javaparser.ast.expr.CastExpr &&
                    parent !is com.github.javaparser.ast.expr.InstanceOfExpr
                ) {
                    val inNestedCallable = call.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isPresent ||
                        call.findAncestor(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)
                            .map { it.anonymousClassBody.isPresent }.orElse(false)
                    if (evtParamNode != null && encMethod?.typeAsString == "void" && !inNestedCallable) {
                        encMethod.body.ifPresent { body ->
                            val guardCheck = "$scopeStr.getChunk() instanceof net.minecraft.world.chunk.Chunk"
                            if (guardCheck !in body.toString()) {
                                body.addStatement(0, StaticJavaParser.parseStatement("if (!($guardCheck)) return;"))
                            }
                        }
                    }
                    call.replace(StaticJavaParser.parseExpression("((net.minecraft.world.chunk.Chunk) ($call))"))
                    changed = true
                }
            } else if (call.nameAsString == "getHitVec" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val evtParamNode = encMethod?.parameters?.firstOrNull { it.nameAsString == scopeStr }
                val evtParam = evtParamNode?.let { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) } ?: evtParamNode?.typeAsString.orEmpty()
                val parent = call.parentNode.orElse(null)
                if (("RightClickBlock" in sType.orEmpty() || "RightClickBlock" in evtParam) &&
                    !(parent is MethodCallExpr && parent.scope.orElse(null) === call && parent.nameAsString == "getHitVec")
                ) {
                    call.replace(StaticJavaParser.parseExpression("$call.getHitVec()"))
                    changed = true
                }
            } else if (call.nameAsString == "canBePlacedInWorld" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("($scopeStr != net.minecraft.fluid.Fluids.EMPTY)"))
                changed = true
            } else if (call.nameAsString == "getBlock" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.fluid.Fluid", "net.minecraftforge.fluids.Fluid") ||
                    scopeStr.endsWith(".getFluid()") ||
                    (sType == null && "fluid" in scopeStr.lowercase() && "state" !in scopeStr.lowercase())
                ) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getDefaultState().getBlockState().getBlock()"))
                    changed = true
                }
            } else if (call.nameAsString == "isRegistered" && call.arguments.size == 1 && scopeStr?.substringAfterLast('.') == "EntityList") {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.util.registry.Registry.ENTITY_TYPE.getOptional(${call.getArgument(0)}).isPresent()"))
                changed = true
            } else if (call.nameAsString == "writeBlockState" && call.arguments.size == 2 && scopeStr?.substringAfterLast('.') == "NBTUtil") {
                call.replace(StaticJavaParser.parseExpression("${call.getArgument(0)}.merge(net.minecraft.nbt.NBTUtil.writeBlockState(${call.getArgument(1)}))"))
                changed = true
            } else if (call.nameAsString in setOf("readNBT", "createNewByType") && call.arguments.size == 4 &&
                "NBTSizeTracker" in call.getArgument(3).toString()
            ) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.readNBTById(${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "readNBT" && call.arguments.size == 5 &&
                "NBTSizeTracker" in call.getArgument(4).toString()
            ) {
                call.replace(
                    StaticJavaParser.parseExpression(
                        "$compatPkg.ModporterLegacyWorldCompat.readNBTById(${call.getArgument(0)}, ${call.getArgument(2)}, ${call.getArgument(3)}, ${call.getArgument(4)})"
                    )
                )
                changed = true
            } else if (call.nameAsString == "containsKey" && call.arguments.size == 1 &&
                scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getProperties" && scopeExpr.arguments.isEmpty() &&
                scopeExpr.scope.isPresent && run {
                    val innerScope = scopeExpr.scope.get()
                    val innerType = runCatching { innerScope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, innerScope)
                    innerType != "com.mojang.authlib.GameProfile" &&
                        innerType?.endsWith(".GameProfile") != true &&
                        "profile" !in innerScope.toString().lowercase()
                }
            ) {
                call.replace(StaticJavaParser.parseExpression("${scopeExpr.scope.get()}.hasProperty(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "canEntitySpawn" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.canEntitySpawn($scopeStr, ${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "onBlockAdded" && call.arguments.size == 3 && scopeStr != null) {
                val stArg = call.getArgument(2)
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (scopeStr.endsWith(".getBlock()") ||
                    sType == "net.minecraft.block.Block" ||
                    sType in env.projectBlockFqns ||
                    sdkContext?.sourceIndex?.isSubtype(sType.orEmpty(), "net.minecraft.block.Block") == true
                ) {
                    call.replace(StaticJavaParser.parseExpression("$stArg.onBlockAdded(${call.getArgument(0)}, ${call.getArgument(1)}, net.minecraft.block.Blocks.AIR.getDefaultState(), false)"))
                } else {
                    call.addArgument("false")
                }
                changed = true
            } else if (call.nameAsString == "canPlaceBlockOnSide" && call.arguments.size == 3 && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getDefaultState().isValidPosition(${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "canPlaceBlockOnSide" && call.arguments.size >= 4 && scopeStr != null) {
                if (scopeExpr is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("this.getBlock().getDefaultState().isValidPosition(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                } else {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                    val isWorldScope = sType in setOf(
                        "net.minecraft.world.World",
                        "net.minecraft.world.IWorld",
                        "net.minecraft.world.IBlockReader",
                        "net.minecraft.world.server.ServerWorld",
                    ) || (sType == null && "world" in scopeStr.lowercase())
                    if (isWorldScope) {
                        call.replace(StaticJavaParser.parseExpression("${call.getArgument(0)}.getDefaultState().isValidPosition($scopeStr, ${call.getArgument(1)})"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("($scopeStr).getBlock().getDefaultState().isValidPosition(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    }
                    changed = true
                }
            } else if (call.nameAsString == "setReplacedBlock" && call.arguments.size == 1 && scopeStr != null) {
                val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                    else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    changed = true
                }
            } else if (call.nameAsString == "setIntegrity" && call.arguments.size == 1 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.clearProcessors().addProcessor(new net.minecraft.world.gen.feature.template.IntegrityProcessor(${call.getArgument(0)}))"))
                changed = true
            } else if (call.nameAsString == "setItemValues" && call.arguments.size == 2 && scopeStr != null) {
                val stackArg = call.getArgument(0)
                call.replace(
                    StaticJavaParser.parseExpression(
                        "$scopeStr.loadFromItemStack($stackArg, (($stackArg).getItem() instanceof net.minecraft.item.BannerItem ? ((net.minecraft.item.BannerItem) ($stackArg).getItem()).getColor() : net.minecraft.item.DyeColor.WHITE))"
                    )
                )
                changed = true
            } else if (call.nameAsString == "calculateIntercept" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.calculateIntercept($scopeStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                changed = true
            } else if (call.nameAsString == "getRepairItemStack" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("($scopeStr.getRepairMaterial().getMatchingStacks().length > 0 ? $scopeStr.getRepairMaterial().getMatchingStacks()[0] : net.minecraft.item.ItemStack.EMPTY)"))
                changed = true
            } else if (call.nameAsString == "getAdvancementManager" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isWorld = sType in setOf("net.minecraft.world.World", "net.minecraft.world.server.ServerWorld", "net.minecraft.world.WorldServer") ||
                    (sType == null && "world" in scopeStr.lowercase() && "connection" !in scopeStr.lowercase())
                if (isWorld) {
                    call.replace(StaticJavaParser.parseExpression("((($scopeStr) instanceof net.minecraft.world.server.ServerWorld) ? ((net.minecraft.world.server.ServerWorld) ($scopeStr)).getServer().getAdvancementManager() : null)"))
                    changed = true
                }
            } else if (call.nameAsString == "tick" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val encClientWorld = scopeStr in setOf("this", "super") &&
                    call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                        ?.extendedTypes?.any { it.nameAsString in setOf("WorldClient", "ClientWorld") } == true
                if (sType in setOf("net.minecraft.client.world.ClientWorld", "net.minecraft.client.multiplayer.WorldClient") ||
                    "proxyworld" in scopeStr.lowercase() ||
                    encClientWorld
                ) {
                    call.addArgument(StaticJavaParser.parseExpression("() -> true"))
                    changed = true
                }
            } else if (call.nameAsString == "handleUpdateTag" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (scopeStr in setOf("this", "super") || sType == "net.minecraft.tileentity.TileEntity" || sType in env.projectTileFqns || "tile" in scopeStr.lowercase()) {
                    val stateExpr = if (scopeStr in setOf("this", "super")) "this.getBlockState()" else "$scopeStr.getBlockState()"
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.handleUpdateTag($stateExpr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "isAirBlock" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val paramIsBlockReader = encMethod?.parameters?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString?.substringAfterLast('.') in setOf("IBlockReader", "IBlockAccess")
                val scopeMethodReturnsReader = (scopeExpr as? MethodCallExpr)?.nameAsString == "getBlockData" || sType in setOf("net.minecraft.world.IBlockReader", "net.minecraft.world.IBlockAccess")
                if (paramIsBlockReader || scopeMethodReturnsReader) {
                    val posArg = call.getArgument(0)
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getBlockState($posArg).isAir($scopeStr, $posArg)"))
                    changed = true
                }
            } else if (call.nameAsString in setOf("provideChunk", "loadChunk") && call.arguments.size == 2 && scopeStr != null) {
                if (scopeExpr is com.github.javaparser.ast.expr.SuperExpr) {
                    val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (encCls?.extendedTypes?.any {
                            it.nameAsString in setOf(
                                "ChunkProviderServer",
                                "ServerChunkProvider",
                                "ChunkProviderClient",
                                "ClientChunkProvider",
                                "AbstractChunkProvider",
                            )
                        } == true
                    ) {
                        call.replace(StaticJavaParser.parseExpression("super.getChunk(${call.getArgument(0)}, ${call.getArgument(1)}, true)"))
                        changed = true
                    }
                } else {
                    onNeedsWorldCompat()
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.provideChunk($scopeStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
            } else if (call.nameAsString == "isLoaded" && call.arguments.isEmpty() && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType?.substringAfterLast('.') == "Chunk" || "getChunk" in scopeStr) {
                    onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.isChunkLoaded($scopeStr)"))
                    changed = true
                }
            } else if (call.nameAsString == "doPreChunk" && call.arguments.size == 3 && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                onNeedsWorldCompat()
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.doPreChunk($scopeStr, ${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "invalidateBlockReceiveRegion" && call.arguments.size == 6 && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                onNeedsWorldCompat()
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.invalidateBlockReceiveRegion($scopeStr, ${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "read" && call.arguments.size == 3 && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType?.substringAfterLast('.') == "Chunk") {
                    onNeedsWorldCompat()
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.readChunkFromPacket($scopeStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
            } else if (call.nameAsString == "markBlockRangeForRenderUpdate" && call.arguments.size == 6 && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                onNeedsWorldCompat()
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.markBlockRangeForRenderUpdate($scopeStr, ${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "resetRelightChecks" && call.arguments.isEmpty() && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                onNeedsWorldCompat()
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.resetRelightChecks($scopeStr)"))
                changed = true
            } else if (call.nameAsString == "setSpawnPoint" && call.arguments.size == 1 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == null || "World" in sType || "world" in scopeStr.lowercase()) {
                    onNeedsWorldCompat()
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setSpawnPoint($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "setSkylightSubtracted" && call.arguments.size == 1 && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                onNeedsWorldCompat()
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setSkylightSubtracted($scopeStr, ${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString in setOf("getWorld", "getPos", "getCurrent") && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val isUseHoeEvent = sType == "net.minecraftforge.event.entity.player.UseHoeEvent" ||
                    encM?.parameters?.any { it.nameAsString == scopeStr.substringAfterLast('.') && "UseHoeEvent" in it.typeAsString } == true
                if (isUseHoeEvent) {
                    val getter = if (call.nameAsString == "getCurrent") "getItem" else call.nameAsString
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getContext().$getter()"))
                    changed = true
                }
            } else if (call.nameAsString == "checkNoEntityCollision" && call.arguments.size == 1 && scopeStr != null) {
                val a0 = call.getArgument(0)
                val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull().orEmpty()
                if (a0Type.endsWith("AxisAlignedBB") || ("entity" !in a0Type.lowercase() && ("bb" in a0.toString().lowercase() || "box" in a0.toString().lowercase() || "AxisAlignedBB" in a0.toString()))) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.checkNoEntityCollision(null, net.minecraft.util.math.shapes.VoxelShapes.create($a0))"))
                    changed = true
                }
            } else if (call.nameAsString == "getBlock" && call.arguments.size == 3 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == "net.minecraft.util.math.ChunkPos" || "chunkpos" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.BlockPos(($scopeStr).getXStart() + (${call.getArgument(0)}), (${call.getArgument(1)}), ($scopeStr).getZStart() + (${call.getArgument(2)}))"))
                    changed = true
                }
            } else if (call.nameAsString == "getStorage" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == "net.minecraft.world.chunk.ChunkSection" ||
                    sType?.contains("Cube") == true ||
                    "section" in scopeStr.lowercase() ||
                    "cube" in scopeStr.lowercase()
                ) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.wrapChunkSection($call)"))
                    changed = true
                }
            } else if (call.nameAsString == "rotateAround" && call.arguments.size == 1 && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val arg0 = call.getArgument(0)
                val arg0Type = runCatching { arg0.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, arg0)
                val arg0Str = arg0.toString()
                val isDirectionAxisArg = arg0Type in setOf("net.minecraft.util.Direction.Axis", "net.minecraft.util.EnumFacing.Axis") ||
                    "Direction.Axis" in arg0Str ||
                    "EnumFacing.Axis" in arg0Str ||
                    Regex("""\bAxis\.[XYZ]\b""").containsMatchIn(arg0Str)
                if (sType in setOf("net.minecraft.util.Direction", "net.minecraft.util.EnumFacing") ||
                    (sType == null && isDirectionAxisArg)
                ) {
                    onNeedsWorldCompat()
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.rotateAround($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "getDisplayNameString" && call.arguments.isEmpty() && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("$scopeStr.getDisplayName().getString()"))
                changed = true
            } else if (call.nameAsString in setOf("getEnableSnow", "getWaterColorMultiplier", "getDefaultTemperature") && call.arguments.isEmpty() && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType == null && "biome" in scopeStr.lowercase() || sType?.substringAfterLast('.') == "Biome") {
                    val rep = when (call.nameAsString) {
                        "getEnableSnow" -> "(($scopeStr).getPrecipitation() == net.minecraft.world.biome.Biome.RainType.SNOW)"
                        "getWaterColorMultiplier" -> "($scopeStr).getWaterColor()"
                        else -> "($scopeStr).getTemperature()"
                    }
                    call.replace(StaticJavaParser.parseExpression(rep))
                    changed = true
                }
            } else if (call.nameAsString in setOf("getColor", "getDensity", "getViscosity", "getLuminosity", "getTemperature", "isGaseous") &&
                call.arguments.isEmpty() && scopeStr != null && "getAttributes(" !in scopeStr
            ) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val isFluidType = sType in setOf(
                    "net.minecraft.fluid.Fluid",
                    "net.minecraft.fluid.FlowingFluid",
                    "net.minecraftforge.fluids.Fluid",
                    "net.minecraftforge.fluids.ForgeFlowingFluid",
                    "net.minecraftforge.fluids.ForgeFlowingFluid.Source",
                    "net.minecraftforge.fluids.ForgeFlowingFluid.Flowing",
                ) || (sType != null && (sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.fluid.Fluid") == true ||
                    sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraftforge.fluids.Fluid") == true))
                if (isFluidType) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getAttributes().${call.nameAsString}()"))
                    changed = true
                }
            } else if (call.nameAsString == "appendSibling" && call.arguments.size == 1 && scopeStr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val sSimple = sType?.substringAfterLast('.')
                if (sSimple in setOf("ITextComponent", "IFormattableTextComponent", "StringTextComponent", "TranslationTextComponent", "TextComponent") ||
                    (sType == null && ("textcomponent" in scopeStr.lowercase() || "appendSibling(" in scopeStr))
                ) {
                    onNeedsWorldCompat()
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.appendSibling($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "onCropsGrowPost" && call.arguments.size == 4 && scopeStr?.substringAfterLast('.') == "ForgeHooks") {
                call.arguments.removeAt(3)
                changed = true
            } else if (call.nameAsString == "setHarvestLevel" && call.arguments.size in setOf(2, 3) && scopeStr != null && scopeStr != "super") {
                val isTwoArgStringTool = call.arguments.size == 2 && (
                    call.getArgument(0).isStringLiteralExpr ||
                        runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull() == "java.lang.String"
                    )
                if (call.arguments.size == 3 || isTwoArgStringTool) {
                    val parentStmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    if (parentStmt != null && parentStmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        parentStmt.remove()
                        changed = true
                    }
                }
            } else if (call.nameAsString == "put" && call.arguments.size == 2 &&
                scopeExpr is FieldAccessExpr && scopeExpr.nameAsString in setOf("renderers", "entityRenderMap")
            ) {
                val a0 = call.getArgument(0)
                val isClassKey = a0 is com.github.javaparser.ast.expr.ClassExpr ||
                    (runCatching { a0.calculateResolvedType().describe() }.getOrNull()?.startsWith("java.lang.Class") == true)
                if (isClassKey) {
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.putEntityRenderer(${scopeExpr.scope}, $a0, ${call.getArgument(1)})"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
            } else if (call.nameAsString == "orNull" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val importsGuavaOptional = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "com.google.common.base.Optional" }
                val isMigratedVanillaOptionalCall = scopeExpr is MethodCallExpr && (
                    scopeExpr.nameAsString == "parseValue" ||
                        "dataManager" in scopeStr ||
                        "getDataManager" in scopeStr ||
                        (scopeExpr.scope.isPresent && run {
                            val recvT = runCatching { scopeExpr.scope.get().calculateResolvedType().describe() }.getOrNull()
                                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr.scope.get())
                            recvT != null && (recvT.startsWith("net.minecraft.") || recvT.startsWith("net.minecraftforge."))
                        })
                    )
                val isGuavaOptional = !isMigratedVanillaOptionalCall && (
                    sType?.startsWith("com.google.common.base.Optional") == true ||
                        (sType == null && importsGuavaOptional && "dataManager" !in scopeStr && "getDataManager" !in scopeStr)
                    )
                if (!isGuavaOptional) {
                    call.setName("orElse")
                    call.addArgument("null")
                    changed = true
                }
            } else if (call.nameAsString in setOf("getRegistryName", "setRegistryName") && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val declTypeStr = encMethod?.parameters?.firstOrNull { it.nameAsString == scopeStr }?.type?.asString()
                    ?: encMethod?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == scopeStr }?.type?.asString()
                val isRecipeTypeVar = declTypeStr != null && encMethod?.typeParameters?.any { tp ->
                    tp.nameAsString == declTypeStr && tp.typeBound.any { b -> ("IRecipe" in b.asString() || "ICraftingRecipe" in b.asString()) && "Serializer" !in b.asString() }
                } == true
                val isRecipeScope = (sType != null && ("IRecipe" in sType || "ICraftingRecipe" in sType) && "Serializer" !in sType) ||
                    (declTypeStr != null && ("IRecipe" in declTypeStr || "ICraftingRecipe" in declTypeStr) && "Serializer" !in declTypeStr) ||
                    isRecipeTypeVar
                if (isRecipeScope && call.nameAsString == "getRegistryName" && call.arguments.isEmpty()) {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getRecipeRegistryName($scopeStr)"))
                    changed = true
                } else if (isRecipeScope && call.nameAsString == "setRegistryName" && call.arguments.size == 1) {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setRecipeRegistryName($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "drain" && call.arguments.size == 3 && scopeStr != null) {
                val a2 = call.getArgument(2)
                val a2Str = a2.toString()
                val a2Type = runCatching { a2.calculateResolvedType().describe() }.getOrNull()
                if (a2Str in setOf("true", "false") || a2Type == "boolean") {
                    val act = when (a2Str) {
                        "true" -> "net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE"
                        "false" -> "net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE"
                        else -> "(($a2Str) ? net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE : net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE)"
                    }
                    call.setArgument(2, StaticJavaParser.parseExpression(act))
                    changed = true
                }
            } else if (call.nameAsString == "getDrops" && call.arguments.size in setOf(4, 5) && scopeStr != null && scopeStr !in setOf("this", "super")) {
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                if (call.arguments.size == 4) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getBlockDrops($scopeStr, ${call.arguments.joinToString(", ")})"))
                } else {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.collectBlockDrops(${call.getArgument(0)}, $scopeStr, ${call.arguments.drop(1).joinToString(", ")})"))
                }
                changed = true
            } else if (call.nameAsString == "canSilkHarvest" && call.arguments.size == 4 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.replace(StaticJavaParser.parseExpression("(!(${call.getArgument(2)}).isAir())"))
                changed = true
            } else if (call.nameAsString == "canCollideCheck" && call.arguments.size == 2 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.replace(StaticJavaParser.parseExpression("(!(${call.getArgument(0)}).isAir())"))
                changed = true
            } else if (call.nameAsString == "getUseNeighborBrightness" && call.arguments.size == 1 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                call.replace(StaticJavaParser.parseExpression("false"))
                changed = true
            } else if (call.nameAsString in setOf("isFullBlock", "isFullCube", "isNormalCube", "isTopSolid", "causesSuffocation") &&
                call.arguments.size == 1 && scopeStr != null && scopeStr !in setOf("this", "super")
            ) {
                call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).isSolid()"))
                changed = true
            } else if (call.nameAsString == "blocksLight" && call.arguments.isEmpty() && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.block.material.Material" || ".getMaterial()" in scopeStr || "material" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.isOpaque()"))
                    changed = true
                }
            } else if (call.nameAsString == "isTranslucent" && call.arguments.isEmpty() && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.block.BlockState" || "state" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.propagatesSkylightDown(net.minecraft.world.EmptyBlockReader.INSTANCE, net.minecraft.util.math.BlockPos.ZERO)"))
                    changed = true
                }
            } else if (call.nameAsString == "getRenderLayer" && call.arguments.isEmpty() && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.block.Block" || sType in env.projectBlockFqns || "block" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderType.getSolid()"))
                    changed = true
                }
            } else if (call.nameAsString == "isReplaceableOreGen" && call.arguments.size == 4 && scopeStr != null) {
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.isReplaceableOreGen($scopeStr, ${call.arguments.joinToString(", ")})"))
                changed = true
            } else if (call.nameAsString == "isFoliage" && call.arguments.size == 2 && scopeStr != null) {
                call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).getBlockState(${call.getArgument(1)}).isIn(net.minecraft.tags.BlockTags.LEAVES)"))
                changed = true
            } else if (call.nameAsString == "isEmpty" && call.arguments.isEmpty() && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraft.nbt.INBT") {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.isNbtEmpty($scopeStr)"))
                    changed = true
                }
            } else if (call.nameAsString == "getTempCategory" && call.arguments.isEmpty() && scopeStr != null) {
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getBiomeTempCategory($scopeStr)"))
                changed = true
            } else if (call.nameAsString == "getPrecipitationHeight" && call.arguments.size == 1 && scopeStr != null && scopeStr !in setOf("this", "super")) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val pArg = call.getArgument(0)
                if (sType == "net.minecraft.world.chunk.Chunk" || ("chunk" in scopeStr.lowercase() && "world" !in scopeStr.lowercase())) {
                    call.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.BlockPos(($pArg).getX(), $scopeStr.getTopBlockY(net.minecraft.world.gen.Heightmap.Type.MOTION_BLOCKING, ($pArg).getX(), ($pArg).getZ()), ($pArg).getZ())"))
                    changed = true
                } else if (sType == null || "World" in sType || "world" in scopeStr.lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getHeight(net.minecraft.world.gen.Heightmap.Type.MOTION_BLOCKING, $pArg)"))
                    changed = true
                }
            } else if (call.nameAsString in setOf("getThunderTime", "getRainTime", "getCleanWeatherTime") && call.arguments.isEmpty() && scopeStr != null) {
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.${call.nameAsString}($scopeStr)"))
                changed = true
            } else if (call.nameAsString == "checkForAdjacentChests" && call.arguments.isEmpty()) {
                val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    stmt.remove()
                    changed = true
                }
            } else if (call.nameAsString == "putObject" && call.arguments.size == 2 && scopeStr != null && "getModelRegistry()" in scopeStr) {
                call.setName("put")
                changed = true
            } else if (call.nameAsString == "getHarvestTool" && call.arguments.size == 1 && scopeStr != null) {
                val p = call.parentNode.orElse(null)
                val expectsString = (p is com.github.javaparser.ast.body.VariableDeclarator && p.typeAsString.substringAfterLast('.') == "String") ||
                    (p is com.github.javaparser.ast.stmt.ReturnStmt && call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)?.typeAsString == "String")
                if (expectsString) {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getHarvestToolName($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "getHarvestLevel" && call.arguments.size == 4 && scopeStr != null) {
                val a1 = call.getArgument(1)
                val a1Type = runCatching { a1.calculateResolvedType().describe() }.getOrNull()
                if (a1Type == "java.lang.String" || a1.isStringLiteralExpr || (a1Type == null && "ToolType" !in a1.toString())) {
                    call.setArgument(1, StaticJavaParser.parseExpression("net.minecraftforge.common.ToolType.get($a1)"))
                    changed = true
                }
            } else if (call.nameAsString == "getFlammability" && call.arguments.size == 1 && scopeStr?.substringAfterLast('.') in setOf("FIRE", "Blocks.FIRE")) {
                call.replace(StaticJavaParser.parseExpression("((net.minecraft.block.FireBlock) $scopeStr).getFlammability((${call.getArgument(0)}).getDefaultState(), net.minecraft.world.EmptyBlockReader.INSTANCE, net.minecraft.util.math.BlockPos.ZERO, net.minecraft.util.Direction.UP)"))
                changed = true
            } else if (call.nameAsString == "getEncouragement" && call.arguments.size == 1 && scopeStr?.substringAfterLast('.') in setOf("FIRE", "Blocks.FIRE")) {
                call.replace(StaticJavaParser.parseExpression("((net.minecraft.block.FireBlock) $scopeStr).getFireSpreadSpeed((${call.getArgument(0)}).getDefaultState(), net.minecraft.world.EmptyBlockReader.INSTANCE, net.minecraft.util.math.BlockPos.ZERO, net.minecraft.util.Direction.UP)"))
                changed = true
            } else if (call.nameAsString == "getToolMaterialName" && call.arguments.isEmpty() && scopeStr != null) {
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getToolMaterialName($scopeStr)"))
                changed = true
            } else if (call.nameAsString == "getNamedIdFrom" && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') in setOf("ItemMonsterPlacer", "ForgeSpawnEggItem", "SpawnEggItem")
            ) {
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getSpawnEggEntityId(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "getChunkInstance" && call.arguments.isEmpty() && scopeStr != null) {
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getWatchedChunk($scopeStr)"))
                changed = true
            } else if (call.nameAsString == "cast" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val capDeclType = encM?.parameters?.firstOrNull { it.nameAsString == scopeStr }?.typeAsString
                    ?: encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == scopeStr }?.typeAsString
                if (sType?.startsWith("net.minecraftforge.common.capabilities.Capability") == true ||
                    capDeclType?.startsWith("Capability") == true ||
                    "CAPABILITY" in scopeStr.uppercase()
                ) {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.castCapability($scopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
            } else if (call.nameAsString == "setParticleTextureIndex" && call.arguments.size == 1) {
                val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    stmt.remove()
                    changed = true
                }
            } else if (call.nameAsString == "getCelestialAngle" && call.arguments.size == 1 && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType?.endsWith("World") == true || "world" in scopeStr.lowercase()) {
                    call.setName("getCelestialAngleRadians")
                    changed = true
                }
            } else if (call.nameAsString == "getPlayer" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                if (sType == "net.minecraftforge.event.world.BlockEvent.EntityPlaceEvent" || "placeEvent" in scopeStr) {
                    call.setName("getEntity")
                    changed = true
                }
            } else if (call.nameAsString == "sendPacket" && call.arguments.size == 1) {
                val arg0 = call.getArgument(0) as? ObjectCreationExpr
                if (arg0 != null && arg0.type.nameAsString in setOf("SPacketUseBed", "SUseBedPacket")) {
                    val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call) {
                        stmt.remove()
                        cu.imports.removeIf { it.nameAsString.endsWith(".SPacketUseBed") || it.nameAsString.endsWith(".SUseBedPacket") }
                        changed = true
                    }
                }
            } else if (call.nameAsString == "getPotionFromResourceLocation" && call.arguments.size == 1 &&
                scopeStr?.substringAfterLast('.') in setOf("Potion", "Effect")
            ) {
                env.onNeedsWorldCompat()
                cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getEffectByLocation(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "getNameOfLastSection" && call.arguments.isEmpty() && scopeStr != null) {
                val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scopeExpr)
                if (sType in setOf("net.minecraft.profiler.Profiler", "net.minecraft.profiler.IProfiler") || "profiler" in scopeStr.lowercase()) {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getProfilerSectionName($scopeStr)"))
                    changed = true
                }
            } else if (call.nameAsString in setOf("getGrassColor", "getGrassColorAtPos", "getFoliageColor", "getFoliageColorAtPos", "getWaterColor", "getWaterColorAtPos") &&
                call.arguments.size == 2 &&
                scopeStr?.substringAfterLast('.') in setOf("BiomeColors", "BiomeColorHelper")
            ) {
                val a0 = call.getArgument(0)
                val a0Str = a0.toString()
                val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, a0)
                val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val declParam = encM?.parameters?.firstOrNull { it.nameAsString == a0Str }?.typeAsString
                val needsReaderAdapter = a0Type in setOf("net.minecraft.world.IBlockReader", "net.minecraft.world.IBlockAccess") ||
                    declParam in setOf("IBlockReader", "IBlockAccess") ||
                    a0Str == "null"
                if (needsReaderAdapter) {
                    val helperName = when {
                        "Grass" in call.nameAsString -> "getGrassColor"
                        "Foliage" in call.nameAsString -> "getFoliageColor"
                        else -> "getWaterColor"
                    }
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.$helperName($a0Str, ${call.getArgument(1)})"))
                    changed = true
                }
            } else if (call.nameAsString == "registerPotionAttributeModifier" && call.arguments.size == 4 && scopeStr != null) {
                call.replace(
                    StaticJavaParser.parseExpression(
                        "$scopeStr.addAttributesModifier(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}, net.minecraft.entity.ai.attributes.AttributeModifier.Operation.byId(${call.getArgument(3)}))"
                    )
                )
                changed = true
            } else if (call.nameAsString in setOf("getX", "getY", "getZ") && call.arguments.isEmpty() && scopeStr != null) {
                val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val evtType = encM?.parameters?.firstOrNull { it.nameAsString == scopeStr }?.typeAsString.orEmpty()
                if ("RenderLivingEvent" in evtType) {
                    val posMethod = "getPos" + call.nameAsString.removePrefix("get")
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getEntity().$posMethod()"))
                    changed = true
                }
            }
            if (call.findCompilationUnit().isPresent &&
                call.nameAsString in setOf("with", "withProperty") &&
                call.arguments.size == 2 &&
                call.getArgument(0).toString().substringAfterLast('.') in setOf("AXIS", "LOG_AXIS")
            ) {
                val arg1 = call.getArgument(1)
                val a1Str = arg1.toString()
                val a1Type = runCatching { arg1.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, arg1)
                val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                val encCls = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val a1Root = a1Str.substringBefore('[').substringBefore('.').trim()
                val declType = encM?.parameters?.firstOrNull { it.nameAsString == a1Root }?.typeAsString
                    ?: encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == a1Root }?.typeAsString
                    ?: encCls?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == a1Root }?.typeAsString
                val isBlockLogEnumAxis = (a1Type?.endsWith("BlockLogEnumAxis") == true || "BlockLogEnumAxis" in a1Str) ||
                    (declType != null && "BlockLogEnumAxis" in declType)
                val alreadyDirectionAxis = a1Type?.endsWith("Direction.Axis") == true ||
                    (declType != null && declType.endsWith("Axis") && "BlockLogEnumAxis" !in declType && "EnumAxis" !in declType)
                if (!a1Str.endsWith(".toAxis()") && isBlockLogEnumAxis && !alreadyDirectionAxis) {
                    call.setArgument(1, StaticJavaParser.parseExpression("($a1Str).toAxis()"))
                    changed = true
                }
            }
            if (!call.findCompilationUnit().isPresent) continue
            val cScope = call.scope.orElse(null)
            val cScopeStr = cScope?.toString()
            when (call.nameAsString) {
                "disableLightmap", "enableLightmap" -> if (call.arguments.isEmpty() && cScopeStr != null &&
                    (cScopeStr.endsWith(".gameRenderer") || cScopeStr.endsWith(".entityRenderer") || cScopeStr == "gameRenderer" || cScopeStr == "entityRenderer")
                ) {
                    call.replace(StaticJavaParser.parseExpression("$cScopeStr.getLightTexture().${call.nameAsString}()"))
                    changed = true
                }
                "projectViewFromEntity" -> if (call.arguments.size == 2 && cScopeStr?.substringAfterLast('.') in setOf("ActiveRenderInfo", "ActiveRenderHelper")) {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.projectViewFromEntity(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getLightBrightness" -> if (call.arguments.size == 1 && cScopeStr != null) {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getLightBrightness($cScopeStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "checkNoEntityCollision" -> if (call.arguments.size == 2 && cScopeStr != null) {
                    val a0Type = runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull()
                    if (a0Type == null || "AxisAlignedBB" in a0Type || "BoundingBox" in call.getArgument(0).toString()) {
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.checkNoEntityCollision($cScopeStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "getAmbientOcclusionLightValue" -> if (call.arguments.isEmpty() && cScopeStr != null) {
                    call.addArgument(StaticJavaParser.parseExpression("net.minecraft.world.EmptyBlockReader.INSTANCE"))
                    call.addArgument(StaticJavaParser.parseExpression("net.minecraft.util.math.BlockPos.ZERO"))
                    changed = true
                }
                "getLiquidHeight" -> if (call.arguments.size == 3 && cScopeStr?.substringAfterLast('.') in setOf("BlockLiquid", "FlowingFluidBlock")) {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getLiquidHeight(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "getOptionOrdinalValue" -> if (call.arguments.size == 1 && cScopeStr != null && "REALMS_NOTIFICATIONS" in call.getArgument(0).toString()) {
                    call.replace(StaticJavaParser.parseExpression("$cScopeStr.realmsNotifications"))
                    changed = true
                }
                "translateToLocalFormatted", "translateToLocal" -> if (call.arguments.isNotEmpty() && cScopeStr?.substringAfterLast('.') == "I18n") {
                    call.replace(StaticJavaParser.parseExpression("new net.minecraft.util.text.TranslationTextComponent(${call.arguments.joinToString(", ")}).getString()"))
                    changed = true
                }
                "getKeyCode" -> if (call.arguments.isEmpty() && cScope != null) {
                    val sType = runCatching { cScope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, cScope)
                    val p = call.parentNode.orElse(null)
                    val inSetKeyBindState = p is MethodCallExpr && p.nameAsString == "setKeyBindState" && p.arguments.firstOrNull() === call
                    if (sType?.endsWith("KeyBinding") == true || cScopeStr.orEmpty().uppercase() == cScopeStr.orEmpty() || "key" in cScopeStr.orEmpty().lowercase()) {
                        if (inSetKeyBindState) {
                            call.replace(StaticJavaParser.parseExpression("$cScopeStr.getKey()"))
                        } else {
                            call.replace(StaticJavaParser.parseExpression("$cScopeStr.getKey().getKeyCode()"))
                        }
                        changed = true
                    }
                }
                "ungrabMouseCursor", "grabMouseCursor" -> if (call.arguments.isEmpty() && cScope != null) {
                    val sType = runCatching { cScope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, cScope)
                    if (sType?.endsWith("MouseHelper") == true || cScopeStr?.endsWith("mouseHelper") == true || cScopeStr == "mouseHelper") {
                        call.setName(if (call.nameAsString == "ungrabMouseCursor") "ungrabMouse" else "grabMouse")
                        changed = true
                    }
                }
                "addPropertyOverride" -> if (call.arguments.size == 2 && cScope != null && cScope !is com.github.javaparser.ast.expr.ThisExpr) {
                    val getterExpr = call.getArgument(1).clone()
                    if (getterExpr is ObjectCreationExpr &&
                        getterExpr.type.nameAsString.substringAfterLast('.') in setOf("IItemPropertyGetter", "IItemPropertyOverride")
                    ) {
                        getterExpr.setType(StaticJavaParser.parseClassOrInterfaceType("$distCompatPkg.ModporterLegacyDistCompat.LegacyItemPropertyGetter"))
                        getterExpr.anonymousClassBody.ifPresent { bodyDecls ->
                            for (decl in bodyDecls) {
                                val md = decl as? com.github.javaparser.ast.body.MethodDeclaration ?: continue
                                if (md.nameAsString == "call") md.setName("apply")
                                for (p in md.parameters) {
                                    if (p.typeAsString.substringAfterLast('.') in setOf("ClientWorld", "WorldClient")) {
                                        p.setType("net.minecraft.world.World")
                                    }
                                }
                            }
                        }
                    } else if (getterExpr is com.github.javaparser.ast.expr.LambdaExpr) {
                        for (p in getterExpr.parameters) {
                            if (p.typeAsString.substringAfterLast('.') in setOf("ClientWorld", "WorldClient")) {
                                p.setType("net.minecraft.world.World")
                            }
                        }
                    }
                    call.replace(StaticJavaParser.parseExpression("$distCompatPkg.ModporterLegacyDistCompat.registerItemPropertyOverride($cScopeStr, ${call.getArgument(0)}, $getterExpr)"))
                    onNeedsDistCompat()
                    cu.addImport("$distCompatPkg.ModporterLegacyDistCompat")
                    if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString.substringAfterLast('.') == "IItemPropertyGetter" }) {
                        cu.imports.removeIf { it.nameAsString == "net.minecraft.item.IItemPropertyGetter" }
                    }
                    changed = true
                }
            }
        }
        // Method references (`NBTTagList::appendTag` -> `...::add`, `LivingEntity::isNonBoss` -> `LivingEntity::canChangeDimension`)
        for (mr in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).toList()) {
            if (mr.findCompilationUnit().isEmpty) continue
            when (mr.identifier) {
                "appendTag" -> {
                    mr.identifier = "add"
                    changed = true
                }
                else -> {
                    val scopeStr = mr.scope.toString()
                    val ownerFqn = runCatching { mr.scope.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                        ?: Forge1122TypeAndMemberMap.fqnRenames[scopeStr]
                        ?: scopeStr.takeIf { '.' in it }
                        ?: env.originalImportedBySimple[scopeStr]
                    val mapped = if (ownerFqn != null) {
                        val candidates = if (sdkContext != null) sdkContext.sourceIndex.ancestors(ownerFqn) else listOf(ownerFqn)
                        candidates.firstNotNullOfOrNull { owner ->
                            Forge1122TypeAndMemberMap.methodRenamesByOwner[owner to mr.identifier]
                        }
                    } else null
                    if (mapped != null && mapped != mr.identifier) {
                        mr.identifier = mapped
                        changed = true
                    } else if (mr.identifier == "isNonBoss" && scopeStr.substringAfterLast('.') in setOf("Entity", "LivingEntity", "EntityLivingBase", "EntityLiving", "MobEntity")) {
                        mr.identifier = "canChangeDimension"
                        changed = true
                    }
                }
            }
        }
        // Wrap bare `ParticleTypes.BLOCK` / `ParticleTypes.ITEM_CRACK` in addParticle/spawnParticle calls into BlockParticleData/ItemParticleData
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString in setOf("addParticle", "spawnParticle") && call.arguments.isNotEmpty()) {
                for (i in 0..minOf(1, call.arguments.size - 1)) {
                    val aStr = call.getArgument(i).toString().trim()
                    val tail = aStr.substringAfterLast('.')
                    val isParticleEnum = aStr.startsWith("ParticleTypes.") ||
                        aStr.startsWith("EnumParticleTypes.") ||
                        aStr.startsWith("net.minecraft.particles.ParticleTypes.") ||
                        aStr.startsWith("net.minecraft.util.EnumParticleTypes.")
                    if (isParticleEnum && tail in setOf("BLOCK", "BLOCK_CRACK")) {
                        call.setArgument(i, StaticJavaParser.parseExpression("new net.minecraft.particles.BlockParticleData(net.minecraft.particles.ParticleTypes.BLOCK, net.minecraft.block.Blocks.STONE.getDefaultState())"))
                        changed = true
                    } else if (isParticleEnum && tail == "ITEM_CRACK") {
                        call.setArgument(i, StaticJavaParser.parseExpression("new net.minecraft.particles.ItemParticleData(net.minecraft.particles.ParticleTypes.ITEM, new net.minecraft.item.ItemStack(net.minecraft.item.Items.STONE))"))
                        changed = true
                    }
                }
            }
        }
        // Replace legacy reflective `Entity.setSize` ("func_70105_a") wrappers with reflection-free ModporterLegacyWorldCompat.setEntitySize
        val entitySetSizeWrappers = LinkedHashMap<String, MutableList<com.github.javaparser.ast.body.VariableDeclarator>>()
        for (vd in cu.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
            val initStr = vd.initializer.orElse(null)?.toString() ?: continue
            if ("\"func_70105_a\"" in initStr && ("\"setSize\"" in initStr || "Entity.class" in initStr)) {
                entitySetSizeWrappers.getOrPut(vd.nameAsString) { mutableListOf() }.add(vd)
            }
        }
        if (entitySetSizeWrappers.isNotEmpty()) {
            val wrapperNames = entitySetSizeWrappers.keys.toSet()
            var rewroteInvoke = false
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                if (call.nameAsString == "invoke" && call.arguments.size == 3 &&
                    call.scope.orElse(null)?.toString()?.substringAfterLast('.') in wrapperNames
                ) {
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$compatPkg.ModporterLegacyWorldCompat.setEntitySize(${call.getArgument(0)}, (float) (${call.getArgument(1)}), (float) (${call.getArgument(2)}))"
                        )
                    )
                    rewroteInvoke = true
                    changed = true
                }
            }
            if (rewroteInvoke) {
                for ((wName, decls) in entitySetSizeWrappers) {
                    val remainingUses = cu.types.sumOf { t ->
                        t.findAll(NameExpr::class.java).count { it.nameAsString == wName } +
                            t.findAll(FieldAccessExpr::class.java).count { it.nameAsString == wName }
                    }
                    if (remainingUses == 0) {
                        for (vd in decls) {
                            val parentDecl = vd.parentNode.orElse(null)
                            if (parentDecl is com.github.javaparser.ast.body.FieldDeclaration && parentDecl.variables.size == 1) {
                                parentDecl.remove()
                            } else if (parentDecl is com.github.javaparser.ast.expr.VariableDeclarationExpr && parentDecl.variables.size == 1) {
                                parentDecl.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { it.remove() }
                            } else {
                                vd.remove()
                            }
                        }
                    }
                }
                val bodyText = cu.types.joinToString("\n") { it.toString() }
                cu.imports.removeIf { imp ->
                    val simple = imp.name.identifier
                    "Reflection" in simple && !Regex("""\b${Regex.escape(simple)}\b""").containsMatchIn(bodyText)
                }
            }
        }

        return changed
    }

    private fun rewriteCommonApiFieldsAndStructure(env: CommonApiEnv): Boolean {
        val cu = env.cu
        val metadata = env.metadata
        val sdkContext = env.sdkContext
        val compatPkg = env.compatPkg
        val modelCompatPkg = env.modelCompatPkg
        val distCompatPkg = env.distCompatPkg
        val cuPkg = env.cuPkg
        val originalImportedBySimple = env.originalImportedBySimple
        val projectStringConstants = env.projectStringConstants
        val projectEntityFqns = env.projectEntityFqns
        val onSafeResourceLocationUsed = env.onSafeResourceLocationUsed
        val onNeedsDistCompat = env.onNeedsDistCompat
        val eventSubscriberGameObjectFqns = env.eventSubscriberGameObjectFqns
        val projectItemFqns = env.projectItemFqns
        val projectBlockFqns = env.projectBlockFqns
        val projectTileFqns = env.projectTileFqns
        val projectInterfaces = env.projectInterfaces
        val projectBedFqns = env.projectBedFqns
        val projectStairsFqns = env.projectStairsFqns
        val pureModBusSubscriberFqns = env.pureModBusSubscriberFqns
        val projectHorizontalBlockFqns = env.projectHorizontalBlockFqns
        var changed = false

        // Rewrite `player.bedLocation = ...`, `hanging.facingDirection = ...`, `findingSpawnPoint = ...`, and `OptionalDispenseBehavior.successful = ...` BEFORE read rewrites
        for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            if (assign.operator != com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) continue
            val tgt = assign.target
            if (tgt is FieldAccessExpr && (
                    (tgt.nameAsString in setOf("entityX", "entityY", "entityZ") && "TileEntityRendererDispatcher" in tgt.scope.toString()) ||
                        (tgt.nameAsString in setOf("x", "y", "z") && ".getProjectedView()" in tgt.scope.toString())
                    )
            ) {
                val stmt = assign.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === assign) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                    else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    changed = true
                }
                continue
            }
            if ((tgt is FieldAccessExpr && tgt.nameAsString == "findingSpawnPoint") || (tgt is NameExpr && tgt.nameAsString == "findingSpawnPoint")) {
                val stmt = assign.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === assign) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) stmt.remove()
                    else stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    changed = true
                }
                continue
            }
            if ((tgt is FieldAccessExpr && tgt.nameAsString == "successful" && tgt.scope.toString() in setOf("this", "super")) ||
                (tgt is NameExpr && tgt.nameAsString == "successful")
            ) {
                val encCls = assign.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                val encAnon = assign.findAncestor(ObjectCreationExpr::class.java) { it.anonymousClassBody.isPresent }.orElse(null)
                val isOptionalDispense = (encCls != null && encCls.extendedTypes.any { "OptionalDispenseBehavior" in it.nameAsString || "BehaviorDispenseOptional" in it.nameAsString || "BehaviorDefaultDispenseItem" in it.nameAsString || "DefaultDispenseItemBehavior" in it.nameAsString }) ||
                    (encAnon != null && ("OptionalDispenseBehavior" in encAnon.type.nameAsString || "BehaviorDispenseOptional" in encAnon.type.nameAsString || "BehaviorDefaultDispenseItem" in encAnon.type.nameAsString || "DefaultDispenseItemBehavior" in encAnon.type.nameAsString))
                if (isOptionalDispense) {
                    val stmt = assign.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                    val rep = "this.setSuccessful(${assign.value})"
                    if (stmt != null && stmt.expression === assign) stmt.replace(StaticJavaParser.parseStatement("$rep;"))
                    else assign.replace(StaticJavaParser.parseExpression(rep))
                    changed = true
                    continue
                }
            }
            val fa = tgt as? FieldAccessExpr ?: continue
            if (fa.nameAsString == "facingDirection" && fa.scope.toString() !in setOf("this", "super")) {
                val stmt = assign.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === assign) {
                    stmt.replace(StaticJavaParser.parseStatement("$compatPkg.ModporterLegacyWorldCompat.setHangingFacing(${fa.scope}, ${assign.value});"))
                    changed = true
                }
                continue
            }
            if (fa.nameAsString != "bedLocation") continue
            val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
            if (sType == null || "Player" in sType || "Living" in sType || "player" in fa.scope.toString().lowercase()) {
                val rep = if (assign.value.toString() == "null") {
                    "${fa.scope}.clearBedPosition()"
                } else {
                    "${fa.scope}.setBedPosition(${assign.value})"
                }
                val stmt = assign.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === assign) stmt.replace(StaticJavaParser.parseStatement("$rep;"))
                else assign.replace(StaticJavaParser.parseExpression(rep))
                changed = true
            }
        }

        // Rewrite `FluidStack` amount/tag assignments BEFORE read rewrites
        for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            val fa = assign.target as? FieldAccessExpr ?: continue
            val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
            val isFluidStack = sType == "net.minecraftforge.fluids.FluidStack" ||
                (sType == null && ("fluid" in fa.scope.toString().lowercase() || fa.scope is MethodCallExpr && (fa.scope as MethodCallExpr).nameAsString == "drain"))
            if (!isFluidStack) continue
            val stmt = assign.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
            when (fa.nameAsString) {
                "amount" -> {
                    val rep = when (assign.operator) {
                        com.github.javaparser.ast.expr.AssignExpr.Operator.MINUS -> "${fa.scope}.shrink(${assign.value})"
                        com.github.javaparser.ast.expr.AssignExpr.Operator.PLUS -> "${fa.scope}.grow(${assign.value})"
                        com.github.javaparser.ast.expr.AssignExpr.Operator.MULTIPLY -> "${fa.scope}.setAmount((int) (${fa.scope}.getAmount() * (${assign.value})))"
                        com.github.javaparser.ast.expr.AssignExpr.Operator.DIVIDE -> "${fa.scope}.setAmount((int) (${fa.scope}.getAmount() / (${assign.value})))"
                        com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN -> "${fa.scope}.setAmount(${assign.value})"
                        else -> null
                    }
                    if (rep != null) {
                        if (stmt != null && stmt.expression === assign) stmt.replace(StaticJavaParser.parseStatement("$rep;"))
                        else assign.replace(StaticJavaParser.parseExpression(rep))
                        changed = true
                    }
                }
                "tag" -> if (assign.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                    val rep = "${fa.scope}.setTag(${assign.value})"
                    if (stmt != null && stmt.expression === assign) stmt.replace(StaticJavaParser.parseStatement("$rep;"))
                    else assign.replace(StaticJavaParser.parseExpression(rep))
                    changed = true
                }
            }
        }

        // Rewrite `BlockState ==/!= Block` comparisons to `.getBlock() ==/!= block`
        for (bin in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (bin.findCompilationUnit().isEmpty) continue
            if (bin.operator !in setOf(com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS, com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS)) continue
            fun isBlockStateExpr(e: com.github.javaparser.ast.expr.Expression): Boolean {
                val s = e.toString()
                if (".getBlockState(" in s || ".getDefaultState()" in s) return true
                val t = runCatching { e.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, e)
                return t == "net.minecraft.block.BlockState" || t == "net.minecraft.block.state.IBlockState"
            }
            fun isBlockExpr(e: com.github.javaparser.ast.expr.Expression): Boolean {
                val s = e.toString()
                if ((s.startsWith("Blocks.") || s.startsWith("net.minecraft.block.Blocks.")) && ".getDefaultState()" !in s) return true
                val t = runCatching { e.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, e)
                if (t == null) return false
                if (t == "net.minecraft.block.Block" || t in projectBlockFqns) return true
                return sdkContext?.sourceIndex?.isSubtype(t, "net.minecraft.block.Block") == true ||
                    sdkContext?.targetIndex?.isSubtype(t, "net.minecraft.block.Block") == true
            }
            if (isBlockStateExpr(bin.left) && isBlockExpr(bin.right)) {
                bin.setLeft(StaticJavaParser.parseExpression("(${bin.left}).getBlock()"))
                changed = true
            } else if (isBlockExpr(bin.left) && isBlockStateExpr(bin.right)) {
                bin.setRight(StaticJavaParser.parseExpression("(${bin.right}).getBlock()"))
                changed = true
            }
        }

        // Rewrite `LogicalSide` equality comparisons on event `.side` fields (`evt.side == Side.SERVER` -> `evt.side == LogicalSide.SERVER`)
        for (bin in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (bin.operator !in setOf(com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS, com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS)) continue
            val sides = listOf(bin.left, bin.right)
            val hasEventSide = sides.any {
                val t = it.toString()
                t.endsWith(".side") && (t.startsWith("evt") || t.startsWith("event") || t.startsWith("e."))
            }
            if (hasEventSide) {
                for (expr in sides) {
                    val s = expr.toString().substringAfterLast('.')
                    when {
                        expr.toString().substringAfterLast('.').let { it == "SERVER" || it == "DEDICATED_SERVER" } &&
                            ("Side." in expr.toString() || "Dist." in expr.toString()) -> {
                            expr.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.LogicalSide.SERVER"))
                            changed = true
                        }
                        s == "CLIENT" && ("Side." in expr.toString() || "Dist." in expr.toString()) -> {
                            expr.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.LogicalSide.CLIENT"))
                            changed = true
                        }
                    }
                }
            }
        }

        // Rewrite `Direction.VALUES`, `BlockRenderLayer.values()`, `Fluid.BUCKET_VOLUME`, `FluidStack.amount/tag`, `Minecraft.mcDataDir`, `ItemOverrideList.NONE`, `MovementInput.sneak`, `RayTraceResult`, etc.
        // Third-person view check: `gameSettings.thirdPersonView != 0` / `== 0`
        for (bin in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (bin.findCompilationUnit().isEmpty) continue
            val fa = bin.left as? FieldAccessExpr ?: continue
            if (fa.nameAsString == "thirdPersonView" && bin.right.toString() == "0") {
                val neg = if (bin.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) "!" else ""
                bin.replace(StaticJavaParser.parseExpression("(${neg}${fa.scope}.getPointOfView().func_243192_a())"))
                changed = true
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.findCompilationUnit().isEmpty) continue
            if (mc.nameAsString == "values" && mc.arguments.isEmpty()) {
                val sc = mc.scope.map { it.toString().substringAfterLast('.') }.orElse("")
                if (sc == "BlockRenderLayer") {
                    mc.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderType.getBlockRenderTypes().toArray(new net.minecraft.client.renderer.RenderType[0])"))
                    changed = true
                } else if (sc in setOf("EnumArt", "PaintingType")) {
                    mc.replace(StaticJavaParser.parseExpression("net.minecraftforge.registries.ForgeRegistries.PAINTING_TYPES.getValues().toArray(new net.minecraft.entity.item.PaintingType[0])"))
                    changed = true
                }
            } else if (mc.nameAsString == "drawModalRectWithCustomSizedTexture" && mc.arguments.size == 8) {
                val a0 = mc.getArgument(0)
                val a1 = mc.getArgument(1)
                val a2 = mc.getArgument(2)
                val a3 = mc.getArgument(3)
                val a4 = mc.getArgument(4)
                val a5 = mc.getArgument(5)
                val a6 = mc.getArgument(6)
                val a7 = mc.getArgument(7)
                mc.replace(
                    StaticJavaParser.parseExpression(
                        "net.minecraft.client.gui.AbstractGui.blit(new com.mojang.blaze3d.matrix.MatrixStack(), (int) ($a0), (int) ($a1), (float) ($a2), (float) ($a3), (int) ($a4), (int) ($a5), (int) ($a6), (int) ($a7))"
                    )
                )
                changed = true
            }
        }
        for (imp in cu.imports.toList()) {
            if (imp.nameAsString in setOf("com.mojang.blaze3d.systems.RenderSystem.FogMode", "net.minecraft.client.renderer.GlStateManager.FogMode")) {
                imp.setName("com.mojang.blaze3d.platform.GlStateManager.FogMode")
                changed = true
            } else if (imp.nameAsString == "com.mojang.blaze3d.systems.RenderSystem.TexGen") {
                imp.setName("com.mojang.blaze3d.platform.GlStateManager.TexGen")
                changed = true
            }
        }
        fun isMinecraftDisplayScope(scope: com.github.javaparser.ast.expr.Expression): Boolean {
            val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scope)
            if (sType != null) return sType == "net.minecraft.client.Minecraft"
            val sStr = scope.toString()
            return sStr == "mc" || sStr.endsWith(".mc") || "Minecraft.getInstance" in sStr || "getMinecraft" in sStr
        }
        for (cit in cu.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).toList()) {
            if (cit.findCompilationUnit().isEmpty) continue
            if (cit.nameAsString in setOf("TexGen", "FogMode") && cit.scope.map { it.nameAsString in setOf("RenderSystem", "GlStateManager") }.orElse(false)) {
                cit.replace(StaticJavaParser.parseClassOrInterfaceType("com.mojang.blaze3d.platform.GlStateManager.${cit.nameAsString}"))
                changed = true
            } else if (cit.nameAsString == "EnumOffsetType" && (
                    !cit.scope.isPresent ||
                        cit.scope.get().nameAsString in setOf("Block", "AbstractBlock")
                    )
            ) {
                cit.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.block.AbstractBlock.OffsetType"))
                changed = true
            } else if (cit.nameAsString in setOf("Pre", "Post") &&
                cit.scope.map { sc -> sc.nameAsString == "Specials" && sc.scope.map { outer -> outer.nameAsString == "RenderLivingEvent" }.orElse(false) }.orElse(false)
            ) {
                val tArgs = cit.typeArguments.orElse(null)
                val firstArg = tArgs?.firstOrNull()?.toString() ?: "net.minecraft.entity.LivingEntity"
                cit.replace(
                    StaticJavaParser.parseClassOrInterfaceType(
                        "net.minecraftforge.client.event.RenderLivingEvent.${cit.nameAsString}<$firstArg, net.minecraft.client.renderer.entity.model.EntityModel<$firstArg>>"
                    )
                )
                changed = true
            } else if (cit.nameAsString in setOf("Pre", "Post") &&
                cit.scope.map { sc -> sc.nameAsString == "RenderLivingEvent" }.orElse(false) &&
                cit.typeArguments.map { it.size == 1 }.orElse(false)
            ) {
                val firstArg = cit.typeArguments.get()[0].toString()
                cit.replace(
                    StaticJavaParser.parseClassOrInterfaceType(
                        "net.minecraftforge.client.event.RenderLivingEvent.${cit.nameAsString}<$firstArg, net.minecraft.client.renderer.entity.model.EntityModel<$firstArg>>"
                    )
                )
                changed = true
            }
        }
        for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty || assign.operator != com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) continue
            val fa = assign.target as? FieldAccessExpr ?: continue
            val scStr = fa.scope.toString()
            val valExpr = assign.value.toString()
            when (fa.nameAsString) {
                "displayWidth" -> if (isMinecraftDisplayScope(fa.scope)) {
                    assign.replace(StaticJavaParser.parseExpression("$scStr.getMainWindow().width = ($valExpr)"))
                    changed = true
                }
                "displayHeight" -> if (isMinecraftDisplayScope(fa.scope)) {
                    assign.replace(StaticJavaParser.parseExpression("$scStr.getMainWindow().height = ($valExpr)"))
                    changed = true
                }
                "particleSetting" -> {
                    assign.replace(StaticJavaParser.parseExpression("$scStr.particles = net.minecraft.client.settings.ParticleStatus.byId($valExpr)"))
                    changed = true
                }
                "thirdPersonView" -> {
                    assign.replace(StaticJavaParser.parseExpression("$scStr.setPointOfView(net.minecraft.client.settings.PointOfView.values()[Math.max(0, Math.min(2, $valExpr))])"))
                    changed = true
                }
                "anaglyph" -> if ("gameSettings" in scStr || "GameSettings" in scStr) {
                    env.onNeedsWorldCompat()
                    assign.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.LEGACY_ANAGLYPH = ($valExpr)"))
                    changed = true
                }
                "fovSetting" -> if ("gameSettings" in scStr || "GameSettings" in scStr) {
                    assign.replace(StaticJavaParser.parseExpression("$scStr.fov = ($valExpr)"))
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val parent = fa.parentNode.orElse(null)
            if (parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa &&
                fa.nameAsString in setOf("amount", "tag", "width", "height", "displayWidth", "displayHeight", "particleSetting", "thirdPersonView", "anaglyph", "fovSetting")
            ) continue
            val scopeStr = fa.scope.toString()
            when (fa.nameAsString) {
                "displayWidth" -> if (isMinecraftDisplayScope(fa.scope)) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getMainWindow().getWidth()"))
                    changed = true
                }
                "displayHeight" -> if (isMinecraftDisplayScope(fa.scope)) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getMainWindow().getHeight()"))
                    changed = true
                }
                "particleSetting" -> {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.particles.getId()"))
                    changed = true
                }
                "limitFramerate" -> if ("gameSettings" in scopeStr || "GameSettings" in scopeStr) {
                    fa.setName("framerateLimit")
                    changed = true
                }
                "anaglyph" -> if ("gameSettings" in scopeStr || "GameSettings" in scopeStr) {
                    env.onNeedsWorldCompat()
                    fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.LEGACY_ANAGLYPH"))
                    changed = true
                }
                "fovSetting" -> if ("gameSettings" in scopeStr || "GameSettings" in scopeStr) {
                    fa.replace(StaticJavaParser.parseExpression("((float) ${fa.scope}.fov)"))
                    changed = true
                }
                "fancyGraphics" -> if ("gameSettings" in scopeStr || "GameSettings" in scopeStr) {
                    fa.replace(StaticJavaParser.parseExpression("((${fa.scope}).graphicFanciness != net.minecraft.client.settings.GraphicsFanciness.FAST)"))
                    changed = true
                }
                "TexGen", "FogMode" -> if (scopeStr.substringAfterLast('.') in setOf("RenderSystem", "GlStateManager")) {
                    fa.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.${fa.nameAsString}"))
                    changed = true
                }
                "EnumOffsetType" -> if (scopeStr.substringAfterLast('.') in setOf("Block", "AbstractBlock")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.block.AbstractBlock.OffsetType"))
                    changed = true
                }
                "worlds" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    val tail = scopeStr.substringAfterLast('.')
                    if (sType == "net.minecraft.server.MinecraftServer" || tail in setOf("server", "mcServer", "minecraftServer")) {
                        env.onNeedsWorldCompat()
                        fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getServerWorlds(${fa.scope})"))
                        changed = true
                    }
                }
                "entityHit" -> {
                    fa.replace(StaticJavaParser.parseExpression("((${fa.scope} instanceof net.minecraft.util.math.EntityRayTraceResult) ? ((net.minecraft.util.math.EntityRayTraceResult) ${fa.scope}).getEntity() : null)"))
                    changed = true
                }
                "VALUES" -> if (scopeStr.substringAfterLast('.') in setOf("Direction", "EnumFacing")) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.values()"))
                    changed = true
                }
                "HORIZONTALS" -> if (scopeStr.substringAfterLast('.') in setOf("Direction", "EnumFacing")) {
                    fa.replace(
                        StaticJavaParser.parseExpression(
                            "new net.minecraft.util.Direction[]{net.minecraft.util.Direction.SOUTH, net.minecraft.util.Direction.WEST, net.minecraft.util.Direction.NORTH, net.minecraft.util.Direction.EAST}"
                        )
                    )
                    changed = true
                }
                "facingDirection" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) && scopeStr !in setOf("this", "super")) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getHorizontalFacing()"))
                    changed = true
                }
                "sizeX", "sizeY" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    val isArt = sType?.endsWith("EnumArt") == true || sType?.endsWith("PaintingType") == true ||
                        "art" in scopeStr.lowercase() ||
                        cu.imports.any { it.nameAsString in setOf("net.minecraft.entity.item.EntityPainting", "net.minecraft.entity.item.PaintingEntity", "net.minecraft.entity.item.PaintingType") }
                    if (isArt) {
                        val getter = if (fa.nameAsString == "sizeX") "getWidth()" else "getHeight()"
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.$getter"))
                        changed = true
                    }
                }
                "boxList" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) && scopeStr !in setOf("this", "super")) {
                    fa.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.getBoxList(${fa.scope})"))
                    changed = true
                }
                "typeOfHit" -> if (scopeStr.substringAfterLast('.') != "RayTraceResult") {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getType()"))
                    changed = true
                }
                "sideHit" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == null || "RayTraceResult" in sType || "MovingObjectPosition" in sType || "target" in scopeStr.lowercase() || "hit" in scopeStr.lowercase()) {
                        fa.replace(StaticJavaParser.parseExpression("((net.minecraft.util.math.BlockRayTraceResult) ${fa.scope}).getFace()"))
                        changed = true
                    }
                }
                "BUCKET_VOLUME" -> if (scopeStr.substringAfterLast('.') == "Fluid") {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraftforge.fluids.FluidAttributes.BUCKET_VOLUME"))
                    changed = true
                }
                "mcDataDir" -> {
                    fa.setName("gameDir")
                    changed = true
                }
                "NONE" -> if (scopeStr.substringAfterLast('.') == "ItemOverrideList") {
                    fa.setName("EMPTY")
                    changed = true
                }
                "sneak" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == "net.minecraft.util.MovementInput" || "input" in scopeStr.lowercase()) {
                        fa.setName("sneaking")
                        changed = true
                    }
                }
                "rarityColor" -> {
                    fa.setName("color")
                    changed = true
                }
                "playerEntities" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == null || "World" in sType || "world" in scopeStr.lowercase()) {
                        fa.replace(StaticJavaParser.parseExpression("new java.util.ArrayList<net.minecraft.entity.player.PlayerEntity>(${fa.scope}.getPlayers())"))
                        changed = true
                    }
                }
                "SOLID", "CUTOUT_MIPPED", "CUTOUT", "TRANSLUCENT" -> if (scopeStr.substringAfterLast('.') == "BlockRenderLayer") {
                    val m = when (fa.nameAsString) {
                        "SOLID" -> "getSolid()"
                        "CUTOUT_MIPPED" -> "getCutoutMipped()"
                        "CUTOUT" -> "getCutout()"
                        else -> "getTranslucent()"
                    }
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderType.$m"))
                    changed = true
                }
                "amount" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    val unresolvedType = sType == null || sType == "java.lang.Object" || sType.length == 1
                    if (sType?.substringAfterLast('.') == "FluidStack" || (unresolvedType && ("fluidstack" in scopeStr.lowercase() || scopeStr == "fluid" || scopeStr == "input" || scopeStr == "result"))) {
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getAmount()"))
                        changed = true
                    }
                }
                "armorType" -> {
                    val encCls = fa.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val encHasOwn = scopeStr in setOf("this", "super") && encCls?.fields?.any { f -> f.variables.any { it.nameAsString == "armorType" } } == true
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    if (!encHasOwn && (sType == "net.minecraft.item.ArmorItem" || sType == "net.minecraft.item.ItemArmor" ||
                        sType in env.batch31I.armorItemFqns || (sType == null && "armor" in scopeStr.lowercase()))
                    ) {
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getEquipmentSlot()"))
                        changed = true
                    }
                }
                "mapName" -> {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getName()"))
                    changed = true
                }
                "OK" -> if (scopeStr.substringAfterLast('.') == "SleepResult") {
                    fa.replace(StaticJavaParser.parseExpression("((net.minecraft.entity.player.PlayerEntity.SleepResult) null)"))
                    changed = true
                }
                "profiler" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == null || "World" in sType || "world" in scopeStr.lowercase()) {
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getProfiler()"))
                        changed = true
                    }
                }
                "findingSpawnPoint" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == null || "World" in sType || "world" in scopeStr.lowercase()) {
                        fa.replace(StaticJavaParser.parseExpression("false"))
                        changed = true
                    }
                }
                "isRemote" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    val encMethod = fa.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val declaredIWorld = encMethod?.parameters?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString?.substringAfterLast('.') == "IWorld"
                    val isEventWorld = scopeStr.endsWith(".getWorld()") && encMethod?.parameters?.any {
                        val pt = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type)
                        "WorldEvent" in pt || "BlockEvent" in pt || "ChunkEvent" in pt || "ChunkDataEvent" in pt || "LivingSpawnEvent" in pt
                    } == true
                    if (sType == "net.minecraft.world.IWorld" || declaredIWorld || isEventWorld) {
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.isRemote()"))
                        changed = true
                    }
                }
                "chunkLoader" -> {
                    val scopeCall = fa.scope as? MethodCallExpr
                    if (scopeCall != null && scopeCall.nameAsString == "getChunkProvider" && scopeCall.scope.isPresent) {
                        fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getAnvilChunkLoader(${scopeCall.scope.get()})"))
                        changed = true
                    }
                }
                "chunkGenerator" -> {
                    val scCall = fa.scope as? MethodCallExpr
                    if (scCall != null && scCall.nameAsString == "getChunkProvider" && scCall.scope.isPresent) {
                        fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getLegacyChunkGenerator(${scCall.scope.get()})"))
                        changed = true
                    }
                }
                "skullRotation" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) && scopeStr !in setOf("this", "super")) {
                    fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getSkullRotation(${fa.scope})"))
                    changed = true
                }
                "REACH_DISTANCE" -> if (scopeStr.substringAfterLast('.') in setOf("EntityPlayer", "PlayerEntity")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraftforge.common.ForgeMod.REACH_DISTANCE.get()"))
                    changed = true
                }
                "thirdPersonView" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getPointOfView().ordinal()"))
                    changed = true
                }
                "NO_OBSERVERS" -> if (scopeStr.substringAfterLast('.') == "BlockFlags") {
                    fa.setName("NO_RERENDER")
                    changed = true
                }
                "HALF" -> if (scopeStr.substringAfterLast('.') in setOf("BlockSlab", "SlabBlock")) {
                    fa.setName("TYPE")
                    changed = true
                }
                "entityRenderer" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == "net.minecraft.client.Minecraft" || "Minecraft" in scopeStr) {
                        fa.setName("gameRenderer")
                        changed = true
                    }
                }
                "playerViewY", "playerViewX" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    if (sType?.substringAfterLast('.') in setOf("RenderManager", "EntityRendererManager") ||
                        "renderManager" in scopeStr.lowercase()
                    ) {
                        val getter = if (fa.nameAsString == "playerViewY") "getYaw" else "getPitch"
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.info.$getter()"))
                        changed = true
                    }
                }
                "fillerBlock" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getGenerationSettings().getSurfaceBuilderConfig().getUnder()"))
                    changed = true
                }
                "beneficial" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == null || "Effect" in sType || "Potion" in sType || "potion" in scopeStr.lowercase() || "effect" in scopeStr.lowercase()) {
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.isBeneficial()"))
                        changed = true
                    }
                }
                "EnumCreateEntityType" -> if (scopeStr.substringAfterLast('.') == "Chunk") {
                    fa.setName("CreateEntityType")
                    changed = true
                }
                "tag" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == "net.minecraftforge.fluids.FluidStack" || (sType == null && ("fluid" in scopeStr.lowercase()))) {
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getTag()"))
                        changed = true
                    }
                }
                "LOCATION_MISSING_TEXTURE" -> if (scopeStr.substringAfterLast('.') in setOf("TextureMap", "AtlasTexture")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.texture.MissingTextureSprite.getLocation()"))
                    changed = true
                }
                "fishEntity" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == null || "Player" in sType || "player" in scopeStr.lowercase()) {
                        fa.setName("fishingBobber")
                        changed = true
                    }
                }
                "harvesters" -> if (fa.scope is com.github.javaparser.ast.expr.ThisExpr || fa.scope.toString() == "super") {
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.BLOCK_HARVESTERS"))
                    changed = true
                }
                "blurLast", "mipmapLast" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType in setOf(
                            "net.minecraft.client.renderer.texture.ITextureObject",
                            "net.minecraft.client.renderer.texture.AbstractTexture",
                            "net.minecraft.client.renderer.texture.Texture",
                        ) || "texture" in scopeStr.lowercase()
                    ) {
                        fa.setName(if (fa.nameAsString == "blurLast") "lastBlur" else "lastMipmap")
                        changed = true
                    }
                }
                "ORIGIN" -> if (scopeStr.substringAfterLast('.') == "BlockPos") {
                    fa.setName("ZERO")
                    changed = true
                }
                "x", "z" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    val isChunkEventGetChunk = if (sType == null && fa.scope is MethodCallExpr) {
                        val mc = fa.scope as MethodCallExpr
                        val mcScope = mc.scope.orElse(null)?.toString()
                        val encMethod = fa.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        val evtParamNode = if (mcScope != null) encMethod?.parameters?.firstOrNull { it.nameAsString == mcScope } else null
                        val evtParam = evtParamNode?.let { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) } ?: evtParamNode?.typeAsString.orEmpty()
                        mc.nameAsString == "getChunk" && mc.arguments.isEmpty() && ("ChunkEvent" in evtParam || "ChunkDataEvent" in evtParam)
                    } else {
                        false
                    }
                    if (sType in setOf("net.minecraft.world.chunk.Chunk", "net.minecraft.world.chunk.IChunk") || isChunkEventGetChunk) {
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getPos().${fa.nameAsString}"))
                        changed = true
                    }
                }
                "blockHardness" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) && scopeStr !in setOf("this", "super")) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    if (sType == "net.minecraft.block.Block" || sType in projectBlockFqns || "block" in scopeStr.lowercase()) {
                        fa.replace(StaticJavaParser.parseExpression("(${fa.scope}).getDefaultState().getBlockHardness(net.minecraft.world.EmptyBlockReader.INSTANCE, net.minecraft.util.math.BlockPos.ZERO)"))
                        changed = true
                    }
                }
                "biomeName" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) && scopeStr !in setOf("this", "super")) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == "net.minecraft.world.biome.Biome" || "biome" in scopeStr.lowercase()) {
                        fa.replace(StaticJavaParser.parseExpression("((${fa.scope}).getRegistryName() != null ? (${fa.scope}).getRegistryName().getPath() : \"\")"))
                        changed = true
                    }
                }
                "damageReduceAmount" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) && scopeStr !in setOf("this", "super")) {
                    fa.replace(StaticJavaParser.parseExpression("(${fa.scope}).getDamageReduceAmount()"))
                    changed = true
                }
                "unloadQueued" -> if (scopeStr !in setOf("this", "super")) {
                    if (parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) {
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        parent.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setChunkUnloadQueued(${fa.scope}, ${parent.value})"))
                        changed = true
                    } else {
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        fa.replace(StaticJavaParser.parseExpression("(!$compatPkg.ModporterLegacyWorldCompat.isChunkLoaded(${fa.scope}))"))
                        changed = true
                    }
                }
                "adjacentChestXNeg", "adjacentChestXPos", "adjacentChestZNeg", "adjacentChestZPos" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) && scopeStr !in setOf("this", "super")) {
                    val dir = when (fa.nameAsString) {
                        "adjacentChestXNeg" -> "WEST"
                        "adjacentChestXPos" -> "EAST"
                        "adjacentChestZNeg" -> "NORTH"
                        else -> "SOUTH"
                    }
                    env.onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getAdjacentChest(${fa.scope}, net.minecraft.util.Direction.$dir)"))
                    changed = true
                }
                "renderViewEntity" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) && scopeStr !in setOf("this", "super")) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    if (sType in setOf("net.minecraft.client.renderer.entity.EntityRendererManager", "net.minecraft.client.renderer.entity.RenderManager") ||
                        "rendermanager" in scopeStr.lowercase()
                    ) {
                        fa.replace(StaticJavaParser.parseExpression("(${fa.scope}.info.getRenderViewEntity())"))
                        changed = true
                    }
                }
                "LogicOp" -> if (scopeStr.substringAfterLast('.') == "RenderSystem") {
                    fa.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.LogicOp"))
                    changed = true
                }
                "anaglyphField" -> if (scopeStr.substringAfterLast('.') in setOf("GameRenderer", "EntityRenderer")) {
                    fa.replace(StaticJavaParser.parseExpression("0"))
                    changed = true
                }
                "biome" -> if (scopeStr.isNotEmpty() && fa.parentNode.orElse(null) !is com.github.javaparser.ast.expr.AssignExpr) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    if (sType != null && sType.endsWith("BiomeEntry")) {
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.resolveBiome(${fa.scope}.getKey())"))
                        changed = true
                    }
                }
                "profilingEnabled" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    if (sType in setOf("net.minecraft.profiler.Profiler", "net.minecraft.profiler.IProfiler") || "profiler" in scopeStr.lowercase()) {
                        env.onNeedsWorldCompat()
                        cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                        fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.isProfilingEnabled(${fa.scope})"))
                        changed = true
                    }
                }
                "mouseSensitivity" -> {
                    val assign = parent as? com.github.javaparser.ast.expr.AssignExpr
                    if (assign != null && assign.value === fa) {
                        val lhsType = runCatching { assign.target.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, assign.target)
                        if (lhsType == "float") {
                            fa.replace(StaticJavaParser.parseExpression("((float) ($fa))"))
                            changed = true
                        }
                    }
                }
                "bedLocation" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val cmpNull = parent is com.github.javaparser.ast.expr.BinaryExpr &&
                        (parent.left.toString() == "null" || parent.right.toString() == "null")
                    val fallback = if (cmpNull) "null" else "net.minecraft.util.math.BlockPos.ZERO"
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getBedPosition().orElse($fallback)"))
                    changed = true
                }
                "player" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    val encMethod = fa.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val paramType = encMethod?.parameters?.firstOrNull { it.nameAsString == scopeStr }?.typeAsString
                    val isTickEvent = "TickEvent" in sType.orEmpty() || "TickEvent" in paramType.orEmpty()
                    val isPlayerEvt = !isTickEvent && (
                        (sType != null && "PlayerEvent" in sType) ||
                            (paramType != null && (
                                "PlayerEvent" in paramType ||
                                    paramType.substringAfterLast('.') in setOf(
                                        "PlayerLoggedInEvent",
                                        "PlayerLoggedOutEvent",
                                        "PlayerRespawnEvent",
                                        "PlayerChangedDimensionEvent",
                                    )
                                ))
                        )
                    if (isPlayerEvt) {
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getPlayer()"))
                        changed = true
                    }
                }
                "HEAD", "FOOT" -> if (fa.scope.toString() == "EnumPartType" || fa.scope.toString().endsWith(".EnumPartType")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.state.properties.BedPart.${fa.nameAsString}"))
                    changed = true
                }
                "FACING" -> {
                    if (scopeStr == "BlockLadder") {
                        fa.setScope(StaticJavaParser.parseExpression("net.minecraft.block.LadderBlock"))
                        changed = true
                    } else {
                        val horizFqns = projectBedFqns + projectHorizontalBlockFqns
                        val horizSimples = horizFqns.mapTo(HashSet()) { it.substringAfterLast('.') } + setOf("BlockBed", "BedBlock", "BlockHorizontal", "HorizontalBlock", "BlockLever", "LeverBlock")
                        if (scopeStr in horizFqns || scopeStr.substringAfterLast('.') in horizSimples) {
                            fa.setName("HORIZONTAL_FACING")
                            changed = true
                        }
                    }
                }
                "CHESTS_VILLAGE_BLACKSMITH" -> if (scopeStr.substringAfterLast('.') in setOf("LootTables", "LootTableList")) {
                    fa.setName("CHESTS_VILLAGE_VILLAGE_WEAPONSMITH")
                    changed = true
                }
                "NULL_AABB" -> if (scopeStr.substringAfterLast('.') in setOf("Block", "Blocks")) {
                    fa.replace(StaticJavaParser.parseExpression("((net.minecraft.util.math.AxisAlignedBB) null)"))
                    changed = true
                }
                "metadataSerializer" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    if (sType?.substringAfterLast('.') == "Minecraft" || "mc" == scopeStr.lowercase() || "Minecraft" in scopeStr) {
                        fa.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.METADATA_SERIALIZER"))
                        changed = true
                    }
                }
                "defaultResourcePacks" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    if (sType?.substringAfterLast('.') == "Minecraft" || "mc" == scopeStr.lowercase() || "Minecraft" in scopeStr) {
                        val addCall = parent as? MethodCallExpr
                        val stmt = addCall?.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java)?.orElse(null)
                        if (addCall != null && addCall.scope.orElse(null) === fa && addCall.nameAsString == "add" &&
                            addCall.arguments.size == 1 && stmt != null && stmt.expression === addCall
                        ) {
                            stmt.replace(
                                StaticJavaParser.parseStatement(
                                    "if (net.minecraft.client.Minecraft.getInstance().getResourceManager() instanceof net.minecraft.resources.SimpleReloadableResourceManager) { ((net.minecraft.resources.SimpleReloadableResourceManager) net.minecraft.client.Minecraft.getInstance().getResourceManager()).addResourcePack(${addCall.getArgument(0)}); }"
                                )
                            )
                        } else {
                            fa.replace(StaticJavaParser.parseExpression("new java.util.ArrayList<net.minecraft.resources.IResourcePack>()"))
                        }
                        changed = true
                    }
                }
                "Type" -> if (scopeStr.substringAfterLast('.') in setOf("EquipmentSlotType", "EntityEquipmentSlot")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.inventory.EquipmentSlotType.Group"))
                    changed = true
                }
                "craftMatrix", "crafting" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    val encM = fa.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val isCraftEvt = (sType != null && "ItemCraftedEvent" in sType) ||
                        encM?.parameters?.any { it.nameAsString == scopeStr.substringAfterLast('.') && "ItemCraftedEvent" in it.typeAsString } == true
                    if (isCraftEvt) {
                        val fn = if (fa.nameAsString == "craftMatrix") "getInventory" else "getCrafting"
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.$fn()"))
                        changed = true
                    }
                }
                "toDim", "fromDim" -> if (!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa)) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    val encM = fa.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val isDimEvt = (sType != null && "PlayerChangedDimensionEvent" in sType) ||
                        encM?.parameters?.any { it.nameAsString == scopeStr.substringAfterLast('.') && "PlayerChangedDimensionEvent" in it.typeAsString } == true
                    if (isDimEvt) {
                        val fn = if (fa.nameAsString == "toDim") "getTo" else "getFrom"
                        env.onNeedsWorldCompat()
                        fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.dimensionId(${fa.scope}.$fn())"))
                        changed = true
                    }
                }
                "REDSTONE" -> if (scopeStr.substringAfterLast('.') in setOf("ParticleTypes", "EnumParticleTypes")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.particles.RedstoneParticleData.REDSTONE_DUST"))
                    changed = true
                }
                "SpawnPlacementType" -> if (scopeStr.substringAfterLast('.') in setOf("MobEntity", "EntityLiving")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.entity.EntitySpawnPlacementRegistry.PlacementType"))
                    changed = true
                }
                else -> if (fa.scope.toString().substringAfterLast('.') == "DimensionType" &&
                    fa.nameAsString in setOf("OVERWORLD", "THE_NETHER", "THE_END")
                ) {
                    val p = fa.parentNode.orElse(null)
                    if (p is com.github.javaparser.ast.stmt.ReturnStmt) {
                        val encMethod = fa.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        if (encMethod?.type?.asString()?.substringAfterLast('.') == "DimensionType" &&
                            "RegistryKey" !in encMethod.typeAsString
                        ) {
                            env.onNeedsWorldCompat()
                            cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                            fa.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.dimensionTypeForKey(net.minecraft.world.DimensionType.${fa.nameAsString})"))
                            changed = true
                        }
                    }
                } else if (fa.scope.toString().substringAfterLast('.') == "Biomes") {
                    val p = fa.parentNode.orElse(null)
                    val needsBiomeValue = when (p) {
                        is com.github.javaparser.ast.stmt.ReturnStmt -> {
                            val encMethod = fa.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                            encMethod?.type?.asString()?.substringAfterLast('.') == "Biome"
                        }
                        is com.github.javaparser.ast.body.VariableDeclarator -> p.type.asString().substringAfterLast('.') == "Biome"
                        is com.github.javaparser.ast.expr.AssignExpr -> {
                            val lhsType = runCatching { p.target.calculateResolvedType().describe() }.getOrNull()
                                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, p.target)
                            lhsType?.substringAfterLast('.') == "Biome"
                        }
                        is com.github.javaparser.ast.expr.ObjectCreationExpr -> "BiomeProvider" in p.type.nameAsString
                        else -> false
                    }
                    if (needsBiomeValue) {
                        fa.replace(StaticJavaParser.parseExpression("net.minecraft.util.registry.WorldGenRegistries.BIOME.getOrThrow($fa)"))
                        changed = true
                    }
                } else if (fa.nameAsString.startsWith("ENTITIES_") && scopeStr.substringAfterLast('.') == "LootTables") {
                    val entitySlug = when (val raw = fa.nameAsString.removePrefix("ENTITIES_")) {
                        "VINDICATION_ILLAGER" -> "vindicator"
                        "EVOCATION_ILLAGER" -> "evoker"
                        "ILLUSION_ILLAGER" -> "illusioner"
                        else -> raw.lowercase()
                    }
                    fa.replace(StaticJavaParser.parseExpression("new net.minecraft.util.ResourceLocation(\"minecraft\", \"entities/$entitySlug\")"))
                    changed = true
                }
            }
        }

        // `new Vec3d(blockPos)` / `new Vector3d(vec3i)` -> `Vector3d.copy(blockPos)` and `new Material(color)` -> `new Material.Builder(color).build()`
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tName = oce.type.nameAsString
            if (tName in setOf("Vec3d", "Vector3d") && oce.arguments.size == 1) {
                val arg = oce.getArgument(0)
                val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                if (aType != "net.minecraft.util.math.vector.Vector3f" && aType != "javax.vecmath.Vector3f" && !arg.toString().endsWith(".getViewVector()")) {
                    oce.replace(StaticJavaParser.parseExpression("net.minecraft.util.math.vector.Vector3d.copy($arg)"))
                    changed = true
                }
            } else if ((tName == "Material" || oce.type.nameWithScope == "net.minecraft.block.material.Material") &&
                oce.arguments.size == 1 && !oce.anonymousClassBody.isPresent
            ) {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.block.material.Material.Builder(${oce.getArgument(0)}).build()"))
                changed = true
            } else if (tName in setOf("EntityArmorStand", "ArmorStandEntity") && oce.arguments.size == 1) {
                val w = oce.getArgument(0)
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.entity.item.ArmorStandEntity($w, 0.0D, 0.0D, 0.0D)"))
                changed = true
            } else if (tName == "BlockPos" && oce.arguments.size == 1) {
                val arg = oce.getArgument(0)
                val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull().orEmpty()
                val aStr = arg.toString()
                if ((aType.isNotEmpty() && sdkContext?.targetIndex?.isSubtype(aType, "net.minecraft.entity.Entity") == true) ||
                    "Entity" in aType || aStr.endsWith(".player") || aStr == "player"
                ) {
                    oce.replace(StaticJavaParser.parseExpression("($arg).getPosition()"))
                    changed = true
                }
            } else if (tName == "RayTraceResult" && oce.arguments.size == 4 && "MISS" in oce.getArgument(0).toString()) {
                oce.replace(StaticJavaParser.parseExpression("net.minecraft.util.math.BlockRayTraceResult.createMiss(${oce.getArgument(1)}, ${oce.getArgument(2)}, ${oce.getArgument(3)})"))
                changed = true
            } else if (tName in setOf("PlaceEvent", "BlockEvent.PlaceEvent", "EntityPlaceEvent", "BlockEvent.EntityPlaceEvent") && oce.arguments.size == 4) {
                oce.arguments.removeAt(3)
                changed = true
            } else if (tName in setOf("TrackedEntity", "EntityTrackerEntry") && oce.arguments.size == 5) {
                val a0 = oce.getArgument(0)
                val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull().orEmpty()
                if (a0Type != "net.minecraft.world.server.ServerWorld" && ("Entity" in a0Type || "entity" in a0.toString().lowercase())) {
                    oce.replace(StaticJavaParser.parseExpression("new net.minecraft.world.TrackedEntity(((($a0).world instanceof net.minecraft.world.server.ServerWorld) ? ((net.minecraft.world.server.ServerWorld) ($a0).world) : null), $a0, ${oce.getArgument(3)}, ${oce.getArgument(4)}, modporterPkt -> {})"))
                    changed = true
                }
            } else if (tName in setOf("SEntityVelocityPacket", "SPacketEntityVelocity") && oce.arguments.size == 4) {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.network.play.server.SEntityVelocityPacket(${oce.getArgument(0)}, new net.minecraft.util.math.vector.Vector3d(${oce.getArgument(1)}, ${oce.getArgument(2)}, ${oce.getArgument(3)}))"))
                changed = true
            } else if (tName in setOf("SEntityEquipmentPacket", "SPacketEntityEquipment") && oce.arguments.size == 3) {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.network.play.server.SEntityEquipmentPacket(${oce.getArgument(0)}, java.util.Collections.singletonList(com.mojang.datafixers.util.Pair.of(${oce.getArgument(1)}, ${oce.getArgument(2)})))"))
                changed = true
            }
        }
        for (ioe in cu.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).toList()) {
            if (ioe.findCompilationUnit().isEmpty) continue
            if (ioe.type.asString() in setOf("BlockEvent.HarvestDropsEvent", "net.minecraftforge.event.world.BlockEvent.HarvestDropsEvent")) {
                ioe.replace(StaticJavaParser.parseExpression("false"))
                changed = true
            }
        }
        for (sw in cu.findAll(com.github.javaparser.ast.stmt.SwitchStmt::class.java).toList()) {
            val selType = runCatching { sw.selector.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sw.selector)
            val selStr = sw.selector.toString()
            val entryNames = sw.entries.flatMap { e -> e.labels.mapNotNull { (it as? NameExpr)?.nameAsString } }.toSet()
            val isDyeSwitch = selType in setOf("net.minecraft.item.EnumDyeColor", "net.minecraft.item.DyeColor") ||
                "EnumDyeColor" in selStr || "DyeColor" in selStr ||
                ("SILVER" in entryNames && ("LIGHT_BLUE" in entryNames || "MAGENTA" in entryNames || "ORANGE" in entryNames))
            if (isDyeSwitch) {
                for (entry in sw.entries) {
                    for (lbl in entry.labels) {
                        if (lbl is NameExpr && lbl.nameAsString == "SILVER") {
                            lbl.setName("LIGHT_GRAY")
                            changed = true
                        }
                    }
                }
            }
        }
        for (scStmt in cu.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).toList()) {
            if (scStmt.findCompilationUnit().isEmpty || scStmt.isThis) continue
            val encCls = scStmt.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val extNames = encCls.extendedTypes.map { it.nameAsString }
            if (scStmt.arguments.size == 8 && "Explosion" in extNames) {
                val last = scStmt.getArgument(7)
                val lastStr = last.toString().trim()
                val modeExpr = if ("Mode." !in lastStr) {
                    "(($lastStr) ? net.minecraft.world.Explosion.Mode.BREAK : net.minecraft.world.Explosion.Mode.NONE)"
                } else {
                    lastStr
                }
                scStmt.replace(
                    StaticJavaParser.parseExplicitConstructorInvocationStmt(
                        "super(${scStmt.getArgument(0)}, ${scStmt.getArgument(1)}, (net.minecraft.util.DamageSource) null, (net.minecraft.world.ExplosionContext) null, ${scStmt.getArgument(2)}, ${scStmt.getArgument(3)}, ${scStmt.getArgument(4)}, ${scStmt.getArgument(5)}, ${scStmt.getArgument(6)}, $modeExpr);"
                    )
                )
                changed = true
            } else if (scStmt.arguments.size == 5 && extNames.any { it in setOf("WorldClient", "ClientWorld") }) {
                env.onNeedsWorldCompat()
                scStmt.replace(
                    StaticJavaParser.parseExplicitConstructorInvocationStmt(
                        "super(${scStmt.getArgument(0)}, new net.minecraft.client.world.ClientWorld.ClientWorldInfo(${scStmt.getArgument(3)}, false, false), $compatPkg.ModporterLegacyWorldCompat.worldKeyForDimensionId(${scStmt.getArgument(2)}), $compatPkg.ModporterLegacyWorldCompat.clientDimensionType(${scStmt.getArgument(2)}), 3, () -> (${scStmt.getArgument(4)}), net.minecraft.client.Minecraft.getInstance().worldRenderer, false, 0L);"
                    )
                )
                changed = true
            } else if (scStmt.arguments.size == 5 && extNames.any { it in setOf("EntityPlayerSP", "ClientPlayerEntity") }) {
                scStmt.replace(
                    StaticJavaParser.parseExplicitConstructorInvocationStmt(
                        "super(${scStmt.getArgument(0)}, (net.minecraft.client.world.ClientWorld) ${scStmt.getArgument(1)}, ${scStmt.getArgument(2)}, ${scStmt.getArgument(3)}, ${scStmt.getArgument(4)}, false, false);"
                    )
                )
                changed = true
            }
        }
        val bedSimples = projectBedFqns.mapTo(HashSet()) { it.substringAfterLast('.') } + setOf("BlockBed", "BedBlock")
        val stairsSimples = projectStairsFqns.mapTo(HashSet()) { it.substringAfterLast('.') } + setOf("BlockStairs", "StairsBlock")
        fun mapFlatPropertyEnum(simple: String, scopeSimple: String?): String? = when (simple) {
            "EnumPartType" -> if (scopeSimple == null || scopeSimple in bedSimples || scopeSimple in projectBedFqns) "net.minecraft.state.properties.BedPart" else null
            "EnumDoorHalf" -> if (scopeSimple == null || scopeSimple in setOf("BlockDoor", "DoorBlock")) "net.minecraft.state.properties.DoubleBlockHalf" else null
            "EnumHingePosition" -> if (scopeSimple == null || scopeSimple in setOf("BlockDoor", "DoorBlock")) "net.minecraft.state.properties.DoorHingeSide" else null
            "EnumHalf" -> if (scopeSimple == null || scopeSimple in stairsSimples || scopeSimple in projectStairsFqns) "net.minecraft.state.properties.Half" else null
            "EnumShape" -> if (scopeSimple == null || scopeSimple in stairsSimples || scopeSimple in projectStairsFqns) "net.minecraft.state.properties.StairsShape" else null
            "EnumBlockHalf" -> if (scopeSimple == null || scopeSimple in setOf("BlockSlab", "SlabBlock")) "net.minecraft.state.properties.SlabType" else null
            "EnumRailDirection" -> "net.minecraft.state.properties.RailShape"
            "EnumType" -> if (scopeSimple in setOf("BlockHugeMushroom", "HugeMushroomBlock")) "$compatPkg.ModporterLegacyWorldCompat.BlockHugeMushroom.EnumType" else null
            else -> null
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val scFa = fa.scope as? FieldAccessExpr ?: continue
            val mapped = mapFlatPropertyEnum(scFa.nameAsString, scFa.scope.toString().substringAfterLast('.')) ?: continue
            fa.setScope(StaticJavaParser.parseExpression(mapped))
            changed = true
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.findCompilationUnit().isEmpty) continue
            val scFa = mc.scope.orElse(null) as? FieldAccessExpr ?: continue
            val mapped = mapFlatPropertyEnum(scFa.nameAsString, scFa.scope.toString().substringAfterLast('.')) ?: continue
            mc.setScope(StaticJavaParser.parseExpression(mapped))
            changed = true
        }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.findCompilationUnit().isEmpty) continue
            val mapped = mapFlatPropertyEnum(t.nameAsString, t.scope.map { it.nameAsString }.orElse(null))
            if (mapped != null) {
                t.replace(StaticJavaParser.parseClassOrInterfaceType(mapped))
                changed = true
            }
        }

        // Add null-safe guard for factory methods returning project-declared interfaces from optional handle params
        if (projectInterfaces.isNotEmpty()) {
            for (method in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
                val body = method.body.orElse(null) ?: continue
                val handleParams = method.parameters.filter { it.typeAsString.substringAfterLast('.') in setOf("Field", "Method") }
                if (handleParams.isEmpty()) continue
                val retTypeNode = method.type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: continue
                val retBase = retTypeNode.nameWithScope
                val iface = projectInterfaces[retBase] ?: projectInterfaces[retBase.substringAfterLast('.')] ?: continue
                val checkExpr = handleParams.joinToString(" && ") { "${it.nameAsString} == null" }
                if (body.statements.firstOrNull()?.toString()?.contains(checkExpr) == true) continue
                val tpSubst = LinkedHashMap<String, String>()
                val retTypeArgs = retTypeNode.typeArguments.orElse(null)
                if (retTypeArgs != null) {
                    iface.typeParameters.forEachIndexed { idx, tp ->
                        retTypeArgs.getOrNull(idx)?.let { tpSubst[tp.nameAsString] = it.toString() }
                    }
                }
                fun substType(raw: String): String = tpSubst[raw] ?: raw
                val abstractMethods = iface.methods.filter { !it.isStatic && !it.isDefault }
                if (abstractMethods.isEmpty()) continue
                val implMethods = abstractMethods.joinToString(" ") { im ->
                    val retStr = if (im.type.isVoidType) "void" else substType(im.typeAsString)
                    val paramsStr = im.parameters.joinToString(", ") { p ->
                        val pType = substType(p.typeAsString)
                        if (p.isVarArgs) "$pType... ${p.nameAsString}" else "$pType ${p.nameAsString}"
                    }
                    val retBody = when (retStr) {
                        "void" -> "{}"
                        "boolean" -> "{ return false; }"
                        "byte", "short", "int", "long", "float", "double", "char" -> "{ return 0; }"
                        else -> "{ return null; }"
                    }
                    "@Override public $retStr ${im.nameAsString}($paramsStr) $retBody"
                }
                body.statements.add(0, StaticJavaParser.parseStatement("if ($checkExpr) return new ${method.typeAsString}() { $implMethods };"))
                changed = true
            }
        }

        // Upgrade 1.12.2 ICriterionTrigger + CriterionInstance (`deserializeInstance`, `super(id)`)
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            val implementsTrigger = !cls.isInterface && (cls.implementedTypes.any { it.nameAsString == "ICriterionTrigger" } ||
                cls.methods.any { it.nameAsString == "deserializeInstance" && it.parameters.size == 2 })
            if (implementsTrigger) {
                for (method in cls.methods) {
                    if (method.nameAsString == "deserializeInstance" && method.parameters.size == 2) {
                        val p0 = method.getParameter(0).nameAsString
                        val p1 = method.getParameter(1).nameAsString
                        method.setName("deserialize")
                        method.parameters.clear()
                        method.addParameter("com.google.gson.JsonObject", p0)
                        method.addParameter("net.minecraft.loot.ConditionArrayParser", p1)
                        changed = true
                    }
                }
            }
            if (!cls.isInterface && cls.extendedTypes.any { it.nameAsString in setOf("AbstractCriterionInstance", "CriterionInstance") }) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (sup != null && !sup.isThis && sup.arguments.size == 1) {
                        sup.addArgument(StaticJavaParser.parseExpression("net.minecraft.advancements.criterion.EntityPredicate.AndPredicate.ANY_AND"))
                        changed = true
                    }
                }
            }
        }
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (!oce.anonymousClassBody.isPresent && oce.type.nameAsString in setOf("CriterionInstance", "AbstractCriterionInstance") && oce.arguments.size == 1) {
                oce.addArgument(StaticJavaParser.parseExpression("net.minecraft.advancements.criterion.EntityPredicate.AndPredicate.ANY_AND"))
                oce.setAnonymousClassBody(NodeList())
                changed = true
            }
        }

        // `@SideOnly(Side.CLIENT)` -> `@OnlyIn(Dist.CLIENT)` and lowercase mixed-case `@ObjectHolder(...)` values for 1.16.5 ResourceLocation validity
        for (ann in cu.findAll(SingleMemberAnnotationExpr::class.java).toList()) {
            if (ann.nameAsString == "SideOnly" || ann.nameAsString == "net.minecraftforge.fml.relauncher.SideOnly") {
                val arg = ann.memberValue.toString()
                    .replace("Side.CLIENT", "Dist.CLIENT")
                    .replace("Side.SERVER", "Dist.DEDICATED_SERVER")
                    .replace("net.minecraftforge.fml.relauncher.Side", "net.minecraftforge.api.distmarker.Dist")
                ann.replace(SingleMemberAnnotationExpr(StaticJavaParser.parseName("net.minecraftforge.api.distmarker.OnlyIn"), StaticJavaParser.parseExpression(arg)))
                changed = true
            }
        }
        for (ann in cu.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).toList()) {
            if (ann.nameAsString != "ObjectHolder" && !ann.nameAsString.endsWith(".ObjectHolder")) continue
            val parentField = ann.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration
            if (parentField != null && parentField.hasModifier(com.github.javaparser.ast.Modifier.Keyword.FINAL)) {
                parentField.removeModifier(com.github.javaparser.ast.Modifier.Keyword.FINAL)
                changed = true
            }
            val valExpr = when (ann) {
                is SingleMemberAnnotationExpr -> ann.memberValue
                is com.github.javaparser.ast.expr.NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value
                else -> null
            } ?: continue
            val raw = when {
                valExpr.isStringLiteralExpr -> valExpr.asStringLiteralExpr().asString()
                else -> {
                    val exprStr = valExpr.toString()
                    val owner = exprStr.substringBeforeLast('.', "")
                    val member = exprStr.substringAfterLast('.')
                    val resolvedOwner = if (owner.isEmpty()) null else originalImportedBySimple[owner] ?: if (cuPkg.isNotEmpty()) "$cuPkg.$owner" else owner
                    (resolvedOwner?.let { projectStringConstants["$it.$member"] }) ?: projectStringConstants[exprStr]
                }
            }
            if (raw != null) {
                val sanitized = raw.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9/._:-]"), "_")
                if (sanitized != raw) {
                    val lit = com.github.javaparser.ast.expr.StringLiteralExpr(sanitized)
                    when (ann) {
                        is SingleMemberAnnotationExpr -> ann.setMemberValue(lit)
                        is com.github.javaparser.ast.expr.NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.setValue(lit)
                    }
                    changed = true
                }
            }
        }

        // Qualified static field accesses & static method calls
        val staticScopeMap = LinkedHashMap(
            mapOf(
                "EnumFacing" to "Direction",
                "EnumHand" to "Hand",
                "EnumActionResult" to "ActionResultType",
                "CreativeTabs" to "ItemGroup",
                "SharedMonsterAttributes" to "Attributes",
                "EnumCreatureType" to "EntityClassification",
                "EnumDyeColor" to "DyeColor",
                "EnumBlockRenderType" to "BlockRenderType",
                "MobEffects" to "net.minecraft.potion.Effects",
                "StatList" to "Stats",
                "JsonUtils" to "JSONUtils",
                "TextureMap" to "AtlasTexture",
                "PositionedSoundRecord" to "SimpleSound",
                "EntityPlayer" to "PlayerEntity",
                "EntityPlayerMP" to "ServerPlayerEntity",
                "ItemEnchantedBook" to "EnchantedBookItem",
                "PropertyEnum" to "EnumProperty",
                "PropertyBool" to "BooleanProperty",
                "PropertyInteger" to "IntegerProperty",
                "PropertyDirection" to "DirectionProperty",
                "EnumParticleTypes" to "ParticleTypes",
                "ItemDye" to "BoneMealItem",
                "TileEntitySkull" to "SkullTileEntity",
                "EnumCreateEntityType" to "CreateEntityType",
                "EntityEquipmentSlot" to "EquipmentSlotType",
                "EnumEnchantmentType" to "EnchantmentType",
                "BlockSkull" to "SkullBlock",
                "MapColor" to "MaterialColor",
                "GuiToast" to "ToastGui",
                "EnumSkyBlock" to "LightType",
            )
        )
        for ((simple, origFqn) in originalImportedBySimple) {
            val rn = Forge1122TypeAndMemberMap.renameFqn(origFqn)
            if (rn != origFqn) {
                val targetSimple = rn.substringAfterLast('.')
                if (targetSimple != simple) {
                    val collision = originalImportedBySimple.any { (otherSimple, otherOrig) ->
                        otherOrig != origFqn && otherSimple == targetSimple && Forge1122TypeAndMemberMap.renameFqn(otherOrig) != rn
                    }
                    staticScopeMap.putIfAbsent(simple, if (collision) rn else targetSimple)
                }
            }
        }
        if (originalImportedBySimple["Side"] == "net.minecraftforge.fml.relauncher.Side" &&
            cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).none { it.nameAsString == "Side" }
        ) {
            staticScopeMap["Side"] = "Dist"
        }
        fun isShadowedByValueBinding(node: com.github.javaparser.ast.Node, name: String): Boolean {
            var cur: com.github.javaparser.ast.Node? = node.parentNode.orElse(null)
            while (cur != null) {
                when (cur) {
                    is com.github.javaparser.ast.stmt.BlockStmt -> {
                        if (cur.statements.any { st ->
                                st is com.github.javaparser.ast.stmt.ExpressionStmt &&
                                    (st.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr)?.variables?.any { it.nameAsString == name } == true
                            }
                        ) return true
                    }
                    is com.github.javaparser.ast.stmt.ForEachStmt -> if (cur.variable.variables.any { it.nameAsString == name }) return true
                    is com.github.javaparser.ast.stmt.ForStmt -> if (cur.initialization.any { init ->
                        (init as? com.github.javaparser.ast.expr.VariableDeclarationExpr)?.variables?.any { it.nameAsString == name } == true
                    }) return true
                    is com.github.javaparser.ast.body.CallableDeclaration<*> -> if (cur.parameters.any { it.nameAsString == name }) return true
                    is com.github.javaparser.ast.stmt.CatchClause -> if (cur.parameter.nameAsString == name) return true
                    is com.github.javaparser.ast.expr.LambdaExpr -> if (cur.parameters.any { it.nameAsString == name }) return true
                    is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration -> {
                        if (cur.fields.any { f -> f.variables.any { it.nameAsString == name } }) return true
                    }
                }
                cur = cur.parentNode.orElse(null)
            }
            return false
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val scope = fa.scope.toString()
            if (fa.scope is NameExpr && isShadowedByValueBinding(fa, scope)) continue
            if (fa.nameAsString in setOf("SourceFactor", "DestFactor") && scope in setOf("GlStateManager", "RenderSystem", "net.minecraft.client.renderer.GlStateManager", "com.mojang.blaze3d.systems.RenderSystem")) {
                fa.setScope(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager"))
                changed = true
                continue
            }
            val mappedScope = when (scope) {
                "GlStateManager.SourceFactor", "RenderSystem.SourceFactor" -> "com.mojang.blaze3d.platform.GlStateManager.SourceFactor"
                "GlStateManager.DestFactor", "RenderSystem.DestFactor" -> "com.mojang.blaze3d.platform.GlStateManager.DestFactor"
                else -> staticScopeMap[scope] ?: Forge1122TypeAndMemberMap.fqnRenames[scope]
            }
            if (mappedScope != null && mappedScope != scope) {
                fa.setScope(StaticJavaParser.parseExpression(mappedScope))
                changed = true
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scopeExpr = call.scope.orElse(null) ?: continue
            val scopeStr = scopeExpr.toString()
            if (scopeExpr is NameExpr && isShadowedByValueBinding(call, scopeStr)) continue
            val mappedScope = when {
                scopeStr in staticScopeMap -> staticScopeMap.getValue(scopeStr)
                scopeStr == "GlStateManager" && call.nameAsString !in setOf("SourceFactor", "DestFactor") ->
                    "RenderSystem"
                scopeStr == "net.minecraft.client.renderer.GlStateManager" ->
                    "com.mojang.blaze3d.systems.RenderSystem"
                else -> Forge1122TypeAndMemberMap.fqnRenames[scopeStr]
            }
            if (mappedScope != null && mappedScope != scopeStr) {
                call.setScope(StaticJavaParser.parseExpression(mappedScope))
                if (mappedScope == "RenderSystem") {
                    cu.addImport("com.mojang.blaze3d.systems.RenderSystem")
                } else if (mappedScope == "Direction") {
                    cu.addImport("net.minecraft.util.Direction")
                }
                changed = true
            }
        }

        val isClientPackage = cuPkg == "client" || cuPkg.startsWith("client.") || ".client." in ".$cuPkg."
        if (!isClientPackage) {
            val commonGameClassSet = projectItemFqns + projectBlockFqns + projectEntityFqns + projectTileFqns
            var sanitizedClientPlayer = false
            for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                val clsFqn = if (cuPkg.isEmpty()) cls.nameAsString else "$cuPkg.${cls.nameAsString}"
                if (clsFqn !in commonGameClassSet) continue
                if (cls.annotations.any { it.nameAsString == "OnlyIn" || it.nameAsString.endsWith(".OnlyIn") || it.nameAsString == "SideOnly" || it.nameAsString.endsWith(".SideOnly") }) continue
                for (method in cls.methods) {
                    if (method.annotations.any { it.nameAsString == "OnlyIn" || it.nameAsString.endsWith(".OnlyIn") || it.nameAsString == "SideOnly" || it.nameAsString.endsWith(".SideOnly") }) continue
                    val body = method.body.orElse(null) ?: continue
                    val bodyText = body.toString()
                    if ("EntityPlayerSP" !in bodyText && "ClientPlayerEntity" !in bodyText && ".player" !in bodyText) continue
                    if (Regex("""\.(movementInput|connection|sendChatMessage|renderArm)\b""").containsMatchIn(bodyText)) continue
                    for (fa in body.findAll(FieldAccessExpr::class.java).toList()) {
                        if (fa.findCompilationUnit().isEmpty) continue
                        val sc = fa.scope.toString()
                        if (fa.nameAsString == "player" && (sc == "Minecraft.getInstance()" || sc == "net.minecraft.client.Minecraft.getInstance()" || sc == "Minecraft.getMinecraft()" || sc == "net.minecraft.client.Minecraft.getMinecraft()")) {
                            fa.replace(StaticJavaParser.parseExpression("$distCompatPkg.ModporterLegacyDistCompat.getClientPlayer()"))
                            onNeedsDistCompat()
                            sanitizedClientPlayer = true
                            changed = true
                        }
                    }
                    for (ioe in body.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).toList()) {
                        if (ioe.findCompilationUnit().isEmpty) continue
                        if (ioe.type.asString().substringAfterLast('.') in setOf("EntityPlayerSP", "ClientPlayerEntity")) {
                            val targetExpr = ioe.expression
                            ioe.replace(StaticJavaParser.parseExpression("($targetExpr != null && $targetExpr == $distCompatPkg.ModporterLegacyDistCompat.getClientPlayer())"))
                            onNeedsDistCompat()
                            sanitizedClientPlayer = true
                            changed = true
                        }
                    }
                    for (vd in body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).toList()) {
                        if (vd.type.asString().substringAfterLast('.') in setOf("EntityPlayerSP", "ClientPlayerEntity")) {
                            vd.setType("net.minecraft.entity.player.PlayerEntity")
                            sanitizedClientPlayer = true
                            changed = true
                        }
                    }
                    for (ce in body.findAll(com.github.javaparser.ast.expr.CastExpr::class.java).toList()) {
                        if (ce.type.asString().substringAfterLast('.') in setOf("EntityPlayerSP", "ClientPlayerEntity")) {
                            ce.setType("net.minecraft.entity.player.PlayerEntity")
                            sanitizedClientPlayer = true
                            changed = true
                        }
                    }
                }
            }
            if (sanitizedClientPlayer) {
                val remText = cu.types.joinToString("\n") { it.toString() }
                cu.imports.removeIf { imp ->
                    (imp.nameAsString in setOf("net.minecraft.client.entity.EntityPlayerSP", "net.minecraft.client.entity.player.ClientPlayerEntity") &&
                        !Regex("""\b(EntityPlayerSP|ClientPlayerEntity)\b""").containsMatchIn(remText)) ||
                        (imp.nameAsString == "net.minecraft.client.Minecraft" && !Regex("""\bMinecraft\b""").containsMatchIn(remText))
                }
            }
        }

        return changed
    }

    private fun renderLegacyResourceLocationsClass(pkg: String): String = """package $pkg;

import java.util.Locale;
import net.minecraft.util.ResourceLocation;

/**
 * Preserves 1.12.2 permissive ResourceLocation casing and path characters on 1.16.5.
 */
public final class ModporterLegacyResourceLocations {
    private ModporterLegacyResourceLocations() {}

    public static String sanitizeNamespace(String raw) {
        String s = raw != null ? raw.toLowerCase(Locale.ROOT) : "minecraft";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_').append(Integer.toHexString(c));
            }
        }
        return sb.length() > 0 ? sb.toString() : "minecraft";
    }

    public static String sanitizePath(String raw) {
        String s = raw != null ? raw.toLowerCase(Locale.ROOT) : "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '/' || c == '_' || c == '.' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_').append(Integer.toHexString(c));
            }
        }
        String out = sb.toString();
        if (out.startsWith("textures/items/")) {
            return "textures/item/" + out.substring("textures/items/".length());
        }
        if (out.startsWith("textures/blocks/")) {
            return "textures/block/" + out.substring("textures/blocks/".length());
        }
        return out;
    }

    public static ResourceLocation of(String location) {
        String s = location != null ? location : "minecraft:";
        int colon = s.indexOf(':');
        if (colon >= 0) {
            return new ResourceLocation(sanitizeNamespace(s.substring(0, colon)), sanitizePath(s.substring(colon + 1)));
        }
        return new ResourceLocation("minecraft", sanitizePath(s));
    }

    public static ResourceLocation of(String namespaceIn, String pathIn) {
        return new ResourceLocation(sanitizeNamespace(namespaceIn), sanitizePath(pathIn));
    }
}
"""

    private fun renderLegacyDistCompatClass(pkg: String): String = """package $pkg;

import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockDisplayReader;
import net.minecraft.world.IBlockReader;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.loading.FMLEnvironment;

/**
 * Dist-safe common-to-client bridges that keep client-only descriptors out of common class bytecode.
 */
public final class ModporterLegacyDistCompat {
    private ModporterLegacyDistCompat() {}

    @Nullable
    public static PlayerEntity getClientPlayer() {
        if (FMLEnvironment.dist != Dist.CLIENT) return null;
        return DistExecutor.unsafeCallWhenOn(Dist.CLIENT, () -> ClientAccess::getPlayer);
    }

    public static void showGuiScreen(@Nullable Supplier<?> screenSupplier) {
        if (FMLEnvironment.dist != Dist.CLIENT || screenSupplier == null) return;
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientAccess.showScreen(screenSupplier.get()));
    }

    public static int getCombinedLight(@Nullable IBlockReader reader, @Nullable BlockPos pos, int fallback) {
        if (FMLEnvironment.dist == Dist.CLIENT && reader instanceof IBlockDisplayReader && pos != null) {
            return DistExecutor.unsafeCallWhenOn(Dist.CLIENT, () -> () -> ClientAccess.getCombinedLight((IBlockDisplayReader) reader, pos));
        }
        return fallback;
    }

    @FunctionalInterface
    public interface LegacyItemPropertyGetter {
        float apply(
            net.minecraft.item.ItemStack stack,
            @Nullable net.minecraft.world.World world,
            @Nullable net.minecraft.entity.LivingEntity entity
        );
    }

    public static void registerItemPropertyOverride(
        @Nullable net.minecraft.item.Item item,
        @Nullable net.minecraft.util.ResourceLocation key,
        @Nullable LegacyItemPropertyGetter getter
    ) {
        if (FMLEnvironment.dist != Dist.CLIENT || item == null || key == null || getter == null) return;
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientAccess.registerItemProperty(item, key, getter));
    }

    @OnlyIn(Dist.CLIENT)
    private static final class ClientAccess {
        @Nullable
        static PlayerEntity getPlayer() {
            return net.minecraft.client.Minecraft.getInstance().player;
        }

        static void showScreen(@Nullable Object candidate) {
            if (candidate instanceof net.minecraft.client.gui.screen.Screen) {
                net.minecraft.client.Minecraft.getInstance().displayGuiScreen((net.minecraft.client.gui.screen.Screen) candidate);
            }
        }

        static int getCombinedLight(IBlockDisplayReader display, BlockPos pos) {
            return net.minecraft.client.renderer.WorldRenderer.getCombinedLight(display, pos);
        }

        static void registerItemProperty(
            net.minecraft.item.Item item,
            net.minecraft.util.ResourceLocation key,
            LegacyItemPropertyGetter getter
        ) {
            net.minecraft.item.ItemModelsProperties.registerProperty(
                item,
                key,
                (stack, clientWorld, entity) -> getter.apply(stack, clientWorld, entity)
            );
        }
    }
}
"""

    private fun propagateClientDistAnnotations(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
    ): Boolean {
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        if (cuPkg == "client" || cuPkg.startsWith("client.") || ".client." in ".$cuPkg.") return false

        fun hasOnlyIn(node: com.github.javaparser.ast.nodeTypes.NodeWithAnnotations<*>): Boolean =
            node.annotations.any { it.nameAsString == "OnlyIn" || it.nameAsString.endsWith(".OnlyIn") }

        fun hasEnclosingOnlyIn(node: com.github.javaparser.ast.Node): Boolean {
            var cur = node.parentNode.orElse(null)
            while (cur != null) {
                val c = cur
                if (c is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration && hasOnlyIn(c)) return true
                cur = c.parentNode.orElse(null)
            }
            return false
        }

        fun isClientType(type: com.github.javaparser.ast.type.Type): Boolean {
            val ct = type as? ClassOrInterfaceType ?: return false
            val fqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ct)
            if (sdkContext?.targetIndex?.isClientOnlyClass(fqn) == true ||
                fqn.startsWith("net.minecraft.client.") ||
                fqn.startsWith("com.mojang.blaze3d.")
            ) {
                return true
            }
            val typeArgs = ct.typeArguments.orElse(null) ?: return false
            return typeArgs.any { arg ->
                when (arg) {
                    is ClassOrInterfaceType -> isClientType(arg)
                    is com.github.javaparser.ast.type.WildcardType ->
                        arg.extendedType.map(::isClientType).orElse(false) ||
                            arg.superType.map(::isClientType).orElse(false)
                    else -> false
                }
            }
        }

        var changed = false

        // Rule A: Annotate nested client handler classes implementing/extending @OnlyIn(CLIENT) types when safe
        for (nested in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            val enclosing = nested.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: continue
            if (hasOnlyIn(nested) || hasEnclosingOnlyIn(nested)) continue
            if ((nested.extendedTypes + nested.implementedTypes).none(::isClientType)) continue
            val nestedName = nested.nameAsString
            val usedInNonOnlyInEnclosing = enclosing.members.any { m ->
                m !== nested &&
                    (m !is com.github.javaparser.ast.nodeTypes.NodeWithAnnotations<*> || !hasOnlyIn(m)) &&
                    m.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == nestedName }
            }
            if (!usedInNonOnlyInEnclosing) {
                nested.addAnnotation(StaticJavaParser.parseAnnotation("@net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)"))
                changed = true
            }
        }

        val importedClientSimples = cu.imports
            .filter { !it.isStatic && !it.isAsterisk }
            .map { it.nameAsString }
            .filter { fqn ->
                fqn.startsWith("net.minecraft.client.") ||
                    fqn.startsWith("com.mojang.blaze3d.") ||
                    sdkContext?.targetIndex?.isClientOnlyClass(fqn) == true
            }
            .mapTo(HashSet()) { it.substringAfterLast('.') }

        // Rule B & C: Annotate methods with client signatures or client-only private helpers on common classes
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface || hasOnlyIn(cls) || hasEnclosingOnlyIn(cls)) continue
            if ((cls.extendedTypes + cls.implementedTypes).any(::isClientType)) continue

            for (method in cls.methods) {
                if (hasOnlyIn(method)) continue
                // The Forge event itself is present on both distributions, but its
                // constructor mentions PlayerController. EventBus inspects that constructor.
                val clientNetworkHandler = method.parameters.size == 1 &&
                    method.annotations.any { it.name.identifier == "SubscribeEvent" } &&
                    Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, method.getParameter(0).type)
                        .replace('$', '.') in setOf(
                            "net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedInEvent",
                            "net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedOutEvent",
                        )
                val sigHasClientType = clientNetworkHandler || isClientType(method.type) ||
                    method.parameters.any { isClientType(it.type) } ||
                    method.typeParameters.any { tp -> tp.typeBound.any(::isClientType) }
                if (sigHasClientType) {
                    val mName = method.nameAsString
                    val mParams = method.parameters.size
                    val calledFromNonOnlyIn = cls.members.any { member ->
                        member !== method &&
                            (member !is com.github.javaparser.ast.nodeTypes.NodeWithAnnotations<*> || !hasOnlyIn(member)) &&
                            member.findAll(MethodCallExpr::class.java).any { it.nameAsString == mName && it.arguments.size == mParams }
                    }
                    if (!calledFromNonOnlyIn) {
                        method.addAnnotation(StaticJavaParser.parseAnnotation("@net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)"))
                        changed = true
                    }
                }
            }

            for (method in cls.methods) {
                val bodyOpt = method.body
                if (bodyOpt.isPresent) {
                    val body = bodyOpt.get()
                    val bodyText = body.toString()
                    val netParam = method.parameters.firstOrNull { it.nameAsString == "net" }
                    if (netParam != null && ("net.minecraft." in bodyText || "net.minecraftforge." in bodyText)) {
                        netParam.setName("modporterNet")
                        for (ne in body.findAll(NameExpr::class.java).toList()) {
                            if (ne.nameAsString != "net") continue
                            val p = ne.parentNode.orElse(null)
                            if (p is FieldAccessExpr && p.name === ne) continue
                            if (p is MethodCallExpr && p.name === ne) continue
                            var chainNode: com.github.javaparser.ast.Node = ne
                            while (chainNode.parentNode.orElse(null) is FieldAccessExpr && (chainNode.parentNode.get() as FieldAccessExpr).scope === chainNode) {
                                chainNode = chainNode.parentNode.get()
                            }
                            val chain = chainNode.toString()
                            if (chain.startsWith("net.minecraft.") || chain.startsWith("net.minecraftforge.")) continue
                            ne.setName("modporterNet")
                        }
                        changed = true
                    }
                }
                if (hasOnlyIn(method) || method.body.isEmpty) continue
                val body = method.body.get()
                val bodyStr = body.toString()
                val bodyRefsClient = "net.minecraft.client." in bodyStr ||
                    "com.mojang.blaze3d." in bodyStr ||
                    body.findAll(ClassOrInterfaceType::class.java).any(::isClientType) ||
                    body.findAll(NameExpr::class.java).any { it.nameAsString in importedClientSimples }
                if (!bodyRefsClient) continue
                // A concrete packet may have a common constructor but a client-only payload.
                // Leave the override in place: stripping it can break a common abstract superclass.
                if (method.isPublic && !method.isStatic && method.type.isVoidType &&
                    method.parameters.size == 2 && method.typeParameters.isEmpty() &&
                    method.parameters.none { it.isVarArgs || it.nameAsString == "net" } &&
                    cls.methods.count { it.nameAsString == method.nameAsString } == 1 &&
                    body.statements.any { stmt ->
                        stmt.isExpressionStmt && stmt.asExpressionStmt().expression.isVariableDeclarationExpr &&
                            stmt.asExpressionStmt().expression.asVariableDeclarationExpr().variables.any { v ->
                                v.initializer.isPresent && v.type.isClassOrInterfaceType &&
                                    Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, v.type) == "net.minecraft.client.world.ClientWorld"
                            }
                    }
                ) {
                    val types = method.parameters.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) }
                    val callback = method.nameAsString == "handle" &&
                        method.annotations.any { it.nameAsString == "Override" } &&
                        types == listOf("net.minecraft.network.PacketBuffer", "net.minecraft.entity.player.PlayerEntity")
                    val chunkCallback = method.getParameter(0).typeAsString == "int" &&
                        types[1] == "net.minecraft.network.play.server.SChunkDataPacket"
                    val helper = "modporterClient_" + method.nameAsString
                    if ((callback || chunkCallback) && cls.members.none { it.isMethodDeclaration && it.asMethodDeclaration().nameAsString == helper }) {
                        val client = method.clone()
                        client.setName(helper)
                        client.annotations.clear()
                        client.setPublic(false)
                        client.setPrivate(true)
                        client.addAnnotation(StaticJavaParser.parseAnnotation(
                            "@net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)"))
                        val args = method.parameters.joinToString(", ") { it.nameAsString }
                        method.setBody(StaticJavaParser.parseBlock("""
                            {
                                if (net.minecraftforge.fml.loading.FMLEnvironment.dist != net.minecraftforge.api.distmarker.Dist.CLIENT) {
                                    throw new IllegalStateException("Client-bound packet received on a dedicated server");
                                }
                                this.$helper($args);
                            }
                        """.trimIndent()))
                        cls.addMember(client)
                        changed = true
                        continue
                    }
                }
                if (method.nameAsString == "onDataPacket" && method.parameters.size == 2) {
                    cu.addImport("net.minecraftforge.api.distmarker.Dist")
                    cu.addImport("net.minecraftforge.api.distmarker.OnlyIn")
                    method.addAnnotation(StaticJavaParser.parseAnnotation("@OnlyIn(Dist.CLIENT)"))
                    changed = true
                    continue
                }
                if (!method.isPrivate) continue
                val mName = method.nameAsString
                val calls = cu.findAll(MethodCallExpr::class.java).filter { it.nameAsString == mName }
                if (calls.isNotEmpty() && calls.all { call ->
                        val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        val encClass = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                        (encMethod != null && hasOnlyIn(encMethod)) || (encClass != null && hasOnlyIn(encClass))
                    }
                ) {
                    method.addAnnotation(StaticJavaParser.parseAnnotation("@net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)"))
                    changed = true
                }
            }
        }

        return changed
    }

    private fun applyTypeAndImportRenames(
        cu: CompilationUnit,
        resolvedTypeEdits: List<Pair<ClassOrInterfaceType, String>>,
        originalImportedBySimple: Map<String, String>,
    ): Boolean {
        var changed = false
        val fixedSimples = LinkedHashMap<String, String>()
        for (imp in cu.imports) {
            if (imp.isStatic || imp.isAsterisk) continue
            val name = imp.nameAsString
            val renamed = Forge1122TypeAndMemberMap.renameFqn(name)
            if (renamed == name) {
                fixedSimples.putIfAbsent(imp.name.identifier, name)
            }
        }
        val collidingTargetFqns = HashSet<String>()
        val obsoleteWildcardPkgs = setOf(
            "net.minecraft.init",
            "net.minecraft.client.model",
            "net.minecraftforge.fml.common.event",
            "net.minecraft.world.gen.structure",
            "net.minecraft.world.gen.structure.template",
            "net.minecraftforge.event.terraingen",
            "net.minecraftforge.client.resource",
            "net.minecraftforge.fml.common.network.internal",
            "net.minecraft.world.gen.layer",
            "net.minecraft.village",
            "net.minecraft.world.storage.loot",
        )
        for (imp in cu.imports.toList()) {
            if (imp.isAsterisk && !imp.isStatic && imp.nameAsString in obsoleteWildcardPkgs) {
                imp.remove()
                changed = true
                continue
            }
            if (imp.isAsterisk || imp.isStatic) continue
            val name = imp.nameAsString
            val renamed = Forge1122TypeAndMemberMap.renameFqn(name)
            if (renamed != name) {
                val simple = renamed.substringAfterLast('.')
                val conflict = fixedSimples[simple]
                if (conflict != null && conflict != renamed) {
                    collidingTargetFqns += renamed
                    imp.remove()
                } else {
                    fixedSimples.putIfAbsent(simple, renamed)
                    imp.setName(renamed)
                }
                changed = true
            }
        }

        val replaced = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceType, Boolean>())
        fun applyTargetType(type: ClassOrInterfaceType, targetFqn: String) {
            replaced += type
            val targetSimple = targetFqn.substringAfterLast('.')
            val importedMatch = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == targetFqn }
            var declaredNestedShadow = false
            var anc: com.github.javaparser.ast.Node? = type.parentNode.orElse(null)
            while (anc != null) {
                if (anc is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration &&
                    anc.members.any { m -> m is com.github.javaparser.ast.body.TypeDeclaration<*> && m.nameAsString == targetSimple }
                ) {
                    declaredNestedShadow = true
                    break
                }
                anc = anc.parentNode.orElse(null)
            }
            val simpleConflict = fixedSimples[targetSimple].let { it != null && it != targetFqn } || targetFqn in collidingTargetFqns || declaredNestedShadow
            if (simpleConflict) {
                val pkgPart = targetFqn.substringBeforeLast('.', "")
                if (pkgPart.isNotEmpty()) type.setScope(StaticJavaParser.parseClassOrInterfaceType(pkgPart))
                type.setName(targetSimple)
            } else if (type.scope.isPresent || !importedMatch) {
                if (type.scope.isPresent) {
                    val pkgPart = targetFqn.substringBeforeLast('.', "")
                    if (pkgPart.isNotEmpty()) type.setScope(StaticJavaParser.parseClassOrInterfaceType(pkgPart))
                    type.setName(targetSimple)
                } else {
                    type.setName(targetSimple)
                    cu.addImport(targetFqn)
                    fixedSimples.putIfAbsent(targetSimple, targetFqn)
                }
            } else {
                type.setName(targetSimple)
            }
            changed = true
        }

        for ((type, targetFqn) in resolvedTypeEdits) {
            if (type in replaced || type.findCompilationUnit().isEmpty) continue
            applyTargetType(type, targetFqn)
        }

        // Also upgrade any ClassOrInterfaceType nodes inside newly synthesized subtrees (e.g. PotionEffect -> EffectInstance, BlockPos.MutableBlockPos -> BlockPos.Mutable)
        for (type in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (type in replaced || type.findCompilationUnit().isEmpty) continue
            val rawFqn = if (type.scope.isPresent) {
                val sc = type.scope.get().nameWithScope
                originalImportedBySimple[sc]?.let { "$it.${type.nameAsString}" } ?: type.nameWithScope
            } else {
                originalImportedBySimple[type.nameAsString]
            }
            if (rawFqn != null) {
                val targetFqn = Forge1122TypeAndMemberMap.renameFqn(rawFqn)
                if (targetFqn != rawFqn) {
                    applyTargetType(type, targetFqn)
                }
            }
        }

        // Upgrade 1-arg generic arity on `LivingRenderer<T>` / `MobRenderer<T>` / `LayerRenderer<T>` -> 2-arg `<T, ?>`
        for (type in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (type.findCompilationUnit().isEmpty) continue
            if (type.nameAsString !in setOf("LivingRenderer", "MobRenderer", "LayerRenderer")) continue
            val tArgs = type.typeArguments.orElse(null) ?: continue
            if (tArgs.size != 1) continue
            val p = type.parentNode.orElse(null)
            if (p is ObjectCreationExpr && p.type === type) continue
            if (p is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration && type in p.extendedTypes) {
                val a0 = tArgs[0]
                val modelArg = if (a0 is com.github.javaparser.ast.type.WildcardType) {
                    StaticJavaParser.parseType("net.minecraft.client.renderer.entity.model.EntityModel<?>")
                } else {
                    StaticJavaParser.parseType("net.minecraft.client.renderer.entity.model.EntityModel<$a0>")
                }
                tArgs.add(modelArg)
            } else {
                tArgs.add(com.github.javaparser.ast.type.WildcardType())
            }
            changed = true
        }
        return changed
    }

    private fun stripInactiveOptionalContracts(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
        cuPkg: String = "",
        projectCallsWithCallerClass: List<Pair<String, String>> = emptyList(),
        projectMethodsByFqn: Map<String, Set<String>> = emptyMap(),
        projectSuperFqnsByFqn: Map<String, List<String>> = emptyMap(),
    ): Boolean {
        val usesOptional = cu.imports.any {
            it.nameAsString == "net.minecraftforge.fml.common.Optional" ||
                it.nameAsString.startsWith("net.minecraftforge.fml.common.Optional.")
        } || cu.toString().contains("Optional.Interface") || cu.toString().contains("Optional.Method")
        if (!usesOptional) return false

        val activeMods = sdkContext?.activeRuntimeModIds.orEmpty()
        var changed = false
        val strippedIfaces = HashSet<String>()

        fun extractStringMember(ann: com.github.javaparser.ast.expr.AnnotationExpr, key: String): String? {
            if (ann is NormalAnnotationExpr) {
                val v = ann.pairs.firstOrNull { it.nameAsString == key }?.value ?: return null
                if (v.isStringLiteralExpr) return v.asStringLiteralExpr().asString()
            }
            return null
        }

        fun isOptionalInterfaceAnn(ann: com.github.javaparser.ast.expr.AnnotationExpr): Boolean {
            val n = ann.nameAsString
            return n == "Interface" || n == "Optional.Interface" || n.endsWith(".Optional.Interface")
        }

        fun isOptionalInterfaceListAnn(ann: com.github.javaparser.ast.expr.AnnotationExpr): Boolean {
            val n = ann.nameAsString
            return n == "InterfaceList" || n == "Optional.InterfaceList" || n.endsWith(".Optional.InterfaceList")
        }

        fun isOptionalMethodAnn(ann: com.github.javaparser.ast.expr.AnnotationExpr): Boolean {
            val n = ann.nameAsString
            return n == "Method" || n == "Optional.Method" || n.endsWith(".Optional.Method")
        }

        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            val clsStrippedIfaces = HashSet<String>()
            for (ann in cls.annotations.toList()) {
                if (isOptionalInterfaceAnn(ann)) {
                    val modid = extractStringMember(ann, "modid")
                    val iface = extractStringMember(ann, "iface")
                    ann.remove()
                    changed = true
                    if (modid != null && modid.lowercase() !in activeMods && iface != null) {
                        strippedIfaces += iface
                        clsStrippedIfaces += iface
                        cls.implementedTypes.removeIf { impl ->
                            impl.nameAsString == iface.substringAfterLast('.') || impl.nameWithScope == iface
                        }
                    }
                } else if (isOptionalInterfaceListAnn(ann)) {
                    for (inner in ann.findAll(NormalAnnotationExpr::class.java)) {
                        if (isOptionalInterfaceAnn(inner)) {
                            val modid = extractStringMember(inner, "modid")
                            val iface = extractStringMember(inner, "iface")
                            if (modid != null && modid.lowercase() !in activeMods && iface != null) {
                                strippedIfaces += iface
                                clsStrippedIfaces += iface
                                cls.implementedTypes.removeIf { impl ->
                                    impl.nameAsString == iface.substringAfterLast('.') || impl.nameWithScope == iface
                                }
                            }
                        }
                    }
                    ann.remove()
                    changed = true
                }
            }
            val clsKey = "$cuPkg.${cls.nameAsString}"
            for (method in cls.methods.toList()) {
                val mAnn = method.annotations.firstOrNull(::isOptionalMethodAnn) ?: continue
                val modid = extractStringMember(mAnn, "modid") ?: (mAnn as? SingleMemberAnnotationExpr)?.memberValue?.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString()
                mAnn.remove()
                changed = true
                if (modid != null && modid.lowercase() !in activeMods) {
                    val calledExternally = projectCallsWithCallerClass.any { (callerKey, mName) ->
                        mName == method.nameAsString && callerKey != clsKey
                    }
                    val calledElsewhereInClass = cls.findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString == method.nameAsString &&
                            call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null) !== method
                    }
                    if (calledExternally || calledElsewhereInClass) {
                        method.annotations.removeIf { it.nameAsString == "Override" }
                        method.body.ifPresent { body ->
                            val retStmt = when (method.type.asString()) {
                                "void" -> null
                                "boolean" -> "return false;"
                                "byte", "short", "int", "long", "float", "double" -> "return 0;"
                                "char" -> "return '\\0';"
                                else -> "return null;"
                            }
                            body.statements.clear()
                            if (retStmt != null) {
                                body.addStatement(StaticJavaParser.parseStatement(retStmt))
                            }
                        }
                    } else {
                        method.remove()
                    }
                }
            }
            if (clsStrippedIfaces.isNotEmpty()) {
                val remainingSupers = (cls.extendedTypes + cls.implementedTypes).map {
                    Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it)
                }
                val ancQueue = ArrayDeque<String>(remainingSupers)
                val visitedAnc = HashSet<String>()
                var allAncestorsKnown = sdkContext != null
                while (ancQueue.isNotEmpty()) {
                    val fqn = ancQueue.removeFirst()
                    if (!visitedAnc.add(fqn) || fqn == "java.lang.Object") continue
                    val projSup = projectSuperFqnsByFqn[fqn]
                    if (projSup != null) {
                        ancQueue.addAll(projSup)
                    } else if (sdkContext?.targetIndex?.hasClass(fqn) == true) {
                        sdkContext.targetIndex.ancestors(fqn).forEach { anc -> visitedAnc += anc }
                    } else if (sdkContext?.sourceIndex?.hasClass(fqn) == true) {
                        sdkContext.sourceIndex.ancestors(fqn).forEach { anc -> visitedAnc += anc }
                    } else {
                        allAncestorsKnown = false
                    }
                }
                val strippedSimpleNames = clsStrippedIfaces.mapTo(HashSet()) { it.substringAfterLast('.') }
                val strippedPkgPrefixes = clsStrippedIfaces.mapTo(HashSet()) { f ->
                    val pts = f.split('.')
                    if (pts.size >= 2) "${pts[0]}.${pts[1]}." else "$f."
                }
                val knownInheritedMethods = hashSetOf("toString", "equals", "hashCode", "clone", "finalize")
                if (allAncestorsKnown) {
                    for (anc in visitedAnc) {
                        projectMethodsByFqn[anc]?.let(knownInheritedMethods::addAll)
                        sdkContext?.targetIndex?.declaredMethods(anc)?.forEach { knownInheritedMethods += it.name }
                        sdkContext?.sourceIndex?.declaredMethods(anc)?.forEach { knownInheritedMethods += it.name }
                    }
                }
                for (method in cls.methods) {
                    if (method.annotations.none { it.nameAsString == "Override" }) continue
                    val shouldStrip = if (allAncestorsKnown) {
                        method.nameAsString !in knownInheritedMethods
                    } else {
                        val sigMentionsStrippedPkg = method.parameters.any { p ->
                            val r = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, p.type)
                            p.typeAsString.substringAfterLast('.') in strippedSimpleNames ||
                                strippedPkgPrefixes.any { r.startsWith(it) }
                        }
                        sigMentionsStrippedPkg
                    }
                    if (shouldStrip) {
                        method.annotations.removeIf { it.nameAsString == "Override" }
                        changed = true
                    }
                }
                for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                    call.arguments.forEachIndexed { idx, arg ->
                        if (arg is com.github.javaparser.ast.expr.ThisExpr) {
                            val resolvedParamType = runCatching { call.resolve().getParam(idx).describeType() }.getOrNull()
                            val matchedIface = if (resolvedParamType != null && resolvedParamType in clsStrippedIfaces) {
                                resolvedParamType
                            } else if (resolvedParamType == null && ("register" in call.nameAsString.lowercase() || call.nameAsString == "post")) {
                                val scopeSimple = call.scope.orElse(null)?.toString()?.substringBefore('.')
                                val impPkg = scopeSimple?.let { s ->
                                    cu.imports.firstOrNull { !it.isAsterisk && it.name.identifier == s }?.nameAsString?.substringBeforeLast('.')
                                }?.substringBeforeLast('.')
                                if (impPkg != null) clsStrippedIfaces.singleOrNull { it.startsWith("$impPkg.") } else null
                            } else null
                            if (matchedIface != null) {
                                arg.replace(StaticJavaParser.parseExpression("(($matchedIface) (Object) this)"))
                                changed = true
                            }
                        }
                    }
                }
            }
        }

        if (cu.imports.removeIf {
                it.nameAsString == "net.minecraftforge.fml.common.Optional" ||
                    it.nameAsString.startsWith("net.minecraftforge.fml.common.Optional.")
            }
        ) {
            changed = true
        }

        if (strippedIfaces.isNotEmpty()) {
            val bodyText = cu.types.joinToString("\n") { it.toString() }
            cu.imports.removeIf { imp ->
                !imp.isAsterisk && !imp.isStatic &&
                    !Regex("\\b${Regex.escape(imp.name.identifier)}\\b").containsMatchIn(bodyText)
            }
        }
        return changed
    }

    private fun pruneIncompatibleMixinMembers(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
    ): Boolean {
        val targetIndex = sdkContext?.targetIndex ?: return false
        val hasMixin = cu.imports.any { it.nameAsString.startsWith("org.spongepowered.asm.mixin.") } || "@Mixin" in cu.toString()
        if (!hasMixin) return false

        var changed = false
        val hookAnns = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "Overwrite")

        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            val mixinAnn = cls.annotations.firstOrNull {
                it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin")
            } ?: continue
            val targetExprs = when (mixinAnn) {
                is SingleMemberAnnotationExpr -> listOf(mixinAnn.memberValue)
                is NormalAnnotationExpr -> mixinAnn.pairs
                    .filter { it.nameAsString in setOf("value", "targets") }
                    .flatMap { pair ->
                        val v = pair.value
                        if (v is com.github.javaparser.ast.expr.ArrayInitializerExpr) v.values.toList() else listOf(v)
                    }
                else -> emptyList()
            }
            val resolvedTargets = targetExprs.mapNotNull { expr ->
                when {
                    expr is com.github.javaparser.ast.expr.ClassExpr && expr.type is ClassOrInterfaceType ->
                        Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, expr.type as ClassOrInterfaceType)
                    expr.isStringLiteralExpr -> expr.asStringLiteralExpr().asString().replace('/', '.')
                    else -> null
                }
            }.filter { targetIndex.hasClass(it) }
            if (resolvedTargets.isEmpty()) continue

            val validTargetMethodNames = resolvedTargets.flatMap { tgt ->
                targetIndex.ancestors(tgt).flatMap { anc -> targetIndex.declaredMethods(anc).map { it.name } }
            }.toSet()

            val removedShadowMethods = HashSet<String>()
            for (method in cls.methods.toList()) {
                val isShadow = method.annotations.any { it.nameAsString == "Shadow" || it.nameAsString.endsWith(".Shadow") }
                if (!isShadow) continue
                val sigMentionsLegacyBridge = "ModporterLegacy" in method.typeAsString ||
                    method.parameters.any { "ModporterLegacy" in it.typeAsString }
                if (sigMentionsLegacyBridge || method.nameAsString !in validTargetMethodNames) {
                    removedShadowMethods += method.nameAsString
                    method.remove()
                    changed = true
                }
            }

            for (method in cls.methods.toList()) {
                val hookAnn = method.annotations.firstOrNull { ann ->
                    val s = ann.nameAsString.substringAfterLast('.')
                    s in hookAnns
                } ?: continue
                val callsRemovedShadow = removedShadowMethods.isNotEmpty() &&
                    method.findAll(MethodCallExpr::class.java).any { it.nameAsString in removedShadowMethods && it.scope.map { s -> s.toString() == "this" }.orElse(true) }
                var missingTargetMethod = false
                if (hookAnn is NormalAnnotationExpr) {
                    val methodPair = hookAnn.pairs.firstOrNull { it.nameAsString == "method" }?.value
                    val methodSpecs = when {
                        methodPair == null -> emptyList()
                        methodPair.isStringLiteralExpr -> listOf(methodPair.asStringLiteralExpr().asString())
                        methodPair is com.github.javaparser.ast.expr.ArrayInitializerExpr ->
                            methodPair.values.filter { it.isStringLiteralExpr }.map { it.asStringLiteralExpr().asString() }
                        else -> emptyList()
                    }
                    if (methodSpecs.isNotEmpty()) {
                        val anyValid = methodSpecs.any { spec ->
                            val cleanName = spec.substringBefore('(').substringAfterLast(';').substringAfterLast('.').trim()
                            cleanName == "<init>" || cleanName == "<clinit>" || cleanName.startsWith("func_") || cleanName in validTargetMethodNames
                        }
                        if (!anyValid) missingTargetMethod = true
                    }
                } else if (hookAnn.nameAsString.substringAfterLast('.') == "Overwrite" && method.nameAsString !in validTargetMethodNames) {
                    missingTargetMethod = true
                }
                if (callsRemovedShadow || missingTargetMethod) {
                    method.remove()
                    changed = true
                }
            }
        }
        return changed
    }

    private fun deReflectPrivateValues(
        cu: CompilationUnit,
        compatPkg: String,
        discoveredAts: MutableSet<String>,
        onNeedsWorldCompat: () -> Unit,
    ): Boolean {
        val calls = cu.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString in setOf("getPrivateValue", "setPrivateValue") &&
                call.scope.map { it.toString().substringAfterLast('.') in setOf("ReflectionHelper", "ObfuscationReflectionHelper") }.orElse(false)
        }
        if (calls.isEmpty()) return false

        fun foldString(expr: com.github.javaparser.ast.expr.Expression): String? = when {
            expr.isStringLiteralExpr -> expr.asStringLiteralExpr().value
            expr is com.github.javaparser.ast.expr.BinaryExpr && expr.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS -> {
                val l = foldString(expr.left)
                val r = foldString(expr.right)
                if (l != null && r != null) l + r else null
            }
            else -> null
        }

        data class FieldSpec(val ownerFqn: String, val mcpName: String, val atLine: String?)
        val knownFieldsByName = mapOf(
            ("net.minecraft.client.renderer.color.BlockColors" to "colors") to FieldSpec("net.minecraft.client.renderer.color.BlockColors", "colors", "public-f net.minecraft.client.renderer.color.BlockColors field_186725_a # colors"),
            ("net.minecraft.client.renderer.color.BlockColors" to "field_186725_a") to FieldSpec("net.minecraft.client.renderer.color.BlockColors", "colors", "public-f net.minecraft.client.renderer.color.BlockColors field_186725_a # colors"),
            ("net.minecraft.entity.passive.horse.AbstractHorseEntity" to "horseChest") to FieldSpec("net.minecraft.entity.passive.horse.AbstractHorseEntity", "horseChest", "public net.minecraft.entity.passive.horse.AbstractHorseEntity field_110296_bG # horseChest"),
            ("net.minecraft.entity.passive.horse.AbstractHorseEntity" to "field_110296_bG") to FieldSpec("net.minecraft.entity.passive.horse.AbstractHorseEntity", "horseChest", "public net.minecraft.entity.passive.horse.AbstractHorseEntity field_110296_bG # horseChest"),
            ("net.minecraft.entity.MobEntity" to "inventoryHandsDropChances") to FieldSpec("net.minecraft.entity.MobEntity", "inventoryHandsDropChances", "public net.minecraft.entity.MobEntity field_82174_bp # inventoryHandsDropChances"),
            ("net.minecraft.entity.MobEntity" to "field_82174_bp") to FieldSpec("net.minecraft.entity.MobEntity", "inventoryHandsDropChances", "public net.minecraft.entity.MobEntity field_82174_bp # inventoryHandsDropChances"),
            ("net.minecraft.entity.MobEntity" to "inventoryArmorDropChances") to FieldSpec("net.minecraft.entity.MobEntity", "inventoryArmorDropChances", "public net.minecraft.entity.MobEntity field_184655_bs # inventoryArmorDropChances"),
            ("net.minecraft.entity.MobEntity" to "field_184655_bs") to FieldSpec("net.minecraft.entity.MobEntity", "inventoryArmorDropChances", "public net.minecraft.entity.MobEntity field_184655_bs # inventoryArmorDropChances"),
            ("net.minecraft.world.World" to "worldInfo") to FieldSpec("net.minecraft.world.World", "worldInfo", "public-f net.minecraft.world.World field_72986_A # worldInfo"),
            ("net.minecraft.world.World" to "field_72986_A") to FieldSpec("net.minecraft.world.World", "worldInfo", "public-f net.minecraft.world.World field_72986_A # worldInfo"),
        )
        val knownFieldsByIndex = mapOf(
            ("net.minecraft.client.renderer.color.BlockColors" to 0) to FieldSpec("net.minecraft.client.renderer.color.BlockColors", "colors", "public-f net.minecraft.client.renderer.color.BlockColors field_186725_a # colors"),
        )

        var changed = false
        for (call in calls) {
            if (call.findCompilationUnit().isEmpty) continue
            val ownerExpr = call.arguments.firstOrNull() as? com.github.javaparser.ast.expr.ClassExpr ?: continue
            val rawOwner = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ownerExpr.type)
            val ownerFqn = Forge1122TypeAndMemberMap.fqnRenames[rawOwner] ?: rawOwner
            if (call.nameAsString == "getPrivateValue" && call.arguments.size >= 3) {
                val instExpr = call.getArgument(1)
                val nameArgs = call.arguments.drop(2)
                val spec = if (nameArgs.size == 1 && nameArgs[0].isIntegerLiteralExpr) {
                    knownFieldsByIndex[ownerFqn to nameArgs[0].asIntegerLiteralExpr().asInt()]
                } else {
                    nameArgs.mapNotNull(::foldString).firstNotNullOfOrNull { knownFieldsByName[ownerFqn to it] }
                }
                if (spec != null) {
                    spec.atLine?.let { discoveredAts += it }
                    call.replace(StaticJavaParser.parseExpression("((${spec.ownerFqn}) ($instExpr)).${spec.mcpName}"))
                    changed = true
                }
            } else if (call.nameAsString == "setPrivateValue" && call.arguments.size >= 4) {
                val instExpr = call.getArgument(1)
                val valExpr = call.getArgument(2)
                val names = call.arguments.drop(3).mapNotNull(::foldString)
                if (ownerFqn == "net.minecraft.world.World" && names.any { it == "chunkProvider" || it == "field_73020_y" }) {
                    onNeedsWorldCompat()
                    cu.addImport("$compatPkg.ModporterLegacyWorldCompat")
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.setChunkProvider($instExpr, $valExpr)"))
                    changed = true
                } else {
                    val spec = names.firstNotNullOfOrNull { knownFieldsByName[ownerFqn to it] }
                    if (spec != null) {
                        spec.atLine?.let { discoveredAts += it }
                        call.replace(StaticJavaParser.parseExpression("((${spec.ownerFqn}) ($instExpr)).${spec.mcpName} = ($valExpr)"))
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun deferClientResources(cu: CompilationUnit, methods: Set<String>): Boolean {
        var changed = false
        for (m in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
            val event = m.parameters.singleOrNull() ?: continue
            if (event.typeAsString.substringAfterLast('.') != "FMLPreInitializationEvent") continue
            val last = m.body.orElse(null)?.statements?.lastOrNull() as? com.github.javaparser.ast.stmt.IfStmt ?: continue
            if (last.elseStmt.isPresent || last.condition.toString() != "${event.nameAsString}.getSide().isClient()" ||
                !last.thenStmt.isExpressionStmt) continue
            val call = last.thenStmt.asExpressionStmt().expression as? MethodCallExpr ?: continue
            if (call.arguments.singleOrNull()?.toString() != "Minecraft.getMinecraft().getResourceManager()") continue
            val owner = cu.imports.singleOrNull { it.name.identifier == call.scope.orElse(null)?.toString() }?.nameAsString ?: continue
            if ("$owner.${call.nameAsString}" !in methods) continue
            last.setThenStmt(StaticJavaParser.parseStatement("""
                net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().addListener(
                    (net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent modporterSetup) ->
                        modporterSetup.enqueueWork(() -> { $call; }));
            """.trimIndent()))
            changed = true
        }
        return changed
    }

    private fun migrateUnboundKeys(cu: CompilationUnit): Boolean {
        val target = "net.minecraft.client.settings.KeyBinding"
        val keyboard = cu.imports.any { !it.isStatic && it.nameAsString == "org.lwjgl.input.Keyboard" }
        var changed = false
        for (creation in cu.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 3 || creation.type.nameAsString != "KeyBinding" ||
                Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, creation.type) != target) continue
            val code = creation.getArgument(1).toString()
            if (code == "0" || (keyboard && code == "Keyboard.KEY_NONE") || code == "org.lwjgl.input.Keyboard.KEY_NONE") {
                creation.setArgument(1, StaticJavaParser.parseExpression("org.lwjgl.glfw.GLFW.GLFW_KEY_UNKNOWN"))
                changed = true
            }
        }
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.extendedTypes.none { it.nameAsString == "KeyBinding" && Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) == target }) continue
            for (ctor in cls.constructors) {
                val invoke = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                if (invoke.isThis || invoke.arguments.size != 3 || !invoke.getArgument(1).isNameExpr) continue
                val key = invoke.getArgument(1).asNameExpr().nameAsString
                if (ctor.parameters.none { it.typeAsString == "int" && it.nameAsString == key }) continue
                invoke.setArgument(1, StaticJavaParser.parseExpression("$key == 0 ? org.lwjgl.glfw.GLFW.GLFW_KEY_UNKNOWN : $key"))
                changed = true
            }
        }
        return changed
    }

    private fun migrateIndexedEffect(cu: CompilationUnit, pkg: String): Boolean {
        var changed = false
        for (creation in cu.findAll(ObjectCreationExpr::class.java)) {
            val members = creation.anonymousClassBody.orElse(null) ?: continue
            if (creation.arguments.size != 2 || Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, creation.type) != "net.minecraft.potion.Effect") continue
            val getter = members.filter { it.isMethodDeclaration }.map { it.asMethodDeclaration() }.singleOrNull {
                it.nameAsString == "getStatusIconIndex" && it.parameters.isEmpty() && it.typeAsString == "int"
            } ?: continue
            val body = getter.body.orElse(null)?.statements ?: continue
            if (body.size != 2 || !body[0].isExpressionStmt || !body[1].isReturnStmt) continue
            val bind = body[0].asExpressionStmt().expression as? MethodCallExpr ?: continue
            if (bind.nameAsString != "bindTexture" || bind.arguments.size != 1 || !bind.getArgument(0).isNameExpr) continue
            val texture = bind.getArgument(0).asNameExpr().nameAsString
            val slot = body[1].asReturnStmt().expression.orElse(null) as? NameExpr ?: continue
            val cls = creation.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (cls.fields.none { f -> f.isStatic && f.isFinal && f.variables.any {
                    it.nameAsString == texture && Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) == "net.minecraft.util.ResourceLocation"
                } } || cls.fields.none { f -> !f.isStatic && f.variables.any { it.nameAsString == slot.nameAsString && it.typeAsString == "int" } }) continue
            creation.setType(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyModels.IndexedEffect"))
            members.add(StaticJavaParser.parseBodyDeclaration(
                "@Override public net.minecraft.util.ResourceLocation modporterEffectIcon() { return $texture; }"))
            members.add(StaticJavaParser.parseBodyDeclaration(
                "@Override public int modporterEffectSlot() { return $slot; }"))
            changed = true
        }
        return changed
    }

    private fun migrateRegistryAndCameraReads(cu: CompilationUnit): Boolean {
        if (cu.imports.none { it.nameAsString == "net.minecraftforge.fml.relauncher.ReflectionHelper" }) return false
        var changed = false
        for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            for (method in cls.methods) {
                val body = method.body.orElse(null) ?: continue
                val head = body.statements.firstOrNull()?.takeIf { it.isExpressionStmt }
                    ?.asExpressionStmt()?.expression ?: continue
                if (!head.isVariableDeclarationExpr) continue
                val declaration = head.asVariableDeclarationExpr().variables.singleOrNull() ?: continue
                val lookup = declaration.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (lookup.nameAsString != "getPrivateValue" || lookup.scope.orElse(null)?.toString() != "ReflectionHelper" ||
                    lookup.arguments.size != 4 || !lookup.getArgument(0).isClassExpr ||
                    !lookup.getArgument(1).isNullLiteralExpr ||
                    Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, lookup.getArgument(0).asClassExpr().type) !=
                        "net.minecraft.advancements.CriteriaTriggers" ||
                    lookup.arguments.drop(2).map { it.toString() } != listOf("\"REGISTRY\"", "\"field_192139_s\"")) continue
                // Only direct, discarded put(trigger.getId(), trigger) statements. Other map
                // uses (including inspecting the previous value) need a different migration.
                val puts = body.statements.drop(1)
                if (puts.isEmpty()) continue
                val triggers = puts.mapNotNull { stmt ->
                    if (!stmt.isExpressionStmt) return@mapNotNull null
                    val put = stmt.asExpressionStmt().expression as? MethodCallExpr ?: return@mapNotNull null
                    if (put.nameAsString != "put" || put.arguments.size != 2 ||
                        put.scope.orElse(null)?.toString() != declaration.nameAsString || !put.getArgument(1).isNameExpr)
                        return@mapNotNull null
                    val trigger = put.getArgument(1).asNameExpr().nameAsString
                    if (put.getArgument(0).toString() != "$trigger.getId()" || trigger == declaration.nameAsString ||
                        cls.fields.none { f -> f.isStatic && f.variables.any { it.nameAsString == trigger } })
                        return@mapNotNull null
                    trigger
                }
                if (triggers.size != puts.size || triggers.distinct().size != triggers.size) continue
                body.statements.removeAt(0)
                for ((stmt, trigger) in puts.zip(triggers)) {
                    stmt.asExpressionStmt().setExpression(StaticJavaParser.parseExpression(
                        "net.minecraft.advancements.CriteriaTriggers.register($trigger)"))
                }
                changed = true
            }
            if (cu.imports.none { it.nameAsString == "net.minecraft.client.renderer.ActiveRenderInfo" } ||
                cu.imports.none { it.nameAsString == "net.minecraft.util.math.Vec3d" }) continue
            for (field in cls.fields.toList()) {
                if (!field.isStatic || !field.isPrivate || !field.isFinal) continue
                val variable = field.variables.singleOrNull() ?: continue
                if (variable.initializer.isPresent ||
                    Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, variable.type) != "java.lang.reflect.Field") continue
                val key = variable.nameAsString
                if (cu.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).count { it.identifier == key } != 4) continue
                val init = cls.members.filterIsInstance<com.github.javaparser.ast.body.InitializerDeclaration>().singleOrNull {
                    val stmts = it.body.statements
                    if (!it.isStatic || stmts.size != 2 || !stmts[1].isExpressionStmt) return@singleOrNull false
                    val access = stmts[1].asExpressionStmt().expression as? MethodCallExpr ?: return@singleOrNull false
                    stmts[0].toString() == "$key = ReflectionHelper.findField(ActiveRenderInfo.class, \"position\", \"field_178811_e\");" &&
                        access.nameAsString == "setAccessible" && access.scope.orElse(null)?.toString() == key &&
                        access.arguments.singleOrNull()?.toString() == "true"
                } ?: continue
                val read = cls.findAll(com.github.javaparser.ast.stmt.TryStmt::class.java).singleOrNull {
                    it.resources.isEmpty() && it.finallyBlock.isEmpty &&
                        it.catchClauses.singleOrNull()?.let { c -> c.parameter.typeAsString == "IllegalAccessException" &&
                            c.body.statements.singleOrNull()?.toString() == "return;" } == true &&
                        it.tryBlock.statements.singleOrNull()?.toString()?.endsWith(" = (Vec3d) $key.get(null);") == true
                } ?: continue
                val assign = read.tryBlock.statements[0].asExpressionStmt().expression as? com.github.javaparser.ast.expr.AssignExpr ?: continue
                if (!assign.target.isNameExpr) continue
                read.replace(StaticJavaParser.parseStatement("${assign.target} = net.minecraft.client.Minecraft.getInstance().gameRenderer.getActiveRenderInfo().getProjectedView();"))
                init.remove()
                field.remove()
                changed = true
            }
        }
        return changed
    }

    // A cached read-only Field referring to the removed biome name has no AT target.
    // Use the same registry path as the direct field migration. Require a closed set of
    // references, including every other compilation unit, before changing its type.
    private fun migrateBiomeNameReader(cu: CompilationUnit, usedElsewhere: (String) -> Boolean): Boolean {
        val biome = "net.minecraft.world.biome.Biome"
        var changed = false
        for (lookup in cu.findAll(MethodCallExpr::class.java)) {
            if (lookup.nameAsString != "findField" || lookup.arguments.size != 3 ||
                lookup.scope.orElse(null)?.toString()?.let { owner ->
                    owner == "net.minecraftforge.fml.relauncher.ReflectionHelper" ||
                        (owner == "ReflectionHelper" && cu.imports.any {
                            !it.isStatic && it.nameAsString == "net.minecraftforge.fml.relauncher.ReflectionHelper"
                        })
                } != true ||
                !lookup.getArgument(0).isClassExpr ||
                Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, lookup.getArgument(0).asClassExpr().type) != biome ||
                lookup.arguments.drop(1).map { it.toString() } != listOf("\"biomeName\"", "\"field_76791_y\"")) continue
            val assignment = lookup.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr ?: continue
            if (!assignment.target.isNameExpr || assignment.value !== lookup ||
                assignment.operator != com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) continue
            val handle = assignment.target.asNameExpr().nameAsString
            val cls = lookup.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val field = cls.fields.singleOrNull {
                it.isStatic && it.variables.size == 1 && it.getVariable(0).nameAsString == handle &&
                    !it.getVariable(0).initializer.isPresent &&
                    Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.getVariable(0).type) == "java.lang.reflect.Field"
            } ?: continue
            if (usedElsewhere(handle) || cu.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
                    .count { it.identifier == handle } != 4) continue
            val reads = cu.findAll(NameExpr::class.java).filter { it.nameAsString == handle && it !== assignment.target }
            if (reads.size != 2 || reads.none { it.parentNode.orElse(null)?.toString() == "$handle == null" }) continue
            val getter = cls.methods.singleOrNull { m ->
                m.isStatic && m.typeAsString == "String" && m.parameters.size == 1 &&
                    Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, m.getParameter(0).type) == biome &&
                    m.body.orElse(null)?.statements?.singleOrNull()?.let { stmt ->
                        if (!stmt.isTryStmt) return@let false
                        val t = stmt.asTryStmt()
                        t.resources.isEmpty() && t.finallyBlock.isEmpty &&
                            t.catchClauses.singleOrNull()?.parameter?.typeAsString == "IllegalAccessException" &&
                            t.tryBlock.statements.singleOrNull()?.toString() ==
                                "return (String) $handle.get(${m.getParameter(0).nameAsString});"
                    } == true
            } ?: continue
            field.getVariable(0).setType("java.util.function.Function<net.minecraft.world.biome.Biome, String>")
            assignment.setValue(StaticJavaParser.parseExpression(
                "modporterBiome -> java.util.Objects.requireNonNull(modporterBiome.getRegistryName(), \"Unregistered biome\").getPath()"))
            getter.setBody(StaticJavaParser.parseBlock("{ return $handle.apply(${getter.getParameter(0).nameAsString}); }"))
            changed = true
        }
        return changed
    }

    private fun deReflectReflectionHelperHandles(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
        discoveredAts: MutableSet<String>,
        discoveredAtMethods: MutableSet<Triple<String, String, Int>>,
    ): Boolean {
        val helperCalls = cu.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString in setOf("findField", "findMethod") &&
                call.scope.map { it.toString().substringAfterLast('.') in setOf("ReflectionHelper", "ObfuscationReflectionHelper") }.orElse(false) &&
                call.arguments.size >= 2 &&
                call.getArgument(0) is com.github.javaparser.ast.expr.ClassExpr
        }
        if (helperCalls.isEmpty()) return false

        val vanillaFieldAliases = mapOf(
            ("net.minecraft.loot.LootPool" to "poolConditions") to ("conditions" to "field_186454_b"),
            ("net.minecraft.loot.LootEntry" to "conditions") to ("conditions" to "field_216144_d"),
        )
        val fieldGetNames = setOf(
            "get", "getBoolean", "getByte", "getChar", "getShort", "getInt", "getLong", "getFloat", "getDouble",
        )
        val fieldSetNames = setOf(
            "set", "setBoolean", "setByte", "setChar", "setShort", "setInt", "setLong", "setFloat", "setDouble",
        )
        val checkedReflectExceptions = setOf(
            "IllegalAccessException", "InvocationTargetException", "NoSuchFieldException", "NoSuchMethodException",
        )
        val reflectMethodNames = setOf(
            "invoke", "newInstance", "forName",
            "getDeclaredField", "getDeclaredMethod", "getDeclaredConstructor",
            "getField", "getMethod", "getConstructor",
        )

        fun resolveOwnerFqn(type: com.github.javaparser.ast.type.Type): String {
            var resolved = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, type)
            if ('.' !in resolved && sdkContext != null) {
                for (imp in cu.imports) {
                    if (!imp.isAsterisk) continue
                    val candidate = "${imp.nameAsString}.$resolved"
                    if (sdkContext.targetIndex.hasClass(candidate)) {
                        resolved = candidate
                        break
                    }
                }
            }
            return Forge1122TypeAndMemberMap.fqnRenames[resolved] ?: resolved
        }

        fun toJvmDesc(type: com.github.javaparser.ast.type.Type): String = when (type) {
            is com.github.javaparser.ast.type.PrimitiveType -> when (type.type) {
                com.github.javaparser.ast.type.PrimitiveType.Primitive.BOOLEAN -> "Z"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.BYTE -> "B"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.CHAR -> "C"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.SHORT -> "S"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.INT -> "I"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.LONG -> "J"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.FLOAT -> "F"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.DOUBLE -> "D"
            }
            is com.github.javaparser.ast.type.VoidType -> "V"
            is com.github.javaparser.ast.type.ArrayType -> "[${toJvmDesc(type.componentType)}"
            else -> "L${resolveOwnerFqn(type).replace('.', '/')};"
        }

        fun collectStringLiterals(expr: com.github.javaparser.ast.expr.Expression): List<String> = when {
            expr.isStringLiteralExpr -> listOf(expr.asStringLiteralExpr().value)
            expr is com.github.javaparser.ast.expr.ArrayCreationExpr ->
                expr.initializer.map { init -> init.values.mapNotNull { if (it.isStringLiteralExpr) it.asStringLiteralExpr().value else null } }.orElse(emptyList())
            expr is com.github.javaparser.ast.expr.ArrayInitializerExpr ->
                expr.values.mapNotNull { if (it.isStringLiteralExpr) it.asStringLiteralExpr().value else null }
            else -> emptyList()
        }

        data class ResolvedMember(
            val isMethod: Boolean,
            val owner: String,
            val mcpName: String,
            val srgName: String?,
            val desc: String?,
            val isStatic: Boolean,
            val needsAt: Boolean,
            val paramCount: Int = 0,
        )

        fun resolveCallTarget(call: MethodCallExpr): ResolvedMember? {
            val rawOwner = resolveOwnerFqn((call.getArgument(0) as com.github.javaparser.ast.expr.ClassExpr).type)
            val ownerCandidates = if (rawOwner == "net.minecraft.client.renderer.ItemRenderer") {
                listOf("net.minecraft.client.renderer.ItemRenderer", "net.minecraft.client.renderer.FirstPersonRenderer")
            } else {
                listOf(rawOwner)
            }
            if (call.nameAsString == "findField") {
                val lits = call.arguments.drop(1).flatMap(::collectStringLiterals)
                if (lits.isEmpty()) return null
                val srgLit = lits.firstOrNull { it.startsWith("field_") }
                val mcpLits = lits.filter { !it.startsWith("field_") && it.length > 1 }
                for (candOwner in ownerCandidates) {
                    for (candName in mcpLits) {
                        val alias = vanillaFieldAliases[candOwner to candName]
                        if (alias != null) {
                            val (mappedName, mappedSrg) = alias
                            val member = sdkContext?.targetIndex?.findField(candOwner, mappedName)
                            if (sdkContext == null || member != null) {
                                return ResolvedMember(
                                    isMethod = false,
                                    owner = member?.owner ?: candOwner,
                                    mcpName = member?.name ?: mappedName,
                                    srgName = mappedSrg,
                                    desc = null,
                                    isStatic = member?.isStatic ?: false,
                                    needsAt = member == null || (member.flags and javassist.bytecode.AccessFlag.PUBLIC) == 0 || member.isFinal,
                                )
                            }
                        }
                        if (sdkContext != null) {
                            val member = sdkContext.targetIndex.findField(candOwner, candName)
                            if (member != null) {
                                return ResolvedMember(
                                    isMethod = false,
                                    owner = member.owner,
                                    mcpName = member.name,
                                    srgName = srgLit,
                                    desc = null,
                                    isStatic = member.isStatic,
                                    needsAt = (member.flags and javassist.bytecode.AccessFlag.PUBLIC) == 0 || member.isFinal,
                                )
                            }
                        }
                    }
                }
                if (sdkContext == null && (srgLit != null || mcpLits.isNotEmpty())) {
                    val candName = mcpLits.firstOrNull() ?: srgLit!!
                    val fallbackOwner = if (rawOwner == "net.minecraft.client.renderer.ItemRenderer" &&
                        (candName.startsWith("equippedProgress") || candName.startsWith("prevEquippedProgress"))
                    ) {
                        "net.minecraft.client.renderer.FirstPersonRenderer"
                    } else {
                        rawOwner
                    }
                    return ResolvedMember(
                        isMethod = false,
                        owner = fallbackOwner,
                        mcpName = candName,
                        srgName = srgLit,
                        desc = null,
                        isStatic = false,
                        needsAt = true,
                    )
                }
                return null
            }

            if (call.arguments.size < 3) return null
            val mcpLit = (call.getArgument(1) as? com.github.javaparser.ast.expr.StringLiteralExpr)?.value
            val obfLit = (call.getArgument(2) as? com.github.javaparser.ast.expr.StringLiteralExpr)?.value
            val srgLit = listOfNotNull(mcpLit, obfLit).firstOrNull { it.startsWith("func_") }
            val mcpLits = listOfNotNull(mcpLit, obfLit).filter { !it.startsWith("func_") && it.isNotBlank() }
            if (mcpLits.isEmpty() && srgLit == null) return null
            val paramArgs = call.arguments.drop(3)
            if (paramArgs.any { it !is com.github.javaparser.ast.expr.ClassExpr }) return null
            val expectedParams = "(${paramArgs.joinToString("") { toJvmDesc((it as com.github.javaparser.ast.expr.ClassExpr).type) }})"
            for (candOwner in ownerCandidates) {
                for (candName in mcpLits) {
                    if (sdkContext != null) {
                        val member = sdkContext.targetIndex.findMethod(candOwner, candName, expectedParams)
                        if (member != null) {
                            return ResolvedMember(
                                isMethod = true,
                                owner = member.owner,
                                mcpName = member.name,
                                srgName = srgLit,
                                desc = member.desc,
                                isStatic = member.isStatic,
                                needsAt = (member.flags and javassist.bytecode.AccessFlag.PUBLIC) == 0,
                                paramCount = paramArgs.size,
                            )
                        }
                    }
                }
            }
            if (sdkContext == null) {
                val candName = mcpLits.firstOrNull() ?: srgLit!!
                return ResolvedMember(
                    isMethod = true,
                    owner = rawOwner,
                    mcpName = candName,
                    srgName = srgLit,
                    desc = "${expectedParams}Ljava/lang/Object;",
                    isStatic = false,
                    needsAt = true,
                    paramCount = paramArgs.size,
                )
            }
            return null
        }

        data class VarBinding(
            val varName: String,
            val expectedKindMethod: Boolean,
            val scope: com.github.javaparser.ast.Node,
            val fieldDecl: com.github.javaparser.ast.body.FieldDeclaration?,
            val varDecl: com.github.javaparser.ast.body.VariableDeclarator,
            val initCalls: MutableList<MethodCallExpr> = mutableListOf(),
            var resolved: ResolvedMember? = null,
        )

        val bindings = LinkedHashMap<com.github.javaparser.ast.body.VariableDeclarator, VarBinding>()
        for (call in helperCalls) {
            val expectedMethod = call.nameAsString == "findMethod"
            val wantedType = if (expectedMethod) "Method" else "Field"
            val parent = call.parentNode.orElse(null) ?: continue
            var vd: com.github.javaparser.ast.body.VariableDeclarator? = null
            var fd: com.github.javaparser.ast.body.FieldDeclaration? = null
            var scope: com.github.javaparser.ast.Node? = null

            when {
                parent is com.github.javaparser.ast.body.VariableDeclarator && parent.initializer.orElse(null) === call -> {
                    val gp = parent.parentNode.orElse(null)
                    if (gp is com.github.javaparser.ast.body.FieldDeclaration) {
                        if (!gp.isPrivate) continue
                        if (gp.commonType.asString().substringAfterLast('.') != wantedType) continue
                        fd = gp
                        vd = parent
                        scope = gp.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    } else if (gp is com.github.javaparser.ast.expr.VariableDeclarationExpr) {
                        if (gp.commonType.asString().substringAfterLast('.') != wantedType) continue
                        vd = parent
                        scope = gp.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                            ?: gp.findAncestor(com.github.javaparser.ast.body.InitializerDeclaration::class.java).orElse(null)
                    }
                }
                parent is com.github.javaparser.ast.expr.AssignExpr && parent.value === call && parent.target is NameExpr -> {
                    val vName = (parent.target as NameExpr).nameAsString
                    val callableScope = parent.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                        ?: parent.findAncestor(com.github.javaparser.ast.body.InitializerDeclaration::class.java).orElse(null)
                    val localDecl = callableScope?.findAll(com.github.javaparser.ast.expr.VariableDeclarationExpr::class.java)
                        ?.firstNotNullOfOrNull { vde ->
                            if (vde.commonType.asString().substringAfterLast('.') != wantedType) null
                            else vde.variables.firstOrNull { it.nameAsString == vName }
                        }
                    if (localDecl != null) {
                        vd = localDecl
                        scope = callableScope
                    } else {
                        val encCls = parent.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val matchField = encCls?.fields?.firstNotNullOfOrNull { f ->
                            if (!f.isPrivate || f.commonType.asString().substringAfterLast('.') != wantedType) null
                            else f.variables.firstOrNull { it.nameAsString == vName }?.let { f to it }
                        }
                        if (matchField != null) {
                            fd = matchField.first
                            vd = matchField.second
                            scope = encCls
                        }
                    }
                }
            }
            if (vd == null || scope == null) continue
            val resolved = resolveCallTarget(call) ?: continue
            val binding = bindings.getOrPut(vd) { VarBinding(vd.nameAsString, expectedMethod, scope, fd, vd) }
            if (binding.resolved != null && binding.resolved != resolved) {
                bindings.remove(vd)
                continue
            }
            binding.resolved = resolved
            binding.initCalls += call
        }
        if (bindings.isEmpty()) return false

        val safeBindings = bindings.values.filter { b ->
            if (b.resolved == null || b.initCalls.isEmpty()) return@filter false
            val refs = b.scope.findAll(NameExpr::class.java).filter { it.nameAsString == b.varName }
            refs.all { ref ->
                val p = ref.parentNode.orElse(null) ?: return@all false
                when {
                    p is com.github.javaparser.ast.expr.AssignExpr && p.target === ref && p.value in b.initCalls -> true
                    p is MethodCallExpr && p.scope.orElse(null) === ref -> when (p.nameAsString) {
                        "setAccessible" -> p.arguments.size == 1
                        in fieldGetNames -> !b.expectedKindMethod && p.arguments.size == 1
                        in fieldSetNames -> !b.expectedKindMethod && p.arguments.size == 2
                        "invoke" -> b.expectedKindMethod && p.arguments.isNotEmpty()
                        else -> false
                    }
                    p is com.github.javaparser.ast.expr.BinaryExpr &&
                        p.operator in setOf(
                            com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS,
                            com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS,
                        ) &&
                        ((p.left === ref && p.right is com.github.javaparser.ast.expr.NullLiteralExpr) ||
                            (p.right === ref && p.left is com.github.javaparser.ast.expr.NullLiteralExpr)) &&
                        p.findAncestor(com.github.javaparser.ast.stmt.IfStmt::class.java)
                            .map { ifs -> p === ifs.condition || p.isAncestorOf(ifs.condition).not() && ifs.condition.isAncestorOf(p) }
                            .orElse(false) -> true
                    else -> false
                }
            }
        }
        if (safeBindings.isEmpty()) return false

        var changed = false
        val affectedTryStmts = LinkedHashSet<com.github.javaparser.ast.stmt.TryStmt>()
        val affectedInitBlocks = LinkedHashSet<com.github.javaparser.ast.body.InitializerDeclaration>()
        val affectedIfStmts = LinkedHashSet<com.github.javaparser.ast.stmt.IfStmt>()
        val removedVarNames = LinkedHashSet<String>()

        for (b in safeBindings) {
            val res = b.resolved!!
            removedVarNames += b.varName
            if (res.needsAt && res.srgName != null) {
                if (res.isMethod && res.desc != null) {
                    discoveredAts += "public ${res.owner} ${res.srgName}${res.desc} # ${res.mcpName}"
                    if (!res.isStatic) {
                        discoveredAtMethods += Triple(res.owner, res.mcpName, res.paramCount)
                    }
                } else if (!res.isMethod) {
                    discoveredAts += "public-f ${res.owner} ${res.srgName} # ${res.mcpName}"
                }
            }

            for (call in b.scope.findAll(MethodCallExpr::class.java).toList()) {
                val sc = call.scope.orElse(null) as? NameExpr ?: continue
                if (sc.nameAsString != b.varName) continue
                when (call.nameAsString) {
                    "setAccessible" -> if (call.arguments.size == 1) {
                        val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                        if (stmt != null) {
                            stmt.findAncestor(com.github.javaparser.ast.body.InitializerDeclaration::class.java).ifPresent { affectedInitBlocks += it }
                            stmt.findAncestor(com.github.javaparser.ast.stmt.IfStmt::class.java).ifPresent { affectedIfStmts += it }
                            stmt.remove()
                            changed = true
                        }
                    }
                    in fieldGetNames -> if (!res.isMethod && call.arguments.size == 1) {
                        val recv = call.getArgument(0)
                        call.findAncestor(com.github.javaparser.ast.stmt.TryStmt::class.java).ifPresent { affectedTryStmts += it }
                        val exprStr = if (res.isStatic || recv is com.github.javaparser.ast.expr.NullLiteralExpr) {
                            "${res.owner}.${res.mcpName}"
                        } else {
                            "((${res.owner}) (${recv})).${res.mcpName}"
                        }
                        call.replace(StaticJavaParser.parseExpression(exprStr))
                        changed = true
                    }
                    in fieldSetNames -> if (!res.isMethod && call.arguments.size == 2) {
                        val recv = call.getArgument(0)
                        val valueExpr = call.getArgument(1)
                        call.findAncestor(com.github.javaparser.ast.stmt.TryStmt::class.java).ifPresent { affectedTryStmts += it }
                        val lhsStr = if (res.isStatic || recv is com.github.javaparser.ast.expr.NullLiteralExpr) {
                            "${res.owner}.${res.mcpName}"
                        } else {
                            "((${res.owner}) (${recv})).${res.mcpName}"
                        }
                        call.replace(StaticJavaParser.parseExpression("$lhsStr = ($valueExpr)"))
                        changed = true
                    }
                    "invoke" -> if (res.isMethod && call.arguments.isNotEmpty()) {
                        val recv = call.getArgument(0)
                        val argList = call.arguments.drop(1).joinToString(", ")
                        call.findAncestor(com.github.javaparser.ast.stmt.TryStmt::class.java).ifPresent { affectedTryStmts += it }
                        val callStr = if (res.isStatic || recv is com.github.javaparser.ast.expr.NullLiteralExpr) {
                            "${res.owner}.${res.mcpName}($argList)"
                        } else {
                            "((${res.owner}) (${recv})).${res.mcpName}($argList)"
                        }
                        call.replace(StaticJavaParser.parseExpression(callStr))
                        changed = true
                    }
                }
            }

            for (initCall in b.initCalls.toList()) {
                val p = initCall.parentNode.orElse(null) ?: continue
                if (p is com.github.javaparser.ast.expr.AssignExpr) {
                    val stmt = p.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                    if (stmt != null) {
                        stmt.findAncestor(com.github.javaparser.ast.body.InitializerDeclaration::class.java).ifPresent { affectedInitBlocks += it }
                        stmt.findAncestor(com.github.javaparser.ast.stmt.IfStmt::class.java).ifPresent { affectedIfStmts += it }
                        stmt.remove()
                        changed = true
                    }
                } else if (p is com.github.javaparser.ast.body.VariableDeclarator) {
                    val vde = p.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                    if (vde != null) {
                        if (vde.variables.size == 1) {
                            val stmt = vde.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                            if (stmt != null) {
                                stmt.findAncestor(com.github.javaparser.ast.body.InitializerDeclaration::class.java).ifPresent { affectedInitBlocks += it }
                                stmt.findAncestor(com.github.javaparser.ast.stmt.IfStmt::class.java).ifPresent { affectedIfStmts += it }
                                stmt.remove()
                                changed = true
                            }
                        } else {
                            p.remove()
                            changed = true
                        }
                    }
                }
            }

            if (b.fieldDecl != null && b.varDecl.findCompilationUnit().isPresent) {
                if (b.fieldDecl.variables.size == 1) {
                    b.fieldDecl.remove()
                } else {
                    b.varDecl.remove()
                }
                changed = true
            }
        }

        for (ifs in affectedIfStmts) {
            if (ifs.findCompilationUnit().isEmpty) continue
            val thenBlock = ifs.thenStmt as? com.github.javaparser.ast.stmt.BlockStmt
            val isEmptyThen = (thenBlock != null && thenBlock.statements.isEmpty()) || ifs.thenStmt is com.github.javaparser.ast.stmt.EmptyStmt
            val condChecksRemovedVar = ifs.condition.findAll(NameExpr::class.java).any { it.nameAsString in removedVarNames }
            if (isEmptyThen && ifs.elseStmt.isEmpty && condChecksRemovedVar) {
                ifs.remove()
                changed = true
            }
        }

        for (initBlock in affectedInitBlocks) {
            if (initBlock.findCompilationUnit().isPresent && initBlock.body.statements.isEmpty()) {
                initBlock.remove()
                changed = true
            }
        }

        val remainingReflectVars = LinkedHashSet<String>()
        for (fd in cu.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)) {
            if (fd.commonType.asString().substringAfterLast('.') in setOf("Field", "Method", "Constructor")) {
                fd.variables.forEach { remainingReflectVars += it.nameAsString }
            }
        }
        for (vde in cu.findAll(com.github.javaparser.ast.expr.VariableDeclarationExpr::class.java)) {
            if (vde.commonType.asString().substringAfterLast('.') in setOf("Field", "Method", "Constructor")) {
                vde.variables.forEach { remainingReflectVars += it.nameAsString }
            }
        }

        for (ts in affectedTryStmts.toList().asReversed()) {
            if (ts.findCompilationUnit().isEmpty) continue
            val hasReflectInTry = ts.tryBlock.findAll(MethodCallExpr::class.java).any { it.nameAsString in reflectMethodNames } ||
                ts.tryBlock.findAll(NameExpr::class.java).any { it.nameAsString in remainingReflectVars }
            if (hasReflectInTry) continue

            for (cc in ts.catchClauses.toList()) {
                val pType = cc.parameter.type
                if (pType is com.github.javaparser.ast.type.UnionType) {
                    val kept = pType.elements.filter { it.toString().substringAfterLast('.') !in checkedReflectExceptions }
                    if (kept.size < pType.elements.size) {
                        when {
                            kept.isEmpty() -> cc.remove()
                            kept.size == 1 -> cc.parameter.setType(kept[0].clone())
                            else -> pType.setElements(NodeList.nodeList(kept.map { it.clone() }))
                        }
                        changed = true
                    }
                } else if (pType.toString().substringAfterLast('.') in checkedReflectExceptions) {
                    cc.remove()
                    changed = true
                }
            }
            if (ts.catchClauses.isEmpty() && ts.finallyBlock.isEmpty && ts.resources.isEmpty()) {
                val parentBlock = ts.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt
                if (parentBlock != null) {
                    val idx = parentBlock.statements.indexOf(ts)
                    if (idx >= 0) {
                        parentBlock.statements.removeAt(idx)
                        ts.tryBlock.statements.reversed().forEach { s ->
                            parentBlock.statements.add(idx, s.clone())
                        }
                        changed = true
                    }
                }
            }
        }

        if (changed) {
            val pruneImports = setOf(
                "java.lang.reflect.Field",
                "java.lang.reflect.Method",
                "java.lang.reflect.InvocationTargetException",
                "ModporterLegacyWorldCompat.ReflectionHelper",
            )
            cu.imports.removeIf { imp ->
                val n = imp.nameAsString
                val matchTarget = n in pruneImports || n.endsWith(".ReflectionHelper") || n.endsWith(".ObfuscationReflectionHelper")
                if (!matchTarget) return@removeIf false
                val simple = imp.name.identifier
                cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple } &&
                    cu.findAll(NameExpr::class.java).none { it.nameAsString == simple } &&
                    cu.findAll(FieldAccessExpr::class.java).none { it.nameAsString == simple }
            }
        }
        return changed
    }
}
