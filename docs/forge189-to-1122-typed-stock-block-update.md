# Direct stock single-block updates (Forge 1.8.9 → 1.12.2)

Opt in with `forge1122-typed-stock-block-update-construction-v1` in the
[three-line compiler receipt](forge189-to-1122-typed-blocks.md), using the exact
Forge 2318 and 2859 compiler authorities. The default route and previous native
packet selectors are separate; no runtime JAR is required.

The rule checks that the old and staged target constructors are each the
sole direct argument to the exact native server player connection's
`void sendPacket(Packet)` slot. The position is a fresh stock three-int
`BlockPos`, optionally held in an unescaped Java local, or the single stock
`offset(EnumFacing)` on such a receiver. A local can feed multiple direct
sends but cannot be reassigned, captured, passed elsewhere or leave its lexical
method. No packet value can escape. Both complete Java compiler scopes must
attribute, and apply retains the existing one-edited-source-file limit.

This rewrites the position types, packet constructor spells, and native player
connection field, not the authored calculations or lookup order. The two
stock packet constructors read one state from the supplied world and snapshot
it into the packet; subsequent world changes do not change the enqueued
packet. The underlying state codec resolves each side's registry. The native
fixture checked two sends per position/facing, round-trips and one handler
dispatch per packet for the selected stock states. It is not an across-version
network interoperability guarantee and does not authorize migrating arbitrary
state IDs, packet consumers or the older public `blockState` field.
