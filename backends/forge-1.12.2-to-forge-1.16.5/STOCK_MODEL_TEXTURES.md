# Stock block-model textures for Forge 1.12.2 → 1.16.5

This optional resource rule binds a direct stock texture slot to a target
sprite with a verified identity. It changes only the relevant JSON string
tokens under `src/main/resources/assets/<namespace>/models/block/`. It does
not install a resource pack or copy Minecraft artwork.

## Inputs and use

Use the three canonical client paths described in
[blockstate variants](BLOCKSTATE_VARIANTS.md) plus the official **1.16.5**
Programmer Art object. The 1.16 asset index SHA-1 is
`f3c4aa96e12951cd2781b3e1c0e8ab82bf719cf2`; its entry for
`minecraft/resourcepacks/programmer_art.zip` is 1,500,242 bytes with
SHA-1 `fa089547baae39b6e955f05520c8f4a857a2b508`. The rule verifies
SHA-256 `100128a1c336b37e884241f5411e1677c99512db877fc1c11b9a225bea7c1dc9`
on the pack, in addition to independent pins on the other three inputs.

```sh
export MODPORTER_FORGE1122_SOURCE_ABI=/absolute/path/forge2859-client-named.jar
export MODPORTER_FORGE1122_BLOCKSTATE_LEGACY_CLIENT=/absolute/path/1.12.2/client.jar
export MODPORTER_FORGE1122_BLOCKSTATE_TARGET_CLIENT=/absolute/path/1.16.5/client.jar
export MODPORTER_FORGE1122_STOCK_PROGRAMMER_ART=/absolute/path/programmer_art.zip
export MODPORTER_FORGE1122_STOCK_MODEL_TEXTURES=closed
modporter analyze --experimental --from forge@1.12.2 --to forge@1.16.5 \
  --src source --rule-report sprites-analysis.json
modporter port --experimental --offline --from forge@1.12.2 --to forge@1.16.5 \
  --src source --out migrated --rule-report sprites-apply.json
```

Only the last setting opts in. It can be combined with the blockstate and
[language](LANGUAGE_RESOURCES.md) settings in one call. All selected roles
prepare before any role writes. When blockstates reference models that this
rule also edits, their final check accepts only the exact planned model
bytes. A refusal does not leave one selected role applied and the others
unwritten. Late conflicts unwind owned changes without overwriting an
intervening edit. The initial project copy and unrelated passes are outside
this transaction; it is not a filesystem lock or crash-recovery system.

## What the rule can establish

For example, `blocks/planks_oak` resolves to
`minecraft:block/oak_planks`. The mapping is not a prefix substitution.
The old PNG must be unique by SHA-256 under `textures/blocks/`. Its bytes
must occur at exactly one effective path in the new `textures/block/`
tree when Programmer Art overlays the stock client. That path must exist
in **both** the target default pack and the overlay. Animation metadata,
duplicates, missing assets and ambiguous matches are not inferred. With
these inputs, 421 of 478 original sprites meet the checks.

The scope includes nested stock-format JSON models, local noncyclic aliases,
same-namespace custom slots (left intact), direct faces bound to the local
table, and stock parent paths present on both clients. Unknown loaders,
foreign texture owners, local stock-model or block-texture overrides, mixed
legacy and target slots, links, repeated keys, escaped strings and non-JSON
companions are held. A wholly migrated scope makes no edits on a second run.

The match establishes the stock sprite's identity under Programmer Art.
Default target artwork may differ. It does not validate the whole inheritance
tree, mod-owned assets, resource-pack priority, atlas stitching, GPU results,
or a complete Forge client load. Those remain separate acceptance checks.
