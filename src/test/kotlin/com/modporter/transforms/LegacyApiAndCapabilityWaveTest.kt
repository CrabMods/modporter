package com.modporter.transforms

import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.structural.providerBackedAttachBindings
import com.modporter.core.transforms.structural.providerNamespace
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Generic tests for capability, networking, entity, block, item, and client 1.21 API rules. */
class LegacyApiAndCapabilityWaveTest {

    @TempDir
    lateinit var tempDir: Path

    private val srcDir: Path get() = tempDir.resolve("src/main/java/com/example")

    private fun java(relPath: String, content: String) {
        val target = srcDir.resolve(relPath)
        target.parent.createDirectories()
        target.writeText(content.trimIndent() + "\n")
    }

    private fun read(relPath: String): String = srcDir.resolve(relPath).readText()

    private fun compatDir(): Path = tempDir.resolve("src/main/java/com/modporter/generated/example/compat")

    private fun seedModMain(body: String = "") {
        val tail = if (body.isBlank()) "" else body.trimIndent().prependIndent("        ")
        val text = buildString {
            appendLine("package com.example;")
            appendLine()
            appendLine("import net.neoforged.bus.api.IEventBus;")
            appendLine("import net.neoforged.fml.common.Mod;")
            appendLine()
            appendLine("@Mod(\"example\")")
            appendLine("public class ExampleMod {")
            appendLine("    public static final String ModID = \"example\";")
            appendLine("    public ExampleMod(IEventBus modEventBus) {")
            if (tail.isNotEmpty()) appendLine(tail)
            appendLine("    }")
            appendLine("}")
        }
        val target = srcDir.resolve("ExampleMod.java")
        target.parent.createDirectories()
        target.writeText(text)
    }

    @Test
    fun `provider namespaces retain the owning constant and reject shadowed or mutable fields`() {
        val source = """
            package com.example;
            public class Host {
                public static final String Namespace = "example";
                void attach(AttachCapabilitiesEvent<Entity> event) {
                    event.addCapability(ResourceLocation.fromNamespaceAndPath(Namespace, "slot"), new DataProvider());
                }
            }
        """.trimIndent()
        fun resolve(text: String): String? {
            java("Host.java", text)
            val binding = StructuralRefactorPass().providerBackedAttachBindings(srcDir.resolve("Host.java")).single()
            return providerNamespace(binding)
        }
        assertEquals("com.example.Host.Namespace", resolve(source))
        assertEquals(null, resolve(source.replace("static final", "static")))
        assertEquals(null, resolve(source.replace("event.addCapability", "String Namespace = other(); event.addCapability")))
        assertEquals(null, resolve(source.replace("public static", "private static")))
    }

