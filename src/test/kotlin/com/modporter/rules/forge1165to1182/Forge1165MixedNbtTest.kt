package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165MixedNbtTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.mixedNbt."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165ClosedNbtPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165ClosedNbtPass.mixedProfile,old,target,"").joinToString("\n"))
        return Forge1165ClosedNbtPass(marker, stringsOnly=false, mixedPrimitives=true)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.nbt.CompoundNBT; class W { "+code+" }")
        return f
    }

    @Test fun movesMixedOwnedValuesWithOneAtomicPlan() {
        val f=source("""String f(int i){CompoundNBT n=new CompoundNBT();n.putBoolean("a",true);n.putInt("b",i);n.putString("a","x");return n.getString("a")+n.getInt("b");}""")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.nbt.CompoundTag n=new net.minecraft.nbt.CompoundTag()" in Files.readString(f))
    }

    @Test fun recognizesOfficialUuidAndBoundsWithoutChangingArrayAlias() {
        val f=source("""int f(){CompoundNBT n=new CompoundNBT();n.putUUID("u",new java.util.UUID(1L,2L));n.putIntArray("v",new int[]{1});
            int[] a=n.getIntArray("v");if(a.length>0)a[0]^=7;if(n.hasUUID("u")){java.util.UUID u=n.getUUID("u");return u.hashCode()+a.length;}return 0;}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("if(a.length>0)a[0]^=7;" in Files.readString(f))
    }

    @Test fun mixedCannotSuppressUnguardedUuidOrUnrelatedOpenAllocation() {
        val f=source("""void a(){CompoundNBT n=new CompoundNBT();n.putString("a","x");n.putBoolean("b",true);}
            java.util.UUID b(){CompoundNBT n=new CompoundNBT();n.putString("a","x");return n.getUniqueId("u");}""")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRolesRefuse() {
        val f=source("""void a(){CompoundNBT n=new CompoundNBT();n.putString("a","x");n.putBoolean("b",true);}""")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
