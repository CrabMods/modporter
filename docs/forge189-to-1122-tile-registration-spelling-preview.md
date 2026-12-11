# Forge 1.8.9 → 1.12.2 tile registration key spelling check

This is a normal `analyze` selector:
`forge1122-typed-tile-registration-spelling-preview-v1`. Supply the route
selector and two physical pinned named Java SDKs (Forge 2318 MCP stable_22
and staged Forge 2859 MCP). The default route is unchanged. The selector
will not run `port` or write sources.

Old registration indexes an exact string. Target registration indexes a
`ResourceLocation`; an unqualified name saves with `minecraft:`, and
case-distinct old keys can collapse and resolve to the later class. On the
actual Forge preInit paths these cases both compiled, but differed on the
IDs emitted into NBT and the classes read back. An explicitly namespaced
lowercase key preserved spelling and class in this probe. The scope is
that specific contract, not runtime world conversion.

The normal analyzer attributes the original and unchanged target calls to
the actual `GameRegistry.registerTileEntity(Class,String)` slot. It
observes only explicit lowercase namespaced literal or Java constant-field
keys with an exact class literal. Target-normalized key collisions and
repeat classes in the verified Java cohort refuse. Restricted/dynamic
names, an alternate slot, method references and unknown expressions are
not approved by this check. Distinct mods or out-of-cohort registrations
can still collide: an accepted observation never proves whole-pack
uniqueness or migration of deployed saves.
