package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeServerHandlerPlayerFieldPassTest {
    @TempDir lateinit var temp: Path
    private val rule = ForgeServerHandlerPlayerFieldPass()

    @Test
    fun `bound MessageContext exact zero argument accessor preserves inner expression and CRLF`() {
        val pre = source("fox.network", "MessageContext ctx", """
            String literal = "ctx.getServerHandler().playerEntity";
            // ctx.getServerHandler().playerEntity
            return ctx.getServerHandler().playerEntity;
        """.trimIndent()).replace("\n", "\r\n")
        val f = put(temp, "Network.java", pre)
        val analyzed = rule.analyze(temp)
        assertTrue(analyzed.errors.isEmpty() && analyzed.skipped.isEmpty(), analyzed.toString())
        assertEquals(1, analyzed.changeCount)
        assertEquals(pre, Files.readString(f))
        assertEquals(1, rule.apply(temp).changeCount)
        assertEquals(pre.replace("return ctx.getServerHandler().playerEntity;", "return ctx.getServerHandler().player;"),
            Files.readString(f))
        assertEquals(0, rule.apply(temp).changeCount)
    }

    @Test
    fun `independent namespace explicit cast or direct formal native owner`() {
        val pre = source("north.signal", "Object n, NetHandlerPlayServer known",
            "return (known.playerEntity == null) ? ((net.minecraft.network.NetHandlerPlayServer)n).playerEntity : null;")
        val f = put(temp, "Network.java", pre)
        assertEquals(2, rule.apply(temp).changeCount)
        assertEquals(pre.replace(".playerEntity", ".player"), Files.readString(f))
    }

    @Test
    fun `foreign owner unknown context arity and fields without proved static type stay untouched`() {
        val cases = listOf(
            source("neutral.test", "MessageContext ctx", "return ctx.getServerHandler().playerEntity;",
                imports = "import vendor.MessageContext;"),
            source("neutral.test", "Object raw", "return ((NetHandlerPlayServer)raw).playerEntity;",
                imports = "import vendor.NetHandlerPlayServer;"),
            source("neutral.test", "MessageContext ctx", "return ctx.getServerHandler(1).playerEntity;"),
            source("neutral.test", "Object ctx", "return ctx.getServerHandler().playerEntity;"),
            source("neutral.test", "Object ctx", "return this.handler.playerEntity;"),
            source("neutral.test", "Object ctx", "return ((NetHandlerPlayServer)ctx).playerEntity;",
                imports = "import net.minecraft.network.*;"),
            source("neutral.test", "NetHandlerPlayServer h", "return h.player;")
        )
        for ((i, pre) in cases.withIndex()) {
            val dir = temp.resolve("case$i")
            val f = put(dir, "Network.java", pre)
            assertEquals(0, rule.apply(dir).changeCount)
            assertEquals(pre, Files.readString(f))
        }
    }

    @Test
    fun `source competing native definition stops migration`() {
        put(temp, "NetHandlerPlayServer.java",
            "package net.minecraft.network; public class NetHandlerPlayServer { public Object playerEntity; }")
        val pre = source("neutral.test", "NetHandlerPlayServer h", "return h.playerEntity;")
        val f = put(temp, "Network.java", pre)
        val r = rule.apply(temp)
        assertTrue(r.skipped.any { "competing native" in it })
        assertEquals(0, r.changeCount)
        assertEquals(pre, Files.readString(f))
    }

    @Test
    fun `verified standard Runnable may contain explicit cast but foreign anonymous scope may not`() {
        val select = "Object got = ((NetHandlerPlayServer)raw).playerEntity;"
        val original = source("ocean.spruce", "Object raw", "return new Runnable() { public void run() { $select } };")
        val yes = temp.resolve("yes")
        val f = put(yes, "Network.java", original)
        assertEquals(1, rule.apply(yes).changeCount)
        assertEquals(original.replace(".playerEntity", ".player"), Files.readString(f))
        for ((i, text) in listOf(original.replace("new Runnable()", "new VendorBase()"), original.replace("class Network {","class Network extends VendorBase {")).withIndex()) {
            val no = temp.resolve("no$i")
            val new = put(no, "Network.java", text)
            assertEquals(0, rule.apply(no).changeCount)
            assertEquals(text, Files.readString(new))
        }
    }

    private fun put(dir: Path, file: String, text: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(file), text)
    }

    private fun source(pkg: String, params: String, body: String,
                       imports: String = """
                           import net.minecraft.network.NetHandlerPlayServer;
                           import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
                       """.trimIndent()) = """
        package $pkg;
        $imports
        class Network {
            Object player($params) {
                $body
            }
        }
    """.trimIndent()
}
