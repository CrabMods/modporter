# Forge 1.8.9 to 1.12.2: typed Minecraft client references

The optional `forge1122-typed-minecraft-client-fields-v1` selects only two direct mutable public fields of the native `net.minecraft.client.Minecraft` owner:

| Old | Target | Unchanged binary field identity |
| --- | --- | --- |
| `thePlayer` | `player` | `field_71439_g`, `Lnet/minecraft/client/entity/EntityPlayerSP;` |
| `theWorld` | `world` | `field_71441_e`, `Lnet/minecraft/client/multiplayer/WorldClient;` |

Use the standard three-line UTF-8 manifest with the profile name, absolute old named SDK, and absolute [target client named SDK](forge189-to-1122-typed-guibutton-position.md). The server archive is not valid authority, and default routes are unchanged. The [bounded physical source cohort](forge189-to-1122-typed-blocks.md) and atomic update rules apply. Exact old and staged target compiler graphs must bind the same native owner and declared reference type. Author fields and expressions are not rewritten; an authored target shadow or bare inherited old field is held. In particular, a subtype whose graph requires Guava beyond the named SDK is refused at compiler attribution rather than treated as a resolved target shadow.

The rule leaves receiver evaluation, direct reads and assignments, and existing null checks intact. It does not introduce singleton access, cache a value, synthesize a player/world, or change construction order. Old and target client code both store the received world in `loadWorld`, populate a player when entering a world if the slot is empty, and clear the player on unload. Player initialization differs (old statistics writer versus target statistics manager and recipe book); this rule does not port joining, respawn, login/session handling, GUI, or the enclosing client lifecycle. Both SDK-specific fixtures test source and bytecode; no game rendering is required or claimed.
