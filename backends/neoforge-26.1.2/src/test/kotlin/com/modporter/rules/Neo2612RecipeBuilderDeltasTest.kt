package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecipeBuilderDeltasTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    @Test fun `printed recipe deltas retain smithing id identity default and explicit counts and unrelated builder calls`() {
        val source = temp.resolve("source").createDirectories()
        put(source,"gradle.properties","mod_id=example\n")
        val common = mapOf(
            "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient {}",
            "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<T> {}",
            "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
            "net/minecraft/data/recipes/RecipeCategory.java" to "package net.minecraft.data.recipes; public enum RecipeCategory { MISC }",
            "net/minecraft/data/recipes/RecipeOutput.java" to "package net.minecraft.data.recipes; public interface RecipeOutput {}"
        )
        val api=temp.resolve("api")
        common.forEach { (n,t)->put(api,n,t) }
        put(api,"net/minecraft/resources/ResourceLocation.java","package net.minecraft.resources; public class ResourceLocation {}")
        put(api,"net/minecraft/data/recipes/SmithingTransformRecipeBuilder.java","package net.minecraft.data.recipes; public class SmithingTransformRecipeBuilder { public void save(RecipeOutput out,net.minecraft.resources.ResourceLocation id) {} }")
        put(api,"net/minecraft/data/recipes/SingleItemRecipeBuilder.java","""
            package net.minecraft.data.recipes;
            public class SingleItemRecipeBuilder {
                public static SingleItemRecipeBuilder stonecutting(net.minecraft.world.item.crafting.Ingredient in,RecipeCategory category,net.minecraft.world.level.ItemLike result) { return null; }
                public static SingleItemRecipeBuilder stonecutting(net.minecraft.world.item.crafting.Ingredient in,RecipeCategory category,net.minecraft.world.level.ItemLike result,int count) { return null; }
            }
        """)
        val file=put(source,"src/main/java/example/Recipes.java","""
            package example;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.ItemLike;
            import net.minecraft.resources.ResourceLocation;
            public class Recipes {
                public static void run(SmithingTransformRecipeBuilder smith,RecipeOutput out,ResourceLocation id,Ingredient in,ItemLike item) {
                    smith.save(out,id);
                    SingleItemRecipeBuilder.stonecutting(in,RecipeCategory.MISC,item);
                    SingleItemRecipeBuilder.stonecutting(in,RecipeCategory.MISC,item,2);
                    Other.stonecutting(in,RecipeCategory.MISC,item);
                }
            }
            class Other {
                static void stonecutting(Ingredient in,RecipeCategory category,ItemLike item) { }
            }
        """)
        val solver=CombinedTypeSolver()
        val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(source.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val context=MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge","1.21.1"),PlatformCoordinate("neoforge","26.1.2")),allowExperimental=true)
        val result=Neo2612ApiTypesPass(context,{config},{solver}).apply(source)
        assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val printed=file.readText()
        assertTrue(printed.contains("smith.save(out,net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, id))"),printed)
        assertTrue(printed.contains("SingleItemRecipeBuilder.stonecutting(in,RecipeCategory.MISC,item, 1)"),printed)
        assertTrue(printed.contains("SingleItemRecipeBuilder.stonecutting(in,RecipeCategory.MISC,item,2)"),printed)
        assertTrue(printed.contains("Other.stonecutting(in,RecipeCategory.MISC,item)"),printed)
        val target=temp.resolve("target")
        common.forEach { (n,t)->put(target,n,t) }
        put(target,"net/minecraft/resources/Identifier.java","package net.minecraft.resources; public class Identifier {}")
        put(target,"net/minecraft/resources/ResourceKey.java","package net.minecraft.resources; public record ResourceKey<T>(Object registry,Identifier id) { public static <T> ResourceKey<T> create(Object registry,Identifier id) { return new ResourceKey<>(registry,id); } }")
        put(target,"net/minecraft/core/registries/Registries.java","package net.minecraft.core.registries; public class Registries { public static final Object RECIPE=new Object(); }")
        put(target,"net/minecraft/data/recipes/SmithingTransformRecipeBuilder.java","package net.minecraft.data.recipes; public class SmithingTransformRecipeBuilder { public net.minecraft.resources.ResourceKey<?> saved; public void save(RecipeOutput out,net.minecraft.resources.ResourceKey<?> key) {saved=key;} }")
        put(target,"net/minecraft/data/recipes/SingleItemRecipeBuilder.java","""
            package net.minecraft.data.recipes;
            public class SingleItemRecipeBuilder {
                public static final java.util.List<Integer> COUNTS=new java.util.ArrayList<>();
                public static SingleItemRecipeBuilder stonecutting(net.minecraft.world.item.crafting.Ingredient in,RecipeCategory category,net.minecraft.world.level.ItemLike result,int count) { COUNTS.add(count);return null; }
            }
        """)
        put(target,"probe/Driver.java","""
            package probe;
            public class Driver { public static void run() {
                var smith=new net.minecraft.data.recipes.SmithingTransformRecipeBuilder();var id=new net.minecraft.resources.Identifier();
                example.Recipes.run(smith,null,id,null,null);
                if(smith.saved.id()!=id || smith.saved.registry()!=net.minecraft.core.registries.Registries.RECIPE) throw new AssertionError("smithing id identity");
                if(!net.minecraft.data.recipes.SingleItemRecipeBuilder.COUNTS.equals(java.util.List.of(1,2))) throw new AssertionError("counts");
            } }
        """)
        val files=java.nio.file.Files.walk(target).use { paths->paths.filter {it.isRegularFile()&&it.extension=="java"}.map{it.toString()}.toList() }+file.toString()
        val classes=temp.resolve("classes").createDirectories();val diagnostics=java.io.ByteArrayOutputStream()
        assertEquals(0,assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null,diagnostics,diagnostics,*(listOf("-proc:none","-d",classes.toString())+files).toTypedArray()),diagnostics.toString())
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()),null).use {it.loadClass("probe.Driver").getMethod("run").invoke(null)}
    }
}
