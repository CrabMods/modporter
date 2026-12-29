package com.modporter.rules.fabric1192to1182

import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javassist.ClassPool
import javassist.CtField
import javassist.CtNewConstructor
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

    private fun fixtureSdk(
        sourceIndexOverride: Fabric1192SdkContext.BytecodeIndex? = null,
        targetIndexOverride: Fabric1192SdkContext.BytecodeIndex? = null,
        sourceModsOverride: Map<String, Fabric1192SdkContext.ModInfo> = emptyMap(),
        targetModsOverride: Map<String, Fabric1192SdkContext.ModInfo> = emptyMap(),
    ): Fabric1192SdkContext {
        fun platform(mc: String) = listOf("fabricloader", "fabric-api", "fabric").associateWith { id ->
            val version = if (id == "fabricloader") "0.16.10" else "0.77.0+$mc"
            Fabric1192SdkContext.ModInfo(id, version, tempDir.resolve("$mc-platform.jar"))
        }
        return Fabric1192SdkContext(sourceIndexOverride = sourceIndexOverride, targetIndexOverride = targetIndexOverride,
            sourceModsOverride = platform("1.19.2") + sourceModsOverride, targetModsOverride = platform("1.18.2") + targetModsOverride)
    }

    /** Exact descriptor fixtures, independent of any installed game SDK. */
    private fun contractSdk(
        sourceExtra: List<Path> = emptyList(),
        targetExtra: List<Path> = emptyList(),
        mods: Map<String, Fabric1192SdkContext.ModInfo> = emptyMap(),
        missingChat: Boolean = false,
    ): Fabric1192SdkContext {
        fun api(source: Boolean): Path {
            val pool = ClassPool(true)
            val types = mutableListOf<javassist.CtClass>()
            fun type(fqn: String) = pool.makeClass(fqn).also { types.add(it) }
            val text = type("net.minecraft.text.Text")
            text.addMethod(CtNewMethod.make("public static net.minecraft.text.Text literal(String s) { return null; }", text))
            text.addMethod(CtNewMethod.make("public static net.minecraft.text.Text translatable(String s, Object a, Object b) { return null; }", text))
            val screens = type(if (source) "net.minecraft.screen.ScreenTexts" else "net.minecraft.client.gui.screen.ScreenTexts")
            screens.addField(CtField.make("public static final net.minecraft.text.Text DONE = null;", screens))
            type("net.minecraft.network.MessageType")
            val player = type("net.minecraft.server.network.ServerPlayerEntity")
            val entity = type("net.minecraft.entity.Entity")
            val server = type("net.minecraft.server.MinecraftServer")
            val command = type("net.minecraft.server.command.ServerCommandSource")
            for (owner in listOf(player, entity, server, command)) {
                val method = when {
                    source -> "sendMessage(net.minecraft.text.Text msg)"
                    owner == command -> "sendFeedback(net.minecraft.text.Text msg, boolean broadcast)"
                    missingChat -> "sendSystemMessage(net.minecraft.text.Text msg, String wrong)"
                    else -> "sendSystemMessage(net.minecraft.text.Text msg, java.util.UUID id)"
                }
                owner.addMethod(CtNewMethod.make("public void $method {}", owner))
            }
            val rest = if (source) "boolean flag" else "net.minecraft.network.MessageType kind, java.util.UUID id"
            player.addMethod(CtNewMethod.make("public void sendMessage(net.minecraft.text.Text msg, $rest) {}", player))
            val serverWorld = type("net.minecraft.server.world.ServerWorld")
            val players = CtNewMethod.make("public java.util.List getPlayers() { return null; }", serverWorld)
            players.genericSignature = "()Ljava/util/List<Lnet/minecraft/server/network/ServerPlayerEntity;>;"
            serverWorld.addMethod(players)
            val block = type("net.minecraft.block.Block")
            type("net.minecraft.block.BlockState")
            type("net.minecraft.util.math.BlockPos")
            type("net.minecraft.item.ItemStack")
            val flag = if (source) ", boolean flag" else ""
            block.addMethod(CtNewMethod.make("public void onStacksDropped(net.minecraft.block.BlockState s, " +
                "net.minecraft.server.world.ServerWorld w, net.minecraft.util.math.BlockPos p, net.minecraft.item.ItemStack i$flag) {}", block))
            val world = type("net.minecraft.world.World")
            type("net.minecraft.world.MutableWorldProperties")
            type("net.minecraft.util.registry.RegistryKey")
            type("net.minecraft.util.registry.RegistryEntry")
            val limit = if (source) ", int limit" else ""
            world.addConstructor(CtNewConstructor.make("protected World(net.minecraft.world.MutableWorldProperties a, " +
                "net.minecraft.util.registry.RegistryKey b, net.minecraft.util.registry.RegistryEntry c, " +
                "java.util.function.Supplier d, boolean e, boolean f, long g$limit) {}", world))
            val jar = Files.createTempFile(tempDir, "contracts-", ".jar")
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                for (type in types) {
                    out.putNextEntry(JarEntry(type.name.replace('.', '/') + ".class"))
                    out.write(type.toBytecode())
                    out.closeEntry()
                }
            }
            return jar
        }
        return fixtureSdk(
            sourceIndexOverride = Fabric1192SdkContext.BytecodeIndex(listOf(api(true)) + sourceExtra),
            targetIndexOverride = Fabric1192SdkContext.BytecodeIndex(targetExtra + listOf(api(false))),
            targetModsOverride = mods,
        )
    }

    @Test
    fun `refuse unbound CurseMaven file dependencies without publishing Gradle Java or metadata edits`() {
        val coordinates = listOf(
            """compileOnly("curse.maven:compile-123:456")""",
            """customMain("curse.maven:custom-123:456")""",
            """compileOnly group: "curse.maven", name: "widget-123", version: "456" """.trim(),
            """modImplementation("curse.maven:label-12002:${'$'}{project.file_id}")""",
            """modApi include("curse.maven:wrapped-321:${'$'}{project.file_id}")""",
            """modImplementation(include("curse.maven:other-321:${'$'}fileId"))""",
            """modApi 'curse.maven:renamed-4096:123456-sources-123457'""",
            """include(modImplementation("curse.maven:other-321:456"))""",
            """add("modRuntimeOnly", "curse.maven:library-543:987")""",
        )
        for ((index, dependency) in coordinates.withIndex()) {
            val root = tempDir.resolve("unverified-$index")
            writeSyntheticProject(root, mapOf("Example.java" to """
                import net.minecraft.text.Text;
                class Example { Text title() { return Text.literal("title"); } }
            """.trimIndent()))
            val build = root.resolve("build.gradle")
            build.writeText(build.readText().replace("dependencies {", "dependencies {\n    $dependency"))
            fun snapshot() = Files.walk(root).use { files ->
                files.filter { Files.isRegularFile(it) }.toList().associateWith { Files.readAllBytes(it).toList() }
            }
            val before = snapshot()
            val sdk = fixtureSdk(targetModsOverride = mapOf(
                "label" to Fabric1192SdkContext.ModInfo("label", "1.0", root.resolve("unrelated.jar")),
            ))
            val result = Fabric1192GradleBuildPass(sdk).apply(root)
            val refusal = result.refusals.single { it.ruleId == "fabric.1192.dependency-coord" }
            assertTrue(refusal.reason.contains("[MISSING_TARGET_SDK]") && refusal.reason.contains("curse.maven:"))
            assertEquals(build, refusal.file)
            assertTrue(build.readText().lines()[refusal.line - 1].contains(dependency))
            Fabric1192TypedApiPass(sdk).apply(root)
            Fabric1192ResourceAndValidationPass(sdk).apply(root)
            assertTrue(sdk.stagedWrites.isEmpty())
            assertEquals(before, snapshot())
        }
    }

    @Test
    fun `only actual project dependencies are checked including Kotlin DSL calls`() {
        val root = tempDir.resolve("declarations")
        writeSyntheticProject(root, emptyMap())
        val build = root.resolve("build.gradle.kts")
        Files.move(root.resolve("build.gradle"), build)
        val script = """
            plugins { id("fabric-loom") version "1.0-SNAPSHOT" }
            buildscript { dependencies { classpath("curse.maven:tool-777:99") } }
            dependencies {
                mappings("net.fabricmc:yarn:1.19.2+build.28:v2")
                // modImplementation("curse.maven:comment-777:99")
                val message = "curse.maven:text-777:99"
                println("curse.maven:log-777:99")
                add("testFixtures", "curse.maven:fixture-777:99")
                modApi(project("curse.maven:unrelated-777:99"))
                modImplementation("org.example:tool:1.0") { because("curse.maven:reason-777:99") }
            }
        """.trimIndent()
        build.writeText(script)
        val preview = Fabric1192GradleBuildPass(fixtureSdk()).analyze(root)
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertEquals(script, build.readText())
        build.writeText(script.replace("org.example:tool:1.0", "curse.maven:real-777:99"))
        val blocked = Fabric1192GradleBuildPass(fixtureSdk()).analyze(root)
        assertEquals(1, blocked.refusals.count { it.reason.contains("curse.maven:real-777:99") })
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
        val ctx = fixtureSdk()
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
        val ctx = fixtureSdk()
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")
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
        val ctx = contractSdk()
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
        val ctx = fixtureSdk()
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
                    import net.minecraft.world.MutableWorldProperties;
                    import net.minecraft.util.registry.RegistryKey;
                    import net.minecraft.util.registry.RegistryEntry;
                    import java.util.function.Supplier;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(World.class)
                    public abstract class WorldMixin extends World {
                        protected WorldMixin(MutableWorldProperties a, RegistryKey b, RegistryEntry c, Supplier d, boolean e, boolean f, long g, int maxChained) {
                            super(a, b, c, d, e, f, g, maxChained);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = contractSdk()
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")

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
        val ctx = contractSdk()
        val rBuild = Fabric1192GradleBuildPass(fixtureSdk()).analyze(mojangProj)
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
        val ctx = fixtureSdk()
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
        val ctx = fixtureSdk()
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")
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
                        public java.util.Set<Identifier> keys(ResourceManager manager) {
                            for (Identifier id : manager.findResources("attrs", p -> p.getPath().endsWith(".json")).keySet()) {
                                System.out.println(id);
                            }
                            return manager.findResources("attrs", p -> p.getPath().endsWith(".json")).keySet();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = fixtureSdk()
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/AttrLoader.java").readText()
        assertTrue(java.contains("for (Identifier __mpResId : manager.findResources(\"attrs\", id -> id.endsWith(\".json\")))"), java)
        assertTrue(java.contains("Identifier key = __mpResId;"), java)
        assertTrue(java.contains("manager.getResource(__mpResId).getInputStream()"), java)
        assertTrue(java.contains("res.getInputStream()"), java)
        assertTrue(java.contains("for (Identifier id : manager.findResources(\"attrs\", p -> p.endsWith(\".json\")))"), java)
        assertTrue(java.contains("return new java.util.LinkedHashSet<>(manager.findResources(\"attrs\", p -> p.endsWith(\".json\")));"), java)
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
        val ctxNoSdk = fixtureSdk()
        val rBuild = Fabric1192GradleBuildPass(ctxNoSdk).apply(gradleProj)
        assertEquals(0, rBuild.errorCount, "Unexpected build refusals: ${rBuild.refusals}")
        val rResSplit = Fabric1192ResourceAndValidationPass(ctxNoSdk).apply(gradleProj)
        assertEquals(0, rResSplit.errorCount, "Unexpected resource refusals: ${rResSplit.refusals}")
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

        val sdkCtx = fixtureSdk(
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
        val rBcRes = Fabric1192ResourceAndValidationPass(sdkCtx).apply(bcProj)
        assertEquals(0, rBcRes.errorCount, "Unexpected bytecode-rule validation refusals: ${rBcRes.refusals}")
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
        val ctx = fixtureSdk()
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")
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
        val ctx = fixtureSdk()
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")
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
        val ctx = fixtureSdk()
        val rApi = Fabric1192TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected validation refusals: ${rRes.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/MyWorldRendererMixin.java").readText()
        assertTrue(java.contains("import net.minecraft.entity.player.PlayerEntity;"), java)
        assertTrue(java.contains("onPlay(SoundManager mgr, SoundInstance sound, PlayerEntity __mpSourcePlayer, int eventId, BlockPos pos, int data)"), java)
        assertTrue(java.contains("onEvent(PlayerEntity __mpSourcePlayer, int eventId, BlockPos pos, int data, CallbackInfo ci)"), java)
        assertTrue(java.contains("processWorldEvent(Lnet/minecraft/entity/player/PlayerEntity;ILnet/minecraft/util/math/BlockPos;I)V"), java)
    }

    @Test
    fun `refuses static imports and static field or method scopes of 1_19_2-only types including PointOfInterestTypes`() {
        val proj = tempDir.resolve("static-poi-refuse")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/StaticPoiImport.java" to """
                    package com.synth.demo;
                    import static net.minecraft.world.poi.PointOfInterestTypes.ARMORER;
                    public class StaticPoiImport {
                        public Object a() { return ARMORER; }
                    }
                """.trimIndent(),
                "com/synth/demo/StaticPoiFqn.java" to """
                    package com.synth.demo;
                    public class StaticPoiFqn {
                        public Object a() { return net.minecraft.world.poi.PointOfInterestTypes.ARMORER; }
                        public Object b() { return net.minecraft.world.poi.PointOfInterestTypes.register(null, null, null, 1, 1); }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = fixtureSdk()
        val rApi = Fabric1192TypedApiPass(ctx).analyze(proj)
        assertTrue(rApi.refusals.any { it.file.fileName.toString() == "StaticPoiImport.java" && it.reason.contains("PointOfInterestTypes") }, "${rApi.refusals}")
        assertTrue(rApi.refusals.any { it.file.fileName.toString() == "StaticPoiFqn.java" && it.reason.contains("PointOfInterestTypes") }, "${rApi.refusals}")

        // Validation pass directly also rejects lingering static imports/references in analyze()
        val valCtx = fixtureSdk()
        val rVal = Fabric1192ResourceAndValidationPass(valCtx).analyze(proj)
        assertTrue(rVal.refusals.any { it.ruleId == "fabric.1192.validate-no-1192-only-imports" && it.reason.contains("PointOfInterestTypes") }, "${rVal.refusals}")
    }

    @Test
    fun `stages cross-pass writes atomically and leaves zero disk edits on refusal or analyze dry-run`() {
        // Case A: Pass 1 succeeds cleanly, Pass 2 modifies Clean.java AND refuses Bad.java -> zero disk writes anywhere
        val projA = tempDir.resolve("atomic-pass2-refusal")
        writeSyntheticProject(
            projA,
            mapOf(
                "com/synth/demo/Clean.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.Text;
                    public class Clean { public Text hi() { return Text.literal("hi"); } }
                """.trimIndent(),
                "com/synth/demo/Bad.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.mob.WardenEntity;
                    public class Bad { public WardenEntity w; }
                """.trimIndent(),
            ),
        )
        val beforePropsA = projA.resolve("gradle.properties").readText()
        val beforeBuildA = projA.resolve("build.gradle").readText()
        val beforeCleanA = projA.resolve("src/main/java/com/synth/demo/Clean.java").readText()
        val beforeFmjA = projA.resolve("src/main/resources/fabric.mod.json").readText()

        val ctxA = fixtureSdk()
        assertEquals(0, Fabric1192GradleBuildPass(ctxA).apply(projA).errorCount)
        assertTrue(ctxA.stagedWrites.isNotEmpty(), "Pass 1 should stage writes in memory without flushing")
        assertEquals(beforePropsA, projA.resolve("gradle.properties").readText(), "Pass 1 must not flush to disk before Pass 3")
        val rApiA = Fabric1192TypedApiPass(ctxA).apply(projA)
        assertTrue(rApiA.errorCount > 0, "Pass 2 should refuse WardenEntity")
        assertTrue(ctxA.hasPriorRefusal)
        assertTrue(ctxA.stagedWrites.isEmpty(), "Refusal must clear all staged writes")
        Fabric1192ResourceAndValidationPass(ctxA).apply(projA)

        assertEquals(beforePropsA, projA.resolve("gradle.properties").readText())
        assertEquals(beforeBuildA, projA.resolve("build.gradle").readText())
        assertEquals(beforeCleanA, projA.resolve("src/main/java/com/synth/demo/Clean.java").readText())
        assertEquals(beforeFmjA, projA.resolve("src/main/resources/fabric.mod.json").readText())

        // Case B: Pass 1 & Pass 2 succeed cleanly, Pass 3 refuses invalid pack.mcmeta -> zero disk writes anywhere
        val projB = tempDir.resolve("atomic-pass3-refusal")
        writeSyntheticProject(
            projB,
            mapOf(
                "com/synth/demo/Clean.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.Text;
                    public class Clean { public Text hi() { return Text.literal("hi"); } }
                """.trimIndent(),
            ),
            extraResources = mapOf("pack.mcmeta" to "{ not valid json"),
        )
        val beforePropsB = projB.resolve("gradle.properties").readText()
        val beforeCleanB = projB.resolve("src/main/java/com/synth/demo/Clean.java").readText()
        val beforeFmjB = projB.resolve("src/main/resources/fabric.mod.json").readText()

        val ctxB = fixtureSdk()
        assertEquals(0, Fabric1192GradleBuildPass(ctxB).apply(projB).errorCount)
        assertEquals(0, Fabric1192TypedApiPass(ctxB).apply(projB).errorCount)
        val rResB = Fabric1192ResourceAndValidationPass(ctxB).apply(projB)
        assertTrue(rResB.errorCount > 0, "Pass 3 should refuse malformed pack.mcmeta")
        assertEquals(beforePropsB, projB.resolve("gradle.properties").readText())
        assertEquals(beforeCleanB, projB.resolve("src/main/java/com/synth/demo/Clean.java").readText())
        assertEquals(beforeFmjB, projB.resolve("src/main/resources/fabric.mod.json").readText())

        // Case C: analyze() dry-run validates staged post-transform Java AST without writing to disk
        val projC = tempDir.resolve("atomic-dry-run")
        writeSyntheticProject(
            projC,
            mapOf(
                "com/synth/demo/Clean.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.math.random.Random;
                    public class Clean { public Random r() { return Random.create(); } }
                """.trimIndent(),
            ),
        )
        val beforeCleanC = projC.resolve("src/main/java/com/synth/demo/Clean.java").readText()
        val ctxC = fixtureSdk()
        assertEquals(0, Fabric1192GradleBuildPass(ctxC).analyze(projC).errorCount)
        assertEquals(0, Fabric1192TypedApiPass(ctxC).analyze(projC).errorCount)
        val rResC = Fabric1192ResourceAndValidationPass(ctxC).analyze(projC)
        assertEquals(0, rResC.errorCount, "Dry-run validation should pass against staged AST: ${rResC.refusals}")
        assertTrue("fabric.1192.validate-no-1192-only-imports" in rResC.acceptedMatches)
        assertTrue(ctxC.stagedWrites.isEmpty())
        assertEquals(beforeCleanC, projC.resolve("src/main/java/com/synth/demo/Clean.java").readText())
    }

    @Test
    fun `SpawnRestriction register enforces fabric-object-builder-api-v1 dependency and target SDK SpawnRestrictionAccessor bytecode`() {
        fun writeJar(jarPath: Path, classes: List<Pair<String, ByteArray>>) {
            JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
                for ((name, bytes) in classes) {
                    jos.putNextEntry(JarEntry(name.replace('.', '/') + ".class"))
                    jos.write(bytes)
                    jos.closeEntry()
                }
            }
        }
        val spawnJava = """
            package com.synth.demo;
            import net.minecraft.entity.EntityType;
            import net.minecraft.entity.SpawnRestriction;
            import net.minecraft.entity.mob.MobEntity;
            import net.minecraft.world.Heightmap;
            public class SpawnDemo {
                public void init(EntityType<MobEntity> type) {
                    SpawnRestriction.register(type, SpawnRestriction.Location.ON_GROUND, Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, MobEntity::canMobSpawn);
                }
            }
        """.trimIndent()

        // Negative 1: split-module build.gradle omitting fabric-object-builder-api-v1 -> [UNSUPPORTED_LOADER_API]
        val noObjDepProj = tempDir.resolve("spawn-no-obj-dep")
        writeSyntheticProject(noObjDepProj, mapOf("com/synth/demo/SpawnDemo.java" to spawnJava))
        noObjDepProj.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.0-SNAPSHOT' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation fabricApi.module('fabric-command-api-v2', project.fabric_version)
            }
            """.trimIndent() + "\n"
        )
        val beforeNoObj = noObjDepProj.resolve("src/main/java/com/synth/demo/SpawnDemo.java").readText()
        val ctxNoObj = fixtureSdk()
        val rNoObj = Fabric1192TypedApiPass(ctxNoObj).apply(noObjDepProj)
        assertTrue(rNoObj.refusals.any { it.ruleId == "fabric.1192.fapi.spawn-restriction" && it.reason.contains("[UNSUPPORTED_LOADER_API]") }, "${rNoObj.refusals}")
        assertEquals(beforeNoObj, noObjDepProj.resolve("src/main/java/com/synth/demo/SpawnDemo.java").readText())

        // Negative 2: target SDK bytecode missing SpawnRestrictionAccessor#callRegister -> [MISSING_TARGET_SDK]
        val missingPool = ClassPool(true)
        val dummyCls = missingPool.makeClass("net.minecraft.entity.SpawnRestriction")
        val missingTargetJar = tempDir.resolve("target-missing-accessor.jar")
        writeJar(missingTargetJar, listOf(dummyCls.name to dummyCls.toBytecode()))
        val missingSdkProj = tempDir.resolve("spawn-missing-sdk")
        writeSyntheticProject(missingSdkProj, mapOf("com/synth/demo/SpawnDemo.java" to spawnJava))
        val ctxMissingSdk = fixtureSdk(
            targetIndexOverride = Fabric1192SdkContext.BytecodeIndex(listOf(missingTargetJar)),
        )
        val rMissingSdk = Fabric1192TypedApiPass(ctxMissingSdk).apply(missingSdkProj)
        assertTrue(rMissingSdk.refusals.any { it.ruleId == "fabric.1192.fapi.spawn-restriction" && it.reason.contains("[MISSING_TARGET_SDK]") }, "${rMissingSdk.refusals}")

        // Positive: split fabric-object-builder-api-v1 + target SDK having SpawnRestrictionAccessor#callRegister -> PASS
        val okPool = ClassPool(true)
        val accessor = okPool.makeInterface("net.fabricmc.fabric.mixin.object.builder.SpawnRestrictionAccessor")
        accessor.addMethod(CtNewMethod.make("public static void callRegister(Object a, Object b, Object c, Object d) {}", accessor))
        val okTargetJar = tempDir.resolve("target-with-accessor.jar")
        writeJar(okTargetJar, listOf(accessor.name to accessor.toBytecode()))
        val okProj = tempDir.resolve("spawn-ok-split")
        writeSyntheticProject(okProj, mapOf("com/synth/demo/SpawnDemo.java" to spawnJava))
        okProj.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.0-SNAPSHOT' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation fabricApi.module('fabric-object-builder-api-v1', project.fabric_version)
            }
            """.trimIndent() + "\n"
        )
        val ctxOk = fixtureSdk(
            targetIndexOverride = Fabric1192SdkContext.BytecodeIndex(listOf(okTargetJar)),
        )
        assertEquals(0, Fabric1192TypedApiPass(ctxOk).apply(okProj).errorCount)
        assertEquals(0, Fabric1192ResourceAndValidationPass(ctxOk).apply(okProj).errorCount)
        assertTrue(okProj.resolve("src/main/java/com/synth/demo/SpawnDemo.java").readText().contains("SpawnRestrictionAccessor.callRegister("))
    }

    @Test
    fun `refuses unknown datapack tag vanilla IDs and missing third-party fabric_mod_json dependencies fail-closed`() {
        val pool = ClassPool(true)
        val blocks = pool.makeClass("net.minecraft.block.Blocks")
        blocks.addField(CtField.make("public static final Object GRAVEL = null;", blocks))
        blocks.addField(CtField.make("public static final Object STONE = null;", blocks))
        val items = pool.makeClass("net.minecraft.item.Items")
        items.addField(CtField.make("public static final Object DIAMOND = null;", items))
        val targetJar = tempDir.resolve("target-vanilla-ids.jar")
        JarOutputStream(Files.newOutputStream(targetJar)).use { jos ->
            for (c in listOf(blocks, items)) {
                jos.putNextEntry(JarEntry(c.name.replace('.', '/') + ".class"))
                jos.write(c.toBytecode())
                jos.closeEntry()
            }
        }
        val targetIdx = Fabric1192SdkContext.BytecodeIndex(listOf(targetJar))
        val baseTargetMods = mapOf(
            "fabric-api" to Fabric1192SdkContext.ModInfo("fabric-api", "0.77.0+1.18.2", targetJar),
            "fabric-command-api-v1" to Fabric1192SdkContext.ModInfo("fabric-command-api-v1", "1.1.10+d7c144a860", targetJar),
        )

        // Negative 1: non-optional minecraft:suspicious_gravel in data/c/tags/items/gravel.json -> refused fail-closed, 0 disk writes
        val badTagProj = tempDir.resolve("bad-tag-proj")
        writeSyntheticProject(
            badTagProj,
            mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"),
            extraResources = mapOf(
                "data/c/tags/items/gravel.json" to """{"replace":false,"values":["minecraft:gravel","minecraft:suspicious_gravel"]}""",
            ),
        )
        val beforeTagFmj = badTagProj.resolve("src/main/resources/fabric.mod.json").readText()
        val ctxBadTag = fixtureSdk(targetIndexOverride = targetIdx, targetModsOverride = baseTargetMods)
        val rBadTag = Fabric1192ResourceAndValidationPass(ctxBadTag).apply(badTagProj)
        assertTrue(rBadTag.refusals.any { it.ruleId == "fabric.1192.datapack-tags" && it.reason.contains("minecraft:suspicious_gravel") }, "${rBadTag.refusals}")
        assertEquals(beforeTagFmj, badTagProj.resolve("src/main/resources/fabric.mod.json").readText())

        // Positive 1: valid 1.18.2 tag entry + optional 1.20 entry (required=false) -> PASS
        val okTagProj = tempDir.resolve("ok-tag-proj")
        writeSyntheticProject(
            okTagProj,
            mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"),
            extraResources = mapOf(
                "data/c/tags/items/gravel.json" to """{"replace":false,"values":["minecraft:gravel","minecraft:diamond",{"id":"minecraft:suspicious_gravel","required":false}]}""",
            ),
        )
        val ctxOkTag = fixtureSdk(targetIndexOverride = targetIdx, targetModsOverride = baseTargetMods)
        val rOkTag = Fabric1192ResourceAndValidationPass(ctxOkTag).apply(okTagProj)
        assertEquals(0, rOkTag.errorCount, "Valid/optional tag entries should pass: ${rOkTag.refusals}")

        // Negative 2: unported 3rd-party required dependency "sodium" in fabric.mod.json -> refused [MISSING_TARGET_SDK], 0 disk writes
        val sodiumProj = tempDir.resolve("sodium-dep-proj")
        writeSyntheticProject(sodiumProj, mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"))
        sodiumProj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"sodiumaddon","version":"1.0.0","depends":{"minecraft":"~1.19.2","sodium":"*"}}"""
        )
        val beforeSodiumFmj = sodiumProj.resolve("src/main/resources/fabric.mod.json").readText()
        val ctxSodium = fixtureSdk(targetIndexOverride = targetIdx, targetModsOverride = baseTargetMods)
        val rSodium = Fabric1192ResourceAndValidationPass(ctxSodium).apply(sodiumProj)
        assertTrue(rSodium.refusals.any { it.ruleId == "fabric.1192.mod-json" && it.reason.contains("sodium") && it.reason.contains("[MISSING_TARGET_SDK]") }, "${rSodium.refusals}")
        assertEquals(beforeSodiumFmj, sodiumProj.resolve("src/main/resources/fabric.mod.json").readText())
    }

    @Test
    fun `backports MinecraftClient startIntegratedServer Inject when extra 1_19_2 params are unused and refuses when used`() {
        val okProj = tempDir.resolve("mc-start-server-ok")
        writeSyntheticProject(
            okProj,
            mapOf(
                "com/synth/demo/ClientMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.resource.ResourcePackManager;
                    import net.minecraft.server.SaveLoader;
                    import net.minecraft.world.level.storage.LevelStorage;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(MinecraftClient.class)
                    public class ClientMixin {
                        @Inject(method = "startIntegratedServer", at = @At("HEAD"))
                        private void preStart(String levelName, LevelStorage.Session session, ResourcePackManager dataPackManager, SaveLoader saveLoader, CallbackInfo ci) {
                            System.out.println(levelName);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctxOk = fixtureSdk()
        assertEquals(0, Fabric1192TypedApiPass(ctxOk).apply(okProj).errorCount)
        assertEquals(0, Fabric1192ResourceAndValidationPass(ctxOk).apply(okProj).errorCount)
        val okJava = okProj.resolve("src/main/java/com/synth/demo/ClientMixin.java").readText()
        assertTrue(okJava.contains("private void preStart(String levelName, CallbackInfo ci)"), okJava)
        assertFalse(okJava.contains("SaveLoader"), okJava)

        val badProj = tempDir.resolve("mc-start-server-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/ClientMixinBad.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.resource.ResourcePackManager;
                    import net.minecraft.server.SaveLoader;
                    import net.minecraft.world.level.storage.LevelStorage;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(MinecraftClient.class)
                    public class ClientMixinBad {
                        @Inject(method = "startIntegratedServer", at = @At("HEAD"))
                        private void preStart(String levelName, LevelStorage.Session session, ResourcePackManager dataPackManager, SaveLoader saveLoader, CallbackInfo ci) {
                            System.out.println(saveLoader);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctxBad = fixtureSdk()
        val rBad = Fabric1192TypedApiPass(ctxBad).analyze(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.1192.mixin.mc-start-integrated-server" && it.reason.contains("saveLoader") }, "${rBad.refusals}")
    }

    @Test
    fun `backports ClientMain and IntegratedServer init Mixins while refusing ApiServices usage and preserves fabric_mod_json u0024 escapes`() {
        val okProj = tempDir.resolve("stutter-style-ok")
        writeSyntheticProject(
            okProj,
            mapOf(
                "com/synth/demo/ClientMainMixin.java" to """
                    package com.synth.demo;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(net.minecraft.client.main.Main.class)
                    public class ClientMainMixin {
                        @Inject(method = "main([Ljava/lang/String;Z)V", at = @At("HEAD"))
                        private static void boost(CallbackInfo ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/IntegratedServerMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.resource.ResourcePackManager;
                    import net.minecraft.server.SaveLoader;
                    import net.minecraft.server.WorldGenerationProgressListenerFactory;
                    import net.minecraft.util.ApiServices;
                    import net.minecraft.world.level.storage.LevelStorage;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(net.minecraft.server.integrated.IntegratedServer.class)
                    public class IntegratedServerMixin {
                        @Inject(method = "<init>", at = @At("RETURN"))
                        public void onInit(Thread t, MinecraftClient client, LevelStorage.Session session, ResourcePackManager packs, SaveLoader loader, ApiServices apiServices, WorldGenerationProgressListenerFactory progress, CallbackInfo ci) {
                            t.setPriority(7);
                        }
                    }
                """.trimIndent(),
            ),
        )
        okProj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"sleepdemo","version":"${'$'}{version}","entrypoints":{"main":["com.synth.demo.Outer\u0024Inner"]},"depends":{"minecraft":"1.19.2","fabric":"*"}}"""
        )
        val ctxOk = fixtureSdk()
        assertEquals(0, Fabric1192TypedApiPass(ctxOk).apply(okProj).errorCount)
        assertEquals(0, Fabric1192ResourceAndValidationPass(ctxOk).apply(okProj).errorCount)
        val mainJava = okProj.resolve("src/main/java/com/synth/demo/ClientMainMixin.java").readText()
        assertTrue(mainJava.contains("main([Ljava/lang/String;)V"), mainJava)
        val srvJava = okProj.resolve("src/main/java/com/synth/demo/IntegratedServerMixin.java").readText()
        assertTrue(srvJava.contains("MinecraftSessionService __mpSessionService"), srvJava)
        assertTrue(srvJava.contains("GameProfileRepository __mpProfileRepo"), srvJava)
        assertTrue(srvJava.contains("UserCache __mpUserCache"), srvJava)
        assertFalse(srvJava.contains("ApiServices"), srvJava)
        val fmj = okProj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("""Outer\u0024Inner"""), fmj)
        assertTrue(fmj.contains("""${'$'}{version}"""), fmj)

        val badProj = tempDir.resolve("api-services-used")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/BadApiUse.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.ApiServices;
                    public class BadApiUse { public ApiServices services; }
                """.trimIndent(),
            ),
        )
        val ctxBad = fixtureSdk()
        val rBad = Fabric1192TypedApiPass(ctxBad).analyze(badProj)
        assertTrue(rBad.refusals.any { it.reason.contains("ApiServices") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rBad.refusals}")
    }

    @Test
    fun `backports BackgroundRenderer applyFog Inject when 1_19_2 tickDelta is unused and refuses when used`() {
        val okProj = tempDir.resolve("bg-fog-ok")
        writeSyntheticProject(
            okProj,
            mapOf(
                "com/synth/demo/FogMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.BackgroundRenderer;
                    import net.minecraft.client.render.BackgroundRenderer.FogType;
                    import net.minecraft.client.render.Camera;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(BackgroundRenderer.class)
                    public class FogMixin {
                        @Inject(method = "applyFog", at = @At("HEAD"), cancellable = true)
                        private static void onFog(Camera camera, FogType fogType, float viewDistance, boolean thickFog, float tickDelta, CallbackInfo ci) {
                            if (thickFog) ci.cancel();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctxOk = fixtureSdk()
        assertEquals(0, Fabric1192TypedApiPass(ctxOk).apply(okProj).errorCount)
        assertEquals(0, Fabric1192ResourceAndValidationPass(ctxOk).apply(okProj).errorCount)
        val okJava = okProj.resolve("src/main/java/com/synth/demo/FogMixin.java").readText()
        assertTrue(okJava.contains("onFog(Camera camera, FogType fogType, float viewDistance, boolean thickFog, CallbackInfo ci)"), okJava)
        assertFalse(okJava.contains("tickDelta"), okJava)

        val badProj = tempDir.resolve("bg-fog-bad")
        writeSyntheticProject(
            badProj,
            mapOf(
                "com/synth/demo/FogMixinBad.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.BackgroundRenderer;
                    import net.minecraft.client.render.Camera;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(BackgroundRenderer.class)
                    public class FogMixinBad {
                        @Inject(method = "applyFog", at = @At("HEAD"))
                        private static void onFog(Camera camera, BackgroundRenderer.FogType fogType, float viewDistance, boolean thickFog, float tickDelta, CallbackInfo ci) {
                            System.out.println(tickDelta);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctxBad = fixtureSdk()
        val rBad = Fabric1192TypedApiPass(ctxBad).analyze(badProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.1192.mixin.background-renderer-apply-fog" && it.reason.contains("tickDelta") }, "${rBad.refusals}")
    }

    @Test
    fun `backports Text method references EnclosedExpr command lambda Mixin World 11-arg ctor Mixin method Random desc and Registry PAINTING_VARIANT`() {
        val dstPool = ClassPool(true)
        val itemStack18 = dstPool.makeClass("net.minecraft.item.ItemStack")
        val sp18 = dstPool.makeClass("net.minecraft.server.network.ServerPlayerEntity")
        itemStack18.addMethod(CtNewMethod.make("public boolean damage(int amount, java.util.Random r, net.minecraft.server.network.ServerPlayerEntity p) { return false; }", itemStack18))
        val reg18 = dstPool.makeClass("net.minecraft.util.registry.Registry")
        reg18.addField(CtField.make("public static final Object PAINTING_MOTIVE = null;", reg18))
        val pm18 = dstPool.makeClass("net.minecraft.entity.decoration.painting.PaintingMotive")
        val dstJar = tempDir.resolve("m5-target.jar")
        JarOutputStream(Files.newOutputStream(dstJar)).use { jos ->
            for (c in listOf(itemStack18, sp18, reg18, pm18)) {
                jos.putNextEntry(JarEntry(c.name.replace('.', '/') + ".class"))
                jos.write(c.toBytecode())
                jos.closeEntry()
            }
        }
        val sdkCtx = contractSdk(targetExtra = listOf(dstJar))

        val proj = tempDir.resolve("m5-rules-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/M5RulesDemo.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import java.util.function.Supplier;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.minecraft.entity.decoration.painting.PaintingVariant;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.registry.Registry;
                    public class M5RulesDemo {
                        public List<Text> mapLore(List<String> lines) {
                            return lines.stream().map(Text::literal).map(t -> (Text) t).toList();
                        }
                        public Supplier<Text> emptySupplier() {
                            return Text::empty;
                        }
                        public Object paintingReg() {
                            return Registry.PAINTING_VARIANT;
                        }
                        public void regCmd() {
                            CommandRegistrationCallback.EVENT.register(((dispatcher, registryAccess, env) -> {
                                if (env.dedicated) System.out.println(dispatcher);
                            }));
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/ServerWorldExtraMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.world.World;
                    import net.minecraft.world.MutableWorldProperties;
                    import net.minecraft.util.registry.RegistryKey;
                    import net.minecraft.util.registry.RegistryEntry;
                    import java.util.function.Supplier;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ServerWorld.class)
                    public abstract class ServerWorldExtraMixin extends World {
                        private final Object extra;
                        protected ServerWorldExtraMixin(MutableWorldProperties a, RegistryKey b, RegistryEntry c, Supplier d, boolean e, boolean f, long g, int maxChained, Object extra) {
                            super(a, b, c, d, e, f, g, maxChained);
                            this.extra = extra;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/ItemDamageMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.math.random.Random;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(ItemStack.class)
                    public class ItemDamageMixin {
                        @Inject(at = @At("HEAD"), method = "damage(ILnet/minecraft/util/math/random/Random;Lnet/minecraft/server/network/ServerPlayerEntity;)Z")
                        public void onDmg(int amount, Random random, ServerPlayerEntity player, CallbackInfoReturnable<Boolean> cir) {}
                    }
                """.trimIndent(),
            ),
        )
        assertEquals(0, Fabric1192TypedApiPass(sdkCtx).apply(proj).errorCount)
        assertEquals(0, Fabric1192ResourceAndValidationPass(sdkCtx).apply(proj).errorCount)

        val demo = proj.resolve("src/main/java/com/synth/demo/M5RulesDemo.java").readText()
        assertTrue(demo.contains("LiteralText::new"), demo)
        assertTrue(demo.contains("() -> new LiteralText(\"\")"), demo)
        assertTrue(demo.contains("Registry.PAINTING_MOTIVE"), demo)
        assertTrue(demo.contains("import net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback;"), demo)
        assertTrue(demo.contains("(dispatcher, dedicated) ->"), demo)

        val sw = proj.resolve("src/main/java/com/synth/demo/ServerWorldExtraMixin.java").readText()
        assertTrue(sw.contains("super(a, b, c, d, e, f, g);"), sw)
        assertFalse(sw.contains("maxChained"), sw)

        val dmg = proj.resolve("src/main/java/com/synth/demo/ItemDamageMixin.java").readText()
        assertTrue(dmg.contains("damage(ILjava/util/Random;Lnet/minecraft/server/network/ServerPlayerEntity;)Z"), dmg)
        assertTrue(dmg.contains("import java.util.Random;"), dmg)

        // Negative: GameEvent.Emitter and ServerMetadata signed-chat preview methods refuse fail-closed
        val negProj = tempDir.resolve("m5-neg-proj")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/ChatPreviewUse.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.ServerMetadata;
                    import net.minecraft.world.event.GameEvent;
                    public class ChatPreviewUse {
                        public Object emitter(GameEvent.Emitter e) { return e; }
                        public boolean check(ServerMetadata m) { return m.shouldPreviewChat(); }
                    }
                """.trimIndent(),
            ),
        )
        val rNeg = Fabric1192TypedApiPass(fixtureSdk()).analyze(negProj)
        assertTrue(rNeg.refusals.any { it.reason.contains("GameEvent.Emitter") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rNeg.refusals}")
        assertTrue(rNeg.refusals.any { it.reason.contains("shouldPreviewChat") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rNeg.refusals}")

        // Split environment source sets + net.fabricmc.fabric-loom-remap plugin rewrite
        val splitProj = tempDir.resolve("m5-split-env-proj")
        writeSyntheticProject(
            splitProj,
            mapOf("com/synth/demo/MainSide.java" to "package com.synth.demo; import net.minecraft.text.Text; public class MainSide { Text t() { return Text.literal(\"m\"); } }"),
        )
        splitProj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom-remap' version "${'$'}{loom_version}"
            }
            loom {
                splitEnvironmentSourceSets()
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            """.trimIndent() + "\n"
        )
        val clientFile = splitProj.resolve("src/client/java/com/synth/demo/ClientSide.java")
        Files.createDirectories(clientFile.parent)
        clientFile.writeText("package com.synth.demo; import net.minecraft.text.Text; public class ClientSide { Text t() { return Text.translatable(\"k\"); } }\n")
        val splitCtx = fixtureSdk()
        assertEquals(0, Fabric1192GradleBuildPass(splitCtx).apply(splitProj).errorCount)
        assertEquals(0, Fabric1192TypedApiPass(splitCtx).apply(splitProj).errorCount)
        assertEquals(0, Fabric1192ResourceAndValidationPass(splitCtx).apply(splitProj).errorCount)
        assertTrue(splitProj.resolve("build.gradle").readText().contains("id 'fabric-loom' version '1.8.13'"))
        assertTrue(clientFile.readText().contains("new TranslatableText(\"k\")"), clientFile.readText())

        // LightmapTextureManager#update LocalCapture LVT refusal (negative) vs NO_CAPTURE (positive)
        val lmBadProj = tempDir.resolve("m5-lightmap-lvt-bad")
        writeSyntheticProject(
            lmBadProj,
            mapOf(
                "com/synth/demo/LightmapBadMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.LightmapTextureManager;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    import org.spongepowered.asm.mixin.injection.callback.LocalCapture;
                    @Mixin(LightmapTextureManager.class)
                    public class LightmapBadMixin {
                        @Inject(method = {"update"}, at = @At("HEAD"), locals = LocalCapture.CAPTURE_FAILHARD)
                        private void onUpdate(float delta, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val rLmBad = Fabric1192TypedApiPass(fixtureSdk()).analyze(lmBadProj)
        assertTrue(rLmBad.refusals.any { it.ruleId == "fabric.1192.mixin.lightmap-lvt-capture" && it.reason.contains("CAPTURE_FAILHARD") }, "${rLmBad.refusals}")

        val lmOkProj = tempDir.resolve("m5-lightmap-lvt-ok")
        writeSyntheticProject(
            lmOkProj,
            mapOf(
                "com/synth/demo/LightmapOkMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.render.LightmapTextureManager;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    import org.spongepowered.asm.mixin.injection.callback.LocalCapture;
                    @Mixin(LightmapTextureManager.class)
                    public class LightmapOkMixin {
                        @Inject(method = "update", at = @At("HEAD"), locals = LocalCapture.NO_CAPTURE)
                        private void onUpdate(float delta, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        assertEquals(0, Fabric1192TypedApiPass(fixtureSdk()).analyze(lmOkProj).errorCount)
    }

    @Test
    fun `rewrites fabric-loom and Gradle DSL rules only in valid scoped blocks leaving comments strings ext and assignments untouched`() {
        val groovyProj = tempDir.resolve("gradle-dsl-scope-groovy")
        writeSyntheticProject(groovyProj, mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"))
        groovyProj.resolve("build.gradle").writeText(
            """
            // id 'fabric-loom' version '0.11.0'
            /*
            plugins {
                id 'fabric-loom' version '0.11.0'
            }
            */
            plugins {
                id 'fabric-loom' version '1.0.1'
                def fakeInPlugins = id 'fabric-loom' version '0.12.1'
                // id 'io.github.juuxel.loom-quiltflower' version '1.7.3'
            }

            def message = id 'fabric-loom' version '0.12.1'
            def escapedSingle = 'id \'fabric-loom\' version \'0.11.0\' {'
            def escapedDouble = "id \"fabric-loom\" version \"0.11.0\" ${'$'}{map['}']}"
            def tripleDouble = ""${'"'}
            plugins {
                id 'fabric-loom' version '0.11.0'
            }
            ""${'"'}
            def tripleSingle = '''
            plugins {
                id 'fabric-loom' version '0.11.0'
            }
            '''

            ext {
                loomSnippet = "id 'fabric-loom' version '0.11.0'"
                classifier = "custom-ext"
                oldMc = "com.mojang:minecraft:1.19.2"
                oldJava = JavaVersion.VERSION_11
                fakeLoot = fabricApi.module('fabric-loot-api-v2', '0.77.0+1.19.2')
                fakeMappings = "officialMojangMappings()"
            }

            repositories {
                maven {
                    name = "id 'fabric-loom' version '0.11.0'"
                }
            }

            dependencies {
                minecraft "com.mojang:minecraft:1.19.2"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                // mappings loom.officialMojangMappings()
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
                def unusedCoord = "com.mojang:minecraft:1.19.2"
            }

            java {
                sourceCompatibility = JavaVersion.VERSION_11
                targetCompatibility = JavaVersion.VERSION_17
            }

            task sourcesJar(type: Jar) {
                classifier = "sources"
            }

            publishing {
                publications {
                    mavenJava(MavenPublication) {
                        artifact(sourcesJar) {
                            classifier = 'pub-sources'
                        }
                    }
                }
            }
            """.trimIndent() + "\n"
        )
        val ctx = fixtureSdk()
        val rBuild = Fabric1192GradleBuildPass(ctx).apply(groovyProj)
        assertEquals(0, rBuild.errorCount, "Unexpected build refusals: ${rBuild.refusals}")
        val rTyped = Fabric1192TypedApiPass(ctx).apply(groovyProj)
        assertEquals(0, rTyped.errorCount, "Unexpected typed refusals: ${rTyped.refusals}")
        val rRes = Fabric1192ResourceAndValidationPass(ctx).apply(groovyProj)
        assertEquals(0, rRes.errorCount, "Unexpected resource refusals: ${rRes.refusals}")

        val out = groovyProj.resolve("build.gradle").readText()
        // Real top-level plugins declaration rewritten
        assertTrue(out.contains("    id 'fabric-loom' version '1.8.13'"), out)
        // Exact audit counterexamples preserved verbatim
        assertTrue(out.contains("def message = id 'fabric-loom' version '0.12.1'"), out)
        assertTrue(out.contains("def fakeInPlugins = id 'fabric-loom' version '0.12.1'"), out)
        assertTrue(out.contains("// id 'fabric-loom' version '0.11.0'"), out)
        assertTrue(out.contains("/*\nplugins {\n    id 'fabric-loom' version '0.11.0'\n}\n*/"), out)
        assertTrue(out.contains("def escapedSingle = 'id \\'fabric-loom\\' version \\'0.11.0\\' {'"), out)
        assertTrue(out.contains("""def escapedDouble = "id \"fabric-loom\" version \"0.11.0\" ${'$'}{map['}']}""""), out)
        assertTrue(out.contains("\"\"\"\nplugins {\n    id 'fabric-loom' version '0.11.0'\n}\n\"\"\""), out)
        assertTrue(out.contains("'''\nplugins {\n    id 'fabric-loom' version '0.11.0'\n}\n'''"), out)
        assertTrue(out.contains("// id 'io.github.juuxel.loom-quiltflower' version '1.7.3'"), out)
        // ext / repositories / publishing untouched
        assertTrue(out.contains("loomSnippet = \"id 'fabric-loom' version '0.11.0'\""), out)
        assertTrue(out.contains("classifier = \"custom-ext\""), out)
        assertTrue(out.contains("oldMc = \"com.mojang:minecraft:1.19.2\""), out)
        assertTrue(out.contains("oldJava = JavaVersion.VERSION_11"), out)
        assertTrue(out.contains("fakeLoot = fabricApi.module('fabric-loot-api-v2', '0.77.0+1.19.2')"), out)
        assertTrue(out.contains("name = \"id 'fabric-loom' version '0.11.0'\""), out)
        assertTrue(out.contains("classifier = 'pub-sources'"), out)
        assertTrue(out.contains("def unusedCoord = \"com.mojang:minecraft:1.19.2\""), out)
        // Real scoped declarations rewritten
        assertTrue(out.contains("minecraft \"com.mojang:minecraft:1.18.2\""), out)
        assertTrue(out.contains("sourceCompatibility = JavaVersion.VERSION_17"), out)
        assertTrue(out.contains("archiveClassifier = \"sources\""), out)

        // Kotlin DSL nested block comment + raw triple-quoted string + real plugins {} block
        val ktsProj = tempDir.resolve("gradle-dsl-scope-kts")
        writeSyntheticProject(ktsProj, mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"))
        Files.delete(ktsProj.resolve("build.gradle"))
        val tq = "\"\"\""
        ktsProj.resolve("build.gradle.kts").writeText(
            """
            /* outer /* nested plugins { id("fabric-loom") version "0.11.0" } */ still comment */
            plugins {
                id("fabric-loom") version "1.0.1"
            }
            val msg = ${tq}id("fabric-loom") version "0.11.0" ${tq}
            dependencies {
                minecraft("com.mojang:minecraft:1.19.2")
                mappings("net.fabricmc:yarn:${'$'}{project.property("yarn_mappings")}:v2")
            }
            """.trimIndent() + "\n"
        )
        val ktsCtx = fixtureSdk()
        assertEquals(0, Fabric1192GradleBuildPass(ktsCtx).apply(ktsProj).errorCount)
        assertEquals(0, Fabric1192ResourceAndValidationPass(ktsCtx).apply(ktsProj).errorCount)
        val ktsOut = ktsProj.resolve("build.gradle.kts").readText()
        assertTrue(ktsOut.contains("""    id("fabric-loom") version "1.8.13""""), ktsOut)
        assertTrue(ktsOut.contains("""/* outer /* nested plugins { id("fabric-loom") version "0.11.0" } */ still comment */"""), ktsOut)
        assertTrue(ktsOut.contains("val msg = ${tq}id(\"fabric-loom\") version \"0.11.0\" ${tq}"), ktsOut)
        assertTrue(ktsOut.contains("""minecraft("com.mojang:minecraft:1.18.2")"""), ktsOut)

        // Negative: unbalanced braces in build.gradle -> fail-closed refusal with zero disk edits
        val badBraceProj = tempDir.resolve("gradle-dsl-unbalanced")
        writeSyntheticProject(badBraceProj, mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"))
        val brokenBuild = "plugins {\n    id 'fabric-loom' version '1.0.1'\ndependencies {\n    mappings \"net.fabricmc:yarn:1.19.2+build.28:v2\"\n}\n"
        badBraceProj.resolve("build.gradle").writeText(brokenBuild)
        val propsBefore = badBraceProj.resolve("gradle.properties").readText()
        val badCtx = fixtureSdk()
        val rBad = Fabric1192GradleBuildPass(badCtx).apply(badBraceProj)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.1192.loom-plugin" && it.reason.contains("Unbalanced braces") }, "${rBad.refusals}")
        assertEquals(0, Fabric1192ResourceAndValidationPass(badCtx).apply(badBraceProj).errorCount)
        assertEquals(brokenBuild, badBraceProj.resolve("build.gradle").readText())
        assertEquals(propsBefore, badBraceProj.resolve("gradle.properties").readText())
    }

    @Test
    fun `backports M6 tool ctors sendMessage overloads command method-ref FabricTagProvider FabricDefaultAttributeRegistry targetJavaVersion and refuses 1_19_3 SimpleInventory getHostProfile external recipes`() {
        val srcPool = ClassPool(true)
        val sw19 = srcPool.makeClass("net.minecraft.server.world.ServerWorld")
        val evt19 = srcPool.makeClass("net.fabricmc.fabric.api.event.Event")
        evt19.addMethod(CtNewMethod.make("public void register(Object listener) {}", evt19))
        val swt19 = srcPool.makeInterface("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents\$StartWorldTick")
        swt19.addMethod(CtNewMethod.abstractMethod(javassist.CtClass.voidType, "onStartTick", arrayOf(sw19), emptyArray(), swt19))
        val ste19 = srcPool.makeClass("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents")
        val steField = CtField.make("public static final net.fabricmc.fabric.api.event.Event START_WORLD_TICK = null;", ste19)
        steField.genericSignature = "Lnet/fabricmc/fabric/api/event/Event<Lnet/fabricmc/fabric/api/event/lifecycle/v1/ServerTickEvents\$StartWorldTick;>;"
        ste19.addField(steField)
        val srcJar = tempDir.resolve("m6-source.jar")
        JarOutputStream(Files.newOutputStream(srcJar)).use { jos ->
            for (c in listOf(sw19, evt19, swt19, ste19)) {
                jos.putNextEntry(JarEntry(c.name.replace('.', '/') + ".class"))
                jos.write(c.toBytecode())
                jos.closeEntry()
            }
        }
        val sourceIdx = Fabric1192SdkContext.BytecodeIndex(listOf(srcJar))

        val dstPool = ClassPool(true)
        val pick18 = dstPool.makeClass("net.minecraft.item.PickaxeItem")
        pick18.addConstructor(CtNewConstructor.make("protected PickaxeItem(Object a, int b, float c, Object d) {}", pick18))
        val axe18 = dstPool.makeClass("net.minecraft.item.AxeItem")
        axe18.addConstructor(CtNewConstructor.make("protected AxeItem(Object a, float b, float c, Object d) {}", axe18))
        val si18 = dstPool.makeClass("net.minecraft.inventory.SimpleInventory")
        si18.addField(CtField.make("private final Object stacks = null;", si18))
        val ftp18 = dstPool.makeClass("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagProvider")
        ftp18.addConstructor(CtNewConstructor.make("protected FabricTagProvider(Object a, Object b, String c) {}", ftp18))
        val ps18 = dstPool.makeClass("net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket")
        ps18.addConstructor(CtNewConstructor.make("public PlaySoundS2CPacket(Object a, Object b, double x, double y, double z, float v, float p) {}", ps18))
        val dstJar = tempDir.resolve("m6-target.jar")
        JarOutputStream(Files.newOutputStream(dstJar)).use { jos ->
            for (c in listOf(pick18, axe18, si18, ftp18, ps18)) {
                jos.putNextEntry(JarEntry(c.name.replace('.', '/') + ".class"))
                jos.write(c.toBytecode())
                jos.closeEntry()
            }
        }
        val targetIdx = Fabric1192SdkContext.BytecodeIndex(listOf(dstJar))
        val baseTargetMods = mapOf(
            "fabric-api" to Fabric1192SdkContext.ModInfo("fabric-api", "0.77.0+1.18.2", dstJar),
            "fabric-command-api-v1" to Fabric1192SdkContext.ModInfo("fabric-command-api-v1", "1.1.10+d7c144a860", dstJar),
        )

        // Positive project covering all 6 M6 backport rules + optional load-conditioned recipe
        val posProj = tempDir.resolve("m6-pos-proj")
        writeSyntheticProject(
            posProj,
            mapOf(
                "com/synth/demo/M6Init.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
                    import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
                    import net.minecraft.item.AxeItem;
                    import net.minecraft.item.PickaxeItem;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.text.Text;
                    public class M6Init {
                        public Object makeTools(Object mat, Object settings) {
                            Object p = new PickaxeItem(mat, 1, -2.8f, settings);
                            Object a = new AxeItem(mat, 6.0f, -3.0f, settings);
                            return p != null ? p : a;
                        }
                        public void init(Object entityType, ServerWorld world, List<ServerPlayerEntity> ops, MinecraftServer server, ServerCommandSource src) {
                            CommandRegistrationCallback.EVENT.register(M6Cmd::register);
                            FabricDefaultAttributeRegistry.register(entityType, M6Entity.setAttributes());
                            ServerTickEvents.START_WORLD_TICK.register(w -> w.getServer().getCommandManager().executeWithPrefix(src, "say hi"));
                            world.getPlayers().forEach(pl -> pl.sendMessage(Text.translatable("outer.key", Text.translatable("inner.a"), Text.literal("inner.b"))));
                            ops.forEach(op -> op.sendMessage(Text.literal("op")));
                            server.sendMessage(Text.literal("srv"));
                            src.sendMessage(Text.literal("src"));
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/M6Cmd.java" to """
                    package com.synth.demo;
                    import com.mojang.brigadier.CommandDispatcher;
                    import net.minecraft.command.CommandRegistryAccess;
                    import net.minecraft.server.command.CommandManager;
                    import net.minecraft.server.command.ServerCommandSource;
                    public class M6Cmd {
                        public static void register(CommandDispatcher<ServerCommandSource> d, CommandRegistryAccess access, CommandManager.RegistrationEnvironment env) {
                            if (env.dedicated) System.out.println(d);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/M6Entity.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.attribute.DefaultAttributeContainer;
                    public class M6Entity {
                        public static DefaultAttributeContainer setAttributes() {
                            return DefaultAttributeContainer.builder().build();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/M6TagGen.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagProvider;
                    import net.minecraft.util.registry.Registry;
                    public class M6TagGen extends FabricTagProvider<Object> {
                        public M6TagGen(Object gen) {
                            super(gen, Registry.ITEM);
                        }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "data/synthdemo/recipes/optional_create.json" to """{"fabric:load_conditions":[{"condition":"fabric:all_mods_loaded","values":["create"]}],"type":"create:mixing"}""",
            ),
        )
        posProj.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.11-SNAPSHOT' }
            def targetJavaVersion = 21
            ext { def targetJavaVersion = 21 }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            tasks.withType(JavaCompile).configureEach {
                it.options.release.set(21)
            }
            """.trimIndent() + "\n"
        )
        val posCtx = contractSdk(listOf(srcJar), listOf(dstJar), baseTargetMods)
        val rB = Fabric1192GradleBuildPass(posCtx).apply(posProj)
        assertEquals(0, rB.errorCount, "Build refusals: ${rB.refusals}")
        val rT = Fabric1192TypedApiPass(posCtx).apply(posProj)
        assertEquals(0, rT.errorCount, "Typed refusals: ${rT.refusals}")
        val rR = Fabric1192ResourceAndValidationPass(posCtx).apply(posProj)
        assertEquals(0, rR.errorCount, "Res refusals: ${rR.refusals}")

        val bgOut = posProj.resolve("build.gradle").readText()
        assertTrue(bgOut.contains("def targetJavaVersion = 17"), bgOut)
        assertTrue(bgOut.contains("ext { def targetJavaVersion = 21 }"), bgOut)
        assertTrue(bgOut.contains("options.release.set(17)"), bgOut)

        val initOut = posProj.resolve("src/main/java/com/synth/demo/M6Init.java").readText()
        assertTrue(initOut.contains("new PickaxeItem(mat, 1, -2.8f, settings) {"), initOut)
        assertTrue(initOut.contains("new AxeItem(mat, 6.0f, -3.0f, settings) {"), initOut)
        assertTrue(initOut.contains("import net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback;"), initOut)
        assertTrue(initOut.contains("getCommandManager().execute(src, \"say hi\")"), initOut)
        assertTrue(initOut.contains("new TranslatableText(\"outer.key\", new TranslatableText(\"inner.a\"), new LiteralText(\"inner.b\"))"), initOut)
        assertFalse(initOut.contains("Text.translatable"), initOut)
        assertFalse(initOut.contains("Text.literal"), initOut)
        assertTrue(initOut.contains("op.sendSystemMessage(new LiteralText(\"op\"), Util.NIL_UUID)"), initOut)
        assertTrue(initOut.contains("server.sendSystemMessage(new LiteralText(\"srv\"), Util.NIL_UUID)"), initOut)
        assertTrue(initOut.contains("src.sendFeedback(new LiteralText(\"src\"), false)"), initOut)

        val cmdOut = posProj.resolve("src/main/java/com/synth/demo/M6Cmd.java").readText()
        assertTrue(cmdOut.contains("boolean dedicated)"), cmdOut)
        assertFalse(cmdOut.contains("CommandRegistryAccess"), cmdOut)

        val entOut = posProj.resolve("src/main/java/com/synth/demo/M6Entity.java").readText()
        assertTrue(entOut.contains("DefaultAttributeContainer.Builder setAttributes()"), entOut)
        assertFalse(entOut.contains(".build()"), entOut)

        val tagOut = posProj.resolve("src/main/java/com/synth/demo/M6TagGen.java").readText()
        assertTrue(tagOut.contains("super(gen, Registry.ITEM, \"items\");"), tagOut)

        // Negative checks: 1.19.3+ net.minecraft.registry, private SimpleInventory.stacks, MinecraftServer#getHostProfile,
        // external cmd method-ref, ServerLivingEntityEvents, 8-arg seeded PlaySoundS2CPacket, unguarded external recipe
        val negProj = tempDir.resolve("m6-neg-proj")
        writeSyntheticProject(
            negProj,
            mapOf(
                "com/synth/demo/M6Bad.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
                    import net.minecraft.inventory.SimpleInventory;
                    import net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket;
                    import net.minecraft.registry.Registries;
                    import net.minecraft.server.MinecraftServer;
                    public class M6Bad {
                        public Object bad(SimpleInventory inv, MinecraftServer srv, Object s, Object c) {
                            CommandRegistrationCallback.EVENT.register(ExternalCmd::register);
                            Object h = srv.getHostProfile();
                            Object p = new PlaySoundS2CPacket(s, c, 0.0, 0.0, 0.0, 1.0f, 1.0f, 0L);
                            Object e = ServerLivingEntityEvents.AFTER_DEATH;
                            return inv.stacks != null ? h : (e != null ? p : Registries.ITEM);
                        }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "data/synthdemo/recipes/bad_create.json" to """{"type":"create:compacting"}""",
            ),
        )
        val negCtx = fixtureSdk(sourceIndexOverride = sourceIdx, targetIndexOverride = targetIdx, targetModsOverride = baseTargetMods)
        val rNegT = Fabric1192TypedApiPass(negCtx).analyze(negProj)
        assertTrue(rNegT.refusals.any { it.reason.contains("net.minecraft.registry") && it.reason.contains("[UNSUPPORTED_LOADER_API]") }, "${rNegT.refusals}")
        assertTrue(rNegT.refusals.any { it.reason.contains("SimpleInventory.stacks") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rNegT.refusals}")
        assertTrue(rNegT.refusals.any { it.reason.contains("getHostProfile") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rNegT.refusals}")
        assertTrue(rNegT.refusals.any { it.reason.contains("ExternalCmd::register") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rNegT.refusals}")
        assertTrue(rNegT.refusals.any { it.reason.contains("ServerLivingEntityEvents") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rNegT.refusals}")
        assertTrue(rNegT.refusals.any { it.reason.contains("PlaySoundS2CPacket") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${rNegT.refusals}")

        val negRecipeProj = tempDir.resolve("m6-neg-recipe")
        writeSyntheticProject(
            negRecipeProj,
            mapOf("com/synth/demo/Stub.java" to "package com.synth.demo; public class Stub {}"),
            extraResources = mapOf("data/synthdemo/recipes/bad_create.json" to """{"type":"create:compacting"}"""),
        )
        val negRecipeCtx = fixtureSdk(targetIndexOverride = targetIdx, targetModsOverride = baseTargetMods)
        val rNegR = Fabric1192ResourceAndValidationPass(negRecipeCtx).analyze(negRecipeProj)
        assertTrue(rNegR.refusals.any { it.ruleId == "fabric.1192.datapack-recipes" && it.reason.contains("create:compacting") && it.reason.contains("[MISSING_TARGET_SDK]") }, "${rNegR.refusals}")
    }


    @Test
    fun selectedChatOverloadsAndUnresolvedReceiversAreNeverCaptured() {
        val root = tempDir.resolve("overloads")
        val original = """
            package com.synth.demo;
            import net.minecraft.entity.Entity;
            import net.minecraft.server.network.ServerPlayerEntity;
            class Custom extends Entity {
                void sendMessage(String value) {}
                void example() { this.sendMessage("audit"); sendMessage("implicit"); }
            }
            class Other extends ServerPlayerEntity {
                void sendMessage(String value, boolean overlay) {}
                void example() { this.sendMessage("audit", false); }
            }
        """.trimIndent()
        writeSyntheticProject(root, mapOf("com/synth/demo/Custom.java" to original))
        val sdk = contractSdk()
        val result = Fabric1192TypedApiPass(sdk).apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(0, Fabric1192ResourceAndValidationPass(sdk).apply(root).errorCount)
        val file = root.resolve("src/main/java/com/synth/demo/Custom.java")
        assertEquals(original, file.readText())
        for ((index, receiver) in listOf("unknown", "this").withIndex()) {
            val source = """
                package com.synth.demo;
                import net.minecraft.entity.Entity;
                import net.minecraft.text.Text;
                class Custom extends Entity {
                    void example(Text value) { $receiver.sendMessage(value); }
                }
            """.trimIndent()
            file.writeText(source)
            val blocked = Fabric1192TypedApiPass(contractSdk(missingChat = index == 1)).apply(root)
            assertTrue(blocked.refusals.any { it.ruleId == "fabric.1192.chat.send-message" })
            assertEquals(source, file.readText())
        }
    }

    @Test
    fun streamHelperIsFreshQualifiedAndOwnedBySecondClass() {
        val root = tempDir.resolve("helpers")
        val java = """
            import net.minecraft.util.math.MathHelper;
            class First {}
            class Second {
                static java.util.stream.IntStream __mpMathHelperStream(int a, int b, int c, int d) {
                    return java.util.stream.IntStream.empty();
                }
                Object a() { return MathHelper.stream(1, 2, 3); }
                Object b() { return MathHelper.stream(4, 5, 6, 7); }
            }
        """.trimIndent()
        writeSyntheticProject(root, mapOf("First.java" to java))
        val sdk = fixtureSdk()
        assertEquals(0, Fabric1192TypedApiPass(sdk).apply(root).errorCount)
        assertEquals(0, Fabric1192ResourceAndValidationPass(sdk).apply(root).errorCount)
        val file = root.resolve("src/main/java/First.java")
        val output = file.readText()
        assertTrue(output.contains("Second.__mpMathHelperStream1(1, 2, 3, 1)"), output)
        assertTrue(output.contains("Second.__mpMathHelperStream1(4, 5, 6, 7)"), output)
        assertTrue(output.substringAfter("class Second").contains("private static java.util.stream.IntStream __mpMathHelperStream1("))
        assertTrue(output.contains("return java.util.stream.IntStream.empty();"))
        file.writeText(java.replace("class Second {", "class Outer { class Second {") + "}")
        val denied = Fabric1192TypedApiPass(fixtureSdk()).apply(root)
        assertTrue(denied.refusals.any { it.ruleId == "fabric.1192.math.helper-stream" })
    }

    @Test
    fun computedDiscardedArgumentsAndWrongDescriptorsBlockPublication() {
        val block = """
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockState;
            import net.minecraft.item.ItemStack;
            import net.minecraft.server.world.ServerWorld;
            import net.minecraft.util.math.BlockPos;
            class Example extends Block {
                boolean auditAndDecide() { return true; }
                public void onStacksDropped(BlockState s, ServerWorld w, BlockPos p, ItemStack i, boolean flag) {
                    super.onStacksDropped(s, w, p, i, auditAndDecide());
                }
            }
        """.trimIndent()
        val world = """
            import net.minecraft.world.World;
            import net.minecraft.world.MutableWorldProperties;
            import net.minecraft.util.registry.RegistryKey;
            import net.minecraft.util.registry.RegistryEntry;
            import java.util.function.Supplier;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(World.class) abstract class Example extends World {
                static int audit() { return 4; }
                Example(MutableWorldProperties a, RegistryKey b, RegistryEntry c, Supplier d, boolean e, boolean f, long g, int limit) {
                    super(a, b, c, d, e, f, g, audit());
                }
            }
        """.trimIndent()
        val cases = listOf(block, block.replace(", auditAndDecide()", ", false"),
            block.replace(", auditAndDecide()", ", flag").replace("ItemStack i", "Object i"),
            world, world.replace(", audit()", ", limit").replace("RegistryKey b", "Object b"))
        for ((index, source) in cases.withIndex()) {
            val root = tempDir.resolve("discard-$index")
            writeSyntheticProject(root, mapOf("Example.java" to source))
            val sdk = contractSdk()
            val result = Fabric1192TypedApiPass(sdk).apply(root)
            assertTrue(result.refusals.any { it.ruleId == if (index < 3) "fabric.1192.block.on-stacks-dropped"
                else "fabric.1192.world.mixin-super-ctor" }, result.refusals.toString())
            assertTrue(sdk.stagedWrites.isEmpty())
            assertEquals(source, root.resolve("src/main/java/Example.java").readText())
        }
    }

    @Test
    fun curseConstantsAreBoundOnlyInProjectDependencyCalls() {
        val root = tempDir.resolve("constants")
        writeSyntheticProject(root, emptyMap())
        val build = root.resolve("build.gradle")
        val base = """
            def artifact = "curse.maven:widget-123:456"
            buildscript { dependencies { classpath "curse.maven:build-12:34" } }
            dependencies {
                mappings "net.fabricmc:yarn:1.19.2+build.28:v2"
                testImplementation artifact
                add("testRuntimeOnly", artifact)
                println(artifact)
            }
        """.trimIndent()
        build.writeText(base)
        assertEquals(0, Fabric1192GradleBuildPass(fixtureSdk()).analyze(root).errorCount)
        for (line in listOf("modImplementation artifact", "compileOnly(artifact)", "add('compileOnly', artifact)",
                "def dep = artifact\n    include(modApi(dep))")) {
            val script = base.replace("println(artifact)", line)
            build.writeText(script)
            val result = Fabric1192GradleBuildPass(fixtureSdk()).apply(root)
            assertTrue(result.refusals.any { "curse.maven:widget-123:456" in it.reason }, result.refusals.toString())
            assertEquals(script, build.readText())
        }
    }

    @Test
    fun dependencyRangesRequireSourceAndTargetWitnesses() {
        val root = tempDir.resolve("ranges")
        writeSyntheticProject(root, emptyMap())
        val file = root.resolve("src/main/resources/fabric.mod.json")
        fun binding(id: String, version: String) = Fabric1192SdkContext.ModInfo(id, version, tempDir.resolve("provider.jar"))
        fun run(range: String, blocked: Boolean) {
            val text = """{"id":"demo","depends":{$range}}"""
            file.writeText(text)
            val sdk = fixtureSdk(
                sourceModsOverride = mapOf("lib" to binding("lib", "2.0"), "fabric-command-api-v2" to binding("fabric-command-api-v2", "2.2")),
                targetModsOverride = mapOf("lib" to binding("lib", "1.0"), "fabric-command-api-v1" to binding("fabric-command-api-v1", "1.1")),
            )
            val result = Fabric1192ResourceAndValidationPass(sdk).apply(root)
            assertEquals(blocked, result.errorCount > 0, "$range ${result.refusals}")
            if (blocked) assertEquals(text, file.readText())
        }
        for (range in listOf(
            """"minecraft":">1.18.2 <=1.19.2"""", """"minecraft":"~1.18.2"""",
            """"minecraft":["~1.19.2","bad"]""", """"lib":">=2"""", """"lib":"<2"""",
            """"lib":[]""", """"lib":">2 <1"""", """"fabric-command-api-v2":">=2"""",
            """"unknown":"*"""", """"java":">=21"""", """"fabricloader":"<0.14"""",
        )) run(range, true)
        run(""""minecraft":["1.18.2","1.19.2"],"lib":["1.x","^2.0"],"fabric-command-api-v2":">=1"""", false)
        assertTrue("fabric-command-api-v1" in file.readText())
        assertFalse("fabric-command-api-v2" in file.readText())
    }

    @Test
    fun malformedRequiredInputsRefuseByPathBeforeAnyWrite() {
        for ((index, case) in listOf(
            "demo.mixins.json" to null,
            "demo.mixins.json" to "{",
            "demo.mixins.json" to """{"mixins":{}}""",
            "data/demo/tags/items/item.json" to "{",
            "data/demo/tags/items/item.json" to """{"values":["#synthdemo:missing"]}""",
            "data/demo/tags/items/item.json" to """{"values":[{"id":true}]}""",
            "data/demo/recipes/example.json" to "{",
            "data/demo/recipes/example.json" to """{"type":[]}""",
        ).withIndex()) {
            val root = tempDir.resolve("invalid-$index")
            val (path, body) = case
            val resources = mutableMapOf<String, String>()
            if (body != null) resources[path] = body
            if (path.endsWith("mixins.json")) resources["fabric.mod.json"] = """{"id":"demo","mixins":["$path"]}"""
            writeSyntheticProject(root, emptyMap(), extraResources = resources)
            val sdk = fixtureSdk()
            val props = root.resolve("gradle.properties")
            val before = props.readText()
            Fabric1192GradleBuildPass(sdk).apply(root)
            val result = Fabric1192ResourceAndValidationPass(sdk).apply(root)
            assertTrue(result.refusals.any { it.file == root.resolve("src/main/resources/$path") }, result.refusals.toString())
            assertEquals(before, props.readText())
            assertTrue(sdk.stagedWrites.isEmpty())
        }
    }


    @Test
    fun aliasVersionComesFromTheLockedProviderOnEachSide() {
        val root = tempDir.resolve("alias")
        writeSyntheticProject(root, emptyMap())
        val fmj = root.resolve("src/main/resources/fabric.mod.json")
        val original = """{"id":"demo","depends":{"minecraft":"~1.19.2","lib":">=2"}}"""
        fmj.writeText(original)
        fun provider(version: String): Path {
            val jar = tempDir.resolve("provider-$version.jar")
            JarOutputStream(Files.newOutputStream(jar)).use { zip ->
                zip.putNextEntry(JarEntry("fabric.mod.json"))
                zip.write("""{"id":"provider","version":"$version","provides":["lib"]}""".toByteArray())
                zip.closeEntry()
            }
            return jar
        }
        val reader = Fabric1192SdkContext()
        val old = provider("1.0")
        val current = provider("2.0")
        val source = reader.bindings(listOf(current))
        assertEquals("2.0", source.getValue("lib").version)
        for (jars in listOf(listOf(old), listOf(old, current), emptyList())) {
            val sdk = fixtureSdk(sourceModsOverride = source, targetModsOverride = reader.bindings(jars))
            assertTrue(Fabric1192ResourceAndValidationPass(sdk).apply(root).errorCount > 0)
            assertEquals(original, fmj.readText())
        }
        val sdk = fixtureSdk(sourceModsOverride = source, targetModsOverride = reader.bindings(listOf(current)))
        assertEquals(0, Fabric1192ResourceAndValidationPass(sdk).apply(root).errorCount)
        assertTrue("~1.18.2" in fmj.readText())
    }

    @Test
    fun playerEntityOverlaySendMessageIsPreservedOnlyWhenPresentOnTargetSdk() {
        val source = """
            package com.synth.demo;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.text.Text;
            class OverlayExample {
                void notifyPlayer(PlayerEntity player) {
                    player.sendMessage(Text.literal("ping"), true);
                }
            }
        """.trimIndent()
        fun playerJar(tag: String, includeOverlay: Boolean): Path {
            val pool = ClassPool(true)
            val text = pool.makeClass("net.minecraft.text.Text")
            val pe = pool.makeClass("net.minecraft.entity.player.PlayerEntity")
            if (includeOverlay) {
                pe.addMethod(CtNewMethod.make("public void sendMessage(net.minecraft.text.Text msg, boolean overlay) {}", pe))
            }
            val jar = tempDir.resolve("player-overlay-$tag.jar")
            JarOutputStream(Files.newOutputStream(jar)).use { z ->
                z.putNextEntry(JarEntry(pe.name.replace('.', '/') + ".class"))
                z.write(pe.toBytecode())
                z.closeEntry()
            }
            return jar
        }
        val srcOverlay = playerJar("src", true)
        val dstWithOverlay = playerJar("dst-with", true)
        val dstWithoutOverlay = playerJar("dst-without", false)

        val okRoot = tempDir.resolve("overlay-ok")
        writeSyntheticProject(okRoot, mapOf("com/synth/demo/OverlayExample.java" to source))
        val okSdk = contractSdk(sourceExtra = listOf(srcOverlay), targetExtra = listOf(dstWithOverlay))
        val okRes = Fabric1192TypedApiPass(okSdk).apply(okRoot)
        assertEquals(0, okRes.errorCount, okRes.refusals.toString())
        val okFlush = Fabric1192ResourceAndValidationPass(okSdk).apply(okRoot)
        assertEquals(0, okFlush.errorCount, okFlush.refusals.toString())
        val migrated = okRoot.resolve("src/main/java/com/synth/demo/OverlayExample.java").readText()
        assertTrue(migrated.contains("""player.sendMessage(new LiteralText("ping"), true);"""), migrated)

        val blockedRoot = tempDir.resolve("overlay-blocked")
        writeSyntheticProject(blockedRoot, mapOf("com/synth/demo/OverlayExample.java" to source))
        val blockedSdk = contractSdk(sourceExtra = listOf(srcOverlay), targetExtra = listOf(dstWithoutOverlay))
        val blockedRes = Fabric1192TypedApiPass(blockedSdk).apply(blockedRoot)
        assertTrue(blockedRes.refusals.any { it.ruleId == "fabric.1192.chat.send-message" }, blockedRes.refusals.toString())
        assertEquals(source, blockedRoot.resolve("src/main/java/com/synth/demo/OverlayExample.java").readText())
    }
}
