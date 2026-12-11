# Forge 1.8.9 → 1.12.2 direct stock entity-velocity packet

Explicit route-rule selector: `forge1122-typed-stock-entity-velocity-packet-v1`.
Use the named Forge 2318 MCP stable_22 compiler SDK and staged Forge 2859 MCP
compiler SDK used by the existing typed block packet and server connection profiles.
This selector does not change the default pipeline or combine with a shared-runtime candidate.

The old and staged target Java compilers must bind the constructor taking exactly
`Entity` and its enclosing sole direct argument to the native server player's
network-handler `sendPacket(Packet)` call. Both native constructors call the
virtual entity-ID method and read X/Y/Z in that order. The edit retains the
arguments, evaluation order and lexical guard. Unbound or shadowed types,
escaped packets, other constructors, custom send methods and invalid staged
target bindings are not admitted. Only one Java unit may be edited.

On the pinned stock Java 8 implementations, 1,764 wire payloads spanning signed
entity-ID VarInt boundaries, per-axis limits, infinities, NaN and signed zero
match byte for byte, including actual read/write round-trips. The stock packet
registries use their respective PLAY/clientbound IDs (old 18, target 62); the
native packet dispatch calls the appropriate callback once with the same object.
This is not raw protocol interoperability, native movement integration, or
rendering/client acceptance. It does not migrate unrelated packet descriptors.
