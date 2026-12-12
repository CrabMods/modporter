# Descriptor-preserving stock door reads: Forge 1.8.9 to 1.12.2

Select `forge1122-typed-incremental-door-reads-v1` on line 1 of the existing
[twelve-line CLIENT compiler manifest](forge189-to-1122-incremental-stock-blocks.md).
Use the ordinary experimental Analyze and Port commands. This is a separate
opt-in scope. Unconfigured Port and previously released selectors do not gain
any door rewrites. No runtime library, reflection or mod-specific selector is
involved.

## Why the old declared type matters

The 191 stable selectors are inherited. The other seven fields change from
`Block` to `BlockDoor`; they are **not** ordinary renames. For example:

```java
// Before: selects pick(Block), even with a competing pick(BlockDoor).
pick(Blocks.oak_door);
// After: still selects pick(Block).
pick(((net.minecraft.block.Block) Blocks.OAK_DOOR));
```

The upcast preserves reference identity and the old compile-time type. There
is no new receiver evaluation, registry lookup, allocation or conversion of a
world or a block state. The [native field audit](forge189-to-1122-stock-blocks-cohort.md)
also checks the separate seven-row table by SRG, descriptor transition and
literal registry key. In particular the key of the oak field is `wooden_door`.

The admitted sites are direct first arguments to:

* `java.util.Map.put` on an authored static field declared `Map<Block,V>`
  with a concrete declared value type. The substituted method type and the
  field owner, name and declared type must agree before and after staging.
* A source-defined, non-generic, non-varargs static single-argument method
  taking exactly native `Block`. A competing `BlockDoor` overload may exist:
  the original declaration, return type and instantiated invocation type
  must survive staging.

Both compilers must bind the exact public static final field through a type
qualifier. The target must bind the verified direct subtype and the cast must
resolve to the native old type. These checks use complete physical source
spans, including nested calls. A door edit also requires an error-free staged
cohort. A source receiver, static import, unqualified selector, returned
reference, metadata receiver, class replacement API or map with broader keys
is not covered. Other route passes retain their own gates. No conclusion
about arbitrary replacement mods, custom registrations, world saves, client
rendering or complete mod builds follows from a positive rule count.

## Optional companion declaration

A closed Java source group can depend on an unrelated field of an existing
class in the same project. **Only this new selector** accepts five further
manifest lines, in order:

1. `forge189-external-project-declaration-v1`
2. Absolute canonical path of an existing project release JAR outside the mutable tree.
3. Lowercase SHA-256 of that entire JAR.
4. Authored top-level binary class name.
5. Lowercase SHA-256 of that single original unmodified class file inside the JAR.

The release and class digests pin user-supplied input, not publisher identity.
Verify its provenance separately. The release is never a compiler SDK or
added to the compiler classpath. Only the named class is visible to javac;
the ordinary pinned SDKs and libraries are checked independently. The class
must not collide with a compiler input or a source declaration. Only directly
imported, attributed public static reference fields with matching consumer
traces are accepted. Jar-level class paths, multi-release archives, nested
owners, alternate binary namespaces, ambiguous entries, unverified callers
and undeclared adjacent classes do not provide implicit dependencies.
The release remains an input, not a bundled or automatically installed
dependency. The output still needs a real target build with all real
project dependencies.

## Verification

Set `MODPORTER_FORGE189_DOOR_READS_INPUTS` to the twelve-line manifest for
`ForgeTypedDoorReadsPassTest`. Tests cover all seven fields with nested,
cross-file overloads, full-qualifier reads, a same-name author type, exact
source preservation, repeat Port, mixed-tree refusals and a genuine compiled
project declaration with an adjacent class that must remain invisible.

For a runtime comparison, initialize the original registries through their
version-matched Forge loader and official access rules before invoking the
consumers. A compiler-only archive is not a launcher. Check that the attached
field keys select the same registry objects in each native run, then compare
the consumer results. Keep a deliberately uncast target rename as a negative
control: it compiles successfully but selects the subtype overload. Never use
the negative control as output.
