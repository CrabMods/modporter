# Inventory slot presence at a call site

Use this **opt-in consumer profile** only when the producer's absence
contract is known: legacy null maps to the canonical target
`ItemStack.EMPTY` (or null), and every other legacy reference remains
a non-singleton reference. It does not prove, install or alter an inventory
implementation. A separately checked [nullable storage profile](typed-nullable-inventory-storage.md)
can supply that boundary. Do not use this contract if the inventory discards
non-null stacks by testing count, damage, air or `isEmpty()`.

## Select the rule

Start with the 12-line UTF-8/LF [compiler selector](native-signed-count-v23/README.md).
Keep lines 2 through 12 unchanged. Set the first line to:

    forge1122-typed-inventory-slot-presence-v1

Do **not** pass a catalog. This profile and its generated code require no
compatibility runtime, access transformer or reflective lookup. Use distinct
output paths, and keep the selector and reports outside the source tree.

    modporter analyze --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --route-rule-inputs "$PRESENCE" --rule-report "$ANALYZE"
    modporter port --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --out "$OUTPUT" --offline --no-resolve-deps \
      --route-rule-inputs "$PRESENCE" --rule-report "$PORT"

An incompatible catalog or selector is rejected before copying. An unsafe
source shape can leave an output copy; it is not a successful migration.

## Why test identity?

A literal null test alone no longer recognizes the canonical empty slot.
Conversely, `isEmpty()` can treat a **present** reference as absent, for
example when its count is zero or negative. A consumer that skips a record,
calculates a mask or charges a slot can take the wrong branch either way.

The pass attributes the exact `IInventory.getStackInSlot(int): ItemStack`
contract at the call site. In a supported method it inserts one uninitialized
method-local variable. For example, the guard

    if (ready && nextInventory().getStackInSlot(nextIndex()) != null) {

becomes, with the declaration at the beginning of the method body,

    net.minecraft.item.ItemStack modporter$slotPresence;
    // ... original preceding statements ...
    if (ready && ((modporter$slotPresence = nextInventory().getStackInSlot(nextIndex())) != null
            && modporter$slotPresence != net.minecraft.item.ItemStack.EMPTY)) {

This is a formatting illustration. The assignment stays at the original
evaluation point, not before `ready`. Each getter, receiver and index still
executes once per evaluation. A null result short-circuits the singleton
lookup. Equality uses `== null || ... == EMPTY`; reversed null operands
keep their original position. Multiple tests do not cache results across
calls or loop iterations. The target graph must resolve the marker and
capture correctly and reproduce the original comparison in reverse.

## Limits and verification

Supported comparisons directly guard an `if` or a primitive-boolean return,
optionally under parentheses, `!`, `&&` or `||`. Escaping results, unproved
owners, collisions with the capture name, inventory implementations,
additional unpaired slot consumers and unsupported hosts hold the source.
This rule does not cover stack splitting, animation state, GUI rendering
or an entire mod.

Set `MODPORTER_FORGE189_SLOT_PRESENCE_INPUTS` to the absolute path of the
selector before running `ForgeTypedInventoryPresencePassTest`. A missing
selector skips the SDK-dependent tests. Run them alongside the signed-count,
setter and storage tests. For native verification, compare an old null slot
with both target representations, plus ordinary and noncanonical objects.
Check the order and count of the receiver, index and getter calls, including
exceptions and skipped short-circuit branches. Keep the unmodified null test
and `isEmpty()` as negative controls, not fallback rewrites.
