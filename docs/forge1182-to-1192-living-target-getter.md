# Typed LivingChangeTarget getter migration (Forge 1.18.2 to 1.19.2)

This experimental ModPorter rule changes only the attributed Forge
`LivingEvent#getEntityLiving()` member name to the target's covariant
`getEntity()`. It does not change a listener declaration, mod bus,
cancellation, priority, target type, original target, or new-target writes.

The reviewed historical authority is the Forge **40.3.10** official dedicated
distribution for Minecraft 1.18.2. Use its installed server directory to
generate the ordered compile-role TSV. This is a scoped SRG-backed evidence set:
it is not a complete named author SDK. The target is the reviewed Forge
**43.5.0** named compile-role manifest used by the existing LivingDeath rule.
Do not substitute a different Forge build or an arbitrary target compiler JAR.

```sh
python3 scripts/forge1192_prepare_40_3_10_living_target_classpath.py \
  "$FORGE_40_3_10_SERVER" "$NEW_OLD_ROLE_TSV"

old_sha=$(sha256sum "$NEW_OLD_ROLE_TSV" | cut -d ' ' -f 1)
new_sha=$(sha256sum "$REVIEWED_TARGET_TSV" | cut -d ' ' -f 1)
evidence=$(printf '%s\t%s\t%s\t%s' "$old_sha" "$NEW_OLD_ROLE_TSV" "$new_sha" "$REVIEWED_TARGET_TSV")

java "-Dmodporter.forge1182.livingTargetGetterEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --from forge@1.18.2 --to forge@1.19.2 \
  --src "$MOD_SOURCE" --out "$PORT_OUT" --experimental --offline \
  --dry-run --rule-report "$REPORT_JSON"
```

Use absolute, canonical paths for both manifests and all JARs. The two manifests
are UTF-8 files with one `sha256<TAB>absolute-jar-path` entry per line in the
reviewed classpath order; do not reorder the entries. Check the rule report for
`forge-typed-native-living-change-target-getter` before an ordinary run without
`--dry-run`. The same Forge 40.3.10 evidence can independently enable the
existing `modporter.forge1182.livingDeathGetterEvidence` property, including in a
single invocation. Existing Forge 40.1 LivingDeath evidence remains accepted
only for that rule.

The source scope is the synchronous, annotated, automatic Forge-bus callback
over the exact event type. Manual calls, authored event subclasses, aliases or
escaping handles, non-Forge buses, and pre-existing erased `getEntity` uses
are outside the rewrite. Use the profile only when the callbacks are consumed
by the native Forge dispatch being migrated, not by third-party reflective calls
or post of foreign event subclass instances. It is not enabled by default.

The Linux component verification covered genuine 40.3.10 and 43.5.0 dedicated
Mob and Brain target changes, redirects, cancellation, ordering, and committed
Brain memory, and compiled the ordinary emitted Java against the target. It does
not certify the whole mod, graphical client, or an arbitrary event producer.
