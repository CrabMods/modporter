# Forge 1.18.2 → 1.19.2: private server entity departure

This opt-in ports the fully attributed stock private listener from
`EntityLeaveWorldEvent` to `EntityLeaveLevelEvent`, and ports its exact
native `getWorld()` calls to `getLevel()`. The original source Level
and Entity payload usages, order of operations, event priority, and existing
literal `receiveCanceled=true` are retained. The complete emitted Java
graph is independently attributed on the target before the transaction writes.

The listener must be private static, observed only through one explicit
native `MinecraftForge.EVENT_BUS.addListener` registration, and already
begin with an exact stock event class guard followed by a ServerLevel check:

```java
if (event.getClass() == EntityLeaveWorldEvent.class &&
    event.getWorld() instanceof ServerLevel level &&
    event.getEntity().getRemovalReason() == Entity.RemovalReason.DISCARDED) {
    // original effect
}
```

No guard, cancellation flag, listener timing or removal behavior is inserted.
Both event kinds have nonfinal getters and native code may deliver subclasses.
Without the original class restriction, a source `getWorld()` override
could be bypassed after migration. Target stock events can be canceled;
the historical 40.2.0 event was not cancelable. Off-by-default, open/public
listeners, client paths, escape of the event object (including deferred
getters), and cancellation reads or writes are therefore held. An eagerly
captured Entity or Level value can still be used later as in the input.

The paired official dedicated-server runs exercised regular discard and real
cross-dimension transfer. The event carried the original entity and originating
Level after tracking ended; the live destination acquired a different entity
instance carrying the same UUID. Both reasons and ordering were preserved.
No player logout/UNLOADED_WITH_PLAYER, GUI, or complete author-mod result is
implied by those receipts.

## Exact compiler inputs

Use the verified **Forge 1.18.2-40.2.0** and **Forge 1.19.2-43.5.0**
official installations and the matching ordered manifests from the
[private server level tick recipe](forge1192-private-level-tick.md). Run
the same SDK builder for each side with `--projection entity-leave`
to create the extra two-class named Entity/RemovalReason role. Retain the
original Level/ServerLevel role as the first named projection. The new
switch does not change the default level-tick projection.

For the entity departure profile alone, generate each side's physical
manifest as:

1. The first row of the applicable level-tick manifest.
2. The first row of the corresponding entity-leave manifest.
3. The original level-tick manifest after its first row, in the exact
   same order.

Use the same physical authenticated runtime inputs for both SDK invocations.
The Entity role and its exact nested RemovalReason are required for this
profile; the ordinary issuer rejects missing, duplicate, shadowed or misplaced
roles. If running the enchantment profile as well, insert the Entity role
immediately **after** the two primary companion projections in each per-rule
manifest. Tick, lifetime and departure must use identical per-side ordered
classpaths when jointly enabled. The enchantment side only exchanges the
first two named roles; the complete rest of the classpath, including the
Entity projection, must match exactly. Any refusal prevents a partial write.

```sh
pin() { sha256sum "$1" | cut -d' ' -f1; }
evidence="$(printf '%s\t%s\t%s\t%s' "$(pin "$OLD_MANIFEST")" "$OLD_MANIFEST" \
  "$(pin "$TARGET_MANIFEST")" "$TARGET_MANIFEST")"
java "-Dmodporter.forge1182.privateEntityLeaveEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --experimental --offline \
  --from forge@1.18.2 --to forge@1.19.2 --src "$ORIGINAL_PROJECT" \
  --out "$NEW_PROJECT" --rule-report "$RULE_REPORT"
```
