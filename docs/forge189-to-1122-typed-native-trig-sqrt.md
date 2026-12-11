# Forge 1.8.9 → 1.12.2: exact MathHelper sin, cos, and sqrt calls

Select `forge1122-typed-native-math-trig-sqrt-v1` through `--route-rule-inputs`: the profile name, exact Forge 2318 stable_22 named SDK path, and exact Forge 2859 MCP snapshot 20171003 named server SDK path, one per line. It is an independent opt-in. It does not change either the default migration or the prior exact sqrt-only profile and does not combine with the Forge shared runtime.

This profile uses the same closed Java compiler proof for stock MathHelper calls. It additionally authorizes the exact static `sin(float):float` and `cos(float):float` calls when their argument is already a Java `float`; the method names do not change. Their old and target instruction sequences match, their complete initialized lookup tables are bit-identical (65,536 entries), and native edge inputs match. For nested sqrt calls, the separate exact float/double descriptor requirement still applies; no cast or widening is inserted. Old and staged target binding are both required.

No renderer behavior, method reference, static import, implicit numeric conversion, or other stock MathHelper API is included. If any native MathHelper use in the cohort is not covered, Apply makes no edit. As in the other typed profiles, Apply can commit at most one affected Java file.
