package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeBlocksStaticFieldPassTest {
    @TempDir lateinit var temp: Path
    private val pass = ForgeBlocksStaticFieldPass()

    @Test
    fun `exact owner rewrites three field tokens but leaves comments strings and other fields byte identical`() {
        val pre = source("terrain.pine", "Canopy", body = """
            Object[] blocks = { Blocks.air, Blocks.log, Blocks.leaves, Blocks.log2, Blocks.AIR };
            String quote = "Blocks.air, Blocks.leaves";
            // Blocks.air, Blocks.log, Blocks.leaves
        """.trimIndent()).replace("\n", "\r\n")
        val f = put(temp, "Canopy.java", pre)
        assertEquals(3, pass.analyze(temp).changeCount)
        assertEquals(pre, Files.readString(f))
        val expected = pre.replace("Blocks.air, Blocks.log, Blocks.leaves, Blocks.log2",
            "Blocks.AIR, Blocks.LOG, Blocks.LEAVES, Blocks.log2")
        val result = pass.apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertEquals(3, result.changeCount)
        assertEquals(expected, Files.readString(f))
        assertEquals(0, pass.apply(temp).changeCount)
    }

    @Test
    fun `different source hierarchy resolves same exact vanilla owner`() {
        val pre = source("ritual.nether", "Vein", parents = "extends Base",
            body = "Object ore = Blocks.netherrack;")
        put(temp, "Base.java", "package ritual.nether; class Base {}")
        val f = put(temp, "Vein.java", pre)
        assertEquals(1, pass.apply(temp).changeCount)
        assertEquals(pre.replace("Blocks.netherrack", "Blocks.NETHERRACK"), Files.readString(f))
    }

    @Test
    fun `custom unresolved and shadowed qualifiers are byte identical`() {
        val cases = listOf(
            source("notminecraft.caves", "Other", owner = "import vendor.Blocks;",
                body = "Object block = Blocks.air;"),
            source("notminecraft.caves", "Wildcard", owner = "import net.minecraft.init.*;",
                body = "Object block = Blocks.air;"),
            source("notminecraft.caves", "StaticImport", owner = "import static net.minecraft.init.Blocks.air;",
                body = "Object block = air;"),
            source("notminecraft.caves", "StaticShadow", owner = "import net.minecraft.init.Blocks;\nimport static vendor.Table.*;",
                body = "Object block = Blocks.air;"),
            source("notminecraft.caves", "LocalShadow",
                body = "Object get(vendor.Blocks Blocks) { return Blocks.air; }"),
            source("notminecraft.caves", "Anonymous",
                body = "Object a = new Object() { Object get() { return new Box(Blocks.air); } };"),
            source("notminecraft.caves", "UnknownParent", parents = "extends External",
                body = "Object block = Blocks.air;"),
            source("notminecraft.caves", "AlreadyTarget",
                body = "Object[] blocks = { Blocks.AIR, Blocks.NETHERRACK };")
        )
        for ((i, pre) in cases.withIndex()) {
            val folder = temp.resolve("input$i")
            val f = put(folder, "Example.java", pre)
            assertEquals(0, pass.apply(folder).changeCount, pre)
            assertEquals(pre, Files.readString(f))
        }
    }

    @Test
    fun `inherited competitor and fake platform declarations are refused`() {
        val pre = source("neutral.ice", "Child", parents = "extends Base", body = "Object block = Blocks.air;")
        val dir = temp.resolve("lookup")
        put(dir, "Base.java", "package neutral.ice; class Base { vendor.Blocks Blocks; }")
        val f = put(dir, "Child.java", pre)
        assertEquals(0, pass.apply(dir).changeCount)
        assertEquals(pre, Files.readString(f))

        val other = temp.resolve("fake")
        put(other, "Blocks.java", "package net.minecraft.init; public class Blocks { public static Object air; }")
        val g = put(other, "Runner.java", source("neutral.ice", "Runner", body = "Object data = Blocks.air;"))
        val before = Files.readString(g)
        val result = pass.apply(other)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.any { "competing Minecraft Blocks" in it })
        assertEquals(before, Files.readString(g))
    }

    private fun put(dir: Path, name: String, text: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), text)
    }

    private fun source(pkg: String, name: String, owner: String = "import net.minecraft.init.Blocks;",
                       parents: String = "", body: String): String = """
        package $pkg;
        $owner
        class $name $parents {
            $body
        }
    """.trimIndent()
}
