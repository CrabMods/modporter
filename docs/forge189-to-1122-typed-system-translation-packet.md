# Direct system translation packets (Forge 1.8.9 → 1.12.2)

Opt in with `forge1122-typed-native-system-translation-packet-v1` using the
[three-line compiler receipt](forge189-to-1122-typed-blocks.md).
This is a source-only profile with no shared runtime. The default pipeline is unchanged.

The old one-argument `S02PacketChat(IChatComponent)` writes channel 1; the target
one-argument `SPacketChat(ITextComponent)` selects `SYSTEM`, also channel 1.
The packet must be the only direct argument to the exact native
`NetHandlerPlayServer.sendPacket(Packet)`. Its message is a fresh stock
translation component with a literal key and one primitive `int` argument, or
an unescaped local with precisely that initialization. A local may have one
standalone native color mutation, using stock RED, WHITE or BLUE. String and
integer evaluation, the mutation and the native send remain in their original
source order. Source and target attribution both verify every changed role.

Explicit byte channels are not migrated. The real legacy reader preserves
unknown channels; the target reader maps them to CHAT. Also unsupported are
alternate styles, component escapes and custom packet consumers. The native
codec proof covers default channel bytes, serialized translation and style,
and one client-handler dispatch per packet. It does not launch the game client,
verify visible rendering or language assets, or establish cross-version
client/server interoperability.
