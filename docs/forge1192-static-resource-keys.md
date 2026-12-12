# Forge static resource key construction, 1.18.2 to 1.19.2

`forge-typed-static-resource-key-factory` is an opt-in ordinary Analyze/Port
rule. It also participates in the closed JEI registration transaction.

Forge 43.5.0 marks `ResourceLocation(String,String)` for removal. The
verified `ResourceLocation.fromNamespaceAndPath(namespace,path)` is a public
static factory that constructs a fresh value with the same two-string
constructor. It does not intern, parse a combined string, return null on
failure, or supply a namespace. The rule changes only the creation prefix:

```java
static final ResourceLocation KEY = new ResourceLocation(MOD_ID, /* keep */ "icons/name");
// →
static final ResourceLocation KEY = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(MOD_ID, /* keep */ "icons/name");
```

## Proof boundary

Only explicitly initialized static final fields on top-level owners qualify.
Both arguments must be string literals or static final compiler constants
with direct, unevaluated qualifiers. The identifiers have to be nonempty
and valid as written. Anonymous classes, single strings, dynamic values,
evaluated qualifiers and comments or escapes inside the replaced prefix are
not silently changed. The narrow profile blocks the whole group when an
unsupported static resource constructor is present. Existing stock factory
calls are not additional changes.

The rule reattributes the full postimage against the target. An apparent
fully qualified name can be an expression starting with a field called
`net`. The target must bind to the real external stock factory and the same
declared field, literal key and untouched argument text. A Java program
where the naive replacement compiled but changed two IDs to null was
refused without changing either declaration. Two further inputs with 192
declarations retained 192 object identities and 48 map keys, including
repeated IDs and the original order of replacement in a map. A caller built
against the old classes produced identical ordered results with both
published platform classpaths. No world or registry load is claimed.

## Inputs

Prepare two six-role manifests with
`scripts/forge1192_prepare_player_interaction_roles.py --profile resource-keys`.
Use the three-role old and target base manifests, original named 40.3.0
input and target remapping inputs from the interaction guide, plus DFU
4.1.27 and 5.0.28 and Brigadier 1.0.18 as `--old-dfu`, `--target-dfu` and
`--brigadier`. No JEI, foreign owner or replacement SDK is needed or allowed.

For the experimental Forge 1.18.2 to 1.19.2 route, pass JVM property
`modporter.forge1182.staticResourceKeyEvidence`. The value is the
tab-separated old manifest SHA-256, old manifest absolute physical path,
target manifest SHA-256 and target manifest absolute physical path.
Use only one profile. For a JEI registration graph use
[the combined profile](forge1192-jei-recipe-registration.md) instead.
Focused JUnit uses `modporter.test.staticKeysOldManifest` and
`modporter.test.staticKeysTargetManifest`. No property enables the rule by
default.

