# Exact Forge attack-damage attribute name from 1.8.9 to 1.12.2

Opt in with a three-line `--route-rule-inputs` file:

1. `forge1122-typed-native-attack-attribute-name-v1`
2. Canonical path to the verified Forge 2318 named ForgeGradle/stable-22 compiler SDK
   (SHA-256 `0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192`).
3. Canonical path to the verified Forge 2859 staged MCP compiler authority
   (SHA-256 `99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1`).

The two compilers must bind the same stock `SharedMonsterAttributes` slot
(`field_111264_e`, `IAttribute`) and exact String name accessor
(`func_111108_a()Ljava/lang/String;`). Only
`SharedMonsterAttributes.attackDamage.getAttributeUnlocalizedName()`
becomes `SharedMonsterAttributes.ATTACK_DAMAGE.getName()`. An explicitly
qualified reference may use the simple imported owner or the fully qualified
owner. The rule does not substitute a String literal or change an authored
modifier expression, operation, slot, consumer, or UUID.

Open method references, statically imported unqualified fields, evaluated
value qualifiers, custom owners and unresolved target symbols do not fall
back to a lexical rename inside this selected profile. An already migrated
valid input does not receive another edit. The checked source-only write
uses the existing one-file atomic cohort. The default pipeline remains
unchanged; no shared runtime is installed.

Focused Java 8 comparisons used independently authored styles of
attribute-modifier map entries and a fully qualified control. Both actual
SDKs preserved the exact key `generic.attackDamage` and modifier arguments.
This scope is not a migration of weapon modifier callback signatures,
gameplay balance, attack cooldown, equipment slots, or arbitrary other
attributes.
