# Forge 1.20.1 to Fabric 1.20.1

**EXPERIMENTAL • PROTOCOL_V1**

The [component](../../../backends/forge-1.20.1-to-fabric-1201/component.json)
declares API 1 and pack revision 1. The root settings include its module from
that manifest. The backend convention generates
`META-INF/services/com.modporter.rules.RulePackProvider` from the same provider
map. The [pipeline](../pipelines/forge-1.20.1-to-fabric-1.20.1.json) records
direction-specific decisions. This transformation has no table inverse.

## Paired Java namespaces

The ZIP recipe in `scripts/prepare_crossloader1201.py` exports isolated named
compile classpaths from Loom and ForgeGradle. It joins the Mojang client
ProGuard names to pinned Intermediary and Yarn v2 records by declaring class,
member kind, name and JVM descriptor. Only the explicit intersection is
eligible. An input referencing a missing row blocks the entire plan.

A manual `modporter.sdk-pair.v1` lock must list the same SHA-256 checked
`names.jar` on both classpaths. Its only entries under
`META-INF/modporter/1.20.1/` are `pair` (Yarn build, Yarn SDK SHA-256, Mojang
SDK SHA-256, one LF-terminated line each) and `names.tiny` (Tiny 2.0 with
`yarn` and `mojang` columns, class and member rows, descriptors in Yarn).
A reversed pair, duplicate source or destination, missing owner or mismatched
member descriptor is a refusal. The engine verifies the route and JAR hashes.

`shared/names1201` uses the Java 17 compiler tree API with annotation processing
disabled. Class imports, types, fields, calls, method references and overrides
are resolved before edits. The target source graph must also attribute. Explicit
static member imports need a single directly declared owner. Wildcards and
overloaded static imports are refused. An explicit Loom
official-mappings build needs no namespace change.

One root `<name>.mixins.json` may declare a required common JAVA_17 configuration
with a package and explicit classes. Its source set must exactly match the
attributed Mixin owners. Registration is carried between the Fabric descriptor
and a final Groovy `jar { manifest { attributes('MixinConfigs': 'demo.mixins.json') } }`
declaration. The shared pass supports one class literal or binary target,
descriptor-qualified Inject and Redirect methods, HEAD, RETURN, TAIL and
owner-qualified INVOKE or FIELD injection points. Bare selectors, plugins,
existing refmaps, explicit remap policies and unreviewed annotations block
conversion. Production refmap generation, reobfuscation and injection behavior
require independent Linux verification.

Run `:shared-names1201:test` and the backend tests on Linux before accepting
a candidate. The Java fixtures use synthetic SDKs and establish no game behavior.

## Admission and output

Use a single Java 17 module with Mojang-mapped Forge 47.4.0, an explicit
`--experimental` request and a route-bound `modporter.sdk-pair.v1` lock.
Supply the Forge and Fabric development jars and their respective compile
classpaths, including Loader and named Fabric API modules. The target uses
Yarn 1.20.1+build.10, Loader 0.16.10, Fabric API 0.92.6+1.20.1, Loom 1.8.13
and the pinned Gradle 8.10.2 distribution. A full JDK is required for source
and target attribution. Both compiler tasks disable annotation processing
and stop before class generation.

The [test project](../../../backends/forge-1.20.1-to-fabric-1201/src/test/resources/forge1201)
shows the accepted input grammar. This initial subset deliberately excludes
general Forge MDKs, arbitrary Groovy and complete mapping translation.

| Surface | Required evidence | Refusal examples |
| --- | --- | --- |
| Build | Shared GradleDslParser checks Groovy scopes, complete statements and token values on input and rendered output. ForgeGradle 6, official mappings, matching dependency, group, version, properties and 8.8 wrapper | Kotlin DSL, extra task, plugin or dependency, duplicate keys, includes, access transformers, MixinGradle |
| Metadata | One literal javafml 47 descriptor, matching ID and version, license and only supported loader or Minecraft constraints | Template values, unknown fields, integrations, ordering, side restrictions, unregistered mixin configs, coremods, extra loader descriptors |
| Entrypoints | One public concrete `@Mod` and explicitly bound top-level subscriber classes. The mod initializes before common subscribers. Only `Dist.CLIENT` subscribers become client initializers. | Conflicting IDs, methods with priority or cancellation options, ambiguous buses, client types in common code |
| Registry | One owned vanilla item or block register, literal unique paths, direct vanilla factories and one matching mod-bus binding | Wrong owner, conditional or repeated binding, computed key, custom factory or registry. Lazy reads retain `.get()` through a supplier backed by the registered value. |
| Common events | Server started, stopping or stopped, phase-guarded server ticks, observational right-click item or block handlers and command registration | Phase ambiguity, event escape, event mutation, early interaction return, repeated handlers for one callback |
| Client events | Direct key and entity renderer registrations on the mod bus, or guarded client ticks, post-HUD and three-argument tooltip callbacks on the Forge bus | Wrong side, wrong bus, unsupported event getters or renderer callback |
| Java ownership | Resolved SDK owners, exact parameter identity, explicit imports and an attributable target snapshot | Wildcard imports, nested classes, captured event variables, generated-name collisions, capabilities, SimpleChannel and unmapped Forge hooks |
| Resources | Inspect JSON under data and assets and check pack metadata. Preserve the inventory through descriptor retirement. | Loader conditions, ambiguous keys, unknown resources, late additions or edits |
| Icon | Match a literal `[[mods]].logoFile` to the sole regular PNG at the resource root. Emit its exact name as the Fabric `icon` string and retain the bytes. | Missing or extra files, indirect paths, templates, `logoBlur`, sidecars, APNG, non-square or corrupt images |

