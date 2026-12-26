# Working on a ModPorter migration rule

Start with the expression that changes. Find both version endpoints, its owning
backend and the corresponding evidence before writing a new rule. For example,
a native `CompoundTag.getStringOr(key, "")` call and a call with a computed
second argument have different evaluation requirements.

```sh
python -B scripts/rules.py list
python -B scripts/rules.py index --route neoforge-1.21.1-to-neoforge-26.1.2 --find getStringOr
python -B scripts/rules.py candidates --find ToolMaterial
python -B scripts/rules.py contracts --find minecraft.nbt.compound.read-string
python -B scripts/rules.py check
```

The query commands print one JSON object per line in stable order. Use
`--find` for a case-insensitive substring. `check` returns a nonzero status for
invalid input. The commands run from a source checkout using Python's standard
library. They do not execute mod builds, require credentials or modify the
migration runtime.

## Explicit biome music choices

On the Forge 1.20.1 to NeoForge 1.21.1 route, the older optional music
decoder can ignore a sound that the newer registry rejects. The converter
does not infer a replacement track. When a project owner chooses a sound,
set `MODPORTER_BIOME_MUSIC_CHOICES` for that conversion to the absolute path
of a UTF-8 TSV with the columns `file`, `sha256Lf`, `from` and `to`, in that order.
Keep the header and separate fields with a single tab.

Use a forward-slash path relative to the mod module under
`src/main/resources/data/<namespace>/worldgen/biome/` or its generated
resource counterpart. Hash the original UTF-8 JSON with CRLF normalized
to LF using SHA-256 and lowercase hex. Both sound IDs must be namespaced.
The pass checks all rows before writing and edits only the matching
`effects.music.sound` literal. A missing input, duplicate path, stale hash
or ambiguous sound fails the selection. Native validation still needs to
load the referenced sound. Leave the variable unset for ordinary runs.

## Where to make a change

| Source | Responsibility |
| --- | --- |
| [Backend components](../../backends) | Executable routes, endpoints, pack revisions, providers, validation profiles and smoke requirements |
| [Pipeline inventories](pipelines) | One file per registered route. Exact component pack IDs, roles of rule tables and the key direction-specific implementations |
| [Shared contracts](contracts) | A reviewed relationship, its preconditions, negative cases and optional reverse implementation reference |
| [Development records](development) | Historical Git commits for work outside the registered component set |
| [Intake records](intake) | Proposed components to check against an independent checkout before integration |

The scanner uses [the existing catalog](../../scripts/components.py) to check
each active edge. It reads all files under the owning component's `src/main`.
Tables are indexed by row, DSL header with body or JSON pointer. The inventory
retains the file hash, path and location. Repeated headers keep their distinct
locations. Code is indexed at file level with additional searchable declaration
and rule-ID locations, plus quoted symbol names inside visitors. A static
hit gives a place to inspect. It cannot prove
call reachability, inferred ownership or coverage of runtime-generated rules.
Unclassified resources remain visible. Member indexes and lookup tables do
not count as executable rewrites.

The v0.5.8 Forge text table has a historical missing separator before a
description field. The inventory handles only that exact file digest and
checks the 488 entries observed with the published Kotlin reader. Future
edits must supply valid JSON. The original table stays untouched.

### Review an existing relationship

1. Inspect `candidates` for type pairs, including *all* old names reaching the
   same target. Member tables carry the declared name and any signature hint.
   They stay constrained until ownership and overloads have been resolved.
   A unique row still needs SDK checks. Generated helpers need
   provenance, and a simple name needs a resolved owner. Source or destination
   conflicts block automatic inversion. This scan deliberately stops short
   of inferring transformations from arbitrary code.
2. Find the original rule and counterexamples using `index`. Preserve source
   evaluation count, order, null handling, side effects, environment and old
   report IDs. Cross-loader reuse requires a separate applicability review.
