package org.modporter.runtime.forge1192.data;

import net.minecraft.data.recipes.SingleItemRecipeBuilder;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.ItemLike;
import org.modporter.runtime.forge1192.data.CategorizedCrafting.Category;
import org.modporter.runtime.forge1192.data.CategorizedCrafting.FolderOwner;

/** The native old serializer and ingredients stay intact; stonecutting category owns advancement folder only. */
public final class CategorizedSingleItem {
    private CategorizedSingleItem() {}
    public static SingleItemRecipeBuilder stonecutting(Ingredient input,Category category,ItemLike result) {
        return stonecutting(input,category,result,1);
    }
    public static SingleItemRecipeBuilder stonecutting(Ingredient input,Category category,ItemLike result,int count) {
        return new Stonecutting(input,category,result,count);
    }
    private static final class Stonecutting extends SingleItemRecipeBuilder implements FolderOwner {
        private final Category category;
        Stonecutting(Ingredient input,Category category,ItemLike result,int count) {
            super(RecipeSerializer.STONECUTTER,input,result,count);
            this.category=java.util.Objects.requireNonNull(category);
        }
        @Override public String modporter$recipeFolder(){return category.folder();}
    }
}
