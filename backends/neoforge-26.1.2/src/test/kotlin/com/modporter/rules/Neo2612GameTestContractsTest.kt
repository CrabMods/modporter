package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GameTestStructures
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612GameTestContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    /** 1.21.1 framework surface used by the fixtures (signatures from the 1.21.1 sources). */
    private val sourceApi = mapOf(
        "net/minecraft/gametest/framework/GameTest.java" to """
            package net.minecraft.gametest.framework;
            @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
            public @interface GameTest {
                int timeoutTicks() default 100; String batch() default "defaultBatch"; boolean skyAccess() default false; int rotationSteps() default 0;
                boolean required() default true; boolean manualOnly() default false; String templateNamespace() default ""; String template() default "";
                long setupTicks() default 0L; int attempts() default 1; int requiredSuccesses() default 1;
            }
        """,
        "net/minecraft/gametest/framework/GameTestGenerator.java" to "package net.minecraft.gametest.framework; public @interface GameTestGenerator {}",
        "net/minecraft/gametest/framework/TestFunction.java" to "package net.minecraft.gametest.framework; public record TestFunction(String batchName, String testName) {}",
        "net/minecraft/gametest/framework/GameTestServer.java" to "package net.minecraft.gametest.framework; public class GameTestServer {}",
        "net/minecraft/gametest/framework/StructureUtils.java" to "package net.minecraft.gametest.framework; public class StructureUtils {}",
        "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel {}",
        "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
        "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
        "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
        "org/spongepowered/asm/mixin/injection/ModifyVariable.java" to "package org.spongepowered.asm.mixin.injection; public @interface ModifyVariable { String[] method(); At at(); boolean argsOnly() default false; }",
        "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At at(); boolean cancellable() default false; }",
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo { public void cancel() {} }",
        "net/minecraft/gametest/framework/GameTestAssertException.java" to "package net.minecraft.gametest.framework; public class GameTestAssertException extends RuntimeException { public GameTestAssertException(String message) { super(message); } }",
        "net/minecraft/gametest/framework/GameTestHelper.java" to """
            package net.minecraft.gametest.framework;
            public class GameTestHelper {
                public <T extends net.minecraft.world.level.block.entity.BlockEntity> T getBlockEntity(net.minecraft.core.BlockPos pos) { return null; }
                public void succeed() {}
                public void fail(String message) { throw new GameTestAssertException(message); }
                public void assertTrue(boolean condition, String message) { if (!condition) throw new GameTestAssertException(message); }
                public void setNight() {}
            }
        """,
        "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
        "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
        "net/neoforged/neoforge/gametest/GameTestHolder.java" to "package net.neoforged.neoforge.gametest; public @interface GameTestHolder { String value() default \"minecraft\"; }",
        "net/neoforged/neoforge/gametest/PrefixGameTestTemplate.java" to "package net.neoforged.neoforge.gametest; public @interface PrefixGameTestTemplate { boolean value() default true; }",
        "net/neoforged/neoforge/event/RegisterGameTestsEvent.java" to "package net.neoforged.neoforge.event; public class RegisterGameTestsEvent { public void register(Class<?> type) {} }",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
        "net/neoforged/testframework/annotation/TestHolder.java" to "package net.neoforged.testframework.annotation; public @interface TestHolder { String value() default \"\"; String[] description() default {}; }",
        "net/neoforged/testframework/annotation/ForEachTest.java" to "package net.neoforged.testframework.annotation; public @interface ForEachTest { String[] groups() default {}; }",
        "net/neoforged/testframework/gametest/EmptyTemplate.java" to "package net.neoforged.testframework.gametest; public @interface EmptyTemplate { String value() default \"3x3x3\"; boolean floor() default false; }",
        "net/neoforged/testframework/DynamicTest.java" to "package net.neoforged.testframework; public interface DynamicTest { void onGameTest(java.util.function.Consumer<net.minecraft.gametest.framework.GameTestHelper> test); }",
        "net/minecraft/world/level/storage/DataVersion.java" to "package net.minecraft.world.level.storage; public class DataVersion { public int getVersion() { return 3955; } }",
        "net/minecraft/WorldVersion.java" to "package net.minecraft; public interface WorldVersion { net.minecraft.world.level.storage.DataVersion getDataVersion(); }",
        "net/minecraft/SharedConstants.java" to "package net.minecraft; public class SharedConstants { public static WorldVersion getCurrentVersion() { return null; } }"
    )

    /** 26.1.2 surface the generated sources bind (RegisterGameTestsEvent, FunctionGameTestInstance, TestData, RegisterEvent). */
    private val targetApi = mapOf(
        "net/minecraft/resources/Identifier.java" to """
            package net.minecraft.resources;
            public record Identifier(String namespace, String path) {
                public static Identifier parse(String id) { int i = id.indexOf(':'); return i < 0 ? new Identifier("minecraft", id) : new Identifier(id.substring(0, i), id.substring(i + 1)); }
                @Override public String toString() { return namespace + ":" + path; }
            }
        """,
        "net/minecraft/resources/ResourceKey.java" to """
            package net.minecraft.resources;
            public record ResourceKey<T>(Identifier registry, Identifier identifier) {
                public static <T> ResourceKey<T> create(ResourceKey<? extends net.minecraft.core.Registry<T>> registry, Identifier id) { return new ResourceKey<>(registry.identifier(), id); }
                public static <T> ResourceKey<net.minecraft.core.Registry<T>> createRegistryKey(Identifier id) { return new ResourceKey<>(Identifier.parse("minecraft:root"), id); }
            }
        """,
        "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
        "net/minecraft/core/Holder.java" to "package net.minecraft.core; public record Holder<T>(T value, net.minecraft.resources.Identifier id) {}",
        "net/minecraft/core/registries/Registries.java" to """
            package net.minecraft.core.registries;
            public final class Registries {
                public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<java.util.function.Consumer<net.minecraft.gametest.framework.GameTestHelper>>> TEST_FUNCTION =
                    net.minecraft.resources.ResourceKey.createRegistryKey(net.minecraft.resources.Identifier.parse("test_function"));
                public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<Object>> ITEM =
                    net.minecraft.resources.ResourceKey.createRegistryKey(net.minecraft.resources.Identifier.parse("item"));
            }
        """,
        "net/minecraft/world/level/block/Rotation.java" to "package net.minecraft.world.level.block; public enum Rotation { NONE, CLOCKWISE_90, CLOCKWISE_180, COUNTERCLOCKWISE_90 }",
        "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public record Component(String text) { public static Component literal(String text) { return new Component(text); } public String getString() { return text; } }",
        "net/minecraft/gametest/framework/GameTestException.java" to "package net.minecraft.gametest.framework; public abstract class GameTestException extends RuntimeException { public GameTestException(String message) { super(message); } public abstract net.minecraft.network.chat.Component getDescription(); }",
        "net/minecraft/gametest/framework/GameTestAssertException.java" to """
            package net.minecraft.gametest.framework;
            import net.minecraft.network.chat.Component;
            public class GameTestAssertException extends GameTestException {
                protected final Component message; protected final int tick;
                public GameTestAssertException(Component message, int tick) { super(message.getString()); this.message = message; this.tick = tick; }
                @Override public Component getDescription() { return Component.literal(message.getString() + " at tick " + tick); }
                @Override public String getMessage() { return getDescription().getString(); }
            }
        """,
        "net/minecraft/gametest/framework/GameTestHelper.java" to """
            package net.minecraft.gametest.framework;
            public class GameTestHelper {
                public int succeeded;
                public void succeed() { succeeded++; }
                public void fail(String message) { throw new GameTestAssertException(net.minecraft.network.chat.Component.literal(message), 7); }
                public void assertTrue(boolean condition, String message) { if (!condition) fail(message); }
            }
        """,
        "net/minecraft/gametest/framework/TestEnvironmentDefinition.java" to "package net.minecraft.gametest.framework; public interface TestEnvironmentDefinition<T> {}",
        "net/minecraft/gametest/framework/GameTestInstance.java" to "package net.minecraft.gametest.framework; public abstract class GameTestInstance {}",
        "net/minecraft/gametest/framework/TestData.java" to """
            package net.minecraft.gametest.framework;
            public record TestData<E>(E environment, net.minecraft.resources.Identifier structure, int maxTicks, int setupTicks, boolean required,
                net.minecraft.world.level.block.Rotation rotation, boolean manualOnly, int maxAttempts, int requiredSuccesses, boolean skyAccess, int padding) {}
        """,
        "net/minecraft/gametest/framework/FunctionGameTestInstance.java" to """
            package net.minecraft.gametest.framework;
            public class FunctionGameTestInstance extends GameTestInstance {
                public final net.minecraft.resources.ResourceKey<java.util.function.Consumer<GameTestHelper>> function;
                public final TestData<net.minecraft.core.Holder<TestEnvironmentDefinition<?>>> info;
                public FunctionGameTestInstance(net.minecraft.resources.ResourceKey<java.util.function.Consumer<GameTestHelper>> function, TestData<net.minecraft.core.Holder<TestEnvironmentDefinition<?>>> info) { this.function = function; this.info = info; }
            }
        """,
        "net/neoforged/neoforge/event/RegisterGameTestsEvent.java" to """
            package net.neoforged.neoforge.event;
            import net.minecraft.core.Holder; import net.minecraft.gametest.framework.*; import net.minecraft.resources.Identifier;
            public class RegisterGameTestsEvent {
                public final java.util.Map<Identifier, Holder<TestEnvironmentDefinition<?>>> environments = new java.util.LinkedHashMap<>();
                public final java.util.Map<Identifier, GameTestInstance> tests = new java.util.LinkedHashMap<>();
                public Holder<TestEnvironmentDefinition<?>> registerEnvironment(Identifier name, TestEnvironmentDefinition<?>... definitions) {
                    if (definitions.length != 0 || environments.containsKey(name)) throw new IllegalStateException("environment " + name);
                    Holder<TestEnvironmentDefinition<?>> holder = new Holder<>(null, name); environments.put(name, holder); return holder;
                }
                public void registerTest(Identifier name, GameTestInstance test) { if (tests.put(name, test) != null) throw new IllegalStateException("duplicate " + name); }
            }
        """,
        "net/neoforged/neoforge/registries/RegisterEvent.java" to """
            package net.neoforged.neoforge.registries;
            import net.minecraft.resources.*;
            public class RegisterEvent {
                private final ResourceKey<? extends net.minecraft.core.Registry<?>> key;
                public final java.util.Map<Identifier, Object> entries = new java.util.LinkedHashMap<>();
                public RegisterEvent(ResourceKey<? extends net.minecraft.core.Registry<?>> key) { this.key = key; }
                public ResourceKey<? extends net.minecraft.core.Registry<?>> getRegistryKey() { return key; }
                public <T> void register(ResourceKey<? extends net.minecraft.core.Registry<T>> registry, Identifier id, java.util.function.Supplier<T> value) { entries.put(id, value.get()); }
            }
        """,
        "net/neoforged/neoforge/gametest/GameTestHooks.java" to "package net.neoforged.neoforge.gametest; public class GameTestHooks { public static boolean enabled = true; public static boolean isGametestEnabled() { return enabled; } }",
        "net/neoforged/fml/common/EventBusSubscriber.java" to "package net.neoforged.fml.common; public @interface EventBusSubscriber { String modid(); }",
        "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
        "net/minecraft/world/level/ChunkPos.java" to "package net.minecraft.world.level; public record ChunkPos(int x, int z) {}",
        "net/minecraft/server/level/TicketType.java" to "package net.minecraft.server.level; public record TicketType(long timeout, int flags, boolean forceNaturalSpawning) { public static final long NO_TIMEOUT = 0L; public static final int FLAG_LOADING = 2; public static final int FLAG_SIMULATION = 4; public TicketType(long timeout, int flags) { this(timeout, flags, false); } }",
        "net/minecraft/server/level/ServerChunkCache.java" to "package net.minecraft.server.level; import net.minecraft.world.level.ChunkPos; public class ServerChunkCache { public ChunkPos ticketPos; public int ticketRadius; public TicketType ticketType; public void addTicketWithRadius(TicketType type, ChunkPos pos, int radius) { this.ticketType = type; this.ticketPos = pos; this.ticketRadius = radius; } }",
        "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; import java.util.*; public class ServerLevel { public final ServerChunkCache chunkSource = new ServerChunkCache(); public final Set<String> loadedChunks = new LinkedHashSet<>(); public ServerChunkCache getChunkSource() { return chunkSource; } public void getChunk(int cx, int cz) { loadedChunks.add(cx + \",\" + cz); } }",
        "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; import net.minecraft.server.level.ServerLevel; public class MinecraftServer { public final ServerLevel level = new ServerLevel(); public ServerLevel overworld() { return level; } }",
        "net/minecraft/gametest/framework/GameTestServer.java" to "package net.minecraft.gametest.framework; import net.minecraft.server.MinecraftServer; public class GameTestServer extends MinecraftServer {}",
        "net/neoforged/neoforge/event/server/ServerStartingEvent.java" to "package net.neoforged.neoforge.event.server; import net.minecraft.server.MinecraftServer; public class ServerStartingEvent { private final MinecraftServer server; public ServerStartingEvent(MinecraftServer server) { this.server = server; } public MinecraftServer getServer() { return server; } }"
    )

    private val tests = """
        package example.gametest;
        import example.Example;
        import net.minecraft.gametest.framework.GameTest;
        import net.minecraft.gametest.framework.GameTestAssertException;
        import net.minecraft.gametest.framework.GameTestHelper;
        import net.neoforged.neoforge.gametest.GameTestHolder;
        import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
        @GameTestHolder(Example.MODID)
        @PrefixGameTestTemplate(false)
        public final class ExampleGameTests {
            private static final String EMPTY = "empty";
            private static final int TICKS_PER_SECOND = 20;
            public static int calls;
            private ExampleGameTests() {}
            @GameTest(template = EMPTY, timeoutTicks = TICKS_PER_SECOND * 2)
            public static void Places_Thing(GameTestHelper helper) { calls++; helper.assertTrue(calls > 0, "counted"); helper.succeed(); }
            @GameTest(template = "light_" + EMPTY, batch = "bath_light", timeoutTicks = 2000, setupTicks = 5L, required = false)
            public static void light(GameTestHelper helper) { throw new GameTestAssertException("light " + calls); }
            @PrefixGameTestTemplate
            @net.minecraft.gametest.framework.GameTest(batch = "defaultBatch", rotationSteps = 1)
            public static void prefixed(GameTestHelper helper) throws Exception { throw new java.io.IOException("checked"); }
            @GameTest(template = EMPTY)
            public static void asserts(GameTestHelper h) { throw new AssertionError("error"); }
            static void notATest(GameTestHelper helper) {}
        }
    """

    private val instanceTests = """
        package example.gametest;
        import net.minecraft.gametest.framework.*;
        import net.neoforged.neoforge.gametest.*;
        @GameTestHolder("other")
        @PrefixGameTestTemplate(false)
        public class InstanceTests {
            public static int instances;
            public InstanceTests() { instances++; }
            @GameTest(templateNamespace = "example", template = "empty", manualOnly = true, skyAccess = true)
            public void runs(GameTestHelper helper) { helper.succeed(); }
        }
    """

    private fun project(name: String, files: Map<String, String>): Path {
        val root = temp.resolve(name).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/Example.java", "package example; public final class Example { public static final String MODID = \"example\"; }")
        files.forEach { (path, text) -> put(root, path, text) }
        return root
    }

    private fun run(root: Path, structures: Neo2612GameTestStructures = Neo2612GameTestStructures()): Pair<com.modporter.core.pipeline.PassResult, com.modporter.core.pipeline.PassResult> {
        val api = temp.resolve("api-1211").also { dir -> if (!dir.exists()) sourceApi.forEach { (path, code) -> put(dir, path, code) } }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        Files.list(root.resolve("src")).use { sets -> sets.toList() }.map { it.resolve("java") }.filter { it.isDirectory() }
            .forEach { solver.add(JavaParserTypeSolver(it, config)) }
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val apiResult = Neo2612ApiTypesPass(context, { config }, { solver }, gameTestStructures = structures).apply(root)
        val resources = Neo2612ResourcesPass(context, null, structures).apply(root)
        return apiResult to resources
    }

    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readBytes().toList() } }

    @Test fun `server test selectors retain exact names and the default full suite`() {
        val relative = "src/main/java/example/gametest/Selector.java"
        val root = project("server-selector", mapOf(relative to """
            package example.gametest;
            import java.util.Collection;
            import net.minecraft.gametest.framework.GameTestServer;
            import net.minecraft.gametest.framework.TestFunction;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.ModifyVariable;
            @Mixin(GameTestServer.class)
            public abstract class Selector {
                @ModifyVariable(method = "create", at = @At("HEAD"), argsOnly = true)
                private static Collection<TestFunction> choose(Collection<TestFunction> all) {
                    String include = System.getProperty("example.tests.include");
                    if (include == null) return all;
                    var selected = all.stream().filter(test -> include.equals(test.testName())).toList();
                    if (selected.isEmpty()) throw new IllegalArgumentException(include);
                    selected.stream().map(TestFunction::testName).toList();
                    return selected;
                }
            }
        """))
        val (result, _) = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val printed = root.resolve(relative).readText()
        assertFalse(printed.contains("TestFunction"), printed)
        assertContains(printed, "@org.spongepowered.asm.mixin.injection.ModifyArg")
        assertContains(printed, "GameTestBatchFactory;divideIntoBatches")
        assertContains(printed, "if (include == null) return all;")
        assertContains(printed, "modporterTest -> modporterTest.key().identifier().getPath()")
        assertContains(printed, "throw new IllegalArgumentException(include)")
    }

    @Test fun `the test enclosure guard keeps its condition on the new instance method`() {
        val relative = "src/main/java/example/gametest/Enclosure.java"
        val root = project("test-enclosure", mapOf(relative to """
            package example.gametest;
            import net.minecraft.gametest.framework.StructureUtils;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.phys.AABB;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(StructureUtils.class)
            public abstract class Enclosure {
                @Inject(method = "encaseStructure", at = @At("HEAD"), cancellable = true)
                private static void openArena(AABB bounds, ServerLevel level, boolean roof, CallbackInfo ci) {
                    if (Boolean.getBoolean("example.tests.isolatedWorld")) ci.cancel();
                }
            }
        """))
        val (result, _) = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val printed = root.resolve(relative).readText()
        assertContains(printed, "@Mixin(net.minecraft.world.level.block.entity.TestInstanceBlockEntity.class)")
        assertContains(printed, "method = \"encaseStructure()V\"")
        assertContains(printed, "private void openArena(CallbackInfo ci)")
        assertContains(printed.replace(Regex("\\s+"), " "), "if (Boolean.getBoolean(\"example.tests.isolatedWorld\")) ci.cancel();")
    }

    @Test fun `untyped block entity checks preserve inferred type and evaluate the original receiver once`() {
        val relative = "src/main/java/example/gametest/Lookup.java"
        val root = project("block-entity-lookup", mapOf(relative to """
            package example.gametest;
            import net.minecraft.core.BlockPos;
            import net.minecraft.gametest.framework.GameTestHelper;
            import net.minecraft.world.level.block.entity.BlockEntity;
            public class Lookup extends GameTestHelper {
                private static class Sample extends BlockEntity {}
                private GameTestHelper helper() { return this; }
                private BlockPos next() { return new BlockPos(); }
                public BlockEntity explicit() { return helper().<Sample>getBlockEntity(next()); }
                public BlockEntity inherited() { return getBlockEntity(next()); }
            }
        """))
        val (result, _) = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val rewritten = root.resolve(relative).readText()
        assertContains(rewritten, "LegacyGameTestBlockEntities.<Sample>getBlockEntity(helper(), next())")
        assertContains(rewritten, "LegacyGameTestBlockEntities.getBlockEntity(this, next())")
        val support = root.resolve("src/main/java/com/modporter/generated/example/v2612/gametest/LegacyGameTestBlockEntities.java").readText()
        assertContains(support, "helper.assertionException(pos, Component.literal(\"Missing block entity\"))")
    }

    @Test fun `holder tests become explicit registry-bound instances with 1_21_1 names templates batches and exception wrapping`() {
        val root = project("accepted", mapOf(
            "src/main/java/example/gametest/ExampleGameTests.java" to tests,
            "src/main/java/example/gametest/InstanceTests.java" to instanceTests,
            "src/main/resources/gameteststructures/empty.snbt" to "{DataVersion: 3465, size: [3, 3, 3], palette: [{Name: \"minecraft:air\"}], blocks: [{state: 0, pos: [0, 0, 0]}], entities: []}",
            "src/main/resources/gameteststructures/light_empty.snbt" to "{size:[12,8,12],palette:[\"minecraft:stone{a:b}\"],data:[{state:\"minecraft:stone{a:b}\",pos:[0,0,0]}],entities:[],n:300b,f:1.5f,l:2L}",
            "src/main/resources/gameteststructures/examplegametests.prefixed.snbt" to "{size:[1,1,1],palette:[],blocks:[],entities:[]}",
            "src/main/resources/data/example/structure/unused.nbt" to "ignored"))
        val (api, resources) = run(root)
        assertTrue(api.errors.isEmpty(), api.errors.joinToString())
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val holder = root.resolve("src/main/java/example/gametest/ExampleGameTests.java").readText()
        assertFalse(holder.contains("@GameTest") || holder.contains("@PrefixGameTestTemplate") || holder.contains("import net.minecraft.gametest.framework.GameTest;"), holder)
        assertTrue(holder.contains("new com.modporter.generated.example.v2612.gametest.LegacyGameTestAssertException(\"light \" + calls)"), holder)
        val sourceType = StaticJavaParser.parse(tests).getClassByName("ExampleGameTests").orElseThrow()
        val targetType = StaticJavaParser.parse(holder).getClassByName("ExampleGameTests").orElseThrow()
        assertEquals(sourceType.getMethodsByName("Places_Thing").single().body, targetType.getMethodsByName("Places_Thing").single().body)
        val registrar = root.resolve("src/main/java/com/modporter/generated/example/v2612/gametest/LegacyGameTests.java").readText()
        assertTrue(registrar.startsWith("// SPDX-License-Identifier: Apache-2.0"))
        assertTrue(registrar.contains("@net.neoforged.fml.common.EventBusSubscriber(modid = \"example\")"), registrar)
        assertFalse(registrar.contains("notatest"))
        // Binary templates are exactly the compounds 1.21.1 unpacked from the text templates.
        val empty = root.resolve("src/main/resources/data/example/structure/empty.nbt")
        assertEquals("{DataVersion:3465,size:[3,3,3],palette:[],blocks:[{state:0,pos:[0,0,0]}],entities:[]}", describe(empty))
        assertEquals("{size:[12,8,12],palette:[{Properties:{a:\"b\"},Name:\"minecraft:stone\"}],entities:[],n:\"300b\",f:1.5f,l:2L,blocks:[{state:0,pos:[0,0,0]}]}",
            describe(root.resolve("src/main/resources/data/example/structure/light_empty.nbt")))
        assertTrue(root.resolve("src/main/resources/data/example/structure/examplegametests.prefixed.nbt").isRegularFile())
        assertTrue(root.resolve("src/main/resources/gameteststructures/empty.snbt").isRegularFile())

        val classes = temp.resolve("classes").createDirectories()
        val target = temp.resolve("api-2612").also { dir -> targetApi.forEach { (path, code) -> put(dir, path, code) } }
        put(root, "src/main/java/example/Probe.java", """
            package example;
            import net.minecraft.gametest.framework.*;
            import net.minecraft.resources.Identifier;
            import com.modporter.generated.example.v2612.gametest.LegacyGameTests;
            public final class Probe {
                public static String verify() {
                    var functions = new net.neoforged.neoforge.registries.RegisterEvent(net.minecraft.core.registries.Registries.TEST_FUNCTION);
                    var items = new net.neoforged.neoforge.registries.RegisterEvent(net.minecraft.core.registries.Registries.ITEM);
                    LegacyGameTests.registerFunctions(items);
                    if (!items.entries.isEmpty()) throw new AssertionError("functions registered into another registry");
                    net.neoforged.neoforge.gametest.GameTestHooks.enabled = false;
                    LegacyGameTests.registerFunctions(functions);
                    if (!functions.entries.isEmpty()) throw new AssertionError("functions registered while GameTests are disabled");
                    net.neoforged.neoforge.gametest.GameTestHooks.enabled = true;
                    var nonGameTestServer = new net.minecraft.server.MinecraftServer();
                    LegacyGameTests.prepareLegacySpawnChunks(new net.neoforged.neoforge.event.server.ServerStartingEvent(nonGameTestServer));
                    if (!nonGameTestServer.level.loadedChunks.isEmpty()) throw new AssertionError("non-GameTestServer loaded spawn chunks");
                    var gameTestServer = new net.minecraft.gametest.framework.GameTestServer();
                    LegacyGameTests.prepareLegacySpawnChunks(new net.neoforged.neoforge.event.server.ServerStartingEvent(gameTestServer));
                    if (gameTestServer.level.chunkSource.ticketRadius != 3 || !new net.minecraft.world.level.ChunkPos(0, 0).equals(gameTestServer.level.chunkSource.ticketPos)) {
                        throw new AssertionError("spawn chunk ticket missing");
                    }
                    if (gameTestServer.level.loadedChunks.size() != 49) throw new AssertionError("expected 49 loaded spawn chunks, got " + gameTestServer.level.loadedChunks.size());
                    LegacyGameTests.registerFunctions(functions);
                    var event = new net.neoforged.neoforge.event.RegisterGameTestsEvent();
                    LegacyGameTests.registerTests(event);
                    StringBuilder out = new StringBuilder();
                    out.append(functions.entries.keySet()).append('|').append(event.environments.keySet()).append('|');
                    for (var entry : event.tests.entrySet()) {
                        var test = (FunctionGameTestInstance) entry.getValue();
                        var info = test.info;
                        if (!test.function.identifier().equals(entry.getKey())) throw new AssertionError("function key differs");
                        out.append(entry.getKey()).append('=').append(info.structure()).append(',').append(info.environment().id()).append(',').append(info.maxTicks())
                            .append(',').append(info.setupTicks()).append(',').append(info.required()).append(',').append(info.rotation()).append(',').append(info.manualOnly())
                            .append(',').append(info.maxAttempts()).append(',').append(info.requiredSuccesses()).append(',').append(info.skyAccess()).append(',').append(info.padding()).append(';');
                    }
                    @SuppressWarnings("unchecked")
                    java.util.function.Consumer<GameTestHelper> places = (java.util.function.Consumer<GameTestHelper>) functions.entries.get(Identifier.parse("example:places_thing"));
                    GameTestHelper helper = new GameTestHelper();
                    places.accept(helper);
                    if (helper.succeeded != 1 || example.gametest.ExampleGameTests.calls != 1) throw new AssertionError("static test did not run once");
                    try { ((java.util.function.Consumer<GameTestHelper>) functions.entries.get(Identifier.parse("example:light"))).accept(helper); throw new AssertionError("no failure"); }
                    catch (GameTestAssertException expected) { out.append(expected.getMessage()).append('/').append(expected.getDescription().getString()).append('|'); }
                    try { ((java.util.function.Consumer<GameTestHelper>) functions.entries.get(Identifier.parse("example:examplegametests.prefixed"))).accept(helper); throw new AssertionError("no failure"); }
                    catch (RuntimeException expected) { out.append(expected.getClass().getSimpleName()).append(':').append(expected.getCause().getClass().getSimpleName()).append('|'); }
                    try { ((java.util.function.Consumer<GameTestHelper>) functions.entries.get(Identifier.parse("example:asserts"))).accept(helper); throw new IllegalStateException("no failure"); }
                    catch (RuntimeException expected) { out.append(expected.getCause().getClass().getSimpleName()).append('|'); }
                    ((java.util.function.Consumer<GameTestHelper>) functions.entries.get(Identifier.parse("example:runs"))).accept(helper);
                    ((java.util.function.Consumer<GameTestHelper>) functions.entries.get(Identifier.parse("example:runs"))).accept(helper);
                    out.append(example.gametest.InstanceTests.instances);
                    return out.toString();
                }
            }
        """)
        val files = listOf(root.resolve("src/main/java"), target).flatMap { dir -> Files.walk(dir).use { stream -> stream.filter { it.extension == "java" }.toList() } }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        val result = java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use {
            it.loadClass("example.Probe").getMethod("verify").invoke(null) as String
        }
        assertEquals(
            "[example:places_thing, example:light, example:examplegametests.prefixed, example:asserts, example:runs]|[example:default_batch, example:bath_light]|" +
            "example:places_thing=example:empty,example:default_batch,40,0,true,NONE,false,1,1,false,0;" +
            "example:light=example:light_empty,example:bath_light,2000,5,false,NONE,false,1,1,false,0;" +
            "example:examplegametests.prefixed=example:examplegametests.prefixed,example:default_batch,100,0,true,CLOCKWISE_90,false,1,1,false,0;" +
            "example:asserts=example:empty,example:default_batch,100,0,true,NONE,false,1,1,false,0;" +
            "example:runs=example:empty,example:default_batch,100,0,true,NONE,true,1,1,true,0;" +
            "light 1/light 1|RuntimeException:IOException|AssertionError|2", result)
    }

    @Test fun `tests in a separate source-set mod are registered by that mod and keep its binary templates`() {
        val root = project("source-set", mapOf(
            "src/bucketTest/java/example/bucket/BucketTests.java" to """
                package example.bucket;
                import net.minecraft.gametest.framework.*;
                import net.neoforged.neoforge.gametest.*;
                @GameTestHolder("bucket_caps") @PrefixGameTestTemplate(false)
                public final class BucketTests {
                    @GameTest(template = "empty_1x1") public static void fills(GameTestHelper helper) { helper.succeed(); }
                }
            """,
            "src/bucketTest/resources/META-INF/neoforge.mods.toml" to "modLoader=\"javafml\"\n[[mods]]\nmodId=\"bucket_tests\"\n",
            "src/bucketTest/resources/data/bucket_caps/structure/empty_1x1.nbt" to "binary"))
        val (api, resources) = run(root)
        assertTrue(api.errors.isEmpty() && resources.errors.isEmpty(), (api.errors + resources.errors).joinToString())
        val registrar = root.resolve("src/bucketTest/java/com/modporter/generated/bucket_tests/v2612/gametest/LegacyGameTests.java").readText()
        assertTrue(registrar.contains("modid = \"bucket_tests\"") && registrar.contains("\"bucket_caps:fills\"") && registrar.contains("\"bucket_caps:empty_1x1\""), registrar)
        assertFalse(root.resolve("src/main/java/com/modporter/generated").exists())
        assertFalse(root.resolve("src/bucketTest/java/example/bucket/BucketTests.java").readText().contains("@GameTest"))
    }

    @Test fun `runtime-computed or unprovable GameTest shapes refuse atomically`() {
        val variants = mapOf(
            "generator" to tests.replace("static void notATest(GameTestHelper helper) {}",
                "@net.minecraft.gametest.framework.GameTestGenerator public static java.util.Collection<net.minecraft.gametest.framework.TestFunction> generate() { return java.util.List.of(); }"),
            "outside-holder" to tests.replace("@GameTestHolder(Example.MODID)", ""),
            "attempts" to tests.replace("timeoutTicks = TICKS_PER_SECOND * 2)", "timeoutTicks = TICKS_PER_SECOND * 2, attempts = 3)"),
            "private" to tests.replace("public static void light", "static void light"),
            "duplicate" to tests.replace("public static void asserts", "public static void light2").replace("@GameTest(template = EMPTY)\n", "@GameTest(template = EMPTY)\n").replace("void light2", "void LIGHT"),
            "library-constant" to tests.replace("template = EMPTY, timeoutTicks = TICKS_PER_SECOND", "template = java.io.File.separator, timeoutTicks = TICKS_PER_SECOND"),
            "removed-helper-member" to tests.replace("\"counted\"); helper.succeed(); }", "\"counted\"); helper.setNight(); helper.succeed(); }"),
            "event" to tests.replace("static void notATest(GameTestHelper helper) {}", "static void listen(net.neoforged.neoforge.event.RegisterGameTestsEvent event) { event.register(ExampleGameTests.class); }"),
            "missing-structure" to tests.replace("template = EMPTY, timeoutTicks = TICKS_PER_SECOND", "template = \"nowhere\", timeoutTicks = TICKS_PER_SECOND"))
        for ((name, text) in variants) {
            val root = project("refused-$name", mapOf(
                "src/main/java/example/gametest/ExampleGameTests.java" to text,
                "src/main/resources/gameteststructures/empty.snbt" to "{size:[1,1,1],palette:[],blocks:[],entities:[]}",
                "src/main/resources/gameteststructures/light_empty.snbt" to "{size:[1,1,1],palette:[],blocks:[],entities:[]}",
                "src/main/resources/gameteststructures/examplegametests.prefixed.snbt" to "{size:[1,1,1],palette:[],blocks:[],entities:[]}"))
            val before = snapshot(root)
            val (api, resources) = run(root)
            assertTrue(api.errors.isNotEmpty() || resources.errors.isNotEmpty(), "unprovable GameTest shape accepted: $name")
            val reason = mapOf("generator" to "GameTestGenerator has no 26.1.2 binding", "outside-holder" to "@GameTest outside a @GameTestHolder",
                "attempts" to "non-default attempts/requiredSuccesses", "private" to "is not public", "duplicate" to "GameTest identity example:light is declared by",
                "library-constant" to "not declared in project source", "removed-helper-member" to "GameTestHelper#setNight() has no 26.1.2 counterpart",
                "event" to "RegisterGameTestsEvent#register collected test methods", "missing-structure" to "GameTest structure example:nowhere").getValue(name)
            assertTrue((api.errors + resources.errors).any { it.contains(reason) }, "$name: ${api.errors + resources.errors}")
            if (api.errors.isNotEmpty()) assertEquals(before, snapshot(root), name)
        }
    }

    @Test fun `ambiguous or broken 1_21_1 templates refuse`() {
        for ((name, extra) in mapOf(
            "both-locations" to mapOf("src/main/resources/data/example/structure/empty.nbt" to "binary"),
            "unclosed" to mapOf("src/main/resources/gameteststructures/empty.snbt" to "{size:[1,1,1],palette:[\"minecraft:stone{a:b\"],data:[]}"),
            "mixed-list" to mapOf("src/main/resources/gameteststructures/empty.snbt" to "{size:[1,1b,1]}"),
            "missing-palette-entry" to mapOf("src/main/resources/gameteststructures/empty.snbt" to "{palette:[\"a\"],data:[{state:\"b\"}]}"))) {
            val root = project("template-$name", mapOf(
                "src/main/java/example/gametest/ExampleGameTests.java" to tests,
                "src/main/resources/gameteststructures/empty.snbt" to "{size:[1,1,1],palette:[],blocks:[],entities:[]}",
                "src/main/resources/gameteststructures/light_empty.snbt" to "{size:[1,1,1],palette:[],blocks:[],entities:[]}",
                "src/main/resources/gameteststructures/examplegametests.prefixed.snbt" to "{size:[1,1,1],palette:[],blocks:[],entities:[]}") + extra)
            val (_, resources) = run(root)
            assertTrue(resources.errors.isNotEmpty(), "broken template accepted: $name")
            val reason = mapOf("both-locations" to "several 1.21.1 templates", "unclosed" to "Unclosed block state", "mixed-list" to "Can't insert",
                "missing-palette-entry" to "missing from palette").getValue(name)
            assertTrue(resources.errors.any { it.contains(reason) }, "$name: ${resources.errors}")
            assertFalse(root.resolve("src/main/resources/data/example/structure/light_empty.nbt").exists(), name)
        }
    }

    @Test fun `NeoForge testframework tests keep their test data under the 26_1_2 framework annotation`() {
        val frameworkTests = """
            package example.frameworktests;
            import net.minecraft.gametest.framework.GameTest;
            import net.neoforged.testframework.DynamicTest;
            import net.neoforged.testframework.annotation.ForEachTest;
            import net.neoforged.testframework.annotation.TestHolder;
            import net.neoforged.testframework.gametest.EmptyTemplate;
            @ForEachTest(groups = "custom-item")
            public class FrameworkTests {
                private static final String NS = "example";
                @GameTest
                @EmptyTemplate(floor = true)
                @TestHolder(description = "empty template")
                public static void emptyTemplate(final DynamicTest test) { test.onGameTest(helper -> helper.succeed()); }
                @GameTest(templateNamespace = NS, template = "box", setupTicks = 5L, timeoutTicks = 40, batch = "framework", required = false)
                @TestHolder(description = "named template")
                public static void namedTemplate(final DynamicTest test) { test.onGameTest(helper -> helper.succeed()); }
            }
        """
        val root = project("testframework", mapOf("src/test/java/example/frameworktests/FrameworkTests.java" to frameworkTests))
        val (api, _) = run(root)
        assertTrue(api.errors.isEmpty(), api.errors.joinToString())
        val output = root.resolve("src/test/java/example/frameworktests/FrameworkTests.java").readText()
        assertFalse(output.contains("import net.minecraft.gametest.framework.GameTest;"), output)
        val methods = StaticJavaParser.parse(output).getClassByName("FrameworkTests").orElseThrow()
        assertEquals("@net.neoforged.testframework.gametest.GameTest", methods.getMethodsByName("emptyTemplate").single().annotations.first().toString())
        assertEquals("@net.neoforged.testframework.gametest.GameTest(timeoutTicks = 40, batch = \"framework\", required = false, template = \"example:box\", setupTicks = 5)",
            methods.getMethodsByName("namedTemplate").single().annotations.first().toString())
        assertFalse(root.resolve("src/test/java/com/modporter/generated").exists(), "framework tests need no generated registrar")
        for ((name, text) in mapOf(
            "ignored-template" to frameworkTests.replace("@GameTest\n", "@GameTest(template = \"box\")\n"),
            "manual-only" to frameworkTests.replace("timeoutTicks = 40,", "timeoutTicks = 40, manualOnly = true,"),
            "no-holder" to frameworkTests.replace("@TestHolder(description = \"named template\")", ""))) {
            val refused = project("testframework-$name", mapOf("src/test/java/example/frameworktests/FrameworkTests.java" to text))
            val before = snapshot(refused)
            val (result, _) = run(refused)
            assertTrue(result.errors.isNotEmpty(), "unprovable testframework shape accepted: $name")
            assertEquals(before, snapshot(refused), name)
        }
    }

    @Test fun `version-relative DataVersion fixtures inside GameTests move to 26_1_2`() {
        val source = """
            package example.gametest;
            import example.Example;
            import net.minecraft.SharedConstants;
            import net.minecraft.gametest.framework.GameTest;
            import net.minecraft.gametest.framework.GameTestHelper;
            import net.neoforged.neoforge.gametest.GameTestHolder;
            import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
            @GameTestHolder(Example.MODID)
            @PrefixGameTestTemplate(false)
            public class VersionFixtureTests {
                public record Snapshot(String version, int dataVersion) {}
                @GameTest(template = "empty")
                public static void currentVersionRoundTrip(GameTestHelper helper) {
                    int actual = SharedConstants.getCurrentVersion().getDataVersion().getVersion();
                    helper.assertTrue(actual == SharedConstants.getCurrentVersion().getDataVersion().getVersion() && actual == 3955, "matches current");
                    helper.assertTrue(actual == 3955, "unrelated literal 3955 outside current-version check");
                    Snapshot next = new Snapshot("1.21.2", 4080);
                    helper.succeed();
                }
            }
        """
        val root = project("version-fixtures", mapOf(
            "src/main/java/example/gametest/VersionFixtureTests.java" to source,
            "src/main/resources/gameteststructures/empty.snbt" to "{size:[1,1,1],palette:[],blocks:[],entities:[]}"))
        val (api, resources) = run(root)
        assertTrue(api.errors.isEmpty(), api.errors.joinToString())
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val migrated = root.resolve("src/main/java/example/gametest/VersionFixtureTests.java").readText()
        assertTrue(migrated.contains("dataVersion().version() && actual == 4790"), migrated)
        assertTrue(migrated.contains("helper.assertTrue(actual == 3955, \"unrelated literal 3955 outside current-version check\")"), migrated)
        assertTrue(migrated.contains("int actual = SharedConstants.getCurrentVersion().dataVersion().version();"), migrated)
        assertTrue(migrated.contains("new Snapshot(\"26.1.3\", 4900)"), migrated)
    }

    /** A compact SNBT-like rendering of a gzip binary NBT file, for exact structural assertions. */
    private fun describe(file: Path): String = DataInputStream(GZIPInputStream(file.inputStream())).use { input ->
        assertEquals(10, input.readByte().toInt()); assertEquals("", input.readUTF())
        fun payload(type: Int): String = when (type) {
            1 -> "${input.readByte()}b"; 2 -> "${input.readShort()}s"; 3 -> "${input.readInt()}"; 4 -> "${input.readLong()}L"
            5 -> "${input.readFloat()}f"; 6 -> "${input.readDouble()}d"; 8 -> "\"${input.readUTF()}\""
            9 -> { val element = input.readByte().toInt(); val size = input.readInt(); (0 until size).joinToString(",", "[", "]") { payload(element) } }
            10 -> buildList { while (true) { val t = input.readByte().toInt(); if (t == 0) break; add(input.readUTF() + ":" + payload(t)) } }.joinToString(",", "{", "}")
            else -> error("unexpected tag $type")
        }
        payload(10)
    }
}
