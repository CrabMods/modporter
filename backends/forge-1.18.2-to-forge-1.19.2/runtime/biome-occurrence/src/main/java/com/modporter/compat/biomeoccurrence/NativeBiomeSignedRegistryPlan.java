package com.modporter.compat.biomeoccurrence;

import com.modporter.compat.biomeoccurrence.provenance.OldBiomeReceipt;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;

/** Explicit, atomic dispatch plan. Nothing here hooks launch, initialization, or a default issuer. */
final class NativeBiomeSignedRegistryPlan {
    private static final int MAX_RAW=1_000_000;
    private static final long MAX_PLAN_BYTES=16_000_000L;

    static final class Input {
        private final OldBiomeReceipt.Selection selection;
        private final OldBiomeReceipt.Submission proof;
        private final byte[] oldRaw;
        private final byte[] targetRaw;
        Input(OldBiomeReceipt.Selection selection,byte[] receipt,byte[] oldRaw,byte[] targetRaw) {
            Objects.requireNonNull(selection);
            if(oldRaw==null || targetRaw==null || oldRaw.length==0 || targetRaw.length==0 ||
               oldRaw.length>MAX_RAW || targetRaw.length>MAX_RAW)throw new IllegalArgumentException("Invalid named biome bytes");
            this.selection=selection;
            this.proof=new OldBiomeReceipt.Submission(receipt,selection);
            this.oldRaw=oldRaw.clone();
            this.targetRaw=targetRaw.clone();
        }
    }

    private final PinnedLegacyBiomeIssuer issuer;
    private boolean used;
    private NativeBiomeSignedRegistryPlan(PinnedLegacyBiomeIssuer issuer){this.issuer=issuer;}

    static Optional<NativeBiomeSignedRegistryPlan> prepare(OldBiomeReceipt.Receiver receiver,List<Input> inputs) {
        Objects.requireNonNull(receiver);Objects.requireNonNull(inputs);
        if(inputs.isEmpty()||inputs.size()>4096)return Optional.empty();
        var stable=List.copyOf(inputs);
        long budget=0L;
        var proofs=new ArrayList<OldBiomeReceipt.Submission>(stable.size());
        for(var row:stable) {
            budget+=row.oldRaw.length+row.targetRaw.length;
            if(budget>MAX_PLAN_BYTES)return Optional.empty();
            proofs.add(row.proof);
        }
        return receiver.admitBatch(proofs,captures->{
            var reviewed=new ArrayList<PinnedLegacyBiomeIssuer.ReviewedEntry>(captures.size());
            for(int i=0;i<captures.size();i++) {
                var input=stable.get(i);
                var nativeOld=captures.get(i);
                if(!nativeOld.selection().equals(input.selection))return Optional.empty();
                var key=ResourceKey.create(Registry.BIOME_REGISTRY,new ResourceLocation(input.selection.element()));
                var origin=new ReviewedNativeBiomeOriginReader.TrustedOldLoaderReceipt(input.selection.oldRawSha256(),
                        key,new ResourceLocation(nativeOld.eventName()),nativeOld.originalCategory());
                var exact=ReviewedNativeBiomeOriginReader.verify(origin,input.oldRaw,input.targetRaw);
                if(exact.isEmpty())return Optional.empty();
                reviewed.add(exact.orElseThrow());
            }
            return Optional.of(new NativeBiomeSignedRegistryPlan(
                    new PinnedLegacyBiomeIssuer(reviewed,NativeLegacyBiomePublisher::publishThenBuild)));
        });
    }

    /** Single explicit native registry transaction. Ordinary and unowned native decodes remain stock. */
    <T> T runOnce(Supplier<T> nativeLoad) {
        Objects.requireNonNull(nativeLoad);
        synchronized(this){
            if(used)throw new IllegalStateException("Already used named biome admission plan");
            used=true;
        }
        return NativeBiomeRegistryLoadSeam.withAuthenticatedIssuer(issuer,nativeLoad);
    }
}
