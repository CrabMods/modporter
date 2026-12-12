# Forge script method: moving a direct compound projection

Use the ordinary experimental 1.18.2 to 1.19.2 route. Add
`modporter.forge1182.stockScriptDataEvidence` equal to the four
tab-separated digest/path fields supplied for `namedResourceEvidence`
or `namedJeiCategoryEvidence`. The original `originalNamedEvidence`
manifest is required. All three compilation roles must contain the
admitted CraftTweaker dependencies. No profile is enabled by default.

This moves only the resolved import of an exported, fluent method whose
single IData argument supplies a private CompoundTag field. IData changed
Java packages, but its Zen name and abstract getInternal():Tag descriptor
agree on these releases. The projection must stay a direct cast and
assignment, followed by return this. The supplier is not copied, decoded,
normalized or replaced with an empty compound.

This is an explicit closed, stock script-consumer profile. Do not use it
with out-of-tree Java clients, plugin subclasses, custom data objects or
nullable arguments. The Java descriptor changes. Non-null stock script
inputs can yield a borrowed CompoundTag, or throw on incompatible tags;
the profile does not change that cast or silently skip its failure.
The two historical compilers must independently resolve exactly the same
source, declaration and edits. The target must resolve the same script
type, method, alias and cast. New diagnostics, target errors on the
protected declarations and competing source references reject the
entire proposal. Unrelated unchanged diagnostics in the staged program
are not a successful target build. The member proof does not establish
script reloads, server lifecycle or discovery by itself.
