package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedBlockStateContainerPassTest {
    @TempDir lateinit var temp: Path

    @Test fun sameOwnerAndFixedPropertiesKeepArgumentOrder() {
        val pass=fixture()
        val source=write("Fixture.java",program())
        val result=pass.apply(root())
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertEquals(program().replace("BlockState", "BlockStateContainer").replace("createBlockStateContainer","createBlockState"),
            Files.readString(source))
        assertEquals(0,pass.apply(root()).changeCount)
    }

    @Test fun duplicateNamesAndDynamicFactoriesFailWithoutWriting() {
        val pass=fixture()
        for ((name,reason) in listOf("\"lit\"" to "Duplicate property", "new String(\"age\")" to "known string literal")) {
            val original=program(name)
            val source=write("Fixture.java",original)
            val result=pass.apply(root())
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.any { reason in it.reason },result.toString())
            assertEquals(original,Files.readString(source))
        }
    }

    @Test fun opaqueContainerConsumerInAnotherUnitIsHeld() {
        val pass=fixture()
        val source=write("Fixture.java",program())
        write("Reader.java","package specimen; class Reader { Object peek(Fixture f){return f.createBlockState();} }")
        val result=pass.apply(root())
        assertEquals(0,result.changeCount,result.toString())
        assertTrue(result.refusals.any { "consumer outside" in it.reason },result.toString())
        assertEquals(program(),Files.readString(source))
    }

    private fun program(age: String="\"age\"") = """
        package specimen;
        import net.minecraft.block.Block;
        import net.minecraft.block.properties.*;
        import net.minecraft.block.material.Material;
        import net.minecraft.block.state.BlockState;
        final class Fixture extends Block {
            Fixture(){super((Material)null);}
            private static final PropertyBool LIT=PropertyBool.create("lit");
            private static final PropertyInteger AGE=PropertyInteger.create($age,0,2);
            @Override protected BlockState createBlockState(){return new BlockState(this,LIT,AGE);}
        }
    """.trimIndent()

    private fun root()=temp.resolve("project")

    private fun write(name: String,text: String): Path = root().resolve("src/main/java/$name").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun fixture(): ForgeTypedBlockStateContainerPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old SDK and distinct staged target compiler authority required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedBlockStateContainerPass.profile}\n$old\n$target\n")
        return ForgeTypedBlockStateContainerPass(selector)
    }
}
