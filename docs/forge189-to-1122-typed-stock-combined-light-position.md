# Combined-light coordinate profile: virtual ABI hold

Selecting `forge1122-typed-stock-combined-light-position-v1` with the existing three-line
`--route-rule-inputs` manifest and the exact Forge 2318 / staged Forge 2859 compiler authorities
does not rewrite `World.getCombinedLight`. Analyze and Port report a structured refusal at the
first attributed old stock call. With no selector the default pipeline is unchanged. Unrelated
author methods and already-target sources do not gain a refusal.

The old public virtual descriptor is `(Lnet/minecraft/util/BlockPos;I)I`; the target descriptor
is `(Lnet/minecraft/util/math/BlockPos;I)I`. Ordinary compiler attribution on both sides
can confirm the stock declaring owner, but cannot prove that the runtime receiver is unchanged
or that another JAR does not implement the old override. Even making a fresh unaliased coordinate
does not close dispatch. A rewritten caller can bypass an old external implementation;
a normal Java compiler can verify the old descriptor on an independent descendant. A co-migrated
override in a controlled test does not establish the behavior of an unmodified external subclass.
No cast, substitute lookup, or new runtime is used to bypass this hold.
