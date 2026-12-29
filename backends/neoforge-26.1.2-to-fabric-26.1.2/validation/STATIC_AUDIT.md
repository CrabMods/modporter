# Static verification limits for NeoForge 26.1.2 to Fabric 26.1.2

## Gradle parser status (P1.01)

Migrated to the shared `com.modporter.core.pipeline.GradleDslParser` (Groovy and
Kotlin DSL lexing, comment/string masking, block/statement AST parsing, and
span-safe edits). The optional JEI edit covers only literal declarations in a
`dependencies` block parsed by `GradleDslParser`.

## JVM verification

`LINUX_JVM_PENDING` applies to the converter, generated Java bridges,
JUnit cases and native smoke runs. Static checks cannot verify class loading,
runtime config recovery or file-system rollback. The Python payload controls
exercise archive and class metadata using in-memory fixtures.

The supported Mixin injection proof is limited to exact literal `@Inject`
selectors with one verified HEAD, TAIL, RETURN, INVOKE or FIELD expression.
Unknown bytecode, selectors or injection semantics block conversion.
The config bridge relies on the route's NightConfig TOML dependency. It
refuses edits when it cannot preserve the original TOML lines and scope.
