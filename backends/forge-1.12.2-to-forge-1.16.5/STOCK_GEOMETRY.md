# Integral vector factories, floored inputs and enum offsets (opt-in)

`forge1122-1165.stock-geometry-carriers` is a narrow source profile in the ordinary
experimental route. It is **not a patched Forge compiler, whole-mod acceptance,
or a new entry in any Forge SDK allowlist**. The target controls are unpatched,
signature-stripped Minecraft 1.16.5 client and dedicated server binaries projected
through the same MCP snapshot. Do not redistribute these inputs or projections.

## Offline inputs

Use the original release client and server from the 1.16.5 version manifest, Forge
MCPConfig 1.16.5-20210115.111550, MCP snapshot 20210309-1.16.5 and ForgeAutoRenamingTool
0.1.17-all. The adjacent script pins every archive, the derived TSRG and both complete
projections by SHA-256. Only the last field of member rows is mapped from the two
publisher CSV files; class names, descriptors and unmapped SRG members remain intact.
Use a new output directory and the tested Temurin 8u514-b01 for the renamer.
For existing projections use `--verify-only` instead of rebuilding.

```sh
python3 prepare_stock_geometry.py --java "$JAVA8/bin/java" \
    --client "$CLIENT" --server "$SERVER" --out "$PROJECTION" \
    --config "$MCP_CONFIG" --snapshot "$MCP_SNAPSHOT" --renamer "$FART"

export MODPORTER_FORGE1122_STOCK_GEOMETRY=mcp-20210309
export MODPORTER_FORGE1122_SOURCE_ABI="$LEGACY_NAMED_CLIENT"
export MODPORTER_FORGE1165_STOCK_MCP_CLIENT="$PROJECTION/client-stock.jar"
export MODPORTER_FORGE1165_STOCK_MCP_SERVER="$PROJECTION/server-stock.jar"
export MODPORTER_FORGE1122_STOCK_GUAVA="$GUAVA_21"
```

The old input is the pinned 14.23.5.2859 client compiler export
(`af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d`),
not vanilla client bytes. Guava 21.0 is
`972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480`.
Use absolute real paths. Run the normal Analyze and Port commands with
`--experimental --from forge@1.12.2 --to forge@1.16.5`, using a full JDK for
ModPorter. If the graph also contains supported old common translation helpers,
enable the local producer profile in [COMMON_TRANSLATION.md](COMMON_TRANSLATION.md).
Closed language, stock model and pack roles may participate. Do not enable
independent Forge Java writers or external dependencies in this profile.

## Contract

* A fresh three-component vector returned directly from an integral factory
  maps to Vector3d. The legacy constructor converts negative zero to positive
  zero; the target preserves the sign. Floating arguments are therefore not
  generally compatible, even when a direct token substitution compiles.
* A single vector input may delegate its ordered final x/y/z fields to an owned
  three-double constructor which immediately floors each parameter into separate
  final integer fields. No intermediate double is exposed or re-ordered.
* Enum entries may supply native direction literals to their own constructor.
  Direction vectors are borrowed into final locals and observed only through
  the native integer axis getters. Rotations and application-owned maps are
  unchanged. No ordinal, mutable-position or world-state adaptation is implied.
* Complete, bounded Java snapshots are attributed with the system compiler
  under Java 8 language/API rules with processors disabled. Caller checks include
  peers that never spell a moved type. Generated target text is attributed twice
  after disjoint Java roles have been combined, not against stale source peers.
  A changed method signature, overload, unsupported value escape, unbound
  target dependency or failed input pin prevents the coordinated writes.
* Only literal imported type spans are replaced. All original source bytes
  around them, including application arithmetic, comments and formatting,
  are retained. Refusal is preferred to replacing a foreign or aliased owner.

This proof is confined to the captured source graph. External ABI consumers,
initialization in a patched game, resource loading, mutable positions, saving
and world behavior require separate evidence. No reflection or application
class loading is used for discovery.
