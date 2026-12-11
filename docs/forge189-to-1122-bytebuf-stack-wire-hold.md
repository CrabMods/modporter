# Forge 1.8.9 → 1.12.2: default nullable item-stack wire hold

The source-compatible Forge `ByteBufUtils.readItemStack/writeItemStack`
helpers are not behavior-compatible. Native 2318 consumes a negative short
as a Java null stack, while native 2859 consumes the same two bytes and
returns `ItemStack.EMPTY`. Writing Java null emits `ffff` on 2318 but
throws before writing on 2859. Leaving the call unchanged can therefore
flip authored `!= null` branches even when both builds succeed and the
cursor reaches the same position.

Normal Analyze/Port records a blocking hold when source has explicit Forge
owner cues for these two calls or method references. The default pipeline
does not have the exact author's compiler graph: the hold is a request
for owner and protocol evidence, not verified binding. Foreign imports,
recognized lexical shadows, same-name project declarations and other
Forge methods such as tag reads are not rewritten or marked as these
stack calls. The check is deliberately bounded; absence of a match is
not full packet acceptance.

No packet data is dropped, normalized to empty, or rewritten by this guard.
A compatible subsequent migration must prove signed counts, item ID and
tag semantics, reader and writer order, and any mod-specific share-tag
behavior from the actual closed packet contract.
