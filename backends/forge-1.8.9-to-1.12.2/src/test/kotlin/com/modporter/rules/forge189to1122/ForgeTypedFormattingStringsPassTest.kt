package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedFormattingStringsPassTest {
    @TempDir lateinit var temp: Path

    @Test fun stripAndDirectStringConcatenationPreserveEveryOtherToken() {
        val old = """
            import net.minecraft.util.EnumChatFormatting;
            final class Host {
                String run(String s) {
                    return EnumChatFormatting.DARK_GREEN + EnumChatFormatting.getTextWithoutFormattingCodes(s);
                }
            }
        """.trimIndent()
        val (p,f)=source(old)
        val pass=pass()
        assertEquals(2,pass.analyze(p).acceptedMatches.size)
        assertEquals(old, Files.readString(f))
        assertEquals(2,pass.apply(p).acceptedMatches.size)
        assertEquals(old.replace("net.minecraft.util.EnumChatFormatting","net.minecraft.util.text.TextFormatting")
            .replace("EnumChatFormatting","TextFormatting"), Files.readString(f))
        assertEquals(0,pass.apply(p).changeCount)
    }

    @Test fun openNominalIdentityCannotAccompanyAStringRewrite() {
        val old = """
            import net.minecraft.util.EnumChatFormatting;
            final class Host {
                public EnumChatFormatting escape(){return EnumChatFormatting.RED;}
                String run(String s){return EnumChatFormatting.getTextWithoutFormattingCodes(s);}
            }
        """.trimIndent()
        val (p,f)=source(old)
        val out=pass().apply(p)
        assertEquals(0,out.changeCount)
        assertTrue(out.refusals.isNotEmpty())
        assertEquals(old,Files.readString(f))
    }

    @Test fun nonTypeStaticReceiverIsNotDiscarded() {
        val old = """
            import net.minecraft.util.EnumChatFormatting;
            final class Host {
                EnumChatFormatting side(){throw new IllegalStateException();}
                String run(String s){return side().getTextWithoutFormattingCodes(s);}
            }
        """.trimIndent()
        val (p,f)=source(old)
        val out=pass().apply(p)
        assertEquals(0,out.changeCount)
        assertTrue(out.refusals.single().toString().contains("evaluated qualifiers"))
        assertEquals(old,Files.readString(f))
    }

    @Test fun foreignNameIsNotAStockEnum() {
        val old = """
            final class Host {
                enum EnumChatFormatting { RED }
                String run(String s){return EnumChatFormatting.RED + s;}
            }
        """.trimIndent()
        val (p,f)=source(old)
        val out=pass().apply(p)
        assertEquals(0,out.changeCount)
        assertTrue(out.refusals.isEmpty())
        assertEquals(old,Files.readString(f))
    }

    private fun source(text:String):Pair<Path,Path> {
        val root=temp.resolve("scope")
        val file=root.resolve("src/main/java/Host.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return root to file
    }

    private fun pass():ForgeTypedFormattingStringsPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedFormattingStringsPass.profile}\n$old\n$target\n")
        return ForgeTypedFormattingStringsPass(selector)
    }
}
