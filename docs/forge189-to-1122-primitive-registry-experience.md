# Forge 1.8.9 to 1.12.2: verified stock Items/Blocks field cohort

Use the same pinned compiler inputs as the
[experience cohort](forge189-to-1122-primitive-fields-experience.md) with
`forge1122-typed-incremental-primitive-registry-experience-v1` on line one.

This explicit option adds the existing published native Items/Blocks field
schemas. Both compilers must bind the original and staged sites to the exact
stock declaring type, descriptor and public static final field. Only a stock
type-qualified read is eligible, not a value-qualified expression, a static
import, or an authored field. The known explicit holds in the schemas remain
holds; the selected catalog is not expanded. The pinned target client
authority uses byte-identical Items and Blocks class entries to the server
compiler authority previously used for the registry schema.

The option replaces the two lexical registry field passes rather than falling
back to them when an exact proof refuses. The default and all earlier selectors
retain their original behavior. Registry event timing, dynamic registry
contents, achievements, item serialization and the complete target build
require their own rules and verification.
