package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165ClosedNbtNestedTest {
    @TempDir lateinit var temp: Path

    private fun rule(old: String = "old", reverse: Boolean = false): Forge1165ClosedNbtPass {
        val pins = listOf(old, "target").map { System.getProperty("modporter.forgeClosedNbtNested.$it") }
        assumeTrue(pins.all { it != null }, "Pinned nested NBT SDKs not configured")
        val paths = pins.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("nested-proof")
        Files.writeString(marker, (listOf(Forge1165ClosedNbtPass.nestedProfile) +
            (if (reverse) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165ClosedNbtPass(marker, stringsOnly = false, nestedOnly = true)
    }

    private fun source(link: String = """root.put("child", child);""",
                       use: String = """root.getCompound("child").putInt("mode", 5); return child.getInt("mode");"""): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.nbt.CompoundNBT;
            |class Proof {
            | static int childMode(int x) {
            |  final CompoundNBT root=new CompoundNBT();
            |  final CompoundNBT child=new CompoundNBT();
            |  child.putInt("mode", x);
            |  $link
            |  $use
            | }
            |}
            |""".trimMargin())
        return p
    }

    @Test fun preservesFreshChildAttachmentAndIndirectMutation() {
        val p=source();val before=Files.readString(p);val pass=rule()
        assertEquals(setOf(Forge1165ClosedNbtPass.nestedProfile),pass.registeredRuleIds)
        assertEquals(2,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(2,pass.apply(temp).acceptedMatches.size)
        val after=Files.readString(p)
        assertEquals(2,"new net.minecraft.nbt.CompoundTag()".toRegex(RegexOption.LITERAL).findAll(after).count())
        assertTrue("""root.put("child", child);""" in after)
        assertTrue("""root.getCompound("child").putInt("mode", 5)""" in after)
    }

    @Test fun officialSpellingPreservesMissingDetachedReads() {
        val p=source(use="""root.getCompound("unattached").putInt("mode", 5);
                            return root.getCompound("unattached").getInt("mode")+child.getInt("mode");""")
        assertEquals(2,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("""root.getCompound("unattached").getInt("mode")""" in Files.readString(p))
    }

    @Test fun refusesSharedDuplicateCycleNullAndReturnedOldChild() {
        val pass=rule()
        for (l in listOf(
            """root.put("child", child);root.put("shared", child);""",
            """root.put("child", child);child.put("cycle",root);""",
            """root.put("child", null);""",
            """Object prev=root.put("child", child);""",
            """root.put("child",child);root.putInt("child",2);"""
        )) {
            val p=source(link=l);val before=Files.readString(p);val r=pass.apply(temp)
            assertTrue(r.refusals.isNotEmpty())
            assertTrue(r.acceptedMatches.isEmpty())
            assertEquals(before,Files.readString(p))
        }
    }

    @Test fun refusesCallbacksAndWrongSdkRoles() {
        val p=source(use="""java.util.Objects.requireNonNull(root.getCompound("child")); return child.getInt("mode");""")
        val before=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertTrue(rule(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}
