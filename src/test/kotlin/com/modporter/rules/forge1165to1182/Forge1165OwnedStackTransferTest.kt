package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedStackTransferTest {
    @TempDir lateinit var root:Path
    private val header="import net.minecraft.item.ItemStack; import net.minecraft.item.Items; class W { "

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.ownedStackTransfer."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedStackTransferPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165OwnedStackTransferPass.profile,old,target,"").joinToString("\n"))
        return Forge1165OwnedStackTransferPass(marker)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent);Files.writeString(f,code)
        return f
    }
    @Test fun twoOwnedStacksPreserveSourceOrderAndAnalyzeNoWrite() {
        val code=header+"int f(int m){ItemStack a=new ItemStack(Items.PAPER,8);ItemStack b=new ItemStack(Items.PAPER,4);b.grow(m);a.shrink(m);return a.getCount()+b.getCount();} }"
        val f=source(code)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(code,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.PAPER,8)" in Files.readString(f))
        assertTrue("b.grow(m);a.shrink(m);" in Files.readString(f))
    }
    @Test fun splitResultCannotBeMutatedInThisProfile() {
        val code=header+"int f(){ItemStack a=new ItemStack(Items.PAPER,8);ItemStack b=a.split(3);b.grow(9);return b.getCount();} }"
        val f=source(code)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
    @Test fun officialSourceSplitReturnCanOnlyBeObserved() {
        val code=header+"int f(int x){ItemStack a=new ItemStack(Items.IRON_SWORD,8);ItemStack b=a.split(3);return b.getCount();} }"
        val f=source(code)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("b=a.split(3);return b.getCount();" in Files.readString(f))
    }
    @Test fun wrongPinnedRolesDoNotWrite() {
        val code=header+"int f(){ItemStack a=new ItemStack(Items.BUCKET,9);a.shrink(1);return a.getCount();} }"
        val f=source(code)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
}
