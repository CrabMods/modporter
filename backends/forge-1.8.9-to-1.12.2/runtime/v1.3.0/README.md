# Forge 1.12.2 opt-in legacy runtime 1.3.0

This unit builds only the ModPorter shared runtime, not Minecraft, Forge, or an
authored mod. It is not part of the normal Gradle build and does not change any
default ModPorter rule activation. It does not fetch, publish, or install
anything. Keep generated SDK/mapping files and the runtime JAR outside of the
repository. The previous runtime versions are not rebuilt by this unit.

The package gate checks the exact SHA-256 and entry allowlist of the native
release. The runtime needs no older ModPorter artifact, private dependency
repository, or downloaded release bundle. The expected artifact is
`com.modporter:forge1122-legacy-runtime:1.3.0` (15,192 bytes, SHA-256
`44c6022041191a3aa963a0b7d4048ee3aac4493678a7a74f656c46e7489708ee`).
This verifies reproducibility of those exact bytes, not a full mod migration
or a new native acceptance run. An opt-in port still requires the evidence
configured by its migration profile.

## Prepare public inputs locally

Use Linux, Temurin OpenJDK 8u514-b01, and Python 3.12.16 with zlib 1.3.2
(the reference tools; matching output is required, not assumed for other builds).
Use the following original artifacts, obtained from their publishers or a
verified dependency cache. All SHA-256s are checked before the inputs are used.

- Official Forge 1.12.2 `14.23.5.2859` server installation's Forge universal
  JAR, not the installer or a sources JAR (`--forge`).
- Official Mojang Minecraft 1.12.2 server JAR (`--server`).
- Official MCP `de.oceanlabs.mcp:mcp_config:1.12.2-20200226.224830@zip`,
  and `de.oceanlabs.mcp:mcp_snapshot:20171003-1.12@zip`.
- `org.ow2.asm:asm-debug-all:5.2`, `net.minecraft:launchwrapper:1.12`,
  `lzma:lzma:0.0.1`, and `commons-io:commons-io:2.4`.

From this directory, export your local input paths and a writable, existing
output directory on a filesystem supporting hard links. Use one output
directory per run.

```sh
python3 prepare-sdk.py \
  --java-home "$JAVA8_HOME" --output-dir "$OUTPUT_DIR" \
  --forge "$FORGE_UNIVERSAL" --server "$MINECRAFT_SERVER" \
  --mcp-config "$MCP_CONFIG" --mcp-snapshot "$MCP_SNAPSHOT" \
  --asm "$ASM_JAR" --launchwrapper "$LAUNCHWRAPPER_JAR" \
  --lzma "$LZMA_JAR" --commons-io "$COMMONS_IO_JAR"

python3 build.py \
  --java-home "$JAVA8_HOME" \
  --sdk "$OUTPUT_DIR/forge-2859-named-sdk.jar" \
  --mappings "$OUTPUT_DIR/snapshot-20171003-to-srg.tsrg" \
  --asm "$ASM_JAR" \
  --output "$OUTPUT_DIR/forge1122-legacy-runtime-1.3.0.jar"
```

Preparation applies the official server patches with Forge's native patcher
and names the verified resulting classes using the official MCP snapshot. Build
compiles the checked-in Java against that named SDK and uses the matching
official MCP named-to-SRG mapping for inherited member references. The runtime
archive contains only the ModPorter-owned classes and Maven identity manifest.
No Minecraft or Forge code is copied into the runtime archive. Wrong input
bytes, a different runtime result, or an existing output cause failure rather
than fallback or overwriting it.
