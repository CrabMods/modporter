# Forge 1.18.2 → 1.19.2: private server level-tick callbacks

This opt-in ports the fully attributed stock global-bus listener from
`TickEvent.WorldTickEvent` to `TickEvent.LevelTickEvent`, and its direct
native `world` field accesses to `level`. It keeps the original event
priority, the original literal `receiveCanceled=true`, callback method
reference, conditions, every world/body operation, and any `haveTime()`
calls. The engine checks the exact frozen Java graph again against a second
target compiler role before emitting the atomic transaction.

The callback must be private static, with exactly one explicit native
`MinecraftForge.EVENT_BUS.addListener` edge that supplies the stock class
token. An initial, side-effect-free `event.world instanceof ServerLevel`
or `!event.world.isClientSide` is required, and all behavior must be inside
that true branch. The rule refuses public or annotated callback signatures,
constructors, event-object escape, nominal event type observations,
cancelability reads/writes and other unproved accessors. An existing false
or nonliteral `receiveCanceled` is refused, never silently flipped.

Why these restrictions matter: the target additionally posts its event on the
client, and the target native event was observed to be cancelable where the
historical 40.2.0 native event was not. In an actual target world, a prior
listener canceled the first natural overworld START; a
`receiveCanceled=true` listener still received it, and the original Level
tick still ran and reached END. Retaining this contract does not give
authorization for a client rewrite or cancellation-dependent consumer.

## Compiler role evidence

Use the official dedicated server distributions for **1.18.2-40.2.0** and
**1.19.2-43.5.0** with the actual patched SRG jars and published Minecraft
and MCP mappings, JDK 17, official ForgeAutoRenamingTool `0.1.22:all`, and
official srgutils `0.6.2`:

```sh
python3 scripts/rebuild-forge1192-level-tick-sdk.py old \
  --install "$FORGE_40_2_HOME" --fart "$FART_JAR" \
  --srgutils "$SRGUTILS_JAR" --java "$JAVA_HOME/bin/java" --out "$TICK_OLD_SDK"
python3 scripts/rebuild-forge1192-level-tick-sdk.py target \
  --install "$FORGE_43_5_HOME" --fart "$FART_JAR" \
  --srgutils "$SRGUTILS_JAR" --java "$JAVA_HOME/bin/java" --out "$TICK_TARGET_SDK"
```

For a patch-only historical installation that reuses the exact same Mojang
1.18.2 plus MCP mapping bytes, give their authenticated installation directory
as `--vanilla-inputs`. The script checks the patched 40.2.0 bytes independently.
Each per-side compiler manifest is a physical ordered SHA-256/path TSV. The
three-class mapped artifact is not a full named SDK and is not a runtime mod.

```sh
old="$TICK_OLD_SDK/raw-verified-attribution-classpath.tsv"
target="$TICK_TARGET_SDK/raw-verified-attribution-classpath.tsv"
pin() { sha256sum "$1" | cut -d' ' -f1; }
tick_evidence="$(printf '%s\t%s\t%s\t%s' "$(pin "$old")" "$old" "$(pin "$target")" "$target")"
java "-Dmodporter.forge1182.privateLevelTickEvidence=$tick_evidence" \
  -jar "$MODPORTER_JAR" port --experimental --offline \
  --from forge@1.18.2 --to forge@1.19.2 --src "$ORIGINAL_PROJECT" \
  --out "$NEW_PROJECT" --rule-report "$RULE_REPORT"
```

## Using both the enchantment and tick profiles in one original Java graph

Build the companion named projections with the
[committed enchantment namespace recipe](forge1192-committed-enchantment-namespace.md)
using the **same physical stock dependencies** and verify that the two
per-side manifest tails are byte-identical after the first row. Create one
manifest per profile and per side: the matching named projection first, the
other approved named projection second, then the exact shared stock tail.
Do not duplicate any path. These are the only two accepted companion roles;
their overlapping `ResourceLocation.class` is independently checked to
contain identical bytes. In the following Bash function the output path must not
be one of the input manifests:

```bash
combine_manifest() {
  cmp -s <(tail -n +2 "$1") <(tail -n +2 "$2") || return 1
  { head -n1 "$1"; head -n1 "$2"; tail -n +2 "$1"; } > "$3"
}
```

Bind the two newly generated manifests for each profile by SHA-256 as covered
in the applicable instructions, and pass both JVM properties in the ordinary
run. The tick property uses SHA/path pairs, the enchantment property uses
path/SHA pairs. The exact compiler role order is checked per profile, the
shared suffix is checked across profiles, and an error or refusal in either
profile blocks both sets of edits in the same transaction.

No profile is enabled by default. The native validation covered dedicated
server START/END in three live stock dimensions and actual supplier and
cancellation behavior. It did not assert graphical client, full author
project compatibility, a different historical Forge minor, or observed
private behavior changed by external reflection.
