# Literal native arrow pickup states

The opt-in `forge1122-typed-native-arrow-pickup-state-v1` uses the fixed old Forge SDK and target named compiler projection. It does not alter defaults, register hooks, or require a shared runtime.

The only admitted old integer states are 0, 1 and 2, which correspond to the native `DISALLOWED`, `ALLOWED` and `CREATIVE_ONLY` constants, respectively. The profile updates direct equality comparisons and standalone assignments of those literals on the exact vanilla `EntityArrow` field. Both compilers attribute the native owner, the operand and the matching target constant; the field selector's original receiver is not rewritten.

Unknown or computed numbers, numeric reads or escape, compound uses, shadowing and other operations are outside the profile. The rule does not change the original boolean condition, player or inventory behavior, item creation, network synchronization, or save/NBT encoding.