    @Test
    fun `block entity capabilities handle qualified LazyOptional arrays, SidedInvWrapper create, and provider-backed attachments`() {
        seedModMain(
            """
            modEventBus.addListener(this::creativeTabHook);
            """.trimIndent()
        )
        java(
            "CustomData.java",
            """
            package com.example;
            import net.minecraft.nbt.CompoundTag;
            public class CustomData {
                public void saveNBTData(CompoundTag tag) {}
                public void loadNBTData(CompoundTag tag) {}
            }
            """
        )
        java(
            "CustomProvider.java",
            """
            package com.example;

            import net.minecraft.core.Direction;
            import net.minecraft.nbt.CompoundTag;
            import com.modporter.generated.example.compat.Capability;
            import com.modporter.generated.example.compat.CapabilityManager;
            import com.modporter.generated.example.compat.CapabilityToken;
            import net.neoforged.neoforge.capabilities.ICapabilityProvider;
            import net.neoforged.neoforge.common.util.INBTSerializable;
            import com.modporter.generated.example.compat.LazyOptional;
            import javax.annotation.Nullable;

            public class CustomProvider implements ICapabilityProvider, INBTSerializable<CompoundTag> {
                public static Capability<CustomData> CUSTOM_CAP = CapabilityManager.get(new CapabilityToken<CustomData>() {});
                private CustomData data = null;
                private final LazyOptional<CustomData> optional = LazyOptional.of(this::createData);

                private CustomData createData() {
                    if (this.data == null) this.data = new CustomData();
                    return this.data;
                }

                @Override
                public <T> LazyOptional<T> getCapability(Capability<T> cap, @Nullable Direction side) {
                    if (cap == CUSTOM_CAP) return optional.cast();
                    return LazyOptional.empty();
                }

                @Override
                public CompoundTag serializeNBT(net.minecraft.core.HolderLookup.Provider provider) { return new CompoundTag(); }
                @Override
                public void deserializeNBT(net.minecraft.core.HolderLookup.Provider provider, CompoundTag nbt) {}
            }
            """
        )
        java(
            "ModEventsHost.java",
            """
            package com.example;

            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.player.Player;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
            import net.neoforged.neoforge.event.AttachCapabilitiesEvent;

            public class ModEventsHost {
                @SubscribeEvent
                public void attachA(AttachCapabilitiesEvent<Entity> event) {
                    if (event.getObject() instanceof Player) {
                        event.addCapability(ResourceLocation.fromNamespaceAndPath("example", "a"), new CustomProvider());
                    }
                }

                @SubscribeEvent
                public void attachB(AttachCapabilitiesEvent<Entity> event) {
                    if (event.getObject() instanceof Player) {
                        event.addCapability(ResourceLocation.fromNamespaceAndPath("example", "b"), new CustomProvider());
                    }
                }

                @EventBusSubscriber(modid = "example", bus = EventBusSubscriber.Bus.MOD)
                public static class ModEvents {
                    @SubscribeEvent
                    public static void registerCaps(RegisterCapabilitiesEvent event) {
                        event.register(CustomData.class);
                    }
                }
            }
            """
        )
        java(
            "StorageMachineBlockEntity.java",
            """
            package com.example;

            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.WorldlyContainer;
            import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.items.IItemHandler;
            import javax.annotation.Nullable;

            public abstract class StorageMachineBlockEntity extends BaseContainerBlockEntity implements WorldlyContainer {
                protected StorageMachineBlockEntity(BlockPos pos, BlockState state) { super(null, pos, state); }

                com.modporter.generated.example.compat.LazyOptional<? extends net.neoforged.neoforge.items.IItemHandler>[] handlers =
                    net.neoforged.neoforge.items.wrapper.SidedInvWrapper.create(this, Direction.UP, Direction.DOWN);

                public <T> com.modporter.generated.example.compat.LazyOptional<T> getCapability(
                        com.modporter.generated.example.compat.Capability<T> capability, @Nullable Direction facing) {
                    if (!this.remove && facing != null && capability == net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK) {
                        return handlers[0].cast();
                    }
                    return super.getCapability(capability, facing);
                }

                @Override
                protected IItemHandler createUnSidedHandler() {
                    return null;
                }
            }
            """
        )

        val res = StructuralRefactorPass().apply(tempDir)
        assertTrue(res.errors.none { it.contains("capability") && it.contains("StorageMachine") }, "Errors: ${res.errors}")

        val provider = read("CustomProvider.java")
        val host = read("ModEventsHost.java")
        val be = read("StorageMachineBlockEntity.java")

        assertTrue(provider.contains("EntityCapability<CustomData, Direction> CUSTOM_CAP"), provider)
        assertFalse(provider.contains("CapabilityToken"), provider)
        assertFalse(Regex("""\bclass\s+ModEvents\b""").containsMatchIn(host), "Empty ModEvents should be removed:\n$host")
        assertTrue(host.contains("event.registerEntity(CustomProvider.CUSTOM_CAP"), host)

        assertTrue(be.contains("LegacyCapabilities.createSidedHandlers(this, Direction.UP, Direction.DOWN)"), be)
        assertTrue(be.contains("capability == LegacyCapabilities.ITEM_HANDLER"), be)
        assertTrue(be.contains("implements"), be)
        assertTrue(be.contains("LegacyCapabilityProvider"), be)
        assertTrue(be.contains("return LazyOptional.empty();"), be)
        assertFalse(Regex("""@Override\s*\r?\n\s*protected\s+IItemHandler\s+createUnSidedHandler""").containsMatchIn(be), be)
        assertTrue(compatDir().resolve("LegacyCapabilities.java").exists())
        val legacyCapabilities = compatDir().resolve("LegacyCapabilities.java").readText()
        assertTrue(legacyCapabilities.contains("createSidedHandlers"), legacyCapabilities)
        assertTrue(
            legacyCapabilities.contains("(LazyOptional<? extends net.neoforged.neoforge.items.IItemHandler>[]) new LazyOptional<?>[sides.length]"),
            legacyCapabilities
        )
        assertFalse(legacyCapabilities.contains("new LazyOptional["), legacyCapabilities)
    }

