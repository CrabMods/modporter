# Opt-In Multi-Hop Intermediate-Artifact Composition

ModPorter's default `port` command (`MigrationEngine`) executes **one registered single-hop edge** and refuses multi-edge routes. Multi-hop composition is exposed exclusively through the explicit opt-in **`modporter compose`** subcommand (`com.modporter.routes.MultiHopComposer`).

> **Verification boundary:** Passing multi-hop source composition proves deterministic intermediate handoff and provenance integrity. Runtime acceptance (compile, dedicated server boot/reopen, GameTest, and native client Strict validation) remains a separate target-version gate.

## Safety Invariants

1. **Adjacent registered edges only**: Every hop must be an exact registered edge in `routes/migrations.json` stepping across adjacent Minecraft releases on the version ladder (`|step(from) - step(to)| == 1`, matching `scripts/rules.py`). Edges skipping Minecraft versions, unregistered IDs, or `PLANNED` routes are refused.
2. **Explicit opt-in for experimental hops**: If any hop in the chain has status `EXPERIMENTAL`, `--experimental` is required.
3. **Acyclic chains only**: Repeated coordinates or edges are refused with `CYCLE_DETECTED`. Round-trips such as `forge@1.19.2 -> forge@1.20.1 -> forge@1.19.2` must be executed as two separate single-hop `modporter port` runs rather than a cyclic composition.
4. **Immutable source & isolated per-hop intermediates**: `--src` is never mutated. Every hop writes into its own isolated directory (`<intermediate-root>/hop-NN-<edge-id>/project`), and `--intermediate-root` must be new or empty so earlier hops are never overwritten.
5. **Upfront SDK lock validation**: Every hop whose rule pack declares `requiresSdkPair: true` must have a verified `modporter.sdk-pair.v1` entry in `--sdk-lock-map` **before Hop 1 starts**.
6. **Fail-closed execution**: If any hop produces blocking findings (`errorCount > 0`, `refusalCount > 0`, `skippedCount > 0`) or throws an exception, execution stops immediately before starting the next hop, `--out` is not created, prior intermediates are preserved, and a partial failure receipt (`status: "FAILED"`) is written.

## 1. Dry-Run Structured Planning (`--plan-json`)

Inspect an ordered multi-hop plan, its required SDK lock keys, loader/mapping/Java transitions, and any upfront refusal codes without touching `--src` or executing Hop 1:

```bash
./modporter-cli/modporter compose --plan-json \
  --from forge@1.16.5 --to neoforge@26.1.2 \
  --experimental \
  [--src ./my-mod] \
  [--edges edge1,edge2,...] \
  [--sdk-lock-map ./sdk-locks.json] \
  [--plan-out ./plan.json]
```

### Exit Codes

- `0`: Plan is structurally valid and every upfront requirement (experimental flag, source inspection, SDK lock map) passed (`executable: true`, `refusals: []`).
- `1`: One or more upfront refusals were recorded (`executable: false`). Complete valid `modporter.multihop-plan.v1` JSON is still emitted to `stdout` (and `--plan-out` if supplied), with a concise summary on `stderr`.
- `2`: CLI argument/usage error (for example conflicting flags).

### `modporter.multihop-plan.v1` Fields

| Field | Description |
| --- | --- |
| `schema` | `"modporter.multihop-plan.v1"` |
| `dryRun` | Always `true` |
| `executable` | `true` iff `hops.size >= 2` and `refusals` is empty |
| `resolvedFrom` / `resolvedTo` | Resolved endpoint coordinates (`loader@minecraft`) |
| `hops` | Ordered hops with `edgeId`, `from`, `to`, `routeStatus`, `validationProfile`, `rulePackRevisions`, `requiresSdkPair`, `sdkLockKey`, `sdkLockStatus`, `fromLoader`/`toLoader`/`crossLoader`, `fromMappingMode`/`toMappingMode`/`mappingChanged`, `fromJavaRelease`/`toJavaRelease`/`javaChanged` |
| `requiredSdkLockKeys` | Ordered list of `<route-id>` keys required in `--sdk-lock-map` |
| `loaderTransitions` | Per-hop loader transition summaries |
| `mappingTransitions` | Per-hop mapping mode transition summaries (`mcp-srg`, `mojang-mapped`, `yarn`, `unobfuscated`) |
| `javaTransitions` | Per-hop Java toolchain release transition summaries |
| `refusals` | Structured upfront refusal objects `{ "code", "message", "edgeId" }` |

