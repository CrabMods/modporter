package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeCenterDistancePassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeCenterDistancePass.TARGET_ENV)
    private fun pins()=assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
    private fun source(s:String)="import net.minecraft.util.math.BlockPos;\nclass Carrier { $s }\n"
    private fun write(s:String):Path {
        val x=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(x.parent)
        Files.writeString(x,s)
        return x
    }
    private fun pass()=Forge1122NativeCenterDistancePass(old,target,null)
    @Test fun freshNativeLocalPreservesArgumentsAndComment() {
        pins()
        val input=source("double f(double x,double y,double z){BlockPos p=new BlockPos(1,2,3); return p.distanceSqToCenter(x,y,z /* third argument */);}")
        val f=write(input)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(input,Files.readString(f))
        assertEquals(1,pass().apply(root).changes.size)
        assertEquals(input.replace("distanceSqToCenter(x,y,z","distanceSq(x,y,z, true"),Files.readString(f))
    }
    @Test fun virtualBorrowsAliasesAndOverriddenAbiStayUnchanged() {
        pins()
        val variants=listOf(
            "double f(BlockPos p){return p.distanceSqToCenter(1,2,3);}",
            "double f(BlockPos q){BlockPos p=new BlockPos(0,0,0);p=q;return p.distanceSqToCenter(1,2,3);}",
            "void view(BlockPos p){} double f(){BlockPos p=new BlockPos(0,0,0);view(p);return p.distanceSqToCenter(1,2,3);}",
            "static class Sub extends BlockPos{Sub(){super(0,0,0);} public double distanceSqToCenter(double a,double b,double c){return 9;}} double f(){return new BlockPos(0,0,0).distanceSqToCenter(1,2,3);}",
            "interface Dist {double d(double a,double b,double c);} Dist f(){return new BlockPos(0,0,0)::distanceSqToCenter;}",
        )
        for(v in variants) {
            val input=source(v);val f=write(input)
            assertTrue(pass().apply(root).changes.isEmpty())
            assertEquals(input,Files.readString(f))
        }
    }
    @Test fun wrongTargetOrDisabledCapabilityDoesNotWrite() {
        pins()
        val input=source("double f(){return new BlockPos(0,0,0).distanceSqToCenter(1,2,3);}")
        val f=write(input)
        assertTrue(Forge1122NativeCenterDistancePass(old,old,null).apply(root).changes.isEmpty())
        assertTrue(Forge1122NativeCenterDistancePass(old,null,null).apply(root).changes.isEmpty())
        assertEquals(input,Files.readString(f))
    }
}
