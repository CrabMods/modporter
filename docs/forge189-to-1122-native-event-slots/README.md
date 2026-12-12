# Typed native event slots (Forge 1.8.9 to 1.12.2)

This is an explicit, non-default rule on the ordinary route. It does not
select a 1.x runtime or provide any of its other capabilities. Do not
install both runtimes. As with any access transformer, the visibility
change affects all consumers of these nine fields in one Forge loader.
Check pack compatibility first.

## Inputs

1. Build [the source-only runtime](../../backends/forge-1.8.9-to-1.12.2/runtime/v2.0.0/README.md)
   as documented, using the verified named **server** export for its
   compile-only view. Do not distribute SDK classes or the altered view.
2. Copy `catalog.json` and `receipt.properties` from this directory into an
   empty local directory. Relative to it place the runtime JAR under
   `m2/com/modporter/forge1122-legacy-runtime/2.0.0/forge1122-legacy-runtime-2.0.0.jar`.
   Only the exact bytes are accepted. The receipt records the observed
   hashes; it is not a signature or a new authorization to issue receipts.
3. Write a UTF-8 selector with these three lines, substituting absolute
   canonical paths. The **consumer** target for this profile uses the
   verified named **client** export, not the server compile view.

```text
forge1122-typed-shared-native-event-slots-v2
/absolute/path/to/forgeBin-2318-stable22.jar
/absolute/path/to/forge2859-CLIENT-installed.jar
```

The old SDK SHA-256 is
`0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192`.
The target SDK SHA-256 is
`af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d`.

Use the regular CLI with these arguments, choosing a new output directory:

```sh
common=(--from forge@1.8.9 --to forge@1.12.2 --experimental --src "$INPUT"
        --route-rule-inputs "$SELECTOR" --port-catalog "$CATALOG")
modporter analyze "${common[@]}" --rule-report "$REPORTS/analysis.json"
modporter port "${common[@]}" --out "$OUTPUT" --offline --no-resolve-deps \
  --rule-report "$REPORTS/edits.json"
```

The JUnit suite uses `MODPORTER_FORGE189_EVENT_SLOTS_INPUTS` for the
selector path and `MODPORTER_FORGE189_EVENT_SLOTS_CATALOG` for the full
catalog path. No developer-specific path is built into the rule.

## Semantics and limits

The old fields are non-virtual. A direct conversion to the corresponding
new getter or setter would call a subclass override that was not called
before. Seven existing compiler-attributed classifiers now share one
transaction and rebind staged calls by file, owner, descriptor and ABI:

* `LivingHurtEvent.ammount` (read and simple float write with its result);
* `LivingAttackEvent.source` and `.ammount`;
* `LivingDropsEvent.drops` (the original mutable list, not a copy);
* `EntityEvent.entity` and `LivingEvent.entityLiving`;
* `PlayerEvent.entityPlayer` including the inherited clone field,
  and `PlayerEvent.Clone.original`;
* `WorldEvent.world`.

This transaction requires the eligible physical `java/` and `resources/`
layout, one guarded compilation unit containing the selected edits and an
exact native `@Mod` pre-initialization entry point. No existing Gradle
project is overwritten. For an unproven receiver, unsafe overlapping span,
compound write, missing bootstrap, binding or evidence mismatch the
original files stay unchanged. Read the error, skip and refusal records;
a failed CLI invocation can leave an unedited source copy in the output.

The generated code requires the specific runtime through a native loader
dependency and synchronous ABI check. It calls direct, fixed slot accessors.
No rule or generated helper searches for fields by name at run time.
Standard Forge code processes the runtime's own FMLAT manifest and resource.

Two independent ordinary CLI outputs compiled on JDK 8. The named loader
probe used the emitted ContainedDeps layout, Forge's library extraction
and resolution, and explicit registration of the official AT and event
transformers. Original and generated observations matched over 8,216
rows, SHA-256
`4917d4afab98202442cbb6bc8dd037789164c416c073afdb52237d06e029bab5`.
These include raw float bits, nested assignments, live lists, and 4,106
write-or-cancel decisions in an isolated source slice. This is not a
full-mod Gradle build, automatic loader discovery, a player/world test,
or a client or dedicated-server acceptance result.
