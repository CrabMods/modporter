# Reviewed immediate criterion composition (Forge backport)

The reviewed profile is off by default. In a closed, attributed Java
workspace it translates only direct modern
`ContextAwarePredicate.create(...).matches(...)` or `.toJson(...)`,
and the corresponding exact `EntityPredicate.wrap(EntityPredicate.ANY)`
forms. The old native factory is `EntityPredicate.Composite`. Argument
expressions and their order, short circuit behavior, and the terminal
argument remain unchanged. An exact unused modern type import is removed
only after all uses in the changed file are proved to be consumed factories.
The staged target declaration and all original/target compiler spans are
verified before the ordinary Port can write. No runtime or public API
alias is added.

Outside scope: stored or returned criterion objects, method references,
static or wildcard criterion imports, reflective and dynamic wrapping,
author-specific triggers, and context-validation/codec ingress
(`fromElement` is not equivalent).

For the whole-project reviewed envelope and physical files manifest see
[the reviewed biome keys procedure](../forge1192-biome-native-keys/OPS.md).
The first row is `profile<TAB>PUBLISHER_1201_TO_FORGE_435_IMMEDIATE_CRITERION`.
Use the official modern projection script there with mode `criterion`;
the resulting 310-declaration archive must match SHA-256
`d8f01327ac28d1f74fa48c2b4531204cf57e7ec69a0d6f93913eaeeb2a9f4758`.
Use the classpath closer modes `modern-criterion` and `target-criterion`.
The old compiler SDK is the separately derived official Forge 43.5.0
named artifact, SHA-256
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.

    python3 verify-immediate-criterion.py /path/to/java "$MODPORTER_CLASSPATH" \
      /path/to/modern-criterion.tsv /path/to/target-criterion.tsv /path/to/new-output

The standalone replay checks two normal Ports, default and no-write
controls, and refuses escaping types, method references, dynamic wrap,
source-owner shadowing and pre-staged argument-order changes. Separately,
stock Forge 47.3 and 43.5 no-world validation produced byte-identical
normalized rows for ordered conditions/serialization, short circuit,
throwable identity, empty AND, and the native ANY singleton. This is
not a full advancement, gameplay, author project, or client test.
