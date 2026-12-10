package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeLegacyWorldBlockReadClosureTest {
 @TempDir lateinit var dir:Path
 private val source="""
    package sample;
    import net.minecraft.world.World;
    import net.minecraft.entity.player.EntityPlayer;
    import net.minecraft.entity.EntityCreature;
    import net.minecraft.util.BlockPos;
    class Placement {
      void place(World w, EntityPlayer p, EntityCreature actor, int count){
        int[] xs={-2,0,2,0};
        int[] zs={0,2,0,-2};
        for(int i=0;i<count;i++){
           BlockPos bp=new BlockPos(p.posX + xs[i],p.posY,p.posZ + zs[i]);
           if(w.getBlockState(bp).isOpaqueCube() || w.getBlockState(bp.up()).isOpaqueCube()
                || !w.getBlockState(bp.down(2)).isOpaqueCube()) return;
           actor.moveToBlockPosAndAngles(bp,actor.rotationYaw,0.0F);
        }
      }
    }
 """.trimIndent().replace("\n","\r\n")
 @Test fun verifiedProfilePlansOnlyWorldReadsAndNativePositionOwner() {
   val f=Files.writeString(dir.resolve("Placement.java"),source)
   val p=ForgeLegacyWorldBlockReadClosurePass(true)
   assertEquals(4,p.plan(dir).edits.size)
   assertEquals(source,Files.readString(f))
   assertEquals(4,p.apply(dir).changes.size)
   assertEquals(source.replace("net.minecraft.util.BlockPos","net.minecraft.util.math.BlockPos")
     .replace("w.getBlockState(","com.modporter.runtime.forge1122.legacy.LegacyWorldBlockState.read(\"forge1122-legacy-world-block-state/1\", w, "),
     Files.readString(f))
   assertTrue(p.apply(dir).changes.isEmpty())
 }
 @Test fun unverifiedProfilesStayOffAndCoordinatesAreExact() {
   val f=Files.writeString(dir.resolve("Placement.java"),source)
   assertTrue(ForgeLegacyWorldBlockReadClosurePass(false).apply(dir).changes.isEmpty())
   assertEquals(source,Files.readString(f))
   val key=Forge189LegacyRuntimePin
   assertTrue(key.profileFor(key.coordinate)?.blockRead==false)
   assertTrue(key.profileFor(key.rangedCoordinate)?.blockRead==false)
   assertTrue(key.profileFor(key.meleeCoordinate)?.blockRead==false)
   assertTrue(key.profileFor(key.blockReadCoordinate)?.blockRead==true)
   assertEquals(null,key.profileFor(key.module+":1.3.1"))
 }
 @Test fun escapedPositionUnknownOwnerAndUnsupportedShapesStayHeld() {
   for (s in listOf(source.replace("net.minecraft.world.World","foreign.World"),
       source.replace("actor.moveToBlockPosAndAngles(bp,actor.rotationYaw,0.0F);","unknown(bp);"),
       source.replace("w.getBlockState(bp.up())","w.getBlockState(bp.up(i))"),
       source.replace("p.posY,","actor.posY,"))) {
       val f=Files.writeString(dir.resolve("Placement.java"),s)
       assertTrue(ForgeLegacyWorldBlockReadClosurePass(true).apply(dir).changes.isEmpty())
       assertEquals(s,Files.readString(f))
   }
 }
}
