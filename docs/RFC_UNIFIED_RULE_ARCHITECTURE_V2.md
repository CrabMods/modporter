# RFC: Unified ModPorter Rule Architecture v2 (`unified-v2`)

**Status**: Additive Architecture Specification (Phase 2)  
**Baseline**: `main` (`e98de8eb9`) · Builds on [ARCHITECTURE.md](ARCHITECTURE.md), [RFC_BIDIRECTIONAL_RULES.zh-CN.md](RFC_BIDIRECTIONAL_RULES.zh-CN.md), and [docs/rules/README.md](rules/README.md)

## 1. Motivation and Non-Negotiable Invariants

ModPorter currently hosts 11 registered directed routes spanning three loader families (**Forge** `1.7.10`–`1.20.1`, **NeoForge** `1.21.1`–`26.1.2`, and **Fabric** `1.20.1`–`26.1.2`) and multiple isolated AST frontends (JavaParser `3.26.4`, relocated JavaParser `3.28.2`, and Fabric Yarn/Loom resolvers). Phase 1 (`scripts/rules.py`, `docs/rules/pipelines/`, `docs/rules/contracts/`) introduced read-only rule inventories and bidirectional contracts without touching execution.

**Unified Rule Architecture v2 (`unified-v2`)** adds a canonical, declarative, schema-checked rule layer inside `:engine` (`com.modporter.rules.unified`) and extends the Python catalog tools (`scripts/rules.py`, `rule_inventory.py`, `rule_contracts.py`) with `"unified-v2"` validation and contract-to-rule-table drift checking.

Every component of `unified-v2` obeys six non-negotiable invariants:

