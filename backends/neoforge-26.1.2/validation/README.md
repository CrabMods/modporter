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
with the candidate absent; other warnings and errors fail the lane.

The GameTest lane runs a real native GameTest server and checks both its exit
and JUnit XML report. For inputs without upstream GameTests, it preserves the
old strict gate's one-test smoke boundary. Inputs containing upstream GameTests
are refused by this fallback until their actual tests are adapted.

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

The included pristine-world ZIP and manifest are the original owned 1.21.1
fixture. Client tests upgrade a copy to the target version and verify the
source fixture remains unchanged. Real user saves are outside this adapter.

Existing runtime directories are preserved. Recycle an obsolete owned runtime
through the reviewed local recycle-only preflight before starting a fresh run.
The optional private sidecar retains its authenticated fail-closed gate; normal
public validation needs no private framework or account.
