package org.modporter.runtime.forge1192.data;

import net.minecraft.data.recipes.RecipeBuilder;
import net.minecraft.data.recipes.RecipeProvider;
import net.minecraft.data.recipes.FinishedRecipe;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import java.util.function.Consumer;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.ItemLike;
import org.modporter.runtime.forge1192.data.CategorizedCrafting.Category;

/** Forge 1.20.1 inherited native helpers, using 1.19.2 native builders and explicit categories. */
public final class CategorizedRecipeProviderBuilders {
    private CategorizedRecipeProviderBuilders() {}
    public static RecipeBuilder buttonBuilder(ItemLike out, Ingredient input) {
        return CategorizedCrafting.shapeless(Category.REDSTONE,out).requires(input);
    }
    public static RecipeBuilder doorBuilder(ItemLike out, Ingredient input) {
        return CategorizedCrafting.shaped(Category.REDSTONE,out,3).define('#',input).pattern("##").pattern("##").pattern("##");
    }
    public static RecipeBuilder trapdoorBuilder(ItemLike out, Ingredient input) {
        return CategorizedCrafting.shaped(Category.REDSTONE,out,2).define('#',input).pattern("###").pattern("###");
    }
    public static RecipeBuilder pressurePlateBuilder(Category kind,ItemLike out,Ingredient input) {
        return CategorizedCrafting.shaped(kind,out).define('#',input).pattern("##");
    }
    public static RecipeBuilder slabBuilder(Category kind,ItemLike out,Ingredient input) {
        return CategorizedCrafting.shaped(kind,out,6).define('#',input).pattern("###");
    }
    public static RecipeBuilder stairBuilder(ItemLike out,Ingredient input) {
        return CategorizedCrafting.shaped(Category.BUILDING_BLOCKS,out,4).define('#',input).pattern("#  ").pattern("## ").pattern("###");
    }
    public static void planksFromLogs(Consumer<FinishedRecipe> consumer,ItemLike out,TagKey<Item> in,int count) {
        Access.planks(consumer,out,in,count);
    }
    public static void wall(Consumer<FinishedRecipe> sink,Category kind,ItemLike out,ItemLike input) {
        Access.wallRecipe(sink,kind,out,input);
    }
    public static void slab(Consumer<FinishedRecipe> sink,Category kind,ItemLike out,ItemLike input) {
        Access.slabRecipe(sink,kind,out,input);
    }
    public static void twoByTwoPacker(Consumer<FinishedRecipe> sink,Category kind,ItemLike out,ItemLike input) {
        Access.pack(sink,kind,out,input);
    }
    public static void woodFromLogs(Consumer<FinishedRecipe> sink,ItemLike out,ItemLike input) {
        Access.bark(sink,out,input);
    }
    public static void woodenBoat(Consumer<FinishedRecipe> sink,ItemLike boat,ItemLike planks) {
        Access.boat(sink,boat,planks);
    }
    private static final class Access extends RecipeProvider {
        static void boat(Consumer<FinishedRecipe> sink,ItemLike out,ItemLike planks) {
            CategorizedCrafting.shaped(Category.TRANSPORTATION,out).define('#',planks).pattern("# #").pattern("###")
                .group("boat").unlockedBy("in_water",insideOf(net.minecraft.world.level.block.Blocks.WATER)).save(sink);
        }
        private Access(net.minecraft.data.DataGenerator generator){super(generator);}
        static void planks(Consumer<FinishedRecipe> sink,ItemLike out,TagKey<Item> input,int count) {
            CategorizedCrafting.shapeless(Category.BUILDING_BLOCKS,out,count).requires(input).group("planks").unlockedBy("has_logs",has(input)).save(sink);
        }
        static void wallRecipe(Consumer<FinishedRecipe> sink,Category kind,ItemLike out,ItemLike input) {
            CategorizedCrafting.shaped(kind,out,6).define('#',Ingredient.of(input)).pattern("###").pattern("###")
                .unlockedBy(getHasName(input),has(input)).save(sink);
        }
        static void slabRecipe(Consumer<FinishedRecipe> sink,Category kind,ItemLike out,ItemLike input) {
            CategorizedRecipeProviderBuilders.slabBuilder(kind,out,Ingredient.of(input)).unlockedBy(getHasName(input),has(input)).save(sink);
        }
        static void pack(Consumer<FinishedRecipe> sink,Category kind,ItemLike out,ItemLike input) {
            CategorizedCrafting.shaped(kind,out,1).define('#',input).pattern("##").pattern("##")
                .unlockedBy(getHasName(input),has(input)).save(sink);
        }
        static void bark(Consumer<FinishedRecipe> sink,ItemLike out,ItemLike input) {
            CategorizedCrafting.shaped(Category.BUILDING_BLOCKS,out,3).define('#',input).pattern("##").pattern("##")
                .group("bark").unlockedBy("has_log",has(input)).save(sink);
        }
    }
}
