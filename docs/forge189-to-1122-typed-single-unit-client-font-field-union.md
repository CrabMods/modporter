# Forge 1.8.9 → 1.12.2: single-unit client fields with font slots

The explicit `forge1122-typed-client-field-font-union-single-unit-v1`
selector adds the already attested native Minecraft and GuiScreen
`fontRendererObj` slots to the
[single-unit client field pipeline](forge189-to-1122-typed-single-unit-client-field-union.md).
Use those same paired old/target client compiler inputs.

Minecraft player, world and font are checked under one declaration schema;
GuiScreen's protected font field is a separate declaring owner and receives
its own field checks. They are not interchangeable even when they return
the same type. Other existing client field union scopes stay unchanged.
One changed Java unit may be written atomically; a target-only shadow of
either font slot prevents the whole edit. The pinned target compiler must
resolve every relocated token in the staged file before writing.

The focused original-style programs include a button's centered label
and inventory open call, plus an inventory screen's font draw call and
coordinate adjustment. The Java migration leaves these method calls
unevaluated and unchanged around the field accesses; it does not port
the containing GUI callback, game renderer or player lifecycle.
