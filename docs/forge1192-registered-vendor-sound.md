# Forge registered external sound playback fields

The explicit `modporter.forge1182.registeredVendorSoundPlayEvidence` profile
is a small source rule, not a vendor SDK port. It is disabled by default and
only applies to Forge 1.18.2 → 1.19.2.

Use the exact named SDK roles documented by the committed-block rule. Append
the authentic external dependency artifacts required for compilation to the
corresponding ordered SHA-256 / absolute physical path TSVs. The currently
reviewed sound role requires publisher release JAR SHA-256
`f4c4f0c934b4fb73c2b8b316820aec866f8d8279f2ead2ebeb63435ad9640267` on the
old side and `1319174ffff5087db8370289a383208c95f1171362dffbb9bdc4ba3b91a9fda8`
on the target. Do not substitute a reconstructed vendor API, an API-only JAR,
or a different release with the same package names.

Specify both manifests, their actual SHA-256 digests, and the old and new
holder names in JVM internal notation (slash-separated class name):

```sh
printf -v evidence '%s\t%s\t%s\t%s\t%s\t%s' \
  "$OLD_MANIFEST" "$(sha256sum "$OLD_MANIFEST" | cut -d ' ' -f1)" \
  "$TARGET_MANIFEST" "$(sha256sum "$TARGET_MANIFEST" | cut -d ' ' -f1)" \
  "$OLD_HOLDER_INTERNAL_NAME" "$TARGET_HOLDER_INTERNAL_NAME"
java "-Dmodporter.forge1182.registeredVendorSoundPlayEvidence=$evidence" \
  -jar modporter.jar port --experimental \
  --from forge@1.18.2 --to forge@1.19.2 --src "$PROJECT" --dry-run \
  --rule-report vendor-sound.json
```

The rule checks specific registered field and canonical resource ID bindings,
not a whole sound catalogue. Only a direct static field read at the native
`Level.playSound(Player, double, double, double, SoundEvent, SoundSource, float, float)`
slot is supported. Non-native calls, arbitrary receiver expressions, other
uses of the owner, and direct reflective owner-name literals remain unchanged.
The complete target source graph must bind through the same native method
and the reviewed target holder before the tool can write. Registry identity
has a real pre-level Forge witness; acoustic output, client playback,
projectile creation, and deterministic audio variation across releases are
not implied. Target playback retains its own native random seed handling.

