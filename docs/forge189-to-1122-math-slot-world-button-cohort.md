# Forge 1.8.9 to 1.12.2: closed GuiButton coordinates

Use the same pinned compiler input authorization as the
[world field cohort](forge189-to-1122-math-slot-world-cohort.md), replacing
only the first line with `forge1122-typed-primitive-math-slot-world-button-cohort-v1`.

The additional scope covers the existing stock `GuiButton` x and y field
schema, restricted to a receiver with exact stock `GuiButton` type. Native
field identity and modifiers are checked in both old and staged target
compilation. The suffix of the native field access is the only edited range;
the receiver, surrounding reads or writes, and RHS expressions are unchanged.
For compound assignment only `+=` and `-=` with an exact int RHS are supported.
Legacy `drawButton` overrides in the edited unit require their own rule.
This does not migrate callbacks, draw calls, layout, rendering or fonts.

Earlier selectors and the default retain their original scope. Existing
independent holds remain. Per-file safe updates do not certify the whole build.
