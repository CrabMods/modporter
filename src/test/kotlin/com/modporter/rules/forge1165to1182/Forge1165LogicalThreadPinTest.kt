package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165LogicalThreadPinTest {
    @TempDir lateinit var root: Path
    private val profile = Forge1165EffectiveSidePass.logicalThreadProfile
    private val production = """
        package jobs;
        import net.minecraftforge.fml.common.thread.EffectiveSide;
        public final class Check {
            public static boolean server() { return EffectiveSide.get().isServer(); }
        }
    """.trimIndent()

    @Test fun additionalUniversalsAreOnlyValidAsLogicalThreadSourceInputs() {
        val additional = listOf("36.1.0", "36.2.20", "36.2.33").map { System.getProperty("modporter.effectiveSide.$it") }
        val target = System.getProperty("modporter.effectiveSide.target")
        assumeTrue(target != null && additional.all { it != null }, "Supply all logical-thread-only universals and FMLCore")
        val inputs = additional.map { Path.of(it) }
        for ((i, a) in inputs.withIndex()) for (b in inputs.take(i)) assertNotEquals(-1L, Files.mismatch(a, b))
        val route = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val project = root.resolve("input")
        val java = project.resolve("src/main/java/jobs/Check.java")
        Files.createDirectories(java.parent)
        fun migrate(id: String, old: Path, next: Path) = run {
            val marker = Files.writeString(root.resolve("marker"), "$id\n$old\n$next\n")
            MigrationEngine.run(project, MigrationEngine.context(route, allowExperimental = true),
                PipelineOptions(offline = true, routeRuleInputs = marker), dryRun = false)
        }
        for (old in inputs) {
            Files.writeString(java, production)
            val sdk = Path.of(target)
            val narrow = migrate(Forge1165EffectiveSidePass.profile, old, sdk)
            assertEquals(0, narrow.totalChanges)
            assertTrue(narrow.totalErrors > 0)
            assertEquals(production, Files.readString(java))
            val wrong = migrate(profile, old, old)
            assertEquals(0, wrong.totalChanges)
            assertTrue(wrong.totalErrors > 0)
            assertEquals(production, Files.readString(java))
            val result = migrate(profile, old, sdk)
            assertEquals(1, result.totalChanges)
            assertEquals(0, result.totalErrors + result.totalSkipped)
            assertEquals(listOf(profile), result.passResults.flatMap { it.acceptedMatches })
            assertTrue(Files.readString(java).contains("net.minecraftforge.fml.util.thread.EffectiveSide.get().isServer()"))
        }
    }
}