### Upfront Refusal Codes (`MultiHopRefusalCode`)

- `IDENTICAL_ENDPOINTS` — source and target coordinates are identical
- `SINGLE_HOP_ONLY` — resolved chain has only 1 hop (use `modporter port`)
- `NO_REGISTERED_PATH` — no registered route chain connects the endpoints
- `UNREGISTERED_EDGE` — `--edges` contains an unknown route ID
- `DISCONTIGUOUS_CHAIN` — consecutive edges do not connect (`hop[i].to != hop[i+1].from`) or disagree with explicit `--from`/`--to`
- `VERSION_SKIP_REJECTED` — edge skips one or more Minecraft versions
- `CYCLE_DETECTED` — repeated coordinate or edge (including round-trips like `forge@1.19.2 -> forge@1.20.1 -> forge@1.19.2`)
- `PLANNED_EDGE_DISABLED` — chain includes a `PLANNED` (unimplemented) route
- `EXPERIMENTAL_FLAG_REQUIRED` — chain includes an `EXPERIMENTAL` route without `--experimental`
- `MISSING_SDK_LOCK_MAP` — one or more hops require `requiresSdkPair` and `--sdk-lock-map` was omitted
- `MISSING_SDK_LOCK_ENTRY` — `--sdk-lock-map` is missing a required `<route-id>` key
- `INVALID_SDK_LOCK` — SDK lock map JSON or a referenced `sdk.json` / JAR hash failed verification
- `UNEXPECTED_SDK_LOCK` — `--sdk-lock-map` supplied a lock for a route that does not consume `--sdk-lock`
- `SOURCE_INSPECTION_CONFLICT` — `--src` inspection failed or contradicted `--from`

## 2. Optional custom SDK lock map (`--sdk-lock-map`)

