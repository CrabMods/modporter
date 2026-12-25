package com.modporter.rules.fabric2612to262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Pure JavaParser AST + JLS symbol-ownership pass applying verified unobfuscated
 * Fabric 26.1.2 -> Fabric 26.2 transformations backed by paired SDK bytecode diffs.
 *
 * Zero raw regex/text replacements, zero mod-name hardcoding, zero silent fallbacks.
 * Every non-lossless or unsupported API fails closed with a standardized refusal category.
 */
internal class Fabric262ApiPass(
    private val sdk: Fabric262SdkContext,
) : Pass {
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
        RULE_MEMBER_DELEGATIONS,
        RULE_MIXIN_GUI_TO_HUD,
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
        const val RULE_MEMBER_DELEGATIONS = "fabric-26.1.2-to-fabric-26.2.api.member-delegations"
        const val RULE_MIXIN_GUI_TO_HUD = "fabric-26.1.2-to-fabric-26.2.mixin.gui-to-hud"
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
            "getById", "getByName", "getChar", "getColor", "getId",
            "getName", "getNames", "getSerializedName", "isColor", "isFormat",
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

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric262ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()

        val sourceSolver = sdk.createSourceSolver(info)
        val targetSolver = sdk.createTargetSolver(info)
        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        if (sourceSolver != null) {
            parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        } else if (targetSolver != null) {
            parserCfg.setSymbolResolver(JavaSymbolSolver(targetSolver))
        }
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        var parseErrors = 0
        for (file in info.allJavaFiles) {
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
            add("net.minecraft.world.item.ItemStack")
            add("net.minecraft.world.level.block.Block")
            add("net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext")
            add("net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry")
            add("net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry.Context")
            add("net.fabricmc.fabric.api.registry.DecoratedPotPatternRegistry")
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

            // B. SDK-backed @Mixin(Gui.class) -> @Mixin(Hud.class) retargeting
            if (guiTargetMembers != null && hudTargetMembers != null) {
                if (retargetGuiMixinsToHud(file, cu, resolver, guiTargetMembers, hudTargetMembers, exec, changes)) {
                    fileModified = true
                    potentiallyOrphanedImports.add("net.minecraft.client.gui.Gui")
                }
            }

            // C. Receiver delegations (Minecraft -> gui/hud/gameRenderer, Gui -> hud)
            if (applyMemberDelegations(file, cu, resolver, delegations, exec, changes)) {
                fileModified = true
            }

            // D. Method renames & LevelRenderer.getLightCoords -> LightCoordsUtil.getLightCoords
            if (applyMethodRenamesAndLightCoords(file, cu, resolver, methodRenames, exec, changes)) {
                fileModified = true
                potentiallyOrphanedImports.add("net.minecraft.client.renderer.LevelRenderer")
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
            val allClassRenames = classRenames + BLEND_FACTOR_MERGES
            if (applyClassRenames(file, cu, resolver, allClassRenames, BLEND_FACTOR_MERGES.keys, exec, changes)) {
                fileModified = true
            }

            if (fileModified) {
                pruneUnusedExplicitImports(cu, potentiallyOrphanedImports)
                if (write) {
                    file.writeText(cu.toString(), UTF_8)
                }
            }
        }

        val notes = listOf(
            ReportNote(
                "Fabric262ApiPass",
                "Analyzed ${parsed.size}/${info.allJavaFiles.size} Java files for Fabric 26.1.2 -> 26.2 API rules (changes=${changes.size}, write=$write)."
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
        }

        // 4. Method calls with removed/incompatible signatures in 26.2
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val line = mc.begin.map { it.line }.orElse(1)
            val scopeFqn = mc.scope.map { resolver.resolveExprType(it)?.replace('$', '.') }.orElse(null) ?: continue
            val mName = mc.nameAsString
            val arity = mc.arguments.size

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
                scopeFqn == "net.minecraft.world.entity.EntityType" && mName == "byString" && arity == 1 -> {
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] EntityType.byString(String) was removed in Minecraft 26.2."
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
            }
        }

        // 5. Override of removed Block.updateEntityMovementAfterFallOn
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val tdFqn = resolver.resolveUnqualifiedType(td.nameAsString, td) ?: continue
            if (!resolver.isSubtypeOrEqual(tdFqn, setOf("net.minecraft.world.level.block.Block"))) continue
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
    }

    private fun retargetGuiMixinsToHud(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        guiMembers: Fabric262SdkContext.ClassMembers,
        hudMembers: Fabric262SdkContext.ClassMembers,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val targets = resolver.resolveExactMixinTargets(td) ?: continue
            if (targets != setOf("net.minecraft.client.gui.Gui")) continue

            val referencedMethods = linkedSetOf<String>()
            val referencedFields = linkedSetOf<String>()

            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                for (ann in md.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    when {
                        annSimple in MIXIN_METHOD_ANNOTATIONS -> extractMixinMethodNames(ann, referencedMethods)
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
                        "[MISSING_TARGET_SDK] @Mixin(Gui.class) references member(s) absent from both Gui and Hud in 26.2 SDK: ${missing.joinToString(", ")}"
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
                        ClassOrInterfaceType(null, "Hud")
                    } else {
                        resolver.buildQualifiedType(targetFqn)
                    }
                    val replaced = replaceMixinGuiClassExpr(mixinAnn, resolver, newType)
                    if (replaced) {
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

    private fun extractMixinMethodNames(ann: AnnotationExpr, out: MutableSet<String>) {
        val expr: Expression? = when (ann) {
            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "method" }?.value
            else -> null
        }
        if (expr == null) return
        when (expr) {
            is StringLiteralExpr -> out.add(normalizeMixinMethodName(expr.value))
            is ArrayInitializerExpr -> expr.values.filterIsInstance<StringLiteralExpr>().forEach {
                out.add(normalizeMixinMethodName(it.value))
            }
        }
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

    private fun applyMethodRenamesAndLightCoords(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262AstResolver,
        methodRenames: Map<Triple<String, String, Int>, String>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeExpr = mc.scope.orElse(null) ?: continue
            val line = mc.begin.map { it.line }.orElse(1)

            // LevelRenderer.getLightCoords(...) -> LightCoordsUtil.getLightCoords(...)
            if (mc.nameAsString == "getLightCoords" && (mc.arguments.size == 2 || mc.arguments.size == 4)) {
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

            val scopeFqn = resolver.resolveExprType(scopeExpr)?.replace('$', '.') ?: continue
            val newName = methodRenames[Triple(scopeFqn, mc.nameAsString, mc.arguments.size)] ?: continue
            val before = mc.toString()
            val match = exec.match(RULE_METHOD_RENAMES, file, line)
            mc.setName(newName)
            changes.add(
                Change(
                    file,
                    line,
                    "Rename ${scopeFqn.substringAfterLast('.')}.${before.substringAfterLast('.').substringBefore('(')} to $newName",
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
            val target = staticRelocs[ownerFqn to fa.nameAsString] ?: continue
            val line = fa.begin.map { it.line }.orElse(1)
            val before = fa.toString()
            val match = exec.match(RULE_STATIC_FIELD_RELOCATIONS, file, line)
            val newScope = buildStaticOwnerScope(cu, resolver, fa, target.newOwnerFqn)
            fa.setScope(newScope)
            if (fa.nameAsString != target.newFieldName) fa.setName(target.newFieldName)
            changes.add(
                Change(
                    file,
                    line,
                    "Relocate static field $ownerFqn.${fa.nameAsString} -> ${target.newOwnerFqn}.${target.newFieldName}",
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
