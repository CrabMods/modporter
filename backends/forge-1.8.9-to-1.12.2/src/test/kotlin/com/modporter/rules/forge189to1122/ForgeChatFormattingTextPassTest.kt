package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class ForgeChatFormattingTextPassTest {
    @TempDir lateinit var dir: Path

    @Test fun nativeStringsAndIdempotence() {
        val file = java("package unrelated;\nimport net.minecraft.util.EnumChatFormatting;\n" +
            "class Demo { String f(String s) { return EnumChatFormatting.RED + \"x\" + " +
            "EnumChatFormatting.BLUE.toString() + EnumChatFormatting.getTextWithoutFormattingCodes(s); } }\n")
        val pass = ForgeChatFormattingTextPass()
        assertEquals(4, pass.analyze(dir).changes.size)
        assertTrue(Files.readString(file).contains("util.EnumChatFormatting"))
        assertEquals(4, pass.apply(dir).changes.size)
        assertTrue(Files.readString(file).contains("import net.minecraft.util.text.TextFormatting;"))
        assertTrue(Files.readString(file).contains("TextFormatting.BLUE.toString()"))
        assertTrue(Files.readString(file).contains("TextFormatting.RED + \"x\""))
        assertEquals(0, pass.apply(dir).changes.size)
    }

    @Test fun enumEscapeLeavesWholeUnit() {
        val file = java("import net.minecraft.util.EnumChatFormatting;\n" +
            "class Demo { String s = EnumChatFormatting.RED + \"x\"; Object v = EnumChatFormatting.BLUE; }\n")
        unchanged(file)
    }

    @Test fun inheritedOrUnknownOwnerFailsClosed() {
        val file = java("import net.minecraft.util.EnumChatFormatting;\nclass Demo extends Parent { " +
            "String s = EnumChatFormatting.RED + \"x\"; }\n")
        unchanged(file)
        Files.writeString(dir.resolve("Parent.java"), "class Parent { static Object TextFormatting; }")
        unchanged(file)
    }

    @Test fun foreignOwnerAndCompetingTarget() {
        val file = java("import custom.EnumChatFormatting;\n" +
            "class Demo { String s = EnumChatFormatting.RED + \"x\"; }\n")
        unchanged(file)
        Files.writeString(file, "import net.minecraft.util.EnumChatFormatting;\nimport custom.TextFormatting;\n" +
            "class Demo { String s = EnumChatFormatting.RED + \"x\"; }\n")
        unchanged(file)
    }

    @Test fun preservesCrLfAndComments() {
        val file = java("import net.minecraft.util.EnumChatFormatting; // retained\r\n" +
            "class Demo { String s = /*a*/ EnumChatFormatting /*b*/.RED + \"x\"; }\r\n")
        assertEquals(2, ForgeChatFormattingTextPass().apply(dir).changes.size)
        assertEquals("import net.minecraft.util.text.TextFormatting; // retained\r\n" +
            "class Demo { String s = /*a*/ TextFormatting /*b*/.RED + \"x\"; }\r\n", Files.readString(file))
    }

    private fun java(text: String): Path = dir.resolve("Demo.java").also { Files.writeString(it, text) }
    private fun unchanged(file: Path) {
        val before = Files.readString(file)
        assertEquals(0, ForgeChatFormattingTextPass().apply(dir).changes.size)
        assertEquals(before, Files.readString(file))
    }
}
