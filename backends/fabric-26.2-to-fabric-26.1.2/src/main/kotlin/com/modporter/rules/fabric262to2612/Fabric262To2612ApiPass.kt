package com.modporter.rules.fabric262to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * Pure JavaParser AST + JLS symbol-ownership pass applying verified unobfuscated
 * Fabric 26.2 -> Fabric 26.1.2 backport transformations backed by paired SDK bytecode diffs.
 *
 * Zero raw regex/text replacements, zero mod-name hardcoding, zero silent fallbacks.
 * Every 26.2-only, non-lossless, or ambiguous API fails closed with a standardized refusal category.
 */
internal class Fabric262To2612ApiPass(
    private val sdk: Fabric262To2612SdkContext,
) : Pass {
    override val name = "Fabric 26.2 -> 26.1.2 API"
    override val order = 20

    override val registeredRuleIds = setOf(
        Fabric262To2612ProjectLayout.SOURCE_ROOTS,
        RULE_PARSE_CHECK,
        RULE_CLASS_RENAMES,
        RULE_BLEND_FUNCTION_UNWRAP,
        RULE_STATIC_FIELD_RELOCATIONS,
        RULE_COLLECTION_FIELD_UNWRAPPINGS,
        RULE_METHOD_RENAMES,
        RULE_LIGHT_COORDS_RELOCATION,
        RULE_ENTITY_SPAWN_REQUEST_UNWRAP,
        RULE_BLOCK_ENTITY_TYPE_CTOR,
        RULE_TAGS_PROVIDER_TAG_TO_BUILDER,
        RULE_EMISSIVE_RENDERING_PREDICATE,
        RULE_COLLISION_CONTEXT_OVERLOAD,
        RULE_TEXT_COLOR_CONSTANTS,
        RULE_RESOURCE_KEY_IDS_TO_CREATE,
        RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT,
        RULE_GLYPH_VISITOR_ACCEPT_RENDERABLE,
        RULE_MEMBER_UNWRAPPINGS,
        RULE_HUD_HIDE_TO_OPTIONS,
        RULE_MIXIN_HUD_TO_GUI,
        RULE_MIXIN_INJECT_TRIMMED_PARAMS,
        RULE_MIXIN_TARGET_VERIFICATION,
        RULE_MIXIN_NON_PUBLIC_TARGET,
        RULE_NON_LOSSLESS_REFUSAL,
        RULE_UNSUPPORTED_LOADER_REFUSAL,
    )

    companion object {
        const val RULE_PARSE_CHECK = "fabric-26.2-to-fabric-26.1.2.api.parse-check"
        const val RULE_CLASS_RENAMES = "fabric-26.2-to-fabric-26.1.2.api.class-renames"
        const val RULE_BLEND_FUNCTION_UNWRAP = "fabric-26.2-to-fabric-26.1.2.api.blend-function-unwrap"
        const val RULE_STATIC_FIELD_RELOCATIONS = "fabric-26.2-to-fabric-26.1.2.api.static-field-relocations"
        const val RULE_COLLECTION_FIELD_UNWRAPPINGS = "fabric-26.2-to-fabric-26.1.2.api.collection-field-unwrappings"
        const val RULE_METHOD_RENAMES = "fabric-26.2-to-fabric-26.1.2.api.method-renames"
        const val RULE_LIGHT_COORDS_RELOCATION = "fabric-26.2-to-fabric-26.1.2.api.light-coords-relocation"
        const val RULE_ENTITY_SPAWN_REQUEST_UNWRAP = "fabric-26.2-to-fabric-26.1.2.api.entity-spawn-request-unwrap"
        const val RULE_BLOCK_ENTITY_TYPE_CTOR = "fabric-26.2-to-fabric-26.1.2.api.block-entity-type-ctor"
        const val RULE_TAGS_PROVIDER_TAG_TO_BUILDER = "fabric-26.2-to-fabric-26.1.2.api.tags-provider-tag-to-builder"
        const val RULE_EMISSIVE_RENDERING_PREDICATE = "fabric-26.2-to-fabric-26.1.2.api.emissive-rendering-predicate"
        const val RULE_COLLISION_CONTEXT_OVERLOAD = "fabric-26.2-to-fabric-26.1.2.api.collision-context-overload"
        const val RULE_TEXT_COLOR_CONSTANTS = "fabric-26.2-to-fabric-26.1.2.api.text-color-constants"
        const val RULE_RESOURCE_KEY_IDS_TO_CREATE = "fabric-26.2-to-fabric-26.1.2.api.resource-key-ids-to-create"
        const val RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT = "fabric-26.2-to-fabric-26.1.2.api.extra-codecs-optional-always-present"
        const val RULE_GLYPH_VISITOR_ACCEPT_RENDERABLE = "fabric-26.2-to-fabric-26.1.2.api.glyph-visitor-accept-renderable"
        const val RULE_MEMBER_UNWRAPPINGS = "fabric-26.2-to-fabric-26.1.2.api.member-unwrappings"

        private data class ResourceKeyIdsSpec(
            val idsFqn: String,
            val idsInternal: String,
            val targetHolderInternal: String,
            val targetFieldBaseInternal: String,
            val registriesField: String,
        )

        private val RESOURCE_KEY_IDS_SPECS = listOf(
            ResourceKeyIdsSpec(
                "net.minecraft.world.entity.EntityTypeIds",
                "net/minecraft/world/entity/EntityTypeIds",
                "net/minecraft/world/entity/EntityType",
                "net/minecraft/world/entity/EntityType",
                "ENTITY_TYPE",
            ),
            ResourceKeyIdsSpec(
                "net.minecraft.references.BlockIds",
                "net/minecraft/references/BlockIds",
                "net/minecraft/world/level/block/Blocks",
                "net/minecraft/world/level/block/Block",
                "BLOCK",
            ),
            ResourceKeyIdsSpec(
                "net.minecraft.references.ItemIds",
                "net/minecraft/references/ItemIds",
                "net/minecraft/world/item/Items",
                "net/minecraft/world/item/Item",
                "ITEM",
            ),
            ResourceKeyIdsSpec(
                "net.minecraft.world.item.alchemy.PotionIds",
                "net/minecraft/world/item/alchemy/PotionIds",
                "net/minecraft/world/item/alchemy/Potions",
                "net/minecraft/core/Holder",
                "POTION",
            ),
            ResourceKeyIdsSpec(
                "net.minecraft.world.level.block.entity.BlockEntityTypeIds",
                "net/minecraft/world/level/block/entity/BlockEntityTypeIds",
                "net/minecraft/world/level/block/entity/BlockEntityType",
                "net/minecraft/world/level/block/entity/BlockEntityType",
                "BLOCK_ENTITY_TYPE",
            ),
            ResourceKeyIdsSpec(
                "net.minecraft.world.level.material.FluidIds",
                "net/minecraft/world/level/material/FluidIds",
                "net/minecraft/world/level/material/Fluids",
                "net/minecraft/world/level/material/Fluid",
                "FLUID",
            ),
        ).associateBy { it.idsFqn }
        const val RULE_HUD_HIDE_TO_OPTIONS = "fabric-26.2-to-fabric-26.1.2.api.hud-hide-to-options"
        const val RULE_MIXIN_HUD_TO_GUI = "fabric-26.2-to-fabric-26.1.2.mixin.hud-to-gui"
        const val RULE_MIXIN_INJECT_TRIMMED_PARAMS = "fabric-26.2-to-fabric-26.1.2.mixin.inject-trimmed-params"
        const val RULE_MIXIN_TARGET_VERIFICATION = "fabric-26.2-to-fabric-26.1.2.mixin.target-verification"
        const val RULE_MIXIN_NON_PUBLIC_TARGET = "fabric-26.2-to-fabric-26.1.2.mixin.non-public-target"
        const val RULE_NON_LOSSLESS_REFUSAL = "fabric-26.2-to-fabric-26.1.2.api.non-lossless-refusal"
        const val RULE_UNSUPPORTED_LOADER_REFUSAL = "fabric-26.2-to-fabric-26.1.2.api.unsupported-loader-refusal"

        private val NON_LOSSLESS_TYPES = mapOf(
            "com.mojang.blaze3d.pipeline.BindGroupLayout" to "BindGroupLayout is a Minecraft 26.2 Vulkan/Blaze3D API with no 26.1.2 equivalent.",
            "com.mojang.blaze3d.textures.GpuFormat" to "GpuFormat is a Minecraft 26.2 Blaze3D API with redesigned format constants.",
            "com.mojang.blaze3d.pipeline.BlendEquation" to "BlendEquation is a Minecraft 26.2 BlendFunction API not present in 26.1.2.",
            "com.mojang.blaze3d.platform.BlendOp" to "BlendOp is a Minecraft 26.2 BlendFunction API not present in 26.1.2.",
            "net.minecraft.network.protocol.game.ServerboundSpectatorActionPacket" to "ServerboundSpectatorActionPacket does not exist in Minecraft 26.1.2.",
            "net.minecraft.commands.arguments.TeamColorArgument" to "TeamColorArgument returns TeamColor and has no lossless 26.1.2 ColorArgument mapping.",
            "net.minecraft.advancements.predicates.entity.CubeMobPredicate" to "CubeMobPredicate generalizes Slime/SulfurCube and has no lossless 26.1.2 SlimePredicate mapping.",
            "net.minecraft.world.entity.monster.cubemob.AbstractCubeMob" to "AbstractCubeMob was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
            "net.minecraft.world.level.block.SpeleothemBlock" to "SpeleothemBlock was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
            "net.minecraft.world.level.block.ColorCollection" to "ColorCollection runtime wrapper does not exist in Minecraft 26.1.2.",
            "net.minecraft.world.level.block.WeatheringCopperCollection" to "WeatheringCopperCollection runtime wrapper does not exist in Minecraft 26.1.2.",
            "net.minecraft.data.tags.BlockItemTagAppender" to "BlockItemTagAppender was added in Minecraft 26.2 and does not exist in 26.1.2.",
        )

        private val UNSUPPORTED_FABRIC_TYPES = mapOf(
            "net.fabricmc.fabric.api.advancement.v1.AdvancementEvents" to "AdvancementEvents was added in Fabric API 0.161.2+26.2 and does not exist in 0.155.5+26.1.2.",
            "net.fabricmc.fabric.api.advancement.v1.AdvancementSource" to "AdvancementSource was added in Fabric API 0.161.2+26.2 and does not exist in 0.155.5+26.1.2.",
            "net.fabricmc.fabric.api.advancement.v1.FabricAdvancementBuilder" to "FabricAdvancementBuilder was added in Fabric API 0.161.2+26.2 and does not exist in 0.155.5+26.1.2.",
            "net.fabricmc.fabric.api.block.v1.FluidFlowEvents" to "FluidFlowEvents was added in Fabric API 0.161.2+26.2 and does not exist in 0.155.5+26.1.2.",
            "net.fabricmc.fabric.api.client.rendering.v1.FabricOrderedSubmitNodeCollector" to "FabricOrderedSubmitNodeCollector was added in Fabric API 0.161.2+26.2 and does not exist in 0.155.5+26.1.2.",
            "net.fabricmc.fabric.api.client.rendering.v1.FeatureRendererRegistry" to "FeatureRendererRegistry was added in Fabric API 0.161.2+26.2 and does not exist in 0.155.5+26.1.2.",
            "net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhase" to "SubmitRenderPhase was added in Fabric API 0.161.2+26.2 and does not exist in 0.155.5+26.1.2.",
            "net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhases" to "SubmitRenderPhases was added in Fabric API 0.161.2+26.2 and does not exist in 0.155.5+26.1.2.",
            "net.fabricmc.fabric.api.item.v1.ItemClickBehaviorCallback" to "ItemClickBehaviorCallback was added in Fabric API 0.161.2+26.2 and does not exist in 0.155.5+26.1.2.",
        )

        private val VALID_SOURCE_FACTORS = setOf(
            "CONSTANT_ALPHA", "CONSTANT_COLOR", "DST_ALPHA", "DST_COLOR", "ONE",
            "ONE_MINUS_CONSTANT_ALPHA", "ONE_MINUS_CONSTANT_COLOR", "ONE_MINUS_DST_ALPHA",
            "ONE_MINUS_DST_COLOR", "ONE_MINUS_SRC_ALPHA", "ONE_MINUS_SRC_COLOR",
            "SRC_ALPHA", "SRC_ALPHA_SATURATE", "SRC_COLOR", "ZERO",
        )

        private val VALID_DEST_FACTORS = VALID_SOURCE_FACTORS - "SRC_ALPHA_SATURATE"

        private val TEXT_COLOR_LEGACY_CONSTANTS = setOf(
            "BLACK", "DARK_BLUE", "DARK_GREEN", "DARK_AQUA", "DARK_RED", "DARK_PURPLE",
            "GOLD", "GRAY", "DARK_GRAY", "BLUE", "GREEN", "AQUA", "RED",
            "LIGHT_PURPLE", "YELLOW", "WHITE",
        )

        private val MIXIN_METHOD_ANNOTATIONS = setOf(
            "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant",
            "WrapOperation", "WrapMethod", "ModifyExpressionValue", "WrapWithCondition", "ModifyReturnValue",
        )

        private val DETACHED_GUI_METHODS = setOf(
            "screen", "setScreen", "overlay", "setOverlay", "chatListener",
            "openChatScreen", "toastManager", "splashManager",
        )

        private val DETACHED_GAMERENDERER_METHODS = setOf(
            "mainRenderTarget", "renderBuffers",
        )

        private val SDK_PREFIXES = listOf(
            "net.minecraft.",
            "com.mojang.blaze3d.",
            "net.fabricmc.fabric.",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric262To2612ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.2" &&
            context.target.platform == "fabric@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val inputs = sdk.inputs(root)
        val info = try {
            Fabric262To2612ProjectLayout.inspect(root, inputs)
        } catch (invalid: Fabric262To2612ProjectLayout.UnsupportedRoots) {
            return invalid.refuse(this, sdk)
        }
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()
        val stagedWrites = linkedMapOf<Path, String>()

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
            val result = Fabric262To2612ProjectLayout.parseJavaSource(parser, inputs.readText(file))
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

        val allTypes = Fabric262To2612AstResolver.collectProjectTypes(parsed)
        val classRenames = Fabric262To2612RuleTables.classRenames
        val staticRelocs = Fabric262To2612RuleTables.staticFieldRelocations
        val methodRenames = Fabric262To2612RuleTables.methodRenames
        val unwrappings = Fabric262To2612RuleTables.memberUnwrappings
        val collUnwrappings = Fabric262To2612RuleTables.collectionFieldUnwrappings
        val collFieldKeys = Fabric262To2612RuleTables.collectionFieldKeys

        val knownTypes = buildSet {
            addAll(classRenames.keys)
            addAll(classRenames.values)
            addAll(NON_LOSSLESS_TYPES.keys)
            addAll(UNSUPPORTED_FABRIC_TYPES.keys)
            addAll(staticRelocs.keys.map { it.first })
            addAll(staticRelocs.values.map { it.newOwnerFqn })
            addAll(collUnwrappings.keys.map { it.first })
            addAll(collUnwrappings.values.map { it.newOwnerFqn })
            add("com.mojang.blaze3d.platform.BlendFactor")
            add("com.mojang.blaze3d.platform.SourceFactor")
            add("com.mojang.blaze3d.platform.DestFactor")
            add("com.mojang.blaze3d.pipeline.BlendFunction")
            add("com.mojang.blaze3d.pipeline.RenderPipeline")
            add("com.mojang.blaze3d.pipeline.RenderPipeline.Builder")
            add("net.minecraft.client.Minecraft")
            add("net.minecraft.client.Options")
            add("net.minecraft.client.gui.Gui")
            add("net.minecraft.client.gui.Hud")
            add("net.minecraft.client.renderer.GameRenderer")
            add("net.minecraft.client.renderer.LevelRenderer")
            add("net.minecraft.util.LightCoordsUtil")
            add("net.minecraft.util.ExtraCodecs")
            add("net.minecraft.world.effect.MobEffect")
            add("net.minecraft.client.gui.Font")
            add("net.minecraft.client.gui.Font.GlyphVisitor")
            add("net.minecraft.client.gui.font.TextRenderable")
            add("net.minecraft.client.gui.font.TextRenderable.Styled")
            add("com.mojang.serialization.Codec")
            add("java.util.Optional")
            add("net.minecraft.core.registries.Registries")
            add("net.minecraft.resources.ResourceKey")
            add("net.minecraft.resources.Identifier")
            addAll(RESOURCE_KEY_IDS_SPECS.keys)
            add("net.minecraft.world.entity.Entity")
            add("net.minecraft.world.entity.EntityType")
            add("net.minecraft.world.entity.EntityTypes")
            add("net.minecraft.world.entity.EntitySpawnReason")
            add("net.minecraft.world.entity.EntitySpawnRequest")
            add("net.minecraft.world.level.CollisionGetter")
            add("net.minecraft.world.phys.shapes.CollisionContext")
            add("net.minecraft.network.chat.TextColor")
            add("net.minecraft.ChatFormatting")
            add("net.minecraft.world.level.block.Block")
            add("net.minecraft.world.level.block.Blocks")
            add("net.minecraft.world.level.block.state.BlockBehaviour")
            add("net.minecraft.world.level.block.state.BlockBehaviour.Properties")
            add("net.minecraft.world.level.block.state.BlockBehaviour.StatePredicate")
            add("net.minecraft.world.level.block.state.BlockState")
            add("net.minecraft.world.level.BlockGetter")
            add("net.minecraft.core.BlockPos")
            add("net.minecraft.world.item.Items")
            add("net.minecraft.tags.BlockItemTags")
            add("net.minecraft.tags.BlockTags")
            add("net.minecraft.tags.ItemTags")
            add("net.minecraft.world.level.block.entity.BlockEntityType")
            add("net.minecraft.world.level.block.entity.BlockEntityType.BlockEntitySupplier")
            add("net.minecraft.world.level.block.entity.BlockEntityTypes")
            add("net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder")
            add("net.minecraft.world.level.storage.ValueInput")
            add("net.minecraft.nbt.CompoundTag")
            add("net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor")
            add("net.minecraft.data.tags.TagsProvider")
            add("net.minecraft.data.tags.TagAppender")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagAppender")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.BlockTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.ItemTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.EntityTypeTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.FluidTagsProvider")
            add("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.BlockEntityTypeTagsProvider")
        }

        val guiTargetMembers = sdk.declaredMembersInTarget("net/minecraft/client/gui/Gui")

        for ((file, cu) in parsed) {
            val resolver = Fabric262To2612AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownTypeFqns = knownTypes,
                sourceSolver = sourceSolver,
                targetSolver = targetSolver,
                sdk = sdk,
            )

            // A. Pre-rewrite fail-closed refusal checks
            checkPreRewriteRefusals(file, cu, resolver, staticRelocs, collUnwrappings, collFieldKeys, exec)

            var fileModified = false
            val potentiallyOrphanedImports = linkedSetOf<String>()

            // B. Paired-SDK Mixin passes: @Mixin(Hud) -> @Mixin(Gui), @Inject trimmed params, and bytecode target verification
            if (guiTargetMembers != null) {
                if (retargetHudMixinsToGui(file, cu, resolver, guiTargetMembers, exec, changes)) {
                    fileModified = true
                    potentiallyOrphanedImports.add("net.minecraft.client.gui.Hud")
                    resolver.clearExprCache()
                }
            }
            if (migrateInjectTrimmedParams(file, cu, resolver, classRenames, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }
            if (verifyAndMigrateMixinTargets(file, cu, resolver, classRenames, methodRenames, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }
            if (retargetNonPublicMixinTargets(file, cu, resolver, exec, changes, potentiallyOrphanedImports)) {
                fileModified = true
                resolver.clearExprCache()
            }

            // C. Receiver unwrappings (mc.gui.hud.isHidden/toggle, mc.gui.* -> mc.*, mc.gameRenderer.* -> mc.*, gui.hud.* -> gui.*)
            if (applyHudHideToOptions(file, cu, resolver, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }
            if (applyMemberUnwrappings(file, cu, resolver, unwrappings, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }

            // D. Method renames, LightCoordsUtil.getLightCoords -> LevelRenderer.getLightCoords,
            //    EntitySpawnRequest unwrapping, and contextual BlendFunction(BlendFactor...) unwrapping
            if (applyMethodRenamesAndLightCoords(file, cu, resolver, methodRenames, exec, changes)) {
                fileModified = true
                potentiallyOrphanedImports.add("net.minecraft.util.LightCoordsUtil")
                resolver.clearExprCache()
            }
            if (applyEntitySpawnRequestUnwrap(file, cu, resolver, exec, changes)) {
                fileModified = true
                potentiallyOrphanedImports.add("net.minecraft.world.entity.EntitySpawnRequest")
                resolver.clearExprCache()
            }
            if (applyBlendFunctionUnwrap(file, cu, resolver, exec, changes)) {
                fileModified = true
                potentiallyOrphanedImports.add("com.mojang.blaze3d.platform.BlendFactor")
                resolver.clearExprCache()
            }
            if (applyBlockEntityTypeCtor(file, cu, info, resolver, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }
            if (applyTagsProviderTagToBuilder(file, cu, resolver, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }
            if (applyEmissiveRenderingPredicate(file, cu, resolver, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }
            if (applyCollisionContextOverload(file, cu, resolver, exec, changes)) {
                fileModified = true
                potentiallyOrphanedImports.add("net.minecraft.world.phys.shapes.CollisionContext")
                resolver.clearExprCache()
            }
            if (applyTextColorConstants(file, cu, resolver, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }
            if (applyResourceKeyIdsToCreate(file, cu, resolver, exec, changes, potentiallyOrphanedImports)) {
                fileModified = true
                resolver.clearExprCache()
            }
            if (applyExtraCodecsOptionalAlwaysPresent(file, cu, resolver, exec, changes, potentiallyOrphanedImports)) {
                fileModified = true
                resolver.clearExprCache()
            }
            if (applyGlyphVisitorAcceptRenderable(file, cu, resolver, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }

            // E. Static field relocations (EntityTypes.* -> EntityType.*, BlockEntityTypes.* -> BlockEntityType.*, Hud.NAUSEA_LOCATION -> Gui.NAUSEA_LOCATION, BlockTags.CONCRETE_POWDERS -> CONCRETE_POWDER)
            val relocOldOwners = applyStaticFieldRelocations(file, cu, resolver, staticRelocs, exec, changes)
            if (relocOldOwners.isNotEmpty()) {
                fileModified = true
                potentiallyOrphanedImports.addAll(relocOldOwners)
                resolver.clearExprCache()
            }

            // F. Collection & BlockItemTags unwrappings (Blocks.WOOL.red() -> Blocks.RED_WOOL, BlockItemTags.OAK_LOGS.block() -> BlockTags.OAK_LOGS)
            val collOldOwners = applyCollectionFieldUnwrappings(file, cu, resolver, collUnwrappings, exec, changes)
            if (collOldOwners.isNotEmpty()) {
                fileModified = true
                potentiallyOrphanedImports.addAll(collOldOwners)
                resolver.clearExprCache()
            }

            // G. 1-to-1 bijective class renames (185 entries)
            if (applyClassRenames(file, cu, resolver, classRenames, exec, changes)) {
                fileModified = true
                resolver.clearExprCache()
            }

            if (fileModified) {
                pruneUnusedExplicitImports(cu, potentiallyOrphanedImports)
            }

            // H. Post-rewrite residual refusal checks (catches unmigrated EntitySpawnRequest, BlendFactor, raw Hud, detached Gui/GameRenderer)
            checkPostRewriteRefusals(file, cu, resolver, exec)

            if (fileModified) {
                stagedWrites[file] = cu.toString()
            }
        }

        val notes = listOf(
            ReportNote(
                "Fabric262To2612ApiPass",
                "Analyzed ${parsed.size}/${info.allJavaFiles.size} Java files for Fabric 26.2 -> 26.1.2 API rules (changes=${changes.size}, write=$write)."
            )
        )
        val result = exec.recordIn(
            PassResult(
                name,
                changes,
                notes = notes,
                registeredRuleIds = registeredRuleIds,
            )
        )
        if (result.refusals.isNotEmpty() || result.errors.isNotEmpty()) {
            sdk.hasPriorRefusal = true
            sdk.stagedWrites.clear()
        } else if (!sdk.hasPriorRefusal) {
            if (sdk.deferFlush) {
                for ((path, content) in stagedWrites) {
                    sdk.stagedWrites[path.toAbsolutePath().normalize()] = content
                }
            } else if (write) {
                inputs.commit(stagedWrites.mapValues { it.value.toByteArray() })
            }
        }
        return result
    }

    // Both APIs spell this method "builder", and the erased descriptor on the base
    // provider is identical. Only the generic signatures establish a ResourceKey appender.
    private fun tagBuilderProblem(
        call: MethodCallExpr,
        receiver: String,
        resolver: Fabric262To2612AstResolver,
        direct: Boolean,
    ): String? {
        val base = "net/fabricmc/fabric/api/datagen/v1/provider/FabricTagsProvider"
        val tag = "Lnet/minecraft/tags/TagKey"
        val app = "Lnet/minecraft/data/tags/TagAppender"
        val key = "Lnet/minecraft/resources/ResourceKey"
        val erased = "($tag;)$app;"
        val generic = "($tag<TT;>;)"
        val targetProblem = "[MISSING_TARGET_SDK] FabricTagsProvider.builder(TagKey) needs the protected " +
            "26.1.2 key-based TagAppender<ResourceKey<T>, T> signature."
        val sourceProblem = "[MISSING_SOURCE_SDK] Unproven 26.2 FabricTagsProvider.builder(TagKey) signature."
        fun proves(
            members: Fabric262To2612SdkContext.ClassMembers?,
            name: String,
            descriptor: String,
            signature: String,
            requireVarargs: Boolean = false,
        ): Boolean {
            val flags = members?.methodAccess?.get(name + descriptor) ?: return false
            return flags and 0x0005 != 0 && flags and 0x004a == 0 &&
                (!requireVarargs || flags and 0x0080 != 0) &&
                members.methodSignatures[name + descriptor] == signature &&
                members.methodDescriptors[name]?.count { it == descriptor } == 1
        }
        val target = sdk.declaredMembersInTarget(base)
        if (!proves(target, "builder", erased, "$generic$app<$key<TT;>;TT;>;") ||
            target?.methodDescriptors?.get("builder")?.size != 1) return targetProblem
        // The tag(TagKey) rewrite already proves its source owner independently.
        if (!direct) return null
        if (!proves(sdk.declaredMembersInSource(base), "builder", erased, "$generic$app<TT;>;"))
            return sourceProblem
        val type = when {
            resolver.isSubtypeOrEqual(receiver, setOf(base.replace('/', '.') + ".BlockTagsProvider")) ->
                "BlockTagsProvider" to "Lnet/minecraft/world/level/block/Block;"
            resolver.isSubtypeOrEqual(receiver, setOf(base.replace('/', '.') + ".ItemTagsProvider")) ->
                "ItemTagsProvider" to "Lnet/minecraft/world/item/Item;"
            else -> return "[NON_LOSSLESS_FEATURE] Unproven FabricTagsProvider.builder receiver."
        }
        val child = base + "$" + type.first
        val specialized = "Lnet/minecraft/data/tags/BlockItemTagAppender"
        val src = sdk.declaredMembersInSource(child)
        if (src?.superInternalName != base || !proves(
                src,
                "builder",
                "($tag;)$specialized;",
                "($tag<" + type.second + ">;)$specialized<" + type.second + ">;",
            )
        ) return sourceProblem
        val intrinsic = base + "\$FabricIntrinsicHolderTagsProvider"
        val dst = sdk.declaredMembersInTarget(child)
        val middle = sdk.declaredMembersInTarget(intrinsic)
        if (dst?.superInternalName != intrinsic || middle?.superInternalName != base ||
            "builder" in dst.methods || "builder" in middle.methods) return targetProblem

        // No expression escapes, aliases, assignments, or calls that rely on the 26.2-specific
        // BlockItemTagAppender. Only key-based fluent calls (direct or via a non-escaping local `var`)
        // with an equivalent paired-SDK API are safe.
        val unsafe = "[NON_LOSSLESS_FEATURE] Unsupported or escaping FabricTagsProvider.builder chain."
        if (call.typeArguments.isPresent || call.arguments[0] is NullLiteralExpr) return unsafe

        fun isVoidStatementParent(stmt: ExpressionStmt): Boolean {
            val p = stmt.parentNode.orElse(null)
            if (p is com.github.javaparser.ast.stmt.BlockStmt) return true
            if (p is LambdaExpr) {
                val outerCall = p.parentNode.orElse(null) as? MethodCallExpr ?: return false
                return outerCall.nameAsString in setOf("forEach", "forEachOrdered", "ifPresent")
            }
            return false
        }

        fun verifyFluentChain(startNode: Expression): String? {
            var current = startNode
            while (true) {
                val parent = current.parentNode.orElse(null)
                if (parent is ExpressionStmt && isVoidStatementParent(parent)) {
                    return if (current === startNode) unsafe else null
                }
                if (parent !is MethodCallExpr || parent.scope.orElse(null) !== current ||
                    parent.typeArguments.isPresent || parent.arguments.isEmpty()) return unsafe
                if (parent.arguments.any { it is NullLiteralExpr }) return unsafe
                val owner: String
                val srcDesc: String
                val dstDesc: String
                val srcSig: String
                val dstSig: String
                var needVarargs = false
                when (parent.nameAsString) {
                    "add" -> {
                        if (parent.arguments.any {
                                resolver.resolveExprType(it)?.substringBefore('<') != "net.minecraft.resources.ResourceKey"
                            }
                        ) return unsafe
                        owner = app.drop(1)
                        if (parent.arguments.size == 1) {
                            srcDesc = "($key;)$app;"
                            dstDesc = "(Ljava/lang/Object;)$app;"
                            srcSig = "($key<TT;>;)"
                            dstSig = "(TE;)"
                        } else {
                            srcDesc = "([$key;)$app;"
                            dstDesc = "([Ljava/lang/Object;)$app;"
                            srcSig = "([$key<TT;>;)"
                            dstSig = "([TE;)"
                            needVarargs = true
                        }
                    }
                    "addOptional" -> {
                        if (parent.arguments.size != 1 ||
                            resolver.resolveExprType(parent.arguments[0])?.substringBefore('<') != "net.minecraft.resources.ResourceKey"
                        ) return unsafe
                        owner = app.drop(1)
                        srcDesc = "($key;)$app;"
                        dstDesc = "(Ljava/lang/Object;)$app;"
                        srcSig = "($key<TT;>;)"
                        dstSig = "(TE;)"
                    }
                    "addAll" -> {
                        if (parent.arguments.size != 1) return unsafe
                        val container = resolveKeyContainerKind(parent.arguments[0], resolver) ?: return unsafe
                        val jvmContainer = if (container == "Stream") "Ljava/util/stream/Stream" else "Ljava/util/Collection"
                        owner = app.drop(1)
                        srcDesc = "($jvmContainer;)$app;"
                        dstDesc = "($jvmContainer;)$app;"
                        srcSig = "($jvmContainer<$key<TT;>;>;)"
                        dstSig = "($jvmContainer<TE;>;)"
                    }
                    "addTag", "addOptionalTag" -> {
                        if (parent.arguments.size != 1) return unsafe
                        owner = app.drop(1)
                        srcDesc = "($tag;)$app;"
                        dstDesc = "($tag;)$app;"
                        srcSig = generic
                        dstSig = generic
                    }
                    "forceAddTag" -> {
                        if (parent.arguments.size != 1) return unsafe
                        owner = "net/fabricmc/fabric/api/datagen/v1/provider/FabricTagAppender"
                        srcDesc = "($tag;)$app;"
                        dstDesc = "($tag;)$app;"
                        srcSig = generic
                        dstSig = generic
                    }
                    else -> return unsafe
                }
                if (!proves(sdk.declaredMembersInSource(owner), parent.nameAsString, srcDesc, "$srcSig$app<TT;>;", needVarargs))
                    return sourceProblem
                if (!proves(sdk.declaredMembersInTarget(owner), parent.nameAsString, dstDesc, "$dstSig$app<TE;TT;>;", needVarargs))
                    return targetProblem
                current = parent
            }
        }

        // Allow a strictly non-escaping local `var tag = builder(TagKey);` alias when every
        // reference in the enclosing block (at least one!) is a verified statement-only fluent chain.
        val vd = call.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
        if (vd != null && vd.initializer.orElse(null) === call && vd.type.isVarType) {
            val vde = vd.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr
            val declStmt = vde?.parentNode?.orElse(null) as? ExpressionStmt
            val ownerBlock = declStmt?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt
            if (vde != null && vde.variables.size == 1 && ownerBlock != null) {
                val varName = vd.nameAsString
                val uses = ownerBlock.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
                if (uses.isEmpty()) return unsafe
                for (use in uses) {
                    val useParent = use.parentNode.orElse(null)
                    if (useParent !is MethodCallExpr || useParent.scope.orElse(null) !== use) return unsafe
                    verifyFluentChain(use)?.let { return it }
                }
                return null
            }
            return unsafe
        }
        return verifyFluentChain(call)
    }

    private fun classifyKeyContainerType(
        type: com.github.javaparser.ast.type.Type,
        resolver: Fabric262To2612AstResolver,
    ): String? {
        val cit = type as? ClassOrInterfaceType ?: return null
        val kind = when (resolver.resolveTypeFqn(cit)?.replace('$', '.')) {
            "java.util.Collection", "java.util.List", "java.util.Set" -> "Collection"
            "java.util.stream.Stream" -> "Stream"
            else -> return null
        }
        val args = cit.typeArguments.orElse(null) ?: return null
        if (args.size != 1) return null
        val elem = args[0] as? ClassOrInterfaceType ?: return null
        if (resolver.resolveTypeFqn(elem)?.replace('$', '.') != "net.minecraft.resources.ResourceKey") return null
        return kind
    }

    private fun resolveKeyContainerKind(
        expr: Expression,
        resolver: Fabric262To2612AstResolver,
    ): String? {
        when (expr) {
            is MethodCallExpr -> {
                val scope = expr.scope.orElse(null)
                if (scope != null && scope !is ThisExpr) return null
                val encl = resolver.findEnclosingTypeAndFqn(expr)?.first ?: return null
                val matches = encl.members.filterIsInstance<MethodDeclaration>().filter { md ->
                    md.nameAsString == expr.nameAsString && (
                        md.parameters.size == expr.arguments.size ||
                            (md.parameters.isNotEmpty() && md.parameters.last().isVarArgs &&
                                expr.arguments.size >= md.parameters.size - 1)
                        )
                }
                if (matches.size != 1) return null
                return classifyKeyContainerType(matches[0].type, resolver)
            }
            is NameExpr -> {
                val targetName = expr.nameAsString
                var cur: Node? = expr
                while (cur != null) {
                    if (cur is com.github.javaparser.ast.stmt.BlockStmt) {
                        val hit = cur.statements.asReversed()
                            .filterIsInstance<ExpressionStmt>()
                            .mapNotNull { it.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr }
                            .flatMap { it.variables }
                            .firstOrNull { it.nameAsString == targetName }
                        if (hit != null) return classifyKeyContainerType(hit.type, resolver)
                    } else if (cur is MethodDeclaration) {
                        val param = cur.parameters.firstOrNull { it.nameAsString == targetName }
                        if (param != null) return classifyKeyContainerType(param.type, resolver)
                    } else if (cur is TypeDeclaration<*>) {
                        val field = cur.members.filterIsInstance<FieldDeclaration>()
                            .flatMap { it.variables }
                            .firstOrNull { it.nameAsString == targetName }
                        if (field != null) return classifyKeyContainerType(field.type, resolver)
                    }
                    cur = cur.parentNode.orElse(null)
                }
                return null
            }
            else -> return null
        }
    }

    private fun checkPreRewriteRefusals(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        staticRelocs: Map<Pair<String, String>, Fabric262To2612RuleTables.StaticFieldTarget>,
        collUnwrappings: Map<Triple<String, String, String>, Fabric262To2612RuleTables.CollectionFieldUnwrapping>,
        collFieldKeys: Set<Pair<String, String>>,
        exec: RuleExecution,
    ) {
        val reported = mutableSetOf<Pair<String, Int>>()
        fun refuseOnce(ruleId: String, line: Int, reason: String) {
            if (reported.add(ruleId to line)) {
                exec.match(ruleId, file, line).refuse(reason)
            }
        }

        // 1. Imports of 26.2-only non-lossless or unsupported Fabric API types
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
            if (imp.isStatic) {
                val member = name.substringAfterLast('.')
                if ((checkType == "net.minecraft.world.entity.EntityTypes" ||
                        checkType == "net.minecraft.world.level.block.entity.BlockEntityTypes") &&
                    (checkType to member) !in staticRelocs
                ) {
                    refuseOnce(
                        RULE_STATIC_FIELD_RELOCATIONS,
                        line,
                        "[MISSING_TARGET_SDK] $checkType.$member does not exist in Minecraft 26.1.2 SDK."
                    )
                }
            }
        }

        // 2. Resolved type references
        for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
            val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
            val line = t.begin.map { it.line }.orElse(1)
            NON_LOSSLESS_TYPES[fqn]?.let { msg ->
                refuseOnce(RULE_NON_LOSSLESS_REFUSAL, line, "[NON_LOSSLESS_FEATURE] $msg ($fqn)")
            }
            UNSUPPORTED_FABRIC_TYPES[fqn]?.let { msg ->
                refuseOnce(RULE_UNSUPPORTED_LOADER_REFUSAL, line, "[UNSUPPORTED_LOADER_API] $msg ($fqn)")
            }
            if ((fqn == "net.minecraft.data.tags.TagAppender" ||
                    fqn == "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagAppender") &&
                t.typeArguments.map { it.size == 1 }.orElse(false)
            ) {
                val simple = fqn.substringAfterLast('.')
                refuseOnce(
                    RULE_TAGS_PROVIDER_TAG_TO_BUILDER,
                    line,
                    "[NON_LOSSLESS_FEATURE] Minecraft 26.2 $simple<T> (1 type parameter) is incompatible with 26.1.2 $simple<E, T> (2 type parameters)."
                )
            }
        }

        // 3. Static field accesses: 26.2-only EntityTypes/BlockEntityTypes constants & non-unwrappable collection/BlockItemTags accesses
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
            val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            val fieldName = fa.nameAsString

            if ((ownerFqn == "net.minecraft.world.entity.EntityTypes" ||
                    ownerFqn == "net.minecraft.world.level.block.entity.BlockEntityTypes") &&
                (ownerFqn to fieldName) !in staticRelocs
            ) {
                refuseOnce(
                    RULE_STATIC_FIELD_RELOCATIONS,
                    line,
                    "[MISSING_TARGET_SDK] $ownerFqn.$fieldName does not exist in Minecraft 26.1.2 SDK."
                )
            }

            if ((ownerFqn to fieldName) in collFieldKeys || ownerFqn == "net.minecraft.tags.BlockItemTags") {
                val chain = detectCollectionAccessorChain(fa, ownerFqn, fieldName, collUnwrappings)
                if (chain == null || Triple(ownerFqn, fieldName, chain.first) !in collUnwrappings) {
                    val category = if (ownerFqn == "net.minecraft.tags.BlockItemTags" && chain != null) {
                        "[MISSING_TARGET_SDK]"
                    } else {
                        "[NON_LOSSLESS_FEATURE]"
                    }
                    val detail = chain?.first?.let { ".$it" } ?: ""
                    refuseOnce(
                        RULE_COLLECTION_FIELD_UNWRAPPINGS,
                        line,
                        "$category $ownerFqn.$fieldName$detail has no lossless 26.1.2 constant mapping."
                    )
                }
            }
        }

        // 4. 26.2-only method calls & constructors
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val line = mc.begin.map { it.line }.orElse(1)
            val mName = mc.nameAsString
            val arity = mc.arguments.size

            if (mName == "builder" && arity == 1) {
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
                    val next = mc.parentNode.orElse(null) as? MethodCallExpr
                    val problem = if (next?.nameAsString == "getBuilder" && next.scope.orElse(null) === mc) {
                        "[UNSUPPORTED_LOADER_API] FabricTagAppender.getBuilder() does not exist in 26.1.2."
                    } else tagBuilderProblem(mc, receiverFqn, resolver, direct = true)
                    if (problem != null) refuseOnce(RULE_UNSUPPORTED_LOADER_REFUSAL, line, problem)
                    continue
                }
            }

            val scopeFqn = mc.scope.map { resolver.resolveExprType(it)?.replace('$', '.') }.orElse(null) ?: continue
            when {
                mName == "getBuilder" && arity == 0 &&
                    resolver.isSubtypeOrEqual(
                        scopeFqn,
                        setOf(
                            "net.minecraft.data.tags.TagAppender",
                            "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagAppender",
                            "net.minecraft.data.tags.BlockItemTagAppender",
                        )
                    ) -> {
                    refuseOnce(
                        RULE_UNSUPPORTED_LOADER_REFUSAL,
                        line,
                        "[UNSUPPORTED_LOADER_API] FabricTagAppender.getBuilder() was added in Fabric API 26.2 and does not exist in 26.1.2."
                    )
                }
                scopeFqn == "com.mojang.blaze3d.pipeline.RenderPipeline.Builder" &&
                    mName in setOf("withVertexBinding", "withPrimitiveTopology", "withBindGroupLayout") -> {
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] RenderPipeline.Builder.$mName(...) is a 26.2 Vulkan/Blaze3D API with no 26.1.2 equivalent."
                    )
                }
                scopeFqn == "com.mojang.blaze3d.pipeline.BlendFunction" &&
                    (mName == "color" || mName == "alpha") && arity == 0 -> {
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] BlendFunction.$mName() returns 26.2 BlendEquation and does not exist in 26.1.2."
                    )
                }
                resolver.isSubtypeOrEqual(scopeFqn, setOf("net.minecraft.world.level.block.Block")) &&
                    mName == "getBounceRestitution" && arity == 0 -> {
                    refuseOnce(
                        RULE_NON_LOSSLESS_REFUSAL,
                        line,
                        "[NON_LOSSLESS_FEATURE] Block.getBounceRestitution() does not exist in Minecraft 26.1.2."
                    )
                }
            }
        }

        // 5. Overrides of 26.2-only methods
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val tdFqn = resolver.resolveUnqualifiedType(td.nameAsString, td) ?: continue
            if (resolver.isSubtypeOrEqual(tdFqn, setOf("net.minecraft.world.level.block.Block"))) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.nameAsString == "getBounceRestitution" && md.parameters.isEmpty()) {
                        refuseOnce(
                            RULE_NON_LOSSLESS_REFUSAL,
                            md.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Overriding Block.getBounceRestitution() is unsupported in Minecraft 26.1.2."
                        )
                    }
                }
            }
            if (resolver.isSubtypeOrEqual(tdFqn, setOf("net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor"))) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.nameAsString == "codec" && md.parameters.isEmpty()) {
                        refuseOnce(
                            RULE_NON_LOSSLESS_REFUSAL,
                            md.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Overriding StructureProcessor.codec() is unsupported in Minecraft 26.1.2 (26.1.2 requires StructureProcessor.getType())."
                        )
                    }
                }
            }
        }
    }

    private fun checkPostRewriteRefusals(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
    ) {
        val reported = mutableSetOf<Pair<String, Int>>()
        fun refuseOnce(ruleId: String, line: Int, reason: String) {
            if (reported.add(ruleId to line)) {
                exec.match(ruleId, file, line).refuse(reason)
            }
        }

        // 1. Residual BlendFactor, EntitySpawnRequest, or raw Hud types
        for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
            val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
            val line = t.begin.map { it.line }.orElse(1)
            when (fqn) {
                "com.mojang.blaze3d.platform.BlendFactor" -> refuseOnce(
                    RULE_BLEND_FUNCTION_UNWRAP,
                    line,
                    "[AMBIGUOUS_TARGET] BlendFactor merges 26.1.2 SourceFactor and DestFactor and cannot be backported outside an unambiguous BlendFunction constructor."
                )
                "net.minecraft.world.entity.EntitySpawnRequest" -> refuseOnce(
                    RULE_ENTITY_SPAWN_REQUEST_UNWRAP,
                    line,
                    "[NON_LOSSLESS_FEATURE] EntitySpawnRequest does not exist in Minecraft 26.1.2 and can only be unwrapped from inline new EntitySpawnRequest(reason, false) arguments."
                )
                "net.minecraft.client.gui.Hud" -> refuseOnce(
                    RULE_NON_LOSSLESS_REFUSAL,
                    line,
                    "[NON_LOSSLESS_FEATURE] Direct reference to 26.2 net.minecraft.client.gui.Hud has no lossless 26.1.2 type mapping outside verified @Mixin(Hud.class) / <gui>.hud.<member>."
                )
                "net.minecraft.world.level.block.entity.BlockEntityType.BlockEntitySupplier" -> refuseOnce(
                    RULE_BLOCK_ENTITY_TYPE_CTOR,
                    line,
                    "[NON_LOSSLESS_FEATURE] BlockEntityType.BlockEntitySupplier is private in Minecraft 26.1.2; use FabricBlockEntityTypeBuilder.Factory instead."
                )
            }
        }

        // 2. Residual BlendFactor static field references or invalid BlendFunction constructors
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            val line = fa.begin.map { it.line }.orElse(1)
            val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
            if (ownerFqn == "com.mojang.blaze3d.platform.BlendFactor") {
                refuseOnce(
                    RULE_BLEND_FUNCTION_UNWRAP,
                    line,
                    "[AMBIGUOUS_TARGET] BlendFactor.${fa.nameAsString} cannot be disambiguated between 26.1.2 SourceFactor and DestFactor here."
                )
            }
            if (fa.nameAsString == "hud") {
                val scopeFqn = resolver.resolveExprType(fa.scope)?.replace('$', '.')
                if (scopeFqn == "net.minecraft.client.gui.Gui") {
                    refuseOnce(
                        RULE_MEMBER_UNWRAPPINGS,
                        line,
                        "[NON_LOSSLESS_FEATURE] Unmigrated Gui.hud access has no equivalent field in Minecraft 26.1.2."
                    )
                }
            }
        }

        for (oc in cu.findAll(ObjectCreationExpr::class.java)) {
            val fqn = resolver.resolveTypeFqn(oc.type)?.replace('$', '.') ?: continue
            val line = oc.begin.map { it.line }.orElse(1)
            if (fqn == "com.mojang.blaze3d.pipeline.BlendFunction" && oc.arguments.size !in setOf(2, 4)) {
                refuseOnce(
                    RULE_BLEND_FUNCTION_UNWRAP,
                    line,
                    "[NON_LOSSLESS_FEATURE] BlendFunction(${oc.arguments.size} args) uses 26.2 BlendOp/BlendEquation not supported in Minecraft 26.1.2."
                )
            }
        }

        // 3. Detached Gui / GameRenderer / Hud method calls that could not be unwrapped through Minecraft
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val scopeExpr = mc.scope.orElse(null) ?: continue
            val scopeFqn = resolver.resolveExprType(scopeExpr)?.replace('$', '.') ?: continue
            val line = mc.begin.map { it.line }.orElse(1)
            val mName = mc.nameAsString
            when {
                scopeFqn == "net.minecraft.client.gui.Gui" && mName in DETACHED_GUI_METHODS -> {
                    refuseOnce(
                        RULE_MEMBER_UNWRAPPINGS,
                        line,
                        "[NON_LOSSLESS_FEATURE] Detached Gui.$mName(...) cannot be unwrapped to Minecraft.$mName(...) without an owning Minecraft receiver."
                    )
                }
                scopeFqn == "net.minecraft.client.renderer.GameRenderer" && mName in DETACHED_GAMERENDERER_METHODS -> {
                    refuseOnce(
                        RULE_MEMBER_UNWRAPPINGS,
                        line,
                        "[NON_LOSSLESS_FEATURE] Detached GameRenderer.$mName(...) cannot be unwrapped to Minecraft without an owning Minecraft receiver."
                    )
                }
                scopeFqn == "net.minecraft.client.gui.Hud" && (mName == "isHidden" || mName == "toggle") -> {
                    refuseOnce(
                        RULE_HUD_HIDE_TO_OPTIONS,
                        line,
                        "[NON_LOSSLESS_FEATURE] Detached Hud.$mName() cannot be mapped to Minecraft.options.hideGui without an owning Minecraft.gui.hud receiver."
                    )
                }
            }
        }

        // 4. Paired-SDK check: any remaining 26.2-only Minecraft/Blaze3D/Fabric type absent from 26.1.2 SDK
        if (sdk.sourceClassIndex.isNotEmpty() && sdk.targetClassIndex.isNotEmpty()) {
            fun checkSdkClass(fqn: String, line: Int, kind: String) {
                val dot = fqn.replace('$', '.')
                if (SDK_PREFIXES.none { dot.startsWith(it) }) return
                if (sdk.hasClassInSourceSdk(dot) && !sdk.hasClassInTargetSdk(dot)) {
                    val ruleId = if (dot.startsWith("net.fabricmc.fabric.")) {
                        RULE_UNSUPPORTED_LOADER_REFUSAL
                    } else {
                        RULE_NON_LOSSLESS_REFUSAL
                    }
                    refuseOnce(
                        ruleId,
                        line,
                        "[MISSING_TARGET_SDK] 26.2-only $kind '$dot' does not exist in Minecraft/Fabric 26.1.2 SDK."
                    )
                }
            }
            for (imp in cu.imports) {
                if (imp.isAsterisk) continue
                val checkFqn = if (imp.isStatic) imp.nameAsString.substringBeforeLast('.', "") else imp.nameAsString
                if (checkFqn.isNotEmpty()) {
                    checkSdkClass(checkFqn, imp.begin.map { it.line }.orElse(1), if (imp.isStatic) "static import owner" else "import")
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(t) ?: continue
                checkSdkClass(fqn, t.begin.map { it.line }.orElse(1), "type reference")
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val fqn = resolver.resolveStaticTypeExpr(fa) ?: continue
                checkSdkClass(fqn, fa.begin.map { it.line }.orElse(1), "static type reference")
            }
        }
    }

    private fun detectCollectionAccessorChain(
        baseFa: FieldAccessExpr,
        ownerFqn: String,
        fieldName: String,
        collUnwrappings: Map<Triple<String, String, String>, Fabric262To2612RuleTables.CollectionFieldUnwrapping>,
    ): Pair<String, MethodCallExpr>? {
        val p1 = baseFa.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (p1.scope.orElse(null) !== baseFa || p1.arguments.isNotEmpty()) return null
        val oneStep = "${p1.nameAsString}()"
        val p2 = p1.parentNode.orElse(null) as? MethodCallExpr
        if (p2 != null && p2.scope.orElse(null) === p1 && p2.arguments.isEmpty()) {
            val twoStep = "$oneStep.${p2.nameAsString}()"
            if (Triple(ownerFqn, fieldName, twoStep) in collUnwrappings) {
                return twoStep to p2
            }
            if (Triple(ownerFqn, fieldName, oneStep) in collUnwrappings) {
                return oneStep to p1
            }
            return twoStep to p2
        }
        return oneStep to p1
    }

    /**
     * Backports `@Mixin(Target.class)` when `Target` was `public` in Minecraft/Fabric 26.2
     * but is package-private in Minecraft/Fabric 26.1.2 (e.g., `net.minecraft.world.inventory.ArmorSlot`),
     * rewriting it to `@Mixin(targets = "...")` and pruning the now-inaccessible import when no other
     * Java type/expression references to `Target` exist in the compilation unit.
     */
    private fun retargetNonPublicMixinTargets(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
        potentiallyOrphanedImports: MutableSet<String>,
    ): Boolean {
        if (sdk.sourceClassIndex.isEmpty() || sdk.targetClassIndex.isEmpty()) return false
        var changed = false
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")

        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixinAnn = td.annotations.firstOrNull { ann ->
                ann.nameAsString == "Mixin" || ann.nameAsString == "org.spongepowered.asm.mixin.Mixin"
            } ?: continue
            val valueExpr: Expression = when (mixinAnn) {
                is SingleMemberAnnotationExpr -> mixinAnn.memberValue
                is NormalAnnotationExpr -> mixinAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value ?: continue
                else -> continue
            }
            val classExprs: List<ClassExpr> = when (valueExpr) {
                is ClassExpr -> listOf(valueExpr)
                is ArrayInitializerExpr -> valueExpr.values.filterIsInstance<ClassExpr>()
                else -> continue
            }
            if (classExprs.isEmpty()) continue

            val nonPublicTargets = mutableListOf<Pair<ClassExpr, String>>()
            val publicTargets = mutableListOf<ClassExpr>()
            for (ce in classExprs) {
                val fqn = resolver.resolveTypeFqn(ce.type)?.replace('$', '.')
                if (fqn == null || SDK_PREFIXES.none { fqn.startsWith(it) }) {
                    publicTargets.add(ce)
                    continue
                }
                val targetPkg = fqn.substringBeforeLast('.', "")
                if (targetPkg == cuPkg) {
                    publicTargets.add(ce)
                    continue
                }
                val srcAcc = sdk.declaredMembersInSource(fqn)?.classAccess
                val dstAcc = sdk.declaredMembersInTarget(fqn)?.classAccess
                if (srcAcc != null && (srcAcc and 0x0001) != 0 && dstAcc != null && (dstAcc and 0x0001) == 0) {
                    nonPublicTargets.add(ce to fqn)
                } else {
                    publicTargets.add(ce)
                }
            }
            if (nonPublicTargets.isEmpty()) continue

            val line = mixinAnn.begin.map { it.line }.orElse(1)
            val classExprTypes = nonPublicTargets.map { it.first.type }
            var hasOtherRef = false
            for ((_, fqn) in nonPublicTargets) {
                val otherTypeUse = cu.findAll(ClassOrInterfaceType::class.java).any { t ->
                    classExprTypes.none { it === t } && resolver.resolveTypeFqn(t)?.replace('$', '.') == fqn
                }
                val otherFieldScope = cu.findAll(FieldAccessExpr::class.java).any { fa ->
                    resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') == fqn
                }
                val otherCallScope = cu.findAll(MethodCallExpr::class.java).any { mc ->
                    mc.scope.isPresent && resolver.resolveStaticTypeExpr(mc.scope.get())?.replace('$', '.') == fqn
                }
                val otherMethodRefScope = cu.findAll(MethodReferenceExpr::class.java).any { mr ->
                    resolver.resolveStaticTypeExpr(mr.scope)?.replace('$', '.') == fqn
                }
                val otherStaticImport = cu.imports.any { imp ->
                    imp.isStatic && (imp.nameAsString == fqn || imp.nameAsString.startsWith("$fqn."))
                }
                if (otherTypeUse || otherFieldScope || otherCallScope || otherMethodRefScope || otherStaticImport) {
                    exec.match(RULE_MIXIN_NON_PUBLIC_TARGET, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] Target SDK class '$fqn' is package-private in Minecraft 26.1.2 SDK and is referenced outside @Mixin."
                    )
                    hasOtherRef = true
                }
            }
            if (hasOtherRef) continue

            val before = mixinAnn.toString()
            val match = exec.match(RULE_MIXIN_NON_PUBLIC_TARGET, file, line)
            val newTargetStrings = nonPublicTargets.map { (_, fqn) ->
                Fabric262To2612SdkContext.toJvmInternalName(fqn).replace('/', '.')
            }
            val existingTargets = mutableListOf<Expression>()
            val extraPairs = NodeList<com.github.javaparser.ast.expr.MemberValuePair>()
            if (mixinAnn is NormalAnnotationExpr) {
                for (pair in mixinAnn.pairs) {
                    when (pair.nameAsString) {
                        "value" -> {}
                        "targets" -> when (val tv = pair.value) {
                            is ArrayInitializerExpr -> existingTargets.addAll(tv.values.map { it.clone() })
                            else -> existingTargets.add(tv.clone())
                        }
                        else -> extraPairs.add(pair.clone())
                    }
                }
            }
            for (s in newTargetStrings) {
                existingTargets.add(StringLiteralExpr(s))
            }
            val pairs = NodeList<com.github.javaparser.ast.expr.MemberValuePair>()
            if (publicTargets.isNotEmpty()) {
                val vExpr: Expression = if (publicTargets.size == 1) {
                    publicTargets[0].clone()
                } else {
                    ArrayInitializerExpr(NodeList(publicTargets.map { it.clone() }))
                }
                pairs.add(com.github.javaparser.ast.expr.MemberValuePair("value", vExpr))
            }
            val tExpr: Expression = if (existingTargets.size == 1) {
                existingTargets[0]
            } else {
                ArrayInitializerExpr(NodeList(existingTargets))
            }
            pairs.add(com.github.javaparser.ast.expr.MemberValuePair("targets", tExpr))
            pairs.addAll(extraPairs)

            val replacement = NormalAnnotationExpr(mixinAnn.name.clone(), pairs)
            mixinAnn.replace(replacement)
            for ((_, fqn) in nonPublicTargets) {
                potentiallyOrphanedImports.add(fqn)
            }
            changes.add(
                Change(
                    file,
                    line,
                    "Convert @Mixin target(s) package-private in 26.1.2 to @Mixin(targets = ...)",
                    before,
                    replacement.toString(),
                    Confidence.HIGH,
                    RULE_MIXIN_NON_PUBLIC_TARGET,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    private fun retargetHudMixinsToGui(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        guiTargetMembers: Fabric262To2612SdkContext.ClassMembers,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val targets = resolver.resolveExactMixinTargets(td) ?: continue
            if (targets != setOf("net.minecraft.client.gui.Hud")) continue

            val referencedMethods = linkedSetOf<String>()
            val referencedFields = linkedSetOf<String>()

            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                for (ann in md.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    if (isOptionalMixinAnnotation(ann)) continue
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

            val missing = mutableListOf<String>()
            for (m in referencedMethods) {
                if (m !in guiTargetMembers.methods && !sdk.hasMethodInTargetHierarchy("net/minecraft/client/gui/Gui", m)) {
                    missing.add("method:$m")
                }
            }
            for (f in referencedFields) {
                if (f !in guiTargetMembers.fields && !sdk.hasFieldInTargetHierarchy("net/minecraft/client/gui/Gui", f)) {
                    missing.add("field:$f")
                }
            }

            val line = td.begin.map { it.line }.orElse(1)
            if (missing.isNotEmpty()) {
                exec.match(RULE_MIXIN_HUD_TO_GUI, file, line).refuse(
                    "[MISSING_TARGET_SDK] @Mixin(Hud.class) references 26.2-only member(s) absent from net.minecraft.client.gui.Gui in 26.1.2 SDK: ${missing.joinToString(", ")}"
                )
                continue
            }

            val mixinAnn = td.annotations.firstOrNull {
                it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin"
            } ?: continue
            val targetFqn = "net.minecraft.client.gui.Gui"
            val useSimple = resolver.isSimpleNameSafeAt(mixinAnn, "Gui", targetFqn, willImportTarget = true, allowVarCollision = true)
            val newType = if (useSimple) {
                ensureImport(cu, targetFqn)
                ClassOrInterfaceType(null, "Gui")
            } else {
                resolver.buildQualifiedType(targetFqn)
            }
            val replaced = replaceMixinClassExpr(mixinAnn, resolver, "net.minecraft.client.gui.Hud", newType)
            if (replaced) {
                val match = exec.match(RULE_MIXIN_HUD_TO_GUI, file, line)
                changes.add(
                    Change(
                        file,
                        line,
                        "Retarget @Mixin(Hud.class) to @Mixin(Gui.class) (all target members verified on Gui in 26.1.2 SDK)",
                        "@Mixin(Hud.class)",
                        "@Mixin(Gui.class)",
                        Confidence.HIGH,
                        RULE_MIXIN_HUD_TO_GUI,
                    )
                )
                match.accept()
                changed = true
            }
        }
        return changed
    }

    private fun replaceMixinClassExpr(
        ann: AnnotationExpr,
        resolver: Fabric262To2612AstResolver,
        oldTargetFqn: String,
        newType: ClassOrInterfaceType,
    ): Boolean {
        var didReplace = false
        for (ce in ann.findAll(ClassExpr::class.java).toList()) {
            if (resolver.resolveTypeFqn(ce.type)?.replace('$', '.') == oldTargetFqn) {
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

    /**
     * Reverse SDK-backed Mixin `@Inject` signature verifier & migrator.
     *
     * When a 26.2 `@Inject` handler captures trailing parameters that did NOT exist in 26.1.2:
     * - If 26.1.2 target uniquely has a strict prefix parameter list with identical return type
     *   AND every trimmed trailing parameter is provably UNUSED in the handler body, removes
     *   those trailing parameters (and updates explicit JVM descriptors).
     * - If any trimmed trailing parameter IS USED in the handler body, or target changed
     *   incompatibly / ambiguously, fails closed with `[NON_LOSSLESS_FEATURE]` / `[AMBIGUOUS_TARGET]`.
     */
    private fun migrateInjectTrimmedParams(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        classRenames: Map<String, String>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val targets = resolver.resolveExactMixinTargets(td) ?: continue
            if (targets.size != 1) continue
            val rawTarget = targets.single().replace('$', '.')
            val dstTarget = classRenames[rawTarget] ?: rawTarget
            val srcMembers = sdk.declaredMembersInSource(rawTarget)
                ?: if (rawTarget == "net.minecraft.client.gui.Gui") sdk.declaredMembersInSource("net.minecraft.client.gui.Hud") else null
            val dstMembers = sdk.declaredMembersInTarget(dstTarget) ?: continue
            if (srcMembers == null) continue

            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                val injectAnn = md.annotations.firstOrNull {
                    it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                } as? NormalAnnotationExpr ?: continue
                if (isOptionalMixinAnnotation(injectAnn)) continue

                val localsExpr = injectAnn.pairs.firstOrNull { it.nameAsString == "locals" }?.value
                if (localsExpr != null && !localsExpr.toString().endsWith("NO_CAPTURE")) continue

                val methodPair = injectAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                val methodLits = when (val mv = methodPair.value) {
                    is StringLiteralExpr -> listOf(mv)
                    is ArrayInitializerExpr -> mv.values.filterIsInstance<StringLiteralExpr>()
                    else -> emptyList()
                }
                if (methodLits.size != 1) continue
                val methodLit = methodLits.single()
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
                    .mapNotNull { Fabric262To2612SdkContext.parseMethodDescriptor(it) }
                val dstParsed = dstMembers.methodDescriptors[methodName].orEmpty()
                    .mapNotNull { Fabric262To2612SdkContext.parseMethodDescriptor(it) }

                val srcMatches = if (explicitDesc != null) {
                    srcParsed.filter { it.raw == explicitDesc && it.paramTypes == handlerParamFqns }
                } else {
                    srcParsed.filter { it.paramTypes == handlerParamFqns }
                }
                if (srcMatches.isEmpty()) continue

                val alreadyCompatible = dstParsed.any { dst ->
                    dst.paramTypes == expectedDstParamFqns &&
                        srcMatches.any { src -> (classRenames[src.returnType] ?: src.returnType) == dst.returnType }
                }
                if (alreadyCompatible) continue

                val prefixes = dstParsed.filter { dst ->
                    srcMatches.any { src ->
                        val mappedRet = classRenames[src.returnType] ?: src.returnType
                        dst.returnType == mappedRet &&
                            dst.paramTypes.size < expectedDstParamFqns.size &&
                            expectedDstParamFqns.subList(0, dst.paramTypes.size) == dst.paramTypes
                    }
                }

                val line = md.begin.map { it.line }.orElse(1)
                when {
                    prefixes.isEmpty() -> {
                        exec.match(RULE_MIXIN_INJECT_TRIMMED_PARAMS, file, line).refuse(
                            "[NON_LOSSLESS_FEATURE] @Inject target $dstTarget.$methodName(${handlerParamFqns.joinToString(", ")}) changed incompatibly in 26.1.2 SDK."
                        )
                    }
                    prefixes.size > 1 -> {
                        exec.match(RULE_MIXIN_INJECT_TRIMMED_PARAMS, file, line).refuse(
                            "[AMBIGUOUS_TARGET] @Inject target $dstTarget.$methodName has ${prefixes.size} prefix-shortened overloads in 26.1.2 SDK."
                        )
                    }
                    else -> {
                        val targetSig = prefixes.single()
                        val keepCount = targetSig.paramTypes.size
                        val droppedParams = (keepCount until ciIdx).map { md.parameters[it] }
                        val body = md.body.orElse(null)
                        val usedDropped = if (body == null) {
                            droppedParams.map { it.nameAsString }
                        } else {
                            val usedNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                            droppedParams.map { it.nameAsString }.filter { it in usedNames }
                        }
                        if (usedDropped.isNotEmpty()) {
                            exec.match(RULE_MIXIN_INJECT_TRIMMED_PARAMS, file, line).refuse(
                                "[NON_LOSSLESS_FEATURE] @Inject handler uses 26.2-only trailing parameter(s) ${usedDropped.joinToString(", ")} absent from 26.1.2 $dstTarget.$methodName."
                            )
                            continue
                        }
                        val before = md.declarationAsString
                        val match = exec.match(RULE_MIXIN_INJECT_TRIMMED_PARAMS, file, line)
                        val newParams = NodeList<Parameter>()
                        for (i in 0 until keepCount) newParams.add(md.parameters[i])
                        for (i in ciIdx until md.parameters.size) newParams.add(md.parameters[i])
                        md.setParameters(newParams)
                        if (explicitDesc != null) {
                            val prefix = rawSpec.substringBefore('(')
                            methodLit.setString("$prefix${targetSig.raw}")
                        }
                        changes.add(
                            Change(
                                file,
                                line,
                                "Trim ${droppedParams.size} unused 26.2 trailing parameter(s) from @Inject $dstTarget.$methodName matching 26.1.2 SDK descriptor",
                                before,
                                md.declarationAsString,
                                Confidence.HIGH,
                                RULE_MIXIN_INJECT_TRIMMED_PARAMS,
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

    /**
     * Generic paired-SDK bytecode verifier for Mixin targets (`@Inject`, `@Redirect`, `@Modify*`,
     * `@Overwrite`, `@Shadow`, `@Accessor`, `@Invoker`, and `@At(INVOKE / FIELD)`).
     */
    private fun verifyAndMigrateMixinTargets(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        classRenames: Map<String, String>,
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

        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val targets = resolver.resolveExactMixinTargets(td) ?: continue
            if (targets.size != 1) continue
            val rawTarget = targets.single().replace('$', '.')
            val dstTarget = classRenames[rawTarget] ?: rawTarget
            val srcMembers = sdk.declaredMembersInSource(rawTarget)
                ?: if (rawTarget == "net.minecraft.client.gui.Gui") sdk.declaredMembersInSource("net.minecraft.client.gui.Hud") else null
            val dstMembers = sdk.declaredMembersInTarget(dstTarget)
            if (srcMembers == null || dstMembers == null) continue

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
                            "[MISSING_TARGET_SDK] @Shadow field '$fName' on $dstTarget does not exist in Minecraft 26.1.2 SDK."
                        )
                    }
                }
            }

            // 2. Verify Mixin methods, @Accessor/@Invoker, explicit descriptors, and @At(INVOKE/FIELD) points
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                for (ann in md.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    val annLine = ann.begin.map { it.line }.orElse(md.begin.map { it.line }.orElse(1))
                    if (isOptionalMixinAnnotation(ann)) continue

                    if (annSimple == "Accessor") {
                        val explicitField = extractSingleStringAttr(ann, "value")
                        if (explicitField != null &&
                            explicitField in srcMembers.fields &&
                            !sdk.hasFieldInTargetHierarchy(dstTarget, explicitField)
                        ) {
                            refuseOnce(
                                annLine,
                                "accessor:$explicitField",
                                "[MISSING_TARGET_SDK] @Accessor field '$explicitField' on $dstTarget does not exist in Minecraft 26.1.2 SDK."
                            )
                        }
                        continue
                    }

                    val targetMethodSpecs: List<Pair<StringLiteralExpr?, String>> = when {
                        annSimple in MIXIN_METHOD_ANNOTATIONS -> extractMixinMethodLiterals(ann)
                        annSimple == "Overwrite" || annSimple == "Shadow" -> listOf(null to md.nameAsString)
                        annSimple == "Invoker" -> extractSingleStringAttr(ann, "value")?.let { listOf(null to it) } ?: emptyList()
                        else -> emptyList()
                    }
                    if (targetMethodSpecs.isEmpty()) continue

                    for ((litExpr, rawSpec) in targetMethodSpecs) {
                        if ('*' in rawSpec) continue
                        val methodName = normalizeMixinMethodName(rawSpec)
                        if (methodName.isEmpty()) continue
                        val explicitDesc = rawSpec.indexOf('(').let { if (it >= 0) rawSpec.substring(it) else null }

                        val srcDescs = srcMembers.methodDescriptors[methodName].orEmpty()
                        if (srcDescs.isEmpty()) continue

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
                                classRenames = classRenames,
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
                                        "Rename Mixin @$annSimple target method $dstTarget.$methodName -> $newMethodName verified in 26.1.2 SDK",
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
                                    "[MISSING_TARGET_SDK] Mixin @$annSimple target method '$rawSpec' on $dstTarget does not exist in Minecraft 26.1.2 SDK."
                                )
                                continue
                            }
                        }

                        var activeDstDesc: String? = explicitDesc
                        if (explicitDesc != null && explicitDesc in srcDescs) {
                            val mappedDesc = remapJvmDescriptor(explicitDesc, classRenames)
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
                                            "Update Mixin @$annSimple explicit descriptor for $dstTarget.$activeMethodName matching 26.1.2 SDK",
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
                                        "[MISSING_TARGET_SDK] Mixin @$annSimple target descriptor '$rawSpec' on $dstTarget does not exist in Minecraft 26.1.2 SDK."
                                    )
                                    continue
                                } else {
                                    activeDstDesc = mappedDesc
                                }
                            }
                        }

                        if (annSimple !in MIXIN_METHOD_ANNOTATIONS) continue

                        val srcKeys = if (explicitDesc != null) listOf("$methodName$explicitDesc") else srcDescs.map { "$methodName$it" }
                        val dstKeys = if (activeDstDesc != null) listOf("$activeMethodName$activeDstDesc") else dstDescs.map { "$activeMethodName$it" }
                        if (srcKeys.isEmpty() || dstKeys.isEmpty()) continue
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

                            val mappedOwner = remapInternalOwner(owner, classRenames, dstTarget)
                            val mappedMember = if (!isField) remapMethodName(owner, member, desc, methodRenames) else member
                            val mappedDesc = desc?.let { remapJvmDescriptor(it, classRenames) }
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
                                        "Update @At($atValue) target matching 26.1.2 SDK class/method/descriptor",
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
                                    "[MISSING_TARGET_SDK] Mixin @$annSimple target $dstTarget.$activeMethodName does not contain @At(value=\"$atValue\", target=\"$rawAtTarget\") in Minecraft 26.1.2 SDK bytecode."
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

    private fun extractMixinMethodLiterals(ann: AnnotationExpr): List<Pair<StringLiteralExpr?, String>> {
        val expr: Expression? = when (ann) {
            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "method" }?.value
            else -> null
        }
        return when (expr) {
            is StringLiteralExpr -> listOf(expr to expr.value)
            is ArrayInitializerExpr -> expr.values.filterIsInstance<StringLiteralExpr>().map { it to it.value }
            else -> emptyList()
        }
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

    private fun remapInternalOwner(
        ownerInternal: String,
        classRenames: Map<String, String>,
        dstMixinTarget: String,
    ): String {
        if (ownerInternal == "net/minecraft/client/gui/Hud" && dstMixinTarget == "net.minecraft.client.gui.Gui") {
            return "net/minecraft/client/gui/Gui"
        }
        val dotFqn = ownerInternal.replace('/', '.').replace('$', '.')
        val renamed = classRenames[dotFqn] ?: return ownerInternal
        return Fabric262To2612SdkContext.toJvmInternalName(renamed)
    }

    private fun findVerifiedRenamedMixinMethod(
        rawTarget: String,
        dstTarget: String,
        oldMethodName: String,
        srcDescs: List<String>,
        explicitDesc: String?,
        dstMembers: Fabric262To2612SdkContext.ClassMembers,
        classRenames: Map<String, String>,
        methodRenames: Map<Triple<String, String, Int>, String>,
    ): Pair<String, String?>? {
        val relevantSrcDescs = if (explicitDesc != null) {
            if (explicitDesc in srcDescs) listOf(explicitDesc) else return null
        } else {
            srcDescs
        }
        val mappedNames = linkedSetOf<String>()
        for (sd in relevantSrcDescs) {
            val arity = Fabric262To2612SdkContext.parseMethodDescriptor(sd)?.paramTypes?.size ?: return null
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
            val expectedDstDesc = remapJvmDescriptor(sd, classRenames)
            if (expectedDstDesc !in dstDescs) return null
        }
        val newExplicit = explicitDesc?.let { remapJvmDescriptor(it, classRenames) }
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
            val arity = Fabric262To2612SdkContext.parseMethodDescriptor(desc)?.paramTypes?.size ?: return memberName
            return methodRenames[Triple(ownerDot, memberName, arity)] ?: memberName
        }
        val matches = methodRenames.entries
            .filter { (k, _) -> k.first == ownerDot && k.second == memberName }
            .map { it.value }
            .toSet()
        return if (matches.size == 1) matches.single() else memberName
    }

    private fun remapJvmDescriptor(desc: String, classRenames: Map<String, String>): String {
        val sb = StringBuilder(desc.length)
        var i = 0
        while (i < desc.length) {
            if (desc[i] == 'L') {
                val semi = desc.indexOf(';', i + 1)
                if (semi > i + 1) {
                    val internal = desc.substring(i + 1, semi)
                    val dotFqn = internal.replace('/', '.').replace('$', '.')
                    val renamed = classRenames[dotFqn]
                    sb.append('L')
                    sb.append(if (renamed != null) Fabric262To2612SdkContext.toJvmInternalName(renamed) else internal)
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

    private fun unwrapDelegateChain(expr: Expression, delegatePath: String): Expression? {
        val segments = delegatePath.split('.')
        var cur: Expression = expr
        for (i in segments.lastIndex downTo 0) {
            val fa = cur as? FieldAccessExpr ?: return null
            if (fa.nameAsString != segments[i]) return null
            cur = fa.scope
        }
        return cur
    }

    private fun applyHudHideToOptions(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isNotEmpty()) continue
            val mName = mc.nameAsString
            if (mName != "isHidden" && mName != "toggle") continue
            val scopeExpr = mc.scope.orElse(null) ?: continue
            val rootExpr = unwrapDelegateChain(scopeExpr, "gui.hud") ?: continue
            val rootFqn = resolver.resolveExprType(rootExpr)?.replace('$', '.') ?: continue
            if (rootFqn != "net.minecraft.client.Minecraft") continue

            val line = mc.begin.map { it.line }.orElse(1)
            val before = mc.toString()

            if (mName == "isHidden") {
                val match = exec.match(RULE_HUD_HIDE_TO_OPTIONS, file, line)
                val rep = FieldAccessExpr(FieldAccessExpr(rootExpr.clone(), "options"), "hideGui")
                mc.replace(rep)
                changes.add(
                    Change(
                        file,
                        line,
                        "Backport Minecraft.gui.hud.isHidden() to Minecraft.options.hideGui",
                        before,
                        rep.toString(),
                        Confidence.HIGH,
                        RULE_HUD_HIDE_TO_OPTIONS,
                    )
                )
                match.accept()
                changed = true
            } else if (mName == "toggle") {
                if (mc.parentNode.orElse(null) !is ExpressionStmt) {
                    exec.match(RULE_HUD_HIDE_TO_OPTIONS, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] Minecraft.gui.hud.toggle() can only be backported in statement position."
                    )
                    continue
                }
                if (!isSideEffectFreeExpr(rootExpr)) {
                    exec.match(RULE_HUD_HIDE_TO_OPTIONS, file, line).refuse(
                        "[EVALUATION_ORDER_UNSAFE] Minecraft.gui.hud.toggle() receiver '$rootExpr' may have side effects and cannot be evaluated twice."
                    )
                    continue
                }
                val match = exec.match(RULE_HUD_HIDE_TO_OPTIONS, file, line)
                val targetField = FieldAccessExpr(FieldAccessExpr(rootExpr.clone(), "options"), "hideGui")
                val negated = UnaryExpr(
                    FieldAccessExpr(FieldAccessExpr(rootExpr.clone(), "options"), "hideGui"),
                    UnaryExpr.Operator.LOGICAL_COMPLEMENT,
                )
                val rep = AssignExpr(targetField, negated, AssignExpr.Operator.ASSIGN)
                mc.replace(rep)
                changes.add(
                    Change(
                        file,
                        line,
                        "Backport Minecraft.gui.hud.toggle() on side-effect-free receiver to options.hideGui = !options.hideGui",
                        before,
                        rep.toString(),
                        Confidence.HIGH,
                        RULE_HUD_HIDE_TO_OPTIONS,
                    )
                )
                match.accept()
                changed = true
            }
        }
        return changed
    }

    private fun applyMemberUnwrappings(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        unwrappings: List<Fabric262To2612RuleTables.MemberUnwrapping>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        val methodUnwrappings = unwrappings.filter { it.oldKind == "method" }
        val fieldUnwrappings = unwrappings.filter { it.oldKind == "field-any" }

        // 1. Method unwrappings (e.g. mc.gui.setScreen(s) -> mc.setScreen(s), mc.gui.screen() -> mc.screen, gui.hud.getChat() -> gui.getChat())
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeExpr = mc.scope.orElse(null) ?: continue
            val mName = mc.nameAsString
            val arity = mc.arguments.size
            for (rule in methodUnwrappings) {
                if (rule.oldMember != mName || rule.arity != arity) continue
                val rootExpr = unwrapDelegateChain(scopeExpr, rule.delegatePath) ?: continue
                val rootFqn = resolver.resolveExprType(rootExpr)?.replace('$', '.') ?: continue
                if (rootFqn != rule.rootOwnerFqn) continue

                val line = mc.begin.map { it.line }.orElse(1)
                val before = mc.toString()
                val match = exec.match(RULE_MEMBER_UNWRAPPINGS, file, line)

                if (rule.newKind == "field") {
                    val rep = FieldAccessExpr(rootExpr.clone(), rule.newMember)
                    mc.replace(rep)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Unwrap ${rule.rootOwnerFqn.substringAfterLast('.')}.${rule.delegatePath}.${rule.oldMember}() -> ${rule.newMember}",
                            before,
                            rep.toString(),
                            Confidence.HIGH,
                            RULE_MEMBER_UNWRAPPINGS,
                        )
                    )
                } else {
                    mc.setScope(rootExpr.clone())
                    mc.setName(rule.newMember)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Unwrap ${rule.rootOwnerFqn.substringAfterLast('.')}.${rule.delegatePath}.${rule.oldMember}(...) -> ${rule.newMember}(...)",
                            before,
                            mc.toString(),
                            Confidence.HIGH,
                            RULE_MEMBER_UNWRAPPINGS,
                        )
                    )
                }
                match.accept()
                changed = true
                break
            }
        }

        // 2. Field unwrappings (e.g. gui.hud.vignetteBrightness -> gui.vignetteBrightness)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val fName = fa.nameAsString
            for (rule in fieldUnwrappings) {
                if (rule.oldMember != fName) continue
                val rootExpr = unwrapDelegateChain(fa.scope, rule.delegatePath) ?: continue
                val rootFqn = resolver.resolveExprType(rootExpr)?.replace('$', '.') ?: continue
                if (rootFqn != rule.rootOwnerFqn) continue

                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                val match = exec.match(RULE_MEMBER_UNWRAPPINGS, file, line)
                fa.setScope(rootExpr.clone())
                fa.setName(rule.newMember)
                changes.add(
                    Change(
                        file,
                        line,
                        "Unwrap ${rule.rootOwnerFqn.substringAfterLast('.')}.${rule.delegatePath}.${rule.oldMember} -> ${rule.newMember}",
                        before,
                        fa.toString(),
                        Confidence.HIGH,
                        RULE_MEMBER_UNWRAPPINGS,
                    )
                )
                match.accept()
                changed = true
                break
            }
        }

        return changed
    }

    private fun applyMethodRenamesAndLightCoords(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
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

            // LightCoordsUtil.getLightCoords(...) -> LevelRenderer.getLightCoords(...)
            if (scopeExpr != null && mc.nameAsString == "getLightCoords" && (mc.arguments.size == 2 || mc.arguments.size == 4)) {
                val staticOwner = resolver.resolveStaticTypeExpr(scopeExpr)?.replace('$', '.')
                if (staticOwner == "net.minecraft.util.LightCoordsUtil") {
                    val before = mc.toString()
                    val match = exec.match(RULE_LIGHT_COORDS_RELOCATION, file, line)
                    val newScope = buildStaticOwnerScope(cu, resolver, mc, "net.minecraft.client.renderer.LevelRenderer")
                    mc.setScope(newScope)
                    changes.add(
                        Change(
                            file,
                            line,
                            "Relocate static LightCoordsUtil.getLightCoords(...) back to LevelRenderer.getLightCoords(...)",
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
            val receiverFqn: String?
            var shadowedInEnclosing = false
            if (scopeExpr != null) {
                receiverFqn = resolver.resolveExprType(scopeExpr)?.replace('$', '.')
            } else {
                val encl = resolver.findEnclosingTypeAndFqn(mc)
                receiverFqn = encl?.second?.replace('$', '.')
                if (encl != null) {
                    shadowedInEnclosing = encl.first.members.filterIsInstance<MethodDeclaration>()
                        .any { it.nameAsString == mc.nameAsString && it.parameters.size == mc.arguments.size }
                }
            }
            if (receiverFqn == null || shadowedInEnclosing) continue

            val matched = candidates.firstOrNull { (ownerFqn, _) ->
                receiverFqn == ownerFqn || resolver.isSubtypeOrEqual(receiverFqn, setOf(ownerFqn))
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
                    "Rename ${matchedOwner.substringAfterLast('.')}.$oldName -> $newName",
                    before,
                    mc.toString(),
                    Confidence.HIGH,
                    RULE_METHOD_RENAMES,
                )
            )
            match.accept()
            changed = true
        }
        // Also rename @Override method declarations on subclasses of renamed SDK owners
        for (md in cu.findAll(MethodDeclaration::class.java).toList()) {
            val candidates = renamesByNameArity[md.nameAsString to md.parameters.size] ?: continue
            val encl = md.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: continue
            val superFqns = (encl.extendedTypes + encl.implementedTypes)
                .mapNotNull { resolver.resolveTypeFqn(it)?.replace('$', '.') }
            val hit = candidates.firstOrNull { (owner, _) ->
                superFqns.any { s -> resolver.isSubtypeOrEqual(s, setOf(owner)) }
            } ?: continue
            val line = md.begin.map { it.line }.orElse(1)
            val before = md.declarationAsString
            val oldName = md.nameAsString
            val match = exec.match(RULE_METHOD_RENAMES, file, line)
            md.setName(hit.second)
            changes.add(
                Change(
                    file,
                    line,
                    "Rename 26.2 override ${hit.first}.$oldName -> ${hit.second}",
                    before,
                    md.declarationAsString,
                    Confidence.HIGH,
                    RULE_METHOD_RENAMES,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    /**
     * Backports Minecraft 26.2 `Font.GlyphVisitor.acceptRenderable(TextRenderable)` overrides
     * (which in 26.2 are the shared target delegated to by default `acceptGlyph(TextRenderable.Styled)`
     * and `acceptEffect(TextRenderable)`) to Minecraft 26.1.2 by removing `@Override` on
     * `acceptRenderable` and generating `@Override` delegating `acceptGlyph` / `acceptEffect`
     * methods when not already overridden.
     */
    private fun applyGlyphVisitorAcceptRenderable(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        val gvFqn = "net.minecraft.client.gui.Font.GlyphVisitor"
        val gvInternal = "net/minecraft/client/gui/Font\$GlyphVisitor"
        val trFqn = "net.minecraft.client.gui.font.TextRenderable"
        val styledFqn = "net.minecraft.client.gui.font.TextRenderable.Styled"
        val acceptRenderableDesc = "(Lnet/minecraft/client/gui/font/TextRenderable;)V"
        val acceptGlyphDesc = "(Lnet/minecraft/client/gui/font/TextRenderable\$Styled;)V"
        val acceptEffectDesc = "(Lnet/minecraft/client/gui/font/TextRenderable;)V"
        val delegateInvoke = "L$gvInternal;acceptRenderable$acceptRenderableDesc"

        fun processMembers(anchor: Node, members: NodeList<com.github.javaparser.ast.body.BodyDeclaration<*>>) {
            fun matchesSingleParamVoid(m: MethodDeclaration, expectedParamFqn: String): Boolean =
                !m.isStatic &&
                    m.type.isVoidType &&
                    m.parameters.size == 1 &&
                    resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.') == expectedParamFqn

            val md = members.filterIsInstance<MethodDeclaration>().firstOrNull { m ->
                m.nameAsString == "acceptRenderable" && matchesSingleParamVoid(m, trFqn)
            } ?: return
            val hasOverride = md.annotations.any { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
            val hasGlyph = members.filterIsInstance<MethodDeclaration>().any { m ->
                m.nameAsString == "acceptGlyph" && matchesSingleParamVoid(m, styledFqn)
            }
            val hasEffect = members.filterIsInstance<MethodDeclaration>().any { m ->
                m.nameAsString == "acceptEffect" && matchesSingleParamVoid(m, trFqn)
            }
            if (!hasOverride && hasGlyph && hasEffect) return

            val line = md.begin.map { it.line }.orElse(1)
            val srcGv = if (sdk.sourceClassIndex.isNotEmpty()) sdk.declaredMembersInSource(gvInternal) else null
            val srcOk = srcGv != null &&
                acceptRenderableDesc in srcGv.methodDescriptors["acceptRenderable"].orEmpty() &&
                delegateInvoke in srcGv.methodInvokes["acceptGlyph$acceptGlyphDesc"].orEmpty() &&
                delegateInvoke in srcGv.methodInvokes["acceptEffect$acceptEffectDesc"].orEmpty()
            if (!srcOk) {
                exec.match(RULE_GLYPH_VISITOR_ACCEPT_RENDERABLE, file, line).refuse(
                    "[MISSING_SOURCE_SDK] Source 26.2 SDK does not prove Font.GlyphVisitor acceptGlyph/acceptEffect delegation to acceptRenderable."
                )
                return
            }
            val dstGv = if (sdk.targetClassIndex.isNotEmpty()) sdk.declaredMembersInTarget(gvInternal) else null
            if (dstGv != null && acceptRenderableDesc in dstGv.methodDescriptors["acceptRenderable"].orEmpty()) {
                return
            }
            val dstOk = dstGv != null &&
                acceptGlyphDesc in dstGv.methodDescriptors["acceptGlyph"].orEmpty() &&
                acceptEffectDesc in dstGv.methodDescriptors["acceptEffect"].orEmpty()
            if (!dstOk) {
                exec.match(RULE_GLYPH_VISITOR_ACCEPT_RENDERABLE, file, line).refuse(
                    "[MISSING_TARGET_SDK] Target 26.1.2 SDK Font.GlyphVisitor does not declare acceptGlyph(TextRenderable.Styled) and acceptEffect(TextRenderable)."
                )
                return
            }
            val callsSuper = md.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "acceptRenderable" && it.scope.map { s -> s is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
            }
            if (callsSuper) {
                exec.match(RULE_GLYPH_VISITOR_ACCEPT_RENDERABLE, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] Font.GlyphVisitor.acceptRenderable calls super.acceptRenderable, which does not exist in Minecraft 26.1.2."
                )
                return
            }

            val before = md.declarationAsString
            val match = exec.match(RULE_GLYPH_VISITOR_ACCEPT_RENDERABLE, file, line)
            md.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }

            fun typeNode(fqn: String): ClassOrInterfaceType {
                val simple = fqn.substringAfterLast('.')
                return if (fqn == trFqn && resolver.isSimpleNameSafeAt(anchor, simple, trFqn, willImportTarget = true)) {
                    ensureImport(cu, trFqn)
                    ClassOrInterfaceType(null, simple)
                } else if (fqn == styledFqn && resolver.isSimpleNameSafeAt(anchor, "TextRenderable", trFqn, willImportTarget = true)) {
                    ensureImport(cu, trFqn)
                    ClassOrInterfaceType(ClassOrInterfaceType(null, "TextRenderable"), "Styled")
                } else {
                    resolver.buildQualifiedType(fqn)
                }
            }

            if (!hasGlyph) {
                val gMethod = MethodDeclaration()
                gMethod.addMarkerAnnotation("Override")
                gMethod.addModifier(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                gMethod.setType(com.github.javaparser.ast.type.VoidType())
                gMethod.setName("acceptGlyph")
                gMethod.addParameter(Parameter(typeNode(styledFqn), "glyph"))
                gMethod.setBody(
                    com.github.javaparser.ast.stmt.BlockStmt(
                        NodeList(
                            ExpressionStmt(
                                MethodCallExpr(
                                    ThisExpr(),
                                    "acceptRenderable",
                                    NodeList(CastExpr(typeNode(trFqn), NameExpr("glyph"))),
                                )
                            )
                        )
                    )
                )
                members.add(gMethod)
            }
            if (!hasEffect) {
                val eMethod = MethodDeclaration()
                eMethod.addMarkerAnnotation("Override")
                eMethod.addModifier(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                eMethod.setType(com.github.javaparser.ast.type.VoidType())
                eMethod.setName("acceptEffect")
                eMethod.addParameter(Parameter(typeNode(trFqn), "effect"))
                eMethod.setBody(
                    com.github.javaparser.ast.stmt.BlockStmt(
                        NodeList(
                            ExpressionStmt(
                                MethodCallExpr(
                                    ThisExpr(),
                                    "acceptRenderable",
                                    NodeList(CastExpr(typeNode(trFqn), NameExpr("effect"))),
                                )
                            )
                        )
                    )
                )
                members.add(eMethod)
            }
            changes.add(
                Change(
                    file,
                    line,
                    "Backport 26.2 Font.GlyphVisitor.acceptRenderable override to 26.1.2 acceptGlyph/acceptEffect delegates",
                    before,
                    "acceptGlyph + acceptEffect -> acceptRenderable",
                    Confidence.HIGH,
                    RULE_GLYPH_VISITOR_ACCEPT_RENDERABLE,
                )
            )
            match.accept()
            changed = true
        }

        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val body = oce.anonymousClassBody.orElse(null) ?: continue
            val createdFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
            if (resolver.isSubtypeOrEqual(createdFqn, setOf(gvFqn))) {
                processMembers(oce, body)
            }
        }
        for (cid in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).toList()) {
            val superFqns = (cid.extendedTypes + cid.implementedTypes)
                .mapNotNull { resolver.resolveTypeFqn(it)?.replace('$', '.') }
            if (superFqns.any { resolver.isSubtypeOrEqual(it, setOf(gvFqn)) }) {
                processMembers(cid, cid.members)
            }
        }
        return changed
    }

    private fun applyEntitySpawnRequestUnwrap(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeExpr = mc.scope.orElse(null) ?: continue
            val staticOwner = resolver.resolveStaticTypeExpr(scopeExpr)?.replace('$', '.') ?: continue
            if (staticOwner != "net.minecraft.world.entity.EntityType") continue
            val isTargetCall = (mc.nameAsString == "create" && mc.arguments.size == 3) ||
                (mc.nameAsString == "loadEntityRecursive" && mc.arguments.size == 4)
            if (!isTargetCall) continue

            val reqArg = mc.getArgument(2)
            val oc = reqArg as? ObjectCreationExpr ?: continue
            val ocFqn = resolver.resolveTypeFqn(oc.type)?.replace('$', '.') ?: continue
            if (ocFqn != "net.minecraft.world.entity.EntitySpawnRequest" || oc.arguments.size != 2) continue

            val line = mc.begin.map { it.line }.orElse(1)
            val ignoreChecks = oc.getArgument(1)
            if (ignoreChecks !is BooleanLiteralExpr || ignoreChecks.value) {
                exec.match(RULE_ENTITY_SPAWN_REQUEST_UNWRAP, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] EntitySpawnRequest with ignoreChecks='$ignoreChecks' cannot be losslessly backported to 26.1.2 EntitySpawnReason."
                )
                continue
            }

            val before = mc.toString()
            val match = exec.match(RULE_ENTITY_SPAWN_REQUEST_UNWRAP, file, line)
            mc.setArgument(2, oc.getArgument(0).clone())
            changes.add(
                Change(
                    file,
                    line,
                    "Unwrap new EntitySpawnRequest(reason, false) to EntitySpawnReason for EntityType.${mc.nameAsString}",
                    before,
                    mc.toString(),
                    Confidence.HIGH,
                    RULE_ENTITY_SPAWN_REQUEST_UNWRAP,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    private fun applyBlendFunctionUnwrap(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (oc in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val ocFqn = resolver.resolveTypeFqn(oc.type)?.replace('$', '.') ?: continue
            if (ocFqn != "com.mojang.blaze3d.pipeline.BlendFunction") continue
            val argCount = oc.arguments.size
            if (argCount != 2 && argCount != 4) continue

            val extracted = mutableListOf<Pair<Boolean, String>>() // isSource -> constName
            var allBlendFactorLiterals = true
            var anyBlendFactor = false
            for (i in 0 until argCount) {
                val isSource = (i % 2 == 0)
                val constName = extractBlendFactorConst(oc.getArgument(i), resolver)
                if (constName == null) {
                    allBlendFactorLiterals = false
                } else {
                    anyBlendFactor = true
                    extracted.add(isSource to constName)
                }
            }
            if (!anyBlendFactor || !allBlendFactorLiterals) continue

            val line = oc.begin.map { it.line }.orElse(1)
            val invalidDest = extracted.firstOrNull { (isSrc, c) -> !isSrc && c !in VALID_DEST_FACTORS }
            if (invalidDest != null) {
                exec.match(RULE_BLEND_FUNCTION_UNWRAP, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] BlendFactor.${invalidDest.second} is invalid for 26.1.2 DestFactor slot in BlendFunction constructor."
                )
                continue
            }
            val invalidSrc = extracted.firstOrNull { (isSrc, c) -> isSrc && c !in VALID_SOURCE_FACTORS }
            if (invalidSrc != null) {
                exec.match(RULE_BLEND_FUNCTION_UNWRAP, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] Unknown BlendFactor constant ${invalidSrc.second}."
                )
                continue
            }

            val before = oc.toString()
            val match = exec.match(RULE_BLEND_FUNCTION_UNWRAP, file, line)
            for (i in 0 until argCount) {
                val (isSrc, cName) = extracted[i]
                val targetOwner = if (isSrc) "com.mojang.blaze3d.platform.SourceFactor" else "com.mojang.blaze3d.platform.DestFactor"
                val ownerScope = buildStaticOwnerScope(cu, resolver, oc, targetOwner)
                oc.setArgument(i, FieldAccessExpr(ownerScope, cName))
            }
            changes.add(
                Change(
                    file,
                    line,
                    "Disambiguate BlendFunction(BlendFactor...) constructor back to SourceFactor/DestFactor",
                    before,
                    oc.toString(),
                    Confidence.HIGH,
                    RULE_BLEND_FUNCTION_UNWRAP,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    private fun projectDependsOnFabricObjectBuilder(info: Fabric262To2612ProjectLayout.ProjectInfo): Boolean {
        val gradle = info.buildGradleText.orEmpty()
        if (gradle.contains("net.fabricmc.fabric-api:fabric-api") ||
            gradle.contains("fabric-object-builder-api-v1")
        ) {
            return true
        }
        val fmj = info.fabricModJson?.takeIf { it.isRegularFile() } ?: return false
        val rootObj = runCatching { Json.parseToJsonElement(sdk.inputs(info.root).readText(fmj)).jsonObject }.getOrNull() ?: return false
        val deps = rootObj["depends"] as? JsonObject ?: return false
        return "fabric-api" in deps || "fabric" in deps || "fabric-object-builder-api-v1" in deps
    }

    private fun applyBlockEntityTypeCtor(
        file: Path,
        cu: CompilationUnit,
        info: Fabric262To2612ProjectLayout.ProjectInfo,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (oc in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oc.anonymousClassBody.isPresent) continue
            val ocFqn = resolver.resolveTypeFqn(oc.type)?.replace('$', '.') ?: continue
            if (ocFqn != "net.minecraft.world.level.block.entity.BlockEntityType") continue
            val line = oc.begin.map { it.line }.orElse(1)
            if (oc.arguments.size != 2) {
                exec.match(RULE_BLOCK_ENTITY_TYPE_CTOR, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] BlockEntityType constructor is private in Minecraft 26.1.2 (unexpected arity ${oc.arguments.size})."
                )
                continue
            }
            val factoryArg = oc.getArgument(0)
            if (factoryArg !is LambdaExpr && factoryArg !is MethodReferenceExpr) {
                exec.match(RULE_BLOCK_ENTITY_TYPE_CTOR, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] new BlockEntityType(factory, blocks) is private in Minecraft 26.1.2 and requires a lambda/method-reference factory to backport via FabricBlockEntityTypeBuilder."
                )
                continue
            }
            if (!projectDependsOnFabricObjectBuilder(info)) {
                exec.match(RULE_BLOCK_ENTITY_TYPE_CTOR, file, line).refuse(
                    "[UNSUPPORTED_LOADER_API] Backporting new BlockEntityType(...) via FabricBlockEntityTypeBuilder requires a declared 'fabric-api' or 'fabric-object-builder-api-v1' dependency in build.gradle or fabric.mod.json depends."
                )
                continue
            }
            if (sdk.targetClassIndex.isNotEmpty()) {
                val builderMembers = sdk.declaredMembersInTarget(
                    "net/fabricmc/fabric/api/object/builder/v1/block/entity/FabricBlockEntityTypeBuilder"
                )
                val requiredMethods = setOf("create", "addBlocks", "build")
                if (builderMembers == null || !requiredMethods.all { it in builderMembers.methods }) {
                    exec.match(RULE_BLOCK_ENTITY_TYPE_CTOR, file, line).refuse(
                        "[MISSING_TARGET_SDK] Target 26.1.2 SDK does not provide FabricBlockEntityTypeBuilder with required methods (create, addBlocks, build) for backporting new BlockEntityType(...)."
                    )
                    continue
                }
            }
            val blocksArg = oc.getArgument(1)
            val before = oc.toString()
            val match = exec.match(RULE_BLOCK_ENTITY_TYPE_CTOR, file, line)
            val builderScope = buildStaticOwnerScope(
                cu,
                resolver,
                oc,
                "net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder",
            )
            val createCall = MethodCallExpr(builderScope, "create", NodeList(factoryArg.clone()))
            val explicitTypeArgs = oc.type.typeArguments.orElse(null)?.takeIf { it.isNotEmpty() }
            if (explicitTypeArgs != null) {
                createCall.setTypeArguments(NodeList(explicitTypeArgs.map { it.clone() }))
            }
            val addBlocksCall = MethodCallExpr(createCall, "addBlocks", NodeList(blocksArg.clone()))
            val buildCall = MethodCallExpr(addBlocksCall, "build")
            oc.replace(buildCall)
            changes.add(
                Change(
                    file,
                    line,
                    "Backport public 26.2 new BlockEntityType<>(factory, blocks) to FabricBlockEntityTypeBuilder.create(factory).addBlocks(blocks).build()",
                    before,
                    buildCall.toString(),
                    Confidence.HIGH,
                    RULE_BLOCK_ENTITY_TYPE_CTOR,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    /**
     * Backports Minecraft 26.2 `TagsProvider.tag(TagKey<T>)` (returning key-based `TagAppender<T>`)
     * to Fabric 26.1.2 `FabricTagsProvider.builder(TagKey<T>)` (returning key-based `TagAppender<ResourceKey<T>, T>`)
     * on proven `FabricTagsProvider` subtypes.
     *
     * Refuses 2-arg `tag(TagKey, boolean)` and non-`FabricTagsProvider` `TagsProvider.tag(TagKey)` fail-closed.
     */
    private fun applyTagsProviderTagToBuilder(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "tag") continue
            val arity = mc.arguments.size
            if (arity != 1 && arity != 2) continue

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
                        .any { it.nameAsString == "tag" && it.parameters.size == arity }
                }
            }
            if (shadowedLocally || receiverFqn == null) continue

            val isFabricTags = resolver.isSubtypeOrEqual(
                receiverFqn,
                setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider"),
            )
            val isVanillaTags = isFabricTags || resolver.isSubtypeOrEqual(
                receiverFqn,
                setOf("net.minecraft.data.tags.TagsProvider"),
            )
            if (!isVanillaTags) continue

            val line = mc.begin.map { it.line }.orElse(1)
            if (arity == 2) {
                exec.match(RULE_TAGS_PROVIDER_TAG_TO_BUILDER, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] TagsProvider.tag(TagKey, boolean) has no 26.1.2 equivalent."
                )
                continue
            }
            if (!isFabricTags) {
                exec.match(RULE_TAGS_PROVIDER_TAG_TO_BUILDER, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] Vanilla TagsProvider.tag(TagKey) does not exist in Minecraft 26.1.2 outside FabricTagsProvider subtypes."
                )
                continue
            }
            val problem = tagBuilderProblem(mc, receiverFqn, resolver, direct = false)
            if (problem != null) {
                exec.match(RULE_TAGS_PROVIDER_TAG_TO_BUILDER, file, line).refuse(problem)
                continue
            }

            val before = mc.toString()
            val match = exec.match(RULE_TAGS_PROVIDER_TAG_TO_BUILDER, file, line)
            mc.setName("builder")
            changes.add(
                Change(
                    file,
                    line,
                    "Backport 26.2 TagsProvider.tag(TagKey) to 26.1.2 FabricTagsProvider.builder(TagKey)",
                    before,
                    mc.toString(),
                    Confidence.HIGH,
                    RULE_TAGS_PROVIDER_TAG_TO_BUILDER,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    /**
     * Backports Minecraft 26.2 `BlockBehaviour.Properties.emissiveRendering(Predicate<BlockState>)`
     * to Minecraft 26.1.2 `BlockBehaviour.Properties.emissiveRendering(BlockBehaviour.StatePredicate)`
     * (`(state, level, pos) -> ...`) for inline 1-arg lambdas.
     *
     * Bytecode-verifies the 26.1.2 `StatePredicate` overload when target SDK is present and
     * fails closed on non-lambda / ambiguous expressions.
     */
    private fun applyEmissiveRenderingPredicate(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        val targetStatePredDesc =
            "(Lnet/minecraft/world/level/block/state/BlockBehaviour\$StatePredicate;)Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;"

        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "emissiveRendering" || mc.arguments.size != 1) continue
            val scopeExpr = mc.scope.orElse(null) ?: continue
            val scopeFqn = resolver.resolveExprType(scopeExpr)?.replace('$', '.') ?: continue
            if (scopeFqn != "net.minecraft.world.level.block.state.BlockBehaviour.Properties") continue

            val line = mc.begin.map { it.line }.orElse(1)
            val arg = mc.getArgument(0)
            if (arg is LambdaExpr && arg.parameters.size == 3) continue

            if (sdk.targetClassIndex.isNotEmpty()) {
                val propsMembers = sdk.declaredMembersInTarget(
                    "net/minecraft/world/level/block/state/BlockBehaviour\$Properties"
                )
                val descs = propsMembers?.methodDescriptors?.get("emissiveRendering").orEmpty()
                if (targetStatePredDesc !in descs) {
                    exec.match(RULE_EMISSIVE_RENDERING_PREDICATE, file, line).refuse(
                        "[MISSING_TARGET_SDK] Target 26.1.2 SDK does not provide BlockBehaviour.Properties.emissiveRendering(StatePredicate)."
                    )
                    continue
                }
            }

            if (arg !is LambdaExpr || arg.parameters.size != 1) {
                exec.match(RULE_EMISSIVE_RENDERING_PREDICATE, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] BlockBehaviour.Properties.emissiveRendering($arg) changed from 26.2 Predicate<BlockState> to 26.1.2 3-arg StatePredicate and requires an inline 1-arg lambda for lossless backporting."
                )
                continue
            }

            val origParam = arg.parameters[0]
            val usedNames = arg.findAll(SimpleName::class.java).map { it.identifier }.toMutableSet()
            fun freshName(base: String): String {
                var cand = base
                var suffix = 1
                while (cand in usedNames || resolver.findDeclaredVariableType(arg, cand) != null) {
                    cand = "$base${suffix++}"
                }
                usedNames.add(cand)
                return cand
            }
            val levelName = freshName("mpLevel")
            val posName = freshName("mpPos")

            val newParams: NodeList<Parameter> = if (origParam.type.isUnknownType) {
                NodeList(
                    origParam.clone(),
                    Parameter(UnknownType(), levelName),
                    Parameter(UnknownType(), posName),
                )
            } else {
                val pFqn = resolver.resolveTypeFqn(origParam.type)?.replace('$', '.')
                if (pFqn != "net.minecraft.world.level.block.state.BlockState") {
                    exec.match(RULE_EMISSIVE_RENDERING_PREDICATE, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] BlockBehaviour.Properties.emissiveRendering lambda parameter type '${origParam.type}' is not proven to be BlockState."
                    )
                    continue
                }
                val getterType = if (resolver.isSimpleNameSafeAt(arg, "BlockGetter", "net.minecraft.world.level.BlockGetter", willImportTarget = true)) {
                    ensureImport(cu, "net.minecraft.world.level.BlockGetter")
                    ClassOrInterfaceType(null, "BlockGetter")
                } else {
                    resolver.buildQualifiedType("net.minecraft.world.level.BlockGetter")
                }
                val posType = if (resolver.isSimpleNameSafeAt(arg, "BlockPos", "net.minecraft.core.BlockPos", willImportTarget = true)) {
                    ensureImport(cu, "net.minecraft.core.BlockPos")
                    ClassOrInterfaceType(null, "BlockPos")
                } else {
                    resolver.buildQualifiedType("net.minecraft.core.BlockPos")
                }
                NodeList(
                    origParam.clone(),
                    Parameter(getterType, levelName),
                    Parameter(posType, posName),
                )
            }

            val before = arg.toString()
            val match = exec.match(RULE_EMISSIVE_RENDERING_PREDICATE, file, line)
            val expanded = LambdaExpr(newParams, arg.body.clone(), true)
            mc.setArgument(0, expanded)
            changes.add(
                Change(
                    file,
                    line,
                    "Expand 26.2 1-arg emissiveRendering(Predicate<BlockState>) lambda to 26.1.2 3-arg StatePredicate",
                    before,
                    expanded.toString(),
                    Confidence.HIGH,
                    RULE_EMISSIVE_RENDERING_PREDICATE,
                )
            )
            match.accept()
            changed = true
        }
        return changed
    }

    /**
     * Backports Minecraft 26.2 `CollisionContext` overloads (`Entity.collideBoundingBox(CollisionContext, ...)`
     * and `CollisionGetter.getBlockCollisionsFromContext(CollisionContext, AABB)`) to their Minecraft 26.1.2
     * `@Nullable Entity` counterparts (`Entity.collideBoundingBox(@Nullable Entity, ...)` and
     * `CollisionGetter.getBlockCollisions(@Nullable Entity, AABB)`), strictly verified against target 26.1.2 bytecode.
     *
     * Rewrites ONLY provably lossless `CollisionContext.empty()` -> `(Entity) null` and 1-arg
     * `CollisionContext.of(entity)` -> `entity`; fails closed (`[NON_LOSSLESS_FEATURE]`) on any other
     * `CollisionContext` expression (e.g., `of(entity, true)`, `emptyWithFluidCollisions()`, variables).
     */
    private fun applyCollisionContextOverload(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        val ccFqn = "net.minecraft.world.phys.shapes.CollisionContext"
        val entityFqn = "net.minecraft.world.entity.Entity"
        val cgFqn = "net.minecraft.world.level.CollisionGetter"
        val targetCollideDesc =
            "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/Level;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;"
        val targetBlockCollisionsDesc =
            "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/lang/Iterable;"

        fun unwrap(expr: Expression): Expression {
            var cur = expr
            while (cur is EnclosedExpr) cur = cur.inner
            return cur
        }

        fun isCollisionContextStaticCall(expr: MethodCallExpr): Boolean {
            val sc = expr.scope.orElse(null)
            return if (sc != null) {
                resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == ccFqn
            } else {
                resolver.staticImportOwnerFor(expr.nameAsString)?.replace('$', '.') == ccFqn
            }
        }

        fun isCollisionContextExpr(expr: Expression): Boolean {
            val inner = unwrap(expr)
            if (inner is MethodCallExpr && isCollisionContextStaticCall(inner)) return true
            return resolver.resolveExprType(inner)?.replace('$', '.') == ccFqn
        }

        fun tryConvertCollisionContextArg(arg: Expression, anchor: Node): Pair<Expression, String>? {
            val inner = unwrap(arg)
            if (inner !is MethodCallExpr || !isCollisionContextStaticCall(inner)) return null
            if (inner.nameAsString == "empty" && inner.arguments.isEmpty()) {
                val entityType = if (resolver.isSimpleNameSafeAt(anchor, "Entity", entityFqn, willImportTarget = true)) {
                    ensureImport(cu, entityFqn)
                    ClassOrInterfaceType(null, "Entity")
                } else {
                    resolver.buildQualifiedType(entityFqn)
                }
                return CastExpr(entityType, NullLiteralExpr()) to "CollisionContext.empty() -> ($entityType) null"
            }
            if (inner.nameAsString == "of" && inner.arguments.size == 1) {
                val entArg = inner.getArgument(0)
                if (isCollisionContextExpr(entArg)) return null
                val entFqn = resolver.resolveExprType(entArg)?.replace('$', '.')
                if (entFqn != null && entFqn != "null" && !resolver.isSubtypeOrEqual(entFqn, setOf(entityFqn))) {
                    return null
                }
                return entArg.clone() to "CollisionContext.of($entArg) -> $entArg"
            }
            return null
        }

        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            // Case 1: Entity.collideBoundingBox(CollisionContext, Vec3, AABB, Level, List<VoxelShape>)
            if (mc.nameAsString == "collideBoundingBox" && mc.arguments.size == 5) {
                val sc = mc.scope.orElse(null)
                val isEntityStatic = if (sc != null) {
                    resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == entityFqn
                } else {
                    val encl = resolver.findEnclosingTypeAndFqn(mc)
                    val shadowed = encl?.first?.members?.filterIsInstance<MethodDeclaration>()
                        ?.any { it.nameAsString == "collideBoundingBox" && it.parameters.size == 5 } == true
                    !shadowed && (
                        resolver.staticImportOwnerFor("collideBoundingBox")?.replace('$', '.') == entityFqn ||
                            (encl != null && resolver.isSubtypeOrEqual(encl.second.replace('$', '.'), setOf(entityFqn)))
                        )
                }
                if (!isEntityStatic) continue
                val arg0 = mc.getArgument(0)
                if (!isCollisionContextExpr(arg0)) continue

                val line = mc.begin.map { it.line }.orElse(1)
                if (sdk.targetClassIndex.isNotEmpty()) {
                    val entityMembers = sdk.declaredMembersInTarget("net/minecraft/world/entity/Entity")
                    val descs = entityMembers?.methodDescriptors?.get("collideBoundingBox").orEmpty()
                    if (targetCollideDesc !in descs) {
                        exec.match(RULE_COLLISION_CONTEXT_OVERLOAD, file, line).refuse(
                            "[MISSING_TARGET_SDK] Target 26.1.2 SDK does not provide Entity.collideBoundingBox(@Nullable Entity, Vec3, AABB, Level, List)."
                        )
                        continue
                    }
                }
                val conv = tryConvertCollisionContextArg(arg0, mc)
                if (conv == null) {
                    exec.match(RULE_COLLISION_CONTEXT_OVERLOAD, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] Entity.collideBoundingBox(CollisionContext, ...) with '$arg0' cannot be losslessly backported to 26.1.2 Entity.collideBoundingBox(@Nullable Entity, ...); only CollisionContext.empty() and 1-arg CollisionContext.of(Entity) have lossless equivalents."
                    )
                    continue
                }
                val before = mc.toString()
                val match = exec.match(RULE_COLLISION_CONTEXT_OVERLOAD, file, line)
                mc.setArgument(0, conv.first)
                changes.add(
                    Change(
                        file,
                        line,
                        "Backport 26.2 Entity.collideBoundingBox(CollisionContext, ...) to 26.1.2 Entity overload (${conv.second})",
                        before,
                        mc.toString(),
                        Confidence.HIGH,
                        RULE_COLLISION_CONTEXT_OVERLOAD,
                    )
                )
                match.accept()
                changed = true
                continue
            }

            // Case 2: CollisionGetter.getBlockCollisionsFromContext(CollisionContext, AABB) -> getBlockCollisions(@Nullable Entity, AABB)
            if (mc.nameAsString == "getBlockCollisionsFromContext" && mc.arguments.size == 2) {
                val sc = mc.scope.orElse(null)
                val recvFqn: String?
                var shadowed = false
                if (sc != null) {
                    recvFqn = resolver.resolveExprType(sc)?.replace('$', '.')
                } else {
                    val encl = resolver.findEnclosingTypeAndFqn(mc)
                    recvFqn = encl?.second?.replace('$', '.')
                    if (encl != null) {
                        shadowed = encl.first.members.filterIsInstance<MethodDeclaration>()
                            .any { it.nameAsString == "getBlockCollisionsFromContext" && it.parameters.size == 2 }
                    }
                }
                if (shadowed || recvFqn == null || !resolver.isSubtypeOrEqual(recvFqn, setOf(cgFqn))) continue

                val line = mc.begin.map { it.line }.orElse(1)
                if (sdk.targetClassIndex.isNotEmpty()) {
                    val cgMembers = sdk.declaredMembersInTarget("net/minecraft/world/level/CollisionGetter")
                    val descs = cgMembers?.methodDescriptors?.get("getBlockCollisions").orEmpty()
                    if (targetBlockCollisionsDesc !in descs) {
                        exec.match(RULE_COLLISION_CONTEXT_OVERLOAD, file, line).refuse(
                            "[MISSING_TARGET_SDK] Target 26.1.2 SDK does not provide CollisionGetter.getBlockCollisions(@Nullable Entity, AABB)."
                        )
                        continue
                    }
                }
                val arg0 = mc.getArgument(0)
                val conv = tryConvertCollisionContextArg(arg0, mc)
                if (conv == null) {
                    exec.match(RULE_COLLISION_CONTEXT_OVERLOAD, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] CollisionGetter.getBlockCollisionsFromContext(CollisionContext, AABB) with '$arg0' cannot be losslessly backported to 26.1.2 getBlockCollisions(@Nullable Entity, AABB); only CollisionContext.empty() and 1-arg CollisionContext.of(Entity) have lossless equivalents."
                    )
                    continue
                }
                val before = mc.toString()
                val match = exec.match(RULE_COLLISION_CONTEXT_OVERLOAD, file, line)
                mc.setName("getBlockCollisions")
                mc.setArgument(0, conv.first)
                changes.add(
                    Change(
                        file,
                        line,
                        "Backport 26.2 CollisionGetter.getBlockCollisionsFromContext to 26.1.2 getBlockCollisions (${conv.second})",
                        before,
                        mc.toString(),
                        Confidence.HIGH,
                        RULE_COLLISION_CONTEXT_OVERLOAD,
                    )
                )
                match.accept()
                changed = true
            }
        }
        return changed
    }

    /**
     * Backports Minecraft 26.2's 16 named `TextColor` static constants (`TextColor.BLACK` .. `TextColor.WHITE`)
     * to Minecraft 26.1.2 `TextColor.fromLegacyFormat(ChatFormatting.<COLOR>)`, strictly verified against
     * target 26.1.2 bytecode and honoring lexical shadowing.
     */
    private fun applyTextColorConstants(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        val textColorFqn = "net.minecraft.network.chat.TextColor"
        val chatFormattingFqn = "net.minecraft.ChatFormatting"
        val targetFromLegacyDesc = "(Lnet/minecraft/ChatFormatting;)Lnet/minecraft/network/chat/TextColor;"

        fun verifyTargetBytecode(colorName: String, line: Int): Boolean {
            if (sdk.targetClassIndex.isEmpty()) return true
            val tcMembers = sdk.declaredMembersInTarget("net/minecraft/network/chat/TextColor")
            val cfMembers = sdk.declaredMembersInTarget("net/minecraft/ChatFormatting")
            val hasMethod = targetFromLegacyDesc in tcMembers?.methodDescriptors?.get("fromLegacyFormat").orEmpty()
            val hasField = cfMembers != null && colorName in cfMembers.fields
            if (!hasMethod || !hasField) {
                exec.match(RULE_TEXT_COLOR_CONSTANTS, file, line).refuse(
                    "[MISSING_TARGET_SDK] Target 26.1.2 SDK does not provide TextColor.fromLegacyFormat(ChatFormatting.$colorName)."
                )
                return false
            }
            return true
        }

        // 1. FieldAccessExpr: TextColor.WHITE -> TextColor.fromLegacyFormat(ChatFormatting.WHITE)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val fieldName = fa.nameAsString
            if (fieldName !in TEXT_COLOR_LEGACY_CONSTANTS) continue
            val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            if (ownerFqn != textColorFqn) continue
            val line = fa.begin.map { it.line }.orElse(1)
            if (!verifyTargetBytecode(fieldName, line)) continue

            val before = fa.toString()
            val match = exec.match(RULE_TEXT_COLOR_CONSTANTS, file, line)
            val cfScope = buildStaticOwnerScope(cu, resolver, fa, chatFormattingFqn)
            val replacement = MethodCallExpr(
                fa.scope.clone(),
                "fromLegacyFormat",
                NodeList(FieldAccessExpr(cfScope, fieldName)),
            )
            fa.replace(replacement)
            changes.add(
                Change(
                    file,
                    line,
                    "Backport 26.2 TextColor.$fieldName to 26.1.2 TextColor.fromLegacyFormat(ChatFormatting.$fieldName)",
                    before,
                    replacement.toString(),
                    Confidence.HIGH,
                    RULE_TEXT_COLOR_CONSTANTS,
                )
            )
            match.accept()
            changed = true
        }

        // 2. Static-imported NameExpr: import static net.minecraft.network.chat.TextColor.WHITE; -> TextColor.fromLegacyFormat(ChatFormatting.WHITE)
        val staticImportedColors = mutableSetOf<String>()
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            val name = ne.nameAsString
            if (name !in TEXT_COLOR_LEGACY_CONSTANTS) continue
            if (resolver.findDeclaredVariableType(ne, name) != null) continue
            if (resolver.resolveStaticTypeExpr(ne) != null) continue
            val isStaticFromTc = resolver.staticImportOwnerFor(name) == textColorFqn ||
                (textColorFqn in resolver.staticWildcardImportedOwners() && resolver.staticImportOwnerFor(name) == null)
            if (!isStaticFromTc) continue
            val line = ne.begin.map { it.line }.orElse(1)
            if (!verifyTargetBytecode(name, line)) continue

            val before = ne.toString()
            val match = exec.match(RULE_TEXT_COLOR_CONSTANTS, file, line)
            val tcScope = buildStaticOwnerScope(cu, resolver, ne, textColorFqn)
            val cfScope = buildStaticOwnerScope(cu, resolver, ne, chatFormattingFqn)
            val replacement = MethodCallExpr(
                tcScope,
                "fromLegacyFormat",
                NodeList(FieldAccessExpr(cfScope, name)),
            )
            ne.replace(replacement)
            staticImportedColors.add(name)
            changes.add(
                Change(
                    file,
                    line,
                    "Backport static-imported 26.2 TextColor.$name to 26.1.2 TextColor.fromLegacyFormat(ChatFormatting.$name)",
                    before,
                    replacement.toString(),
                    Confidence.HIGH,
                    RULE_TEXT_COLOR_CONSTANTS,
                )
            )
            match.accept()
            changed = true
        }

        // Prune explicit static imports for migrated TextColor.<COLOR> constants
        if (staticImportedColors.isNotEmpty()) {
            for (imp in cu.imports.toList()) {
                if (imp.isStatic && !imp.isAsterisk) {
                    val full = imp.nameAsString
                    val owner = full.substringBeforeLast('.', "")
                    val member = full.substringAfterLast('.')
                    if (owner == textColorFqn && member in staticImportedColors) {
                        imp.remove()
                    }
                }
            }
        }
        return changed
    }

    private fun extractBlendFactorConst(expr: Expression, resolver: Fabric262To2612AstResolver): String? {
        if (expr is FieldAccessExpr) {
            val owner = resolver.resolveStaticTypeExpr(expr.scope)?.replace('$', '.')
            if (owner == "com.mojang.blaze3d.platform.BlendFactor") return expr.nameAsString
        } else if (expr is NameExpr) {
            if (resolver.findDeclaredVariableType(expr, expr.nameAsString) == null) {
                val stOwner = resolver.staticImportOwnerFor(expr.nameAsString)
                if (stOwner == "com.mojang.blaze3d.platform.BlendFactor") return expr.nameAsString
                if ("com.mojang.blaze3d.platform.BlendFactor" in resolver.staticWildcardImportedOwners() &&
                    expr.nameAsString in VALID_SOURCE_FACTORS
                ) {
                    return expr.nameAsString
                }
            }
        }
        return null
    }

    private fun applyStaticFieldRelocations(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        staticRelocs: Map<Pair<String, String>, Fabric262To2612RuleTables.StaticFieldTarget>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Set<String> {
        val touchedOldOwners = linkedSetOf<String>()

        // 1. Explicit static imports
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

        // 2. Qualified / simple static FieldAccessExpr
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

        // 3. Wildcard static imports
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

    private fun applyCollectionFieldUnwrappings(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        collUnwrappings: Map<Triple<String, String, String>, Fabric262To2612RuleTables.CollectionFieldUnwrapping>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Set<String> {
        val touchedOldOwners = linkedSetOf<String>()

        // 1. Qualified static FieldAccessExpr roots: Blocks.WOOL.red(), Blocks.COPPER_BLOCK.weathering().exposed(), BlockItemTags.OAK_LOGS.block()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            val fieldName = fa.nameAsString
            val chainPair = detectCollectionAccessorChain(fa, ownerFqn, fieldName, collUnwrappings) ?: continue
            val (chain, outerCall) = chainPair
            val target = collUnwrappings[Triple(ownerFqn, fieldName, chain)] ?: continue
            val line = outerCall.begin.map { it.line }.orElse(1)
            val before = outerCall.toString()
            val match = exec.match(RULE_COLLECTION_FIELD_UNWRAPPINGS, file, line)
            val newScope = buildStaticOwnerScope(cu, resolver, outerCall, target.newOwnerFqn)
            val rep = FieldAccessExpr(newScope, target.newFieldName)
            outerCall.replace(rep)
            changes.add(
                Change(
                    file,
                    line,
                    "Unwrap ${ownerFqn.substringAfterLast('.')}.$fieldName.$chain -> ${target.newOwnerFqn.substringAfterLast('.')}.${target.newFieldName}",
                    before,
                    rep.toString(),
                    Confidence.HIGH,
                    RULE_COLLECTION_FIELD_UNWRAPPINGS,
                )
            )
            match.accept()
            touchedOldOwners.add(ownerFqn)
        }

        // 2. Statically imported collection fields: import static net.minecraft.world.level.block.Blocks.WOOL; -> WOOL.red()
        val staticImportsToRemove = mutableListOf<ImportDeclaration>()
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            if (resolver.findDeclaredVariableType(ne, ne.nameAsString) != null) continue
            val p1 = ne.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (p1.scope.orElse(null) !== ne || p1.arguments.isNotEmpty()) continue
            val p2 = p1.parentNode.orElse(null) as? MethodCallExpr
            val (chain, outerCall) = if (p2 != null && p2.scope.orElse(null) === p1 && p2.arguments.isEmpty()) {
                "${p1.nameAsString}().${p2.nameAsString}()" to p2
            } else {
                "${p1.nameAsString}()" to p1
            }
            val ownerFqn = resolver.staticImportOwnerFor(ne.nameAsString)
                ?: resolver.staticWildcardImportedOwners().firstOrNull { Triple(it, ne.nameAsString, chain) in collUnwrappings }
                ?: continue
            val target = collUnwrappings[Triple(ownerFqn, ne.nameAsString, chain)] ?: continue
            val line = outerCall.begin.map { it.line }.orElse(1)
            val before = outerCall.toString()
            val match = exec.match(RULE_COLLECTION_FIELD_UNWRAPPINGS, file, line)
            val newScope = buildStaticOwnerScope(cu, resolver, outerCall, target.newOwnerFqn)
            val rep = FieldAccessExpr(newScope, target.newFieldName)
            outerCall.replace(rep)
            changes.add(
                Change(
                    file,
                    line,
                    "Unwrap statically imported $before -> ${rep}",
                    before,
                    rep.toString(),
                    Confidence.HIGH,
                    RULE_COLLECTION_FIELD_UNWRAPPINGS,
                )
            )
            match.accept()
            touchedOldOwners.add(ownerFqn)
            cu.imports.firstOrNull { it.isStatic && !it.isAsterisk && it.nameAsString == "$ownerFqn.${ne.nameAsString}" }
                ?.let { staticImportsToRemove.add(it) }
        }
        for (imp in staticImportsToRemove.distinct()) {
            imp.remove()
        }

        return touchedOldOwners
    }

    private fun applyClassRenames(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        renameMap: Map<String, String>,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        val importedTargets = linkedSetOf<String>()

        for (imp in cu.imports) {
            if (imp.isStatic || imp.isAsterisk) continue
            renameMap[imp.nameAsString]?.let { importedTargets.add(it) }
        }

        val astHits = resolver.rewriteTypeReferences(renameMap, importedTargets) { oldFqn, newFqn, line ->
            val match = exec.match(RULE_CLASS_RENAMES, file, line)
            changes.add(
                Change(
                    file,
                    line,
                    "Backport type reference $oldFqn -> $newFqn",
                    oldFqn,
                    newFqn,
                    Confidence.HIGH,
                    RULE_CLASS_RENAMES,
                )
            )
            match.accept()
        }
        if (astHits > 0) changed = true

        for (imp in cu.imports.toList()) {
            val line = imp.begin.map { it.line }.orElse(1)
            if (imp.isStatic && !imp.isAsterisk) {
                val owner = imp.nameAsString.substringBeforeLast('.', "")
                val member = imp.nameAsString.substringAfterLast('.')
                val mappedOwner = renameMap[owner] ?: continue
                val newFull = "$mappedOwner.$member"
                val match = exec.match(RULE_CLASS_RENAMES, file, line)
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
                        RULE_CLASS_RENAMES,
                    )
                )
                match.accept()
                changed = true
                continue
            }
            if (imp.isStatic && imp.isAsterisk) {
                val mappedOwner = renameMap[imp.nameAsString] ?: continue
                val match = exec.match(RULE_CLASS_RENAMES, file, line)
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
                        RULE_CLASS_RENAMES,
                    )
                )
                match.accept()
                changed = true
                continue
            }
            if (!imp.isStatic && !imp.isAsterisk) {
                val oldFqn = imp.nameAsString
                val newFqn = renameMap[oldFqn] ?: continue
                val match = exec.match(RULE_CLASS_RENAMES, file, line)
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
                }
                changes.add(
                    Change(
                        file,
                        line,
                        "Update import $oldFqn -> $newFqn",
                        "import $oldFqn;",
                        "import $newFqn;",
                        Confidence.HIGH,
                        RULE_CLASS_RENAMES,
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
        resolver: Fabric262To2612AstResolver,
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
            if (imp.isStatic) {
                val owner = if (imp.isAsterisk) imp.nameAsString else imp.nameAsString.substringBeforeLast('.', "")
                if (owner !in candidateFqns) continue
                if (!imp.isAsterisk) {
                    val member = imp.nameAsString.substringAfterLast('.')
                    val usedAsName = cu.findAll(NameExpr::class.java).any { it.nameAsString == member }
                    val usedAsCall = cu.findAll(MethodCallExpr::class.java).any { it.scope.isEmpty && it.nameAsString == member }
                    if (!usedAsName && !usedAsCall) {
                        imp.remove()
                    }
                }
                continue
            }
            if (imp.isAsterisk) continue
            if (imp.nameAsString !in candidateFqns) continue
            val simple = imp.nameAsString.substringAfterLast('.')
            val usedInType = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple && it.scope.isEmpty }
            val usedInName = cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
            if (!usedInType && !usedInName) {
                imp.remove()
            }
        }
    }

    /**
     * Backports Minecraft 26.2 `*Ids.<FIELD>` (`ResourceKey<...>`) constant accesses
     * (`EntityTypeIds`, `BlockIds`, `ItemIds`, `PotionIds`, `BlockEntityTypeIds`, `FluidIds`)
     * to `ResourceKey.create(Registries.<REG>, Identifier.withDefaultNamespace("<id>"))`.
     *
     * Derives the exact `<id>` string literal directly from source 26.2 `<clinit>` bytecode,
     * proves the target 26.1.2 registry holder declares `<FIELD>` (failing closed on 26.2-only
     * entries like `EntityTypeIds.SULFUR_CUBE`), and preserves `==` reference equality via
     * `ResourceKey.VALUES` interning without triggering premature registry class initialization.
     */
    private fun applyResourceKeyIdsToCreate(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
        potentiallyOrphanedImports: MutableSet<String>,
    ): Boolean {
        var changed = false
        val registriesFqn = "net.minecraft.core.registries.Registries"
        val resourceKeyFqn = "net.minecraft.resources.ResourceKey"
        val identifierFqn = "net.minecraft.resources.Identifier"

        fun rewriteOne(node: Expression, spec: ResourceKeyIdsSpec, fieldName: String) {
            val line = node.begin.map { it.line }.orElse(1)
            val rkDesc = "Lnet/minecraft/resources/ResourceKey;"
            val rkCreateDesc = "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;"
            val idWithDefaultDesc = "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;"

            val srcMembers = sdk.declaredMembersInSource(spec.idsInternal)
            val idStr = srcMembers?.clinitStringFields?.get(fieldName)
            val srcFieldOk = srcMembers != null &&
                (srcMembers.classAccess and 0x0001) != 0 &&
                ((srcMembers.fieldAccess[fieldName] ?: 0) and 0x0009) == 0x0009 &&
                srcMembers.fieldDescriptors[fieldName] == rkDesc
            if (idStr == null || !srcFieldOk) {
                exec.match(RULE_RESOURCE_KEY_IDS_TO_CREATE, file, line).refuse(
                    "[MISSING_SOURCE_SDK] Cannot prove public static ResourceKey field and exact registry ID string for ${spec.idsFqn}.$fieldName from source 26.2 SDK bytecode."
                )
                return
            }
            val targetHolder = sdk.declaredMembersInTarget(spec.targetHolderInternal)
            val targetFieldDesc = targetHolder?.fieldDescriptors?.get(fieldName)
            val targetFieldOk = targetHolder != null &&
                (targetHolder.classAccess and 0x0001) != 0 &&
                ((targetHolder.fieldAccess[fieldName] ?: 0) and 0x0009) == 0x0009 &&
                targetFieldDesc != null &&
                targetFieldDesc.startsWith("L") &&
                targetFieldDesc.endsWith(";") &&
                sdk.isInternalSubtypeOrEqualInTarget(
                    targetFieldDesc.substring(1, targetFieldDesc.length - 1),
                    spec.targetFieldBaseInternal,
                )
            if (!targetFieldOk) {
                exec.match(RULE_RESOURCE_KEY_IDS_TO_CREATE, file, line).refuse(
                    "[MISSING_TARGET_SDK] ${spec.idsFqn}.$fieldName has no matching public static registry entry of expected type in Minecraft 26.1.2 SDK (${spec.targetHolderInternal.replace('/', '.')})."
                )
                return
            }
            val regCls = sdk.declaredMembersInTarget("net/minecraft/core/registries/Registries")
            val regOk = regCls != null &&
                (regCls.classAccess and 0x0001) != 0 &&
                ((regCls.fieldAccess[spec.registriesField] ?: 0) and 0x0009) == 0x0009 &&
                regCls.fieldDescriptors[spec.registriesField] == rkDesc
            val rkCls = sdk.declaredMembersInTarget("net/minecraft/resources/ResourceKey")
            val rkOk = rkCls != null &&
                (rkCls.classAccess and 0x0001) != 0 &&
                rkCreateDesc in rkCls.methodDescriptors["create"].orEmpty() &&
                ((rkCls.methodAccess["create$rkCreateDesc"] ?: 0) and 0x0009) == 0x0009
            val idCls = sdk.declaredMembersInTarget("net/minecraft/resources/Identifier")
            val idOk = idCls != null &&
                (idCls.classAccess and 0x0001) != 0 &&
                idWithDefaultDesc in idCls.methodDescriptors["withDefaultNamespace"].orEmpty() &&
                ((idCls.methodAccess["withDefaultNamespace$idWithDefaultDesc"] ?: 0) and 0x0009) == 0x0009
            if (!regOk || !rkOk || !idOk) {
                exec.match(RULE_RESOURCE_KEY_IDS_TO_CREATE, file, line).refuse(
                    "[MISSING_TARGET_SDK] Target 26.1.2 SDK lacks public static ResourceKey.create(ResourceKey, Identifier) / Registries.${spec.registriesField}:ResourceKey / Identifier.withDefaultNamespace(String)."
                )
                return
            }

            val before = node.toString()
            val match = exec.match(RULE_RESOURCE_KEY_IDS_TO_CREATE, file, line)
            val rkScope = buildStaticOwnerScope(cu, resolver, node, resourceKeyFqn)
            val regScope = buildStaticOwnerScope(cu, resolver, node, registriesFqn)
            val idScope = buildStaticOwnerScope(cu, resolver, node, identifierFqn)
            val replacement = MethodCallExpr(
                rkScope,
                "create",
                NodeList(
                    FieldAccessExpr(regScope, spec.registriesField),
                    MethodCallExpr(idScope, "withDefaultNamespace", NodeList(StringLiteralExpr(idStr))),
                ),
            )
            node.replace(replacement)
            changes.add(
                Change(
                    file,
                    line,
                    "Backport 26.2 ${spec.idsFqn}.$fieldName to 26.1.2 ResourceKey.create",
                    before,
                    replacement.toString(),
                    Confidence.HIGH,
                    RULE_RESOURCE_KEY_IDS_TO_CREATE,
                )
            )
            match.accept()
            potentiallyOrphanedImports.add(spec.idsFqn)
            changed = true
        }

        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            val spec = RESOURCE_KEY_IDS_SPECS[ownerFqn] ?: continue
            rewriteOne(fa, spec, fa.nameAsString)
        }
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            val parent = ne.parentNode.orElse(null)
            if (parent is FieldAccessExpr && parent.scope === ne) continue
            if (parent is MethodCallExpr && parent.scope.orElse(null) === ne) continue
            val ownerFqn = resolver.staticImportOwnerFor(ne.nameAsString)?.replace('$', '.') ?: continue
            val spec = RESOURCE_KEY_IDS_SPECS[ownerFqn] ?: continue
            if (resolver.findDeclaredVariableType(ne, ne.nameAsString) != null) continue
            rewriteOne(ne, spec, ne.nameAsString)
        }
        return changed
    }

    /**
     * Backports Minecraft 26.2 `ExtraCodecs.optionalAlwaysPresentFieldOf(codec, name, defaultValue[, lenient])`
     * to its exact bytecode-identical 26.1.2 DataFixerUpper expression:
     * `Codec.optionalField(name, codec, lenient).xmap(opt -> opt.orElse(defaultValue), Optional::of)`.
     *
     * Refuses fail-closed if argument reordering or lambda capture could alter evaluation order
     * or violate effective finality, or if paired SDK signatures do not match.
     */
    private fun applyExtraCodecsOptionalAlwaysPresent(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        exec: RuleExecution,
        changes: MutableList<Change>,
        potentiallyOrphanedImports: MutableSet<String>,
    ): Boolean {
        var changed = false
        val extraCodecsFqn = "net.minecraft.util.ExtraCodecs"
        val codecFqn = "com.mojang.serialization.Codec"
        val optionalFqn = "java.util.Optional"
        val desc3 = "(Lcom/mojang/serialization/Codec;Ljava/lang/String;Ljava/lang/Object;)Lcom/mojang/serialization/MapCodec;"
        val desc4 = "(Lcom/mojang/serialization/Codec;Ljava/lang/String;Ljava/lang/Object;Z)Lcom/mojang/serialization/MapCodec;"
        val targetOptFieldDesc = "(Ljava/lang/String;Lcom/mojang/serialization/Codec;Z)Lcom/mojang/serialization/MapCodec;"

        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "optionalAlwaysPresentFieldOf") continue
            val arity = mc.arguments.size
            if (arity != 3 && arity != 4) continue

            val sc = mc.scope.orElse(null)
            val isExtraCodecsStatic = if (sc != null) {
                resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == extraCodecsFqn
            } else {
                val encl = resolver.findEnclosingTypeAndFqn(mc)
                val shadowed = encl?.first?.members?.filterIsInstance<MethodDeclaration>()
                    ?.any { it.nameAsString == "optionalAlwaysPresentFieldOf" && it.parameters.size == arity } == true
                !shadowed && resolver.staticImportOwnerFor("optionalAlwaysPresentFieldOf")?.replace('$', '.') == extraCodecsFqn
            }
            if (!isExtraCodecsStatic) continue

            val line = mc.begin.map { it.line }.orElse(1)
            val expectedSrcDesc = if (arity == 3) desc3 else desc4
            val srcExtra = if (sdk.sourceClassIndex.isNotEmpty()) sdk.declaredMembersInSource("net/minecraft/util/ExtraCodecs") else null
            val srcAccess = srcExtra?.methodAccess?.get("optionalAlwaysPresentFieldOf$expectedSrcDesc") ?: 0
            val srcOk = srcExtra != null &&
                (srcExtra.classAccess and 0x0001) != 0 &&
                expectedSrcDesc in srcExtra.methodDescriptors["optionalAlwaysPresentFieldOf"].orEmpty() &&
                (srcAccess and 0x0009) == 0x0009
            if (!srcOk) {
                exec.match(RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT, file, line).refuse(
                    "[MISSING_SOURCE_SDK] Source 26.2 SDK does not declare accessible public static ExtraCodecs.optionalAlwaysPresentFieldOf with expected $arity-arg signature."
                )
                continue
            }
            if (sdk.targetClassIndex.isEmpty()) {
                exec.match(RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT, file, line).refuse(
                    "[MISSING_TARGET_SDK] Target 26.1.2 SDK class index is empty; cannot verify Codec.optionalField(String, Codec, boolean)."
                )
                continue
            }
            val targetExtra = sdk.declaredMembersInTarget("net/minecraft/util/ExtraCodecs")
            if (targetExtra != null &&
                (targetExtra.classAccess and 0x0001) != 0 &&
                expectedSrcDesc in targetExtra.methodDescriptors["optionalAlwaysPresentFieldOf"].orEmpty() &&
                ((targetExtra.methodAccess["optionalAlwaysPresentFieldOf$expectedSrcDesc"] ?: 0) and 0x0009) == 0x0009
            ) {
                continue
            }
            val targetCodec = sdk.declaredMembersInTarget("com/mojang/serialization/Codec")
            val targetOptAccess = targetCodec?.methodAccess?.get("optionalField$targetOptFieldDesc") ?: 0
            val targetCodecOk = targetCodec != null &&
                (targetCodec.classAccess and 0x0001) != 0 &&
                targetOptFieldDesc in targetCodec.methodDescriptors["optionalField"].orEmpty() &&
                (targetOptAccess and 0x0009) == 0x0009
            if (!targetCodecOk) {
                exec.match(RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT, file, line).refuse(
                    "[MISSING_TARGET_SDK] Target 26.1.2 SDK does not provide accessible public static Codec.optionalField(String, Codec, boolean)."
                )
                continue
            }

            val codecArg = mc.getArgument(0)
            val nameArg = mc.getArgument(1)
            val defaultArg = mc.getArgument(2)
            val lenientArg = if (arity == 4) mc.getArgument(3) else null
            if (!isProvenImmutableConstant(nameArg, cu, resolver) ||
                !isProvenImmutableConstant(defaultArg, cu, resolver) ||
                (lenientArg != null && !isProvenImmutableConstant(lenientArg, cu, resolver))
            ) {
                exec.match(RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT, file, line).refuse(
                    "[EVALUATION_ORDER_UNSAFE] ExtraCodecs.optionalAlwaysPresentFieldOf($mc) requires proven immutable constant/literal field name, default value, and lenient flag to prevent argument reordering or repeated mutable field reads during decode."
                )
                continue
            }

            val usedNames = mc.findAll(SimpleName::class.java).map { it.identifier }.toMutableSet()
            var paramName = "opt"
            var suffix = 1
            while (paramName in usedNames || resolver.findDeclaredVariableType(mc, paramName) != null) {
                paramName = "opt${suffix++}"
            }

            val before = mc.toString()
            val match = exec.match(RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT, file, line)
            val codecScope = buildStaticOwnerScope(cu, resolver, mc, codecFqn)
            val optScope = buildStaticOwnerScope(cu, resolver, mc, optionalFqn)
            val optFieldCall = MethodCallExpr(
                codecScope,
                "optionalField",
                NodeList(
                    nameArg.clone(),
                    codecArg.clone(),
                    lenientArg?.clone() ?: BooleanLiteralExpr(false),
                ),
            )
            val decodeLambda = LambdaExpr(
                Parameter(UnknownType(), paramName),
                MethodCallExpr(NameExpr(paramName), "orElse", NodeList(defaultArg.clone())),
            )
            val encodeRef = MethodReferenceExpr(optScope, null, "of")
            val replacement = MethodCallExpr(optFieldCall, "xmap", NodeList(decodeLambda, encodeRef))
            mc.replace(replacement)
            changes.add(
                Change(
                    file,
                    line,
                    "Backport 26.2 ExtraCodecs.optionalAlwaysPresentFieldOf to 26.1.2 Codec.optionalField(...).xmap(...)",
                    before,
                    replacement.toString(),
                    Confidence.HIGH,
                    RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT,
                )
            )
            match.accept()
            potentiallyOrphanedImports.add(extraCodecsFqn)
            changed = true
        }
        return changed
    }

    private fun isProvenImmutableConstant(
        expr: Expression,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        depth: Int = 0,
    ): Boolean {
        if (depth > 8) return false
        return when (expr) {
            is com.github.javaparser.ast.expr.LiteralExpr -> true
            is UnaryExpr -> (expr.operator == UnaryExpr.Operator.MINUS ||
                expr.operator == UnaryExpr.Operator.PLUS ||
                expr.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT ||
                expr.operator == UnaryExpr.Operator.BITWISE_COMPLEMENT) &&
                isProvenImmutableConstant(expr.expression, cu, resolver, depth + 1)
            is EnclosedExpr -> isProvenImmutableConstant(expr.inner, cu, resolver, depth + 1)
            is FieldAccessExpr -> {
                val ownerFqn = resolver.resolveStaticTypeExpr(expr.scope)?.replace('$', '.') ?: return false
                isStaticFinalImmutableField(ownerFqn, expr.nameAsString, cu, resolver, depth + 1)
            }
            is NameExpr -> {
                val name = expr.nameAsString
                if (isShadowedByLocalOrParam(expr, name)) return false
                val encl = resolver.findEnclosingTypeAndFqn(expr)
                if (encl != null) {
                    val f = encl.first.members.filterIsInstance<FieldDeclaration>()
                        .firstOrNull { fd -> fd.variables.any { it.nameAsString == name } }
                    if (f != null) {
                        val init = f.variables.first { it.nameAsString == name }.initializer.orElse(null)
                        return f.isStatic && f.isFinal && init != null &&
                            isProvenImmutableConstant(init, cu, resolver, depth + 1)
                    }
                }
                val ownerFqn = resolver.staticImportOwnerFor(name)?.replace('$', '.') ?: return false
                isStaticFinalImmutableField(ownerFqn, name, cu, resolver, depth + 1)
            }
            else -> false
        }
    }

    private fun isShadowedByLocalOrParam(node: Node, name: String): Boolean {
        var cur: Node? = node
        while (cur != null) {
            val parent = cur.parentNode.orElse(null) ?: break
            when (parent) {
                is com.github.javaparser.ast.stmt.BlockStmt -> {
                    for (stmt in parent.statements) {
                        if (stmt === cur) break
                        if (stmt is ExpressionStmt) {
                            val vde = stmt.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                            if (vde != null && vde.variables.any { it.nameAsString == name }) return true
                        }
                    }
                }
                is com.github.javaparser.ast.stmt.ForEachStmt -> {
                    if (parent.variable.variables.any { it.nameAsString == name }) return true
                }
                is com.github.javaparser.ast.stmt.ForStmt -> {
                    if (parent.initialization.filterIsInstance<com.github.javaparser.ast.expr.VariableDeclarationExpr>()
                            .any { v -> v.variables.any { it.nameAsString == name } }
                    ) return true
                }
                is com.github.javaparser.ast.stmt.CatchClause -> {
                    if (parent.parameter.nameAsString == name) return true
                }
                is LambdaExpr -> {
                    if (parent.parameters.any { it.nameAsString == name }) return true
                }
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> {
                    if (parent.parameters.any { it.nameAsString == name }) return true
                }
                is TypeDeclaration<*> -> return false
            }
            cur = parent
        }
        return false
    }

    private fun isStaticFinalImmutableField(
        ownerFqn: String,
        fieldName: String,
        cu: CompilationUnit,
        resolver: Fabric262To2612AstResolver,
        depth: Int,
    ): Boolean {
        // Check same-CU static final declaration with proven constant initializer
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val tdFqn = if (pkg.isEmpty()) td.nameAsString else "$pkg.${td.nameAsString}"
            if (tdFqn == ownerFqn) {
                val fd = td.members.filterIsInstance<FieldDeclaration>()
                    .firstOrNull { d -> d.variables.any { it.nameAsString == fieldName } } ?: return false
                val init = fd.variables.first { it.nameAsString == fieldName }.initializer.orElse(null) ?: return false
                return fd.isStatic && fd.isFinal && isProvenImmutableConstant(init, cu, resolver, depth + 1)
            }
        }
        // Check paired SDK bytecode: must be public static final primitive/String or enum constant in both source & target
        val immDescs = setOf("Z", "B", "C", "S", "I", "J", "F", "D", "Ljava/lang/String;")
        val src = sdk.declaredMembersInSource(ownerFqn) ?: return false
        val dst = sdk.declaredMembersInTarget(ownerFqn) ?: return false
        val srcAcc = src.fieldAccess[fieldName] ?: return false
        val dstAcc = dst.fieldAccess[fieldName] ?: return false
        val srcDesc = src.fieldDescriptors[fieldName] ?: return false
        val dstDesc = dst.fieldDescriptors[fieldName] ?: return false
        val staticFinal = 0x0019 // public static final
        val isImm = srcDesc == dstDesc && (srcDesc in immDescs || ((srcAcc and 0x4000) != 0 && (dstAcc and 0x4000) != 0))
        return (srcAcc and staticFinal) == staticFinal && (dstAcc and staticFinal) == staticFinal && isImm
    }

    private fun isSideEffectFreeExpr(expr: Expression): Boolean = when (expr) {
        is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> isSideEffectFreeExpr(expr.scope)
        is EnclosedExpr -> isSideEffectFreeExpr(expr.inner)
        else -> false
    }
}
