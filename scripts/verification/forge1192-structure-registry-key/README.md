# Reviewed native structure factory registration keys

Select `PUBLISHER_1201_TO_FORGE_435_STRUCTURE_REGISTRY_KEYS` explicitly
for Forge 1.20.1 → 1.19.2. The ordinary backend only changes the first
argument of an authenticated direct `DeferredRegister.create(ResourceKey,
String)`, and removes its now-unused exact Registries import. Admitted
pairs are `STRUCTURE_TYPE`, `STRUCTURE_PIECE`, `STRUCTURE_PROCESSOR`, and
`TRUNK_PLACER_TYPE`, each mapping to the legacy Registry field of the same
name plus `_REGISTRY`. The official IDs are respectively
`minecraft:worldgen/structure_type`, `minecraft:worldgen/structure_piece`,
`minecraft:worldgen/structure_processor`, and `minecraft:worldgen/trunk_placer_type`.

The paired proofs require the complete native
`ResourceKey<Registry<Role>>` declaration. Role means
`StructureType<?>`, `StructurePieceType`, `StructureProcessorType<?>`,
or `TrunkPlacerType<?>` respectively. The three unbounded wildcard types
must remain nested inside the native Registry key; raw, wrong-role,
rewrapped, or different factory uses are not admitted. The namespace
expression, supplier calls, access transformers and codec definitions
are not changed. No full source tree, world generation/game or mod
registration event is asserted. The provider samples are independent.

Run `verify-structure-registry-key.py <java17> <normal-cli-classpath>
<modern-tsv> <target-tsv> <new-output-root> [cases...]`. Use the same
authenticated first modern and target SDKs and versioned DFU dependencies
as the loot registry guide
(`265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646`
and `17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`).
The modern supplement replaces the loot/event supplement. Under
`net/minecraft/world/level/levelgen/`, pack, in order:

1. `feature/trunkplacers/TrunkPlacer.class`
2. `feature/trunkplacers/TrunkPlacerType.class`
3. `structure/pieces/StructurePieceType.class`
4. `structure/templatesystem/StructureProcessor.class`
5. `structure/templatesystem/StructureProcessorType.class`

These are unaltered entries from official 1.20.1 SRG
`cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2`,
ZIP_DEFLATED defaults with a 1980-01-01 timestamp. Expected SHA-256
`44a19d4c0386b0d8af5111770b3418fb251800eb4cb4be900a4c5c685b3365f9`.
Both Structure and StructureType already reside in the first SDK; duplicate
pinned owners are rejected. No SDK or publisher bytes are shipped.

The harness exercises ordinary paired/qualified Port, five refusals
before output copy, and unchanged default/reviewed Analyze. Target javac
fails on the original field owner and accepts the exact ordinary-emitted
project source with `-Xlint:all -Werror`. Bytecode verifies four actual
distinct native reads with preserved registration supplier callbacks.
