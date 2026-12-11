package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedStockIntClampAndCeilPassTest {
    @TempDir lateinit var temp: Path

    @Test fun nestedExpressionsAreAttributedAndWrittenTogether() {
        val old = """
            import net.minecraft.util.MathHelper;
            final class Host {
                int rows(int size,int columns) {
                    return MathHelper.ceiling_float_int((float)MathHelper.clamp_int(size,27,Integer.MAX_VALUE)/(float)(9+columns));
                }
            }
        """.trimIndent()
        val root=temp.resolve("nested")
        val file=source(root,"Host",old)
        val pass=pass()
        assertEquals(2,pass.analyze(root).acceptedMatches.size)
        assertEquals(old,Files.readString(file))
        assertEquals(2,pass.apply(root).acceptedMatches.size)
        val expected=old.replace("net.minecraft.util.MathHelper","net.minecraft.util.math.MathHelper")
            .replace("clamp_int","clamp").replace("ceiling_float_int","ceil")
        assertEquals(expected,Files.readString(file))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun twoEditedFilesMayBeAnalyzedButNeitherIsWritten() {
        val root=temp.resolve("two")
        val first="import net.minecraft.util.MathHelper; final class A{int v(int i){return MathHelper.clamp_int(i,0,3);}}"
        val second="final class B{int v(float x){return net.minecraft.util.MathHelper.ceiling_float_int(x);}}"
        val a=source(root,"A",first);val b=source(root,"B",second)
        val pass=pass()
        assertEquals(2,pass.analyze(root).acceptedMatches.size)
        val out=pass.apply(root)
        assertEquals(0,out.changeCount)
        assertTrue(out.errors.isNotEmpty())
        assertEquals(first,Files.readString(a))
        assertEquals(second,Files.readString(b))
    }

    @Test fun thirdUnprovedOperationDoesNotAllowPartialSourceWrite() {
        val old="import net.minecraft.util.MathHelper;final class B{int r(int i){return MathHelper.ceiling_float_int((float)MathHelper.clamp_int(i,0,3))+MathHelper.floor_double(1D);}}"
        val root=temp.resolve("extra")
        val file=source(root,"B",old)
        val out=pass().apply(root)
        assertEquals(0,out.changeCount)
        assertTrue(out.refusals.isNotEmpty())
        assertEquals(old,Files.readString(file))
    }

    private fun source(root:Path,name:String,text:String):Path=root.resolve("src/main/java/$name.java").also {
        Files.createDirectories(it.parent);Files.writeString(it,text)
    }

    private fun pass():ForgeTypedStockIntClampAndCeilPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedStockIntClampAndCeilPass.profile}\n$old\n$target\n")
        return ForgeTypedStockIntClampAndCeilPass(selector)
    }
}
