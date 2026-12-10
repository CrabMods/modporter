package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612PublicRuntimeContractsTest {
    @TempDir lateinit var temp: Path
    @Test fun `public ensure retains its exact command and propagates failures through the target process API`() {
        val repository = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { it.resolve("settings.gradle.kts").exists() }
        val original = repository.resolve("gradle/modporter-testing.gradle").readText()
        val build = temp.resolve("build.gradle").also { it.writeText("plugins { id 'java' }\n") }
        val hook = temp.resolve("gradle/modporter-testing.gradle").also { it.parent.createDirectories(); it.writeText(original) }
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val pass = Neo2612BuildPass(context)
        assertTrue(pass.analyze(temp).errors.isEmpty())
        assertEquals(original, hook.readText())
        hook.writeText(original.replace("'ensure'", "'changed-command'"))
        val refused = pass.apply(temp)
        assertTrue(refused.errors.any { "unsupported process contract" in it }, refused.errors.joinToString())
        assertEquals("plugins { id 'java' }\n", build.readText())
        assertTrue(hook.readText().contains("'changed-command'"))
        hook.writeText(original)
        val result = pass.apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val migrated = hook.readText()
        assertTrue(migrated.contains("project.providers.exec"))
        assertTrue(migrated.contains("modporterEnsureResult.assertNormalExitValue()"))
        assertTrue(migrated.contains("file('scripts/run_gradle.py').absolutePath,"))
        assertTrue(migrated.contains("'ensure'"))
        assertTrue(migrated.contains("ModporterRuntimeLeaseService"))
        assertEquals(0, pass.apply(temp).changeCount)
        assertEquals(original, repository.resolve("gradle/modporter-testing.gradle").readText())
    }
}
