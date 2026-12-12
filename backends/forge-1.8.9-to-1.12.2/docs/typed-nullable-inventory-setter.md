# Nullable inventory setter with signed stack counts

This opt-in profile adapts a legacy `IInventory.setInventorySlotContents(int, ItemStack)`
override that stores a nullable stack in its own array before limiting its
count. It is **not** the read-only stack count profile, a container port,
or permission to pass null into a target inventory.

## Run

Follow the [signed read inputs and catalog](native-signed-count-v23/README.md).
Keep the original selector for reads. Make a separate external UTF-8/LF
selector for this rule by changing **only line 1** to
`forge1122-typed-nullable-inventory-setter-v1`. Keep lines 2 through 12,
the 2.3.0 runtime and its immutable catalog unchanged. The runtime must be
installed on each physical side; the count access transformer makes the
count field public globally. This rule writes through public methods, never the field.

    modporter analyze --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --route-rule-inputs "$SETTER" --port-catalog "$CATALOG" \
      --rule-report "$ANALYZE_REPORT"
    modporter port --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --out "$PORT" --offline --no-resolve-deps \
      --route-rule-inputs "$SETTER" --port-catalog "$CATALOG" \
      --rule-report "$PORT_REPORT"

For the two focused JUnit suites supply the new selector as
`MODPORTER_FORGE189_INVENTORY_SETTER_INPUTS`, the original as
`MODPORTER_FORGE189_STACK_COUNT_INPUTS`, and the same catalog as
`MODPORTER_FORGE189_STACK_COUNT_CATALOG`. An invalid selector or catalog
can fail before copying. A refused source transaction can still leave an
unchanged copy; check the diagnostics before using any destination.

## Contract

* Bind to the binary interface override on both SDKs. The first statement
  stores the incoming parameter directly into the declaring class's own
  instance `ItemStack[]`, indexed by the original slot parameter. The
  stack parameter must be assignable and must not be reassigned by the body.
* Convert the **exact** target singleton `ItemStack.EMPTY` to legacy null
  at entry. A direct null argument short-circuits this field access. A real
  object with count zero, a negative count or unusual damage stays the same
  object. Checking `isEmpty()` or reading `getCount()` loses information.
* Require signed reads and updates of that parameter under a positive null
  check. Preserve virtual calls and the selected overloads. In particular,
  two evaluations of a limit getter must not be merged.
* In a standalone statement, `s.stackSize = rhs` becomes a public
  `setCount` call. For `+=` or `-=`, first read the original signed field
  through the pinned helper, then evaluate the primitive-int right operand,
  then call `setCount`. Simply calling `grow(rhs)` or `shrink(rhs)` would
  read after a re-entrant operand changed the count. Standalone postfix
  `++` and `--` use `grow(1)` and `shrink(1)`.
* Refuse ambiguous bindings, result-bearing or noncanonical updates, other
  stack receivers, aliases of the parameter, a second use of the storage field in
  this setter and callbacks with reference parameters or reference returns.
  Calls or references to a second inventory setter in the source graph
  are also held, even inside an otherwise primitive callback.
  A nullable value forwarded to another inventory can throw in a target
  `NonNullList`. This check is local: it does not establish ownership of
  the array across the project, prove arbitrary callback bodies or adapt
  other methods. In particular, outward getters, splitting, capabilities,
  animation, networking and persistence require independent checks.

## Reproduce the scoped comparison

Compile the old source and the unedited Port output with JDK 8,
`-proc:none -Xlint:all -Werror`, their respective SDKs, and the pinned
runtime only on the target. Check the actual invocation descriptors before
running the mapped consumers through the physical loaders as described in
the [runtime README](../runtime/v2.3.0/README.md). Invoke via the inventory
interface. Compare stored identity, raw signed count, slot, branch and
callback order, exceptions and any writes made before an exception.

Exercise null against the empty singleton and also against direct null,
signed extremes and zero, getters that return different limits on successive
calls, getters that mutate before returning, throws at each callback, and
invalid slots. As a negative control, forward the stored value to a second
stock inventory, both directly and through a getter; also explicitly pass
null. Require refusal without partial edits, including when a different
source unit would otherwise pass. The early headless physical client probe
uses an explicit runtime classpath; this does not test normal client loading,
a GUI, an entire mod or a world.
