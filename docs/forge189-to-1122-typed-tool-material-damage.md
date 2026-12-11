# Exact tool material base damage lookup (Forge 1.8.9 → 1.12.2)

Select `forge1122-typed-native-tool-material-damage-v1` in the existing
three-line `--route-rule-inputs` receipt. Use the same Forge 2318 MCP stable_22
old ForgeBin and Forge 2859 staged MCP compiler authorities as the [stock block
field profile](forge189-to-1122-typed-blocks.md). This selector is
exclusive, not a shared-runtime configuration, and ordinary defaults are unchanged.

A direct call to the stock final enum's `getDamageVsEntity()F` becomes
`getAttackDamage()F`. Both Java compiler scopes verify the real declaring enum
and the raw float signature, and only the member token changes. This preserves
evaluation of the receiver, null dereference, and the enclosing arithmetic.
Analysis can inspect a closed Java cohort; apply edits at most one file.

The getter does not set final weapon damage, alter attack speed or rename material
constants. In particular, the old stock `EMERALD` and target `DIAMOND` have
the same tested damage value but their names differ, so no enum identity or
serialization inference is made. Direct method references and a result whose
complete staged Java cohort fails target attribution are not rewritten.
