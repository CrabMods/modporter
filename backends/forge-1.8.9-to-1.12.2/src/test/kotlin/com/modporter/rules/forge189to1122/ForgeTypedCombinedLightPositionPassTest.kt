package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedCombinedLightPositionPassTest {
    @TempDir lateinit var temp: Path

    @Test fun refusesTheOldVirtualWorldSlotEvenWithAnInlineCoordinate() {
        val pass=pass()
        val text=program("return receiver(world).getCombinedLight(new BlockPos(once(x),once(y),once(z)), min);")
        val root=temp.resolve("open-receiver");val file=source(root,text)
        for (result in listOf(pass.analyze(root),pass.apply(root))) {
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.acceptedMatches.isEmpty(),result.toString())
            assertTrue(result.refusals.single().toString().contains("external override"),result.toString())
            assertEquals(text,Files.readString(file))
        }
    }

    @Test fun leavesAlreadyTargetSourceAlone() {
        val pass=pass()
        val text=program("return world.getCombinedLight(new BlockPos(x,y,z), min);")
            .replace("net.minecraft.util.BlockPos","net.minecraft.util.math.BlockPos")
        val root=temp.resolve("target");val file=source(root,text)
        val result=pass.apply(root)
        assertEquals(0,result.changeCount)
        assertTrue(result.refusals.isEmpty(),result.toString())
        assertEquals(text,Files.readString(file))
    }

    @Test fun deniesAlternateCoordinatesOpenPositionUsesAndPrimitiveWidening() {
        val pass=pass()
        val cases=listOf(
            "return world.getCombinedLight(new BlockPos(1,2,3),min);",
            "BlockPos b = new BlockPos(x,y,z); return world.getCombinedLight(b,min);",
            "return world.getCombinedLight(new BlockPos(x,y,z) {},min);",
            "return world.getCombinedLight(new BlockPos(x,y,z),(short) min);",
            "Object escaped = new BlockPos(x,y,z); return world.getCombinedLight(new BlockPos(x,y,z),min);"
        )
        for((i,body) in cases.withIndex()){
            val root=temp.resolve("case-$i");val text=program(body);val file=source(root,text)
            val result=pass.apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.isNotEmpty(),result.toString())
            assertEquals(text,Files.readString(file))
        }
    }

    @Test fun neverTreatsAnAuthoredSameNameAsTheNativeWorldSlot() {
        val pass=pass()
        val root=temp.resolve("author")
        val text="""
            import net.minecraft.util.BlockPos;
            final class Host {
                int getCombinedLight(BlockPos p,int i){return 9;}
                int read(double x,double y,double z) { return this.getCombinedLight(new BlockPos(x,y,z),3); }
            }
        """.trimIndent()
        val file=source(root,text)
        val result=pass.apply(root)
        assertEquals(0,result.changeCount)
        assertTrue(result.refusals.isEmpty())
        assertEquals(text,Files.readString(file))
    }

    private fun program(body:String)="""
        import net.minecraft.util.BlockPos;
        import net.minecraft.world.World;
        final class Host {
            World receiver(World w){return w;}
            double once(double x){return x;}
            int read(World world,double x,double y,double z,int min){ $body }
        }
    """.trimIndent()

    private fun source(root:Path,text:String)=root.resolve("src/main/java/Host.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun pass():ForgeTypedCombinedLightPositionPass{
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedCombinedLightPositionPass.profile}\n$old\n$target\n")
        return ForgeTypedCombinedLightPositionPass(selector)
    }
}
