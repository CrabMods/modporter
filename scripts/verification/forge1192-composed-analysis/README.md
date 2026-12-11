# Analysis-only Forge 1.19.2 coordinate and LEVEL_STEM composition

The explicit profile token is
`PUBLISHER_1201_TO_FORGE_435_COORDINATE_LEVEL_STEM_ANALYSIS`. Supply it in the
existing reviewed-route manifest, with `--experimental --route-rule-inputs`
on normal `analyze` or `port --dry-run` for `forge@1.20.1` → `forge@1.19.2`.
Normal `port` Apply rejects this token before ProjectCopy, including with a
fresh explicit `--out`. There is no generated candidate or combined write
mode. The existing individual reviewed profiles and unconfigured defaults
continue to behave as before.

The closed Java manifest and ForgeGradle envelope are the same as for the
individual profiles. This profile admits one coordinate file and one
different Java file containing the single authenticated LEVEL_STEM factory or
native RegistryAccess lookup. The files may reference one another; the
original and the jointly staged target are each checked as one complete Java
graph. Exact pins and both span proofs are required; other registry roles,
same-file composition, partial plans, invalid class origins, custom/unknown
roots, and changed source files are not admitted. A temporary target graph
is private compiler input only. Explicit CLI report options still write to
their usual requested report file destinations.

The modern classpath in manifest order is the same coordinate-derived
97-class publisher declaration jar as in the coordinate profile, followed by
the nominal registry profile's fastutil, DFU, Guava and Gson in their
existing order, followed by JSR305 3.0.2. Its 78 nominal declarations are
byte-identical within the 97; do not concatenate the two declaration jars.
The target classpath is the existing pinned named target Forge jar, the
target DFU and that JSR305. The Java profile enforces all ordered SHA-256
values, not paths, and the resolver checks actual artifact bytes. Use the
adjacent documented publisher derivations rather than distributing vendor jars.

Run `verify-composed-analysis.py` with an unused evidence directory,
a JDK 17 home, the actual before/after CLI classpaths, the pinned coordinate
declaration jar, JSR305 jar, and the two previously documented nominal
registry compiler manifests (each entry `SHA256<SPACE>absolute-path`).
The test exercises both actual entry points, two native key consumer forms,
an unchanged no-profile report, wrong provenance, a changed complete source
graph, and rejection before creation of an Apply output. A successful group
is one accepted analysis outcome; its two per-file plans are in `--report`
notes, not duplicate ordinary `Change` entries or materialized edits.
No new full Forge installation, app package or runtime claim follows.
