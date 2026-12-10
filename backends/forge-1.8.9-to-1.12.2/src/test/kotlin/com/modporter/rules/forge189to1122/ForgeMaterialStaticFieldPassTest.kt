package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeMaterialStaticFieldPassTest {
    @TempDir lateinit var temp: Path
    private val rule = ForgeMaterialStaticFieldPass()

    @Test
    fun `exact native material qualifier retains surrounding bytes`() {
        val pre = src("moss.ridge", "import net.minecraft.block.material.Material;", "", """
            Object material(boolean water) {
                String sample = "Material.water";
                // Material.rock
                return water ? Material.water : Material.rock;
            }
        """.trimIndent()).replace("\n", "\r\n")
        val f = put(temp, "View.java", pre)
        assertEquals(2, rule.analyze(temp).changeCount)
        assertEquals(pre, Files.readString(f))
        assertEquals(2, rule.apply(temp).changeCount)
        assertEquals(pre.replace("? Material.water : Material.rock", "? Material.WATER : Material.ROCK"), Files.readString(f))
        assertEquals(0, rule.apply(temp).changeCount)
    }

    @Test
    fun `different namespace closed parent preserves identity tests`() {
        val pre = src("valley.meadow", "import net.minecraft.block.material.Material;", "extends Base",
            "boolean choose(Object x){ return x == Material.glass || x == Material.barrier || x == Material.wood; }")
        put(temp, "Base.java", "package valley.meadow; class Base {}")
        val f = put(temp, "View.java", pre)
        assertEquals(3, rule.apply(temp).changeCount)
        assertEquals(pre.replace("Material.glass","Material.GLASS").replace("Material.barrier","Material.BARRIER")
            .replace("Material.wood","Material.WOOD"), Files.readString(f))
    }

    @Test
    fun `Bukkit enum and unsupported bindings stay byte exact`() {
        val cases = listOf(
            src("foreign.space", "import org.bukkit.Material;", "", "Object x = Material.EMERALD; Object a = Material.wood;"),
            src("foreign.space", "import net.minecraft.block.material.*;", "", "Object x = Material.glass;"),
            src("foreign.space", "import static net.minecraft.block.material.Material.glass;", "", "Object x = glass;"),
            src("foreign.space", "import net.minecraft.block.material.Material;", "", "Object x(vendor.Type Material){return Material.water;}"),
            src("foreign.space", "import net.minecraft.block.material.Material;", "extends Unresolved", "Object x=Material.iron;"),
            src("foreign.space", "import net.minecraft.block.material.Material;", "", "Object x = Material.lava;"),
            src("foreign.space", "import net.minecraft.block.material.Material;", "", "void x(){Material.iron = null;}"),
            src("foreign.space", "import net.minecraft.block.material.Material;", "", "Object x = Material.GLASS;")
        )
        cases.forEachIndexed { i, pre ->
            val f = put(temp.resolve("case$i"), "View.java", pre)
            assertEquals(0, rule.apply(f.parent).changeCount)
            assertEquals(pre, Files.readString(f))
        }
    }

    @Test
    fun `exact untrusted project shadow owner refuses the transform`() {
        val pre = src("foreign.space", "import net.minecraft.block.material.Material;", "", "Object x = Material.iron;")
        val f = put(temp, "View.java", pre)
        put(temp, "Material.java", "package net.minecraft.block.material; class Material { static Object iron; }")
        val result = rule.apply(temp)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.any { "competing Minecraft Material" in it })
        assertEquals(pre, Files.readString(f))
    }

    private fun put(dir: Path, name: String, text: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), text)
    }

    private fun src(pkg: String, imports: String, parent: String, body: String) = """
        package $pkg;
        $imports
        class View $parent {
            $body
        }
    """.trimIndent()
}
