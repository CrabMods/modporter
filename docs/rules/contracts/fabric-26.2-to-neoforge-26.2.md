# Fabric 26.2 to NeoForge 26.2

These one-way decisions belong to
[`fabric262-neoforge262`](../pipelines/fabric-26.2-to-neoforge-26.2.json),
revision 1. They use the pipeline's `directionSpecific` implementations.
They have no type-pair inversion, executable reverse binding or shared
table operation. Both endpoints require Java 25 and unobfuscated names.
A catalog check establishes registration only.

## Ownership and refusal

| Area | Required evidence | Counterexample and outcome |
| --- | --- | --- |
| Entrypoints | A public, constructible top-level class implements the initializer matching its declared group and has the corresponding public method. The generated bootstrap keeps main order and gates client and dedicated-server invocation by distribution. | Reject method entrypoints, custom adapters, unproven constructors, mismatched side annotations and colliding generated files. |
| Loader and client calls | Resolve the actual Fabric owner before rewriting. Bind client events, key mappings and renderers to their respective target buses. | A local class, field, parameter or lambda named like an API remains project code. Competing imports, target-name collisions and unported Fabric references block publication. |
| Registry | For intrusive registration, require the reviewed Item constructor and a fresh Properties object bound to the same Identifier. Evaluate the arguments at the call site and queue only the constructor and static assignment. | Reject arbitrary values, other intrusive factories, mutable captures, unproved helper bodies and early reads. |
| Datagen | Require one owned declaration per file and a closed set reachable from the declared datagen entrypoints. Check Java names, annotations, runtime resources and services before deletion. | A companion annotation, unresolved provider or possible runtime user vetoes cleanup for the entire set. |
| Build | Match whole statements in a top-level plugins or dependencies block. Retire only supported split-client, datagen and access-widener declarations. | Reject conflicting scripts, mixed plugin clauses, unsupported Loom bodies, live retired properties and required integrations with no verified target. Preserve unrelated tasks, comments and repository configuration. |
| Metadata | One schema-1 Fabric descriptor with an explicit ID, version and license. Require resolved templates, supported dependency constraints and a free target path. | Reject duplicate keys, unsupported declarations, ambiguous resources and pre-existing NeoForge metadata. |
| Access | Require one literal main-resource path. Loom and metadata must agree. Match binary owners and exact member descriptors in both SDKs. Emit compile-time and runtime AT declarations. | Reject traversal, ambiguous owners, a second AT binding, transitive directives or two source directives targeting the same AT member. |

## Wave A6 review (16-01 through 16-05)

The [JUnit suite](../../../backends/fabric-26.2-to-neoforge-26.2/src/test/kotlin/com/modporter/rules/fabric262toneoforge262/FabricToNeo262MigrationTest.kt)
contains these regression controls.

* `settingsRetainIndependentPluginMappings` isolates a complete guarded
  Loom `eachPlugin` clause. A mixed clause blocks the conversion.
* `resourceCleanupPreservesUnrelatedTasksCommentsAndMaps` and
  `scopedKotlinSettingsAndResourceInputsPreserveUnrelatedStatements` bind
  the input key and property to the exact Fabric expansion in the same task.
* `boundInteractionsCaptureOnceAndRejectNullAtRegistration` and
  `tickMethodReferenceCapturesOnceBeforeInstallation` exercise evaluation
  count, dispatch and registration-time null checks.
* `overlappingBiomeSpawnsKeepCategoriesAndDuplicates` checks ordered
  additions for intersecting selectors, including repeated identical rows.
  Each row supplies its own category, weight and group sizes.
* `inheritedEventFieldsRefusePhaseOrderingAtomically` checks implementing
  classes, subinterfaces and indirect subclasses. Only a field declared
  on the other qualifier proves a distinct binding. Escapes, explicit
  phase registration and phase ordering block array-event conversion.

## Atomic refusal

The four passes share one private copy. Analysis discards it. Application
checks order, project identity, reported failures and input contents before
writing the delta. A refusal in the final Java scan discards earlier changes
including generated files, deleted metadata and retired datagen sources.
The publication journal covers in-process failures while installing the
delta. Tests inject faults after preparation, the second write and the last
deletion, and cover restoration conflicts and post-commit cleanup warnings.
JVM tests and native acceptance require separate evidence for this exact route.
