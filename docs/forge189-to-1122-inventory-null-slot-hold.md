# Legacy inventory null writes (Forge 1.8.9 → 1.12.2)

An unchanged Java method descriptor does not establish inventory compatibility. For a
valid slot, Forge 2318 stock crafting/player inventories store a Java null in the original
array. Forge 2859 uses a NonNullList; it rejects null before mutating the slot or notifying
the crafting matrix callback. Non-null writes retain the original item stack object in both
versions. The check is part of default Analyze and Port; it reports a possible native boundary
and does not rewrite the setter, change callbacks or replace null with ItemStack.EMPTY.

The source-only heuristic requires a literal null, a direct receiver and an explicit native
type import or fully qualified declaration for the local/parameter (the built-in player
inventory field is also recognized). Visibly unrelated, declaration-shadowed and explicitly
custom allocations are not reported. Interface-only, dynamic receivers and inferred
values are not attributed; dependence on an unknown implementation or override still
requires separate validation. A diagnostic is not a classpath owner assertion.
