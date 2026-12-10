package org.modporter.runtime.forge1192.data;

import com.google.gson.JsonObject;
import net.minecraft.data.recipes.FinishedRecipe;
import net.minecraft.data.recipes.SimpleCookingRecipeBuilder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.ItemLike;
import org.modporter.runtime.forge1192.data.CategorizedCrafting.Category;

/** Versioned folder and cooking-book category over the genuine old vanilla cooking builder. */
public final class CategorizedCooking {
    private CategorizedCooking() {}
    public interface OwnedOutput {
        void modporter$categories(Category category, String book);
    }
    private static SimpleCookingRecipeBuilder configure(SimpleCookingRecipeBuilder builder, Category category, String book) {
        if (!((Object) builder instanceof OwnedOutput sink))
            throw new IllegalStateException("ModPorter categorized cooking mixin not applied");
        sink.modporter$categories(java.util.Objects.requireNonNull(category), book);
        return builder;
    }
    public static SimpleCookingRecipeBuilder smelting(Ingredient input, Category category, ItemLike result, float experience, int ticks) {
        var b=SimpleCookingRecipeBuilder.smelting(input,result,experience,ticks);
        Item item=b.getResult();
        return configure(b,category,item.isEdible() ? "food" : item instanceof BlockItem ? "blocks" : "misc");
    }
    public static SimpleCookingRecipeBuilder blasting(Ingredient input, Category category, ItemLike result, float experience, int ticks) {
        var b=SimpleCookingRecipeBuilder.blasting(input,result,experience,ticks);
        return configure(b,category,b.getResult() instanceof BlockItem ? "blocks" : "misc");
    }
    public static SimpleCookingRecipeBuilder smoking(Ingredient input, Category category, ItemLike result, float experience, int ticks) {
        return configure(SimpleCookingRecipeBuilder.smoking(input,result,experience,ticks),category,"food");
    }
    public static SimpleCookingRecipeBuilder campfireCooking(Ingredient input, Category category, ItemLike result, float experience, int ticks) {
        return configure(SimpleCookingRecipeBuilder.campfireCooking(input,result,experience,ticks),category,"food");
    }
    public static FinishedRecipe withBookCategory(FinishedRecipe result,String book) {
        return new WithCategory(result,book);
    }
    private record WithCategory(FinishedRecipe original,String book) implements FinishedRecipe {
        @Override public void serializeRecipeData(JsonObject data) {
            data.addProperty("category",book);
            original.serializeRecipeData(data);
        }
        @Override public ResourceLocation getId() { return original.getId(); }
        @Override public RecipeSerializer<?> getType() { return original.getType(); }
        @Override public JsonObject serializeAdvancement() { return original.serializeAdvancement(); }
        @Override public ResourceLocation getAdvancementId() { return original.getAdvancementId(); }
    }
}
