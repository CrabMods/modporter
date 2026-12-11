package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165FloatingNbtTest {
    @TempDir lateinit var root:Path
    private val imp="import net.minecraft.nbt.CompoundNBT; "
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.floatingNbt."+role)
        assumeTrue(p!=null,"Supply real pinned SDK for $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165ClosedNbtPass {
        val m=root.resolve("route-inputs")
        Files.writeString(m,listOf(Forge1165ClosedNbtPass.floatingProfile,old,target,"").joinToString("\n"))
        return Forge1165ClosedNbtPass(m,stringsOnly=false,floatingOnly=true)
    }
    private fun source(body:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f,imp+"class W { "+body+" }")
    }
    @Test fun exactPrimitiveWidthsAndNativeNumericContainment() {
        val f=source("""String f(float a,double b){CompoundNBT n=new CompoundNBT();n.putFloat("f",a);n.putDouble("d",b);return n.getFloat("f")+":"+n.getDouble("d")+":"+n.contains("d",99);}""")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("new net.minecraft.nbt.CompoundTag()" in Files.readString(f))
    }
    @Test fun officialBindingPreservesNativeTypeIds() {
        val f=source("""boolean f(){CompoundNBT n=new CompoundNBT();n.putDouble("d",0d);return n.contains("d",6)&&n.getDouble("d")==0d;}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("""contains("d",6)""" in Files.readString(f))
    }
    @Test fun freshValueThatEscapesIsNotMoved() {
        val f=source("""public CompoundNBT f(){CompoundNBT n=new CompoundNBT();n.putDouble("d",0d);return n;}""")
        val before=Files.readString(f);val result=pass().apply(root)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun borrowedAndWrongSdkPathsRefuseWithoutWriting() {
        val f=source("""double f(CompoundNBT n){return n.getDouble("d");}""")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertTrue(pass().apply(root).skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
