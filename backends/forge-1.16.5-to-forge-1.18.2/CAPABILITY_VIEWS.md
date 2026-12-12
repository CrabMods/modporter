# Generic single-key capability views

Use `forge-native-java-capability-view-v1` with the ordered, pinned 17-JAR
evidence from [the player model](PLAYER_MODEL.md) on this experimental
route. The marker is an input to normal Analyze and Port; the focused test
reads its location from `modporter.capabilityView.marker`. Other profiles
do not gain this permission.

A supported provider directly implements Forge's `ICapabilityProvider`.
Its constructor saves a typed key and builds one lazy handle from the
original supplier. The two-argument lookup must override Forge's own
generic method. It compares the *requested* key by reference, returns
the same handle via the native cast on a hit, and returns Forge's empty
optional on a miss. It must not inspect the side or force resolution.
Preserve the public member names and visibility, generic type parameters,
original supplier, listener lifetime and reference identity. Only the
direction import changes.

The provider may stand alone or coexist with a fully classified player
model. Rebuild all callers. Require the same semantics on both patched
source sides and the target SDK and validate the whole graph again
before writing it. Untyped casts, side filters, equality methods, eager
reads, capability attachment, key registration and serialized providers
are outside this contract. Changed Forge storage and token lifecycles
must be verified separately, not inferred from the lookup. The profile
does not infer old default instances from a new storage implementation.
