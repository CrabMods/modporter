# Reviewed Forge allow-empty list config adapter

Select `PUBLISHER_1201_TO_FORGE_435_CONFIG_LIST` explicitly for Forge
1.20.1 → Forge 1.19.2. The pure source rule adapts one narrow native
`ForgeConfigSpec.Builder.defineListAllowEmpty(String,List,Predicate)`
role to `defineListAllowEmpty(List<String>,Supplier<List>,Predicate)`.
It invokes a private source-local helper with the original receiver,
path, list and validator evaluated in the same order, before splitting
the reviewed simple dotted path. The old supplier captures the original
evaluated list; it does not reconstruct, clone or delay that default.
No runtime library, config format rewrite or global config adapter is used.

The receiver must be a native builder freshly constructed by the same
closed Java source, directly or through a single proven stable method
local. A finite set of exact fluent methods with literal arguments is
admitted only when attributed to the genuine binary Forge owner on both
sides. Do not rewrite an external/dynamic builder, authored overrides,
arbitrary dynamic paths, method references, or a different overload.
The real author config call motivated this adapter; its open constructor
input is not claimed to be within the closed scope.

Run `verify-config-list.py <java17> <normal-cli-classpath> <modern-tsv>
<target-tsv> <new-output-root> [cases...]` using standard ordered
`sha256<TAB>artifact path` files. First original entry is the genuine
Forge47.3.0 universal
`a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c`;
first target is genuine Forge43.5.0 official-named
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Include the corresponding existing Forge and NightConfig compiler
dependencies, not alternate copies of ForgeConfigSpec. No binary SDK
is redistributed.

Two ordinary Port scopes succeed, four refusals happen before output
copy, default and reviewed Analyze are non-writing. Actual target
javac refuses the original overload but accepts exact ordinary emitted
source with `-Xlint:all -Werror`. A pure JVM test of that generated
source confirms path, original list identity and order of appearance
of the list expression and validator, matching original output:
`74f70175a3d57244fb0962ada82e82a3bb096d1a1bd82cad45ca69e2c1f288a8`.

For native config correction replay use the supplied `ConfigTrace.java.in`,
replacing `@ARGS@` with `"options.values", defaults` on the original
and `List.of("options","values"), () -> defaults` on the target. Compile
and run against each exact Forge classpath and its NightConfig.
The 32 complete rows (including empty config entry, partially valid
list, wrong value type, absent entry, comment, callback count, default
reference and mutation) match SHA-256
`68aff5333f5567978563381c49494bb10224de9a3acc0a5c480b74e780af6780`.
No game launch, user config edit or claim about open module lifecycle.
