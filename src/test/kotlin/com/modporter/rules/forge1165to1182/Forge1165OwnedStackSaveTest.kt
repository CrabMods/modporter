package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedStackSaveTest {
    @TempDir lateinit var root:Path
    private val header="import net.minecraft.item.ItemStack; import net.minecraft.item.Items; import net.minecraft.nbt.CompoundNBT; class W { "
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.ownedStackSave."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedStackTransferPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165OwnedStackTransferPass.persistProfile,old,target,"").joinToString("\n"))
        return Forge1165OwnedStackTransferPass(marker,persistence=true)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent);Files.writeString(f,code)
        return f
    }
    @Test fun exactSourceOwnedKeyedRoundtripWithReadOnlyAnalyze() {
        val code=header+"""int f(){ItemStack a=new ItemStack(Items.PAPER,127);CompoundNBT b=new CompoundNBT();b.put("HeldItem",a.write(new CompoundNBT()));ItemStack c=ItemStack.read(b.getCompound("HeldItem"));return c.getCount();} }"""
        val f=source(code);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(code,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("""b.put("HeldItem",a.save(new net.minecraft.nbt.CompoundTag()));""" in Files.readString(f))
        assertTrue("""net.minecraft.world.item.ItemStack.of(b.getCompound("HeldItem"))""" in Files.readString(f))
    }
    @Test fun unprovenPayloadAndSignedByteOverflowRejectedWithoutWrite() {
        val code=header+"""int f(){ItemStack a=new ItemStack(Items.PAPER,128);CompoundNBT b=new CompoundNBT();b.put("original",a.write(new CompoundNBT()));ItemStack c=ItemStack.read(b.getCompound("external"));return c.getCount();} }"""
        val f=source(code);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
    @Test fun officialUsesNativeSaveOfWithoutCollapsingCopies() {
        val code=header+"""int f(){ItemStack a=new ItemStack(Items.IRON_SWORD,1);CompoundNBT b=new CompoundNBT();b.put("held",a.save(new CompoundNBT()));ItemStack c=ItemStack.of(b.getCompound("held"));return c.getCount();} }"""
        val f=source(code)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("""a.save(new net.minecraft.nbt.CompoundTag())""" in Files.readString(f))
    }
    @Test fun swappedSdkRolesNotTrusted() {
        val code=header+"""int f(){ItemStack a=new ItemStack(Items.BUCKET,1);CompoundNBT b=new CompoundNBT();b.put("held",a.write(new CompoundNBT()));ItemStack c=ItemStack.read(b.getCompound("held"));return c.getCount();} }"""
        val f=source(code);val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
}
