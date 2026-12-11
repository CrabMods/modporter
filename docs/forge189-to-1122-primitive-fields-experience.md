# Forge 1.8.9 to 1.12.2: direct experience packet cohort

Use the same [pinned compiler input](forge189-to-1122-math-slot-world-button-cohort.md),
changing only the first line to `forge1122-typed-incremental-primitive-fields-experience-v1`.

This option includes the existing scoped primitive math and field rules, plus
the existing exact XP packet construction contract. It recognizes only a
fresh stock `(float,int,int)` packet used as the sole direct argument of
native `NetHandlerPlayServer.sendPacket(Packet)` on the exact public
`EntityPlayerMP` connection field. Old and staged target compilers must agree
on those roles in the same enclosed operation. Type import/constructor and
connection member spelling are staged in the same file; receivers, arguments,
authored XP arithmetic, execution order and dispatch are unchanged. Escapes
and authored consumers fail closed, with no lexical connection fallback
in this explicit option.

Prior profiles, runtime/artifacts and defaults remain unchanged. This
does not certify the whole target build, arbitrary network protocols, or
server/client lifecycle.
