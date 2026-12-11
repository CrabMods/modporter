# Shared Forge 1.19.2 legacy tool-action runtime

The ordinary Forge 1.18.2 → 1.19.2 route refuses to generate an embedded
legacy tool helper. Two such modules failed to co-load because each exported
the same Java package. The original input is preserved on refusal.

This explicit route supports only the attributed, final
`RotatedPillarBlock` override whose body is the exact native
`super.getToolModifiedState` call with its original arguments. A single
versioned Jar-in-Jar runtime handles the native context bridge without
placing a duplicate package in either outer module. A subclass-open owner,
extra side effects, shared artifact mismatch, and existing embedded helper
are refused. This is not a claim about the separate durability, ore, or
block-predicate helpers.

## Build and compiler evidence

Use Python 3.11+ and JDK 17, the verified Forge 43.5.0 publisher named SDK,
the publisher SRG-to-official TSRG2 file, and ForgeAutoRenamingTool 0.1.22.
Use physically resolved paths. The packaging tool matches all required
artifact digests, including the final deterministic runtime JAR, and will not
overwrite an existing output.

```sh
python3 scripts/forge1192-legacy-tool-runtime.py build \
  --java /absolute/jdk17/bin/java \
  --named-sdk /absolute/forge-1.19.2-43.5.0_mapped_official_1.19.2.jar \
  --mapping /absolute/srg-to-official.tsrg \
  --fart /absolute/ForgeAutoRenamingTool-0.1.22-all.jar \
  --source "$PWD/backends/forge-1.18.2-to-forge-1.19.2/compat/legacy-tool-runtime/src/main/java/com/modporter/compat/forge1192/toolaction/LegacyToolHooks.java" \
  --compile-manifest /absolute/verified-target-compiler.tsv \
  --output /absolute/modporter-forge1192-legacy-tool-runtime-0.1.0.jar
```

The runtime JAR SHA-256 is
`b21ba9d0fe1f33b8abe9861dcb4cc4da100ec38d568aa1ddf167228e2690b36a`.
The runtime mod is `modporter_forge1192_legacy_tool_runtime`,
version `0.1.0`, requiring Forge `[43.5.0]`.

Compiler manifests are UTF-8 lines containing `SHA-256<TAB>absolute path`.
Use the original 40.2.0 patched server, authentic 1.18.2 SRG baseline,
40.2.0 Forge universal, and EventBus first on the historical manifest.
On the target manifest place the 43.5.0 patched server, authentic
1.19.2 SRG baseline, 43.5.0 Forge universal, EventBus, then the exact
runtime JAR above, before auxiliary compiler inputs. Supply the full ordered
classpaths needed by the original and target Java project; class shadows or
wrong manifest digests are refused.

To opt in explicitly, supply this JVM system property to ModPorter and
enable the experimental route. The four fields are separated by tabs:

```text
modporter.forge1182.sharedLegacyToolEvidence=OLD_TSV_SHA<TAB>/absolute/old.tsv<TAB>TARGET_TSV_SHA<TAB>/absolute/target.tsv
```

The normal Port output stays Java source. It links to the new runtime
package; it does not include a second Java source copy. Compile against the
runtime, build and reobfuscate the outer mod JAR for Forge 43.5.0, then
attach the runtime. An unmodified old or already-embedded source tree is not
automatically cleaned.

```sh
python3 scripts/forge1192-legacy-tool-runtime.py package \
  --consumer /absolute/reobfuscated-mod.jar \
  --runtime /absolute/modporter-forge1192-legacy-tool-runtime-0.1.0.jar \
  --mod-id your_mod_id \
  --output /absolute/mod-with-legacy-tool-runtime.jar
```

The packaging step requires one matching outer mod ID and a compiled
reference to the shared ABI. It refuses to alter a signed JAR, overwrite an
existing output, or embed a conflicting runtime. It adds the exact version
range and preserves other JarJar entries. Installing two independently
ported, packaged consumers loads one shared runtime; do not distribute
the pre-package outer as if it were self-contained.
