# Forge 1.8.9 to 1.12.2: inline armor index

Use the [same pinned compiler inputs](forge189-to-1122-primitive-registry-experience-screen-font.md)
with `forge1122-typed-incremental-armor-index-v1` on line one.

This profile adds the existing stock ItemArmor index contract in a directly
attributed integer addition. The legacy field expression is evaluated once
at each original position, not lifted above a conditional or reused across
two separate reads. The target index is `3 - slot.getIndex()`, rejecting any
non-armor slot. The compiler view can check the stock armor enum type by its
identity with `HEAD.getSlotType()` without depending on a particular source
spelling of the nested enum. The generated expression's full span is checked
for target diagnostics. Other field and route guards still apply.

This extends no public inventory API and does not repair slot persistence,
null/EMPTY semantics, the broader container callback, or the whole build.
Earlier selectors and the standalone armor profile are unchanged.
