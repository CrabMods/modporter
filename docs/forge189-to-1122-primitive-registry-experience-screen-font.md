# Forge 1.8.9 to 1.12.2: protected GuiScreen font read

Use the [same pinned compiler input file](forge189-to-1122-primitive-registry-experience.md)
with `forge1122-typed-incremental-screen-font-v1`
on line one.

The additional scope uses the existing protected GuiScreen font field schema.
Only an explicit `this` read in an authored class is selected. Old and staged
target compilation must agree on the declaring stock GuiScreen, protected
field access, exact FontRenderer descriptor, and unchanged authored receiver
type. A target field hidden by that receiver, a direct write, an unqualified
access and an ambiguous receiver are not migrated.

All consumers, callbacks, string formatting, and rendering calls remain
unchanged. This is a source-only operation, not a renderer, UI or build
acceptance result. Defaults and earlier profiles are not widened.