Supply a JSON object mapping exact registered `<route-id>` keys to their `modporter.sdk-pair.v1` lock files (relative paths resolve against the lock map's parent directory):

```json
{
  "forge-1.16.5-to-forge-1.18.2": "sdk-1165-1182/sdk.json",
  "forge-1.18.2-to-forge-1.19.2": "sdk-1182-1192/sdk.json",
  "forge-1.19.2-to-forge-1.20.1": "sdk-1192-1201/sdk.json"
}
```

- Routes with `requiresSdkPair: true` (legacy Forge chains, Forge 1.16.5–1.20.1 chains, and Fabric chains) must be present and valid before Hop 1 starts.
- Routes with `requiresSdkPair: false` (`forge-1.20.1-to-neoforge-1.21.1` and `neoforge-1.21.1-to-neoforge-26.1.2`) must **not** be given an entry in `--sdk-lock-map`.

## 3. Executing Multi-Hop Composition

Run the extracted ZIP launcher online to prepare each required SDK automatically.
The launcher supplies the ordered SDK map for a valid plan. Explicit maps take
precedence and are validated before the first hop. Dry-run planning only reports
requirements and never downloads missing inputs.

```bash
./modporter-cli/modporter compose \
  --src ./my-mod-1165 \
  --from forge@1.16.5 --to neoforge@26.1.2 \
  --intermediate-root ./work/my-mod-hops \
  --out ./my-mod-2612 \
  --experimental \
  --offline
```

Optional flags:
- `--edges <id1,id2,...>`: specify an explicit sequence of registered adjacent route IDs instead of shortest-path selection.
- `--receipt <path>`: override receipt path (defaults to `<intermediate-root>/multihop-receipt.json`).
- `--port-catalog <catalog.json>`: pinned local ModPorter dependency candidates (verified upfront for every hop's target).
- `--producer-jar <jar>`: legacy override for replaying older receipts. Leave it unset when using the ZIP launcher.

### Intermediate Directory Layout

```text
<intermediate-root>/
  hop-01-<edge-1>/
    project/
    report.md
    rule-report.json
  hop-02-<edge-2>/
    project/
    report.md
    rule-report.json
  ...
  multihop-receipt.json
```

## 4. Chained Provenance Receipt (`modporter.multihop-receipt.v1`) & Verification

Every completed (or fail-closed partial) run emits `modporter.multihop-receipt.v1` binding:
- `sourceDir` and `sourceInventorySha256` (deterministic compact UTF-8 JSON SHA-256 of sorted POSIX paths + raw file SHA-256, matching `ProjectCopy` exclusions on source)
- `producerVersion`, `producerSha256`, and `producerJarPath`
- `plannedEdges` and per-hop `hops[]` records: `hopIndex`, `edgeId`, `from`, `to`, `routeStatus`, `validationProfile`, `rulePackRevisions`, `sdkLockSha256`, `inputDir`, `outputDir`, `inputInventorySha256`, `outputInventorySha256`, `reportPath`, `reportSha256`, `ruleReportPath`, `ruleReportSha256`, `errorCount`, `refusalCount`, `skippedCount`, `changeCount`, `status`
- `finalOutputDir` and `finalOutputInventorySha256` (when `--out` is supplied and all hops pass)

### Verify with the ModPorter CLI

```bash
./modporter-cli/modporter compose \
  --verify-multihop-receipt ./work/my-mod-hops/multihop-receipt.json \
  --expected-producer-sha256 <64-hex-sha256>
```

### Verify with the Standalone Python Helper

```bash
python3 -B scripts/verify_multihop_receipt.py \
  ./work/my-mod-hops/multihop-receipt.json \
  --expected-producer-sha256 <64-hex-sha256>
```

Both verifiers use bit-for-bit identical directory inventory SHA-256 hashing and reject:
- tampered source, intermediate, final output, report, or producer JAR files
- broken chain links (`hop[i].outputInventorySha256 != hop[i+1].inputInventorySha256`)
- missing, extra, reordered, unregistered, or overlapping hops
- version-skipping edges or cyclic chains
- partial failure receipts (`status != "COMPLETED"`, non-zero `errorCount` / `refusalCount` / `skippedCount`)
- experimental hops without `allowExperimental: true` or missing/unexpected `sdkLockSha256`

## 5. Registered Multi-Hop Chains on `main`

| Chain | Hops | Required SDK Lock Keys | Key Transitions | Status |
| --- | --- | --- | --- | --- |
| `forge@1.7.10 -> forge@1.16.5` | 3 (`1.7.10->1.8.9->1.12.2->1.16.5`) | All 3 hops | `forge`, `mcp-srg`, Java `8` | Valid with automatic SDK setup and `--experimental` |
| `forge@1.16.5 -> neoforge@26.1.2` | 5 (`1.16.5->1.18.2->1.19.2->1.20.1->neo@1.21.1->neo@26.1.2`) | Hops 1–3 only (hops 4–5 none) | `mcp-srg -> mojang-mapped -> unobfuscated`; `forge -> neoforge`; Java `8 -> 17 -> 21 -> 25` | Valid with automatic SDK setup and `--experimental` |
| `fabric@1.20.1 -> fabric@26.1.2` | 2 (`1.20.1->1.21.1->26.1.2`) | Both hops | `fabric`, `yarn -> unobfuscated`, Java `17 -> 21 -> 25` | Valid with automatic SDK setup and `--experimental` |
| `forge@1.19.2 -> forge@1.20.1 -> forge@1.19.2` | 2 (round-trip) | Both hops | `forge`, `mojang-mapped`, Java `17` | **Refused (`CYCLE_DETECTED`)** — run as two single-hop `port` calls |
