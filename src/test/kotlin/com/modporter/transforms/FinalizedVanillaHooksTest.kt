package com.modporter.transforms

import com.modporter.core.transforms.structural.StructuralRefactorPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertTrue

class FinalizedVanillaHooksTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `generation biome reads keep the zoom seed without demanding neighboring biome generation`() {
        val file = directory.resolve("src/main/java/example/Landmarks.java")
        file.parent.createDirectories()
        file.writeText("""
            package example;
            import net.minecraft.world.level.WorldGenLevel;
            import net.minecraft.server.level.WorldGenRegion;
            import net.minecraft.core.BlockPos;
            class Landmarks {
                Object far(WorldGenLevel world, int x) { return world.getBiome(new BlockPos(x++, 0, 0)).value(); }
                Object near(WorldGenRegion region, BlockPos pos) { return region.getBiome(pos); }
                Object other(Other level, BlockPos pos) { return level.getBiome(pos); }
            }
        """.trimIndent())
        StructuralRefactorPass().apply(directory)
        val source = file.readText()
        val code = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration()
            .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)).parse(source)
        assertTrue(code.isSuccessful, code.problems.toString())
        val owner = code.result.get().getClassByName("Landmarks").get()
        val helper = owner.getMethodsByName("modporterGenerationBiome").single().toString()
        for (part in listOf("var region = (net.minecraft.server.level.WorldGenRegion) world;", "getBiomeManager().withDifferentSource", "getUncachedNoiseBiome(x, y, z)",
                "region.hasChunk(sx, sz)", "ChunkStatus.EMPTY, false", "getPersistedStatus().isOrAfter",
                "chunk.getNoiseBiome(x, y, z)", "return world.getBiome(pos)")) {
            assertTrue(helper.contains(part), helper)
        }
        assertTrue(owner.getMethodsByName("far").single().toString()
            .contains("modporterGenerationBiome(world, new BlockPos(x++, 0, 0)).value()"), source)
        assertTrue(owner.getMethodsByName("near").single().toString().contains("modporterGenerationBiome(region, pos)"), source)
        assertTrue(owner.getMethodsByName("other").single().toString().contains("level.getBiome(pos)"), source)
    }

    @Test
    fun `client setup helpers and unknown subscriptions survive conversion to explicit listeners`() {
        val src = directory.resolve("src/main/java/example")
        src.createDirectories()
        val main = src.resolve("Demo.java")
        val client = src.resolve("Display.java")
        main.writeText("""
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            @Mod("demo")
            public class Demo {
                public Demo(ModContainer container) {
                    IEventBus bus = container.getEventBus();
                    ITEMS.register(bus);
                }
            }
        """.trimIndent())
        client.writeText("""
            package example;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.api.distmarker.Dist;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
            import net.neoforged.neoforge.client.event.RegisterEntitySpectatorShadersEvent;
            import net.minecraft.client.gui.screens.MenuScreens;
            @EventBusSubscriber(value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
            public class Display {
                @SubscribeEvent
                public static void init(FMLClientSetupEvent event) {
                    event.enqueueWork(() -> {
                        registerScreens();
                        doOtherWork();
                    });
                }
                public static void registerScreens() {
                    MenuScreens.register(Menus.INDEX.get(), IndexScreen::new);
                }
                @SubscribeEvent
                public static void filters(RegisterEntitySpectatorShadersEvent event) {}
                @SubscribeEvent
                public static void extra(third.party.ModEvent event) {}
            }
        """.trimIndent())
        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val owner = main.readText()
        for (name in listOf("init", "registerScreens", "filters")) {
            assertTrue(Regex("""Display::$name\b""").findAll(owner).count() == 1, owner)
        }
        val hooks = client.readText()
        assertTrue(hooks.contains("@EventBusSubscriber("), hooks)
        assertTrue(hooks.contains("@SubscribeEvent\n    public static void extra("), hooks)
        assertTrue(hooks.contains("event.register(Menus.INDEX.get(), IndexScreen::new)"), hooks)
        assertTrue(hooks.contains("doOtherWork();"), hooks)
    }

    @Test
    fun `entity eating and widget rendering retain their bodies in overridable target hooks`() {
        val file = directory.resolve("src/main/java/example/Hooks.java")
        file.parent.createDirectories()
        file.writeText("""
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.AbstractWidget;
            class Consumer extends LivingEntity {
                @Override public ItemStack eat(Level level, ItemStack food) { return super.eat(level, food); }
            }
            class Light extends AbstractWidget {
                @Override public void render(GuiGraphics graphics, int x, int y, float delta) { draw(graphics); }
            }
            class Other {
                @Override public void render(GuiGraphics graphics, int x, int y, float delta) { draw(graphics); }
            }
        """.trimIndent())
        StructuralRefactorPass().apply(directory)
        val source = file.readText()
        assertTrue(source.contains("eat(Level level, ItemStack food, net.minecraft.world.food.FoodProperties modporterFoodProperties)"), source)
        assertTrue(source.contains("super.eat(level, food, modporterFoodProperties)"), source)
        assertTrue(source.contains("void renderWidget(GuiGraphics graphics, int x, int y, float delta)"), source)
        assertTrue(source.contains("void render(GuiGraphics graphics, int x, int y, float delta)"), source)
    }

    @Test
    fun `hanging entity box computation returns the source box and retains initialization guards`() {
        val file = directory.resolve("src/main/java/example/Poster.java")
        file.parent.createDirectories()
        file.writeText("""
            package example;
            import net.minecraft.world.entity.decoration.HangingEntity;
            import net.minecraft.world.phys.AABB;
            class Poster extends HangingEntity {
                @Override protected void recalculateBoundingBox() {
                    if (direction == null) return;
                    this.setBoundingBox(new AABB(x, y, z, x + getWidth(), y + getHeight(), z + 1));
                }
            }
        """.trimIndent())
        StructuralRefactorPass().apply(directory)
        val source = file.readText()
        assertTrue(source.contains("calculateBoundingBox(net.minecraft.core.BlockPos modporterAnchor, net.minecraft.core.Direction modporterFacing)"), source)
        assertTrue(source.contains("return this.getBoundingBox()"), source)
        assertTrue(source.contains("return new AABB(x, y, z, x + getWidth(), y + getHeight(), z + 1)"), source)
    }
}