    @Test
    fun `simple channel mixed-case ModID, generic item holders, and mod-bus listener preservation`() {
        seedModMain(
            """
            modEventBus.addListener(this::creativeTabEvent);
            }

            @net.neoforged.bus.api.SubscribeEvent
            public void creativeTabEvent(net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent event) {
            }

            @net.neoforged.bus.api.SubscribeEvent
            public void registerSetup(net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent event) {
                System.out.println("setup");
            """.trimIndent()
        )
        java(
            "SamplePacket.java",
            """
            package com.example;

            import net.minecraft.network.FriendlyByteBuf;
            import net.neoforged.neoforge.network.handling.IPayloadContext;

            public class SamplePacket {
                public SamplePacket(FriendlyByteBuf buf) {}
                public void encode(FriendlyByteBuf buf) {}
                public void handle(IPayloadContext context) {}
            }
            """
        )
        java(
            "SampleNet.java",
            """
            package com.example;

            import net.minecraft.resources.ResourceLocation;

            public class SampleNet {
                private static SimpleChannel INSTANCE;
                private static int id() { return 0; }
                public static void register() {
                    SimpleChannel net = NetworkRegistry.ChannelBuilder.named(ResourceLocation.fromNamespaceAndPath(ExampleMod.ModID, "main"))
                        .networkProtocolVersion(() -> "1.0").clientAcceptedVersions(s -> true).serverAcceptedVersions(s -> true).simpleChannel();
                    INSTANCE = net;
                    net.messageBuilder(SamplePacket.class, id(), NetworkDirection.PLAY_TO_SERVER)
                        .decoder(SamplePacket::new).encoder(SamplePacket::encode).consumerMainThread(SamplePacket::handle).add();
                }
            }
            """
        )
        java(
            "ItemFactories.java",
            """
            package com.example;

            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;

            public class ItemFactories {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.createItems("example");

                private static <T extends Item> DeferredHolder<T, T> makeItem(String name) {
                    DeferredHolder<Item, Item> obj = ITEMS.register(name, () -> new Item(new Item.Properties()));
                    return obj;
                }
            }
            """
        )

        StructuralRefactorPass().apply(tempDir)

        val modMain = read("ExampleMod.java")
        val netFile = read("SampleNet.java")
        val factories = read("ItemFactories.java")

        assertTrue(modMain.contains("public void creativeTabEvent("), "Listener-referenced method must stay on outer class:\n$modMain")
        assertTrue(modMain.contains("import net.neoforged.fml.common.EventBusSubscriber;"), modMain)
        assertTrue(modMain.contains("class ModEvents"), modMain)
        assertFalse(netFile.contains("SimpleChannel"), "Mixed-case ExampleMod.ModID should allow SimpleChannel migration:\n$netFile")
        assertTrue(factories.contains("@SuppressWarnings(\"unchecked\")"), factories)
        assertTrue(factories.contains("private static <T extends Item> DeferredHolder<Item, T> makeItem(String name)"), factories)
        assertTrue(factories.contains("return (DeferredHolder<Item, T>) (DeferredHolder<?, ?>) obj;"), factories)
    }

