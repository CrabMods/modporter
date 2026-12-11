# Forge 1.12.2 shared legacy runtime 1.6.0

This opt-in source unit adds the legacy non-virtual hurt amount capability to
the existing versioned Forge 1.12.2 runtime. No existing version is modified.
All 13 inherited behavior classes match their already audited 1.5.0 bytes.
The native `@Mod` version advances and one ModPorter helper class is added.

Use the verified SDK and official named-to-SRG mapping instructions in
[v1.3.0](../v1.3.0/README.md). Then from this directory:

```sh
python3 build.py \
  --java-home "$JAVA8_HOME" \
  --sdk "$OUTPUT_DIR/forge-2859-named-sdk.jar" \
  --mappings "$OUTPUT_DIR/snapshot-20171003-to-srg.tsrg" \
  --asm "$ASM_JAR" \
  --output "$OUTPUT_DIR/forge1122-legacy-runtime-1.6.0.jar"
```

The exact runtime artifact is `com.modporter:forge1122-legacy-runtime:1.6.0`
with SHA-256 `2a3feadcdf471b93e95e76056a5a6a761cdad96485e526cc26c45a97e3d8c400`.
The unit builds entirely from checked-in ModPorter Java and verified official
toolchain inputs; it includes no native dependencies or upstream source.

The exact selected runtime checks the known declared private mutable float
`LivingHurtEvent.amount` slot and uses non-virtual float access. It never calls
a subscriber's `getAmount()` or `setAmount(float)` override. It preserves
assignment results and fails explicitly on a capability or slot mismatch.
This covers the verified direct field semantics, not target damage event
scheduling or general behavioral equivalence of all mods.

The local catalog receipt records these already observed identities. The
catalog also carries the SHA-256 of the actual receipt file of this format.

```properties
runtimeSha256=2a3feadcdf471b93e95e76056a5a6a761cdad96485e526cc26c45a97e3d8c400
hurtAbi=forge1122-legacy-hurt-amount/1
inheritedLegacyRuntimeV15Sha256=9e44e47e41ce75080589947a835d5bb38823751cbd6c5523d4072002f0d9d1a0
nativeHurtDualLoad=a6a7ad311489b19baad65799e2ef638f25c9c5e591880135578810dc801fd29e
nativeHurtGeneratedNestedDualLoad=69ef92cc57ff975e6783ace859b8cfcb629bddb2a13c59800099d5e7f49b0be3
nativeHurtWrongVersion=12459b4284bb66843ae8ff8d44acde5735f060e912968d4373b6977eee4161d5
nativeHurtWrongCapability=4c9175294904069d8554e0015f3f3e415b8ec075e298bfb6da2e1e160d8b390e
nativeOldHurtSlotTrace=1b4cb68b50d67ce1f1e2a65b1794b2b9bf80da81aa93005bd8f5556acd6828b9
```
