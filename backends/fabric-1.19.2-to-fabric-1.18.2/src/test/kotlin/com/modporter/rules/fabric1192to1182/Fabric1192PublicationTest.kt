package com.modporter.rules.fabric1192to1182

import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Fabric1192PublicationTest {
    @TempDir lateinit var temp: Path

    private fun project(name: String, mixin: String, extra: String = ""): Path {
        val root = temp.resolve(name)
        val res = Files.createDirectories(root.resolve("src/main/resources"))
        Files.createDirectories(root.resolve("src/main/java"))
        root.resolve("build.gradle").writeText("""
            plugins { id 'fabric-loom' version '1.0-SNAPSHOT' }
            dependencies { mappings "net.fabricmc:yarn:1.19.2+build.28:v2" }
            $extra
        """.trimIndent())
        res.resolve("fabric.mod.json").writeText(
            """{"id":"example","mixins":[{"config":${JsonPrimitive(mixin)}}],"depends":{"minecraft":"~1.19.2"}}"""
        )
        res.resolve("inside.json").writeText("""{"compatibilityLevel":"JAVA_21","mixins":[]}""")
        return root
    }

    private fun migrate(root: Path, preview: Boolean): Int {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.19.2-to-fabric-1.18.2"))
        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        val context = MigrationEngine.context(plan, allowExperimental = true)
        return MigrationEngine.run(root, context, PipelineOptions(offline = true), dryRun = preview).totalErrors
    }

    private fun snapshot(root: Path) = Files.walk(root).use { paths ->
        paths.toList().associate { path ->
            root.relativize(path) to if (Files.isDirectory(path)) null else Files.readAllBytes(path).toList()
        }
    }

    @Test
    fun previewAndApplyRefuseExternalMixinAndGradleRootsWithoutOpeningSentinel() {
        val sentinel = temp.resolve("outside.json")
        val original = """{"compatibilityLevel":"JAVA_21"}"""
        sentinel.writeText(original)
        val outside = temp.resolve("external")
        Files.createDirectory(outside)
        outside.resolve("External.java").writeText("class External {}")
        val cases = listOf(
            sentinel.toString() to "",
            "../../../../outside.json" to "",
            """C:outside.json""" to "",
            """\\server\share\outside.json""" to "",
            "inside.json" to "sourceSets.main.java.srcDirs += ['${outside.toString().replace('\\', '/')}']",
            "inside.json" to "sourceSets.main.resources.srcDir('../external')",
            "inside.json" to "sourceSets { main { java { srcDir 'D:external' } } }",
        )
        for ((index, pair) in cases.withIndex()) {
            val root = project("refuse-$index", pair.first, pair.second)
            val before = snapshot(temp)
            assertFailsWith<InvalidProjectInput> {
                Fabric1192ProjectLayout.inspect(root) { path ->
                    assertTrue(path.startsWith(root) && path.normalize().startsWith(root))
                    path.readText()
                }
            }
            for (preview in listOf(true, false)) {
                assertTrue(migrate(root, preview) > 0)
                assertEquals(original, sentinel.readText())
                assertEquals(before, snapshot(temp))
            }
        }
    }

    @Test
    fun previewAndApplyPublishOnlyTheOwnedConfig() {
        val sentinel = temp.resolve("outside.json")
        sentinel.writeText("untouched")
        val root = project("normal", "inside.json", "sourceSets.main.java.srcDirs += ['src/extra/java']")
        val extra = Files.createDirectories(root.resolve("src/extra/java")).resolve("Extra.java")
        extra.writeText("import net.minecraft.text.Text; class Extra { Text m() { return Text.literal(\"x\"); } }")
        val before = snapshot(temp)
        assertEquals(0, migrate(root, true))
        assertEquals(before, snapshot(temp))
        assertEquals(0, migrate(root, false))
        assertTrue(root.resolve("src/main/resources/inside.json").readText().contains("JAVA_17"))
        assertTrue(extra.readText().contains("new LiteralText("))
        assertEquals("untouched", sentinel.readText())
    }

    @Test
    fun linksAreRejectedAtDiscoveryStagingAndAgainAtFlush() {
        val sentinel = temp.resolve("outside.json")
        sentinel.writeText("{}")
        val root = project("links", "alias.json")
        val link = root.resolve("src/main/resources/alias.json")
        val sdk = Fabric1192SdkContext()
        sdk.bindProject(root)
        sdk.stageWrite(link, "changed")
        Files.createSymbolicLink(link, sentinel)
        assertFailsWith<InvalidProjectInput> { sdk.stageWrite(sentinel, "changed") }
        assertFailsWith<InvalidProjectInput> { sdk.stageWrite(link, "changed") }
        assertFailsWith<InvalidProjectInput> { sdk.flushStagedWrites() }
        assertTrue(migrate(root, false) > 0)
        assertFailsWith<IllegalArgumentException> { migrate(root, true) }
        assertEquals("{}", sentinel.readText())
        assertTrue(Files.isSymbolicLink(link))
    }

    @Test
    fun linkedSourceDirectoryAndMixinAncestorBlockReadsAndPublication() {
        val external = Files.createDirectory(temp.resolve("outside"))
        external.resolve("config.json").writeText("""{"compatibilityLevel":"JAVA_21"}""")
        external.resolve("Outside.java").writeText("class Outside {}")
        val before = snapshot(external)
        for (mixin in listOf(true, false)) {
            val root = project("linked-$mixin", if (mixin) "alias/config.json" else "inside.json",
                if (mixin) "" else "sourceSets.main.java.srcDir('alias')")
            val parent = if (mixin) root.resolve("src/main/resources") else root
            Files.createSymbolicLink(parent.resolve("alias"), external)
            assertFailsWith<InvalidProjectInput> {
                Fabric1192ProjectLayout.inspect(root) {
                    assertFalse(it.toRealPath().startsWith(external))
                    it.readText()
                }
            }
            assertTrue(migrate(root, false) > 0)
            assertFailsWith<IllegalArgumentException> { migrate(root, true) }
            assertEquals(before, snapshot(external))
        }
    }

    @Test
    fun secondWriteFailureRestoresExactTreeAndNewDirectoriesInReverse() {
        for (failAt in listOf(2, 3)) {
            val root = Files.createDirectory(temp.resolve("rollback-$failAt"))
            val first = root.resolve("first")
            val last = root.resolve("last")
            Files.write(first, byteArrayOf(-1, 0, 13, 10))
            last.writeText("second original")
            val before = snapshot(root)
            val restored = mutableListOf<String>()
            var count = 0
            val sdk = Fabric1192SdkContext(beforeMove = { path, restore ->
                if (restore) restored.add(path.fileName.toString())
                else if (++count == failAt) {
                    assertEquals("changed", first.readText())
                    throw IOException("locked destination")
                }
            })
            sdk.bindProject(root)
            sdk.stageWrite(first, "changed")
            if (failAt == 3) sdk.stageWrite(root.resolve("new/sub/file"), "new")
            sdk.stageWrite(last, "changed")
            assertFailsWith<IOException> { sdk.flushStagedWrites() }
            assertEquals(if (failAt == 2) listOf("first") else listOf("file", "first"), restored)
            assertEquals(before, snapshot(root))
            assertTrue(sdk.hasPriorRefusal && sdk.stagedWrites.isEmpty())
        }
    }

    @Test
    fun failureAfterFinalMoveRestoresBothOriginals() {
        val root = Files.createDirectory(temp.resolve("final-move"))
        val one = root.resolve("one")
        val two = root.resolve("two")
        one.writeText("first")
        two.writeText("second")
        val before = snapshot(root)
        val sdk = Fabric1192SdkContext(afterMove = { path ->
            if (path == two) {
                assertEquals("changed", one.readText())
                assertEquals("changed", two.readText())
                throw IOException("after publication")
            }
        })
        sdk.bindProject(root)
        sdk.stageWrite(one, "changed")
        sdk.stageWrite(two, "changed")
        assertFailsWith<IOException> { sdk.flushStagedWrites() }
        assertEquals(before, snapshot(root))
    }

    @Test
    fun failedRestoreRetainsOriginalAndContinuesRollback() {
        val root = Files.createDirectory(temp.resolve("restore"))
        val sdk = Fabric1192SdkContext(beforeMove = { path, restore ->
            if (path.fileName.toString() == (if (restore) "second" else "third")) throw IOException("locked")
        })
        sdk.bindProject(root)
        for (name in listOf("first", "second", "third")) {
            root.resolve(name).writeText(name)
            sdk.stageWrite(root.resolve(name), "changed")
        }
        val failure = assertFailsWith<IOException> { sdk.flushStagedWrites() }
        assertTrue(failure.message.orEmpty().contains("Recovery retained"))
        val recovery = Files.list(root).use { it.filter { p -> Files.isDirectory(p) }.toList().single() }
        assertEquals("second", recovery.resolve("before/second").readText())
        assertEquals("first", root.resolve("first").readText())
        assertEquals("third", root.resolve("third").readText())
    }

    @Test
    fun successfulFlushCommitsAllFilesAndRemovesRecoveryTree() {
        val root = Files.createDirectory(temp.resolve("commit"))
        val sdk = Fabric1192SdkContext()
        sdk.bindProject(root)
        root.resolve("one").writeText("before")
        sdk.stageWrite(root.resolve("one"), "first")
        sdk.stageWrite(root.resolve("sub/two"), "second")
        sdk.flushStagedWrites()
        assertEquals("first", root.resolve("one").readText())
        assertEquals("second", root.resolve("sub/two").readText())
        assertEquals(4, snapshot(root).size)
        assertFalse(sdk.hasPriorRefusal)
        assertTrue(sdk.stagedWrites.isEmpty())
    }
}
