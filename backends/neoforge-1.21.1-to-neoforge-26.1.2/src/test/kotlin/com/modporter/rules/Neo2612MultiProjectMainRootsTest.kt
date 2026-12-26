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
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612MultiProjectMainRootsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, relative: String, content: String): Path =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }

    private fun setupApi(api: Path) {
        mapOf(
            "net/minecraft/nbt/Tag.java" to """
                package net.minecraft.nbt;
                public interface Tag {
                    String getAsString();
                }
            """,
            "net/minecraft/nbt/CompoundTag.java" to """
                package net.minecraft.nbt;
                import java.util.Set;
                public class CompoundTag implements Tag {
                    public Set<String> getAllKeys() { return Set.of(); }
                    @Override public String getAsString() { return "{}"; }
                }
            """,
            "net/minecraft/nbt/StringTag.java" to """
                package net.minecraft.nbt;
                public class StringTag implements Tag {
                    @Override public String getAsString() { return ""; }
                }
            """
        ).forEach { (k, v) -> put(api, k, v) }
    }

    private fun runMultiProjectFixture(workspace: Path, explicitMainRoots: Boolean) {
        val neo = workspace.resolve("neoforge")
        val neoMain = neo.resolve("src/main/java")
        val neoTest = neo.resolve("src/test/java")
        val commonMain = workspace.resolve("common/src/main/java")
        val api = temp.resolve("${workspace.fileName}-api")
        setupApi(api)

        put(neo, "gradle.properties", "mod_id=samplemod\n")
        put(neoMain, "sample/ModEntry.java", """
            package sample;
            public final class ModEntry {}
        """)
        put(commonMain, "sample/MapWrapper.java", """
            package sample;
            import net.minecraft.nbt.CompoundTag;
            public final class MapWrapper {
                public CompoundTag getInternal() { return new CompoundTag(); }
            }
        """)
        put(commonMain, "sample/StringWrapper.java", """
            package sample;
            import net.minecraft.nbt.StringTag;
            public final class StringWrapper {
                public StringTag getInternal() { return new StringTag(); }
            }
        """)
        val visitor = put(commonMain, "sample/DataVisitor.java", """
            package sample;
            import java.util.Set;
            public final class DataVisitor {
                public Set<String> keys(MapWrapper map) {
                    return map.getInternal().getAllKeys();
                }
                public String text(StringWrapper str) {
                    return str.getInternal().getAsString();
                }
            }
        """)
        val plainTestSource = """
            package sample;
            public final class PlainTest {
                public String ping() { return "ok"; }
            }
        """.trimIndent()
        val plainTest = put(neoTest, "sample/PlainTest.java", plainTestSource)

        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        val allRoots = listOf(neoMain, commonMain, neoTest)
        allRoots.forEach { solver.add(JavaParserTypeSolver(it, config)) }
        solver.add(ReflectionTypeSolver())

        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val pass = if (explicitMainRoots) {
            Neo2612ApiTypesPass(
                context = context,
                configuration = { config },
                types = { solver },
                javaRoots = { allRoots },
                mainJavaRoots = { setOf(neoMain, commonMain) }
            )
        } else {
            Neo2612ApiTypesPass(
                context = context,
                configuration = { config },
                types = { solver },
                javaRoots = { allRoots }
            )
        }
        val result = pass.apply(neo)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val rewritten = visitor.readText()
        assertContains(rewritten, "map.getInternal().keySet()")
        assertFalse(rewritten.contains("getAllKeys()"), rewritten)
        assertContains(rewritten, "LegacyTagStrings.getAsString(str.getInternal())")
        assertTrue(
            commonMain.resolve("com/modporter/generated/samplemod/v2612/nbt/LegacyTagStrings.java").isRegularFile(),
            "Expected LegacyTagStrings helper relocated to common/src/main/java"
        )
        assertEquals(plainTestSource, plainTest.readText())
    }

    @Test
    fun `shared common main root is migrated even without textual minecraft type names`() {
        runMultiProjectFixture(temp.resolve("explicit"), explicitMainRoots = true)
    }

    @Test
    fun `default mainJavaRoots also exempts shared src main java roots while keeping test roots filtered`() {
        runMultiProjectFixture(temp.resolve("default-roots"), explicitMainRoots = false)
    }
}
