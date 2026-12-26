# Multi-Hop CLI Contract Reference

This document defines the normative command-line interface, exit-code contract, refusal/diagnostic code catalogs, strict JAR archive policy, and Draft-2020-12 JSON Schema bindings for ModPorter's opt-in multi-hop composition and receipt verification commands.

> **Scope boundary:** Default single-hop `modporter port` (`MigrationEngine`) remains strictly single-edge and is unaffected by `compose` or `verify-receipt`. Passing multi-hop source composition validates intermediate handoff and chained provenance integrity; target compilation, dedicated server boot/reopen, GameTest, and native client Strict acceptance remain separate target-version runtime gates.

## 1. Commands

### 1.1 `modporter compose`

Opt-in multi-hop intermediate-artifact composition planner, executor, and receipt/bundle verifier.

| Option | Purpose |
| --- | --- |
| `--from <loader@mc\|auto>` | Source coordinate or `auto` inspection |
| `--to <loader@mc>` | Target coordinate for shortest registered adjacent chain |
| `--edges <id1,id2,...>` | Explicit comma-separated sequence of registered adjacent route IDs |
| `--src <dir>` | Source mod project directory (never mutated) |
| `--intermediate-root <dir>` | New or empty directory for isolated per-hop intermediate trees and reports |
| `--out <dir>` | Optional final output directory (created only if every hop passes) |
| `--receipt <file>` | Override output receipt path (default: `<intermediate-root>/multihop-receipt.json`) |
| `--sdk-lock-map <file>` | JSON object mapping `<route-id> -> <sdk-lock.json>` for SDK-locked hops |
| `--port-catalog <file>` | Pinned local ModPorter dependency candidates verified upfront per target |
| `--producer-jar <jar>` | Explicit producer JAR path when not running from the packaged shadow JAR |
| `--experimental` | Explicit opt-in required whenever any hop has status `EXPERIMENTAL` |
| `--offline` | Disable online dependency resolution |
| `--resolve-deps` / `--no-resolve-deps` | Toggle third-party dependency resolution (default: enabled) |
| `--add-tool-credit` | Append ModPorter credit to supported mod metadata |
| `--plan-json` | Emit dry-run `modporter.multihop-plan.v1` JSON without mutating `--src` or executing Hop 1 |
| `--explain-plan` | Emit deterministic dry-run `modporter.multihop-plan.v1` JSON with `routeId`, `componentStatus`, `adjacencyProof`, and upfront refusals |
| `--json` | Validate and emit structured JSON with `--explain-plan`, `--plan-json`, `--verify-receipt`, or `--verify-bundle` |
| `--plan-out <file>` | Also write the dry-run plan JSON to a file outside `--src` |
| `--verify-receipt <receipt.json>` | Dry-run verify a `modporter.multihop-receipt.v1` receipt with structured JSON diagnostics |
| `--verify-bundle <bundle.json>` | Dry-run verify a `modporter.multihop-bundle.v1` bundle and its strict replay provenance chain |
| `--verify-multihop-receipt <receipt.json>` | Text-summary dry-run receipt verifier |
| `--strict-replay-check` | Enforce complete Merkle chain, distinct hop raw logs, and pairwise non-overlapping trees |
| `--export-bundle <bundle.json>` | Verify with strict replay checks and export a `modporter.multihop-bundle.v1` manifest |
| `--expected-producer-sha256 <sha256>` | Require an exact producer JAR SHA-256 during verification |
| `--expected-sdk-lock <edge=sha256>` | Repeatable per-hop SDK lock SHA-256 pin for chain-reopen validation |
| `--expected-sdk-lock-map <file>` | JSON map `<route-id> -> <sdk-lock.json>` for chain-reopen validation |

### 1.2 `modporter verify-receipt`

Standalone single-JAR dry-run verifier for `modporter.multihop-receipt.v1` receipts and `modporter.multihop-bundle.v1` manifests (zero Python runtime required).

| Argument / Option | Purpose |
| --- | --- |
| `RECEIPT` (positional, optional) | Path to `modporter.multihop-receipt.v1` JSON file |
| `--receipt <file>` | Named alternative to positional `RECEIPT` (mutually exclusive with positional) |
| `--bundle <file>` | Verify a `modporter.multihop-bundle.v1` manifest and its linked receipt |
| `--export-bundle <file>` | Verify receipt with strict replay invariants and export a new bundle manifest |
| `--strict-replay-check` | Enforce complete Merkle chain, distinct hop raw reports, and pairwise non-overlapping trees |
| `--expected-producer-sha256 <sha256>` | Require an exact producer JAR SHA-256 |
| `--expected-sdk-lock <edge=sha256>` | Repeatable per-hop SDK lock SHA-256 pin |
| `--expected-sdk-lock-map <file>` | JSON map `<route-id> -> <sdk-lock.json>` for chain-reopen validation |
| `--json` | Structured `modporter.multihop-verification.v1` JSON output (default format) |

