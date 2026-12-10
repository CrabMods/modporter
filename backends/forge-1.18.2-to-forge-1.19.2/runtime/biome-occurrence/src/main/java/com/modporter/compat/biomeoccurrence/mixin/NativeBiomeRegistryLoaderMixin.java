package com.modporter.compat.biomeoccurrence.mixin;

import com.google.gson.JsonElement;
import com.modporter.compat.biomeoccurrence.NativeBiomeRegistryLoadSeam;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import java.util.Optional;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.resources.RegistryLoader;
import net.minecraft.resources.RegistryResourceAccess;
import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(RegistryLoader.class)
public abstract class NativeBiomeRegistryLoaderMixin {
    @Redirect(method="overrideElementFromResources(Lnet/minecraft/core/WritableRegistry;Lnet/minecraft/resources/ResourceKey;Lcom/mojang/serialization/Codec;Lnet/minecraft/resources/ResourceKey;Ljava/util/Optional;Lcom/mojang/serialization/DynamicOps;)Lcom/mojang/serialization/DataResult;",
      at=@At(value="INVOKE",
          target="Lnet/minecraft/resources/RegistryResourceAccess$EntryThunk;parseElement(Lcom/mojang/serialization/DynamicOps;Lcom/mojang/serialization/Decoder;)Lcom/mojang/serialization/DataResult;"),
      require=1,expect=1,allow=1)
    private <E> DataResult<RegistryResourceAccess.ParsedEntry<E>> modporter$preserveHistoricalNativeOccurrence(
        RegistryResourceAccess.EntryThunk<E> thunk,DynamicOps<JsonElement> ops,Decoder<E> decoder,
        WritableRegistry<E> registry,ResourceKey<? extends Registry<E>> registryKey,
        Codec<E> codec,ResourceKey<E> elementKey,Optional<RegistryResourceAccess.EntryThunk<E>> resource,
        DynamicOps<JsonElement> nativeOps) {
        return NativeBiomeRegistryLoadSeam.parse(thunk,ops,decoder,registryKey,elementKey);
    }
}
