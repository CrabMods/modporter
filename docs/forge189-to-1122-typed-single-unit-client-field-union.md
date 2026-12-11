# Forge 1.8.9 → 1.12.2: exact single-unit client field union

Use the explicit `forge1122-typed-client-field-union-single-unit-v1`
selector and the exact Java compiler authorities of the
[existing client field preview](forge189-to-1122-typed-client-field-union-preview.md).
The older preview is still Analyze-only; this new selector does not change
it or the default route.

In a closed ordinary Java source tree, the selected client Minecraft,
GuiButton and Slot fields may be checked together and committed when
**one** source unit contains all actual edits. The old compilation and
one staged target compilation verify every exact declaring owner and field
descriptor, including qualified references within a changed receiver. The
existing preimage and atomic writer preserve other files. Reads, writes,
compound operations, receiver evaluation and null or branch behavior stay
in place. A target-author shadow, unknown SDK, unverified dependency,
alternative source layout, or multiple edited units prevents writing.
The command may first create an unchanged output copy; it does not
publish a multi-file or Gradle transaction.

The scoped inputs cover original-style coordinate updates plus the
native player's inventory, as well as button coordinate movement and
opening an inventory for the existing player. It does not migrate
enclosing UI/render overrides, change client/player lifecycle, or imply
full client or whole-mod acceptance.
