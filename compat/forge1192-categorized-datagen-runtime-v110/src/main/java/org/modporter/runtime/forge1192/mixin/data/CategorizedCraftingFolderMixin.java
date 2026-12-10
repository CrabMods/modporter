package org.modporter.runtime.forge1192.mixin.data;

import net.minecraft.data.recipes.ShapedRecipeBuilder;
import net.minecraft.data.recipes.ShapelessRecipeBuilder;
import net.minecraft.world.item.CreativeModeTab;
import org.modporter.runtime.forge1192.data.CategorizedCrafting.FolderOwner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Preserve the authored recipe folder before vanilla would dereference a nullable old tab. */
@Mixin({ShapedRecipeBuilder.class, ShapelessRecipeBuilder.class})
abstract class CategorizedCraftingFolderMixin {
    @Redirect(method="save(Ljava/util/function/Consumer;Lnet/minecraft/resources/ResourceLocation;)V",
        at=@At(value="INVOKE", target="Lnet/minecraft/world/item/CreativeModeTab;getRecipeFolderName()Ljava/lang/String;"),
        require=1, allow=1)
    private String modporter$authoredFolder(CreativeModeTab tab) {
        if ((Object)this instanceof FolderOwner owned) return owned.modporter$recipeFolder();
        return tab.getRecipeFolderName();
    }
}
