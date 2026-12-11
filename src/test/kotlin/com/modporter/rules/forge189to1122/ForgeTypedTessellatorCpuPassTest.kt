package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedTessellatorCpuPassTest {
    @TempDir lateinit var temp: Path

    @Test fun exactTexAndTintedNativeBatches() {
        val (pass, root) = fixture()
        for ((format, color) in listOf(
            "new VertexFormat().addElement(DefaultVertexFormats.POSITION_3F).addElement(DefaultVertexFormats.TEX_2F)" to "",
            "new VertexFormat().addElement(DefaultVertexFormats.POSITION_3F).addElement(DefaultVertexFormats.TEX_2F).addElement(DefaultVertexFormats.COLOR_4UB)" to ".color(1,2,3,255)"
        )) {
            val input = wrap("""
                final Tessellator t=new Tessellator(64);
                t.getWorldRenderer().begin(7, $format);
                t.getWorldRenderer().pos(1,2,3).tex(0.125,0.75)$color.endVertex();
                t.getWorldRenderer().finishDrawing();
            """.trimIndent())
            val source = write(root, input)
            val result = pass.apply(root)
            assertEquals(0, result.errorCount, result.toString())
            assertEquals(3, result.acceptedMatches.size, result.toString())
            assertEquals(input.replace("getWorldRenderer", "getBuffer"), Files.readString(source))
        }
    }

    @Test fun rejectsOpenGetterNominalEscapeAndUpload() {
        val (pass, root) = fixture()
        val open = """
            package alpha;
            import net.minecraft.client.renderer.Tessellator;
            final class Sample { Object open(Tessellator t){return t.getWorldRenderer();} }
        """.trimIndent()
        val cases = listOf(
            open to "exact fresh final local",
            wrap("final Tessellator t=new Tessellator(64); Object escaped=t.getWorldRenderer();") to "never escape",
            wrap(
                "final Tessellator t=new Tessellator(64); t.getWorldRenderer().begin(7,new VertexFormat().addElement(DefaultVertexFormats.POSITION_3F).addElement(DefaultVertexFormats.TEX_2F));" +
                    "t.getWorldRenderer().pos(1,2,3).tex(0,1).endVertex(); t.getWorldRenderer().finishDrawing(); t.draw();"
            ) to "unverified uploader"
        )
        for ((input, reason) in cases) {
            val source = write(root,input)
            val result = pass.apply(root)
            assertEquals(0, result.changeCount, result.toString())
            assertTrue(result.refusals.any { reason in it.reason }, result.toString())
            assertEquals(input,Files.readString(source))
        }
    }

    @Test fun refusesIncompleteWrongFormatOrUnderCapacityBatch() {
        val (pass, root) = fixture()
        val cases = listOf(
            wrap("final Tessellator t=new Tessellator(32); t.getWorldRenderer().begin(7,new VertexFormat().addElement(DefaultVertexFormats.POSITION_3F).addElement(DefaultVertexFormats.TEX_2F));") to "capacity",
            wrap("final Tessellator t=new Tessellator(64); t.getWorldRenderer().begin(7,DefaultVertexFormats.POSITION_TEX);") to "shared VertexFormat is mutable",
            wrap("final Tessellator t=new Tessellator(64); t.getWorldRenderer().begin(7,new VertexFormat().addElement(DefaultVertexFormats.POSITION_3F).addElement(DefaultVertexFormats.TEX_2F));") to "one contiguous"
        )
        for ((input, reason) in cases) {
            val source = write(root,input)
            val result = pass.apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.any { reason in it.reason },result.toString())
            assertEquals(input,Files.readString(source))
        }
    }

    private fun wrap(body: String) = """
        package alpha;
        import net.minecraft.client.renderer.Tessellator;
        import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
        import net.minecraft.client.renderer.vertex.VertexFormat;
        final class Sample { void batch(){ $body } }
    """.trimIndent()

    private fun write(root: Path, input: String): Path = root.resolve("src/main/java/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it, input)
    }

    private fun fixture(): Pair<ForgeTypedTessellatorCpuPass, Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named client SDKs not configured")
        val manifest = temp.resolve("profile")
        Files.writeString(manifest, "${ForgeTypedTessellatorCpuPass.profile}\n$old\n$target\n")
        return ForgeTypedTessellatorCpuPass(manifest) to temp.resolve("project").toAbsolutePath()
    }
}
