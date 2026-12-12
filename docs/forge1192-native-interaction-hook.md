# Forge 1.18.2 to 1.19.2: stock right-click publisher

This optional rule covers an automatically registered FORGE-bus handler
for the exact event emitted by ForgeHooks.onRightClickBlock. It is not
the private callback rule and does not require or inject an exact-class
guard. It is not a rule for custom event factories, external posting,
mixed event buses or calls into a public library.

Select the ordinary experimental route and set
`modporter.forge1182.stockInteractionHookEvidence` to the same tab-separated
pair of SDK digests and physical manifests documented in
[named resource contracts](forge1192-named-resource-contracts.md).
Selecting the property additionally asserts stock ForgeHooks publisher
scope: no external invocation, injected alternate event subclass, custom
posting or out-of-graph change to the stock publisher. Do not authorize
this profile where those conditions do not hold. The source itself cannot
prove that no external code calls a public method. Existing default
refusals stay in place. Do not combine with playerInteractionWorldEvidence.

## Why the getter matters

On both pinned SDKs the publisher creates a new RightClickBlock and posts
it to MinecraftForge.EVENT_BUS. In the original event, getWorld invokes
getPlayer followed by a virtual call to Player.getCommandSenderWorld.
In the target, getLevel reads Player.level after getEntity. These are
different operations when an actor selects a different command world.
The rule changes only the getWorld identifier to
`getEntity().getCommandSenderWorld`, preserving the parentheses, comments
and event receiver. It neither caches the actor nor substitutes getLevel.

The handler must already compare the clicked block at event.getPos() by
reference with either a stock Blocks field or the direct get() of a
declared static RegistryObject<Block> field. The latter may be mutable.
The field is still read **after** the world lookup. Availability, successful
registration and non-null results are not assumed. The branch must consist
of direct native result setters with literal cancellation or exact
Event.Result constants. The bus, priority, receiveCanceled, operator,
ordered setter values and reached field declaration are checked on both
sides. Source-authored event subtypes, event publication, unclaimed reads,
manual callback callers or method references, side-effecting qualifiers
and extra statements reject the cohort.

When also selecting [native data scheduling](forge1192-native-data-lifecycle.md),
use exactly the same evidence. Both profiles consume one old Java
attribution and one staged target graph before writing. Every affected
unit must bind without target errors. Errors left in other units may not
increase or move to a new original location. Co-selected named resource
and JEI category passes run before these publishers. Failure does not
hand the selected hook back to the default event accessor pass.

## Native witness

Real Forge 40.3.0 and 43.5.0 loaders, the original hook and bus and a
player overriding its command world reproduced 128 changed result/cancel
tuples in 256 interactions for the naive getLevel rewrite. The CLI
postimage preserved all 256 and the number of actor and world reads.
A second pair of 256 interactions changed a volatile RegistryObject
during block reads. Every transition matched, including cancellation and
both hand values. A test-only concrete Level subclass supplied controlled
blocks for these measurements. No SDK classes were replaced. The test JVM
uses modporter.test.namedResourceOldManifest and
modporter.test.namedResourceTargetManifest. This is publisher-specific
evidence, not whole-mod compatibility or a graphical client test.