### 1.3 Standalone Python Parity Helper (`scripts/verify_multihop_receipt.py`)

Bit-for-bit compatible Python verifier supporting receipt verification, `--strict-replay-check`, `--export-bundle`, `--bundle`, `--validate-explain-plan`, `--validate-receipt-schema`, and `--validate-bundle-schema`.

## 2. Exit-Code Contract

Every multi-hop command enforces a deterministic three-value exit-code contract and guarantees **zero partial output writes on failure** (no `--intermediate-root` or `--out` directories created on plan refusal; no `--export-bundle` file created on verification failure; `--src` is never mutated).

| Exit Code | Meaning | Output Contract |
| --- | --- | --- |
| `0` | Success | Executable dry-run plan (`executable: true`, `refusals: []`), completed multi-hop composition (`status: "COMPLETED"`), verified receipt/bundle (`verified: true`, `diagnostics: []`), or valid schema check. |
| `1` | Semantic refusal or verification failure | Valid structured JSON is still emitted (`refusals[]` for plan refusal, `diagnostics[]` for verification failure, or partial `FAILED` receipt on mid-chain hop failure) with a concise `stderr` summary. |
| `2` | CLI argument or flag usage error | Emitted on missing required inputs, mutually exclusive flag combinations, malformed `--expected-sdk-lock` syntax, or invalid `--plan-out` placement. |

## 3. Draft-2020-12 JSON Schemas

All three wire formats enforce strict `additionalProperties: false` at both root and nested object levels in both Kotlin and Python validators.

| Schema Identifier | File Path | Validated By |
| --- | --- | --- |
| `modporter.multihop-plan.v1` | `docs/schemas/multihop-plan.v1.schema.json` | `MultiHopComposer.validatePlanJsonSchema` / `scripts/verify_multihop_receipt.py --validate-explain-plan` |
| `modporter.multihop-receipt.v1` | `docs/schemas/multihop-receipt.v1.schema.json` | `MultiHopComposer.validateReceiptJsonSchema` / `scripts/verify_multihop_receipt.py --validate-receipt-schema` |
| `modporter.multihop-bundle.v1` | `docs/schemas/multihop-bundle.v1.schema.json` | `MultiHopComposer.validateBundleJsonSchema` / `scripts/verify_multihop_receipt.py --validate-bundle-schema` |

## 4. Upfront Plan Refusal Codes (`MultiHopRefusalCode`)

Every refusal code emitted by `compose --plan-json` / `compose --explain-plan --json` maps 1:1 to `com.modporter.routes.MultiHopRefusalCode`:

| Code | Trigger Condition |
| --- | --- |
| `IDENTICAL_ENDPOINTS` | Requested source and target coordinates are identical. |
| `SINGLE_HOP_ONLY` | Resolved route contains only one hop; use standard single-hop `modporter port`. |
| `NO_REGISTERED_PATH` | No registered chain of edges connects the requested source and target coordinates. |
| `UNREGISTERED_EDGE` | `--edges` references a route ID absent from the registered route catalog. |
| `DISCONTIGUOUS_CHAIN` | Consecutive edges do not connect (`hop[i].to != hop[i+1].from`) or disagree with explicit `--from`/`--to`. |
| `VERSION_SKIP_REJECTED` | An edge skips one or more Minecraft ladder steps and is not a same-version cross-loader transition. |
| `CYCLE_DETECTED` | The planned chain repeats a coordinate or edge ID (including round-trips). |
| `PLANNED_EDGE_DISABLED` | The chain includes a `PLANNED` route or a route with no implemented rule packs. |
| `EXPERIMENTAL_FLAG_REQUIRED` | The chain includes an `EXPERIMENTAL` edge without `--experimental`. |
| `MISSING_SDK_LOCK_MAP` | One or more hops require `requiresSdkPair: true` and `--sdk-lock-map` was omitted. |
| `MISSING_SDK_LOCK_ENTRY` | `--sdk-lock-map` omits a required `<route-id>` key for an SDK-locked hop. |
| `INVALID_SDK_LOCK` | `--sdk-lock-map` JSON or a referenced `modporter.sdk-pair.v1` lock/archive failed verification. |
| `UNEXPECTED_SDK_LOCK` | `--sdk-lock-map` supplied an entry for an edge whose rule packs do not consume `--sdk-lock`. |
| `SOURCE_INSPECTION_CONFLICT` | `--src` platform inspection failed or contradicted explicit `--from` / first edge source. |

