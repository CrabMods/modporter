package mods.battlegear2.recipies;

import mods.battlegear2.api.IDyable;
import net.minecraft.init.Items;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.item.ItemStack;
import net.minecraft.util.NonNullList;
import net.minecraft.world.World;
import net.minecraftforge.common.ForgeHooks;

import java.util.ArrayList;

public final class DyeRecipie extends net.minecraftforge.registries.IForgeRegistryEntry.Impl<net.minecraft.item.crafting.IRecipe> implements net.minecraft.item.crafting.IRecipe
{
    // The authored recipe keys the original MC 1.8.9 sheep palette by dye.
    // Native 1.12.2 changes that palette; its sheep accessor is also client-only.
    private static float[] legacyRgb(EnumDyeColor color) {
        switch (color) {
            case WHITE: return new float[]{1F,1F,1F};
            case ORANGE: return new float[]{.85F,.50F,.20F};
            case MAGENTA: return new float[]{.70F,.30F,.85F};
            case LIGHT_BLUE: return new float[]{.40F,.60F,.85F};
            case YELLOW: return new float[]{.90F,.90F,.20F};
            case LIME: return new float[]{.50F,.80F,.10F};
            case PINK: return new float[]{.95F,.50F,.65F};
            case GRAY: return new float[]{.30F,.30F,.30F};
            case SILVER: return new float[]{.60F,.60F,.60F};
            case CYAN: return new float[]{.30F,.50F,.60F};
            case PURPLE: return new float[]{.50F,.25F,.70F};
            case BLUE: return new float[]{.20F,.30F,.70F};
            case BROWN: return new float[]{.40F,.30F,.20F};
            case GREEN: return new float[]{.40F,.50F,.20F};
            case RED: return new float[]{.60F,.20F,.20F};
            case BLACK: return new float[]{.10F,.10F,.10F};
            default: throw new IllegalArgumentException("Unmapped legacy dye color " + color);
        }
    }

    @Override
    public boolean matches(InventoryCrafting par1InventoryCrafting, World par2World)
    {
        ItemStack dyableStack = null;
        ArrayList<ItemStack> arraylist = new ArrayList<ItemStack>();
        boolean waterFound = false;

        for (int i = 0; i < par1InventoryCrafting.getSizeInventory(); ++i)
        {
            ItemStack stack = par1InventoryCrafting.getStackInSlot(i);

            if (!stack.isEmpty())
            {
                if (stack.getItem() instanceof IDyable)
                {

                    if (dyableStack != null)
                    {
                        return false;
                    }

                    dyableStack = stack;
                }
                else
                {
                    if(stack.getItem() == Items.WATER_BUCKET &&!waterFound){
                        waterFound = true;
                    }else if (stack.getItem() != Items.DYE)
                    {
                        return false;
                    }else{
                        arraylist.add(stack);
                    }
                }
            }
        }

        return dyableStack != null && (!arraylist.isEmpty() ^ waterFound);
    }

    @Override
    public ItemStack getCraftingResult(InventoryCrafting par1InventoryCrafting)
    {
        if (!matches(par1InventoryCrafting, null)) return ItemStack.EMPTY;
        ItemStack dyableStack = null;
        int[] aint = new int[3];
        int i = 0;
        int j = 0;
        IDyable dyeable = null;
        int k;
        int l;
        float f;
        float f1;
        int i1;
        boolean removeColour = false;

        for (k = 0; k < par1InventoryCrafting.getSizeInventory(); ++k)
        {
            ItemStack stack = par1InventoryCrafting.getStackInSlot(k);

            if (!stack.isEmpty())
            {
                if (stack.getItem() instanceof IDyable)
                {
                    dyeable = (IDyable)stack.getItem();

                    if (dyableStack != null)
                    {
                        return ItemStack.EMPTY;
                    }

                    dyableStack = stack.copy();
                    dyableStack.setCount(1);

                    if (dyeable.hasColor(stack))
                    {
                        l = dyeable.getColor(dyableStack);
                        f = (float)(l >> 16 & 255) / 255.0F;
                        f1 = (float)(l >> 8 & 255) / 255.0F;
                        float f2 = (float)(l & 255) / 255.0F;
                        i = (int)((float)i + Math.max(f, Math.max(f1, f2)) * 255.0F);
                        aint[0] = (int)((float)aint[0] + f * 255.0F);
                        aint[1] = (int)((float)aint[1] + f1 * 255.0F);
                        aint[2] = (int)((float)aint[2] + f2 * 255.0F);
                        ++j;
                    }
                }
                else
                {
                    if(stack.getItem() == Items.WATER_BUCKET){
                        removeColour = true;
                        continue;
                    }else if (stack.getItem() != Items.DYE)
                    {
                        return ItemStack.EMPTY;
                    }

                    float[] afloat = legacyRgb(EnumDyeColor.byDyeDamage(stack.getMetadata()));
                    int j1 = (int)(afloat[0] * 255.0F);
                    int k1 = (int)(afloat[1] * 255.0F);
                    i1 = (int)(afloat[2] * 255.0F);
                    i += Math.max(j1, Math.max(k1, i1));
                    aint[0] += j1;
                    aint[1] += k1;
                    aint[2] += i1;
                    ++j;
                }
            }
        }

        if (dyeable == null || (!removeColour && j == 0))
        {
            return ItemStack.EMPTY;
        }
        else
        {
            if(removeColour){
                dyeable.removeColor(dyableStack);
            }else{
                k = aint[0] / j;
                int l1 = aint[1] / j;
                l = aint[2] / j;
                f = (float)i / (float)j;
                f1 = (float)Math.max(k, Math.max(l1, l));
                k = (int)((float)k * f / f1);
                l1 = (int)((float)l1 * f / f1);
                l = (int)((float)l * f / f1);
                i1 = (k << 8) + l1;
                i1 = (i1 << 8) + l;
                dyeable.setColor(dyableStack, i1);
            }
            return dyableStack;
        }
    }

    @Override
    public boolean canFit(int width, int height) {
        return width * height >= 2;
    }

    @Override
    public boolean isDynamic() {
        return true;
    }

    @Override
    public ItemStack getRecipeOutput() {
        return ItemStack.EMPTY;
    }

    @Override
    public NonNullList<ItemStack> getRemainingItems(InventoryCrafting inv) {
        return ForgeHooks.defaultRecipeGetRemainingItems(inv);
    }
}
