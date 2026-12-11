# Forge 1.18.2 → 1.19.2: private server level load/unload callbacks

This experimental profile ports only the closed private listener cohort
for `WorldEvent.Load` and `WorldEvent.Unload` to their respective
`LevelEvent` classes. The only accessor change is genuine inherited
`getWorld()` to `getLevel()`, both returning the same native
`LevelAccessor` reference. The rule retains the entire handler body,
the original condition order, the existing priority and the existing
literal `receiveCanceled=true` registration argument.

The original callback must be a private static method referenced by one
explicit stock `MinecraftForge.EVENT_BUS.addListener` registration with
the matching event class token. It must already start with a single guarded
body whose first two conjunction terms are the exact original stock class
equality and an immediate ServerLevel binding:

```java
if (event.getClass() == WorldEvent.Load.class &&
    event.getWorld() instanceof ServerLevel level) {
    // verified original body
}
```

This guard is deliberately not inserted by the migrator. Native event classes
and their getters are nonfinal; other producers can post a subtype whose
original `getWorld()` override has behavior that a renamed `getLevel()` call
would not preserve. Public handlers and annotation-based subscriptions,
subclassable consumers without the original guard, client observation,
direct construction, event-object escape, and any event cancellation
observation or mutation remain outside this proof. An eagerly obtained
`LevelAccessor` used later or captured as a value in a lambda is retained
exactly. Capturing the event itself, including an asynchronous direct call to
its getter, is not authorized.

The observed target native events can be canceled, unlike the historical
40.2.0 stock events. With natural cancellation by an earlier listener, the
existing `receiveCanceled=true` callback still received the same object;
the stock server independently finished startup initialization and shutdown.
No cancellation receiver flag is automatically changed.

## Run using exact compiler roles

Reuse the official **Forge 1.18.2-40.2.0** and **Forge 1.19.2-43.5.0**
verified physical installation and two ordered manifest files built by the
[private server level tick SDK recipe](forge1192-private-level-tick.md).
They carry the Level/ServerLevel projections and matching native Forge
event-family, loader and EventBus identities. Use the normal compiler
transaction rather than string replacement:

```sh
old="$TICK_OLD_SDK/raw-verified-attribution-classpath.tsv"
target="$TICK_TARGET_SDK/raw-verified-attribution-classpath.tsv"
pin() { sha256sum "$1" | cut -d' ' -f1; }
evidence="$(printf '%s\t%s\t%s\t%s' "$(pin "$old")" "$old" "$(pin "$target")" "$target")"
java "-Dmodporter.forge1182.privateLevelLifetimeEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --experimental --offline \
  --from forge@1.18.2 --to forge@1.19.2 --src "$ORIGINAL_PROJECT" \
  --out "$NEW_PROJECT" --rule-report "$RULE_REPORT"
```

If the level tick profile is enabled as well, the lifetime and tick
properties must point to exactly the same per-side ordered classpaths. When
the enchantment profile is also enabled, use the companion-role recipe linked
above. The shared suffix and matching class bytes are checked, and refusal in
any enlisted profile prevents a partial output across them.

Disabled by default. Independent native evidence came from the natural
startup and unload of three stock server dimensions. It is not graphical
client, existing author project, world reload, or a different Forge minor
acceptance claim.
