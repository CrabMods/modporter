# Native mouse-hit entity snapshots (Forge 1.8.9 → 1.12.2)

Select `forge1122-typed-mouse-hit-entity-snapshot-v1` with the same exact compiler
receipt as the [stock BLOCK predicate](forge189-to-1122-typed-mouse-hit-block-snapshot.md).
The default and the BLOCK selector stay separate; no shared runtime is used.

This profile relocates a fresh local snapshot of `Minecraft.objectMouseOver`.
The local must feed only a short-circuit predicate: the snapshot is first compared
with null, then its exact public `Entity entityHit` field is used for a null
or native Entity parameter identity comparison, or a checked stock
`instanceof EntityLivingBase` or `EntityPlayerMP` test. Both compilers must
bind the exact native fields. The read order is unchanged; no entity is cached,
no additional ray is computed and no new method calls are introduced.

Dynamic comparison expressions, extra reads and mutations of the snapshot, an
entity or result value returned or passed elsewhere, and other ray types are
outside the profile. The native component probe checks the field's reference
identity, null and mutation, not client rendering or full mouse interaction.
