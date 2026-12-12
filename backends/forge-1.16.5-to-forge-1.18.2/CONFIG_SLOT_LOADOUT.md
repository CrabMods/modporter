# Ordered inventory consumers, Forge 1.16.5 to 1.18.2

The optional `forge-native-java-config-slot-loadout-v1` profile accepts the
[isolated index rebuild](CONFIG_SLOT_INDEX.md) with one typed equipment
consumer. Use the same 15 canonical absolute JAR paths from that profile,
but put the new profile on line one. Use the ordinary experimental Analyze
and Port commands with `--route-rule-inputs`; do not mix this with independent
named bindings. To run the focused test, provide the marker in the JVM
property `modporter.configSlotLoadout.marker`.

## What changes

Resolve the player's equipment getter, slot enum and stack type in both
physical source-side graphs and in the target graph. Rebind imports and
actual type references only. Require the same resolved projection overload,
record fields and lookup in the same program as the existing list builder,
record factories and first-valid index. Rebuild the entire source cohort;
these changes are not binary-compatible shims for old, unrebuilt callers.

* A sum over slots is a left fold, in the enum's native order. Both hands
  precede the four armor positions. Preserve the positive double zero,
  reference receiver, virtual reads, nullable projection, input order and
  one addition per slot. Never filter by a record mask, change the getter
  count, use an armor-only collection or reassociate the arithmetic.
* A head-slot presence check is different from a fallback value. Preserve
  the position of the nullable lookup and the independent configuration
  read, the integer `Math.max` overload and the fallback itself. Each final
  section must be constructed on the same builder. A direct integer
  definition without a comment stays that way: the only additional stock
  declaration shape is a literal `String,int,int,int` call assigned directly
  to a final field. Earlier profiles have not opted into this shape.
* A replay must still prove the target program. An unrelated subscriber,
  source shadow, hand-picked slot subset, escaped map, changed projection,
  unsupported caller or additional resource holds the entire source graph.
  The transactional publication rechecks the inventory on the final move.

The native checks for this profile cover an in-memory player and original
inventory, not world ticks, a HUD, an external binary consumer or a complete
mod startup. The profile adds no runtime code to the equipment helper.
