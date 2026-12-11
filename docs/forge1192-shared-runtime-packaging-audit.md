# Forge 1.19.2 shared compatibility packaging preflight

After your independent SRG consumers are built and their runtime libraries have been embedded, run:

```bash
python3 scripts/forge1192-legacy-predicate-runtime.py audit \
  --consumer "$FIRST_OUTER_JAR" --consumer "$SECOND_OUTER_JAR"
```

Use a separate `--consumer` argument for each outer mod JAR. This is read-only and does not launch a game or modify archives. The JSON receipt includes checked outer SHA-256 values, the known compatibility families and exact runtime digests, and any refusal categories. A rejection exits nonzero. Unknown or malformed archive input also exits nonzero and is not an acceptance receipt.

The preflight currently knows the reviewed Forge 43.5.0 predicate, no-player durability, and legacy tool-action runtimes. It checks their actual embedded bytes in addition to exact Jar-in-Jar coordinates, version pins, dependencies and binary class references. A validated version string is not a substitute for the expected digest. It also rejects split packages in the reserved ModPorter compatibility namespace and detects retired per-mod copies, including the held Ore helper.

An acceptance receipt applies only to the listed bytes and known packaging scope. It does not cover unlisted mods, third-party split packages, external dependency installation, native loading, or a world. In particular, detecting a retired Ore helper does not make that migration eligible. Attach the receipt to the artifacts you separately run on stock Forge.
