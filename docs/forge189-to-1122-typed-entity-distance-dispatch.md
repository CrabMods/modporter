# Compiler-bound Entity distance calls (Forge 1.8.9 → 1.12.2)

Select `forge1122-typed-entity-distance-dispatch-v1` with `--route-rule-inputs`.
The manifest has three lines: selector, absolute path to the Forge 2318 stable-22 named
authority, absolute path to the staged Forge 2859 MCP named authority. The project
cohort and both SDK bytes are checked using the existing typed one-file guard.
This selector is exclusive and does not change the default legacy call-site pass.

The stock bindings share the same owner, parameter and result on both sides:
`Entity.getDistanceToEntity(Entity)F` → `Entity.getDistance(Entity)F` maps to
`func_70032_d`; `Entity.getDistanceSqToEntity(Entity)D` →
`Entity.getDistanceSq(Entity)D` maps to `func_70068_e`. The actual stock methods keep
the same coordinate arithmetic and conversions. Real Java 8 compilation and the
route reobfuscation produce the same invokevirtual owner/name/descriptor. Separately,
an independent old compiler/reobfuscation emits the corresponding override slots for
a descendant; this is a dispatch-descriptor check, not a promise that an unrelated
1.8.9 descendant JAR or entire mod will load on 1.12.2.

Only a source-visible receiver with the exact stock invocation and a closed primitive
return or a comparison to a numeric literal is admitted. The receiver, argument and
comparison are unchanged. Authored methods, competing old or future slot declarations
in the cohort, a different resulting overload, contextual uses outside the admitted
shapes, unexpected SDK bytes and multi-file writes are not migrated by this selector.
No constant threshold, coordinate calculation, or gameplay behavior is rewritten.
