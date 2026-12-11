# Forge 1.8.9 to 1.12.2: typed Slot coordinates

The experimental `forge1122-typed-slot-position-v1` route input selects the closed Java source proof. Use the same exact old and target [named compiler inputs](forge189-to-1122-typed-blocks.md) with this selector in the first line of the three-line manifest. The default route is unchanged.

The two native mutable `int` fields of `net.minecraft.inventory.Slot` are `xDisplayPosition → xPos` (`field_75223_e`) and `yDisplayPosition → yPos` (`field_75221_f`). Both pinned SDKs have identical native constructor assignment order for these coordinates. The rule replaces only the field token on a Java receiver whose old and staged target access are each attributed to the same stock declaration identity. It does not substitute a getter or duplicate receiver evaluation, so it retains direct assignment, integer arithmetic, and compound post-increment evaluation.

Scope is a single physical Java source that resolves completely on both pinned compiler classpaths. Authored fields stay authored. The atomic pass refuses a staged binding that would instead select a same-named author field, and currently holds bare unqualified inherited native occurrences. If the target named compiler SDK lacks client types required by a source file, that file is not eligible. No GUI rendering, slot clicking, stack or network behavior is migrated by this profile.
