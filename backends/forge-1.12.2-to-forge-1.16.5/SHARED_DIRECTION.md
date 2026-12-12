# Shared direction tables and direct ordinal reads (opt-in)

The source table is a live array, not an enum factory. Replacing it with
`Direction.values()` allocates a detached copy. Replacing an array read
with `Direction.byIndex(i)` wraps out-of-range indices where a direct
Java array access would throw. This profile preserves the original array
access, including the exception, and keeps aliases attached to the native
array used by the target indexed lookup.

## Preparing compiler inputs

Prepare the exact inputs in [STOCK_GEOMETRY.md](STOCK_GEOMETRY.md), including
the old named client, Guava, both unmodified MCP projections and all applicable
resource or translation settings. Use a local Maven repository containing the
eleven tool dependencies pinned by the adjacent script. There are no downloads.
Run this with the Forge access transformer 3.0.1 and Temurin 8u514-b01:

```sh
python3 prepare_direction_access.py --java "$JAVA8/bin/java" \
    --maven "$MAVEN" --stock "$PROJECTION" --config "$MCP_CONFIG" \
    --snapshot "$MCP_SNAPSHOT" --out "$ACCESS"

export MODPORTER_FORGE1122_STOCK_GEOMETRY=mcp-20210309-shared-direction-at
export MODPORTER_FORGE1165_DIRECTION_AT_CLIENT="$ACCESS/client-access.jar"
export MODPORTER_FORGE1165_DIRECTION_AT_SERVER="$ACCESS/server-access.jar"
```

Use a fresh directory or pass `--verify-only` to validate existing outputs.
Use absolute canonical paths. Do not publish or redistribute the game inputs
or projections. The script verifies the SRG-to-MCP mapping and allows exactly
one named class file to differ on each side. The CLI verifies the complete
ordered member commitment, then pins each local archive's SHA-256 across the
transaction. Archive timestamps are not a portable byte identity.

Run the ordinary experimental Analyze and Port commands. This profile adds
two coordinated roles to the existing experimental provider:

* `forge1122-1165.stock-geometry-shared-table` verifies the old symbols and the
  combined target Java graph against **both** transformed projections.
* `forge1122-1165.shared-direction-access` creates or reuses the exact declaration
  in `src/main/resources/META-INF/accesstransformer.cfg`:
  `public net.minecraft.util.Direction field_82609_l`. It retains static and final.

The target ForgeGradle workspace **must** use that file as its access transformer
and package it under the same path relative to the resource root. For example,
in its existing `minecraft` block:

```groovy
accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')
```

This rule does not edit a build script, configure a custom resource layout,
install an SDK or verify reobfuscation. Without the AT, the emitted member is
private and the target compile should fail. Existing custom ATs must be reviewed
and merged separately, not overwritten. Keep the unmodified stock profile
free of both access-control environment variables.

## Supported contract

* Static final array aliases and sibling arrays of direction literals; direct
  array readers indexed by their integer argument, with no side-effect receiver.
* A private static iterator converter overriding a generic integer callback.
  Its source-backed cursor must forward the callback result directly from
  `Iterator.next()`; capturing or observing an erased value is not a proof.
  Existing literal masks, iteration, exceptions and order are not rewritten.
* The complete captured source graph is checked, including callers that never
  spell a moved type. Other stock geometry and disjoint translation/resource
  roles can join the same transaction. An unknown binding or late check failure
  prevents a partial migration. Concurrent external edits are not overwritten.

The raw target MCP projections are independent controls, **not** patched Forge.
Layered Forge 36.2.34 side observations are additional evidence only, never a
substitute for the requested named 36.2.42 SDK. Source attribution does not
prove external binary callers, deployment of the AT, interactions with other
transformers, registry initialization, saved games, rendering or full-mod parity.

The focused regression test accepts system properties
`modporter.test.direction.client` and `modporter.test.direction.server` for these
two transformed projections alongside the original stock input environment.
Do not count a skipped test as a pass.
