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

    @Test
    fun `migrates Kotlin DSL build, RegistryKeys, TagKey, Packet, Material predicates, JOML RotationAxis, and Entity bare world`() {
        val proj = tempDir.resolve("wave1-kts")
        val javaDir = proj.resolve("src/main/java")
        val resDir = proj.resolve("src/main/resources")
        Files.createDirectories(javaDir.resolve("com/demo"))
        Files.createDirectories(resDir)
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.6-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            """
            loom_version=1.1-SNAPSHOT
            minecraft_version=1.19.2
            yarn_mappings=1.19.2+build.28
            loader_version=0.14.14
            fabric_version=0.75.1+1.19.2
            """.trimIndent() + "\n"
        )
        proj.resolve("settings.gradle.kts").writeText(
            """
            pluginManagement {
                repositories {
                    jcenter()
                    gradlePluginPortal()
                }
                plugins {
                    id("fabric-loom") version settings["loom_version"]
                }
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("fabric-loom")
            }
            dependencies {
                minecraft("com.mojang:minecraft:${'$'}{project["minecraft_version"]}")
                mappings("net.fabricmc:yarn:${'$'}{project["yarn_mappings"]}:v2")
                modImplementation("net.fabricmc:fabric-loader:${'$'}{project["loader_version"]}")
                modImplementation("net.fabricmc.fabric-api:fabric-api:${'$'}{project["fabric_version"]}")
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "wave1demo",
              "version": "1.0.0",
              "depends": { "fabricloader": ">=0.14.14", "minecraft": "1.19.x" }
            }
            """.trimIndent() + "\n"
        )
        javaDir.resolve("com/demo/Wave1Demo.java").writeText(
            """
            package com.demo;
            import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockState;
            import net.minecraft.block.MapColor;
            import net.minecraft.block.Material;
            import net.minecraft.block.OreBlock;
            import net.minecraft.block.entity.BlockEntity;
            import net.minecraft.entity.Entity;
            import net.minecraft.network.Packet;
            import net.minecraft.tag.BlockTags;
            import net.minecraft.tag.TagKey;
            import net.minecraft.util.math.Vec3f;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.registry.RegistryEntry;
            import net.minecraft.util.registry.RegistryKey;

            public class Wave1Demo {
                public static final Block CUSTOM_ORE = new OreBlock(FabricBlockSettings.of(Material.STONE, MapColor.DEEPSLATE_GRAY));
                public static final TagKey<Block> LOGS = BlockTags.LOGS;

                public Object check(BlockState state, Packet<?> pkt, RegistryEntry<Block> entry) {
                    boolean a = state.getMaterial().isLiquid();
                    boolean b = state.getMaterial() == Material.AIR;
                    Object q = Vec3f.POSITIVE_Y.getDegreesQuaternion(90f);
                    RegistryKey<?> key = Registry.BIOME_KEY;
                    return a && b ? q : key;
                }

                public static abstract class CustomMob extends Entity {
                    public boolean checkOwnWorld() {
                        return world.isClient();
                    }
                    public boolean checkShadowedParam(Object world) {
                        return world != null;
                    }
                }

                public static abstract class CustomBe extends BlockEntity {
                    public Object checkBeWorld() {
                        return world;
                    }
                }
            }
            """.trimIndent() + "\n"
        )

        val sdk = Fabric1192SdkContext(null)
        val buildRes = Fabric1192GradleBuildPass(sdk).apply(proj)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val propsOut = proj.resolve("gradle.properties").readText()
        assertTrue(propsOut.contains("loom_version=1.8.13"), propsOut)
        assertTrue(propsOut.contains("minecraft_version=1.20.1"), propsOut)
        val settingsOut = proj.resolve("settings.gradle.kts").readText()
        assertFalse(settingsOut.contains("jcenter()"), settingsOut)
        assertTrue(settingsOut.contains("mavenCentral()"), settingsOut)

        val javaOut = javaDir.resolve("com/demo/Wave1Demo.java").readText()
        assertTrue(javaOut.contains("new ExperienceDroppingBlock(FabricBlockSettings.create().mapColor(MapColor.DEEPSLATE_GRAY))"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.tag.BlockTags;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.tag.TagKey;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.network.packet.Packet;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.RegistryKeys;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.entry.RegistryEntry;"), javaOut)
        assertTrue(javaOut.contains("state.isLiquid()"), javaOut)
        assertTrue(javaOut.contains("state.isAir()"), javaOut)
        assertTrue(javaOut.contains("RotationAxis.POSITIVE_Y.rotationDegrees(90f)"), javaOut)
        assertTrue(javaOut.contains("RegistryKeys.BIOME"), javaOut)
        assertTrue(javaOut.contains("return this.getWorld().isClient();"), javaOut)
        assertTrue(javaOut.contains("return world != null;"), javaOut)
        assertTrue(javaOut.contains("return world;"), javaOut)
        assertFalse(javaOut.contains("net.minecraft.util.registry."), javaOut)
        assertFalse(javaOut.contains("net.minecraft.tag."), javaOut)
        assertFalse(javaOut.contains("net.minecraft.block.Material"), javaOut)
        assertFalse(javaOut.contains("net.minecraft.util.math.Vec3f"), javaOut)
    }

    @Test
    fun `preserves multiline plugins block and migrates AbstractButtonBlock and FabricItemGroupBuilder`() {
        val proj = tempDir.resolve("wave2a-itemgroup")
        writeProject(
            proj,
            mapOf(
                "com/demo/DemoGroups.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
                    import net.minecraft.block.AbstractButtonBlock;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.Identifier;
                    public class DemoGroups {
                        public static final ItemGroup CUSTOM = FabricItemGroupBuilder.build(
                            new Identifier("demo1192", "main"),
                            () -> new ItemStack(DEMO_ITEM)
                        );
                        public static final Item DEMO_ITEM = new Item(new Item.Settings().group(CUSTOM));
                        public static final Item COMBAT_ITEM = new Item(new Item.Settings().group(ItemGroup.COMBAT));
                        public boolean isButton(Object o) {
                            return o instanceof AbstractButtonBlock;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        // Overwrite build.gradle with multiline plugins block matching real mods
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '0.12-SNAPSHOT'
                id 'maven-publish'
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            """.trimIndent() + "\n"
        )
        val sdk = Fabric1192SdkContext(null)
        val buildRes = Fabric1192GradleBuildPass(sdk).apply(proj)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val buildOut = proj.resolve("build.gradle").readText()
        assertTrue(buildOut.contains("id 'fabric-loom' version '1.8.13'\n    id 'maven-publish'") ||
            buildOut.contains("id 'fabric-loom' version '1.8.13'\r\n    id 'maven-publish'"), buildOut)

        val javaOut = proj.resolve("src/main/java/com/demo/DemoGroups.java").readText()
        assertTrue(javaOut.contains("ModPorterItemGroupBridge.build("), javaOut)
        assertTrue(javaOut.contains("ModPorterItemGroupBridge.track(CUSTOM, new Item(new Item.Settings()))"), javaOut)
        assertTrue(javaOut.contains("ModPorterItemGroupBridge.track(ItemGroups.COMBAT, new Item(new Item.Settings()))"), javaOut)
        assertTrue(javaOut.contains("o instanceof ButtonBlock"), javaOut)
        assertFalse(javaOut.contains("FabricItemGroupBuilder"), javaOut)
        assertFalse(javaOut.contains("AbstractButtonBlock"), javaOut)

        val bridgeFile = proj.resolve("src/main/java/com/demo/ModPorterItemGroupBridge.java")
        assertTrue(Files.isRegularFile(bridgeFile), "Expected generated ModPorterItemGroupBridge.java")
        assertTrue(bridgeFile.readText().contains("FabricItemGroup.builder()"))
    }
}
