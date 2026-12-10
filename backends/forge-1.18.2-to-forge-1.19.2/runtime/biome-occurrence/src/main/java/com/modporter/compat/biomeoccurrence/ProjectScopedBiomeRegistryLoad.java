package com.modporter.compat.biomeoccurrence;

import com.google.gson.JsonElement;
import com.modporter.compat.biomeoccurrence.provenance.ProjectBiomeEvidence;
import com.modporter.compat.biomeoccurrence.provenance.NativeBiomeProjectSession;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.biome.Biome;

/** Explicit companion for the real named biome RegistryOps call. This is not a default hook. */
final class ProjectScopedBiomeRegistryLoad {
    private ProjectScopedBiomeRegistryLoad(){}

    /** The bundled provider route's verified capability enters the real target loader here. */
    static Optional<RegistryOps<JsonElement>> loadProviderLaunch(NativeBiomeProjectSession.TargetLaunch launch,
            RegistryAccess.Writable registries,ResourceManager nativePackView)throws IOException {
        if(launch==null)return Optional.empty();
        return loadExplicit(launch.targetRun(),launch.workerSubmissions(),registries,nativePackView);
    }

    /** Trusted local orchestrator path. This digest never substitutes for ProjectBiomeEvidence or sender verification. */
    static Optional<RegistryOps<JsonElement>> loadTrustedLocalProviderLaunch(NativeBiomeProjectSession.TargetLaunch launch,
            String coordinatorNonce,String expectedLaunchSha,RegistryAccess.Writable registries,
            ResourceManager nativePackView)throws IOException {
        if(launch==null||coordinatorNonce==null||!coordinatorNonce.matches("[0-9a-f]{64}")||
           expectedLaunchSha==null||!expectedLaunchSha.equals(launch.trustedLocalHandoffSha256(coordinatorNonce)))
            return Optional.empty();
        return loadProviderLaunch(launch,registries,nativePackView);
    }

    /** Only the trusted project target coordinator calls this after choosing measured versions and evidence.
     * An empty result is a refusal before any native loader invocation, not a silent stock fallback.
     * Native failures after admission propagate, preserving failed or partial semantics. */
    static Optional<RegistryOps<JsonElement>> loadExplicit(ProjectBiomeEvidence.TargetRun run,
            Map<String,ProjectBiomeEvidence.Submitted> fromMeasuredWorker,
            RegistryAccess.Writable registries,ResourceManager nativePackView)throws IOException {
        if(run==null||registries==null||nativePackView==null)return Optional.empty();
        var transport=run.admitTransport(fromMeasuredWorker);
        if(transport.isEmpty())return Optional.empty();
        var rows=transport.orElseThrow();
        var actualPaths=new LinkedHashMap<ResourceLocation,String>();
        var keys=new ArrayList<ResourceKey<Biome>>(rows.size());
        for(var row:rows) {
            var element=new ResourceLocation(row.expected().element());
            var path=NativeBiomeFrozenResources.pathOf(element);
            if(actualPaths.putIfAbsent(path,row.expectedTargetSha256())!=null)return Optional.empty();
            keys.add(ResourceKey.create(Registry.BIOME_REGISTRY,element));
        }
        var trial=NativeBiomeFrozenResources.freeze(nativePackView,actualPaths);
        if(trial.isEmpty())return Optional.empty();
        var frozen=trial.orElseThrow();
        var inputs=new ArrayList<NativeBiomeSignedRegistryPlan.Input>(rows.size());
        for(int i=0;i<rows.size();i++) {
            var row=rows.get(i);
            var bytes=frozen.selectedBytes(NativeBiomeFrozenResources.pathOf(keys.get(i).location()));
            inputs.add(new NativeBiomeSignedRegistryPlan.Input(row.expected(),row.receiptBytes(),row.oldBytes(),bytes));
        }
        var plan=NativeBiomeSignedRegistryPlan.prepare(run.receiver(),inputs);
        if(plan.isEmpty()||!run.claim())return Optional.empty();
        var nativeBiomes=registries.registryOrThrow(Registry.BIOME_REGISTRY);
        var prior=new LinkedHashMap<ResourceKey<Biome>,Biome>();
        for(var key:keys)prior.put(key,nativeBiomes.getOptional(key).orElse(null));
        var result=plan.orElseThrow().runOnce(()->RegistryOps.createAndLoad(JsonOps.INSTANCE,registries,frozen));
        for(var key:keys) {
            var holder=nativeBiomes.getHolderOrThrow(key);
            if(!holder.isBound()||holder.value()==prior.get(key)||!NativeLegacyBiomePublisher.readAuthenticatedMetadata(holder.value()).originalName().equals(key.location()))
                throw new IllegalStateException("Reviewed named biome failed actual native binding: "+key.location());
        }
        return Optional.of(result);
    }
}
