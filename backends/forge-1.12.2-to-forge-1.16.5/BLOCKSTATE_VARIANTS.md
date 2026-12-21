# Stock blockstate variants for Forge 1.12.2 → 1.16.5

This optional rule handles stock blockstate JSON in the ordinary experimental
Analyze and Port pipeline. It does **not** select the Forge custom blockstate
loader. Leave `MODPORTER_FORGE1122_BLOCKSTATE_VARIANTS` unset to keep the
default pipeline.

## Inputs and use

Use absolute canonical paths to the authenticated named 14.23.5.2859 client
export and the two unmodified Mojang client JARs. They are distinct roles:
the source Forge parser establishes the old model interpretation, while the
client archives establish stock resource locations. The target client is
not a substitute for a named Forge build classpath.

```sh
export MODPORTER_FORGE1122_SOURCE_ABI=/absolute/path/forge2859-client-named.jar
export MODPORTER_FORGE1122_BLOCKSTATE_LEGACY_CLIENT=/absolute/path/1.12.2/client.jar
export MODPORTER_FORGE1122_BLOCKSTATE_TARGET_CLIENT=/absolute/path/1.16.5/client.jar
export MODPORTER_FORGE1122_BLOCKSTATE_VARIANTS=closed
modporter analyze --experimental --from forge@1.12.2 --to forge@1.16.5 \
  --src source --rule-report variants-analysis.json
modporter port --experimental --offline --from forge@1.12.2 --to forge@1.16.5 \
  --src source --out migrated --rule-report variants-apply.json
```

The selected module's flat `src/main/resources/assets/<namespace>/blockstates`
directories form a single transaction. The rule translates a sole `normal`
selector to the empty selector. It preserves ordered property selectors and
checks the Cartesian product of the values declared in the table. It turns
`example:shapes/stone` into `example:block/shapes/stone`: the original reader
inserts the `block/` prefix, whereas the target reader does not. Unqualified
model names resolve to the Minecraft namespace. The rule retains whitespace,
line endings, the single-model choice and the original right-angle rotations.

A local model ID requires the corresponding regular file in
`models/block/`; this rule alone never rewrites a model. The independently
selected [stock texture rule](STOCK_MODEL_TEXTURES.md) can update it in
the same transaction using a verified postimage. Stock model references
require an unambiguous entry in both client archives and no stock model
override tree in the module. A texture-only stock namespace is fine. Mixed
source/target shapes, alias locations, links, foreign namespaces, duplicate
keys, escape syntax, custom marker fields, multipart definitions, arrays,
UV lock, weighted choices and incomplete property products are held. One
refusal prevents all table edits. A fully converted cohort makes no changes.
Verification rechecks directory membership, inputs, companion bytes and client
pins; on a late failure the pass attempts rollback without overwriting later
edits.

When [language resources](LANGUAGE_RESOURCES.md) are selected as well, both
rules run in one coordinated pass. An existing conflicting translation, for
example, prevents **all** table edits. Both roles are checked again before
either writer releases its undo state. A refusal reports the affected rule
IDs separately; an empty role does not produce an accepted match. This does
not roll back the initial project copy or unrelated passes. It is not crash
recovery or a lock against concurrent editing.

The rule proves the declared table's model-reference conversion only. Verify
the actual block registry and state domains, custom state mappers, model
parents, textures, resource-pack precedence and client rendering separately.
A successful resource pass is not a successful whole-project build.
