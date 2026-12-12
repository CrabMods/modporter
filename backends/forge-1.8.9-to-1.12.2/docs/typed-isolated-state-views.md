# Isolated metadata record profile

The registry-key profile deliberately stops at block identity and spelling.
A separate **data-only** profile handles a state-to-integer round trip in a
standalone record converter. Never use it to install a gameplay mod. An
unregistered view must not go to a game world, a renderer, a packet or a
save. This is not a translation of suspended wire or triggered command
block behavior in a new world.

## Inputs

Start with the exact 23-line selector and external catalog from
[typed-block-keys.md](typed-block-keys.md). Keep that selector intact for
ordinary gameplay work. In a separate selector replace the first line with
`forge1122-typed-isolated-state-views-v1` and append the following:

    forge1122-isolated-state-view-runtime/1
    /absolute/canonical/modporter-state-view-1.0.0.jar
    forge189-data-records-only/no-game-state-transport/1

Use the same Analyze and Port commands on the **complete data record
project**. No extracting or dropping a gameplay consumer to claim a complete
port. Build and install the [state-view component](../runtime/stateview-v1.0.0/README.md)
in the isolated data loader alongside the other four components. SHA-256:
`2103ec750a21e8af588e6d8d57b529742438d4c2fc8f47cbbfb6381da57c371e`.

## Data boundary

Every physical Java unit must be an independent, top-level data record
without foreign supers, anonymous classes, other game dependencies, public
storage or calls to external consumers. A public IBlockState result or
parameter is a data boundary: only a state from this view contract may be
passed back for either changed stock block. No unversioned target state has
a recoverable old suspended bit. The profile deliberately requires a separate
data consumer and does not produce or prove such a consumer for a live world.

The normal typed backend verifies original and staged SDK members,
declarations, receivers, exact primitive descriptors, private storage,
argument order and result sinks. Reverse metadata needs the exact owner
obtained from the very same state parameter immediately beforehand, with at
most one intervening store of that parameter into an owned private state
field. Side effects, reassignment and aliases are not accepted. All staged
units must attribute without errors. No unrelated gameplay spelling pass
runs after a refusal in this data-only profile. The other profiles are
unchanged.

## Verification

Set MODPORTER_FORGE189_STATE_VIEW_INPUTS to the new external selector and
MODPORTER_FORGE189_DECORATION_CATALOG to the ordinary 2.2.0 catalog for
ForgeTypedStateViewsPassTest. The runtime fixture and independent oracle
verify 258 property combinations, signed masks and custom virtual overrides.

For the author-class comparison, reuse the registry proof inputs and the
same unmodified record source. Emit the new source using the ordinary
commands above. Compile the generated class independently on JDK 8 with
all five components. Add the installed state-view module to the availability
check in the same external test driver. Use the registry proof's strict
reader **without** the metadata-drift option. It now requires 7,745 identical
rows per scenario, including every one of the 198 × 16 stock metadata probes.
The stock, custom, reordered, case and alias scenarios all matched. Reject
the full gameplay tree without changing a source file: one of its consumers
passes a state into a native world. That integration is still unverified.
