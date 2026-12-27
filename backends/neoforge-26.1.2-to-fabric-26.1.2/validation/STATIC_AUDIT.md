# Static verification limits for NeoForge 26.1.2 to Fabric 26.1.2

## Gradle parser status (P1.01)

A literal search for `GradleDslParser` under `src/main` returned no matches
at either `e98de8eb9` or the inspected route revision `a68ccb666`.
The route uses local Gradle block and declaration scanners. The shared
parser gate remains open. The optional JEI edit covers only literal
declarations in a dependency block.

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
