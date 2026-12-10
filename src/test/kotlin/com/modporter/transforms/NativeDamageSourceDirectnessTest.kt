package com.modporter.transforms

import com.modporter.core.transforms.structural.NativeDamageSourceDirectness
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NativeDamageSourceDirectnessTest {
    private val imported = "import net.minecraft.world.damagesource.DamageSource; "
    private val fullyQualified = "net.minecraft.world.damagesource.DamageSource"
    private fun method(body: String, type: String = "boolean") =
        imported + "class Renamable { $type invoke() { $body } }"

    @Test
    fun rewritesOnlyExactSourceAllocatedObjects() {
        val input = method(
            "final var handle = new DamageSource(holder()); " +
                "return handle.isIndirect() || " +
                "!new $fullyQualified(holder()).isIndirect();"
        )
        val expected = method(
            "final var handle = new DamageSource(holder()); " +
                "return (!handle.isDirect()) || " +
                "!(!new $fullyQualified(holder()).isDirect());"
        )
        assertEquals(expected, NativeDamageSourceDirectness.migrate(input))
        assertEquals(expected, NativeDamageSourceDirectness.migrate(expected))
        val crlf = "$imported\r\nclass Further {\r\n\tboolean t() { " +
            "return (new DamageSource(holder()))./*comment*/isIndirect(); }\r\n}\r\n"
        val expectedCrlf = crlf.replace("(new DamageSource(holder()))./*comment*/isIndirect()",
            "(!(new DamageSource(holder()))./*comment*/isDirect())")
        assertEquals(expectedCrlf, NativeDamageSourceDirectness.migrate(crlf))
    }

    @Test
    fun nestedEditsAndUnicodeCommentsPreserveSourceCoordinates() {
        val original = method(
            "return new DamageSource(new DamageSource(kind).isIndirect() ? left : right).isIndirect() " +
                "&& new DamageSource( /* 彩🧭 */ another()).isIndirect();"
        )
        val expected = method(
            "return (!new DamageSource((!new DamageSource(kind).isDirect()) ? left : right).isDirect()) " +
                "&& (!new DamageSource( /* 彩🧭 */ another()).isDirect());"
        )
        assertEquals(expected, NativeDamageSourceDirectness.migrate(original))
        val cr = "$imported\rclass Recordless {\r\tboolean t() { return new DamageSource(kind).isIndirect(); }\r}\r"
        assertEquals(cr.replace("new DamageSource(kind).isIndirect()", "(!new DamageSource(kind).isDirect())"),
            NativeDamageSourceDirectness.migrate(cr))
        val valueLambda = method(
            "return () -> { return new DamageSource(kind).isIndirect(); };",
            "java.util.function.BooleanSupplier"
        )
        assertEquals(valueLambda.replace("new DamageSource(kind).isIndirect()", "(!new DamageSource(kind).isDirect())"),
            NativeDamageSourceDirectness.migrate(valueLambda))
    }

    @Test
    fun unknownOwnershipAndVoidGrammarRemainUnchanged() {
        val nativeNameConflict = method("return new DamageSource(key).isIndirect();")
        assertEquals(nativeNameConflict, NativeDamageSourceDirectness.migrate(nativeNameConflict) { true })
        val negatives = listOf(
            imported + "class A { boolean use(DamageSource s) { return s.isIndirect(); } }",
            "class DamageSource { boolean isIndirect(){ return false; } } " +
                "class A { boolean use(){ return new DamageSource().isIndirect(); } }",
            method("return new DamageSource(key) { public boolean isIndirect() { return false; } }.isIndirect();"),
            method("DamageSource s = new DamageSource(key); return s.isIndirect();"),
            method("new DamageSource(key).isIndirect();", "void"),
            method("for (new DamageSource(key).isIndirect(); false; ) {} return false;"),
            method("return () -> new DamageSource(key).isIndirect();", "Runnable"),
            method("return () -> (new DamageSource(key).isIndirect());", "java.util.function.BooleanSupplier"),
            method("return new DamageSource(key).isIndirect();" + " // " + '\\' + "u000a hidden"),
            method("return new Damage" + '\\' + "u0053ource(key).isIndirect();"),
            method("return (flag ? a : b).isIndirect();"),
            imported + "class Open extends Unknown { boolean use(){ return new DamageSource(key).isIndirect(); } }",
            imported + "class Ambiguous implements Unknown { boolean use(){ return new $fullyQualified(key).isIndirect(); } }",
            "class Divided<net> { boolean use(){ return new $fullyQualified(key).isIndirect(); } }",
            method("// new DamageSource(key).isIndirect();\nreturn false;"),
            method("return new DamageSource(key).isIndirect(true);"),
            method("return false;", "boolean")
        )
        negatives.forEach { assertEquals(it, NativeDamageSourceDirectness.migrate(it)) }
    }
}
