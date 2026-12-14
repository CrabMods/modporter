package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LegacyChatTargetOwnerTest {
    @TempDir lateinit var root: Path

    private fun checkOwner(path: String, namespace: String, conflict: Boolean) {
        val hint = root.resolve("src/main/java/meadow/Hint.java")
        val peer = root.resolve(path)
        Files.createDirectories(hint.parent)
        Files.createDirectories(peer.parent)
        val source = """
            package meadow;
            import net.minecraft.network.chat.TranslatableComponent;

            final class Hint {
                static Object label(String key) { return new TranslatableComponent(/* token */ key); }
            }
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        val declaration = "package $namespace;\npublic interface Component {}\n"
        Files.writeString(hint, source)
        Files.writeString(peer, declaration)

        val pass = LegacyChatFactories()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(hint))
        assertEquals(declaration, Files.readString(peer))
        assertEquals(preview, pass.apply(root))
        assertEquals(declaration, Files.readString(peer))
        assertTrue(preview.errors.isEmpty())
        assertTrue(preview.acceptedMatches.isEmpty())
        if (conflict) {
            assertTrue(preview.changes.isEmpty())
            assertTrue(preview.skipped.single().contains("project declares net.minecraft.network.chat.Component"))
            assertEquals(source, Files.readString(hint))
        } else {
            assertTrue(preview.skipped.isEmpty())
            assertEquals(1, preview.changes.size)
            val target = source.replace("chat.TranslatableComponent;", "chat.Component;")
                .replace("new TranslatableComponent(", "Component.translatable(")
            assertEquals(target, Files.readString(hint))
        }
    }

    @Test fun explicitImportDoesNotSelectAnAuthoredMainFactory() =
        checkOwner("src/main/java/net/minecraft/network/chat/Component.java", "net.minecraft.network.chat", true)

    @Test fun generatedComponentAlsoOwnsTheFactoryName() =
        checkOwner("src/generated/java/net/minecraft/network/chat/Component.java", "net.minecraft.network.chat", true)

    @Test fun declaredPackageTakesPrecedenceOverFileLayout() =
        checkOwner("src/generated/java/relocated/Component.java", "net.minecraft.network.chat", true)

    @Test fun otherPackagesDoNotBlockARealFactoryImport() =
        checkOwner("src/generated/java/nearby/billing/chat/Component.java", "nearby.billing.chat", false)

    @Test fun testSourcesDoNotOwnProductionComponents() =
        checkOwner("src/test/java/net/minecraft/network/chat/Component.java", "net.minecraft.network.chat", false)
}
