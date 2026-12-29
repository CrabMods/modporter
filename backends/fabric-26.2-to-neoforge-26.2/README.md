# Fabric 26.2 to NeoForge 26.2

**Experimental, PROTOCOL_V1** (component API 1). Both endpoints use
unobfuscated Java 25 sources. The backend itself runs on the engine's Java 17
toolchain and shades JavaParser 3.28.2 for the Java 25 grammar. The root
settings script includes the module from `component.json`. The component
resource generator writes `META-INF/services/com.modporter.rules.RulePackProvider`
from the same manifest.

The source profile selects Fabric Loader 0.20.1, Loom 1.20.2 and Gradle 9.9.4.
The smoke fixture uses Fabric API 0.161.2+26.2. The target profile selects
NeoForge 26.2.0.95, ModDevGradle 2.0.151 and Gradle 9.2.1. Supply
`--experimental`; the component ZIP prepares the paired unobfuscated 26.2 SDKs
automatically via `validation/prepare_sdk.py` (a custom `--sdk-lock` is
optional). The component smoke runner drives the extracted component ZIP
launcher directly and checks a conversion and a built archive.
Native server, client and gameplay acceptance remain separate.

See the [reviewed contracts](../../docs/rules/contracts/fabric-26.2-to-neoforge-26.2.md)
for the supported shapes and rejection boundaries.

## Publication boundary

This experimental route requires the paired unobfuscated SDK lock. Its four
registered passes run on a private copy of the project during preview and application.
Validation sees the rewritten Java, generated helpers and removed datagen
sources together. Only application can publish the changed files, after every
pass runs in order on the same project without errors, refusals, skipped
shapes or fallbacks. The planning passes register their rules and report
diagnostics immediately. The final pass emits the batch of edits and accepted
matches under the original rule IDs only after successful validation and,
in apply mode, publication. A veto discards the batch. Reports use portable
relative paths and omit source excerpts.

The API pass checks each generated bridge qualifier in the scope where it
will appear. A shadowed package root, an unresolved wildcard import or
unverified inherited members can block the rewrite. Before deleting datagen
sources it checks all files in the detected resource roots and service
descriptors, regardless of extension. A possible runtime reference, invalid
UTF-8 or a NUL byte blocks deletion of the entire set.

The build pass checks surviving Groovy quoted selectors and command calls
before removing Fabric properties. Dependency refusals identify the rule
and project-relative file without printing the supplied dependency name
or constraint.

Publication prepares checked sibling files and recovery copies before
installation. It requires atomic replacement and same-directory hard links.
On an I/O failure the journal restores prior operations in reverse order
and removes newly created directories. A concurrent edit that prevents
restoration leaves a diagnostic and the corresponding recovery material.
Cleanup warnings after a commit are separate. This journal covers failures
within the running process. It does not provide crash recovery.

**Pending P1-4**. Windows JDKs can return a null `fileKey()`. A digest alone
cannot distinguish an identical replacement during rollback. After Linux
JVM validation passes, adopt the shared `PhysicalFileIdentity` implementation
for rollback and temporary-file cleanup before Windows acceptance.

The smoke gate checks all four ledger stages, fixture activity, the producer
and SDK lock digests, and one inspected production archive. Run its offline
controls with `python -B -m unittest discover -s backends/fabric-26.2-to-neoforge-26.2/validation`.

## Project-defined events

The rule `fabric262-neo262.api.array-backed-event` handles a callback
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

## SDK classpath and required dependencies

The exporter keeps Gradle resolution order and collapses byte-identical
direct JARs. Embedded JiJ libraries are deduplicated against an explicit
direct Gradle classpath JAR only when every non-manifest entry and every
manifest header matches (allowing only Fabric Loom's unordered
`Fabric-Loom-Client-Only-Entries` token list). The v1 lock stores the
primary JAR separately, so its relative path includes a zero-based
`gradle-index-N` directory. Custom locks without this directory place the
primary JAR first. Regenerate older recipe locks to recover Gradle order.
Embedded libraries follow direct entries. Unreadable archives and
conflicting class owners block conversion on either side.

The SDK pins Fabric Loader 0.20.1 and Fabric API 0.161.2+26.2. Direct Gradle
coordinates must be canonical stable 3-part `0.x.y` releases strictly above
`0.0.0` and bounded by those pins (`<= 0.20.1` for Fabric Loader with no
suffix/prerelease; `<= 0.161.2+26.2` with mandatory exact `+26.2` suffix for
Fabric API), and `minecraft` must be exact `26.2`. Newer versions,
prereleases, leading zeros, wildcards, ranges, or mismatched Minecraft
suffixes are rejected. Fabric metadata (`fabric.mod.json` `depends`) is still
verified strictly against the pinned `0.20.1` and `0.161.2+26.2` SDK versions
using space-separated SemVer comparisons (bare versions mean equality; build
metadata does not change SemVer precedence). Unsupported or unresolved
declarations block publication.

A direct Maven dependency whose artifact explicitly selects a Fabric variant
such as `widgets-fabric-${minecraft_version}` needs a verified target
dependency before migration. The rule leaves the original coordinate in
place and refuses the project. A loader name in the group or version alone
does not establish the artifact variant.

## Gradle plugin resolution and resource expansion

Settings migration removes a standalone Loom `eachPlugin` mapping only
when its plugin ID guard and module selection are recognized. Independent
mappings stay intact. Mixed clauses require review.

Resource cleanup only removes an input when its key and property match an
entry in the same `processResources` block's `fabric.mod.json` expansion.
An unrelated task or map that reads a retired property blocks publication.
Comments, literal keys and independent values remain intact.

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

The path must be a literal under the main resources directory. When
`fabric.mod.json` also declares the widener, both declarations must select
the same file. Missing files, traversal, computed paths, ambiguous bindings
and an existing target transformer block publication. An undeclared file
alone does not trigger migration.

The existing access widener converter checks the declared members against
the pinned source and target SDKs. It writes `META-INF/accesstransformer.cfg` and wires
it into both ModDevGradle and `neoforge.mods.toml`. No private member access
is inferred from Java source.
