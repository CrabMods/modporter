# Forge 1.18.2 → 1.19.2: explicit private entity-join callback

This rule is off by default. Select it only for a private static listener directly registered as
`MinecraftForge.EVENT_BUS.addListener(priority, receiveCanceled, EntityJoinWorldEvent.class, Owner::method)`.
It retains the registration and method body, moving only the bound event type and world getter.
A public or annotated listener, an indirect or inferred registration, an escaped event, and
recognized Java private-member metadata lookups are held. This does not promise compatibility
for external reflection or instrumentation. If the option is not selected, the existing legacy
accessor pass is unchanged, including its known same-FQN authored-source false match.

## Build the historical compiler projection

Use JDK 17 with the official Forge 1.18.2–40.1.0 client install (and a Forge 40.1.0 server library
install for the ordered supplemental Forge libraries), official Mojang 1.18.2 client mappings,
srgutils 0.6.2, and ForgeAutoRenamingTool 0.1.22. Use artifacts from the publishers rather than
extracting a copy from a mod. The installer must actually produce and verify the client artifacts;
an installer process exit code alone is insufficient. With an offline cache, replay only the
installer's `install_profile.json` processors whose side is client, using their declared versions
and output checksums.

Expected original inputs (SHA-256 unless marked SHA-1):

- `forge-1.18.2-40.1.0-client.jar`: `f77beb3e2c3115c233991d8318bb5defdc2aa113c116e6794d995b3d0fa6151c`.
- `client-1.18.2-20220404.173914-srg.jar`: `1203e857332e8d8655beb956dfc62e7fb527ca5419904e48185cc4c5bb0ccd62`.
- Forge client's merged obfuscated-to-SRG TSRG: `ac542ae11c200ae08d1c9bd0fe64de9921af417b53afc48db07350c5d8ef931b`.
- Mojang official client mappings: SHA-1 `a661c6a55a0600bd391bdbbd6827654c05b2109c`.
- `srgutils-0.6.2.jar`: `f10b366cdc4df20de8a50511f49fded5ea0fe8f7a476ff984a12f65a1602533e`.
- `ForgeAutoRenamingTool-0.1.22-all.jar`: `c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679`.

Compose the map with srgutils. Save this as `Mapping.java`:

```java
import java.io.File;
import java.nio.file.Path;
import net.minecraftforge.srgutils.IMappingFile;

class Mapping {
    public static void main(String[] args) throws Exception {
        IMappingFile.load(new File(args[0])).reverse()
            .chain(IMappingFile.load(new File(args[1])).reverse())
            .write(Path.of(args[2]), IMappingFile.Format.TSRG2, false);
    }
}
```

```sh
"$JAVA" --class-path "$SRGUTILS" Mapping.java \
  "$OBF_TO_SRG" "$MOJANG_CLIENT_MAPPINGS" "$SRG_TO_OFFICIAL"
```

The resulting map must hash to `c78cd6741a79f735d8686fb5f3a96143058eb575425b3be37c2e4322de775fd0`.

Make a UTF-8 ordered classpath TSV, with one lowercase SHA-256, a literal tab, and a canonical
absolute JAR path on each line. Start with the publisher patched client, then the clean client SRG,
then Forge universal. Add the installed Forge 40.1.0 `unix_args.txt` entries from
`-DlegacyClassPath` in order, language/runtime JARs, and LWJGL GLFW 3.2.2
(publisher SHA-1 `d3ad4df38e400b8afba1de63f84338809399df5b`). Deduplicate physical paths. For a
real project, include its independently sourced compile dependencies. Use no manifest Class-Path
and no alternate copy of any watched engine or Forge class.

```sh
python3 scripts/forge1192_prepare_old_entity_join_projection.py \
  --base-classpath "$OLD_BASE_TSV" \
  --base-classpath-sha256 "$(sha256sum "$OLD_BASE_TSV" | cut -d ' ' -f1)" \
  --srg-to-official "$SRG_TO_OFFICIAL" --java "$JAVA" --fart "$FART" \
  --output "$FRESH_PROJECTION_DIR"
```

It creates exactly two named native classes, `Level` and `Entity`, from the original patched client
plus original fallback. Expected projection SHA-256:
`e457e82aa18e5800dc98456fc0cc63f964ff0f4ce7068ad36c74943ab6a977d5`.
Use the emitted `old-entity-join-classpath.tsv`, with the projection first. It is **not a whole
historical named SDK**. If the full author graph needs other unavailable named APIs, the rule
refuses rather than partially editing.

## Run the reviewed profile

The target TSV uses the same format. Start with the verified Forge 1.19.2–43.5.0 joined-official
named compile JAR, SHA-256 `17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Include the real EventBus 6.0.3 and ordered compile dependencies. Use the actual full project
source graph and trusted dependencies; do not insert a fake SDK to cover missing symbols.
Pass the independent manifest hashes and paths as one tab-separated JVM property:

```sh
evidence="$(printf '%s\t%s\t%s\t%s' \
  "$(sha256sum "$OLD_TSV" | cut -d ' ' -f1)" "$OLD_TSV" \
  "$(sha256sum "$TARGET_TSV" | cut -d ' ' -f1)" "$TARGET_TSV")"

# The value contains tabs. Keep it in one quoted JVM argument.

"$JAVA" "-Dmodporter.forge1182.privateEntityJoinEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --src "$SOURCE" --out "$OUTPUT" \
  --from forge@1.18.2 --to forge@1.19.2 --experimental --offline --rule-report "$REPORT"
```

The configured profile owns only this legacy event migration. On both real Forge releases,
the separate live dedicated witness tested new entity admission, same-object lookup, cancellation,
and listener priority. It did not test graphics, reload, or `loadedFromDisk=true`.
