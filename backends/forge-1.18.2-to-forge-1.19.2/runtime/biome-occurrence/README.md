# Optional Forge 1.19.2 historical biome runtime

The shared runtime for the Forge 1.18.2 → Forge 1.19.2 backend is disabled by default and is not a candidate mod. It installs no issuer by default. Unowned entries and ordinary decodes still use the native Forge path; activating a scoped issuer requires independently authenticated historical inputs.

## Source check

Run with JDK 17 and an ordered classpath beginning with the verified Forge 43.5.0 official-mapped SDK, followed by the exact ordered dependency names and SHA-256 values in this module's build file. Use the host path separator. Every classpath entry must be an absolute path to the corresponding measured JAR. Extra files, reordering, physical duplicates and manifest Class-Path expansion are rejected. Keep these measured files immutable during the check.

```text
./gradlew -Pmodporter.enableForge1192BiomeRuntime=true \
  -Pmodporter.forge1192BiomeRuntime.namedClasspath="<verified SDK and dependencies>" \
  :runtime-forge1192-biome-occurrence:check
```

This compiles the shared sources and runs their category smoke test against the pinned native codec. It does not start Forge or produce a distributable JAR. A stock release needs separate Mixin annotation processing with the corresponding official mappings, a generated refmap, and Forge reobfuscation. Named-only JAR tasks are deliberately disabled. This source module contains no game files, third-party mod sources, binary outputs, or native acceptance evidence.
