# NeoForge 26.2 dependency ranges

The build pass reads each dependency table as a unit. The position of
`modId` relative to `versionRange` has no significance. A new table ends the
previous binding, including a single-bracket table such as mod properties.
The same rules apply to resource files and Gradle templates.

| Input in a required dependency | Target profile range |
| --- | --- |
| Minecraft pinned to `[26.1.2]`, or an inclusive 26.1 through 26.1.2 lower bound with no upper bound, inclusive 26.1.2 or exclusive 26.2 | `[26.2]` |
| NeoForge pinned to `[26.1.2.126]` or an inclusive open-ended 26.1 family range, including alpha and beta builds | `[26.2.0.95,)` |

The route accepts the default required type or an explicit required type.
For a source range, missing or conflicting ownership, duplicate keys,
exclusions, computed bounds and unsupported intervals block the build pass
before any project edits. The error identifies the source file and line.
Unrelated libraries, description text, whole-property placeholders and
already migrated ranges are preserved. Only the characters inside the
range quotes change.

The forward conversion loses the original lower bound. A reverse route
would need independent evidence for the correct dependency constraints.

Verify with the original wrapper, then inspect the assembled JAR's
`META-INF/neoforge.mods.toml`. Check the loaded mod and ordered dependencies
on both dedicated server boots and under the matched client control.
