package com.modporter.rules.fabric1192to1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Type-safe JavaParser AST migration pass for Yarn Fabric 1.19.2 -> 1.20.1.
 * Every rewrite checks lexical resolution + target SDK contracts and refuses
 * unproven/ambiguous features instead of guessing fallbacks.
 */
internal class Fabric1192TypedApiPass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.20.1 Typed Java API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "fabric1192.class-renames",
        "fabric1192.registry-move",
        "fabric1192.joml-math",
        "fabric1192.material-to-mapcolor",
        "fabric1192.entity-world",
        "fabric1192.item-group",
    )

    companion object {
        /** Static registry instance fields moved from `Registry.*` to `Registries.*` in 1.19.3/1.20.1 Yarn. */
        val REGISTRIES_FIELDS = setOf(
            "REGISTRIES", "GAME_EVENT", "SOUND_EVENT", "FLUID", "STATUS_EFFECT", "BLOCK", "ENCHANTMENT",
            "ENTITY_TYPE", "ITEM", "POTION", "PARTICLE_TYPE", "BLOCK_ENTITY_TYPE",
            "PAINTING_VARIANT", "CUSTOM_STAT", "CHUNK_STATUS", "RULE_TEST", "POS_RULE_TEST",
            "SCREEN_HANDLER", "RECIPE_TYPE", "RECIPE_SERIALIZER", "ATTRIBUTE", "STAT_TYPE",
            "VILLAGER_TYPE", "VILLAGER_PROFESSION", "POINT_OF_INTEREST_TYPE", "MEMORY_MODULE_TYPE",
            "SENSOR_TYPE", "SCHEDULE", "ACTIVITY", "LOOT_POOL_ENTRY_TYPE", "LOOT_FUNCTION_TYPE",
            "LOOT_CONDITION_TYPE", "LOOT_NUMBER_PROVIDER_TYPE", "LOOT_NBT_PROVIDER_TYPE",
            "LOOT_SCORE_PROVIDER_TYPE", "COMMAND_ARGUMENT_TYPE", "STRUCTURE_PIECE",
            "STRUCTURE_TYPE", "STRUCTURE_PLACEMENT", "STRUCTURE_POOL_ELEMENT",
            "STRUCTURE_PROCESSOR", "CAT_VARIANT", "FROG_VARIANT", "BANNER_PATTERN",
            "INSTRUMENT", "DECORATED_POT_PATTERN", "FEATURE", "CARVER", "PLACEMENT_MODIFIER_TYPE",
            "BIOME_SOURCE", "CHUNK_GENERATOR", "MATERIAL_CONDITION", "MATERIAL_RULE",
            "DENSITY_FUNCTION_TYPE", "FLOAT_PROVIDER_TYPE", "INT_PROVIDER_TYPE",
            "HEIGHT_PROVIDER_TYPE", "BLOCK_PREDICATE_TYPE", "FOLIAGE_PLACER_TYPE",
            "TRUNK_PLACER_TYPE", "ROOT_PLACER_TYPE", "TREE_DECORATOR_TYPE",
            "FEATURE_SIZE_TYPE", "BLOCK_STATE_PROVIDER_TYPE", "POSITION_SOURCE_TYPE",
        )

        /** Static registry key fields moved from `Registry.<NAME>_KEY` to `RegistryKeys.<NAME>`. */
        val REGISTRY_KEYS_FIELDS = setOf(
            "ACTIVITY", "ATTRIBUTE", "BANNER_PATTERN", "BIOME", "BIOME_SOURCE", "BLOCK",
            "BLOCK_ENTITY_TYPE", "BLOCK_PREDICATE_TYPE", "BLOCK_STATE_PROVIDER_TYPE", "CARVER",
            "CAT_VARIANT", "CHAT_TYPE", "CHUNK_GENERATOR", "CHUNK_GENERATOR_SETTINGS", "CHUNK_STATUS",
            "COMMAND_ARGUMENT_TYPE", "CONFIGURED_CARVER", "CONFIGURED_FEATURE", "CUSTOM_STAT",
            "DAMAGE_TYPE", "DECORATED_POT_PATTERN", "DENSITY_FUNCTION", "DENSITY_FUNCTION_TYPE",
            "DIMENSION", "DIMENSION_TYPE", "ENCHANTMENT", "ENTITY_TYPE", "FEATURE", "FEATURE_SIZE_TYPE",
            "FLAT_LEVEL_GENERATOR_PRESET", "FLOAT_PROVIDER_TYPE", "FLUID", "FOLIAGE_PLACER_TYPE",
            "FROG_VARIANT", "GAME_EVENT", "HEIGHT_PROVIDER_TYPE", "INSTRUMENT", "INT_PROVIDER_TYPE",
            "ITEM", "ITEM_GROUP", "LOOT_CONDITION_TYPE", "LOOT_FUNCTION_TYPE", "LOOT_NBT_PROVIDER_TYPE",
            "LOOT_NUMBER_PROVIDER_TYPE", "LOOT_POOL_ENTRY_TYPE", "LOOT_SCORE_PROVIDER_TYPE",
            "MATERIAL_CONDITION", "MATERIAL_RULE", "MEMORY_MODULE_TYPE", "NOISE_PARAMETERS",
            "PAINTING_VARIANT", "PARTICLE_TYPE", "PLACED_FEATURE", "PLACEMENT_MODIFIER_TYPE",
            "POINT_OF_INTEREST_TYPE", "POSITION_SOURCE_TYPE", "POS_RULE_TEST", "POTION",
            "PROCESSOR_LIST", "RECIPE_SERIALIZER", "RECIPE_TYPE", "ROOT_PLACER_TYPE", "RULE_TEST",
            "SCHEDULE", "SCREEN_HANDLER", "SENSOR_TYPE", "SOUND_EVENT", "STAT_TYPE", "STATUS_EFFECT",
            "STRUCTURE", "STRUCTURE_PIECE", "STRUCTURE_PLACEMENT", "STRUCTURE_POOL_ELEMENT",
            "STRUCTURE_PROCESSOR", "STRUCTURE_SET", "STRUCTURE_TYPE", "TEMPLATE_POOL",
            "TREE_DECORATOR_TYPE", "TRUNK_PLACER_TYPE", "VILLAGER_PROFESSION", "VILLAGER_TYPE",
            "WORLD", "WORLD_PRESET",
        )

        private val REGISTRY_KEY_SPECIAL_RENAMES = mapOf(
            "NOISE_KEY" to "NOISE_PARAMETERS",
        )

        private val ROTATION_AXES = setOf(
            "POSITIVE_X", "NEGATIVE_X", "POSITIVE_Y", "NEGATIVE_Y", "POSITIVE_Z", "NEGATIVE_Z"
        )

        private val MATERIAL_STATE_PREDICATES = setOf(
            "isLiquid", "isReplaceable", "isSolid", "blocksMovement", "isBurnable", "getPistonBehavior"
        )

        private data class MaterialProfile(
            val mapColor: String,
            val liquid: Boolean = false,
            val noCollision: Boolean = false,
            val replaceable: Boolean = false,
            val burnable: Boolean = false,
            val solid: Boolean? = null,
            val pistonBehavior: String? = null,
        )

        /** Exact semantic mapping of vanilla 1.19.2 Material constants to 1.20.1 Block/Settings properties. */
        private val MATERIAL_PROFILES = mapOf(
            "AIR" to MaterialProfile("CLEAR", noCollision = true, replaceable = true, solid = false),
            "STRUCTURE_VOID" to MaterialProfile("CLEAR", noCollision = true, replaceable = true, solid = false),
            "PORTAL" to MaterialProfile("CLEAR", noCollision = true, pistonBehavior = "BLOCK"),
            "CARPET" to MaterialProfile("WHITE", noCollision = true, burnable = true, pistonBehavior = "DESTROY"),
            "PLANT" to MaterialProfile("DARK_GREEN", noCollision = true, burnable = true, pistonBehavior = "DESTROY"),
            "UNDERWATER_PLANT" to MaterialProfile("WATER_BLUE", noCollision = true, pistonBehavior = "DESTROY"),
            "REPLACEABLE_PLANT" to MaterialProfile("DARK_GREEN", noCollision = true, replaceable = true, burnable = true, pistonBehavior = "DESTROY"),
            "NETHER_SHOOTS" to MaterialProfile("DARK_GREEN", noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "REPLACEABLE_UNDERWATER_PLANT" to MaterialProfile("WATER_BLUE", noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "WATER" to MaterialProfile("WATER_BLUE", liquid = true, noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "BUBBLE_COLUMN" to MaterialProfile("WATER_BLUE", liquid = true, noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "LAVA" to MaterialProfile("BRIGHT_RED", liquid = true, noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "SNOW_LAYER" to MaterialProfile("WHITE", noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "FIRE" to MaterialProfile("CLEAR", noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "DECORATION" to MaterialProfile("CLEAR", noCollision = true, pistonBehavior = "DESTROY"),
            "COBWEB" to MaterialProfile("WHITE_GRAY", noCollision = true, pistonBehavior = "DESTROY"),
            "SCULK" to MaterialProfile("BLACK"),
            "REDSTONE_LAMP" to MaterialProfile("CLEAR"),
            "ORGANIC_PRODUCT" to MaterialProfile("TERRACOTTA_LIGHT_GRAY"),
            "SOIL" to MaterialProfile("DIRT_BROWN"),
            "SOLID_ORGANIC" to MaterialProfile("PALE_GREEN"),
            "DENSE_ICE" to MaterialProfile("PALE_PURPLE"),
            "AGGREGATE" to MaterialProfile("PALE_YELLOW"),
            "SPONGE" to MaterialProfile("YELLOW"),
            "SHULKER_BOX" to MaterialProfile("PURPLE"),
            "WOOD" to MaterialProfile("OAK_TAN", burnable = true),
            "NETHER_WOOD" to MaterialProfile("OAK_TAN"),
            "BAMBOO_SAPLING" to MaterialProfile("OAK_TAN", noCollision = true, burnable = true, pistonBehavior = "DESTROY"),
            "BAMBOO" to MaterialProfile("OAK_TAN", burnable = true, pistonBehavior = "DESTROY"),
            "WOOL" to MaterialProfile("WHITE_GRAY", burnable = true),
            "TNT" to MaterialProfile("BRIGHT_RED", burnable = true),
            "LEAVES" to MaterialProfile("DARK_GREEN", burnable = true, pistonBehavior = "DESTROY"),
            "GLASS" to MaterialProfile("CLEAR"),
            "ICE" to MaterialProfile("PALE_PURPLE"),
            "CACTUS" to MaterialProfile("DARK_GREEN", pistonBehavior = "DESTROY"),
            "STONE" to MaterialProfile("STONE_GRAY"),
            "METAL" to MaterialProfile("IRON_GRAY"),
            "SNOW_BLOCK" to MaterialProfile("WHITE"),
            "REPAIR_STATION" to MaterialProfile("IRON_GRAY", pistonBehavior = "BLOCK"),
            "BARRIER" to MaterialProfile("CLEAR", pistonBehavior = "BLOCK"),
            "PISTON" to MaterialProfile("STONE_GRAY", pistonBehavior = "BLOCK"),
            "MOSS_BLOCK" to MaterialProfile("GREEN", pistonBehavior = "DESTROY"),
            "GOURD" to MaterialProfile("DARK_GREEN", pistonBehavior = "DESTROY"),
            "EGG" to MaterialProfile("DARK_GREEN", pistonBehavior = "DESTROY"),
            "CAKE" to MaterialProfile("CLEAR", pistonBehavior = "DESTROY"),
            "AMETHYST" to MaterialProfile("PURPLE"),
            "POWDER_SNOW" to MaterialProfile("WHITE", noCollision = true, pistonBehavior = "DESTROY"),
            "FROGSPAWN" to MaterialProfile("WATER_BLUE", noCollision = true, pistonBehavior = "DESTROY"),
            "FROGLIGHT" to MaterialProfile("CLEAR"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode != Fabric1192ProjectLayout.MappingMode.YARN) {
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val classRenames = sdk.classRenames
        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        val sourceSolver = sdk.createSourceSolver(info)
        val hasSolver = sourceSolver != null
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)
        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result
            .orElseThrow { IllegalStateException("Failed to parse expression: $src") }

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val res = parser.parse(file)
            if (!res.isSuccessful || res.result.isEmpty) {
                val msg = res.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric1192.class-renames", file, 1, "[NON_LOSSLESS_FEATURE] Failed to parse Java source: $msg"))
                continue
            }
            parsed[file] = res.result.get()
        }
        val allTypes = Fabric1192AstResolver.collectProjectTypes(parsed)
        val itemGroupModifiedFiles = linkedSetOf<Path>()

        // Project-wide FabricItemGroupBuilder + Item.Settings.group(...) migration
        Fabric1192ItemGroupRewriter.rewriteProject(
            root = root,
            parsed = parsed,
            allTypes = allTypes,
            sourceSolver = sourceSolver,
            hasSolver = hasSolver,
            sdk = sdk,
            parser = parser,
            changes = changes,
            refusals = refusals,
            accepted = accepted,
            modifiedFiles = itemGroupModifiedFiles,
        )

        for ((file, cu) in parsed) {
            var modified = file in itemGroupModifiedFiles
            val resolver = Fabric1192AstResolver(
                cu = cu,
                allTypes = allTypes,
                typeSolver = sourceSolver,
                symbolSolverActive = hasSolver,
            )
            val importsToAdd = linkedSetOf<String>()
            val importsToRemove = linkedSetOf<String>()

            fun mark(ruleId: String, line: Int, desc: String, before: String, after: String) {
                modified = true
                accepted.add(ruleId)
                changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
            }

            // 1. Rule: fabric1192.material-to-mapcolor
            //    1a. FabricBlockSettings.of(Material.X [, color]) & AbstractBlock.Settings.of(Material.X [, color])
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "of" || call.arguments.size !in 1..2) continue
                val scope = call.scope.orElse(null) ?: continue
                val ownerFqn = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') ?: continue
                val isFabricSettings = ownerFqn == "net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings"
                val isAbstractSettings = ownerFqn == "net.minecraft.block.AbstractBlock.Settings"
                if (!isFabricSettings && !isAbstractSettings) continue

                val arg0 = call.arguments[0]
                if (arg0 !is FieldAccessExpr) continue
                val matOwner = resolver.resolveStaticTypeExpr(arg0.scope)?.replace('$', '.')
                if (matOwner != "net.minecraft.block.Material") continue
                val matName = arg0.nameAsString
                val profile = MATERIAL_PROFILES[matName]
                if (profile == null) {
                    refusals.add(
                        RuleRefusal(
                            "fabric1192.material-to-mapcolor",
                            file,
                            call.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] No verified 1.20.1 MapColor/property mapping for Material.$matName"
                        )
                    )
                    continue
                }
                val mapColorExpr = if (call.arguments.size == 2) {
                    call.arguments[1].toString()
                } else {
                    val targetIndex = sdk.targetIndex
                    if (targetIndex != null && !targetIndex.hasField("net.minecraft.block.MapColor", profile.mapColor)) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.material-to-mapcolor",
                                file,
                                call.begin.map { it.line }.orElse(1),
                                "[MISSING_TARGET_SDK] Target SDK MapColor missing field '${profile.mapColor}' for Material.$matName"
                            )
                        )
                        continue
                    }
                    val hasMapColorSafe = resolver.isSimpleNameSafeAt(call, "MapColor", "net.minecraft.block.MapColor", willImportTarget = true)
                    if (hasMapColorSafe) {
                        importsToAdd.add("net.minecraft.block.MapColor")
                        "MapColor.${profile.mapColor}"
                    } else {
                        "net.minecraft.block.MapColor.${profile.mapColor}"
                    }
                }
                val flags = buildList {
                    if (profile.liquid) add(".liquid()")
                    if (profile.noCollision) add(".noCollision()")
                    if (profile.replaceable) add(".replaceable()")
                    if (profile.burnable) add(".burnable()")
                    if (profile.solid == false) add(".nonOpaque()")
                    if (profile.pistonBehavior != null) {
                        val pbSafe = resolver.isSimpleNameSafeAt(call, "PistonBehavior", "net.minecraft.block.piston.PistonBehavior", willImportTarget = true)
                        val pbRef = if (pbSafe) {
                            importsToAdd.add("net.minecraft.block.piston.PistonBehavior")
                            "PistonBehavior.${profile.pistonBehavior}"
                        } else {
                            "net.minecraft.block.piston.PistonBehavior.${profile.pistonBehavior}"
                        }
                        add(".pistonBehavior($pbRef)")
                    }
                }.joinToString("")
                val replacementSrc = "${scope}.create().mapColor($mapColorExpr)$flags"
                val before = call.toString()
                val line = call.begin.map { it.line }.orElse(1)
                call.replace(parseExpr(replacementSrc))
                mark(
                    "fabric1192.material-to-mapcolor",
                    line,
                    "Replace removed Material.$matName with 1.20.1 Settings.create().mapColor($mapColorExpr)$flags",
                    before,
                    replacementSrc,
                )
            }

            //    1b. state.getMaterial().isLiquid()/isReplaceable()/isSolid()/blocksMovement()/isBurnable()/getPistonBehavior()
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val methodName = call.nameAsString
                if (methodName !in MATERIAL_STATE_PREDICATES || call.arguments.isNotEmpty()) continue
                val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString != "getMaterial" || inner.arguments.isNotEmpty()) continue
                val stateExpr = inner.scope.orElse(null) ?: continue
                val stateType = resolver.resolveExprType(stateExpr)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(stateType, setOf("net.minecraft.block.BlockState", "net.minecraft.block.AbstractBlock.AbstractBlockState"))) continue
                val targetIndex = sdk.targetIndex
                if (targetIndex != null &&
                    !targetIndex.hasMethod("net.minecraft.block.AbstractBlock\$AbstractBlockState", methodName) &&
                    !targetIndex.hasMethod("net.minecraft.block.BlockState", methodName)
                ) continue
                val line = call.begin.map { it.line }.orElse(1)
                val before = call.toString()
                val repl = MethodCallExpr(stateExpr.clone(), methodName)
                call.replace(repl)
                mark(
                    "fabric1192.material-to-mapcolor",
                    line,
                    "Migrate BlockState.getMaterial().$methodName() -> BlockState.$methodName()",
                    before,
                    repl.toString(),
                )
            }

            //    1c. state.getMaterial() == Material.AIR / != Material.AIR -> state.isAir() / !state.isAir()
            for (bin in cu.findAll(BinaryExpr::class.java).toList()) {
                if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                val pairs = listOf(bin.left to bin.right, bin.right to bin.left)
                for ((candCall, candMat) in pairs) {
                    if (candCall !is MethodCallExpr || candCall.nameAsString != "getMaterial" || candCall.arguments.isNotEmpty()) continue
                    if (candMat !is FieldAccessExpr || candMat.nameAsString != "AIR") continue
                    if (resolver.resolveStaticTypeExpr(candMat.scope)?.replace('$', '.') != "net.minecraft.block.Material") continue
                    val stateExpr = candCall.scope.orElse(null) ?: continue
                    val stateType = resolver.resolveExprType(stateExpr)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(stateType, setOf("net.minecraft.block.BlockState", "net.minecraft.block.AbstractBlock.AbstractBlockState"))) continue
                    val isAirCall = MethodCallExpr(stateExpr.clone(), "isAir")
                    val repl: Expression = if (bin.operator == BinaryExpr.Operator.NOT_EQUALS) {
                        UnaryExpr(isAirCall, UnaryExpr.Operator.LOGICAL_COMPLEMENT)
                    } else isAirCall
                    val line = bin.begin.map { it.line }.orElse(1)
                    val before = bin.toString()
                    bin.replace(repl)
                    mark(
                        "fabric1192.material-to-mapcolor",
                        line,
                        "Migrate BlockState.getMaterial() ${bin.operator.asString()} Material.AIR -> $repl",
                        before,
                        repl.toString(),
                    )
                    break
                }
            }

            // 2. Rule: fabric1192.registry-move (Registry.BLOCK -> Registries.BLOCK, Registry.*_KEY -> RegistryKeys.*)
            var usedRegistriesOrKeys = false
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (ownerFqn != "net.minecraft.util.registry.Registry") continue
                val fieldName = fa.nameAsString
                val targetIndex = sdk.targetIndex
                val wasQualified = fa.scope is FieldAccessExpr
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()

                if (fieldName.endsWith("_KEY")) {
                    val keyField = REGISTRY_KEY_SPECIAL_RENAMES[fieldName] ?: fieldName.removeSuffix("_KEY")
                    val targetValid = if (targetIndex != null) {
                        targetIndex.hasField("net.minecraft.registry.RegistryKeys", keyField)
                    } else {
                        keyField in REGISTRY_KEYS_FIELDS
                    }
                    if (!targetValid) continue
                    val replSrc = if (wasQualified || !resolver.isSimpleNameSafeAt(fa, "RegistryKeys", "net.minecraft.registry.RegistryKeys", willImportTarget = true)) {
                        "net.minecraft.registry.RegistryKeys.$keyField"
                    } else {
                        usedRegistriesOrKeys = true
                        importsToAdd.add("net.minecraft.registry.RegistryKeys")
                        "RegistryKeys.$keyField"
                    }
                    fa.replace(parseExpr(replSrc))
                    mark(
                        "fabric1192.registry-move",
                        line,
                        "Migrate static registry key Registry.$fieldName -> RegistryKeys.$keyField",
                        before,
                        replSrc,
                    )
                } else {
                    val targetValid = if (targetIndex != null) {
                        targetIndex.hasField("net.minecraft.registry.Registries", fieldName)
                    } else {
                        fieldName in REGISTRIES_FIELDS
                    }
                    if (!targetValid) continue
                    val replSrc = if (wasQualified || !resolver.isSimpleNameSafeAt(fa, "Registries", "net.minecraft.registry.Registries", willImportTarget = true)) {
                        "net.minecraft.registry.Registries.$fieldName"
                    } else {
                        usedRegistriesOrKeys = true
                        importsToAdd.add("net.minecraft.registry.Registries")
                        "Registries.$fieldName"
                    }
                    fa.replace(parseExpr(replSrc))
                    mark(
                        "fabric1192.registry-move",
                        line,
                        "Migrate static registry field Registry.$fieldName -> Registries.$fieldName",
                        before,
                        replSrc,
                    )
                }
            }

            // 3. Rule: fabric1192.joml-math (Vec3f.POSITIVE_X.getDegreesQuaternion -> RotationAxis, Vec3f getters/scale/copy, Quaternion.IDENTITY)
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scope = call.scope.orElse(null) ?: continue
                if ((call.nameAsString == "getDegreesQuaternion" || call.nameAsString == "getRadialQuaternion") &&
                    call.arguments.size == 1 && scope is FieldAccessExpr && scope.nameAsString in ROTATION_AXES
                ) {
                    val axisOwner = resolver.resolveStaticTypeExpr(scope.scope)?.replace('$', '.')
                    if (axisOwner == "net.minecraft.util.math.Vec3f") {
                        val axisName = scope.nameAsString
                        val newMethod = if (call.nameAsString == "getDegreesQuaternion") "rotationDegrees" else "rotation"
                        val safeRot = resolver.isSimpleNameSafeAt(call, "RotationAxis", "net.minecraft.util.math.RotationAxis", willImportTarget = true)
                        val rotPrefix = if (safeRot) {
                            importsToAdd.add("net.minecraft.util.math.RotationAxis")
                            "RotationAxis"
                        } else {
                            "net.minecraft.util.math.RotationAxis"
                        }
                        val replSrc = "$rotPrefix.$axisName.$newMethod(${call.arguments[0]})"
                        val line = call.begin.map { it.line }.orElse(1)
                        val before = call.toString()
                        call.replace(parseExpr(replSrc))
                        mark("fabric1192.joml-math", line, "Migrate Vec3f.$axisName.${call.nameAsString} -> RotationAxis.$axisName.$newMethod", before, replSrc)
                        continue
                    }
                }
                val recvType = resolver.resolveExprType(scope)?.replace('$', '.')
                if (recvType == "net.minecraft.util.math.Vec3f") {
                    val line = call.begin.map { it.line }.orElse(1)
                    val before = call.toString()
                    when (call.nameAsString) {
                        "getX", "getY", "getZ" -> if (call.arguments.isEmpty()) {
                            val newName = call.nameAsString.removePrefix("get").lowercase()
                            call.setName(newName)
                            mark("fabric1192.joml-math", line, "Migrate Vec3f.${call.nameAsString}() -> Vector3f.$newName()", before, call.toString())
                        }
                        "scale" -> if (call.arguments.size == 1) {
                            call.setName("mul")
                            mark("fabric1192.joml-math", line, "Migrate Vec3f.scale() -> Vector3f.mul()", before, call.toString())
                        }
                        "copy" -> if (call.arguments.isEmpty()) {
                            val vecRef = if (resolver.isSimpleNameSafeAt(call, "Vector3f", "org.joml.Vector3f", willImportTarget = true)) {
                                importsToAdd.add("org.joml.Vector3f")
                                "Vector3f"
                            } else "org.joml.Vector3f"
                            val replSrc = "new $vecRef($scope)"
                            call.replace(parseExpr(replSrc))
                            mark("fabric1192.joml-math", line, "Migrate Vec3f.copy() -> new Vector3f(...)", before, replSrc)
                        }
                    }
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "IDENTITY") continue
                val owner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (owner != "net.minecraft.util.math.Quaternion") continue
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                val qRef = if (resolver.isSimpleNameSafeAt(fa, "Quaternionf", "org.joml.Quaternionf", willImportTarget = true)) {
                    importsToAdd.add("org.joml.Quaternionf")
                    "Quaternionf"
                } else "org.joml.Quaternionf"
                val replSrc = "new $qRef()"
                fa.replace(parseExpr(replSrc))
                mark("fabric1192.joml-math", line, "Migrate Quaternion.IDENTITY -> new Quaternionf()", before, replSrc)
            }

            // 4. Rule: fabric1192.entity-world (entity.world -> entity.getWorld(), bare world in Entity subclasses -> this.getWorld())
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "world") continue
                if (resolver.resolveStaticTypeExpr(fa.scope) != null) continue
                val recvType = resolver.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.entity.Entity"))) continue
                val parent = fa.parentNode.orElse(null)
                if (parent is AssignExpr && parent.target === fa) {
                    refusals.add(
                        RuleRefusal(
                            "fabric1192.entity-world",
                            file,
                            fa.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Direct write to Entity.world has no 1.20.1 setter; requires explicit refactor."
                        )
                    )
                    continue
                }
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                val repl = MethodCallExpr(fa.scope.clone(), "getWorld")
                fa.replace(repl)
                mark("fabric1192.entity-world", line, "Migrate private Entity.world access to Entity.getWorld()", before, repl.toString())
            }
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (ne.nameAsString != "world") continue
                val parent = ne.parentNode.orElse(null)
                // Only standalone identifier (not `foo.world` name part, which is a SimpleName anyway, and safe if `world.foo`)
                if (!resolver.isInsideEntityTypeOrMixin(ne)) continue
                if (resolver.hasLocalOrParamNamed(ne, "world")) continue
                // Skip if Mixin class declares @Shadow world (Mixin @Shadow can access private fields directly)
                val td = resolver.findEnclosingType(ne)
                val hasShadowWorld = td?.members?.filterIsInstance<com.github.javaparser.ast.body.FieldDeclaration>()?.any { fd ->
                    fd.variables.any { it.nameAsString == "world" }
                } == true
                if (hasShadowWorld) continue
                if (parent is AssignExpr && parent.target === ne) {
                    refusals.add(
                        RuleRefusal(
                            "fabric1192.entity-world",
                            file,
                            ne.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Direct write to inherited Entity.world has no 1.20.1 setter."
                        )
                    )
                    continue
                }
                val line = ne.begin.map { it.line }.orElse(1)
                val before = ne.toString()
                val repl = parseExpr("this.getWorld()")
                ne.replace(repl)
                mark("fabric1192.entity-world", line, "Migrate inherited Entity.world identifier to this.getWorld()", before, "this.getWorld()")
            }

            // 5. Rule: fabric1192.class-renames (table-driven 1-to-1 class renames from class-renames.tsv)
            val targetIndex = sdk.targetIndex
            for (imp in cu.imports.toList()) {
                if (imp.isAsterisk) continue
                val fqn = imp.nameAsString
                if (imp.isStatic) {
                    val owner = fqn.substringBeforeLast('.', "")
                    val member = fqn.substringAfterLast('.')
                    if (owner == "net.minecraft.util.registry.Registry" && member in REGISTRIES_FIELDS) {
                        imp.setName("net.minecraft.registry.Registries.$member")
                        mark("fabric1192.registry-move", imp.begin.map { it.line }.orElse(1), "Migrate static import $fqn -> net.minecraft.registry.Registries.$member", fqn, "net.minecraft.registry.Registries.$member")
                    } else if (owner in classRenames) {
                        val targetOwner = classRenames[owner]!!
                        if (!isTargetClassPresent(targetOwner, targetIndex)) continue
                        imp.setName("$targetOwner.$member")
                        val ruleId = ruleIdForRename(owner)
                        mark(ruleId, imp.begin.map { it.line }.orElse(1), "Migrate static import $fqn -> $targetOwner.$member", fqn, "$targetOwner.$member")
                    }
                    continue
                }
                val target = classRenames[fqn]
                if (target != null) {
                    if (!isTargetClassPresent(target, targetIndex)) {
                        refusals.add(
                            RuleRefusal(
                                ruleIdForRename(fqn),
                                file,
                                imp.begin.map { it.line }.orElse(1),
                                "[MISSING_TARGET_SDK] Target SDK missing mapped class '$target' for '$fqn'."
                            )
                        )
                        continue
                    }
                    val ruleId = ruleIdForRename(fqn)
                    if (fqn == "net.minecraft.util.registry.Registry" && usedRegistriesOrKeys && !stillReferencesRegistry(cu, resolver)) {
                        importsToRemove.add(fqn)
                        mark(ruleId, imp.begin.map { it.line }.orElse(1), "Remove unused $fqn import after Registries/RegistryKeys migration", fqn, "(removed)")
                    } else if (fqn == "net.minecraft.util.math.Vec3f" && !stillReferencesFqn(cu, resolver, fqn)) {
                        importsToRemove.add(fqn)
                        mark(ruleId, imp.begin.map { it.line }.orElse(1), "Remove unused $fqn import after RotationAxis migration", fqn, "(removed)")
                    } else {
                        importsToRemove.add(fqn)
                        importsToAdd.add(target)
                        val oldSimple = fqn.substringAfterLast('.')
                        val newSimple = target.substringAfterLast('.')
                        if (oldSimple != newSimple) {
                            rewriteSimpleTypeName(cu, resolver, fqn, target, ruleId, ::mark)
                        }
                        mark(ruleId, imp.begin.map { it.line }.orElse(1), "Migrate import $fqn -> $target", fqn, target)
                    }
                } else {
                    val nestedMatch = classRenames.entries.firstOrNull { (oldOwner, _) -> fqn.startsWith("$oldOwner.") }
                    if (nestedMatch != null) {
                        val (oldOwner, newOwner) = nestedMatch
                        if (isTargetClassPresent(newOwner, targetIndex)) {
                            val newNested = newOwner + fqn.removePrefix(oldOwner)
                            importsToRemove.add(fqn)
                            importsToAdd.add(newNested)
                            mark(ruleIdForRename(oldOwner), imp.begin.map { it.line }.orElse(1), "Migrate nested import $fqn -> $newNested", fqn, newNested)
                        }
                    } else if (fqn == "net.minecraft.block.Material" && !stillReferencesFqn(cu, resolver, fqn)) {
                        importsToRemove.add(fqn)
                        mark("fabric1192.material-to-mapcolor", imp.begin.map { it.line }.orElse(1), "Remove unused Material import", fqn, "(removed)")
                    }
                }
            }

            // Rewrite fully-qualified type refs for classRenames
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.scope.isEmpty) continue
                val resolved = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                val target = classRenames[resolved] ?: continue
                if (!isTargetClassPresent(target, targetIndex)) continue
                val ruleId = ruleIdForRename(resolved)
                val line = t.begin.map { it.line }.orElse(1)
                val before = t.toString()
                t.replace(resolver.buildQualifiedType(target, t))
                mark(ruleId, line, "Migrate qualified type $resolved -> $target", before, target)
            }

            // Rewrite qualified static expression refs (e.g. `net.minecraft.tag.BlockTags.LOGS`)
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.scope !is FieldAccessExpr) continue
                val resolved = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                val target = classRenames[resolved] ?: continue
                if (!isTargetClassPresent(target, targetIndex)) continue
                val ruleId = ruleIdForRename(resolved)
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                fa.replace(resolver.buildQualifiedExpr(target))
                mark(ruleId, line, "Migrate qualified static type ref $resolved -> $target", before, target)
            }

            // Apply import edits
            for (rm in importsToRemove) {
                cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == rm }
            }
            for (add in importsToAdd) {
                if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == add }) {
                    cu.addImport(add)
                    modified = true
                }
            }

            if (modified && write) {
                file.writeText(cu.toString())
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun isTargetClassPresent(targetFqn: String, targetIndex: Fabric1192SdkContext.BytecodeIndex?): Boolean {
        if (targetIndex == null) return true
        // JOML classes live on Minecraft's external Maven classpath rather than inside minecraft-1.20.1-yarn.jar
        if (targetFqn.startsWith("org.joml.")) return true
        return targetIndex.hasClass(targetFqn)
    }

    private fun ruleIdForRename(sourceFqn: String): String = when {
        sourceFqn.startsWith("net.minecraft.util.registry.") -> "fabric1192.registry-move"
        sourceFqn.startsWith("net.minecraft.util.math.") || sourceFqn == "net.minecraft.client.util.math.Vector3d" -> "fabric1192.joml-math"
        else -> "fabric1192.class-renames"
    }

    private fun rewriteSimpleTypeName(
        cu: CompilationUnit,
        resolver: Fabric1192AstResolver,
        sourceFqn: String,
        targetFqn: String,
        ruleId: String,
        mark: (String, Int, String, String, String) -> Unit,
    ) {
        val targetSimple = targetFqn.substringAfterLast('.')
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.scope.isPresent) continue
            val resolved = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
            if (resolved != sourceFqn) continue
            val line = t.begin.map { it.line }.orElse(1)
            val before = t.nameAsString
            if (resolver.isSimpleNameSafeAt(t, targetSimple, targetFqn, willImportTarget = true)) {
                t.setName(targetSimple)
                mark(ruleId, line, "Rename type $sourceFqn -> $targetFqn", before, targetSimple)
            } else {
                t.replace(resolver.buildQualifiedType(targetFqn, t))
                mark(ruleId, line, "Qualify renamed type $sourceFqn -> $targetFqn due to local name collision", before, targetFqn)
            }
        }
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            val resolved = resolver.resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
            if (resolved != sourceFqn) continue
            val line = ne.begin.map { it.line }.orElse(1)
            val before = ne.nameAsString
            if (resolver.isSimpleNameSafeAt(ne, targetSimple, targetFqn, willImportTarget = true, allowVarCollision = false)) {
                ne.setName(targetSimple)
                mark(ruleId, line, "Rename static type ref $sourceFqn -> $targetFqn", before, targetSimple)
            } else {
                ne.replace(resolver.buildQualifiedExpr(targetFqn))
                mark(ruleId, line, "Qualify renamed static type ref $sourceFqn -> $targetFqn due to local name collision", before, targetFqn)
            }
        }
    }

    private fun stillReferencesFqn(cu: CompilationUnit, resolver: Fabric1192AstResolver, fqn: String): Boolean {
        if (cu.findAll(ClassOrInterfaceType::class.java).any { resolver.resolveTypeFqn(it)?.replace('$', '.') == fqn }) {
            return true
        }
        if (cu.findAll(NameExpr::class.java).any { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') == fqn }) {
            return true
        }
        if (cu.findAll(FieldAccessExpr::class.java).any { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') == fqn }) {
            return true
        }
        return false
    }

    private fun stillReferencesRegistry(cu: CompilationUnit, resolver: Fabric1192AstResolver): Boolean =
        stillReferencesFqn(cu, resolver, "net.minecraft.util.registry.Registry")
}
