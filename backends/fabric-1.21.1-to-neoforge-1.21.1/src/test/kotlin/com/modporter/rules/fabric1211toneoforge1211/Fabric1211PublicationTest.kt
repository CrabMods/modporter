package com.modporter.rules.fabric1211toneoforge1211

import com.modporter.core.io.PhysicalFileIdentity
import com.modporter.core.io.PhysicalFileIdentity.DefaultSystemProbe
import com.modporter.core.io.PhysicalFileIdentity.SystemProbe
import com.modporter.core.io.PhysicalFileIdentity.WindowsHandleInfo
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.report.ReportGenerator
import com.modporter.rules.fabric1211toneoforge1211.Fabric1211ProjectFiles.Step
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric1211PublicationTest {
    @TempDir lateinit var temp: Path
    private val resources = "src/main/resources"
    private val mixin = "demo.mixins.json"
    private val config = """{"package":"example","refmap":"old.json"}"""

    private fun project(name: String, configName: String = mixin, extra: String = ""): Path {
        val root = temp.resolve(name)
        val res = Files.createDirectories(root.resolve(resources))
        res.resolve(mixin).writeText(config)
        res.resolve("fabric.mod.json").writeText(
            """{"id":"demo","version":"1","license":"MIT","mixins":["$configName"]}"""
        )
        root.resolve("build.gradle").writeText("mappings loom.officialMojangMappings()\n$extra\n")
        root.resolve("settings.gradle").writeText("rootProject.name='demo'\n")
        root.resolve("gradle.properties").writeText("maven_group=example\n")
        root.resolve("gradlew").writeText("#!/bin/sh\r\n")
        return root
    }

    private fun tree(root: Path) = Files.walk(root).use { paths ->
        paths.toList().associate { path ->
            root.relativize(path).toString() to when {
                Files.isSymbolicLink(path) -> "link:" + Files.readSymbolicLink(path)
                Files.isDirectory(path) -> "directory"
                else -> Files.isExecutable(path).toString() + ":" + path.readText()
            }
        }
    }

    private fun apply(root: Path, hook: (Step, Path) -> Unit = { _, _ -> }): PipelineResult {
        val sdk = FabricToNeoForge1211SdkContext(stagedPipeline = true, boundary = hook)
        return Pipeline(listOf(FabricToNeoForge1211MappingPass(sdk), FabricToNeoForge1211ApiPass(sdk),
            FabricToNeoForge1211GradlePass(sdk))).run(root)
    }

    private fun refused(root: Path, hook: (Step, Path) -> Unit = { _, _ -> }): PipelineResult {
        val before = tree(root)
        val result = apply(root, hook)
        assertTrue(result.passResults.any { it.refusals.isNotEmpty() }, result.toString())
        assertEquals(0, result.totalChanges)
        assertTrue(result.passResults.flatMap { it.ruleOutcomes() }.all {
            it.accepted == 0 && it.changes == 0 && it.hiddenChanges == 0
        })
        assertEquals(before, tree(root))
        return result
    }

    @Test
    fun confinesMixinAndQuotedSourceRoots() {
        val outside = Files.createDirectories(temp.resolve("shared")).resolve(mixin)
        outside.writeText(config)
        for ((index, path) in listOf("../../../../shared/$mixin", outside.toString(), "a/../$mixin",
            "C:/outside/$mixin", "a//$mixin", "..\\\\..\\\\shared\\\\$mixin").withIndex()) {
            refused(project("mixin-$index", path))
        }
        for ((index, path) in listOf("../shared", outside.parent.toString(), "src/../../shared", "Z:/other").withIndex()) {
            for (kind in listOf("java", "resources")) {
                refused(project("$kind-$index", extra = "sourceSets.main.$kind.srcDirs += ['$path']"))
            }
        }
        assertEquals(config, outside.readText())
    }

    @Test
    fun rejectsAliasedInputsAndOutputParents() {
        val outside = Files.createDirectories(temp.resolve("outside"))
        val external = outside.resolve(mixin)
        external.writeText(config)
        for (kind in listOf("symlink", "hardlink", "parent", "java", "linkRoot", "duplicate", "metadata")) {
            val root = project(kind)
            val res = root.resolve(resources)
            when (kind) {
                "symlink", "hardlink" -> {
                    Files.delete(res.resolve(mixin))
                    if (kind == "symlink") Files.createSymbolicLink(res.resolve(mixin), external)
                    else Files.createLink(res.resolve(mixin), external)
                }
                "parent" -> Files.createSymbolicLink(res.resolve("META-INF"), outside)
                "java" -> Files.createSymbolicLink(Files.createDirectories(root.resolve("src/main/java")).resolve("X.java"), external)
                "linkRoot" -> Files.createSymbolicLink(root.resolve("src/main/java"), outside)
                else -> Files.createDirectories(root.resolve("src/client/resources"))
                    .resolve(if (kind == "duplicate") mixin else "fabric.mod.json").writeText(config)
            }
            if (kind == "parent" || kind == "linkRoot") {
                val before = tree(root)
                val error = assertFailsWith<IllegalArgumentException> { apply(root) }
                assertTrue(error.message.orEmpty().contains("Expected an unlinked project directory"), error.message)
                assertEquals(before, tree(root))
                // Also exercise the backend's own staged publication defense directly.
                val sdk = FabricToNeoForge1211SdkContext(stagedPipeline = true)
                val directResults = try {
                    listOf(
                        FabricToNeoForge1211MappingPass(sdk).apply(root),
                        FabricToNeoForge1211ApiPass(sdk).apply(root),
                        FabricToNeoForge1211GradlePass(sdk).apply(root)
                    )
                } finally {
                    sdk.discard()
                }
                assertTrue(directResults.any { it.refusals.isNotEmpty() }, directResults.toString())
                assertEquals(0, directResults.sumOf { it.changeCount })
                assertTrue(directResults.flatMap { it.ruleOutcomes() }.all {
                    it.accepted == 0 && it.changes == 0 && it.hiddenChanges == 0
                })
                assertEquals(before, tree(root))
            } else {
                refused(root)
            }
        }
        assertEquals(config, external.readText())
        assertEquals(1L, Files.list(outside).use { it.count() })
    }

    @Test
    fun stableIdentityAllowsEditsButRejectsSameBytesInANewFile() {
        val root = project("physical")
        val file = root.resolve("gradle.properties")
        val replacement = Files.copy(file, temp.resolve("replacement"))
        val projectFiles = Fabric1211ProjectFiles(root)
        val original = projectFiles.read(file)
        assertFailsWith<FabricProjectProblem> {
            projectFiles.publish(mapOf(file to "maven_group=changed\n"), emptySet(), emptySet()) { step, _ ->
                if (step == Step.PREPARED) Files.move(replacement, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        }
        assertFalse(Files.exists(replacement))
        assertEquals(original, file.readText())
        val fresh = Fabric1211ProjectFiles(root)
        assertEquals(original, fresh.read(file))
        fresh.publish(mapOf(file to "maven_group=changed\n"), emptySet(), emptySet())
        assertEquals("maven_group=changed\n", file.readText())
    }

    @Test
    fun simulatedWindowsNullFileKeyCommitsAndRejectsSameBytesReplacement() {
        val root = project("win-ntfs").toRealPath()
        val file = root.resolve("gradle.properties")
        val nextId = java.util.concurrent.atomic.AtomicLong(10L)
        val assigned = mutableMapOf<Any, Long>()
        val probe = object : SystemProbe {
            override fun isWindowsFileSystem(path: Path): Boolean = true
            override fun toRealPath(path: Path): Path = DefaultSystemProbe.toRealPath(path)
            override fun readBasicAttributes(path: Path): BasicFileAttributes {
                val real = DefaultSystemProbe.readBasicAttributes(path)
                return object : BasicFileAttributes by real {
                    override fun fileKey(): Any? = null
                }
            }
            override fun unixLinkCount(path: Path): Long? = null
            override fun probeWindowsHandle(path: Path, expectedDirectory: Boolean): WindowsHandleInfo {
                val realKey = PhysicalFileIdentity.Default.requireEntry(path).key
                val id = assigned.getOrPut(realKey) { nextId.incrementAndGet() }
                return WindowsHandleInfo(
                    isDirectory = expectedDirectory,
                    isReparsePoint = false,
                    linkCount = 1,
                    volumeSerial = 0x7777L,
                    fileIdLow = id,
                    fileIdHigh = 0L,
                )
            }
        }
        val winIdentity = PhysicalFileIdentity(probe)
        val replacement = Files.copy(file, temp.resolve("win-replacement"))
        val projectFiles = Fabric1211ProjectFiles(root, winIdentity)
        val original = projectFiles.read(file)
        assertFailsWith<FabricProjectProblem> {
            projectFiles.publish(mapOf(file to "maven_group=win_changed\n"), emptySet(), emptySet()) { step, _ ->
                if (step == Step.PREPARED) Files.move(replacement, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        }
        assertEquals(original, file.readText())

        val fresh = Fabric1211ProjectFiles(root, winIdentity)
        assertEquals(original, fresh.read(file))
        fresh.publish(mapOf(file to "maven_group=win_changed\n"), emptySet(), emptySet())
        assertEquals("maven_group=win_changed\n", file.readText())
    }

    @Test
    fun secondWriteRollsBackContentsModesAndDirectories() {
        var count = 0
        refused(project("write")) { step, path ->
            if (step == Step.WRITE && ++count == 2) throw IOException("private $path")
        }
        assertEquals(2, count)
    }

    @Test
    fun finalDeleteAndPostInstallFaultsRestoreEntireTree() {
        for (point in listOf(Step.DELETE, Step.INSTALLED)) {
            var hit = false
            refused(project(point.name)) { step, path ->
                if (step == point && path.fileName.toString() == "fabric.mod.json") {
                    hit = true
                    throw IOException("late $path")
                }
            }
            assertTrue(hit)
        }
    }

    @Test
    fun failedRestoreRetainsRecoveryCopy() {
        val root = project("retained")
        val failure = assertFailsWith<IllegalStateException> {
            apply(root) { step, path ->
                if (step == Step.DELETE || step == Step.RESTORE && path.fileName.toString() == "gradlew") {
                    throw IOException("fault")
                }
            }
        }
        assertTrue(failure.cause!!.suppressed.isNotEmpty())
        val retained = Files.list(root).use { files -> files.toList().single { it.toString().endsWith(".bak") } }
        assertEquals("#!/bin/sh\r\n", retained.readText())
    }

    @Test
    fun rejectsChangedBytesIdentityAndLateLinks() {
        for (kind in listOf("bytes", "identity", "link", "new")) {
            val root = project(kind)
            val file = root.resolve("$resources/$mixin")
            val outside = temp.resolve("foreign-$kind")
            outside.writeText(config)
            val before = tree(root)
            val result = apply(root) { step, _ ->
                if (step == Step.PREPARED) when (kind) {
                    "bytes" -> file.writeText("other")
                    "identity" -> Files.move(outside, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    "link" -> {
                        Files.delete(file)
                        Files.createSymbolicLink(file, outside)
                    }
                    else -> root.resolve("gradle.properties").writeText("changed")
                }
            }
            assertTrue(result.totalErrors > 0)
            assertEquals(0, result.totalChanges)
            assertEquals(before["build.gradle"], tree(root)["build.gradle"])
            assertFalse(tree(root).keys.any { ".modporter-" in it })
            if (kind == "link") assertEquals(config, outside.readText())
        }
    }

    @Test
    fun lateVetoDiscardsEarlierAcceptedApiChanges() {
        val root = project("veto", extra = """dependencies {
            modImplementation "unknown.group:sample:1"
        }""")
        val file = Files.createDirectories(root.resolve("src/main/java")).resolve("Example.java")
        file.writeText("""
            import net.fabricmc.loader.api.FabricLoader;
            class Example { Object path() { return FabricLoader.getInstance().getGameDir(); } }
        """.trimIndent())
        val analysis = FabricToNeoForge1211ApiPass(FabricToNeoForge1211SdkContext()).analyze(root)
        assertTrue(analysis.changes.any { it.ruleId == "f2n.1211.api.fabric-loader-game-dir" }, analysis.toString())
        val blocked = refused(root)
        assertTrue(blocked.passResults.last().refusals.any { it.ruleId == "f2n.1211.gradle.refusal-unsupported-dependency" })
        root.resolve("build.gradle").writeText("mappings loom.officialMojangMappings()\n")
        val ok = apply(root)
        assertEquals(0, ok.totalErrors, ok.toString())
        assertEquals(1, ok.passResults.flatMap { it.changes }.count { it.ruleId == "f2n.1211.api.fabric-loader-game-dir" })
    }

    @Test
    fun disjointRootsRenderIdenticalSafeReports() {
        val reports = listOf("first-private", "elsewhere/second-private").mapIndexed { index, name ->
            val root = project(name)
            val file = root.resolve("$resources/$mixin")
            val raw = PassResult("fixture", listOf(Change(file, 3, "Edit", "token=CANARY_SECRET",
                "C:\\private\\CANARY_DRIVE", Confidence.MEDIUM, "change")),
                errors = listOf("I/O: /unrelated/CANARY_SDK/private"),
                refusals = listOf(RuleRefusal("refuse", file, 4, "Invalid file $file")))
            val safe = Fabric1211Reports.relative(root, raw)
            val fault = refused(root) { step, _ -> if (step == Step.DELETE) throw IOException("$root/CANARY_FAULT") }
            val result = PipelineResult(fault.passResults + safe, false)
            val md = temp.resolve("$index.md")
            val json = temp.resolve("$index.json")
            ReportGenerator().generate(result, md)
            ReportGenerator().generateRuleReport(result, json)
            val markdown = md.readText()
            val encoded = json.readText()
            // ReportGenerator renders native paths. JSON also escapes the Windows separator.
            val expected = Path.of(resources, mixin).toString()
            assertEquals("$resources/$mixin", expected.replace(java.io.File.separatorChar, '/'))
            assertTrue("- **$expected:3** - Edit" in markdown.lines())
            val passes = Json.parseToJsonElement(encoded).jsonObject.getValue("passes").jsonArray
            val fixture = passes.single { it.jsonObject.getValue("pass").jsonPrimitive.content == "fixture" }
            val decision = fixture.jsonObject.getValue("refusals").jsonArray.single().jsonObject
            assertEquals("refuse", decision.getValue("ruleId").jsonPrimitive.content)
            assertEquals("4", decision.getValue("line").jsonPrimitive.content)
            assertEquals(expected, decision.getValue("file").jsonPrimitive.content)
            listOf(markdown, encoded).onEach {
                assertFalse("CANARY" in it || name in it || temp.toString() in it)
                assertFalse(temp.toString().replace("\\", "\\\\") in it)
            }
        }
        assertEquals(reports.first(), reports.last())
    }
}
