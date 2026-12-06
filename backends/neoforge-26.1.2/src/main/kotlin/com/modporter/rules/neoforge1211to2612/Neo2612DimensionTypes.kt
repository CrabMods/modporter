package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Dimension type JSON (`data/<namespace>/dimension_type/`, data generator output under `src/generated` included) from the
 * 1.21.1 codec (DimensionType.java:52-71, :194-201) to the 26.1.2 codec (DimensionType.java:109-135). 26.1.2 runs no
 * DataFixer over dimension types (RegistryDataLoader decodes the JSON directly) and requires `has_ender_dragon_fight`, so an
 * unmigrated 1.21.1 file fails the registry load.
 *
 * A file migrates only when every 1.21.1 field it sets has a proven 26.1.2 effect; every other field fails closed with its
 * evidence (one error per file listing each inexact field):
 * - Copied unchanged: `has_skylight`, `has_ceiling`, `coordinate_scale`, `min_y`, `height`, `logical_height`, `infiniburn`,
 *   `ambient_light`, `monster_spawn_light_level`, `monster_spawn_block_light_limit` (same names and codecs).
 * - `has_ender_dragon_fight: false`: 1.21.1 created a fight only for the `minecraft:the_end` level with the built-in END type
 *   (ServerLevel.java:289-293), which no type outside the `minecraft` namespace is; vanilla type overrides fail closed.
 * - `ultrawarm: true` sets `gameplay/water_evaporates` (BucketItem, IceBlock, WetSpongeBlock, PointedDripstoneBlock mud,
 *   NeoForge FluidType), `gameplay/fast_lava` (LavaFluid, NeoForgeMod lava motion) and `visual/default_dripstone_particle`
 *   lava (PointedDripstoneBlock#getDripFluid), as the 26.1.2 nether does (DimensionTypes.java:87-91).
 * - `piglin_safe: true` sets `gameplay/piglins_zombify: false` (AbstractPiglin, Hoglin); `has_raids: false` sets
 *   `gameplay/can_start_raid: false` (Raids#createOrExtendRaid); `respawn_anchor_works` becomes the same-named attribute.
 * - `bed_works: false` (with either `natural`): the bed explodes before any sleep or spawn check in both versions (BedBlock),
 *   bed respawns are refused (ServerPlayer#findRespawnAndUseSpawnBlock), nether portals spawn no piglins
 *   (`nether_portal_spawns_piglin` defaults to false), the clock spins (1.21.1 ItemProperties.java:147; 26.1.2 clock.json
 *   reads daytime only in `minecraft:overworld`) and the spawn compass spins (1.21.1 CompassItem.java:26; 26.1.2
 *   CompassAngleState.java:117-121 with the world spawn in another dimension): `gameplay/bed_rule` EXPLODES, as the 26.1.2
 *   nether and end, which were the 1.21.1 types with these values.
 * - `effects: minecraft:overworld` (also the 1.21.1 default) with `ambient_light: 0.0`: the 26.1.2 overworld's sky, cardinal
 *   light, clouds, fog and sky fallback colours and ambient light colour (DimensionTypes.java:31-42).
 * - `audio/background_music` of the overworld: 1.21.1 chose music by level key, not type (Minecraft#getSituationalMusic):
 *   outside the vanilla nether and end, creative music in creative flight, else the biome's music or `Musics.GAME`
 *   (12000-24000 ticks in both versions). `audio/ambient_sounds` LEGACY_CAVE_SETTINGS: every 1.21.1 overworld and end biome
 *   set exactly that mood and nothing else (OverworldBiomes, EndBiomes), and their 26.1.2 forms set no ambient sounds of their
 *   own, so the dimension supplies it as the 26.1.2 overworld and end do; nether biomes set their own in both versions.
 * - No `fixed_time`: the level's time is the overworld's when no project level can hold a day time of its own
 *   ([Neo2612LevelInternals.levelDataProof]: `MinecraftServer#createLevels` and project levels over
 *   `getWorldData().overworldData()` read it through `DerivedLevelData`), so the type follows the overworld clock and the
 *   overworld timelines (`#minecraft:in_overworld`, default clock `minecraft:overworld`), as the 26.1.2 overworld does.
 *
 * - `natural: true` (round 10 lead decision, restored by generated mixins): the clock shows the dimension's time and the spawn
 *   compass points at the world spawn position in it ([Neo2612LevelInternals.generatedMixins] `LegacyNaturalClockMixin`,
 *   `LegacyNaturalCompassMixin`, scoped to the natural types of the mod owning the namespace; a type they do not cover fails
 *   closed); nether portals spawn zombified piglins (1.21.1 NetherPortalBlock.java:72, 26.1.2 :70 `gameplay/nether_portal_spawns_piglin`);
 *   with `bed_works: true` the bed sets the spawn and lets the player sleep only when it is dark (1.21.1 ServerPlayer.java:964-973,
 *   `isDay()`; 26.1.2 `bed_rule` CAN_SLEEP_WHEN_DARK, as the 26.1.2 overworld), with `fixed_time` always (1.21.1 `isDay()` is false
 *   in a fixed-time type, Level.java; 26.1.2 `isDarkOutside()` too, Level.java:403); with `bed_works: false` the bed explodes as above.
 * - Data generator `new DimensionType(...)` (1.21.1 DimensionType.java:78-96) with the same per-field contract becomes the
 *   26.1.2 constructor (DimensionType.java:61-78) with the same attributes, built as vanilla DimensionTypes.java:28-63 builds
 *   the overworld: the timelines and default clock come from the enclosing BootstrapContext's lookups.
 *
 * - `fixed_time` (round 11 lead decisions 3 and 4): `has_fixed_time`, the constant `gameplay/sky_light_level` whose 26.1.2
 *   darkening equals the 1.21.1 one at clear sky, full rain and full thunder ([fixedSkyLightLevel]; a time whose 1.21.1 cat-gift
 *   or turtle-egg window the default attributes miss fails closed), the other day attributes at their 26.1.2 defaults (1.21.1
 *   isDay and isNight were both false, Level.java:397-403), and the overworld clock's moon, villager schedule and early game
 *   timelines, which 1.21.1 read from the overworld's day time.
 * - `effects: minecraft:the_nether` with `fixed_time` and no skylight: the 26.1.2 vanilla nether's skybox none, nether cardinal
 *   lighting and fog distances, no clouds, and the ambient light colour #0a0a0a of the 1.21.1 ambient 0.0 lightmap (lead decision 3).
 *
 * - `fixed_time` with overworld or nether effects (round 12 lead decision 2): the 1.21.1 client visuals at the fixed time of day
 *   ([fixedTimeline]: sun, moon and star angles, star brightness, sky, fog, cloud and sunrise colours, lightmap sky factor and colour),
 *   computed with the 1.21.1 formulas, as a generated single-keyframe timeline `<namespace>:modporter_fixed_time/<effects>_<time>`
 *   listed with the type's timelines; a data generator type references it through the bootstrap context's timeline lookup and the
 *   project's dimension type RegistrySetBuilder gains the generated `LegacyFixedTimelines` bootstrap ([Neo2612LevelInternals]).
 *
 * Pending (fail closed now): other `effects`, other `ambient_light` values, `bed_works: true` with `natural: false`.
 */
class Neo2612DimensionTypes {
    private val levelData = mutableMapOf<Path, String?>()
    private val customEffects = mutableMapOf<Path, Map<String, CustomEffectsSpec>>()
    private val legacyClocks = mutableMapOf<Path, Map<String, Neo2612LegacyClock.Clock>>()

    /** Records [Neo2612LevelInternals.levelDataProof] of the project: null proves no project level holds a day time of its own. */
    fun levelData(project: Path, shape: String?) { levelData[key(project)] = shape }

    /** Records custom `RegisterDimensionSpecialEffectsEvent` registrations scanned from the project's sources. */
    internal fun customEffects(project: Path, specs: Map<String, CustomEffectsSpec>) { customEffects[key(project)] = specs }

    /** Records dedicated legacy clocks (round 14 design D) per declared dimension type id for this project. */
    internal fun legacyClocks(project: Path, clocks: Map<String, Neo2612LegacyClock.Clock>) { legacyClocks[key(project)] = clocks }

    private fun ownCustomEffects(project: Path): Map<String, CustomEffectsSpec> = customEffects[key(project)].orEmpty()
    private fun ownLegacyClocks(project: Path): Map<String, Neo2612LegacyClock.Clock> = legacyClocks[key(project)].orEmpty()

    /** Dimension type JSON files under the resource roots [Neo2612ResourcesPass] migrates. */
    fun declared(project: Path): List<Path> =
        (listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")) + Neo2612CarriedOutputs.roots(project)).flatMap { files(it) }

    /**
     * Migrates every dimension type under [root] through [emit] and returns one report note per file; throws with every
     * inexact field of every file otherwise.
     */
    fun migrate(project: Path, root: Path, read: (Path) -> String, emit: (Path, String) -> Unit,
                natural: (String) -> String? = { "no generated clock and compass mixins are known" }): List<ReportNote> {
        val errors = mutableListOf<String>()
        val notes = mutableListOf<ReportNote>()
        for (file in files(root)) {
            val relative = root.resolve("data").relativize(file).toString().replace('\\', '/')
            val id = "${relative.substringBefore('/')}:${relative.substringAfter("dimension_type/").removeSuffix(".json")}"
            try {
                val legacy = Json.parseToJsonElement(read(file)).jsonObject
                val plan = plan(id, legacy, { natural(id) }, { ownLevelData(project) }, customEffects = ownCustomEffects(project),
                    legacyClocks = ownLegacyClocks(project))
                emit(file, json.encodeToString(JsonObject.serializer(), plan.json) + "\n")
                // The generated constant timeline of a fixed-time type lives beside it in the same data root (round 12 lead decision 2).
                plan.timeline?.let { timeline ->
                    emit(root.resolve("data/${timeline.id.substringBefore(':')}/timeline/${timeline.id.substringAfter(':')}.json"), timeline.json())
                }
                notes += ReportNote(SECTION, "`$id` (${project.relativize(file).toString().replace('\\', '/')}): ${plan.note}")
            } catch (failure: IllegalArgumentException) {
                errors += "Dimension type $id ($file): ${failure.message}"
            }
        }
        require(errors.isEmpty()) { errors.joinToString("; ") }
        return notes
    }

    /** The recorded proof, or for a project the API pass did not analyse, whether any Java source names a level data at all. */
    private fun ownLevelData(project: Path): String? {
        val key = key(project)
        if (key in levelData) return levelData[key]
        val named = Neo2612SourceSets.conventionalJavaRoots(project).flatMap { Neo2612SourceSets.javaFiles(it) }
            .firstOrNull { Regex("(?i)leveldata").containsMatchIn(it.readText()) }
        return named?.let { "$it names a level data and was not analysed by the API pass" }
    }

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    companion object {
        const val SECTION = "26.1.2 dimension types"
        private val json = Json { prettyPrint = true }
        private val LEGACY_KEYS = setOf("fixed_time", "has_skylight", "has_ceiling", "ultrawarm", "natural", "coordinate_scale", "bed_works",
            "respawn_anchor_works", "min_y", "height", "logical_height", "infiniburn", "effects", "ambient_light", "piglin_safe", "has_raids",
            "monster_spawn_light_level", "monster_spawn_block_light_limit")
        private val COPIED = listOf("has_skylight", "has_ceiling", "coordinate_scale", "min_y", "height", "logical_height", "infiniburn",
            "ambient_light", "monster_spawn_light_level", "monster_spawn_block_light_limit")
        private val FLAGS = listOf("has_skylight", "has_ceiling", "ultrawarm", "natural", "bed_works", "respawn_anchor_works", "piglin_safe", "has_raids")
        private const val OVERWORLD_EFFECTS = "minecraft:overworld"

        private const val DIMENSION_TYPE = "net.minecraft.world.level.dimension.DimensionType"
        /** Parameters of the 1.21.1 constructor (DimensionType.java:78-96) and of MonsterSettings (:194-201), as JSON keys. */
        private val PARAMETERS = listOf("fixed_time", "has_skylight", "has_ceiling", "ultrawarm", "natural", "coordinate_scale", "bed_works",
            "respawn_anchor_works", "min_y", "height", "logical_height", "infiniburn", "effects", "ambient_light")
        private val EFFECTS_FIELDS = mapOf("OVERWORLD_EFFECTS" to "minecraft:overworld", "NETHER_EFFECTS" to "minecraft:the_nether", "END_EFFECTS" to "minecraft:the_end")
        private const val NETHER_EFFECTS = "minecraft:the_nether"
        /**
         * The timelines of a fixed-time type: `#minecraft:in_overworld` without `minecraft:day` (vanilla tags/timeline): 1.21.1 read
         * the moon phase (LevelTimeAccess.java:8-18, DimensionType#moonPhase has no fixed time), villager schedules and the early game
         * patrol day count from the level's day time, which every project level reads from the overworld ([Neo2612LevelInternals]).
         */
        private val FIXED_TIMELINES = listOf("minecraft:villager_schedule" to "VILLAGER_SCHEDULE", "minecraft:moon" to "MOON",
            "minecraft:early_game" to "EARLY_GAME")

        /** 1.21.1 Mth's sine table (Mth.java: `(float) Math.sin(i * Math.PI * 2.0 / 65536.0)`). */
        private val SIN = FloatArray(65536) { Math.sin(it * Math.PI * 2.0 / 65536.0).toFloat() }
        private fun cos1211(value: Float) = SIN[(value * 10430.378f + 16384.0f).toInt() and 65535]
        private fun sin1211(value: Float) = SIN[(value * 10430.378f).toInt() and 65535]
        private const val TWO_PI = (Math.PI * 2).toFloat()

        /** 26.1.2 ARGB.as8BitChannel (ARGB.java:225): how vanilla turns a float colour factor into a channel (ARGB.colorFromFloat). */
        private fun channel(value: Float) = Math.floor((value * 255.0f).toDouble()).toInt().coerceIn(0, 255)
        private fun rgb(r: Float, g: Float, b: Float) = (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
        private fun argb(a: Float, r: Float, g: Float, b: Float) = (channel(a) shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
        private fun hexRgb(color: Int) = "#%06x".format(color and 0xFFFFFF)
        private fun hexArgb(color: Int) = "#%08x".format(color)

        /**
         * One constant track of a generated fixed-time timeline ([fixedTimeline]): the attribute (JSON id and EnvironmentAttributes
         * constant), its modifier (JSON operation and AttributeModifier expression; null: override) and the single keyframe value.
         */
        internal class FixedTrack(val attribute: String, val constant: String, val modifier: String?, val modifierJava: String?,
                                  val json: JsonElement, val java: String, val formula: String)

        /** A generated single-keyframe timeline (KeyframeTrackSampler.java:16-19 bakes one keyframe to a constant) of a fixed-time type. */
        internal class FixedTimeline(val id: String, val time: Long, val effects: String, val tracks: List<FixedTrack>) {
            /** The Timeline.DIRECT_CODEC form (Timeline.java:31-40, AttributeTrack.java:16-19, KeyframeTrack.java:24-31), keys sorted as data generators save them. */
            fun json(): String = json.encodeToString(JsonObject.serializer(), buildJsonObject {
                put("clock", "minecraft:overworld")
                putJsonObject("tracks") {
                    for (track in tracks.sortedBy { it.attribute }) putJsonObject(track.attribute) {
                        putJsonArray("keyframes") { addJsonObject { put("ticks", 0); put("value", track.json) } }
                        track.modifier?.let { put("modifier", it) }
                    }
                }
            }) + "\n"

            /** `context.register(...)` of this timeline in a `BootstrapContext<Timeline>` named [context] with the overworld clock [clock]. */
            fun register(context: String, clock: String): String {
                val tracks = tracks.sortedBy { it.attribute }.joinToString("\n") { track ->
                    val attribute = "EnvironmentAttributes.${track.constant}"
                    if (track.modifierJava == null) "            .addTrack($attribute, track -> track.addKeyframe(0, ${track.java}))"
                    else "            .addModifierTrack($attribute, ${track.modifierJava}, track -> track.addKeyframe(0, ${track.java}))"
                }
                return "        $context.register(ResourceKey.create(Registries.TIMELINE, Identifier.fromNamespaceAndPath(\"${id.substringBefore(':')}\", " +
                    "\"${id.substringAfter(':')}\")), Timeline.builder($clock)\n$tracks\n            .build());"
            }

            /** The tracks with their 1.21.1 formulas, for the report. */
            fun describe(): String = tracks.sortedBy { it.attribute }.joinToString(", ") { "${it.attribute} ${it.modifier ?: "override"} ${it.json} (${it.formula})" }
        }

        internal class CustomEffectsSpec(
            val id: String,
            val typeName: String,
            val cloudHeight: Float,
            val skybox: String,
            val cardinalLight: String,
            val hasSunriseColor: Boolean,
            val fogFormula: String,
            val customSkybox: Boolean,
            val customWeather: Boolean,
            val customClouds: Boolean,
            val inexactReason: String? = null,
            val customSunrise: Boolean = false
        )

        /** The effects whose time-of-day dependent visuals [fixedTimeline] reproduces. */
        internal val FIXED_VISUAL_EFFECTS = setOf("minecraft:overworld", "minecraft:the_nether")

        private const val REGISTER_EFFECTS_EVENT = "net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent"
        private const val DIMENSION_SPECIAL_EFFECTS = "net.minecraft.client.renderer.DimensionSpecialEffects"

        internal fun scanCustomEffects(units: Collection<com.github.javaparser.ast.CompilationUnit>): Map<String, CustomEffectsSpec> {
            val specs = sortedMapOf<String, CustomEffectsSpec>()
            for (call in units.flatMap { it.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java) }) {
                if (call.nameAsString != "register" || call.arguments.size != 2 || !call.scope.isPresent) continue
                val eventType = runCatching { call.scope.get().calculateResolvedType().erasure().describe() }.getOrNull()
                if (eventType != REGISTER_EFFECTS_EVENT) continue
                val id = locationValue(call.getArgument(0)) ?: continue
                val value = call.getArgument(1)
                val creation = value as? com.github.javaparser.ast.expr.ObjectCreationExpr
                    ?: constantInitializer(value) as? com.github.javaparser.ast.expr.ObjectCreationExpr
                if (creation == null || creation.anonymousClassBody.isPresent) {
                    specs[id] = CustomEffectsSpec(id, value.toString(), Float.NaN, "NONE", "DEFAULT", false, "unknown", false, false, false,
                        "the registered value is not a proven `new C(...)`")
                    continue
                }
                val resolved = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
                    as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration
                if (resolved == null) {
                    specs[id] = CustomEffectsSpec(id, creation.typeAsString, Float.NaN, "NONE", "DEFAULT", false, "unknown", false, false, false,
                        "its effects class does not resolve to project source")
                    continue
                }
                specs[id] = inspectCustomEffects(id, creation, resolved)
            }
            return specs
        }

        private fun inspectCustomEffects(
            id: String,
            creation: com.github.javaparser.ast.expr.ObjectCreationExpr,
            resolved: com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration
        ): CustomEffectsSpec {
            val typeName = resolved.qualifiedName
            fun failSpec(reason: String) = CustomEffectsSpec(id, typeName, Float.NaN, "NONE", "DEFAULT", false, "unknown", false, false, false, reason)
            val decl = resolved.wrappedNode
            val ctor = decl.constructors.filter { it.parameters.size == creation.arguments.size }.singleOrNull()
                ?: return failSpec("no unique constructor of arity ${creation.arguments.size}")
            val superCall = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
            if (superCall == null || superCall.isThis || superCall.arguments.size != 5) {
                return failSpec("constructor does not delegate directly to 5-arg super(cloudLevel, hasGround, skyType, forceBrightLightmap, constantAmbientLight)")
            }
            fun argExpr(index: Int): com.github.javaparser.ast.expr.Expression {
                val raw = superCall.getArgument(index)
                val pIdx = (raw as? com.github.javaparser.ast.expr.NameExpr)?.let { n ->
                    ctor.parameters.indexOfFirst { it.nameAsString == n.nameAsString }
                } ?: -1
                return if (pIdx in creation.arguments.indices) creation.getArgument(pIdx) else raw
            }
            fun floatOrNan(expr: com.github.javaparser.ast.expr.Expression): Float? = when (expr) {
                is com.github.javaparser.ast.expr.EnclosedExpr -> floatOrNan(expr.inner)
                is com.github.javaparser.ast.expr.DoubleLiteralExpr -> expr.asDouble().toFloat()
                is com.github.javaparser.ast.expr.IntegerLiteralExpr -> expr.asNumber().toFloat()
                is com.github.javaparser.ast.expr.UnaryExpr -> floatOrNan(expr.expression)?.let {
                    if (expr.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.MINUS) -it else it
                }
                is com.github.javaparser.ast.expr.FieldAccessExpr ->
                    if (expr.nameAsString == "NaN" && expr.scope.toString().substringAfterLast('.') == "Float") Float.NaN else null
                else -> null
            }
            val cloudHeight = floatOrNan(argExpr(0))
                ?: return failSpec("cloudLevel argument `${argExpr(0)}` is not a literal float or Float.NaN")
            val skyTypeRaw = (argExpr(2) as? com.github.javaparser.ast.expr.FieldAccessExpr)
                ?.takeIf { it.scope.toString().substringAfterLast('.') == "SkyType" }?.nameAsString
                ?: return failSpec("skyType argument `${argExpr(2)}` is not a literal SkyType")
            val skybox = when (skyTypeRaw) {
                "NONE" -> "NONE"
                "NORMAL" -> "OVERWORLD"
                else -> return failSpec("SkyType.$skyTypeRaw custom effects are not proven")
            }
            val forceBright = (argExpr(3) as? com.github.javaparser.ast.expr.BooleanLiteralExpr)?.value
                ?: return failSpec("forceBrightLightmap argument `${argExpr(3)}` is not a boolean literal")
            if (forceBright) return failSpec("forceBrightLightmap = true has no proven 26.1.2 attribute")
            val constantAmbient = (argExpr(4) as? com.github.javaparser.ast.expr.BooleanLiteralExpr)?.value
                ?: return failSpec("constantAmbientLight argument `${argExpr(4)}` is not a boolean literal")
            val cardinalLight = if (constantAmbient) "NETHER" else "DEFAULT"

            var hasSunriseColor = true
            var fogFormula = "overworld"
            var customSkybox = false
            var customWeather = false
            var customClouds = false
            var customSunrise = false

            val chain = mutableListOf<com.github.javaparser.ast.body.ClassOrInterfaceDeclaration>()
            var cur: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = resolved
            while (cur != null) {
                val cls = cur as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration ?: break
                chain += cls.wrappedNode
                val sup = runCatching { cls.superClass.orElse(null)?.typeDeclaration?.orElse(null) }.getOrNull() ?: break
                if (sup.qualifiedName == DIMENSION_SPECIAL_EFFECTS) break
                cur = sup
            }
            val knownHooks = setOf("isFoggyAt", "getSunriseColor", "getBrightnessDependentFogColor",
                "renderSky", "renderSnowAndRain", "tickRain", "renderClouds", "adjustLightmapColors", "renderClouds")
            for (clazz in chain) {
                for (method in clazz.methods) {
                    if (method.isStatic) continue
                    when (method.nameAsString) {
                        "adjustLightmapColors" -> if (method.parameters.size == 6) {
                            return failSpec("${clazz.nameAsString} overrides adjustLightmapColors, which has no proven 26.1.2 attribute yet")
                        }
                        "getSunriseColor" -> if (method.parameters.size == 2) {
                            val ret = (method.body.orElse(null)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null)
                            if (ret is com.github.javaparser.ast.expr.NullLiteralExpr) {
                                hasSunriseColor = false
                            } else {
                                hasSunriseColor = true
                                customSunrise = true
                            }
                        }
                        "getBrightnessDependentFogColor" -> if (method.parameters.size == 2) {
                            val p0 = method.getParameter(0).nameAsString
                            val p1 = method.getParameter(1).nameAsString
                            fogFormula = analyzeFogFormula(method, p0, p1, clazz)
                                ?: return failSpec("${clazz.nameAsString}#getBrightnessDependentFogColor has an unproven formula")
                        }
                        "renderSky" -> if (method.parameters.size == 8) customSkybox = true
                        "renderSnowAndRain" -> if (method.parameters.size == 7) customWeather = true
                        "tickRain" -> if (method.parameters.size == 3) customWeather = true
                        "renderClouds" -> if (method.parameters.size == 9) customClouds = true
                        "isFoggyAt" -> Unit
                        else -> if (method.annotations.any { it.nameAsString.substringAfterLast('.') == "Override" } ||
                            method.nameAsString in setOf("getCloudHeight", "hasGround", "constantAmbientLight", "forceBrightLightmap")) {
                            return failSpec("${clazz.nameAsString}#${method.nameAsString} overrides an unproven DimensionSpecialEffects hook")
                        }
                    }
                }
            }
            return CustomEffectsSpec(id, typeName, cloudHeight, skybox, cardinalLight, hasSunriseColor, fogFormula, customSkybox, customWeather, customClouds, customSunrise = customSunrise)
        }

        private fun analyzeFogFormula(
            method: com.github.javaparser.ast.body.MethodDeclaration,
            p0: String,
            p1: String,
            owner: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration? = null
        ): String? {
            fun unwrap(e: com.github.javaparser.ast.expr.Expression): com.github.javaparser.ast.expr.Expression =
                if (e is com.github.javaparser.ast.expr.EnclosedExpr) unwrap(e.inner) else e
            val ret = (method.body.orElse(null)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null)
                ?.let(::unwrap) ?: return null
            if (ret is com.github.javaparser.ast.expr.NameExpr && ret.nameAsString == p0) return "identity"
            val call = ret as? com.github.javaparser.ast.expr.MethodCallExpr ?: return null
            if (call.nameAsString == "getBrightnessDependentFogColor" && call.arguments.size == 2 && owner != null &&
                (unwrap(call.getArgument(0)) as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString == p0 &&
                (unwrap(call.getArgument(1)) as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString == p1) {
                val fieldName = when (val s = call.scope.orElse(null)?.let(::unwrap)) {
                    is com.github.javaparser.ast.expr.NameExpr -> s.nameAsString
                    is com.github.javaparser.ast.expr.FieldAccessExpr -> s.nameAsString.takeIf { s.scope is com.github.javaparser.ast.expr.ThisExpr }
                    else -> null
                }
                if (fieldName != null &&
                    method.parameters.none { it.nameAsString == fieldName } &&
                    method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).none { it.nameAsString == fieldName }) {
                    val declarator = owner.fields.filter { it.isFinal }.flatMap { it.variables }.singleOrNull { it.nameAsString == fieldName }
                    val creation = declarator?.initializer?.orElse(null) as? com.github.javaparser.ast.expr.ObjectCreationExpr
                    if (creation != null && creation.anonymousClassBody.isEmpty) {
                        return when (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()) {
                            "$DIMENSION_SPECIAL_EFFECTS.OverworldEffects" -> "overworld"
                            "$DIMENSION_SPECIAL_EFFECTS.NetherEffects", "$DIMENSION_SPECIAL_EFFECTS.EndEffects" -> "identity"
                            else -> null
                        }
                    }
                }
            }
            if (call.nameAsString != "multiply" || call.arguments.size != 3) return null
            val scope = call.scope.orElse(null)?.let(::unwrap) as? com.github.javaparser.ast.expr.NameExpr ?: return null
            if (scope.nameAsString != p0) return null
            fun floatLit(e: com.github.javaparser.ast.expr.Expression): Float? = when (val u = unwrap(e)) {
                is com.github.javaparser.ast.expr.DoubleLiteralExpr -> u.asDouble().toFloat()
                is com.github.javaparser.ast.expr.IntegerLiteralExpr -> u.asNumber().toFloat()
                else -> null
            }
            fun linear(expr: com.github.javaparser.ast.expr.Expression, mul: Float, add: Float): Boolean {
                val bin = unwrap(expr) as? com.github.javaparser.ast.expr.BinaryExpr ?: return false
                if (bin.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS) return false
                fun isMul(e: com.github.javaparser.ast.expr.Expression): Boolean {
                    val m = unwrap(e) as? com.github.javaparser.ast.expr.BinaryExpr ?: return false
                    if (m.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.MULTIPLY) return false
                    val l = unwrap(m.left)
                    val r = unwrap(m.right)
                    return (l is com.github.javaparser.ast.expr.NameExpr && l.nameAsString == p1 && floatLit(r) == mul) ||
                        (r is com.github.javaparser.ast.expr.NameExpr && r.nameAsString == p1 && floatLit(l) == mul)
                }
                return (isMul(bin.left) && floatLit(bin.right) == add) || (isMul(bin.right) && floatLit(bin.left) == add)
            }
            if (linear(call.getArgument(0), 0.94f, 0.06f) &&
                linear(call.getArgument(1), 0.94f, 0.06f) &&
                linear(call.getArgument(2), 0.91f, 0.09f)) return "overworld"
            return null
        }

        /** The id of the generated timeline of fixed time [time] and 1.21.1 effects [effects] in [namespace]. */
        internal fun fixedTimelineId(namespace: String, time: Long, effects: String) =
            "$namespace:modporter_fixed_time/${effects.replace(':', '_').replace('/', '_')}_$time"

        /**
         * Round 12 lead decision 2: the 1.21.1 client visuals of a fixed-time type, computed with the 1.21.1 formulas at its time of
         * day `t = timeOfDay(time)` (DimensionType.java:168-172; ClientLevel#getTimeOfDay reads it) in 1.21.1 float arithmetic
         * (Mth's sine table), as constant tracks of a generated timeline. 26.1.2 applies timelines after the dimension and biome
         * layers and before the weather (EnvironmentAttributeSystem.java:62-73), where 1.21.1 multiplied the biome's colours by the
         * time factor before the rain and thunder blends, so multipliers express the 1.21.1 formula on the biome value:
         * - sun, moon and star angles: 1.21.1 rotated sun, moon (opposite side) and stars by `t * 360` degrees (LevelRenderer#renderSky);
         *   26.1.2 rotates each by its own angle (SkyRenderer.java:330-351), the moon drawn at +100 instead of -100 (vanilla day.json's
         *   moon_angle is the sun angle + 180). The sun angle also drives daylight detectors (1.21.1 Level#getSunAngle, 26.1.2
         *   DaylightDetectorBlock.java:61).
         * - star brightness `clamp(1 - (cos(2*pi*t) * 2 + 0.25))^2 * 0.5` (ClientLevel.java:838-843);
         * - sky colour multiplied by `clamp(cos(2*pi*t) * 2 + 0.5)` (ClientLevel.java:761-772), which 1.21.1 also blended into the fog
         *   (FogRenderer.java:87-92, 26.1.2 AtmosphericFogEnvironment.java:28-33);
         * - fog colour: the effects' getBrightnessDependentFogColor of that factor (overworld: x(0.94, 0.94, 0.91) + (0.06, 0.06, 0.09);
         *   nether: unchanged, DimensionSpecialEffects.java:117-120, so no track);
         * - cloud colour multiplied by (0.9, 0.9, 0.85) of the factor + (0.1, 0.1, 0.15) (ClientLevel.java:823-825; overworld only, the
         *   nether draws no clouds);
         * - sunrise colour: DimensionSpecialEffects#getSunriseColor (DimensionSpecialEffects.java:32-47, which NetherEffects keeps; it
         *   tinted the fog towards the sun, FogRenderer.java:97-111, and the overworld sky), none outside its window;
         * - lightmap sky factor `d * 0.95 + 0.05` and sky light colour `(d, d, 1)` lerped 0.35 towards white with the clear-sky
         *   darkening `d` of ClientLevel#getSkyDarken (ClientLevel.java:751-758, LightTexture.java:85-106; 26.1.2 lightmap.fsh multiplies
         *   SkyLightColor by the sky brightness and SkyFactor, and the weather layers lerp both as 1.21.1 scaled `d`, WeatherAttributes.java:17-21).
         * Colours are 26.1.2 8-bit channels (ARGB.as8BitChannel, as vanilla's own multipliers).
         */
        internal fun fixedTimeline(namespace: String, time: Long, effects: String, custom: CustomEffectsSpec? = null): FixedTimeline {
            require(effects in FIXED_VISUAL_EFFECTS || (custom != null && custom.inexactReason == null)) {
                "no 1.21.1 visual formulas are known for effects $effects"
            }
            val t = timeOfDay(time)
            val c = cos1211(t * TWO_PI)
            val light = (c * 2.0f + 0.5f).coerceIn(0.0f, 1.0f)
            val tracks = mutableListOf<FixedTrack>()
            fun float(name: String, constant: String, value: Float, formula: String) =
                FixedTrack("minecraft:$name", constant, null, null, JsonPrimitive(value), "${value}F", formula).also { tracks += it }
            fun color(name: String, constant: String, modifier: String?, modifierJava: String?, value: Int, alpha: Boolean, formula: String) =
                FixedTrack("minecraft:$name", constant, modifier, modifierJava, JsonPrimitive(if (alpha) hexArgb(value) else hexRgb(value)),
                    "0x%08X".format(value), formula).also { tracks += it }
            val angle = t * 360.0f
            float("visual/sun_angle", "SUN_ANGLE", angle, "t * 360")
            float("visual/moon_angle", "MOON_ANGLE", angle + 180.0f, "t * 360 + 180")
            float("visual/star_angle", "STAR_ANGLE", angle, "t * 360")
            val stars = (1.0f - (c * 2.0f + 0.25f)).coerceIn(0.0f, 1.0f)
            float("visual/star_brightness", "STAR_BRIGHTNESS", stars * stars * 0.5f, "ClientLevel#getStarBrightness")
            color("visual/sky_color", "SKY_COLOR", "multiply", "net.minecraft.world.attribute.modifier.ColorModifier.MULTIPLY_RGB",
                rgb(light, light, light), false, "ClientLevel#getSkyColor time factor $light")
            if (effects == OVERWORLD_EFFECTS || custom?.fogFormula == "overworld") {
                color("visual/fog_color", "FOG_COLOR", "multiply", "net.minecraft.world.attribute.modifier.ColorModifier.MULTIPLY_RGB",
                    rgb(light * 0.94f + 0.06f, light * 0.94f + 0.06f, light * 0.91f + 0.09f), false, "OverworldEffects#getBrightnessDependentFogColor")
            }
            if (effects == OVERWORLD_EFFECTS || (custom != null && !custom.cloudHeight.isNaN())) {
                color("visual/cloud_color", "CLOUD_COLOR", "multiply", "net.minecraft.world.attribute.modifier.ColorModifier.MULTIPLY_ARGB",
                    rgb(light * 0.9f + 0.1f, light * 0.9f + 0.1f, light * 0.85f + 0.15f), true, "ClientLevel#getCloudColor time factor")
            }
            if ((custom?.hasSunriseColor ?: true) && c >= -0.4f && c <= 0.4f) {
                val f3 = (c - -0.0f) / 0.4f * 0.5f + 0.5f
                var f4 = 1.0f - (1.0f - sin1211(f3 * Math.PI.toFloat())) * 0.99f
                f4 *= f4
                color("visual/sunrise_sunset_color", "SUNRISE_SUNSET_COLOR", null, null,
                    argb(f4, f3 * 0.3f + 0.7f, f3 * f3 * 0.7f + 0.2f, f3 * f3 * 0.0f + 0.2f), true, "DimensionSpecialEffects#getSunriseColor")
            }
            var darken = (1.0f - (c * 2.0f + 0.2f)).coerceIn(0.0f, 1.0f)
            darken = 1.0f - darken
            val sky = darken * 0.8f + 0.2f
            float("visual/sky_light_factor", "SKY_LIGHT_FACTOR", sky * 0.95f + 0.05f, "LightTexture sky factor of ClientLevel#getSkyDarken $sky")
            val tint = sky + (1.0f - sky) * 0.35f
            color("visual/sky_light_color", "SKY_LIGHT_COLOR", null, null, rgb(tint, tint, 1.0f), false, "LightTexture sky colour of ClientLevel#getSkyDarken $sky")
            return FixedTimeline(fixedTimelineId(namespace, time, effects), time, effects, tracks)
        }

        /**
         * `LegacyFixedTimelines` in [pkg]: a `RegistrySetBuilder` bootstrap registering [timelines] for data generators, whose
         * migrated `new DimensionType(...)` reference them through the bootstrap context's timeline lookup.
         */
        internal fun timelineBootstrap(pkg: String, timelines: Collection<FixedTimeline>): String = """
            |// SPDX-License-Identifier: Apache-2.0
            |package $pkg;
            |
            |import net.minecraft.core.Holder;
            |import net.minecraft.core.registries.Registries;
            |import net.minecraft.data.worldgen.BootstrapContext;
            |import net.minecraft.resources.Identifier;
            |import net.minecraft.resources.ResourceKey;
            |import net.minecraft.world.attribute.EnvironmentAttributes;
            |import net.minecraft.world.clock.WorldClock;
            |import net.minecraft.world.clock.WorldClocks;
            |import net.minecraft.world.timeline.Timeline;
            |
            |/**
            | * The constant timelines of this mod's fixed-time dimension types: the 1.21.1 client visuals at each fixed time of day,
            | * computed with the 1.21.1 formulas by the port (round 12 lead decision 2). Timelines apply after the dimension and biome
            | * layers (EnvironmentAttributeSystem#addDefaultLayers), as 1.21.1 applied the time of day to the biome's colours.
            | */
            |public final class LegacyFixedTimelines {
            |    private LegacyFixedTimelines() {
            |    }
            |
            |    public static void bootstrap(BootstrapContext<Timeline> context) {
            |        Holder<WorldClock> clock = context.lookup(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
            |${timelines.sortedBy { it.id }.joinToString("\n") { it.register("context", "clock") }}
            |    }
            |}
            |""".trimMargin()

        /** 1.21.1 DimensionType#timeOfDay (DimensionType.java:168-172) of a fixed time. */
        internal fun timeOfDay(time: Long): Float {
            val scaled = time / 24000.0 - 0.25
            val d0 = scaled - Math.floor(scaled)
            val d1 = 0.5 - Math.cos(d0 * Math.PI) / 2.0
            return (d0 * 2.0 + d1).toFloat() / 3.0f
        }

        /** 1.21.1 Level#updateSkyBrightness (Level.java:816-821) at [time] with rain level [rain] and thunder level [thunder] (Level.java:988). */
        private fun skyDarken1211(time: Long, rain: Float, thunder: Float): Int {
            val d0 = 1.0 - (rain * 5.0f).toDouble() / 16.0
            val d1 = 1.0 - (thunder * rain * 5.0f).toDouble() / 16.0
            val d2 = 0.5 + 2.0 * cos1211(timeOfDay(time) * (Math.PI * 2).toFloat()).toDouble().coerceIn(-0.25, 0.25)
            return ((1.0 - d2 * d0 * d1) * 11.0).toInt()
        }

        /**
         * 26.1.2 Level#updateSkyBrightness (Level.java:715) over a constant `gameplay/sky_light_level` [level] with the weather layers
         * (WeatherAttributes.java:17, :28, :45-60: the rain lerp by rain minus thunder level, then the thunder lerp).
         */
        private fun skyDarken2612(level: Float, rain: Float, thunder: Float): Int {
            fun lerp(alpha: Float, from: Float, to: Float) = from + alpha * (to - from)
            val thunderLevel = thunder * rain
            var value = level
            if (rain - thunderLevel > 0.0f) value = lerp(rain - thunderLevel, value, lerp(0.3125f, value, 4.0f))
            if (thunderLevel > 0.0f) value = lerp(thunderLevel, value, lerp(0.52734375f, value, 4.0f))
            return (15.0f - value).toInt()
        }

        /**
         * The constant `gameplay/sky_light_level` that gives a fixed-time type its 1.21.1 sky darkening: 1.21.1 darkened by
         * `(1 - d2 * rain * thunder) * 11` with the time of day's `d2` (Level.java:816-821), 26.1.2 by `15 - level` after the weather
         * layers lerp the level towards 4 (Level.java:715), so `4 + 11 * d2` is the 1.21.1 darkening at clear sky, full rain and full
         * thunder. Null with the reason when the two disagree at any of those, or when a 1.21.1 time-of-day window the 26.1.2
         * default attributes do not reproduce applies: cat morning gifts at 0.77..0.8 (Cat.java:541-542) and turtle eggs hatching
         * at 0.65..0.69 (TurtleEggBlock.java:133-135).
         */
        internal fun fixedSkyLightLevel(time: Long): Pair<Float?, String?> {
            val day = timeOfDay(time)
            if (day > 0.77 && day < 0.8) return null to "its 1.21.1 time of day $day gives cat morning gifts (Cat.java:541-542), which the 26.1.2 " +
                "default gameplay/cat_waking_up_gift_chance 0.0 does not"
            if (day < 0.69 && day > 0.65) return null to "its 1.21.1 time of day $day hatches turtle eggs every random tick (TurtleEggBlock.java:133-135), " +
                "which the 26.1.2 default gameplay/turtle_egg_hatch_chance 0.002 does not"
            val d2 = 0.5 + 2.0 * cos1211(day * (Math.PI * 2).toFloat()).toDouble().coerceIn(-0.25, 0.25)
            val level = (4.0 + 11.0 * d2).toFloat()
            for ((rain, thunder) in listOf(0.0f to 0.0f, 1.0f to 0.0f, 1.0f to 1.0f)) {
                val expected = skyDarken1211(time, rain, thunder)
                val actual = skyDarken2612(level, rain, thunder)
                if (expected != actual) return null to "gameplay/sky_light_level $level darkens the sky by $actual instead of the 1.21.1 $expected at rain " +
                    "$rain, thunder $thunder"
            }
            return level to null
        }

        /**
         * 1.21.1 `new DimensionType(...)` (data generator bootstrap code) builds what the JSON describes, so it has the same per-field
         * contract ([migrate]). A site whose every field has an exact form becomes the 26.1.2 constructor (DimensionType.java:61-78)
         * as vanilla DimensionTypes.java:31-63 builds the overworld: `has_fixed_time` false, no dragon fight, the copied arguments
         * in their 1.21.1 order (the dropped ones are literals), the overworld skybox and cardinal light, the same attributes as the
         * migrated JSON, and the overworld timelines and clock from the lookups of the BootstrapContext parameter of the enclosing
         * method or lambda (vanilla DimensionTypes.java:29-30, :61-62). A natural type must be registered under a literal key that
         * [natural] proves covered by the project's generated clock and compass mixins. Anything else fails closed with its reasons.
         */
        internal fun constructors(unit: com.github.javaparser.ast.CompilationUnit, actions: MutableList<Pair<com.github.javaparser.ast.Node, () -> Unit>>,
                                  levelData: () -> String?, natural: (String?) -> String?,
                                  note: (com.github.javaparser.ast.Node, String) -> Unit = { _, _ -> },
                                  customEffects: Map<String, CustomEffectsSpec> = emptyMap(),
                                  legacyClocks: Map<String, Neo2612LegacyClock.Clock> = emptyMap(),
                                  timelines: (FixedTimeline) -> String? = { NO_TIMELINE_BOOTSTRAP }) {
            for (creation in unit.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)) {
                if (creation.type.nameAsString != "DimensionType" || creation.arguments.size != PARAMETERS.size + 1) continue
                if (runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull() != DIMENSION_TYPE) continue
                fun fail(reason: String?): Nothing = throw IllegalArgumentException("1.21.1 `new DimensionType(...)` (DimensionType.java:78-96): $reason: " +
                    creation.toString().replace(Regex("\\s+"), " "))
                val legacy = try { legacy(creation) } catch (failure: IllegalArgumentException) { fail(failure.message) }
                val isNatural = (legacy["natural"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true
                val site = site(creation)
                val context = site.context
                val registered = site.registered
                // Without a bootstrap context the site fails below on the context alone; the timeline's namespace is then not the reason.
                val namespace = registered?.substringBefore(':') ?: "datagen".takeIf { context == null }
                val plan = try {
                    plan(registered ?: "datagen:site", legacy, { if (isNatural) natural(registered) else null }, levelData, namespace, customEffects, legacyClocks)
                } catch (failure: IllegalArgumentException) { fail(failure.message) }
                if (context == null) fail("the 26.1.2 constructor takes the timelines and default clock from the bootstrap context's lookups " +
                    "(vanilla DimensionTypes.java:29-30), and no enclosing method or lambda has a BootstrapContext parameter")
                plan.timeline?.let { timeline -> timelines(timeline)?.let { fail("its generated timeline ${timeline.id} (round 12 lead decision 2) $it") } }
                val factory = site.factory
                note(creation, "builds the 26.1.2 DimensionType (DimensionType.java:61-78) with the timelines and default clock of the bootstrap " +
                    "context `${factory?.context ?: context}` (vanilla DimensionTypes.java:29-30, :61-62)" + (factory?.let { ", which its factory method " +
                    "`${it.method.nameAsString}` receives as the new parameter `$context` from its only call `${it.register}`" } ?: "") + "; ${plan.note}")
                actions += creation to { rewrite(creation, plan, context) }
                if (factory != null) actions += factory.method to {
                    factory.method.addParameter(com.github.javaparser.StaticJavaParser.parseType("net.minecraft.data.worldgen.BootstrapContext<?>"), context)
                    factory.call.addArgument(com.github.javaparser.ast.expr.NameExpr(factory.context))
                }
            }
        }

        /** The bootstrap context name the migrated constructor reads, the key's proven id, and the factory method form (see [factorySite]). */
        private class Site(val context: String?, val registered: String?, val factory: FactorySite?)

        private fun site(creation: com.github.javaparser.ast.expr.ObjectCreationExpr): Site {
            bootstrapContext(creation)?.let { return Site(it, registeredId(creation, it), null) }
            val factory = factorySite(creation) ?: return Site(null, null, null)
            return Site(FACTORY_CONTEXT, keyId(factory.register.getArgument(0)), factory)
        }

        /** The parameter a factory method gains for the bootstrap context of its only caller. */
        private const val FACTORY_CONTEXT = "modporterBootstrapContext"

        /** A private factory method returning the creation, called once as the value of `<context>.register(key, method(...))`. */
        private class FactorySite(val method: com.github.javaparser.ast.body.MethodDeclaration, val call: com.github.javaparser.ast.expr.MethodCallExpr,
                                  val register: com.github.javaparser.ast.expr.MethodCallExpr, val context: String)

        /**
         * Twilight Forest's form (`context.register(TWILIGHT_DIM_TYPE, twilightDimType())` with `private static DimensionType
         * twilightDimType() { return new DimensionType(...); }`): the creation is the single `return` of a private method of a name no
         * other method of the unit has, never named by a method reference, called exactly once, and that call is the value of
         * `register(key, value)` on the BootstrapContext parameter of its enclosing method or lambda. The method then takes that
         * context as a new last parameter ([FACTORY_CONTEXT], unused by the method so far) and the call passes it.
         */
        private fun factorySite(creation: com.github.javaparser.ast.expr.ObjectCreationExpr): FactorySite? {
            val returned = creation.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ReturnStmt ?: return null
            val body = returned.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: return null
            val method = body.parentNode.orElse(null) as? com.github.javaparser.ast.body.MethodDeclaration ?: return null
            if (!method.isPrivate || body.statements.size != 1) return null
            val unit = method.findCompilationUnit().orElse(null) ?: return null
            if (unit.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).count { it.nameAsString == method.nameAsString } != 1) return null
            if (unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString }) return null
            if (method.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier == FACTORY_CONTEXT }) return null
            val call = unit.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).filter { it.nameAsString == method.nameAsString }.singleOrNull()
                ?: return null
            if (call.arguments.size != method.parameters.size) return null
            val register = call.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodCallExpr ?: return null
            if (register.nameAsString != "register" || register.arguments.size != 2 || register.getArgument(1) !== call) return null
            val context = bootstrapContext(register) ?: return null
            if ((register.scope.orElse(null) as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString != context) return null
            return FactorySite(method, call, register, context)
        }

        private const val NO_TIMELINE_BOOTSTRAP = "is registered by no data generator RegistrySetBuilder of the project"

        /**
         * The generated timelines the project's data generator `new DimensionType(...)` sites in [unit] reference: the fixed-time sites
         * with effects [fixedTimeline] covers, registered under a proven key (whose namespace names the timeline). Sites that do not
         * migrate fail in [constructors].
         */
        internal fun datagenTimelines(unit: com.github.javaparser.ast.CompilationUnit,
                                      customEffects: Map<String, CustomEffectsSpec> = emptyMap()): List<FixedTimeline> =
            unit.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).mapNotNull { creation ->
                if (creation.type.nameAsString != "DimensionType" || creation.arguments.size != PARAMETERS.size + 1) return@mapNotNull null
                if (runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull() != DIMENSION_TYPE) return@mapNotNull null
                val legacy = runCatching { legacy(creation) }.getOrNull() ?: return@mapNotNull null
                val fixed = (legacy["fixed_time"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return@mapNotNull null
                val effects = (legacy["effects"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { if (':' in it) it else "minecraft:$it" }
                    ?: OVERWORLD_EFFECTS
                val custom = customEffects[effects]
                if (effects !in FIXED_VISUAL_EFFECTS && (custom == null || custom.inexactReason != null)) return@mapNotNull null
                val registered = site(creation).registered ?: return@mapNotNull null
                fixedTimeline(registered.substringBefore(':'), fixed, effects, custom)
            }

        /**
         * `RegistrySetBuilder#add(Registries.DIMENSION_TYPE, bootstrap)` calls in [unit] (1.21.1 RegistrySetBuilder.java:66-73): the data
         * generator registry sets that build the project's dimension types, which must also build their generated timelines.
         */
        internal fun dimensionTypeRegistrySets(unit: com.github.javaparser.ast.CompilationUnit): List<com.github.javaparser.ast.expr.MethodCallExpr> =
            unit.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).filter { call ->
                if (call.nameAsString != "add" || call.arguments.size != 2 || !call.scope.isPresent) return@filter false
                val registry = call.getArgument(0)
                val field = runCatching { ((registry as com.github.javaparser.resolution.Resolvable<*>).resolve()
                    as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration).asField() }.getOrNull()
                val dimensionTypes = if (field != null) field.name == "DIMENSION_TYPE" && field.declaringType().qualifiedName == "net.minecraft.core.registries.Registries"
                    else registry is com.github.javaparser.ast.expr.FieldAccessExpr && registry.nameAsString == "DIMENSION_TYPE" &&
                        namesType(registry.scope, "net.minecraft.core.registries.Registries")
                dimensionTypes && runCatching { call.scope.get().calculateResolvedType().erasure().describe() }.getOrNull() == "net.minecraft.core.RegistrySetBuilder"
            }

        /** Adds `.add(Registries.TIMELINE, <bootstrap>)` before the dimension types of the registry set [call] (any registry order binds, RegistrySetBuilder#build). */
        internal fun addTimelines(call: com.github.javaparser.ast.expr.MethodCallExpr, bootstrap: String) {
            addRegistryEntries(call, "net.minecraft.core.registries.Registries.TIMELINE", "$bootstrap::bootstrap")
        }

        internal fun addRegistryEntries(call: com.github.javaparser.ast.expr.MethodCallExpr, registry: String, bootstrapExpr: String) {
            val scope = call.scope.get()
            call.setScope(com.github.javaparser.ast.expr.MethodCallExpr(scope.clone(), "add", com.github.javaparser.ast.NodeList(
                com.github.javaparser.StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(registry),
                com.github.javaparser.StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(bootstrapExpr))))
        }

        /** The 26.1.2 constructor arguments in place of the 1.21.1 ones (see [constructors]). */
        private fun rewrite(creation: com.github.javaparser.ast.expr.ObjectCreationExpr, plan: Plan, context: String) {
            fun parse(text: String) = com.github.javaparser.StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(text)
            val old = creation.arguments.toList()
            val monsters = old.last() as com.github.javaparser.ast.expr.ObjectCreationExpr
            monsters.setArguments(com.github.javaparser.ast.NodeList(monsters.getArgument(2), monsters.getArgument(3)))
            val attributes = "net.minecraft.world.attribute.EnvironmentAttributeMap.builder()" +
                plan.attributes.joinToString("") {
                    val constantRef = if ('.' in it.constant) it.constant else "net.minecraft.world.attribute.EnvironmentAttributes.${it.constant}"
                    ".set($constantRef, ${it.java})"
                } + ".build()"
            val timelines = "$context.lookup(net.minecraft.core.registries.Registries.TIMELINE)"
            val timelinesExpr = when {
                plan.legacyClock != null -> "net.minecraft.core.HolderSet.direct(" + plan.legacyClock.timelines().joinToString(", ") {
                    "$timelines.getOrThrow(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.TIMELINE, " +
                        "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"${it.substringBefore(':')}\", \"${it.substringAfter(':')}\")))"
                } + ")"
                plan.fixed -> "net.minecraft.core.HolderSet.direct(" + (FIXED_TIMELINES.map {
                    "$timelines.getOrThrow(net.minecraft.world.timeline.Timelines.${it.second})"
                } + listOfNotNull(plan.timeline?.let {
                    "$timelines.getOrThrow(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.TIMELINE, " +
                        "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"${it.id.substringBefore(':')}\", \"${it.id.substringAfter(':')}\")))"
                })).joinToString(", ") + ")"
                else -> "$timelines.getOrThrow(net.minecraft.tags.TimelineTags.IN_OVERWORLD)"
            }
            val clockExpr = if (plan.legacyClock != null) {
                "java.util.Optional.of($context.lookup(net.minecraft.core.registries.Registries.WORLD_CLOCK)" +
                    ".getOrThrow(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.WORLD_CLOCK, " +
                    "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"${plan.legacyClock.id.substringBefore(':')}\", \"${plan.legacyClock.id.substringAfter(':')}\"))))"
            } else {
                "java.util.Optional.of($context.lookup(net.minecraft.core.registries.Registries.WORLD_CLOCK)" +
                    ".getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD))"
            }
            creation.setArguments(com.github.javaparser.ast.NodeList(
                com.github.javaparser.ast.expr.BooleanLiteralExpr(plan.fixed), old[1], old[2], com.github.javaparser.ast.expr.BooleanLiteralExpr(false),
                old[5], old[8], old[9], old[10], old[11], old[13], monsters,
                parse("net.minecraft.world.level.dimension.DimensionType.Skybox.${plan.skybox}"),
                parse("net.minecraft.world.level.CardinalLighting.Type.${plan.cardinalLight}"),
                parse(attributes),
                parse(timelinesExpr),
                parse(clockExpr)))
        }

        private const val BOOTSTRAP_CONTEXT = "net.minecraft.data.worldgen.BootstrapContext"

        /**
         * The name of the BootstrapContext parameter of the nearest enclosing method, constructor or lambda (no local can shadow
         * it there): a declared parameter of that type, or the single parameter of a lambda passed as the bootstrap of
         * `RegistrySetBuilder#add` (1.21.1 RegistrySetBuilder.java:66-73; RegistryBootstrap#run(BootstrapContext<T>), :375-377).
         */
        private fun bootstrapContext(node: com.github.javaparser.ast.Node): String? {
            var current = node.parentNode.orElse(null)
            while (current != null) {
                when (current) {
                    is com.github.javaparser.ast.expr.LambdaExpr -> {
                        val lambda = current
                        lambda.parameters.filter { typed(it) }.singleOrNull()?.let { return it.nameAsString }
                        val call = lambda.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodCallExpr ?: return null
                        val builder = call.nameAsString == "add" && call.arguments.size in 2..3 && call.arguments.last() === lambda &&
                            lambda.parameters.size == 1 && lambda.parameters[0].type is com.github.javaparser.ast.type.UnknownType &&
                            call.scope.map { scope -> runCatching { scope.calculateResolvedType().erasure().describe() }.getOrNull() }.orElse(null) ==
                            "net.minecraft.core.RegistrySetBuilder"
                        return if (builder) lambda.parameters[0].nameAsString else null
                    }
                    is com.github.javaparser.ast.body.CallableDeclaration<*> -> return current.parameters.filter { typed(it) }.singleOrNull()?.nameAsString
                    is com.github.javaparser.ast.body.TypeDeclaration<*>, is com.github.javaparser.ast.body.FieldDeclaration -> return null
                }
                current = current.parentNode.orElse(null)
            }
            return null
        }

        private fun typed(parameter: com.github.javaparser.ast.body.Parameter): Boolean =
            parameter.type !is com.github.javaparser.ast.type.UnknownType && !parameter.type.isVarType &&
                runCatching { parameter.type.resolve().erasure().describe() }.getOrNull() == BOOTSTRAP_CONTEXT

        /**
         * The id a datagen dimension type is registered under: the creation is the value of `<context>.register(key, value)` on the
         * BootstrapContext parameter [context] (BootstrapContext#register(ResourceKey<T>, T), the only two-argument register) and the
         * key is `ResourceKey.create(Registries.DIMENSION_TYPE, <ResourceLocation of literals>)`, inline or held by a final field or
         * a local that is never reassigned.
         */
        private fun registeredId(creation: com.github.javaparser.ast.expr.ObjectCreationExpr, context: String): String? {
            val register = creation.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodCallExpr ?: return null
            if (register.nameAsString != "register" || register.arguments.size != 2 || register.getArgument(1) !== creation) return null
            if ((register.scope.orElse(null) as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString != context) return null
            return keyId(register.getArgument(0))
        }

        /**
         * Whether [scope] names the type [qualified]: by symbol resolution, or written fully qualified, or by its simple name under a
         * single-type import of it in a unit that declares no type of that name.
         */
        private fun namesType(scope: com.github.javaparser.ast.expr.Expression?, qualified: String): Boolean {
            if (scope == null) return false
            val text = scope.toString()
            if (text == qualified) return true
            if (text != qualified.substringAfterLast('.')) return false
            val unit = scope.findCompilationUnit().orElse(null) ?: return false
            if (unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { it.nameAsString == text }) return false
            return unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == qualified }
        }

        private fun owner(call: com.github.javaparser.ast.expr.MethodCallExpr, qualified: String): Boolean =
            runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == qualified || namesType(call.scope.orElse(null), qualified)

        /**
         * The local variable or field [name] refers to: by symbol resolution, or else the declarator of that name in the nearest
         * enclosing block that declares it before [use] (a local cannot be shadowed by an inner local or lambda parameter).
         */
        private fun declarator(name: com.github.javaparser.ast.expr.NameExpr, use: com.github.javaparser.ast.Node): com.github.javaparser.ast.body.VariableDeclarator? {
            val resolved = runCatching { name.resolve() }.getOrNull()
            // A field resolves to its FieldDeclaration (toAst), whose declarator of this name is the one the name refers to.
            (resolved as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration)?.let { return it.variableDeclarator }
            (runCatching { resolved?.toAst()?.orElse(null) }.getOrNull() as? com.github.javaparser.ast.body.VariableDeclarator)?.let { return it }
            var current: com.github.javaparser.ast.Node? = use.parentNode.orElse(null)
            var child: com.github.javaparser.ast.Node = use
            while (current != null) {
                if (current is com.github.javaparser.ast.body.TypeDeclaration<*>) return null
                if (current is com.github.javaparser.ast.expr.ObjectCreationExpr && current.anonymousClassBody.isPresent) return null
                if (current is com.github.javaparser.ast.stmt.BlockStmt) {
                    val before = current.statements.takeWhile { it !== child }
                    before.mapNotNull { (it as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr }
                        .flatMap { it.variables }.lastOrNull { it.nameAsString == name.nameAsString }?.let { return it }
                }
                child = current
                current = current.parentNode.orElse(null)
            }
            return null
        }

        private fun keyId(expression: com.github.javaparser.ast.expr.Expression): String? {
            if (expression is com.github.javaparser.ast.expr.NameExpr) {
                val declarator = declarator(expression, expression) ?: return null
                val field = declarator.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration
                if (field != null && !field.isFinal) return null
                if (field == null) {
                    val scope: com.github.javaparser.ast.Node = declarator.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                        ?: declarator.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null) ?: return null
                    val name = declarator.nameAsString
                    val reassigned = scope.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString == name } ||
                        scope.findAll(com.github.javaparser.ast.expr.UnaryExpr::class.java).any { (it.expression as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString == name }
                    if (reassigned) return null
                }
                return keyId(declarator.initializer.orElse(null) ?: return null)
            }
            val create = expression as? com.github.javaparser.ast.expr.MethodCallExpr ?: return null
            if (create.nameAsString != "create" || create.arguments.size != 2) return null
            if (!owner(create, "net.minecraft.resources.ResourceKey")) return null
            val registry = create.getArgument(0) as? com.github.javaparser.ast.expr.FieldAccessExpr ?: return null
            val field = runCatching { (registry.resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration).asField() }.getOrNull()
            val registries = if (field != null) field.name == "DIMENSION_TYPE" && field.declaringType().qualifiedName == "net.minecraft.core.registries.Registries"
                else registry.nameAsString == "DIMENSION_TYPE" && namesType(registry.scope, "net.minecraft.core.registries.Registries")
            if (!registries) return null
            return locationValue(create.getArgument(1))
        }

        private const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"

        /**
         * The id a 1.21.1 ResourceLocation expression always denotes, or null: `ResourceLocation.fromNamespaceAndPath`,
         * `withDefaultNamespace` or `parse` of proven strings ([stringValue]), a static final field initialized with one, or a call
         * of a project static method whose body is one `return` of such an expression over its parameters (as Twilight Forest's
         * `TwilightForestMod.prefix(name)`), evaluated with the call's proven arguments. 1.21.1 `parse` and `fromNamespaceAndPath`
         * threw on invalid ids, which [validId] reproduces by giving no value.
         */
        internal fun locationValue(expression: com.github.javaparser.ast.expr.Expression, frame: Map<String, String> = emptyMap(), depth: Int = 0): String? {
            if (depth > 8) return null
            return when (expression) {
                is com.github.javaparser.ast.expr.EnclosedExpr -> locationValue(expression.inner, frame, depth + 1)
                is com.github.javaparser.ast.expr.NameExpr, is com.github.javaparser.ast.expr.FieldAccessExpr ->
                    if (expression is com.github.javaparser.ast.expr.NameExpr && expression.nameAsString in frame) null
                    else constantInitializer(expression)?.let { locationValue(it, emptyMap(), depth + 1) }
                is com.github.javaparser.ast.expr.MethodCallExpr -> {
                    val factory = expression.nameAsString in setOf("fromNamespaceAndPath", "withDefaultNamespace", "parse") &&
                        owner(expression, RESOURCE_LOCATION)
                    // 1.21.1 ResourceKey#location() of a constant key `ResourceKey.create(registry, location)`.
                    val keyLocation = expression.nameAsString == "location" && expression.arguments.isEmpty() && expression.scope.isPresent
                    if (keyLocation) {
                        val create = constantInitializer(expression.scope.get()) as? com.github.javaparser.ast.expr.MethodCallExpr ?: return null
                        if (create.nameAsString != "create" || create.arguments.size != 2 || !owner(create, "net.minecraft.resources.ResourceKey")) return null
                        return locationValue(create.getArgument(1), emptyMap(), depth + 1)
                    }
                    if (factory) {
                        val values = expression.arguments.map { stringValue(it, frame, depth + 1) ?: return null }
                        val id = when {
                            expression.nameAsString == "fromNamespaceAndPath" && values.size == 2 -> "${values[0]}:${values[1]}"
                            expression.nameAsString == "withDefaultNamespace" && values.size == 1 -> "minecraft:${values[0]}"
                            expression.nameAsString == "parse" && values.size == 1 -> values[0].let { if (':' in it) it else "minecraft:$it" }
                            else -> return null
                        }
                        id.takeIf { validId(it) }
                    } else projectReturn(expression, frame, depth)?.let { (returned, locals) -> locationValue(returned, locals, depth + 1) }
                }
                else -> null
            }
        }

        /** 1.21.1 ResourceLocation's namespace and path character sets (ResourceLocation.java:243-257). */
        private fun validId(id: String) = Regex("[a-z0-9_.-]+:[a-z0-9_./-]+").matches(id)

        /**
         * A string value of [expression] proven from literals: a string literal, a parameter of [frame], a static final String field
         * with an initializer, `+` of such strings, `toLowerCase(Locale.ROOT)`/`toUpperCase(Locale.ROOT)` of one (the default
         * locale's case mapping is not proven), or a project static method of one `return` over its parameters.
         */
        private fun stringValue(expression: com.github.javaparser.ast.expr.Expression, frame: Map<String, String>, depth: Int): String? {
            if (depth > 8) return null
            return when (expression) {
                is com.github.javaparser.ast.expr.StringLiteralExpr -> expression.asString()
                is com.github.javaparser.ast.expr.EnclosedExpr -> stringValue(expression.inner, frame, depth + 1)
                is com.github.javaparser.ast.expr.BinaryExpr -> if (expression.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS) null
                    else stringValue(expression.left, frame, depth + 1)?.let { left -> stringValue(expression.right, frame, depth + 1)?.let { left + it } }
                is com.github.javaparser.ast.expr.NameExpr -> frame[expression.nameAsString]
                    ?: constantInitializer(expression)?.let { stringValue(it, emptyMap(), depth + 1) }
                is com.github.javaparser.ast.expr.FieldAccessExpr -> constantInitializer(expression)?.let { stringValue(it, emptyMap(), depth + 1) }
                is com.github.javaparser.ast.expr.MethodCallExpr -> {
                    val case = expression.nameAsString in setOf("toLowerCase", "toUpperCase") && expression.arguments.size == 1 &&
                        rootLocale(expression.getArgument(0)) && expression.scope.isPresent &&
                        runCatching { expression.resolve().declaringType().qualifiedName }.getOrNull().let { it == null || it == "java.lang.String" }
                    if (case) stringValue(expression.scope.get(), frame, depth + 1)?.let {
                        if (expression.nameAsString == "toLowerCase") it.lowercase(java.util.Locale.ROOT) else it.uppercase(java.util.Locale.ROOT)
                    } else projectReturn(expression, frame, depth)?.let { (returned, locals) -> stringValue(returned, locals, depth + 1) }
                }
                else -> null
            }
        }

        private fun rootLocale(expression: com.github.javaparser.ast.expr.Expression): Boolean {
            val resolved = runCatching { (expression as? com.github.javaparser.resolution.Resolvable<*>)?.resolve() as? com.github.javaparser.resolution.declarations.ResolvedValueDeclaration }.getOrNull()
            val field = runCatching { resolved?.asField() }.getOrNull()
            if (field != null) return field.name == "ROOT" && field.declaringType().qualifiedName == "java.util.Locale"
            return expression.toString() == "java.util.Locale.ROOT" || (expression.toString() == "Locale.ROOT" &&
                expression.findCompilationUnit().map { unit -> unit.imports.any { !it.isStatic && it.nameAsString == "java.util.Locale" } }.orElse(false))
        }

        /** The initializer of the static final field [expression] names, resolved to its project source declaration. */
        internal fun constantInitializer(expression: com.github.javaparser.ast.expr.Expression): com.github.javaparser.ast.expr.Expression? {
            val declaration = runCatching { (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() }.getOrNull()
                as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration ?: return null
            val field = declaration.wrappedNode
            val constant = (field.isStatic && field.isFinal) || field.parentNode.map {
                it is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration && it.isInterface }.orElse(false)
            if (!constant) return null
            return declaration.variableDeclarator.initializer.orElse(null)
        }

        /**
         * The returned expression of the project static method [call] invokes, and its parameters bound to the call's proven
         * string arguments, when the method's body is a single `return`.
         */
        private fun projectReturn(call: com.github.javaparser.ast.expr.MethodCallExpr, frame: Map<String, String>, depth: Int):
            Pair<com.github.javaparser.ast.expr.Expression, Map<String, String>>? {
            val method = runCatching { call.resolve() }.getOrNull()
                as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration ?: return null
            val declaration = method.wrappedNode
            if (!declaration.isStatic || declaration.parameters.size != call.arguments.size || declaration.parameters.any { it.isVarArgs }) return null
            val returned = (declaration.body.orElse(null)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null) ?: return null
            val locals = declaration.parameters.zip(call.arguments).associate { (parameter, argument) ->
                parameter.nameAsString to (stringValue(argument, frame, depth + 1) ?: return null)
            }
            return returned to locals
        }

        /** The JSON a 1.21.1 constructor call describes; arguments without a literal value keep their source text, which fails every check. */
        private fun legacy(creation: com.github.javaparser.ast.expr.ObjectCreationExpr): JsonObject {
            fun text(expression: com.github.javaparser.ast.expr.Expression) = JsonPrimitive(expression.toString())
            fun literal(expression: com.github.javaparser.ast.expr.Expression): JsonElement = when (expression) {
                is com.github.javaparser.ast.expr.BooleanLiteralExpr -> JsonPrimitive(expression.value)
                is com.github.javaparser.ast.expr.IntegerLiteralExpr -> JsonPrimitive(expression.asNumber())
                is com.github.javaparser.ast.expr.LongLiteralExpr -> JsonPrimitive(expression.asNumber())
                is com.github.javaparser.ast.expr.DoubleLiteralExpr -> JsonPrimitive(expression.asDouble())
                else -> text(expression)
            }
            val values = linkedMapOf<String, JsonElement>()
            for ((name, argument) in PARAMETERS.zip(creation.arguments)) {
                values[name] = when (name) {
                    "fixed_time" -> {
                        val call = argument as? com.github.javaparser.ast.expr.MethodCallExpr
                        if (call?.nameAsString == "empty" && call.arguments.isEmpty()) continue
                        if (call?.nameAsString == "of" && call.arguments.size == 1) literal(call.getArgument(0)) else text(argument)
                    }
                    "effects" -> when {
                        argument is com.github.javaparser.ast.expr.FieldAccessExpr && argument.nameAsString in EFFECTS_FIELDS ->
                            JsonPrimitive(EFFECTS_FIELDS.getValue(argument.nameAsString))
                        else -> locationValue(argument)?.let { JsonPrimitive(it) } ?: text(argument)
                    }
                    else -> literal(argument)
                }
            }
            val monsters = creation.arguments.last() as? com.github.javaparser.ast.expr.ObjectCreationExpr
            if (monsters != null && monsters.type.nameAsString == "MonsterSettings" && monsters.arguments.size == 4) {
                values["piglin_safe"] = literal(monsters.getArgument(0)); values["has_raids"] = literal(monsters.getArgument(1))
                values["monster_spawn_light_level"] = text(monsters.getArgument(2)); values["monster_spawn_block_light_limit"] = literal(monsters.getArgument(3))
            } else {
                throw IllegalArgumentException("monster settings without a literal `new DimensionType.MonsterSettings(...)`: ${creation.arguments.last()}")
            }
            return JsonObject(values)
        }

        private fun files(root: Path): List<Path> {
            val data = root.resolve("data")
            if (!data.isDirectory()) return emptyList()
            return Files.list(data).use { spaces -> spaces.filter { it.isDirectory() }.sorted().toList() }.flatMap { space ->
                val types = space.resolve("dimension_type")
                if (!types.isDirectory()) emptyList()
                else Files.walk(types).use { walk -> walk.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }
            }
        }

        /** One 26.1.2 environment attribute of a migrated type: its JSON id and value, and its EnvironmentAttributes constant and Java value. */
        internal class Attribute(val name: String, val json: JsonElement, val constant: String, val java: String)

        /** A migrated type: its 26.1.2 JSON, report note and attributes (sorted by id, as the JSON). */
        internal class Plan(val json: JsonObject, val note: String, val attributes: List<Attribute>, val fixed: Boolean = false,
                            val skybox: String = "OVERWORLD", val cardinalLight: String = "DEFAULT", val timeline: FixedTimeline? = null,
                            val legacyClock: Neo2612LegacyClock.Clock? = null)

        private const val NATURAL_UNPROVEN = "no generated clock and compass mixins are known to cover it"

        /**
         * The 26.1.2 form of the 1.21.1 dimension type [id] and its report note. [natural] answers, for a `natural: true` type,
         * whether the project's generated clock and compass mixins cover it (null: they do); [levelData] answers whether a project
         * level can hold a day time of its own (null: none can). Throws [IllegalArgumentException] naming every field without an
         * exact form.
         */
        fun migrate(id: String, legacy: JsonObject, natural: () -> String? = { NATURAL_UNPROVEN }, levelData: () -> String?): Pair<JsonObject, String> =
            plan(id, legacy, natural, levelData).let { it.json to it.note }

        internal fun plan(id: String, legacy: JsonObject, natural: () -> String?, levelData: () -> String?,
                          timelineNamespace: String? = id.substringBefore(':'),
                          customEffects: Map<String, CustomEffectsSpec> = emptyMap(),
                          legacyClocks: Map<String, Neo2612LegacyClock.Clock> = emptyMap()): Plan {
            require(!id.startsWith("minecraft:")) {
                "overrides a vanilla dimension type; 26.1.2 vanilla types carry their own clocks, timelines and the end's dragon fight (DimensionTypes.java:28-151), " +
                    "so an override needs its own contract"
            }
            val unknown = legacy.keys - LEGACY_KEYS
            require(unknown.isEmpty()) {
                "keys outside the 1.21.1 codec (DimensionType.java:52-71, :194-201): ${unknown.sorted().joinToString()}; a file already in or mixing the " +
                    "26.1.2 form needs its own contract"
            }
            val missing = (LEGACY_KEYS - setOf("fixed_time", "effects")) - legacy.keys
            require(missing.isEmpty()) { "1.21.1 could not load it without ${missing.sorted().joinToString()}" }
            val flags = FLAGS.associateWith { name ->
                (legacy.getValue(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                    ?: throw IllegalArgumentException("`$name` is not a boolean literal: ${legacy.getValue(name)}")
            }
            val effects = legacy["effects"]?.let { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content
                ?: throw IllegalArgumentException("`effects` is not an id: $it") }?.let { if (':' in it) it else "minecraft:$it" } ?: OVERWORLD_EFFECTS
            val ambient = (legacy.getValue("ambient_light") as? JsonPrimitive)?.takeUnless { it.isString }?.floatOrNull
                ?: throw IllegalArgumentException("`ambient_light` is not a number: ${legacy.getValue("ambient_light")}")
            val inexact = mutableListOf<String>()
            val fixed = legacy["fixed_time"]?.let { value ->
                (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: throw IllegalArgumentException("`fixed_time` is not an integer literal: $value")
            }
            val nether = effects == NETHER_EFFECTS
            val custom = if (!nether && effects != OVERWORLD_EFFECTS) customEffects[effects] else null
            val skyLightLevel = fixed?.let { time ->
                val (level, reason) = fixedSkyLightLevel(time)
                reason?.let { inexact += "fixed_time $time: $it" }
                level
            }
            // Round 12 lead decision 2: the 1.21.1 visuals at the fixed time of day as a generated constant timeline in the type's namespace.
            val customTimelineOk = custom != null && custom.inexactReason == null
            val timeline = if (fixed != null && (effects in FIXED_VISUAL_EFFECTS || customTimelineOk)) {
                if (timelineNamespace == null) {
                    inexact += "fixed_time $fixed: the generated timeline with its 1.21.1 visuals is named in the namespace of the dimension type key, which " +
                        "is not a proven ResourceKey.create(Registries.DIMENSION_TYPE, <id>)"
                    null
                } else fixedTimeline(timelineNamespace, fixed, effects, custom)
            } else null
            if (flags.getValue("natural")) natural()?.let { reason ->
                inexact += "natural: true: 1.21.1 clocks showed this dimension's time of day (ItemProperties.java:147) and spawn compasses pointed at the " +
                    "shared spawn in it (CompassItem.java:26); 26.1.2 clock.json reads daytime only in minecraft:overworld and the spawn compass needs the " +
                    "world spawn's dimension (CompassAngleState.java:117-121), which only the generated natural dimension mixins restore, but $reason"
            }
            else if (flags.getValue("bed_works")) inexact +="bed_works: true with natural: false: 1.21.1 kept bed respawns (BedBlock#canSetSpawn) but refused " +
                "sleep before setting a spawn (ServerPlayer.java:964); no 26.1.2 bed_rule separates them (ServerPlayer.java:1246-1258)"
            if (nether) {
                if (fixed == null) inexact += "effects $effects without fixed_time: 1.21.1 NetherEffects ignored the time of day the overworld clock would " +
                    "give this type (DimensionSpecialEffects.java:110-123); only the fixed-time form is proven"
                if (flags.getValue("has_skylight")) inexact += "effects $effects with has_skylight: true: the 1.21.1 sky light of a NetherEffects level " +
                    "(LightTexture) has no proven 26.1.2 sky light colour; only the form without skylight is proven"
            } else if (effects != OVERWORLD_EFFECTS) {
                when {
                    custom == null -> inexact += "effects $effects: its 1.21.1 DimensionSpecialEffects (client sky, clouds, fog, lightmap) has " +
                        "no proven 26.1.2 form (pending lead decision)"
                    custom.inexactReason != null -> inexact += "effects $effects (${custom.typeName}): ${custom.inexactReason}"
                    fixed != null && custom.customSunrise ->
                        inexact += "effects $effects (${custom.typeName}): custom getSunriseColor formula at fixed_time $fixed is not proven"
                    fixed == null && custom.fogFormula != "overworld" ->
                        inexact += "effects $effects (${custom.typeName}): custom non-fixed-time fog formula is not proven"
                }
            }
            if (ambient != 0.0f) inexact += "ambient_light $ambient: only 0.0 has a proven 26.1.2 ambient light colour (#0a0a0a, vanilla's migration of " +
                "the 1.21.1 ambient 0.0 lightmap; the lightmap moved to a shader)"
            val clock = legacyClocks[id]
            if (clock != null && fixed != null) {
                inexact += "fixed_time $fixed with dedicated legacy clock ${clock.id}"
            }
            if (clock == null) levelData()?.let { shape ->
                inexact += "${if (fixed == null) "no fixed_time" else "the moon phase and villager schedules of a fixed_time type"}, but a project level may " +
                    "hold a day time of its own ($shape): the 26.1.2 overworld clock would not follow it"
            }
            require(inexact.isEmpty()) { inexact.joinToString("; ") }

            val attributes = sortedMapOf<String, Attribute>()
            // The JSON values are the 26.1.2 codec encodings of the Java values (vanilla overworld.json of DimensionTypes.java:31-42).
            fun attribute(name: String, value: JsonElement, constant: String, java: String) { attributes["minecraft:$name"] = Attribute("minecraft:$name", value, constant, java) }
            fun bool(name: String, value: Boolean, constant: String) = attribute(name, JsonPrimitive(value), constant, value.toString())
            fun music(sound: String) = buildJsonObject { put("max_delay", 24000); put("min_delay", 12000); put("sound", sound) }
            attribute("audio/ambient_sounds", buildJsonObject {
                putJsonObject("mood") { put("block_search_extent", 8); put("offset", 2.0); put("sound", "minecraft:ambient.cave"); put("tick_delay", 6000) }
            }, "AMBIENT_SOUNDS", "net.minecraft.world.attribute.AmbientSounds.LEGACY_CAVE_SETTINGS")
            attribute("audio/background_music", buildJsonObject { put("creative", music("minecraft:music.creative")); put("default", music("minecraft:music.game")) },
                "BACKGROUND_MUSIC", "net.minecraft.world.attribute.BackgroundMusic.OVERWORLD")
            val bedRule = "net.minecraft.world.attribute.BedRule"
            when {
                !flags.getValue("bed_works") -> attribute("gameplay/bed_rule", buildJsonObject { put("can_set_spawn", "never"); put("can_sleep", "never"); put("explodes", true) },
                    "BED_RULE", "$bedRule.EXPLODES")
                legacy["fixed_time"] != null -> attribute("gameplay/bed_rule", buildJsonObject { put("can_set_spawn", "always"); put("can_sleep", "always") },
                    "BED_RULE", "new $bedRule($bedRule.Rule.ALWAYS, $bedRule.Rule.ALWAYS, false, java.util.Optional.empty())")
                else -> attribute("gameplay/bed_rule", buildJsonObject {
                    put("can_set_spawn", "always"); put("can_sleep", "when_dark"); putJsonObject("error_message") { put("translate", "block.minecraft.bed.no_sleep") }
                }, "BED_RULE", "$bedRule.CAN_SLEEP_WHEN_DARK")
            }
            if (!flags.getValue("has_raids")) bool("gameplay/can_start_raid", false, "CAN_START_RAID")
            if (flags.getValue("ultrawarm")) {
                bool("gameplay/fast_lava", true, "FAST_LAVA")
                bool("gameplay/water_evaporates", true, "WATER_EVAPORATES")
                attribute("visual/default_dripstone_particle", buildJsonObject { put("type", "minecraft:dripping_dripstone_lava") }, "DEFAULT_DRIPSTONE_PARTICLE",
                    "net.minecraft.core.particles.ParticleTypes.DRIPPING_DRIPSTONE_LAVA")
            }
            if (flags.getValue("natural")) bool("gameplay/nether_portal_spawns_piglin", true, "NETHER_PORTAL_SPAWNS_PIGLINS")
            if (flags.getValue("piglin_safe")) bool("gameplay/piglins_zombify", false, "PIGLINS_ZOMBIFY")
            bool("gameplay/respawn_anchor_works", flags.getValue("respawn_anchor_works"), "RESPAWN_ANCHOR_WORKS")
            skyLightLevel?.let { attribute("gameplay/sky_light_level", JsonPrimitive(it), "SKY_LIGHT_LEVEL", "${it}F") }
            attribute("visual/ambient_light_color", JsonPrimitive("#0a0a0a"), "AMBIENT_LIGHT_COLOR", "-16119286")
            if (nether) {
                // 1.21.1 NetherEffects: no clouds (cloud level NaN, DimensionSpecialEffects.java:112; the 26.1.2 default cloud colour is
                // transparent), the biome's fog colour unchanged by brightness, and thick fog, which 26.1.2 vanilla migrated to these distances.
                attribute("visual/fog_end_distance", JsonPrimitive(96.0), "FOG_END_DISTANCE", "96.0F")
                attribute("visual/fog_start_distance", JsonPrimitive(10.0), "FOG_START_DISTANCE", "10.0F")
            } else {
                if (custom == null) {
                    attribute("visual/cloud_color", JsonPrimitive("#ccffffff"), "CLOUD_COLOR", "-855638017")
                    attribute("visual/cloud_height", JsonPrimitive(192.33), "CLOUD_HEIGHT", "192.33F")
                } else if (!custom.cloudHeight.isNaN()) {
                    attribute("visual/cloud_color", JsonPrimitive("#ccffffff"), "CLOUD_COLOR", "-855638017")
                    attribute("visual/cloud_height", JsonPrimitive(custom.cloudHeight), "CLOUD_HEIGHT", "${custom.cloudHeight}F")
                }
                attribute("visual/fog_color", JsonPrimitive("#c0d8ff"), "FOG_COLOR", "-4138753")
                attribute("visual/sky_color", JsonPrimitive("#78a7ff"), "SKY_COLOR", "-8869889")
                if (custom?.customClouds == true) attributes["neoforge:custom_clouds"] = Attribute(
                    "neoforge:custom_clouds", JsonPrimitive(effects),
                    "net.neoforged.neoforge.common.world.NeoForgeEnvironmentAttributes.CUSTOM_CLOUDS",
                    "net.minecraft.resources.Identifier.parse(\"$effects\")")
                if (custom?.customSkybox == true) attributes["neoforge:custom_skybox"] = Attribute(
                    "neoforge:custom_skybox", JsonPrimitive(effects),
                    "net.neoforged.neoforge.common.world.NeoForgeEnvironmentAttributes.CUSTOM_SKYBOX",
                    "net.minecraft.resources.Identifier.parse(\"$effects\")")
                if (custom?.customWeather == true) attributes["neoforge:custom_weather_effects"] = Attribute(
                    "neoforge:custom_weather_effects", JsonPrimitive(effects),
                    "net.neoforged.neoforge.common.world.NeoForgeEnvironmentAttributes.CUSTOM_WEATHER_EFFECTS",
                    "net.minecraft.resources.Identifier.parse(\"$effects\")")
            }
            val skybox = if (nether) "NONE" else custom?.skybox ?: "OVERWORLD"
            val cardinalLight = if (nether) "NETHER" else custom?.cardinalLight ?: "DEFAULT"
            val output = sortedMapOf<String, JsonElement>()
            for (name in COPIED) output[name] = legacy.getValue(name)
            output["attributes"] = JsonObject(attributes.mapValues { it.value.json })
            output["default_clock"] = JsonPrimitive(clock?.id ?: "minecraft:overworld")
            output["has_ender_dragon_fight"] = JsonPrimitive(false)
            if (clock != null) {
                output["timelines"] = JsonArray(clock.timelines().map { JsonPrimitive(it) })
            } else if (fixed != null) {
                output["has_fixed_time"] = JsonPrimitive(true)
                output["timelines"] = JsonArray((FIXED_TIMELINES.map { it.first } + listOfNotNull(timeline?.id)).map { JsonPrimitive(it) })
            } else output["timelines"] = JsonPrimitive("#minecraft:in_overworld")
            if (cardinalLight == "NETHER") output["cardinal_light"] = JsonPrimitive("nether")
            if (skybox == "NONE") output["skybox"] = JsonPrimitive("none")
            val platform = mutableListOf<String>()
            if (fixed == null) platform += "the overworld clock's day.json keyframes approximate the 1.21.1 sky darkening (by 1 for 244 ticks a day; " +
                "isBrightOutside about 37 ticks a day)"
            else if (flags.getValue("has_skylight")) platform += "the sky darkening is the 1.21.1 value at fixed_time $fixed (gameplay/sky_light_level " +
                "$skyLightLevel) at clear sky, full rain and full thunder, but a weather transition blends by 26.1.2's layered lerp (WeatherAttributes.java:45-60)"
            if (nether) {
                platform += "1.21.1 NetherEffects (DimensionSpecialEffects.java:110-123) drew no sky and no clouds and shaded blocks with constant ambient " +
                    "light, as 26.1.2 skybox none, no cloud colour and nether cardinal lighting do; its thick fog from 5% of the render distance to half of " +
                    "min(render distance, 192) (FogRenderer.java:265-267) becomes the vanilla nether's fixed fog from 10 to 96 blocks (DimensionTypes.java:81-82)"
                platform += "the lightmap is a shader with ambient light colour #0a0a0a, vanilla 26.1.2's migration of the 1.21.1 ambient 0.0 lightmap " +
                    "(round 11 lead decision 3)"
            } else if (fixed == null) platform += "fog and sunrise colours are keyframed and the lightmap is a shader with the overworld's ambient light colour"
            else platform += "the lightmap is a shader with the overworld's ambient light colour"
            if (timeline != null) platform += "the generated timeline's colours are 26.1.2 8-bit channels (ARGB.as8BitChannel) multiplied in integers " +
                "(ARGB.multiply) where 1.21.1 multiplied floats, and its sun angle reaches the sky and daylight detectors in degrees (26.1.2 " +
                "DaylightDetectorBlock.java:61) instead of 1.21.1 Level#getSunAngle radians, as vanilla 26.1.2's own day.json multipliers and angles"
            platform += "the level keeps a world border of its own (1.21.1 forwarded the overworld's, MinecraftServer.java:423)"
            platform += "a biome's own music replaces creative music (BackgroundMusic#select)"
            if (flags.getValue("natural")) {
                platform += "the clock reads the keyframed sun angle (day.json minecraft:visual/sun_angle) instead of the 1.21.1 timeOfDay formula, " +
                    "with a float wobbler of its own per clock.json case (NeedleDirectionHelper.java) instead of one double wobble for every clock"
                platform += "the spawn compass's world spawn is clamped to this level's world border when the spawn packet arrives (ClientLevel.java:862, " +
                    "Level.java:726-735) instead of on every read (1.21.1 Level.java:827-833)"
                platform += "nether portals also need monster spawning on, a non-peaceful difficulty and a player close enough to spawn (NetherPortalBlock.java:68-71)"
                if (flags.getValue("bed_works")) platform += "a player who wakes because the bed rule no longer allows sleep is reported to CanContinueSleepingEvent " +
                    "as OTHER_PROBLEM instead of NOT_POSSIBLE_NOW (Player.java:252)"
            } else {
                platform += "the world spawn, and with it the spawn compass, may lie in another dimension"
                platform += "startSleepInBed reports a bed_rule problem without a message instead of NOT_POSSIBLE_HERE"
            }
            if (flags.getValue("has_skylight") && flags.getValue("has_ceiling")) platform += "no rain falls with both skylight and a ceiling (Level#canHaveWeather)"
            val naturalNote = if (flags.getValue("natural")) "; natural: the generated LegacyNaturalClockMixin and LegacyNaturalCompassMixin show this " +
                "dimension's time on clocks and point spawn compasses at the world spawn position in it, nether portals spawn zombified piglins" +
                (if (flags.getValue("bed_works")) ", and beds set the spawn and allow sleep ${if (legacy["fixed_time"] != null) "always" else "when dark"}" else "")
            else ""
            val form = when {
                fixed == null -> "the overworld clock and timelines, the overworld's visual and audio attributes"
                else -> "has_fixed_time with the 1.21.1 sky darkening at $fixed (gameplay/sky_light_level $skyLightLevel), the overworld clock's moon, " +
                    "villager schedule and early game timelines (1.21.1 read them from the overworld's day time), the 26.1.2 default day attributes " +
                    "(1.21.1 isDay and isNight are both false at a fixed time, Level.java:397-403), " +
                    (if (nether) "the nether skybox, cardinal lighting and fog of its 1.21.1 NetherEffects" else "the overworld's visual attributes") +
                    " and the overworld's audio attributes" + (timeline?.let { ", and the generated constant timeline ${it.id} with the 1.21.1 client " +
                    "visuals at time of day ${timeOfDay(it.time)} (round 12 lead decision 2, applied after the biome layer): ${it.describe()}" } ?: "")
            }
            return Plan(JsonObject(output), "migrated to the 26.1.2 codec with has_ender_dragon_fight false, $form and gameplay attributes for its " +
                "1.21.1 flags$naturalNote; platform changes shared with the 26.1.2 vanilla dimensions: " + platform.joinToString("; "),
                attributes.values.toList(), fixed != null, skybox, cardinalLight, timeline, clock)
        }
    }
}
