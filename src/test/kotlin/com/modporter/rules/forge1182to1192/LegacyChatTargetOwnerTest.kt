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

    private fun checkReusedComponent(
        reason: String? = null,
        constructorPackage: String? = null,
        factoryPackage: String? = null,
        incomplete: Boolean = false,
        wildcard: Boolean = false,
        constructorDirectory: String? = null,
    ) {
        val caption = root.resolve("src/main/java/eta/Caption.java")
        val imports = if (wildcard) {
            "import net.minecraft.network.chat.*;"
        } else {
            "import net.minecraft.network.chat.Component;\r\nimport net.minecraft.network.chat.TranslatableComponent;"
        }
        val source = "package eta;\r\n$imports\r\n\r\n" + """
            final class Caption {
                static Object label(String key) {
                    return new TranslatableComponent(/* preserved */ key);
                }
                static Component same(Component value) { return value; }
            }
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        val files = mutableMapOf(
            caption to source,
            caption.resolveSibling("OnlyComponent.java") to
                "package eta;\nimport net.minecraft.network.chat.Component;\nclass OnlyComponent { Component value; }\n",
        )
        val generated = root.resolve("src/generated/java")
        if (constructorPackage != null) {
            val dir = generated.resolve(constructorDirectory ?: constructorPackage.replace('.', '/'))
            files[dir.resolve("TranslatableComponent.java")] = """
                package $constructorPackage;
                public final class TranslatableComponent {
                    public final String key;
                    public TranslatableComponent(String value) { key = "retained:" + value; }
                }
            """.trimIndent() + "\n"
        }
        if (factoryPackage != null) {
            val dir = generated.resolve(factoryPackage.replace('.', '/'))
            files[dir.resolve("Component.java")] = """
                package $factoryPackage;
                public final class Component {
                    public static String translatable(String key) { return "private:" + key; }
                }
            """.trimIndent() + "\n"
        }
        if (incomplete) {
            files[generated.resolve("nearby/caption/Broken.java")] = "package nearby.caption;\nclass Broken {\n"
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
        val expected = if (reason == null) {
            assertTrue(preview.skipped.isEmpty())
            assertEquals(1, preview.changes.size)
            source.replace("import net.minecraft.network.chat.TranslatableComponent;", "")
                .replace("new TranslatableComponent(", "Component.translatable(")
        } else {
            assertTrue(preview.changes.isEmpty())
            val message = root.relativize(caption).toString() + ": $reason; chat import left unchanged"
            assertEquals(message, preview.skipped.single())
            source
        }
        for ((file, text) in files) assertEquals(if (file == caption) expected else text, Files.readString(file))
    }

    @Test fun reusesTheExistingComponentImportWithoutDuplicatingIt() = checkReusedComponent()

    @Test fun unrelatedOwnersStillAllowReuseOfComponent() =
        checkReusedComponent(constructorPackage = "nearby.caption", factoryPackage = "nearby.caption")

    @Test fun reusedImportDoesNotBypassTheConstructorOwnerCheck() =
        checkReusedComponent(
            "project declares net.minecraft.network.chat.TranslatableComponent",
            constructorPackage = "net.minecraft.network.chat", factoryPackage = "nearby.caption",
        )

    @Test fun reusedImportDoesNotSelectAnAuthoredFactory() =
        checkReusedComponent(
            "project declares net.minecraft.network.chat.Component",
            constructorPackage = "nearby.caption", factoryPackage = "net.minecraft.network.chat",
        )

    @Test fun reusedImportStillReportsTheFactoryConflictFirst() =
        checkReusedComponent(
            "project declares net.minecraft.network.chat.Component",
            constructorPackage = "net.minecraft.network.chat", factoryPackage = "net.minecraft.network.chat",
        )

    @Test fun reusedImportRequiresACompleteOwnerCensus() =
        checkReusedComponent("cannot establish project chat owners", incomplete = true)

    @Test fun aSingleWildcardStillUsesTheNativeFactory() = checkReusedComponent(wildcard = true)

    @Test fun unrelatedOwnersDoNotBlockASingleWildcard() =
        checkReusedComponent(constructorPackage = "nearby.caption", factoryPackage = "nearby.caption", wildcard = true)

    @Test fun wildcardDoesNotReplaceAProjectConstructor() =
        checkReusedComponent(
            "project declares net.minecraft.network.chat.TranslatableComponent",
            constructorPackage = "net.minecraft.network.chat", factoryPackage = "nearby.caption", wildcard = true,
        )

    @Test fun wildcardDoesNotSelectAProjectFactory() =
        checkReusedComponent(
            "project declares net.minecraft.network.chat.Component",
            constructorPackage = "nearby.caption", factoryPackage = "net.minecraft.network.chat", wildcard = true,
        )

    @Test fun wildcardReportsTheFactoryConflictFirst() =
        checkReusedComponent(
            "project declares net.minecraft.network.chat.Component",
            constructorPackage = "net.minecraft.network.chat", factoryPackage = "net.minecraft.network.chat", wildcard = true,
        )

    @Test fun wildcardRequiresACompleteOwnerCensus() =
        checkReusedComponent("cannot establish project chat owners", incomplete = true, wildcard = true)

    @Test fun wildcardCannotReplaceAGeneratedSamePackageConstructor() =
        checkReusedComponent(
            "project declares eta.TranslatableComponent",
            constructorPackage = "eta", factoryPackage = "nearby.caption", wildcard = true,
        )

    @Test fun wildcardCannotSelectAGeneratedSamePackageFactory() =
        checkReusedComponent(
            "project declares eta.Component",
            constructorPackage = "nearby.caption", factoryPackage = "eta", wildcard = true,
        )

    @Test fun wildcardReportsTheSamePackageFactoryFirst() =
        checkReusedComponent(
            "project declares eta.Component",
            constructorPackage = "eta", factoryPackage = "eta", wildcard = true,
        )

    @Test fun wildcardKeepsTheCanonicalConstructorConflictFirst() =
        checkReusedComponent(
            "project declares net.minecraft.network.chat.TranslatableComponent",
            constructorPackage = "net.minecraft.network.chat", factoryPackage = "eta", wildcard = true,
        )

    @Test fun explicitImportsStillWinOverSamePackageTypesInOtherUnits() =
        checkReusedComponent(constructorPackage = "eta", factoryPackage = "eta")

    @Test fun wildcardUsesTheDeclaredPackageEvenInADifferentGeneratedDirectory() =
        checkReusedComponent(
            "project declares eta.TranslatableComponent",
            constructorPackage = "eta", wildcard = true, constructorDirectory = "unrelated/folder",
        )

    private fun checkWildcardItem(
        consumer: String, itemType: String, conflict: Boolean,
        ownerDirectory: String = "net/minecraft/world/item",
    ) {
        val caption = root.resolve("src/main/java/eta/Caption.java")
        val owner = root.resolve("src/generated/java/$ownerDirectory/Item.java")
        Files.createDirectories(caption.parent)
        Files.createDirectories(owner.parent)
        val source = consumer.trimIndent().replace("\n", "\r\n") + "\r\n"
        val declaration = itemType.trimIndent() + "\n"
        Files.writeString(caption, source)
        Files.writeString(owner, declaration)

        val pass = LegacyChatFactories()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(caption))
        assertEquals(declaration, Files.readString(owner))
        assertEquals(preview, pass.apply(root))
        assertEquals(declaration, Files.readString(owner))
        assertTrue(preview.errors.isEmpty())
        assertTrue(preview.acceptedMatches.isEmpty())
        if (conflict) {
            val path = root.relativize(caption)
            val reason = "project declares net.minecraft.world.item.Item; chat import left unchanged"
            assertEquals("$path: $reason", preview.skipped.single())
            assertTrue(preview.changes.isEmpty())
            assertEquals(source, Files.readString(caption))
        } else {
            assertTrue(preview.skipped.isEmpty())
            assertEquals(1, preview.changes.size)
            val expected = source.replace("new TranslatableComponent(", "Component.translatable(")
            assertEquals(expected, Files.readString(caption))
        }
    }

    private fun checkImportedParent(namespace: String, conflict: Boolean) = checkWildcardItem(
        """
            package eta;
            import net.minecraft.network.chat.*;
            import net.minecraft.world.item.Item;

            final class Caption extends Item {
                static Object label(String key) {
                    return new TranslatableComponent(/* preserved */ key);
                }
            }
        """,
        """
            package $namespace;
            public class Item {
                public static final class TranslatableComponent {
                    public final String key;
                    public TranslatableComponent(String key) { this.key = "source-only:" + key; }
                }
            }
        """,
        conflict = conflict,
        ownerDirectory = namespace.replace('.', '/'),
    )

    @Test fun wildcardDoesNotReplaceAnInheritedConstructorFromTheImportedItem() =
        checkImportedParent("net.minecraft.world.item", conflict = true)

    @Test fun unrelatedOwnerDoesNotInvalidateTheImportedNativeBase() =
        checkImportedParent("nearby.tools", conflict = false)

    @Test fun wildcardDoesNotSelectAnInheritedFactoryFromTheQualifiedItem() = checkWildcardItem(
        """
            package eta;
            import net.minecraft.network.chat.*;

            final class Caption extends net.minecraft.world.item.Item {
                static Object label(String key) {
                    return new TranslatableComponent(/* preserved */ key);
                }
            }
        """,
        """
            package net.minecraft.world.item;
            public class Item {
                public static final class Component {
                    public static String translatable(String key) { return "target-only:" + key; }
                }
            }
        """,
        conflict = true,
    )

    @Test fun unrelatedItemSubclassDoesNotBlockASeparateWildcardConsumer() = checkWildcardItem(
        """
            package eta;
            import net.minecraft.network.chat.*;

            final class Caption {
                static Object label(String key) {
                    return new TranslatableComponent(/* preserved */ key);
                }
            }
            final class Bystander extends net.minecraft.world.item.Item {}
        """,
        """
            package net.minecraft.world.item;
            public class Item {
                public static final class TranslatableComponent {
                    public final String key;
                    public TranslatableComponent(String key) { this.key = "source-only:" + key; }
                }
                public static final class Component {
                    public static String translatable(String key) { return "target-only:" + key; }
                }
            }
        """,
        conflict = false,
    )

    private fun checkPatternArm(statement: String, shadowed: Boolean) {
        val caption = root.resolve("src/main/java/eta/Caption.java")
        Files.createDirectories(caption.parent)
        val source = """
            package eta;
            import net.minecraft.network.chat.Component;
            import net.minecraft.network.chat.TranslatableComponent;
            final class Caption {
                static final class Translator {
                    int calls;
                    Component translatable(String key) { calls++; return null; }
                }
                Component describe(Object value) {
                    $statement
                }
            }
        """.trimIndent() + "\n"
        Files.writeString(caption, source)

        val pass = LegacyChatFactories()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(caption))
        assertEquals(preview, pass.apply(root))
        assertTrue(preview.errors.isEmpty())
        assertTrue(preview.acceptedMatches.isEmpty())
        if (shadowed) {
            val path = root.relativize(caption)
            assertEquals("$path: Component name is locally shadowed", preview.skipped.single())
            assertTrue(preview.changes.isEmpty())
            assertEquals(source, Files.readString(caption))
        } else {
            assertTrue(preview.skipped.isEmpty())
            assertEquals(1, preview.changes.size)
            val expected = source.replace("import net.minecraft.network.chat.TranslatableComponent;", "")
                .replace("new TranslatableComponent(", "Component.translatable(")
            assertEquals(expected, Files.readString(caption))
        }
    }

    @Test fun patternInTheTrueArmWouldCaptureTheFactoryReceiver() = checkPatternArm(
        """return value instanceof Translator Component ? new TranslatableComponent("title.key") : null;""",
        shadowed = true,
    )

    @Test fun samePatternIsOutOfScopeInTheFalseArm() = checkPatternArm(
        """return value instanceof Translator Component ? null : new TranslatableComponent("title.key");""",
        shadowed = false,
    )

    @Test fun otherPatternNameDoesNotCaptureTheTrueArmReceiver() = checkPatternArm(
        """return value instanceof Translator translator ? new TranslatableComponent("title.key") : null;""",
        shadowed = false,
    )

    @Test fun positiveIfPatternStillShadowsTheFactoryReceiver() = checkPatternArm(
        """if (value instanceof Translator Component) return new TranslatableComponent("title.key"); return null;""",
        shadowed = true,
    )
}
