package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedScreenFontCohortPassTest {
    @TempDir lateinit var tmp:Path
    private fun rule():ForgeTypedPartialMathCohortPass {
        val env=System.getenv("MODPORTER_FORGE189_SCREENFONT_COHORT_INPUTS")
        assumeTrue(!env.isNullOrBlank())
        return ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(env)),screenFont=true)
    }
    private fun src(root:Path,text:String):Path =
        Files.writeString(Files.createDirectories(root.resolve("src/main/java")).resolve("Screen.java"),text)
    private val imports="import net.minecraft.client.gui.GuiScreen; import net.minecraft.client.gui.FontRenderer; "
    @Test fun exactProtectedReadKeepsNativeInvocation() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val s=imports+"class Screen extends GuiScreen { int labels(String s) { return this.fontRendererObj.drawString(s,5,4,3); } }"
        val p=src(root,s)
        val applied=pass.apply(root)
        assertEquals(1,applied.acceptedMatches.size,applied.toString())
        assertEquals(s.replace("fontRendererObj","fontRenderer"), Files.readString(p))
        assertTrue(pass.apply(root).changes.isEmpty())
    }
    @Test fun targetFieldShadowAndFieldWriteBothRemainUnchanged() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val hidden=imports+"class Screen extends GuiScreen { FontRenderer fontRenderer; Object labels() { return this.fontRendererObj; } }"
        val p=src(root,hidden)
        val shadow=pass.apply(root)
        assertTrue(shadow.errors.isNotEmpty())
        assertEquals(hidden,Files.readString(p))
        val write=imports+"class Screen extends GuiScreen { void assign(FontRenderer f){ this.fontRendererObj=f; } }"
        Files.writeString(p,write)
        val result=pass.apply(root)
        assertTrue(result.refusals.isNotEmpty())
        assertEquals(write,Files.readString(p))
    }
}