3. Add one version-bound relationship using a real table key. The current
   operations are a [guarded type rename](contracts/minecraft.resource-location.json),
   [adding a literal](contracts/minecraft.nbt.compound.read-string.json)
   and a [one-way merge](contracts/minecraft.tool-material.json). Use
   `directionSpecific` for hand-written behavior that does not fit them.
   Keep the existing production rule authoritative. The new record is
   checked against it, and both review directions derive from that record.
4. Run `contracts` to inspect the two projections. Selecting the registered
   source route shows both. Selecting a referenced development edge shows its
   own direction only. A one-way merge emits an explicit reverse refusal
   without an inverse target. Neither projection registers an executable route.
5. Add focused tests for valid input, an unrelated symbol and insufficient
   proof. A computed default, shadowed type, unresolved owner, conflicting
   binding or lost comment needs specific coverage. Do not introduce a
   weaker rule when a guard fails.

The review model has three outcomes. **MATCH** requires every declared proof.
**UNRELATED** requires evidence that the owner is unrelated. **REJECT**
covers relevant cases with missing evidence or ambiguity. The
[contract checker](../../scripts/rule_contracts.py) consumes explicit review
facts. It cannot resolve a user's Java expression itself. Unknown schema
fields are errors. A matching historical fallback call in the post-hurt
migration is reported separately. The backend scan rejects new direct calls
to the fallback reporting API. Semantic review is still required to detect
implicit defaults inside arbitrary code.

### Add or integrate a pipeline

Register one adjacent Minecraft step per route in either direction. For example,
Fabric 1.20.1 to 26.1.2 needs two independent routes through 1.21.1. Each
accepts native source at its own starting version. For a sequential test, pass
the actual output of the first step into the second and report that run
separately. A route must work without a receipt from an earlier conversion.

The rule check compares both endpoints with `MINECRAFT_STEPS` in
[`scripts/rules.py`](../../scripts/rules.py), including development snapshots
and component intake. Extend the sequence when introducing a new version.
The two 1.18 inputs occupy the same step and keep distinct SDK bindings.

Create the component using the [architecture guide](../ARCHITECTURE.md#adding-a-migration-route).
Add `pipelines/<route-id>.json` following the
[Forge 1.16.5 example](pipelines/forge-1.16.5-to-forge-1.18.2.json).
Match the component's ordered pack list. Use unique table basenames. Declare
every `.rules`, `.tsv` and `.tsv.gz` input. Mark an index as `index`, a plain
mapping as `mapping` and two-column type pairs as `type-pairs`. JSON adapters
also support `class-names`, `api` and `text`. Identify the files that own
direction-specific behavior. Declare a reviewed contract only when the
semantics are known.

For the pending Forge component, use the following read-only check.

```sh
python -B scripts/rules.py intake --checkout ../component-checkout --route forge-1.19.2-to-forge-1.20.1
```

When integrating a development edge, remove the superseded development or
intake descriptor, register its active inventory and review all reverse
references in the same change. Keep the backend provider and validation
requirements local. No migration engine change is required to add an inventory.

### Check other branches and test the change

```sh
python -B scripts/rules.py check --snapshots
python -B scripts/rules.py index --snapshots --route neoforge-26.1.2-to-neoforge-1.21.1 --find getStringOr
python -B scripts/check_components.py --run
```

The explicit snapshot check requires the named public commits in the local
Git object database. A missing object fails the check. The tool reads the
pinned registry, source roots and entry points with Git plumbing. It does not
fetch, switch branches or run code from those revisions. Shared source roots
can appear under more than one development route. A planned edge without a
provider has zero source entries. A snapshot is never a claim about the live
branch tip or a release.

The normal component check enforces the current checkout's inventory and
contract consistency independently of Gradle task selection. It validates
development metadata offline. Run the explicit snapshot check when editing
pins or cross-branch bindings. Any executable change still requires the
[normal build and affected native checks](../BENCHMARKING.md#release-scope-and-evidence-reuse).
Keep results for native source, previous-hop output and round trips distinct.

[Design rationale and rollout boundaries in Chinese](../RFC_BIDIRECTIONAL_RULES.zh-CN.md)
