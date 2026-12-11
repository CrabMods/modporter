# Forge stock DeferredRegister sound key

The explicit `modporter.forge1182.stockDeferredSoundRegisterEvidence` profile
is limited to Forge 1.18.2 → 1.19.2. Its ordered old and target classpath
manifests use the named SDK roles and SHA-256 / absolute JAR path TSV format
documented by the committed-block round-trip rule. Each manifest must
contain the entire source graph's compilation dependencies.

```sh
printf -v evidence '%s\t%s\t%s\t%s' \
  "$OLD_MANIFEST" "$(sha256sum "$OLD_MANIFEST" | cut -d ' ' -f1)" \
  "$TARGET_MANIFEST" "$(sha256sum "$TARGET_MANIFEST" | cut -d ' ' -f1)"
java "-Dmodporter.forge1182.stockDeferredSoundRegisterEvidence=$evidence" \
  -jar modporter.jar port --experimental \
  --from forge@1.18.2 --to forge@1.19.2 --src "$PROJECT" \
  --dry-run --rule-report stock-deferred-sound.json
```

Only the stock `DeferredRegister.create(SoundEvent.class, namespace)`
overload is covered. The ResourceKey substitution preserves the original
namespace argument and underlying deferred registration phase. The two
stock runtime versions were checked for pre-enrollment absence, supplier
order, registered object identity, and distinct registry versus asset IDs.
The complete target Java graph must attribute to that exact key overload
before a write. Arbitrary classes and evaluated/dynamic qualifiers are
not generalized. No custom registries, runtime JARs, or worlds are added.

