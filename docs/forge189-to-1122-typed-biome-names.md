# Stock biome name collectors: Forge 1.8.9 to 1.12.2

Select `forge1122-typed-incremental-biome-names-v1` on the first line of
the existing [CLIENT compiler manifest](forge189-to-1122-incremental-stock-blocks.md).
Use ordinary experimental Analyze and Port. This opt-in extends the
[coordinate-carrier scope](forge189-to-1122-coordinate-carriers.md). It does
not install a library or modify the earlier selectors. Set
`MODPORTER_FORGE189_BIOME_NAMES_INPUTS` to the same file for the focused
`ForgeTypedBiomeNamesPassTest`.

## What is proved

The selected source operation is a private pair, overloaded on
`BiomeGenBase...` and `BiomeDictionary.Type...`. Each method builds a
fresh typed list, appends the name of each element once, then returns a
`String[]` of matching size. Callers must provide only explicit, public
static final native stock constants. Repetition and argument order survive
unchanged. Both overloads must be used, as direct arguments to source-bound
static consumers that still select the same `String[]` parameters.
The entire known caller chain back to a Forge pre-init handler is checked
on both compilers. Cold initializers, references to the selected methods,
unresolved incoming paths, project writes to native biome names, result
side effects and unverified inputs are not admitted. This is a closed
source-graph check, not a guarantee against unobserved external calls or
other mods modifying the registry.

The source's `biomeName` read becomes the final native `getBiomeName()`;
the tag's inherited enum `name()` becomes `getName()` on the target's final
type. If there are other source uses of the old biome type, the rule uses
fully qualified target types and leaves the original import for the other
uses. Both compilers bind each projected operation, invocation and consumer.
Only pre-existing overload ambiguities located on verified invocation names
may be removed by this projection. Errors in the staged collectors or their
consumer expressions are not allowed. A separate unrelated target error
can remain; an accepted projection alone is not a successful port.

## Native limits

The 2318/stable_22 and 2859 stock registries have 61 comparable ID/name
pairs. The projection table admits the 39 one-to-one field correspondences
and 29 common stock tag names. The two ambiguous ID-zero aliases are not
treated as unique fields. The native differential checked 70 ordered rows
(including repetitions) and 19 configuration property rows; the concatenated
Linux streams had SHA-256
`9f785dcc9f11f24297e309bb95b72eb78d4bbaf8e3bad403800990618462e468`.

**Names are not membership.** 33 of the 61 stock biome tag sets differ.
For example, the target includes WATER for Ocean while the source does not.
An old enum `valueOf("forest")` fails, while the target's `getType("forest")`
normalizes the input; some unknown inputs also create a new type. Dynamic
lookups, custom tags, tag membership, world generation and registry mutation
are outside this proof. Do not infer a whole-mod build, world or client
acceptance from the name differential.
