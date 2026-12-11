# Reviewed Forge 1.19.2 BLOCK and BIOME TagKey construction

Use the existing `--route-rule-inputs` manifest with
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_TAG_KEY_BLOCK_BIOME_ANALYSIS`,
under `--experimental` on `analyze` or `port --dry-run`. Apply is
rejected before copying a project, and the default pass is unchanged.

This preview certifies the exact `TagKey.create` method and type-qualified
`Registries.BLOCK` or `Registries.BIOME` field, and their pinned target
counterparts. A proposed edit only changes the key owner/field and removes
an unused exact old import, leaving the tag location expression unchanged.
Value-qualified static fields, uncertified additional owner references,
ITEM and unexpected source graph changes are not admitted. The proposal
appears in report notes; no project output or source edit is written.

The modern ordered inputs are the exact 130-declaration Mojang closure,
1.20.1 DFU and JSR305; the target inputs are the exact named Forge 43.5.0
server declaration projection, target DFU and the same JSR305. The modern closure is reproducible
with the existing sibling `forge1192-block-reverse` producer, which
checks its official inputs and exact result. The target server
projection is not a full joined ForgeGradle SDK and does not replace any
older profile's input. Reproduce it from an official Forge 43.5.0
`--installServer` directory, JDK 17, ForgeAutoRenamingTool 0.1.22
`-all.jar` and srgutils 0.6.2:

```sh
python3 derive-forge435-tag-key-closure.py FRESH_OUTPUT STOCK_INSTALL JDK17_BIN FART_JAR SRGUTILS_JAR
```

The resulting 51-class JAR is an attribution input with SHA-256
`0527173de69e9ce37e732828f0eeb41fb560370d8a7846a322626d8f8fca9d91`. No vendor bytes are included.

Run the portable verification with an unused output directory, JDK 17
**bin directory**, coherent baseline and candidate CLI classpaths, and
the actual compiler inputs:

```sh
python3 verify-tag-key-cli.py FRESH_OUTPUT JDK17_BIN BEFORE_CP AFTER_CP \
  MODERN_DECLARATIONS TARGET_NAMED_FORGE MODERN_DFU TARGET_DFU JSR305
```

Both official Forge 47.3.0 and 43.5.0 stock Linux no-world runs
measured native registry-key identity, same-live-key tag interning, and
cross-role `isFor`/`cast` after Minecraft bootstrap and normal Forge
mod loading. They exited before auth or world setup. No claim is made
about holder behavior, loading tags, equivalent registry state, ITEM,
or full mod compatibility.
