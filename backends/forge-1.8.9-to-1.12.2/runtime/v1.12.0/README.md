# Forge 1.12.2 shared runtime 1.12.0: live living-drops list

Build the exact artifact (`7ced486a1ce02adedda1bbe630b14497b0c79b87c2dd2b97c777f3ec991bd681`)
with verified Forge 2859 named server SDK, named-to-SRG mapping,
ASM 5.2 and Temurin 8u514-b01:

```sh
python3 build.py --java-home "$JDK8" --sdk "$FORGE2859_NAMED" \
  --mappings "$VERIFIED_TSRG" --asm "$ASM52" --output "$NEW_JAR"
```

Select `forge1122-typed-shared-legacy-living-drops-v1` explicitly with
`--route-rule-inputs` and the approved exact 1.12.0 `--port-catalog`
entry. The old compiler must identify the exact native public final
`LivingDropsEvent.drops` with type `List<EntityItem>`. The staged
compiler verifies the generated call's exact native receiver and
generic return type. The default path is not changed by this selector.

The runtime reads the exact declared target private final field. It
preserves the original mutable list object, iteration and mutation order,
generic type and null behavior; it does not invoke the newly virtual
`getDrops` method, copy the list, replace entries, or change dispatch.
Other damage/source fields, loot decisions, and stack behavior are outside
this rule.

To install separately migrated Clone or Attack consumers alongside a
Drops consumer, choose `forge1122-typed-shared-legacy-player-clone-on-v112-v1`
or `forge1122-typed-shared-legacy-living-attack-on-v112-v1` respectively.
Use the common exact 1.12.0 catalog entry with the mixed capability
receipts. Each generated product requires the exact version and its
own pre-initialization capability. No existing selector is automatically
upgraded; the 19 previous non-version class entries are byte-identical.

In one genuine Forge 2859 world, three generated consumers exercised
Forge's living-drops hook, a separately authored drops-event subtype,
both native player-copy contexts, and Forge's native attack hook. The
live list kept identity and order with two genuine appended drops.
The authored subtype's getters were never called. All capabilities
resolved consistently through all three consumers from one shared
1.12.0 artifact. A separate real install with historical 1.11.0 Attack
and Clone plus 1.12.0 Drops was refused before readiness. This is
scoped native/packaging proof, not whole-mod or Linux Strict acceptance.
