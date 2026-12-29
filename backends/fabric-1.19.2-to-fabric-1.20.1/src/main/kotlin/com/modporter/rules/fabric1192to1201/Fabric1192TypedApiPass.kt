package com.modporter.rules.fabric1192to1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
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
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.DoStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.WhileStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.WildcardType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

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
        "fabric1192.math-helper",
        "fabric1192.material-to-mapcolor",
        "fabric1192.sound-event",
        "fabric1192.blockpos-floored",
        "fabric1192.entity-world",
        "fabric1192.living-entity-api",
        "fabric1192.item-group",
        "fabric1192.armor-type",
        "fabric1192.item-renderer",
        "fabric1192.biome-api",
        "fabric1192.block-api",
        "fabric1192.screen-handler",
        "fabric1192.worldgen-structure",
        "fabric1192.loot-context",
        "fabric1192.mixin-accessor-rename",
        "fabric1192.mixin-inject-signature",
        "fabric1192.mixin-lvt-align",
        "fabric1192.damage-source",
        "fabric1192.advancement-predicate",
        "fabric1192.draw-context",
        "fabric1192.entity-packet",
        "fabric1192.network-handler",
        "fabric1192.command-feedback",
        "fabric1192.nullable-import",
        "fabric1192.shader-program",
        "fabric1192.server-translations",
        "fabric1192.tooltip-context",
        "fabric1192.world-api",
        "fabric1192.text-api",
        "fabric1192.recipe-api",
        Fabric1192RecipePredicateRewriter.RULE,
    )

    internal sealed class LvtAlignment {
        object ExactMatch : LvtAlignment()
        data class Insert(val insertAt: Int, val descriptors: List<String>) : LvtAlignment()
        data class Narrow(val narrowed: Map<Int, String>) : LvtAlignment()
        data class Incompatible(val reason: String) : LvtAlignment()
    }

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
            "STRUCTURE_PROCESSOR_LIST_KEY" to "PROCESSOR_LIST",
            "STRUCTURE_POOL_KEY" to "TEMPLATE_POOL",
        )

        private val ROTATION_AXES = setOf(
            "POSITIVE_X", "NEGATIVE_X", "POSITIVE_Y", "NEGATIVE_Y", "POSITIVE_Z", "NEGATIVE_Z"
        )

        /** 1.19.2 nested classes extracted to 1.20.1 top-level classes. */
        private val NESTED_TO_TOP_LEVEL_RENAMES = mapOf(
            "net.minecraft.client.render.model.json.ModelTransformation.Mode" to "net.minecraft.client.render.model.json.ModelTransformationMode",
            "net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket.Flag" to "net.minecraft.network.packet.s2c.play.PositionFlag",
            "net.minecraft.server.world.ChunkHolder.LevelType" to "net.minecraft.server.world.ChunkLevelType",
        )

        /** Fallback set of SoundEvents fields changed from SoundEvent -> RegistryEntry.Reference<SoundEvent> in 1.19.3+ (SDK bytecode is authoritative when present). */
        private val SOUND_EVENT_REFERENCE_FIELDS_FALLBACK = setOf(
            "UI_BUTTON_CLICK",
            "INTENTIONALLY_EMPTY",
        )

        /** Verified 1.19.2 -> 1.20.1 Yarn field renames: (ownerClassFqn, oldField) -> newField. */
        private val RENAMED_FIELDS = mapOf(
            ("net.minecraft.enchantment.Enchantment" to "type") to "target",
            ("net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket" to "entityTypeId") to "entityType",
        )

        private const val LOGIN_ACCESSOR_SIMPLE = "ModPorterLoginHandlerAccessor"
        private const val BIOME_BRIDGE_SIMPLE = "ModPorterBiomeBridge"

        /**
         * Parses the parameter JVM descriptors from a method descriptor such as `(Lfoo/Bar;[ID)Z`.
         */
        internal fun parseMethodParamDescriptors(methodDesc: String): List<String>? {
            if (!methodDesc.startsWith("(")) return null
            val end = methodDesc.indexOf(')')
            if (end < 0) return null
            val out = mutableListOf<String>()
            var i = 1
            while (i < end) {
                val start = i
                while (i < end && methodDesc[i] == '[') i++
                if (i >= end) return null
                when (methodDesc[i]) {
                    'Z', 'B', 'C', 'S', 'I', 'J', 'F', 'D' -> {
                        i++
                        out.add(methodDesc.substring(start, i))
                    }
                    'L' -> {
                        val semi = methodDesc.indexOf(';', i)
                        if (semi < 0 || semi >= end) return null
                        i = semi + 1
                        out.add(methodDesc.substring(start, i))
                    }
                    else -> return null
                }
            }
            return out
        }

        /**
         * Verifies whether a 1.19.2 Mixin `@Inject` target parameter list aligns with a 1.20.1 target
         * method's full parameter descriptor list. Allows ONLY an exact match or a single unique
         * monotonic insertion gap preserving every existing parameter type and order; otherwise returns
         * [LvtAlignment.Incompatible] for explicit refusal.
         */
        internal fun alignFullParamList(expected: List<String>, targetParams: List<String>): LvtAlignment {
            if (expected == targetParams) return LvtAlignment.ExactMatch
            if (expected.size >= targetParams.size) {
                return LvtAlignment.Incompatible(
                    "Mixin @Inject target parameter drift is non-lossless: expected=$expected vs target=$targetParams"
                )
            }
            val delta = targetParams.size - expected.size
            val matches = mutableListOf<Int>()
            for (k in 0..expected.size) {
                if (expected.subList(0, k) == targetParams.subList(0, k) &&
                    expected.subList(k, expected.size) == targetParams.subList(k + delta, targetParams.size)
                ) {
                    matches.add(k)
                }
            }
            return when (matches.size) {
                1 -> {
                    val k = matches.single()
                    LvtAlignment.Insert(k, targetParams.subList(k, k + delta))
                }
                0 -> LvtAlignment.Incompatible(
                    "Mixin @Inject target parameters cannot be losslessly aligned with 1.20.1 signature: expected=$expected vs target=$targetParams"
                )
                else -> LvtAlignment.Incompatible(
                    "Ambiguous Mixin @Inject parameter insertion positions ($matches): expected=$expected vs target=$targetParams"
                )
            }
        }

        /**
         * Verifies whether a 1.19.2 Mixin `LocalCapture` expected local descriptor list aligns with
         * the 1.20.1 target bytecode LVT at the same `INVOKE` offset. Allows ONLY an exact prefix
         * match or a single unique monotonic insertion gap where all captured locals preserve their
         * exact types and relative order; otherwise returns [LvtAlignment.Incompatible] for explicit refusal.
         */
        internal fun alignLocalCaptureLvt(
            expected: List<String>,
            targetLvt: List<String>,
            isStrictSubtype: (String, String) -> Boolean = { _, _ -> false },
        ): LvtAlignment {
            if (expected.isEmpty()) return LvtAlignment.ExactMatch
            if (targetLvt.size >= expected.size && targetLvt.subList(0, expected.size) == expected) {
                return LvtAlignment.ExactMatch
            }
            if (targetLvt.size >= expected.size) {
                val narrowed = linkedMapOf<Int, String>()
                var allCompatible = true
                for (i in expected.indices) {
                    if (expected[i] != targetLvt[i]) {
                        if (isStrictSubtype(targetLvt[i], expected[i])) {
                            narrowed[i] = targetLvt[i]
                        } else {
                            allCompatible = false
                            break
                        }
                    }
                }
                if (allCompatible && narrowed.isNotEmpty()) {
                    return LvtAlignment.Narrow(narrowed)
                }
            }
            var prefix = 0
            while (prefix < expected.size && prefix < targetLvt.size && expected[prefix] == targetLvt[prefix]) {
                prefix++
            }
            val suffix = expected.subList(prefix, expected.size)
            if (suffix.isEmpty()) return LvtAlignment.ExactMatch
            val matches = mutableListOf<Int>()
            for (s in (prefix + 1)..(targetLvt.size - suffix.size)) {
                if (targetLvt.subList(s, s + suffix.size) == suffix) {
                    matches.add(s)
                }
            }
            if (matches.size == 1 && (prefix >= 1 || suffix.size >= 2)) {
                val gapStart = prefix
                val gapEnd = matches.first()
                return LvtAlignment.Insert(gapStart, targetLvt.subList(gapStart, gapEnd))
            }
            return LvtAlignment.Incompatible(
                "Mixin LocalCapture LVT drift cannot be uniquely aligned: expected=$expected, target=$targetLvt"
            )
        }

        /** 1.19.2 static DamageSource field -> 1.20.1 DamageSources zero-arg method name. */
        private val DAMAGE_SOURCE_STATIC_FIELDS = mapOf(
            "IN_FIRE" to "inFire",
            "LIGHTNING_BOLT" to "lightningBolt",
            "ON_FIRE" to "onFire",
            "LAVA" to "lava",
            "HOT_FLOOR" to "hotFloor",
            "IN_WALL" to "inWall",
            "CRAMMING" to "cramming",
            "DROWN" to "drown",
            "STARVE" to "starve",
            "CACTUS" to "cactus",
            "FALL" to "fall",
            "FLY_INTO_WALL" to "flyIntoWall",
            "OUT_OF_WORLD" to "outOfWorld",
            "GENERIC" to "generic",
            "MAGIC" to "magic",
            "WITHER" to "wither",
            "DRAGON_BREATH" to "dragonBreath",
            "DRYOUT" to "dryOut",
            "SWEET_BERRY_BUSH" to "sweetBerryBush",
            "FREEZE" to "freeze",
            "STALAGMITE" to "stalagmite",
        )

        /** 1.19.2 static DamageSource factory -> (1.20.1 DamageSources method name, expected arg count). */
        private val DAMAGE_SOURCE_STATIC_FACTORIES = mapOf(
            "player" to ("playerAttack" to 1),
            "mob" to ("mobAttack" to 1),
            "mobProjectile" to ("mobProjectile" to 2),
            "arrow" to ("arrow" to 2),
            "trident" to ("trident" to 2),
            "thrownProjectile" to ("thrown" to 2),
            "magic" to ("indirectMagic" to 2),
            "thorns" to ("thorns" to 1),
            "fallingBlock" to ("fallingBlock" to 1),
            "anvil" to ("fallingAnvil" to 1),
            "sting" to ("sting" to 1),
            "sonicBoom" to ("sonicBoom" to 1),
            "witherSkull" to ("witherSkull" to 2),
            "firework" to ("fireworks" to 2),
            "fireball" to ("fireball" to 2),
            "explosion" to ("explosion" to 1),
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

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false).forReport(projectDir)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true).forReport(projectDir)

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
        val projectModifiedFiles = linkedSetOf<Path>()

        // Resolve callers against source declarations before any cross-file import moves.
        // A field supplying a filter argument may be declared in an earlier file.
        for ((file, cu) in parsed) {
            val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
            Fabric1192RecipePredicateRewriter.rewrite(file, cu, resolver, sdk, refusals) { rule, line, desc, before, after ->
                projectModifiedFiles.add(file)
                accepted.add(rule)
                changes.add(Change(file, line, desc, before, after, Confidence.HIGH, rule))
            }
        }

        Fabric1192ArmorRewriter.rewriteProject(
            parsed, allTypes, sourceSolver, sdk, changes, refusals, accepted, projectModifiedFiles,
        )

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
            modifiedFiles = projectModifiedFiles,
        )

        // Project-wide DrawableHelper/DrawContext, ButtonWidget, ClickableWidget.x/y, EntryListWidget.Entry migration
        Fabric1192DrawContextRewriter.rewriteProject(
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
            modifiedFiles = projectModifiedFiles,
        )

        // Project-wide LootContext.Builder -> LootContextParameterSet.Builder migration
        rewriteLootContextBuildersProject(
            parsed = parsed,
            allTypes = allTypes,
            sourceSolver = sourceSolver,
            hasSolver = hasSolver,
            parser = parser,
            changes = changes,
            refusals = refusals,
            accepted = accepted,
            modifiedFiles = projectModifiedFiles,
        )

        val mixinPkg = discoverPrimaryMixinPackage(info)
        val basePkg = Fabric1192ProjectLayout.discoverSafeHelperPackage(root, parsed)
        val biomeBridgeFqn = if (basePkg.isEmpty()) BIOME_BRIDGE_SIMPLE else "$basePkg.$BIOME_BRIDGE_SIMPLE"
        var needsLoginHandlerAccessor = false
        var needsBiomeBridge = false
        val passWrites = linkedMapOf<Path, String>()

        for ((file, cu) in parsed) {
            var modified = file in projectModifiedFiles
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

            //    1d. Single-assignment local `Material m = state.getMaterial();` where all reads of `m` are
            //        known BlockState predicates (isLiquid/isReplaceable/isSolid/blocksMovement/isBurnable/getPistonBehavior)
            //        or `m == Material.AIR` / `m != Material.AIR`, and `state` is never reassigned.
            for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
                val vde = stmt.expression as? VariableDeclarationExpr ?: continue
                if (vde.variables.size != 1) continue
                val vd = vde.variables[0]
                if (resolver.resolveTypeFqn(vd.type)?.replace('$', '.') != "net.minecraft.block.Material") continue
                val init = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString != "getMaterial" || init.arguments.isNotEmpty()) continue
                val stateVar = init.scope.orElse(null) as? NameExpr ?: continue
                val stateType = resolver.resolveExprType(stateVar)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(stateType, setOf("net.minecraft.block.BlockState", "net.minecraft.block.AbstractBlock.AbstractBlockState"))) continue
                val enclosingBlock = stmt.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: continue
                val matVarName = vd.nameAsString
                val stateVarName = stateVar.nameAsString
                val stmtIdx = enclosingBlock.statements.indexOf(stmt)
                if (stmtIdx < 0) continue
                val laterStmts = enclosingBlock.statements.subList(stmtIdx + 1, enclosingBlock.statements.size)
                val stateReassigned = laterStmts.any { s ->
                    s.findAll(AssignExpr::class.java).any { a -> (a.target as? NameExpr)?.nameAsString == stateVarName }
                }
                if (stateReassigned) continue
                val matRefs = laterStmts.flatMap { s -> s.findAll(NameExpr::class.java).filter { it.nameAsString == matVarName } }
                if (matRefs.isEmpty()) continue
                val rewrites = mutableListOf<Pair<com.github.javaparser.ast.Node, Expression>>()
                var allSafe = true
                for (ref in matRefs) {
                    val parent = ref.parentNode.orElse(null)
                    if (parent is MethodCallExpr && parent.scope.orElse(null) === ref &&
                        parent.nameAsString in MATERIAL_STATE_PREDICATES && parent.arguments.isEmpty()
                    ) {
                        val targetIndex = sdk.targetIndex
                        if (targetIndex != null &&
                            !targetIndex.hasMethod("net.minecraft.block.AbstractBlock\$AbstractBlockState", parent.nameAsString) &&
                            !targetIndex.hasMethod("net.minecraft.block.BlockState", parent.nameAsString)
                        ) {
                            allSafe = false; break
                        }
                        rewrites.add(parent to MethodCallExpr(NameExpr(stateVarName), parent.nameAsString))
                    } else if (parent is BinaryExpr && (parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS)) {
                        val other = if (parent.left === ref) parent.right else parent.left
                        if (other is FieldAccessExpr && other.nameAsString == "AIR" &&
                            resolver.resolveStaticTypeExpr(other.scope)?.replace('$', '.') == "net.minecraft.block.Material"
                        ) {
                            val isAir = MethodCallExpr(NameExpr(stateVarName), "isAir")
                            val repl: Expression = if (parent.operator == BinaryExpr.Operator.NOT_EQUALS) {
                                UnaryExpr(isAir, UnaryExpr.Operator.LOGICAL_COMPLEMENT)
                            } else isAir
                            rewrites.add(parent to repl)
                        } else {
                            allSafe = false; break
                        }
                    } else {
                        allSafe = false; break
                    }
                }
                if (allSafe && rewrites.size == matRefs.size) {
                    for ((oldNode, newExpr) in rewrites) {
                        val l = oldNode.begin.map { it.line }.orElse(1)
                        val b = oldNode.toString()
                        oldNode.replace(newExpr)
                        mark("fabric1192.material-to-mapcolor", l, "Inline local Material.$matVarName predicate onto BlockState $stateVarName", b, newExpr.toString())
                    }
                    val declLine = stmt.begin.map { it.line }.orElse(1)
                    val declBefore = stmt.toString()
                    stmt.remove()
                    mark("fabric1192.material-to-mapcolor", declLine, "Remove inlined local Material declaration", declBefore, "(removed)")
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

            // 2b. Rule: fabric1192.registry-move (CommandRegistryWrapper.of(registry) -> registry.getReadOnlyWrapper())
            val hasReadOnlyWrapper = sdk.targetIndex == null ||
                sdk.targetIndex!!.hasMethodWithArity("net.minecraft.registry.Registry", "getReadOnlyWrapper", 0)
            if (hasReadOnlyWrapper) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val owner = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: continue
                    if (owner != "net.minecraft.command.CommandRegistryWrapper") continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    if (mc.nameAsString == "of" && mc.arguments.size == 1) {
                        val before = mc.toString()
                        val arg = mc.arguments[0]
                        val recv = if (arg is NameExpr || arg is FieldAccessExpr || arg is MethodCallExpr) arg.toString() else "($arg)"
                        val replSrc = "$recv.getReadOnlyWrapper()"
                        mc.replace(parseExpr(replSrc))
                        mark("fabric1192.registry-move", line, "Migrate CommandRegistryWrapper.of(...) -> getReadOnlyWrapper()", before, replSrc)
                    } else {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.registry-move",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] Unsupported CommandRegistryWrapper.${mc.nameAsString} call has no provable 1.20.1 RegistryWrapper mapping."
                            )
                        )
                    }
                }
                if (!stillReferencesFqn(cu, resolver, "net.minecraft.command.CommandRegistryWrapper")) {
                    for (imp in cu.imports) {
                        if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.command.CommandRegistryWrapper") {
                            importsToRemove.add("net.minecraft.command.CommandRegistryWrapper")
                            mark("fabric1192.registry-move", imp.begin.map { it.line }.orElse(1), "Remove deleted CommandRegistryWrapper import", imp.nameAsString, "(removed)")
                        }
                    }
                }
            }

            // 3. Rule: fabric1192.joml-math (Vec3f.POSITIVE_X.getDegreesQuaternion -> RotationAxis, Vec3f getters/scale/copy, Quaternion.IDENTITY)
            val hasVec3dToVector3f = sdk.targetIndex == null ||
                sdk.targetIndex!!.hasMethodWithArity("net.minecraft.util.math.Vec3d", "toVector3f", 0)
            if (hasVec3dToVector3f) {
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.anonymousClassBody.isPresent || oce.arguments.size != 1) continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (tFqn != "net.minecraft.util.math.Vec3f" && tFqn != "org.joml.Vector3f") continue
                    val arg = oce.arguments[0]
                    val argType = resolver.resolveExprType(arg)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(argType, setOf("net.minecraft.util.math.Vec3d"))) continue
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = oce.toString()
                    val recv = if (arg is NameExpr || arg is FieldAccessExpr || arg is MethodCallExpr) arg.toString() else "($arg)"
                    val replSrc = "$recv.toVector3f()"
                    oce.replace(parseExpr(replSrc))
                    mark("fabric1192.joml-math", line, "Migrate new Vec3f(Vec3d) -> Vec3d.toVector3f()", before, replSrc)
                }
            }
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
                        "getDegreesQuaternion", "getRadialQuaternion" -> if (call.arguments.size == 1) {
                            val qRef = if (resolver.isSimpleNameSafeAt(call, "Quaternionf", "org.joml.Quaternionf", willImportTarget = true)) {
                                importsToAdd.add("org.joml.Quaternionf")
                                "Quaternionf"
                            } else "org.joml.Quaternionf"
                            val jomlMethod = if (call.nameAsString == "getDegreesQuaternion") "fromAxisAngleDeg" else "fromAxisAngleRad"
                            val replSrc = "new $qRef().$jomlMethod($scope, ${call.arguments[0]})"
                            call.replace(parseExpr(replSrc))
                            mark("fabric1192.joml-math", line, "Migrate Vec3f.${call.nameAsString}(angle) -> new Quaternionf().$jomlMethod(axis, angle)", before, replSrc)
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
                // Skip if Mixin class declares @Shadow world (Mixin @Shadow accesses private Entity.world directly)
                if (fa.scope is ThisExpr && (fa.scope as ThisExpr).typeName.isEmpty) {
                    val td = resolver.findEnclosingType(fa)
                    val hasShadowWorld = td?.members?.filterIsInstance<FieldDeclaration>()?.any { fd ->
                        fd.variables.any { it.nameAsString == "world" }
                    } == true
                    if (hasShadowWorld) continue
                }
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

            val targetIndex = sdk.targetIndex

            // 4.1 Rule: fabric1192.entity-world (Entity.stepHeight -> getStepHeight()/setStepHeight(float), privatized in 1.19.4)
            val hasEntityStepHeightAccessors = targetIndex == null || (
                !targetIndex.isFieldPublic("net.minecraft.entity.Entity", "stepHeight") &&
                    targetIndex.hasMethodWithArity("net.minecraft.entity.Entity", "getStepHeight", 0) &&
                    targetIndex.hasMethodWithArity("net.minecraft.entity.Entity", "setStepHeight", 1)
                )
            if (hasEntityStepHeightAccessors) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString != "stepHeight") continue
                    if (resolver.resolveStaticTypeExpr(fa.scope) != null) continue
                    val recvType = resolver.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.entity.Entity"))) continue
                    if (fa.scope is ThisExpr) {
                        val td = resolver.findEnclosingType(fa)
                        val hasShadow = td?.members?.filterIsInstance<FieldDeclaration>()?.any { fd ->
                            fd.variables.any { it.nameAsString == "stepHeight" }
                        } == true
                        if (hasShadow) continue
                    }
                    val line = fa.begin.map { it.line }.orElse(1)
                    val parent = fa.parentNode.orElse(null)
                    if (parent is AssignExpr && parent.target === fa) {
                        val before = parent.toString()
                        val scStr = fa.scope.toString()
                        val vStr = parent.value.toString()
                        val replSrc = when (parent.operator) {
                            AssignExpr.Operator.ASSIGN -> "$scStr.setStepHeight($vStr)"
                            AssignExpr.Operator.PLUS -> "$scStr.setStepHeight($scStr.getStepHeight() + ($vStr))"
                            AssignExpr.Operator.MINUS -> "$scStr.setStepHeight($scStr.getStepHeight() - ($vStr))"
                            else -> {
                                refusals.add(RuleRefusal("fabric1192.entity-world", file, line, "[NON_LOSSLESS_FEATURE] Unsupported compound assignment to Entity.stepHeight: $before"))
                                continue
                            }
                        }
                        parent.replace(parseExpr(replSrc))
                        mark("fabric1192.entity-world", line, "Migrate Entity.stepHeight write -> setStepHeight(...)", before, replSrc)
                    } else {
                        val before = fa.toString()
                        val repl = MethodCallExpr(fa.scope.clone(), "getStepHeight")
                        fa.replace(repl)
                        mark("fabric1192.entity-world", line, "Migrate Entity.stepHeight read -> getStepHeight()", before, repl.toString())
                    }
                }
                for (ne in cu.findAll(NameExpr::class.java).toList()) {
                    if (ne.nameAsString != "stepHeight") continue
                    if (!resolver.isInsideEntityTypeOrMixin(ne)) continue
                    if (resolver.hasLocalOrParamNamed(ne, "stepHeight")) continue
                    val td = resolver.findEnclosingType(ne)
                    val hasShadow = td?.members?.filterIsInstance<FieldDeclaration>()?.any { fd ->
                        fd.variables.any { it.nameAsString == "stepHeight" }
                    } == true
                    if (hasShadow) continue
                    val line = ne.begin.map { it.line }.orElse(1)
                    val parent = ne.parentNode.orElse(null)
                    if (parent is AssignExpr && parent.target === ne) {
                        val before = parent.toString()
                        val vStr = parent.value.toString()
                        val replSrc = when (parent.operator) {
                            AssignExpr.Operator.ASSIGN -> "this.setStepHeight($vStr)"
                            AssignExpr.Operator.PLUS -> "this.setStepHeight(this.getStepHeight() + ($vStr))"
                            AssignExpr.Operator.MINUS -> "this.setStepHeight(this.getStepHeight() - ($vStr))"
                            else -> {
                                refusals.add(RuleRefusal("fabric1192.entity-world", file, line, "[NON_LOSSLESS_FEATURE] Unsupported compound assignment to inherited Entity.stepHeight: $before"))
                                continue
                            }
                        }
                        parent.replace(parseExpr(replSrc))
                        mark("fabric1192.entity-world", line, "Migrate inherited Entity.stepHeight write -> this.setStepHeight(...)", before, replSrc)
                    } else {
                        val before = ne.toString()
                        ne.replace(parseExpr("this.getStepHeight()"))
                        mark("fabric1192.entity-world", line, "Migrate inherited Entity.stepHeight read -> this.getStepHeight()", before, "this.getStepHeight()")
                    }
                }
            }

            // 4a. Rule: fabric1192.living-entity-api
            //     - ServerPlayerEntity.getWorld() -> getServerWorld() (covariant ServerWorld return moved in 1.20)
            //     - LivingEntity/PlayerEntity.getArrowType(stack) -> getProjectileType(stack)
            val hasGetServerWorld = targetIndex == null || targetIndex.hasMethod("net.minecraft.server.network.ServerPlayerEntity", "getServerWorld")
            val hasGetProjectileType = targetIndex == null ||
                targetIndex.hasMethod("net.minecraft.entity.LivingEntity", "getProjectileType") ||
                targetIndex.hasMethod("net.minecraft.entity.player.PlayerEntity", "getProjectileType")
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val line = mc.begin.map { it.line }.orElse(1)
                if (hasGetServerWorld && mc.nameAsString == "getWorld" && mc.arguments.isEmpty()) {
                    val enclosingMethod = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (enclosingMethod?.nameAsString == "getWorld" || enclosingMethod?.nameAsString == "getServerWorld") continue
                    val scope = mc.scope.orElse(null)
                    if (scope is SuperExpr) continue
                    val isServerPlayer = if (scope != null) {
                        val t = resolver.resolveExprType(scope)?.replace('$', '.')
                        t != null && resolver.isSubtypeOrEqual(t, setOf("net.minecraft.server.network.ServerPlayerEntity"))
                    } else {
                        resolver.isInsideTypeOrMixin(mc, setOf("net.minecraft.server.network.ServerPlayerEntity"))
                    }
                    if (isServerPlayer) {
                        val before = mc.toString()
                        val td = resolver.findEnclosingType(mc)
                        val isImplicitOrThis = scope == null || scope is ThisExpr
                        val directlyExtendsServerPlayer = td != null &&
                            resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.server.network.ServerPlayerEntity"))
                        if (isImplicitOrThis && !directlyExtendsServerPlayer) {
                            val speRef = if (resolver.isSimpleNameSafeAt(mc, "ServerPlayerEntity", "net.minecraft.server.network.ServerPlayerEntity", willImportTarget = true)) {
                                importsToAdd.add("net.minecraft.server.network.ServerPlayerEntity")
                                "ServerPlayerEntity"
                            } else "net.minecraft.server.network.ServerPlayerEntity"
                            val replSrc = "(($speRef) (Object) this).getServerWorld()"
                            mc.replace(parseExpr(replSrc))
                            mark("fabric1192.living-entity-api", line, "Migrate ServerPlayerEntity mixin getWorld() -> (($speRef) (Object) this).getServerWorld()", before, replSrc)
                        } else {
                            mc.setName("getServerWorld")
                            mark("fabric1192.living-entity-api", line, "Migrate ServerPlayerEntity.getWorld() -> getServerWorld()", before, mc.toString())
                        }
                        continue
                    }
                }
                if (hasGetProjectileType && mc.nameAsString == "getArrowType" && mc.arguments.size == 1) {
                    val scope = mc.scope.orElse(null)
                    val isLiving = if (scope != null) {
                        val t = resolver.resolveExprType(scope)?.replace('$', '.')
                        t != null && resolver.isSubtypeOrEqual(t, setOf("net.minecraft.entity.LivingEntity"))
                    } else {
                        resolver.isInsideTypeOrMixin(mc, setOf("net.minecraft.entity.LivingEntity"))
                    }
                    if (isLiving) {
                        val before = mc.toString()
                        mc.setName("getProjectileType")
                        mark("fabric1192.living-entity-api", line, "Migrate LivingEntity.getArrowType(...) -> getProjectileType(...)", before, mc.toString())
                        continue
                    }
                }
                if (mc.nameAsString == "getLeashOffset" && mc.arguments.isEmpty()) {
                    val scope = mc.scope.orElse(null)
                    if (scope != null && scope !is ThisExpr && scope !is SuperExpr) {
                        val t = resolver.resolveExprType(scope)?.replace('$', '.')
                        if (t != null && resolver.isSubtypeOrEqual(t, setOf("net.minecraft.entity.Entity"))) {
                            val hasFloatLeash = targetIndex == null ||
                                targetIndex.hasMethodWithArity("net.minecraft.entity.Entity", "getLeashOffset", 1)
                            if (hasFloatLeash) {
                                val before = mc.toString()
                                mc.addArgument(parseExpr("1.0F"))
                                mark("fabric1192.entity-world", line, "Migrate narrowed Entity.getLeashOffset() -> getLeashOffset(1.0F)", before, mc.toString())
                            }
                        }
                    }
                }
            }

            // 4a2. Rule: fabric1192.sound-event (new SoundEvent(id) -> SoundEvent.of(id))
            val hasSoundEventOf = targetIndex == null || targetIndex.hasMethodWithArity("net.minecraft.sound.SoundEvent", "of", 1)
            if (hasSoundEventOf) {
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.anonymousClassBody.isPresent || oce.arguments.size != 1) continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (tFqn != "net.minecraft.sound.SoundEvent") continue
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = oce.toString()
                    val seRef = if (oce.type.scope.isEmpty && resolver.isSimpleNameSafeAt(oce, "SoundEvent", "net.minecraft.sound.SoundEvent", willImportTarget = true)) {
                        "SoundEvent"
                    } else "net.minecraft.sound.SoundEvent"
                    val replSrc = "$seRef.of(${oce.arguments[0]})"
                    oce.replace(parseExpr(replSrc))
                    mark("fabric1192.sound-event", line, "Migrate removed SoundEvent(Identifier) constructor to SoundEvent.of(...)", before, replSrc)
                }
            }

            // 4a2b. Rule: fabric1192.sound-event
            //       - SoundEvents.<REF_FIELD> (changed from SoundEvent -> RegistryEntry.Reference<SoundEvent> in 1.19.3+) -> .value()
            //       - new PlaySoundS2CPacket(SoundEvent, ...) -> new PlaySoundS2CPacket(Registries.SOUND_EVENT.getEntry(event), ...)
            fun isSoundEventReferenceField(fieldName: String): Boolean {
                if (targetIndex != null) {
                    val desc = targetIndex.getFieldDescriptor("net.minecraft.sound.SoundEvents", fieldName)
                    return desc != null && "RegistryEntry" in desc
                }
                return fieldName in SOUND_EVENT_REFERENCE_FIELDS_FALLBACK ||
                    fieldName.startsWith("BLOCK_NOTE_BLOCK_") ||
                    fieldName.startsWith("MUSIC_")
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val owner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (owner != "net.minecraft.sound.SoundEvents") continue
                if (!isSoundEventReferenceField(fa.nameAsString)) continue
                val parent = fa.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === fa && parent.nameAsString == "value") continue
                if (parent is ObjectCreationExpr && parent.arguments.firstOrNull() === fa &&
                    resolver.resolveTypeFqn(parent.type)?.replace('$', '.') == "net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket"
                ) continue
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                val repl = MethodCallExpr(fa.clone(), "value")
                fa.replace(repl)
                mark("fabric1192.sound-event", line, "Unwrap 1.20.1 RegistryEntry.Reference SoundEvents.${fa.nameAsString}.value()", before, repl.toString())
            }
            val playSoundTakesEntry = targetIndex == null ||
                targetIndex.getConstructorSignatures("net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket")
                    .any { it.startsWith("(Lnet/minecraft/registry/entry/RegistryEntry;") }
            if (playSoundTakesEntry) {
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.anonymousClassBody.isPresent || oce.arguments.size != 8) continue
                    if (resolver.resolveTypeFqn(oce.type)?.replace('$', '.') != "net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket") continue
                    val arg0 = oce.arguments[0]
                    if (arg0 is FieldAccessExpr &&
                        resolver.resolveStaticTypeExpr(arg0.scope)?.replace('$', '.') == "net.minecraft.sound.SoundEvents" &&
                        isSoundEventReferenceField(arg0.nameAsString)
                    ) continue
                    val arg0Type = resolver.resolveExprType(arg0)?.replace('$', '.') ?: continue
                    if (arg0Type != "net.minecraft.sound.SoundEvent") continue
                    val regRef = if (resolver.isSimpleNameSafeAt(oce, "Registries", "net.minecraft.registry.Registries", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.registry.Registries")
                        "Registries"
                    } else "net.minecraft.registry.Registries"
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = arg0.toString()
                    val replSrc = "$regRef.SOUND_EVENT.getEntry($before)"
                    arg0.replace(parseExpr(replSrc))
                    mark("fabric1192.sound-event", line, "Wrap PlaySoundS2CPacket SoundEvent in Registries.SOUND_EVENT.getEntry(...)", before, replSrc)
                }
            }

            // 4a3. Rule: fabric1192.blockpos-floored (new BlockPos(Vec3d) / new BlockPos(double, double, double) -> BlockPos.ofFloored(...))
            val hasBlockPosFloored = targetIndex == null || targetIndex.hasMethod("net.minecraft.util.math.BlockPos", "ofFloored")
            if (hasBlockPosFloored) {
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.anonymousClassBody.isPresent) continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (tFqn != "net.minecraft.util.math.BlockPos") continue
                    val needsFloored = when (oce.arguments.size) {
                        1 -> {
                            val a0t = resolver.resolveExprType(oce.arguments[0])?.replace('$', '.')
                            a0t != null && resolver.isSubtypeOrEqual(a0t, setOf("net.minecraft.util.math.Position", "net.minecraft.util.math.Vec3d")) &&
                                !resolver.isSubtypeOrEqual(a0t, setOf("net.minecraft.util.math.Vec3i"))
                        }
                        3 -> oce.arguments.any { arg ->
                            val t = resolver.resolveExprType(arg)
                            t == "double" || t == "float" || t == "java.lang.Double" || t == "java.lang.Float"
                        }
                        else -> false
                    }
                    if (!needsFloored) continue
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = oce.toString()
                    val bpRef = if (oce.type.scope.isEmpty && resolver.isSimpleNameSafeAt(oce, "BlockPos", "net.minecraft.util.math.BlockPos", willImportTarget = true)) {
                        "BlockPos"
                    } else "net.minecraft.util.math.BlockPos"
                    val argsStr = oce.arguments.joinToString(", ") { it.toString() }
                    val replSrc = "$bpRef.ofFloored($argsStr)"
                    oce.replace(parseExpr(replSrc))
                    mark("fabric1192.blockpos-floored", line, "Migrate removed floating/Position BlockPos constructor to BlockPos.ofFloored(...)", before, replSrc)
                }
            }

            // 4a4. Rule: fabric1192.math-helper (MathHelper.fastInverseSqrt(float) -> MathHelper.inverseSqrt(float))
            val hasFloatInverseSqrt = targetIndex == null ||
                (targetIndex.hasMethod("net.minecraft.util.math.MathHelper", "inverseSqrt", "(F)F") &&
                    !targetIndex.hasMethod("net.minecraft.util.math.MathHelper", "fastInverseSqrt", "(F)F"))
            if (hasFloatInverseSqrt) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "fastInverseSqrt" || mc.arguments.size != 1) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') != "net.minecraft.util.math.MathHelper") continue
                    val argType = resolver.resolveExprType(mc.arguments[0])
                    if (argType != "float" && argType != "java.lang.Float") continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    mc.setName("inverseSqrt")
                    mark("fabric1192.math-helper", line, "Migrate MathHelper.fastInverseSqrt(float) -> MathHelper.inverseSqrt(float)", before, mc.toString())
                }
            }

            // 4b. Rule: fabric1192.damage-source
            //     4b1. EntityDamageSource & ProjectileDamageSource -> DamageSource + RegistryEntry.of(new DamageType(...))
            //     4b2. Static DamageSource.<FIELD> & DamageSource.<factory>(...) -> <entityOrWorld>.getDamageSources().<method>(...)
            val hasDamageTypeApi = targetIndex == null ||
                (targetIndex.hasClass("net.minecraft.entity.damage.DamageType") &&
                    targetIndex.hasClass("net.minecraft.entity.damage.DamageSource"))
            if (hasDamageTypeApi) {
                val damageSourceFqns = setOf(
                    "net.minecraft.entity.damage.EntityDamageSource",
                    "net.minecraft.entity.damage.ProjectileDamageSource",
                )
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.anonymousClassBody.isPresent) continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (tFqn !in damageSourceFqns) continue
                    val isEntity = tFqn == "net.minecraft.entity.damage.EntityDamageSource" && oce.arguments.size == 2
                    val isProj = tFqn == "net.minecraft.entity.damage.ProjectileDamageSource" && oce.arguments.size == 3
                    if (!isEntity && !isProj) continue
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = oce.toString()
                    val dsRef = if (resolver.isSimpleNameSafeAt(oce, "DamageSource", "net.minecraft.entity.damage.DamageSource", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.entity.damage.DamageSource")
                        "DamageSource"
                    } else "net.minecraft.entity.damage.DamageSource"
                    val dtRef = if (resolver.isSimpleNameSafeAt(oce, "DamageType", "net.minecraft.entity.damage.DamageType", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.entity.damage.DamageType")
                        "DamageType"
                    } else "net.minecraft.entity.damage.DamageType"
                    val reRef = if (resolver.isSimpleNameSafeAt(oce, "RegistryEntry", "net.minecraft.registry.entry.RegistryEntry", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.registry.entry.RegistryEntry")
                        "RegistryEntry"
                    } else "net.minecraft.registry.entry.RegistryEntry"
                    val nameArg = oce.arguments[0]
                    val restArgs = oce.arguments.drop(1).joinToString(", ") { it.toString() }
                    val replSrc = "new $dsRef($reRef.of(new $dtRef($nameArg, 0.1f)), $restArgs)"
                    oce.replace(parseExpr(replSrc))
                    mark("fabric1192.damage-source", line, "Migrate $tFqn constructor to 1.20.1 DamageSource + DamageType", before, replSrc)
                }
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    if (fqn !in damageSourceFqns) continue
                    val line = t.begin.map { it.line }.orElse(1)
                    val before = t.toString()
                    if (t.scope.isEmpty && resolver.isSimpleNameSafeAt(t, "DamageSource", "net.minecraft.entity.damage.DamageSource", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.entity.damage.DamageSource")
                        t.setName("DamageSource")
                        mark("fabric1192.damage-source", line, "Migrate $fqn type to DamageSource", before, "DamageSource")
                    } else {
                        t.replace(resolver.buildQualifiedType("net.minecraft.entity.damage.DamageSource", t))
                        mark("fabric1192.damage-source", line, "Migrate qualified $fqn type to DamageSource", before, "net.minecraft.entity.damage.DamageSource")
                    }
                }
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in damageSourceFqns && !stillReferencesFqn(cu, resolver, imp.nameAsString)) {
                        importsToRemove.add(imp.nameAsString)
                        mark("fabric1192.damage-source", imp.begin.map { it.line }.orElse(1), "Remove deleted ${imp.nameAsString} import", imp.nameAsString, "(removed)")
                    }
                }

                // 4b1a. Fail-closed refusal on anonymous custom `new DamageSource("name") { ... }` subclasses
                //       (1.19.4+ moved bypassesArmor/isUnblockable/etc. into data-driven DamageType tags/JSON)
                for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                    if (!oce.anonymousClassBody.isPresent || oce.arguments.size != 1) continue
                    if (resolver.resolveTypeFqn(oce.type)?.replace('$', '.') != "net.minecraft.entity.damage.DamageSource") continue
                    val arg0Type = resolver.resolveExprType(oce.arguments[0])?.replace('$', '.')
                    if (arg0Type == "java.lang.String" || oce.arguments[0] is StringLiteralExpr) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.damage-source",
                                file,
                                oce.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Anonymous custom DamageSource(String) subclass cannot be losslessly migrated without data-driven 1.20.1 DamageType JSON/tags."
                            )
                        )
                    }
                }

                // 4b1b. DamageSource comparison `source == DamageSource.OUT_OF_WORLD` / `source.isOutOfWorld()` -> `source.isOf(DamageTypes.OUT_OF_WORLD)`
                val hasDamageTypes = targetIndex == null || targetIndex.hasClass("net.minecraft.entity.damage.DamageTypes")
                if (hasDamageTypes) {
                    for (bin in cu.findAll(BinaryExpr::class.java).toList()) {
                        if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                        val pairs = listOf(bin.left to bin.right, bin.right to bin.left)
                        for ((candSrc, candField) in pairs) {
                            if (candField !is FieldAccessExpr) continue
                            if (resolver.resolveStaticTypeExpr(candField.scope)?.replace('$', '.') != "net.minecraft.entity.damage.DamageSource") continue
                            val dtConst = candField.nameAsString
                            val dtValid = if (targetIndex != null) {
                                targetIndex.hasField("net.minecraft.entity.damage.DamageTypes", dtConst)
                            } else {
                                dtConst in DAMAGE_SOURCE_STATIC_FIELDS
                            }
                            if (!dtValid) continue
                            val srcType = resolver.resolveExprType(candSrc)?.replace('$', '.') ?: continue
                            if (!resolver.isSubtypeOrEqual(srcType, setOf("net.minecraft.entity.damage.DamageSource"))) continue
                            val dtRef = if (resolver.isSimpleNameSafeAt(bin, "DamageTypes", "net.minecraft.entity.damage.DamageTypes", willImportTarget = true)) {
                                importsToAdd.add("net.minecraft.entity.damage.DamageTypes")
                                "DamageTypes"
                            } else "net.minecraft.entity.damage.DamageTypes"
                            val line = bin.begin.map { it.line }.orElse(1)
                            val before = bin.toString()
                            val callSrc = "$candSrc.isOf($dtRef.$dtConst)"
                            val replSrc = if (bin.operator == BinaryExpr.Operator.NOT_EQUALS) "!$callSrc" else callSrc
                            bin.replace(parseExpr(replSrc))
                            mark("fabric1192.damage-source", line, "Migrate DamageSource.$dtConst comparison -> DamageSource.isOf(DamageTypes.$dtConst)", before, replSrc)
                            break
                        }
                    }
                    val damageTagPredicates = mapOf(
                        "isExplosive" to "IS_EXPLOSION",
                        "isProjectile" to "IS_PROJECTILE",
                        "isFire" to "IS_FIRE",
                        "isFromFalling" to "IS_FALL",
                        "isMagic" to "WITCH_RESISTANT_TO",
                        "bypassesArmor" to "BYPASSES_ARMOR",
                        "bypassesProtection" to "BYPASSES_RESISTANCE",
                    )
                    for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                        if (mc.arguments.isNotEmpty()) continue
                        val sc = mc.scope.orElse(null) ?: continue
                        val srcType = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                        if (!resolver.isSubtypeOrEqual(srcType, setOf("net.minecraft.entity.damage.DamageSource"))) continue
                        val line = mc.begin.map { it.line }.orElse(1)
                        val before = mc.toString()
                        if (mc.nameAsString == "isOutOfWorld") {
                            if (targetIndex != null && !targetIndex.hasField("net.minecraft.entity.damage.DamageTypes", "OUT_OF_WORLD")) continue
                            val dtRef = if (resolver.isSimpleNameSafeAt(mc, "DamageTypes", "net.minecraft.entity.damage.DamageTypes", willImportTarget = true)) {
                                importsToAdd.add("net.minecraft.entity.damage.DamageTypes")
                                "DamageTypes"
                            } else "net.minecraft.entity.damage.DamageTypes"
                            val replSrc = "$sc.isOf($dtRef.OUT_OF_WORLD)"
                            mc.replace(parseExpr(replSrc))
                            mark("fabric1192.damage-source", line, "Migrate DamageSource.isOutOfWorld() -> DamageSource.isOf(DamageTypes.OUT_OF_WORLD)", before, replSrc)
                            continue
                        }
                        val tagField = damageTagPredicates[mc.nameAsString] ?: continue
                        if (targetIndex != null && !targetIndex.hasField("net.minecraft.registry.tag.DamageTypeTags", tagField)) continue
                        val dttRef = if (resolver.isSimpleNameSafeAt(mc, "DamageTypeTags", "net.minecraft.registry.tag.DamageTypeTags", willImportTarget = true)) {
                            importsToAdd.add("net.minecraft.registry.tag.DamageTypeTags")
                            "DamageTypeTags"
                        } else "net.minecraft.registry.tag.DamageTypeTags"
                        val replSrc = "$sc.isIn($dttRef.$tagField)"
                        mc.replace(parseExpr(replSrc))
                        mark("fabric1192.damage-source", line, "Migrate DamageSource.${mc.nameAsString}() -> DamageSource.isIn(DamageTypeTags.$tagField)", before, replSrc)
                    }
                }

                // 4b1b. Rule: fabric1192.block-api
                //       JukeboxBlockEntity.setRecord(ItemStack) -> setDisc(ItemStack)
                //       JukeboxBlockEntity.getRecord() -> getStack() (via SingleStackInventory)
                val srcIdxJuke = sdk.sourceIndex
                val hasJukeSetDisc = (srcIdxJuke == null || srcIdxJuke.hasMethod("net.minecraft.block.entity.JukeboxBlockEntity", "setRecord", "(Lnet/minecraft/item/ItemStack;)V")) &&
                    (targetIndex == null || targetIndex.hasMethod("net.minecraft.block.entity.JukeboxBlockEntity", "setDisc", "(Lnet/minecraft/item/ItemStack;)V"))
                val hasJukeGetStack = (srcIdxJuke == null || srcIdxJuke.hasMethod("net.minecraft.block.entity.JukeboxBlockEntity", "getRecord", "()Lnet/minecraft/item/ItemStack;")) &&
                    (targetIndex == null || targetIndex.hasMethodInHierarchy("net.minecraft.block.entity.JukeboxBlockEntity", "getStack", "()Lnet/minecraft/item/ItemStack;"))
                if (hasJukeSetDisc || hasJukeGetStack) {
                    for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                        val sc = mc.scope.orElse(null) ?: continue
                        val recvType = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                        if (!resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.block.entity.JukeboxBlockEntity"))) continue
                        val line = mc.begin.map { it.line }.orElse(1)
                        val before = mc.toString()
                        if (hasJukeSetDisc && mc.nameAsString == "setRecord" && mc.arguments.size == 1) {
                            mc.setName("setDisc")
                            mark("fabric1192.block-api", line, "Migrate JukeboxBlockEntity.setRecord(ItemStack) -> setDisc(ItemStack)", before, mc.toString())
                        } else if (hasJukeGetStack && mc.nameAsString == "getRecord" && mc.arguments.isEmpty()) {
                            mc.setName("getStack")
                            mark("fabric1192.block-api", line, "Migrate JukeboxBlockEntity.getRecord() -> getStack()", before, mc.toString())
                        }
                    }
                }

                // 4b2. Static DamageSource.<FIELD> -> <receiver>.getDamageSources().<method>()
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    val owner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                    if (owner != "net.minecraft.entity.damage.DamageSource") continue
                    val targetMethod = DAMAGE_SOURCE_STATIC_FIELDS[fa.nameAsString] ?: continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    if (targetIndex != null && !targetIndex.hasMethodWithArity("net.minecraft.entity.damage.DamageSources", targetMethod, 0)) {
                        refusals.add(RuleRefusal("fabric1192.damage-source", file, line, "[MISSING_TARGET_SDK] Target DamageSources missing method '$targetMethod()' for DamageSource.${fa.nameAsString}"))
                        continue
                    }
                    val receiver = findDamageSourcesReceiver(fa, emptyList(), resolver)
                    if (receiver == null) {
                        refusals.add(RuleRefusal("fabric1192.damage-source", file, line, "[NON_LOSSLESS_FEATURE] Cannot migrate static DamageSource.${fa.nameAsString} without a provable Entity or World in scope for getDamageSources()."))
                        continue
                    }
                    val before = fa.toString()
                    val replSrc = "$receiver.getDamageSources().$targetMethod()"
                    fa.replace(parseExpr(replSrc))
                    mark("fabric1192.damage-source", line, "Migrate static DamageSource.${fa.nameAsString} -> $replSrc", before, replSrc)
                }

                // 4b3. Static DamageSource.<factory>(...) -> <receiver>.getDamageSources().<targetMethod>(...)
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val scope = mc.scope.orElse(null) ?: continue
                    val owner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') ?: continue
                    if (owner != "net.minecraft.entity.damage.DamageSource") continue
                    val mapping = DAMAGE_SOURCE_STATIC_FACTORIES[mc.nameAsString] ?: continue
                    val (targetMethod, expectedArity) = mapping
                    if (mc.arguments.size != expectedArity) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    if (targetIndex != null && !targetIndex.hasMethodWithArity("net.minecraft.entity.damage.DamageSources", targetMethod, expectedArity)) {
                        refusals.add(RuleRefusal("fabric1192.damage-source", file, line, "[MISSING_TARGET_SDK] Target DamageSources missing method '$targetMethod'/$expectedArity for DamageSource.${mc.nameAsString}"))
                        continue
                    }
                    val receiver = findDamageSourcesReceiver(mc, mc.arguments.toList(), resolver)
                    if (receiver == null) {
                        refusals.add(RuleRefusal("fabric1192.damage-source", file, line, "[NON_LOSSLESS_FEATURE] Cannot migrate static DamageSource.${mc.nameAsString}(...) without a provable Entity or World in scope for getDamageSources()."))
                        continue
                    }
                    val before = mc.toString()
                    val argsStr = mc.arguments.joinToString(", ") { it.toString() }
                    val replSrc = "$receiver.getDamageSources().$targetMethod($argsStr)"
                    mc.replace(parseExpr(replSrc))
                    mark("fabric1192.damage-source", line, "Migrate static DamageSource.${mc.nameAsString}(...) -> $receiver.getDamageSources().$targetMethod(...)", before, replSrc)
                }
            }

            // 4c. Rule: fabric1192.advancement-predicate (EntityPredicate.Extended -> LootContextPredicate)
            val hasLootPred = targetIndex == null || targetIndex.hasClass("net.minecraft.predicate.entity.LootContextPredicate")
            if (hasLootPred) {
                val extFqn = "net.minecraft.predicate.entity.EntityPredicate.Extended"
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "ofLegacy" || mc.arguments.size != 1) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val owner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') ?: continue
                    if (owner != extFqn) continue
                    val arg = mc.arguments[0]
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    val isAny = arg is FieldAccessExpr && arg.nameAsString == "ANY" &&
                        resolver.resolveStaticTypeExpr(arg.scope)?.replace('$', '.') == "net.minecraft.predicate.entity.EntityPredicate"
                    val replSrc = if (isAny) {
                        val lpRef = if (resolver.isSimpleNameSafeAt(mc, "LootContextPredicate", "net.minecraft.predicate.entity.LootContextPredicate", willImportTarget = true)) {
                            importsToAdd.add("net.minecraft.predicate.entity.LootContextPredicate")
                            "LootContextPredicate"
                        } else "net.minecraft.predicate.entity.LootContextPredicate"
                        "$lpRef.EMPTY"
                    } else {
                        val epRef = if (resolver.isSimpleNameSafeAt(mc, "EntityPredicate", "net.minecraft.predicate.entity.EntityPredicate", willImportTarget = true)) {
                            importsToAdd.add("net.minecraft.predicate.entity.EntityPredicate")
                            "EntityPredicate"
                        } else "net.minecraft.predicate.entity.EntityPredicate"
                        "$epRef.asLootContextPredicate($arg)"
                    }
                    mc.replace(parseExpr(replSrc))
                    mark("fabric1192.advancement-predicate", line, "Migrate EntityPredicate.Extended.ofLegacy(...) to 1.20.1 LootContextPredicate", before, replSrc)
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString != "EMPTY") continue
                    val owner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                    if (owner != extFqn) continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    val before = fa.toString()
                    val lpRef = if (resolver.isSimpleNameSafeAt(fa, "LootContextPredicate", "net.minecraft.predicate.entity.LootContextPredicate", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.predicate.entity.LootContextPredicate")
                        "LootContextPredicate"
                    } else "net.minecraft.predicate.entity.LootContextPredicate"
                    val replSrc = "$lpRef.EMPTY"
                    fa.replace(parseExpr(replSrc))
                    mark("fabric1192.advancement-predicate", line, "Migrate EntityPredicate.Extended.EMPTY -> LootContextPredicate.EMPTY", before, replSrc)
                }
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    if (fqn != extFqn) continue
                    val line = t.begin.map { it.line }.orElse(1)
                    val before = t.toString()
                    if (resolver.isSimpleNameSafeAt(t, "LootContextPredicate", "net.minecraft.predicate.entity.LootContextPredicate", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.predicate.entity.LootContextPredicate")
                        t.replace(ClassOrInterfaceType(null, "LootContextPredicate"))
                        mark("fabric1192.advancement-predicate", line, "Migrate EntityPredicate.Extended -> LootContextPredicate", before, "LootContextPredicate")
                    } else {
                        t.replace(resolver.buildQualifiedType("net.minecraft.predicate.entity.LootContextPredicate", t))
                        mark("fabric1192.advancement-predicate", line, "Migrate qualified EntityPredicate.Extended -> LootContextPredicate", before, "net.minecraft.predicate.entity.LootContextPredicate")
                    }
                }
            }

            // 4d. Rule: fabric1192.entity-packet
            //     - Entity.createSpawnPacket(): Packet<?> -> Packet<ClientPlayPacketListener>
            //     - EntitySpawnS2CPacket.getEntityTypeId() -> getEntityType()
            //     - new EntityTrackerUpdateS2CPacket(id, tracker, force) -> 1.20.1 List<SerializedEntry<?>>
            //     - ServerPlayerEntity 4-arg ctor / super(..., null) -> 3-arg
            //     - new PlayerListS2CPacket(Action.REMOVE_PLAYER, entity) -> new PlayerRemoveS2CPacket(List.of(entity.getUuid()))
            val hasClientPlayListener = targetIndex == null || targetIndex.hasClass("net.minecraft.network.listener.ClientPlayPacketListener")
            if (hasClientPlayListener) {
                for (md in cu.findAll(MethodDeclaration::class.java)) {
                    if (md.nameAsString != "createSpawnPacket" || md.parameters.isNotEmpty()) continue
                    if (!resolver.isInsideEntityTypeOrMixin(md)) continue
                    val retType = md.type as? ClassOrInterfaceType ?: continue
                    val retFqn = resolver.resolveTypeFqn(retType)?.replace('$', '.') ?: continue
                    if (retFqn != "net.minecraft.network.Packet" && retFqn != "net.minecraft.network.packet.Packet") continue
                    val typeArgs = retType.typeArguments.orElse(null) ?: continue
                    if (typeArgs.size != 1 || typeArgs[0] !is WildcardType) continue
                    val line = md.begin.map { it.line }.orElse(1)
                    val before = retType.toString()
                    val listenerType = if (resolver.isSimpleNameSafeAt(retType, "ClientPlayPacketListener", "net.minecraft.network.listener.ClientPlayPacketListener", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.network.listener.ClientPlayPacketListener")
                        ClassOrInterfaceType(null, "ClientPlayPacketListener")
                    } else {
                        resolver.buildQualifiedType("net.minecraft.network.listener.ClientPlayPacketListener")
                    }
                    retType.setTypeArguments(NodeList(listenerType))
                    mark("fabric1192.entity-packet", line, "Migrate Entity.createSpawnPacket() return type Packet<?> -> Packet<ClientPlayPacketListener>", before, retType.toString())
                }
            }

            if (targetIndex == null || targetIndex.hasMethod("net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket", "getEntityType")) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "getEntityTypeId" || mc.arguments.isNotEmpty()) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val recvType = resolver.resolveExprType(scope)?.replace('$', '.') ?: continue
                    if (recvType != "net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket") continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    mc.setName("getEntityType")
                    mark("fabric1192.entity-packet", line, "Migrate EntitySpawnS2CPacket.getEntityTypeId() -> getEntityType()", before, mc.toString())
                }
            }

            if (targetIndex == null || targetIndex.hasConstructorWithArity("net.minecraft.network.packet.s2c.play.EntityTrackerUpdateS2CPacket", 2)) {
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.anonymousClassBody.isPresent || oce.arguments.size != 3) continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (tFqn != "net.minecraft.network.packet.s2c.play.EntityTrackerUpdateS2CPacket") continue
                    val idArg = oce.arguments[0]
                    val trackerArg = oce.arguments[1]
                    val forceArg = oce.arguments[2]
                    val entriesExpr = when {
                        forceArg is BooleanLiteralExpr && forceArg.value -> "$trackerArg.getChangedEntries()"
                        forceArg is BooleanLiteralExpr && !forceArg.value -> "$trackerArg.getDirtyEntries()"
                        else -> "(($forceArg) ? $trackerArg.getChangedEntries() : $trackerArg.getDirtyEntries())"
                    }
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = oce.toString()
                    val replSrc = "new ${oce.type}($idArg, java.util.Objects.requireNonNullElse($entriesExpr, java.util.List.of()))"
                    oce.replace(parseExpr(replSrc))
                    mark("fabric1192.entity-packet", line, "Migrate 3-arg EntityTrackerUpdateS2CPacket constructor to 1.20.1 serialized entries list", before, replSrc)
                }
            }

            // Drop removed trailing PlayerPublicKey argument on ServerPlayerEntity (4->3), PlayerEntity (5->4),
            // and AbstractClientPlayerEntity (3->2) constructors and subclass super(...) calls (1.19.3+)
            val publicKeyCtors = listOf(
                Triple("net.minecraft.server.network.ServerPlayerEntity", 4, 3),
                Triple("net.minecraft.entity.player.PlayerEntity", 5, 4),
                Triple("net.minecraft.client.network.AbstractClientPlayerEntity", 3, 2),
            )
            for ((ctorOwner, oldArity, newArity) in publicKeyCtors) {
                if (targetIndex != null && !targetIndex.hasConstructorWithArity(ctorOwner, newArity)) continue
                val simpleOwner = ctorOwner.substringAfterLast('.')
                val lastIdx = oldArity - 1
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.anonymousClassBody.isPresent || oce.arguments.size != oldArity) continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (tFqn != ctorOwner) continue
                    val lastArg = oce.arguments[lastIdx]
                    val lastType = resolver.resolveExprType(lastArg)?.replace('$', '.')
                    if (lastArg is NullLiteralExpr || lastType == "net.minecraft.network.encryption.PlayerPublicKey") {
                        val line = oce.begin.map { it.line }.orElse(1)
                        val before = oce.toString()
                        oce.arguments.removeAt(lastIdx)
                        mark("fabric1192.entity-packet", line, "Drop removed PlayerPublicKey argument from $simpleOwner constructor", before, oce.toString())
                    }
                }
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val directSuper = cd.extendedTypes.firstOrNull()?.let { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                    if (directSuper != ctorOwner) continue
                    for (ctor in cd.constructors) {
                        for (superCall in ctor.body.findAll(ExplicitConstructorInvocationStmt::class.java).toList()) {
                            if (superCall.isThis || superCall.arguments.size != oldArity) continue
                            val lastArg = superCall.arguments[lastIdx]
                            val lastType = resolver.resolveExprType(lastArg)?.replace('$', '.')
                            if (lastArg is NullLiteralExpr || lastType == "net.minecraft.network.encryption.PlayerPublicKey") {
                                val line = superCall.begin.map { it.line }.orElse(1)
                                val before = superCall.toString()
                                superCall.arguments.removeAt(lastIdx)
                                mark("fabric1192.entity-packet", line, "Drop removed PlayerPublicKey argument from $simpleOwner super(...)", before, superCall.toString())
                            }
                        }
                    }
                }
            }

            if (targetIndex == null || targetIndex.hasClass("net.minecraft.network.packet.s2c.play.PlayerRemoveS2CPacket")) {
                val hasRemovePlayerStaticImport = cu.imports.any { imp ->
                    imp.isStatic && (
                        imp.nameAsString == "net.minecraft.network.packet.s2c.play.PlayerListS2CPacket.Action.REMOVE_PLAYER" ||
                            (imp.isAsterisk && imp.nameAsString == "net.minecraft.network.packet.s2c.play.PlayerListS2CPacket.Action")
                        )
                }
                var rewroteRemovePlayer = false
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.anonymousClassBody.isPresent || oce.arguments.size != 2) continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (tFqn != "net.minecraft.network.packet.s2c.play.PlayerListS2CPacket") continue
                    val arg0 = oce.arguments[0]
                    val isRemoveAction = when (arg0) {
                        is FieldAccessExpr -> arg0.nameAsString == "REMOVE_PLAYER" &&
                            resolver.resolveStaticTypeExpr(arg0.scope)?.replace('$', '.') == "net.minecraft.network.packet.s2c.play.PlayerListS2CPacket.Action"
                        is NameExpr -> arg0.nameAsString == "REMOVE_PLAYER" && hasRemovePlayerStaticImport
                        else -> false
                    }
                    if (!isRemoveAction) continue
                    val targetArg = oce.arguments[1]
                    val targetType = resolver.resolveExprType(targetArg)?.replace('$', '.')
                    val uuidListExpr = if (targetType != null && resolver.isSubtypeOrEqual(targetType, setOf("net.minecraft.entity.Entity"))) {
                        val base = if (targetArg is ThisExpr || targetArg is NameExpr) targetArg.toString() else "($targetArg)"
                        "java.util.List.of($base.getUuid())"
                    } else if (targetType != null && (targetType.startsWith("java.util.Collection") || targetType.startsWith("java.util.List") || targetType.startsWith("java.util.Set"))) {
                        "($targetArg).stream().map(net.minecraft.entity.Entity::getUuid).toList()"
                    } else continue
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = oce.toString()
                    val pktRef = if (resolver.isSimpleNameSafeAt(oce, "PlayerRemoveS2CPacket", "net.minecraft.network.packet.s2c.play.PlayerRemoveS2CPacket", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.network.packet.s2c.play.PlayerRemoveS2CPacket")
                        "PlayerRemoveS2CPacket"
                    } else "net.minecraft.network.packet.s2c.play.PlayerRemoveS2CPacket"

                    // Widen assigned field / local variable type from PlayerListS2CPacket -> Packet<?> if needed
                    widenAssignedPlayerListPacketType(oce, resolver, importsToAdd, ::mark)

                    val replSrc = "new $pktRef($uuidListExpr)"
                    oce.replace(parseExpr(replSrc))
                    rewroteRemovePlayer = true
                    mark("fabric1192.entity-packet", line, "Migrate PlayerListS2CPacket(REMOVE_PLAYER, ...) -> PlayerRemoveS2CPacket", before, replSrc)
                }
                if (rewroteRemovePlayer) {
                    val stillUsesRemove = cu.findAll(NameExpr::class.java).any { it.nameAsString == "REMOVE_PLAYER" }
                    if (!stillUsesRemove) {
                        for (imp in cu.imports.toList()) {
                            if (imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.network.packet.s2c.play.PlayerListS2CPacket.Action.REMOVE_PLAYER") {
                                cu.imports.remove(imp)
                                mark("fabric1192.entity-packet", imp.begin.map { it.line }.orElse(1), "Remove deleted REMOVE_PLAYER static import", imp.nameAsString, "(removed)")
                            }
                        }
                    }
                }
            }

            // 4e. Rule: fabric1192.network-handler
            //     - ServerPlayNetworkHandler.connection.getAddress() -> getConnectionAddress()
            //     - ServerLoginNetworkHandler.connection -> generated ModPorterLoginHandlerAccessor Mixin
            if (targetIndex == null || targetIndex.hasMethod("net.minecraft.server.network.ServerPlayNetworkHandler", "getConnectionAddress")) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "getAddress" || mc.arguments.isNotEmpty()) continue
                    val connAccess = mc.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (connAccess.nameAsString != "connection") continue
                    val handlerExpr = connAccess.scope
                    val handlerType = resolver.resolveExprType(handlerExpr)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(handlerType, setOf("net.minecraft.server.network.ServerPlayNetworkHandler"))) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    val repl = MethodCallExpr(handlerExpr.clone(), "getConnectionAddress")
                    mc.replace(repl)
                    mark("fabric1192.network-handler", line, "Migrate private ServerPlayNetworkHandler.connection.getAddress() -> getConnectionAddress()", before, repl.toString())
                }
            }
            val loginConnNonPublic = targetIndex == null ||
                (targetIndex.hasField("net.minecraft.server.network.ServerLoginNetworkHandler", "connection") &&
                    !targetIndex.isFieldPublic("net.minecraft.server.network.ServerLoginNetworkHandler", "connection"))
            if (loginConnNonPublic) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString != "connection") continue
                    val handlerType = resolver.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(handlerType, setOf("net.minecraft.server.network.ServerLoginNetworkHandler"))) continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    if (mixinPkg == null) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.network-handler",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] ServerLoginNetworkHandler.connection narrowed to package-private in 1.20.1 and project declares no mixins.json for accessor generation."
                            )
                        )
                        continue
                    }
                    val accFqn = if (mixinPkg.isEmpty()) LOGIN_ACCESSOR_SIMPLE else "$mixinPkg.$LOGIN_ACCESSOR_SIMPLE"
                    val accRef = if (resolver.isSimpleNameSafeAt(fa, LOGIN_ACCESSOR_SIMPLE, accFqn, willImportTarget = true)) {
                        importsToAdd.add(accFqn)
                        LOGIN_ACCESSOR_SIMPLE
                    } else accFqn
                    val before = fa.toString()
                    val replSrc = "(($accRef) ${fa.scope}).modporter\$getConnection()"
                    fa.replace(parseExpr(replSrc))
                    needsLoginHandlerAccessor = true
                    mark("fabric1192.network-handler", line, "Route package-private ServerLoginNetworkHandler.connection through generated $LOGIN_ACCESSOR_SIMPLE", before, replSrc)
                }
            }

            // 4e2. Rule: fabric1192.item-renderer (ItemRenderer.renderItem 7-arg -> 8-arg with @Nullable World = null)
            val hasRenderItem8 = targetIndex == null ||
                (targetIndex.hasMethodWithArity("net.minecraft.client.render.item.ItemRenderer", "renderItem", 8) &&
                    !targetIndex.hasMethodWithArity("net.minecraft.client.render.item.ItemRenderer", "renderItem", 7))
            if (hasRenderItem8) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "renderItem" || mc.arguments.size != 7) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val recvType = resolver.resolveExprType(scope)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.client.render.item.ItemRenderer"))) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    mc.arguments.add(6, NullLiteralExpr())
                    mark("fabric1192.item-renderer", line, "Insert 1.20.1 @Nullable World argument into 7-arg ItemRenderer.renderItem(...)", before, mc.toString())
                }
            }

            // 4e3. Rule: fabric1192.biome-api
            //      - Biome.getPrecipitation() -> Biome.getPrecipitation(BlockPos)
            //      - Biome.getDownfall() -> ModPorterBiomeBridge.getDownfall(biome) (via Fabric v2 AccessWidener)
            //      - Biome.hasHighHumidity() -> (ModPorterBiomeBridge.getDownfall(biome) > 0.85F)
            val hasBiomePrecip1 = targetIndex == null ||
                (targetIndex.hasMethodWithArity("net.minecraft.world.biome.Biome", "getPrecipitation", 1) &&
                    !targetIndex.hasMethodWithArity("net.minecraft.world.biome.Biome", "getPrecipitation", 0))
            val hasBiomeDownfallWeather = targetIndex == null ||
                (!targetIndex.hasMethod("net.minecraft.world.biome.Biome", "getDownfall") &&
                    targetIndex.hasField("net.minecraft.world.biome.Biome", "weather") &&
                    targetIndex.hasMethod("net.minecraft.world.biome.Biome\$Weather", "downfall"))
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.arguments.isNotEmpty()) continue
                val scope = mc.scope.orElse(null) ?: continue
                val recvType = resolver.resolveExprType(scope)?.replace('$', '.') ?: continue
                if (recvType != "net.minecraft.world.biome.Biome") continue
                val line = mc.begin.map { it.line }.orElse(1)
                val before = mc.toString()
                when (mc.nameAsString) {
                    "getPrecipitation" -> if (hasBiomePrecip1) {
                        val posArg = resolver.findNearestVarOfType(mc, setOf("net.minecraft.util.math.BlockPos")) ?: run {
                            if (resolver.isSimpleNameSafeAt(mc, "BlockPos", "net.minecraft.util.math.BlockPos", willImportTarget = true)) {
                                importsToAdd.add("net.minecraft.util.math.BlockPos")
                                "BlockPos.ORIGIN"
                            } else "net.minecraft.util.math.BlockPos.ORIGIN"
                        }
                        mc.addArgument(parseExpr(posArg))
                        mark("fabric1192.biome-api", line, "Migrate 0-arg Biome.getPrecipitation() -> getPrecipitation($posArg)", before, mc.toString())
                    }
                    "getDownfall" -> if (hasBiomeDownfallWeather) {
                        val bRef = bridgeRef(resolver, mc, biomeBridgeFqn, BIOME_BRIDGE_SIMPLE, importsToAdd)
                        val replSrc = "$bRef.getDownfall($scope)"
                        mc.replace(parseExpr(replSrc))
                        needsBiomeBridge = true
                        mark("fabric1192.biome-api", line, "Migrate removed Biome.getDownfall() via $BIOME_BRIDGE_SIMPLE + AccessWidener", before, replSrc)
                    }
                    "hasHighHumidity" -> if (hasBiomeDownfallWeather) {
                        val bRef = bridgeRef(resolver, mc, biomeBridgeFqn, BIOME_BRIDGE_SIMPLE, importsToAdd)
                        val replSrc = "($bRef.getDownfall($scope) > 0.85F)"
                        mc.replace(parseExpr(replSrc))
                        needsBiomeBridge = true
                        mark("fabric1192.biome-api", line, "Migrate removed Biome.hasHighHumidity() via $BIOME_BRIDGE_SIMPLE (> 0.85F)", before, replSrc)
                    }
                }
            }

            // 4e3b. Rule: fabric1192.block-api
            //       - Block.isTranslucent(BlockState, BlockView, BlockPos) -> isTransparent(BlockState, BlockView, BlockPos)
            //       - ItemUsageContext/ItemPlacementContext.getPlayerFacing() -> getHorizontalPlayerFacing()
            val hasIsTransparent = targetIndex == null ||
                (targetIndex.hasMethod("net.minecraft.block.Block", "isTransparent") &&
                    !targetIndex.hasMethod("net.minecraft.block.Block", "isTranslucent"))
            if (hasIsTransparent) {
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val clsFqn = resolver.typeDeclFqn(cd)
                    if (!resolver.isSubtypeOrEqual(clsFqn, setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock"))) continue
                    for (md in cd.methods) {
                        if (md.nameAsString == "isTranslucent" && md.parameters.size == 3) {
                            val line = md.begin.map { it.line }.orElse(1)
                            val before = md.declarationAsString
                            md.setName("isTransparent")
                            mark("fabric1192.block-api", line, "Rename Block.isTranslucent override -> isTransparent", before, md.declarationAsString)
                        }
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString != "isTranslucent" || mc.arguments.size != 3) continue
                    val scope = mc.scope.orElse(null)
                    val isBlock = if (scope != null) {
                        val t = resolver.resolveExprType(scope)?.replace('$', '.')
                        t != null && resolver.isSubtypeOrEqual(t, setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock"))
                    } else {
                        resolver.isInsideTypeOrMixin(mc, setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock"))
                    }
                    if (isBlock) {
                        val before = mc.toString()
                        mc.setName("isTransparent")
                        mark("fabric1192.block-api", mc.begin.map { it.line }.orElse(1), "Rename Block.isTranslucent call -> isTransparent", before, mc.toString())
                    }
                }
            }
            val hasHorizontalFacing = targetIndex == null ||
                (targetIndex.hasMethod("net.minecraft.item.ItemUsageContext", "getHorizontalPlayerFacing") &&
                    !targetIndex.hasMethod("net.minecraft.item.ItemUsageContext", "getPlayerFacing"))
            if (hasHorizontalFacing) {
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString != "getPlayerFacing" || mc.arguments.isNotEmpty()) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val t = resolver.resolveExprType(scope)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(t, setOf("net.minecraft.item.ItemUsageContext"))) continue
                    val before = mc.toString()
                    mc.setName("getHorizontalPlayerFacing")
                    mark("fabric1192.block-api", mc.begin.map { it.line }.orElse(1), "Rename ItemUsageContext.getPlayerFacing() -> getHorizontalPlayerFacing()", before, mc.toString())
                }
            }
            val hasFlowableIsInfiniteWorld = targetIndex == null ||
                (targetIndex.hasMethodWithArity("net.minecraft.fluid.FlowableFluid", "isInfinite", 1) &&
                    !targetIndex.hasMethodWithArity("net.minecraft.fluid.FlowableFluid", "isInfinite", 0))
            if (hasFlowableIsInfiniteWorld) {
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(cd), setOf("net.minecraft.fluid.FlowableFluid"))) continue
                    for (md in cd.methods) {
                        if (md.nameAsString == "isInfinite" && md.parameters.isEmpty()) {
                            val before = md.declarationAsString
                            val worldType = if (resolver.isSimpleNameSafeAt(md, "World", "net.minecraft.world.World", willImportTarget = true)) {
                                importsToAdd.add("net.minecraft.world.World")
                                ClassOrInterfaceType(null, "World")
                            } else resolver.buildQualifiedType("net.minecraft.world.World")
                            md.addParameter(Parameter(worldType, "world"))
                            mark("fabric1192.block-api", md.begin.map { it.line }.orElse(1), "Add World parameter to FlowableFluid.isInfinite(World)", before, md.declarationAsString)
                        }
                    }
                }
            }
            val hasScheduleTick = targetIndex == null ||
                (targetIndex.hasMethod("net.minecraft.world.WorldAccess", "scheduleFluidTick") &&
                    !targetIndex.hasMethod("net.minecraft.world.WorldAccess", "createAndScheduleFluidTick"))
            if (hasScheduleTick) {
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    val renamed = when (mc.nameAsString) {
                        "createAndScheduleFluidTick" -> "scheduleFluidTick"
                        "createAndScheduleBlockTick" -> "scheduleBlockTick"
                        else -> null
                    } ?: continue
                    val sc = mc.scope.orElse(null)
                    val isWa = if (sc != null) {
                        val t = resolver.resolveExprType(sc)?.replace('$', '.')
                        t != null && resolver.isSubtypeOrEqual(t, setOf("net.minecraft.world.WorldAccess"))
                    } else {
                        resolver.isInsideTypeOrMixin(mc, setOf("net.minecraft.world.WorldAccess"))
                    }
                    if (isWa) {
                        val before = mc.toString()
                        mc.setName(renamed)
                        mark("fabric1192.block-api", mc.begin.map { it.line }.orElse(1), "Rename WorldAccess.${mc.nameAsString} -> $renamed", before, mc.toString())
                    }
                }
            }

            // 4e3c. Rule: fabric1192.screen-handler
            //       - ScreenHandler.transferSlot(PlayerEntity, int) -> quickMove(PlayerEntity, int)
            //       - ScreenHandler.close(PlayerEntity) -> onClosed(PlayerEntity)
            //       - new ScreenHandlerType<>(factory) -> new ScreenHandlerType<>(factory, FeatureFlags.VANILLA_FEATURES)
            //       - TextFieldWidget.setTextFieldFocused(boolean) -> setFocused(boolean)
            val hasQuickMove = targetIndex == null ||
                (targetIndex.hasMethod("net.minecraft.screen.ScreenHandler", "quickMove") &&
                    !targetIndex.hasMethod("net.minecraft.screen.ScreenHandler", "transferSlot"))
            if (hasQuickMove) {
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(cd), setOf("net.minecraft.screen.ScreenHandler"))) continue
                    for (md in cd.methods) {
                        if (md.nameAsString == "transferSlot" && md.parameters.size == 2) {
                            val before = md.declarationAsString
                            md.setName("quickMove")
                            mark("fabric1192.screen-handler", md.begin.map { it.line }.orElse(1), "Rename ScreenHandler.transferSlot override -> quickMove", before, md.declarationAsString)
                        }
                    }
                }
                for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                    val body = oce.anonymousClassBody.orElse(null) ?: continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(tFqn, setOf("net.minecraft.screen.ScreenHandler"))) continue
                    for (md in body.filterIsInstance<MethodDeclaration>()) {
                        if (md.nameAsString == "transferSlot" && md.parameters.size == 2) {
                            val before = md.declarationAsString
                            md.setName("quickMove")
                            mark("fabric1192.screen-handler", md.begin.map { it.line }.orElse(1), "Rename anonymous ScreenHandler.transferSlot override -> quickMove", before, md.declarationAsString)
                        }
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString != "transferSlot" || mc.arguments.size != 2) continue
                    val sc = mc.scope.orElse(null)
                    val isSh = if (sc != null) {
                        val t = resolver.resolveExprType(sc)?.replace('$', '.')
                        t != null && resolver.isSubtypeOrEqual(t, setOf("net.minecraft.screen.ScreenHandler"))
                    } else {
                        resolver.isInsideTypeOrMixin(mc, setOf("net.minecraft.screen.ScreenHandler"))
                    }
                    if (isSh) {
                        val before = mc.toString()
                        mc.setName("quickMove")
                        mark("fabric1192.screen-handler", mc.begin.map { it.line }.orElse(1), "Rename ScreenHandler.transferSlot call -> quickMove", before, mc.toString())
                    }
                }
            }
            val hasOnClosed = targetIndex == null ||
                (targetIndex.hasMethod("net.minecraft.screen.ScreenHandler", "onClosed") &&
                    !targetIndex.hasMethod("net.minecraft.screen.ScreenHandler", "close"))
            if (hasOnClosed) {
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    if (!resolver.isSubtypeOrEqual(resolver.typeDeclFqn(cd), setOf("net.minecraft.screen.ScreenHandler"))) continue
                    for (md in cd.methods) {
                        if (md.nameAsString == "close" && md.parameters.size == 1) {
                            val before = md.declarationAsString
                            md.setName("onClosed")
                            mark("fabric1192.screen-handler", md.begin.map { it.line }.orElse(1), "Rename ScreenHandler.close override -> onClosed", before, md.declarationAsString)
                        }
                    }
                }
                for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                    val body = oce.anonymousClassBody.orElse(null) ?: continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(tFqn, setOf("net.minecraft.screen.ScreenHandler"))) continue
                    for (md in body.filterIsInstance<MethodDeclaration>()) {
                        if (md.nameAsString == "close" && md.parameters.size == 1) {
                            val before = md.declarationAsString
                            md.setName("onClosed")
                            mark("fabric1192.screen-handler", md.begin.map { it.line }.orElse(1), "Rename anonymous ScreenHandler.close override -> onClosed", before, md.declarationAsString)
                        }
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString != "close" || mc.arguments.size != 1) continue
                    val sc = mc.scope.orElse(null)
                    val isSh = if (sc != null) {
                        val t = resolver.resolveExprType(sc)?.replace('$', '.')
                        (t != null && resolver.isSubtypeOrEqual(t, setOf("net.minecraft.screen.ScreenHandler"))) ||
                            (sc is FieldAccessExpr && sc.nameAsString == "currentScreenHandler")
                    } else {
                        resolver.isInsideTypeOrMixin(mc, setOf("net.minecraft.screen.ScreenHandler"))
                    }
                    if (isSh) {
                        val before = mc.toString()
                        mc.setName("onClosed")
                        mark("fabric1192.screen-handler", mc.begin.map { it.line }.orElse(1), "Rename ScreenHandler.close call -> onClosed", before, mc.toString())
                    }
                }
            }
            val hasSht2Arg = targetIndex == null ||
                (targetIndex.hasConstructorWithArity("net.minecraft.screen.ScreenHandlerType", 2) &&
                    !targetIndex.hasConstructorWithArity("net.minecraft.screen.ScreenHandlerType", 1))
            if (hasSht2Arg) {
                for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                    if (oce.arguments.size != 1) continue
                    if (resolver.resolveTypeFqn(oce.type)?.replace('$', '.') != "net.minecraft.screen.ScreenHandlerType") continue
                    val ffRef = if (resolver.isSimpleNameSafeAt(oce, "FeatureFlags", "net.minecraft.resource.featuretoggle.FeatureFlags", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.resource.featuretoggle.FeatureFlags")
                        "FeatureFlags"
                    } else "net.minecraft.resource.featuretoggle.FeatureFlags"
                    val before = oce.toString()
                    oce.addArgument(parseExpr("$ffRef.VANILLA_FEATURES"))
                    mark("fabric1192.screen-handler", oce.begin.map { it.line }.orElse(1), "Append FeatureFlags.VANILLA_FEATURES to ScreenHandlerType constructor", before, oce.toString())
                }
            }
            val hasTextFieldSetFocused = targetIndex == null ||
                (targetIndex.hasMethod("net.minecraft.client.gui.widget.TextFieldWidget", "setFocused") &&
                    !targetIndex.hasMethod("net.minecraft.client.gui.widget.TextFieldWidget", "setTextFieldFocused"))
            if (hasTextFieldSetFocused) {
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString != "setTextFieldFocused" || mc.arguments.size != 1) continue
                    val sc = mc.scope.orElse(null)
                    val isTf = if (sc != null) {
                        val t = resolver.resolveExprType(sc)?.replace('$', '.')
                        t != null && resolver.isSubtypeOrEqual(t, setOf("net.minecraft.client.gui.widget.TextFieldWidget"))
                    } else {
                        resolver.isInsideTypeOrMixin(mc, setOf("net.minecraft.client.gui.widget.TextFieldWidget"))
                    }
                    if (isTf) {
                        val before = mc.toString()
                        mc.setName("setFocused")
                        mark("fabric1192.screen-handler", mc.begin.map { it.line }.orElse(1), "Rename TextFieldWidget.setTextFieldFocused -> setFocused", before, mc.toString())
                    }
                }
            }

            // 4e3b. TextRenderer.draw(..., boolean seeThrough, int bgColor, int light[, boolean rtl])
            //       -> TextRenderer.TextLayerType (NORMAL / SEE_THROUGH) in 1.19.4/1.20.1
            val hasTextLayerType = targetIndex == null ||
                targetIndex.hasClass("net.minecraft.client.font.TextRenderer\$TextLayerType")
            if (hasTextLayerType) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "draw" || mc.arguments.size !in 10..11) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    val recvType = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.client.font.TextRenderer"))) continue
                    val arg7 = mc.arguments[7]
                    val arg7Type = resolver.resolveExprType(arg7)?.replace('$', '.')
                    val isBoolArg = arg7 is com.github.javaparser.ast.expr.BooleanLiteralExpr ||
                        arg7Type == "boolean" || arg7Type == "java.lang.Boolean"
                    if (!isBoolArg) continue
                    val trRef = if (resolver.isSimpleNameSafeAt(mc, "TextRenderer", "net.minecraft.client.font.TextRenderer", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.client.font.TextRenderer")
                        "TextRenderer"
                    } else "net.minecraft.client.font.TextRenderer"
                    val replSrc = when (arg7) {
                        is com.github.javaparser.ast.expr.BooleanLiteralExpr ->
                            if (arg7.value) "$trRef.TextLayerType.SEE_THROUGH" else "$trRef.TextLayerType.NORMAL"
                        else ->
                            "(($arg7) ? $trRef.TextLayerType.SEE_THROUGH : $trRef.TextLayerType.NORMAL)"
                    }
                    val before = arg7.toString()
                    mc.setArgument(7, parseExpr(replSrc))
                    mark("fabric1192.draw-context", mc.begin.map { it.line }.orElse(1), "Migrate TextRenderer.draw boolean seeThrough -> TextRenderer.TextLayerType", before, replSrc)
                }
            }

            // 4e3c. ItemStack.getEquipSound() & Item.getEquipSound() (removed in 1.19.4) ->
            //       Optional.ofNullable(Equipment.fromStack(...)).map(Equipment::getEquipSound).orElse(null)
            val hasEquipmentFromStack = targetIndex == null ||
                (targetIndex.hasMethod("net.minecraft.item.Equipment", "fromStack") &&
                    !targetIndex.hasMethod("net.minecraft.item.ItemStack", "getEquipSound"))
            val itemEquipSoundRemoved = targetIndex == null || !targetIndex.hasMethod("net.minecraft.item.Item", "getEquipSound")
            if (hasEquipmentFromStack) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "getEquipSound" || mc.arguments.isNotEmpty()) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    val recvType = resolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                    val isStack = recvType == "net.minecraft.item.ItemStack"
                    val isNonEquipItem = !isStack && itemEquipSoundRemoved &&
                        resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.item.Item")) &&
                        !resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.item.Equipment", "net.minecraft.item.ArmorItem", "net.minecraft.item.ElytraItem", "net.minecraft.item.ShieldItem"))
                    if (!isStack && !isNonEquipItem) continue
                    val optRef = if (resolver.isSimpleNameSafeAt(mc, "Optional", "java.util.Optional", willImportTarget = true)) {
                        importsToAdd.add("java.util.Optional")
                        "Optional"
                    } else "java.util.Optional"
                    val eqRef = if (resolver.isSimpleNameSafeAt(mc, "Equipment", "net.minecraft.item.Equipment", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.item.Equipment")
                        "Equipment"
                    } else "net.minecraft.item.Equipment"
                    val before = mc.toString()
                    val stackExpr = if (isStack) "$sc" else "($sc).getDefaultStack()"
                    val replSrc = "$optRef.ofNullable($eqRef.fromStack($stackExpr)).map($eqRef::getEquipSound).orElse(null)"
                    mc.replace(parseExpr(replSrc))
                    mark("fabric1192.sound-event", mc.begin.map { it.line }.orElse(1), "Migrate removed ${if (isStack) "ItemStack" else "Item"}.getEquipSound() -> Equipment.fromStack(...).getEquipSound()", before, replSrc)
                }
            }

            // 4e3d. Concrete subclasses of TameableEntity in Yarn 1.20.1+build.10 must explicitly override
            //       Tameable.method_48926() -> EntityView (TameableEntity's bytecode implementation is ACC_SYNTHETIC,
            //       which javac ignores when checking interface contract satisfaction).
            val needsTameableEntityView = targetIndex == null ||
                targetIndex.hasMethod("net.minecraft.entity.Tameable", "method_48926", "()Lnet/minecraft/world/EntityView;")
            if (needsTameableEntityView) {
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    if (cd.isInterface || cd.isAbstract) continue
                    if (resolver.resolveMixinTargets(cd).isNotEmpty()) continue
                    val clsFqn = resolver.typeDeclFqn(cd)
                    if (!resolver.isSubtypeOrEqual(clsFqn, setOf("net.minecraft.entity.passive.TameableEntity"))) continue
                    var alreadyDeclared = cd.methods.any { it.nameAsString == "method_48926" && it.parameters.isEmpty() }
                    if (!alreadyDeclared) {
                        var curExt = cd.extendedTypes.firstOrNull()?.let { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                        val seenSup = mutableSetOf<String>()
                        while (curExt != null && seenSup.add(curExt)) {
                            val supDecl = allTypes[curExt] as? ClassOrInterfaceDeclaration ?: break
                            if (supDecl.methods.any { it.nameAsString == "method_48926" && it.parameters.isEmpty() }) {
                                alreadyDeclared = true
                                break
                            }
                            curExt = supDecl.extendedTypes.firstOrNull()?.let { extT ->
                                val supCu = supDecl.findCompilationUnit().orElse(null)
                                val supRes = if (supCu != null && supCu !== cu) {
                                    Fabric1192AstResolver(supCu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
                                } else resolver
                                supRes.resolveTypeFqn(extT)?.replace('$', '.')
                            }
                        }
                    }
                    if (alreadyDeclared) continue
                    val evRef = if (resolver.isSimpleNameSafeAt(cd, "EntityView", "net.minecraft.world.EntityView", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.world.EntityView")
                        "EntityView"
                    } else "net.minecraft.world.EntityView"
                    val mDecl = parser.parseBodyDeclaration<MethodDeclaration>("@Override public $evRef method_48926() { return this.getWorld(); }")
                        .result.orElseThrow()
                    cd.addMember(mDecl)
                    mark(
                        "fabric1192.living-entity-api",
                        cd.begin.map { it.line }.orElse(1),
                        "Implement Tameable.method_48926() delegating to this.getWorld() on concrete TameableEntity subclass ${cd.nameAsString} (Yarn 1.20.1 synthetic bridge)",
                        "class ${cd.nameAsString}",
                        "public $evRef method_48926() { return this.getWorld(); }",
                    )
                }
            }

            // 4e4. Rule: fabric1192.worldgen-structure
            //      - <chunkMgr>.getChunkGenerator().getStructurePlacement(entry, noiseCfg) -> <chunkMgr>.getStructurePlacementCalculator().getPlacements(entry)
            //      - <chunkMgr>.getChunkGenerator().getConcentricRingsStartChunks(placement, noiseCfg) -> <chunkMgr>.getStructurePlacementCalculator().getPlacementPositions(placement)
            //      - Structures.<CONST> -> <world>.getRegistryManager().get(RegistryKeys.STRUCTURE).get(StructureKeys.<CONST>)
            val hasCalc = targetIndex == null || targetIndex.hasMethod("net.minecraft.server.world.ServerChunkManager", "getStructurePlacementCalculator")
            if (hasCalc) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.arguments.size != 2) continue
                    val newMeth = when (mc.nameAsString) {
                        "getStructurePlacement" -> "getPlacements"
                        "getConcentricRingsStartChunks" -> "getPlacementPositions"
                        else -> null
                    } ?: continue
                    val genCall = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (genCall.nameAsString != "getChunkGenerator" || genCall.arguments.isNotEmpty()) continue
                    val chunkMgrExpr = genCall.scope.orElse(null) ?: continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    val replSrc = "$chunkMgrExpr.getStructurePlacementCalculator().$newMeth(${mc.arguments[0]})"
                    mc.replace(parseExpr(replSrc))
                    mark("fabric1192.worldgen-structure", line, "Migrate ChunkGenerator.${mc.nameAsString} -> ServerChunkManager.getStructurePlacementCalculator().$newMeth", before, replSrc)
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val owner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (owner != "net.minecraft.world.gen.structure.Structures") continue
                val fieldName = fa.nameAsString
                val line = fa.begin.map { it.line }.orElse(1)
                if (targetIndex != null && !targetIndex.hasField("net.minecraft.world.gen.structure.StructureKeys", fieldName)) {
                    refusals.add(RuleRefusal("fabric1192.worldgen-structure", file, line, "[MISSING_TARGET_SDK] Target StructureKeys missing field '$fieldName' for Structures.$fieldName"))
                    continue
                }
                val worldVar = resolver.findNearestVarOfType(fa, setOf("net.minecraft.world.World"))
                if (worldVar == null) {
                    refusals.add(RuleRefusal("fabric1192.worldgen-structure", file, line, "[NON_LOSSLESS_FEATURE] Cannot resolve removed Structures.$fieldName without an in-scope World for RegistryManager lookup."))
                    continue
                }
                val rkRef = if (resolver.isSimpleNameSafeAt(fa, "RegistryKeys", "net.minecraft.registry.RegistryKeys", willImportTarget = true)) {
                    importsToAdd.add("net.minecraft.registry.RegistryKeys")
                    "RegistryKeys"
                } else "net.minecraft.registry.RegistryKeys"
                val skRef = if (resolver.isSimpleNameSafeAt(fa, "StructureKeys", "net.minecraft.world.gen.structure.StructureKeys", willImportTarget = true)) {
                    importsToAdd.add("net.minecraft.world.gen.structure.StructureKeys")
                    "StructureKeys"
                } else "net.minecraft.world.gen.structure.StructureKeys"
                val before = fa.toString()
                val replSrc = "$worldVar.getRegistryManager().get($rkRef.STRUCTURE).get($skRef.$fieldName)"
                fa.replace(parseExpr(replSrc))
                mark("fabric1192.worldgen-structure", line, "Migrate removed Structures.$fieldName to StructureKeys.$fieldName registry lookup", before, replSrc)
            }
            for (imp in cu.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.world.gen.structure.Structures" &&
                    !stillReferencesFqn(cu, resolver, "net.minecraft.world.gen.structure.Structures")
                ) {
                    importsToRemove.add("net.minecraft.world.gen.structure.Structures")
                    mark("fabric1192.worldgen-structure", imp.begin.map { it.line }.orElse(1), "Remove deleted Structures import", imp.nameAsString, "(removed)")
                }
            }

            // 4e4b. Rule: fabric1192.worldgen-structure
            //       SaplingGenerator.getTreeFeature(Random, boolean) changed return type from
            //       RegistryEntry<? extends ConfiguredFeature<?, ?>> (1.19.2) -> RegistryKey<ConfiguredFeature<?, ?>> (1.20.1)
            val srcIdxForSapling = sdk.sourceIndex
            val saplingTreeIsKey =
                (srcIdxForSapling == null || srcIdxForSapling.hasMethod(
                    "net.minecraft.block.sapling.SaplingGenerator",
                    "getTreeFeature",
                    "(Lnet/minecraft/util/math/random/Random;Z)Lnet/minecraft/util/registry/RegistryEntry;",
                )) &&
                    (targetIndex == null || targetIndex.hasMethod(
                        "net.minecraft.block.sapling.SaplingGenerator",
                        "getTreeFeature",
                        "(Lnet/minecraft/util/math/random/Random;Z)Lnet/minecraft/registry/RegistryKey;",
                    ))
            if (saplingTreeIsKey) {
                fun evalStringConcat(e: Expression): String? = when (e) {
                    is StringLiteralExpr -> e.value
                    is EnclosedExpr -> evalStringConcat(e.inner)
                    is BinaryExpr -> if (e.operator == BinaryExpr.Operator.PLUS) {
                        val l = evalStringConcat(e.left)
                        val r = evalStringConcat(e.right)
                        if (l != null && r != null) l + r else null
                    } else null
                    else -> null
                }
                val oldTargets = setOf(
                    "Lnet/minecraft/block/sapling/SaplingGenerator;getTreeFeature(Lnet/minecraft/util/math/random/Random;Z)Lnet/minecraft/util/registry/RegistryEntry;",
                    "Lnet/minecraft/block/sapling/SaplingGenerator;getTreeFeature(Lnet/minecraft/util/math/random/Random;Z)Lnet/minecraft/registry/entry/RegistryEntry;",
                )
                val newTargetDesc = "Lnet/minecraft/block/sapling/SaplingGenerator;getTreeFeature(Lnet/minecraft/util/math/random/Random;Z)Lnet/minecraft/registry/RegistryKey;"
                val entryOnlyMethods = setOf("value", "getKey", "matchesKey", "matchesId", "isIn", "getType", "hasKeyAndValue", "streamTags", "getKeyOrValue", "matches")
                for (td in cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
                    val targets = resolver.resolveMixinTargets(td)
                    if ("net.minecraft.block.sapling.SaplingGenerator" !in targets) continue
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        val isModVar = md.annotations.any { it.nameAsString.substringAfterLast('.') == "ModifyVariable" }
                        val isRedirect = md.annotations.any { it.nameAsString.substringAfterLast('.') == "Redirect" }
                        if (!isModVar && !isRedirect) continue
                        val matchingPairs = mutableListOf<com.github.javaparser.ast.expr.MemberValuePair>()
                        for (ann in md.annotations) {
                            val an = ann.nameAsString.substringAfterLast('.')
                            if (an != "ModifyVariable" && an != "Redirect") continue
                            for (atAnn in ann.findAll(NormalAnnotationExpr::class.java)) {
                                if (atAnn.nameAsString.substringAfterLast('.') != "At") continue
                                val pair = atAnn.pairs.firstOrNull { it.nameAsString == "target" } ?: continue
                                val evaluated = evalStringConcat(pair.value) ?: continue
                                if (evaluated in oldTargets) matchingPairs.add(pair)
                            }
                        }
                        if (matchingPairs.isEmpty()) continue
                        val retName = (md.type as? ClassOrInterfaceType)?.nameAsString
                        if (retName != "RegistryEntry") continue
                        val firstParam = if (isModVar) md.parameters.firstOrNull() else null
                        if (isModVar && (firstParam == null || (firstParam.type as? ClassOrInterfaceType)?.nameAsString != "RegistryEntry")) {
                            continue
                        }
                        val line = md.begin.map { it.line }.orElse(1)
                        val usesEntryMethods = firstParam != null && md.body.map { body ->
                            body.findAll(MethodCallExpr::class.java).any { mc ->
                                val sc = mc.scope.orElse(null) as? NameExpr
                                sc?.nameAsString == firstParam.nameAsString && mc.nameAsString in entryOnlyMethods
                            }
                        }.orElse(false)
                        if (usesEntryMethods) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric1192.worldgen-structure",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] SaplingGenerator.getTreeFeature Mixin calls RegistryEntry-specific methods on '${firstParam!!.nameAsString}' after 1.20.1 changed the return type to RegistryKey."
                                )
                            )
                            continue
                        }
                        val keyRef = if (resolver.isSimpleNameSafeAt(md, "RegistryKey", "net.minecraft.registry.RegistryKey", willImportTarget = true)) {
                            importsToAdd.add("net.minecraft.registry.RegistryKey")
                            "RegistryKey"
                        } else "net.minecraft.registry.RegistryKey"
                        val newType = parser.parseType("$keyRef<ConfiguredFeature<?, ?>>").result.orElseThrow()
                        for (pair in matchingPairs) {
                            val before = pair.value.toString()
                            pair.setValue(StringLiteralExpr(newTargetDesc))
                            mark("fabric1192.worldgen-structure", pair.begin.map { it.line }.orElse(line), "Update SaplingGenerator.getTreeFeature @At target return descriptor to RegistryKey", before, "\"$newTargetDesc\"")
                        }
                        val oldRet = md.type.toString()
                        md.setType(newType.clone())
                        mark("fabric1192.worldgen-structure", line, "Migrate SaplingGenerator.getTreeFeature Mixin return type RegistryEntry -> RegistryKey", oldRet, newType.toString())
                        if (firstParam != null) {
                            val oldP = firstParam.type.toString()
                            firstParam.setType(newType.clone())
                            mark("fabric1192.worldgen-structure", firstParam.begin.map { it.line }.orElse(line), "Migrate SaplingGenerator.getTreeFeature @ModifyVariable param RegistryEntry -> RegistryKey", oldP, newType.toString())
                        }
                        if (!stillReferencesFqn(cu, resolver, "net.minecraft.util.registry.RegistryEntry")) {
                            importsToRemove.add("net.minecraft.util.registry.RegistryEntry")
                        }
                    }
                }
            }

            // 4e5. Rule: fabric1192.mixin-accessor-rename
            //      SDK-verified 1.19.2 -> 1.20.1 field renames for Mixin @Accessor, Mixin @Shadow, and direct field accesses
            for (td in cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
                val targets = resolver.resolveMixinTargets(td)
                if (targets.isEmpty()) continue
                // @Accessor("oldField") -> @Accessor("newField")
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations) {
                        val annName = ann.nameAsString.substringAfterLast('.')
                        if (annName != "Accessor") continue
                        val strLit = when (ann) {
                            is SingleMemberAnnotationExpr -> ann.memberValue as? StringLiteralExpr
                            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr
                            else -> null
                        } ?: continue
                        val oldField = strLit.value
                        for (tgt in targets) {
                            val newField = RENAMED_FIELDS[tgt to oldField] ?: continue
                            val validInTarget = targetIndex == null ||
                                (targetIndex.hasField(tgt, newField) && !targetIndex.hasField(tgt, oldField))
                            if (!validInTarget) continue
                            val line = strLit.begin.map { it.line }.orElse(1)
                            strLit.setValue(newField)
                            mark("fabric1192.mixin-accessor-rename", line, "Rename Mixin @Accessor field '$oldField' -> '$newField' on $tgt", "@Accessor(\"$oldField\")", "@Accessor(\"$newField\")")
                            break
                        }
                    }
                }
                // @Shadow field oldField -> newField (+ references inside the Mixin class)
                // Also fail closed when a Minecraft @Shadow field was removed in 1.20.1 with no lossless rename.
                fun resolveInIndex(idx: Fabric1192SdkContext.BytecodeIndex, fqn: String): String? {
                    var cand = fqn
                    repeat(4) {
                        if (idx.hasClass(cand)) return cand
                        val dot = cand.lastIndexOf('.')
                        if (dot < 0) return null
                        cand = cand.substring(0, dot) + '$' + cand.substring(dot + 1)
                    }
                    return null
                }
                for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                    val shadowAnn = fd.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Shadow" } ?: continue
                    val skipExistenceCheck = shadowAnn is NormalAnnotationExpr && shadowAnn.pairs.any { p ->
                        p.nameAsString == "aliases" ||
                            p.nameAsString == "prefix" ||
                            (p.nameAsString == "remap" && (p.value as? BooleanLiteralExpr)?.value == false)
                    }
                    for (v in fd.variables) {
                        val oldField = v.nameAsString
                        var renamed = false
                        for (tgt in targets) {
                            val newField = RENAMED_FIELDS[tgt to oldField] ?: continue
                            val validInTarget = targetIndex == null ||
                                (targetIndex.hasField(tgt, newField) && !targetIndex.hasField(tgt, oldField))
                            if (!validInTarget) continue
                            val line = v.begin.map { it.line }.orElse(1)
                            v.setName(newField)
                            mark("fabric1192.mixin-accessor-rename", line, "Rename Mixin @Shadow field '$oldField' -> '$newField' on $tgt", oldField, newField)
                            for (fa in td.findAll(FieldAccessExpr::class.java)) {
                                if (fa.nameAsString == oldField && fa.scope is ThisExpr) {
                                    fa.setName(newField)
                                    mark("fabric1192.mixin-accessor-rename", fa.begin.map { it.line }.orElse(1), "Update this.$oldField -> this.$newField for renamed @Shadow", "this.$oldField", "this.$newField")
                                }
                            }
                            for (ne in td.findAll(NameExpr::class.java)) {
                                if (ne.nameAsString != oldField) continue
                                if (resolver.hasLocalOrParamNamed(ne, oldField)) continue
                                ne.setName(newField)
                                mark("fabric1192.mixin-accessor-rename", ne.begin.map { it.line }.orElse(1), "Update $oldField -> $newField for renamed @Shadow", oldField, newField)
                            }
                            renamed = true
                            break
                        }
                        if (!renamed && !skipExistenceCheck && targetIndex != null && '$' !in oldField && targets.all { it.startsWith("net.minecraft.") }) {
                            val resolvedTargets = targets.mapNotNull { tgt ->
                                val mapped = classRenames[tgt] ?: tgt
                                resolveInIndex(targetIndex, mapped)
                            }
                            if (resolvedTargets.size == targets.size && resolvedTargets.none { targetIndex.hasFieldInHierarchy(it, oldField) }) {
                                val srcIdx = sdk.sourceIndex
                                val existedInSource = srcIdx == null || targets.any { tgt ->
                                    resolveInIndex(srcIdx, tgt)?.let { srcIdx.hasFieldInHierarchy(it, oldField) } == true
                                }
                                if (existedInSource) {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric1192.mixin-accessor-rename",
                                            file,
                                            v.begin.map { it.line }.orElse(1),
                                            "[NON_LOSSLESS_FEATURE] Mixin @Shadow field '$oldField' on ${targets.joinToString()} was removed or restructured in Minecraft 1.20.1 with no proven lossless field rename."
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // Regular field accesses `<owner>.oldField` -> `<owner>.newField`
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (resolver.resolveStaticTypeExpr(fa.scope) != null) continue
                val recvType = resolver.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
                for ((pair, newField) in RENAMED_FIELDS) {
                    val (ownerFqn, oldField) = pair
                    if (fa.nameAsString != oldField) continue
                    if (!resolver.isSubtypeOrEqual(recvType, setOf(ownerFqn))) continue
                    val validInTarget = targetIndex == null ||
                        (targetIndex.hasField(ownerFqn, newField) && !targetIndex.hasField(ownerFqn, oldField))
                    if (!validInTarget) continue
                    val before = fa.toString()
                    fa.setName(newField)
                    mark("fabric1192.mixin-accessor-rename", fa.begin.map { it.line }.orElse(1), "Rename $ownerFqn.$oldField -> $newField", before, fa.toString())
                    break
                }
            }

            // 4f. Rule: fabric1192.command-feedback (ServerCommandSource.sendFeedback(text, broadcast) -> sendFeedback(() -> text, broadcast))
            if (targetIndex == null || targetIndex.hasMethod("net.minecraft.server.command.ServerCommandSource", "sendFeedback", "(Ljava/util/function/Supplier;Z)V")) {
                val hasServerCommandImports = cu.imports.any {
                    it.nameAsString == "net.minecraft.server.command.ServerCommandSource" ||
                        it.nameAsString == "net.minecraft.server.command.CommandManager" ||
                        it.nameAsString.startsWith("net.minecraft.server.command.")
                }
                fun isBrigadierExecutesParam(varName: String, anchor: com.github.javaparser.ast.Node): Boolean {
                    if (!hasServerCommandImports) return false
                    var cur: com.github.javaparser.ast.Node? = anchor
                    while (true) {
                        val node = cur ?: break
                        if (node is LambdaExpr && node.parameters.size == 1 &&
                            node.parameters[0].nameAsString == varName && node.parameters[0].type.isUnknownType
                        ) {
                            val call = node.parentNode.orElse(null) as? MethodCallExpr
                            if (call != null && call.nameAsString == "executes" && call.arguments.size == 1) return true
                        }
                        cur = node.parentNode.orElse(null)
                    }
                    return false
                }
                fun isInferredServerCommandSource(expr: Expression): Boolean {
                    if (expr is MethodCallExpr && expr.nameAsString == "getSource" && expr.arguments.isEmpty()) {
                        val recv = expr.scope.orElse(null) as? NameExpr ?: return false
                        return isBrigadierExecutesParam(recv.nameAsString, expr)
                    }
                    if (expr is NameExpr) {
                        var cur: com.github.javaparser.ast.Node? = expr
                        while (true) {
                            val node = cur ?: break
                            if (node is BlockStmt) {
                                for (st in node.statements) {
                                    val vd = (st as? ExpressionStmt)?.expression?.let { it as? VariableDeclarationExpr }
                                        ?.variables?.firstOrNull { it.nameAsString == expr.nameAsString }
                                    if (vd != null) {
                                        val init = vd.initializer.orElse(null) ?: return false
                                        return isInferredServerCommandSource(init)
                                    }
                                }
                            }
                            cur = node.parentNode.orElse(null)
                        }
                    }
                    return false
                }

                var feedbackCounter = 0
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "sendFeedback" || mc.arguments.size != 2) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val recvType = resolver.resolveExprType(scope)?.replace('$', '.')
                    val isServerSource = (recvType != null && resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.server.command.ServerCommandSource"))) ||
                        (recvType == null && isInferredServerCommandSource(scope))
                    if (!isServerSource) continue
                    val arg0 = mc.arguments[0]
                    if (arg0 is LambdaExpr || arg0 is MethodReferenceExpr) continue
                    val arg0Type = resolver.resolveExprType(arg0)?.replace('$', '.')
                    if (arg0Type == "java.util.function.Supplier") continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()

                    // Check if arg0 captures any non-effectively-final local variable (e.g. loop counter `i`)
                    val callable = mc.findAncestor(CallableDeclaration::class.java).orElse(null)
                    val mutatedLocals = hashSetOf<String>()
                    if (callable != null) {
                        for (ae in callable.findAll(AssignExpr::class.java)) {
                            (ae.target as? NameExpr)?.let { mutatedLocals.add(it.nameAsString) }
                        }
                        for (ue in callable.findAll(UnaryExpr::class.java)) {
                            if (ue.operator in setOf(
                                    UnaryExpr.Operator.PREFIX_INCREMENT,
                                    UnaryExpr.Operator.POSTFIX_INCREMENT,
                                    UnaryExpr.Operator.PREFIX_DECREMENT,
                                    UnaryExpr.Operator.POSTFIX_DECREMENT,
                                )
                            ) {
                                (ue.expression as? NameExpr)?.let { mutatedLocals.add(it.nameAsString) }
                            }
                        }
                    }
                    val capturesMutatedLocal = mutatedLocals.isNotEmpty() && arg0.findAll(NameExpr::class.java).any { ne ->
                        ne.nameAsString in mutatedLocals && resolver.hasLocalOrParamNamed(ne, ne.nameAsString)
                    }
                    if (capturesMutatedLocal) {
                        val exprStmt = mc.parentNode.orElse(null) as? ExpressionStmt
                        val hoistedName = run {
                            val usedNames = callable?.findAll(NameExpr::class.java)?.map { it.nameAsString }?.toSet().orEmpty() +
                                callable?.findAll(VariableDeclarator::class.java)?.map { it.nameAsString }?.toSet().orEmpty()
                            var cand: String
                            do {
                                feedbackCounter++
                                cand = "__mpFeedback$feedbackCounter"
                            } while (cand in usedNames)
                            cand
                        }
                        val declStmt = exprStmt?.let {
                            parser.parseStatement("final var $hoistedName = $arg0;").result.orElse(null)
                        }
                        val hoisted = if (exprStmt != null && declStmt != null) {
                            when (val parent = exprStmt.parentNode.orElse(null)) {
                                is BlockStmt -> {
                                    val idx = parent.statements.indexOf(exprStmt)
                                    if (idx >= 0) {
                                        parent.statements.add(idx, declStmt)
                                        true
                                    } else false
                                }
                                is IfStmt -> {
                                    when {
                                        parent.thenStmt === exprStmt -> {
                                            parent.setThenStmt(BlockStmt(NodeList(declStmt, exprStmt)))
                                            true
                                        }
                                        parent.elseStmt.orElse(null) === exprStmt -> {
                                            parent.setElseStmt(BlockStmt(NodeList(declStmt, exprStmt)))
                                            true
                                        }
                                        else -> false
                                    }
                                }
                                is ForStmt -> if (parent.body === exprStmt) {
                                    parent.setBody(BlockStmt(NodeList(declStmt, exprStmt)))
                                    true
                                } else false
                                is ForEachStmt -> if (parent.body === exprStmt) {
                                    parent.setBody(BlockStmt(NodeList(declStmt, exprStmt)))
                                    true
                                } else false
                                is WhileStmt -> if (parent.body === exprStmt) {
                                    parent.setBody(BlockStmt(NodeList(declStmt, exprStmt)))
                                    true
                                } else false
                                is DoStmt -> if (parent.body === exprStmt) {
                                    parent.setBody(BlockStmt(NodeList(declStmt, exprStmt)))
                                    true
                                } else false
                                else -> false
                            }
                        } else false
                        if (!hoisted) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric1192.command-feedback",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] sendFeedback argument captures non-effectively-final local variable in non-hoistable expression context."
                                )
                            )
                            continue
                        }
                        mc.setArgument(0, parseExpr("() -> $hoistedName"))
                        mark("fabric1192.command-feedback", line, "Hoist non-effectively-final sendFeedback argument and wrap in Supplier<Text>", before, mc.toString())
                    } else {
                        val wrapped = parseExpr("() -> $arg0")
                        mc.setArgument(0, wrapped)
                        mark("fabric1192.command-feedback", line, "Wrap ServerCommandSource.sendFeedback(Text, boolean) text argument in Supplier<Text>", before, mc.toString())
                    }
                }
            }

            // 4h. Rule: fabric1192.shader-program (GameRenderer.get*Shader -> GameRenderer.get*Program)
            val gameRendererFqn = "net.minecraft.client.render.GameRenderer"
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val oldName = mc.nameAsString
                if (!oldName.startsWith("get") || !oldName.endsWith("Shader") || oldName == "getShader" || mc.arguments.isNotEmpty()) continue
                val scope = mc.scope.orElse(null) ?: continue
                if (resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') != gameRendererFqn) continue
                val newName = oldName.removeSuffix("Shader") + "Program"
                val srcOk = sdk.sourceIndex == null || sdk.sourceIndex!!.hasMethod(gameRendererFqn, oldName)
                val tgtOk = targetIndex == null || targetIndex.hasMethod(gameRendererFqn, newName)
                if (!srcOk || !tgtOk) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val before = mc.toString()
                mc.setName(newName)
                mark("fabric1192.shader-program", line, "Migrate GameRenderer.$oldName() -> GameRenderer.$newName()", before, mc.toString())
            }
            for (mref in cu.findAll(MethodReferenceExpr::class.java).toList()) {
                val oldName = mref.identifier
                if (!oldName.startsWith("get") || !oldName.endsWith("Shader") || oldName == "getShader") continue
                if (resolver.resolveStaticTypeExpr(mref.scope)?.replace('$', '.') != gameRendererFqn) continue
                val newName = oldName.removeSuffix("Shader") + "Program"
                val srcOk = sdk.sourceIndex == null || sdk.sourceIndex!!.hasMethod(gameRendererFqn, oldName)
                val tgtOk = targetIndex == null || targetIndex.hasMethod(gameRendererFqn, newName)
                if (!srcOk || !tgtOk) continue
                val line = mref.begin.map { it.line }.orElse(1)
                val before = mref.toString()
                mref.setIdentifier(newName)
                mark("fabric1192.shader-program", line, "Migrate GameRenderer::$oldName -> GameRenderer::$newName", before, mref.toString())
            }

            // 4i. Rule: fabric1192.tooltip-context (TooltipContext.Default.NORMAL -> TooltipContext.BASIC)
            if (targetIndex == null || targetIndex.hasField("net.minecraft.client.item.TooltipContext", "BASIC")) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString != "NORMAL" && fa.nameAsString != "ADVANCED") continue
                    val owner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                    if (owner != "net.minecraft.client.item.TooltipContext.Default") continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    val before = fa.toString()
                    val tcRef = if (resolver.isSimpleNameSafeAt(fa, "TooltipContext", "net.minecraft.client.item.TooltipContext", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.client.item.TooltipContext")
                        "TooltipContext"
                    } else "net.minecraft.client.item.TooltipContext"
                    val newField = if (fa.nameAsString == "NORMAL") "BASIC" else "ADVANCED"
                    val replSrc = "$tcRef.$newField"
                    fa.replace(parseExpr(replSrc))
                    mark("fabric1192.tooltip-context", line, "Migrate TooltipContext.Default.${fa.nameAsString} -> TooltipContext.$newField", before, replSrc)
                }
            }

            // 4j. Rule: fabric1192.text-api (TranslatableTextContent 1/2-arg ctors -> 3-arg with null fallback)
            val hasTranslatable3Arg = targetIndex == null || (
                targetIndex.hasConstructorWithArity("net.minecraft.text.TranslatableTextContent", 3) &&
                    !targetIndex.hasConstructorWithArity("net.minecraft.text.TranslatableTextContent", 1)
                )
            if (hasTranslatable3Arg) {
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.anonymousClassBody.isPresent || oce.arguments.size !in 1..2) continue
                    val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (tFqn != "net.minecraft.text.TranslatableTextContent") continue
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = oce.toString()
                    val ttcRef = if (resolver.isSimpleNameSafeAt(oce, "TranslatableTextContent", "net.minecraft.text.TranslatableTextContent", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.text.TranslatableTextContent")
                        "TranslatableTextContent"
                    } else "net.minecraft.text.TranslatableTextContent"
                    val replSrc = if (oce.arguments.size == 1) {
                        "new $ttcRef(${oce.arguments[0]}, null, $ttcRef.EMPTY_ARGUMENTS)"
                    } else {
                        "new $ttcRef(${oce.arguments[0]}, null, ${oce.arguments[1]})"
                    }
                    oce.replace(parseExpr(replSrc))
                    mark("fabric1192.text-api", line, "Migrate TranslatableTextContent ${oce.arguments.size}-arg constructor to 1.20.1 3-arg constructor", before, replSrc)
                }
            }

            // 4k. Rule: fabric1192.server-translations (fr.catcore.server.translations.api -> xyz.nucleoid.server.translations.api)
            val oldLocTargetFqn = "fr.catcore.server.translations.api.LocalizationTarget"
            val newLocTargetFqn = "xyz.nucleoid.server.translations.api.LocalizationTarget"
            val oldLocalizableFqn = "fr.catcore.server.translations.api.text.LocalizableText"
            val newLocalizationFqn = "xyz.nucleoid.server.translations.api.Localization"
            val hasOldTranslationsRef = cu.imports.any { it.nameAsString.startsWith("fr.catcore.server.translations.") } ||
                cu.findAll(ClassOrInterfaceType::class.java).any {
                    val fqn = resolver.resolveTypeFqn(it)?.replace('$', '.')
                    fqn == oldLocTargetFqn || fqn == oldLocalizableFqn
                }
            if (hasOldTranslationsRef) {
                val hasNucleoidTarget = targetIndex == null || (
                    targetIndex.hasClass(newLocTargetFqn) &&
                        targetIndex.hasClass(newLocalizationFqn) &&
                        targetIndex.hasMethodWithArity(newLocalizationFqn, "text", 2)
                    )
                if (!hasNucleoidTarget) {
                    refusals.add(
                        RuleRefusal(
                            "fabric1192.server-translations",
                            file,
                            1,
                            "[MISSING_TARGET_SDK] Missing 1.20.1 xyz.nucleoid.server.translations.api target SDK for fr.catcore.server.translations.api migration."
                        )
                    )
                } else {
                    for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                        val scope = mc.scope.orElse(null) ?: continue
                        if (resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') != oldLocalizableFqn) continue
                        val line = mc.begin.map { it.line }.orElse(1)
                        if (mc.nameAsString == "asLocalizedFor" && mc.arguments.size == 2) {
                            val before = mc.toString()
                            val locRef = if (resolver.isSimpleNameSafeAt(mc, "Localization", newLocalizationFqn, willImportTarget = true)) {
                                importsToAdd.add(newLocalizationFqn)
                                "Localization"
                            } else newLocalizationFqn
                            val replSrc = "$locRef.text(${mc.arguments[0]}, ${mc.arguments[1]})"
                            mc.replace(parseExpr(replSrc))
                            importsToRemove.add(oldLocalizableFqn)
                            mark("fabric1192.server-translations", line, "Migrate LocalizableText.asLocalizedFor -> Localization.text", before, replSrc)
                        } else {
                            refusals.add(
                                RuleRefusal(
                                    "fabric1192.server-translations",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] Unsupported fr.catcore LocalizableText.${mc.nameAsString}(${mc.arguments.size} args) call."
                                )
                            )
                        }
                    }
                    for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                        val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                        val line = t.begin.map { it.line }.orElse(1)
                        if (fqn == oldLocalizableFqn) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric1192.server-translations",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] Direct type reference to removed fr.catcore LocalizableText has no public 1.20.1 API equivalent."
                                )
                            )
                        } else if (fqn == oldLocTargetFqn && t.scope.isPresent) {
                            val before = t.toString()
                            t.replace(resolver.buildQualifiedType(newLocTargetFqn, t))
                            mark("fabric1192.server-translations", line, "Migrate qualified fr.catcore LocalizationTarget -> xyz.nucleoid", before, newLocTargetFqn)
                        }
                    }
                    for (imp in cu.imports.toList()) {
                        if (imp.isStatic || imp.isAsterisk) continue
                        val line = imp.begin.map { it.line }.orElse(1)
                        if (imp.nameAsString == oldLocTargetFqn) {
                            importsToRemove.add(oldLocTargetFqn)
                            importsToAdd.add(newLocTargetFqn)
                            mark("fabric1192.server-translations", line, "Migrate fr.catcore LocalizationTarget import -> xyz.nucleoid", oldLocTargetFqn, newLocTargetFqn)
                        } else if (imp.nameAsString == oldLocalizableFqn) {
                            importsToRemove.add(oldLocalizableFqn)
                            mark("fabric1192.server-translations", line, "Remove migrated fr.catcore LocalizableText import", oldLocalizableFqn, "(removed)")
                        }
                    }
                }
            }

            // 4l. Rule: fabric1192.world-api
            //   (a) @Mixin(...) extends World dummy 8-arg constructor -> 9-arg with DynamicRegistryManager
            val hasWorld9Arg = targetIndex == null || targetIndex.hasConstructorWithArity("net.minecraft.world.World", 9)
            if (hasWorld9Arg) {
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    if (cd.annotations.none { it.nameAsString.substringAfterLast('.') == "Mixin" }) continue
                    val directSuper = cd.extendedTypes.firstOrNull()?.let { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                    if (directSuper != "net.minecraft.world.World") continue
                    for (ctor in cd.constructors) {
                        if (ctor.parameters.size != 8) continue
                        val p0 = resolver.resolveTypeFqn(ctor.parameters[0].type)?.replace('$', '.')
                        val p1 = resolver.resolveTypeFqn(ctor.parameters[1].type)?.replace('$', '.')
                        val p2 = resolver.resolveTypeFqn(ctor.parameters[2].type)?.replace('$', '.')
                        if (p0 != "net.minecraft.world.MutableWorldProperties" ||
                            p1 != "net.minecraft.util.registry.RegistryKey" && p1 != "net.minecraft.registry.RegistryKey" ||
                            p2 != "net.minecraft.util.registry.RegistryEntry" && p2 != "net.minecraft.registry.entry.RegistryEntry"
                        ) continue
                        val superCall = ctor.body.findAll(ExplicitConstructorInvocationStmt::class.java)
                            .firstOrNull { !it.isThis && it.arguments.size == 8 } ?: continue
                        val line = ctor.begin.map { it.line }.orElse(1)
                        val before = ctor.declarationAsString
                        val drmType = if (resolver.isSimpleNameSafeAt(ctor, "DynamicRegistryManager", "net.minecraft.registry.DynamicRegistryManager", willImportTarget = true)) {
                            importsToAdd.add("net.minecraft.registry.DynamicRegistryManager")
                            ClassOrInterfaceType(null, "DynamicRegistryManager")
                        } else resolver.buildQualifiedType("net.minecraft.registry.DynamicRegistryManager")
                        ctor.parameters.add(2, Parameter(drmType, "modporterRegistryManager"))
                        superCall.arguments.add(2, NameExpr("modporterRegistryManager"))
                        mark("fabric1192.world-api", line, "Insert 1.20.1 DynamicRegistryManager parameter into @Mixin World dummy constructor", before, ctor.declarationAsString)
                    }
                }
            }
            //   (b) for (ChunkSection sec : chunk.getSectionArray()) { ... sec.getYOffset() ... } -> indexed loop with ChunkSectionPos.getBlockCoord(chunk.sectionIndexToCoord(idx))
            val canMigrateSectionYOffset = targetIndex == null || (
                !targetIndex.hasMethod("net.minecraft.world.chunk.ChunkSection", "getYOffset") &&
                    targetIndex.hasMethodWithArity("net.minecraft.world.HeightLimitView", "sectionIndexToCoord", 1) &&
                    targetIndex.hasMethodWithArity("net.minecraft.util.math.ChunkSectionPos", "getBlockCoord", 1)
                )
            if (canMigrateSectionYOffset) {
                var secLoopIdx = 0
                for (fe in cu.findAll(ForEachStmt::class.java).toList()) {
                    val parentBlock = fe.parentNode.orElse(null) as? BlockStmt ?: continue
                    val iterCall = fe.iterable as? MethodCallExpr ?: continue
                    if (iterCall.nameAsString != "getSectionArray" || iterCall.arguments.isNotEmpty()) continue
                    val chunkScope = iterCall.scope.orElse(null) ?: continue
                    if (chunkScope !is NameExpr && chunkScope !is FieldAccessExpr) continue
                    val chunkType = resolver.resolveExprType(chunkScope)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(
                            chunkType,
                            setOf("net.minecraft.world.chunk.Chunk", "net.minecraft.world.chunk.WorldChunk", "net.minecraft.world.chunk.ProtoChunk")
                        )
                    ) continue
                    val loopVar = fe.variable.variables.firstOrNull() ?: continue
                    val loopVarType = resolver.resolveTypeFqn(loopVar.type)?.replace('$', '.')
                    if (loopVarType != "net.minecraft.world.chunk.ChunkSection") continue
                    val secName = loopVar.nameAsString
                    val yOffsetCalls = fe.body.findAll(MethodCallExpr::class.java).filter { mc ->
                        mc.nameAsString == "getYOffset" && mc.arguments.isEmpty() &&
                            (mc.scope.orElse(null) as? NameExpr)?.nameAsString == secName
                    }
                    if (yOffsetCalls.isEmpty()) continue

                    secLoopIdx++
                    val arrVar = "__mpSections$secLoopIdx"
                    val idxVar = "__mpSecIdx$secLoopIdx"
                    val cspRef = if (resolver.isSimpleNameSafeAt(fe, "ChunkSectionPos", "net.minecraft.util.math.ChunkSectionPos", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.util.math.ChunkSectionPos")
                        "ChunkSectionPos"
                    } else "net.minecraft.util.math.ChunkSectionPos"
                    val line = fe.begin.map { it.line }.orElse(1)
                    val before = fe.toString().lineSequence().firstOrNull() ?: "for ($secName : $iterCall)"
                    for (yc in yOffsetCalls) {
                        yc.replace(parseExpr("$cspRef.getBlockCoord($chunkScope.sectionIndexToCoord($idxVar))"))
                    }
                    val bodyBlock = (fe.body as? BlockStmt) ?: BlockStmt(NodeList(fe.body))
                    val elemDecl = parser.parseStatement("${loopVar.type} $secName = $arrVar[$idxVar];").result
                        .orElseThrow { IllegalStateException("Failed to build ChunkSection element decl") }
                    bodyBlock.statements.add(0, elemDecl)
                    val arrDecl = parser.parseStatement("final var $arrVar = $iterCall;").result
                        .orElseThrow { IllegalStateException("Failed to build section array decl") }
                    val indexedFor = parser.parseStatement("for (int $idxVar = 0; $idxVar < $arrVar.length; $idxVar++) {}").result
                        .orElseThrow { IllegalStateException("Failed to build indexed for loop") } as ForStmt
                    indexedFor.setBody(bodyBlock)
                    val pos = parentBlock.statements.indexOf(fe)
                    if (pos >= 0) {
                        parentBlock.statements.set(pos, indexedFor)
                        parentBlock.statements.add(pos, arrDecl)
                        mark("fabric1192.world-api", line, "Migrate ChunkSection.getYOffset() in chunk.getSectionArray() loop to ChunkSectionPos.getBlockCoord(chunk.sectionIndexToCoord(idx))", before, "for (int $idxVar = 0; ...)")
                    }
                }
                // Refuse any remaining ChunkSection.getYOffset() outside a chunk.getSectionArray() loop
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString != "getYOffset" || mc.arguments.isNotEmpty()) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveExprType(sc)?.replace('$', '.') == "net.minecraft.world.chunk.ChunkSection") {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.world-api",
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] ChunkSection.getYOffset() outside a chunk.getSectionArray() loop cannot recover section index in 1.20.1."
                            )
                        )
                    }
                }
            }

            // 4m. Rule: fabric1192.block-api / registry-move / damage-source (NbtHelper.toBlockState, BlockArgumentParser.block, Properties.ROTATION_MAX, DamageSource.name, ItemStack.areNbtEqual/areItemsEqualIgnoreDamage, Enchantment.type)
            //   (a) NbtHelper.toBlockState(nbt) -> NbtHelper.toBlockState(Registries.BLOCK.getReadOnlyWrapper(), nbt)
            val hasNbtToBlockState2Arg = targetIndex == null || targetIndex.hasMethod(
                "net.minecraft.nbt.NbtHelper",
                "toBlockState",
                "(Lnet/minecraft/registry/RegistryEntryLookup;Lnet/minecraft/nbt/NbtCompound;)Lnet/minecraft/block/BlockState;"
            )
            if (hasNbtToBlockState2Arg) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "toBlockState" || mc.arguments.size != 1) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') != "net.minecraft.nbt.NbtHelper") continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    val regRef = if (resolver.isSimpleNameSafeAt(mc, "Registries", "net.minecraft.registry.Registries", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.registry.Registries")
                        "Registries"
                    } else "net.minecraft.registry.Registries"
                    mc.arguments.add(0, parseExpr("$regRef.BLOCK.getReadOnlyWrapper()"))
                    mark("fabric1192.block-api", line, "Prepend Registries.BLOCK.getReadOnlyWrapper() to NbtHelper.toBlockState(nbt)", before, mc.toString())
                }
            }

            //   (b) BlockArgumentParser.block/blockOrTag(registry, ...) -> BlockArgumentParser.block(registry.getReadOnlyWrapper(), ...)
            val hasBlockArgWrapper = targetIndex == null || targetIndex.hasMethod(
                "net.minecraft.command.argument.BlockArgumentParser",
                "block",
                "(Lnet/minecraft/registry/RegistryWrapper;Ljava/lang/String;Z)Lnet/minecraft/command/argument/BlockArgumentParser\$BlockResult;"
            )
            if (hasBlockArgWrapper) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if ((mc.nameAsString != "block" && mc.nameAsString != "blockOrTag") || mc.arguments.size != 3) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') != "net.minecraft.command.argument.BlockArgumentParser") continue
                    val arg0 = mc.arguments[0]
                    val arg0Type = resolver.resolveExprType(arg0)?.replace('$', '.')
                    val isBlockRegistry = arg0Type in setOf(
                        "net.minecraft.util.registry.Registry",
                        "net.minecraft.util.registry.DefaultedRegistry",
                        "net.minecraft.registry.Registry",
                        "net.minecraft.registry.DefaultedRegistry",
                    ) || (arg0 is FieldAccessExpr && arg0.nameAsString == "BLOCK" && (
                        resolver.resolveStaticTypeExpr(arg0.scope)?.replace('$', '.') in setOf("net.minecraft.util.registry.Registry", "net.minecraft.registry.Registries") ||
                            (arg0.scope.toString() == "Registries" && "net.minecraft.registry.Registries" in importsToAdd) ||
                            arg0.scope.toString() == "net.minecraft.registry.Registries"
                        ))
                    if (!isBlockRegistry) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    mc.setArgument(0, parseExpr("$arg0.getReadOnlyWrapper()"))
                    mark("fabric1192.registry-move", line, "Wrap Registry<Block> arg with getReadOnlyWrapper() in BlockArgumentParser.${mc.nameAsString}", before, mc.toString())
                }
            }

            //   (c) Properties.ROTATION_MAX -> RotationPropertyHelper.getMax()
            val hasRotationHelperMax = targetIndex == null || (
                !targetIndex.hasField("net.minecraft.state.property.Properties", "ROTATION_MAX") &&
                    targetIndex.hasMethodWithArity("net.minecraft.util.math.RotationPropertyHelper", "getMax", 0)
                )
            if (hasRotationHelperMax) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString != "ROTATION_MAX") continue
                    if (resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') != "net.minecraft.state.property.Properties") continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    val before = fa.toString()
                    val rphRef = if (resolver.isSimpleNameSafeAt(fa, "RotationPropertyHelper", "net.minecraft.util.math.RotationPropertyHelper", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.util.math.RotationPropertyHelper")
                        "RotationPropertyHelper"
                    } else "net.minecraft.util.math.RotationPropertyHelper"
                    val replSrc = "$rphRef.getMax()"
                    fa.replace(parseExpr(replSrc))
                    mark("fabric1192.block-api", line, "Migrate Properties.ROTATION_MAX -> RotationPropertyHelper.getMax()", before, replSrc)
                }
            }

            //   (d) DamageSource.name -> DamageSource.getName()
            val hasDamageSourceGetName = targetIndex == null || (
                !targetIndex.hasField("net.minecraft.entity.damage.DamageSource", "name") &&
                    targetIndex.hasMethodWithArity("net.minecraft.entity.damage.DamageSource", "getName", 0)
                )
            if (hasDamageSourceGetName) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString != "name") continue
                    if (resolver.resolveStaticTypeExpr(fa.scope) != null) continue
                    val recvType = resolver.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.entity.damage.DamageSource"))) continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    val parent = fa.parentNode.orElse(null)
                    if (parent is AssignExpr && parent.target === fa) {
                        refusals.add(RuleRefusal("fabric1192.damage-source", file, line, "[NON_LOSSLESS_FEATURE] Direct write to DamageSource.name is not supported in 1.20.1."))
                        continue
                    }
                    val before = fa.toString()
                    val repl = MethodCallExpr(fa.scope.clone(), "getName")
                    fa.replace(repl)
                    mark("fabric1192.damage-source", line, "Migrate DamageSource.name field read -> DamageSource.getName()", before, repl.toString())
                }
            }

            //   (e) Enchantment.type -> Enchantment.target
            val hasEnchantmentTarget = targetIndex == null || (
                !targetIndex.hasField("net.minecraft.enchantment.Enchantment", "type") &&
                    targetIndex.hasField("net.minecraft.enchantment.Enchantment", "target")
                )
            if (hasEnchantmentTarget) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString != "type") continue
                    if (resolver.resolveStaticTypeExpr(fa.scope) != null) continue
                    val recvType = resolver.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.enchantment.Enchantment"))) continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    val before = fa.toString()
                    fa.setName("target")
                    mark("fabric1192.mixin-accessor-rename", line, "Migrate Enchantment.type -> Enchantment.target", before, fa.toString())
                }
            }

            //   (f) ItemStack.areNbtEqual(a, b) & ItemStack.areItemsEqualIgnoreDamage(a, b)
            val removedAreNbtEqual = targetIndex == null || !targetIndex.hasMethod("net.minecraft.item.ItemStack", "areNbtEqual")
            val hasAreItemsEqual = targetIndex == null || (
                !targetIndex.hasMethod("net.minecraft.item.ItemStack", "areItemsEqualIgnoreDamage") &&
                    targetIndex.hasMethod("net.minecraft.item.ItemStack", "areItemsEqual")
                )
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.arguments.size != 2) continue
                val scope = mc.scope.orElse(null) ?: continue
                if (resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                val line = mc.begin.map { it.line }.orElse(1)
                val before = mc.toString()
                if (removedAreNbtEqual && mc.nameAsString == "areNbtEqual") {
                    val a = mc.arguments[0]
                    val b = mc.arguments[1]
                    val pure = (a is NameExpr || a is FieldAccessExpr) && (b is NameExpr || b is FieldAccessExpr)
                    if (!pure) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.block-api",
                                file,
                                line,
                                "[EVALUATION_ORDER_UNSAFE] ItemStack.areNbtEqual($a, $b) has non-pure arguments that cannot be evaluated multiple times."
                            )
                        )
                        continue
                    }
                    val replSrc = "(($a).isEmpty() ? ($b).isEmpty() : (!($b).isEmpty() && java.util.Objects.equals(($a).getNbt(), ($b).getNbt())))"
                    mc.replace(parseExpr(replSrc))
                    mark("fabric1192.block-api", line, "Inline removed ItemStack.areNbtEqual(a, b) with bit-exact empty/NBT check", before, replSrc)
                } else if (hasAreItemsEqual && mc.nameAsString == "areItemsEqualIgnoreDamage") {
                    mc.setName("areItemsEqual")
                    mark("fabric1192.block-api", line, "Migrate ItemStack.areItemsEqualIgnoreDamage -> ItemStack.areItemsEqual", before, mc.toString())
                }
            }

            //   (g) Instance ItemStack.isItemEqualIgnoreDamage(other) -> (!other.isEmpty() && stack.isOf(other.getItem()))
            val removedInstIsItemEqualIgnoreDmg = targetIndex == null || !targetIndex.hasMethod("net.minecraft.item.ItemStack", "isItemEqualIgnoreDamage")
            if (removedInstIsItemEqualIgnoreDmg) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "isItemEqualIgnoreDamage" || mc.arguments.size != 1) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveExprType(scope)?.replace('$', '.') != "net.minecraft.item.ItemStack") continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    val other = mc.arguments[0]
                    if (other !is NameExpr && other !is FieldAccessExpr) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.block-api",
                                file,
                                line,
                                "[EVALUATION_ORDER_UNSAFE] ItemStack.isItemEqualIgnoreDamage($other) has non-pure argument that cannot be evaluated twice."
                            )
                        )
                        continue
                    }
                    val replSrc = "(!($other).isEmpty() && $scope.isOf(($other).getItem()))"
                    mc.replace(parseExpr(replSrc))
                    mark("fabric1192.block-api", line, "Inline removed ItemStack.isItemEqualIgnoreDamage(other) with bit-exact 1.19.2 semantics", before, replSrc)
                }
            }

            // 4n. Rule: fabric1192.recipe-api (Recipe.getOutput() -> getOutput(drm), Recipe.craft(inv) -> craft(inv, drm))
            val hasRecipeOutputDrm = targetIndex == null || targetIndex.hasMethod(
                "net.minecraft.recipe.Recipe",
                "getOutput",
                "(Lnet/minecraft/registry/DynamicRegistryManager;)Lnet/minecraft/item/ItemStack;"
            )
            if (hasRecipeOutputDrm) {
                fun findDynamicRegistryManagerExpr(anchor: com.github.javaparser.ast.Node): String? {
                    val drmTypes = setOf("net.minecraft.registry.DynamicRegistryManager", "net.minecraft.util.registry.DynamicRegistryManager")
                    val worldTypes = setOf("net.minecraft.world.World", "net.minecraft.server.world.ServerWorld", "net.minecraft.client.world.ClientWorld")
                    val entityTypes = setOf("net.minecraft.entity.Entity")
                    var worldCand: String? = null
                    var entityCand: String? = null
                    fun inspectVar(vName: String, rawType: com.github.javaparser.ast.type.Type): String? {
                        val fqn = resolver.resolveTypeFqn(rawType)?.replace('$', '.') ?: return null
                        if (fqn in drmTypes) return vName
                        if (worldCand == null && resolver.isSubtypeOrEqual(fqn, worldTypes)) worldCand = "$vName.getRegistryManager()"
                        if (entityCand == null && resolver.isSubtypeOrEqual(fqn, entityTypes)) entityCand = "$vName.getWorld().getRegistryManager()"
                        return null
                    }
                    var cur: com.github.javaparser.ast.Node? = anchor
                    while (true) {
                        val node = cur ?: break
                        when (node) {
                            is BlockStmt -> {
                                for (st in node.statements) {
                                    if (st === anchor || st.isAncestorOf(anchor)) break
                                    val vde = (st as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
                                    for (vd in vde.variables) {
                                        inspectVar(vd.nameAsString, vd.type)?.let { return it }
                                    }
                                }
                            }
                            is CallableDeclaration<*> -> {
                                for (p in node.parameters) {
                                    inspectVar(p.nameAsString, p.type)?.let { return it }
                                }
                            }
                            is ClassOrInterfaceDeclaration -> {
                                for (fd in node.fields) {
                                    for (vd in fd.variables) {
                                        inspectVar(vd.nameAsString, vd.type)?.let { return it }
                                    }
                                }
                                val clsFqn = resolver.typeDeclFqn(node)
                                if (worldCand == null) {
                                    if (resolver.isSubtypeOrEqual(clsFqn, worldTypes)) worldCand = "this.getRegistryManager()"
                                    else if (resolver.isSubtypeOrEqual(clsFqn, setOf("net.minecraft.block.entity.BlockEntity"))) worldCand = "this.world.getRegistryManager()"
                                    else if (resolver.isSubtypeOrEqual(clsFqn, entityTypes)) worldCand = "this.getWorld().getRegistryManager()"
                                }
                            }
                        }
                        cur = node.parentNode.orElse(null)
                    }
                    return worldCand ?: entityCand
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val isGetOutput = mc.nameAsString == "getOutput" && mc.arguments.isEmpty()
                    val isCraft = mc.nameAsString == "craft" && mc.arguments.size == 1
                    if (!isGetOutput && !isCraft) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val recvType = resolver.resolveExprType(scope)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.recipe.Recipe"))) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val drmExpr = findDynamicRegistryManagerExpr(mc)
                    if (drmExpr == null) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.recipe-api",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] Recipe.${mc.nameAsString} requires 1.20.1 DynamicRegistryManager, and no provable DynamicRegistryManager or World is in scope."
                            )
                        )
                        continue
                    }
                    val before = mc.toString()
                    mc.addArgument(parseExpr(drmExpr))
                    mark("fabric1192.recipe-api", line, "Pass $drmExpr to 1.20.1 Recipe.${mc.nameAsString}", before, mc.toString())
                }
            }

            // 4g. Rule: fabric1192.nullable-import (javax.annotation.Nullable -> org.jetbrains.annotations.Nullable)
            for (imp in cu.imports.toList()) {
                if (imp.isStatic || imp.isAsterisk) continue
                when (imp.nameAsString) {
                    "javax.annotation.Nullable" -> {
                        val line = imp.begin.map { it.line }.orElse(1)
                        importsToRemove.add("javax.annotation.Nullable")
                        importsToAdd.add("org.jetbrains.annotations.Nullable")
                        mark("fabric1192.nullable-import", line, "Migrate removed javax.annotation.Nullable -> org.jetbrains.annotations.Nullable", imp.nameAsString, "org.jetbrains.annotations.Nullable")
                    }
                    "javax.annotation.Nonnull" -> {
                        val line = imp.begin.map { it.line }.orElse(1)
                        importsToRemove.add("javax.annotation.Nonnull")
                        importsToAdd.add("org.jetbrains.annotations.NotNull")
                        for (ann in cu.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java)) {
                            if (ann.nameAsString == "Nonnull") ann.setName("NotNull")
                        }
                        mark("fabric1192.nullable-import", line, "Migrate removed javax.annotation.Nonnull -> org.jetbrains.annotations.NotNull", imp.nameAsString, "org.jetbrains.annotations.NotNull")
                    }
                }
            }

            // 4h. Nested-to-top-level class renames (ModelTransformation.Mode -> ModelTransformationMode, PlayerPositionLookS2CPacket.Flag -> PositionFlag)
            val touchedNestedOuters = linkedSetOf<String>()
            for ((oldNested, newTop) in NESTED_TO_TOP_LEVEL_RENAMES) {
                if (!isTargetClassPresent(newTop, targetIndex)) continue
                val newSimple = newTop.substringAfterLast('.')
                val oldOuter = oldNested.substringBeforeLast('.')
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    if (fqn != oldNested) continue
                    val line = t.begin.map { it.line }.orElse(1)
                    val before = t.toString()
                    if (resolver.isSimpleNameSafeAt(t, newSimple, newTop, willImportTarget = true)) {
                        importsToAdd.add(newTop)
                        t.replace(ClassOrInterfaceType(null, newSimple))
                        mark("fabric1192.class-renames", line, "Migrate nested type $oldNested -> $newTop", before, newSimple)
                    } else {
                        t.replace(resolver.buildQualifiedType(newTop, t))
                        mark("fabric1192.class-renames", line, "Qualify nested type $oldNested -> $newTop", before, newTop)
                    }
                    touchedNestedOuters.add(oldOuter)
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                    if (fqn != oldNested) continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    val before = fa.toString()
                    if (resolver.isSimpleNameSafeAt(fa, newSimple, newTop, willImportTarget = true, allowVarCollision = false)) {
                        importsToAdd.add(newTop)
                        fa.replace(NameExpr(newSimple))
                        mark("fabric1192.class-renames", line, "Migrate nested static type $oldNested -> $newTop", before, newSimple)
                    } else {
                        fa.replace(resolver.buildQualifiedExpr(newTop))
                        mark("fabric1192.class-renames", line, "Qualify nested static type $oldNested -> $newTop", before, newTop)
                    }
                    touchedNestedOuters.add(oldOuter)
                }
                for (ne in cu.findAll(NameExpr::class.java).toList()) {
                    val fqn = resolver.resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
                    if (fqn != oldNested) continue
                    val line = ne.begin.map { it.line }.orElse(1)
                    val before = ne.toString()
                    if (resolver.isSimpleNameSafeAt(ne, newSimple, newTop, willImportTarget = true, allowVarCollision = false)) {
                        importsToAdd.add(newTop)
                        ne.setName(newSimple)
                        mark("fabric1192.class-renames", line, "Migrate imported nested type $oldNested -> $newTop", before, newSimple)
                    } else {
                        ne.replace(resolver.buildQualifiedExpr(newTop))
                        mark("fabric1192.class-renames", line, "Qualify imported nested type $oldNested -> $newTop", before, newTop)
                    }
                    touchedNestedOuters.add(oldOuter)
                }
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == oldNested) {
                        importsToRemove.add(oldNested)
                        importsToAdd.add(newTop)
                        mark("fabric1192.class-renames", imp.begin.map { it.line }.orElse(1), "Migrate nested import $oldNested -> $newTop", oldNested, newTop)
                    }
                }
            }
            for (outerFqn in touchedNestedOuters) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == outerFqn && !stillReferencesFqn(cu, resolver, outerFqn)) {
                        importsToRemove.add(outerFqn)
                        mark("fabric1192.class-renames", imp.begin.map { it.line }.orElse(1), "Remove unused outer import $outerFqn after nested class migration", outerFqn, "(removed)")
                    }
                }
            }

            // 5. Rule: fabric1192.class-renames (table-driven 1-to-1 class renames from class-renames.tsv)
            //    5a. Rewrite JVM type descriptors (L<old/Class>; -> L<new/Class>;) inside Mixin annotation string literals
            val descriptorRenames = classRenames.entries.mapNotNull { (oldFqn, newFqn) ->
                if (!isTargetClassPresent(newFqn, targetIndex)) null
                else Triple(
                    "L${oldFqn.replace('.', '/')};",
                    "L${newFqn.replace('.', '/')};",
                    ruleIdForRename(oldFqn),
                )
            } + NESTED_TO_TOP_LEVEL_RENAMES.entries.mapNotNull { (oldNested, newTop) ->
                if (!isTargetClassPresent(newTop, targetIndex)) null
                else {
                    val outer = oldNested.substringBeforeLast('.').replace('.', '/')
                    val inner = oldNested.substringAfterLast('.')
                    Triple(
                        "L$outer\$$inner;",
                        "L${newTop.replace('.', '/')};",
                        "fabric1192.class-renames",
                    )
                }
            }
            for (td in cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
                if (resolver.resolveMixinTargets(td).isEmpty()) continue
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations) {
                        val annName = ann.nameAsString.substringAfterLast('.')
                        if (annName !in setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "Invoker")) continue
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            var cur = lit.value
                            var matchedRule: String? = null
                            for ((oldDesc, newDesc, rId) in descriptorRenames) {
                                if (oldDesc in cur) {
                                    cur = cur.replace(oldDesc, newDesc)
                                    matchedRule = rId
                                }
                            }
                            if (matchedRule != null && cur != lit.value) {
                                val before = lit.value
                                lit.setValue(cur)
                                mark(matchedRule, lit.begin.map { it.line }.orElse(1), "Update Mixin descriptor class rename from class-renames.tsv", before, cur)
                            }
                        }
                    }
                }
            }

            // 5b. Rule: fabric1192.mixin-inject-signature + fabric1192.mixin-lvt-align
            //     Verify & uniquely align @Inject target parameter signatures and LocalCapture LVT against target 1.20.1 SDK bytecode
            if (targetIndex != null) {
                alignMixinInjectSignaturesInCu(cu, file, resolver, sdk.sourceIndex, targetIndex, classRenames, importsToAdd, refusals, ::mark)
                alignMixinLocalCapturesInCu(cu, file, resolver, targetIndex, classRenames, importsToAdd, refusals, ::mark)
            }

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

            // Rewrite unqualified type/static refs resolved via wildcard imports (e.g. `import net.minecraft.util.math.*;` -> `Matrix4f`)
            val hasWildcards = cu.imports.any { !it.isStatic && it.isAsterisk }
            if (hasWildcards) {
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    if (t.scope.isPresent) continue
                    val resolved = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    val target = classRenames[resolved] ?: continue
                    if (!isTargetClassPresent(target, targetIndex)) continue
                    val ruleId = ruleIdForRename(resolved)
                    val targetSimple = target.substringAfterLast('.')
                    val line = t.begin.map { it.line }.orElse(1)
                    val before = t.toString()
                    if (t.nameAsString == targetSimple) {
                        if (importsToAdd.add(target)) {
                            mark(ruleId, line, "Add explicit import $target for wildcard-imported deleted type $resolved", before, target)
                        }
                    } else if (resolver.isSimpleNameSafeAt(t, targetSimple, target, willImportTarget = true)) {
                        importsToAdd.add(target)
                        t.setName(targetSimple)
                        mark(ruleId, line, "Migrate wildcard-imported type $resolved -> $target", before, targetSimple)
                    } else {
                        t.replace(resolver.buildQualifiedType(target, t))
                        mark(ruleId, line, "Qualify wildcard-imported type $resolved -> $target", before, target)
                    }
                }
                for (ne in cu.findAll(NameExpr::class.java).toList()) {
                    val resolved = resolver.resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
                    val target = classRenames[resolved] ?: continue
                    if (!isTargetClassPresent(target, targetIndex)) continue
                    val ruleId = ruleIdForRename(resolved)
                    val targetSimple = target.substringAfterLast('.')
                    val line = ne.begin.map { it.line }.orElse(1)
                    val before = ne.toString()
                    if (ne.nameAsString == targetSimple) {
                        if (importsToAdd.add(target)) {
                            mark(ruleId, line, "Add explicit import $target for wildcard-imported static type $resolved", before, target)
                        }
                    } else if (resolver.isSimpleNameSafeAt(ne, targetSimple, target, willImportTarget = true, allowVarCollision = false)) {
                        importsToAdd.add(target)
                        ne.setName(targetSimple)
                        mark(ruleId, line, "Migrate wildcard-imported static type $resolved -> $target", before, targetSimple)
                    } else {
                        ne.replace(resolver.buildQualifiedExpr(target))
                        mark(ruleId, line, "Qualify wildcard-imported static type $resolved -> $target", before, target)
                    }
                }
                // Rewrite wildcard imports of deleted 1.19.2 packages whose classes moved wholesale
                for (imp in cu.imports.toList()) {
                    if (imp.isStatic || !imp.isAsterisk) continue
                    val line = imp.begin.map { it.line }.orElse(1)
                    when (imp.nameAsString) {
                        "net.minecraft.util.registry" -> {
                            val ok = targetIndex == null || (
                                targetIndex.hasClass("net.minecraft.registry.Registry") &&
                                    !targetIndex.hasClass("net.minecraft.util.registry.Registry")
                                )
                            if (ok) {
                                imp.replace(ImportDeclaration("net.minecraft.registry", false, true))
                                mark("fabric1192.registry-move", line, "Migrate deleted wildcard package import net.minecraft.util.registry.* -> net.minecraft.registry.*", "import net.minecraft.util.registry.*;", "import net.minecraft.registry.*;")
                            }
                        }
                        "net.minecraft.tag" -> {
                            val ok = targetIndex == null || (
                                targetIndex.hasClass("net.minecraft.registry.tag.BlockTags") &&
                                    !targetIndex.hasClass("net.minecraft.tag.BlockTags")
                                )
                            if (ok) {
                                imp.replace(ImportDeclaration("net.minecraft.registry.tag", false, true))
                                mark("fabric1192.class-renames", line, "Migrate deleted wildcard package import net.minecraft.tag.* -> net.minecraft.registry.tag.*", "import net.minecraft.tag.*;", "import net.minecraft.registry.tag.*;")
                            }
                        }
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

            if (modified) {
                passWrites[file.toAbsolutePath().normalize()] = cu.toString()
            }
        }

        if (needsBiomeBridge) {
            val relPath = (if (basePkg.isEmpty()) "" else basePkg.replace('.', '/') + "/") + "$BIOME_BRIDGE_SIMPLE.java"
            sdk.recordGeneratedJava(
                root,
                Fabric1192SdkContext.GeneratedJava(
                    relPath = relPath,
                    source = generateBiomeBridgeSource(basePkg),
                    description = "Generate Fabric 1.20.1 Biome.weather.downfall() bridge backed by Fabric v2 AccessWidener",
                    ruleId = "fabric1192.biome-api",
                )
            )
            sdk.addAccessWidenerEntry(root, "accessible class net/minecraft/world/biome/Biome\$Weather")
            sdk.addAccessWidenerEntry(root, "accessible field net/minecraft/world/biome/Biome weather Lnet/minecraft/world/biome/Biome\$Weather;")
            sdk.addAccessWidenerEntry(root, "accessible method net/minecraft/world/biome/Biome\$Weather downfall ()F")
        }

        if (needsLoginHandlerAccessor && mixinPkg != null) {
            val relPath = (if (mixinPkg.isEmpty()) "" else mixinPkg.replace('.', '/') + "/") + "$LOGIN_ACCESSOR_SIMPLE.java"
            sdk.recordGeneratedJava(
                root,
                Fabric1192SdkContext.GeneratedJava(
                    relPath = relPath,
                    source = generateLoginHandlerAccessorSource(mixinPkg),
                    description = "Generate Fabric Mixin @Accessor for package-private ServerLoginNetworkHandler.connection",
                    ruleId = "fabric1192.network-handler",
                )
            )
            sdk.addMixinClass(root, LOGIN_ACCESSOR_SIMPLE)
        }

        val notes = mutableListOf<ReportNote>()
        if (sdk.stageAcrossPasses) {
            if (passWrites.isNotEmpty()) sdk.stageWrites(root, passWrites)
            if (refusals.isNotEmpty()) sdk.recordRefusals(root, refusals.size)
        } else if (write && refusals.isEmpty()) {
            notes.addAll(sdk.install.publish(root, passWrites))
        }

        return PassResult(
            passName = name,
            notes = notes,
            changes = sdk.reportChanges(root, changes, write, refusals.isNotEmpty()),
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private data class LootParamKey(val ownerFqn: String, val methodName: String, val arity: Int, val paramIdx: Int)

    private fun rewriteLootContextBuildersProject(
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        sourceSolver: com.github.javaparser.resolution.TypeSolver?,
        hasSolver: Boolean,
        parser: JavaParser,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
        modifiedFiles: MutableSet<Path>,
    ) {
        val targetIndex = sdk.targetIndex
        if (targetIndex != null && !targetIndex.hasClass("net.minecraft.loot.context.LootContextParameterSet")) return

        val ruleId = "fabric1192.loot-context"
        val oldBuilderFqn = "net.minecraft.loot.context.LootContext.Builder"
        val newOuterFqn = "net.minecraft.loot.context.LootContextParameterSet"
        val newBuilderFqn = "$newOuterFqn.Builder"
        val migratedParams = linkedSetOf<LootParamKey>()
        val downwardHelperCalls = linkedSetOf<LootParamKey>()

        fun recordDownwardHelperCalls(
            md: MethodDeclaration,
            builderParamName: String,
            resolver: Fabric1192AstResolver,
        ) {
            md.body.ifPresent { body ->
                for (mc in body.findAll(MethodCallExpr::class.java)) {
                    val idx = mc.arguments.indexOfFirst { it is NameExpr && it.nameAsString == builderParamName }
                    if (idx < 0) continue
                    val scope = mc.scope.orElse(null)
                    val ownerFqn = if (scope != null) {
                        resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                            ?: resolver.resolveExprType(scope)?.replace('$', '.')
                    } else {
                        resolver.findEnclosingType(mc)?.let { resolver.typeDeclFqn(it) }
                    } ?: continue
                    if (ownerFqn !in allTypes) continue
                    downwardHelperCalls.add(LootParamKey(ownerFqn, mc.nameAsString, mc.arguments.size, idx))
                }
            }
        }

        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result
            .orElseThrow { IllegalStateException("Failed to parse expression: $src") }

        fun makeNewBuilderType(anchor: com.github.javaparser.ast.Node, resolver: Fabric1192AstResolver, importsToAdd: MutableSet<String>): ClassOrInterfaceType {
            return if (resolver.isSimpleNameSafeAt(anchor, "LootContextParameterSet", newOuterFqn, willImportTarget = true)) {
                importsToAdd.add(newOuterFqn)
                ClassOrInterfaceType(ClassOrInterfaceType(null, "LootContextParameterSet"), "Builder")
            } else {
                resolver.buildQualifiedType(newBuilderFqn)
            }
        }

        // Pass 1: find methods/locals/ctors using LootContext.Builder.build(LootContextType) or new LootContext.Builder(ServerWorld)
        for ((file, cu) in parsed) {
            val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
            var fileMod = false
            val importsToAdd = linkedSetOf<String>()
            val importsToRemove = linkedSetOf<String>()

            fun mark(line: Int, desc: String, before: String, after: String) {
                fileMod = true
                modifiedFiles.add(file)
                accepted.add(ruleId)
                changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
            }

            // LootManager.getTable(id) -> getLootTable(id) (inherited from LootDataLookup in 1.20.1)
            if (targetIndex == null || targetIndex.hasMethodInHierarchy("net.minecraft.loot.LootManager", "getLootTable")) {
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString != "getTable" || mc.arguments.size != 1) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    if (resolver.resolveExprType(scope)?.replace('$', '.') != "net.minecraft.loot.LootManager") continue
                    val before = mc.toString()
                    mc.setName("getLootTable")
                    mark(mc.begin.map { it.line }.orElse(1), "Migrate LootManager.getTable -> getLootTable", before, mc.toString())
                }
            }

            // Block / AbstractBlock.getDroppedStacks(BlockState, LootContext.Builder) -> LootContextParameterSet.Builder
            val hasBlockDroppedStacksNew = targetIndex == null ||
                targetIndex.hasMethod(
                    "net.minecraft.block.AbstractBlock",
                    "getDroppedStacks",
                    "(Lnet/minecraft/block/BlockState;Lnet/minecraft/loot/context/LootContextParameterSet\$Builder;)Ljava/util/List;"
                )
            if (hasBlockDroppedStacksNew) {
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val clsFqn = resolver.typeDeclFqn(cd)
                    val isBlockClass = resolver.isSubtypeOrEqual(clsFqn, setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock"))
                    val isBlockMixin = resolver.resolveMixinTargets(cd).any {
                        resolver.isSubtypeOrEqual(it, setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock"))
                    }
                    if (!isBlockClass && !isBlockMixin) continue
                    for (md in cd.methods) {
                        if (isBlockClass && md.nameAsString == "getDroppedStacks" && md.parameters.size == 2) {
                            val p1 = md.parameters[1]
                            if (resolver.resolveTypeFqn(p1.type)?.replace('$', '.') != oldBuilderFqn) continue
                            val before = p1.type.toString()
                            val nt = makeNewBuilderType(p1, resolver, importsToAdd)
                            p1.setType(nt)
                            mark(p1.begin.map { it.line }.orElse(1), "Migrate AbstractBlock.getDroppedStacks LootContext.Builder -> LootContextParameterSet.Builder", before, nt.toString())
                            migratedParams.add(LootParamKey(clsFqn, md.nameAsString, 2, 1))
                            recordDownwardHelperCalls(md, p1.nameAsString, resolver)
                        } else if (isBlockMixin) {
                            val targetsDroppedStacks = md.annotations.any { ann ->
                                ann.findAll(StringLiteralExpr::class.java).any { "getDroppedStacks" in it.value }
                            }
                            if (!targetsDroppedStacks) continue
                            for ((idx, p) in md.parameters.withIndex()) {
                                if (resolver.resolveTypeFqn(p.type)?.replace('$', '.') != oldBuilderFqn) continue
                                val before = p.type.toString()
                                val nt = makeNewBuilderType(p, resolver, importsToAdd)
                                p.setType(nt)
                                mark(p.begin.map { it.line }.orElse(1), "Migrate AbstractBlock Mixin getDroppedStacks LootContext.Builder -> LootContextParameterSet.Builder", before, nt.toString())
                                for (ann in md.annotations) {
                                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                                        if ("Lnet/minecraft/loot/context/LootContext\$Builder;" in lit.value) {
                                            val b = lit.value
                                            val a = b.replace("Lnet/minecraft/loot/context/LootContext\$Builder;", "Lnet/minecraft/loot/context/LootContextParameterSet\$Builder;")
                                            lit.setValue(a)
                                            mark(lit.begin.map { it.line }.orElse(1), "Update Mixin getDroppedStacks descriptor LootContext.Builder -> LootContextParameterSet.Builder", b, a)
                                        }
                                    }
                                }
                                migratedParams.add(LootParamKey(clsFqn, md.nameAsString, md.parameters.size, idx))
                                recordDownwardHelperCalls(md, p.nameAsString, resolver)
                            }
                        }
                    }
                }
            }

            val builderChainMethods = setOf("parameter", "optionalParameter", "luck", "putDrop", "random", "add", "addOptional", "addDynamicDrop")

            fun isLootTableGenerateCall(expr: Expression, parent: com.github.javaparser.ast.Node?): Boolean {
                if (parent !is MethodCallExpr) return false
                if (parent.nameAsString !in setOf("generateLoot", "generateUnprocessedLoot")) return false
                if (parent.arguments.firstOrNull() !== expr) return false
                val sc = parent.scope.orElse(null) ?: return false
                return resolver.resolveExprType(sc)?.replace('$', '.') == "net.minecraft.loot.LootTable"
            }

            fun isParameterSetConsumer(buildCall: MethodCallExpr): Boolean {
                var cur: Expression = buildCall
                while (cur.parentNode.orElse(null) is EnclosedExpr) {
                    cur = cur.parentNode.get() as EnclosedExpr
                }
                val parent = cur.parentNode.orElse(null) ?: return false
                if (isLootTableGenerateCall(cur, parent)) return true
                if (parent is VariableDeclarator && parent.initializer.orElse(null) === cur && parent.type.isVarType) {
                    val encMd = parent.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
                    val vName = parent.nameAsString
                    val refs = encMd.body.map { b -> b.findAll(NameExpr::class.java).filter { it.nameAsString == vName } }.orElse(emptyList())
                    if (refs.isNotEmpty() && refs.all { ne -> isLootTableGenerateCall(ne, ne.parentNode.orElse(null)) }) return true
                }
                return false
            }

            fun isLootContextTypeArg(arg: Expression): Boolean {
                val argType = resolver.resolveExprType(arg)?.replace('$', '.')
                return argType == "net.minecraft.loot.context.LootContextType" ||
                    (arg is FieldAccessExpr && resolver.resolveStaticTypeExpr(arg.scope)?.replace('$', '.') == "net.minecraft.loot.context.LootContextTypes")
            }

            fun walkBuilderChainTop(start: Expression): Expression {
                var cur: Expression = start
                while (true) {
                    val p = cur.parentNode.orElse(null)
                    if (p is EnclosedExpr) {
                        cur = p
                    } else if (p is MethodCallExpr && p.scope.orElse(null) === cur && p.nameAsString in builderChainMethods) {
                        cur = p
                    } else {
                        return cur
                    }
                }
            }

            fun isDroppedStacksArg(expr: Expression): Boolean {
                var cur: Expression = expr
                while (cur.parentNode.orElse(null) is EnclosedExpr) cur = cur.parentNode.get() as EnclosedExpr
                val p = cur.parentNode.orElse(null) as? MethodCallExpr ?: return false
                return p.nameAsString == "getDroppedStacks" && p.arguments.size == 2 && p.arguments[1] === cur
            }

            // new LootContext.Builder(serverWorld) -> new LootContextParameterSet.Builder(serverWorld)
            // ONLY when proven to flow exclusively into LootContextParameterSet consumers (fail-closed otherwise)
            val migratedLocalNames = linkedSetOf<Pair<MethodDeclaration, String>>()
            val handledBuildCalls = hashSetOf<MethodCallExpr>()
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                if (oce.arguments.size != 1) continue
                val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                if (tFqn != oldBuilderFqn) continue
                val arg0Type = resolver.resolveExprType(oce.arguments[0])?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(arg0Type, setOf("net.minecraft.server.world.ServerWorld"))) continue

                val line = oce.begin.map { it.line }.orElse(1)
                val chainTop = walkBuilderChainTop(oce)
                val chainParent = chainTop.parentNode.orElse(null)
                var provenSafe = false
                if (chainParent is MethodCallExpr && chainParent.nameAsString == "build" &&
                    chainParent.arguments.size == 1 && chainParent.scope.orElse(null) === chainTop &&
                    isLootContextTypeArg(chainParent.arguments[0])
                ) {
                    handledBuildCalls.add(chainParent)
                    if (isParameterSetConsumer(chainParent)) {
                        provenSafe = true
                    } else {
                        refusals.add(
                            RuleRefusal(
                                ruleId,
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] new LootContext.Builder(ServerWorld).build(...) flows into a LootContext consumer rather than a 1.20.1 LootContextParameterSet consumer."
                            )
                        )
                        continue
                    }
                } else if (chainParent is VariableDeclarator && chainParent.initializer.orElse(null) === chainTop) {
                    val md = chainParent.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val vName = chainParent.nameAsString
                    val declTypeOk = chainParent.type.isVarType || resolver.resolveTypeFqn(chainParent.type)?.replace('$', '.') == oldBuilderFqn
                    val refs = md?.body?.map { b -> b.findAll(NameExpr::class.java).filter { it.nameAsString == vName } }?.orElse(emptyList()).orEmpty()
                    val allRefsSafe = declTypeOk && refs.isNotEmpty() && refs.all { ne ->
                        val refTop = walkBuilderChainTop(ne)
                        val refParent = refTop.parentNode.orElse(null)
                        when {
                            refParent is ExpressionStmt -> true
                            refParent is MethodCallExpr && refParent.nameAsString == "build" &&
                                refParent.arguments.size == 1 && refParent.scope.orElse(null) === refTop &&
                                isLootContextTypeArg(refParent.arguments[0]) -> {
                                handledBuildCalls.add(refParent)
                                isParameterSetConsumer(refParent)
                            }
                            isDroppedStacksArg(refTop) -> true
                            else -> false
                        }
                    }
                    if (allRefsSafe && md != null) {
                        provenSafe = true
                        migratedLocalNames.add(md to vName)
                    } else {
                        refusals.add(
                            RuleRefusal(
                                ruleId,
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] Local LootContext.Builder '$vName' is used outside verified 1.20.1 LootContextParameterSet consumers."
                            )
                        )
                        continue
                    }
                } else if (isDroppedStacksArg(chainTop)) {
                    provenSafe = true
                }

                if (!provenSafe) {
                    refusals.add(
                        RuleRefusal(
                            ruleId,
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Unattached new LootContext.Builder(ServerWorld) cannot be proven to flow only into 1.20.1 LootContextParameterSet consumers."
                        )
                    )
                    continue
                }

                val before = oce.type.toString()
                val nt = makeNewBuilderType(oce, resolver, importsToAdd)
                oce.setType(nt)
                mark(line, "Migrate new LootContext.Builder(ServerWorld) -> new LootContextParameterSet.Builder(ServerWorld)", before, nt.toString())
            }

            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc in handledBuildCalls) continue
                if (mc.nameAsString != "build" || mc.arguments.size != 1) continue
                val scope = mc.scope.orElse(null) ?: continue
                val scopeType = resolver.resolveExprType(scope)?.replace('$', '.') ?: continue
                if (scopeType != oldBuilderFqn) continue
                if (!isLootContextTypeArg(mc.arguments[0])) continue
                val line = mc.begin.map { it.line }.orElse(1)
                if (!isParameterSetConsumer(mc)) {
                    refusals.add(
                        RuleRefusal(
                            ruleId,
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] LootContext.Builder.build(LootContextType) flows into a LootContext consumer; 1.20.1 LootContextParameterSet.Builder.build(...) returns LootContextParameterSet."
                        )
                    )
                    continue
                }
                val md = mc.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                if (scope is NameExpr) {
                    val vName = scope.nameAsString
                    val pIdx = md.parameters.indexOfFirst { it.nameAsString == vName }
                    if (pIdx >= 0) {
                        val param = md.parameters[pIdx]
                        if (resolver.resolveTypeFqn(param.type)?.replace('$', '.') == oldBuilderFqn) {
                            val before = param.type.toString()
                            val nt = makeNewBuilderType(param, resolver, importsToAdd)
                            param.setType(nt)
                            mark(param.begin.map { it.line }.orElse(1), "Migrate LootContext.Builder parameter -> LootContextParameterSet.Builder", before, nt.toString())
                            val owner = resolver.findEnclosingType(md)?.let { resolver.typeDeclFqn(it) }
                            if (owner != null) migratedParams.add(LootParamKey(owner, md.nameAsString, md.parameters.size, pIdx))
                        }
                    } else {
                        migratedLocalNames.add(md to vName)
                    }
                }
            }

            for ((md, vName) in migratedLocalNames) {
                for (vd in md.findAll(VariableDeclarator::class.java)) {
                    if (vd.nameAsString != vName) continue
                    if (resolver.resolveTypeFqn(vd.type)?.replace('$', '.') != oldBuilderFqn) continue
                    val before = vd.type.toString()
                    val nt = makeNewBuilderType(vd, resolver, importsToAdd)
                    vd.setType(nt)
                    mark(vd.begin.map { it.line }.orElse(1), "Migrate LootContext.Builder local variable -> LootContextParameterSet.Builder", before, nt.toString())
                }
            }

            // Ensure LootContextParameterSet import is visible before resolving builder chain methods
            for (add in importsToAdd) {
                if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == add }) cu.addImport(add)
            }
            val postResolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)

            // Migrate LootContextParameterSet.Builder methods:
            //   1. .parameter(k, v) -> .add(k, v), .optionalParameter(k, v) -> .addOptional(k, v), .putDrop(id, drop) -> .addDynamicDrop(id, drop)
            //   2. .random(seedOrRng) -> move seed to LootTable.generateLoot(params, seed) (fail-closed otherwise)
            val hasBuilderAdd = targetIndex == null || targetIndex.hasMethod("net.minecraft.loot.context.LootContextParameterSet\$Builder", "add")
            val hasAddDynamicDrop = targetIndex == null || targetIndex.hasMethod("net.minecraft.loot.context.LootContextParameterSet\$Builder", "addDynamicDrop")
            val hasGetOptional = targetIndex == null || targetIndex.hasMethod("net.minecraft.loot.context.LootContextParameterSet\$Builder", "getOptional")
            if (hasBuilderAdd) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val scType = postResolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                    if (scType != newBuilderFqn) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    val before = mc.toString()
                    when {
                        mc.nameAsString == "parameter" && mc.arguments.size == 2 -> {
                            mc.setName("add")
                            mark(line, "Migrate LootContextParameterSet.Builder.parameter -> add", before, mc.toString())
                        }
                        mc.nameAsString == "optionalParameter" && mc.arguments.size == 2 -> {
                            mc.setName("addOptional")
                            mark(line, "Migrate LootContextParameterSet.Builder.optionalParameter -> addOptional", before, mc.toString())
                        }
                        mc.nameAsString == "getNullable" && mc.arguments.size == 1 -> {
                            if (hasGetOptional) {
                                mc.setName("getOptional")
                                mark(line, "Migrate LootContextParameterSet.Builder.getNullable -> getOptional", before, mc.toString())
                            } else {
                                refusals.add(RuleRefusal(ruleId, file, line, "[MISSING_TARGET_SDK] Target LootContextParameterSet.Builder missing getOptional for getNullable."))
                            }
                        }
                        mc.nameAsString == "putDrop" && mc.arguments.size == 2 -> {
                            val dropArg = mc.arguments[1]
                            if (hasAddDynamicDrop && dropArg is LambdaExpr && dropArg.parameters.size == 2) {
                                val ctxParam = dropArg.parameters[0].nameAsString
                                val usesCtx = dropArg.body.findAll(NameExpr::class.java).any { it.nameAsString == ctxParam }
                                if (!usesCtx) {
                                    dropArg.parameters.removeAt(0)
                                    mc.setName("addDynamicDrop")
                                    mark(line, "Migrate LootContextParameterSet.Builder.putDrop((unusedCtx, consumer) -> ...) -> addDynamicDrop((consumer) -> ...)", before, mc.toString())
                                } else {
                                    refusals.add(
                                        RuleRefusal(
                                            ruleId,
                                            file,
                                            line,
                                            "[NON_LOSSLESS_FEATURE] LootContext.Builder.putDrop lambda references removed LootContext parameter '$ctxParam'; 1.20.1 DynamicDrop only provides Consumer<ItemStack>."
                                        )
                                    )
                                }
                            } else {
                                refusals.add(
                                    RuleRefusal(
                                        ruleId,
                                        file,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] LootContext.Builder.putDrop cannot be losslessly migrated to 1.20.1 LootContextParameterSet.Builder.addDynamicDrop(Identifier, DynamicDrop)."
                                    )
                                )
                            }
                        }
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "random") continue
                    val sc = mc.scope.orElse(null) ?: continue
                    val scType = postResolver.resolveExprType(sc)?.replace('$', '.') ?: continue
                    if (scType != newBuilderFqn) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    if (mc.arguments.size != 1) {
                        refusals.add(
                            RuleRefusal(
                                ruleId,
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] LootContext.Builder.random(${mc.arguments.size} args) has no lossless mapping on 1.20.1 LootContextParameterSet.Builder."
                            )
                        )
                        continue
                    }
                    val rngArg = mc.arguments[0]
                    val rngType = postResolver.resolveExprType(rngArg)?.replace('$', '.')
                    val seedExprStr = when (rngType) {
                        "long", "java.lang.Long" -> rngArg.toString()
                        "net.minecraft.util.math.random.Random", "java.util.Random" -> "$rngArg.nextLong()"
                        else -> null
                    }
                    val enclosingMd = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                    var targetGenLoot: MethodCallExpr? = null
                    if (seedExprStr != null) {
                        // Case A: chained directly into .build(...) inside lootTable.generateLoot(<build>)
                        val parentBuild = mc.parentNode.orElse(null) as? MethodCallExpr
                        val grandGen = parentBuild?.parentNode?.orElse(null) as? MethodCallExpr
                        if (parentBuild != null && parentBuild.nameAsString == "build" && parentBuild.scope.orElse(null) === mc &&
                            grandGen != null && grandGen.nameAsString == "generateLoot" && grandGen.arguments.size == 1 &&
                            grandGen.arguments[0] === parentBuild
                        ) {
                            val ltScope = grandGen.scope.orElse(null)
                            if (ltScope != null && postResolver.resolveExprType(ltScope)?.replace('$', '.') == "net.minecraft.loot.LootTable") {
                                targetGenLoot = grandGen
                            }
                        }
                        // Case B: assigned to local variable `builder` whose sole use is `lootTable.generateLoot(builder.build(...))`
                        if (targetGenLoot == null && enclosingMd != null) {
                            val vd = mc.findAncestor(VariableDeclarator::class.java).orElse(null)
                            if (vd != null) {
                                val vName = vd.nameAsString
                                val refs = enclosingMd.body.map { b ->
                                    b.findAll(NameExpr::class.java).filter { it.nameAsString == vName }
                                }.orElse(emptyList())
                                if (refs.size == 1) {
                                    val buildCall = refs[0].parentNode.orElse(null) as? MethodCallExpr
                                    val genCall = buildCall?.parentNode?.orElse(null) as? MethodCallExpr
                                    if (buildCall != null && buildCall.nameAsString == "build" && buildCall.scope.orElse(null) === refs[0] &&
                                        genCall != null && genCall.nameAsString == "generateLoot" && genCall.arguments.size == 1 &&
                                        genCall.arguments[0] === buildCall
                                    ) {
                                        val ltScope = genCall.scope.orElse(null)
                                        if (ltScope != null && postResolver.resolveExprType(ltScope)?.replace('$', '.') == "net.minecraft.loot.LootTable") {
                                            targetGenLoot = genCall
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (targetGenLoot != null && seedExprStr != null) {
                        val beforeRand = mc.toString()
                        mc.replace(sc.clone())
                        mark(line, "Move removed LootContextParameterSet.Builder.random(...) seed to LootTable.generateLoot(params, seed)", beforeRand, sc.toString())
                        val beforeGen = targetGenLoot.toString()
                        targetGenLoot.addArgument(parseExpr(seedExprStr))
                        mark(targetGenLoot.begin.map { it.line }.orElse(line), "Pass preserved loot RNG seed to LootTable.generateLoot(params, seed)", beforeGen, targetGenLoot.toString())
                    } else {
                        refusals.add(
                            RuleRefusal(
                                ruleId,
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] LootContext.Builder.random(...) was removed from 1.20.1 LootContextParameterSet.Builder and could not be losslessly moved to LootTable.generateLoot(params, seed)."
                            )
                        )
                    }
                }
            }

            if (fileMod) {
                if (!stillReferencesFqn(cu, resolver, "net.minecraft.loot.context.LootContext")) {
                    importsToRemove.add("net.minecraft.loot.context.LootContext")
                }
                for (rm in importsToRemove) cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == rm }
                for (add in importsToAdd) if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == add }) cu.addImport(add)
            }
        }

        // Pass 2: propagate LootContextParameterSet.Builder to direct callers (including Mixins into LivingEntity.dropLoot)
        if (migratedParams.isNotEmpty()) {
            for ((file, cu) in parsed) {
                val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
                var fileMod = false
                val importsToAdd = linkedSetOf<String>()
                val importsToRemove = linkedSetOf<String>()

                fun mark(line: Int, desc: String, before: String, after: String) {
                    fileMod = true
                    modifiedFiles.add(file)
                    accepted.add(ruleId)
                    changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
                }

                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    val scope = mc.scope.orElse(null)
                    val ownerFqn = if (scope != null) {
                        resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                            ?: resolver.resolveExprType(scope)?.replace('$', '.')
                    } else {
                        resolver.findEnclosingType(mc)?.let { resolver.typeDeclFqn(it) }
                    } ?: continue
                    for (key in migratedParams) {
                        if (key.ownerFqn != ownerFqn || key.methodName != mc.nameAsString || key.arity != mc.arguments.size) continue
                        val arg = mc.arguments[key.paramIdx] as? NameExpr ?: continue
                        val callerMd = mc.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                        val p = callerMd.parameters.firstOrNull { it.nameAsString == arg.nameAsString }
                        if (p != null && resolver.resolveTypeFqn(p.type)?.replace('$', '.') == oldBuilderFqn) {
                            val before = p.type.toString()
                            val nt = makeNewBuilderType(p, resolver, importsToAdd)
                            p.setType(nt)
                            mark(p.begin.map { it.line }.orElse(1), "Propagate LootContextParameterSet.Builder to caller ${callerMd.nameAsString}", before, nt.toString())
                            for (ann in callerMd.annotations) {
                                for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                                    if ("Lnet/minecraft/loot/context/LootContext" in lit.value) {
                                        val b = lit.value
                                        val a = b.replace(
                                            "Lnet/minecraft/loot/context/LootContext\$Builder;",
                                            "Lnet/minecraft/loot/context/LootContextParameterSet\$Builder;"
                                        ).replace(
                                            "build(Lnet/minecraft/loot/context/LootContextType;)Lnet/minecraft/loot/context/LootContext;",
                                            "build(Lnet/minecraft/loot/context/LootContextType;)Lnet/minecraft/loot/context/LootContextParameterSet;"
                                        ).replace(
                                            "generateLoot(Lnet/minecraft/loot/context/LootContext;Ljava/util/function/Consumer;)V",
                                            if (targetIndex == null || targetIndex.hasMethod("net.minecraft.loot.LootTable", "generateLoot", "(Lnet/minecraft/loot/context/LootContextParameterSet;JLjava/util/function/Consumer;)V")) {
                                                "generateLoot(Lnet/minecraft/loot/context/LootContextParameterSet;JLjava/util/function/Consumer;)V"
                                            } else {
                                                "generateLoot(Lnet/minecraft/loot/context/LootContextParameterSet;Ljava/util/function/Consumer;)V"
                                            }
                                        ).replace(
                                            "generateLoot(Lnet/minecraft/loot/context/LootContext;",
                                            "generateLoot(Lnet/minecraft/loot/context/LootContextParameterSet;"
                                        )
                                        if (a != b) {
                                            lit.setValue(a)
                                            mark(lit.begin.map { it.line }.orElse(1), "Update Mixin descriptor LootContext -> LootContextParameterSet", b, a)
                                        }
                                    }
                                }
                            }
                        }
                        for (vd in callerMd.findAll(VariableDeclarator::class.java)) {
                            if (vd.nameAsString == arg.nameAsString && resolver.resolveTypeFqn(vd.type)?.replace('$', '.') == oldBuilderFqn) {
                                val before = vd.type.toString()
                                val nt = makeNewBuilderType(vd, resolver, importsToAdd)
                                vd.setType(nt)
                                mark(vd.begin.map { it.line }.orElse(1), "Propagate LootContextParameterSet.Builder to caller local ${vd.nameAsString}", before, nt.toString())
                            }
                        }
                    }
                }

                if (fileMod) {
                    if (!stillReferencesFqn(cu, resolver, "net.minecraft.loot.context.LootContext")) {
                        importsToRemove.add("net.minecraft.loot.context.LootContext")
                    }
                    for (rm in importsToRemove) cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == rm }
                    for (add in importsToAdd) if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == add }) cu.addImport(add)
                }
            }
        }

        // Pass 2b: propagate LootContextParameterSet.Builder downward to project-local helper methods (e.g. interface static helpers called from getDroppedStacks)
        if (downwardHelperCalls.isNotEmpty()) {
            val hasGetOptional = targetIndex == null || targetIndex.hasMethod("net.minecraft.loot.context.LootContextParameterSet\$Builder", "getOptional")
            for ((file, cu) in parsed) {
                val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
                var fileMod = false
                val importsToAdd = linkedSetOf<String>()
                val importsToRemove = linkedSetOf<String>()

                fun mark(line: Int, desc: String, before: String, after: String) {
                    fileMod = true
                    modifiedFiles.add(file)
                    accepted.add(ruleId)
                    changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
                }

                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val clsFqn = resolver.typeDeclFqn(cd)
                    for (md in cd.methods) {
                        for (key in downwardHelperCalls) {
                            if (key.methodName != md.nameAsString || key.arity != md.parameters.size) continue
                            if (!resolver.isSubtypeOrEqual(clsFqn, setOf(key.ownerFqn))) continue
                            val p = md.parameters.getOrNull(key.paramIdx) ?: continue
                            if (resolver.resolveTypeFqn(p.type)?.replace('$', '.') != oldBuilderFqn) continue
                            val before = p.type.toString()
                            val nt = makeNewBuilderType(p, resolver, importsToAdd)
                            p.setType(nt)
                            mark(p.begin.map { it.line }.orElse(1), "Propagate LootContextParameterSet.Builder downward to helper ${cd.nameAsString}.${md.nameAsString}", before, nt.toString())
                            val pName = p.nameAsString
                            md.body.ifPresent { body ->
                                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                                    if (sc.nameAsString != pName) continue
                                    val line = mc.begin.map { it.line }.orElse(1)
                                    val b = mc.toString()
                                    when {
                                        mc.nameAsString == "parameter" && mc.arguments.size == 2 -> {
                                            mc.setName("add")
                                            mark(line, "Migrate helper LootContextParameterSet.Builder.parameter -> add", b, mc.toString())
                                        }
                                        mc.nameAsString == "optionalParameter" && mc.arguments.size == 2 -> {
                                            mc.setName("addOptional")
                                            mark(line, "Migrate helper LootContextParameterSet.Builder.optionalParameter -> addOptional", b, mc.toString())
                                        }
                                        mc.nameAsString == "getNullable" && mc.arguments.size == 1 && hasGetOptional -> {
                                            mc.setName("getOptional")
                                            mark(line, "Migrate helper LootContextParameterSet.Builder.getNullable -> getOptional", b, mc.toString())
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (fileMod) {
                    if (!stillReferencesFqn(cu, resolver, "net.minecraft.loot.context.LootContext")) {
                        importsToRemove.add("net.minecraft.loot.context.LootContext")
                    }
                    for (rm in importsToRemove) cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == rm }
                    for (add in importsToAdd) if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == add }) cu.addImport(add)
                }
            }
        }
    }

    private fun discoverPrimaryMixinPackage(info: Fabric1192ProjectLayout.ProjectInfo): String? {
        val fmj = info.fabricModJson ?: return null
        if (!fmj.isRegularFile()) return null
        val obj = runCatching { Json.parseToJsonElement(fmj.readText()).jsonObject }.getOrNull() ?: return null
        val mixinConfigName = (obj["mixins"] as? JsonArray)?.firstNotNullOfOrNull { el ->
            when (el) {
                is JsonPrimitive -> el.content
                is JsonObject -> (el["config"] as? JsonPrimitive)?.content
                else -> null
            }
        } ?: return null
        val mixinFile = info.resourceRoots.map { it.resolve(mixinConfigName) }.firstOrNull { it.isRegularFile() } ?: return null
        val mObj = runCatching { Json.parseToJsonElement(mixinFile.readText()).jsonObject }.getOrNull() ?: return null
        return (mObj["package"] as? JsonPrimitive)?.content
    }

    private fun alignMixinInjectSignaturesInCu(
        cu: CompilationUnit,
        file: Path,
        resolver: Fabric1192AstResolver,
        sourceIndex: Fabric1192SdkContext.BytecodeIndex?,
        targetIndex: Fabric1192SdkContext.BytecodeIndex,
        classRenames: Map<String, String>,
        importsToAdd: MutableSet<String>,
        refusals: MutableList<RuleRefusal>,
        mark: (String, Int, String, String, String) -> Unit,
    ) {
        for (td in cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
            val targets = resolver.resolveMixinTargets(td)
            if (targets.size != 1) continue
            val rawOwner = targets.first().replace('$', '.')
            val ownerFqn = classRenames[rawOwner] ?: rawOwner
            val sourceOwnerFqn = rawOwner
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                val injectAnn = md.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } as? NormalAnnotationExpr
                    ?: continue
                val methodExpr = injectAnn.pairs.firstOrNull { it.nameAsString == "method" }?.value ?: continue
                val methodLit = when (methodExpr) {
                    is StringLiteralExpr -> methodExpr
                    is ArrayInitializerExpr -> methodExpr.values.singleOrNull() as? StringLiteralExpr
                    else -> null
                } ?: continue
                val rawMethod = methodLit.value
                val methodName = rawMethod.substringBefore('(').substringAfterLast(';').substringAfterLast('.')
                if (methodName.isEmpty()) continue
                val explicitDesc = if ('(' in rawMethod) rawMethod.substring(rawMethod.indexOf('(')) else null

                val ciIdx = md.parameters.indexOfFirst { p ->
                    val fqn = resolver.resolveTypeFqn(p.type)?.replace('$', '.')
                    fqn == "org.spongepowered.asm.mixin.injection.callback.CallbackInfo" ||
                        fqn == "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable" ||
                        p.type.asString().startsWith("CallbackInfo")
                }
                if (ciIdx < 0) continue

                // Zero-parameter @Inject handler (only CallbackInfo) with an explicit JVM descriptor
                // whose 1.19.2 target signature changed in 1.20.1 (e.g. Main.main([Ljava/lang/String;Z)V -> main([Ljava/lang/String;)V):
                // align descriptor only when target has a unique matching-return overload whose @At(INVOKE) target still exists in bytecode.
                if (ciIdx == 0) {
                    if (explicitDesc == null) continue
                    val targetSigs0 = if (methodName == "<init>") {
                        targetIndex.getConstructorSignatures(ownerFqn)
                    } else {
                        targetIndex.getMethodSignatures(ownerFqn, methodName)
                    }
                    if (targetSigs0.isEmpty() || explicitDesc in targetSigs0) continue
                    if (sourceIndex != null) {
                        val sourceSigs0 = if (methodName == "<init>") {
                            sourceIndex.getConstructorSignatures(sourceOwnerFqn)
                        } else {
                            sourceIndex.getMethodSignatures(sourceOwnerFqn, methodName)
                        }
                        if (sourceSigs0.isNotEmpty() && explicitDesc !in sourceSigs0) continue
                    }
                    val oldRet = explicitDesc.substringAfter(')')
                    val sameRet = targetSigs0.filter { it.substringAfter(')') == oldRet }
                    val atExpr0 = injectAnn.pairs.firstOrNull { it.nameAsString == "at" }?.value
                    val atAnn0 = when (atExpr0) {
                        is NormalAnnotationExpr -> atExpr0
                        is ArrayInitializerExpr -> atExpr0.values.singleOrNull() as? NormalAnnotationExpr
                        else -> null
                    }
                    val atVal0 = (atAnn0?.pairs?.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.value
                    val invTarget0 = if (atVal0 == "INVOKE") {
                        (atAnn0.pairs.firstOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr)?.value
                    } else null
                    val ord0 = (atAnn0?.pairs?.firstOrNull { it.nameAsString == "ordinal" }?.value as? IntegerLiteralExpr)?.asNumber()?.toInt() ?: 0
                    val verified0 = sameRet.filter { sig ->
                        invTarget0 == null || targetIndex.hasInvokeTarget(ownerFqn, methodName, sig, invTarget0, ord0)
                    }
                    val line0 = md.begin.map { it.line }.orElse(1)
                    when {
                        verified0.size == 1 -> {
                            val newSig = verified0.single()
                            val prefix = rawMethod.substring(0, rawMethod.indexOf('('))
                            val before = methodLit.value
                            methodLit.setValue("$prefix$newSig")
                            mark(
                                "fabric1192.mixin-inject-signature",
                                line0,
                                "Align zero-param Mixin @Inject explicit descriptor on ${ownerFqn}.${methodName} to unique bytecode-verified 1.20.1 overload",
                                before,
                                "$prefix$newSig",
                            )
                        }
                        verified0.size > 1 -> {
                            refusals.add(
                                RuleRefusal(
                                    "fabric1192.mixin-inject-signature",
                                    file,
                                    line0,
                                    "[AMBIGUOUS_TARGET] Multiple 1.20.1 overloads of ${ownerFqn}.${methodName} match zero-param @Inject descriptor alignment: $verified0"
                                )
                            )
                        }
                        else -> {
                            refusals.add(
                                RuleRefusal(
                                    "fabric1192.mixin-inject-signature",
                                    file,
                                    line0,
                                    "[NON_LOSSLESS_FEATURE] Zero-param Mixin @Inject target ${ownerFqn}.${methodName}$explicitDesc has no bytecode-verified 1.20.1 overload (available: $targetSigs0)"
                                )
                            )
                        }
                    }
                    continue
                }

                val handlerParams = md.parameters.subList(0, ciIdx)
                val targetExpected = handlerParams.mapNotNull { p -> astTypeToJvmDescriptor(p.type, resolver, targetIndex, classRenames) }
                if (targetExpected.size != handlerParams.size) continue

                val targetSigs = if (methodName == "<init>") {
                    targetIndex.getConstructorSignatures(ownerFqn)
                } else {
                    targetIndex.getMethodSignatures(ownerFqn, methodName)
                }
                if (targetSigs.isEmpty()) continue
                val targetParamLists = targetSigs.mapNotNull { sig -> parseMethodParamDescriptors(sig)?.let { sig to it } }
                if (targetParamLists.any { it.second == targetExpected }) continue

                if (sourceIndex != null) {
                    val sourceExpected = handlerParams.mapNotNull { p -> astTypeToJvmDescriptor(p.type, resolver, sourceIndex, emptyMap()) }
                    val sourceSigs = if (methodName == "<init>") {
                        sourceIndex.getConstructorSignatures(sourceOwnerFqn)
                    } else {
                        sourceIndex.getMethodSignatures(sourceOwnerFqn, methodName)
                    }
                    if (sourceExpected.size == handlerParams.size &&
                        sourceSigs.isNotEmpty() &&
                        sourceSigs.none { parseMethodParamDescriptors(it) == sourceExpected }
                    ) {
                        continue
                    }
                }

                val insertMatches = targetParamLists.mapNotNull { (sig, tp) ->
                    (alignFullParamList(targetExpected, tp) as? LvtAlignment.Insert)?.let { sig to it }
                }
                val line = md.begin.map { it.line }.orElse(1)
                when {
                    insertMatches.size == 1 -> {
                        val (matchedSig, ins) = insertMatches.single()
                        val resolvedTypes = ins.descriptors.map { desc ->
                            jvmDescriptorToAstType(desc, md, resolver, importsToAdd)
                        }
                        if (resolvedTypes.any { it == null }) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric1192.mixin-inject-signature",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] Unable to synthesize parameter types ${ins.descriptors} for @Inject ${ownerFqn}.${methodName}"
                                )
                            )
                            continue
                        }
                        val before = md.declarationAsString
                        for ((offset, astType) in resolvedTypes.withIndex()) {
                            val paramName = "modporter\$param${ins.insertAt + offset}"
                            md.parameters.add(ins.insertAt + offset, Parameter(astType!!, paramName))
                        }
                        if (explicitDesc != null && explicitDesc != matchedSig) {
                            val prefix = rawMethod.substring(0, rawMethod.indexOf('('))
                            methodLit.setValue("$prefix$matchedSig")
                        }
                        mark(
                            "fabric1192.mixin-inject-signature",
                            line,
                            "Align Mixin @Inject target parameters in ${md.nameAsString} with 1.20.1 ${ownerFqn}.${methodName} (${ins.descriptors.size} inserted)",
                            before,
                            md.declarationAsString,
                        )
                    }
                    insertMatches.size > 1 -> {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.mixin-inject-signature",
                                file,
                                line,
                                "[AMBIGUOUS_TARGET] Multiple 1.20.1 overloads of ${ownerFqn}.${methodName} match @Inject parameter alignment: ${insertMatches.map { it.first }}"
                            )
                        )
                    }
                    else -> {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.mixin-inject-signature",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] Mixin @Inject ${md.nameAsString} parameters $targetExpected cannot be losslessly aligned with 1.20.1 ${ownerFqn}.${methodName} overloads $targetSigs"
                            )
                        )
                    }
                }
            }
        }
    }

    private fun alignMixinLocalCapturesInCu(
        cu: CompilationUnit,
        file: Path,
        resolver: Fabric1192AstResolver,
        targetIndex: Fabric1192SdkContext.BytecodeIndex,
        classRenames: Map<String, String>,
        importsToAdd: MutableSet<String>,
        refusals: MutableList<RuleRefusal>,
        mark: (String, Int, String, String, String) -> Unit,
    ) {
        for (td in cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
            val targets = resolver.resolveMixinTargets(td)
            if (targets.size != 1) continue
            val rawOwner = targets.first().replace('$', '.')
            val ownerFqn = classRenames[rawOwner] ?: rawOwner
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                val injectAnn = md.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } as? NormalAnnotationExpr
                    ?: continue
                val localsExpr = injectAnn.pairs.firstOrNull { it.nameAsString == "locals" }?.value ?: continue
                if ("CAPTURE_" !in localsExpr.toString()) continue

                val methodExpr = injectAnn.pairs.firstOrNull { it.nameAsString == "method" }?.value ?: continue
                val rawMethod = when (methodExpr) {
                    is StringLiteralExpr -> methodExpr.value
                    is ArrayInitializerExpr -> (methodExpr.values.singleOrNull() as? StringLiteralExpr)?.value
                    else -> null
                } ?: continue
                val methodName = rawMethod.substringBefore('(').substringAfterLast(';')
                val methodDesc = if ('(' in rawMethod) rawMethod.substring(rawMethod.indexOf('(')) else null

                val atExpr = injectAnn.pairs.firstOrNull { it.nameAsString == "at" }?.value ?: continue
                val atAnn = when (atExpr) {
                    is NormalAnnotationExpr -> atExpr
                    is ArrayInitializerExpr -> atExpr.values.singleOrNull() as? NormalAnnotationExpr
                    else -> null
                } ?: continue
                val atValue = (atAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.value
                if (atValue != "INVOKE") continue
                val invokeTarget = (atAnn.pairs.firstOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr)?.value ?: continue
                val ordinal = (atAnn.pairs.firstOrNull { it.nameAsString == "ordinal" }?.value as? IntegerLiteralExpr)?.asNumber()?.toInt() ?: 0

                val targetLvt = targetIndex.getLiveLocalsAtInvoke(ownerFqn, methodName, methodDesc, invokeTarget, ordinal) ?: continue
                val ciIdx = md.parameters.indexOfFirst { p ->
                    val fqn = resolver.resolveTypeFqn(p.type)?.replace('$', '.')
                    fqn == "org.spongepowered.asm.mixin.injection.callback.CallbackInfo" ||
                        fqn == "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable" ||
                        p.type.asString().startsWith("CallbackInfo")
                }
                if (ciIdx < 0 || ciIdx + 1 >= md.parameters.size) continue

                val capturedParams = md.parameters.subList(ciIdx + 1, md.parameters.size)
                val expected = capturedParams.mapNotNull { p -> astTypeToJvmDescriptor(p.type, resolver, targetIndex, classRenames) }
                if (expected.size != capturedParams.size) continue
                val align = alignLocalCaptureLvt(expected, targetLvt) { subDesc, supDesc ->
                    if (subDesc.startsWith("L") && subDesc.endsWith(";") && supDesc.startsWith("L") && supDesc.endsWith(";")) {
                        val subFqn = subDesc.substring(1, subDesc.length - 1).replace('/', '.')
                        val supFqn = supDesc.substring(1, supDesc.length - 1).replace('/', '.')
                        targetIndex.isStrictSubtype(subFqn, supFqn)
                    } else false
                }
                when (align) {
                    is LvtAlignment.ExactMatch -> Unit
                    is LvtAlignment.Narrow -> {
                        val line = md.begin.map { it.line }.orElse(1)
                        val resolved = align.narrowed.mapValues { (_, desc) ->
                            jvmDescriptorToAstType(desc, md, resolver, importsToAdd)
                        }
                        if (resolved.values.any { it == null }) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric1192.mixin-lvt-align",
                                    file,
                                    line,
                                    "[NON_LOSSLESS_FEATURE] Unable to synthesize narrowed LocalCapture types ${align.narrowed.values} (${ownerFqn}.${methodName})"
                                )
                            )
                        } else {
                            val before = md.declarationAsString
                            for ((idx, newType) in resolved) {
                                md.parameters[ciIdx + 1 + idx].setType(newType!!)
                            }
                            mark(
                                "fabric1192.mixin-lvt-align",
                                line,
                                "Narrow Mixin LocalCapture parameter type(s) in ${md.nameAsString} to 1.20.1 bytecode subtype(s)",
                                before,
                                md.declarationAsString,
                            )
                        }
                    }
                    is LvtAlignment.Incompatible -> {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.mixin-lvt-align",
                                file,
                                md.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] ${align.reason} (${ownerFqn}.${methodName})"
                            )
                        )
                    }
                    is LvtAlignment.Insert -> {
                        val line = md.begin.map { it.line }.orElse(1)
                        val before = md.declarationAsString
                        for ((offset, desc) in align.descriptors.withIndex()) {
                            val paramType = jvmDescriptorToAstType(desc, md, resolver, importsToAdd) ?: continue
                            val paramName = "modporter\$lvt${align.insertAt + offset}"
                            md.parameters.add(ciIdx + 1 + align.insertAt + offset, Parameter(paramType, paramName))
                        }
                        mark(
                            "fabric1192.mixin-lvt-align",
                            line,
                            "Align Mixin LocalCapture parameters in ${md.nameAsString} with 1.20.1 target bytecode LVT (${align.descriptors.size} inserted)",
                            before,
                            md.declarationAsString,
                        )
                    }
                }
            }
        }
    }

    private fun astTypeToJvmDescriptor(
        type: com.github.javaparser.ast.type.Type,
        resolver: Fabric1192AstResolver,
        targetIndex: Fabric1192SdkContext.BytecodeIndex,
        classRenames: Map<String, String> = emptyMap(),
    ): String? {
        if (type.isPrimitiveType) {
            return when (type.asPrimitiveType().type) {
                com.github.javaparser.ast.type.PrimitiveType.Primitive.BOOLEAN -> "Z"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.BYTE -> "B"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.SHORT -> "S"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.CHAR -> "C"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.INT -> "I"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.LONG -> "J"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.FLOAT -> "F"
                com.github.javaparser.ast.type.PrimitiveType.Primitive.DOUBLE -> "D"
                null -> null
            }
        }
        if (type.isArrayType) {
            val comp = astTypeToJvmDescriptor(type.asArrayType().componentType, resolver, targetIndex, classRenames) ?: return null
            return "[$comp"
        }
        val fqn = resolver.resolveTypeFqn(type) ?: return null
        val rawDot = fqn.replace('$', '.')
        val dot = classRenames[rawDot]
            ?: (if (classRenames.isNotEmpty()) NESTED_TO_TOP_LEVEL_RENAMES[rawDot] else null)
            ?: run {
                val nested = classRenames.entries.firstOrNull { (oldOwner, _) -> rawDot.startsWith("$oldOwner.") }
                if (nested != null) nested.value + rawDot.removePrefix(nested.key) else rawDot
            }
        val internal = if (targetIndex.hasClass(dot)) {
            dot.replace('.', '/')
        } else {
            // Try nested-class `$` separator from right to left (e.g. LootContextParameterSet.Builder -> LootContextParameterSet$Builder)
            var candidate = dot
            var found: String? = null
            while (candidate.contains('.')) {
                val lastDot = candidate.lastIndexOf('.')
                candidate = candidate.substring(0, lastDot) + '$' + candidate.substring(lastDot + 1)
                if (targetIndex.hasClass(candidate)) {
                    found = candidate.replace('.', '/')
                    break
                }
            }
            found ?: dot.replace('.', '/')
        }
        return "L$internal;"
    }

    private fun jvmDescriptorToAstType(
        desc: String,
        anchor: com.github.javaparser.ast.Node,
        resolver: Fabric1192AstResolver,
        importsToAdd: MutableSet<String>,
    ): com.github.javaparser.ast.type.Type? {
        return when (desc) {
            "Z" -> com.github.javaparser.ast.type.PrimitiveType.booleanType()
            "B" -> com.github.javaparser.ast.type.PrimitiveType.byteType()
            "S" -> com.github.javaparser.ast.type.PrimitiveType.shortType()
            "C" -> com.github.javaparser.ast.type.PrimitiveType.charType()
            "I" -> com.github.javaparser.ast.type.PrimitiveType.intType()
            "J" -> com.github.javaparser.ast.type.PrimitiveType.longType()
            "F" -> com.github.javaparser.ast.type.PrimitiveType.floatType()
            "D" -> com.github.javaparser.ast.type.PrimitiveType.doubleType()
            else -> {
                if (desc.startsWith("[")) {
                    val comp = jvmDescriptorToAstType(desc.substring(1), anchor, resolver, importsToAdd) ?: return null
                    com.github.javaparser.ast.type.ArrayType(comp)
                } else if (desc.startsWith("L") && desc.endsWith(";")) {
                    val raw = desc.substring(1, desc.length - 1).replace('/', '.')
                    val dotFqn = raw.replace('$', '.')
                    val topFqn = raw.substringBefore('$')
                    val simple = dotFqn.substringAfterLast('.')
                    if ('$' !in raw && resolver.isSimpleNameSafeAt(anchor, simple, dotFqn, willImportTarget = true)) {
                        importsToAdd.add(dotFqn)
                        ClassOrInterfaceType(null, simple)
                    } else if ('$' in raw) {
                        val topSimple = topFqn.substringAfterLast('.')
                        val nestedRest = raw.substringAfter('$').replace('$', '.')
                        if (resolver.isSimpleNameSafeAt(anchor, topSimple, topFqn, willImportTarget = true)) {
                            importsToAdd.add(topFqn)
                            resolver.buildQualifiedType("$topSimple.$nestedRest")
                        } else {
                            resolver.buildQualifiedType(dotFqn)
                        }
                    } else {
                        resolver.buildQualifiedType(dotFqn)
                    }
                } else null
            }
        }
    }

    private fun bridgeRef(
        resolver: Fabric1192AstResolver,
        anchor: com.github.javaparser.ast.Node,
        bridgeFqn: String,
        simple: String,
        importsToAdd: MutableSet<String>,
    ): String {
        val pkg = bridgeFqn.substringBeforeLast('.', "")
        val cuPkg = anchor.findCompilationUnit().flatMap { it.packageDeclaration }.map { it.nameAsString }.orElse("")
        return if (pkg == cuPkg) {
            simple
        } else if (resolver.isSimpleNameSafeAt(anchor, simple, bridgeFqn, willImportTarget = true)) {
            importsToAdd.add(bridgeFqn)
            simple
        } else {
            bridgeFqn
        }
    }

    private fun generateBiomeBridgeSource(pkg: String): String {
        val pkgLine = if (pkg.isEmpty()) "" else "package $pkg;\n\n"
        return """
            |${pkgLine}import net.minecraft.world.biome.Biome;
            |
            |/**
            | * Generated by ModPorter (fabric-1.19.2-to-fabric-1.20.1).
            | * Reads Biome.weather.downfall() widened via Fabric v2 accessWidener.
            | */
            |public final class $BIOME_BRIDGE_SIMPLE {
            |    private $BIOME_BRIDGE_SIMPLE() {}
            |
            |    public static float getDownfall(Biome biome) {
            |        return biome.weather.downfall();
            |    }
            |}
            |
        """.trimMargin()
    }

    private fun generateLoginHandlerAccessorSource(pkg: String): String {
        val pkgLine = if (pkg.isEmpty()) "" else "package $pkg;\n\n"
        return """
            |${pkgLine}import net.minecraft.network.ClientConnection;
            |import net.minecraft.server.network.ServerLoginNetworkHandler;
            |import org.spongepowered.asm.mixin.Mixin;
            |import org.spongepowered.asm.mixin.gen.Accessor;
            |
            |/**
            | * Generated by ModPorter (fabric-1.19.2-to-fabric-1.20.1).
            | * Exposes package-private ServerLoginNetworkHandler.connection on Minecraft 1.20.1.
            | */
            |@Mixin(ServerLoginNetworkHandler.class)
            |public interface $LOGIN_ACCESSOR_SIMPLE {
            |    @Accessor("connection")
            |    ClientConnection modporter${'$'}getConnection();
            |}
            |
        """.trimMargin()
    }

    private fun findDamageSourcesReceiver(
        node: com.github.javaparser.ast.Node,
        factoryArgs: List<Expression>,
        resolver: Fabric1192AstResolver,
    ): String? {
        // 1. Direct target of `<entity>.damage(DamageSource.*, ...)`
        val parent = node.parentNode.orElse(null)
        if (parent is MethodCallExpr && parent.nameAsString == "damage" &&
            parent.arguments.isNotEmpty() && parent.arguments[0] === node
        ) {
            val targetScope = parent.scope.orElse(null)
            if (targetScope != null && resolver.isSideEffectFreeExpr(targetScope)) {
                val tType = resolver.resolveExprType(targetScope)?.replace('$', '.')
                if (tType != null && resolver.isSubtypeOrEqual(tType, setOf("net.minecraft.entity.Entity"))) {
                    return targetScope.toString()
                }
            } else if (targetScope == null && resolver.isInsideEntityTypeOrMixin(parent)) {
                return "this"
            }
        }
        // 2. Inside an Entity subclass or Entity mixin (non-static context)
        val enclosingCallable = node.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
        if (enclosingCallable?.isStatic != true && resolver.isInsideEntityTypeOrMixin(node)) {
            val td = resolver.findEnclosingType(node)
            val directlyExtendsEntity = td != null && resolver.isSubtypeOrEqual(resolver.typeDeclFqn(td), setOf("net.minecraft.entity.Entity"))
            return if (directlyExtendsEntity) "this" else "((net.minecraft.entity.Entity) (Object) this)"
        }
        // 3. A side-effect-free Entity argument to the DamageSource factory (e.g. DamageSource.player(player))
        for (arg in factoryArgs) {
            if (!resolver.isSideEffectFreeExpr(arg)) continue
            val t = resolver.resolveExprType(arg)?.replace('$', '.') ?: continue
            if (resolver.isSubtypeOrEqual(t, setOf("net.minecraft.entity.Entity"))) {
                return if (arg is NameExpr || arg is ThisExpr) arg.toString() else "($arg)"
            }
        }
        // 4. Nearest in-scope World or Entity variable/parameter/field
        return resolver.findNearestVarOfType(node, setOf("net.minecraft.world.World", "net.minecraft.entity.Entity"))
    }

    private fun widenAssignedPlayerListPacketType(
        oce: ObjectCreationExpr,
        resolver: Fabric1192AstResolver,
        importsToAdd: MutableSet<String>,
        mark: (String, Int, String, String, String) -> Unit,
    ) {
        val parent = oce.parentNode.orElse(null)
        val existingPacket = resolver.resolveUnqualifiedType("Packet", oce)?.replace('$', '.')
        val canUseSimplePacket = existingPacket == null ||
            existingPacket == "net.minecraft.network.Packet" ||
            existingPacket == "net.minecraft.network.packet.Packet"
        val packetType = if (canUseSimplePacket) {
            if (existingPacket == null) importsToAdd.add("net.minecraft.network.packet.Packet")
            ClassOrInterfaceType(null, "Packet").setTypeArguments(NodeList(WildcardType()))
        } else {
            resolver.buildQualifiedType("net.minecraft.network.packet.Packet").setTypeArguments(NodeList(WildcardType()))
        }
        if (parent is VariableDeclarator && parent.initializer.orElse(null) === oce) {
            val tFqn = resolver.resolveTypeFqn(parent.type)?.replace('$', '.')
            if (tFqn == "net.minecraft.network.packet.s2c.play.PlayerListS2CPacket") {
                val before = parent.type.toString()
                parent.setType(packetType)
                mark("fabric1192.entity-packet", parent.begin.map { it.line }.orElse(1), "Widen local variable type PlayerListS2CPacket -> Packet<?> for PlayerRemoveS2CPacket", before, packetType.toString())
            }
            return
        }
        if (parent is AssignExpr && parent.value === oce) {
            val fieldName = when (val lhs = parent.target) {
                is NameExpr -> lhs.nameAsString
                is FieldAccessExpr -> if (lhs.scope is ThisExpr) lhs.nameAsString else null
                else -> null
            } ?: return
            val td = resolver.findEnclosingType(oce) ?: return
            for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                if (fd.variables.size != 1) continue
                val v = fd.variables[0]
                if (v.nameAsString != fieldName) continue
                val tFqn = resolver.resolveTypeFqn(v.type)?.replace('$', '.')
                if (tFqn == "net.minecraft.network.packet.s2c.play.PlayerListS2CPacket") {
                    val before = v.type.toString()
                    v.setType(packetType)
                    mark("fabric1192.entity-packet", fd.begin.map { it.line }.orElse(1), "Widen field '$fieldName' type PlayerListS2CPacket -> Packet<?> for PlayerRemoveS2CPacket", before, packetType.toString())
                }
            }
        }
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
