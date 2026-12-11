package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedItemAnimationPassTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesExactReceiverIndexAndRhsAndIsIdempotent() {
        val pass = pass()
        val before = sample("""
            int i() { return 0; }
            void update(ItemStack[] a, ItemStack b) { a[i()].animationsToGo = b.animationsToGo; }
            float render(ItemStack a, float frame) { return (float) a.animationsToGo - frame; }
        """.trimIndent())
        val f = source(before)
        assertEquals(3, pass.analyze(root()).acceptedMatches.size)
        assertEquals(before, Files.readString(f))
        val result = pass.apply(root())
        assertEquals(3, result.acceptedMatches.size, result.toString())
        assertEquals(
            before.replace("a[i()].animationsToGo = b.animationsToGo","a[i()].setAnimationsToGo(b.getAnimationsToGo())")
                .replace("a.animationsToGo - frame","a.getAnimationsToGo() - frame"),
            Files.readString(f)
        )
        assertEquals(0, pass.apply(root()).changeCount)
    }

    @Test fun refusesHiddenConversionsCompoundUpdatesAndValueProducingAssignments() {
        val pass = pass()
        val cases = listOf(
            "int f(ItemStack a) { return a.animationsToGo++; }" to "Compound",
            "void f(ItemStack a) { a.animationsToGo += 2; }" to "Compound",
            "int f(ItemStack a) { return a.animationsToGo = 2; }" to "standalone",
            "void f(ItemStack a, Integer n) { a.animationsToGo = n; }" to "exact int RHS",
            "void f(ItemStack a) { for (; false; a.animationsToGo = 4) {} }" to "standalone"
        )
        for ((body, reason) in cases) {
            val before = sample(body.replace("; false;", "; System.nanoTime() == 0;"))
            val f = source(before)
            val r = pass.apply(root())
            assertTrue(r.refusals.any { reason in it.reason }, r.toString())
            assertEquals(before, Files.readString(f))
        }
    }

    @Test fun keepsCountAndEmptinessOutsideTheProfile() {
        val pass = pass()
        val count = sample("int f(ItemStack a) { return a.stackSize; }")
        val f = source(count)
        assertEquals(0, pass.apply(root()).changeCount)
        assertEquals(count, Files.readString(f))
        val mixed = sample("int f(ItemStack a) { return a.stackSize + a.animationsToGo; }")
        source(mixed)
        val r = pass.apply(root())
        assertTrue(r.errors.isNotEmpty(), r.toString())
        assertEquals(mixed, Files.readString(f))
    }

    @Test fun neverEditsSameFqnSourceShadowOrDistinctOwner() {
        val pass = pass()
        val before = sample("static class Other { int animationsToGo; } int f(Other x) { return x.animationsToGo; }")
        val f = source(before)
        assertEquals(0, pass.apply(root()).changeCount)
        assertEquals(before, Files.readString(f))
        val shadow = source("package net.minecraft.item; public final class ItemStack { public int animationsToGo; }",
            "net/minecraft/item/ItemStack.java")
        val user = sample("int f(ItemStack a) { return a.animationsToGo; }")
        source(user)
        assertEquals(0, pass.apply(root()).changeCount)
        assertEquals(user, Files.readString(f))
        assertTrue("public int animationsToGo" in Files.readString(shadow))
    }

    @Test fun refusesWrongSdkWithoutEditing() {
        val pass = pass(wrong = true)
        val before = sample("int f(ItemStack a) { return a.animationsToGo; }")
        val f = source(before)
        val r = pass.apply(root())
        assertTrue(r.errors.any { "pin mismatch" in it }, r.toString())
        assertEquals(before, Files.readString(f))
    }

    private fun sample(body: String) = "import net.minecraft.item.ItemStack; class Probe { $body }"
    private fun root() = temp.resolve("project")
    private fun source(text: String, rel: String = "Probe.java") = root().resolve("src/main/java").resolve(rel).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, text)
    }
    private fun pass(wrong: Boolean = false): ForgeTypedItemAnimationPass {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact authoritative SDKs required")
        val selector = temp.resolve("profile")
        Files.writeString(selector, "${ForgeTypedItemAnimationPass.profile}\n$old\n${if (wrong) old else target}\n")
        return ForgeTypedItemAnimationPass(selector)
    }
}

