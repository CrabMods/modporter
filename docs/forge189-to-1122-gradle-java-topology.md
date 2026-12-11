# Forge 1.8.9 to 1.12.2: closed Gradle Java topology preview

The typed vanilla field profiles can preview complete Java cohorts at the normal `analyze` entry point. A bounded single-project Gradle declaration can supply the active Java source topology without evaluating the build script. This is a source preview, not a Gradle build, a packaged candidate, or a write authorization.

The complete root build declaration must apply only the built-in Java plugin. With no source-set declaration, discovery uses the default `src/main/java`. Alternatively declare exactly one literal `main` Java source-set replacement. For example, in Kotlin DSL:

```kotlin
plugins { java }

sourceSets {
    named("main") {
        java.setSrcDirs(listOf("src/main/java", "src/additional/java"))
    }
}
```

In Groovy the corresponding shapes are `plugins { id 'java' }` and `sourceSets { main { java.setSrcDirs(['src/main/java', 'src/additional/java']) } }`. Optional settings can contain only a literal `rootProject.name`. The parser reads a complete build declaration, never runs Gradle, and never evaluates closures, dynamic values, projects, dependencies or auxiliary scripts. It refuses duplicate declarations, external/linked/overlapping source roots, alternate JVM inputs, and unknown build syntax. Source roots must be project-local paths under `src/`. Machine-wide Gradle initialization and full compilation are outside this source-topology proof.

With the existing pinned [field profile inputs](forge189-to-1122-typed-blocks.md), use `analyze --src ... --from forge@1.8.9 --to forge@1.12.2 --experimental --route-rule-inputs ...`. Every discovered Java unit participates in the same old and staged target compiler attribution, including unchanged helpers. Multiple affected files may be previewed together. A failed target attribution refuses the preview; no file is edited.

`port` still refuses this opt-in Gradle mode. Existing source-only rules still allow a single atomic file edit at most. A whole project cannot be promoted safely by the current direct-copy Port path; neither unsupported Gradle input nor a multiple-file plan is written or accepted merely because its analysis succeeds.
