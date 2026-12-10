package org.modporter.runtime.forge1192.smithing;

import com.google.gson.JsonObject;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementRewards;
import net.minecraft.advancements.CriterionTriggerInstance;
import net.minecraft.advancements.RequirementsStrategy;
import net.minecraft.advancements.critereon.RecipeUnlockedTrigger;
import net.minecraft.core.Registry;
import net.minecraft.data.recipes.FinishedRecipe;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import org.modporter.runtime.forge1192.data.CategorizedCrafting.Category;
import java.util.function.Consumer;

public final class ThreeInputTransformBuilder {
    private final Ingredient template,base,addition;
    private final Item result;
    private final Category category;
    private final Advancement.Builder advancement=Advancement.Builder.advancement();
    private ThreeInputTransformBuilder(Ingredient template,Ingredient base,Ingredient addition,Category category,Item result) {
        this.template=template; this.base=base; this.addition=addition; this.category=category; this.result=result;
    }
    public static ThreeInputTransformBuilder smithing(Ingredient template,Ingredient base,Ingredient addition,Category category,Item result) {
        return new ThreeInputTransformBuilder(template,base,addition,category,result);
    }
    public ThreeInputTransformBuilder unlocks(String name,CriterionTriggerInstance trigger) {
        advancement.addCriterion(name,trigger);
        return this;
    }
    public void save(Consumer<FinishedRecipe> output,String id) {
        save(output,new ResourceLocation(id));
    }
    public void save(Consumer<FinishedRecipe> output,ResourceLocation id) {
        if(advancement.getCriteria().isEmpty()) throw new IllegalStateException("No way of obtaining recipe "+id);
        advancement.parent(new ResourceLocation("recipes/root"))
            .addCriterion("has_the_recipe",RecipeUnlockedTrigger.unlocked(id))
            .rewards(AdvancementRewards.Builder.recipe(id)).requirements(RequirementsStrategy.OR);
        ResourceLocation criterionId=new ResourceLocation(id.getNamespace(),"recipes/"+category.folder()+"/"+id.getPath());
        output.accept(new Result(id,template,base,addition,result,advancement,criterionId));
    }
    private record Result(ResourceLocation id,Ingredient template,Ingredient base,Ingredient addition,
                          Item result,Advancement.Builder advancement,ResourceLocation advancementId) implements FinishedRecipe {
        @Override public void serializeRecipeData(JsonObject data) {
            data.add("template",template.toJson());
            data.add("base",base.toJson());
            data.add("addition",addition.toJson());
            JsonObject item=new JsonObject();
            item.addProperty("item",Registry.ITEM.getKey(result).toString());
            data.add("result",item);
        }
        @Override public ResourceLocation getId() { return id; }
        @Override public RecipeSerializer<?> getType() { return SmithingCore.TRANSFORM.get(); }
        @Override public JsonObject serializeAdvancement() { return advancement.serializeToJson(); }
        @Override public ResourceLocation getAdvancementId() { return advancementId; }
    }
}
