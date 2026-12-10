# Forge 1.19.2 categorized datagen runtime 1.1.0 (source only)

Coordinate: `org.modporter.compat:forge1192-categorized-datagen-runtime:1.1.0`.
Same group/artifact as 1.0.0; the original 1.0.0 is immutable.
Neither the kit nor its build enables any ModPorter profile. The production
profile must remain disabled by default; tool-side version approval is separate.
The recipe-runtime source has no consumer names or author content.

## Rebuild the exact artifact

Prerequisites are Python 3.11+ on Linux x64, the locked Temurin 17.0.19+10 JDK,
and an official ForgeGradle 6.0.54 development environment with Forge
1.19.2-43.5.0 / official 1.19.2 names. Generate the mapped Forge development JAR,
client-extra and `createMcpToSrg/output.tsrg` through ForgeGradle, and retain the
ForgeDataUserdev compile dependencies. Supply the Mixin 0.8.5 processor and Forge
Auto Renaming Tool 0.1.22 all from their official tool repositories. This script
does not download, modify, stage, or distribute any third-party dependencies.

Write the 104 classpath file paths in the exact ordered `compileClasspath`
listing from `build.lock.json`, one path per line. The lock records the original
build inputs by basename and SHA-256, without machine paths. Do not substitute
a different Forge development JAR, classifier, dependency version or mapping.

```sh
python3 build_runtime.py --jdk "$TEMURIN17" \
  --classpath-file "$LOCAL_FORGE_CLASSPATH_LIST" \
  --processor "$MIXIN_AP" --mapping "$FG_MCP_TO_SRG" --fart "$FART" \
  --out "$NEW_OUTPUT_DIRECTORY"
```

Use `--check-inputs` instead of `--out` for validation without writing anything.
The task runs the real Mixin annotation processor, builds the deterministic named
intermediate, then invokes Forge Auto Renaming Tool with official MCP-to-SRG
mappings. It fails unless the artifact, named intermediate and refmap all match
the lock. Never install the named intermediate in a normal Forge instance.
Machine-local stdout/bytecode receipts belong in the output directory only.

The verified release artifact is 35,353 bytes,
SHA-256 `649ae5c88ec08eafcca00775467200d50aeb6a90fc5c8cb07c369b2eadd0e2b7`.
The unchanged 1.0.0 artifact SHA-256 is
`896f20a47b1f665ccc2b703323e9aca2ae047f53bf6cdc30975c6618a6403a67`.
Forge's selector rejects exact mixed `[1.0.0]` and `[1.1.0]` in either order.

## Verified scope

Two separately generated ModPorter example projects succeeded under actual
ForgeGradle `compileJava`, `jarJar`, and `reobfJarJar`. Stock Forge 43.5.0 loaded
both unchanged and resolved a single shared runtime module. Separate genuine
ForgeDataUserdev server/client runs regenerated each project's two recipes and
two matching advancements on the server side; client-only produced none.
See `verification.json` for reproducibility receipts, not embedded logs.
This is a recipe/datagen component proof, not creative UI, obtaining a smithing
template in gameplay, or any full-mod acceptance. The project must not impose
these runtime semantics on other mod inputs without typed proof.
