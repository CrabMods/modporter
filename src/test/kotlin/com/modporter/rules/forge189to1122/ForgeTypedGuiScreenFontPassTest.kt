package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedGuiScreenFontPassTest {
    @TempDir lateinit var temp: Path

    @Test fun movesOnlyAnExplicitNativeReadInOneCohort() {
        val (p, r) = setup()
        val before = """
            package east;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.gui.FontRenderer;
            final class A extends GuiScreen {
                static class Own { FontRenderer fontRendererObj; }
                FontRenderer nativeRead() { return this.fontRendererObj; }
                FontRenderer unrelated(Own own) { return own.fontRendererObj; }
            }
        """.trimIndent()
        val source = write(r, "east", before)
        val result = p.apply(r)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.acceptedMatches.size)
        assertEquals(before.replace("this.fontRendererObj", "this.fontRenderer"), Files.readString(source))
    }

    @Test fun preservesProtectedSuperAssignmentAndAssignmentValueInIndependentCohort() {
        val (p, r) = setup()
        val before = """
            package west;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.gui.FontRenderer;
            final class A extends GuiScreen {
                FontRenderer swap(FontRenderer value) { return super.fontRendererObj = value; }
            }
        """.trimIndent()
        val source = write(r, "west", before)
        val result = p.apply(r)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.acceptedMatches.size)
        assertEquals(before.replace("super.fontRendererObj", "super.fontRenderer"), Files.readString(source))
    }

    @Test fun doesNotBindToAuthorTargetShadowOrBareReads() {
        val (p,r) = setup()
        val template = "package held; import net.minecraft.client.gui.GuiScreen; import net.minecraft.client.gui.FontRenderer; " +
            "class A extends GuiScreen { FontRenderer fontRenderer; Object read(){return TOKEN;} }"
        for ((token, reason) in listOf("this.fontRendererObj" to "owner/descriptor", "fontRendererObj" to "explicit instance receiver")) {
            val before = template.replace("TOKEN",token)
            val source = write(r, "held", before)
            val result = p.apply(r)
            assertEquals(0, result.changeCount, result.toString())
            assertTrue(result.refusals.any { reason in it.reason }, result.toString())
            assertEquals(before, Files.readString(source))
        }
    }

    private fun setup(): Pair<ForgeTypedGuiScreenFontPass, Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named client SDKs not configured")
        val selector = temp.resolve("input")
        Files.writeString(selector, "${ForgeTypedGuiScreenFontPass.profile}\n$old\n$target\n")
        return ForgeTypedGuiScreenFontPass(selector) to temp.resolve("project").toAbsolutePath()
    }

    private fun write(root: Path, pkg: String, source: String): Path =
        root.resolve("src/main/java/$pkg/A.java").also {
            Files.createDirectories(it.parent)
            Files.writeString(it, source)
        }
}
