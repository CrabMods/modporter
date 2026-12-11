package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedBlockMaskBridgePassTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesPublicVirtualLegacyAndAddsOneStockBridgePerCallback() {
        val p=pass()
        val input=specimen("")
        val f=source(input)
        val result=p.apply(project())
        assertEquals(2,result.acceptedMatches.size,result.toString())
        val output=Files.readString(f)
        for ((name,value) in listOf("isOpaqueCube" to true, "isFullCube" to false)) {
            assertTrue("public boolean $name() { return $value; }" in output)
            assertTrue("@Override\n    public boolean $name(final net.minecraft.block.state.IBlockState modPorterState) { return this.$name(); }" in output)
        }
        assertEquals(0,p.apply(project()).changeCount)
    }

    @Test fun opaqueReflectionAndCompetingOverloadStayUntouched() {
        val p=pass()
        for (body in listOf(
            "public int observe(){return getClass().getDeclaredMethods().length;}",
            "public boolean isOpaqueCube(String value){return value.length()!=0;}",
            "public java.util.function.BooleanSupplier ref(){return this::isOpaqueCube;}"
        )) {
            val original=specimen(body)
            val f=source(original)
            val result=p.apply(project())
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.any { "Competing block-mask" in it.reason },result.toString())
            assertEquals(original,Files.readString(f))
        }
    }

    @Test fun dynamicOldBodyIsHeldNotReplacedWithConstant() {
        val p=pass()
        val original=specimen("").replace("return true;","return getClass().isSynthetic();")
        val f=source(original)
        val result=p.apply(project())
        assertEquals(0,result.changeCount,result.toString())
        assertTrue(result.refusals.any { "boolean constant override" in it.reason },result.toString())
        assertEquals(original,Files.readString(f))
    }

    private fun specimen(body: String) = """
        package specimen;
        import net.minecraft.block.Block;
        import net.minecraft.block.material.Material;
        public class Sample extends Block {
            public Sample(Material m){super(m);}
            @Override
            public boolean isOpaqueCube() { return true; }
            @Override
            public boolean isFullCube() { return false; }
            $body
        }
    """.trimIndent()

    private fun project()=temp.resolve("project")
    private fun source(text: String): Path = project().resolve("src/main/java/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun pass(): ForgeTypedBlockMaskBridgePass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old SDK and staged target compiler authority required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedBlockMaskBridgePass.profile}\n$old\n$target\n")
        return ForgeTypedBlockMaskBridgePass(selector)
    }
}
