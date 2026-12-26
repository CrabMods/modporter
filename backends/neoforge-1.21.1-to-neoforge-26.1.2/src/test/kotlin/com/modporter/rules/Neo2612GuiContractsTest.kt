package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyScreenInput
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

/** HUD layers, the GUI pose with item decorators, and screen/widget members whose 26.1.2 shape changed (Neo2612GuiContracts). */
class Neo2612GuiContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private val api = mapOf(
        "net/minecraft/client/DeltaTracker.java" to "package net.minecraft.client; public interface DeltaTracker { float getGameTimeDeltaPartialTick(boolean b); }",
        "net/minecraft/client/Options.java" to "package net.minecraft.client; public class Options {}",
        "net/minecraft/client/Minecraft.java" to """
            package net.minecraft.client;
            public class Minecraft {
                public Options options; public Object level;
                public static Minecraft getInstance() { return null; }
                public void setScreen(net.minecraft.client.gui.screens.Screen screen) {}
                public boolean hasSingleplayerServer() { return false; }
            }
        """,
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation fromNamespaceAndPath(String a, String b) { return null; } }",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
        "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font {}",
        "com/mojang/blaze3d/vertex/PoseStack.java" to """
            package com.mojang.blaze3d.vertex;
            public class PoseStack {
                public void pushPose() {} public void popPose() {}
                public void translate(float x, float y, float z) {} public void translate(double x, double y, double z) {}
                public void scale(float x, float y, float z) {} public void mulPose(Object rotation) {}
                public Pose last() { return new Pose(); }
                public static class Pose { public Object pose() { return null; } }
            }
        """,
        "com/mojang/math/Axis.java" to """
            package com.mojang.math;
            @FunctionalInterface
            public interface Axis {
                Axis XP = angle -> null; Axis ZN = angle -> null; Axis ZP = angle -> null;
                Object rotation(float angle);
                default Object rotationDegrees(float angle) { return this.rotation(angle * (float) (Math.PI / 180.0)); }
            }
        """,
        "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void enableDepthTest() {} public static void disableDepthTest() {} public static Object getModelViewMatrix() { return null; } }",
        "net/minecraft/client/gui/GuiGraphics.java" to """
            package net.minecraft.client.gui;
            public class GuiGraphics {
                public com.mojang.blaze3d.vertex.PoseStack pose() { return null; }
                public void renderOutline(int x, int y, int width, int height, int color) {}
                public void fill(int a, int b, int c, int d, int color) {}
                public void fill(int a, int b, int c, int d, int z, int color) {}
                public int guiWidth() { return 0; }
                public void renderItem(net.minecraft.world.item.ItemStack stack, int x, int y) {}
                public void renderItem(net.minecraft.world.item.ItemStack stack, int x, int y, int seed, int guiOffset) {}
                public void renderFakeItem(net.minecraft.world.item.ItemStack stack, int x, int y) {}
                public int drawCenteredString(Font font, String text, int x, int y, int color) { return 0; }
            }
        """,
        "net/minecraft/client/gui/LayeredDraw.java" to """
            package net.minecraft.client.gui;
            public class LayeredDraw {
                public static final float Z_SEPARATION = 200.0F;
                public interface Layer { void render(GuiGraphics graphics, net.minecraft.client.DeltaTracker delta); }
            }
        """,
        "net/neoforged/neoforge/client/event/RegisterGuiLayersEvent.java" to """
            package net.neoforged.neoforge.client.event;
            import net.minecraft.resources.ResourceLocation;
            public class RegisterGuiLayersEvent { public void registerAbove(ResourceLocation other, ResourceLocation id, net.minecraft.client.gui.LayeredDraw.Layer layer) {} }
        """,
        "net/neoforged/neoforge/client/event/RenderGuiLayerEvent.java" to """
            package net.neoforged.neoforge.client.event;
            public class RenderGuiLayerEvent { public net.minecraft.client.gui.GuiGraphics getGuiGraphics() { return null; } }
        """,
        "net/neoforged/neoforge/client/IItemDecorator.java" to """
            package net.neoforged.neoforge.client;
            public interface IItemDecorator { boolean render(net.minecraft.client.gui.GuiGraphics g, net.minecraft.client.gui.Font f, net.minecraft.world.item.ItemStack s, int x, int y); }
        """,
        "net/neoforged/neoforge/client/event/RegisterItemDecorationsEvent.java" to """
            package net.neoforged.neoforge.client.event;
            public class RegisterItemDecorationsEvent { public void register(Object item, net.neoforged.neoforge.client.IItemDecorator decorator) {} }
        """,
        "net/minecraft/client/gui/components/Tooltip.java" to "package net.minecraft.client.gui.components; public class Tooltip {}",
        "net/minecraft/client/gui/components/AbstractWidget.java" to "package net.minecraft.client.gui.components; public abstract class AbstractWidget { public Tooltip getTooltip() { return null; } }",
        "net/minecraft/client/gui/components/Button.java" to "package net.minecraft.client.gui.components; public class Button extends AbstractWidget {}",
        "net/minecraft/client/gui/screens/Screen.java" to """
            package net.minecraft.client.gui.screens;
            public class Screen { public void resize(net.minecraft.client.Minecraft minecraft, int width, int height) {} }
        """,
        "net/minecraft/client/gui/screens/ChatScreen.java" to "package net.minecraft.client.gui.screens; public class ChatScreen extends Screen { public ChatScreen(String initial) {} }",
        "net/minecraft/client/gui/screens/options/OptionsScreen.java" to """
            package net.minecraft.client.gui.screens.options;
            public class OptionsScreen extends net.minecraft.client.gui.screens.Screen {
                public OptionsScreen(net.minecraft.client.gui.screens.Screen last, net.minecraft.client.Options options) {}
            }
        """)

    private fun pass(source: Path, supplementalApi: Map<String, String> = emptyMap()): com.modporter.core.pipeline.PassResult {
        val stubs = temp.resolve("api")
        if (!stubs.exists()) (api + supplementalApi).forEach { (path, code) -> put(stubs, path, code) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun project(name: String, files: Map<String, String>): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        files.forEach { (file, code) -> put(root, "src/main/java/example/$file", code) }
    }

    @Test fun `a custom sign preview replaces the annotated model field and retains the face and material`() {
        val files = mapOf("Preview.java" to """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.inventory.SignEditScreen;
            import net.minecraft.client.renderer.blockentity.SignRenderer;
            import net.minecraft.client.resources.model.Material;
            import net.minecraft.world.level.block.state.BlockState;
            class Preview extends SignEditScreen {
                @Deprecated
                protected SignRenderer.SignModel board;
                private boolean front;
                Material custom() { return null; }
                @Override protected void init() {
                    super.init();
                    this.board = SignRenderer.createSignModel(this.minecraft.getEntityModels(), this.woodType);
                }
                @Override protected void renderSignBackground(GuiGraphics g, BlockState state) {
                    if (this.board != null) {
                        boolean ground = state.getBlock() instanceof StandingSignBlock;
                        g.pose().translate(0.0F, 31.0F, 0.0F);
                        if (!front) { g.pose().mulPose(Axis.YP.rotationDegrees(180)); }
                        g.pose().scale(MAGIC_SCALE_NUMBER, MAGIC_SCALE_NUMBER, -MAGIC_SCALE_NUMBER);
                        Material sprite = custom();
                        VertexConsumer out = sprite.buffer(g.bufferSource(), this.board::renderType);
                        this.board.stick.visible = ground;
                        this.board.root.render(g.pose(), out, 15728880, OverlayTexture.NO_OVERLAY);
                    }
                }
            }
        """)
        val root = project("preview", files)
        val stubs = temp.resolve("sign-api")
        put(stubs, "net/minecraft/client/gui/screens/inventory/SignEditScreen.java", "package net.minecraft.client.gui.screens.inventory; public class SignEditScreen {}")
        put(stubs, "net/minecraft/client/renderer/blockentity/SignRenderer.java", "package net.minecraft.client.renderer.blockentity; public class SignRenderer { public static class SignModel {} }")
        put(stubs, "net/minecraft/client/resources/model/Material.java", "package net.minecraft.client.resources.model; public class Material {}")
        put(stubs, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")
        put(stubs, "net/minecraft/client/gui/GuiGraphics.java", "package net.minecraft.client.gui; public class GuiGraphics {}")
        val solver = CombinedTypeSolver(JavaParserTypeSolver(stubs), ReflectionTypeSolver())
        val config = ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver))
        val parser = com.github.javaparser.JavaParser(config)
        val unit = parser.parse(root.resolve("src/main/java/example/Preview.java")).result.orElseThrow()
        com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(unit)
        val signs = com.modporter.rules.neoforge1211to2612.Neo2612SignEditors(root)
        signs.plan(unit) { _, reviewed -> assertEquals(1, reviewed.size); emptyList() }!!.forEach { it() }
        val output = com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.print(unit)
        assertTrue(parser.parse(output).isSuccessful, output)
        assertContains(output, "@Deprecated")
        assertContains(output, "protected net.minecraft.client.model.Model.Simple board;")
        assertContains(output, "extractSignBackground(GuiGraphics g)")
        assertContains(output, "LegacySignPreview.submit(g, this.board, sprite.atlasLocation(), sprite.texture(), front, ground, MAGIC_SCALE_NUMBER)")
        assertContains(signs.generated().values.single(), "scene.sprite().buffer")
        val bad = parser.parse(files.getValue("Preview.java").replace("rotationDegrees(180)", "rotationDegrees(120)")).result.orElseThrow()
        assertFailsWith<IllegalArgumentException> { signs.plan(bad) { _, _ -> emptyList() } }
    }

    @Test fun `centered sign editor offsets become vertical hooks and custom depth still refuses`() {
        val stubs = mapOf(
            "net/minecraft/client/gui/screens/inventory/AbstractSignEditScreen.java" to """
                package net.minecraft.client.gui.screens.inventory;
                import net.minecraft.client.gui.GuiGraphics;
                import net.minecraft.world.level.block.state.BlockState;
                public abstract class AbstractSignEditScreen {
                    protected int width;
                    protected abstract void renderSignBackground(GuiGraphics graphics, BlockState state);
                    protected void offsetSign(GuiGraphics graphics, BlockState state) {}
                }
            """,
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}"
        )
        val example = """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
            import net.minecraft.world.level.block.state.BlockState;
            public class SignEditor extends AbstractSignEditScreen {
                @Override protected void offsetSign(GuiGraphics graphics, BlockState block) {
                    graphics.pose().translate((float)this.width / 2.0F, 101.0F, 50.0F);
                }
                @Override protected void renderSignBackground(GuiGraphics graphics, BlockState block) {
                    graphics.pose().translate(0.0F, -9.0F, 0.0F);
                    graphics.pose().scale(3.0F, 3.0F, 1.0F);
                }
            }
        """.trimIndent()
        val root = project("sign", mapOf("SignEditor.java" to example))
        val file = root.resolve("src/main/java/example/SignEditor.java")
        val wrong = example.replace("50.0F", "48.0F")
        file.writeText(wrong)
        val failed = pass(root, stubs)
        assertTrue(failed.errors.any { "centered vanilla sign transform" in it }, failed.errors.joinToString())
        assertEquals(wrong, file.readText())
        file.writeText(example)
        val result = pass(root, stubs)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "float getSignYOffset()")
        assertContains(output, "return 101.0F;")
        assertContains(output, "extractSignBackground(GuiGraphicsExtractor graphics)")
        assertContains(output, "graphics.pose().scale(3.0F, 3.0F)")
        assertFalse("offsetSign" in output)
    }

    @Test fun `disabling blur and drawing a transparent screen keep separate extraction hooks`() {
        val input = project("no-blur", mapOf("Book.java" to """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.Screen;
            class Book extends Screen {
                @Override protected void renderBlurredBackground(float tick) { }
                public void draw(GuiGraphics graphics) { renderTransparentBackground(graphics); }
            }
            class Other { protected void renderBlurredBackground(float tick) {} }
        """))
        val result = pass(input, mapOf("net/minecraft/client/gui/screens/Screen.java" to """
            package net.minecraft.client.gui.screens;
            public class Screen {
                protected void renderBlurredBackground(float tick) {}
                public void renderTransparentBackground(net.minecraft.client.gui.GuiGraphics graphics) {}
            }
        """))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = input.resolve("src/main/java/example/Book.java").readText()
        assertContains(output, "extractBlurredBackground(net.minecraft.client.gui.GuiGraphicsExtractor modporterGraphics)")
        assertContains(output, "extractTransparentBackground(graphics)")
        assertContains(output, "class Other { protected void renderBlurredBackground(float tick)")
    }

    @Test fun `legacy character shortcut guards receive a snapshot and synthetic events keep their flags`() {
        val source = project("character-modifiers", mapOf("Editor.java" to """
            package example;
            import net.minecraft.client.gui.components.events.GuiEventListener;
            import org.lwjgl.glfw.GLFW;
            public class Editor implements GuiEventListener {
                @Override public boolean charTyped(char value, int modifiers) {
                    if ((modifiers & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_SUPER | GLFW.GLFW_MOD_ALT)) != 0) return false;
                    return ("input:" + value).equals("input:a");
                }
                boolean send(char value, int flags) { return this.charTyped(value, flags); }
            }
        """))
        val stubs = temp.resolve("character-api")
        put(stubs, "net/minecraft/client/gui/components/events/GuiEventListener.java", """
            package net.minecraft.client.gui.components.events;
            public interface GuiEventListener { default boolean charTyped(char c, int flags) { return false; } }
        """)
        put(stubs, "org/lwjgl/glfw/GLFW.java", """
            package org.lwjgl.glfw;
            public class GLFW { public static final int GLFW_MOD_CONTROL = 2, GLFW_MOD_ALT = 4, GLFW_MOD_SUPER = 8; }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val unit = parser.parse(source.resolve("src/main/java/example/Editor.java")).result.orElseThrow()
        LexicalPreservingPrinter.setup(unit)
        val mixins = Neo2612GeneratedMixins()
        val migration = Neo2612LegacyScreenInput(true, source, mixins)
        val matches = mutableListOf<Int>()
        migration.plan(unit, solver) { matches += it.range.orElseThrow().begin.line }.actions.forEach { it() }
        assertEquals(2, matches.size)
        val output = LexicalPreservingPrinter.print(unit)
        assertContains(output, "LegacyCharacterModifiers.modifiers(modporterInput)")
        assertContains(output, "LegacyCharacterModifiers.event(value, flags)")
        assertContains(output, "char value = (char) modporterInput.codepoint();")
        assertContains(output, "\"input:\" + value")
        val hook = mixins.registered(source).single()
        assertEquals(Neo2612GeneratedMixins.Side.CLIENT, hook.side)
        assertContains(hook.source, "LegacyCharacterModifiers.captureNativeEvent(constructor.call(codepoint))")
        assertContains(hook.source, "@WrapOperation")
        val bridge = migration.generated().values.single()
        assertContains(migration.notes().single().text, "zero modifier mask")

        val helper = put(stubs, "LegacyCharacterModifiers.java", bridge)
        val event = put(stubs, "CharacterEvent.java", """
            package net.minecraft.client.input;
            public record CharacterEvent(int codepoint) {}
        """)
        val callback = put(stubs, "GLFWCharCallbackI.java", """
            package org.lwjgl.glfw;
            public interface GLFWCharCallbackI { void invoke(long window, int codepoint); }
        """)
        val modsCallback = put(stubs, "GLFWCharModsCallback.java", """
            package org.lwjgl.glfw;
            public interface GLFWCharModsCallback { void invoke(long window, int codepoint, int modifiers); }
        """)
        val glfw = put(stubs, "org/lwjgl/glfw/GLFW.java", """
            package org.lwjgl.glfw;
            public class GLFW {
                public static GLFWCharModsCallback modifiers;
                public static GLFWCharModsCallback glfwSetCharModsCallback(long window, GLFWCharModsCallback callback) {
                    modifiers = callback;
                    return null;
                }
            }
        """)
        val probe = put(stubs, "CharacterProbe.java", """
            import com.modporter.generated.example.v2612.client.input.LegacyCharacterModifiers;
            import net.minecraft.client.input.CharacterEvent;
            import org.lwjgl.glfw.GLFW;
            public class CharacterProbe {
                public static String run() {
                    int[] received = {-1};
                    var handler = LegacyCharacterModifiers.observe(1, (window, codepoint) -> received[0] =
                        LegacyCharacterModifiers.modifiers(LegacyCharacterModifiers.captureNativeEvent(new CharacterEvent(codepoint))));
                    handler.invoke(1, 'a');
                    int missing = received[0];
                    GLFW.modifiers.invoke(1, 'a', 4);
                    handler.invoke(1, 'a');
                    int explicit = LegacyCharacterModifiers.modifiers(LegacyCharacterModifiers.event('a', 8));
                    return missing + ":" + received[0] + ":" + explicit;
                }
            }
        """)
        val classes = temp.resolve("character-classes").createDirectories()
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        val args = listOf("-d", classes.toString()) + listOf(helper, event, callback, modsCallback, glfw, probe).map(Path::toString)
        assertEquals(0, compiler.run(null, null, null, *args.toTypedArray()))
        URLClassLoader(arrayOf(classes.toUri().toURL())).use { loader ->
            assertEquals("0:4:8", loader.loadClass("CharacterProbe").getMethod("run").invoke(null))
        }
    }

    private val selectionListApi = mapOf(
        "net/minecraft/client/gui/components/AbstractSelectionList.java" to """
            package net.minecraft.client.gui.components;
            public class AbstractSelectionList {
                protected int getScrollbarPosition() { return 0; }
                public int getRight() { return 50; }
            }
        """,
        "net/minecraft/client/gui/components/ObjectSelectionList.java" to """
            package net.minecraft.client.gui.components;
            public class ObjectSelectionList extends AbstractSelectionList {}
        """
    )

    @Test fun selectionListScrollbarMigratesVirtualSlotAndKeepsLookalikes() {
        val input = """
            package example;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            import java.util.function.IntSupplier;
            public class Panel extends ObjectSelectionList {
                @Override protected int getScrollbarPosition() { return this.getRight() - 6; }
                int paint() { return this.getScrollbarPosition(); }
                int base() { return super.getScrollbarPosition(); }
                IntSupplier bound() { return this::getScrollbarPosition; }
                int getScrollbarPosition(int x) { return x; }
                int other(Foreign foreign) { return getScrollbarPosition(2) + foreign.getScrollbarPosition(); }
                IntSupplier foreignRef(Foreign foreign) { return foreign::getScrollbarPosition; }
            }
            class Sibling extends ObjectSelectionList {
                protected int scrollBarX(int x) { return x; }
            }
            class Foreign {
                int getScrollbarPosition() { return 17; }
                int scrollBarX() { return 42; }
            }
        """.trimIndent()
        val root = project("scrollbar", mapOf("Panel.java" to input))
        val result = pass(root, selectionListApi)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(input
            .replace("protected int getScrollbarPosition()", "protected int scrollBarX()")
            .replace("this.getScrollbarPosition()", "this.scrollBarX()")
            .replace("super.getScrollbarPosition()", "super.scrollBarX()")
            .replace("this::getScrollbarPosition", "this::scrollBarX"),
            root.resolve("src/main/java/example/Panel.java").readText())
    }

    @Test fun selectionListScrollbarRefusesSameOwnerDoubleSlotBeforeWrite() {
        val input = """
            package example;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            public class Panel extends ObjectSelectionList {
                @Override protected int getScrollbarPosition() { return this.getRight() - 6; }
                protected int scrollBarX() { return 17; }
            }
        """.trimIndent()
        val root = project("scrollbar-collision", mapOf("Panel.java" to input))
        val result = pass(root, selectionListApi)
        assertContains(result.errors.joinToString(), "existing example.Panel.scrollBarX()")
        assertTrue(result.changes.isEmpty())
        assertEquals(input, root.resolve("src/main/java/example/Panel.java").readText())
    }

    @Test fun selectionListScrollbarDetectsOverridingSlotAcrossFilesButKeepsTargetOnlyTwin() {
        val panel = """
            package example;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            public class Panel extends ObjectSelectionList {
                int paint() { return this.getScrollbarPosition(); }
            }
        """.trimIndent()
        val child = """
            package example;
            public class Child extends Panel {
                protected int scrollBarX() { return 17; }
            }
        """.trimIndent()
        val root = project("scrollbar-cross-file", mapOf("Panel.java" to panel, "Child.java" to child))
        val result = pass(root, selectionListApi)
        assertContains(result.errors.joinToString(), "existing example.Child.scrollBarX()")
        assertTrue(result.changes.isEmpty())
        assertEquals(panel, root.resolve("src/main/java/example/Panel.java").readText())
        assertEquals(child, root.resolve("src/main/java/example/Child.java").readText())

        val targetOnly = """
            package example;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            public class TargetOnly extends ObjectSelectionList {
                protected int scrollBarX() { return 17; }
            }
        """.trimIndent()
        val twin = project("scrollbar-modern", mapOf("TargetOnly.java" to targetOnly))
        val keep = pass(twin, selectionListApi)
        assertTrue(keep.errors.isEmpty(), keep.errors.joinToString())
        assertEquals(targetOnly, twin.resolve("src/main/java/example/TargetOnly.java").readText())
    }

    @Test fun selectionListScrollbarRefusesInterfaceAnonymousAndZeroArityVarargs() {
        val prefix = "package example; import net.minecraft.client.gui.components.ObjectSelectionList; "
        val cases = listOf(
            "interface" to """
                interface BaseSlot { default int scrollBarX() { return 17; } }
                interface DerivedSlot extends BaseSlot {}
                public class Panel extends ObjectSelectionList implements DerivedSlot {
                    @Override protected int getScrollbarPosition() { return this.getRight() - 6; }
                }
            """,
            "anonymous" to """
                public class Panel {
                    ObjectSelectionList list = new ObjectSelectionList() {
                        @Override protected int getScrollbarPosition() { return this.getRight() - 6; }
                        protected int scrollBarX() { return 17; }
                    };
                }
            """,
            "varargs-0" to """
                public class Panel extends ObjectSelectionList {
                    @Override protected int getScrollbarPosition() { return this.getRight() - 6; }
                    int scrollBarX(int... args) { return 17; }
                    int draw() { return scrollBarX(); }
                }
            """
        )
        for ((label, chunk) in cases) {
            val source = prefix + chunk.trimIndent()
            val root = project("scrollbar-$label", mapOf("Panel.java" to source))
            val result = pass(root, selectionListApi)
            assertContains(result.errors.joinToString(), "Cannot preserve scrollbar hook dispatch", message = label)
            assertTrue(result.changes.isEmpty(), label)
            assertEquals(source, root.resolve("src/main/java/example/Panel.java").readText(), label)
        }

        val source = prefix + """
            interface ForeignSlot { default int scrollBarX() { return 17; } }
            public class Panel extends ObjectSelectionList {
                @Override protected int getScrollbarPosition() { return this.getRight() - 6; }
                int scrollBarX(int... args) { return 17; }
                int draw() { return scrollBarX(1); }
            }
        """.trimIndent()
        val root = project("scrollbar-varargs-with-argument", mapOf("Panel.java" to source))
        val keep = pass(root, selectionListApi)
        assertTrue(keep.errors.isEmpty(), keep.errors.joinToString())
        assertEquals(source.replace("getScrollbarPosition()", "scrollBarX()"),
            root.resolve("src/main/java/example/Panel.java").readText())
    }

    @Test fun guiOutlineKeepsNativeOwnerAndEvaluationOrder() {
        val root = project("outline", mapOf("Panel.java" to """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            public class Panel {
                interface Outline { void draw(int x, int y, int w, int h, int color); }
                GuiGraphics receiver(GuiGraphics graphics) { return graphics; }
                int next(int n) { return n; }
                void draw(GuiGraphics graphics, Other foreign) {
                    graphics.fill(1, 2, 31, 42, 0x12345678);
                    receiver(graphics).renderOutline(next(1), next(2), next(3), next(4), next(5));
                    Outline bound = graphics::renderOutline;
                    foreign.renderOutline(next(1), next(2), next(3), next(4), next(5));
                    Outline foreignBound = foreign::renderOutline;
                    renderOutline(next(1), next(2), next(3), next(4), next(5));
                }
                void renderOutline(int x, int y, int width, int height, int color) {}
            }
            class Other {
                void renderOutline(int x, int y, int width, int height, int color) {}
            }
        """))
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val code = root.resolve("src/main/java/example/Panel.java").readText()
        assertContains(code, "import net.minecraft.client.gui.GuiGraphicsExtractor;")
        assertContains(code, "receiver(graphics).outline(next(1), next(2), next(3), next(4), next(5));")
        assertContains(code, "Outline bound = graphics::outline;")
        assertContains(code, "foreign.renderOutline(next(1), next(2), next(3), next(4), next(5));")
        assertContains(code, "Outline foreignBound = foreign::renderOutline;")
        assertContains(code, "\n        renderOutline(next(1), next(2), next(3), next(4), next(5));")
        assertTrue(code.indexOf("graphics.fill") < code.indexOf("receiver(graphics).outline"), code)
    }

    @Test fun `Create input forwarding retains physical events and keeps a synthetic click neutral`() {
        val source = project("input", mapOf("TestScreen.java" to """
            package example;
            import net.minecraft.client.gui.components.events.GuiEventListener;
            class BaseScreen implements GuiEventListener {}
            public class TestScreen extends BaseScreen {
                GuiEventListener widget;
                String text;
                @Override public boolean mouseClicked(double x, double y, int button) {
                    widget.mouseClicked(0, 0, 0);
                    return super.mouseClicked(x, y, button);
                }
                @Override public boolean charTyped(char value, int modifiers) {
                    if (super.charTyped(value, modifiers)) return true;
                    text = Character.toString(value);
                    return true;
                }
            }
        """))
        val stubs = temp.resolve("input-api")
        put(stubs, "net/minecraft/client/gui/components/events/GuiEventListener.java", """
            package net.minecraft.client.gui.components.events;
            public interface GuiEventListener {
                default boolean mouseClicked(double x, double y, int button) { return false; }
                default boolean charTyped(char value, int modifiers) { return false; }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val unit = parser.parse(source.resolve("src/main/java/example/TestScreen.java")).result.orElseThrow()
        LexicalPreservingPrinter.setup(unit)
        val plan = Neo2612LegacyScreenInput(true, source).plan(unit, solver)
        assertEquals(2, plan.handlers.size)
        assertEquals(3, plan.calls.size)
        plan.actions.forEach { it() }
        val output = parser.parse(LexicalPreservingPrinter.print(unit)).result.orElseThrow()
        val screen = output.getClassByName("TestScreen").orElseThrow()
        val clicks = screen.getMethodsByName("mouseClicked").single().findAll(MethodCallExpr::class.java)
            .filter { it.nameAsString == "mouseClicked" }
        assertEquals(listOf("modporterInput", "modporterDoubleClick"),
            clicks.single { it.scope.orElseThrow().isSuperExpr }.arguments.map { it.toString() })
        val synthetic = clicks.single { it.scope.orElseThrow().toString() == "widget" }
        val button = synthetic.getArgument(0).asObjectCreationExpr().getArgument(2).asObjectCreationExpr()
        assertEquals(listOf("0", "0"), button.arguments.map { it.toString() })
        assertEquals("false", synthetic.getArgument(1).toString())
        val character = screen.getMethodsByName("charTyped").single()
        assertContains(character.body.orElseThrow().toString(), "char value = (char) modporterInput.codepoint();")
        assertTrue(character.body.orElseThrow().toString().contains("super.charTyped(modporterInput)"))
        assertTrue(character.body.orElseThrow().toString().contains("Character.toString(value)"))
    }

    private val overlay = """
        package example;
        import net.minecraft.client.DeltaTracker;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.LayeredDraw;
        public class Overlay implements LayeredDraw.Layer {
            public static final LayeredDraw.Layer OTHER = (graphics, delta) -> graphics.fill(0, 0, 1, 1, 0xFF000000);
            @Override
            public void render(GuiGraphics graphics, DeltaTracker delta) {
                graphics.fill(0, 0, 2, 2, 0xFF00FF00);
            }
        }
    """
    private val events = """
        package example;
        import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
        import net.neoforged.neoforge.client.event.RegisterItemDecorationsEvent;
        import net.neoforged.neoforge.client.IItemDecorator;
        import net.minecraft.resources.ResourceLocation;
        public class Events {
            static final IItemDecorator LAMBDA = (g, font, stack, x, y) -> {
                g.pose().pushPose();
                g.pose().translate(x, y, 200.0F);
                g.fill(0, 0, 1, 1, 0xFF000000);
                g.pose().popPose();
                return false;
            };
            static void layers(RegisterGuiLayersEvent event) {
                event.registerAbove(ResourceLocation.fromNamespaceAndPath("a", "b"), ResourceLocation.fromNamespaceAndPath("a", "c"), new Overlay());
            }
            static void decorations(RegisterItemDecorationsEvent event) {
                event.register(null, new Decorator());
                event.register(null, LAMBDA);
            }
        }
    """
    private val decorator = """
        package example;
        import com.mojang.blaze3d.systems.RenderSystem;
        import net.minecraft.client.gui.Font;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.world.item.ItemStack;
        import net.neoforged.neoforge.client.IItemDecorator;
        public class Decorator implements IItemDecorator {
            @Override
            public boolean render(GuiGraphics guiGraphics, Font font, ItemStack stack, int xOffset, int yOffset) {
                if (stack == null) {
                    return false;
                }
                guiGraphics.pose().pushPose();
                guiGraphics.pose().translate(0, 0, 200);
                RenderSystem.disableDepthTest();
                if (xOffset > 0) {
                    renderBar(guiGraphics, xOffset + 2, yOffset + 13);
                }
                RenderSystem.enableDepthTest();
                guiGraphics.pose().popPose();
                return true;
            }
            private static void renderBar(GuiGraphics guiGraphics, int x, int y) {
                guiGraphics.fill(x, y, x + 13, y + 2, 0xFF000000);
                if (guiGraphics.guiWidth() > 0) guiGraphics.fill(x, y, x + 3, y + 1, 0xFF00CCFF);
            }
        }
    """
    private val gate = """
        package example;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.components.Button;
        import net.minecraft.client.gui.screens.ChatScreen;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.client.gui.screens.options.OptionsScreen;
        public class Gate extends Screen {
            void run(Minecraft minecraft, Screen parent, Screen configScreen, Button button, String command) {
                minecraft.setScreen(new OptionsScreen(parent, minecraft.options));
                configScreen.resize(minecraft, 480, 240);
                if (button.getTooltip() != null) {
                    minecraft.setScreen(new ChatScreen("/" + command));
                }
            }
            void draw(GuiGraphics graphics) {
                graphics.pose().pushPose();
                graphics.pose().translate(1.0D, 2.0D, 0.0D);
                graphics.pose().scale(2.0F, 2.0F, 1.0F);
                graphics.fill(0, 0, 1, 1, 0xFF000000);
                graphics.pose().popPose();
            }
            void alias(GuiGraphics graphics) {
                com.mojang.blaze3d.vertex.PoseStack pose = graphics.pose();
                pose.pushPose();
                pose.translate(1, 2, 0);
                pose.popPose();
            }
            @Override
            public void resize(Minecraft minecraft, int width, int height) {
                super.resize(minecraft, width, height);
            }
            static class Chat extends ChatScreen {
                Chat(String initial) { super(initial); }
            }
        }
    """
    private val screens = """
        package example;
        import com.mojang.blaze3d.systems.RenderSystem;
        import com.mojang.math.Axis;
        import net.minecraft.client.gui.Font;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.world.item.ItemStack;
        public class Screens {
            void splash(GuiGraphics graphics, Font font, float size) {
                graphics.pose().pushPose();
                graphics.pose().translate(10.0F, 20.0F, 0.0F);
                graphics.pose().mulPose(Axis.ZP.rotationDegrees(-20.0F));
                graphics.pose().scale(size, size, size);
                graphics.drawCenteredString(font, "x", 0, -8, 0xFFFF00);
                graphics.pose().popPose();
            }
            void spin(GuiGraphics graphics, float angle) {
                com.mojang.blaze3d.vertex.PoseStack pose = graphics.pose();
                pose.pushPose();
                pose.mulPose(Axis.ZN.rotation(angle));
                pose.scale(2.0F, 2.0F, 2.0F);
                graphics.fill(0, 0, 1, 1, 0xFF000000);
                pose.popPose();
            }
            void overlay(GuiGraphics graphics, ItemStack stack, int x, int y, boolean broken) {
                graphics.renderFakeItem(stack, x, y);
                int color = broken ? 0x80FF8B8B : 0x9F8B8B8B;
                RenderSystem.disableDepthTest();
                graphics.pose().pushPose();
                graphics.pose().translate(0.0D, 0.0D, 200.0D);
                graphics.fill(x, y, x + 16, y + 16, color);
                graphics.pose().popPose();
                RenderSystem.enableDepthTest();
            }
        }
    """
    private val memberImport = """
        package example;
        import net.minecraft.client.gui.LayeredDraw.Layer;
        public class MemberOverlay {
            static Layer of(Layer layer) { return layer; }
            static final java.util.List<net.minecraft.client.gui.LayeredDraw.Layer> ALL = new java.util.ArrayList<>();
        }
    """

    @Test fun `layers decorators and screens take their 26_1_2 shapes`() {
        val root = project("accepted", mapOf("Overlay.java" to overlay, "Events.java" to events, "Decorator.java" to decorator, "Gate.java" to gate,
            "MemberOverlay.java" to memberImport, "Screens.java" to screens))
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val src = root.resolve("src/main/java/example")
        val overlayOut = src.resolve("Overlay.java").readText()
        assertTrue(overlayOut.contains("import net.neoforged.neoforge.client.gui.GuiLayer;"), overlayOut)
        assertTrue(overlayOut.contains("public class Overlay implements GuiLayer {"), overlayOut)
        assertTrue(overlayOut.contains("public static final GuiLayer OTHER ="), overlayOut)
        assertFalse(overlayOut.contains("LayeredDraw"), overlayOut)

        val decoratorOut = src.resolve("Decorator.java").readText()
        assertTrue(decoratorOut.contains("guiGraphics.pose().pushMatrix();"), decoratorOut)
        assertTrue(decoratorOut.contains("guiGraphics.pose().translate(0, 0);"), decoratorOut)
        assertTrue(decoratorOut.contains("guiGraphics.pose().popMatrix();"), decoratorOut)
        assertFalse(decoratorOut.contains("DepthTest"), decoratorOut)
        assertTrue(decoratorOut.contains("renderBar(guiGraphics, xOffset + 2, yOffset + 13);"), decoratorOut)

        val eventsOut = src.resolve("Events.java").readText()
        assertTrue(eventsOut.contains("g.pose().translate(x, y);"), eventsOut)
        assertTrue(eventsOut.contains("g.pose().pushMatrix();") && eventsOut.contains("g.pose().popMatrix();"), eventsOut)

        val gateOut = src.resolve("Gate.java").readText()
        val gui = "com.modporter.generated.example.v2612.client.gui"
        assertTrue(gateOut.contains("new OptionsScreen(parent, minecraft.options, $gui.LegacyGuiScreens.optionsInWorld())"), gateOut)
        assertTrue(gateOut.contains("configScreen.resize(480, 240);"), gateOut)
        assertTrue(gateOut.contains("$gui.LegacyWidgetTooltips.tooltip(button) != null"), gateOut)
        assertTrue(gateOut.contains("new ChatScreen(\"/\" + command, false)"), gateOut)
        assertTrue(gateOut.contains("graphics.pose().translate((float) (1.0D), (float) (2.0D));"), gateOut)
        assertTrue(gateOut.contains("graphics.pose().scale(2.0F, 2.0F);"), gateOut)
        assertTrue(gateOut.contains("public void resize(int width, int height) {"), gateOut)
        assertTrue(gateOut.contains("super.resize(width, height);"), gateOut)
        assertTrue(gateOut.contains("Chat(String initial) { super(initial, false); }"), gateOut)
        assertTrue(gateOut.contains("org.joml.Matrix3x2fStack pose = graphics.pose();"), gateOut)
        assertTrue(gateOut.contains("pose.pushMatrix();") && gateOut.contains("pose.translate(1, 2);") && gateOut.contains("pose.popMatrix();"), gateOut)

        val memberOut = src.resolve("MemberOverlay.java").readText()
        assertTrue(memberOut.contains("import net.neoforged.neoforge.client.gui.GuiLayer;"), memberOut)
        assertTrue(memberOut.contains("static GuiLayer of(GuiLayer layer) { return layer; }"), memberOut)
        assertTrue(memberOut.contains("java.util.List<GuiLayer> ALL"), memberOut)
        assertFalse(memberOut.contains("LayeredDraw"), memberOut)

        val helpers = root.resolve("src/main/java/${gui.replace('.', '/')}")
        val screens = helpers.resolve("LegacyGuiScreens.java").readText()
        assertTrue(screens.contains("return Minecraft.getInstance().level != null;") && !screens.contains("hasSingleplayerServer"), screens)
        val tooltips = helpers.resolve("LegacyWidgetTooltips.java").readText()
        assertTrue(tooltips.contains("((com.modporter.generated.example.v2612.mixin.LegacyWidgetTooltipAccessor) (Object) widget).modporter\$tooltip().get()"), tooltips)
        val accessor = root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyWidgetTooltipAccessor.java").readText()
        assertTrue(accessor.contains("@Mixin(AbstractWidget.class)") && accessor.contains("@Accessor(\"tooltip\")"), accessor)
        assertTrue(result.notes.any { it.section == "GUI layers" && "Z_SEPARATION" in it.text }, result.notes.joinToString())
        assertTrue(result.notes.any { it.section == "GUI pose" && "Decorator.java" in it.text && "depth toggle" in it.text }, result.notes.joinToString())

        val screensOut = src.resolve("Screens.java").readText()
        assertTrue(screensOut.contains("graphics.pose().rotate(((float) (-20.0F)) * (float) (Math.PI / 180.0));"), screensOut)
        assertTrue(screensOut.contains("graphics.pose().scale(size, size);"), screensOut)
        assertTrue(screensOut.contains("org.joml.Matrix3x2fStack pose = graphics.pose();"), screensOut)
        assertTrue(screensOut.contains("pose.rotate(-((float) (angle)));") && screensOut.contains("pose.scale(2.0F, 2.0F);"), screensOut)
        assertTrue(screensOut.contains("graphics.fakeItem(stack, x, y);"), screensOut)
        assertTrue(screensOut.contains("graphics.pose().translate((float) (0.0D), (float) (0.0D));"), screensOut)
        assertFalse(screensOut.contains("DepthTest"), screensOut)
        assertTrue(result.notes.any { it.section == "GUI pose" && "Screens.java" in it.text && "item overlay" in it.text && "Platform" in it.text },
            result.notes.joinToString())
        assertTrue(result.notes.any { it.section == "GUI pose" && "rotate" in it.text && "SplashRenderer" in it.text }, result.notes.joinToString())
        assertTrue(result.notes.any { it.section == "GUI pose" && "non-positive run-time factor `size`" in it.text }, result.notes.joinToString())
        assertTrue(result.notes.any { it.section == "GUI pose" && "the positive factor 2.0" in it.text }, result.notes.joinToString())
    }

    @Test fun `Neo2612GuiScreens skips bufferSource calls already owned by another GUI rule`() {
        val api = temp.resolve("gui-buf-api").createDirectories()
        put(api, "net/minecraft/client/gui/GuiGraphics.java", "package net.minecraft.client.gui; public class GuiGraphics { public Object bufferSource() { return null; } }")
        val root = temp.resolve("gui-buf-proj").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api),
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver()
        )
        val parser = com.github.javaparser.JavaParser(
            com.github.javaparser.ParserConfiguration()
                .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver))
        )
        val unit = parser.parse("""
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            class Sample {
                void draw(GuiGraphics g) {
                    Object owned = g.bufferSource();
                    Object free = g.bufferSource();
                }
            }
        """.trimIndent()).result.orElseThrow()
        val calls = unit.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).filter { it.nameAsString == "bufferSource" }
        assertEquals(2, calls.size)
        val ownedCall = calls[0]
        val screens = com.modporter.rules.neoforge1211to2612.Neo2612GuiScreens(
            root, solver, com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins(), { "Sample.java" }
        ) { it === ownedCall }
        screens.plan(unit).forEach { it() }
        val out = unit.toString()
        assertTrue(out.contains("Object owned = g.bufferSource();"), out)
        assertTrue(out.contains("Object free = net.minecraft.client.Minecraft.getInstance().renderBuffers().bufferSource();"), out)
    }

    private fun refuses(name: String, file: String, code: String, vararg expected: String) {
        // The other accepted sources stay beside the refused one, so every reference in it resolves.
        val root = project("refused-$name", mapOf("Overlay.java" to overlay, "Events.java" to events, "Decorator.java" to decorator, "Gate.java" to gate) + (file to code))
        val before = root.resolve("src/main/java/example/$file").readText()
        val result = pass(root)
        assertTrue(result.errors.any { error -> expected.all { it in error } }, "$name: ${result.errors.joinToString()}")
        assertEquals(before, root.resolve("src/main/java/example/$file").readText(), name)
        assertFalse(root.resolve("src/main/java/com/modporter/generated").exists(), name)
    }

    @Test fun `planar Flywheel and two-item icon poses retain their Catnip submission order`() {
        val source = project("planar-flywheel", mapOf("Radial.java" to """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import dev.engine_room.flywheel.lib.transform.TransformStack;
            import net.createmod.catnip.gui.element.GuiGameElement;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.world.item.ItemStack;
            class Radial {
                void draw(GuiGraphics graphics, ItemStack item, int slot, float radius) {
                    PoseStack pose = graphics.pose();
                    pose.pushPose();
                    TransformStack.of(pose).rotateZDegrees(slot * 45 - 45).translate(0, radius, 0).rotateZDegrees(-slot * 45 + 45);
                    GuiGameElement.of(item).at(3, 3).render(graphics);
                    pose.popPose();
                }
            }
        """, "TwoIcons.java" to """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.createmod.catnip.gui.element.GuiGameElement;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.world.item.ItemStack;
            class TwoIcons {
                void draw(GuiGraphics graphics, ItemStack base, ItemStack overlay, int x, int y) {
                    PoseStack pose = graphics.pose();
                    RenderSystem.enableDepthTest();
                    pose.pushPose();
                    pose.translate(x, y, 0);
                    pose.pushPose();
                    pose.translate(1, 1, 0);
                    GuiGameElement.of(base).render(graphics);
                    pose.popPose();
                    pose.pushPose();
                    pose.translate(10, 10, 100);
                    pose.scale(.5f, .5f, .5f);
                    GuiGameElement.of(overlay).render(graphics);
                    pose.popPose();
                    pose.popPose();
                }
            }
        """))
        val flywheel = "dev/engine_room/flywheel/lib/transform"
        val catnip = "net/createmod/catnip/gui/element"
        val result = pass(source, mapOf(
            "$flywheel/Rotate.java" to """
                package dev.engine_room.flywheel.lib.transform;
                public interface Rotate<T> { default T rotateZDegrees(float angle) { return null; } }
            """,
            "$flywheel/PoseTransformStack.java" to """
                package dev.engine_room.flywheel.lib.transform;
                public class PoseTransformStack implements Rotate<PoseTransformStack> {
                    public PoseTransformStack translate(float x, float y, float z) { return this; }
                }
            """,
            "$flywheel/TransformStack.java" to """
                package dev.engine_room.flywheel.lib.transform;
                public final class TransformStack {
                    public static PoseTransformStack of(com.mojang.blaze3d.vertex.PoseStack pose) { return null; }
                }
            """,
            "$catnip/AbstractRenderElement.java" to """
                package net.createmod.catnip.gui.element;
                public abstract class AbstractRenderElement {
                    public AbstractRenderElement at(float x, float y) { return this; }
                    public abstract void render(net.minecraft.client.gui.GuiGraphics graphics);
                }
            """,
            "$catnip/GuiGameElement.java" to """
                package net.createmod.catnip.gui.element;
                public final class GuiGameElement {
                    public static AbstractRenderElement of(net.minecraft.world.item.ItemStack item) { return null; }
                }
            """
        ))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = source.resolve("src/main/java/example/Radial.java").readText()
        assertContains(output, "pose.rotate(")
        assertContains(output, ".translate(0, radius).rotate(")
        assertContains(output, "import net.createmod.catnip.api.client.gui.element.GuiGameElement;")
        assertContains(output, "GuiGameElement.of(item).at(3, 3).submit(graphics)")
        assertTrue(output.indexOf("pose.pushMatrix()") < output.indexOf("pose.rotate(") && output.indexOf("pose.rotate(") < output.indexOf("pose.popMatrix()"), output)
        val icons = source.resolve("src/main/java/example/TwoIcons.java").readText()
        assertContains(icons, "pose.translate(10, 10);")
        assertContains(icons, "pose.scale(.5f, .5f);")
        assertContains(icons, "GuiGameElement.of(base).submit(graphics);")
        assertContains(icons, "GuiGameElement.of(overlay).submit(graphics);")
        assertTrue(icons.indexOf("of(base)") < icons.indexOf("of(overlay)"), icons)
        assertFalse(icons.contains("enableDepthTest"), icons)
    }

    @Test fun `item decorators whose drawing order is not the vanilla decoration raise fail closed`() {
        refuses("unraised", "Decorator.java", decorator.replace("guiGraphics.pose().pushPose();", "").replace("guiGraphics.pose().translate(0, 0, 200);", "")
            .replace("guiGraphics.pose().popPose();", ""), "draws outside a vanilla decoration raise", "hid it behind the item")
        refuses("raise100", "Decorator.java", decorator.replace("translate(0, 0, 200)", "translate(0, 0, 100)"), "is not the vanilla decoration raise")
        refuses("early", "Decorator.java", decorator.replace("renderBar(guiGraphics, xOffset + 2, yOffset + 13);", "renderBar(guiGraphics, xOffset + 2, yOffset + 13); return true;"),
            "may be left early")
        refuses("item", "Decorator.java", decorator.replace("if (guiGraphics.guiWidth() > 0)", "guiGraphics.renderItem(null, x, y); if (guiGraphics.guiWidth() > 0)"),
            "renderItem", "is not a flat GUI draw")
        refuses("overridable", "Decorator.java", decorator.replace("private static void renderBar", "public void renderBar"), "overridable method")
        // A fill with its own z adds depth beyond the decoration raise.
        refuses("zfill", "Decorator.java", decorator.replace("guiGraphics.fill(x, y, x + 13, y + 2, 0xFF000000);", "guiGraphics.fill(x, y, x + 13, y + 2, 50, 0xFF000000);"),
            "fill(x, y, x + 13, y + 2, 50, 0xFF000000)", "is not a flat GUI draw")
        refuses("alias", "Decorator.java", decorator.replace("guiGraphics.pose().pushPose();", "com.mojang.blaze3d.vertex.PoseStack pose = guiGraphics.pose(); pose.pushPose();"),
            "uses the GUI pose outside a vanilla decoration raise")
        refuses("reference", "Events.java", events.replace("event.register(null, LAMBDA);", "event.register(null, Events::draw);")
            .replace("static void layers(", "static boolean draw(net.minecraft.client.gui.GuiGraphics g, net.minecraft.client.gui.Font f, " +
                "net.minecraft.world.item.ItemStack s, int x, int y) { return false; }\n    static void layers("), "item decorator method reference")
    }

    @Test fun `gui pose screen and layer shapes without a proven 26_1_2 equivalent fail closed`() {
        refuses("raise", "Gate.java", gate.replace("translate(1.0D, 2.0D, 0.0D)", "translate(1.0D, 2.0D, 400.0D)"), "raises GUI geometry by 400.0 in z")
        refuses("rotate", "Gate.java", gate.replace("graphics.pose().scale(2.0F, 2.0F, 1.0F);", "graphics.pose().mulPose(null);"), "not an Axis.ZP/ZN rotation")
        refuses("depthscale", "Gate.java", gate.replace("scale(2.0F, 2.0F, 1.0F)", "scale(2.0F, 2.0F, -1.0F)"), "scales GUI depth by -1.0")
        refuses("escape", "Gate.java", gate.replace("graphics.pose().pushPose();", "java.util.Objects.requireNonNull(graphics.pose());"), "is used as")
        refuses("aliased", "Gate.java", gate.replace("pose.popPose();", "pose.popPose(); java.util.Objects.requireNonNull(pose);"),
            "GUI PoseStack local `pose`", "passes it on or reads it")
        refuses("options", "Gate.java", gate.replace("minecraft.setScreen(new OptionsScreen(parent, minecraft.options));",
            "Screen options = new OptionsScreen(parent, minecraft.options); minecraft.setScreen(options);"), "not the direct argument of Minecraft#setScreen")
        refuses("resize", "Gate.java", gate.replace("super.resize(minecraft, width, height);", "super.resize(minecraft, width, height); minecraft.setScreen(null);"),
            "reads the Minecraft")
        refuses("tooltip", "Gate.java", gate + "\nclass Widget extends net.minecraft.client.gui.components.AbstractWidget { " +
            "@Override public net.minecraft.client.gui.components.Tooltip getTooltip() { return null; } }", "overrides 1.21.1 AbstractWidget#getTooltip")
        refuses("layered", "Gate.java", gate.replace("graphics.pose().popPose();", "graphics.pose().popPose(); float z = net.minecraft.client.gui.LayeredDraw.Z_SEPARATION;"),
            "reads a member of 1.21.1 LayeredDraw")
    }

    @Test fun `uniform isolated item scales preserve XY and draw order without accepting mixed depth`() {
        val code = """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.world.item.ItemStack;
            public class Icons {
                void draw(GuiGraphics graphics, ItemStack first, ItemStack second, float scale, int x, int y, int step) {
                    graphics.pose().pushPose();
                    graphics.pose().scale(scale, scale, scale);
                    graphics.renderItem(first, (int)(x / scale), (int)(y / scale));
                    x += step * 2;
                    y -= (step * 5) / 2;
                    graphics.renderItem(second, (int)(x / scale), (int)(y / scale));
                    graphics.pose().popPose();
                }
            }
        """
        val root = project("icons", mapOf("Icons.java" to code))
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/Icons.java").readText()
        assertTrue(out.contains("graphics.pose().scale(scale, scale);"), out)
        assertTrue(result.notes.any { "uniform item-only scale" in it.text }, result.notes.toString())
        assertTrue(out.contains("first, (int)") && out.indexOf("first, (int)") < out.indexOf("second, (int)"), out)
        refuses("mixed", "Icons.java", code.replace("x += step * 2;", "graphics.fill(0, 0, 1, 1, 0);"), "scales GUI depth")
        refuses("itemz", "Icons.java", code.replace("first, (int)(x / scale), (int)(y / scale)", "first, x, y, 0, 10"),
            "scales GUI depth")
    }

    @Test fun `rotations depth scales and item overlays without an exact 26_1_2 form fail closed`() {
        refuses("outofplane", "Screens.java", screens.replace("Axis.ZP.rotationDegrees(-20.0F)", "Axis.XP.rotationDegrees(90.0F)"), "not an Axis.ZP/ZN rotation")
        refuses("last", "Screens.java", screens.replace("graphics.drawCenteredString(", "graphics.pose().last(); graphics.drawCenteredString("),
            "reads the GUI pose's 3D matrices")
        refuses("scaleitem", "Screens.java", screens.replace("graphics.drawCenteredString(font, \"x\", 0, -8, 0xFFFF00);", "graphics.renderItem(null, 0, 0);"),
            "scales GUI depth by `size`", "draws under the depth factor")
        refuses("unpopped", "Screens.java", screens.replaceFirst("graphics.pose().popPose();", ""), "is not popped later in the same block")
        refuses("runtime", "Screens.java", screens.replace("scale(size, size, size)", "scale(size, size, size * 2)"),
            "neither 1, a positive constant nor the uniform")
        refuses("overlayz", "Screens.java", screens.replace("graphics.fill(x, y, x + 16, y + 16, color);", "graphics.fill(x, y, x + 16, y + 16, 5, color);"),
            "item overlay at", "is not a flat GUI draw")
        refuses("guioffset", "Screens.java", screens.replace("int color =", "graphics.renderItem(stack, x, y, 0, 100); int color ="),
            "raises the item model by its guiOffset")
        refuses("nooverlay", "Screens.java", screens.replace("graphics.renderFakeItem(stack, x, y);", ""), "raises GUI geometry by 200.0 in z")
    }

    @Test fun `dead local PoseStack reading GUI pose matrix is removed`() {
        val deadPose = """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.gui.GuiGraphics;
            public class DeadPose {
                void draw(GuiGraphics graphics) {
                    PoseStack modelView = new PoseStack();
                    modelView.mulPose(RenderSystem.getModelViewMatrix());
                    modelView.pushPose();
                    modelView.mulPose(graphics.pose().last().pose());
                    renderEntity();
                    modelView.popPose();
                }
                void renderEntity() {}
            }
        """.trimIndent()
        val root = project("dead-pose", mapOf("DeadPose.java" to deadPose))
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/DeadPose.java").readText()
        assertFalse(out.contains("modelView"), out)
        assertFalse(out.contains("graphics.pose()"), out)
        assertTrue(out.contains("renderEntity();"), out)
    }

    @Test fun `isolated HUD overlay plane at z=-90 converts when called solely from RenderGuiLayerEvent with no surrounding draws`() {
        val helper = """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            public class HudHelper {
                public static void displayOverlay(GuiGraphics graphics) {
                    graphics.pose().pushPose();
                    graphics.pose().translate(0.0F, 0.0F, -90.0F);
                    graphics.pose().scale(0.5F, 0.5F, 0.5F);
                    graphics.fill(10, 10, 74, 74, 0xFFFFFFFF);
                    graphics.pose().popPose();
                }
            }
        """.trimIndent()
        val caller = """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
            public class HudListener {
                public static void onRender(RenderGuiLayerEvent event) {
                    GuiGraphics graphics = event.getGuiGraphics();
                    HudHelper.displayOverlay(graphics);
                }
            }
        """.trimIndent()
        val okRoot = project("hud-plane-ok", mapOf("HudHelper.java" to helper, "HudListener.java" to caller))
        val okRes = pass(okRoot)
        assertTrue(okRes.errors.isEmpty(), okRes.errors.joinToString())
        val okOut = okRoot.resolve("src/main/java/example/HudHelper.java").readText()
        assertTrue(okOut.contains("graphics.pose().translate(0.0F, 0.0F);"), okOut)
        assertFalse(okOut.contains("-90.0F"), okOut)

        val badZRoot = project("hud-plane-bad-z", mapOf(
            "HudHelper.java" to helper.replace("-90.0F", "-10.0F"),
            "HudListener.java" to caller
        ))
        assertTrue(pass(badZRoot).errors.any { "raises GUI geometry by -10.0 in z" in it })

        val badCallerRoot = project("hud-plane-bad-caller", mapOf(
            "HudHelper.java" to helper,
            "HudListener.java" to caller.replace(
                "HudHelper.displayOverlay(graphics);",
                "graphics.fill(0, 0, 10, 10, 0xFF000000); HudHelper.displayOverlay(graphics);"
            )
        ))
        assertTrue(pass(badCallerRoot).errors.any { "raises GUI geometry by -90.0 in z" in it })
    }
}
