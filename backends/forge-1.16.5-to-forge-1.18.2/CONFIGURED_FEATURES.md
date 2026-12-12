# Forge 1.16.5 to 1.18.2: configured feature declarations

This experimental profile moves the Java declaration graph, not the biome injection or world save. The rule is off unless the route receives this marker:

```text
forge-native-java-configured-features-v1
```

Use `--from forge@1.16.5 --to forge@1.18.2 --experimental --offline --no-resolve-deps --route-rule-inputs MARKER` on the ordinary route. The marker is an external text file. Its first line is the identifier above. The next **18 lines** are absolute paths to the same pinned compiler archives, in order, as the equipped-package profile: the two physical legacy projections, the named target, JSR-305, the five legacy library entries, the five target entries, target FML core, the two event buses and target JavaFML language. The last four lines contain the original annotation owner's fully qualified name, absolute path to its compiled class, that class's lowercase SHA-256 and the registering mod ID. Do not put a replacement owner in the project or change the archive pins.

## What the profile owns

Supply a closed Java input with the complete native configuration holder, one water attachment, one feature-data declaration, one or more concrete features and their one deferred registrar. The graph deliberately does not claim the external block registry, biome placement pipeline or a second configuration provider. A mixed, extra or incomplete project is not an invitation to delete files: migrate the other owners separately and validate the **combined** artifact.

* The holder and block must pass their existing structural checks. The data object captures the same live section and attachment by identity. Its amount sampler reads both current integer values every time, returns the lower one without a draw if the range collapses or inverts, and otherwise consumes the original inclusive draw.
* `IFeatureConfig` becomes `FeatureConfiguration`. An explicit `Codec.unit(() -> null)` is preserved, **not** replaced with a fabricated default. Such a codec is not a usable data-driven decoder. This profile does not convert arbitrary codecs.
* Each `Feature<T>` must be supplied lazily by the checked registry with the codec from the bound data class. The registrar's exact key, typed handle, owner ID and mod-bus wiring are retained. Constructing an attachment in a later unregistered callback is not equivalent to fetching the real registered block.
* The old five placement parameters become local bindings from one `FeaturePlaceContext<T>`. The generation-level view is also the height accessor of `ChunkGenerator.getBaseHeight`. Calls reading the already modified world's ocean floor remain level reads. The original random object, numeric bounds, direction-list construction, optional unseeded shuffle and direct placement flags are preserved; no extra draws or substitute generator are introduced.

Both physical source sides must resolve the same contract. The target must independently resolve the generated graph, including symbols, context access and the sequence of operations. The normal transaction checks input ownership and revalidates all postimages before releasing rollback. A second run on an already migrated, complete graph should report no edits.

## Acceptance boundary

For `Forge1165ConfiguredFeaturesTest`, supply `modporter.equippedPackage.marker` with the real compiler inputs. The test constructs a separate annotation owner and closed graph, checks rollback under a concurrent edit and rejects unrelated operations. A missing SDK causes an assumption, not a successful assertion.

Registration, a live reload, amount draws, codec behavior and the early return paths of both placement variants can be checked without a generated world. They do not prove positive terrain placement, cross-version seed identity, biome scheduling, disk chunk persistence or complete mod compatibility. In particular, a stock unseeded shuffle is not a deterministic world seed. Verify live placement and all outside producers and callers against their real worlds before relying on terrain behavior.
