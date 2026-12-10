package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeWorldSpawnEntityPassTest {
    @TempDir lateinit var temp: Path
    private val pass = ForgeWorldSpawnEntityPass()

    @Test
    fun `typed formal world preserves boolean argument evaluation and CRLF`() {
        val pre = code("meadow.charge", "World w, Entity e",
            "return enabled && w.spawnEntityInWorld(select(e)); // w.spawnEntityInWorld(e)")
            .replace("\n", "\r\n")
        val file = put(temp, "Action.java", pre)
        assertEquals(1, pass.analyze(temp).changeCount)
        assertEquals(pre, Files.readString(file))
        assertEquals(1, pass.apply(temp).changeCount)
        assertEquals(pre.replace("w.spawnEntityInWorld(select(e))", "w.spawnEntity(select(e))"), Files.readString(file))
        assertEquals(0, pass.apply(temp).changeCount)
    }

    @Test
    fun `fully qualified proved World in an unrelated namespace`() {
        val pre = code("stone.canopy", "net.minecraft.world.World w, Entity e",
            "String text = \"w.spawnEntityInWorld(e)\"; return w.spawnEntityInWorld(e);",
            importLine = "")
        val f = put(temp, "Action.java", pre)
        assertEquals(1, pass.apply(temp).changeCount)
        assertEquals(pre.replace("return w.spawnEntityInWorld(e);", "return w.spawnEntity(e);"), Files.readString(f))
    }

    @Test
    fun `unsupported or unrelated owner binding leaves exact source`() {
        val cases = listOf(
            code("a.b", "World w, Entity e", "return w.spawnEntityInWorld(e);", "import vendor.World;"),
            code("a.b", "World w, Entity e", "return w.spawnEntityInWorld(e);", "import net.minecraft.world.*;"),
            code("a.b", "World w, Entity e", "return w.spawnEntityInWorld();"),
            code("a.b", "World w, Entity e", "return this.w.spawnEntityInWorld(e);"),
            code("a.b", "World w, Entity e", "w = other; return w.spawnEntityInWorld(e);"),
            code("a.b", "World w, Entity e", "return wrapper.getWorld().spawnEntityInWorld(e);"),
            code("a.b", "World w, Entity e", "return w.spawnEntity(e);"),
            code("a.b", "World w, Entity e", "java.util.function.Predicate<Entity> p = w::spawnEntityInWorld; return p.test(e);")
        )
        cases.forEachIndexed { i, pre ->
            val dir = temp.resolve("case$i")
            val f = put(dir, "Action.java", pre)
            assertEquals(0, pass.apply(dir).changeCount)
            assertEquals(pre, Files.readString(f))
        }
    }

    @Test
    fun `possible local dispatch override is a reported refusal`() {
        val f = put(temp, "Action.java", code("a.b", "World w, Entity e", "return w.spawnEntityInWorld(e);"))
        val pre = Files.readString(f)
        put(temp, "Custom.java", """
            package a.b;
            import net.minecraft.world.World;
            import net.minecraft.entity.Entity;
            abstract class Custom extends World {
                public boolean spawnEntity(Entity x) { return false; }
            }
        """.trimIndent())
        val result = pass.apply(temp)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.any { "override" in it })
        assertEquals(pre, Files.readString(f))
    }

    private fun put(dir: Path, name: String, source: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), source)
    }

    private fun code(pkg: String, parameters: String, body: String,
                     importLine: String = "import net.minecraft.world.World;") = """
        package $pkg;
        $importLine
        import net.minecraft.entity.Entity;
        class Action {
            boolean call($parameters) {
                $body
            }
        }
    """.trimIndent()
}
