# Fabric 1.16.5 to Fabric 1.17.1

This experimental component accepts a single Groovy Loom project with native
Java 8 sources. Use `--experimental` and `--sdk-lock`. The component uses the
repository's v1 component API. Root settings discover `backend-fabric-1165` from
`component.json`. The shared backend convention generates the ServiceLoader
file from the same declaration.

## Input contract

Supply a `modporter.sdk-pair.v1` lock for this exact route. Each primary JAR
must contain the named Minecraft classes and a matching `version.json`.
Include the following in the corresponding ordered classpath.

- One `yarn-<game>+build.<n>-v2.jar` with intermediary and named namespaces.
- The original Fabric Loader JAR from the build, and Loader 0.16.14 on the target.
- If the build uses Fabric API, its versioned aggregate and the required named
  modules on each side. Keep the same dependency ID in metadata.
- All other libraries needed to attribute references. The compiler disables
  annotation processing and uses an empty source path.

The source `gradle.properties` must bind `minecraft_version`, `yarn_mappings`,
`loader_version` and any `fabric_version` to their locked coordinates. Use the
property references shown in [the small smoke project](validation/smoke_runner.py).
The accepted DSL covers explicit Loom versions, Java compatibility or release
assignments, and a fixed set of repository and project declarations. Dynamic
plugins, version catalogs, additional source sets, Kotlin DSL, unreviewed
dependencies, custom build logic and ambiguous bindings stop the migration.

## Changes and refusal boundaries

1. Plan Loom 1.8.13, Gradle 8.10.2 for an existing wrapper, Java 16 and the
   target SDK versions. The backend does not generate a missing wrapper.
2. Update exact Minecraft 1.16.5 pins to 1.17.1 and supported 1.16.x ranges to
   `>=1.17.1 <1.18`. Update Java requirements and numeric `pack.pack_format`
   6 to 7. Duplicate decoded keys, unsupported predicates, Mixin configuration
   and access wideners stop the project.
3. Attribute the complete source set with the JDK compiler API under releases
   8 and 16. The four [NBT pairs](src/main/resources/routes/fabric1165to1171/yarn-nbt.tsv)
   require the same intermediary class at both ends. ItemStack tag accessors
   require a unique common intermediary name and descriptor plus the reviewed
   Java overload. Selector edits retain the original receiver and arguments.
   Direct Fabric Loader directory getters can become Path getters followed by
   `toFile()` only for the reviewed 0.16.14 implementation. Reject changed
   lexical owners, overloads, unsupported rendering, block, entity, reflection
   and Mixin references. Strings and comments are outside identifier edits.

The last pass publishes only after all three planners accept and the input
inventory and contents still match. A refusal leaves source bytes unchanged.
Publication uses per-file atomic replacement and restores prior files on a
move error. It cannot provide multi-file crash consistency across power loss.

## Verification boundary

Run `:backend-fabric-1165:test` on the JVM build host. The JUnit suite uses
small paired compiler fixtures. The standalone smoke runner additionally
requires a real paired lock via `FABRIC_1165_SDK_LOCK` or `--sdk-lock`, with
Loader 0.16.14 on both sides, the gate's JDK 17 and 21 homes and an isolated
Gradle home. It compiles the source, invokes the candidate, remaps the output
and checks the packaged metadata and Java 16 class version. Native gameplay,
Strict diagnostics and reverse migration require separate evidence.
