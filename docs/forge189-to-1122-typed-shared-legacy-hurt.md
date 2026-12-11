# Explicit Forge 1.8.9 → 1.12.2 non-virtual hurt amount

Select `forge1122-typed-shared-legacy-hurt-v1` with a three-line
`--route-rule-inputs` file: profile, absolute exact old named SDK path,
absolute [exact staged target compiler authority](forge189-to-1122-typed-mouse-hit-block-snapshot.md).
Provide the exact [versioned 1.6.0 artifact and receipt](../backends/forge-1.8.9-to-1.12.2/runtime/v1.6.0/README.md)
using `--port-catalog`. Default and previously registered runtime profiles
are unchanged. Incompatible exact runtime versions cannot silently co-install.

The source rule only handles reads and simple assignment to a compiler-bound
public legacy `LivingHurtEvent.ammount` field. It changes neither an
author's own homonymous member nor the logical event's public callback.
Assignment preserves the old float-valued expression and the original
left-to-right receiver/RHS evaluation, including a null receiver being
observed after RHS evaluation. The target reads or writes the declared
stock base `amount` field, not a getter/setter that an author subtype can
intercept. The runtime refuses a missing or unexpected field descriptor and
has no fallback to virtual dispatch. Compound assignments, increment/decrement,
implicit RHS conversions, and unrelated event types are held.

The opt-in applies only to an eligible flat Java/resources workspace, under
the existing audited shared runtime scaffold. Changes and native FML preInit
validation must share one authored Java unit. The complete source cohort is
checked both before and after replacement, including target native annotation,
exact version, and runtime helper signatures. The existing project build
is not overwritten. This does not migrate the complete damage pipeline,
equipment behavior, other event fields, or whole author mods.
