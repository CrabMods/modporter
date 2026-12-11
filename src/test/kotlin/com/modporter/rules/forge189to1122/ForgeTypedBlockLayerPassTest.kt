package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedBlockLayerPassTest {
    @TempDir lateinit var temp: Path

    @Test fun exactPublicOverrideOnBlockPreservesDispatchAndConstant() {
        val input = """
            package alpha;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.util.EnumWorldBlockLayer;
            class Fixture extends Block {
                Fixture(){super((Material)null);}
                @Override public EnumWorldBlockLayer getBlockLayer(){return EnumWorldBlockLayer.CUTOUT;}
            }
        """.trimIndent()
        verify(input)
    }

    @Test fun qualifiedConstantOnRotatedPillarDoesNotNeedSourceImports() {
        val input = """
            package beta;
            class Fixture extends net.minecraft.block.BlockRotatedPillar {
                Fixture(){super((net.minecraft.block.material.Material)null);}
                @Override public net.minecraft.util.EnumWorldBlockLayer getBlockLayer(){
                    return net.minecraft.util.EnumWorldBlockLayer.TRANSLUCENT;
                }
            }
        """.trimIndent()
        verify(input)
    }

    @Test fun competingLayerGateAndCrossUnitNominalUseFailWithoutEdits() {
        val p = pass()
        val first = """
            package gamma;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.util.EnumWorldBlockLayer;
            class Fixture extends Block {
                Fixture(){super((Material)null);}
                @Override public EnumWorldBlockLayer getBlockLayer(){return EnumWorldBlockLayer.CUTOUT;}
                %s
            }
        """.trimIndent()
        val custom = first.format("@Override public boolean canRenderInLayer(EnumWorldBlockLayer layer){return true;}")
        val f = source("Fixture.java",custom)
        val competing=p.apply(temp.resolve("project"))
        assertEquals(0,competing.changeCount,competing.toString())
        assertTrue(competing.refusals.any { "competing layer gate" in it.reason },competing.toString())
        assertEquals(custom,Files.readString(f))
        val fixed=first.format("")
        Files.writeString(f,fixed)
        source("Reader.java","package gamma; class Reader { Object peek(Fixture f){return f.getBlockLayer();} }")
        val escape=p.apply(temp.resolve("project"))
        assertEquals(0,escape.changeCount,escape.toString())
        assertTrue(escape.refusals.any { "Open callback" in it.reason },escape.toString())
        assertEquals(fixed,Files.readString(f))
    }

    private fun verify(input: String) {
        val p=pass()
        val f=source("Fixture.java",input)
        val result=p.apply(temp.resolve("project"))
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertEquals(input.replace("EnumWorldBlockLayer","BlockRenderLayer"),Files.readString(f))
        assertEquals(0,p.apply(temp.resolve("project")).changeCount)
    }

    private fun source(name: String,text: String): Path = temp.resolve("project/src/main/java/$name").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun pass(): ForgeTypedBlockLayerPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old SDK and staged target authority required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedBlockLayerPass.profile}\n$old\n$target\n")
        return ForgeTypedBlockLayerPass(selector)
    }
}
