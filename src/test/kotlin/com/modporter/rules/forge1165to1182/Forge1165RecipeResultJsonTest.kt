package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165RecipeResultJsonTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.recipeResultJson."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target"), oldGson:String=sdk("oldGson"), targetGson:String=sdk("targetGson")):Forge1165RecipeResultJsonPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165RecipeResultJsonPass.profile,old,target,oldGson,targetGson,"").joinToString("\n"))
        return Forge1165RecipeResultJsonPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.item.crafting.ShapedRecipe; import net.minecraft.util.JSONUtils; import com.google.gson.JsonParser; class W { "+code+" }")
        return f
    }

    @Test fun composesLegacyNativeJsonResultLookupAndRecipeCount() {
        val f=source("""int f(){return ShapedRecipe.deserializeItem(JSONUtils.getJsonObject(new JsonParser()
          .parse("{\"result\":{\"item\":\"minecraft:paper\",\"count\":8}}").getAsJsonObject(),"result")).getCount();}""")
        val before=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.world.item.crafting.ShapedRecipe.itemStackFromJson(net.minecraft.util.GsonHelper.getAsJsonObject" in Files.readString(f))
    }

    @Test fun oldOfficialItemFromJsonHasItsOwnSourceBinding() {
        val f=source("""boolean f(){return ShapedRecipe.itemFromJson(new JsonParser()
          .parse("{\"item\":\"minecraft:stick\"}").getAsJsonObject()).isEmpty();}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.world.item.crafting.ShapedRecipe.itemStackFromJson" in Files.readString(f))
    }

    @Test fun refusesAirAndNonJsonWhitespaceWithoutWrites() {
        val f=source("""int f(){return ShapedRecipe.deserializeItem(new JsonParser().parse("{\"item\":\"minecraft:air\"}").getAsJsonObject()).getCount();}
          int g(){return ShapedRecipe.deserializeItem(new JsonParser().parse("{\u000B\"item\":\"minecraft:paper\"}").getAsJsonObject()).getCount();}""")
        val before=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun doesNotSubstituteUnverifiedGsonRoles() {
        val f=source("""int f(){return ShapedRecipe.deserializeItem(new JsonParser().parse("{\"item\":\"minecraft:paper\"}").getAsJsonObject()).getCount();}""")
        val before=Files.readString(f)
        val r=pass(oldGson=sdk("targetGson"),targetGson=sdk("oldGson")).apply(root)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
