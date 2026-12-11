# Forge 1.8.9 → 1.12.2: guarded stock NBT predicate

Opt in to `forge1122-typed-closed-nbt-predicate-v1` with a three-line
`--route-rule-inputs` manifest (profile, absolute exact old named SDK path,
absolute exact independent staged target compiler authority path). See
[compiler authority reconstruction](forge189-to-1122-typed-mouse-hit-block-snapshot.md).
Neither SDK is a runtime dependency. Default routing does not enable this pass.

The historical static `NBTUtil.func_181123_a(NBTBase,NBTBase,boolean)` and
target `NBTUtil.areNBTEquals` share an asymmetric predicate, not ordinary
equality. The rule changes one qualified method token, preserves operand order
and evaluation, and rebinds the precise target descriptor with javac. Literal
false cannot enter the changed unordered list path. Literal true is accepted
only if one operand is literal null or a directly constructed, empty, exact
stock compound or list. No anonymous constructor, unknown flag, static import
or method reference is authorized. The existing controlled source cohort and
single changed file preimage guard apply.

The unsafe case is observable: the old unordered list branch calls virtual
`tagCount() == 0`, and the target calls virtual `hasNoTags()`. A nested
authored list can override the latter and turn a mismatch into a match. A
stock empty operand cannot reach that open subtree: null returns before
dispatch, exact runtime-class checks reject a different list subclass, and
an empty stock side cannot recursively compare a pair of non-null custom
children. Open unordered predicates and persistence/serialization changes
remain out of scope.
