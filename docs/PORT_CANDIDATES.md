# Generated port candidates

Our generated ports can serve as source fixtures and dependency candidates when
an original-author target artifact is unavailable. They retain their upstream
identity, attribution and license. The migration report identifies the ModPorter
origin. Mod repositories and public references use the CrabMods organization.

A generated NeoForge 1.21.1 source project is a normal input to the planned
1.21.1 -> 26.1.2 route. It does not require a special source marker. Source and
artifact validation must still identify their exact revisions and bytes.

## Local dependency catalog

Pass `--port-catalog /path/to/ports-current.json` to `plan`, `port`, or `analyze`.
Entries are explicit replacements for an exact `group:artifact` on one exact
target platform. Omit entries when using the normal upstream resolver.

The example below is a template; replace each template value with the actual
candidate and current receipt. Keep machine-specific catalogs and Maven files
outside tracked mapping resources, for example in an ignored local sidecar.

```json
{
  "schemaVersion": 1,
  "candidates": [
    {
      "sourceModule": "com.example:example-forge",
      "targetPlatform": "neoforge@1.21.1",
      "coordinate": "org.crabmods:example-modporter-port:1.0.0",
      "repository": "maven",
      "sha256": "<64 hexadecimal characters>",
      "upstreamUrl": "https://github.com/example/example",
      "sourceRevision": "<full upstream source commit>",
      "license": "<upstream SPDX identifier or license reference>",
      "packagePrefixes": ["example.mod."],
      "validationReceipt": "evidence/current.json",
      "validationReceiptSha256": "<64 hexadecimal characters>",
      "producer": "ModPorter",
      "transitive": true
    }
  ]
}
```

`repository` and `validationReceipt` resolve relative to the catalog file, or may
be absolute local paths. The JAR must be at the coordinate's standard Maven path,
for example `maven/org/crabmods/example-modporter-port/1.0.0/example-modporter-port-1.0.0.jar`.
The Maven repository must also contain the corresponding POM for normal Gradle
resolution, with the candidate's actual dependencies.

The resolver checks the selected JAR and receipt hashes before copying a project
and at dependency resolution. It preserves the source declaration's configuration;
`transitive` is an explicit candidate policy. Duplicate module/platform entries,
wrong hashes, missing files and another platform's mapping catalog are refused.
A pin does not match a similarly named module or another Minecraft version.

The receipt is preserved and hash-bound as provenance. The catalog loader does
not interpret arbitrary receipt contents as a server/client/GameTest pass.
Native acceptance must come from the corresponding artifact-specific gate.
Do not label a 1.21.1 JAR as 26.1.2: generate, build and validate the new target
before adding its own target entry.

## NeoForge 26.1.2 candidates

The validation project of `backends/neoforge-1.21.1-to-neoforge-26.1.2` gives each candidate its
artifact-specific gate, publishes it and resolves it for dependents:

- A mod library (for example MMLib, `mysterious_mountain_lib`) goes through
  `validation/scripts/Invoke-RouteCandidate.ps1` like any target. Its receipt is
  the sealed `acceptance.json` (`modporter.neo2612-candidate-strict-checkpoint.v1`).
- A non-mod library (for example Registrate) runs the same runner with
  `-LibraryGate`. The lanes run its own test mod (`src/test` with
  `META-INF/neoforge.mods.toml`) with the exact library JAR pinned on the runtime
  classpath, and `JarLinkage.java` resolves every class, field and method the
  library's bytecode links against its exact 26.1.2 runtime classpath. The
  receipt is `modporter.neo2612-library-gate.v1` (`scripts/verify_library_gate.py`);
  its `proves` and `doesNotProve` lists state the scope.
- `validation/scripts/port_catalog.py publish` takes the built JAR and that
  receipt and writes the Maven layout (JAR, POM with the actual dependencies,
  checksums, the copied receipt) and the catalog entry. It refuses a receipt that
  did not pass for exactly this JAR on this platform, a second pin for the same
  module and platform without `--supersede`, an existing coordinate or file with
  other bytes, an abbreviated provenance commit, and a missing license.
  Attribution comes from the input's provenance files; the POM names CrabMods as
  the publishing organization and the upstream repository and commit as its SCM.
