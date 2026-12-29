package com.modporter.rules.fabric1201to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Type-safe JavaParser AST + SDK-backed backport pass for Yarn Fabric 1.20.1 -> Fabric 1.19.2.
 *
 * Performs:
 *   1. Explicit fail-closed refusals (`[NON_LOSSLESS_FEATURE]`, `[AMBIGUOUS_TARGET]`) for
 *      1.19.3+/1.20.1-only APIs without provably lossless 1.19.2 equivalents (DrawContext,
 *      ItemGroupEvents/FabricItemGroup, DamageTypes/DamageSources, BlockSetType, ArmorTrims,
 *      LootContextParameterSet, FeatureFlags, RegistryWrapper, JOML math, AbstractBlock.Settings.create).
 *   2. Proven reversible 1.20.1 -> 1.19.2 API backports (`Registries.* -> Registry.*`,
 *      `RegistryKeys.* -> Registry.*_KEY`, `SoundEvent.of(id) -> new SoundEvent(id)`,
 *      `BlockPos.ofFloored(...) -> new BlockPos(...)`, `ServerCommandSource.sendFeedback(() -> text, b)`).
 *   3. Collect-then-apply SDK Tiny v2 Yarn 1.20.1 -> Yarn 1.19.2 member, override, and Mixin
 *      descriptor renames, plus atomic injective class/import rewrites.
 */
