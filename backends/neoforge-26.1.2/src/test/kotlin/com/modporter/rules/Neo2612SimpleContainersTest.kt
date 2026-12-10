package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612SimpleContainersTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    private fun runPass(project: Path, api: Path, mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver(
            ReflectionTypeSolver(false),
            JavaParserTypeSolver(api),
            JavaParserTypeSolver(project.resolve("src/main/java"))
        )
        val config = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(
                PlatformCoordinate("neoforge", "1.21.1"),
                PlatformCoordinate("neoforge", "26.1.2")
            ),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(project)
    }

    @Test
    fun `migrates world ContainerListener and SimpleContainer listener and tag methods`() {
        val project = temp.resolve("proj-sc")
        val api = temp.resolve("api-sc")
        put(project, "gradle.properties", "mod_id=example\n")
        mapOf(
            "net/minecraft/world/Container.java" to "package net.minecraft.world; public interface Container {}",
            "net/minecraft/world/ContainerListener.java" to "package net.minecraft.world; public interface ContainerListener { void containerChanged(Container c); }",
            "net/minecraft/world/inventory/ContainerListener.java" to "package net.minecraft.world.inventory; public interface ContainerListener {}",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public class HolderLookup { public interface Provider {} }",
            "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag {}",
            "net/minecraft/nbt/ListTag.java" to "package net.minecraft.nbt; public class ListTag {}",
            "net/minecraft/world/SimpleContainer.java" to """
                package net.minecraft.world;
                import net.minecraft.core.HolderLookup;
                import net.minecraft.nbt.ListTag;
                public class SimpleContainer implements Container {
                    public SimpleContainer(int size) {}
                    public void addListener(ContainerListener listener) {}
                    public void removeListener(ContainerListener listener) {}
                    public void fromTag(ListTag tag, HolderLookup.Provider lookup) {}
                    public ListTag createTag(HolderLookup.Provider lookup) { return null; }
                }
            """.trimIndent()
        ).forEach { (p, s) -> put(api, p, s) }

        val src = put(project, "src/main/java/example/ExampleStorage.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.ListTag;
            import net.minecraft.world.Container;
            import net.minecraft.world.ContainerListener;
            import net.minecraft.world.SimpleContainer;

            public class ExampleStorage implements ContainerListener {
                private final SimpleContainer inv = new SimpleContainer(4);
                public void attach(SimpleContainer other) {
                    inv.addListener(this);
                    other.removeListener(this);
                }
                public void load(ListTag list, HolderLookup.Provider reg) {
                    inv.fromTag(list, reg);
                }
                public ListTag save(HolderLookup.Provider reg) {
                    return inv.createTag(reg);
                }
                @Override
                public void containerChanged(Container c) {}
            }
        """.trimIndent())

        val mixins = Neo2612GeneratedMixins()
        val result = runPass(project, api, mixins)
        assertTrue(result.errors.isEmpty(), result.errors.toString())

        val out = src.readText()
        assertTrue(out.contains("import com.modporter.generated.example.v2612.nbt.LegacyContainerListener;"), out)
        assertTrue(out.contains("implements LegacyContainerListener"), out)
        assertTrue(out.contains("LegacySimpleContainers.addListener(inv, this)"), out)
        assertTrue(out.contains("LegacySimpleContainers.removeListener(other, this)"), out)
        assertTrue(out.contains("LegacySimpleContainers.fromTag(inv, list, reg)"), out)
        assertTrue(out.contains("LegacySimpleContainers.createTag(inv, reg)"), out)

        val genRoot = project.resolve("src/main/java/com/modporter/generated/example/v2612/nbt")
        assertTrue(genRoot.resolve("LegacyContainerListener.java").exists())
        val helperText = genRoot.resolve("LegacySimpleContainers.java").readText()
        assertTrue(helperText.contains("LegacyNbt.parseItem("), helperText)
        assertTrue(helperText.contains("LegacyNbt.saveItem("), helperText)
        assertTrue(genRoot.resolve("LegacyNbt.java").exists())
        assertTrue(mixins.registered(project).any { it.name == "LegacySimpleContainerMixin" })
    }

    @Test
    fun `migrates DynamicTexture ctors, NativeImage getPixelRGBA, RenderType OutlineProperty, and Jade IElement`() {
        val project = temp.resolve("proj-client")
        val api = temp.resolve("api-client")
        put(project, "gradle.properties", "mod_id=example\n")
        mapOf(
            "com/mojang/blaze3d/platform/NativeImage.java" to "package com.mojang.blaze3d.platform; public class NativeImage { public int getPixelRGBA(int x, int y) { return 0; } public void setPixelRGBA(int x, int y, int v) {} }",
            "net/minecraft/client/renderer/texture/DynamicTexture.java" to """
                package net.minecraft.client.renderer.texture;
                import com.mojang.blaze3d.platform.NativeImage;
                public class DynamicTexture {
                    public DynamicTexture(int w, int h, boolean zero) {}
                    public DynamicTexture(NativeImage img) {}
                }
            """.trimIndent(),
            "net/minecraft/client/renderer/RenderStateShard.java" to """
                package net.minecraft.client.renderer;
                public class RenderStateShard {
                    public static class CullStateShard extends RenderStateShard {}
                    public static final CullStateShard NO_CULL = new CullStateShard();
                    public static class DepthTestStateShard extends RenderStateShard {}
                    public static final DepthTestStateShard NO_DEPTH_TEST = new DepthTestStateShard();
                    public static class OutputStateShard extends RenderStateShard {}
                    public static final OutputStateShard OUTLINE_TARGET = new OutputStateShard();
                    public static class ShaderStateShard extends RenderStateShard {}
                    public static final ShaderStateShard RENDERTYPE_OUTLINE_SHADER = new ShaderStateShard();
                }
            """.trimIndent(),
            "net/minecraft/client/renderer/RenderType.java" to """
                package net.minecraft.client.renderer;
                public class RenderType extends RenderStateShard {
                    public enum OutlineProperty { NONE, IS_OUTLINE }
                    public static RenderType create(String n, Object f, Object m, int b, boolean c, boolean s, CompositeState st) { return null; }
                    public static class CompositeState {
                        public static Builder builder() { return new Builder(); }
                        public static class Builder {
                            public Builder setShaderState(ShaderStateShard s) { return this; }
                            public Builder setCullState(CullStateShard c) { return this; }
                            public Builder setDepthTestState(DepthTestStateShard d) { return this; }
                            public Builder setOutputState(OutputStateShard o) { return this; }
                            public CompositeState createCompositeState(OutlineProperty o) { return new CompositeState(); }
                        }
                    }
                }
            """.trimIndent(),
            "snownee/jade/api/ui/IElement.java" to "package snownee.jade.api.ui; public interface IElement {}",
            "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 { public static Vec3 fromRGB24(int c) { return null; } }",
            "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome { public int getSkyColor() { return 0; } }",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public int getX() { return 0; } }",
            "net/minecraft/client/Camera.java" to "package net.minecraft.client; public class Camera { public net.minecraft.core.BlockPos getBlockPosition() { return null; } }",
            "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; public class GuiGraphics {}",
            "net/minecraft/client/gui/screens/Screen.java" to "package net.minecraft.client.gui.screens; public class Screen { protected void renderBlurredBackground(float p) {} public void renderTransparentBackground(net.minecraft.client.gui.GuiGraphics g) {} }",
            "net/minecraft/client/gui/components/AbstractWidget.java" to "package net.minecraft.client.gui.components; public class AbstractWidget { public void onClick(double x, double y) {} protected void onDrag(double x, double y, double dx, double dy) {} }"
        ).forEach { (p, s) -> put(api, p, s) }

        val tex = put(project, "src/main/java/example/ExampleTextures.java", """
            package example;
            import com.mojang.blaze3d.platform.NativeImage;
            import net.minecraft.client.Camera;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.RenderStateShard;
            import net.minecraft.client.renderer.texture.DynamicTexture;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.phys.Vec3;
            import snownee.jade.api.ui.IElement;

            public class ExampleTextures {
                public DynamicTexture make(NativeImage img) {
                    int p = img.getPixelRGBA(0, 0);
                    img.setPixelRGBA(0, 0, p);
                    Vec3 c = Vec3.fromRGB24(p);
                    DynamicTexture a = new DynamicTexture(16, 16, true);
                    return new DynamicTexture(img);
                }
                public Vec3 skyColor(Biome biome) { return Vec3.fromRGB24(biome.getSkyColor()); }
                public Vec3 cameraColor(Camera camera) { return Vec3.fromRGB24(camera.getBlockPosition().getX()); }
                public RenderType outline() {
                    return RenderType.create("o", null, null, 256, false, false,
                        RenderType.CompositeState.builder()
                            .setShaderState(RenderStateShard.RENDERTYPE_OUTLINE_SHADER)
                            .setCullState(RenderStateShard.CullStateShard.NO_CULL)
                            .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                            .setOutputState(RenderStateShard.OUTLINE_TARGET)
                            .createCompositeState(RenderType.OutlineProperty.IS_OUTLINE));
                }
                public IElement icon(IElement e) { return e; }
            }
        """.trimIndent())

        val gui = put(project, "src/main/java/example/ExampleWidgetAndScreen.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.AbstractWidget;
            import net.minecraft.client.gui.screens.Screen;

            public class ExampleWidgetAndScreen {
                public static class MyScreen extends Screen {
                    @Override protected void renderBlurredBackground(float pt) { super.renderBlurredBackground(pt); }
                    public void drawBg(GuiGraphics g) { renderTransparentBackground(g); }
                }
                public static class MyWidget extends AbstractWidget {
                    @Override public void onClick(double mx, double my) { super.onClick(mx, my); }
                    @Override protected void onDrag(double mx, double my, double dx, double dy) { super.onDrag(mx, my, dx, dy); }
                }
            }
        """.trimIndent())

        val result = runPass(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.toString())

        val texOut = tex.readText()
        assertTrue(texOut.contains("net.minecraft.util.ARGB.toABGR(img.getPixel(0, 0))"), texOut)
        assertTrue(texOut.contains("img.setPixelABGR(0, 0, p)"), texOut)
        assertTrue(texOut.contains("ARGB.vector3fFromRGB24(p)"), texOut)
        assertTrue(texOut.contains("LegacySkyCloudsCompat.getSkyColor(biome)"), texOut)
        assertTrue(texOut.contains("ARGB.vector3fFromRGB24(camera.blockPosition().getX())"), texOut)
        assertFalse(texOut.contains("biome.getSkyColor()"), texOut)
        assertTrue(texOut.contains("new DynamicTexture(\"modporter_dynamic_texture\", 16, 16, true)"), texOut)
        assertTrue(texOut.contains("() -> \"modporter_dynamic_texture\", img)"), texOut)
        assertTrue(texOut.contains("LegacyRenderStateShard.OutlineProperty.IS_OUTLINE"), texOut)
        assertTrue(texOut.contains("import snownee.jade.api.ui.Element;"), texOut)
        assertTrue(texOut.contains("public Element icon(Element e)"), texOut)

        val guiOut = gui.readText()
        assertTrue(guiOut.contains("protected void extractBlurredBackground(net.minecraft.client.gui.GuiGraphicsExtractor modporterGraphics)"), guiOut)
        assertTrue(guiOut.contains("super.extractBlurredBackground(modporterGraphics)"), guiOut)
        assertTrue(guiOut.contains("extractTransparentBackground(g)"), guiOut)
        assertTrue(guiOut.contains("public void onClick(net.minecraft.client.input.MouseButtonEvent modporterInput, boolean modporterDoubleClick)"), guiOut)
        assertTrue(guiOut.contains("super.onClick(modporterInput, modporterDoubleClick);"), guiOut)
        assertTrue(guiOut.contains("protected void onDrag(net.minecraft.client.input.MouseButtonEvent modporterInput, double dx, double dy)"), guiOut)
    }

    @Test
    fun `strips redundant RenderSystem blend depth and shader color in static RenderLayer helper`() {
        val project = temp.resolve("proj-layer")
        val api = temp.resolve("api-layer")
        put(project, "gradle.properties", "mod_id=example\n")
        mapOf(
            "com/mojang/blaze3d/systems/RenderSystem.java" to """
                package com.mojang.blaze3d.systems;
                public class RenderSystem {
                    public static void enableBlend() {}
                    public static void disableBlend() {}
                    public static void enableDepthTest() {}
                    public static void disableDepthTest() {}
                    public static void setShaderColor(float r, float g, float b, float a) {}
                }
            """.trimIndent(),
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
            "net/minecraft/client/renderer/blockentity/BlockEntityRenderer.java" to """
                package net.minecraft.client.renderer.blockentity;
                public interface BlockEntityRenderer<T extends net.minecraft.world.level.block.entity.BlockEntity> {
                    void render(T blockEntity, float partialTick, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay);
                }
            """.trimIndent()
        ).forEach { (p, s) -> put(api, p, s) }

        val layer = put(project, "src/main/java/example/ExampleRenderer.java", """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            import net.minecraft.world.level.block.entity.BlockEntity;

            public class ExampleRenderer implements BlockEntityRenderer<BlockEntity> {
                @Override
                public void render(BlockEntity be, float pt, PoseStack pose, MultiBufferSource buf, int light, int overlay) {}
                protected static void renderHelper(boolean flag) {
                    if (flag) {
                        RenderSystem.enableBlend();
                        RenderSystem.enableDepthTest();
                        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 0.5F);
                    }
                    if (flag) {
                        RenderSystem.disableBlend();
                        RenderSystem.disableDepthTest();
                    }
                }
            }
        """.trimIndent())

        val result = runPass(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val out = layer.readText()
        assertFalse(out.contains("RenderSystem."), out)
    }

    @Test
    fun `bridges client ReloadableResourceManager registerReloadListener across early mod init`() {
        val project = temp.resolve("proj-reload")
        val api = temp.resolve("api-reload")
        put(project, "gradle.properties", "mod_id=example\n")
        mapOf(
            "net/minecraft/server/packs/resources/PreparableReloadListener.java" to
                "package net.minecraft.server.packs.resources; public interface PreparableReloadListener {}",
            "net/minecraft/server/packs/resources/ResourceManager.java" to
                "package net.minecraft.server.packs.resources; public interface ResourceManager {}",
            "net/minecraft/server/packs/resources/ReloadableResourceManager.java" to """
                package net.minecraft.server.packs.resources;
                public class ReloadableResourceManager implements ResourceManager {
                    public void registerReloadListener(PreparableReloadListener l) {}
                }
            """.trimIndent(),
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                public class Minecraft {
                    public static Minecraft getInstance() { return null; }
                    public net.minecraft.server.packs.resources.ResourceManager getResourceManager() { return null; }
                }
            """.trimIndent()
        ).forEach { (p, s) -> put(api, p, s) }

        val src = put(project, "src/main/java/example/ExampleClientInit.java", """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.server.packs.resources.PreparableReloadListener;
            import net.minecraft.server.packs.resources.ReloadableResourceManager;
            import net.minecraft.server.packs.resources.ResourceManager;

            public class ExampleClientInit {
                public static void registerGuarded(PreparableReloadListener l) {
                    ResourceManager rm = Minecraft.getInstance().getResourceManager();
                    if (rm instanceof ReloadableResourceManager) {
                        ((ReloadableResourceManager) rm).registerReloadListener(l);
                    }
                }
                public static void registerInline(PreparableReloadListener l) {
                    ((ReloadableResourceManager) Minecraft.getInstance().getResourceManager()).registerReloadListener(l);
                }
            }
        """.trimIndent())

        val result = runPass(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val out = src.readText()
        assertFalse(out.contains("Minecraft.getInstance().getResourceManager()"), out)
        assertFalse(out.contains("instanceof ReloadableResourceManager"), out)
        assertTrue(out.contains("LegacyClientReloadListeners.clientResourceManagerOrNull()"), out)
        assertTrue(out.contains("LegacyClientReloadListeners.register(rm, l);"), out)
        assertTrue(out.contains("LegacyClientReloadListeners.register("), out)

        val helper = project.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyClientReloadListeners.java")
        assertTrue(helper.exists(), "Expected generated LegacyClientReloadListeners.java")
        val helperText = helper.readText()
        assertTrue(helperText.contains("@EventBusSubscriber(modid = \"example\", value = Dist.CLIENT)"), helperText)
        assertTrue(helperText.contains("AddClientReloadListenersEvent"), helperText)
    }
}
