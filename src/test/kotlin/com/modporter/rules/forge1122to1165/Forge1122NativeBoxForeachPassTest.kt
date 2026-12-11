package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeBoxForeachPassTest {
    @TempDir lateinit var temp:Path
    private val fixed="""
        import java.util.*;
        import net.minecraft.util.math.BlockPos;
        class Probe {
          static final int MAX=2147483647;
          List<BlockPos> positions() {
            List<BlockPos> results=new ArrayList<>();
            for (BlockPos p: BlockPos.getAllInBox(2147483646,-1,2,MAX,0,2)) results.add(p);
            return results;
          }
        }
    """.trimIndent()
    private val initial="BlockPos.getAllInBox(2147483646,-1,2,MAX,0,2)"
    private val points="BlockPos.getAllInBox(new BlockPos(3,-2,9),new BlockPos(-1,1,-4))"
    private val same="BlockPos.getAllInBox(-13,64,-9,-13,64,-9)"
    private fun fixture(name:String,body:String):Pair<Path,Path> {
        val module=Files.createDirectory(temp.resolve(name))
        val file=Files.createDirectories(module.resolve("src/main/java")).resolve("Probe.java")
        Files.writeString(file,body)
        return module to file
    }
    private data class Pins(val old:String,val target:String,val guava:String) {
        fun pass(path:String?=target)=Forge1122NativeBoxForeachPass(old,path,guava,null)
    }
    private fun pins():Pins {
        val a=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val b=System.getenv(Forge1122NativeBoxForeachPass.TARGET_ENV)
        val c=System.getenv(Forge1122NativeBoxForeachPass.GUAVA_ENV)
        assumeTrue(listOf(a,b,c).all{it!=null},"requires exact two SDKs and Guava")
        return Pins(requireNotNull(a),requireNotNull(b),requireNotNull(c))
    }

    @Test fun stationaryBothAxisOrdersAndSignedMaxStayDistinctImmutableSnapshots() {
        val pass=pins().pass()
        for((i,call) in listOf(initial,points,same).withIndex()){
            val before=fixed.replace(initial,call)
            val (work,file)=fixture("accepted"+i,before)
            val analyze=pass.analyze(work)
            assertEquals(listOf(Forge1122NativeBoxForeachPass.RULE),analyze.acceptedMatches,analyze.toString())
            assertEquals(before,Files.readString(file))
            val apply=pass.apply(work)
            assertEquals(listOf(Forge1122NativeBoxForeachPass.RULE),apply.acceptedMatches,apply.toString())
            val after=before.replace(call,"((java.lang.Iterable<net.minecraft.util.math.BlockPos>) "+
                call+".map(net.minecraft.util.math.BlockPos::toImmutable)::iterator)")
            assertEquals(after,Files.readString(file))
        }
    }

    @Test fun arithmeticOverflowUnknownValuesAndEscapingIterationNeverWrite() {
        val p=pins()
        val cases=listOf(
            fixed.replace(initial,"BlockPos.getAllInBox(0,0,0,65535,65535,0)"),
            fixed.replace(initial,"BlockPos.getAllInBox(1,0,0,0,1,0)"),
            fixed.replace("positions()","positions(int max)").replace(initial,"BlockPos.getAllInBox(0,0,0,max,1,0)"),
            fixed.replace("for (BlockPos p: "+initial+") results.add(p);",
                "Iterable<BlockPos> saved="+initial+"; for (BlockPos p:saved) results.add(p);"),
            fixed.replace("class Probe {","class Probe { static BlockPos fx(){throw new RuntimeException();}")
                .replace("BlockPos.getAllInBox","fx().getAllInBox"),
            fixed.replace("BlockPos.getAllInBox","BlockPos.getAllInBoxMutable"),
            fixed.replace("results.add(p);","{p=new BlockPos(7,0,7); results.add(p);}"),
            fixed
        )
        for((i,body) in cases.withIndex()){
            val (work,file)=fixture("held"+i,body)
            val proof=p.pass(if(i==7)p.old else p.target).apply(work)
            assertEquals(1,proof.refusals.size,proof.toString())
            assertEquals(0,proof.changes.size,proof.toString())
            assertEquals(body,Files.readString(file))
        }
    }

    @Test fun exactRetainedValueCoordinateGettersRemainNativeWithoutRewritingTheBody() {
        val pass=pins().pass()
        val before=fixed.replace("results.add(p);","{ if (p.getX()>0 && p.getY()>=-1 && p.getZ()==2) results.add(p); }")
        val (work,file)=fixture("coords",before)
        val proof=pass.apply(work)
        assertEquals(listOf(Forge1122NativeBoxForeachPass.RULE),proof.acceptedMatches,proof.toString())
        assertTrue("{ if (p.getX()>0 && p.getY()>=-1 && p.getZ()==2) results.add(p); }" in Files.readString(file))
    }

    @Test fun nonOptInRequiresNoSdkAndLeavesOriginalIterationUntouched() {
        val (work,file)=fixture("off",fixed)
        val proof=Forge1122NativeBoxForeachPass(null,null,null,null).apply(work)
        assertEquals(0,proof.changes.size)
        assertEquals(0,proof.refusals.size)
        assertEquals(fixed,Files.readString(file))
    }
}
