# Explicit native event and stack profile

This profile composes the seven 2.0 event helpers and the 2.1 raw ItemStack
comparison in one transaction, not independent text substitutions. It does
not extend the default route and cannot be combined with a 1.x install.
The 2.0 event-only profile and all previous artifact identities are unchanged.

Build the shared runtime using ../../runtime/v2.1.0/README.md. Use a separate
copy of this catalog directory outside the checkout. Place the exact artifact at

    m2/com/modporter/forge1122-legacy-runtime/2.1.0/forge1122-legacy-runtime-2.1.0.jar

The receipt is an immutable binding of the tested artifact, source revision
and old/target observations; it is not a signature or authorization to trust
an arbitrary input. Create a separate UTF-8 selector with three lines:

    forge1122-typed-shared-native-event-stack-slots-v21
    /absolute/physical/path/to/old-named.jar
    /absolute/physical/path/to/installed-client-named.jar

Require ForgeBin 2318 stable_22 SHA-256
0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192
and the installed 2859 client export
af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d.
Use a flat physical java/ plus resources/ project on the ordinary path:

    modporter analyze --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --route-rule-inputs "$SELECTOR" --port-catalog "$CATALOG" \
      --rule-report "$ANALYZE_REPORT"
    modporter port --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --out "$PORT" --offline --no-resolve-deps \
      --route-rule-inputs "$SELECTOR" --port-catalog "$CATALOG" \
      --rule-report "$PORT_REPORT"

## Selection and refusal

Only the exact old instance isItemEqual and static areItemStackTagsEqual
symbols qualify. An ordinary instance method must use the same two native
local/parameter symbols, in order, in a short-circuit conjunction. A leading
right-operand null check stays in place. The rule replaces just the two call
prefixes; it never merges the calls, reorders the tests, switches to the new
empty-stack semantics or replaces the left-hand equals dispatch.

An independent equality, reversed pair, evaluated selector, escaping reference,
unstable operand, unsupported event assignment, shadowed runtime or invalid
preInit binding must not partially install the other edits. The staged pass
binds every helper owner, signature, argument token and boot dependency using
the target compiler. Each application must launch with the one attested SRG
library, under the exact stock loader/SDK assumptions of the runtime.

## Verification scope

Ordinary Analyze and Port selected 2 guarded, 3 mixed and 12 event-only
sites on three independent scopes. All three generated Java consumers
compiled under JDK 8 with warnings fatal. With both comparison consumers
packaged using their emitted ContainedDeps layout and unchanged resources,
the obfuscated Forge 2859 server launcher extracted one shared library,
applied its 11 FMLAT entries and created all three mod instances. The real
FMLServerHandler completed preInit, init and postInit: the shared module and
both consumers were AVAILABLE. The matrix ran against the actual FML-owned
instances, not manually constructed consumers. Its 28,561 rows matched the
old loader exactly, including exceptions and left-hand dispatch counts.

The harness supplies the launch target and exercises the loader lifecycle
without constructing a MinecraftServer. It does not start a game, save a world,
exercise client controls or substitute for whole-mod acceptance. The packaging
check used exact Java compiler output and the emitted layout, not a completed
ForgeGradle build. These consumers contain no remappable game member calls
after conversion. Only the isolated matrix driver required the official
eight member mappings. A stock 1.12.2 comparison is not a safe fallback.
