# Bound block names in a native state loop

On the existing experimental Forge 1.18.2 to 1.19.2 route, use the separate
`modporter.forge1182.boundBlockStateEvidence` system property. Its value is the
same six tab-separated fields as [the committed block profile](forge1192-block-holder-location.md):
one manifest SHA-256 and an absolute manifest path for each of 40.0.36, 40.3.0
and 43.5.0, in that order. Do not combine it with any other profile. Default
behavior and the two earlier holder profiles are unchanged.

This profile admits the older committed-source cases and one additional
source graph. It requires a closed set of Java callers, a stable active
post-registration registry, and no access widening, external invocation
of private methods, replacement or re-entry into registration. These phase
and deployment constraints are caller obligations, not conclusions from
the Java AST. Use the same complete named classpaths on Analyze and Port.

## Additional proof

* An enhanced loop reads the stock final `OreConfiguration.targetStates`.
  Its first statement binds a block local via the current native target's
  `state.getBlock()`. Both an immediate declaration and assignment to a
  method local are supported.
* The **existing** next statement must skip the current iteration on
  `ForgeRegistries.BLOCKS.getHolder(local).filter(Holder::isBound).isEmpty()`.
  There is no inserted guard, invented skip path or fallback registry key.
  The block local may not be reassigned in the remaining one or two statements.
* Reads are direct on this local, or on a parameter of one non-overloaded
  private static method whose same-unit callers all pass such a local.
  Escaping method references, reassignment, nested callers and unevaluated
  alternative producers are not a closed argument proof.
* The historical block getter must be consumed by a string-literal prefix
  concatenation or by stock `Objects.requireNonNull(...).toString()`. The
  generated read rechecks the receiver and uses native bound holder identity,
  not `getKey`, block equality or a virtual block holder method.
* Both source SDKs must agree on every accepted call and guard. The target is
  attributed again and must retain the same guard, call edges, consuming
  signatures and the nullable location result. One unproved block getter
  in the selected set prevents the **entire profile** from writing. This is
  stricter than reporting a skipped method in the earlier profiles.

## Why not infer registration from a state?

In an authentic historical Forge lifecycle a block can be assigned an
explicit registry name while still absent from the registry. The final
historical getter then returns that name even if the registry is already
locked. The target holder path produces no key. A state wrapping the block,
a non-null check, and a lock flag therefore do not justify the rewrite. The
rule rejects that case rather than silently changing a name into null, air,
an exception or a skipped operation.

This is a source member rule, not a world-generation or whole-mod verdict.
The named SDKs used for attribution do not replace the source project's
own build pins. Registry replacement and runtime registration-name writers
remain outside this proof.
