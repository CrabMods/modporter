package com.modporter.rules.fabric1192to1182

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
}
