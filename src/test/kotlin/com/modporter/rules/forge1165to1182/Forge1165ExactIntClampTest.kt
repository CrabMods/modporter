package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ExactIntClampTest {
    @TempDir lateinit var root: Path

    private val sourceName = "net.minecraft.util.math.MathHelper"
    private fun run(mode: String, source: String, reverse: Boolean = false): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val old = System.getProperty("modporter.exactIntClamp.source")
        val target = System.getProperty("modporter.exactIntClamp.target")
        assumeTrue(old != null && target != null, "Requires two pinned stock Forge SDKs")
        val project = Files.createDirectory(root.resolve(mode))
        val f = project.resolve("src/main/java/proof/Main.java")
        Files.createDirectories(f.parent)
        Files.writeString(f, source)
        val marker = root.resolve("$mode.marker")
        val inputs = if (reverse) "$target\n$old" else "$old\n$target"
        Files.writeString(marker, "${Forge1165PlainFloatLerpPass.intClampProfile}\n$inputs\n")
        return f to Forge1165PlainFloatLerpPass(marker, exactIntClamp = true).apply(project)
    }

    private fun wrap(body: String) = "package proof; import $sourceName; class Main { $body }"

    @Test fun exactIntsKeepOrderAndSideEffects() {
        val ab = "int calls; int one(int x){++calls;return x;} int invoke(int v){return MathHelper.clamp(one(v),one(7),one(-4));}"
        val (file, result) = run("positive", wrap(ab))
        assertEquals(1, result.changes.size)
        assertTrue(result.errors.isEmpty())
        assertTrue(result.skipped.isEmpty())
        assertTrue(Files.readString(file).contains("net.minecraft.util.Mth.clamp(one(v),one(7),one(-4))"))
    }

    @Test fun byteAndBoxedBindingsAreHeld() {
        for ((name, body) in listOf("byte" to "int f(byte i){return MathHelper.clamp(i,(byte)0,(byte)4);}",
            "boxed" to "int f(Integer i){return MathHelper.clamp(i,0,4);}")) {
            val before = wrap(body)
            val (file, result) = run(name, before)
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.isNotEmpty())
            assertEquals(before, Files.readString(file))
        }
    }

    @Test fun mixedCohortIsAtomic() {
        val before = wrap("int f(int x){return MathHelper.clamp(x,0,7);} long g(long x){return MathHelper.clamp(x,0L,7L);}")
        val (file, result) = run("mixed", before)
        assertTrue(result.skipped.isNotEmpty())
        assertTrue(result.changes.isEmpty())
        assertEquals(before, Files.readString(file))
    }

    @Test fun inverseRolesCannotWrite() {
        val before = wrap("int f(int x){return MathHelper.clamp(x,0,7);}")
        val (file, result) = run("inverse", before, reverse = true)
        assertTrue(result.errors.isNotEmpty())
        assertTrue(result.changes.isEmpty())
        assertEquals(before, Files.readString(file))
    }
}
