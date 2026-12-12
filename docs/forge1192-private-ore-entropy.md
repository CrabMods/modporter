# Forge 1.18.2 to 1.19.2: private OreFeature predicates

The ordinary experimental route supports an opt-in
`forge-typed-private-ore-entropy` proof. It is separate from the existing
hold on public and protected Random descriptors. A downstream Java caller
can still legitimately rely on those; a local RNG graph cannot authorize
changing them.

A final top-level OreFeature may guard the exact stock FeaturePlaceContext,
borrow context.random() once into a Random local, then short-circuit an
original primitive predicate and super.place(context). The only extra
methods admitted here are private static boolean helpers with a leading
borrowed RNG and primitive data. The constructor forwards the original
Codec<OreConfiguration>. The closed, nonrecursive helper graph admits
literal-positive nextInt bounds, nextFloat, nextDouble, primitive arithmetic
and original short-circuit selection. A new seed, second stream, escape,
field, lambda, synchronized or exported helper, dynamic/invalid bound,
Gaussian or missing stock continuation refuses the graph. The rule never
synthesizes a guard, method or substitute feature.

Both compiler passes use JDK 17 with annotation processing disabled. The
old symbol must be java.util.Random, the target net.minecraft.util.RandomSource.
Only the exact local and private descriptor tokens are replaced, retaining
the public placement ABI, draw order, guard, codec, comments and stock
placement invocation. Every postimage must type-check across the same frozen
source graph. A normalized class digest excludes only the verified RNG
tokens. Thus even a type-correct changed bound, test order or fallback cannot
qualify. All peer transactions share the existing original-source writer.

## Exact compiler roles

Use scripts/forge1192_prepare_player_interaction_roles.py with
`--profile ore`, the original three-role --old-base and --target-base
manifests, the genuine mapped 40.3.0 --old-named build, and --old-dfu
4.1.27 / --target-dfu 5.0.28. Supply the userdev 43.5.0 joined --target-patch,
official --target-map, --fart and --java as in the interaction instructions,
or use an existing verified --target-cached-named projection. The derived
five-role order is named feature classes, Forge universal, joined SRG,
EventBus, DataFixerUpper. This is a narrow compiler role, not a game SDK.

* Old named owner subset (12 classes): beb8f14d6aa50534d5c7601c1d4501430688f35a30f928654e3997705d9e4c9c
* Target subset (13 classes): e5e2fad9e17c4cb9256fb522749955552ae261dc9500f03d7b229d7655276649

Set JVM property `modporter.forge1182.privateOreEntropyEvidence` to the
old TSV SHA-256, old absolute TSV path, target TSV SHA-256 and target
absolute TSV path, delimited by three literal tabs. Run normal Analyze
and Port with --experimental --from forge@1.18.2 --to forge@1.19.2 and
--rule-report; use --offline on Port. JUnit can read those manifests via
modporter.test.privateOreEntropyOldManifest and
modporter.test.privateOreEntropyTargetManifest.

## Evidence and limits

Two independently structured input classes (one short predicate, one
three-helper graph) produced six edits in two files through ordinary
Analyze/Port. The old and generated Java both compiled under -Werror. The
classfiles retain two native context reads and two super.place calls,
one each per callback. Seventeen semantic negatives and five authority
or graph negatives left all input bytes intact.

For isolated execution, private helper source was extracted from the
corresponding original or migrated class, and the compiled helper opcode
listings including member names and descriptors matched that side's actual
classfiles after normalizing constant-pool indices. Each harness used the
real FeaturePlaceContext and checked stream identity, predicate results
and the following RNG draw. There were 8,192 matching rows for Java Random
against the corresponding LegacyRandomSource. Substituting Xoroshiro
changed 6,082 of the 8,192 predicate pairs and all 8,192 complete rows.
This rule preserves consuming the caller's stream, not equality across
different producers. No real block placement, biome, ore-distribution,
seed-level world parity or whole-mod acceptance follows from it.

