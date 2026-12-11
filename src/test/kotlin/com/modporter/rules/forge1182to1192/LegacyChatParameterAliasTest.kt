package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class LegacyChatParameterAliasTest {
    @TempDir lateinit var root: Path

    @Test fun exactFinalAliasChainReachesTheOriginalParameter() {
        val body = """
            void run(java.util.function.Consumer<Component> receiver) {
                final var a = receiver;
                {
                    final var b = (a);
                    (b).accept(new TranslatableComponent("key"));
                }
            }
        """.trimIndent()
        val file = source(body)
        val before = file.readText()
        val result = LegacyChatFactories().apply(root)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.single().contains("unproved parameter receiver"))
        assertEquals(before, file.readText())
    }

    @Test fun closedLocalMethodReferenceDoesNotBecomeAParameterBySpelling() {
        val file = source("""
            String run(java.util.function.Function<Component, String> foreign) {
                final java.util.function.Function<Component, String> local = Component::getString;
                final var alias = local;
                return alias.apply(new TranslatableComponent("key"));
            }
        """.trimIndent())
        val result = LegacyChatFactories().apply(root)
        assertEquals(1, result.changeCount)
        assertTrue(result.skipped.isEmpty())
        assertTrue(file.readText().contains("alias.apply(Component.translatable"))
    }

    private fun source(body: String): Path =
        root.resolve("src/main/java").createDirectories().resolve("Example.java").also { file ->
            file.writeText("import net.minecraft.network.chat.Component;\n"+
                "import net.minecraft.network.chat.TranslatableComponent;\nclass Example {\n"+body+"\n}\n")
        }
}
