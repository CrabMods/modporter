package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612WorldgenData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Neo2612WorldgenDataTest {
    @TempDir lateinit var root: Path

    @Test fun `custom feature data follows the codec supplied to its registered feature constructor`() {
        root.resolve("gradle.properties").writeText("mod_id=example")
        val java = root.resolve("src/main/java/example").createDirectories()
        java.resolve("Identity.java").writeText("""package example; class Identity { static final String ID = "example"; }""")
        java.resolve("Features.java").writeText("""
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.level.levelgen.feature.configurations.*;
            import net.neoforged.neoforge.registries.DeferredRegister;
            class Features {
                static final DeferredRegister<Feature<?>> REG = DeferredRegister.create(Registries.FEATURE, Identity.ID);
                static final Object DISK = REG.register("plain_disk", () -> new ExampleDisk(DiskConfiguration.CODEC));
                static final Object MUSHROOM = REG.register("mushroom", () -> new Mushroom(HugeMushroomFeatureConfiguration.CODEC));
            }
        """.trimIndent())
        val codecs = Neo2612WorldgenData.featureCodecs(root)
        assertEquals(mapOf(
            "example:plain_disk" to "DiskConfiguration", "example:mushroom" to "HugeMushroomFeatureConfiguration"
        ), codecs)
        val source = Json.parseToJsonElement("""{"type":"example:plain_disk","config":
            {"state_provider":{"fallback":{"type":"minecraft:simple_state_provider","state":{"Name":"minecraft:mycelium"}},"rules":[]}}}
        """)
        val migrated = Neo2612WorldgenData.feature(source, "configured_feature/disk.json", false, codecs)
        val provider = migrated.jsonObject.getValue("config").jsonObject.getValue("state_provider").jsonObject
        assertEquals(Json.parseToJsonElement(""""minecraft:rule_based_state_provider""""), provider["type"])
        assertEquals(source.jsonObject.getValue("config").jsonObject.getValue("state_provider").jsonObject, JsonObject(provider - "type"))
    }

    @Test fun `biome preserves the air carver and moves visual and audio effects`() {
        val source = Json.parseToJsonElement("""
            {"carvers":{"air":["example:cave"]},"effects":{
                "fog_color":16,"water_color":128,"particle":{"options":{"type":"minecraft:ash"},"probability":0.01},
                "mood_sound":{"sound":"minecraft:ambient.cave","tick_delay":6000,"block_search_extent":8,"offset":2},
                "music":{"sound":"example:music","min_delay":10,"max_delay":20,"replace_current_music":true}
            }}
        """).jsonObject
        val expected = Json.parseToJsonElement("""
            {"carvers":["example:cave"],"effects":{"water_color":"#000080"},"attributes":{
                "minecraft:visual/fog_color":"#000010",
                "minecraft:visual/ambient_particles":[{"particle":{"type":"minecraft:ash"},"probability":0.01}],
                "minecraft:audio/ambient_sounds":{"mood":{"sound":"minecraft:ambient.cave","tick_delay":6000,"block_search_extent":8,"offset":2}},
                "minecraft:audio/background_music":{"default":{"sound":"example:music","min_delay":10,"max_delay":20,"replace_current_music":true}}
            }}
        """).jsonObject
        assertEquals(expected, Neo2612WorldgenData.biome(source, "biome/forest.json"))
        assertEquals(expected, Neo2612WorldgenData.biome(expected, "biome/forest.json"))
        val liquid = Json.parseToJsonElement("""{"carvers":{"liquid":"example:carver"}}""").jsonObject
        assertFailsWith<IllegalArgumentException> { Neo2612WorldgenData.biome(liquid, "biome/unsupported.json") }
    }

    @Test fun `placed grass and tree dirt follow the target configured feature codecs`() {
        val grass = Json.parseToJsonElement("""{"feature":"minecraft:single_piece_of_grass","placement":[]}""")
        val renamed = Json.parseToJsonElement("""{"feature":"minecraft:grass","placement":[]}""")
        assertEquals(renamed, Neo2612WorldgenData.feature(grass, "placed_feature/grass.json", false))
        assertEquals(grass, Neo2612WorldgenData.feature(grass, "placed_feature/grass.json", true))
        val tree = Json.parseToJsonElement("""
            {"type":"minecraft:tree","config":{"force_dirt":true,
                "dirt_provider":{"type":"minecraft:simple_state_provider","state":{"Name":"minecraft:podzol"}}}}
        """)
        val expected = Json.parseToJsonElement("""
            {"type":"minecraft:tree","config":{
                "below_trunk_provider":{"type":"minecraft:simple_state_provider","state":{"Name":"minecraft:podzol"}}}}
        """)
        assertEquals(expected, Neo2612WorldgenData.feature(tree, "configured_feature/tree.json", false))
        assertEquals(expected, Neo2612WorldgenData.feature(expected, "configured_feature/tree.json", false))
    }
}
