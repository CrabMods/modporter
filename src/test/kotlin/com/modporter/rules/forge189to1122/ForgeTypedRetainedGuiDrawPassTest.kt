package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedRetainedGuiDrawPassTest {
    @TempDir lateinit var temp: Path

    @Test fun addsNativeOverrideAndRetainsAnnotatedOldAuthorBody() {
        val (pass,root)=setup()
        val body="{ if(client!=null) throw new AssertionError(); this.displayString = x + \":\" + y; }"
        val src=queue(root,"first",fixture("@Override ",body))
        val result=pass.apply(root)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(1,result.acceptedMatches.size)
        val output=Files.readString(src)
        assertTrue("public void drawButton(Minecraft client,int x,int y) $body" in output)
        assertTrue("public void drawButton(net.minecraft.client.Minecraft legacyClient, int legacyMouseX, int legacyMouseY, float nativePartialTick)" in output)
        assertTrue("this.drawButton(legacyClient, legacyMouseX, legacyMouseY);" in output)
    }

    @Test fun retainsUnannotatedClosedCallbackAndOtherAuthorOverload() {
        val (pass,root)=setup()
        val old=fixture("","{ note(x + y); }","public void note(int score) {}")
        val src=queue(root,"second",old)
        val result=pass.apply(root)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(1,result.acceptedMatches.size)
        val output=Files.readString(src)
        assertTrue("public void drawButton(Minecraft client,int x,int y) { note(x + y); }" in output)
        assertTrue("public void note(int score) {}" in output)
    }

    @Test fun holdsOpenReceiverNativeSuperAndCollisionBeforeEditing() {
        val (pass,root)=setup()
        for ((source, explanation) in listOf(
            fixture("","{ }").replace("private static final","public static") to "closed private static final",
            fixture("","{ super.drawButton(client,x,y); }") to "separate partial-tick migration",
            fixture("","{ }","public void drawButton(Minecraft c,int a,int b,float f) {}") to "no four-argument",
            fixture("","{ drawButton(client,x,y,0.25F); }","public void drawButton(Minecraft c,int a,int b,Object f) {}") to "no four-argument",
            fixture("","{ }","public void drawButton(Object... args) {}") to "variadic author overload",
            fixture("","{ }").replace("final class Sample {",
                "final class Sample { interface Callback { void draw(Minecraft c,int a,int b); } Callback observe(Closed b){return b::drawButton;} ") to "cohort drawButton member reference"
        )) {
            val src=queue(root,"third",source)
            val result=pass.apply(root)
            assertTrue(result.refusals.any { explanation in it.reason },result.toString())
            assertEquals(0,result.changeCount)
            assertEquals(source,Files.readString(src))
        }
    }

    private fun fixture(a:String,body:String,extra:String=""):String=
        """
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.GuiButton;
        final class Sample {
            private static final class Closed extends GuiButton {
                Closed(){super(3,4,5,6,7,"panel");}
                ${a}public void drawButton(Minecraft client,int x,int y) $body
                $extra
            }
        }
        """.trimIndent()
    private fun queue(root:Path,folder:String,source:String):Path=root.resolve("src/main/java/$folder/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,source)
    }
    private fun setup():Pair<ForgeTypedRetainedGuiDrawPass,Path>{
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old and target client SDKs not configured")
        val p=temp.resolve("profile")
        Files.writeString(p,"${ForgeTypedRetainedGuiDrawPass.profile}\n$old\n$target\n")
        return ForgeTypedRetainedGuiDrawPass(p) to temp.resolve("project").toAbsolutePath()
    }
}
