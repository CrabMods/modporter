package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165RecipeIngredientTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.recipeIngredient."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165RecipeIngredientPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165RecipeIngredientPass.profile,old,target,"").joinToString("\n"))
        return Forge1165RecipeIngredientPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        val imports="import net.minecraft.item.crafting.Ingredient; import net.minecraft.item.ItemStack; import net.minecraft.item.Items; "
        Files.writeString(f,imports+"class W { "+code+" }")
        return f
    }

    @Test fun keepsExactItemAndStackFactoriesAsSeparateOverloads() {
        val f=source("boolean a(){ return Ingredient.fromItems(Items.DIRT,Items.STICK).test(new ItemStack(Items.STICK)); } boolean b(){return Ingredient.fromStacks(new ItemStack(Items.STICK,2)).test(ItemStack.EMPTY);}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val out=Files.readString(f)
        assertTrue("Ingredient.of(net.minecraft.world.item.Items.DIRT,net.minecraft.world.item.Items.STICK)" in out)
        assertTrue("Ingredient.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK,2))" in out)
    }

    @Test fun officialLocalWithLengthOnlyDoesNotExposeTheStackArray() {
        val f=source("int f(){Ingredient x=Ingredient.of(Items.FILLED_MAP); return x.getItems().length;}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("Ingredient.of(net.minecraft.world.item.Items.FILLED_MAP); return x.getItems().length;" in Files.readString(f))
    }

    @Test fun streamAndEscapedIngredientRemainUnchanged() {
        val f=source("Object f(){return Ingredient.fromItems(Items.GRASS_BLOCK);} boolean g(){return Ingredient.fromStacks(java.util.stream.Stream.of(new ItemStack(Items.PAPER))).test(ItemStack.EMPTY);}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("boolean f(){return Ingredient.fromItems(Items.DIRT).test(ItemStack.EMPTY);}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
