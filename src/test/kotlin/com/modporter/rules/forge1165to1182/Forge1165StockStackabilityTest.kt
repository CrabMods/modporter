package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165StockStackabilityTest {
    @TempDir lateinit var root:Path
    private val imp="""
        import net.minecraft.nbt.CompoundNBT;
        import net.minecraft.item.ItemStack;
        import net.minecraft.item.Items;
        import net.minecraftforge.items.ItemHandlerHelper;
    """.trimIndent()
    private val body="""boolean f(){
      ItemStack a=new ItemStack(Items.PAPER,1);
      ItemStack b=new ItemStack(Items.PAPER,64);
      CompoundNBT t=new CompoundNBT();
      t.putInt("Rate",2);
      b.setTag(t);
      return ItemHandlerHelper.canItemStacksStack(a,b)||ItemHandlerHelper.canItemStacksStackRelaxed(a,b);
    }"""
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.stockStackability."+role)
        assumeTrue(path!=null,"Provide pinned exact SDK role $role")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedStackTransferPass {
        val f=root.resolve("route-inputs")
        Files.writeString(f,listOf(Forge1165OwnedStackTransferPass.stackabilityProfile,old,target,"").joinToString("\n"))
        return Forge1165OwnedStackTransferPass(f,stackability=true)
    }
    private fun source(s:String=body):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,imp+"\nclass W { "+s+" }")
    }
    @Test fun differentNativePredicatesStayDistinctWithOwnedTag() {
        val f=source();val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("net.minecraft.nbt.CompoundTag t" in after)
        assertTrue(".canItemStacksStack(a,b)" in after && ".canItemStacksStackRelaxed(a,b)" in after)
    }
    @Test fun officialExactNativeRolesPreserveTheInput() {
        val f=source()
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.world.item.Items.PAPER" in Files.readString(f))
    }
    @Test fun sharedTagReferenceCannotBePromoted() {
        val f=source(body.replace("b.setTag(t);","b.setTag(t);a.setTag(t);"))
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun nullAndSwappedSdkAreKept() {
        val f=source("boolean f(){return ItemHandlerHelper.canItemStacksStack(ItemStack.EMPTY,null);}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertTrue(pass().apply(root).skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
