# Forge 1.19.2: explicit pre-registration block names

This is a companion library, not a new source-edit permission. The default
rules, the proven bound-state profile and its refusal of unguarded paths stay
unchanged. An absent holder is not proof that a block never had an explicit
name. Conversely, assigning a name is not the same as registering a block.

## Domain

Use one shared implementation for the entire block domain. The native active
bound holder takes priority. A still-unbound instance may carry its own weak,
identity-keyed pre-name. The table does not call user equality, hash code or the
virtual built-in-holder accessor. It is not a registry, serializer or side table
for arbitrary resource keys. Its values are validated by the target's stock
prefix routine in the calling Forge context.

The API supports reads and fluent assignments by spelling, namespace and path,
or resource location. Verify all producers, aliases and readers before moving a
domain. Only serial lifecycle calls on stock block registrations are in scope.
Reject unknown producers, owner/receiver substitution, unsynchronized concurrent
registration, entry replacement or forced removal, rebinds, persistence of
pre-names, reflective access, and identity-sensitive comparisons of returned
keys. In particular, do not infer origin from a world-generation class name,
a registry freeze or an arbitrary block state. Do not add a guard that silently
drops formerly accepted values.

A frozen stock block registry rejects removal, including the test's own active
entry. This is not evidence for a registry that permits removal. Unregistered
late instances remain unbound even after explicit assignment. The older loader
logged alternate-domain registration hints at INFO while the target uses DEBUG;
logging parity is **not** promised. Null and invalid inputs are checked by
exception type; duplicate-name diagnostics are checked separately.

## Building and auditing

Use JDK 17 and the reviewed Forge 43.5.0 named SDK. The compile manifest
excludes the SDK itself and contains the remaining 100 stock entries in original
order: a SHA-256, a tab and an absolute path per line. The builder checks both
each file and the aggregate ordered digest, including the Guava library required
for inheritance resolution. Do not merge the runtime class into application
packages. The two consumers must depend on the same JarJar identity, exact
version and digest. Neither the library nor its probes are built into the
porter.

The command examples use Bash and Python 3.11+. Set `JDK`, `SDK`, `CP`,
`MAP`, and `FART` to absolute local input paths: JDK 17.0.19, the named
SDK, the UTF-8 tab-separated manifest, the SRG-to-official mapping, and
ForgeAutoRenamingTool 0.1.22 (all). No installer, credentials, or generated
game files belong in this tree. Use a clean checkout with original LF bytes.

```bash
set -euo pipefail
B=backends/forge-1.18.2-to-forge-1.19.2/compat/legacy-blocknames-runtime
SRC=$B/src/main/java/com/modporter/compat/forge1192/blocknames/BlockNames.java
ACT=$B/src/probe/java/proof/blocknames
H=scripts/forge1192-legacy-predicate-runtime.py
OUT=$(mktemp -d)
python3 "$H" build --family blocknames --java "$JDK/bin/java" --named-sdk "$SDK" \
  --mapping "$MAP" --fart "$FART" --compile-manifest "$CP" --source "$SRC" \
  --output "$OUT/runtime.jar"
```

The Apache-2.0 runtime contains exactly one implementation class, a manifest,
Forge metadata, typed pack metadata, and the repository LICENSE and NOTICE.
The build requires the reviewed files in their original project locations.
Runtime SHA-256:
`e6f42a7883c97050aa70642f36ea36b0fb93a94773b923eae417b3ac205506b9`.

## Standalone packaging test

The probes are separate from production sources. Compile each actor against the
named SDK; use the named writer only while compiling and mapping the reader.
Do not put named and SRG versions together. The helper below only packages and
audits the class files; it cannot issue game evidence.

```bash
mkdir "$OUT"/{empty,names,writer,reader}
mapfile -t DEPS < <(cut -f2 "$CP")
STOCK="$SDK:$(IFS=:; echo "${DEPS[*]}")"
opts=(--release 17 -encoding UTF-8 -g:none -proc:none -implicit:none
      -Xlint:all,-processing,-classfile -Werror -sourcepath "$OUT/empty")
"$JDK/bin/javac" "${opts[@]}" -cp "$STOCK" -d "$OUT/names" "$SRC"
"$JDK/bin/javac" "${opts[@]}" -cp "$OUT/names:$STOCK" -d "$OUT/writer" "$ACT/writer/Writer.java"
"$JDK/bin/javac" "${opts[@]}" -cp "$OUT/names:$OUT/writer:$STOCK" -d "$OUT/reader" "$ACT/reader/Reader.java"
for part in names writer reader; do
  "$JDK/bin/jar" --create --file "$OUT/$part.jar" -C "$OUT/$part" .
done
libs=(--lib "$SDK")
for dep in "${DEPS[@]}"; do
  case "${dep##*/}" in
    eventbus-*.jar|fmlcore-*.jar|fmlloader-*.jar|javafmllanguage-*.jar|forgespi-*.jar)
      libs+=(--lib "$dep") ;;
  esac
done
libs+=(--lib "$OUT/names.jar")
for role in writer reader; do
  if [[ "$role" = reader ]]; then libs+=(--lib "$OUT/writer.jar"); fi
  "$JDK/bin/java" -Xmx305m -jar "$FART" --input "$OUT/$role.jar" \
      --output "$OUT/$role-srg.jar" --map "$MAP" --reverse --threads 1 "${libs[@]}"
  unzip -p "$OUT/$role-srg.jar" "proof/blocknames/$role/${role^}.class" > "$OUT/$role.class"
done
python3 scripts/forge1192_block_names_pair.py --helper "$H" --runtime "$OUT/runtime.jar" \
    --writer "$OUT/writer.class" --reader "$OUT/reader.class" --out "$OUT/assembly"
```

Only `ok-writer.jar` and `ok-reader.jar` in the test output are the packaged
actors. Other files include intentional rejection inputs. Each actor carries
one nested runtime under `META-INF/jarjar`. Do not install a second copy
beside them. The audit checks the class-file method references, dependency,
JarJar transform flag, version and nested bytes. It does not verify bytecode
reachability or prove all producers of names have been migrated.

## Native verification boundary

The two actors communicate through distinct objects, not through a common key
or a test-provided copy of the result. The writer assigns three names by three
overloads to *unregistered* blocks after the registry freezes. The reader must
see three separate mod files, three unbound instances, and exactly these values
from the shared implementation, in order:

```text
BLOCK_NAMES_PAIR|data|0|mp_names_reader:one
BLOCK_NAMES_PAIR|data|1|mp_names_reader:two
BLOCK_NAMES_PAIR|data|2|mp_names_reader:one
```

For the named Forge 43.5.0 data lane use three distinct development roots:
the runtime resources with its named class and each actor's final metadata
with its own named class. Exclude JarJar metadata and nested payloads in
this development layout only. Select `forgedatauserdev`,
`--mod mp_names_reader --server`. Reject duplicate, missing or out-of-order
markers, any loader failure, or a nonzero exit. The dedicated-server listener
uses mode `dedicated`, not `data`: it requires its own run with the two actual
SRG packages. Neither lane proves world-generation behavior, player placement,
a graphical client or whole-mod acceptance.