    @Test
    fun `tesselator scope, LevelRenderer mixin, client onboarding, and QuickPlay migrations`() {
        seedModMain()
        java(
            "CustomOnboardingScreen.java",
            """
            package com.example;

            import net.minecraft.client.Minecraft;
            import net.minecraft.client.Options;
            import net.minecraft.client.gui.components.AccessibilityOnboardingTextWidget;
            import net.minecraft.client.gui.components.CommonButtons;
            import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.quickplay.QuickPlay;
            import net.minecraft.client.main.GameConfig;
            import net.minecraft.network.chat.Component;
            import net.minecraft.server.packs.resources.ReloadInstance;
            import com.mojang.realmsclient.client.RealmsClient;

            public class CustomOnboardingScreen extends Screen {
                private AccessibilityOnboardingTextWidget titleWidget;
                protected CustomOnboardingScreen() { super(Component.empty()); }

                public void buildUi(Options options, ReloadInstance reload, GameConfig.QuickPlayData qp, RealmsClient realms) {
                    this.titleWidget = new AccessibilityOnboardingTextWidget(this.font, this.title, this.width);
                    var btn = CommonButtons.languageTextAndImage(b -> {});
                    Minecraft.getInstance().setScreen(new AccessibilityOnboardingScreen(options));
                    QuickPlay.connect(Minecraft.getInstance(), qp, reload, realms);
                }
            }
            """
        )
        java(
            "SkyMixin.java",
            """
            package com.example;

            import com.mojang.blaze3d.vertex.*;
            import net.minecraft.client.Camera;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.renderer.MeshData;
            import net.minecraft.world.phys.Vec3;
            import org.joml.Matrix4f;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(LevelRenderer.class)
            public abstract class SkyMixin {
                private ClientLevel level;
                private int ticks;
                @Shadow protected abstract MeshData buildClouds(BufferBuilder b, double x, double y, double z, Vec3 color);

                @Inject(method = "renderSky", at = @At("HEAD"))
                private void onSky(PoseStack poseStack, Matrix4f proj, float pt, Camera cam, boolean foggy, Runnable setup, CallbackInfo ci) {
                    if (this.level.effects().renderSky(level, ticks, pt, poseStack, cam, proj, foggy, setup)) return;
                    if (pt > 0.5F) {
                        BufferBuilder bufferbuilder = Tesselator.getInstance().getBuilder();
                        bufferbuilder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
                        poseStack.pushPose();
                        poseStack.popPose();
                    }
                    BufferBuilder cloudBuf = Tesselator.getInstance().getBuilder();
                    MeshData cloudMesh = this.buildClouds(cloudBuf, 0, 0, 0, Vec3.ZERO);
                }

                @Inject(method = "renderClouds", at = @At("HEAD"))
                private void onClouds(PoseStack poseStack, Matrix4f proj, float pt, double x, double y, double z, CallbackInfo ci) {
                    if (this.level.effects().renderClouds(level, ticks, pt, poseStack, x, y, z, proj)) return;
                }
            }
            """
        )

        StructuralRefactorPass().apply(tempDir)

        val screen = read("CustomOnboardingScreen.java")
        val mixin = read("SkyMixin.java")

        assertTrue(screen.contains("private FocusableTextWidget titleWidget;"), screen)
        assertTrue(screen.contains("new FocusableTextWidget(this.width, this.title, this.font)"), screen)
        assertTrue(screen.contains("CommonButtons.language(150, b -> {}, false)"), screen)
        assertTrue(screen.contains("new AccessibilityOnboardingScreen(options, () ->"), screen)
        assertTrue(screen.contains("QuickPlay.connect(Minecraft.getInstance(), qp, realms)"), screen)

        assertTrue(mixin.contains("MeshData buildClouds(Tesselator b,"), mixin)
        assertTrue(mixin.contains("this.buildClouds(Tesselator.getInstance(), 0, 0, 0, Vec3.ZERO)"), mixin)
        assertFalse(mixin.contains("getBuilder()"), mixin)
        assertTrue(mixin.contains("private void onSky(Matrix4f modporter\$frustumMatrix, Matrix4f proj,"), mixin)
        assertTrue(mixin.contains("PoseStack poseStack = new PoseStack();"), mixin)
        assertTrue(mixin.contains("renderSky(level, ticks, pt, modporter\$frustumMatrix, cam, proj, foggy, setup)"), mixin)
        assertTrue(mixin.contains("private void onClouds(PoseStack poseStack, Matrix4f modporter\$frustumMatrix, Matrix4f proj,"), mixin)
        assertTrue(mixin.contains("renderClouds(level, ticks, pt, poseStack, x, y, z, modporter\$frustumMatrix, proj)"), mixin)
    }