The [Forge source set](https://docs.minecraftforge.net/en/1.20.1/gettingstarted/modfiles/#mod-properties)
and [Fabric icon](https://wiki.fabricmc.net/documentation:fabric_mod_json#metadata)
share a limited representation. The inventory accepts ASCII letters, digits,
underscore and hyphen with a lowercase `.png` suffix. It checks the chunk
sequence, CRCs, compressed stream and decoded pixels for non-interlaced
8-bit RGB, RGBA or indexed images up to 2048 pixels per side and 8 MiB.
Unrecognized chunks block conversion. The descriptor never supplies a
filesystem lookup. No image is resized or re-encoded. This direction does
not infer a Forge logo from a Fabric size map.

Before editing any compilation unit, check the source bindings for references
to listener methods and initializer overloads on entrypoints and subclasses.
Ordinary constructors remain in place. Their class gets an empty initializer.
Only a proven registry bus binding moves into initialization. Constant and
enum extraction must preserve receiver evaluation. A static subscriber with
an instance block or initialized instance field cannot become an entrypoint.

## Transaction and evidence

One engine pass plans the build, resources and Java changes in memory.
Analysis uses the same plan and never publishes it. Every rule refusal
returns zero changes and zero accepted matches. The pass rechecks its inputs
before publication. It moves originals into a private journal and installs
staged files with non-replacing hard links. This requires file identities,
atomic rename and hard links on one filesystem. The pass checks the full
inventory again and verifies the Forge descriptor's identity and digest
before and after moving it. Rollback checks ownership and content so a
concurrent editor's save survives. Publication failures are errors. This
does not provide crash-atomic multi-file commits. The CLI can separately copy a
source tree to the requested output and write reports.

Reports use project-relative slash paths and retain the fourteen
`forge2fabric.*` IDs. Each initializer shell, listener and registry handle
counts as one accepted match under its own rule. A match can produce several
ordered edits, including a deletion and a separate insertion. Import removal
and retained SDK type rewrites belong to the scope rule.

JUnit uses synthetic, disjoint SDKs and compares complete directory snapshots
on refusals, including a missing target callback. On Linux, run
`:backend-forge-to-fabric-1201:test`, package the component and standalone
producer, then run the component smoke with a private
`FORGE1201_FABRIC1201_SDK_LOCK` (or `--sdk-lock`), isolated
`GRADLE_USER_HOME` and `MODPORTER_GATE_JAVA_17_HOME`. Prepare the exact
wrappers through the pinned dependency bootstrap. Pass `--dependencies` with
the pinned `modporter_dependencies.py` and `--pipeline` with the Fabric
dependency profile to prepare the generated wrapper in the same Gradle home.

The smoke first adds a Forge-only type to a separate copy of the project.
Preview and in-place apply must both report a Fabric attribution refusal
at that file with zero edits, accepted matches or fallbacks. The runner
checks the full directory inventory and file hashes after each invocation.
The positive case requires an unchanged input, an applied rule report for
this exact route with all expected counts, a remapped jar, a Fabric descriptor
and packaged common and client entrypoints. Duplicate JSON keys, skipped
passes, hidden changes, fallbacks and unresolved rules fail the smoke.
Run the offline report controls with
`python -B -m unittest discover -s backends/forge-1.20.1-to-fabric-1201/validation -p test_smoke_runner.py`.
The receipt binds both controls to the producer and SDK lock hashes.

Real-mod source and target builds, registry timing, event order and results,
server restart, client behavior and Strict diagnostics still need independent
matrix evidence. Catalog checks grant no runtime acceptance.
