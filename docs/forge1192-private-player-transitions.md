# Private player transition getters: Forge 1.18.2 to 1.19.2

The experimental `forge-typed-private-player-transition-actor` rule changes
only the name of a verified `getPlayer()` call to `getEntity()` on a
`PlayerEvent.PlayerLoggedInEvent`, `PlayerRespawnEvent` or
`PlayerChangedDimensionEvent`. The target call must return the native
`Player`, not either of its bridge return types. No callback, cancellation
setting, priority, registration, guard or event constructor is added or
removed.

## When it applies

The original Java source must have a private static, unannotated,
unsynchronized void callback and one direct, typed
`MinecraftForge.EVENT_BUS.addListener` registration. The priority must be
an enum constant. The existing callback must start by rejecting subtypes:

```java
MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, true,
    PlayerEvent.PlayerLoggedInEvent.class, Hooks::joined);

// Inside Hooks:
private static void joined(PlayerEvent.PlayerLoggedInEvent e) {
    if (e.getClass() != PlayerEvent.PlayerLoggedInEvent.class) return;
    var actor = e.getPlayer();
}
```

The existing `true` matters. In the scoped stock EventBus test below, a
higher-priority listener canceled all five posts on the target but could
not cancel any on the source. A `false` listener observed five deliveries
on the source and none on the target. A pre-existing `true` listener saw
all five on both sides. The rule never changes `false` to `true`.

The unchanged native respawn flag and the dimension keys are allowed.
Aliases, deferred event reads, unowned getter references and already-present
`getEntity()` reads on the same event family are held. The old inherited
`getEntity()` returns `Entity`; a blind conversion could select a different
overload. An unresolved candidate blocks the entire original-source
transaction. Without this opt-in the legacy pass leaves open PlayerEvent
dispatch unchanged. The StartTracking profile has separate eligibility.

## Reproduce

Use JDK 17, a filesystem supporting SecureDirectoryStream, and a conventional
`src/main/java` graph. Generated and other language source roots are outside
this scope. Each manifest is UTF-8, with exactly three lines, each containing
a lowercase SHA-256, a tab, and a canonical absolute pathname. Use this order:

1. The official Forge universal JAR, 1.18.2-40.3.0 or 1.19.2-43.5.0.
2. The corresponding official ForgeGradle joined SRG JAR, MCP
   1.18.2-20220404.173914 or 1.19.2-20220805.130853.
3. EventBus 5.0.3 or 6.0.3 respectively.

`HistoricRegistryAndTickClasspath.admitPlayerTransitions` pins all six
artifacts independently. No suffix is accepted. The joined JAR supplies
Minecraft class identities only. References to Minecraft members are
outside this profile. Do not substitute a named SDK or the other profiles'
40.2.0 server classpaths.

```sh
pin() { sha256sum "$1" | cut -d' ' -f1; }
evidence="$(printf '%s\t%s\t%s\t%s' "$(pin "$OLD_MANIFEST")" "$OLD_MANIFEST" \
    "$(pin "$TARGET_MANIFEST")" "$TARGET_MANIFEST")"
java "-Dmodporter.forge1182.playerTransitionActorEvidence=$evidence" \
    -jar "$MODPORTER_JAR" port --experimental --offline \
    --from forge@1.18.2 --to forge@1.19.2 --src "$INPUT" --out "$OUTPUT" \
    --rule-report "$REPORT"
```

For the optional compiler tests, supply
`modporter.test.playerTransitionOldManifest` and
`modporter.test.playerTransitionTargetManifest` to the JUnit JVM.
The stock comparison used the official EventBus subclass transformer and
the actual global bus with a null Player, two respawn flags, null dimension
keys and an overriding subclass. It establishes dispatch and getter binding
for those inputs only, not real-player lifecycle timing, world state,
mod compatibility or full server acceptance.

