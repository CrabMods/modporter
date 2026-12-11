# Forge 1.12.2 shared legacy runtime 1.5.0

This optional source unit adds the historical asymmetric NBT predicate to the
**same** Forge 1.12.2 runtime module, not a new per-mod runtime. It does not
register any default ModPorter behavior. Existing named versions are immutable:
1.5.0 changes the FML addon version declaration, adds one ModPorter Java class,
and leaves all 12 inherited behavior classes bit-identical to 1.4.0.

Use the verified Linux SDK and named-to-SRG mapping instructions in
[v1.3.0](../v1.3.0/README.md), then invoke:

```sh
python3 build.py \
  --java-home "$JAVA8_HOME" \
  --sdk "$OUTPUT_DIR/forge-2859-named-sdk.jar" \
  --mappings "$OUTPUT_DIR/snapshot-20171003-to-srg.tsrg" \
  --asm "$ASM_JAR" \
  --output "$OUTPUT_DIR/forge1122-legacy-runtime-1.5.0.jar"
```

The exact artifact is `com.modporter:forge1122-legacy-runtime:1.5.0`,
SHA-256 `9e44e47e41ce75080589947a835d5bb38823751cbd6c5523d4072002f0d9d1a0`.
The recipe takes no prebuilt ModPorter runtime; it rebuilds the audited Java
sources. The archive contains no upstream SDK classes or native assets.

`LegacyNbtPredicate.matches` retains reference/null precedence, exact runtime
class matching, compound-key subset direction, the old unordered list loop
(including each virtual `tagCount()` and `get(index)` in order), and the
original virtual `equals` fallback. It does not treat `hasNoTags()` as the
same operation on an author subclass. The function intentionally supports a
matching candidate item reused for duplicate expected elements, as the legacy
predicate did. It neither modifies data nor remaps registry item IDs.

The explicit legacy NBT profile requires the artifact and its native receipts,
and declares exact native `required-after` version semantics. Forge installs
one versioned runtime for multiple generated `ContainedDeps` hosts. Earlier
exact-version clients cannot silently substitute their preferred version.

## Receipt for the explicit port profile

The local catalog's `validationReceipt` file must have these previously
verified identities. The surrounding catalog must also pin the SHA-256 of the
actual receipt bytes. Reproducing the runtime in a different folder does not
require reproducing timestamps in raw server logs.

```properties
runtimeSha256=9e44e47e41ce75080589947a835d5bb38823751cbd6c5523d4072002f0d9d1a0
nbtAbi=forge1122-legacy-nbt-predicate/1
inheritedLegacyRuntimeV14Sha256=eef9de2da647f628f2428193382549dadb7378053a8611cc1b8313ba5ccf0785
nativeNbtDualLoad=f89c21c04d027102c235789592bcbd1fc2105a3e9ba394f3eede759699b85a10
nativeNbtGeneratedNestedDualLoad=658a2f67e1e414100f946573059330bb0413d02f79286278c6545fdf58fe2d7b
nativeNbtWrongVersion=d0bc4ee49d27ca6e998849ad6558a8ad67577ce06803b4b7fd5f46e125ca36c6
nativeNbtWrongCapability=2cc390a690b784562ea4ea080cc2be04cba063f2c7adbbad1a0629ec04bb92fd
nativeOldNbtDispatchOrder=2bd7ecd51c9f9696a7a5f20cafb5f1b7cda7978d0465bd910707647da2f6f043
```

These are hashes of actual validation evidence, not a new runtime download
or an authorization to substitute an archive, recipe, or version.
