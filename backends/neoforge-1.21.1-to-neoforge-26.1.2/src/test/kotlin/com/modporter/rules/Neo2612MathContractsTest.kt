// SPDX-License-Identifier: Apache-2.0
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
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Neo2612MathContractsTest {
    @TempDir
    lateinit var temp: Path

    private fun put(root: Path, name: String, value: String): Path =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private val sourceMth = """
        package net.minecraft.util;
        public final class Mth {
            public static double lerp(double delta, double start, double end) {
                return start + delta * (end - start);
            }
            public static float lerp(float delta, float start, float end) {
                return start + delta * (end - start);
            }
            public static double clampedLerp(double start, double end, double delta) {
                if (delta < 0.0) return start;
                return delta > 1.0 ? end : lerp(delta, start, end);
            }
            public static float clampedLerp(float start, float end, float delta) {
                if (delta < 0.0F) return start;
                return delta > 1.0F ? end : lerp(delta, start, end);
            }
        }
    """

    private val targetMth = """
        package net.minecraft.util;
        public final class Mth {
            public static double lerp(double delta, double start, double end) {
                return start + delta * (end - start);
            }
            public static float lerp(float delta, float start, float end) {
                return start + delta * (end - start);
            }
            public static double clampedLerp(double factor, double min, double max) {
                if (factor < 0.0) return min;
                return factor > 1.0 ? max : lerp(factor, min, max);
            }
            public static float clampedLerp(float factor, float min, float max) {
                if (factor < 0.0F) return min;
                return factor > 1.0F ? max : lerp(factor, min, max);
            }
        }
    """

    private fun runPass(project: Path, javaRoots: List<Path> = listOf(project.resolve("src/main/java"))): com.modporter.core.pipeline.PassResult {
        val api = temp.resolve("api-1211").also { dir ->
            if (!dir.exists()) put(dir, "net/minecraft/util/Mth.java", sourceMth)
        }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        javaRoots.filter { Files.isDirectory(it) }.forEach { solver.add(JavaParserTypeSolver(it, config)) }
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }, javaRoots = { javaRoots }).apply(project)
    }

    private fun snapshot(root: Path): Map<String, List<Byte>> =
        Files.walk(root).use { stream ->
            stream.filter { it.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readBytes().toList() }
        }

    @Test
    fun `pure and side-effecting Mth clampedLerp calls preserve 1_21_1 semantics and evaluation order on 26_1_2`() {
        val root = temp.resolve("math-ok").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/OtherMath.java", """
            package example;
            public final class OtherMath {
                public static double clampedLerp(double a, double b, double c) { return a * 100.0 + b * 10.0 + c; }
            }
        """)
        put(root, "src/main/java/example/NoiseCalc.java", """
            package example;
            import net.minecraft.util.Mth;
            import static net.minecraft.util.Mth.clampedLerp;

            public final class NoiseCalc {
                private final double base = -4.0;
                public final StringBuilder log = new StringBuilder();

                private double trace(String tag, double value) {
                    log.append(tag);
                    return value;
                }

                private float traceF(String tag, float value) {
                    log.append(tag);
                    return value;
                }

                public double blendedNoise(double d0, double d1, double d8) {
                    return Mth.clampedLerp(d0 / 512.0D, d1 / 512.0D, d8);
                }

                public float fogColor(boolean inverse, float real, float spoop, float progress) {
                    return clampedLerp(inverse ? spoop : real, inverse ? real : spoop, progress);
                }

                public double slider(double density, double slide) {
                    return Mth.clampedLerp(this.base, density, slide);
                }

                public double sideEffectsDouble() {
                    return Mth.clampedLerp(trace("A", 10.0), trace("B", 20.0), trace("C", 0.25));
                }

                public float sideEffectsFloat(float[] values) {
                    return Mth.clampedLerp(values[0] - 1.0F, values[1], traceF("D", 0.5F));
                }

                public double unrelated() {
                    return OtherMath.clampedLerp(1.0, 2.0, 3.0);
                }
            }
        """)

        val result = runPass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val rewritten = root.resolve("src/main/java/example/NoiseCalc.java").readText()
        assertTrue(rewritten.contains("Mth.clampedLerp(d8, d0 / 512.0D, d1 / 512.0D)"), rewritten)
        assertTrue(rewritten.contains("clampedLerp(progress, inverse ? spoop : real, inverse ? real : spoop)"), rewritten)
        assertTrue(rewritten.contains("Mth.clampedLerp(slide, this.base, density)"), rewritten)
        assertTrue(rewritten.contains("com.modporter.generated.example.v2612.math.LegacyMath.clampedLerp(trace(\"A\", 10.0), trace(\"B\", 20.0), trace(\"C\", 0.25))"), rewritten)
        assertTrue(rewritten.contains("com.modporter.generated.example.v2612.math.LegacyMath.clampedLerp(values[0] - 1.0F, values[1], traceF(\"D\", 0.5F))"), rewritten)
        assertTrue(rewritten.contains("OtherMath.clampedLerp(1.0, 2.0, 3.0)"), rewritten)

        val helperFile = root.resolve("src/main/java/com/modporter/generated/example/v2612/math/LegacyMath.java")
        assertTrue(helperFile.isRegularFile(), "LegacyMath helper missing")
        assertFalse(helperFile.readText().contains("java.lang.reflect"), "LegacyMath must use zero reflection")

        // Compile and execute against the 26.1.2 Mth.clampedLerp(factor, min, max) contract.
        val targetApiDir = temp.resolve("api-2612").createDirectories()
        put(targetApiDir, "net/minecraft/util/Mth.java", targetMth)
        val classes = temp.resolve("classes").createDirectories()
        val files = listOf(root.resolve("src/main/java"), targetApiDir).flatMap { dir ->
            Files.walk(dir).use { stream -> stream.filter { it.extension == "java" }.toList() }
        }
        val diagnostics = ByteArrayOutputStream()
        val javac = assertNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(
            0,
            javac.run(null, diagnostics, diagnostics, *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()),
            diagnostics.toString("UTF-8")
        )
        URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { cl ->
            val calcClass = cl.loadClass("example.NoiseCalc")
            val calc = calcClass.getDeclaredConstructor().newInstance()
            // Under 1.21.1 semantics: start=-512/512=-1.0, end=1024/512=2.0, delta=0.5 => 0.5
            // (Broken 26.1.2 arg order would have treated -1.0 as factor < 0 and returned 2.0!)
            val blended = calcClass.getMethod("blendedNoise", Double::class.javaPrimitiveType, Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
                .invoke(calc, -512.0, 1024.0, 0.5) as Double
            assertEquals(0.5, blended, 1e-9)
            val blendedClampLow = calcClass.getMethod("blendedNoise", Double::class.javaPrimitiveType, Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
                .invoke(calc, -1024.0, 512.0, -0.3) as Double
            assertEquals(-2.0, blendedClampLow, 1e-9)

            val fog = calcClass.getMethod("fogColor", Boolean::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
                .invoke(calc, false, 1.0f, 5.0f, 0.25f) as Float
            assertEquals(2.0f, fog, 1e-6f)

            val slider = calcClass.getMethod("slider", Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
                .invoke(calc, 4.0, 0.5) as Double
            assertEquals(0.0, slider, 1e-9)

            val sideD = calcClass.getMethod("sideEffectsDouble").invoke(calc) as Double
            assertEquals(12.5, sideD, 1e-9)
            val sideF = calcClass.getMethod("sideEffectsFloat", FloatArray::class.java).invoke(calc, floatArrayOf(3.0f, 6.0f)) as Float
            assertEquals(4.0f, sideF, 1e-6f)
            val evalLog = calcClass.getField("log").get(calc).toString()
            assertEquals("ABCD", evalLog, "Side-effecting arguments must evaluate strictly left-to-right")

            val unrelated = calcClass.getMethod("unrelated").invoke(calc) as Double
            assertEquals(123.0, unrelated, 1e-9)
        }
    }

    @Test
    fun `Mth clampedLerp method reference refuses atomically`() {
        val root = temp.resolve("math-refused").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/RefHolder.java", """
            package example;
            import net.minecraft.util.Mth;
            public final class RefHolder {
                @FunctionalInterface public interface TriD { double apply(double a, double b, double c); }
                public static final TriD FN = Mth::clampedLerp;
            }
        """)
        val before = snapshot(root)
        val result = runPass(root)
        assertTrue(result.errors.isNotEmpty(), "Expected Mth::clampedLerp method reference to refuse")
        assertTrue(result.errors.any { it.contains("Mth::clampedLerp") }, result.errors.joinToString())
        assertEquals(before, snapshot(root))
    }

    @Test
    fun `multiloader common clampedLerp helper is emitted once in common without duplicating in neoforge`() {
        val workspace = temp.resolve("multiloader-math").createDirectories()
        val commonJava = workspace.resolve("common/src/main/java")
        val neoProject = workspace.resolve("neoforge").createDirectories()
        put(neoProject, "gradle.properties", "mod_id=example\n")
        put(workspace, "common/src/main/java/example/CommonMathUser.java", """
            package example;
            import net.minecraft.util.Mth;
            public final class CommonMathUser {
                public static double next(double[] arr, double delta) {
                    return Mth.clampedLerp(arr[0], arr[1], delta);
                }
            }
        """)
        put(neoProject, "src/main/java/example/NeoMathUser.java", """
            package example;
            import net.minecraft.util.Mth;
            public final class NeoMathUser {
                public static float next(float[] arr, float delta) {
                    return Mth.clampedLerp(arr[0], arr[1], delta);
                }
            }
        """)
        val result = runPass(neoProject, listOf(neoProject.resolve("src/main/java"), commonJava))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(commonJava.resolve("com/modporter/generated/example/v2612/math/LegacyMath.java").isRegularFile())
        assertFalse(neoProject.resolve("src/main/java/com/modporter/generated/example/v2612/math/LegacyMath.java").exists())
    }
}
