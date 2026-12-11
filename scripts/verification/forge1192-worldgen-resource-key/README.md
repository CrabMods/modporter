# Reviewed Forge 1.19.2 worldgen ResourceKey construction

The existing `--route-rule-inputs` escape hatch admits an explicit
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY` manifest
under `--experimental`. The default pipeline is unmodified. This is a
normal `port` profile for one Java file with up to 64 exact native
`ResourceKey.create` sites in a closed, manifest-pinned Java source graph
and native ForgeGradle envelope.

The two roles are `Registries.DENSITY_FUNCTION` →
`Registry.DENSITY_FUNCTION_REGISTRY`, and `Registries.NOISE_SETTINGS` →
`Registry.NOISE_GENERATOR_SETTINGS_REGISTRY`. Both sides certify the
actual static types, generic registry role, field, factory call and source
spans; the second argument is left byte-for-byte. Wrong qualifiers, other
invocations such as registry access, unrelated roles, candidates spread
across multiple files, wrong SDK pins, escaped Unicode source that can mask import references,
and stale input graphs are held or refused. No registry
insertion, feature behavior, codec, or whole mod migration is claimed.

From the matching official Forge 47.3.0 or 43.5.0 `--installServer`
directory, with JDK 17, ForgeAutoRenamingTool 0.1.22 `-all.jar` and
SrgUtils 0.6.2, rebuild exact server-only declaration projections:

```sh
python3 derive-worldgen-key-closure.py FRESH_OUTPUT STOCK_INSTALL JDK17_BIN FART_JAR SRGUTILS_JAR original
python3 derive-worldgen-key-closure.py FRESH_OTHER_OUTPUT STOCK_INSTALL_TARGET JDK17_BIN FART_JAR SRGUTILS_JAR target
```

The two scoped compiler JARs are not full joined SDKs: original 70 classes
SHA-256 `c512f99afce95de5463b119f26d53fdf4e82d1195ef8c6d1d1bff90751fa3f8f`,
target 59 classes SHA-256
`7e120a948169b591af56e2dd0ba95596f4c817bd2085642b1a566f5481b8c8bf`.
The remaining inputs are the exact native version-specific DFU and JSR305.
No vendor binaries are in the repository.

```sh
python3 verify-worldgen-resource-key-cli.py FRESH_TEST_OUTPUT JDK17_BIN BEFORE_CP AFTER_CP ORIGINAL_PROJECTION TARGET_PROJECTION ORIGINAL_DFU TARGET_DFU JSR305
```

This exercises two independent usual `port` commands, checks emitted source
and independently compiles it and inspects the target bytecode. It also
tests unchanged default JSON and authority refusals. Scoped actual stock
Linux runs independently checked live key identity, role/cast boundaries
and caller-side argument evaluation on both versions after Forge mod
loading but before authentication/world setup.

For the multi-site behavior only, without replaying the unchanged single
role checks, run the sibling `verify-worldgen-multi-site.py` with the same
arguments but a fresh output directory. It checks a mixed fully qualified
and imported, duplicate-role three-site input, native bytecode evaluation
order, unchanged default output, and whole-file refusal of a mixed owner
or a cross-file candidate. The report counts one file edit and lists the
number of separately certified factories and source spans.
