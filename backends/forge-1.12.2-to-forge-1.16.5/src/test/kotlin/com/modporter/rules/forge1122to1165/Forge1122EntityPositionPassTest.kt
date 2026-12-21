package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122EntityPositionPassTest {
    @TempDir lateinit var project: Path

    private fun pins(): Pair<String, String> {
        val old = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV)
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank())
        return checkNotNull(old) to checkNotNull(target)
    }

    private fun fixture(): Pair<Path, String> {
        val path = Files.createDirectories(project.resolve("src/main/java")).resolve("A.java")
        val sample = "import net.minecraft.entity.Entity;\r\n" +
            "import net.minecraft.entity.player.EntityPlayer;\r\n" +
            "class A {\r\n" +
            "\tdouble read(Entity e) { String s = \"☃😀\"; return e.posX; }\r\n" +
            "\tdouble other(EntityPlayer e) { return e.posZ; }\r\n" +
            "\tvoid write(Entity e) { e.posY += 1; }\r\n" +
            "}\r\n"
        Files.writeString(path, sample)
        return path to sample
    }

    @Test fun dryRunAndTokenOnlyApplyWithUnprovedTargetAndWritePreserved() {
        val (old, target) = pins()
        val (path, sample) = fixture()
        val pass = Forge1122EntityPositionPass(old, null, target)
        val dry = pass.analyze(project)
        assertTrue(dry.errors.isEmpty(), dry.errors.toString())
        assertEquals(1, dry.changeCount)
        assertEquals(sample, Files.readString(path))
        assertTrue(dry.skipped.any { "mutation" in it })
        assertTrue(dry.skipped.any { "no proved target" in it })
        val wrote = pass.apply(project)
        assertTrue(wrote.errors.isEmpty(), wrote.errors.toString())
        assertEquals(sample.replace("e.posX", "e.getPosX()"), Files.readString(path))
    }

    @Test fun malformedLaterFileCannotPartiallyApplyEarlierFile() {
        val (old, target) = pins()
        val (path, sample) = fixture()
        val malformed = byteArrayOf(0xC3.toByte(), 0x28)
        val b = path.resolveSibling("B.java")
        Files.write(b, malformed)
        val pass = Forge1122EntityPositionPass(old, null, target)
        val result = pass.apply(project)
        assertTrue(result.errors.isNotEmpty())
        assertEquals(0, result.changeCount)
        assertEquals(sample, Files.readString(path))
        assertContentEquals(malformed, Files.readAllBytes(b))
    }
}
