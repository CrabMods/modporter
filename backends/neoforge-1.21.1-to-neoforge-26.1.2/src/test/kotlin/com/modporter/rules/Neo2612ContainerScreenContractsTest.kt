package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ContainerScreenContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private val screen = """
        package example;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
        import net.minecraft.network.chat.Component;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.player.Inventory;
        public class PotScreen extends AbstractContainerScreen<PotMenu> {
            private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath("example", "textures/gui/pot.png");
            static final int HEIGHT = 200;
            public PotScreen(PotMenu menu, Inventory inventory, Component title) {
                super(menu, inventory, title);
                this.leftPos = 0;
                this.imageWidth = 176;
                this.imageHeight = HEIGHT;
            }
            @Override
            public void render(GuiGraphics graphics, final int mouseX, final int mouseY, float partial) {
                this.renderBackground(graphics, mouseX, mouseY, partial);
                super.render(graphics, mouseX, mouseY, partial);
                this.renderTooltip(graphics, mouseX, mouseY);
            }
            @Override
            protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
                super.renderLabels(graphics, mouseX, mouseY);
                graphics.drawString(this.font, this.playerInventoryTitle, 8, this.imageHeight - 94, 4210752, false);
                graphics.drawString(this.font, this.playerInventoryTitle, 8, 2, this.menu.color(), false);
            }
            @Override
            protected void renderBg(GuiGraphics graphics, float partial, int mouseX, int mouseY) {
                com.mojang.blaze3d.systems.RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                graphics.blit(TEXTURE, this.leftPos, this.topPos, 0, 0, this.imageWidth, this.imageHeight);
                graphics.blit(TEXTURE, this.leftPos + 4, this.topPos + 4, 0, 1.0F, 2.0F, 16, 16, 64, 64);
                graphics.blit(TEXTURE, this.leftPos, this.topPos, 10, 12, 1.0F, 2.0F, 5, 6, 64, 64);
                tile(graphics, null, 0.0F);
                graphics.blit(TEXTURE, this.leftPos, this.topPos, this.menu.color(), 12, 1.0F, 2.0F, 5, 6, 64, 64);
            }
            static void tile(GuiGraphics graphics, net.minecraft.client.renderer.texture.TextureAtlasSprite sprite, float z) {
                int depth = (int) z;
                graphics.blit(1, 2, depth, 16, 16, sprite);
            }
        }
    """

    private fun fixture(name: String, source: String = screen): Pair<Path, Path> {
        val root = temp.resolve(name).createDirectories(); val api = temp.resolve("api")
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/PotScreen.java", source)
        put(root, "src/main/java/example/PotMenu.java", """
            package example;
            public class PotMenu extends net.minecraft.world.inventory.AbstractContainerMenu { public int color() { return 0x404040; } }
        """)
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources;
                public class ResourceLocation { public static ResourceLocation fromNamespaceAndPath(String a, String b) { return new ResourceLocation(); } }
            """,
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public class Component {}",
            "net/minecraft/world/entity/player/Inventory.java" to "package net.minecraft.world.entity.player; public class Inventory {}",
            "net/minecraft/world/inventory/AbstractContainerMenu.java" to "package net.minecraft.world.inventory; public abstract class AbstractContainerMenu {}",
            "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font {}",
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void setShaderColor(float r, float g, float b, float a) {} }",
            "net/minecraft/client/renderer/texture/TextureAtlasSprite.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlasSprite {}",
            "net/minecraft/client/gui/GuiGraphics.java" to """
                package net.minecraft.client.gui;
                import net.minecraft.resources.ResourceLocation;
                public class GuiGraphics {
                    public int drawString(Font font, net.minecraft.network.chat.Component text, int x, int y, int color, boolean shadow) { return 0; }
                    public void blit(ResourceLocation texture, int x, int y, int u, int v, int width, int height) {}
                    public void blit(ResourceLocation texture, int x, int y, int z, float u, float v, int width, int height, int textureWidth, int textureHeight) {}
                    public void blit(ResourceLocation texture, int x, int y, int width, int height, float u, float v, int uWidth, int vHeight, int textureWidth, int textureHeight) {}
                    public void blit(int x, int y, int z, int width, int height, net.minecraft.client.renderer.texture.TextureAtlasSprite sprite) {}
                }
            """,
            "net/minecraft/client/gui/components/Renderable.java" to "package net.minecraft.client.gui.components; public interface Renderable { void render(net.minecraft.client.gui.GuiGraphics g, int x, int y, float p); }",
            "net/minecraft/client/gui/screens/Screen.java" to """
                package net.minecraft.client.gui.screens;
                public class Screen implements net.minecraft.client.gui.components.Renderable {
                    protected net.minecraft.client.gui.Font font;
                    public void render(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY, float partial) {}
                    public void renderBackground(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY, float partial) {}
                }
            """,
            "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen.java" to """
                package net.minecraft.client.gui.screens.inventory;
                import net.minecraft.client.gui.GuiGraphics;
                public abstract class AbstractContainerScreen<T extends net.minecraft.world.inventory.AbstractContainerMenu> extends net.minecraft.client.gui.screens.Screen {
                    protected int imageWidth = 176;
                    protected int imageHeight = 166;
                    protected int leftPos, topPos, inventoryLabelY;
                    protected final T menu = null;
                    protected final net.minecraft.network.chat.Component playerInventoryTitle = null;
                    public AbstractContainerScreen(T menu, net.minecraft.world.entity.player.Inventory inventory, net.minecraft.network.chat.Component title) {}
                    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partial) {}
                    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partial) {}
                    protected void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY) {}
                    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {}
                    protected abstract void renderBg(GuiGraphics graphics, float partial, int mouseX, int mouseY);
                    protected void renderSlot(GuiGraphics graphics, Object slot) {}
                }
            """
        ).forEach { (path, code) -> put(api, path, code) }
        return root to api
    }

    private fun run(root: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }
    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText() } }

    @Test fun `container screens keep the legacy background label tooltip and image size contract`() {
        val (root, api) = fixture("accepted")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/PotScreen.java").readText()
        assertTrue(output.contains("extends com.modporter.generated.example.v2612.client.gui.LegacyContainerScreen<PotMenu>"), output)
        assertTrue(output.contains("super(menu, inventory, title, 176, HEIGHT);"), output)
        assertFalse(output.contains("this.imageWidth = 176;"), output)
        assertFalse(output.contains("this.imageHeight = HEIGHT;"), output)
        assertTrue(output.contains("this.leftPos = 0;"), output)
        assertTrue(output.contains("public void extractRenderState(GuiGraphicsExtractor graphics"), output)
        assertTrue(output.contains("this.extractBackground(graphics, mouseX, mouseY, partial);"), output)
        assertTrue(output.contains("super.extractRenderState(graphics, mouseX, mouseY, partial);"), output)
        assertTrue(output.contains("this.renderTooltip(graphics, mouseX, mouseY);"), output)
        assertTrue(output.contains("protected void renderLabels(GuiGraphicsExtractor graphics"), output)
        assertTrue(output.contains("super.renderLabels(graphics, mouseX, mouseY);"), output)
        assertTrue(output.contains("protected void renderBg(GuiGraphicsExtractor graphics"), output)
        assertFalse(output.contains("setShaderColor"), output)
        assertTrue(output.contains("graphics.text(this.font, this.playerInventoryTitle, 8, this.imageHeight - 94, 0xFF404040, false);"), output)
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.gui.LegacyGuiText.textColor(this.menu.color())"), output)
        assertTrue(output.contains("graphics.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, TEXTURE, this.leftPos, this.topPos, 0, 0, this.imageWidth, this.imageHeight, 256, 256);"), output)
        assertTrue(output.contains("graphics.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, TEXTURE, this.leftPos + 4, this.topPos + 4, 1.0F, 2.0F, 16, 16, 64, 64);"), output)
        assertTrue(output.contains("graphics.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, TEXTURE, this.leftPos, this.topPos, 1.0F, 2.0F, 10, 12, 5, 6, 64, 64);"), output)
        assertTrue(output.contains("graphics.blitSprite(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, sprite, 1, 2, 16, 16);"), output)
        // A reordered argument with effects keeps its source evaluation order through the helper.
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.gui.LegacyGuiCalls.blitRegion(graphics, TEXTURE, this.leftPos, this.topPos, this.menu.color(), 12, 1.0F, 2.0F, 5, 6, 64, 64);"), output)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/gui/LegacyGuiCalls.java").exists())
        val base = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/gui/LegacyContainerScreen.java").readText()
        assertTrue(base.contains("this.renderBg(graphics, partialTick, mouseX, mouseY);"), base)
        assertTrue(base.contains("this.inventoryLabelY = 166 - 94;"), base)
        // A constructor-time size needs no mutable fields: the 26.1.2 final size is the 1.21.1 size.
        assertFalse(base.contains("protected int imageWidth"), base)
        assertFalse(base.contains("@MUTABLE_IMAGE_SIZE@"), base)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/gui/LegacyGuiText.java").readText().contains("0xFC000000"))
    }

    @Test fun `image sizes written after construction keep their writes against the generated mutable size`() {
        val variants = listOf(
            screen.replace("this.imageHeight = HEIGHT;", "this.imageHeight = this.menu.color();"),
            screen.replace("this.leftPos = 0;", "this.leftPos = this.imageHeight;"),
            screen.replace("protected void renderBg(", "void resize() { this.imageWidth = 200; imageHeight++; super.imageHeight = imageWidth / 2; }\n    @Override protected void renderBg("))
        for ((index, text) in variants.withIndex()) {
            val (root, api) = fixture("mutable-$index", text)
            val result = run(root, api)
            assertTrue(result.errors.isEmpty(), "$index: " + result.errors.joinToString())
            val output = root.resolve("src/main/java/example/PotScreen.java").readText()
            assertTrue(output.contains("extends com.modporter.generated.example.v2612.client.gui.LegacyContainerScreen<PotMenu>"), output)
            // The whole class keeps the 1.21.1 write order; no write moves into the 26.1.2 constructor size.
            assertTrue(output.contains("super(menu, inventory, title);"), output)
            assertTrue(output.contains("this.imageWidth = 176;"), output)
            if (index == 2) assertTrue(output.contains("void resize() { this.imageWidth = 200; imageHeight++; super.imageHeight = imageWidth / 2; }"), output)
            val base = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/gui/LegacyContainerScreen.java").readText()
            assertTrue(base.contains("protected int imageWidth = super.imageWidth;"), base)
            assertTrue(base.contains("protected int imageHeight = super.imageHeight;"), base)
            assertTrue(base.contains("this.leftPos = (this.width - this.imageWidth) / 2;"), base)
            assertTrue(base.contains("int seed = slot.x + slot.y * this.imageWidth;"), base)
            assertTrue(base.contains("return mx < xo || my < yo || mx >= xo + this.imageWidth || my >= yo + this.imageHeight;"), base)
            assertTrue(base.contains("public int getImageWidth() {\n        return this.imageWidth;"), base)
            assertFalse(base.contains("@MUTABLE_IMAGE_SIZE@"), base)
        }
    }

    @Test fun `mutable image sizes slot hooks and unbound blit arguments refuse atomically`() {
        val variants = listOf(
            screen.replace("protected void renderBg(", "class Inner { void resize() { imageWidth = 200; } }\n    @Override protected void renderBg("),
            screen.replace("protected void renderBg(", "void resize(PotScreen other) { other.imageWidth = 200; }\n    @Override protected void renderBg("),
            screen.replace("protected void renderBg(", "Runnable resize = new Runnable() { public void run() { imageWidth = 200; } };\n    @Override protected void renderBg("),
            screen.replace("protected void renderBg(", "@Override protected void renderSlot(GuiGraphics graphics, Object slot) {}\n    @Override protected void renderBg("),
            screen.replace("this.leftPos + 4, this.topPos + 4, 0, 1.0F", "this.leftPos + 4, this.topPos + 4, 100, 1.0F"),
            screen.replace("tile(graphics, null, 0.0F);", "tile(graphics, null, 0.0F); tile(graphics, null, 2.0F);"))
        for ((index, text) in variants.withIndex()) {
            val (root, api) = fixture("refused-$index", text)
            val before = snapshot(root)
            val result = run(root, api)
            assertTrue(result.errors.isNotEmpty(), "unsupported container screen transport accepted: $index")
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun `non-container screens drop redundant top-level renderBackground calls in extractRenderState`() {
        val (root, api) = fixture("non-container-drop-bg", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.Screen;
            public class DialogScreen extends Screen {
                public void render(GuiGraphics g, int mx, int my, float pt) {
                    renderBackground(g, mx, my, pt);
                    this.renderBackground(g, mx, my, pt);
                    super.renderBackground(g, mx, my, pt);
                    super.render(g, mx, my, pt);
                }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/PotScreen.java").readText()
        assertTrue(output.contains("public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float pt)"), output)
        assertFalse(output.contains("extractBackground("), output)
        assertTrue(output.contains("super.extractRenderState(g, mx, my, pt);"), output)
    }

    @Test fun `non-container screens keep non-redundant or overridden renderBackground calls`() {
        val (root, api) = fixture("non-container-keep-bg", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.Screen;
            public class CustomBgScreen extends Screen {
                Screen other;
                boolean cond;
                @Override
                public void renderBackground(GuiGraphics g, int mx, int my, float pt) {}
                @Override
                public void render(GuiGraphics g, int mx, int my, float pt) {
                    this.renderBackground(g, mx + 1, my, pt);
                    other.renderBackground(g, mx, my, pt);
                    if (cond) {
                        this.renderBackground(g, mx, my, pt);
                    }
                    super.renderBackground(g, mx, my, pt);
                    super.render(g, mx, my, pt);
                }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/PotScreen.java").readText()
        assertTrue(output.contains("this.extractBackground(g, mx + 1, my, pt);"), output)
        assertTrue(output.contains("other.extractBackground(g, mx, my, pt);"), output)
        assertTrue(output.contains("if (cond) {"), output)
        assertTrue(output.contains("this.extractBackground(g, mx, my, pt);"), output)
        assertTrue(output.contains("super.extractBackground(g, mx, my, pt);"), output)
        assertTrue(output.contains("super.extractRenderState(g, mx, my, pt);"), output)
    }
}
