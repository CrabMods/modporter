# Forge 1.20.1 → 1.19.2 categorized cooking callback boundary

When the existing categorized recipe profile is explicitly active, it now
refuses recognized native categorized smelting and blasting calls instead of
treating their output like an inert Item. Neither route currently proves the
observations of a potentially open `ItemLike.asItem()`. The same guard is in
the separately gated provider closure before its runtime-generated edits.
The guard does not delete a recipe or choose a replacement. Default execution,
the existing runtime artifact identity, and supported smoking/campfire
construction are unchanged. Vanilla field spelling alone does not supply
the missing proof to this profile. Arbitrary generic/custom serializers
remain outside this gate.

## Native witness

Run the two commands with separate fresh directories and genuine Forge server
installations, using JDK 17. This starts each genuine Forge loader up to
post-mod-loading, calls the stock methods, and returns without a world:

```sh
python3 replay-native-cooking-callback.py original ./fresh-47.3 /path/to/forge-47.3.0 /path/to/jdk17/bin
python3 replay-native-cooking-callback.py target ./fresh-43.5 /path/to/forge-43.5.0 /path/to/jdk17/bin
```

The original uses the stock generic factory with four actual vanilla
serializer fields; the target uses the corresponding old native factory. A
changing callback demonstrates that the old furnace result can be a different
Item and that a later exception can escape only on the original. Six
smoking/campfire traces match byte-for-byte. The fixture checks the actual
result Item, callback number/order, and reaching/not reaching a later throw.
It does not launch or revalidate a previously accepted mod JAR.

## Ordinary entry point

Run `verify-cooking-callback-cli.py JAVA BASELINE_CP FIXED_CP FRESH_OUTPUT`
with the ordinary CLI classpaths compiled on either side of this change. It
checks default-identical source output, actual nonzero refusal before writes
by the categorized pass, and identical handling of the unaffected branches.
The CLI's generic output-directory copy can already exist on failure; the
test verifies the authored recipe was not changed and no categorized runtime
was written. The old canonical runtime is optional as a fifth argument. With
that exact SHA it also verifies byte-identical unaffected emitted outputs.
Without it, the test verifies both unaffected branches reach the same
missing-artifact check, not that either produced a deployable product.
JUnit separately checks their emitted source text and both admission
entry points. No binaries or authorization records are shipped here.
