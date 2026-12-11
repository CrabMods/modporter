package com.modporter.compat.worldgen;
import com.mojang.serialization.Lifecycle;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import java.util.LinkedHashMap;
import java.util.Objects;

/** Scoped native holder staging. Does not touch global registries. */
public final class StagedRegistry<T> {
 private record Pending<T>(T value, Lifecycle lifecycle) {}
 private enum Phase {OPEN, SEALED, FAILED}
 private final ResourceKey<Registry<T>> role;
 private final MappedRegistry<T> registry;
 private final LinkedHashMap<ResourceKey<T>, Holder.Reference<T>> references = new LinkedHashMap<>();
 private final LinkedHashMap<ResourceKey<T>, Pending<T>> pending = new LinkedHashMap<>();
 private Phase phase = Phase.OPEN;
 public StagedRegistry(ResourceKey<Registry<T>> role, Lifecycle lifecycle) {
  this.role=Objects.requireNonNull(role);
  this.registry=new MappedRegistry<>(role,Objects.requireNonNull(lifecycle),null);
 }
 public Holder.Reference<T> lookup(ResourceKey<T> key) {
  ensureOpen();
  if (!Objects.requireNonNull(key).isFor(role)) throw new IllegalArgumentException("Registry role mismatch: "+key+" vs "+role);
  return references.computeIfAbsent(key, k -> (Holder.Reference<T>) registry.getOrCreateHolderOrThrow(k));
 }
 public Holder.Reference<T> register(ResourceKey<T> key,T value,Lifecycle lifecycle) {
  var ref=lookup(key);
  if(pending.putIfAbsent(key,new Pending<>(Objects.requireNonNull(value),Objects.requireNonNull(lifecycle)))!=null)
   throw new IllegalStateException("Duplicate registration: "+key);
  return ref;
 }
 /** Resolves only already-requested, structurally matching keys from a private authoritative fallback. */
 public void registerFallback(Registry<T> fallback) {
  ensureOpen();
  if(!role.equals(Objects.requireNonNull(fallback).key()))
   throw new IllegalArgumentException("Fallback role mismatch: "+fallback.key());
  for(var key:references.keySet()) {
   if(pending.containsKey(key)) continue;
   fallback.getHolder(key).ifPresent(ref -> pending.put(key,new Pending<>(ref.value(),fallback.lifecycle(ref.value()))));
  }
 }
 public static void seal(StagedRegistry<?> first,StagedRegistry<?> second) {
  Objects.requireNonNull(first); Objects.requireNonNull(second);
  if (first==second || first.role.equals(second.role)) throw new IllegalArgumentException("Distinct registry roles required");
  first.ensureOpen(); second.ensureOpen();
  try {
   first.ensureComplete(); second.ensureComplete();
   first.commit(); second.commit();
  } catch(RuntimeException | Error failure) {
   first.phase=Phase.FAILED; second.phase=Phase.FAILED;
   throw failure;
  }
 }
 public Registry<T> sealedRegistry() {
  if(phase!=Phase.SEALED) throw new IllegalStateException("Registry is not sealed");
  return registry;
 }
 private void ensureOpen(){if(phase!=Phase.OPEN)throw new IllegalStateException("Registry staging is not open");}
 private void ensureComplete() {
  var unresolved=new java.util.LinkedHashSet<>(references.keySet());
  unresolved.removeAll(pending.keySet());
  if(!unresolved.isEmpty()) throw new IllegalStateException("Unreferenced keys "+unresolved);
 }
 private void commit(){
  pending.forEach((k,v)->{if(registry.register(k,v.value(),v.lifecycle())!=references.get(k))throw new IllegalStateException("Native holder identity changed: "+k);});
  registry.freeze();
  phase=Phase.SEALED;
 }
}
