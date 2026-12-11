# Forge 1.12.2 legacy runtime 1.10.0: source and replacement player clone roles

Build with the verified Forge 2859 named SDK, official verified named-to-SRG
mapping, ASM 5.2 and pinned Temurin 8u514-b01:

```sh
python3 build.py --java-home "$JDK8" --sdk "$FORGE2859_NAMED" \
  --mappings "$VERIFIED_TSRG" --asm "$ASM52" --output "$NEW_JAR"
```

The previous runtime's 17 non-mod-version class entries remain byte-identical.
This version adds only the clone role helper and changes the runtime mod version
and manifest. The 1.9.0 artifact and its published selectors remain unchanged.
There is no automatic upgrade or cross-version sharing.

Select `forge1122-typed-shared-legacy-player-clone-v1` using
`--route-rule-inputs` and two exact named compiler inputs, plus approved 1.10.0
via `--port-catalog`. The artifact digest and native acceptance/refusal
receipts are pinned. The output declares an exact-version Forge dependency
and checks the new capability token in pre-init.

The old `PlayerEvent.Clone.original` and inherited `PlayerEvent.entityPlayer`
are non-virtual field reads. The target accessors are virtual; dispatching
them can call authored methods that the old source never called.
The bridge reads the exact declared target fields without dispatch, reusing
the former player slot helper unchanged for the replacement role.
The compiler proves both roles in the same guarded Java unit with exact
native Clone receivers and retains argument order, identities and
subscription. A separately unresolved `wasDeath` field remains held and
is not rewritten. This rule does not migrate stored property implementation
or capability lifecycle itself.

The two authors' property-copy expressions were exercised in independent
ordinary generated witnesses. On real Forge 2859, vanilla `copyFrom` crossed
both unchanged death contexts, both listeners read two distinct actual
player identities, and an authored Clone subtype's competing accessors
were not called. The generated hosts shared a single runtime class/anchor
and rejected a bad token. A separate 1.9.0 install failed before readiness.
This is scoped native/packing proof, not a whole mod, client, or Strict pass.

