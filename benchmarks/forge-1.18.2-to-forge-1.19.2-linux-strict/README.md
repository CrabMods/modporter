# Forge 1.18.2 → Forge 1.19.2 — Linux Strict

This independent forward route begins on the current ModPorter main. It does not reuse or change the separate Forge 1.20.1 → 1.19.2 backport acceptance. Track the exact original releases, not unverified newer donors.

| Original mod | Release to preserve | First evidence focus (not full scope) |
| --- | --- | --- |
| Mystical World | 0.4.8.29 Beta | Spawning, behavior and drops, including original ecology |
| Super Circuit Maker 2 | 0.2.9 | Signal propagation, component state and save/reopen |
| Illagers+ | 2.0.1 Beta | Entity spawning, combat, structures |
| Advancement Book | 1.0.5 | Actual advancement graph, progress and client interactions |
| Lazier AE2 | 3.1.5 | Machines, recipes and actual AE2 network behavior |
| Ore Tweaker | 3.4.1 | Legacy JSON configs and real fixed-seed ore distribution |
| Goblins & Dungeons | 1.0.8 | Structures, entities, combat and loot |
| Mana Gear | 2.2.4 | Both Botania and Silent Gear dependencies, material properties and recipes |
| Zen Summoning | 1.3.8 | Legacy CraftTweaker script loading, ritual trigger and output |
| Reputation | 1.1.0 Beta | Behavioral reputation changes and same-world persistence |

Strict count at branch creation: 0/10. A source audit, compile, server smoke or one focused fixture does not qualify. Pin exact sources, rights, published original JARs, target dependencies and current main; verify reproducible builds and actual full mod behavior, native Linux client rendering and interactions and dedicated server with save/stop/reopen whenever applicable. Preserve full evidence privately. Generic rules follow main's pipeline and qualify by platform/API version, typed mappings, AST or schema; never by mod/project ID, package or path workaround. A benchmark fixture can describe mod-specific expected behavior. If a donor misses substantial original content and no credible baseline exists, defer explicitly without removing it from the target count or claiming acceptance.

## Route-specific dependency inputs

CI keeps the main branch's bootstrap, toolchains and legacy rule checks.
For local work on this route, use the [Forge 1.18.2 to 1.19.2 profile](https://github.com/CrabMods/modporter-dependencies/blob/3fcbb70b66a41482cbea13729066f19a61fad0a4/pipelines/forge-1.18.2-to-1.19.2/pipeline.json)
at that same dependency revision. Run these commands from the dependency repository:

```sh
python -B modporter_dependencies.py describe --pipeline forge-1.18.2-to-1.19.2
python -B modporter_dependencies.py fetch --pipeline forge-1.18.2-to-1.19.2 --directory "$PWD/forge-1192-inputs"
```

The profile supplies Forge 40.3.0 and 43.5.0 MDKs and installers. It does not
replace a project's own source loader version, Gradle wrapper, named development
classpath or runtime dependencies. Record those separately when they differ.
