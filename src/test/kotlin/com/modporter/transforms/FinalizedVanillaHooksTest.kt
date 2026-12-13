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
    fun `entity initialization waits for assigned synced data and runs once for constructor delegation`() {
        val src = directory.resolve("src/main/java/example")
        src.createDirectories()
        val part = src.resolve("Body.java")
        part.writeText("""
            package example;
            import net.neoforged.neoforge.entity.PartEntity;
            import net.minecraft.network.syncher.SynchedEntityData;
            abstract class Parent<T> extends PartEntity<T> {
                Parent(T root) { super(root); }
            }
            class Body extends Parent<Object> {
                int initial = 1;
                Body() { this(null); }
                Body(Object root) { super(root); }
                @Override
                protected void defineSynchedData(SynchedEntityData.Builder b) {
                    b.define(FLAG, false);
                    this.hideSegment();
                }
                void hideSegment() { this.setInvisible(true); }
                void tick() { this.hideSegment(); }
            }
            class Unrelated {
                @Override
                protected void defineSynchedData(SynchedEntityData.Builder b) { this.reset(); }
                void reset() { this.getEntityData(); }
            }
        """.trimIndent())
        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = part.readText()
        val parsed = com.github.javaparser.StaticJavaParser.parse(text)
        val body = parsed.getClassByName("Body").get()
        val callback = body.getMethodsByName("defineSynchedData").single().toString()
        assertTrue(callback.contains("b.define(FLAG, false)") && !callback.contains("hideSegment"), text)
        assertTrue(body.members.first().asInitializerDeclaration().body.toString().contains("this.hideSegment()"), text)
        assertTrue(body.getMethodsByName("tick").single().toString().contains("this.hideSegment()"), text)
        assertTrue(Regex("""this\.hideSegment\(\)""").findAll(text).count() == 2, text)
        assertTrue(parsed.getClassByName("Unrelated").get().getMethodsByName("defineSynchedData")
            .single().toString().contains("this.reset()"), text)
    }

    @Test
    fun `a reserved optional synced slot with a proven nullable round trip gets one empty default`() {
        val src = directory.resolve("src/main/java/example")
        src.createDirectories()
        val code = """
            package example;
            import net.minecraft.world.entity.monster.Monster;
            import net.minecraft.network.syncher.SynchedEntityData;
            import net.minecraft.network.syncher.EntityDataAccessor;
            import net.minecraft.network.syncher.EntityDataSerializers;
            import java.util.Optional;
            import java.util.UUID;
            public class Companion extends Monster {
                private static final EntityDataAccessor<Optional<UUID>> LEADER =
                    SynchedEntityData.defineId(Companion.class, EntityDataSerializers.OPTIONAL_UUID);
                public UUID leader() { return this.getEntityData().get(LEADER).orElse(null); }
                public void setLeader(UUID id) { this.getEntityData().set(LEADER, Optional.ofNullable(id)); }
            }
        """.trimIndent()
        val file = src.resolve("Companion.java")
        file.writeText(code)
        val untouched = src.resolve("Bound.java")
        untouched.writeText(code.replace("Companion", "Bound").replace("orElse(null)", "orElseThrow()"))
        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = com.github.javaparser.StaticJavaParser.parse(file.readText()).toString()
        assertTrue(printed.contains("super.defineSynchedData(builder);"), printed)
        assertTrue(printed.contains("builder.define(LEADER, java.util.Optional.empty());"), printed)
        assertTrue(printed.contains("Optional.ofNullable(id)"), printed)
        assertTrue("builder.define(LEADER" !in untouched.readText(), untouched.readText())
    }

    @Test
    fun `two argument vanilla entity constructors return their uniquely registered type at validation time`() {
        val src = directory.resolve("src/main/java/example")
        src.createDirectories()
        val base = """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            public class Oven extends FurnaceBlockEntity {
                public Oven(BlockPos pos, BlockState state) { super(pos, state); }
            }
        """.trimIndent()
        val oven = src.resolve("Oven.java")
        oven.writeText(base)
        val ambiguous = src.resolve("Ambiguous.java")
        ambiguous.writeText(base.replace("Oven", "Ambiguous"))
        val explicit = src.resolve("Explicit.java")
        explicit.writeText(base.replace("Oven", "Explicit").replace("public Explicit(",
            "public net.minecraft.world.level.block.entity.BlockEntityType<?> getType() { return own(); } public Explicit("))
        val unrelated = src.resolve("Other.java")
        unrelated.writeText(base.replace("Oven", "Other").replace("net.minecraft.world.level.block.entity.FurnaceBlockEntity", "demo.FurnaceBlockEntity"))
        val fields = listOf("Oven", "Ambiguous", "Ambiguous", "Explicit", "Other").mapIndexed { index, name ->
            "public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<$name>> TYPE$index = " +
                "TYPES.register(\"item$index\", () -> BlockEntityType.Builder.of($name::new, Blocks.TEST).build(null));"
        }.joinToString("\n")
        src.resolve("Types.java").writeText("""
            package example;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import net.neoforged.neoforge.registries.DeferredHolder;
            public class Types {
                public static final DeferredRegister<BlockEntityType<?>> TYPES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, "example");
                $fields
            }
        """.trimIndent())
        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val unit = com.github.javaparser.StaticJavaParser.parse(oven.readText())
        val getter = unit.getClassByName("Oven").get().getMethodsByName("getType").single()
        assertTrue(getter.toString().contains("return example.Types.TYPE0.get();"), getter.toString())
        assertTrue(!ambiguous.readText().contains("getType()"), ambiguous.readText())
        assertTrue(!unrelated.readText().contains("getType()"), unrelated.readText())
        assertTrue(explicit.readText().contains("return own();") && "TYPE3.get()" !in explicit.readText())
        assertTrue(result.changes.count { it.ruleId == "struct-registered-block-entity-type" } == 1)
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
        assertTrue(source.contains("return this.getBoundingBox().move(this.position().subtract(this.getBoundingBox().getCenter()))"), source)
        assertTrue(source.contains("return new AABB(x, y, z, x + getWidth(), y + getHeight(), z + 1)"), source)
    }
}
