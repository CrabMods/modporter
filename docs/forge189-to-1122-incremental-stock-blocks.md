# Incremental stock fields and primitive floor: Forge 1.8.9 to 1.12.2

Use ordinary Analyze or Port with `--experimental` and an external
`--route-rule-inputs` file. Select
`forge1122-typed-incremental-stock-blocks-v2` on line one of the
[twelve-line compiler manifest](forge189-to-1122-partial-primitive-math.md).
Use the [CLIENT compiler SDK](forge189-to-1122-typed-guibutton-position.md),
not the server or joined archive. No runtime candidate is accepted.

This opt-in profile extends the [incremental armor-index scope](forge189-to-1122-incremental-armor-index.md).
It reuses the [191-field registry audit](forge189-to-1122-stock-blocks-cohort.md)
and requires the same binary owner, modifiers, descriptor and explicit type
qualifier for each field before and after staging. The two compiler exports
have identical `net/minecraft/init/Blocks.class` bytes (SHA-256
`6bf947a7d3f896b4e3de7e363c9294c3a02b27ccacf1c51cefac521fd53da0e6`).
All seven descriptor-changing doors, static Blocks imports and evaluated
qualifiers are held. This includes a door or a static import with no other
eligible site. Names on an unrelated author type are not native fields.

The new math case is `MathHelper.floor_double(double)` to
`net.minecraft.util.math.MathHelper.floor(double)`, SRG `func_76128_c`,
descriptor `(D)I`. Both compilers must attribute the **argument expression**
as primitive double. The target has a float overload: a bare int 16777217
would return 16777216 after a naive rename, rather than 16777217. Implicit
widening, boxing and descriptor changes cannot use this case. The older
float, ceil and clamp contracts retain their original checks.

Every old Java unit has to attribute against the pinned compiler. The staged
target rechecks bound sites and unrelated diagnostic counts. An unrelated
target failure can remain. The pass checks all files before writing and
atomically replaces individual files, not an entire project. The inherited
route still runs its other rules (including independent holds); a positive
rule count is **not** a successful Port or proof of a target build. The
single-unit server selector, earlier incremental profiles and default route
are unchanged. No gameplay, renderer, save or full Gradle result is implied.

## Replay the native double-floor differential

Set `MODPORTER_FORGE189_STOCK_COHORT_INPUTS` to the manifest above for the
focused `ForgeTypedIncrementalStockBlocksPassTest`. For a Linux native
comparison, start in this repository with `JAVA8_HOME` pointing to a full
JDK 8 and `CLI` to the ordinary ModPorter executable:

```bash
set -euo pipefail
config=$MODPORTER_FORGE189_STOCK_COHORT_INPUTS
mapfile -t p < "$config"
test "${#p[@]}" = 12
test "${p[0]}" = forge1122-typed-incremental-stock-blocks-v2
left="${p[1]}:${p[4]}:${p[5]}:${p[6]}:${p[10]}"
right="${p[2]}:${p[7]}:${p[8]}:${p[9]}:${p[11]}"
d=$(mktemp -d)
src=src/main/java/cohort
mkdir -p "$d/before/$src" "$d/old" "$d/new"
cp src/test/resources/com/modporter/rules/forge189to1122/FloorCheck.java "$d/before/$src/"
"$CLI" port --from forge@1.8.9 --to forge@1.12.2 --experimental \
  --src "$d/before" --out "$d/after" --offline --no-resolve-deps \
  --route-rule-inputs "$config" --rule-report "$d/report.json"
run() {
  "$JAVA8_HOME/bin/javac" -proc:none -encoding UTF-8 -source 8 -target 8 \
    -Xlint:all -Werror -classpath "$1" -d "$d/$2" "$d/$3/$src/FloorCheck.java"
  "$JAVA8_HOME/bin/java" -classpath "$d/$2:$1" cohort.FloorCheck > "$d/$2.raw"
}
run "$left" old before
run "$right" new after
cmp "$d/old.raw" "$d/new.raw"
test "$(wc -l < "$d/new.raw")" = 16405
sha256sum "$d/old.raw" "$d/new.raw"
```

The inputs cover infinities, NaN, signed zero, integer overflow boundaries,
float precision boundaries, and deterministic binary64 and fractional values.
The counter checks single evaluation. On Linux 8u514 both native streams had
SHA-256 `f9c190b9a707ae039029b8a5ae7a66ef2714366d03250b8d4a26f91c22ed97f3`.
