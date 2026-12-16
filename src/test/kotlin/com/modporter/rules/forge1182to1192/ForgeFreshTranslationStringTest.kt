package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeFreshTranslationStringTest {
    @TempDir lateinit var root: Path
    private val source = """
        package orchard;
        import net.minecraft.network.chat.Component;
        import net.minecraft.network.chat.TranslatableComponent;

        public class Labels {
            private int count;
            private String key() { ++count; return "orchard.fruit"; }

            public Component label() {
                String translated = new TranslatableComponent(key()).getString();
                return new TranslatableComponent("orchard.message", translated);
            }
        }
    """.trimIndent() + "\n"

    private fun check(text: String, accept: Boolean, peer: Pair<String, String>? = null) {
        fun write(path: String, body: String): Path {
            val file = root.resolve(path)
            Files.createDirectories(file.parent)
            return Files.writeString(file, body)
        }
        val file = write("src/main/java/orchard/Labels.java", text)
        val extra = peer?.let { write(it.first, it.second) }
        val pass = LegacyChatFactories()
        val a = pass.analyze(root)
        assertEquals(0, a.errorCount)
        assertEquals(text, Files.readString(file))
        assertEquals(a, pass.apply(root))
        if (accept) {
            assertEquals(List(2) { "forge-chat-translatable-factory" }, a.changes.map { it.ruleId })
            assertTrue(a.skipped.isEmpty())
            assertEquals(text.replace("import net.minecraft.network.chat.TranslatableComponent;", "")
                .replace("new TranslatableComponent", "Component.translatable"), Files.readString(file))
            assertTrue(pass.analyze(root).changes.isEmpty())
        } else {
            assertTrue(a.changes.isEmpty())
            assertEquals(1, a.skipped.size)
            assertEquals(text, Files.readString(file))
        }
        if (extra != null) assertEquals(requireNotNull(peer).second, Files.readString(extra))
    }

    @Test fun terminalReadKeepsTheSingleKeyAndExistingStringPlacement() = check(source, true)
    @Test fun nullableOrComputedReturnSlotIsNotReduced() =
        check(source.replace("String translated", "var translated"), false)
    @Test fun limitedLengthOverloadIsNotReduced() =
        check(source.replace(".getString();", ".getString(8);"), false)
    @Test fun varargConstructorIsNotCoveredByKeyOnlyProof() =
        check(source.replace("(key()).getString()", "(key(), key()).getString()"), false)
    @Test fun furtherStringOperationRetainsOriginalUnit() =
        check(source.replace(".getString();", ".getString().trim();"), false)
    @Test fun generatedHistoricalOwnerStaysWhole() = check(source, false,
        "src/generated/java/net/minecraft/network/chat/TranslatableComponent.java" to
            "package net.minecraft.network.chat; public class TranslatableComponent {}")
    @Test fun generatedTargetPayloadOwnerStaysWhole() = check(source, false,
        "src/generated/java/net/minecraft/network/chat/contents/TranslatableContents.java" to
            "package net.minecraft.network.chat.contents; public class TranslatableContents {}")
    @Test fun possibleInheritedStringBindingStaysWhole() =
        check(source.replace("class Labels {", "class Labels implements Other {"), false)
}
