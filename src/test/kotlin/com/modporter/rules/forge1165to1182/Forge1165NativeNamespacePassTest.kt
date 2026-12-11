package com.modporter.rules.forge1165to1182

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeNamespacePassTest {
    @TempDir lateinit var root: Path
    private fun nativeMove(from:Path,to:Path) {
        Files.move(from,to,ATOMIC_MOVE,REPLACE_EXISTING)
    }
    private fun two(): List<Forge1165NamespaceWriteback.Plan> = listOf("A","B").map { n ->
        val path=root.resolve("$n.java")
        val before="class $n { String s = \"before α\"; }\n"
        val after="class $n { String s = \"after α\"; }\n"
        Files.writeString(path,before)
        Forge1165NamespaceWriteback.Plan(path,before,after)
    }
    private fun current(): List<Path> = Files.list(root).use { it.sorted().toList() }

    @Test fun atomicReplacementPreservesExactBytesAndCleansStaging() {
        val plans=two()
        var verified=false
        val got=Forge1165NamespaceWriteback().publish(plans) {
            verified=true
            assertEquals(plans.map { it.before },plans.map { Files.readString(it.path) })
        }
        assertTrue(verified)
        assertTrue(got.errors.isEmpty())
        assertEquals(plans.map { it.path }.toSet(),got.written)
        assertEquals(plans.map { it.after },plans.map { Files.readString(it.path) })
        assertEquals(plans.map { it.path },current())
    }

    @Test fun secondWriteFailureRollsBackFirstAndCleansStaging() {
        val plans=two()
        var calls=0
        val got=Forge1165NamespaceWriteback { from,to ->
            if (++calls==2) throw IOException("ordinary second write failure")
            nativeMove(from,to)
        }.publish(plans) {}
        assertEquals(3,calls)
        assertTrue(got.written.isEmpty())
        assertEquals(listOf("ordinary second write failure"),got.errors)
        assertEquals(plans.map { it.before },plans.map { Files.readString(it.path) })
        assertEquals(plans.map { it.path },current())
    }

    @Test fun concurrentSourceEditIsNotOverwrittenAndBackupIsRetained() {
        val plans=two()
        var calls=0
        val got=Forge1165NamespaceWriteback { from,to ->
            if (++calls==2) {
                Files.writeString(plans[0].path,"concurrent external edit")
                throw IOException("second write failure")
            }
            nativeMove(from,to)
        }.publish(plans) {}
        assertTrue(got.written.isEmpty())
        assertEquals("concurrent external edit",Files.readString(plans[0].path))
        val backup=current().single { it.fileName.toString().endsWith(".backup") }
        assertEquals(plans[0].before,Files.readString(backup))
        assertTrue(got.errors.any { backup.toString() in it })
    }

    @Test fun rollbackFailureReportsTheRemainingActualChange() {
        val plans=two()
        var calls=0
        val got=Forge1165NamespaceWriteback { from,to ->
            if (++calls>=2) throw IOException("unavailable")
            nativeMove(from,to)
        }.publish(plans) {}
        assertEquals(setOf(plans[0].path),got.written)
        assertEquals(plans[0].after,Files.readString(plans[0].path))
        assertEquals(plans[1].before,Files.readString(plans[1].path))
        val backup=current().single { it.fileName.toString().endsWith(".backup") }
        assertEquals(plans[0].before,Files.readString(backup))
        assertTrue(got.errors.any { "Rollback failed" in it && backup.toString() in it })
    }

    private fun officialMarker(): Path {
        val pinKeys=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.namespace.$it") }
        assumeTrue(pinKeys.all { it!=null },"Explicitly supply the four producer inputs to run native namespace tests")
        return root.resolve("official.marker").also {
            Files.writeString(it,(listOf(Forge1165NativeNamespacePass.profile)+pinKeys).joinToString("\n",postfix="\n"))
        }.toRealPath()
    }
    @Test fun realNativeCohortPreservesWildcardAndStringAndStopsOnExtraSourceRoot() {
        val marker=officialMarker()
        val file=root.resolve("src/main/java/example/NativeShape.java")
        Files.createDirectories(file.parent)
        val raw="""
            package example;
            import net.minecraft.util.math.BlockPos;
            import java.util.*;
            final class NativeShape {
                java.util.List<BlockPos> pos = new ArrayList<>();
                String unchanged = "net.minecraft.util.math.BlockPos";
                int x() { return pos.get(0).getX(); }
            }
        """.trimIndent()+"\n"
        Files.writeString(file,raw)
        val pass=requireNotNull(Forge1165NativeNamespacePass.optIn(marker))
        val planned=pass.analyze(root)
        assertTrue(planned.errors.isEmpty())
        assertEquals(1,planned.changes.size)
        assertEquals(raw,Files.readString(file))
        val extra=root.resolve("src/generated/java/Extra.java")
        Files.createDirectories(extra.parent)
        Files.writeString(extra,"final class Extra {}\n")
        val refused=pass.apply(root)
        assertFalse(refused.errors.isEmpty())
        assertTrue(refused.changes.isEmpty())
        assertEquals(raw,Files.readString(file))
        Files.delete(extra)
        val applied=pass.apply(root)
        assertTrue(applied.errors.isEmpty())
        assertEquals(1,applied.changes.size)
        val after=Files.readString(file)
        assertTrue("java.util.List<net.minecraft.core.BlockPos>" in after)
        assertTrue("import java.util.*;" in after)
        assertTrue("unchanged = \"net.minecraft.util.math.BlockPos\"" in after)
    }
}
