# Explicit signed ItemStack count reads

Choose this profile only for source that needs the old public **signed int**
value, not the new notion of a nonempty stack. The default route and the
2.0, 2.1 and 2.2 selectors are unchanged. This is a standalone source
profile, not a deployment action.

## Inputs

Use a full JDK. Keep all Java source under `src/main/java`, at most 256
units and 4 MiB in total. Put the selector, SDKs and catalog outside the
project. The selector is UTF-8 text with LF line endings, one role per line.
Line 1 and line 4 are literals. Each remaining line is an absolute physical
path to the corresponding verified JAR, not the label shown here.

1. `forge1122-typed-signed-stack-count-v1`
2. Forge 1.8.9 2318 stable_22 named SDK
3. Forge 1.12.2 2859 snapshot 20171003 named **client** SDK
4. `forge189-1122-linux-client-compile-support-v1`
5. old log4j-api 2.0-beta9
6. old netty-all 4.0.23.Final
7. old lwjgl 2.9.4-nightly-20150209
8. target log4j-api 2.8.1
9. target netty-all 4.1.9.Final
10. target lwjgl 2.9.4-nightly-20150209
11. old Guava 17.0
12. target Guava 21.0

Build [2.3.0](../../runtime/v2.3.0/README.md) using its pinned recipe.
Copy this directory to an external location without changing the catalog
or receipt bytes. Place the resulting runtime at this relative path:

    m2/com/modporter/forge1122-legacy-runtime/2.3.0/forge1122-legacy-runtime-2.3.0.jar

Set `CATALOG` to that copy's `catalog.json`. The catalog binds the public
runtime source revision, package, version, expected artifact, and immutable
validation receipt. The receipt contains hashes, not redistributable game
data. Rehashing another JAR in a local catalog cannot authorize it.

    modporter analyze --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --route-rule-inputs "$SELECTOR" --port-catalog "$CATALOG" \
      --rule-report "$ANALYZE_REPORT"
    modporter port --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --out "$PORT" --offline --no-resolve-deps \
      --route-rule-inputs "$SELECTOR" --port-catalog "$CATALOG" \
      --rule-report "$PORT_REPORT"

Supply the same selector and catalog as
`MODPORTER_FORGE189_STACK_COUNT_INPUTS` and
`MODPORTER_FORGE189_STACK_COUNT_CATALOG` for the focused JUnit tests.
A rejected Port may already have copied the source project; check the exit
status and diagnostics before using any output.

## Semantics

An ordinary read such as `stacks[index++].stackSize` becomes one call to
`com.modporter.runtime.forge1122.legacy.nativeevents.LegacyStackCount.read`
with the literal token `"forge1122-native-stack-count/2"` and the unmodified
receiver expression. The helper reads the native int field once. It does
not inspect cached emptiness, clamp negative counts, mask damage, or
convert null to the EMPTY singleton. The receiver is evaluated once at
the original expression site, including inside conditional and nested
reads. A null receiver still throws.

Two javac graphs bind the source and proposed result with annotation
processing and external source search disabled. The rule requires the exact
binary ItemStack field and type. Accepted receiver forms include a declared
stack parameter, local or field, an array element with the exact stack type,
and a source-declared non-generic, non-varargs method returning that type.
Surrounding call, method, constructor, reference and field selections are
compared. Reversing the boundary edits must reconstruct the original source
exactly. The complete graph is checked again before publishing any edit.
An already converted graph must pass the reverse and forward checks.

A field update, a direct call such as `splitStack`, a cast receiver or
an ambiguous field boundary does not get approximated. Other source-owned
fields with the same name are not count reads. Do not treat this rule as
an inventory converter: a caller is responsible for the same stack identity,
raw count and null policy on both sides. An equivalent method signature is
not proof that an external producer follows those conventions.

Compile the consumer with the pinned runtime, and install it once on each
physical side. Installing the AT widens the visibility of the mutable count
field globally. The rule does not write that field, repackage the runtime,
alter a game JAR, or silently enable a different runtime. The stock target
getter is not a fallback: it returned zero instead of the signed field in
70 of 192 native observations. With only that AT entry removed, both
physical sides reject direct access. The regular server loader and the
early headless client probe have different scope; the latter also requires
the exact physical runtime on its probe classpath. Neither is a GUI or
a gameplay test.

## Scope of the ordinary-route check

Compile the old Java sources and the ordinary Port result separately with
JDK 8, `-proc:none -Xlint:all -Werror`, the corresponding SDKs, and only on
the target, the pinned runtime. The five source units in the scoped check
exercise a typed inventory getter followed by a two-int callback, a ternary
and signed minimum, a comparison, and an independent order/overload control.
The eight GETFIELD sites become eight helper calls in the same methods.
Do not include a hand-rewritten target in the comparison.

Using the physical launch procedure from the runtime README, pass counts
from the signed int extrema through zero to both sides, on two item types
and at damage 0, 1, 65535, 65536 and -1. Compare receiver identity, getter
and callback order, int-versus-long overload selection, and nested reads.
The three observed outputs matched on 160 order rows, 5,600 checked branch
values, null, an exception from the getter, and a failing read after
post-increment. The intact separate split-and-clear callback was refused:
a split of three from eight preserved the amounts but not the result's
animation counter. These results cover reads only, not a whole mod.
