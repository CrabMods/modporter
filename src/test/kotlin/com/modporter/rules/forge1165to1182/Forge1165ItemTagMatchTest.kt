package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ItemTagMatchTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.itemTagMatch."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165ItemTagMatchPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165ItemTagMatchPass.profile,old,target,"").joinToString("\n"))
        return Forge1165ItemTagMatchPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.item.ItemStack; import net.minecraft.item.Items; class W { "+code+" }")
        return f
    }

    @Test fun preservesNativeComparisonAndEvaluationSites() {
        val f=source("int n(int i){return i;} boolean a(){return ItemStack.areItemStackTagsEqual(new ItemStack(Items.STICK,n(1)),new ItemStack(Items.PAPER,n(2)));}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.world.item.ItemStack.tagMatches(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK,n(1)),new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.PAPER,n(2)))" in Files.readString(f))
    }

    @Test fun bindsOfficialSourceSpellingAndStockEmptyField() {
        val f=source("boolean f(){return ItemStack.tagMatches((ItemStack.EMPTY),new ItemStack(Items.PAPER));}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("ItemStack.tagMatches((net.minecraft.world.item.ItemStack.EMPTY),new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.PAPER))" in Files.readString(f))
    }

    @Test fun openNullableCustomAndOtherComparisonModeDoNotWrite() {
        val f=source("boolean f(ItemStack x){return ItemStack.areItemStackTagsEqual(null,x) || ItemStack.areItemStacksEqual(ItemStack.EMPTY,ItemStack.EMPTY);}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("boolean f(){return ItemStack.areItemStackTagsEqual(ItemStack.EMPTY,ItemStack.EMPTY);}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
