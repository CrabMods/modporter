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

This route is planned and cannot execute through the public dispatcher. Nothing
in this document or the existing 0.5.x evidence claims native 1.19.2 acceptance.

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
  Native execution against these exact inputs is still pending.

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

The planned build-root rule retargets the literal ForgeGradle plugin and Gradle
wrapper to 6.0.54 and 8.8. It removes a duplicate old ForgeGradle classpath only
when the complete known dependency-only preamble matches; arbitrary build logic
is not removed. For the supported optional JEI and Botania coordinate consumers
the native publisher artifacts are JEI 11.81.0.1103 and Botania 1.19.2-440.2-FORGE
API. The dependency checks and migration do not imply runtime behavior or strict
acceptance.
