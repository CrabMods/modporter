# Local explicit block names: experimental source profile

In the legacy API, assigning an explicit block name does not register the
block. A reverse registry lookup can therefore return null, even when the
original caller would have read an explicit name. This profile migrates the
write and read together through the [shared blocknames library](forge1192-block-names-runtime.md).
It is **off by default** and is separate from the existing native bound-holder
profile.

## Accepted shape

The original method is a top-level class's static, non-generic, no-argument
String method. It already leaves on an unlocked Forge block registry. It then
creates one fresh stock block, assigns its name, and returns a string
projection. For example:

```java
public static String stem() {
    if (!((IForgeRegistryModifiable<?>) ForgeRegistries.BLOCKS).isLocked()) return "";
    final Block local = new Block(Block.Properties.of(Material.STONE));
    local.setRegistryName("example:sub/key");
    return Objects.requireNonNull(local.getRegistryName()).getPath();
}
```

The two calls become `com.modporter.compat.forge1192.blocknames.BlockNames.assign(local, "example:sub/key")`
and `com.modporter.compat.forge1192.blocknames.BlockNames.read(local)`.
The null check and projection stay where the author wrote them. The checker
also accepts the two-string overload and direct construction of a native
two-string resource identifier. On the pinned target, that allocation becomes
the stock `ResourceLocation.fromNamespaceAndPath` factory which directly calls
the same constructor in the same argument order. This avoids using the target
constructor marked for removal. Valid projections are `getNamespace`, `getPath`
and `toString`, with or without an existing one-argument `Objects.requireNonNull`.

String arguments must be literal, explicit, canonical resource identifiers.
Reject ambiguous namespaces, value-qualified static accesses, aliases,
dynamic arguments, deferred execution, unrelated names, arbitrary producers,
subclasses, unknown calls or writes, and comments inside a span that would be
lost. No guard is added. No unproved sibling access is silently ignored.
An ordinary field, a registry freeze alone, or an arbitrary block returned by a
world-generation configuration does not establish this proof.

## Reproduction

Supply the complete reviewed named SDK manifests in this order: Forge
40.0.36, 40.3.0, 43.5.0. Use absolute paths and an isolated project copy,
a JDK 17 compiler, and a filesystem supporting anchored directory operations.
Build the separate Apache-2.0 runtime as documented above. It must be the
exact 7,658-byte SRG artifact:

```
e6f42a7883c97050aa70642f36ea36b0fb93a94773b923eae417b3ac205506b9
```

For example, in Bash, set `ORIGINAL`, `OLD`, `TARGET` to the three manifest
paths and `LIB` to the runtime path. Set `PORTER` to the executable ModPorter
JAR, `PROJECT` to the source tree, and `OUT` to a fresh output path.

```bash
set -euo pipefail
row() { printf '%s\t%s' "$(sha256sum -- "$1" | cut -c1-64)" "$1"; }
evidence=$(printf '%s\t%s\t%s\t%s' "$(row "$ORIGINAL")" "$(row "$OLD")" "$(row "$TARGET")" "$(row "$LIB")")
opt="-Dmodporter.forge1182.localExplicitBlockNameEvidence=$evidence"
route=(--experimental --from forge@1.18.2 --to forge@1.19.2 --src "$PROJECT")
java "$opt" -jar "$PORTER" analyze "${route[@]}" --rule-report analyze.json
java "$opt" -jar "$PORTER" port "${route[@]}" --offline --out "$OUT" --rule-report port.json
```

The entire Java graph must compile on both historical inputs. A staged
postimage must compile against the target plus the exact library and resolve
the same sites, methods, overloads, keys, guards and projection bindings.
Any mismatch holds the profile. Do not mix proof properties. The profile
requires serial stock loading and a compatible runtime for every participant.
It does not install dependencies, alter build scripts, or grant permission to
skip packaging or real gameplay gates. Check all downstream artifacts with the
runtime auditor before use. Prefix diagnostic levels may differ across loaders.
