package com.modporter.rules.forge1122to1165

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class Forge1122NativeClientResourceStreamTest {
    @Test fun closedResourceLookupKeepsOtherBindingsAndRefusesEscape() {
        val original=System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        val target=System.getenv(Forge1122NativeClientResourceStreamPass.TARGET_ENV)
        val deps=System.getenv(Forge1122NativeClientResourceStreamPass.COMPILER_ENV)
        assumeTrue(original!=null&&target!=null&&deps!=null)
        val cp=deps!!.split('|').map(Path::of)
        val o=listOf(Path.of(original!!),cp[0],cp[1],cp[3])
        val n=listOf(Path.of(target!!),cp[0],cp[2],cp[4],cp[5])
        val src="""
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.resources.IResource;
            import net.minecraft.util.ResourceLocation;
            import java.io.*;
            public class Probe {
                private static final ResourceLocation KEY=new ResourceLocation("sample","two.json");
                public static int read() throws IOException {
                    IResource r = Minecraft.getMinecraft().getResourceManager().getResource(KEY);
                    InputStream in=r.getInputStream();
                    try { return in.read(); } finally { in.close(); }
                }
            }
        """.trimIndent()
        val old=NativeClientResourceStreamJavacPair.inspect(o,mapOf("Probe.java" to src),"Probe.java",true)
        val acc=StringBuilder(src)
        for(e in old.edits().sortedByDescending{it.start()}) {
            assertEquals(e.before(),acc.substring(e.start(),e.end()))
            acc.replace(e.start(),e.end(),e.after())
        }
        val changed=acc.toString()
        val view=NativeClientResourceStreamJavacPair.inspect(n,mapOf("Probe.java" to changed),"Probe.java",false)
        assertEquals(old.otherCalls(),view.otherCalls())
        assertEquals(1,view.reads())
        assertEquals(src.replace("client.resources.IResource","resources.IResource").replace("getMinecraft","getInstance"),changed)
        for(refusal in listOf(src.replace("InputStream in=","r.hasMetadata(); InputStream in="),
            src.replace("InputStream in=","System.out.println(r); InputStream in="),
            src.replace("\"sample\"","\"x\""))) assertThrows(IllegalArgumentException::class.java) {
                NativeClientResourceStreamJavacPair.inspect(o,mapOf("Probe.java" to refusal),"Probe.java",true)
            }
    }
}
