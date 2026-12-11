# Detached PackOutput JSON paths on Forge 1.19.2

The explicit reviewed Forge backport profile
`PUBLISHER_1201_TO_FORGE_435_DETACHED_PACK_JSON_PATH` is available through
ordinary ModPorter `--experimental --route-rule-inputs`. It does not run by
default and adds no runtime, data-provider lifecycle, or file writes beyond
the normal CLI source staging operation.

The scoped rewrite accepts one direct return using fresh native PackOutput
created from platform `Path.of` with a literal, a native target enum constant,
a literal relative subdirectory, and a freshly constructed native
ResourceLocation as the argument to `json`. It computes the destination root
first; evaluates the original location constructor once; then calls
`resolve(namespace)`, `resolve(folder)`, and `resolve(path + ".json")` in that
order. It never normalizes or changes the representation of the resolved
path, changes a callback's execution phase, or implements a different data
output scheme. DATA_PACK, RESOURCE_PACK and REPORTS retain the stock
`data`, `assets` and `reports` directories.

Two-sided staged Java verification and exact classpath pins bind the native
constructor, methods, three stock enum roles and platform Path. The original
stock named projection is the existing 328-declaration
`derive-official-modern-biome-closure.py … structure-command-reference` output
with SHA-256 `265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646`;
the full named Forge 43.5 SDK is pinned at
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
The route rejects stored or custom providers, nonliteral roots or folders,
dynamic target roles, reused location objects, unsupported source syntax,
shadowed native/platform bindings and any independent stage drift.

Replay `verify-detached-pack-json-ordinary.py JAVA CLI_CP MODERN_TSV TARGET_TSV
FRESH_DIRECTORY`. The three pack roles go through ordinary Port; the dry run,
default or refusal cases create no output directory. This is not a
whole-project transaction assertion. The three emitted Java files independently
compile and execute against the verified target SDK. The target SDK emits
its existing ResourceLocation deprecation warning; the migration preserves
the original constructor and does not suppress the warning.

`verify-stock-pack-json.py JDK17_BIN FORGE47_3_INSTALL FORGE43_5_INSTALL FRESH_OUT`
replays 1,728 observed identical stock path cases across Unix and ZIP
filesystems, using actual release classes and Java 17. No world or game GUI
is started. This is a path-construction rule only. Public PackOutput APIs,
stored providers and the full author datagen callback remain outside it.
It does not warrant input paths from an untrusted source or claim the
resulting files were ever opened by a data generator.
