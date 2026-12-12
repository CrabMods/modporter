# Deferred blocks, water attachments and pickaxe mining

Use the opt-in `forge-native-java-attached-blocks-and-tools-v1` profile on
the ordinary experimental Forge 1.16.5 to 1.18.2 route, with JDK 17.
Default migrations are unchanged. Supply an external UTF-8 marker via
`--route-rule-inputs`. Use the 23-line [registrar format](DEFERRED_SOUND_EVENTS.md#inputs)
with this profile on the first line. The original namespace must not be
`minecraft` or `forge`. Verify the provenance of the original mod class;
its digest pins the input, not its authorship.

## Input scope

Supply two complete source files under `src/main/java`:

* One [directional water attachment](WATERLOGGED_ATTACHMENT.md). Its
  constructor, geometry, fluid behavior, state and placement logic are
  checked by the existing attachment rule.
* A public top-level registrar with one public static final deferred
  register for `ForgeRegistries.BLOCKS`. Use the original mod's constant
  namespace, public static final typed handles and a single public static
  no-argument method attaching the register to the mod event bus.

Supply at least one of each of these lazy suppliers in the same registrar:

* A constructor reference to the supplied attachment's public no-argument
  constructor, with a handle of that exact type.
* A zero-argument expression lambda creating a fresh stock block with
  `new Block(Properties.copy(Blocks.IRON_BLOCK))`, with a stock block handle.

Keys must be distinct literal resource paths of at most 128 characters.
Only direct receiver and supplier forms are supported. The legacy client
and server compiler bindings must agree. The emitted graph must bind on
the target with identical ordered roles and the same set of tag keys.
Mixed generations, other donors, side effects, extra units, arbitrary
resources and unrelated descriptors are not translated by this profile.

## Why a tag is required

Moving type names alone loses the metal copies' pickaxe behavior. A copy
of the old iron properties did not copy the registered iron block's tool
tier. The target needs the copies in the pickaxe mining tag, but blindly
copying the donor's stone requirement would exclude wooden and golden
pickaxes. Water attachments must not be included in the tag.

The rule emits only `src/main/resources/data/minecraft/tags/blocks/mineable/pickaxe.json`:
a non-replacing append with sorted namespaced keys. It preserves supplier
order, handles and bus wiring and retains the existing attachment pickup
repair. It adds neither a runtime dependency nor reflective access.

## Publication and limits

Use a filesystem with physical file identities, hard links and atomic
replacements. Publication requires an absent tag on the old side, even
when an existing file has identical bytes. A target-only replay requires
the exact derived file and is a structural check, not a claim of history.
A late producer edit rolls back owned Java and resource writes. If another
writer edits or replaces the tag, preserve its work and report the failure.
Inspect any reported retained backup before resuming.

Rebuild all external callers and check their registration order. Validate
other packs and custom tiers in the deployment. The tool contract concerns
stock tool correctness and destroy speed, not actual loot-table outcomes,
item registration, world generation, persistence or whole-mod acceptance.
