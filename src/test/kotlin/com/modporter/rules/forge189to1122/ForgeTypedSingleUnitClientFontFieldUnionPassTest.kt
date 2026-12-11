package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedSingleUnitClientFontFieldUnionPassTest {
    @TempDir lateinit var temp: Path

    @Test fun theTwoNativeFontOwnersStayDistinctInOneChangedUnit() {
        val (root,file,before)=program("both","")
        val pass=pass("both")
        assertEquals(4,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(file))
        assertEquals(4,pass.apply(root).acceptedMatches.size)
        assertEquals(before.replace("client.thePlayer","client.player")
            .replace("fontRendererObj","fontRenderer").replace("button.xPosition","button.x"),Files.readString(file))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun targetOnlyAuthorFontShadowPreventsEveryEdit() {
        val (root,file,before)=program("shadow","FontRenderer fontRenderer;")
        val result=pass("shadow").apply(root)
        assertEquals(0,result.changeCount)
        assertTrue(result.refusals.isNotEmpty())
        assertEquals(before,Files.readString(file))
    }

    private fun program(tag:String,shadow:String):Triple<Path,Path,String> {
        val root=temp.resolve(tag)
        val file=root.resolve("src/main/java/Probe.java")
        val text="""
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.gui.GuiButton;
            import net.minecraft.client.gui.FontRenderer;
            class Probe extends GuiScreen {
                $shadow
                FontRenderer choose(Minecraft client, GuiButton button) {
                    return client.thePlayer == null || button.xPosition < 0 ? this.fontRendererObj : client.fontRendererObj;
                }
            }
        """.trimIndent()
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return Triple(root,file,text)
    }

    private fun pass(name:String):ForgeTypedSingleUnitClientFontFieldUnionPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_CLIENT_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact compiler SDKs required")
        val selector=temp.resolve("$name.profile")
        Files.writeString(selector,"${ForgeTypedSingleUnitClientFontFieldUnionPass.profile}\n$old\n$target\n")
        return ForgeTypedSingleUnitClientFontFieldUnionPass(selector)
    }
}
