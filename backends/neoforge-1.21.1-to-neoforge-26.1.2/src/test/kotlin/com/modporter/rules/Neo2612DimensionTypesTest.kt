package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612DimensionTypes
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** 1.21.1 dimension type JSON takes the 26.1.2 codec only where every field has a proven effect; the rest fails closed. */
class Neo2612DimensionTypesTest {
    @TempDir lateinit var temp: Path
    private val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }
    private fun project(name: String): Path = temp.resolve(name).createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }

    /** InstantWorldMirror's mirror_world: a derived overworld-like dimension without beds, raids or natural behaviour. */
    private val mirror = """
        {"ultrawarm": false, "natural": false, "piglin_safe": false, "respawn_anchor_works": false, "bed_works": false, "has_raids": false,
         "has_skylight": true, "has_ceiling": false, "coordinate_scale": 1.0, "ambient_light": 0.0, "logical_height": 384,
         "effects": "minecraft:overworld", "infiniburn": "#minecraft:infiniburn_overworld", "min_y": -64, "height": 384,
         "monster_spawn_light_level": 0, "monster_spawn_block_light_limit": 0}
    """.trimIndent()

    /** The 26.1.2 vanilla overworld.json (minecraft-patched-26.1.2.126.jar) with the mirror's beds, raids, portals and monster light. */
    private val expected = """
        {"ambient_light": 0.0,
         "attributes": {
           "minecraft:audio/ambient_sounds": {"mood": {"block_search_extent": 8, "offset": 2.0, "sound": "minecraft:ambient.cave", "tick_delay": 6000}},
           "minecraft:audio/background_music": {"creative": {"max_delay": 24000, "min_delay": 12000, "sound": "minecraft:music.creative"},
             "default": {"max_delay": 24000, "min_delay": 12000, "sound": "minecraft:music.game"}},
           "minecraft:gameplay/bed_rule": {"can_set_spawn": "never", "can_sleep": "never", "explodes": true},
           "minecraft:gameplay/can_start_raid": false,
           "minecraft:gameplay/respawn_anchor_works": false,
           "minecraft:visual/ambient_light_color": "#0a0a0a", "minecraft:visual/cloud_color": "#ccffffff", "minecraft:visual/cloud_height": 192.33,
           "minecraft:visual/fog_color": "#c0d8ff", "minecraft:visual/sky_color": "#78a7ff"},
         "coordinate_scale": 1.0, "default_clock": "minecraft:overworld", "has_ceiling": false, "has_ender_dragon_fight": false, "has_skylight": true,
         "height": 384, "infiniburn": "#minecraft:infiniburn_overworld", "logical_height": 384, "min_y": -64,
         "monster_spawn_block_light_limit": 0, "monster_spawn_light_level": 0, "timelines": "#minecraft:in_overworld"}
    """.trimIndent()

    /** Registrate's testmod:test_dimension_type (src/generated/resources): the 1.21.1 overworld's values, natural, with beds and raids. */
    private val natural = """
        {"ambient_light": 0.0, "bed_works": true, "coordinate_scale": 1.0, "effects": "minecraft:overworld", "has_ceiling": false, "has_raids": true,
         "has_skylight": true, "height": 384, "infiniburn": "#minecraft:infiniburn_overworld", "logical_height": 384, "min_y": -64,
         "monster_spawn_block_light_limit": 0, "monster_spawn_light_level": {"type": "minecraft:uniform", "max_inclusive": 7, "min_inclusive": 0},
         "natural": true, "piglin_safe": false, "respawn_anchor_works": false, "ultrawarm": false}
    """.trimIndent()

    /** data/minecraft/dimension_type/overworld.json of minecraft-patched-26.1.2.126.jar. */
    private val overworld = """
        {"ambient_light": 0.0,
         "attributes": {
           "minecraft:audio/ambient_sounds": {"mood": {"block_search_extent": 8, "offset": 2.0, "sound": "minecraft:ambient.cave", "tick_delay": 6000}},
           "minecraft:audio/background_music": {"creative": {"max_delay": 24000, "min_delay": 12000, "sound": "minecraft:music.creative"},
             "default": {"max_delay": 24000, "min_delay": 12000, "sound": "minecraft:music.game"}},
           "minecraft:gameplay/bed_rule": {"can_set_spawn": "always", "can_sleep": "when_dark", "error_message": {"translate": "block.minecraft.bed.no_sleep"}},
           "minecraft:gameplay/nether_portal_spawns_piglin": true,
           "minecraft:gameplay/respawn_anchor_works": false,
           "minecraft:visual/ambient_light_color": "#0a0a0a", "minecraft:visual/cloud_color": "#ccffffff", "minecraft:visual/cloud_height": 192.33,
           "minecraft:visual/fog_color": "#c0d8ff", "minecraft:visual/sky_color": "#78a7ff"},
         "coordinate_scale": 1.0, "default_clock": "minecraft:overworld", "has_ceiling": false, "has_ender_dragon_fight": false, "has_skylight": true,
         "height": 384, "infiniburn": "#minecraft:infiniburn_overworld", "logical_height": 384, "min_y": -64,
         "monster_spawn_block_light_limit": 0, "monster_spawn_light_level": {"type": "minecraft:uniform", "max_inclusive": 7, "min_inclusive": 0},
         "timelines": "#minecraft:in_overworld"}
    """.trimIndent()

    @Test fun `a natural type the generated mixins cover takes the 26_1_2 overworld form, beds sleeping when dark`() {
        val (migrated, note) = Neo2612DimensionTypes.migrate("testmod:test_dimension_type", Json.parseToJsonElement(natural).jsonObject, { null }) { null }
        assertEquals(Json.parseToJsonElement(overworld), migrated)
        assertTrue("LegacyNaturalClockMixin" in note && "allow sleep when dark" in note && "sun angle" in note && "OTHER_PROBLEM" in note, note)
        assertFalse("NOT_POSSIBLE_HERE" in note, note)
        val explodes = Json.parseToJsonElement(natural).jsonObject.let { JsonObject(it + ("bed_works" to JsonPrimitive(false))) }
        val attributes = Neo2612DimensionTypes.migrate("testmod:no_beds", explodes, { null }) { null }.first.getValue("attributes").jsonObject
        assertEquals(buildJsonObject { put("can_set_spawn", "never"); put("can_sleep", "never"); put("explodes", true) }, attributes["minecraft:gameplay/bed_rule"])
        assertEquals(JsonPrimitive(true), attributes["minecraft:gameplay/nether_portal_spawns_piglin"])
        val uncovered = assertFailsWith<IllegalArgumentException> {
            Neo2612DimensionTypes.migrate("testmod:test_dimension_type", Json.parseToJsonElement(natural).jsonObject, { "no mod of the project owns the namespace testmod" }) { null }
        }.message.orEmpty()
        assertTrue("natural: true" in uncovered && "no mod of the project owns the namespace testmod" in uncovered, uncovered)
    }

    @Test fun `a derived overworld-like type takes the 26_1_2 overworld form with its own gameplay flags`() {
        val (migrated, note) = Neo2612DimensionTypes.migrate("example:mirror", Json.parseToJsonElement(mirror).jsonObject) { null }
        assertEquals(Json.parseToJsonElement(expected), migrated)
        assertEquals(migrated.keys.sorted(), migrated.keys.toList())
        assertTrue("has_ender_dragon_fight false" in note && "day.json" in note && "world border" in note, note)
    }

    @Test fun `ultrawarm and piglin safety become the attributes the 26_1_2 nether sets for them`() {
        val legacy = Json.parseToJsonElement(mirror).jsonObject.let { JsonObject(it + mapOf("ultrawarm" to JsonPrimitive(true), "piglin_safe" to JsonPrimitive(true),
            "has_raids" to JsonPrimitive(true), "respawn_anchor_works" to JsonPrimitive(true), "has_ceiling" to JsonPrimitive(true)) - "effects") }
            .let { JsonObject(it) }
        val (migrated, note) = Neo2612DimensionTypes.migrate("example:hot", legacy) { null }
        val attributes = migrated.getValue("attributes").jsonObject
        assertEquals(JsonPrimitive(true), attributes["minecraft:gameplay/fast_lava"])
        assertEquals(JsonPrimitive(true), attributes["minecraft:gameplay/water_evaporates"])
        assertEquals(buildJsonObject { put("type", "minecraft:dripping_dripstone_lava") }, attributes["minecraft:visual/default_dripstone_particle"])
        assertEquals(JsonPrimitive(false), attributes["minecraft:gameplay/piglins_zombify"])
        assertEquals(JsonPrimitive(true), attributes["minecraft:gameplay/respawn_anchor_works"])
        assertNull(attributes["minecraft:gameplay/can_start_raid"])
        assertTrue("no rain falls" in note, note)
    }

    @Test fun `fixed time, natural behaviour, custom effects and own level data fail closed with every reason`() {
        // Twilight Forest's twilight_forest_type: fixed_time 13000, natural, its own renderer effects.
        val forest = Json.parseToJsonElement(mirror).jsonObject.let { JsonObject(it + mapOf("fixed_time" to JsonPrimitive(13000), "natural" to JsonPrimitive(true),
            "bed_works" to JsonPrimitive(true), "effects" to JsonPrimitive("example:renderer"))) }
        val failure = assertFailsWith<IllegalArgumentException> { Neo2612DimensionTypes.migrate("example:forest", forest) { null } }.message.orEmpty()
        assertTrue("natural: true" in failure && "effects example:renderer" in failure, failure)
        // A fixed time with overworld effects takes its generated constant timeline (round 12 lead decision 2).
        val pinned = Json.parseToJsonElement(mirror).jsonObject.let { JsonObject(it + ("fixed_time" to JsonPrimitive(13000))) }
        assertEquals(Json.parseToJsonElement("""["minecraft:villager_schedule", "minecraft:moon", "minecraft:early_game",
            "example:modporter_fixed_time/minecraft_overworld_13000"]"""), Neo2612DimensionTypes.migrate("example:pinned", pinned) { null }.first["timelines"])
        // 1.21.1 time-of-day windows the 26.1.2 default day attributes miss: turtle eggs at 0.65..0.69, cat gifts at 0.77..0.8.
        assertTrue("turtle eggs" in Neo2612DimensionTypes.fixedSkyLightLevel(21480).second.orEmpty())
        assertTrue("cat morning gifts" in Neo2612DimensionTypes.fixedSkyLightLevel(0).second.orEmpty())
        assertNull(Neo2612DimensionTypes.fixedSkyLightLevel(13000).second)
        assertEquals(4.0f, Neo2612DimensionTypes.fixedSkyLightLevel(18000).first)
        assertEquals(15.0f, Neo2612DimensionTypes.fixedSkyLightLevel(6000).first)
        val netherSky = JsonObject(Json.parseToJsonElement(veil).jsonObject + ("has_skylight" to JsonPrimitive(true)))
        assertTrue("with has_skylight: true" in assertFailsWith<IllegalArgumentException> {
            Neo2612DimensionTypes.migrate("example:veil", netherSky) { null } }.message.orEmpty())
        val netherDay = JsonObject(Json.parseToJsonElement(veil).jsonObject - "fixed_time")
        assertTrue("without fixed_time" in assertFailsWith<IllegalArgumentException> {
            Neo2612DimensionTypes.migrate("example:veil", netherDay) { null } }.message.orEmpty())
        val own = assertFailsWith<IllegalArgumentException> {
            Neo2612DimensionTypes.migrate("example:mirror", Json.parseToJsonElement(mirror).jsonObject) { "example.MyLevelData is a level data of its own" }
        }.message.orEmpty()
        assertTrue("example.MyLevelData" in own, own)
        val beds = Json.parseToJsonElement(mirror).jsonObject.let { JsonObject(it + ("bed_works" to JsonPrimitive(true))) }
        assertTrue("bed_works: true with natural: false" in assertFailsWith<IllegalArgumentException> {
            Neo2612DimensionTypes.migrate("example:beds", beds) { null } }.message.orEmpty())
        val ambient = Json.parseToJsonElement(mirror).jsonObject.let { JsonObject(it + ("ambient_light" to JsonPrimitive(0.1))) }
        assertTrue("ambient_light 0.1" in assertFailsWith<IllegalArgumentException> { Neo2612DimensionTypes.migrate("example:dim", ambient) { null } }.message.orEmpty())
        assertTrue("vanilla dimension type" in assertFailsWith<IllegalArgumentException> {
            Neo2612DimensionTypes.migrate("minecraft:the_end", Json.parseToJsonElement(mirror).jsonObject) { null } }.message.orEmpty())
        val mixed = Json.parseToJsonElement(mirror).jsonObject.let { JsonObject(it + ("has_ender_dragon_fight" to JsonPrimitive(false))) }
        assertTrue("has_ender_dragon_fight" in assertFailsWith<IllegalArgumentException> {
            Neo2612DimensionTypes.migrate("example:mixed", mixed) { null } }.message.orEmpty())
    }

    @Test fun `the resources pass migrates main and generated dimension types and reports each`() {
        val root = project("resources")
        put(root, "src/main/resources/data/example/dimension_type/mirror.json", mirror)
        put(root, "src/generated/resources/data/example/dimension_type/nested/copy.json", mirror)
        put(root, "src/main/java/example/Mod.java", "package example;\npublic class Mod {}\n")
        val result = Neo2612ResourcesPass(context).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        for (file in listOf("src/main/resources/data/example/dimension_type/mirror.json", "src/generated/resources/data/example/dimension_type/nested/copy.json"))
            assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(root.resolve(file).readText()))
        assertEquals(2, result.changes.count { it.ruleId == "neo2612-dimension-type" })
        assertEquals(listOf("`example:mirror`", "`example:nested/copy`"), result.notes.filter { it.section == Neo2612DimensionTypes.SECTION }.map { it.text.substringBefore(' ') }.sorted())
    }

    @Test fun `a datagen DimensionType constructor fails closed with the same per-field reasons`() {
        val source = temp.resolve("datagen").createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
        val api = temp.resolve("datagen-api")
        put(api, "net/minecraft/world/level/dimension/DimensionType.java", """
            package net.minecraft.world.level.dimension;
            public record DimensionType(java.util.OptionalLong fixedTime, boolean hasSkyLight, boolean hasCeiling, boolean ultraWarm, boolean natural,
                double coordinateScale, boolean bedWorks, boolean respawnAnchorWorks, int minY, int height, int logicalHeight, Object infiniburn,
                Object effectsLocation, float ambientLight, DimensionType.MonsterSettings monsterSettings) {
                public record MonsterSettings(boolean piglinSafe, boolean hasRaids, Object monsterSpawnLightTest, int monsterSpawnBlockLightLimit) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/dimension/BuiltinDimensionTypes.java",
            "package net.minecraft.world.level.dimension; public class BuiltinDimensionTypes { public static final Object NETHER_EFFECTS = null; }")
        put(source, "src/main/java/example/Types.java", """
            package example;
            import net.minecraft.world.level.dimension.*;
            class Types {
                Object type() {
                    return new DimensionType(java.util.OptionalLong.of(18000), false, true, false, false, 1, false, false, 0, 256, 256, null,
                        BuiltinDimensionTypes.NETHER_EFFECTS, 0.0F, new DimensionType.MonsterSettings(false, false, null, 3));
                }
            }
        """.trimIndent())
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver()
        val config = com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api, config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver())
        val result = com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass(context, { config }, { solver },
            mixins = com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()).apply(source)
        val error = result.errors.joinToString()
        assertTrue("new DimensionType(...)" in error && "BootstrapContext parameter" in error && "fixed_time 18000" !in error &&
            "effects minecraft:the_nether" !in error, error)
    }

    /** Beyond the Veil's arche_type: fixed_time 18000, nether effects, no skylight, ceiling, beds exploding. */
    private val veil = """
        {"ambient_light": 0.0, "bed_works": false, "coordinate_scale": 1.0, "effects": "minecraft:the_nether", "fixed_time": 18000, "has_ceiling": true,
         "has_raids": false, "has_skylight": false, "height": 256, "infiniburn": "#minecraft:infiniburn_overworld", "logical_height": 256, "min_y": 0,
         "monster_spawn_block_light_limit": 3, "monster_spawn_light_level": {"type": "minecraft:uniform", "max_inclusive": 7, "min_inclusive": 0},
         "natural": false, "piglin_safe": false, "respawn_anchor_works": false, "ultrawarm": false}
    """.trimIndent()

    @Test fun `a fixed time type with nether effects takes the nether skybox and the 1_21_1 sky darkening`() {
        val (json, note) = Neo2612DimensionTypes.migrate("example:veil", Json.parseToJsonElement(veil).jsonObject) { null }
        assertEquals(Json.parseToJsonElement("""
            {"ambient_light": 0.0,
             "attributes": {
               "minecraft:audio/ambient_sounds": {"mood": {"block_search_extent": 8, "offset": 2.0, "sound": "minecraft:ambient.cave", "tick_delay": 6000}},
               "minecraft:audio/background_music": {"creative": {"max_delay": 24000, "min_delay": 12000, "sound": "minecraft:music.creative"},
                 "default": {"max_delay": 24000, "min_delay": 12000, "sound": "minecraft:music.game"}},
               "minecraft:gameplay/bed_rule": {"can_set_spawn": "never", "can_sleep": "never", "explodes": true},
               "minecraft:gameplay/can_start_raid": false, "minecraft:gameplay/respawn_anchor_works": false, "minecraft:gameplay/sky_light_level": 4.0,
               "minecraft:visual/ambient_light_color": "#0a0a0a", "minecraft:visual/fog_end_distance": 96.0, "minecraft:visual/fog_start_distance": 10.0},
             "cardinal_light": "nether", "coordinate_scale": 1.0, "default_clock": "minecraft:overworld", "has_ceiling": true, "has_ender_dragon_fight": false,
             "has_fixed_time": true, "has_skylight": false, "height": 256, "infiniburn": "#minecraft:infiniburn_overworld", "logical_height": 256, "min_y": 0,
             "monster_spawn_block_light_limit": 3, "monster_spawn_light_level": {"type": "minecraft:uniform", "max_inclusive": 7, "min_inclusive": 0},
             "skybox": "none", "timelines": ["minecraft:villager_schedule", "minecraft:moon", "minecraft:early_game",
               "example:modporter_fixed_time/minecraft_the_nether_18000"]}
        """.trimIndent()), json)
        assertTrue("round 11 lead decision 3" in note && "10 to 96 blocks" in note && "sky_light_level 4.0" in note, note)
        // A project level with its own day time would move the moon and villager schedules away from the overworld clock.
        assertTrue("moon phase and villager schedules" in assertFailsWith<IllegalArgumentException> {
            Neo2612DimensionTypes.migrate("example:veil", Json.parseToJsonElement(veil).jsonObject) { "example.MyLevelData is a level data of its own" }
        }.message.orEmpty())
    }

    @Test fun `a datagen fixed time nether effects DimensionType takes the 26_1_2 constructor with the fixed timelines`() {
        val source = temp.resolve("veil").createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
        val api = temp.resolve("veil-api").also { bootstrapApi(it) }
        put(api, "net/minecraft/world/level/dimension/BuiltinDimensionTypes.java",
            "package net.minecraft.world.level.dimension; public class BuiltinDimensionTypes { public static final Object NETHER_EFFECTS = null; }")
        // Beyond the Veil's form: the key names the mod id constant, a separate data generator registry set adds the bootstrap.
        put(source, "src/main/java/example/References.java", "package example; public class References { public static final String MODID = \"example\"; }")
        put(source, "src/main/java/example/Types.java", """
            package example;
            import java.util.OptionalLong;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
            import net.minecraft.world.level.dimension.DimensionType;
            class Types {
                public static final ResourceKey<DimensionType> ARCHE_TYPE = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath(References.MODID, "arche_type"));
                static void bootstrap(BootstrapContext<DimensionType> context) {
                    context.register(ARCHE_TYPE, new DimensionType(OptionalLong.of(18000), false, true, false, false, 1, false, false, 0, 256, 256, null,
                        BuiltinDimensionTypes.NETHER_EFFECTS, 0.0F, new DimensionType.MonsterSettings(false, false, null, 3)));
                }
            }
        """.trimIndent())
        put(source, "src/main/java/example/WorldGen.java", """
            package example;
            import net.minecraft.core.RegistrySetBuilder;
            import net.minecraft.core.registries.Registries;
            class WorldGen {
                static final RegistrySetBuilder BUILDER = new RegistrySetBuilder().add(Registries.DIMENSION_TYPE, Types::bootstrap);
            }
        """.trimIndent())
        val result = apiPass(source, api, "src/main/java", com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val worldGen = source.resolve("src/main/java/example/WorldGen.java").readText().replace(Regex("\\s+"), " ")
        assertTrue("new RegistrySetBuilder().add(net.minecraft.core.registries.Registries.TIMELINE, com.modporter.generated.example.v2612.server." +
            "LegacyFixedTimelines::bootstrap).add(Registries.DIMENSION_TYPE, Types::bootstrap)" in worldGen, worldGen)
        val bootstrap = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyFixedTimelines.java").readText()
        assertTrue("context.register(ResourceKey.create(Registries.TIMELINE, Identifier.fromNamespaceAndPath(\"example\", " +
            "\"modporter_fixed_time/minecraft_the_nether_18000\")), Timeline.builder(clock)" in bootstrap, bootstrap)
        assertTrue(".addModifierTrack(EnvironmentAttributes.SKY_COLOR, net.minecraft.world.attribute.modifier.ColorModifier.MULTIPLY_RGB, " +
            "track -> track.addKeyframe(0, 0xFF000000))" in bootstrap && ".addTrack(EnvironmentAttributes.SUN_ANGLE, track -> track.addKeyframe(0, 180.0F))" in bootstrap &&
            "FOG_COLOR" !in bootstrap && "CLOUD_COLOR" !in bootstrap && "SUNRISE" !in bootstrap, bootstrap)
        val printed = source.resolve("src/main/java/example/Types.java").readText().replace(Regex("\\s+"), " ").replace("( ", "(")
        for (part in listOf("new DimensionType(true, false, true, false, 1, 0, 256, 256, null, 0.0F, new DimensionType.MonsterSettings(null, 3), " +
                "net.minecraft.world.level.dimension.DimensionType.Skybox.NONE, net.minecraft.world.level.CardinalLighting.Type.NETHER, ",
            ".set(net.minecraft.world.attribute.EnvironmentAttributes.SKY_LIGHT_LEVEL, 4.0F)",
            ".set(net.minecraft.world.attribute.EnvironmentAttributes.FOG_START_DISTANCE, 10.0F).build(), net.minecraft.core.HolderSet.direct(" +
                "context.lookup(net.minecraft.core.registries.Registries.TIMELINE).getOrThrow(net.minecraft.world.timeline.Timelines.VILLAGER_SCHEDULE), " +
                "context.lookup(net.minecraft.core.registries.Registries.TIMELINE).getOrThrow(net.minecraft.world.timeline.Timelines.MOON), " +
                "context.lookup(net.minecraft.core.registries.Registries.TIMELINE).getOrThrow(net.minecraft.world.timeline.Timelines.EARLY_GAME), " +
                "context.lookup(net.minecraft.core.registries.Registries.TIMELINE).getOrThrow(net.minecraft.resources.ResourceKey.create(" +
                "net.minecraft.core.registries.Registries.TIMELINE, net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", " +
                "\"modporter_fixed_time/minecraft_the_nether_18000\")))), " +
                "java.util.Optional.of(context.lookup(net.minecraft.core.registries.Registries.WORLD_CLOCK).getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD))))"))
            assertTrue(part in printed, "$part\n$printed")
        // Without a registry set adding the dimension types, no data run would register the generated timeline.
        val unregistered = temp.resolve("veil-bare").createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
        put(unregistered, "src/main/java/example/References.java", "package example; public class References { public static final String MODID = \"example\"; }")
        put(unregistered, "src/main/java/example/Types.java", """
            package example;
            import java.util.OptionalLong;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
            import net.minecraft.world.level.dimension.DimensionType;
            class Types {
                public static final ResourceKey<DimensionType> ARCHE_TYPE = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath(References.MODID, "arche_type"));
                static void bootstrap(BootstrapContext<DimensionType> context) {
                    context.register(ARCHE_TYPE, new DimensionType(OptionalLong.of(18000), false, true, false, false, 1, false, false, 0, 256, 256, null,
                        BuiltinDimensionTypes.NETHER_EFFECTS, 0.0F, new DimensionType.MonsterSettings(false, false, null, 3)));
                }
            }
        """.trimIndent())
        val bare = apiPass(unregistered, api, "src/main/java", com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()).errors.joinToString()
        assertTrue("generated timeline example:modporter_fixed_time/minecraft_the_nether_18000" in bare && "none adds Registries.DIMENSION_TYPE" in bare, bare)
    }

    @Test fun `the 1_21_1 visuals at a fixed time become a constant timeline after the biome layer`() {
        // Channels agree with an independent evaluation of the 1.21.1 formulas (srv18 fixed_time_constants.py); the floats follow 1.21.1's
        // own float arithmetic (DimensionType#timeOfDay divides the float by 3.0F), one ulp from that script's double intermediates.
        val forest = Neo2612DimensionTypes.fixedTimeline("example", 13000, "minecraft:overworld")
        assertEquals("example:modporter_fixed_time/minecraft_overworld_13000", forest.id)
        val values = forest.tracks.associate { it.attribute to it.json.toString() }
        assertEquals(mapOf("minecraft:visual/sun_angle" to "93.47431", "minecraft:visual/moon_angle" to "273.4743", "minecraft:visual/star_angle" to "93.47431",
            "minecraft:visual/star_brightness" to "0.37941658", "minecraft:visual/sky_color" to "\"#606060\"", "minecraft:visual/fog_color" to "\"#6a6a6e\"",
            "minecraft:visual/cloud_color" to "\"#ff707078\"", "minecraft:visual/sunrise_sunset_color" to "\"#f0d25333\"",
            "minecraft:visual/sky_light_factor" to "0.29995614", "minecraft:visual/sky_light_color" to "\"#8484ff\""), values)
        assertEquals(mapOf("minecraft:visual/sky_color" to "multiply", "minecraft:visual/fog_color" to "multiply", "minecraft:visual/cloud_color" to "multiply"),
            forest.tracks.filter { it.modifier != null }.associate { it.attribute to it.modifier })
        val json = Json.parseToJsonElement(forest.json()).jsonObject
        assertEquals("minecraft:overworld", json["clock"]!!.jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("""{"keyframes": [{"ticks": 0, "value": "#6a6a6e"}], "modifier": "multiply"}"""),
            json["tracks"]!!.jsonObject["minecraft:visual/fog_color"])
        assertEquals(Json.parseToJsonElement("""{"keyframes": [{"ticks": 0, "value": 93.47431}]}"""), json["tracks"]!!.jsonObject["minecraft:visual/sun_angle"])
        // Midnight (Beyond the Veil's nether effects): black sky, no sunrise, no fog or cloud track (NetherEffects fog ignores brightness).
        val veil = Neo2612DimensionTypes.fixedTimeline("example", 18000, "minecraft:the_nether").tracks.associate { it.attribute to it.json.toString() }
        assertEquals(mapOf("minecraft:visual/sun_angle" to "180.0", "minecraft:visual/moon_angle" to "360.0", "minecraft:visual/star_angle" to "180.0",
            "minecraft:visual/star_brightness" to "0.5", "minecraft:visual/sky_color" to "\"#000000\"", "minecraft:visual/sky_light_factor" to "0.24",
            "minecraft:visual/sky_light_color" to "\"#7a7aff\""), veil)
        // Noon: every factor is 1 and no sunrise.
        val noon = Neo2612DimensionTypes.fixedTimeline("example", 6000, "minecraft:overworld").tracks.associate { it.attribute to it.json.toString() }
        assertEquals("\"#ffffff\"", noon["minecraft:visual/fog_color"]); assertEquals("1.0", noon["minecraft:visual/sky_light_factor"])
        assertNull(noon["minecraft:visual/sunrise_sunset_color"])
        assertFailsWith<IllegalArgumentException> { Neo2612DimensionTypes.fixedTimeline("example", 6000, "minecraft:the_end") }

        // The resources pass writes the timeline beside the migrated type in the same data root.
        val root = project("fixed")
        put(root, "src/main/java/example/Mod.java", "package example;\npublic class Mod {}\n")
        put(root, "src/generated/resources/data/example/dimension_type/pinned.json",
            Json.parseToJsonElement(mirror).jsonObject.let { JsonObject(it + ("fixed_time" to JsonPrimitive(13000))) }.toString())
        val result = Neo2612ResourcesPass(context).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(json, Json.parseToJsonElement(root.resolve("src/generated/resources/data/example/timeline/modporter_fixed_time/minecraft_overworld_13000.json").readText()))
        val note = result.notes.single { it.section == Neo2612DimensionTypes.SECTION }.text
        assertTrue("round 12 lead decision 2" in note && "minecraft:visual/fog_color multiply \"#6a6a6e\"" in note && "8-bit channels" in note, note)
    }

    @Test fun `a key or effects id built by a project helper method is proven by evaluating the helper`() {
        val source = temp.resolve("helper").createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
        val api = temp.resolve("helper-api").also { bootstrapApi(it) }
        // Twilight Forest's TwilightForestMod.prefix(name): ResourceLocation.fromNamespaceAndPath(ID, name.toLowerCase(Locale.ROOT)).
        put(source, "src/main/java/example/ExampleMod.java", """
            package example;
            import java.util.Locale;
            import net.minecraft.resources.ResourceLocation;
            public class ExampleMod {
                public static final String ID = "example";
                public static ResourceLocation prefix(String name) { return ResourceLocation.fromNamespaceAndPath(ID, name.toLowerCase(Locale.ROOT)); }
                public static ResourceLocation unproven(String name) { return ResourceLocation.fromNamespaceAndPath(ID, name.toLowerCase()); }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Types.java", """
            package example;
            import java.util.OptionalLong;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
            import net.minecraft.world.level.dimension.DimensionType;
            class Types {
                public static final ResourceKey<DimensionType> FOREST = ResourceKey.create(Registries.DIMENSION_TYPE, ExampleMod.prefix("Forest_Type"));
                static void bootstrap(BootstrapContext<DimensionType> context) {
                    context.register(FOREST, new DimensionType(OptionalLong.of(13000L), true, false, false, true, 0.125D, true, true, -32, 32 + 256, 32 + 256, null,
                        ExampleMod.prefix("renderer"), 0f, new DimensionType.MonsterSettings(false, false, null, 7)));
                }
            }
        """.trimIndent())
        put(source, "src/generated/resources/data/example/dimension_type/forest_type.json", natural)
        val error = apiPass(source, api, "src/main/java", com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()).errors.joinToString()
        // The key is proven (the natural mixins cover example:forest_type), so only the mod's own effects remain (custom effects, task 5).
        assertTrue("effects example:renderer" in error && "not a literal ResourceKey" !in error && "is not a natural dimension type" !in error, error)
        // The default locale's lower case is not proven: the key is not either.
        put(source, "src/main/java/example/Types.java", source.resolve("src/main/java/example/Types.java").readText().replace("ExampleMod.prefix(\"Forest_Type\")",
            "ExampleMod.unproven(\"forest_type\")"))
        val unproven = apiPass(source, api, "src/main/java", com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()).errors.joinToString()
        assertTrue("not a literal ResourceKey" in unproven, unproven)

        // Twilight Forest's registration form: the type comes from a private factory method registered by the bootstrap; with vanilla
        // effects it migrates, the factory taking the caller's bootstrap context.
        put(source, "src/main/java/example/Types.java", """
            package example;
            import java.util.OptionalLong;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
            import net.minecraft.world.level.dimension.DimensionType;
            class Types {
                public static final ResourceKey<DimensionType> FOREST = ResourceKey.create(Registries.DIMENSION_TYPE, ExampleMod.prefix("Forest_Type"));
                private static DimensionType forestType() {
                    return new DimensionType(OptionalLong.of(13000L), true, false, false, true, 0.125D, true, true, -32, 32 + 256, 32 + 256, null,
                        BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0f, new DimensionType.MonsterSettings(false, false, null, 7));
                }
                static void bootstrap(BootstrapContext<DimensionType> context) {
                    context.register(FOREST, forestType());
                }
            }
        """.trimIndent())
        put(source, "src/main/java/example/WorldGen.java", """
            package example;
            import net.minecraft.core.RegistrySetBuilder;
            import net.minecraft.core.registries.Registries;
            class WorldGen { static final RegistrySetBuilder BUILDER = new RegistrySetBuilder().add(Registries.DIMENSION_TYPE, Types::bootstrap); }
        """.trimIndent())
        val factory = apiPass(source, api, "src/main/java", com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins())
        assertTrue(factory.errors.isEmpty(), factory.errors.joinToString())
        val printed = source.resolve("src/main/java/example/Types.java").readText().replace(Regex("\\s+"), " ")
        assertTrue("private static DimensionType forestType(net.minecraft.data.worldgen.BootstrapContext<?> modporterBootstrapContext)" in printed &&
            "context.register(FOREST, forestType(context));" in printed &&
            "modporterBootstrapContext.lookup(net.minecraft.core.registries.Registries.TIMELINE).getOrThrow(net.minecraft.resources.ResourceKey.create(" +
            "net.minecraft.core.registries.Registries.TIMELINE, net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", " +
            "\"modporter_fixed_time/minecraft_overworld_13000\")))" in printed, printed)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyNaturalClockMixin.java").readText()
            .contains("Set.of(\"example:forest_type\")"))
    }

    /** 1.21.1 API stubs of a data generator dimension type bootstrap (RegistrySetBuilder lambda, as Registrate's TestMod). */
    private fun bootstrapApi(api: Path) {
        put(api, "net/minecraft/world/level/dimension/DimensionType.java", """
            package net.minecraft.world.level.dimension;
            public record DimensionType(java.util.OptionalLong fixedTime, boolean hasSkyLight, boolean hasCeiling, boolean ultraWarm, boolean natural,
                double coordinateScale, boolean bedWorks, boolean respawnAnchorWorks, int minY, int height, int logicalHeight, Object infiniburn,
                Object effectsLocation, float ambientLight, DimensionType.MonsterSettings monsterSettings) {
                public record MonsterSettings(boolean piglinSafe, boolean hasRaids, Object monsterSpawnLightTest, int monsterSpawnBlockLightLimit) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/dimension/BuiltinDimensionTypes.java",
            "package net.minecraft.world.level.dimension; public class BuiltinDimensionTypes { public static final Object OVERWORLD_EFFECTS = null; }")
        put(api, "net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> {}")
        put(api, "net/minecraft/core/HolderGetter.java", "package net.minecraft.core; public interface HolderGetter<T> {}")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public final class ResourceLocation { public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; } }
        """.trimIndent())
        put(api, "net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            public final class ResourceKey<T> {
                public static <T> ResourceKey<T> create(ResourceKey<? extends net.minecraft.core.Registry<T>> registry, ResourceLocation location) { return null; }
            }
        """.trimIndent())
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public class Registries {
                public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.level.dimension.DimensionType>> DIMENSION_TYPE = null;
            }
        """.trimIndent())
        put(api, "net/minecraft/data/worldgen/BootstrapContext.java", """
            package net.minecraft.data.worldgen;
            public interface BootstrapContext<T> {
                default Object register(net.minecraft.resources.ResourceKey<T> key, T value) { return null; }
                <S> net.minecraft.core.HolderGetter<S> lookup(net.minecraft.resources.ResourceKey<? extends net.minecraft.core.Registry<? extends S>> registry);
            }
        """.trimIndent())
        put(api, "net/minecraft/core/RegistrySetBuilder.java", """
            package net.minecraft.core;
            public class RegistrySetBuilder {
                public <T> RegistrySetBuilder add(net.minecraft.resources.ResourceKey<? extends Registry<T>> key, RegistryBootstrap<T> bootstrap) { return this; }
                public interface RegistryBootstrap<T> { void run(net.minecraft.data.worldgen.BootstrapContext<T> context); }
            }
        """.trimIndent())
    }

    private fun apiPass(source: Path, api: Path, sourceRoot: String, mixins: com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins,
                        types: Neo2612DimensionTypes = Neo2612DimensionTypes()): com.modporter.core.pipeline.PassResult {
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver()
        val config = com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api, config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(source.resolve(sourceRoot), config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver())
        return com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins, dimensionTypes = types).apply(source)
    }

    /** A Registrate-style bootstrap lambda registering [key]'s natural type with the 1.21.1 constructor. */
    private fun bootstrapSource(namespace: String, path: String) = """
        package example;
        import java.util.OptionalLong;
        import net.minecraft.core.RegistrySetBuilder;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
        import net.minecraft.world.level.dimension.DimensionType;
        class Types {
            RegistrySetBuilder builder() {
                var key = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("$namespace", "$path"));
                return new RegistrySetBuilder().add(Registries.DIMENSION_TYPE, context -> context.register(key,
                    new DimensionType(/* fixedTime */ OptionalLong.empty(), true, false, false, /* natural */ true, 1D, true, false, -64, 384, 384, null,
                        BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0F, new DimensionType.MonsterSettings(false, true, null, 0))));
            }
        }
    """.trimIndent()

    @Test fun `a datagen natural DimensionType takes the 26_1_2 constructor with bootstrap lookups and the clock and compass mixins`() {
        val source = temp.resolve("natural").createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
        val api = temp.resolve("natural-api").also { bootstrapApi(it) }
        put(source, "src/main/java/example/Types.java", bootstrapSource("example", "natural"))
        put(source, "src/generated/resources/data/example/dimension_type/natural.json", natural)
        val mixins = com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()
        val types = Neo2612DimensionTypes()
        val result = apiPass(source, api, "src/main/java", mixins, types)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = source.resolve("src/main/java/example/Types.java").readText().replace(Regex("\\s+"), " ").replace("( ", "(")
        assertTrue("new DimensionType(false, true, false, false, 1D, -64, 384, 384, null, 0F, new DimensionType.MonsterSettings(null, 0), " +
            "net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD, net.minecraft.world.level.CardinalLighting.Type.DEFAULT, " +
            "net.minecraft.world.attribute.EnvironmentAttributeMap.builder().set(net.minecraft.world.attribute.EnvironmentAttributes.AMBIENT_SOUNDS, " +
            "net.minecraft.world.attribute.AmbientSounds.LEGACY_CAVE_SETTINGS)" in printed, printed)
        for (part in listOf(".set(net.minecraft.world.attribute.EnvironmentAttributes.BED_RULE, net.minecraft.world.attribute.BedRule.CAN_SLEEP_WHEN_DARK)",
            ".set(net.minecraft.world.attribute.EnvironmentAttributes.NETHER_PORTAL_SPAWNS_PIGLINS, true)",
            ".set(net.minecraft.world.attribute.EnvironmentAttributes.CLOUD_COLOR, -855638017)", ".set(net.minecraft.world.attribute.EnvironmentAttributes.SKY_COLOR, -8869889).build(), " +
                "context.lookup(net.minecraft.core.registries.Registries.TIMELINE).getOrThrow(net.minecraft.tags.TimelineTags.IN_OVERWORLD), " +
                "java.util.Optional.of(context.lookup(net.minecraft.core.registries.Registries.WORLD_CLOCK).getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD))))"))
            assertTrue(part in printed, "$part\n$printed")
        assertEquals(10, Regex("\\.set\\(").findAll(printed).count(), printed)
        val clock = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyNaturalClockMixin.java").readText()
        val compass = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyNaturalCompassMixin.java").readText()
        assertTrue("Set.of(\"example:natural\")" in clock && "@Mixin(Time.class)" in clock && "stack.is(Items.CLOCK)" in clock, clock)
        assertTrue("Set.of(\"example:natural\")" in compass && "CompassTarget.SPAWN" in compass && "level.getRespawnData().pos()" in compass, compass)
        assertTrue(mixins.registered(source).any { it.name == "LegacyDerivedLevelMixin" && "\"example:natural\"" in it.source })

        // The resources pass migrates the JSON only for the types those mixins cover, and declares them as client mixins.
        put(source, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\n[[mods]]\nmodId=\"example\"\n")
        val resources = Neo2612ResourcesPass(context, mixins = mixins, dimensionTypes = types).apply(source)
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        assertEquals(Json.parseToJsonElement(overworld), Json.parseToJsonElement(source.resolve("src/generated/resources/data/example/dimension_type/natural.json").readText()))
        val config = source.resolve("src/main/resources/example.modporter.mixins.json").readText()
        assertTrue("\"client\": [\"LegacyNaturalClockMixin\", \"LegacyNaturalCompassMixin\"]" in config, config)
        put(source, "src/generated/resources/data/example/dimension_type/natural.json", natural)
        val bare = Neo2612ResourcesPass(context, dimensionTypes = types).apply(source)
        assertTrue(bare.errors.any { "natural: true" in it && "LegacyNaturalClockMixin" in it }, bare.errors.joinToString())
    }

    @Test fun `a datagen natural type outside a bootstrap context or under an unproven key fails closed`() {
        val source = temp.resolve("unproven").createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
        val api = temp.resolve("unproven-api").also { bootstrapApi(it) }
        put(source, "src/main/java/example/Types.java", bootstrapSource("example", "undeclared"))
        put(source, "src/generated/resources/data/example/dimension_type/natural.json", natural)
        val error = apiPass(source, api, "src/main/java", com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()).errors.joinToString()
        assertTrue("natural: true" in error && "example:undeclared is not a natural dimension type" in error, error)
        put(source, "src/main/java/example/Types.java", """
            package example;
            import net.minecraft.world.level.dimension.*;
            class Types {
                Object type() {
                    return new DimensionType(java.util.OptionalLong.empty(), true, false, false, false, 1, false, false, 0, 256, 256, null,
                        BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.0F, new DimensionType.MonsterSettings(false, false, null, 0));
                }
            }
        """.trimIndent())
        val context = apiPass(source, api, "src/main/java", com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()).errors.joinToString()
        assertTrue("no enclosing method or lambda has a BootstrapContext parameter" in context, context)
    }

    @Test fun `a library's test mod owns its namespace's natural type, mixins and configuration`() {
        val source = temp.resolve("library").createDirectories()
        put(source, "gradle.properties", "")
        put(source, "settings.gradle", "rootProject.name = 'Registrate'\n")
        val api = temp.resolve("library-api").also { bootstrapApi(it) }
        put(source, "src/main/java/example/Library.java", "package example;\npublic class Library {}\n")
        put(source, "src/test/java/example/Types.java", bootstrapSource("testmod", "test_dimension_type"))
        put(source, "src/test/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\" #mandatory\nloaderVersion=\"[2,)\"\n[[mods]] #mandatory\nmodId=\"testmod\" #mandatory\n")
        put(source, "src/generated/resources/data/testmod/dimension_type/test_dimension_type.json", natural)
        put(source, "src/generated/resources/data/testmod/dimension/test_dimension.json", "{\"type\": \"testmod:test_dimension_type\"}")
        val mixins = com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()
        val types = Neo2612DimensionTypes()
        val result = apiPass(source, api, "src/test/java", mixins, types)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val generated = source.resolve("src/test/java/com/modporter/generated/testmod/v2612/mixin")
        assertEquals(listOf("LegacyDerivedLevelMixin.java", "LegacyNaturalClockMixin.java", "LegacyNaturalCompassMixin.java"),
            generated.listDirectoryEntries().map { it.name }.sorted())
        assertTrue("Set.of(\"testmod\")" in generated.resolve("LegacyDerivedLevelMixin.java").readText())
        assertFalse(source.resolve("src/main/java/com/modporter").exists())
        assertTrue("context.lookup(net.minecraft.core.registries.Registries.TIMELINE)" in source.resolve("src/test/java/example/Types.java").readText())

        val resources = Neo2612ResourcesPass(context, mixins = mixins, dimensionTypes = types).apply(source)
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val config = source.resolve("src/test/resources/testmod.modporter.mixins.json").readText()
        assertTrue("\"package\": \"com.modporter.generated.testmod.v2612.mixin\"" in config && "\"server\": []" in config &&
            "\"mixins\": [\"LegacyDerivedLevelMixin\"]" in config, config)
        assertTrue(source.resolve("src/test/resources/META-INF/neoforge.mods.toml").readText().endsWith("\n[[mixins]]\n    config = \"testmod.modporter.mixins.json\"\n"))
        assertFalse(source.resolve("src/main/resources").exists())
        assertEquals(Json.parseToJsonElement(overworld),
            Json.parseToJsonElement(source.resolve("src/generated/resources/data/testmod/dimension_type/test_dimension_type.json").readText()))
        assertTrue(resources.notes.any { "testmod.modporter.mixins.json" in it.text && "of the `testmod` mod (src/test)" in it.text }, resources.notes.joinToString { it.text })
    }

    @Test fun `an unanalysed project naming a level data and an inexact type fail the resources pass`() {
        val root = project("unanalysed")
        put(root, "src/main/resources/data/example/dimension_type/mirror.json", mirror)
        put(root, "src/main/java/example/Data.java", "package example;\npublic abstract class Data implements net.minecraft.world.level.storage.ServerLevelData {}\n")
        val result = Neo2612ResourcesPass(context).apply(root)
        assertTrue(result.errors.single().contains("names a level data and was not analysed"), result.errors.joinToString())
        assertEquals(mirror, root.resolve("src/main/resources/data/example/dimension_type/mirror.json").readText())
        val recorded = Neo2612DimensionTypes().also { it.levelData(root, null) }
        assertTrue(Neo2612ResourcesPass(context, dimensionTypes = recorded).apply(root).errors.isEmpty())
    }

    @Test fun `custom DimensionSpecialEffects with SkyType NONE fixed_time renderSky and rain migrates cleanly`() {
        val source = temp.resolve("custom-fx").createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
        val api = temp.resolve("custom-fx-api").also { bootstrapApi(it) }
        put(api, "net/minecraft/client/renderer/DimensionSpecialEffects.java", """
            package net.minecraft.client.renderer;
            public abstract class DimensionSpecialEffects {
                public enum SkyType { NONE, NORMAL, END }
                public DimensionSpecialEffects(float cloudLevel, boolean hasGround, SkyType skyType, boolean forceBrightLightmap, boolean constantAmbientLight) {}
                public float[] getSunriseColor(float timeOfDay, float partialTicks) { return null; }
                public net.minecraft.world.phys.Vec3 getBrightnessDependentFogColor(net.minecraft.world.phys.Vec3 color, float daylight) { return color; }
                public boolean isFoggyAt(int x, int z) { return false; }
            }
        """)
        put(api, "net/minecraft/world/phys/Vec3.java", "package net.minecraft.world.phys; public class Vec3 { public Vec3 multiply(double x, double y, double z) { return this; } }")
        put(api, "net/neoforged/neoforge/client/event/RegisterDimensionSpecialEffectsEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RegisterDimensionSpecialEffectsEvent {
                public boolean register(net.minecraft.resources.ResourceLocation id, net.minecraft.client.renderer.DimensionSpecialEffects effects) { return true; }
            }
        """)
        put(source, "src/main/java/example/CustomEffects.java", """
            package example;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            import net.minecraft.world.phys.Vec3;
            public class CustomEffects extends DimensionSpecialEffects {
                public CustomEffects(float cloudHeight, boolean placebo, SkyType fogType, boolean brightenLightMap, boolean entityLightingBottomsLit) {
                    super(cloudHeight, placebo, fogType, brightenLightMap, entityLightingBottomsLit);
                }
                @Override public float[] getSunriseColor(float daycycle, float partialTicks) { return null; }
                @Override public Vec3 getBrightnessDependentFogColor(Vec3 color, float daylight) {
                    return color.multiply(daylight * 0.94F + 0.06F, daylight * 0.94F + 0.06F, daylight * 0.91F + 0.09F);
                }
                @Override public boolean isFoggyAt(int x, int y) { return y < 0; }
                public boolean renderSky(Object level, int ticks, float partialTick, Object mvm, Object cam, Object proj, boolean foggy, Runnable setupFog) {
                    setupFog.run(); setupFog.run(); return true;
                }
                public boolean renderSnowAndRain(Object level, int ticks, float partialTick, Object lt, double x, double y, double z) { return true; }
            }
        """)
        put(source, "src/main/java/example/ClientReg.java", """
            package example;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent;
            public class ClientReg {
                static void register(RegisterDimensionSpecialEffectsEvent event) {
                    event.register(ResourceLocation.fromNamespaceAndPath("example", "renderer"),
                        new CustomEffects(128.0F, false, DimensionSpecialEffects.SkyType.NONE, false, false));
                }
            }
        """)
        val customJson = natural.replace("\"effects\": \"minecraft:overworld\"", "\"effects\": \"example:renderer\",\n  \"fixed_time\": 13000")
        put(source, "src/generated/resources/data/example/dimension_type/custom.json", customJson)
        put(source, "src/main/java/example/Types.java", bootstrapSource("example", "custom")
            .replace("BuiltinDimensionTypes.OVERWORLD_EFFECTS", "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(\"example\", \"renderer\")")
            .replace("OptionalLong.empty()", "java.util.OptionalLong.of(13000L)"))
        put(source, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\n[[mods]]\nmodId=\"example\"\n")
        val mixins = com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()
        val dimTypes = Neo2612DimensionTypes()
        val apiResult = apiPass(source, api, "src/main/java", mixins, dimTypes)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())
        val typesJava = source.resolve("src/main/java/example/Types.java").readText()
        assertTrue("NeoForgeEnvironmentAttributes.CUSTOM_SKYBOX" in typesJava && "NeoForgeEnvironmentAttributes.CUSTOM_WEATHER_EFFECTS" in typesJava, typesJava)
        val resResult = Neo2612ResourcesPass(context, mixins = mixins, dimensionTypes = dimTypes).apply(source)
        assertTrue(resResult.errors.isEmpty(), resResult.errors.joinToString())
        val migrated = Json.parseToJsonElement(source.resolve("src/generated/resources/data/example/dimension_type/custom.json").readText()).jsonObject
        val attrs = migrated["attributes"]!!.jsonObject
        assertEquals("example:renderer", attrs["neoforge:custom_skybox"]?.jsonPrimitive?.content)
        assertEquals("example:renderer", attrs["neoforge:custom_weather_effects"]?.jsonPrimitive?.content)
        assertEquals("none", migrated["skybox"]?.jsonPrimitive?.content)

        // An effects class overriding adjustLightmapColors still fails closed.
        val lightmapSource = temp.resolve("custom-fx-lightmap").createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
        put(lightmapSource, "src/main/java/example/CustomEffects.java", """
            package example;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            import net.minecraft.world.phys.Vec3;
            public class CustomEffects extends DimensionSpecialEffects {
                public CustomEffects(float cloudHeight, boolean placebo, SkyType fogType, boolean brightenLightMap, boolean entityLightingBottomsLit) {
                    super(cloudHeight, placebo, fogType, brightenLightMap, entityLightingBottomsLit);
                }
                @Override public float[] getSunriseColor(float daycycle, float partialTicks) { return null; }
                @Override public Vec3 getBrightnessDependentFogColor(Vec3 color, float daylight) {
                    return color.multiply(daylight * 0.94F + 0.06F, daylight * 0.94F + 0.06F, daylight * 0.91F + 0.09F);
                }
                public void adjustLightmapColors(Object a, float b, float c, float d, float e, Object f) {}
                @Override public boolean isFoggyAt(int x, int y) { return y < 0; }
                public boolean renderSky(Object level, int ticks, float partialTick, Object mvm, Object cam, Object proj, boolean foggy, Runnable setupFog) {
                    setupFog.run(); setupFog.run(); return true;
                }
                public boolean renderSnowAndRain(Object level, int ticks, float partialTick, Object lt, double x, double y, double z) { return true; }
            }
        """)
        put(lightmapSource, "src/main/java/example/ClientReg.java", """
            package example;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent;
            public class ClientReg {
                static void register(RegisterDimensionSpecialEffectsEvent event) {
                    event.register(ResourceLocation.fromNamespaceAndPath("example", "renderer"),
                        new CustomEffects(128.0F, false, DimensionSpecialEffects.SkyType.NONE, false, false));
                }
            }
        """)
        put(lightmapSource, "src/generated/resources/data/example/dimension_type/custom.json", customJson)
        put(lightmapSource, "src/main/java/example/Types.java", bootstrapSource("example", "custom")
            .replace("BuiltinDimensionTypes.OVERWORLD_EFFECTS", "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(\"example\", \"renderer\")")
            .replace("OptionalLong.empty()", "java.util.OptionalLong.of(13000L)"))
        val lightmapDimTypes = Neo2612DimensionTypes()
        val lightmapApi = apiPass(lightmapSource, api, "src/main/java", com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins(), lightmapDimTypes)
        assertTrue(lightmapApi.errors.any { "adjustLightmapColors" in it }, lightmapApi.errors.joinToString())
    }
}
