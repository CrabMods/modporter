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

The client lane is being adapted to the 26.1.2 render/input/screenshot APIs.
It retains the four original checks: target-JAR identity, world readiness,
creative inventory rendering, and every occupied row with decoded icon evidence.
Client compilation and acceptance remain pending. Complete mod strict acceptance
also requires the target GameTest lane and saved-world evidence.

Use Java 25 and the project-owned public `mod-build.ps1` entrypoint. The server
source subset can be compiled with `gradle compileJava --project-prop
validationCompileLane=server`. When invoking the current server runner, set
`GRADLE_OPTS=-Dorg.gradle.project.validationCompileLane=server` for that command.
Copy a target template to ignored `target-local.properties` and fill the exact
JAR path/hash; use the original upstream source as `OriginalSourceRoot`.

The included pristine-world ZIP and manifest are the original owned 1.21.1
fixture. Client tests will upgrade a copy to the target version and verify the
source fixture remains unchanged. Real user saves are outside this adapter.

Existing runtime directories are preserved. Recycle an obsolete owned runtime
through the reviewed local recycle-only preflight before starting a fresh run.
The optional private sidecar retains its authenticated fail-closed gate; normal
public validation needs no private framework or account.
