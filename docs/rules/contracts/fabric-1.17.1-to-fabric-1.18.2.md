# Fabric 1.17.1 to Fabric 1.18.2 review

This experimental API 1 component accepts a single native Groovy Loom project with
Java 16 source and Yarn names. The target is Java 17, Loom 1.8.13 and Gradle
8.10.2. The component declares the same 1.18.2 profile as the next Fabric hop.
The settings scan includes its module and the component generator produces the
`META-INF/services/com.modporter.rules.RulePackProvider` entry.

## Reviewed direction

The implementation is direction-specific. The lock supplies versioned Tiny v2
names and classpaths at conversion time. There is no fixed two-column rename
table to invert. A reverse migration needs an independent review of Java 17
source, changed terrain semantics, and resource ranges.

| Input | Accepted evidence and effect | Refusal examples |
| --- | --- | --- |
| Build | One literal Loom plugin, direct dependency statements and a proved Java 16 setting. A property must be the exact coordinate operand. The pinned distribution and checksum change together when a wrapper is present. | Kotlin DSL, catalogs, aliases, custom plugins, dynamic versions, duplicate declarations, unknown repositories, extra source sets or included builds |
| Metadata | Schema 1 with one string Minecraft constraint. Exact 1.17.1 becomes 1.18.2. Reviewed 1.17 ranges become `>=1.18.2 <1.19`. Retarget declared Java and Loader constraints. | Duplicate keys, conflicting constraints, lists, unbounded Minecraft ranges, unverified API aliases, nested jars, access wideners or Mixin registrations |
| Pack | Only the root resource pack's integer `pack.pack_format` changes from 7 to 8. Other numeric fields and descriptions retain their original bytes. | Nested packs, other formats and world generation or dimension definitions. The 1.18.2 data pack format is 9 and has separate semantics. |
| Java | Attribute every compilation unit with the locked source classpath. Match class identity and member owner, intermediary name, erased descriptor and static status. Edit the terminal identifier only. Attribute the edited units on the locked target classpath and compare the ordered bindings. | Unresolved symbols, absent or duplicate mappings, package moves, changed overloads, varargs, Minecraft method references and wildcard or static Minecraft imports |
| World, height and features | Follow the same declaration proof for dynamic height queries and feature members. Preserve existing coordinate expressions. | Fixed vertical limits in conditional arms or combined signed offsets, unproved composite arithmetic, chunk generators, noise samplers, biome sources, decorators and surface builders. A matching name gives no proof for a terrain algorithm. |
| NBT and client | Rename proved members in place. The original receiver and argument expressions occur once, in their original order and lexical scope. The target must select the same intermediary declaration. | Removed reads or changed descriptors, new overload capture and custom Mixin selectors. No default tags, arguments, heights or client helpers are introduced. |

Unrelated user methods, string contents and comments are outside these edits.
Source and target analysis disable annotation processing and implicit source
discovery. The compiler checks type binding. It cannot certify gameplay equivalence
or arbitrary numerical height calculations.

## Publication and verification

The build and resource passes collect proposals. The final Java pass publishes
only after every source and target check succeeds. A refusal or preview opens
no project file for writing. The transaction checks original contents before
staging, replaces files with atomic moves and rolls back installed files on a
move failure. This protects against ordinary I/O failures. It does not provide
a multi-file crash journal. An unsuccessful restore retains its backup.

The ZIP prepares a route-bound `modporter.sdk-pair.v1` lock. Each primary jar must contain
the matching `version.json` and named Minecraft classes. Each ordered classpath
must include the corresponding `yarn-<version>+build.<n>-v2.jar`, Loader and all
compile dependencies, including named Fabric modules where needed. Projects
using the aggregate Fabric API also need its metadata on both sides. The target
Loader is 0.16.10. Keep the SDK and all evidence outside the repository.

The JUnit fixtures exercise synthetic symbols and refusal controls. The smoke
runner takes the component ZIP, uses the public SDK command and the gate's
JDK 17, then requests an offline conversion. It compiles the input fixture, runs the packaged
producer, builds a remapped jar and checks its metadata and class version.
Neither the fixtures nor catalog review qualify this route for Strict.
Linux compilation, real paired SDK conversion, runtime matrices and native
acceptance remain separate gates.
