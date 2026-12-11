# Compiler-attributed Forge 1.8.9 Blocks field names

`forge1122-typed-block-fields-v1` is a source-only opt-in rule input for `forge@1.8.9` to `forge@1.12.2`. It applies only to a bounded physical Java-only project with up to 32 complete Java compilation units in `src/main/java` and at most one edited unit, with no alternate source topology or build scripts. An empty Java cohort or a proven unrelated or already-target file produces zero edits. The default route does not construct this pass. Static imports and authored `Blocks` qualifiers or stock-namespace shadows are rejected; unsupported input is not rewritten. This pass emits no runtime or application artifact.

All physical units are attributed together with each pinned SDK, including unchanged helpers. Limits are 1 MiB per UTF-8 source and 2 MiB total. A request touching more than one file is refused before any file changes. All input source bytes are rechecked immediately before the single atomic replacement.

The table contains only exact same-owner static-final field triplets `(field, SRG identity, descriptor)` with the same registry key on both versions. It does not translate arbitrary lower-case strings into upper-case names. Old attribution must bind the exact stock owner. Every planned result must bind the exact target owner and descriptor at the expected source span on staged, complete Java before replacement. The pass pins the full SDK files and rejects a manifest `Class-Path`, a multi-release mark, a JAR class-path index, `META-INF/versions` overlays or absence of the vanilla owner class.

For narrowly recognized Gradle source declarations, the same profiles offer a [read-only topology preview](forge189-to-1122-gradle-java-topology.md). This does not enable Gradle writes or change the source-only atomic write limit.

## Exact SDK provenance

| Role | Source and recipe | Exact file SHA-256 |
|---|---|---|
| Old named compile SDK | Official `net.minecraftforge:forge:1.8.9-11.15.1.2318-1.8.9`; use a Java 8 ForgeGradle 2.1 workspace with `net.minecraftforge.gradle:ForgeGradle:2.1-20211118.174922-42`, `minecraft.version = '1.8.9-11.15.1.2318-1.8.9'`, `minecraft.mappings = 'stable_22'`. Run its `setupCiWorkspace` with those pinned inputs, and locate `forgeBin-1.8.9-11.15.1.2318-1.8.9.jar` beneath the `stable/22` Forge cache. This is the generated named compiler JAR, not the public universal JAR. | `0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192` |
| Target named compile SDK | Generate locally from the official Forge `1.12.2-14.23.5.2859` universal/server patch set, the official vanilla 1.12.2 server and MCP snapshot `20171003-1.12`. Use the included exact exporter recipe below. It is a compile-only output, not an official separately distributed SDK or a runtime dependency. | `b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec` |

Use [Forge's Maven repository](https://maven.minecraftforge.net/) for the Forge and MCP coordinates and verify the repository's checksums. The official 1.12.2 game version manifest selects the server download with SHA-1 `886945bfb2b978778c3a0288fd7fab09d315b25f`; the exact 2859 installed universal/server patch JAR has SHA-256 `bd8314729d787e35164476d75afb337afb9783917e4f6fa1f77f049adba22f2d`. The MCP archive is `de.oceanlabs.mcp:mcp_snapshot:20171003-1.12@zip`, SHA-256 `b346508f8d25e7b2bcf7484b3b1d2e549be1b8e1ba477665153ea64fd138f50c`. For independent field table review, old ForgeGradle's `mcp-srg.srg` under stable_22 SHA-256 is `a8486671a5e85153773eaac313f8babd1913b41524b45e92d42e6cf019e658eb`; the target named-to-SRG table derives from `de.oceanlabs.mcp:mcp_config:1.12.2-20200226.224830@zip` `joined.tsrg` and the snapshot's named CSVs. Inspect `Blocks` on both sides with `javap -p -s -c` to verify the matching stock initializer's registry key too.

Target exporter: use Java 8 with Nashorn (the verified builder was 8u514), the installed 2859 universal JAR, and its official install-time libraries on the JVM classpath (including LaunchWrapper 1.12, ASM 5.2 and Commons IO). Set `FORGE1122_LIBRARIES` to the path-separated list of the installed kit’s official library JARs. Run the checked-in JavaScript in a disposable directory, supplying absolute paths and a new output file:

```sh
export MODPORTER_FORGE1122_UNIVERSAL=/path/to/forge-1.12.2-14.23.5.2859.jar
export MODPORTER_MINECRAFT1122_SERVER=/path/to/minecraft_server.1.12.2.jar
export MODPORTER_MCP1122_SNAPSHOT=/path/to/mcp_snapshot-20171003-1.12.zip
export MODPORTER_FORGE1122_NAMED_EXPORT=/path/to/new-named-sdk.jar
"$JAVA8_HOME/bin/java" -cp "$MODPORTER_FORGE1122_UNIVERSAL:$FORGE1122_LIBRARIES" \
  jdk.nashorn.tools.Shell /path/to/repo/src/test/resources/com/modporter/rules/forge189to1122/export-forge1122-named-sdk.js
sha256sum "$MODPORTER_FORGE1122_NAMED_EXPORT"
```

The exporter applies the stock `SERVER` binpatches to the vanilla classes, runs FML's obfuscated-to-SRG remapper with its embedded 1.12.2 mapping data, then renames SRG members using the pinned MCP CSVs. It also maps the Forge classes, without application classes or synthetic stand-ins, and emits sorted class entries at fixed timestamps. The verified archive contains 3,703 class entries and no manifest or multi-release overlay. The other named SDK has neither class-path manifest entries nor version overlays. Do not pass similarly named artifacts or a repackaged JAR with different bytes to this profile. If a tool revision or compression metadata yields a different SHA, its output is not the pinned authority. No SDK or vendor binary is bundled.

## Regression test

```sh
MODPORTER_FORGE189_NAMED_SDK=/path/to/old-forgeBin.jar \
MODPORTER_FORGE1122_NAMED_SDK=/path/to/new-named-sdk.jar \
  ./gradlew test --tests 'com.modporter.rules.forge189to1122.ForgeTypedBlocksFieldPassTest'
```

The two external fixtures are required for compiler-ownership positive/negative cases. Without them, JUnit marks only the fixture-dependent tests skipped; default provider selection and rejection of a wrong old SDK still run. To opt in at the normal CLI, use `--experimental --from forge@1.8.9 --to forge@1.12.2 --route-rule-inputs <file>`. The UTF-8 file has three lines: the exact profile name, the absolute old SDK path and the absolute target SDK path. A guard or attribution failure leaves the copied source unchanged.