internal class Fabric1201To1192TypedApiPass(
    private val sdk: Fabric1201To1192SdkContext,
) : Pass {
    override val name = "Fabric 1.20.1 -> 1.19.2 Typed Java API"
    override val order = 20

    override val registeredRuleIds = setOf(
        Fabric1201To1192ProjectLayout.SOURCE_ROOTS,
        "fabric.b1201.class-renames",
        "fabric.b1201.registries-to-registry",
        "fabric.b1201.registry-keys-to-registry",
        "fabric.b1201.sound-event-of",
        "fabric.b1201.sound-entry-value",
        "fabric.b1201.identifier-prefix",
        "fabric.b1201.blockpos-of-floored",
        "fabric.b1201.command-feedback-supplier",
        "fabric.b1201.blockstate-material-predicates",
        "fabric.b1201.entity-and-block-api",
        "fabric.b1201.advancement-predicate",
        "fabric.b1201.yarn-member-rename",
        "fabric.b1201.mixin-intermediary-inject",
        "fabric.b1201.refuse-unsupported-1201-feature",
    )

    companion object {
        private val INTERMEDIARY_METHOD = Regex("method_[0-9]+")
        private const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
        private const val AT = "org.spongepowered.asm.mixin.injection.At"
        private const val INJECT = "org.spongepowered.asm.mixin.injection.Inject"
        private const val CALLBACK = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"

        /** Verified directly against `javap net.minecraft.util.registry.Registry` in minecraft-1.19.2-yarn.jar. */
        private val SUPPORTED_1192_REGISTRY_FIELDS = setOf(
            "REGISTRIES",
            "SOUND_EVENT", "FLUID", "STATUS_EFFECT", "BLOCK", "ENCHANTMENT", "ENTITY_TYPE",
            "ITEM", "POTION", "PARTICLE_TYPE", "BLOCK_ENTITY_TYPE", "PAINTING_VARIANT",
            "CUSTOM_STAT", "CHUNK_STATUS", "RULE_TEST", "POS_RULE_TEST", "SCREEN_HANDLER",
            "RECIPE_TYPE", "RECIPE_SERIALIZER", "ATTRIBUTE", "GAME_EVENT", "POSITION_SOURCE_TYPE",
            "COMMAND_ARGUMENT_TYPE", "STAT_TYPE", "VILLAGER_TYPE", "VILLAGER_PROFESSION",
            "POINT_OF_INTEREST_TYPE", "MEMORY_MODULE_TYPE", "SENSOR_TYPE", "SCHEDULE", "ACTIVITY",
            "LOOT_POOL_ENTRY_TYPE", "LOOT_FUNCTION_TYPE", "LOOT_CONDITION_TYPE",
            "LOOT_NUMBER_PROVIDER_TYPE", "LOOT_NBT_PROVIDER_TYPE", "LOOT_SCORE_PROVIDER_TYPE",
            "FLOAT_PROVIDER_TYPE", "INT_PROVIDER_TYPE", "HEIGHT_PROVIDER_TYPE",
            "BLOCK_PREDICATE_TYPE", "CARVER", "FEATURE", "STRUCTURE_PLACEMENT", "STRUCTURE_PIECE",
            "STRUCTURE_TYPE", "PLACEMENT_MODIFIER_TYPE", "BLOCK_STATE_PROVIDER_TYPE",
            "FOLIAGE_PLACER_TYPE", "TRUNK_PLACER_TYPE", "ROOT_PLACER_TYPE", "TREE_DECORATOR_TYPE",
            "FEATURE_SIZE_TYPE", "BIOME_SOURCE", "CHUNK_GENERATOR", "MATERIAL_CONDITION",
            "MATERIAL_RULE", "DENSITY_FUNCTION_TYPE", "STRUCTURE_PROCESSOR",
            "STRUCTURE_POOL_ELEMENT", "CAT_VARIANT", "FROG_VARIANT", "BANNER_PATTERN", "INSTRUMENT",
        )

        /** Verified 1-to-1 join of `RegistryKeys` (1.20.1) -> `Registry.*_KEY` (1.19.2) via javap. */
        private val SUPPORTED_1192_REGISTRY_KEY_FIELDS = mapOf(
            "ACTIVITY" to "ACTIVITY_KEY",
            "ATTRIBUTE" to "ATTRIBUTE_KEY",
            "BANNER_PATTERN" to "BANNER_PATTERN_KEY",
            "BIOME" to "BIOME_KEY",
            "BIOME_SOURCE" to "BIOME_SOURCE_KEY",
            "BLOCK" to "BLOCK_KEY",
            "BLOCK_ENTITY_TYPE" to "BLOCK_ENTITY_TYPE_KEY",
            "BLOCK_PREDICATE_TYPE" to "BLOCK_PREDICATE_TYPE_KEY",
            "BLOCK_STATE_PROVIDER_TYPE" to "BLOCK_STATE_PROVIDER_TYPE_KEY",
            "CARVER" to "CARVER_KEY",
            "CAT_VARIANT" to "CAT_VARIANT_KEY",
            "CHUNK_GENERATOR" to "CHUNK_GENERATOR_KEY",
            "CHUNK_GENERATOR_SETTINGS" to "CHUNK_GENERATOR_SETTINGS_KEY",
            "CHUNK_STATUS" to "CHUNK_STATUS_KEY",
            "COMMAND_ARGUMENT_TYPE" to "COMMAND_ARGUMENT_TYPE_KEY",
            "CONFIGURED_CARVER" to "CONFIGURED_CARVER_KEY",
            "CONFIGURED_FEATURE" to "CONFIGURED_FEATURE_KEY",
            "CUSTOM_STAT" to "CUSTOM_STAT_KEY",
            "DENSITY_FUNCTION" to "DENSITY_FUNCTION_KEY",
            "DENSITY_FUNCTION_TYPE" to "DENSITY_FUNCTION_TYPE_KEY",
            "DIMENSION" to "DIMENSION_KEY",
            "DIMENSION_TYPE" to "DIMENSION_TYPE_KEY",
            "ENCHANTMENT" to "ENCHANTMENT_KEY",
            "ENTITY_TYPE" to "ENTITY_TYPE_KEY",
            "FEATURE" to "FEATURE_KEY",
            "FEATURE_SIZE_TYPE" to "FEATURE_SIZE_TYPE_KEY",
            "FLAT_LEVEL_GENERATOR_PRESET" to "FLAT_LEVEL_GENERATOR_PRESET_KEY",
            "FLOAT_PROVIDER_TYPE" to "FLOAT_PROVIDER_TYPE_KEY",
            "FLUID" to "FLUID_KEY",
            "FOLIAGE_PLACER_TYPE" to "FOLIAGE_PLACER_TYPE_KEY",
            "FROG_VARIANT" to "FROG_VARIANT_KEY",
            "GAME_EVENT" to "GAME_EVENT_KEY",
            "HEIGHT_PROVIDER_TYPE" to "HEIGHT_PROVIDER_TYPE_KEY",
            "INSTRUMENT" to "INSTRUMENT_KEY",
            "INT_PROVIDER_TYPE" to "INT_PROVIDER_TYPE_KEY",
            "ITEM" to "ITEM_KEY",
            "LOOT_CONDITION_TYPE" to "LOOT_CONDITION_TYPE_KEY",
            "LOOT_FUNCTION_TYPE" to "LOOT_FUNCTION_TYPE_KEY",
            "LOOT_NBT_PROVIDER_TYPE" to "LOOT_NBT_PROVIDER_TYPE_KEY",
            "LOOT_NUMBER_PROVIDER_TYPE" to "LOOT_NUMBER_PROVIDER_TYPE_KEY",
            "LOOT_POOL_ENTRY_TYPE" to "LOOT_POOL_ENTRY_TYPE_KEY",
            "LOOT_SCORE_PROVIDER_TYPE" to "LOOT_SCORE_PROVIDER_TYPE_KEY",
            "MATERIAL_CONDITION" to "MATERIAL_CONDITION_KEY",
            "MATERIAL_RULE" to "MATERIAL_RULE_KEY",
            "MEMORY_MODULE_TYPE" to "MEMORY_MODULE_TYPE_KEY",
            "MESSAGE_TYPE" to "MESSAGE_TYPE_KEY",
            "NOISE_PARAMETERS" to "NOISE_KEY",
            "PAINTING_VARIANT" to "PAINTING_VARIANT_KEY",
            "PARTICLE_TYPE" to "PARTICLE_TYPE_KEY",
            "PLACED_FEATURE" to "PLACED_FEATURE_KEY",
            "PLACEMENT_MODIFIER_TYPE" to "PLACEMENT_MODIFIER_TYPE_KEY",
            "POINT_OF_INTEREST_TYPE" to "POINT_OF_INTEREST_TYPE_KEY",
            "POSITION_SOURCE_TYPE" to "POSITION_SOURCE_TYPE_KEY",
            "POS_RULE_TEST" to "POS_RULE_TEST_KEY",
            "POTION" to "POTION_KEY",
            "PROCESSOR_LIST" to "STRUCTURE_PROCESSOR_LIST_KEY",
            "RECIPE_SERIALIZER" to "RECIPE_SERIALIZER_KEY",
            "RECIPE_TYPE" to "RECIPE_TYPE_KEY",
            "ROOT_PLACER_TYPE" to "ROOT_PLACER_TYPE_KEY",
            "RULE_TEST" to "RULE_TEST_KEY",
            "SCHEDULE" to "SCHEDULE_KEY",
            "SCREEN_HANDLER" to "MENU_KEY",
            "SENSOR_TYPE" to "SENSOR_TYPE_KEY",
            "SOUND_EVENT" to "SOUND_EVENT_KEY",
            "STAT_TYPE" to "STAT_TYPE_KEY",
            "STATUS_EFFECT" to "MOB_EFFECT_KEY",
            "STRUCTURE" to "STRUCTURE_KEY",
            "STRUCTURE_PIECE" to "STRUCTURE_PIECE_KEY",
            "STRUCTURE_PLACEMENT" to "STRUCTURE_PLACEMENT_KEY",
            "STRUCTURE_POOL_ELEMENT" to "STRUCTURE_POOL_ELEMENT_KEY",
            "STRUCTURE_PROCESSOR" to "STRUCTURE_PROCESSOR_KEY",
            "STRUCTURE_SET" to "STRUCTURE_SET_KEY",
            "STRUCTURE_TYPE" to "STRUCTURE_TYPE_KEY",
            "TEMPLATE_POOL" to "STRUCTURE_POOL_KEY",
            "TREE_DECORATOR_TYPE" to "TREE_DECORATOR_TYPE_KEY",
            "TRUNK_PLACER_TYPE" to "TRUNK_PLACER_TYPE_KEY",
            "VILLAGER_PROFESSION" to "VILLAGER_PROFESSION_KEY",
            "VILLAGER_TYPE" to "VILLAGER_TYPE_KEY",
            "WORLD" to "WORLD_KEY",
            "WORLD_PRESET" to "WORLD_PRESET_KEY",
        )

        private val MATERIAL_STATE_PREDICATES_1201 = setOf(
            "isLiquid", "isSolid", "blocksMovement", "isBurnable", "isReplaceable",
        )

        private val RENAMED_FIELDS_1201_TO_1192 = mapOf(
            ("net.minecraft.enchantment.Enchantment" to "target") to "type",
            ("net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket" to "entityType") to "entityTypeId",
        )

        private val RENAMED_METHODS_1201_TO_1192 = mapOf(
            Triple("net.minecraft.server.network.ServerPlayerEntity", "getServerWorld", 0) to "getWorld",
            Triple("net.minecraft.entity.LivingEntity", "getProjectileType", 1) to "getArrowType",
            Triple("net.minecraft.block.AbstractBlock", "isTransparent", 3) to "isTranslucent",
            Triple("net.minecraft.block.Block", "isTransparent", 3) to "isTranslucent",
            Triple("net.minecraft.item.ItemUsageContext", "getHorizontalPlayerFacing", 0) to "getPlayerFacing",
            Triple("net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket", "getEntityType", 0) to "getEntityTypeId",
            Triple("net.minecraft.loot.LootManager", "getLootTable", 1) to "getTable",
        )

        private val ALWAYS_UNSUPPORTED_1201_PREFIXES = listOf(
            "net.minecraft.item.trim.",
            "net.minecraft.resource.featuretoggle.",
            "com.llamalad7.mixinextras.expression.",
        )

        private val ALWAYS_UNSUPPORTED_1201_TYPES = setOf(
            "net.minecraft.client.gui.DrawContext",
            "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents",
            "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup",
            "net.minecraft.entity.damage.DamageTypes",
            "net.minecraft.entity.damage.DamageType",
            "net.minecraft.entity.damage.DamageSources",
            "net.minecraft.block.BlockSetType",
            "net.minecraft.loot.context.LootContextParameterSet",
            "net.minecraft.registry.RegistryWrapper",
            "net.minecraft.registry.RegistryEntryLookup",
            "net.minecraft.block.entity.HangingSignBlockEntity",
            "net.minecraft.block.entity.BrushableBlockEntity",
            "net.minecraft.block.entity.ChiseledBookshelfBlockEntity",
            "net.minecraft.block.entity.DecoratedPotBlockEntity",
            "org.joml.Matrix3f",
            "org.joml.Matrix4f",
            "org.joml.Quaternionf",
            "org.joml.Vector3f",
            "org.joml.Vector4f",
            "org.joml.Vector3d",
        )

        private val MIXIN_ANNOTATION_NAMES = setOf(
            "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
            "ModifyConstant", "ModifyExpressionValue", "WrapOperation", "WrapWithCondition",
            "At", "Slice", "Accessor", "Invoker",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201To1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, analyze = true)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, analyze = false)

    private fun isAlwaysUnsupported(fqn: String): Boolean {
        val clean = fqn.replace('$', '.')
        return clean in ALWAYS_UNSUPPORTED_1201_TYPES || ALWAYS_UNSUPPORTED_1201_PREFIXES.any { clean.startsWith(it) }
    }

    private fun execute(projectDir: Path, analyze: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = try {
            Fabric1201To1192ProjectLayout.inspect(root, sdk.inputs(root))
        } catch (invalid: Fabric1201To1192ProjectLayout.UnsupportedRoots) {
            return invalid.refuse(this, sdk)
        }
        val changes = mutableListOf<Change>()
        val execution = RuleExecution()
        val refusedFiles = mutableSetOf<Path>()
        val pendingWrites = linkedMapOf<Path, String>()

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        val sourceSolver = sdk.createSourceSolver(info)
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val result = parser.parse(sdk.originalText(file))
            if (!result.isSuccessful || result.result.isEmpty) {
                refusedFiles.add(file)
                execution.match("fabric.b1201.refuse-unsupported-1201-feature", file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Failed to parse Java 17 AST."
                )
                continue
            }
            parsed[file] = result.result.get()
        }

        val table = sdk.mappingTable
        val allTypes = Fabric1201To1192AstResolver.collectProjectTypes(parsed)
        val mergedHierarchy = buildMap<String, Set<String>> {
            putAll(table.sourceHierarchy)
            for ((k, v) in Fabric1201To1192AstResolver.YARN_1201_HIERARCHY) put(k, this[k].orEmpty() + v)
        }
        val mergedMethodRets = table.sourceMethodReturnTypes + Fabric1201To1192AstResolver.YARN_1201_METHOD_RETURNS
        val mergedFieldTypes = table.sourceFieldTypes + Fabric1201To1192AstResolver.YARN_1201_FIELD_TYPES

        val combinedClassMap = buildMap<String, String> {
            for ((k, v) in table.yarn1201To1192Class) put(k.replace('$', '.'), v.replace('$', '.'))
            for ((k, v) in sdk.classRenames) put(k.replace('$', '.'), v.replace('$', '.'))
        }

        val knownTypes = buildSet {
            addAll(listOf(MIXIN, INJECT, AT, CALLBACK))
            addAll(combinedClassMap.keys)
            addAll(combinedClassMap.values)
            addAll(ALWAYS_UNSUPPORTED_1201_TYPES)
            addAll(table.sourceMinecraftClasses)
            add("net.minecraft.registry.Registries")
            add("net.minecraft.registry.RegistryKeys")
            add("net.minecraft.sound.SoundEvent")
            add("net.minecraft.sound.SoundEvents")
            add("net.minecraft.util.math.BlockPos")
            add("net.minecraft.block.AbstractBlock")
            add("net.minecraft.block.AbstractBlock.Settings")
            add("net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings")
            add("net.minecraft.server.command.ServerCommandSource")
            add("net.minecraft.util.math.MathHelper")
            add("net.minecraft.predicate.entity.EntityPredicate")
            add("net.minecraft.predicate.entity.EntityPredicate.Extended")
            add("net.minecraft.predicate.entity.LootContextPredicate")
            add("net.minecraft.enchantment.Enchantment")
            add("net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket")
            add("net.minecraft.server.network.ServerPlayNetworkHandler")
            add("net.minecraft.loot.LootManager")
            add("net.minecraft.loot.context.LootContext")
            add("net.minecraft.loot.context.LootContext.Builder")
            add("net.minecraft.loot.context.LootContextType")
            add("net.minecraft.entity.player.PlayerEntity")
            add("net.minecraft.entity.Entity")
            add("net.minecraft.entity.Entity.PositionUpdater")
            add("net.minecraft.entity.damage.DamageSource")
            add("net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator")
            add("net.minecraft.util.Identifier")
            add("net.fabricmc.fabric.api.event.Event")
            addAll(table.targetClasses)
            addAll(mergedHierarchy.keys)
            addAll(mergedMethodRets.keys.map { it.first })
            addAll(mergedFieldTypes.keys.map { it.first })
        }

        val projectSamParams = linkedMapOf<String, List<String>>()
        val projectEventCallbacks = linkedMapOf<Pair<String, String>, String>()
        for ((_, cu) in parsed) {
            val rPre = Fabric1201To1192AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = mergedMethodRets,
                knownFieldTypes = mergedFieldTypes,
                hierarchyParents = mergedHierarchy,
                symbolSolverActive = sourceSolver != null,
                knownTypeFqns = knownTypes,
                typeSolver = sourceSolver,
            )
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val parts = mutableListOf(td.nameAsString)
                var pNode = td.parentNode.orElse(null)
                while (pNode != null) {
                    if (pNode is TypeDeclaration<*>) parts.add(pNode.nameAsString)
                    pNode = pNode.parentNode.orElse(null)
                }
                parts.reverse()
                val ownerFqn = if (pkg.isEmpty()) parts.joinToString(".") else "$pkg.${parts.joinToString(".")}"
                if (td.isInterface) {
                    val samMethods = td.members.filterIsInstance<MethodDeclaration>().filter { md ->
                        !md.isDefault && !md.isStatic && !md.isPrivate &&
                            md.nameAsString !in setOf("equals", "hashCode", "toString")
                    }
                    if (samMethods.size == 1) {
                        val params = samMethods[0].parameters.mapNotNull { param ->
                            rPre.resolveTypeFqn(param.type)?.replace('$', '.')
                        }
                        if (params.size == samMethods[0].parameters.size) {
                            projectSamParams.putIfAbsent(ownerFqn, params)
                        }
                    }
                }
                for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                    val elemType = fd.elementType as? ClassOrInterfaceType ?: continue
                    val elemFqn = rPre.resolveTypeFqn(elemType)?.replace('$', '.')
                    if (elemFqn != "net.fabricmc.fabric.api.event.Event") continue
                    val typeArg = elemType.typeArguments.orElse(null)?.singleOrNull() ?: continue
                    val cbFqn = rPre.resolveTypeFqn(typeArg)?.replace('$', '.') ?: continue
                    for (v in fd.variables) {
                        projectEventCallbacks.putIfAbsent(ownerFqn to v.nameAsString, cbFqn)
                    }
                }
            }
        }
        val mergedSamParams = table.functionalSamParams + projectSamParams
        val mergedEventCallbacks = table.fabricEventCallbackTypes + projectEventCallbacks

        for ((file, cu) in parsed) {
            val r = Fabric1201To1192AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = mergedMethodRets,
                knownFieldTypes = mergedFieldTypes,
                hierarchyParents = mergedHierarchy,
                symbolSolverActive = sourceSolver != null,
                knownTypeFqns = knownTypes,
                typeSolver = sourceSolver,
                functionalSamParams = mergedSamParams,
                fabricEventCallbackTypes = mergedEventCallbacks,
            )
            val projectHierarchy = r.buildProjectHierarchy()
            val hitRules = linkedSetOf<String>()

            fun refuse(ruleId: String, line: Int, reason: String) {
                refusedFiles.add(file)
                execution.match(ruleId, file, line).refuse(reason)
            }

            // === PHASE A: Explicit refusals for 1.19.3+/1.20.1-only APIs ===
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (isAlwaysUnsupported(fqn) ||
                    (imp.isAsterisk && (fqn == "net.minecraft.item.trim" || fqn == "net.minecraft.resource.featuretoggle" || fqn == "com.llamalad7.mixinextras.expression"))
                ) {
                    refuse(
                        "fabric.b1201.refuse-unsupported-1201-feature",
                        line,
                        "[NON_LOSSLESS_FEATURE] 1.20.1 API '$fqn' has no provable lossless equivalent on Fabric 1.19.2.",
                    )
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                val fqn = r.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (isAlwaysUnsupported(fqn)) {
                    refuse(
                        "fabric.b1201.refuse-unsupported-1201-feature",
                        t.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] 1.20.1 type '$fqn' has no provable lossless equivalent on Fabric 1.19.2.",
                    )
                }
            }

            // Refuse AbstractBlock.Settings.create() / FabricBlockSettings.create() (cannot guess removed Material)
            // and 1.20.1 LootContext.Builder.build(Identifier) (1.19.2 requires LootContextType)
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString == "create" && mc.arguments.isEmpty()) {
                    val scFqn = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                    if (scFqn == "net.minecraft.block.AbstractBlock.Settings" ||
                        scFqn == "net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings"
                    ) {
                        refuse(
                            "fabric.b1201.refuse-unsupported-1201-feature",
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] $scFqn.create() omits Minecraft 1.19.2 Material; refusing to guess a default Material.",
                        )
                    }
                } else if (mc.nameAsString == "build" && mc.arguments.size == 1 && mc.scope.isPresent) {
                    val recvFqn = r.resolveExprType(mc.scope.get())?.replace('$', '.')
                    if (recvFqn == "net.minecraft.loot.context.LootContext.Builder") {
                        val arg = mc.getArgument(0)
                        val argType = r.resolveExprType(arg)?.replace('$', '.')
                        val isValid1192Type = arg !is NullLiteralExpr &&
                            argType != null &&
                            r.isSubtypeOrEqual(argType, setOf("net.minecraft.loot.context.LootContextType"))
                        if (!isValid1192Type) {
                            refuse(
                                "fabric.b1201.refuse-unsupported-1201-feature",
                                mc.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] LootContext.Builder.build(${argType ?: "null/unknown"}) is incompatible with Fabric 1.19.2, which requires a non-null LootContextType.",
                            )
                        }
                    }
                }
            }

            // === PHASE B: Reversible 1.20.1 -> 1.19.2 AST rewrites ===
            var needUtilRegistryImport = false

            // Resolve the selector before any type or descriptor edits. Never match unrelated strings
            // (including @At targets), remap=false, or a partial set of Mixin targets.
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                if (MIXIN in allTypes || INJECT in allTypes || CALLBACK in allTypes) continue
                val mixin = td.annotations.singleOrNull { r.resolveTypeName(it.nameAsString, it) == MIXIN } ?: continue
                if (mixin is NormalAnnotationExpr && mixin.pairs.any { it.nameAsString == "remap" }) continue
                val literal = (mixin as? SingleMemberAnnotationExpr)?.memberValue as? ClassExpr
                val owner = literal?.let { r.resolveTypeFqn(it.type) }
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                        if (r.resolveTypeName(ann.nameAsString, ann) != INJECT) continue
                        if (ann.pairs.any { it.nameAsString == "remap" }) continue
                        val selector = ann.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                        if (!INTERMEDIARY_METHOD.matches(selector.value)) continue
                        if (owner != null && !owner.startsWith("net.minecraft.")) continue
                        val callback = md.parameters.singleOrNull()
                        val mapped = if (owner != null && owner !in allTypes && !md.isStatic && md.type.isVoidType &&
                            callback != null && !callback.isVarArgs && r.resolveTypeFqn(callback.type) == CALLBACK
                        ) table.resolveIntermediaryInjection(owner, selector.value) else null
                        if (mapped == null || AT in allTypes || !isSingleHead(ann, r, info)) {
                            refuse("fabric.b1201.mixin-intermediary-inject", selector.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Cannot prove a single HEAD injection into a unique instance ()V method for ${selector.value} on $owner in both SDKs.")
                        } else {
                            selector.setString(mapped)
                            hitRules.add("fabric.b1201.mixin-intermediary-inject")
                        }
                    }
                }
            }

            // 1. Registries.<FIELD> -> Registry.<FIELD> (strictly validated against 1.19.2 Registry fields)
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val scFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scFqn != "net.minecraft.registry.Registries") continue
                val fieldName = fa.nameAsString
                if (fieldName in SUPPORTED_1192_REGISTRY_FIELDS) {
                    val wasQualified = fa.scope is FieldAccessExpr
                    if (wasQualified || !r.isSimpleNameSafeAt(fa, "Registry", "net.minecraft.util.registry.Registry", willImportTarget = true, allowVarCollision = false, fqnRenameMap = combinedClassMap)) {
                        fa.setScope(r.buildQualifiedExpr("net.minecraft.util.registry.Registry"))
                    } else {
                        fa.setScope(NameExpr("Registry"))
                        needUtilRegistryImport = true
                    }
                    hitRules.add("fabric.b1201.registries-to-registry")
                } else {
                    refuse(
                        "fabric.b1201.refuse-unsupported-1201-feature",
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Registries.$fieldName does not exist as a static Registry field on Fabric 1.19.2.",
                    )
                }
            }

            // 2. RegistryKeys.<FIELD> -> Registry.<FIELD>_KEY (strictly validated against 1.19.2 Registry keys)
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val scFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scFqn != "net.minecraft.registry.RegistryKeys") continue
                val fieldName = fa.nameAsString
                val targetKey = SUPPORTED_1192_REGISTRY_KEY_FIELDS[fieldName]
                if (targetKey != null) {
                    val wasQualified = fa.scope is FieldAccessExpr
                    if (wasQualified || !r.isSimpleNameSafeAt(fa, "Registry", "net.minecraft.util.registry.Registry", willImportTarget = true, allowVarCollision = false, fqnRenameMap = combinedClassMap)) {
                        fa.setScope(r.buildQualifiedExpr("net.minecraft.util.registry.Registry"))
                    } else {
                        fa.setScope(NameExpr("Registry"))
                        needUtilRegistryImport = true
                    }
                    fa.setName(targetKey)
                    hitRules.add("fabric.b1201.registry-keys-to-registry")
                } else {
                    refuse(
                        "fabric.b1201.refuse-unsupported-1201-feature",
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] RegistryKeys.$fieldName has no verified 1.19.2 Registry.*_KEY equivalent.",
                    )
                }
            }

            // 3. SoundEvent.of(id) -> new SoundEvent(id); refuse 2-arg fixed-range SoundEvent.of(id, range)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "of") continue
                val scFqn = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (scFqn != "net.minecraft.sound.SoundEvent") continue
                when (mc.arguments.size) {
                    1 -> {
                        val wasQualified = mc.scope.map { it is FieldAccessExpr }.orElse(false)
                        val seType = if (wasQualified) r.buildQualifiedType("net.minecraft.sound.SoundEvent") else ClassOrInterfaceType(null, "SoundEvent")
                        mc.replace(ObjectCreationExpr(null, seType, NodeList<Expression>(mc.getArgument(0).clone())))
                        hitRules.add("fabric.b1201.sound-event-of")
                    }
                    2 -> {
                        refuse(
                            "fabric.b1201.refuse-unsupported-1201-feature",
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Fixed-range SoundEvent.of(id, range) was added in MC 1.19.3 and has no lossless 1.19.2 constructor.",
                        )
                    }
                }
            }

            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val receiver = call.scope.orElse(null) ?: continue
                val line = call.begin.map { it.line }.orElse(1)
                when (call.nameAsString) {
                    "value" -> {
                        val field = receiver as? FieldAccessExpr ?: continue
                        if (r.resolveStaticTypeExpr(field.scope) != "net.minecraft.sound.SoundEvents") continue
                        val rule = "fabric.b1201.sound-entry-value"
                        if (field.nameAsString !in table.directSoundEvents || call.arguments.isNotEmpty() ||
                            call.typeArguments.isPresent || call.comment.isPresent || call.allContainedComments.isNotEmpty()
                        ) {
                            refuse(rule, line, "[AMBIGUOUS_TARGET] Cannot prove a direct 1.19.2 SoundEvent for ${field.nameAsString}.value().")
                            continue
                        }
                        call.replace(field.clone())
                        hitRules.add(rule)
                    }
                    "withPrefixedPath" -> {
                        val id = "net.minecraft.util.Identifier"
                        if (r.resolveExprType(receiver) != id) continue
                        val prefix = call.arguments.singleOrNull() as? StringLiteralExpr
                        val rule = "fabric.b1201.identifier-prefix"
                        if (!table.canPrefixIdentifier || prefix == null || receiver !is NameExpr ||
                            !isLocalRead(receiver, r, id) || call.typeArguments.isPresent ||
                            call.comment.isPresent || call.allContainedComments.isNotEmpty()
                        ) {
                            refuse(rule, line, "[NON_LOSSLESS_FEATURE] Identifier.withPrefixedPath requires a local receiver, literal prefix and verified SDK signatures.")
                            continue
                        }
                        val namespace = MethodCallExpr(receiver.clone(), "getNamespace")
                        val path = BinaryExpr(prefix.clone(), MethodCallExpr(receiver.clone(), "getPath"), BinaryExpr.Operator.PLUS)
                        call.replace(ObjectCreationExpr(null, r.buildQualifiedType(id), NodeList<Expression>(namespace, path)))
                        hitRules.add(rule)
                    }
                }
            }

            // 4. BlockPos.ofFloored(x, y, z) / BlockPos.ofFloored(pos) -> new BlockPos(...)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "ofFloored" || mc.arguments.size !in setOf(1, 3)) continue
                val scFqn = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (scFqn != "net.minecraft.util.math.BlockPos") continue
                val wasQualified = mc.scope.map { it is FieldAccessExpr }.orElse(false)
                val bpType = if (wasQualified) r.buildQualifiedType("net.minecraft.util.math.BlockPos") else ClassOrInterfaceType(null, "BlockPos")
                mc.replace(ObjectCreationExpr(null, bpType, NodeList(mc.arguments.map { it.clone() })))
                hitRules.add("fabric.b1201.blockpos-of-floored")
            }

            // 5. ServerCommandSource.sendFeedback(() -> text, broadcast) -> sendFeedback(text, broadcast)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "sendFeedback" || mc.arguments.size != 2) continue
                val ownerFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                if (!r.isSubtypeOrEqual(ownerFqn, setOf("net.minecraft.server.command.ServerCommandSource"))) continue
                val arg0 = mc.getArgument(0)
                if (arg0 is LambdaExpr && arg0.parameters.isEmpty()) {
                    val unwrapped = extractZeroArgLambdaExpr(arg0)
                    if (unwrapped != null) {
                        mc.setArgument(0, unwrapped.clone())
                        hitRules.add("fabric.b1201.command-feedback-supplier")
                    } else {
                        refuse(
                            "fabric.b1201.refuse-unsupported-1201-feature",
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Multi-statement Supplier<Text> lambda in ServerCommandSource.sendFeedback cannot be unwrapped cleanly.",
                        )
                    }
                } else {
                    val a0Type = r.resolveExprType(arg0)?.replace('$', '.')
                    if (a0Type == "java.util.function.Supplier") {
                        mc.setArgument(0, MethodCallExpr(arg0.clone(), "get"))
                        hitRules.add("fabric.b1201.command-feedback-supplier")
                    }
                }
            }

            // 6. BlockState / AbstractBlockState 1.20.1 material predicates -> state.getMaterial().<method>()
            //    and 2-arg state.isTransparent(world, pos) -> state.isTranslucent(world, pos)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scope = mc.scope.orElse(null) ?: continue
                val recvType = r.resolveExprType(scope)?.replace('$', '.') ?: continue
                if (!r.isSubtypeOrEqual(recvType, setOf("net.minecraft.block.BlockState", "net.minecraft.block.AbstractBlock.AbstractBlockState"))) continue
                if (mc.arguments.isEmpty() && mc.nameAsString in MATERIAL_STATE_PREDICATES_1201) {
                    val getMat = MethodCallExpr(scope.clone(), "getMaterial")
                    mc.setScope(getMat)
                    hitRules.add("fabric.b1201.blockstate-material-predicates")
                } else if (mc.arguments.size == 2 && mc.nameAsString == "isTransparent") {
                    mc.setName("isTranslucent")
                    hitRules.add("fabric.b1201.blockstate-material-predicates")
                }
            }

            // 7a. Verified lossless DamageSource.getType().msgId() -> DamageSource.getName() (bytecode-identical in 1.20.1 & 1.19.2)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "msgId" || mc.arguments.isNotEmpty()) continue
                val inner = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString != "getType" || inner.arguments.isNotEmpty() || inner.scope.isEmpty) continue
                val srcExpr = inner.scope.get()
                val srcType = r.resolveExprType(srcExpr)?.replace('$', '.') ?: continue
                if (r.isSubtypeOrEqual(srcType, setOf("net.minecraft.entity.damage.DamageSource"))) {
                    mc.replace(MethodCallExpr(srcExpr.clone(), "getName"))
                    hitRules.add("fabric.b1201.entity-and-block-api")
                }
            }
            // Fail closed on any remaining DamageSource.getType() / getTypeRegistryEntry() or FabricDataGenerator.createPack()
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.arguments.isEmpty() && mc.scope.isPresent) {
                    val recvType = r.resolveExprType(mc.scope.get())?.replace('$', '.')
                    if (recvType != null &&
                        mc.nameAsString in setOf("getType", "getTypeRegistryEntry") &&
                        r.isSubtypeOrEqual(recvType, setOf("net.minecraft.entity.damage.DamageSource"))
                    ) {
                        refuse(
                            "fabric.b1201.refuse-unsupported-1201-feature",
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] DamageSource.${mc.nameAsString}() returns 1.19.4+/1.20.1 DamageType which has no lossless equivalent on Fabric 1.19.2.",
                        )
                    } else if (recvType != null &&
                        mc.nameAsString == "createPack" &&
                        r.isSubtypeOrEqual(recvType, setOf("net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator"))
                    ) {
                        refuse(
                            "fabric.b1201.refuse-unsupported-1201-feature",
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] FabricDataGenerator.createPack() was added in Fabric API 1.19.3+ and does not exist on Fabric 1.19.2.",
                        )
                    }
                }
            }

            // 7. Verified lossless 1.20.1 -> 1.19.2 Entity/Block/Item/Packet/Loot/MathHelper inverses
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val mName = mc.nameAsString
                val scope = mc.scope.orElse(null)
                when {
                    mName == "getServerWorld" && mc.arguments.isEmpty() -> {
                        if (scope is SuperExpr) continue
                        val enclosingMethod = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                        if (enclosingMethod?.nameAsString == "getWorld" || enclosingMethod?.nameAsString == "getServerWorld") continue
                        val isServerPlayer = if (scope != null) {
                            val t = r.resolveExprType(scope)?.replace('$', '.')
                            t != null && r.isSubtypeOrEqual(t, setOf("net.minecraft.server.network.ServerPlayerEntity"))
                        } else {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                            td != null && (r.hasSuperType(td, setOf("net.minecraft.server.network.ServerPlayerEntity")) ||
                                r.resolveMixinTargets(td).any { r.isSubtypeOrEqual(it, setOf("net.minecraft.server.network.ServerPlayerEntity")) })
                        }
                        if (isServerPlayer) {
                            mc.setName("getWorld")
                            hitRules.add("fabric.b1201.entity-and-block-api")
                        }
                    }
                    mName == "getProjectileType" && mc.arguments.size == 1 -> {
                        val isLiving = if (scope != null) {
                            val t = r.resolveExprType(scope)?.replace('$', '.')
                            t != null && r.isSubtypeOrEqual(t, setOf("net.minecraft.entity.LivingEntity"))
                        } else {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                            td != null && (r.hasSuperType(td, setOf("net.minecraft.entity.LivingEntity")) ||
                                r.resolveMixinTargets(td).any { r.isSubtypeOrEqual(it, setOf("net.minecraft.entity.LivingEntity")) })
                        }
                        if (isLiving) {
                            mc.setName("getArrowType")
                            hitRules.add("fabric.b1201.entity-and-block-api")
                        }
                    }
                    mName == "inverseSqrt" && mc.arguments.size == 1 && scope != null -> {
                        if (r.resolveStaticTypeExpr(scope)?.replace('$', '.') == "net.minecraft.util.math.MathHelper") {
                            val argType = r.resolveExprType(mc.getArgument(0))
                            if (argType == "float" || argType == "java.lang.Float") {
                                mc.setName("fastInverseSqrt")
                                hitRules.add("fabric.b1201.entity-and-block-api")
                            }
                        }
                    }
                    mName == "isTransparent" && mc.arguments.size == 3 -> {
                        val isBlock = if (scope != null) {
                            val t = r.resolveExprType(scope)?.replace('$', '.')
                            t != null && r.isSubtypeOrEqual(t, setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock"))
                        } else {
                            val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                            td != null && (r.hasSuperType(td, setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock")) ||
                                r.resolveMixinTargets(td).any { r.isSubtypeOrEqual(it, setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock")) })
                        }
                        if (isBlock) {
                            mc.setName("isTranslucent")
                            hitRules.add("fabric.b1201.entity-and-block-api")
                        }
                    }
                    mName == "getHorizontalPlayerFacing" && mc.arguments.isEmpty() && scope != null -> {
                        val t = r.resolveExprType(scope)?.replace('$', '.')
                        if (t != null && r.isSubtypeOrEqual(t, setOf("net.minecraft.item.ItemUsageContext"))) {
                            mc.setName("getPlayerFacing")
                            hitRules.add("fabric.b1201.entity-and-block-api")
                        }
                    }
                    mName == "getEntityType" && mc.arguments.isEmpty() && scope != null -> {
                        val t = r.resolveExprType(scope)?.replace('$', '.')
                        if (t == "net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket") {
                            mc.setName("getEntityTypeId")
                            hitRules.add("fabric.b1201.entity-and-block-api")
                        }
                    }
                    mName == "getConnectionAddress" && mc.arguments.isEmpty() && scope != null -> {
                        val t = r.resolveExprType(scope)?.replace('$', '.')
                        if (t != null && r.isSubtypeOrEqual(t, setOf("net.minecraft.server.network.ServerPlayNetworkHandler"))) {
                            mc.setScope(FieldAccessExpr(scope.clone(), "connection"))
                            mc.setName("getAddress")
                            hitRules.add("fabric.b1201.entity-and-block-api")
                        }
                    }
                    mName == "getLootTable" && mc.arguments.size == 1 && scope != null -> {
                        val t = r.resolveExprType(scope)?.replace('$', '.')
                        if (t != null && r.isSubtypeOrEqual(t, setOf("net.minecraft.loot.LootManager"))) {
                            mc.setName("getTable")
                            hitRules.add("fabric.b1201.entity-and-block-api")
                        }
                    }
                    mName == "asLootContextPredicate" && mc.arguments.size == 1 && scope != null -> {
                        if (r.resolveStaticTypeExpr(scope)?.replace('$', '.') == "net.minecraft.predicate.entity.EntityPredicate") {
                            mc.setScope(FieldAccessExpr(scope.clone(), "Extended"))
                            mc.setName("ofLegacy")
                            hitRules.add("fabric.b1201.advancement-predicate")
                        }
                    }
                }
            }
            for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (r.hasSuperType(cd, setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock"))) {
                    for (md in cd.methods) {
                        if (md.nameAsString == "isTransparent" && md.parameters.size == 3) {
                            md.setName("isTranslucent")
                            hitRules.add("fabric.b1201.entity-and-block-api")
                        }
                    }
                }
                val directPlayerSuper = cd.extendedTypes.any {
                    r.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.entity.player.PlayerEntity"
                }
                if (directPlayerSuper) {
                    val isMixinClass = r.resolveMixinTargets(cd).isNotEmpty()
                    for (ctor in cd.constructors) {
                        for (inv in ctor.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                            if (inv.isThis || inv.arguments.size != 4) continue
                            if (isMixinClass) {
                                inv.addArgument(NullLiteralExpr())
                                hitRules.add("fabric.b1201.entity-and-block-api")
                            } else {
                                refuse(
                                    "fabric.b1201.refuse-unsupported-1201-feature",
                                    inv.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Non-Mixin PlayerEntity subclass calls 4-arg super(World, BlockPos, float, GameProfile); Fabric 1.19.2 requires a 5th PlayerPublicKey parameter.",
                                )
                            }
                        }
                    }
                }
            }
            // Verified 1.20.1 -> 1.19.2 field renames (direct access + Mixin @Accessor / @Shadow)
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (r.resolveStaticTypeExpr(fa.scope) != null) continue
                val recvType = r.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
                for ((pair, newField) in RENAMED_FIELDS_1201_TO_1192) {
                    if (fa.nameAsString == pair.second && r.isSubtypeOrEqual(recvType, setOf(pair.first))) {
                        fa.setName(newField)
                        hitRules.add("fabric.b1201.entity-and-block-api")
                        break
                    }
                }
            }
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val targets = r.resolveMixinTargets(td)
                if (targets.isEmpty()) continue
                val allEntityTargets = targets.all { r.isSubtypeOrEqual(it.replace('$', '.'), setOf("net.minecraft.entity.Entity")) }
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    // 7b. @Accessor field renames
                    for (ann in md.annotations) {
                        val annSimple = ann.nameAsString.substringAfterLast('.')
                        if (annSimple == "Accessor") {
                            val strLit = when (ann) {
                                is SingleMemberAnnotationExpr -> ann.memberValue as? StringLiteralExpr
                                is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr
                                else -> null
                            } ?: continue
                            for (tgt in targets) {
                                val mapped = RENAMED_FIELDS_1201_TO_1192[tgt.replace('$', '.') to strLit.value] ?: continue
                                strLit.setString(mapped)
                                hitRules.add("fabric.b1201.entity-and-block-api")
                                break
                            }
                        } else if (annSimple == "Invoker") {
                            val strLit = when (ann) {
                                is SingleMemberAnnotationExpr -> ann.memberValue as? StringLiteralExpr
                                is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr
                                else -> null
                            } ?: continue
                            val oldName = strLit.value
                            val arity = md.parameters.size
                            val mappedNames = targets.map { tgt ->
                                resolveRenamedMixinMethod(tgt, oldName, arity, r, table, projectHierarchy)
                            }
                            val unique = mappedNames.distinct()
                            if (unique.size == 1 && unique[0] != null && unique[0] != oldName) {
                                strLit.setString(unique[0]!!)
                                hitRules.add("fabric.b1201.entity-and-block-api")
                            }
                        } else if (annSimple == "Inject" && allEntityTargets) {
                            // 7c. Lossless inverse of Entity.updatePassengerPosition(Entity, Entity$PositionUpdater)V
                            //     strictly when the 2nd Entity.PositionUpdater parameter is unused in the handler body.
                            val updDesc1201 = "updatePassengerPosition(Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/Entity\$PositionUpdater;)V"
                            val updDesc1192 = "updatePassengerPosition(Lnet/minecraft/entity/Entity;)V"
                            val matchingLits = ann.findAll(StringLiteralExpr::class.java)
                                .filter { it.value == updDesc1201 || it.value == "updatePassengerPosition" }
                            if (matchingLits.isNotEmpty() && md.parameters.size >= 2) {
                                val p1 = md.getParameter(1)
                                val p1Type = r.resolveTypeFqn(p1.type)?.replace('$', '.')
                                if (p1Type == "net.minecraft.entity.Entity.PositionUpdater") {
                                    val p1Name = p1.nameAsString
                                    val p1Used = md.body.map { body ->
                                        body.findAll(NameExpr::class.java).any { it.nameAsString == p1Name }
                                    }.orElse(true)
                                    if (!p1Used) {
                                        for (lit in matchingLits) {
                                            if (lit.value == updDesc1201) lit.setString(updDesc1192)
                                        }
                                        md.parameters.removeAt(1)
                                        hitRules.add("fabric.b1201.entity-and-block-api")
                                    }
                                }
                            }
                        }
                    }
                    // 7d. @Shadow method renames (e.g. ServerPlayerEntity.getServerWorld() -> getWorld())
                    if (md.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" }) {
                        val oldName = md.nameAsString
                        val arity = md.parameters.size
                        val mappedNames = targets.map { tgt ->
                            resolveRenamedMixinMethod(tgt, oldName, arity, r, table, projectHierarchy)
                        }
                        val unique = mappedNames.distinct()
                        val newName = if (unique.size == 1) unique[0] else null
                        if (newName != null && newName != oldName) {
                            val hasConflict = td.members.filterIsInstance<MethodDeclaration>()
                                .any { it !== md && it.nameAsString == newName && it.parameters.size == arity }
                            if (!hasConflict) {
                                md.setName(newName)
                                for (mc in td.findAll(MethodCallExpr::class.java)) {
                                    if (mc.nameAsString == oldName && mc.arguments.size == arity &&
                                        (mc.scope.isEmpty || mc.scope.get() is ThisExpr)
                                    ) {
                                        mc.setName(newName)
                                    }
                                }
                                hitRules.add("fabric.b1201.entity-and-block-api")
                            }
                        }
                    }
                }
                for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                    if (fd.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                    for (v in fd.variables) {
                        val oldField = v.nameAsString
                        val mappedFields = targets.map { tgt ->
                            val cleanTgt = tgt.replace('$', '.')
                            RENAMED_FIELDS_1201_TO_1192[cleanTgt to oldField]
                                ?: (table.lookupField(cleanTgt, oldField, projectHierarchy) as? Fabric1201To1192MappingTable.MemberLookup.Renamed)?.targetName
                        }
                        val unique = mappedFields.distinct()
                        val mapped = if (unique.size == 1) unique[0] else null
                        if (mapped != null && mapped != oldField) {
                            v.setName(mapped)
                            for (fa in td.findAll(FieldAccessExpr::class.java)) {
                                if (fa.nameAsString == oldField && fa.scope is ThisExpr) fa.setName(mapped)
                            }
                            hitRules.add("fabric.b1201.entity-and-block-api")
                        }
                    }
                }
            }

            // === PHASE C: Collect-then-apply SDK Yarn 1.20.1 -> Yarn 1.19.2 member/override/mixin renames ===
            val pendingMethodRenames = mutableListOf<Pair<MethodCallExpr, String>>()
            val pendingFieldRenames = mutableListOf<Pair<FieldAccessExpr, String>>()
            val pendingOverrideRenames = mutableListOf<Pair<MethodDeclaration, String>>()

            if (table.yarn1201To1192Method.isNotEmpty()) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val scopeOpt = mc.scope
                    val ownerFqn = if (scopeOpt.isPresent) {
                        r.resolveExprType(scopeOpt.get())
                    } else {
                        val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                        if (td != null) r.resolveMixinTargets(td).firstOrNull() ?: r.resolveTypeName(td.nameAsString, mc) else null
                    } ?: continue
                    when (val res = table.lookupMethod(ownerFqn, mc.nameAsString, mc.arguments.size, projectHierarchy)) {
                        is Fabric1201To1192MappingTable.MemberLookup.Renamed -> {
                            pendingMethodRenames.add(mc to res.targetName)
                            hitRules.add("fabric.b1201.yarn-member-rename")
                        }
                        is Fabric1201To1192MappingTable.MemberLookup.Ambiguous -> {
                            refuse(
                                "fabric.b1201.yarn-member-rename",
                                mc.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Ambiguous Yarn 1.20.1->1.19.2 overload for '${res.owner}.${res.member}' (arity ${mc.arguments.size}); refusing to guess.",
                            )
                        }
                        else -> Unit
                    }
                }
            }

            if (table.yarn1201To1192Field.isNotEmpty()) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    val ownerFqn = r.resolveExprType(fa.scope) ?: continue
                    when (val res = table.lookupField(ownerFqn, fa.nameAsString, projectHierarchy)) {
                        is Fabric1201To1192MappingTable.MemberLookup.Renamed -> {
                            pendingFieldRenames.add(fa to res.targetName)
                            hitRules.add("fabric.b1201.yarn-member-rename")
                        }
                        is Fabric1201To1192MappingTable.MemberLookup.Ambiguous -> {
                            refuse(
                                "fabric.b1201.yarn-member-rename",
                                fa.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Ambiguous Yarn 1.20.1->1.19.2 field mapping for '${res.owner}.${res.member}'; refusing to guess.",
                            )
                        }
                        else -> Unit
                    }
                }
            }

            if (table.yarn1201To1192Method.isNotEmpty()) {
                for (md in cu.findAll(MethodDeclaration::class.java).toList()) {
                    val td = md.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                    val directSupers = directSuperTypes(td, r)
                    if (directSupers.isEmpty()) continue
                    when (val res = table.lookupOverride(directSupers, md.nameAsString, md.parameters.size, projectHierarchy)) {
                        is Fabric1201To1192MappingTable.MemberLookup.Renamed -> {
                            pendingOverrideRenames.add(md to res.targetName)
                            hitRules.add("fabric.b1201.yarn-member-rename")
                        }
                        is Fabric1201To1192MappingTable.MemberLookup.Ambiguous -> {
                            refuse(
                                "fabric.b1201.yarn-member-rename",
                                md.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Ambiguous Yarn 1.20.1->1.19.2 override for '${res.owner}.${res.member}' (arity ${md.parameters.size}); refusing to guess.",
                            )
                        }
                        else -> Unit
                    }
                }
            }

            for ((mc, tgt) in pendingMethodRenames) mc.setName(tgt)
            for ((fa, tgt) in pendingFieldRenames) fa.setName(tgt)
            for ((md, tgt) in pendingOverrideRenames) md.setName(tgt)

            // Mixin descriptor remapping inside @Mixin classes
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val mixinTargets = r.resolveMixinTargets(td)
                if (mixinTargets.isEmpty()) continue
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    if (ann.nameAsString.substringAfterLast('.') !in MIXIN_ANNOTATION_NAMES) continue
                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                        val remapped = table.remapDescriptorString(lit.value, combinedClassMap)
                        if (remapped != lit.value) {
                            lit.setString(remapped)
                            hitRules.add("fabric.b1201.yarn-member-rename")
                        }
                    }
                }
            }

            // === PHASE D: Atomic type & import rewrites (including static & wildcard imports) ===
            val wildcardTargetImports = linkedSetOf<String>()
            val hasWildcards = cu.imports.any { !it.isStatic && it.isAsterisk }
            if (hasWildcards) {
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.scope.isPresent) continue
                    val resolved = r.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    val mapped = combinedClassMap[resolved] ?: continue
                    if (mapped != resolved) wildcardTargetImports.add(mapped)
                }
                for (ne in cu.findAll(NameExpr::class.java)) {
                    val resolved = r.resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
                    val mapped = combinedClassMap[resolved] ?: continue
                    if (mapped != resolved) wildcardTargetImports.add(mapped)
                }
            }

            val importedTargets = linkedSetOf<String>()
            if (needUtilRegistryImport) importedTargets.add("net.minecraft.util.registry.Registry")
            importedTargets.addAll(wildcardTargetImports)
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                importedTargets.add(combinedClassMap[fqn] ?: fqn)
            }
            if (r.rewriteTypeReferences(combinedClassMap, importedTargets) > 0) {
                hitRules.add("fabric.b1201.class-renames")
            }

            if (needUtilRegistryImport) ensureImport(cu, "net.minecraft.util.registry.Registry")
            for (wt in wildcardTargetImports) {
                ensureImport(cu, wt)
                hitRules.add("fabric.b1201.class-renames")
            }
            for (imp in cu.imports.toList()) {
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (imp.isStatic) {
                    if (imp.isAsterisk) {
                        val mappedOwner = combinedClassMap[fqn]
                        if (mappedOwner != null && mappedOwner != fqn) {
                            imp.setName(mappedOwner)
                            hitRules.add("fabric.b1201.class-renames")
                        }
                        continue
                    }
                    val owner = fqn.substringBeforeLast('.', "")
                    val member = fqn.substringAfterLast('.')
                    when (owner) {
                        "net.minecraft.registry.Registries" -> {
                            if (member in SUPPORTED_1192_REGISTRY_FIELDS) {
                                imp.setName("net.minecraft.util.registry.Registry.$member")
                                hitRules.add("fabric.b1201.registries-to-registry")
                            } else {
                                refuse(
                                    "fabric.b1201.refuse-unsupported-1201-feature",
                                    line,
                                    "[NON_LOSSLESS_FEATURE] Static import Registries.$member does not exist as a static Registry field on Fabric 1.19.2.",
                                )
                            }
                        }
                        "net.minecraft.registry.RegistryKeys" -> {
                            val targetKey = SUPPORTED_1192_REGISTRY_KEY_FIELDS[member]
                            if (targetKey != null) {
                                imp.setName("net.minecraft.util.registry.Registry.$targetKey")
                                for (ne in cu.findAll(NameExpr::class.java)) {
                                    if (ne.nameAsString == member && !r.hasDeclaredVariable(ne, member)) {
                                        ne.setName(targetKey)
                                    }
                                }
                                hitRules.add("fabric.b1201.registry-keys-to-registry")
                            } else {
                                refuse(
                                    "fabric.b1201.refuse-unsupported-1201-feature",
                                    line,
                                    "[NON_LOSSLESS_FEATURE] Static import RegistryKeys.$member has no verified 1.19.2 Registry.*_KEY equivalent.",
                                )
                            }
                        }
                        else -> {
                            val mappedOwner = combinedClassMap[owner]
                            if (mappedOwner != null && mappedOwner != owner) {
                                imp.setName("$mappedOwner.$member")
                                hitRules.add("fabric.b1201.class-renames")
                            }
                        }
                    }
                    continue
                }
                if (imp.isAsterisk) continue
                if (fqn == "net.minecraft.registry.Registries" &&
                    cu.findAll(FieldAccessExpr::class.java).none { r.resolveStaticTypeExpr(it.scope)?.replace('$', '.') == fqn } &&
                    cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "Registries" }
                ) {
                    imp.remove()
                    continue
                }
                if (fqn == "net.minecraft.registry.RegistryKeys" &&
                    cu.findAll(FieldAccessExpr::class.java).none { r.resolveStaticTypeExpr(it.scope)?.replace('$', '.') == fqn } &&
                    cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "RegistryKeys" }
                ) {
                    imp.remove()
                    continue
                }
                val mapped = combinedClassMap[fqn]
                if (mapped != null && mapped != fqn) {
                    if (cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == mapped }) {
                        imp.remove()
                    } else {
                        imp.setName(mapped)
                    }
                    hitRules.add("fabric.b1201.class-renames")
                }
            }

            if (hitRules.isNotEmpty()) {
                for (ruleId in hitRules) {
                    changes.add(Change(file, 1, "Backport Fabric 1.20.1 -> 1.19.2 rule $ruleId", file.fileName.toString(), ruleId, Confidence.HIGH, ruleId))
                    execution.match(ruleId, file, 1).accept()
                }
                if (file !in refusedFiles) {
                    pendingWrites[file.toAbsolutePath().normalize()] = cu.toString()
                }
            }
        }
        val passResult = execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        return sdk.stage(passResult.relativeLocations(root), pendingWrites, analyze)
    }

    /** One concrete method has exactly one HEAD. No slices, shifts, ordinals or computed counts. */
    private fun isSingleHead(
        inject: NormalAnnotationExpr,
        resolver: Fabric1201To1192AstResolver,
        info: Fabric1201To1192ProjectLayout.ProjectInfo,
    ): Boolean {
        val arguments = inject.pairs.associate { it.nameAsString to it.value }
        if (arguments.size != inject.pairs.size) return false
        for ((key, value) in arguments) {
            when (key) {
                "method", "at" -> Unit
                "require", "expect", "allow" -> if (!value.isIntegerLiteralExpr || value.asIntegerLiteralExpr().value != "1") return false
                "cancellable" -> if (!value.isBooleanLiteralExpr) return false
                else -> return false
            }
        }
        if ("require" !in arguments && info.mixinDeclarations.any { !it.singleInjectionAllowed }) return false
        val at = arguments["at"] as? AnnotationExpr ?: return false
        if (resolver.resolveTypeName(at.nameAsString, at) != AT) return false
        val point = when (at) {
            is SingleMemberAnnotationExpr -> at.memberValue
            is NormalAnnotationExpr -> at.pairs.singleOrNull()?.takeIf { it.nameAsString == "value" }?.value
            else -> null
        }
        return (point as? StringLiteralExpr)?.value == "HEAD"
    }

    /** The legacy constructor reads its receiver twice. Never duplicate a call or a field read. */
    private fun isLocalRead(name: NameExpr, resolver: Fabric1201To1192AstResolver, type: String): Boolean {
        var child: com.github.javaparser.ast.Node = name
        while (true) {
            val parent = child.parentNode.orElse(null) ?: return false
            when (parent) {
                is BlockStmt -> for (statement in parent.statements.takeWhile { it !== child }) {
                    val declaration = (statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
                    val local = declaration.variables.firstOrNull { it.nameAsString == name.nameAsString } ?: continue
                    return resolver.resolveTypeFqn(local.type) == type
                }
                is MethodDeclaration -> return parent.parameters.any {
                    it.nameAsString == name.nameAsString && resolver.resolveTypeFqn(it.type) == type
                }
                is ObjectCreationExpr, is TypeDeclaration<*>, is LambdaExpr -> return false
            }
            child = parent
        }
    }

    private fun extractZeroArgLambdaExpr(lambda: LambdaExpr): Expression? {
        val body = lambda.body
        if (body is ExpressionStmt) return body.expression
        if (body is BlockStmt && body.statements.size == 1) {
            val single = body.statements[0]
            if (single is ReturnStmt && single.expression.isPresent) return single.expression.get()
        }
        return null
    }

    private fun directSuperTypes(td: TypeDeclaration<*>, r: Fabric1201To1192AstResolver): List<String> {
        val supers = when (td) {
            is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration -> td.extendedTypes + td.implementedTypes
            is com.github.javaparser.ast.body.RecordDeclaration -> td.implementedTypes.toList()
            is com.github.javaparser.ast.body.EnumDeclaration -> td.implementedTypes.toList()
            else -> emptyList()
        }
        return supers.mapNotNull { r.resolveTypeFqn(it)?.replace('$', '.') }
    }

    private fun resolveRenamedMixinMethod(
        targetFqn: String,
        methodName: String,
        arity: Int,
        r: Fabric1201To1192AstResolver,
        table: Fabric1201To1192MappingTable,
        projectHierarchy: Map<String, Set<String>>,
    ): String? {
        val cleanTgt = targetFqn.replace('$', '.')
        for ((key, newName) in RENAMED_METHODS_1201_TO_1192) {
            if (key.second == methodName && key.third == arity && r.isSubtypeOrEqual(cleanTgt, setOf(key.first))) {
                return newName
            }
        }
        val looked = table.lookupMethod(cleanTgt, methodName, arity, projectHierarchy)
        return (looked as? Fabric1201To1192MappingTable.MemberLookup.Renamed)?.targetName
    }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }) {
            cu.addImport(fqn)
        }
    }
}
