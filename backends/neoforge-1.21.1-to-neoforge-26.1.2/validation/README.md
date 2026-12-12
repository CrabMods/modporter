# NeoForge 26.1.2 exact-JAR validation

This is the versioned native validation adapter for Minecraft 26.1.2,
NeoForge 26.1.2.126 and Java 25. It is a separate Gradle project. Candidate
mods are installed as an exact, hash-pinned JAR in the owned runtime directory;
the candidate is never compiled into the validation mod's source set.

The dedicated-server lane checks owning-JAR identity, one overworld load,
readiness, controlled stop, save-after-stop and complete shutdown. Its strict
log policy uses exact vanilla command diagnostics reproduced with the target
candidate absent. Fresh receipts bind the target artifact, source completeness
manifest, harness sources and every observed scenario.

The client lane runs four checks: target-JAR identity, world readiness,
creative inventory rendering, and every occupied row with decoded icon evidence.
It uses native input and asynchronous GPU screenshot readback after frame
submission. It upgrades a copy of the owned 1.21.1 world, checks inventory
restoration, saves and exits normally, and verifies the pristine fixture is
unchanged. Exact SDK diagnostics are allowed only when independently reproduced
with the candidate absent. The origin audit preserves diagnostics that can be
reproduced in the original mod, a verified dependency or the pinned vanilla
resources. For example, an intentionally empty vanilla sound needs the exact
asset index and sound definitions, no matching event override in any loaded
mod and matching occurrences in both logs. A new or unverified warning fails
the lane. A crash or an incomplete native scenario always fails.

The GameTest lane runs a real native GameTest server and checks both its exit
and JUnit XML report. `scripts/upstream_gametests.py` first derives the expected
tests from the original source with the 1.21.1 discovery and naming rules
(every `@GameTest` method of an `@GameTestHolder` class, named
`<templateNamespace|holder|minecraft>:<[class.]method>` with its 1.21.1 structure),
independently of the candidate. Only the tests the original build's own
`gameTestServer` run executes count: the source sets it loads as mods and the
namespaces its `enabledGameTestNamespaces` property enables; a run configuration
it cannot evaluate is refused. `-AcceptedGameTestLog` (and
`-AcceptedGameTestSourceRoot`) cross-check the derivation against the accepted
1.21.1 run's enabled namespaces and passed count. Inputs without upstream GameTests keep the old
strict gate's one-test smoke boundary. Inputs with them run exactly the
candidate's own ported tests natively (`--tests <namespace>:*`, bounded heap);
the harness binds the exact JAR before the first test and seals its receipt after
shutdown, and the audit requires every expected test exactly once with its
expected structure, nothing extra, no failure, error or skipped (optional)
result, and `All N required tests passed`. Sources whose tests were computed at
runtime (generators, event or registry registration, batch callbacks,
data-driven test instances) or that span several namespaces are refused.

## Acceptance scopes

| Scope | Required evidence | Runner |
| --- | --- | --- |
| Build | The generated project builds and produces a candidate JAR | Linux or Windows |
| `-Scope Candidate` | Pre-datagen archive, packaged resource readback, and the same JAR's dedicated-server load, save, shutdown and log audit | Linux or Windows |
| `-Scope Headless` | Candidate evidence plus GameTest, applicable datagen, and resource equivalence when a pinned baseline is supplied | Linux or Windows |
| `-Scope Strict` (default) | The complete existing exact-JAR gate, including the real client lane and final verifier | Windows |

The candidate runner writes its partial checkpoint to `candidate.json`.
A failed or absent server lane leaves the candidate incomplete, even when
the route ledger records a successful build. The headless checkpoint lists
its verified lanes, marks the client as `not_run`, and leaves strict
acceptance `pending`. The strict verifier continues to write
`acceptance.json` for the complete run.

For Linux use PowerShell 7, Python 3, JDK 25 for the game and JDK 21
for ModDevGradle asset downloads. Use the project Gradle wrapper.
A fresh run defaults to its own owned runtime group. Server
and GameTest use the same scenario and receipt checks on both platforms.
Only Strict requires a pristine client world.

