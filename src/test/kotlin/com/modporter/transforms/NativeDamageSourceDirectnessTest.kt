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

    @Test
    fun finalLocalAliasChainsKeepNativeAllocationIdentity() {
        for ((className, link) in listOf("Intake" to "source", "IndependentRenamed" to "moved")) {
            val before = imported + "class $className { boolean read() { " +
                "final var allocated = new DamageSource(makeKind()); " +
                "final DamageSource $link = (allocated); final var last = $link; " +
                "return last.isIndirect() && $link.isIndirect(); } }"
            val after = before.replace("last.isIndirect()", "(!last.isDirect())")
                .replace("$link.isIndirect()", "(!$link.isDirect())")
            assertEquals(after, NativeDamageSourceDirectness.migrate(before))
            assertEquals(after, NativeDamageSourceDirectness.migrate(after))
        }

        val siblings = method(
            "if (flag) { final var base = new DamageSource(key); final var alias = base; " +
                "if (alias.isIndirect()) return true; } " +
                "else { final var base = external; final var alias = base; " +
                "if (alias.isIndirect()) return false; } return flag;"
        )
        assertEquals(siblings.replaceFirst("alias.isIndirect()", "(!alias.isDirect())"),
            NativeDamageSourceDirectness.migrate(siblings))

        val record = imported + "record Plain(int n) { boolean call() { final var first = " +
            "new DamageSource(key()); final var second = first; return second.isIndirect(); } }"
        assertEquals(record.replace("second.isIndirect()", "(!second.isDirect())"), NativeDamageSourceDirectness.migrate(record))

        for (negative in listOf(
            method("var initial = new DamageSource(key); final var alias = initial; return alias.isIndirect();"),
            method("final var initial = new DamageSource(key); var alias = initial; return alias.isIndirect();"),
            method("final var initial = external(); final var alias = initial; return alias.isIndirect();"),
            method("final var initial = new DamageSource(key) {}; final var alias = initial; return alias.isIndirect();"),
            method("final var initial = (DamageSource) external; final var alias = initial; return alias.isIndirect();"),
            method("final var initial = new DamageSource(key); final Object alias = initial; return alias.isIndirect();"),
            method("final var initial = new DamageSource(key); final var alias = initial; return () -> alias.isIndirect();",
                "java.util.function.BooleanSupplier"),
            record.replace("int n) {", "int n) implements Unknown {"),
            imported + "class P { boolean call(DamageSource input) { final var alias = input; return alias.isIndirect(); } }",
            imported + "class P { final DamageSource field = new DamageSource(key()); boolean call() { " +
                "final var alias = field; return alias.isIndirect(); } }",
            imported + "class P { boolean call() { final var s = new DamageSource(key()); " +
                "final var alias = s; return new Object() { boolean inner() { " +
                "return alias.isIndirect(); } }.inner(); } }"
        )) {
            assertEquals(negative, NativeDamageSourceDirectness.migrate(negative))
        }
    }
}
