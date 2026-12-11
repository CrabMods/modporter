# Forge 1.12.2 shared runtime 1.11.0: LivingAttackEvent slots

Build the exact artifact (`518ca9c15854ede92388f4b8c1e428e6286465feb6476abcf3d51cdf492fe840`) with Temurin 8u514-b01, verified Forge 2859 named server SDK, named-to-SRG mapping and ASM 5.2:

```sh
python3 build.py --java-home "$JDK8" --sdk "$FORGE2859_NAMED" \
  --mappings "$VERIFIED_TSRG" --asm "$ASM52" --output "$NEW_JAR"
```

The explicit `forge1122-typed-shared-legacy-living-attack-v1` selector
uses the existing `--route-rule-inputs` compiler authority format and the
approved exact 1.11.0 `--port-catalog` entry. Sources must bind to the
stock old event with explicit exact receivers; target attribution checks
the exact generated calls in the closed cohort. An authored field with
the same spelling is not assumed to be the native slot. The output
declares the exact-version Forge mod dependency and checks the specific
ABI in pre-initialization.

A legacy public final `source` or `ammount` read did not dispatch a
method on the event: the corresponding target private final fields are
read directly by the bridge. Neither the subtype's getters nor any
additional listener is invoked by the bridge. The amount is read as a
primitive float; signed zero and NaN payload are not normalized. This
does not port other damage events or any virtual `DamageSource` method.
It does not change the existing unselected path.

On the real Forge 2859 server the stock attack hook and a posted authored
subtype both preserved cancellation, source identity, raw float bits
and read order in two generated independent listeners. Both resolved
one native class and anchor and rejected a wrong token. A separate true
1.10.0 installation failed before readiness. The 18 preexisting
non-version class entries are byte-identical; no historical profile is
automatically switched to the new artifact. This is a scoped native
test, not a full combat, mod, or strict acceptance claim.

## Co-installing clone and living-attack consumers

If a separately migrated clone consumer will be installed with a
living-attack consumer, select
`forge1122-typed-shared-legacy-player-clone-on-v111-v1` for that clone
consumer. Use the same exact 1.11.0 artifact and a catalog receipt
including the mixed-load and conflicting-version evidence. Its generated
loader requirement is exact 1.11.0 and its pre-initialization check still
asserts the clone capability, not the attack capability. The original
clone selector continues to require 1.10.0 exactly. Neither the runtime
JAR nor the existing attack selector changes.

In one Forge 2859 world, two separately generated consumers saw both
genuine `EntityPlayerMP.copyFrom` clone contexts and the native
`ForgeHooks.onLivingAttack` event. Each capability had the same class
and anchor when resolved through either host, and both capabilities
came from one loaded 1.11.0 artifact. The historical 1.10.0 clone
consumer installed alongside the 1.11.0 attack consumer fails before
readiness; it is not automatically upgraded or partially loaded.
