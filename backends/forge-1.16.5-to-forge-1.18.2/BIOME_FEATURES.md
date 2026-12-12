# Biome feature callbacks (Forge 1.16.5 to 1.18.2)

Use this experimental profile when one Java graph contains **both** the configured feature declarations and the subscriber adding them to biomes. The [declaration-only profile](CONFIGURED_FEATURES.md) is still available. Neither profile runs by default.

## Run

Use the normal `analyze` and `port` commands with these route arguments:

```text
--from forge@1.16.5 --to forge@1.18.2 --experimental --route-rule-inputs MARKER
```

Add `--out FRESH_OUTPUT --offline --no-resolve-deps` to `port` only. Use a separate external marker. Follow the [configured feature marker layout](CONFIGURED_FEATURES.md), replacing **only its first line** with `forge-native-java-biome-features-v1`. The remaining 22 lines specify the 18 pinned compiler inputs, then the original annotation owner's fully qualified name, compiled class path, SHA-256 and registering mod ID. Do not pass a different route's SDK lock.

The input must contain one live config holder, one water attachment block, one feature-data class, one or more feature implementations, separate deferred block and feature registrars, and one subscriber. Additional project files, partial graphs and uncertain ownership are grounds to stop, not permission to remove functionality. An isolated graph is only a component check. Reassemble it with **all** other owners before evaluating the project.

## What changes

* The checked subscriber uses the Forge bus with one default `@SubscribeEvent` callback and one category equality. Every public mutable configured field must have exactly one direct initialization and one direct use in the callback. The callback may iterate the fields in a different order from initialization. Each call keeps its own decoration step.
* The registration factory binds the original feature handle, attachment handle and live config section. A configured key need not equal a block key. Each configured key also names a placed feature with **no** extra filter, offset or random draw. Before the first registration, the target checks every key in both registries and throws on a conflict. This is not transaction isolation against concurrent registry mutations.
* The callback reads each field at event time. It uses a registered holder only if it still points at that exact configured value and has no placement modifiers. Otherwise it wraps the current value directly, rather than reusing a stale holder. This preserves the referenced value in the event builder; it does not make an unregistered or null value safe for later generation or serialization.
* Block registrations and the owned pickaxe tag are part of the same checked write. An existing tag on the legacy input, a changed tag or a partial target graph does not authorize an overwrite. Reapplying to the complete target checks the generated helper and guards and should report zero edits.

Run `Forge1165ConfiguredFeaturesTest` with the real compiler archives supplied through `modporter.equippedPackage.marker`. Skipped tests without the archives are not a pass. The tests include distinct registry keys, reordered callbacks and constructor roles, rejection of side effects and a late edit during writeback.

## What still needs a world

The rule does not insert a new setup callback. Check the original caller, the registration phase, competing packs and the actual biome settings. An event-bus test does not establish successful terrain placement, deterministic cross-version seeds, codec safety, chunk persistence or save/reopen behavior. Keep the dimension-visit and world-content gates active.
