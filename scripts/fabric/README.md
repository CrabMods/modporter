# Fabric source route

For the narrow opt-in **official-mapped multi-project H1** source path,
see [reviewed projection](QUALIFIED_H1.md). It needs independently trusted
inputs and a separate project-level behavior review. It does not relax the
ordinary source, build handoff, or acceptance gates described below.

Linux and Windows may invoke the isolated Python interface without configuring any other loader's Gradle build:

- `python3 -B scripts/fabric_port.py routes`: Fabric-only platform profiles plus stage status.
- `python3 -B scripts/fabric_port.py inspect --src INPUT`: read-only source discovery, not route eligibility.
- `python3 -B scripts/fabric_port.py plan --src INPUT --to VERSION --lock SDK.json`: actual source prepare in memory, no files.
- `python3 -B scripts/fabric_port.py port --src INPUT --to VERSION --lock SDK.json --out NEW_DIR`: write new source output.
- `python3 -B scripts/fabric_port.py chain --src INPUT --lock SDK.json --out NEW_DIR`: two source projections only.
- `python3 -B -m unittest discover -s scripts/fabric_tests`: Fabric producer regression only.

For a root without a build script, read-only inspection can identify one
Fabric child from a literal direct Gradle include and its default descriptor
path. It does not execute settings, conventions, or sibling build scripts.
The reported includes are not the dependency graph; the effective source
sets, shared project inputs, mappings and primary archive ownership remain
unresolved. Such projects are still refused by plan, port, and chain. Do not
move the child build to the root or drop any shared projects. This rule module
revision changes the optional native handoff fingerprint; prior builder
receipts remain bound to their original revision.

For a child with an exact local convention plug-in declaration, inspection
can identify a bounded matching pair of source and resource-copy declarations
to another included project and uniquely locate referenced authored resources
under the corresponding default roots. Results are source candidates, not
effective Gradle or archive ownership. Missing/ambiguous resource candidates
also appear in planning refusal. Arbitrary convention statements and the
primary archive remain unverified, so the producer continues to refuse these
multi-project inputs without moving, flattening or writing any files.

An optional read-only historical Gradle evidence view is available on
`inspect` for an independently verified direct source/copy bridge. Provide
all of `--effective-binding`, `--effective-graph-log`,
`--effective-exit-status`, and `--trusted-effective-binding-sha256` from
the trusted runner. The binding is a JSON object with integer `schema: 1`,
`kind: "fabric-historical-effective-graph-review"`, exact `source_game` and
`source_tree_sha256`, and `native_run_binding_sha256`, `gradle_log_sha256`,
`exit_status_sha256`. The binding hash is a trust input obtained
independently: hashing a self-reported binding does not authenticate a runner.
Only the selected author tree, separately reviewed runner and actual process
exit can back that evidence. This feature does not run Gradle, and ordinary
inspection without evidence is unchanged.

This qualified view shows the actual graph's source sets, owning projects,
remap/development JAR task provider paths and direct dependencies. It asserts
neither physical outputs nor target qualification; a historical graph does
not enable `plan`, `port`, `chain`, or the existing root-project native
archive handoff. Its output carries these limitations explicitly.

Second-hop `plan` and `port` require `--original` and exact replay of the first-hop source. A source receipt does not prove
an actual JAR was built. Use each application's authentic pinned Gradle project/wrapper and verify the primary JAR before any
same-JAR runtime, headless GameTest or strict acceptance. None of those stages are run by this source producer.
Bare commands keep their previous source-only contract. To separately require and verify first-hop build evidence
before producing second-hop source, use the [opt-in handoff](HANDOFF.md).

The conservative rule accepts only the certified minimal Java/Loom shape and common/dedicated-server public
Loader initializer declarations with empty bodies. It preserves the Java and its environment selection. Unknown Mixin,
namespace or additional dependencies fail closed. Existing reviewed outputs under `scripts/fabric_review_fixtures` are
expected examples only, not rule packs or backend production code. No mod identity or source hash enables any producer rule.

For the separately reviewed generic H1 build profile (Loom 1.14.x, modern remap plugin,
Gradle 9.2+ within 9.x), check pins without modifying the existing source route:

    python3 -B scripts/fabric_sdk_preflight.py --lock SDK.json \
      --gradle-zip VERIFIED_GRADLE_BIN.zip \
      --marker-pom OFFICIAL_LOOM_MARKER.pom --trusted-marker-sha256 EXTERNAL_SHA256

