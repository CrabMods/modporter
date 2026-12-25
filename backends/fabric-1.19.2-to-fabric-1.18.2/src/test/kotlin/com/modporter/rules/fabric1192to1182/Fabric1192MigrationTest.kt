package com.modporter.rules.fabric1192to1182

import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javassist.ClassPool
import javassist.CtField
import javassist.CtNewMethod
import javassist.Modifier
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

    private fun writeSyntheticProject(
        root: Path,
        javaFiles: Map<String, String>,
        mappingsLine: String = """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
        extraResources: Map<String, String> = emptyMap(),
        mcDependsJson: String = "\"~1.19.2\"",
    ) {
        val javaDir = root.resolve("src/main/java/com/synth/demo")
        val resDir = root.resolve("src/main/resources")
        Files.createDirectories(javaDir)
        Files.createDirectories(resDir)
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.5.1-bin.zip\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.19.2
            yarn_mappings=1.19.2+build.28
            loader_version=0.14.21
            fabric_version=0.77.0+1.19.2
            """.trimIndent() + "\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.0-SNAPSHOT'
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
    fun `backports Text factories empty nbt copyContentOnly Gradle build fabric_mod_json and pack_mcmeta`() {
        val proj = tempDir.resolve("text-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoText.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.EntityNbtDataSource;
                    import net.minecraft.text.MutableText;
                    import net.minecraft.text.Text;
                    import java.util.Optional;
                    public class DemoText {
                        public MutableText empty() { return Text.empty(); }
                        public MutableText lit(String s) { return Text.literal(s); }
                        public Text tr(String k, Object... a) { return Text.translatable(k, a); }
                        public Text kb(String k) { return Text.keybind(k); }
                        public Text sel(String p) { return Text.selector(p, Optional.empty()); }
                        public Text sc(String n, String o) { return Text.score(n, o); }
                        public Text nbt(String p, String s) { return Text.nbt(p, false, Optional.empty(), new EntityNbtDataSource(s)); }
                        public Text copy(Text t) { return t.copyContentOnly(); }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":9,"description":"Assets pack"}}""",
                "assets/synthdemo/lang/en_us.json" to """{"k":"v"}""",
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rBuild = Fabric1192GradleBuildPass(ctx).apply(proj)
        assertEquals(0, rBuild.errorCount, "Unexpected build refusals: ${rBuild.refusals}")
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected resource refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/DemoText.java").readText()
        assertTrue(java.contains("new LiteralText(\"\")"), java)
        assertTrue(java.contains("new LiteralText(s)"), java)
        assertTrue(java.contains("new TranslatableText(k, a)"), java)
        assertTrue(java.contains("new KeybindText(k)"), java)
        assertTrue(java.contains("new SelectorText(p, Optional.empty())"), java)
        assertTrue(java.contains("new ScoreText(n, o)"), java)
        assertTrue(java.contains("new NbtText.EntityNbtText(p, false, s, Optional.empty())"), java)
        assertTrue(java.contains("t.shallowCopy()"), java)
        assertFalse(java.contains("import net.minecraft.text.EntityNbtDataSource"), java)

        val props = proj.resolve("gradle.properties").readText()
        assertTrue(props.contains("minecraft_version=1.18.2"), props)
        val gradle = proj.resolve("build.gradle").readText()
        assertTrue(gradle.contains("id 'fabric-loom' version '1.8.13'"), gradle)
        val wrapper = proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue(wrapper.contains("gradle-8.10.2-bin.zip"), wrapper)

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"minecraft\": \"~1.18.2\""), fmj)
        val mcmeta = proj.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("\"pack_format\": 8"), mcmeta)
    }

    @Test
    fun `preserves shadowed user Text ScreenTexts comments and string literals`() {
        val proj = tempDir.resolve("shadow-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/ShadowGuard.java" to """
                    package com.synth.demo;
                    import net.minecraft.screen.ScreenTexts;
                    public class ShadowGuard {
                        // Text.literal("comment")
                        static class Text {
                            static Text literal(String s) { return new Text(); }
                        }
                        static class ScreenTexts {
                            static final String DONE = "local";
                        }
                        public Text userText() { return Text.literal("not-mc"); }
                        public String userScreenText() { return ScreenTexts.DONE; }
                        public String strLit() { return "Text.literal(\"x\")"; }
                        public net.minecraft.text.Text realMc() { return net.minecraft.text.Text.literal("real"); }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/ShadowGuard.java").readText()
        assertTrue(java.contains("// Text.literal(\"comment\")"), java)
        assertTrue(java.contains("return Text.literal(\"not-mc\");"), java)
        assertTrue(java.contains("return ScreenTexts.DONE;"), java)
        assertTrue(java.contains("\"Text.literal(\\\"x\\\")\""), java)
        assertTrue(java.contains("new net.minecraft.text.LiteralText(\"real\")"), java)
    }

    @Test
    fun `backports MC Random DimensionType Chat ResourceManager StringIdentifiable AbstractBlock and class renames`() {
        val proj = tempDir.resolve("api-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoApi.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.AbstractBlock;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.resource.Resource;
                    import net.minecraft.resource.ResourceManager;
                    import net.minecraft.screen.ScreenTexts;
                    import net.minecraft.server.PlayerManager;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.StringIdentifiable;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.random.Random;
                    import net.minecraft.world.dimension.DimensionType;
                    import com.mojang.serialization.Codec;
                    public class DemoApi extends Block {
                        public enum Mode implements StringIdentifiable {
                            A;
                            public static final Codec<Mode> CODEC = StringIdentifiable.createCodec(Mode::values);
                            @Override public String asString() { return "a"; }
                        }
                        public DemoApi(AbstractBlock.Settings settings) { super(settings); }
                        public Random makeRng() { return Random.create(7L); }
                        public int dimStats(DimensionType dt) {
                            return (dt.bedWorks() && dt.ultrawarm()) ? dt.height() + dt.minY() + dt.logicalHeight() : 0;
                        }
                        public void notifyAll(Entity e, ServerPlayerEntity sp, PlayerManager pm) {
                            e.sendMessage(ScreenTexts.DONE);
                            sp.sendMessage(Text.literal("hi"), true);
                            pm.broadcast(Text.literal("sys"), false);
                        }
                        public Resource loadRes(ResourceManager rm, Identifier id) throws Exception {
                            return rm.getResourceOrThrow(id);
                        }
                        public Object structMgr(ServerWorld sw) {
                            return sw.getStructureTemplateManager();
                        }
                        @Override
                        public void onStacksDropped(BlockState state, ServerWorld world, BlockPos pos, ItemStack stack, boolean dropExperience) {
                            super.onStacksDropped(state, world, pos, stack, dropExperience);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/DemoApi.java").readText()
        assertTrue(java.contains("import java.util.Random;"), java)
        assertFalse(java.contains("net.minecraft.util.math.random.Random"), java)
        assertTrue(java.contains("return new Random(7L);"), java)
        assertTrue(java.contains("dt.isBedWorking()"), java)
        assertTrue(java.contains("dt.isUltrawarm()"), java)
        assertTrue(java.contains("dt.getHeight()"), java)
        assertTrue(java.contains("dt.getMinimumY()"), java)
        assertTrue(java.contains("dt.getLogicalHeight()"), java)
        assertTrue(java.contains("e.sendSystemMessage(ScreenTexts.DONE, Util.NIL_UUID)"), java)
        assertTrue(java.contains("sp.sendMessage(new LiteralText(\"hi\"), MessageType.GAME_INFO, Util.NIL_UUID)"), java)
        assertTrue(java.contains("pm.broadcast(new LiteralText(\"sys\"), MessageType.SYSTEM, Util.NIL_UUID)"), java)
        assertTrue(java.contains("rm.getResource(id)"), java)
        assertTrue(java.contains("sw.getStructureManager()"), java)
        assertTrue(java.contains("import net.minecraft.client.gui.screen.ScreenTexts;"), java)
        assertTrue(java.contains("Arrays.stream(Mode.values())"), java)
        assertTrue(java.contains("onStacksDropped(BlockState state, ServerWorld world, BlockPos pos, ItemStack stack)"), java)
        assertFalse(java.contains("boolean dropExperience"), java)
    }

    @Test
    fun `backports Fabric Command API v2 to v1 and drops CommandRegistryAccess arguments`() {
        val proj = tempDir.resolve("cmd-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoCommands.java" to """
                    package com.synth.demo;
                    import com.mojang.brigadier.CommandDispatcher;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.minecraft.command.CommandRegistryAccess;
                    import net.minecraft.command.argument.BlockStateArgumentType;
                    import net.minecraft.server.command.CommandManager;
                    import net.minecraft.server.command.ServerCommandSource;
                    public class DemoCommands {
                        public static void register() {
                            CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
                                if (environment.dedicated) {
                                    BlockStateArgumentType.blockState(registryAccess);
                                }
                            });
                            CommandRegistrationCallback.EVENT.register((CommandDispatcher<ServerCommandSource> d, CommandRegistryAccess r, CommandManager.RegistrationEnvironment e) -> {
                                if (e.dedicated) {
                                    BlockStateArgumentType.blockState(r);
                                }
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/DemoCommands.java").readText()
        assertTrue(java.contains("import net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback;"), java)
        assertFalse(java.contains("command.v2.CommandRegistrationCallback"), java)
        assertFalse(java.contains("import net.minecraft.command.CommandRegistryAccess;"), java)
        assertTrue(java.contains("(dispatcher, dedicated) ->"), java)
        assertTrue(java.contains("(CommandDispatcher<ServerCommandSource> d, boolean dedicated) ->"), java)
        assertTrue(java.contains("if (dedicated)"), java)
        assertTrue(java.contains("BlockStateArgumentType.blockState()"), java)
    }

    @Test
    fun `backports PlayerEntity null PlayerPublicKey and Mixin World 8-arg constructors`() {
        val proj = tempDir.resolve("ctor-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/FakePlayer.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    public abstract class FakePlayer extends PlayerEntity {
                        public FakePlayer(World world, BlockPos pos, float yaw, GameProfile profile) {
                            super(world, pos, yaw, profile, null);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/WorldMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(World.class)
                    public abstract class WorldMixin extends World {
                        protected WorldMixin(Object a, Object b, Object c, Object d, boolean e, boolean f, long g, int maxChained) {
                            super(a, b, c, d, e, f, g, maxChained);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")

        val playerJava = proj.resolve("src/main/java/com/synth/demo/FakePlayer.java").readText()
        assertTrue(playerJava.contains("super(world, pos, yaw, profile);"), playerJava)
        val worldJava = proj.resolve("src/main/java/com/synth/demo/WorldMixin.java").readText()
        assertTrue(worldJava.contains("super(a, b, c, d, e, f, g);"), worldJava)
        assertFalse(worldJava.contains("maxChained"), worldJava)
    }

    @Test
    fun `refuses official Mojang mappings and non-lossless 1_19_2 features fail-closed`() {
        val mojangProj = tempDir.resolve("mojang-proj")
        writeSyntheticProject(
            mojangProj,
            mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"),
            mappingsLine = "mappings loom.officialMojangMappings()",
        )
        val ctx = Fabric1192SdkContext(null)
        val rBuild = Fabric1192GradleBuildPass(ctx).analyze(mojangProj)
        assertTrue(rBuild.refusals.any { it.reason.contains("[UNSUPPORTED_LOADER_API]") }, "Expected Mojang mapping refusal: ${rBuild.refusals}")

        val nonLosslessProj = tempDir.resolve("non-lossless-proj")
        writeSyntheticProject(
            nonLosslessProj,
            mapOf(
                "com/synth/demo/WildUpdateMod.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.option.SimpleOption;
                    import net.minecraft.entity.mob.WardenEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.message.SignedMessage;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.text.Text;
                    import net.minecraft.text.TextContent;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.dimension.DimensionType;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    public class WildUpdateMod extends Block implements TextContent {
                        public WildUpdateMod(Settings s) { super(s); }
                        public WardenEntity warden;
                        public SignedMessage signed;
                        public SimpleOption<Boolean> opt;
                        public Object lightTest(DimensionType dt) { return dt.monsterSpawnLightTest(); }
                        public void dynChat(ServerPlayerEntity sp, boolean flag) { sp.sendMessage(Text.literal("x"), flag); }
                        public void badCmd() {
                            CommandRegistrationCallback.EVENT.register((d, reg, env) -> {
                                if (env.integrated) { System.out.println(reg); }
                            });
                        }
                        @Override
                        public void onStacksDropped(BlockState s, ServerWorld w, BlockPos p, ItemStack st, boolean dropExp) {
                            if (dropExp) { super.onStacksDropped(s, w, p, st, true); }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rApi = Fabric1192TypedApiPass(ctx).analyze(nonLosslessProj)
        assertTrue(rApi.refusals.any { it.reason.contains("WardenEntity") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rApi.refusals}")
        assertTrue(rApi.refusals.any { it.reason.contains("SignedMessage") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rApi.refusals}")
        assertTrue(rApi.refusals.any { it.reason.contains("SimpleOption") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rApi.refusals}")
        assertTrue(rApi.refusals.any { it.reason.contains("TextContent") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rApi.refusals}")
        assertTrue(rApi.refusals.any { it.reason.contains("monsterSpawnLightTest") }, "${rApi.refusals}")
        assertTrue(rApi.refusals.any { it.reason.contains("dynamic boolean") }, "${rApi.refusals}")
        assertTrue(rApi.refusals.any { it.reason.contains("CommandRegistryAccess") }, "${rApi.refusals}")
        assertTrue(rApi.refusals.any { it.reason.contains("dropExp") }, "${rApi.refusals}")
    }

    @Test
    fun `backports dummy Mixin PlayerPublicKey super ctor while refusing real PlayerPublicKey usage`() {
        val proj = tempDir.resolve("mixin-ppk-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DummyClientPlayerMixin.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.client.network.AbstractClientPlayerEntity;
                    import net.minecraft.client.network.ClientPlayerEntity;
                    import net.minecraft.client.world.ClientWorld;
                    import net.minecraft.network.encryption.PlayerPublicKey;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ClientPlayerEntity.class)
                    public abstract class DummyClientPlayerMixin extends AbstractClientPlayerEntity {
                        public DummyClientPlayerMixin(ClientWorld world, GameProfile profile, PlayerPublicKey publicKey) {
                            super(world, profile, publicKey);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/DummyClientPlayerMixin.java").readText()
        assertFalse(java.contains("PlayerPublicKey"), java)
        assertTrue(java.contains("super(world, profile);"), java)

        val realUseProj = tempDir.resolve("real-ppk-proj")
        writeSyntheticProject(
            realUseProj,
            mapOf(
                "com/synth/demo/CryptoVerifier.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.encryption.PlayerPublicKey;
                    public class CryptoVerifier {
                        public PlayerPublicKey key;
                    }
                """.trimIndent(),
            ),
        )
        val rRefuse = Fabric1192TypedApiPass(ctx).analyze(realUseProj)
        assertTrue(rRefuse.refusals.any { it.reason.contains("PlayerPublicKey") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rRefuse.refusals}")
    }

    @Test
    fun `backports GameOptions SimpleOption getters BlockArgumentParser and ServerChunkManager getNoiseConfig`() {
        val proj = tempDir.resolve("opts-blockarg-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoClientAndWorld.java" to """
                    package com.synth.demo;
                    import com.mojang.brigadier.StringReader;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.option.GameOptions;
                    import net.minecraft.command.argument.BlockArgumentParser;
                    import net.minecraft.server.world.ServerChunkManager;
                    import net.minecraft.util.registry.Registry;
                    public class DemoClientAndWorld {
                        public int readDist(GameOptions options) {
                            options.getGamma().setValue(1.0);
                            return options.getViewDistance().getValue() + options.getMipmapLevels().getValue();
                        }
                        public BlockState parseFromReader(String raw) throws Exception {
                            return BlockArgumentParser.block(Registry.BLOCK, new StringReader(raw), true).blockState();
                        }
                        public BlockState parseFromString(String raw) throws Exception {
                            return BlockArgumentParser.block(Registry.BLOCK, raw, false).blockState();
                        }
                        public Object sampler(ServerChunkManager scm) {
                            return scm.getNoiseConfig().getMultiNoiseSampler();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/DemoClientAndWorld.java").readText()
        assertTrue(java.contains("options.gamma = 1.0;"), java)
        assertTrue(java.contains("options.viewDistance + options.mipmapLevels"), java)
        assertTrue(java.contains("new BlockArgumentParser(new StringReader(raw), false).parse(true).getBlockState()"), java)
        assertTrue(java.contains("new BlockArgumentParser(new StringReader(raw), false).parse(false).getBlockState()"), java)
        assertTrue(java.contains("scm.getChunkGenerator().getMultiNoiseSampler()"), java)
    }

    @Test
    fun `backports ResourceManager findResources entrySet loop and Resource getReader while refusing namespace predicate`() {
        val proj = tempDir.resolve("res-mgr-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/AttrLoader.java" to """
                    package com.synth.demo;
                    import java.io.BufferedReader;
                    import java.util.Map;
                    import net.minecraft.resource.Resource;
                    import net.minecraft.resource.ResourceManager;
                    import net.minecraft.util.Identifier;
                    public class AttrLoader {
                        public void load(ResourceManager manager) throws Exception {
                            for (Map.Entry<Identifier, Resource> entry : manager.findResources("attrs", id -> id.getPath().endsWith(".json")).entrySet()) {
                                Identifier key = entry.getKey();
                                try (BufferedReader reader = entry.getValue().getReader()) {
                                    System.out.println(key + ":" + reader.readLine());
                                }
                            }
                        }
                        public BufferedReader direct(Resource res) throws Exception {
                            return res.getReader();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/AttrLoader.java").readText()
        assertTrue(java.contains("for (Identifier __mpResId : manager.findResources(\"attrs\", id -> id.endsWith(\".json\")))"), java)
        assertTrue(java.contains("Identifier key = __mpResId;"), java)
        assertTrue(java.contains("manager.getResource(__mpResId).getInputStream()"), java)
        assertTrue(java.contains("res.getInputStream()"), java)
        assertFalse(java.contains(".getReader()"), java)

        val badProj = tempDir.resolve("res-mgr-ns-proj")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/NsLoader.java" to """
                    package com.synth.demo;
                    import java.util.Map;
                    import net.minecraft.resource.Resource;
                    import net.minecraft.resource.ResourceManager;
                    import net.minecraft.util.Identifier;
                    public class NsLoader {
                        public void load(ResourceManager manager) {
                            for (Map.Entry<Identifier, Resource> entry : manager.findResources("attrs", id -> id.getNamespace().equals("foo")).entrySet()) {
                                System.out.println(entry.getKey());
                            }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1192TypedApiPass(ctx).analyze(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.1192.resource.manager-api" && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rBad.refusals}")
    }

    @Test
    fun `backports split fabric-command-api-v2 and Jar classifier while refusing fabric-loot-api-v2 and SDK-missing 1_19_2 constants`() {
        val gradleProj = tempDir.resolve("split-fapi-proj")
        writeSyntheticProject(gradleProj, mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"))
        gradleProj.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.0-SNAPSHOT' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation fabricApi.module('fabric-command-api-v2', project.fabric_version)
            }
            task sourcesJar(type: Jar) {
                classifier = "sources"
            }
            """.trimIndent() + "\n"
        )
        val ctxNoSdk = Fabric1192SdkContext(null)
        val rBuild = Fabric1192GradleBuildPass(ctxNoSdk).apply(gradleProj)
        assertEquals(0, rBuild.errorCount, "Unexpected build refusals: ${rBuild.refusals}")
        val bg = gradleProj.resolve("build.gradle").readText()
        assertTrue(bg.contains("fabricApi.module('fabric-command-api-v1'"), bg)
        assertTrue(bg.contains("archiveClassifier = \"sources\""), bg)

        val lootProj = tempDir.resolve("loot-v2-proj")
        writeSyntheticProject(lootProj, mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"))
        lootProj.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.0-SNAPSHOT' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation fabricApi.module('fabric-loot-api-v2', project.fabric_version)
            }
            """.trimIndent() + "\n"
        )
        val rLoot = Fabric1192GradleBuildPass(ctxNoSdk).analyze(lootProj)
        assertTrue(rLoot.refusals.any { it.reason.contains("fabric-loot-api-v2") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rLoot.refusals}")

        // Synthetic paired bytecode JARs to test SDK-backed private inner @Mixin, concat @At, and missing 1.19.2 Items.SCULK
        fun writeJar(jarPath: Path, classes: List<Pair<String, ByteArray>>) {
            JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
                for ((name, bytes) in classes) {
                    jos.putNextEntry(JarEntry(name.replace('.', '/') + ".class"))
                    jos.write(bytes)
                    jos.closeEntry()
                }
            }
        }
        val srcPool = ClassPool(true)
        val mcRand = srcPool.makeInterface("net.minecraft.util.math.random.Random")
        val regEntry = srcPool.makeInterface("net.minecraft.util.registry.RegistryEntry")
        val sap19 = srcPool.makeClass("net.minecraft.block.sapling.SaplingGenerator")
        sap19.addMethod(CtNewMethod.make("protected net.minecraft.util.registry.RegistryEntry getTreeFeature(net.minecraft.util.math.random.Random r, boolean b) { return null; }", sap19))
        val to19 = srcPool.makeClass("net.minecraft.village.TradeOffers")
        val ebf19 = srcPool.makeClass("net.minecraft.village.TradeOffers\$EnchantBookFactory")
        ebf19.modifiers = Modifier.PUBLIC
        val items19 = srcPool.makeClass("net.minecraft.item.Items")
        items19.addField(CtField.make("public static final Object SCULK = null;", items19))
        items19.addField(CtField.make("public static final Object EMERALD = null;", items19))
        val srcJar = tempDir.resolve("src-1192.jar")
        writeJar(srcJar, listOf(mcRand, regEntry, sap19, to19, ebf19, items19).map { it.name to it.toBytecode() })

        val dstPool = ClassPool(true)
        val regEntry18 = dstPool.makeInterface("net.minecraft.util.registry.RegistryEntry")
        val sap18 = dstPool.makeClass("net.minecraft.block.sapling.SaplingGenerator")
        sap18.addMethod(CtNewMethod.make("protected net.minecraft.util.registry.RegistryEntry getTreeFeature(java.util.Random r, boolean b) { return null; }", sap18))
        val to18 = dstPool.makeClass("net.minecraft.village.TradeOffers")
        val ebf18 = dstPool.makeClass("net.minecraft.village.TradeOffers\$EnchantBookFactory")
        ebf18.modifiers = 0 // package-private in 1.18.2
        val items18 = dstPool.makeClass("net.minecraft.item.Items")
        items18.addField(CtField.make("public static final Object EMERALD = null;", items18))
        val dstJar = tempDir.resolve("dst-1182.jar")
        writeJar(dstJar, listOf(regEntry18, sap18, to18, ebf18, items18).map { it.name to it.toBytecode() })

        val sdkCtx = Fabric1192SdkContext(
            sdkPair = null,
            sourceIndexOverride = Fabric1192SdkContext.BytecodeIndex(listOf(srcJar)),
            targetIndexOverride = Fabric1192SdkContext.BytecodeIndex(listOf(dstJar)),
        )
        val bcProj = tempDir.resolve("bytecode-rules-proj")
        writeSyntheticProject(
            bcProj,
            mapOf(
                "com/synth/demo/SaplingMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.sapling.SaplingGenerator;
                    import net.minecraft.village.TradeOffers;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyVariable;
                    @Mixin(TradeOffers.EnchantBookFactory.class)
                    public class SaplingMixin {
                        @ModifyVariable(
                            method = "generate",
                            at = @At(
                                value = "INVOKE_ASSIGN",
                                target = "Lnet/minecraft/block/sapling/SaplingGenerator;getTreeFeature"
                                    + "(Lnet/minecraft/util/math/random/Random;Z)"
                                    + "Lnet/minecraft/util/registry/RegistryEntry;"
                            )
                        )
                        private Object hook(Object x) { return x; }
                    }
                """.trimIndent(),
            ),
        )
        val rBc = Fabric1192TypedApiPass(sdkCtx).apply(bcProj)
        assertEquals(0, rBc.errorCount, "Unexpected bytecode-rule refusals: ${rBc.refusals}")
        val bcJava = bcProj.resolve("src/main/java/com/synth/demo/SaplingMixin.java").readText()
        assertTrue(bcJava.contains("@Mixin(targets = \"net.minecraft.village.TradeOffers\$EnchantBookFactory\")"), bcJava)
        assertTrue(bcJava.contains("(Ljava/util/Random;Z)Lnet/minecraft/util/registry/RegistryEntry;"), bcJava)

        val sculkProj = tempDir.resolve("sculk-refuse-proj")
        writeSyntheticProject(
            sculkProj,
            mapOf(
                "com/synth/demo/SculkUse.java" to """
                    package com.synth.demo;
                    import net.minecraft.item.Items;
                    public class SculkUse {
                        public Object a() { return Items.EMERALD; }
                        public Object b() { return Items.SCULK; }
                    }
                """.trimIndent(),
            ),
        )
        val rSculk = Fabric1192TypedApiPass(sdkCtx).analyze(sculkProj)
        assertTrue(rSculk.refusals.any { it.ruleId == "fabric.1192.refusal.missing-target-member" && it.reason.contains("Items.SCULK") }, "${rSculk.refusals}")
        assertFalse(rSculk.refusals.any { it.reason.contains("Items.EMERALD") }, "${rSculk.refusals}")
    }

    @Test
    fun `backports SpawnRestriction register Entity hasPassenger overloads ServerWorld shouldTickBlockPos and PointOfInterestTypes refusal`() {
        val proj = tempDir.resolve("m3-mob-world-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/MobAndWorld.java" to """
                    package com.synth.demo;
                    import java.util.function.Predicate;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.entity.SpawnRestriction;
                    import net.minecraft.entity.mob.MobEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.Heightmap;
                    public class MobAndWorld {
                        public void init(EntityType<MobEntity> type) {
                            SpawnRestriction.register(type, SpawnRestriction.Location.ON_GROUND, Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, MobEntity::canMobSpawn);
                        }
                        public boolean check(Entity vehicle, MobEntity rider, Predicate<Entity> pred, ServerWorld world, BlockPos pos) {
                            return vehicle.hasPassenger(rider) && vehicle.hasPassenger(pred) && vehicle.hasPassenger(e -> e.isAlive()) && world.shouldTickBlockPos(pos);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/MobAndWorld.java").readText()
        assertTrue(java.contains("SpawnRestrictionAccessor.callRegister("), java)
        assertTrue(java.contains("vehicle.hasPassenger(rider)"), java)
        assertTrue(java.contains("vehicle.hasPassengerType(pred)"), java)
        assertTrue(java.contains("vehicle.hasPassengerType(e -> e.isAlive())"), java)
        assertTrue(java.contains("world.shouldTick(pos)"), java)

        val poiProj = tempDir.resolve("poi-refuse-proj")
        writeSyntheticProject(
            poiProj,
            mapOf(
                "com/synth/demo/PoiUse.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.poi.PointOfInterestTypes;
                    public class PoiUse {
                        public Object ref = PointOfInterestTypes.class;
                    }
                """.trimIndent(),
            ),
        )
        val rPoi = Fabric1192TypedApiPass(ctx).analyze(poiProj)
        assertTrue(rPoi.refusals.any { it.reason.contains("PointOfInterestTypes") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rPoi.refusals}")
    }

    @Test
    fun `backports MathHelper stream Screen clearAndInit and EntryListWidget renderList`() {
        val proj = tempDir.resolve("m3-gui-math-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoGuiAndMath.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.client.gui.widget.EntryListWidget;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.util.math.MathHelper;
                    public class DemoGuiAndMath {
                        public int[] ys(int seed, int lo, int hi) {
                            return MathHelper.stream(seed, lo, hi, 64).toArray();
                        }
                        public static class MyScreen extends Screen {
                            public void refresh() {
                                this.clearAndInit();
                            }
                        }
                        public static class MyList extends EntryListWidget<MyList.Entry> {
                            @Override
                            public void render(MatrixStack matrices, int mouseX, int mouseY, float delta) {
                                renderList(matrices, mouseX, mouseY, delta);
                            }
                            @Override
                            protected void renderList(MatrixStack matrices, int mouseX, int mouseY, float delta) {
                                super.renderList(matrices, mouseX, mouseY, delta);
                            }
                            public static class Entry extends EntryListWidget.Entry<Entry> {}
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/DemoGuiAndMath.java").readText()
        assertTrue(java.contains("__mpMathHelperStream(seed, lo, hi, 64).toArray()"), java)
        assertTrue(java.contains("private static java.util.stream.IntStream __mpMathHelperStream("), java)
        assertTrue(java.contains("this.clearChildren();"), java)
        assertTrue(java.contains("this.setFocused(null);"), java)
        assertTrue(java.contains("this.init();"), java)
        assertTrue(java.contains("protected void renderList(MatrixStack matrices, int __mpRowLeft, int __mpRowTop, int mouseX, int mouseY, float delta)"), java)
        assertTrue(java.contains("renderList(matrices, this.getRowLeft(), this.top + 4 - (int) this.getScrollAmount(), mouseX, mouseY, delta);"), java)
        assertTrue(java.contains("super.renderList(matrices, this.getRowLeft(), this.top + 4 - (int) this.getScrollAmount(), mouseX, mouseY, delta);"), java)
    }

    @Test
    fun `backports WorldRenderer processWorldEvent Redirect and Inject Mixin handlers to 1_18_2 4-arg signature`() {
        val proj = tempDir.resolve("world-renderer-mixin-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/MyWorldRendererMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.WorldRenderer;
                    import net.minecraft.client.sound.SoundInstance;
                    import net.minecraft.client.sound.SoundManager;
                    import net.minecraft.util.math.BlockPos;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(WorldRenderer.class)
                    public class MyWorldRendererMixin {
                        @Redirect(method = "processWorldEvent", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sound/SoundManager;play(Lnet/minecraft/client/sound/SoundInstance;)V"))
                        public void onPlay(SoundManager mgr, SoundInstance sound, int eventId, BlockPos pos, int data) {
                            mgr.play(sound);
                        }
                        @Inject(method = "processWorldEvent(ILnet/minecraft/util/math/BlockPos;I)V", at = @At("HEAD"))
                        private void onEvent(int eventId, BlockPos pos, int data, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1192SdkContext(null)
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/MyWorldRendererMixin.java").readText()
        assertTrue(java.contains("import net.minecraft.entity.player.PlayerEntity;"), java)
        assertTrue(java.contains("onPlay(SoundManager mgr, SoundInstance sound, PlayerEntity __mpSourcePlayer, int eventId, BlockPos pos, int data)"), java)
        assertTrue(java.contains("onEvent(PlayerEntity __mpSourcePlayer, int eventId, BlockPos pos, int data, CallbackInfo ci)"), java)
        assertTrue(java.contains("processWorldEvent(Lnet/minecraft/entity/player/PlayerEntity;ILnet/minecraft/util/math/BlockPos;I)V"), java)
    }
}
