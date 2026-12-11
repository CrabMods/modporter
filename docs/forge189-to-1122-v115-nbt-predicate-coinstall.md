# Forge 1.12.2: legacy NBT predicates on shared v1.15

The explicit `forge1122-typed-shared-legacy-nbt-on-v115-v1` profile is
separate from the historical v1.5, v1.6 and v1.8 profiles. It selects the
same existing exact v1.15 runtime binary as the stack and enchantment
profiles, plus its independently verified three-host receipt. The
versioned NBT predicate contract is unchanged. Native preInit checks
this capability and requires the exact v1.15 Forge dependency.

The source change is limited to the existing typed NBT predicate
binding, preserving argument evaluation and surrounding short-circuit
logic. It neither migrates network item-stack serialization nor changes
item, inventory or NBT payload representations. Default routes and older
profiles remain unchanged. Applying this profile will not build or load
each project's other code.

The mixed fixture uses independent normal-port-generated NBT,
enchantment and item/tag hosts on stock Forge 2859. The initial checks
cover an authored-style NBT subset, a null short circuit and unordered
list matching including duplicate reuse. All three use one physical
runtime and the same loader; loading the wrong version stops before
ready. These are component/cohabitation checks, not whole-mod acceptance.
