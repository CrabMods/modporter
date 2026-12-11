# Forge 1.8.9 to 1.12.2: typed GuiScreen font field

Select `forge1122-typed-guiscreen-font-v1` plus the pinned old named SDK and target **client** named SDK paths, in the same three-line format as the [Minecraft client field profile](forge189-to-1122-typed-minecraft-client-fields.md).

The rule only binds qualified reads and writes of the protected mutable `GuiScreen.fontRendererObj` slot to its target spelling `fontRenderer` (same SRG `field_146289_q` and type `FontRenderer`). Both versions' native `setWorldAndResolution(Minecraft,int,int)` directly copy the client's corresponding font reference into that slot. The tool does not change initialization, draw callbacks, or the separately declared public Minecraft field.

The old and proposed target source graphs must both attribute before writing, and the generated field token must still bind the exact target declaring class, descriptor, access and source span. Target subclass fields with the same new name are not valid replacements. Bare inherited access, unsupported builds, and multiple edited source units remain held under the existing guarded single-file source write contract. No full GUI runtime acceptance is implied.
