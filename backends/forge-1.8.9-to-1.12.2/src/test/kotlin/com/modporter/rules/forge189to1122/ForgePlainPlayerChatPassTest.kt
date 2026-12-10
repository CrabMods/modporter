package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgePlainPlayerChatPassTest {
    @TempDir lateinit var dir: Path
    private val p = "package unrelated;\r\nimport net.minecraft.entity.player.EntityPlayer;\r\n" +
        "import net.minecraft.util.ChatComponentText; // retained\r\n"
    private fun src(body: String, tail: String = "") =
        p + "class Example { void send(EntityPlayer player) { $body } $tail }\r\n"
    @Test fun nativePlainDispatchChangesOnlyThreeTokensAndIdempotent() {
        val before = src("player./*a*/addChatMessage(new /*b*/ ChatComponentText(KEY + \":\" + text()));")
        val path = write(before)
        val pass = ForgePlainPlayerChatPass()
        assertEquals(3, pass.analyze(dir).changes.size)
        assertEquals(before, Files.readString(path))
        assertEquals(3, pass.apply(dir).changes.size)
        val after = Files.readString(path)
        assertTrue(after.contains("import net.minecraft.util.text.TextComponentString; // retained\r\n"))
        assertTrue(after.contains("player./*a*/sendMessage(new /*b*/ TextComponentString(KEY + \":\" + text()));"))
        assertEquals(0, pass.apply(dir).changes.size)
    }
    @Test fun mixedTypeObservationsAndStylesKeepEntireFile() {
        for (extra in listOf("Object stored = new ChatComponentText(\"z\");",
            "player.addChatMessage(new ChatComponentText(\"other\").setChatStyle(style));",
            "Object type = ChatComponentText.class;")) held(src("player.addChatMessage(new ChatComponentText(\"pass\")); $extra"))
    }
    @Test fun nativeFormalNullAndExpressionBoundaries() {
        for (body in listOf("other.addChatMessage(new ChatComponentText(\"x\"));",
            "player.addChatMessage(new ChatComponentText(null));",
            "player.addChatMessage(new ChatComponentText(producer()));",
            "player.addChatMessage(new ChatComponentText(\"x\") {});")) held(src(body))
    }
    @Test fun foreignAndAuthoredDispatchOverrideHeld() {
        val body = "player.addChatMessage(new ChatComponentText(\"hi\"));"
        held(src(body).replace("net.minecraft.entity.player.EntityPlayer", "custom.EntityPlayer"))
        held(src(body, "public void sendMessage(Object value) {}"))
        held(src(body).replace("class Example {", "class Example extends Unknown {"))
    }
    private fun write(text: String) = Files.writeString(dir.resolve("Example.java"), text)
    private fun held(before: String) {
        val path = write(before)
        assertEquals(0, ForgePlainPlayerChatPass().apply(dir).changes.size)
        assertEquals(before, Files.readString(path))
    }
}
