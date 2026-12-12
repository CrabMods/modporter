# Forge 1.20.1 → Forge 1.19.2 backport

> **Fixture and reproduction boundary.** Named mods, pinned release inputs and
> earlier per-mod recipes below are benchmark evidence, not production-rule
> predicates or proof that the generic pipeline regenerates those results.
> The pre-integration checkpoint is [504935cd](https://github.com/CrabMods/modporter/commit/504935cd36374864037dbfb098135c15f563d663).

The retained exact Player-level sources under `src/test/resources` are
fixture-only; the production entity pass instead requires a proved native
owner and route API. The previous HotBath and ConstructionWand case-specific
transforms are not selected by the generic dispatcher. Earlier native checks
need a new generic end-to-end reproduction before counting as coverage here.

## Run the experimental route

Use a clean source tree and a fresh output directory. With the ModPorter
launcher on your path, inspect the changes before generating a copy:

```sh
modporter analyze --src path/to/source --from forge@1.20.1 --to forge@1.19.2 \
  --experimental --rule-report backport-analysis.json
modporter port --src path/to/source --out path/to/new-copy \
  --from forge@1.20.1 --to forge@1.19.2 --experimental \
  --rule-report backport-result.json
```

Read the exit status and the per-rule errors and refusals. A partially
generated directory is not a passing build. The route does not consume
`--sdk-lock`. Use `--route-rule-inputs` only for a reviewed profile that
defines its own input manifest. An analysis-only profile does not authorize
generation. A native-admitted profile may additionally require an external
owner-selected trust anchor.

The route ID is `forge-1.20.1-to-forge-1.19.2`. For dependency setup, use
the **separate** [backport profile](https://github.com/CrabMods/modporter-dependencies/tree/3fcbb70b66a41482cbea13729066f19a61fad0a4/pipelines/forge-1.20.1-to-1.19.2):
pass `--pipeline forge-1.20.1-to-1.19.2` to the shared bootstrap's
`prepare` and `fetch` commands, not to the ModPorter launcher. Pass the
actual project's `gradle/wrapper/gradle-wrapper.properties` to `prepare`
and use the same isolated `GRADLE_USER_HOME` for that build. The shared CI
default does not select this profile or certify this route.

## Target SDK input identity

- Minecraft **1.19.2**; Java **17**, **official** Mojang mappings.
- Forge **1.19.2-43.5.0**, the recommended release listed on the
  [Forge download page](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.19.2.html).
  The [official MDK](https://maven.minecraftforge.net/net/minecraftforge/forge/1.19.2-43.5.0/forge-1.19.2-43.5.0-mdk.zip)
  SHA-256 is `d569d5f09db2146bbb60f396ef7fc4d1802f1e8b21898bc37f491cec0290060b`;
  its Maven sidecar SHA-1 `6ab341eccdbf89ee3ef911afb43a890ed31d1f65`
  matched the downloaded exact bytes. These checksums are not signatures.
- The MDK specifies ForgeGradle `[6.0,6.2)` and Gradle **8.8**.
  Route profile pins the published **ForgeGradle 6.0.54** instead of resolving
  a changing range. The plugin coordinate exists in the official Maven.
  Gradle 8.8 binary distribution SHA-256:
  `a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612`.
  A scoped native test does not certify all eleven cases.

## Source and acceptance boundaries

The eleven required cases and their order remain exactly the existing public
strict manifest and verifier: constructionwand, instantworldmirror, hotbath,
showercore, sakura, twilightforest, aether, beyondtheveil, starmeowcraft,
create, worldedit. Keep the existing required cross-case hotbath dependency and
the existing exact WorldEdit Forge-only preparation script and expected tree.
The TSV contains mutable upstream references for most cases. The branch-specific
strict input lock instead uses the ten exact historical commits resolved from
the release README, the original Create tree fingerprint, and prior per-mod
required GameTest counts. `scripts/verify_forge1192_inputs.py` produces an
exact input override plan only after verifying the original Create tree and
prepared WorldEdit input; it does not invoke or certify any runtime gates.

The existing Forge→NeoForge all11 verifier remains unchanged. For this new
route, the proposed Forge-native adapter must preserve its compile,
dedicated server, native GameTest, client and loaded-world requirements,
including actual required test coverage rather than a synthetic pass marker,
clean logs, hands-off generation, case dependency staging, and reviewed
data/behavior evidence. Native Create needs its own validated 1.19.2 freeze.
No source substitutions, manual edits to generated output or gate exemptions.

The first production rule rewrites only exact, narrowly recognized source-side
version assignments and otherwise fails closed. Existing dependencies,
metadata, resource payloads, and builds are not claimed migrated by this rule.

### Audited native Gradle inputs

The build-root rule retargets the literal ForgeGradle plugin and Gradle
wrapper to 6.0.54 and 8.8. It removes a duplicate old ForgeGradle classpath only
when the complete known dependency-only preamble matches; arbitrary build logic
is not removed. For the supported optional JEI and Botania coordinate consumers
the native publisher artifacts are JEI 11.81.0.1103 and Botania 1.19.2-440.2-FORGE
API. The dependency checks and migration do not imply runtime behavior or strict
acceptance.
