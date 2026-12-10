package org.modporter.runtime.forge1192.smithing;

import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/** Runtime owner of the distinct three-input recipe. Never replaces the stock two-input type. */
public final class SmithingCore {
    public static final String MODID = "modporter_smithing_runtime_1192";
    private static final DeferredRegister<RecipeType<?>> TYPES=DeferredRegister.create(ForgeRegistries.RECIPE_TYPES,MODID);
    private static final DeferredRegister<RecipeSerializer<?>> SERIALIZERS=DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS,MODID);
    public static final RegistryObject<RecipeType<ThreeInputTransform>> TRANSFORMS = TYPES.register("three_input", () ->
        new RecipeType<ThreeInputTransform>() {
            @Override public String toString() { return MODID + ":three_input"; }
        });
    public static final RegistryObject<RecipeSerializer<ThreeInputTransform>> TRANSFORM = SERIALIZERS.register("smithing_transform",
        ThreeInputTransform.Serializer::new);

    private SmithingCore() {}
    public static void register(IEventBus modBus) {
        TYPES.register(modBus);
        SERIALIZERS.register(modBus);
    }
}
