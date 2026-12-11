package com.modporter.rules;

import java.nio.file.Path;
import java.util.Objects;

/** Portable read-only review contract shared by the host and optional rule pack providers. */
public final class HistoricalInlineCarrierPreview {
    private HistoricalInlineCarrierPreview(){}

    public enum Outcome {
        REGISTRY_REFERENCE,
        NAMED_INLINE,
        HOLD_UNVERIFIED_NATIVE_ORIGIN
    }

    public record Request(Path originalPatchedSdk,Path originalBaseSdk,Path targetSdk,byte[] exactOriginal,
                         byte[] exactTarget,String operatorOriginalSha256,String operatorTargetSha256) {
        public Request {
            exactOriginal=Objects.requireNonNull(exactOriginal).clone();
            exactTarget=Objects.requireNonNull(exactTarget).clone();
        }
        @Override public byte[] exactOriginal(){return exactOriginal.clone();}
        @Override public byte[] exactTarget(){return exactTarget.clone();}
    }

    /** Metadata only. No variant of this type can activate a native listener or publish an origin receipt. */
    public record Decision(Outcome outcome,String carrierId,String relativeSlot,String historicalCategory,
                           String exactOriginalSha256,String exactTargetSha256) {
        public Decision {
            Objects.requireNonNull(outcome);
            Objects.requireNonNull(carrierId);
            Objects.requireNonNull(relativeSlot);
            Objects.requireNonNull(exactOriginalSha256);
            Objects.requireNonNull(exactTargetSha256);
        }
    }
}
