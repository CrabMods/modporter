package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTileRegistrationSpellingPassTest {
    @TempDir lateinit var temp: Path

    @Test fun canonicalConstantIsObservedButNeverWrites() {
        val (root,file,before)=source("canonical", """
            static final String KEY = "example:box";
            static void register() { GameRegistry.registerTileEntity(A.class,KEY); }
        """)
        val pass=pass("canonical")
        val result=pass.analyze(root)
        assertEquals(1,result.acceptedMatches.size)
        assertEquals(0,result.changeCount)
        assertTrue(pass.apply(root).errors.single().contains("Analyze-only"))
        assertEquals(before,Files.readString(file))
    }

    @Test fun targetNormalizationCollisionAndRepeatClassRefuse() {
        val (root,file,before)=source("collisions", """
            static void register() {
                GameRegistry.registerTileEntity(A.class,"example:Storage");
                GameRegistry.registerTileEntity(B.class,"example:storage");
                GameRegistry.registerTileEntity(C.class,"example:one");
                GameRegistry.registerTileEntity(C.class,"example:two");
            }
        """)
        val result=pass("collisions").analyze(root)
        assertEquals(0,result.acceptedMatches.size)
        assertEquals(4,result.refusals.size)
        assertEquals(0,result.changeCount)
        assertEquals(before,Files.readString(file))
    }

    private fun source(name:String,body:String): Triple<Path,Path,String> {
        val root=temp.resolve(name)
        val file=root.resolve("src/main/java/TestTile.java")
        val text="""
            import net.minecraft.tileentity.TileEntity;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            class TestTile {
                static class A extends TileEntity {}
                static class B extends TileEntity {}
                static class C extends TileEntity {}
                $body
            }
        """.trimIndent()
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return Triple(root,file,text)
    }

    private fun pass(label:String): ForgeTileRegistrationSpellingPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val selector=temp.resolve("$label.profile")
        Files.writeString(selector,"${ForgeTileRegistrationSpellingPass.profile}\n$old\n$target\n")
        return ForgeTileRegistrationSpellingPass(selector)
    }
}
