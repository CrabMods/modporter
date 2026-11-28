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

/** FML 4 `FMLEnvironment.dist` (a final launch-time constant) is FML 11 `FMLEnvironment.getDist()`. */
class Neo2612StaticFieldGettersTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }

    @Test fun `the launch dist field becomes its getter for qualified reads and static imports`() {
        val api = temp.resolve("api")
        put(api, "net/neoforged/api/distmarker/Dist.java", "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER; public boolean isClient() { return this == CLIENT; } }")
        put(api, "net/neoforged/fml/loading/FMLEnvironment.java", """
            package net.neoforged.fml.loading;
            public class FMLEnvironment { public static final net.neoforged.api.distmarker.Dist dist = null; public static final boolean production = false; }
        """.trimIndent())
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val qualified = put(source, "src/main/java/example/Qualified.java", """
            package example;
            import net.neoforged.api.distmarker.Dist;
            import net.neoforged.fml.loading.FMLEnvironment;
            class Qualified {
                boolean client() { return FMLEnvironment.dist == Dist.CLIENT; }
                boolean full() { return net.neoforged.fml.loading.FMLEnvironment.dist.isClient(); }
            }
        """.trimIndent())
        val imported = put(source, "src/main/java/example/Imported.java", """
            package example;
            import static net.neoforged.fml.loading.FMLEnvironment.dist;
            import net.neoforged.api.distmarker.Dist;
            class Imported {
                boolean client() { return dist == Dist.CLIENT; }
                boolean local() { Dist dist = Dist.CLIENT; return dist.isClient(); }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val qualifiedText = qualified.readText()
        assertTrue(qualifiedText.contains("return FMLEnvironment.getDist() == Dist.CLIENT;"), qualifiedText)
        assertTrue(qualifiedText.contains("return net.neoforged.fml.loading.FMLEnvironment.getDist().isClient();"), qualifiedText)
        val importedText = imported.readText()
        assertFalse(importedText.contains("import static"), importedText)
        assertTrue(importedText.contains("return net.neoforged.fml.loading.FMLEnvironment.getDist() == Dist.CLIENT;"), importedText)
        // A local of the same name is not the field.
        assertTrue(importedText.contains("Dist dist = Dist.CLIENT; return dist.isClient();"), importedText)
    }
}
