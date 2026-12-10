// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import com.modporter.rules.neoforge1211to2612.Neo2612ServerApis
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import java.util.IdentityHashMap
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

class Neo2612MoonPhasesTest {
    @TempDir lateinit var temp: Path
    private val pkg = "com.modporter.generated.example.v2612.server"
    private fun put(root: Path, path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun fixture(name: String, source: String = MoonPhaseExecution.queries("probe", "Use"), extra: Map<String, String> = emptyMap()):
        Triple<Path, List<CompilationUnit>, CombinedTypeSolver> {
        val root = temp.resolve(name).createDirectories(); val sdk = root.resolve("sdk")
        put(root, "gradle.properties", "mod_id=example\n")
        mapOf(
            "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; public interface LevelReader { net.minecraft.world.level.dimension.DimensionType dimensionType(); }",
            "net/minecraft/world/level/LevelTimeAccess.java" to """
                package net.minecraft.world.level;
                public interface LevelTimeAccess extends LevelReader {
                    long dayTime();
                    default int getMoonPhase() { return dimensionType().moonPhase(dayTime()); }
                }
            """,
            "net/minecraft/world/level/LevelAccessor.java" to """
                package net.minecraft.world.level;
                public interface LevelAccessor extends LevelTimeAccess {
                    net.minecraft.world.level.storage.LevelData getLevelData();
                    default long dayTime() { return getLevelData().getDayTime(); }
                }
            """,
            "net/minecraft/world/level/storage/LevelData.java" to "package net.minecraft.world.level.storage; public interface LevelData { long getDayTime(); }",
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public abstract class Level implements LevelAccessor {
                    public net.minecraft.world.level.dimension.DimensionType dimensionType() { return null; }
                    public net.minecraft.world.level.storage.LevelData getLevelData() { return null; }
                }
            """,
            "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}",
            "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel extends net.minecraft.world.level.Level {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/client/renderer/item/ItemPropertyFunction.java" to """
                package net.minecraft.client.renderer.item;
                public interface ItemPropertyFunction {
                    float call(net.minecraft.world.item.ItemStack stack, net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.LivingEntity entity, int seed);
                }
            """,
            "net/minecraft/client/renderer/item/ClampedItemPropertyFunction.java" to """
                package net.minecraft.client.renderer.item;
                public interface ClampedItemPropertyFunction extends ItemPropertyFunction {
                    default float call(net.minecraft.world.item.ItemStack stack, net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.LivingEntity entity, int seed) { return unclampedCall(stack,level,entity,seed); }
                    float unclampedCall(net.minecraft.world.item.ItemStack stack, net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.LivingEntity entity, int seed);
                }
            """,
            "net/minecraft/client/renderer/item/ItemProperties.java" to """
                package net.minecraft.client.renderer.item;
                public final class ItemProperties {
                    public static void register(net.minecraft.world.item.Item item, net.minecraft.resources.ResourceLocation id, ItemPropertyFunction value) {}
                    private static void register(net.minecraft.world.item.Item item, net.minecraft.resources.ResourceLocation id, ClampedItemPropertyFunction value) {}
                }
            """,
            "net/minecraft/world/level/dimension/DimensionType.java" to "package net.minecraft.world.level.dimension; public final class DimensionType { public int moonPhase(long time) { return (int)(time / 24000L % 8L + 8L) % 8; } }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At at(); boolean cancellable() default false; }"
        ).forEach { (path, text) -> put(sdk, path, text) }
        val sources = mapOf("probe/Use.java" to source) + extra
        val sourceRoot = root.resolve("src/main/java")
        sources.forEach { (path, text) -> put(sourceRoot, path, text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(sdk, config)); solver.add(JavaParserTypeSolver(sourceRoot, config)); solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        return Triple(root, sources.values.map { LexicalPreservingPrinter.setup(parser.parse(it.trimIndent()).result.orElseThrow()) }, solver)
    }

    @Test fun `property registration overloads prove the inferred level parameter from both functional descriptors`() {
        val (root, units, solver) = fixture("property-lambda", """
            package probe;
            class Use {
                void register(net.minecraft.world.item.Item item, net.minecraft.resources.ResourceLocation id) {
                    net.minecraft.client.renderer.item.ItemProperties.register(item, id, (stack, level, entity, seed) -> {
                        if (level == null) return 0.0F;
                        return (float) level.getMoonPhase();
                    });
                }
            }
        """.trimIndent())
        val unit = units.single()
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getMoonPhase" }
        val receiver = call.scope.orElseThrow()
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        planner(units).plan(root, unit, solver, actions)
        assertEquals(1, actions.size)
        actions.forEach { it.second() }
        assertSame(receiver, call.arguments.single())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val printed = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), parser).first
        Neo2612PrintedSource.verify(unit, printed, parser)
        assertContains(printed, "$pkg.LegacyServerApis.getMoonPhase(level)")
        assertContains(printed, "if (level == null) return 0.0F;")
    }

    private fun planner(units: List<CompilationUnit>) = Neo2612ServerApis(units, { pkg }, { name, _ ->
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")).bufferedReader().use { it.readText() }
    })

    @Test fun `native server and client moon queries keep receiver nodes signed boundaries fixed time and evaluation`() {
        val (root, units, solver) = fixture("native")
        val nativeCalls = units.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { it.nameAsString == "getMoonPhase" && it.scope.orElseThrow().toString() != "widget" }
        val receivers = IdentityHashMap<MethodCallExpr, com.github.javaparser.ast.expr.Expression>()
        nativeCalls.forEach { receivers[it] = it.scope.orElseThrow() }
        val rule = planner(units); val actions = mutableListOf<Pair<Node, () -> Unit>>()
        units.forEach { rule.plan(root, it, solver, actions) }
        assertEquals(2, actions.size)
        actions.forEach { it.second() }
        nativeCalls.forEach { assertSame(receivers[it], it.getArgument(0)); assertEquals("$pkg.LegacyServerApis", it.scope.orElseThrow().toString()) }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val printed = Neo2612PrintedSource.restoreLostComments(units.single(), LexicalPreservingPrinter.print(units.single()), parser).first
        Neo2612PrintedSource.verify(units.single(), printed, parser)
        assertContains(printed, "widget.getMoonPhase()")
        val api = rule.generated(root).values.single { "public final class LegacyServerApis" in it }
        assertFalse(Regex("@[A-Z_]+@").containsMatchIn(api), api)
        assertFalse("import net.minecraft.client" in api)
        MoonPhaseExecution.verify(temp.resolve("native-execution"), MoonPhaseExecution.queries("probe", "Use"), printed, "probe.Use", api)
    }

    @Test fun `overrides references nonlevel receivers and unproved moon hooks refuse without editing source`() {
        val mutations = listOf(
            Triple("override", MoonPhaseExecution.queries("probe", "Use"), mapOf("probe/Custom.java" to "package probe; class Custom extends net.minecraft.world.level.Level { @Override public int getMoonPhase() { return 4; } }")),
            Triple("day-override", MoonPhaseExecution.queries("probe", "Use"), mapOf("probe/Custom.java" to "package probe; class Custom extends net.minecraft.world.level.Level { @Override public long dayTime() { return 9; } }")),
            Triple("reference", "package probe; class Use { java.util.function.IntSupplier phase(net.minecraft.world.level.Level level) { return level::getMoonPhase; } }", emptyMap()),
            Triple("reader", "package probe; class Use { int phase(net.minecraft.world.level.LevelTimeAccess level) { return level.getMoonPhase(); } }", emptyMap()),
            Triple("hook", MoonPhaseExecution.queries("probe", "Use"), mapOf("probe/MoonHook.java" to """
                package probe;
                @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.level.dimension.DimensionType.class)
                class MoonHook {
                    @org.spongepowered.asm.mixin.injection.Inject(method="moonPhase(J)I", at=@org.spongepowered.asm.mixin.injection.At("HEAD"))
                    void changed(long time) {}
                }
            """))
        )
        for ((name, source, extra) in mutations) {
            val (root, units, solver) = fixture(name, source, extra)
            val before = units.map(LexicalPreservingPrinter::print)
            assertFailsWith<IllegalArgumentException>(name) {
                val rule = planner(units); val actions = mutableListOf<Pair<Node, () -> Unit>>()
                units.forEach { rule.plan(root, it, solver, actions) }
            }
            assertEquals(before, units.map(LexicalPreservingPrinter::print), name)
        }
    }
}

/** Compile the emitted moon method itself; the existing day-time provider and clock configuration are boundary stubs.
 * This checks arithmetic/dispatch/evaluation, not native Mixin weaving or the already separate day-time runtime gate. */
internal object MoonPhaseExecution {
    private const val PKG = "com.modporter.generated.example.v2612.server"
    fun queries(pkg: String, name: String) = """
        package $pkg;
        public final class $name {
            public static int receiverReads;
            private static net.minecraft.world.level.Level receiver(net.minecraft.world.level.Level level) { receiverReads++; return level; }
            public static int phase(net.minecraft.world.level.Level level) { return receiver(level).getMoonPhase(); }
            public static int client(net.minecraft.client.multiplayer.ClientLevel level) { return level.getMoonPhase(); }
            public static int other(Widget widget) { return widget.getMoonPhase(); }
            public static class Widget { public int getMoonPhase() { return 7; } }
        }
    """.trimIndent()

    fun verify(root: Path, original: String, printed: String, queryClass: String, apis: String, clocks: String? = null) {
        val custom = clocks != null
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val moon = parser.parse(apis).result.orElseThrow().findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).single { it.nameAsString == "getMoonPhase" }.toString()
        val multiplier = clocks?.let { parser.parse(it).result.orElseThrow().findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).single { it.nameAsString == "multiplier" }.toString() }
        val target = sdk(true, custom).toMutableMap()
        target["${PKG.replace('.', '/')}/LegacyServerApis.java"] = """
            package $PKG;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.dimension.DimensionType;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.core.Holder;
            public final class LegacyServerApis {
                public static long getDayTime(Level level) { return level.readTime(); }
                $moon
            }
        """
        if (multiplier != null) target["${PKG.replace('.', '/')}/LegacyClocks.java"] = "package $PKG; public final class LegacyClocks { $multiplier }"
        val relative = queryClass.replace('.', '/') + ".java"
        val driver = driver(queryClass, custom)
        val oldOutput = execute(root.resolve("old"), sdk(false, custom) + (relative to original) + ("probe/Driver.java" to driver))
        val targetOutput = execute(root.resolve("target"), target + (relative to printed) + ("probe/Driver.java" to driver))
        assertEquals(oldOutput, targetOutput)
        assertContains(targetOutput, "boundaries=ok;nulls=ok")
        val guard = """
            package probe;
            public final class Guard {
                public static String run() {
                    try { $PKG.LegacyServerApis.getMoonPhase(new net.minecraft.server.level.ServerLevel(null, 0) {}); }
                    catch (IllegalStateException expected) { return expected.getMessage().split(":")[0]; }
                    return "accepted";
                }
            }
        """
        assertEquals("Untransported runtime Level moon-phase override", execute(root.resolve("guard"), target + ("probe/Guard.java" to guard), "probe.Guard"))
    }

    private fun sdk(target: Boolean, custom: Boolean): Map<String, String> = buildMap {
        put("probe/Trace.java", "package probe; public final class Trace { public static String events = \"\"; }")
        put("example/world/SkyTime.java", "package example.world; public final class SkyTime { public static int value = 1; public static int getTicksPerDayMultiplier() { return value; } }")
        put("net/minecraft/world/clock/WorldClock.java", "package net.minecraft.world.clock; public final class WorldClock {}")
        put("net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public final class ResourceKey<T> { private final String id; public ResourceKey(String id) { this.id=id; } public String identifier() { return id; } }")
        put("net/minecraft/core/Holder.java", "package net.minecraft.core; public interface Holder<T> { java.util.Optional<net.minecraft.resources.ResourceKey<T>> unwrapKey(); }")
        put("net/minecraft/world/level/dimension/DimensionType.java", """
            package net.minecraft.world.level.dimension;
            public final class DimensionType {
                private final String clock;
                public final boolean fixedTime;
                public DimensionType(String clock, boolean fixedTime) { this.clock=clock; this.fixedTime=fixedTime; }
                public java.util.Optional<net.minecraft.core.Holder<net.minecraft.world.clock.WorldClock>> defaultClock() {
                    return clock == null ? java.util.Optional.empty() : java.util.Optional.of(() -> java.util.Optional.of(new net.minecraft.resources.ResourceKey<>(clock)));
                }
                ${if (!target) "public int moonPhase(long time) { int multiplier = ${if (custom) "\"example:modporter_legacy/sky\".equals(clock) ? example.world.SkyTime.getTicksPerDayMultiplier() : 1" else "1"}; return (int)(time / (long)(24000 * multiplier) % 8L + 8L) % 8; }" else ""}
            }
        """)
        if (!target) put("net/minecraft/world/level/LevelTimeAccess.java", "package net.minecraft.world.level; public interface LevelTimeAccess { net.minecraft.world.level.dimension.DimensionType dimensionType(); long dayTime(); default int getMoonPhase() { return dimensionType().moonPhase(dayTime()); } }")
        put("net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level;
            public abstract class Level ${if (!target) "implements LevelTimeAccess" else ""} {
                private final net.minecraft.world.level.dimension.DimensionType type;
                private final long time;
                protected Level(net.minecraft.world.level.dimension.DimensionType type,long time) { this.type=type;this.time=time; }
                public net.minecraft.world.level.dimension.DimensionType dimensionType() { probe.Trace.events += "D"; return type; }
                public long readTime() { probe.Trace.events += "T"; return time; }
                ${if (!target) "public long dayTime() { return readTime(); }" else ""}
            }
        """)
        for (side in listOf("server/level/ServerLevel", "client/multiplayer/ClientLevel")) {
            val name=side.substringAfterLast('/'); val pkg="net.minecraft."+side.substringBeforeLast('/').replace('/', '.')
            put("net/minecraft/$side.java", "package $pkg; public class $name extends net.minecraft.world.level.Level { public $name(net.minecraft.world.level.dimension.DimensionType type,long time) { super(type,time); } }")
        }
    }

    private fun driver(query: String, custom: Boolean) = """
        package probe;
        public final class Driver {
            public static String run() {
                long[] times = {Long.MIN_VALUE,-192001,-192000,-72001,-72000,-24001,-24000,-23999,-1,0,23999,24000,71999,72000,191999,192000,Long.MAX_VALUE};
                StringBuilder result=new StringBuilder();
                for (int multiplier : new int[]{1,3}) for (boolean fixed : new boolean[]{false,true}) for (boolean client : new boolean[]{false,true}) for (long time : times) {
                    example.world.SkyTime.value=multiplier;
                    net.minecraft.world.level.dimension.DimensionType type=new net.minecraft.world.level.dimension.DimensionType(${if (custom) "\"example:modporter_legacy/sky\"" else "null"},fixed);
                    net.minecraft.world.level.Level level=client ? new net.minecraft.client.multiplayer.ClientLevel(type,time) : new net.minecraft.server.level.ServerLevel(type,time);
                    Trace.events=""; $query.receiverReads=0;
                    int phase=$query.phase(level);
                    if (!Trace.events.equals("DT") || $query.receiverReads!=1) throw new AssertionError("evaluation:"+Trace.events);
                    if (time==-1 && phase!=0) throw new AssertionError("negative truncation");
                    if (time==24000 && phase!=${if (custom) "(multiplier==3?0:1)" else "1"}) throw new AssertionError("period");
                    result.append(phase).append(',');
                }
                Trace.events="";
                try { $query.phase(new net.minecraft.server.level.ServerLevel(null,9)); throw new AssertionError("missing null type failure"); }
                catch (NullPointerException expected) { if (!Trace.events.equals("DT")) throw new AssertionError("null type order:"+Trace.events); }
                Trace.events=""; $query.receiverReads=0;
                try { $query.phase(null); throw new AssertionError("missing null receiver failure"); }
                catch (NullPointerException expected) { if (!Trace.events.isEmpty() || $query.receiverReads!=1) throw new AssertionError("null receiver order"); }
                return result+"boundaries=ok;nulls=ok";
            }
        }
    """.trimIndent()

    private fun execute(root: Path, sources: Map<String, String>, entry: String = "probe.Driver"): String {
        val classes = root.resolve("classes").createDirectories()
        val files=sources.map { (name,text) -> root.resolve(name).also { it.parent.createDirectories();it.writeText(text.trimIndent()) } }
        val output=ByteArrayOutputStream()
        assertEquals(0,requireNotNull(ToolProvider.getSystemJavaCompiler()).run(null,output,output,
            *(listOf("-proc:none","-encoding","UTF-8","-d",classes.toString())+files.map(Path::toString)).toTypedArray()),output.toString("UTF-8"))
        return URLClassLoader(arrayOf(classes.toUri().toURL()),null).use { it.loadClass(entry).getMethod("run").invoke(null).toString() }
    }
}
