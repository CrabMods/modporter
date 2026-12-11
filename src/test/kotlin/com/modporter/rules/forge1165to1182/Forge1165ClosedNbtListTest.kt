package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ClosedNbtListTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.closedNbtList."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165ClosedNbtListPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165ClosedNbtListPass.profile,old,target,"").joinToString("\n"))
        return Forge1165ClosedNbtListPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.nbt.ListNBT; import net.minecraft.nbt.CompoundNBT; class W { "+code+" }")
        return f
    }

    @Test fun preservesInsertionIdentityAndTypedIndex() {
        val f=source("int f(int i){ListNBT l=new ListNBT(); CompoundNBT c=new CompoundNBT(); l.add(c); l.add(c); l.getCompound(i).putInt(\"x\",12); return l.getCompound(1).getInt(\"x\")+l.getTagType();}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val s=Files.readString(f)
        assertTrue("new net.minecraft.nbt.ListTag()" in s)
        assertTrue("l.add(c); l.add(c); l.getCompound(i).putInt" in s)
        assertTrue("l.getElementType()" in s)
    }

    @Test fun officialInlineFreshCompoundAndTypedRead() {
        val f=source("int f(){ListNBT l=new ListNBT(); l.add(new CompoundNBT()); return l.getCompound(-1).getInt(\"x\")+l.getElementType();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("l.add(new net.minecraft.nbt.CompoundTag())" in Files.readString(f))
    }

    @Test fun rawIndexAndForeignTagDoNotRewrite() {
        val f=source("int f(){ListNBT l=new ListNBT(); l.add(net.minecraft.nbt.StringNBT.valueOf(\"unsafe\")); return l.get(-1).getId();}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("int f(){ListNBT l=new ListNBT(); return l.getCompound(0).getInt(\"x\");}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
