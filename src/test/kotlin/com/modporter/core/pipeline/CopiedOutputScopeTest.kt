package com.modporter.core.pipeline

import com.modporter.registry.PipelineOptions
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CopiedOutputScopeTest {
    private fun inputs(temp: Path): Path {
        val source = Files.createDirectory(temp.resolve("source"))
        Files.writeString(source.resolve("A.java"), "original")
        return source
    }

    @Test
    fun remainsBoundToOneProjectAndOptionInstance(@TempDir temp: Path) {
        val src = inputs(temp)
        val out = temp.resolve("copy")
        val options = PipelineOptions()
        assertNull(options.copiedOutput)
        options.copyForPort(src, out).use {
            val lease = assertNotNull(options.copiedOutput)
            assertNull(options.copy().copiedOutput)
            assertFailsWith<AccessDeniedException> { lease.writeString(src.resolve("A.java"), "outside") }
            val later = Files.writeString(out.resolve("later"), "other")
            assertFailsWith<AccessDeniedException> { lease.writeString(later, "not copied") }
            assertEquals("other", Files.readString(later))
            lease.writeString(out.resolve("A.java"), "changed")
        }
        assertNull(options.copiedOutput)
        assertEquals("original", Files.readString(src.resolve("A.java")))
        assertEquals("changed", Files.readString(out.resolve("A.java")))
    }

    @Test
    fun expiredLeaseNeverFollowsAnOptionIntoANewCopy(@TempDir temp: Path) {
        val src = inputs(temp)
        val out = temp.resolve("first")
        val options = PipelineOptions()
        val old = options.copyForPort(src, out).use { assertNotNull(options.copiedOutput) }
        assertFailsWith<IllegalStateException> { old.writeString(out.resolve("A.java"), "stale") }
        val next = temp.resolve("second")
        options.copyForPort(src, next).use {
            assertFailsWith<IllegalStateException> { old.writeString(next.resolve("A.java"), "stale") }
            assertFailsWith<IllegalStateException> {
                old.replaceCopiedGroup(next, emptyMap()) { error("must not install") }
            }
            assertNotNull(options.copiedOutput).writeString(next.resolve("A.java"), "second")
        }
        assertEquals("original", Files.readString(out.resolve("A.java")))
        assertEquals("second", Files.readString(next.resolve("A.java")))
    }

    @Test
    fun failureAndNestedAcquisitionDoNotLeakTheScope(@TempDir temp: Path) {
        val src = inputs(temp)
        val out = temp.resolve("copy")
        val options = PipelineOptions()
        val failure = assertFailsWith<IllegalArgumentException> {
            options.copyForPort(src, out).use {
                val nested = temp.resolve("nested")
                assertFailsWith<IllegalStateException> { options.copyForPort(src, nested) }
                assertTrue(Files.notExists(nested))
                assertNotNull(options.copiedOutput).writeString(out.resolve("A.java"), "owned")
                throw IllegalArgumentException("intentional")
            }
        }
        assertEquals("intentional", failure.message)
        assertNull(options.copiedOutput)
        assertEquals("original", Files.readString(src.resolve("A.java")))
    }

    @Test
    fun bindingBeforeCopyUsesOnlyTheSameOptionsAndOutput(@TempDir temp: Path) {
        val src = inputs(temp)
        val out = temp.resolve("copy")
        val options = PipelineOptions()
        val early = options.bindCopiedOutput()
        val detached = options.copy().bindCopiedOutput()
        assertNull(early())
        options.copyForPort(src, out).use {
            val active = assertNotNull(early())
            assertTrue(active === options.copiedOutput)
            assertTrue(active === options.bindCopiedOutput()())
            assertNull(detached())
            assertNull(options.copy().bindCopiedOutput()())
            assertFailsWith<AccessDeniedException> { active.writeString(src.resolve("A.java"), "outside") }
            active.writeString(out.resolve("A.java"), "inside")
        }
        assertFailsWith<IllegalStateException> { early() }
        assertEquals("original", Files.readString(src.resolve("A.java")))
        assertEquals("inside", Files.readString(out.resolve("A.java")))
    }

    @Test
    fun anUnusedBindingCannotAttachToTheNextCopy(@TempDir temp: Path) {
        val src = inputs(temp)
        val options = PipelineOptions()
        val early = options.bindCopiedOutput()
        val first = temp.resolve("first")
        val late = options.copyForPort(src, first).use { options.bindCopiedOutput() }
        val next = temp.resolve("second")
        options.copyForPort(src, next).use {
            for (expired in listOf(early, late)) {
                assertFailsWith<IllegalStateException> { expired()?.writeString(next.resolve("A.java"), "stale") }
                assertFailsWith<IllegalStateException> {
                    expired()?.replaceCopiedGroup(next, emptyMap()) { error("must not install") }
                }
            }
            assertNotNull(options.copiedOutput).writeString(next.resolve("A.java"), "second")
        }
        assertEquals("original", Files.readString(first.resolve("A.java")))
        assertEquals("second", Files.readString(next.resolve("A.java")))
    }

    @Test
    fun aFailedCopyExpiresOnlyItsOwnBindings(@TempDir temp: Path) {
        val src = inputs(temp)
        val options = PipelineOptions()
        val failed = options.bindCopiedOutput()
        assertFailsWith<IllegalArgumentException> { options.copyForPort(src, src.resolve("inside")) }
        assertNull(options.copiedOutput)
        assertFailsWith<IllegalStateException> { failed() }
        val fresh = options.bindCopiedOutput()
        val out = temp.resolve("copy")
        options.copyForPort(src, out).use {
            val nested = temp.resolve("nested")
            assertFailsWith<IllegalStateException> { options.copyForPort(src, nested) }
            assertTrue(Files.notExists(nested))
            assertFailsWith<IllegalStateException> { failed() }
            assertNotNull(fresh()).writeString(out.resolve("A.java"), "fresh")
        }
        assertEquals("fresh", Files.readString(out.resolve("A.java")))
        assertEquals("original", Files.readString(src.resolve("A.java")))
    }

    @Test
    fun legacyDetachedWriteRemainsOrdinaryButDoesNotGrantALease(@TempDir temp: Path) {
        val options = PipelineOptions()
        val file = Files.writeString(temp.resolve("detached-existing.txt"), "before")
        options.portOutput.writeString(file, "after")
        assertEquals("after", Files.readString(file))
        assertNull(options.copiedOutput)
    }

    private fun outputAlias(temp: Path, shortName: String, directory: Path): Path =
        Files.createSymbolicLink(temp.resolve(shortName), directory.toAbsolutePath())

    @Test
    fun stableOutputAliasWritesTheCopiedFileWithoutLeasedGroupInstallation(@TempDir temp: Path) {
        val source = inputs(temp)
        val real = Files.createDirectory(temp.resolve("destination"))
        val alias = outputAlias(temp, "selected", real)
        val options = PipelineOptions()
        options.copyForPort(source, alias).use {
            val lease = assertNotNull(options.copiedOutput)
            val target = real.resolve("A.java")
            val beforeMode = Files.getPosixFilePermissions(target)
            lease.writeString(alias.resolve("A.java"), "edited")
            assertTrue(!lease.replaceCopiedGroup(real, mapOf(target to ("edited" to "later"))) {
                error("An alias never authorizes grouped permission installation")
            })
            assertEquals(beforeMode, Files.getPosixFilePermissions(target))
        }
        assertEquals("original", Files.readString(source.resolve("A.java")))
        assertEquals("edited", Files.readString(real.resolve("A.java")))
    }

    @Test
    fun aChangedOutputAliasNoLongerAuthorizesItsLease(@TempDir temp: Path) {
        val source = inputs(temp)
        val real = Files.createDirectory(temp.resolve("destination"))
        val other = Files.createDirectory(temp.resolve("other"))
        val otherFile = Files.writeString(other.resolve("A.java"), "different directory")
        val alias = outputAlias(temp, "selected", real)
        val options = PipelineOptions()
        options.copyForPort(source, alias).use {
            val lease = assertNotNull(options.copiedOutput)
            Files.delete(alias)
            outputAlias(temp, "selected", other)
            assertFailsWith<AccessDeniedException> { lease.writeString(real.resolve("A.java"), "not admitted") }
            assertFailsWith<AccessDeniedException> { lease.writeString(alias.resolve("A.java"), "not admitted") }
        }
        assertEquals("original", Files.readString(real.resolve("A.java")))
        assertEquals("different directory", Files.readString(otherFile))
    }

    @Test
    fun aReplacementDirectoryAtTheSameNameDoesNotInheritTheAliasLease(@TempDir temp: Path) {
        val source = inputs(temp)
        val real = Files.createDirectory(temp.resolve("destination"))
        val saved = temp.resolve("saved")
        val alias = outputAlias(temp, "selected", real)
        val options = PipelineOptions()
        options.copyForPort(source, alias).use {
            val lease = assertNotNull(options.copiedOutput)
            Files.move(real, saved)
            Files.createDirectory(real)
            Files.writeString(real.resolve("A.java"), "replacement directory")
            assertFailsWith<AccessDeniedException> { lease.writeString(alias.resolve("A.java"), "not admitted") }
        }
        assertEquals("original", Files.readString(saved.resolve("A.java")))
        assertEquals("replacement directory", Files.readString(real.resolve("A.java")))
    }

    @Test
    fun linkedChildrenInsideAnAliasAreNotOriginalOutputFiles(@TempDir temp: Path) {
        val source = inputs(temp)
        Files.writeString(Files.createDirectory(source.resolve("first")).resolve("A.java"), "first child")
        Files.writeString(Files.createDirectory(source.resolve("second")).resolve("A.java"), "second child")
        val real = Files.createDirectory(temp.resolve("destination"))
        val alias = outputAlias(temp, "selected", real)
        val options = PipelineOptions()
        options.copyForPort(source, alias).use {
            val lease = assertNotNull(options.copiedOutput)
            Files.move(real.resolve("first"), real.resolve("kept"))
            Files.createSymbolicLink(real.resolve("first"), real.resolve("second"))
            assertFailsWith<AccessDeniedException> { lease.writeString(alias.resolve("first/A.java"), "not admitted") }
        }
        assertEquals("first child", Files.readString(real.resolve("kept/A.java")))
        assertEquals("second child", Files.readString(real.resolve("second/A.java")))
    }

    @Test
    fun aMultiplyLinkedCopyDoesNotQualifyForAliasWriting(@TempDir temp: Path) {
        val source = inputs(temp)
        val real = Files.createDirectory(temp.resolve("destination"))
        val alias = outputAlias(temp, "selected", real)
        val options = PipelineOptions()
        options.copyForPort(source, alias).use {
            val lease = assertNotNull(options.copiedOutput)
            val secondName = Files.createLink(real.resolve("second-name.java"), real.resolve("A.java"))
            assertFailsWith<AccessDeniedException> { lease.writeString(alias.resolve("A.java"), "not admitted") }
            assertEquals("original", Files.readString(secondName))
        }
        assertEquals("original", Files.readString(real.resolve("A.java")))
    }

    @Test
    fun anExpiredAliasLeaseCannotWriteEvenWhileTheAliasStillExists(@TempDir temp: Path) {
        val source = inputs(temp)
        val real = Files.createDirectory(temp.resolve("destination"))
        val alias = outputAlias(temp, "selected", real)
        val options = PipelineOptions()
        val lease = options.copyForPort(source, alias).use { assertNotNull(options.copiedOutput) }
        assertFailsWith<IllegalStateException> { lease.writeString(alias.resolve("A.java"), "not admitted") }
        assertEquals("original", Files.readString(real.resolve("A.java")))
    }
}
