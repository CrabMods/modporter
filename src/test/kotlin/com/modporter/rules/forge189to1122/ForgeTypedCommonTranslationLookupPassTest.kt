package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedCommonTranslationLookupPassTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.StatCollector"
    private val target = "net.minecraft.util.text.translation.I18n"
    private val client = "net.minecraft.client.resources.I18n"

    @Test fun provesFullyQualifiedAndStaticImportedLookupsWithoutRelocatingClientFacade() {
        val pass = pass()
        val before = """
            import $client;
            import static $old.translateToLocal;
            class Probe {
                String a(String k) { return $old.translateToLocal(k); }
                String b(String k) { return translateToLocal(k); }
                String c(String k) { return I18n.format(k); }
            }
        """.trimIndent()
        val p = source(before)
        assertEquals(2, pass.analyze(root()).acceptedMatches.size)
        assertEquals(before, Files.readString(p))
        val r = pass.apply(root())
        assertEquals(2, r.acceptedMatches.size, r.toString())
        val after = Files.readString(p)
        assertTrue("import $client;" in after)
        assertTrue("return I18n.format(k);" in after)
        assertEquals(2, after.lines().count { "$target.translateToLocal(k)" in it })
        assertTrue(old !in after)
        assertEquals(0, pass.apply(root()).changeCount)
    }

    @Test fun leavesOldSimpleImportOnlySpellingToEstablishedRouteAndKeepsForeignFunctions() {
        val pass = pass()
        val before = "import $old; class Probe { String f(String k){return StatCollector.translateToLocal(k);} }"
        val p = source(before)
        assertEquals(0, pass.apply(root()).changeCount)
        assertEquals(before, Files.readString(p))
        val other = "class Probe { String translateToLocal(int n){return null;} String f(){return translateToLocal(1);} }"
        source(other)
        assertEquals(0, pass.apply(root()).changeCount)
        assertEquals(other, Files.readString(p))
    }

    @Test fun preservesAuthorOverloadAndRejectsStaticWildcardObjectReceiverAndMethodReference() {
        val pass = pass()
        val owned = """
            import static $old.translateToLocal;
            class Probe {
              String translateToLocal(int x) { return "authored"; }
              String a() { return translateToLocal(4); }
              String b() { return $old.translateToLocal("common"); }
            }
        """.trimIndent()
        val p = source(owned)
        assertEquals(1, pass.apply(root()).acceptedMatches.size)
        assertTrue("return translateToLocal(4)" in Files.readString(p))
        val negatives = listOf(
            "import static $old.*; class Probe { String a(){return translateToLocal(\"k\");} }",
            "class Probe { String a($old x){ return x.translateToLocal(\"k\"); } }",
            "class Probe { java.util.function.Function<String,String> f = $old::translateToLocal; }",
            "class Probe { String a(){return $old.translateToFallback(\"k\");} }"
        )
        for (s in negatives) {
            source(s)
            val r = pass.apply(root())
            assertTrue(r.refusals.isNotEmpty(), r.toString())
            assertEquals(s, Files.readString(p))
        }
    }

    @Test fun rejectsSameFqnSourceStockShadowAndWrongPins() {
        val p = source("class Probe { String a(){return $old.translateToLocal(\"k\");} }")
        val before = Files.readString(p)
        val q = root().resolve("src/main/java/net/minecraft/util/StatCollector.java")
        Files.createDirectories(q.parent)
        Files.writeString(q,"package net.minecraft.util; public class StatCollector { public static String translateToLocal(String k){return k;} }")
        val r = pass().apply(root())
        assertTrue(r.errors.any { "ownership" in it }, r.toString())
        assertEquals(before,Files.readString(p))
        Files.delete(q)
        val wrong = pass(wrong = true).apply(root())
        assertTrue(wrong.errors.any { "pin mismatch" in it }, wrong.toString())
        assertEquals(before, Files.readString(p))
    }

    private fun root() = temp.resolve("project")
    private fun source(text: String) = root().resolve("src/main/java/Probe.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it, text)
    }
    private fun pass(wrong: Boolean = false): ForgeTypedCommonTranslationLookupPass {
        val oldSdk = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val targetSdk = System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!oldSdk.isNullOrBlank() && !targetSdk.isNullOrBlank(), "canonical named SDKs required")
        val manifest = temp.resolve("profile")
        Files.writeString(manifest,"${ForgeTypedCommonTranslationLookupPass.profile}\n$oldSdk\n${if (wrong) oldSdk else targetSdk}\n")
        return ForgeTypedCommonTranslationLookupPass(manifest)
    }
}

