package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122ProjectLanguagesTest {
    @TempDir lateinit var module: Path
    private fun dir(domain: String) = Files.createDirectories(module.resolve("src/main/resources/assets/$domain/lang"))
    private fun write(domain: String, text: String) = Files.writeString(dir(domain).resolve("en_us.lang"), text)
    private fun output(domain: String) = dir(domain).resolve("en_us.json")

    @Test fun normalEndpointPreservesOriginalsAndPlansOnlyMissingFiles() {
        val sdk = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!sdk.isNullOrBlank(), "Requires the authenticated 2859 resource ABI")
        val one = write("a", "local=first=second\n")
        val two = write("b", "#PARSE_ESCAPES\nquoted=foo\\nbar")
        Files.writeString(output("unrelated"), "{\"preserve\":\"me\"}")
        val pass = Forge1122ProjectLanguagesPass("closed", sdk)
        val plan = pass.analyze(module)
        assertEquals(2, plan.changeCount)
        assertEquals(listOf(Forge1122ProjectLanguagesPass.RULE), plan.acceptedMatches)
        assertFalse(Files.exists(output("a")))
        assertEquals(plan, pass.apply(module))
        assertEquals("local=first=second\n", Files.readString(one))
        assertEquals("#PARSE_ESCAPES\nquoted=foo\\nbar", Files.readString(two))
        assertEquals("{\"local\":\"first=second\"}\n", Files.readString(output("a")))
        assertEquals("{\"quoted\":\"foo\\nbar\"}\n", Files.readString(output("b")))
        assertEquals("{\"preserve\":\"me\"}", Files.readString(output("unrelated")))
        val replay = pass.apply(module)
        assertEquals(0, replay.errorCount)
        assertEquals(0, replay.changeCount)
        Files.delete(output("b"))
        assertEquals(1, pass.apply(module).changeCount)
    }

    @Test fun earlierFailureOrSkipCannotWriteLanguageResources() {
        val source = write("demo", "x=one")
        val pass = Forge1122ProjectLanguagesPass("closed", null)
        for (prior in listOf(
            PassResult("earlier", emptyList(), errors = listOf("bad input")),
            PassResult("earlier", emptyList(), skipped = listOf("unhandled shape")),
            PassResult("earlier", emptyList(), refusals = listOf(RuleRefusal("held", source, 1, "unproved")))
        )) {
            val result = pass.apply(module, listOf(prior))
            assertEquals(0, result.changeCount)
            assertTrue(result.acceptedMatches.isEmpty())
            assertTrue(result.notes.single().text.startsWith("Not run"))
            assertFalse(Files.exists(output("demo")))
        }
        assertEquals(1, pass.apply(module).refusals.size)
        assertEquals(1, Forge1122ProjectLanguagesPass("force", null).apply(module).refusals.size)
        assertFalse(Files.exists(output("demo")))
    }

    @Test fun conflictingLaterNamespacePreventsEveryEarlierWrite() {
        write("first", "x=one")
        write("last", "y=two")
        val author = Files.writeString(output("last"), "{\"y\":\"author\"}")
        val plan = Forge1122LanguageSnapshot.capture(module)
        assertThrows(IllegalArgumentException::class.java) { plan.install() }
        assertFalse(Files.exists(output("first")))
        assertEquals("{\"y\":\"author\"}", Files.readString(author))
    }

    @Test fun changedSourceExtraLocaleAndNewNamespaceInvalidateThePlan() {
        write("first", "x=one")
        val last = write("last", "y=two")
        val stale = Forge1122LanguageSnapshot.capture(module)
        Files.writeString(last, "y=six")
        assertThrows(IllegalArgumentException::class.java) { stale.install() }
        val more = Forge1122LanguageSnapshot.capture(module)
        Files.writeString(dir("last").resolve("fr_fr.lang"), "y=six")
        assertThrows(IllegalArgumentException::class.java) { more.install() }
        val expanded = Forge1122LanguageSnapshot.capture(module)
        write("extra", "new=one")
        assertThrows(IllegalArgumentException::class.java) { expanded.install() }
        for (domain in listOf("first", "last", "extra")) assertFalse(Files.exists(output(domain)))
    }

    @Test fun wrongRoleUnknownMembersAndLinksDoNotReachTheWriter() {
        val anchor = write("first", "x=one")
        write("last", "valid=two")
        try {
            val link = Files.createSymbolicLink(dir("last").resolve("de_de.lang"), anchor)
            try {
                assertThrows(IllegalArgumentException::class.java) { Forge1122LanguageSnapshot.capture(module) }
            } finally {
                Files.deleteIfExists(link)
            }
        } catch (_: Exception) {}
        val foreign = Files.writeString(dir("last").resolve("untracked.json"), "{}")
        assertThrows(IllegalArgumentException::class.java) { Forge1122LanguageSnapshot.capture(module) }
        assertEquals("{}", Files.readString(foreign))
        assertFalse(Files.exists(output("first")))
    }

    @Test fun unsupportedEnhancedSiblingCannotFallBackToStock() {
        write("alpha", "raw=valid")
        write("zeta", "#PARSE_ESCAPES\nraw=\\u002503d")
        val result = Forge1122ProjectLanguagesPass("closed", null).apply(module)
        assertTrue(result.refusals.single().reason.contains("numeric format"))
        assertEquals(0, result.changeCount)
        assertTrue(result.fallbacks.isEmpty())
        assertFalse(Files.exists(output("alpha")))
    }
}
