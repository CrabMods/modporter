package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportToolDurabilityTest {
    @TempDir lateinit var root: Path

    private val input = """
        package sample;
        import net.minecraft.world.item.ToolMaterial;
        final class Defaults {
            int value = ToolMaterial.STONE.durability();
        }
    """.trimIndent()

    private fun put(s: String): Path {
        val f = root.resolve("src/main/java/sample/Defaults.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f, s)
    }

    @Test fun sameScalarWithOrWithoutOtherMaterialUsage() {
        for (source in listOf(input.replace("\n", "\r\n"), input.replace(
            "int value", "ToolMaterial also = ToolMaterial.IRON; int value"))) {
            val file = put(source)
            val plan = BackportIdentifierPass().analyze(root)
            assertTrue(plan.errors.isEmpty(), plan.errors.toString())
            val expected = source
                .replace("ToolMaterial.STONE.durability()", "net.minecraft.world.item.Tiers.STONE.getUses()")
                .let { if ("also" in source) it else it.replace("import net.minecraft.world.item.ToolMaterial;", "") }
            assertEquals(expected, plan.changes.single().after)
            assertEquals(source, Files.readString(file))
        }
    }

    @Test fun noUnknownMaterialOrAmbiguousOwner() {
        for (source in listOf(input.replace("STONE", "COPPER"), input.replace("int value", "Object ToolMaterial; int value"),
            input.replace("durability()", "durability(4)"), input.replace(".durability()", "::durability"))) {
            val out = put(source)
            val plan = BackportIdentifierPass().apply(root)
            assertTrue(plan.errors.isNotEmpty(), source)
            assertTrue(plan.changes.isEmpty(), source)
            assertEquals(source, Files.readString(out))
        }
        val unrelated = input.replace("net.minecraft.world.item.ToolMaterial", "different.ToolMaterial")
        put(unrelated)
        val plan = BackportIdentifierPass().analyze(root)
        assertTrue(plan.errors.isEmpty() && plan.changes.isEmpty(), plan.toString())
    }
}
