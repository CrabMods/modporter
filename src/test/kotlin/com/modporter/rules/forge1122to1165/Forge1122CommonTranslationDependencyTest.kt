package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122CommonTranslationDependencyTest {
    @TempDir lateinit var root: Path
    private val consumer get() = root.resolve("consumer")
    private val source get() = root.resolve("legacy/src/main/java")
    private val next get() = root.resolve("next/src/main/java")
    private val oldPin get() = root.resolve("source.tsv")
    private val newPin get() = root.resolve("target.tsv")
    private val labels = "messages/Labels.java"
    private val helper = "messages/Tools.java"
    private val client get() = consumer.resolve("src/main/java/display/Reader.java")
    private val language get() = consumer.resolve("src/main/resources/assets/display/lang/en_us.lang")
    private val generated get() = language.resolveSibling("en_us.json")
    private val producer = """
        package messages;
        import net.minecraft.util.text.translation.I18n;
        public final class Labels {
            public static String label(String key) { return I18n.translateToLocal(key); }
            public static String with(String key, Object... args) { return I18n.translateToLocalFormatted(key, args); }
        }
    """.trimIndent()
    private val user = """
        package display;
        import messages.Labels;
        public final class Reader {
            public String text(String key) { return Labels.label(key); }
            public String fmt(String key, Object[] args) { return Labels.with(key, args); }
        }
    """.trimIndent()

    private fun write(path: Path, text: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
    }

    private fun pin(file: Path, path: Path) =
        write(file, PinnedSourceRoots.treeSha(path) + "\t" + path.toRealPath() + "\n")

    private class Check(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val name = "Late external change"
        override val order = 117
        override val scopes = listOf(Scope("test.consumer-change") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }

    private fun role() = Forge1122CommonTranslationPass(Forge1122CommonTranslationPass.MODE,
        sources = oldPin.toString(), successors = newPin.toString())

    private fun combined(late: (() -> Unit)? = null) = Forge1122ProjectResourcesPass.combine(listOfNotNull(
        role(), Forge1122ProjectLanguagesPass("closed"), late?.let(::Check)))

    @BeforeEach fun setup() {
        assumeTrue(System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV) != null &&
            System.getenv(Forge1122ProjectVariantsPass.NEW_CLIENT) != null &&
            System.getenv(CommonTranslationAbi.SERVER) != null, "The actual pinned legacy and stock inputs are required")
        for (path in listOf(source, next)) {
            write(path.resolve(labels), producer)
            write(path.resolve(helper), "package messages; class Tools {}")
        }
        val writer = Forge1122CommonTranslationPass(Forge1122CommonTranslationPass.MODE,
            sources = null, successors = null)
        assertEquals(3, writer.apply(root.resolve("next")).changes.size)
        pin(oldPin, source)
        pin(newPin, next)
        write(client, user)
        write(language, "label.one=One\n")
    }

    @Test fun attributedCallsAreEvidenceNotEditsAndTheExternalSourceIsNotCopied() {
        val visitor = combined()
        val before = PinnedSourceRoots.treeSha(next)
        val plan = visitor.analyze(consumer)
        assertEquals(1, plan.changes.size)
        assertFalse(Files.exists(generated))
        assertTrue(plan.notes.any { it.text.contains("2 direct call(s)") })
        val result = visitor.apply(consumer)
        assertTrue(result.refusals.isEmpty())
        assertEquals(generated, result.changes.single().file)
        assertEquals(2, result.acceptedMatches.size)
        assertEquals(user, Files.readString(client))
        assertEquals(producer, Files.readString(source.resolve(labels)))
        assertEquals(before, PinnedSourceRoots.treeSha(next))
        assertFalse(Files.exists(consumer.resolve("src/main/java/messages")))
        assertTrue(visitor.apply(consumer).changes.isEmpty())
    }

    @Test fun selfPinnedChangedMethodOrUnrelatedPeerIsNotAProjection() {
        val text = Files.readString(next.resolve(labels))
        val changed = text.replace("language.func_230503_a_(key)", "key")
        assertNotEquals(text, changed)
        write(next.resolve(labels), changed)
        pin(newPin, next)
        assertTrue(combined().apply(consumer).refusals.any { it.reason.contains("projected successor") })
        write(next.resolve(labels), text)
        write(next.resolve(helper), "package messages; class Tools { int other; }")
        pin(newPin, next)
        assertTrue(combined().apply(consumer).refusals.any { it.reason.contains("projected successor") })
        assertFalse(Files.exists(generated))
    }

    @Test fun aCallerPackagePeerCannotCaptureAnInsertedExceptionType() {
        write(client.parent.resolve("Peer.java"), "package messages; class java {}")
        val result = combined().apply(consumer)
        assertTrue(result.refusals.any { it.reason.contains("protected native owner") })
        assertFalse(Files.exists(generated))
    }

    @Test fun lateChangesToEitherTreeOrToAManifestRollBackOnlyTheResourceWrite() {
        for (path in listOf(oldPin, newPin, source.resolve(helper), next.resolve(labels))) {
            val text = Files.readString(path)
            val edited = text + "\n"
            var entered = false
            val result = combined {
                assertTrue(Files.isRegularFile(generated))
                write(path, edited)
                entered = true
            }.apply(consumer)
            assertTrue(entered && result.refusals.isNotEmpty() && result.changes.isEmpty())
            assertFalse(Files.exists(generated))
            assertEquals(edited, Files.readString(path))
            write(path, text)
        }
    }

    @Test fun missingEvaluatedStaticAndUnrelatedCallsFailClosed() {
        val variants = listOf(
            user.replace("Labels.label(key)", "((Labels) null).label(key)"),
            user.replace("import messages.Labels;", "import messages.*;"),
            user.replace("Labels.label(key)", "messages.Labels.label(key)"),
            user.replace("public String text", "java.util.function.Function<String,String> ref=Labels::label; public String text"),
            user.replace("Labels.label(key)", "Labels.absent(key)"),
            "package display; class Reader { String text(String key) { return key; } }"
        )
        for (text in variants) {
            write(client, text)
            val result = combined().apply(consumer)
            assertTrue(result.refusals.isNotEmpty(), text)
            assertFalse(Files.exists(generated))
            assertEquals(text, Files.readString(client))
        }
    }
}
