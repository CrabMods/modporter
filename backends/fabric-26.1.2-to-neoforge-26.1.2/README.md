# Fabric 26.1.2 to NeoForge 26.1.2

This experimental route requires the paired unobfuscated SDK lock. Its four
registered passes run on a private copy of the project during application.
Validation sees the rewritten Java, generated helpers and removed datagen
sources together. The backend publishes the changed files only after every
pass runs in order on the same project without errors, refusals, skipped
shapes or fallbacks. The final publishing pass reports the committed changes and accepted matches
only after commit. Refusals keep the rule ID and a project-relative location. A blocked run reports zero applied changes.

Publication checks the copied inventory, physical file identities and
SHA-256 digests before making changes. It moves originals into a private
sibling journal and links prepared files into vacant names. A failed write
or retirement reverses completed operations in reverse order. If another
writer prevents restoration, the journal retains the originals by relative
path under `original/` for manual recovery. The project needs a writable
parent on the same filesystem and support for hard links. Recovery covers
exceptions within the process. A process crash or a concurrent reader can
still observe a partial transaction.

Declared mixin configurations must resolve uniquely under a resource root.
Missing files, invalid JSON and malformed declaration or list shapes block
conversion. Validation reopens each staged configuration and compares it
with the reviewed JSON after `fabric.mod.json` retirement.

## Physical-side restrictions

A Fabric `environment` of `client` or `server` restricts the entire initializer,
including `main` and listener installation. The generated constructor checks
the physical side before either runs. An omitted environment or `*` allows
both sides. Other values block conversion.

Mixin discovery runs separately from the constructor. A configuration
restricted by the mod or by its declaration must already list its mixins
on the matching side. Common entries, opposite-side entries, conflicting
restrictions, plugins, parent configurations and target selectors require
review. A dedicated-server boot of a client-only project checks that it
can be installed safely. It does not exercise its client behavior.

## Intrusive registry entries

For a standalone `Registry.register` statement targeting an intrusive
registry, the value must be constructed directly with `new` inside the
call. A supplier that reads a preconstructed item would still construct it
while the registry is frozen. References and unproven factory calls block
publication. Static initializer and registration helper rules have their
own checks.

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

A reference such as `Impl.HOOK` can name a field inherited from a callback
interface. Indirect qualifiers require review unless the project declares a
distinct field on that qualifier.

## Interactions and biome spawns

The generated interaction adapter accepts the original lambda or method
reference for attack-block, use-block and use-item events. Java evaluates
the receiver once and rejects a null receiver before listener installation.

The biome modifier adds one entry per matching registration in order, using
each registration's supplied mob category, weight and group sizes. Overlapping
selectors and duplicate registrations retain their multiplicity.

## Required dependencies

A direct Maven dependency whose artifact explicitly selects a Fabric variant
such as `widgets-fabric-${minecraft_version}` needs a verified target
dependency before migration. The rule leaves the original coordinate in
place and refuses the project. A loader name in the group or version alone
does not establish the artifact variant.

## Gradle plugin resolution and resource expansion

The shared `GradleDslParser` parses the actual Groovy or Kotlin dialect.
Edits use scoped statements and both rendered scripts are parsed again.
Settings migration removes a standalone Loom `eachPlugin` mapping only
when its plugin ID guard and module selection are recognized. Independent
mappings stay intact. Mixed clauses require review.

Resource cleanup only removes an input when its key and property match an
entry in the same `processResources` block's `fabric.mod.json` expansion.
An unrelated task or map that reads a retired property blocks publication.
Comments, literal keys and independent values remain intact.

For Groovy `expand(...)` with named arguments, each key must be a unique
literal paired with a direct read of the same project property. Removing a
retired entry leaves the surviving arguments in order. A nested map, a
chained call or a computed value that still reads a retired property blocks
conversion.

When a build stores `project.loader_version.toString()` in a local variable,
removing the Fabric property alone leaves a broken build. The ModDevGradle
rule removes the declaration and its trailing `"loader_version"` entry
together. It requires a nonblank source property, one declaration and one
use in the `processResources` expansion for `fabric.mod.json`. The supported
map begins with `"version"` and may also include `"minecraft_version"`.
Both retained entries keep their original expressions.

An extra use, including string interpolation, or an unrecognized expansion
blocks publication. This rule covers plain Groovy `def` declarations only.

## Loom access wideners

The access widener rule also handles a build-only declaration in a dedicated
top-level Loom block, for example

```groovy
loom {
    accessWidenerPath.set(rootDir.toPath().resolve("src/main/resources/fields.aw").toFile())
}
```

The call must be unconditional and contain only the single resolved
assignment. A condition on a preceding line, an extra statement or a
second binding blocks conversion. The path must be a literal under the
main resources directory. When
`fabric.mod.json` also declares the widener, both declarations must select
the same file. Missing files, traversal, computed paths, ambiguous bindings
and an existing target transformer block publication. An undeclared file
alone does not trigger migration.

The existing access widener converter checks the declared members against
the pinned target SDK. It writes `META-INF/accesstransformer.cfg` and wires
it into both ModDevGradle and `neoforge.mods.toml`. No private member access
is inferred from Java source.
