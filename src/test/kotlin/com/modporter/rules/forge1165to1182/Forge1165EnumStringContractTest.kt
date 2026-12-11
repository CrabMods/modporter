package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165EnumStringContractTest {
    @TempDir lateinit var temp: Path

    private fun pass(role: String = "old", reverse: Boolean = false): Forge1165EnumStringContractPass {
        val configured = listOf(role, "target").map { System.getProperty("modporter.forgeEnumString.$it") }
        assumeTrue(configured.all { it != null }, "Pinned old and target enum SDKs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("input")
        Files.writeString(marker, (listOf(Forge1165EnumStringContractPass.profile) +
            (if (reverse) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165EnumStringContractPass(marker)
    }

    private fun make(getter: String = "getString", extra: String = "", item: String = "A(\"雪\");",
                     value: String = "this.s"): Pair<Path, String> {
        val p = temp.resolve("src/main/java/Code.java")
        Files.createDirectories(p.parent)
        val s = """import net.minecraft.util.IStringSerializable;
            |enum Code implements IStringSerializable {
            |  $item
            |  private final String s;
            |  Code(String s) { this.s = s; }
            |  @Override public String $getter() { return $value; }
            |  $extra
            |}
            |""".trimMargin()
        Files.writeString(p,s)
        return p to s
    }

    @Test fun mcpGetterIsRetainedAndBridgeCallsIt() {
        val (p,pre)=make(extra="public static String external() { return A.getString(); }")
        val pass=pass()
        assertEquals(1,pass.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(1,pass.apply(temp).acceptedMatches.size)
        assertTrue("public String getString() { return this.s; }" in Files.readString(p))
        assertTrue("public java.lang.String getSerializedName() { return this.getString(); }" in Files.readString(p))
    }

    @Test fun officialGetterKeepsItsOwnSignatureAndBody() {
        val (p,_)=make("getSerializedName")
        assertEquals(1,pass("official").apply(temp).acceptedMatches.size)
        val text=Files.readString(p)
        assertTrue("@Override public String getSerializedName() { return this.s; }" in text)
        assertFalse("this.getString()" in text)
    }

    @Test fun oldInterfaceOrFactoryEscapeRefusesWholeCohort() {
        val (p,pre)=make(extra="public static IStringSerializable leak() { return A; }")
        val r=pass().apply(temp)
        assertTrue(r.refusals.isNotEmpty())
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun existingTargetSignatureCannotBeShadowed() {
        val (p,pre)=make(extra="public String getSerializedName() { return \"another name\"; }")
        val r=pass().apply(temp)
        assertTrue(r.refusals.isNotEmpty())
        assertEquals(pre,Files.readString(p))
    }

    @Test fun reversedNativeRolesCannotAuthorizeAWrite() {
        val (p,pre)=make()
        assertTrue(pass(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(pre,Files.readString(p))
    }
}

