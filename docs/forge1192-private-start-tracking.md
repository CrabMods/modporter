# Forge 1.18.2 → 1.19.2: private server StartTracking player access

This experimental profile ports the exact historical
`PlayerEvent.StartTracking#getPlayer()` read to the target inherited
`PlayerEvent#getEntity()` whose declared return is still `Player`.
The event's binary class name, registration token, priority, subscriber
method type, the existing literal `receiveCanceled=true`, and the native
`getTarget()` object remain unchanged. No event or packet adapter is added.

The original callback must be private static, referenced by exactly one
stock `MinecraftForge.EVENT_BUS.addListener` registration with the direct
event class token. It must already limit the whole body to the stock class
and server observer in this order:

```java
if (e.getClass() == PlayerEvent.StartTracking.class &&
    e.getPlayer() instanceof ServerPlayer player) {
    // Original synchronized/captured Player and target values.
}
```

The explicit type guard excludes custom subclasses that may implement
different accessor behavior. The historical inherited
`EntityEvent.getEntity()` is not interchangeable with the historical
`getPlayer()`: the target covariant getter could change Java overload
selection. Such pre-existing accesses are held rather than rebound.
Public or annotated callbacks, captured event objects, cancellation
accesses and client-capable observers remain unsupported. If the source
already captures the Player or target value, that capture remains as-is.

Actual local double-peer natural tracking runs on the two pinned stock
servers confirmed the same observing Player and target, after the original
vanilla pairing and start-seen operation. Target events could be canceled;
the historical ones could not. An existing true receiver gets the callback
even if an earlier native listener canceled the event. The tests observed
different watcher orders during StopTracking on the two versions; the
profile does not rewrite or promise StopTracking behavior. This is not
end-to-end evidence for an author's independent packet protocol or a
graphical client.

## Opt-in with exact SDK input

Use **Forge 1.18.2-40.2.0** and **Forge 1.19.2-43.5.0** with both
ordered compiler manifests from the [private entity departure
recipe](forge1192-private-entity-leave.md), including its genuine
Entity/RemovalReason projection. In a combined operation, use those same
complete ordered physical classpaths for tracking, departure, lifetime and
tick. The enchantment counterpart swaps the first two named roles and
preserves the entire remaining suffix. All selected profiles are checked
together before a write.

```sh
pin() { sha256sum "$1" | cut -d' ' -f1; }
evidence="$(printf '%s\t%s\t%s\t%s' "$(pin "$OLD_MANIFEST")" "$OLD_MANIFEST" \
  "$(pin "$TARGET_MANIFEST")" "$TARGET_MANIFEST")"
java "-Dmodporter.forge1182.privateStartTrackingEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --experimental --offline \
  --from forge@1.18.2 --to forge@1.19.2 --src "$ORIGINAL_PROJECT" \
  --out "$NEW_PROJECT" --rule-report "$RULE_REPORT"
```

Selecting the typed profile suppresses the pre-existing lexical
StartTracking fallback even when the evidence or source is refused. The
PlayerLoggedIn lexical route is unaffected. With no explicit selection the
historical defaults remain unchanged; the stricter guarantees of this
document do not apply to the default lexical rule.
