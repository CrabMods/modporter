package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612TargetRuntime
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/**
 * The 26.1.2 runtime closure of the mod module: the passes hand over the module, which in a multi-project build has no
 * Gradle entry of its own; Gradle runs from the build root and resolves exactly the module's project.
 */
class Neo2612TargetRuntimeTest {
    @TempDir lateinit var temp: Path

    private fun build(): Pair<Path, Path> {
        val root = temp.resolve("worldedit").createDirectories()
        root.resolve("settings.gradle.kts").writeText("include(\"worldedit-core\", \"worldedit-forge\")\n")
        root.resolve("gradlew").writeText("#!/bin/sh\n"); root.resolve("gradlew.bat").writeText("@echo off\n")
        val module = root.resolve("worldedit-forge").createDirectories()
        module.resolve("build.gradle.kts").writeText("plugins { id(\"net.neoforged.moddev\") }\n")
        root.resolve("worldedit-core").createDirectories().resolve("build.gradle.kts").writeText("plugins { `java-library` }\n")
        return root to module
    }

    private fun record(projectDir: Path, path: String) = """
        {"schema": "modporter.target-runtime-classpath.v1", "project": "$path", "projectDir": ${kotlinx.serialization.json.JsonPrimitive(projectDir.toString())},
         "configuration": "runtimeClasspath", "runtimeClasspath": [${kotlinx.serialization.json.JsonPrimitive(temp.resolve("a.jar").toString())}]}
    """.trimIndent()

    @Test fun `a multi-project mod module resolves from the build root and targets its own project`() {
        val (root, module) = build()
        val init = temp.resolve("stage/resolve.init.gradle"); val output = temp.resolve("stage/runtime-classpath.json")
        val invocation = Neo2612TargetRuntime.invocation(module, init, output, temp.resolve("jdk-25"), offline = true)
        val command = invocation.command()
        assertEquals(root.toAbsolutePath().normalize(), invocation.directory().toPath())
        // The build root's own entry, never a wrapper inside the module (it has none).
        val entry = root.resolve(if (System.getProperty("os.name").startsWith("Windows")) "gradlew.bat" else "gradlew").toAbsolutePath().toString()
        assertTrue(entry in command, command.joinToString(" "))
        assertTrue(command.none { it.contains("gradlew") && it.startsWith(module.toAbsolutePath().toString()) }, command.joinToString(" "))
        // The unqualified task exists only in the project whose directory is the module; nothing names the root project's task.
        assertTrue("modporterTargetRuntimeClasspath" in command && command.none { it.endsWith(":modporterTargetRuntimeClasspath") }, command.joinToString(" "))
        assertTrue("-Dmodporter.targetRuntimeProject=${module.toAbsolutePath().normalize()}" in command, command.joinToString(" "))
        assertTrue("--offline" in command)
        val script = requireNotNull(Neo2612TargetRuntime::class.java.getResourceAsStream("/rules/neoforge1211to2612/target-runtime-classpath.init.gradle"))
            .use { it.readBytes().decodeToString() }
        assertTrue(script.contains("System.getProperty('modporter.targetRuntimeProject')") &&
            script.contains("if (project.projectDir.canonicalFile != targetProject) return") && script.contains("projectDir: projectDir"), script)
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `canonical PowerShell build receives drive paths and space-containing Gradle arguments intact`() {
        val (root, module) = build()
        root.resolve("mod-build.ps1").writeText("""
            param([string]${'$'}Action, [Parameter(ValueFromRemainingArguments=${'$'}true)][string[]]${'$'}Arguments)
            ConvertTo-Json -Compress -InputObject (@(${'$'}Action) + ${'$'}Arguments)
        """.trimIndent())
        val init = temp.resolve("probe init.gradle")
        val output = temp.resolve("runtime classpath.json")
        val javaHome = temp.resolve("Java Toolchains/jdk-25")
        val log = temp.resolve("arguments.json")
        val process = Neo2612TargetRuntime.invocation(module, init, output, javaHome, offline = true)
            .redirectErrorStream(true).redirectOutput(log.toFile()).start()
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "PowerShell argument probe timed out")
            val captured = log.readText()
            assertEquals(0, process.exitValue(), captured)
            assertEquals(listOf("gradle", "--init-script", init.toString(), "modporterTargetRuntimeClasspath",
                "-Dmodporter.targetRuntimeProject=${module.toAbsolutePath().normalize()}",
                "-Dmodporter.targetRuntimeOutput=$output", "-Dorg.gradle.java.home=$javaHome",
                "--console=plain", "--no-daemon", "--offline"),
                Json.parseToJsonElement(captured).jsonArray.map { it.jsonPrimitive.content })
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    @Test fun `a single-project build is its own root`() {
        val module = temp.resolve("single").createDirectories()
        module.resolve("settings.gradle").writeText("rootProject.name = 'single'\n")
        assertEquals(module.toAbsolutePath().normalize(), Neo2612TargetRuntime.buildRoot(module))
        val (root, module2) = build()
        assertEquals(root.toAbsolutePath().normalize(), Neo2612TargetRuntime.buildRoot(module2))
    }

    @Test fun `a closure resolved for another project than the mod module is refused`() {
        val (root, module) = build()
        assertEquals(listOf(temp.resolve("a.jar")), Neo2612TargetRuntime.closure(record(module, ":worldedit-forge"), module))
        val failure = assertFailsWith<IllegalArgumentException> { Neo2612TargetRuntime.closure(record(root, ":"), module) }
        assertTrue(failure.message!!.contains("instead of the mod module"), failure.message)
    }
}
