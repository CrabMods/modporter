# Opt-in freshly initialized stock dropped-item read

Select `forge1122-typed-fresh-entity-item-payload-v1` and the exact Forge 2318 /
staged Forge 2859 compiler SDK paths in the existing three-line route input manifest.
The default pipeline is unchanged.

Only a direct read from a fresh exact `EntityItem(World,double,double,double,ItemStack)`
allocation is migrated, with an already checked native server world expression and
a fresh stack of the verified stock bow with explicitly positive literal count and
bounded literal damage. Exact stock `getEntityItem():ItemStack` and
`getItem():ItemStack` share the SRG slot `func_92059_d`. The output receiver and
arguments are unchanged. No general alias is introduced.

The actual default holder under old Forge has a null Item whereas the target default
uses an air item. Registration changes, uninitialized/open event receivers, unknown
Item hooks, aliases, mutable/later writes and client/network synchronization are not
covered. The native witness checked identity and immediate local reads/already explicit
setter observations, not a new setter rule. The Java source rule only changes the getter.
