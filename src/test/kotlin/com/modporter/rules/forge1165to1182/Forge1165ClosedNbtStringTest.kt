package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165ClosedNbtStringTest {
    @TempDir lateinit var temp: Path

    private fun rule(old: String = "old", reverse: Boolean = false): Forge1165ClosedNbtPass {
        val pins = listOf(old, "target").map { System.getProperty("modporter.forgeClosedNbtString.$it") }
        assumeTrue(pins.all { it != null }, "Pinned NBT String SDKs not configured")
        val paths = pins.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("string-proof")
        Files.writeString(marker, (listOf(Forge1165ClosedNbtPass.stringProfile) +
            (if (reverse) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165ClosedNbtPass(marker, stringsOnly = true)
    }

    private fun source(write: String = """tag.putString("Type", "Unicode\u0000\uD800");""",
                       read: String = """return tag.contains("Type",8)?tag.getString("Type"):tag.getString("missing");""",
                       input: String = ""): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.nbt.CompoundNBT;
            |class Proof {
            | static String str($input) {
            |  CompoundNBT tag=new CompoundNBT();
            |  $write
            |  $read
            | }
            |}
            |""".trimMargin())
        return p
    }

    @Test fun preservesLiteralUtf16AndTypedStringAccesses() {
        val p=source();val before=Files.readString(p);val pass=rule()
        assertEquals(setOf(Forge1165ClosedNbtPass.stringProfile),pass.registeredRuleIds)
        assertEquals(1,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(1,pass.apply(temp).acceptedMatches.size)
        val after=Files.readString(p)
        assertTrue("new net.minecraft.nbt.CompoundTag()" in after)
        assertTrue("""tag.putString("Type", "Unicode\u0000\uD800");""" in after)
        assertTrue("""tag.contains("Type",8)""" in after)
    }

    @Test fun officialEmptyAndMissingStringsKeepSameClosedContract() {
        val p=source(write="""tag.putString("", "");""", read="""return tag.getString("")+tag.getString("absent");""")
        assertEquals(1,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("CompoundNBT" !in Files.readString(p))
    }

    @Test fun rejectsNullDynamicAndModifiedUtfOverflowWithoutWrites() {
        val pass=rule()
        for(w in listOf("""tag.putString("Type", null);""", """tag.putString("Type", text);""",
            """tag.putString(null, "x");""","tag.putString(\"Type\", \""+ "\\u0000".repeat(32768) +"\");",
            "tag.putString(\""+ "x".repeat(65536) +"\", \"ok\");")) {
            val p=source(write=w,input="String text");val before=Files.readString(p)
            val result=pass.apply(temp)
            assertTrue(result.refusals.isNotEmpty())
            assertTrue(result.acceptedMatches.isEmpty())
            assertEquals(before,Files.readString(p))
        }
    }

    @Test fun rejectsObjectEscapeOtherTagDiscriminatorsAndWrongSdkRole() {
        val pass=rule()
        for(r in listOf("""return tag.contains("Type",3)?tag.getString("Type"):"";""",
            """java.util.Objects.requireNonNull(tag); return tag.getString("Type");""")) {
            val p=source(read=r);val before=Files.readString(p)
            assertTrue(pass.apply(temp).refusals.isNotEmpty())
            assertEquals(before,Files.readString(p))
        }
        val p=source();val before=Files.readString(p)
        assertTrue(rule(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}
