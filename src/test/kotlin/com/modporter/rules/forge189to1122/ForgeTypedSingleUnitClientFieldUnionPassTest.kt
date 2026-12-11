package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedSingleUnitClientFieldUnionPassTest {
    @TempDir lateinit var temp: Path

    @Test fun separateNativeFieldOwnersAreCommittedTogether() {
        val root=temp.resolve("joint")
        val old="""
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiButton;
            class Probe {
                int x(Minecraft mc,GuiButton b) { return mc.thePlayer==null ? b.xPosition : b.yPosition; }
            }
        """.trimIndent()
        val file=source(root,"Probe",old)
        val pass=pass()
        assertEquals(3,pass.analyze(root).acceptedMatches.size)
        assertEquals(old,Files.readString(file))
        assertEquals(3,pass.apply(root).acceptedMatches.size)
        assertEquals(old.replace("mc.thePlayer","mc.player").replace("b.xPosition","b.x")
            .replace("b.yPosition","b.y"),Files.readString(file))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun moreThanOneEditedJavaFileRefusesWithoutAnyEdits() {
        val root=temp.resolve("multi")
        val one="class Players { Object f(net.minecraft.client.Minecraft x){return x.thePlayer;} }"
        val two="class Coordinates { int f(net.minecraft.inventory.Slot x){return x.xDisplayPosition;} }"
        val first=source(root,"Players",one)
        val second=source(root,"Coordinates",two)
        val pass=pass()
        assertEquals(2,pass.analyze(root).acceptedMatches.size)
        val result=pass.apply(root)
        assertEquals(0,result.changeCount)
        assertTrue(result.errors.isNotEmpty())
        assertEquals(one,Files.readString(first))
        assertEquals(two,Files.readString(second))
    }

    private fun source(root:Path,name:String,text:String):Path =
        root.resolve("src/main/java/$name.java").also { file ->
            Files.createDirectories(file.parent)
            Files.writeString(file,text)
        }

    private fun pass():ForgeTypedSingleUnitClientFieldUnionPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_CLIENT_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact compiler SDKs required")
        val selector=temp.resolve("selector")
        Files.writeString(selector,"${ForgeTypedSingleUnitClientFieldUnionPass.profile}\n$old\n$target\n")
        return ForgeTypedSingleUnitClientFieldUnionPass(selector)
    }
}
