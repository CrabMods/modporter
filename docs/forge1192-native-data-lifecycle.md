# Explicit native data lifecycle (Forge 1.18.2 to 1.19.2)

Use only for a project run by the stock Forge data launcher, with one
source-owned mod root, one automatically registered MOD-bus GatherDataEvent
subscriber and no out-of-graph callers, event publishers or generator
substitution. This is an operator-specified lifecycle boundary. An annotation
does not prove that an external caller cannot invoke a public Java method.
Do not use this profile for library APIs or custom launches.

Set the JVM property `modporter.forge1182.stockDataLifecycleEvidence` for
the experimental Analyze or Port route to the four tab-separated fields
described in [named resource contracts](forge1192-named-resource-contracts.md).
This admits the same exact, ordered 40.3.0 and 43.5.0 named SDKs. The property
can stand alone or contain exactly the same value as the named resource
or named JEI category profile. The test JVM uses the corresponding
`modporter.test.namedResourceOldManifest` and
`modporter.test.namedResourceTargetManifest` paths.

The source must already test DatagenModLoader.isRunningDataGen(), use
the direct event generator alias and explicitly select includeServer()
and/or includeClient(). The rule preserves the authored selection, even
when a model provider is registered for server generation. No new guard,
filter, inferred side, or deferred construction is introduced.

* `forge-native-data-subscriber-event` binds the old and new event imports,
  subscriber annotation, bus and mod identity. It refuses competing
  callback uses and non-subscriber references to that event type.
* `forge-native-data-provider-schedule` inserts the boolean true in the
  stock enabled-provider overload at the original construction site.
  Only fresh, directly named stock loot, recipe, item-model or block-state
  provider subclasses with transparent constructors qualify. The file
  helper and generator must come from the original event. Authored name
  implementations, storage, initializers, competing identities and extra
  generator scheduling reject the full schedule. A new name read is
  observable when name computation is effectful.

One attributed source graph binds all original Java. A second compilation
rebinds the target schedule and checks the mod, callback, side, provider
and base-class sequence. The callback and provider units must have zero
target diagnostics of severity error. Other units may retain pre-existing
errors; they may not acquire new diagnostics in the schedule comparison.
The original graph, both profile manifests and files are rechecked before
one atomic write. On refusal, neither the old event import pass nor the
old scheduling pass can write over these decisions. Other event families
remain independently available. No property means no change in defaults.

The separate real data-launcher witness uses distinct server loot and
client model branches. All/server/client produced respectively 4/1/3
JSON files on each release, with equal provider order and parsed trees.
The three model files are byte-identical. The loot table serializes object
keys in a different order; array order and all values are the same. This
is not a proof of arbitrary authored provider contents, published mod
compatibility, GUI execution or gameplay equivalence.

