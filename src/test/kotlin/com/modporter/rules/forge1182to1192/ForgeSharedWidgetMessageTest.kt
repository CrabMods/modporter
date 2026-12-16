package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeSharedWidgetMessageTest {
    @TempDir lateinit var project: Path
    private val names = """
        package menu;
        import net.minecraft.client.gui.components.AbstractWidget;
        import net.minecraft.client.gui.components.Button;
        import net.minecraft.client.gui.components.EditBox;
        import net.minecraft.client.gui.Font;
        import net.minecraft.network.chat.TextComponent;

        public final class Labels {
            public abstract static class Narrow extends AbstractWidget {
                protected Narrow() { super(0, 0, 1, 1, TextComponent.EMPTY); }
            }
            public static final class Action extends Button {
                public Action(OnPress click) { super(0, 0, 1, 1, TextComponent.EMPTY, click); }
            }
            public static final class Entry extends EditBox {
                public Entry(Font font) { super(font, 0, 0, 1, 1, (TextComponent.EMPTY)); }
            }
        }
    """.trimIndent() + "\n"

    private fun write(path: String, value: String): Path {
        val dest = project.resolve(path)
        Files.createDirectories(dest.parent)
        return Files.writeString(dest, value)
    }

    private fun check(
        accepted: Boolean,
        text: String = names,
        extra: Pair<String, String>? = null,
        pass: LegacyChatFactories = LegacyChatFactories(),
        hold: Boolean = !accepted,
    ) {
        val leaf = write("src/main/java/menu/Labels.java", text)
        val peer = extra?.let { write(it.first, it.second) }
        val first = pass.analyze(project)
        assertEquals(text, Files.readString(leaf))
        assertEquals(first, pass.apply(project))
        assertEquals(0, first.errorCount)
        if (accepted) {
            assertEquals(List(3) { "forge-chat-widget-empty-message" }, first.changes.map { it.ruleId })
            assertTrue(first.skipped.isEmpty())
            assertEquals(text.replace("TextComponent", "CommonComponents"), Files.readString(leaf))
            val second = pass.analyze(project)
            assertTrue(second.changes.isEmpty() && second.skipped.isEmpty())
        } else {
            assertTrue(first.changes.isEmpty())
            if (hold) assertEquals(1, first.skipped.size) else assertTrue(first.skipped.isEmpty())
            assertEquals(text, Files.readString(leaf))
        }
        if (peer != null) assertEquals(requireNotNull(extra).second, Files.readString(peer))
    }

    @Test fun allThreeStockMessageSlotsRetainACommonSingleton() = check(true)

    @Test fun mixedConcreteUseHoldsWholeUnit() = check(false,
        names.replace("class Labels {", "class Labels {\n    static Object keep = new TextComponent(\"needed\");"))

    @Test fun indirectMessageSlotHoldsWholeUnit() = check(false,
        names.replace("1, 1, TextComponent.EMPTY);", "1, 1, preserve(TextComponent.EMPTY));"))

    @Test fun customSuperOwnerHoldsWholeUnit() = check(false,
        names.replace("import net.minecraft.client.gui.components.AbstractWidget;", "import custom.AbstractWidget;"))

    @Test fun destinationIdentifierShadowHoldsWholeUnit() = check(false,
        names.replace("public Entry(Font font)", "public Entry(Font font, Object CommonComponents)"))

    @Test fun packageLocalDestinationOwnerHoldsWholeUnit() = check(false,
        extra = "src/generated/java/menu/CommonComponents.java" to "package menu; public class CommonComponents {}")

    @Test fun generatedStockOwnerHoldsWholeUnit() = check(false,
        extra = "src/generated/java/net/minecraft/client/gui/components/Button.java" to
            "package net.minecraft.client.gui.components; public class Button {}")

    @Test fun inheritedSourceQualifierFromOtherUnitHoldsWholeUnit() = check(false,
        names.replace("class Action extends Button {", "class Action extends Button implements OldLabel {"),
        extra = "src/main/java/menu/OldLabel.java" to
            "package menu; interface OldLabel { Holder TextComponent = new Holder(); class Holder { " +
            "public final net.minecraft.network.chat.Component EMPTY = null; } }")

    @Test fun inheritedDestinationTypeFromOtherUnitHoldsWholeUnit() = check(false,
        names.replace("class Action extends Button {", "class Action extends Button implements NewLabel {"),
        extra = "src/main/java/menu/NewLabel.java" to
            "package menu; interface NewLabel { class CommonComponents { " +
            "public static final net.minecraft.network.chat.Component EMPTY = null; } }")

    @Test fun olderCommonTranslatableOnlyRouteIsUnchanged() =
        check(false, pass = LegacyChatFactories(setOf("TranslatableComponent")), hold = false)
}
