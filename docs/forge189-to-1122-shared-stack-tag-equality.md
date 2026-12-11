# Legacy attached ItemStack tag comparison

The optional `forge1122-typed-shared-legacy-stack-tag-equality-v1` selector preserves the
old `ItemStack.areItemStackTagsEqual(ItemStack,ItemStack)` predicate in a closed Java 8
cohort. It uses the existing three-line compiler manifest and a single exact
`com.modporter:forge1122-legacy-runtime:1.14.0` catalog. Use one copy of that runtime in the
Forge 1.12.2 instance. The existing modes and v1.13.0 artifact are unchanged. This selector
does not grant an existing v1.13.0 consumer automatic permission to switch runtime versions.

The old method treats both null references as equal; it does not treat zero or negative
counts as empty and does not compare Forge capabilities. Its left tag dispatches `equals`
exactly as before. The target final ItemStack exposes the same attached tag via its
plain getter. The helper deliberately leaves the modern `ItemStack.areItemStackTagsEqual`
unchanged elsewhere, and does not translate whole-stack or item identity comparisons.
The ordinary rule holds if a native `isItemEqual` call also occurs in the enclosing
Boolean expression, because that call has an independent empty-stack behavior change.
Evaluated static qualifiers, method references, and unverified host topology are held.
