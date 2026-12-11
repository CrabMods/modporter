package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedStockIntClampPassTest {
    @TempDir lateinit var temp: Path

    @Test fun exactIntArgumentsArePreservedInOrderWithOnlyTwoNamesChanged() {
        val (root,f)=source("""
            import net.minecraft.util.MathHelper;
            final class Host {
                int once(int x){return x;}
                int cap(int x,int max){return MathHelper.clamp_int(once(x),0,once(max));}
            }
        """.trimIndent())
        val old=Files.readString(f)
        val pass=pass()
        assertEquals(1,pass.analyze(root).acceptedMatches.size)
        assertEquals(old,Files.readString(f))
        assertEquals(1,pass.apply(root).acceptedMatches.size)
        assertEquals(old.replace("net.minecraft.util.MathHelper","net.minecraft.util.math.MathHelper")
            .replace("clamp_int","clamp"),Files.readString(f))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun refusesPrimitiveWideningAndASeparateStockFloatCall() {
        val p=pass()
        val cases=listOf(
            "return MathHelper.clamp_int(x,0,10);",
            "return MathHelper.clamp_int((int)x,0,10)+(int)MathHelper.clamp_float(1F,0F,2F);",
        )
        for ((i,body) in cases.withIndex()){
            val old="import net.minecraft.util.MathHelper; final class Host {int cap(short x){$body}}"
            val (root,f)=source(old,i.toString())
            val out=p.apply(root)
            assertEquals(0,out.changeCount)
            assertTrue(out.refusals.isNotEmpty())
            assertEquals(old,Files.readString(f))
        }
    }

    @Test fun leavesAnUnrelatedAuthoredHelperAlone() {
        val old="final class MathHelper {static int clamp_int(int a,int b,int c){return 42;} int cap(){return MathHelper.clamp_int(1,2,3);}}"
        val (root,f)=source(old)
        val out=pass().apply(root)
        assertEquals(0,out.changeCount)
        assertTrue(out.refusals.isEmpty())
        assertEquals(old,Files.readString(f))
    }

    private fun source(text:String,name:String="scope"):Pair<Path,Path>{
        val root=temp.resolve(name)
        val file=root.resolve("src/main/java/Host.java")
        Files.createDirectories(file.parent);Files.writeString(file,text)
        return root to file
    }

    private fun pass():ForgeTypedStockIntClampPass{
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedStockIntClampPass.profile}\n$old\n$target\n")
        return ForgeTypedStockIntClampPass(selector)
    }
}
