# Forge 1.18.2 anvil repair accessors

The optional Forge 1.18.2 to 1.19.2 backend rule updates these attributed `AnvilRepairEvent` methods:

| Forge 1.18.2 | Forge 1.19.2 |
| --- | --- |
| `getPlayer()` | `getEntity()` |
| `getItemInput()` | `getLeft()` |
| `getIngredientInput()` | `getRight()` |
| `getItemResult()` | `getOutput()` |

It verifies the exact native player or stack return type on each side, and compares the ordered roles after reattributing the complete proposed output. It does not change registration, event slots, actor identity, chance setters, experience charges, or cancellation. Only a private static callback with an existing initial exact-class return guard and one real global Forge `addListener` reference with literal `receiveCanceled=true` is eligible. It refuses escaping, captured and deferred event uses, cancellation observations, unknown or foreign accessors, open callback signatures, and unchecked evidence. In the measured releases, cancellation can suppress an ordinary target listener that was still invoked on the old bus, so enabling canceled-event delivery is not an automatic migration.

Set the JVM property `modporter.forge1182.anvilRepairEvidence` with the same four-field original-and-target manifest format listed in [crafted-result actor](forge1192-private-crafted-result-actor.md). It additionally pins the native `AnvilRepairEvent` owner. Run `port --from forge@1.18.2 --to forge@1.19.2 --experimental --src <source>`, with the property and optionally `--dry-run --rule-report <file>`. A refusal leaves the selected source transaction unmodified. The default other rules do not depend on this profile.

Native Linux checks used stock Forge 40.2.0 and 43.5.0. In the controlled stock `AnvilMenu` click scenario, insufficient experience prevented the action; successful clicks exposed the same stack identities after spending levels and before consuming inputs. Break chance 0 preserved the block and 1 chipped it. A separate real pre-world hook probe checked chance bit propagation and cancellation delivery. These are narrowly scoped server tests, not a GUI, client-network, arbitrary event producer, custom anvil, or full-mod validation. The canonical native-role test reuses `modporter.test.craftedResultOldManifest` and `modporter.test.craftedResultTargetManifest`.