    @Test
    fun `entities, hoppers, zombies, spawn placements, blocks, items, advancements, and waterlogged super calls`() {
        seedModMain(
            """
            modEventBus.addListener(SetupHandler::onSetup);
            """.trimIndent()
        )
        java(
            "SetupHandler.java",
            """
            package com.example;

            import net.minecraft.world.entity.SpawnPlacements;
            import net.minecraft.world.entity.SpawnPlacementTypes;
            import net.minecraft.world.entity.monster.Monster;
            import net.minecraft.world.level.levelgen.Heightmap;
            import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;

            public class SetupHandler {
                public static void onSetup(FMLCommonSetupEvent event) {
                    SpawnPlacements.register(null, SpawnPlacementTypes.ON_GROUND, Heightmap.Types.WORLD_SURFACE, Monster::checkMonsterSpawnRules);
                }
            }
            """
        )
        java(
            "CustomProjectile.java",
            """
            package com.example;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.projectile.ThrowableItemProjectile;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;

            public abstract class CustomProjectile extends ThrowableItemProjectile {
                protected CustomProjectile(EntityType<? extends ThrowableItemProjectile> type, Level level) { super(type, level); }

                public ItemStack readHeld(BlockEntity be, BlockPos pos) {
                    if (this.level.isClientSide) return ItemStack.EMPTY;
                    return this.getItemRaw();
                }
            }
            """
        )
        java(
            "CustomZombieMob.java",
            """
            package com.example;

            import net.minecraft.core.BlockPos;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.DifficultyInstance;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.monster.Zombie;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.NaturalSpawner;
            import net.minecraft.world.phys.Vec3;
            import net.neoforged.neoforge.event.EventHooks;

            public abstract class CustomZombieMob extends Zombie {
                protected CustomZombieMob(EntityType<? extends Zombie> type, Level level) { super(type, level); }

                public boolean trySummon(ServerLevel serverlevel, LivingEntity living, BlockPos pos, EntityType<?> et, DifficultyInstance diff) {
                    net.neoforged.neoforge.event.entity.living.ZombieEvent.SummonAidEvent event = EventHooks.fireZombieSummonAid(this, level(), 0, 0, 0, living, 0.1D);
                    if (event.getResult() == net.neoforged.bus.api.TriState.FALSE) return true;
                    if (event.getResult() == net.neoforged.bus.api.TriState.TRUE || living != null) {
                        Zombie z = event.getCustomSummonedAid() != null && event.getResult() == net.neoforged.bus.api.TriState.TRUE ? event.getCustomSummonedAid() : null;
                        SpawnPlacements.Type t = SpawnPlacements.getPlacementType(et);
                        if (NaturalSpawner.isSpawnPositionOk(t, this.level(), pos, et)) {
                            z.finalizeSpawn(serverlevel, diff, MobSpawnType.REINFORCEMENT, (SpawnGroupData) null, (CompoundTag) null);
                        }
                    }
                    return true;
                }

                @Override
                public double getMyRidingOffset() {
                    return super.getMyRidingOffset() - 0.45D;
                }
            }
            """
        )
        java(
            "CustomHopperTile.java",
            """
            package com.example;

            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.Hopper;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.shapes.VoxelShape;
            import net.neoforged.neoforge.items.VanillaInventoryCodeHooks;

            public abstract class CustomHopperTile extends BlockEntity implements Hopper {
                protected CustomHopperTile(BlockPos pos, BlockState state) { super(null, pos, state); }

                public Object probe(Level level) {
                    VoxelShape s = this.getSuckShape();
                    return VanillaInventoryCodeHooks.getItemHandler(level, 0, 0, 0, Direction.UP);
                }
            }
            """
        )
        java(
            "ConcreteHopperTile.java",
            """
            package com.example;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.Hopper;
            import net.minecraft.world.level.block.state.BlockState;

            public abstract class ConcreteHopperTile extends BlockEntity implements Hopper {
                protected ConcreteHopperTile(BlockPos pos, BlockState state) { super(null, pos, state); }
            }
            """
        )
        java(
            "ImplHopperTile.java",
            """
            package com.example;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.Hopper;
            import net.minecraft.world.level.block.state.BlockState;

            public class ImplHopperTile extends BlockEntity implements Hopper {
                public ImplHopperTile(BlockPos pos, BlockState state) { super(null, pos, state); }
                @Override public double getLevelX() { return 0; }
                @Override public double getLevelY() { return 0; }
                @Override public double getLevelZ() { return 0; }
            }
            """
        )
        java(
            "WearableCrownItem.java",
            """
            package com.example;

            import com.google.common.collect.ImmutableMultimap;
            import com.google.common.collect.Multimap;
            import net.minecraft.core.Holder;
            import net.minecraft.core.NonNullList;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.chat.Component;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.ai.attributes.Attribute;
            import net.minecraft.world.entity.ai.attributes.AttributeModifier;
            import net.minecraft.world.entity.ai.attributes.Attributes;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.inventory.tooltip.BundleTooltip;
            import net.minecraft.world.inventory.tooltip.TooltipComponent;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.enchantment.EnchantmentHelper;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.event.entity.player.AdvancementEvent;
            import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
            import java.util.List;
            import java.util.Optional;

            public class WearableCrownItem extends SwordItem implements Equipable {
                private final Multimap<Holder<Attribute>, AttributeModifier> defaultModifiers;

                public WearableCrownItem(Tier tier, int dmg, float speed, Properties props) {
                    super(tier, props.attributes(createAttributes(tier, dmg, speed)));
                    ImmutableMultimap.Builder<Holder<Attribute>, AttributeModifier> builder = ImmutableMultimap.builder();
                    builder.put(Attributes.ATTACK_DAMAGE, new AttributeModifier(BASE_ATTACK_DAMAGE_UUID, "Weapon", dmg, AttributeModifier.Operation.ADD_VALUE));
                    builder.put(Attributes.ATTACK_SPEED, new AttributeModifier(BASE_ATTACK_SPEED_UUID, "Weapon", speed, AttributeModifier.Operation.ADD_VALUE));
                    this.defaultModifiers = builder.build();
                }

                @Override
                public Multimap<Holder<Attribute>, AttributeModifier> getDefaultAttributeModifiers(EquipmentSlot slot) {
                    return slot == EquipmentSlot.MAINHAND ? this.defaultModifiers : super.getDefaultAttributeModifiers(slot);
                }

                @Override
                public EquipmentSlot getEquipmentSlot() { return EquipmentSlot.HEAD; }

                public SoundEvent getEquipSound() { return SoundEvents.ARMOR_EQUIP_LEATHER.value(); }

                public void checkCombat(Player player, LivingEntity target, AdvancementEvent.AdvancementProgressEvent advEv, ItemTooltipEvent tipEv, Item.TooltipContext tipCtx) {
                    target.hurt(target.damageSources().playerAttack(player), EnchantmentHelper.getDamageBonus(player.getMainHandItem(), target.getMobType()) + 1.0F);
                    if (advEv.getAdvancement().getDisplay() != null) {
                        CompoundTag tag = tipEv.getItemStack().getTag();
                        long gt = tipCtx.getGameTime();
                    }
                }

                @Override
                public Optional<TooltipComponent> getTooltipImage(ItemStack stack) {
                    return Optional.of(new BundleTooltip(NonNullList.create(), 0));
                }
            }
            """
        )
        java(
            "CustomBlocks.java",
            """
            package com.example;

            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.tags.FluidTags;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.enchantment.EnchantmentHelper;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.level.block.PressurePlateBlock.Sensitivity;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.block.state.properties.BlockSetType;
            import net.minecraft.world.level.block.state.properties.WoodType;
            import net.minecraft.world.level.material.FlowingFluid;
            import net.minecraft.world.level.material.Fluid;
            import net.minecraft.world.level.material.FluidState;
            import net.minecraft.world.level.material.PushReaction;
            import net.minecraft.world.level.pathfinder.PathComputationType;
            import java.util.function.Supplier;

            public class CustomBlocks {
                public static Block makeSand() {
                    BlockBehaviour.Properties p = BlockBehaviour.Properties.of().liquid().pushReaction(PushReaction.DESTROY);
                    return new FallingBlock(p);
                }
                public static class MyGate extends FenceGateBlock {
                    public MyGate(BlockBehaviour.Properties p) { super(p, WoodType.OAK); }
                }
                public static class MyPlate extends PressurePlateBlock {
                    public MyPlate(BlockBehaviour.Properties p) { super(Sensitivity.MOBS, p, BlockSetType.STONE); }
                }
                public static class MyButton extends ButtonBlock {
                    public MyButton(BlockBehaviour.Properties p) { super(p, BlockSetType.STONE, 20, false); }
                }
                public static class MyFluidBlock extends LiquidBlock {
                    public MyFluidBlock(Supplier<? extends FlowingFluid> f, BlockBehaviour.Properties p) { super(f, p); }
                }
                public static class MyWaterSlab extends SlabBlock implements SimpleWaterloggedBlock {
                    public MyWaterSlab(BlockBehaviour.Properties p) { super(p); }
                    @Override
                    public boolean canPlaceLiquid(Player player, BlockGetter g, BlockPos pos, BlockState state, Fluid fluid) {
                        return SimpleWaterloggedBlock.super.canPlaceLiquid(g, pos, state, fluid);
                    }
                    public ItemStack getCloneItemStack(BlockGetter g, BlockPos pos, BlockState state) {
                        return super.getCloneItemStack(g, pos, state);
                    }
                    @Override
                    public boolean isPathfindable(BlockState s, BlockGetter g, BlockPos pos, PathComputationType t) {
                        return g.getFluidState(pos).is(FluidTags.WATER);
                    }
                }
                public static class MyCrop extends CropBlock {
                    public MyCrop(BlockBehaviour.Properties p) { super(p); }
                    @Override
                    public void randomTick(BlockState customStateVar, ServerLevel lvl, BlockPos pos, RandomSource rnd) {
                        float f = getGrowthSpeed(this, lvl, pos);
                    }
                }
                public static void checkEntityHelpers(Entity e, Level level) {
                    if (e instanceof LivingEntity && !EnchantmentHelper.hasFrostWalker((LivingEntity) e)) {}
                    if (e.canChangeDimensions()) {}
                }
            }
            """
        )

        TextReplacementPass(MappingDatabase.loadDefault()).apply(tempDir)
        StructuralRefactorPass().apply(tempDir)

        val modMain = read("ExampleMod.java")
        val setup = read("SetupHandler.java")
        val proj = read("CustomProjectile.java")
        val zombie = read("CustomZombieMob.java")
        val hopperAbs = read("CustomHopperTile.java")
        val hopperConcrete = read("ImplHopperTile.java")
        val crown = read("WearableCrownItem.java")
        val blocks = read("CustomBlocks.java")

        assertTrue(modMain.contains("modEventBus.addListener(SetupHandler::modporter\$registerSpawnPlacements)"), modMain)
        assertTrue(setup.contains("RegisterSpawnPlacementsEvent event"), setup)
        assertFalse(setup.contains("SpawnPlacements.register("), setup)

        assertTrue(proj.contains("this.level().isClientSide"), proj)
        assertTrue(proj.contains("this.getItem()"), proj)
        assertFalse(proj.contains("getItemRaw()"), proj)

        assertFalse(zombie.contains("SummonAidEvent"), zombie)
        assertFalse(zombie.contains("fireZombieSummonAid"), zombie)
        assertTrue(zombie.contains("SpawnPlacementType t = SpawnPlacements.getPlacementType(et);"), zombie)
        assertTrue(zombie.contains("SpawnPlacements.isSpawnPositionOk(et, this.level(), pos)"), zombie)
        assertTrue(zombie.contains("z.finalizeSpawn(serverlevel, diff, MobSpawnType.REINFORCEMENT, (SpawnGroupData) null)"), zombie)
        assertTrue(zombie.contains("super.getVehicleAttachmentPoint(vehicle).y"), zombie)

        assertTrue(hopperAbs.contains("Shapes.create(this.getSuckAabb())"), hopperAbs)
        assertTrue(hopperAbs.contains("LegacyInventoryCodeHooks.getItemHandler("), hopperAbs)
        assertTrue(compatDir().resolve("LegacyInventoryCodeHooks.java").exists())
        assertTrue(hopperConcrete.contains("public boolean isGridAligned()"), hopperConcrete)

        assertFalse(crown.contains("ImmutableMultimap"), crown)
        assertFalse(crown.contains("defaultModifiers"), crown)
        assertFalse(crown.contains("getDefaultAttributeModifiers(EquipmentSlot"), crown)
        assertTrue(crown.contains("public Holder<SoundEvent> getEquipSound() { return SoundEvents.ARMOR_EQUIP_LEATHER; }"), crown)
        assertTrue(crown.contains("EnchantmentHelper.modifyDamage("), crown)
        assertTrue(crown.contains("advEv.getAdvancement().value().display().orElse(null)"), crown)
        assertTrue(crown.contains("tipEv.getItemStack().getOrDefault("), crown)
        assertTrue(crown.contains("tipCtx.level() != null ? tipCtx.level().getGameTime() : 0L"), crown)
        assertTrue(crown.contains("new BundleTooltip(new net.minecraft.world.item.component.BundleContents(NonNullList.create()))"), crown)

        assertTrue(blocks.contains("Properties.of().liquid()"), "Properties.liquid() must not become getFluidState():\n$blocks")
        assertTrue(blocks.contains("ColoredFallingBlock("), blocks)
        assertTrue(blocks.contains("super(WoodType.OAK, p)"), blocks)
        assertTrue(blocks.contains("super(BlockSetType.STONE, p)"), blocks)
        assertTrue(blocks.contains("super(BlockSetType.STONE, 20, p)"), blocks)
        assertTrue(blocks.contains("super(f.get(), p)"), blocks)
        assertTrue(blocks.contains("SimpleWaterloggedBlock.super.canPlaceLiquid(player, g, pos, state, fluid)"), blocks)
        assertTrue(blocks.contains("ItemStack getCloneItemStack("), blocks)
        assertTrue(blocks.contains("s.getFluidState().is(FluidTags.WATER)"), blocks)
        assertTrue(blocks.contains("getGrowthSpeed(customStateVar, lvl, pos)"), blocks)
        assertTrue(blocks.contains("((LivingEntity) e).getItemBySlot(EquipmentSlot.FEET)"), blocks)
        assertTrue(blocks.contains("e.canChangeDimensions(level, level)"), blocks)
    }
}