- `Invoke-RouteCandidate.ps1 -PortCatalog <catalog>` resolves a dependent's
  required runtime mods: mods its own JAR provides (including jar-in-jar mods)
  need nothing, every other one must come from exactly one verified candidate
  (plus its POM dependencies when `transitive`). The lanes put each candidate on
  the runtime classpath as `file:<jar>#sha256=<hex>`; the acceptance verifier
  requires every mod of a pinned JAR to be loaded by FML from exactly that JAR.

## Lifecycle

1. Generate a port from a pinned source revision.
2. Build it and retain the current artifact-specific validation receipt.
3. Publish it to a local Maven repository with its actual POM/dependencies.
4. Add an exact target entry, SHA-256 hashes, attribution and package ownership.
5. Use the catalog for dependents, then validate their exact generated artifacts.

Keep current pins, necessary source fixtures and current evidence. Recycle
superseded intermediate trees using the reviewed cleanup helper; avoid retaining
every generation round.

### NeoForge 26.1.2 to 1.21.1: developer build boundary

An offline Gradle success and a JAR with any class are not proof that the translated
mod was packaged. This check covers only a single-root Java 21 project with
`src/main/java` and `src/main/resources/META-INF/neoforge.mods.toml`.
The developer build records the translated TOML, top-level Java declarations
and each JavaFML entrypoint's
physical distribution **before** running Gradle. It checks the resulting archive
against that proposal, requiring a single byte-identical metadata file with
no directory or descendant at its path. No archive file may also name
an explicit or implicit directory, in either entry order. It checks the top-level class
names, Java nest ownership, visible
`@Mod` IDs and the single public constructor's distinct supported injections.
It preserves a client-only declaration as client-only, not evidence of server load.
Unexpected generated classes, archive aliases, multi-release layouts and additional
source roots outside this contract require their own evidence. They are not a
reason to strip code, rewrite loader metadata or pick a convenient sibling JAR.

This is a structural check. **Separately**, for the trusted offline direct
Java 21 build (pinned Gradle 8.14.4), require output identity before recording
`BUILT_NOT_STRICT`. Two observation tasks do not request compilation or
packaging, attach production task actions, disable caches or replace the
requested build. Only the native `:build` task is requested.
Before attaching observers, require that `:build` owns `:jar` directly or
through `:assemble`, and that `:jar` owns `:compileJava` directly or through
`:classes`. Never impose a hard ordering between production tasks. For a
valid observation, the first finalizer must run after `:compileJava` and
before `:jar`; the second checks the selected archive after `:build`.
The developer invocation and evidence are recorded in
`.modporter/h1-developer-receipt.txt`:

- `h1-java-origin.tsv` records the main input and output files, SHA-256s,
  task result and actual source-set output directory. No fixed class directory
  is assumed. The input set must match the translation recorded before Gradle.
- `h1-java-archive.tsv` binds that observation to the final producer path and
  SHA-256. Compare every primary class and its bytes one-to-one, including
  nested classes, and recheck the inputs, outputs and JAR. An approved
  Jar-in-Jar library is checked by its own carrier contract.
- `EXECUTED`, `CURRENT` (up-to-date) and `CACHE` (restored) are distinct.
  The latter two are not fresh compilation. JAR naming, JavaFML ownership,
  even a matching outer digest alone do not replace these checks.

A successful native build without the observations or matching bytes remains
`JAR_UNBOUND_NOT_BUILT` in the developer lane (no published candidate or
next-hop input). A real nonzero Gradle exit remains a build failure. Unproven
graphs such as mixed class outputs, custom compile/archive actions, shading,
reobfuscation, isolated projects or configuration-cache execution require their
own producer proof. Do not disable configuration caching just to obtain a
passing observation. Observer names in use or missing ordinary source sets
do not select project-defined observer tasks. If producer-specific preflight
cannot prepare a fresh observation (including a stale evidence path), run
the native build once without it and refuse the candidate. Core source,
wrapper, staging and reserved developer log/receipt checks still apply before
any execution.

This binds the outputs of a trusted build, not arbitrary scripts, toolchain
internals, cache provenance, or an independent recompilation. Neither check
proves semantic equivalence, linkage or behavior. `BUILT_NOT_STRICT` is not
a launch, a Linux receipt or permission to substitute an upstream artifact
for the real first hop.
