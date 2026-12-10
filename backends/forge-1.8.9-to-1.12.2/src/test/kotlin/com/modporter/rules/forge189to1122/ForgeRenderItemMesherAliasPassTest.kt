package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeRenderItemMesherAliasPassTest {
    @TempDir lateinit var dir: Path
    private val initial = "import net.minecraft.client.Minecraft;\r\n" +
        "import net.minecraft.client.renderer.entity.RenderItem; // keep\r\n"
    private val local = "RenderItem alias = Minecraft.getMinecraft().getRenderItem(); "

    @Test fun knownAliasImportOnlyAndIdempotent() {
        val before = "package unrelated;\r\n" + initial +
            "class Example { Object use() { $local return alias.getItemModelMesher(); } }\r\n"
        val src = source(before)
        val pass = ForgeRenderItemMesherAliasPass()
        assertEquals(1, pass.analyze(dir).changes.size)
        assertEquals(before, Files.readString(src))
        assertEquals(1, pass.apply(dir).changes.size)
        assertEquals(before.replace("renderer.entity.RenderItem", "renderer.RenderItem"), Files.readString(src))
        assertEquals(0, pass.apply(dir).changes.size)
    }
    @Test fun escapedObjectAndReassignmentAreHeld() {
        for (body in listOf("return alias;", "alias = unknown; return alias.getItemModelMesher();",
            "consume(alias); return alias.getItemModelMesher();", "return alias::getItemModelMesher;")) {
            held(initial + "class Example { Object use() { $local $body } }\r\n")
        }
    }
    @Test fun foreignGetterAndMixedTypeUseAreHeld() {
        held(initial.replace("net.minecraft.client.Minecraft", "custom.Minecraft") +
            "class Example { Object use() { $local return alias.getItemModelMesher(); } }\r\n")
        held(initial + "class Example { RenderItem field; Object use() { $local return alias.getItemModelMesher(); } }\r\n")
        held(initial + "class Example { Object use() { Object Minecraft = foo; $local return alias.getItemModelMesher(); } }\r\n")
    }
    @Test fun externalHierarchyAndMethodReferenceRemainHeld() {
        held(initial + "class Example extends Unopened { Object use() { $local return alias.getItemModelMesher(); } }\r\n")
        held(initial + "class Example { Object use() { $local return alias.getItemModelMesher(3); } }\r\n")
    }
    private fun source(content: String) = Files.writeString(dir.resolve("Example.java"), content)
    private fun held(content: String) {
        val src = source(content)
        assertTrue(ForgeRenderItemMesherAliasPass().apply(dir).changes.isEmpty())
        assertEquals(content, Files.readString(src))
    }
}
