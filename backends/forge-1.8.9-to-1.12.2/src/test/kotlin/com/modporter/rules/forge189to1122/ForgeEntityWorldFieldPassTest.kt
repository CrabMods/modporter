package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeEntityWorldFieldPassTest {
    @TempDir lateinit var temp: Path
    private val pass = ForgeEntityWorldFieldPass()

    @Test
    fun `exact native type preserves reads writes formatting and idempotence`() {
        val source = specimen("hill.meadow", "HorseActor", "EntityHorse",
            "import net.minecraft.entity.passive.EntityHorse;", """
                Object a() { return this.worldObj; }
                void w(net.minecraft.world.World next) { this.worldObj = next; }
                String literal = "this.worldObj";
                // this.worldObj
            """.trimIndent()).replace("\n", "\r\n")
        val f = put(temp, "HorseActor.java", source)
        assertEquals(2, pass.analyze(temp).changeCount)
        assertEquals(source, Files.readString(f))
        assertEquals(2, pass.apply(temp).changeCount)
        val expected = source.replace("return this.worldObj;", "return this.world;")
            .replace("this.worldObj = next", "this.world = next")
        assertEquals(expected, Files.readString(f))
        assertEquals(0, pass.apply(temp).changeCount)
    }

    @Test
    fun `unrelated namespace and closed source hierarchy reaching fully qualified native root`() {
        put(temp, "Base.java", "package shape.plane; abstract class Base extends net.minecraft.entity.projectile.EntityArrow {}")
        put(temp, "Marker.java", "package shape.plane; interface Marker {}")
        val source = specimen("shape.plane", "Actor", "Base implements Marker", "", "Object x = this.worldObj;")
        val f = put(temp, "Actor.java", source)
        assertEquals(1, pass.apply(temp).changeCount)
        assertEquals(source.replace("this.worldObj", "this.world"), Files.readString(f))
    }

    @Test
    fun `vendor roots unqualified and arbitrary receivers and nested instance keep source exact`() {
        val cases = listOf(
            specimen("shape.plane", "Actor", "Entity", "import vendor.Entity;", "Object x = this.worldObj;"),
            specimen("shape.plane", "Actor", "Entity", "import net.minecraft.entity.*;", "Object x = this.worldObj;"),
            specimen("shape.plane", "Actor", "Entity", "import net.minecraft.entity.Entity;",
                "Object a(Entity e) { return e.worldObj; }"),
            specimen("shape.plane", "Actor", "Entity", "import net.minecraft.entity.Entity;",
                "Object a() { return worldObj; }"),
            specimen("shape.plane", "Actor", "Entity", "import net.minecraft.entity.Entity;",
                "Object x = new Object() { Object r() { return this.worldObj; } };"),
            specimen("shape.plane", "Actor", "Entity", "import net.minecraft.entity.Entity;",
                "class Nested { Object r() { return Actor.this.worldObj; } }"),
            specimen("shape.plane", "Actor", "Entity", "import net.minecraft.entity.Entity;",
                "Object x = this.world;")
        )
        cases.forEachIndexed { n, source ->
            val dir = temp.resolve("case$n")
            val f = put(dir, "Actor.java", source)
            assertEquals(0, pass.apply(dir).changeCount)
            assertEquals(source, Files.readString(f))
        }
    }

    @Test
    fun `old and new shadow fields and unauthenticated interfaces are fail closed`() {
        listOf("Object world;", "Object worldObj;").forEachIndexed { n, shadow ->
            val folder = temp.resolve("shadow$n")
            put(folder, "Base.java", "package shape.plane; import net.minecraft.entity.Entity; class Base extends Entity { $shadow }")
            val src = specimen("shape.plane", "Actor", "Base", "", "Object x = this.worldObj;")
            val f = put(folder, "Actor.java", src)
            val r = pass.apply(folder)
            assertEquals(0, r.changeCount)
            assertTrue(r.skipped.isNotEmpty())
            assertEquals(src, Files.readString(f))
        }
        val folder = temp.resolve("interface")
        put(folder, "External.java", "package shape.plane; interface External { Object world = null; }")
        val src = specimen("shape.plane", "Actor", "net.minecraft.entity.Entity implements External", "",
            "Object x = this.worldObj;")
        val f = put(folder, "Actor.java", src)
        assertEquals(0, pass.apply(folder).changeCount)
        assertEquals(src, Files.readString(f))
    }

    private fun put(dir: Path, name: String, source: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), source)
    }

    private fun specimen(pkg: String, name: String, base: String, importLine: String, body: String) = """
        package $pkg;
        $importLine
        abstract class $name extends $base {
            $body
        }
    """.trimIndent()
}
