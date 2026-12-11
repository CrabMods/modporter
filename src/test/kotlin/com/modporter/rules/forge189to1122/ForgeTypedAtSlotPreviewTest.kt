package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedAtSlotPreviewTest {
    @TempDir lateinit var temp: Path

    @Test fun nativeIntSpellingCanBeObservedButApplyDoesNotWrite() {
        val root=temp.resolve("positive")
        val text="public net.minecraft.entity.projectile.EntityArrow field_70252_j\n"
        val cfg=cfg(root,text)
        val check=pass()
        assertEquals(1,check.analyze(root).acceptedMatches.size)
        assertTrue(check.apply(root).errors.single().contains("Analyze-only"))
        assertEquals(text,Files.readString(cfg))
    }

    @Test fun removedFieldAndBroaderFlagsAreHeld() {
        val root=temp.resolve("held")
        val text="""
            public net.minecraft.network.NetHandlerPlayServer field_147380_r
            public-f net.minecraft.entity.projectile.EntityArrow field_70252_j
            public net.minecraft.entity.projectile.EntityArrow *
        """.trimIndent()
        val cfg=cfg(root,text)
        val result=pass().analyze(root)
        assertEquals(0,result.acceptedMatches.size)
        assertEquals(3,result.refusals.size)
        assertEquals(0,result.changeCount)
        assertEquals(text,Files.readString(cfg))
    }

    private fun cfg(root:Path,text:String):Path = root.resolve("author.cfg").also {
        Files.createDirectories(root)
        Files.writeString(it,text)
    }

    private fun pass():ForgeTypedAtSlotPreview {
        val names=listOf("MODPORTER_FORGE189_NAMED_SDK","MODPORTER_FORGE1122_CLIENT_SDK",
            "MODPORTER_FORGE189_MCP_TO_SRG","MODPORTER_FORGE1122_MCP_TO_SRG")
        val inputs=names.map(System::getenv)
        assumeTrue(inputs.none { it.isNullOrBlank() },"Exact paired SDKs and map inputs are required")
        val selector=temp.resolve("selector")
        Files.writeString(selector,(listOf(ForgeTypedAtSlotPreview.profile)+inputs+"author.cfg").joinToString("\n",postfix="\n"))
        return ForgeTypedAtSlotPreview(selector)
    }
}
