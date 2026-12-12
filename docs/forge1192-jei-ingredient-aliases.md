# Forge 1.18.2 → 1.19.2 • preserving JEI ingredient types

`forge-typed-jei-ingredient-base-token` is an opt-in Analyze/Port rule. It
shares one source snapshot and one atomic write with the category identity
rule documented in [JEI category identity](forge1192-jei-recipe-identity.md).

## Why the cast matters

On JEI 9.7.0.195, `VanillaTypes.ITEM` is the same object as
`VanillaTypes.ITEM_STACK`; `ForgeTypes.FLUID` is the same object as
`ForgeTypes.FLUID_STACK`. The retired fields have the static type
`IIngredientType<T>`. The surviving fields expose the more precise
`IIngredientTypeWithSubtypes<Base,T>`. Renaming the field alone can silently
change `var` inference, overload selection and behavior even when javac
accepts the result without warnings.

For an exact, externally owned class qualifier the new expression retains
the original field's base interface type. For example:

```java
var token = ((mezz.jei.api.ingredients.IIngredientType<net.minecraft.world.item.ItemStack>) VanillaTypes.ITEM_STACK);
```

The same principle applies to `ForgeTypes.FLUID_STACK` with
`net.minecraftforge.fluids.FluidStack`. No reflection, runtime shim, object
creation, receiver evaluation, or user-defined getter is required.

Both complete Java graphs must attribute. The rule checks the exact old
field and generic payload types, then the new field, its subtype arguments
and the inserted cast at each calculated source position. Variable types
and callable bindings are compared across the graphs. Wildcard capture
numbers are local to a javac invocation; the comparison records bounds and
recursion rather than comparing or stripping those display numbers.
An existing closed-category identity bridge may share the file. Offsets
are computed after merging nonoverlapping edits; reports count each
accepted site but the transaction writes each file only once.

Unqualified static imports, evaluated qualifiers, cross-holder aliases,
escaped field names, unproved or mixed source graphs, unsupported category
layouts and conflicting JEI profiles are outside this proof. Foreign
classes that merely share the field names are not candidates.

## Run

Use the inputs in the identity guide with
`scripts/forge1192_prepare_player_interaction_roles.py --profile jei-ingredients`
and add `--target-jei-forge-api` for the publisher artifact
`mezz.jei:jei-1.19.2-forge-api:11.81.0.1103`. This produces seven ordered
compiler operands on the old side and eight on the target; the combined
Forge release is a runtime check, not a replacement for a compiler role.

Pass one JVM property, `modporter.forge1182.jeiIngredientEvidence`, on the
experimental Forge route. Its four tab-separated values are the SHA-256
and absolute physical path of the old manifest, followed by the SHA-256
and absolute physical path of the target manifest. Do not also specify
the identity, recipe-setup or transfer profiles. Without the property
the new rule is not installed. Focused tests use
`modporter.test.jeiIngredientsOldManifest` and
`modporter.test.jeiIngredientsTargetManifest`.

## Scope of evidence

A caller compiled against the old classes gave the same 40 ordered rows
on JEI 9.7, the 11.81 split APIs and the 11.81 Forge release. A simple
rename changed dispatch on all 40 rows. An independent record-based
consumer using the rebuilt backend matched on eight more inputs. This is
an API and JVM observation, not plugin discovery, slot rendering, a full
author build, a live game or strict acceptance.

