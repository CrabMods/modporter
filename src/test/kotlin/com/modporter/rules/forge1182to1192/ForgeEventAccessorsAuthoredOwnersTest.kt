package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeEventAccessorsAuthoredOwnersTest {
    @TempDir lateinit var project: Path

    private fun write(relative: String, source: String): Path =
        project.resolve(relative).also { Files.createDirectories(it.parent); Files.writeString(it, source) }

    @Test fun unicodeOwnerInConventionalGeneratedRootsCannotBorrowNativeIdentity() {
        val original = """
            import net.minecraftforge.event.entity.EntityJoinWorldEvent;
            class Use { String read(EntityJoinWorldEvent e) { return e.getWorld(); } }
        """.trimIndent()
        val authored = """
            package net.minecraftforge.event.entity;
            public final class EntityJoinW\u006frldEvent {
                public String getWorld() { return "user"; }
            }
        """.trimIndent()
        val owner = write("src/generated/java/odd/directory/EntityJoinWorldEvent.java",authored)
        val usage = write("src/main/java/Use.java",original)
        val pass = ForgeEventAccessors()
        for (r in listOf(pass.analyze(project),pass.apply(project))) {
            assertTrue(r.changes.isEmpty())
            assertTrue(r.skipped.single().contains("authored source declares"))
        }
        assertEquals(original,Files.readString(usage))
        assertEquals(authored,Files.readString(owner))
    }

    @Test fun decoySimpleNameInDifferentPackageDoesNotStopStockRelocation() {
        write("src/main/java/decoy/EntityJoinWorldEvent.java","package decoy; public class EntityJoinWorldEvent {}")
        val usage = write("src/main/java/Use.java","""
            import net.minecraftforge.event.entity.EntityJoinWorldEvent;
            import net.minecraft.world.level.Level;
            class Use { Level read(EntityJoinWorldEvent e) { return e.getWorld(); } }
        """.trimIndent())
        val result = ForgeEventAccessors().apply(project)
        assertTrue(result.skipped.isEmpty())
        assertTrue(result.changes.isNotEmpty())
        assertTrue(Files.readString(usage).contains("EntityJoinLevelEvent e) { return e.getLevel();"))
    }
}
