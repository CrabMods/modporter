package org.modporter.runtime.forge1192.mixin.data;
import net.minecraft.data.recipes.FinishedRecipe;
import net.minecraft.data.recipes.SimpleCookingRecipeBuilder;
import net.minecraft.world.item.CreativeModeTab;
import org.modporter.runtime.forge1192.data.CategorizedCrafting.Category;
import org.modporter.runtime.forge1192.data.CategorizedCooking;
import org.modporter.runtime.forge1192.data.CategorizedCooking.OwnedOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(SimpleCookingRecipeBuilder.class)
abstract class CategorizedCookingMixin implements OwnedOutput {
    @Unique private Category modporter$cookingCategory;
    @Unique private String modporter$cookingBook;

    @Override public void modporter$categories(Category category, String book) {
        modporter$cookingCategory = category;
        modporter$cookingBook = book;
    }
    @Redirect(method="save(Ljava/util/function/Consumer;Lnet/minecraft/resources/ResourceLocation;)V",
        at=@At(value="INVOKE",target="Lnet/minecraft/world/item/CreativeModeTab;getRecipeFolderName()Ljava/lang/String;"),
        require=1, allow=1)
    private String modporter$folder(CreativeModeTab original) {
        return modporter$cookingCategory == null ? original.getRecipeFolderName() : modporter$cookingCategory.folder();
    }
    @ModifyArg(method="save(Ljava/util/function/Consumer;Lnet/minecraft/resources/ResourceLocation;)V",
        at=@At(value="INVOKE",target="Ljava/util/function/Consumer;accept(Ljava/lang/Object;)V",remap=false),
        index=0, require=1, allow=1)
    private Object modporter$writeBookCategory(Object result) {
        return modporter$cookingCategory == null ? result : CategorizedCooking.withBookCategory((FinishedRecipe)result,modporter$cookingBook);
    }
}
