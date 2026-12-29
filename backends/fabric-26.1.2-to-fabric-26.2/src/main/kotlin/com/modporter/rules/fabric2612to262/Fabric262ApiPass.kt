package com.modporter.rules.fabric2612to262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.type.ArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.StagedPass
import com.modporter.core.pipeline.StagedProject
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Pure JavaParser AST + JLS symbol-ownership pass applying verified unobfuscated
 * Fabric 26.1.2 -> Fabric 26.2 transformations backed by paired SDK bytecode diffs.
 *
 * Zero raw regex/text replacements, zero mod-name hardcoding, zero silent fallbacks.
 * Every non-lossless or unsupported API fails closed with a standardized refusal category.
 */
internal class Fabric262ApiPass(
    private val sdk: Fabric262SdkContext,
) : StagedPass {
    override val name = "Fabric 26.1.2 -> 26.2 API"
    override val order = 20

    override val registeredRuleIds = setOf(
        RULE_PARSE_CHECK,
        RULE_CLASS_RENAMES,
        RULE_BLEND_FACTOR_MERGE,
        RULE_STATIC_FIELD_RELOCATIONS,
        RULE_COLLECTION_FIELD_REWRITES,
        RULE_METHOD_RENAMES,
        RULE_LIGHT_COORDS_RELOCATION,
        RULE_ENTITY_SPAWN_REQUEST,
        RULE_ENTITY_TYPE_BY_STRING,
        RULE_I18N_EXISTS,
        RULE_CHAT_FORMATTING_HELPERS,
        RULE_MEMBER_DELEGATIONS,
        RULE_OPTIONS_HIDE_GUI,
        RULE_BLOCKPOS_CENTER,
        RULE_MIXIN_GUI_TO_HUD,
        RULE_MIXIN_INJECT_APPENDED_PARAMS,
        RULE_MIXIN_TARGET_VERIFICATION,
        RULE_NON_LOSSLESS_REFUSAL,
        RULE_UNSUPPORTED_LOADER_REFUSAL,
    )

    companion object {
        const val RULE_PARSE_CHECK = "fabric-26.1.2-to-fabric-26.2.api.parse-check"
        const val RULE_CLASS_RENAMES = "fabric-26.1.2-to-fabric-26.2.api.class-renames"
        const val RULE_BLEND_FACTOR_MERGE = "fabric-26.1.2-to-fabric-26.2.api.blend-factor-merge"
        const val RULE_STATIC_FIELD_RELOCATIONS = "fabric-26.1.2-to-fabric-26.2.api.static-field-relocations"
        const val RULE_COLLECTION_FIELD_REWRITES = "fabric-26.1.2-to-fabric-26.2.api.collection-field-rewrites"
        const val RULE_METHOD_RENAMES = "fabric-26.1.2-to-fabric-26.2.api.method-renames"
        const val RULE_LIGHT_COORDS_RELOCATION = "fabric-26.1.2-to-fabric-26.2.api.light-coords-relocation"
        const val RULE_ENTITY_SPAWN_REQUEST = "fabric-26.1.2-to-fabric-26.2.api.entity-spawn-request"
        const val RULE_ENTITY_TYPE_BY_STRING = "fabric-26.1.2-to-fabric-26.2.api.entity-type-by-string"
        const val RULE_I18N_EXISTS = "fabric-26.1.2-to-fabric-26.2.api.i18n-exists"
        const val RULE_CHAT_FORMATTING_HELPERS = "fabric-26.1.2-to-fabric-26.2.api.chat-formatting-helpers"
        const val RULE_MEMBER_DELEGATIONS = "fabric-26.1.2-to-fabric-26.2.api.member-delegations"
        const val RULE_OPTIONS_HIDE_GUI = "fabric-26.1.2-to-fabric-26.2.api.options-hide-gui"
        const val RULE_BLOCKPOS_CENTER = "fabric-26.1.2-to-fabric-26.2.api.blockpos-center"
        const val RULE_MIXIN_GUI_TO_HUD = "fabric-26.1.2-to-fabric-26.2.mixin.gui-to-hud"
        const val RULE_MIXIN_INJECT_APPENDED_PARAMS = "fabric-26.1.2-to-fabric-26.2.mixin.inject-appended-params"
        const val RULE_MIXIN_TARGET_VERIFICATION = "fabric-26.1.2-to-fabric-26.2.mixin.target-verification"
        const val RULE_NON_LOSSLESS_REFUSAL = "fabric-26.1.2-to-fabric-26.2.api.non-lossless-refusal"
        const val RULE_UNSUPPORTED_LOADER_REFUSAL = "fabric-26.1.2-to-fabric-26.2.api.unsupported-loader-refusal"

        private val BLEND_FACTOR_MERGES = mapOf(
            "com.mojang.blaze3d.platform.DestFactor" to "com.mojang.blaze3d.platform.BlendFactor",
            "com.mojang.blaze3d.platform.SourceFactor" to "com.mojang.blaze3d.platform.BlendFactor",
        )

        private val NON_LOSSLESS_TYPES = mapOf(
            "com.mojang.blaze3d.vertex.Tesselator" to "Tesselator was removed in Minecraft 26.2 Vulkan/Blaze3D overhaul.",
            "com.mojang.blaze3d.vertex.VertexMultiConsumer" to "VertexMultiConsumer was removed in Minecraft 26.2.",
            "com.mojang.blaze3d.textures.TextureFormat" to "TextureFormat was replaced by GpuFormat with redesigned format constants in 26.2.",
            "net.minecraft.client.renderer.MultiBufferSource" to "MultiBufferSource was removed in Minecraft 26.2 rendering pipeline.",
            "net.minecraft.client.renderer.OutlineBufferSource" to "OutlineBufferSource was removed in Minecraft 26.2.",
            "net.minecraft.client.renderer.ShapeRenderer" to "ShapeRenderer was removed in Minecraft 26.2.",
            "net.minecraft.client.gui.render.pip.GuiSignRenderer" to "GuiSignRenderer was removed in Minecraft 26.2.",
            "net.minecraft.client.gui.screens.ShareToLanScreen" to "ShareToLanScreen was removed in Minecraft 26.2.",
            "net.minecraft.network.protocol.game.ServerboundSpectateEntityPacket" to "ServerboundSpectateEntityPacket was replaced by ServerboundSpectatorActionPacket in 26.2.",
            "net.minecraft.util.Tuple" to "net.minecraft.util.Tuple was removed in Minecraft 26.2.",
            "net.minecraft.world.entity.animal.FlyingAnimal" to "FlyingAnimal interface was removed in Minecraft 26.2.",
            "net.minecraft.world.level.block.entity.BedBlockEntity" to "BedBlockEntity was removed in Minecraft 26.2.",
            "net.minecraft.client.renderer.blockentity.BedRenderer" to "BedRenderer was removed in Minecraft 26.2.",
            "net.minecraft.commands.arguments.ColorArgument" to "ColorArgument was replaced by TeamColorArgument returning TeamColor instead of ChatFormatting in 26.2.",
            "net.minecraft.advancements.CriterionTrigger.Listener" to "CriterionTrigger.Listener was removed in Minecraft 26.2 advancement trigger redesign.",
            "net.minecraft.advancements.criterion.EntityPredicate.LocationWrapper" to "EntityPredicate.LocationWrapper was removed in Minecraft 26.2.",
            "net.minecraft.advancements.criterion.SlimePredicate" to "SlimePredicate was replaced by CubeMobPredicate in Minecraft 26.2.",
        )

        private val UNSUPPORTED_FABRIC_TYPES = mapOf(
            "net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder" to
                "FabricEntityTypeBuilder was removed in Fabric API 0.161.2+26.2; migrate to vanilla EntityType.Builder.",
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.FabricIntrinsicHolderTagsProvider" to
                "FabricIntrinsicHolderTagsProvider was removed in Fabric API 0.161.2+26.2.",
            "net.fabricmc.fabric.api.client.renderer.v1.render.FabricSubmitNodeCollection" to
                "FabricSubmitNodeCollection was removed in Fabric API 0.161.2+26.2 rendering pipeline.",
        )

        private val REMOVED_CHAT_FORMATTING_METHODS = setOf(
            "getById", "getByName", "getColor", "getId", "getNames",
        )
        private val REMOVED_CHAT_FORMATTING_FIELDS = setOf("CODEC", "COLOR_CODEC")

        private val MIXIN_METHOD_ANNOTATIONS = setOf(
            "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant",
            "WrapOperation", "WrapMethod", "ModifyExpressionValue", "WrapWithCondition", "ModifyReturnValue",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric262ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@26.2" &&
            isApplicable(projectDir)

    override fun stage(project: StagedProject): PassResult {
        val root = project.root
        val info = Fabric262ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()

        val javaFiles = info.allJavaFiles // Validate every source path before constructing a solver.
        val sourceSolver = sdk.createSourceSolver(info)
        val targetSolver = sdk.createTargetSolver(info)
        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
        if (sourceSolver != null) {
            parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        } else if (targetSolver != null) {
            parserCfg.setSymbolResolver(JavaSymbolSolver(targetSolver))
        }
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        var parseErrors = 0
        for (file in javaFiles) {
            val result = parser.parse(file)
            if (!result.isSuccessful || result.result.isEmpty) {
                parseErrors++
                exec.match(RULE_PARSE_CHECK, file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Failed to parse Java AST: ${result.problems.joinToString("; ") { it.verboseMessage }}"
                )
                continue
            }
            parsed[file] = result.result.get()
        }
        if (parseErrors == 0) {
            exec.match(RULE_PARSE_CHECK, root, 1).accept()
        }

        val allTypes = Fabric262AstResolver.collectProjectTypes(parsed)
        val classRenames = Fabric262RuleTables.classRenames
        val staticRelocs = Fabric262RuleTables.staticFieldRelocations
        val methodRenames = Fabric262RuleTables.methodRenames
        val delegations = Fabric262RuleTables.memberDelegations
        val collectionRewrites = Fabric262RuleTables.collectionFieldRewrites

        val knownTypes = buildSet {
            addAll(classRenames.keys)
            addAll(classRenames.values)
            addAll(BLEND_FACTOR_MERGES.keys)
            addAll(BLEND_FACTOR_MERGES.values)
            addAll(NON_LOSSLESS_TYPES.keys)
            addAll(UNSUPPORTED_FABRIC_TYPES.keys)
            addAll(staticRelocs.keys.map { it.first })
            addAll(staticRelocs.values.map { it.newOwnerFqn })
            addAll(collectionRewrites.keys.map { it.first })
            addAll(collectionRewrites.values.map { it.newOwnerFqn })
            add("net.minecraft.client.Minecraft")
            add("net.minecraft.client.Options")
            add("net.minecraft.client.gui.Gui")
            add("net.minecraft.client.gui.Hud")
            add("net.minecraft.client.renderer.GameRenderer")
            add("net.minecraft.client.renderer.LevelRenderer")
            add("net.minecraft.util.LightCoordsUtil")
            add("net.minecraft.ChatFormatting")
            add("com.mojang.blaze3d.pipeline.RenderPipeline")
            add("com.mojang.blaze3d.pipeline.RenderPipeline.Builder")
            add("net.minecraft.world.entity.LivingEntity")
            add("net.minecraft.world.entity.player.Player")
            add("net.minecraft.world.entity.EntityType")
            add("net.minecraft.world.entity.EntitySpawnReason")
            add("net.minecraft.world.entity.EntitySpawnRequest")
            add("net.minecraft.world.level.storage.ValueInput")
            add("net.minecraft.world.level.storage.WorldData")
            add("net.minecraft.nbt.CompoundTag")
            add("net.minecraft.core.registries.BuiltInRegistries")
            add("net.minecraft.core.BlockPos")
            add("net.minecraft.core.BlockPos.MutableBlockPos")
            add("net.minecraft.core.Vec3i")
            add("net.minecraft.world.phys.Vec3")
            add("net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor")
            add("net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType")
            add("net.minecraft.resources.Identifier")
            add("net.minecraft.client.resources.language.I18n")
            add("net.minecraft.locale.Language")
            add("net.minecraft.tags.BlockTags")
            add("java.util.Locale")
            add("net.minecraft.world.item.ItemStack")
            add("net.minecraft.world.level.block.Block")
            add("net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext")
            add("net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry")
            add("net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry.Context")
            add("net.fabricmc.fabric.api.registry.DecoratedPotPatternRegistry")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.BlockTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.ItemTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.EntityTypeTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.FluidTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.BlockEntityTypeTagsProvider")
        }

        val guiTargetMembers = sdk.declaredMembersInTarget("net/minecraft/client/gui/Gui")
        val hudTargetMembers = sdk.declaredMembersInTarget("net/minecraft/client/gui/Hud")

        for ((file, cu) in parsed) {
            val resolver = Fabric262AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownTypeFqns = knownTypes,
                sourceSolver = sourceSolver,
                targetSolver = targetSolver,
            )

            // A. Fail-closed checks for non-lossless vanilla & unsupported Fabric API features
            checkRefusals(file, cu, resolver, exec)

            var fileModified = false
            val potentiallyOrphanedImports = linkedSetOf<String>()

            // B. SDK-backed @Mixin(Gui.class) -> @Mixin(Hud.class) retargeting, @Inject appended-param migration, and bytecode target verification
            val allClassRenames = classRenames + BLEND_FACTOR_MERGES
            val retargeted = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<TypeDeclaration<*>, Boolean>())
            if (guiTargetMembers != null && hudTargetMembers != null) {
                if (retargetGuiMixinsToHud(file, cu, resolver, guiTargetMembers, hudTargetMembers, retargeted, exec, changes)) {
                    fileModified = true
                    potentiallyOrphanedImports.add("net.minecraft.client.gui.Gui")
                }
            }
            val mixins = proveMixins(file, cu, resolver, info, retargeted, allClassRenames, exec)
            val appends = planInjectAppendedParams(file, cu, resolver, mixins, classRenames, exec, changes)
            if (verifyAndMigrateMixinTargets(file, resolver, mixins, appends, allClassRenames, methodRenames, exec, changes)) {
                fileModified = true
            }

            // C. Receiver delegations (Minecraft -> gui/hud/gameRenderer, Gui -> hud, mc.options.hideGui -> mc.gui.hud.isHidden())
            if (applyMemberDelegations(file, cu, resolver, delegations, exec, changes)) {
                fileModified = true
            }
            if (applyOptionsHideGui(file, cu, resolver, exec, changes)) {
                fileModified = true
            }

            // D. Method renames, LevelRenderer.getLightCoords, EntityType spawn/byString, I18n.exists, ChatFormatting helpers
            if (applyMethodRenamesAndLightCoords(file, cu, resolver, methodRenames, exec, changes)) {
                fileModified = true
                potentiallyOrphanedImports.add("net.minecraft.client.renderer.LevelRenderer")
            }
            val helperOrphans = applyTargetedMethodRewrites(file, cu, resolver, exec, changes)
            if (helperOrphans.isNotEmpty()) {
                fileModified = true
                potentiallyOrphanedImports.addAll(helperOrphans)
            }
            if (applyChatFormattingHelpers(file, cu, resolver, exec, changes)) {
                fileModified = true
            }
            if (applyBlockPosCenter(file, cu, resolver, exec, changes)) {
                fileModified = true
            }

            // E. Static field relocations (EntityType.* -> EntityTypes.*, BlockEntityType.* -> BlockEntityTypes.*, Gui.NAUSEA_LOCATION -> Hud.NAUSEA_LOCATION)
            val relocOldOwners = applyStaticFieldRelocations(file, cu, resolver, staticRelocs, exec, changes)
            if (relocOldOwners.isNotEmpty()) {
                fileModified = true
                potentiallyOrphanedImports.addAll(relocOldOwners)
            }

            // F. Collection & BlockItemTagId field rewrites (Blocks/Items ColorCollection + WeatheringCopperCollection, BlockTags/ItemTags -> BlockItemTags)
            val collOldOwners = applyCollectionFieldRewrites(file, cu, resolver, collectionRewrites, parser, exec, changes)
            if (collOldOwners.isNotEmpty()) {
                fileModified = true
                potentiallyOrphanedImports.addAll(collOldOwners)
            }

            // G. 1-to-1 class renames (class-renames.tsv) + 2-to-1 BlendFactor merge
            if (applyClassRenames(file, cu, resolver, allClassRenames, BLEND_FACTOR_MERGES.keys, exec, changes)) {
                fileModified = true
            }

            if (fileModified) {
                pruneUnusedExplicitImports(cu, potentiallyOrphanedImports)
                project.replace(file, cu.toString())
            }
        }

        val notes = listOf(
            ReportNote(
                "Fabric262ApiPass",
                "Analyzed ${parsed.size}/${javaFiles.size} Java files for Fabric 26.1.2 -> 26.2 API rules."
            )
        )
        return exec.recordIn(
            PassResult(
                name,
                changes,
                notes = notes,
                registeredRuleIds = registeredRuleIds,
            )
        )
    }

    private fun checkRefusals(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        exec: RuleExecution,
    ) {
        val reportedSites = mutableSetOf<Pair<String, Int>>()

        fun refuseOnce(ruleId: String, line: Int, reason: String) {
            if (reportedSites.add(ruleId to line)) {
                exec.match(ruleId, file, line).refuse(reason)
            }
        }

        // 1. Imports of removed non-lossless or unsupported Fabric API types
        for (imp in cu.imports) {
            if (imp.isAsterisk) continue
            val name = imp.nameAsString
            val line = imp.begin.map { it.line }.orElse(1)
            val checkType = if (imp.isStatic) name.substringBeforeLast('.', "") else name
            NON_LOSSLESS_TYPES[checkType]?.let { msg ->
                refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] $msg ($checkType)")
            }
            UNSUPPORTED_FABRIC_TYPES[checkType]?.let { msg ->
                refuseOnce(RULE_UNSUPPORTED_LOADER_REFUSAL, line, "[UNSUPPORTED_LOADER_API] $msg ($checkType)")
            }
            if (imp.isStatic && name == "net.minecraft.world.level.block.entity.BlockEntityType.BED") {
                refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] BlockEntityType.BED was removed in Minecraft 26.2 (BedBlockEntity deleted).")
            }
            if (imp.isStatic && checkType == "net.minecraft.ChatFormatting" && name.substringAfterLast('.') in REMOVED_CHAT_FORMATTING_FIELDS) {
                refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] ChatFormatting.${name.substringAfterLast('.')} was removed in Minecraft 26.2.")
            }
        }

        // 2. Resolved type references (qualified or wildcard-imported)
        for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
            val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
            val line = t.begin.map { it.line }.orElse(1)
            NON_LOSSLESS_TYPES[fqn]?.let { msg ->
                refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] $msg ($fqn)")
            }
            UNSUPPORTED_FABRIC_TYPES[fqn]?.let { msg ->
                refuseOnce(RULE_UNSUPPORTED_LOADER_REFUSAL, line, "[UNSUPPORTED_LOADER_API] $msg ($fqn)")
            }
            if (fqn == "net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType" &&
                t.typeArguments.isPresent
            ) {
                refuseOnce(
                    RULE_NON_LOSSLESS_REFUSAL,
                    line,
                    "[NON_LOSSLESS_FEATURE] StructureProcessorType was stripped of generic parameter <P>, codec(), and register(...) in Minecraft 26.2 structure processor codec redesign."
                )
            }
        }

        // 3. Static & instance field accesses
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            val line = fa.begin.map { it.line }.orElse(1)
            val staticType = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.')
            if (staticType != null) {
                NON_LOSSLESS_TYPES[staticType]?.let { msg ->
                    refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] $msg ($staticType)")
                }
                UNSUPPORTED_FABRIC_TYPES[staticType]?.let { msg ->
                    refuseOnce(RULE_UNSUPPORTED_LOADER_REFUSAL, line, "[UNSUPPORTED_LOADER_API] $msg ($staticType)")
                }
            }
            val scopeStatic = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
            if (scopeStatic == "net.minecraft.world.level.block.entity.BlockEntityType" && fa.nameAsString == "BED") {
                refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] BlockEntityType.BED was removed in Minecraft 26.2 (BedBlockEntity deleted).")
            }
            if (scopeStatic == "net.minecraft.ChatFormatting" && fa.nameAsString in REMOVED_CHAT_FORMATTING_FIELDS) {
                refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] ChatFormatting.${fa.nameAsString} was removed in Minecraft 26.2.")
            }
            // Write assignment to Minecraft.screen
            if (fa.nameAsString == "screen" && isWriteTarget(fa)) {
                val scopeFqn = resolver.resolveExprType(fa.scope)?.replace('$', '.')
                if (scopeFqn == "net.minecraft.client.Minecraft") {
                    refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] Direct write assignment to Minecraft.screen has no lossless field equivalent in 26.2; review Minecraft.gui.setScreen(...).")
                }
            }
            // Options.hideGui was removed in 26.2 (moved to Hud.isHidden() / Hud.toggle()):
            // reads of <Minecraft>.options.hideGui migrate losslessly; writes and detached Options reads fail closed.
            if (fa.nameAsString == "hideGui") {
                val scopeFqn = resolver.resolveExprType(fa.scope)?.replace('$', '.')
                if (scopeFqn == "net.minecraft.client.Options") {
                    val optScope = fa.scope as? FieldAccessExpr
                    val isDirectMinecraftOptionsRead = !isWriteTarget(fa) &&
                        optScope != null &&
                        optScope.nameAsString == "options" &&
                        resolver.resolveExprType(optScope.scope)?.replace('$', '.') == "net.minecraft.client.Minecraft"
                    if (!isDirectMinecraftOptionsRead) {
                        refuseOnce(
                            RULE_OPTIONS_HIDE_GUI,
                            line,
                            "[NON_LOSSLESS_FEATURE] Options.hideGui was removed in Minecraft 26.2 (moved to Minecraft.gui.hud.isHidden() / Hud.toggle()); writes and detached Options.hideGui accesses cannot be losslessly migrated."
                        )
                    }
                }
            }
        }

        // 4. Method calls with removed/incompatible signatures in 26.2
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val line = mc.begin.map { it.line }.orElse(1)
            val mName = mc.nameAsString
            val arity = mc.arguments.size

            if (mName == "valueLookupBuilder" && arity == 1) {
                val scopeExpr = mc.scope.orElse(null)
                val receiverFqn: String?
                var shadowedLocally = false
                if (scopeExpr != null) {
                    receiverFqn = resolver.resolveExprType(scopeExpr)?.replace('$', '.')
                } else {
                    val encl = resolver.findEnclosingTypeAndFqn(mc)
                    receiverFqn = encl?.second?.replace('$', '.')
                    if (encl != null) {
                        shadowedLocally = encl.first.members.filterIsInstance<MethodDeclaration>()
                            .any { it.nameAsString == mName && it.parameters.size == arity }
                    }
                }
                if (!shadowedLocally && receiverFqn != null &&
                    resolver.isSubtypeOrEqual(receiverFqn, setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider"))
                ) {
                    refuseOnce(
                        RULE_UNSUPPORTED_LOADER_REFUSAL,
                        line,
                        "[UNSUPPORTED_LOADER_API] FabricTagsProvider.valueLookupBuilder(TagKey) was removed in Fabric API 0.161.2+26.2; builder(TagKey) now returns a key-based TagAppender (ResourceKey/BlockItemId) rather than raw value instances."
                    )
                    continue
                }
            }

            val scopeFqn = mc.scope.map { resolver.resolveExprType(it)?.replace('$', '.') }.orElse(null) ?: continue

            when {
                scopeFqn == "net.minecraft.ChatFormatting" && mName in REMOVED_CHAT_FORMATTING_METHODS -> {
                    refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] ChatFormatting.$mName(...) was removed in Minecraft 26.2.")
                }
                scopeFqn == "com.mojang.blaze3d.pipeline.RenderPipeline.Builder" &&
                    ((mName == "withSampler" && arity == 1) ||
                        (mName == "withUniform" && arity in 2..3) ||
                        (mName == "withVertexFormat" && arity == 2)) -> {
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] RenderPipeline.Builder.$mName(...) was replaced by BindGroupLayout/withVertexBinding/withPrimitiveTopology in 26.2."
                    )
                }
                resolver.isSubtypeOrEqual(scopeFqn, setOf("net.minecraft.world.entity.LivingEntity")) &&
                    ((mName == "knockback" && arity == 3) ||
                        (mName == "blockUsingItem" && arity == 2) ||
                        (mName == "blockedByItem" && arity == 1) ||
                        (mName == "causeExtraKnockback" && arity == 3)) -> {
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] LivingEntity.$mName(...) requires DamageSource and amount parameters in Minecraft 26.2."
                    )
                }
                scopeFqn == "net.minecraft.world.item.ItemStack" && mName == "getDamageSource" && arity == 2 -> {
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] ItemStack.getDamageSource(LivingEntity, Supplier) fallback overload was removed in Minecraft 26.2."
                    )
                }
                resolver.isSubtypeOrEqual(scopeFqn, setOf("net.minecraft.world.level.block.Block")) &&
                    mName == "updateEntityMovementAfterFallOn" && arity == 2 -> {
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] Block.updateEntityMovementAfterFallOn(...) was replaced by Block.getBounceRestitution() in Minecraft 26.2."
                    )
                }
                scopeFqn == "net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext" &&
                    mName == "bufferSource" && arity == 0 -> {
                    refuseOnce(
                        RULE_UNSUPPORTED_LOADER_REFUSAL,
                        line,
                        "[UNSUPPORTED_LOADER_API] LevelRenderContext.bufferSource() was removed in Fabric API 0.161.2+26.2."
                    )
                }
                scopeFqn == "net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry.Context" &&
                    (mName == "bufferSource" || mName == "submitNodeCollector") && arity == 0 -> {
                    refuseOnce(
                        RULE_UNSUPPORTED_LOADER_REFUSAL,
                        line,
                        "[UNSUPPORTED_LOADER_API] PictureInPictureRendererRegistry.Context.$mName() was removed in Fabric API 0.161.2+26.2."
                    )
                }
                scopeFqn == "net.fabricmc.fabric.api.registry.DecoratedPotPatternRegistry" &&
                    mName == "registerPattern" && arity == 2 -> {
                    val arg0Type = resolver.resolveExprType(mc.getArgument(0))?.replace('$', '.')
                    if (arg0Type != null && arg0Type != "net.minecraft.resources.ResourceKey") {
                        refuseOnce(
                            RULE_UNSUPPORTED_LOADER_REFUSAL,
                            line,
                            "[UNSUPPORTED_LOADER_API] DecoratedPotPatternRegistry.registerPattern now requires ResourceKey<Item> instead of Item in Fabric API 0.161.2+26.2."
                        )
                    }
                }
                scopeFqn == "net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType" &&
                    (mName == "register" || mName == "codec") -> {
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] StructureProcessorType.$mName(...) was removed in Minecraft 26.2 structure processor codec redesign."
                    )
                }
            }
        }

        // 5. Override of removed Block.updateEntityMovementAfterFallOn, StructureProcessor.getType, & WorldData missing setAllowCommands(boolean)
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val tdFqn = resolver.resolveUnqualifiedType(td.nameAsString, td) ?: continue
            if (resolver.isSubtypeOrEqual(tdFqn, setOf("net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor"))) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.nameAsString == "getType" && md.parameters.isEmpty()) {
                        val line = md.begin.map { it.line }.orElse(1)
                        refuseOnce(
                            RULE_NON_LOSSLESS_REFUSAL,
                            line,
                            "[NON_LOSSLESS_FEATURE] Overriding StructureProcessor.getType() is unsupported in Minecraft 26.2 (replaced by StructureProcessor.codec())."
                        )
                    }
                }
            }
            if (resolver.isSubtypeOrEqual(tdFqn, setOf("net.minecraft.world.level.block.Block"))) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.nameAsString == "updateEntityMovementAfterFallOn" && md.parameters.size == 2) {
                        val line = md.begin.map { it.line }.orElse(1)
                        refuseOnce(
                            RULE_NON_LOSSLESS_REFUSAL,
                            line,
                            "[NON_LOSSLESS_FEATURE] Overriding Block.updateEntityMovementAfterFallOn(...) is unsupported in Minecraft 26.2 (replaced by getBounceRestitution)."
                        )
                    }
                }
            }
            if (td is ClassOrInterfaceDeclaration && !td.isInterface && !td.isAbstract &&
                resolver.isSubtypeOrEqual(tdFqn, setOf("net.minecraft.world.level.storage.WorldData"))
            ) {
                val hasSetter = td.members.filterIsInstance<MethodDeclaration>()
                    .any { it.nameAsString == "setAllowCommands" && it.parameters.size == 1 }
                if (!hasSetter) {
                    val line = td.begin.map { it.line }.orElse(1)
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] Concrete class implementing WorldData must implement new abstract method setAllowCommands(boolean) added in Minecraft 26.2."
                    )
                }
            }
        }
    }

    private fun retargetGuiMixinsToHud(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        guiMembers: Fabric262SdkContext.ClassMembers,
        hudMembers: Fabric262SdkContext.ClassMembers,
        retargeted: MutableSet<TypeDeclaration<*>>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            if (resolver.resolveMixinTargets(td) != setOf("net.minecraft.client.gui.Gui")) continue

            val referencedMethods = linkedSetOf<String>()
            val referencedFields = linkedSetOf<String>()

            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                for (ann in md.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    when {
                        annSimple in MIXIN_METHOD_ANNOTATIONS -> extractMixinMethodLiterals(ann).forEach {
                            referencedMethods.add(normalizeMixinMethodName(it.value))
                        }
                        annSimple == "Overwrite" -> referencedMethods.add(md.nameAsString)
                        annSimple == "Shadow" -> referencedMethods.add(md.nameAsString)
                        annSimple == "Invoker" -> {
                            val explicit = extractSingleStringAttr(ann, "value")
                            if (explicit != null) referencedMethods.add(normalizeMixinMethodName(explicit))
                        }
                        annSimple == "Accessor" -> {
                            val explicit = extractSingleStringAttr(ann, "value")
                            if (explicit != null) referencedFields.add(explicit)
                        }
                    }
                }
            }
            for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                if (fd.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" }) {
                    for (v in fd.variables) referencedFields.add(v.nameAsString)
                }
            }

            if (referencedMethods.isEmpty() && referencedFields.isEmpty()) continue

            var anyGuiOnly = false
            var anyHudOnly = false
            val missing = mutableListOf<String>()

            for (m in referencedMethods) {
                val inGui = m in guiMembers.methods
                val inHud = m in hudMembers.methods
                when {
                    inHud && !inGui -> anyHudOnly = true
                    inGui && !inHud -> anyGuiOnly = true
                    !inGui && !inHud -> missing.add("method:$m")
                }
            }
            for (f in referencedFields) {
                val inGui = f in guiMembers.fields
                val inHud = f in hudMembers.fields
                when {
                    inHud && !inGui -> anyHudOnly = true
                    inGui && !inHud -> anyGuiOnly = true
                    !inGui && !inHud -> missing.add("field:$f")
                }
            }

            val line = td.begin.map { it.line }.orElse(1)
            when {
                missing.isNotEmpty() -> {
                    exec.match(RULE_MIXIN_GUI_TO_HUD, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] @Mixin(Gui.class) references member(s) absent from both Gui and Hud in 26.2 SDK: ${missing.joinToString(", ")}"
                    )
                }
                anyGuiOnly && anyHudOnly -> {
                    exec.match(RULE_MIXIN_GUI_TO_HUD, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] @Mixin(Gui.class) mixes members split across Gui and Hud in 26.2 and must be split manually."
                    )
                }
                anyHudOnly -> {
                    val mixinAnn = td.annotations.firstOrNull {
                        it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin"
                    } ?: continue
                    val targetFqn = "net.minecraft.client.gui.Hud"
                    val useSimple = resolver.isSimpleNameSafeAt(mixinAnn, "Hud", targetFqn, willImportTarget = true, allowVarCollision = true)
                    val newType = if (useSimple) {
                        ensureImport(cu, targetFqn)
                        // proveMixins resolves the rewritten class literal using this same resolver.
                        resolver.refreshExplicitImports()
                        ClassOrInterfaceType(null, "Hud")
                    } else {
                        resolver.buildQualifiedType(targetFqn)
                    }
                    val replaced = replaceMixinGuiClassExpr(mixinAnn, resolver, newType)
                    if (replaced) {
                        retargeted.add(td)
                        val match = exec.match(RULE_MIXIN_GUI_TO_HUD, file, line)
                        changes.add(
                            Change(
                                file,
                                line,
                                "Retarget @Mixin(Gui.class) to @Mixin(Hud.class) (all target members verified on Hud in 26.2 SDK)",
                                "@Mixin(Gui.class)",
                                "@Mixin(Hud.class)",
                                Confidence.HIGH,
                                RULE_MIXIN_GUI_TO_HUD,
                            )
                        )
                        match.accept()
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun replaceMixinGuiClassExpr(ann: AnnotationExpr, resolver: Fabric262AstResolver, newType: ClassOrInterfaceType): Boolean {
        var didReplace = false
        for (ce in ann.findAll(ClassExpr::class.java).toList()) {
            if (resolver.resolveTypeFqn(ce.type)?.replace('$', '.') == "net.minecraft.client.gui.Gui") {
                ce.setType(newType.clone())
                didReplace = true
            }
        }
        return didReplace
    }

    private fun extractSingleStringAttr(ann: AnnotationExpr, key: String): String? = when (ann) {
        is SingleMemberAnnotationExpr -> (ann.memberValue as? StringLiteralExpr)?.value
        is NormalAnnotationExpr -> (ann.pairs.firstOrNull { it.nameAsString == key }?.value as? StringLiteralExpr)?.value
        else -> null
    }

    private fun normalizeMixinMethodName(raw: String): String {
        val noDesc = raw.substringBefore('(')
        val afterOwner = if (';' in noDesc) noDesc.substringAfterLast(';') else noDesc
        return afterOwner.substringBefore('*').trim()
    }

    private data class ProvenMixin(
        val declaration: TypeDeclaration<*>,
        val source: String,
        val destination: String,
        val sourceMembers: Fabric262SdkContext.ClassMembers,
        val targetMembers: Fabric262SdkContext.ClassMembers,
    )

    private fun proveMixins(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        info: Fabric262ProjectLayout.ProjectInfo,
        retargeted: Set<TypeDeclaration<*>>,
        renames: Map<String, String>,
        exec: RuleExecution,
    ): List<ProvenMixin> = buildList {
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val line = td.begin.map { it.line }.orElse(1)
            val fqn = td.fullyQualifiedName.orElse(null)
            val configs = info.mixinDeclarations.filter { config ->
                (config.commonMixins + config.clientMixins + config.serverMixins).any {
                    listOfNotNull(config.packageName, it).joinToString(".") == fqn
                }
            }
            val optional = configs.isNotEmpty() && configs.none { it.required }
            val target = resolver.resolveExactMixinTarget(td)
            if (target is Fabric262AstResolver.MixinTarget.Unrelated) continue
            if (target !is Fabric262AstResolver.MixinTarget.Exact) {
                if (!optional) exec.match(RULE_MIXIN_TARGET_VERIFICATION, file, line).refuse(
                    "[AMBIGUOUS_TARGET] Required @Mixin needs exactly one resolved target."
                )
                continue
            }
            val source = if (td in retargeted) "net.minecraft.client.gui.Gui" else target.owner
            val destination = if (td in retargeted) "net.minecraft.client.gui.Hud" else renames[source] ?: source
            val src = sdk.declaredMembersInSource(source)
            val dst = sdk.declaredMembersInTarget(destination)
            if (src == null || dst == null) {
                if (!optional && !target.optional) exec.match(RULE_MIXIN_TARGET_VERIFICATION, file, line).refuse(
                    "[MISSING_SDK_TABLE] Required @Mixin lacks " +
                        (if (src == null) "source members for $source" else "target members for $destination")
                )
                continue
            }
            add(ProvenMixin(td, source, destination, src, dst))
        }
    }

    private class InjectAppend(val targetDescriptor: String, val applyEdit: () -> Unit)

    /**
     * Plan edits without mutating the source selectors needed by the instruction verifier.
     *
     * For single-target Mixins whose `@Inject` handler explicitly captures target method
     * parameters before `CallbackInfo`/`CallbackInfoReturnable`:
     * - Compares exact JVM descriptors of the target method in 26.1.2 vs 26.2 SDK bytecode.
     * - If 26.2 uniquely extends the matched 26.1.2 parameter list with appended trailing
     *   parameters (same prefix and return type), inserts those unused parameters immediately
     *   before `CallbackInfo` (and updates explicit JVM descriptors in `@Inject(method = ...)`).
     * - If the target descriptor disappeared with no unique strict prefix extension, refuses
     *   fail-closed with `[NON_LOSSLESS_FEATURE]` or `[AMBIGUOUS_TARGET]`.
     */
    private fun planInjectAppendedParams(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        mixins: List<ProvenMixin>,
        classRenames: Map<String, String>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Map<AnnotationExpr, InjectAppend> {
        // JavaParser nodes compare structurally. Identical annotations can belong to different handlers.
        val appends = java.util.IdentityHashMap<AnnotationExpr, InjectAppend>()
        for ((td, rawTarget, _, srcMembers, dstMembers) in mixins) {
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                val injectAnn = md.annotations.firstOrNull {
                    it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                } as? NormalAnnotationExpr ?: continue

                // Skip handlers using LocalCapture (trailing params precede locals and cannot be safely inserted)
                val localsExpr = injectAnn.pairs.firstOrNull { it.nameAsString == "locals" }?.value
                if (localsExpr != null && !localsExpr.toString().endsWith("NO_CAPTURE")) continue

                val methodLit = extractMixinMethodLiterals(injectAnn).singleOrNull() ?: continue
                val rawSpec = methodLit.value
                val methodName = normalizeMixinMethodName(rawSpec)
                val explicitDesc = rawSpec.indexOf('(').let { if (it >= 0) rawSpec.substring(it) else null }

                val ciIdx = md.parameters.indexOfFirst { p ->
                    val fqn = resolver.resolveTypeFqn(p.type)?.replace('$', '.')
                    fqn == "org.spongepowered.asm.mixin.injection.callback.CallbackInfo" ||
                        fqn == "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
                }
                if (ciIdx <= 0) continue

                val handlerParamFqns = mutableListOf<String>()
                var allParamsResolved = true
                for (i in 0 until ciIdx) {
                    val fqn = resolver.resolveTypeFqn(md.parameters[i].type)?.replace('$', '.')
                    if (fqn == null) {
                        allParamsResolved = false
                        break
                    }
                    handlerParamFqns.add(fqn)
                }
                if (!allParamsResolved) continue
                val expectedDstParamFqns = handlerParamFqns.map { classRenames[it] ?: it }

                val srcParsed = srcMembers.methodDescriptors[methodName].orEmpty()
                    .mapNotNull { Fabric262SdkContext.parseMethodDescriptor(it) }
                val dstParsed = dstMembers.methodDescriptors[methodName].orEmpty()
                    .mapNotNull { Fabric262SdkContext.parseMethodDescriptor(it) }

                val srcMatches = if (explicitDesc != null) {
                    srcParsed.filter { it.raw == explicitDesc && it.paramTypes == handlerParamFqns }
                } else {
                    srcParsed.filter { it.paramTypes == handlerParamFqns }
                }
                if (srcMatches.isEmpty()) continue

                // Already matches an existing 26.2 overload verbatim (accounting for class renames)
                val alreadyCompatible = dstParsed.any { dst ->
                    dst.paramTypes == expectedDstParamFqns &&
                        srcMatches.any { src -> (classRenames[src.returnType] ?: src.returnType) == dst.returnType }
                }
                if (alreadyCompatible) continue

                val extensions = dstParsed.filter { dst ->
                    srcMatches.any { src ->
                        val mappedRet = classRenames[src.returnType] ?: src.returnType
                        dst.returnType == mappedRet &&
                            dst.paramTypes.size > expectedDstParamFqns.size &&
                            dst.paramTypes.subList(0, expectedDstParamFqns.size) == expectedDstParamFqns
                    }
                }

                val line = md.begin.map { it.line }.orElse(1)
                when {
                    extensions.isEmpty() -> {
                        exec.match(RULE_MIXIN_INJECT_APPENDED_PARAMS, file, line).refuse(
                            "[NON_LOSSLESS_FEATURE] @Inject target $rawTarget.$methodName(${handlerParamFqns.joinToString(", ")}) changed incompatibly in 26.2 SDK."
                        )
                    }
                    extensions.size > 1 -> {
                        exec.match(RULE_MIXIN_INJECT_APPENDED_PARAMS, file, line).refuse(
                            "[AMBIGUOUS_TARGET] @Inject target $rawTarget.$methodName has ${extensions.size} prefix-extended overloads in 26.2 SDK."
                        )
                    }
                    else -> appends[injectAnn] = InjectAppend(extensions.single().raw) {
                        val ext = extensions.single()
                        val addedRawJvmTypes = ext.rawParamJvmTypes.subList(expectedDstParamFqns.size, ext.rawParamJvmTypes.size)
                        val before = md.declarationAsString
                        // Also reserve nested locals, catch/lambda parameters, patterns and field uses.
                        val existingNames = md.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
                        var argNum = 0
                        val inserted = mutableListOf<Parameter>()
                        for (rawJvm in addedRawJvmTypes) {
                            val astType = buildAstTypeFromJvmName(cu, resolver, md, rawJvm)
                            var pName = "mpAppendedArg$argNum"
                            while (!existingNames.add(pName)) {
                                argNum++
                                pName = "mpAppendedArg$argNum"
                            }
                            argNum++
                            inserted.add(Parameter(astType, pName))
                        }
                        val match = exec.match(RULE_MIXIN_INJECT_APPENDED_PARAMS, file, line)
                        val newParams = NodeList<Parameter>()
                        for (i in 0 until ciIdx) newParams.add(md.parameters[i])
                        newParams.addAll(inserted)
                        for (i in ciIdx until md.parameters.size) newParams.add(md.parameters[i])
                        md.setParameters(newParams)
                        if (explicitDesc != null) {
                            val prefix = rawSpec.substringBefore('(')
                            methodLit.setString("$prefix${ext.raw}")
                        }
                        changes.add(
                            Change(
                                file,
                                line,
                                "Append ${inserted.size} new trailing parameter(s) to @Inject $rawTarget.$methodName matching 26.2 SDK descriptor",
                                before,
                                md.declarationAsString,
                                Confidence.HIGH,
                                RULE_MIXIN_INJECT_APPENDED_PARAMS,
                            )
                        )
                        match.accept()
                    }
                }
            }
        }
        return appends
    }

    /**
     * Generic paired-SDK bytecode verifier for Mixin targets (`@Inject`, `@Redirect`, `@Modify*`,
     * `@Overwrite`, `@Shadow`, `@Accessor`, `@Invoker`, and `@At(INVOKE / FIELD)`).
     *
     * Strictly requires proof in BOTH source 26.1.2 and target 26.2 SDK bytecode:
     * - If a target method, `@Shadow`/`@Accessor` field, or `@At(INVOKE/FIELD)` bytecode instruction
     *   existed in 26.1.2 and vanished from 26.2 (and is not `require = 0`), fails closed with
     *   `[NON_LOSSLESS_FEATURE]` at port time instead of allowing a silent runtime client/server crash.
     * - If a 1-to-1 class rename in `allClassRenames` transforms an explicit method descriptor or
     *   `@At(INVOKE/FIELD)` target into a bytecode-verified 26.2 target, migrates it losslessly.
     */
    private fun verifyAndMigrateMixinTargets(
        file: Path,
        resolver: Fabric262AstResolver,
        mixins: List<ProvenMixin>,
        appends: Map<AnnotationExpr, InjectAppend>,
        allClassRenames: Map<String, String>,
        methodRenames: Map<Triple<String, String, Int>, String>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        val reported = mutableSetOf<Pair<Int, String>>()

        fun refuseOnce(line: Int, key: String, reason: String) {
            if (reported.add(line to key)) {
                exec.match(RULE_MIXIN_TARGET_VERIFICATION, file, line).refuse(reason)
            }
        }

        for ((td, rawTarget, dstTarget, srcMembers, dstMembers) in mixins) {
            // 1. Verify @Shadow fields
            for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                if (fd.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                val line = fd.begin.map { it.line }.orElse(1)
                for (v in fd.variables) {
                    val fName = v.nameAsString
                    if (fName in srcMembers.fields && !sdk.hasFieldInTargetHierarchy(dstTarget, fName)) {
                        refuseOnce(
                            line,
                            "shadow-field:$fName",
                            "[NON_LOSSLESS_FEATURE] @Shadow field '$fName' on $dstTarget no longer exists in Minecraft 26.2 SDK."
                        )
                    }
                }
            }

            // 2. Verify Mixin methods, @Accessor/@Invoker, explicit descriptors, and @At(INVOKE/FIELD) points
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                for (ann in md.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    val annLine = ann.begin.map { it.line }.orElse(md.begin.map { it.line }.orElse(1))
                    val append = appends[ann]
                    val optional = isOptionalMixinAnnotation(ann)
                    if (optional && append == null) continue

                    if (annSimple in setOf("Accessor", "Invoker") &&
                        (ann is SingleMemberAnnotationExpr || ann is NormalAnnotationExpr &&
                            ann.pairs.any { it.nameAsString == "value" }) &&
                        extractSingleStringAttr(ann, "value") == null) {
                        refuseOnce(annLine, "selector:$annSimple", "[AMBIGUOUS_TARGET] Required @$annSimple needs a literal selector.")
                        continue
                    }

                    if (annSimple == "Accessor") {
                        val explicitField = extractSingleStringAttr(ann, "value")
                        if (explicitField != null &&
                            explicitField in srcMembers.fields &&
                            !sdk.hasFieldInTargetHierarchy(dstTarget, explicitField)
                        ) {
                            refuseOnce(
                                annLine,
                                "accessor:$explicitField",
                                "[NON_LOSSLESS_FEATURE] @Accessor field '$explicitField' on $dstTarget no longer exists in Minecraft 26.2 SDK."
                            )
                        }
                        continue
                    }

                    val descriptors = if (annSimple in MIXIN_METHOD_ANNOTATIONS) {
                        resolveAtDescriptors(ann, resolver, rawTarget, dstTarget, allClassRenames)
                    } else emptyList()
                    if (descriptors == null) {
                        if (optional) continue
                        refuseOnce(annLine, "selector:$annSimple",
                            "[AMBIGUOUS_TARGET] Required @$annSimple needs exact literal @At selectors.")
                        continue
                    }
                    val targetMethodSpecs: List<Pair<StringLiteralExpr?, String>> = when {
                        annSimple in MIXIN_METHOD_ANNOTATIONS -> {
                            val literals = extractMixinMethodLiterals(ann)
                            if (literals.isEmpty() ||
                                literals.any { '*' in it.value || normalizeMixinMethodName(it.value).isEmpty() }) {
                                refuseOnce(annLine, "selector:$annSimple",
                                    "[AMBIGUOUS_TARGET] Required @$annSimple needs exact literal Mixin selectors.")
                                continue
                            }
                            literals.map { it to it.value }
                        }
                        annSimple == "Overwrite" || annSimple == "Shadow" -> listOf(null to md.nameAsString)
                        annSimple == "Invoker" -> extractSingleStringAttr(ann, "value")?.let { listOf(null to it) } ?: emptyList()
                        else -> emptyList()
                    }
                    if (targetMethodSpecs.isEmpty()) continue

                    for ((litExpr, rawSpec) in targetMethodSpecs) {
                        val methodName = normalizeMixinMethodName(rawSpec)
                        if (methodName.isEmpty()) continue
                        val explicitDesc = rawSpec.indexOf('(').let { if (it >= 0) rawSpec.substring(it) else null }

                        val srcDescs = srcMembers.methodDescriptors[methodName].orEmpty()
                        if (srcDescs.isEmpty()) {
                            if (descriptors.isNotEmpty()) refuseOnce(annLine, "selector:$rawSpec",
                                "[AMBIGUOUS_TARGET] Cannot verify @Desc selector in missing source method '$rawSpec'.")
                            continue
                        }

                        // Check the original overload before touching either the handler or its selector.
                        val srcKeys = if (explicitDesc != null) {
                            listOf("$methodName$explicitDesc")
                        } else {
                            srcDescs.map { "$methodName$it" }
                        }
                        val unproven = descriptors.filter { point ->
                            val source = if (point.field) srcMembers.methodFields else srcMembers.methodInvokes
                            srcKeys.any { point.source !in source[it].orEmpty() }
                        }
                        if (unproven.isNotEmpty()) {
                            if (!optional) for (point in unproven) {
                                refuseOnce(annLine, "desc:$rawSpec:${point.source}",
                                    "[AMBIGUOUS_TARGET] Unproven @Desc selector '${point.source}' in $rawTarget.$rawSpec.")
                            }
                            continue
                        }
                        if (append != null) {
                            // Leave an absent optional injection point untouched.
                            if (optional) {
                                val planned = if (explicitDesc != null) listOf(append.targetDescriptor)
                                    else dstMembers.methodDescriptors[methodName].orEmpty()
                                if (descriptors.any { point ->
                                    val target = if (point.field) dstMembers.methodFields else dstMembers.methodInvokes
                                    planned.any { point.destination !in target["$methodName$it"].orEmpty() }
                                }) continue
                            }
                            append.applyEdit()
                            changed = true
                        }

                        var activeMethodName = methodName
                        var dstDescs = dstMembers.methodDescriptors[methodName].orEmpty()
                        if (dstDescs.isEmpty() && !sdk.hasMethodInTargetHierarchy(dstTarget, methodName)) {
                            val renamedCandidate = findVerifiedRenamedMixinMethod(
                                rawTarget = rawTarget,
                                dstTarget = dstTarget,
                                oldMethodName = methodName,
                                srcDescs = srcDescs,
                                explicitDesc = explicitDesc,
                                dstMembers = dstMembers,
                                allClassRenames = allClassRenames,
                                methodRenames = methodRenames,
                            )
                            if (renamedCandidate != null && litExpr != null) {
                                val (newMethodName, newExplicitDesc) = renamedCandidate
                                val before = litExpr.value
                                val prefixOwner = if (';' in rawSpec.substringBefore('(')) {
                                    rawSpec.substringBefore('(').substringBeforeLast(';') + ";"
                                } else {
                                    ""
                                }
                                val updated = if (newExplicitDesc != null) {
                                    "$prefixOwner$newMethodName$newExplicitDesc"
                                } else {
                                    "$prefixOwner$newMethodName"
                                }
                                val match = exec.match(RULE_MIXIN_TARGET_VERIFICATION, file, annLine)
                                litExpr.setString(updated)
                                changes.add(
                                    Change(
                                        file,
                                        annLine,
                                        "Rename Mixin @$annSimple target method $dstTarget.$methodName -> $newMethodName verified in 26.2 SDK",
                                        before,
                                        updated,
                                        Confidence.HIGH,
                                        RULE_MIXIN_TARGET_VERIFICATION,
                                    )
                                )
                                match.accept()
                                changed = true
                                activeMethodName = newMethodName
                                dstDescs = dstMembers.methodDescriptors[newMethodName].orEmpty()
                            } else {
                                refuseOnce(
                                    annLine,
                                    "method:$methodName",
                                    "[NON_LOSSLESS_FEATURE] Mixin @$annSimple target method '$rawSpec' on $dstTarget no longer exists in Minecraft 26.2 SDK."
                                )
                                continue
                            }
                        }

                        var activeDstDesc = explicitDesc
                        if (append != null && explicitDesc != null) {
                            val rewritten = requireNotNull(litExpr).value
                            activeDstDesc = rewritten.removePrefix(rawSpec.substringBefore('('))
                            if (activeDstDesc != append.targetDescriptor || activeDstDesc !in dstDescs) {
                                refuseOnce(annLine, "method-desc:$rewritten",
                                    "[NON_LOSSLESS_FEATURE] Unverified appended @Inject descriptor '$rewritten' on $dstTarget.")
                                continue
                            }
                        } else if (explicitDesc != null && explicitDesc in srcDescs) {
                            val mappedDesc = remapJvmDescriptor(explicitDesc, allClassRenames)
                            if (explicitDesc !in dstDescs) {
                                if (mappedDesc != explicitDesc && mappedDesc in dstDescs && litExpr != null) {
                                    val before = litExpr.value
                                    val updated = "${litExpr.value.substringBefore('(')}$mappedDesc"
                                    val match = exec.match(RULE_MIXIN_TARGET_VERIFICATION, file, annLine)
                                    litExpr.setString(updated)
                                    changes.add(
                                        Change(
                                            file,
                                            annLine,
                                            "Update Mixin @$annSimple explicit descriptor for $dstTarget.$activeMethodName matching 26.2 SDK",
                                            before,
                                            updated,
                                            Confidence.HIGH,
                                            RULE_MIXIN_TARGET_VERIFICATION,
                                        )
                                    )
                                    match.accept()
                                    changed = true
                                    activeDstDesc = mappedDesc
                                } else if (mappedDesc !in dstDescs) {
                                    refuseOnce(
                                        annLine,
                                        "method-desc:$rawSpec",
                                        "[NON_LOSSLESS_FEATURE] Mixin @$annSimple target descriptor '$rawSpec' on $dstTarget no longer exists in Minecraft 26.2 SDK."
                                    )
                                    continue
                                } else {
                                    activeDstDesc = mappedDesc
                                }
                            }
                        }

                        if (annSimple !in MIXIN_METHOD_ANNOTATIONS) continue

                        val dstKeys = if (activeDstDesc != null) {
                            listOf("$activeMethodName$activeDstDesc")
                        } else {
                            dstDescs.map { "$activeMethodName$it" }
                        }
                        // A descriptor must be proved even when a method has no decoded Code attribute.
                        for (point in descriptors) {
                            val target = if (point.field) dstMembers.methodFields else dstMembers.methodInvokes
                            if (dstKeys.isEmpty() || dstKeys.any { point.destination !in target[it].orEmpty() }) {
                                refuseOnce(annLine, "desc:$rawSpec:${point.destination}",
                                    "[NON_LOSSLESS_FEATURE] Missing @Desc selector '${point.destination}' in $dstTarget.$activeMethodName.")
                            }
                        }
                        if (optional || srcKeys.isEmpty() || dstKeys.isEmpty()) continue
                        if (!srcKeys.all { it in srcMembers.methodInvokes } || !dstKeys.all { it in dstMembers.methodInvokes }) continue

                        val srcInvokes = srcKeys.flatMapTo(linkedSetOf()) { srcMembers.methodInvokes[it].orEmpty() }
                        val dstInvokes = dstKeys.flatMapTo(linkedSetOf()) { dstMembers.methodInvokes[it].orEmpty() }
                        val srcFields = srcKeys.flatMapTo(linkedSetOf()) { srcMembers.methodFields[it].orEmpty() }
                        val dstFields = dstKeys.flatMapTo(linkedSetOf()) { dstMembers.methodFields[it].orEmpty() }

                        for (atAnn in ann.findAll(NormalAnnotationExpr::class.java)) {
                            val atName = atAnn.nameAsString.substringAfterLast('.')
                            if (atName != "At") continue
                            val atValue = (atAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.value ?: continue
                            val targetLit = atAnn.pairs.firstOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr ?: continue
                            val rawAtTarget = targetLit.value
                            if ('*' in rawAtTarget) continue

                            val isInvoke = atValue == "INVOKE" || atValue == "INVOKE_ASSIGN" || atValue == "INVOKE_STRING"
                            val isField = atValue == "FIELD"
                            if (!isInvoke && !isField) continue

                            val parsedTarget = parseMixinAtTarget(rawAtTarget, isField) ?: continue
                            val (owner, member, desc) = parsedTarget
                            val srcRefs = if (isField) srcFields else srcInvokes
                            val dstRefs = if (isField) dstFields else dstInvokes

                            if (!matchesBytecodeTarget(srcRefs, owner, member, desc, isField)) continue
                            if (matchesBytecodeTarget(dstRefs, owner, member, desc, isField)) continue

                            val mappedOwner = remapInternalOwner(owner, allClassRenames, dstTarget)
                            val mappedMember = if (!isField) {
                                remapMethodName(owner, member, desc, methodRenames)
                            } else {
                                member
                            }
                            val mappedDesc = desc?.let { remapJvmDescriptor(it, allClassRenames) }
                            val atLine = atAnn.begin.map { it.line }.orElse(annLine)

                            if ((mappedOwner != owner || mappedMember != member || mappedDesc != desc) &&
                                matchesBytecodeTarget(dstRefs, mappedOwner, mappedMember, mappedDesc, isField)
                            ) {
                                val updatedTarget = buildMixinAtTarget(mappedOwner, mappedMember, mappedDesc, isField)
                                val match = exec.match(RULE_MIXIN_TARGET_VERIFICATION, file, atLine)
                                targetLit.setString(updatedTarget)
                                changes.add(
                                    Change(
                                        file,
                                        atLine,
                                        "Update @At($atValue) target matching renamed 26.2 SDK class/method/descriptor",
                                        rawAtTarget,
                                        updatedTarget,
                                        Confidence.HIGH,
                                        RULE_MIXIN_TARGET_VERIFICATION,
                                    )
                                )
                                match.accept()
                                changed = true
                            } else {
                                refuseOnce(
                                    atLine,
                                    "at:$atValue:$rawAtTarget",
                                    "[NON_LOSSLESS_FEATURE] Mixin @$annSimple target $dstTarget.$activeMethodName no longer contains @At(value=\"$atValue\", target=\"$rawAtTarget\") in Minecraft 26.2 SDK bytecode."
                                )
                            }
                        }
                    }
                }
            }
        }
        return changed
    }

    private fun isOptionalMixinAnnotation(ann: AnnotationExpr): Boolean {
        val normal = ann as? NormalAnnotationExpr ?: return false
        val req = normal.pairs.firstOrNull { it.nameAsString == "require" }?.value
        return req is IntegerLiteralExpr && req.asNumber().toInt() == 0
    }

    private data class AtDescriptor(val source: String, val destination: String, val field: Boolean)

    /** Null means an opaque selector. An empty list leaves ordinary string targets to the existing verifier. */
    private fun resolveAtDescriptors(
        ann: AnnotationExpr, resolver: Fabric262AstResolver, rawTarget: String, dstTarget: String,
        renames: Map<String, String>,
    ): List<AtDescriptor>? {
        val result = mutableListOf<AtDescriptor>()
        for (at in ann.findAll(AnnotationExpr::class.java)) {
            if (at.nameAsString.substringAfterLast('.') != "At") continue
            val kind = extractSingleStringAttr(at, "value") ?: return null
            if (at !is NormalAnnotationExpr) continue
            val attrs = at.pairs.associate { it.nameAsString to it.value }
            if (attrs.size != at.pairs.size || "target" in attrs && attrs["target"] !is StringLiteralExpr) return null
            val expr = attrs["desc"] ?: continue
            if ((attrs["target"] as? StringLiteralExpr)?.value.orEmpty().isNotEmpty() ||
                kind !in setOf("INVOKE", "INVOKE_ASSIGN", "INVOKE_STRING", "FIELD")) return null
            if (expr !is AnnotationExpr || expr.nameAsString !in setOf("Desc", "org.spongepowered.asm.mixin.injection.Desc")) return null
            val member = extractSingleStringAttr(expr, "value") ?: return null
            if (!member.matches(Regex("""[A-Za-z_$][A-Za-z0-9_$]*|<init>"""))) return null
            val pairs = (expr as? NormalAnnotationExpr)?.pairs.orEmpty()
            val args = mutableListOf<String>()
            var owner: String? = null
            var ret = "V"
            if (pairs.distinctBy { it.nameAsString }.size != pairs.size) return null
            for (pair in pairs) {
                val value = pair.value
                when (pair.nameAsString) {
                    "value" -> continue // Already checked, including single-member @Desc("name").
                    "id" -> if (value !is StringLiteralExpr || !value.value.equals("at", ignoreCase = true)) return null
                    "owner" -> {
                        val type = descriptorType(value, resolver) ?: return null
                        if (type == "V") continue
                        if (!type.startsWith('L')) return null
                        owner = type.substring(1, type.lastIndex)
                    }
                    "ret" -> ret = descriptorType(value, resolver) ?: return null
                    "args" -> {
                        val values: List<Expression> = if (value is ArrayInitializerExpr) value.values else listOf(value)
                        for (arg in values) {
                            val type = descriptorType(arg, resolver) ?: return null
                            if (type == "V") return null
                            args.add(type)
                        }
                    }
                    "min", "max" -> if (value !is IntegerLiteralExpr) return null
                    "next" -> if (value !is ArrayInitializerExpr || value.values.isNotEmpty()) return null
                    else -> return null
                }
            }
            val field = kind == "FIELD"
            if (field && (ret == "V" || args.isNotEmpty())) return null
            val desc = if (field) ret else args.joinToString("", "(", ")$ret")
            // Only an implicit owner follows a retargeted mixin. Explicit class literals follow class renames.
            val srcOwner = owner ?: toJvmInternalName(rawTarget)
            val dstOwner = if (owner == null) toJvmInternalName(dstTarget)
                else remapJvmDescriptor("L$owner;", renames).removeSurrounding("L", ";")
            result.add(AtDescriptor(buildMixinAtTarget(srcOwner, member, desc, field),
                buildMixinAtTarget(dstOwner, member, remapJvmDescriptor(desc, renames), field), field))
        }
        return result
    }

    private fun descriptorType(expr: Expression, resolver: Fabric262AstResolver): String? {
        val type = (expr as? ClassExpr)?.type ?: return null
        val fqn = resolver.resolveTypeFqn(type) ?: return null
        val base = fqn.substringBefore('[')
        val code = when (base) {
            "void" -> "V"
            "boolean" -> "Z"
            "byte" -> "B"
            "char" -> "C"
            "short" -> "S"
            "int" -> "I"
            "long" -> "J"
            "float" -> "F"
            "double" -> "D"
            else -> if ('.' in base && !base.startsWith("<")) "L${toJvmInternalName(base)};" else return null
        }
        return "[".repeat(fqn.count { it == '[' }) + code
    }

    private fun extractMixinMethodLiterals(ann: AnnotationExpr): List<StringLiteralExpr> {
        val expr = (ann as? NormalAnnotationExpr)?.pairs?.singleOrNull { it.nameAsString == "method" }?.value
            ?: return emptyList()
        val values: List<Expression> = if (expr is ArrayInitializerExpr) expr.values else listOf(expr)
        return values.map { it as? StringLiteralExpr ?: return emptyList() }
    }

    private fun parseMixinAtTarget(raw: String, isField: Boolean): Triple<String, String, String?>? {
        if (!raw.startsWith("L")) return null
        val semi = raw.indexOf(';')
        if (semi <= 1 || semi >= raw.length - 1) return null
        val owner = raw.substring(1, semi).replace('.', '/')
        val rest = raw.substring(semi + 1)
        return if (isField) {
            val colon = rest.indexOf(':')
            if (colon > 0) Triple(owner, rest.substring(0, colon), rest.substring(colon + 1))
            else Triple(owner, rest, null)
        } else {
            val paren = rest.indexOf('(')
            if (paren > 0) Triple(owner, rest.substring(0, paren), rest.substring(paren))
            else Triple(owner, rest, null)
        }
    }

    private fun buildMixinAtTarget(owner: String, member: String, desc: String?, isField: Boolean): String {
        val sep = if (isField) ":" else ""
        return if (desc != null) "L$owner;$member$sep$desc" else "L$owner;$member"
    }

    private fun matchesBytecodeTarget(
        refs: Set<String>,
        owner: String,
        member: String,
        desc: String?,
        isField: Boolean,
    ): Boolean {
        return if (desc != null) {
            val exact = if (isField) "L$owner;$member:$desc" else "L$owner;$member$desc"
            exact in refs
        } else {
            val prefix = if (isField) "L$owner;$member:" else "L$owner;$member("
            refs.any { it.startsWith(prefix) }
        }
    }

    private fun toJvmInternalName(fqn: String): String {
        val parts = fqn.split('.')
        val sb = StringBuilder(fqn.length)
        var inClass = false
        for (p in parts) {
            if (sb.isNotEmpty()) sb.append(if (inClass) '$' else '/')
            if (p.isNotEmpty() && p[0].isUpperCase()) inClass = true
            sb.append(p)
        }
        return sb.toString()
    }

    private fun remapInternalOwner(
        ownerInternal: String,
        allClassRenames: Map<String, String>,
        dstMixinTarget: String,
    ): String {
        if (ownerInternal == "net/minecraft/client/gui/Gui" && dstMixinTarget == "net.minecraft.client.gui.Hud") {
            return "net/minecraft/client/gui/Hud"
        }
        val dotFqn = ownerInternal.replace('/', '.').replace('$', '.')
        val renamed = allClassRenames[dotFqn] ?: return ownerInternal
        return toJvmInternalName(renamed)
    }

    private fun findVerifiedRenamedMixinMethod(
        rawTarget: String,
        dstTarget: String,
        oldMethodName: String,
        srcDescs: List<String>,
        explicitDesc: String?,
        dstMembers: Fabric262SdkContext.ClassMembers,
        allClassRenames: Map<String, String>,
        methodRenames: Map<Triple<String, String, Int>, String>,
    ): Pair<String, String?>? {
        val relevantSrcDescs = if (explicitDesc != null) {
            if (explicitDesc in srcDescs) listOf(explicitDesc) else return null
        } else {
            srcDescs
        }
        val mappedNames = linkedSetOf<String>()
        for (sd in relevantSrcDescs) {
            val arity = Fabric262SdkContext.parseMethodDescriptor(sd)?.paramTypes?.size ?: return null
            val renamed = methodRenames[Triple(rawTarget, oldMethodName, arity)]
                ?: methodRenames[Triple(dstTarget, oldMethodName, arity)]
                ?: return null
            mappedNames.add(renamed)
        }
        if (mappedNames.size != 1) return null
        val newName = mappedNames.single()
        val dstDescs = dstMembers.methodDescriptors[newName].orEmpty()
        if (dstDescs.isEmpty()) return null
        for (sd in relevantSrcDescs) {
            val expectedDstDesc = remapJvmDescriptor(sd, allClassRenames)
            if (expectedDstDesc !in dstDescs) return null
        }
        val newExplicit = explicitDesc?.let { remapJvmDescriptor(it, allClassRenames) }
        return newName to newExplicit
    }

    private fun remapMethodName(
        ownerInternal: String,
        memberName: String,
        desc: String?,
        methodRenames: Map<Triple<String, String, Int>, String>,
    ): String {
        val ownerDot = ownerInternal.replace('/', '.').replace('$', '.')
        if (desc != null) {
            val arity = Fabric262SdkContext.parseMethodDescriptor(desc)?.paramTypes?.size ?: return memberName
            return methodRenames[Triple(ownerDot, memberName, arity)] ?: memberName
        }
        val matches = methodRenames.entries
            .filter { (k, _) -> k.first == ownerDot && k.second == memberName }
            .map { it.value }
            .toSet()
        return if (matches.size == 1) matches.single() else memberName
    }

    private fun remapJvmDescriptor(desc: String, allClassRenames: Map<String, String>): String {
        val sb = StringBuilder(desc.length)
        var i = 0
        while (i < desc.length) {
            if (desc[i] == 'L') {
                val semi = desc.indexOf(';', i + 1)
                if (semi > i + 1) {
                    val internal = desc.substring(i + 1, semi)
                    val dotFqn = internal.replace('/', '.').replace('$', '.')
                    val renamed = allClassRenames[dotFqn]
                    sb.append('L')
                    sb.append(if (renamed != null) toJvmInternalName(renamed) else internal)
                    sb.append(';')
                    i = semi + 1
                    continue
                }
            }
            sb.append(desc[i])
            i++
        }
        return sb.toString()
    }

    private fun buildAstTypeFromJvmName(
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        anchor: Node,
        rawJvmName: String,
    ): Type {
        if (rawJvmName.endsWith("[]")) {
            return ArrayType(buildAstTypeFromJvmName(cu, resolver, anchor, rawJvmName.removeSuffix("[]")))
        }
        val prim = when (rawJvmName) {
            "boolean" -> PrimitiveType.booleanType()
            "byte" -> PrimitiveType.byteType()
            "short" -> PrimitiveType.shortType()
            "char" -> PrimitiveType.charType()
            "int" -> PrimitiveType.intType()
            "long" -> PrimitiveType.longType()
            "float" -> PrimitiveType.floatType()
            "double" -> PrimitiveType.doubleType()
            else -> null
        }
        if (prim != null) return prim
        if ('$' in rawJvmName) {
            val outerFqn = rawJvmName.substringBefore('$')
            val innerParts = rawJvmName.substringAfter('$').split('$')
            val outerType = buildStaticOwnerType(cu, resolver, anchor, outerFqn)
            var cur = outerType
            for (part in innerParts) {
                cur = ClassOrInterfaceType(cur, part)
            }
            return cur
        }
        return buildStaticOwnerType(cu, resolver, anchor, rawJvmName)
    }

    private fun applyMemberDelegations(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        delegations: Map<Triple<String, String, Int>, Fabric262RuleTables.MemberDelegation>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false

        // 1. Method call delegations (e.g. mc.gui.getGuiTicks() -> mc.gui.hud.getGuiTicks(), mc.setScreen(s) -> mc.gui.setScreen(s))
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeOpt = mc.scope
            val scopeFqn = if (scopeOpt.isPresent) {
                resolver.resolveExprType(scopeOpt.get())?.replace('$', '.')
            } else {
                null
            } ?: continue

            val decl = delegations[Triple(scopeFqn, "method:${mc.nameAsString}", mc.arguments.size)] ?: continue
            val line = mc.begin.map { it.line }.orElse(1)
            val before = mc.toString()
            val match = exec.match(RULE_MEMBER_DELEGATIONS, file, line)

            var newScope: Expression = scopeOpt.get().clone()
            for (seg in decl.delegatePath.split('.')) {
                newScope = FieldAccessExpr(newScope, seg)
            }
            mc.setScope(newScope)
            mc.setName(decl.newMember)

            changes.add(
                Change(
                    file,
                    line,
                    "Delegate ${decl.ownerFqn.substringAfterLast('.')}.${decl.oldMember}(...) via ${decl.delegatePath}.${decl.newMember}(...)",
                    before,
                    mc.toString(),
                    Confidence.HIGH,
                    RULE_MEMBER_DELEGATIONS,
                )
            )
            match.accept()
            changed = true
        }

        // 2. Field read/any delegations (e.g. mc.screen -> mc.gui.screen(), mc.gui.vignetteBrightness -> mc.gui.hud.vignetteBrightness)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scopeFqn = resolver.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
            val declRead = delegations[Triple(scopeFqn, "field-read:${fa.nameAsString}", 0)]
            val declAny = delegations[Triple(scopeFqn, "field-any:${fa.nameAsString}", 0)]
            val decl = when {
                declRead != null && !isWriteTarget(fa) -> declRead
                declAny != null -> declAny
                else -> null
            } ?: continue

            val line = fa.begin.map { it.line }.orElse(1)
            val before = fa.toString()
            val match = exec.match(RULE_MEMBER_DELEGATIONS, file, line)

            var newScope: Expression = fa.scope.clone()
            for (seg in decl.delegatePath.split('.')) {
                newScope = FieldAccessExpr(newScope, seg)
            }
            val replacement: Expression = if (decl.newKind == "method") {
                MethodCallExpr(newScope, decl.newMember)
            } else {
                FieldAccessExpr(newScope, decl.newMember)
            }
            fa.replace(replacement)

            changes.add(
                Change(
                    file,
                    line,
                    "Delegate ${decl.ownerFqn.substringAfterLast('.')}.${decl.oldMember} via ${decl.delegatePath}.${decl.newMember}",
                    before,
                    replacement.toString(),
                    Confidence.HIGH,
                    RULE_MEMBER_DELEGATIONS,
                )
            )
            match.accept()
            changed = true
        }

        return changed
    }

    private fun applyOptionsHideGui(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "hideGui" || isWriteTarget(fa)) continue
            val optScope = fa.scope as? FieldAccessExpr ?: continue
            if (optScope.nameAsString != "options") continue
            val mcFqn = resolver.resolveExprType(optScope.scope)?.replace('$', '.') ?: continue
            if (mcFqn != "net.minecraft.client.Minecraft") continue

            val line = fa.begin.map { it.line }.orElse(1)
            val before = fa.toString()
            val match = exec.match(RULE_OPTIONS_HIDE_GUI, file, line)
            val replacement = MethodCallExpr(
                FieldAccessExpr(FieldAccessExpr(optScope.scope.clone(), "gui"), "hud"),
                "isHidden",
            )
            fa.replace(replacement)
            changes.add(
                Change(
                    file,
                    line,
                    "Migrate Minecraft.options.hideGui read to Minecraft.gui.hud.isHidden()",
                    before,
                    replacement.toString(),
                    Confidence.HIGH,
                    RULE_OPTIONS_HIDE_GUI,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    private fun applyMethodRenamesAndLightCoords(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        methodRenames: Map<Triple<String, String, Int>, String>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        val renamesByNameArity: Map<Pair<String, Int>, List<Pair<String, String>>> = methodRenames.entries
            .groupBy({ (k, _) -> k.second to k.third }, { (k, v) -> k.first to v })

        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeExpr = mc.scope.orElse(null)
            val line = mc.begin.map { it.line }.orElse(1)

            // LevelRenderer.getLightCoords(...) -> LightCoordsUtil.getLightCoords(...)
            if (scopeExpr != null && mc.nameAsString == "getLightCoords" && (mc.arguments.size == 2 || mc.arguments.size == 4)) {
                val staticOwner = resolver.resolveStaticTypeExpr(scopeExpr)?.replace('$', '.')
                if (staticOwner == "net.minecraft.client.renderer.LevelRenderer") {
                    val before = mc.toString()
                    val match = exec.match(RULE_LIGHT_COORDS_RELOCATION, file, line)
                    val targetFqn = "net.minecraft.util.LightCoordsUtil"
                    val newScope = buildStaticOwnerScope(cu, resolver, mc, targetFqn)
                    mc.setScope(newScope)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Relocate static LevelRenderer.getLightCoords(...) to LightCoordsUtil.getLightCoords(...)",
                            before,
                            mc.toString(),
                            Confidence.HIGH,
                            RULE_LIGHT_COORDS_RELOCATION,
                        )
                    )
                    match.accept()
                    changed = true
                    continue
                }
            }

            val candidates = renamesByNameArity[mc.nameAsString to mc.arguments.size] ?: continue
            val receiverFqn = (if (scopeExpr != null) resolver.resolveExprType(scopeExpr)
                else resolver.findEnclosingTypeAndFqn(mc)?.second)?.replace('$', '.') ?: continue
            val matched = candidates.singleOrNull { (owner, _) ->
                resolver.isSubtypeOrEqual(receiverFqn, setOf(owner)) && resolver.ownsCall(mc, receiverFqn, owner)
            } ?: continue
            val (matchedOwner, newName) = matched
            val oldName = mc.nameAsString
            val before = mc.toString()
            val match = exec.match(RULE_METHOD_RENAMES, file, line)
            mc.setName(newName)
            changes.add(
                Change(
                    file,
                    line,
                    "Rename ${matchedOwner.substringAfterLast('.')}.$oldName to $newName",
                    before,
                    mc.toString(),
                    Confidence.HIGH,
                    RULE_METHOD_RENAMES,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    private fun applyTargetedMethodRewrites(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Set<String> {
        val orphans = linkedSetOf<String>()
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeExpr = mc.scope.orElse(null) ?: continue
            val staticOwner = resolver.resolveStaticTypeExpr(scopeExpr)?.replace('$', '.') ?: continue
            val line = mc.begin.map { it.line }.orElse(1)

            // 1. EntityType.create(ValueInput, Level, EntitySpawnReason) -> wrap reason in new EntitySpawnRequest(reason, false)
            //    EntityType.loadEntityRecursive(CompoundTag, Level, EntitySpawnReason, EntityProcessor) -> wrap reason
            if (staticOwner == "net.minecraft.world.entity.EntityType") {
                val shouldWrapSpawnReason = when {
                    mc.nameAsString == "create" && mc.arguments.size == 3 ->
                        resolver.resolveExprType(mc.getArgument(2))?.replace('$', '.') == "net.minecraft.world.entity.EntitySpawnReason"
                    mc.nameAsString == "loadEntityRecursive" && mc.arguments.size == 4 ->
                        resolver.resolveExprType(mc.getArgument(0))?.replace('$', '.') == "net.minecraft.nbt.CompoundTag" &&
                            resolver.resolveExprType(mc.getArgument(2))?.replace('$', '.') == "net.minecraft.world.entity.EntitySpawnReason"
                    else -> false
                }
                if (shouldWrapSpawnReason) {
                    val before = mc.toString()
                    val match = exec.match(RULE_ENTITY_SPAWN_REQUEST, file, line)
                    val reqType = buildStaticOwnerType(cu, resolver, mc, "net.minecraft.world.entity.EntitySpawnRequest")
                    val wrapped = ObjectCreationExpr(
                        null,
                        reqType,
                        NodeList(mc.getArgument(2).clone(), BooleanLiteralExpr(false)),
                    )
                    mc.setArgument(2, wrapped)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Wrap EntitySpawnReason argument in new EntitySpawnRequest(..., false) for EntityType.${mc.nameAsString}",
                            before,
                            mc.toString(),
                            Confidence.HIGH,
                            RULE_ENTITY_SPAWN_REQUEST,
                        )
                    )
                    match.accept()
                    orphans.add("net.minecraft.world.entity.EntityType")
                    continue
                }

                // 2. EntityType.byString(arg) -> BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.tryParse(arg))
                if (mc.nameAsString == "byString" && mc.arguments.size == 1) {
                    val before = mc.toString()
                    val match = exec.match(RULE_ENTITY_TYPE_BY_STRING, file, line)
                    val regScope = buildStaticOwnerScope(cu, resolver, mc, "net.minecraft.core.registries.BuiltInRegistries")
                    val idScope = buildStaticOwnerScope(cu, resolver, mc, "net.minecraft.resources.Identifier")
                    val rep = MethodCallExpr(
                        FieldAccessExpr(regScope, "ENTITY_TYPE"),
                        "getOptional",
                        NodeList(MethodCallExpr(idScope, "tryParse", NodeList(mc.getArgument(0).clone()))),
                    )
                    mc.replace(rep)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Inline removed EntityType.byString(...) via BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.tryParse(...))",
                            before,
                            rep.toString(),
                            Confidence.HIGH,
                            RULE_ENTITY_TYPE_BY_STRING,
                        )
                    )
                    match.accept()
                    orphans.add("net.minecraft.world.entity.EntityType")
                    continue
                }
            }

            // 3. I18n.exists(key) -> Language.getInstance().has(key)
            if (staticOwner == "net.minecraft.client.resources.language.I18n" &&
                mc.nameAsString == "exists" && mc.arguments.size == 1
            ) {
                val before = mc.toString()
                val match = exec.match(RULE_I18N_EXISTS, file, line)
                val langScope = buildStaticOwnerScope(cu, resolver, mc, "net.minecraft.locale.Language")
                val rep = MethodCallExpr(
                    MethodCallExpr(langScope, "getInstance"),
                    "has",
                    NodeList(mc.getArgument(0).clone()),
                )
                mc.replace(rep)
                changes.add(
                    Change(
                        file,
                        line,
                        "Inline removed I18n.exists(...) via Language.getInstance().has(...)",
                        before,
                        rep.toString(),
                        Confidence.HIGH,
                        RULE_I18N_EXISTS,
                    )
                )
                match.accept()
                orphans.add("net.minecraft.client.resources.language.I18n")
            }
        }
        return orphans
    }

    private fun applyChatFormattingHelpers(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isNotEmpty()) continue
            val scopeExpr = mc.scope.orElse(null) ?: continue
            val scopeFqn = resolver.resolveExprType(scopeExpr)?.replace('$', '.') ?: continue
            if (scopeFqn != "net.minecraft.ChatFormatting") continue
            val line = mc.begin.map { it.line }.orElse(1)
            val before = mc.toString()

            when (mc.nameAsString) {
                "getName", "getSerializedName" -> {
                    val match = exec.match(RULE_CHAT_FORMATTING_HELPERS, file, line)
                    val localeScope = buildStaticOwnerScope(cu, resolver, mc, "java.util.Locale")
                    val rep = MethodCallExpr(
                        MethodCallExpr(scopeExpr.clone(), "name"),
                        "toLowerCase",
                        NodeList(FieldAccessExpr(localeScope, "ROOT")),
                    )
                    mc.replace(rep)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Inline removed ChatFormatting.${mc.nameAsString}() via name().toLowerCase(Locale.ROOT)",
                            before,
                            rep.toString(),
                            Confidence.HIGH,
                            RULE_CHAT_FORMATTING_HELPERS,
                        )
                    )
                    match.accept()
                    changed = true
                }
                "isColor" -> {
                    val match = exec.match(RULE_CHAT_FORMATTING_HELPERS, file, line)
                    val rep = EnclosedExpr(
                        BinaryExpr(
                            MethodCallExpr(scopeExpr.clone(), "ordinal"),
                            IntegerLiteralExpr("16"),
                            BinaryExpr.Operator.LESS,
                        )
                    )
                    mc.replace(rep)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Inline removed ChatFormatting.isColor() via (ordinal() < 16)",
                            before,
                            rep.toString(),
                            Confidence.HIGH,
                            RULE_CHAT_FORMATTING_HELPERS,
                        )
                    )
                    match.accept()
                    changed = true
                }
                "isFormat" -> {
                    if (!isSideEffectFreeExpr(scopeExpr)) {
                        exec.match(RULE_CHAT_FORMATTING_HELPERS, file, line).refuse(
                            "[EVALUATION_ORDER_UNSAFE] ChatFormatting.isFormat() receiver '$scopeExpr' may have side effects and cannot be evaluated twice."
                        )
                        continue
                    }
                    val match = exec.match(RULE_CHAT_FORMATTING_HELPERS, file, line)
                    val rep = EnclosedExpr(
                        BinaryExpr(
                            BinaryExpr(
                                MethodCallExpr(scopeExpr.clone(), "ordinal"),
                                IntegerLiteralExpr("16"),
                                BinaryExpr.Operator.GREATER_EQUALS,
                            ),
                            BinaryExpr(
                                MethodCallExpr(scopeExpr.clone(), "ordinal"),
                                IntegerLiteralExpr("21"),
                                BinaryExpr.Operator.LESS,
                            ),
                            BinaryExpr.Operator.AND,
                        )
                    )
                    mc.replace(rep)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Inline removed ChatFormatting.isFormat() on side-effect-free receiver via (ordinal() >= 16 && ordinal() < 21)",
                            before,
                            rep.toString(),
                            Confidence.HIGH,
                            RULE_CHAT_FORMATTING_HELPERS,
                        )
                    )
                    match.accept()
                    changed = true
                }
                "getChar" -> {
                    val match = exec.match(RULE_CHAT_FORMATTING_HELPERS, file, line)
                    val rep = MethodCallExpr(
                        MethodCallExpr(scopeExpr.clone(), "toString"),
                        "charAt",
                        NodeList(IntegerLiteralExpr("1")),
                    )
                    mc.replace(rep)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Inline removed ChatFormatting.getChar() via toString().charAt(1)",
                            before,
                            rep.toString(),
                            Confidence.HIGH,
                            RULE_CHAT_FORMATTING_HELPERS,
                        )
                    )
                    match.accept()
                    changed = true
                }
            }
        }
        return changed
    }

    private fun applyBlockPosCenter(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isNotEmpty()) continue
            val staticVec3Method = when (mc.nameAsString) {
                "getCenter" -> "atCenterOf"
                "getBottomCenter" -> "atBottomCenterOf"
                else -> continue
            }
            val scopeExpr = mc.scope.orElse(null)
            val receiver = (if (scopeExpr != null) resolver.resolveExprType(scopeExpr)
                else resolver.findEnclosingTypeAndFqn(mc)?.second)?.replace('$', '.') ?: continue
            val owner = "net.minecraft.core.BlockPos"
            if (!resolver.isSubtypeOrEqual(receiver, setOf(owner)) || !resolver.ownsCall(mc, receiver, owner)) continue
            val argExpr: Expression = scopeExpr?.clone() ?: ThisExpr()
            val line = mc.begin.map { it.line }.orElse(1)
            val before = mc.toString()
            val match = exec.match(RULE_BLOCKPOS_CENTER, file, line)
            val vec3Scope = buildStaticOwnerScope(cu, resolver, mc, "net.minecraft.world.phys.Vec3")
            val rep = MethodCallExpr(vec3Scope, staticVec3Method, NodeList(argExpr))
            mc.replace(rep)
            changes.add(
                Change(
                    file,
                    line,
                    "Inline removed BlockPos.${mc.nameAsString}() via Vec3.$staticVec3Method(...)",
                    before,
                    rep.toString(),
                    Confidence.HIGH,
                    RULE_BLOCKPOS_CENTER,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    private fun isSideEffectFreeExpr(expr: Expression): Boolean = when (expr) {
        is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> isSideEffectFreeExpr(expr.scope)
        is EnclosedExpr -> isSideEffectFreeExpr(expr.inner)
        else -> false
    }

    private fun applyStaticFieldRelocations(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        staticRelocs: Map<Pair<String, String>, Fabric262RuleTables.StaticFieldTarget>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Set<String> {
        val touchedOldOwners = linkedSetOf<String>()

        // 1. Explicit static imports: import static net.minecraft.world.entity.EntityType.PIG;
        for (imp in cu.imports.toList()) {
            if (!imp.isStatic || imp.isAsterisk) continue
            val full = imp.nameAsString
            val owner = full.substringBeforeLast('.', "")
            val member = full.substringAfterLast('.')
            val target = staticRelocs[owner to member] ?: continue
            val line = imp.begin.map { it.line }.orElse(1)
            val newFull = "${target.newOwnerFqn}.${target.newFieldName}"
            val match = exec.match(RULE_STATIC_FIELD_RELOCATIONS, file, line)
            imp.setName(newFull)
            changes.add(
                Change(
                    file,
                    line,
                    "Relocate static import $full -> $newFull",
                    "import static $full;",
                    "import static $newFull;",
                    Confidence.HIGH,
                    RULE_STATIC_FIELD_RELOCATIONS,
                )
            )
            match.accept()
            touchedOldOwners.add(owner)
        }

        // 2. Qualified / simple static FieldAccessExpr: EntityType.PIG -> EntityTypes.PIG
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            val oldFieldName = fa.nameAsString
            val target = staticRelocs[ownerFqn to oldFieldName] ?: continue
            val line = fa.begin.map { it.line }.orElse(1)
            val before = fa.toString()
            val match = exec.match(RULE_STATIC_FIELD_RELOCATIONS, file, line)
            val newScope = buildStaticOwnerScope(cu, resolver, fa, target.newOwnerFqn)
            fa.setScope(newScope)
            if (oldFieldName != target.newFieldName) fa.setName(target.newFieldName)
            changes.add(
                Change(
                    file,
                    line,
                    "Relocate static field $ownerFqn.$oldFieldName -> ${target.newOwnerFqn}.${target.newFieldName}",
                    before,
                    fa.toString(),
                    Confidence.HIGH,
                    RULE_STATIC_FIELD_RELOCATIONS,
                )
            )
            match.accept()
            touchedOldOwners.add(ownerFqn)
        }

        // 3. Unqualified NameExpr imported via `import static Owner.*;`
        val wildcardOwners = resolver.staticWildcardImportedOwners()
        if (wildcardOwners.isNotEmpty()) {
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (ne.parentNode.map { it is FieldAccessExpr && it.scope === ne }.orElse(false)) continue
                if (resolver.findDeclaredVariableType(ne, ne.nameAsString) != null) continue
                val matchedOwner = wildcardOwners.firstOrNull { (it to ne.nameAsString) in staticRelocs } ?: continue
                val target = staticRelocs[matchedOwner to ne.nameAsString] ?: continue
                val line = ne.begin.map { it.line }.orElse(1)
                val match = exec.match(RULE_STATIC_FIELD_RELOCATIONS, file, line)
                val newScope = buildStaticOwnerScope(cu, resolver, ne, target.newOwnerFqn)
                val rep = FieldAccessExpr(newScope, target.newFieldName)
                ne.replace(rep)
                changes.add(
                    Change(
                        file,
                        line,
                        "Relocate wildcard-imported static field $matchedOwner.${ne.nameAsString} -> ${target.newOwnerFqn}.${target.newFieldName}",
                        ne.nameAsString,
                        rep.toString(),
                        Confidence.HIGH,
                        RULE_STATIC_FIELD_RELOCATIONS,
                    )
                )
                match.accept()
                touchedOldOwners.add(matchedOwner)
            }
        }

        return touchedOldOwners
    }

    private fun applyCollectionFieldRewrites(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        collectionRewrites: Map<Pair<String, String>, Fabric262RuleTables.CollectionFieldTarget>,
        parser: JavaParser,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Set<String> {
        val touchedOldOwners = linkedSetOf<String>()

        fun buildCollectionExpr(anchor: Node, target: Fabric262RuleTables.CollectionFieldTarget): Expression {
            val ownerScope = buildStaticOwnerScope(cu, resolver, anchor, target.newOwnerFqn)
            val baseSrc = "${ownerScope}.${target.collectionField}.${target.accessorChain}"
            return parser.parseExpression<Expression>(baseSrc).result.orElseThrow {
                IllegalStateException("Failed to parse collection rewrite expression: $baseSrc")
            }
        }

        // 1. FieldAccessExpr: Blocks.RED_WOOL -> Blocks.WOOL.red(), BlockTags.OAK_LOGS -> BlockItemTags.OAK_LOGS.block()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            val target = collectionRewrites[ownerFqn to fa.nameAsString] ?: continue
            val line = fa.begin.map { it.line }.orElse(1)
            val before = fa.toString()
            val match = exec.match(RULE_COLLECTION_FIELD_REWRITES, file, line)
            val rep = buildCollectionExpr(fa, target)
            fa.replace(rep)
            changes.add(
                Change(
                    file,
                    line,
                    "Rewrite ${ownerFqn.substringAfterLast('.')}.${fa.nameAsString} to ${rep}",
                    before,
                    rep.toString(),
                    Confidence.HIGH,
                    RULE_COLLECTION_FIELD_REWRITES,
                )
            )
            match.accept()
            touchedOldOwners.add(ownerFqn)
        }

        // 2. Static imports of relocated collection constants -> rewrite unqualified uses & remove obsolete static import
        val staticImportsToRemove = mutableListOf<ImportDeclaration>()
        val staticMappedNames = linkedMapOf<String, Pair<String, Fabric262RuleTables.CollectionFieldTarget>>()
        for (imp in cu.imports) {
            if (!imp.isStatic || imp.isAsterisk) continue
            val owner = imp.nameAsString.substringBeforeLast('.', "")
            val member = imp.nameAsString.substringAfterLast('.')
            val target = collectionRewrites[owner to member] ?: continue
            staticMappedNames[member] = owner to target
            staticImportsToRemove.add(imp)
        }
        val wildcardOwners = resolver.staticWildcardImportedOwners()
        if (staticMappedNames.isNotEmpty() || wildcardOwners.isNotEmpty()) {
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (ne.parentNode.map { it is FieldAccessExpr && it.scope === ne }.orElse(false)) continue
                if (resolver.findDeclaredVariableType(ne, ne.nameAsString) != null) continue
                val pair = staticMappedNames[ne.nameAsString]
                    ?: wildcardOwners.firstNotNullOfOrNull { ow -> collectionRewrites[ow to ne.nameAsString]?.let { ow to it } }
                    ?: continue
                val (ownerFqn, target) = pair
                val line = ne.begin.map { it.line }.orElse(1)
                val match = exec.match(RULE_COLLECTION_FIELD_REWRITES, file, line)
                val rep = buildCollectionExpr(ne, target)
                ne.replace(rep)
                changes.add(
                    Change(
                        file,
                        line,
                        "Rewrite statically imported ${ownerFqn.substringAfterLast('.')}.${ne.nameAsString} to $rep",
                        ne.nameAsString,
                        rep.toString(),
                        Confidence.HIGH,
                        RULE_COLLECTION_FIELD_REWRITES,
                    )
                )
                match.accept()
                touchedOldOwners.add(ownerFqn)
            }
        }
        for (imp in staticImportsToRemove) {
            imp.remove()
        }

        return touchedOldOwners
    }

    private fun applyClassRenames(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        renameMap: Map<String, String>,
        blendFactorSources: Set<String>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        val importedTargets = linkedSetOf<String>()
        val existingImports = cu.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toMutableSet()

        // Track what will be imported BEFORE mutating AST so Fabric262AstResolver knows simple-name safety
        for (imp in cu.imports) {
            if (imp.isStatic || imp.isAsterisk) continue
            val mapped = renameMap[imp.nameAsString]
            if (mapped != null) {
                importedTargets.add(mapped)
            }
        }

        // 1. Rewrite all AST type references (ClassOrInterfaceType, static FieldAccessExpr, NameExpr)
        val astHits = resolver.rewriteTypeReferences(renameMap, importedTargets) { oldFqn, newFqn, line ->
            val ruleId = if (oldFqn in blendFactorSources) RULE_BLEND_FACTOR_MERGE else RULE_CLASS_RENAMES
            val match = exec.match(ruleId, file, line)
            changes.add(
                Change(
                    file,
                    line,
                    "Migrate type reference $oldFqn -> $newFqn",
                    oldFqn,
                    newFqn,
                    Confidence.HIGH,
                    ruleId,
                )
            )
            match.accept()
        }
        if (astHits > 0) changed = true

        // 2. Rewrite imports (deduplicating when DestFactor + SourceFactor both merge to BlendFactor!)
        for (imp in cu.imports.toList()) {
            val line = imp.begin.map { it.line }.orElse(1)
            if (imp.isStatic && !imp.isAsterisk) {
                val owner = imp.nameAsString.substringBeforeLast('.', "")
                val member = imp.nameAsString.substringAfterLast('.')
                val mappedOwner = renameMap[owner] ?: continue
                val newFull = "$mappedOwner.$member"
                val ruleId = if (owner in blendFactorSources) RULE_BLEND_FACTOR_MERGE else RULE_CLASS_RENAMES
                val match = exec.match(ruleId, file, line)
                if (cu.imports.any { it !== imp && it.isStatic && !it.isAsterisk && it.nameAsString == newFull }) {
                    imp.remove()
                } else {
                    imp.setName(newFull)
                }
                changes.add(
                    Change(
                        file,
                        line,
                        "Update static import ${imp.nameAsString} -> $newFull",
                        "import static $owner.$member;",
                        "import static $newFull;",
                        Confidence.HIGH,
                        ruleId,
                    )
                )
                match.accept()
                changed = true
                continue
            }
            if (imp.isStatic && imp.isAsterisk) {
                val mappedOwner = renameMap[imp.nameAsString] ?: continue
                val ruleId = if (imp.nameAsString in blendFactorSources) RULE_BLEND_FACTOR_MERGE else RULE_CLASS_RENAMES
                val match = exec.match(ruleId, file, line)
                if (cu.imports.any { it !== imp && it.isStatic && it.isAsterisk && it.nameAsString == mappedOwner }) {
                    imp.remove()
                } else {
                    imp.setName(mappedOwner)
                }
                changes.add(
                    Change(
                        file,
                        line,
                        "Update static wildcard import -> $mappedOwner.*",
                        "import static ${imp.nameAsString}.*;",
                        "import static $mappedOwner.*;",
                        Confidence.HIGH,
                        ruleId,
                    )
                )
                match.accept()
                changed = true
                continue
            }
            if (!imp.isStatic && !imp.isAsterisk) {
                val oldFqn = imp.nameAsString
                val newFqn = renameMap[oldFqn] ?: continue
                val ruleId = if (oldFqn in blendFactorSources) RULE_BLEND_FACTOR_MERGE else RULE_CLASS_RENAMES
                val match = exec.match(ruleId, file, line)
                val targetSimple = newFqn.substringAfterLast('.')
                val conflictsWithOtherImport = cu.imports.any { other ->
                    other !== imp && !other.isStatic && !other.isAsterisk &&
                        other.nameAsString != newFqn &&
                        other.nameAsString.substringAfterLast('.') == targetSimple
                }
                val duplicateOfExisting = cu.imports.any { other ->
                    other !== imp && !other.isStatic && !other.isAsterisk && other.nameAsString == newFqn
                }
                if (duplicateOfExisting || conflictsWithOtherImport) {
                    imp.remove()
                } else {
                    imp.setName(newFqn)
                    existingImports.add(newFqn)
                }
                changes.add(
                    Change(
                        file,
                        line,
                        "Update import $oldFqn -> $newFqn",
                        "import $oldFqn;",
                        "import $newFqn;",
                        Confidence.HIGH,
                        ruleId,
                    )
                )
                match.accept()
                changed = true
            }
        }

        return changed
    }

    private fun buildStaticOwnerScope(
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        anchor: Node,
        targetFqn: String,
    ): Expression {
        val simple = targetFqn.substringAfterLast('.')
        return if (resolver.isSimpleNameSafeAt(anchor, simple, targetFqn, willImportTarget = true, allowVarCollision = false)) {
            ensureImport(cu, targetFqn)
            NameExpr(simple)
        } else {
            resolver.buildQualifiedExpr(targetFqn)
        }
    }

    private fun buildStaticOwnerType(
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        anchor: Node,
        targetFqn: String,
    ): ClassOrInterfaceType {
        val simple = targetFqn.substringAfterLast('.')
        return if (resolver.isSimpleNameSafeAt(anchor, simple, targetFqn, willImportTarget = true, allowVarCollision = true)) {
            ensureImport(cu, targetFqn)
            ClassOrInterfaceType(null, simple)
        } else {
            resolver.buildQualifiedType(targetFqn)
        }
    }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }) {
            cu.addImport(fqn)
        }
    }

    private fun pruneUnusedExplicitImports(cu: CompilationUnit, candidateFqns: Set<String>) {
        if (candidateFqns.isEmpty()) return
        for (imp in cu.imports.toList()) {
            if (imp.isStatic || imp.isAsterisk) continue
            if (imp.nameAsString !in candidateFqns) continue
            val simple = imp.nameAsString.substringAfterLast('.')
            val usedInType = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple && it.scope.isEmpty }
            val usedInName = cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
            if (!usedInType && !usedInName) {
                imp.remove()
            }
        }
    }

    private fun isWriteTarget(expr: Expression): Boolean {
        val p = expr.parentNode.orElse(null) ?: return false
        if (p is AssignExpr && p.target === expr) return true
        if (p is UnaryExpr && p.expression === expr && p.operator in setOf(
                UnaryExpr.Operator.PREFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT,
                UnaryExpr.Operator.POSTFIX_DECREMENT,
            )
        ) return true
        return false
    }
}
