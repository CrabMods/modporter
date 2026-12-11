# Forge 1.18.2 to 1.19.2: shared singleton block predicate

This opt-in replaces a proven binary `BlockPredicate.matchesBlock(Block, Vec3i)` type selector with the shared runtime selector. It preserves both argument expressions and their original Java evaluation order. The shared implementation invokes Forge's native list overload with `List.of(block)`. Nothing is emitted by the no-profile path. Unsupported method references, static imports, unexpected roles, and target source that does not compile are left untouched. A current source tree already carrying an old generated helper is not automatically cleaned or converted.

Use the exact historical Forge joined named source SDK and target Forge 43.5.0 joined official-named SDK recorded in `SharedPredicateClasspath.java`. For each side, construct a TSV of canonical absolute regular paths, one row per input, containing lowercase SHA-256, a tab, and the path, followed by a final newline. The first row is the respective SDK. The second target row is the exact SRG runtime produced below; do not add the runtime on the historical side. The remaining rows are the audited compiler dependencies in observed order. Do not include duplicate class owners, implicit manifest classpaths or historical file aliases. Pin each TSV itself:

```bash
export JAVA_TOOL_OPTIONS="-Dmodporter.forge1182.sharedPredicateEvidence=$(
  printf '%s\t%s\t%s\t%s' \
    "$(sha256sum "$OLD_TSV" | cut -d' ' -f1)" "$OLD_TSV" \
    "$(sha256sum "$TARGET_TSV" | cut -d' ' -f1)" "$TARGET_TSV"
)"
modporter port --experimental --from forge@1.18.2 --to forge@1.19.2 \
  --src "$INPUT" --rule-report "$REPORT"
```

A selected migration emits only source changes. Build and reobfuscate the resulting project with its normal Forge setup. Use `scripts/forge1192-legacy-predicate-runtime.py build` with Java 17, the named target SDK, ForgeAutoRenamingTool, the reviewed SRG-to-official mapping, the runtime Java source, the audited TSV of target compiler dependencies **excluding** the SDK and runtime rows, and a new output path. Its `package` command only admits the resulting exact runtime SHA. Supply the independently built SRG consumer JAR and its single mod ID. The program adds the exact mandatory runtime dependency and exact Jar-in-Jar range; two products use the same binary. A differently built library with the same version is not accepted by the packaging gate.

The verified scope is stock singleton predicate construction, native codec round trip before world start, source order/exception parity for the measured inputs, and coexistence of two independently migrated consumers. This is not whole-mod, graphical, worldgen-distribution, or save/reopen acceptance.
