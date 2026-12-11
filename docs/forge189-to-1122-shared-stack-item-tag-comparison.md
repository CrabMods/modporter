# Joint old ItemStack identity and attached-tag comparison

The explicit `forge1122-typed-shared-legacy-stack-item-tag-comparison-v1` selector
requires the existing three-line pinned compiler manifest and exact shared runtime
`com.modporter:forge1122-legacy-runtime:1.15.0`. The default and earlier v1.14.0 are unchanged.

The selector supports the complete native `left.isItemEqual(right) &&
ItemStack.areItemStackTagsEqual(left,right)` condition, optionally preceded by the exact
`right != null` guard. Both operands must be the same attributed native ItemStack
local/parameter identifiers in the same order. It does not move the guard or alter
short-circuit order. An independently escaped method, different variables, reordered
operands, other preceding conditions, open topology and unverified contexts are held.

The first helper checks the exact two declared non-static target raw ItemStack slots
rather than calling `getItem()`, `getItemDamage()` or `isEmpty()`. Their access/type
metadata and names are verified. A null receiver still throws, a null argument on a
non-null receiver compares false, and item identity precedes raw integer damage.
The second helper reuses the v1.14 old attached-tag predicate. This does not replace
modern standalone equality, compare capabilities or migrate arbitrary ItemStack mutation.
