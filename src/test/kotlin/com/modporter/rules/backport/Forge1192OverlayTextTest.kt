package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192OverlayTextTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192OverlayText
    private val caption = """
        package hud;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.Font;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.api.distmarker.OnlyIn;
        import net.minecraftforge.client.gui.overlay.ForgeGui;
        import net.minecraftforge.client.gui.overlay.IGuiOverlay;

        @OnlyIn(Dist.CLIENT)
        public final class Caption implements IGuiOverlay {
            private static final int BASE = 17, TINT = 0xE020E090;
            @Override
            public void render(ForgeGui context, GuiGraphics paint, float elapsed, int width, int height) {
                if (!Installed.active()) return;
                Minecraft game = Minecraft.getInstance();
                Font pen = game.font;
                String label = "Sky " + height;
                paint.drawString(pen, label, BASE - 1, 14, TINT, true);
                paint.drawString(pen, label, BASE, 15, -1, false);
            }
        }
    """.trimIndent()

    private val hook = """
        package hud;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
        import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "foresttools", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
        public final class Installed {
            public static int checks;
            public static boolean enabled;
            public static boolean active() {
                checks++;
                return enabled;
            }
            @SubscribeEvent
            public static void onInstall(RegisterGuiOverlaysEvent registry) {
                registry.registerAbove(VanillaGuiOverlay.HOTBAR.id(), "reading", new Caption());
            }
        }
    """.trimIndent()

    private val entry = """
        package action;
        import net.minecraftforge.fml.common.Mod;
        @Mod("foresttools")
        public final class Entry {}
    """.trimIndent()

    private fun put(path: String, text: String) = dir.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    private fun project(
        source: String = caption, listener: String = hook, mod: String = entry,
    ) = listOf(
        put("src/main/java/hud/Caption.java", source),
        put("src/main/java/hud/Installed.java", listener),
        put("src/main/java/action/Entry.java", mod),
    )

    private fun reject(files: List<Path>, name: String) {
        val before = files.map { it.readText() }
        val dry = pass.analyze(dir)
        assertEquals(0, dry.changeCount, name)
        assertEquals("forge1192-hud-batched-string", dry.refusals.single().ruleId, name)
        assertEquals(dry, pass.apply(dir), name)
        assertEquals(before, files.map { it.readText() }, name)
    }

    @Test fun retainShadowFlagAndFlushAtEachDrawNotAtMethodExit() {
        val files = project(caption.replace("    ", "\t").replace("\n", "\r\n"))
        val before = files.map { it.readText() }
        val dry = pass.analyze(dir)
        assertEquals(1, dry.changeCount, dry.toString())
        assertEquals(before, files.map { it.readText() })
        assertEquals(dry, pass.apply(dir))
        val result = files.first().readText()
        assertEquals(before.drop(1), files.drop(1).map { it.readText() })
        assertTrue("import com.mojang.blaze3d.vertex.PoseStack;" in result && "PoseStack paint" in result)
        val draw = "ModPortHudText.draw(paint, game.renderBuffers().bufferSource(), pen, label, "
        assertEquals(3, result.split(draw).size)
        assertTrue(draw + "BASE - 1, 14, TINT, true);" in result)
        assertTrue(draw + "BASE, 15, -1, false);" in result)
        val ordered = listOf("if (value == null) return 0;", "face.drawInBatch", "face.isBidirectional()",
            "disableDepthTest();", "batch.endBatch();", "enableDepthTest();", "return width;")
        val indices = ordered.map { result.indexOf(it) }
        assertTrue(indices.first() > 0 && indices.zipWithNext().all { it.first < it.second })
        assertTrue("drawShadow" !in result && "GuiComponent.drawString" !in result)
        assertEquals(0, pass.apply(dir).changeCount)
    }

    @Test fun dispatchClosureAndOverloadArePartOfTheProof() {
        for ((from, to) in listOf(
            "    private static final int" to "    public void forward(){render(null,null,0F,0,0);}\n    private static final int",
            "    private static final int" to "    public Object expose(){return this;}\n    private static final int",
            "net.minecraft.client.gui.Font" to "foreign.Font",
            "net.minecraftforge.client.gui.overlay.IGuiOverlay" to "foreign.IGuiOverlay",
            "@OnlyIn(Dist.CLIENT)" to "@OnlyIn(Dist.DEDICATED_SERVER)",
            "public void render" to "public static void render",
            "Minecraft.getInstance()" to "Fakes.getInstance()",
            "game.font" to "other.font",
            "String label" to "Component label",
            "BASE - 1" to "nextX()",
            "-1, false" to "-1, model.shadow",
            "BASE - 1" to "BASE - 1F",
            "label, BASE," to "null, BASE,",
            "Font pen" to "var pen",
            "if (!Installed" to "var alias = paint;\n        if (!Installed",
            "if (!Installed" to "paint.drawManaged(() -> work());\n        if (!Installed",
            "paint.drawString(pen, label, BASE -" to "int end = paint.drawString(pen, label, BASE -",
            "BASE, 15, -1, false" to "BASE, 15, -1",
            "private static final int" to "private int com;\n    private static final int",
            "private static final int" to "private int ModPortHudText;\n    private static final int",
        )) {
            assertTrue(from in caption)
            reject(project(caption.replace(from, to)), to)
        }
    }

    @Test fun onlyAttachedClientRegistrationWithStockAnchor() {
        for ((from, to) in listOf(
            "HOTBAR" to "OTHER_STAGE",
            "\"reading\"" to "\"\"",
            "Bus.MOD" to "Bus.FORGE",
            "Dist.CLIENT" to "Dist.DEDICATED_SERVER",
            "foresttools" to "skytest",
            "@SubscribeEvent" to "",
            "registry.registerAbove" to "other.registerAbove",
            "registry.registerAbove" to "if(enabled)registry.registerAbove",
            "public static void onInstall" to "public void onInstall",
            "net.minecraftforge.client.event.RegisterGuiOverlaysEvent" to "x.RegisterGuiOverlaysEvent",
            "VanillaGuiOverlay.HOTBAR.id()" to "customAnchor()",
        )) {
            assertTrue(from in hook)
            reject(project(listener = hook.replace(from, to)), to)
        }
        reject(project(mod = entry.replace("foresttools", "unrelated")), "detached owner")
    }

    @Test fun constantModIdAndAnotherNativeLayer() {
        val mod = entry.replace("\"foresttools\"", "Entry.ID")
            .replace("{}", "{ public static final String ID = \"foresttools\"; }")
        val listen = hook.replace("\"foresttools\"", "Entry.ID")
            .replace("package hud;", "package hud; import action.Entry;")
            .replace("HOTBAR", "CHAT_PANEL")
        project(listener = listen, mod = mod)
        assertEquals(1, pass.apply(dir).changeCount)
    }

    @Test fun mainAndAuxiliaryOwnersAreCheckedBeforePublication() {
        val path = "src/aux/java/effects/Peer.java"
        for (peer in listOf(
            "package alt; import static net.minecraftforge.client.gui.overlay.GuiOverlayManager.*; " +
                "class Other { void draw(GuiGraphics g) { getOverlays().get(0).overlay().render(null,g,1F,9,9); } }",
            "package alternate; @Mixin(GuiGraphics.class) class Foreign {}",
            "package net.minecraft.client; class Minecraft {}",
            "package extra; class X { Object a = new Font() {}; }",
            "package hud; class String {}",
            "package net.minecraft.client.gui; class GuiGraphics {}",
            "package net.minecraft.client.gui; class Font {}",
            "package com.mojang.blaze3d.vertex; class PoseStack {}",
            "package hud; class Extra extends Caption {}",
            "package bus; class NewCaption { Object get(){return new hud.Caption();} }",
            "package accent; class Accent { Object get(){return hud.Caption::new;} }",
            "package other; class M { Object value(){return GuiOverlayManager.getOverlays();} }",
            "package extras; class M {void render(F f){f.drawManaged(() -> get());}}",
            "package extras; class Broken {",
        )) {
            val other = put(path, peer)
            reject(project() + listOf(other), peer)
        }
        put(path, "package effect; @Mixin(Chunk.class) class NoConflict {}")
        project()
        assertEquals(1, pass.apply(dir).changeCount)
    }
}
