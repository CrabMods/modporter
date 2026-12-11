# Forge 1.12.2 shared legacy runtime 1.8.0

This opt-in rule preserves the existing field semantics for the two original
Forge event slots `EntityEvent.entity` and `LivingEvent.entityLiving`.
They moved from publicly readable final fields to private final fields.
Calling the corresponding getters instead could invoke an authored override.
The runtime verifies their declared owner, modifiers and native type, reads
without virtual dispatch, and rejects a mismatching capability. The source
rewrite keeps evaluation order and leaves other fields, including an
author-defined same-name field, unchanged. It does not modify the events,
write the fields, or alter when the events are fired.

Build using the pinned Temurin Java 8, Forge 2859 named SDK, mapping, and ASM
described in [the v1.3.0 recipe](../v1.3.0/README.md):

```sh
python3 build.py --java-home "$JAVA8_HOME" \
  --sdk "$OUTPUT_DIR/forge-2859-named-sdk.jar" \
  --mappings "$OUTPUT_DIR/snapshot-20171003-to-srg.tsrg" \
  --asm "$ASM_JAR" --output "$OUTPUT_DIR/forge1122-legacy-runtime-1.8.0.jar"
```

Select `forge1122-typed-shared-legacy-entity-event-v1` using the ordinary
three-line `--route-rule-inputs` file (selector, source Forge 2318 named compiler
path, and target Forge 2859 compiler path from [the named compiler
recipe](../../../../docs/forge189-to-1122-typed-mouse-hit-block-snapshot.md)).
Supply an audited catalog entry for
`com.modporter:forge1122-legacy-runtime:1.8.0`. Its exact local receipt format is:

```properties
runtimeSha256=5a55d0a4f4307e0bba6d1b3edba26a72553b52a5c04d80492d6e0cbcec6da249
inheritedLegacyRuntimeV17Sha256=8d9a41687b05902e820c3b90f3797ec1b81c1ceca3f48a70de82138fe058a50c
entityEventAbi=forge1122-legacy-entity-event-slots/1
nativeOldEntityEventSlotTrace=b966c3c3112247be5fe74755dcb6b33096f8f4ddd6f4b3a6e1eeb797e8df469a
nativeEntityEventGeneratedDualLoad=43556ecfcf8785402e53ea5aa92add91e9c40472ba36c6925360abb69b3885e8
nativeEntityEventWrongVersion=68748e3e7b38b3e5692f425df1aabbdd5a99f3c7a0e552b97dec17c4387e6506
nativeEntityEventWrongCapability=4db3c068dd58f1cfa9822792522114dc55e6c0e6570856fae00f8fd94d4356f3
```

Both independently migrated, authored-fragment hosts passed Java 8 compile
and loaded with a single exact nested runtime on stock Forge 2859.
Stock entity loading and a living update fired through the normal Forge bus
for the same real entity; each host observed both, with no virtual getter
invocation. This does not qualify arbitrary author behavior, mod save
semantics, other event families, or public signatures. Edit and bootstrap
must stay in one guarded unit; unproved receivers and overlapping spans are
rejected. Earlier runtime artifacts and selectors remain unchanged, and
this does not allow incompatible prior versions in the same game instance.

## Co-installing separately migrated mods on 1.8.0

Choose the scope for each original source project:

| Capability | Exact first line of `--route-rule-inputs` |
| --- | --- |
| Legacy NBT comparison | `forge1122-typed-shared-legacy-nbt-on-v18-v1` |
| Legacy hurt amount slot | `forge1122-typed-shared-legacy-hurt-on-v18-v1` |
| Legacy world event slot | `forge1122-typed-shared-legacy-world-event-on-v18-v1` |
| Legacy entity event slots | `forge1122-typed-shared-legacy-entity-event-v1` |

The remaining two lines are still the exact physical compiler SDK paths.
Pass the same audited 1.8.0 catalog coordinate in each migration. For the
first three selectors append the following keys to the 1.8.0 receipt above
and update the catalog's receipt SHA-256:

```properties
nativeV18FourWayCohabitation=932e6901f453bdd56aebde0891d88229d67ccb7ecd3085a39f3158c95d206673
nativeV18V17MixedRejection=c22f5dde76b353abb3dad09ac2db9b3c81bcf2f2b1d13043d45da0ecb9255414
```

The four generated independent hosts all require exactly 1.8.0 and include
the same nested artifact. Stock Forge 2859 loaded one physical archive in
its local dependency repository. Each host checked the identity of all
four capability classes and anchors, the shared class loader and the
runtime path. It also exercised its own capability: old NBT list
comparison, non-virtual hurt reads and stores, live world load/save/unload,
or real entity joins and living updates. This is a scoped native check,
not an end-to-end acceptance of arbitrary mods.

Existing selectors still resolve their original versions and exact receipts:
this does not upgrade an installed artifact or change the default route.
An actual 1.7.0 world-event output mixed with a 1.8.0 entity output stopped
before readiness because the old host still required exactly 1.7.0.
Re-port original source with its explicit co-install selector; swapping
a runtime file or relaxing an exact version range is not an upgrade.
The selectors govern independent guarded source projects, not a new
multi-capability or multi-file rewrite mode.
