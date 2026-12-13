---
name: modporter
description: Migrate Minecraft Java Edition mods across Forge 1.20.1, NeoForge 1.21.1, and NeoForge 26.1.2 (Java 25, unobfuscated) using ModPorter's deterministic CLI. Use when a user asks to inspect, plan, port, or automate a mod migration between these routes.
---

# ModPorter CLI Migration Skill

Use `modporter` to run deterministic, rule-based migrations of Minecraft mod source trees—never rewrite bulk loader migrations ad hoc when ModPorter handles the route cleanly.

## Supported Routes

<!-- modporter:auto:skill-routes:start -->
| From | To | Target Stack | CLI Flags |
| --- | --- | --- | --- |
| `forge@1.20.1` | `neoforge@1.21.1` | Java 21, Gradle 8.14.4, ModDevGradle 2.0.140, NeoForge 21.1.230 | Default route |
| `neoforge@1.21.1` | `neoforge@26.1.2` | Java 25, unobfuscated Minecraft, Gradle 9.2.1, ModDevGradle 2.0.148, NeoForge 26.1.2.126 | `--experimental` |

For `forge@1.20.1` -> `neoforge@26.1.2`, run the two single-edge hops sequentially and inspect/build the `1.21.1` intermediate output before hopping to `26.1.2`.
<!-- modporter:auto:skill-routes:end -->

<!-- modporter:auto:skill-workflow:start -->
## 1. Acquire and Verify the Release JAR

Download `modporter-0.5.1-all.jar` and `SHA256SUMS` from https://github.com/CrabMods/modporter/releases/tag/v0.5.1 and verify the checksum before executing:

```sh
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.1/modporter-0.5.1-all.jar
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.1/SHA256SUMS
sha256sum -c SHA256SUMS
```

Or build from a local checkout with Java 21: `./mod-build.ps1 shadowJar`.

## 2. Prepare JDK Toolchains

- **Running ModPorter CLI**: Java 17+.
- **`forge@1.20.1` -> `neoforge@1.21.1`**: Java 21 to compile/test the generated project.
- **`neoforge@1.21.1` -> `neoforge@26.1.2`**: Set `MODPORTER_JAVA_21_HOME` to a JDK 21 installation so ModPorter can resolve and hash the original 1.21.1 Gradle classpath before rewriting the build to Java 25 / Gradle 9.2.1. Keep JDK 25 available to build the `26.1.2` output.

## 3. Standard Migration Workflow

1. **Inspect source facts and available routes** (read-only):

```sh
java -jar modporter-0.5.1-all.jar inspect --src ./input-mod
java -jar modporter-0.5.1-all.jar routes
```

2. **Preview migration plan** (no writes):

```sh
java -jar modporter-0.5.1-all.jar plan --src ./input-mod --from auto --to neoforge@1.21.1
# or for 26.1.2:
java -jar modporter-0.5.1-all.jar plan --src ./input-mod --from neoforge@1.21.1 --to neoforge@26.1.2
```

3. **Run migration into a fresh output directory** (never overwrite the original source tree):

```sh
# Route A: Forge 1.20.1 -> NeoForge 1.21.1
java -jar modporter-0.5.1-all.jar port \
  --src ./input-mod \
  --out ./out-neoforge-1.21.1 \
  --from forge@1.20.1 \
  --to neoforge@1.21.1 \
  --add-tool-credit

# Route B: NeoForge 1.21.1 -> NeoForge 26.1.2
java -jar modporter-0.5.1-all.jar port \
  --src ./out-neoforge-1.21.1 \
  --out ./out-neoforge-26.1.2 \
  --from neoforge@1.21.1 \
  --to neoforge@26.1.2 \
  --experimental \
  --add-tool-credit
```

Use `--port-catalog <catalog.json>` when migrating mods that depend on another generated port whose official upstream artifact is not yet published.
<!-- modporter:auto:skill-workflow:end -->

## 4. Inspect Output & Report Generalizable Issues Upstream

- Check the generated migration report inside the output directory for confidence levels, dependency closures, or refused patterns.
- Compile and test the generated project using its target JDK (`./gradlew build` / GameTests / client smoke).
- If you hit a repeatable loader or API pattern that failed to migrate cleanly, file an issue with the upstream commit, route, ModPorter version, report excerpt, and compile error at https://github.com/CrabMods/modporter/issues so it can be fixed as a reusable rule.
- Never redistribute generated third-party mod code or assets unless the original mod's complete license (both code and assets) permits redistribution.
