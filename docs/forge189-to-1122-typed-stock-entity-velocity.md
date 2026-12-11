# Stock entity velocity packet construction

The explicit Forge 1.8.9 to 1.12.2 profile `forge1122-typed-stock-entity-velocity-v1` requires the usual three-line selector and the exact old and target named **server** compiler SDKs. The default route is unchanged.

The supported expression is an exact stock `S12PacketEntityVelocity(Entity)` construction as the sole direct argument to native `NetHandlerPlayServer.sendPacket(Packet)` through the stock player connection. Both old and staged target javac graphs must bind the corresponding stock packet type and constructor descriptor, the native send method and the correct declared receiver field. The retained receiver and Entity argument expressions are not rewritten beyond the separate, already qualified native connection field token. Other stock constructor forms, escaped objects and authored consumers stay held.

On both versions the native Entity constructor reads the entity ID, then X/Y/Z in order, and delegates to the stock numeric overload. The rule adds no motion calculation, side effect, networking behavior or entity state changes, and does not claim play or whole-mod acceptance.
