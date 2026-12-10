# Forge 1.18.2 → 1.19.2 scoped route receipts

From the repository root, run the source-only witness replay with an actual ModPorter CLI classpath, not an upstream donor or a test-double CLI. The external source directory contains source files under each label and path pinned in the script. Repo copies of those third-party files are not needed.

```sh
python3 scripts/tests/replay_forge1182_chat.py --kind random \
  --java "$JAVA17_HOME/bin/java" --classpath "$MODPORTER_CP" \
  --sources "$ORIGINAL_WITNESSES" --work-dir "$SCRATCH"
```

Use `--kind chat` for chat factories, `--kind random` for native Java random
sources, `--kind missing` for registry-scoped missing-mappings handlers, or
`--kind registry` for typed Forge registry handle renames. The replay verifies
exact output bytes, immutable offline preview, and no edits on a second run.
The missing-mappings pass refuses subscribers with effects outside their
original per-registry loop. The Forge 43.5.0 typed getter returns an empty
list for a non-matching registry key. None of these source fixtures claims
whole-project compilation or native Forge event delivery.

Given a genuine Forge 1.19.2 43.5.0 mapped-official target classpath with its real dependencies, verify the actual linked callback and the scoped draw sequence with:

```sh
"$JAVA17_HOME/bin/javac" --release 17 -proc:none -classpath "$FORGE1192_CP" \
  -d "$SCRATCH" scripts/tests/fixtures/forge1182-to-1192/ExactAnimationRandomProbe.java
"$JAVA17_HOME/bin/java" -Xverify:all -cp "$SCRATCH:$FORGE1192_CP" ExactAnimationRandomProbe
```

The probe checks declared and inherited native descriptors, two producer return descriptors and 2,880 small-bound/boolean/float/double draws for the mapped target's LegacyRandomSource versus JDK Random. It does not assert that all possible target runtime random providers use LegacyRandomSource, nor perform a server, world, game or render test.

`ExactMixedDraws.java` uses the same classpath and compares unbounded integers,
longs and four Gaussian draws per iteration, including consecutive cache hits.
The rule does **not** rewrite Random implementations used for `nextGaussian()`;
Forge 43.5.0's LegacyRandomSource can produce different Gaussian bits even
when the integer/long stream remains identical. This is a scoped seeded
comparison only, not an assertion about all engines or worlds.

`--kind event` pins two original repositories for typed event relocation and
accessor changes. Compile/run `ExactEventDescriptors.java` in the same way
to inspect the eight affected getter descriptors on actual target classes.
This checks class linkage, not emission or delivery of the events in-game.

`--kind datagen` covers the native event relocation and preserving whether
each old provider was scheduled. The new registration uses `true` only at
the existing call site; an existing server/client guard is not moved,
removed, or evaluated a second time. Compile/run `ExactDatagenDescriptors.java`
to inspect the actual target method descriptors, not to run Forge datagen.

`--kind armor` checks two original nullable humanoid armor callbacks
including their checksum-pinned superclass. `ExactArmorFallbackProbe.java`
uses a real target baked model and the new native hook to check the null and
unchanged-model fallback cases with one evaluation each. Actual custom
model property copying and client rendering still require a Forge launch.

`--kind subscriber` checks that a former registry-typed notification runs
its original body only for the identical native 1.19.2 registry key.
Observers that use the old event object are deliberately not rewritten.

`--kind loot` covers only in-place modification of the loot list on the
native target ABI, retaining the original `List` overload resolution.
`ExactLootListAbi.java` links the real target hook and checks overload
selection and object identity; it does not verify an individual modifier's
codec, registry registration, or gameplay drops.

`--kind codec` replays all three original serializers and their registrar
as one atomic source group. An unproven read/write shape, extra reference,
or registration failure leaves that group's source bytes unchanged. A
legacy writer that always returned null remains explicitly decode-only.
`NativeLegacyLootCodecParity.java` compares real target DFU/Gson resource
identifier decoding and canonical encoding; it does not launch Forge or
execute live loot-table registration.

