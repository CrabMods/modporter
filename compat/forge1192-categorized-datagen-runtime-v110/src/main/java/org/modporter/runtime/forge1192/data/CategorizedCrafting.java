package org.modporter.runtime.forge1192.data;

import com.google.gson.JsonObject;
import net.minecraft.data.recipes.FinishedRecipe;
import net.minecraft.data.recipes.ShapedRecipeBuilder;
import net.minecraft.data.recipes.ShapelessRecipeBuilder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.ItemLike;

import java.util.Locale;
import java.util.function.Consumer;

/** Functional counterpart of the modern categorized recipe writer. Uses the old actual builders. */
public final class CategorizedCrafting {
    private CategorizedCrafting() {}

    public enum Category {
        BUILDING_BLOCKS("building"), DECORATIONS("misc"), REDSTONE("redstone"), TRANSPORTATION("misc"),
        TOOLS("equipment"), COMBAT("equipment"), FOOD("misc"), BREWING("misc"), MISC("misc");
        private final String craftingBook;
        Category(String craftingBook) { this.craftingBook = craftingBook; }
        public String folder() { return name().toLowerCase(Locale.ROOT); }
    }

    public interface FolderOwner {
        String modporter$recipeFolder();
    }

    public static ShapedRecipeBuilder shaped(Category key, ItemLike result) {
        return shaped(key, result, 1);
    }

    public static ShapedRecipeBuilder shaped(Category key, ItemLike result, int count) {
        return new Shaped(key, result, count);
    }

    public static ShapelessRecipeBuilder shapeless(Category key, ItemLike result) {
        return shapeless(key, result, 1);
    }

    public static ShapelessRecipeBuilder shapeless(Category key, ItemLike result, int count) {
        return new Shapeless(key, result, count);
    }

    private static final class Shaped extends ShapedRecipeBuilder implements FolderOwner {
        private final Category category;
        Shaped(Category category, ItemLike result, int count) {
            super(result, count);
            this.category = java.util.Objects.requireNonNull(category);
        }
        @Override public String modporter$recipeFolder() { return category.folder(); }
        @Override public void save(Consumer<FinishedRecipe> consumer, ResourceLocation id) {
            super.save(r -> consumer.accept(new WithCategory(r, category, true)), id);
        }
    }

    private static final class Shapeless extends ShapelessRecipeBuilder implements FolderOwner {
        private final Category category;
        Shapeless(Category category, ItemLike result, int count) {
            super(result, count);
            this.category = java.util.Objects.requireNonNull(category);
        }
        @Override public String modporter$recipeFolder() { return category.folder(); }
        @Override public void save(Consumer<FinishedRecipe> consumer, ResourceLocation id) {
            super.save(r -> consumer.accept(new WithCategory(r, category, false)), id);
        }
    }

    private record WithCategory(FinishedRecipe original, Category category, boolean shaped) implements FinishedRecipe {
        @Override public void serializeRecipeData(JsonObject data) {
            data.addProperty("category", category.craftingBook);
            original.serializeRecipeData(data);
            if (shaped) data.addProperty("show_notification", true);
        }
        @Override public ResourceLocation getId() { return original.getId(); }
        @Override public RecipeSerializer<?> getType() { return original.getType(); }
        @Override public JsonObject serializeAdvancement() { return original.serializeAdvancement(); }
        @Override public ResourceLocation getAdvancementId() { return original.getAdvancementId(); }
    }
}
