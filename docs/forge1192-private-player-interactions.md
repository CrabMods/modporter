# Forge 1.18.2 to 1.19.2: private interaction actor and virtual world dispatch

This is an opt-in, pre-copy source rule, not a claim about a whole mod, local
player, world, controller or graphical client. It uses the normal experimental
route's original-source cohort; it is not a side converter.

## Why the shortcut is wrong

In 40.3.0 the bytecode for PlayerInteractEvent.getWorld() invokes the actor
getter and then Player.m_20193_() virtually. Both official maps name that
method getCommandSenderWorld(). The declaration is on Entity and is public
and non-final. In 43.5.0 the stock event's getLevel() calls the actor getter
but then reads Player.f_19853_ directly. Both programs can compile even when
the latter bypasses a player override. The non-typed pass now reports an
unverified interaction receiver without making the unsafe edits.

The rule `forge-typed-private-player-interaction-world` migrates direct
getPlayer() to getEntity(), and getWorld() to **getEntity().getCommandSenderWorld()**.
Only the getter identifier is replaced, so original parentheses, trivia and
argument/evaluation order survive. Both before and after values remain
Player and Level. The second javac attribution re-resolves the nested
invocation to Entity on the named actor hierarchy and checks the ordered
getter roles of every subscriber. Calling getLevel(), using a field, or
substituting another actor read is not a valid postimage.

## Closed domain

The existing callback must already be private static void with a single
native parameter, a first-statement exact-class mismatch return, and a
single direct reference on MinecraftForge.EVENT_BUS.addListener with an
EventPriority constant, literal true, and the matching native class token.
The seven exact nested types of PlayerInteractEvent are RightClickBlock,
EntityInteract, EntityInteractSpecific, LeftClickBlock, RightClickItem,
LeftClickEmpty and RightClickEmpty. Only stock getClass, getHand, getFace,
getPos and the relevant direct getTarget/getLocalPos/getHitVec payloads
may accompany these reads. A subtype, method reference, deferred read,
alias, pre-existing covariant getEntity, getSide, arbitrary Minecraft member,
other event API, mutable/reassigned receiver, foreign source root or
unverified classpath cannot justify this migration. The existing code
must supply the guard; the rule never inserts a check to drop other events.
An incomplete cohort does not partially rewrite its other callbacks.

## Reproduction

The transition documentation describes the two original three-role TSVs:
Forge universal, legitimate joined SRG, and EventBus in that order. Use
scripts/forge1192_prepare_player_interaction_roles.py with --old-base and
--target-base pointing to those files and --old-named pointing to the
40.3.0 mapped_official_1.18.2 ForgeGradle build. For the target supply
--target-cached-named if the same eleven named classfiles already exist.
Otherwise provide --java (JDK 17), --target-patch (43.5.0 userdev joined
binarypatcher 1.1.1 output on 1.19.2-20220805.130853 joined SRG),
--target-map (SRG to official TSRG2 from reverse mergeMappings chained
with client.reverse().merge(server.reverse()), srgutils 0.6.2), --fart
(ForgeAutoRenamingTool 0.1.22 all). Use a new --output directory. No
download, recompilation of game code, stubs or remapping at Port time.
Every projection is class-only, sorted, fixed timestamp, ZIP_STORED,
and SHA-256 checked on both preparation and use. Eleven files per side:
Entity, LivingEntity and Player with nested classes. The old and target
role SHA-256 values are:

* 3df507e882ab466faa812878fd48d5ee425bd3770ee7e9435ec123b4dd6c6df1
* bbb7e98481b0f8bce39f2abc553e030b6b3a9531fd92fe35879333526d1b4faa

Supply Java system property `modporter.forge1182.playerInteractionWorldEvidence`
as old TSV SHA-256, old TSV absolute physical path, target TSV SHA-256,
target TSV absolute physical path, separated by literal tabs. Use ordinary
analyze, then port --offline, with --experimental --from forge@1.18.2
--to forge@1.19.2 --src PROJECT and --rule-report FILE (and --out NEW for port).
This profile requires four roles per side. The three-role transition-only
profile is not interchangeable. JUnit reads the new TSVs from system
properties modporter.test.playerInteractionOldManifest and
modporter.test.playerInteractionTargetManifest.

## Scope of actual verification

Two independent source units and seven callback shapes exercised ordinary
Analyze and Port, both javac compilers, and target classfile inspection:
seven virtual sender-world calls, not seven field reads. A real Player
subclass override was compiled on both SDKs and JVM method-handle
resolution checked both virtual dispatch slots. A different source cohort
used the official EventBus subclass transformer and event-bus generated
no-argument constructors to post all seven stock types plus an overriding
child. Both buses delivered exactly the guarded callbacks, no subclass
override calls. The generated actors are null; the native smoke run tests
subscription and exact-class custody only. It is not execution of the
non-null player world call or full gameplay acceptance.

