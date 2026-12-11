package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class LegacyChatParameterReceiverTest {
    @TempDir lateinit var project: Path

    @Test
    fun boundParameterAndParenthesesAreHeldWithoutTouchingFile() {
        val source = """
            import net.minecraft.network.chat.Component;
            import net.minecraft.network.chat.TranslatableComponent;
            final class TestCase {
                interface Sink { void accept(Component part, int n); }
                void act(Sink sink) { (sink).accept((new TranslatableComponent("key")), 1); }
            }
        """.trimIndent()
        val file = sourceFile(source)
        val result = LegacyChatFactories().apply(project)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.single().contains("unproved parameter receiver"))
        assertEquals(source, file.readText())
    }

    @Test
    fun exactStockSerializerShapeIsOutsideThisHold() {
        val file = sourceFile("""
            import net.minecraft.network.chat.Component;
            import net.minecraft.network.chat.TranslatableComponent;
            final class TestCase {
                String read() { return Component.Serializer.toJson(new TranslatableComponent("key")); }
            }
        """.trimIndent())
        val result = LegacyChatFactories().apply(project)
        assertTrue(result.skipped.isEmpty())
        assertEquals(1, result.changeCount)
        assertTrue(file.readText().contains("Component.Serializer.toJson(Component.translatable("))
    }

    private fun sourceFile(source: String) =
        project.resolve("src/main/java").createDirectories().resolve("TestCase.java").also { it.writeText(source) }
}
