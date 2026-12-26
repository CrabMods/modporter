package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ClientBoundaryContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }
    @Test fun `client tooltips retain inherited server behavior and static callbacks retain explicit side dispatch`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/neoforged/api/distmarker/Dist.java" to "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }",
            "net/neoforged/api/distmarker/OnlyIn.java" to "package net.neoforged.api.distmarker; public @interface OnlyIn { Dist value(); }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/TooltipFlag.java" to "package net.minecraft.world.item; public interface TooltipFlag {}",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public class Component {}",
            "net/minecraft/client/particle/Particle.java" to "package net.minecraft.client.particle; public class Particle {}",
            "net/minecraft/client/particle/ParticleProvider.java" to "package net.minecraft.client.particle; public interface ParticleProvider<T> {}",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource {}",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/block/Block.java" to """
                package net.minecraft.world.level.block;
                public class Block { public void animateTick(net.minecraft.world.level.block.state.BlockState state,
                    net.minecraft.world.level.Level world, net.minecraft.core.BlockPos pos, net.minecraft.util.RandomSource random) {} }
            """.trimIndent(),
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item { public static class TooltipContext {}
                    public void appendHoverText(ItemStack stack, TooltipContext context, java.util.List<net.minecraft.network.chat.Component> lines, TooltipFlag flag) {}
                }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        val file = put(source, "src/main/java/example/ClientItem.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            import net.minecraft.world.item.*;
            import net.minecraft.network.chat.Component;
            class ClientItem extends Item {
                @OnlyIn(Dist.CLIENT) @Override
                public void appendHoverText(ItemStack stack, TooltipContext context, java.util.List<Component> lines, TooltipFlag flag) { lines.add(new Component()); }
                @OnlyIn(Dist.CLIENT) static void setup() { observe(); }
                @OnlyIn(Dist.CLIENT) public int progression() { return 7; }
                static void observe() {}
            }
        """.trimIndent())
        val particles = put(source, "src/main/java/example/Particles.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class Particles extends net.minecraft.client.particle.Particle {
                @OnlyIn(Dist.CLIENT)
                static class Factory implements net.minecraft.client.particle.ParticleProvider<Object> {
                    @OnlyIn(Dist.CLIENT) Object model() { return new Object(); }
                }
            }
        """.trimIndent())
        val leaves = put(source, "src/main/java/example/Leaves.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class Leaves extends net.minecraft.world.level.block.Block {
                static int calls;
                @OnlyIn(Dist.CLIENT) @Override
                public void animateTick(net.minecraft.world.level.block.state.BlockState state,
                        net.minecraft.world.level.Level world, net.minecraft.core.BlockPos pos, net.minecraft.util.RandomSource random) {
                    super.animateTick(state, world, pos, random); calls++;
                }
            }
        """.trimIndent())
        val surface = put(source, "src/main/java/example/Surface.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            interface Surface { @OnlyIn(Dist.CLIENT) default void animate(int x) { ClientItem.observe(); } }
        """.trimIndent())
        val unsupported = put(source, "src/main/java/example/Unsupported.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class Unsupported { @OnlyIn(Dist.CLIENT) Runnable value() { return new Runnable() { public void run() { } }; } }
        """.trimIndent())
        val inheritedUnsupported = put(source, "src/main/java/example/Inherited.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class Parent { int inheritedGetter() { return 1; } }
            class Inherited extends Parent {
                @OnlyIn(Dist.CLIENT) int inheritedGetter() { return 2; }
            }
        """.trimIndent())
        val commonUnsupported = put(source, "src/main/java/example/CommonClient.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            @OnlyIn(Dist.CLIENT) interface CommonClient { int value(); }
        """.trimIndent())
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        }
        val before = file.readText()
        val refused = run()
        assertTrue(refused.errors.any { "declares a class in its client body" in it }, refused.errors.joinToString())
        assertFalse(refused.errors.any { "inheritedGetter" in it }, refused.errors.joinToString())
        assertTrue(refused.errors.any { "type loading needs" in it }, refused.errors.joinToString())
        assertEquals(before, file.readText())
        unsupported.writeText("package example; class Unsupported {}")
        commonUnsupported.writeText("package example; interface CommonClient {}")
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertFalse(output.contains("@OnlyIn"), output)
        assertTrue(output.contains("getDist() != net.neoforged.api.distmarker.Dist.CLIENT"), output)
        assertTrue(output.contains("super.appendHoverText(stack, context, modporterTooltipDisplay, lines, flag);"), output)
        assertTrue(output.contains("lines.accept(new Component())"), output)
        assertTrue(output.contains("return;"), output)
        assertTrue(output.contains("observe();"), output)
        assertTrue(output.contains("throw new java.lang.NoSuchMethodError(\"Client-only method: example.ClientItem.progression()\")"), output)
        assertTrue(output.contains("return 7;"), output)
        // A stripped override fell back to the inherited implementation on a 1.21.1 server.
        assertTrue(inheritedUnsupported.readText().contains("return super.inheritedGetter();"), inheritedUnsupported.readText())
        assertTrue(inheritedUnsupported.readText().contains("return 2;"), inheritedUnsupported.readText())
        assertFalse(surface.readText().contains("@OnlyIn"), surface.readText())
        assertTrue(surface.readText().contains("getDist() != net.neoforged.api.distmarker.Dist.CLIENT"), surface.readText())
        assertFalse(particles.readText().contains("@OnlyIn"))
        assertTrue(particles.readText().contains("return new Object();"))
        val animation = com.github.javaparser.StaticJavaParser.parse(leaves.readText())
            .getClassByName("Leaves").orElseThrow().getMethodsByName("animateTick").single()
        val fallback = animation.body.orElseThrow().getStatement(0).asIfStmt().thenStmt.asBlockStmt().statements
        assertEquals("super.animateTick(state, world, pos, random)", fallback[0].asExpressionStmt().expression.toString())
        assertTrue(fallback[1].isReturnStmt)
        assertTrue(leaves.readText().contains("calls++;"))
    }

    @Test fun `client-only classes keep failing their first server initialization while fields and constructors keep resolution`() {
        val source = temp.resolve("types").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("types-api")
        mapOf(
            "net/neoforged/api/distmarker/Dist.java" to "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }",
            "net/neoforged/api/distmarker/OnlyIn.java" to "package net.neoforged.api.distmarker; public @interface OnlyIn { Dist value(); }",
            "net/neoforged/fml/loading/FMLLoader.java" to """
                package net.neoforged.fml.loading;
                public class FMLLoader {
                    public static net.neoforged.api.distmarker.Dist dist = net.neoforged.api.distmarker.Dist.CLIENT;
                    public static FMLLoader getCurrent() { return new FMLLoader(); }
                    public net.neoforged.api.distmarker.Dist getDist() { return dist; }
                }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        val tracker = put(source, "src/main/java/example/Tracker.java", """
            package example;
            import net.neoforged.api.distmarker.Dist;
            import net.neoforged.api.distmarker.OnlyIn;
            @OnlyIn(Dist.CLIENT)
            public class Tracker {
                public static int created = Probe.mark();
                public static int value() { return created; }
                @OnlyIn(Dist.CLIENT) public static Object model() { return new Object(); }
            }
        """.trimIndent())
        val holder = put(source, "src/main/java/example/Holder.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class Base { }
            public class Holder extends Base {
                @OnlyIn(Dist.CLIENT) Object clientState;
                @OnlyIn(Dist.CLIENT) Holder(Object state) { this.clientState = state; }
                Holder() { }
            }
        """.trimIndent())
        val steam = put(source, "src/main/java/example/Steam.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class SteamBase { @OnlyIn(Dist.CLIENT) protected boolean showSteam(int x) { return x > 0; } }
            class Steam extends SteamBase { @Override @OnlyIn(Dist.CLIENT) protected boolean showSteam(int x) { return false; } }
        """.trimIndent())
        val enumeration = put(source, "src/main/java/example/Mode.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            @OnlyIn(Dist.CLIENT) enum Mode { A }
        """.trimIndent())
        val shadowed = put(source, "src/main/java/example/Shadow.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class ShadowBase { Object clientState; }
            class Shadow extends ShadowBase { @OnlyIn(Dist.CLIENT) Object clientState; }
        """.trimIndent())
        put(source, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                public static int marks;
                static int mark() { return ++marks; }
            }
        """.trimIndent())
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        }
        val refused = run()
        assertTrue(refused.errors.any { "enum constants initialize" in it }, refused.errors.joinToString())
        assertTrue(refused.errors.any { "inherited field" in it }, refused.errors.joinToString())
        assertTrue(tracker.readText().contains("@OnlyIn"))
        enumeration.writeText("package example; enum Mode { A }")
        shadowed.writeText("package example; class Shadow { }")
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = tracker.readText()
        assertFalse(output.contains("@OnlyIn"), output)
        val members = com.github.javaparser.StaticJavaParser.parse(output).getClassByName("Tracker").orElseThrow().members
        assertTrue(members.first() is com.github.javaparser.ast.body.InitializerDeclaration, output)
        assertFalse(holder.readText().contains("@OnlyIn"), holder.readText())
        // Client-only results whose override chain was stripped with them fail the server call.
        assertEquals(1, Regex("throw new java.lang.NoSuchMethodError\\(\"Client-only method: example.SteamBase.showSteam\\(int\\)\"\\)").findAll(steam.readText()).count(), steam.readText())
        assertTrue(steam.readText().contains("return super.showSteam(x);"), steam.readText())
        assertFalse(steam.readText().contains("@OnlyIn"), steam.readText())
        assertTrue(holder.readText().contains("this.clientState = state;"))
        val classes = temp.resolve("types-classes").createDirectories()
        val files = listOf(source.resolve("src/main/java"), api).flatMap { dir -> java.nio.file.Files.walk(dir).use { stream -> stream.filter { it.extension == "java" }.toList() } }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            val loaderClass = loader.loadClass("net.neoforged.fml.loading.FMLLoader")
            val dist = loader.loadClass("net.neoforged.api.distmarker.Dist")
            loaderClass.getField("dist").set(null, dist.enumConstants.single { (it as Enum<*>).name == "DEDICATED_SERVER" })
            val server = assertFailsWith<ExceptionInInitializerError> { Class.forName("example.Tracker", true, loader) }
            assertTrue(server.cause?.message.orEmpty().contains("Attempted to load class example.Tracker for invalid dist DEDICATED_SERVER"), server.cause?.message)
            assertEquals(0, loader.loadClass("example.Probe").getField("marks").getInt(null), "client-only static state was created on the server")
        }
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            assertEquals(1, loader.loadClass("example.Tracker").getMethod("value").invoke(null))
        }
    }

    private fun clientApi(api: Path) = mapOf(
        "net/neoforged/api/distmarker/Dist.java" to "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }",
        "net/neoforged/api/distmarker/OnlyIn.java" to "package net.neoforged.api.distmarker; public @interface OnlyIn { Dist value(); }",
        "net/neoforged/fml/loading/FMLLoader.java" to """
            package net.neoforged.fml.loading;
            public class FMLLoader {
                public static net.neoforged.api.distmarker.Dist dist = net.neoforged.api.distmarker.Dist.CLIENT;
                public static FMLLoader getCurrent() { return new FMLLoader(); }
                public net.neoforged.api.distmarker.Dist getDist() { return dist; }
            }
        """.trimIndent(),
        "net/neoforged/fml/common/EventBusSubscriber.java" to """
            package net.neoforged.fml.common;
            public @interface EventBusSubscriber { net.neoforged.api.distmarker.Dist[] value() default { net.neoforged.api.distmarker.Dist.CLIENT, net.neoforged.api.distmarker.Dist.DEDICATED_SERVER }; }
        """.trimIndent(),
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
        "net/minecraft/client/multiplayer/ProbeLevel.java" to "package net.minecraft.client.multiplayer; public class ProbeLevel extends net.minecraft.world.level.Level {}",
        "net/minecraft/client/renderer/Renderer.java" to "package net.minecraft.client.renderer; public class Renderer { public final int id; public Renderer(int id) { this.id = id; } }",
        "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
        "net/minecraft/world/entity/ProbeEntity.java" to """
            package net.minecraft.world.entity;
            public class ProbeEntity { public int events; public void handleProbeEvent(byte id) { events += 100; } protected int strength() { return 1; } }
        """.trimIndent()
    ).forEach { (name, value) -> put(api, name, value) }

    private fun runPass(api: Path, source: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `an interface default stripped on the server is absent from the fallback search`() {
        val source = temp.resolve("default-interfaces").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("default-api")
        clientApi(api)
        val fixture = """
            package example;
            import net.neoforged.api.distmarker.Dist;
            import net.neoforged.api.distmarker.OnlyIn;
            interface Renderer {
                @OnlyIn(Dist.CLIENT) default int frame() { return 1; }
            }
            class Animation implements Renderer {
                @Override @OnlyIn(Dist.CLIENT) public int frame() { return 2; }
            }
            class BaseAnimation implements Renderer {}
            class InheritedAnimation extends BaseAnimation {
                @Override @OnlyIn(Dist.CLIENT) public int frame() { return 3; }
            }
            class Gallery {
                private int value = 4;
                private int tour() { return 5; }
                class Interior extends BaseAnimation {
                    private int offset = 9;
                    @Override @OnlyIn(Dist.CLIENT) public int frame() {
                        return offset + value + tour() + Gallery.this.value + this.offset;
                    }
                }
            }
            public class RendererCalls {
                public static int animate() { return 10 * new Animation().frame() + new InheritedAnimation().frame(); }
                public static int inner() { return new Gallery().new Interior().frame(); }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/RendererCalls.java", fixture)
        val result = runPass(api, source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "NoSuchMethodError(\"Client-only method: example.Renderer.frame()\")")
        assertContains(output, "NoSuchMethodError(\"Client-only method: example.Animation.frame()\")")

        file.writeText(fixture.replace("@OnlyIn(Dist.CLIENT) default", "default"))
        val inherited = runPass(api, source)
        assertTrue(inherited.errors.isEmpty(), inherited.errors.joinToString())
        assertContains(file.readText(), "return example.Renderer.super.frame();")
        assertContains(file.readText(), "return super.frame();")

        val classes = temp.resolve("default-classes").createDirectories()
        val apiFiles = java.nio.file.Files.walk(api).use { files -> files.filter { it.extension == "java" }.toList() }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-d", classes.toString(), file.toString()) + apiFiles.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            val animate = loader.loadClass("example.RendererCalls").getMethod("animate")
            val inner = loader.loadClass("example.RendererCalls").getMethod("inner")
            val dist = loader.loadClass("net.neoforged.api.distmarker.Dist")
            assertEquals(23, animate.invoke(null))
            assertEquals(31, inner.invoke(null))
            loader.loadClass("net.neoforged.fml.loading.FMLLoader").getField("dist")
                .set(null, dist.enumConstants.single { (it as Enum<*>).name == "DEDICATED_SERVER" })
            assertEquals(11, animate.invoke(null))
            assertEquals(1, inner.invoke(null))
        }

        file.writeText(fixture.replace("class Animation implements Renderer", """
            interface OtherRenderer { default int frame() { return 4; } }
            class Animation implements Renderer, OtherRenderer
        """.trimIndent()).replace("@OnlyIn(Dist.CLIENT) default", "default"))
        val refused = runPass(api, source)
        assertTrue(refused.errors.any { "inherits an interface default without a proven target super call" in it }, refused.errors.joinToString())
    }

    @Test fun `a server-linkable abstract method keeps its client-only virtual dispatch`() {
        val source = temp.resolve("abstract-dispatch").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("abstract-api")
        clientApi(api)
        put(api, "net/neoforged/fml/loading/FMLLoader.java", """
            package net.neoforged.fml.loading;
            import net.neoforged.api.distmarker.Dist;
            public class FMLLoader { public static Dist getDist() { return Dist.CLIENT; } }
        """.trimIndent())
        val fixture = """
            package example;
            import net.neoforged.api.distmarker.*;
            import net.neoforged.fml.loading.FMLLoader;
            abstract class View {
                @OnlyIn(Dist.CLIENT) abstract int display();
                int guarded() {
                    if (FMLLoader.getDist() == Dist.CLIENT) return display();
                    return 0;
                }
                @OnlyIn(Dist.CLIENT) int clientCallback() {
                    java.util.function.IntSupplier deferred = this::display;
                    return deferred.getAsInt();
                }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/View.java", fixture)
        val transformed = runPass(api, source)
        assertTrue(transformed.errors.isEmpty(), transformed.errors.joinToString())
        assertContains(file.readText(), "abstract int display();")
        assertFalse(file.readText().contains("@OnlyIn"), file.readText())
        for (unsupported in listOf(
            fixture.replace("== Dist.CLIENT", "!= Dist.CLIENT"),
            fixture.replace("        return 0;", "        return display();"),
            fixture.replace("@OnlyIn(Dist.CLIENT) int clientCallback()", "int clientCallback()"),
            fixture.replace("        return 0;", "        return View.class.getDeclaredMethods().length;")
        )) {
            assertNotEquals(fixture, unsupported)
            file.writeText(unsupported)
            val refused = runPass(api, source)
            assertTrue(refused.errors.any { "OnlyIn method without a body" in it }, refused.errors.joinToString())
            assertEquals(unsupported, file.readText())
        }
    }

    /**
     * 1.21.1 FML stripped these methods from the class bytes on the server before verification; 26.1.2 keeps and verifies
     * every method. The ported class must verify on a server without client classes (as the 26.1.2 server jar ships
     * none), the server call must fail as the stripped call did, and the client must run the unchanged body.
     */
    @Test fun `static client-only methods keep server verification and stripped-call failures through a nested client holder`() {
        val source = temp.resolve("statics").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("statics-api")
        clientApi(api)
        val hooks = put(source, "src/main/java/example/Hooks.java", """
            package example;
            import net.neoforged.api.distmarker.Dist;
            import net.neoforged.api.distmarker.OnlyIn;
            import net.minecraft.client.renderer.Renderer;
            public class Hooks {
                static int clientCalls;
                @OnlyIn(Dist.CLIENT)
                public static Renderer renderer(Renderer fallback, int id) {
                    clientCalls++;
                    return id > 0 ? new Renderer(id) : fallback;
                }
                @OnlyIn(Dist.CLIENT)
                public static <T extends Comparable<T>> boolean twilight(T marker) {
                    return Worlds.isClient(new net.minecraft.client.multiplayer.ProbeLevel()) && marker != null;
                }
                @OnlyIn(Dist.CLIENT)
                public static void tick(Renderer renderer) {
                    // client tally
                    clientCalls += modporterExistingHelper(renderer.id);
                }
                private static int modporterExistingHelper(int id) { return id; }
                public static int server() { return 3; }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Worlds.java", """
            package example;
            public class Worlds { static boolean isClient(net.minecraft.world.level.Level level) { return level != null; } }
        """.trimIndent())
        // The client body as the previous in-place guard kept it in the class: verifying it loads the client class.
        put(source, "src/main/java/example/Control.java", """
            package example;
            public class Control {
                public static boolean twilight() { return Worlds.isClient(new net.minecraft.client.multiplayer.ProbeLevel()); }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Listeners.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            @net.neoforged.fml.common.EventBusSubscriber
            public class Listeners {
                public static int heard;
                @OnlyIn(Dist.CLIENT) @net.neoforged.bus.api.SubscribeEvent public static void onTick(Object event) { heard++; }
            }
        """.trimIndent())
        val direct = put(source, "src/main/java/example/Direct.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            @net.neoforged.fml.common.EventBusSubscriber
            public class Direct {
                @OnlyIn(Dist.CLIENT) @net.neoforged.bus.api.SubscribeEvent public static void onTick(Object event) { }
                static void fire() { onTick(null); }
            }
        """.trimIndent())
        put(source, "src/main/java/example/ServerCalls.java", """
            package example;
            public class ServerCalls {
                public static int server() { return Hooks.server(); }
                public static Object renderer() { return Hooks.renderer(null, 1); }
                public static boolean twilight() { return Hooks.twilight("x"); }
                public static void tick() { Hooks.tick(null); }
            }
        """.trimIndent())
        val subscribed = put(source, "src/main/java/example/Subscribed.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            @net.neoforged.fml.common.EventBusSubscriber
            public class Subscribed { @OnlyIn(Dist.CLIENT) public static net.minecraft.client.renderer.Renderer make() { return new net.minecraft.client.renderer.Renderer(1); } }
        """.trimIndent())
        put(source, "src/main/java/example/ClientSubscribed.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            @net.neoforged.fml.common.EventBusSubscriber(Dist.CLIENT)
            public class ClientSubscribed { @OnlyIn(Dist.CLIENT) public static net.minecraft.client.renderer.Renderer make() { return new net.minecraft.client.renderer.Renderer(2); } }
        """.trimIndent())
        val reflected = put(source, "src/main/java/example/Reflected.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class Reflected {
                @OnlyIn(Dist.CLIENT) static net.minecraft.client.renderer.Renderer make() { return new net.minecraft.client.renderer.Renderer(3); }
                static int count() { return Reflected.class.getDeclaredMethods().length; }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Named.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class Named {
                @OnlyIn(Dist.CLIENT) static net.minecraft.client.renderer.Renderer make() { return new net.minecraft.client.renderer.Renderer(4); }
                static String name() { return Named.class.getSimpleName(); }
            }
        """.trimIndent())
        val hidden = put(source, "src/main/java/example/Hidden.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class HiddenBase { static int value(int x) { return x; } }
            class Hidden extends HiddenBase { @OnlyIn(Dist.CLIENT) static int value(int x) { return -x; } }
        """.trimIndent())
        val before = hooks.readText()
        val refused = runPass(api, source)
        assertTrue(refused.errors.any { "Direct.java" in it && "also invoked directly" in it }, refused.errors.joinToString())
        assertTrue(refused.errors.any { "Subscribed.java" in it && "enumerated reflectively" in it && "ClientSubscribed" !in it }, refused.errors.joinToString())
        assertTrue(refused.errors.any { "Reflected.class.getDeclaredMethods()" in it }, refused.errors.joinToString())
        assertTrue(refused.errors.any { "hides an inherited method" in it }, refused.errors.joinToString())
        assertEquals(4, refused.errors.size, refused.errors.joinToString())
        assertEquals(before, hooks.readText())
        subscribed.writeText("package example; public class Subscribed {}")
        reflected.writeText("package example; class Reflected {}")
        hidden.writeText("package example; class Hidden {}")
        direct.writeText("package example; class Direct {}")
        val result = runPass(api, source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = hooks.readText()
        assertFalse(output.contains("@OnlyIn"), output)
        val type = com.github.javaparser.StaticJavaParser.parse(output).getClassByName("Hooks").orElseThrow()
        val holder = type.members.filterIsInstance<com.github.javaparser.ast.body.ClassOrInterfaceDeclaration>().single { it.nameAsString == "ModporterClientOnly" }
        assertTrue(holder.isPrivate && holder.isStatic && holder.isFinal, output)
        assertEquals(listOf("modporterClientRenderer", "modporterClientTwilight", "modporterClientTick"), holder.methods.map { it.nameAsString }, output)
        assertTrue(holder.methods.single { it.nameAsString == "modporterClientTick" }.toString().contains("// client tally"), output)
        assertEquals("return ModporterClientOnly.<T>modporterClientTwilight(marker);", type.getMethodsByName("twilight").single().body.orElseThrow().getStatement(1).toString())
        assertTrue(output.contains("throw new java.lang.NoSuchMethodError(\"Client-only method: example.Hooks.renderer(net.minecraft.client.renderer.Renderer, int)\")"), output)

        val classes = temp.resolve("statics-classes").createDirectories()
        val files = listOf(source.resolve("src/main/java"), api).flatMap { dir -> java.nio.file.Files.walk(dir).use { stream -> stream.filter { it.extension == "java" }.toList() } }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        // The 26.1.2 server ships no net.minecraft.client classes.
        val server = temp.resolve("statics-server").createDirectories()
        java.nio.file.Files.walk(classes).use { stream -> stream.filter { it.isRegularFile() }.toList() }.forEach { file ->
            val relative = classes.relativize(file).toString().replace('\\', '/')
            if (!relative.startsWith("net/minecraft/client/")) file.copyTo(server.resolve(relative).also { it.parent.createDirectories() })
        }
        val requested = java.util.Collections.synchronizedList(mutableListOf<String>())
        object : java.net.URLClassLoader(arrayOf(server.toUri().toURL()), ClassLoader.getPlatformClassLoader()) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> { requested += name; return super.loadClass(name, resolve) }
        }.use { loader ->
            val dist = loader.loadClass("net.neoforged.api.distmarker.Dist")
            loader.loadClass("net.neoforged.fml.loading.FMLLoader").getField("dist").set(null, dist.enumConstants.single { (it as Enum<*>).name == "DEDICATED_SERVER" })
            assertFailsWith<LinkageError> { Class.forName("example.Control", true, loader) }
            val calls = loader.loadClass("example.ServerCalls")
            assertEquals(3, calls.getMethod("server").invoke(null))
            // A stripped static method failed every direct server call, whatever its result type.
            for (name in listOf("renderer", "twilight", "tick")) {
                val failure = assertFailsWith<java.lang.reflect.InvocationTargetException> { calls.getMethod(name).invoke(null) }
                assertTrue(failure.cause is NoSuchMethodError && failure.cause?.message.orEmpty().startsWith("Client-only method: example.Hooks.$name("), failure.cause.toString())
            }
            // A stripped listener was never registered: invoking the registered 26.1.2 method on the server does nothing.
            val listeners = loader.loadClass("example.Listeners")
            listeners.getMethod("onTick", Any::class.java).invoke(null, null)
            assertEquals(0, listeners.getField("heard").getInt(null))
            assertFalse("example.Hooks\$ModporterClientOnly" in requested, requested.toString())
            // Reflection resolves every public signature of the class, which is why exposed classes fail closed.
            assertFailsWith<NoClassDefFoundError> { Class.forName("example.Hooks", false, loader).methods }
        }
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            val hooksClass = loader.loadClass("example.Hooks")
            val renderer = loader.loadClass("net.minecraft.client.renderer.Renderer")
            val made = hooksClass.getMethod("renderer", renderer, Int::class.javaPrimitiveType).invoke(null, null, 5)
            assertEquals(5, renderer.getField("id").getInt(made))
            hooksClass.getMethod("tick", renderer).invoke(null, made)
            assertEquals(true, hooksClass.getMethod("twilight", Comparable::class.java).invoke(null, "x"))
            assertEquals(6, hooksClass.getDeclaredField("clientCalls").also { it.isAccessible = true }.getInt(null))
        }
    }

    /**
     * Instance bodies move with an explicit receiver. On a server without client classes the owner verifies, a stripped
     * override reaches its inherited implementation, a method without one fails as on 1.21.1, and the client runs the
     * unchanged body with the same receiver state.
     */
    @Test fun `instance client-only bodies move to the client holder with an explicit receiver`() {
        val source = temp.resolve("receivers").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("receivers-api")
        clientApi(api)
        val golem = put(source, "src/main/java/example/Golem.java", """
            package example;
            import net.neoforged.api.distmarker.Dist;
            import net.neoforged.api.distmarker.OnlyIn;
            public class Golem extends net.minecraft.world.entity.ProbeEntity {
                int hits;
                static int sparks;
                @OnlyIn(Dist.CLIENT)
                @Override
                public void handleProbeEvent(byte id) {
                    if (id == 4) {
                        hits++;
                        this.hits += strength();
                        sparks += Worlds.isClient(new net.minecraft.client.multiplayer.ProbeLevel()) ? 1 : 0;
                        Runnable again = () -> hits++;
                        again.run();
                    } else {
                        super.handleProbeEvent(id);
                    }
                }
                @OnlyIn(Dist.CLIENT)
                public int glow() { return Golem.this.hits * 2; }
                @OnlyIn(Dist.CLIENT)
                public void flash() { hits = -1; }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Box.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            public class Box<T extends Comparable<T>> {
                T value;
                @OnlyIn(Dist.CLIENT) public <U> T peek(U ignored) { return value; }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Worlds.java", """
            package example;
            public class Worlds { static boolean isClient(net.minecraft.world.level.Level level) { return level != null; } }
        """.trimIndent())
        put(source, "src/main/java/example/GolemCalls.java", """
            package example;
            public class GolemCalls {
                public static int run(byte id) { Golem golem = new Golem(); golem.handleProbeEvent(id); return golem.events * 1000 + golem.hits; }
                public static int glow() { return new Golem().glow(); }
                public static void flash() { new Golem().flash(); }
            }
        """.trimIndent())
        val other = put(source, "src/main/java/example/Other.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            public class Other extends net.minecraft.world.entity.ProbeEntity {
                @OnlyIn(Dist.CLIENT) @Override public void handleProbeEvent(byte id) { events = super.strength(); }
            }
        """.trimIndent())
        val refused = runPass(api, source)
        assertTrue(refused.errors.single().contains("A super use other than the overridden method's call"), refused.errors.joinToString())
        other.writeText("package example; class Other {}")
        val result = runPass(api, source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = golem.readText().replace("\r\n", "\n")
        assertFalse(output.contains("@OnlyIn"), output)
        assertTrue(output.contains("super.handleProbeEvent(id);\n            return;") || output.contains("super.handleProbeEvent(id); return;"), output)
        assertTrue(output.contains("modporterSelf.modporterSuperHandleProbeEvent(id);"), output)
        assertTrue(output.contains("modporterSelf.hits += modporterSelf.strength();"), output)
        assertTrue(output.contains("() -> modporterSelf.hits++"), output)
        assertTrue(output.contains("return modporterSelf.hits * 2;"), output)
        assertTrue(output.contains("throw new java.lang.NoSuchMethodError(\"Client-only method: example.Golem.flash()\")"), output)
        val type = com.github.javaparser.StaticJavaParser.parse(output).getClassByName("Golem").orElseThrow()
        assertEquals("private void modporterSuperHandleProbeEvent(byte id) {\n    super.handleProbeEvent(id);\n}",
            type.getMethodsByName("modporterSuperHandleProbeEvent").single().toString().replace("\r\n", "\n"))
        val box = com.github.javaparser.StaticJavaParser.parse(source.resolve("src/main/java/example/Box.java").readText()).getClassByName("Box").orElseThrow()
        val peek = box.members.filterIsInstance<com.github.javaparser.ast.body.ClassOrInterfaceDeclaration>().single().methods.single()
        assertEquals("T extends Comparable<T>, U", peek.typeParameters.joinToString(), peek.toString())
        assertEquals(listOf("Box<T> modporterSelf", "U ignored"), peek.parameters.map { it.toString() }, peek.toString())

        val classes = temp.resolve("receivers-classes").createDirectories()
        val files = listOf(source.resolve("src/main/java"), api).flatMap { dir -> java.nio.file.Files.walk(dir).use { stream -> stream.filter { it.extension == "java" }.toList() } }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        val server = temp.resolve("receivers-server").createDirectories()
        java.nio.file.Files.walk(classes).use { stream -> stream.filter { it.isRegularFile() }.toList() }.forEach { file ->
            val relative = classes.relativize(file).toString().replace('\\', '/')
            if (!relative.startsWith("net/minecraft/client/")) file.copyTo(server.resolve(relative).also { it.parent.createDirectories() })
        }
        val requested = java.util.Collections.synchronizedList(mutableListOf<String>())
        object : java.net.URLClassLoader(arrayOf(server.toUri().toURL()), ClassLoader.getPlatformClassLoader()) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> { requested += name; return super.loadClass(name, resolve) }
        }.use { loader ->
            val dist = loader.loadClass("net.neoforged.api.distmarker.Dist")
            loader.loadClass("net.neoforged.fml.loading.FMLLoader").getField("dist").set(null, dist.enumConstants.single { (it as Enum<*>).name == "DEDICATED_SERVER" })
            val calls = loader.loadClass("example.GolemCalls")
            // The stripped override ran the inherited implementation on a 1.21.1 server.
            assertEquals(100_000, calls.getMethod("run", Byte::class.javaPrimitiveType).invoke(null, 4.toByte()))
            for (name in listOf("glow", "flash")) {
                val failure = assertFailsWith<java.lang.reflect.InvocationTargetException> { calls.getMethod(name).invoke(null) }
                assertTrue(failure.cause is NoSuchMethodError, failure.cause.toString())
            }
            assertFalse("example.Golem\$ModporterClientOnly" in requested, requested.toString())
        }
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            val calls = loader.loadClass("example.GolemCalls")
            assertEquals(3, calls.getMethod("run", Byte::class.javaPrimitiveType).invoke(null, 4.toByte()))
            assertEquals(100_000, calls.getMethod("run", Byte::class.javaPrimitiveType).invoke(null, 5.toByte()))
            assertEquals(0, calls.getMethod("glow").invoke(null))
            assertEquals(1, loader.loadClass("example.Golem").getDeclaredField("sparks").also { it.isAccessible = true }.getInt(null))
        }
    }

    @Test fun `direct block tooltip calls fail closed because 26_1_2 removed Block appendHoverText`() {
        val source = temp.resolve("tooltips").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("tooltips-api")
        clientApi(api)
        mapOf(
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/TooltipFlag.java" to "package net.minecraft.world.item; public interface TooltipFlag {}",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public class Component {}",
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item { public static class TooltipContext {}
                    public void appendHoverText(ItemStack stack, TooltipContext context, java.util.List<net.minecraft.network.chat.Component> lines, TooltipFlag flag) {}
                }
            """.trimIndent(),
            "net/minecraft/world/level/block/Block.java" to """
                package net.minecraft.world.level.block;
                public class Block {
                    public void appendHoverText(net.minecraft.world.item.ItemStack stack, net.minecraft.world.item.Item.TooltipContext context,
                        java.util.List<net.minecraft.network.chat.Component> lines, net.minecraft.world.item.TooltipFlag flag) {}
                }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        put(source, "src/main/java/example/Knight.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            import net.minecraft.world.item.*;
            import net.minecraft.network.chat.Component;
            public class Knight extends net.minecraft.world.level.block.Block {
                @Override @OnlyIn(Dist.CLIENT)
                public void appendHoverText(ItemStack stack, Item.TooltipContext context, java.util.List<Component> lines, TooltipFlag flag) { lines.add(new Component()); }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Fur.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.network.chat.Component;
            public class Fur extends net.minecraft.world.level.block.Block {
                public void appendHoverText(ItemStack stack, Item.TooltipContext context, java.util.List<Component> lines, TooltipFlag flag) { lines.add(new Component()); }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Lookup.java", """
            package example;
            import net.minecraft.world.item.*;
            class Lookup { static void describe(net.minecraft.world.level.block.Block block) { block.appendHoverText(new ItemStack(), null, new java.util.ArrayList<>(), null); } }
        """.trimIndent())
        val result = runPass(api, source)
        // The overrides have a generated transport (Neo2612BlockTooltipsTest); a direct call has no 26.1.2 Block method to reach.
        assertTrue(result.errors.none { "Knight.java" in it || "Fur.java" in it }, result.errors.joinToString())
        assertTrue(result.errors.any { "Lookup.java" in it && "Block tooltip call has no 26.1.2 target" in it }, result.errors.joinToString())
        assertFalse(result.errors.any { "OnlyIn instance method" in it }, result.errors.joinToString())
    }

    @Test fun `OnlyIn interface client parameters erase consistently across interface and annotated or unannotated overrides`() {
        fun setupCase(name: String, extraFile: Pair<String, String>? = null, callerAnnotated: Boolean = true): Pair<Path, Path> {
            val source = temp.resolve(name).createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            val api = temp.resolve("$name-api")
            clientApi(api)
            put(api, "net/minecraft/client/player/LocalPlayer.java", """
                package net.minecraft.client.player;
                public class LocalPlayer { public int level() { return 42; } }
            """.trimIndent())
            put(source, "src/main/java/example/IHandler.java", """
                package example;
                import net.minecraft.client.player.LocalPlayer;
                import net.neoforged.api.distmarker.*;
                public interface IHandler {
                    @OnlyIn(Dist.CLIENT)
                    int compute(LocalPlayer player, int base);
                    @OnlyIn(Dist.CLIENT)
                    default int onTick(LocalPlayer player, int current) { return current + player.level(); }
                    default boolean isShared() { return true; }
                }
            """.trimIndent())
            put(source, "src/main/java/example/AnnotatedImpl.java", """
                package example;
                import net.minecraft.client.player.LocalPlayer;
                import net.neoforged.api.distmarker.*;
                public class AnnotatedImpl implements IHandler {
                    @Override @OnlyIn(Dist.CLIENT)
                    public int compute(LocalPlayer player, int base) { return base + player.level(); }
                }
            """.trimIndent())
            // Overrides default method onTick WITHOUT @OnlyIn annotation!
            put(source, "src/main/java/example/UnannotatedOverrideImpl.java", """
                package example;
                import net.minecraft.client.player.LocalPlayer;
                import net.neoforged.api.distmarker.*;
                public class UnannotatedOverrideImpl implements IHandler {
                    private int factor() { return 2; }
                    @Override @OnlyIn(Dist.CLIENT)
                    public int compute(LocalPlayer player, int base) { return base * factor(); }
                    @Override
                    public int onTick(LocalPlayer player, int current) { return current + player.level() * factor(); }
                }
            """.trimIndent())
            put(source, "src/main/java/example/ClientCaller.java", """
                package example;
                import net.minecraft.client.player.LocalPlayer;
                import net.neoforged.api.distmarker.*;
                ${if (callerAnnotated) "@OnlyIn(Dist.CLIENT)" else ""}
                public class ClientCaller {
                    public static int run(IHandler handler, LocalPlayer player) {
                        return handler.compute(player, 10) + handler.onTick(player, 5);
                    }
                }
            """.trimIndent())
            extraFile?.let { put(source, it.first, it.second) }
            return api to source
        }

        val (okApi, okSource) = setupCase("iface-ok")
        val ok = runPass(okApi, okSource)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString("\n"))
        val ifaceText = okSource.resolve("src/main/java/example/IHandler.java").readText()
        assertFalse(ifaceText.contains("@OnlyIn"), ifaceText)
        assertTrue(ifaceText.contains("int compute(java.lang.Object player, int base);"), ifaceText)
        assertTrue(ifaceText.contains("int onTick(java.lang.Object player, int current)"), ifaceText)
        val unannotatedText = okSource.resolve("src/main/java/example/UnannotatedOverrideImpl.java").readText()
        assertTrue(unannotatedText.contains("public int onTick(java.lang.Object player, int current)"), unannotatedText)
        assertTrue(unannotatedText.contains("ModporterClientOnly"), unannotatedText)
        // Compile all migrated sources with real javac against 26.1.2 stubs and execute on CLIENT + DEDICATED_SERVER dists!
        val classes = temp.resolve("iface-ok-classes").createDirectories()
        val files = listOf(okApi, okSource.resolve("src/main/java")).flatMap { dir ->
            java.nio.file.Files.walk(dir).use { s -> s.filter { it.isRegularFile() && it.extension == "java" }.map { it.toFile() }.toList() }
        }
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        val diag = javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>()
        compiler.getStandardFileManager(diag, null, null).use { fm ->
            assertTrue(compiler.getTask(null, fm, diag, listOf("-d", classes.toString()), null, fm.getJavaFileObjectsFromFiles(files)).call(),
                diag.diagnostics.joinToString("\n"))
        }
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            val fml = loader.loadClass("net.neoforged.fml.loading.FMLLoader")
            val dist = loader.loadClass("net.neoforged.api.distmarker.Dist")
            val client = dist.enumConstants.first { it.toString() == "CLIENT" }
            val server = dist.enumConstants.first { it.toString() == "DEDICATED_SERVER" }
            fml.getField("dist").set(null, client)
            val player = loader.loadClass("net.minecraft.client.player.LocalPlayer").getDeclaredConstructor().newInstance()
            val impl = loader.loadClass("example.UnannotatedOverrideImpl").getDeclaredConstructor().newInstance()
            val caller = loader.loadClass("example.ClientCaller")
            val sum = caller.getMethod("run", loader.loadClass("example.IHandler"), player.javaClass).invoke(null, impl, player) as Int
            assertEquals((10 * 2) + (5 + 42 * 2), sum)
            fml.getField("dist").set(null, server)
            val err = assertFailsWith<java.lang.reflect.InvocationTargetException> {
                loader.loadClass("example.IHandler").getMethod("onTick", Any::class.java, Int::class.javaPrimitiveType).invoke(impl, Any(), 1)
            }
            assertTrue(err.targetException is NoSuchMethodError, err.targetException.toString())
        }

        // Negative 1: non-client caller fails closed.
        val (badCallerApi, badCallerSrc) = setupCase("iface-bad-caller", callerAnnotated = false)
        assertTrue(runPass(badCallerApi, badCallerSrc).errors.isNotEmpty(), "Expected server caller of client interface to fail closed")

        // Negative 2: anonymous implementation fails closed.
        val (anonApi, anonSrc) = setupCase("iface-anon", extraFile = "src/main/java/example/Anon.java" to """
            package example;
            import net.minecraft.client.player.LocalPlayer;
            public class Anon {
                IHandler make() {
                    return new IHandler() {
                        @Override public int compute(LocalPlayer player, int base) { return base; }
                    };
                }
            }
        """.trimIndent())
        assertTrue(runPass(anonApi, anonSrc).errors.isNotEmpty(), "Expected anonymous implementation of client interface to fail closed")
    }

    @Test fun `non-event-bus one-arg register call does not expose OnlyIn method reflectively`() {
        val source = temp.resolve("non-bus-register").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("non-bus-api")
        clientApi(api)
        put(source, "src/main/java/example/CommandReg.java", """
            package example;
            public class CommandReg {
                public void register(Object node) {}
                public static void init(CommandReg dispatcher) {
                    dispatcher.register("literal");
                }
            }
        """.trimIndent())
        put(source, "src/main/java/example/ClientHolder.java", """
            package example;
            import net.minecraft.client.renderer.Renderer;
            import net.neoforged.api.distmarker.*;
            public class ClientHolder {
                public String id() { return ClientHolder.class.getName(); }
                @OnlyIn(Dist.CLIENT)
                private void play(Renderer r) {}
            }
        """.trimIndent())
        val result = runPass(api, source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
    }

    @Test fun `clientInterfaceContract applies target type renames to erased parameter locals and casts`() {
        val source = temp.resolve("iface-rename").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("iface-rename-api")
        clientApi(api)
        put(api, "net/minecraft/client/gui/GuiGraphics.java", "package net.minecraft.client.gui; public class GuiGraphics {}")
        put(api, "net/minecraft/client/gui/GuiGraphicsExtractor.java", "package net.minecraft.client.gui; public class GuiGraphicsExtractor {}")
        put(source, "src/main/java/example/IDrawable.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.neoforged.api.distmarker.*;
            public interface IDrawable {
                @OnlyIn(Dist.CLIENT)
                default boolean renderIcon(GuiGraphics graphics, int x, int y) { return false; }
            }
        """.trimIndent())
        put(source, "src/main/java/example/ClockDrawable.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            public class ClockDrawable implements IDrawable {
                @Override
                public boolean renderIcon(GuiGraphics graphics, int x, int y) { return graphics != null; }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Drawer.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.neoforged.api.distmarker.*;
            @OnlyIn(Dist.CLIENT)
            public class Drawer {
                public static boolean draw(IDrawable d, GuiGraphics g) { return d.renderIcon(g, 0, 0); }
            }
        """.trimIndent())

        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val parser = com.github.javaparser.JavaParser(config)
        val unitMap = listOf("IDrawable.java", "ClockDrawable.java", "Drawer.java").associateWith { name ->
            parser.parse(source.resolve("src/main/java/example/$name")).result.orElseThrow()
        }
        val renames = mapOf("net.minecraft.client.gui.GuiGraphics" to "net.minecraft.client.gui.GuiGraphicsExtractor")
        val reflection = com.modporter.rules.neoforge1211to2612.Neo2612ClientBoundaries.ReflectionSites(unitMap.values)
        val posActions = unitMap.values.flatMap { unit ->
            com.modporter.rules.neoforge1211to2612.Neo2612ClientBoundaries.plan(
                unit, setOf("net.minecraft.client.gui.GuiGraphics"), unitMap.values, source, reflection, typeRenames = renames
            )
        }
        posActions.forEach { it() }
        val ifaceOut = unitMap.getValue("IDrawable.java").toString()
        val implOut = unitMap.getValue("ClockDrawable.java").toString()
        assertTrue(ifaceOut.contains("net.minecraft.client.gui.GuiGraphicsExtractor graphics = (net.minecraft.client.gui.GuiGraphicsExtractor) modporterArgument0;"), ifaceOut)
        assertTrue(implOut.contains("net.minecraft.client.gui.GuiGraphicsExtractor graphics = (net.minecraft.client.gui.GuiGraphicsExtractor) modporterArgument0;"), implOut)
        assertFalse(ifaceOut.contains("GuiGraphics graphics"), ifaceOut)
        assertFalse(implOut.contains("GuiGraphics graphics"), implOut)

        // Negative: unrenamed client-only parameter type stays verbatim (not dropped or altered).
        val unrenamedUnits = listOf("IDrawable.java", "ClockDrawable.java", "Drawer.java").associateWith { name ->
            parser.parse(source.resolve("src/main/java/example/$name")).result.orElseThrow()
        }
        val refl2 = com.modporter.rules.neoforge1211to2612.Neo2612ClientBoundaries.ReflectionSites(unrenamedUnits.values)
        val negActions = unrenamedUnits.values.flatMap { unit ->
            com.modporter.rules.neoforge1211to2612.Neo2612ClientBoundaries.plan(
                unit, emptySet(), unrenamedUnits.values, source, refl2, typeRenames = emptyMap()
            )
        }
        negActions.forEach { it() }
        val unrenamedOut = unrenamedUnits.getValue("ClockDrawable.java").toString()
        assertTrue(unrenamedOut.contains("net.minecraft.client.gui.GuiGraphics graphics = (net.minecraft.client.gui.GuiGraphics) modporterArgument0;"), unrenamedOut)
    }
}
