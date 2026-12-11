package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedVanillaInventoryTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.ownedVanillaInventory."+role)
        assumeTrue(p!=null,"Supply exact native SDK role $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedVanillaInventoryPass {
        val marker=root.resolve("route-inputs")
        Files.writeString(marker,listOf(Forge1165OwnedVanillaInventoryPass.profile,old,target,"").joinToString("\n"))
        return Forge1165OwnedVanillaInventoryPass(marker)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.inventory.Inventory; import net.minecraft.item.ItemStack; import net.minecraft.item.Items; class W { "+code+" }")
    }
    @Test fun writesAndScalarReadsKeepTheirNativeSemantics() {
        val f=source("int f(){Inventory c=new Inventory(1);c.setInventorySlotContents(0,new ItemStack(Items.PAPER,255));return c.decrStackSize(0,3).getCount();}")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("c.setItem(0,new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.PAPER,255));" in after)
        assertTrue("c.removeItem(0,3).getCount()" in after)
    }
    @Test fun officialEmptyInventoryHasNoSlotDependence() {
        val f=source("int f(){Inventory c=new Inventory(0);return c.getContainerSize();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.world.SimpleContainer(0)" in Files.readString(f))
    }
    @Test fun dynamicSlotOrCallbackDoesNotWrite() {
        val f=source("boolean f(int slot){Inventory c=new Inventory(2);c.addListener(inv->{});return c.getStackInSlot(slot).isEmpty();}")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun inversePhysicalRolesCannotWrite() {
        val f=source("int f(){Inventory c=new Inventory(1);return c.getSizeInventory();}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
