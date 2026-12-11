# Shared Cartesian runtime 1.0.0

One independent Forge 36.2.42 mod dependency, `modporter_legacy1122_compat`, supplies the retired list-iteration API. Do not package a copy into each migrated mod. The initial opt-in rewrite supports only single-argument calls directly consumed by an enhanced `for` with a demonstrable native and shared-library Java compile pairing. In particular it preserves lazy axis reads, row order and mutable fixed-size row contents. Array overloads, method references, opaque additional Gradle graphs, runtime bundling, and use of the iterable outside the loop remain held.

Rebuild with JDK17 and the independently reconstructed named Forge36.2.42 ABI (SHA-256 `895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5`): `java BuildLegacyCartesianRuntime.java REPOSITORY_ROOT NAMED_ABI NEW_JAR_PATH`. The producer checks the byte-exact `fb421934be3faad781ce7aec174c03c7c9b9ac0d6b305929f3d8e1c1fed75cb1` before writing. The output is an external test/installation dependency, not a compatibility source copied into each mod.

The plain initial consuming project must provide the external artifact through `compileOnly files(System.getenv("MODPORTER_FORGE1122_CARTESIAN_SHARED_ABI"))` and mandatory external mod dependency `modporter_legacy1122_compat` version `[1.0.0]`. Each migrated project's source sees the same archive when explicitly opted into the feature. The source pass does not install Forge mods or prove actual loader startup.

Actual native properties or block state registration outside this closed caller scope are independent migration gates.
