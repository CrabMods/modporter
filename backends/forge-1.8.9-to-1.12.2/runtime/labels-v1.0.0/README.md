# 2318 deferred Block names on Forge 2859

This optional module supports **default names for blocks**. It does not convert
language packs, translations by locale, Item or ItemStack naming, or general
LanguageRegistry clients.

On 2318, the static Object/String overload dispatches to the Block branch.
That branch evaluates the virtual unlocalized-name getter once and stages
`<result>.name` in a default Properties table. It does not update either active
translator. A later resource reload first populates the client Locale. Defaults
are merged into missing keys, then StringTranslate replaces its active table
from that same map. This matters for late writes, duplicate names, packs with
different languages, removing a pack, and null arguments.

The 2859 module stores those defaults separately. Its early transformer accepts
one exact physical LanguageManager preimage at index 1001. It inserts only
DUP and the static `NativeLabels.fillMissing(Map)` call before the verified
LanguageMap replaceWith call. Both translator consumers then observe the
same map. The transformer checks the owner, descriptor, field accesses, load
order, duplicate calls and stack capacity. It removes those two instructions
from a fresh parse and checks that the rest of the normalized class did not
change. Unknown or already-patched bytes are rejected. No client type is
resolved by the common label store. No reflection, dynamic access or mock
game class is used. This does not make Forge's own loader implementation
part of the compatibility code.

## Offline build

Use an empty output path, Temurin 8u514-b01 and the exact inputs pinned in
`build-local.py`. The named input is the 2859 **client** compiler projection,
not the server projection. No SDK, Minecraft code, tool or probe is embedded.

    python3 build-local.py --java-home "$JDK8" --old "$FORGE_2318_STABLE22" \
      --named "$FORGE_2859_CLIENT" --minecraft "$MOJANG_SERVER_1122" \
      --asm "$ASM_DEBUG_ALL_52" --launchwrapper "$LAUNCHWRAPPER_112" \
      --output modporter-language-labels-1.0.0.jar

The build checks the original client handoff, validates the named target
shape, rejects altered and repeated preimages, and rewrites exactly one
virtual Block getter reference to its runtime SRG name. The output SHA-256 is
`0ad0ac509d4949b82c2dfd94d49eaf57cbc9197751e5b75e6fd400e199a6ba11`.
Use this exact library for compilation and install one copy as an early
FML mod on each physical side. The source passes do not install it.

## Source profiles

* `forge1122-typed-incremental-block-labels-v1`: use the ordinary first
  twelve compiler-input lines with this selector on line 1. Do not select
  an event runtime.
* `forge1122-typed-incremental-biome-block-labels-v1`: start with the
  thirty-line gameplay biome membership contract, replacing only the
  selector on line 1. Keep its required 2.2.0 decoration catalog.

In each case append two lines: `forge1122-native-language-labels-runtime/1`
and the absolute canonical path to the exact external module. The scanner
requires the explicit import, type-qualified static call, exact overload,
Block and String formal parameters or locals, and a direct statement.
It keeps both operands and the original argument trivia. It checks the
new import, owner, ABI literal, descriptor and bindings in a separate target
attribution. It does not turn an unknown Object into a Block or infer labels
from the registry path. Other LanguageRegistry uses in the selected file,
receiver expressions, casts, imports of individual methods and method
references are held. The standalone profile also requires a fully attributed
target. A scoped gameplay conversion may still have unresolved unrelated
target APIs. Neither profile is enabled by default.

## Behavioral check

`proof/render.py {old,direct,client} <fresh-directory>` renders an isolated
test consumer and its two-language resource pack. Compile with Java 8,
`proof/Delegate.java` and the corresponding authentic SDK. For 2859 bind
the entry's Minecraft methods and fields (including the overridden
Block getter) to their SRG descriptors using the authenticated MCP table.
Use a clean game directory per variant with its own rendered pack.
Launch `net.minecraft.launchwrapper.Launch` with the physical client
classpath and `--tweakClass check.boot.Delegate`. The delegate uses the
ordinary client FML tweaker and selects only the test entry after injection.
Use no extra module for the old run. For the direct-injection control only,
put the compiled `proof/Probe.java` in its own JAR as
`FMLCorePlugin: proof.labels.Probe` and retain the actual input fingerprint.
Run the client variant with only the pinned runtime. Each writes labels.obs.
Check the completed captures without rerunning a loader:

    python3 proof/verify.py --old old/labels.obs --direct direct/labels.obs \
      --client client/labels.obs --runtime modporter-language-labels-1.0.0.jar \
      --raw client-loader.log

The baseline and corrected client agree on all 22 records. Immediate
LanguageMap injection differs on 14. These are physical client-side
resource loading, virtual dispatch and translation checks, not GUI startup,
full mod installation, server behavior, or game acceptance.
