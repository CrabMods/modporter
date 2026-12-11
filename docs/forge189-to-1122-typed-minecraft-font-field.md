# Forge 1.8.9 → 1.12.2: exact Minecraft font renderer field

Select `forge1122-typed-minecraft-font-field-v1` using `--route-rule-inputs`: profile name, exact Forge 2318 stable_22 named SDK, and exact Forge 2859 client named stock-layout SDK (MCP snapshot 20171003), one line each. The optional profile neither changes the default pipeline nor combines with the Forge shared runtime.

This profile migrates only explicitly qualified native `Minecraft.fontRendererObj` field reads and writes that target javac proves still resolve to `Minecraft.fontRenderer` on the staged source. Both are public mutable instance fields with the same declaring class, descriptor `Lnet/minecraft/client/gui/FontRenderer;`, and SRG identity `field_71466_p`. Receiver expression and write RHS are left intact. In the stock startup code each field receives the same native FontRenderer constructor shape with ASCII texture before the language check.

This is not the similarly named protected GuiScreen field, does not change callback signatures, and does not migrate font or texture behavior. Unrelated source homonyms are not edited, and an incomplete target cohort is refused before Apply. As with other exact typed profiles, Apply may publish changes to at most one Java source unit. No graphics or full client startup claim is made.
