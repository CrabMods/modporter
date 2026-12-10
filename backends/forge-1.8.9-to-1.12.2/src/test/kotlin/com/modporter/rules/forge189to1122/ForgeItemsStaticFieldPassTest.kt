package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeItemsStaticFieldPassTest {
    @TempDir lateinit var temp: Path
    private val rule = ForgeItemsStaticFieldPass()

    @Test
    fun `exact native bow and arrow readonly fields preserve lexical material`() {
        val pre = sample("poppy.reach", "import net.minecraft.init.Items;", "", """
            Object[] read() {
                String s = "Items.arrow Items.bow";
                // Items.arrow and Items.bow are commented here
                return new Object[] {Items.arrow, Items.bow, Items.potionitem, Items.ARROW};
            }
        """.trimIndent()).replace("\n", "\r\n")
        val f = put(temp, "Fixture.java", pre)
        assertEquals(2, rule.analyze(temp).changeCount)
        assertEquals(pre, Files.readString(f))
        val result = rule.apply(temp)
        assertEquals(2, result.changeCount)
        assertTrue(result.changes.any { "Lnet/minecraft/item/ItemBow;" in it.description })
        assertEquals(pre.replace("{Items.arrow, Items.bow", "{Items.ARROW, Items.BOW"), Files.readString(f))
        assertEquals(0, rule.apply(temp).changeCount)
    }

    @Test
    fun `independent source namespace closed ancestor retains exact item singleton key`() {
        val pre = sample("clay.path", "import net.minecraft.init.Items;", "extends Base",
            "Object[] fixed={Items.apple, Items.glowstone_dust, Items.golden_sword};")
        put(temp, "Base.java", "package clay.path; class Base {}")
        val f = put(temp, "Fixture.java", pre)
        assertEquals(3, rule.apply(temp).changeCount)
        assertEquals(pre.replace("Items.apple", "Items.APPLE").replace("Items.glowstone_dust", "Items.GLOWSTONE_DUST")
            .replace("Items.golden_sword", "Items.GOLDEN_SWORD"), Files.readString(f))
    }

    @Test
    fun `unresolved custom shadowed unsupported or alias fields stay untouched`() {
        val cases = listOf(
            sample("clay.path", "import vendor.Items;", "", "Object a = Items.arrow;"),
            sample("clay.path", "import net.minecraft.init.*;", "", "Object a = Items.arrow;"),
            sample("clay.path", "import static net.minecraft.init.Items.arrow;", "", "Object a = arrow;"),
            sample("clay.path", "import net.minecraft.init.Items;", "", "Object a = Items.potionitem;"),
            sample("clay.path", "import net.minecraft.init.Items;", "", "Object a = Items.dye;"),
            sample("clay.path", "import net.minecraft.init.Items;", "", "Object read(vendor.Items Items){ return Items.arrow; }"),
            sample("clay.path", "import net.minecraft.init.Items;", "extends Foreign", "Object a=Items.stick;"),
            sample("clay.path", "import net.minecraft.init.Items;", "", "void write(){ Items.arrow=null; }")
        )
        cases.forEachIndexed { i, pre ->
            val f = put(temp.resolve("n$i"), "Fixture.java", pre)
            assertEquals(0, rule.apply(f.parent).changeCount, pre)
            assertEquals(pre, Files.readString(f))
        }
    }

    @Test
    fun `source declares competing native Items type then scope is refused`() {
        val pre = sample("clay.path", "import net.minecraft.init.Items;", "", "Object a=Items.arrow;")
        val f = put(temp, "Fixture.java", pre)
        put(temp, "Items.java", "package net.minecraft.init; class Items { static Object arrow; }")
        val result = rule.apply(temp)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.any { "competing Minecraft Items" in it })
        assertEquals(pre, Files.readString(f))
    }

    private fun put(path: Path, name: String, src: String): Path {
        Files.createDirectories(path)
        return Files.writeString(path.resolve(name), src)
    }

    private fun sample(pkg: String, imports: String, hierarchy: String, members: String) = """
        package $pkg;
        $imports
        class Fixture $hierarchy {
            $members
        }
    """.trimIndent()
}
