# Forge 1.8.9 to 1.12.2: fresh normalized vector scalar reads

Select `forge1122-typed-fresh-normalized-vector-v1` with a
`--route-rule-inputs` file containing the selector and the two canonical
named compiler SDK paths in order: Forge 2318 stable-22
(`0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192`)
and Forge 2859 staged MCP compiler authority
(`99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1`).

The compiler must identify the exact native `new Vec3(double,double,double)`
and `normalize()` used to initialize a regular Java method local. Every
observation of that local must be a read of an exact native immutable
double coordinate. The target compiler verifies the same constructor,
normalization, argument expressions, and coordinate observations.
The enclosing renderer, physics operation or consumer call is not rewritten.
This profile is explicit, source-only, and does not install a shared runtime
or alter the default vector pass.

The actual native scalar comparison matched 6,840 combinations, including
signed zero, threshold neighbors, infinities, NaN, and ordered argument
evaluation. Object identity is deliberately **not** migrated: the two stock
versions differ in whether the zero-normalization result is freshly allocated.
An escaped or returned vector, an object comparison, an open receiver, a
reassignment, another vector use in the same unit, or a captured local
is therefore not silently converted. Long-lived vector fields, client
rendering acceptance, and full gameplay behavior are outside this proof.
