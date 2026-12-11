# Reviewed private crafting-grid constructor (Forge 1.20.1 → 1.19.2)

The default-off `PUBLISHER_1201_TO_FORGE_435_PRIVATE_GRID_CONSTRUCTOR`
profile replaces the three-argument native
`new TransientCraftingContainer(this, width, height)` in a private,
final CraftingContainer field with the matching native legacy
`new CraftingContainer(this, width, height)` constructor. The field
type, owner menu, dimensions, and proved uses stay in place. The
profile does not rewrite the four-argument external storage constructor
or public type declarations. Both official native implementations
allocate width-times-height EMPTY slots and perform setItem before the
same virtual menu slotsChanged callback.

Admission is restricted to literal positive dimensions and this menu
receiver. Every source use of each private field must stay within its
declaring menu type and be directly consumed by independently attributed
native common container operations. Aliasing and return, anonymous
constructors, nestmate access, direct concrete-class observation, public
fields, live inventory views, arbitrary callbacks and reflection-based
identity are not supported. The concrete implementation class changes
between versions; this profile is not a binary ABI claim.

The constructor shape occurs in the original AccessoriesMenu and
AccessoriesBackpackMenu. Their open slot/recipe handoffs and the
registry-aware assemble signature remain outside this scope; full author
files are not claimed as migrated. The portable verification constructs
independent menus and does not contain author code or assets.

## Replay

Use the verified original compiler closure from
[owned crafting snapshot](../forge1192-owned-craft-snapshot/OPS.md),
SHA-256 `ab9189cdae65eae48281832ec2ad28435d5bffa7c4aa195fe092ff21344927a2`,
and the matching named target compiler artifact
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Run `verify-private-grid-constructor.py` with Java, ModPorter classpath,
both ordered SHA-256 compiler input manifests, and a fresh output directory.
It drives ordinary Port, Analyze, default and dry-run controls, and
fail-before-copy scope checks. Then use
`verify-emitted-private-grid-constructor.py` for independent strict Java
compilation of the original and emitted menus and inspection of their
exact native constructor descriptors and retained private field.

The unchanged stock native crafting state/callback scope is covered by
the earlier owned crafting snapshot verification. No new Forge FML
process, world, client screen, or external recipe behavior is required
or certified by this profile.
