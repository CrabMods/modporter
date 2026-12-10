package mods.battlegear2.utils;

import java.util.Objects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.oredict.ShapedOreRecipe;

/** Native recipe binding used only during the typed Forge recipe-registration event. */
public final class NativeRecipeBinder {
    private static final String MOD = "battlegear2";
    private static final ResourceLocation DEFAULT_GROUP = new ResourceLocation(MOD, "battlegear");
    private final RegistryEvent.Register<IRecipe> event;

    public NativeRecipeBinder(RegistryEvent.Register<IRecipe> event) { this.event = Objects.requireNonNull(event); }

    /** Keys must be owned stable authored IDs; never derive them from variant registration order. */
    public void shaped(String key, ItemStack result, Object... originalShapeAndIngredients) {
        if (result.isEmpty()) throw new IllegalArgumentException("Cannot register an empty Battlegear output");
        dynamic(key, new ShapedOreRecipe(DEFAULT_GROUP, result, originalShapeAndIngredients));
    }

    public void dynamic(String key, IRecipe recipe) {
        final ResourceLocation id = new ResourceLocation(MOD, key);
        if (event.getRegistry().containsKey(id) || recipe.getRegistryName() != null)
            throw new IllegalStateException("Recipe registration attempted twice: " + id);
        event.getRegistry().register(recipe.setRegistryName(id));
    }
}
