# Forge 1.8.9 to 1.12.2: typed GuiButton coordinates

The optional `forge1122-typed-guibutton-position-v1` selects the common physical Java source-cohort rule for the two mutable public integer fields of the native `net.minecraft.client.gui.GuiButton`. The exact changes are `xPosition → x` (SRG `field_146128_h`) and `yPosition → y` (`field_146129_i`). Both native constructors write the incoming coordinates to the same integer slots. The rule changes only the typed instance field token. It preserves receiver evaluation order and assignment operators, and leaves author-defined fields alone.

This profile is opt-in. It uses the [same otherwise bounded source scope](forge189-to-1122-typed-blocks.md): pure physical Java topology, at most one atomically edited compilation unit, and every unchanged helper participates in both passes of compiler attribution. An authored target field shadow, unqualified inherited access, or an old three-argument native `drawButton(Minecraft,int,int)` override in a cohort selected for editing is held. The old render callback and the four-argument target callback are not interchangeable. This is not GUI rendering, input, or full-client acceptance.

Use the three-line UTF-8 manifest with this profile, the absolute [old named SDK path](forge189-to-1122-typed-blocks.md), and the absolute target **client** named SDK path. The existing server archive is not accepted for this profile. The default route does not use the client SDK, and profiles requiring the server archive cannot substitute the client archive. Use the standard `--route-rule-inputs` on the experimental version route.

## Reproduce the target client compiler SDK

Use the same Forge 2859 universal, installed loader libraries, MCP snapshot mapping, JDK 8 Nashorn, and checked-in exporter as in the [typed Blocks recipe](forge189-to-1122-typed-blocks.md). Change only the input side to the original 1.12.2 Mojang **client** JAR (not the server or Forge launcher artifact) and set:

```sh
export MODPORTER_FORGE1122_NAMED_SIDE=CLIENT
export MODPORTER_MINECRAFT1122_CLIENT=/absolute/path/to/1.12.2-client.jar
export MODPORTER_FORGE1122_NAMED_EXPORT=/absolute/path/to/new-client-named.jar
```

Keep the **installed layout** even when exporting CLIENT. The Forge universal
manifest names `minecraft_server.1.12.2.jar` relative to the Forge archive,
in addition to the libraries under `libraries/`. Keep the original Mojang
server JAR at that path (SHA-256
`fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e`).
It is a loader companion, **not** the CLIENT game input. A loose universal
without the manifest companion can produce the right class count but different
`MinecraftServer` and `FMLServerHandler` bytes. Check the entire export digest;
do not accept the count or substitute a different compiler pin.

The original Mojang client SHA-256 is `8ada07da5ee77dad3527bd7278fbd05ee1fc8a597813b216a871a2d7d64cc64f`. The exporter applies actual Forge CLIENT binpatches, the embedded FML remapping, and pinned MCP CSVs; fixed-order ZIP output has 4,729 class entries and SHA-256 `af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d`. To verify the exact output stream without writing the archive, omit the export path and set `MODPORTER_FORGE1122_NAMED_DIGEST_ONLY=true`. The previous default SERVER exporter remains unchanged in output (3,703 classes, SHA-256 `b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec`). These bytecode archives are local compiler inputs, not runtime installers or shipped assets.

The optional native compiler tests read `MODPORTER_FORGE189_NAMED_SDK` and `MODPORTER_FORGE1122_CLIENT_NAMED_SDK`. SDK-dependent tests use assumptions when absent.
