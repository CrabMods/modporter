# Opt-in project migration for ForgeGradle 5

This is a build-file rule on the experimental Forge 1.18.2 to 1.19.2 route,
not a build runner. Without the option below the provider installs neither
the preflight nor the final build writer. The implementation never executes
Gradle or evaluates a build expression.

## Input

Before the ordinary CLI entry point, pass the JVM system property
`modporter.forge1182.officialGradle5Evidence` as **one argument** containing
five fields separated by literal TABs (six only with the wrapper profile below). Get all hashes from a trusted external
review; never take a project's own statements as independent evidence.

1. Lowercase SHA-256 of the original `build.gradle`.
2. Lowercase SHA-256 of `gradle.properties`, or a single minus sign if absent.
3. Lowercase SHA-256 of the original `src/main/resources/META-INF/mods.toml`.
4. Lowercase SHA-256 of an external UTF-8 inventory.
5. Canonical absolute physical path of that inventory.

Each inventory row is a role, a literal TAB, then an absolute physical JAR
path outside the project. Supply exactly one file for each active role. The
complete approved SHA-256 table is in `ForgeBuildSupply.java`. Use original
publisher files, not deobfuscated libraries or an assembled game SDK.

- Always: `forge-gradle` (5.1.77), either `userdev-40.0.36` or
  `userdev-40.3.0` matching the source, and `userdev-43.5.0`.
- If declared: `mixin-gradle` (0.7-SNAPSHOT, reviewed snapshot
  0.7-20230803.124500-15). Lock that exact build in the operator's repository.
- JEI: `jei-source` (9.7.0.195), `jei-common-api`, `jei-forge-api`,
  `jei-runtime` (11.81.0.1103) and `jei-config` (0.7.1). The two APIs
  go on compileOnly. Both the implementation and its mandatory configuration
  mod go on runtimeOnly; a mapped dependency may lose Maven transitives.
- CraftTweaker: `scripts-source` (9.1.140) and `scripts-target` (10.1.56).
  The separate compiler plugin also requires `documentation-processor` and
  `documentation-annotations` (2.0.0.99). Its original compiler-only
  dependencies and output argument stay intact; it is not a game library.
- `legacy-layout` is required only with the existing stock JEI item-layout
  evidence profile. A live, accepted source transformation must match this
  request; setting the property alone is not proof of a consumer.

## Scope and output

Only a reviewed, single-project Groovy subset is accepted. It requires the
ForgeGradle 5.1.77 or 5.1.+ selector, official mappings, Java 17, one userdev
coordinate, and jar finalization by reobfJar. The writer locks the selector at
5.1.77, changes the official mapping and Forge dependency and, when present,
an unambiguous archive-name game suffix. It does not change the mod's own
version, project identity, loader constraints, run definitions, or assets.
An access-transformer path declaration without an actual transformer file
does not grant permission to migrate transformers.

Settings scripts, unprofiled wrapper directories, buildSrc, build logic, extra
owners, unsupported expressions, mixed line endings, indirect input paths,
unknown dependency roles and platform version ranges not known to admit
both endpoints are outside this profile. Preserve and review such projects
separately. Do not remove files or functionality to fit the profile.

Preflight checks the original inputs before the source passes. The final
gate runs after the typed resource writer, rechecks evidence and prior
outcomes, and atomically replaces only the build file on successful Port.
Analyze describes the same edit without writing. Treat a failed Port as
unpublished, even if other writers produced files in its output directory.
Evidence binds the reviewed files; it is not a signature, a complete lock of
Gradle's transitive graph, or a guarantee that external build logic is safe.

For a migrated layout, supply an absolute local Maven repository using
`-PmodporterLegacyJeiRepo=...`. The generated build validates the canonical
7,928-byte shared SRG artifact at
`com/modporter/compat/forge1192-legacy-jei-layout/0.1.0/forge1192-legacy-jei-layout-0.1.0.jar`.
Build with JDK 17 and Gradle 7.3.3, using reviewed repositories and the
original project name. Run `jar reobfJar`; then use the existing shared
runtime packager and audit with the `jei` family on the reobfuscated JAR.
The bare Gradle output is **not** a standalone release in that case. Verify
the actual dependency graph, documentation, resources, nested selection,
side behavior and save/reopen results independently. Port success by itself
does not certify a build, an installation or full game behavior.

## Optional inert stock wrapper

Append a sixth TAB-separated field only after independently verifying a complete,
unmodified Gradle 7.3.3 wrapper generated for the 7.4 binary distribution.
Five fields retain the original refusal for a top-level `gradle/` directory.
The extra field is the literal `stock-wrapper-1:` followed by lowercase SHA-256
of these four records in this order:

    <sha256>  gradlew
    <sha256>  gradlew.bat
    <sha256>  gradle/wrapper/gradle-wrapper.jar
    <sha256>  gradle/wrapper/gradle-wrapper.properties

Hashes in each record use the file's exact bytes. Use lowercase hex, two ASCII
spaces, forward slashes and one LF after each record including the last. Do
not submit a ledger supplied by the project. A digest alone is insufficient:
the four files must separately match the trusted stock templates and neither
directory under `gradle/` may contain other entries. The wrapper is never
executed, downloaded, generated, upgraded or granted execution permission.

For independent review use an empty build and trusted Gradle 7.3.3 with a
clean user home, no applied plugins and the stock `wrapper --gradle-version 7.4 --distribution-type bin` task.
The approved bootstrap JAR must match the published Gradle 7.3.3 wrapper
checksum, and the distribution properties must be byte-identical. The
Windows script may be its original CRLF or the uniform LF checkout. The
POSIX script may use UTF-8 or the reversible single-byte Latin-1 rendering
of this exact template's non-ASCII comments. Both checks reject any other
change, including a mixed line-ending script. A different encoding at
write-back still needs a new external pin. This is a source preservation
check, not approval to execute a wrapper. In particular the stock properties
do not pin the distribution archive. Use an independent verified launcher
for the target build. Published checksums: https://gradle.org/release-checksums/.
