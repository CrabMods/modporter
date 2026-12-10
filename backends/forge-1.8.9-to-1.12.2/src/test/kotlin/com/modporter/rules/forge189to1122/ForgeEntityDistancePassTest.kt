package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeEntityDistancePassTest {
    @TempDir lateinit var temp: Path
    private val rule = ForgeEntityDistancePass()

    @Test
    fun `verified native inherited attack target binds squared Entity overload`() {
        val pre = source("hill.meadow", "extends net.minecraft.entity.passive.EntityTameable", "", """
            Object read() {
                String literal = "getDistanceSqToEntity";
                // this.getAttackTarget().getDistanceSqToEntity(this)
                return this.getAttackTarget().getDistanceSqToEntity(this) > 121.0D;
            }
        """.trimIndent()).replace("\n", "\r\n")
        val f = put(temp, "Probe.java", pre)
        assertEquals(1, rule.analyze(temp).changeCount)
        assertEquals(pre, Files.readString(f))
        assertEquals(1, rule.apply(temp).changeCount)
        val expect = pre.replace("return this.getAttackTarget().getDistanceSqToEntity(this)",
            "return this.getAttackTarget().getDistanceSq(this)")
        assertEquals(expect, Files.readString(f))
        assertEquals(0, rule.apply(temp).changeCount)
    }

    @Test
    fun `unrelated namespace exact formal EntityPlayer and typed Entity preserve both overloads`() {
        val pre = source("plain.geometry", "", nativeImports, """
            double read(EntityPlayer p, Entity e) {
                return p.getDistanceToEntity(e) + p.getDistanceSqToEntity(e);
            }
        """.trimIndent())
        val f = put(temp, "Probe.java", pre)
        assertEquals(2, rule.apply(temp).changeCount)
        assertEquals(pre.replace("p.getDistanceToEntity", "p.getDistance")
            .replace("p.getDistanceSqToEntity", "p.getDistanceSq"), Files.readString(f))
    }

    @Test
    fun `unknown owner wildcard nullable ambiguity and unrelated qualified call are unchanged`() {
        val negatives = listOf(
            source("plain.geometry", "", "import vendor.Entity;", "Object r(Entity e) {return e.getDistanceToEntity(e);}"),
            source("plain.geometry", "", "import net.minecraft.entity.*;", "Object r(Entity e) {return e.getDistanceToEntity(e);}"),
            source("plain.geometry", "", nativeImports, "Object r(Entity e) {return e.getDistanceSqToEntity(null);}"),
            source("plain.geometry", "", nativeImports, "Object r(Entity e) {return e.getDistanceSqToEntity(pos);}"),
            source("plain.geometry", "", nativeImports, "Object r(Entity e) {return unknown().getDistanceToEntity(e);}"),
            source("plain.geometry", "extends VendorBase", nativeImports,
                "Object r() {return this.getAttackTarget().getDistanceSqToEntity(this);}"),
            source("plain.geometry", "extends net.minecraft.entity.passive.EntityTameable", nativeImports,
                "Entity getAttackTarget() { return null; } Object r() { return this.getAttackTarget().getDistanceSqToEntity(this); }")
        )
        for ((i, text) in negatives.withIndex()) {
            val dir = temp.resolve("case$i")
            val f = put(dir, "Probe.java", text)
            assertEquals(0, rule.apply(dir).changeCount, text)
            assertEquals(text, Files.readString(f))
        }
    }

    @Test
    fun `unresolved virtual override conservatively blocks only this pass`() {
        val pre = source("plain.geometry", "", nativeImports, "Object r(Entity e) {return e.getDistanceToEntity(e);}")
        val f = put(temp, "Probe.java", pre)
        put(temp, "Local.java", "package plain.geometry; class Local { float getDistance(Object x){ return -1F; } }")
        val result = rule.apply(temp)
        assertTrue(result.skipped.any { "custom distance override" in it })
        assertEquals(0, result.changeCount)
        assertEquals(pre, Files.readString(f))
    }

    private fun put(dir: Path, name: String, text: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), text)
    }

    private fun source(pkg: String, ancestry: String, imports: String, body: String) = """
        package $pkg;
        $imports
        abstract class Probe $ancestry {
            $body
        }
    """.trimIndent()

    private val nativeImports = "import net.minecraft.entity.Entity;\nimport net.minecraft.entity.player.EntityPlayer;"
}
