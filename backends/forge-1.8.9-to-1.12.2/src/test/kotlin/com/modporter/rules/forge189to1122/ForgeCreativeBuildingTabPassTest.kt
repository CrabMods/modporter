package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeCreativeBuildingTabPassTest {
    @TempDir lateinit var dir: Path
    private val base = "package unrelated;\r\nimport net.minecraft.block.Block;\r\n" +
        "import net.minecraft.creativetab.CreativeTabs;\r\n"
    @Test fun onlyProvenNativeConstructorAndIdempotence() {
        val file = Files.writeString(dir.resolve("Example.java"), base +
            "abstract class Example extends Block { Example() { this.setCreativeTab(CreativeTabs./*x*/tabBlock); " +
            "this.setCreativeTab(CreativeTabs.tabBrewing); this.setCreativeTab(CreativeTabs.tabMaterials); } }\r\n")
        val p = ForgeCreativeBuildingTabPass()
        assertEquals(1, p.analyze(dir).changes.size)
        assertEquals(1, p.apply(dir).changes.size)
        val content = Files.readString(file)
        assertTrue(content.contains("CreativeTabs./*x*/BUILDING_BLOCKS"))
        assertTrue(content.contains("CreativeTabs.tabBrewing"))
        assertTrue(content.contains("CreativeTabs.tabMaterials"))
        assertEquals(0, p.apply(dir).changes.size)
    }
    @Test fun nativeArgumentInArbitraryMethodAndEscapesHeld() {
        held(base + "abstract class Example extends Block { void x() { this.setCreativeTab(CreativeTabs.tabBlock); } }\r\n")
        held(base + "abstract class Example extends Block { Example() { setCreativeTab(CreativeTabs.tabBlock); } }\r\n")
    }
    @Test fun foreignBlockOrSetterHeld() {
        held(base.replace("net.minecraft.block.Block", "foreign.Block") +
            "abstract class Example extends Block { Example() { this.setCreativeTab(CreativeTabs.tabBlock); } }\r\n")
        held(base + "abstract class Example extends Block { Example() { this.setCreativeTab(CreativeTabs.tabBlock); } " +
            "public Block setCreativeTab(CreativeTabs value) { return this; } }\r\n")
    }
    private fun held(before: String) {
        val file = Files.writeString(dir.resolve("Example.java"), before)
        assertEquals(0, ForgeCreativeBuildingTabPass().apply(dir).changes.size)
        assertEquals(before, Files.readString(file))
    }
}