```sh
pwsh -NoProfile -File scripts/Invoke-RouteCandidate.ps1 \
  -Scope Candidate -RunId linux-example-1 \
  -ProjectRoot /path/to/converted -InputRoot /path/to/1.21.1-input \
  -OriginalSourceRoot /path/to/upstream-checkout -Producer /path/to/modporter.jar \
  -JavaHome /path/to/jdk-25
```

Use the JAR and digest named in the checkpoint for later lanes. Each
receipt records what the runner executed. The strict wrapper currently
runs its complete set of lanes in one checkout.

## Running individual lanes

Use Java 25 and the project-owned public `mod-build.ps1` entrypoint. The server
source subset can be compiled with `gradle compileJava --project-prop
validationCompileLane=server`. When invoking the current server runner, set
`GRADLE_OPTS=-Dorg.gradle.project.validationCompileLane=server` for that command.
Copy a target template to ignored `target-local.properties` and fill the exact
JAR path/hash; use the original upstream source as `OriginalSourceRoot`.

Run `scripts/Invoke-Validation.ps1 -Lane server|gametest|client -TargetConfig
<properties> -OriginalSourceRoot <upstream-source>`, choosing one lane per command.
All three receipts must bind the same exact JAR and frozen validation sources
before they can form complete native acceptance. A lane pass does not establish
each item's detailed gameplay behavior.

`scripts/Invoke-RouteCandidate.ps1` takes one ported target from compiled source
to a sealed per-candidate acceptance: it derives the expected-content manifest
from the 1.21.1 input and the pinned original source with
`scripts/source_registrations.py` (constant item names passed to item
DeferredRegisters, same-class wrappers or Registrate item chains; anything
else is refused), assembles the exact candidate JAR on Java 25 before a data
run can overwrite checked-in resources, and inventories its recipe, loot table,
biome and feature payload. It then runs the data generator hidden in an owned runtime,
builds the resulting project with the canonical entry, and checks the data
run against the pinned 1.21.1 baseline where applicable. It verifies that
the pre-datagen JAR keeps the source resource paths and that the dedicated
server loads those entries according to NeoForge conditions.
It writes the exact target
config using the pre-datagen JAR, manifest, pinned runtime dependencies and
pristine world, then runs the server, gametest and client lanes one at a time in
their own owned runtimes (recycling a previous owned runtime only through the
reviewed recycle-only helper, audited first), and seals the result with
`scripts/verify_neo2612_acceptance.py`. Evidence stays under
`build/route-candidates/<run id>`.

Set `-RuntimeGroup create-current` to give Create its own reusable server,
GameTest and client directories under `build/validation-runtime/groups/create-current`.

Two manifest forms cover targets the item list cannot. A module that registers
no item at all gets a proven-empty manifest (`noItemRegistrations: true` with
its `noItemRegistrationProof`: the scanned module, every item registration
mechanism absent, every item registry use a read). The baseline re-checks that
the pinned files are every Java file of `[<module>/]src/main/java`, and the
client lane replaces the creative traversal with
`target-namespace-registers-no-items`, which fails if the namespace registers
any item or carries a creative tab. A target whose items the static rule cannot
enumerate takes `-ExpectedContentReceipt`: the runtime registry receipt of the
accepted 1.21.1 build (`modporter.runtime-registry-receipt.v1`), bound to the
1.21.1 input by its tree digest and anchored by every registration the static
rule proves from the pinned files. `-SourceModule` names the Gradle subproject
that is the mod; the lanes then read `<OriginalSourceRoot>/<module>/src`, and
the runner reads that project's `MODPORTER-PROVENANCE.json`, data run,
`src/generated/resources` and `build/libs`.

