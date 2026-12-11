# Forge 1.8.9 to 1.12.2: partial primitive math cohort

Use ordinary Analyze or Port with `--route-rule-inputs` and the explicit
`forge1122-typed-partial-primitive-math-cohort-v1` profile. Use an independent
Port destination. With no profile the existing route is unchanged.

The file contains twelve LF lines: selector; canonical old Forge 2318 named
SDK; target Forge 2859 pinned client compiler SDK; `forge189-1122-linux-client-compile-support-v1`;
the three old and then three target support libraries in their established order
(Log4j API, Netty, LWJGL); old Guava 17.0; target Guava 21.0. All authority jars
are matched against source-defined exact SHA-256s.

The compiler binds the complete physical `src/main/java` cohort on the old
SDK and stages only `ceil(F)I`, `floor(F)I`, and `clamp(III)I` under the correct
target stock owner. It verifies argument roles, checks target call attribution
at the same mapped source locations, and refuses newly introduced diagnostics.
Target errors belonging to unrelated broken APIs may remain. Other route
rules and their holds still run. The specialized profile replaces, rather
than falls back to, the lexical MathHelper pass. Unknown native math calls,
alternate source trees, other JVM source, unresolved old source and pins
outside the exact authority fail closed. The profile does not execute Gradle
or claim that its physical source inventory proves a Gradle build.
Each edited file is replaced atomically after preimage checks; this is not
a multi-file transaction or a target build/acceptance result.