Both artifact checks are optional; missing evidence is explicitly reported as
`NOT_CHECKED`. The Gradle ZIP hash is compared with the lock; the POM must match its
independently trusted hash and point directly to the exact Loom implementation.
Verify the lock's ZIP digest against the publisher. A successful check does not
resolve or attest the implementation, Loader, full JDK, Minecraft or other dependencies,
nor run Gradle/compiler/game. It does not change existing `port`, `plan`, `chain` or
receipt contracts and does not select a different version for any original project.

The source producer can also preserve a single literal top-level
`sourceSets.main.java.srcDirs += 'relative-dir'` and/or
`sourceSets.main.resources.srcDirs += 'relative-dir'` in the otherwise
reviewed build template. Defaults remain active alongside the append;
Java, metadata, and supported packaged resources stay at their original paths.
Dynamic/replacement/overlapping roots and duplicate file ownership remain
unsupported. Inspection can discover an append even when Yarn, Mixin,
extra dependencies, or an unreviewed build still block conversion. As a
rule/validator revision this changes the opt-in code fingerprint; existing
build receipts pinned to the prior revision are not silently reinterpreted.

Main resource roots may also contain ordinary author-owned translation tables
in `assets/<mod-id>/lang/<locale>.json`. This limited portable shape requires
a flat UTF-8 JSON object with unique keys, string values and the mod ID as a
dot-delimited key component; files transfer byte-for-byte. Lowercase locale
paths and a unique packaged owner are required; foreign or unreviewed paths
still fail closed. Translation keys are global in the game: this does not
certify exclusivity against other mods or resource packs, authorize other
resources, or change Loader,
Yarn, Mixin, dependency or build gates. The code fingerprint changes with
this producer revision; external handoff pins remain version-bound.

Ordinary authored PNG textures under
`assets/<mod-id>/textures/<lowercase-path>.png`
also retain their exact bytes and their unique main resource-root path.
The bounded source test checks PNG framing, not decoded pixels or
version-specific rendering. The optional H1 JAR handoff checks each
producer-preserved texture at its exact packaged path, not completeness
of the texture subtree; unrelated generated JAR resources are outside
this projection. Texture sidecar schemas and other source resources are
not granted admission by this rule. Namespace matching does not establish
provenance, licensing or visual equivalence, and never supplies vanilla
textures. As with other rule changes, earlier handoff fingerprints stay
bound to the earlier revision.

