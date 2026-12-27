package com.modporter.core.transforms.structural

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class InteractionAndClientBindingsTest {
    private val pass = StructuralRefactorPass()
    private val interaction = "net.neoforged.neoforge.event.entity.player.PlayerInteractEvent"

    @Test
    fun `debug reads reuse the local without repeating the factory or touching writes`() {
        val source = """
            import net.minecraft.client.Minecraft;
            class Hud {
                boolean draw() {
                    final var game = Minecraft.getInstance();
                    game.options.renderDebug = false;
                    (game.options.renderDebug) ^= true;
                    return !game.options.renderDebug;
                }
                boolean other(Other game) { return game.options.renderDebug; }
            }
        """.trimIndent()
        val result = pass.migrateLegacyClientBaseApiCompat(source)
        assertEquals(source.replace("!game.options.renderDebug", "!game.getDebugOverlay().showDebugScreen()"), result)
        assertEquals(result, pass.migrateLegacyClientBaseApiCompat(result))
    }

    @Test
    fun `a foreign factory a shadowed owner and a different overload give no proof`() {
        val source = """
            import net.minecraft.client.Minecraft;
            class Hud {
                boolean draw() {
                    var game = Minecraft.getInstance();
                    return game.options.renderDebug;
                }
            }
        """.trimIndent()
        for (input in listOf(
            source.replace("net.minecraft.client", "other"),
            source.replace("draw()", "draw(Factory Minecraft)"),
            source.replace("getInstance()", "getInstance(1)"),
            source.replace("class Hud", "class Hud<Minecraft>")
        )) assertEquals(input, pass.migrateLegacyClientBaseApiCompat(input))
    }

    @Test
    fun `isCancelable checks the base event and keeps the other handler and else intact`() {
        val source = """
            import $interaction;
            class Handler {
                void on(PlayerInteractEvent evt) {
                    if (evt.isCancelable()) evt.setCanceled(check()); else miss();
                }
                void unrelated(Other evt) {
                    if (evt.isCancelable()) evt.setCanceled(true);
                }
            }
        """.trimIndent()
        val result = PlayerInteractCancellation.migrate(source)
        assertTrue("java.util.Objects.requireNonNull(evt) instanceof net.neoforged.bus.api.ICancellableEvent" in result, result)
        assertTrue("modporterCancellable.setCanceled(check()); } else miss();" in result, result)
        assertTrue("if (evt.isCancelable()) evt.setCanceled(true);" in result, result)
        assertEquals(result, PlayerInteractCancellation.migrate(result))
    }

    @Test
    fun `cancellation rejects overlapping rewrites and preserves unrelated receivers`() {
        val source = """
            import $interaction;
            class Handler {
                void on(PlayerInteractEvent evt) {
                    evt.setCanceled(evt.isCancelable());
                }
            }
        """.trimIndent()
        assertFailsWith<IllegalArgumentException> { PlayerInteractCancellation.migrate(source) }
        for (input in listOf(
            source.replace(interaction, "demo.PlayerInteractEvent"),
            source.replace("class Handler", "class Handler<PlayerInteractEvent>"),
            source.replace("PlayerInteractEvent evt", "PlayerInteractEvent.RightClickItem evt")
        )) assertEquals(input, PlayerInteractCancellation.migrate(input))
    }

    private fun foodFile(root: Path, type: String): Path {
        val file = root.resolve("src/main/java/sample").createDirectories().resolve("Food.java")
        file.writeText("""
            package sample;
            import $interaction;
            class Food {
                boolean test($type evt) {
                    var held = evt.getItemStack();
                    return held.isEdible();
                }
                boolean other(Unrelated evt) {
                    var held = evt.getItemStack();
                    return held.isEdible();
                }
            }
        """.trimIndent())
        return file
    }

    @Test
    fun `food component applies only to the interaction stack with the same local name`(@TempDir root: Path) {
        val file = foodFile(root, "PlayerInteractEvent.RightClickItem")
        val original = file.readText()
        assertEquals(1, LegacyEffectComponentSurfaces.migrate(pass, root, true).size)
        assertEquals(original, file.readText())
        assertEquals(1, LegacyEffectComponentSurfaces.migrate(pass, root, false).size)
        val result = file.readText()
        assertTrue("return held.has(DataComponents.FOOD);" in result.substringBefore("boolean other"), result)
        assertEquals(original.substringAfter("boolean other"), result.substringAfter("boolean other"))
        assertTrue(LegacyEffectComponentSurfaces.migrate(pass, root, false).isEmpty())
    }

    @Test
    fun `unknown event and overloaded getter are insufficient food proof`(@TempDir root: Path) {
        val file = foodFile(root, "Other.RightClickItem")
        val original = file.readText()
        for (source in listOf(
            original,
            original.replace("Other.RightClickItem", "PlayerInteractEvent").replace("getItemStack()", "getItemStack(0)"),
            original.replace("Other.RightClickItem", "PlayerInteractEvent").replace("class Food", "class Food<PlayerInteractEvent>")
        )) {
            file.writeText(source)
            assertTrue(LegacyEffectComponentSurfaces.migrate(pass, root, false).isEmpty())
            assertEquals(source, file.readText())
        }
    }
}
