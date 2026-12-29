# Fabric 1.16.5 to Fabric 1.17.1

This experimental component accepts a single Groovy Loom project with native
Java 8 sources. Use `--experimental`. The ZIP prepares a named SDK pair. The component uses the
repository's v1 component API. Root settings discover `backend-fabric-1165` from
`component.json`. The shared backend convention generates the ServiceLoader
file from the same declaration.

## Input contract

An optional `--sdk-lock` must use `modporter.sdk-pair.v1` for this route. Each primary JAR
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

The shared Gradle DSL parser supplies Groovy scopes and edit spans. The build
pass checks the edited script against the original statement owners after
reparsing. Literal properties and wrapper pins are checked separately.

The last pass stages sibling files after all three planners accept. Before
each atomic replacement it rechecks the inventory, staged copies and original
destination, including the file key and contents. A failed install restores
earlier files in reverse order only while they still match the installed
snapshots. If another writer intervened, check the recovery notes for the
retained original. Cleanup warnings after commit leave the migration applied.
Reports use project-relative paths and omit raw exception text. Keep other
writers out of the project during migration. The filesystem checks and moves
are separate operations and cannot provide multi-file crash consistency.

## Verification boundary

Run `:backend-fabric-1165:test` on the JVM build host. The JUnit suite uses
small paired compiler fixtures. The standalone smoke runner
extracts the candidate component ZIP and prepares the SDK through its public
launcher. It uses Loader 0.16.14 on both sides. The runner compiles the input,
ports it offline, remaps the output and checks metadata and the Java 16 class
header. JDK 17 `javap` must also disassemble the probe entry point.
The SHA-256 receipt records sampled stability of the ZIP and SDK lock.
It does not prove continuous immutability or executable bytecode. Keep the
workspace exclusive and the producer and cache protected throughout the run.
The ledger must show the three passes in order and five edits at
commit, covering two build files, two resources and one Java file.
Run `python -B -m unittest discover -s backends/fabric-1.16.5-to-fabric-1.17.1/validation`
from the repository root for the Python-only controls. Native gameplay, Strict
diagnostics and reverse migration require separate evidence.
