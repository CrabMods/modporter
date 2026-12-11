package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedHandlerTest {
    @TempDir lateinit var root:Path
    private val header="""
        import net.minecraft.nbt.CompoundNBT;
        import net.minecraft.item.ItemStack;
        import net.minecraft.item.Items;
        import net.minecraftforge.items.ItemStackHandler;
        class W {
    """.trimIndent()
    private val body="""
        int f() {
            ItemStackHandler source=new ItemStackHandler(4);
            source.setStackInSlot(3,new ItemStack(Items.PAPER,64));
            CompoundNBT snap=source.serializeNBT();
            ItemStackHandler target=new ItemStackHandler(1);
            target.deserializeNBT(snap);
            return target.getSlots()+target.getStackInSlot(3).getCount();
        }
    """.trimIndent()
    private fun sdk(role:String):String {
        val value=System.getProperty("modporter.ownedHandler."+role)
        assumeTrue(value!=null,"Supply real pinned SDK for $role")
        return requireNotNull(value)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedStackTransferPass {
        val m=root.resolve("rule-inputs")
        Files.writeString(m,listOf(Forge1165OwnedStackTransferPass.handlerProfile,old,target,"").joinToString("\n"))
        return Forge1165OwnedStackTransferPass(m,handler=true)
    }
    private fun source(m:String=body):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,header+"\n"+m+"\n}")
    }
    @Test fun closedReloadRebindsTheRealNativeSaveLoad() {
        val f=source();val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.nbt.CompoundTag snap" in Files.readString(f))
    }
    @Test fun officialLegacySlotSizeStaysNative() {
        val f=source()
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("target.getStackInSlot(3)" in Files.readString(f))
    }
    @Test fun mutatedSnapshotNeverFeedsStockMigration() {
        val f=source(body.replace("target.deserializeNBT(snap);","""snap.putInt("Size",-1); target.deserializeNBT(snap);"""))
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun anonymousCallbacksAndReversedRolesNeverWrite() {
        val f=source(body.replace("new ItemStackHandler(1);","new ItemStackHandler(1) { @Override protected void onLoad(){ throw new RuntimeException(); } };"))
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertTrue(pass().apply(root).skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
