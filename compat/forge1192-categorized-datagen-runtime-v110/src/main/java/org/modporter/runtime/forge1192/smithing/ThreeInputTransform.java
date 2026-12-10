package org.modporter.runtime.forge1192.smithing;

import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import com.google.gson.JsonSyntaxException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.ForgeHooks;
import java.util.stream.Stream;

/** Semantics of the actual modern transform with three distinct inputs and deep-copy base NBT. */
public final class ThreeInputTransform implements Recipe<Container> {
    private final ResourceLocation id;
    private final Ingredient template, base, addition;
    private final ItemStack result;

    public ThreeInputTransform(ResourceLocation id, Ingredient template, Ingredient base, Ingredient addition, ItemStack result) {
        this.id=id;
        this.template=template;
        this.base=base;
        this.addition=addition;
        this.result=result;
    }

    @Override public boolean matches(Container inventory, Level level) {
        return inventory.getContainerSize() >= 3 && isTemplateIngredient(inventory.getItem(0))
            && isBaseIngredient(inventory.getItem(1)) && isAdditionIngredient(inventory.getItem(2));
    }
    @Override public ItemStack assemble(Container inventory) {
        final ItemStack output = result.copy();
        final CompoundTag source = inventory.getItem(1).getTag();
        if (source!=null) output.setTag(source.copy());
        return output;
    }
    public boolean isTemplateIngredient(ItemStack stack) { return template.test(stack); }
    public boolean isBaseIngredient(ItemStack stack) { return base.test(stack); }
    public boolean isAdditionIngredient(ItemStack stack) { return addition.test(stack); }

    @Override public boolean canCraftInDimensions(int width, int height) { return width >= 3 && height >= 1; }
    @Override public ItemStack getResultItem() { return result; }
    @Override public ItemStack getToastSymbol() { return new ItemStack(Blocks.SMITHING_TABLE); }
    @Override public boolean isIncomplete() { return Stream.of(template,base,addition).anyMatch(ForgeHooks::hasNoElements); }
    @Override public ResourceLocation getId() { return id; }
    @Override public RecipeSerializer<?> getSerializer() { return SmithingCore.TRANSFORM.get(); }
    @Override public RecipeType<?> getType() { return SmithingCore.TRANSFORMS.get(); }

    public static final class Serializer implements RecipeSerializer<ThreeInputTransform> {
        private static JsonElement field(JsonObject data,String name) {
            if(!data.has(name)) throw new JsonSyntaxException("Missing " + name + ", expected to find a JsonElement");
            return data.get(name);
        }
        @Override public ThreeInputTransform fromJson(ResourceLocation id, JsonObject data) {
            return new ThreeInputTransform(id, Ingredient.fromJson(field(data,"template")),
                Ingredient.fromJson(field(data,"base")),
                Ingredient.fromJson(field(data,"addition")),
                ShapedRecipe.itemStackFromJson(GsonHelper.getAsJsonObject(data,"result")));
        }
        @Override public ThreeInputTransform fromNetwork(ResourceLocation id, FriendlyByteBuf buffer) {
            return new ThreeInputTransform(id,Ingredient.fromNetwork(buffer),Ingredient.fromNetwork(buffer),
                Ingredient.fromNetwork(buffer),buffer.readItem());
        }
        @Override public void toNetwork(FriendlyByteBuf buffer, ThreeInputTransform value) {
            value.template.toNetwork(buffer);
            value.base.toNetwork(buffer);
            value.addition.toNetwork(buffer);
            buffer.writeItem(value.result);
        }
    }
}
