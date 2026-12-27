# Shared Gradle DSL inspection and plugin pins

This API reads source text without running a build. A backend chooses the plugin ID,
the target version and the complete input snapshot. No migration route calls the
API implicitly.

## Inspect one script

Use `GradleDslParser.parse(text, GradleDslDialect.fromFileName(path))` and call
`requireBalanced()` before looking up a block or statement. Offsets are half-open
Kotlin string indices into that exact input. Comments, quoted strings, Groovy
slashy and dollar-slashy expressions, and nested templates never contribute script
owners. Lexical and delimiter errors keep their diagnostic kind and offset and
leave the statement and block indexes empty. The scanner limits delimiter depth
to 256 and nested string templates to 64.

`document.versionReference(span)` reads one complete expression. It distinguishes
a literal, `providers.gradleProperty("key")` with optional `.get()`,
`findProperty("key")`, `project.findProperty("key")`, `extra["key"]`, `ext.key`,
`libs.versions.*` and `libs.plugins.*`. `document.extraProperties()` indexes
direct definitions and assignments in top-level `ext` or `extra` blocks.
A symbolic key says nothing about its effective runtime value. Computed keys,
default expressions and duplicate definitions cannot establish a unique value.

## Pin an explicitly selected plugin

```kotlin
val before = mapOf(
    "settings.gradle.kts" to """
        pluginManagement { plugins { id("example.tool") version "1.0" } }
        include(":app")
    """.trimIndent(),
    "app/build.gradle" to "plugins { id 'example.tool' }"
)
val after = GradleDslPluginPins.pin(before, "example.tool", "2.0")
check(after["app/build.gradle"] == before["app/build.gradle"])
```

Supply only the root settings script, root and included build scripts as applicable,
and optional `gradle/libs.versions.toml`. Keys use slash-separated relative paths.
Literal `include` paths such as `:platform:app` map to `platform/app/build.gradle`
or its Kotlin equivalent. Every explicitly included project needs one supplied
build script. Composite builds, remapped directories, custom catalogs and competing
Groovy/Kotlin scripts are outside this contract.

- A single unversioned request can receive a pin before `apply`. A managed default
  owns its unversioned consumers. Explicit versions must agree before an update.
- A single `resolutionStrategy { eachPlugin { ... } }` rule can own the pin when
  a literal `requested.id.id == "example.tool"` guard encloses one `useVersion`.
  Competing owners, broad conditions, module substitutions for the target and
  dynamic plugin versions cause refusal.
- Catalog aliases resolve through the default `libs` accessor. Supported TOML uses
  simple single-line quoted values, inline plugin/library tables, and single-line
  bundles. A plugin may use `"id:version"`, `version` or an exact `version.ref`.
  Normalized alias collisions, missing references and detected unrelated consumers
  of the same version are rejected. Rich versions and arbitrary TOML are unsupported.

`pin` validates all inputs, plans disjoint edits, reparses the complete result and
requires a second plan to be empty. It returns a new map or throws
`IllegalArgumentException`. The caller's map is unchanged in either case. No files
are written. Publishing the snapshot to a filesystem is a separate responsibility.
This is a bounded syntax check. It cannot prove runtime plugin resolution, detect
arbitrary code that mutates Gradle state, or determine which inputs a caller omitted.
