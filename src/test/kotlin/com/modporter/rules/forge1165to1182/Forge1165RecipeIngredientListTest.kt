package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165RecipeIngredientListTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.recipeIngredientList.mcp" else "modporter.recipeIngredientList.source")
        val target=System.getProperty("modporter.recipeIngredientList.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165RecipeIngredientPass.listProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165RecipeIngredientPass(marker,listOnly=true).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.util.NonNullList; import net.minecraft.item.crafting.Ingredient; import net.minecraft.item.Items; import net.minecraft.item.ItemStack; class Probe {$body}"
    private val ready="final NonNullList<Ingredient> xs=NonNullList.of(Ingredient.EMPTY,Ingredient.of(Items.PAPER),Ingredient.EMPTY);"
    @Test fun bothDialectChainsAreAtomic() {
        val body="boolean read(){${ready}xs.clear();return xs.get(0).test(ItemStack.EMPTY);}"
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace("NonNullList.of","NonNullList.from").replace("Ingredient.of","Ingredient.fromItems"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
    }
    @Test fun borrowedAndExposedValuesAreRejected() {
        for((n,s) in mapOf("borrow" to "boolean find(NonNullList<Ingredient> l){return l.get(0).test(ItemStack.EMPTY);}",
            "exposed" to "Object give(){${ready}return xs.get(1);}")) {
            val (a,r)=run(n,s);assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty());assertEquals(source(s),Files.readString(a))
        }
    }
    @Test fun outOfRangeAndShapeMutationAreRejected() {
        for((n,s) in mapOf("range" to "boolean find(){${ready}return xs.get(2).test(ItemStack.EMPTY);}",
            "mutate" to "int add(){${ready}xs.add(Ingredient.EMPTY);return xs.size();}")) {
            val (a,r)=run(n,s);assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty());assertEquals(source(s),Files.readString(a))
        }
    }
    @Test fun reversedAuthorityCannotWrite() {
        val s="int a(){${ready}return xs.size();}"
        val (a,r)=run("inverse",s,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(s),Files.readString(a))
    }
}
