package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165LiteralComponentTest {
    @TempDir lateinit var temp: Path

    private fun rule(old: String = "old", reverse: Boolean = false): Forge1165LiteralComponentPass {
        val pins = listOf(old, "target", "oldBrigadier", "targetBrigadier").map { System.getProperty("modporter.forgeLiteralComponent.$it") }
        assumeTrue(pins.all { it != null }, "Pinned literal component SDKs not configured")
        val paths = pins.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("literal-proof")
        Files.writeString(marker, (listOf(Forge1165LiteralComponentPass.profile) +
            (if (reverse) paths.take(2)+paths.drop(2).reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165LiteralComponentPass(marker)
    }

    private fun source(expression: String = """new StringTextComponent("id:"+raw+id).getString()""",
                       terminal: String = "getUnformattedComponentText()", extra: String = ""): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.util.text.StringTextComponent;
            |class Proof {
            | static String literal(String raw,int id){return $expression;}
            | static String raw(){return (new StringTextComponent("\uD800文\u0000")).$terminal;}
            | $extra
            |}
            |""".trimMargin())
        return p
    }

    @Test fun rewritesFreshLiteralAndProvenStringConcatOnly() {
        val p=source();val before=Files.readString(p);val pass=rule()
        assertEquals(2,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(2,pass.apply(temp).acceptedMatches.size)
        val after=Files.readString(p)
        assertTrue("""new net.minecraft.network.chat.TextComponent("id:"+raw+id).getString()""" in after)
        assertTrue("""(new net.minecraft.network.chat.TextComponent("\uD800文\u0000")).getContents()""" in after)
    }

    @Test fun officialRawGetterDoesNotNeedMcpRename() {
        val p=source(terminal="getContents()")
        assertEquals(2,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("StringTextComponent" !in Files.readString(p))
    }

    @Test fun refusesOpenNullStyleAppendAndAuthoredSubclass() {
        val pass=rule()
        for(e in listOf(
            "new StringTextComponent(raw).getText()",
            "new StringTextComponent(null).getText()",
            """new StringTextComponent("plain").mergeStyle(net.minecraft.util.text.TextFormatting.WHITE).getString()""",
            """new StringTextComponent("plain").appendSibling(new StringTextComponent("other")).getString()""",
            """new StringTextComponent("plain"){ @Override public String getText(){return "other";} }.getText()"""
        )) {
            val p=source(e);val before=Files.readString(p);val r=pass.apply(temp)
            assertTrue(r.refusals.isNotEmpty())
            assertTrue(r.acceptedMatches.isEmpty())
            assertEquals(before,Files.readString(p))
        }
    }

    @Test fun holdsTypeEscapeObjectConcatAndWrongSdkRole() {
        val p=source(extra="""public static StringTextComponent expose(){return new StringTextComponent("leaf");}""")
        val before=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertTrue(rule(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
        val q=source(expression="""new StringTextComponent("v:"+((Object)raw)).getString()""")
        val old=Files.readString(q)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertEquals(old,Files.readString(q))
    }
}
