package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeRenderTickDeltaPassTest {
    @TempDir lateinit var tmp:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val forge=System.getenv(Forge1122NativeServerTickPhasePass.RENDER_TARGET_ENV)
    private val eventBus=System.getenv(Forge1122NativeServerTickPhasePass.RENDER_EVENTBUS_ENV)
    private val render=NativeServerTickPhaseJavacPair.Variant.RENDER
    private val original="""
        import net.minecraftforge.fml.common.gameevent.TickEvent;
        import net.minecraftforge.fml.common.gameevent.TickEvent.Phase;
        class Probe{
         int seen;
         private int read(TickEvent.RenderTickEvent e){
          if(e.phase==Phase.START)seen++;
          return Float.floatToRawIntBits(e.renderTickTime);
         }
         int run(boolean start,float raw){
          TickEvent.RenderTickEvent e=new TickEvent.RenderTickEvent(start?Phase.START:Phase.END,raw);
          return read(e);
         }
        }
    """.trimIndent()

    private fun put(root:Path,raw:String):Path {
        val file=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent); Files.writeString(file,raw)
        return file
    }

    @Test fun `private render delta read uses real event constructor and preserves raw float boundary`() {
        assumeTrue(source!=null&&forge!=null&&eventBus!=null)
        val file=put(tmp,original)
        val pass=Forge1122NativeServerTickPhasePass(source,forge,eventBus,null,render)
        val dry=pass.analyze(tmp)
        assertEquals(1,dry.changes.size,dry.toString());assertEquals(original,Files.readString(file))
        val rewritten=pass.apply(tmp)
        assertEquals(1,rewritten.changes.size,rewritten.toString())
        assertEquals(original.replace(NativeServerTickPhaseJavacPair.OLD,NativeServerTickPhaseJavacPair.NEW),Files.readString(file))
        assertEquals(Forge1122NativeServerTickPhasePass.RENDER_RULE,rewritten.changes.single().ruleId)
    }

    @Test fun `public and escaped event roles remain refused while server phase alone does not own render candidate`() {
        assumeTrue(source!=null&&forge!=null&&eventBus!=null)
        val pass=Forge1122NativeServerTickPhasePass(source,forge,eventBus,null,render)
        val cases=listOf(original.replace("private int read","public int read"),
            original.replace("if(e.phase==Phase.START)","if(e.side.isClient())"),
            original.replace("return read(e);","Object escaping=e;return read(e);"),
            original.replace("return Float","e.setCanceled(true);return Float"),
            original.replace("start?Phase.START:Phase.END","null"),
            original.replace("return Float.floatToRawIntBits(e.renderTickTime);","java.util.function.IntSupplier s=()->Float.floatToRawIntBits(e.renderTickTime);return s.getAsInt();"))
        cases.forEachIndexed { index,raw ->
            val root=Files.createDirectory(tmp.resolve("negative"+index))
            val file=put(root,raw);val result=pass.apply(root)
            assertTrue(result.changes.isEmpty(),result.toString())
            assertTrue(result.errors.isEmpty(),result.toString())
            assertEquals(raw,Files.readString(file))
        }
        val root=Files.createDirectory(tmp.resolve("wrong-variant"));val file=put(root,original)
        assertTrue(Forge1122NativeServerTickPhasePass(source,forge,eventBus,null).apply(root).changes.isEmpty())
        assertEquals(original,Files.readString(file))
    }

    @Test fun `render opt in and exact eventbus authorization remain separate`() {
        val file=put(tmp,original)
        assertTrue(Forge1122NativeServerTickPhasePass(null,null,null,null,render).apply(tmp).changes.isEmpty())
        assumeTrue(source!=null&&forge!=null)
        val bad=Forge1122NativeServerTickPhasePass(source,forge,forge,null,render).apply(tmp)
        assertTrue(bad.changes.isEmpty(),bad.toString());assertEquals(original,Files.readString(file))
    }
}
