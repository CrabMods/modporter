package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA26ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, path: String, value: String) =
        root.resolve(path).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun run(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(
                PlatformCoordinate("neoforge", "1.21.1"),
                PlatformCoordinate("neoforge", "26.1.2")
            ),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun setupProject(name: String, modsToml: String = """
        modLoader="javafml"
        [[mods]]
        modId="examplemod"
        version="1.0.0"
    """): Pair<Path, Path> {
        val project = temp.resolve("$name-project")
        val api = temp.resolve("$name-api")
        put(project, "src/main/resources/META-INF/neoforge.mods.toml", modsToml)
        return project to api
    }

    @Test
    fun `migrates gameplay overrides, hanging entities, data components, particles, and loot predicates`() {
        val (project, api) = setupProject("gameplay")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public class ResourceLocation { public static ResourceLocation parse(String s) { return null; } }
        """)
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object BIOME = null; public static final Object ITEM = null; }")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider { Object lookupOrThrow(Object key); } }")
        put(api, "net/minecraft/core/HolderGetter.java", "package net.minecraft.core; public interface HolderGetter<T> {}")
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> { public static <T> TagKey<T> create(Object reg, Object id) { return null; } }")
        put(api, "net/minecraft/tags/BiomeTags.java", "package net.minecraft.tags; public class BiomeTags { public static final TagKey<Object> SNOW_GOLEM_MELTS = null; }")
        put(api, "net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            import net.minecraft.world.level.Level;
            public class Entity {
                public Level level() { return null; }
                public boolean onlyOpCanSetNbt() { return false; }
            }
        """)
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity extends Entity { public int lastHurtByPlayerTime; protected void tickHeadTurn(float yRot, float anim) {} }")
        put(api, "net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public class Mob extends LivingEntity { protected boolean shouldDespawnInPeaceful() { return false; } public boolean canTakeItem(net.minecraft.world.item.ItemStack stack) { return false; } }")
        put(api, "net/minecraft/world/entity/decoration/HangingEntity.java", """
            package net.minecraft.world.entity.decoration;
            import net.minecraft.core.Direction;
            import net.minecraft.world.entity.Entity;
            public abstract class HangingEntity extends Entity {
                protected Direction direction = Direction.SOUTH;
                public Direction getDirection() { return this.direction; }
                public void setDirection(Direction d) { this.direction = d; }
                public void dropItem(Entity e) {}
                public void playPlacementSound() {}
            }
        """)
        put(api, "net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { SOUTH; public int get2DDataValue() { return 0; } public static Direction from2DDataValue(int i) { return SOUTH; } }")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item { public boolean canDisableShield(ItemStack s, ItemStack shield, net.minecraft.world.entity.LivingEntity e, net.minecraft.world.entity.LivingEntity a) { return false; } }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public <T> void set(Object type, T value) {} }")
        put(api, "net/minecraft/core/component/DataComponents.java", "package net.minecraft.core.component; public class DataComponents { public static final Object BLOCK_ENTITY_DATA = null; }")
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag {}")
        put(api, "net/minecraft/world/item/component/CustomData.java", "package net.minecraft.world.item.component; public class CustomData { public static CustomData of(net.minecraft.nbt.CompoundTag t) { return null; } }")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {}")
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", "package net.minecraft.world.level.block.state; public class BlockBehaviour { public String getDescriptionId() { return \"\"; } }")
        put(api, "net/minecraft/world/level/block/MossBlock.java", "package net.minecraft.world.level.block; public class MossBlock {}")

        put(project, "src/main/java/com/example/SampleGameplay.java", """
            package com.example;
            import net.minecraft.core.Direction;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.tags.BiomeTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.decoration.HangingEntity;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            import net.minecraft.world.level.block.MossBlock;
            import net.minecraft.world.level.block.state.BlockBehaviour;

            public class SampleGameplay extends HangingEntity {
                protected void updateFacingWithBoundingBox(Direction facing, Direction vertical) {
                    this.direction = facing;
                }
                public void copyFacing(SampleGameplay other) {
                    other.direction = this.direction;
                }
                public void apply() {
                    this.direction = Direction.from2DDataValue(0);
                    this.setDirection(this.direction);
                    this.dropItem((Entity) null);
                    ItemStack stack = new ItemStack();
                    stack.set(DataComponents.BLOCK_ENTITY_DATA, CustomData.of(new CompoundTag()));
                    TagKey<?> tag = BiomeTags.SNOW_GOLEM_MELTS;
                    Class<?> moss = MossBlock.class;
                }
                @Override
                public void dropItem(Entity breaker) {}
                @Override
                public void playPlacementSound() {}
                public static class MyMob extends Mob {
                    @Override protected boolean shouldDespawnInPeaceful() { return true; }
                    @Override public boolean canTakeItem(ItemStack s) { return super.canTakeItem(s); }
                }
                public static class MyItem extends Item {
                    @Override public boolean canDisableShield(ItemStack s, ItemStack sh, net.minecraft.world.entity.LivingEntity e, net.minecraft.world.entity.LivingEntity a) { return true; }
                }
                public static class MyBlock extends BlockBehaviour {
                    @Override public String getDescriptionId() { return "x"; }
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val text = project.resolve("src/main/java/com/example/SampleGameplay.java").readText()
        assertTrue(text.contains("this.setDirectionRaw(Direction.from2DDataValue(0));"), text)
        assertTrue(text.contains("this.setDirectionRaw(facing);"), text)
        assertFalse(text.contains("this.setDirection(facing);"), text)
        assertTrue(text.contains("other.setDirectionRaw(this.getDirection());"), text)
        assertTrue(text.contains("this.setDirection(this.getDirection());"), text)
        assertTrue(text.contains("this.getDirection()"), text)
        assertTrue(text.contains("LegacyServerCompat.dropHangingItem(this, (Entity) null)"), text)
        assertTrue(text.contains("public void dropItem(net.minecraft.server.level.ServerLevel modporterLevel, net.minecraft.world.entity.@org.jspecify.annotations.Nullable Entity modporterEntity)"), text)
        assertTrue(text.contains("LegacyServerCompat.setBlockEntityCustomData(stack, new CompoundTag())"), text)
        assertTrue(text.contains("TagKey.create(net.minecraft.core.registries.Registries.BIOME, net.minecraft.resources.Identifier.withDefaultNamespace(\"snow_golem_melts\"))"), text)
        assertTrue(text.contains("BonemealableFeaturePlacerBlock"), text)
        assertTrue(text.contains("public boolean canHoldItem(ItemStack s)"), text)
        assertTrue(text.contains("super.canHoldItem(s)"), text)
        assertTrue(text.contains("modporter\$legacyGetDescriptionId"), text)
        assertFalse(text.contains("@Override\n    public boolean canDisableShield"), text)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/server/LegacyServerCompat.java").exists())
    }

    @Test
    fun `migrates client compat, atlas holder, Jade, JEI, TOP, Curios, and render contracts`() {
        val (project, api) = setupProject("clientcompat")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public class ResourceLocation { public static ResourceLocation parse(String s) { return null; } }
        """)
        put(api, "net/minecraft/client/renderer/texture/TextureManager.java", "package net.minecraft.client.renderer.texture; public class TextureManager {}")
        put(api, "net/minecraft/client/renderer/texture/TextureAtlasSprite.java", "package net.minecraft.client.renderer.texture; public class TextureAtlasSprite {}")
        put(api, "net/minecraft/client/resources/TextureAtlasHolder.java", """
            package net.minecraft.client.resources;
            public abstract class TextureAtlasHolder {
                protected TextureAtlasHolder(net.minecraft.client.renderer.texture.TextureManager m, net.minecraft.resources.ResourceLocation a, net.minecraft.resources.ResourceLocation b) {}
                protected net.minecraft.client.renderer.texture.TextureAtlasSprite getSprite(net.minecraft.resources.ResourceLocation id) { return null; }
            }
        """)
        put(api, "snownee/jade/api/ui/IElement.java", "package snownee.jade.api.ui; public interface IElement {}")
        put(api, "snownee/jade/api/config/IPluginConfig.java", "package snownee.jade.api.config; public interface IPluginConfig {}")
        put(api, "snownee/jade/api/IComponentProvider.java", """
            package snownee.jade.api;
            public interface IComponentProvider<T> {
                snownee.jade.api.ui.IElement getIcon(T accessor, snownee.jade.api.config.IPluginConfig config, snownee.jade.api.ui.IElement previous);
            }
        """)
        put(api, "snownee/jade/api/ui/Element.java", "package snownee.jade.api.ui; public class Element { public Element size(net.minecraft.world.phys.Vec2 v) { return this; } }")
        put(api, "snownee/jade/api/ui/IElementHelper.java", "package snownee.jade.api.ui; public interface IElementHelper { static IElementHelper get() { return null; } Element smallItem(Object o); }")
        put(api, "net/minecraft/world/phys/Vec2.java", "package net.minecraft.world.phys; public class Vec2 { public Vec2(float x, float y) {} }")
        put(api, "top/theillusivec4/curios/api/type/capability/ICurio.java", "package top.theillusivec4.curios.api.type.capability; public interface ICurio { enum DropRule { ALWAYS_KEEP } }")
        put(api, "mcjty/theoneprobe/api/IElement.java", "package mcjty.theoneprobe.api; public interface IElement { void toBytes(net.minecraft.network.FriendlyByteBuf buf); }")
        put(api, "mcjty/theoneprobe/api/IElementFactory.java", "package mcjty.theoneprobe.api; public interface IElementFactory { IElement createElement(net.minecraft.network.FriendlyByteBuf buf); }")
        put(api, "net/minecraft/network/FriendlyByteBuf.java", "package net.minecraft.network; public class FriendlyByteBuf {}")
        put(api, "mezz/jei/api/ingredients/IIngredientHelper.java", "package mezz.jei.api.ingredients; public interface IIngredientHelper<V> {}")
        put(api, "mezz/jei/api/registration/IModIngredientRegistration.java", "package mezz.jei.api.registration; public interface IModIngredientRegistration { void register(Object a, Object b, Object c, Object d); }")
        put(api, "net/minecraft/client/renderer/DimensionSpecialEffects.java", """
            package net.minecraft.client.renderer;
            public abstract class DimensionSpecialEffects {
                public enum SkyType { NONE, NORMAL, END }
                protected DimensionSpecialEffects(float f, boolean b, SkyType s, boolean l, boolean a) {}
            }
        """)
        put(api, "net/neoforged/neoforge/client/event/RegisterDimensionSpecialEffectsEvent.java", "package net.neoforged.neoforge.client.event; public class RegisterDimensionSpecialEffectsEvent { public void register(Object id, Object fx) {} }")
        put(api, "net/neoforged/neoforge/client/DimensionSpecialEffectsManager.java", "package net.neoforged.neoforge.client; public class DimensionSpecialEffectsManager { public static net.minecraft.client.renderer.DimensionSpecialEffects getForType(Object id) { return null; } }")

        put(project, "src/main/java/com/example/SampleClientCompat.java", """
            package com.example;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            import net.minecraft.client.renderer.texture.TextureManager;
            import net.minecraft.client.resources.TextureAtlasHolder;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.phys.Vec2;
            import net.neoforged.neoforge.client.DimensionSpecialEffectsManager;
            import net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent;
            import snownee.jade.api.ui.IElementHelper;
            import snownee.jade.api.ui.IElement;
            import top.theillusivec4.curios.api.type.capability.ICurio;

            public class SampleClientCompat extends TextureAtlasHolder {
                public static class Overlay implements snownee.jade.api.IComponentProvider<Object> {
                    @Override public IElement getIcon(Object accessor, snownee.jade.api.config.IPluginConfig config, IElement previous) {
                        return previous;
                    }
                }
                private static final ResourceLocation ATLAS = ResourceLocation.parse("example:textures/atlas/paint.png");
                public SampleClientCompat(TextureManager m) { super(m, ATLAS, ResourceLocation.parse("example:paint")); }
                public static class MyFx extends DimensionSpecialEffects {
                    public MyFx() { super(128.0F, false, SkyType.NONE, false, false); }
                }
                public void useAll(RegisterDimensionSpecialEffectsEvent ev, mezz.jei.api.registration.IModIngredientRegistration jei) {
                    ev.register(ATLAS, new MyFx());
                    DimensionSpecialEffects fx = DimensionSpecialEffectsManager.getForType(ATLAS);
                    Object keep = ICurio.DropRule.ALWAYS_KEEP;
                    Object el = IElementHelper.get().smallItem(null).size(new Vec2(4.0F, 4.0F));
                    jei.register(null, null, null, null);
                }
                public static class MyTop implements mcjty.theoneprobe.api.IElement {
                    public void toBytes(FriendlyByteBuf buf) {}
                }
                public enum MyTopFactory implements mcjty.theoneprobe.api.IElementFactory {
                    INSTANCE;
                    @Override public mcjty.theoneprobe.api.IElement createElement(FriendlyByteBuf buf) { return null; }
                }
                public static class MyJeiHelper implements mezz.jei.api.ingredients.IIngredientHelper<Object> {
                    public String getUniqueId(Object v, Object ctx) { return ""; }
                    public ResourceLocation getResourceLocation(Object v) { return null; }
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val text = project.resolve("src/main/java/com/example/SampleClientCompat.java").readText()
        assertFalse("import snownee.jade.api.ui.IElement;" in text, text)
        assertTrue("snownee.jade.api.ui.Element getIcon" in text && "snownee.jade.api.ui.Element previous" in text, text)
        assertTrue("implements mcjty.theoneprobe.api.IElement" in text, text)
        assertTrue(text.contains("extends LegacyTextureAtlasHolder"), text)
        assertTrue(text.contains("public Identifier ATLAS ="), text)
        assertTrue(text.contains("extends LegacyCustomDimensionEffects"), text)
        assertTrue(text.contains("RegisterCustomEnvironmentEffectRendererEvent"), text)
        assertTrue(text.contains("LegacyCustomDimensionEffects.register(ev, ATLAS, new MyFx())"), text)
        assertTrue(text.contains("LegacyCustomDimensionEffects.getForType(ATLAS)"), text)
        assertTrue(text.contains("top.theillusivec4.curios.api.common.DropRule.ALWAYS_KEEP"), text)
        assertTrue(text.contains("snownee.jade.api.ui.JadeUI.smallItem(null).size((int) (4.0F), (int) (4.0F))"), text)
        assertFalse(text.contains("import net.minecraft.world.phys.Vec2;"), text)
        assertTrue(text.contains("toBytes(net.minecraft.network.RegistryFriendlyByteBuf buf)"), text)
        assertTrue(text.contains("createElement(net.minecraft.network.RegistryFriendlyByteBuf buf)"), text)
        assertTrue(text.contains("public String getUid("), text)
        assertTrue(text.contains("public Identifier getIdentifier("), text)
        assertTrue(text.contains("com.mojang.serialization.Codec.of("), text)

        val atlasFile = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/client/LegacyTextureAtlasHolder.java")
        assertTrue(atlasFile.exists())
        val atlasText = atlasFile.readText()
        assertTrue(atlasText.contains("new AtlasManager.AtlasConfig(com.example.SampleClientCompat.ATLAS,"), atlasText)
        assertTrue(atlasText.contains("CompletableFuture.<Void>completedFuture(null)"), atlasText)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/client/LegacyCustomDimensionEffects.java").exists())
    }

    @Test
    fun `migrates RenderType subclass and CompositeState via lateActions without colliding with RenderType api rename`() {
        val (project, api) = setupProject("rendertype")
        put(api, "net/minecraft/client/renderer/RenderStateShard.java", """
            package net.minecraft.client.renderer;
            public class RenderStateShard {
                public static final Object RENDERTYPE_ENERGY_SWIRL_SHADER = null;
                public static class TexturingStateShard { public TexturingStateShard(String n, Runnable a, Runnable b) {} }
            }
        """)
        put(api, "net/minecraft/client/renderer/RenderType.java", """
            package net.minecraft.client.renderer;
            public abstract class RenderType extends RenderStateShard {
                protected RenderType(String n, Object f, Object m, int s, boolean c, boolean u, Runnable a, Runnable b) {}
                public static RenderType create(String n, Object f, Object m, int s, boolean c, boolean u, CompositeState st) { return null; }
                public enum OutlineProperty { NONE, IS_OUTLINE, AFFECTS_OUTLINE }
                public static class CompositeState {
                    public static Builder builder() { return new Builder(); }
                    public static class Builder {
                        public Builder setShaderState(Object s) { return this; }
                        public Builder setTexturingState(Object s) { return this; }
                        public CompositeState createCompositeState(boolean b) { return new CompositeState(); }
                        public CompositeState createCompositeState(OutlineProperty o) { return new CompositeState(); }
                    }
                }
            }
        """)
        put(project, "src/main/java/com/example/SampleRenderTypes.java", """
            package com.example;
            import net.minecraft.client.renderer.RenderStateShard;
            import net.minecraft.client.renderer.RenderType;
            public class SampleRenderTypes extends RenderType {
                public SampleRenderTypes(String n, Object f, Object m, int s, boolean c, boolean u, Runnable a, Runnable b) {
                    super(n, f, m, s, c, u, a, b);
                }
                public static final RenderType OUTLINE = create("outline", null, null, 256, false, false,
                    RenderType.CompositeState.builder().createCompositeState(RenderType.OutlineProperty.IS_OUTLINE));
                public static final RenderType CUSTOM = create("custom", null, null, 256, false, true,
                    RenderType.CompositeState.builder().setShaderState(RENDERTYPE_ENERGY_SWIRL_SHADER)
                        .setTexturingState(new OffsetShard()).createCompositeState(false));
                public static class OffsetShard extends RenderStateShard.TexturingStateShard {
                    public OffsetShard() { super("offset", () -> {}, () -> {}); }
                }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val text = project.resolve("src/main/java/com/example/SampleRenderTypes.java").readText()
        assertTrue(text.contains("extends com.modporter.generated.examplemod.v2612.client.LegacyRenderStateShard"), text)
        assertTrue(text.contains("RenderType CUSTOM ="), text)
        assertTrue(text.contains("com.modporter.generated.examplemod.v2612.client.LegacyRenderStateShard.create("), text)
        assertTrue(text.contains("com.modporter.generated.examplemod.v2612.client.LegacyRenderStateShard.CompositeState.builder()"), text)
        assertTrue(text.contains("extends LegacyRenderStateShard.TexturingStateShard"), text)
        assertTrue(text.contains("RenderSetup.OutlineProperty.IS_OUTLINE"), text)
        val bridge = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/client/LegacyRenderStateShard.java").readText()
        assertTrue(bridge.contains(".setOutline(state.outline)") && bridge.contains("builder.setOutputTarget(state.output)"), bridge)
        assertTrue(bridge.contains("RenderSetup.OutlineProperty.AFFECTS_OUTLINE : RenderSetup.OutlineProperty.NONE"), bridge)
        assertTrue(bridge.contains("samplers.contains(\"Sampler1\")") && bridge.contains("samplers.contains(\"Sampler2\")"), bridge)
        assertTrue(bridge.contains("state.depth.func == 519"), bridge)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/client/LegacyRenderStateShard.java").exists())
    }

    @Test
    fun `migrates dual canTakeItem and canHoldItem, 5-arg shouldRenderFace, LevelTimeAccess getTimeOfDay, and addPotionTooltip`() {
        val (project, api) = setupProject("p2r69-server")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity {}")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity extends Entity {}")
        put(api, "net/minecraft/world/entity/Mob.java", """
            package net.minecraft.world.entity;
            import net.minecraft.world.item.ItemStack;
            public class Mob extends LivingEntity {
                public boolean canHoldItem(ItemStack s) { return false; }
                public boolean canTakeItem(ItemStack s) { return false; }
            }
        """)
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
        put(api, "net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { NORTH; }")
        put(api, "net/minecraft/world/level/BlockGetter.java", "package net.minecraft.world.level; public interface BlockGetter {}")
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")
        put(api, "net/minecraft/world/level/block/Block.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.core.*;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.state.BlockState;
            public class Block {
                public static boolean shouldRenderFace(BlockState s, BlockGetter g, BlockPos p, Direction d, BlockPos o) { return true; }
            }
        """)
        put(api, "net/minecraft/world/level/LevelTimeAccess.java", "package net.minecraft.world.level; public interface LevelTimeAccess { default float getTimeOfDay(float pt) { return 0.0F; } }")
        put(api, "net/minecraft/world/level/LevelReader.java", "package net.minecraft.world.level; public interface LevelReader extends LevelTimeAccess, BlockGetter {}")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public abstract class Level implements LevelReader {}")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public interface Component {}")
        put(api, "net/minecraft/world/item/TooltipFlag.java", "package net.minecraft.world.item; public interface TooltipFlag {}")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            public class Item {
                public interface TooltipContext {}
                public void appendHoverText(ItemStack stack, TooltipContext ctx, List<Component> tooltip, TooltipFlag flag) {}
            }
        """)
        put(api, "net/minecraft/world/item/alchemy/PotionContents.java", """
            package net.minecraft.world.item.alchemy;
            import java.util.function.Consumer;
            import net.minecraft.network.chat.Component;
            public class PotionContents {
                public Iterable<Object> getAllEffects() { return null; }
                public void addPotionTooltip(Consumer<Component> out, float f, float t) {}
            }
        """)
        put(project, "src/main/java/com/example/SampleServerFixes.java", """
            package com.example;
            import java.util.List;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.TooltipFlag;
            import net.minecraft.world.item.alchemy.PotionContents;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;

            public class SampleServerFixes extends Mob {
                @Override
                public boolean canHoldItem(ItemStack s) { return true; }

                @Override
                public boolean canTakeItem(ItemStack s) { return super.canTakeItem(s); }

                public float checkAll(Level level, BlockState state, BlockPos pos) {
                    boolean show = Block.shouldRenderFace(state, level, pos, Direction.NORTH, pos);
                    return show ? level.getTimeOfDay(0.5F) : 0.0F;
                }

                public static class PotionItem extends Item {
                    @Override
                    public void appendHoverText(ItemStack stack, TooltipContext ctx, List<Component> tooltip, TooltipFlag flag) {
                        new PotionContents().addPotionTooltip(tooltip::add, 1.0F, 20.0F);
                    }
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val text = project.resolve("src/main/java/com/example/SampleServerFixes.java").readText()
        assertEquals(1, Regex("public boolean canHoldItem\\(ItemStack").findAll(text).count(), text)
        assertTrue(text.contains("public boolean canTakeItem(ItemStack s) {"), text)
        assertFalse(text.contains("@Override\n    public boolean canTakeItem"), text)
        assertTrue(text.contains("super.canHoldItem(s)"), text)
        assertTrue(text.contains("LegacyServerCompat.shouldRenderFace(state, level, pos, Direction.NORTH, pos)"), text)
        assertTrue(text.contains("LegacyServerCompat.getTimeOfDay(level, 0.5F)"), text)
        assertTrue(text.contains("PotionContents.addPotionTooltip(new PotionContents().getAllEffects(), tooltip, 1.0F, 20.0F)"), text)
    }

    @Test
    fun `migrates multi-helper BlockAndTintGetter models, leading-guard multi-stage RenderLevelStageEvent, getSkyColor camera pos, setShader ref, and SilverfishModel`() {
        val (project, api) = setupProject("p2r69-client")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
        put(api, "net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { NORTH; }")
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")
        put(api, "net/minecraft/world/level/BlockAndTintGetter.java", "package net.minecraft.world.level; public interface BlockAndTintGetter {}")
        put(api, "net/neoforged/neoforge/client/model/data/ModelData.java", "package net.neoforged.neoforge.client.model.data; public class ModelData {}")
        put(api, "net/minecraft/client/resources/model/BakedModel.java", "package net.minecraft.client.resources.model; public interface BakedModel {}")
        put(api, "net/neoforged/neoforge/client/model/IDynamicBakedModel.java", """
            package net.neoforged.neoforge.client.model;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockAndTintGetter;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.client.model.data.ModelData;
            public interface IDynamicBakedModel extends net.minecraft.client.resources.model.BakedModel {
                default ModelData getModelData(BlockAndTintGetter level, BlockPos pos, BlockState state, ModelData data) { return data; }
            }
        """)
        put(api, "net/minecraft/world/phys/Vec3.java", "package net.minecraft.world.phys; public class Vec3 {}")
        put(api, "net/minecraft/client/Camera.java", "package net.minecraft.client; import net.minecraft.world.phys.Vec3; public class Camera { public Vec3 getPosition() { return null; } }")
        put(api, "net/minecraft/client/multiplayer/ClientLevel.java", "package net.minecraft.client.multiplayer; import net.minecraft.world.phys.Vec3; public class ClientLevel { public Vec3 getSkyColor(Vec3 pos, float pt) { return pos; } }")
        put(api, "net/minecraft/client/Minecraft.java", "package net.minecraft.client; public class Minecraft { public net.minecraft.client.multiplayer.ClientLevel level; public static Minecraft getInstance() { return null; } }")
        put(api, "com/mojang/blaze3d/systems/RenderSystem.java", "package com.mojang.blaze3d.systems; import java.util.function.Supplier; public class RenderSystem { public static void setShader(Supplier<Object> s) {} }")
        put(api, "net/neoforged/bus/api/SubscribeEvent.java", "package net.neoforged.bus.api; public @interface SubscribeEvent {}")
        put(api, "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RenderLevelStageEvent {
                public static class Stage {
                    public static final Stage AFTER_PARTICLES = new Stage();
                    public static final Stage AFTER_WEATHER = new Stage();
                }
                public Stage getStage() { return Stage.AFTER_PARTICLES; }
                public net.minecraft.client.Camera getCamera() { return null; }
            }
        """)
        put(api, "net/minecraft/client/model/geom/ModelPart.java", "package net.minecraft.client.model.geom; public class ModelPart {}")
        put(api, "net/minecraft/client/model/geom/ModelLayerLocation.java", "package net.minecraft.client.model.geom; public class ModelLayerLocation {}")
        put(api, "net/minecraft/client/model/geom/ModelLayers.java", "package net.minecraft.client.model.geom; public class ModelLayers { public static final ModelLayerLocation SILVERFISH = null; }")
        put(api, "net/minecraft/client/renderer/entity/EntityRendererProvider.java", "package net.minecraft.client.renderer.entity; public interface EntityRendererProvider<T> { class Context { public net.minecraft.client.model.geom.ModelPart bakeLayer(net.minecraft.client.model.geom.ModelLayerLocation l) { return null; } } }")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity {}")
        put(api, "net/minecraft/client/model/SilverfishModel.java", "package net.minecraft.client.model; public class SilverfishModel<T extends net.minecraft.world.entity.Entity> { public SilverfishModel(net.minecraft.client.model.geom.ModelPart p) {} }")

        put(project, "src/main/java/com/example/SampleModelHelpers.java", """
            package com.example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockAndTintGetter;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.client.model.IDynamicBakedModel;
            import net.neoforged.neoforge.client.model.data.ModelData;

            public class SampleModelHelpers implements IDynamicBakedModel {
                @Override
                public ModelData getModelData(BlockAndTintGetter getter, BlockPos pos, BlockState state, ModelData data) {
                    shouldConnectSide(getter, pos);
                    isCornerPresent(getter, pos);
                    return data;
                }
                private boolean shouldConnectSide(BlockAndTintGetter getter, BlockPos pos) { return true; }
                private boolean isCornerPresent(BlockAndTintGetter getter, BlockPos pos) { return false; }
                public record Holder(BlockAndTintGetter getter, BlockPos pos) {}
            }
        """)
        put(project, "src/main/java/com/example/SampleRenderAndModel.java", """
            package com.example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.Camera;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.model.SilverfishModel;
            import net.minecraft.client.model.geom.ModelLayers;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.phys.Vec3;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

            public class SampleRenderAndModel {
                private Object getSelf() { return this; }
                public SilverfishModel<Entity> makeModel(EntityRendererProvider.Context ctx) {
                    return new SilverfishModel<>(ctx.bakeLayer(ModelLayers.SILVERFISH));
                }
                public Vec3 sky(ClientLevel level, Camera camera, float pt) {
                    RenderSystem.setShader(this::getSelf);
                    return level.getSkyColor(camera.getPosition(), pt);
                }
                @SubscribeEvent
                public static void onRender(RenderLevelStageEvent event) {
                    if (Minecraft.getInstance().level == null) return;
                    if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
                        event.getCamera();
                    } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_WEATHER && true) {
                        event.getCamera();
                    }
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val modelText = project.resolve("src/main/java/com/example/SampleModelHelpers.java").readText()
        assertFalse(modelText.contains("net.minecraft.world.level.BlockAndTintGetter"), modelText)
        assertEquals(4, Regex("net\\.minecraft\\.client\\.renderer\\.block\\.BlockAndTintGetter").findAll(modelText).count(), modelText)

        val renderText = project.resolve("src/main/java/com/example/SampleRenderAndModel.java").readText()
        assertTrue(renderText.contains("LegacySilverfishModel<Entity>"), renderText)
        assertTrue(renderText.contains("LegacySilverfishModel.createBodyLayer().bakeRoot()"), renderText)
        assertFalse(renderText.contains("ModelLayers.SILVERFISH"), renderText)
        assertTrue(renderText.contains("camera.position()"), renderText)
        assertFalse(renderText.contains("RenderSystem.setShader"), renderText)
        assertTrue(renderText.contains("LegacyShaderInstance.setCurrent(this::getSelf)"), renderText)
        assertTrue(renderText.contains("modporter\$onRender_AfterTranslucentParticles"), renderText)
        assertTrue(renderText.contains("modporter\$onRender_AfterWeather"), renderText)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/client/entity/LegacySilverfishModel.java").exists())
    }

    @Test
    fun `preserves registry setId when migrating BannerPatternItem registration`() {
        val (project, api) = setupProject("banner-pattern")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = null; public static final Object BANNER_PATTERN = null; }")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item {
                public Item(Properties p) {}
                public static class Properties {
                    public Properties stacksTo(int max) { return this; }
                }
            }
        """)
        put(api, "net/minecraft/world/item/BannerPatternItem.java", """
            package net.minecraft.world.item;
            public class BannerPatternItem extends Item {
                public BannerPatternItem(net.minecraft.tags.TagKey<?> tag, Properties p) { super(p); }
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            import java.util.function.Supplier;
            public class DeferredRegister<T> {
                public static <B> DeferredRegister<B> create(Object reg, String modid) { return null; }
                public <I extends T> Object register(String name, Supplier<I> sup) { return null; }
            }
        """)
        put(project, "src/main/java/com/example/SampleBannerItems.java", """
            package com.example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.BannerPatternItem;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredRegister;

            public class SampleBannerItems {
                public static final TagKey<Object> TAG = null;
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, "examplemod");
                public static final Object PATTERN = ITEMS.register("foo", () -> new BannerPatternItem(TAG, new Item.Properties().stacksTo(1)));
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val text = project.resolve("src/main/java/com/example/SampleBannerItems.java").readText()
        assertTrue(text.contains(".delayedComponent(net.minecraft.core.component.DataComponents.PROVIDES_BANNER_PATTERNS,"), text)
        assertTrue(text.contains(".setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM,"), text)
        assertFalse(text.contains("useItemDescriptionPrefix"), text)
    }

    @Test
    fun `bridges datapack lookup provider for providers registered before DatapackBuiltinEntriesProvider`() {
        val (project, api) = setupProject("datapack-bridge")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/minecraft/data/PackOutput.java", "package net.minecraft.data; public class PackOutput {}")
        put(api, "net/minecraft/data/DataProvider.java", "package net.minecraft.data; public interface DataProvider {}")
        put(api, "net/minecraft/data/DataGenerator.java", """
            package net.minecraft.data;
            public class DataGenerator {
                public PackOutput getPackOutput() { return new PackOutput(); }
                public <T extends DataProvider> void addProvider(boolean run, T provider) {}
            }
        """)
        put(api, "net/neoforged/neoforge/data/event/GatherDataEvent.java", """
            package net.neoforged.neoforge.data.event;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.DataGenerator;
            public class GatherDataEvent {
                public DataGenerator getGenerator() { return null; }
                public CompletableFuture<HolderLookup.Provider> getLookupProvider() { return null; }
            }
        """)
        put(api, "net/neoforged/neoforge/common/data/DatapackBuiltinEntriesProvider.java", """
            package net.neoforged.neoforge.common.data;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.DataProvider;
            import net.minecraft.data.PackOutput;
            public class DatapackBuiltinEntriesProvider implements DataProvider {
                public DatapackBuiltinEntriesProvider(PackOutput output, CompletableFuture<HolderLookup.Provider> provider) {}
                public CompletableFuture<HolderLookup.Provider> getRegistryProvider() { return null; }
            }
        """)
        put(project, "src/main/java/com/example/EarlyProvider.java", """
            package com.example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.DataProvider;
            import net.minecraft.data.PackOutput;
            public class EarlyProvider implements DataProvider {
                public EarlyProvider(PackOutput output, CompletableFuture<HolderLookup.Provider> lookup) {}
            }
        """)
        put(project, "src/main/java/com/example/SampleDatagenBridge.java", """
            package com.example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            import net.neoforged.neoforge.common.data.DatapackBuiltinEntriesProvider;
            import net.neoforged.neoforge.data.event.GatherDataEvent;

            public class SampleDatagenBridge {
                public static class MyDatapackProvider extends DatapackBuiltinEntriesProvider {
                    public MyDatapackProvider(PackOutput output, CompletableFuture<HolderLookup.Provider> provider) {
                        super(output, provider);
                    }
                }
                public static void gatherData(GatherDataEvent event) {
                    DataGenerator generator = event.getGenerator();
                    PackOutput output = generator.getPackOutput();
                    CompletableFuture<HolderLookup.Provider> provider = event.getLookupProvider();
                    generator.addProvider(true, new EarlyProvider(output, provider));
                    DatapackBuiltinEntriesProvider dp = new MyDatapackProvider(output, provider);
                    generator.addProvider(true, dp);
                }
                public static void gatherInline(GatherDataEvent event) {
                    DataGenerator generator = event.getGenerator();
                    PackOutput output = generator.getPackOutput();
                    CompletableFuture<HolderLookup.Provider> provider = event.getLookupProvider();
                    generator.addProvider(true, new MyDatapackProvider(output, provider));
                    generator.addProvider(true, new EarlyProvider(output, provider));
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val text = project.resolve("src/main/java/com/example/SampleDatagenBridge.java").readText()
        assertTrue(text.contains("CompletableFuture<net.minecraft.core.HolderLookup.Provider> modporterDatapackLookup = new java.util.concurrent.CompletableFuture<>();"), text)
        assertTrue(text.contains("new EarlyProvider(output, modporterDatapackLookup)"), text)
        assertTrue(text.contains("new MyDatapackProvider(output, provider)"), text)
        assertTrue(text.contains("dp.getRegistryProvider().whenComplete("), text)
        assertTrue(text.contains("modporterDatapackLookup.complete(modporterProvider)"), text)
        assertTrue(text.contains("var modporterDatapackEntries = new MyDatapackProvider(output, provider);"), text)
        assertTrue(text.contains("generator.addProvider(true, modporterDatapackEntries);"), text)
        assertTrue(text.contains("var modporterDatapackLookup = modporterDatapackEntries.getRegistryProvider();"), text)
        assertTrue(text.contains("generator.addProvider(true, new EarlyProvider(output, modporterDatapackLookup));"), text)
    }

    @Test
    fun `rewrites ItemStack allocations reachable from BootstrapContext via LegacyDatagenDefaults fallback`() {
        val (project, api) = setupProject("bootstrap-stacks")
        put(api, "net/minecraft/data/worldgen/BootstrapContext.java", "package net.minecraft.data.worldgen; public interface BootstrapContext<T> {}")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/Items.java", "package net.minecraft.world.item; public class Items { public static final Item WRITTEN_BOOK = new Item(); }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public ItemStack(Item item) {} }")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/neoforged/neoforge/data/event/GatherDataEvent.java", """
            package net.neoforged.neoforge.data.event;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            public class GatherDataEvent {
                public CompletableFuture<HolderLookup.Provider> getLookupProvider() { return null; }
            }
        """)
        put(project, "src/main/java/com/example/SampleBootstrap.java", """
            package com.example;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;

            public class SampleBootstrap {
                public static ItemStack makeBook() {
                    return new ItemStack(Items.WRITTEN_BOOK);
                }
                public static void bootstrap(BootstrapContext<Object> ctx) {
                    makeBook();
                }
            }
        """)
        put(project, "src/main/java/com/example/SampleGatherData.java", """
            package com.example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.neoforged.neoforge.data.event.GatherDataEvent;

            public class SampleGatherData {
                public static void gatherData(GatherDataEvent event) {
                    CompletableFuture<HolderLookup.Provider> provider = event.getLookupProvider();
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val text = project.resolve("src/main/java/com/example/SampleBootstrap.java").readText()
        assertTrue(text.contains("public static ItemStack makeBook() {"), text)
        assertTrue(text.contains("LegacyDatagenDefaults.stack(Items.WRITTEN_BOOK, 1)"), text)
        val gatherText = project.resolve("src/main/java/com/example/SampleGatherData.java").readText()
        assertTrue(gatherText.contains("com.modporter.generated.examplemod.v2612.datagen.LegacyDatagenDefaults.registerFallback(provider);"), gatherText)
        val defaults = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/datagen/LegacyDatagenDefaults.java")
        assertTrue(defaults.exists())
        val defaultsText = defaults.readText()
        assertTrue(defaultsText.contains("VanillaRegistries.createLookup()"), defaultsText)
        assertTrue(defaultsText.contains("public static void registerFallback("), defaultsText)
        assertTrue(defaultsText.contains("if (original.isEmpty()) return Optional.of(tags.getOrThrow(key));"), defaultsText)
    }

    @Test
    fun `rewrites ItemStack allocations reachable through overloaded unqualified bootstrap helper with pattern instanceof`() {
        val (project, api) = setupProject("bootstrap-overloaded-stacks")
        put(api, "net/minecraft/data/worldgen/BootstrapContext.java", "package net.minecraft.data.worldgen; public interface BootstrapContext<T> {}")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public ItemStack(net.minecraft.world.level.ItemLike item) {} }")
        put(project, "src/main/java/com/example/MyHolder.java", """
            package com.example;
            public class MyHolder<R, T extends R> {
                public Object get() { return null; }
            }
        """)
        put(project, "src/main/java/com/example/MySubHolder.java", """
            package com.example;
            public class MySubHolder<T> extends MyHolder<Object, T> {}
        """)
        put(project, "src/main/java/com/example/SampleRestrictions.java", """
            package com.example;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.ItemLike;

            public class SampleRestrictions {
                public static final MySubHolder<Object> HOLDER = new MySubHolder<>();
                public static void bootstrap(BootstrapContext<Object> ctx) {
                    asStack(HOLDER);
                }
                public static ItemStack asStack(MyHolder<?, ?> item) {
                    return asStack(item.get() instanceof ItemLike itemLike ? itemLike : null);
                }
                public static ItemStack asStack(ItemLike itemLike) {
                    return new ItemStack(itemLike);
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val text = project.resolve("src/main/java/com/example/SampleRestrictions.java").readText()
        assertTrue(text.contains("LegacyDatagenDefaults.stack(itemLike, 1)"), text)
    }

    @Test
    fun `emits LegacyStateHolderPropertyMixin when project creates block state properties`() {
        val (project, api) = setupProject("stateholder-equal-property")
        put(api, "net/minecraft/world/level/block/state/properties/BooleanProperty.java", """
            package net.minecraft.world.level.block.state.properties;
            public class BooleanProperty {
                public static BooleanProperty create(String name) { return null; }
            }
        """)
        put(project, "src/main/java/com/example/SampleBlock.java", """
            package com.example;
            import net.minecraft.world.level.block.state.properties.BooleanProperty;

            public class SampleBlock {
                public static final BooleanProperty LIT = BooleanProperty.create("lit");
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val mixinFile = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/mixin/LegacyStateHolderPropertyMixin.java")
        assertTrue(mixinFile.exists())
        val mixinText = mixinFile.readText()
        assertTrue(mixinText.contains("@Mixin(StateHolder.class)"), mixinText)
        assertTrue(mixinText.contains("valueIndex(Lnet/minecraft/world/level/block/state/properties/Property;)I"), mixinText)
        assertTrue(mixinText.contains("this.propertyKeys[i].equals(property)"), mixinText)
    }

    @Test
    fun `emits LegacyGeneratedResources VALIDATE_EXISTING matching --validate flag`() {
        val (projectNoValidate, api) = setupProject("datagen-no-validate")
        put(api, "net/minecraft/server/packs/PackType.java", "package net.minecraft.server.packs; public enum PackType { CLIENT_RESOURCES, SERVER_DATA }")
        put(api, "net/neoforged/neoforge/common/data/ExistingFileHelper.java", """
            package net.neoforged.neoforge.common.data;
            import net.minecraft.server.packs.PackType;
            public class ExistingFileHelper {
                public interface IResourceType {}
                public static class ResourceType implements IResourceType {
                    public ResourceType(PackType type, String suffix, String prefix) {}
                }
            }
        """)
        put(projectNoValidate, "build.gradle", "neoForge { runs { data { programArguments.addAll '--all' } } }")
        put(projectNoValidate, "src/main/java/com/example/SampleExisting.java", """
            package com.example;
            import net.minecraft.server.packs.PackType;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            public class SampleExisting {
                public static final ExistingFileHelper.IResourceType TYPE = new ExistingFileHelper.ResourceType(PackType.SERVER_DATA, ".json", "custom");
            }
        """)
        val res1 = run(projectNoValidate, api)
        assertTrue(res1.errors.isEmpty(), "Unexpected errors: ${res1.errors}")
        val gen1 = projectNoValidate.resolve("src/main/java/com/modporter/generated/examplemod/v2612/datagen/LegacyGeneratedResources.java").readText()
        assertTrue(gen1.contains("VALIDATE_EXISTING = false;"), gen1)
        assertTrue(gen1.contains("resolveTexture("), gen1)
        assertTrue(gen1.contains("if (type == PackType.SERVER_DATA) return existsServerData("), gen1)

        val (projectValidate, _) = setupProject("datagen-validate")
        put(projectValidate, "build.gradle", "neoForge { runs { data { programArguments.addAll '--all', '--validate' } } }")
        put(projectValidate, "src/main/java/com/example/SampleExisting.java", """
            package com.example;
            import net.minecraft.server.packs.PackType;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            public class SampleExisting {
                public static final ExistingFileHelper.IResourceType TYPE = new ExistingFileHelper.ResourceType(PackType.SERVER_DATA, ".json", "custom");
            }
        """)
        val res2 = run(projectValidate, api)
        assertTrue(res2.errors.isEmpty(), "Unexpected errors: ${res2.errors}")
        val gen2 = projectValidate.resolve("src/main/java/com/modporter/generated/examplemod/v2612/datagen/LegacyGeneratedResources.java").readText()
        assertTrue(gen2.contains("VALIDATE_EXISTING = true;"), gen2)
    }

    @Test
    fun `BlockModelBuilder legacyJson serializes inline elements for composite children`() {
        val (project, api) = setupProject("composite-inline-elements")
        put(api, "net/minecraft/data/PackOutput.java", "package net.minecraft.data; public class PackOutput {}")
        put(api, "net/neoforged/neoforge/common/data/ExistingFileHelper.java", "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}")
        put(api, "net/neoforged/neoforge/client/model/generators/BlockStateProvider.java", """
            package net.neoforged.neoforge.client.model.generators;
            import net.minecraft.data.PackOutput;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            public abstract class BlockStateProvider {
                public BlockStateProvider(PackOutput output, String modid, ExistingFileHelper helper) {}
            }
        """)
        put(project, "src/main/java/com/example/SampleStates.java", """
            package com.example;
            import net.minecraft.data.PackOutput;
            import net.neoforged.neoforge.client.model.generators.BlockStateProvider;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            public class SampleStates extends BlockStateProvider {
                public SampleStates(PackOutput o, ExistingFileHelper h) { super(o, "examplemod", h); }
            }
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val builderText = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/datagen/BlockModelBuilder.java").readText()
        assertTrue(builderText.contains("root.add(\"elements\", array);"), builderText)
        assertFalse(builderText.contains("has inline elements, which have no 1.21.1 element form here"), builderText)
        assertFalse(builderText.contains("draws non-opaque texture"), builderText)
        assertTrue(builderText.contains("case \"minecraft:solid\" ->"), builderText)
    }

    @Test
    fun `registers static and generated banner patterns and enchantments into LegacyDatagenRegistries and preserves JSON`() {
        val (project, api) = setupProject("static-datapack-registries")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/neoforged/neoforge/data/event/GatherDataEvent.java", """
            package net.neoforged.neoforge.data.event;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            public class GatherDataEvent {
                public CompletableFuture<HolderLookup.Provider> getLookupProvider() { return null; }
            }
        """)
        put(project, "src/main/java/com/example/SampleDataGen.java", """
            package com.example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            public class SampleDataGen {
                public static void gather(GatherDataEvent event) {
                    CompletableFuture<HolderLookup.Provider> provider = event.getLookupProvider();
                }
            }
        """)
        val bannerJson = """{"asset_id":"examplemod:crest","translation_key":"block.minecraft.banner.examplemod.crest"}"""
        val enchantJson = """{"weight":1,"max_level":3,"min_cost":{"base":5,"per_level_above_first":9},"max_cost":{"base":20,"per_level_above_first":9},"anvil_cost":8,"slots":["armor"]}"""
        put(project, "src/generated/resources/data/examplemod/banner_pattern/crest.json", bannerJson)
        put(project, "src/generated/resources/data/examplemod/enchantment/frost.json", enchantJson)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val registries = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/datagen/LegacyDatagenRegistries.java").readText()
        assertTrue(registries.contains("Registries.BANNER_PATTERN, LegacyDatagenRegistries::bootstrapBannerPatterns"), registries)
        assertTrue(registries.contains("Registries.ENCHANTMENT, LegacyDatagenRegistries::bootstrapEnchantments"), registries)
        assertTrue(registries.contains("\"examplemod:crest\""), registries)
        assertTrue(registries.contains("\"examplemod:frost\""), registries)
        val preservedBanner = project.resolve("src/main/resources/data/examplemod/banner_pattern/crest.json")
        val preservedEnchant = project.resolve("src/main/resources/data/examplemod/enchantment/frost.json")
        assertTrue(preservedBanner.exists() && preservedBanner.readText() == bannerJson)
        assertTrue(preservedEnchant.exists() && preservedEnchant.readText() == enchantJson)
        assertFalse(project.resolve("src/generated/resources/data/examplemod/banner_pattern/crest.json").exists())
        assertFalse(project.resolve("src/generated/resources/data/examplemod/enchantment/frost.json").exists())
    }

    @Test
    fun `filters EntityLootSubProvider getKnownEntityTypes to preserve 1_21_1 MobCategory eligibility`() {
        val (project, api) = setupProject("entity-loot-known-types")
        put(api, "net/minecraft/world/entity/MobCategory.java", """
            package net.minecraft.world.entity;
            public enum MobCategory { MONSTER, CREATURE, MISC }
        """)
        put(api, "net/minecraft/world/entity/EntityType.java", """
            package net.minecraft.world.entity;
            public class EntityType<T> {
                public static final EntityType<?> PLAYER = new EntityType<>();
                public static final EntityType<?> ARMOR_STAND = new EntityType<>();
                public static final EntityType<?> IRON_GOLEM = new EntityType<>();
                public static final EntityType<?> SNOW_GOLEM = new EntityType<>();
                public static final EntityType<?> VILLAGER = new EntityType<>();
                public MobCategory getCategory() { return MobCategory.MISC; }
            }
        """)
        put(api, "net/minecraft/data/loot/EntityLootSubProvider.java", """
            package net.minecraft.data.loot;
            import java.util.stream.Stream;
            import net.minecraft.world.entity.EntityType;
            public abstract class EntityLootSubProvider {
                protected Stream<EntityType<?>> getKnownEntityTypes() { return Stream.empty(); }
            }
        """)
        put(project, "src/main/java/com/example/SampleEntityLoot.java", """
            package com.example;
            import java.util.stream.Stream;
            import net.minecraft.data.loot.EntityLootSubProvider;
            import net.minecraft.world.entity.EntityType;
            public class SampleEntityLoot extends EntityLootSubProvider {
                static final EntityType<String> FIRST = new EntityType<>();
                static final EntityType<String> SECOND = new EntityType<>();

                @Override
                protected Stream<EntityType<?>> getKnownEntityTypes() {
                    if (Boolean.getBoolean("empty")) return Stream.empty();
                    return Stream.of(FIRST, SECOND);
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val rewritten = project.resolve("src/main/java/com/example/SampleEntityLoot.java").readText()
        assertTrue(rewritten.contains("Stream.<net.minecraft.world.entity.EntityType<?>>empty()"), rewritten)
        assertTrue(rewritten.contains("Stream.<net.minecraft.world.entity.EntityType<?>>of(FIRST, SECOND)"), rewritten)
        assertTrue(rewritten.contains(".filter("), rewritten)
        assertTrue(rewritten.contains("net.minecraft.world.entity.MobCategory.MISC"), rewritten)
        assertTrue(rewritten.contains("net.minecraft.world.entity.EntityType.PLAYER"), rewritten)
        assertTrue(rewritten.contains("net.minecraft.world.entity.EntityType.ARMOR_STAND"), rewritten)
        assertTrue(rewritten.contains("net.minecraft.world.entity.EntityType.IRON_GOLEM"), rewritten)
        assertTrue(rewritten.contains("net.minecraft.world.entity.EntityType.SNOW_GOLEM"), rewritten)
        assertTrue(rewritten.contains("net.minecraft.world.entity.EntityType.VILLAGER"), rewritten)
    }

    @Test
    fun `emits LegacyEmptyIngredient alongside LegacyRecipeCompat and avoids empty Ingredient_of`() {
        val (project, api) = setupProject("legacy-recipe-compat-empty")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            public class Ingredient {
                public ItemStack[] getItems() { return new ItemStack[0]; }
            }
        """)
        put(project, "src/main/java/com/example/SampleRecipeHelper.java", """
            package com.example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            public class SampleRecipeHelper {
                public static ItemStack[] items(Ingredient ingredient) {
                    return ingredient.getItems();
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val compat = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/recipes/LegacyRecipeCompat.java")
        val empty = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/recipes/LegacyEmptyIngredient.java")
        val defaults = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/datagen/LegacyDatagenDefaults.java")
        assertTrue(compat.exists(), "Expected LegacyRecipeCompat.java to be emitted")
        assertTrue(empty.exists(), "Expected LegacyEmptyIngredient.java to be emitted alongside LegacyRecipeCompat.java")
        assertTrue(defaults.exists(), "Expected LegacyDatagenDefaults.java to be emitted alongside LegacyRecipeCompat.java")
        val compatText = compat.readText()
        assertFalse(compatText.contains("Ingredient.of(Stream.<Item>empty())"), compatText)
        assertFalse(compatText.contains("@DATAGEN_PACKAGE@"), compatText)
        assertTrue(compatText.contains("LegacyEmptyIngredient.EMPTY"), compatText)
        assertTrue(compatText.contains("LegacyEmptyIngredient.isEmpty("), compatText)
        assertTrue(compatText.contains("ref.areComponentsBound()"), compatText)
        assertTrue(compatText.contains("com.modporter.generated.examplemod.v2612.datagen.LegacyDatagenDefaults.stack(holder, 1)"), compatText)
    }

    @Test
    fun `migrates ShapedRecipe subclass super new ItemStack without allocating eager ItemStack`() {
        val (project, api) = setupProject("shaped-recipe-super-air-stack")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}")
        put(api, "net/minecraft/world/item/Items.java", "package net.minecraft.world.item; public class Items { public static final Item AIR = new Item(); }")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            import net.minecraft.world.level.ItemLike;
            public class ItemStack {
                public ItemStack(ItemLike item) {}
                public ItemStack(ItemLike item, int count) {}
            }
        """)
        put(api, "net/minecraft/world/item/crafting/CraftingBookCategory.java", "package net.minecraft.world.item.crafting; public enum CraftingBookCategory { MISC }")
        put(api, "net/minecraft/world/item/crafting/ShapedRecipePattern.java", "package net.minecraft.world.item.crafting; public class ShapedRecipePattern {}")
        put(api, "net/minecraft/world/item/crafting/ShapedRecipe.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            public class ShapedRecipe {
                public ShapedRecipe(String group, CraftingBookCategory cat, ShapedRecipePattern pattern, ItemStack result) {}
            }
        """)
        put(project, "src/main/java/com/example/SampleShapedRecipe.java", """
            package com.example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.crafting.CraftingBookCategory;
            import net.minecraft.world.item.crafting.ShapedRecipe;
            import net.minecraft.world.item.crafting.ShapedRecipePattern;
            public class SampleShapedRecipe extends ShapedRecipe {
                public SampleShapedRecipe(ShapedRecipePattern pattern, int count) {
                    super("g", CraftingBookCategory.MISC, pattern, new ItemStack(Items.AIR, count));
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val recipeText = project.resolve("src/main/java/com/example/SampleShapedRecipe.java").readText()
        assertTrue(recipeText.contains("LegacyRecipeCompat.stackTemplateOrPlaceholder(Items.AIR, count)"), recipeText)
        assertFalse(recipeText.contains("new ItemStack(Items.AIR"), recipeText)
        val compatText = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/recipes/LegacyRecipeCompat.java").readText()
        assertTrue(compatText.contains("stackTemplateOrPlaceholder(ItemLike "), compatText)
        assertTrue(compatText.contains("stackTemplateOrPlaceholder(Holder<Item> "), compatText)
    }

    @Test
    fun `rewrites Item getDefaultInstance in RecipeProvider datagen via LegacyDatagenDefaults`() {
        val (project, api) = setupProject("datagen-get-default-instance")
        put(api, "net/minecraft/data/PackOutput.java", "package net.minecraft.data; public class PackOutput {}")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public int getMaxDamage() { return 0; } }")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item { public ItemStack getDefaultInstance() { return new ItemStack(); } }")
        put(api, "net/minecraft/data/recipes/RecipeProvider.java", """
            package net.minecraft.data.recipes;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            public class RecipeProvider {
                public RecipeProvider(PackOutput output, CompletableFuture<HolderLookup.Provider> registries) {}
                protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) {}
            }
        """)
        put(api, "net/minecraft/data/recipes/RecipeOutput.java", "package net.minecraft.data.recipes; public interface RecipeOutput {}")
        put(project, "src/main/java/com/example/SampleRecipeHelper.java", """
            package com.example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.data.recipes.RecipeProvider;
            import net.minecraft.world.item.Item;
            public abstract class SampleRecipeHelper extends RecipeProvider {
                public SampleRecipeHelper(PackOutput o, CompletableFuture<HolderLookup.Provider> r) { super(o, r); }
                public int maxDamageOf(Item item) {
                    return item.getDefaultInstance().getMaxDamage();
                }
                @Override
                protected void buildRecipes(RecipeOutput output) {
                    maxDamageOf(null);
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val rewritten = project.resolve("src/main/java/com/example/SampleRecipeHelper.java").readText()
        assertTrue(rewritten.contains("LegacyDatagenDefaults.defaultInstance(this.registries, item)"), rewritten)
        val defaults = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/datagen/LegacyDatagenDefaults.java")
        assertTrue(defaults.exists(), "Expected LegacyDatagenDefaults.java to be emitted")
        assertTrue(defaults.readText().contains("public static ItemStack defaultInstance(HolderLookup.Provider registries, Item item)"), defaults.readText())
    }

    @Test
    fun `isolates ModList isLoaded lambda helpers out of EventBusSubscriber classes`() {
        val (project, api) = setupProject("optional-subscriber-isolation")
        put(api, "net/neoforged/fml/common/EventBusSubscriber.java", """
            package net.neoforged.fml.common;
            public @interface EventBusSubscriber { String modid() default ""; }
        """)
        put(api, "net/neoforged/fml/ModList.java", """
            package net.neoforged.fml;
            public class ModList {
                public static ModList get() { return new ModList(); }
                public boolean isLoaded(String modid) { return false; }
            }
        """)
        put(project, "src/main/java/com/example/SampleEvents.java", """
            package com.example;
            import java.util.Optional;
            import net.neoforged.fml.ModList;
            import net.neoforged.fml.common.EventBusSubscriber;
            @EventBusSubscriber(modid = "examplemod")
            public class SampleEvents {
                private static boolean checkOptional(String s) {
                    if (ModList.get().isLoaded("opt")) {
                        return Optional.of(s).map(v -> v.isEmpty()).orElse(false);
                    }
                    return false;
                }
                private static int normalHelper() {
                    return 42;
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val rewritten = project.resolve("src/main/java/com/example/SampleEvents.java").readText()
        assertTrue(rewritten.contains("private static final class ModporterOptionalSubscribers"), rewritten)
        assertTrue(rewritten.contains("return ModporterOptionalSubscribers.modporter\$opt\$0(s);"), rewritten)
        val holderSection = rewritten.substringAfter("class ModporterOptionalSubscribers")
        assertTrue(holderSection.contains("v -> v.isEmpty()"), holderSection)
        assertFalse(rewritten.substringBefore("class ModporterOptionalSubscribers").contains("v -> v.isEmpty()"), rewritten)
        assertTrue(rewritten.contains("return 42;"), rewritten)
    }

    @Test
    fun `rewrites RecordCodecBuilder ItemStack CODEC fields on nested and factory records to ItemStackTemplate`() {
        val (project, api) = setupProject("datapack-record-itemstack-codec")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public static final ItemStack EMPTY = new ItemStack();
                public static final Object CODEC = new Object();
                public boolean isEmpty() { return this == EMPTY; }
            }
        """)
        put(api, "net/minecraft/world/item/ItemStackTemplate.java", """
            package net.minecraft.world.item;
            public final class ItemStackTemplate {
                public static final Object CODEC = new Object();
                public static ItemStackTemplate fromNonEmptyStack(ItemStack stack) { return new ItemStackTemplate(); }
                public ItemStack create() { return ItemStack.EMPTY; }
            }
        """)
        put(api, "com/mojang/serialization/MapCodec.java", "package com.mojang.serialization; public interface MapCodec<T> {}")
        put(api, "com/mojang/serialization/codecs/RecordCodecBuilder.java", """
            package com.mojang.serialization.codecs;
            import java.util.function.Function;
            public final class RecordCodecBuilder<T> {
                public static <T> com.mojang.serialization.MapCodec<T> mapCodec(Function<Object, Object> fn) { return null; }
            }
        """)
        put(project, "src/main/java/com/example/ContainerInterface.java", """
            package com.example;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.ItemStack;
            public interface ContainerInterface {
                record HintRecord(ItemStack hintItem, String mob) {
                    public static final MapCodec<HintRecord> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                        ItemStack.CODEC.fieldOf("hint_item").forGetter(HintRecord::hintItem),
                        null
                    ).apply(i, HintRecord::new));
                }
            }
        """)
        put(project, "src/main/java/com/example/RestrictionRecord.java", """
            package com.example;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import java.util.Optional;
            import javax.annotation.Nullable;
            import net.minecraft.world.item.ItemStack;
            public record RestrictionRecord(String name, @Nullable ItemStack toast) {
                public static final MapCodec<RestrictionRecord> CODEC = RecordCodecBuilder.<RestrictionRecord>mapCodec(b -> b.group(
                    null,
                    ItemStack.CODEC.optionalFieldOf("toast").forGetter((r) -> Optional.ofNullable(r.toast()))
                ).apply(b, RestrictionRecord::create));
                private static RestrictionRecord create(String name, Optional<ItemStack> toast) {
                    return new RestrictionRecord(name, toast.orElse(null));
                }
            }
        """)
        put(project, "src/main/java/com/example/CallerSite.java", """
            package com.example;
            import net.minecraft.world.item.ItemStack;
            public class CallerSite {
                public static RestrictionRecord makeNull() { return new RestrictionRecord("n", null); }
                public static RestrictionRecord makeStack(ItemStack s) { return new RestrictionRecord("s", s); }
                public static ItemStack readHint(ContainerInterface.HintRecord r) { return r.hintItem(); }
            }
        """)
        put(project, "src/main/java/com/example/GuardedRecord.java", """
            package com.example;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.ItemStack;
            public record GuardedRecord(ItemStack dropStack) {
                public static final MapCodec<GuardedRecord> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                    ItemStack.CODEC.fieldOf("drop").forGetter(GuardedRecord::dropStack)
                ).apply(i, GuardedRecord::new));
                @Override public ItemStack dropStack() { return dropStack; }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val hintText = project.resolve("src/main/java/com/example/ContainerInterface.java").readText()
        assertTrue(hintText.contains("record HintRecord(net.minecraft.world.item.ItemStackTemplate hintItemTemplate, String mob)"), hintText)
        assertTrue(hintText.contains("net.minecraft.world.item.ItemStackTemplate.CODEC.fieldOf(\"hint_item\").forGetter(HintRecord::hintItemTemplate)"), hintText)
        assertTrue(hintText.contains("public HintRecord(ItemStack hintItem, String mob)"), hintText)
        assertTrue(hintText.contains("public net.minecraft.world.item.ItemStack hintItem()"), hintText)

        val restrictionText = project.resolve("src/main/java/com/example/RestrictionRecord.java").readText()
        assertTrue(restrictionText.contains("@Nullable net.minecraft.world.item.ItemStackTemplate toastTemplate"), restrictionText)
        assertTrue(restrictionText.contains("net.minecraft.world.item.ItemStackTemplate.CODEC.optionalFieldOf(\"toast\").forGetter"), restrictionText)
        assertTrue(restrictionText.contains("r.toastTemplate()"), restrictionText)
        assertTrue(restrictionText.contains("java.util.Optional<net.minecraft.world.item.ItemStackTemplate> toast"), restrictionText)
        assertTrue(Regex("@Nullable\\s+public net\\.minecraft\\.world\\.item\\.ItemStack toast\\(\\)").containsMatchIn(restrictionText), restrictionText)

        val callerText = project.resolve("src/main/java/com/example/CallerSite.java").readText()
        assertTrue(callerText.contains("new RestrictionRecord(\"n\", ((net.minecraft.world.item.ItemStack) null))"), callerText)

        val guardedText = project.resolve("src/main/java/com/example/GuardedRecord.java").readText()
        assertTrue(guardedText.contains("record GuardedRecord(ItemStack dropStack)"), guardedText)
    }

    @Test
    fun `rewrites composite withAlternative ItemStack codecs including non-air xmap and Codec unit fallback to ItemStackTemplate`() {
        val (project, api) = setupProject("composite-itemstack-codec")
        put(api, "net/minecraft/core/Holder.java", "package net.minecraft.core; public interface Holder<T> {}")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item { public static final Object CODEC = new Object(); }
        """)
        put(api, "net/minecraft/world/item/Items.java", """
            package net.minecraft.world.item;
            public class Items {
                public static final Item BARRIER = new Item();
                public static final Item AIR = new Item();
            }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            import net.minecraft.core.Holder;
            public class ItemStack {
                public static final ItemStack EMPTY = new ItemStack(Items.AIR);
                public static final Object CODEC = new Object();
                public static final Object ITEM_NON_AIR_CODEC = new Object();
                public ItemStack(Item item) {}
                public ItemStack(Holder<Item> holder) {}
                public Holder<Item> getItemHolder() { return null; }
                public Holder<Item> typeHolder() { return null; }
                public boolean isEmpty() { return false; }
            }
        """)
        put(api, "net/minecraft/world/item/ItemStackTemplate.java", """
            package net.minecraft.world.item;
            import net.minecraft.core.Holder;
            public final class ItemStackTemplate {
                public static final Object CODEC = new Object();
                public ItemStackTemplate(Item item) {}
                public ItemStackTemplate(Holder<Item> holder) {}
                public Holder<Item> item() { return null; }
                public static ItemStackTemplate fromNonEmptyStack(ItemStack stack) { return new ItemStackTemplate(Items.BARRIER); }
                public ItemStack create() { return ItemStack.EMPTY; }
            }
        """)
        put(api, "com/mojang/serialization/Codec.java", """
            package com.mojang.serialization;
            import java.util.function.Function;
            import java.util.function.Supplier;
            public interface Codec<A> {
                <B> Codec<B> xmap(Function<A, B> to, Function<B, A> from);
                static <T> Codec<T> withAlternative(Codec<T> first, Codec<T> second) { return first; }
                static <T> Codec<T> unit(T value) { return null; }
                static <T> Codec<T> unit(Supplier<T> supplier) { return null; }
            }
        """)
        put(api, "com/mojang/serialization/MapCodec.java", "package com.mojang.serialization; public interface MapCodec<T> {}")
        put(api, "com/mojang/serialization/codecs/RecordCodecBuilder.java", """
            package com.mojang.serialization.codecs;
            import java.util.function.Function;
            public final class RecordCodecBuilder<T> {
                public static <T> com.mojang.serialization.Codec<T> create(Function<Object, Object> fn) { return null; }
            }
        """)
        put(project, "src/main/java/com/example/DisplayRec.java", """
            package com.example;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public record DisplayRec(ItemStack item, boolean bob) {
                public static final DisplayRec DEFAULT = new DisplayRec(new ItemStack(Items.BARRIER), false);
                public static final Codec<DisplayRec> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.withAlternative(ItemStack.CODEC,
                        Codec.withAlternative(
                            ItemStack.ITEM_NON_AIR_CODEC.xmap(ItemStack::new, ItemStack::getItemHolder),
                            Codec.unit(new ItemStack(Items.BARRIER))
                        )
                    ).fieldOf("item").forGetter(DisplayRec::item),
                    null
                ).apply(instance, DisplayRec::new));
            }
        """)
        put(project, "src/main/java/com/example/DeferredUnitRec.java", """
            package com.example;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public record DeferredUnitRec(ItemStack item) {
                public static final Codec<DeferredUnitRec> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.withAlternative(ItemStack.CODEC,
                        Codec.unit(() -> new ItemStack(Items.BARRIER))
                    ).fieldOf("item").forGetter(DeferredUnitRec::item)
                ).apply(instance, DeferredUnitRec::new));
            }
        """)
        put(project, "src/main/java/com/example/EmptyFallbackRec.java", """
            package com.example;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.ItemStack;
            public record EmptyFallbackRec(ItemStack item) {
                public static final Codec<EmptyFallbackRec> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.withAlternative(ItemStack.CODEC, Codec.unit(ItemStack.EMPTY)).fieldOf("item").forGetter(EmptyFallbackRec::item)
                ).apply(instance, EmptyFallbackRec::new));
            }
        """)
        put(project, "src/main/java/com/example/AirFallbackRec.java", """
            package com.example;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public record AirFallbackRec(ItemStack item) {
                public static final Codec<AirFallbackRec> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.withAlternative(ItemStack.CODEC, Codec.unit(new ItemStack(Items.AIR))).fieldOf("item").forGetter(AirFallbackRec::item)
                ).apply(instance, AirFallbackRec::new));
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")

        val displayText = project.resolve("src/main/java/com/example/DisplayRec.java").readText()
        assertTrue(displayText.contains("record DisplayRec(net.minecraft.world.item.ItemStackTemplate itemTemplate, boolean bob)"), displayText)
        assertTrue(displayText.contains("net.minecraft.world.item.ItemStackTemplate.CODEC"), displayText)
        assertTrue(displayText.contains("net.minecraft.world.item.Item.CODEC.xmap(net.minecraft.world.item.ItemStackTemplate::new, net.minecraft.world.item.ItemStackTemplate::item)"), displayText)
        assertTrue(displayText.contains("LegacyUnitCodec.unit(() -> new net.minecraft.world.item.ItemStackTemplate(Items.BARRIER))"), displayText)
        assertTrue(displayText.contains(".forGetter(DisplayRec::itemTemplate)"), displayText)
        assertTrue(displayText.contains("public DisplayRec(ItemStack item, boolean bob)"), displayText)
        assertTrue(displayText.contains("public net.minecraft.world.item.ItemStack item()"), displayText)

        val deferredText = project.resolve("src/main/java/com/example/DeferredUnitRec.java").readText()
        assertTrue(deferredText.contains("record DeferredUnitRec(net.minecraft.world.item.ItemStackTemplate itemTemplate)"), deferredText)
        assertTrue(deferredText.contains("Codec.unit(() -> new net.minecraft.world.item.ItemStackTemplate(Items.BARRIER))"), deferredText)

        val emptyText = project.resolve("src/main/java/com/example/EmptyFallbackRec.java").readText()
        assertTrue(emptyText.contains("record EmptyFallbackRec(ItemStack item)"), emptyText)
        val airText = project.resolve("src/main/java/com/example/AirFallbackRec.java").readText()
        assertTrue(airText.contains("record AirFallbackRec(ItemStack item)"), airText)

        val parser = com.github.javaparser.JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val parsedDisplay = parser.parse(displayText).result.orElseThrow()
        val parsedDeferred = parser.parse(deferredText).result.orElseThrow()
        assertTrue(com.modporter.rules.neoforge1211to2612.Neo2612BatchA26ClientAndCompatContracts
            .planLateDatapackRecordItemStackCodecs(parsedDisplay, listOf(parsedDisplay)).isEmpty())
        assertTrue(com.modporter.rules.neoforge1211to2612.Neo2612BatchA26ClientAndCompatContracts
            .planLateDatapackRecordItemStackCodecs(parsedDeferred, listOf(parsedDeferred)).isEmpty())
    }

    @Test
    fun `rewrites BiomeDefaultFeatures addDefaultSeagrass through LegacyBiomeCompat and emits deduplicating helpers`() {
        val (project, api) = setupProject("biome-default-seagrass")
        put(api, "net/minecraft/world/level/biome/BiomeGenerationSettings.java", """
            package net.minecraft.world.level.biome;
            public class BiomeGenerationSettings {
                public static class PlainBuilder {}
                public static class Builder extends PlainBuilder {}
            }
        """)
        put(api, "net/minecraft/data/worldgen/BiomeDefaultFeatures.java", """
            package net.minecraft.data.worldgen;
            import net.minecraft.world.level.biome.BiomeGenerationSettings;
            public class BiomeDefaultFeatures {
                public static void addDefaultSeagrass(BiomeGenerationSettings.Builder builder) {}
            }
        """)
        put(project, "src/main/java/com/example/SampleBiomeHelper.java", """
            package com.example;
            import net.minecraft.data.worldgen.BiomeDefaultFeatures;
            import net.minecraft.world.level.biome.BiomeGenerationSettings;
            public class SampleBiomeHelper {
                public static void init(BiomeGenerationSettings.Builder builder) {
                    BiomeDefaultFeatures.addDefaultSeagrass(builder);
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val rewritten = project.resolve("src/main/java/com/example/SampleBiomeHelper.java").readText()
        assertTrue(rewritten.contains("LegacyBiomeCompat.addDefaultSeagrass(builder)"), rewritten)
        val compat = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/world/LegacyBiomeCompat.java").readText()
        assertTrue(compat.contains("public static void addDefaultSeagrass("), compat)
        assertTrue(compat.contains("private static boolean hasFeature("), compat)
        assertTrue(compat.contains("BiomeGenerationSettings.PlainBuilder.class.getDeclaredField(\"features\")"), compat)
    }

    @Test
    fun `BlockModelBuilder omits builtin entity parent and LegacyItemModelProvider unifies mixed atlases and particle`() {
        val blockModelBuilder = javaClass.getResourceAsStream("/rules/neoforge1211to2612/BlockModelBuilder.java.template")!!
            .bufferedReader().use { it.readText() }
        assertTrue(blockModelBuilder.contains("hasOmittedBuiltinParent()"), blockModelBuilder)
        assertTrue(blockModelBuilder.contains("Identifier.withDefaultNamespace(\"builtin/entity\")"), blockModelBuilder)

        val itemModelProvider = javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemModelProvider.java.template")!!
            .bufferedReader().use { it.readText() }
        assertTrue(itemModelProvider.contains("unifyMixedAtlasTextures(textures);"), itemModelProvider)
        assertTrue(itemModelProvider.contains(":block/modporter_legacy_atlas/"), itemModelProvider)
        assertTrue(itemModelProvider.contains("needsParticleFallback(builder)"), itemModelProvider)
        assertTrue(itemModelProvider.contains("texObj.addProperty(\"particle\", \"#\" + chosenKey);"), itemModelProvider)
        assertTrue(itemModelProvider.contains("redirect.addProperty(\"parent\", sep.baseModel().getLocation().toString());"), itemModelProvider)
    }

    @Test
    fun `writes back mutated detached CompoundTag obtained from CUSTOM_DATA copyTag getCompoundOrEmpty`() {
        val (project, api) = setupProject("custom-data-child-writeback")
        put(api, "net/minecraft/core/component/DataComponents.java", """
            package net.minecraft.core.component;
            public class DataComponents { public static final Object CUSTOM_DATA = new Object(); }
        """)
        put(api, "net/minecraft/world/item/component/CustomData.java", """
            package net.minecraft.world.item.component;
            import net.minecraft.nbt.CompoundTag;
            public class CustomData {
                public static final CustomData EMPTY = new CustomData();
                public CompoundTag copyTag() { return new CompoundTag(); }
                public static CustomData of(CompoundTag tag) { return EMPTY; }
            }
        """)
        put(api, "net/minecraft/nbt/CompoundTag.java", """
            package net.minecraft.nbt;
            public class CompoundTag {
                public CompoundTag getCompoundOrEmpty(String k) { return this; }
                public void putString(String k, String v) {}
                public void putInt(String k, int v) {}
                public void put(String k, Object v) {}
                public String getString(String k) { return ""; }
            }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public <T> T getOrDefault(Object c, T d) { return d; }
                public <T> void set(Object c, T v) {}
            }
        """)
        put(project, "src/main/java/com/example/SampleCustomData.java", """
            package com.example;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            public class SampleCustomData {
                public static void populate(ItemStack itemstack, java.util.List<ItemStack> out) {
                    CompoundTag tag = itemstack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompoundOrEmpty("EntityTag");
                    tag.putString("variant", "example:a");
                    out.add(itemstack);
                }
                public static ItemStack withParamKey(ItemStack stack, String key) {
                    CompoundTag child = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompoundOrEmpty(key);
                    child.putInt(key, 1);
                    return stack;
                }
                public static String readOnly(ItemStack stack) {
                    CompoundTag child = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompoundOrEmpty("EntityTag");
                    return child.getString("variant");
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val rewritten = project.resolve("src/main/java/com/example/SampleCustomData.java").readText()
        assertTrue(rewritten.contains("modporterCustomDataRoot0.put(\"EntityTag\", tag);"), rewritten)
        assertTrue(rewritten.contains("itemstack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(modporterCustomDataRoot0));"), rewritten)
        assertTrue(rewritten.contains("modporterCustomDataRoot1.put(key, child);"), rewritten)
        assertTrue(rewritten.contains("stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(modporterCustomDataRoot1));"), rewritten)
        assertFalse(rewritten.contains("modporterCustomDataRoot2"), rewritten)
    }

    @Test
    fun `LegacyItemModelProvider routes builtin entity and vanilla builtin item chains to legacy item renderer`() {
        val (project, api) = setupProject("datagen-builtin-entity")
        put(api, "net/minecraft/data/PackOutput.java", "package net.minecraft.data; public class PackOutput {}")
        put(api, "net/neoforged/neoforge/common/data/ExistingFileHelper.java", "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}")
        put(api, "net/neoforged/neoforge/client/model/generators/ItemModelProvider.java", """
            package net.neoforged.neoforge.client.model.generators;
            import net.minecraft.data.PackOutput;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            public abstract class ItemModelProvider {
                public ItemModelProvider(PackOutput output, String modid, ExistingFileHelper helper) {}
            }
        """)
        put(api, "net/minecraft/client/renderer/BlockEntityWithoutLevelRenderer.java",
            "package net.minecraft.client.renderer; public class BlockEntityWithoutLevelRenderer {}")
        put(project, "src/main/java/com/example/SampleItems.java", """
            package com.example;
            import net.minecraft.data.PackOutput;
            import net.neoforged.neoforge.client.model.generators.ItemModelProvider;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            public class SampleItems extends ItemModelProvider {
                public SampleItems(PackOutput o, ExistingFileHelper h) { super(o, "examplemod", h); }
            }
        """)
        put(project, "src/main/java/com/example/SampleRenderer.java", """
            package com.example;
            import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
            public class SampleRenderer extends BlockEntityWithoutLevelRenderer {}
        """)
        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val provider = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/datagen/LegacyItemModelProvider.java").readText()
        assertTrue(provider.contains("LEGACY_ITEM_RENDERER_TYPE = \"examplemod:modporter_legacy_item_renderer\";"), provider)
        assertTrue(provider.contains("\"minecraft:item/chest\""), provider)
        assertTrue(provider.contains("resolveBuiltinEntityOrigin(id)"), provider)
        assertTrue(provider.contains("hasLegacyItemRenderer("), provider)
        assertTrue(provider.contains("value.addProperty(\"custom_renderer_required\", true);"), provider)
        assertTrue(provider.contains("!parent.getLocation().equals(Identifier.withDefaultNamespace(\"builtin/entity\"))"), provider)
    }

    @Test
    fun `migrates general 26_1_2 APIs cleanly and preserves negative cases without reflection`() {
        val (project, api) = setupProject("general-2612-apis")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/core/Holder.java", "package net.minecraft.core; public interface Holder<T> { java.util.stream.Stream<net.minecraft.tags.TagKey<T>> tags(); }")
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block {}")
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            import java.util.stream.Stream;
            import net.minecraft.core.Holder;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.block.Block;
            public class BlockBehaviour {
                public static class BlockStateBase {
                    public Stream<TagKey<Block>> getTags() { return Stream.empty(); }
                    public Holder<Block> typeHolder() { return null; }
                }
            }
        """)
        put(api, "net/minecraft/world/level/block/state/BlockState.java", """
            package net.minecraft.world.level.block.state;
            public class BlockState extends BlockBehaviour.BlockStateBase {}
        """)
        put(api, "net/minecraft/client/player/Input.java", """
            package net.minecraft.client.player;
            public class Input {
                public float leftImpulse;
                public float forwardImpulse;
            }
        """)
        put(api, "net/neoforged/neoforge/common/NeoForgeConfig.java", """
            package net.neoforged.neoforge.common;
            public class NeoForgeConfig {
                public static final Server SERVER = new Server();
                public static final Object CLIENT = new Object();
                public static class Server { public final Flag flag = new Flag(); }
                public static class Flag { public boolean get() { return true; } }
            }
        """)
        put(api, "com/mojang/blaze3d/systems/RenderSystem.java", """
            package com.mojang.blaze3d.systems;
            import net.minecraft.resources.ResourceLocation;
            public class RenderSystem {
                public static void setShaderTexture(int unit, ResourceLocation loc) {}
            }
        """)
        put(api, "net/minecraft/client/gui/GuiGraphics.java", """
            package net.minecraft.client.gui;
            import net.minecraft.resources.ResourceLocation;
            public class GuiGraphics {
                public void blit(ResourceLocation tex, int x, int y, int u, int v, int w, int h) {}
                public void innerBlit(ResourceLocation tex, int x1, int x2, int y1, int y2, int z, float u1, float u2, float v1, float v2) {}
            }
        """)
        put(api, "net/minecraft/client/particle/ParticleEngine.java", """
            package net.minecraft.client.particle;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.state.BlockState;
            public class ParticleEngine {
                public void destroy(BlockPos pos, BlockState state) {}
            }
        """)
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            import net.minecraft.client.particle.ParticleEngine;
            public class Minecraft {
                public final ParticleEngine particleEngine = new ParticleEngine();
                public static Minecraft getInstance() { return new Minecraft(); }
            }
        """)
        put(api, "net/minecraft/core/particles/ParticleType.java", "package net.minecraft.core.particles; public class ParticleType<T> {}")
        put(api, "net/minecraft/core/particles/BlockParticleOption.java", """
            package net.minecraft.core.particles;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.state.BlockState;
            public class BlockParticleOption {
                public BlockParticleOption(ParticleType<BlockParticleOption> t, BlockState s) {}
                public BlockParticleOption setPos(BlockPos pos) { return this; }
            }
        """)
        put(api, "net/minecraft/world/effect/MobEffectInstance.java", "package net.minecraft.world.effect; public class MobEffectInstance {}")
        put(api, "net/minecraft/world/item/alchemy/Potion.java", """
            package net.minecraft.world.item.alchemy;
            import net.minecraft.world.effect.MobEffectInstance;
            public class Potion {
                public Potion(MobEffectInstance... effects) {}
                public Potion(String name, MobEffectInstance... effects) {}
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            import java.util.function.Supplier;
            public class DeferredRegister<T> {
                public <I extends T> Object register(String name, Supplier<? extends I> sup) { return null; }
            }
        """)
        put(api, "com/github/exopandora/shouldersurfing/api/plugin/IShoulderSurfingRegistrar.java",
            "package com.github.exopandora.shouldersurfing.api.plugin; public interface IShoulderSurfingRegistrar {}")
        put(api, "com/github/exopandora/shouldersurfing/api/plugin/IShoulderSurfingPlugin.java",
            "package com.github.exopandora.shouldersurfing.api.plugin; public interface IShoulderSurfingPlugin { void register(IShoulderSurfingRegistrar registrar); }")
        put(api, "net/neoforged/neoforge/network/handling/IPayloadHandler.java",
            "package net.neoforged.neoforge.network.handling; public interface IPayloadHandler<T> {}")
        put(api, "net/neoforged/neoforge/network/handling/DirectionalPayloadHandler.java", """
            package net.neoforged.neoforge.network.handling;
            public class DirectionalPayloadHandler<T> implements IPayloadHandler<T> {
                public DirectionalPayloadHandler(IPayloadHandler<T> c, IPayloadHandler<T> s) {}
            }
        """)
        put(api, "net/neoforged/neoforge/network/registration/PayloadRegistrar.java", """
            package net.neoforged.neoforge.network.registration;
            import net.neoforged.neoforge.network.handling.IPayloadHandler;
            public class PayloadRegistrar {
                public <T> PayloadRegistrar playBidirectional(Object t, Object c, IPayloadHandler<T> h) { return this; }
            }
        """)
        put(api, "com/mojang/serialization/Codec.java", """
            package com.mojang.serialization;
            public interface Codec<A> {
                Codec<Integer> INT = null;
            }
        """)
        put(api, "com/mojang/serialization/MapCodec.java", """
            package com.mojang.serialization;
            public interface MapCodec<A> {
                Codec<A> codec();
            }
        """)
        put(api, "com/mojang/serialization/codecs/RecordCodecBuilder.java", """
            package com.mojang.serialization.codecs;
            import com.mojang.serialization.Codec;
            import java.util.function.Function;
            public class RecordCodecBuilder<T> {
                public static <T> Codec<T> create(Function<Object, Object> fn) { return null; }
            }
        """)
        put(api, "net/neoforged/neoforge/attachment/AttachmentType.java", """
            package net.neoforged.neoforge.attachment;
            import com.mojang.serialization.Codec;
            import java.util.function.Supplier;
            public class AttachmentType<T> {
                public static <T> Builder<T> builder(Supplier<T> def) { return new Builder<>(); }
                public static class Builder<T> {
                    public Builder<T> serialize(Codec<T> codec) { return this; }
                    public AttachmentType<T> build() { return null; }
                }
            }
        """)

        put(project, "src/main/java/com/example/SampleGeneral.java", """
            package com.example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.player.Input;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.particles.BlockParticleOption;
            import net.minecraft.core.particles.ParticleType;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.item.alchemy.Potion;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.common.NeoForgeConfig;
            import net.neoforged.neoforge.network.handling.DirectionalPayloadHandler;
            import net.neoforged.neoforge.network.handling.IPayloadHandler;
            import net.neoforged.neoforge.network.registration.PayloadRegistrar;
            import net.neoforged.neoforge.registries.DeferredRegister;

            public class SampleGeneral {
                private static final ResourceLocation TEX = new ResourceLocation();
                public static final DeferredRegister<Potion> POTIONS = new DeferredRegister<>();
                public static final Object P1 = POTIONS.register("energy", () -> new Potion(new MobEffectInstance()));
                public static final Object P2 = POTIONS.register("named", () -> new Potion("named", new MobEffectInstance()));
                public static Potion standalone() { return new Potion(new MobEffectInstance()); }

                public float readImpulses(Input in) {
                    in.forwardImpulse = 1.0f;
                    in.leftImpulse++;
                    return in.leftImpulse + in.forwardImpulse;
                }
                public boolean cfg() { return NeoForgeConfig.SERVER.flag.get(); }
                public void drawHud(GuiGraphics g) {
                    RenderSystem.setShaderTexture(0, TEX);
                    g.blit(TEX, 0, 0, 0, 0, 16, 16);
                }
                public void drawRaw(GuiGraphics g) {
                    RenderSystem.setShaderTexture(0, TEX);
                    g.innerBlit(TEX, 0, 16, 0, 16, 0, 0f, 1f, 0f, 1f);
                }
                public void particles(BlockPos pos, BlockState state, ParticleType<BlockParticleOption> t, boolean flag) {
                    if (flag) Minecraft.getInstance().particleEngine.destroy(pos, state);
                    BlockParticleOption opt = new BlockParticleOption(t, state).setPos(pos);
                    BlockParticleOption opt2 = new BlockParticleOption(t, state).setPos(new BlockPos());
                    state.getTags().count();
                }
                public void net(PayloadRegistrar reg, IPayloadHandler<Object> c, IPayloadHandler<Object> s) {
                    reg.playBidirectional(null, null, new DirectionalPayloadHandler<>(c, s));
                }
            }
        """)
        put(project, "src/main/java/com/example/SampleShoulder.java", """
            package com.example;
            import com.github.exopandora.shouldersurfing.api.plugin.IShoulderSurfingPlugin;
            import com.github.exopandora.shouldersurfing.api.plugin.IShoulderSurfingRegistrar;
            public class SampleShoulder implements IShoulderSurfingPlugin {
                @Override
                public void register(IShoulderSurfingRegistrar registrar) {}
            }
        """)
        put(project, "src/main/java/com/example/SampleData.java", """
            package com.example;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            public class SampleData {
                public static final Codec<SampleData> CODEC = RecordCodecBuilder.create(i -> null);
            }
        """)
        put(project, "src/main/java/com/example/SampleAttachments.java", """
            package com.example;
            import net.neoforged.neoforge.attachment.AttachmentType;
            public class SampleAttachments {
                public static final AttachmentType<SampleData> DATA = AttachmentType.builder(SampleData::new).serialize(SampleData.CODEC).build();
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")

        val general = project.resolve("src/main/java/com/example/SampleGeneral.java").readText()
        assertTrue(general.contains("in.getMoveVector().x + in.getMoveVector().y"), general)
        assertTrue(general.contains("in.forwardImpulse = 1.0f;"), general)
        assertTrue(general.contains("in.leftImpulse++;"), general)
        assertTrue(general.contains("net.neoforged.neoforge.common.config.NeoForgeServerConfig.INSTANCE.flag.get()"), general)
        assertFalse(general.contains("import net.neoforged.neoforge.common.NeoForgeConfig;"), general)
        // Blit-only method removes setShaderTexture(0, TEX), raw innerBlit method preserves it and its import
        assertTrue(general.contains("public void drawHud(") && !general.substringAfter("public void drawHud(").substringBefore("public void drawRaw(").contains("setShaderTexture"), general)
        assertTrue(general.substringAfter("public void drawRaw(").contains("RenderSystem.setShaderTexture(0, TEX);"), general)
        assertTrue(general.contains("addDestroyBlockEffect(pos, state);"), general)
        assertTrue(general.contains("new BlockParticleOption(t, state, pos)"), general)
        assertTrue(general.contains("new BlockParticleOption(t, state, new BlockPos())"), general)
        assertTrue(general.contains("state.typeHolder().tags().count()"), general)
        assertTrue(general.contains("POTIONS.register(\"energy\", () -> new Potion(\"energy\", new MobEffectInstance()))"), general)
        assertTrue(general.contains("POTIONS.register(\"named\", () -> new Potion(\"named\", new MobEffectInstance()))"), general)
        assertTrue(general.contains("return new Potion(new MobEffectInstance());"), general)
        assertFalse(general.contains("import net.neoforged.neoforge.network.handling.DirectionalPayloadHandler;"), general)

        val shoulder = project.resolve("src/main/java/com/example/SampleShoulder.java").readText()
        assertFalse(shoulder.contains("@Override\n    public void register(IShoulderSurfingRegistrar"), shoulder)
        assertTrue(shoulder.contains("ShoulderSurfingRegistrarAdapter(modporterEventBus)"), shoulder)
        assertFalse(shoulder.contains("java.lang.reflect"), shoulder)

        val attach = project.resolve("src/main/java/com/example/SampleAttachments.java").readText()
        assertTrue(attach.contains("com.mojang.serialization.MapCodec.assumeMapUnsafe(SampleData.CODEC)"), attach)

        val shardTemplate = javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRenderStateShard.java.template")!!
            .bufferedReader().use { it.readText() }
        assertTrue(shardTemplate.contains("RENDERTYPE_LEASH_SHADER"), shardTemplate)
        assertTrue(shardTemplate.contains("NO_TEXTURE = new TextureStateShard(null, false, false);"), shardTemplate)
        assertTrue(shardTemplate.contains("state.texture.texture != null"), shardTemplate)
        assertTrue(shardTemplate.contains("pipeline.toBuilder()"), shardTemplate)

        // Negative: non-map Codec.INT attachment serializer must still fail closed
        val (badProject, badApi) = setupProject("bad-attachment-codec")
        put(badApi, "com/mojang/serialization/Codec.java", "package com.mojang.serialization; public interface Codec<A> { Codec<Integer> INT = null; }")
        put(badApi, "net/neoforged/neoforge/attachment/AttachmentType.java", """
            package net.neoforged.neoforge.attachment;
            import com.mojang.serialization.Codec;
            import java.util.function.Supplier;
            public class AttachmentType<T> {
                public static <T> Builder<T> builder(Supplier<T> def) { return new Builder<>(); }
                public static class Builder<T> {
                    public Builder<T> serialize(Codec<T> codec) { return this; }
                    public AttachmentType<T> build() { return null; }
                }
            }
        """)
        put(badProject, "src/main/java/com/example/BadAttach.java", """
            package com.example;
            import com.mojang.serialization.Codec;
            import net.neoforged.neoforge.attachment.AttachmentType;
            public class BadAttach {
                public static final AttachmentType<Integer> BAD = AttachmentType.builder(() -> 0).serialize(Codec.INT).build();
            }
        """)
        val badResult = run(badProject, badApi)
        assertTrue(badResult.errors.isNotEmpty(), "Expected fail-closed refusal for non-map Codec.INT serializer")
    }
}