## 5. Receipt & Bundle Verification Diagnostic Codes (`MultiHopVerificationErrorCode`)

Every diagnostic code emitted by `verify-receipt` / `compose --verify-receipt` / `compose --verify-bundle` maps 1:1 to `com.modporter.routes.MultiHopVerificationErrorCode`:

| Code | Trigger Condition |
| --- | --- |
| `RECEIPT_NOT_FOUND_OR_SYMLINK` | Receipt or bundle path does not exist, is not a regular file, or is a symbolic link when required to be a regular file. |
| `MALFORMED_RECEIPT_JSON` | Receipt or bundle JSON failed strict parsing or violated `additionalProperties: false` schema structure. |
| `UNSUPPORTED_SCHEMA` | `schema` or `receiptSchema` does not match `modporter.multihop-receipt.v1` / `modporter.multihop-bundle.v1`. |
| `INCOMPLETE_OR_FAILED_RECEIPT` | Receipt status is not `COMPLETED`, or a hop recorded non-zero `errorCount`, `refusalCount`, `skippedCount`, or `FAILED` status. |
| `PRODUCER_MISMATCH` | Recorded or on-disk producer JAR SHA-256 disagrees with `--expected-producer-sha256` or per-hop producer binding. |
| `SDK_LOCK_MISMATCH` | Recorded, on-disk, or expected per-hop SDK lock SHA-256 disagrees, or an SDK lock is missing/unexpected for the edge. |
| `PATH_TRAVERSAL_OR_ESCAPE` | A receipt or bundle path traverses outside `intermediateRoot`, overlaps `sourceDir`/`finalOutputDir`, or contains control characters. |
| `SYMLINK_REFUSED` | A symbolic link or junction was encountered in a receipt, bundle, directory, file, or inventory walk. |
| `MISSING_OR_EMPTY_DIRECTORY` | Required `sourceDir`, `intermediateRoot`, hop input/output directory, or `finalOutputDir` is missing or empty. |
| `DUPLICATE_OR_FORKED_HOP` | Duplicate `hopIndex`, duplicate `edgeId`, duplicate `plannedEdges`, or reused hop input/output directory detected. |
| `BROKEN_CHAIN_LINK` | Missing/extra hops, mismatched `inputDir`, or `hop[i].outputInventorySha256 != hop[i+1].inputInventorySha256`. |
| `PROVENANCE_CHAIN_INVALID` | Missing, out-of-order, or mismatched `previousHopProvenanceSha256`, `hopProvenanceSha256`, or domain-separated `merkleRootSha256`. |
| `TAMPERED_INVENTORY` | On-disk SHA-256 directory inventory of `sourceDir`, any hop output, or `finalOutputDir` disagrees with the receipt. |
| `TAMPERED_ARTIFACT` | On-disk report, rule report, bundle digest, strict replay log isolation, or producer JAR archive integrity failed verification. |
| `INVALID_ROUTE_OR_LADDER` | Receipt references an unregistered/disabled edge, non-adjacent ladder skip, cycle, identical endpoints, or unapproved experimental edge. |
| `VERIFICATION_FAILED` | Catch-all fail-closed verification error when an underlying invariant raises an unclassified validation exception. |

## 6. Strict ZIP/JAR Entry-Ambiguity Policy

Producer JARs and verified archive payloads follow the `scripts/strict_artifacts.py::runtime_payload` contract identically across Kotlin (`MultiHopComposer.validateJarArchiveStrict` / `MultiHopComposer.computeJarRuntimePayloadSha256`) and Python (`scripts/verify_multihop_receipt.py::validate_jar_archive_strict` / `compute_jar_runtime_payload_sha256`):

- **Signed archives** (`META-INF/*.SF`, `META-INF/*.RSA`, `META-INF/*.DSA`, `META-INF/*.EC`, or `META-INF/SIG-*`) preserve exact raw byte identity (`sha256(path)`), so repacking changes the runtime payload digest.
- **Unsigned archives** bind every non-directory entry's SHA-256 in codepoint-sorted compact UTF-8 JSON independently of ZIP timestamps and compression metadata.
- **Fail-closed refusals** (applied to all archives, including signed archives): duplicate file entries, `..` path traversal segments, backslash (`\`) separators, absolute paths (`/foo`), non-canonical POSIX paths (`./`, `//`, `/.`, `.`), encrypted entries (`general_purpose_bit_flag & 1`), symbolic-link paths, corrupt ZIP central directories, and empty or directory-only JARs.
