# Opt-in fresh directional integer coordinates

Select `forge1122-fresh-int-blockpos-direction-v1` with the route input manifest:
this selector, the exact Forge 2318 stable-22 named SDK path, and the exact staged
Forge 2859 MCP named SDK path. The existing plain fresh-coordinate selector retains
its original SDK pin and behavior. This new selector does not load the default rules.

The normal one-source guarded write is allowed only for a fresh final local constructed
as the stock `BlockPos(int,int,int)`. The compiler checks both source types and both
native call owners. This selector admits at most the existing primitive coordinate
reads and integer-add chain, plus `offset(EnumFacing,int)` and `up/down()` or
`up/down(int)`. Directional results may only feed the verified chain and may never
escape to a field, callback, world query or return value. Source arguments, including
zero and a null direction, are unchanged.

The real stock comparison covers all six directions, signed overflow, zero-step object
identity and the native null direction boundary. This does not migrate world queries,
caller overrides, mutable positions or code crossing a nested execution boundary.