`ExactPerBlockOreXp.java` scopes seeded per-instance legacy experience
sampling against actual Java Random and target Forge Mth. Both old
constructors used UniformInt, including an experience draw for a default
zero range, whereas Silk Touch skipped the draw. The fixture verifies
two-block and caller RNG isolation. It does not launch a block break or
assert seed-for-seed parity across the two entire game engines.

The explicitly selected `forge@1.18.1` source profile pins Forge 39.0.36 and
has its own experimental edge to 1.19.2. The narrower common pack only
changes translatable components, the block-entity registry handle, and
join-world events. It never treats a 1.18.1 project as a 1.18.2 project,
changes build metadata, or switches old BlockEntity save hooks.
`replay_declared_1181.py` verifies those limits using the pinned original
Advancement Book project as an external witness, including rejection of
the wrong source version.

### Native singleton block predicate

The legacy factory's argument order is part of the Java call contract. The
generated bridge evaluates `block` before `offset`, then calls the target
singleton factory. The old mapped factory delegates with a single-element list
to the native `MatchingBlocksPredicate`; the target factory builds the same
native predicate type and tests the registered holder at the shifted position.
Check the historical bytecode using the Minecraft 1.18.2 client and mapping
identified by the publisher's version manifest.

The scoped route test checks that the production bridge preserves argument
order and refuses ambiguous bindings. Compiling the generated source against
the target development SDK does not by itself prove a live FML or world run.

### Spawn callbacks that ignore the native entropy parameter

Vanilla's five-argument spawn callback has the same first four JVM argument
types across the route; the final `java.util.Random` becomes `RandomSource`.
The sourced rule resolves the registered callback and verifies its old final
parameter has no references in the body. The target lambda keeps the first four
values and calls the original method with its unchanged typed signature.
Callbacks that read, capture or forward entropy stay unchanged. The focused
route test covers native and same-named custom registration, preview and
idempotence, and refuses an uncertain callback instead of removing behavior.

A separate exact forwarding case accepts only a one-return call to native
`Mob.checkMobSpawnRules` with all five bound parameters in order. Native
`PathfinderMob` inherits it without declaring an overload. The old and new
native implementations both use the position below, the SPAWNER branch and
the state's registered spawn predicate, and never load the Random slot.
`compare_spawn_delegate.py <old-javap> <target-javap>` checks those old/new
18-instruction paths and refuses an unexpected instruction or native call.
This is bytecode readback, not an original or target in-game spawn test.

For the primary 1.18.2 source profile, a single canonical chat wildcard also
supports the same factories when the package and enclosing ancestry cannot
shadow the legacy constructors or Component. Preserve the wildcard itself so
the other chat types keep their original spelling. Unknown or
competing imports and locally declared types leave the source unchanged.
`ExactChatFactories.java` (compile/run against `FORGE1192_CP` as above)
checks native literal/translation payload, style and JSON round trip. It does
not prove packet delivery, visibility, or client rendering.

### Native entity-owned goals

A goal with exact native ancestry can resolve its lexical outer entity's
getter, or a final field of that same source entity type. The old and new
`LivingEntity.getRandom` return the existing entity field directly; the rule
does not replace the receiver, allocate an RNG, or alter its consumers.
Unknown owners, escapes, shadows and unproved draws remain unchanged.
`ExactEntityGoalDraws.java` compares actual target LegacyRandomSource with
Java Random across the admitted bounded and coordinate draw sequences. It
compares equal seed inputs; it does not claim equal engine-generated seeds,
AI ticks, or complete in-world behavior.

### Native loot formula redirect

