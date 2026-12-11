package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedBlockConstructorMaterialPassTest {
    @TempDir lateinit var temp: Path

    @Test fun importedMaterialInStockBlockConstructor() {
        val original="import net.minecraft.block.Block; import net.minecraft.block.material.Material; final class Sample extends Block { Sample(){super(Material.wood);} }"
        verify(original,"Material.wood","Material.WOOD")
    }

    @Test fun fullyQualifiedMaterialRetainsStockPillarCall() {
        val original="class Sample extends net.minecraft.block.BlockRotatedPillar { Sample(){super(net.minecraft.block.material.Material.iron);} }"
        verify(original,"Material.iron","Material.IRON")
    }

    @Test fun customSuperAndOpenConsumersStayHeld() {
        val p=pass()
        val original="""
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            class Parent extends Block { Parent(Material material){super(material);} }
            final class Sample extends Parent { Sample(){super(Material.wood);} }
        """.trimIndent()
        val f=src(original)
        val result=p.apply(project())
        assertEquals(0,result.changeCount,result.toString())
        assertTrue(result.refusals.any { "one-material stock" in it.reason },result.toString())
        assertEquals(original,Files.readString(f))
        val loose="import net.minecraft.block.material.Material; class Sample { Object read(){return Material.wood;} }"
        Files.writeString(f,loose)
        val escape=p.apply(project())
        assertEquals(0,escape.changeCount,escape.toString())
        assertTrue(escape.refusals.any { "outside the closed" in it.reason },escape.toString())
        assertEquals(loose,Files.readString(f))
    }

    private fun verify(original: String, before: String, after: String) {
        val p=pass()
        val f=src(original)
        val result=p.apply(project())
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertEquals(original.replace(before,after),Files.readString(f))
        assertEquals(0,p.apply(project()).changeCount)
    }

    private fun project()=temp.resolve("project")
    private fun src(text: String): Path = project().resolve("src/main/java/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun pass(): ForgeTypedBlockConstructorMaterialPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old SDK and staged target compiler authority required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedBlockConstructorMaterialPass.profile}\n$old\n$target\n")
        return ForgeTypedBlockConstructorMaterialPass(selector)
    }
}
