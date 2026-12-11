# Reviewed native PlayerTrigger dimension criterion (Forge 1.20.1 → 1.19.2)

The default-off reviewed profile
`PUBLISHER_1201_TO_FORGE_435_PLAYER_DIMENSION_CRITERION` replaces native
`EntityPredicate.wrap` with native `EntityPredicate.Composite.wrap`
only when it is immediately the second argument of the exact
`PlayerTrigger.TriggerInstance(ResourceLocation, …)` constructor and
wraps a fresh native `EntityPredicate.Builder.entity().located(
LocationPredicate.inDimension(key)).build()`. The trigger ID expression,
dimension key access, builder evaluation, and public result type stay
in place. Both compilers authenticate the constructor, wrap, all three
builder calls and the native location predicate factory.

The real source shape is used by a released Aether advancement. The
portable examples are independent and contain no author source or
assets. Custom trigger constructors, opaque or reused predicate
builders, method references, computed dimension keys, and different
target source bytes are not selected. This does not apply to
ItemUsedOnLocationTrigger, open custom trigger inheritance, or arbitrary
context predicates.

## Replay

Derive the 47.3.0 official-named closure with
`../forge1192-biome-native-keys/derive-official-modern-biome-closure.py`
mode `player-dimension-criterion`. Its first classpath entry is SHA-256
`75f7b1672c1877a32e0253582f810b8d89c185e97e8ae10c30379f8d92ababab`.
The corresponding ordered TSV is
`closed-player-dimension-attribution.tsv`. Use the authenticated
43.5.0 named SDK with first artifact SHA-256
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.

Run `verify-player-dimension-criterion.py` with JDK java, ModPorter
classpath, the two compiler input TSVs, and a new output directory.
Then run `verify-emitted-player-dimension.py` against the accepted
ordinary outputs. It genuinely compiles both target shapes, checks
the alternate emitted constructor, uses official FART and runs the
direct shape through the matched official vanilla Bootstrap. The
native check retains the supplied trigger ID and compares serialized
THIS-entity dimension predicates for Overworld, Nether, End, and
a custom dimension key. It does not exercise an advancement firing,
a physical dimension transition, FML, or a world.
