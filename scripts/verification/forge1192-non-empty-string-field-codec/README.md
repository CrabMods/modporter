# Reviewed native non-empty string codec field

The default-off `PUBLISHER_1201_TO_FORGE_435_NON_EMPTY_STRING_FIELD_CODEC`
profile ports a single original `ExtraCodecs.NON_EMPTY_STRING.fieldOf("…").forGetter(…)`
inside a directly owned `static final` RecordCodecBuilder initializer.
The getter lambda or method reference, literal name, initialization site,
envelope, and all other Java files are preserved. Direct, wrapped, exposed,
and multiple codec accesses are deliberately not substituted.

The target helper applies the exact same validation on encode and decode
with the target DFU Codec.STRING/flatXmap API: Java String.isEmpty(), not
isBlank(), no trim/case/Unicode normalization, no fallback, no partial
value, and the literal native validation text. This does not backport
codec reference identity, arbitrary holder/registry files, Magic Painting
registration, or an entire mod.

## Replay

Run `verify-non-empty-string-field-codec.py <java17> <normal-cli-classpath>
<modern-tsv> <target-tsv> <new-output-root> [cases...]`. The TSVs use the
existing ordered `sha256<TAB>absolute artifact path` format. Source and
target each need the exact authoritative DFU (6.0.8 and 5.0.28).
Target is the genuine Forge 43.5.0 official-named projection
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.

To reconstruct the minimal original first-entry SDK, use publisher Minecraft
1.20.1 SRG server `cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2`
already recovered from Forge47.3.0. Archive every
`net/minecraft/util/ExtraCodecs*.class` entry matching the exact main
class or its nested classes, in lexical order with a 1980-01-01 timestamp,
ZIP_DEFLATED defaults; expected SRG projection
`e0d4af31f7de3515a262ec6a2b89daef55d75a915cfde6ade93f9074766d258b`.
Rename with ForgeAutoRenamingTool 0.1.22-all (same mapping derivation as the
existing native backport profiles), ordinary `--map srg-to-official.tsrg
--threads 1`, with `--lib` for the original server and its exact
publisher runtime dependencies. The original mapping is
`9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06`.
Expected named first record
`b5ee75b54ae8a4a5d4e0032bd8d3d4cce2b01d64f26d7f9bd2821ac6a0159565`;
no third-party artifact is shipped here.

The automatic checks exercise ordinary simple/qualified/nested-record Port,
six pre-copy refusals, default Analyze, reviewed Analyze, and byte identity
of the emitted source. The unchanged source fails real target javac with
the missing field. Exact emitted source compiles under `-Xlint:all -Werror`.
A Linux pure native DFU comparison of both artifacts (no FML/game) matched
24 encode/decode rows in plain and compressed contexts, including empty,
space, tab, Unicode, and NUL text. Expected stdout SHA-256:
`aeb5e387957d86bbbdb591d0ffa0f15ee99004bcd6b2082b6e154fa291433aa5`.
