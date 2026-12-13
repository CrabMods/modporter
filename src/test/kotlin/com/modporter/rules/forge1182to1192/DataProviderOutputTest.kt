package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DataProviderOutputTest {
    private val guard = "if (generator.getClass() != DataGenerator.class) return;"
    private val original = """
        package samples;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.DataProvider;
        final class Schedule {
            static void submit(DataGenerator generator, DataProvider translations, DataProvider models, boolean client) {
                $guard
                generator.addProvider(translations);
                if (client) generator.addProvider(models);
            }
        }
    """.trimIndent()

    private fun checkCopy(temp: Path, writable: Boolean, exact: Boolean) {
        assumeTrue(Files.getFileStore(temp).supportsFileAttributeView("posix"))
        val src = temp.resolve("input")
        val out = temp.resolve("output")
        val path = Path.of("src/main/java/samples/Schedule.java")
        Files.createDirectories(src.resolve(path).parent)
        val text = if (exact) original else original.replace(guard, "")
        val input = Files.writeString(src.resolve(path), text)
        if (!writable) Files.setPosixFilePermissions(input, Files.getPosixFilePermissions(input) - OWNER_WRITE)
        val sourceMode = Files.getPosixFilePermissions(input)
        val options = PipelineOptions()
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.18.2"), PlatformCoordinate.parse("forge@1.19.2")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val pass = Forge1182ToForge1192RulePackProvider().create(context, options)
            .filterIsInstance<ForgeDataProviders>().single()
        val result = out.resolve(path)
        options.portOutput.copyForPort(src, out).use {
            val mode = Files.getPosixFilePermissions(result)
            assertEquals(writable, OWNER_WRITE in mode)
            assertFalse(Files.isSameFile(input, result))
            val preview = pass.analyze(out)
            assertEquals(text, Files.readString(result))
            assertEquals(mode, Files.getPosixFilePermissions(result))
            val applied = pass.apply(out)
            assertEquals(preview, applied)
            assertEquals(0, applied.errorCount)
            assertEquals(if (exact) 0 else 2, applied.skipped.size)
            val accepted = List(if (exact) 2 else 0) { "forge-data-provider-enabled" }
            assertEquals(accepted, applied.changes.map { it.ruleId })
            assertEquals(accepted, applied.acceptedMatches)
            val expected = if (exact) text.replace("addProvider(", "addProvider(true, ") else text
            assertEquals(expected, Files.readString(result))
            assertEquals(mode, Files.getPosixFilePermissions(result))
        }
        assertEquals(text, Files.readString(input))
        assertEquals(sourceMode, Files.getPosixFilePermissions(input))
        assertEquals(writable, OWNER_WRITE in Files.getPosixFilePermissions(result))
    }

    @Test
    fun `only the independent read-only copy gets both schedule edits`(@TempDir temp: Path) =
        checkCopy(temp, writable = false, exact = true)

    @Test
    fun `writable copies retain the same conditional scheduling`(@TempDir temp: Path) =
        checkCopy(temp, writable = true, exact = true)

    @Test
    fun `an open generator remains unedited`(@TempDir temp: Path) =
        checkCopy(temp, writable = false, exact = false)
}
