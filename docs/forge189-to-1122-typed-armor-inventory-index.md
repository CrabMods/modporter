# Forge 1.8.9 → 1.12.2: exact armor inventory index

Use the explicit `forge1122-typed-armor-inventory-index-v1` selector and
the usual pinned 2318 named and 2859 staged MCP compiler SDKs. The default
route and existing shared runtime versions are unchanged.

The old public final `ItemArmor.armorType` was an int in head-first order
(0–3); the target stock armor enum has feet-first indices. This narrowly
rewrites a compiler-bound explicit field read only in an int initializer
or native int addition. The staged target compiler verifies the original
declaring field and its exact int consumer. A single-expression
non-capturing Java 8 function evaluates the original receiver and field
once, where the source evaluated it. It checks the actual stock ARMOR slot
type and computes the preserved legacy index. Target-only hand slots are
explicitly rejected, not assigned a misleading armor index.

The original inventory offset and enclosing short-circuit guard are
untouched. Unknown fields, other positions, unsupported source shape
and multiple edited Java units fall outside this selector. Native
component probes cover all four slots, standard stock armors, subclass
construction, null, and target hand rejection; this does not establish
full inventory transfer, offhand or whole-mod acceptance.

A separate target preInit probe compiles untouched normal-port output from
the initializer and conditional-addition shapes. It checks native empty
and occupied slots, the skipped non-armor branch, and the actual receiver
call count through valid, null and unsupported hand-slot paths. It creates
no world and does not reuse an earlier fixture as proof of the new output.
