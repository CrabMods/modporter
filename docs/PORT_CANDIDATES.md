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

## Lifecycle

1. Generate a port from a pinned source revision.
2. Build it and retain the current artifact-specific validation receipt.
3. Publish it to a local Maven repository with its actual POM/dependencies.
4. Add an exact target entry, SHA-256 hashes, attribution and package ownership.
5. Use the catalog for dependents, then validate their exact generated artifacts.

Keep current pins, necessary source fixtures and current evidence. Recycle
superseded intermediate trees using the reviewed cleanup helper; avoid retaining
every generation round.
