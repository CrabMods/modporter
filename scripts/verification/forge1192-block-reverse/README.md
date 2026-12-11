# Reviewed built-in BLOCK reverse lookup (analysis only)

This explicit Forge 1.20.1 to Forge 1.19.2 profile reuses the existing
`--route-rule-inputs` manifest. Start the manifest with
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_BLOCK_REVERSE_LOOKUP_ANALYSIS`.
Use normal `analyze` or `port --dry-run` with `--experimental`.
Ordinary Apply rejects this profile before it copies the project. The
preview does not write project files or enable a new default. Its accepted
outcome and proposed target file hash are report notes, not applied edits.

The reviewed closed source graph must have an exact ForgeGradle envelope
and one supported source file. Both Java compilations prove the real
type-qualified static BLOCK field with the complete
`DefaultedRegistry<Block>` type and the native `getKey(Object)` binding.
Only the owner spelling changes; the argument expression and its surrounding
comments are preserved. Value-qualified static fields, other uses of the
old owner in the candidate file, and stale or changed source graphs are
refused. It does not apply to a level's feature-filtered holder lookup,
arbitrary registry values, or registry synchronization and remapping.

The rows of the manifest are `source<TAB>SHA256<TAB>relative-path` and
`modern-or-target<TAB>SHA256<TAB>absolute-physical-path`. Modern order:
the publisher-derived declaration closure, original DFU, JSR305. Target
order: exact named Forge 43.5.0, target DFU, the same JSR305. The hashes are
pinned by the profile. The modern closure comes from authenticated Mojang
1.20.1 client bytes and official mappings, reduced to 130 declarations
using the shared ASM declaration-filter format. To regenerate it locally from official Mojang inputs, run the sibling
producer with a fresh output directory, a JDK 17 **home directory** and
the authenticated ForgeAutoRenamingTool 0.1.22 all-JAR
(SHA-256 `c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679`):

```sh
python3 derive_publisher_block_reverse_closure.py NEW_DIR JDK17_HOME FART_ALL_JAR
```

The accepted output is `NEW_DIR/modern-one-key-official-derived-named-closure.jar`,
with 130 declarations, 361,658 bytes and SHA-256
`640015baa925f401cef8eda737851d0baebf5d43654e8bd843f48f51d08f6303`.
The producer checks both publisher input pins and the exact output pin,
and records per-entry hashes. Do not use a failed or differently hashed
derivation. No vendor bytes are included in this repository.
The old public `Registry.BLOCK` is deprecated. Ordinary javac must report
the warning; this preview does not assert `-Werror` success.

Run the portable replay with a JDK 17 **bin directory**, coherent before
and after ModPorter classpaths, and physical compiler-input paths:

```sh
python3 verify-block-reverse.py FRESH_OUTPUT JDK17_BIN BEFORE_CP AFTER_CP \
  MODERN_DECLARATIONS TARGET_NAMED_FORGE MODERN_DFU TARGET_DFU JSR305
```

It verifies two independent normal Analyze inputs, per-input ordinary
target javac and javap, unconfigured report parity, dry-run behavior,
incorrect pin, inherited value qualifier, stale graph and Apply refusal
before copy. Each case checks that no project output directory is created
and the input bytes are unchanged. The existing nominal, coordinate and
composition verifiers can be run independently against the same coherent
before/after classpaths to cross-check the earlier profiles.

The actual Forge 43.5.0 no-world witness checked registered reverse
reads, including a controlled registered block, default on an absent
owner, and operand evaluation/exception preservation. Forge 47.3.0 was
not run: original evidence is confined to the authentic inspected
lookup and wrapper bytecode under matching registration state.
