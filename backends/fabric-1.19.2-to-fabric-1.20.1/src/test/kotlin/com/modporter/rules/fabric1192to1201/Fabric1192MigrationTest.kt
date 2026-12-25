package com.modporter.rules.fabric1192to1201

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric1192MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeProject(
        root: Path,
        javaFiles: Map<String, String>,
        mappingsLine: String = """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
        extraResources: Map<String, String> = emptyMap(),
    ) {
        val javaDir = root.resolve("src/main/java")
        val resDir = root.resolve("src/main/resources")
        Files.createDirectories(javaDir)
        Files.createDirectories(resDir)
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.6-bin.zip\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.19.2
            yarn_mappings=1.19.2+build.28
            loader_version=0.14.10
            fabric_version=0.77.0+1.19.2
            """.trimIndent() + "\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.0-SNAPSHOT'
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                $mappingsLine
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "demo1192",
              "version": "1.0.0",
              "depends": { "fabricloader": ">=0.14.10", "minecraft": "~1.19.2" }
            }
            """.trimIndent() + "\n"
        )
        for ((rel, body) in javaFiles) {
            val target = javaDir.resolve(rel)
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
        for ((rel, body) in extraResources) {
            val target = resDir.resolve(rel)
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    @Test
    fun `migrates registry moves, Material to MapColor, JOML math, Entity getWorld, and resources`() {
        val proj = tempDir.resolve("positive")
        writeProject(
            proj,
            mapOf(
                "com/demo/DemoMod.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Material;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.Vec3f;
                    import net.minecraft.util.registry.Registry;
                    public class DemoMod {
                        public static final Block DEMO = new Block(FabricBlockSettings.of(Material.STONE));
                        public static final Vec3f AXIS = new Vec3f(0, 1, 0);
                        public void init() {
                            Registry.register(Registry.BLOCK, new Identifier("demo1192", "demo"), DEMO);
                        }
                        public boolean isClient(Entity e) {
                            return e.world.isClient();
                        }
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":9,"description":"demo"}}""",
                "data/demo1192/recipes/upgrade.json" to """{"type":"minecraft:smithing","base":{"item":"minecraft:diamond_sword"},"addition":{"item":"minecraft:netherite_ingot"},"result":{"item":"minecraft:netherite_sword"}}""",
                "data/demo1192/loot_tables/blocks/demo.json" to """{"pools":[{"conditions":[{"condition":"minecraft:alternative","terms":[]}]}]}""",
                "data/demo1192/functions/sun.mcfunction" to "weather clear 0\nweather rain 60\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val buildRes = Fabric1192GradleBuildPass(sdk).apply(proj)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val javaOut = proj.resolve("src/main/java/com/demo/DemoMod.java").readText()
        assertTrue(javaOut.contains("FabricBlockSettings.create().mapColor(MapColor.STONE_GRAY)"), javaOut)
        assertTrue(javaOut.contains("Registries.BLOCK"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.Registry;"), javaOut)
        assertTrue(javaOut.contains("import org.joml.Vector3f;"), javaOut)
        assertTrue(javaOut.contains("Vector3f AXIS"), javaOut)
        assertTrue(javaOut.contains("e.getWorld().isClient()"), javaOut)
        assertFalse(javaOut.contains("net.minecraft.util.registry.Registry"), javaOut)
        assertFalse(javaOut.contains("net.minecraft.block.Material"), javaOut)

        assertTrue(proj.resolve("src/main/resources/pack.mcmeta").readText().contains("\"pack_format\": 15"))
        assertTrue(proj.resolve("src/main/resources/data/demo1192/recipes/upgrade.json").readText().contains("minecraft:smithing_transform"))
        assertTrue(proj.resolve("src/main/resources/data/demo1192/loot_tables/blocks/demo.json").readText().contains("minecraft:any_of"))
        assertTrue(proj.resolve("src/main/resources/data/demo1192/functions/sun.mcfunction").readText().contains("weather rain 60s"))
    }

    @Test
    fun `preserves shadowed types and unrelated symbols`() {
        val proj = tempDir.resolve("shadow")
        writeProject(
            proj,
            mapOf(
                "com/demo/ShadowGuard.java" to """
                    package com.demo;
                    public class ShadowGuard {
                        static class Material {
                            static final String STONE = "user-stone";
                        }
                        static class Registry {
                            static final String BLOCK = "user-block";
                        }
                        static class Holder {
                            String world = "my-world";
                        }
                        public String test(Holder h) {
                            return Material.STONE + ":" + Registry.BLOCK + ":" + h.world;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(apiRes.changes.isEmpty(), "Expected zero changes on shadowed user types, got: ${apiRes.changes}")
        assertTrue(apiRes.refusals.isEmpty())
    }

    @Test
    fun `refuses official Mojang mappings and ambiguous mappings`() {
        val official = tempDir.resolve("official")
        writeProject(official, emptyMap(), mappingsLine = "mappings loom.officialMojangMappings()")
        val officialRes = Fabric1192GradleBuildPass(Fabric1192SdkContext(null)).apply(official)
        assertEquals(1, officialRes.refusals.size)

        val ambiguous = tempDir.resolve("ambiguous")
        writeProject(
            ambiguous,
            emptyMap(),
            mappingsLine = "mappings \"net.fabricmc:yarn:1.19.2+build.28:v2\"\n    mappings loom.officialMojangMappings()",
        )
        val ambRes = Fabric1192GradleBuildPass(Fabric1192SdkContext(null)).apply(ambiguous)
        assertEquals(1, ambRes.refusals.size)
    }

    @Test
    fun `refuses unknown Material constant and pack overlays`() {
        val proj = tempDir.resolve("refuse")
        writeProject(
            proj,
            mapOf(
                "com/demo/CustomMat.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Material;
                    public class CustomMat {
                        Object s = FabricBlockSettings.of(Material.UNKNOWN_CUSTOM);
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":9},"overlays":{"entries":[]}}""",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.any { it.ruleId == "fabric1192.material-to-mapcolor" })
        assertTrue(resRes.refusals.any { it.ruleId == "fabric1192.pack-mcmeta" })
    }
}
