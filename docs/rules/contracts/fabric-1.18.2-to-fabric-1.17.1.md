# Fabric 1.18.2 → Fabric 1.17.1

This experimental, direct hop consumes native Java sources. The
[pipeline](../pipelines/fabric-1.18.2-to-fabric-1.17.1.json) owns all decisions.
The catalog has no fixed table operation for a paired Yarn member projection.
This review therefore records direction-specific behavior. No inverse rule,
multi-hop acceptance, native build or runtime qualification follows from it.

## Evidence required at conversion

Use a full JDK 17 or newer with the Java 16 and 17 release symbols. The
`modporter.sdk-pair.v1` lock must name this route. Supply distinct named
Minecraft JARs containing the corresponding `version.json` and each endpoint's
complete named compile classpath, including Fabric Loader 0.16.10. Include
exactly one `yarn-<minecraft>+build.<N>-v2.jar` in each classpath. Its
`mappings/mappings.tiny` must declare intermediary and named namespaces.
The engine checks artifact paths and SHA-256 values. The resolver excludes
the mapping archives from attribution. A Fabric API build needs the matching
aggregate mod metadata and the named classes it uses on both classpaths.

## Component profile and integration

The [component manifest](../../../backends/fabric-1.18.2-to-fabric-1.17.1/component.json)
declares these values for this route. They are pending reconciliation with the
other Fabric routes. This record does not select a shared profile or verify a
new toolchain.

| Platform | Java | Mappings | Loader | Loader range | Minecraft range | Data pack | Resource pack |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `fabric@1.18.2` | 17 | `yarn` | `0.16.10` | `>=0.14.21` | `1.18.2` | 9 | 8 |
| `fabric@1.17.1` | 16 | `yarn` | `0.16.10` | `>=0.14.21` | `1.17.1` | 7 | 7 |

Both profiles declare `fabric-loom` version `1.8.13` and Gradle `8.10.2` with
distribution SHA-256 `31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26`.
The Loader range describes metadata. SDK admission still requires the exact
Loader pin on both sides. Yarn build numbers come from the supplied lock.
Before merging, reconcile the shared `fabric@1.17.1` catalog entry and its
consumers together. Integrate the Fabric-only 1.17.1 adjacency step once in
`scripts/rules.py`, retaining both directions of the Forge 1.16.5 ↔ 1.18.2
edge. The reverse Fabric route is absent from this checkout.

## Migration decisions

| Decision | Required evidence | Refusal examples |
| --- | --- | --- |
| Build | One conventional Groovy or Kotlin project, one applied Loom plugin, exact Minecraft, Yarn and Loader coordinates, explicit Java 17 release, toolchain or compatibility pair | Catalog aliases, applied scripts, conditional or duplicate assignments, unsupported dependencies, plugins or source sets |
| Java call | Compiler-resolved declaration, one intermediary owner, name and JVM descriptor, same named owner and descriptor on target, matching target attribution and static dispatch | Missing symbols, changed overload, competing mappings, unqualified rename, method reference |
| Resources | Schema 1, unique keys, one supported Minecraft constraint, verified required dependencies, integer resource format 8 if present | Disjunction, duplicate key, data format 9, world generation or dimension data, Mixin registrations, access wideners, nested binaries |
| Publication | One ordered run in the same root and mode, unchanged inputs, no blocking findings | Analysis mixed with apply, changed source inventory, linked path, earlier refusal or skipped work |

The shared `GradleDslParser` supplies Groovy or Kotlin statements, block
ownership and edit spans. The backend reparses the staged script and checks
the token kinds and scope structure before publication.
The build retargets Loom to 1.8.13, a supplied wrapper to Gradle 8.10.2,
and Java declarations to 16. It binds version fields by literal or direct
Gradle property reference. Exact Minecraft 1.18.2 becomes 1.17.1. Reviewed
1.18.x constraints become `>=1.17.1 <1.18`. The pack edit changes only
`pack.pack_format` from 8 to 7. Other required integrations need their own
target evidence before admission.

## Scope and evaluation

Only qualified method calls declared by MathHelper, Vec3d, Vec3i, BlockPos,
Identifier, ItemStack and NbtCompound are candidates for spelling changes.
The selected Yarn builds supply the names. The compiler resolves each
occurrence independently, including nested calls and local shadowing. The
edit replaces only the exact terminal identifier. The receiver, arguments,
comments and evaluation order remain in their original spans. An unrelated
same-named method receives no edit. A second compiler analysis reads the
proposed sources against the target SDK with `--release 16`. Both analyses
disable processors and generate no class files. Java 17-only syntax and APIs,
unsupported world generation and height symbols, and Mixin targets block the
run. There is no reviewed Mixin selector mapping in this revision.

For three-coordinate `BlockPos` and `BlockPos.Mutable` constructors, including
explicit superclass calls, only the middle operand is a vertical bound.
The route accepts a proven Y in [0, 256). Integral arithmetic uses the
attributed Java widths, casts, signed overflow and shift rules. An unresolved
Y or an unsupported expression blocks publication. X and Z need no height proof.

Analysis and the three planning passes never write project files. The final
gate preflights the batch, prepares sibling copies and uses atomic moves per
file. Only this gate reports changes, with their originating rule IDs. A
veto discards the batch in both modes. Ordinary move failures trigger
reverse-order rollback. A failed rollback retains its backup and reports
the project-relative recovery path. Cleanup failures after installation
produce warnings and leave the committed counts intact. Concurrent writers,
power loss and filesystem failures during rollback cannot be covered by a
multi-file crash-atomicity guarantee.

## Verification boundary

The JUnit suite uses synthetic SDKs and mapping identities to test the
resolver, deferred publication and refusal controls. The component smoke
runner requires a prepared isolated `GRADLE_USER_HOME`, `MODPORTER_JAVA_17_HOME`
and `MODPORTER_FABRIC_1182_1171_SDK_LOCK`. It builds a native source fixture
and checks the migrated JAR's metadata and Java 16 class version offline.
It requires an applied four-pass ledger, one verified Yarn call, three build
edits, two metadata edits, one pack edit and a successful publication. No
skips, errors, refusals, hidden edits or fallbacks are accepted. Run the
receipt controls independently with
`python -B -m unittest discover -s backends/fabric-1.18.2-to-fabric-1.17.1/validation -p test_smoke_runner.py`.
Real mod behavior, server and client scenarios require separate evidence.
