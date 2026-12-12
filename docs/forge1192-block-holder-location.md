# Committed block names through identity-indexed holders

This is an opt-in member transformation on the ordinary experimental Forge 1.18.2 to Forge 1.19.2 route. It does **not** identify an arbitrary block as registered. Without this property the existing passes, including the independent exact-class inverse-key rule, keep their old contracts.

Set `modporter.forge1182.committedBlockHolderEvidence` to six tab-separated fields, three pairs of `manifest-sha256` and `absolute-manifest-path`. Supply the pinned named compiler roles in this order: Forge 40.0.36, Forge 40.3.0, Forge 43.5.0. Each manifest is LF-terminated UTF-8 with `sha256<TAB>absolute-jar-path` lines in Gradle resolution order, including the named SDK first. Both historical compiler roles must independently attribute the complete original Java graph and agree on the same plan. The profile is deliberately exclusive of other explicit `modporter.forge1182.*` options. The pins describe the checked compatibility surfaces, not evidence that a project's declared Forge build already ran.

Use only for reads **after** registry freeze with active, stable entries and no replacement, remap, concurrent mutation or off-thread population. This is a resource-location value contract, not an assertion about object identity of the ResourceLocation itself, null exception wording or stale/explicitly assigned names. It supports reads of the same local Block in the statement immediately after an attributed `ForgeRegistries.BLOCKS.getValue(ResourceLocation)` initializer or assignment. One side of this boundary must already check the value with stock `Objects.requireNonNull`. The source spelling of the receiver, including the check, is retained. Do not remove the check, substitute parentheses, introduce an extra lookup or dispatch to a block method.

The target uses the stock identity-indexed block holder table, rejects unbound references before unwrapping their key, and maps the resource key to its location. A native missing forward key that returned air projects to the air key. This is distinct from defaulting an unknown arbitrary object to air or taking the inverse registry map, which may call a block's custom hashCode/equals. A direct built-in holder getter is virtual. These alternatives are not used.

The staged target is attributed beside the original using the target SDK. It must remove exactly one absent legacy getter diagnostic per approved site, recover all expected stock target selections at their adjusted offsets and preserve enclosing method/consumer signatures. Existing errors are permitted only outside protected methods, with identical original position, diagnostic code and text. They and unrelated unproved block positions remain visible as skips, so partial progress is not reported as a clean port. Contradictory target evidence, overlapping edits or graph drift refuse the transaction. Native observation of one registered custom block and ordinary built-ins says nothing about custom world-generation, registry mutation phases or complete game acceptance.

## Private static block arguments

`modporter.forge1182.committedBlockArgumentsEvidence` selects a separate,
exclusive profile with the same three pinned compiler roles. It includes the
adjacent local proof above. Do **not** supply both properties. Select this
profile only for a complete Java source unit with source-closed calls: no
external entry into private methods, access widening, bytecode injection
into the selected methods, or registry mutations during the call chain.

The additional shape reads the path or namespace through the existing stock
`Objects.requireNonNull(parameter.getRegistryName())` check. The parameter
must be a Block on a private static method in a top-level class. Every call
in its compilation unit must resolve directly and receive either the immediate
checked native block lookup or a proven Block parameter on another private
static method. All paths must terminate at the checked native lookup. Argument
slots are tracked by their attributed symbols, not by local names or positions
shared between different methods. A same-spelled method bound to a different
owner (for example a JDK formatter) is not an incoming edge.

No proof is issued for an open argument source, a cycle, an uncalled method,
a rebound parameter, a deferred or nestmate call, a method reference, a
value-qualified static call, a generic, overloaded, annotated or varargs
forwarder, or a receiver obtained from a state, field or arbitrary supplier.
Graphs are bounded. A complete graph is rederived on the staged target:
caller signatures, argument slots, edge sequence and checked origins must
agree. Diagnostics inside any selected caller, including an originating
lookup's method, cannot remain. The proof does not migrate an event API,
a registry lifetime or a world-generation algorithm.
