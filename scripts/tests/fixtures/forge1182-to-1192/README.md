# Forge 1.18.2 → 1.19.2 scoped route receipts

From the repository root, run the source-only witness replay with an actual ModPorter CLI classpath, not an upstream donor or a test-double CLI. The external source directory contains source files under each label and path pinned in the script. Repo copies of those third-party files are not needed.

```sh
python3 scripts/tests/replay_forge1182_chat.py --kind random \
  --java "$JAVA17_HOME/bin/java" --classpath "$MODPORTER_CP" \
  --sources "$ORIGINAL_WITNESSES" --work-dir "$SCRATCH"
```

Use `--kind chat` for chat factories, `--kind random` for native Java random
sources, `--kind missing` for registry-scoped missing-mappings handlers, or
`--kind registry` for typed Forge registry handle renames. The replay verifies
exact output bytes, immutable offline preview, and no edits on a second run.
The missing-mappings pass refuses subscribers with effects outside their
original per-registry loop. The Forge 43.5.0 typed getter returns an empty
list for a non-matching registry key. None of these source fixtures claims
whole-project compilation or native Forge event delivery.

Given a genuine Forge 1.19.2 43.5.0 mapped-official target classpath with its real dependencies, verify the actual linked callback and the scoped draw sequence with:

```sh
"$JAVA17_HOME/bin/javac" --release 17 -proc:none -classpath "$FORGE1192_CP" \
  -d "$SCRATCH" scripts/tests/fixtures/forge1182-to-1192/ExactAnimationRandomProbe.java
"$JAVA17_HOME/bin/java" -Xverify:all -cp "$SCRATCH:$FORGE1192_CP" ExactAnimationRandomProbe
```

The probe checks declared and inherited native descriptors, two producer return descriptors and 2,880 small-bound/boolean/float/double draws for the mapped target's LegacyRandomSource versus JDK Random. It does not assert that all possible target runtime random providers use LegacyRandomSource, nor perform a server, world, game or render test.
