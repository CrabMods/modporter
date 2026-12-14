package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LegacyChatPatternScopeTest {
    private val path = Path.of("src/main/java/meadow/ui/Banner.java")

    private fun fixture(root: Path, body: String, member: String = ""): String {
        val template = """
            package meadow.ui;

            import net.minecraft.network.chat.Component;
            import net.minecraft.network.chat.TextComponent;

            public final class Banner {
                public record Caption(Component fallback) {
                    public Component literal(String ignored) {
                        return fallback;
                    }
                }

                public static Component notice(Object value, Component fallback) {
                    BODY
                }
            }
        """.trimIndent().replace("        BODY", body.trimIndent().prependIndent("        ")) + "\n"
        val source = if (member.isEmpty()) template else template.removeSuffix("}\n") +
            "\n" + member.trimIndent().prependIndent("    ") + "\n}\n"
        Files.createDirectories(root.resolve(path).parent)
        Files.writeString(root.resolve(path), source)
        return source
    }

    private fun checkAllowed(root: Path, body: String, member: String = "") {
        val source = fixture(root, body, member)
        val rule = LegacyChatFactories()
        val preview = rule.analyze(root)
        assertEquals(1, preview.changeCount)
        assertEquals(emptyList<String>(), preview.skipped)
        assertEquals(source, Files.readString(root.resolve(path)))
        assertEquals(preview, rule.apply(root))
        val expected = source.replace("import net.minecraft.network.chat.TextComponent;", "")
            .replace("new TextComponent(", "Component.literal(")
        assertEquals(expected, Files.readString(root.resolve(path)))
    }

    @Test fun directPatternHidesTheFactoryInTheThenBranch(@TempDir root: Path) {
        val source = fixture(root, """
            if (value instanceof Caption Component) {
                return new TextComponent("tea");
            }
            return fallback;
        """)
        val rule = LegacyChatFactories()
        val preview = rule.analyze(root)
        assertEquals(0, preview.changeCount)
        assertEquals(listOf("$path: Component name is locally shadowed"), preview.skipped)
        assertEquals(source, Files.readString(root.resolve(path)))
        assertEquals(preview, rule.apply(root))
        assertEquals(source, Files.readString(root.resolve(path)))
    }

    @Test fun anotherPatternNameDoesNotHideTheFactory(@TempDir root: Path) = checkAllowed(root, """
        if (value instanceof Caption formatter) {
            return new TextComponent("tea");
        }
        return fallback;
    """)

    @Test fun directPatternDoesNotCoverTheElseBranch(@TempDir root: Path) = checkAllowed(root, """
        if (value instanceof Caption Component) {
            return Component.fallback();
        } else {
            return new TextComponent("tea");
        }
    """)

    @Test fun separateConditionalDoesNotHideTheFactory(@TempDir root: Path) = checkAllowed(root, """
        if (value instanceof Caption Component) return Component.fallback();
        return new TextComponent("tea");
    """)

    @Test fun aDifferentMethodHasItsOwnPatternScope(@TempDir root: Path) = checkAllowed(root, """
        return new TextComponent("tea");
    """, """
        static Component previous(Object value, Component fallback) {
            if (value instanceof Caption Component) return Component.fallback();
            return fallback;
        }
    """)
}
