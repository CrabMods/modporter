package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeNativeRayOperandVectorsTest {
 @TempDir lateinit var dir:Path
 private val source="""
    package sample;
    import net.minecraft.world.World;
    import net.minecraft.entity.player.EntityPlayer;
    import net.minecraft.util.Vec3;
    import net.minecraft.util.MovingObjectPosition;
    class Aim {
      MovingObjectPosition trace(World w,EntityPlayer p,int d){
        Vec3 a=new Vec3(p.posX,p.posY+(double)p.getEyeHeight(),p.posZ);
        Vec3 c=p.getLook(1.0F);
        Vec3 b=a.addVector(c.xCoord*d,c.yCoord*d,c.zCoord*d);
        MovingObjectPosition hit=w.rayTraceBlocks(a,b,false,false,true);
        return hit;
      }
    }
 """.trimIndent().replace("\n","\r\n")

 @Test fun onlyVectorOperandsChangeAndWorldWireIsUntouched() {
     val f=Files.writeString(dir.resolve("Aim.java"),source)
     val pass=ForgeNativeRayOperandVectorsPass()
     assertEquals(8,pass.analyze(dir).changes.size)
     assertEquals(source,Files.readString(f))
     assertEquals(8,pass.apply(dir).changes.size)
     assertEquals(source.replace("net.minecraft.util.Vec3","net.minecraft.util.math.Vec3d")
         .replace("Vec3 ","Vec3d ").replace("new Vec3(","new Vec3d(")
         .replace("xCoord","x").replace("yCoord","y").replace("zCoord","z"),Files.readString(f))
     assertTrue(pass.apply(dir).changes.isEmpty())
 }

 @Test fun unrelatedWorldAndEscapingVectorDoNotGuess() {
    for (variant in listOf(source.replace("net.minecraft.world.World","foreign.World"),
        source.replace("return hit;","consume(c); return hit;"),
        source.replace("false,false,true","false,true,true"),
        source.replace("c.yCoord*d","c.yCoord*8"))) {
        val f=Files.writeString(dir.resolve("Aim.java"),variant)
        assertTrue(ForgeNativeRayOperandVectorsPass().apply(dir).changes.isEmpty())
        assertEquals(variant,Files.readString(f))
    }
 }
}
