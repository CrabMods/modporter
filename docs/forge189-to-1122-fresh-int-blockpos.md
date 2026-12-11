# Exact fresh integer BlockPos source migration

The `forge1122-fresh-int-blockpos-v1` profile is a source-only opt-in for Forge 1.8.9 → Forge 1.12.2. It does not change the default route or provide a runtime.

The only allocation supported is a non-anonymous constructor bound to the old binary's exact `net.minecraft.util.BlockPos(int,int,int)` and assigned directly to a final local with the same exact declared type. Int arguments may be expressions and are never duplicated. A local may only be read by the exact native `Vec3i.getX/getY/getZ` or passed through a closed chain of native `BlockPos.add(int,int,int)` results ending in one of those primitive reads. The rule does not change parameters, fields, casts, subtypes, mutable positions, other constructor or method overloads, or values that escape the local chain or would be captured by a lambda or nested executable. A selected guard failure is reported without changing the copied source. Imports and fully qualified spelling are supported; static or package-wildcard imports are not in this exact profile.

Both attribution phases verify the actual binary owner and method descriptors on the complete source. The target phase reads the exact staged bytes and checks the same observed allocation/read/offset graph before any write. Empty and irrelevant source-only projects, and already migrated exact source files, produce zero edits. Build scripts and alternate JVM source roots are outside the profile.

The two archive identities, roles and public provenance are the same pinned old 2318 stable_22 and target 2859 named source SDKs in [the exact SDK notes](forge189-to-1122-typed-blocks.md). Both pins are checked before attribution; no SDK, third-party binary or runtime is distributed. This profile rejects implicit class-path and multi-release metadata.

Use the existing normal CLI flag `--route-rule-inputs` with the three-line UTF-8 manifest below:

```
forge1122-fresh-int-blockpos-v1
/absolute/path/to/old-named-sdk.jar
/absolute/path/to/target-named-sdk.jar
```

Run `MODPORTER_FORGE189_NAMED_SDK=... MODPORTER_FORGE1122_NAMED_SDK=... ./gradlew test --tests '*ForgeFreshIntBlockPosPassTest'` with the exact pins. Without the SDKs the fixture-dependent tests are skipped by explicit assumptions, while default selection and wrong-old-authority rejection still run. This closure makes no claim about world lookups, serialization adaptation, subclasses, or calling-code ABI outside these local computations.
