package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeLegacyTranslationFacadePassTest {
    @TempDir lateinit var dir: Path
    private val head = "package unrelated;\r\nimport net.minecraft.util.StatCollector; // keep\r\n"
    private fun text(body: String) = head + "class Foo { void f() { $body } }\r\n"

    @Test fun exactCommonOwnerFourNativeShapesAndIdempotence() {
        val before = text("out(StatCollector.translateToLocal(key)); " +
            "out(StatCollector./*format*/translateToLocalFormatted(dynamicKey(), a, b())); " +
            "out(StatCollector.translateToFallback(key)); out(StatCollector.canTranslate(key));")
        val file = write(before)
        val pass = ForgeLegacyTranslationFacadePass()
        assertEquals(5, pass.analyze(dir).changes.size)
        assertEquals(before, Files.readString(file))
        assertEquals(5, pass.apply(dir).changes.size)
        val result = Files.readString(file)
        assertTrue(result.contains("import net.minecraft.util.text.translation.I18n; // keep\r\n"))
        assertTrue(result.contains("I18n./*format*/translateToLocalFormatted(dynamicKey(), a, b())"))
        assertTrue(result.contains("I18n.translateToFallback(key)"))
        assertEquals(0, pass.apply(dir).changes.size)
    }

    @Test fun mixedUnknownMembersAndTypeObservationStay() {
        for (extra in listOf("out(StatCollector.getLastTranslationUpdateTimeInMilliseconds());",
            "out(StatCollector.class);", "Callable ref = StatCollector::translateToLocal;"))
            held(text("out(StatCollector.translateToLocal(key)); $extra"))
    }

    @Test fun clientI18nAndUnknownOrForeignHierarchyStay() {
        held(text("out(StatCollector.translateToLocal(key));")
            .replace("class Foo", "import net.minecraft.client.resources.I18n;\r\nclass Foo"))
        held(text("out(StatCollector.translateToLocal(key));")
            .replace("class Foo {", "class Foo extends Unknown {"))
        held(text("out(StatCollector.translateToLocal(key));")
            .replace("net.minecraft.util.StatCollector", "foreign.StatCollector"))
    }

    @Test fun lexicalShadowsAndStaticWildcardStay() {
        held(text("Object I18n = custom; out(StatCollector.translateToLocal(key));"))
        held(text("Object StatCollector = custom; out(StatCollector.translateToLocal(key));"))
        held(text("out(StatCollector.translateToLocal(key));").replace("class Foo", "import static lib.Helpers.*;\r\nclass Foo"))
    }

    private fun write(s: String) = Files.writeString(dir.resolve("Foo.java"), s)
    private fun held(text: String) {
        val f = write(text)
        assertEquals(0, ForgeLegacyTranslationFacadePass().apply(dir).changes.size)
        assertEquals(text, Files.readString(f))
    }
}