The exact native ApplyBonusCount.run INVOKE selector and bound Mixin handler
parameter migrate atomically. The rule handles only the observed Formula
invocation and an RNG passed directly to that same formula; it refuses
selectors with extra injection constraints, custom annotation owners, and
escaping entropy. `compare_loot_formula_calls.py <old-javap> <target-javap>`
checks the unique call site, enchantment level slot, draw members and
normalized body of each actual native formula. The original CLI output can be
compiled with the matching author access-transformer overlay and normal
Mixin annotation processor to generate the new refmap. Neither native
bytecode inspection nor refmap generation proves a live Mixin launch.

### Native template predicate forwarding

The RuleTest callback changes only its last parameter class. This route admits
a direct, unchanged forwarding override only for the three pinned no-draw
native parents: tag match, block match and block-state identity. Their real
old/new bodies ignore the random parameter and preserve the same predicate
operation. A different parent, sided effects, direct draws, and custom
forwarding stay unchanged. This rule does not migrate any biome membership,
template data, or world generation settings.

`compare_template_predicates.py <old-javap> <target-javap>` checks all three
operations against old publisher-pinned and exact target class bodies.

The private same-class primitive helper case additionally resolves all call
sites to the native entity `this.random` field. It keeps the helper's body
and all call sites unchanged. Public or overloaded helpers, independently
supplied RNGs, method references, possible reflection strings, escapes and
Gaussian draws do not qualify. The equal-seed native fixture also checks
two consecutive floating-point draws and their pitch arithmetic, then
reads the continuation to detect changes in consumption.

### No-player durability with caller-owned Java entropy

This case retains the original receiver/argument evaluation order, the actual
mutable Java Random object, and the old stored-tag EnchantmentHelper lookup.
The new general Forge damage path can use an item's enchantment override;
calling it merely with a relabeled RNG would change the amount and number of
draws. The bridge therefore keeps the no-player control shape and delegates
Unbreaking rolls to the native target operation. Other damage callbacks
and ambiguous receivers remain unchanged.

`compare_durability_paths.py <old-javap> <target-javap>` checks pinned source
and target damage and draw control paths, and the changed vs retained tag
lookup. Compile the generated `LegacyItemDamage.java` with
`ExactBorrowedDurabilityRandom.java` under `FORGE1192_CP`; run
`com.modporter.compat.forge1192.ExactBorrowedDurabilityRandom` with
`-Xverify:all`. This tests actual RandomSource delegation, virtual calls,
stream continuation, and visible refusal of an unproved reseed. It is not
an in-game item or save test.

### Native ore placement context and predicate entropy

The route verifies the complete known OreFeature method group before changing
its four Random types. The native FeaturePlaceContext owns a world-provided
random object, and the original method body, geometry, air rules, and
random consumers are unchanged. The rule refuses unknown ancestry, incomplete
groups, escaped entropy and custom targets. No worldgen RNG is emulated.

`compare_ore_context_calls.py <old-javap> <target-javap>` checks the old
publisher-pinned and exact target getter, RuleTest branch, and air-check path.
`ExactOreContextOwner.java` executes the real target getter with both Legacy
and Xoroshiro sources and verifies stable identity and draw continuation.
It does not compare world seeds or certify in-world ore distribution.

### Legacy block tool hook

The official Forge 40.1.0 release commit
`8ade7bbaebdaa263b0391fd165d5e4e033b52c60` has two distinct phases
(`IForgeBlock.java` Git blob `5718072395119a1bca0fbdc15195df002d848a13`).
It calls the old custom override with the original context getters first,
then considers the additional hoe fallback only for a null result. The
target's merged default performs only its initial capability check.
The bridge retains the original old overload, its unchanged custom body,
and the old default and simulation branches. Only the verified direct
native parent and exact terminal forwarding form are admitted.

Compile the generated `LegacyToolHooks.java` with
`ExactLegacyToolContextOrder.java` using the target development classpath.
This fixture executes the real native UseOnContext API with observable
getter order, both simulation flags, and the second hoe getter, but without
placing a block or running a real item's capability or drop behavior.
