package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportPlayerOverlayTest {
    @TempDir lateinit var root: Path
    private val text = """
        package demo;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.network.chat.Component;
        public class Feedback {
            Component message() { return Component.literal("sendOverlayMessage"); }
            public void show(Player p) {
                // p.sendOverlayMessage(message());
                p.sendOverlayMessage /* before */ (message() /* after */);
            }
        }
    """.trimIndent()
    private fun put(content: String, name: String = "Feedback") = root.resolve("src/main/java/demo/$name.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it, content)
    }

    @Test fun preservesEvaluationTriviaDispatchAndClientPolicy() {
        for (input in listOf(text, text.replace("\n", "\r\n"), text
            .replace("net.minecraft.world.entity.player.Player", "net.minecraft.client.player.LocalPlayer")
            .replace("show(Player", "show(LocalPlayer"))) {
            val path = put(input)
            val plan = BackportIdentifierPass().analyze(root)
            assertTrue(plan.errors.isEmpty(), plan.errors.toString())
            assertEquals(input.replace("sendOverlayMessage /* before */", "displayClientMessage /* before */")
                .replace("/* after */)", "/* after */, true)"), plan.changes.single().after)
            assertTrue(plan.notes.single().text.contains("hideMatchedNames"))
            assertEquals(input, Files.readString(path))
            val result = BackportIdentifierPass().apply(root)
            assertEquals(plan.changes.single().after, Files.readString(path))
            assertEquals(plan.notes, result.notes)
            val again = BackportIdentifierPass().analyze(root)
            assertTrue(again.errors.isEmpty() && again.changes.isEmpty() && again.notes.isEmpty())
        }
    }

    @Test fun contextLocalNestedScopeAndTwoMessages() {
        val input = """
            package demo;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.context.UseOnContext;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.network.chat.Component;
            abstract class Feedback extends BlockItem {
                void f(UseOnContext context, Component x) {
                    if (x != null) {
                        Player actor = context.getPlayer();
                        if (actor != null) {
                            actor.sendOverlayMessage(x);
                            actor.sendOverlayMessage(
                                Component.translatable("status")
                            );
                        }
                    }
                }
            }
        """.trimIndent()
        put(input)
        val result = BackportIdentifierPass().analyze(root)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertEquals(2, Regex("displayClientMessage").findAll(result.changes.single().after).count())
        assertEquals(2, Regex(", true\\)").findAll(result.changes.single().after).count())
        put(input.replace("context.getPlayer()", "choose()"))
        assertTrue(BackportIdentifierPass().analyze(root).errors.isNotEmpty())
    }

    @Test fun projectHierarchyAndIndependentIdentifierEditsCompose() {
        put("package demo; interface Helper { void tick(); }", "Helper")
        val src = text.replace("class Feedback", "abstract class Feedback implements Helper")
            .replace("Component message()", "net.minecraft.resources.Identifier key;\n    Component message()")
        put(src)
        val result = BackportIdentifierPass().analyze(root)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(result.changes.single().after.contains("net.minecraft.resources.ResourceLocation key;"))
        assertTrue(result.changes.single().after.contains("displayClientMessage"))
        put("package demo; interface Helper { class Player {} }", "Helper")
        assertTrue(BackportIdentifierPass().analyze(root).errors.isNotEmpty())
    }

    @Test fun unknownBindingsKeepSourceIntact() {
        for (s in listOf(
            text.replace("Player p", "Other p"),
            text.replace("Player p", "Player... p"),
            text.replace("entity.player.Player;", "entity.player.*;"),
            text.replace("class Feedback", "class Feedback extends Unknown"),
            text.replace("class Feedback", "class Feedback<Player>"),
            text.replace("p.sendOverlayMessage /*", "factory().sendOverlayMessage /*"),
            text.replace("p.sendOverlayMessage /*", "Runnable x = () -> p.sendOverlayMessage /*"),
            text.replace("message() /* after */", "message(), true"),
            text.replace("p.sendOverlayMessage /* before */ (message() /* after */);",
                "java.util.function.Consumer<Component> f = p::sendOverlayMessage;")
        )) {
            val file = put(s)
            val result = BackportIdentifierPass().apply(root)
            assertTrue(result.errors.isNotEmpty(), s)
            assertEquals(s, Files.readString(file))
        }
    }

    @Test fun annotatedInjectionAndCrossPackageShadowAreNotAnOverlayProof() {
        put(text)
        put("package hooks; @Mixin(Player.class) class Hook { @Inject(method = \"sendOverlayMessage\") void trap() {} }", "Hook")
        assertTrue(BackportIdentifierPass().analyze(root).errors.any { "injector" in it })
        put("package demo; class Player {}", "Hook")
        assertTrue(BackportIdentifierPass().analyze(root).errors.any { "shadow" in it })
    }

    @Test fun noUnrelatedApiAndNoOverrideRebinding() {
        put(text.replace("net.minecraft.world.entity.player.Player", "some.framework.Player"))
        val other = BackportIdentifierPass().analyze(root)
        assertTrue(other.changes.isEmpty() && other.errors.isEmpty())
        put(text)
        for (name in listOf("displayClientMessage", "sendOverlayMessage")) {
            put("package demo; class Override { void $name(String m) {} }", "Override")
            val result = BackportIdentifierPass().analyze(root)
            assertTrue(result.errors.any { "project-defined" in it })
            assertTrue(result.changes.isEmpty())
        }
    }
}
