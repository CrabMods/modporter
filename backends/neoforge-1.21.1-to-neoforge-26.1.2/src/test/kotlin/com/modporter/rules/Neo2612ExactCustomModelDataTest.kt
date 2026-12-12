package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Neo2612ExactCustomModelDataTest {
    @TempDir lateinit var temp: Path
    private val owner = "net.minecraft.world.item.component.CustomModelData"

    private fun put(root: Path, relative: String, text: String): Path = root.resolve(relative).also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    private fun migrate(sources: Map<String, String>): Map<String, String> {
        val abi = temp.resolve("source-api")
        put(abi, owner.replace('.', '/') + ".java", """
            package net.minecraft.world.item.component;
            public record CustomModelData(int value) {}
        """.trimIndent())
        val root = temp.resolve("project")
        put(root, "gradle.properties", "mod_id=example\n")
        val app = root.resolve("src/main/java")
        val files = sources.mapValues { (name, source) -> put(app, "example/$name.java", source) }
        assertTrue(Neo2612ApiTypesPass.needsSymbols(root), "CustomModelData without another API marker needs symbols")
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(abi, config))
        solver.add(JavaParserTypeSolver(app, config))
        solver.add(ReflectionTypeSolver())
        val route = MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")
        )
        val result = Neo2612ApiTypesPass(MigrationEngine.context(route, allowExperimental = true), { config }, { solver }).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        return files.mapValues { (_, path) -> path.readText() }
    }

    private fun replacement(value: String) =
        "new $owner(java.util.List.of((float) ($value)), java.util.List.of(), java.util.List.of(), java.util.List.of())"

    @Test fun registeredSelectorsAndTheirAssertionsPreserveIntegerIdentity() {
        val registry = """
            package example;
            class Registry {
                static final Entry FIRST = add(103);
                static final Entry LAST = add(16_777_216);
                private static Entry add(int key) { return new Entry(key); }
                public static class Entry {
                    private final int selector;
                    public Entry(int id) { this.selector = id; }
                    public int selector() { return selector; }
                }
            }
        """.trimIndent()
        val emitter = """
            package example;
            import net.minecraft.world.item.component.CustomModelData;
            class Emitter {
                Object model(Registry.Entry entry) { return new CustomModelData(entry.selector()); }
                void assertEquals(int a, int b) {}
                void verify(Registry.Entry entry, CustomModelData data) {
                    assertEquals(entry.selector(), data.value());
                }
                int arbitrary(CustomModelData data) { return data.value(); }
            }
        """.trimIndent()
        val result = migrate(mapOf("Registry" to registry, "Emitter" to emitter)).getValue("Emitter")
        assertTrue(replacement("entry.selector()") in result, result)
        assertTrue("new java.math.BigDecimal((double) data.floats().get(0)).intValueExact()" in result, result)
        assertTrue("return data.value();" in result, result)
        val inexact = registry.replace("16_777_216", "16_777_217")
        assertEquals(emitter, migrate(mapOf("Registry" to inexact, "Emitter" to emitter)).getValue("Emitter"))
        val dynamic = registry.replace("add(103)", "add(Integer.parseInt(System.getProperty(\"key\")))")
        assertEquals(emitter, migrate(mapOf("Registry" to dynamic, "Emitter" to emitter)).getValue("Emitter"))
    }

    @Test fun exactIntegerAndFreshLocalArrayRetainEvaluationSite() {
        val input = """
            package example;
            import net.minecraft.world.item.component.CustomModelData;
            class Exact {
                Object maximum() { return new CustomModelData(16_777_216); }
                Object minimum() { return new CustomModelData(-16_777_216); }
                int calls;
                int next() { return calls++; }
                void send(Object value) {}
                void draw() {
                    int[] variants = {0, -1, 16_777_216};
                    send(new CustomModelData(variants[next()]));
                }
            }
        """.trimIndent()
        val expected = input.replace("new CustomModelData(16_777_216)", replacement("16_777_216"))
            .replace("new CustomModelData(-16_777_216)", replacement("-16_777_216"))
            .replace("new CustomModelData(variants[next()])", replacement("variants[next()]"))
        assertEquals(mapOf("Exact" to expected), migrate(mapOf("Exact" to input)))
    }

    @Test fun foreignUnrepresentableUnboundAndEscapedValuesAreNotRewritten() {
        val source = """
            package example;
            import net.minecraft.world.item.component.CustomModelData;
            class Keep {
                Object inexact() { return new CustomModelData(16_777_217); }
                Object unknown(int n) { return new CustomModelData(n); }
                int oldRead(CustomModelData model) { return model.value(); }
                void send(Object value) {}
                void aliased(int index) {
                    int[] variants = {0, 42};
                    send(new CustomModelData(variants[index]));
                    send(variants);
                }
                void delayed(int index) {
                    int[] variants = {0, 42};
                    send((Runnable) () -> send(new CustomModelData(variants[index])));
                }
                Object shadowed(Object java) { return new CustomModelData(1); }
            }
        """.trimIndent()
        val foreign = """
            package example;
            class Foreign {
                record CustomModelData(int value) {}
                Object model() { return new CustomModelData(1); }
            }
        """.trimIndent()
        val inputs = mapOf("Keep" to source, "Foreign" to foreign)
        assertEquals(inputs, migrate(inputs))
    }
}
