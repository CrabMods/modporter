package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeActionbarPassTest {
    @TempDir lateinit var tmp: Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeActionbarPass.TARGET_ENV)
    private fun requireInputs()=assumeTrue(old!=null && target!=null)
    private val original="""
        package fixture;
        import net.minecraft.entity.player.EntityPlayer;
        import net.minecraft.util.text.TextComponentString;
        public class Probe {
            private static void show(EntityPlayer player, int mode) {
                player.sendStatusMessage(new TextComponentString("Mode: " + mode), true);
            }
        }
    """.trimIndent()

    private fun source(dir:Path,code:String):Path {
        val file=dir.resolve("src/main/java/fixture/Probe.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,code)
        return file
    }

    @Test fun `closed plain native actionbar changes only the mapped player and literal text names`() {
        requireInputs()
        val file=source(tmp,original)
        val pass=Forge1122NativeActionbarPass(old,target,null)
        assertEquals(1,pass.analyze(tmp).changes.size)
        assertEquals(original,Files.readString(file))
        assertEquals(1,pass.apply(tmp).changes.size)
        assertEquals(original.replace("EntityPlayer","PlayerEntity").replace("TextComponentString","StringTextComponent"),Files.readString(file))
    }

    @Test fun `chat styling and changed public descriptor reject without mutating source`() {
        requireInputs()
        listOf(
            original.replace(", true)",", false)"),
            original.replace("private static","public static"),
            original.replace("\"Mode: \" + mode)","\"Mode: \" + mode).appendText(\"!\")"),
            original.replace("player.sendStatusMessage","Runnable callback=()->player.sendStatusMessage"),
            original.replace("player.sendStatusMessage","Object other=player; player.sendStatusMessage"),
            original.replace("\"Mode: \" + mode","(String)null")
        ).forEachIndexed { i,raw ->
            val root=tmp.resolve("hold"+i)
            val file=source(root,raw)
            assertTrue(Forge1122NativeActionbarPass(old,target,null).apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(file))
        }
    }

    @Test fun `unset profile and incorrect target bytes are no writes`() {
        requireInputs()
        val file=source(tmp,original)
        assertTrue(Forge1122NativeActionbarPass(old,null,null).apply(tmp).changes.isEmpty())
        assertTrue(Forge1122NativeActionbarPass(old,old,null).apply(tmp).changes.isEmpty())
        assertEquals(original,Files.readString(file))
    }
}
