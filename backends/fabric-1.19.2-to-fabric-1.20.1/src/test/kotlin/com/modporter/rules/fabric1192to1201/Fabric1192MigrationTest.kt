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

    @Test
    fun `migrates wildcard JOML imports, EntityDamageSource, EntityPredicate Extended, and DrawableHelper to DrawContext`() {
        val proj = tempDir.resolve("wave2b-rules")
        writeProject(
            proj,
            mapOf(
                "com/demo/WildcardMathAndDamage.java" to """
                    package com.demo;
                    import net.minecraft.entity.damage.EntityDamageSource;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.predicate.entity.EntityPredicate;
                    import net.minecraft.util.math.*;
                    public class WildcardMathAndDamage {
                        public static EntityDamageSource make(PlayerEntity p) {
                            return new EntityDamageSource("custom", p);
                        }
                        public static EntityPredicate.Extended anyPred() {
                            return EntityPredicate.Extended.ofLegacy(EntityPredicate.ANY);
                        }
                        public void useMath(Matrix4f mat, Vec3f vec) {
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/DemoScreen.java" to """
                    package com.demo;
                    import net.minecraft.client.gui.DrawableHelper;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.client.gui.widget.ButtonWidget;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.text.Text;
                    public class DemoScreen extends Screen {
                        protected DemoScreen(Text title) { super(title); }
                        public ButtonWidget makeBtn() {
                            return new ButtonWidget(10, 20, 100, 20, Text.literal("OK"), b -> {});
                        }
                        @Override
                        public void render(MatrixStack matrices, int mouseX, int mouseY, float delta) {
                            matrices.push();
                            DrawableHelper.fill(matrices, 0, 0, 10, 10, 0xFF000000);
                            this.textRenderer.draw(matrices, "hi", 5, 5, 0xFFFFFF);
                            matrices.pop();
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val dmgOut = proj.resolve("src/main/java/com/demo/WildcardMathAndDamage.java").readText()
        assertTrue(dmgOut.contains("public static DamageSource make(PlayerEntity p)"), dmgOut)
        assertTrue(dmgOut.contains("new DamageSource(RegistryEntry.of(new DamageType(\"custom\", 0.1f)), p)"), dmgOut)
        assertTrue(dmgOut.contains("public static LootContextPredicate anyPred()"), dmgOut)
        assertTrue(dmgOut.contains("return LootContextPredicate.EMPTY;"), dmgOut)
        assertTrue(dmgOut.contains("import org.joml.Matrix4f;"), dmgOut)
        assertTrue(dmgOut.contains("import org.joml.Vector3f;"), dmgOut)
        assertTrue(dmgOut.contains("useMath(Matrix4f mat, Vector3f vec)"), dmgOut)
        assertFalse(dmgOut.contains("EntityDamageSource"), dmgOut)

        val scrOut = proj.resolve("src/main/java/com/demo/DemoScreen.java").readText()
        assertTrue(scrOut.contains("ButtonWidget.builder(Text.literal(\"OK\"), b -> {"), scrOut)
        assertTrue(scrOut.contains(".dimensions(10, 20, 100, 20).build()"), scrOut)
        assertTrue(scrOut.contains("public void render(DrawContext matrices, int mouseX, int mouseY, float delta)"), scrOut)
        assertTrue(scrOut.contains("matrices.getMatrices().push();"), scrOut)
        assertTrue(scrOut.contains("matrices.fill(0, 0, 10, 10, 0xFF000000);"), scrOut)
        assertTrue(scrOut.contains("matrices.drawText(this.textRenderer, \"hi\", (int) (5), (int) (5), 0xFFFFFF, false);"), scrOut)
        assertFalse(scrOut.contains("DrawableHelper"), scrOut)
    }

    @Test
    fun `migrates Wave 3 APIs SoundEvent, BlockPos ofFloored, DamageSources, createSpawnPacket, ModelTransformationMode, MathHelper, lambda Entity world, and ServerPlayerEntity`() {
        val proj = tempDir.resolve("wave3-apis")
        writeProject(
            proj,
            mapOf(
                "com/demo/SlashBase.java" to """
                    package com.demo;
                    import net.minecraft.entity.LivingEntity;
                    public class SlashBase {
                        public interface HitAction {
                            void run(LivingEntity target);
                        }
                        public SlashBase(HitAction action) {}
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave3Mod.java" to """
                    package com.demo;
                    import javax.annotation.Nullable;
                    import net.fabricmc.fabric.api.item.v1.FabricItemSettings;
                    import net.minecraft.client.Keyboard;
                    import net.minecraft.client.gui.widget.ButtonWidget;
                    import net.minecraft.client.gui.widget.EntryListWidget;
                    import net.minecraft.client.render.model.json.ModelTransformation;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.Packet;
                    import net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket;
                    import net.minecraft.network.packet.s2c.play.EntityTrackerUpdateS2CPacket;
                    import net.minecraft.network.packet.s2c.play.PlayerListS2CPacket;
                    import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.minecraft.server.network.ServerPlayNetworkHandler;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.sound.SoundEvent;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.MathHelper;
                    import net.minecraft.util.math.Vec3d;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import static net.minecraft.network.packet.s2c.play.PlayerListS2CPacket.Action.REMOVE_PLAYER;

                    public class Wave3Mod extends SlashBase {
                        public static final SoundEvent SWOOSH = new SoundEvent(new Identifier("demo1192", "swoosh"));
                        public static final CustomItem CUSTOM = new CustomItem();

                        public static class CustomItem extends Item {
                            public CustomItem() {
                                super(new FabricItemSettings().group(ItemGroup.TOOLS).maxCount(1));
                            }
                        }

                        public Wave3Mod() {
                            super(target -> {
                                boolean c = target.world.isClient();
                            });
                        }

                        @Nullable
                        public Object misc(
                            PlayerEntity player,
                            ServerPlayerEntity sp,
                            ServerCommandSource src,
                            ServerPlayNetworkHandler handler,
                            EntitySpawnS2CPacket spawnPkt,
                            Vec3d pos,
                            ItemStack stack,
                            Keyboard kb,
                            float f
                        ) {
                            BlockPos bp1 = new BlockPos(pos);
                            BlockPos bp2 = new BlockPos(1.5, 2.0, 3.5);
                            BlockPos bpInt = new BlockPos(1, 2, 3);
                            float inv = MathHelper.fastInverseSqrt(f);
                            ItemStack proj = player.getArrowType(stack);
                            player.damage(DamageSource.MAGIC, 2f);
                            player.damage(DamageSource.player(player), 4f);
                            src.sendFeedback(Text.literal("ok"), false);
                            Object addr = handler.connection.getAddress();
                            Object et = spawnPkt.getEntityTypeId();
                            Object sw = sp.getWorld();
                            Object mode = ModelTransformation.Mode.GROUND;
                            Object flagCls = PlayerPositionLookS2CPacket.Flag.class;
                            RenderSystem.disableTexture();
                            kb.setRepeatEvents(true);
                            return new EntityTrackerUpdateS2CPacket(1, player.getDataTracker(), true);
                        }

                        public static abstract class CustomEntity extends Entity {
                            @Override
                            public Packet<?> createSpawnPacket() {
                                return new EntitySpawnS2CPacket(this);
                            }
                        }

                        public static class CustomServerPlayer extends ServerPlayerEntity {
                            private final PlayerListS2CPacket removePkt;
                            public CustomServerPlayer(MinecraftServer srv, ServerWorld w, com.mojang.authlib.GameProfile prof) {
                                super(srv, w, prof, null);
                                this.removePkt = new PlayerListS2CPacket(REMOVE_PLAYER, this);
                            }
                        }

                        public static class CustomBtn extends ButtonWidget {
                            public CustomBtn(int x, int y, int w, int h, Text msg, PressAction onPress) {
                                super(x, y, w, h, msg, onPress);
                            }
                            @Override
                            public void render(MatrixStack ms, int mx, int my, float delta) {
                                int px = x + y;
                                x = px;
                            }
                        }

                        public static class CustomEntry extends EntryListWidget.Entry<CustomEntry> {
                            @Override
                            public void render(MatrixStack ms, int i, int y, int x, int w, int h, int mx, int my, boolean hov, float d) {}
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val out = proj.resolve("src/main/java/com/demo/Wave3Mod.java").readText()
        assertTrue(out.contains("import org.jetbrains.annotations.Nullable;"), out)
        assertFalse(out.contains("javax.annotation.Nullable"), out)
        assertTrue(out.contains("SoundEvent.of(new Identifier(\"demo1192\", \"swoosh\"))"), out)
        assertTrue(out.contains("ModPorterItemGroupBridge.track(net.minecraft.item.ItemGroups.TOOLS, new CustomItem())"), out)
        assertTrue(out.contains("super(new FabricItemSettings().maxCount(1))"), out)
        assertTrue(out.contains("target.getWorld().isClient()"), out)
        assertTrue(out.contains("BlockPos.ofFloored(pos)"), out)
        assertTrue(out.contains("BlockPos.ofFloored(1.5, 2.0, 3.5)"), out)
        assertTrue(out.contains("new BlockPos(1, 2, 3)"), out)
        assertTrue(out.contains("MathHelper.inverseSqrt(f)"), out)
        assertTrue(out.contains("player.getProjectileType(stack)"), out)
        assertTrue(out.contains("player.getDamageSources().magic()"), out)
        assertTrue(out.contains("player.getDamageSources().playerAttack(player)"), out)
        assertTrue(out.contains("src.sendFeedback(() -> Text.literal(\"ok\"), false)"), out)
        assertTrue(out.contains("handler.getConnectionAddress()"), out)
        assertTrue(out.contains("spawnPkt.getEntityType()"), out)
        assertTrue(out.contains("sp.getServerWorld()"), out)
        assertTrue(out.contains("ModelTransformationMode.GROUND"), out)
        assertTrue(out.contains("PositionFlag.class"), out)
        assertFalse(out.contains("disableTexture"), out)
        assertFalse(out.contains("setRepeatEvents"), out)
        assertTrue(out.contains("getChangedEntries()"), out)
        assertTrue(out.contains("public Packet<ClientPlayPacketListener> createSpawnPacket()"), out)
        assertTrue(out.contains("super(srv, w, prof);"), out)
        assertTrue(out.contains("private final Packet<?> removePkt;"), out)
        assertTrue(out.contains("new PlayerRemoveS2CPacket(java.util.List.of(this.getUuid()))"), out)
        assertTrue(out.contains("super(x, y, w, h, msg, onPress, DEFAULT_NARRATION_SUPPLIER);"), out)
        assertTrue(out.contains("int px = this.getX() + this.getY();"), out)
        assertTrue(out.contains("this.setX(px);"), out)
        assertTrue(out.contains("extends ModPorterEntryListBridge.PublicEntry<CustomEntry>"), out)
        assertTrue(out.contains("public void render(DrawContext ms, int i,"), out)
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/demo/ModPorterEntryListBridge.java")))
    }

    @Test
    fun `refuses static DamageSource without World or Entity in scope`() {
        val proj = tempDir.resolve("wave3-refuse-damage")
        writeProject(
            proj,
            mapOf(
                "com/demo/StaticDamage.java" to """
                    package com.demo;
                    import net.minecraft.entity.damage.DamageSource;
                    public class StaticDamage {
                        public static final DamageSource BAD = DamageSource.GENERIC;
                    }
                """.trimIndent() + "\n",
            ),
        )
        val apiRes = Fabric1192TypedApiPass(Fabric1192SdkContext(null)).apply(proj)
        assertTrue(
            apiRes.refusals.any { it.ruleId == "fabric1192.damage-source" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected explicit NON_LOSSLESS_FEATURE refusal, got: ${apiRes.refusals}"
        )
    }

    @Test
    fun `migrates Wave 4 APIs ItemRenderer, InGameHud Mixin + transitive DrawContext helper, Biome precipitation, StructurePlacementCalculator, Structures, LootContextParameterSet, and LoginHandler Accessor`() {
        val proj = tempDir.resolve("wave4-apis")
        writeProject(
            proj,
            mapOf(
                "com/demo/HudHelper.java" to """
                    package com.demo;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    public class HudHelper {
                        public static void drawTop(MatrixStack ms, TextRenderer tr, String s) {
                            drawLeaf(ms, tr, s);
                        }
                        public static void drawLeaf(MatrixStack ms, TextRenderer tr, String s) {
                            tr.drawWithShadow(ms, s, 1, 2, 0xFFFFFF);
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/mixin/DemoHudMixin.java" to """
                    package com.demo.mixin;
                    import com.demo.HudHelper;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.client.gui.DrawableHelper;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import net.minecraft.client.util.math.MatrixStack;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(InGameHud.class)
                    public class DemoHudMixin extends DrawableHelper {
                        @Shadow private MinecraftClient client;
                        @Inject(method = "Lnet/minecraft/client/gui/hud/InGameHud;render(Lnet/minecraft/client/util/math/MatrixStack;F)V", at = @At("RETURN"))
                        private void onRender(MatrixStack ms, float delta, CallbackInfo ci) {
                            this.fillGradient(ms, 0, 0, 10, 10, 0, 0);
                            HudHelper.drawTop(ms, client.textRenderer, "hi");
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/mixin/SpawnPktAccessor.java" to """
                    package com.demo.mixin;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(EntitySpawnS2CPacket.class)
                    public interface SpawnPktAccessor {
                        @Accessor("entityTypeId")
                        void setEntityTypeId(EntityType<?> t);
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave4Misc.java" to """
                    package com.demo;
                    import net.minecraft.client.render.VertexConsumerProvider;
                    import net.minecraft.client.render.item.ItemRenderer;
                    import net.minecraft.client.render.model.json.ModelTransformation;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.network.ServerLoginNetworkHandler;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.world.biome.Biome;
                    import net.minecraft.world.gen.chunk.placement.ConcentricRingsStructurePlacement;
                    import net.minecraft.world.gen.structure.Structure;
                    import net.minecraft.world.gen.structure.Structures;
                    import net.minecraft.util.registry.RegistryEntry;
                    public class Wave4Misc {
                        public void render(ItemRenderer ir, ItemStack s, MatrixStack ms, VertexConsumerProvider vcp) {
                            ir.renderItem(s, ModelTransformation.Mode.FIXED, 15, 0, ms, vcp, 0);
                        }
                        public Object biome(Biome b) {
                            return b.getPrecipitation();
                        }
                        public Object structures(ServerWorld world, RegistryEntry<Structure> entry, ConcentricRingsStructurePlacement p, Structure s) {
                            Object a = world.getChunkManager().getChunkGenerator().getStructurePlacement(entry, world.getChunkManager().getNoiseConfig());
                            Object b = world.getChunkManager().getChunkGenerator().getConcentricRingsStartChunks(p, world.getChunkManager().getNoiseConfig());
                            return s == Structures.STRONGHOLD ? a : b;
                        }
                        public Object loot(LootTable table, LootContext.Builder builder) {
                            return table.generateLoot(builder.build(LootContextTypes.ENTITY));
                        }
                        public Object callLoot(LootTable table, LootContext.Builder b) {
                            return loot(table, b);
                        }
                        public Object loginAddr(ServerLoginNetworkHandler handler) {
                            return handler.connection.getAddress();
                        }
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf(
                "demo1192.mixins.json" to """{"required":true,"package":"com.demo.mixin","mixins":["DemoHudMixin","SpawnPktAccessor"]}""",
            ),
        )
        // Add mixins entry to fabric.mod.json
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "demo1192",
              "version": "1.0.0",
              "mixins": ["demo1192.mixins.json"],
              "depends": { "fabricloader": ">=0.14.10", "minecraft": "~1.19.2" }
            }
            """.trimIndent() + "\n"
        )

        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val hudMixin = proj.resolve("src/main/java/com/demo/mixin/DemoHudMixin.java").readText()
        assertTrue(hudMixin.contains("Lnet/minecraft/client/gui/DrawContext;F)V"), hudMixin)
        assertTrue(hudMixin.contains("private void onRender(DrawContext ms, float delta, CallbackInfo ci)"), hudMixin)
        assertTrue(hudMixin.contains("ms.fillGradient(0, 0, 10, 10, 0, 0)"), hudMixin)

        val helper = proj.resolve("src/main/java/com/demo/HudHelper.java").readText()
        assertTrue(helper.contains("public static void drawTop(DrawContext ms, TextRenderer tr, String s)"), helper)
        assertTrue(helper.contains("public static void drawLeaf(DrawContext ms, TextRenderer tr, String s)"), helper)
        assertTrue(helper.contains("ms.drawTextWithShadow(tr, s, (int) (1), (int) (2), 0xFFFFFF)"), helper)

        val spawnAcc = proj.resolve("src/main/java/com/demo/mixin/SpawnPktAccessor.java").readText()
        assertTrue(spawnAcc.contains("@Accessor(\"entityType\")"), spawnAcc)

        val misc = proj.resolve("src/main/java/com/demo/Wave4Misc.java").readText()
        assertTrue(misc.contains("ir.renderItem(s, ModelTransformationMode.FIXED, 15, 0, ms, vcp, null, 0)"), misc)
        assertTrue(misc.contains("b.getPrecipitation(BlockPos.ORIGIN)"), misc)
        assertTrue(misc.contains("world.getChunkManager().getStructurePlacementCalculator().getPlacements(entry)"), misc)
        assertTrue(misc.contains("world.getChunkManager().getStructurePlacementCalculator().getPlacementPositions(p)"), misc)
        assertTrue(misc.contains("world.getRegistryManager().get(RegistryKeys.STRUCTURE).get(StructureKeys.STRONGHOLD)"), misc)
        assertFalse(misc.contains("net.minecraft.world.gen.structure.Structures"), misc)
        assertTrue(misc.contains("LootContextParameterSet.Builder builder"), misc)
        assertTrue(misc.contains("LootContextParameterSet.Builder b"), misc)
        assertTrue(misc.contains("((ModPorterLoginHandlerAccessor) handler).modporter\$getConnection().getAddress()"), misc)

        val genAcc = proj.resolve("src/main/java/com/demo/mixin/ModPorterLoginHandlerAccessor.java")
        assertTrue(Files.isRegularFile(genAcc), "Expected generated ModPorterLoginHandlerAccessor.java")
        assertTrue(proj.resolve("src/main/resources/demo1192.mixins.json").readText().contains("ModPorterLoginHandlerAccessor"))
    }

    @Test
    fun `migrates Wave 5 Enchantment shadow field rename, CommandContext getSource sendFeedback, Biome downfall AccessWidener, and LivingEntity dropLoot Mixin descriptor`() {
        val proj = tempDir.resolve("wave5-apis")
        writeProject(
            proj,
            mapOf(
                "com/demo/mixin/EnchMixin.java" to """
                    package com.demo.mixin;
                    import net.minecraft.enchantment.Enchantment;
                    import net.minecraft.enchantment.EnchantmentTarget;
                    import org.spongepowered.asm.mixin.Final;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(Enchantment.class)
                    public abstract class EnchMixin {
                        @Shadow @Final public EnchantmentTarget type;
                        public EnchantmentTarget read() {
                            return type != null ? this.type : null;
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/mixin/DropLootMixin.java" to """
                    package com.demo.mixin;
                    import com.demo.LootHelper;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(LivingEntity.class)
                    public abstract class DropLootMixin {
                        @Inject(method = "dropLoot", at = @At(value = "INVOKE", target = "Lnet/minecraft/loot/LootTable;generateLoot(Lnet/minecraft/loot/context/LootContext;Ljava/util/function/Consumer;)V"))
                        private void onDrop(CallbackInfo ci, LootTable table, LootContext.Builder builder) {
                            LootHelper.extra(table, builder);
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/LootHelper.java" to """
                    package com.demo;
                    import com.mojang.brigadier.context.CommandContext;
                    import net.minecraft.enchantment.Enchantment;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.minecraft.text.Text;
                    import net.minecraft.world.biome.Biome;
                    public class LootHelper {
                        public static void extra(LootTable table, LootContext.Builder builder) {
                            table.generateLoot(builder.build(LootContextTypes.ENTITY));
                        }
                        public static void cmd(CommandContext<ServerCommandSource> ctx) {
                            ctx.getSource().sendFeedback(Text.literal("done"), false);
                        }
                        public static boolean biomeAndEnch(Biome b, Enchantment e) {
                            return b.getDownfall() > 0.5f && b.hasHighHumidity() && e.type != null;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val enchOut = proj.resolve("src/main/java/com/demo/mixin/EnchMixin.java").readText()
        assertTrue(enchOut.contains("@Shadow") && enchOut.contains("public EnchantmentTarget target;"), enchOut)
        assertTrue(enchOut.contains("return target != null ? this.target : null;"), enchOut)

        val dropOut = proj.resolve("src/main/java/com/demo/mixin/DropLootMixin.java").readText()
        assertTrue(dropOut.contains("generateLoot(Lnet/minecraft/loot/context/LootContextParameterSet;JLjava/util/function/Consumer;)V"), dropOut)
        assertTrue(dropOut.contains("LootContextParameterSet.Builder builder"), dropOut)

        val helperOut = proj.resolve("src/main/java/com/demo/LootHelper.java").readText()
        assertTrue(helperOut.contains("ctx.getSource().sendFeedback(() -> Text.literal(\"done\"), false);"), helperOut)
        assertTrue(helperOut.contains("ModPorterBiomeBridge.getDownfall(b) > 0.5f"), helperOut)
        assertTrue(helperOut.contains("(ModPorterBiomeBridge.getDownfall(b) > 0.85F)"), helperOut)
        assertTrue(helperOut.contains("e.target != null"), helperOut)

        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/demo/ModPorterBiomeBridge.java")))
        val awFile = proj.resolve("src/main/resources/modporter-1192.accesswidener")
        assertTrue(Files.isRegularFile(awFile), "Expected generated modporter-1192.accesswidener")
        assertTrue(awFile.readText().contains("accessible field net/minecraft/world/biome/Biome weather Lnet/minecraft/world/biome/Biome\$Weather;"))
        assertTrue(proj.resolve("src/main/resources/fabric.mod.json").readText().contains("\"accessWidener\": \"modporter-1192.accesswidener\""))
        assertTrue(proj.resolve("build.gradle").readText().contains("accessWidenerPath = file(\"src/main/resources/modporter-1192.accesswidener\")"))
    }

    @Test
    fun `rewrites class-renames descriptors inside Mixin Inject annotations`() {
        val proj = tempDir.resolve("wave6-mixin-desc")
        writeProject(
            proj,
            mapOf(
                "com/demo/mixin/NetMixin.java" to """
                    package com.demo.mixin;
                    import net.minecraft.network.Packet;
                    import net.minecraft.server.network.ServerPlayNetworkHandler;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(ServerPlayNetworkHandler.class)
                    public abstract class NetMixin {
                        @Inject(method = "sendPacket(Lnet/minecraft/network/Packet;Lnet/minecraft/network/PacketCallbacks;)V", at = @At("HEAD"))
                        private void onSend(Packet<?> pkt, CallbackInfo ci) {}
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")
        val out = proj.resolve("src/main/java/com/demo/mixin/NetMixin.java").readText()
        assertTrue(out.contains("sendPacket(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/PacketCallbacks;)V"), out)
        assertTrue(out.contains("import net.minecraft.network.packet.Packet;"), out)
    }

    @Test
    fun `migrates Block isTranslucent, getDroppedStacks LootContextParameterSet, ItemPlacementContext getPlayerFacing, and aligns Mixin LocalCapture LVT`() {
        val proj = tempDir.resolve("wave7-block-lvt")
        writeProject(
            proj,
            mapOf(
                "com/demo/CustomFurnace.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.block.AbstractFurnaceBlock;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.item.ItemPlacementContext;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.Direction;
                    import net.minecraft.world.BlockView;
                    public abstract class CustomFurnace extends AbstractFurnaceBlock {
                        protected CustomFurnace(Settings s) { super(s); }
                        @Override
                        public List<ItemStack> getDroppedStacks(BlockState state, LootContext.Builder builder) {
                            return List.of();
                        }
                        @Override
                        public boolean isTranslucent(BlockState state, BlockView view, BlockPos pos) {
                            return true;
                        }
                        public Direction facing(ItemPlacementContext ctx) {
                            return ctx.getPlayerFacing();
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val out = proj.resolve("src/main/java/com/demo/CustomFurnace.java").readText()
        assertTrue(out.contains("getDroppedStacks(BlockState state, LootContextParameterSet.Builder builder)"), out)
        assertTrue(out.contains("public boolean isTransparent(BlockState state, BlockView view, BlockPos pos)"), out)
        assertTrue(out.contains("return ctx.getHorizontalPlayerFacing();"), out)

        // Positive LVT alignment: unique monotonic insertion gap
        val aligned = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Z", "Lnet/minecraft/util/math/Vec3d;", "D", "D", "D", "I"),
            targetLvt = listOf(
                "Z", "Lnet/minecraft/util/math/Vec3d;",
                "Lnet/minecraft/util/math/BlockPos;", "Lnet/minecraft/block/BlockState;",
                "Lnet/minecraft/util/math/Vec3d;", "Lnet/minecraft/util/math/Vec3d;", "Lnet/minecraft/util/hit/HitResult;",
                "D", "D", "D", "I",
            ),
        )
        assertTrue(aligned is Fabric1192TypedApiPass.LvtAlignment.Insert, "Expected unique insertion alignment, got: $aligned")
        assertEquals(2, aligned.insertAt)
        assertEquals(5, aligned.descriptors.size)

        // Exact prefix match: no modification
        val exact = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Lnet/minecraft/util/Identifier;", "Lnet/minecraft/loot/LootTable;"),
            targetLvt = listOf("Lnet/minecraft/util/Identifier;", "Lnet/minecraft/loot/LootTable;", "I"),
        )
        assertTrue(exact is Fabric1192TypedApiPass.LvtAlignment.ExactMatch)

        // Negative LVT alignment: ambiguous / missing local must refuse
        val broken = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Z", "I"),
            targetLvt = listOf("Z", "D", "I", "D", "I"),
        )
        assertTrue(broken is Fabric1192TypedApiPass.LvtAlignment.Incompatible, "Expected incompatible refusal for ambiguous LVT, got: $broken")
    }

    @Test
    fun `parses JVM method descriptors and aligns Mixin Inject parameter insertions while refusing drift`() {
        val targetParams = Fabric1192TypedApiPass.parseMethodParamDescriptors(
            "(Lnet/minecraft/registry/DynamicRegistryManager;Lnet/minecraft/recipe/Recipe;Lnet/minecraft/util/collection/DefaultedList;I)Z"
        )
        assertEquals(
            listOf(
                "Lnet/minecraft/registry/DynamicRegistryManager;",
                "Lnet/minecraft/recipe/Recipe;",
                "Lnet/minecraft/util/collection/DefaultedList;",
                "I",
            ),
            targetParams,
        )

        // Positive: prepended DynamicRegistryManager parameter (AbstractFurnaceBlockEntity.craftRecipe)
        val prepended = Fabric1192TypedApiPass.alignFullParamList(
            expected = listOf("Lnet/minecraft/recipe/Recipe;", "Lnet/minecraft/util/collection/DefaultedList;", "I"),
            targetParams = targetParams!!,
        )
        assertTrue(prepended is Fabric1192TypedApiPass.LvtAlignment.Insert, "Expected prepended DynamicRegistryManager insertion, got: $prepended")
        assertEquals(0, prepended.insertAt)
        assertEquals(listOf("Lnet/minecraft/registry/DynamicRegistryManager;"), prepended.descriptors)

        // Exact match: no modification
        val same = Fabric1192TypedApiPass.alignFullParamList(targetParams, targetParams)
        assertTrue(same is Fabric1192TypedApiPass.LvtAlignment.ExactMatch)

        // Negative: removed parameter must refuse
        val removed = Fabric1192TypedApiPass.alignFullParamList(
            expected = listOf("I", "Z"),
            targetParams = listOf("I"),
        )
        assertTrue(removed is Fabric1192TypedApiPass.LvtAlignment.Incompatible)

        // Negative: ambiguous duplicate parameter insertion must refuse
        val ambiguous = Fabric1192TypedApiPass.alignFullParamList(
            expected = listOf("I"),
            targetParams = listOf("I", "I"),
        )
        assertTrue(ambiguous is Fabric1192TypedApiPass.LvtAlignment.Incompatible)
    }

    @Test
    fun `migrates Wave 9 nested DrawTexture, GUI_ICONS_TEXTURE, TooltipComponent, ScreenHandler, DamageTypes, local Material, Block Settings, and LocalCapture subtype narrowing`() {
        val proj = tempDir.resolve("wave9")
        writeProject(
            proj,
            mapOf(
                "com/demo/CustomHud.java" to """
                    package com.demo;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import net.minecraft.client.gui.DrawableHelper;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import net.minecraft.client.gui.tooltip.TooltipComponent;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.render.item.ItemRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.util.Identifier;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    public class CustomHud {
                        private static final Identifier TEX = new Identifier("demo", "tex.png");
                        public static void drawHud(MatrixStack matrices, boolean flag) {
                            RenderSystem.setShaderTexture(0, TEX);
                            if (flag) {
                                DrawableHelper.drawTexture(matrices, 1, 2, 0, 0, 9, 9, 256, 256);
                            }
                            RenderSystem.setShaderTexture(0, DrawableHelper.GUI_ICONS_TEXTURE);
                        }
                        @Mixin(InGameHud.class)
                        public static class HudMixin {
                            @Inject(method = "render", at = @At("TAIL"))
                            private void onRender(MatrixStack m, float tickDelta, CallbackInfo ci) {
                                CustomHud.drawHud(m, true);
                            }
                        }
                        public static class Tip implements TooltipComponent {
                            @Override public int getHeight() { return 10; }
                            @Override public int getWidth(TextRenderer tr) { return 10; }
                            @Override
                            public void drawItems(TextRenderer tr, int x, int y, MatrixStack matrices, ItemRenderer itemRenderer, int z) {
                                RenderSystem.setShaderTexture(0, TEX);
                                DrawableHelper.drawTexture(matrices, x, y, 0, 0, 9, 9, 256, 256);
                            }
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave9Core.java" to """
                    package com.demo;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.Material;
                    import net.minecraft.client.gui.widget.TextFieldWidget;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.screen.ScreenHandler;
                    import net.minecraft.screen.ScreenHandlerType;
                    import net.minecraft.util.registry.Registry;
                    public class Wave9Core extends Block {
                        public static final ScreenHandlerType<MyHandler> TYPE = new ScreenHandlerType<>(MyHandler::new);
                        public Wave9Core() {
                            super(Settings.of(Material.STONE));
                        }
                        public boolean checkLiquid(BlockState state) {
                            Material mat = state.getMaterial();
                            return !mat.isLiquid();
                        }
                        public boolean isVoid(DamageSource src) {
                            return src == DamageSource.OUT_OF_WORLD || src.isOutOfWorld();
                        }
                        public void focus(TextFieldWidget tf, PlayerEntity p) {
                            tf.setTextFieldFocused(true);
                            p.currentScreenHandler.close(p);
                            var k1 = Registry.STRUCTURE_PROCESSOR_LIST_KEY;
                            var k2 = Registry.STRUCTURE_POOL_KEY;
                        }
                        public static class MyHandler extends ScreenHandler {
                            public MyHandler(int syncId, net.minecraft.entity.player.PlayerInventory inv) { super(TYPE, syncId); }
                            @Override public ItemStack transferSlot(PlayerEntity player, int index) { return ItemStack.EMPTY; }
                            @Override public boolean canUse(PlayerEntity player) { return true; }
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val hud = proj.resolve("src/main/java/com/demo/CustomHud.java").readText()
        assertTrue(hud.contains("public static void drawHud(DrawContext matrices, boolean flag)"), hud)
        assertTrue(hud.contains("matrices.drawTexture(TEX, 1, 2, 0, 0, 9, 9, 256, 256);"), hud)
        assertTrue(hud.contains("new Identifier(\"textures/gui/icons.png\")"), hud)
        assertTrue(hud.contains("public void drawItems(TextRenderer tr, int x, int y, DrawContext matrices)"), hud)
        assertFalse(hud.contains("DrawableHelper"), hud)

        val core = proj.resolve("src/main/java/com/demo/Wave9Core.java").readText()
        assertTrue(core.contains("Settings.create().mapColor(MapColor.STONE_GRAY)"), core)
        assertTrue(core.contains("return !state.isLiquid();"), core)
        assertFalse(core.contains("net.minecraft.block.Material"), core)
        assertTrue(core.contains("src.isOf(DamageTypes.OUT_OF_WORLD)"), core)
        assertTrue(core.contains("tf.setFocused(true);"), core)
        assertTrue(core.contains("p.currentScreenHandler.onClosed(p);"), core)
        assertTrue(core.contains("new ScreenHandlerType<>(MyHandler::new, FeatureFlags.VANILLA_FEATURES)"), core)
        assertTrue(core.contains("public ItemStack quickMove(PlayerEntity player, int index)"), core)
        assertTrue(core.contains("RegistryKeys.PROCESSOR_LIST"), core)
        assertTrue(core.contains("RegistryKeys.TEMPLATE_POOL"), core)

        // Positive LocalCapture subtype narrowing (HitResult -> BlockHitResult)
        val narrow = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Ljava/util/List;", "Lnet/minecraft/util/hit/HitResult;", "Lnet/minecraft/util/math/BlockPos;"),
            targetLvt = listOf("Ljava/util/List;", "Lnet/minecraft/util/hit/BlockHitResult;", "Lnet/minecraft/util/math/BlockPos;"),
            isStrictSubtype = { sub, sup -> sub == "Lnet/minecraft/util/hit/BlockHitResult;" && sup == "Lnet/minecraft/util/hit/HitResult;" },
        )
        assertTrue(narrow is Fabric1192TypedApiPass.LvtAlignment.Narrow, "Expected subtype narrowing, got: $narrow")
        assertEquals(mapOf(1 to "Lnet/minecraft/util/hit/BlockHitResult;"), narrow.narrowed)

        // Negative: supertype widening (BlockHitResult -> HitResult) must still refuse
        val widen = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Lnet/minecraft/util/hit/BlockHitResult;"),
            targetLvt = listOf("Lnet/minecraft/util/hit/HitResult;"),
            isStrictSubtype = { sub, sup -> sub == "Lnet/minecraft/util/hit/BlockHitResult;" && sup == "Lnet/minecraft/util/hit/HitResult;" },
        )
        assertTrue(widen is Fabric1192TypedApiPass.LvtAlignment.Incompatible, "Supertype widening must refuse: $widen")
    }

    @Test
    fun `migrates Wave 10 record accessors, ClientPlayNetworking lambdas, PlayerPublicKey ctors, FlowableFluid, WorldAccess ticks, and refuses custom DamageSource subclass`() {
        val proj = tempDir.resolve("wave10")
        writeProject(
            proj,
            mapOf(
                "com/demo/Ctx.java" to """
                    package com.demo;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    public record Ctx(ServerPlayerEntity player) {}
                """.trimIndent() + "\n",
                "com/demo/Handler.java" to """
                    package com.demo;
                    public interface Handler {
                        void accept(Ctx ctx, String arg);
                    }
                """.trimIndent() + "\n",
                "com/demo/Reg.java" to """
                    package com.demo;
                    public class Reg {
                        public static void register(String id, Handler handler) {}
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave10Uses.java" to """
                    package com.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.client.gui.widget.TextFieldWidget;
                    import net.minecraft.client.network.AbstractClientPlayerEntity;
                    import net.minecraft.client.world.ClientWorld;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.fluid.FlowableFluid;
                    import net.minecraft.fluid.Fluids;
                    import net.minecraft.network.encryption.PlayerPublicKey;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import net.minecraft.world.WorldAccess;
                    public abstract class Wave10Uses extends FlowableFluid {
                        public void registerAll() {
                            Reg.register("w", (ctx, arg) -> {
                                ServerWorld sw = ctx.player().getWorld();
                            });
                            ClientPlayNetworking.registerGlobalReceiver(new Identifier("demo", "pkt"), (client, handler, buf, sender) -> {
                                client.execute(() -> {
                                    var e = client.player.world.getEntityById(1);
                                });
                            });
                        }
                        @Override
                        protected boolean isInfinite() {
                            return false;
                        }
                        public void tickFluid(WorldAccess wa, BlockPos pos) {
                            wa.createAndScheduleFluidTick(pos, Fluids.WATER, 5);
                        }
                        public abstract static class SubPlayer extends PlayerEntity {
                            public SubPlayer(World w, BlockPos p, float y, GameProfile gp, PlayerPublicKey pk) {
                                super(w, p, y, gp, pk);
                            }
                        }
                        public abstract static class SubClientPlayer extends AbstractClientPlayerEntity {
                            public SubClientPlayer(ClientWorld w, GameProfile gp, PlayerPublicKey pk) {
                                super(w, gp, pk);
                            }
                        }
                        public static class MyScreen extends Screen {
                            int x = 10;
                            protected MyScreen() { super(Text.empty()); }
                            public void initField() {
                                new TextFieldWidget(this.textRenderer, this.x + 5, 0, 20, 10, Text.empty()) {
                                    public int innerX() { return this.x; }
                                };
                            }
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")

        val out = proj.resolve("src/main/java/com/demo/Wave10Uses.java").readText()
        assertTrue(out.contains("ServerWorld sw = ctx.player().getServerWorld();"), out)
        assertTrue(out.contains("client.player.getWorld().getEntityById(1)"), out)
        assertTrue(out.contains("protected boolean isInfinite(World world)"), out)
        assertTrue(out.contains("wa.scheduleFluidTick(pos, Fluids.WATER, 5);"), out)
        assertTrue(out.contains("super(w, p, y, gp);"), out)
        assertTrue(out.contains("super(w, gp);"), out)
        assertTrue(out.contains("this.x + 5"), "Outer Screen.x in constructor arg must NOT rewrite to getX(): $out")
        assertTrue(out.contains("return this.getX();"), "Inner TextFieldWidget.x must rewrite to getX(): $out")

        // Negative refusal: anonymous custom DamageSource(String) subclass
        val negProj = tempDir.resolve("wave10-neg-ds")
        writeProject(
            negProj,
            mapOf(
                "com/demo/CustomDs.java" to """
                    package com.demo;
                    import net.minecraft.entity.damage.DamageSource;
                    public class CustomDs {
                        public static final DamageSource CUSTOM = new DamageSource("custom") {
                            @Override public boolean bypassesArmor() { return true; }
                        };
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negRes = Fabric1192TypedApiPass(sdk).apply(negProj)
        assertTrue(
            negRes.refusals.any { it.ruleId == "fabric1192.damage-source" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal on anonymous custom DamageSource(String) subclass, got: ${negRes.refusals}",
        )
    }

    @Test
    fun `migrates Wave 11 SoundEvents Reference unwrap, PlaySoundS2CPacket entry wrap, ServerPlayerEntity mixin cast, ChunkLevelType, and retired Ladysnake repo URL`() {
        val proj = tempDir.resolve("wave11")
        writeProject(
            proj,
            mapOf(
                "com/demo/Wave11Sound.java" to """
                    package com.demo;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ChunkHolder;
                    import net.minecraft.sound.SoundCategory;
                    import net.minecraft.sound.SoundEvent;
                    import net.minecraft.sound.SoundEvents;
                    import org.spongepowered.asm.mixin.Mixin;
                    public class Wave11Sound {
                        void play(SoundEvent event) {
                            play(SoundEvents.UI_BUTTON_CLICK);
                            play(SoundEvents.BLOCK_NOTE_BLOCK_HAT);
                            var p = new PlaySoundS2CPacket(event, SoundCategory.MASTER, 0, 0, 0, 1f, 1f, 0L);
                        }
                        boolean checkLevel(ChunkHolder.LevelType lt) {
                            return lt == ChunkHolder.LevelType.ENTITY_TICKING;
                        }
                        @Mixin(ServerPlayerEntity.class)
                        public abstract static class SpeMixin extends PlayerEntity {
                            SpeMixin() { super(null, null, 0f, null); }
                            void tickMe() {
                                this.world.getTime();
                            }
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        proj.resolve("build.gradle").writeText(
            proj.resolve("build.gradle").readText() + "\nrepositories { maven { url 'https://ladysnake.jfrog.io/artifactory/mods' } }\n"
        )
        val sdk = Fabric1192SdkContext(null)
        val buildRes = Fabric1192GradleBuildPass(sdk).apply(proj)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")

        val bg = proj.resolve("build.gradle").readText()
        assertTrue(bg.contains("https://maven.ladysnake.org/releases"), bg)
        assertFalse(bg.contains("ladysnake.jfrog.io"), bg)

        val out = proj.resolve("src/main/java/com/demo/Wave11Sound.java").readText()
        assertTrue(out.contains("play(SoundEvents.UI_BUTTON_CLICK.value());"), out)
        assertTrue(out.contains("play(SoundEvents.BLOCK_NOTE_BLOCK_HAT.value());"), out)
        assertTrue(out.contains("new PlaySoundS2CPacket(Registries.SOUND_EVENT.getEntry(event),"), out)
        assertTrue(out.contains("boolean checkLevel(ChunkLevelType lt)"), out)
        assertTrue(out.contains("return lt == ChunkLevelType.ENTITY_TICKING;"), out)
        assertTrue(out.contains("((ServerPlayerEntity) (Object) this).getServerWorld().getTime();"), out)
    }

    @Test
    fun `migrates Wave 12 ItemGroup helper param propagation, CommandRegistryWrapper, DamageTypeTags, Vec3d toVector3f, and Entity getLeashOffset`() {
        val proj = tempDir.resolve("wave12")
        writeProject(
            proj,
            mapOf(
                "com/demo/Wave12Mod.java" to """
                    package com.demo;
                    import net.minecraft.block.Block;
                    import net.minecraft.command.CommandRegistryWrapper;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.minecraft.item.BlockItem;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.util.math.Vec3d;
                    import net.minecraft.util.math.Vec3f;
                    import net.minecraft.util.registry.Registry;
                    public class Wave12Mod {
                        private static Item register(Block b, ItemGroup group) {
                            return new BlockItem(b, new Item.Settings().group(group));
                        }
                        public static Item init(Block b) {
                            return register(b, ItemGroup.DECORATIONS);
                        }
                        public Object wrap() {
                            return CommandRegistryWrapper.of(Registry.ITEM);
                        }
                        public boolean checkDamage(DamageSource s) {
                            return s.isExplosive() || s.isProjectile() || s.isFire();
                        }
                        public Vec3f toVec(Vec3d a, Vec3d b) {
                            return new Vec3f(a.subtract(b));
                        }
                        public Vec3d leash(Entity e) {
                            return e.getLeashOffset();
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")

        val out = proj.resolve("src/main/java/com/demo/Wave12Mod.java").readText()
        assertTrue(out.contains("private static Item register(Block b, RegistryKey<ItemGroup> group)"), out)
        assertTrue(out.contains("register(b, ItemGroups.FUNCTIONAL)"), out)
        assertTrue(out.contains("return Registries.ITEM.getReadOnlyWrapper();"), out)
        assertFalse(out.contains("CommandRegistryWrapper"), out)
        assertTrue(out.contains("s.isIn(DamageTypeTags.IS_EXPLOSION)"), out)
        assertTrue(out.contains("s.isIn(DamageTypeTags.IS_PROJECTILE)"), out)
        assertTrue(out.contains("s.isIn(DamageTypeTags.IS_FIRE)"), out)
        assertTrue(out.contains("return a.subtract(b).toVector3f();"), out)
        assertTrue(out.contains("return e.getLeashOffset(1.0F);"), out)

        // Negative refusal: unsupported CommandRegistryWrapper static call
        val negProj = tempDir.resolve("wave12-neg-crw")
        writeProject(
            negProj,
            mapOf(
                "com/demo/BadCrw.java" to """
                    package com.demo;
                    import net.minecraft.command.CommandRegistryWrapper;
                    public class BadCrw {
                        Object x() { return CommandRegistryWrapper.unsupported(); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negRes = Fabric1192TypedApiPass(sdk).apply(negProj)
        assertTrue(
            negRes.refusals.any { it.ruleId == "fabric1192.registry-move" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal on unsupported CommandRegistryWrapper call, got: ${negRes.refusals}",
        )
    }

    @Test
    fun `migrates Wave 13 overloaded and transitive ItemGroup helpers, TooltipComponent delegation and overlay, TextRenderer TextLayerType, and ItemStack getEquipSound`() {
        val proj = tempDir.resolve("wave13")
        writeProject(
            proj,
            mapOf(
                "com/demo/OverloadedItems.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
                    import net.fabricmc.fabric.api.item.v1.FabricItemSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.item.BlockItem;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.registry.Registry;
                    public class OverloadedItems {
                        public static final ItemGroup CUSTOM_TAB = FabricItemGroupBuilder.build(new Identifier("demo", "tab"), () -> ItemStack.EMPTY);
                        private static Item register(Block block, ItemGroup group) {
                            return register(new BlockItem(block, new Item.Settings().group(group)));
                        }
                        private static Item register(BlockItem item) {
                            return register(item.getBlock(), (Item) item);
                        }
                        protected static Item register(Block block, Item item) {
                            return register(Registry.BLOCK.getId(block), item);
                        }
                        private static Item register(Identifier id, Item item) {
                            return Registry.register(Registry.ITEM, id, item);
                        }
                        private static Block registerBlock(String name, Block block, ItemGroup group) {
                            registerBlockItem(name, block, group);
                            return Registry.register(Registry.BLOCK, new Identifier("demo", name), block);
                        }
                        private static Item registerBlockItem(String name, Block block, ItemGroup group) {
                            return Registry.register(Registry.ITEM, new Identifier("demo", name),
                                new BlockItem(block, new FabricItemSettings().group(group)));
                        }
                        private static Item registerCustom(Block block, ItemGroup group) {
                            return new BlockItem(block, new Item.Settings().group(group));
                        }
                        public static void init(Block b) {
                            register(b, ItemGroup.DECORATIONS);
                            registerBlock("comp", b, ItemGroup.BUILDING_BLOCKS);
                            registerCustom(b, CUSTOM_TAB);
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave13UiAndSound.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.gui.tooltip.TooltipComponent;
                    import net.minecraft.client.render.VertexConsumerProvider;
                    import net.minecraft.client.render.item.ItemRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.sound.SoundEvent;
                    import net.minecraft.util.math.Matrix4f;
                    public class Wave13UiAndSound {
                        private TextRenderer textRenderer;
                        public void drawBer(String s, Matrix4f mat, VertexConsumerProvider vcp, boolean flag, int light) {
                            this.textRenderer.draw(s, 0, 0, 0xFFFFFF, false, mat, vcp, false, 0, light);
                            this.textRenderer.draw(s, 0, 0, 0xFFFFFF, false, mat, vcp, true, 0, light);
                            this.textRenderer.draw(s, 0, 0, 0xFFFFFF, false, mat, vcp, flag, 0, light);
                        }
                        public SoundEvent equip(ItemStack stack) {
                            return stack.getEquipSound();
                        }
                        public static class LayoutTip implements TooltipComponent {
                            private List<TooltipComponent> children;
                            @Override public int getHeight() { return 18; }
                            @Override public int getWidth(TextRenderer tr) { return 18; }
                            @Override
                            public void drawItems(TextRenderer tr, int x, int y, MatrixStack matrices, ItemRenderer itemRenderer, int z) {
                                for (TooltipComponent tc : children) {
                                    tc.drawItems(tr, x, y, matrices, itemRenderer, z);
                                }
                            }
                        }
                        public static class StackTip implements TooltipComponent {
                            private ItemStack stack;
                            @Override public int getHeight() { return 18; }
                            @Override public int getWidth(TextRenderer tr) { return 18; }
                            @Override
                            public void drawItems(TextRenderer tr, int x, int y, MatrixStack matrices, ItemRenderer itemRenderer, int z) {
                                itemRenderer.renderInGui(stack, x, y);
                                itemRenderer.renderGuiItemOverlay(tr, stack, x, y, "2");
                            }
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")

        val items = proj.resolve("src/main/java/com/demo/OverloadedItems.java").readText()
        assertTrue(items.contains("private static Item register(Block block, RegistryKey<ItemGroup> group)"), items)
        assertTrue(items.contains("protected static Item register(Block block, Item item)"), items)
        assertTrue(items.contains("private static Block registerBlock(String name, Block block, RegistryKey<ItemGroup> group)"), items)
        assertTrue(items.contains("private static Item registerBlockItem(String name, Block block, RegistryKey<ItemGroup> group)"), items)
        assertTrue(items.contains("private static Item registerCustom(Block block, ItemGroup group)"), "Custom ItemGroup helper must NOT widen: $items")

        val ui = proj.resolve("src/main/java/com/demo/Wave13UiAndSound.java").readText()
        assertTrue(ui.contains("TextRenderer.TextLayerType.NORMAL"), ui)
        assertTrue(ui.contains("TextRenderer.TextLayerType.SEE_THROUGH"), ui)
        assertTrue(ui.contains("((flag) ? TextRenderer.TextLayerType.SEE_THROUGH : TextRenderer.TextLayerType.NORMAL)"), ui)
        assertTrue(ui.contains("Optional.ofNullable(Equipment.fromStack(stack)).map(Equipment::getEquipSound).orElse(null)"), ui)
        assertTrue(ui.contains("tc.drawItems(tr, x, y, matrices);"), ui)
        assertTrue(ui.contains("matrices.drawItem(stack, x, y);"), ui)
        assertTrue(ui.contains("matrices.drawItemInSlot(tr, stack, x, y, \"2\");"), ui)
        assertFalse(ui.contains("ItemRenderer itemRenderer, int z"), ui)

        // Negative refusal: TooltipComponent.drawItems referencing dropped z directly must refuse
        val negTip = tempDir.resolve("wave13-neg-tip")
        writeProject(
            negTip,
            mapOf(
                "com/demo/BadTip.java" to """
                    package com.demo;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.gui.tooltip.TooltipComponent;
                    import net.minecraft.client.render.item.ItemRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    public class BadTip implements TooltipComponent {
                        @Override public int getHeight() { return 10; }
                        @Override public int getWidth(TextRenderer tr) { return 10; }
                        @Override
                        public void drawItems(TextRenderer tr, int x, int y, MatrixStack matrices, ItemRenderer itemRenderer, int z) {
                            matrices.translate(0, 0, z);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negTipRes = Fabric1192TypedApiPass(sdk).apply(negTip)
        assertTrue(
            negTipRes.refusals.any { it.ruleId == "fabric1192.draw-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal when TooltipComponent.drawItems uses z directly, got: ${negTipRes.refusals}",
        )
    }

    @Test
    fun `migrates Wave 14 TameableEntity method_48926, LootContextParameterSet Builder add and seed-preserving random, and refuses removed 1192 chat signing types`() {
        val proj = tempDir.resolve("wave14")
        writeProject(
            proj,
            mapOf(
                "com/demo/PetEntity.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.entity.passive.TameableEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.LootTables;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextParameters;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.math.random.Random;
                    import net.minecraft.world.World;
                    public class PetEntity extends TameableEntity {
                        public PetEntity(EntityType<? extends PetEntity> type, World world) { super(type, world); }
                        public List<ItemStack> gifts(Random random) {
                            LootTable table = this.world.getServer().getLootManager().getTable(LootTables.CAT_MORNING_GIFT_GAMEPLAY);
                            LootContext.Builder builder = (new LootContext.Builder((ServerWorld) this.world))
                                .parameter(LootContextParameters.THIS_ENTITY, this)
                                .optionalParameter(LootContextParameters.ORIGIN, this.getPos())
                                .random(random);
                            return table.generateLoot(builder.build(LootContextTypes.GIFT));
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val pet = proj.resolve("src/main/java/com/demo/PetEntity.java").readText()
        assertTrue(pet.contains("public EntityView method_48926()"), pet)
        assertTrue(pet.contains("return this.getWorld();"), pet)
        assertTrue(pet.contains("getLootManager().getLootTable("), pet)
        assertTrue(pet.contains("LootContextParameterSet.Builder builder ="), pet)
        assertTrue(pet.contains(".add(LootContextParameters.THIS_ENTITY, this)"), pet)
        assertTrue(pet.contains(".addOptional(LootContextParameters.ORIGIN, this.getPos())"), pet)
        assertFalse(pet.contains(".random(random)"), pet)
        assertTrue(pet.contains("table.generateLoot(builder.build(LootContextTypes.GIFT), random.nextLong())"), pet)

        // Negative 1: LootContext.Builder.random(...) without matching LootTable.generateLoot(...) must fail closed
        val negLoot = tempDir.resolve("wave14-neg-loot")
        writeProject(
            negLoot,
            mapOf(
                "com/demo/LooseLoot.java" to """
                    package com.demo;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.math.random.Random;
                    public class LooseLoot {
                        LootContext.Builder make(ServerWorld sw, Random r) {
                            return new LootContext.Builder(sw).random(r);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negLootRes = Fabric1192TypedApiPass(sdk).apply(negLoot)
        assertTrue(
            negLootRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal on detached LootContext.Builder.random(...), got: ${negLootRes.refusals}",
        )

        // Negative 2: Wildcard-imported deleted 1.19.2 chat signing types must refuse cleanly at port time
        val negChat = tempDir.resolve("wave14-neg-chat")
        writeProject(
            negChat,
            mapOf(
                "com/demo/OldChat.java" to """
                    package com.demo;
                    import net.minecraft.network.message.*;
                    public class OldChat {
                        Object make() { return new MessageMetadata(null, null, 0L); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        Fabric1192TypedApiPass(sdk).apply(negChat)
        val negChatRes = Fabric1192ResourcePass(sdk).apply(negChat)
        assertTrue(
            negChatRes.refusals.any { it.ruleId == "fabric1192.validate-no-deleted-imports" && it.reason.contains("MessageMetadata") },
            "Expected fail-closed refusal on wildcard-imported MessageMetadata, got: ${negChatRes.refusals}",
        )
    }

    @Test
    fun `verifies BytecodeIndex first-jar-wins precedence and hasMethodInHierarchy across interfaces`() {
        val pool1 = javassist.ClassPool(true)
        val iface = pool1.makeInterface("com.demo.LookupIface")
        iface.addMethod(javassist.CtNewMethod.make("public String getLootTable(String id) { return id; }", iface))
        val impl = pool1.makeClass("com.demo.LookupImpl")
        impl.addInterface(iface)
        val main1 = pool1.makeClass("com.demo.MainClass")
        main1.addMethod(javassist.CtNewMethod.make("public static void main(String[] a) {}", main1))
        main1.addMethod(javassist.CtNewMethod.make("public static void main(String[] a, boolean b) {}", main1))

        val pool2 = javassist.ClassPool(true)
        val main2 = pool2.makeClass("com.demo.MainClass")
        main2.addMethod(javassist.CtNewMethod.make("public static void main(String[] a) {}", main2))

        fun writeJar(path: Path, vararg classes: javassist.CtClass) {
            java.util.jar.JarOutputStream(Files.newOutputStream(path)).use { jos ->
                for (c in classes) {
                    jos.putNextEntry(java.util.jar.JarEntry(c.name.replace('.', '/') + ".class"))
                    jos.write(c.toBytecode())
                    jos.closeEntry()
                }
            }
        }
        val jar1 = tempDir.resolve("first.jar")
        val jar2 = tempDir.resolve("second.jar")
        writeJar(jar1, iface, impl, main1)
        writeJar(jar2, main2)

        val idx = Fabric1192SdkContext.BytecodeIndex(listOf(jar1, jar2))
        val sigs = idx.getMethodSignatures("com.demo.MainClass", "main")
        assertEquals(2, sigs.size, "First JAR must take precedence over later duplicate class in classpath: $sigs")
        assertFalse(idx.hasMethod("com.demo.LookupImpl", "getLootTable"))
        assertTrue(idx.hasMethodInHierarchy("com.demo.LookupImpl", "getLootTable"))
    }

    private fun snapshotProjectFiles(root: Path): Map<String, String> {
        val snap = sortedMapOf<String, String>()
        Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { p ->
                snap[root.relativize(p).toString().replace('\\', '/')] = p.readText()
            }
        }
        return snap
    }

    @Test
    fun `enforces zero disk mutations on cross-pass and intra-pass refusals and during analyze`() {
        val provider = Fabric1192ToFabric1201RulePackProvider()
        val route = com.modporter.routes.MigrationRoute(
            id = "fabric-1.19.2-to-fabric-1.20.1",
            from = "fabric@1.19.2",
            to = "fabric@1.20.1",
            rulePacks = listOf("fabric1192-fabric1201"),
            validationProfile = "fabric-1.20.1",
            status = com.modporter.routes.RouteStatus.EXPERIMENTAL,
        )
        val ctx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfile("fabric@1.19.2", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.19.2", ">=0.14.21", 10, 9),
            target = com.modporter.platforms.PlatformProfile("fabric@1.20.1", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.20.1", ">=0.14.21", 15, 15),
        )

        // 1. Cross-pass refusal: Pass 1 & Pass 2 succeed cleanly, Pass 3 refuses pack.mcmeta overlays -> ZERO disk mutations
        val crossProj = tempDir.resolve("m11-cross-refuse")
        writeProject(
            crossProj,
            mapOf(
                "com/demo/ValidMod.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Material;
                    public class ValidMod {
                        public static final Block B = new Block(FabricBlockSettings.of(Material.STONE));
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf("pack.mcmeta" to """{"pack":{"pack_format":9},"overlays":{"entries":[]}}"""),
        )
        val crossBefore = snapshotProjectFiles(crossProj)
        val crossPasses = provider.create(ctx, com.modporter.registry.PipelineOptions())
        val crossResults = crossPasses.map { it.apply(crossProj) }
        assertTrue(crossResults.any { it.refusals.isNotEmpty() }, "Expected Pass 3 refusal on overlays")
        assertEquals(crossBefore, snapshotProjectFiles(crossProj), "Cross-pass refusal must leave EVERY file on disk untouched")

        // 2. Cross-pass analyze() on a clean migratable project with generated accessWidener -> ZERO disk mutations
        val analyzeProj = tempDir.resolve("m11-analyze-clean")
        writeProject(
            analyzeProj,
            mapOf(
                "com/demo/BiomeMod.java" to """
                    package com.demo;
                    import net.minecraft.world.biome.Biome;
                    public class BiomeMod {
                        public float rain(Biome b) { return b.getDownfall(); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val analyzeBefore = snapshotProjectFiles(analyzeProj)
        val analyzePasses = provider.create(ctx, com.modporter.registry.PipelineOptions())
        val analyzeResults = analyzePasses.map { it.analyze(analyzeProj) }
        assertTrue(analyzeResults.all { it.refusals.isEmpty() }, "Unexpected analyze refusals: ${analyzeResults.flatMap { it.refusals }}")
        assertTrue(analyzeResults.sumOf { it.changes.size } > 0, "Expected reported changes during analyze()")
        assertEquals(analyzeBefore, snapshotProjectFiles(analyzeProj), "analyze() must never mutate disk")

        // 3. Cross-pass apply() on the same project flushes BOTH GradleBuildPass AND ResourcePass build.gradle edits atomically
        val applyPasses = provider.create(ctx, com.modporter.registry.PipelineOptions())
        val applyResults = applyPasses.map { it.apply(analyzeProj) }
        assertTrue(applyResults.all { it.refusals.isEmpty() }, "Unexpected apply refusals: ${applyResults.flatMap { it.refusals }}")
        val finalBuildGradle = analyzeProj.resolve("build.gradle").readText()
        assertTrue(finalBuildGradle.contains("1.8.13"), "GradleBuildPass edit must be preserved: $finalBuildGradle")
        assertTrue(finalBuildGradle.contains("accessWidenerPath"), "ResourcePass accessWidener edit must build on staged build.gradle: $finalBuildGradle")

        // 4. Intra-pass refusal in GradleBuildPass ([MISSING_TARGET_SDK] on gradle.properties) -> ZERO disk mutations
        val sdkLockDir = tempDir.resolve("m11-sdk-lock")
        Files.createDirectories(sdkLockDir)
        fun writeDummyJar(path: Path, entryName: String, body: String): String {
            java.util.jar.JarOutputStream(Files.newOutputStream(path)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry(entryName))
                jos.write(body.toByteArray())
                jos.closeEntry()
            }
            val md = java.security.MessageDigest.getInstance("SHA-256")
            return java.util.HexFormat.of().formatHex(md.digest(Files.readAllBytes(path)))
        }
        val srcSha = writeDummyJar(sdkLockDir.resolve("src.jar"), "marker1192.txt", "1.19.2")
        val tgtSha = writeDummyJar(sdkLockDir.resolve("tgt.jar"), "marker1201.txt", "1.20.1")
        val lockFile = sdkLockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.19.2-to-fabric-1.20.1",
              "source": { "path": "src.jar", "sha256": "$srcSha" },
              "target": { "path": "tgt.jar", "sha256": "$tgtSha" },
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent() + "\n"
        )
        val missingSdkProj = tempDir.resolve("m11-gradle-refuse")
        writeProject(missingSdkProj, mapOf("com/demo/Ok.java" to "package com.demo; public class Ok {}\n"))
        val gradleBefore = snapshotProjectFiles(missingSdkProj)
        val sdkWithEmptyPair = Fabric1192SdkContext(com.modporter.registry.SdkPair.resolve(lockFile, ctx))
        val gradleRes = Fabric1192GradleBuildPass(sdkWithEmptyPair).apply(missingSdkProj)
        assertTrue(
            gradleRes.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") },
            "Expected [MISSING_TARGET_SDK] refusal on referenced fabric_version/loader_version, got: ${gradleRes.refusals}",
        )
        assertEquals(gradleBefore, snapshotProjectFiles(missingSdkProj), "Intra-pass Gradle refusal must leave wrapper/properties/build untouched")

        // 5. Intra-pass refusal in TypedApiPass (File A valid, File B unknown Material) -> File A untouched on disk
        val apiProj = tempDir.resolve("m11-api-refuse")
        writeProject(
            apiProj,
            mapOf(
                "com/demo/FileA.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Material;
                    public class FileA {
                        public static final Block B = new Block(FabricBlockSettings.of(Material.STONE));
                    }
                """.trimIndent() + "\n",
                "com/demo/FileB.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Material;
                    public class FileB {
                        public static final Block BAD = new Block(FabricBlockSettings.of(Material.NON_EXISTENT_MAT));
                    }
                """.trimIndent() + "\n",
            ),
        )
        val apiBefore = snapshotProjectFiles(apiProj)
        val apiRes = Fabric1192TypedApiPass(Fabric1192SdkContext(null)).apply(apiProj)
        assertTrue(apiRes.refusals.isNotEmpty(), "Expected intra-pass refusal on unknown Material")
        assertEquals(apiBefore, snapshotProjectFiles(apiProj), "Intra-pass TypedApiPass refusal must leave FileA untouched on disk")
    }

    @Test
    fun `refuses static imports, static wildcard imports, wildcard static calls, static field reads, and same-package deleted 1192 types`() {
        val sdk = Fabric1192SdkContext(null)
        val cases = listOf(
            "static-single" to ("com/demo/A.java" to """
                package com.demo;
                import static net.minecraft.network.message.DecoratedContents.EMPTY;
                public class A { Object x = EMPTY; }
            """.trimIndent() + "\n"),
            "static-wildcard" to ("com/demo/B.java" to """
                package com.demo;
                import static net.minecraft.network.message.MessageMetadata.*;
                public class B {}
            """.trimIndent() + "\n"),
            "wildcard-static-call" to ("com/demo/C.java" to """
                package com.demo;
                import net.minecraft.network.message.*;
                public class C { Object x() { return MessageMetadata.of(null); } }
            """.trimIndent() + "\n"),
            "wildcard-static-field" to ("com/demo/D.java" to """
                package com.demo;
                import net.minecraft.network.message.*;
                public class D { Object x() { return DecoratedContents.EMPTY; } }
            """.trimIndent() + "\n"),
            "same-package-type" to ("net/minecraft/network/message/E.java" to """
                package net.minecraft.network.message;
                public class E { MessageMetadata m; }
            """.trimIndent() + "\n"),
        )
        for ((name, fileSpec) in cases) {
            val proj = tempDir.resolve("m11-del-$name")
            writeProject(proj, mapOf(fileSpec))
            val res = Fabric1192ResourcePass(sdk).apply(proj)
            assertTrue(
                res.refusals.any { it.ruleId == "fabric1192.validate-no-deleted-imports" },
                "Case '$name' must refuse deleted 1.19.2 symbol, got refusals=${res.refusals}",
            )
        }
    }

    @Test
    fun `migrates LootContext putDrop to addDynamicDrop, skips Override ItemGroup helper, and refuses LootContext consumers`() {
        val sdk = Fabric1192SdkContext(null)

        // Positive: putDrop((unusedCtx, consumer) -> ...) -> addDynamicDrop((consumer) -> ...) + @Override ItemGroup helper NOT widened
        val posProj = tempDir.resolve("m11-loot-pos")
        writeProject(
            posProj,
            mapOf(
                "com/demo/PutDropAndOverride.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.block.Block;
                    import net.minecraft.item.BlockItem;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextParameters;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.Identifier;
                    public class PutDropAndOverride implements ItemFactory {
                        public List<ItemStack> gen(LootTable table, ServerWorld sw, Identifier id, ItemStack drop) {
                            return table.generateLoot(
                                new LootContext.Builder(sw)
                                    .parameter(LootContextParameters.BLOCK_STATE, null)
                                    .putDrop(id, (ctx, consumer) -> consumer.accept(drop))
                                    .build(LootContextTypes.GIFT)
                            );
                        }
                        @Override
                        public Item make(Block b, ItemGroup g) {
                            return new BlockItem(b, new Item.Settings().group(g));
                        }
                        public void init(Block b) {
                            make(b, ItemGroup.DECORATIONS);
                        }
                    }
                    interface ItemFactory {
                        Item make(Block b, ItemGroup g);
                    }
                """.trimIndent() + "\n",
            ),
        )
        val posRes = Fabric1192TypedApiPass(sdk).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), "Unexpected refusals: ${posRes.refusals}")
        val posOut = posProj.resolve("src/main/java/com/demo/PutDropAndOverride.java").readText()
        assertTrue(posOut.contains("new LootContextParameterSet.Builder(sw)"), posOut)
        assertTrue(posOut.contains(".add(LootContextParameters.BLOCK_STATE, null)"), posOut)
        assertTrue(posOut.contains(".addDynamicDrop(id, (consumer) -> consumer.accept(drop))"), posOut)
        assertTrue(posOut.contains("public Item make(Block b, ItemGroup g)"), "@Override method parameter must NOT be widened: $posOut")

        // Negative 1: putDrop lambda uses removed LootContext parameter -> refuse fail-closed
        val negPutDropCtx = tempDir.resolve("m11-loot-neg-putdrop-ctx")
        writeProject(
            negPutDropCtx,
            mapOf(
                "com/demo/PutDropUsesCtx.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextParameters;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.Identifier;
                    public class PutDropUsesCtx {
                        public List<ItemStack> gen(LootTable table, ServerWorld sw, Identifier id) {
                            return table.generateLoot(
                                new LootContext.Builder(sw)
                                    .putDrop(id, (ctx, consumer) -> consumer.accept(ctx.get(LootContextParameters.TOOL)))
                                    .build(LootContextTypes.GIFT)
                            );
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negPutDropCtxRes = Fabric1192TypedApiPass(sdk).apply(negPutDropCtx)
        assertTrue(
            negPutDropCtxRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal when putDrop lambda uses LootContext param, got: ${negPutDropCtxRes.refusals}",
        )

        // Negative 2: putDrop receives a LootContext.Dropper variable -> refuse fail-closed
        val negPutDropVar = tempDir.resolve("m11-loot-neg-putdrop-var")
        writeProject(
            negPutDropVar,
            mapOf(
                "com/demo/PutDropVar.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.Identifier;
                    public class PutDropVar {
                        public List<ItemStack> gen(LootTable table, ServerWorld sw, Identifier id, LootContext.Dropper drop) {
                            return table.generateLoot(
                                new LootContext.Builder(sw)
                                    .putDrop(id, drop)
                                    .build(LootContextTypes.GIFT)
                            );
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negPutDropVarRes = Fabric1192TypedApiPass(sdk).apply(negPutDropVar)
        assertTrue(
            negPutDropVarRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal when putDrop takes LootContext.Dropper variable, got: ${negPutDropVarRes.refusals}",
        )

        // Negative 3: LootContext ctx = new LootContext.Builder(sw).build(LootContextTypes.GIFT);
        val negAssign = tempDir.resolve("m11-loot-neg-assign")
        writeProject(
            negAssign,
            mapOf(
                "com/demo/AssignCtx.java" to """
                    package com.demo;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    public class AssignCtx {
                        LootContext buildIt(ServerWorld sw) {
                            LootContext ctx = new LootContext.Builder(sw).build(LootContextTypes.GIFT);
                            return ctx;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val beforeAssign = snapshotProjectFiles(negAssign)
        val negAssignRes = Fabric1192TypedApiPass(sdk).apply(negAssign)
        assertTrue(
            negAssignRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal when .build(...) is assigned to LootContext, got: ${negAssignRes.refusals}",
        )
        assertEquals(beforeAssign, snapshotProjectFiles(negAssign), "Refused LootContext file must remain untouched on disk")

        // Negative 2: unattached return new LootContext.Builder(sw);
        val negRet = tempDir.resolve("m11-loot-neg-ret")
        writeProject(
            negRet,
            mapOf(
                "com/demo/RetBuilder.java" to """
                    package com.demo;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.server.world.ServerWorld;
                    public class RetBuilder {
                        LootContext.Builder make(ServerWorld sw) {
                            return new LootContext.Builder(sw);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negRetRes = Fabric1192TypedApiPass(sdk).apply(negRet)
        assertTrue(
            negRetRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal on unattached returned LootContext.Builder, got: ${negRetRes.refusals}",
        )

        // Negative 3: LootCondition.test(b.build(LootContextTypes.GIFT)) expects LootContext
        val negCond = tempDir.resolve("m11-loot-neg-cond")
        writeProject(
            negCond,
            mapOf(
                "com/demo/CondCheck.java" to """
                    package com.demo;
                    import net.minecraft.loot.condition.LootCondition;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    public class CondCheck {
                        boolean check(LootCondition c, LootContext.Builder b) {
                            return c.test(b.build(LootContextTypes.GIFT));
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negCondRes = Fabric1192TypedApiPass(sdk).apply(negCond)
        assertTrue(
            negCondRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal when builder.build(...) is passed to LootCondition.test(LootContext), got: ${negCondRes.refusals}",
        )
    }
}