The build names its archive itself: `scripts/route-archive.init.gradle` adds
`modporterRouteArchive` to the same canonical build invocation and records the
mod project's shipped archive (the `shadowJar` output when Shadow builds one,
else the `jar` output) with its effective manifest. For a Shadow archive it
also records every file the copy specs consumed and the exact shadowed
dependency files, all with hashes, and the declared relocators. The verifier
re-hashes them and accounts for every archive entry: byte-identical to a
recorded input (after undoing a declared relocation of its path), the effective
manifest, or a class that `scripts/RelocatedClassCheck.java` proves equal to its
input class with only the declared relocations applied. Every compiled class
and resource of the mod project must be in the archive exactly once; anything
else, a resource transformer or a filtered relocation fails. The input's root
license files (`LICENSE`, `LICENSE.txt`, `COPYING`, ...) must be the
candidate's, byte for byte.

`-DatagenBaseline` compares every generated recipe and loot table with a fresh
1.21.1 data run of the exact input. Provenance-bound `src/carried/resources`
outputs join that comparison and must also match the packaged JAR. Missing,
extra, changed, or colliding paths fail. The comparison permits the codec
format/default rules listed in `scripts/datagen_equivalence.py`; the AIR loot
entry rule additionally requires generated source equal to its reviewed native
codec template. An empty loot entry cannot replace the AIR entry's callbacks
and function chain.

Legacy item definitions use the native item registry when discovering and
baking their model dependencies. This retains 1.21.1's registered-item roots;
unused cuboid assets stay available to legitimate model references. Block-state
model slots that reach item-atlas textures receive unique blocks-atlas sprite
aliases through native `SingleFile` sources, with the original PNG and animation
metadata retained. The vanilla `cube_all` material rule makes 1.21.1's absent-slot
missing-sprite default explicit while preserving the model's geometry and particle.

The canonical build keeps the accepted 1.21.1 baseline's standard: compile,
jar/assemble, unit tests (`test`) and the runtime lanes. Source-format lint was
never part of it, so the same init script disables lint tasks, recognized only by
task type (Checkstyle, PMD, CodeNarc, SpotBugs, the licenser plugins'
`LicenseCheck`, Spotless's `SpotlessCheck`), and records each one's path and
type. The verifier accepts only those types, requires each to be `SKIPPED` in
the build log and lists them in the receipt (`excludedBuildTasks`) with the
reason "source-format lint is outside the accepted 1.21.1 baseline's build
standard".

`-BaselineArchiveRecord` (with its SHA-256) is the same init script's record of
the accepted 1.21.1 build's own Shadow archive. The record also says where the
resolved graph took each shadowed file from (project; module with its selected
version, selection reasons and every request with the declarations it is reached
from; or file dependency with its declaring configurations). The verifier
attributes both archives to their inputs, leaves out of the 1.21.1 archive the
entries only the game platform supplies (ModDevGradle's `modDev*`
declarations; the candidate archive may hold none) and requires every remaining
name difference to come from the mod project's own outputs, a project of the
build, or a shadowed module whose version changed for a platform-driven reason:
the candidate's version was the mod's own request, the 1.21.1 platform alone
requested the other version and conflict resolution selected it. The receipt
records the comparison (`baselineArchiveComparison`).

Dependency candidates (docs/PORT_CANDIDATES.md): a mod library runs the runner
as any target; a non-mod library runs it with `-LibraryGate`, which builds the
library and its own test mod (`scripts/library-gate.init.gradle`), checks the
library's linkage against its exact runtime classpath (`scripts/JarLinkage.java`)
and runs the lanes on the test mod with the library JAR pinned.
`scripts/port_catalog.py publish` then writes the candidate to a local Maven
repository and the port catalog, and `-PortCatalog` resolves dependents' required
runtime mods from it.
The included pristine-world ZIP and manifest are the original owned 1.21.1
fixture. Client tests upgrade a copy to the target version and verify the
source fixture remains unchanged. Real user saves are outside this adapter.

Existing runtime directories are preserved. Recycle an obsolete owned runtime
through the reviewed local recycle-only preflight before starting a fresh run.
The optional private sidecar retains its authenticated fail-closed gate; normal
public validation needs no private framework or account.
