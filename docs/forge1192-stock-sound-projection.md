# Forge 1.18.2 → 1.19.2: stock sound projection

This optional Linux source rule handles exact, class-qualified native
`SoundEvents.FIELD.getRegistryName().toString()` calls when both releases register
the stock field under the same ID. It changes only the getter token, to
`getLocation`. It is not a general registry migration, does not change default
behavior, and does not apply to arbitrary `SoundEvent` instances, casts, aliases,
or callers observing a `ResourceLocation` rather than its string.

## Rebuild the evidence locally

Use Python 3.11+ and JDK 17. Install the official **Linux dedicated server**
distributions for [Minecraft Forge 1.18.2](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.18.2.html)
(**40.1.0**) and [Minecraft Forge 1.19.2](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.19.2.html)
(**43.5.0**) in separate directories using the Forge installer's `--installServer`
option. The projection script reads each installation's `libraries` tree;
it does not launch Minecraft, fetch dependencies, or modify the installation.
Supply these two Forge Maven tools separately:

- [ForgeAutoRenamingTool 0.1.22 (all JAR)](https://maven.minecraftforge.net/net/minecraftforge/ForgeAutoRenamingTool/0.1.22/ForgeAutoRenamingTool-0.1.22-all.jar)
- [SRGUtils 0.6.2](https://maven.minecraftforge.net/net/minecraftforge/srgutils/0.6.2/srgutils-0.6.2.jar)

From the ModPorter root, substitute your own existing input paths. Pass fresh
output directories with existing parents:

```bash
python3 scripts/forge1192_stock_sound_projection.py \
  --role old --forge-install "$FORGE_40_1_INSTALL" --java "$JDK17/bin/java" \
  --fart "$FART_JAR" --srgutils "$SRGUTILS_JAR" --out "$OLD_PROJECTION"
python3 scripts/forge1192_stock_sound_projection.py \
  --role target --forge-install "$FORGE_43_5_INSTALL" --java "$JDK17/bin/java" \
  --fart "$FART_JAR" --srgutils "$SRGUTILS_JAR" --out "$TARGET_PROJECTION"
```

Each run checks the installed Forge patch, universal JAR, vanilla SRG JAR,
installer-packed merged MCP bridge, official Mojang server mappings, launch args,
and remapping tools. The named output contains exactly three complete classes:
`SoundEvent`, `SoundEvents`, and `ResourceLocation`. When both stock artifacts
supply a class, the official patched server entry has priority over the
unpatched SRG entry. The rest of the attribution classpath remains the real,
untouched server/loader distribution. This is a scoped attribution projection,
not a complete named SDK, not a stock launcher, and not a substitute for
another rule's existing evidence. Keep the projected JARs local.

The script checks the normalized JAR and mapping hashes before reporting success.
The completion record contains the named JAR, mapping and receipt hashes.
`sdk-receipt.json.gz` records every original and projected class digest plus its
role. `raw-verified-attribution-classpath.tsv` is an ordered file of SHA-256,
literal tab, and canonical JAR path. Keep its referenced files in place; local
paths are intentionally part of the operator's manifest, not part of the
projected JAR.

## Opt in to the rule

Use the old TSV, its SHA-256, and the target named projection JAR. In Bash:

```bash
manifest="$(realpath "$OLD_PROJECTION/raw-verified-attribution-classpath.tsv")"
target="$(realpath "$TARGET_PROJECTION/sound-named-server-compile.jar")"
read -r manifest_sha _ < <(sha256sum "$manifest")
evidence="$manifest_sha"$'\t'"$manifest"$'\t'"$target"
"$JDK17/bin/java" "-Dmodporter.forge1182.stockSoundStringEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --src "$SOURCE_PROJECT" --out "$OUTPUT_PROJECT" \
  --from forge@1.18.2 --to forge@1.19.2 --experimental --offline \
  --rule-report "$RULE_REPORT"
```

The original `src/main/java` graph must attribute successfully on the supplied
classpath before the rule can write. A project requiring a complete named
client SDK or additional mapped APIs may sit outside this scope. Classpath
ambiguity, changed evidence, or stale source fail closed rather than falling
back to text substitution. A rule match is not whole-mod acceptance.
