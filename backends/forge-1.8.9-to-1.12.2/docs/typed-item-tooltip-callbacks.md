# Typed client item tooltip callbacks

Opt-in profile: `forge1122-typed-item-tooltip-callbacks-v1`. This is a
source migration for closed client callback graphs, not a runtime mod.
Default passes do not select it. No runtime candidate, asset rewrite,
player emulation, reflection or loader patch is required.

## Inputs

Use the ordinary experimental 1.8.9 to 1.12.2 Analyze and Port commands
with `--route-rule-inputs`, `--report` and `--rule-report`. The input
is an external UTF-8 manifest, one line per role, in this order:

1. `forge1122-typed-item-tooltip-callbacks-v1`
2. named Forge 2318 client compiler JAR (stable 22)
3. named Forge 2859 client compiler JAR (snapshot 20171003)
4. `forge189-1122-linux-client-compile-support-v1`
5. old log4j-api 2.0-beta9
6. old netty-all 4.0.23.Final
7. old lwjgl 2.9.4-nightly-20150209
8. target log4j-api 2.8.1
9. target netty-all 4.1.9.Final
10. target lwjgl 2.9.4-nightly-20150209
11. old Guava 17.0
12. target Guava 21.0

Use canonical absolute file paths for the ten JAR roles. The backend
checks each against its pinned digest. Keep them outside the project.
The named SDKs are compiler inputs only. A full JDK is required. Supply
all Java units under `src/main/java`; alternate or incomplete source
topologies are not covered. The physical inventory is bounded to 256
Java units and 4 MiB of Java text. The pass does not infer a Gradle
closure or discover downstream implementations.

## Dispatch contract

An old annotated public override binds to
`Item.addInformation(ItemStack, EntityPlayer, List, boolean)`. The rule
preserves that Java overload and introduces a separate
`@SideOnly(Side.CLIENT)` override taking `World` and `ITooltipFlag` instead
of the player and boolean. A source subclass forwards to the corresponding
source parent only through the same exact four unmodified arguments.
Retain the old raw or parameterized list, ordering, branch behavior,
receiver identity, repeated calls and list mutations. Never call the new
stock ItemBlock parent merely to satisfy the signature: its added
delegation to the block can append a line missing from the old result.

The declaring hierarchy must consist of ordinary top-level, non-generic
source classes without implemented interfaces, ending at the actual
binary Item or ItemBlock. Bind all declarations and calls with javac
against both compiler graphs. Compare each edited body, its parameter
names and selected members with **both** staged slots, plus surrounding
call and constructor selections. An unrelated method with the same
spelling, a player read, a flag test, a changed super argument, a reference
to the callback, an unverified direct invocation or an incomplete graph
must not be accepted. An inline `ItemStack` read is restricted to the
callback stack's native `getItem()` and `getItemDamage()`. An implicit
inherited `ItemBlock.block` read remains protected-access legal only on
the subclass receiver. Unverified binary calls and fields, anonymous or
local classes, new object expressions and lambdas in the body are held.

Narrow support roles include string-only formatting, an explicit
`StatCollector` import with plain or formatted lookup through the common
translation facade, and an abstract interface parameter relocation from
`BlockPos` to `math.BlockPos` in an `(IBlockAccess, BlockPos)` method
returning a source enum. Formatted lookup either forwards the existing
`Object...` parameter or boxes one unqualified final instance int of
the method's own source owner. Do not unwrap arrays, introduce default
values or replace common translation with the client-only lookup.

Prepare all edits in memory, recheck the complete source inventory and
compiler pins, then publish each file with a guarded atomic replacement.
If a later replacement or validation fails, reverse earlier writes only
where the process still owns the exact replacement. A concurrent file
change is an error, not permission to overwrite it. This is not a
crash-atomic multi-file transaction. Re-entry requires paired, attributed
target callbacks; it is not a repair mode for edited target bodies.

## Deployment boundaries

* Use **nonempty** stacks with corresponding registered items, metadata
  and resources. A zero-count stack can expose the old item but return
  AIR in the target; a subsequent author cast can fail. A retained
  overload is not a universal bridge for arbitrary external callers.
* Rebuild every caller or implementor of relocated interface descriptors.
  Include every deployed override and inspect any external consumers,
  transformers or generated classes. Validate source-owned callees and
  independently check the installed language packs and fallback behavior.
* The new method never reads the tooltip flag directly; the client engine
  itself can read it. Check both direct author effects and the actual
  `ItemStack.getTooltip` list, not only source or compiled signatures.
* Reobfuscate the new override against the actual target descriptor;
  do not rename the retained legacy overload merely by name. Verify
  dedicated-side removal of both client methods using the real loader.
  This does not certify rendering, a launcher GUI or a complete mod.

Set `MODPORTER_FORGE189_ITEM_TOOLTIP_INPUTS` to the external manifest
when running `ForgeTypedItemTooltipPassTest`. Missing compiler inputs
cause assumption-skipped tests and do not constitute a pass.
