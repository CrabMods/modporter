# Forge generated block packs: opt-in mixed metadata

This profile is for the experimental Forge 1.18.2 to 1.19.2 route. It replaces
the narrow language-only writer **only when explicitly requested**. Normal
behavior and the independent inventory-only review are unchanged.

## Operator input

Supply the JVM system property `modporter.forge1182.generatedBlockPackEvidence`
before the CLI entry point. Its value is exactly six tab-separated fields:

1. Lowercase SHA-256 of the original, independently obtained mod release JAR.
2. Absolute canonical physical path to that JAR.
3. Lowercase SHA-256 of the unedited, resources-only staging JAR.
4. Absolute canonical physical path to the staging JAR.
5. Lowercase SHA-256 of the reviewed single-project `build.gradle`.
6. Lowercase SHA-256 of its `gradle.properties`, or `-` if absent.

Keep both JARs and the pin list outside both the input and output trees. The
operator is the trust boundary: use a verified producer and an isolated
staging job, not values declared by the input project. Pins bind bytes; they
are not signatures and do not prove the provenance of arbitrary archives.
Only select a build reviewed to have the default main resource root and
one literal additional `src/generated/resources` declaration. Do not select
dynamic or transformed packaging. A Groovy string match is not a way to
prove arbitrary Gradle execution behavior.

To reproduce the conventional projection without executing a project's
plugins, copy just the two pristine resource trees, unchanged and without
links, into a disposable trusted standalone Java-plugin project. Use an
empty settings file and the following build, in an isolated offline Gradle
home with a trusted distribution:

```groovy
plugins { id 'java' }
sourceSets.main.resources { srcDir 'src/generated/resources' }
tasks.named('processResources') { duplicatesStrategy = DuplicatesStrategy.FAIL }
tasks.named('jar') {
    duplicatesStrategy = DuplicatesStrategy.FAIL
    preserveFileTimestamps = false
    reproducibleFileOrder = true
}
```

Run `gradle --offline --no-daemon --max-workers 1 processResources jar`.
Independently check both root order and the complete non-directory payload
against the release and the two source inventories. The staging JAR contains
the manifest and resource bytes only. Do not put the original mod JAR on
the tool's class path. Pass the six fields to both Analyze and Port using
the ordinary experimental route. A missing, stale, or malformed explicit
proof refuses instead of falling back to another pack writer.

## Contract

* The input owns one Java FML namespace with implicit aggregate client
  visibility, a plain string description and an optional string
  `_comment`. The original integer is 8 or legacy 3; no preexisting typed
  overrides, overlays, extra pack sections, alternate loaders or visible
  standalone legacy packs. An exact already-produced postimage is a no-op.
* The client graph consists of native single-variant blockstates, item
  parents, block models, local cuboid geometry, and local PNG textures.
  Geometry may be shared. Optional flat translations and a declared root
  PNG logo are retained. The data graph has one simple surviving-explosion
  self-drop table for each block. All files must be accounted for; a
  generator cache, if present, must correspond to those generated files.
* A project-scoped check runs before writers. The final gate refuses
  publication after preceding errors, skips or fallback, rechecks the
  pinned graph and commits only `src/main/resources/pack.mcmeta` by an
  atomic sibling move. No other path, including the cache, is regenerated
  or removed. Existing unrelated transformations are not rolled back.
* Base 9 and `forge:resource_pack_format` 9 are paired with
  `forge:data_pack_format` 10. A single 9 still reports old server data.
  A standalone legacy pack can be wrapped by compatibility adapters,
  whereas the implicit Forge aggregate uses the raw delegated resources.
  Changing the aggregate admission condition requires new evidence.

This rule checks resource layout, metadata and preservation, not rendered
pixels, model baking, gameplay, JAR reobfuscation, a project build or an
end-to-end client launch. Validate the actual output JAR independently.
