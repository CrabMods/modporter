package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NbtIntArrayTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.nbtIntArray."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165ClosedNbtPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165ClosedNbtPass.intArrayProfile,old,target,"").joinToString("\n"))
        return Forge1165ClosedNbtPass(marker,stringsOnly=false,intArraysOnly=true)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        val init="CompoundNBT t=new CompoundNBT();"
        Files.writeString(f,"import net.minecraft.nbt.CompoundNBT; class W { int f(){"+init+code+"} }")
        return f
    }

    @Test fun preservesGuardedLiveAliasAndExactNativePut() {
        val f=source("t.putIntArray(\"x\",new int[]{7}); int[] a=t.getIntArray(\"x\"); if(a.length>0)a[0]++; int[] b=t.getIntArray(\"x\"); if(b.length>0)return b[0]; return -1;")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.nbt.CompoundTag t=new net.minecraft.nbt.CompoundTag();" in Files.readString(f))
        assertTrue("if(a.length>0)a[0]++" in Files.readString(f))
    }

    @Test fun officialScopeKeepsNativeArrayTagTypeAndDetachedLength() {
        val f=source("if(t.contains(\"x\",11))return 0;return (t.getIntArray(\"x\")).length;")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("t.contains(\"x\",11)" in Files.readString(f))
    }

    @Test fun wrongGuardArmDoesNotApply() {
        val f=source("int[] a=t.getIntArray(\"x\"); if(a.length>0)return 0;else return a[0];")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("return t.getIntArray(\"x\").length;")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
