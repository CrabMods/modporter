# Legacy block lookup and reverse-name observations

Use the normal experimental Forge 1.8.9 → 1.12.2 Analyze and Port commands.
This is not a standalone mod converter. It extends the explicit
[virtual World read route](typed-world-read.md), not the default route.

## Selection

1. Prepare the 16-line world-read selector and its 2.2.0 external catalog as
   described there. Keep the exact shared, provider-slot and world-read modules.
2. Follow the [registry capture and installation instructions](../runtime/registry-v1.0.0/README.md).
   Capture the **original** active registry at the corresponding read order.
   A downloaded table or a table obtained only after all registrations is not
   a substitute. The two conditions are stable snapshots for every pre-init
   read, and identical later snapshots through all affected world operations.
3. Replace the selector's first line with
   `forge1122-typed-incremental-block-keys-v1` and append seven lines:

       forge1122-native-block-keys-runtime/1
       /absolute/canonical/modporter-block-keys-1.0.0.jar
       forge189-block-id-phases/1
       /absolute/canonical/PREINITIALIZATION.tsv
       /absolute/canonical/INITIALIZATION.tsv
       /absolute/canonical/POSTINITIALIZATION.tsv
       /absolute/canonical/AVAILABLE.tsv

   The selector, observations, receipt and runtime artifacts belong outside
   the mutable source. A table never becomes part of either compiler classpath.
   Pinning a digest makes the content reproducible, not independently trusted.
   Do not use an unrelated pack's input. The runtime digest is
   `62f478fe2dc733f6efde3bc6d5230a0fba6f51a54d3ab79fd9be973d10ec2f77`.
4. Use the same [CLI and catalog options](native-decoration-v22/README.md)
   with that 23-line selector. Compile and deploy with all four external
   modules. For nonstock observations deploy the hash-named TSVs and set
   `modporter.forge1122.blockSnapshots` as in the runtime instructions.
   Neither Analyze nor Port installs mods, registers blocks or alters saves.

## What is and is not selected

The compiler resolves both actual static lookup owners and the **instantiated**
Block registry method, not a string pattern or a raw generic type. Inputs are
typed local or parameter strings, or direct string-array elements with
constant indexes in the original evaluation order. A Block result is returned
directly, assigned to the caller's private field or retained in a typed local.
A reverse lookup can only initialize a ResourceLocation local immediately
consumed by its own final `return local.toString();`. Only this closed local
is changed to a String, keeping the final dereference, including its exception.
A method reference, value-qualified static call, shadow helper, embedded
comment, indirect consumer, competing declaration or escaping location
does not qualify. The staged compiler checks exact roles and spans again
before writing; a shared declaration is not a closed local. Earlier profiles
do not silently gain this rule.

This is a key and object rule, **not state metadata equivalence**. In the real
unmodified configuration caller the numeric lookup previously compiled, but
the direct target can choose a different block. Ordinary Port fixes this too.
Against five registry scenarios, each 7,745-row caller trace had identical
lookup observations, including the missing-key exception and all 4,153 numeric
probes. The subsequent 198 × 16 state round trip additionally exposed **20**
differences: eight lost suspended bits in tripwire and twelve changed encodings
in command blocks. The old boolean triggered property is not a target facing
or conditional flag. No world, metadata or full-mod acceptance follows.

## Verification

Set MODPORTER_FORGE189_BLOCK_KEY_INPUTS to the selector and
MODPORTER_FORGE189_DECORATION_CATALOG to the pinned catalog, then run
ForgeTypedBlockKeysPassTest. Runtime proof fixtures are under
`../runtime/registry-v1.0.0/proof`. For the generated-caller driver, substitute
the original qualified class and simple class name for CALLER_TYPE and
CALLER_NAME, the two Material.rock/ROCK spellings for ROCK_SLOT, and the
target-only four-module availability assertion for MODULE_CHECK. Do not
edit the caller. The diagnostic reader checks concatenated *.obs files in
the four stages' order:

    python3 verify-caller.py "$OLD" "$GENERATED"

That strict command must fail for the outstanding state differences.
`--verify-unmigrated-metadata` instead requires the exact old and new arithmetic
for all 32 values on the two changed blocks and all other rows equal. It prints
FULL_CALLER_HOLD, not a compatibility success. The independent runtime-only
probe and Negative.java.in verify registry keys and wrong-input handling
without pretending the entire caller was migrated.
