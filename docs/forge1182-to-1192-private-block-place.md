# Explicit Forge 1.18.2 → 1.19.2 private block-place callback

This option is off by default. It uses the same two publisher-derived compiler manifests and
physical source admission as the private entity-join profile. See the private entity-join
[operator guide](forge1182-to-1192-private-entity-join.md) for deriving those manifests. The current historical projection provides named
`Entity` and `Level` only; ordinary compilation fails closed if your original graph needs other
unavailable named declarations. Do not substitute stubs.

Use the existing literal tab-separated property value
`old TSV SHA-256<TAB>old TSV absolute path<TAB>target TSV SHA-256<TAB>target TSV absolute path`,
but pass it as one quoted JVM property named `modporter.forge1182.privateBlockPlaceEvidence`.
Use the normal Forge route and `--experimental --rule-report`. The two independent private
profiles may also be selected together; they inspect the same immutable original graph and
verify the composed postimage before source writes.

Eligible source: a private, static listener attributed to an explicit class token and method
reference in the native global Forge bus:

```java
MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false,
    BlockEvent.EntityPlaceEvent.class, Owner::onPlace);
```

The rule moves only the original Forge package spelling and bound `getWorld()` call, retaining
listener ordering, priority, cancellation participation, other arguments and body. It does
not alter any public/annotated callback, independently used sibling event, escaped event
handle, reflective helper, or unresolved source. If moving a shared `BlockEvent` import would
also modify `BreakEvent` or another nested event, the typed cohort is held. Explicit selection
owns just the `EntityPlaceEvent` part of the legacy accessor fallback; it is not a new
`BreakEvent` migration. Default behavior is unchanged, including its known same-FQN
author-shadow limitation. External event subclasses, arbitrary custom producers, and external
reflection/instrumentation are not certified.

Evidence is separate from rule execution: Forge 40.1 and 43.5 both passed stock dedicated
single-block and door placement, including delivery of `EntityMultiPlaceEvent` to a base
listener, ordered lower/upper snapshots, cancellation, and true block/stack rollback.
This is not a client/graphics, whole-mod, save/reopen, or BlockBreak acceptance claim.
