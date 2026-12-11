package com.modporter.compat.worldgen;

import com.google.gson.JsonElement;
import com.mojang.serialization.DataResult;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.DataGenerator;
import net.minecraft.data.DataProvider;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/** Datagen entry point for proven closed feature graphs. Caller preserves the source server-only
 * provider gate and exact namespace set. No global runtime registration. */
public final class FeaturePatchDataProvider implements DataProvider {
 private final DataGenerator generator;
 private final Set<String> namespaces;
 private final FeaturePatchWriter.CallbackOrder order;
 private final Consumer<FeaturePatchWriter.Context<ConfiguredFeature<?,?>>> configured;
 private final Consumer<FeaturePatchWriter.Context<PlacedFeature>> placed;

 public FeaturePatchDataProvider(DataGenerator generator, Set<String> namespaces,
                                 FeaturePatchWriter.CallbackOrder order,
                                 Consumer<FeaturePatchWriter.Context<ConfiguredFeature<?,?>>> configured,
                                 Consumer<FeaturePatchWriter.Context<PlacedFeature>> placed) {
  this.generator=Objects.requireNonNull(generator);
  this.namespaces=Set.copyOf(namespaces);
  if(this.namespaces.isEmpty() || this.namespaces.stream().anyMatch(n -> !n.matches("[a-z0-9_.-]+") || n.equals(".") || n.equals("..")))
   throw new IllegalArgumentException("Non-canonical feature datagen namespaces");
  this.order=Objects.requireNonNull(order);
  this.configured=Objects.requireNonNull(configured);
  this.placed=Objects.requireNonNull(placed);
 }
 @Override public String getName(){return "Worldgen feature registry entries";}
 @Override public void run(CachedOutput cache) throws IOException {
  var root=generator.getOutputFolder().normalize();
  var output=FeaturePatchWriter.encodeSelected(order,configured,placed,k -> namespaces.contains(k.location().getNamespace()));
  var plan=new LinkedHashMap<Path,JsonElement>();
  plan(root,"configured_feature",output.configured(),plan);
  plan(root,"placed_feature",output.placed(),plan);
  // Complete the codec/path validation before the first native write. File I/O still follows
  // the ordinary DataProvider failure contract; no general filesystem transaction is implied.
  for(var file:plan.keySet())ensurePlain(root,file);
  for(var item:plan.entrySet())DataProvider.saveStable(cache,item.getValue(),item.getKey());
 }
 private void plan(Path root,String type,Map<? extends ResourceKey<?>,DataResult<JsonElement>> entries,
                   Map<Path,JsonElement> files) throws IOException {
  for(var entry:entries.entrySet()) {
   var key=entry.getKey().location();
   if(!namespaces.contains(key.getNamespace())) continue;
   var raw=key.getPath();
   for(var part:raw.split("/",-1))
    if(!part.matches("[a-z0-9_.-]+") || part.equals(".") || part.equals(".."))
     throw new IOException("Non-canonical feature datagen path "+key);
   var file=root.resolve("data").resolve(key.getNamespace()).resolve("worldgen").resolve(type).resolve(raw+".json").normalize();
   if(!file.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize()) || files.containsKey(file)) throw new IOException("Non-unique feature output path "+key);
   var result=entry.getValue();
   if(result.error().isPresent())throw new IOException("Feature codec failed for "+key+": "+result.error().get().message());
   files.put(file,result.result().orElseThrow(()->new IOException("Feature codec had no value for "+key)));
  }
 }
 private static void ensurePlain(Path root,Path path) throws IOException {
  for(var at=path.toAbsolutePath().normalize();at!=null;at=at.getParent())
   if(Files.isSymbolicLink(at))throw new IOException("Symlink in feature output path: "+at);
  if(!path.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize()))throw new IOException("Feature output outside its data generation directory");
 }
}
