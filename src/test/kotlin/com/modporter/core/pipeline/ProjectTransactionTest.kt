package com.modporter.core.pipeline

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProjectTransactionTest {
    @TempDir lateinit var temp: Path

    @Test fun concurrentEditSurvivesAndEarlierReplacementsRollBack() {
        val root = Files.createDirectory(temp.resolve("live"))
        for (name in listOf("a", "z")) Files.writeString(root.resolve(name), "original")
        assertFailsWith<ProjectRefusal> {
            ProjectTransaction(root, root, false).execute({}) { stage ->
                for (name in listOf("a", "z")) Files.writeString(stage.resolve(name), "converted")
                Files.writeString(root.resolve("z"), "external edit")
                PipelineResult(emptyList(), false)
            }
        }
        assertEquals("original", Files.readString(root.resolve("a")))
        assertEquals("external edit", Files.readString(root.resolve("z")))
    }

    @Test fun rollbackAfterEveryBackupAndPublicationMove() {
        val source = Files.createDirectory(temp.resolve("source"))
        val output = Files.createDirectory(temp.resolve("output"))
        for (name in listOf("a", "z")) Files.writeString(source.resolve(name), "old-$name")
        fun snapshot() = Files.walk(temp).use { tree ->
            tree.toList().associate { temp.relativize(it) to if (Files.isDirectory(it)) null else Files.readString(it) }
        }
        val before = snapshot()
        for ((target, count) in listOf(source to 5, output to 2, temp.resolve("new/out") to 1)) {
            for (stop in 1..count) {
                val transaction = ProjectTransaction(source, target, false) {
                    if (it == stop) throw IOException("injected after move $stop")
                }
                val error = assertFailsWith<IOException> {
                    transaction.execute({}) { stage ->
                        Files.writeString(stage.resolve("a"), "changed")
                        Files.writeString(Files.createDirectory(stage.resolve("nested")).resolve("b"), "new")
                        Files.writeString(stage.resolve("z"), "changed")
                        PipelineResult(emptyList(), false)
                    }
                }
                assertEquals("injected after move $stop", error.message)
                assertEquals(before, snapshot())
            }
        }
    }
}
