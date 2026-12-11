# Forge 1.18.2 crafted-result player getter

This optional Forge 1.18.2 to Forge 1.19.2 backend rule changes only the attributed `ItemCraftedEvent` player getter, from `getPlayer()` to `getEntity()`. The event and callback signatures, event installation, priority, result stack, and crafting matrix are not changed.

The input must already exclude non-native subclasses with an initial exact-class early return. The candidate must be a private static callback referred to once by a typed `MinecraftForge.EVENT_BUS.addListener` call with the exact event class and literal `receiveCanceled=true`. The rule does not add the guard, turn on canceled-event delivery, or rewrite event escapes, reflective/method-reference getter uses, callback aliases, or cancellation observations. In the measured stock Forge pair, the target can cancel this event and suppress ordinary consumers even though crafting still completes. Arbitrary subtype dispatch and unguarded/public subscribers are not equivalent.

Supply the explicit JVM property `modporter.forge1182.craftedResultActorEvidence` as four tab-separated fields:

```text
originalManifestSha256    /absolute/original-manifest.tsv    targetManifestSha256    /absolute/target-manifest.tsv
```

Each manifest is UTF-8 with one lowercase SHA-256, tab, and canonical absolute file path per line. The first four operands in order are the patched Forge server JAR, vanilla SRG server JAR, matching Forge universal JAR, and matching EventBus JAR. Only stock Forge 40.2.0 (older) and 43.5.0 (target) are currently reviewed for this profile. Obtain them from their matching official Forge server installs. After the four pinned roles, list only the required additional compiler artifacts in order. Resolve paths rather than passing installation symlinks. The compiler scan rejects conflicting owner classes, versioned shadows and implicit JAR class paths. This is a server compiler scope, not a substitute for a full named SDK or a full project build.

Run ordinary ModPorter `port --from forge@1.18.2 --to forge@1.19.2 --experimental --src <source>` with the evidence property and optionally `--dry-run --rule-report <file>`. Missing/nonmatching evidence does not enable the rule. A requested profile whose source graph or postimage cannot be attributed fails without writing that transaction. The companion native-role JUnit uses the manifest paths in `modporter.test.craftedResultOldManifest` and `modporter.test.craftedResultTargetManifest`; the manifest rejection test runs independently.
