package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeDirectionalBlockPosPassTest {
    @TempDir lateinit var temp: Path

    @Test fun offsetsAndZeroStepsStayInsideTheAttributedPrimitiveChain() {
        val old = """
            import net.minecraft.util.BlockPos;
            import net.minecraft.util.EnumFacing;
            final class Host {
                int get(EnumFacing facing,int distance){
                    final BlockPos p=new BlockPos(3,-4,5);
                    return p.offset(facing,distance).up(0).getY()+p.offset(null,0).down().getX();
                }
            }
        """.trimIndent()
        val (root,f)=source(old,"fresh")
        val pass=pass()
        assertEquals(1,pass.analyze(root).acceptedMatches.size)
        assertEquals(old,Files.readString(f))
        assertEquals(1,pass.apply(root).acceptedMatches.size)
        assertEquals(old.replace("net.minecraft.util.BlockPos","net.minecraft.util.math.BlockPos"),Files.readString(f))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun unsupportedReceiverOrConsumerNeverWrites() {
        val cases=listOf(
            "int go(short s){final BlockPos p=new BlockPos(1,2,3); return p.offset(EnumFacing.UP,s).getY();}",
            "Object go(){final BlockPos p=new BlockPos(1,2,3); return p.down();}",
            "java.util.function.IntSupplier go(){final BlockPos p=new BlockPos(1,2,3); return () -> p.up().getY();}",
            "boolean go(net.minecraft.world.World w){final BlockPos p=new BlockPos(1,2,3); return w.isAirBlock(p.up());}",
            "int go(){final BlockPos p=new BlockPos(1,2,3) {}; return p.up().getY();}"
        )
        for ((i,body) in cases.withIndex()){
            val old="import net.minecraft.util.BlockPos; import net.minecraft.util.EnumFacing; final class Host{$body}"
            val (root,f)=source(old,"negative-$i")
            val result=pass("negative-manifest-$i").apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.errors.isNotEmpty(),result.toString())
            assertEquals(old,Files.readString(f))
        }
    }

    private fun source(text:String,name:String):Pair<Path,Path>{
        val root=temp.resolve(name)
        val file=root.resolve("src/main/java/Host.java")
        Files.createDirectories(file.parent);Files.writeString(file,text)
        return root to file
    }

    private fun pass(filename:String="profile"):ForgeFreshIntBlockPosPass{
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val selector=temp.resolve(filename)
        Files.writeString(selector,"${ForgeFreshIntBlockPosPass.directionalProfile}\n$old\n$target\n")
        return ForgeFreshIntBlockPosPass(selector,directional=true)
    }
}
