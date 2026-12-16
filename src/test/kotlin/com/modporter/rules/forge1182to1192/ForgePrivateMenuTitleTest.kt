package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgePrivateMenuTitleTest {
    @TempDir lateinit var project: Path

    private val rel = "src/main/java/orchard/Panel.java"
    private val original = """
        package orchard;
        import net.minecraft.network.chat.TranslatableComponent;
        import net.minecraft.world.SimpleMenuProvider;
        import net.minecraft.world.entity.player.Player;

        public class Panel {
            private static final TranslatableComponent TITLE = new TranslatableComponent("container.orchard.panel");

            public void open(Player player) {
                player.openMenu(new SimpleMenuProvider((id, inventory, observer) -> make(id), TITLE));
            }
            private net.minecraft.world.inventory.AbstractContainerMenu make(int id) { return null; }
        }
    """.trimIndent() + "\n"

    private fun put(path: String, before: String) = project.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, before)
    }

    private fun check(allow: Boolean, source: String = original, extra: Pair<String, String>? = null) {
        val f = put(rel, source)
        extra?.let { put(it.first, it.second) }
        val pass = LegacyChatFactories()
        val a = pass.analyze(project)
        assertEquals(source, Files.readString(f))
        assertEquals(a, pass.apply(project))
        if (allow) {
            assertTrue(a.skipped.isEmpty())
            assertEquals(listOf("Component", "Component.translatable"), a.changes.map { it.after })
            val expected = source.replace("import net.minecraft.network.chat.TranslatableComponent;",
                "import net.minecraft.network.chat.Component;")
                .replace("TranslatableComponent TITLE", "Component TITLE")
                .replace("new TranslatableComponent(", "Component.translatable(")
            assertEquals(expected, Files.readString(f))
        } else {
            assertTrue(a.changes.isEmpty())
            assertEquals(1, a.skipped.size)
            assertEquals(source, Files.readString(f))
        }
        extra?.let { assertEquals(it.second, Files.readString(project.resolve(it.first))) }
    }

    @Test fun exactPrivateSharedTitleRemainsOneFieldAndOneFactory() = check(true)
    @Test fun publicConcreteFieldRemainsAnExplicitAbiHold() = check(false, original.replace("private static final", "public static final"))
    @Test fun otherTitleConsumerKeepsWholeImportGroup() = check(false, original.replace(
        "private net.minecraft.world.inventory.AbstractContainerMenu make", "Object inspect() { return TITLE; }\n    private net.minecraft.world.inventory.AbstractContainerMenu make"))
    @Test fun localTitleShadowsTheFieldAndStaysWhole() = check(false, original.replace(
        "player.openMenu", "TranslatableComponent TITLE = new TranslatableComponent(\"other\");\n        player.openMenu"))
    @Test fun foreignProviderStaysWhole() = check(false, original.replace(
        "import net.minecraft.world.SimpleMenuProvider;", "import orchard.foreign.SimpleMenuProvider;"))
    @Test fun inheritedFactoryQualifierStaysWhole() = check(false, original.replace(
        "public class Panel", "public class Panel extends Base"),
        extra = "src/main/java/orchard/Base.java" to
            "package orchard; class Base { static final class Component {} }")
    @Test fun generatedStockProviderPeerStaysWhole() = check(false, extra =
        "src/generated/java/net/minecraft/world/SimpleMenuProvider.java" to
            "package net.minecraft.world; public class SimpleMenuProvider {}")
    @Test fun observedStyleOrArgsAreOutsideThisSlice() = check(false, original.replace(
        "\"container.orchard.panel\")", "\"container.orchard.panel\", 17)"))

    private val inherited = original.replace("public class Panel", "public class Panel extends Base")
    private val base = "src/main/java/orchard/Base.java"

    @Test fun ownedPlainParentKeepsOnePrivateTitle() =
        check(true, inherited, extra = base to "package orchard; public class Base { protected Object unrelated; }")

    @Test fun ownedMultiHopChainExcludesAnInheritedComponentValue() {
        put("src/main/java/orchard/root/Grand.java", "package orchard.root; public class Grand { protected int count; }")
        check(true, inherited, extra = base to "package orchard; import orchard.root.Grand; public class Base extends Grand {}")
    }

    @Test fun inheritedFactoryFieldCannotShadowTheNewFactoryQualifier() =
        check(false, inherited, extra = base to "package orchard; public class Base { protected static Object Component; }")

    @Test fun inheritedOldMemberTypeAlsoBlocksLegacyConstructorResolution() =
        check(false, inherited, extra = base to "package orchard; public class Base { public static class TranslatableComponent {} }")

    @Test fun unmanagedAncestorDoesNotBecomeAnAssumedRoot() =
        check(false, inherited, extra = base to "package orchard; import external.Third; public class Base extends Third {}")

    @Test fun generatedDuplicateAncestorStaysHeld() {
        put("src/generated/java/orchard/Base.java", "package orchard; public class Base {}")
        check(false, inherited, extra = base to "package orchard; public class Base {}")
    }

    @Test fun inheritedInterfaceCannotHideAFieldOrMemberType() {
        put("src/main/java/orchard/Side.java", "package orchard; public interface Side {}")
        check(false, inherited, extra = base to "package orchard; public class Base implements Side {}")
    }

}