1. **Strictly Additive — Zero Breaking Changes**: Existing `Pass`, `ProjectScopedPass`, `PlannedChangesAwarePass`, `OutcomeGatePass`, `RulePackProvider`, `RulePacks`, `MigrationEngine`, `Pipeline`, `--rule-report`, and all 11 backend `component.json` descriptors remain untouched and binary/source-compatible.
2. **Strict Mode Preserved**: Native runtime acceptance gates (Dedicated Server Boot #1 / Boot #2, world content probes, GameTests, diagnostic log audits, and Windows Client Strict) remain authoritative. A passing `unified-v2` unit check or catalog review never grants runtime acceptance.
3. **Zero Fallback**: Rules never guess defaults, never retry with a weaker pattern when a guard fails, and never silently degrade. Historical `legacy-enchantment-post-hurt` remains isolated as read-only debt and cannot be extended via `unified-v2`.
4. **Three-Valued Resolution (`MATCH` / `UNRELATED` / `REJECT`)**:
   - `MATCH`: Resolved owner and symbol match AND every declared guard holds AND target SDK proof is present.
   - `UNRELATED`: Confirmed to belong to an unrelated owner/symbol; left untouched.
   - `REJECT(RefusalCode, reason)`: Relevant or unresolved/ambiguous input lacking required proof. Unknown ownership is **never** treated as `UNRELATED`.
5. **Single-Writer Exclusivity (No Last-Writer-Wins)**:
   - Table-level: Duplicate JSON keys, duplicate rule IDs, duplicate source signatures, and colliding target signatures fail closed at load time.
   - Plan-level: Multiple rules matching the same candidate, overlapping AST spans in the same file, or multiple edits targeting the same emitted output path fail closed with `CONFLICTING_RULE` before any file is written.
6. **Loader & Frontend Isolation**: `:engine` (`com.modporter.rules.unified`) carries zero dependency on JavaParser, Javassist, ForgeGradle, ModDevGradle, or Fabric Loom. Each backend retains its own isolated AST frontend and SDK classpath solver behind `SymbolResolverAdapter`.

## 2. Canonical JSON Schema (`modporter.unified-rules.v2`)

A `unified-v2` rule table is a versioned JSON document strictly validated by both Kotlin (`UnifiedRuleLoader`) and Python (`rule_inventory.validate_unified_v2`). Unknown fields and duplicate JSON keys are hard errors (`CORRUPT_TABLE`).

### 2.1 Top-Level `UnifiedRuleSet`

| Field | Type | Required | Constraints |
| --- | --- | --- | --- |
| `schema` | `string` | Yes | Must equal `"modporter.unified-rules.v2"` |
| `schemaVersion` | `int` | Yes | Must equal `2` |
| `id` | `string` | Yes | Non-blank unique rule-set identifier |
| `routeId` | `string` | Yes | Exact registered route ID (e.g. `forge-1.7.10-to-forge-1.8.9`) |
| `from` | `string` | Yes | Exact `PlatformCoordinate` (e.g. `forge@1.7.10`) |
| `to` | `string` | Yes | Exact `PlatformCoordinate` distinct from `from` |
| `packId` | `string` | Yes | Owning rule pack ID from `component.json` |
| `rules` | `UnifiedRule[]` | Yes | Non-empty ordered list; every `rule.id` unique |

### 2.2 `UnifiedRule`

| Field | Type | Required | Constraints |
| --- | --- | --- | --- |
| `id` | `string` | Yes | Non-blank, unique within rule set; reported as `Change.ruleId` and `RuleRefusal.ruleId` |
| `contractId` | `string?` | No | Optional link to `docs/rules/contracts/<contractId>.json` |
| `kind` | `RuleKind` | Yes | `TYPE_RENAME`, `MEMBER_RENAME`, `CALL_APPEND_LITERAL`, `CALL_REMOVE_LITERAL`, `CALL_REWRITE`, `METADATA_MAPPING`, `RESOURCE_FORMAT`, `CUSTOM_AST` |
| `reversibility` | `Reversibility` | Yes | `EXACT`, `GUARDED`, `PAIRED`, `ONE_WAY`, `UNKNOWN` |
| `priority` | `int` | No (default `0`) | Deterministic tie-breaker; rules execute in `(priority, id)` order |
| `confidence` | `Confidence` | No (default `HIGH`) | `HIGH`, `MEDIUM`, or `LOW` |
| `source` | `SymbolRef` | Yes | Primary source symbol (`owner`, optional `member`, `parameters`, `returnType`, `namespace`, `wildcard`) |
| `additionalSources` | `SymbolRef[]` | No (default `[]`) | Non-empty only for `ONE_WAY` many-to-one merges (e.g. `Tier` + `Tiers` -> `ToolMaterial`) |
| `target` | `SymbolRef?` | Kind-dependent | Required for `TYPE_RENAME`, `MEMBER_RENAME`, `CALL_APPEND_LITERAL`, `CALL_REMOVE_LITERAL` |
| `literal` | `LiteralValue?` | Kind-dependent | Required (`type`, `value`) for `CALL_APPEND_LITERAL` and `CALL_REMOVE_LITERAL` |
| `rewriteTemplate` | `string?` | Kind-dependent | Required non-blank for `CALL_REWRITE`; optional for `METADATA_MAPPING`, `RESOURCE_FORMAT`, `CUSTOM_AST` |
| `guards` | `GuardType[]` | Yes | Non-empty unique guard list; AST code rules require `RESOLVED_OWNER` and `TARGET_SDK` |
| `refusalPolicies` | `Map<RefusalCode, string>` | Yes | Non-empty map with non-blank refusal messages; must cover mandatory codes per kind |
| `reverseRuleId` | `string?` | No | Explicit paired inverse rule ID when `reversibility == PAIRED` |
| `reverseRefusalReason` | `string?` | Conditional | Required non-blank when `reversibility` is `ONE_WAY` or `UNKNOWN` |
| `evidence` | `EvidenceRef[]` | Yes | Non-empty provenance references (`kind`, repo-relative `location`, optional lowercase 64-hex `sha256`, optional `note`) |
| `description` | `string` | Yes | Non-blank change description emitted into `Change.description` |

### 2.3 Canonical Guard and Refusal Taxonomies

**`GuardType`** (wire-aligned with `scripts/rule_contracts.py`):
- `RESOLVED_OWNER` (`resolved-owner`)
- `TARGET_SDK` (`target-sdk`)
- `TYPE_REFERENCE_ONLY` (`type-reference-only`)
- `SHARED_ENUM_DOMAIN` (`shared-enum-domain`)
- `SOURCE_NAMESPACE` (`source-namespace`)
- `LOADER_API` (`loader-api`)
- `EXACT_OVERLOAD` (`exact-overload`)
- `ORDINARY_PARAMETER` (`ordinary-parameter`)
- `PRESERVE_EVALUATION` (`preserve-evaluation`)
- `PRESERVE_COMMENTS` (`preserve-comments`)
- `EXACT_TRAILING_LITERAL` (`exact-trailing-literal`)
- `NON_NULL_RECEIVER` (`non-null-receiver`)
- `GENERATED_PROVENANCE` (`generated-provenance`)

**`RefusalCode`**:
- `SHADOWED_OWNER`: Local class, parameter, field, or conflicting import shadows the source/target API owner, or owner resolution failed.
- `MISSING_TARGET_SDK`: Target symbol is absent from the pinned target SDK or target classpath proof is missing.
- `AMBIGUOUS_TARGET`: Multiple source symbols merge to the same target without an explicit `ONE_WAY` merge declaration, or inverse mapping is non-unique.
- `NON_LOSSLESS_FEATURE`: Source construct carries semantics (e.g., removed enum constant, generated compat helper target, non-empty default) without a proven lossless target equivalent.
- `UNSUPPORTED_LOADER_API`: Loader-specific API (e.g., removed FML interface, unmapped wildcard package, cross-loader hook) has no approved target equivalent.
- `EVALUATION_ORDER_UNSAFE`: Rewrite would change argument evaluation count, side-effect order, or drop comments/lexemes.
- `CONFLICTING_RULE`: Duplicate rule ID, competing rules on the same source symbol/AST span, or colliding emitted output paths.
- `CORRUPT_TABLE`: Schema violation, unknown JSON field, duplicate JSON key, missing required guard/refusal policy, empty refusal reason, or invalid provenance digest.

## 3. Engine Architecture (`com.modporter.rules.unified`)

```text
UnifiedRuleSet (JSON v2)
        │
        ▼  UnifiedRuleLoader.load / validate (strict schema + collision rejection)
Validated UnifiedRuleSet
        │
        ▼  UnifiedRulePlanner.plan(projectDir, ruleSet, resolver)
        │    1. Deterministic rule sort: (priority, id)
        │    2. Backend SymbolResolverAdapter.discoverCandidates + resolve
        │    3. Independent guard, shadowed-owner & target-SDK verification
        │    4. Single-writer conflict check (candidate, AST span, outputPath)
        ▼
UnifiedPlan (ordered edits + refusals + registeredRuleIds)
        │
        ▼  UnifiedRulePassAdapter (implements Pass, zero breaking change)
             - analyze(): zero disk writes; emits RuleExecution + PassResult
             - apply():   if ANY refusal/conflict -> zero disk writes (fail closed)
                          otherwise invokes UnifiedRuleExecutor callback
```

### 3.1 `SymbolResolverAdapter` Boundary

Backends implement `SymbolResolverAdapter` using their own isolated parser and SDK index:
- `discoverCandidates(projectDir, ruleSet)` yields `ResolutionCandidate` items carrying exact `SourceLocation(file, line, column, startOffset, endOffset, nodeKey)`, `beforeText`, `observedSymbol`, and optional `outputPath`.
- `resolve(candidate, rule)` returns `ResolutionStatus.Match`, `ResolutionStatus.Unrelated`, or `ResolutionStatus.Reject(code, reason)`.
- `isTargetSdkSymbolAvailable(target)` verifies target SDK presence without leaking SDK/classpath internals into `:engine`.

Even when `resolve` returns `Match`, `UnifiedRulePlanner` independently re-checks shadowed-owner flags, target SDK availability when `TARGET_SDK` is required, and complete satisfaction of every guard in `rule.guards`. A resolver cannot silently downgrade a missing guard into a match.

### 3.2 Transactional `Pass` Integration

`UnifiedRulePassAdapter` implements `com.modporter.core.pipeline.Pass` directly:
- Exposes every `UnifiedRule.id` through `Pass.registeredRuleIds`.
- Scopes `isApplicable(projectDir, context)` strictly to `(routeId, from, to)` so mismatched routes never execute the rule set.
- Records every accepted match and every refusal through `RuleExecution.match(...)` -> `RuleExecution.recordIn(PassResult)`, keeping `--rule-report` accounting exact and ensuring `fallbacks` stays empty.
- Enforces transactional fail-closed `apply(projectDir)`: if `plan.hasBlockingFindings` is true (any refusal or single-writer conflict), `UnifiedRuleExecutor` is never invoked and no file on disk is modified.

## 4. Reversibility and Bidirectional Projection

Rules remain declarative and bidirectional where mathematically justified, while executable routes remain strictly directed:

| `Reversibility` | Projection Behavior (`projectReverse()`) | Executable Route Effect |
| --- | --- | --- |
| `EXACT` | Bijective inverse rule (`source <-> target`, `CALL_APPEND_LITERAL <-> CALL_REMOVE_LITERAL`) | None until a target backend explicitly adopts and tests it |
| `GUARDED` | Inverse rule with explicit reverse guards (e.g. `EXACT_TRAILING_LITERAL`, `PRESERVE_EVALUATION`, `PRESERVE_COMMENTS`) | None; round-trip domain is intersection of forward and reverse domains |
| `PAIRED` | Returns `PairedRequired(reverseRuleId)` pointing to a dedicated reverse rule | Both directions share constraints and tests; implementations stay local |
| `ONE_WAY` | Returns `Refused(AMBIGUOUS_TARGET or NON_LOSSLESS_FEATURE, reverseRefusalReason)` | Never generates an inverse target |
| `UNKNOWN` | Returns `Refused(NON_LOSSLESS_FEATURE, reverseRefusalReason)` | Inventory/review only |

`UnifiedRuleSet.projectReverse()` rejects any rule set whose reversible rules collide onto the same reverse source signature (`AMBIGUOUS_TARGET`).

## 5. Catalog Integration and Contract-to-Rule-Table Drift Checker

The Python catalog layer (`scripts/rules.py`, `scripts/rule_inventory.py`, `scripts/rule_contracts.py`) adds first-class `"unified-v2"` support alongside existing legacy formats (`dsl`, `mapping`, `index`, `type-pairs`, `class-names`, `api`, `text`):

1. **Inventory Role `"unified-v2"`**: Pipelines declaring `"table.json": "unified-v2"` in `docs/rules/pipelines/<route>.json` are parsed with duplicate-key rejection, strict schema v2 validation, and many-to-many relation indexing.
2. **Contract-to-Rule-Table Drift Checker (`rules.py check` and `rules.py drift`)**:
   - Verifies every contract in `docs/rules/contracts/*.json` matches its live backend table (target symbol, overload parameters, appended literal, absence of new target collisions or unaccounted constraints).
   - Verifies every `unified-v2` rule referencing a `contractId` aligns with the contract's route/reverse route, endpoints, symbols, literals, reversibility, mandatory guards (no guard weakening), and mandatory refusal policies.
   - Detects cross-table drift whenever a route carries both a legacy table and a `unified-v2` table covering the same source symbol or contract.
   - Verifies reversible `unified-v2` rules have collision-free inverse projections.

All 11 existing pipelines continue passing `python3 -B scripts/rules.py check` with zero edits to existing backend descriptors.

## 6. Incremental Migration Path Across Forge, NeoForge, and Fabric

Migration proceeds incrementally per rule family and per backend without freezing parallel development:

| Stage | Scope | Authority | Verification Gate |
| --- | --- | --- | --- |
| **Stage 0 (Existing)** | Read-only inventory + shared contracts (`docs/rules/`) | Existing backend passes | `rules.py check`, `test_rule_catalog.py` |
| **Stage 1 (This RFC)** | Additive `:engine` `com.modporter.rules.unified` + `"unified-v2"` catalog & drift checker | Existing backend passes | JUnit suite + Python suite + `:shadowJar` + `:componentZip` |
| **Stage 2 (Shadow Pilot)** | Extract declarative `UnifiedRuleSet` from an untouched backend (starting with `forge-1.7.10-to-forge-1.8.9`) and run `UnifiedRulePassAdapter` in read-only shadow mode | Original backend pass remains sole writer | Zero output drift, identical change spans & refusal outcomes |
| **Stage 3 (Opt-In Cutover)** | Backend explicitly delegates a proven mutually-exclusive rule subset to `UnifiedRulePassAdapter` while keeping direction-specific passes intact | Split explicitly; single-writer verified | Backend JUnit + `rules.py check` + native Strict gates (Server Boot #1/#2, GameTests, Windows Client Strict) |
| **Stage 4 (Cross-Loader Reuse)** | Share vanilla semantic contracts across Forge, NeoForge, and Fabric while binding each loader's namespace (`mcp-srg`, `mojang-mapped`, `yarn`, `unobfuscated`) and AST adapter locally | Each backend owns its `component.json`, parser, SDK lock, and Strict evidence | Independent per-route Strict gates; no cross-loader assumption of acceptance |

### Loader-Specific Adapter Expectations

- **Forge (`1.7.10`–`1.20.1`)**: Uses JavaParser `3.26.4` + pinned Forge SDK lock (`mcp-srg` / `mojang-mapped`). Retains `LegacyApiRules`, `Forge1710To189FmlPass`, and existing structural passes until individually proven by shadow equivalence.
- **NeoForge (`1.21.1`–`26.1.2`)**: Uses relocated JavaParser `3.28.2` + source Gradle classpath snapshot (`mojang-mapped` / `unobfuscated`). Keeps `api-types.json` provenance and generated helper boundaries strict (`com.modporter.generated.*` stays `ONE_WAY` or `PAIRED`).
- **Fabric (`1.20.1`–`26.1.2`)**: Uses Yarn/unobfuscated Loom SDK contexts (`Fabric1201AstResolver`, etc.). Shares vanilla semantic contracts via explicit `namespace = "yarn"` / `"unobfuscated"` bindings without forcing Forge/NeoForge parser coupling.
