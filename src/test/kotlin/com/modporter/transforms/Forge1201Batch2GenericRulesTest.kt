package com.modporter.transforms

import com.modporter.core.transforms.ast.AstTransformPass
import com.modporter.core.transforms.build.BuildSystemPass
import com.modporter.core.transforms.structural.DeferredHolderOptionalCalls
import com.modporter.core.transforms.structural.LegacyItemDamageCallbackMigration
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.mapping.MappingDatabase
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1201Batch2GenericRulesTest {
    @TempDir lateinit var directory: Path

    private fun writeJava(relPath: String, content: String): Path {
        val file = directory.resolve("src/main/java/$relPath")
        file.parent.createDirectories()
        file.writeText(content.trimIndent())
        return file
    }

    @Test
    fun `BuildSystemPass removes ForgeGradle fg repository from exclusiveContent while keeping comments and other repos`() {
        directory.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.20.1
            forge_version=47.2.0
            mod_id=examplemod
            """.trimIndent()
        )
        val buildGradle = directory.resolve("build.gradle")
        buildGradle.writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '[6.0,6.2)'
            }
            repositories {
                exclusiveContent {
                    forRepository {
                        maven { url = "https://api.modrinth.com/maven" }
                    }
                    // forRepositories(fg.repository)
                    forRepositories(fg.repository)
                    forRepositories(mavenCentral(), fg.repository)
                    forRepositories fg.repository
                    forRepositories(mavenLocal())
                    filter { includeGroup "maven.modrinth" }
                }
            }
            dependencies {
                minecraft "net.minecraftforge:forge:1.20.1-47.2.0"
            }
            """.trimIndent()
        )

        val result = BuildSystemPass(offlineMode = true).apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val migrated = buildGradle.readText()
        assertTrue(migrated.contains("// forRepositories(fg.repository)"), migrated)
        assertTrue(migrated.contains("forRepositories(mavenCentral())"), migrated)
        assertTrue(migrated.contains("forRepositories(mavenLocal())"), migrated)
        assertFalse(Regex("""(?m)^[ \t]*forRepositories\s*\(\s*fg\.repository\s*\)""").containsMatchIn(migrated), migrated)
        assertFalse(Regex("""(?m)^[ \t]*forRepositories\s+fg\.repository""").containsMatchIn(migrated), migrated)
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.build.remove-fg-repository" })
    }

    @Test
    fun `LegacyItemDamageCallbackMigration migrates unused and entity-accept callbacks on Item subclasses`() {
        val unusedFile = writeJava(
            "example/LegacyTomeItem.java",
            """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class LegacyTomeItem extends Item {
                public LegacyTomeItem(Properties props) { super(props); }
                @Override
                public <T extends LivingEntity> int damageItem(ItemStack stack, int amount, T entity, Consumer<T> onBroken) {
                    return 0;
                }
            }
            """
        )
        val acceptFile = writeJava(
            "example/BreakAwareItem.java",
            """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.SwordItem;
            import net.minecraft.world.item.Tier;
            import net.minecraft.world.item.ItemStack;
            public class BreakAwareItem extends SwordItem {
                public BreakAwareItem(Tier tier, Properties props) { super(tier, props); }
                @Override
                public <T extends LivingEntity> int damageItem(ItemStack stack, int amount, T entity, Consumer<T> onBroken) {
                    if (amount > 10) {
                        onBroken.accept(entity);
                        return 0;
                    }
                    return super.damageItem(stack, amount, entity, onBroken);
                }
            }
            """
        )
        val unrelatedFile = writeJava(
            "example/UnrelatedHelper.java",
            """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public class UnrelatedHelper {
                public <T extends LivingEntity> int damageItem(ItemStack stack, int amount, T entity, Consumer<T> onBroken) {
                    return 0;
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(unusedFile.readText().contains("Consumer<Item> onBroken"), unusedFile.readText())
        val acceptText = acceptFile.readText()
        assertTrue(acceptText.contains("Consumer<Item> onBroken"), acceptText)
        assertTrue(acceptText.contains("onBroken.accept(stack.getItem())"), acceptText)
        assertTrue(acceptText.contains("import net.minecraft.world.item.Item;"), acceptText)
        assertTrue(unrelatedFile.readText().contains("Consumer<T> onBroken"), unrelatedFile.readText())
        assertTrue(result.changes.any { it.ruleId == LegacyItemDamageCallbackMigration.RULE_ID })
    }

    @Test
    fun `LegacyItemDamageCallbackMigration explicitly refuses non-lossless callback uses`() {
        val refusingFile = writeJava(
            "example/RefusedCallbackItem.java",
            """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class RefusedCallbackItem extends Item {
                public RefusedCallbackItem(Properties props) { super(props); }
                private <T extends LivingEntity> void defer(Consumer<T> callback) {}
                @Override
                public <T extends LivingEntity> int damageItem(ItemStack stack, int amount, T entity, Consumer<T> onBroken) {
                    defer(onBroken);
                    return amount;
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(
            result.errors.any { it.contains("[NON_LOSSLESS_FEATURE]") && it.contains("RefusedCallbackItem.java") },
            result.errors.joinToString("\n")
        )
        assertTrue(refusingFile.readText().contains("Consumer<T> onBroken"), refusingFile.readText())
    }

    @Test
    fun `DeferredHolderOptionalCalls migrates proven DeferredHolder receivers and leaves Optional or shadowed names intact`() {
        writeJava(
            "example/ModItems.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredBlock;
            import net.minecraft.world.level.block.Block;
            public class ModItems {
                public static final DeferredHolder<Item, Item> TOME = null;
                public static final DeferredBlock<Block> PEDESTAL = null;
            }
            """
        )
        val consumerFile = writeJava(
            "example/HolderUsers.java",
            """
            package example;
            import java.util.Optional;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            public class HolderUsers {
                public static final DeferredHolder<Item, Item> LOCAL_TOME = null;
                public void useHolders(Optional<Item> opt, Object unknown) {
                    LOCAL_TOME.ifPresent(item -> {});
                    if (LOCAL_TOME.isPresent()) {
                        ModItems.TOME.orElse(null);
                        ModItems.PEDESTAL.map(Object::toString);
                    }
                    opt.ifPresent(item -> {});
                    if (opt.isPresent()) {}
                    Optional<String> LOCAL_TOME = Optional.empty();
                    LOCAL_TOME.ifPresent(s -> {});
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = consumerFile.readText()
        assertTrue(text.contains("LOCAL_TOME.asOptional().ifPresent(item -> {})"), text)
        assertTrue(text.contains("if (LOCAL_TOME.isBound())"), text)
        assertTrue(text.contains("ModItems.TOME.asOptional().orElse(null)"), text)
        assertTrue(text.contains("ModItems.PEDESTAL.asOptional().map(Object::toString)"), text)
        assertTrue(text.contains("opt.ifPresent(item -> {})"), text)
        assertTrue(text.contains("if (opt.isPresent())"), text)
        assertTrue(text.contains("Optional<String> LOCAL_TOME = Optional.empty();\n        LOCAL_TOME.ifPresent(s -> {})") ||
            Regex("""Optional<String>\s+LOCAL_TOME\s*=\s*Optional\.empty\(\);\s*LOCAL_TOME\.ifPresent\(s -> \{\}\);""").containsMatchIn(text), text)
        assertTrue(result.changes.any { it.ruleId == DeferredHolderOptionalCalls.RULE_ID })
    }

    @Test
    fun `SelectionListConstructorTransformer preserves computed height parameter and rewrites legacy bounds getters`() {
        val listFile = writeJava(
            "example/SearchList.java",
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            public class SearchList extends ObjectSelectionList<SearchList.Entry> {
                public SearchList(Minecraft mc, int x, int y, int width, int height, int slotHeight) {
                    super(mc, width, height, y, y + height, slotHeight);
                    setLeftPos(x);
                }
                protected int barX() { return getLeft() + getWidth(); }
                protected int topY() { return getTop(); }
                public static class Entry extends ObjectSelectionList.Entry<Entry> {}
            }
            """
        )
        val shadowedFile = writeJava(
            "example/ShadowedList.java",
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            public class ShadowedList extends ObjectSelectionList<ShadowedList.Entry> {
                public ShadowedList(Minecraft mc, int width, int height, int top, int bottom, int slotHeight) {
                    super(mc, width, height, top, bottom, slotHeight);
                }
                public int getLeft() { return 42; }
                public int readLeft() { return getLeft(); }
                public static class Entry extends ObjectSelectionList.Entry<Entry> {}
            }
            """
        )

        val result = AstTransformPass(MappingDatabase.loadDefault()).apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val listText = listFile.readText()
        assertTrue(listText.contains("int x, int y, int width, int height, int slotHeight"), listText)
        assertTrue(listText.contains("super(mc, width, height, y, slotHeight);"), listText)
        assertTrue(listText.contains("setX(x);"), listText)
        assertTrue(listText.contains("return getX() + getWidth();"), listText)
        assertTrue(listText.contains("return getY();"), listText)
        assertFalse(listText.contains("setLeftPos"), listText)
        assertFalse(listText.contains("getLeft()"), listText)
        assertFalse(listText.contains("getTop()"), listText)
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.ast.selection-list-widget-bounds" })

        val shadowedText = shadowedFile.readText()
        assertTrue(shadowedText.contains("return getLeft();"), shadowedText)
        assertFalse(shadowedText.contains("int bottom"), shadowedText)
    }

    @Test
    fun `SimpleChannel resolves same-class and same-package modid, instance handlers, write encoders, and sender cast precedence`() {
        val mainMod = writeJava(
            "example/CompassMod.java",
            """
            package example;
            import example.net.SearchPacket;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
            @Mod(CompassMod.MODID)
            public class CompassMod {
                public static final String MODID = "compassmod";
                public static SimpleChannel network;
                public CompassMod(IEventBus modEventBus, ModContainer modContainer) {
                    modEventBus.addListener(this::setup);
                }
                private void setup(FMLCommonSetupEvent event) {
                    network = NetworkRegistry.newSimpleChannel(ResourceLocation.fromNamespaceAndPath(CompassMod.MODID, "main"), () -> "1", s -> true, s -> true);
                    network.registerMessage(0, SearchPacket.class, SearchPacket::toBytes, SearchPacket::new, SearchPacket::handle);
                }
            }
            """
        )
        val packet = writeJava(
            "example/net/SearchPacket.java",
            """
            package example.net;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.server.level.ServerPlayer;
            import net.neoforged.neoforge.network.handling.IPayloadContext;
            public class SearchPacket {
                public SearchPacket() {}
                public SearchPacket(FriendlyByteBuf buf) {}
                public void write(FriendlyByteBuf buf) {}
                public void handle(IPayloadContext ctx) {
                    ctx.enqueueWork(() -> {
                        var pos = (ServerPlayer) ctx.player().blockPosition();
                        ((NetworkEvent.Context) ctx.get()).enqueueWork(() -> {
                            ServerPlayer sender = ((NetworkEvent.Context) ctx.get()).getSender();
                        });
                    });
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))

        val modNetwork = directory.resolve("src/main/java/example/net/ModNetwork.java")
        assertTrue(modNetwork.exists(), "ModNetwork.java should be generated")
        val modNetworkText = modNetwork.readText()
        assertTrue(modNetworkText.contains("event.registrar(example.CompassMod.MODID)"), modNetworkText)
        assertTrue(modNetworkText.contains("(payload, context) -> payload.handle(context)"), modNetworkText)

        val packetText = packet.readText()
        assertTrue(packetText.contains("implements CustomPacketPayload"), packetText)
        assertTrue(packetText.contains("packet.write(buf)"), packetText)
        assertTrue(packetText.contains("((ServerPlayer) ctx.player()).blockPosition()"), packetText)
        assertFalse(packetText.contains("NetworkEvent.Context"), packetText)

        val mainText = mainMod.readText()
        assertTrue(mainText.contains("ModNetwork::register"), mainText)
        assertFalse(mainText.contains("SimpleChannel"), mainText)
        assertFalse(mainText.contains("registerMessage"), mainText)
    }

    @Test
    fun `VanillaGuiOverlay maps BOSS_EVENT_PROGRESS and other 1-to-1 Forge layers to VanillaGuiLayers`() {
        val clientFile = writeJava(
            "example/ClientOverlay.java",
            """
            package example;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
            import net.neoforged.neoforge.client.gui.overlay.VanillaGuiOverlay;
            @EventBusSubscriber(modid = "example")
            public class ClientOverlay {
                @SubscribeEvent
                public static void registerOverlay(RegisterGuiLayersEvent event) {
                    event.registerAbove(VanillaGuiOverlay.BOSS_EVENT_PROGRESS.id(), "hud_boss", (gui, g, pt, w, h) -> {});
                    event.registerBelow(VanillaGuiOverlay.JUMP_BAR.id(), "hud_jump", (gui, g, pt, w, h) -> {});
                    event.registerAbove(VanillaGuiOverlay.POTION_ICONS.id(), "hud_fx", (gui, g, pt, w, h) -> {});
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = clientFile.readText()
        assertTrue(text.contains("VanillaGuiLayers.BOSS_OVERLAY"), text)
        assertTrue(text.contains("VanillaGuiLayers.JUMP_METER"), text)
        assertTrue(text.contains("VanillaGuiLayers.EFFECTS"), text)
        assertFalse(text.contains("VanillaGuiOverlay"), text)
    }

    @Test
    fun `BlockEntity energy capability migration supports Capabilities ENERGY and EnergyStorage BLOCK`() {
        writeJava(
            "example/EnergyMod.java",
            """
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            @Mod("energymod")
            public class EnergyMod {
                public EnergyMod(IEventBus modEventBus, ModContainer container) {
                    ModBlockEntities.BLOCK_ENTITIES.register(modEventBus);
                }
            }
            """
        )
        val tile = writeJava(
            "example/ChargerBlockEntity.java",
            """
            package example;
            import javax.annotation.Nullable;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.capabilities.Capability;
            import net.neoforged.neoforge.common.util.LazyOptional;
            import net.neoforged.neoforge.energy.EnergyStorage;
            import net.neoforged.neoforge.energy.IEnergyStorage;
            public class ChargerBlockEntity extends BlockEntity {
                private final EnergyStorage energy = new EnergyStorage(10000);
                private final LazyOptional<IEnergyStorage> energyCap = LazyOptional.of(() -> energy);
                public ChargerBlockEntity(BlockPos pos, BlockState state) {
                    super(ModBlockEntities.CHARGER.get(), pos, state);
                }
                @Override
                public <T> LazyOptional<T> getCapability(Capability<T> cap, @Nullable Direction side) {
                    if (cap == Capabilities.ENERGY) {
                        return energyCap.cast();
                    }
                    return super.getCapability(cap, side);
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val tileText = tile.readText()
        assertTrue(tileText.contains("Capabilities.EnergyStorage.BLOCK"), tileText)
        assertTrue(tileText.contains("registerCapabilities(RegisterCapabilitiesEvent event)"), tileText)
        assertFalse(tileText.contains("Capabilities.ENERGY"), tileText)
    }

    @Test
    fun `LegacyEntityAndPotionApis migrates null-tag finalizeSpawn, BehaviorUtils lockGaze, and Potions holder locals with negative guards`() {
        val file = writeJava(
            "example/GuardHelpers.java",
            """
            package example;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.DifficultyInstance;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.MobSpawnType;
            import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
            import net.minecraft.world.item.alchemy.Potion;
            import net.minecraft.world.item.alchemy.PotionContents;
            import net.minecraft.world.item.alchemy.Potions;
            import net.minecraft.world.level.ServerLevelAccessor;
            public class GuardHelpers {
                public void spawn(Mob mob, ServerLevelAccessor level, DifficultyInstance diff, CompoundTag tag) {
                    mob.finalizeSpawn(level, diff, MobSpawnType.STRUCTURE, null, null);
                    mob.finalizeSpawn(level, diff, MobSpawnType.STRUCTURE, null, tag);
                }
                public void walk(LivingEntity a, LivingEntity b) {
                    BehaviorUtils.lockGazeAndWalkToEachOther(a, b, 0.5F);
                }
                public PotionContents heal(boolean low, Potion custom) {
                    Potion potion = Potions.REGENERATION;
                    if (low) {
                        potion = Potions.HEALING;
                    }
                    Potion raw = custom;
                    raw.getEffects();
                    return new PotionContents(BuiltInRegistries.POTION.wrapAsHolder(potion));
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = file.readText()
        assertTrue(text.contains("mob.finalizeSpawn(level, diff, MobSpawnType.STRUCTURE, null);"), text)
        assertTrue(text.contains("mob.finalizeSpawn(level, diff, MobSpawnType.STRUCTURE, null, tag);"), text)
        assertTrue(text.contains("BehaviorUtils.lockGazeAndWalkToEachOther(a, b, 0.5F, 2);"), text)
        assertTrue(text.contains("Holder<Potion> potion = Potions.REGENERATION;"), text)
        assertTrue(text.contains("new PotionContents(potion)"), text)
        assertTrue(text.contains("Potion raw = custom;"), text)
        assertTrue(text.contains("import net.minecraft.core.Holder;"), text)
    }

    @Test
    fun `ModelEvent RegisterAdditional with arbitrary parameter name and ModelManager getModel wrap standalone ModelResourceLocation`() {
        val file = writeJava(
            "example/ClientModels.java",
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.event.ModelEvent;
            public class ClientModels {
                public static void onModelRegister(ModelEvent.RegisterAdditional e) {
                    e.register(ResourceLocation.fromNamespaceAndPath("example", "arrow"));
                }
                public static Object lookup() {
                    return Minecraft.getInstance().getModelManager().getModel(ResourceLocation.fromNamespaceAndPath("example", "arrow"));
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = file.readText()
        assertTrue(text.contains("e.register(ModelResourceLocation.standalone(ResourceLocation.fromNamespaceAndPath(\"example\", \"arrow\")))"), text)
        assertTrue(text.contains("getModel(ModelResourceLocation.standalone(ResourceLocation.fromNamespaceAndPath(\"example\", \"arrow\")))"), text)
        assertTrue(text.contains("import net.minecraft.client.resources.model.ModelResourceLocation;"), text)
    }

    @Test
    fun `TextReplacementPass preserves onEntityItemPickupEvent identifiers and migrates EquipmentSlot LootItemConditionalFunction`() {
        val eventsFile = writeJava(
            "example/PickupListener.java",
            """
            package example;
            import net.minecraftforge.event.entity.player.EntityItemPickupEvent;
            public class PickupListener {
                public void onEntityItemPickupEvent(EntityItemPickupEvent event) {}
            }
            """
        )
        val lootFile = writeJava(
            "example/SlotFunction.java",
            """
            package example;
            import com.google.gson.JsonDeserializationContext;
            import com.google.gson.JsonObject;
            import com.google.gson.JsonSerializationContext;
            import net.minecraft.util.GsonHelper;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.storage.loot.LootContext;
            import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
            import net.minecraft.world.level.storage.loot.functions.LootItemFunctionType;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            public class SlotFunction extends LootItemConditionalFunction {
                final EquipmentSlot slot;
                SlotFunction(LootItemCondition[] pConditions, EquipmentSlot slot) {
                    super(pConditions);
                    this.slot = slot;
                }
                @Override protected ItemStack run(ItemStack stack, LootContext ctx) { return stack; }
                @Override public LootItemFunctionType getType() { return null; }
                public static class Serializer extends LootItemConditionalFunction.Serializer<SlotFunction> {
                    public void serialize(JsonObject pJson, SlotFunction pValue, JsonSerializationContext pCtx) {
                        super.serialize(pJson, pValue, pCtx);
                        pJson.addProperty("slot", pValue.slot.getName());
                    }
                    public SlotFunction deserialize(JsonObject pObject, JsonDeserializationContext pCtx, LootItemCondition[] pConditions) {
                        return new SlotFunction(pConditions, EquipmentSlot.byName(GsonHelper.getAsString(pObject, "slot")));
                    }
                }
            }
            """
        )

        val result = com.modporter.core.transforms.text.TextReplacementPass(MappingDatabase.loadDefault()).apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val eventsText = eventsFile.readText()
        assertTrue(eventsText.contains("public void onEntityItemPickupEvent(ItemEntityPickupEvent.Pre event)"), eventsText)
        assertTrue(eventsText.contains("import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;"), eventsText)

        val lootText = lootFile.readText()
        assertTrue(lootText.contains("MapCodec<SlotFunction> CODEC"), lootText)
        assertTrue(lootText.contains("EquipmentSlot.CODEC.fieldOf(\"slot\").forGetter(o -> o.slot)"), lootText)
        assertTrue(lootText.contains("SlotFunction(java.util.List<LootItemCondition> pConditions, EquipmentSlot slot)"), lootText)
        assertFalse(lootText.contains("class Serializer"), lootText)
    }

    @Test
    fun `BuildSystemPass strips orphaned CurseGradle plugin and retargets reobfArtifact boilerplate`() {
        val buildGradle = directory.resolve("build.gradle")
        buildGradle.writeText(
            """
            buildscript {
                repositories {
                    maven { url = 'https://maven.minecraftforge.net' }
                }
                dependencies {
                    classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+'
                    classpath "gradle.plugin.com.matthewprenger:CurseGradle:1.4.0"
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply plugin: 'eclipse'
            apply plugin: 'maven-publish'
            apply plugin: "com.matthewprenger.cursegradle"
            apply from: 'https://files.saps.dev/ci/git-md-changelog.gradle'

            apply {
                // M1 workaround
                from "https://raw.githubusercontent.com/mezz/JustEnoughItems/1.18/Forge/buildtools/AppleSiliconSupport.gradle"
            }

            import net.minecraftforge.gradle.common.tasks.SignJar
            task signJar(type: SignJar, dependsOn: jar) {
                inputFile = jar.archivePath
                outputFile = jar.archivePath
            }
            build.dependsOn signJar

            def reobfFile = file("${'$'}buildDir/reobfJar/output.jar")
            def reobfArtifact = artifacts.add('default', reobfFile) {
                type 'jar'
                builtBy 'reobfJar'
            }

            if (ENV.CURSEFORGE_KEY) {
                curseforge {
                    apiKey = ENV.CURSEFORGE_KEY
                    project {
                        id = '12345'
                        changelog = getGitChangelog
                    }
                }
            }
            """.trimIndent()
        )
        directory.resolve("gradle.properties").writeText("minecraft_version=1.20.1\nforge_version=47.2.0\n")

        val result = BuildSystemPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val updated = buildGradle.readText()
        assertFalse(updated.contains("com.matthewprenger.cursegradle"), updated)
        assertFalse(updated.contains("curseforge {"), updated)
        assertFalse(updated.contains("git-md-changelog.gradle"), updated)
        assertFalse(updated.contains("AppleSiliconSupport.gradle"), updated)
        assertFalse(updated.contains("SignJar"), updated)
        assertFalse(updated.contains("signJar"), updated)
        assertFalse(updated.contains("reobfJar"), updated)
        assertTrue(updated.contains("tasks.named('jar').flatMap { it.archiveFile }"), updated)
        assertTrue(updated.contains("builtBy 'jar'"), updated)
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.build.remove-orphaned-cursegradle" })
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.build.remove-orphaned-ci-changelog" })
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.build.remove-forgegradle-apple-silicon-script" })
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.build.remove-forgegradle-signjar" })
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.build.retarget-reobf-artifact" })
    }

    @Test
    fun `LivingTickEvent with final param, mixed private FMLClientSetupEvent, and DeferredHolder generics and method refs migrate cleanly`() {
        val tickFile = writeJava(
            "example/CatHandler.java",
            """
            package example;
            import net.minecraftforge.event.entity.living.LivingEvent;
            import net.neoforged.bus.api.SubscribeEvent;
            public class CatHandler {
                @SubscribeEvent
                static void onTick(final LivingEvent.LivingTickEvent evt) {
                    if (evt.getEntity().tickCount < 5) {}
                }
            }
            """
        )
        val mainFile = writeJava(
            "example/ChestMod.java",
            """
            package example;
            import net.minecraft.client.gui.screens.MenuScreens;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
            public class ChestMod {
                public ChestMod(IEventBus modBus) {
                    modBus.addListener(this::setupClient);
                }
                private void setupClient(final FMLClientSetupEvent event) {
                    MenuScreens.register(null, null);
                    BlockEntityRenderers.register(null, null);
                }
            }
            """
        )
        val regFile = writeJava(
            "example/ModItems.java",
            """
            package example;
            import java.util.EnumMap;
            import java.util.function.Supplier;
            import java.util.stream.Stream;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.DyeColor;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModItems {
                public static final DeferredRegister<Item> ITEMS = null;
                public static final EnumMap<DyeColor, DeferredHolder<BlockItem, BlockItem>> BLOCK_ITEMS = new EnumMap<>(DyeColor.class);
                private static <T extends Item> DeferredHolder<T, T> register(final String name, final Supplier<T> sup) {
                    return ITEMS.register(name, sup);
                }
                public static void populate() {
                    for (final DeferredHolder<Item, Item> item : ITEMS.getEntries()) {}
                }
                public static Stream<Item> streamAll() {
                    return ITEMS.getEntries().stream().flatMap(RegistryObject::stream);
                }
                public static Stream<BlockItem> streamConcrete(java.util.List<DeferredHolder<Item, BlockItem>> list) {
                    return list.stream().flatMap(RegistryObject::stream);
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))

        val tickText = tickFile.readText()
        assertTrue(tickText.contains("static void onTick(final EntityTickEvent.Post evt)"), tickText)
        assertFalse(tickText.contains("LivingTickEvent"), tickText)

        val mainText = mainFile.readText()
        assertTrue(mainText.contains("modBus.addListener(this::setupClient);"), mainText)
        assertTrue(mainText.contains("modBus.addListener(this::modporterRegisterMenuScreens);"), mainText)
        assertTrue(mainText.contains("private void setupClient(final FMLClientSetupEvent event)"), mainText)
        assertTrue(mainText.contains("BlockEntityRenderers.register(null, null);"), mainText)
        assertTrue(mainText.contains("private void modporterRegisterMenuScreens(final RegisterMenuScreensEvent event)"), mainText)
        assertTrue(mainText.contains("event.register(null, null);"), mainText)

        val regText = regFile.readText()
        assertTrue(regText.contains("EnumMap<DyeColor, DeferredHolder<Item, BlockItem>>"), regText)
        assertTrue(regText.contains("private static <T extends Item> DeferredHolder<Item, T> register("), regText)
        assertTrue(regText.contains("for (final DeferredHolder<Item, ? extends Item> item : ITEMS.getEntries())"), regText)
        assertTrue(regText.contains("modporterHolder.getDelegate().value()"), regText)
        assertTrue(regText.contains("list.stream().flatMap(modporterHolder -> modporterHolder.asOptional().stream())"), regText)
    }

    @Test
    fun `LegacySimplePacketWrapperMigration migrates ISimplePacket wrapper hierarchy and refuses external PacketTarget callers`() {
        writeJava(
            "example/DemoMod.java",
            """
            package example;
            public class DemoMod {
                public static final String MOD_ID = "demomod";
            }
            """
        )
        val iface = writeJava(
            "example/net/ISimplePacket.java",
            """
            package example.net;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public interface ISimplePacket {
                void encode(FriendlyByteBuf buf);
                void handle(Supplier<NetworkEvent.Context> context);
            }
            """
        )
        val threadsafe = writeJava(
            "example/net/IThreadsafePacket.java",
            """
            package example.net;
            import java.util.function.Supplier;
            import net.minecraftforge.network.NetworkEvent;
            public interface IThreadsafePacket extends ISimplePacket {
                @Override
                default void handle(Supplier<NetworkEvent.Context> supplier) {
                    NetworkEvent.Context context = supplier.get();
                    context.enqueueWork(() -> handleThreadsafe(context));
                    context.setPacketHandled(true);
                }
                void handleThreadsafe(NetworkEvent.Context context);
            }
            """
        )
        val pkt = writeJava(
            "example/net/SyncStacksPacket.java",
            """
            package example.net;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public class SyncStacksPacket implements IThreadsafePacket {
                public SyncStacksPacket(RegistryFriendlyByteBuf buf) {}
                @Override
                public void encode(RegistryFriendlyByteBuf buf) {}
                @Override
                public void handleThreadsafe(NetworkEvent.Context context) {}
            }
            """
        )
        val wrapper = writeJava(
            "example/net/DemoNetwork.java",
            """
            package example.net;
            import example.DemoMod;
            import java.util.Optional;
            import java.util.function.BiConsumer;
            import java.util.function.Function;
            import java.util.function.Supplier;
            import net.minecraft.core.BlockPos;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.level.chunk.LevelChunk;
            import net.minecraftforge.network.NetworkDirection;
            import net.minecraftforge.network.NetworkEvent;
            import net.minecraftforge.network.NetworkRegistry;
            import net.neoforged.neoforge.network.PacketDistributor;
            import net.minecraftforge.network.simple.SimpleChannel;
            public class DemoNetwork {
                private static DemoNetwork instance = null;
                public final SimpleChannel network;
                private int id = 0;
                private static final String PROTOCOL_VERSION = Integer.toString(1);
                public DemoNetwork() {
                    this.network = NetworkRegistry.ChannelBuilder.named(ResourceLocation.fromNamespaceAndPath(DemoMod.MOD_ID, "network"))
                        .clientAcceptedVersions(PROTOCOL_VERSION::equals)
                        .serverAcceptedVersions(PROTOCOL_VERSION::equals)
                        .networkProtocolVersion(() -> PROTOCOL_VERSION)
                        .simpleChannel();
                }
                /** Gets the singleton instance. */
                public static DemoNetwork getInstance() {
                    return instance;
                }
                /** Sets up networking. */
                public static void setup() {
                    instance = new DemoNetwork();
                    instance.registerPacket(SyncStacksPacket.class, SyncStacksPacket::new, NetworkDirection.PLAY_TO_CLIENT);
                }
                /** Registers a packet. */
                public <MSG extends ISimplePacket> void registerPacket(Class<MSG> clazz, Function<FriendlyByteBuf, MSG> decoder, NetworkDirection direction) {
                    registerPacket(clazz, ISimplePacket::encode, decoder, ISimplePacket::handle, direction);
                }
                public <MSG> void registerPacket(Class<MSG> clazz, BiConsumer<MSG, FriendlyByteBuf> encoder, Function<FriendlyByteBuf, MSG> decoder, BiConsumer<MSG, Supplier<NetworkEvent.Context>> consumer, NetworkDirection direction) {
                    this.network.registerMessage(this.id++, clazz, encoder, decoder, consumer, Optional.ofNullable(direction));
                }
                public void send(PacketDistributor.PacketTarget target, Object message) {
                    network.send(target, message);
                }
                public void sendTo(Object msg, ServerPlayer player) {
                    PacketDistributor.sendToPlayer(player, msg);
                }
                public void sendToClientsAround(Object msg, ServerLevel serverWorld, BlockPos position) {
                    LevelChunk chunk = serverWorld.getChunkAt(position);
                    network.send(PacketDistributor.TRACKING_CHUNK.with(() -> chunk), msg);
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.structural.simple-packet-wrapper" })

        val ifaceText = iface.readText()
        assertTrue(ifaceText.contains("interface ISimplePacket extends CustomPacketPayload"), ifaceText)
        assertTrue(ifaceText.contains("void encode(RegistryFriendlyByteBuf buf);"), ifaceText)
        assertTrue(ifaceText.contains("void handle(IPayloadContext context);"), ifaceText)

        val tsText = threadsafe.readText()
        assertTrue(tsText.contains("default void handle(IPayloadContext context)"), tsText)
        assertTrue(tsText.contains("void handleThreadsafe(IPayloadContext context);"), tsText)

        val pktText = pkt.readText()
        assertTrue(pktText.contains("CustomPacketPayload.Type<SyncStacksPacket> TYPE"), pktText)
        assertTrue(pktText.contains("StreamCodec<RegistryFriendlyByteBuf, SyncStacksPacket> STREAM_CODEC"), pktText)
        assertTrue(pktText.contains("public void handleThreadsafe(IPayloadContext context)"), pktText)
        assertTrue(pktText.contains("import example.DemoMod;"), pktText)

        val wrapText = wrapper.readText()
        assertTrue(wrapText.contains("public static DemoNetwork getInstance()"), wrapText)
        assertTrue(wrapText.contains("public static void setup()"), wrapText)
        assertTrue(wrapText.contains("@EventBusSubscriber(modid = DemoMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD)"), wrapText)
        assertTrue(wrapText.contains("registrar.playToClient(SyncStacksPacket.TYPE, SyncStacksPacket.STREAM_CODEC"), wrapText)
        assertTrue(wrapText.contains("PacketDistributor.sendToPlayersTrackingChunk(serverWorld, chunk.getPos(), (CustomPacketPayload) msg)"), wrapText)
        assertTrue(wrapText.contains("PacketDistributor.sendToPlayer(player, (CustomPacketPayload) msg)"), wrapText)
        assertFalse(wrapText.contains("SimpleChannel"), wrapText)
        assertFalse(wrapText.contains("PacketTarget"), wrapText)
    }

    @Test
    fun `LegacySimplePacketWrapperMigration refuses explicitly when an external caller uses PacketTarget`() {
        writeJava("example/DemoMod.java", "package example; public class DemoMod { public static final String MOD_ID = \"demomod\"; }")
        writeJava(
            "example/net/ISimplePacket.java",
            """
            package example.net;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public interface ISimplePacket {
                void encode(FriendlyByteBuf buf);
                void handle(Supplier<NetworkEvent.Context> context);
            }
            """
        )
        writeJava(
            "example/net/PingPacket.java",
            """
            package example.net;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public class PingPacket implements ISimplePacket {
                public PingPacket(FriendlyByteBuf buf) {}
                public void encode(FriendlyByteBuf buf) {}
                public void handle(Supplier<NetworkEvent.Context> context) {}
            }
            """
        )
        writeJava(
            "example/net/DemoNetwork.java",
            """
            package example.net;
            import example.DemoMod;
            import java.util.Optional;
            import java.util.function.BiConsumer;
            import java.util.function.Function;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.network.NetworkDirection;
            import net.minecraftforge.network.NetworkEvent;
            import net.minecraftforge.network.NetworkRegistry;
            import net.neoforged.neoforge.network.PacketDistributor;
            import net.minecraftforge.network.simple.SimpleChannel;
            public class DemoNetwork {
                public final SimpleChannel network;
                private int id = 0;
                public DemoNetwork() {
                    this.network = NetworkRegistry.ChannelBuilder.named(ResourceLocation.fromNamespaceAndPath(DemoMod.MOD_ID, "net")).networkProtocolVersion(() -> "1").simpleChannel();
                }
                public void setup() {
                    this.registerPacket(PingPacket.class, PingPacket::new, NetworkDirection.PLAY_TO_CLIENT);
                }
                public <MSG extends ISimplePacket> void registerPacket(Class<MSG> clazz, Function<FriendlyByteBuf, MSG> decoder, NetworkDirection direction) {
                    registerPacket(clazz, ISimplePacket::encode, decoder, ISimplePacket::handle, direction);
                }
                public <MSG> void registerPacket(Class<MSG> clazz, BiConsumer<MSG, FriendlyByteBuf> encoder, Function<FriendlyByteBuf, MSG> decoder, BiConsumer<MSG, Supplier<NetworkEvent.Context>> consumer, NetworkDirection direction) {
                    this.network.registerMessage(this.id++, clazz, encoder, decoder, consumer, Optional.ofNullable(direction));
                }
                public void send(PacketDistributor.PacketTarget target, Object message) {
                    network.send(target, message);
                }
            }
            """
        )
        writeJava(
            "example/ExternalCaller.java",
            """
            package example;
            import example.net.DemoNetwork;
            import net.neoforged.neoforge.network.PacketDistributor;
            public class ExternalCaller {
                void trigger(DemoNetwork net, PacketDistributor.PacketTarget target, Object msg) {
                    net.send(target, msg);
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(
            result.errors.any { it.contains("[UNSUPPORTED_LOADER_API]") && it.contains("forge-1.20.1-to-neoforge-1.21.1.structural.simple-packet-wrapper") },
            "Expected explicit [UNSUPPORTED_LOADER_API] refusal, got: ${result.errors}"
        )
    }

    @Test
    fun `BuildSystemPass and ResourceMigrationPass support custom sourceSets java and resources roots for mod_id and mods_toml`() {
        directory.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '6.+'
            }
            java.toolchain.languageVersion = JavaLanguageVersion.of(17)
            minecraft {
                mappings channel: 'official', version: '1.20.1'
            }
            sourceSets.main.java.srcDirs += 'java'
            sourceSets.main.resources.srcDirs += 'resources'
            dependencies {
                minecraft 'net.minecraftforge:forge:'+minecraft_version+'-'+forge_version
            }
            """.trimIndent()
        )
        directory.resolve("gradle.properties").writeText("minecraft_version=1.20.1\nforge_version=47.0.18\n")
        val customJava = directory.resolve("java/example/CustomRootMod.java")
        customJava.parent.createDirectories()
        customJava.writeText("package example;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(\"customroot\")\npublic class CustomRootMod {}\n")
        val customToml = directory.resolve("resources/META-INF/mods.toml")
        customToml.parent.createDirectories()
        customToml.writeText("modLoader=\"javafml\"\nloaderVersion=\"[47,)\"\n[[mods]]\nmodId=\"customroot\"\nversion=\"1.0\"\n")

        val buildRes = BuildSystemPass().apply(directory)
        assertTrue(buildRes.errors.isEmpty(), buildRes.errors.joinToString("\n"))
        assertTrue(directory.resolve("gradle.properties").readText().contains("mod_id=customroot"))
        assertFalse(directory.resolve("build.gradle").readText().contains("minecraft 'net.minecraftforge:forge:'"))

        val resRes = com.modporter.resources.ResourceMigrationPass(MappingDatabase.loadDefault()).apply(directory)
        assertTrue(resRes.errors.isEmpty(), resRes.errors.joinToString("\n"))
        assertTrue(directory.resolve("resources/META-INF/neoforge.mods.toml").exists())
    }

    @Test
    fun `LegacyBatch3GenericRules migrates Holder get, StructureManager checkStructurePresence, CommonHooks getBurnTime, and Capabilities ENERGY`() {
        val worker = writeJava(
            "example/SearchWorker.java",
            """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.ChunkPos;
            import net.minecraft.world.level.levelgen.structure.Structure;
            import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
            import net.minecraft.world.level.levelgen.structure.StructureSet.StructureSelectionEntry;
            import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
            public class SearchWorker<T extends StructurePlacement> {
                private T placement;
                StructureCheckResult check(ServerLevel level, ChunkPos pos, Structure s) {
                    return level.structureManager().checkStructurePresence(pos, s, false);
                }
                boolean matches(StructureSelectionEntry entry, Structure target, Holder<Structure> direct) {
                    return entry.structure().get().equals(target) && direct.get().equals(target);
                }
            }
            """
        )
        val tile = writeJava(
            "example/ChargerTile.java",
            """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.common.CommonHooks;
            public class ChargerTile extends BlockEntity {
                public ChargerTile(BlockPos pos, BlockState state) { super(null, pos, state); }
                boolean canFuel(ItemStack stack) {
                    return stack.getCapability(Capabilities.ENERGY) != null || CommonHooks.getBurnTime(stack, RecipeType.SMELTING) > 0;
                }
                void charge(ItemStack stack) {
                    this.getCapability(Capabilities.ENERGY).ifPresent(beEnergy -> stack.getCapability(Capabilities.ENERGY).ifPresent(itemEnergy -> {}));
                }
            }
            """
        )
        val datagen = writeJava(
            "example/ModDataGen.java",
            """
            package example;
            import net.minecraft.core.WritableRegistry;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.loot.LootTableProvider;
            import net.minecraft.data.recipes.RecipeProvider;
            import net.minecraft.util.ProblemReporter;
            import net.minecraft.world.level.storage.loot.LootTable;
            import net.minecraft.world.level.storage.loot.ValidationContext;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            public class ModDataGen {
                @SubscribeEvent
                public static void gatherData(GatherDataEvent event) {
                    var packOutput = event.getGenerator().getPackOutput();
                    event.getGenerator().addProvider(true, new Loots(packOutput));
                }
                static class Loots extends LootTableProvider {
                    public Loots(net.minecraft.data.PackOutput out) { super(out, java.util.Set.of(), java.util.List.of()); }
                    @Override
                    protected void validate(WritableRegistry<LootTable> reg, ValidationContext ctx, ProblemReporter.Collector collector) {
                        map.forEach((name, table) -> table.validate(ctx.setParams(table.getParamSet()).enterElement("{" + name + "}", new LootDataId<>(LootDataType.TABLE, name))));
                    }
                }
                static class Recipes extends RecipeProvider {
                    public Recipes(DataGenerator gen) {
                        super(gen.getPackOutput());
                    }
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))

        val workerText = worker.readText()
        assertTrue(workerText.contains("checkStructurePresence(pos, s, placement, false)"), workerText)
        assertTrue(workerText.contains("entry.structure().value().equals(target)"), workerText)
        assertTrue(workerText.contains("direct.value().equals(target)"), workerText)

        val tileText = tile.readText()
        assertTrue(tileText.contains("stack.getCapability(Capabilities.EnergyStorage.ITEM) != null"), tileText)
        assertTrue(tileText.contains("stack.getBurnTime(RecipeType.SMELTING) > 0"), tileText)
        assertTrue(tileText.contains("java.util.Optional.ofNullable((this.getLevel() != null ? this.getLevel().getCapability(Capabilities.EnergyStorage.BLOCK, this.getBlockPos(), null) : null)).ifPresent("), tileText)
        assertTrue(tileText.contains("java.util.Optional.ofNullable(stack.getCapability(Capabilities.EnergyStorage.ITEM)).ifPresent("), tileText)

        val datagenText = datagen.readText()
        assertTrue(datagenText.contains("public static void gatherData(GatherDataEvent event)"), datagenText)
        assertFalse(datagenText.contains("gatherData(GatherDataEvent event, CompletableFuture"), datagenText)
        assertTrue(datagenText.contains("super.validate(reg, ctx, collector);"), datagenText)
        assertTrue(datagenText.contains("public Recipes(DataGenerator gen, CompletableFuture<HolderLookup.Provider> lookupProvider)"), datagenText)
        assertTrue(datagenText.contains("super(gen.getPackOutput(), lookupProvider);"), datagenText)
    }

    @Test
    fun `LegacyBatch3GenericRules migrates isPathfindable, canPlaceLiquid, static ItemAttributeModifiers, getEntries supplier, RecipeProvider Criterion, and RecipeHolder id`() {
        val blockFile = writeJava(
            "example/LampBlock.java",
            """
            package example;
            import javax.annotation.Nonnull;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.SimpleWaterloggedBlock;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.Fluid;
            import net.minecraft.world.level.pathfinder.PathComputationType;
            public class LampBlock extends Block implements SimpleWaterloggedBlock {
                public LampBlock(Properties props) { super(props); }
                @Override
                public boolean isPathfindable(@Nonnull BlockState state, @Nonnull BlockGetter level, @Nonnull BlockPos pos, @Nonnull PathComputationType type) {
                    return false;
                }
                @Override
                public boolean canPlaceLiquid(@Nonnull BlockGetter level, @Nonnull BlockPos pos, @Nonnull BlockState state, @Nonnull Fluid fluid) {
                    return SimpleWaterloggedBlock.super.canPlaceLiquid(level, pos, state, fluid);
                }
            }
            """
        )
        val itemFile = writeJava(
            "example/LampItem.java",
            """
            package example;
            import com.google.common.collect.ImmutableMultimap;
            import com.google.common.collect.Multimap;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.ai.attributes.Attribute;
            import net.minecraft.world.entity.ai.attributes.AttributeModifier;
            import net.minecraft.world.entity.ai.attributes.Attributes;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.level.block.Block;
            public class LampItem extends BlockItem {
                private static Multimap<Attribute, AttributeModifier> attributes;
                public LampItem(Block block, Properties props) {
                    super(block, props);
                    ImmutableMultimap.Builder<Attribute, AttributeModifier> builder = ImmutableMultimap.builder();
                    builder.put(Attributes.ATTACK_DAMAGE, new AttributeModifier(BASE_ATTACK_DAMAGE_ID, 4.0f, AttributeModifier.Operation.ADD_VALUE));
                    attributes = builder.build();
                }
                @Override
                public Multimap<Attribute, AttributeModifier> getDefaultAttributeModifiers(EquipmentSlot slot) {
                    return slot == EquipmentSlot.MAINHAND ? attributes : super.getDefaultAttributeModifiers(slot);
                }
            }
            """
        )
        val tagsAndRecipes = writeJava(
            "example/DataHelpers.java",
            """
            package example;
            import com.google.gson.JsonObject;
            import java.util.ArrayList;
            import java.util.concurrent.CompletableFuture;
            import java.util.function.Supplier;
            import net.minecraft.advancements.critereon.InventoryChangeTrigger;
            import net.minecraft.data.CachedOutput;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.data.recipes.RecipeProvider;
            import net.minecraft.data.recipes.ShapedRecipeBuilder;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.block.Block;
            public class DataHelpers extends RecipeProvider {
                public DataHelpers() { super(null, null); }
                void tagAll() { ModBlocks.BLOCKS.getEntries().forEach(this::addPickaxe); }
                private void addPickaxe(Supplier<Block> block) { block.get(); }
                void filterRecipes(MinecraftServer server) {
                    var recipes = new ArrayList<>(server.getRecipeManager().getRecipes());
                    recipes.removeIf((r -> !r.getId().getNamespace().equals("example")));
                }
                @Override
                protected CompletableFuture<?> saveAdvancement(CachedOutput out, RecipeOutput rec, JsonObject json) {
                    return null;
                }
                static class MyBuilder extends ShapedRecipeBuilder {
                    public static final InventoryChangeTrigger.TriggerInstance TRIGGER = has(Items.AIR);
                    MyBuilder() { super(null, null, 1); }
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))

        val blockText = blockFile.readText()
        assertTrue(blockText.contains("public boolean isPathfindable(@Nonnull BlockState state, @Nonnull PathComputationType type)"), blockText)
        assertTrue(
            blockText.contains("public boolean canPlaceLiquid(@Nullable Player player, @Nonnull BlockGetter level") ||
                blockText.contains("public boolean canPlaceLiquid(@javax.annotation.Nullable Player modporterPlayer, @Nonnull BlockGetter level"),
            blockText
        )
        assertTrue(
            blockText.contains("SimpleWaterloggedBlock.super.canPlaceLiquid(player, level, pos, state, fluid)") ||
                blockText.contains("SimpleWaterloggedBlock.super.canPlaceLiquid(modporterPlayer, level, pos, state, fluid)"),
            blockText
        )

        val itemText = itemFile.readText()
        assertTrue(itemText.contains("private static ItemAttributeModifiers attributes;"), itemText)
        assertTrue(itemText.contains("ItemAttributeModifiers.Builder builder = ItemAttributeModifiers.builder()"), itemText)
        assertTrue(itemText.contains("builder.add(Attributes.ATTACK_DAMAGE, new AttributeModifier(BASE_ATTACK_DAMAGE_ID, 4.0f, AttributeModifier.Operation.ADD_VALUE), EquipmentSlotGroup.MAINHAND)"), itemText)
        assertTrue(itemText.contains("public ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack stack)"), itemText)

        val helperText = tagsAndRecipes.readText()
        assertTrue(helperText.contains("private void addPickaxe(Supplier<? extends Block> block)"), helperText)
        assertTrue(helperText.contains("recipes.removeIf((r -> !r.id().getNamespace().equals(\"example\")))"), helperText)
        assertTrue(helperText.contains("public static final Criterion<InventoryChangeTrigger.TriggerInstance> TRIGGER = has(Items.AIR);"), helperText)
        assertFalse(helperText.contains("@Override\n    protected CompletableFuture<?> saveAdvancement"), helperText)
    }

    @Test
    fun `LegacyBatch3GenericRules refuses explicitly when StructurePlacement is missing or isPathfindable uses level or pos`() {
        writeJava(
            "example/AmbiguousWorker.java",
            """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.ChunkPos;
            import net.minecraft.world.level.levelgen.structure.Structure;
            import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
            public class AmbiguousWorker {
                StructureCheckResult check(ServerLevel level, ChunkPos pos, Structure s) {
                    return level.structureManager().checkStructurePresence(pos, s, false);
                }
            }
            """
        )
        writeJava(
            "example/PosDependentBlock.java",
            """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.pathfinder.PathComputationType;
            public class PosDependentBlock extends Block {
                public PosDependentBlock(Properties props) { super(props); }
                @Override
                public boolean isPathfindable(BlockState state, BlockGetter level, BlockPos pos, PathComputationType type) {
                    return level.getBlockState(pos.above()).isAir();
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(
            result.errors.any { it.contains("[AMBIGUOUS_TARGET]") && it.contains("structure-check-presence-placement") },
            "Expected [AMBIGUOUS_TARGET] refusal, got: ${result.errors}"
        )
        assertTrue(
            result.errors.any { it.contains("[NON_LOSSLESS_FEATURE]") && it.contains("block-is-pathfindable-override") },
            "Expected [NON_LOSSLESS_FEATURE] refusal, got: ${result.errors}"
        )
    }

    @Test
    fun `M3B rules handle custom sourceSets structural walk, cast-null finalizeSpawn, isEdible, crossbow APIs, and mod bus init helper`() {
        directory.resolve("build.gradle").writeText(
            """
            sourceSets.main.java.srcDirs += 'java'
            """.trimIndent()
        )
        val customTick = directory.resolve("java/example/CustomTick.java")
        customTick.parent.createDirectories()
        customTick.writeText(
            """
            package example;
            import net.neoforged.neoforge.event.entity.living.LivingEvent;
            public class CustomTick {
                public void onLivingTickEvent(LivingEvent.LivingTickEvent event) {}
            }
            """.trimIndent()
        )
        val modMain = writeJava(
            "example/ElevatorDemoMod.java",
            """
            package example;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            @Mod("elevdemo")
            public class ElevatorDemoMod {
                public ElevatorDemoMod(ModContainer modContainer) {
                    DemoRegistry.init();
                }
            }
            """
        )
        val regFile = writeJava(
            "example/DemoRegistry.java",
            """
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext;
            public class DemoRegistry {
                public static void init() {
                    IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
                    bus.toString();
                }
            }
            """
        )
        val combatFile = writeJava(
            "example/GuardCombat.java",
            """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.MobSpawnType;
            import net.minecraft.world.entity.PathfinderMob;
            import net.minecraft.world.entity.projectile.ProjectileUtil;
            import net.minecraft.world.item.CrossbowItem;
            import net.minecraft.world.item.ItemStack;
            public class GuardCombat extends PathfinderMob {
                private LivingEntity mob;
                protected GuardCombat() { super(null, null); }
                boolean checkFood(ItemStack stack) {
                    return stack.isEdible() || this.useItem.isEdible();
                }
                void shoot(Mob shooter, ItemStack arrow, ItemStack bow) {
                    shooter.finalizeSpawn(null, null, MobSpawnType.CONVERSION, null, (CompoundTag) null);
                    ProjectileUtil.getMobArrow(shooter, arrow, 1.0F);
                    CrossbowItem.performShooting(shooter.level(), shooter, InteractionHand.MAIN_HAND, bow, 1.6F, 0.0F);
                    int charge = CrossbowItem.getChargeDuration(bow);
                    CrossbowItem.setCharged(bow, false);
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))

        assertTrue(customTick.readText().contains("EntityTickEvent.Post"), customTick.readText())
        assertTrue(modMain.readText().contains("public ElevatorDemoMod(IEventBus modEventBus, ModContainer modContainer)"), modMain.readText())
        assertTrue(modMain.readText().contains("DemoRegistry.init(modEventBus);"), modMain.readText())
        assertTrue(regFile.readText().contains("public static void init(IEventBus bus)"), regFile.readText())
        assertFalse(regFile.readText().contains("FMLJavaModLoadingContext"), regFile.readText())

        val combatText = combatFile.readText()
        assertTrue(combatText.contains("stack.has(DataComponents.FOOD)"), combatText)
        assertTrue(combatText.contains("(this.useItem.getFoodProperties(null) != null)"), combatText)
        assertTrue(combatText.contains("shooter.finalizeSpawn(null, null, MobSpawnType.CONVERSION, null);"), combatText)
        assertTrue(combatText.contains("ProjectileUtil.getMobArrow(shooter, arrow, 1.0F, null)"), combatText)
        assertTrue(combatText.contains("((CrossbowItem) bow.getItem()).performShooting(shooter.level(), shooter, InteractionHand.MAIN_HAND, bow, 1.6F, 0.0F, null)"), combatText)
        assertTrue(combatText.contains("CrossbowItem.getChargeDuration(bow, this)"), combatText)
        assertTrue(combatText.contains("bow.set(DataComponents.CHARGED_PROJECTILES, ChargedProjectiles.EMPTY)"), combatText)
    }

    @Test
    fun `M3C rules migrate ModConfigSpec setConfig, custom sourceSets ModNetwork placement, package-private packet codecs, and camelCase forgeVersion`() {
        directory.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            sourceSets.main.java.srcDirs += 'java'
            dependencies { minecraft "net.minecraftforge:forge:${'$'}{minecraft_version}-${'$'}{forgeVersion}" }
            """.trimIndent()
        )
        directory.resolve("gradle.properties").writeText("minecraft_version=1.20.1\nforgeVersion=47.2.0\n")

        val buildRes = BuildSystemPass().apply(directory)
        assertTrue(buildRes.errors.isEmpty(), buildRes.errors.joinToString("\n"))
        val propsText = directory.resolve("gradle.properties").readText()
        assertTrue(propsText.contains("neo_forge_version=21.1.230"), propsText)
        assertTrue(propsText.contains("neoForgeVersion=21.1.230"), propsText)

        val netFile = directory.resolve("java/demo/net/DemoNet.java")
        netFile.parent.createDirectories()
        netFile.writeText(
            """
            package demo.net;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.network.NetworkRegistry;
            import net.minecraftforge.network.simple.SimpleChannel;
            public class DemoNet {
                private static final String V = "1";
                public static SimpleChannel CH = NetworkRegistry.ChannelBuilder
                    .named(ResourceLocation.fromNamespaceAndPath("demomod", "main"))
                    .clientAcceptedVersions(V::equals)
                    .serverAcceptedVersions(V::equals)
                    .networkProtocolVersion(() -> V)
                    .simpleChannel();
                public static void init() {
                    int i = 0;
                    CH.registerMessage(i++, PingPkt.class, PingPkt::encode, PingPkt::decode, PingPkt::handle);
                }
            }
            """.trimIndent()
        )
        val pktFile = directory.resolve("java/demo/net/PingPkt.java")
        pktFile.writeText(
            """
            package demo.net;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public class PingPkt {
                static void encode(PingPkt msg, FriendlyByteBuf buf) {}
                static PingPkt decode(FriendlyByteBuf buf) { return new PingPkt(); }
                static void handle(PingPkt msg, Supplier<NetworkEvent.Context> ctx) {
                    ctx.get().setPacketHandled(true);
                }
            }
            """.trimIndent()
        )
        val subPkgPkt = directory.resolve("java/demo/net/client/SubPkt.java")
        subPkgPkt.parent.createDirectories()
        subPkgPkt.writeText(
            """
            package demo.net.client;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public class SubPkt {
                public static void encode(SubPkt msg, FriendlyByteBuf buf) {}
                public static SubPkt decode(FriendlyByteBuf buf) { return new SubPkt(); }
                public static void handle(SubPkt msg, Supplier<NetworkEvent.Context> ctx) {
                    ctx.get().setPacketHandled(true);
                }
            }
            """.trimIndent()
        )
        netFile.writeText(
            netFile.readText().replace(
                "import net.minecraft.resources.ResourceLocation;",
                "import demo.net.client.SubPkt;\nimport net.minecraft.resources.ResourceLocation;"
            ).replace(
                "CH.registerMessage(i++, PingPkt.class, PingPkt::encode, PingPkt::decode, PingPkt::handle);",
                "CH.registerMessage(i++, PingPkt.class, PingPkt::encode, PingPkt::decode, PingPkt::handle);\n        CH.registerMessage(i++, SubPkt.class, SubPkt::encode, SubPkt::decode, SubPkt::handle);"
            )
        )
        val unrelatedCfg = directory.resolve("java/demo/UnrelatedCfg.java")
        unrelatedCfg.writeText(
            """
            package demo;
            public class UnrelatedCfg {
                public void setConfig(Object o) {}
                public static void bind(UnrelatedCfg holder, Object o) {
                    holder.setConfig(o);
                }
            }
            """.trimIndent()
        )

        val structRes = StructuralRefactorPass().apply(directory)
        assertTrue(structRes.errors.isEmpty(), structRes.errors.joinToString("\n"))
        val generatedModNet = directory.resolve("java/demo/net/ModNetwork.java")
        assertTrue(generatedModNet.exists(), "ModNetwork.java should be generated in custom java/ root")
        assertTrue(generatedModNet.readText().contains("import demo.net.client.SubPkt;"), generatedModNet.readText())
        assertTrue(pktFile.readText().contains("implements CustomPacketPayload"), pktFile.readText())
        assertTrue(unrelatedCfg.readText().contains("holder.setConfig(o);"), unrelatedCfg.readText())
    }

    @Test
    fun `ModConfigSpec setConfig fails closed with UNSUPPORTED_LOADER_API because ILoadedConfig is sealed`() {
        val cfgFile = writeJava(
            "example/CfgLoader.java",
            """
            package example;
            import com.electronwill.nightconfig.core.file.CommentedFileConfig;
            import net.neoforged.neoforge.common.ModConfigSpec;
            public class CfgLoader {
                public static void load(ModConfigSpec spec, CommentedFileConfig file) {
                    file.load();
                    spec.setConfig(file);
                }
            }
            """
        )
        val res = StructuralRefactorPass().apply(directory)
        assertTrue(
            res.errors.any { it.contains("[UNSUPPORTED_LOADER_API]") && it.contains("mod-config-spec-accept-config") },
            "Expected [UNSUPPORTED_LOADER_API] refusal, got: ${res.errors}"
        )
        assertFalse(cfgFile.readText().contains("new IConfigSpec.ILoadedConfig()"), cfgFile.readText())
    }

    @Test
    fun `LegacySimplePacketWrapperMigration lowers MethodReferenceExpr protocol version and fails closed on unprovable supplier or unmatched threadsafe default body`() {
        // Case 1 (positive): MethodReferenceExpr protocol version lowers losslessly without inventing "1"
        val case1Dir = directory.resolve("case1")
        fun writeCase(base: Path, rel: String, code: String): Path {
            val f = base.resolve("src/main/java").resolve(rel)
            f.parent.createDirectories()
            f.writeText(code.trimIndent())
            return f
        }
        writeCase(
            case1Dir,
            "demo/net/ISimplePacket.java",
            """
            package demo.net;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public interface ISimplePacket {
                void encode(FriendlyByteBuf buf);
                void handle(Supplier<NetworkEvent.Context> ctx);
            }
            """
        )
        writeCase(
            case1Dir,
            "demo/net/PingPacket.java",
            """
            package demo.net;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public class PingPacket implements ISimplePacket {
                public PingPacket(FriendlyByteBuf buf) {}
                @Override public void encode(FriendlyByteBuf buf) {}
                @Override public void handle(Supplier<NetworkEvent.Context> ctx) { ctx.get().setPacketHandled(true); }
            }
            """
        )
        val wrapper1 = writeCase(
            case1Dir,
            "demo/net/MethodRefNetwork.java",
            """
            package demo.net;
            import java.util.Optional;
            import java.util.function.Function;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.network.NetworkDirection;
            import net.minecraftforge.network.NetworkRegistry;
            import net.minecraftforge.network.simple.SimpleChannel;
            public class MethodRefNetwork {
                private static final Integer PROTOCOL_VERSION = 7;
                private final SimpleChannel network;
                private int id = 0;
                public MethodRefNetwork() {
                    this.network = NetworkRegistry.ChannelBuilder
                        .named(new ResourceLocation("demomod", "net"))
                        .clientAcceptedVersions(v -> true)
                        .serverAcceptedVersions(v -> true)
                        .networkProtocolVersion(PROTOCOL_VERSION::toString)
                        .simpleChannel();
                }
                public <T extends ISimplePacket> void registerPacket(Class<T> cls, Function<FriendlyByteBuf, T> decoder, NetworkDirection dir) {
                    this.network.registerMessage(this.id++, cls, ISimplePacket::encode, decoder, ISimplePacket::handle, Optional.ofNullable(dir));
                }
                public void setup() {
                    registerPacket(PingPacket.class, PingPacket::new, NetworkDirection.PLAY_TO_CLIENT);
                }
            }
            """
        )
        val res1 = StructuralRefactorPass().apply(case1Dir)
        assertTrue(res1.errors.isEmpty(), res1.errors.joinToString("\n"))
        val migrated1 = wrapper1.readText()
        assertTrue(migrated1.contains("event.registrar(PROTOCOL_VERSION.toString())"), migrated1)
        assertFalse(migrated1.contains("event.registrar(\"1\")"), migrated1)
        assertFalse(migrated1.contains("registerPacket("), migrated1)

        // Case 2 (negative): Unprovable protocol version Supplier variable fails closed with [UNSUPPORTED_LOADER_API]
        val case2Dir = directory.resolve("case2")
        writeCase(
            case2Dir,
            "demo/net/ISimplePacket.java",
            """
            package demo.net;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public interface ISimplePacket {
                void encode(FriendlyByteBuf buf);
                void handle(Supplier<NetworkEvent.Context> ctx);
            }
            """
        )
        writeCase(
            case2Dir,
            "demo/net/PingPacket.java",
            """
            package demo.net;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public class PingPacket implements ISimplePacket {
                public PingPacket(FriendlyByteBuf buf) {}
                @Override public void encode(FriendlyByteBuf buf) {}
                @Override public void handle(Supplier<NetworkEvent.Context> ctx) { ctx.get().setPacketHandled(true); }
            }
            """
        )
        val wrapper2 = writeCase(
            case2Dir,
            "demo/net/OpaqueVersionNetwork.java",
            """
            package demo.net;
            import java.util.Optional;
            import java.util.function.Function;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.network.NetworkDirection;
            import net.minecraftforge.network.NetworkRegistry;
            import net.minecraftforge.network.simple.SimpleChannel;
            public class OpaqueVersionNetwork {
                private static final Supplier<String> VERSION_SUPPLIER = () -> "2";
                private final SimpleChannel network;
                private int id = 0;
                public OpaqueVersionNetwork() {
                    this.network = NetworkRegistry.ChannelBuilder
                        .named(new ResourceLocation("demomod", "net"))
                        .clientAcceptedVersions(v -> true)
                        .serverAcceptedVersions(v -> true)
                        .networkProtocolVersion(VERSION_SUPPLIER)
                        .simpleChannel();
                }
                public <T extends ISimplePacket> void registerPacket(Class<T> cls, Function<FriendlyByteBuf, T> decoder, NetworkDirection dir) {
                    this.network.registerMessage(this.id++, cls, ISimplePacket::encode, decoder, ISimplePacket::handle, Optional.ofNullable(dir));
                }
                public void setup() {
                    registerPacket(PingPacket.class, PingPacket::new, NetworkDirection.PLAY_TO_CLIENT);
                }
            }
            """
        )
        val origWrapper2 = wrapper2.readText()
        val res2 = StructuralRefactorPass().apply(case2Dir)
        assertTrue(
            res2.errors.any { it.contains("[UNSUPPORTED_LOADER_API]") && it.contains("networkProtocolVersion") },
            "Expected [UNSUPPORTED_LOADER_API] refusal for opaque protocol version supplier, got: ${res2.errors}"
        )
        assertTrue(wrapper2.readText().contains("networkProtocolVersion(VERSION_SUPPLIER)"), origWrapper2)

        // Case 3 (negative): Threadsafe sub-interface whose default handle body lacks provable enqueueWork delegate fails closed
        val case3Dir = directory.resolve("case3")
        writeCase(
            case3Dir,
            "demo/net/ISimplePacket.java",
            """
            package demo.net;
            import java.util.function.Supplier;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public interface ISimplePacket {
                void encode(FriendlyByteBuf buf);
                void handle(Supplier<NetworkEvent.Context> ctx);
            }
            """
        )
        val weirdSub = writeCase(
            case3Dir,
            "demo/net/ICustomSubPacket.java",
            """
            package demo.net;
            import java.util.function.Supplier;
            import net.minecraftforge.network.NetworkEvent;
            public interface ICustomSubPacket extends ISimplePacket {
                @Override
                default void handle(Supplier<NetworkEvent.Context> supplier) {
                    NetworkEvent.Context ctx = supplier.get();
                    runDirectly(ctx);
                    ctx.setPacketHandled(true);
                }
                void runDirectly(NetworkEvent.Context ctx);
            }
            """
        )
        writeCase(
            case3Dir,
            "demo/net/SubPacket.java",
            """
            package demo.net;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraftforge.network.NetworkEvent;
            public class SubPacket implements ICustomSubPacket {
                public SubPacket(FriendlyByteBuf buf) {}
                @Override public void encode(FriendlyByteBuf buf) {}
                @Override public void runDirectly(NetworkEvent.Context ctx) {}
            }
            """
        )
        writeCase(
            case3Dir,
            "demo/net/SubNetwork.java",
            """
            package demo.net;
            import java.util.Optional;
            import java.util.function.Function;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.network.NetworkDirection;
            import net.minecraftforge.network.NetworkRegistry;
            import net.minecraftforge.network.simple.SimpleChannel;
            public class SubNetwork {
                private final SimpleChannel network;
                private int id = 0;
                public SubNetwork() {
                    this.network = NetworkRegistry.ChannelBuilder
                        .named(new ResourceLocation("demomod", "net"))
                        .clientAcceptedVersions(v -> true)
                        .serverAcceptedVersions(v -> true)
                        .networkProtocolVersion(() -> "1")
                        .simpleChannel();
                }
                public <T extends ISimplePacket> void registerPacket(Class<T> cls, Function<FriendlyByteBuf, T> decoder, NetworkDirection dir) {
                    this.network.registerMessage(this.id++, cls, ISimplePacket::encode, decoder, ISimplePacket::handle, Optional.ofNullable(dir));
                }
                public void setup() {
                    registerPacket(SubPacket.class, SubPacket::new, NetworkDirection.PLAY_TO_CLIENT);
                }
            }
            """
        )
        val res3 = StructuralRefactorPass().apply(case3Dir)
        assertTrue(
            res3.errors.any { it.contains("[UNSUPPORTED_LOADER_API]") && it.contains("enqueueWork") },
            "Expected [UNSUPPORTED_LOADER_API] refusal for unmatched threadsafe sub-interface default handle body, got: ${res3.errors}"
        )
        assertFalse(weirdSub.readText().contains("handleThreadsafe"), weirdSub.readText())
    }

    @Test
    fun `BuildSystemPass qualifies neoForge parchment properties with it so script local minecraftVersion does not shadow them`() {
        val buildGradle = directory.resolve("build.gradle")
        buildGradle.writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            def minecraftVersion = "1.20.1"
            minecraft {
                mappings channel: 'official', version: '1.20.1'
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent()
        )
        directory.resolve("gradle.properties").writeText("mod_version=2.25.1\n")

        val res = BuildSystemPass().apply(directory)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString("\n"))
        val updated = buildGradle.readText()
        assertTrue(updated.contains("it.minecraftVersion = \"1.21.1\""), updated)
        assertTrue(updated.contains("it.mappingsVersion = \"2024.11.17\""), updated)
    }

    @Test
    fun `M4 rules strip CurseMaven project id for Modrinth lookup, preserve Fabric loader excludes, add MC_VERSION, and migrate Screen renderDirtBackground and ConfigScreenFactory helpers`() {
        // 1. CurseMaven project ID stripping on Modrinth lookup
        val queriedSlugs = mutableListOf<String>()
        val resolver = com.modporter.core.transforms.build.DependencyResolver(
            offlineMode = false,
            onlineLookup = { slug, config ->
                queriedSlugs += slug
                com.modporter.core.transforms.build.DepResolution.Resolved(
                    coords = listOf(com.modporter.core.transforms.build.NeoForgeCoord(config, "maven.modrinth:$slug:1.0.0")),
                    mavenUrl = "https://api.modrinth.com/maven",
                    notes = "mock"
                )
            }
        )
        val resCurse = resolver.resolve("implementation fg.deobf(\"curse.maven:appleskin-248787:4770828\")")
        assertTrue(resCurse is com.modporter.core.transforms.build.DepResolution.Resolved, "Expected resolved CurseMaven dep, got: $resCurse")
        assertEquals(listOf("appleskin"), queriedSlugs)

        // 2. Preserve Fabric-only excludes while still removing stale Forge excludes, and define MC_VERSION
        val fabricFile = writeJava(
            "demo/fabric/FabricEntry.java",
            """
            package demo.fabric;
            import net.fabricmc.api.ClientModInitializer;
            public class FabricEntry implements ClientModInitializer {
                @Override public void onInitializeClient() {}
            }
            """
        )
        val fabricMixinFile = writeJava(
            "demo/fabric/mixin/ScreenMixin.java",
            """
            package demo.fabric.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(Object.class)
            public class ScreenMixin {}
            """
        )
        val modMenuFile = writeJava(
            "demo/ModMenuApiImpl.java",
            """
            package demo;
            import com.terraformersmc.modmenu.api.ConfigScreenFactory;
            import com.terraformersmc.modmenu.api.ModMenuApi;
            public class ModMenuApiImpl implements ModMenuApi {
                public ConfigScreenFactory<?> getModConfigScreenFactory() { return null; }
            }
            """
        )
        val forgeFile = writeJava(
            "demo/forge/ForgeEntry.java",
            """
            package demo.forge;
            import net.neoforged.neoforge.client.ConfigScreenHandler.ConfigScreenFactory;
            import net.neoforged.fml.ModLoadingContext;
            public class ForgeEntry {
                public void init() {
                    ModLoadingContext.get().registerExtensionPoint(ConfigScreenFactory.class, ClientHelper::createConfigScreenFactory);
                }
            }
            """
        )
        val helperFile = writeJava(
            "demo/forge/ClientHelper.java",
            """
            package demo.forge;
            import net.neoforged.neoforge.client.ConfigScreenHandler.ConfigScreenFactory;
            import demo.MyConfigScreen;
            public class ClientHelper {
                public static ConfigScreenFactory createConfigScreenFactory() {
                    return new ConfigScreenFactory((minecraft, screen) -> new MyConfigScreen(screen));
                }
            }
            """
        )
        val screenFile = writeJava(
            "demo/MyConfigScreen.java",
            """
            package demo;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.Screen;
            public class MyConfigScreen extends Screen {
                public MyConfigScreen(Screen parent) { super(null); }
                public void draw(GuiGraphics gg) {
                    this.renderDirtBackground(gg);
                }
            }
            """
        )
        val nonScreenFile = writeJava(
            "demo/CustomPainter.java",
            """
            package demo;
            import net.minecraft.client.gui.GuiGraphics;
            public class CustomPainter {
                void renderDirtBackground(GuiGraphics gg) {}
                void paint(GuiGraphics gg) { this.renderDirtBackground(gg); }
            }
            """
        )
        val fabricJson = directory.resolve("src/main/resources/fabric.mod.json")
        fabricJson.parent.createDirectories()
        fabricJson.writeText("{}")

        val buildGradle = directory.resolve("build.gradle")
        buildGradle.writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            archivesBaseName = "Demo-${'$'}{project.MC_VERSION}"
            sourceSets {
                main {
                    java {
                        exclude 'demo/fabric'
                        exclude 'demo/ModMenuApiImpl.java'
                    }
                    resources {
                        exclude 'fabric.mod.json'
                    }
                }
            }
            minecraft { mappings channel: 'official', version: '1.20.1' }
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent()
        )
        directory.resolve("gradle.properties").writeText("mod_version=1.0.0\n")

        val buildRes = BuildSystemPass().apply(directory)
        assertTrue(buildRes.errors.isEmpty(), buildRes.errors.joinToString("\n"))
        val updatedBuild = buildGradle.readText()
        assertTrue(updatedBuild.contains("exclude 'demo/fabric'"), updatedBuild)
        assertTrue(updatedBuild.contains("exclude 'demo/ModMenuApiImpl.java'"), updatedBuild)
        assertTrue(updatedBuild.contains("exclude 'fabric.mod.json'"), updatedBuild)
        assertTrue(directory.resolve("gradle.properties").readText().contains("MC_VERSION=1.21.1"))

        val structRes = StructuralRefactorPass().apply(directory)
        assertTrue(structRes.errors.isEmpty(), structRes.errors.joinToString("\n"))

        assertTrue(helperFile.readText().contains("import net.neoforged.neoforge.client.gui.IConfigScreenFactory;"), helperFile.readText())
        assertTrue(helperFile.readText().contains("public static IConfigScreenFactory createConfigScreenFactory()"), helperFile.readText())
        assertTrue(helperFile.readText().contains("return (minecraft, screen) -> new MyConfigScreen(screen);"), helperFile.readText())
        assertTrue(forgeFile.readText().contains("registerExtensionPoint(IConfigScreenFactory.class, ClientHelper::createConfigScreenFactory)"), forgeFile.readText())
        // ModMenu's unrelated ConfigScreenFactory must stay untouched
        assertTrue(modMenuFile.readText().contains("import com.terraformersmc.modmenu.api.ConfigScreenFactory;"), modMenuFile.readText())
        assertTrue(screenFile.readText().contains("this.renderMenuBackground(gg);"), screenFile.readText())
        assertTrue(nonScreenFile.readText().contains("this.renderDirtBackground(gg);"), nonScreenFile.readText())
        assertTrue(fabricFile.exists())
        assertTrue(fabricMixinFile.exists())
    }

    @Test
    fun `M4B rules fail closed on non-matching Modrinth versions and guard subscribed base ModConfigEvent handlers against Unloading`() {
        // 1. DependencyResolver CurseMaven lookup stays strictly fail-closed when Modrinth has no exact neoforge+1.21.1 version
        val resolver = com.modporter.core.transforms.build.DependencyResolver(offlineMode = false)
        val wrongLoader = resolver.parseModrinthResponse(
            "some-mod",
            """[{"version_number":"1.0.0","loaders":["fabric"],"game_versions":["1.21.1"]}]""",
            "implementation"
        )
        assertTrue(wrongLoader is com.modporter.core.transforms.build.DepResolution.Unavailable, "Fabric-only version must fail closed: $wrongLoader")
        val wrongMc = resolver.parseModrinthResponse(
            "some-mod",
            """[{"version_number":"1.0.0","loaders":["neoforge"],"game_versions":["1.20.4"]}]""",
            "implementation"
        )
        assertTrue(wrongMc is com.modporter.core.transforms.build.DepResolution.Unavailable, "Non-1.21.1 version must fail closed: $wrongMc")

        // 2. ModConfigEvent.Unloading guard: applies to subscribed base ModConfigEvent, leaves Loading/guarded/unsubscribed untouched
        val cfgMod = writeJava(
            "example/CfgMod.java",
            """
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.event.config.ModConfigEvent;
            public class CfgMod {
                public CfgMod(IEventBus bus) {
                    bus.addListener(this::onConfig);
                }
                public void onConfig(ModConfigEvent event) {
                    bake();
                }
                @SubscribeEvent
                public static void onAnnotated(ModConfigEvent evt) {
                    bake();
                }
                @SubscribeEvent
                public static void onLoading(ModConfigEvent.Loading evt) {
                    bake();
                }
                @SubscribeEvent
                public static void onAlreadyGuarded(ModConfigEvent evt) {
                    if (evt instanceof ModConfigEvent.Unloading) return;
                    bake();
                }
                public void unsubscribedHelper(ModConfigEvent evt) {
                    bake();
                }
                private static void bake() {}
            }
            """
        )
        val res = StructuralRefactorPass().apply(directory)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString("\n"))
        val text = cfgMod.readText()
        assertTrue(text.contains("public void onConfig(ModConfigEvent event) {\n        if (event instanceof ModConfigEvent.Unloading) return;"), text)
        assertTrue(text.contains("public static void onAnnotated(ModConfigEvent evt) {\n        if (evt instanceof ModConfigEvent.Unloading) return;"), text)
        assertFalse(text.contains("onLoading(ModConfigEvent.Loading evt) {\n        if"), text)
        assertFalse(text.contains("unsubscribedHelper(ModConfigEvent evt) {\n        if"), text)
        assertEquals(1, Regex("""onAlreadyGuarded[\s\S]*?instanceof ModConfigEvent\.Unloading""").findAll(text.substringBefore("unsubscribedHelper")).count(), text)
    }

    @Test
    fun `BuildSystemPass retires apply-plugin ForgeGradle refmap and skips excluded non-Forge mixin configs in mods toml`() {
        writeJava(
            "demo/mixin/ForgeMixin.java",
            """
            package demo.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(Object.class)
            public class ForgeMixin {}
            """
        )
        writeJava(
            "demo/fabric/FabricEntry.java",
            """
            package demo.fabric;
            import net.fabricmc.api.ClientModInitializer;
            public class FabricEntry implements ClientModInitializer {
                public void onInitializeClient() {}
            }
            """
        )
        writeJava(
            "demo/fabric/mixin/FabricMixin.java",
            """
            package demo.fabric.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(Object.class)
            public class FabricMixin {}
            """
        )
        val forgeMixin = directory.resolve("src/main/resources/demo.mixins.json")
        forgeMixin.parent.createDirectories()
        forgeMixin.writeText(
            """
            {
              "required": true,
              "package": "demo.mixin",
              "mixins": ["ForgeMixin"],
              "refmap": "demo.mixins.refmap.json"
            }
            """.trimIndent()
        )
        val fabricMixin = directory.resolve("src/main/resources/demo-fabric.mixins.json")
        fabricMixin.writeText(
            """
            {
              "required": true,
              "package": "demo.fabric.mixin",
              "client": ["FabricMixin"],
              "refmap": "demo-fabric.refmap.json"
            }
            """.trimIndent()
        )
        val customRefmapMixin = directory.resolve("src/main/resources/demo-custom.mixins.json")
        customRefmapMixin.writeText(
            """
            {
              "required": true,
              "package": "demo.mixin",
              "mixins": ["ForgeMixin"],
              "refmap": "handwritten-custom.refmap.json"
            }
            """.trimIndent()
        )
        val modsToml = directory.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        modsToml.parent.createDirectories()
        modsToml.writeText(
            """
            modLoader="javafml"
            loaderVersion="[1,)"
            license="MIT"
            [[mods]]
            modId="demo"
            version="1.0.0"
            displayName="Demo"
            """.trimIndent()
        )
        directory.resolve("build.gradle").writeText(
            """
            buildscript {
                dependencies {
                    classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '[6.0,6.2)'
                    classpath 'org.spongepowered:mixingradle:0.7.+'
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply plugin: 'org.spongepowered.mixin'
            sourceSets {
                main {
                    java {
                        exclude 'demo/fabric'
                    }
                }
            }
            mixin {
                add sourceSets.main, 'demo.mixins.refmap.json'
                config 'demo.mixins.json'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'
            }
            """.trimIndent()
        )

        val result = BuildSystemPass(offlineMode = true).apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val updatedToml = modsToml.readText()
        assertTrue(updatedToml.contains("demo.mixins.json"), updatedToml)
        assertTrue(updatedToml.contains("demo-custom.mixins.json"), updatedToml)
        assertFalse(updatedToml.contains("demo-fabric.mixins.json"), "Excluded Fabric mixin config must not be registered in neoforge.mods.toml:\n$updatedToml")
        assertFalse(forgeMixin.readText().contains("refmap"), "Retired MixinGradle refmap should be stripped:\n${forgeMixin.readText()}")
        assertTrue(customRefmapMixin.readText().contains("handwritten-custom.refmap.json"), "Unrelated refmap must be preserved:\n${customRefmapMixin.readText()}")
        assertTrue(fabricMixin.readText().contains("demo-fabric.refmap.json"), "Excluded Fabric mixin config must stay untouched:\n${fabricMixin.readText()}")
    }

    @Test
    fun `DeferredHolder stream toList variance inserts explicit Stream type witness for invariant targets and leaves wildcards and lambdas untouched`() {
        val lootFile = writeJava(
            "example/LootGen.java",
            """
            package example;
            import java.util.List;
            import java.util.function.Supplier;
            import java.util.stream.Collectors;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class LootGen {
                private static DeferredRegister<Block> BLOCKS;
                private static DeferredRegister<Item> ITEMS;

                protected Iterable<Block> getKnownBlocks() {
                    return BLOCKS.getEntries().stream().map(DeferredHolder::get).toList();
                }

                protected List<Item> getCollectedItems() {
                    return ITEMS.getEntries().stream().map(Supplier::get).collect(Collectors.toList());
                }

                protected void localVar() {
                    List<Block> blocks = BLOCKS.getEntries().stream().map(DeferredHolder::get).toList();
                }

                protected Iterable<? extends Block> wildcardReturn() {
                    return BLOCKS.getEntries().stream().map(DeferredHolder::get).toList();
                }

                protected Iterable<Block> alreadyWitnessed() {
                    return BLOCKS.getEntries().stream().<Block>map(DeferredHolder::get).toList();
                }

                protected List<Block> nestedLambda() {
                    Supplier<List<? extends Block>> sup = () -> {
                        return BLOCKS.getEntries().stream().map(DeferredHolder::get).toList();
                    };
                    return List.of();
                }
            }
            """
        )
        val res = StructuralRefactorPass().apply(directory)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString("\n"))
        val text = lootFile.readText()
        assertTrue(text.contains("BLOCKS.getEntries().stream().<Block>map(DeferredHolder::value).toList();"), text)
        assertTrue(text.contains("ITEMS.getEntries().stream().<Item>map(Supplier::get).collect(Collectors.toList());"), text)
        assertTrue(text.contains("List<Block> blocks = BLOCKS.getEntries().stream().<Block>map(DeferredHolder::value).toList();"), text)
        assertTrue(text.contains("wildcardReturn() {\n        return BLOCKS.getEntries().stream().map(DeferredHolder::value).toList();"), text)
        assertTrue(text.contains("sup = () -> {\n            return BLOCKS.getEntries().stream().map(DeferredHolder::value).toList();"), text)
        assertFalse(text.contains("<Block><Block>"), text)
    }

    @Test
    fun `BuildSystemPass hybrid buildscript plus plugins block strips duplicate ForgeGradle plugin id`() {
        directory.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { mavenCentral() }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:6.+' }
            }
            plugins {
                id 'net.minecraftforge.gradle' version '5.+'
                id 'eclipse'
            }
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'
            }
            """.trimIndent()
        )
        val res = BuildSystemPass(offlineMode = true).apply(directory)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString("\n"))
        val updated = directory.resolve("build.gradle").readText()
        assertFalse(updated.contains("net.minecraftforge.gradle"), "ForgeGradle plugin id must be stripped from hybrid plugins block:\n$updated")
        assertTrue(updated.contains("net.neoforged.moddev"), updated)
    }

    @Test
    fun `cleanupSimpleChannelRemnants preserves fluent dot-chains and non-channel INSTANCE calls beside ModNetwork while cleaning real orphaned builder remnants`() {
        writeJava(
            "example/network/ModNetwork.java",
            """
            package example.network;
            public class ModNetwork {}
            """
        )
        val fluentHelper = writeJava(
            "example/network/FluentHelper.java",
            """
            package example.network;
            import java.util.ArrayList;
            import java.util.List;
            public class FluentHelper {
                public static final FluentHelper INSTANCE = new FluentHelper();
                public String build(List<String> items) {
                    StringBuilder builder = new StringBuilder();
                    builder
                            .append("a")
                            .append("b");
                    var first = items
                            .stream()
                            .filter(s -> !s.isEmpty())
                            .findFirst()
                            .orElse("x");
                    List<String> copy = new ArrayList<>();
                    copy
                            .add(first);
                    INSTANCE.ping();
                    return builder.toString();
                }
                public void ping() {}
            }
            """
        )
        val orphanedChannel = writeJava(
            "example/network/OldChannel.java",
            """
            package example.network;
            public class OldChannel {
                public static void register() {
                    // TODO: [forge2neo] SimpleChannel field removed after payload migration
                    // TODO: [forge2neo] registerMessage() removed - register via PayloadRegistrar
                    int packetIndex = 0;
                    INSTANCE.messageBuilder(Object.class, 0)
                            .decoder(Object::new)
                            .encoder((a, b) -> {})
                            .consumerMainThread((a, b) -> {})
                            .add();
                    keepAfter();
                }
                private static void keepAfter() {}
            }
            """
        )

        val res = StructuralRefactorPass().apply(directory)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString("\n"))

        val helperText = fluentHelper.readText()
        assertTrue(helperText.contains(".append(\"a\")"), helperText)
        assertTrue(helperText.contains(".append(\"b\");"), helperText)
        assertTrue(helperText.contains(".stream()"), helperText)
        assertTrue(helperText.contains(".filter(s -> !s.isEmpty())"), helperText)
        assertTrue(helperText.contains(".findFirst()"), helperText)
        assertTrue(helperText.contains(".orElse(\"x\");"), helperText)
        assertTrue(helperText.contains(".add(first);"), helperText)
        assertTrue(helperText.contains("INSTANCE.ping();"), helperText)

        val channelText = orphanedChannel.readText()
        assertFalse(channelText.contains("SimpleChannel field removed"), channelText)
        assertFalse(channelText.contains("packetIndex"), channelText)
        assertFalse(channelText.contains("messageBuilder"), channelText)
        assertFalse(channelText.contains("consumerMainThread"), channelText)
        assertTrue(channelText.contains("keepAfter();"), channelText)
    }

    @Test
    fun `Carbon M4C audit fixes fail closed on unresolved Forge mod deps, drop explicit Minecraft param type on ConfigScreenFactory lambda, and guard FQN SubscribeEvent`() {
        // 1. Unresolved Forge curse.maven / fg.deobf mod dependency must fail closed with [MISSING_TARGET_SDK]
        val depDir = directory.resolve("unresolved-forge-mod-dep")
        depDir.createDirectories()
        depDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '[6.0,6.2)'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'
                implementation fg.deobf('curse.maven:nonexistent-forge-mod-999999:1234567')
            }
            """.trimIndent()
        )
        val buildRes = BuildSystemPass(offlineMode = true).apply(depDir)
        assertTrue(
            buildRes.errors.any {
                it.contains("[MISSING_TARGET_SDK]") &&
                    it.contains("unresolved-forge-mod-dependency") &&
                    it.contains("curse.maven:nonexistent-forge-mod-999999")
            },
            "Expected fail-closed [MISSING_TARGET_SDK] error for unresolved Forge mod dep, got: ${buildRes.errors}"
        )

        // Plain non-mod Java library remains unaffected
        val plainLibDir = directory.resolve("plain-java-lib")
        plainLibDir.createDirectories()
        plainLibDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '[6.0,6.2)'
                id 'org.spongepowered.mixin'
                id 'org.parchmentmc.librarian.forgegradle'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'
                implementation 'org.slf4j:slf4j-api:2.0.9'
            }
            """.trimIndent()
        )
        val plainRes = BuildSystemPass(offlineMode = true).apply(plainLibDir)
        assertTrue(plainRes.errors.isEmpty(), "Plain Java lib must not trigger unresolved Forge mod dep error: ${plainRes.errors}")
        val plainUpdated = plainLibDir.resolve("build.gradle").readText()
        assertFalse(plainUpdated.contains("org.spongepowered.mixin"), "Versionless MixinGradle plugin must be stripped:\n$plainUpdated")
        assertFalse(plainUpdated.contains("org.parchmentmc.librarian.forgegradle"), "Versionless Parchment plugin must be stripped:\n$plainUpdated")

        // 2. Explicitly-typed 2-arg ConfigScreenFactory((Minecraft mc, Screen parent) -> ...) drops legacy Minecraft type
        val typedScreen = writeJava(
            "example/TypedScreenHelper.java",
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.screens.Screen;
            import net.neoforged.neoforge.client.ConfigScreenHandler.ConfigScreenFactory;
            public class TypedScreenHelper {
                public static ConfigScreenFactory create() {
                    return new ConfigScreenFactory((Minecraft mc, Screen parent) -> new Screen(null) {});
                }
            }
            """
        )
        // 3. FQN @net.neoforged.bus.api.SubscribeEvent on base ModConfigEvent is also guarded
        val fqnCfg = writeJava(
            "example/FqnCfgMod.java",
            """
            package example;
            import net.neoforged.fml.event.config.ModConfigEvent;
            public class FqnCfgMod {
                @net.neoforged.bus.api.SubscribeEvent
                public static void onFqn(ModConfigEvent evt) {
                    bake();
                }
                private static void bake() {}
            }
            """
        )
        val structRes = StructuralRefactorPass().apply(directory)
        assertTrue(structRes.errors.isEmpty(), structRes.errors.joinToString("\n"))
        val screenText = typedScreen.readText()
        assertTrue(screenText.contains("public static IConfigScreenFactory create()"), screenText)
        assertTrue(screenText.contains("return (mc, parent) -> new Screen(null) {};"), screenText)
        assertFalse(screenText.contains("(Minecraft mc, Screen parent)"), screenText)
        val fqnText = fqnCfg.readText()
        assertTrue(fqnText.contains("if (evt instanceof ModConfigEvent.Unloading) return;"), fqnText)
    }

    @Test
    fun `M5G rules handle brace-safe mixin block removal, jarJar enable and bundled MixinExtras, tick phase else-return, and FinalizeSpawnEvent Either spawner owner`() {
        // 1. Old-style buildscript + mixin { "${project.modId}.refmap.json" } + jarJar.enable() + bundled MixinExtras
        val buildDir = directory.resolve("m5g-build")
        buildDir.createDirectories()
        buildDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { mavenCentral() }
                dependencies {
                    classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '[6.0,6.2)'
                    classpath 'org.spongepowered:mixingradle:0.7.+'
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply plugin: 'org.spongepowered.mixin'
            mixin {
                add sourceSets.main, "${'$'}{project.modId}.refmap.json"
                config "${'$'}{project.modId}.mixins.json"
            }
            jarJar.enable()
            dependencies {
                minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'
                compileOnly(annotationProcessor("com.github.llamalad7.mixinextras:mixinextras-common:0.2.0-beta.6"))
                implementation(jarJar("com.github.llamalad7.mixinextras:mixinextras-forge:0.2.0-beta.6")) {
                    transitive = false
                    jarJar.ranged(it, "[0.2.0-beta.6,)")
                }
            }
            """.trimIndent()
        )
        val buildRes = BuildSystemPass(offlineMode = true).apply(buildDir)
        assertTrue(buildRes.errors.isEmpty(), buildRes.errors.joinToString("\n"))
        val updatedGradle = buildDir.resolve("build.gradle").readText()
        assertFalse(updatedGradle.contains(".refmap.json"), "Brace-safe mixin block removal must not leave trailing refmap fragment:\n$updatedGradle")
        assertFalse(updatedGradle.contains("jarJar.enable"), updatedGradle)
        assertFalse(updatedGradle.contains("mixinextras-forge"), updatedGradle)
        assertFalse(updatedGradle.contains("mixinextras-common"), updatedGradle)
        assertFalse(updatedGradle.contains("jarJar.ranged"), updatedGradle)

        // 2. TickEvent.ClientTickEvent with `if (event.phase == TickEvent.Phase.START) { ... } else return;`
        val tickFile = writeJava(
            "example/TickGuard.java",
            """
            package example;
            import net.neoforged.neoforge.client.event.ClientTickEvent;
            import net.neoforged.bus.api.SubscribeEvent;
            public class TickGuard {
                private static int ticks = 0;
                @SubscribeEvent
                public static void onTick(ClientTickEvent.Pre event) {
                    if (event.phase == TickEvent.Phase.START) {
                        ticks++;
                    } else return;
                }
            }
            """
        )

        // 3. FinalizeSpawnEvent#getSpawner() forwarded into helper using getSpawnerBlockEntity()
        val spawnerFile = writeJava(
            "example/SpawnerHandler.java",
            """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BaseSpawner;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
            import net.neoforged.bus.api.SubscribeEvent;
            public class SpawnerHandler {
                @SubscribeEvent
                public void onSpawn(FinalizeSpawnEvent event) {
                    if (event.getSpawner() != null) {
                        handle(event.getLevel().getLevel(), event.getSpawner());
                    }
                }
                private static void handle(Level level, BaseSpawner spawner) {
                    if (spawner.getSpawnerBlockEntity() != null) {
                        BlockPos pos = spawner.getSpawnerBlockEntity().getBlockPos();
                    }
                }
            }
            """
        )

        val structRes = StructuralRefactorPass().apply(directory)
        assertTrue(structRes.errors.isEmpty(), structRes.errors.joinToString("\n"))

        val tickText = tickFile.readText()
        assertFalse(tickText.contains("else return"), "Dead else-return branch must be removed when unwrapping phase if:\n$tickText")
        assertTrue(tickText.contains("ticks++;"), tickText)

        val spawnerText = spawnerFile.readText()
        assertTrue(spawnerText.contains("handle(Level level, Either<BlockEntity, Entity> spawner)"), spawnerText)
        assertTrue(spawnerText.contains("spawner.left().orElse(null)"), spawnerText)
        assertFalse(spawnerText.contains("getSpawnerBlockEntity"), spawnerText)

        // 4. Negative refusal: FinalizeSpawnEvent#getSpawner() passed into helper calling unsupported BaseSpawner method
        val badDir = directory.resolve("bad-spawner-refusal")
        val badFile = badDir.resolve("src/main/java/example/BadSpawner.java")
        badFile.parent.createDirectories()
        badFile.writeText(
            """
            package example;
            import net.minecraft.world.level.BaseSpawner;
            import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
            public class BadSpawner {
                public void onSpawn(FinalizeSpawnEvent event) {
                    if (event.getSpawner() != null) {
                        mutate(event.getSpawner());
                    }
                }
                private static void mutate(BaseSpawner spawner) {
                    spawner.getSpin();
                }
            }
            """.trimIndent()
        )
        val badRes = StructuralRefactorPass().apply(badDir)
        assertTrue(
            badRes.errors.any { it.contains("[NON_LOSSLESS_FEATURE]") && it.contains("finalize-spawn-spawner-owner") },
            "Expected fail-closed [NON_LOSSLESS_FEATURE] refusal on unsupported BaseSpawner method, got: ${badRes.errors}"
        )
    }

    @Test
    fun `ConfigScreenFactory helper rule refuses explicitly when legacy Minecraft parameter is used in lambda body`() {
        writeJava(
            "example/BadClientHelper.java",
            """
            package example;
            import net.neoforged.neoforge.client.ConfigScreenHandler.ConfigScreenFactory;
            public class BadClientHelper {
                public static ConfigScreenFactory create() {
                    return new ConfigScreenFactory((minecraft, screen) -> {
                        minecraft.getWindow();
                        return screen;
                    });
                }
            }
            """
        )
        val res = StructuralRefactorPass().apply(directory)
        assertTrue(
            res.errors.any { it.contains("[NON_LOSSLESS_FEATURE]") && it.contains("config-screen-factory-helper") },
            "Expected [NON_LOSSLESS_FEATURE] refusal, got: ${res.errors}"
        )
    }

    @Test
    fun `Rule 20 emits BaseSpawner bridge overload for non-private helper and BuildSystemPass migrates tasks jarJar and fg component`() {
        // 1. Non-private helper receives FinalizeSpawnEvent#getSpawner() -> migrated to Either + BaseSpawner bridge overload;
        //    private helper stays single Either overload without redundant bridge.
        val spawnerFile = writeJava(
            "example/PublicSpawnerHandler.java",
            """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.BaseSpawner;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
            import net.neoforged.bus.api.SubscribeEvent;
            public class PublicSpawnerHandler {
                @SubscribeEvent
                public void onSpawn(FinalizeSpawnEvent event) {
                    if (event.getSpawner() != null) {
                        handleSpawner(event.getLevel().getLevel(), event.getSpawner(), event.getEntity());
                    }
                }
                public static void handleSpawner(Level level, BaseSpawner spawner, Entity entity) {
                    ageInternal(level, spawner);
                }
                private static void ageInternal(Level level, BaseSpawner spawner) {
                    if (spawner.getSpawnerBlockEntity() != null) {
                        BlockPos pos = spawner.getSpawnerBlockEntity().getBlockPos();
                    }
                }
            }
            """
        )

        val structRes = StructuralRefactorPass().apply(directory)
        assertTrue(structRes.errors.isEmpty(), structRes.errors.joinToString("\n"))
        val spawnerText = spawnerFile.readText()
        assertTrue(spawnerText.contains("public static void handleSpawner(Level level, Either<BlockEntity, Entity> spawner, Entity entity)"), spawnerText)
        assertTrue(spawnerText.contains("public static void handleSpawner(Level level, BaseSpawner spawner, Entity entity)"), spawnerText)
        assertTrue(spawnerText.contains("handleSpawner(level, spawner != null ? spawner.getOwner() : null, entity);"), spawnerText)
        assertTrue(spawnerText.contains("import net.minecraft.world.level.BaseSpawner;"), spawnerText)
        assertFalse(spawnerText.contains("private static void ageInternal(Level level, BaseSpawner spawner)"), spawnerText)
        assertTrue(spawnerText.contains("private static void ageInternal(Level level, Either<BlockEntity, Entity> spawner)"), spawnerText)

        // 2. BuildSystemPass: tasks.jarJar { archiveClassifier = ""; finalizedBy reobf.maybeCreate('jarJar') },
        //    Jar-typed helper call on tasks.jarJar, fg.component(it), and tasks.jarJar.archiveFile.
        val buildDir = directory.resolve("jarjar-visuality-style")
        buildDir.createDirectories()
        buildDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle'
                id 'maven-publish'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'
            }
            void configureArchive(Jar jarTask) {
                jarTask.configure { from 'LICENSE' }
            }
            void untypedHelper(Object task) {}
            jar {
                finalizedBy 'reobfJar'
            }
            tasks.jarJar {
                archiveClassifier = ""
                finalizedBy reobf.maybeCreate('jarJar')
            }
            configureArchive(jar)
            configureArchive(tasks.jarJar)
            untypedHelper(tasks.jarJar)
            publishing {
                publications {
                    mavenJava(MavenPublication) {
                        artifactId = 'demo'
                        fg.component(it)
                    }
                    mavenDup(MavenPublication) {
                        from components.java
                        fg.component(it)
                    }
                }
            }
            publishMods {
                file = tasks.jarJar.archiveFile
            }
            """.trimIndent()
        )
        val buildRes = BuildSystemPass(offlineMode = true).apply(buildDir)
        assertTrue(buildRes.errors.isEmpty(), buildRes.errors.joinToString("\n"))
        val updated = buildDir.resolve("build.gradle").readText()
        assertFalse(updated.contains("archiveClassifier"), updated)
        assertFalse(updated.contains("reobf.maybeCreate"), updated)
        assertFalse(updated.contains("configureArchive(tasks.jarJar)"), updated)
        assertTrue(updated.contains("configureArchive(jar)"), updated)
        assertTrue(updated.contains("untypedHelper(tasks.jarJar)"), "Non-Jar-typed helper must stay untouched:\n$updated")
        assertFalse(updated.contains("fg.component("), updated)
        assertTrue(updated.contains("from components.java"), updated)
        assertEquals(2, Regex("""from components\.java""").findAll(updated).count(), updated)
        assertTrue(updated.contains("file = tasks.jar.archiveFile"), updated)
    }

    @Test
    fun `Hybrid plugins block strips versioned ForgeGradle id completely, mixed ServerTickEvent splits with shared getServer, single START Post retargets to Pre, and MobType WATER maps to AQUATIC`() {
        // 1. Hybrid buildscript + plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' } + apply plugin
        val hybridDir = directory.resolve("hybrid-versioned-fg")
        hybridDir.createDirectories()
        hybridDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { mavenCentral() }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            plugins {
                id 'eclipse'
                id 'maven-publish'
                id 'net.minecraftforge.gradle' version '[6.0,6.2)'
            }
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'
            }
            """.trimIndent()
        )
        val buildRes = BuildSystemPass(offlineMode = true).apply(hybridDir)
        assertTrue(buildRes.errors.isEmpty(), buildRes.errors.joinToString("\n"))
        val gradleText = hybridDir.resolve("build.gradle").readText()
        assertFalse(gradleText.contains("net.minecraftforge.gradle"), gradleText)
        assertFalse(gradleText.contains("version '[6.0,6.2)'"), "Version clause must not be left dangling:\n$gradleText")
        assertTrue(gradleText.contains("net.neoforged.moddev"), gradleText)

        // 2. Two-phase ServerTickEvent handler calling event.getServer() after TextReplacementPass removed TickEvent import
        val serverTickFile = writeJava(
            "example/ServerTickSplit.java",
            """
            package example;
            import net.minecraft.server.MinecraftServer;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.event.tick.ServerTickEvent;
            public class ServerTickSplit {
                private boolean pending;
                @SubscribeEvent
                public void onTick(ServerTickEvent.Post event) {
                    MinecraftServer server = event.getServer();
                    if (event.phase == TickEvent.Phase.END) {
                        if (this.pending) {
                            this.pending = false;
                            finish(server);
                        }
                        return;
                    }
                    prepare(server);
                }
                private void finish(MinecraftServer s) {}
                private void prepare(MinecraftServer s) {}
            }
            """
        )

        // 3. Single START-phase Post handler with compound condition + negative early-return Post handler + MobType.WATER/ILLAGER
        val clientAndMobFile = writeJava(
            "example/ClientAndMobChecks.java",
            """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.MobType;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.ClientTickEvent;
            public class ClientAndMobChecks {
                @SubscribeEvent
                public static void onStartOnly(ClientTickEvent.Post event) {
                    if (event.phase == TickEvent.Phase.START && ready()) {
                        tickStart();
                    }
                }
                @SubscribeEvent
                public static void onEndViaEarlyReturn(ClientTickEvent.Post event) {
                    if (event.phase == TickEvent.Phase.START) return;
                    tickEnd();
                }
                static boolean isAquaticOrNotIllager(LivingEntity e) {
                    return e.getMobType() == MobType.WATER || MobType.ILLAGER != e.getMobType();
                }
                private static boolean ready() { return true; }
                private static void tickStart() {}
                private static void tickEnd() {}
            }
            """
        )

        val structRes = StructuralRefactorPass().apply(directory)
        assertTrue(structRes.errors.isEmpty(), structRes.errors.joinToString("\n"))

        val serverText = serverTickFile.readText()
        assertTrue(serverText.contains("ServerTickEvent.Pre event"), serverText)
        assertTrue(serverText.contains("ServerTickEvent.Post event"), serverText)
        assertFalse(serverText.contains("event.phase"), serverText)
        assertTrue(serverText.contains("prepare(server);"), serverText)
        assertTrue(serverText.contains("finish(server);"), serverText)

        val clientText = clientAndMobFile.readText()
        assertTrue(clientText.contains("onStartOnly(ClientTickEvent.Pre event)"), clientText)
        assertTrue(clientText.contains("onEndViaEarlyReturn(ClientTickEvent.Post event)"), clientText)
        assertFalse(clientText.contains("event.phase"), clientText)
        assertTrue(clientText.contains("e.getType().is(EntityTypeTags.AQUATIC)"), clientText)
        assertTrue(clientText.contains("!e.getType().is(EntityTypeTags.ILLAGER)"), clientText)
    }

    @Test
    fun `BuildSystemPass retires genuine generated main refmaps strictly and leaves comments, multiline strings, non-top-level blocks, apply false, ungenerated, and bundled refmaps untouched`() {
        val pass = BuildSystemPass(offlineMode = true)

        // Positive cases: both bare apply-plugin and buildscript-mixed apply-plugin builds retire ONLY
        // genuine generated main refmaps while preserving bundled, test-sourceSet, and ungenerated refmaps.
        for (variant in listOf("bare-apply", "buildscript-mixed")) {
            val project = directory.resolve("refmap-pos-$variant").createDirectories()
            val resources = project.resolve("src/main/resources").createDirectories()
            val script = if (variant == "bare-apply") {
                """
                apply plugin: 'net.minecraftforge.gradle'
                apply plugin: 'org.spongepowered.mixin'
                version = '1.0'
                group = 'example'
                mixin {
                    add sourceSets.main, 'example.refmap.json'
                    add sourceSets.main, 'bundled.refmap.json'
                    add sourceSets.test, 'tests.refmap.json'
                    add sourceSets.main, "${'$'}{unknown_var}.refmap.json"
                    config 'example.mixins.json'
                }
                """.trimIndent()
            } else {
                """
                buildscript {
                    repositories { mavenCentral() }
                    dependencies { classpath 'org.spongepowered:mixingradle:0.7-SNAPSHOT' }
                }
                plugins {
                    id 'eclipse'
                    id 'maven-publish'
                }
                apply plugin: 'net.minecraftforge.gradle'
                apply plugin: 'org.parchmentmc.librarian.forgegradle'
                apply plugin: 'org.spongepowered.mixin'
                version = '1.0'
                group = 'example'
                mixin {
                    add sourceSets.main, 'example.refmap.json'
                    add sourceSets.main, 'bundled.refmap.json'
                    add sourceSets.test, 'tests.refmap.json'
                    add sourceSets.main, "${'$'}{unknown_var}.refmap.json"
                    config 'example.mixins.json'
                }
                """.trimIndent()
            }
            project.resolve("build.gradle").writeText(script)
            resources.resolve("META-INF").createDirectories().resolve("mods.toml").writeText("[[mods]]\nmodId=\"example\"\n")
            resources.resolve("bundled.refmap.json").writeText("""{"mappings":{}}""")

            val configs = listOf(
                "example" to "example.refmap.json",
                "bundled" to "bundled.refmap.json",
                "tests" to "tests.refmap.json",
                "ungenerated" to "ungenerated.refmap.json"
            ).associate { (name, refmap) ->
                name to resources.resolve("$name.mixins.json").also {
                    it.writeText("""{"package":"example.mixins","required":true,"refmap":"$refmap","mixins":["KeepMe"]}""")
                }
            }

            val result = pass.apply(project)
            assertEquals(1, result.changes.count { it.ruleId == "build-retire-generated-mixin-refmap" }, "$variant: ${result.errors}")
            val retired = configs.getValue("example").readText()
            assertFalse("refmap" in retired, "$variant expected generated main refmap to be retired:\n$retired")
            assertTrue("KeepMe" in retired, retired)
            for (keep in listOf("bundled", "tests", "ungenerated")) {
                val keptText = configs.getValue(keep).readText()
                assertTrue("refmap" in keptText, "$variant $keep refmap must remain untouched:\n$keptText")
            }
        }

        // Negative controls: commented-out plugin line, block comment, triple-quoted multiline string,
        // non-top-level subprojects block, apply false / apply: false / apply(false) MUST all remain untouched!
        val negativeCases = mapOf(
            "line-comment" to """
                // apply plugin: 'net.minecraftforge.gradle'
                // apply plugin: 'org.spongepowered.mixin'
                plugins {
                    id 'java-library'
                }
                // mixin { add sourceSets.main, 'example.refmap.json' }
            """.trimIndent(),
            "block-comment" to """
                /*
                apply plugin: 'net.minecraftforge.gradle'
                apply plugin: 'org.spongepowered.mixin'
                mixin { add sourceSets.main, 'example.refmap.json' }
                */
                plugins {
                    id 'java-library'
                }
            """.trimIndent(),
            "multiline-string" to """
                plugins {
                    id 'java-library'
                }
                def doc = ${"\"\"\""}
                apply plugin: 'net.minecraftforge.gradle'
                apply plugin: 'org.spongepowered.mixin'
                mixin { add sourceSets.main, 'example.refmap.json' }
                ${"\"\"\""}
            """.trimIndent(),
            "apply-false" to """
                plugins {
                    id 'net.minecraftforge.gradle' version '6.0.+' apply false
                    id 'org.spongepowered.mixin' version '0.7.+' apply false
                }
                mixin {
                    add sourceSets.main, 'example.refmap.json'
                }
            """.trimIndent(),
            "apply-colon-false" to """
                plugins {
                    id 'net.minecraftforge.gradle' version '6.0.+' apply: false
                    id 'org.spongepowered.mixin' version '0.7.+' apply: false
                }
                mixin {
                    add sourceSets.main, 'example.refmap.json'
                }
            """.trimIndent(),
            "subprojects-non-top-level" to """
                plugins {
                    id 'java-library'
                }
                subprojects {
                    apply plugin: 'net.minecraftforge.gradle'
                    apply plugin: 'org.spongepowered.mixin'
                    mixin {
                        add sourceSets.main, 'example.refmap.json'
                    }
                }
            """.trimIndent(),
            "legacyforge-apply-false" to """
                plugins {
                    id 'net.neoforged.moddev.legacyforge' version '2.0.107' apply false
                }
                mixin {
                    add sourceSets.main, 'example.refmap.json'
                }
            """.trimIndent()
        )
        for ((name, script) in negativeCases) {
            val project = directory.resolve("refmap-neg-$name").createDirectories()
            val resources = project.resolve("src/main/resources").createDirectories()
            project.resolve("build.gradle").writeText(script)
            resources.resolve("META-INF").createDirectories().resolve("mods.toml").writeText("[[mods]]\nmodId=\"example\"\n")
            val cfg = resources.resolve("example.mixins.json").also {
                it.writeText("""{"package":"example.mixins","required":true,"refmap":"example.refmap.json","mixins":["KeepMe"]}""")
            }
            val result = pass.apply(project)
            assertTrue(
                result.changes.none { it.ruleId == "build-retire-generated-mixin-refmap" },
                "$name unexpectedly retired refmap"
            )
            assertTrue("example.refmap.json" in cfg.readText(), "$name mutated refmap:\n${cfg.readText()}")
        }
    }
}
