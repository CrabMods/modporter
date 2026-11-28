package com.modporter.core.pipeline

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProjectCopyTest {
    @Test
    fun `a destination reached through an alias of the source is refused`(@TempDir temp: Path) {
        val source = temp.resolve("source").createDirectory()
        source.resolve("build.gradle").writeText("")
        val sourceAlias = if (source.fileSystem.separator == "\\") {
            temp.resolve("source.")
        } else {
            try {
                Files.createSymbolicLink(temp.resolve("source-alias"), source)
            } catch (unsupported: UnsupportedOperationException) {
                Assumptions.abort<Path>(unsupported.toString())
            } catch (unavailable: IOException) {
                Assumptions.abort<Path>(unavailable.toString())
            }
        }
        assertTrue(Files.isSameFile(source, sourceAlias))

        assertFailsWith<IllegalArgumentException> {
            ProjectCopy.copy(source, sourceAlias.resolve("nested/output"))
        }
        assertFalse(source.resolve("nested").exists())
    }
}
