package com.modporter.rules.fabric1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric1182MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeSyntheticProject(
        root: Path,
        javaFiles: Map<String, String>,
        mappingsLine: String = """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
        extraResources: Map<String, String> = emptyMap(),
        mcDependsJson: String = "\"~1.18.2\"",
    ) {
        val javaDir = root.resolve("src/main/java/com/synth/demo")
        val resDir = root.resolve("src/main/resources")
        Files.createDirectories(javaDir)
        Files.createDirectories(resDir)
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.4.2-bin.zip\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.18.2
            yarn_mappings=1.18.2+build.4
            loader_version=0.14.21
            fabric_version=0.77.0+1.18.2
            """.trimIndent() + "\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '0.12-SNAPSHOT'
            }
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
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
              "id": "synthdemo",
              "version": "1.0.0",
              "depends": { "fabricloader": ">=0.14.21", "minecraft": $mcDependsJson, "fabric-api": "*" }
            }
            """.trimIndent() + "\n"
        )
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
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
    fun `migrates LiteralText TranslatableText KeybindText SelectorText ScoreText NbtText shallowCopy EMPTY and pack_mcmeta`() {
        val proj = tempDir.resolve("match-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoText.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.BaseText;
                    import net.minecraft.text.KeybindText;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.text.NbtText;
                    import net.minecraft.text.ScoreText;
                    import net.minecraft.text.SelectorText;
                    import net.minecraft.text.Text;
                    import net.minecraft.text.TranslatableText;
                    import java.util.Optional;
                    public class DemoText {
                        public Text empty() { return LiteralText.EMPTY; }
                        public BaseText lit(String s) { return new LiteralText(s); }
                        public Text tr(String k, Object... a) { return new TranslatableText(k, a); }
                        public Text kb(String k) { return new KeybindText(k); }
                        public Text sel(String p) { return new SelectorText(p, Optional.empty()); }
                        public Text sc(String n, String o) { return new ScoreText(n, o); }
                        public Text nbt(String p, String s) { return new NbtText.EntityNbtText(p, false, s, Optional.empty()); }
                        public Text copy(Text t) { return t.shallowCopy(); }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":8,"description":"Assets pack"}}""",
                "assets/synthdemo/lang/en_us.json" to """{"k":"v"}""",
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rBuild = Fabric1182GradleBuildPass(ctx).apply(proj)
        assertEquals(0, rBuild.errorCount, "Unexpected build refusals: ${rBuild.refusals}")
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val rRes = Fabric1182ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected resource refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/DemoText.java").readText()
        assertTrue(java.contains("Text.empty()"), java)
        assertTrue(java.contains("Text.literal(s)"), java)
        assertTrue(java.contains("Text.translatable(k, a)"), java)
        assertTrue(java.contains("Text.keybind(k)"), java)
        assertTrue(java.contains("Text.selector(p, Optional.empty())"), java)
        assertTrue(java.contains("Text.score(n, o)"), java)
        assertTrue(java.contains("Text.nbt(p, false, Optional.empty(), new EntityNbtDataSource(s))"), java)
        assertTrue(java.contains("t.copyContentOnly()"), java)
        assertTrue(java.contains("public MutableText lit(String s)"), java)
        assertFalse(java.contains("import net.minecraft.text.LiteralText"), java)
        assertFalse(java.contains("import net.minecraft.text.TranslatableText"), java)
        assertTrue(java.contains("import net.minecraft.text.MutableText"), java)

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"minecraft\": \"~1.19\""), fmj)
        val mcmeta = proj.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("\"pack_format\": 9"), mcmeta)
    }

    @Test
    fun `preserves shadowed user LiteralText ScreenTexts comments and string literals`() {
        val proj = tempDir.resolve("shadow-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/ShadowGuard.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.client.gui.screen.ScreenTexts;
                    public class ShadowGuard {
                        // new LiteralText("comment")
                        static class LiteralText {
                            final String v;
                            LiteralText(String v) { this.v = v; }
                        }
                        static class ScreenTexts {
                            static final String DONE = "local";
                        }
                        public LiteralText userLit() {
                            return new LiteralText("not-mc");
                        }
                        public String userScreenText() {
                            return ScreenTexts.DONE;
                        }
                        public String strLit() {
                            return "new net.minecraft.text.LiteralText(\"x\")";
                        }
                        public net.minecraft.text.Text realMcLit() {
                            return new net.minecraft.text.LiteralText("real");
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/ShadowGuard.java").readText()
        assertTrue(java.contains("// new LiteralText(\"comment\")"), java)
        assertTrue(java.contains("return new LiteralText(\"not-mc\");"), java)
        assertTrue(java.contains("return ScreenTexts.DONE;"), java)
        assertTrue(java.contains("return \"new net.minecraft.text.LiteralText(\\\"x\\\")\";"), java)
        assertTrue(java.contains("return net.minecraft.text.Text.literal(\"real\");"), java)
    }

    @Test
    fun `migrates class renames from TSV, DimensionType record accessors, and PlayerEntity public key ctor`() {
        val proj = tempDir.resolve("api-renames-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/WorldAndPlayerDemo.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.client.gui.screen.ScreenTexts;
                    import net.minecraft.entity.passive.HorseBaseEntity;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.structure.StructureManager;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.dynamic.GlobalPos;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import net.minecraft.world.dimension.DimensionType;
                    public class WorldAndPlayerDemo {
                        public Text ok() { return ScreenTexts.DONE; }
                        public GlobalPos pos(GlobalPos p) { return p; }
                        public boolean isHorse(HorseBaseEntity h) { return h != null; }
                        public StructureManager mgr(StructureManager m) { return m; }
                        public int maxY(World world) {
                            DimensionType dt = world.getDimension();
                            int h = dt.getHeight() + dt.getMinimumY() + world.getDimension().getLogicalHeight();
                            return dt.isUltrawarm() && dt.isBedWorking() ? h : 0;
                        }
                        static abstract class MixinPlayer extends PlayerEntity {
                            public MixinPlayer(World w, BlockPos p, float y, GameProfile gp) {
                                super(w, p, y, gp);
                            }
                        }
                        static class UnrelatedHolder {
                            public int getLogicalHeight() { return 42; }
                        }
                        public int unrelated(UnrelatedHolder h) { return h.getLogicalHeight(); }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val rRes = Fabric1182ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected resource refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/WorldAndPlayerDemo.java").readText()
        assertTrue(java.contains("import net.minecraft.screen.ScreenTexts;"), java)
        assertTrue(java.contains("import net.minecraft.util.math.GlobalPos;"), java)
        assertTrue(java.contains("import net.minecraft.entity.passive.AbstractHorseEntity;"), java)
        assertTrue(java.contains("import net.minecraft.structure.StructureTemplateManager;"), java)
        assertTrue(java.contains("dt.height()"), java)
        assertTrue(java.contains("dt.minY()"), java)
        assertTrue(java.contains("world.getDimension().logicalHeight()"), java)
        assertTrue(java.contains("dt.ultrawarm()"), java)
        assertTrue(java.contains("dt.bedWorks()"), java)
        assertTrue(java.contains("super(w, p, y, gp, null);"), java)
        // Unrelated class method must remain untouched
        assertTrue(java.contains("return h.getLogicalHeight();"), java)
    }

    @Test
    fun `migrates java util Random to Yarn MC Random cleanly in both pure-MC and mixed files`() {
        val proj = tempDir.resolve("random-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/PureMcBlock.java" to """
                    package com.synth.demo;
                    import java.util.Random;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.MathHelper;
                    public class PureMcBlock extends Block {
                        public PureMcBlock(Settings s) { super(s); }
                        @Override
                        public void randomTick(BlockState state, ServerWorld world, BlockPos pos, Random random) {
                            int n = MathHelper.nextInt(new Random(), 1, 5);
                            Random wr = world.getRandom();
                            float f = wr.nextFloat(2.0f);
                            helper(random, n + (int) f);
                        }
                        private void helper(Random r, int v) {
                            r.nextInt(v);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/MixedRandomBlock.java" to """
                    package com.synth.demo;
                    import java.util.Random;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.math.BlockPos;
                    public class MixedRandomBlock extends Block {
                        private final Random nonMcRng = new Random(123L);
                        public MixedRandomBlock(Settings s) { super(s); }
                        @Override
                        public void randomTick(BlockState state, ServerWorld world, BlockPos pos, Random random) {
                            random.nextInt(4);
                            nonMcRng.nextInt(4);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedRandomUser.java" to """
                    package com.synth.demo;
                    import java.util.Random;
                    public class UnrelatedRandomUser {
                        public void randomTick(Object a, Object b, Object c, Random random) {
                            random.nextInt(10);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")

        val pure = proj.resolve("src/main/java/com/synth/demo/PureMcBlock.java").readText()
        assertFalse(pure.contains("import java.util.Random;"), pure)
        assertTrue(pure.contains("import net.minecraft.util.math.random.Random;"), pure)
        assertTrue(pure.contains("MathHelper.nextInt(Random.create(), 1, 5)"), pure)
        assertTrue(pure.contains("(wr.nextFloat() * (2.0f))"), pure)
        assertTrue(pure.contains("private void helper(Random r, int v)"), pure)

        val mixed = proj.resolve("src/main/java/com/synth/demo/MixedRandomBlock.java").readText()
        assertTrue(mixed.contains("import java.util.Random;"), mixed)
        assertTrue(mixed.contains("private final Random nonMcRng = new Random(123L);"), mixed)
        assertTrue(mixed.contains("net.minecraft.util.math.random.Random random"), mixed)

        val unrelated = proj.resolve("src/main/java/com/synth/demo/UnrelatedRandomUser.java").readText()
        assertTrue(unrelated.contains("import java.util.Random;"), unrelated)
        assertFalse(unrelated.contains("net.minecraft.util.math.random.Random"), unrelated)
    }

    @Test
    fun `migrates chat, ResourceManager, Fabric Command v2, renderer static, Transfer API, Block and ScreenHandler overrides`() {
        val proj = tempDir.resolve("gameplay-fapi-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/GameplayApiDemo.java" to """
                    package com.synth.demo;
                    import java.io.IOException;
                    import java.io.InputStream;
                    import java.util.Collection;
                    import net.fabricmc.fabric.api.client.rendereregistry.v1.EntityRendererRegistry;
                    import net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback;
                    import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
                    import net.fabricmc.fabric.api.transfer.v1.storage.StorageUtil;
                    import net.fabricmc.fabric.api.transfer.v1.transaction.TransactionContext;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.client.gui.hud.ChatHud;
                    import net.minecraft.client.network.ClientPlayerEntity;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.MessageType;
                    import net.minecraft.resource.Resource;
                    import net.minecraft.resource.ResourceManager;
                    import net.minecraft.screen.ScreenHandler;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.Util;
                    import net.minecraft.util.math.BlockPos;
                    public class GameplayApiDemo {
                        public void init() {
                            CommandRegistrationCallback.EVENT.register((dispatcher, dedicated) -> {
                                if (dedicated) {
                                    boolean flag = dedicated;
                                    {
                                        boolean dedicated = false;
                                        flag = dedicated;
                                    }
                                }
                            });
                            CommandRegistrationCallback.EVENT.register(GameplayApiDemo::registerCmds);
                            EntityRendererRegistry.INSTANCE.register(null, null);
                        }
                        private static void registerCmds(Object d, boolean dedicated) {}
                        public void chat(ServerPlayerEntity sp, ClientPlayerEntity cp, ChatHud hud) {
                            sp.sendSystemMessage(new LiteralText("hi"), Util.NIL_UUID);
                            sp.sendMessage(new LiteralText("bar"), MessageType.GAME_INFO, Util.NIL_UUID);
                            cp.sendChatMessage("/help");
                            cp.sendChatMessage("hello");
                            hud.getText(1.0, 2.0);
                            hud.queueMessage(new LiteralText("q"));
                        }
                        public InputStream resources(ResourceManager rm, Identifier id) throws IOException {
                            boolean exists = rm.containsResource(id);
                            Resource direct = rm.getResource(id);
                            Collection<Identifier> found = rm.findResources("foo", p -> p.endsWith(".json"));
                            return exists && direct != null && found != null ? rm.getResource(id).getInputStream() : null;
                        }
                        public void entities(Entity e, LivingEntity le, PlayerEntity p, ServerWorld sw, MinecraftClient mc, Storage<?> st, TransactionContext tx) {
                            boolean hit = e.collides();
                            le.getXpToDrop(p);
                            sw.getStructureManager();
                            mc.getHeldItemRenderer();
                            st.iterator(tx);
                            StorageUtil.calculateComparatorOutput(st, tx);
                        }
                        static class MyBlock extends Block {
                            public MyBlock(Settings s) { super(s); }
                            @Override
                            public void onStacksDropped(BlockState state, ServerWorld world, BlockPos pos, ItemStack stack) {
                                super.onStacksDropped(state, world, pos, stack);
                            }
                        }
                        static class MyScreenHandler extends ScreenHandler {
                            protected MyScreenHandler() { super(null, 0); }
                            @Override
                            public boolean canUse(PlayerEntity player) { return true; }
                        }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "data/synthdemo/tags/worldgen/configured_structure_feature/my_tag.json" to """{"values":[]}""",
                "data/synthdemo/worldgen/configured_structure_feature/my_struct.json" to """{"type":"minecraft:village","adapt_noise":true,"config":{"start_pool":"synthdemo:start"}}""",
            ),
            mcDependsJson = """["1.18.2"]""",
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val rRes = Fabric1182ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected resource refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/GameplayApiDemo.java").readText()
        assertTrue(java.contains("import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;"), java)
        assertTrue(java.contains("(dispatcher, registryAccess, environment) ->"), java)
        assertTrue(java.contains("if (environment.dedicated)"), java)
        // Shadowed inner `dedicated` must NOT become `environment.dedicated`
        assertTrue(java.contains("boolean dedicated = false;"), java)
        assertTrue(java.contains("flag = dedicated;"), java)
        assertTrue(java.contains("GameplayApiDemo.registerCmds(dispatcher, environment.dedicated)"), java)
        assertTrue(java.contains("import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;"), java)
        assertTrue(java.contains("EntityRendererRegistry.register(null, null);"), java)
        assertTrue(java.contains("sp.sendMessage(Text.literal(\"hi\"));"), java)
        assertTrue(java.contains("sp.sendMessage(Text.literal(\"bar\"), true);"), java)
        assertFalse(java.contains("import net.minecraft.network.MessageType;"), java)
        assertTrue(java.contains("cp.sendCommand(\"help\");"), java)
        assertTrue(java.contains("cp.sendChatMessage(\"hello\", null);"), java)
        assertTrue(java.contains("hud.getTextStyleAt(1.0, 2.0);"), java)
        assertTrue(java.contains("hud.addMessage(Text.literal(\"q\"));"), java)
        assertTrue(java.contains("rm.getResource(id).isPresent()"), java)
        assertTrue(java.contains("Resource direct = rm.getResourceOrThrow(id);"), java)
        assertTrue(java.contains("rm.findResources(\"foo\", p -> p.getPath().endsWith(\".json\")).keySet()"), java)
        assertTrue(java.contains("rm.getResourceOrThrow(id).getInputStream()"), java)
        assertTrue(java.contains("e.canHit()"), java)
        assertTrue(java.contains("le.getXpToDrop()"), java)
        assertTrue(java.contains("sw.getStructureTemplateManager()"), java)
        assertTrue(java.contains("mc.getEntityRenderDispatcher().getHeldItemRenderer()"), java)
        assertTrue(java.contains("st.iterator();"), java)
        assertTrue(java.contains("StorageUtil.calculateComparatorOutput(st);"), java)
        assertTrue(java.contains("onStacksDropped(BlockState state, ServerWorld world, BlockPos pos, ItemStack stack, boolean dropExperience)"), java)
        assertTrue(java.contains("super.onStacksDropped(state, world, pos, stack, dropExperience);"), java)
        assertTrue(java.contains("public net.minecraft.item.ItemStack transferSlot("), java)

        // Datapack worldgen structure relocations
        assertFalse(proj.resolve("src/main/resources/data/synthdemo/tags/worldgen/configured_structure_feature/my_tag.json").exists())
        assertTrue(proj.resolve("src/main/resources/data/synthdemo/tags/worldgen/structure/my_tag.json").exists())
        assertFalse(proj.resolve("src/main/resources/data/synthdemo/worldgen/configured_structure_feature/my_struct.json").exists())
        val structJson = proj.resolve("src/main/resources/data/synthdemo/worldgen/structure/my_struct.json").readText()
        assertTrue(structJson.contains("\"terrain_adaptation\": \"beard_thin\""), structJson)
        assertTrue(structJson.contains("\"start_pool\": \"synthdemo:start\""), structJson)

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"minecraft\": \"~1.19\""), fmj)
    }

    @Test
    fun `refuses official and layered Mojang mappings, LiteralText subclassing, instanceof, Biome Category, Tag, legacy Fabric v0, and unsafe arg drops`() {
        val official = tempDir.resolve("official-proj")
        writeSyntheticProject(
            official,
            emptyMap(),
            mappingsLine = """
                mappings loom.layered() {
                    officialMojangMappings()
                }
            """.trimIndent(),
        )
        val ctx = Fabric1182SdkContext(null)
        val rOff = Fabric1182GradleBuildPass(ctx).apply(official)
        assertTrue(rOff.refusals.any { it.ruleId == "fabric.1182.loom-plugin" && it.reason.contains("[UNSUPPORTED_LOADER_API]") }, rOff.refusals.toString())

        val badCode = tempDir.resolve("refusal-code-proj")
        writeSyntheticProject(
            badCode,
            mapOf(
                "com/synth/demo/BadApis.java" to """
                    package com.synth.demo;
                    import java.util.UUID;
                    import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
                    import net.fabricmc.fabric.api.network.ClientSidePacketRegistry;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.network.MessageType;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.tag.Tag;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.text.NbtText;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Util;
                    import net.minecraft.world.biome.Biome;
                    import net.minecraft.world.dimension.DimensionType;
                    public class BadApis {
                        static class MyText extends LiteralText {
                            MyText(String s) { super(s); }
                        }
                        public boolean isLit(Text t) {
                            return t instanceof LiteralText;
                        }
                        public Object nbt() {
                            return new NbtText.EntityNbtText("raw", false, "sel");
                        }
                        public Object biomeCat(net.minecraft.util.registry.RegistryEntry<Biome> b) {
                            BiomeSelectors.categories();
                            return Biome.getCategory(b);
                        }
                        public boolean dragon(DimensionType dt) {
                            return dt.hasEnderDragonFight();
                        }
                        public void unsafeDrop(PlayerEntity p, ServerPlayerEntity sp) {
                            p.sendSystemMessage(Text.of("x"), computeUuid());
                            sp.sendMessage(Text.of("chat"), MessageType.CHAT, Util.NIL_UUID);
                        }
                        private UUID computeUuid() { return UUID.randomUUID(); }
                        public Tag<?> oldTag() { return null; }
                        public Object oldNet() { return ClientSidePacketRegistry.INSTANCE; }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1182TypedApiPass(ctx).apply(badCode)
        val reasons = rBad.refusals.map { "${it.ruleId}:${it.reason}" }
        assertTrue(reasons.any { "fabric.1182.text-component-type" in it && "extends removed" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.text-component-type" in it && "instanceof" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.text-component-factory" in it && "NbtText" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.non-lossless" in it && "Biome.getCategory" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.non-lossless" in it && "BiomeSelectors.categories" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.non-lossless" in it && "net.minecraft.tag.Tag" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.non-lossless" in it && "hasEnderDragonFight" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.refusal.unsupported-loader-api" in it && "ClientSidePacketRegistry" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.chat.send-system-message" in it && "[EVALUATION_ORDER_UNSAFE]" in it }, reasons.toString())
        assertTrue(reasons.any { "fabric.1182.chat.send-system-message" in it && "[NON_LOSSLESS_FEATURE]" in it }, reasons.toString())
    }

    @Test
    fun `migrates data-only pack_mcmeta to format 10 and preserves open-ended minecraft dependency`() {
        val dataOnly = tempDir.resolve("data-only")
        writeSyntheticProject(
            dataOnly,
            emptyMap(),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":9,"description":"Data pack"}}""",
                "data/synthdemo/tags/items/test.json" to """{"values":[]}""",
            ),
            mcDependsJson = "\">=1.18.2\"",
        )
        val r = Fabric1182ResourceAndValidationPass(Fabric1182SdkContext(null)).apply(dataOnly)
        assertEquals(0, r.errorCount, "Unexpected refusals: ${r.refusals}")
        val mcmeta = dataOnly.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("\"pack_format\": 10"), mcmeta)
        val fmj = dataOnly.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"minecraft\": \">=1.18.2\""), fmj)
    }
}
