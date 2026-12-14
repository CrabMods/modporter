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

    private fun checkConstructor(
        reason: String?,
        tree: String = "generated",
        namespace: String = "net.minecraft.network.chat",
        incomplete: Boolean = false,
        withTarget: Boolean = false,
        ordinaryText: Boolean = false,
    ) {
        val message = root.resolve("src/main/java/delta/MessageLine.java")
        val peer = root.resolve("src/$tree/java").resolve(namespace.replace('.', '/'))
            .resolve("TranslatableComponent.java")
        val source = if (ordinaryText) "package delta; final class MessageLine {}\r\n" else """
            package delta;
            import net.minecraft.network.chat.TranslatableComponent;

            final class MessageLine {
                static Object label(String key) {
                    return new TranslatableComponent(/* local note */ key);
                }
            }
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        val custom = """
            package $namespace;
            public final class TranslatableComponent {
                public final String key;
                public TranslatableComponent(String value) { key = "retained:" + value; }
            }
        """.trimIndent()
        val files = mutableMapOf(
            message to source,
            peer to (if (incomplete) custom.dropLast(1) else custom) + "\n",
        )
        if (withTarget) {
            files[peer.resolveSibling("Component.java")] =
                "package net.minecraft.network.chat;\npublic interface Component {}\n"
        }
        for ((file, text) in files) {
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }

        val pass = LegacyChatFactories()
        val preview = pass.analyze(root)
        for ((file, text) in files) assertEquals(text, Files.readString(file))
        assertEquals(preview, pass.apply(root))
        assertTrue(preview.errors.isEmpty())
        assertTrue(preview.acceptedMatches.isEmpty())
        val expectedSkips = if (reason == null) emptyList() else listOf(
            root.relativize(message).toString() + ": $reason; chat import left unchanged"
        )
        assertEquals(expectedSkips, preview.skipped)
        val convert = reason == null && !ordinaryText
        assertEquals(if (convert) 1 else 0, preview.changes.size)
        for ((file, text) in files) {
            val expected = if (convert && file == message)
                text.replace("chat.TranslatableComponent;", "chat.Component;")
                    .replace("new TranslatableComponent(", "Component.translatable(")
            else text
            assertEquals(expected, Files.readString(file))
        }
    }

    @Test fun preservesAuthoredTranslationConstructorInMain() =
        checkConstructor("project declares net.minecraft.network.chat.TranslatableComponent", tree = "main")

    @Test fun preservesAuthoredTranslationConstructorInGenerated() =
        checkConstructor("project declares net.minecraft.network.chat.TranslatableComponent")

    @Test fun unrelatedTranslationConstructorDoesNotSuppressTheEdit() =
        checkConstructor(null, namespace = "nearby.mailbox")

    @Test fun incompleteGeneratedUnitIsNotEvidenceOfAnUnownedImport() =
        checkConstructor("cannot establish project chat owners", namespace = "nearby.mailbox", incomplete = true)

    @Test fun existingFactoryConflictStillTakesPrecedence() =
        checkConstructor("project declares net.minecraft.network.chat.Component", withTarget = true)

    @Test fun unrelatedSourceNeedsNoOwnerDiagnostic() =
        checkConstructor(null, namespace = "nearby.mailbox", incomplete = true, ordinaryText = true)
}
