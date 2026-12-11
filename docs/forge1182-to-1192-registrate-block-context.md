# Explicit Registrate committed block-path profile

In Forge 1.18.2 Registrate blockstate builders, a committed Block's old
`getRegistryName().getPath()` can read the same native key through the Forge
1.19.2 Block registry. This optional tool rule rewrites the immediate path
use after proving the stock builder and both compiler bindings. It neither
uses `DataGenContext.getId()` as a substitute nor changes generated asset
names, registration, blockstate callbacks, or the block itself.

The initial scope requires a direct call to the reviewed native
`BlockBuilder.blockstate` on a builder from a private static final exact
`Registrate.create` field, with the native terminal `register()` call.
The receiver must be the direct first lambda parameter and the
`ResourceLocation` must immediately be used as a path scalar. Public or
replaceable factories, custom builders, nested or manually supplied
contexts, stored registry names and broader Forge entries are not
automatically changed. Do not use this scope as proof of reflective,
transformer, or third-party callback equivalence.

## Reviewed inputs

Use the Forge **40.1.0** scoped named ResourceLocation compiler projection
already used by the reviewed sound authority, followed by its unchanged
old Forge compiler role rows and the original Registrate
`MC1.18.2-1.0.25` publisher jar. Its SHA-256 is
`d7edc5b33aa4e948b91d433a8dc2e8ab1dec25b123915a3a81e9bdd4402099a7`.

Append the reviewed named Registrate artifact to the Forge **43.5.0**
reviewed named compiler classpath. The official upstream
`MC1.19-1.1.5` jar is the input, not a substitute for the named output.
Use `scripts/forge1192_rebuild_registrate_block_context_vendor.py` with the
official target SRG-to-named mapping, Forge universal/library inputs and
the pinned ForgeAutoRenamingTool. The script checks the original inputs
and exact produced JAR. It does not download or publish dependencies.

Both manifests contain ordered `sha256<TAB>canonical-absolute-jar-path`
rows. Enter both manifests using the existing evidence convention:

```sh
evidence=$(printf '%s\t%s\t%s\t%s' \
  "$(sha256sum "$OLD_TSV" | cut -d ' ' -f 1)" "$OLD_TSV" \
  "$(sha256sum "$TARGET_TSV" | cut -d ' ' -f 1)" "$TARGET_TSV")

java "-Dmodporter.forge1182.registrateBlockContextEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --from forge@1.18.2 --to forge@1.19.2 \
  --src "$MOD_SOURCE" --out "$PORT_OUTPUT" --experimental --offline \
  --dry-run --rule-report "$REPORT_FILE"
```

Check `forge-typed-registrate-committed-block-path` in the report before
running without `--dry-run`. The profile does not change unconfigured
behavior or author workspaces.

Real Forge DataGen verified the callback and byte-identical generated
blockstate and block-model JSON on both reviewed releases, including the
usual other providers and core transformations. This is not a graphical
client test, a whole-mod acceptance, or proof for custom Registrate owners.
