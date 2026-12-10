package com.modporter.rules.backport.effects;

import java.util.Optional;
import java.util.function.Predicate;

/** The Forge 1.19.2 shared-runtime command ABI. Use only after checking the resolved package digest. */
public final class BoundInfiniteEffectCallsite {
    private BoundInfiniteEffectCallsite() {}

    /** A deliberately explicit release binding. No default, missing-effect registration or fallback. */
    public static BoundInfiniteEffectCallsite bind(byte[] sharedRuntime, String trustedReleaseSha256) {
        CanonicalRuntimeArtifact.verifiedCopy(sharedRuntime, trustedReleaseSha256);
        return new BoundInfiniteEffectCallsite();
    }

    public Optional<String> rewrite(String line, Predicate<String> exactTargetEffectRegistry) {
        return InfiniteEffectCommandSite.find(line, exactTargetEffectRegistry).map(site -> {
            int durationStart=site.durationStart();
            while (durationStart>site.verbEnd() &&
                (line.charAt(durationStart-1)==' '||line.charAt(durationStart-1)=='\t')) durationStart--;
            return line.substring(0,site.commandStart())+"modporter_effect give_infinite"+
                line.substring(site.verbEnd(),durationStart)+line.substring(site.durationEnd());
        });
    }
}