When a single active root `pack.mcmeta` explicitly describes the input
version's **client** resource-pack format (15 at Minecraft 1.20.1 or
34 at 1.21.1), the producer can project that metadata to the exact
target release. It preserves the literal authored description and root,
updates 15 to 34 and then uses exact `min_format: [84, 0]` and
`max_format: [84, 0]` for 26.1.2. It does not synthesize missing metadata.
This covers only reviewed client assets, not data packs, filters, overlays,
arbitrary pack ranges or an old placeholder whose format differs from the
input game. Never widen an authored compatibility declaration silently.
If this metadata was emitted, optional H1 archive evidence must contain
the same bytes at the unique archive root path. The Java 26.1.2 schema
follows the [official pack metadata specification](https://www.minecraft.net/en-us/article/minecraft-java-edition-1-21-9)
and [26.1 resource format](https://www.minecraft.net/en-us/article/minecraft-java-edition-26-1);
this is not an assertion about native pack loading or rendered output.

### Unified ModPorter route

Both Fabric hops are experimental whole-project routes in the main ModPorter
CLI. They use the same bounded source producer above and require Python 3.11+
on PATH; they do not build or launch anything:

    java -jar modporter-all.jar port --experimental \
      --src INPUT --from fabric@1.20.1 --to fabric@1.21.1 \
      --fabric-sdk-lock SDK.json --out NEW_ONE

Use the actual first output as `--src` for the second hop, pass
`--to fabric@26.1.2` and `--original INPUT` with the same lock. Add
`--dry-run` for no writes. The main `routes` and `plan` use the registered
Fabric coordinates; a two-hop plan is not a single executable conversion.
The older standalone Python interface (including `chain` and handoff options)
remains available without changed output or receipt contracts. Unsupported
whole-project flags (e.g. the other backends' dependency candidate catalog)
are not silently applied. Build, GameTest and Strict are separately gated.


### Attributed Yarn source rules

For the distinct, experimental 1.20.1 → 1.21.1 Java pipeline see
[Yarn H1 rules](YARN_H1.md). It checks individual source uses with both
pinned APIs and can replay one explicitly reviewed project intent. Its
intermediate source stays private to the pass; it cannot publish a mod.

### Opt-in Yarn class blocker detail

On a Yarn-blocked first hop, add `--dry-run --fabric-yarn-class-preflight YARN.json`
to the unified `port` command above. The route **still refuses** and attaches a
`Yarn blocker detail` JSON line to its existing refusal. It does not write source.
For example, `YARN.json` has this shape (replace digest placeholders with independently
reviewed archive SHA-256 values):

```json
{
  "contract": "modporter.fabric-yarn-class-preflight.v1",
  "source": {"revision": "1.20.1+build.10", "archive": "old-yarn-v2.jar", "sha256": "SOURCE_DIGEST"},
  "target": {"revision": "1.21.1+build.3", "archive": "new-yarn-v2.jar", "sha256": "TARGET_DIGEST"},
  "descriptors": ["(Lnet/minecraft/example/First;)[Lnet/minecraft/example/Second;"]
}
```

Both exact local official Tiny v2 archives and reviewed hashes are mandatory;
relative archive paths are resolved from the JSON file. The source revision
must match a supported textual Yarn declaration; no effective Gradle configuration is executed. The archive manifest names the
Minecraft version, not the Yarn build; callers independently bind each build
coordinate to its hash. The report only joins the requested class types
through one-to-one intermediary names. It does not prove the source uses those
descriptors, any field or method exists, a Mixin can be applied, or the eventual
Mojang-mapped target is compatible. Member, integration, dependency, Loom build
and native acceptance gates remain unchanged. Omitting the option keeps the
old route and handoff fingerprint unchanged.

A source descriptor can retain author-declared Fabric Loader `breaks`
conditions for distinct optional third-party mods, when each is a single
strict upper bound such as `"<2.3.4-alpha"`. The mod ID and exact version
string are preserved on both hops and verified with the rest of the
runtime descriptor if an H1 JAR handoff is required. This is a hard
negative dependency, not a `conflicts` warning or a new dependency
installation. Other operator shapes, platform/self bounds and other
dependency kinds remain outside this rule. Source migration does not
decide which mods are installed or run Loader's dependency resolver.

The read-only source report separates the Gradle Loader build pin from the
author's Fabric Loader runtime predicate. The minimal automatic route still
requires the existing matching source contract. A wider author-declared
runtime range needs separate target compatibility evidence; the route does
not infer that broader support or narrow it to the value it builds with.
For already supported inputs, an exact target SDK pin below the authored
minimum now refuses rather than writing a weaker runtime constraint.

For the exact Minecraft dependency, a bare source coordinate and the
same coordinate prefixed by `=` have the same Loader meaning. The route
preserves the author's spelling style on both hops. Missing constraints,
version ranges, prereleases, suffixed declarations, and alternate
coordinates are not admitted by this exact-route rule.

An exact settings profile using the named official `Fabric` plugin
repository can preserve an implicit directory-based Gradle root name only
with an explicit, portable `archives_base_name` wired into the reviewed
build. The settings bytes, repository name/order and archive base property
stay unchanged. The old single archive-base assignment, where present, is
translated to the supported Gradle Base extension. A different checkout
directory will still change the Gradle root/IDE name; it does not change
the archive base in this profile. The first-hop built handoff additionally
requires the canonical primary archive name derived from the replayed
properties. This narrow profile does not cover publication, custom scripts
or Gradle includes, and does not attest a successful remap/build.

If the reviewed named-repository/archive profile has the literal Gradle
root `LICENSE` copy/rename rule, both hops retain it. The source and any
JAR evidence preserve the original terms byte for byte. The source license
field does not change, and no license is invented or embedded by the
migration tool. Archive evidence must include the one exact
`LICENSE_<archives_base_name>` entry and its original bytes. The rule does
not infer publication, add a license block where none existed, or cover
arbitrary Gradle copy, rename or licensing discussion.

A reviewed build may retain the original exact `java.withSourcesJar()`
declaration. This tracks a distinct developer source archive and never
creates it by default. It does not authorize external publication or
support custom API classifiers. H1 still requires the primary runtime
JAR independently of any source archive; neither a sources JAR nor a
renamed version can substitute for the required runtime metadata and
compiled entrypoint classes.

A reviewed schema-v1 descriptor can preserve an author-provided
`contributors` array separately from `authors`: literal nonempty names
or objects with `name` and an optional string-valued `contact` object.
Names, list order, repeated entries and contact strings stay intact; an
absent array is never created. The optional H1 artifact handoff checks
the result as part of its exact runtime metadata projection. This does
not pull in unrelated `custom` metadata or add, merge, or credit any person.
