# Fabric 26.1.2 to NeoForge 26.1.2

This experimental route requires the paired unobfuscated SDK lock. Its four
registered passes run on a private copy of the project during application.
Validation sees the rewritten Java, generated helpers and removed datagen
sources together. The backend publishes the changed files only after every
pass runs in order on the same project without errors, refusals, skipped
shapes or fallbacks. A refused conversion can still report proposed edits.
The CLI's initial output copy remains unchanged. This guard covers rule
refusals. It cannot roll back an I/O failure during publication.

## Project-defined events

The rule `fabric2612-neo2612.api.array-backed-event` handles a callback
interface that declares its own `Event<Callback>` using
`EventFactory.createArrayBacked(Callback.class, listeners -> ...)`. The
factory must return a lambda directly. The generated helper calls that
factory with an empty typed array and again after each registration. Each
invoker retains its own listener snapshot. The original callback code
controls ordering, return values and early cancellation.

Only direct default-phase registration and invoker access are supported.
Phase ordering, phased registration, escaping event references, mismatched
class literals and the three-argument factory overload require review.
Existing project files that conflict with the generated helper block the
conversion. There is no automatic reverse mapping.

## Required dependencies

A direct Maven dependency whose artifact explicitly selects a Fabric variant
such as `widgets-fabric-${minecraft_version}` needs a verified target
dependency before migration. The rule leaves the original coordinate in
place and refuses the project. A loader name in the group or version alone
does not establish the artifact variant.
