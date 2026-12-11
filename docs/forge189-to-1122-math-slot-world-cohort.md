# Forge 1.8.9 to 1.12.2: narrow client and entity field cohort

Use the pinned compiler input file documented in the
[primitive math and slot profile](forge189-to-1122-math-slot-cohort.md), changing
only the first line to `forge1122-typed-primitive-math-slot-world-cohort-v1`.
The default and earlier selectors are not widened.

The additional field moves use the existing compiler-bound schemas for
`Minecraft.thePlayer`, `Minecraft.theWorld` and `Entity.worldObj`.
The old and staged new references must match the native declaring owner,
public mutable descriptor, original receiver's static type and read/write role.
The client receiver must have the exact Minecraft type. Entity receiver
subtyping is restricted to pinned native entity types; author-defined
receivers and their potential field hiding refuse. Compound mutations and
unqualified inherited accesses remain outside this selector. If a staged target
compiler reports an access error within an unchanged field receiver, that
field site is held and restaged without it. An unresolved receiver is not
repaired with an inferred getter. For this option the older lexical Entity
world rule is not used as a fallback.

Nothing here changes client/World creation, login lifecycle, packet dispatch,
inventory state or identity. As with the preceding cohorts, per-file guarded
replacement is not a project transaction. Gradle, target compilation and
runtime still have their independent acceptance criteria.
