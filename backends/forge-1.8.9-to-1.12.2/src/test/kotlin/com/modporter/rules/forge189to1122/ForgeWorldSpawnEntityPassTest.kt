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
    fun `typed formal world and its CRLF source are held without changing evaluation`() {
        val pre = code("meadow.charge", "World w, Entity e",
            "return enabled && w.spawnEntityInWorld(select(e)); // w.spawnEntityInWorld(e)")
            .replace("\n", "\r\n")
        val file = put(temp, "Action.java", pre)
        for (result in listOf(pass.analyze(temp), pass.apply(temp))) {
            assertEquals(0, result.changeCount)
            val hold = result.refusals.single()
            assertEquals("forge189-world-spawn-entity", hold.ruleId)
            assertEquals(file, hold.file)
            assertEquals(6, hold.line)
            assertTrue("duplicate-UUID" in hold.reason)
        }
        assertEquals(pre, Files.readString(file))
    }

    @Test
    fun `fully qualified stock World is held in an unrelated namespace`() {
        val pre = code("stone.canopy", "net.minecraft.world.World w, Entity e",
            "String text = \"w.spawnEntityInWorld(e)\"; return w.spawnEntityInWorld(e);",
            importLine = "")
        val f = put(temp, "Action.java", pre)
        val result = pass.apply(temp)
        assertEquals(0, result.changeCount)
        assertEquals(1, result.refusals.size)
        assertEquals(pre, Files.readString(f))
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
            val result = pass.apply(dir)
            assertEquals(0, result.changeCount)
            assertTrue(result.refusals.isEmpty(), result.toString())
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
