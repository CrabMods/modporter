package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165MixedTreeNbtTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.mixedTreeNbt."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165ClosedNbtPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165ClosedNbtPass.mixedTreeProfile,old,target,"").joinToString("\n"))
        return Forge1165ClosedNbtPass(marker, stringsOnly=false, mixedTree=true)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.nbt.CompoundNBT; class W { "+code+" }")
        return f
    }

    @Test fun movesLocalParentAndChildTogetherWithoutChangingTypedNestedNumericView() {
        val f=source("""long f(long n){CompoundNBT p=new CompoundNBT();CompoundNBT c=new CompoundNBT();p.putString("type","root");c.putLong("n",n);p.put("c",c);p.getCompound("c").putBoolean("seen",true);return p.getCompound("c").getLong("n");}""")
        val before=Files.readString(f)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,pass().apply(root).changes.size)
        assertTrue("net.minecraft.nbt.CompoundTag c=new net.minecraft.nbt.CompoundTag()" in Files.readString(f))
        assertTrue("""p.getCompound("c").putBoolean("seen",true);""" in Files.readString(f))
    }

    @Test fun recognizesPrimitiveOverwriteAndDoesNotRetargetMissingChild() {
        val f=source("""String f(){CompoundNBT p=new CompoundNBT();CompoundNBT c=new CompoundNBT();p.put("c",c);p.putString("c","opaque");p.getCompound("c").putString("k","detached");return p.getString("c")+p.getCompound("c").getString("k");}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("""p.putString("c","opaque");p.getCompound("c").putString("k","detached");""" in Files.readString(f))
    }

    @Test fun refusesRepeatedAttachmentAndDoesNotPartiallyMoveOtherOwnedLocals() {
        val f=source("""int f(){CompoundNBT p=new CompoundNBT();CompoundNBT c=new CompoundNBT();
           p.putInt("v",7);for(int i=0;i<3;i++){p.put("c",c);}return p.getInt("v");}""")
        val before=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("""void f(){CompoundNBT p=new CompoundNBT();CompoundNBT c=new CompoundNBT();p.put("c",c);}""")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
