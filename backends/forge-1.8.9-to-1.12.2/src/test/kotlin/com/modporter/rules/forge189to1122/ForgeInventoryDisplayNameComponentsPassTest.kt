package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals

class ForgeInventoryDisplayNameComponentsPassTest {
    @TempDir lateinit var dir: Path

    private val source = """
        package sample;
        import net.minecraft.inventory.IInventory;
        import net.minecraft.util.IChatComponent;
        import net.minecraft.util.ChatComponentText;
        import net.minecraft.util.ChatComponentTranslation;
        public abstract class NamedInventory implements IInventory {
            @Override public IChatComponent getDisplayName() {
                return (IChatComponent)(this.hasCustomName()
                    ? new ChatComponentText(this.getName())
                    : new ChatComponentTranslation(this.getName(), new Object[0]));
            }
        }
    """.trimIndent().replace("\n", "\r\n") + "\r\n"

    @Test fun switchesOnlyImportsAndTypeTokensAndIsIdempotent() {
        val f = Files.writeString(dir.resolve("NamedInventory.java"), source)
        val rule = ForgeInventoryDisplayNameComponentsPass()
        assertEquals(7, rule.analyze(dir).changes.size)
        assertEquals(source, Files.readString(f))
        assertEquals(7, rule.apply(dir).changes.size)
        val expected = source
            .replace("net.minecraft.util.IChatComponent", "net.minecraft.util.text.IChatComponent")
            .replace("net.minecraft.util.ChatComponent", "net.minecraft.util.text.ChatComponent")
            .replace("IChatComponent", "ITextComponent")
            .replace("ChatComponentText", "TextComponentString")
            .replace("ChatComponentTranslation", "TextComponentTranslation")
        assertEquals(expected, Files.readString(f))
        assertEquals(0, rule.apply(dir).changes.size)
    }

    @Test fun keepsCustomFormattingOrArgumentArrayUnchanged() {
        val input = source.replace("new Object[0]", "new Object[] { 1 }")
        val f = Files.writeString(dir.resolve("NamedInventory.java"), input)
        assertEquals(0, ForgeInventoryDisplayNameComponentsPass().apply(dir).changes.size)
        assertEquals(input, Files.readString(f))
    }

    @Test fun keepsEscapingConcreteComponentsUnchanged() {
        val input = source.replace("@Override public", "ChatComponentText stored; @Override public")
        val f = Files.writeString(dir.resolve("NamedInventory.java"), input)
        assertEquals(0, ForgeInventoryDisplayNameComponentsPass().apply(dir).changes.size)
        assertEquals(input, Files.readString(f))
    }

    @Test fun keepsApplicationLevelCallbackConsumerUnchanged() {
        val f = Files.writeString(dir.resolve("NamedInventory.java"), source)
        Files.writeString(dir.resolve("Consumer.java"),
            "package sample; class Consumer { Object show(NamedInventory n) { return n.getDisplayName(); } }")
        assertEquals(0, ForgeInventoryDisplayNameComponentsPass().apply(dir).changes.size)
        assertEquals(source, Files.readString(f))
    }
}
