# Forge 1.8.9 to 1.12.2: observed Java compiler input receipt

The typed client field union preview can check a caller-supplied, explicitly selected observation of a root author's Java compile inputs during read-only Analyze. This mode does not launch Gradle or execute/reinterpret project scripts. The receipt, and its SHA, do not authenticate its producer, establish that a particular Gradle command ran, or authorize writes or dependencies. It is supplementary evidence about which physical sources the caller observed. The pinned compiler SDKs and any separately pinned support libraries are the only type authorities.

Start with the existing profile, absolute old named SDK, and absolute target named SDK lines. Add two lines: the absolute canonical physical receipt path and the lower-case SHA-256 of its exact contents. This profile is Analyze-only; its five-line input deliberately uses the named SDKs without support libraries. A normal Port refuses it before any rule writes. Three-line inputs keep the current static-topology/source-only behavior.

The UTF-8 receipt is canonical LF text. Its first line is `modporter.observed-java-inputs.v1`; all following records are sorted by full line and tab-separated:
- `root<TAB>src/main/java` (or another project-local `src/` root).
- `build<TAB><sha256><TAB>build.gradle` (and any independently found supported settings or wrapper inputs).
- `unit<TAB><sha256><TAB>src/main/java/pkg/File.java` (every JavaCompile input, with its exact source bytes).

Use the actual effective `JavaCompile.source` membership, rather than just trusting `sourceSets.main.java.srcDirs` or fabricating a file list. The verifier independently visits every physical Java source under the authorized project; omissions, extra files, aliases, external paths, duplicates, changes and unsupported topology fail closed. If a caller supplied a source-set list that omits physical Java files (including a separate test source folder), it is not yet supported by this closed-census comparison. Recognized wrapper files are hash inputs only, never executed and never added to the compiler classpath.

A verified file census and a verified migration are distinct. The complete Java source graph must still attribute against both pinned SDKs before any preview edits are credited. Unlisted dependency archives, arbitrary Gradle semantics, generated sources and non-Java source sets remain out of scope. No full build, live acceptance or publication is implied.

## Optional compiler support

A twelve-line input extends the five-line input with marker `forge189-1122-linux-client-compile-support-v1`, then the absolute existing physical JAR paths for these ordered roles, one per line:

1. Old Log4j API 2.0-beta9, Netty 4.0.23.Final, and LWJGL 2.9.4-nightly-20150209.
2. Target Log4j API 2.8.1, Netty 4.1.9.Final, and the same LWJGL 2.9.4-nightly-20150209.

These are the compiler libraries named in the official Mojang Linux client version manifests, not the Forge runtime classpath. The verifier pins the actual archives, checks class overlaps and alternate loading, and does not fetch or install anything. If old attribution succeeds but target attribution fails, the report can show the old exact owner counts as **not target-accepted**, with zero accepted/proposed edits. The optional libraries do not override a held native callback or extend the set of field mappings.
