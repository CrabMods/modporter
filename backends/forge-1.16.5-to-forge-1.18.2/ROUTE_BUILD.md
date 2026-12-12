# Building and invoking the Forge 1.16.5 → 1.18.2 route

This experimental backend is an extra source set in the normal ModPorter build.
It is not a replacement for the Forge 1.7.10 backend or its validation.
Use the upstream workflow for the default build. For **this route's** dependency
preparation use the [shared dependency tools](https://github.com/CrabMods/modporter-dependencies/tree/3fcbb70b66a41482cbea13729066f19a61fad0a4)
at the revision pinned in CI, with the following explicit selectors:

* `--pipeline forge-1.16.5-to-1.18.2`
* `--wrapper gradle/wrapper/gradle-wrapper.properties` for ModPorter.
  For a source or migrated project, pass its own wrapper instead.
* Set `GRADLE_USER_HOME` to the same isolated home used for preparation.

Build ModPorter using its wrapper. The build registers providers through
`src/main/resources/rules/com.modporter.rules.RulePackProvider`; do not add a
second services file to a backend. Do not repurpose the old backend's
`--sdk-lock` for this route. Each profile's documentation specifies its own
compiler inputs.

## Example: validating configured feature declarations

For a supported closed source graph, prepare the external marker as described
in [Configured features](CONFIGURED_FEATURES.md). Set `MODPORTER_JAR` to the executable distribution JAR and invoke the normal CLI:

```sh
java -jar "$MODPORTER_JAR" analyze --experimental --from forge@1.16.5 --to forge@1.18.2 \
  --src "$PROJECT" --route-rule-inputs "$MARKER" --rule-report "$ANALYZE"
java -jar "$MODPORTER_JAR" port --experimental --from forge@1.16.5 --to forge@1.18.2 \
  --src "$PROJECT" --out "$FRESH_OUTPUT" --offline --no-resolve-deps \
  --route-rule-inputs "$MARKER" --rule-report "$PORT"
```

The output directory must be separate from the upstream source. Check reported
errors and skipped forms in addition to the process status. A successful Port is
not proof of a full build, world generation, or save compatibility. Keep any
required but unsupported integration in the acceptance plan rather than
deleting it to make the example pass.
