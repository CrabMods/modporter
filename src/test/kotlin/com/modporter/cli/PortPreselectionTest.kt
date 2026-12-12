package com.modporter.cli

import com.github.ajalt.clikt.core.UsageError
import com.modporter.core.pipeline.Confidence
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PortPreselectionTest {
    @TempDir lateinit var folder: Path
    private val source get() = folder.resolve("src-project")
    private val java get() = source.resolve("src/main/java/example/Read.java")
    private val body = "package example; class Read { int f(net.minecraft.item.ItemStack s) { return s.stackSize; } }"
    private val count = "forge1122-typed-signed-stack-count-v1"
    private val tooltip = "forge1122-typed-item-tooltip-callbacks-v1"
    private fun source() {
        Files.createDirectories(java.parent)
        Files.writeString(java, body)
    }

    @Test fun rejectAnUnpairedProfileBeforeCopyingAnything() {
        source()
        val selector = Files.writeString(folder.resolve("selector"), "$count\n")
        val report = folder.resolve("report.json")
        for (target in listOf(folder.resolve("new"), Files.createDirectory(folder.resolve("empty")))) {
            val existed = Files.exists(target)
            val error = assertFailsWith<UsageError> {
                PortCommand().parse(listOf("--experimental", "--from", "forge@1.8.9", "--to", "forge@1.12.2",
                    "--src", source.toString(), "--out", target.toString(), "--offline", "--no-resolve-deps",
                    "--rule-report", report.toString(), "--route-rule-inputs", selector.toString()))
            }
            assertTrue("selected together" in error.message.orEmpty(), error.toString())
            assertEquals(existed, Files.exists(target))
            if (existed) assertTrue(Files.list(target).use { it.findAny().isEmpty })
            assertFalse(Files.exists(report))
            assertEquals(body, Files.readString(java))
        }
    }

    @Test fun sameProfileDifferentBodyAfterSelectionCannotExecute() {
        source()
        val context = resolveMigrationRequest(source, "forge@1.8.9", "forge@1.12.2", null, true).context
        val selector = Files.writeString(folder.resolve("selector"), "$tooltip\na\n")
        val options = PipelineOptions(offline = true, resolveDeps = false, routeRuleInputs = selector)
        val run = MigrationEngine.preparePort(context, options, false, Confidence.LOW)
        Files.writeString(selector, "$tooltip\nb\n")
        val error = assertFailsWith<IllegalArgumentException> { run(source) }
        assertTrue("manifest changed" in error.message.orEmpty())
        assertEquals(body, Files.readString(java))
        Files.writeString(selector, "$tooltip\na\n")
        assertFailsWith<IllegalStateException> { run(source) }
    }

    @Test fun ordinaryDryRunRemainsSingleUse() {
        source()
        val context = resolveMigrationRequest(source, "forge@1.8.9", "forge@1.12.2", null, true).context
        val run = MigrationEngine.preparePort(context, PipelineOptions(offline = true, resolveDeps = false), true, Confidence.LOW)
        run(source)
        assertFailsWith<IllegalStateException> { run(source) }
        assertEquals(body, Files.readString(java))
    }
}
