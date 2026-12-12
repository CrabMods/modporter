# Legacy block keys, not new numeric IDs

This external Forge 2859 component is an optional, non-reflective adapter for
three **different** 2318 observations. It does not edit or replace a registry:

* `GameRegistry.findBlock(namespace, path)` uses a case-sensitive path and
  returns the default block for an unknown key. The domain alone uses the
  process locale. An invalid null path still fails.
* `Block.getBlockFromName(value)` first checks the old key, including its
  one-character domain rule, and then parses a signed decimal *old* ID.
  A nonnumeric miss returns null; a numeric miss returns the default.
* The old block registry's reverse key, consumed as a string only, preserves
  the old canonical spelling. A missing or unregistered object yields null,
  not a fabricated air key. This is not a ResourceLocation replacement.

## Inputs and safety boundary

Compile `capture/LegacyBlockIndex.java` against the original ForgeBin 2318,
stable-22. In a trusted **original** loader capture the bytes returned by
`capture()` at the source reads, in order: PREINITIALIZATION, INITIALIZATION,
POSTINITIALIZATION and AVAILABLE. Observe actual caller order, not just the
last event in a phase. Only use this profile if the first snapshot applies to
every corresponding early read and the latter three are equal and stable for
all subsequent reads, including after any world injection. If that is not
true the full deployment is unsupported. A check of the file hashes is **not**
proof of where or when an operator collected the data.

The representation is sorted ASCII with a final LF. IDs are unique ascending
unsigned decimal 0..4095, then TAB and a canonical namespaced key. Additional
aliases are sorted by source as `alias<TAB>from<TAB>to`. The stock 0..197
prefix must be identical to the captured 2318 digest. The capture rejects
active substitutions, dummies, blocked IDs and inconsistent mappings. A
collision when lowercasing a canonical key, unknown alias target, cycle or
missing deployment input must not become a native fallback. Aliases are old
lookup edges, not new registrations. Link each successful lookup to the live
target object by canonical key and check the reverse binding. The counterpart
of each source object must already exist when read. This cannot restore
unrelated target-only objects, changed blocks or a differently behaving
modded registry. There is no extra callback for a mid-phase change.

Build locally with Temurin 8u514-b01:

    python3 build-local.py --java-home "$JAVA8_HOME" --named "$TARGET_SERVER_NAMED" \
      --minecraft "$MOJANG_SERVER" --output modporter-block-keys-1.0.0.jar

SHA-256: `62f478fe2dc733f6efde3bc6d5230a0fba6f51a54d3ab79fd9be973d10ec2f77`.
The JAR contains three Java 8 runtime classes and its manifest only. Compile
against and install this exact standalone mod once per side. For each
**nonstock** digest place the original bytes in `<sha256>.tsv` in the same
canonical absolute directory on each side. Start the process with
`-Dmodporter.forge1122.blockSnapshots=/absolute/directory`. No stock file is
needed: the observed 198 target pairs are hash-checked before use. Digest
selection is embedded in each migrated call as `preSHA:laterSHA`; input files
are read as bounded data and never used as code or classpath entries. No
network, scanning of caller classes, registry writes or loader patch is needed.

## Dedicated proof scope

`proof/render.py` emits independent Java fixtures for `original` (old exhaustive
observation), `stages` (old lifecycle snapshots) and `target` (installed Forge
2859, lifecycle plus exhaustive). For each mode, pass the variant then a fresh
output directory. Compile driver and @Mod separately, with capture only on the
old side and the runtime only on the target. For physical 2859 rebind
Bootstrap.register to func_151354_b and Material.ROCK to field_151576_e,
including nested classes, using the version's MCP mappings. Run through the
ordinary LaunchWrapper/FML dedicated loader with offline libraries, check for
AVAILABLE and require exit zero. The real callback precedes additional old
registrations in pre-init; target subscriptions register at their own event.
Do not rerun matching receipts. To verify the three captured working folders:

    python3 proof/render.py verify alias "$ORIGINAL_HOME" "$STAGES_HOME" "$TARGET_HOME"

Each verified pair has 4 × 42 stage rows plus 4,817 exhaustive rows, including
IDs -2..4150, English and Turkish locales, nulls and an unregistered block.
Combined SHA-256 in that order:

* stock: `27e6a683a8f3cb2ad52e204f08c2093c96818335407ca3d1dfb7119fa248055e`
* custom and permuted: `f2364cb034440cbe3ca9e4520bcf4cccb05a324391f3b91554377a146222d31d`
* case: `ec920fcd45176f4befdf7ad10efca8c413f3328e4c7aace41633baa066b9c0c4`
* alias: `45328bb7caad9c57a853872762ea268f4fa0603691364c5ee7b7962a40963fc1`

The swapped target order deliberately shares the custom old oracle. Old extra
IDs 198/199 cannot be recovered from a new direct ID lookup. The early
observation of an as-yet absent custom key is air, whereas selecting the
final table early requires a nonexistent object. These are not five distinct
source projects or whole-mod, client, map-load or world-save acceptance.
