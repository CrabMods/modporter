package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ConfigBootstrapCleanupTest {
    @TempDir lateinit var scratch: Path

    @Test fun `rollback removes owned only and leaves concurrent foreign and replaced names`() {
        val dir=scratch.toRealPath().resolve("new-dir")
        val journal=ConfigBootstrapOwnedWrites()
        journal.createDirectory(dir)
        val owned=dir.resolve("generated.txt")
        val replaced=dir.resolve("replaced.txt")
        journal.createText(owned,"original")
        journal.createText(replaced,"first owner")
        val other=dir.resolve("external.txt")
        Files.writeString(other,"external")
        val replacement=Files.writeString(scratch.resolve("another-owner.txt"),"replacement")
        Files.move(replacement,replaced,REPLACE_EXISTING)
        val failure=IllegalStateException("simulated write failure")
        journal.rollback(failure)
        check(!Files.exists(owned))
        check(Files.readString(replaced)=="replacement" && Files.readString(other)=="external")
        check(failure.suppressed.isEmpty())
    }

    @Test fun `rollback does not descend into a replaced ancestor`() {
        val dir=scratch.toRealPath().resolve("new-dir")
        val nested=dir.resolve("source")
        val orphaned=dir.resolve("moved-owned")
        val foreign=Files.createDirectory(scratch.resolve("foreign"))
        val sentinel=Files.writeString(foreign.resolve("same.java"),"outside stage")
        val journal=ConfigBootstrapOwnedWrites()
        journal.createDirectory(dir)
        journal.createDirectory(nested)
        journal.createText(nested.resolve("same.java"),"old stage")
        Files.move(nested,orphaned)
        try {
            Files.createSymbolicLink(nested,foreign)
        } catch (e: Exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic-link creation unavailable: ${e.message}")
            return
        }
        journal.rollback(IllegalStateException())
        check(Files.isSymbolicLink(nested) && Files.readString(sentinel)=="outside stage")
        check(Files.readString(orphaned.resolve("same.java"))=="old stage")
    }
}
