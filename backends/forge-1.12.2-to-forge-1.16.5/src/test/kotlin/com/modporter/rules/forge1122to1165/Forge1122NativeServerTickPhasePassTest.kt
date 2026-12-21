package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeServerTickPhasePassTest {
    @TempDir lateinit var tmp:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeServerTickPhasePass.TARGET_ENV)
    private val eventBus=System.getenv(Forge1122NativeServerTickPhasePass.EVENTBUS_ENV)
    private val original="""
        import net.minecraftforge.fml.common.gameevent.TickEvent;
        import net.minecraftforge.fml.common.gameevent.TickEvent.Phase;
        class Probe{
         int seen;
         private boolean read(TickEvent.ServerTickEvent e){if(e.phase==Phase.START){seen++;return true;}return e.phase!=Phase.END;}
         boolean run(boolean start){
          TickEvent.ServerTickEvent e=new TickEvent.ServerTickEvent(start?Phase.START:Phase.END);
          return read(e);
         }
        }
    """.trimIndent()
    private fun put(root:Path,raw:String):Path {
        val file=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,raw)
        return file
    }

    @Test fun `ordinary private helper preserves both phase conditions and callback order`() {
        assumeTrue(source!=null&&target!=null&&eventBus!=null)
        val file=put(tmp,original)
        val pass=Forge1122NativeServerTickPhasePass(source,target,eventBus,null)
        assertEquals(1,pass.analyze(tmp).changes.size)
        assertEquals(original,Files.readString(file))
        val result=pass.apply(tmp)
        assertEquals(1,result.changes.size,result.toString())
        assertEquals(original.replace(NativeServerTickPhaseJavacPair.OLD,NativeServerTickPhaseJavacPair.NEW),Files.readString(file))
    }

    @Test fun `public handler payload mutation escape and wrong phase remain unchanged`() {
        assumeTrue(source!=null&&target!=null&&eventBus!=null)
        val pass=Forge1122NativeServerTickPhasePass(source,target,eventBus,null)
        val values=listOf(original.replace("private boolean read","public boolean read"),
            original.replace("if(e.phase","e.setCanceled(true);if(e.phase"),
            original.replace("return read(e);","Object captured=e;return read(e);"),
            original.replace("start?Phase.START:Phase.END","null"),
            original.replace("if(e.phase==Phase.START)","if(e.side.isServer())"),
            original.replace("private boolean read","@Deprecated private boolean read"))
        values.forEachIndexed { i,raw ->
            val folder=Files.createDirectory(tmp.resolve("negative"+i))
            val file=put(folder,raw)
            val result=pass.apply(folder)
            assertTrue(result.changes.isEmpty(),result.toString())
            assertTrue(result.errors.isEmpty(),result.toString())
            assertEquals(raw,Files.readString(file))
        }
    }

    @Test fun `default and wrong binary pin do not install`() {
        val file=put(tmp,original)
        assertTrue(Forge1122NativeServerTickPhasePass(null,null,null,null).apply(tmp).changes.isEmpty())
        assumeTrue(source!=null&&target!=null)
        assertTrue(Forge1122NativeServerTickPhasePass(source,target,target,null).apply(tmp).changes.isEmpty())
        assertEquals(original,Files.readString(file))
    }
}
