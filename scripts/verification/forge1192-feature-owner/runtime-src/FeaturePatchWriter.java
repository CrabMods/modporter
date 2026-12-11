package com.modporter.compat.worldgen;

import com.google.gson.JsonElement;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.data.BuiltinRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * A private datagen writer for an authenticated, closed configured/placed-feature graph.
 * This is not a HolderLookup.Provider: fallback keys may be used by encoders but never become
 * authored entries or global registrations. Unknown callback topology must not use this writer.
 */
public final class FeaturePatchWriter {
 public enum CallbackOrder { CONFIGURED_THEN_PLACED, PLACED_THEN_CONFIGURED }
 public interface Context<T> {
  Holder.Reference<ConfiguredFeature<?,?>> configured(ResourceKey<ConfiguredFeature<?,?>> key);
  Holder.Reference<PlacedFeature> placed(ResourceKey<PlacedFeature> key);
  Holder.Reference<T> register(ResourceKey<T> key,T value,Lifecycle lifecycle);
 }
 public record Output(Map<ResourceKey<ConfiguredFeature<?,?>>, DataResult<JsonElement>> configured,
                      Map<ResourceKey<PlacedFeature>, DataResult<JsonElement>> placed) {}
 private FeaturePatchWriter() {}
 private static final class Scope<T> implements Context<T> {
  private final StagedRegistry<ConfiguredFeature<?,?>> c;
  private final StagedRegistry<PlacedFeature> p;
  private final StagedRegistry<T> own;
  private final Map<ResourceKey<T>,T> authored;
  private boolean active = true;
  Scope(StagedRegistry<ConfiguredFeature<?,?>> c, StagedRegistry<PlacedFeature> p, StagedRegistry<T> own, Map<ResourceKey<T>,T> authored) {
   this.c=c; this.p=p; this.own=own; this.authored=authored;
  }
  private void requireActive(){if(!active)throw new IllegalStateException("Feature bootstrap callback expired");}
  @Override public Holder.Reference<ConfiguredFeature<?,?>> configured(ResourceKey<ConfiguredFeature<?,?>> key){requireActive(); return c.lookup(key);}
  @Override public Holder.Reference<PlacedFeature> placed(ResourceKey<PlacedFeature> key){requireActive(); return p.lookup(key);}
  @Override public Holder.Reference<T> register(ResourceKey<T> key,T value,Lifecycle lifecycle){
   requireActive(); var ref=own.register(key,value,lifecycle); authored.put(key,value); return ref;
  }
  void run(Consumer<Context<T>> callback){try{callback.accept(this);}finally{active=false;}}
 }
 public static Output encode(CallbackOrder order, Consumer<Context<ConfiguredFeature<?,?>>> configured,
                            Consumer<Context<PlacedFeature>> placed) {
  return encodeSelected(order,configured,placed,key->true);
 }
 static Output encodeSelected(CallbackOrder order, Consumer<Context<ConfiguredFeature<?,?>>> configured,
                            Consumer<Context<PlacedFeature>> placed, java.util.function.Predicate<ResourceKey<?>> emit) {
  Objects.requireNonNull(order); Objects.requireNonNull(configured); Objects.requireNonNull(placed);
  var c=new StagedRegistry<>(Registry.CONFIGURED_FEATURE_REGISTRY,Lifecycle.stable());
  var p=new StagedRegistry<>(Registry.PLACED_FEATURE_REGISTRY,Lifecycle.stable());
  var authoredC=new LinkedHashMap<ResourceKey<ConfiguredFeature<?,?>>,ConfiguredFeature<?,?>>();
  var authoredP=new LinkedHashMap<ResourceKey<PlacedFeature>,PlacedFeature>();
  var cc=new Scope<>(c,p,c,authoredC); var pp=new Scope<>(c,p,p,authoredP);
  switch(order) {
   case CONFIGURED_THEN_PLACED -> {cc.run(configured); pp.run(placed);}
   case PLACED_THEN_CONFIGURED -> {pp.run(placed); cc.run(configured);}
  }
  c.registerFallback(BuiltinRegistries.CONFIGURED_FEATURE);
  p.registerFallback(BuiltinRegistries.PLACED_FEATURE);
  StagedRegistry.seal(c,p);
  var registries=new RegistryAccess.ImmutableRegistryAccess(Map.of(c.sealedRegistry().key(),c.sealedRegistry(),p.sealedRegistry().key(),p.sealedRegistry()));
  var ops=RegistryOps.create(JsonOps.INSTANCE,registries);
  var outC=new LinkedHashMap<ResourceKey<ConfiguredFeature<?,?>>,DataResult<JsonElement>>();
  var outP=new LinkedHashMap<ResourceKey<PlacedFeature>,DataResult<JsonElement>>();
  authoredC.forEach((k,v)->{if(emit.test(k))outC.put(k,ConfiguredFeature.DIRECT_CODEC.encodeStart(ops,v));});
  authoredP.forEach((k,v)->{if(emit.test(k))outP.put(k,PlacedFeature.DIRECT_CODEC.encodeStart(ops,v));});
  return new Output(java.util.Collections.unmodifiableMap(outC),java.util.Collections.unmodifiableMap(outP));
 }
}
