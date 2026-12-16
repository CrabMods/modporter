package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeLegacyBiomeDictionaryNoticeTest {
    @TempDir lateinit var root: Path
    private val java = "src/main/java/"
    private val callback = java + "grove/biomes/BiomeHooks.java"
    private val reason = "$callback: stock legacy BiomeDictionary category expansion needs reviewed Forge 1.19.2 biome tag membership and load timing; source retained"
    private val input = """
        package grove.biomes;
        import net.minecraftforge.common.BiomeDictionary;
        public class BiomeHooks {
            public static Object select(String category) {
                BiomeDictionary.Type type = BiomeDictionary.Type.getType(category);
                Object members = BiomeDictionary.getBiomes(type);
                return members;
            }
        }
    """.trimIndent() + "\n"

    @Test fun reportsDynamicCategoryWithoutWriting() = check(mapOf(callback to input), listOf(reason))
    @Test fun reportsLiteralCategoryWithoutAssumingTagEquivalence() =
        check(mapOf(callback to input.replace("getType(category)", "getType(\"HOT\")")), listOf(reason))
    @Test fun typeLookupAloneDoesNotReportExpansion() =
        check(mapOf(callback to input.replace("BiomeDictionary.getBiomes(type)", "null")), emptyList())
    @Test fun foreignNamesakeIsNotForge() =
        check(mapOf(callback to input.replace("net.minecraftforge.common", "grove.other")), emptyList())
    @Test fun sameFqnProjectOwnerIsNotForge() = check(
        mapOf(callback to input, java + "net/minecraftforge/common/BiomeDictionary.java" to
            "package net.minecraftforge.common; public class BiomeDictionary {}\n"), emptyList())
    @Test fun userReviewedRouteRemainsSeparate() {
        assertNull(ForgeLegacyBiomeDictionaryNotice.select(context(), true))
    }

    private fun check(files: Map<String, String>, expected: List<String>) {
        for ((name, bytes) in files) {
            val path = root.resolve(name)
            Files.createDirectories(path.parent)
            Files.writeString(path, bytes)
        }
        val pass = assertNotNull(ForgeLegacyBiomeDictionaryNotice.select(context(), false))
        val a = pass.analyze(root)
        assertEquals(expected, a.skipped)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(emptyList(), a.acceptedMatches)
        assertEquals(a, pass.apply(root))
        for ((name, bytes) in files) assertContentEquals(bytes.toByteArray(), Files.readAllBytes(root.resolve(name)))
    }

    private fun context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
