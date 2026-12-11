package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ExactFloatWrapTest {
    @TempDir lateinit var root: Path

    private val sourceName = "net.minecraft.util.math.MathHelper"
    private fun run(mode: String, source: String, reverse: Boolean = false): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val old = System.getProperty("modporter.exactFloatWrap.source")
        val target = System.getProperty("modporter.exactFloatWrap.target")
        assumeTrue(old != null && target != null, "Requires two pinned stock Forge SDKs")
        val project = Files.createDirectory(root.resolve(mode))
        val f = project.resolve("src/main/java/proof/Main.java")
        Files.createDirectories(f.parent)
        Files.writeString(f, source)
        val marker = root.resolve("$mode.marker")
        val inputs = if (reverse) "$target\n$old" else "$old\n$target"
        Files.writeString(marker, "${Forge1165PlainFloatLerpPass.floatWrapProfile}\n$inputs\n")
        return f to Forge1165PlainFloatLerpPass(marker, exactFloatWrap = true).apply(project)
    }

    private fun wrap(body: String) = "package proof; import $sourceName; class Main { $body }"

    @Test fun preservesFloatOperandEvaluation() {
        val ab = "int calls; float one(float x){++calls;return x;} float invoke(float v){return MathHelper.wrapDegrees(one(v));}"
        val (file, result) = run("positive", wrap(ab))
        assertEquals(1, result.changes.size)
        assertTrue(result.errors.isEmpty())
        assertTrue(result.skipped.isEmpty())
        assertTrue(Files.readString(file).contains("net.minecraft.util.Mth.wrapDegrees(one(v))"))
    }

    @Test fun otherPrimitiveAndBoxedBindingsAreHeld() {
        for ((name, body) in listOf("int" to "int f(int i){return MathHelper.wrapDegrees(i);}",
            "boxed" to "double f(Double i){return MathHelper.wrapDegrees(i);}")) {
            val before = wrap(body)
            val (file, result) = run(name, before)
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.isNotEmpty())
            assertEquals(before, Files.readString(file))
        }
    }

    @Test fun mixedCohortIsAtomic() {
        val before = wrap("float f(float x){return MathHelper.wrapDegrees(x);} long g(long x){return MathHelper.wrapDegrees(x);}")
        val (file, result) = run("mixed", before)
        assertTrue(result.skipped.isNotEmpty())
        assertTrue(result.changes.isEmpty())
        assertEquals(before, Files.readString(file))
    }

    @Test fun inverseRolesCannotWrite() {
        val before = wrap("float f(float x){return MathHelper.wrapDegrees(x);}")
        val (file, result) = run("inverse", before, reverse = true)
        assertTrue(result.errors.isNotEmpty())
        assertTrue(result.changes.isEmpty())
        assertEquals(before, Files.readString(file))
    }
}
