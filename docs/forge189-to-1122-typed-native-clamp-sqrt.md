# Forge 1.8.9 → 1.12.2: exact native float clamp and sqrt

Select `forge1122-typed-native-math-clamp-sqrt-v1` through the existing three-line `--route-rule-inputs` manifest: profile name, exact Forge 2318 stable_22 named SDK path, and exact Forge 2859 MCP snapshot 20171003 named server SDK path. This is a separate opt-in. It does not change either earlier MathHelper profile or the default and does not combine with the shared runtime.

The Java compiler must attribute the stock old `clamp_float(float,float,float):float` and the exact target `clamp(float,float,float):float` on staged source. Each argument must already be a `float`; nothing is cast, reordered, duplicated, or evaluated by the tool. The same closed stock-owner proof also supports the already-proven exact float/double square root signatures. Other native MathHelper uses remain held; Apply has the existing single-edited-unit boundary.

The stock clamp comparison matched 5,824 bit-level cases, including NaNs, signed zeros and inverted bounds. The exact intentionally unsupported integer form `clamp_float(1,0,4)/2` instead changes from float division (0.5) to integer division (0) under a naive target rename. The profile refuses that call and every old implicit argument conversion. This is source compatibility for the stated signatures, not full gameplay or whole-mod acceptance.
