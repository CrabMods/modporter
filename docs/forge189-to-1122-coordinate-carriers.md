# Opt-in integer coordinate carriers

Use the twelve ordered lines in [the incremental stock profile](forge189-to-1122-incremental-stock-blocks.md)
with line one changed to `forge1122-typed-incremental-coordinate-carrier-v1`.
The ordinary Analyze / Port route and all independent refusal gates still apply.
No default or older profile gains these roles. For the SDK-dependent tests set
`MODPORTER_FORGE189_COORDINATE_CARRIER_INPUTS` to the new manifest's absolute path.

This profile accepts a narrowly checked *source boundary*: a carrier snapshots
native X/Y/Z in order, stores them in private integer fields and emits a fresh
position through the native three-int constructor. The graph also supports a
declared native generator override forwarding through that constructor and a
direct world biome lookup on the reconstructed position. Source and staged
target must agree on each selected role, each required producer and the direct
callers' resolved overloads. The biome operation is a typed lookup, not a
claim that all biome APIs, custom worlds or generation are equivalent.
Unverified source subclasses, swapped coordinates, position escapes,
method references, non-integer round trips and unrelated diagnostics remain
outside the proof. The profile does not install a runtime or waive build,
world-state, gameplay, client or full-project acceptance.
