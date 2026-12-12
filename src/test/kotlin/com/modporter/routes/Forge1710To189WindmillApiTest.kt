package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189WindmillApiPass
import java.nio.file.Path
import java.security.MessageDigest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1710To189WindmillApiTest {
    @TempDir lateinit var root: Path

    @Test fun allFilesAreValidatedBeforeAnyWrites() {
        val project = root.resolve("project")
        val inputs = root.resolve("target")
        val marker = project.resolve("src/main/java/com/piepenguin/rfwindmill/RFWindmill.java")
        marker.parent.createDirectories()
        marker.writeText("class RFWindmill {}")
        val paths = listOf("cofh/api/A.java", "buildcraft/api/tools/B.java")
        fun file(path: String) = project.resolve("src/api/java/$path")
        fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val pins = paths.map { path ->
            file(path).parent.createDirectories()
            file(path).writeText("source:$path")
            inputs.resolve(path).parent.createDirectories()
            inputs.resolve(path).writeText("target:$path")
            Forge1710To189WindmillApiPass.Pin(path, digest("source:$path"), digest("target:$path"))
        }
        val missing = Forge1710To189WindmillApiPass(null, pins)
        assertEquals(2, missing.apply(project).errors.size)
        assertTrue(missing.apply(root).errors.isEmpty())

        val pass = Forge1710To189WindmillApiPass(inputs, pins)
        val preview = pass.analyze(project)
        assertEquals(2, preview.changes.size)
        inputs.resolve(paths.last()).writeText("tampered")
        assertTrue(pass.apply(project).errors.single().contains("SHA-256 mismatch"))
        assertEquals("source:${paths.first()}", file(paths.first()).readText())
        inputs.resolve(paths.last()).writeText("target:${paths.last()}")
        assertEquals(preview.changes, pass.apply(project).changes)
        for (path in paths) assertEquals("target:$path", file(path).readText())
        assertTrue(missing.apply(project).let { it.errors.isEmpty() && it.changes.isEmpty() })
    }
}
