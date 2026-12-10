// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612ToolDropQueries
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

class Neo2612ToolDropQueriesTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, text: String) = root.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    private data class Fixture(val root: Path, val units: List<CompilationUnit>, val solver: CombinedTypeSolver)

    private fun fixture(
        name: String, source: String = QUERY, sourceExtra: Map<String, String> = emptyMap(), apiExtra: Map<String, String> = emptyMap()
    ): Fixture {
        val root = temp.resolve(name).createDirectories()
        val api = root.resolve("api")
        val sourceRoot = root.resolve("src/main/java")
        put(root, "gradle.properties", "mod_id=example\n")
        (mapOf(
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public final class TagKey<T> {}",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/item/component/Tool.java" to """
                package net.minecraft.world.item.component;
                public class Tool {
                    public boolean isCorrectForDrops(net.minecraft.world.level.block.state.BlockState state) { return false; }
                }
            """,
            "net/minecraft/world/item/Tier.java" to """
                package net.minecraft.world.item;
                public interface Tier {
                    default net.minecraft.world.item.component.Tool createToolProperties(
                        net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> tag) { return null; }
                }
            """
        ) + apiExtra).forEach { (path, text) -> put(api, path, text) }
        (mapOf("probe/Use.java" to source) + sourceExtra).forEach { (path, text) -> put(sourceRoot, path, text) }
        val solver = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(sourceRoot), JavaParserTypeSolver(api))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver)))
        val units = Files.walk(sourceRoot).use { paths -> paths.filter { it.toString().endsWith(".java") }.map { path ->
            val result = parser.parse(path)
            assertTrue(result.isSuccessful, result.problems.joinToString("\n"))
            result.result.orElseThrow().also(LexicalPreservingPrinter::setup)
        }.toList() }
        return Fixture(root, units, solver)
    }

    @Test fun `closed query becomes two stage helper and replay is empty`() {
        val f = fixture("closed")
        val migration = Neo2612ToolDropQueries(f.root, f.units, f.solver)
        val unit = f.units.single()
        migration.plan(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed,
            "com.modporter.generated.example.v2612.tooldrops.LegacyToolDropQueries.create(receiver(), mining(state)).isCorrectForDrops(outerState())")
        val generated = migration.generated()
        assertEquals(1, generated.size)
        val helper = generated.values.single()
        assertTrue(helper.startsWith("// SPDX-License-Identifier: Apache-2.0"))
        assertTrue(JavaParser().parse(helper).isSuccessful)
        assertContains(migration.notes().single().text, "present and bound")
        val replay = Neo2612ToolDropQueries(f.root, f.units, f.solver)
        assertTrue(replay.plan(unit).isEmpty())
        assertTrue(replay.generated().isEmpty())
    }

    @Test fun `escapes references overrides shadowing and helper collisions refuse before edits`() {
        val sourceOverride = QUERY + "\n" + """
            class CustomTier implements net.minecraft.world.item.Tier {
                @Override public net.minecraft.world.item.component.Tool createToolProperties(
                    net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> tag) { return null; }
            }
        """.trimIndent()
        val cases: List<Triple<String, String, Map<String, String>>> = listOf(
            Triple("escape", QUERY.replace("return receiver().createToolProperties(mining(state)).isCorrectForDrops(outerState());",
                "net.minecraft.world.item.component.Tool tool = receiver().createToolProperties(mining(state)); return tool.isCorrectForDrops(outerState());"), emptyMap()),
            Triple("wrong-consumer", QUERY.replace(".isCorrectForDrops(outerState())", ".hashCode() > 0"), emptyMap()),
            Triple("reference", QUERY + "\nclass Ref { java.util.function.BiFunction<net.minecraft.world.item.Tier, net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block>, net.minecraft.world.item.component.Tool> ref = net.minecraft.world.item.Tier::createToolProperties; }", emptyMap()),
            Triple("unresolved-reference", QUERY + "\nclass BrokenRef { void bind(net.minecraft.world.item.Tier tier) { Object ref = tier::createToolProperties; } }", emptyMap()),
            Triple("source-override", sourceOverride, emptyMap()),
            Triple("com-shadow", QUERY.replace("public static boolean query(BlockState state)", "public static boolean query(BlockState state, Object com)"), emptyMap())
        )
        for ((name, source, extra) in cases) {
            val f = fixture(name, source, sourceExtra = extra)
            val before = f.units.map(LexicalPreservingPrinter::print)
            assertFailsWith<IllegalArgumentException>(name) { Neo2612ToolDropQueries(f.root, f.units, f.solver) }
            assertEquals(before, f.units.map(LexicalPreservingPrinter::print), name)
        }

        val linked = fixture("linked-override", LINKED_QUERY, apiExtra = mapOf("linked/LinkedTier.java" to """
            package linked;
            public class LinkedTier implements net.minecraft.world.item.Tier {
                @Override public net.minecraft.world.item.component.Tool createToolProperties(
                    net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> tag) { return null; }
            }
        """))
        assertFailsWith<IllegalArgumentException> { Neo2612ToolDropQueries(linked.root, linked.units, linked.solver) }

        val collision = fixture("collision")
        put(collision.root, "src/main/java/com/modporter/generated/example/v2612/tooldrops/LegacyToolDropQueries.java", "// user owned")
        assertFailsWith<IllegalArgumentException> { Neo2612ToolDropQueries(collision.root, collision.units, collision.solver) }
    }

    @Test fun `generated helper delays state and refreshes ordered native tag lookups`() {
        val f = fixture("execution")
        val migration = Neo2612ToolDropQueries(f.root, f.units, f.solver)
        val generated = migration.generated()
        assertEquals(1, generated.size)
        generated.forEach { (path, source) -> path.parent.createDirectories(); path.writeText(source) }
        val sourceRoot = f.root.resolve("src/main/java")
        RUNTIME.forEach { (path, source) -> put(sourceRoot, path, source) }
        val classes = f.root.resolve("classes").createDirectories()
        val java = Files.walk(sourceRoot).use { paths -> paths.filter { it.toString().endsWith(".java") && it.fileName.toString() != "Use.java" }.map(Path::toString).toList() }
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val status = compiler.run(null, stdout, stderr, *(listOf("-d", classes.toString()) + java).toTypedArray())
        assertEquals(0, status, stdout.toString() + stderr.toString())
        URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            val probe = loader.loadClass("probe.Probe")
            fun run(name: String) = probe.getMethod(name).invoke(null) as String
            assertEquals("true|receiver,tag,incorrect,lookup:bad,speed,lookup:mine,state,state:bad,state:mine", run("success"))
            assertEquals("receiver,tag,incorrect,lookup:bad,speed,lookup:mine|IllegalStateException|false", run("missing"))
            assertEquals("receiver,tag,incorrect,lookup:bad,speed,lookup:mine|IllegalStateException|false", run("reloadMissing"))
            assertEquals("receiver,tag,incorrect,lookup:bad|IllegalStateException|false", run("prebind"))
            assertEquals("null-receiver,tag|NullPointerException|false", run("nullReceiver"))
        }
    }

    companion object {
        private val QUERY = """
            package probe;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Tier;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            public class Use {
                static Tier receiver() { return null; }
                static TagKey<Block> mining(BlockState state) { return null; }
                static BlockState outerState() { return null; }
                public static boolean query(BlockState state) {
                    return receiver().createToolProperties(mining(state)).isCorrectForDrops(outerState());
                }
            }
        """.trimIndent()

        private val LINKED_QUERY = QUERY.replace("Tier receiver()", "linked.LinkedTier receiver()")

        private val RUNTIME = mapOf(
            "probe/Trace.java" to """
                package probe;
                public final class Trace {
                    private static final java.util.List<String> LOG = new java.util.ArrayList<>();
                    public static void add(String value) { LOG.add(value); }
                    public static void clear() { LOG.clear(); }
                    public static String text() { return String.join(",", LOG); }
                }
            """,
            "net/minecraft/tags/TagKey.java" to """
                package net.minecraft.tags;
                public record TagKey<T>(String id) { public String toString() { return id; } }
            """,
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public final class Block {}",
            "net/minecraft/core/HolderSet.java" to """
                package net.minecraft.core;
                public interface HolderSet<T> {
                    public static final class Named<T> implements HolderSet<T> {
                        private final net.minecraft.tags.TagKey<T> key; private final boolean bound;
                        public Named(net.minecraft.tags.TagKey<T> key, boolean bound) { this.key = key; this.bound = bound; }
                        public net.minecraft.tags.TagKey<T> key() { return key; }
                        public boolean isBound() { return bound; }
                    }
                }
            """,
            "net/minecraft/core/Registry.java" to """
                package net.minecraft.core;
                public final class Registry<T> {
                    private final java.util.Map<net.minecraft.tags.TagKey<T>, HolderSet.Named<T>> tags = new java.util.HashMap<>();
                    public boolean readable = true;
                    public java.util.Optional<HolderSet.Named<T>> get(net.minecraft.tags.TagKey<T> key) {
                        probe.Trace.add("lookup:" + key.id());
                        if (!readable) throw new IllegalStateException("prebind");
                        return java.util.Optional.ofNullable(tags.get(key));
                    }
                    public void put(net.minecraft.tags.TagKey<T> key, HolderSet.Named<T> value) { tags.put(key, value); }
                    public void remove(net.minecraft.tags.TagKey<T> key) { tags.remove(key); }
                    public void clear() { tags.clear(); readable = true; }
                }
            """,
            "net/minecraft/core/registries/BuiltInRegistries.java" to """
                package net.minecraft.core.registries;
                public final class BuiltInRegistries {
                    public static final net.minecraft.core.Registry<net.minecraft.world.level.block.Block> BLOCK = new net.minecraft.core.Registry<>();
                }
            """,
            "net/minecraft/world/item/ToolMaterial.java" to """
                package net.minecraft.world.item;
                public final class ToolMaterial {
                    private final net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> incorrect;
                    public ToolMaterial(net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> incorrect) { this.incorrect = incorrect; }
                    public net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> incorrectBlocksForDrops() { probe.Trace.add("incorrect"); return incorrect; }
                    public float speed() { probe.Trace.add("speed"); return 6.0F; }
                }
            """,
            "net/minecraft/world/level/block/state/BlockState.java" to """
                package net.minecraft.world.level.block.state;
                public final class BlockState {
                    public boolean is(net.minecraft.core.HolderSet<net.minecraft.world.level.block.Block> set) {
                        String id = ((net.minecraft.core.HolderSet.Named<net.minecraft.world.level.block.Block>)set).key().id();
                        probe.Trace.add("state:" + id); return id.equals("mine");
                    }
                }
            """,
            "net/minecraft/world/item/component/Tool.java" to """
                package net.minecraft.world.item.component;
                public final class Tool {
                    private final java.util.List<Rule> rules;
                    public Tool(java.util.List<Rule> rules, float defaultSpeed, int damage, boolean creative) { this.rules = rules; }
                    public boolean isCorrectForDrops(net.minecraft.world.level.block.state.BlockState state) {
                        for (Rule rule : rules) if (rule.correctForDrops() != null && state.is(rule.blocks())) return rule.correctForDrops();
                        return false;
                    }
                    public record Rule(net.minecraft.core.HolderSet<net.minecraft.world.level.block.Block> blocks, Float speed, Boolean correctForDrops) {
                        public static Rule deniesDrops(net.minecraft.core.HolderSet<net.minecraft.world.level.block.Block> blocks) { return new Rule(blocks, null, false); }
                        public static Rule minesAndDrops(net.minecraft.core.HolderSet<net.minecraft.world.level.block.Block> blocks, float speed) { return new Rule(blocks, speed, true); }
                    }
                }
            """,
            "probe/Probe.java" to """
                package probe;
                import com.modporter.generated.example.v2612.tooldrops.LegacyToolDropQueries;
                import net.minecraft.core.HolderSet;
                import net.minecraft.core.registries.BuiltInRegistries;
                import net.minecraft.tags.TagKey;
                import net.minecraft.world.item.ToolMaterial;
                import net.minecraft.world.level.block.Block;
                import net.minecraft.world.level.block.state.BlockState;
                public final class Probe {
                    private static final TagKey<Block> BAD = new TagKey<>("bad");
                    private static final TagKey<Block> MINE = new TagKey<>("mine");
                    private static final ToolMaterial MATERIAL = new ToolMaterial(BAD);
                    private static ToolMaterial receiver() { Trace.add("receiver"); return MATERIAL; }
                    private static ToolMaterial nullMaterial() { Trace.add("null-receiver"); return null; }
                    private static TagKey<Block> tag() { Trace.add("tag"); return MINE; }
                    private static BlockState state() { Trace.add("state"); return new BlockState(); }
                    private static void configure(boolean mine) {
                        Trace.clear(); BuiltInRegistries.BLOCK.clear();
                        BuiltInRegistries.BLOCK.put(BAD, new HolderSet.Named<>(BAD, true));
                        if (mine) BuiltInRegistries.BLOCK.put(MINE, new HolderSet.Named<>(MINE, true));
                    }
                    private static boolean query() { return LegacyToolDropQueries.create(receiver(), tag()).isCorrectForDrops(state()); }
                    public static String success() { configure(true); return query() + "|" + Trace.text(); }
                    public static String missing() {
                        configure(false); try { query(); return "unexpected"; }
                        catch (IllegalStateException expected) { return Trace.text() + "|" + expected.getClass().getSimpleName() + "|" + Trace.text().contains("state"); }
                    }
                    public static String reloadMissing() {
                        configure(true); query(); Trace.clear(); BuiltInRegistries.BLOCK.remove(MINE);
                        try { query(); return "unexpected"; }
                        catch (IllegalStateException expected) { return Trace.text() + "|" + expected.getClass().getSimpleName() + "|" + Trace.text().contains("state"); }
                    }
                    public static String nullReceiver() {
                        configure(true); try { LegacyToolDropQueries.create(nullMaterial(), tag()).isCorrectForDrops(state()); return "unexpected"; }
                        catch (NullPointerException expected) { return Trace.text() + "|" + expected.getClass().getSimpleName() + "|" + Trace.text().contains("state"); }
                    }
                    public static String prebind() {
                        configure(true); BuiltInRegistries.BLOCK.readable = false;
                        try { query(); return "unexpected"; }
                        catch (IllegalStateException expected) { return Trace.text() + "|" + expected.getClass().getSimpleName() + "|" + Trace.text().contains("state"); }
                    }
                }
            """
        )
    }
}
