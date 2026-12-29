# NeoForge 26.2 to Fabric 26.2

This experimental edge takes a single Java 25 project from `neoforge@26.2` to
`fabric@26.2`. Both SDKs use unobfuscated Minecraft names. The
[component](../../../backends/neoforge-26.2-to-fabric-26.2/component.json)
uses component API 1 (PROTOCOL_V1). The root settings include its module by
discovery. The component resource task generates exactly one
`META-INF/services/com.modporter.rules.RulePackProvider` registration.

The [pipeline](../pipelines/neoforge-26.2-to-fabric-26.2.json) lists hand-written
rules. These relationships change object lifetimes, signatures and callback
registration. None is a reversible type substitution. There is no reviewed
inverse for `fabric@26.2` to `neoforge@26.2`. The 26.1.2 sibling informed this
review, but its runtime evidence does not transfer.

## Reviewed input and refusal boundaries

| Input | Supported transformation | Blocking examples |
| --- | --- | --- |
| Single Gradle module | Recognize the entire Groovy or Kotlin script and matching settings. Replace explicit Java and ModDevGradle 2.0.151 configuration with Loom 1.17.21, Java 25 and the Gradle 9.5.0 distribution checksum. Retain proven group, version, project name and Java plugin kind. | Mixed DSLs, catalog aliases, repeated blocks, dynamic code, custom plugins, unknown tasks, repository policy, dependencies, multiple source sets and access transformers |
| Properties | Require Minecraft 26.2 and NeoForge 26.2.0.95. Retire source version properties and pin Fabric Loader 0.19.5 and Fabric API 0.161.0+26.2. | Conflicting or escaped keys, unknown coordinates, computed values or an unrecognized wrapper |
| Descriptor | One `src/main/resources/META-INF/neoforge.mods.toml` with single-line string values. Resolve known property placeholders. Carry identity, license and supported descriptive fields into Fabric schema 1. Accept only exact reviewed Minecraft and NeoForge dependency ranges. | Unresolved identity, duplicate fields, third-party or optional dependencies, ordering, side restrictions, Mixins, coremods, transformers, extra service metadata or an existing output |
| `@Mod` | One common class and at most one client class. A generated initializer constructs the matching public class once. An injected bus can be consumed only by the item rule below. | Multiple constructors, mixed roles, ambiguous mod ID, unsupported injection or a caller of a changed constructor |
| `@EventBusSubscriber` | Register public static methods by class reference in a separate initializer. Leave constructors untouched and never instantiate a subscriber. Keep `Dist.CLIENT` registrations out of common initializers. | Instance handlers, priorities, unknown event parameters, ambiguous side or listener aliases |
| Server operations | Bind starting, started, stopping, stopped and pre/post server ticks to Fabric lifecycle events. Accept a direct constructor registration of a unique private `this::handler` on `NeoForge.EVENT_BUS`. Replace proven `getServer()` reads with the callback argument. | Changed event consumption, cancellation, indirect listener registration, callback overloads and unrelated callers of the old signature |
| Client and command operations | Bind pre/post client ticks to start/end client ticks. Bind command registration to the dispatcher, build context and command selection in that order. | Client event on a common subscriber, event escape, generated parameter collision or unrecognized getter |
| Items | A private `DeferredRegister.Items` with private simple item holders, one namespace and one direct bus registration as the first constructor statement. Create each key once and register at that statement in field order. Rewrite only direct holder reads in methods. | Public handles, custom factories, duplicate IDs, escaped bus, multiple registrations, qualified access or early reads |
| Java ownership | Require exact imports, unambiguous declarations and a verified SDK pair. Reparse edited units and check for residual loader references. Check reflective lookups even through repeated parentheses. | Wildcard or static NeoForge imports, shadowed bindings, unproven reflective names, missing SDK classes or members, conflicting generated files or leftover loader APIs |

Event getter rewrites require the exact public instance descriptor on the source
event or a proven superclass. The callback parameter classes must exist in the
target SDK. NeoGradle, existing Loom ownership, Mixin configuration, generator
source sets and unclaimed Gradle scripts are refused before publication.

## Transaction and verification

The Gradle, metadata, Java, event and registry planners share one invocation-local
plan. Analysis reads the tree without publishing any output. A refusal invalidates
all proposed writes and removals and reports zero accepted edits. Apply rechecks
input bytes and output availability before publishing files. It retires the TOML
last. Replacement uses same-directory atomic moves and an in-memory rollback
journal for I/O exceptions. A process crash during publication can interrupt a
multi-file update.

The Java tests use controlled symbol responses. The component smoke runner
exports the source and target compile classpaths into a route-bound SDK lock,
compiles the source fixture, exercises the packaged CLI and checks the built
Fabric JAR and entrypoints. The Fabric API pin comes from the repository's
[26.2 version inventory](../../research/version-targets-current.json).
Catalog checks do not establish JVM compilation, startup, callback timing,
registry behavior, client/server separation or world acceptance. These still
require their own build and runtime evidence.
