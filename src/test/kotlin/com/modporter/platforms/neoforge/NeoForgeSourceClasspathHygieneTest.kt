package com.modporter.platforms.neoforge

import com.modporter.platforms.PlatformProfiles
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

@EnabledOnOs(OS.LINUX)
class NeoForgeSourceClasspathHygieneTest {
    @TempDir lateinit var scratch: Path

    @Test fun `author launcher sees a clean Git tree before classpath evidence is archived`() {
        val project = checkout("clean project")
        val pass = NeoForgeSourceClasspath(PlatformProfiles.neo1211, true) { true }
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val stage = project.resolve(".modporter/source-sdk")
        assertEquals(stage.resolve("inventory-current.json"), pass.receipt)
        for (name in listOf("resolve.init.gradle", "classpath-current.json", "resolve-current.log", "resolve-watchdog-current.json")) {
            assertTrue(stage.resolve(name).isRegularFile(), name)
        }
        assertTrue("project preflight passed" in stage.resolve("resolve-current.log").readText())
        assertTrue("\"loaderVersion\": \"21.1.216\"" in pass.receipt!!.readText())
    }

    @Test fun `author hygiene rejection is not skipped and receives no in-tree evidence`() {
        val project = checkout("refused project")
        project.resolve("review.md").writeText("real untracked author-hygiene refusal\n")
        val pass = NeoForgeSourceClasspath(PlatformProfiles.neo1211, true) { true }
        val result = pass.apply(project)
        assertFalse(project.resolve(".modporter").exists())
        val resultError = result.errors.single()
        assertTrue("(exit 37)" in resultError, resultError)
        val log = Path.of(resultError.substringAfter("see "))
        try {
            assertTrue("project preflight rejected review.md" in log.readText())
            assertEquals(null, pass.receipt)
        } finally {
            for (name in listOf("resolve.init.gradle", "resolve-current.log", "resolve-watchdog-current.json")) {
                log.parent.resolve(name).deleteIfExists()
            }
            log.parent.deleteIfExists()
        }
    }

    private fun checkout(name: String): Path {
        val project = scratch.resolve(name).createDirectory()
        project.resolve("scripts").createDirectory()
        project.resolve("build.gradle").writeText("plugins { id 'java' }\n")
        project.resolve("scripts/run_gradle.py").writeText(
            """
            import json, pathlib, subprocess, sys

            root = pathlib.Path.cwd().resolve()
            args = sys.argv[1:]
            listed = subprocess.check_output(
                ["git", "ls-files", "--cached", "--others", "--exclude-standard"],
                text=True, cwd=root,
            ).splitlines()
            forbidden = [name for name in listed if name.startswith(".modporter/") or name == "review.md"]
            if forbidden:
                print("project preflight rejected " + ", ".join(sorted(forbidden)))
                sys.exit(37)
            assert args[0] == "gradle" and args[1] == "--init-script"
            init = pathlib.Path(args[2])
            assert init.is_file() and not init.is_relative_to(root)
            assert args[3] == ":modporterSourceClasspath" and "--offline" in args
            prefix = "-Dmodporter.sourceClasspathOutput="
            output = pathlib.Path(next(arg[len(prefix):] for arg in args if arg.startswith(prefix)))
            assert not output.exists() and not output.is_relative_to(root)
            output.write_text(json.dumps(dict(project=":", loaderVersion="21.1.216", sourceRoots=[], classpath=[])))
            print("project preflight passed")
            """.trimIndent() + "\n"
        )
        git(project, "init", "-q")
        git(project, "add", "--", "build.gradle", "scripts/run_gradle.py")
        return project
    }

    private fun git(root: Path, vararg args: String) {
        val process = ProcessBuilder(listOf("git") + args).directory(root.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, process.waitFor(), output)
    }
}
