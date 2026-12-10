package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeWorldProviderDimensionPassTest {
    @TempDir lateinit var temp: Path
    private val rule = ForgeWorldProviderDimensionPass()

    @Test
    fun `native World parameter changes only the provider call despite CRLF and comments`() {
        val pre = """
            package pine.cavern;
            import net.minecraft.world.World;
            class Hook {
                int pick(World level) {
                    // level.provider.getDimensionId()
                    String literal = "level.provider.getDimensionId()";
                    return level.provider.getDimensionId();
                }
            }
        """.trimIndent().replace("\n", "\r\n")
        val f = put(temp, "Hook.java", pre)
        val dry = rule.analyze(temp)
        assertTrue(dry.errors.isEmpty() && dry.skipped.isEmpty(), dry.toString())
        assertEquals(1, dry.changeCount)
        assertEquals(pre, Files.readString(f))
        assertEquals(1, rule.apply(temp).changeCount)
        assertEquals(pre.replace("return level.provider.getDimensionId();", "return level.provider.getDimension();"),
            Files.readString(f))
        assertEquals(0, rule.apply(temp).changeCount)
    }

    @Test
    fun `private native world field and exact provider formal do not rename authored facade`() {
        val pre = """
            package soil.ridges;
            import net.minecraft.world.World;
            import net.minecraft.world.WorldProvider;
            class Facade {
                private World world;
                int getDimensionId() { return this.world.provider.getDimensionId(); }
                int helper(WorldProvider p) { return p.getDimensionId(); }
                int originalCaller() { return this.getDimensionId(); }
            }
        """.trimIndent()
        val f = put(temp, "Facade.java", pre)
        assertEquals(2, rule.apply(temp).changeCount)
        assertEquals(pre.replace("this.world.provider.getDimensionId()", "this.world.provider.getDimension()")
            .replace("p.getDimensionId()", "p.getDimension()"), Files.readString(f))
    }

    @Test
    fun `foreign wildcard shadowed inherited and unproved chain owners stay exact`() {
        val cases = listOf(
            "import vendor.World; class T { int x(World w){return w.provider.getDimensionId();}}",
            "import net.minecraft.world.*; class T { int x(World w){return w.provider.getDimensionId();}}",
            "import net.minecraft.world.World; class T extends Other { int x(World w){return w.provider.getDimensionId();}}",
            "import net.minecraft.world.World; class T { private World w; int x(Object w){return w.provider.getDimensionId();}}",
            "class T { int x(){return getUnknown().provider.getDimensionId();}}",
            "class T { int x(Other p){return p.getDimensionId();}}",
            "import net.minecraft.world.World; class T { int x(World w){return w.provider.getDimension();}}"
        )
        for ((index, text) in cases.withIndex()) {
            val dir = temp.resolve("case$index")
            val pre = "package third.path; $text"
            val f = put(dir, "T.java", pre)
            assertEquals(0, rule.apply(dir).changeCount, pre)
            assertEquals(pre, Files.readString(f))
        }
    }

    @Test
    fun `possible provider override is reported not silently dispatched differently`() {
        val pre = "package third.path; import net.minecraft.world.World; class T { int x(World w){return w.provider.getDimensionId();}}"
        val f = put(temp, "T.java", pre)
        put(temp, "Derived.java", """
            package third.path;
            import net.minecraft.world.WorldProvider;
            abstract class Derived extends WorldProvider {
                public int getDimensionId() { return 42; }
            }
        """.trimIndent())
        val result = rule.apply(temp)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.any { "override" in it })
        assertEquals(pre, Files.readString(f))
    }

    private fun put(dir: Path, name: String, text: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), text)
    }
}
