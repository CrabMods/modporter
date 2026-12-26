package com.modporter.transforms

import com.modporter.core.transforms.ast.AstTransformPass
import com.modporter.core.transforms.structural.JavaInheritanceIndex
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.structural.migrateArrowItemCreateArrow
import com.modporter.core.transforms.structural.migrateLegacySavedDataApis
import com.modporter.core.transforms.structural.migrateRenderGuiLayerEventWindowAccess
import com.modporter.core.transforms.structural.migrateUnsplitTickEventHandlers
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Wave1Forge1201ApiRegressionTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `text and ast passes remove standalone endVertex cleanly while stripping chained calls`() {
        val projectDir = tempDir.resolve("wave1-endvertex")
        val pkgDir = projectDir.resolve("src/main/java/com/example")
        pkgDir.createDirectories()
        val file = pkgDir.resolve("WrapperConsumer.java")
        file.writeText("""
            package com.example;

            import com.mojang.blaze3d.vertex.VertexConsumer;

            public class WrapperConsumer implements VertexConsumer {
                private final VertexConsumer delegate;

                public WrapperConsumer(VertexConsumer delegate) {
                    this.delegate = delegate;
                }

                @Override
                public void endVertex() {
                    this.delegate.endVertex();
                }

                public void draw(VertexConsumer consumer) {
                    consumer.addVertex(0, 0, 0).setColor(1f, 1f, 1f, 1f).endVertex();
                }
            }
        """.trimIndent())

        val mappings = MappingDatabase.load("/mappings/forge2neo")
        assertTrue(TextReplacementPass(mappings).apply(projectDir).errors.isEmpty())
        assertTrue(AstTransformPass(mappings).apply(projectDir).errors.isEmpty())

        val updated = file.readText()
        assertFalse(updated.contains("this.delegate;"), updated)
        assertFalse(updated.contains(".endVertex()"), updated)
        assertFalse(updated.contains("@Override\n    public void endVertex()"), updated)
        assertFalse(updated.contains("@Override\r\n    public void endVertex()"), updated)
        assertTrue(updated.contains("consumer.addVertex(0, 0, 0).setColor(1f, 1f, 1f, 1f);"), updated)
    }

    @Test
    fun `text rules handle multiline registry getValue, screen background, shade brightness, tool check, and fqn tick events`() {
        val projectDir = tempDir.resolve("wave1-text")
        val pkgDir = projectDir.resolve("src/main/java/com/example")
        pkgDir.createDirectories()
        val file = pkgDir.resolve("Samples.java")
        file.writeText("""
            package com.example;

            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.DiggerItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.state.BlockState;

            public class Samples {
                void run(ResourceLocation id, GuiGraphics g, BlockState state, BlockGetter level, BlockPos pos, ItemStack stack) {
                    Item item = BuiltInRegistries.ITEM
                            .getValue(id);
                    this.renderDirtBackground(g);
                    float shade = state.getBlock().getShadeBrightness(state, level, pos);
                    boolean tool = stack.getItem() instanceof DiggerItem dg && dg.isCorrectToolForDrops(state);
                    boolean direct = stack.getItem().isCorrectToolForDrops(state);
                }

                @net.minecraftforge.eventbus.api.SubscribeEvent
                public static void onClient(net.minecraftforge.event.TickEvent.ClientTickEvent event) {
                    if (event.phase != net.minecraftforge.event.TickEvent.Phase.END) {
                        return;
                    }
                    System.out.println("client");
                }

                @net.minecraftforge.eventbus.api.SubscribeEvent
                public static void onServer(net.minecraftforge.event.TickEvent.ServerTickEvent event) {
                    if (event.phase != net.minecraftforge.event.TickEvent.Phase.START) {
                        return;
                    }
                    System.out.println("server");
                }
            }
        """.trimIndent())

        val mappings = MappingDatabase.load("/mappings/forge2neo")
        assertTrue(TextReplacementPass(mappings).apply(projectDir).errors.isEmpty())
        val afterText = file.readText()
        assertTrue(afterText.contains("BuiltInRegistries.ITEM.get(id);"), afterText)
        assertTrue(afterText.contains("this.renderMenuBackground(g);"), afterText)
        assertTrue(afterText.contains("state.getShadeBrightness(level, pos);"), afterText)
        assertTrue(afterText.contains("dg.isCorrectToolForDrops(stack, state);"), afterText)
        assertTrue(afterText.contains("stack.isCorrectToolForDrops(state);"), afterText)
        assertTrue(afterText.contains("net.neoforged.neoforge.client.event.ClientTickEvent"), afterText)
        assertTrue(afterText.contains("net.neoforged.neoforge.event.tick.ServerTickEvent"), afterText)

        val afterStructural = StructuralRefactorPass().migrateUnsplitTickEventHandlers(afterText)
        assertTrue(afterStructural.contains("net.neoforged.neoforge.client.event.ClientTickEvent.Post event"), afterStructural)
        assertTrue(afterStructural.contains("net.neoforged.neoforge.event.tick.ServerTickEvent.Pre event"), afterStructural)
        assertFalse(afterStructural.contains("event.phase"), afterStructural)
    }

    @Test
    fun `selection list setters, render gui event window, saved data fqn, and arrow createArrow migrate cleanly`() {
        val projectDir = tempDir.resolve("wave1-ast")
        val pkgDir = projectDir.resolve("src/main/java/com/example")
        pkgDir.createDirectories()
        val listFile = pkgDir.resolve("CustomList.java")
        listFile.writeText("""
            package com.example;

            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.components.ObjectSelectionList;

            public class CustomList extends ObjectSelectionList<CustomList.Entry> {
                public CustomList(Minecraft mc, int w, int h, int y, int itemH, int x) {
                    super(mc, w, h, y, itemH);
                    this.setLeftPos(x);
                    this.setRenderBackground(false);
                    this.setRenderTopAndBottom(false);
                }
                static class Entry extends ObjectSelectionList.Entry<Entry> {}
            }
        """.trimIndent())
        assertTrue(AstTransformPass(MappingDatabase.load("/mappings/forge2neo")).apply(projectDir).errors.isEmpty())
        val updatedList = listFile.readText()
        assertTrue(updatedList.contains("this.setX(x);"), updatedList)
        assertFalse(updatedList.contains("setRenderBackground"), updatedList)
        assertFalse(updatedList.contains("setRenderTopAndBottom"), updatedList)

        val pass = StructuralRefactorPass()
        val guiSource = """
            package com.example;
            public class Hud {
                public static void onGui(net.neoforged.neoforge.client.event.RenderGuiEvent.Post event) {
                    int w = event.getWindow().getGuiScaledWidth();
                    int h = event.getWindow().getGuiScaledHeight();
                }
            }
        """.trimIndent()
        val guiOut = pass.migrateRenderGuiLayerEventWindowAccess(guiSource)
        assertTrue(guiOut.contains("event.getGuiGraphics().guiWidth()"), guiOut)
        assertTrue(guiOut.contains("event.getGuiGraphics().guiHeight()"), guiOut)

        val savedSource = """
            package com.example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.server.level.ServerLevel;
            public class Holder {
                public static final class Flag extends net.minecraft.world.level.saveddata.SavedData {
                    private Flag() {}
                    private Flag(CompoundTag tag) {}
                    public static Flag load(CompoundTag tag) { return new Flag(tag); }
                    public CompoundTag save(CompoundTag tag) { return tag; }
                    public static Flag get(ServerLevel level) {
                        return level.getDataStorage().computeIfAbsent(Flag::new, Flag::new, "flag");
                    }
                }
            }
        """.trimIndent()
        val savedOut = pass.migrateLegacySavedDataApis(savedSource, emptySet(), JavaInheritanceIndex(emptyMap()))
        assertTrue(savedOut.contains("load(CompoundTag tag, HolderLookup.Provider registries)"), savedOut)
        assertTrue(savedOut.contains("save(CompoundTag tag, HolderLookup.Provider registries)"), savedOut)
        assertTrue(savedOut.contains("private Flag(CompoundTag tag, HolderLookup.Provider registries)"), savedOut)
        assertTrue(savedOut.contains("new SavedData.Factory<>(Flag::new, Flag::new)"), savedOut)

        val arrowSource = """
            package com.example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ArrowItem;
            import net.minecraft.world.item.ItemStack;
            public class Bow {
                Object make(ArrowItem arrowItem, ServerLevel server, ItemStack ammo, LivingEntity shooter) {
                    return arrowItem.createArrow(server, ammo, shooter);
                }
            }
        """.trimIndent()
        val arrowOut = pass.migrateArrowItemCreateArrow(arrowSource)
        assertTrue(arrowOut.contains("arrowItem.createArrow(server, ammo, shooter, null)"), arrowOut)
    }
}
