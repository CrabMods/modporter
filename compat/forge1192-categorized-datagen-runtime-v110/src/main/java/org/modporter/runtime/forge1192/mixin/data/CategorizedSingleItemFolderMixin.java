package org.modporter.runtime.forge1192.mixin.data;

import net.minecraft.data.recipes.SingleItemRecipeBuilder;
import net.minecraft.world.item.CreativeModeTab;
import org.modporter.runtime.forge1192.data.CategorizedCrafting.FolderOwner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(SingleItemRecipeBuilder.class)
abstract class CategorizedSingleItemFolderMixin {
    @Redirect(method="save(Ljava/util/function/Consumer;Lnet/minecraft/resources/ResourceLocation;)V",
        at=@At(value="INVOKE",target="Lnet/minecraft/world/item/CreativeModeTab;getRecipeFolderName()Ljava/lang/String;"),
        require=1,allow=1)
    private String modporter$nativeFolder(CreativeModeTab vanilla) {
        if ((Object)this instanceof FolderOwner owner) return owner.modporter$recipeFolder();
        return vanilla.getRecipeFolderName();
    }
}
