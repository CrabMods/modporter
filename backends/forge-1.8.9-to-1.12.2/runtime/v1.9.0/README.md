# Forge 1.12.2 legacy runtime 1.9.0: declared player event slot

Build with the verified stock Forge 2859 named SDK, project-pinned official
MCP named-to-SRG mappings, ASM 5.2 and Temurin 8u514-b01:

```sh
python3 build.py --java-home "$JDK8" --sdk "$FORGE2859_NAMED" \
  --mappings "$VERIFIED_TSRG" --asm "$ASM52" --output "$NEW_JAR"
```

The only new code capability is `LegacyPlayerEventSlot`, token
`forge1122-legacy-player-event-slot/1`. Each rebuilt 1.8.0 class that is not
the mod version marker is byte-identical in 1.9.0. This version adds one
class and changes the version marker and manifest. Historical artifacts,
capabilities, tokens and selectors remain unchanged.

Opt in with `forge1122-typed-shared-legacy-player-event-v1` and both pinned
named compiler inputs via `--route-rule-inputs`, and exact 1.9.0 via
`--port-catalog`. The package admission verifies its entire artifact digest
and the native acceptance/refusal receipts. The generated Forge mod
requires exactly 1.9.0 and checks the capability in pre-init. The module
supports one authenticated edited Java unit and the ordinary verified
Forge layout; no cross-unit partial publication.

The old public final player slot is a non-virtual field read. The modern
public getter is overridable, so the bridge reads the exact target
`PlayerEvent` private final field, without invoking the getter. The typed
rule checks the original declaring owner and target helper signature and
does not edit receiver expressions, authored subscription annotations,
other event fields, or the event posting path. It does not convert
`AttackEntityEvent.target`, held items, world access, or combat behavior.

Verification used scoped inherited field reads authored in Battlegear and
Zelda Sword Skills. The two ordinary generated witnesses used stock Forge
2859 attack-event dispatch with a real FakePlayer, a distinct overriding
author subtype, canceled-event priority and real actor identity. They
observed one runtime class and anchor, rejected the wrong token, and saved
and stopped the dedicated session. A separate wrong-version launch with
1.8.0 stopped before readiness. These are component and packaging gates;
no whole-mod, client, other-capability-on-1.9 or Strict claim.

