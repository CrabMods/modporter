package com.modporter.rules.forge1182to1192

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1182ToForge1192WholeModPassesTest {
    @TempDir lateinit var temp: Path

    @Test fun `mapping tables load cleanly with verified 1_18_2 to 1_19_2 entries`() {
        val m = Forge1182ToForge1192Mappings.INSTANCE
        assertEquals(
            "net.minecraft.world.level.levelgen.structure.Structure",
            m.mapClassName("net.minecraft.world.level.levelgen.feature.StructureFeature"),
        )
        assertEquals(
            "net.minecraft.network.chat.MutableComponent",
            m.mapClassName("net.minecraft.network.chat.BaseComponent"),
        )
        assertTrue(m.srg1192Fields.isNotEmpty() || m.srg1192Methods.isNotEmpty())
    }

    @Test fun `migrates gradle, resources, components, RandomSource, RegisterEvent, BiomeModifier, and events without reflection`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = temp.resolve("samplemod").createDirectories()

        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+', changing: true }
            }
            apply plugin: 'net.minecraftforge.gradle'
            java.toolchain.languageVersion = JavaLanguageVersion.of(17)
            minecraft {
                mappings channel: 'official', version: '1.18.2'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.3.0'
            }
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.18.2\nforge_version=40.3.0\n")
        val resDir = modDir.resolve("src/main/resources").createDirectories()
        resDir.resolve("META-INF").createDirectories().resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="samplemod"
            version="1.0.0"
            [[dependencies.samplemod]]
                modId="forge"
                mandatory=true
                versionRange="[40,)"
            [[dependencies.samplemod]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.18.2,1.19)"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack": {"description": "Sample", "pack_format": 8}}""")
        resDir.resolve("samplemod.mixins.json").writeText(
            """{"required": true, "package": "com.example.samplemod.mixin", "compatibilityLevel": "JAVA_17", "mixins": ["ClientHudMixin"]}"""
        )

        val pkgDir = modDir.resolve("src/main/java/com/example/samplemod").createDirectories()
        pkgDir.resolve("ClientHudMixin.java").writeText(
            """
            package com.example.samplemod.mixin;
            import net.minecraft.client.gui.Gui;
            public @interface Mixin {}
            class ClientHudMixin { Gui gui; }
            """.trimIndent()
        )
        pkgDir.resolve("SampleMod.java").writeText(
            """
            package com.example.samplemod;
            import java.util.Random;
            import java.util.UUID;
            import net.minecraft.Util;
            import net.minecraft.core.BlockPos;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.chat.Component;
            import net.minecraft.network.chat.TextComponent;
            import net.minecraft.network.chat.TranslatableComponent;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.common.BiomeDictionary;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.event.entity.EntityJoinWorldEvent;
            import net.minecraftforge.event.entity.player.PlayerEvent;
            import net.minecraftforge.event.world.BiomeLoadingEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.registries.ForgeRegistryEntry;

            public class SampleMod {
                public static class CustomBlock extends Block {
                    public CustomBlock(Properties p) { super(p); }
                    @Override public void animateTick(BlockState state, Level level, BlockPos pos, Random rand) {
                        if (rand.nextInt(4) == 0) {}
                    }
                }

                public static class CustomItem extends Item {
                    public CustomItem(Properties p) { super(p); }
                    @Override public ItemStack getContainerItem(ItemStack stack) { return ItemStack.EMPTY; }
                }

                public static class CustomBlockEntity extends BlockEntity {
                    public CustomBlockEntity(BlockPos p, BlockState s) { super(p, s); }
                    @Override public CompoundTag save(CompoundTag tag) {
                        super.save(tag);
                        return tag;
                    }
                }

                @SubscribeEvent
                public static void registerBlocks(RegistryEvent.Register<Block> event) {
                    event.getRegistry().register(new CustomBlock(Block.Properties.of()).setRegistryName("sample_block"));
                }

                @SubscribeEvent
                public static void onJoin(EntityJoinWorldEvent event) {
                    Level lvl = event.getWorld();
                }

                @SubscribeEvent
                public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
                    Player p = event.getPlayer();
                    p.sendMessage(new TranslatableComponent("msg.samplemod.hello", new TextComponent("world")), Util.NIL_UUID);
                }

                @SubscribeEvent
                public static void onBiomeLoad(BiomeLoadingEvent event) {
                    if (event.getCategory() == Biome.BiomeCategory.NETHER) {
                        event.getGeneration().addFeature(null, null);
                    }
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val gradleAfter = modDir.resolve("build.gradle").readText()
        assertTrue("1.19.2-43.5.0" in gradleAfter, gradleAfter)
        assertTrue("channel: 'official', version: '1.19.2'" in gradleAfter, gradleAfter)

        val tomlAfter = resDir.resolve("META-INF/mods.toml").readText()
        assertTrue("loaderVersion=\"[43,)\"" in tomlAfter, tomlAfter)
        assertTrue("[1.19.2,1.20)" in tomlAfter, tomlAfter)

        val mcmetaAfter = resDir.resolve("pack.mcmeta").readText()
        assertTrue("\"pack_format\": 9" in mcmetaAfter, mcmetaAfter)
        assertTrue("\"forge:data_pack_format\": 10" in mcmetaAfter, mcmetaAfter)

        val javaAfter = pkgDir.resolve("SampleMod.java").readText()
        assertFalse("TextComponent" in javaAfter, javaAfter)
        assertFalse("TranslatableComponent" in javaAfter, javaAfter)
        assertFalse("RegistryEvent" in javaAfter, javaAfter)
        assertFalse("BiomeLoadingEvent" in javaAfter, javaAfter)
        assertFalse("EntityJoinWorldEvent" in javaAfter, javaAfter)
        assertTrue("Component.literal(\"world\")" in javaAfter, javaAfter)
        assertTrue("Component.translatable(\"msg.samplemod.hello\"" in javaAfter, javaAfter)
        assertTrue("p.sendSystemMessage(" in javaAfter, javaAfter)
        assertTrue("RandomSource rand" in javaAfter, javaAfter)
        assertTrue("RegisterEvent event" in javaAfter, javaAfter)
        assertTrue("EntityJoinLevelEvent event" in javaAfter, javaAfter)
        assertTrue("event.getLevel()" in javaAfter, javaAfter)
        assertTrue("event.getEntity()" in javaAfter, javaAfter)
        assertTrue("getCraftingRemainingItem" in javaAfter, javaAfter)
        assertTrue("implements BiomeModifier" in javaAfter, javaAfter)
        assertTrue("public void saveAdditional(CompoundTag tag)" in javaAfter, javaAfter)
        assertTrue("super.saveAdditional(tag);" in javaAfter, javaAfter)
        assertFalse("super.save(tag);" in javaAfter, javaAfter)
        assertTrue("ForgeRegistries.Keys.BIOME_MODIFIER_SERIALIZERS" in javaAfter, javaAfter)
        assertFalse("Class.forName" in javaAfter, javaAfter)
        assertFalse("ObfuscationReflectionHelper" in javaAfter, javaAfter)

        val generatedBiomeModifier = resDir.resolve("data/samplemod/forge/biome_modifier/samplemod_onbiomeload_1.json")
        assertTrue(Files.isRegularFile(generatedBiomeModifier), "Expected generated BiomeModifier JSON")
        assertTrue("\"samplemod:samplemod_onbiomeload_1\"" in generatedBiomeModifier.readText(), generatedBiomeModifier.readText())
    }

    @Test fun `migrates structures, helpers, sounds, render layers, protected overrides, and worldgen structure jsons`() {
        val sdkLock = buildExtendedSdkLock(temp.resolve("sdk-ext"))
        val modDir = temp.resolve("structmod").createDirectories()

        modDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
            }
            java.toolchain.languageVersion = JavaLanguageVersion.of(17)
            minecraft {
                mappings channel: 'official', version: '1.18.2'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.2.0'
            }
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText("mod_version=1.0.0\n")
        val resDir = modDir.resolve("src/main/resources")
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="structmod"
            version="1.0.0"
            displayName="Struct Mod"
            [[dependencies.structmod]]
            modId="forge"
            mandatory=true
            versionRange="[40,)"
            ordering="NONE"
            side="BOTH"
            [[dependencies.structmod]]
            modId="minecraft"
            mandatory=true
            versionRange="[1.18.2,1.19)"
            ordering="NONE"
            side="BOTH"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"pack_format":8,"description":"structmod"}}""")

        val structureJsonDir = resDir.resolve("data/structmod/worldgen/configured_structure_feature").createDirectories()
        structureJsonDir.resolve("tower.json").writeText(
            """
            {
              "type": "structmod:tower",
              "config": {
                "start_pool": "structmod:tower/start",
                "size": 4
              },
              "biomes": "#structmod:has_tower",
              "adapt_noise": true,
              "spawn_overrides": {}
            }
            """.trimIndent()
        )
        val tagDir = resDir.resolve("data/structmod/tags/worldgen/configured_structure_feature").createDirectories()
        tagDir.resolve("has_tower.json").writeText("""{"replace": false, "values": ["structmod:tower"]}""")

        val pkgDir = modDir.resolve("src/main/java/com/example/structmod").createDirectories()
        pkgDir.resolve("ModUtils.java").writeText(
            """
            package com.example.structmod;

            import net.minecraft.world.item.Item;
            import net.minecraftforge.registries.IForgeRegistryEntry;

            public class ModUtils {
                public static <T extends IForgeRegistryEntry<T>> T register(T entry, String name) {
                    return entry.setRegistryName("structmod", name);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("ModStructures.java").writeText(
            """
            package com.example.structmod;

            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.levelgen.feature.StructureFeature;
            import net.minecraft.world.level.levelgen.feature.configurations.JigsawConfiguration;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;

            public class ModStructures {
                public static final DeferredRegister<StructureFeature<?>> STRUCTURES =
                    DeferredRegister.create(ForgeRegistries.STRUCTURE_FEATURES, "structmod");
                public static final RegistryObject<StructureFeature<JigsawConfiguration>> TOWER =
                    STRUCTURES.register("tower", TowerStructure::new);
                public static final DeferredRegister<Item> ITEMS =
                    DeferredRegister.create(ForgeRegistries.ITEMS, "structmod");
                public static class CustomItem extends Item {
                    public CustomItem() { super(new Item.Properties()); }
                }
                public static final RegistryObject<CustomItem> CUSTOM =
                    ITEMS.register("custom", CustomItem::new);
            }
            """.trimIndent()
        )
        pkgDir.resolve("TowerStructure.java").writeText(
            """
            package com.example.structmod;

            import java.util.Optional;
            import net.minecraft.world.level.levelgen.feature.JigsawFeature;
            import net.minecraft.world.level.levelgen.feature.configurations.JigsawConfiguration;
            import net.minecraft.world.level.levelgen.structure.pieces.PieceGenerator;
            import net.minecraft.world.level.levelgen.structure.pieces.PieceGeneratorSupplier;

            public class TowerStructure extends JigsawFeature {
                public TowerStructure() {
                    super(JigsawConfiguration.CODEC, 0, true, true, ctx -> true);
                }

                public static Optional<PieceGenerator<JigsawConfiguration>> createPiecesGenerator(PieceGeneratorSupplier.Context<JigsawConfiguration> context) {
                    return Optional.empty();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("FortStructure.java").writeText(
            """
            package com.example.structmod;

            import java.util.Optional;
            import net.minecraft.world.level.levelgen.feature.StructureFeature;
            import net.minecraft.world.level.levelgen.structure.pieces.PieceGenerator;
            import net.minecraft.world.level.levelgen.structure.pieces.PieceGeneratorSupplier;

            public class FortStructure extends StructureFeature<Object> {
                public FortStructure() {
                    super(null, FortStructure::createPiecesGenerator);
                }

                public static Optional<PieceGenerator<Object>> createPiecesGenerator(PieceGeneratorSupplier.Context<Object> context) {
                    return Optional.of((builder, cfgCtx) -> {});
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SimpleKeepStructure.java").writeText(
            """
            package com.example.structmod;

            import com.mojang.serialization.Codec;
            import net.minecraft.world.level.levelgen.GenerationStep;
            import net.minecraft.world.level.levelgen.feature.StructureFeature;
            import net.minecraft.world.level.levelgen.structure.pieces.PieceGenerator;
            import net.minecraft.world.level.levelgen.structure.pieces.PieceGeneratorSupplier;

            public class SimpleKeepStructure extends StructureFeature<Object> {
                public SimpleKeepStructure(Codec<Object> codec) {
                    super(codec, PieceGeneratorSupplier.simple(SimpleKeepStructure::checkLoc, SimpleKeepStructure::genPieces));
                }

                private static boolean checkLoc(PieceGeneratorSupplier.Context<Object> ctx) {
                    return ctx.validBiomeOnTop(null);
                }

                private static void genPieces(Object builder, PieceGenerator.Context<Object> ctx) {
                    ctx.structureManager();
                    SimpleKeepStructurePiece.addPiece(ctx.random());
                }

                @Override
                public GenerationStep.Decoration step() {
                    return GenerationStep.Decoration.SURFACE_STRUCTURES;
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SimpleKeepStructurePiece.java").writeText(
            """
            package com.example.structmod;

            import java.util.Random;

            public class SimpleKeepStructurePiece {
                public static void addPiece(Random rand) {}
            }
            """.trimIndent()
        )
        pkgDir.resolve("ClientAndDataExtras.java").writeText(
            """
            package com.example.structmod;

            import java.util.ArrayList;
            import java.util.List;
            import java.util.Set;
            import net.minecraft.core.Holder;
            import net.minecraft.core.particles.ParticleType;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.network.chat.TextComponent;
            import net.minecraft.network.protocol.game.ClientboundAddMobPacket;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
            import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
            import net.minecraftforge.client.gui.ForgeIngameGui;
            import net.minecraftforge.client.gui.OverlayRegistry;
            import net.minecraftforge.common.BiomeDictionary;
            import net.minecraftforge.common.crafting.conditions.ICondition;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.event.world.BiomeLoadingEvent;
            import net.minecraftforge.eventbus.api.IEventBus;

            public class ClientAndDataExtras implements ICondition {
                public static final List<ParticleType<?>> PARTICLES = new ArrayList<>();

                public static <T extends ParticleType<?>> T addParticle(String id, T p) {
                    p.setRegistryName(new ResourceLocation("structmod", id));
                    PARTICLES.add(p);
                    return p;
                }

                public static void registerParticles(RegistryEvent.Register<ParticleType<?>> event) {
                    for (ParticleType<?> p : PARTICLES) {
                        event.getRegistry().register(p);
                    }
                }

                public static void registerEggs(RegistryEvent.Register<Item> event) {
                    Item egg;
                    event.getRegistry().registerAll(
                        egg = new Item(new Item.Properties()).setRegistryName("structmod", "egg_one")
                    );
                }

                @Override
                public boolean test() {
                    return true;
                }

                public void wireExtras(
                    IEventBus bus,
                    DataGenerator gen,
                    StructurePieceSerializationContext pieceCtx,
                    ConfiguredStructureFeature<?, ?> csf,
                    Holder<Biome> biomeHolder,
                    ClientboundAddMobPacket pkt
                ) {
                    bus.addListener(ClientAndDataExtras::onBiomeLoad);
                    gen.addProvider(new Object());
                    String s = new TextComponent("hi").getContents();
                    List<net.minecraft.network.chat.Component> texts = new ArrayList<>();
                    texts.forEach(t -> { String inner = t.getContents(); });
                    pieceCtx.structureManager();
                    Object st = csf.feature;
                    if (Biome.getBiomeCategory(biomeHolder) == Biome.BiomeCategory.MUSHROOM) {
                        return;
                    }
                    BiomeDictionary.Type t = BiomeDictionary.Type.getType("FOREST");
                    Set<ResourceKey<Biome>> b = BiomeDictionary.getBiomes(t);
                    OverlayRegistry.registerOverlayAbove(ForgeIngameGui.FOOD_LEVEL_ELEMENT, "Mana Level", (gui, ms, pt, w, h) -> {
                        int rh = gui.right_height;
                    });
                    OverlayRegistry.registerOverlayBottom("structmod:bottom_hud", (gui, ms, pt, w, h) -> {});
                    String modId = "structmod";
                    OverlayRegistry.registerOverlayBottom(modId + ":tooltip", (gui, ms, pt, w, h) -> {});
                }

                public static void onBiomeLoad(BiomeLoadingEvent event) {
                    event.getGeneration().getFeatures(null);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("CustomMob.java").writeText(
            """
            package com.example.structmod;

            import net.minecraft.advancements.critereon.LocationPredicate;
            import net.minecraft.advancements.critereon.LocationTrigger;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.entity.RenderLayerParent;
            import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
            import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
            import net.minecraft.core.Registry;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundSource;
            import net.minecraft.world.DifficultyInstance;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.IEventBus;

            public class CustomMob extends Mob {
                @Override
                protected void populateDefaultEquipmentSlots(DifficultyInstance difficulty) {
                    super.populateDefaultEquipmentSlots(difficulty);
                }

                public void wire(IEventBus bus, RenderLayerParent<Object, Object> parent, SoundEvent snd, ResourceKey<?> key) {
                    bus.addGenericListener(Item.class, (RegistryEvent.Register<Item> e) -> {
                        e.getRegistry().register(ModUtils.register(new Item(new Item.Properties()), "custom_item"));
                    });
                    LocationTrigger.TriggerInstance.located(LocationPredicate.inFeature(null));
                    new ItemInHandLayer<>(parent);
                    AbstractTickableSoundInstance sound = new AbstractTickableSoundInstance(snd, SoundSource.HOSTILE) {
                        @Override public void tick() {}
                    };
                    Minecraft.getInstance().getItemInHandRenderer();
                    Object id = ModStructures.TOWER.get().getRegistryName();
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val outRes = resDir
        val migratedJson = outRes.resolve("data/structmod/worldgen/structure/tower.json")
        assertTrue(Files.isRegularFile(migratedJson), "Expected flattened worldgen/structure/tower.json")
        assertFalse(Files.exists(outRes.resolve("data/structmod/worldgen/configured_structure_feature/tower.json")))
        val migratedJsonText = migratedJson.readText()
        assertTrue("\"start_pool\": \"structmod:tower/start\"" in migratedJsonText, migratedJsonText)
        assertTrue("\"terrain_adaptation\"" in migratedJsonText, migratedJsonText)
        assertFalse("\"adapt_noise\"" in migratedJsonText, migratedJsonText)
        val tagAfter = outRes.resolve("data/structmod/tags/worldgen/structure/has_tower.json")
        assertTrue(Files.isRegularFile(tagAfter))
        val tagAfterText = tagAfter.readText()
        assertFalse("\"terrain_adaptation\"" in tagAfterText, tagAfterText)
        assertFalse("\"step\"" in tagAfterText, tagAfterText)

        val atFile = outRes.resolve("META-INF/accesstransformer.cfg")
        if (Files.isRegularFile(atFile)) {
            assertFalse("m_213945_" in atFile.readText(), atFile.readText())
        }

        val outPkg = pkgDir
        val utilsAfter = outPkg.resolve("ModUtils.java").readText()
        assertFalse("IForgeRegistryEntry" in utilsAfter, utilsAfter)
        assertFalse("setRegistryName" in utilsAfter, utilsAfter)

        val structuresAfter = outPkg.resolve("ModStructures.java").readText()
        assertTrue("StructureType" in structuresAfter, structuresAfter)
        assertFalse("StructureFeature" in structuresAfter, structuresAfter)
        assertFalse("StructureType<CustomItem>" in structuresAfter, structuresAfter)
        assertFalse("CustomItem.CODEC" in structuresAfter, structuresAfter)

        val towerAfter = outPkg.resolve("TowerStructure.java").readText()
        assertTrue("extends Structure" in towerAfter, towerAfter)
        assertTrue("findGenerationPoint" in towerAfter, towerAfter)
        assertFalse("JigsawFeature" in towerAfter, towerAfter)

        val fortAfter = outPkg.resolve("FortStructure.java").readText()
        assertTrue("extends Structure" in fortAfter, fortAfter)
        assertTrue("Structure.GenerationStub" in fortAfter, fortAfter)
        assertTrue("builder ->" in fortAfter, fortAfter)

        val mobAfter = outPkg.resolve("CustomMob.java").readText()
        assertTrue("protected void populateDefaultEquipmentSlots(RandomSource" in mobAfter, mobAfter)
        assertTrue("super.populateDefaultEquipmentSlots(" in mobAfter, mobAfter)
        assertTrue("bus.addListener(" in mobAfter, mobAfter)
        assertFalse("addGenericListener" in mobAfter, mobAfter)
        assertTrue("RegisterEvent" in mobAfter, mobAfter)
        assertTrue("PlayerTrigger.TriggerInstance.located(" in mobAfter, mobAfter)
        assertTrue("LocationPredicate.inStructure(" in mobAfter, mobAfter)
        assertTrue("getEntityRenderDispatcher().getItemInHandRenderer()" in mobAfter, mobAfter)
        assertTrue("SoundInstance.createUnseededRandom()" in mobAfter, mobAfter)
        assertTrue("ModStructures.TOWER.getId()" in mobAfter, mobAfter)

        val simpleAfter = outPkg.resolve("SimpleKeepStructure.java").readText()
        assertTrue("extends Structure" in simpleAfter, simpleAfter)
        assertTrue("findGenerationPoint" in simpleAfter, simpleAfter)
        assertTrue("structureTemplateManager()" in simpleAfter, simpleAfter)
        assertTrue("QuartPos.fromBlock(" in simpleAfter, simpleAfter)
        assertFalse("validBiomeOnTop" in simpleAfter, simpleAfter)
        assertFalse("GenerationStep.Decoration step()" in simpleAfter, simpleAfter)

        val pieceAfter = outPkg.resolve("SimpleKeepStructurePiece.java").readText()
        assertTrue("RandomSource rand" in pieceAfter, pieceAfter)

        val extrasAfter = outPkg.resolve("ClientAndDataExtras.java").readText()
        assertTrue("Map<ResourceLocation, ParticleType<?>>" in extrasAfter, extrasAfter)
        assertTrue("PARTICLES.forEach(_regHelper::register)" in extrasAfter, extrasAfter)
        assertFalse("egg =" in extrasAfter, extrasAfter)
        assertTrue("new ResourceLocation(\"structmod\", \"egg_one\")" in extrasAfter, extrasAfter)
        assertTrue("boolean test(ICondition.IContext context)" in extrasAfter, extrasAfter)
        assertTrue("gen.addProvider(true," in extrasAfter, extrasAfter)
        assertTrue("getString()" in extrasAfter, extrasAfter)
        assertTrue("String inner = t.getString()" in extrasAfter, extrasAfter)
        assertTrue("pieceCtx.structureTemplateManager()" in extrasAfter, extrasAfter)
        assertFalse("csf.feature" in extrasAfter, extrasAfter)
        assertTrue("Tags.Biomes.IS_MUSHROOM" in extrasAfter, extrasAfter)
        assertTrue("TagKey<Biome>" in extrasAfter, extrasAfter)
        assertTrue("BuiltinRegistries.BIOME.getTag(" in extrasAfter, extrasAfter)
        assertFalse("BiomeDictionary" in extrasAfter, extrasAfter)
        assertFalse("addListener(ClientAndDataExtras::onBiomeLoad)" in extrasAfter, extrasAfter)
        assertTrue("RegisterGuiOverlaysEvent" in extrasAfter, extrasAfter)
        assertTrue("VanillaGuiOverlay.FOOD_LEVEL.id()" in extrasAfter, extrasAfter)
        assertTrue("event.registerBelowAll(\"bottom_hud\"," in extrasAfter, extrasAfter)
        assertTrue("replaceFirst(\"^[^:]+:\", \"\")" in extrasAfter, extrasAfter)
        assertTrue("gui.rightHeight" in extrasAfter, extrasAfter)
        assertTrue("ClientboundAddEntityPacket" in extrasAfter, extrasAfter)
    }

    private fun buildExtendedSdkLock(dir: Path): Path {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.18.2"),
            dir.resolve("forge-1.18.2.jar"),
            mapOf(
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
                "net/minecraft/core/Registry.java" to "package net.minecraft.core; import net.minecraft.resources.ResourceKey; public class Registry<T> { public static final ResourceKey<Registry<Object>> STRUCTURE_FEATURE_REGISTRY = null; public static final ResourceKey<Registry<Object>> CONFIGURED_STRUCTURE_FEATURE_REGISTRY = null; }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item implements net.minecraftforge.registries.IForgeRegistryEntry<Item> { public static class Properties{} public Item(Properties p){} public Item setRegistryName(String m, String n){ return this; } }",
                "net/minecraftforge/registries/IForgeRegistryEntry.java" to "package net.minecraftforge.registries; public interface IForgeRegistryEntry<V> { V setRegistryName(String m, String n); }",
                "net/minecraftforge/registries/IForgeRegistry.java" to "package net.minecraftforge.registries; public interface IForgeRegistry<V> { void register(V value); }",
                "net/minecraftforge/registries/ForgeRegistries.java" to "package net.minecraftforge.registries; public class ForgeRegistries { public static final Object STRUCTURE_FEATURES = null; public static final Object ITEMS = null; }",
                "net/minecraftforge/registries/DeferredRegister.java" to "package net.minecraftforge.registries; public class DeferredRegister<T> { public static <B> DeferredRegister<B> create(Object r, String mod){ return null; } public <I extends T> RegistryObject<I> register(String n, java.util.function.Supplier<? extends I> s){ return null; } }",
                "net/minecraftforge/registries/RegistryObject.java" to "package net.minecraftforge.registries; public class RegistryObject<T> { public T get(){ return null; } }",
                "net/minecraftforge/event/RegistryEvent.java" to "package net.minecraftforge.event; public class RegistryEvent { public static class Register<T> { public net.minecraftforge.registries.IForgeRegistry<T> getRegistry(){ return null; } } }",
                "net/minecraftforge/eventbus/api/IEventBus.java" to "package net.minecraftforge.eventbus.api; public interface IEventBus { <T> void addGenericListener(Class<T> c, java.util.function.Consumer<?> l); }",
                "net/minecraft/world/DifficultyInstance.java" to "package net.minecraft.world; public class DifficultyInstance {}",
                "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob { protected void populateDefaultEquipmentSlots(net.minecraft.world.DifficultyInstance d){} }",
                "net/minecraft/advancements/critereon/LocationPredicate.java" to "package net.minecraft.advancements.critereon; public class LocationPredicate { public static LocationPredicate inFeature(Object f){ return null; } }",
                "net/minecraft/advancements/critereon/LocationTrigger.java" to "package net.minecraft.advancements.critereon; public class LocationTrigger { public static class TriggerInstance { public static Object located(LocationPredicate p){ return null; } } }",
                "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public static Minecraft getInstance(){ return null; } public Object getItemInHandRenderer(){ return null; } }",
                "net/minecraft/client/renderer/entity/RenderLayerParent.java" to "package net.minecraft.client.renderer.entity; public interface RenderLayerParent<T, M> {}",
                "net/minecraft/client/renderer/entity/layers/ItemInHandLayer.java" to "package net.minecraft.client.renderer.entity.layers; public class ItemInHandLayer<T, M> { public ItemInHandLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> p){} }",
                "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent {}",
                "net/minecraft/sounds/SoundSource.java" to "package net.minecraft.sounds; public enum SoundSource { HOSTILE }",
                "net/minecraft/client/resources/sounds/AbstractTickableSoundInstance.java" to "package net.minecraft.client.resources.sounds; public abstract class AbstractTickableSoundInstance { protected AbstractTickableSoundInstance(net.minecraft.sounds.SoundEvent s, net.minecraft.sounds.SoundSource src){} public abstract void tick(); }",
                "net/minecraft/world/level/levelgen/feature/configurations/JigsawConfiguration.java" to "package net.minecraft.world.level.levelgen.feature.configurations; public class JigsawConfiguration { public static final Object CODEC = null; }",
                "com/mojang/serialization/Codec.java" to "package com.mojang.serialization; public interface Codec<A> {}",
                "net/minecraft/world/level/levelgen/structure/pieces/PieceGenerator.java" to "package net.minecraft.world.level.levelgen.structure.pieces; public interface PieceGenerator<C> { public static class Context<C> { public java.util.Random random(){ return null; } } }",
                "net/minecraft/world/level/levelgen/structure/pieces/PieceGeneratorSupplier.java" to "package net.minecraft.world.level.levelgen.structure.pieces; public interface PieceGeneratorSupplier<C> { public static class Context<C> { public boolean validBiomeOnTop(Object t){ return true; } } }",
                "net/minecraft/world/level/levelgen/feature/StructureFeature.java" to "package net.minecraft.world.level.levelgen.feature; public abstract class StructureFeature<C> { public net.minecraft.resources.ResourceLocation getRegistryName(){ return null; } }",
                "net/minecraft/world/level/levelgen/feature/JigsawFeature.java" to "package net.minecraft.world.level.levelgen.feature; public class JigsawFeature extends StructureFeature<net.minecraft.world.level.levelgen.feature.configurations.JigsawConfiguration> { public JigsawFeature(Object c, int i, boolean a, boolean b, java.util.function.Predicate<?> p){} }",
                "net/minecraft/world/level/levelgen/feature/ConfiguredStructureFeature.java" to "package net.minecraft.world.level.levelgen.feature; public class ConfiguredStructureFeature<F, S> { public F feature; }",
                "net/minecraft/world/level/levelgen/GenerationStep.java" to "package net.minecraft.world.level.levelgen; public class GenerationStep { public enum Decoration { SURFACE_STRUCTURES } }",
                "net/minecraft/world/level/levelgen/structure/pieces/StructurePieceSerializationContext.java" to "package net.minecraft.world.level.levelgen.structure.pieces; public class StructurePieceSerializationContext { public Object structureManager(){ return null; } }",
                "net/minecraft/core/particles/ParticleType.java" to "package net.minecraft.core.particles; public class ParticleType<T> implements net.minecraftforge.registries.IForgeRegistryEntry<ParticleType<T>> { public ParticleType<T> setRegistryName(net.minecraft.resources.ResourceLocation r){ return this; } public ParticleType<T> setRegistryName(String m, String n){ return this; } }",
                "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> {}",
                "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome { public enum BiomeCategory { MUSHROOM, NETHER } public static BiomeCategory getBiomeCategory(net.minecraft.core.Holder<Biome> h){ return BiomeCategory.MUSHROOM; } }",
                "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public void addProvider(Object p){} }",
                "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { String getString(); }",
                "net/minecraft/network/chat/TextComponent.java" to "package net.minecraft.network.chat; public class TextComponent implements Component { public TextComponent(String s){} public String getContents(){ return null; } public String getString(){ return null; } }",
                "net/minecraft/network/protocol/game/ClientboundAddMobPacket.java" to "package net.minecraft.network.protocol.game; public class ClientboundAddMobPacket {}",
                "net/minecraftforge/common/crafting/conditions/ICondition.java" to "package net.minecraftforge.common.crafting.conditions; public interface ICondition { boolean test(); }",
                "net/minecraftforge/common/BiomeDictionary.java" to "package net.minecraftforge.common; import java.util.Set; import net.minecraft.resources.ResourceKey; import net.minecraft.world.level.biome.Biome; public class BiomeDictionary { public static final class Type { public static Type getType(String s){ return null; } } public static Set<ResourceKey<Biome>> getBiomes(Type t){ return null; } }",
                "net/minecraftforge/client/gui/ForgeIngameGui.java" to "package net.minecraftforge.client.gui; public class ForgeIngameGui { public static final Object FOOD_LEVEL_ELEMENT = null; public int right_height; }",
                "net/minecraftforge/client/gui/OverlayRegistry.java" to "package net.minecraftforge.client.gui; public class OverlayRegistry { public interface IGuiOverlay { void render(ForgeIngameGui gui, Object ms, float pt, int w, int h); } public static void registerOverlayAbove(Object o, String n, IGuiOverlay ov){} }",
                "net/minecraftforge/event/world/BiomeLoadingEvent.java" to "package net.minecraftforge.event.world; public class BiomeLoadingEvent { public Gen getGeneration(){ return null; } public static class Gen { public void getFeatures(Object d){} } }",
            ),
        )
        val dstJar = compileStubJar(
            dir.resolve("dst-1.19.2"),
            dir.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource { static RandomSource create(){ return null; } }",
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
                "net/minecraft/core/Registry.java" to "package net.minecraft.core; import net.minecraft.resources.ResourceKey; public class Registry<T> { public static final ResourceKey<Registry<Object>> STRUCTURE_REGISTRY = null; public static final ResourceKey<Registry<Object>> STRUCTURE_TYPE_REGISTRY = null; }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties{} public Item(Properties p){} }",
                "net/minecraftforge/registries/ForgeRegistries.java" to "package net.minecraftforge.registries; public class ForgeRegistries { public static final class Keys { public static final Object ITEMS = null; public static final Object PARTICLE_TYPES = null; } }",
                "net/minecraftforge/registries/RegisterEvent.java" to "package net.minecraftforge.registries; public class RegisterEvent {}",
                "net/minecraftforge/registries/DeferredRegister.java" to "package net.minecraftforge.registries; public class DeferredRegister<T> { public static <B> DeferredRegister<B> create(Object r, String mod){ return null; } public <I extends T> RegistryObject<I> register(String n, java.util.function.Supplier<? extends I> s){ return null; } }",
                "net/minecraftforge/registries/RegistryObject.java" to "package net.minecraftforge.registries; public class RegistryObject<T> { public T get(){ return null; } public net.minecraft.resources.ResourceLocation getId(){ return null; } }",
                "net/minecraftforge/eventbus/api/IEventBus.java" to "package net.minecraftforge.eventbus.api; public interface IEventBus { <T> void addListener(java.util.function.Consumer<?> l); }",
                "net/minecraft/world/DifficultyInstance.java" to "package net.minecraft.world; public class DifficultyInstance {}",
                "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob { protected void populateDefaultEquipmentSlots(net.minecraft.util.RandomSource r, net.minecraft.world.DifficultyInstance d){} }",
                "net/minecraft/advancements/critereon/LocationPredicate.java" to "package net.minecraft.advancements.critereon; public class LocationPredicate { public static LocationPredicate inStructure(net.minecraft.resources.ResourceKey<?> s){ return null; } }",
                "net/minecraft/advancements/critereon/PlayerTrigger.java" to "package net.minecraft.advancements.critereon; public class PlayerTrigger { public static class TriggerInstance { public static Object located(LocationPredicate p){ return null; } } }",
                "net/minecraft/client/renderer/ItemInHandRenderer.java" to "package net.minecraft.client.renderer; public class ItemInHandRenderer {}",
                "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to "package net.minecraft.client.renderer.entity; public class EntityRenderDispatcher { public net.minecraft.client.renderer.ItemInHandRenderer getItemInHandRenderer(){ return null; } }",
                "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public static Minecraft getInstance(){ return null; } public net.minecraft.client.renderer.entity.EntityRenderDispatcher getEntityRenderDispatcher(){ return null; } }",
                "net/minecraft/client/renderer/entity/RenderLayerParent.java" to "package net.minecraft.client.renderer.entity; public interface RenderLayerParent<T, M> {}",
                "net/minecraft/client/renderer/entity/layers/ItemInHandLayer.java" to "package net.minecraft.client.renderer.entity.layers; public class ItemInHandLayer<T, M> { public ItemInHandLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> p, net.minecraft.client.renderer.ItemInHandRenderer r){} }",
                "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent {}",
                "net/minecraft/sounds/SoundSource.java" to "package net.minecraft.sounds; public enum SoundSource { HOSTILE }",
                "net/minecraft/client/resources/sounds/SoundInstance.java" to "package net.minecraft.client.resources.sounds; public interface SoundInstance { static net.minecraft.util.RandomSource createUnseededRandom(){ return null; } }",
                "net/minecraft/client/resources/sounds/AbstractTickableSoundInstance.java" to "package net.minecraft.client.resources.sounds; public abstract class AbstractTickableSoundInstance { protected AbstractTickableSoundInstance(net.minecraft.sounds.SoundEvent s, net.minecraft.sounds.SoundSource src, net.minecraft.util.RandomSource r){} public abstract void tick(); }",
                "net/minecraft/world/level/levelgen/structure/Structure.java" to "package net.minecraft.world.level.levelgen.structure; public abstract class Structure { public static class GenerationContext {} public static class GenerationStub {} }",
                "com/mojang/serialization/Codec.java" to "package com.mojang.serialization; public interface Codec<A> {}",
                "net/minecraft/world/level/levelgen/structure/StructureType.java" to "package net.minecraft.world.level.levelgen.structure; public interface StructureType<S extends Structure> {}",
                "net/minecraft/world/level/levelgen/GenerationStep.java" to "package net.minecraft.world.level.levelgen; public class GenerationStep { public enum Decoration { SURFACE_STRUCTURES } }",
                "net/minecraft/world/level/levelgen/structure/pieces/StructurePieceSerializationContext.java" to "package net.minecraft.world.level.levelgen.structure.pieces; public class StructurePieceSerializationContext { public Object structureTemplateManager(){ return null; } }",
                "net/minecraft/core/particles/ParticleType.java" to "package net.minecraft.core.particles; public class ParticleType<T> {}",
                "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { default boolean is(Object tag){ return false; } }",
                "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome {}",
                "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> { public static <T> TagKey<T> create(Object r, Object id){ return null; } }",
                "net/minecraft/data/BuiltinRegistries.java" to "package net.minecraft.data; public class BuiltinRegistries { public static final Reg BIOME = null; public static class Reg { public java.util.Optional<?> getTag(Object t){ return null; } } }",
                "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public void addProvider(boolean run, Object p){} }",
                "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static Component literal(String s){ return null; } String getString(); }",
                "net/minecraft/network/protocol/game/ClientboundAddEntityPacket.java" to "package net.minecraft.network.protocol.game; public class ClientboundAddEntityPacket {}",
                "net/minecraftforge/common/crafting/conditions/ICondition.java" to "package net.minecraftforge.common.crafting.conditions; public interface ICondition { interface IContext {} boolean test(IContext c); }",
                "net/minecraftforge/common/Tags.java" to "package net.minecraftforge.common; public class Tags { public static class Biomes { public static final Object IS_MUSHROOM = null; } }",
                "net/minecraftforge/client/gui/overlay/ForgeGui.java" to "package net.minecraftforge.client.gui.overlay; public class ForgeGui { public int rightHeight; }",
                "net/minecraftforge/client/gui/overlay/VanillaGuiOverlay.java" to "package net.minecraftforge.client.gui.overlay; public enum VanillaGuiOverlay { FOOD_LEVEL; public Object id(){ return null; } }",
                "net/minecraftforge/client/event/RegisterGuiOverlaysEvent.java" to "package net.minecraftforge.client.event; public class RegisterGuiOverlaysEvent { public interface IGuiOverlay { void render(net.minecraftforge.client.gui.overlay.ForgeGui gui, Object ms, float pt, int w, int h); } public void registerAbove(Object o, String n, IGuiOverlay ov){} }",
            ),
        )
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.18.2-to-forge-1.19.2",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        return lock
    }

    @Test fun `dist isolation and unique nested subscriber names keep server classloading clean`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("distmod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="distmod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"distmod","pack_format":9}}""")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/distmod"))

        // 1. Two classes in same package lowering BiomeLoadingEvent -> unique simple registrar names
        pkgDir.resolve("FirstBiomePass.java").writeText(
            """
            package com.example.distmod;
            import net.minecraftforge.event.world.BiomeLoadingEvent;
            public class FirstBiomePass {
                public static void onBiomeLoad(BiomeLoadingEvent event) {
                    event.getGeneration();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SecondBiomePass.java").writeText(
            """
            package com.example.distmod;
            import net.minecraftforge.event.world.BiomeLoadingEvent;
            public class SecondBiomePass {
                public static void onBiomeLoad(BiomeLoadingEvent event) {
                    event.getGeneration();
                }
            }
            """.trimIndent()
        )
        // 2. Mixed @Mod.EventBusSubscriber with common static fields + client-only ParticleFactoryRegisterEvent
        pkgDir.resolve("ParticleInit.java").writeText(
            """
            package com.example.distmod;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.particle.ParticleEngine;
            import net.minecraftforge.client.event.ParticleFactoryRegisterEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "distmod", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class ParticleInit {
                public static final Object TOKEN = reg("spark");
                private static Object reg(String name) { return name; }
                @SubscribeEvent
                public static void registerFactories(ParticleFactoryRegisterEvent e) {
                    ParticleEngine engine = Minecraft.getInstance().particleEngine;
                }
            }
            """.trimIndent()
        )
        // 3. Pure client subscriber without Dist.CLIENT
        pkgDir.resolve("ClientEventsOnly.java").writeText(
            """
            package com.example.distmod;
            import net.minecraftforge.client.event.ParticleFactoryRegisterEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "distmod", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class ClientEventsOnly {
                @SubscribeEvent
                public static void registerFactories(ParticleFactoryRegisterEvent e) {}
            }
            """.trimIndent()
        )
        // 4. Common entity calling client-only SoundInstance inside isClientSide branch
        pkgDir.resolve("SpikeEntity.java").writeText(
            """
            package com.example.distmod;
            import net.minecraft.client.Minecraft;
            import net.minecraft.world.entity.Entity;
            import com.example.distmod.client.SpikeSound;
            public class SpikeEntity extends Entity {
                private int delay = 1;
                public void tickSound(boolean client) {
                    if (client && delay > 0) {
                        Minecraft.getInstance().getSoundManager().play(new SpikeSound(this));
                    } else {
                        delay--;
                    }
                }
            }
            """.trimIndent()
        )
        Files.createDirectories(pkgDir.resolve("client"))
        pkgDir.resolve("client/SpikeSound.java").writeText(
            """
            package com.example.distmod.client;
            public class SpikeSound {
                public SpikeSound(Object owner) {}
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val firstText = pkgDir.resolve("FirstBiomePass.java").readText()
        val secondText = pkgDir.resolve("SecondBiomePass.java").readText()
        assertTrue("ModporterBiomeModifierRegistrar_FirstBiomePass_1" in firstText, firstText)
        assertTrue("ModporterBiomeModifierRegistrar_SecondBiomePass_1" in secondText, secondText)

        val particleText = pkgDir.resolve("ParticleInit.java").readText()
        assertTrue("public static class ModporterClientEvents_ParticleInit" in particleText, particleText)
        assertTrue("value = Dist.CLIENT" in particleText, particleText)
        assertTrue("public static final Object TOKEN = reg(\"spark\")" in particleText, particleText)

        val clientOnlyText = pkgDir.resolve("ClientEventsOnly.java").readText()
        assertTrue("value = Dist.CLIENT" in clientOnlyText, clientOnlyText)
        assertFalse("ModporterClientEvents_ClientEventsOnly" in clientOnlyText, clientOnlyText)

        val spikeText = pkgDir.resolve("SpikeEntity.java").readText()
        assertTrue("DistExecutor.unsafeRunWhenOn(Dist.CLIENT" in spikeText, spikeText)
        assertTrue("ModporterClientHooks_SpikeEntity.hook_1(this)" in spikeText, spikeText)
        assertTrue("private static final class ModporterClientHooks_SpikeEntity" in spikeText, spikeText)
        assertTrue("delay--;" in spikeText, spikeText)
    }

    @Test fun `leaves shadowed user classes and unrelated sendMessage receivers untouched`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("shadowmod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="shadowmod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"shadowmod","pack_format":9}}""")
        val shadowPkg = Files.createDirectories(modDir.resolve("src/main/java/com/example/shadow"))
        shadowPkg.resolve("TextComponent.java").writeText(
            """
            package com.example.shadow;
            public class TextComponent {
                public static final TextComponent EMPTY = new TextComponent("");
                public TextComponent(String value) {}
            }
            """.trimIndent()
        )
        shadowPkg.resolve("BaseComponent.java").writeText(
            """
            package com.example.shadow;
            public class BaseComponent {}
            """.trimIndent()
        )
        shadowPkg.resolve("EntityJoinWorldEvent.java").writeText(
            """
            package com.example.shadow;
            public class EntityJoinWorldEvent {}
            """.trimIndent()
        )
        shadowPkg.resolve("Mailer.java").writeText(
            """
            package com.example.shadow;
            import java.util.UUID;
            public class Mailer {
                public void sendMessage(String body, UUID recipient) {}
            }
            """.trimIndent()
        )
        val appPkg = Files.createDirectories(modDir.resolve("src/main/java/com/example/app"))
        appPkg.resolve("ShadowConsumer.java").writeText(
            """
            package com.example.app;
            import com.example.shadow.BaseComponent;
            import com.example.shadow.EntityJoinWorldEvent;
            import com.example.shadow.Mailer;
            import com.example.shadow.TextComponent;
            import java.util.UUID;
            public class ShadowConsumer {
                public void handle(BaseComponent base, EntityJoinWorldEvent ev, Mailer mailer) {
                    TextComponent a = TextComponent.EMPTY;
                    TextComponent b = new TextComponent("hello");
                    mailer.sendMessage("ping", UUID.randomUUID());
                }
            }
            """.trimIndent()
        )
        appPkg.resolve("RealConsumer.java").writeText(
            """
            package com.example.app;
            import net.minecraft.network.chat.TextComponent;
            import net.minecraft.world.entity.Entity;
            import net.minecraftforge.event.entity.EntityJoinWorldEvent;
            import java.util.UUID;
            public class RealConsumer {
                public void handle(EntityJoinWorldEvent ev, Entity entity) {
                    entity.sendMessage(new TextComponent("hi"), UUID.randomUUID());
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val shadowAfter = appPkg.resolve("ShadowConsumer.java").readText()
        assertTrue("com.example.shadow.BaseComponent" in shadowAfter, shadowAfter)
        assertTrue("com.example.shadow.EntityJoinWorldEvent" in shadowAfter, shadowAfter)
        assertTrue("com.example.shadow.TextComponent" in shadowAfter, shadowAfter)
        assertTrue("TextComponent.EMPTY" in shadowAfter, shadowAfter)
        assertTrue("new TextComponent(\"hello\")" in shadowAfter, shadowAfter)
        assertTrue("mailer.sendMessage(\"ping\", UUID.randomUUID())" in shadowAfter, shadowAfter)
        assertFalse("MutableComponent" in shadowAfter, shadowAfter)
        assertFalse("EntityJoinLevelEvent" in shadowAfter, shadowAfter)
        assertFalse("sendSystemMessage" in shadowAfter, shadowAfter)

        val realAfter = appPkg.resolve("RealConsumer.java").readText()
        assertTrue("EntityJoinLevelEvent" in realAfter, realAfter)
        assertTrue("Component.literal(\"hi\")" in realAfter, realAfter)
        assertTrue("sendSystemMessage" in realAfter, realAfter)
    }

    @Test fun `moves unused RegistryEvent render layer setup to FMLClientSetupEvent with enqueueWork`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("rendermod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="rendermod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"rendermod","pack_format":9}}""")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/rendermod/client"))
        pkgDir.resolve("RenderSetup.java").writeText(
            """
            package com.example.rendermod.client;
            import net.minecraft.client.renderer.ItemBlockRenderTypes;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.world.level.block.Block;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            public class RenderSetup {
                @SubscribeEvent
                public static void onRenderLayers(final RegistryEvent.Register<Block> event) {
                    ItemBlockRenderTypes.setRenderLayer(null, RenderType.cutout());
                }
                @SubscribeEvent
                public static void onUsedEvent(final RegistryEvent.Register<Block> event) {
                    Object r = event.getRegistry();
                    ItemBlockRenderTypes.setRenderLayer(null, RenderType.cutout());
                }
                @SubscribeEvent
                public static void onNoRenderLayer(final RegistryEvent.Register<Block> event) {
                    System.out.println("unrelated");
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val after = pkgDir.resolve("RenderSetup.java").readText()
        assertTrue("onRenderLayers(final FMLClientSetupEvent event)" in after, after)
        assertTrue("event.enqueueWork(" in after, after)
        assertTrue("onUsedEvent(final RegisterEvent event)" in after, after)
        assertTrue("onNoRenderLayer(final RegisterEvent event)" in after, after)
    }

    @Test fun `removes IForgeRegistryEntry from interface extends and strips Override`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("ifacemod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply from: 'helper.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        modDir.resolve("helper.gradle").writeText(
            """
            plugins {
                id 'com.github.johnrengelman.shadow' version '7.1.0'
            }
            buildscript {
                dependencies { classpath 'org.eclipse.jgit:org.eclipse.jgit:6.1.+' }
            }
            apply from: 'https://example.invalid/remote.gradle'
            apply plugin: org.parchmentmc.librarian.forgegradle.LibrarianForgeGradlePlugin
            minecraft {
                mappings channel: mappingChannel, version: mappingVersion
            }
            dependencies {
                annotationProcessor 'org.spongepowered:mixin:0.8.5-SNAPSHOT:processor'
            }
            jar.setClassifier("nodep")
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="ifacemod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"ifacemod","pack_format":9}}""")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/ifacemod"))
        pkgDir.resolve("MySlot.java").writeText(
            """
            package com.example.ifacemod;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.registries.IForgeRegistryEntry;
            public interface MySlot extends IForgeRegistryEntry<MySlot> {
                @Override
                default MySlot setRegistryName(ResourceLocation name) { return this; }
                @Override
                default Class<MySlot> getRegistryType() { return MySlot.class; }
                @Override
                String toString();
            }
            """.trimIndent()
        )
        pkgDir.resolve("KeyHelpers.java").writeText(
            """
            package com.example.ifacemod;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.ItemLike;
            import net.minecraftforge.registries.IForgeRegistryEntry;
            import java.util.function.Supplier;
            public class KeyHelpers {
                public <T extends ItemLike & IForgeRegistryEntry<?>> ResourceLocation idOf(Supplier<? extends T> s) {
                    return safeId(s.get());
                }
                public ResourceLocation safeId(IForgeRegistryEntry<?> entry) {
                    return entry.getRegistryName();
                }
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val slotAfter = pkgDir.resolve("MySlot.java").readText()
        assertFalse("IForgeRegistryEntry" in slotAfter, slotAfter)
        assertTrue(Regex("""@Override\s+String toString\(\);""").containsMatchIn(slotAfter), slotAfter)
        assertFalse(Regex("""@Override\s+default MySlot setRegistryName""").containsMatchIn(slotAfter), slotAfter)
        assertFalse(Regex("""@Override\s+default Class<MySlot> getRegistryType""").containsMatchIn(slotAfter), slotAfter)

        val helpersAfter = pkgDir.resolve("KeyHelpers.java").readText()
        assertFalse("IForgeRegistryEntry" in helpersAfter, helpersAfter)
        assertTrue("public ResourceLocation safeId(ItemLike entry)" in helpersAfter, helpersAfter)
        assertTrue("ForgeRegistries.BLOCKS.getKey" in helpersAfter, helpersAfter)

        val helperGradleAfter = modDir.resolve("helper.gradle").readText()
        assertTrue("com.github.johnrengelman.shadow' version '8.1.1'" in helperGradleAfter, helperGradleAfter)
        assertTrue("org.eclipse.jgit:org.eclipse.jgit:6.1.0.202203080745-r" in helperGradleAfter, helperGradleAfter)
        assertFalse("https://example.invalid/remote.gradle" in helperGradleAfter, helperGradleAfter)
        assertFalse("LibrarianForgeGradlePlugin" in helperGradleAfter, helperGradleAfter)
        assertTrue("mappings channel: 'official', version: '1.19.2'" in helperGradleAfter, helperGradleAfter)
        assertTrue("org.spongepowered:mixin:0.8.5:processor" in helperGradleAfter, helperGradleAfter)
        assertTrue("jar.archiveClassifier.set(\"nodep\")" in helperGradleAfter, helperGradleAfter)
    }

    @Test fun `handles publishing script stripping, custom sourceSet dep, implicit getRegistryName, DeferredRegister create and makeRegistry`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("w2rulesmod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply from: 'gradle/curseforge.gradle'
            apply from: 'gradle/jei.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        Files.createDirectories(modDir.resolve("gradle"))
        modDir.resolve("gradle/curseforge.gradle").writeText(
            """
            buildscript {
                dependencies {
                    classpath group: 'gradle.plugin.com.matthewprenger', name: 'CurseGradle', version: '1.4.0'
                }
            }
            apply plugin: com.matthewprenger.cursegradle.CurseGradlePlugin
            curseforge {
                apiKey = 'none'
            }
            """.trimIndent()
        )
        modDir.resolve("gradle/jei.gradle").writeText(
            """
            dependencies {
                compatCompileOnly fg.deobf("mezz.jei:jei-${'$'}{_mc_version}:${'$'}{_jei_api_version}:api")
            }
            """.trimIndent()
        )
        val pass = Forge1182ToForge1192GradleBuildPass(Forge1182SdkContext())
        val stagedJei = Forge1182ToForge1192GradleBuildPass.StagedLib(
            fileName = "jei-1.19.2-forge-11.81.0.1103.jar",
            moduleKey = "jei-1.19.2-forge",
            blankCoord = "blank:jei-1.19.2-forge:11.81.0.1103",
            matchTokens = linkedSetOf("jei1192forge", "jei"),
            artifactPath = null,
            sourceModule = "mezz.jei:jei-1.19.2",
            sourceGroup = "mezz.jei",
        )
        val (inserted, jeiAfter) = pass.let {
            val res = it.rewriteAppliedLocalScript(
                modDir.resolve("gradle/jei.gradle").readText(),
                stagedLibs = listOf(stagedJei),
            )
            setOf(stagedJei.blankCoord) to res
        }
        assertTrue("compatCompileOnly fg.deobf('blank:jei-1.19.2-forge:11.81.0.1103')" in jeiAfter, jeiAfter)
        val rootAfter = pass.rewriteBuildGradle(
            source = modDir.resolve("build.gradle").readText(),
            hasMixinConfig = false,
            atPaths = emptyList(),
            stagedLibs = listOf(stagedJei),
            alreadyInsertedCoords = inserted,
        )
        assertTrue("flatDir { dir 'libs' }" in rootAfter, rootAfter)
        assertFalse("implementation fg.deobf('blank:jei-1.19.2-forge:11.81.0.1103')" in rootAfter, rootAfter)

        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="w2rulesmod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"w2rulesmod","pack_format":9}}""")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/w2rulesmod"))
        pkgDir.resolve("CustomBlock.java").writeText(
            """
            package com.example.w2rulesmod;
            import net.minecraft.world.level.block.Block;
            public class CustomBlock extends Block {
                public CustomBlock(Properties p) { super(p); }
                public Object id() { return getRegistryName(); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("Unrelated.java").writeText(
            """
            package com.example.w2rulesmod;
            public class Unrelated {
                public Object getRegistryName() { return null; }
                public Object id() { return getRegistryName(); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("Regs.java").writeText(
            """
            package com.example.w2rulesmod;
            import net.minecraft.world.level.block.Block;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.RegistryBuilder;
            public class Regs {
                public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(Block.class, "w2rulesmod");
                static {
                    BLOCKS.makeRegistry(Block.class, () -> new RegistryBuilder<>());
                }
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val buildAfter = modDir.resolve("build.gradle").readText()
        assertFalse("gradle/curseforge.gradle" in buildAfter, buildAfter)
        assertTrue("gradle/jei.gradle" in buildAfter, buildAfter)

        val customBlockAfter = pkgDir.resolve("CustomBlock.java").readText()
        assertTrue("ForgeRegistries.BLOCKS.getKey(this)" in customBlockAfter, customBlockAfter)

        val unrelatedAfter = pkgDir.resolve("Unrelated.java").readText()
        assertFalse("ForgeRegistries" in unrelatedAfter, unrelatedAfter)
        assertTrue("return getRegistryName();" in unrelatedAfter, unrelatedAfter)

        val regsAfter = pkgDir.resolve("Regs.java").readText()
        assertTrue("DeferredRegister.create(ForgeRegistries.BLOCKS, \"w2rulesmod\")" in regsAfter, regsAfter)
        assertTrue("BLOCKS.makeRegistry(() -> new RegistryBuilder<>())" in regsAfter, regsAfter)
    }

    @Test fun `supports applied-script Forge coordinate contract, loaderVersion 37, and sibling overload registry helper`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("appliedmod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply from: 'generic.gradle'
            """.trimIndent()
        )
        modDir.resolve("generic.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            minecraft { mappings channel: 'official', version: _mc_version }
            dependencies { minecraft "net.minecraftforge:forge:${'$'}{_mc_version}-${'$'}{_forge_version}" }
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[37,)"
            [[mods]]
            modId="appliedmod"
            version="1.0.0"
            [[dependencies.appliedmod]]
            modId="forge"
            mandatory=true
            versionRange="[37,)"
            [[dependencies.appliedmod]]
            modId="minecraft"
            mandatory=true
            versionRange="[1.18.1,1.19)"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"appliedmod","pack_format":8}}""")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/appliedmod"))
        pkgDir.resolve("OverloadHelpers.java").writeText(
            """
            package com.example.appliedmod;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.ItemLike;
            import net.minecraftforge.registries.IForgeRegistryEntry;
            import java.util.function.Supplier;
            public class OverloadHelpers {
                public ResourceLocation getId(Object tag) { return new ResourceLocation("minecraft", "stone"); }
                public <T extends ItemLike & IForgeRegistryEntry<?>> ResourceLocation idOf(Supplier<? extends T> s, Object tag) {
                    safeName(getId(tag));
                    return safeId(s.get());
                }
                public ResourceLocation safeId(ResourceLocation id) { return id; }
                public ResourceLocation safeId(IForgeRegistryEntry<?> entry) { return safeId(entry.getRegistryName()); }
                public String safeName(ResourceLocation id) { return id.toString(); }
                public String safeName(IForgeRegistryEntry<?> entry) { return safeName(entry.getRegistryName()); }
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val tomlAfter = resDir.resolve("META-INF/mods.toml").readText()
        assertTrue("loaderVersion=\"[43,)\"" in tomlAfter, tomlAfter)
        assertTrue("versionRange=\"[43,)\"" in tomlAfter, tomlAfter)
        assertTrue("versionRange=\"[1.19.2,1.20)\"" in tomlAfter, tomlAfter)

        val helpersAfter = pkgDir.resolve("OverloadHelpers.java").readText()
        assertFalse("IForgeRegistryEntry" in helpersAfter, helpersAfter)
        assertTrue("public ResourceLocation safeId(ItemLike entry)" in helpersAfter, helpersAfter)
        assertTrue("public String safeName(ItemLike entry)" in helpersAfter, helpersAfter)
        assertTrue("public ResourceLocation safeId(ResourceLocation id)" in helpersAfter, helpersAfter)
        assertTrue("public String safeName(ResourceLocation id)" in helpersAfter, helpersAfter)
    }

    @Test fun `remaps nested DrawSelectionEvent, IIngameOverlay, and strips git_changelog script`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("nestedmod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply from: 'gradle/git_changelog.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        Files.createDirectories(modDir.resolve("gradle"))
        modDir.resolve("gradle/git_changelog.gradle").writeText(
            """
            def gitCommit = getExecOutput(['git', 'log', '-n', '1', '--pretty=tformat:%h'])
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="nestedmod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"nestedmod","pack_format":9}}""")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/nestedmod/client"))
        pkgDir.resolve("ClientHandlers.java").writeText(
            """
            package com.example.nestedmod.client;
            import net.minecraftforge.client.event.DrawSelectionEvent;
            import net.minecraftforge.client.gui.IIngameOverlay;
            public class ClientHandlers implements IIngameOverlay {
                public static void onHighlight(DrawSelectionEvent.HighlightBlock event) {}
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        assertFalse("git_changelog.gradle" in modDir.resolve("build.gradle").readText())
        val after = pkgDir.resolve("ClientHandlers.java").readText()
        assertTrue("import net.minecraftforge.client.event.RenderHighlightEvent;" in after, after)
        assertFalse("import net.minecraftforge.client.event.RenderHighlightEvent.Block;" in after, after)
        assertTrue("RenderHighlightEvent.Block event" in after, after)
        assertFalse("HighlightBlock" in after, after)
        assertTrue("import net.minecraftforge.client.gui.overlay.IGuiOverlay;" in after, after)
        assertTrue("implements IGuiOverlay" in after, after)
    }

    @Test fun `migrates custom registries, TextComponent method ref, ModelData builder, quickMoveStack, client lambda safety, and curse javadoc comments`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("w2deepmod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.2.0'
                implementation fg.deobf("curse.maven:jei-238222:${'$'}{jei_version}")
            }
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="w2deepmod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"w2deepmod","pack_format":9}}""")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/w2deepmod"))
        pkgDir.resolve("CustomEntry.java").writeText(
            """
            package com.example.w2deepmod;
            import net.minecraftforge.registries.ForgeRegistryEntry;
            public class CustomEntry extends ForgeRegistryEntry<CustomEntry> {}
            """.trimIndent()
        )
        pkgDir.resolve("CustomRegs.java").writeText(
            """
            package com.example.w2deepmod;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.RegistryManager;
            public class CustomRegs {
                public static final ResourceLocation REGISTRY_NAME = new ResourceLocation("w2deepmod", "custom");
                public static final DeferredRegister<CustomEntry> REGISTRY = DeferredRegister.create(REGISTRY_NAME, "w2deepmod");
                public static Object lookup() {
                    return RegistryManager.ACTIVE.getRegistry(CustomEntry.class);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SlotIface.java").writeText(
            """
            package com.example.w2deepmod;
            import net.minecraftforge.registries.IForgeRegistryEntry;
            public interface SlotIface extends IForgeRegistryEntry<SlotIface> {}
            """.trimIndent()
        )
        pkgDir.resolve("SlotImpl.java").writeText(
            """
            package com.example.w2deepmod;
            import net.minecraft.resources.ResourceLocation;
            public enum SlotImpl implements SlotIface {
                ONE;
                @Override
                public ResourceLocation getRegistryName() { return new ResourceLocation("w2deepmod", "one"); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("TextRefs.java").writeText(
            """
            package com.example.w2deepmod;
            import net.minecraft.network.chat.TextComponent;
            import java.util.List;
            import java.util.stream.Stream;
            /** Sourced from https://github.com/mezz/JustEnoughItems/blob/main/jei/CycleTimer.java */
            public class TextRefs {
                public List<Object> map(Stream<String> s) {
                    return s.map(TextComponent::new).collect(java.util.stream.Collectors.toList());
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("ShadowTextRef.java").writeText(
            """
            package com.example.w2deepmod;
            import java.util.stream.Stream;
            public class ShadowTextRef {
                public static class TextComponent { public TextComponent(String s) {} }
                public void map(Stream<String> s) { s.map(TextComponent::new); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("ModelBuilderUse.java").writeText(
            """
            package com.example.w2deepmod;
            import net.minecraftforge.client.model.data.ModelDataMap;
            public class ModelBuilderUse {
                public Object make() { return new ModelDataMap.Builder(); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("ConcreteMenu.java").writeText(
            """
            package com.example.w2deepmod;
            import net.minecraft.world.inventory.AbstractContainerMenu;
            public class ConcreteMenu extends AbstractContainerMenu {}
            """.trimIndent()
        )
        pkgDir.resolve("AbstractMenu.java").writeText(
            """
            package com.example.w2deepmod;
            import net.minecraft.world.inventory.AbstractContainerMenu;
            public abstract class AbstractMenu extends AbstractContainerMenu {}
            """.trimIndent()
        )
        pkgDir.resolve("ClientLambda.java").writeText(
            """
            package com.example.w2deepmod;
            import net.minecraft.client.gui.screens.Screen;
            import java.util.function.Supplier;
            public class ClientLambda {
                private final Supplier<String> ref = () -> "x";
                public Supplier<Object> widget() {
                    return () -> new Screen();
                }
                public void sideEffect() {
                    consume(Screen.class, ref::get);
                }
                private void consume(Class<?> c, Supplier<String> s) {}
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val buildAfter = modDir.resolve("build.gradle").readText()
        assertTrue("// unreferenced dev dependency omitted: implementation fg.deobf(\"curse.maven:jei-238222:" in buildAfter, buildAfter)

        val customEntryAfter = pkgDir.resolve("CustomEntry.java").readText()
        assertTrue("getRegistryName()" in customEntryAfter, customEntryAfter)
        assertTrue("RegistryManager.ACTIVE" in customEntryAfter, customEntryAfter)

        val customRegsAfter = pkgDir.resolve("CustomRegs.java").readText()
        assertTrue("RegistryManager.ACTIVE.<CustomEntry>getRegistry(CustomRegs.REGISTRY_NAME)" in customRegsAfter, customRegsAfter)

        val slotIfaceAfter = pkgDir.resolve("SlotIface.java").readText()
        assertTrue("ResourceLocation getRegistryName();" in slotIfaceAfter, slotIfaceAfter)

        val textRefsAfter = pkgDir.resolve("TextRefs.java").readText()
        assertTrue("Component::literal" in textRefsAfter, textRefsAfter)
        assertFalse("MutableComponent::new" in textRefsAfter, textRefsAfter)

        val shadowAfter = pkgDir.resolve("ShadowTextRef.java").readText()
        assertTrue("TextComponent::new" in shadowAfter, shadowAfter)
        assertFalse("Component::literal" in shadowAfter, shadowAfter)

        val modelAfter = pkgDir.resolve("ModelBuilderUse.java").readText()
        assertTrue("ModelData.builder()" in modelAfter, modelAfter)

        val menuAfter = pkgDir.resolve("ConcreteMenu.java").readText()
        assertTrue("quickMoveStack(" in menuAfter, menuAfter)
        assertTrue("ItemStack.EMPTY" in menuAfter, menuAfter)

        val absMenuAfter = pkgDir.resolve("AbstractMenu.java").readText()
        assertFalse("quickMoveStack(" in absMenuAfter, absMenuAfter)

        val clientLambdaAfter = pkgDir.resolve("ClientLambda.java").readText()
        assertFalse("DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ModporterClientHooks_ClientLambda.hook_1" in clientLambdaAfter && "return () -> DistExecutor" in clientLambdaAfter, clientLambdaAfter)
        assertTrue("_self.ref::get" in clientLambdaAfter, clientLambdaAfter)
    }

    @Test fun `migrates OreBlock, unused Tag import, Registrate AbstractBuilder super, generic entry helper, and MissingMappingsEvent`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("noobrulesmod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="noobrulesmod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"noobrulesmod","pack_format":9}}""")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/noobrulesmod"))
        pkgDir.resolve("BaseBlocks.java").writeText(
            """
            package com.example.noobrulesmod;
            import net.minecraft.tags.Tag;
            import net.minecraft.world.level.block.Block;
            public class BaseBlocks {
                public static class OreBlock extends net.minecraft.world.level.block.OreBlock {
                    public OreBlock(Block.Properties p) { super(p); }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("UsedTag.java").writeText(
            """
            package com.example.noobrulesmod;
            import net.minecraft.tags.Tag;
            public class UsedTag { public Tag<?> field; }
            """.trimIndent()
        )
        pkgDir.resolve("MenuBuilder.java").writeText(
            """
            package com.example.noobrulesmod;
            import com.tterrag.registrate.builders.AbstractBuilder;
            import net.minecraft.world.inventory.MenuType;
            public class MenuBuilder extends AbstractBuilder<MenuType<?>, MenuType<?>, Object, MenuBuilder> {
                public MenuBuilder(Object o, Object p, String n, Object c) {
                    super(o, p, n, c, MenuType.class);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("GenRemapper.java").writeText(
            """
            package com.example.noobrulesmod;
            import com.google.common.collect.ImmutableList;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.registries.IForgeRegistryEntry;
            import net.minecraftforge.registries.RegistryManager;
            public class GenRemapper {
                public static <T extends IForgeRegistryEntry<T>> ResourceLocation keyOf(T entry) {
                    return entry.getRegistryName();
                }
                public static <T extends IForgeRegistryEntry<T>> Object regOf(T entry) {
                    return RegistryManager.ACTIVE.getRegistry(entry.getRegistryType());
                }
                public <T> void onMissing(RegistryEvent.MissingMappings<T> event) {
                    ImmutableList<? extends RegistryEvent.MissingMappings.Mapping<T>> mappings = event.getAllMappings();
                    for (RegistryEvent.MissingMappings.Mapping<T> map : mappings) {
                        Object k = map.key;
                    }
                }
                public static class Remap<T extends IForgeRegistryEntry<T>> {
                    private final T entry;
                    private final ResourceLocation key;
                    public Remap(T entry) {
                        this.entry = entry;
                        this.key = entry.getRegistryName();
                    }
                    public Object getRegistry() {
                        return RegistryManager.ACTIVE.getRegistry(entry.getRegistryType());
                    }
                }
                public static <T> Object unrelated(T other) { return other.toString(); }
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val blocksAfter = pkgDir.resolve("BaseBlocks.java").readText()
        assertTrue("DropExperienceBlock" in blocksAfter, blocksAfter)
        assertFalse("import net.minecraft.tags.Tag;" in blocksAfter, blocksAfter)

        val usedTagAfter = pkgDir.resolve("UsedTag.java").readText()
        assertTrue("import net.minecraft.tags.Tag;" in usedTagAfter, usedTagAfter)

        val menuAfter = pkgDir.resolve("MenuBuilder.java").readText()
        assertTrue("super(o, p, n, c, ForgeRegistries.Keys.MENU_TYPES);" in menuAfter, menuAfter)

        val remapAfter = pkgDir.resolve("GenRemapper.java").readText()
        assertFalse("IForgeRegistryEntry" in remapAfter, remapAfter)
        assertTrue("_modporterGetRegistryKey(entry)" in remapAfter, remapAfter)
        assertTrue("_modporterFindRegistry(entry)" in remapAfter, remapAfter)
        assertTrue("this.key = _modporterGetRegistryKey(entry);" in remapAfter, remapAfter)
        assertTrue("List<? extends MissingMappingsEvent.Mapping<T>> mappings = event.getAllMappings((net.minecraft.resources.ResourceKey) event.getKey());" in remapAfter, remapAfter)
        assertTrue("map.getKey()" in remapAfter, remapAfter)
        assertTrue("return other.toString();" in remapAfter, remapAfter)
    }

    @Test fun `strict candidate matching avoids short artifact false positives on curse maven`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk-strict-match"))
        val catRoot = Files.createDirectories(temp.resolve("cat-strict-match"))
        val mavenJar = catRoot.resolve("maven/com/technicalitiesmc/lib/0-dev+1.19.2/lib-0-dev+1.19.2.jar")
        Files.createDirectories(mavenJar.parent)
        compileStubJar(
            temp.resolve("fake-lib-src"),
            mavenJar,
            mapOf("com/technicalitiesmc/lib/FakeLib.java" to "package com.technicalitiesmc.lib; public class FakeLib {}"),
        )
        val dtJar = catRoot.resolve("maven/com/ferreusveritas/dynamictrees/DynamicTrees-1.19.2/1.2.2/DynamicTrees-1.19.2-1.2.2.jar")
        Files.createDirectories(dtJar.parent)
        compileStubJar(
            temp.resolve("fake-dt-src"),
            dtJar,
            mapOf("com/ferreusveritas/dynamictrees/api/FakeTree.java" to "package com.ferreusveritas.dynamictrees.api; public class FakeTree {}"),
        )
        val receiptsDir = Files.createDirectories(catRoot.resolve("receipts"))
        val libReceipt = receiptsDir.resolve("lib.json")
        libReceipt.writeText("""{"schema":"test"}""")
        val dtReceipt = receiptsDir.resolve("dt.json")
        dtReceipt.writeText("""{"schema":"test"}""")
        val libSha = sha256(mavenJar)
        val dtSha = sha256(dtJar)
        val catalogFile = catRoot.resolve("port-catalog.json")
        catalogFile.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "com.technicalitiesmc:lib",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "com.technicalitiesmc:lib:0-dev+1.19.2",
                  "repository": "maven",
                  "sha256": "$libSha",
                  "upstreamUrl": "https://example.com/lib.jar",
                  "sourceRevision": "$libSha",
                  "license": "MIT",
                  "packagePrefixes": ["com.technicalitiesmc.lib."],
                  "validationReceipt": "receipts/lib.json",
                  "validationReceiptSha256": "${sha256(libReceipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                },
                {
                  "sourceModule": "com.ferreusveritas.dynamictrees:DynamicTrees-1.18.2",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "com.ferreusveritas.dynamictrees:DynamicTrees-1.19.2:1.2.2",
                  "repository": "maven",
                  "sha256": "$dtSha",
                  "upstreamUrl": "https://example.com/dt.jar",
                  "sourceRevision": "$dtSha",
                  "license": "MIT",
                  "packagePrefixes": ["com.ferreusveritas.dynamictrees."],
                  "validationReceipt": "receipts/dt.json",
                  "validationReceiptSha256": "${sha256(dtReceipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                }
              ]
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))

        // Negative: curse.maven:atlas-lib-463826 and libx-412525 MUST NOT match com.technicalitiesmc:lib
        val negMod = Files.createDirectories(temp.resolve("neg-atlas-lib"))
        Files.createDirectories(negMod.resolve("src/main/resources/META-INF"))
        negMod.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[40,)\"\n[[mods]]\nmodId=\"negmod\"\nversion=\"1.0.0\"\n")
        negMod.resolve("src/main/resources/pack.mcmeta").writeText("{\"pack\":{\"description\":\"neg\",\"pack_format\":9}}")
        negMod.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
                id 'org.spongepowered.mixin' version '0.+'
            }
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.2.0'
                runtimeOnly fg.deobf("curse.maven:atlas-lib-463826:${'$'}atlaslib_version")
                runtimeOnly fg.deobf("curse.maven:libx-412525:${'$'}libx_version")
            }
            """.trimIndent()
        )
        val negPkg = Files.createDirectories(negMod.resolve("src/main/java/com/example/neg"))
        negPkg.resolve("NegMain.java").writeText("package com.example.neg; public class NegMain {}")
        val negCtx = MigrationEngine.context(plan, allowExperimental = true)
        val negRes = MigrationEngine.run(
            negMod,
            negCtx,
            PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, negCtx), portCandidates = PortCandidateCatalog.load(catalogFile)),
            dryRun = false,
        )
        assertEquals(0, negRes.totalErrors, negRes.passResults.flatMap { it.errors }.joinToString())
        val negGradle = negMod.resolve("build.gradle").readText()
        assertFalse("blank:lib-0:dev+1.19.2" in negGradle, negGradle)
        assertTrue("unreferenced dev dependency omitted" in negGradle, negGradle)
        assertTrue("id 'org.spongepowered.mixin' version '0.7.38'" in negGradle, negGradle)
        assertFalse(Files.exists(negMod.resolve("libs/lib-0-dev+1.19.2.jar")))

        // Positive: exact com.technicalitiesmc:lib and Groovy local `def dt = ...` variable expansion
        val posMod = Files.createDirectories(temp.resolve("pos-tklib"))
        Files.createDirectories(posMod.resolve("src/main/resources/META-INF"))
        posMod.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[40,)\"\n[[mods]]\nmodId=\"posmod\"\nversion=\"1.0.0\"\n")
        posMod.resolve("src/main/resources/pack.mcmeta").writeText("{\"pack\":{\"description\":\"pos\",\"pack_format\":9}}")
        posMod.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.2.0'
                implementation fg.deobf("com.technicalitiesmc:lib:${'$'}{_libversion}+${'$'}{_mcversion}")
                def dt = "com.ferreusveritas.dynamictrees:DynamicTrees-${'$'}{mcVersion}:${'$'}{dynamic_trees_version}"
                implementation fg.deobf(dt)
            }
            """.trimIndent()
        )
        val posPkg = Files.createDirectories(posMod.resolve("src/main/java/com/example/pos"))
        posPkg.resolve("PosMain.java").writeText("package com.example.pos; public class PosMain {}")
        val posCtx = MigrationEngine.context(plan, allowExperimental = true)
        val posRes = MigrationEngine.run(
            posMod,
            posCtx,
            PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, posCtx), portCandidates = PortCandidateCatalog.load(catalogFile)),
            dryRun = false,
        )
        assertEquals(0, posRes.totalErrors, posRes.passResults.flatMap { it.errors }.joinToString())
        val posGradle = posMod.resolve("build.gradle").readText()
        assertTrue("blank:lib-0:dev+1.19.2" in posGradle, posGradle)
        assertTrue("blank:DynamicTrees-1.19.2:1.2.2" in posGradle, posGradle)
        assertTrue(Files.isRegularFile(posMod.resolve("libs/lib-0-dev+1.19.2.jar")))
        assertTrue(Files.isRegularFile(posMod.resolve("libs/DynamicTrees-1.19.2-1.2.2.jar")))

        // Inactive `if (project.hasProperty("missing_prop"))` applied script must NOT stage an unreferenced jar
        val guardedMod = Files.createDirectories(temp.resolve("guarded-script-mod"))
        Files.createDirectories(guardedMod.resolve("gradle"))
        Files.createDirectories(guardedMod.resolve("src/main/resources/META-INF"))
        Files.createDirectories(guardedMod.resolve("src/main/java/com/example/guarded"))
        guardedMod.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[40,)\"\n[[mods]]\nmodId=\"guarded\"\nversion=\"1.0.0\"\n")
        guardedMod.resolve("src/main/resources/pack.mcmeta").writeText("{\"pack\":{\"description\":\"g\",\"pack_format\":9}}")
        guardedMod.resolve("gradle.properties").writeText("other_prop=1.0\n")
        guardedMod.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
            apply from: 'gradle/optional_dep.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        guardedMod.resolve("gradle/optional_dep.gradle").writeText(
            """
            if (project.hasProperty("dt_opt_version")) {
                dependencies {
                    implementation fg.deobf("com.ferreusveritas.dynamictrees:DynamicTrees-1.18.2:1.0.0")
                }
            }
            """.trimIndent()
        )
        val guardedCtx = MigrationEngine.context(plan, allowExperimental = true)
        val guardedRes = MigrationEngine.run(
            guardedMod,
            guardedCtx,
            PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, guardedCtx), portCandidates = PortCandidateCatalog.load(catalogFile)),
            dryRun = false,
        )
        assertEquals(0, guardedRes.totalErrors, guardedRes.passResults.flatMap { it.errors }.joinToString())
        assertFalse(Files.exists(guardedMod.resolve("libs/DynamicTrees-1.19.2-1.2.2.jar")))
    }

    @Test fun `detectModId ignores placeholders and dependencies section to resolve gradle properties`() {
        val modDir = Files.createDirectories(temp.resolve("detect-modid"))
        Files.createDirectories(modDir.resolve("src/main/resources/META-INF"))
        modDir.resolve("src/main/resources/META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[36,)"
            [[mods]]
            modId="${'$'}{modId}"
            version="${'$'}{version}"
            [[dependencies.${'$'}{modId}]]
            modId="forge"
            mandatory=true
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText("mod_id=exampleworld\n")
        assertEquals("exampleworld", Forge1182SdkContext().detectModId(modDir))

        val commentedModDir = Files.createDirectories(temp.resolve("detect-modid-comment"))
        Files.createDirectories(commentedModDir.resolve("src/main/resources/META-INF"))
        commentedModDir.resolve("src/main/resources/META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]] #mandatory
            modId="commentedmod" #mandatory
            version="1.0.0" #mandatory
            """.trimIndent()
        )
        assertEquals("commentedmod", Forge1182SdkContext().detectModId(commentedModDir))
    }

    @Test fun `rewrites BiomeLoadingEvent helpers, BiomeDictionary getTypes, dep custom registry, and client model APIs`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk-w2-rules"))
        val catRoot = Files.createDirectories(temp.resolve("cat-w2-rules"))
        val depJar = catRoot.resolve("maven/com/example/deplib/1.0.0/deplib-1.0.0.jar")
        Files.createDirectories(depJar.parent)
        compileStubJar(
            temp.resolve("dep-reg-src"),
            depJar,
            mapOf(
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
                "net/minecraftforge/registries/DeferredRegister.java" to "package net.minecraftforge.registries; public class DeferredRegister<T> {}",
                "com/example/deplib/CustomEntry.java" to "package com.example.deplib; public class CustomEntry {}",
                "com/example/deplib/DepRegistries.java" to "package com.example.deplib; import net.minecraft.resources.ResourceLocation; import net.minecraftforge.registries.DeferredRegister; public class DepRegistries { public static final ResourceLocation REGISTRY_NAME = null; public static final DeferredRegister<CustomEntry> REGISTRY = null; }",
            ),
        )
        val receiptsDir = Files.createDirectories(catRoot.resolve("receipts"))
        val depReceipt = receiptsDir.resolve("deplib.json")
        depReceipt.writeText("""{"schema":"test"}""")
        val depSha = sha256(depJar)
        val catalogFile = catRoot.resolve("port-catalog.json")
        catalogFile.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "com.example:deplib",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "com.example:deplib:1.0.0",
                  "repository": "maven",
                  "sha256": "$depSha",
                  "upstreamUrl": "https://example.com/deplib.jar",
                  "sourceRevision": "$depSha",
                  "license": "MIT",
                  "packagePrefixes": ["com.example.deplib."],
                  "validationReceipt": "receipts/deplib.json",
                  "validationReceiptSha256": "${sha256(depReceipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                }
              ]
            }
            """.trimIndent()
        )

        val modDir = Files.createDirectories(temp.resolve("w2mod"))
        Files.createDirectories(modDir.resolve("src/main/resources/META-INF"))
        modDir.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[40,)\"\n[[mods]]\nmodId=\"w2mod\"\nversion=\"1.0.0\"\n")
        modDir.resolve("src/main/resources/pack.mcmeta").writeText("{\"pack\":{\"description\":\"w2\",\"pack_format\":9}}")
        modDir.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.2.0'
                implementation fg.deobf('com.example:deplib:1.0.0')
            }
            """.trimIndent()
        )
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/w2"))
        pkgDir.resolve("WorldInit.java").writeText(
            """
            package com.example.w2;
            import java.util.Set;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraftforge.common.BiomeDictionary;
            import net.minecraftforge.event.world.BiomeLoadingEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            public class WorldInit {
                public static Set<BiomeDictionary.Type> outsideTypes(ResourceKey<Biome> key) {
                    return BiomeDictionary.getTypes(key);
                }
                private static void helper(BiomeLoadingEvent event, Set<BiomeDictionary.Type> types) {
                    event.getGeneration();
                }
                @SubscribeEvent
                public static void onBiomeLoad(BiomeLoadingEvent event) {
                    Set<BiomeDictionary.Type> types = BiomeDictionary.getTypes(null);
                    helper(event, types);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("ClientModels.java").writeText(
            """
            package com.example.w2;
            import java.util.List;
            import com.example.deplib.CustomEntry;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.client.MinecraftForgeClient;
            import net.minecraftforge.client.event.InputEvent;
            import net.minecraftforge.client.event.ModelBakeEvent;
            import net.minecraftforge.client.event.ModelRegistryEvent;
            import net.minecraftforge.client.model.QuadTransformer;
            import net.minecraftforge.client.model.data.IModelData;
            import net.minecraftforge.registries.RegistryManager;
            public class ClientModels {
                public void onReg(ModelRegistryEvent e) {}
                public void onBake(ModelBakeEvent e) { e.getModelRegistry(); }
                public void onInput(InputEvent.ClickInputEvent e) {}
                public void depReg() { RegistryManager.ACTIVE.getRegistry(CustomEntry.class); }
                private RenderType getParentRt() {
                    return MinecraftForgeClient.getRenderType();
                }
                public List<Object> getQuads(BlockState s, Direction d, Object r, IModelData data) {
                    Object v = data.getData(null);
                    var renderType = MinecraftForgeClient.getRenderType();
                    var t = new QuadTransformer(null);
                    t.processMany(List.of());
                    getParentRt();
                    return List.of(v, renderType);
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(
            modDir,
            ctx,
            PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx), portCandidates = PortCandidateCatalog.load(catalogFile)),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val worldAfter = pkgDir.resolve("WorldInit.java").readText()
        assertFalse("BiomeDictionary" in worldAfter, worldAfter)
        assertTrue("BuiltinRegistries.BIOME.getHolder(key).stream().flatMap(Holder::tags).collect(Collectors.toSet())" in worldAfter, worldAfter)
        assertTrue("private static void helper(Holder<Biome> _bmBiome, ModifiableBiomeInfo.BiomeInfo.Builder _bmBuilder, Set<TagKey<Biome>> types)" in worldAfter, worldAfter)
        assertTrue("_bmBiome.tags().collect(Collectors.toSet())" in worldAfter, worldAfter)
        assertTrue("helper(_bmBiome, _bmBuilder, types);" in worldAfter, worldAfter)

        val clientAfter = pkgDir.resolve("ClientModels.java").readText()
        assertTrue("ModelEvent.RegisterAdditional" in clientAfter, clientAfter)
        assertTrue("ModelEvent.BakingCompleted" in clientAfter, clientAfter)
        assertTrue("e.getModels()" in clientAfter, clientAfter)
        assertTrue("InputEvent.InteractionKeyMappingTriggered" in clientAfter, clientAfter)
        assertTrue("RegistryManager.ACTIVE.<CustomEntry>getRegistry(DepRegistries.REGISTRY_NAME)" in clientAfter, clientAfter)
        assertTrue("QuadTransformers.applying(null)" in clientAfter, clientAfter)
        assertTrue("t.process(List.of())" in clientAfter, clientAfter)
        assertTrue("data.get(null)" in clientAfter, clientAfter)
        assertFalse("MinecraftForgeClient" in clientAfter, clientAfter)
        assertTrue("RenderType _modporterRenderType" in clientAfter, clientAfter)
        assertTrue("getParentRt(_modporterRenderType);" in clientAfter, clientAfter)
    }

    @Test fun `rewrites ForgeRegistryEntry and Item getRegistryName method references`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk-mref"))
        val modDir = Files.createDirectories(temp.resolve("mrefmod"))
        Files.createDirectories(modDir.resolve("src/main/resources/META-INF"))
        modDir.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[40,)\"\n[[mods]]\nmodId=\"mrefmod\"\nversion=\"1.0.0\"\n")
        modDir.resolve("src/main/resources/pack.mcmeta").writeText("{\"pack\":{\"description\":\"mref\",\"pack_format\":9}}")
        modDir.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/mref"))
        pkgDir.resolve("KeyRefs.java").writeText(
            """
            package com.example.mref;
            import java.util.List;
            import java.util.Set;
            import java.util.stream.Collectors;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.registries.ForgeRegistryEntry;
            public class KeyRefs {
                private static Set<Item> ITEMS = Set.of();
                public static Set<ResourceLocation> typedStream() {
                    return ITEMS.stream().map(ForgeRegistryEntry::getRegistryName).collect(Collectors.toSet());
                }
                public static List<ResourceLocation> itemRef(List<Item> list) {
                    return list.stream().map(Item::getRegistryName).collect(Collectors.toList());
                }
                public static <T extends ForgeRegistryEntry<T>> List<ResourceLocation> polyStream(List<T> entries) {
                    return entries.stream().map(ForgeRegistryEntry::getRegistryName).collect(Collectors.toList());
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("CustomHelper.java").writeText(
            """
            package com.example.mref;
            import java.util.List;
            import java.util.stream.Collectors;
            import net.minecraft.resources.ResourceLocation;
            public class CustomHelper {
                public ResourceLocation getRegistryName() { return null; }
                public static List<ResourceLocation> keep(List<CustomHelper> list) {
                    return list.stream().map(CustomHelper::getRegistryName).collect(Collectors.toList());
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx)), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val after = pkgDir.resolve("KeyRefs.java").readText()
        assertFalse("ForgeRegistryEntry" in after, after)
        assertTrue("ITEMS.stream().map(ForgeRegistries.ITEMS::getKey)" in after, after)
        assertTrue("list.stream().map(ForgeRegistries.ITEMS::getKey)" in after, after)
        assertTrue("entries.stream().map(KeyRefs::_modporterGetRegistryKey)" in after, after)
        assertTrue("private static net.minecraft.resources.ResourceLocation _modporterGetRegistryKey(Object entry)" in after, after)

        val customAfter = pkgDir.resolve("CustomHelper.java").readText()
        assertTrue("CustomHelper::getRegistryName" in customAfter, customAfter)
    }

    @Test fun `migrates wave 2 batch rules including loot codecs, static ForgeRegistries, delegate, typed MissingMappings, Registrate, client APIs, ArgumentTypes, RandomSource propagation, and catalog Map wrappers`() {
        val sdkDir = temp.resolve("sdk-w2r5").createDirectories()
        val srcJar = compileStubJar(
            sdkDir.resolve("src"),
            sdkDir.resolve("forge-1.18.2.jar"),
            mapOf(
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a){} public ResourceLocation(String a, String b){} }",
                "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
                "net/minecraft/core/Vec3i.java" to "package net.minecraft.core; public class Vec3i {}",
                "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
                "net/minecraft/world/level/LevelAccessor.java" to "package net.minecraft.world.level; public interface LevelAccessor {}",
                "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level implements LevelAccessor {}",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
                "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Entity {}",
                "net/minecraft/world/entity/SpawnPlacements.java" to "package net.minecraft.world.entity; public class SpawnPlacements { public static class Type {} public interface SpawnPredicate<T> { boolean test(Object t, net.minecraft.world.level.LevelAccessor l, Object r, net.minecraft.core.BlockPos p, java.util.Random rng); } public static <T extends Entity> void register(Object t, Type pt, Object ht, SpawnPredicate<T> p){} }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
                "net/minecraft/world/effect/MobEffect.java" to "package net.minecraft.world.effect; public class MobEffect {}",
                "net/minecraft/world/item/crafting/RecipeSerializer.java" to "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}",
                "net/minecraft/world/level/levelgen/feature/StructureFeature.java" to "package net.minecraft.world.level.levelgen.feature; public class StructureFeature<C> {}",
                "net/minecraft/client/renderer/block/BlockRenderDispatcher.java" to "package net.minecraft.client.renderer.block; public class BlockRenderDispatcher { public void renderSingleBlock(Object a, Object b, Object c, int d, int e, Object f){} }",
                "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer { default void putBulkData(Object a, Object b, float[] c, float d, float e, float f, int[] g, int h){} }",
                "net/minecraftforge/registries/ForgeRegistries.java" to "package net.minecraftforge.registries; public class ForgeRegistries { public static Object ENTITIES; public static Object BLOCK_ENTITIES; public static Object ITEMS; public static class Keys { public static Object MOB_EFFECTS; } }",
                "net/minecraftforge/registries/ForgeRegistryEntry.java" to "package net.minecraftforge.registries; public class ForgeRegistryEntry<V> {}",
                "net/minecraftforge/client/model/data/ModelDataMap.java" to "package net.minecraftforge.client.model.data; public class ModelDataMap { public static class Builder { public <T> Builder withInitial(Object p, T v){ return this; } } }",
                "net/minecraftforge/client/event/DrawSelectionEvent.java" to "package net.minecraftforge.client.event; public class DrawSelectionEvent { public float getPartialTicks(){ return 0; } public static class HighlightBlock extends DrawSelectionEvent {} }",
                "net/minecraftforge/client/event/RenderGameOverlayEvent.java" to "package net.minecraftforge.client.event; public class RenderGameOverlayEvent { public enum ElementType { HOTBAR } public float getPartialTicks(){ return 0; } public ElementType getType(){ return ElementType.HOTBAR; } }",
                "net/minecraftforge/common/BiomeDictionary.java" to "package net.minecraftforge.common; public class BiomeDictionary { public static class Type { public static Type getType(String n){ return null; } public String getName(){ return n; } private String n; } }",
                "net/minecraftforge/common/loot/LootModifier.java" to "package net.minecraftforge.common.loot; public abstract class LootModifier { protected LootModifier(Object[] c){} protected abstract java.util.List<net.minecraft.world.item.ItemStack> doApply(java.util.List<net.minecraft.world.item.ItemStack> l, Object ctx); }",
                "net/minecraftforge/common/loot/GlobalLootModifierSerializer.java" to "package net.minecraftforge.common.loot; public abstract class GlobalLootModifierSerializer<T> {}",
                "com/tterrag/registrate/AbstractRegistrate.java" to "package com.tterrag.registrate; import com.tterrag.registrate.util.entry.RegistryEntry; public class AbstractRegistrate<S> { public <R> RegistryEntry<R> simple(String name, Class<R> cls, Object sup){ return null; } }",
                "com/tterrag/registrate/util/entry/RegistryEntry.java" to "package com.tterrag.registrate.util.entry; public class RegistryEntry<T> {}",
                "com/tterrag/registrate/providers/DataGenContext.java" to "package com.tterrag.registrate.providers; public class DataGenContext<R, T extends R> { public T getEntry(){ return null; } }",
            ),
        )
        val dstJar = compileStubJar(
            sdkDir.resolve("dst"),
            sdkDir.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource { static RandomSource create(){ return null; } static RandomSource create(long s){ return null; } default int nextInt(int b){ return 0; } default float nextFloat(){ return 0f; } }",
                "net/minecraft/util/Mth.java" to "package net.minecraft.util; public class Mth { public static float randomBetween(RandomSource r, float a, float b){ return 0f; } }",
                "net/minecraft/world/level/storage/loot/functions/ApplyBonusCount.java" to "package net.minecraft.world.level.storage.loot.functions; public class ApplyBonusCount { public interface Formula { int calculateNewCount(net.minecraft.util.RandomSource r, int a, int b); } }",
                "com/example/keep/LegacyRng.java" to "package com.example.keep; public class LegacyRng { public int roll(java.util.Random r, int a){ return 0; } }",
                "net/minecraft/server/packs/resources/Resource.java" to "package net.minecraft.server.packs.resources; public class Resource { public java.io.InputStream open(){ return null; } }",
                "net/minecraft/server/packs/resources/ResourceProvider.java" to "package net.minecraft.server.packs.resources; public interface ResourceProvider { java.util.Optional<Resource> getResource(net.minecraft.resources.ResourceLocation id); }",
                "net/minecraft/server/packs/resources/ResourceManager.java" to "package net.minecraft.server.packs.resources; public interface ResourceManager extends ResourceProvider { java.util.Map<net.minecraft.resources.ResourceLocation, Resource> listResources(String p, java.util.function.Predicate<net.minecraft.resources.ResourceLocation> f); }",
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a){} public ResourceLocation(String a, String b){} }",
                "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
                "net/minecraft/core/Vec3i.java" to "package net.minecraft.core; public class Vec3i {}",
                "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
                "net/minecraft/world/level/LevelAccessor.java" to "package net.minecraft.world.level; public interface LevelAccessor { net.minecraft.util.RandomSource getRandom(); }",
                "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level implements LevelAccessor { public net.minecraft.util.RandomSource getRandom(){ return null; } }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public net.minecraft.util.RandomSource getRandom(){ return null; } }",
                "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Entity {}",
                "net/minecraft/world/entity/SpawnPlacements.java" to "package net.minecraft.world.entity; public class SpawnPlacements { public static class Type {} public interface SpawnPredicate<T> { boolean test(Object t, net.minecraft.world.level.LevelAccessor l, Object r, net.minecraft.core.BlockPos p, net.minecraft.util.RandomSource rng); } public static <T extends Entity> void register(Object t, Type pt, Object ht, SpawnPredicate<T> p){} }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
                "net/minecraft/world/effect/MobEffect.java" to "package net.minecraft.world.effect; public class MobEffect {}",
                "net/minecraft/world/item/crafting/RecipeSerializer.java" to "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}",
                "net/minecraft/client/renderer/block/BlockRenderDispatcher.java" to "package net.minecraft.client.renderer.block; public class BlockRenderDispatcher { public void renderSingleBlock(Object a, Object b, Object c, int d, int e, Object f, Object g){} }",
                "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer { default void putBulkData(Object a, Object b, float[] c, float d, float e, float f, int[] g, int h, boolean i){} }",
                "net/minecraftforge/registries/ForgeRegistries.java" to "package net.minecraftforge.registries; public class ForgeRegistries { public static Object ENTITY_TYPES; public static Object BLOCK_ENTITY_TYPES; public static Object ITEMS; public static class Keys { public static Object MOB_EFFECTS; public static Object ITEMS; public static Object RECIPE_SERIALIZERS; public static Object COMMAND_ARGUMENT_TYPES; } }",
                "net/minecraftforge/client/model/data/ModelData.java" to "package net.minecraftforge.client.model.data; public class ModelData { public static class Builder { public <T> Builder with(Object p, T v){ return this; } } }",
                "net/minecraftforge/client/event/RenderHighlightEvent.java" to "package net.minecraftforge.client.event; public class RenderHighlightEvent { public float getPartialTick(){ return 0; } public static class Block extends RenderHighlightEvent {} }",
                "net/minecraftforge/client/event/RenderGuiOverlayEvent.java" to "package net.minecraftforge.client.event; public class RenderGuiOverlayEvent { public float getPartialTick(){ return 0; } public Object getOverlay(){ return null; } }",
                "net/minecraftforge/client/gui/overlay/VanillaGuiOverlay.java" to "package net.minecraftforge.client.gui.overlay; public enum VanillaGuiOverlay { HOTBAR; public Object type(){ return null; } }",
                "net/minecraftforge/common/loot/IGlobalLootModifier.java" to "package net.minecraftforge.common.loot; public interface IGlobalLootModifier {}",
                "net/minecraftforge/common/loot/LootModifier.java" to "package net.minecraftforge.common.loot; public abstract class LootModifier implements IGlobalLootModifier { protected LootModifier(Object[] c){} }",
                "com/tterrag/registrate/AbstractRegistrate.java" to "package com.tterrag.registrate; import com.tterrag.registrate.util.entry.RegistryEntry; public class AbstractRegistrate<S> { public <R> RegistryEntry<R> simple(String name, Object key, Object sup){ return null; } }",
                "com/tterrag/registrate/util/entry/RegistryEntry.java" to "package com.tterrag.registrate.util.entry; public class RegistryEntry<T> {}",
                "com/tterrag/registrate/providers/DataGenContext.java" to "package com.tterrag.registrate.providers; public class DataGenContext<R, T extends R> { public net.minecraft.resources.ResourceLocation getId(){ return null; } }",
            ),
        )
        val catRoot = Files.createDirectories(temp.resolve("cat-w2r5"))
        val catJar = catRoot.resolve("maven/com/example/catlib/catlib-1.19.2/1.0.0/catlib-1.19.2-1.0.0.jar")
        Files.createDirectories(catJar.parent)
        compileStubJar(
            temp.resolve("cat-src-w2r5"),
            catJar,
            mapOf(
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
                "net/minecraftforge/registries/DeferredRegister.java" to "package net.minecraftforge.registries; public class DeferredRegister<T> {}",
                "com/example/catlib/Wrapper.java" to "package com.example.catlib; public class Wrapper<T> {}",
                "com/example/catlib/WrapperHelper.java" to "package com.example.catlib; public class WrapperHelper { public static <E> Wrapper<E> wrap(Class<?> c, E v){ return new Wrapper<>(); } }",
                "com/example/catlib/ApiClient.java" to "package com.example.catlib; import java.util.Map; public class ApiClient { public void send(Map<String, Wrapper<?>> params){} }",
                "com/example/deplib/CustomEntry.java" to "package com.example.deplib; public class CustomEntry {}",
                "com/example/deplib/DepRegistries.java" to "package com.example.deplib; import net.minecraft.resources.ResourceLocation; import net.minecraftforge.registries.DeferredRegister; public class DepRegistries { public static final ResourceLocation REGISTRY_NAME = null; public static final DeferredRegister<CustomEntry> REGISTRY = null; }",
            ),
        )
        val receiptsDir = Files.createDirectories(catRoot.resolve("receipts"))
        val catReceipt = receiptsDir.resolve("catlib.json")
        catReceipt.writeText("""{"schema":"test"}""")
        val catSha = sha256(catJar)
        val catalogFile = catRoot.resolve("port-catalog.json")
        catalogFile.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "com.example.catlib:catlib-1.18.2",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "com.example.catlib:catlib-1.19.2:1.0.0",
                  "repository": "maven",
                  "sha256": "$catSha",
                  "upstreamUrl": "https://example.com/catlib.jar",
                  "sourceRevision": "$catSha",
                  "license": "MIT",
                  "packagePrefixes": ["com.example.catlib.", "com.example.deplib."],
                  "validationReceipt": "receipts/catlib.json",
                  "validationReceiptSha256": "${sha256(catReceipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                }
              ]
            }
            """.trimIndent()
        )
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.18.2-to-forge-1.19.2",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )

        val modDir = Files.createDirectories(temp.resolve("w2r5mod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources/META-INF"))
        modDir.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.2.0'
                implementation 'com.example.catlib:catlib-1.18.2:1.0.0'
            }
            """.trimIndent()
        )
        resDir.resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[34,)"
            [[mods]]
            modId="w2r5mod"
            version="1.0.0"
            """.trimIndent()
        )
        modDir.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"description":"w2r5","pack_format":9}}""")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/w2r5"))

        pkgDir.resolve("MyLootMod.java").writeText(
            """
            package com.example.w2r5;
            import java.util.List;
            import com.google.gson.JsonObject;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.util.GsonHelper;
            import net.minecraft.world.item.ItemStack;
            import net.minecraftforge.common.loot.GlobalLootModifierSerializer;
            import net.minecraftforge.common.loot.LootModifier;
            public class MyLootMod extends LootModifier {
                private final float chance;
                public MyLootMod(Object[] conds, float chance) {
                    super(conds);
                    this.chance = chance;
                }
                @Override
                protected List<ItemStack> doApply(List<ItemStack> generatedLoot, Object context) {
                    return generatedLoot;
                }
                public static class Serializer extends GlobalLootModifierSerializer<MyLootMod> {
                    @Override
                    public MyLootMod read(ResourceLocation location, JsonObject object, Object[] conditions) {
                        return new MyLootMod(conditions, GsonHelper.getAsFloat(object, "chance"));
                    }
                    @Override
                    public JsonObject write(MyLootMod instance) { return new JsonObject(); }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("RegUse.java").writeText(
            """
            package com.example.w2r5;
            import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
            import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
            import com.example.deplib.CustomEntry;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.IForgeRegistry;
            public class RegUse {
                public static final DeferredRegister<CustomEntry> CUSTOM = DeferredRegister.create(CustomEntry.class, "w2r5mod");
                public Object regs() { return new Object[] { ENTITIES, BLOCK_ENTITIES }; }
                public Object del(Item item) { return item.delegate; }
                public void onMissing(RegistryEvent.MissingMappings<Item> event) {
                    for (RegistryEvent.MissingMappings.Mapping<Item> m : event.getMappings("w2r5mod")) {}
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("RegistrateUse.java").writeText(
            """
            package com.example.w2r5;
            import com.tterrag.registrate.AbstractRegistrate;
            import com.tterrag.registrate.providers.DataGenContext;
            import com.tterrag.registrate.util.entry.RegistryEntry;
            import net.minecraft.world.effect.MobEffect;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.levelgen.feature.StructureFeature;
            public class RegistrateUse {
                private static final AbstractRegistrate<?> REG = new AbstractRegistrate<>();
                public static final RegistryEntry<StructureFeature<?>> MY_STRUCT = REG.simple("st", StructureFeature.class, MyStruct::new);
                public static final RegistryEntry<StructureFeature<?>> MY_STRUCT_2 = REG.simple("st2", StructureFeature.class, MyStruct::new);
                public void setup(AbstractRegistrate<?> reg, DataGenContext<Item, Item> ctx) {
                    ctx.getEntry().getRegistryName();
                    reg.simple("fx", MobEffect.class, () -> null);
                }
                public static class MyStruct extends StructureFeature<Object> {}
            }
            """.trimIndent()
        )
        pkgDir.resolve("ClientUse.java").writeText(
            """
            package com.example.w2r5;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.block.BlockRenderDispatcher;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.client.IItemRenderProperties;
            import net.minecraftforge.client.event.DrawSelectionEvent;
            import net.minecraftforge.client.event.RenderGameOverlayEvent;
            import net.minecraftforge.client.model.data.ModelDataMap;
            import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
            public class ClientUse implements IItemRenderProperties {
                public Object getArmorModel(LivingEntity entity, ItemStack stack, EquipmentSlot slot, Object orig) {
                    return orig;
                }
                public void draw(BlockRenderDispatcher brd, VertexConsumer vc, DrawSelectionEvent.HighlightBlock ev, RenderGameOverlayEvent ov, Block b, BlockPos pos) {
                    new ModelDataMap.Builder().withInitial(null, "v");
                    float pt = ev.getPartialTicks();
                    Object t = ov.getType();
                    if (t == RenderGameOverlayEvent.ElementType.HOTBAR) {
                        brd.renderSingleBlock(null, null, null, 0, 0, null);
                        vc.putBulkData(null, null, null, 0f, 0f, 0f, null, 0);
                        BlockPredicate.matchesBlock(b, pos);
                    }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("ToolBlock.java").writeText(
            """
            package com.example.w2r5;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.common.ToolAction;
            public class ToolBlock extends Block {
                public BlockState getToolModifiedState(BlockState state, Level world, BlockPos pos, Player player, ItemStack stack, ToolAction toolAction) {
                    return super.getToolModifiedState(state, world, pos, player, stack, toolAction);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("BiomeTags.java").writeText(
            """
            package com.example.w2r5;
            import java.util.List;
            import java.util.Set;
            import net.minecraftforge.common.BiomeDictionary;
            public class BiomeTags {
                public void run(List<String> names, Set<BiomeDictionary.Type> types) {
                    names.stream().map(BiomeDictionary.Type::getType);
                    types.forEach(t -> System.out.println(t.getName()));
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("CmdAndCat.java").writeText(
            """
            package com.example.w2r5;
            import java.util.Map;
            import com.example.catlib.ApiClient;
            import net.minecraft.commands.synchronization.ArgumentTypes;
            import net.minecraft.commands.synchronization.EmptyArgumentSerializer;
            public class CmdAndCat {
                public static void registerAll() {
                    ArgumentTypes.register("w2r5mod:arg", CmdAndCat.class, new EmptyArgumentSerializer<>(CmdAndCat::new));
                }
                public void callCat(ApiClient client, Map<String, Object> params) {
                    client.send(params);
                }
                public void keepUnrelated(Map<String, Object> params) {
                    System.out.println(params);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SpawnEntity.java").writeText(
            """
            package com.example.w2r5;
            import java.util.Random;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.SpawnPlacements;
            import net.minecraft.world.level.LevelAccessor;
            public class SpawnEntity {
                public static boolean check(Object t, LevelAccessor l, Object r, BlockPos p, Random rng) {
                    return rng.nextInt(2) == 0;
                }
                public static void reg() {
                    SpawnPlacements.register(null, null, null, SpawnEntity::check);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SpawnCaller.java").writeText(
            """
            package com.example.w2r5;
            import java.util.Random;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            public class SpawnCaller {
                private final Random fieldRng = new Random();
                public boolean fromLevel(Level lvl, BlockPos pos) {
                    return SpawnEntity.check(null, lvl, null, pos, new Random());
                }
                public boolean fromField(Level lvl, BlockPos pos) {
                    return SpawnEntity.check(null, lvl, null, pos, fieldRng);
                }
                public boolean fromEntity(Entity ent, Level lvl, BlockPos pos) {
                    return SpawnEntity.check(null, lvl, null, pos, ent.getRandom());
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("HelperRs.java").writeText(
            """
            package com.example.w2r5;
            import java.util.Random;
            public class HelperRs {
                public static int roll(Random r) {
                    return r.nextInt(10);
                }
                public static void callFromKnown(net.minecraft.util.RandomSource rs) {
                    roll(rs);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("HelperRsCaller.java").writeText(
            """
            package com.example.w2r5;
            import java.util.Random;
            public class HelperRsCaller {
                public int run() { return HelperRs.roll(new Random()); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("BaseBiomeCfg.java").writeText(
            """
            package com.example.w2r5;
            import java.util.List;
            import net.minecraftforge.common.BiomeDictionary;
            public abstract class BaseBiomeCfg {
                protected List<BiomeDictionary.Type> biomes;
            }
            """.trimIndent()
        )
        pkgDir.resolve("SubBiomeCfg.java").writeText(
            """
            package com.example.w2r5;
            public class SubBiomeCfg extends BaseBiomeCfg {
                public void dump() {
                    biomes.forEach(o -> System.out.println(o.getName()));
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("RmAndNextFloat.java").writeText(
            """
            package com.example.w2r5;
            import java.io.InputStream;
            import java.util.Random;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.packs.resources.ResourceManager;
            import net.minecraft.util.Mth;
            import net.minecraft.util.RandomSource;
            public class RmAndNextFloat {
                private static final RandomSource RNG = RandomSource.create();
                private static final Random PROMOTED = new Random();
                public float rf(float bound) { return RNG.nextFloat(bound); }
                public float rfPromoted(float bound) { Mth.randomBetween(PROMOTED, 0f, bound); return PROMOTED.nextFloat(bound); }
                public InputStream read(ResourceManager manager, ResourceLocation id) {
                    for (ResourceLocation res : manager.listResources("factions", r -> r.endsWith(".json"))) {
                        if (manager.hasResource(res)) {
                            return manager.getResource(res).getInputStream();
                        }
                    }
                    return null;
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("MixinTargetSample.java").writeText(
            """
            package com.example.w2r5;
            public class MixinTargetSample {
                @interface At { String value(); String target(); }
                @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/loot/functions/ApplyBonusCount${'$'}Formula;calculateNewCount(Ljava/util/Random;II)I")
                public void shouldUpdate() {}
                @At(value = "INVOKE", target = "Lcom/example/keep/LegacyRng;roll(Ljava/util/Random;I)I")
                public void shouldKeep() {}
            }
            """.trimIndent()
        )
        pkgDir.resolve("RegEventGuardSample.java").writeText(
            """
            package com.example.w2r5;
            import java.util.function.Supplier;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            public class RegEventGuardSample {
                private static Supplier<Object> ENTRY = () -> null;
                @SubscribeEvent
                public static void registerHelper(RegistryEvent.Register<RecipeSerializer<?>> event) {
                    System.out.println("crafting helper");
                }
                @SubscribeEvent
                public static void registerWithGet(RegistryEvent.Register<RecipeSerializer<?>> event) {
                    Object o = ENTRY.get();
                    System.out.println(o);
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(
            modDir,
            ctx,
            PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx), portCandidates = PortCandidateCatalog.load(catalogFile)),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val tomlAfter = resDir.resolve("mods.toml").readText()
        assertTrue("loaderVersion=\"[43,)\"" in tomlAfter, tomlAfter)

        val lootAfter = pkgDir.resolve("MyLootMod.java").readText()
        assertTrue("ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack>" in lootAfter, lootAfter)
        assertTrue("RecordCodecBuilder.create(" in lootAfter, lootAfter)
        assertTrue("codec()" in lootAfter, lootAfter)
        assertFalse("GlobalLootModifierSerializer" in lootAfter, lootAfter)

        val regAfter = pkgDir.resolve("RegUse.java").readText()
        assertTrue("static net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES;" in regAfter, regAfter)
        assertTrue("static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITY_TYPES;" in regAfter, regAfter)
        assertTrue("new Object[] { ENTITY_TYPES, BLOCK_ENTITY_TYPES }" in regAfter, regAfter)
        assertTrue("DeferredRegister.create(DepRegistries.REGISTRY_NAME, \"w2r5mod\")" in regAfter, regAfter)
        assertTrue("ForgeRegistries.ITEMS.getDelegateOrThrow(item)" in regAfter, regAfter)
        assertTrue("ForgeRegistries.Keys.ITEMS" in regAfter, regAfter)

        val regisAfter = pkgDir.resolve("RegistrateUse.java").readText()
        assertTrue("ctx.getId()" in regisAfter, regisAfter)
        assertTrue("ForgeRegistries.Keys.MOB_EFFECTS" in regisAfter, regisAfter)
        assertTrue("Supplier<StructureType<MyStruct>>" in regisAfter, regisAfter)
        assertTrue("() -> RegistrateUse._MODPORTER_ST_MY_STRUCT" in regisAfter, regisAfter)
        assertTrue("_MODPORTER_ST_MY_STRUCT_2" in regisAfter, regisAfter)
        assertEquals(1, Regex("class ModporterStructureTypes_RegistrateUse").findAll(regisAfter).count(), regisAfter)
        assertTrue("RegisterEvent" in regisAfter, regisAfter)
        assertTrue("Registry.STRUCTURE_TYPE_REGISTRY" in regisAfter, regisAfter)

        val clientAfter = pkgDir.resolve("ClientUse.java").readText()
        assertTrue("getHumanoidArmorModel(" in clientAfter, clientAfter)
        assertTrue(".with(null, \"v\")" in clientAfter, clientAfter)
        assertTrue("ev.getPartialTick()" in clientAfter, clientAfter)
        assertTrue("ov.getOverlay()" in clientAfter, clientAfter)
        assertTrue("VanillaGuiOverlay.HOTBAR.type()" in clientAfter, clientAfter)
        assertTrue("renderSingleBlock(null, null, null, 0, 0, null, null)" in clientAfter, clientAfter)
        assertTrue("putBulkData(null, null, null, 0f, 0f, 0f, null, 0, false)" in clientAfter, clientAfter)
        assertTrue("BlockPredicate.matchesBlocks(pos, b)" in clientAfter, clientAfter)

        val toolAfter = pkgDir.resolve("ToolBlock.java").readText()
        assertTrue("getToolModifiedState(BlockState state, UseOnContext" in toolAfter, toolAfter)

        val biomeAfter = pkgDir.resolve("BiomeTags.java").readText()
        assertTrue("TagKey.create(" in biomeAfter, biomeAfter)
        assertTrue(".location().getPath().replaceFirst(\"^is_\", \"\")" in biomeAfter, biomeAfter)

        val cmdCatAfter = pkgDir.resolve("CmdAndCat.java").readText()
        assertTrue("ArgumentTypeInfos.registerByClass(" in cmdCatAfter, cmdCatAfter)
        assertTrue("SingletonArgumentInfo.contextFree(" in cmdCatAfter, cmdCatAfter)
        assertTrue("ForgeRegistries.Keys.COMMAND_ARGUMENT_TYPES" in cmdCatAfter, cmdCatAfter)
        assertTrue("WrapperHelper.wrap(_e.getValue().getClass(), _e.getValue())" in cmdCatAfter, cmdCatAfter)
        assertTrue("System.out.println(params);" in cmdCatAfter, cmdCatAfter)

        val spawnAfter = pkgDir.resolve("SpawnEntity.java").readText()
        assertTrue("RandomSource rng" in spawnAfter, spawnAfter)

        val spawnCallerAfter = pkgDir.resolve("SpawnCaller.java").readText()
        assertTrue("RandomSource.create()" in spawnCallerAfter, spawnCallerAfter)
        assertTrue("RandomSource.create(fieldRng.nextLong())" in spawnCallerAfter, spawnCallerAfter)
        assertTrue("ent.getRandom()" in spawnCallerAfter, spawnCallerAfter)

        val helperRsCallerAfter = pkgDir.resolve("HelperRsCaller.java").readText()
        assertTrue("HelperRs.roll(RandomSource.create())" in helperRsCallerAfter, helperRsCallerAfter)

        val subBiomeAfter = pkgDir.resolve("SubBiomeCfg.java").readText()
        assertTrue("o.location().getPath().replaceFirst(\"^is_\", \"\")" in subBiomeAfter, subBiomeAfter)

        val rmAfter = pkgDir.resolve("RmAndNextFloat.java").readText()
        assertTrue("(RNG.nextFloat() * (bound))" in rmAfter, rmAfter)
        assertTrue("(PROMOTED.nextFloat() * (bound))" in rmAfter, rmAfter)
        assertTrue("r.getPath().endsWith(\".json\")" in rmAfter, rmAfter)
        assertTrue(".keySet()" in rmAfter, rmAfter)
        assertTrue("manager.getResource(res).isPresent()" in rmAfter, rmAfter)
        assertTrue("manager.getResource(res).orElseThrow().open()" in rmAfter, rmAfter)

        val mixinAfter = pkgDir.resolve("MixinTargetSample.java").readText()
        assertTrue("calculateNewCount(Lnet/minecraft/util/RandomSource;II)I" in mixinAfter, mixinAfter)
        assertTrue("LegacyRng;roll(Ljava/util/Random;I)I" in mixinAfter, mixinAfter)

        val guardAfter = pkgDir.resolve("RegEventGuardSample.java").readText()
        assertTrue("if (!event.getRegistryKey().equals(ForgeRegistries.Keys.RECIPE_SERIALIZERS))" in guardAfter, guardAfter)
        assertTrue("@SubscribeEvent(priority = EventPriority.LOWEST)" in guardAfter, guardAfter)
        assertTrue("registerWithGet(RegisterEvent event)" in guardAfter, guardAfter)
    }

    @Test
    fun `wave3b handles credential guards, pre-43 loaderVersion, missing AT, stale 118 ap, catalog renames, and JEI 9 to 11`() {
        val workDir = Files.createTempDirectory("modporter-w3b-test")
        val sdkLock = buildSyntheticSdkLock(workDir.resolve("sdk"))

        // Synthetic 1.19.2 catalog jars: a third-party mod library (renamed classes) + JEI 11 API
        val extLibJar = compileStubJar(
            workDir.resolve("ext-lib"),
            workDir.resolve("ext-lib-1.19.2-1.0.0.jar"),
            mapOf(
                "com/example/ext/common/entity/ManaSparkEntity.java" to
                    "package com.example.ext.common.entity; public class ManaSparkEntity {}",
                "com/example/ext/common/item/SparkWandItem.java" to
                    "package com.example.ext.common.item; public class SparkWandItem {}",
                "com/example/ext/common/item/ExampleItems.java" to
                    "package com.example.ext.common.item; public final class ExampleItems { public static final Object STAR = new Object(); }",
                "com/example/ext/common/item/BladeWeaponItem.java" to
                    "package com.example.ext.common.item; public class BladeWeaponItem { public static Object spawnSpark(Object a, Object b){ return null; } }",
            ),
        )
        val jei11Jar = compileStubJar(
            workDir.resolve("jei11-lib"),
            workDir.resolve("jei-1.19.2-api-11.0.0.jar"),
            mapOf(
                "mezz/jei/api/ingredients/IIngredientType.java" to "package mezz.jei.api.ingredients; public interface IIngredientType<T> {}",
                "mezz/jei/api/constants/VanillaTypes.java" to "package mezz.jei.api.constants; public final class VanillaTypes { public static final mezz.jei.api.ingredients.IIngredientType<net.minecraft.world.item.ItemStack> ITEM_STACK = null; }",
                "mezz/jei/api/recipe/RecipeType.java" to "package mezz.jei.api.recipe; public final class RecipeType<T> { public RecipeType(Object uid, Class<? extends T> cls){} }",
                "mezz/jei/api/recipe/RecipeIngredientRole.java" to "package mezz.jei.api.recipe; public enum RecipeIngredientRole { INPUT, OUTPUT }",
                "mezz/jei/api/recipe/IFocusGroup.java" to "package mezz.jei.api.recipe; public interface IFocusGroup {}",
                "mezz/jei/api/gui/builder/IRecipeSlotBuilder.java" to "package mezz.jei.api.gui.builder; public interface IRecipeSlotBuilder { IRecipeSlotBuilder addItemStacks(java.util.List<net.minecraft.world.item.ItemStack> s); }",
                "mezz/jei/api/gui/builder/IRecipeLayoutBuilder.java" to "package mezz.jei.api.gui.builder; public interface IRecipeLayoutBuilder { IRecipeSlotBuilder addSlot(mezz.jei.api.recipe.RecipeIngredientRole r, int x, int y); }",
                "mezz/jei/api/helpers/IGuiHelper.java" to "package mezz.jei.api.helpers; public interface IGuiHelper { Object createDrawableItemStack(net.minecraft.world.item.ItemStack s); Object createDrawableIngredient(mezz.jei.api.ingredients.IIngredientType<?> t); }",
                "mezz/jei/api/recipe/category/IRecipeCategory.java" to "package mezz.jei.api.recipe.category; public interface IRecipeCategory<T> { mezz.jei.api.recipe.RecipeType<T> getRecipeType(); void setRecipe(mezz.jei.api.gui.builder.IRecipeLayoutBuilder b, T r, mezz.jei.api.recipe.IFocusGroup f); }",
                "mezz/jei/api/registration/IRecipeRegistration.java" to "package mezz.jei.api.registration; public interface IRecipeRegistration { <T> void addRecipes(mezz.jei.api.recipe.RecipeType<T> t, java.util.List<T> l); }",
                "mezz/jei/api/registration/IRecipeCatalystRegistration.java" to "package mezz.jei.api.registration; public interface IRecipeCatalystRegistration { void addRecipeCatalyst(net.minecraft.world.item.ItemStack s, mezz.jei.api.recipe.RecipeType<?>... t); }",
                "mezz/jei/api/IModPlugin.java" to "package mezz.jei.api; public interface IModPlugin {}",
                "mezz/jei/api/JeiPlugin.java" to "package mezz.jei.api; public @interface JeiPlugin {}",
            ),
            classpath = listOf(workDir.resolve("sdk/forge-1.19.2.jar")),
        )

        val catalogDir = workDir.resolve("catalog").createDirectories()
        val extMaven = catalogDir.resolve("maven/com/example/ext-lib/1.19.2-1.0.0").createDirectories()
        val extJarDst = extMaven.resolve("ext-lib-1.19.2-1.0.0.jar")
        Files.copy(extLibJar, extJarDst)
        val jeiMaven = catalogDir.resolve("maven/mezz/jei/jei-1.19.2-api/11.0.0").createDirectories()
        val jeiJarDst = jeiMaven.resolve("jei-1.19.2-api-11.0.0.jar")
        Files.copy(jei11Jar, jeiJarDst)
        val receiptsDir = catalogDir.resolve("receipts").createDirectories()
        val extReceipt = receiptsDir.resolve("ext-lib.json").apply { writeText("{}") }
        val jeiReceipt = receiptsDir.resolve("jei11.json").apply { writeText("{}") }
        val catalogFile = catalogDir.resolve("port-catalog.json")
        catalogFile.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "com.example:ext-lib",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "com.example:ext-lib:1.19.2-1.0.0",
                  "repository": "maven",
                  "sha256": "${sha256(extJarDst)}",
                  "upstreamUrl": "https://example.invalid/ext-lib.jar",
                  "sourceRevision": "${sha256(extJarDst)}",
                  "license": "MIT",
                  "packagePrefixes": ["com.example.ext."],
                  "validationReceipt": "receipts/ext-lib.json",
                  "validationReceiptSha256": "${sha256(extReceipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                },
                {
                  "sourceModule": "mezz.jei:jei-1.19.2-api",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "mezz.jei:jei-1.19.2-api:11.0.0",
                  "repository": "maven",
                  "sha256": "${sha256(jeiJarDst)}",
                  "upstreamUrl": "https://example.invalid/jei11.jar",
                  "sourceRevision": "${sha256(jeiJarDst)}",
                  "license": "MIT",
                  "packagePrefixes": ["mezz.jei."],
                  "validationReceipt": "receipts/jei11.json",
                  "validationReceiptSha256": "${sha256(jeiReceipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                }
              ]
            }
            """.trimIndent()
        )

        val modDir = workDir.resolve("mod").createDirectories()
        val pkgDir = modDir.resolve("src/main/java/com/sample/w3b").createDirectories()
        val resDir = modDir.resolve("src/main/resources/META-INF").createDirectories()
        modDir.resolve("gradle/wrapper").createDirectories()
        modDir.resolve("gradle/wrapper/gradle-wrapper.properties").writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-7.4-bin.zip\n")
        modDir.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":8,"description":"w3b"}}""")
        resDir.resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[26,)"
            [[mods]]
            modId="w3bmod"
            version="1.0.0"
            displayName="W3B"
            """.trimIndent()
        )
        modDir.resolve("build.gradle").writeText(
            """
            def creds = {
                username = property('repo.user')
                password = property('repo.token')
            }
            minecraft {
                mappings channel: 'official', version: '1.18.2'
                accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.1.0'
                implementation fg.deobf('com.example:ext-lib:1.18.2-1.0.0')
                compileOnly fg.deobf('mezz.jei:jei-1.18.2:9.7.0')
                annotationProcessor 'com.example:ext-lib:1.18.2-1.0.0'
                annotationProcessor 'org.reflections:reflections:0.9.10'
                annotationProcessor 'com.google.code.gson:gson:2.8.6'
                annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleMod.java").writeText(
            """
            package com.sample.w3b;
            import net.minecraft.resources.ResourceLocation;
            public class SampleMod {
                public static final ResourceLocation CAT = new ResourceLocation("w3bmod", "cat");
            }
            """.trimIndent()
        )
        pkgDir.resolve("ExtConsumer.java").writeText(
            """
            package com.sample.w3b;
            import com.example.ext.common.entity.EntityManaSpark;
            import com.example.ext.common.item.ItemSparkWand;
            import com.example.ext.common.item.ModItems;
            import com.example.ext.common.item.ItemOldBlade;
            public class ExtConsumer {
                public Object use(EntityManaSpark s, ItemSparkWand w) {
                    Object star = ModItems.STAR;
                    return ItemOldBlade.spawnSpark(s, star);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleRecipe.java").writeText("package com.sample.w3b; public class SampleRecipe {}")
        pkgDir.resolve("SampleCategory.java").writeText(
            """
            package com.sample.w3b;
            import java.util.List;
            import mezz.jei.api.constants.VanillaTypes;
            import mezz.jei.api.gui.IRecipeLayout;
            import mezz.jei.api.gui.ingredient.IGuiItemStackGroup;
            import mezz.jei.api.helpers.IGuiHelper;
            import mezz.jei.api.ingredients.IIngredients;
            import mezz.jei.api.recipe.category.IRecipeCategory;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ItemStack;
            public class SampleCategory implements IRecipeCategory<SampleRecipe> {
                private final Object icon;
                public SampleCategory(IGuiHelper guiHelper) {
                    this.icon = guiHelper.createDrawableIngredient(ItemStack.EMPTY);
                }
                @Override public ResourceLocation getUid() { return SampleMod.CAT; }
                @Override public Class<SampleRecipe> getRecipeClass() { return SampleRecipe.class; }
                @Override public void setIngredients(SampleRecipe r, IIngredients ing) {
                    ing.setInputs(VanillaTypes.ITEM, List.of(ItemStack.EMPTY));
                }
                @Override public void setRecipe(IRecipeLayout layout, SampleRecipe r, IIngredients ing) {
                    IGuiItemStackGroup group = layout.getItemStacks();
                    group.init(0, true, 0, 0);
                    group.set(ing);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleJeiPlugin.java").writeText(
            """
            package com.sample.w3b;
            import java.util.List;
            import mezz.jei.api.IModPlugin;
            import mezz.jei.api.JeiPlugin;
            import mezz.jei.api.registration.IRecipeCatalystRegistration;
            import mezz.jei.api.registration.IRecipeRegistration;
            import net.minecraft.world.item.ItemStack;
            @JeiPlugin
            public class SampleJeiPlugin implements IModPlugin {
                public void registerRecipeCatalysts(IRecipeCatalystRegistration reg) {
                    reg.addRecipeCatalyst(ItemStack.EMPTY, SampleMod.CAT);
                }
                public void registerRecipes(IRecipeRegistration reg) {
                    reg.addRecipes(List.of(new SampleRecipe()), SampleMod.CAT);
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(
            modDir,
            ctx,
            PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx), portCandidates = PortCandidateCatalog.load(catalogFile)),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val gradleAfter = modDir.resolve("build.gradle").readText()
        assertTrue("(findProperty('repo.user') ?: '')" in gradleAfter, gradleAfter)
        assertTrue("(findProperty('repo.token') ?: '')" in gradleAfter, gradleAfter)
        assertTrue("// missing accessTransformer omitted:" in gradleAfter, gradleAfter)
        assertTrue("// 1.18.2 annotationProcessor omitted: annotationProcessor 'com.example:ext-lib:1.18.2-1.0.0'" in gradleAfter, gradleAfter)
        assertTrue("// 1.18.2 annotationProcessor omitted: annotationProcessor 'org.reflections:reflections:0.9.10'" in gradleAfter, gradleAfter)
        assertTrue("// 1.18.2 annotationProcessor omitted: annotationProcessor 'com.google.code.gson:gson:2.8.6'" in gradleAfter, gradleAfter)
        assertTrue("\n    annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'" in gradleAfter || gradleAfter.contains("    annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'"), gradleAfter)
        assertFalse("// 1.18.2 annotationProcessor omitted: annotationProcessor 'org.spongepowered:mixin" in gradleAfter, gradleAfter)

        val tomlAfter = resDir.resolve("mods.toml").readText()
        assertTrue("loaderVersion=\"[43,)\"" in tomlAfter, tomlAfter)

        val extAfter = pkgDir.resolve("ExtConsumer.java").readText()
        assertTrue("ManaSparkEntity" in extAfter, extAfter)
        assertTrue("SparkWandItem" in extAfter, extAfter)
        assertTrue("ExampleItems.STAR" in extAfter, extAfter)
        assertTrue("BladeWeaponItem.spawnSpark" in extAfter, extAfter)

        val catAfter = pkgDir.resolve("SampleCategory.java").readText()
        assertTrue("createDrawableItemStack(ItemStack.EMPTY)" in catAfter, catAfter)
        assertTrue("VanillaTypes.ITEM_STACK" in catAfter, catAfter)
        assertTrue("getRecipeType()" in catAfter, catAfter)
        assertTrue("setRecipe(IRecipeLayoutBuilder _builder, SampleRecipe _recipe, IFocusGroup _focuses)" in catAfter, catAfter)
        assertTrue("_ModporterJeiCompat" in catAfter, catAfter)

        val pluginAfter = pkgDir.resolve("SampleJeiPlugin.java").readText()
        assertTrue("reg.addRecipeCatalyst(ItemStack.EMPTY, new RecipeType<>(SampleMod.CAT, SampleRecipe.class));" in pluginAfter, pluginAfter)
        assertTrue("reg.addRecipes(new RecipeType<>(SampleMod.CAT, SampleRecipe.class), new java.util.ArrayList<>(List.of(new SampleRecipe())));" in pluginAfter, pluginAfter)
    }

    @Test fun `wave3c handles kotlin dsl loom buildconfig, recipe type registration, jei hierarchy, ae2 12, and kubejs 6`() {
        val sdkDir = temp.resolve("sdk-w3c")
        val sdkLock = buildSyntheticSdkLock(sdkDir)
        val dstForgeJar = sdkDir.resolve("dst-1.19.2").parent.resolve("forge-1.19.2.jar")
        val catDir = temp.resolve("catalog-w3c").createDirectories()
        val jei11Jar = compileStubJar(
            catDir.resolve("jei-src"),
            catDir.resolve("jei-1.19.2-forge-11.0.0.jar"),
            mapOf(
                "mezz/jei/api/recipe/RecipeType.java" to "package mezz.jei.api.recipe; public class RecipeType<T> { public RecipeType(Object a, Class<T> b){} }",
                "mezz/jei/api/gui/builder/IRecipeLayoutBuilder.java" to "package mezz.jei.api.gui.builder; public interface IRecipeLayoutBuilder {}",
                "mezz/jei/api/recipe/IFocusGroup.java" to "package mezz.jei.api.recipe; public interface IFocusGroup {}",
                "mezz/jei/api/recipe/category/IRecipeCategory.java" to "package mezz.jei.api.recipe.category; public interface IRecipeCategory<T> { mezz.jei.api.recipe.RecipeType<T> getRecipeType(); void setRecipe(mezz.jei.api.gui.builder.IRecipeLayoutBuilder b, T r, mezz.jei.api.recipe.IFocusGroup f); }",
                "mezz/jei/api/recipe/transfer/IRecipeTransferInfo.java" to "package mezz.jei.api.recipe.transfer; public interface IRecipeTransferInfo<C, R> { java.util.Optional<Object> getMenuType(); }",
            ),
            classpath = listOf(dstForgeJar),
        )
        val ae2Jar = compileStubJar(
            catDir.resolve("ae2-src"),
            catDir.resolve("appliedenergistics2-forge-12.9.0.jar"),
            mapOf(
                "appeng/core/AppEng.java" to "package appeng.core; public class AppEng {}",
                "appeng/core/AEConfig.java" to "package appeng.core; public class AEConfig { public static AEConfig instance(){ return new AEConfig(); } }",
                "appeng/core/definitions/AEBlocks.java" to "package appeng.core.definitions; public class AEBlocks { public static Object QUARTZ_CLUSTER; }",
                "appeng/datagen/providers/tags/ConventionTags.java" to "package appeng.datagen.providers.tags; public class ConventionTags { public static Object CLUSTERS; }",
                "appeng/api/networking/crafting/ICraftingSubmitResult.java" to "package appeng.api.networking.crafting; public interface ICraftingSubmitResult { Object link(); }",
                "appeng/api/networking/crafting/ICraftingService.java" to "package appeng.api.networking.crafting; public interface ICraftingService { ICraftingSubmitResult submitJob(Object a, Object b, Object c, boolean d, Object e); }",
                "appeng/integration/modules/jei/TransformCategory.java" to "package appeng.integration.modules.jei; public class TransformCategory { public static Object RECIPE_TYPE; }",
                "appeng/recipes/transform/TransformRecipe.java" to "package appeng.recipes.transform; public class TransformRecipe { public TransformRecipe(Object a, Object b, Object c, Object d){} }",
                "appeng/recipes/transform/TransformCircumstance.java" to "package appeng.recipes.transform; public class TransformCircumstance { public static TransformCircumstance fluid(Object tag){ return new TransformCircumstance(); } }",
                "appeng/init/client/InitItemModelsProperties.java" to "package appeng.init.client; public class InitItemModelsProperties {}",
                "appeng/items/AEBaseItem.java" to "package appeng.items; public class AEBaseItem { public AEBaseItem(Object p){} }",
            ),
            classpath = listOf(dstForgeJar),
        )
        val kjsJar = compileStubJar(
            catDir.resolve("kjs-src"),
            catDir.resolve("kubejs-forge-1902.6.0.jar"),
            mapOf(
                "dev/latvian/mods/kubejs/KubeJSPlugin.java" to "package dev.latvian.mods.kubejs; public class KubeJSPlugin { public void registerRecipeSchemas(dev.latvian.mods.kubejs.recipe.schema.RegisterRecipeSchemasEvent e){} }",
                "dev/latvian/mods/kubejs/recipe/schema/RecipeSchema.java" to "package dev.latvian.mods.kubejs.recipe.schema; public class RecipeSchema { public RecipeSchema(Class<?> c, java.util.function.Supplier<?> s){} }",
                "dev/latvian/mods/kubejs/recipe/schema/RegisterRecipeSchemasEvent.java" to "package dev.latvian.mods.kubejs.recipe.schema; public class RegisterRecipeSchemasEvent { public void register(Object id, RecipeSchema s){} }",
                "dev/latvian/mods/kubejs/recipe/RecipeJS.java" to "package dev.latvian.mods.kubejs.recipe; public class RecipeJS { public void deserialize(boolean m){} }",
                "dev/latvian/mods/kubejs/item/InputItem.java" to "package dev.latvian.mods.kubejs.item; public class InputItem { public Object ingredient; public int count; public static InputItem of(Object o){ return new InputItem(); } }",
                "dev/latvian/mods/kubejs/item/OutputItem.java" to "package dev.latvian.mods.kubejs.item; public class OutputItem { public Object item; public static OutputItem of(Object o){ return new OutputItem(); } }",
                "dev/latvian/mods/kubejs/util/ListJS.java" to "package dev.latvian.mods.kubejs.util; public interface ListJS { static java.util.List<?> orSelf(Object o){ return java.util.List.of(); } }",
            ),
            classpath = listOf(dstForgeJar),
        )
        val jeiMavenDst = catDir.resolve("maven/mezz/jei/jei-1.19.2-forge/11.0.0").createDirectories().resolve("jei-1.19.2-forge-11.0.0.jar")
        Files.copy(jei11Jar, jeiMavenDst)
        val ae2MavenDst = catDir.resolve("maven/appeng/appliedenergistics2-forge/12.9.0").createDirectories().resolve("appliedenergistics2-forge-12.9.0.jar")
        JarOutputStream(Files.newOutputStream(ae2MavenDst)).use { jos ->
            java.util.zip.ZipFile(ae2Jar.toFile()).use { zf ->
                zf.entries().asSequence().forEach { e ->
                    jos.putNextEntry(JarEntry(e.name))
                    zf.getInputStream(e).use { it.copyTo(jos) }
                    jos.closeEntry()
                }
            }
            jos.putNextEntry(JarEntry("META-INF/mods.toml"))
            jos.write("[[mods]]\nmodId=\"ae2\"\nversion=\"12.9.0\"\n".toByteArray(Charsets.UTF_8))
            jos.closeEntry()
        }
        val kjsMavenDst = catDir.resolve("maven/dev/latvian/mods/kubejs-forge/1902.6.0").createDirectories().resolve("kubejs-forge-1902.6.0.jar")
        Files.copy(kjsJar, kjsMavenDst)
        val receiptsDir = catDir.resolve("receipts").createDirectories()
        val jeiReceipt = receiptsDir.resolve("jei.json").apply { writeText("{}") }
        val ae2Receipt = receiptsDir.resolve("ae2.json").apply { writeText("{}") }
        val kjsReceipt = receiptsDir.resolve("kjs.json").apply { writeText("{}") }
        val catalogFile = catDir.resolve("port-catalog.json")
        catalogFile.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "mezz.jei:jei-1.18.2",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "mezz.jei:jei-1.19.2-forge:11.0.0",
                  "repository": "maven",
                  "sha256": "${sha256(jeiMavenDst)}",
                  "upstreamUrl": "https://example.invalid/jei.jar",
                  "sourceRevision": "${sha256(jeiMavenDst)}",
                  "license": "MIT",
                  "packagePrefixes": ["mezz.jei."],
                  "validationReceipt": "receipts/jei.json",
                  "validationReceiptSha256": "${sha256(jeiReceipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                },
                {
                  "sourceModule": "appeng:appliedenergistics2-forge",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "appeng:appliedenergistics2-forge:12.9.0",
                  "repository": "maven",
                  "sha256": "${sha256(ae2MavenDst)}",
                  "upstreamUrl": "https://example.invalid/ae2.jar",
                  "sourceRevision": "${sha256(ae2MavenDst)}",
                  "license": "MIT",
                  "packagePrefixes": ["appeng."],
                  "validationReceipt": "receipts/ae2.json",
                  "validationReceiptSha256": "${sha256(ae2Receipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                },
                {
                  "sourceModule": "dev.latvian.mods:kubejs-forge",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "dev.latvian.mods:kubejs-forge:1902.6.0",
                  "repository": "maven",
                  "sha256": "${sha256(kjsMavenDst)}",
                  "upstreamUrl": "https://example.invalid/kjs.jar",
                  "sourceRevision": "${sha256(kjsMavenDst)}",
                  "license": "MIT",
                  "packagePrefixes": ["dev.latvian.mods.kubejs."],
                  "validationReceipt": "receipts/kjs.json",
                  "validationReceiptSha256": "${sha256(kjsReceipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                }
              ]
            }
            """.trimIndent()
        )

        val modDir = Files.createDirectories(temp.resolve("w3c-sample"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources/META-INF"))
        Files.createDirectories(modDir.resolve("src/generated/resources"))
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/sample/w3c"))
        Files.createDirectories(modDir.resolve("gradle/wrapper"))
        modDir.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            """
            distributionBase = GRADLE_USER_HOME
            distributionUrl = https\://services.gradle.org/distributions/gradle-7.5-bin.zip
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText(
            """
            modId = w3csample
            modName = Sample Kts Mod
            modVersion = 1.0.0
            modBase = com.sample
            modAuthor = Tester
            mcVersion = 1.18.2
            mcVersionRange = [1.18,1.19)
            forgeVersion = 40.1.80
            forgeVersionRange = [40.0,41.0)
            mappingsChannel = parchment
            mappingsVersion = 2022.09.04
            loom.platform = forge
            ae2Version = 11.7.0
            ae2VersionRange = [11.6.2,12.0)
            kubeVersion = 1802.5.5
            kubeVersionRange = [1802.5,1810.0)
            """.trimIndent()
        )
        modDir.resolve("settings.gradle.kts").writeText(
            """
            pluginManagement {
                repositories {
                    maven("https://maven.architectury.dev/")
                    gradlePluginPortal()
                }
            }
            val modName = extra.get("modName").toString().replace(" ", "-")
            val mcVersion: String by extra
            rootProject.name = "${'$'}modName-${'$'}mcVersion"
            """.trimIndent()
        )
        modDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("dev.architectury.loom") version "0.12.0-SNAPSHOT"
                id("com.github.gmazzo.buildconfig") version "3.0.3"
                java
            }
            base {
                version = "${'$'}mcVersion-${'$'}modVersion"
                group = "${'$'}modBase.${'$'}modId"
                archivesName.set(modId)
            }
            dependencies {
                minecraft("com.mojang:minecraft:${'$'}mcVersion")
                forge("net.minecraftforge:forge:${'$'}mcVersion-${'$'}forgeVersion")
                modCompileOnly(modLocalRuntime("appeng:appliedenergistics2-forge:${'$'}ae2Version")!!)
                modCompileOnly(modLocalRuntime("dev.latvian.mods:kubejs-forge:${'$'}kubeVersion")!!)
                modCompileOnlyApi("mezz.jei:jei-${'$'}mcVersion:9.7.0:api")
            }
            buildConfig {
                buildConfigField("String", "MOD_ID", "\"${'$'}modId\"")
                buildConfigField("String", "MOD_VERSION", "\"${'$'}modVersion\"")
                packageName("${'$'}modBase.${'$'}modId")
            }
            """.trimIndent()
        )
        resDir.resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="${'$'}{forgeVersionRange}"
            [[mods]]
            modId="${'$'}{modId}"
            version="${'$'}{modVersion}"
            [[dependencies.${'$'}{modId}]]
            modId="forge"
            mandatory=true
            versionRange="${'$'}{forgeVersionRange}"
            [[dependencies.${'$'}{modId}]]
            modId="ae2"
            mandatory=true
            versionRange="${'$'}{ae2VersionRange}"
            """.trimIndent()
        )
        modDir.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"description":"w3csample","pack_format":8}}""")
        modDir.resolve("src/main/resources/w3csample.mixins.json").writeText(
            """
            {
              "required": true,
              "package": "com.sample.w3c.mixin",
              "compatibilityLevel": "JAVA_16",
              "mixins": ["OrbMixin"],
              "minVersion": "0.8.4"
            }
            """.trimIndent()
        )
        pkgDir.resolve("MachineKind.java").writeText(
            """
            package com.sample.w3c;
            import net.minecraft.core.Registry;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.crafting.RecipeType;
            public enum MachineKind implements RecipeType<Object> {
                PRESS("press");
                MachineKind(String id) {
                    Registry.register(Registry.RECIPE_TYPE, new ResourceLocation("w3csample", id), this);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("BaseCat.java").writeText(
            """
            package com.sample.w3c;
            import mezz.jei.api.recipe.category.IRecipeCategory;
            public abstract class BaseCat implements IRecipeCategory<Object> {}
            """.trimIndent()
        )
        pkgDir.resolve("MidCat.java").writeText(
            """
            package com.sample.w3c;
            import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
            import mezz.jei.api.recipe.IFocusGroup;
            public abstract class MidCat extends BaseCat {
                @Override
                public void setRecipe(IRecipeLayoutBuilder b, Object r, IFocusGroup f) {
                    super.setRecipe(b, r, f);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("LeafCat.java").writeText(
            """
            package com.sample.w3c;
            import net.minecraft.resources.ResourceLocation;
            public class LeafCat extends MidCat {
                @Override public ResourceLocation getUid() { return new ResourceLocation("w3csample", "leaf"); }
                @Override public Class<?> getRecipeClass() { return Object.class; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("Transfer.java").writeText(
            """
            package com.sample.w3c;
            import mezz.jei.api.recipe.transfer.IRecipeTransferInfo;
            public class Transfer implements IRecipeTransferInfo<Object, Object> {
                @Override public Class<Object> getRecipeClass() { return Object.class; }
                @Override public Object getRecipeCategoryUid() { return null; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("AeConsumer.java").writeText(
            """
            package com.sample.w3c;
            import appeng.api.networking.crafting.ICraftingService;
            import appeng.core.AEConfig;
            import appeng.core.definitions.AEBlocks;
            import appeng.datagen.providers.tags.ConventionTags;
            import appeng.integration.modules.jei.throwinginwater.ThrowingInWaterCategory;
            import appeng.integration.modules.jei.throwinginwater.ThrowingInWaterDisplay;
            import appeng.items.misc.CrystalSeedItem;
            import static appeng.init.client.InitItemModelsProperties.GROWTH_PREDICATE_ID;
            public class AeConsumer {
                public Object use(ICraftingService cs, Object stack, Object props, Object grown, Object ings, Object out) {
                    Object b = AEBlocks.QUARTZ_ORE;
                    Object t = ConventionTags.CERTUS_QUARTZ_ORE;
                    boolean g = AEConfig.instance().isInWorldCrystalGrowthEnabled();
                    Object d = new ThrowingInWaterDisplay(ings, out, true);
                    Object r = ThrowingInWaterCategory.RECIPE_TYPE;
                    int ticks = CrystalSeedItem.getGrowthTicks(stack) / CrystalSeedItem.GROWTH_TICKS_REQUIRED;
                    Object seed = new CrystalSeedItem(props, grown);
                    Object id = GROWTH_PREDICATE_ID;
                    return cs.submitJob(b, t, d, g, r);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("mixin/OrbMixin.java").apply { parent.createDirectories() }.writeText(
            """
            package com.sample.w3c.mixin;
            import appeng.entity.AEBaseItemEntity;
            import appeng.entity.SingularityEntity;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.level.Level;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(SingularityEntity.class)
            public class OrbMixin extends AEBaseItemEntity {
                protected OrbMixin(EntityType<? extends AEBaseItemEntity> t, Level l) { super(t, l); }
                @Override
                public void tick() {
                    super.tick();
                    var list = getCheckedEntitiesWithinAABBExcludingEntity(null);
                    var item = getItem();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("KjsPluginImpl.java").writeText(
            """
            package com.sample.w3c;
            import dev.latvian.mods.kubejs.KubeJSPlugin;
            import dev.latvian.mods.kubejs.recipe.RegisterRecipeHandlersEvent;
            public class KjsPluginImpl extends KubeJSPlugin {
                @Override
                public void addRecipes(RegisterRecipeHandlersEvent event) {
                    event.register("w3csample:press", () -> new SampleRecipeJs());
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleRecipeJs.java").writeText(
            """
            package com.sample.w3c;
            import com.google.gson.JsonObject;
            import dev.latvian.mods.kubejs.item.ItemStackJS;
            import dev.latvian.mods.kubejs.item.ingredient.IngredientJS;
            import dev.latvian.mods.kubejs.recipe.RecipeJS;
            import dev.latvian.mods.kubejs.util.ListJS;
            public class SampleRecipeJs extends RecipeJS {
                @Override public void create(ListJS list) {
                    if (list.size() > 0) {
                        outputItems.add(ItemStackJS.of(list.get(0)));
                        inputItems.add(IngredientJS.of(ListJS.orSelf(list.get(0))));
                    }
                }
                @Override public void deserialize() {
                    outputItems.add(parseResultItem(new JsonObject()));
                    inputItems.addAll(parseIngredientItemList(new JsonObject()));
                }
                @Override public void serialize() {
                    if (serializeOutputs || serializeInputs) {
                        Object o = outputItems.get(0).getItemStack();
                        inputItems.stream().map(ing -> ing.getCount());
                    }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("CustomComp.java").writeText(
            """
            package com.sample.w3c;
            import net.minecraft.network.chat.BaseComponent;
            import net.minecraft.network.chat.TranslatableComponent;
            public abstract class CustomComp extends BaseComponent {
                public String keyOf(TranslatableComponent tc) {
                    return tc.getKey();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("GhostTarget.java").writeText(
            """
            package com.sample.w3c;
            import net.minecraft.client.renderer.Rect2i;
            public class GhostTarget {
                private final Rect2i area;
                public GhostTarget(int x, int y) {
                    this.area = new Rect2i(x, y, 16, 16);
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(
            modDir,
            ctx,
            PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx), portCandidates = PortCandidateCatalog.load(catalogFile)),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        assertFalse(Files.exists(modDir.resolve("build.gradle.kts")))
        assertFalse(Files.exists(modDir.resolve("settings.gradle.kts")))
        val groovyBuild = modDir.resolve("build.gradle").readText()
        assertTrue("net.minecraftforge:forge:1.19.2-43.5.0" in groovyBuild, groovyBuild)
        assertTrue("srcDir 'src/generated/resources'" in groovyBuild, groovyBuild)
        assertTrue("org.spongepowered.mixin" in groovyBuild, groovyBuild)
        val settingsAfter = modDir.resolve("settings.gradle").readText()
        assertTrue("rootProject.name = 'Sample-Kts-Mod-1.19.2'" in settingsAfter, settingsAfter)
        val bcAfter = modDir.resolve("src/main/java/com/sample/w3csample/BuildConfig.java").readText()
        assertTrue("public static final String MOD_ID = \"w3csample\";" in bcAfter, bcAfter)
        val propsAfter = modDir.resolve("gradle.properties").readText()
        assertTrue("mappingsVersion = 1.19.2" in propsAfter, propsAfter)
        assertTrue("forgeVersionRange = [43,)" in propsAfter, propsAfter)
        assertTrue("ae2VersionRange = [12.0,)" in propsAfter, propsAfter)
        val wrapperAfter = modDir.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue("distributionUrl=${Forge1182ToForge1192GradleBuildPass.TARGET_GRADLE_DIST}" in wrapperAfter, wrapperAfter)
        assertTrue("distributionSha256Sum=${Forge1182ToForge1192GradleBuildPass.TARGET_GRADLE_SHA}" in wrapperAfter, wrapperAfter)
        val mixinAfter = modDir.resolve("src/main/resources/w3csample.mixins.json").readText()
        assertTrue("\"refmap\": \"w3csample.refmap.json\"" in mixinAfter, mixinAfter)
        assertTrue("\"compatibilityLevel\": \"JAVA_17\"" in mixinAfter, mixinAfter)

        val kindAfter = pkgDir.resolve("MachineKind.java").readText()
        assertTrue("_modporterRegisterRecipeType(" in kindAfter, kindAfter)
        assertTrue("ForgeRegistries.Keys.RECIPE_TYPES" in kindAfter, kindAfter)

        val midAfter = pkgDir.resolve("MidCat.java").readText()
        assertFalse("super.setRecipe(" in midAfter, midAfter)
        val leafAfter = pkgDir.resolve("LeafCat.java").readText()
        assertFalse("@Override" in leafAfter, leafAfter)
        val transferAfter = pkgDir.resolve("Transfer.java").readText()
        assertTrue("getMenuType()" in transferAfter, transferAfter)
        assertEquals(1, Regex("@Override").findAll(transferAfter).count(), transferAfter)

        val aeAfter = pkgDir.resolve("AeConsumer.java").readText()
        assertTrue("AEBlocks.QUARTZ_CLUSTER" in aeAfter, aeAfter)
        assertTrue("ConventionTags.CLUSTERS" in aeAfter, aeAfter)
        assertTrue("boolean g = true;" in aeAfter, aeAfter)
        assertTrue("new TransformRecipe(" in aeAfter, aeAfter)
        assertTrue("TransformCategory.RECIPE_TYPE" in aeAfter, aeAfter)
        assertTrue("new appeng.items.AEBaseItem(" in aeAfter, aeAfter)
        assertTrue("new net.minecraft.resources.ResourceLocation(\"ae2\", \"growth\")" in aeAfter, aeAfter)
        assertTrue(".link()" in aeAfter, aeAfter)

        val orbAfter = pkgDir.resolve("mixin/OrbMixin.java").readText()
        assertTrue("@Mixin(ItemEntity.class)" in orbAfter, orbAfter)
        assertTrue("public abstract class OrbMixin extends Entity" in orbAfter, orbAfter)
        assertTrue("Inject(method = \"tick\"" in orbAfter, orbAfter)
        assertTrue("this.level.getEntities(this, null)" in orbAfter, orbAfter)

        val kjsPluginAfter = pkgDir.resolve("KjsPluginImpl.java").readText()
        assertTrue("registerRecipeSchemas(RegisterRecipeSchemasEvent event)" in kjsPluginAfter, kjsPluginAfter)
        assertTrue("new RecipeSchema(SampleRecipeJs.class, () -> new SampleRecipeJs())" in kjsPluginAfter, kjsPluginAfter)

        val kjsRecipeAfter = pkgDir.resolve("SampleRecipeJs.java").readText()
        assertTrue("public void create(java.util.List<?> list)" in kjsRecipeAfter, kjsRecipeAfter)
        assertTrue("public void deserialize(boolean _merge)" in kjsRecipeAfter, kjsRecipeAfter)
        assertTrue("OutputItem.of(list.get(0))" in kjsRecipeAfter, kjsRecipeAfter)
        assertTrue("InputItem.of(ListJS.orSelf(list.get(0)))" in kjsRecipeAfter, kjsRecipeAfter)
        assertTrue("outputItems.get(0).item" in kjsRecipeAfter, kjsRecipeAfter)
        assertTrue("ing.count" in kjsRecipeAfter, kjsRecipeAfter)

        val compAfter = pkgDir.resolve("CustomComp.java").readText()
        assertTrue("implements Component" in compAfter, compAfter)
        assertTrue("TranslatableContents" in compAfter, compAfter)
        assertTrue("getVisualOrderText()" in compAfter, compAfter)

        val ghostAfter = pkgDir.resolve("GhostTarget.java").readText()
        assertFalse("private final Rect2i area;" in ghostAfter, ghostAfter)
    }

    @Test fun `migrates KubeJS 5 plugin and RecipeJS to KubeJS 6_0 RegisterRecipeTypesEvent`() {
        val sdkDir = temp.resolve("sdk-kjs60").createDirectories()
        val sdkLockPath = buildSyntheticSdkLock(sdkDir.resolve("base-sdk"))
        val ingJar = compileStubJar(
            sdkDir.resolve("ing-src"),
            sdkDir.resolve("ing.jar"),
            mapOf("net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient {}"),
        )
        val kjs60Jar = compileStubJar(
            sdkDir.resolve("kjs60-src"),
            sdkDir.resolve("base-sdk/kubejs-forge-1902.6.0-build.142.jar"),
            mapOf(
                "dev/latvian/mods/kubejs/KubeJSPlugin.java" to "package dev.latvian.mods.kubejs; public class KubeJSPlugin {}",
                "dev/latvian/mods/kubejs/recipe/RecipeArguments.java" to "package dev.latvian.mods.kubejs.recipe; public class RecipeArguments { public int size(){ return 0; } public Object get(int i){ return null; } }",
                "dev/latvian/mods/kubejs/recipe/IngredientMatch.java" to "package dev.latvian.mods.kubejs.recipe; public class IngredientMatch { public boolean contains(Object o){ return false; } }",
                "dev/latvian/mods/kubejs/recipe/ItemInputTransformer.java" to "package dev.latvian.mods.kubejs.recipe; public interface ItemInputTransformer { net.minecraft.world.item.crafting.Ingredient transform(RecipeJS r, IngredientMatch m, net.minecraft.world.item.crafting.Ingredient a, net.minecraft.world.item.crafting.Ingredient b); }",
                "dev/latvian/mods/kubejs/recipe/ItemOutputTransformer.java" to "package dev.latvian.mods.kubejs.recipe; public interface ItemOutputTransformer { net.minecraft.world.item.ItemStack transform(RecipeJS r, IngredientMatch m, net.minecraft.world.item.ItemStack a, net.minecraft.world.item.ItemStack b); }",
                "dev/latvian/mods/kubejs/recipe/RecipeJS.java" to """
                    package dev.latvian.mods.kubejs.recipe;
                    import java.util.List;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.crafting.Ingredient;
                    public abstract class RecipeJS {
                        public boolean serializeOutputs;
                        public boolean serializeInputs;
                        public abstract void create(RecipeArguments args);
                        public abstract void deserialize();
                        public abstract void serialize();
                        public abstract boolean hasInput(IngredientMatch m);
                        public abstract boolean replaceInput(IngredientMatch m, Ingredient w, ItemInputTransformer t);
                        public abstract boolean hasOutput(IngredientMatch m);
                        public abstract boolean replaceOutput(IngredientMatch m, ItemStack w, ItemOutputTransformer t);
                        public ItemStack parseItemOutput(Object o){ return null; }
                        public List<Ingredient> parseItemInputList(Object o){ return null; }
                    }
                """.trimIndent(),
                "dev/latvian/mods/kubejs/recipe/RegisterRecipeTypesEvent.java" to "package dev.latvian.mods.kubejs.recipe; public class RegisterRecipeTypesEvent { public void register(Object id, java.util.function.Supplier<RecipeJS> s){} }",
                "dev/latvian/mods/kubejs/item/ItemStackJS.java" to "package dev.latvian.mods.kubejs.item; public interface ItemStackJS { static net.minecraft.world.item.ItemStack of(Object o){ return null; } }",
                "dev/latvian/mods/kubejs/item/ingredient/IngredientJS.java" to "package dev.latvian.mods.kubejs.item.ingredient; public interface IngredientJS { static net.minecraft.world.item.crafting.Ingredient of(Object o){ return null; } }",
                "dev/latvian/mods/kubejs/item/ingredient/IngredientStack.java" to "package dev.latvian.mods.kubejs.item.ingredient; public interface IngredientStack { net.minecraft.world.item.crafting.Ingredient getIngredient(); int getCount(); }",
                "dev/latvian/mods/kubejs/util/ListJS.java" to "package dev.latvian.mods.kubejs.util; public interface ListJS { static java.util.List<?> orSelf(Object o){ return java.util.List.of(); } }",
            ),
            classpath = listOf(sdkLockPath.parent.resolve("forge-1.19.2.jar"), ingJar),
        )
        val sdkLockObj = sdkLockPath.readText()
        val kjs60Relative = sdkDir.resolve("base-sdk").relativize(kjs60Jar).toString().replace("\\", "/")
        sdkLockPath.writeText(
            sdkLockObj.replace(
                "\"targetClasspath\": []",
                "\"targetClasspath\": [{\"path\": \"$kjs60Relative\", \"sha256\": \"${sha256(kjs60Jar)}\"}]"
            )
        )
        val kjs60CatRoot = Files.createDirectories(temp.resolve("cat-kjs60"))
        val receiptsDir = Files.createDirectories(kjs60CatRoot.resolve("receipts"))
        val kjsDest = kjs60CatRoot.resolve("maven/dev/latvian/mods/kubejs-forge/1902.6.0-build.142/kubejs-forge-1902.6.0-build.142.jar")
        Files.createDirectories(kjsDest.parent)
        Files.copy(kjs60Jar, kjsDest)
        val kjsReceipt = receiptsDir.resolve("kjs60.json")
        kjsReceipt.writeText("""{"schema":"test"}""")
        val catalogFile = kjs60CatRoot.resolve("port-catalog.json")
        catalogFile.writeText(
            """
            {
              "schemaVersion": 1,
              "candidates": [
                {
                  "sourceModule": "dev.latvian.mods:kubejs-forge",
                  "targetPlatform": "forge@1.19.2",
                  "coordinate": "dev.latvian.mods:kubejs-forge:1902.6.0-build.142",
                  "repository": "maven",
                  "sha256": "${sha256(kjsDest)}",
                  "upstreamUrl": "https://example.com/kubejs-forge-1902.6.0-build.142.jar",
                  "sourceRevision": "${sha256(kjsDest)}",
                  "license": "LGPL-3.0",
                  "packagePrefixes": ["dev.latvian.mods.kubejs."],
                  "validationReceipt": "receipts/kjs60.json",
                  "validationReceiptSha256": "${sha256(kjsReceipt)}",
                  "producer": "ModPorter",
                  "transitive": false
                }
              ]
            }
            """.trimIndent()
        )
        val modDir = Files.createDirectories(temp.resolve("kjs60-mod"))
        Files.createDirectories(modDir.resolve("src/main/resources/META-INF"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.2.0'
                implementation fg.deobf('dev.latvian.mods:kubejs-forge:1802.5.5-build.546')
            }
            """.trimIndent()
        )
        modDir.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[40,)\"\n[[mods]]\nmodId=\"kjs60mod\"\nversion=\"1.0.0\"\n")
        modDir.resolve("src/main/resources/pack.mcmeta").writeText("{\"pack\":{\"description\":\"kjs60\",\"pack_format\":9}}")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/sample/kjs60mod"))
        pkgDir.resolve("SamplePlugin.java").writeText(
            """
            package com.sample.kjs60mod;
            import dev.latvian.mods.kubejs.KubeJSPlugin;
            import dev.latvian.mods.kubejs.recipe.RegisterRecipeHandlersEvent;
            public class SamplePlugin extends KubeJSPlugin {
                @Override
                public void addRecipes(RegisterRecipeHandlersEvent event) {
                    event.register("a", () -> new SampleRecipe());
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleRecipe.java").writeText(
            """
            package com.sample.kjs60mod;
            import dev.latvian.mods.kubejs.item.ItemStackJS;
            import dev.latvian.mods.kubejs.item.ingredient.IngredientJS;
            import dev.latvian.mods.kubejs.recipe.RecipeJS;
            import dev.latvian.mods.kubejs.util.ListJS;
            public class SampleRecipe extends RecipeJS {
                @Override
                public void create(ListJS list) {
                    outputItems.add(ItemStackJS.of(list.get(0)));
                    for (var o : ListJS.orSelf(list.get(1))) {
                        inputItems.add(IngredientJS.of(o));
                    }
                }
                @Override
                public void deserialize() {
                    outputItems.add(parseResultItem(null));
                    inputItems.addAll(parseIngredientItemList(null));
                }
                @Override
                public void serialize() {
                    if (serializeOutputs || serializeInputs) {
                        Object out = outputItems.get(0).getItemStack();
                        inputItems.stream().map(ing -> {
                            var i = ing.createVanillaIngredient();
                            var c = ing.getCount();
                            return i.toString() + c;
                        }).toList();
                    }
                }
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLockPath, ctx)
        val result = MigrationEngine.run(
            modDir,
            ctx,
            PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = PortCandidateCatalog.load(catalogFile)),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val pluginAfter = pkgDir.resolve("SamplePlugin.java").readText()
        assertTrue("registerRecipeTypes(RegisterRecipeTypesEvent event)" in pluginAfter, pluginAfter)
        assertFalse("RegisterRecipeSchemasEvent" in pluginAfter, pluginAfter)
        assertTrue("event.register(\"a\", () -> new SampleRecipe());" in pluginAfter, pluginAfter)

        val recipeAfter = pkgDir.resolve("SampleRecipe.java").readText()
        assertTrue("public void create(RecipeArguments list)" in recipeAfter, recipeAfter)
        assertTrue("public void deserialize()" in recipeAfter, recipeAfter)
        assertTrue("ItemStackJS.of(list.get(0))" in recipeAfter, recipeAfter)
        assertTrue("IngredientJS.of(o)" in recipeAfter, recipeAfter)
        assertTrue("ListJS.orSelf(list.get(1))" in recipeAfter, recipeAfter)
        assertTrue("List<net.minecraft.world.item.ItemStack> outputItems" in recipeAfter, recipeAfter)
        assertTrue("List<net.minecraft.world.item.crafting.Ingredient> inputItems" in recipeAfter, recipeAfter)
        assertFalse("boolean serializeOutputs" in recipeAfter, recipeAfter)
        assertFalse("boolean serializeInputs" in recipeAfter, recipeAfter)
        assertTrue("return this.parseItemOutput(_el);" in recipeAfter, recipeAfter)
        assertTrue("return this.parseItemInputList(_el);" in recipeAfter, recipeAfter)
        assertTrue("Object out = outputItems.get(0);" in recipeAfter, recipeAfter)
        assertTrue("IngredientStack" in recipeAfter, recipeAfter)
        assertTrue(".getIngredient()" in recipeAfter, recipeAfter)
        assertTrue(".getCount()" in recipeAfter, recipeAfter)
        assertTrue("public boolean hasInput(" in recipeAfter, recipeAfter)
        assertTrue("public boolean replaceInput(" in recipeAfter, recipeAfter)
        assertTrue("public boolean hasOutput(" in recipeAfter, recipeAfter)
        assertTrue("public boolean replaceOutput(" in recipeAfter, recipeAfter)
    }

    @Test fun `wave4 migrates Entity getBrightness, ForgeModelBakery, BakedModel getQuads RandomSource, ItemBlockRenderTypes canRenderInLayer, and typed MissingMappingsEvent`() {
        val sdkDir = temp.resolve("sdk-w4").createDirectories()
        val srcJar = compileStubJar(
            sdkDir.resolve("src-1.18.2"),
            sdkDir.resolve("forge-1.18.2.jar"),
            mapOf(
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public float getBrightness(){ return 0f; } }",
                "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends Entity {}",
                "net/minecraft/world/entity/ai/goal/Goal.java" to "package net.minecraft.world.entity.ai.goal; public abstract class Goal {}",
                "net/minecraft/world/entity/ai/goal/target/TargetGoal.java" to "package net.minecraft.world.entity.ai.goal.target; import net.minecraft.world.entity.Mob; public abstract class TargetGoal extends net.minecraft.world.entity.ai.goal.Goal { protected final Mob mob; public TargetGoal(Mob m){ this.mob = m; } }",
                "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
                "net/minecraft/world/level/material/FluidState.java" to "package net.minecraft.world.level.material; public class FluidState {}",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
                "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType {}",
                "net/minecraft/client/renderer/ItemBlockRenderTypes.java" to "package net.minecraft.client.renderer; public class ItemBlockRenderTypes { public static boolean canRenderInLayer(net.minecraft.world.level.block.state.BlockState s, RenderType r){ return true; } public static boolean canRenderInLayer(net.minecraft.world.level.material.FluidState s, RenderType r){ return true; } }",
                "net/minecraft/client/renderer/block/model/BakedQuad.java" to "package net.minecraft.client.renderer.block.model; public class BakedQuad {}",
                "net/minecraft/client/resources/model/BakedModel.java" to "package net.minecraft.client.resources.model; public interface BakedModel {}",
                "net/minecraftforge/client/model/data/IModelData.java" to "package net.minecraftforge.client.model.data; public interface IModelData {}",
                "net/minecraftforge/client/model/BakedModelWrapper.java" to "package net.minecraftforge.client.model; import java.util.*; import net.minecraft.core.Direction; import net.minecraft.world.level.block.state.BlockState; import net.minecraft.client.renderer.block.model.BakedQuad; import net.minecraft.client.resources.model.BakedModel; import net.minecraftforge.client.model.data.IModelData; public abstract class BakedModelWrapper<T extends BakedModel> implements BakedModel { protected final T originalModel; public BakedModelWrapper(T m){ this.originalModel = m; } public List<BakedQuad> getQuads(BlockState s, Direction d, Random r, IModelData data){ return List.of(); } }",
                "net/minecraftforge/client/event/ModelRegistryEvent.java" to "package net.minecraftforge.client.event; public class ModelRegistryEvent {}",
                "net/minecraftforge/client/model/ForgeModelBakery.java" to "package net.minecraftforge.client.model; public class ForgeModelBakery { public static void addSpecialModel(net.minecraft.resources.ResourceLocation rl){} }",
                "net/minecraftforge/event/RegistryEvent.java" to "package net.minecraftforge.event; public class RegistryEvent { public static class MissingMappings<T> { public static class Mapping<T> { public final net.minecraft.resources.ResourceLocation key = null; public void remap(T t){} } public void setModContainer(Object c){} public java.util.List<Mapping<T>> getMappings(String modid){ return java.util.List.of(); } } }",
            ),
        )
        val dstJar = compileStubJar(
            sdkDir.resolve("dst-1.19.2"),
            sdkDir.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource {}",
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
                "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public float getLightLevelDependentMagicValue(){ return 0f; } }",
                "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends Entity {}",
                "net/minecraft/world/entity/ai/goal/Goal.java" to "package net.minecraft.world.entity.ai.goal; public abstract class Goal {}",
                "net/minecraft/world/entity/ai/goal/target/TargetGoal.java" to "package net.minecraft.world.entity.ai.goal.target; import net.minecraft.world.entity.Mob; public abstract class TargetGoal extends net.minecraft.world.entity.ai.goal.Goal { protected final Mob mob; public TargetGoal(Mob m){ this.mob = m; } }",
                "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
                "net/minecraft/world/level/material/FluidState.java" to "package net.minecraft.world.level.material; public class FluidState {}",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
                "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType {}",
                "net/minecraftforge/client/ChunkRenderTypeSet.java" to "package net.minecraftforge.client; public class ChunkRenderTypeSet { public boolean contains(net.minecraft.client.renderer.RenderType r){ return true; } }",
                "net/minecraft/client/renderer/ItemBlockRenderTypes.java" to "package net.minecraft.client.renderer; public class ItemBlockRenderTypes { public static net.minecraftforge.client.ChunkRenderTypeSet getRenderLayers(net.minecraft.world.level.block.state.BlockState s){ return null; } public static RenderType getRenderLayer(net.minecraft.world.level.material.FluidState s){ return null; } }",
                "net/minecraft/client/renderer/block/model/BakedQuad.java" to "package net.minecraft.client.renderer.block.model; public class BakedQuad {}",
                "net/minecraft/client/resources/model/BakedModel.java" to "package net.minecraft.client.resources.model; import java.util.*; import net.minecraft.core.Direction; import net.minecraft.util.RandomSource; import net.minecraft.world.level.block.state.BlockState; import net.minecraft.client.renderer.RenderType; import net.minecraft.client.renderer.block.model.BakedQuad; import net.minecraftforge.client.model.data.ModelData; public interface BakedModel { default List<BakedQuad> getQuads(BlockState s, Direction d, RandomSource r, ModelData data, RenderType rt){ return List.of(); } }",
                "net/minecraftforge/client/model/data/ModelData.java" to "package net.minecraftforge.client.model.data; public class ModelData {}",
                "net/minecraftforge/client/model/BakedModelWrapper.java" to "package net.minecraftforge.client.model; import java.util.*; import net.minecraft.core.Direction; import net.minecraft.util.RandomSource; import net.minecraft.world.level.block.state.BlockState; import net.minecraft.client.renderer.RenderType; import net.minecraft.client.renderer.block.model.BakedQuad; import net.minecraft.client.resources.model.BakedModel; import net.minecraftforge.client.model.data.ModelData; public abstract class BakedModelWrapper<T extends BakedModel> implements BakedModel { protected final T originalModel; public BakedModelWrapper(T m){ this.originalModel = m; } public List<BakedQuad> getQuads(BlockState s, Direction d, RandomSource r, ModelData data, RenderType rt){ return List.of(); } }",
                "net/minecraftforge/client/event/ModelEvent.java" to "package net.minecraftforge.client.event; public class ModelEvent { public static class RegisterAdditional extends ModelEvent { public void register(net.minecraft.resources.ResourceLocation rl){} } }",
                "net/minecraftforge/registries/ForgeRegistries.java" to "package net.minecraftforge.registries; public class ForgeRegistries { public static class Keys { public static final net.minecraft.resources.ResourceKey<Object> BLOCKS = null; public static final net.minecraft.resources.ResourceKey<Object> ITEMS = null; } }",
                "net/minecraftforge/registries/MissingMappingsEvent.java" to "package net.minecraftforge.registries; public class MissingMappingsEvent { public static class Mapping<T> { public net.minecraft.resources.ResourceLocation getKey(){ return null; } public void remap(T t){} } public net.minecraft.resources.ResourceKey<?> getKey(){ return null; } public <T> java.util.List<Mapping<T>> getMappings(net.minecraft.resources.ResourceKey<?> k, String modid){ return java.util.List.of(); } }",
            ),
        )
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.18.2-to-forge-1.19.2",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        val modDir = Files.createDirectories(temp.resolve("w4-mod"))
        Files.createDirectories(modDir.resolve("src/main/resources/META-INF"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        modDir.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[40,)\"\n[[mods]]\nmodId=\"w4mod\"\nversion=\"1.0.0\"\n")
        modDir.resolve("src/main/resources/pack.mcmeta").writeText("{\"pack\":{\"description\":\"w4\",\"pack_format\":9}}")
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/sample/w4mod"))
        pkgDir.resolve("CustomGoal.java").writeText(
            """
            package com.sample.w4mod;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.ai.goal.target.TargetGoal;
            public class CustomGoal extends TargetGoal {
                public CustomGoal(Mob m) { super(m); }
                public boolean check() { return this.mob.getBrightness() < 0.5F; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("ClientEvents.java").writeText(
            """
            package com.sample.w4mod;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.client.event.ModelRegistryEvent;
            import net.minecraftforge.client.model.ForgeModelBakery;
            public class ClientEvents {
                public static void onModelRegistry(ModelRegistryEvent e) {
                    ForgeModelBakery.addSpecialModel(new ResourceLocation("w4mod", "extra"));
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("CustomBakedModel.java").writeText(
            """
            package com.sample.w4mod;
            import java.util.*;
            import net.minecraft.core.Direction;
            import net.minecraft.client.renderer.ItemBlockRenderTypes;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.block.model.BakedQuad;
            import net.minecraft.client.resources.model.BakedModel;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.FluidState;
            import net.minecraftforge.client.model.BakedModelWrapper;
            import net.minecraftforge.client.model.data.IModelData;
            public class CustomBakedModel extends BakedModelWrapper<BakedModel> {
                public CustomBakedModel(BakedModel m) { super(m); }
                @Override
                public List<BakedQuad> getQuads(BlockState s, Direction side, Random rand, IModelData data) {
                    RenderType rt = null;
                    FluidState fs = null;
                    if (ItemBlockRenderTypes.canRenderInLayer(s, rt) && ItemBlockRenderTypes.canRenderInLayer(fs, rt)) {
                        return originalModel.getQuads(s, side, rand, data);
                    }
                    return List.of();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("RemapSample.java").writeText(
            """
            package com.sample.w4mod;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.fml.ModList;
            public class RemapSample {
                public static void onBlocks(RegistryEvent.MissingMappings<Block> e) {
                    ModList.get().getModContainerById("w4mod").ifPresent(e::setModContainer);
                    e.getMappings("w4mod").forEach(m -> {
                        if (m.key.getPath().equals("old_block")) { m.remap(null); }
                    });
                }
                public static void onItems(RegistryEvent.MissingMappings<Item> e) {
                    ModList.get().getModContainerById("w4mod").ifPresent(e::setModContainer);
                    e.getMappings("w4mod").forEach(m -> {
                        if (m.key.getPath().equals("old_item")) { m.remap(null); }
                    });
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx)), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val goalAfter = pkgDir.resolve("CustomGoal.java").readText()
        assertTrue("this.mob.getLightLevelDependentMagicValue()" in goalAfter, goalAfter)
        assertFalse("getBrightness" in goalAfter, goalAfter)

        val clientAfter = pkgDir.resolve("ClientEvents.java").readText()
        assertTrue("e.register(new ResourceLocation(\"w4mod\", \"extra\"))" in clientAfter, clientAfter)
        assertFalse("ForgeModelBakery" in clientAfter, clientAfter)

        val modelAfter = pkgDir.resolve("CustomBakedModel.java").readText()
        assertTrue("getQuads(BlockState s, Direction side, RandomSource rand, ModelData data, RenderType renderType)" in modelAfter, modelAfter)
        assertTrue("ItemBlockRenderTypes.getRenderLayers(s).contains(rt)" in modelAfter, modelAfter)
        assertTrue("ItemBlockRenderTypes.getRenderLayer(fs) == rt" in modelAfter, modelAfter)
        assertFalse("canRenderInLayer" in modelAfter, modelAfter)
        assertTrue("originalModel.getQuads(s, side, rand, data, null)" in modelAfter, modelAfter)

        val remapAfter = pkgDir.resolve("RemapSample.java").readText()
        assertFalse("setModContainer" in remapAfter, remapAfter)
        assertFalse("import net.minecraftforge.fml.ModList;" in remapAfter, remapAfter)
        assertTrue("e.getMappings(ForgeRegistries.Keys.BLOCKS, \"w4mod\")" in remapAfter, remapAfter)
        assertTrue("e.getMappings(ForgeRegistries.Keys.ITEMS, \"w4mod\")" in remapAfter, remapAfter)
        assertTrue("m.getKey().getPath()" in remapAfter, remapAfter)
        assertFalse("m.key" in remapAfter, remapAfter)
    }

    private fun buildRichComponentSdkLock(dir: Path): Triple<Path, Path, Path> {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.18.2"),
            dir.resolve("forge-1.18.2.jar"),
            mapOf(
                "net/minecraft/network/chat/Component.java" to """
                    package net.minecraft.network.chat;
                    public interface Component {
                        String getString();
                    }
                """.trimIndent(),
                "net/minecraft/network/chat/MutableComponent.java" to """
                    package net.minecraft.network.chat;
                    public interface MutableComponent extends Component {}
                """.trimIndent(),
                "net/minecraft/network/chat/BaseComponent.java" to """
                    package net.minecraft.network.chat;
                    public abstract class BaseComponent implements MutableComponent {
                        @Override public String getString() { return ""; }
                    }
                """.trimIndent(),
                "net/minecraft/network/chat/TextComponent.java" to """
                    package net.minecraft.network.chat;
                    public class TextComponent extends BaseComponent {
                        public static final Component EMPTY = new TextComponent("");
                        private final String text;
                        public TextComponent(String text) { this.text = text; }
                        public String getText() { return this.text; }
                        @Override public String getString() { return this.text; }
                    }
                """.trimIndent(),
                "net/minecraft/network/chat/TranslatableComponent.java" to """
                    package net.minecraft.network.chat;
                    public class TranslatableComponent extends BaseComponent {
                        private final String key;
                        public TranslatableComponent(String key, Object... args) { this.key = key; }
                        public String getKey() { return this.key; }
                        @Override public String getString() { return this.key; }
                    }
                """.trimIndent(),
                "net/minecraft/util/RandomSource.java" to """
                    package net.minecraft.util;
                    public interface RandomSource {
                        float nextFloat();
                    }
                """.trimIndent(),
                "net/minecraft/world/level/levelgen/WorldgenRandom.java" to """
                    package net.minecraft.world.level.levelgen;
                    public class WorldgenRandom {}
                """.trimIndent(),
            ),
        )
        val dstJar = compileStubJar(
            dir.resolve("dst-1.19.2"),
            dir.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/network/chat/ComponentContents.java" to """
                    package net.minecraft.network.chat;
                    public interface ComponentContents {
                        ComponentContents EMPTY = new ComponentContents() {};
                    }
                """.trimIndent(),
                "net/minecraft/network/chat/contents/LiteralContents.java" to """
                    package net.minecraft.network.chat.contents;
                    import net.minecraft.network.chat.ComponentContents;
                    public record LiteralContents(String text) implements ComponentContents {}
                """.trimIndent(),
                "net/minecraft/network/chat/contents/TranslatableContents.java" to """
                    package net.minecraft.network.chat.contents;
                    import net.minecraft.network.chat.ComponentContents;
                    public class TranslatableContents implements ComponentContents {
                        private final String key;
                        public TranslatableContents(String key, Object... args) { this.key = key; }
                        public String getKey() { return this.key; }
                    }
                """.trimIndent(),
                "net/minecraft/network/chat/Component.java" to """
                    package net.minecraft.network.chat;
                    import net.minecraft.network.chat.contents.LiteralContents;
                    import net.minecraft.network.chat.contents.TranslatableContents;
                    public interface Component {
                        ComponentContents getContents();
                        String getString();
                        static MutableComponent empty() { return literal(""); }
                        static MutableComponent literal(String text) { return new MutableComponentImpl(new LiteralContents(text), text); }
                        static MutableComponent translatable(String key, Object... args) { return new MutableComponentImpl(new TranslatableContents(key, args), key); }
                        final class MutableComponentImpl implements MutableComponent {
                            private final ComponentContents contents;
                            private final String text;
                            MutableComponentImpl(ComponentContents contents, String text) { this.contents = contents; this.text = text; }
                            @Override public ComponentContents getContents() { return this.contents; }
                            @Override public String getString() { return this.text; }
                        }
                    }
                """.trimIndent(),
                "net/minecraft/network/chat/MutableComponent.java" to """
                    package net.minecraft.network.chat;
                    public interface MutableComponent extends Component {}
                """.trimIndent(),
                "net/minecraft/util/RandomSource.java" to """
                    package net.minecraft.util;
                    public interface RandomSource {
                        float nextFloat();
                    }
                """.trimIndent(),
                "net/minecraft/world/level/levelgen/WorldgenRandom.java" to """
                    package net.minecraft.world.level.levelgen;
                    public class WorldgenRandom {}
                """.trimIndent(),
            ),
        )
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.18.2-to-forge-1.19.2",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        return Triple(lock, srcJar, dstJar)
    }

    private fun javac17Compile(javaFiles: List<Path>, classpath: String, outDir: Path): Pair<Boolean, String> {
        outDir.createDirectories()
        val javac = ToolProvider.getSystemJavaCompiler()
        val err = java.io.StringWriter()
        val fm = javac.getStandardFileManager(null, java.util.Locale.ROOT, java.nio.charset.StandardCharsets.UTF_8)
        val units = fm.getJavaFileObjectsFromPaths(javaFiles)
        val opts = listOf("--release", "17", "-proc:none", "-cp", classpath, "-d", outDir.toString())
        val ok = javac.getTask(err, fm, null, opts, null, units).call()
        fm.close()
        return ok to err.toString()
    }

    @Test fun `preserves user TextComponent and TranslatableComponent symbols without short-name false matches`() {
        val (sdkLock, srcJar, dstJar) = buildRichComponentSdkLock(temp.resolve("sdk-own"))
        val modDir = temp.resolve("own-mod").createDirectories()
        val pkgDir = modDir.resolve("src/main/java/com/example/own").createDirectories()

        pkgDir.resolve("OwnText.java").writeText(
            """
            package com.example.own;
            public class OwnText {
                public static class TextComponent {
                    public static final TextComponent EMPTY = new TextComponent("empty");
                    private final String value;
                    public TextComponent(String value) { this.value = value; }
                    public String getText() { return this.value; }
                }
                public static String sample() {
                    return TextComponent.EMPTY.getText();
                }
                public static String mcText() {
                    return new net.minecraft.network.chat.TextComponent("mc").getText();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("OwnTextWithImport.java").writeText(
            """
            package com.example.own;
            import net.minecraft.network.chat.TextComponent;
            public class OwnTextWithImport {
                public static class TextComponent {
                    public static final TextComponent EMPTY = new TextComponent("local");
                    private final String value;
                    public TextComponent(String value) { this.value = value; }
                    public String getText() { return this.value; }
                }
                public static String sample() {
                    return TextComponent.EMPTY.getText();
                }
                public static String mcText() {
                    return new net.minecraft.network.chat.TextComponent("mc2").getText();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("OwnTextWildcard.java").writeText(
            """
            package com.example.own;
            import net.minecraft.network.chat.*;
            public class OwnTextWildcard {
                public static class TextComponent {
                    public static final TextComponent EMPTY = new TextComponent("wild");
                    private final String value;
                    public TextComponent(String value) { this.value = value; }
                    public String getText() { return this.value; }
                }
                public static class TranslatableComponent {
                    public String getKey() { return "user.key"; }
                }
                public static class RandomSource {
                    public float nextFloat(float bound) { return bound; }
                }
                public static String sample() {
                    return TextComponent.EMPTY.getText() + ":" + new TranslatableComponent().getKey() + ":" + new RandomSource().nextFloat(2.0f);
                }
                public static String mcText() {
                    return new net.minecraft.network.chat.TextComponent("mc3").getText();
                }
            }
            """.trimIndent()
        )

        val srcFiles = listOf("OwnText.java", "OwnTextWithImport.java", "OwnTextWildcard.java").map { pkgDir.resolve(it) }
        val (srcOk, srcErr) = javac17Compile(srcFiles, srcJar.toString(), temp.resolve("cls-own-src"))
        assertTrue(srcOk, srcErr)

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx)), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val (dstOk, dstErr) = javac17Compile(srcFiles, dstJar.toString(), temp.resolve("cls-own-dst"))
        assertTrue(dstOk, dstErr)

        val ownAfter = pkgDir.resolve("OwnText.java").readText()
        assertTrue("TextComponent.EMPTY.getText()" in ownAfter, ownAfter)
        assertTrue("Component.literal(\"mc\").getString()" in ownAfter, ownAfter)

        val impAfter = pkgDir.resolve("OwnTextWithImport.java").readText()
        assertFalse("import net.minecraft.network.chat.TextComponent;" in impAfter, impAfter)
        assertTrue("TextComponent.EMPTY.getText()" in impAfter, impAfter)
        assertTrue("Component.literal(\"mc2\").getString()" in impAfter, impAfter)

        val wildAfter = pkgDir.resolve("OwnTextWildcard.java").readText()
        assertTrue("TextComponent.EMPTY.getText()" in wildAfter, wildAfter)
        assertTrue("new TranslatableComponent().getKey()" in wildAfter, wildAfter)
        assertTrue("new RandomSource().nextFloat(2.0f)" in wildAfter, wildAfter)
        assertTrue("Component.literal(\"mc3\").getString()" in wildAfter, wildAfter)
    }

    @Test fun `eliminates shadowing when nested, imported, or local Component or MutableComponent exists`() {
        val (sdkLock, srcJar, dstJar) = buildRichComponentSdkLock(temp.resolve("sdk-shadow"))
        val modDir = temp.resolve("shadow-mod").createDirectories()
        val pkgDir = modDir.resolve("src/main/java/com/example/shadow").createDirectories()

        pkgDir.resolve("ShadowedComponent.java").writeText(
            """
            package com.example.shadow;
            import java.util.function.Function;
            import net.minecraft.network.chat.TextComponent;
            public class ShadowedComponent {
                public static class Component {}
                public static class MutableComponent {}
                public static net.minecraft.network.chat.Component welcome() {
                    return new TextComponent("welcome");
                }
                public static net.minecraft.network.chat.Component empty() {
                    return TextComponent.EMPTY;
                }
                public static net.minecraft.network.chat.Component emptyCtor() {
                    return new TextComponent("");
                }
                public static Function<String, net.minecraft.network.chat.MutableComponent> ctorRef() {
                    return TextComponent::new;
                }
                public static TextComponent typedParam(TextComponent in) {
                    return in;
                }
                public static Component ownComp() { return new Component(); }
                public static MutableComponent ownMut() { return new MutableComponent(); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("AwtConflict.java").writeText(
            """
            package com.example.shadow;
            import java.awt.Component;
            import net.minecraft.network.chat.TextComponent;
            public class AwtConflict {
                public static Component awt(Component c) { return c; }
                public static net.minecraft.network.chat.Component chat() {
                    return new TextComponent("chat");
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("LocalVarShadow.java").writeText(
            """
            package com.example.shadow;
            import net.minecraft.network.chat.TextComponent;
            public class LocalVarShadow {
                public static net.minecraft.network.chat.Component build() {
                    int Component = 1;
                    return Component == 1 ? new TextComponent("one") : TextComponent.EMPTY;
                }
            }
            """.trimIndent()
        )

        val srcFiles = listOf("ShadowedComponent.java", "AwtConflict.java", "LocalVarShadow.java").map { pkgDir.resolve(it) }
        val (srcOk, srcErr) = javac17Compile(srcFiles, srcJar.toString(), temp.resolve("cls-sh-src"))
        assertTrue(srcOk, srcErr)

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx)), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val (dstOk, dstErr) = javac17Compile(srcFiles, dstJar.toString(), temp.resolve("cls-sh-dst"))
        assertTrue(dstOk, dstErr)

        val shAfter = pkgDir.resolve("ShadowedComponent.java").readText()
        assertTrue("net.minecraft.network.chat.Component.literal(\"welcome\")" in shAfter, shAfter)
        assertTrue("net.minecraft.network.chat.Component.empty()" in shAfter, shAfter)
        assertTrue("net.minecraft.network.chat.Component::literal" in shAfter, shAfter)
        assertTrue("net.minecraft.network.chat.MutableComponent typedParam(net.minecraft.network.chat.MutableComponent in)" in shAfter, shAfter)
        assertFalse("return Component.literal(" in shAfter, shAfter)
        assertFalse("return Component.empty(" in shAfter, shAfter)

        val awtAfter = pkgDir.resolve("AwtConflict.java").readText()
        assertTrue("import java.awt.Component;" in awtAfter, awtAfter)
        assertTrue("net.minecraft.network.chat.Component.literal(\"chat\")" in awtAfter, awtAfter)

        val localAfter = pkgDir.resolve("LocalVarShadow.java").readText()
        assertTrue("net.minecraft.network.chat.Component.literal(\"one\")" in localAfter, localAfter)
        assertTrue("net.minecraft.network.chat.Component.empty()" in localAfter, localAfter)
    }

    @Test fun `rewrites TranslatableComponent getKey with strict single evaluation and preserved order`() {
        val (sdkLock, srcJar, dstJar) = buildRichComponentSdkLock(temp.resolve("sdk-single"))
        val modDir = temp.resolve("single-mod").createDirectories()
        val pkgDir = modDir.resolve("src/main/java/com/example/single").createDirectories()

        pkgDir.resolve("SingleEvalKey.java").writeText(
            """
            package com.example.single;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.network.chat.TranslatableComponent;
            public class SingleEvalKey {
                public static int calls = 0;
                public static List<String> trace = new ArrayList<>();
                static TranslatableComponent next() {
                    calls++;
                    trace.add("next");
                    return new TranslatableComponent("sample.key");
                }
                static String tag(String s) {
                    trace.add(s);
                    return s;
                }
                public static String key() {
                    return next().getKey();
                }
                public static String ordered() {
                    return tag("before") + ":" + next().getKey() + ":" + tag("after");
                }
                public static String fromLocal(TranslatableComponent tc) {
                    return tc.getKey();
                }
            }
            """.trimIndent()
        )

        val srcFiles = listOf(pkgDir.resolve("SingleEvalKey.java"))
        val (srcOk, srcErr) = javac17Compile(srcFiles, srcJar.toString(), temp.resolve("cls-se-src"))
        assertTrue(srcOk, srcErr)

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx)), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val dstClasses = temp.resolve("cls-se-dst")
        val (dstOk, dstErr) = javac17Compile(srcFiles, dstJar.toString(), dstClasses)
        assertTrue(dstOk, dstErr)

        val after = pkgDir.resolve("SingleEvalKey.java").readText()
        assertEquals(2, Regex("""_modporterComponentKey\(next\(\)\)""").findAll(after).count(), after)
        assertEquals(2, Regex("""\bnext\(\)""").findAll(after.substringAfter("public static String key()")).count(), after)

        // Execute compiled 1.19.2 class to verify exact runtime single evaluation and order preservation
        val driverDir = temp.resolve("driver").createDirectories()
        val driverFile = driverDir.resolve("Driver.java")
        driverFile.writeText(
            """
            import com.example.single.SingleEvalKey;
            import java.util.List;
            public class Driver {
                public static void main(String[] args) {
                    String k = SingleEvalKey.key();
                    if (!"sample.key".equals(k)) throw new AssertionError("key=" + k);
                    if (SingleEvalKey.calls != 1) throw new AssertionError("calls after key=" + SingleEvalKey.calls);
                    SingleEvalKey.trace.clear();
                    String ord = SingleEvalKey.ordered();
                    if (!"before:sample.key:after".equals(ord)) throw new AssertionError("ordered=" + ord);
                    if (SingleEvalKey.calls != 2) throw new AssertionError("calls after ordered=" + SingleEvalKey.calls);
                    if (!List.of("before", "next", "after").equals(SingleEvalKey.trace)) throw new AssertionError("trace=" + SingleEvalKey.trace);
                }
            }
            """.trimIndent()
        )
        val driverOut = driverDir.resolve("out")
        val sep = java.io.File.pathSeparator
        val (drvOk, drvErr) = javac17Compile(
            listOf(driverFile),
            "$dstClasses$sep$dstJar",
            driverOut,
        )
        assertTrue(drvOk, drvErr)
        val javaHome = Path.of(System.getProperty("java.home"))
        val javaExe = javaHome.resolve("bin").resolve(if (System.getProperty("os.name").lowercase().contains("win")) "java.exe" else "java")
        val runProc = ProcessBuilder(
            javaExe.toString(), "-cp", "$driverOut$sep$dstClasses$sep$dstJar", "Driver",
        ).redirectErrorStream(true).start()
        val runOut = runProc.inputStream.bufferedReader().readText()
        assertEquals(0, runProc.waitFor(), runOut)
    }

    @Test fun `explicitly refuses unprovable TranslatableComponent super getKey rewrite`() {
        val (sdkLock, srcJar, _) = buildRichComponentSdkLock(temp.resolve("sdk-refuse"))
        val modDir = temp.resolve("refuse-mod").createDirectories()
        val pkgDir = modDir.resolve("src/main/java/com/example/refuse").createDirectories()
        val srcFile = pkgDir.resolve("SuperGetKey.java")
        srcFile.writeText(
            """
            package com.example.refuse;
            import net.minecraft.network.chat.TranslatableComponent;
            public class SuperGetKey extends TranslatableComponent {
                public SuperGetKey(String key) { super(key); }
                @Override public String getKey() {
                    return super.getKey();
                }
            }
            """.trimIndent()
        )
        val (srcOk, srcErr) = javac17Compile(listOf(srcFile), srcJar.toString(), temp.resolve("cls-ref-src"))
        assertTrue(srcOk, srcErr)

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = SdkPair.resolve(sdkLock, ctx)), dryRun = false)
        assertTrue(result.totalErrors > 0, "Expected explicit refusal error for super.getKey()")
        val errorsText = result.passResults.flatMap { it.errors }.joinToString("\n")
        assertTrue("super.getKey()" in errorsText && "single-evaluation" in errorsText, errorsText)
    }

    private fun buildSyntheticSdkLock(dir: Path): Path {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.18.2"),
            dir.resolve("forge-1.18.2.jar"),
            mapOf(
                "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component {}",
                "net/minecraft/network/chat/TextComponent.java" to "package net.minecraft.network.chat; public class TextComponent implements Component { public TextComponent(String s){} }",
                "net/minecraft/network/chat/TranslatableComponent.java" to "package net.minecraft.network.chat; public class TranslatableComponent implements Component { public TranslatableComponent(String k, Object... a){} }",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public void sendMessage(net.minecraft.network.chat.Component c, java.util.UUID u){} }",
                "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Entity {}",
                "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
                "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; import net.minecraft.world.level.Level; import net.minecraft.core.BlockPos; import net.minecraft.world.level.block.state.BlockState; public class Block { public static class Properties { public static Properties of(){ return new Properties(); } } public Block(Properties p){} public void animateTick(BlockState s, Level l, BlockPos p, java.util.Random r){} }",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public static final ItemStack EMPTY = new ItemStack(); }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties{} public Item(Properties p){} public ItemStack getContainerItem(ItemStack s){ return s; } }",
                "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag {}",
                "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity { public BlockEntity(net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s){} public net.minecraft.nbt.CompoundTag save(net.minecraft.nbt.CompoundTag t){ return t; } }",
                "net/minecraftforge/event/entity/EntityJoinWorldEvent.java" to "package net.minecraftforge.event.entity; public class EntityJoinWorldEvent { public net.minecraft.world.level.Level getWorld(){ return null; } }",
                "net/minecraftforge/event/entity/player/PlayerEvent.java" to "package net.minecraftforge.event.entity.player; public class PlayerEvent { public net.minecraft.world.entity.player.Player getPlayer(){ return null; } public static class PlayerLoggedInEvent extends PlayerEvent {} }",
            ),
        )
        val dstJar = compileStubJar(
            dir.resolve("dst-1.19.2"),
            dir.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource { static RandomSource create(){ return null; } default int nextInt(int b){ return 0; } }",
                "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static MutableComponent literal(String s){ return null; } static MutableComponent translatable(String k, Object... a){ return null; } static MutableComponent empty(){ return null; } }",
                "net/minecraft/network/chat/MutableComponent.java" to "package net.minecraft.network.chat; public interface MutableComponent extends Component {}",
                "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public void sendSystemMessage(net.minecraft.network.chat.Component c){} }",
                "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Entity {}",
                "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public net.minecraft.util.RandomSource getRandom(){ return null; } }",
                "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
                "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; import net.minecraft.world.level.Level; import net.minecraft.core.BlockPos; import net.minecraft.world.level.block.state.BlockState; public class Block { public static class Properties { public static Properties of(){ return new Properties(); } } public Block(Properties p){} public void animateTick(BlockState s, Level l, BlockPos p, net.minecraft.util.RandomSource r){} }",
                "net/minecraftforge/registries/ForgeRegistries.java" to "package net.minecraftforge.registries; public class ForgeRegistries { public static Object BLOCKS; public static Object ITEMS; public static Object SOUND_EVENTS; public static Object RECIPE_TYPES; public static class Keys { public static Object MENU_TYPES; public static Object BLOCKS; public static Object RECIPE_TYPES; } }",
                "net/minecraftforge/registries/DeferredRegister.java" to "package net.minecraftforge.registries; public class DeferredRegister<T> {}",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public static final ItemStack EMPTY = new ItemStack(); }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties{} public Item(Properties p){} public ItemStack getCraftingRemainingItem(ItemStack s){ return s; } }",
                "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag {}",
                "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity { public BlockEntity(net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s){} protected void saveAdditional(net.minecraft.nbt.CompoundTag t){} }",
                "net/minecraftforge/event/entity/EntityJoinLevelEvent.java" to "package net.minecraftforge.event.entity; public class EntityJoinLevelEvent { public net.minecraft.world.level.Level getLevel(){ return null; } }",
                "net/minecraftforge/event/entity/player/PlayerEvent.java" to "package net.minecraftforge.event.entity.player; public class PlayerEvent { public net.minecraft.world.entity.player.Player getEntity(){ return null; } public static class PlayerLoggedInEvent extends PlayerEvent {} }",
            ),
        )
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.18.2-to-forge-1.19.2",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        return lock
    }

    @Test fun `catalog class resolution never crosses unrelated prefixes or clobbers inherited nested types`() {
        val stubJar = compileStubJar(
            temp.resolve("catalog-short-name-stub"),
            temp.resolve("catalog-short-name-stub.jar"),
            mapOf(
                "net/minecraft/world/item/crafting/ShapelessRecipe.java" to """
                    package net.minecraft.world.item.crafting;
                    public class ShapelessRecipe {
                        public static class Serializer {}
                    }
                """.trimIndent(),
                "com/example/liba/CustomShapelessRecipe.java" to """
                    package com.example.liba;
                    import net.minecraft.world.item.crafting.ShapelessRecipe;
                    public class CustomShapelessRecipe extends ShapelessRecipe {}
                """.trimIndent(),
                "com/example/libb/shaded/Serializer.java" to """
                    package com.example.libb.shaded;
                    public class Serializer {}
                """.trimIndent(),
                "com/example/liba/v2/MovedHelper.java" to """
                    package com.example.liba.v2;
                    public class MovedHelper {}
                """.trimIndent(),
            ),
        )
        val prefixes = setOf("com.example.liba", "com.example.libb")
        val index = Forge1182SdkIndex.combined(listOf(stubJar), catalogPrefixes = prefixes)
        val mappings = Forge1182ToForge1192Mappings.INSTANCE

        assertEquals(
            "com.example.liba.CustomShapelessRecipe.Serializer",
            mappings.mapClassName("com.example.liba.CustomShapelessRecipe.Serializer", index, dotInner = true, catalogPrefixes = prefixes),
        )
        assertEquals(
            "com.example.liba.MissingType.Serializer",
            mappings.mapClassName("com.example.liba.MissingType.Serializer", index, dotInner = true, catalogPrefixes = prefixes),
        )
        assertEquals(
            "com.example.liba.v2.MovedHelper",
            mappings.mapClassName("com.example.liba.v1.MovedHelper", index, dotInner = true, catalogPrefixes = prefixes),
        )
    }

    @Test fun `rewrites singular mixin config to add minVersion, upgrade JAVA_8, and drop empty refmap`() {
        val sdkLock = buildSyntheticSdkLock(temp.resolve("sdk"))
        val modDir = Files.createDirectories(temp.resolve("mixinmod"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="mixinmod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"mixinmod","pack_format":9}}""")
        val activeMixin = resDir.resolve("active.mixin.json")
        activeMixin.writeText(
            """
            {
              "required": true,
              "package": "com.example.mixinmod.mixin",
              "compatibilityLevel": "JAVA_8",
              "mixins": [
                "ExampleMixin"
              ],
              "refmap": "active.refmap.json"
            }
            """.trimIndent()
        )
        val emptyMixin = resDir.resolve("empty.mixin.json")
        emptyMixin.writeText(
            """
            {
              "required": true,
              "package": "com.example.mixinmod.emptymixin",
              "compatibilityLevel": "JAVA_17",
              "mixins": [],
              "injectors": { "defaultRequire": 1 },
              "refmap": "empty.refmap.json"
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val activeAfter = kotlinx.serialization.json.Json.parseToJsonElement(activeMixin.readText()) as kotlinx.serialization.json.JsonObject
        assertEquals("JAVA_17", (activeAfter["compatibilityLevel"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("0.8.5", (activeAfter["minVersion"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("active.refmap.json", (activeAfter["refmap"] as kotlinx.serialization.json.JsonPrimitive).content)

        val emptyAfter = kotlinx.serialization.json.Json.parseToJsonElement(emptyMixin.readText()) as kotlinx.serialization.json.JsonObject
        assertEquals("JAVA_17", (emptyAfter["compatibilityLevel"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("0.8.5", (emptyAfter["minVersion"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertFalse("refmap" in emptyAfter, emptyMixin.readText())

        // Without org.spongepowered.mixin plugin, standalone annotationProcessor must NOT be injected.
        val gradleWithoutPlugin = modDir.resolve("build.gradle").readText()
        assertFalse("annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'" in gradleWithoutPlugin, gradleWithoutPlugin)

        // With org.spongepowered.mixin plugin applied and no mixin processor declared, it MUST be injected.
        val pluginModDir = Files.createDirectories(temp.resolve("mixinmod-with-plugin"))
        val pluginResDir = Files.createDirectories(pluginModDir.resolve("src/main/resources"))
        pluginModDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
                id 'org.spongepowered.mixin' version '0.7.+'
            }
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        pluginResDir.resolve("META-INF").createDirectories()
        pluginResDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="mixinpluginmod"
            version="1.0.0"
            """.trimIndent()
        )
        pluginResDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"mixinpluginmod","pack_format":9}}""")
        pluginResDir.resolve("active.mixin.json").writeText(activeMixin.readText())
        val pluginResult = MigrationEngine.run(pluginModDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, pluginResult.totalErrors, pluginResult.passResults.flatMap { it.errors }.joinToString())
        val gradleWithPlugin = pluginModDir.resolve("build.gradle").readText()
        assertTrue("annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'" in gradleWithPlugin, gradleWithPlugin)
    }

    @Test
    fun `ae2 TransformRecipe rewrite dispatches 5-arg Item int constructor with single evaluation`(@TempDir temp: Path) {
        val srcSdkJar = compileStubJar(
            temp.resolve("src-sdk"),
            temp.resolve("forge-1.18.2.jar"),
            mapOf(
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public Item asItem(){ return this; } }",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public ItemStack(Item i){} public ItemStack(Item i, int c){} public Item getItem(){ return null; } public int getCount(){ return 1; } }",
                "net/minecraft/core/NonNullList.java" to "package net.minecraft.core; public class NonNullList<T> { public static <T> NonNullList<T> of(T d, T... a){ return new NonNullList<>(); } }",
                "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient { public static final Ingredient EMPTY = new Ingredient(); }",
                "net/minecraft/tags/FluidTags.java" to "package net.minecraft.tags; public class FluidTags { public static final Object WATER = new Object(); }",
            ),
        )
        val dstSdkJar = compileStubJar(
            temp.resolve("dst-sdk"),
            temp.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String a, String b){} }",
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public Item asItem(){ return this; } }",
                "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public ItemStack(Item i){} public ItemStack(Item i, int c){} public Item getItem(){ return null; } public int getCount(){ return 1; } }",
                "net/minecraft/core/NonNullList.java" to "package net.minecraft.core; public class NonNullList<T> { public static <T> NonNullList<T> of(T d, T... a){ return new NonNullList<>(); } }",
                "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient { public static final Ingredient EMPTY = new Ingredient(); }",
                "net/minecraft/tags/FluidTags.java" to "package net.minecraft.tags; public class FluidTags { public static final Object WATER = new Object(); }",
                "appeng/core/AppEng.java" to "package appeng.core; public class AppEng {}",
                "appeng/integration/modules/jei/TransformCategory.java" to "package appeng.integration.modules.jei; public class TransformCategory {}",
                "appeng/recipes/transform/TransformCircumstance.java" to "package appeng.recipes.transform; public class TransformCircumstance { public static TransformCircumstance fluid(Object tag){ return new TransformCircumstance(); } }",
                "appeng/recipes/transform/TransformRecipe.java" to "package appeng.recipes.transform; import net.minecraft.resources.ResourceLocation; import net.minecraft.core.NonNullList; import net.minecraft.world.item.crafting.Ingredient; import net.minecraft.world.item.Item; public class TransformRecipe { public TransformRecipe(ResourceLocation id, NonNullList<Ingredient> ing, Item out, int count, TransformCircumstance c){} }",
            ),
        )
        val sdkLock = temp.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.18.2-to-forge-1.19.2",
              "source": {"path": "${srcSdkJar.fileName}", "sha256": "${sha256(srcSdkJar)}"},
              "target": {"path": "${dstSdkJar.fileName}", "sha256": "${sha256(dstSdkJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        val modDir = Files.createDirectories(temp.resolve("ae21286mod"))
        val pkgDir = Files.createDirectories(modDir.resolve("src/main/java/com/example/ae21286"))
        val resDir = Files.createDirectories(modDir.resolve("src/main/resources"))
        modDir.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
            minecraft { mappings channel: 'official', version: '1.18.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.2.0' }
            """.trimIndent()
        )
        resDir.resolve("META-INF").createDirectories()
        resDir.resolve("META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[40,)"
            [[mods]]
            modId="ae21286mod"
            version="1.0.0"
            """.trimIndent()
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack":{"description":"ae21286mod","pack_format":9}}""")
        val sampleJava = pkgDir.resolve("SamplePlugin.java")
        sampleJava.writeText(
            """
            package com.example.ae21286;
            import appeng.integration.modules.jei.throwinginwater.ThrowingInWaterCategory;
            import appeng.integration.modules.jei.throwinginwater.ThrowingInWaterDisplay;
            import java.util.List;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            public class SamplePlugin {
                void run(List<Ingredient> list, Item itemA, Item itemB) {
                    ThrowingInWaterCategory c = null;
                    Object a = new ThrowingInWaterDisplay(list, new ItemStack(itemA));
                    Object b = new ThrowingInWaterDisplay(list, new ItemStack(itemB, 2));
                    Object d = new ThrowingInWaterDisplay(nextIngs(), nextStack());
                }
                List<Ingredient> nextIngs() { return List.of(); }
                ItemStack nextStack() { return null; }
            }
            """.trimIndent()
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        val after = sampleJava.readText()
        assertTrue("(itemA).asItem(), 1, TransformCircumstance.fluid(FluidTags.WATER)" in after, after)
        assertTrue("(itemB).asItem(), (2), TransformCircumstance.fluid(FluidTags.WATER)" in after, after)
        assertTrue("BiFunction<NonNullList<Ingredient>, net.minecraft.world.item.ItemStack, TransformRecipe>" in after, after)
        assertEquals(1, Regex("""nextStack\(\)""").findAll(after).count { true } - 1, after)
    }

    private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>, classpath: List<Path> = emptyList()): Path {
        val classesDir = srcRoot.resolve("classes").createDirectories()
        val javaFiles = sources.map { (rel, body) ->
            val p = srcRoot.resolve("src/$rel")
            p.parent.createDirectories()
            p.writeText(body)
            p
        }
        val javac = ToolProvider.getSystemJavaCompiler()
        val fm = javac.getStandardFileManager(null, null, null)
        val units = fm.getJavaFileObjectsFromPaths(javaFiles)
        val opts = if (classpath.isEmpty()) listOf("-d", classesDir.toString())
        else listOf("-cp", classpath.joinToString(java.io.File.pathSeparator), "-d", classesDir.toString())
        val ok = javac.getTask(null, fm, null, opts, null, units).call()
        fm.close()
        assertTrue(ok, "Synthetic SDK stub compilation failed for $outJar")

        JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
            Files.walk(classesDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                    val entryName = classesDir.relativize(cls).toString().replace('\\', '/')
                    jar.putNextEntry(JarEntry(entryName))
                    jar.write(Files.readAllBytes(cls))
                    jar.closeEntry()
                }
            }
        }
        return outJar
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
