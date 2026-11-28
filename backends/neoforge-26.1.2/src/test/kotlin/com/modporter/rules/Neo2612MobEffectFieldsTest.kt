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
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612MobEffectFieldsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    @Test fun `registry identity field renames print compile and retain same named locals and unrelated fields`() {
        val source = temp.resolve("source").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("source-api")
        put(api, "net/minecraft/world/effect/MobEffects.java", "package net.minecraft.world.effect; public class MobEffects { public static final Object DAMAGE_BOOST = null, DAMAGE_RESISTANCE = null, MOVEMENT_SPEED = null; }")
        val file = put(source, "src/main/java/example/Effects.java", """
            package example;
            import net.minecraft.world.effect.MobEffects;
            import static net.minecraft.world.effect.MobEffects.DAMAGE_RESISTANCE;
            public class Effects {
                public Object strength() { return MobEffects.DAMAGE_BOOST; }
                public Object speed() { return net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED; }
                public Object resistance() { return DAMAGE_RESISTANCE; }
                public Object local() { Object DAMAGE_BOOST = "local"; return DAMAGE_BOOST; }
                public Object unrelated() { return Other.DAMAGE_BOOST; }
            }
            class Other { static final Object DAMAGE_BOOST = "unrelated"; }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = file.readText()
        assertTrue(printed.contains("MobEffects.STRENGTH"), printed)
        assertTrue(printed.contains("MobEffects.SPEED"), printed)
        assertTrue(printed.contains("Object DAMAGE_BOOST = \"local\"; return DAMAGE_BOOST;"), printed)
        assertTrue(printed.contains("Other.DAMAGE_BOOST"), printed)
        // Compile the actual printed result against an API exposing ONLY the target field names.
        val target = temp.resolve("target-api")
        val targetApi = put(target, "net/minecraft/world/effect/MobEffects.java", "package net.minecraft.world.effect; public class MobEffects { public static final Object STRENGTH = new Object(), RESISTANCE = new Object(), SPEED = new Object(); }")
        val output = temp.resolve("classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            "-proc:none", "-d", output.toString(), targetApi.toString(), file.toString()), diagnostics.toString())
        java.net.URLClassLoader(arrayOf(output.toUri().toURL()), null).use { loader ->
            val effects = loader.loadClass("example.Effects")
            val instance = effects.getConstructor().newInstance()
            val registry = loader.loadClass("net.minecraft.world.effect.MobEffects")
            for ((method, field) in listOf("strength" to "STRENGTH", "speed" to "SPEED", "resistance" to "RESISTANCE")) {
                assertSame(registry.getField(field).get(null), effects.getMethod(method).invoke(instance))
            }
            assertEquals("local", effects.getMethod("local").invoke(instance))
            assertEquals("unrelated", effects.getMethod("unrelated").invoke(instance))
        }
    }
}
