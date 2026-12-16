package com.modporter.rules.forge1165to1182

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.outputStream
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1165To1182WholeModPassesTest {
    @TempDir lateinit var temp: Path

    @Test fun `mapping tables load cleanly with verified 1_16_5 to 1_18_2 entries`() {
        val m = Forge1165To1182Mappings.INSTANCE
        assertEquals("net.minecraft.world.level.Level", m.mapClassName("net.minecraft.world.World"))
        assertEquals("net.minecraft.world.level.block.entity.BlockEntity", m.mapClassName("net.minecraft.tileentity.TileEntity"))
        assertEquals("net.minecraft.nbt.CompoundTag", m.mapClassName("net.minecraft.nbt.CompoundNBT"))
        assertEquals("net.minecraft.network.chat.Component", m.mapClassName("net.minecraft.util.text.ITextComponent"))
        assertEquals("net.minecraft.core.BlockPos.MutableBlockPos", m.mapClassName("net.minecraft.util.math.BlockPos.Mutable", dotInner = true))
        assertEquals("net.minecraft.world.level.block.state.BlockBehaviour.Properties", m.mapClassName("net.minecraft.block.AbstractBlock.Properties", dotInner = true))
        assertEquals("net.minecraftforge.registries.RegistryObject", m.mapClassName("net.minecraftforge.fml.RegistryObject"))
    }

    @Test fun `gradle build, mods_toml, mixin config, and pack_mcmeta upgrade to 1_18_2`() {
        val modDir = temp.resolve("samplemod").createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories {
                    maven { url = 'https://files.minecraftforge.net/maven' }
                    jcenter()
                }
                dependencies {
                    classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '4.1.+', changing: true
                    classpath 'org.spongepowered:mixingradle:0.7-SNAPSHOT'
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            java.toolchain.languageVersion = JavaLanguageVersion.of(8)
            archivesBaseName = 'samplemod'
            minecraft {
                mappings channel: 'snapshot', version: '20210309-1.16.5'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
            }
            jar {
                classifier = 'dev'
            }
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText("mc_version=1.16.5\nforge_version=36.2.42\nmapping_channel=snapshot\nmapping_version=20210309-1.16.5\n")
        modDir.resolve("settings.gradle").writeText("rootProject.name = 'samplemod'\n")
        val metaInf = modDir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[36,)"
            [[mods]]
            modId="samplemod"
            version="1.0.0"
            [[dependencies.samplemod]]
                modId="forge"
                mandatory=true
                versionRange="[36,)"
            [[dependencies.samplemod]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.16.5,1.17)"
            """.trimIndent()
        )
        modDir.resolve("src/main/resources/samplemod.mixins.json").writeText("""{"required": true, "compatibilityLevel": "JAVA_8"}""")
        modDir.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack": {"description": "Sample", "pack_format": 6}}""")

        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors)

        val buildAfter = modDir.resolve("build.gradle").readText()
        assertTrue("JavaLanguageVersion.of(17)" in buildAfter)
        assertTrue("mappings channel: 'official', version: '1.18.2'" in buildAfter)
        assertTrue("'net.minecraftforge:forge:1.18.2-40.3.0'" in buildAfter)
        assertTrue("archiveClassifier.set('dev')" in buildAfter)
        assertFalse("changing: true" in buildAfter)
        assertFalse("jcenter()" in buildAfter)

        val tomlAfter = metaInf.resolve("mods.toml").readText()
        assertTrue("loaderVersion=\"[40,)\"" in tomlAfter)
        assertTrue("\"[40.3.0,)\"" in tomlAfter)
        assertTrue("\"[1.18.2,1.19)\"" in tomlAfter)

        val mcmetaAfter = modDir.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue("\"pack_format\": 8" in mcmetaAfter)
        assertTrue("\"forge:data_pack_format\": 9" in mcmetaAfter)

        val mixinAfter = modDir.resolve("src/main/resources/samplemod.mixins.json").readText()
        assertTrue("\"JAVA_17\"" in mixinAfter)

        val prefixedDir = temp.resolve("prefixedgradle").createDirectories()
        prefixedDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            minecraft {
                mappings channel: modMcpMappingsChannel, version: modMcpMappingsVersion
            }
            dependencies {
                minecraft "net.minecraftforge:forge:" + modMinecraftVersion + "-" + modForgeVersion
            }
            processResources {
                from(sourceSets.main.resources.srcDirs) { include 'META-INF/mods.toml' }
            }
            """.trimIndent().replace("\n", "\r\n")
        )
        prefixedDir.resolve("gradle.properties").writeText(
            "modVersion = 0.3.9\r\nmodMinecraftVersion = 1.16.4\r\nmodMcpMappingsChannel = snapshot\r\nmodMcpMappingsVersion = 20201028-1.16.3\r\nmodForgeVersion = 35.1.7\r\n"
        )
        val prefixedRes = MigrationEngine.run(prefixedDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, prefixedRes.totalErrors)
        val pBuild = prefixedDir.resolve("build.gradle").readText()
        assertTrue("mappings channel: 'official', version: '1.18.2'" in pBuild, pBuild)
        assertTrue("minecraft 'net.minecraftforge:forge:1.18.2-40.3.0'" in pBuild, pBuild)
        assertTrue("tasks.withType(org.gradle.language.jvm.tasks.ProcessResources).configureEach { duplicatesStrategy = DuplicatesStrategy.INCLUDE }" in pBuild, pBuild)
        val pProps = prefixedDir.resolve("gradle.properties").readText()
        assertTrue("modVersion = 0.3.9" in pProps, pProps)
        assertTrue("modMinecraftVersion = 1.18.2" in pProps, pProps)
        assertTrue("modForgeVersion = 40.3.0" in pProps, pProps)
        assertTrue("modMcpMappingsChannel = official" in pProps, pProps)
        assertTrue("modMcpMappingsVersion = 1.18.2" in pProps, pProps)
    }

    @Test fun `harvestTool, BlockEntity, Constants_NBT, and TileEntity migrate cleanly without reflection`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return
        val modDir = temp.resolve("tilemod").createDirectories()
        val resMeta = modDir.resolve("src/main/resources/META-INF").createDirectories()
        resMeta.resolve("mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[36,)\"\n[[mods]]\nmodId=\"tilemod\"\nversion=\"1.0\"\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/tilemod").createDirectories()
        pkgDir.resolve("ModInit.java").writeText(
            """
            package com.example.tilemod;
            import net.minecraft.block.AbstractBlock;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.item.BlockItem;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemGroup;
            import net.minecraftforge.common.ToolType;
            import net.minecraftforge.fml.RegistryObject;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            public class ModInit {
                public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, "tilemod");
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "tilemod");
                public static final RegistryObject<Block> MACHINE = BLOCKS.register("machine_block",
                    () -> new MachineBlock(AbstractBlock.Properties.create(Material.IRON).harvestTool(ToolType.PICKAXE).harvestLevel(2)));
                public static final RegistryObject<Item> MACHINE_ITEM = ITEMS.register("machine_block",
                    () -> new BlockItem(MACHINE.get(), new Item.Properties().group(ItemGroup.TAB_REDSTONE)));
            }
            """.trimIndent()
        )
        pkgDir.resolve("MachineBlock.java").writeText(
            """
            package com.example.tilemod;
            import net.minecraft.block.AbstractBlock;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockState;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.world.IBlockReader;
            public class MachineBlock extends Block {
                public MachineBlock(AbstractBlock.Properties props) { super(props); }
                @Override public boolean hasTileEntity(BlockState state) { return true; }
                @Override public TileEntity createTileEntity(BlockState state, IBlockReader world) { return new MachineTileEntity(); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("MachineTileEntity.java").writeText(
            """
            package com.example.tilemod;
            import net.minecraft.block.BlockState;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.tileentity.ITickableTileEntity;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraftforge.common.util.Constants;
            public class MachineTileEntity extends TileEntity implements ITickableTileEntity {
                private int count;
                public MachineTileEntity() { super(null); }
                @Override public void tick() { if (world != null && !world.isRemote) { count++; } }
                @Override public void read(BlockState state, CompoundNBT nbt) {
                    super.read(state, nbt);
                    if (nbt.contains("Count", Constants.NBT.TAG_INT)) { count = nbt.getInt("Count"); }
                }
                @Override public CompoundNBT write(CompoundNBT nbt) {
                    nbt.putInt("Count", count);
                    return super.write(nbt);
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val blockJava = pkgDir.resolve("MachineBlock.java").readText()
        assertTrue("implements EntityBlock" in blockJava, blockJava)
        assertTrue("newBlockEntity(BlockPos pos, BlockState state)" in blockJava, blockJava)
        assertTrue("getTicker(" in blockJava, blockJava)
        assertTrue("new MachineTileEntity(pos, state)" in blockJava, blockJava)
        assertFalse("hasTileEntity" in blockJava, blockJava)

        val teJava = pkgDir.resolve("MachineTileEntity.java").readText()
        assertTrue("extends BlockEntity" in teJava, teJava)
        assertTrue("public MachineTileEntity(BlockPos pos, BlockState state)" in teJava, teJava)
        assertTrue("super(null, pos, state);" in teJava, teJava)
        assertFalse("ITickableTileEntity" in teJava, teJava)
        assertTrue("public void tick()" in teJava && "@Override\n    public void tick()" !in teJava, teJava)
        assertTrue("Tag.TAG_INT" in teJava, teJava)
        assertTrue("saveAdditional(CompoundTag nbt)" in teJava, teJava)
        assertTrue("level.isClientSide" in teJava, teJava)

        val initJava = pkgDir.resolve("ModInit.java").readText()
        assertTrue(".tab(CreativeModeTab.TAB_REDSTONE)" in initJava, initJava)

        val pickaxeTag = modDir.resolve("src/main/resources/data/minecraft/tags/blocks/mineable/pickaxe.json")
        assertTrue(Files.isRegularFile(pickaxeTag), "Expected mineable/pickaxe.json to be generated")
        assertTrue("tilemod:machine_block" in pickaxeTag.readText())
        val ironTag = modDir.resolve("src/main/resources/data/minecraft/tags/blocks/needs_iron_tool.json")
        assertTrue(Files.isRegularFile(ironTag), "Expected needs_iron_tool.json to be generated")
        assertTrue("tilemod:machine_block" in ironTag.readText())
    }

    @Test fun `forge 1_16_3 project resolves under explicit forge 1_16_5 and strips socks proxy`() {
        val modDir = temp.resolve("mod1163").createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                dependencies {
                    classpath group: 'org.spongepowered', name: 'mixingradle', version: '0.7.+'
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.3-34.1.0'
            }
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText("org.gradle.jvmargs=-Xmx3G -DsocksProxyHost=127.0.0.1 -DsocksProxyPort=1080\nminecraft_version=1.16.3\nforge_version=34.1.0\n")
        val resolved = com.modporter.platforms.ProjectInspector.inspect(modDir).resolve(PlatformCoordinate("forge", "1.16.5"))
        assertEquals(PlatformCoordinate("forge", "1.16.5"), resolved)
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors)
        assertTrue("1.18.2-40.3.0" in modDir.resolve("build.gradle").readText())
        assertTrue("mixingradle:0.7.38" in modDir.resolve("build.gradle").readText())
        val props = modDir.resolve("gradle.properties").readText()
        assertTrue("minecraft_version=1.18.2" in props)
        assertTrue("forge_version=40.3.0" in props)
        assertFalse("socksProxy" in props)
    }

    @Test fun `generic semantic contracts qualified types anonymous overrides and client apis migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val modDir = temp.resolve("generic_contracts").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/generic").createDirectories()
        pkgDir.resolve("SampleBlock.java").writeText(
            """
            package com.example.generic;
            import java.util.Random;
            import net.minecraft.block.Block;
            import net.minecraft.block.TorchBlock;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityType;
            import net.minecraft.fluid.Fluids;
            import net.minecraft.item.ItemGroup;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.Items;
            import net.minecraft.particles.ParticleTypes;
            import net.minecraft.util.IStringSerializable;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.shapes.ISelectionContext;
            import net.minecraft.util.math.shapes.VoxelShape;
            import net.minecraft.world.IBlockReader;
            import net.minecraft.world.IWorld;
            import net.minecraft.world.World;
            public class SampleBlock extends TorchBlock {
                public static final VoxelShape SHAPE = makeCuboidShape(0, 3.2, 0, 16, 0.8, 16);
                public static final ItemGroup TAB = new ItemGroup("sample") {
                    @Override public ItemStack createIcon() { return new ItemStack(Items.STICK); }
                };
                public SampleBlock() { super(Block.Properties.from(net.minecraft.block.Blocks.TORCH).notSolid().doesNotBlockMovement().hardnessAndResistance(0).setLightLevel(s -> 14), ParticleTypes.FLAME); }
                @Override
                public VoxelShape getShape(net.minecraft.block.BlockState state, IBlockReader world, BlockPos pos, ISelectionContext ctx) {
                    boolean air = world.getBlockState(pos.up()).isAir(world, pos);
                    if (world instanceof IWorld) {
                        ((IWorld) world).getPendingFluidTicks().scheduleTick(pos, Fluids.WATER, 5);
                    }
                    return air || !cannotAttach(state.getBlock()) ? SHAPE : SHAPE;
                }
                @Override
                public void animateTick(net.minecraft.block.BlockState s, World w, BlockPos p, Random r) {
                    w.addParticle(field_235607_e_, p.getX(), p.getY(), p.getZ(), 0, 0, 0);
                }
                public static void killEntity(Entity e) { e.remove(); }
                public enum Kind implements IStringSerializable {
                    A;
                    @Override public String getString() { return "a"; }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleClient.java").writeText(
            """
            package com.example.generic;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.gui.screen.Screen;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererManager;
            import net.minecraft.entity.Entity;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.text.StringTextComponent;
            public class SampleClient extends Screen {
                protected SampleClient() { super(new StringTextComponent("s")); }
                public void draw() {
                    RenderSystem.pushMatrix();
                    RenderSystem.translatef(1, 2, 3);
                    RenderSystem.scalef(2, 2, 2);
                    RenderSystem.color4f(1, 1, 1, 1);
                    RenderSystem.popMatrix();
                    this.buttons.clear();
                }
                public static class MyRenderer<T extends Entity> extends EntityRenderer<T> {
                    public MyRenderer(EntityRendererManager mgr) { super(mgr); }
                    @Override public ResourceLocation getEntityTexture(T entity) { return null; }
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val blockJava = pkgDir.resolve("SampleBlock.java").readText()
        assertFalse("import net.minecraft.world.level.block.state;" in blockJava, blockJava)
        assertFalse("net.minecraft.state.BlockState" in blockJava, blockJava)
        assertTrue("Block.box(0, 0.8, 0, 16, 3.2, 16)" in blockJava || "box(0, 0.8, 0, 16, 3.2, 16)" in blockJava, blockJava)
        assertTrue("makeIcon()" in blockJava, blockJava)
        assertTrue("getSerializedName()" in blockJava, blockJava)
        assertTrue("BlockBehaviour.Properties.copy(" in blockJava, blockJava)
        assertTrue(".noOcclusion()" in blockJava, blockJava)
        assertTrue(".noCollission()" in blockJava, blockJava)
        assertTrue(".strength(0)" in blockJava, blockJava)
        assertTrue(".lightLevel(" in blockJava, blockJava)
        assertTrue(".isAir()" in blockJava, blockJava)
        assertTrue("scheduleTick(pos, Fluids.WATER, 5)" in blockJava, blockJava)
        assertTrue("defaultBlockState()" in blockJava, blockJava)
        assertTrue("flameParticle" in blockJava, blockJava)
        assertTrue("e.discard()" in blockJava, blockJava)

        val clientJava = pkgDir.resolve("SampleClient.java").readText()
        assertTrue("RenderSystem.getModelViewStack().pushPose()" in clientJava, clientJava)
        assertTrue("RenderSystem.applyModelViewMatrix()" in clientJava, clientJava)
        assertTrue("RenderSystem.setShaderColor(1, 1, 1, 1)" in clientJava, clientJava)
        assertTrue("this.clearWidgets()" in clientJava, clientJava)
        assertTrue("EntityRendererProvider.Context mgr" in clientJava, clientJava)
        assertTrue("getTextureLocation(T entity)" in clientJava, clientJava)
    }

    @Test fun `external recipe json migrates serializer type and upgrades array-valued map fields`() {
        val schemas = mapOf(
            "extmod" to mapOf(
                "repattern" to Forge1165To1182ResourcePass.RecipeSerializerSchema(
                    name = "repattern",
                    jsonObjectArrayValueKeys = setOf("slots"),
                ),
            ),
        )
        val input = """
            {
              "type": "extmod:pattern_alpha",
              "slots": {
                "*": "main",
                "#": ["keep"]
              },
              "mark": "main",
              "result": {
                "item": "example:out"
              }
            }
        """.trimIndent()
        val updated = Forge1165To1182ResourcePass.migrateRecipeJson(input, schemas)
        assertTrue("\"type\": \"extmod:repattern\"" in updated, updated)
        assertTrue("\"main\"" in updated, updated)
        assertTrue(Regex("""\*\s*":\s*\[\s*"main"\s*]""").containsMatchIn(updated), updated)
        assertTrue(Regex("""#\s*":\s*\[\s*"keep"\s*]""").containsMatchIn(updated), updated)
        assertTrue("\"mark\": \"main\"" in updated, updated)

        val optionalInput = """{"type":"optionalmod:cooking","ingredients":[],"result":{"item":"mymod:out"}}"""
        val guarded = Forge1165To1182ResourcePass.migrateRecipeJson(optionalInput, emptyMap(), setOf("mymod"))
        assertTrue("\"forge:mod_loaded\"" in guarded, guarded)
        assertTrue("\"modid\": \"optionalmod\"" in guarded, guarded)

        val ownInput = """{"type":"mymod:custom","result":{"item":"mymod:out"}}"""
        assertEquals(ownInput, Forge1165To1182ResourcePass.migrateRecipeJson(ownInput, emptyMap(), setOf("mymod")))

        val vanillaInput = """{"type":"minecraft:crafting_shaped","result":{"item":"mymod:out"}}"""
        assertEquals(vanillaInput, Forge1165To1182ResourcePass.migrateRecipeJson(vanillaInput, emptyMap(), setOf("mymod")))
    }

    @Test fun `remote convention script, shadow 7 coordinates, GAMELIBRARY, and ExtensionPoint migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val modDir = temp.resolve("extlibmod").createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            ext {
                minecraftVersion = "1.16.5"
                forgeVersion = "36.0.4"
                mappingsChannel = "snapshot"
                mappingsVersion = "20210126-mixed-1.16.5"
            }
            buildscript {
                repositories {
                    jcenter()
                    mavenCentral()
                }
                dependencies {
                    classpath "net.minecraftforge.gradle:ForgeGradle:3.+"
                    classpath "com.github.jengelman.gradle.plugins:shadow:4.0.4"
                }
            }
            apply from: "https://example.invalid/common/forge.gradle"
            """.trimIndent()
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/extlib").createDirectories()
        pkgDir.resolve("Entry.java").writeText(
            """
            package com.example.extlib;
            import net.minecraftforge.fml.ExtensionPoint;
            import net.minecraftforge.fml.ModLoadingContext;
            import net.minecraftforge.fml.network.FMLNetworkConstants;
            import org.apache.commons.lang3.tuple.Pair;
            public class Entry {
                public Entry() {
                    ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.CONFIGGUIFACTORY, () -> (mc, screen) -> screen);
                    ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.DISPLAYTEST, () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (a, b) -> true));
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val gradleAfter = modDir.resolve("build.gradle").readText()
        assertFalse("https://example.invalid" in gradleAfter, gradleAfter)
        assertTrue("gradle.plugin.com.github.johnrengelman:shadow:7.1.2" in gradleAfter, gradleAfter)
        assertTrue("minecraftVersion = \"1.18.2\"" in gradleAfter, gradleAfter)
        assertTrue("'FMLModType': 'GAMELIBRARY'" in gradleAfter, gradleAfter)
        assertTrue("'net.minecraftforge:forge:1.18.2-40.3.0'" in gradleAfter, gradleAfter)

        val javaAfter = pkgDir.resolve("Entry.java").readText()
        assertTrue("ConfigGuiHandler.ConfigGuiFactory.class" in javaAfter, javaAfter)
        assertTrue("new ConfigGuiHandler.ConfigGuiFactory((mc, screen) -> screen)" in javaAfter, javaAfter)
        assertTrue("IExtensionPoint.DisplayTest.class" in javaAfter, javaAfter)
        assertTrue("new IExtensionPoint.DisplayTest(" in javaAfter, javaAfter)
        assertTrue("IExtensionPoint.DisplayTest.IGNORESERVERONLY" in javaAfter, javaAfter)
        assertFalse("import net.minecraftforge.fml.ExtensionPoint;" in javaAfter, javaAfter)
    }

    @Test fun `mixin arrays concatenation shadow swap bytecode retargeting and 1_18_2 api contracts migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val modDir = temp.resolve("mixincontracts").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/mixins").createDirectories()
        pkgDir.resolve("SampleMixins.java").writeText(
            """
            package com.example.mixins;
            import com.mojang.serialization.Lifecycle;
            import net.minecraft.block.Blocks;
            import net.minecraft.block.CauldronBlock;
            import net.minecraft.block.BlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.IBidiRenderer;
            import net.minecraft.client.gui.screen.ConfirmBackupScreen;
            import net.minecraft.client.gui.screen.Screen;
            import net.minecraft.client.gui.screen.MainMenuScreen;
            import net.minecraft.client.renderer.entity.model.VillagerModel;
            import net.minecraft.entity.Entity;
            import net.minecraft.network.NettyCompressionDecoder;
            import net.minecraft.network.play.client.CCustomPayloadPacket;
            import net.minecraft.network.play.server.SPlayerListItemPacket;
            import net.minecraft.realms.RealmsBridgeScreen;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.util.text.TranslationTextComponent;
            import net.minecraft.world.storage.IServerConfiguration;
            import net.minecraftforge.fml.loading.FMLLoader;
            import org.spongepowered.asm.mixin.Final;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Constant;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.ModifyArg;
            import org.spongepowered.asm.mixin.injection.ModifyConstant;
            import org.spongepowered.asm.mixin.injection.Redirect;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            public class SampleMixins {
                public static void helpers(BlockState state, Screen s) throws Exception {
                    ClassLoader cl = FMLLoader.getLaunchClassLoader();
                    Object u = new SPlayerListItemPacket().new AddPlayerData(null, 0, null, null);
                    boolean cauldron = state.isIn(Blocks.CAULDRON) && state.get(CauldronBlock.LEVEL) > 0;
                    new RealmsBridgeScreen().switchToRealms(new MainMenuScreen());
                }
                @Mixin(targets = { "net/minecraft/network/NetworkManager${'$'}1", "net/minecraft/network/NetworkSystem${'$'}1" })
                public static class NetMixin {
                    @ModifyArg(method = "initChannel(Lio/netty/channel/Channel;)V", at = @At(value = "INVOKE", target = "io/netty/handler/timeout/ReadTimeoutHandler.<init>(I)V"))
                    private int timeout(int t) { return t; }
                }
                @Mixin(ConfirmBackupScreen.class)
                public static abstract class ConfirmMixin extends Screen {
                    @Shadow @Final private ITextComponent message;
                    @Shadow private IBidiRenderer wrappedText;
                    protected ConfirmMixin(ITextComponent t) { super(t); }
                    @Inject(method = "init", at = @At("HEAD"))
                    private void onInit(CallbackInfo ci) {
                        wrappedText = IBidiRenderer.method_30890(textRenderer, message, 100);
                    }
                }
                @Mixin(VillagerModel.class)
                public static class VillagerMixin {
                    @ModifyConstant(method = "<init>(FII)V", constant = @Constant(floatValue = 18.0F))
                    private float robeHeight(float h) { return 20.0F; }
                }
                @Mixin(CCustomPayloadPacket.class)
                public static class PayloadMixin {
                    @ModifyConstant(method = "readPacketData", constant = @Constant(intValue = Short.MAX_VALUE))
                    private int maxSize(int s) { return 65536; }
                }
                @Mixin(NettyCompressionDecoder.class)
                public static class CompMixin {
                    @ModifyConstant(method = "decode", constant = @Constant(intValue = 0x200000))
                    private int maxComp(int s) { return 0x800000; }
                }
                @Mixin(Minecraft.class)
                public static class McMixin {
                    @Redirect(method = { "startIntegratedServer(" + "Ljava/lang/String;Lnet/minecraft/util/registry/DynamicRegistries${'$'}Impl;Ljava/util/function/Function;Lcom/mojang/datafixers/util/Function4;ZLnet/minecraft/client/Minecraft${'$'}WorldSelectionType;)V", "loadWorld(Ljava/lang/String;Lnet/minecraft/util/registry/DynamicRegistries${'$'}Impl;Ljava/util/function/Function;Lcom/mojang/datafixers/util/Function4;ZLnet/minecraft/client/Minecraft${'$'}WorldSelectionType;Z)V" },
                              at = @At(value = "INVOKE", target = "net/minecraft/world/storage/IServerConfiguration.getLifecycle()" + "Lcom/mojang/serialization/Lifecycle;"))
                    private Lifecycle lc(IServerConfiguration c) { return Lifecycle.stable(); }
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val after = pkgDir.resolve("SampleMixins.java").readText()
        assertTrue("Thread.currentThread().getContextClassLoader()" in after, after)
        assertTrue("new ClientboundPlayerInfoPacket.PlayerUpdate(" in after, after)
        assertTrue("Blocks.WATER_CAULDRON" in after && "LayeredCauldronBlock.LEVEL" in after, after)
        assertTrue("Minecraft.getInstance().setScreen(new RealmsMainScreen(new TitleScreen()))" in after, after)
        assertTrue("net/minecraft/network/Connection\$1" in after && "net/minecraft/server/network/ServerConnectionListener\$1" in after, after)
        assertTrue("Lio/netty/handler/timeout/ReadTimeoutHandler;<init>(I)V" in after, after)
        assertTrue("@Shadow\n        @Final\n        private Component description;" in after || "private Component description;" in after, after)
        assertTrue("private MultiLineLabel message;" in after, after)
        assertTrue("message = MultiLineLabel.create(font, description, 100)" in after, after)
        assertTrue("method = \"createBodyModel\"" in after && "private static float robeHeight" in after, after)
        assertTrue("method = \"<init>(Lnet/minecraft/network/FriendlyByteBuf;)V\"" in after, after)
        assertTrue("intValue = 0x800000" in after, after)
        assertTrue("method = \"doLoadLevel" in after, after)
        assertTrue("Lnet/minecraft/world/level/storage/WorldData;worldGenSettingsLifecycle()Lcom/mojang/serialization/Lifecycle;" in after, after)
    }

    @Test fun `official mappings source preserves mojmap names and deduplicates AT modifiers`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val modDir = temp.resolve("officialmod").createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            minecraft {
                mappings channel: 'official', version: '1.16.5'
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText("mcVersion=1.16.5\nforgeVersion=36.2.42\n")
        val metaInf = modDir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("accesstransformer.cfg").writeText(
            "public net.minecraft.world.entity.Entity f_19820_\n" +
                "public-f net.minecraft.world.entity.Entity f_19820_\n"
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/officialmod").createDirectories()
        pkgDir.resolve("SampleOfficial.java").writeText(
            """
            package com.example.officialmod;
            import org.apache.logging.log4j.LogManager;
            import org.apache.logging.log4j.Logger;
            import net.minecraft.block.Block;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.World;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraftforge.api.distmarker.Dist;
            import net.minecraftforge.api.distmarker.OnlyIn;
            import net.minecraftforge.client.event.EntityViewRenderEvent;
            import net.minecraftforge.fml.config.ModConfig.Type;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            @OnlyIn(Dist.CLIENT)
            public class SampleOfficial {
                public static final Logger LOGGER = LogManager.getLogger();
                public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, "officialmod");
                public static final Type CFG_TYPE = Type.CLIENT;
                public void check(World level, BlockPos pos, Entity e, Player player, EntityViewRenderEvent.FOVModifier ev, Biome b) {
                    boolean rem = e.removed;
                    int count = player.inventory.getContainerSize();
                    boolean dry = ev.getInfo().getFluidState().isEmpty();
                    double fov = ev.getFOV();
                    float temp = b.getTemperature(pos);
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val props = modDir.resolve("gradle.properties").readText()
        assertTrue("mcVersion=1.18.2" in props, props)
        val at = metaInf.resolve("accesstransformer.cfg").readText()
        assertEquals(1, at.lines().count { "f_19820_" in it }, at)
        assertTrue("public-f net.minecraft.world.entity.Entity f_19820_" in at, at)

        val after = pkgDir.resolve("SampleOfficial.java").readText()
        assertTrue("public static final Logger LOGGER" in after, after)
        assertTrue("@OnlyIn(Dist.CLIENT)" in after, after)
        assertTrue("DeferredRegister.create(ForgeRegistries.BLOCKS" in after, after)
        assertTrue("Type.CLIENT" in after, after)
        assertTrue("e.isRemoved()" in after, after)
        assertTrue("getInventory().getContainerSize()" in after, after)
        assertTrue("ev.getCamera().getFluidInCamera() == FogType.NONE" in after, after)
        assertTrue("EntityViewRenderEvent.FieldOfView" in after, after)
        assertTrue("b.getBaseTemperature()" in after, after)
    }

    @Test fun `coremod js, capability storage, and humanoid model support migrate without reflection`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val modDir = temp.resolve("capmodelcore").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val metaInf = modDir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[36,)\"\n[[mods]]\nmodId=\"capmodel\"\nversion=\"1.0\"\n")
        metaInf.resolve("coremods.json").writeText("""{"sample_patch": "asm/sample_patch.js", "mouse_patch": "asm/mouse_patch.js", "light_patch": "asm/light_patch.js"}""")
        val asmDir = modDir.resolve("src/main/resources/asm").createDirectories()
        asmDir.resolve("sample_patch.js").writeText(
            """
            function initializeCoreMod() {
                var ASMAPI = Java.type('net.minecraftforge.coremod.api.ASMAPI');
                return {
                    'patch': {
                        'target': {
                            'type': 'METHOD',
                            'class': 'net.minecraft.entity.Entity',
                            'methodName': 'func_70071_h_',
                            'methodDesc': '()V'
                        },
                        'transformer': function(methodNode) {
                            var targetName = ASMAPI.mapMethod('func_189749_co');
                            var callInsn = ASMAPI.findFirstMethodCall(methodNode, ASMAPI.MethodType.VIRTUAL, "net/minecraft/fluid/FluidState", ASMAPI.mapMethod('func_206884_a'), "(Lnet/minecraft/tags/ITag;)Z");
                            callInsn = ASMAPI.findFirstInstructionAfter(methodNode, -1, methodNode.instructions.indexOf(callInsn) + 1);
                            var insn = ASMAPI.findFirstInstruction(methodNode, ASMAPI.Opcodes.RETURN);
                            return methodNode;
                        }
                    }
                };
            }
            """.trimIndent()
        )
        asmDir.resolve("mouse_patch.js").writeText(
            """
            function initializeCoreMod() {
                var ASMAPI = Java.type('net.minecraftforge.coremod.api.ASMAPI');
                var Opcodes = Java.type('org.objectweb.asm.Opcodes');
                var VarInsnNode = Java.type('org.objectweb.asm.tree.VarInsnNode');
                return {
                    'mouse': {
                        'target': {
                            'type': 'METHOD',
                            'class': 'net.minecraft.client.MouseHelper',
                            'methodName': 'func_198028_a',
                            'methodDesc': '()V'
                        },
                        'transformer': function(methodNode) {
                            return [
                                new VarInsnNode(Opcodes.DLOAD, 3),
                                new VarInsnNode(Opcodes.DLOAD, 7),
                                new VarInsnNode(Opcodes.DSTORE, 9),
                                new VarInsnNode(Opcodes.DSTORE, 11)
                            ];
                        }
                    }
                };
            }
            """.trimIndent()
        )
        asmDir.resolve("light_patch.js").writeText(
            """
            function initializeCoreMod() {
                var Opcodes = Java.type('org.objectweb.asm.Opcodes');
                var VarInsnNode = Java.type('org.objectweb.asm.tree.VarInsnNode');
                return {
                    'light': {
                        'target': {
                            'type': 'METHOD',
                            'class': 'net.minecraft.client.renderer.LightTexture',
                            'methodName': 'func_205106_a',
                            'methodDesc': '(F)V'
                        },
                        'transformer': function(methodNode) {
                            return new VarInsnNode(Opcodes.FSTORE, 6);
                        }
                    }
                };
            }
            """.trimIndent()
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/capmodel").createDirectories()
        pkgDir.resolve("SampleCapMod.java").writeText(
            """
            package com.example.capmodel;
            import net.minecraft.fluid.Fluid;
            import net.minecraft.nbt.INBT;
            import net.minecraft.tags.ITag;
            import net.minecraft.util.Direction;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.common.capabilities.CapabilityManager;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.config.ModConfig;
            import net.minecraftforge.fml.config.ModConfig.Type;
            @Mod("capmodel")
            public class SampleCapMod {
                public SampleCapMod() {
                    CapabilityManager.INSTANCE.register(MyCap.class, new MyStorage(), MyCap::new);
                }
                public void onConfig(ModConfig.ModConfigEvent event, ModConfig.Loading loading, ModConfig.Reloading reloading, Type t) {}
                public static boolean checkTag(ITag<Fluid> tag) { return tag != null; }
                public static class MyCap {}
                public static class MyStorage implements Capability.IStorage<MyCap> {
                    @Override public INBT writeNBT(Capability<MyCap> c, MyCap i, Direction s) { return null; }
                    @Override public void readNBT(Capability<MyCap> c, MyCap i, Direction s, INBT n) {}
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleArmorModel.java").writeText(
            """
            package com.example.capmodel;
            import net.minecraft.client.renderer.entity.model.BipedModel;
            import net.minecraft.client.renderer.model.ModelRenderer;
            import net.minecraft.entity.LivingEntity;
            public class SampleArmorModel extends BipedModel<LivingEntity> {
                private final ModelRenderer customPart;
                public SampleArmorModel() {
                    super(0.5F, 0.0F, 64, 64);
                    this.customPart = new ModelRenderer(this, 0, 16);
                    this.customPart.addBox(-2.0F, 0.0F, -2.0F, 4, 12, 4);
                    this.bipedHead.addChild(this.customPart);
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val jsAfter = asmDir.resolve("sample_patch.js").readText()
        assertTrue("net.minecraft.world.entity.Entity" in jsAfter, jsAfter)
        assertTrue("'m_8119_'" in jsAfter, jsAfter)
        assertTrue("(Lnet/minecraft/tags/TagKey;)Z" in jsAfter, jsAfter)
        assertTrue("if (callInsn == null) { return methodNode; }" in jsAfter, jsAfter)
        assertTrue("if (insn == null) { return methodNode; }" in jsAfter, jsAfter)

        val mouseJsAfter = asmDir.resolve("mouse_patch.js").readText()
        assertTrue("new VarInsnNode(Opcodes.DLOAD, 3)" in mouseJsAfter, mouseJsAfter)
        assertTrue("new VarInsnNode(Opcodes.DLOAD, 9)" in mouseJsAfter, mouseJsAfter)
        assertTrue("new VarInsnNode(Opcodes.DSTORE, 11)" in mouseJsAfter, mouseJsAfter)
        assertTrue("new VarInsnNode(Opcodes.DSTORE, 13)" in mouseJsAfter, mouseJsAfter)

        val lightJsAfter = asmDir.resolve("light_patch.js").readText()
        assertTrue("new VarInsnNode(Opcodes.FSTORE, 6)" in lightJsAfter, lightJsAfter)

        val capModAfter = pkgDir.resolve("SampleCapMod.java").readText()
        assertTrue("CapabilityStorageSupport.register(" in capModAfter, capModAfter)
        assertTrue("CapabilityStorageSupport::registerCapabilities" in capModAfter, capModAfter)
        assertTrue("implements CapabilityStorageSupport.Storage<MyCap>" in capModAfter, capModAfter)
        assertTrue("import net.minecraftforge.fml.event.config.ModConfigEvent;" in capModAfter, capModAfter)
        assertTrue("public void onConfig(ModConfigEvent event, ModConfigEvent.Loading loading, ModConfigEvent.Reloading reloading, Type t)" in capModAfter, capModAfter)
        assertTrue("public static boolean checkTag(TagKey<Fluid> tag)" in capModAfter, capModAfter)

        val armorAfter = pkgDir.resolve("SampleArmorModel.java").readText()
        assertTrue("ModelPartSupport.createHumanoidRoot(0.5F)" in armorAfter, armorAfter)
        assertTrue("ModelPartSupport.create(this, 0, 16)" in armorAfter, armorAfter)
        assertTrue("ModelPartSupport.addBox(" in armorAfter, armorAfter)
        assertTrue("ModelPartSupport.addChild(this.head, this.customPart)" in armorAfter, armorAfter)

        assertTrue(Files.isRegularFile(pkgDir.resolve("CapabilityStorageSupport.java")))
        assertTrue(Files.isRegularFile(pkgDir.resolve("ModelPartSupport.java")))
    }

    @Test fun `redirect ordinal decollision and inject parameter alignment work on merged 1_18_2 targets`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val modDir = temp.resolve("redirectmod").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val metaInf = modDir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[36,)\"\n[[mods]]\nmodId=\"redir\"\nversion=\"1.0\"\n")
        modDir.resolve("src/main/resources/mixins.redir.json").writeText(
            """
            {
              "required": true,
              "package": "com.example.redir",
              "compatibilityLevel": "JAVA_8",
              "mixins": [
                "CommonMixin",
                "OverlayMixin"
              ]
            }
            """.trimIndent()
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/redir").createDirectories()
        pkgDir.resolve("CommonMixin.java").writeText(
            """
            package com.example.redir;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(targets = "com.example.dep.CommonTarget")
            public class CommonMixin {}
            """.trimIndent()
        )
        pkgDir.resolve("OverlayMixin.java").writeText(
            """
            package com.example.redir;
            import com.mojang.blaze3d.matrix.MatrixStack;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.renderer.WorldRenderer;
            import net.minecraft.client.world.ClientWorld.ClientWorldInfo;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.Redirect;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(WorldRenderer.class)
            public class OverlayMixin {
                @Redirect(method = "renderSky", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;color3f(FFF)V", ordinal = 0))
                private void redirColor3(float r, float g, float b) {
                    RenderSystem.color3f(r, g, b);
                }
                @Redirect(method = "renderSky", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/ClientWorld${'$'}ClientWorldInfo;getHorizonHeight()D"))
                private double redirHorizon(ClientWorldInfo info) {
                    return info.getHorizonHeight();
                }
                @Inject(method = "renderClouds", at = @At("HEAD"))
                private void onClouds(MatrixStack matrixStack, double x, double y, double z, CallbackInfo ci) {
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val after = pkgDir.resolve("OverlayMixin.java").readText()
        assertTrue("Lcom/mojang/blaze3d/systems/RenderSystem;setShaderColor(FFFF)V" in after, after)
        assertTrue("private void redirColor3(float r, float g, float b, float mpArg3)" in after, after)
        assertTrue("RenderSystem.setShaderColor(r, g, b, mpArg3)" in after, after)
        assertTrue("private double redirHorizon(ClientLevelData info, LevelHeightAccessor mpArg1)" in after, after)
        assertTrue("info.getHorizonHeight(mpArg1)" in after, after)
        assertTrue("private void onClouds(PoseStack matrixStack, Matrix4f mpArg1, float mpArg2, double x, double y, double z, CallbackInfo ci)" in after, after)

        val mixinJsonAfter = modDir.resolve("src/main/resources/mixins.redir.json").readText()
        assertTrue("\"OverlayMixin\"" in mixinJsonAfter && "\"client\"" in mixinJsonAfter, mixinJsonAfter)
        val clientSection = mixinJsonAfter.substringAfter("\"client\"")
        val mixinsSection = mixinJsonAfter.substringAfter("\"mixins\"").substringBefore("\"client\"")
        assertTrue("\"CommonMixin\"" in mixinsSection, mixinJsonAfter)
        assertFalse("\"OverlayMixin\"" in mixinsSection, mixinJsonAfter)
        assertTrue("\"OverlayMixin\"" in clientSection, mixinJsonAfter)

        // Dependency JAR AT extraction & build.gradle wiring (without polluting src/main/resources/META-INF/accesstransformer.cfg)
        val libsDir = modDir.resolve("libs").createDirectories()
        val depJar = libsDir.resolve("example-dep-1.0.jar")
        ZipOutputStream(Files.newOutputStream(depJar)).use { zos ->
            zos.putNextEntry(ZipEntry("META-INF/accesstransformer.cfg"))
            zos.write("public net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator f_188604_ # noises\n".toByteArray())
            zos.closeEntry()
        }
        val gradlePass = Forge1165To1182GradleBuildPass(Forge1165SdkContext(sdkPair = sdkPair))
        val passRes = gradlePass.apply(modDir)
        assertEquals(0, passRes.errors.size, passRes.errors.joinToString())
        val extractedAt = modDir.resolve("gradle/dependency-accesstransformer.cfg")
        assertTrue(Files.isRegularFile(extractedAt))
        assertTrue("f_188604_" in extractedAt.readText())
        val buildGradleAfter = modDir.resolve("build.gradle").readText()
        assertTrue("accessTransformers.from(file('gradle/dependency-accesstransformer.cfg'))" in buildGradleAfter, buildGradleAfter)
        assertFalse(Files.exists(metaInf.resolve("accesstransformer.cfg")))
    }

    @Test fun `kotlin-free gradle scripts strip unused kotlin plugin, fix mappings expressions, annotations, and build_properties`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val modDir = temp.resolve("gradlegeneric").createDirectories()
        modDir.resolve("build.properties").writeText("minecraft.version=1.16.5\nsnapshot_mappings=complete-20201028-1.16.4\n")
        modDir.resolve("gradle.properties").writeText("org.gradle.jvmargs=-Xmx3G\norg.gradle.java.home=C:\\\\Program Files\\\\Java\\\\jdk1.8.0_202\nmc_version=1.16.5\n")
        val libsDep = temp.resolve("fakelibs").createDirectories().resolve("examplelib-1.18.2-3.5.0.0.jar")
        ZipOutputStream(Files.newOutputStream(libsDep)).use { zos ->
            zos.putNextEntry(ZipEntry("META-INF/mods.toml"))
            zos.write("modLoader=\"javafml\"\n[[mods]] #mandatory\nmodId=\"examplelib\"\nversion=\"1.18.2-3.5.0.0\"\n".toByteArray())
            zos.closeEntry()
        }
        val metaInf = modDir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("mods.toml").writeText(
            """
            modLoader = "javafml"
            loaderVersion = "[36,)"
            [[mods]]
            modId = "gradlegeneric"
            version = "1.0"
            [[dependencies.gradlegeneric]]
            modId = "examplelib"
            versionRange = "[1.16.5-3.5.0.0,)"
            """.trimIndent()
        )
        modDir.resolve("build.gradle").writeText(
            """
            plugins {
                id "org.jetbrains.kotlin.jvm" version "1.4.31"
            }
            apply plugin: 'net.minecraftforge.gradle'
            sourceSets {
                main.kotlin.srcDirs += 'src/main/kotlin'
            }
            repositories {
                flatDir { dirs 'runtimeMods' }
            }
            minecraft {
                mappings channel: 'snapshot', version: buildProps["snapshot_mappings"]
                runs {
                    server {
                        resource sourceSets.main.resources
                    }
                }
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
                implementation 'org.jetbrains:annotations:18.0.0'
                implementation "org.jetbrains.kotlin:kotlin-stdlib-jdk8"
                annotationProcessor("org.spongepowered:mixin:0.8.3-SNAPSHOT-patched:processor")
                // runtimeOnly fg.deobf("mezz.jei:jei-1.16.5:7.0.0")
            }
            def link = "https://example.com/${'$'}{secretProps.repsy.user}"
            repositories {
                if (secretProps != null) { maven { url link; credentials { username secretProps.repsy.user } } }
            }
            """.trimIndent()
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/gg").createDirectories()
        pkgDir.resolve("ModMain.java").writeText("package com.example.gg;\npublic class ModMain {}\n")

        val pass = Forge1165To1182GradleBuildPass(Forge1165SdkContext(sdkPair = SdkPair.resolve(sdkBundle, MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")), allowExperimental = true))))
        val result = pass.apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString())

        val gradleAfter = modDir.resolve("build.gradle").readText()
        assertFalse("org.jetbrains.kotlin.jvm" in gradleAfter, gradleAfter)
        assertFalse("kotlin.srcDirs" in gradleAfter, gradleAfter)
        assertFalse("kotlin-stdlib" in gradleAfter, gradleAfter)
        assertFalse("resource sourceSets" in gradleAfter, gradleAfter)
        assertTrue("mappings channel: 'official', version: '1.18.2'" in gradleAfter, gradleAfter)
        assertTrue("org.jetbrains:annotations:23.0.0" in gradleAfter, gradleAfter)
        assertTrue("org.spongepowered:mixin:0.8.5:processor" in gradleAfter, gradleAfter)
        assertTrue("project.findProperty('secretProps')?.repsy?.user" in gradleAfter, gradleAfter)
        assertTrue("project.findProperty('secretProps') != null" in gradleAfter, gradleAfter)

        val staged = listOf(Forge1165To1182GradleBuildPass.StagedLib("stub.jar", "other", "blank:other:1.0"))
        val withLibs = pass.rewriteBuildGradle(gradleAfter, hasMixinConfig = false, atPaths = emptyList(), stagedLibs = staged, hasKotlinSources = false)
        assertTrue("flatDir { dir 'libs' }" in withLibs, withLibs)

        val pairedGradle = "dependencies {\n    runtimeOnly fg.deobf(\"com.foo:other:1.0\")\n    compileOnly fg.deobf(\"com.foo:other:1.0:api\")\n}\n"
        val withPaired = pass.rewriteBuildGradle(pairedGradle, hasMixinConfig = false, atPaths = emptyList(), stagedLibs = staged, hasKotlinSources = false)
        assertTrue("implementation fg.deobf('blank:other:1.0')" in withPaired, withPaired)
        assertTrue("// replaced by staged 1.18.2 lib: compileOnly" in withPaired, withPaired)

        val propsAfter = modDir.resolve("gradle.properties").readText()
        assertFalse(Regex("""(?m)^org\.gradle\.java\.home=""").containsMatchIn(propsAfter), propsAfter)
        assertTrue("mc_version=1.18.2" in propsAfter, propsAfter)

        assertTrue("minecraft.version=1.18.2" in modDir.resolve("build.properties").readText())
    }

    @Test fun `catalog guard, block entity renderers, events, render types, and 1_18_2 structure worldgen migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val m = Forge1165To1182Mappings.INSTANCE
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val targetIdx = Forge1165SdkContext(sdkPair = sdkPair).targetIndex!!
        assertEquals("com.modlocal.Markers", m.mapClassName("com.modlocal.Markers", targetIdx, catalogPrefixes = setOf("net.otherext.lib")))
        assertEquals("com.modlocal.Storage", m.mapClassName("com.modlocal.Storage", targetIdx, catalogPrefixes = setOf("net.otherext.lib")))
        assertEquals("com.otherext.util.Helper\$promise", m.mapClassName("com.otherext.util.Helper\$promise", targetIdx, catalogPrefixes = setOf("com.otherext")))

        val modDir = temp.resolve("worldgenmod").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/wg").createDirectories()

        pkgDir.resolve("SampleRenderer.java").writeText(
            """
            package com.example.wg;
            import com.mojang.blaze3d.matrix.MatrixStack;
            import net.minecraft.client.renderer.IRenderTypeBuffer;
            import net.minecraft.client.renderer.tileentity.TileEntityRenderer;
            import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
            import net.minecraft.tileentity.TileEntity;
            public class SampleRenderer extends TileEntityRenderer<TileEntity> {
                public SampleRenderer(TileEntityRendererDispatcher disp) { super(disp); }
                @Override public void render(TileEntity te, float pt, MatrixStack ms, IRenderTypeBuffer buf, int l, int o) {}
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleRenderTypes.java").writeText(
            """
            package com.example.wg;
            import net.minecraft.client.renderer.RenderState;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
            import net.minecraft.client.renderer.vertex.VertexFormat;
            import net.minecraft.util.Util;
            public class SampleRenderTypes extends RenderType {
                private SampleRenderTypes(String n, VertexFormat f, int m, int b, boolean d, boolean s, Runnable a, Runnable c) {
                    super(n, f, m, b, d, s, a, c);
                }
                public static State tuned() {
                    return Util.make(State.getBuilder(), state -> state.setAlphaState(RenderState.DEFAULT_ALPHA)).build(true);
                }
                public static RenderType directType() {
                    return RenderType.makeType("sample", DefaultVertexFormats.POSITION_TEX, 7, 256, false, false, State.getBuilder().build(true));
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleClientEvents.java").writeText(
            """
            package com.example.wg;
            import static java.util.Collections.emptyList;
            import static net.minecraft.advancements.criterion.EntityPredicate.AndPredicate;
            import net.minecraft.entity.player.ServerPlayerEntity;
            import net.minecraft.util.math.ChunkPos;
            import net.minecraft.world.server.*;
            import net.minecraftforge.client.event.DrawHighlightEvent;
            import net.minecraftforge.client.event.RenderGameOverlayEvent;
            import net.minecraftforge.fml.util.ThreeConsumer;
            public class SampleClientEvents {
                public ThreeConsumer<String, String, String> tc;
                public Object anyPred = AndPredicate.ANY;
                public void onDraw(DrawHighlightEvent ev) {}
                public void onOverlay(RenderGameOverlayEvent.Post ev) {
                    if (ev.getType() == RenderGameOverlayEvent.ElementType.HOTBAR) {
                        ev.getMatrixStack();
                    }
                }
                public void sendAll(Object src, ChunkPos pos) {
                    ((ServerChunkProvider) src).chunkMap.getTrackingPlayers(pos, false).filter(p -> p != null).forEach(p -> {});
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleBlock.java").writeText(
            """
            package com.example.wg;
            import net.minecraft.block.AbstractBlock;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockState;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.world.IBlockReader;
            import net.minecraftforge.common.ToolType;
            import java.util.function.BiFunction;
            public class SampleBlock extends Block {
                private final BiFunction<BlockState, IBlockReader, TileEntity> factory;
                public SampleBlock(AbstractBlock.Properties props, BiFunction<BlockState, IBlockReader, TileEntity> factory) {
                    super(props);
                    this.factory = factory;
                }
                public boolean hasTileEntity(BlockState state) { return true; }
                public TileEntity createTileEntity(BlockState state, IBlockReader world) { return factory.apply(state, world); }
                public ToolType getHarvestTool(BlockState state) { return ToolType.PICKAXE; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleStructure.java").writeText(
            """
            package com.example.wg;
            import com.mojang.serialization.Codec;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.MutableBoundingBox;
            import net.minecraft.util.registry.DynamicRegistries;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.biome.Biome.Category;
            import net.minecraft.world.gen.ChunkGenerator;
            import net.minecraft.world.gen.Heightmap;
            import net.minecraft.world.gen.feature.NoFeatureConfig;
            import net.minecraft.world.gen.feature.structure.Structure;
            import net.minecraft.world.gen.feature.structure.StructureStart;
            import net.minecraft.world.gen.feature.template.TemplateManager;
            import java.util.Set;
            public class SampleStructure extends Structure<NoFeatureConfig> {
                public SampleStructure(Codec<NoFeatureConfig> codec) { super(codec); }
                @Override public IStartFactory<NoFeatureConfig> getStartFactory() { return Start::new; }
                public static class Start extends StructureStart<NoFeatureConfig> {
                    public Start(Structure<NoFeatureConfig> s, int x, int z, MutableBoundingBox b, int r, long seed) { super(s, x, z, b, r, seed); }
                    public void func_230364_a_(DynamicRegistries regs, ChunkGenerator chunkGenerator, TemplateManager tm, int chunkX, int chunkZ, Biome b, NoFeatureConfig cfg) {
                        int y = chunkGenerator.getFirstFreeHeight(chunkX << 4, chunkZ << 4, Heightmap.Type.WORLD_SURFACE_WG);
                        Set<Biome> biomes = chunkGenerator.getBiomeSource().getBiomesWithin(chunkX << 4, y, chunkZ << 4, 8);
                        boolean ocean = biomes.stream().anyMatch(bio -> bio.getCategory() == Category.OCEAN);
                        this.calculateBoundingBox();
                    }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SamplePiece.java").writeText(
            """
            package com.example.wg;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.ChunkPos;
            import net.minecraft.util.math.MutableBoundingBox;
            import net.minecraft.world.ISeedReader;
            import net.minecraft.world.gen.ChunkGenerator;
            import net.minecraft.world.gen.Heightmap;
            import net.minecraft.world.gen.feature.structure.IStructurePieceType;
            import net.minecraft.world.gen.feature.structure.StructureManager;
            import net.minecraft.world.gen.feature.structure.StructurePiece;
            import net.minecraft.world.gen.feature.template.TemplateManager;
            import java.util.Random;
            public class SamplePiece extends StructurePiece {
                public SamplePiece(IStructurePieceType t, BlockPos a, BlockPos b) {
                    super(t, 0);
                    boundingBox = new MutableBoundingBox(a, b);
                }
                public SamplePiece(TemplateManager tm, CompoundNBT nbt) { super(null, nbt); }
                protected void addAdditionalSaveData(CompoundNBT tag) {}
                @Override public boolean postProcess(ISeedReader w, StructureManager sm, ChunkGenerator cg, Random r, MutableBoundingBox box, ChunkPos cp, BlockPos pos) {
                    int h = cg.getFirstFreeHeight(0, 0, Heightmap.Type.WORLD_SURFACE_WG);
                    return true;
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleWildcardTrigger.java").writeText(
            """
            package com.example.wg;
            import net.minecraft.advancements.criterion.*;
            public class SampleWildcardTrigger {
                public Object getAny(EntityPredicate.AndPredicate p) {
                    return EntityPredicate.AndPredicate.ANY;
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val renAfter = pkgDir.resolve("SampleRenderer.java").readText()
        assertTrue("implements BlockEntityRenderer<BlockEntity>" in renAfter, renAfter)
        assertTrue("BlockEntityRendererProvider.Context disp" in renAfter, renAfter)
        assertFalse("super(disp)" in renAfter, renAfter)

        val rtAfter = pkgDir.resolve("SampleRenderTypes.java").readText()
        assertTrue("VertexFormat.Mode m" in rtAfter, rtAfter)
        assertFalse("setAlphaState" in rtAfter, rtAfter)
        assertTrue("state -> {" in rtAfter, rtAfter)
        assertTrue("setShaderState(new RenderStateShard.ShaderStateShard(GameRenderer::getPositionTexShader))" in rtAfter, rtAfter)
        assertTrue("import net.minecraft.client.renderer.GameRenderer;" in rtAfter, rtAfter)
        assertTrue("import net.minecraft.client.renderer.RenderStateShard;" in rtAfter, rtAfter)

        val evtAfter = pkgDir.resolve("SampleClientEvents.java").readText()
        assertTrue("TriConsumer<String, String, String>" in evtAfter, evtAfter)
        assertTrue("DrawSelectionEvent" in evtAfter, evtAfter)
        assertTrue("Composite" in evtAfter, evtAfter)
        assertTrue("import static java.util.Collections.emptyList;" in evtAfter, evtAfter)
        assertTrue("import static net.minecraft.advancements.critereon.EntityPredicate.Composite;" in evtAfter, evtAfter)
        assertTrue("RenderGameOverlayEvent.PostLayer" in evtAfter, evtAfter)
        assertTrue("ForgeIngameGui.HOTBAR_ELEMENT" in evtAfter, evtAfter)
        assertTrue("((ServerChunkCache) src)" in evtAfter, evtAfter)
        assertTrue(".stream().filter(" in evtAfter, evtAfter)

        val blkAfter = pkgDir.resolve("SampleBlock.java").readText()
        assertTrue("BiFunction<BlockPos, BlockState, BlockEntity>" in blkAfter, blkAfter)
        assertTrue("newBlockEntity(BlockPos pos, BlockState state)" in blkAfter, blkAfter)
        assertTrue("factory.apply(pos, state)" in blkAfter, blkAfter)
        assertFalse("getHarvestTool" in blkAfter, blkAfter)

        val structAfter = pkgDir.resolve("SampleStructure.java").readText()
        assertTrue("PieceGeneratorSupplier.simple" in structAfter, structAfter)
        assertTrue("private static void generatePieces(" in structAfter, structAfter)
        assertTrue("Set<Holder<Biome>>" in structAfter, structAfter)
        assertTrue("Biome.getBiomeCategory(bio)" in structAfter, structAfter)
        assertTrue("getFirstFreeHeight(chunkX << 4, chunkZ << 4, Heightmap.Types.WORLD_SURFACE_WG, heightAccessor)" in structAfter, structAfter)
        assertFalse("getStartFactory" in structAfter, structAfter)

        val pieceAfter = pkgDir.resolve("SamplePiece.java").readText()
        assertTrue("BoundingBox.fromCorners(a, b)" in pieceAfter, pieceAfter)
        assertTrue("StructurePieceSerializationContext context, CompoundTag nbt" in pieceAfter, pieceAfter)
        assertTrue("addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag)" in pieceAfter, pieceAfter)
        assertTrue("public void postProcess(" in pieceAfter, pieceAfter)
        assertTrue("cg.getFirstFreeHeight(0, 0, Heightmap.Types.WORLD_SURFACE_WG, w)" in pieceAfter, pieceAfter)

        val trigAfter = pkgDir.resolve("SampleWildcardTrigger.java").readText()
        assertTrue("EntityPredicate.Composite p" in trigAfter, trigAfter)
        assertTrue("EntityPredicate.Composite.ANY" in trigAfter, trigAfter)
    }

    @Test fun `removed catalog marker interface on @Mod injects catalog setup call in constructor`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)!!

        val cp = javassist.ClassPool(true)
        cp.appendClassPath(sdkPair.target.toString())
        val cc = cp.makeClass("com.example.extapi.ExtCoreAPI")
        cc.addMethod(javassist.CtNewMethod.make("public static void setup(Object mod) {}", cc))
        cc.addMethod(
            javassist.CtNewMethod.make(
                "public static java.util.function.Consumer emptyTuner() { return null; }",
                cc,
            )
        )
        cc.addMethod(
            javassist.CtNewMethod.make(
                "public static net.minecraft.client.renderer.RenderType rtTextured(net.minecraft.resources.ResourceLocation id, com.mojang.blaze3d.vertex.VertexFormat\$Mode m, com.mojang.blaze3d.vertex.VertexFormat f, net.minecraft.resources.ResourceLocation tex, java.util.function.Consumer c) { return null; }",
                cc,
            )
        )
        val classBytes = cc.toBytecode()

        val catDir = Files.createTempDirectory("modporter-extcat").also { it.toFile().deleteOnExit() }
        val extJar = catDir.resolve("maven/com/example/extapi/1.0/extapi-1.0.jar").also { it.parent.createDirectories(); it.toFile().deleteOnExit() }
        ZipOutputStream(extJar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("com/example/extapi/ExtCoreAPI.class"))
            zip.write(classBytes)
            zip.closeEntry()
        }
        val receipt = catDir.resolve("receipt.json").also { it.writeText("{}") }
        fun sha(f: Path) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        val manifest = catDir.resolve("ports.json").also {
            it.writeText(
                """
                {"schemaVersion":1,"candidates":[{"sourceModule":"example:extapi","targetPlatform":"forge@1.18.2","coordinate":"com.example:extapi:1.0",
                 "repository":"maven","sha256":"${sha(extJar)}","upstreamUrl":"https://example.invalid/extapi","sourceRevision":"${"a".repeat(40)}",
                 "license":"MIT","packagePrefixes":["com.example.extapi."],"validationReceipt":"receipt.json","validationReceiptSha256":"${sha(receipt)}"}]}
                """.trimIndent()
            )
        }
        val catalog = PortCandidateCatalog.load(manifest)

        val modDir = temp.resolve("extmod").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val pkgDir = modDir.resolve("src/main/java/com/sample/extmod").createDirectories()
        pkgDir.resolve("SampleMod.java").writeText(
            """
            package com.sample.extmod;
            import com.example.extapi.ExtMod;
            import com.example.extapi.ExtCoreAPI;
            import net.minecraft.client.renderer.RenderState;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.fml.common.Mod;
            @Mod("sample")
            public class SampleMod implements ExtMod {
                public SampleMod() {}
                public static RenderType rtA(ResourceLocation rl) {
                    return ExtCoreAPI.rtTextured(rl, com.example.extapi.GLDrawMode.QUADS, DefaultVertexFormats.POSITION_COLOR_TEX, rl, ExtCoreAPI.emptyTuner());
                }
                public static RenderType rtB(ResourceLocation rl) {
                    return ExtCoreAPI.rtTextured(rl, com.example.extapi.GLDrawMode.QUADS, DefaultVertexFormats.POSITION_COLOR_TEX, rl, builder -> builder.setTransparencyState(RenderState.TRANSLUCENT_TRANSPARENCY));
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(
            modDir,
            ctx,
            PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val modAfter = pkgDir.resolve("SampleMod.java").readText()
        assertFalse("implements ExtMod" in modAfter, modAfter)
        assertFalse("com.example.extapi.ExtMod" in modAfter, modAfter)
        assertTrue("import com.example.extapi.ExtCoreAPI;" in modAfter, modAfter)
        assertTrue("ExtCoreAPI.setup(this);" in modAfter, modAfter)
        assertTrue("ExtCoreAPI.emptyTuner().andThen(b -> b.setShaderState(new RenderStateShard.ShaderStateShard(GameRenderer::getPositionColorTexShader)))" in modAfter, modAfter)
        assertTrue("builder.setShaderState(new RenderStateShard.ShaderStateShard(GameRenderer::getPositionColorTexShader));" in modAfter, modAfter)
        assertTrue("RenderStateShard.TRANSLUCENT_TRANSPARENCY" in modAfter, modAfter)

        val ctxWithCat = Forge1165SdkContext(sdkPair = sdkPair, portCandidates = catalog)
        assertTrue("com.example.extapi" in ctxWithCat.targetIndex!!.catalogPrefixes)
        assertEquals("com.example.extapi.ExtCoreAPI", Forge1165To1182Mappings.INSTANCE.mapClassName("com.example.extapi.ExtCoreAP", ctxWithCat.targetIndex))
        assertEquals("com.example.extapi.ExtCoreAPI", Forge1165To1182Mappings.INSTANCE.mapClassName("com.example.extapi1u.ExtCoreAPI", ctxWithCat.targetIndex))
        assertEquals("com.example.otherapp.ExtCoreAPI", Forge1165To1182Mappings.INSTANCE.mapClassName("com.example.otherapp.ExtCoreAPI", ctxWithCat.targetIndex))
        assertEquals("com.sample.local.ExtCoreAP", Forge1165To1182Mappings.INSTANCE.mapClassName("com.sample.local.ExtCoreAP", ctxWithCat.targetIndex))
    }

    @Test fun `entity, block entity, random pos, shroom, and worldgen 1182 contracts rewrite cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)

        val modDir = temp.resolve("entityworldgen").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }\nmappings channel: 'official', version: '1.16.5'\n")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/ewg").createDirectories()

        pkgDir.resolve("SampleTileEntity.java").writeText(
            """
            package com.example.ewg;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            public class SampleTileEntity extends BlockEntity {
                public SampleTileEntity(BlockEntityType<?> t) { super(t); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleContainerBlock.java").writeText(
            """
            package com.example.ewg;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.BaseEntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            public class SampleContainerBlock extends BaseEntityBlock {
                public SampleContainerBlock(BlockBehaviour.Properties p) { super(p); }
                @Override
                public BlockEntity newBlockEntity(BlockGetter level) {
                    return new SampleTileEntity();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleShroom.java").writeText(
            """
            package com.example.ewg;
            import java.util.Random;
            import net.minecraft.core.BlockPos;
            import net.minecraft.data.worldgen.Features;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.block.MushroomBlock;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
            public class SampleShroom extends MushroomBlock {
                public SampleShroom(BlockBehaviour.Properties props) { super(props); }
                public void check(BlockState s, ServerLevel lvl, BlockPos pos, Random r) {
                    if (this.getBlock().equals(this)) {
                        ConfiguredFeature<?, ?> cf = Features.HUGE_RED_MUSHROOM;
                        cf.place(lvl, lvl.getChunkSource().getGenerator(), r, pos);
                    }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleMob.java").writeText(
            """
            package com.example.ewg;
            import java.util.List;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.particles.DustParticleOptions;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.util.Mth;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.PathfinderMob;
            import net.minecraft.entity.ai.controller.MovementController;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            import net.minecraft.world.entity.ai.util.RandomPos;
            import net.minecraft.entity.item.ArmorStandEntity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.pathfinder.WalkAndSwimNodeProcessor;
            import net.minecraft.world.phys.Vec3;
            public class SampleMob extends PathfinderMob {
                public SampleMob(EntityType<? extends PathfinderMob> t, Level l) { super(t, l); }
                class InnerMove extends MovementController {
                    InnerMove() { super(SampleMob.this); }
                    public double checkOuterX() {
                        MovementController.Action act = MovementController.Action.WAIT;
                        return SampleMob.this.getX() + act.ordinal();
                    }
                }
                @Override
                public boolean causeFallDamage(float dist, float mult) {
                    return super.causeFallDamage(dist, mult);
                }
                public void exerciseAll(Level lvl, BlockPos pos, Vec3 v, ItemStack stack, Block blk, SampleTileEntity te, BlockState st, CompoundTag tag, ArmorStandEntity ArmorStandEntity) {
                    double d0 = 4.0D;
                    float root = Mth.sqrt(d0);
                    ArmorStandEntity.getHeadPose();
                    DustParticleOptions dust = new DustParticleOptions(0.1F, 0.2F, 0.3F, 1.0F);
                    TargetingConditions tc = new TargetingConditions().allowUnseeable();
                    TargetingConditions tcDef = TargetingConditions.DEFAULT;
                    WalkAndSwimNodeProcessor np = new WalkAndSwimNodeProcessor();
                    boolean sight = this.canSee(this);
                    boolean ridden = this.hasPassenger(Player.class);
                    boolean near = pos.closerThan(v, 2.0D);
                    boolean fish = stack.getItem().isIn(ItemTags.FISHES);
                    boolean grow = blk.isIn(BlockTags.BEE_GROWABLES);
                    Entity self = this.getEntity();
                    Vec3 above = RandomPos.getAboveLandPos(this, 8, 7, v, 1.5F, 2, 1);
                    Vec3 air = RandomPos.getAirPos(this, 8, 4, -2, v, 1.5D);
                    Vec3 land = RandomPos.getLandPos(this, 10, 5);
                    List<Entity> mobs = lvl.getEntitiesOfClass(LivingEntity.class, this.getBoundingBox().inflate(2.0D));
                    te.load(st, tag);
                    CompoundTag saved = te.save(new CompoundTag());
                    boolean cold = Helper.takeBiome(lvl.getBiome(pos));
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("Helper.java").writeText(
            """
            package com.example.ewg;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraftforge.common.BiomeDictionary;
            public class Helper {
                public static boolean takeBiome(Biome b) { return b != null; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleArmorLayer.java").writeText(
            """
            package com.example.ewg;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.model.SkeletonModel;
            import net.minecraft.client.renderer.block.BlockRenderDispatcher;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.state.BlockState;
            import com.mojang.blaze3d.vertex.PoseStack;
            public class SampleArmorLayer<T extends LivingEntity> {
                private final HumanoidModel<T> armor = new HumanoidModel<>(1.0F);
                private final SkeletonModel<?> skel = new SkeletonModel<>(0.25F, true);
                public HumanoidModel<T> hook(T e, ItemStack s, EquipmentSlot slot, HumanoidModel<T> def) {
                    return net.minecraftforge.client.ForgeHooksClient.getArmorModel(e, s, slot, def);
                }
                public void draw(BlockRenderDispatcher brd, BlockState st, PoseStack ps, MultiBufferSource buf, int l, int o) {
                    brd.renderBlock(st, ps, buf, l, o);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleWorld.java").writeText(
            """
            package com.example.ewg;
            import net.minecraft.data.worldgen.features.FeatureUtils;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.gen.blockplacer.SimpleBlockPlacer;
            import net.minecraft.world.level.levelgen.GenerationStep;
            import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
            import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
            import net.minecraft.world.level.levelgen.feature.Feature;
            import net.minecraft.world.level.levelgen.feature.StructureFeature;
            import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
            import net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration;
            import net.minecraft.world.level.levelgen.feature.stateproviders.SimpleStateProvider;
            import net.minecraft.world.level.block.Blocks;
            import net.minecraft.world.gen.settings.StructureSeparationSettings;
            import net.minecraftforge.event.world.BiomeLoadingEvent;
            public class SampleWorld {
                public static Object makePatch() {
                    return new ConfiguredFeature<>(Feature.RANDOM_PATCH,
                        new RandomPatchConfiguration.Builder(new SimpleStateProvider(Blocks.DIRT.defaultBlockState()), SimpleBlockPlacer.INSTANCE).tries(8).noProjection().build())
                        .decorated(FeatureUtils.Placements.HEIGHTMAP_DOUBLE_SQUARE).chance(2);
                }
                public static void setup(StructureFeature<?> sf, BiomeLoadingEvent evt, ResourceKey<NoiseGeneratorSettings> key) {
                    addSep(key, sf, new StructureSeparationSettings(10, 5, 123));
                    StructureFeature.STRUCTURES_REGISTRY.put("sample", sf);
                    Object cfg = sf.configured(FeatureConfiguration.NONE);
                    evt.getGeneration().addStructureStart(null);
                }
                public static void addSep(ResourceKey<NoiseGeneratorSettings> preset, StructureFeature<?> s, StructureSeparationSettings settings) {
                    net.minecraft.data.BuiltinRegistries.NOISE_GENERATOR_SETTINGS.get(preset).structureSettings().structureConfig().put(s, settings);
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(
            modDir,
            routeCtx,
            PipelineOptions(offline = true, sdkPair = sdkPair),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val cbAfter = pkgDir.resolve("SampleContainerBlock.java").readText()
        assertTrue("public BlockEntity newBlockEntity(BlockPos pos, BlockState state)" in cbAfter, cbAfter)
        assertTrue("new SampleTileEntity(pos, state)" in cbAfter, cbAfter)

        val shroomAfter = pkgDir.resolve("SampleShroom.java").readText()
        assertTrue("TreeFeatures.HUGE_RED_MUSHROOM" in shroomAfter, shroomAfter)
        assertTrue("TreeFeatures.HUGE_RED_MUSHROOM.value()" in shroomAfter, shroomAfter)
        assertFalse("this.getBlock()" in shroomAfter, shroomAfter)

        val mobAfter = pkgDir.resolve("SampleMob.java").readText()
        assertTrue("MoveControl.Operation" in mobAfter, mobAfter)
        assertTrue("SampleMob.this.getX()" in mobAfter, mobAfter)
        assertFalse("getWantedX" in mobAfter, mobAfter)
        assertTrue("ArmorStand ArmorStandEntity" in mobAfter, mobAfter)
        assertTrue("ArmorStandEntity.getHeadPose()" in mobAfter, mobAfter)
        assertTrue("causeFallDamage(float dist, float mult, DamageSource mpDamageSource)" in mobAfter, mobAfter)
        assertTrue("Mth.sqrt((float) d0)" in mobAfter, mobAfter)
        assertTrue("new DustParticleOptions(new Vector3f(0.1F, 0.2F, 0.3F), 1.0F)" in mobAfter, mobAfter)
        assertTrue("TargetingConditions.forCombat().ignoreLineOfSight()" in mobAfter, mobAfter)
        assertTrue("TargetingConditions tcDef = TargetingConditions.forCombat();" in mobAfter, mobAfter)
        assertTrue("AmphibiousNodeEvaluator np = new AmphibiousNodeEvaluator(false);" in mobAfter, mobAfter)
        assertTrue("this.hasLineOfSight(this)" in mobAfter, mobAfter)
        assertTrue("this.getPassengers().stream().anyMatch(mpPassenger -> Player.class.isInstance(mpPassenger))" in mobAfter, mobAfter)
        assertTrue("pos.closerToCenterThan(v, 2.0D)" in mobAfter, mobAfter)
        assertTrue("stack.is(ItemTags.FISHES)" in mobAfter, mobAfter)
        assertTrue("blk.builtInRegistryHolder().is(BlockTags.BEE_GROWABLES)" in mobAfter, mobAfter)
        assertFalse("this.getEntity()" in mobAfter, mobAfter)
        assertTrue("HoverRandomPos.getPos(this, 8, 7, v.x, v.z, 1.5F, 2, 1)" in mobAfter, mobAfter)
        assertTrue("AirAndWaterRandomPos.getPos(this, 8, 4, -2, v.x, v.z, 1.5D)" in mobAfter, mobAfter)
        assertTrue("LandRandomPos.getPos(this, 10, 5)" in mobAfter, mobAfter)
        assertTrue("new java.util.ArrayList<>(lvl.getEntitiesOfClass(LivingEntity.class" in mobAfter, mobAfter)
        assertTrue("te.load(tag);" in mobAfter, mobAfter)
        assertTrue("te.saveWithoutMetadata();" in mobAfter, mobAfter)
        assertTrue("Helper.takeBiome(lvl.getBiome(pos).value())" in mobAfter, mobAfter)

        val armorAfter = pkgDir.resolve("SampleArmorLayer.java").readText()
        assertTrue("ModelPartSupport.createHumanoidRoot(1.0F)" in armorAfter, armorAfter)
        assertTrue("ModelPartSupport.createHumanoidRoot(0.25F)" in armorAfter, armorAfter)
        assertTrue("(HumanoidModel<T>) net.minecraftforge.client.ForgeHooksClient.getArmorModel(" in armorAfter, armorAfter)
        assertTrue("brd.renderSingleBlock(st, ps, buf, l, o)" in armorAfter, armorAfter)

        val worldAfter = pkgDir.resolve("SampleWorld.java").readText()
        assertTrue("FeatureUtils.simplePatchConfiguration(Feature.SIMPLE_BLOCK, new SimpleBlockConfiguration(BlockStateProvider.simple(Blocks.DIRT.defaultBlockState())), java.util.Collections.emptyList(), 8)" in worldAfter, worldAfter)
        assertFalse(".decorated(" in worldAfter, worldAfter)
        assertFalse("SimpleBlockPlacer" in worldAfter, worldAfter)
        assertFalse("StructureSeparationSettings" in worldAfter, worldAfter)
        assertFalse("STRUCTURES_REGISTRY" in worldAfter, worldAfter)
        assertFalse("addStructureStart" in worldAfter, worldAfter)
        assertFalse("structureSettings" in worldAfter, worldAfter)
        assertTrue("sf.configured(FeatureConfiguration.NONE, Tags.Biomes.IS_OVERWORLD)" in worldAfter, worldAfter)
    }

    @Test fun `vanilla model layers, renderers, tags, bossbar, bucketable, and wildcard enum renames migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)

        val modDir = temp.resolve("batch2contracts").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }\nmappings channel: 'snapshot', version: '20210309-1.16.5'\n")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/b2").createDirectories()

        pkgDir.resolve("SampleEntities.java").writeText(
            """
            package com.example.b2;
            import java.util.List;
            import java.util.Random;
            import net.minecraft.core.BlockPos;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerBossEvent;
            import net.minecraft.tags.EntityTypeTags;
            import net.minecraft.tags.Tag;
            import net.minecraft.util.Mth;
            import net.minecraft.util.WeightedRandom;
            import net.minecraft.world.BossInfo;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.entity.*;
            import net.minecraft.entity.passive.fish.AbstractFishEntity;
            import net.minecraft.entity.passive.IFlyingAnimal;
            import net.minecraft.entity.monster.AbstractIllagerEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.ServerLevelAccessor;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.levelgen.Heightmap;
            public class SampleEntities {
                public static void check(LivingEntity le, Level lvl, BlockPos pos, BlockState bs, ServerLevelAccessor sla, List<WeightedRandom.Item> pool, Random rnd, double d3) {
                    if (le.getMobType().equals(CreatureAttribute.UNDEAD)) {}
                    SpawnReason sr = SpawnReason.MOB_SUMMONED;
                    EntitySpawnPlacementRegistry.PlacementType pt = EntitySpawnPlacementRegistry.PlacementType.ON_GROUND;
                    Tag<EntityType<?>> t = EntityTypeTags.getAllTags().getTag(new ResourceLocation("modid:tag"));
                    float slip = bs.getSlipperiness(lvl, pos, le);
                    float nested = Mth.sqrt(Mth.sqrt(d3)) * 2.0F;
                    WeightedRandom.Item pick = WeightedRandom.getRandomItem(rnd, pool);
                    List<LivingEntity> ents = lvl.getLoadedEntitiesOfClass(LivingEntity.class, le.getBoundingBox());
                    sla.getBiomeName(pos);
                    le.remove();
                    boolean ok = AbstractFishEntity.checkFishSpawnRules(null, sla, sr, pos, rnd);
                    Heightmap.Types h = Heightmap.Types.MOTION_BLOCKING;
                }
                static class BossMob extends MobEntity implements IFlyingAnimal {
                    private final ServerBossEvent bar = new ServerBossEvent(null, BossInfo.Color.RED, BossInfo.Overlay.PROGRESS);
                    protected BossMob(EntityType<? extends MobEntity> t, Level l) { super(t, l); }
                    @Override protected boolean makeFlySound() { return true; }
                    @Override public boolean addEffect(MobEffectInstance inst) { bar.setPercent(0.5F); return super.addEffect(inst); }
                }
                static class IllagerMob extends AbstractIllagerEntity {
                    protected IllagerMob(EntityType<? extends AbstractIllagerEntity> t, Level l) { super(t, l); }
                    @Override public AbstractIllagerEntity.ArmPose getArmPose() { return AbstractIllagerEntity.ArmPose.ATTACKING; }
                }
                static abstract class SampleFish extends AbstractFishEntity {
                    protected SampleFish(EntityType<? extends AbstractFishEntity> t, Level l) { super(t, l); }
                    @Override protected ItemStack getBucketItemStack() { return ItemStack.EMPTY; }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleClient.java").writeText(
            """
            package com.example.b2;
            import java.util.List;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.model.CodModel;
            import net.minecraft.client.model.CowModel;
            import net.minecraft.client.model.EvokerFangsModel;
            import net.minecraft.client.model.IllagerModel;
            import net.minecraft.client.model.SkullModel;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.particle.Particle;
            import net.minecraft.client.particle.ParticleRenderType;
            import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.block.model.ItemTransforms;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
            import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
            import net.minecraft.client.renderer.entity.ThrownItemRenderer;
            import net.minecraft.client.renderer.item.ItemProperties;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.monster.AbstractIllager;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraftforge.fml.client.registry.ClientRegistry;
            public class SampleClient {
                public static void init(Item item, net.minecraft.world.level.block.entity.BlockEntityType<?> beType) {
                    CowModel<?> cow = new CowModel<>();
                    CodModel<?> cod = new CodModel<>();
                    EvokerFangsModel<?> fangs = new EvokerFangsModel<>();
                    SkullModel skull = new SkullModel(0, 0, 64, 32);
                    new ThrownItemRenderer<>(null, Minecraft.getInstance().getItemRenderer());
                    new ThrownItemRenderer<>(null, Minecraft.getInstance().getItemRenderer(), 0.75F, true);
                    ClientRegistry.bindTileEntityRenderer(beType, ctx -> new CustomTileEntityRenderer(0, ctx));
                    ItemProperties.register(item, new ResourceLocation("blocking"), (s, w, e) -> 1.0F);
                    new Item.Properties().setISTER(() -> CustomBewlr::new);
                }
                static class CustomIllagerModel<T extends AbstractIllager> extends IllagerModel<T> {
                    public CustomIllagerModel(float a, float b, int c, int d) { super(a, b, c, d); }
                    public Iterable<ModelPart> parts() { return super.parts(); }
                }
                static class CustomBewlr extends BlockEntityWithoutLevelRenderer {
                    @Override public void renderByItem(ItemStack st, ItemTransforms.TransformType tt, PoseStack ps, MultiBufferSource buf, int l, int o) {
                        new CustomTileEntityRenderer(0, BlockEntityRenderDispatcher.instance);
                    }
                }
                static class CustomTileEntityRenderer {
                    public CustomTileEntityRenderer(int idx, BlockEntityRendererProvider.Context ctx) {}
                }
                static class CustomParticle extends Particle {
                    protected CustomParticle(ClientLevel l, double x, double y, double z) {
                        super(l, x, y, z);
                        this.setBaseAirFriction(0.0F);
                    }
                    @Override public ParticleRenderType getRenderType() { return null; }
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(
            modDir,
            routeCtx,
            PipelineOptions(offline = true, sdkPair = sdkPair),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val entAfter = pkgDir.resolve("SampleEntities.java").readText()
        assertTrue("MobType.UNDEAD" in entAfter, entAfter)
        assertTrue("MobSpawnType sr = MobSpawnType.MOB_SUMMONED;" in entAfter, entAfter)
        assertTrue("SpawnPlacements.Type.ON_GROUND" in entAfter, entAfter)
        assertTrue("TagKey.create(Registry.ENTITY_TYPE_REGISTRY, new ResourceLocation(\"modid:tag\"))" in entAfter, entAfter)
        assertTrue("bs.getFriction(lvl, pos, le)" in entAfter, entAfter)
        assertTrue("Mth.sqrt((float) Mth.sqrt((float) d3))" in entAfter, entAfter)
        assertTrue("WeightedRandom.getRandomItem(rnd, pool).orElse(null)" in entAfter, entAfter)
        assertTrue("lvl.getEntitiesOfClass(LivingEntity.class, le.getBoundingBox())" in entAfter, entAfter)
        assertTrue("sla.getBiome(pos).unwrapKey()" in entAfter, entAfter)
        assertTrue("le.discard();" in entAfter, entAfter)
        assertTrue("WaterAnimal.checkSurfaceWaterAnimalSpawnRules(" in entAfter, entAfter)
        assertTrue("BossEvent.BossBarColor.RED" in entAfter, entAfter)
        assertTrue("BossEvent.BossBarOverlay.PROGRESS" in entAfter, entAfter)
        assertTrue("bar.setProgress(0.5F)" in entAfter, entAfter)
        assertTrue("protected boolean isFlapping()" in entAfter, entAfter)
        assertTrue("public boolean addEffect(MobEffectInstance inst, Entity mpEffectSource)" in entAfter, entAfter)
        assertTrue("super.addEffect(inst, mpEffectSource)" in entAfter, entAfter)
        assertTrue("public boolean isFlying()" in entAfter, entAfter)
        assertTrue("AbstractIllager.IllagerArmPose.ATTACKING" in entAfter, entAfter)
        assertTrue("public ItemStack getBucketItemStack()" in entAfter, entAfter)

        val cliAfter = pkgDir.resolve("SampleClient.java").readText()
        assertTrue("new CowModel<>(CowModel.createBodyLayer().bakeRoot())" in cliAfter, cliAfter)
        assertTrue("new CodModel<>(CodModel.createBodyLayer().bakeRoot())" in cliAfter, cliAfter)
        assertTrue("new EvokerFangsModel<>(EvokerFangsModel.createBodyLayer().bakeRoot())" in cliAfter, cliAfter)
        assertTrue("new SkullModel(SkullModel.createMobHeadLayer().bakeRoot())" in cliAfter, cliAfter)
        assertTrue("new ThrownItemRenderer<>(null)" in cliAfter, cliAfter)
        assertTrue("new ThrownItemRenderer<>(null, 0.75F, true)" in cliAfter, cliAfter)
        assertTrue("BlockEntityRenderers.register(beType, ctx -> new CustomTileEntityRenderer(0, ctx))" in cliAfter, cliAfter)
        assertTrue("(s, w, e, mpSeed) -> 1.0F" in cliAfter, cliAfter)
        assertFalse("setISTER" in cliAfter, cliAfter)
        assertTrue("super(IllagerModel.createBodyLayer().bakeRoot())" in cliAfter, cliAfter)
        assertTrue("java.util.Collections.singletonList(this.root())" in cliAfter, cliAfter)
        assertTrue("super(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getEntityModels())" in cliAfter, cliAfter)
        assertTrue("new BlockEntityRendererProvider.Context(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getBlockRenderer(), Minecraft.getInstance().getEntityModels(), Minecraft.getInstance().font)" in cliAfter, cliAfter)
        assertTrue("this.friction = 0.0F;" in cliAfter, cliAfter)
    }

    @Test fun `boundingbox, item random, mob bucket, armor super, jigsaw structure, and catalog getStack migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)!!

        val cp = javassist.ClassPool(true)
        cp.appendClassPath(sdkPair.target.toString())
        val trinketIface = cp.makeInterface("com.example.trinketapi.ITrinket")
        trinketIface.addMethod(
            javassist.CtNewMethod.abstractMethod(
                cp.get("net.minecraft.world.item.ItemStack"),
                "getStack",
                emptyArray(),
                emptyArray(),
                trinketIface,
            )
        )
        val catDir = Files.createTempDirectory("modporter-b3cat").also { it.toFile().deleteOnExit() }
        val extJar = catDir.resolve("maven/com/example/trinketapi/1.0/trinketapi-1.0.jar").also { it.parent.createDirectories(); it.toFile().deleteOnExit() }
        ZipOutputStream(extJar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("com/example/trinketapi/ITrinket.class"))
            zip.write(trinketIface.toBytecode())
            zip.closeEntry()
        }
        val receipt = catDir.resolve("receipt.json").also { it.writeText("{}") }
        fun sha(f: Path) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        val manifest = catDir.resolve("ports.json").also {
            it.writeText(
                """
                {"schemaVersion":1,"candidates":[{"sourceModule":"example:trinketapi","targetPlatform":"forge@1.18.2","coordinate":"com.example:trinketapi:1.0",
                 "repository":"maven","sha256":"${sha(extJar)}","upstreamUrl":"https://example.invalid/trinketapi","sourceRevision":"${"b".repeat(40)}",
                 "license":"MIT","packagePrefixes":["com.example.trinketapi."],"validationReceipt":"receipt.json","validationReceiptSha256":"${sha(receipt)}"}]}
                """.trimIndent()
            )
        }
        val catalog = PortCandidateCatalog.load(manifest)

        val modDir = temp.resolve("batch3contracts").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }\nmappings channel: 'snapshot', version: '20210309-1.16.5'\n")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/b3").createDirectories()

        pkgDir.resolve("SampleItems.java").writeText(
            """
            package com.example.b3;
            import com.example.trinketapi.ITrinket;
            import net.minecraft.block.BlockState;
            import net.minecraft.block.Blocks;
            import net.minecraft.client.renderer.entity.model.BipedModel;
            import net.minecraft.entity.EntityType;
            import net.minecraft.entity.LivingEntity;
            import net.minecraft.entity.projectile.AbstractArrowEntity;
            import net.minecraft.fluid.Fluids;
            import net.minecraft.inventory.EquipmentSlotType;
            import net.minecraft.item.*;
            import net.minecraft.util.DrinkHelper;
            import net.minecraft.util.Hand;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.RayTraceContext;
            import net.minecraft.world.World;
            import net.minecraft.world.biome.Biomes;
            import net.minecraft.world.gen.feature.structure.Structure;
            public class SampleItems extends ArmorItem {
                public SampleItems(IArmorMaterial m, EquipmentSlotType s, Properties p) { super(m, s, p); }
                public float speed(ItemStack st, BlockState state) {
                    if (getToolTypes(st).stream().anyMatch(e -> state.isToolEffective(e))) return 5.0F;
                    return 1.0F;
                }
                public void checkMisc(World lvl, net.minecraft.entity.player.PlayerEntity pl, Hand hand, AbstractArrowEntity arr, BlockState state, BlockPos pos) {
                    int n = random.nextInt(5) + Item.random.nextInt(3);
                    Item bucket = new FishBucketItem(() -> EntityType.COD, () -> Fluids.WATER, new Item.Properties());
                    Item bucket2 = new FishBucketItem(EntityType.COD, Fluids.WATER, new Item.Properties());
                    RayTraceContext.FluidMode fm = RayTraceContext.FluidMode.SOURCE_ONLY;
                    arr.pickup = AbstractArrowEntity.PickupStatus.CREATIVE_ONLY;
                    DrinkHelper.startDrinking(lvl, pl, hand);
                    Object b = Blocks.GRASS_PATH;
                    Object bio1 = Biomes.DESERT_HILLS;
                    Object bio2 = Biomes.DESERT_LAKES;
                    Object stFeat = Structure.NETHER_BRIDGE;
                    boolean leaves = state.canBeReplacedByLeaves(lvl, pos);
                }
                public ITrinket wrap(ItemStack stack) {
                    return new ITrinket() {};
                }
                @Override
                public <A extends BipedModel<?>> A getArmorModel(LivingEntity entityLiving, ItemStack itemStack, EquipmentSlotType armorSlot, A _default) {
                    return super.getArmorModel(entityLiving, itemStack, armorSlot, _default);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SamplePiece.java").writeText(
            """
            package com.example.b3;
            import java.util.Random;
            import net.minecraft.util.math.MutableBoundingBox;
            import net.minecraft.world.gen.feature.structure.IStructurePieceType;
            import net.minecraft.world.gen.feature.structure.ScatteredStructurePiece;
            public abstract class SamplePiece extends ScatteredStructurePiece {
                protected SamplePiece(Random rnd, int x, int z) {
                    super(IStructurePieceType.JIGSAW, rnd, x, 64, z, 7, 7, 9);
                }
                public int area(MutableBoundingBox box) {
                    return (box.x1 - box.x0) * (this.boundingBox.y1 - this.boundingBox.y0) * (box.z1 - box.z0);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleJigsawStructure.java").writeText(
            """
            package com.example.b3;
            import com.mojang.serialization.Codec;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.MutableBoundingBox;
            import net.minecraft.util.registry.DynamicRegistries;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.gen.ChunkGenerator;
            import net.minecraft.world.gen.Heightmap;
            import net.minecraft.world.gen.feature.NoFeatureConfig;
            import net.minecraft.world.gen.feature.jigsaw.JigsawManager;
            import net.minecraft.world.gen.feature.structure.AbstractVillagePiece;
            import net.minecraft.world.gen.feature.structure.Structure;
            import net.minecraft.world.gen.feature.structure.StructureStart;
            import net.minecraft.world.gen.feature.structure.VillageConfig;
            import net.minecraft.world.gen.feature.template.TemplateManager;
            public class SampleJigsawStructure extends Structure<NoFeatureConfig> {
                public SampleJigsawStructure(Codec<NoFeatureConfig> c) { super(c); }
                @Override public IStartFactory<NoFeatureConfig> getStartFactory() { return Start::new; }
                public static class Start extends StructureStart<NoFeatureConfig> {
                    public Start(Structure<NoFeatureConfig> s, int x, int z, MutableBoundingBox b, int r, long seed) { super(s, x, z, b, r, seed); }
                    @Override public void generatePieces(DynamicRegistries dynamicRegistries, ChunkGenerator gen, TemplateManager mgr, int x, int z, Biome b, NoFeatureConfig cfg) {
                        int y = gen.getBaseHeight(x << 4, z << 4, Heightmap.Type.WORLD_SURFACE_WG);
                        BlockPos pos = new BlockPos(x << 4, y, z << 4);
                        JigsawManager.addPieces(dynamicRegistries, new VillageConfig(() -> dynamicRegistries.registryOrThrow(Registry.TEMPLATE_POOL_REGISTRY).get(new ResourceLocation("modid:pool")), 10), AbstractVillagePiece::new, gen, mgr, pos, this.pieces, this.random, false, false);
                        this.pieces.add(new SamplePiece(this.random, x << 4, z << 4) {
                            @Override public boolean func_230383_a_(net.minecraft.world.ISeedReader w, net.minecraft.world.gen.feature.manager.StructureManager m, ChunkGenerator g, java.util.Random r, MutableBoundingBox box, net.minecraft.util.math.ChunkPos cp, BlockPos p) { return true; }
                        });
                        this.calculateBoundingBox();
                    }
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(
            modDir,
            routeCtx,
            PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val itemsAfter = pkgDir.resolve("SampleItems.java").readText()
        assertTrue("this.isCorrectToolForDrops(st, state)" in itemsAfter, itemsAfter)
        assertTrue("ThreadLocalRandom.current().nextInt(5) + java.util.concurrent.ThreadLocalRandom.current().nextInt(3)" in itemsAfter, itemsAfter)
        assertTrue("() -> SoundEvents.BUCKET_EMPTY_FISH" in itemsAfter, itemsAfter)
        assertTrue("SoundEvents.BUCKET_EMPTY_FISH," in itemsAfter, itemsAfter)
        assertTrue("ClipContext.Fluid" in itemsAfter, itemsAfter)
        assertTrue("AbstractArrow.Pickup.CREATIVE_ONLY" in itemsAfter, itemsAfter)
        assertTrue("Blocks.DIRT_PATH" in itemsAfter, itemsAfter)
        assertTrue("Biomes.DESERT" in itemsAfter, itemsAfter)
        assertFalse("DESERT_HILLS" in itemsAfter, itemsAfter)
        assertFalse("DESERT_LAKES" in itemsAfter, itemsAfter)
        assertTrue("StructureFeature.FORTRESS" in itemsAfter, itemsAfter)
        assertTrue("(state.isAir() || state.is(BlockTags.LEAVES))" in itemsAfter, itemsAfter)
        assertTrue("public ItemStack getStack()" in itemsAfter, itemsAfter)
        assertFalse("super.getArmorModel(" in itemsAfter, itemsAfter)

        val pieceAfter = pkgDir.resolve("SamplePiece.java").readText()
        assertTrue("Direction.Plane.HORIZONTAL.getRandomDirection(rnd)" in pieceAfter, pieceAfter)
        assertTrue("(box.maxX() - box.minX()) * (this.boundingBox.maxY() - this.boundingBox.minY()) * (box.maxZ() - box.minZ())" in pieceAfter, pieceAfter)

        val structAfter = pkgDir.resolve("SampleJigsawStructure.java").readText()
        assertTrue("SampleJigsawStructure::createPiecesGenerator" in structAfter, structAfter)
        assertTrue("createPiecesGenerator(PieceGeneratorSupplier.Context<NoneFeatureConfiguration> supplierContext)" in structAfter, structAfter)
        assertTrue("supplierContext.validBiomeOnTop(Heightmap.Types.WORLD_SURFACE_WG)" in structAfter, structAfter)
        assertTrue("gen.getBaseHeight(x << 4, z << 4, Heightmap.Types.WORLD_SURFACE_WG, heightAccessor)" in structAfter, structAfter)
        assertFalse("checkForBiomeOnTop" in structAfter, structAfter)
        assertTrue("JigsawPlacement.addPieces(new PieceGeneratorSupplier.Context<>(" in structAfter, structAfter)
        assertTrue("Holder.direct(mpPool)" in structAfter, structAfter)
        assertTrue("new SamplePiece(random," in structAfter, structAfter)
        assertTrue("piecesBuilder.addPiece(" in structAfter, structAfter)
        assertFalse("this.random" in structAfter, structAfter)
    }

    @Test fun `legacy static RegistryEvent registries defer construction and lift EntityType item args lazily`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)!!

        val modDir = temp.resolve("batch5contracts").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }\nmappings channel: 'snapshot', version: '20210309-1.16.5'\n")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/b5").createDirectories()

        pkgDir.resolve("SampleBlocks.java").writeText(
            """
            package com.example.b5;
            import net.minecraft.block.AbstractBlock;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "b5", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class SampleBlocks {
                public static final Block ORE = new Block(AbstractBlock.Properties.of(Material.STONE)).setRegistryName("b5:ore");
                @SubscribeEvent
                public static void registerBlocks(RegistryEvent.Register<Block> event) {
                    event.getRegistry().register(ORE);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleTileEntities.java").writeText(
            """
            package com.example.b5;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "b5", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class SampleTileEntities {
                public static TileEntityType<SampleTE> TE = (TileEntityType<SampleTE>) TileEntityType.Builder.of(SampleTE::new, SampleBlocks.ORE).build(null).setRegistryName("b5:te");
                @SubscribeEvent
                public static void registerTileEntities(final RegistryEvent.Register<TileEntityType<?>> event) {
                    event.getRegistry().register(TE);
                }
                public static class SampleTE extends TileEntity {
                    public SampleTE() { super(null); }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleEntities.java").writeText(
            """
            package com.example.b5;
            import net.minecraft.entity.EntityClassification;
            import net.minecraft.entity.EntitySpawnPlacementRegistry;
            import net.minecraft.entity.EntityType;
            import net.minecraft.entity.MobEntity;
            import net.minecraft.entity.monster.MonsterEntity;
            import net.minecraft.world.World;
            import net.minecraft.world.gen.Heightmap;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "b5", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class SampleEntities {
                public static final EntityType<SampleMob> MOB = (EntityType<SampleMob>) EntityType.Builder.of(SampleMob::new, EntityClassification.MONSTER).sized(0.6F, 1.8F).build("sample_mob").setRegistryName("b5:sample_mob");
                static {
                    EntitySpawnPlacementRegistry.register(MOB, EntitySpawnPlacementRegistry.PlacementType.ON_GROUND, Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, MonsterEntity::checkMonsterSpawnRules);
                }
                @SubscribeEvent
                public static void registerEntities(final RegistryEvent.Register<EntityType<?>> event) {
                    event.getRegistry().register(MOB);
                }
                public static class SampleMob extends MonsterEntity {
                    public SampleMob(EntityType<? extends MonsterEntity> t, World w) { super(t, w); }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleRangedItem.java").writeText(
            """
            package com.example.b5;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.EntityType;
            import net.minecraft.item.Item;
            import net.minecraft.world.World;
            public class SampleRangedItem extends Item {
                private final EntityType<? extends Entity> shot;
                public SampleRangedItem(String regName, EntityType<? extends Entity> shotIn, Properties props) {
                    super(props);
                    this.shot = shotIn;
                    this.setRegistryName(regName);
                }
                public Entity spawnShot(World world) {
                    return this.shot.create(world);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleFishBucketItem.java").writeText(
            """
            package com.example.b5;
            import java.util.function.Supplier;
            import net.minecraft.entity.EntityType;
            import net.minecraft.fluid.Fluid;
            import net.minecraft.item.BucketItem;
            import net.minecraft.item.Item;
            import net.minecraft.world.level.Level;
            public class SampleFishBucketItem extends BucketItem {
                private final EntityType<?> type;
                private final Supplier<? extends EntityType<?>> fishTypeSupplier;
                public SampleFishBucketItem(EntityType<?> fishTypeIn, Supplier<? extends Fluid> fluid, Properties props) {
                    super(fluid, props);
                    this.type = fishTypeIn;
                    this.fishTypeSupplier = () -> fishTypeIn;
                }
                public Object spawnRaw(Level w) {
                    return this.type.create(w);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleItems.java").writeText(
            """
            package com.example.b5;
            import net.minecraft.fluid.Fluids;
            import net.minecraft.item.FishBucketItem;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemGroup;
            import net.minecraft.item.SpawnEggItem;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "b5", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class SampleItems {
                public static final Item LAUNCHER = new SampleRangedItem("b5:launcher", SampleEntities.MOB, new Item.Properties().tab(ItemGroup.TAB_COMBAT));
                public static final Item BUCKET_CUSTOM = new SampleFishBucketItem(SampleEntities.MOB, () -> Fluids.WATER, new Item.Properties()).setRegistryName("b5:bucket_custom");
                public static final Item BUCKET_VANILLA = new FishBucketItem(SampleEntities.MOB, Fluids.WATER, new Item.Properties()).setRegistryName("b5:bucket_vanilla");
                @SubscribeEvent
                public static void registerItems(RegistryEvent.Register<Item> event) {
                    event.getRegistry().register(LAUNCHER);
                    event.getRegistry().register(BUCKET_CUSTOM);
                    event.getRegistry().register(BUCKET_VANILLA);
                    event.getRegistry().register(new SpawnEggItem(SampleEntities.MOB, 0x111111, 0x222222, new Item.Properties()).setRegistryName("b5:mob_egg"));
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleOffsetBlock.java").writeText(
            """
            package com.example.b5;
            import net.minecraft.block.AbstractBlock;
            import net.minecraft.block.Block;
            public class SampleOffsetBlock extends Block {
                public SampleOffsetBlock(AbstractBlock.Properties props) { super(props); }
                @Override public AbstractBlock.OffsetType getOffsetType() { return AbstractBlock.OffsetType.XZ; }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(
            modDir,
            routeCtx,
            PipelineOptions(offline = true, sdkPair = sdkPair),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val blocksAfter = pkgDir.resolve("SampleBlocks.java").readText()
        assertTrue("public static boolean mpRegistryInitializedBlock = false;" in blocksAfter, blocksAfter)
        assertTrue("public static void mpInitRegistryBlock()" in blocksAfter, blocksAfter)
        assertTrue("public static Block ORE;" in blocksAfter, blocksAfter)
        assertTrue("mpInitRegistryBlock();" in blocksAfter, blocksAfter)

        val teAfter = pkgDir.resolve("SampleTileEntities.java").readText()
        assertTrue("public static boolean mpRegistryInitializedBlockEntityType = false;" in teAfter, teAfter)
        assertTrue("public static void mpInitRegistryBlockEntityType()" in teAfter, teAfter)
        assertTrue("mpInitRegistryBlockEntityType();" in teAfter, teAfter)

        val entAfter = pkgDir.resolve("SampleEntities.java").readText()
        assertTrue("public static boolean mpRegistryInitializedEntityType = false;" in entAfter, entAfter)
        assertTrue("public static void mpInitRegistryEntityType()" in entAfter, entAfter)
        assertTrue("public static EntityType<SampleMob> MOB;" in entAfter, entAfter)
        assertTrue("SpawnPlacements.register(MOB," in entAfter, entAfter)
        assertFalse("static {" in entAfter, entAfter)

        val itemsAfter = pkgDir.resolve("SampleItems.java").readText()
        assertTrue("public static boolean mpRegistryInitializedItem = false;" in itemsAfter, itemsAfter)
        assertTrue("public static void mpInitRegistryItem()" in itemsAfter, itemsAfter)
        assertTrue("public static Item LAUNCHER;" in itemsAfter, itemsAfter)
        assertTrue("new SampleRangedItem(\"b5:launcher\", () -> SampleEntities.MOB," in itemsAfter, itemsAfter)
        assertTrue("new SampleFishBucketItem(() -> SampleEntities.MOB," in itemsAfter, itemsAfter)
        assertTrue("new MobBucketItem(() -> SampleEntities.MOB, () -> Fluids.WATER, () -> SoundEvents.BUCKET_EMPTY_FISH," in itemsAfter, itemsAfter)
        assertTrue("new ForgeSpawnEggItem(() -> SampleEntities.MOB," in itemsAfter, itemsAfter)

        val rangedAfter = pkgDir.resolve("SampleRangedItem.java").readText()
        assertTrue("private final java.util.function.Supplier<? extends EntityType<? extends Entity>> shot;" in rangedAfter, rangedAfter)
        assertTrue("java.util.function.Supplier<? extends EntityType<? extends Entity>> shotIn" in rangedAfter, rangedAfter)
        assertTrue("this.shot.get().create(world)" in rangedAfter, rangedAfter)
        assertTrue("public SampleRangedItem(String regName, EntityType<? extends Entity> shotIn, Properties props)" in rangedAfter, rangedAfter)

        val bucketAfter = pkgDir.resolve("SampleFishBucketItem.java").readText()
        assertTrue("private final java.util.function.Supplier<? extends EntityType<?>> type;" in bucketAfter, bucketAfter)
        assertTrue("this.fishTypeSupplier = fishTypeIn;" in bucketAfter, bucketAfter)
        assertTrue("this.type.get().create(w)" in bucketAfter, bucketAfter)

        val offsetAfter = pkgDir.resolve("SampleOffsetBlock.java").readText()
        assertTrue("super(props.dynamicShape());" in offsetAfter, offsetAfter)
    }

    @Test fun `placement modifiers, structural catalog class rename, overload disambiguation, and render contracts rewrite cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)!!

        val cp = javassist.ClassPool(true)
        cp.appendClassPath(sdkPair.target.toString())
        val randCls = cp.makeClass("com.example.extlib.world.NewRandomizer")
        randCls.addConstructor(javassist.CtNewConstructor.make("public NewRandomizer() {}", randCls))
        randCls.addConstructor(javassist.CtNewConstructor.make("public NewRandomizer(net.minecraft.world.level.block.state.BlockState s) {}", randCls))
        randCls.addMethod(javassist.CtNewMethod.make("public com.example.extlib.world.NewRandomizer addEntry(net.minecraft.world.level.block.state.BlockState s, float w) { return this; }", randCls))
        randCls.addMethod(javassist.CtNewMethod.make("public net.minecraft.world.level.block.state.BlockState pick(java.util.Random r) { return null; }", randCls))

        val decOyCls = cp.makeClass("com.example.extlib.world.OtherTool")
        decOyCls.addConstructor(javassist.CtNewConstructor.make("public OtherTool() {}", decOyCls))
        decOyCls.addMethod(javassist.CtNewMethod.make("public int count() { return 0; }", decOyCls))

        val catDir = Files.createTempDirectory("modporter-b6cat").also { it.toFile().deleteOnExit() }
        val extJar = catDir.resolve("maven/com/example/extlib/1.0/extlib-1.0.jar").also { it.parent.createDirectories(); it.toFile().deleteOnExit() }
        ZipOutputStream(extJar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("com/example/extlib/world/NewRandomizer.class"))
            zip.write(randCls.toBytecode())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("com/example/extlib/world/OtherTool.class"))
            zip.write(decOyCls.toBytecode())
            zip.closeEntry()
        }
        val receipt = catDir.resolve("receipt.json").also { it.writeText("{}") }
        fun sha(f: Path) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        val manifest = catDir.resolve("ports.json").also {
            it.writeText(
                """
                {"schemaVersion":1,"candidates":[{"sourceModule":"example:extlib","targetPlatform":"forge@1.18.2","coordinate":"com.example:extlib:1.0",
                 "repository":"maven","sha256":"${sha(extJar)}","upstreamUrl":"https://example.invalid/extlib","sourceRevision":"${"b".repeat(40)}",
                 "license":"MIT","packagePrefixes":["com.example.extlib."],"validationReceipt":"receipt.json","validationReceiptSha256":"${sha(receipt)}"}]}
                """.trimIndent()
            )
        }
        val catalog = PortCandidateCatalog.load(manifest)

        val modDir = temp.resolve("b6contracts").createDirectories()
        modDir.resolve("build.gradle").writeText("apply plugin: 'net.minecraftforge.gradle'\ndependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }\nmappings channel: 'snapshot', version: '20210309-1.16.5'\n")
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/b6").createDirectories()

        pkgDir.resolve("SamplePlacement.java").writeText(
            """
            package com.example.b6;
            import mcp.MethodsReturnNonnullByDefault;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.gen.feature.WorldDecoratingHelper;
            import net.minecraft.world.gen.placement.NoPlacementConfig;
            import net.minecraft.world.gen.placement.Placement;
            import java.util.Random;
            import java.util.stream.Stream;
            @MethodsReturnNonnullByDefault
            public class SamplePlacement extends Placement<NoPlacementConfig> {
                public SamplePlacement() { super(NoPlacementConfig.field_236558_a_); }
                @Override
                public Stream<BlockPos> getPositions(WorldDecoratingHelper helper, Random random, NoPlacementConfig cfg, BlockPos pos) {
                    return Stream.of(pos);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SamplePlacementsReg.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.world.gen.placement.NoPlacementConfig;
            import net.minecraft.world.gen.placement.Placement;
            import net.minecraftforge.fml.RegistryObject;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import java.util.function.Supplier;
            public class SamplePlacementsReg {
                public static final DeferredRegister<Placement<?>> DECORATORS = DeferredRegister.create(ForgeRegistries.DECORATORS, "b6");
                public static final RegistryObject<Placement<NoPlacementConfig>> CUSTOM = register("custom", SamplePlacement::new);
                private static <T extends Placement<?>> RegistryObject<T> register(String name, Supplier<T> sup) {
                    return DECORATORS.register(name, sup);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleConfigured.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.registry.WorldGenRegistries;
            import net.minecraft.world.gen.GenerationStage;
            import net.minecraft.world.gen.feature.ConfiguredFeature;
            import net.minecraft.world.gen.feature.Feature;
            import net.minecraft.world.gen.feature.FeatureSpreadConfig;
            import net.minecraft.world.gen.feature.Features;
            import net.minecraft.world.gen.feature.IFeatureConfig;
            import net.minecraft.world.gen.placement.IPlacementConfig;
            import net.minecraft.world.gen.placement.Placement;
            import net.minecraftforge.event.world.BiomeLoadingEvent;
            public class SampleConfigured {
                public static final ConfiguredFeature<?, ?> CF_A = Feature.NO_OP.withConfiguration(IFeatureConfig.NO_FEATURE_CONFIG).withPlacement(SamplePlacementsReg.CUSTOM.get().configure(IPlacementConfig.NO_PLACEMENT_CONFIG));
                public static final ConfiguredFeature<?, ?> CF_B = Feature.NO_OP.withConfiguration(IFeatureConfig.NO_FEATURE_CONFIG).withPlacement(Placement.COUNT_MULTILAYER.configure(new FeatureSpreadConfig(2)));
                public static void registerAll() {
                    Registry<ConfiguredFeature<?, ?>> registry = WorldGenRegistries.CONFIGURED_FEATURE;
                    Registry.register(registry, new ResourceLocation("b6", "cf_a"), CF_A);
                    Registry.register(WorldGenRegistries.CONFIGURED_FEATURE, new ResourceLocation("b6", "cf_b"), CF_B);
                }
                public static void onBiomeLoad(BiomeLoadingEvent event) {
                    event.getGeneration().getFeatures(GenerationStage.Decoration.LAKES).add(() -> CF_A);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleCatalogUse.java").writeText(
            """
            package com.example.b6;
            import com.example.extlib.world.OldSelector;
            import net.minecraft.block.Blocks;
            import java.util.Random;
            public class SampleCatalogUse {
                private final OldSelector sel = new OldSelector().addEntry(Blocks.STONE.getDefaultState(), 0.5f);
                public Object choose(Random r) {
                    return this.sel.pick(r);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleClientRenderAndSounds.java").writeText(
            """
            package com.example.b6;
            import com.mojang.blaze3d.matrix.MatrixStack;
            import net.minecraft.block.BlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.BufferBuilder;
            import net.minecraft.client.renderer.IRenderTypeBuffer;
            import net.minecraft.client.renderer.Tessellator;
            import net.minecraft.client.renderer.model.ModelRenderer;
            import net.minecraft.client.renderer.tileentity.TileEntityRenderer;
            import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
            import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.SoundCategory;
            import net.minecraft.util.SoundEvents;
            import net.minecraftforge.client.event.RenderBlockOverlayEvent;
            public class SampleClientRenderAndSounds extends TileEntityRenderer<TileEntity> {
                private final ModelRenderer box;
                public SampleClientRenderAndSounds(TileEntityRendererDispatcher disp) {
                    super(disp);
                    this.box = new ModelRenderer(24, 12, 0, 0);
                    this.box.addBox(-3.0F, -3.0F, -3.0F, 6.0F, 6.0F, 6.0F);
                }
                @Override
                public void render(TileEntity te, float pt, MatrixStack ms, IRenderTypeBuffer buf, int light, int overlay) {
                    renderInner(buf, 12);
                }
                private void renderInner(IRenderTypeBuffer buf, int h) {
                    this.box.render(new MatrixStack(), buf.getBuffer(net.minecraft.client.renderer.RenderType.getSolid()), 0, 0);
                }
                private int getHeight() { return 5; }
                public void draw(RenderBlockOverlayEvent event, ResourceLocation tex, PlayerEntity player, BlockState state, net.minecraft.village.PointOfInterestManager mgr, net.minecraft.core.BlockPos pos) {
                    Minecraft.getInstance().getTextureManager().bindTexture(tex);
                    BufferBuilder bb = Tessellator.getInstance().getBuffer();
                    bb.begin(7, DefaultVertexFormats.POSITION_COLOR_TEX);
                    MatrixStack ms = event.getMatrixStack();
                    player.world.playSound(player, player.getPosX(), player.getPosY(), player.getPosZ(), SoundEvents.BLOCK_PORTAL_TRIGGER, SoundCategory.AMBIENT, 0.25F, 1.0F);
                    if (state.hasTileEntity() && player.isNonBoss()) { ms.push(); ms.pop(); }
                    mgr.func_226353_b_(pt -> true, pos, 16, net.minecraft.village.PointOfInterestManager.Status.ANY);
                    int x = getHeight();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleDestroyBlock.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockState;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.fluid.FluidState;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            public class SampleDestroyBlock extends Block {
                public SampleDestroyBlock(Properties props) { super(props); }
                public boolean removedByPlayer(BlockState state, World world, BlockPos pos, PlayerEntity player, boolean willHarvest, FluidState fluid) {
                    return super.removedByPlayer(state, world, pos, player, willHarvest, fluid);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleFluidReg.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.fluid.Fluid;
            import net.minecraft.fluid.Fluids;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            public class SampleFluidReg {
                public static Fluid CUSTOM_FLUID;
                public static void init() {
                    FMLJavaModLoadingContext.get().getModEventBus().addGenericListener(Fluid.class, SampleFluidReg::registerFluids);
                    CUSTOM_FLUID = Fluids.EMPTY;
                }
                private static void registerFluids(final RegistryEvent.Register<Fluid> event) {
                    event.getRegistry().register(CUSTOM_FLUID.setRegistryName(new ResourceLocation("b6", "custom")));
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleDebugStick.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.block.BlockState;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.inventory.ISidedInventory;
            import net.minecraft.item.DebugStickItem;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.IWorld;
            public abstract class SampleDebugStick extends DebugStickItem implements ISidedInventory {
                public SampleDebugStick(Properties props) { super(props); }
                public void use(PlayerEntity p, BlockState s, IWorld w, BlockPos pos, ItemStack st) {
                    this.handleClick(p, s, w, pos, true, st);
                }
                public void handleClick(PlayerEntity p, BlockState s, IWorld w, BlockPos pos, boolean rc, ItemStack st) {}
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleBatchContracts.java").writeText(
            """
            package com.example.b6;
            import com.google.gson.JsonObject;
            import net.minecraft.block.LanternBlock;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.crafting.IRecipe;
            import net.minecraft.item.crafting.IRecipeSerializer;
            import net.minecraft.network.PacketBuffer;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.WeightedRandom;
            import net.minecraft.world.*;
            import net.minecraftforge.common.Tags.IOptionalNamedTag;
            import net.minecraftforge.fml.network.FMLPlayMessages;
            import net.minecraftforge.registries.ForgeRegistryEntry;
            public class SampleBatchContracts extends LanternBlock {
                public static final IOptionalNamedTag<Item> RELIC = ItemTags.createOptional(new ResourceLocation("b6", "relic"));
                public SampleBatchContracts(Properties props) { super(props); }
                public void check(DifficultyInstance diff, FMLPlayMessages.SpawnEntity pkt) {}
                public static class Entry extends WeightedRandom.Item {
                    public Entry(int w) { super(w); }
                }
                public static abstract class Ser<T extends IRecipe<?>> extends ForgeRegistryEntry<IRecipeSerializer<?>> implements IRecipeSerializer<T> {
                    @Override public T read(ResourceLocation id, JsonObject json) { return null; }
                    @Override public T read(ResourceLocation id, PacketBuffer buf) { return null; }
                    @Override public void write(PacketBuffer buf, T r) {}
                }
            }
            """.trimIndent()
        )
        val dimTypeDir = modDir.resolve("src/main/resources/data/b6/dimension_type").createDirectories()
        dimTypeDir.resolve("sample.json").writeText(
            """{"logical_height": 256, "infiniburn": "b6:infiniburn", "ambient_light": 0.0}"""
        )
        val noiseSettingsDir = modDir.resolve("src/main/resources/data/b6/worldgen/noise_settings").createDirectories()
        noiseSettingsDir.resolve("sample.json").writeText(
            """{"bedrock_roof_position": -10, "bedrock_floor_position": 0, "sea_level": 63, "default_block": {"Name": "minecraft:stone"}, "default_fluid": {"Name": "minecraft:water"}, "noise": {"height": 256}}"""
        )
        pkgDir.resolve("SampleLayerHelper.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.world.gen.LazyAreaLayerContext;
            import net.minecraft.world.gen.area.IAreaFactory;
            import net.minecraft.world.gen.area.LazyArea;
            import net.minecraft.world.gen.layer.Layer;
            import net.minecraft.world.gen.layer.ZoomLayer;
            import net.minecraft.world.gen.layer.LayerUtil;
            import net.minecraft.world.gen.surfacebuilders.ConfiguredSurfaceBuilder;
            import net.minecraft.world.gen.surfacebuilders.SurfaceBuilder;
            import net.minecraft.world.gen.surfacebuilders.SurfaceBuilderConfig;
            import net.minecraft.util.registry.WorldGenRegistries;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.biome.BiomeGenerationSettings;
            import net.minecraft.world.biome.MobSpawnInfo;
            import net.minecraft.world.gen.GenerationStage;
            import net.minecraft.world.gen.feature.Features;
            import net.minecraft.block.Blocks;
            import static net.minecraft.world.gen.GenerationStage.Decoration.*;
            public class SampleLayerHelper extends Biome.Builder {
                public static final ConfiguredSurfaceBuilder<SurfaceBuilderConfig> SURF =
                    WorldGenRegistries.register(WorldGenRegistries.CONFIGURED_SURFACE_BUILDER, "sample",
                        SurfaceBuilder.DEFAULT.func_242929_a(new SurfaceBuilderConfig(Blocks.SAND.getDefaultState(), Blocks.STONE.getDefaultState(), Blocks.GRAVEL.getDefaultState())));
                public SampleLayerHelper() {
                    this.depth(0.1F);
                    this.scale(0.2F);
                }
                public static Biome buildBiome() {
                    BiomeGenerationSettings.Builder g = new BiomeGenerationSettings.Builder().withSurfaceBuilder(SURF);
                    g.withFeature(VEGETAL_DECORATION, Features.PATCH_GRASS_PLAIN);
                    return new SampleLayerHelper().depth(0.0F).withGenerationSettings(g.build()).withMobSpawnSettings(new MobSpawnInfo.Builder().isValidSpawnBiomeForPlayer().copy()).build();
                }
                public static Layer makeLayer(long seed) {
                    IAreaFactory<LazyArea> f = ZoomLayer.NORMAL.apply(new LazyAreaLayerContext(25, seed, 1L), () -> (x, z) -> 1);
                    return new Layer(f);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleBiomeSource.java").writeText(
            """
            package com.example.b6;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import java.util.List;
            import java.util.stream.Collectors;
            import net.minecraft.util.RegistryKey;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.registry.RegistryLookupCodec;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.biome.BiomeRegistry;
            import net.minecraft.world.biome.provider.BiomeProvider;
            import net.minecraftforge.api.distmarker.Dist;
            import net.minecraftforge.api.distmarker.OnlyIn;
            public class SampleBiomeSource extends BiomeProvider {
                public static final Codec<SampleBiomeSource> CODEC = RecordCodecBuilder.create(b ->
                    b.group(RegistryLookupCodec.getLookUpCodec(Registry.BIOME_KEY).forGetter(s -> s.lookupRegistry))
                        .apply(b, b.stable(SampleBiomeSource::new)));
                private final Registry<Biome> lookupRegistry;
                public SampleBiomeSource(Registry<Biome> lookupRegistry) {
                    super(List.<RegistryKey<Biome>>of().stream().map(lookupRegistry::getOrThrow).collect(Collectors.toList()));
                    this.lookupRegistry = lookupRegistry;
                }
                @Override protected Codec<? extends BiomeProvider> getBiomeProviderCodec() { return CODEC; }
                @Override @OnlyIn(Dist.CLIENT) public BiomeProvider getBiomeProvider(long seed) { return this; }
                @Override public Biome getNoiseBiome(int x, int y, int z) { return BiomeRegistry.THE_VOID; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleNoiseChunkGen.java").writeText(
            """
            package com.example.b6;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import java.util.function.Supplier;
            import net.minecraft.world.biome.provider.BiomeProvider;
            import net.minecraft.world.gen.ChunkGenerator;
            import net.minecraft.world.gen.DimensionSettings;
            import net.minecraft.world.gen.INoiseGenerator;
            public class SampleNoiseChunkGen extends ChunkGenerator {
                public static final Codec<SampleNoiseChunkGen> CODEC = RecordCodecBuilder.create(c ->
                    c.group(BiomeProvider.CODEC.fieldOf("biome_source").forGetter(g -> g.biomeProvider),
                        DimensionSettings.field_236098_b_.fieldOf("settings").forGetter(g -> g.settings),
                        Codec.LONG.fieldOf("seed").orElse(0L).forGetter(g -> g.seed))
                        .apply(c, c.stable(SampleNoiseChunkGen::new)));
                private INoiseGenerator surfaceDepthNoise;
                private final Supplier<DimensionSettings> settings;
                private final long seed;
                public SampleNoiseChunkGen(BiomeProvider bp, Supplier<DimensionSettings> s, long seed) {
                    super(bp, s.get().getStructures(), seed);
                    this.settings = s;
                    this.seed = seed;
                }
                @Override protected Codec<? extends ChunkGenerator> func_230347_a_() { return CODEC; }
                @Override public ChunkGenerator func_230349_a_(long seed) { return this; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleTagCheck.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.tags.TagCollectionManager;
            import net.minecraft.util.ResourceLocation;
            public class SampleTagCheck {
                public static boolean isEmpty(ResourceLocation id) {
                    return TagCollectionManager.getManager().getItemTags().getTagByID(id).getAllElements().size() == 0;
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleWailaProvider.java").writeText(
            """
            package com.example.b6;
            import java.util.List;
            import mcp.mobius.waila.api.IComponentProvider;
            import mcp.mobius.waila.api.IDataAccessor;
            import mcp.mobius.waila.api.IPluginConfig;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.util.text.TranslationTextComponent;
            public class SampleWailaProvider implements IComponentProvider {
                @Override public ItemStack getStack(IDataAccessor accessor, IPluginConfig config) {
                    return accessor.getStack();
                }
                @Override public void appendBody(List<ITextComponent> tooltip, IDataAccessor accessor, IPluginConfig config) {
                    addLine(tooltip);
                }
                private static void addLine(List<ITextComponent> tooltip) {
                    tooltip.add(new TranslationTextComponent("sample.tip"));
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleArmorModel.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.client.renderer.entity.model.BipedModel;
            import net.minecraft.client.renderer.model.ModelRenderer;
            import net.minecraft.entity.LivingEntity;
            public class SampleArmorModel<T extends LivingEntity> extends BipedModel<T> {
                private final ModelRenderer crest;
                public SampleArmorModel() {
                    super(0.5F);
                    this.textureWidth = 64;
                    this.textureHeight = 96;
                    this.bipedBody = new ModelRenderer(this);
                    this.crest = new ModelRenderer(this, 0, 0);
                    this.crest.setTextureOffset(16, 16);
                    this.crest.setTextureSize(64, 96);
                    this.bipedBody.addChild(this.crest);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleZeroCtorBe.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.tileentity.SignTileEntity;
            public class SampleZeroCtorBe extends SignTileEntity {
                @Override protected void invalidateCaps() { super.invalidateCaps(); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleIndirectContainer.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.block.AbstractFurnaceBlock;
            import net.minecraft.block.material.Material;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.world.IBlockReader;
            public class SampleIndirectContainer extends AbstractFurnaceBlock {
                public SampleIndirectContainer() {
                    super(Properties.create(Material.ROCK).hardnessAndResistance(3.5F).setLightLevel(s -> s.get(LIT) ? 13 : 0));
                }
                @Override public TileEntity createNewTileEntity(IBlockReader world) {
                    return new SampleZeroCtorBe();
                }
                @Override protected void openContainer(net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, net.minecraft.entity.player.PlayerEntity player) {}
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleMobEntity.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.entity.EntityType;
            import net.minecraft.entity.MobEntity;
            import net.minecraft.entity.ai.attributes.AttributeModifierMap;
            import net.minecraft.entity.passive.TameableEntity;
            import net.minecraft.world.World;
            public class SampleMobEntity extends MobEntity {
                protected SampleMobEntity(EntityType<? extends MobEntity> t, World w) { super(t, w); }
                public static AttributeModifierMap.MutableAttribute getAttributes() { return MobEntity.func_233666_p_(); }
                public static void registerAttr() { Object o = SampleMobEntity.getAttributes(); }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleFurnaceBe.java").writeText(
            """
            package com.example.b6;
            import net.minecraft.entity.player.PlayerInventory;
            import net.minecraft.inventory.container.Container;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.crafting.IRecipeType;
            import net.minecraft.tileentity.AbstractFurnaceTileEntity;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.util.text.TranslationTextComponent;
            import net.minecraftforge.common.ForgeHooks;
            public class SampleFurnaceBe extends AbstractFurnaceTileEntity {
                public SampleFurnaceBe() { super(TileEntityType.FURNACE, IRecipeType.SMELTING); }
                @Override protected ITextComponent getDefaultName() { return new TranslationTextComponent("f"); }
                @Override protected Container createMenu(int id, PlayerInventory inv) { return null; }
                public void customTick(ItemStack fuel) {
                    if (!this.isBurning() && this.canSmelt(null)) {
                        this.recipesUsed = ForgeHooks.getBurnTime(fuel);
                        this.smelt(null);
                    }
                    int t = this.getCookTime();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleScreenAndApi.java").writeText(
            """
            package com.example.b6;
            import com.google.gson.JsonObject;
            import net.minecraft.block.*;
            import net.minecraft.block.material.Material;
            import net.minecraft.client.gui.screen.inventory.ContainerScreen;
            import net.minecraft.entity.player.PlayerInventory;
            import net.minecraft.inventory.container.Container;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.crafting.Ingredient;
            import net.minecraft.item.crafting.ShapedRecipe;
            import net.minecraft.tags.ITag;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.world.gen.feature.Feature;
            import net.minecraft.world.gen.feature.IFeatureConfig;
            import net.minecraft.world.gen.placement.ChanceConfig;
            import net.minecraft.world.gen.placement.Placement;
            import net.minecraftforge.common.ToolType;
            import com.mojang.blaze3d.matrix.MatrixStack;
            public abstract class SampleScreenAndApi extends ContainerScreen<Container> {
                public SampleScreenAndApi(Container c, PlayerInventory inv, ITextComponent t) { super(c, inv, t); }
                public void checkScreen(MatrixStack ms) { this.font.drawString(ms, this.playerInventory.getDisplayName(), 0, 0, 0); }
                public static ItemStack parseItem(JsonObject o) { return ShapedRecipe.deserializeItem(o); }
                public static Ingredient fromTag(ITag<Item> tag) { return Ingredient.fromTag(tag); }
                public static boolean checkTool(ToolType tt) { return tt == ToolType.AXE; }
                public static Block.Properties mkProps() { return Block.Properties.create(Material.ROCK).hardnessAndResistance(1.0F); }
                public static Object mkFeat() {
                    return Feature.NO_OP.withConfiguration(IFeatureConfig.NO_FEATURE_CONFIG).withPlacement(Placement.LAVA_LAKE.configure(new ChanceConfig(10))).square().func_242731_b(2);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleBatch4Contracts.java").writeText(
            """
            package com.example.b6;
            import java.util.List;
            import net.minecraft.block.Block;
            import net.minecraft.block.Blocks;
            import net.minecraft.block.CauldronBlock;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.ai.goal.TemptGoal;
            import net.minecraft.entity.CreatureEntity;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.crafting.Ingredient;
            import net.minecraft.util.IStringSerializable;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.MutableBoundingBox;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.world.World;
            import net.minecraft.world.storage.WorldSavedData;
            import net.minecraftforge.common.ToolType;
            import java.util.function.Supplier;
            public class SampleBatch4Contracts extends Item {
                public enum Kind implements IStringSerializable { A; @Override public String getString() { return "a"; } }
                public SampleBatch4Contracts(Properties p) {
                    super(p.addToolType(ToolType.AXE, 1));
                }
                @Override public boolean showDurabilityBar(ItemStack s) { return true; }
                @Override public double getDurabilityForDisplay(ItemStack s) { return 0.5D; }
                public static String checkEnum(Kind k) { return k.getString(); }
                public static Object renderRef() { Supplier<Object> s = () -> (java.util.function.Function<ResourceLocation, RenderType>) RenderType::getEntitySolid; return Blocks.STONE::getDefaultState; }
                public static void tempt(CreatureEntity c, Ingredient ing) { new TemptGoal(c, 1.0D, false, ing); }
                public static void cauldron(CauldronBlock c, World w, BlockPos p) { c.setWaterLevel(w, p, w.getBlockState(p), 1); }
                public static void randCheck() { Object r = random; }
                public static class MyData extends WorldSavedData {
                    public MyData() { super("id"); }
                    @Override public void read(CompoundNBT n) {}
                    @Override public CompoundNBT write(CompoundNBT n) { return n; }
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(
            modDir,
            routeCtx,
            PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val placementAfter = pkgDir.resolve("SamplePlacement.java").readText()
        assertTrue("import net.minecraft.MethodsReturnNonnullByDefault;" in placementAfter, placementAfter)
        assertFalse("mcp.MethodsReturnNonnullByDefault" in placementAfter, placementAfter)
        assertTrue("extends PlacementModifier" in placementAfter, placementAfter)
        assertTrue("Codec<SamplePlacement> CODEC = Codec.unit(SamplePlacement::new);" in placementAfter, placementAfter)
        assertTrue("PlacementModifierType<SamplePlacement> TYPE = () -> CODEC;" in placementAfter, placementAfter)
        assertTrue("getPositions(PlacementContext helper, Random random, BlockPos pos)" in placementAfter, placementAfter)
        assertTrue("PlacementModifierType<SamplePlacement> type()" in placementAfter, placementAfter)
        assertTrue("return TYPE;" in placementAfter, placementAfter)

        val regAfter = pkgDir.resolve("SamplePlacementsReg.java").readText()
        assertTrue("DeferredRegister<PlacementModifierType<?>>" in regAfter, regAfter)
        assertTrue("Registry.PLACEMENT_MODIFIER_REGISTRY" in regAfter, regAfter)
        assertTrue("RegistryObject<PlacementModifierType<SamplePlacement>> CUSTOM = register(\"custom\", () -> SamplePlacement.TYPE)" in regAfter, regAfter)

        val cfgAfter = pkgDir.resolve("SampleConfigured.java").readText()
        assertTrue("public static final PlacedFeature CF_A = new PlacedFeature(Holder.direct(new ConfiguredFeature<>(Feature.NO_OP, FeatureConfiguration.NONE)), java.util.List.of(new SamplePlacement()));" in cfgAfter, cfgAfter)
        assertTrue("CountOnEveryLayerPlacement.of(2)" in cfgAfter, cfgAfter)
        assertTrue("Registry<PlacedFeature> registry = BuiltinRegistries.PLACED_FEATURE;" in cfgAfter, cfgAfter)
        assertTrue("Registry.register(BuiltinRegistries.PLACED_FEATURE, new ResourceLocation(\"b6\", \"cf_b\"), CF_B);" in cfgAfter, cfgAfter)
        assertTrue(".add(Holder.direct(CF_A))" in cfgAfter, cfgAfter)

        val catAfter = pkgDir.resolve("SampleCatalogUse.java").readText()
        assertTrue("import com.example.extlib.world.NewRandomizer;" in catAfter, catAfter)
        assertTrue("private final NewRandomizer sel = new NewRandomizer()" in catAfter, catAfter)
        assertFalse("OldSelector" in catAfter, catAfter)

        val renAfter = pkgDir.resolve("SampleClientRenderAndSounds.java").readText()
        assertTrue("ModelPartSupport.create(24, 12, 0, 0)" in renAfter, renAfter)
        assertTrue("ModelPartSupport.addBox(this.box," in renAfter, renAfter)
        assertFalse("LevelHeightAccessor" in renAfter, renAfter)
        assertTrue("RenderSystem.setShaderTexture(0, tex)" in renAfter, renAfter)
        assertTrue("RenderSystem.setShader(GameRenderer::getPositionColorTexShader);" in renAfter, renAfter)
        assertTrue("bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR_TEX);" in renAfter, renAfter)
        assertTrue("event.getPoseStack()" in renAfter, renAfter)
        assertTrue("player.level.playSound(player," in renAfter, renAfter)
        assertTrue("state.hasBlockEntity()" in renAfter, renAfter)
        assertTrue("player.canChangeDimensions()" in renAfter, renAfter)
        assertTrue("Occupancy.ANY" in renAfter, renAfter)

        val blkDestroyAfter = pkgDir.resolve("SampleDestroyBlock.java").readText()
        assertTrue("public boolean onDestroyedByPlayer(" in blkDestroyAfter, blkDestroyAfter)
        assertTrue("super.onDestroyedByPlayer(" in blkDestroyAfter, blkDestroyAfter)

        val fluidAfter = pkgDir.resolve("SampleFluidReg.java").readText()
        assertTrue("public static void mpInitRegistryFluid()" in fluidAfter, fluidAfter)
        assertTrue("mpInitRegistryFluid();" in fluidAfter, fluidAfter)
        val initBlock = fluidAfter.substringAfter("public static void init()").substringBefore("private static void registerFluids")
        assertFalse("CUSTOM_FLUID =" in initBlock, initBlock)

        val stickAfter = pkgDir.resolve("SampleDebugStick.java").readText()
        assertTrue("import net.minecraft.world.WorldlyContainer;" in stickAfter, stickAfter)
        assertTrue("public void handleClick(" in stickAfter, stickAfter)
        assertTrue("this.handleClick(" in stickAfter, stickAfter)
        assertFalse("handleInteraction" in stickAfter, stickAfter)
        val atFile = modDir.resolve("src/main/resources/META-INF/accesstransformer.cfg")
        if (Files.isRegularFile(atFile)) {
            val atText = atFile.readText()
            assertFalse("m_150802_" in atText, atText)
            assertFalse("handleInteraction" in atText, atText)
        }

        val gradleCheck = Forge1165To1182GradleBuildPass(Forge1165SdkContext()).rewriteBuildGradle(
            source = """
                repositories { mavenCentral() }
                dependencies {
                    minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
                    implementation fg.deobf("com.blamejared.crafttweaker:CraftTweaker-1.16.5:7.1.2")
                }
            """.trimIndent(),
            hasMixinConfig = false,
            atPaths = emptyList(),
            stagedLibs = listOf(
                Forge1165To1182GradleBuildPass.StagedLib("Blame-1.18.2.jar", "blame", "blank:Blame:1.18.2", setOf("blame"), null, "com.example:blame"),
                Forge1165To1182GradleBuildPass.StagedLib("CraftTweaker-forge-1.18.2-9.1.207.jar", "crafttweaker", "blank:CraftTweaker-forge-1.18.2:9.1.207", setOf("crafttweaker"), null, "com.blamejared.crafttweaker:crafttweaker"),
            ),
        )
        assertTrue("blank:CraftTweaker-forge-1.18.2:9.1.207" in gradleCheck, gradleCheck)
        assertFalse("fg.deobf('blank:Blame:1.18.2')\n// replaced" in gradleCheck, gradleCheck)

        val contractsAfter = pkgDir.resolve("SampleBatchContracts.java").readText()
        assertTrue("import net.minecraft.world.level.block.LanternBlock;" in contractsAfter, contractsAfter)
        assertTrue("import net.minecraft.tags.TagKey;" in contractsAfter, contractsAfter)
        assertTrue("TagKey<Item> RELIC = ItemTags.create(new ResourceLocation(\"b6\", \"relic\"));" in contractsAfter, contractsAfter)
        assertTrue("import net.minecraft.world.DifficultyInstance;" in contractsAfter, contractsAfter)
        assertTrue("PlayMessages.SpawnEntity pkt" in contractsAfter, contractsAfter)
        assertTrue("extends WeightedEntry.IntrusiveBase" in contractsAfter, contractsAfter)
        assertTrue("public T fromJson(ResourceLocation id, JsonObject json)" in contractsAfter, contractsAfter)
        assertTrue("public T fromNetwork(ResourceLocation id, FriendlyByteBuf buf)" in contractsAfter, contractsAfter)

        val dimTypeAfter = modDir.resolve("src/main/resources/data/b6/dimension_type/sample.json").readText()
        assertTrue("\"#b6:infiniburn\"" in dimTypeAfter, dimTypeAfter)
        assertTrue("\"min_y\": 0" in dimTypeAfter, dimTypeAfter)
        assertTrue("\"height\": 256" in dimTypeAfter, dimTypeAfter)

        val noiseAfter = modDir.resolve("src/main/resources/data/b6/worldgen/noise_settings/sample.json").readText()
        assertTrue("\"noise_router\"" in noiseAfter, noiseAfter)
        assertTrue("\"surface_rule\"" in noiseAfter, noiseAfter)
        assertTrue("\"terrain_shaper\"" in noiseAfter, noiseAfter)

        assertTrue(Files.isRegularFile(pkgDir.resolve("BiomeLayerSupport.java")))
        assertTrue(Files.isRegularFile(pkgDir.resolve("SurfaceBuilderSupport.java")))

        val layerHelperAfter = pkgDir.resolve("SampleLayerHelper.java").readText()
        assertTrue("import static com.example.b6.BiomeLayerSupport.*;" in layerHelperAfter, layerHelperAfter)
        assertTrue("import static com.example.b6.SurfaceBuilderSupport.*;" in layerHelperAfter, layerHelperAfter)
        assertTrue("import static net.minecraft.world.level.levelgen.GenerationStep.Decoration.*;" in layerHelperAfter, layerHelperAfter)
        assertTrue("PlacementUtils.inlinePlaced(Holder.direct(" in layerHelperAfter, layerHelperAfter)
        assertTrue("new MobSpawnSettings.Builder().build()" in layerHelperAfter, layerHelperAfter)
        assertFalse("WorldGenRegistries.register" in layerHelperAfter, layerHelperAfter)
        assertFalse("this;" in layerHelperAfter, layerHelperAfter)

        val biomeSourceAfter = pkgDir.resolve("SampleBiomeSource.java").readText()
        assertTrue("RegistryOps.retrieveRegistry(" in biomeSourceAfter, biomeSourceAfter)
        assertTrue("::getOrCreateHolder" in biomeSourceAfter, biomeSourceAfter)
        assertTrue("Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler)" in biomeSourceAfter, biomeSourceAfter)
        assertTrue("Biomes.THE_VOID" in biomeSourceAfter, biomeSourceAfter)
        assertFalse("@OnlyIn" in biomeSourceAfter, biomeSourceAfter)

        val chunkGenAfter = pkgDir.resolve("SampleNoiseChunkGen.java").readText()
        assertTrue("extends NoiseBasedChunkGenerator" in chunkGenAfter, chunkGenAfter)
        assertTrue("ChunkGenerator.commonCodec(c).and(" in chunkGenAfter, chunkGenAfter)
        assertTrue("withSeed(long seed)" in chunkGenAfter, chunkGenAfter)

        val tagCheckAfter = pkgDir.resolve("SampleTagCheck.java").readText()
        assertTrue("Iterables.size(Registry.ITEM.getTagOrEmpty(ItemTags.create(id)))" in tagCheckAfter, tagCheckAfter)

        val wailaAfter = pkgDir.resolve("SampleWailaProvider.java").readText()
        assertTrue("import mcp.mobius.waila.api.config.IPluginConfig;" in wailaAfter, wailaAfter)
        assertTrue("public IElement getIcon(BlockAccessor accessor, IPluginConfig config, IElement currentIcon)" in wailaAfter, wailaAfter)
        assertTrue("return currentIcon;" in wailaAfter, wailaAfter)
        assertTrue("public void appendTooltip(ITooltip tooltip, BlockAccessor accessor, IPluginConfig config)" in wailaAfter, wailaAfter)
        assertTrue("private static void addLine(ITooltip tooltip)" in wailaAfter, wailaAfter)

        val armorAfter = pkgDir.resolve("SampleArmorModel.java").readText()
        assertTrue("ModelPartSupport.setTexWidth(this, 64)" in armorAfter, armorAfter)
        assertTrue("ModelPartSupport.setTexHeight(this, 96)" in armorAfter, armorAfter)
        assertTrue("ModelPartSupport.reset(this.body, this)" in armorAfter, armorAfter)
        assertTrue("ModelPartSupport.texOffs(this.crest, 16, 16)" in armorAfter, armorAfter)
        assertTrue("ModelPartSupport.setTexSize(this.crest, 64, 96)" in armorAfter, armorAfter)
        assertTrue("ModelPartSupport.addChild(this.body, this.crest)" in armorAfter, armorAfter)

        val zeroCtorAfter = pkgDir.resolve("SampleZeroCtorBe.java").readText()
        assertTrue("public SampleZeroCtorBe(BlockPos pos, BlockState state)" in zeroCtorAfter, zeroCtorAfter)
        assertTrue("public void invalidateCaps()" in zeroCtorAfter, zeroCtorAfter)

        val indContainerAfter = pkgDir.resolve("SampleIndirectContainer.java").readText()
        assertTrue("public BlockEntity newBlockEntity(BlockPos pos, BlockState state)" in indContainerAfter, indContainerAfter)
        assertTrue("return new SampleZeroCtorBe(pos, state);" in indContainerAfter, indContainerAfter)
        assertTrue("s.getValue(LIT)" in indContainerAfter, indContainerAfter)

        val mobAfter = pkgDir.resolve("SampleMobEntity.java").readText()
        assertTrue("createAttributes()" in mobAfter, mobAfter)
        assertFalse("getAttributes()" in mobAfter, mobAfter)

        val furnAfter = pkgDir.resolve("SampleFurnaceBe.java").readText()
        assertTrue("this.isLit()" in furnAfter, furnAfter)
        assertTrue("this.canBurn(null, this.items, this.getMaxStackSize())" in furnAfter, furnAfter)
        assertTrue("this.litDuration = ForgeHooks.getBurnTime(fuel, null);" in furnAfter, furnAfter)
        assertTrue("this.burn(null, this.items, this.getMaxStackSize())" in furnAfter, furnAfter)
        assertTrue("AbstractFurnaceBlockEntity.getTotalCookTime(this.level, this.recipeType, this)" in furnAfter, furnAfter)

        val screenApiAfter = pkgDir.resolve("SampleScreenAndApi.java").readText()
        assertTrue("this.playerInventoryTitle" in screenApiAfter, screenApiAfter)
        assertTrue("ShapedRecipe.itemStackFromJson(o)" in screenApiAfter, screenApiAfter)
        assertTrue("Ingredient.of(tag)" in screenApiAfter, screenApiAfter)
        assertTrue("ToolActions.AXE_STRIP" in screenApiAfter, screenApiAfter)
        assertTrue("BlockBehaviour.Properties.of(Material.STONE).strength(1.0F)" in screenApiAfter, screenApiAfter)
        assertTrue("new ConfiguredFeature<>(Feature.NO_OP, FeatureConfiguration.NONE)" in screenApiAfter, screenApiAfter)

        val b4After = pkgDir.resolve("SampleBatch4Contracts.java").readText()
        assertTrue("getSerializedName()" in b4After, b4After)
        assertTrue("RenderType::entitySolid" in b4After, b4After)
        assertTrue("Blocks.STONE::defaultBlockState" in b4After, b4After)
        assertTrue("new TemptGoal(c, 1.0D, ing, false)" in b4After, b4After)
        assertTrue("LayeredCauldronBlock.lowerFillLevel(" in b4After, b4After)
        assertTrue("isBarVisible(ItemStack s)" in b4After, b4After)
        assertTrue("getBarWidth(ItemStack s)" in b4After, b4After)
        assertTrue("private static final Random random = new Random();" in b4After, b4After)
        assertFalse("addToolType" in b4After, b4After)
    }

    @Test
    fun `batch 5 post-rename entity, item, structure, carver, and tree contracts migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return
        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)!!

        val tempRoot = Files.createTempDirectory("modporter-b5-test-")
        val modDir = tempRoot.resolve("b5mod")
        val pkgDir = modDir.resolve("src/main/java/com/example/b5").createDirectories()
        val thirdPartyDir = modDir.resolve("src/main/java/org/thirdparty").createDirectories()
        thirdPartyDir.resolve("SampleThirdPartyStub.java").writeText("package org.thirdparty;\npublic class SampleThirdPartyStub {}\n")
        pkgDir.resolve("SampleB5Mod.java").writeText(
            """
            package com.example.b5;
            import com.mojang.serialization.Codec;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.registry.Registry;
            import net.minecraftforge.fml.common.Mod;
            @Mod("b5mod")
            public class SampleB5Mod {
                public static final Codec<SampleBiomeCodec> CODEC_REG = Registry.register(Registry.BIOME_SOURCE, new ResourceLocation("b5mod", "bs"), SampleBiomeCodec.CODEC);
                public static class SampleBiomeCodec { public static final Codec<SampleBiomeCodec> CODEC = Codec.unit(SampleBiomeCodec::new); }
            }
            """.trimIndent()
        )
        modDir.resolve("src/main/resources/META-INF").createDirectories().resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[36,)"
            license="MIT"
            [[mods]]
            modId="b5mod"
            version="1.0.0"
            displayName="B5 Mod"
            """.trimIndent()
        )
        modDir.resolve("build.gradle").writeText(
            """
            minecraft {
                mappings channel: 'snapshot', version: '20210309-1.16.5'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
            }
            """.trimIndent()
        )

        pkgDir.resolve("SampleEntityContracts.java").writeText(
            """
            package com.example.b5;
            import java.util.List;
            import java.util.Random;
            import net.minecraft.entity.*;
            import net.minecraft.entity.ai.goal.Goal;
            import net.minecraft.inventory.EquipmentSlotType;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.math.AxisAlignedBB;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.IWorld;
            import net.minecraft.world.World;
            public class SampleEntityContracts extends MobEntity {
                protected SampleEntityContracts(EntityType<? extends MobEntity> t, World w) { super(t, w); }
                public static boolean canSpawn(EntityType<SampleEntityContracts> t, IWorld w, SpawnReason r, BlockPos p, Random rand) {
                    return true;
                }
                public static void regSpawn(EntityType<SampleEntityContracts> t) {
                    EntitySpawnPlacementRegistry.register(t, EntitySpawnPlacementRegistry.PlacementType.ON_GROUND, net.minecraft.world.gen.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, SampleEntityContracts::canSpawn);
                }
                @Override
                public void remove() { super.remove(); }
                @Override
                public void applyKnockback(float strength, double rx, double rz) { super.applyKnockback(strength, rx, rz); }
                public void helpers(IWorld w, BlockPos pos) {
                    List<SampleEntityContracts> list = this.world.getEntitiesWithinAABB(this.getClass(), new AxisAlignedBB(pos));
                    boolean b = !list.isEmpty() && this.isEntityEqual(list.get(0));
                    EquipmentSlotType.Group g = EquipmentSlotType.Group.ARMOR;
                    java.util.function.Predicate<net.minecraft.entity.monster.PatrollingMonster> p = (e) -> e.notInRaid();
                }
            }
            """.trimIndent()
        )

        pkgDir.resolve("SampleItemContracts.java").writeText(
            """
            package com.example.b5;
            import net.minecraft.entity.LivingEntity;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemStack;
            import net.minecraft.util.WeightedRandom;
            import net.minecraft.world.biome.Biome;
            import java.util.Collections;
            import java.util.List;
            import java.util.Random;
            public class SampleItemContracts extends Item {
                public static class Entry extends WeightedRandom.Item { public int quality = 1; public Entry(int w) { super(w); } }
                public SampleItemContracts() { super(new Properties().setISTER(() -> SampleRenderer::new)); }
                @Override public boolean isShield(ItemStack stack, LivingEntity entity) { return true; }
                @Override public boolean showDurabilityBar(ItemStack stack) { return super.showDurabilityBar(stack); }
                @Override public int getRGBDurabilityForDisplay(ItemStack stack) { return super.getRGBDurabilityForDisplay(stack); }
                public static int pickQuality(Random r, List<Entry> list) {
                    return WeightedRandom.getRandomItem(r, list).quality;
                }
                public static Biome.RainType checkRain() { return Biome.RainType.NONE; }
                public static class SampleRenderer extends net.minecraft.client.renderer.tileentity.ItemStackTileEntityRenderer {}
            }
            """.trimIndent()
        )

        pkgDir.resolve("SampleStructureAndPiece.java").writeText(
            """
            package com.example.b5;
            import com.mojang.serialization.Codec;
            import java.util.List;
            import java.util.Random;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.ChunkPos;
            import net.minecraft.util.math.MutableBoundingBox;
            import net.minecraft.util.registry.DynamicRegistries;
            import net.minecraft.world.ISeedReader;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.biome.provider.BiomeProvider;
            import net.minecraft.world.gen.ChunkGenerator;
            import net.minecraft.world.gen.feature.NoFeatureConfig;
            import net.minecraft.world.gen.feature.structure.*;
            import net.minecraft.world.gen.feature.template.PlacementSettings;
            import net.minecraft.world.gen.feature.template.Template;
            import net.minecraft.world.gen.feature.template.TemplateManager;
            import net.minecraft.world.server.ServerWorld;
            public class SampleStructureAndPiece extends Structure<NoFeatureConfig> {
                public SampleStructureAndPiece(Codec<NoFeatureConfig> c) { super(c); }
                @Override public IStartFactory<NoFeatureConfig> getStartFactory() { return Start::new; }
                public static void checkStart(ServerWorld sw, BlockPos pos) {
                    StructureStart<?> st = sw.func_241112_a_().getStructureStart(pos, true, null);
                    if (st instanceof Start) { Start cast = (Start) st; }
                }
                public static boolean checkBiomes(BiomeProvider bp, ChunkGenerator gen) {
                    for (Biome b : bp.getBiomes(0, 64, 0, 16)) {
                        if (!b.getGenerationSettings().hasStructure(null)) return false;
                    }
                    return true;
                }
                public static class Start extends StructureStart<NoFeatureConfig> {
                    public Start(Structure<NoFeatureConfig> s, int x, int z, MutableBoundingBox b, int r, long sd) { super(s, x, z, b, r, sd); }
                    @Override public void func_230364_a_(DynamicRegistries regs, ChunkGenerator gen, TemplateManager mgr, int cx, int cz, Biome b, NoFeatureConfig cfg) {
                        SamplePiece p = new SamplePiece(mgr, new BlockPos(cx, 64, cz));
                        this.components.add(p);
                        this.recalculateStructureSize();
                        this.bounds.offset(0, 1, 0);
                        for (StructurePiece sp : this.components) { sp.offset(0, 1, 0); }
                    }
                }
                public static void addCustom(List<StructurePiece> list, StructurePiece parent, Random rand) {
                    if (StructurePiece.findCollisionPiece(list, new MutableBoundingBox(0,0,0,1,1,1)) == null) {
                        list.add(parent);
                    }
                }
                public static class SamplePiece extends TemplateStructurePiece {
                    public SamplePiece(TemplateManager mgr, BlockPos pos) {
                        super(IStructurePieceType.IGLOO, 0);
                        Template t = mgr.getTemplate(new ResourceLocation("b5", "p"));
                        this.setup(t, pos, new PlacementSettings());
                    }
                    public SamplePiece(TemplateManager mgr, CompoundNBT nbt) { super(IStructurePieceType.IGLOO, nbt); }
                    @Override public void buildComponent(StructurePiece p, List<StructurePiece> list, Random rand) { addCustom(list, p, rand); }
                    @Override protected void handleDataMarker(String f, BlockPos p, net.minecraft.world.IServerWorld w, Random r, MutableBoundingBox b) {}
                    @Override protected void readAdditional(CompoundNBT nbt) { super.readAdditional(nbt); }
                }
            }
            """.trimIndent()
        )

        pkgDir.resolve("SampleCarverAndTree.java").writeText(
            """
            package com.example.b5;
            import com.mojang.serialization.Codec;
            import java.util.*;
            import java.util.function.Function;
            import net.minecraft.block.Blocks;
            import net.minecraft.block.trees.Tree;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.MutableBoundingBox;
            import net.minecraft.world.IWorld;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.chunk.IChunk;
            import net.minecraft.world.gen.IWorldGenerationReader;
            import net.minecraft.world.gen.carver.ConfiguredCarver;
            import net.minecraft.world.gen.carver.WorldCarver;
            import net.minecraft.world.gen.feature.*;
            import net.minecraft.world.gen.foliageplacer.FoliagePlacer;
            import net.minecraft.world.gen.foliageplacer.FoliagePlacerType;
            import net.minecraft.world.gen.trunkplacer.AbstractTrunkPlacer;
            import net.minecraft.world.gen.trunkplacer.TrunkPlacerType;
            public class SampleCarverAndTree {
                public static class SampleCarver extends WorldCarver<ProbabilityConfig> {
                    public SampleCarver(Codec<ProbabilityConfig> c) { super(c, 256); }
                    @Override public boolean shouldCarve(Random r, int x, int z, ProbabilityConfig c) { return r.nextFloat() < c.probability; }
                    @Override public boolean carveRegion(IChunk ch, Function<BlockPos, Biome> bp, Random r, int sl, int x, int z, int mx, int mz, BitSet bs, ProbabilityConfig c) {
                        return this.func_222702_a(mx, mz, 0.0, 0.0, 0, 1, 1.0F);
                    }
                    @Override protected boolean func_222708_a(double a, double b, double c, int d) { return false; }
                    public static ConfiguredCarver<ProbabilityConfig> reg(SampleCarver cv) { return cv.func_242761_a(new ProbabilityConfig(0.1F)); }
                }
                public static class SampleChildCarver extends SampleCarver {
                    public SampleChildCarver(Codec<ProbabilityConfig> c) { super(c); }
                    @Override public boolean shouldCarve(Random r, int x, int z, ProbabilityConfig c) { return false; }
                    @Override public boolean carveRegion(IChunk ch, Function<BlockPos, Biome> bp, Random r, int sl, int x, int z, int mx, int mz, BitSet bs, ProbabilityConfig c) {
                        return this.func_222702_a(mx, mz, 0.0, 0.0, 0, 1, 1.0F);
                    }
                }
                public static class SampleTree extends Tree {
                    @Override protected ConfiguredFeature<BaseTreeFeatureConfig, ?> getTreeFeature(Random r, boolean b) { return null; }
                }
                public static class SampleTrunk extends AbstractTrunkPlacer {
                    public SampleTrunk(int a, int b, int c) { super(a, b, c); }
                    @Override protected TrunkPlacerType<?> func_230381_a_() { return TrunkPlacerType.STRAIGHT_TRUNK_PLACER; }
                    public int getBase(SampleTrunk tp) { return tp.field_236906_d_ + tp.field_236907_e_ + tp.field_236908_f_; }
                    @Override public List<FoliagePlacer.Foliage> func_230382_a_(IWorldGenerationReader w, Random r, int h, BlockPos p, Set<BlockPos> s, MutableBoundingBox box, BaseTreeFeatureConfig cfg) {
                        func_236913_a_(w, p, cfg.trunkProvider.getBlockState(r, p), box);
                        box.expandTo(MutableBoundingBox.createProper(0,0,0,1,1,1));
                        return Collections.emptyList();
                    }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleTeHolder.java").writeText(
            """
            package com.example.b5;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.registries.ObjectHolder;
            @ObjectHolder("b5mod")
            @Mod.EventBusSubscriber(modid = "b5mod", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class SampleTeHolder {
                public static final TileEntityType<?> SAMPLE_TE = null;
                @SubscribeEvent
                public static void registerTileEntities(RegistryEvent.Register<TileEntityType<?>> event) {}
            }
            """.trimIndent()
        )
        pkgDir.resolve("SamplePoi.java").writeText(
            """
            package com.example.b5;
            import com.google.common.collect.ImmutableSet;
            import net.minecraft.block.Blocks;
            import net.minecraft.village.PointOfInterestType;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "b5mod", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class SamplePoi {
                public static final PointOfInterestType SAMPLE_POI = PointOfInterestType.registerBlockStates(
                    new PointOfInterestType("b5mod:sample_poi", ImmutableSet.of(Blocks.STONE.getDefaultState()), 1, 1)
                );
                @SubscribeEvent
                public static void registerPoi(RegistryEvent.Register<PointOfInterestType> event) {
                    event.getRegistry().register(SAMPLE_POI);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleJsonAndPlayerModel.java").writeText(
            """
            package com.example.b5;
            import com.google.gson.JsonArray;
            import com.google.gson.JsonElement;
            import com.google.gson.JsonObject;
            import net.minecraft.client.renderer.entity.model.PlayerModel;
            import net.minecraft.entity.LivingEntity;
            import net.minecraft.util.JSONUtils;
            public class SampleJsonAndPlayerModel {
                public static JsonObject pickObj(JsonObject json) { return JSONUtils.getJsonObject(json, "ingredient"); }
                public static String pickStr(JsonObject json) { return JSONUtils.getString(json, "tag"); }
                public static JsonArray pickArr(JsonObject json) { return JSONUtils.getJsonArray(json, "items"); }
                public static String convertEl(JsonElement el) { return JSONUtils.getString(el, "val"); }
                public static PlayerModel<LivingEntity> makePlayer() { return new PlayerModel<>(0.0F, false); }
                public static class CustomPlayerModel extends PlayerModel<LivingEntity> {
                    public CustomPlayerModel(float s) { super(s, false); }
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(
            modDir,
            routeCtx,
            PipelineOptions(offline = true, sdkPair = sdkPair),
            dryRun = false,
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val entityAfter = pkgDir.resolve("SampleEntityContracts.java").readText()
        assertTrue("SampleEntityContracts::canSpawn" in entityAfter, entityAfter)
        assertTrue("ServerLevelAccessor w" in entityAfter, entityAfter)
        assertTrue("public void remove(Entity.RemovalReason reason)" in entityAfter, entityAfter)
        assertTrue("super.remove(reason);" in entityAfter, entityAfter)
        assertTrue("public void knockback(double strength, double rx, double rz)" in entityAfter, entityAfter)
        assertTrue("((Class<SampleEntityContracts>) this.getClass())" in entityAfter, entityAfter)
        assertTrue("this.is(list.get(0))" in entityAfter, entityAfter)
        assertTrue("EquipmentSlot.Type.ARMOR" in entityAfter, entityAfter)
        assertTrue("e.canJoinPatrol()" in entityAfter, entityAfter)

        val itemAfter = pkgDir.resolve("SampleItemContracts.java").readText()
        assertTrue("public boolean canPerformAction(ItemStack stack, ToolAction toolAction)" in itemAfter, itemAfter)
        assertTrue("return new SampleRenderer();" in itemAfter, itemAfter)
        assertTrue("super.isBarVisible(stack)" in itemAfter, itemAfter)
        assertTrue("super.getBarColor(stack)" in itemAfter, itemAfter)
        assertTrue(".orElse(null).quality" in itemAfter, itemAfter)
        assertTrue("Biome.Precipitation" in itemAfter, itemAfter)

        val structAfter = pkgDir.resolve("SampleStructureAndPiece.java").readText()
        assertTrue("PieceGeneratorSupplier.simple(" in structAfter, structAfter)
        assertTrue("ChunkGenerator.allConfigurations(" in structAfter, structAfter)
        assertTrue("st instanceof StructureStart" in structAfter, structAfter)
        assertTrue("for (Holder<Biome> _mpBiomeHolder : bp.getBiomesWithin(0, 64, 0, 16, gen.climateSampler()))" in structAfter, structAfter)
        assertTrue("Biome b = _mpBiomeHolder.value();" in structAfter, structAfter)
        assertTrue("piecesBuilder.addPiece(p);" in structAfter, structAfter)
        assertTrue("piecesBuilder.offsetPiecesVertically(1);" in structAfter, structAfter)
        assertTrue("public static void addCustom(StructurePieceAccessor list" in structAfter, structAfter)
        assertTrue("list.findCollisionPiece(" in structAfter, structAfter)
        assertTrue("list.addPiece(parent);" in structAfter, structAfter)
        assertTrue("protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag nbt)" in structAfter, structAfter)
        assertTrue("super.addAdditionalSaveData(context, nbt);" in structAfter, structAfter)
        assertTrue("private void setup(StructureTemplate template, BlockPos pos, StructurePlaceSettings settings)" in structAfter, structAfter)

        val ctAfter = pkgDir.resolve("SampleCarverAndTree.java").readText()
        assertTrue("extends WorldCarver<CarverConfiguration>" in ctAfter, ctAfter)
        assertTrue("super(c);" in ctAfter, ctAfter)
        assertTrue("public boolean isStartChunk(CarverConfiguration config, Random rand)" in ctAfter, ctAfter)
        assertTrue("public boolean carve(CarvingContext ctx, CarverConfiguration config" in ctAfter, ctAfter)
        assertTrue("WorldCarver.canReach(new ChunkPos(mx, mz)" in ctAfter, ctAfter)
        assertTrue("new CarverConfiguration(0.1F, ConstantHeight.of(" in ctAfter, ctAfter)
        assertTrue("tp.baseHeight + tp.heightRandA + tp.heightRandB" in ctAfter, ctAfter)
        assertTrue("Holder<? extends ConfiguredFeature<?, ?>> getConfiguredFeature(" in ctAfter, ctAfter)
        assertTrue("public List<FoliagePlacer.FoliageAttachment> placeTrunk(LevelSimulatedReader level" in ctAfter, ctAfter)
        assertTrue("box.encapsulate(BoundingBox.fromCorners(new Vec3i(0, 0, 0), new Vec3i(1, 1, 1)))" in ctAfter, ctAfter)

        val modMainAfter = pkgDir.resolve("SampleB5Mod.java").readText()
        assertTrue("public SampleB5Mod()" in modMainAfter, modMainAfter)
        assertTrue("RegistrySupport.unfreezeRegistries();" in modMainAfter, modMainAfter)
        assertFalse("static {\n        RegistrySupport.unfreezeRegistries();" in modMainAfter || "static { RegistrySupport.unfreezeRegistries();" in modMainAfter, modMainAfter)
        assertTrue("RegistrySupport.register(Registry.BIOME_SOURCE," in modMainAfter, modMainAfter)
        val regSupportAfter = pkgDir.resolve("RegistrySupport.java").readText()
        assertTrue("GameData.unfreezeData();" in regSupportAfter, regSupportAfter)
        assertFalse(Files.exists(thirdPartyDir.resolve("RegistrySupport.java")))

        val teHolderAfter = pkgDir.resolve("SampleTeHolder.java").readText()
        assertFalse("mpInitRegistryBlockEntityType" in teHolderAfter, teHolderAfter)
        assertTrue("public static final BlockEntityType<?> SAMPLE_TE = null;" in teHolderAfter, teHolderAfter)

        val poiAfter = pkgDir.resolve("SamplePoi.java").readText()
        assertFalse("mpInitRegistryPoiType" in poiAfter, poiAfter)
        assertTrue("public static final PoiType SAMPLE_POI =" in poiAfter, poiAfter)

        val jsonPmAfter = pkgDir.resolve("SampleJsonAndPlayerModel.java").readText()
        assertTrue("GsonHelper.getAsJsonObject(json, \"ingredient\")" in jsonPmAfter, jsonPmAfter)
        assertTrue("GsonHelper.getAsString(json, \"tag\")" in jsonPmAfter, jsonPmAfter)
        assertTrue("GsonHelper.getAsJsonArray(json, \"items\")" in jsonPmAfter, jsonPmAfter)
        assertTrue("GsonHelper.convertToString(el, \"val\")" in jsonPmAfter, jsonPmAfter)
        assertTrue("new PlayerModel<>(ModelPartSupport.createPlayerRoot(0.0F, false), false)" in jsonPmAfter, jsonPmAfter)
        assertTrue("super(ModelPartSupport.createPlayerRoot(s, false), false);" in jsonPmAfter, jsonPmAfter)
        val modelPartSupportAfter = pkgDir.resolve("ModelPartSupport.java").readText()
        assertTrue("createPlayerRoot(float inflate, boolean slim)" in modelPartSupportAfter, modelPartSupportAfter)
        assertTrue("\"ear\"" in modelPartSupportAfter && "\"jacket\"" in modelPartSupportAfter, modelPartSupportAfter)
    }

    @Test fun `lombok annotations expand cleanly and gradle lombok plugin is stripped`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val gradleBefore = """
            buildscript {
                dependencies {
                    classpath 'net.minecraftforge.gradle:ForgeGradle:4.1.+'
                    classpath 'io.freefair.gradle:lombok-plugin:4.+'
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply plugin: 'io.freefair.lombok'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.34'
                compileOnly 'org.projectlombok:lombok:1.18.20'
                annotationProcessor 'org.projectlombok:lombok:1.18.20'
            }
        """.trimIndent()
        val modDir = temp.resolve("lombokmod").createDirectories()
        modDir.resolve("build.gradle").writeText(gradleBefore)
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.34\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/lb").createDirectories()
        pkgDir.resolve("Defs.java").writeText(
            """
            package com.example.lb;
            import lombok.AccessLevel;
            import lombok.NoArgsConstructor;
            @NoArgsConstructor(access = AccessLevel.PRIVATE)
            public class Defs {
                public static final String X = "x";
            }
            """.trimIndent()
        )
        pkgDir.resolve("BuilderLike.java").writeText(
            """
            package com.example.lb;
            import lombok.AccessLevel;
            import lombok.Getter;
            @Getter(AccessLevel.PROTECTED)
            public class BuilderLike {
                private final String label = "a";
                private final boolean enabled = true;
            }
            """.trimIndent()
        )
        pkgDir.resolve("StatsData.java").writeText(
            """
            package com.example.lb;
            import lombok.AllArgsConstructor;
            import lombok.EqualsAndHashCode;
            import lombok.Getter;
            import lombok.NoArgsConstructor;
            import lombok.Setter;
            import lombok.ToString;
            import lombok.With;
            @Getter
            @NoArgsConstructor
            @AllArgsConstructor
            @EqualsAndHashCode(callSuper = true)
            @ToString
            @With
            public class StatsData {
                private float durability = 1.0F;
                @Setter private int count;
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val gradleAfter = modDir.resolve("build.gradle").readText()
        assertFalse("lombok" in gradleAfter.lowercase(), gradleAfter)
        assertTrue("ForgeGradle:6.0.54" in gradleAfter, gradleAfter)

        val defsAfter = pkgDir.resolve("Defs.java").readText()
        assertFalse("lombok" in defsAfter, defsAfter)
        assertTrue("private Defs()" in defsAfter, defsAfter)

        val builderAfter = pkgDir.resolve("BuilderLike.java").readText()
        assertFalse("lombok" in builderAfter, builderAfter)
        assertTrue("protected String getLabel()" in builderAfter, builderAfter)
        assertTrue("protected boolean isEnabled()" in builderAfter, builderAfter)

        val statsAfter = pkgDir.resolve("StatsData.java").readText()
        assertFalse("lombok" in statsAfter, statsAfter)
        assertTrue("public StatsData()" in statsAfter, statsAfter)
        assertTrue("public StatsData(float durability, int count)" in statsAfter, statsAfter)
        assertTrue("public float getDurability()" in statsAfter, statsAfter)
        assertTrue("public void setCount(int count)" in statsAfter, statsAfter)
        assertTrue("public StatsData withDurability(float durability)" in statsAfter, statsAfter)
        assertTrue("public boolean equals(Object o)" in statsAfter, statsAfter)
        assertTrue("super.equals(o)" in statsAfter, statsAfter)
        assertTrue("public int hashCode()" in statsAfter, statsAfter)
        assertTrue("public String toString()" in statsAfter, statsAfter)
    }

    @Test fun `publishing plugins http repos unreferenced runtime dev mods and additive resource srcDirs migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val modDir = temp.resolve("pubmod").createDirectories()
        modDir.resolve("src/main/java/com/example/pub").createDirectories()
        modDir.resolve("src/main/java/com/example/pub/PubMod.java").writeText(
            """
            package com.example.pub;
            import net.minecraftforge.fml.common.Mod;
            @Mod("pubmod")
            public class PubMod {
                public PubMod() {}
            }
            """.trimIndent()
        )
        val mainRes = modDir.resolve("src/main/resources/META-INF").createDirectories()
        modDir.resolve("src/generated/resources").createDirectories()
        modDir.resolve("src/custom/resources").createDirectories()
        mainRes.resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[36,)"
            [[mods]]
            modId="pubmod"
            version="1.0"
            [[dependencies.pubmod]]
                modId="forge"
                mandatory=true
                versionRange="[36,)"
                ordering="NONE"
                side="BOTH"
            [[dependencies.pubmod]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.16.5]"
                ordering="NONE"
                side="BOTH"
            """.trimIndent()
        )
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                dependencies {
                    classpath 'net.minecraftforge.gradle:ForgeGradle:4.1.7'
                    classpath 'gradle.plugin.com.matthewprenger:CurseGradle:1.4.0'
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply plugin: 'com.matthewprenger.cursegradle'
            repositories {
                maven { url 'http://example.invalid/maven' }
            }
            sourceSets {
                main {
                    resources {
                        srcDirs 'src/generated/resources'
                    }
                }
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.34'
                runtimeOnly fg.deobf("org.example.devmod:devmod-${'$'}{version_minecraft}:${'$'}{version_dev}")
            }
            curseforge {
                project {
                    apiKey = 0
                    relations {
                        requiredDependency 'foo'
                    }
                }
            }
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText("version_minecraft=1.16.5\nversion_dev=1.0\n")

        assertEquals(
            listOf("src/main/resources", "src/generated/resources"),
            Forge1165JavaLayout.sourceRoots(modDir, resources = true)
        )

        val plusEqDir = temp.resolve("pluseqmod").createDirectories()
        plusEqDir.resolve("src/main/resources").createDirectories()
        plusEqDir.resolve("src/generated/resources").createDirectories()
        plusEqDir.resolve("build.gradle").writeText(
            """
            sourceSets {
                main {
                    resources {
                        srcDirs += "${'$'}rootDir/src/generated/resources"
                    }
                }
            }
            """.trimIndent()
        )
        assertEquals(
            listOf("src/main/resources", "src/generated/resources"),
            Forge1165JavaLayout.sourceRoots(plusEqDir, resources = true)
        )

        val replaceDir = temp.resolve("replacemod").createDirectories()
        replaceDir.resolve("src/main/resources").createDirectories()
        replaceDir.resolve("src/custom/resources").createDirectories()
        replaceDir.resolve("build.gradle").writeText(
            """
            sourceSets {
                main {
                    resources {
                        srcDirs = ['src/custom/resources']
                    }
                }
            }
            """.trimIndent()
        )
        assertEquals(
            listOf("src/custom/resources"),
            Forge1165JavaLayout.sourceRoots(replaceDir, resources = true)
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val gradleAfter = modDir.resolve("build.gradle").readText()
        assertFalse("cursegradle" in gradleAfter.lowercase(), gradleAfter)
        assertFalse(Regex("""(?m)^[ \t]*curseforge\s*\{""").containsMatchIn(gradleAfter), gradleAfter)
        assertTrue("allowInsecureProtocol = true" in gradleAfter, gradleAfter)
        assertTrue("// unreferenced 1.16.x dev dependency omitted: runtimeOnly fg.deobf(\"org.example.devmod:devmod-" in gradleAfter, gradleAfter)

        val tomlAfter = mainRes.resolve("mods.toml").readText()
        assertTrue("loaderVersion=\"[40,)\"" in tomlAfter, tomlAfter)
        assertTrue("versionRange=\"[40.3.0,)\"" in tomlAfter, tomlAfter)
        assertTrue("versionRange=\"[1.18.2,1.19)\"" in tomlAfter, tomlAfter)
    }

    @Test fun `generic catalog api evolution rules migrate without reflection or mod hardcodes`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        val catalogFile = Path.of(System.getenv("MODPORTER_FORGE1182_ROOT") ?: ".modporter").resolve("catalog/catalog-1182.json")
        if (!Files.isRegularFile(sdkBundle) || !Files.isRegularFile(catalogFile)) return

        val modDir = temp.resolve("catapimod").createDirectories()
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.34\n")
        modDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.34'
                implementation fg.deobf('slimeknights.mantle:Mantle:1.16.5-1.6.157')
                implementation fg.deobf('slimeknights.tconstruct:TConstruct:1.16.5-3.3.4.335')
            }
            """.trimIndent()
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/catapi").createDirectories()
        pkgDir.resolve("CustomMods.java").writeText(
            """
            package com.example.catapi;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.RegistryObject;
            import slimeknights.tconstruct.library.modifiers.Modifier;
            import slimeknights.tconstruct.tools.modifiers.traits.general.CultivatedModifier;
            import slimeknights.tconstruct.tools.modifiers.traits.general.SolarPoweredModifier;
            public class CustomMods {
                private static final DeferredRegister<Modifier> MODS = DeferredRegister.create(Modifier.class, "catapi");
                public static final RegistryObject<CultivatedModifier> CULTIVATED = MODS.register("cultivated", CultivatedModifier::new);
                public static final RegistryObject<SolarPoweredModifier> SOLAR = MODS.register("solar", SolarPoweredModifier::new);
                public static void init() {
                    IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
                    MODS.register(bus);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleModifier.java").writeText(
            """
            package com.example.catapi;
            import java.util.List;
            import net.minecraft.entity.LivingEntity;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.util.text.StringTextComponent;
            import slimeknights.tconstruct.common.TinkerTags;
            import slimeknights.tconstruct.library.modifiers.Modifier;
            import slimeknights.tconstruct.library.tools.context.EquipmentContext;
            import slimeknights.tconstruct.library.tools.nbt.IModifierToolStack;
            import slimeknights.tconstruct.library.tools.stat.ToolStats;
            import slimeknights.tconstruct.library.utils.TooltipFlag;
            import slimeknights.tconstruct.library.utils.TooltipKey;
            public class SampleModifier extends Modifier {
                public SampleModifier() {
                    super(0x123456);
                }
                public void inspect(EquipmentContext ctx) {
                    IModifierToolStack stack = ctx.getToolInSlot(null);
                    float d = stack.getModifier(ToolStats.DURABILITY);
                    float base = stack.getStats().getFloat(ToolStats.DURABILITY);
                    boolean isArmor = TinkerTags.Items.ARMOR.contains(stack.getItem());
                    String key = this.getTranslationKey();
                    new StringTextComponent(key + d + base + isArmor).modifyStyle(s -> s.setColor(null));
                }
                @Override
                public void addInformation(IModifierToolStack tool, int level, PlayerEntity player, List<ITextComponent> tooltip, TooltipKey key, TooltipFlag flag) {}
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleArmorModel.java").writeText(
            """
            package com.example.catapi;
            import com.mojang.blaze3d.matrix.MatrixStack;
            import com.mojang.blaze3d.vertex.IVertexBuilder;
            import net.minecraft.client.renderer.entity.model.BipedModel;
            import net.minecraft.entity.LivingEntity;
            import net.minecraft.inventory.EquipmentSlotType;
            import net.minecraft.item.ItemStack;
            import slimeknights.tconstruct.library.data.ISafeManagerReloadListener;
            import slimeknights.tconstruct.library.materials.definition.MaterialId;
            import slimeknights.tconstruct.library.tools.nbt.MaterialIdNBT;
            import slimeknights.tconstruct.tools.client.ArmorModelWrapper;
            public class SampleArmorModel<T extends LivingEntity> extends ArmorModelWrapper<T> {
                public static final ISafeManagerReloadListener RELOAD = mgr -> {};
                public static final SampleArmorModel<LivingEntity> INSTANCE = new SampleArmorModel<>();
                @Override
                public void render(MatrixStack ms, IVertexBuilder vb, int light, int overlay, float r, float g, float b, float a) {
                    if (base != null) {
                        copyToBase();
                        base.render(ms, vb, light, overlay, r, g, b, a);
                    }
                    if (buffer != null) {}
                }
                public void scan(ItemStack stack, EquipmentSlotType slot, BipedModel<?> m) {
                    this.base = m;
                    for (MaterialId mat : MaterialIdNBT.from(stack).getMaterials()) {
                        mat.toString();
                    }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleStatHelper.java").writeText(
            """
            package com.example.catapi;
            import java.util.List;
            import java.util.function.Consumer;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.IFinishedRecipe;
            import net.minecraft.network.PacketBuffer;
            import slimeknights.tconstruct.common.data.BaseRecipeProvider;
            import slimeknights.tconstruct.library.materials.MaterialRegistry;
            import slimeknights.tconstruct.library.materials.definition.IMaterial;
            import slimeknights.tconstruct.library.materials.definition.MaterialId;
            import slimeknights.tconstruct.library.materials.stats.BaseMaterialStats;
            import slimeknights.tconstruct.library.materials.stats.MaterialStatsId;
            import slimeknights.tconstruct.library.tools.definition.PartRequirement;
            import slimeknights.tconstruct.library.tools.definition.ToolDefinition;
            import slimeknights.tconstruct.library.tools.definition.ToolDefinitionData;
            import slimeknights.tconstruct.library.tools.stat.ToolStats;
            import slimeknights.tconstruct.library.tools.stat.ToolStatsBuilder;
            import slimeknights.tconstruct.tools.data.material.MaterialIds;
            public class SampleStatHelper {
                public static abstract class CustomStatsBuilder extends ToolStatsBuilder {
                    protected CustomStatsBuilder(ToolDefinitionData data) { super(data); }
                    public float readDurability() {
                        return this.toolData.getBonus(ToolStats.DURABILITY);
                    }
                }
                public static class DummyStat extends BaseMaterialStats {
                    public void decode(PacketBuffer buf) {}
                    @Override public MaterialStatsId getIdentifier() { return null; }
                    @Override public List<net.minecraft.util.text.ITextComponent> getLocalizedInfo() { return List.of(); }
                    @Override public List<net.minecraft.util.text.ITextComponent> getLocalizedDescriptions() { return List.of(); }
                    @Override public void encode(PacketBuffer buf) {}
                }
                public static List<?> compat(ToolDefinition def, List<IMaterial> mats, List<PartRequirement> reqs) {
                    mats.size();
                    return ToolStatsBuilder.listOfCompatibleWith(null, mats, reqs);
                }
                public static float bonus(ToolDefinition def) {
                    return def.getData().getBonus(ToolStats.ARMOR);
                }
                public static MaterialId missingMat() {
                    MaterialId a = MaterialIds.stone;
                    return MaterialIds.tinkersBronze;
                }
                public static void registerStats() {
                    MaterialRegistry.getInstance().registerStatType(new DummyStat(), DummyStat.class);
                }
                public static class Recipes extends BaseRecipeProvider {
                    public Recipes(DataGenerator gen) { super(gen); }
                    @Override protected void registerRecipes(Consumer<IFinishedRecipe> c) {}
                    @Override public String getName() { return "r"; }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleTraitAndDefProviders.java").writeText(
            """
            package com.example.catapi;
            import net.minecraft.data.DataGenerator;
            import slimeknights.tconstruct.library.data.material.AbstractMaterialDataProvider;
            import slimeknights.tconstruct.library.data.material.AbstractMaterialTraitDataProvider;
            import slimeknights.tconstruct.library.data.tinkering.AbstractToolDefinitionDataProvider;
            import slimeknights.tconstruct.library.materials.definition.MaterialId;
            import slimeknights.tconstruct.library.modifiers.Modifier;
            import slimeknights.tconstruct.library.tools.definition.ModifiableArmorMaterial;
            import slimeknights.tconstruct.library.tools.stat.ToolStats;
            import slimeknights.tconstruct.tools.data.material.MaterialIds;
            public class SampleTraitAndDefProviders {
                public static class Traits extends AbstractMaterialTraitDataProvider {
                    public Traits(DataGenerator gen, AbstractMaterialDataProvider mats) { super(gen, mats); }
                    @Override protected void addMaterialTraits() {
                        addArmor(MaterialIds.stone, CustomMods.CULTIVATED.get());
                        addTraits(MaterialIds.vine, null, CustomMods.SOLAR.get());
                    }
                    protected void addArmor(MaterialId id, Modifier m) {
                        addTraits(id, null, m);
                    }
                    @Override public String getName() { return "t"; }
                }
                public static class Defs extends AbstractToolDefinitionDataProvider {
                    public Defs(DataGenerator gen) { super(gen, "catapi"); }
                    @Override protected void addToolDefinitions() {
                        defineArmor((ModifiableArmorMaterial) null).stat(ToolStats.ARMOR, 0).stat(ToolStats.ARMOR_TOUGHNESS, 0);
                    }
                    public void checkNums() {
                        addNums(MaterialIds.stone, 121, 3.0f);
                    }
                    protected void addNums(MaterialId id, int d, float a) {}
                    @Override public String getName() { return "d"; }
                }
            }
            """.trimIndent()
        )
        val recipesDir = modDir.resolve("src/main/resources/data/catapi/recipes").createDirectories()
        recipesDir.resolve("part.json").writeText(
            """{"type": "tconstruct:part_builder", "pattern": "catapi:plate", "cost": 3, "result": {"item": "catapi:plate"}}"""
        )
        recipesDir.resolve("tool.json").writeText(
            """{"type": "tconstruct:tool_building", "result": "catapi:armor"}"""
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val catalog = PortCandidateCatalog.load(catalogFile)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val modsAfter = pkgDir.resolve("CustomMods.java").readText()
        assertTrue("ModifierDeferredRegister" in modsAfter, modsAfter)
        assertTrue("StaticModifier<Modifier> CULTIVATED = MODS.register(\"cultivated\", Modifier::new)" in modsAfter, modsAfter)
        assertTrue("StaticModifier<SolarPoweredModifier>" in modsAfter, modsAfter)
        assertFalse("CultivatedModifier" in modsAfter, modsAfter)

        val modAfter = pkgDir.resolve("SampleModifier.java").readText()
        assertTrue("IToolStackView" in modAfter && "IModifierToolStack" !in modAfter, modAfter)
        assertTrue("net.minecraft.world.item.TooltipFlag" in modAfter, modAfter)
        assertTrue("super();" in modAfter, modAfter)
        assertTrue("getMultiplier(ToolStats.DURABILITY)" in modAfter, modAfter)
        assertTrue("getStats().get(ToolStats.DURABILITY)" in modAfter, modAfter)
        assertTrue("ForgeRegistries.ITEMS.tags().getTag(TinkerTags.Items.ARMOR).contains(" in modAfter, modAfter)
        assertTrue("this.getTranslationKey()" in modAfter, modAfter)
        assertTrue("s.withColor(" in modAfter, modAfter)

        val modelAfter = pkgDir.resolve("SampleArmorModel.java").readText()
        assertTrue("slimeknights.mantle.data.ISafeManagerReloadListener" in modelAfter, modelAfter)
        assertTrue("extends HumanoidModel<T>" in modelAfter, modelAfter)
        assertTrue("renderToBuffer(" in modelAfter && "base.renderToBuffer(" in modelAfter, modelAfter)
        assertTrue("RenderLivingEvent.Pre.class" in modelAfter && "EventPriority.LOWEST" in modelAfter, modelAfter)
        assertTrue("for (MaterialVariantId mat :" in modelAfter, modelAfter)

        val statAfter = pkgDir.resolve("SampleStatHelper.java").readText()
        assertTrue("MaterialNBT mats" in statAfter, statAfter)
        assertTrue("getBaseStat(ToolStats.ARMOR)" in statAfter, statAfter)
        assertTrue("this.toolData.getBaseStat(ToolStats.DURABILITY)" in statAfter, statAfter)
        assertTrue("new MaterialId(\"tconstruct\", \"tinkers_bronze\")" in statAfter, statAfter)
        assertTrue(".decode(_buf)" in statAfter, statAfter)
        assertTrue("buildCraftingRecipes(" in statAfter, statAfter)

        val provAfter = pkgDir.resolve("SampleTraitAndDefProviders.java").readText()
        assertTrue("addArmor(MaterialIds.stone.getId()" in provAfter, provAfter)
        assertTrue("CustomMods.SOLAR.get().getId()" in provAfter, provAfter)
        assertTrue("addTraits(id, null, m.getId())" in provAfter, provAfter)
        assertTrue(".statAll(ToolStats.ARMOR, 0).statAll(ToolStats.ARMOR_TOUGHNESS, 0)" in provAfter, provAfter)
        assertTrue("addNums(MaterialIds.stone.getId(), 121, 3.0f)" in provAfter, provAfter)

        val partRecipeAfter = recipesDir.resolve("part.json").readText()
        assertTrue("\"tconstruct:part_builder\"" in partRecipeAfter, partRecipeAfter)
        assertFalse("tinkerstationpartswappingserializer" in partRecipeAfter, partRecipeAfter)

        val toolRecipeAfter = recipesDir.resolve("tool.json").readText()
        assertTrue("\"tconstruct:tool_building\"" in toolRecipeAfter, toolRecipeAfter)
        assertFalse("toolbuildingrecipeserializer" in toolRecipeAfter, toolRecipeAfter)
    }

    @Test fun `gradle 8 shadow plugin upgrade, shade bundling, legacy maven removal, classifier, javadoc guard, unused test deps, and loader version migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        val catalogFile = Path.of(System.getenv("MODPORTER_FORGE1182_ROOT") ?: ".modporter").resolve("catalog/catalog-1182.json")
        if (!Files.isRegularFile(sdkBundle) || !Files.isRegularFile(catalogFile)) return

        val modDir = temp.resolve("shadowshademod").createDirectories()
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.1.16\nloader_version=36\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/shadowmod").createDirectories()
        pkgDir.resolve("ShadowMod.java").writeText(
            """
            package com.example.shadowmod;
            import com.tterrag.registrate.util.entry.RegistryEntry;
            public class ShadowMod {}
            """.trimIndent()
        )
        pkgDir.resolve("SampleOutputSlot.java").writeText(
            """
            package com.example.shadowmod;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.inventory.IInventory;
            import net.minecraft.inventory.container.Slot;
            import net.minecraft.item.ItemStack;
            import javax.annotation.Nonnull;
            public class SampleOutputSlot extends Slot {
                private final boolean ok = true;
                public SampleOutputSlot(IInventory inv, int i, int x, int y) { super(inv, i, x, y); }
                @Override
                @Nonnull
                public ItemStack onTake(PlayerEntity p, ItemStack s) {
                    if (ok) {
                        return super.onTake(p, s);
                    } else {
                        return ItemStack.EMPTY;
                    }
                }
            }
            """.trimIndent()
        )
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { mavenCentral() }
                dependencies {
                    classpath group: "net.minecraftforge.gradle", name: "ForgeGradle", version: "3.+", changing: true
                }
            }
            plugins {
                id 'com.github.johnrengelman.shadow' version '5.2.0'
            }
            apply plugin: "net.minecraftforge.gradle"
            apply plugin: "maven"
            apply plugin: "java"
            minecraft {
                mappings channel: "snapshot", version: "20201028-1.16.3"
            }
            configurations { shade }
            shadowJar {
                configurations = [project.configurations.shade]
                classifier ''
            }
            repositories {
                mavenCentral()
                maven {
                    name = "Quark"
                    url = "https://maven.blamejared.com"
                }
            }
            dependencies {
                minecraft "net.minecraftforge:forge:1.16.5-36.1.16"
                def registrate = "com.tterrag.registrate:Registrate:MC1.16.5-1.0.0"
                implementation fg.deobf(registrate)
                shade registrate
                compileOnly fg.deobf("vazkii.patchouli:Patchouli:1.16.4-50:api")
                runtimeOnly fg.deobf("vazkii.patchouli:Patchouli:1.16.4-50")
                compile fg.deobf("vazkii.autoreglib:AutoRegLib:1.6-49")
                // compile fg.deobf("vazkii.quark:Quark:r2.4-309")
                testImplementation('org.junit.jupiter:junit-jupiter:5.6.1')
            }
            task javadocJar(type: Jar, dependsOn: javadoc) {
                classifier = "javadoc"
            }
            jar {
                classifier = "nodep"
            }
            uploadArchives {
                repositories {
                    mavenDeployer {
                        repository(url: "file://invalid")
                    }
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val catalog = PortCandidateCatalog.load(catalogFile)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val gradleAfter = modDir.resolve("build.gradle").readText()
        assertTrue("gradle.plugin.com.github.johnrengelman:shadow:7.1.2" in gradleAfter, gradleAfter)
        assertTrue("gradlePluginPortal()" in gradleAfter, gradleAfter)
        assertTrue("apply plugin: 'com.github.johnrengelman.shadow'" in gradleAfter, gradleAfter)
        assertFalse("version '5.2.0'" in gradleAfter, gradleAfter)
        assertFalse(Regex("""(?m)^[ \t]*plugins\s*\{""").containsMatchIn(gradleAfter), gradleAfter)
        assertFalse("apply plugin: \"maven\"" in gradleAfter, gradleAfter)
        assertFalse("uploadArchives" in gradleAfter, gradleAfter)
        assertTrue("archiveClassifier.set('')" in gradleAfter, gradleAfter)
        assertTrue("archiveClassifier.set(\"javadoc\")" in gradleAfter, gradleAfter)
        assertTrue("archiveClassifier.set(\"nodep\")" in gradleAfter, gradleAfter)
        assertTrue("implementation fg.deobf('blank:Registrate-MC1.18.2:1.1.3')" in gradleAfter, gradleAfter)
        assertTrue("shade 'blank:Registrate-MC1.18.2:1.1.3'" in gradleAfter, gradleAfter)
        assertTrue("implementation fg.deobf('blank:Patchouli-1.18.2:71.1')" in gradleAfter, gradleAfter)
        assertTrue("implementation fg.deobf('blank:AutoRegLib-1.7:54.112')" in gradleAfter, gradleAfter)
        assertFalse("blank:Quark" in gradleAfter, gradleAfter)
        assertTrue("// unused test dependency omitted (no src/test): testImplementation('org.junit.jupiter:junit-jupiter:5.6.1')" in gradleAfter, gradleAfter)
        assertTrue("tasks.withType(Javadoc).configureEach { options.addStringOption('Xdoclint:none', '-quiet'); failOnError = false }" in gradleAfter, gradleAfter)

        val propsAfter = modDir.resolve("gradle.properties").readText()
        assertTrue("loader_version=40" in propsAfter, propsAfter)

        val slotAfter = pkgDir.resolve("SampleOutputSlot.java").readText()
        assertTrue("public void onTake(" in slotAfter, slotAfter)
        assertTrue("super.onTake(p, s);" in slotAfter, slotAfter)
        assertTrue("return;" in slotAfter, slotAfter)
        assertFalse("ItemStack.EMPTY;" in slotAfter, slotAfter)
        assertFalse("@Nonnull" in slotAfter, slotAfter)
    }

    @Test fun `registrate, block entity helpers, energy, spawner, world chunk, ui narration, and removed catalog calls migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        val catalogFile = Path.of(System.getenv("MODPORTER_FORGE1182_ROOT") ?: ".modporter").resolve("catalog/catalog-1182.json")
        if (!Files.isRegularFile(sdkBundle) || !Files.isRegularFile(catalogFile)) return

        val modDir = temp.resolve("batch3mod").createDirectories()
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.34\n")
        modDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.34'
                implementation fg.deobf('com.tterrag.registrate:Registrate:MC1.16.5-1.0.0')
                implementation fg.deobf('vazkii.quark:Quark:r2.4-309.1763')
            }
            """.trimIndent()
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/b3").createDirectories()
        pkgDir.resolve("SampleReg.java").writeText(
            """
            package com.example.b3;
            import com.tterrag.registrate.Registrate;
            import com.tterrag.registrate.builders.ContainerBuilder;
            import com.tterrag.registrate.providers.RegistrateItemTagsProvider;
            import com.tterrag.registrate.providers.loot.RegistrateBlockLootTables;
            import com.tterrag.registrate.util.entry.ContainerEntry;
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            import net.minecraft.client.gui.screen.inventory.ContainerScreen;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.entity.player.PlayerInventory;
            import net.minecraft.inventory.IInventory;
            import net.minecraft.inventory.container.Container;
            import net.minecraft.inventory.container.Slot;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemGroup;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.Items;
            import net.minecraft.loot.ConstantRange;
            import net.minecraft.loot.functions.CopyBlockState;
            import net.minecraft.loot.functions.CopyNbt;
            import net.minecraft.loot.LootPool;
            import net.minecraft.loot.LootTable;
            import net.minecraft.loot.RandomValueRange;
            import net.minecraft.state.Property;
            import net.minecraft.tags.ITag;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.world.IBlockReader;
            import net.minecraft.world.World;
            public class SampleReg {
                public static final Registrate REG = Registrate.create("b3");
                public static final ContainerEntry<SampleMenu> MENU = REG.object("m")
                    .container(SampleMenu::new, () -> SampleScreen::new).register();
                public static class SampleBlock extends Block {
                    public SampleBlock(Properties p) { super(p); }
                    @Override public boolean hasTileEntity(net.minecraft.block.BlockState s) { return true; }
                    @Override public TileEntity createTileEntity(net.minecraft.block.BlockState s, IBlockReader w) { return makeTe(); }
                    public TileEntity makeTe() { return new SampleTe(null); }
                }
                public static class SampleTe extends TileEntity {
                    public SampleTe(TileEntityType<?> t) { super(t); }
                    @Override public net.minecraft.nbt.CompoundNBT write(net.minecraft.nbt.CompoundNBT nbt) {
                        net.minecraft.nbt.CompoundNBT superNBT = super.write(nbt);
                        superNBT.putBoolean("k", true);
                        return superNBT;
                    }
                }
                public static class SampleMenu extends Container {
                    public SampleMenu(net.minecraft.inventory.container.ContainerType<SampleMenu> t, int id, PlayerInventory inv) {
                        super(t, id);
                        new ModularInv(inv.player::getEntityWorld);
                    }
                    @Override public boolean canInteractWith(PlayerEntity p) { return true; }
                    public void clean(PlayerEntity p, IInventory i) { clearContainer(p, p.world, i); }
                }
                public static class ModularInv {
                    public ModularInv(java.util.function.Supplier<World> w) {}
                }
                public static class SampleScreen extends ContainerScreen<SampleMenu> {
                    public SampleScreen(SampleMenu m, PlayerInventory inv, ITextComponent t) { super(m, inv, t); }
                    @Override protected void drawGuiContainerBackgroundLayer(com.mojang.blaze3d.matrix.MatrixStack ms, float p, int x, int y) {}
                }
                public void builderSample(ITag.INamedTag<Item> tag, RegistrateItemTagsProvider p, RegistrateBlockLootTables lt, Property<?> prop) {
                    REG.itemGroup(() -> ItemGroup.TAB_MISC);
                    REG.object("b").block(Material.ROCK, SampleBlock::new)
                        .properties(props -> props.hardnessAndResistance(1F).notSolid().doesNotBlockMovement().setLightLevel(s -> 5).setRequiresTool())
                        .loot((tbl, blk) -> tbl.registerLootTable(blk, LootTable.builder().addLootPool(
                            LootPool.builder().rolls(ConstantRange.of(1))
                                .addFunction(CopyNbt.builder(CopyNbt.Source.BLOCK_ENTITY).copy("a", "b"))
                                .acceptFunction(CopyBlockState.func_227545_a_(blk).func_227552_a_(prop))
                        )))
                        .tileEntity(SampleTe::new).build()
                        .register();
                    tag.getName();
                    p.getOrCreateBuilder(tag);
                    CopyBlockState.Builder cb = CopyBlockState.func_227545_a_(null);
                    java.util.stream.Stream.of(prop).forEach(cb::func_227552_a_);
                    RandomValueRange.of(1, 1);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleRuntimeApis.java").writeText(
            """
            package com.example.b3;
            import com.mojang.blaze3d.matrix.MatrixStack;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.block.BlockState;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.screen.Screen;
            import net.minecraft.client.gui.widget.Widget;
            import net.minecraft.client.renderer.entity.EntityRendererManager;
            import net.minecraft.client.renderer.entity.MinecartRenderer;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.item.minecart.AbstractMinecartEntity;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.util.math.AxisAlignedBB;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.ChunkPos;
            import net.minecraft.util.math.shapes.ISelectionContext;
            import net.minecraft.util.text.StringTextComponent;
            import net.minecraft.world.IWorld;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.AbstractChunkProvider;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraft.world.spawner.AbstractSpawner;
            import net.minecraftforge.common.util.Constants.BlockFlags;
            import net.minecraftforge.common.util.INBTSerializable;
            import net.minecraftforge.energy.EnergyStorage;
            import net.minecraftforge.fml.client.gui.GuiUtils;
            import vazkii.quark.content.automation.base.ChainHandler;
            import java.util.Collections;
            import java.util.List;
            public class SampleRuntimeApis {
                public static class CustomEnergy extends EnergyStorage implements INBTSerializable<CompoundNBT> {
                    public CustomEnergy(int cap) { super(cap); }
                    @Override public CompoundNBT serializeNBT() { return new CompoundNBT(); }
                    @Override public void deserializeNBT(CompoundNBT nbt) { this.energy = nbt.getInt("e"); }
                }
                public static class MyCart extends AbstractMinecartEntity {
                    public MyCart(net.minecraft.entity.EntityType<?> t, World w) { super(t, w); }
                    @Override public Type getMinecartType() { return Type.RIDEABLE; }
                    public AbstractMinecartEntity checkSelf() { return getMinecart(); }
                    @Override public void remove(boolean keepData) {
                        super.remove(keepData);
                        boolean drop = !keepData;
                    }
                    public boolean glowingCheck() { return this.isGlowing(); }
                }
                public static class MyCartRenderer extends MinecartRenderer<MyCart> {
                    public MyCartRenderer(EntityRendererManager mgr) { super(mgr); }
                }
                public static class MyWidget extends Widget {
                    public MyWidget(int x, int y, int w, int h) { super(x, y, w, h, new StringTextComponent("")); }
                }
                public static class MyModText {
                    public String getTranslationKey() { return "k"; }
                    public String label() { return this.getTranslationKey(); }
                }
                public void useAll(World w, BlockPos p, BlockState s, ISelectionContext ctx, AbstractSpawner sp, EnergyStorage extEnergy, AbstractChunkProvider cp, Chunk chunk, AxisAlignedBB box, MatrixStack ms, Screen scr) {
                    w.setBlockState(p, s, BlockFlags.DEFAULT_AND_RERENDER);
                    Entity ent = ctx.getEntity();
                    Entity linked = ChainHandler.getLinked(ent);
                    Entity disp = sp.getCachedEntity();
                    sp.tick();
                    cp.isChunkLoaded(new ChunkPos(0, 0));
                    for (Entity e : chunk.getEntityLists()[0].getByClass(Entity.class)) {}
                    EntityRendererManager rm = Minecraft.getInstance().getRenderManager();
                    rm.register(null, new MyCartRenderer(rm));
                    RenderSystem.enableRescaleNormal();
                    GuiUtils.drawHoveringText(ms, Collections.emptyList(), 0, 0, scr.width, scr.height, -1, Minecraft.getInstance().fontRenderer);
                    extEnergy.deserializeNBT(new CompoundNBT());
                }
                public CompoundNBT writeExternalEnergy(EnergyStorage ext) {
                    return (CompoundNBT) ext.serializeNBT();
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val catalog = PortCandidateCatalog.load(catalogFile)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val regAfter = pkgDir.resolve("SampleReg.java").readText()
        assertTrue("MenuEntry<SampleMenu>" in regAfter, regAfter)
        assertTrue(".menu(SampleMenu::new" in regAfter, regAfter)
        assertTrue(".creativeModeTab(" in regAfter, regAfter)
        assertTrue(".blockEntity(SampleTe::new)" in regAfter, regAfter)
        assertTrue(".strength(1F).noOcclusion().noCollission().lightLevel(s -> 5).requiresCorrectToolForDrops()" in regAfter, regAfter)
        assertTrue("ConstantValue.exactly(1)" in regAfter, regAfter)
        assertTrue("UniformGenerator.between(1, 1)" in regAfter, regAfter)
        assertTrue("CopyNbtFunction.copyData(ContextNbtProvider.BLOCK_ENTITY)" in regAfter, regAfter)
        assertTrue("CopyBlockState.copyState(blk).copy(prop)" in regAfter, regAfter)
        assertTrue("ContextNbtProvider.BLOCK_ENTITY" in regAfter, regAfter)
        assertTrue("cb::copy" in regAfter, regAfter)
        assertTrue("tbl.add(" in regAfter, regAfter)
        assertTrue("p.tag(tag)" in regAfter, regAfter)
        assertTrue("tag.location()" in regAfter, regAfter)
        assertTrue("new SampleTe(null, pos, state)" in regAfter, regAfter)
        assertTrue("makeTe(pos, state)" in regAfter, regAfter)
        assertTrue("super.saveAdditional(nbt);" in regAfter && "nbt.putBoolean(\"k\", true);" in regAfter, regAfter)
        assertTrue("player::getLevel" in regAfter, regAfter)
        assertTrue("clearContainer(p, i)" in regAfter, regAfter)

        val apiAfter = pkgDir.resolve("SampleRuntimeApis.java").readText()
        assertTrue("Block.UPDATE_ALL_IMMEDIATE" in apiAfter, apiAfter)
        assertTrue("instanceof EntityCollisionContext" in apiAfter, apiAfter)
        assertFalse("ChainHandler" in apiAfter, apiAfter)
        assertTrue("getOrCreateDisplayEntity(Minecraft.getInstance().level)" in apiAfter, apiAfter)
        assertTrue("hasChunk(" in apiAfter, apiAfter)
        assertTrue("w.getEntitiesOfClass(Entity.class, new AABB(" in apiAfter, apiAfter)
        assertTrue("EntityRenderers.register(null, _ctx -> new MyCartRenderer(_ctx))" in apiAfter, apiAfter)
        assertTrue("super(mgr, ModelLayers.MINECART)" in apiAfter, apiAfter)
        assertTrue("updateNarration(NarrationElementOutput" in apiAfter, apiAfter)
        assertTrue("this.getTranslationKey()" in apiAfter, apiAfter)
        assertTrue("Entity.RemovalReason _removalReason" in apiAfter && "_removalReason.shouldDestroy()" in apiAfter, apiAfter)
        assertTrue("this.isCurrentlyGlowing()" in apiAfter, apiAfter)
        assertFalse("enableRescaleNormal" in apiAfter, apiAfter)
        assertTrue("renderComponentTooltip(" in apiAfter, apiAfter)
        assertTrue("deserializeNBT(Tag rawNbt)" in apiAfter, apiAfter)
        assertTrue("Tag _nbtTag = ext.serializeNBT();" in apiAfter, apiAfter)
        assertTrue("return this;" in apiAfter, apiAfter)
        assertTrue("this.deserializeNBT((CompoundTag) rawNbt);" in apiAfter, apiAfter)
        assertFalse("implements INBTSerializable" in apiAfter, apiAfter)
    }

    @Test fun `registrate sub-builder chains, screen narration exclusion, fluid tank lambdas, and handleUpdateTag migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        val catalogFile = Path.of(System.getenv("MODPORTER_FORGE1182_ROOT") ?: ".modporter").resolve("catalog/catalog-1182.json")
        if (!Files.isRegularFile(sdkBundle) || !Files.isRegularFile(catalogFile)) return

        val modDir = temp.resolve("batch4mod").createDirectories()
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.34\n")
        modDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.34'
                implementation fg.deobf('com.tterrag.registrate:Registrate:MC1.16.5-1.0.0')
            }
            """.trimIndent()
        )
        val pkgDir = modDir.resolve("src/main/java/com/example/b4").createDirectories()
        pkgDir.resolve("SampleB4.java").writeText(
            """
            package com.example.b4;
            import com.mojang.blaze3d.matrix.MatrixStack;
            import com.tterrag.registrate.AbstractRegistrate;
            import com.tterrag.registrate.builders.BlockBuilder;
            import com.tterrag.registrate.builders.ItemBuilder;
            import com.tterrag.registrate.providers.ProviderType;
            import com.tterrag.registrate.util.entry.BlockEntry;
            import com.tterrag.registrate.util.entry.RegistryEntry;
            import net.minecraft.block.AbstractRailBlock;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockState;
            import net.minecraft.block.material.Material;
            import net.minecraft.client.gui.screen.inventory.ContainerScreen;
            import net.minecraft.client.gui.widget.Widget;
            import net.minecraft.entity.player.PlayerEntity;
            import net.minecraft.entity.player.PlayerInventory;
            import net.minecraft.inventory.container.Container;
            import net.minecraft.inventory.container.ContainerType;
            import net.minecraft.item.BlockItem;
            import net.minecraft.item.Item;
            import net.minecraft.loot.LootTable;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.state.EnumProperty;
            import net.minecraft.state.Property;
            import net.minecraft.state.StateContainer;
            import net.minecraft.state.properties.BlockStateProperties;
            import net.minecraft.state.properties.RailShape;
            import net.minecraft.tags.FluidTags;
            import net.minecraft.tags.ITag;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.util.text.StringTextComponent;
            import net.minecraftforge.fluids.ForgeFlowingFluid;
            import net.minecraftforge.fluids.capability.templates.FluidTank;
            public class SampleB4 {
                public static class SubReg extends AbstractRegistrate<SubReg> {
                    public SubReg(String modid) { super(modid); }
                }
                public static final SubReg SUB = new SubReg("b4");
                public static class MyBlock extends Block {
                    public MyBlock(Properties p) { super(p); }
                }
                public static class MyTe extends TileEntity {
                    public MyTe(TileEntityType<?> t) { super(t); }
                    @Override public void handleUpdateTag(BlockState state, CompoundNBT tag) {
                        CompoundNBT tag2 = tag;
                    }
                    public void syncTag(CompoundNBT tag) {
                        this.handleUpdateTag(this.getBlockState(), tag);
                    }
                }
                public static class MyMenu extends Container {
                    public MyMenu(ContainerType<?> t, int id) { super(t, id); }
                    @Override public boolean canInteractWith(PlayerEntity p) { return true; }
                }
                public static class MyScreen extends ContainerScreen<MyMenu> {
                    public MyScreen(MyMenu m, PlayerInventory inv, ITextComponent t) { super(m, inv, t); }
                    @Override protected void drawGuiContainerBackgroundLayer(MatrixStack ms, float p, int x, int y) {}
                }
                public static class MyWidget extends Widget {
                    public MyWidget(int x, int y, int w, int h) { super(x, y, w, h, new StringTextComponent("")); }
                }
                private static ItemBuilder<BlockItem, BlockBuilder<MyBlock, SubReg>> helperBlock(String name) {
                    return SUB.object(name).block(Material.ROCK, MyBlock::new).item();
                }
                public static final BlockEntry<MyBlock> CH_BLK = SUB.object("ch")
                    .block(Material.ROCK, MyBlock::new)
                    .lang("Ch")
                    .properties(p -> p.variableOpacity().tickRandomly())
                    .loot(((tbl, blk) -> tbl.registerLootTable(blk, LootTable.builder())))
                    .item().recipe((ctx, prov) -> {}).build()
                    .tileEntity(MyTe::new).build()
                    .register();
                public static final BlockEntry<MyBlock> HELPER_BLK = helperBlock("hb")
                    .model((ctx, prov) -> {}).build()
                    .blockstate((ctx, prov) -> {})
                    .tileEntity(MyTe::new).build()
                    .register();
                public static final RegistryEntry<ForgeFlowingFluid.Flowing> FLUID_A = SUB.object("fa")
                    .fluid()
                    .lang(f -> f.getAttributes().getTranslationKey(), "Fa")
                    .bucket().build().register();
                public static final RegistryEntry<ForgeFlowingFluid.Flowing> FLUID_B = SUB.object("fb")
                    .fluid()
                    .source(ForgeFlowingFluid.Source::new)
                    .bucket().build().register();
                public void useApis(ITag.INamedTag<Item> tag) {
                    FluidTank tank = new FluidTank(1000, fs -> fs.getFluid().isIn(FluidTags.WATER));
                    CH_BLK.get().equals(HELPER_BLK.get());
                }
                public static class CustomBuilder extends BlockBuilder<MyBlock, SubReg> {
                    public CustomBuilder(AbstractRegistrate<?> owner, SubReg parent, String name, com.tterrag.registrate.builders.BuilderCallback cb) {
                        super(owner, parent, name, cb, MyBlock::new);
                    }
                    public CustomBuilder withTags(ITag.INamedTag<Item> tag) {
                        return (CustomBuilder) this.setData(ProviderType.ITEM_TAGS, (ctx, prov) -> prov.getOrCreateBuilder(tag));
                    }
                }
                public static class RailWithDefault extends AbstractRailBlock {
                    public static final EnumProperty<RailShape> SHAPE = BlockStateProperties.RAIL_SHAPE;
                    public RailWithDefault(Properties p) {
                        super(false, p);
                        this.registerDefaultState(this.defaultBlockState().setValue(SHAPE, RailShape.NORTH_SOUTH));
                    }
                    @Override protected void createBlockStateDefinition(StateContainer.Builder<Block, BlockState> builder) {
                        builder.add(SHAPE);
                    }
                    @Override public Property<RailShape> getShapeProperty() { return SHAPE; }
                }
                public static class RailNoDefault extends AbstractRailBlock {
                    public static final EnumProperty<RailShape> SHAPE = BlockStateProperties.RAIL_SHAPE;
                    public RailNoDefault(Properties p) { super(true, p); }
                    @Override protected void createBlockStateDefinition(StateContainer.Builder<Block, BlockState> builder) {
                        builder.add(SHAPE);
                    }
                    @Override public Property<RailShape> getShapeProperty() { return SHAPE; }
                }
                public static class SubRail extends RailWithDefault {
                    public static final net.minecraft.state.BooleanProperty POWERED = BlockStateProperties.POWERED;
                    public SubRail(Properties p) { super(p); }
                    @Override protected void createBlockStateDefinition(StateContainer.Builder<Block, BlockState> builder) {
                        super.createBlockStateDefinition(builder);
                        builder.add(POWERED);
                    }
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val catalog = PortCandidateCatalog.load(catalogFile)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val after = pkgDir.resolve("SampleB4.java").readText()
        assertFalse("updateNarration" in after.substringAfter("class MyScreen").substringBefore("class MyWidget"), after)
        assertTrue("updateNarration" in after.substringAfter("class MyWidget"), after)
        assertTrue("p.dynamicShape().randomTicks()" in after, after)
        assertTrue("tbl.add(blk" in after, after)
        assertFalse("registerLootTable" in after, after)
        assertFalse(".tileEntity(" in after, after)
        assertTrue(".blockEntity(MyTe::new)" in after, after)
        assertTrue("fs.getFluid().is(FluidTags.WATER)" in after, after)
        assertTrue("public void handleUpdateTag(CompoundTag tag)" in after, after)
        assertTrue("this.handleUpdateTag(tag);" in after, after)
        assertTrue("prov.tag(tag)" in after, after)
        assertTrue(".source(ForgeFlowingFluid.Source::new).bucket()" in after, after)
        assertFalse(".source(ForgeFlowingFluid.Source::new).source(" in after, after)
        val railWithDefSection = after.substringAfter("class RailWithDefault").substringBefore("class RailNoDefault")
        val railNoDefSection = after.substringAfter("class RailNoDefault").substringBefore("class SubRail")
        val subRailSection = after.substringAfter("class SubRail")
        assertTrue("builder.add(BaseRailBlock.WATERLOGGED);" in railWithDefSection, railWithDefSection)
        assertTrue(".setValue(BaseRailBlock.WATERLOGGED, false)" in railWithDefSection, railWithDefSection)
        assertTrue("builder.add(BaseRailBlock.WATERLOGGED);" in railNoDefSection, railNoDefSection)
        assertTrue("this.registerDefaultState(this.defaultBlockState().setValue(BaseRailBlock.WATERLOGGED, false));" in railNoDefSection, railNoDefSection)
        assertFalse("WATERLOGGED" in subRailSection, subRailSection)

        val entryQualified = Forge1165To1182ResourcePass.migratePatchouliBookJson(
            """{"name":"Intro","category":"routing"}""",
            "demo/patchouli_books/guide/en_us/entries/a.json",
        )
        assertTrue(""""category": "demo:routing"""" in entryQualified, entryQualified)
        val catQualified = Forge1165To1182ResourcePass.migratePatchouliBookJson(
            """{"name":"Sub","parent":"basics"}""",
            "demo/patchouli_books/guide/en_us/categories/sub.json",
        )
        assertTrue(""""parent": "demo:basics"""" in catQualified, catQualified)
        val alreadyQualified = """{"name":"Keep","category":"other:already"}"""
        assertEquals(
            alreadyQualified,
            Forge1165To1182ResourcePass.migratePatchouliBookJson(
                alreadyQualified,
                "demo/patchouli_books/guide/en_us/entries/b.json",
            ),
        )
    }

    @Test fun `nested catalog annotation imports using dot separators are preserved while removed static call imports are pruned`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val cp = javassist.ClassPool.getDefault()
        val extModule = cp.makeClass("com.example.nestedcat.ExtModule")
        val renderLayer = cp.makeAnnotation("com.example.nestedcat.ExtModule\$RenderLayer")
        val layerEnum = cp.makeClass("com.example.nestedcat.ExtModule\$RenderLayer\$Layer")
        val noCat = cp.makeAnnotation("com.example.nestedcat.ExtModule\$NoCategory")
        val extConfig = cp.makeClass("com.example.nestedcat.ExtConfig")
        val cfgPath = cp.makeAnnotation("com.example.nestedcat.ExtConfig\$Path")

        val catDir = Files.createTempDirectory("modporter-nestedcat").also { it.toFile().deleteOnExit() }
        val extJar = catDir.resolve("maven/com/example/nestedcat/1.0/nestedcat-1.0.jar").also { it.parent.createDirectories(); it.toFile().deleteOnExit() }
        ZipOutputStream(extJar.outputStream()).use { zip ->
            for ((path, bytes) in listOf(
                "com/example/nestedcat/ExtModule.class" to extModule.toBytecode(),
                "com/example/nestedcat/ExtModule\$RenderLayer.class" to renderLayer.toBytecode(),
                "com/example/nestedcat/ExtModule\$RenderLayer\$Layer.class" to layerEnum.toBytecode(),
                "com/example/nestedcat/ExtModule\$NoCategory.class" to noCat.toBytecode(),
                "com/example/nestedcat/ExtConfig.class" to extConfig.toBytecode(),
                "com/example/nestedcat/ExtConfig\$Path.class" to cfgPath.toBytecode(),
            )) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        val receipt = catDir.resolve("receipt.json").also { it.writeText("{}") }
        fun sha(f: Path) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        val manifest = catDir.resolve("ports.json").also {
            it.writeText(
                """
                {"schemaVersion":1,"candidates":[{"sourceModule":"example:nestedcat","targetPlatform":"forge@1.18.2","coordinate":"com.example:nestedcat:1.0",
                 "repository":"maven","sha256":"${sha(extJar)}","upstreamUrl":"https://example.invalid/nestedcat","sourceRevision":"${"b".repeat(40)}",
                 "license":"MIT","packagePrefixes":["com.example.nestedcat."],"validationReceipt":"receipt.json","validationReceiptSha256":"${sha(receipt)}"}]}
                """.trimIndent()
            )
        }

        val modDir = temp.resolve("nestedcat-mod").createDirectories()
        modDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        modDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
                implementation fg.deobf('example:nestedcat:1.0')
            }
            """.trimIndent()
        )
        val pkgDir = modDir.resolve("src/main/java/com/sample/nestedcat").createDirectories()
        pkgDir.resolve("SampleNestedUse.java").writeText(
            """
            package com.sample.nestedcat;
            import com.example.nestedcat.ExtConfig.Path;
            import com.example.nestedcat.ExtModule;
            import com.example.nestedcat.ExtModule.NoCategory;
            import com.example.nestedcat.ExtModule.RenderLayer;
            import com.example.nestedcat.ExtModule.RenderLayer.Layer;
            import com.example.nestedcat.RemovedHelper;
            import com.example.nestedcat.UnstrippedMissingAnn;
            @ExtModule
            @RenderLayer(Layer.CUTOUT)
            @UnstrippedMissingAnn
            public class SampleNestedUse {
                @NoCategory
                @Path("sample.key")
                public static final int VAL = 1;
                public void init() {
                    RemovedHelper.ping();
                }
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val catalog = PortCandidateCatalog.load(manifest)
        val result = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val after = pkgDir.resolve("SampleNestedUse.java").readText()
        assertTrue("import com.example.nestedcat.ExtConfig.Path;" in after, after)
        assertTrue("import com.example.nestedcat.ExtModule.NoCategory;" in after, after)
        assertTrue("import com.example.nestedcat.ExtModule.RenderLayer;" in after, after)
        assertTrue("import com.example.nestedcat.ExtModule.RenderLayer.Layer;" in after, after)
        assertTrue("import com.example.nestedcat.UnstrippedMissingAnn;" in after, after)
        assertFalse("RemovedHelper" in after, after)
    }

    @Test fun `vendored soft-compat stub package skips implicit catalog lib staging while explicit gradle dep still stages`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val cp = javassist.ClassPool.getDefault()
        val extMarker = cp.makeInterface("com.example.splitapi.api.ISoftMarker")

        val catDir = Files.createTempDirectory("modporter-splitapi").also { it.toFile().deleteOnExit() }
        val extJar = catDir.resolve("maven/com/example/splitapi/1.0/splitapi-1.0.jar").also {
            it.parent.createDirectories()
            it.toFile().deleteOnExit()
        }
        ZipOutputStream(extJar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("com/example/splitapi/api/ISoftMarker.class"))
            zip.write(extMarker.toBytecode())
            zip.closeEntry()
        }
        val receipt = catDir.resolve("receipt.json").also { it.writeText("{}") }
        fun sha(f: Path) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        val manifest = catDir.resolve("ports.json").also {
            it.writeText(
                """
                {"schemaVersion":1,"candidates":[{"sourceModule":"example:splitapi","targetPlatform":"forge@1.18.2","coordinate":"com.example:splitapi:1.0",
                 "repository":"maven","sha256":"${sha(extJar)}","upstreamUrl":"https://example.invalid/splitapi","sourceRevision":"${"c".repeat(40)}",
                 "license":"MIT","packagePrefixes":["com.example.splitapi."],"validationReceipt":"receipt.json","validationReceiptSha256":"${sha(receipt)}"}]}
                """.trimIndent()
            )
        }

        val stubModDir = temp.resolve("vendored-stub-mod").createDirectories()
        stubModDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        stubModDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
            }
            """.trimIndent()
        )
        val stubPkg = stubModDir.resolve("src/main/java/com/example/splitapi/api").createDirectories()
        stubPkg.resolve("ISoftMarker.java").writeText("package com.example.splitapi.api;\npublic interface ISoftMarker {}\n")
        val consumerPkg = stubModDir.resolve("src/main/java/com/sample/consumer").createDirectories()
        consumerPkg.resolve("SampleScreen.java").writeText(
            """
            package com.sample.consumer;
            import com.example.splitapi.api.ISoftMarker;
            public class SampleScreen implements ISoftMarker {}
            """.trimIndent()
        )

        val explicitModDir = temp.resolve("explicit-splitapi-mod").createDirectories()
        explicitModDir.resolve("gradle.properties").writeText("minecraft_version=1.16.5\nforge_version=36.2.42\n")
        explicitModDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
                implementation fg.deobf('com.example:splitapi:1.0')
            }
            """.trimIndent()
        )
        explicitModDir.resolve("src/main/java/com/sample/other").createDirectories()
            .resolve("OtherScreen.java")
            .writeText("package com.sample.other;\npublic class OtherScreen {}\n")

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val catalog = PortCandidateCatalog.load(manifest)

        val resStub = MigrationEngine.run(stubModDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, resStub.totalErrors, resStub.passResults.flatMap { it.errors }.joinToString())
        assertFalse(Files.exists(stubModDir.resolve("libs/splitapi-1.0.jar")), "Vendored stub package must not stage splitapi JAR")

        val resExplicit = MigrationEngine.run(explicitModDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair, portCandidates = catalog), dryRun = false)
        assertEquals(0, resExplicit.totalErrors, resExplicit.passResults.flatMap { it.errors }.joinToString())
        assertTrue(Files.exists(explicitModDir.resolve("libs/splitapi-1.0.jar")), "Explicit Gradle dep must still stage splitapi JAR")
    }

    @Test fun `multi-module forge project prunes non-forge platforms upgrades common shadow and wires official mappings`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val modDir = temp.resolve("multimod").createDirectories()
        modDir.resolve("gradle/wrapper").createDirectories()
            .resolve("gradle-wrapper.properties")
            .writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-6.9-bin.zip\n")
        modDir.resolve("settings.gradle").writeText(
            """
            include 'common:core', 'platforms:forge', 'platforms:fabric'
            include 'platforms:spigot'
            findProject(':platforms:spigot')?.name = 'spigot'
            """.trimIndent()
        )
        modDir.resolve("build.gradle").writeText(
            """
            defaultTasks 'clean', 'build', 'createReleaseJar', 'install'
            allprojects {
                version = "1.16.5-0.1.0"
                ext.shadowVersion = '1.2.4'
            }
            subprojects {
                apply plugin: 'maven'
            }
            task buildSubProjects {
                dependsOn ':common:core:build', ':platforms:fabric:build', ':platforms:forge:build', ':platforms:spigot:build'
            }
            """.trimIndent()
        )
        val commonCore = modDir.resolve("common/core").createDirectories()
        commonCore.resolve("build.gradle").writeText(
            """
            plugins {
              id 'java'
              id 'com.github.johnrengelman.shadow' version '5.2.0'
            }
            repositories { jcenter(); mavenCentral() }
            dependencies {
              compile 'org.yaml:snakeyaml:1.23'
            }
            shadowJar {
              archiveName = project.archivesBaseName + '.jar'
              destinationDir = project.distsDir
            }
            """.trimIndent()
        )
        commonCore.resolve("src/main/java/com/example/common").createDirectories()
            .resolve("CoreUtil.java")
            .writeText("package com.example.common;\npublic class CoreUtil {}\n")

        modDir.resolve("platforms/fabric/src/main/resources").createDirectories()
            .resolve("fabric.mod.json").writeText("{}\n")
        modDir.resolve("platforms/spigot").createDirectories()
            .resolve("build.gradle").writeText("dependencies { compileOnly 'org.spigotmc:spigot-api:1.16.5' }\n")

        val forgeDir = modDir.resolve("platforms/forge").createDirectories()
        forgeDir.resolve("build.gradle").writeText(
            """
            apply plugin: 'net.minecraftforge.gradle'
            minecraft {
                mappings channel: 'official', version: '1.16.5'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.16.5-36.2.20'
                compile project(':common:core')
                compile ('com.example:ext:1.0') {
                    exclude group: 'org.yaml'
                }
            }
            jar {
                destinationDir = new File(project.buildDir, "distributions")
                classifier = ''
                from { project(":common:core").sourceSets.main.output.files }
            }
            """.trimIndent()
        )
        forgeDir.resolve("src/main/java/com/example/forge").createDirectories()
            .resolve("ForgeMain.java")
            .writeText(
                """
                package com.example.forge;
                import net.minecraft.world.level.Level;
                public class ForgeMain {
                    public void check(Level lvl) {}
                }
                """.trimIndent()
            )
        val forgeRes = forgeDir.resolve("src/main/resources")
        forgeRes.resolve("META-INF").createDirectories()
            .resolve("mods.toml").writeText("loaderVersion=\"[33,)\"\n[[mods]]\nmodId=\"samplemulti\"\n")
        forgeRes.resolve("samplemulti.mixins.json").writeText(
            """
            {
              "package": "com.example.forge.mixin",
              "compatibilityLevel": "JAVA_8",
              "mixins": [
                "SampleMixin",
              ],
            }
            """.trimIndent()
        )

        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkBundle, ctx)
        val res = MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString())

        val settingsAfter = modDir.resolve("settings.gradle").readText()
        assertFalse("'platforms:fabric'" in settingsAfter, settingsAfter)
        assertFalse("include 'platforms:spigot'" in settingsAfter, settingsAfter)
        assertTrue("// findProject(':platforms:spigot')" in settingsAfter, settingsAfter)
        assertTrue("'platforms:forge'" in settingsAfter, settingsAfter)

        val rootAfter = modDir.resolve("build.gradle").readText()
        assertFalse("apply plugin: 'maven'" in rootAfter, rootAfter)
        assertTrue("defaultTasks 'clean', 'build'" in rootAfter, rootAfter)
        assertFalse("':platforms:fabric:build'" in rootAfter, rootAfter)
        assertTrue("':platforms:forge:build'" in rootAfter, rootAfter)

        val commonAfter = commonCore.resolve("build.gradle").readText()
        assertTrue("id 'java-library'" in commonAfter, commonAfter)
        assertTrue("gradle.plugin.com.github.johnrengelman:shadow:7.1.2" in commonAfter, commonAfter)
        assertTrue("apply plugin: 'com.github.johnrengelman.shadow'" in commonAfter, commonAfter)
        assertTrue("api 'org.yaml:snakeyaml:1.23'" in commonAfter, commonAfter)
        assertTrue("archiveFileName.set(" in commonAfter, commonAfter)
        assertTrue("destinationDirectory.set(layout.buildDirectory.dir(\"distributions\"))" in commonAfter, commonAfter)

        val forgeBuildAfter = forgeDir.resolve("build.gradle").readText()
        assertTrue("project(\":common:core\").sourceSets.main.output" in forgeBuildAfter, forgeBuildAfter)
        assertFalse(".output.files" in forgeBuildAfter, forgeBuildAfter)
        assertTrue("tasks.named('jar')" in forgeBuildAfter && "project(':common:core').tasks.named('shadowJar')" in forgeBuildAfter, forgeBuildAfter)
        assertTrue("mappings channel: 'official', version: '1.18.2'" in forgeBuildAfter, forgeBuildAfter)
        assertTrue("Level lvl" in forgeDir.resolve("src/main/java/com/example/forge/ForgeMain.java").readText())
        assertTrue("JAVA_17" in forgeRes.resolve("samplemulti.mixins.json").readText())
    }

    @Test fun `world preset, dimension type, handshake, mob spawn builder, and structure settings rules migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)
        val modDir = temp.resolve("worldgen-contracts-mod").createDirectories()
        modDir.resolve("gradle/wrapper").createDirectories()
        modDir.resolve("gradle/wrapper/gradle-wrapper.properties").writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-bin.zip\n")
        modDir.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '4.1.+' }
            minecraft { mappings channel: 'official', version: '1.16.5' }
            dependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.20' }
            """.trimIndent()
        )
        val resDir = modDir.resolve("src/main/resources/META-INF").createDirectories()
        resDir.resolve("mods.toml").writeText("loaderVersion=\"[36,)\"\n[[mods]]\nmodId=\"samplewg\"\n")

        val pkgDir = modDir.resolve("src/main/java/com/example/samplewg").createDirectories()
        pkgDir.resolve("SampleFactory.java").writeText(
            """
            package com.example.samplewg;
            import net.minecraft.core.Registry;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.chunk.ChunkGenerator;
            import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
            import net.minecraft.world.level.levelgen.WorldGenSettings;
            import net.minecraftforge.common.world.ForgeWorldType;
            import net.minecraftforge.common.world.ForgeWorldType.IChunkGeneratorFactory;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraft.resources.ResourceLocation;
            public class SampleFactory extends ForgeWorldType implements IChunkGeneratorFactory {
                public SampleFactory() { super(null); }
                @Override
                public ChunkGenerator createChunkGenerator(Registry<Biome> biomeRegistry, Registry<NoiseGeneratorSettings> settingsRegistry, long seed, String genSettings) {
                    ForgeWorldType def = ForgeRegistries.WORLD_TYPES.getValue(new ResourceLocation("samplewg:default"));
                    ForgeRegistries.WORLD_TYPES.register(this);
                    return settingsRegistry == null ? null : biomeRegistry == null ? null : null;
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleDimAndGui.java").writeText(
            """
            package com.example.samplewg;
            import java.util.Optional;
            import java.util.OptionalLong;
            import net.minecraft.client.gui.screens.worldselection.WorldGenSettingsComponent;
            import net.minecraft.client.gui.screens.worldselection.WorldPreset;
            import net.minecraft.core.Registry;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.biome.ColumnFuzzedBiomeMagnifier;
            import net.minecraft.world.biome.IBiomeMagnifier;
            import net.minecraft.world.biome.provider.OverworldBiomeProvider;
            import net.minecraft.world.level.chunk.ChunkGenerator;
            import net.minecraft.world.level.dimension.DimensionType;
            import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
            import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
            import net.minecraftforge.common.world.MobSpawnInfoBuilder;
            import net.minecraftforge.event.world.BiomeLoadingEvent;
            import net.minecraftforge.fml.network.FMLHandshakeHandler;
            import net.minecraftforge.fml.network.NetworkEvent;
            import java.util.function.Supplier;
            public class SampleDimAndGui extends DimensionType {
                public SampleDimAndGui(OptionalLong fixedTime, boolean skylight, boolean ceiling, boolean ultraWarm, boolean natural, double scale, boolean dragon, boolean piglin, boolean bed, boolean anchor, boolean raids, int logicalHeight, IBiomeMagnifier zoomer, ResourceLocation infiniburn, ResourceLocation effects, float ambient) {
                    super(fixedTime, skylight, ceiling, ultraWarm, natural, scale, dragon, piglin, bed, anchor, raids, logicalHeight, zoomer, infiniburn, effects, ambient);
                }
                public static final WorldPreset PRESET = new WorldPreset("sample") {
                    @Override
                    protected ChunkGenerator generator(Registry<Biome> biomes, Registry<NoiseGeneratorSettings> settings, long seed) {
                        return new NoiseBasedChunkGenerator(new OverworldBiomeProvider(seed, false, false, biomes), seed, () -> settings.getOrThrow(NoiseGeneratorSettings.OVERWORLD));
                    }
                };
                public static void check(RegistryAccess.Impl impl, WorldGenSettingsComponent comp, BiomeLoadingEvent evt, FMLHandshakeHandler hs, Supplier<NetworkEvent.Context> ctx) {
                    RegistryAccess.Impl frozen = RegistryAccess.builtin();
                    RegistryAccess.Impl fromComp = comp.registryHolder();
                    DimensionType direct = new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0D, false, false, true, false, true, 256, ColumnFuzzedBiomeMagnifier.INSTANCE, new ResourceLocation("infiniburn_overworld"), DimensionType.OVERWORLD_EFFECTS, 0.0F);
                    MobSpawnInfoBuilder spawns = new MobSpawnInfoBuilder(evt.getSpawns().build());
                    BiomeLoadingEvent copy = new BiomeLoadingEvent(evt.getName(), evt.getClimate(), evt.getCategory(), 0.1F, 0.2F, evt.getEffects(), evt.getGeneration(), spawns);
                    FMLHandshakeHandler.biConsumerFor((h, msg, c) -> {});
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleStructChunk.java").writeText(
            """
            package com.example.samplewg;
            import java.util.Collections;
            import java.util.Optional;
            import java.util.function.Supplier;
            import net.minecraft.world.gen.settings.DimensionStructuresSettings;
            import net.minecraft.world.gen.settings.StructureSeparationSettings;
            import net.minecraft.world.gen.settings.StructureSpreadSettings;
            import net.minecraft.world.level.ChunkPos;
            import net.minecraft.world.level.biome.BiomeSource;
            import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
            import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
            import net.minecraft.world.level.levelgen.WorldgenRandom;
            import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
            public abstract class SampleStructChunk extends NoiseBasedChunkGenerator {
                public SampleStructChunk(BiomeSource a, BiomeSource b, long seed, Supplier<NoiseGeneratorSettings> s) {
                    super(a, b, seed, s);
                }
                public void setup(NoiseGeneratorSettings ngs, ConfiguredStructureFeature<?, ?> feat, long seed, WorldgenRandom rnd) {
                    DimensionStructuresSettings dss = this.getSettings();
                    StructureSeparationSettings sep = new StructureSeparationSettings(16, 8, 12345);
                    StructureSpreadSettings spread = new StructureSpreadSettings(32, 3, 128);
                    DimensionStructuresSettings built = new DimensionStructuresSettings(Optional.of(spread), Collections.singletonMap(feat.feature, sep));
                    ngs.structureSettings = built;
                    ChunkPos cp = feat.feature.getPotentialFeatureChunk(dss.getConfig(feat.feature), seed, rnd, 0, 0);
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(modDir, routeCtx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val factoryAfter = pkgDir.resolve("SampleFactory.java").readText()
        assertTrue("extends ForgeWorldPreset" in factoryAfter, factoryAfter)
        assertTrue("ForgeWorldPreset.IChunkGeneratorFactory" in factoryAfter || "import net.minecraftforge.common.world.ForgeWorldPreset.IChunkGeneratorFactory;" in factoryAfter, factoryAfter)
        assertTrue("createChunkGenerator(RegistryAccess mpRegistryAccess, long seed, String genSettings)" in factoryAfter, factoryAfter)
        assertTrue("mpRegistryAccess.registryOrThrow(Registry.BIOME_REGISTRY)" in factoryAfter, factoryAfter)
        assertTrue("mpRegistryAccess.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)" in factoryAfter, factoryAfter)
        assertTrue("ForgeRegistries.WORLD_TYPES.get().getValue(" in factoryAfter, factoryAfter)
        assertTrue("ForgeRegistries.WORLD_TYPES.get().register(" in factoryAfter, factoryAfter)

        val dimAfter = pkgDir.resolve("SampleDimAndGui.java").readText()
        assertTrue("int logicalHeight, ResourceLocation infiniburn" in dimAfter, dimAfter)
        assertTrue("DimensionType.create(" in dimAfter, dimAfter)
        assertTrue("TagKey.create(Registry.BLOCK_REGISTRY," in dimAfter, dimAfter)
        assertTrue("MultiNoiseBiomeSource.Preset.OVERWORLD.biomeSource(biomes)" in dimAfter, dimAfter)
        assertTrue("protected ChunkGenerator generator(RegistryAccess mpRegistryAccess, long seed)" in dimAfter, dimAfter)
        assertTrue("RegistryAccess.Frozen impl" in dimAfter, dimAfter)
        assertTrue("RegistryAccess.BUILTIN.get()" in dimAfter, dimAfter)
        assertTrue("comp.registryHolder().freeze()" in dimAfter, dimAfter)
        assertTrue("MobSpawnSettingsBuilder" in dimAfter, dimAfter)
        assertTrue("HandshakeHandler" in dimAfter, dimAfter)
        assertFalse("IBiomeMagnifier" in dimAfter, dimAfter)
        assertFalse("ColumnFuzzedBiomeMagnifier" in dimAfter, dimAfter)
        assertFalse("OverworldBiomeProvider" in dimAfter, dimAfter)
        assertTrue(resDir.resolve("accesstransformer.cfg").toFile().readText().contains("net.minecraft.world.level.dimension.DimensionType <init>(Ljava/util/OptionalLong;ZZZZDZZZZZIIILnet/minecraft/tags/TagKey;Lnet/minecraft/resources/ResourceLocation;F)V"))

        val structAfter = pkgDir.resolve("SampleStructChunk.java").readText()
        assertTrue("StructureSettingsSupport" in structAfter, structAfter)
        assertTrue("StructureSettingsSupport.fromChunkGenerator(this)" in structAfter, structAfter)
        assertTrue("new RandomSpreadStructurePlacement(16, 8, RandomSpreadType.LINEAR, 12345)" in structAfter, structAfter)
        assertTrue("ConcentricRingsStructurePlacement spread = new ConcentricRingsStructurePlacement(32, 3, 128)" in structAfter, structAfter)
        assertTrue("getPotentialFeatureChunk(seed, 0, 0)" in structAfter, structAfter)
        assertFalse("ngs.structureSettings = built" in structAfter, structAfter)
        assertTrue(Files.isRegularFile(pkgDir.resolve("StructureSettingsSupport.java")))
    }

    @Test fun `batch 3 chunk generator, biome source, features, carvers, protochunk, and mob spawns migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)
        val modDir = temp.resolve("batch3-worldgen-mod").createDirectories()
        modDir.resolve("gradle/wrapper").createDirectories()
        modDir.resolve("gradle/wrapper/gradle-wrapper.properties").writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-bin.zip\n")
        modDir.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '4.1.+' }
            minecraft { mappings channel: 'official', version: '1.16.5' }
            dependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.20' }
            """.trimIndent()
        )
        val resDir = modDir.resolve("src/main/resources/META-INF").createDirectories()
        resDir.resolve("mods.toml").writeText("loaderVersion=\"[36,)\"\n[[mods]]\nmodId=\"sampleb3\"\n")

        val pkgDir = modDir.resolve("src/main/java/com/example/sampleb3").createDirectories()
        pkgDir.resolve("SampleBiomeSource.java").writeText(
            """
            package com.example.sampleb3;
            import java.util.List;
            import java.util.Set;
            import java.util.function.Supplier;
            import java.util.stream.Stream;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Registry;
            import net.minecraft.data.worldgen.BastionPieces;
            import net.minecraft.data.worldgen.BiomeDefaultFeatures;
            import net.minecraft.data.worldgen.PlainVillagePools;
            import net.minecraft.data.worldgen.TaigaVillagePools;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.MobCategory;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.biome.BiomeGenerationSettings;
            import net.minecraft.world.level.biome.BiomeSource;
            import net.minecraft.world.level.biome.MobSpawnSettings;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.levelgen.feature.StructureFeature;
            import net.minecraft.world.level.levelgen.feature.configurations.JigsawConfiguration;
            import net.minecraftforge.common.Tags;
            public class SampleBiomeSource extends BiomeSource {
                public SampleBiomeSource(Registry<Biome> reg, List<ResourceKey<Biome>> keys) {
                    super(collectBiomes(reg, keys));
                }
                private static Stream<Supplier<Biome>> collectBiomes(Registry<Biome> reg, List<ResourceKey<Biome>> keys) {
                    return keys.stream().map(k -> () -> reg.getOrThrow(k));
                }
                @Override
                public Set<BlockState> getSurfaceBlocks() {
                    return super.getSurfaceBlocks();
                }
                public void checkApis(ServerLevel lvl, Biome biome, BiomeGenerationSettings.Builder genBuilder, int kind) {
                    Object gen = lvl.getChunkSource().generator;
                    BiomeDefaultFeatures.addDefaultCarvers(genBuilder);
                    List<MobSpawnSettings.SpawnerData> spawns = biome.getMobSettings().getMobs(MobCategory.MONSTER);
                    spawns.forEach(s -> { int w = s.weight; });
                    StructureFeature.VILLAGE.configured(new JigsawConfiguration(() -> {
                        if (kind == 0) return PlainVillagePools.START;
                        return TaigaVillagePools.START;
                    }, 6), Tags.Biomes.IS_OVERWORLD);
                    StructureFeature.BASTION_REMNANT.configured(new JigsawConfiguration(() -> BastionPieces.START, 4), Tags.Biomes.IS_OVERWORLD);
                }
                @Override protected com.mojang.serialization.Codec<? extends BiomeSource> codec() { return null; }
                @Override public BiomeSource withSeed(long seed) { return this; }
                @Override public Biome getNoiseBiome(int x, int y, int z) { return null; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleChunkAndRegion.java").writeText(
            """
            package com.example.sampleb3;
            import java.util.BitSet;
            import java.util.List;
            import java.util.Random;
            import java.util.function.Supplier;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.SectionPos;
            import net.minecraft.data.worldgen.features.FeatureUtils;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.server.level.WorldGenRegion;
            import net.minecraft.world.level.ChunkPos;
            import net.minecraft.world.level.NoiseColumn;
            import net.minecraft.world.level.StructureFeatureManager;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.biome.BiomeGenerationSettings;
            import net.minecraft.world.level.biome.BiomeManager;
            import net.minecraft.world.level.biome.BiomeSource;
            import net.minecraft.world.level.block.Blocks;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.chunk.ChunkAccess;
            import net.minecraft.world.level.chunk.ChunkGenerator;
            import net.minecraft.world.level.chunk.ProtoChunk;
            import net.minecraft.world.level.levelgen.GenerationStep;
            import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
            import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
            import net.minecraft.world.level.levelgen.WorldgenRandom;
            import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
            import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
            import net.minecraft.world.level.levelgen.feature.Feature;
            import net.minecraft.world.level.levelgen.feature.HugeFungusConfiguration;
            import net.minecraft.world.level.levelgen.feature.StructureFeature;
            import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
            import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
            public class SampleChunkAndRegion extends NoiseBasedChunkGenerator {
                public SampleChunkAndRegion(BiomeSource b1, BiomeSource b2, long seed, Supplier<NoiseGeneratorSettings> sup) {
                    super(b1, b2, seed, sup);
                }
                public void regionOps(WorldGenRegion region, BlockEntity be, BlockState st, CompoundTag tag, Random rand, BlockPos pos) {
                    int cx = region.getCenterX();
                    int cz = region.getCenterZ();
                    be.deserializeNBT(st, tag);
                    ConfiguredFeature<TreeConfiguration, ?> oak = FeatureUtils.OAK;
                    oak.feature.place(region, this, rand, pos, oak.config);
                    ConfiguredFeature<FeatureConfiguration, ?> swamp = (ConfiguredFeature<FeatureConfiguration, ?>) FeatureUtils.SWAMP_TREE;
                    swamp.feature.place(region, this, rand, pos, swamp.config);
                    ConfiguredFeature<HugeFungusConfiguration, ?> crimson = FeatureUtils.CRIMSON_FUNGI_PLANTED;
                    crimson.feature.place(region, this, rand, pos, HugeFungusConfiguration.HUGE_CRIMSON_FUNGI_NOT_PLANTED_CONFIG);
                    new ConfiguredFeature<>(Feature.FOSSIL, FeatureConfiguration.NONE).place(region, this, rand, pos);
                }
                public void noiseAndCarve(WorldGenRegion region, StructureFeatureManager sfm, BiomeManager bm, ChunkAccess chunk, Biome biome, GenerationStep.Carving stage, long seed, ChunkPos pos) {
                    for (StructureFeature<?> sf : StructureFeature.NOISE_AFFECTING_FEATURES) {
                        sfm.startsForFeature(SectionPos.of(pos, 0), sf);
                    }
                    WorldgenRandom rng = new WorldgenRandom();
                    rng.setBaseChunkSeed(pos.x, pos.z);
                    double sn = this.surfaceNoise.getSurfaceNoiseValue(1.0D, 2.0D, 0.0625D, 0.5D);
                    biome.buildSurfaceAt(rng, chunk, 0, 0, 64, sn, Blocks.STONE.defaultBlockState(), Blocks.WATER.defaultBlockState(), this.getSeaLevel(), seed);
                    List<Supplier<ConfiguredWorldCarver<?>>> carvers = biome.getGenerationSettings().getCarvers(stage);
                    BitSet mask = ((ProtoChunk) chunk).getOrCreateCarvingMask(stage);
                    BiomeManager bm2 = bm.withDifferentSource(this.biomeSource);
                    ConfiguredWorldCarver<?> carver = carvers.get(0).get();
                    if (carver.isStartChunk(rng, pos.x, pos.z)) {
                        carver.carve(chunk, bm2::getBiome, rng, this.getSeaLevel(), pos.x, pos.z, pos.x, pos.z, mask);
                    }
                    biome.generate(sfm, this, region, seed, rng, pos.getWorldPosition());
                    NoiseColumn col = new NoiseColumn(new BlockState[16]);
                    BlockState base = this.generateBaseState(1.0D, 64);
                    ProtoChunk pc = new ProtoChunk(pos, null);
                    ((ProtoChunk) chunk).sections = ((ProtoChunk) pc).sections;
                    ((ProtoChunk) chunk).heightmaps = ((ProtoChunk) pc).heightmaps;
                }
                public NoiseBasedChunkGenerator makeDirect(BiomeSource bs, long s, Biome b, BiomeSource b2) {
                    return new NoiseBasedChunkGenerator(bs, s, () -> this.settings.get());
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(modDir, routeCtx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val bsAfter = pkgDir.resolve("SampleBiomeSource.java").readText()
        assertTrue("Stream<Holder<Biome>> collectBiomes" in bsAfter, bsAfter)
        assertTrue("reg.getOrCreateHolder(k)" in bsAfter, bsAfter)
        assertFalse("@Override\n    public Set<BlockState> getSurfaceBlocks()" in bsAfter, bsAfter)
        assertTrue("java.util.Collections.emptySet()" in bsAfter, bsAfter)
        assertTrue("lvl.getChunkSource().getGenerator()" in bsAfter, bsAfter)
        assertTrue("BiomeDefaultFeatures.addDefaultCarversAndLakes(genBuilder)" in bsAfter, bsAfter)
        assertTrue(".getMobs(MobCategory.MONSTER).unwrap()" in bsAfter, bsAfter)
        assertTrue("(s).getWeight().asInt()" in bsAfter, bsAfter)
        assertTrue("Supplier<Holder<StructureTemplatePool>>" in bsAfter, bsAfter)
        assertTrue("new JigsawConfiguration(BastionPieces.START, 4)" in bsAfter, bsAfter)

        val cgAfter = pkgDir.resolve("SampleChunkAndRegion.java").readText()
        assertTrue("(region).getCenter().x" in cgAfter, cgAfter)
        assertTrue("(region).getCenter().z" in cgAfter, cgAfter)
        assertTrue("be.deserializeNBT(tag)" in cgAfter, cgAfter)
        assertTrue("TreeFeatures.OAK.value()" in cgAfter, cgAfter)
        assertTrue("(oak).place(region, this, rand, pos)" in cgAfter, cgAfter)
        assertTrue("ConfiguredFeature<?, ?> swamp = TreeFeatures.SWAMP_OAK.value()" in cgAfter, cgAfter)
        assertTrue("TreeFeatures.CRIMSON_FUNGUS_PLANTED.value()" in cgAfter, cgAfter)
        assertTrue("(crimson).feature().place(TreeFeatures.CRIMSON_FUNGUS.value().config(), region, this, rand, pos)" in cgAfter, cgAfter)
        assertTrue("CaveFeatures.FOSSIL_COAL.value().place(region, this, rand, pos)" in cgAfter, cgAfter)
        assertTrue("super(BuiltinRegistries.STRUCTURE_SETS, BuiltinRegistries.NOISE, b1, seed," in cgAfter, cgAfter)
        assertTrue("public SampleChunkAndRegion(BiomeSource b1, BiomeSource b2, long seed, Holder<NoiseGeneratorSettings> sup)" in cgAfter, cgAfter)
        assertTrue("java.util.Arrays.asList(StructureFeature.PILLAGER_OUTPOST" in cgAfter, cgAfter)
        assertTrue("sfm.startsForFeature(SectionPos.of(pos, 0), mpCsf -> mpCsf.feature == sf)" in cgAfter, cgAfter)
        assertTrue("(rng).setSeed(" in cgAfter, cgAfter)
        assertFalse("buildSurfaceAt" in cgAfter, cgAfter)
        assertTrue("java.util.stream.StreamSupport.stream" in cgAfter, cgAfter)
        assertTrue(").mask" in cgAfter, cgAfter)
        assertTrue("Climate.empty()" in cgAfter, cgAfter)
        assertTrue("carver.isStartChunk(rng)" in cgAfter, cgAfter)
        assertTrue("(carver).carve(new CarvingContext(this, BuiltinRegistries.ACCESS" in cgAfter, cgAfter)
        assertTrue("placeWithBiomeCheck(region, this, rng, pos.getWorldPosition())" in cgAfter, cgAfter)
        assertTrue("new NoiseColumn(this.getMinY(), new BlockState[16])" in cgAfter, cgAfter)
        assertTrue("this.defaultBlock" in cgAfter, cgAfter)
        assertTrue("new ProtoChunk(pos, UpgradeData.EMPTY, LevelHeightAccessor.create(0, 256), BuiltinRegistries.BIOME, null)" in cgAfter, cgAfter)
        assertTrue("new NoiseBasedChunkGenerator(BuiltinRegistries.STRUCTURE_SETS, BuiltinRegistries.NOISE, bs, s," in cgAfter, cgAfter)
        val atText = resDir.resolve("accesstransformer.cfg").toFile().readText()
        assertTrue("public net.minecraft.world.level.chunk.CarvingMask f_187577_" in atText, atText)
        assertTrue("public-f net.minecraft.world.level.chunk.ChunkAccess f_187612_" in atText, atText)
        assertTrue("public-f net.minecraft.world.level.chunk.ChunkAccess f_187608_" in atText, atText)
    }

    @Test fun `batch 4 dimensions, worldgen queries, client screens, fog, tags, capability storage, and mixin param alignment migrate cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)
        val modDir = temp.resolve("batch4-contracts-mod").createDirectories()
        modDir.resolve("gradle/wrapper").createDirectories()
        modDir.resolve("gradle/wrapper/gradle-wrapper.properties").writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-bin.zip\n")
        modDir.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '4.1.+' }
            minecraft { mappings channel: 'official', version: '1.16.5' }
            dependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.20' }
            """.trimIndent()
        )
        val resDir = modDir.resolve("src/main/resources/META-INF").createDirectories()
        resDir.resolve("mods.toml").writeText("loaderVersion=\"[36,)\"\n[[mods]]\nmodId=\"sampleb4\"\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/sampleb4").createDirectories()

        pkgDir.resolve("SampleDimsAndWorldgen.java").writeText(
            """
            package com.example.sampleb4;
            import com.mojang.serialization.Lifecycle;
            import java.util.OptionalInt;
            import java.util.function.Supplier;
            import net.minecraft.block.BlockState;
            import net.minecraft.block.TallSeaGrassBlock;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.util.RegistryKey;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.registry.DynamicRegistries;
            import net.minecraft.util.registry.MutableRegistry;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.registry.SimpleRegistry;
            import net.minecraft.world.IBlockReader;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.gen.ChunkGenerator;
            import net.minecraft.world.gen.DebugChunkGenerator;
            import net.minecraft.world.gen.FlatChunkGenerator;
            import net.minecraft.world.gen.FlatGenerationSettings;
            import net.minecraft.world.gen.Heightmap;
            import net.minecraft.world.gen.IWorldGenerationReader;
            import net.minecraft.world.gen.WorldGenRegion;
            import net.minecraft.world.gen.feature.HugeFungusConfig;
            import net.minecraft.world.gen.settings.DimensionGeneratorSettings;
            import net.minecraft.world.Dimension;
            import net.minecraft.world.DimensionType;
            import net.minecraft.world.server.ServerWorld;
            import net.minecraft.world.Blockreader;
            public abstract class SampleDimsAndWorldgen extends ChunkGenerator {
                protected final IWorldGenerationReader regionField;
                public SampleDimsAndWorldgen(net.minecraft.world.biome.provider.BiomeProvider bp, WorldGenRegion region) {
                    super(bp, null);
                    int cx = region.getCenterX();
                    this.regionField = region;
                }
                public IBlockReader getBaseColumn(int x, int z) {
                    return new Blockreader(new BlockState[16]);
                }
                public void checkWorldOps(ServerWorld world, Biome biome, BlockPos pos, DynamicRegistries dyn) {
                    Object cfg = HugeFungusConfig.HUGE_CRIMSON_FUNGI_NOT_PLANTED_CONFIG;
                    Biome loopedBiome = biome;
                    for (int i = 0; i < 2; i++) { loopedBiome = biome; }
                    int sCount = loopedBiome.getGenerationSettings().structures().size();
                    BlockPos found = world.findNearestBiome(biome, pos, 1000, 8);
                    int h = world.getChunkSource().getGenerator().getBaseHeight(0, 0, Heightmap.Type.MOTION_BLOCKING_NO_LEAVES);
                    MutableRegistry<DimensionType> dReg = dyn.registryOrThrow(Registry.DIMENSION_TYPE_REGISTRY);
                    Registry<Biome> bReg = dyn.registryOrThrow(Registry.BIOME_REGISTRY);
                    Registry<net.minecraft.world.gen.DimensionSettings> sReg = dyn.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY);
                    SimpleRegistry<Dimension> dims = DimensionType.defaultDimensions(dReg, bReg, sReg, 1L);
                    dims.register(Dimension.OVERWORLD, null, dims.lifecycle(null));
                    SimpleRegistry<Dimension> fresh = new SimpleRegistry<>(Registry.LEVEL_STEM_REGISTRY, Lifecycle.experimental());
                    FlatChunkGenerator fg = new FlatChunkGenerator(FlatGenerationSettings.getDefault(bReg));
                    DebugChunkGenerator dg = new DebugChunkGenerator(bReg);
                    ChunkGenerator defGen = DimensionGeneratorSettings.makeDefaultOverworld(bReg, sReg, 1L);
                    ResourceKey<DimensionType> dtKey = DimensionType.OVERWORLD_LOCATION;
                    Dimension existing = fresh.get(Dimension.OVERWORLD);
                    Supplier<DimensionType> sup = () -> existing == null ? dReg.getOrThrow(dtKey) : existing.type();
                    fresh.register(Dimension.OVERWORLD, new Dimension(sup, dg), Lifecycle.stable());
                    boolean isTall = (Object) cfg instanceof TallSeaGrassBlock;
                    long tagMatches = BlockTags.getWrappers().stream().filter(t -> t.getName().equals(new ResourceLocation("minecraft", "logs"))).count();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleCapAndEvents.java").writeText(
            """
            package com.example.sampleb4;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.screen.Screen;
            import net.minecraft.client.renderer.FogRenderer;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.nbt.INBT;
            import net.minecraft.util.Direction;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.registry.Registry;
            import net.minecraftforge.client.event.EntityViewRenderEvent;
            import net.minecraftforge.client.event.GuiOpenEvent;
            import net.minecraftforge.common.capabilities.Capability;
            import net.minecraftforge.common.capabilities.CapabilityManager;
            public class SampleCapAndEvents {
                public static void register() {
                    CapabilityManager.INSTANCE.register(String.class, new Capability.IStorage<String>() {
                        @Override public INBT writeNBT(Capability<String> cap, String inst, Direction side) { return new CompoundNBT(); }
                        @Override public void readNBT(Capability<String> cap, String inst, Direction side, INBT nbt) {}
                    }, () -> "");
                }
                public void onFogAndGui(EntityViewRenderEvent.RenderFogEvent fogEvent, GuiOpenEvent guiEvent, Screen next, BlockPos pos) {
                    FogRenderer.FogType m = fogEvent.getType();
                    ResourceLocation k = Minecraft.getInstance().level.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY).getKey(Minecraft.getInstance().level.getBiome(pos));
                    guiEvent.setGui(next);
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleClientScreens.java").writeText(
            """
            package com.example.sampleb4;
            import com.mojang.blaze3d.matrix.MatrixStack;
            import java.util.Optional;
            import java.util.OptionalLong;
            import javax.annotation.Nullable;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.screen.BiomeGeneratorTypeScreens;
            import net.minecraft.client.gui.screen.CreateWorldScreen;
            import net.minecraft.client.gui.screen.Screen;
            import net.minecraft.client.gui.screen.WorldOptionsScreen;
            import net.minecraft.client.gui.IGuiEventListener;
            import net.minecraft.client.gui.widget.Widget;
            import net.minecraft.client.gui.widget.button.Button;
            import net.minecraft.client.gui.widget.list.ExtendedList;
            import net.minecraft.util.registry.DynamicRegistries;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.text.StringTextComponent;
            import net.minecraft.world.Difficulty;
            import net.minecraft.world.gen.settings.DimensionGeneratorSettings;
            import net.minecraftforge.client.ForgeHooksClient;
            public class SampleClientScreens extends CreateWorldScreen {
                private Difficulty selectedDifficulty = Difficulty.NORMAL;
                public SampleClientScreens(Screen parent, DynamicRegistries.Impl dyn) {
                    super(parent, net.minecraft.util.datafix.codec.DatapackCodec.DEFAULT, new CustomOpts(
                        dyn,
                        DimensionGeneratorSettings.makeDefault(dyn.registryOrThrow(Registry.DIMENSION_TYPE_REGISTRY), dyn.registryOrThrow(Registry.BIOME_REGISTRY), dyn.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)),
                        ForgeHooksClient.getDefaultWorldType(),
                        OptionalLong.empty()
                    ));
                }
                public void checkUi(Button btn, CreateWorldScreen cws) {
                    btn.queueNarration(250);
                    this.effectiveDifficulty = Difficulty.NORMAL.nextById();
                    new Button(0, 0, 10, 10, new StringTextComponent("d"), b -> { this.selectedDifficulty = this.selectedDifficulty.nextById(); }) {
                        public Object msg() { return null; }
                    };
                    new CustomOpts(cws.worldGenSettingsComponent.registryHolder(), null, Optional.empty(), OptionalLong.empty());
                    Optional<BiomeGeneratorTypeScreens> wt = ForgeHooksClient.getDefaultWorldType();
                    ForgeHooksClient.getBiomeGeneratorTypeScreenFactory(wt, null);
                    ForgeHooksClient.hasBiomeGeneratorSettingsOptionsScreen(wt);
                    cws.updateDisplayOptions();
                }
                public void updateDisplayOptions() {}
                @Override protected <T extends IGuiEventListener> T addWidget(T w) { return super.addWidget(w); }
                @Override protected <T extends Widget> T addRenderableWidget(T w) { return super.addRenderableWidget(w); }
                public static class CustomOpts extends WorldOptionsScreen {
                    public CustomOpts(DynamicRegistries.Impl a, DimensionGeneratorSettings b, Optional<BiomeGeneratorTypeScreens> c, OptionalLong d) {
                        super(a, b, c, d);
                    }
                }
                public static class MyList extends ExtendedList<MyList.MyEntry> {
                    public MyList(Minecraft mc) { super(mc, 100, 100, 0, 100, 20); }
                    @Override public void setSelected(@Nullable MyEntry entry) { super.setSelected(entry); }
                    public static class MyEntry extends ExtendedList.AbstractListEntry<MyEntry> {
                        @Override public void render(MatrixStack ms, int a, int b, int c, int d, int e, int f, int g, boolean h, float i) {}
                    }
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleSpawnMixin.java").writeText(
            """
            package com.example.sampleb4;
            import net.minecraft.entity.player.SpawnLocationHelper;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraft.world.gen.Heightmap;
            import net.minecraft.world.server.ServerWorld;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(SpawnLocationHelper.class)
            public class SampleSpawnMixin {
                @Inject(method = "getOverworldRespawnPos", at = @At("HEAD"), cancellable = true)
                private static void fixSpawn(ServerWorld world, int x, int z, boolean needsValidSpawn, CallbackInfoReturnable<BlockPos> cir) {
                    Chunk chunk = world.getChunk(x >> 4, z >> 4);
                    int y = chunk.getHeight(Heightmap.Type.MOTION_BLOCKING, x & 15, z & 15);
                    cir.setReturnValue(new BlockPos(x, y, z));
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(modDir, routeCtx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val dimsAfter = pkgDir.resolve("SampleDimsAndWorldgen.java").readText()
        assertTrue("(region).getCenter().x" in dimsAfter, dimsAfter)
        assertTrue("public NoiseColumn getBaseColumn(int x, int z)" in dimsAfter, dimsAfter)
        assertTrue("TreeFeatures.CRIMSON_FUNGUS.value().config()" in dimsAfter, dimsAfter)
        assertTrue("BuiltinRegistries.CONFIGURED_STRUCTURE_FEATURE.stream()" in dimsAfter, dimsAfter)
        assertTrue("findNearestBiome(" in dimsAfter && "Pair::getFirst" in dimsAfter, dimsAfter)
        assertTrue("getBaseHeight(0, 0, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, world)" in dimsAfter, dimsAfter)
        assertTrue("(WritableRegistry<DimensionType>) (" in dimsAfter, dimsAfter)
        assertTrue("Registry<LevelStem> dims = DimensionType.defaultDimensions(dyn, 1L);" in dimsAfter, dimsAfter)
        assertTrue("((WritableRegistry<LevelStem>) dims).register(" in dimsAfter, dimsAfter)
        assertTrue("new MappedRegistry<>(Registry.LEVEL_STEM_REGISTRY, Lifecycle.experimental(), null)" in dimsAfter, dimsAfter)
        assertTrue("new FlatLevelSource(BuiltinRegistries.STRUCTURE_SETS, FlatLevelGeneratorSettings.getDefault(bReg, BuiltinRegistries.STRUCTURE_SETS))" in dimsAfter, dimsAfter)
        assertTrue("new DebugLevelSource(BuiltinRegistries.STRUCTURE_SETS, bReg)" in dimsAfter, dimsAfter)
        assertTrue("WorldGenSettings.makeDefaultOverworld(dyn, 1L)" in dimsAfter, dimsAfter)
        assertTrue("Holder<DimensionType> sup = existing == null ? dReg.getOrCreateHolder(dtKey) : (existing).typeHolder();" in dimsAfter, dimsAfter)
        assertTrue("instanceof TallSeagrassBlock" in dimsAfter, dimsAfter)
        assertTrue("ForgeRegistries.BLOCKS.tags().getTagNames()" in dimsAfter && ".location()" in dimsAfter, dimsAfter)

        val capAfter = pkgDir.resolve("SampleCapAndEvents.java").readText()
        assertTrue("new CapabilityStorageSupport.Storage<String>()" in capAfter, capAfter)
        assertTrue("fogEvent.getMode()" in capAfter, capAfter)
        assertTrue(".getBiome(pos)).value()" in capAfter, capAfter)
        assertTrue("guiEvent.setScreen(next)" in capAfter, capAfter)

        val scrAfter = pkgDir.resolve("SampleClientScreens.java").readText()
        assertTrue("WorldGenSettings.makeDefault(dyn)" in scrAfter, scrAfter)
        assertTrue("ForgeHooksClient.getDefaultWorldPreset()" in scrAfter, scrAfter)
        assertTrue("ForgeHooksClient.getPresetEditor(" in scrAfter, scrAfter)
        assertTrue("ForgeHooksClient.hasPresetEditor(" in scrAfter, scrAfter)
        assertFalse("queueNarration" in scrAfter, scrAfter)
        assertTrue("Difficulty.byId(" in scrAfter, scrAfter)
        assertFalse("nextById()" in scrAfter, scrAfter)
        assertTrue("cws.worldGenSettingsComponent.registryHolder()).freeze()" in scrAfter, scrAfter)
        assertTrue("private Difficulty effectiveDifficulty = Difficulty.NORMAL;" in scrAfter, scrAfter)
        assertTrue("cws.refreshWorldGenSettingsVisibility();" in scrAfter, scrAfter)
        assertTrue("public void refreshWorldGenSettingsVisibility()" in scrAfter, scrAfter)
        assertTrue("T extends GuiEventListener & NarratableEntry" in scrAfter, scrAfter)
        assertTrue("T extends GuiEventListener & Widget & NarratableEntry" in scrAfter, scrAfter)
        assertFalse("updateNarration" in scrAfter, scrAfter)
        assertTrue("public Component getNarration()" in scrAfter, scrAfter)
        assertTrue("public void setSelected(@Nullable MyEntry entry)" in scrAfter, scrAfter)

        val mixAfter = pkgDir.resolve("SampleSpawnMixin.java").readText()
        assertFalse("boolean needsValidSpawn" in mixAfter, mixAfter)
        assertFalse("LevelHeightAccessor heightAccessor" in mixAfter, mixAfter)
        assertTrue("fixSpawn(ServerLevel world, int x, int z, CallbackInfoReturnable<BlockPos> cir)" in mixAfter, mixAfter)
    }

    @Test fun `generalization polish rules migrate parchment gradle, log markers, client supplier, stream filters, render dispatcher, lid refs, and be suppliers cleanly`() {
        val sdkBundle = Path.of(System.getenv("MODPORTER_FORGE1182_SDK_LOCK") ?: ".modporter/sdk/bundle/sdk.json")
        if (!Files.isRegularFile(sdkBundle)) return

        val routeCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkBundle, routeCtx)
        val modDir = temp.resolve("generalization-polish-mod").createDirectories()
        modDir.resolve("gradle/wrapper").createDirectories()
        modDir.resolve("gradle/wrapper/gradle-wrapper.properties").writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-bin.zip\n")
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories {
                    maven { url = 'https://maven.minecraftforge.net' }
                    mavenCentral()
                }
                dependencies {
                    classpath 'net.minecraftforge.gradle:ForgeGradle:4.1.+'
                    classpath 'org.parchmentmc:librarian:1.+'
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            apply plugin: 'org.parchmentmc.librarian.forgegradle'
            version = 'v2.1.5'
            minecraft { mappings channel: 'parchment', version: '2021.10.17-1.16.5' }
            dependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }
            task replaceResources {
                copy {
                    outputs.upToDateWhen { false }
                    with modsTomlSpec
                    into processResources.destinationDir
                }
            }
            """.trimIndent()
        )
        modDir.resolve("gradle.properties").writeText(
            """
            minecraft_range=[1.16.5,1.17)
            loader_range=[33.0,)
            forge_range=[36.1.1,)
            """.trimIndent()
        )
        val resDir = modDir.resolve("src/main/resources/META-INF").createDirectories()
        resDir.resolve("mods.toml").writeText("loaderVersion=\"[36,)\"\n[[mods]]\nmodId=\"samplegen\"\n")
        val pkgDir = modDir.resolve("src/main/java/com/example/samplegen").createDirectories()

        pkgDir.resolve("SampleEntityInfo.java").writeText(
            """
            package com.example.samplegen;
            import net.minecraft.entity.EntityType;
            public class SampleEntityInfo {
                private final EntityType<?> entityType;
                public SampleEntityInfo(EntityType<?> entityType) { this.entityType = entityType; }
                public EntityType<?> getEntityType() { return this.entityType; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleTileEntity.java").writeText(
            """
            package com.example.samplegen;
            import net.minecraft.tileentity.IChestLid;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.tileentity.TileEntityType;
            public class SampleTileEntity extends TileEntity implements IChestLid {
                public SampleTileEntity(TileEntityType<?> type) { super(type); }
                public SampleTileEntity() { this(null); }
                @Override public float getLidAngle(float pt) { return 0.0F; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleTileRenderer.java").writeText(
            """
            package com.example.samplegen;
            import com.mojang.blaze3d.matrix.MatrixStack;
            import net.minecraft.client.renderer.IRenderTypeBuffer;
            import net.minecraft.client.renderer.tileentity.TileEntityRenderer;
            import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
            import net.minecraft.util.math.vector.Vector3d;
            public class SampleTileRenderer extends TileEntityRenderer<SampleTileEntity> {
                public SampleTileRenderer(TileEntityRendererDispatcher disp) { super(disp); }
                @Override
                public void render(SampleTileEntity te, float pt, MatrixStack ms, IRenderTypeBuffer buf, int light, int overlay) {
                    Vector3d cam = this.renderDispatcher.camera.getPosition();
                }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleBewlr.java").writeText(
            """
            package com.example.samplegen;
            import java.util.function.Supplier;
            import net.minecraft.client.renderer.tileentity.ItemStackTileEntityRenderer;
            import net.minecraft.tileentity.TileEntity;
            public class SampleBewlr<T extends TileEntity> extends ItemStackTileEntityRenderer {
                private final Supplier<T> sup;
                public SampleBewlr(Supplier<T> sup) { this.sup = sup; }
            }
            """.trimIndent()
        )
        pkgDir.resolve("SampleSetupAndOps.java").writeText(
            """
            package com.example.samplegen;
            import com.google.common.collect.Sets;
            import it.unimi.dsi.fastutil.floats.Float2FloatFunction;
            import java.util.List;
            import java.util.function.Supplier;
            import net.minecraft.block.BlockState;
            import net.minecraft.entity.EntityClassification;
            import net.minecraft.entity.EntityType;
            import net.minecraft.tileentity.IChestLid;
            import net.minecraft.tileentity.TileEntityMerger;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.World;
            import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
            import net.minecraftforge.fml.network.FMLNetworkConstants;
            import static net.minecraftforge.fml.loading.LogMarkers.FORGEMOD;
            import org.apache.logging.log4j.LogManager;
            import org.apache.logging.log4j.Logger;
            public class SampleSetupAndOps {
                private static final Logger LOG = LogManager.getLogger();
                public static final TileEntityType<SampleTileEntity> TE_TYPE = new TileEntityType<>(SampleTileEntity::new, Sets.newHashSet(), null);
                public void clientSetup(FMLClientSetupEvent event) {
                    LOG.debug(FORGEMOD, "opt {}", event.getMinecraftSupplier().get().options);
                    Supplier<?> mcSup = event.getMinecraftSupplier();
                    Supplier<?> teSup = () -> new SampleBewlr<>(SampleTileEntity::new);
                }
                public long countFriendly(List<EntityType<?>> types) {
                    return types.stream()
                        .map(t -> new SampleEntityInfo(t))
                        .filter(e -> !e.getEntityType().getClassification().getPeacefulCreature())
                        .count();
                }
                public TileEntityMerger.ICallback<SampleTileEntity, Float2FloatFunction> lidCombiner(final IChestLid outerLid) {
                    return new TileEntityMerger.ICallback<SampleTileEntity, Float2FloatFunction>() {
                        @Override public Float2FloatFunction func_225539_a_(SampleTileEntity a, SampleTileEntity b) { return a::getLidAngle; }
                        @Override public Float2FloatFunction func_225539_b_(SampleTileEntity single) { return single::getLidAngle; }
                        @Override public Float2FloatFunction func_225537_b_() { return outerLid::getLidAngle; }
                    };
                }
                public TileEntityMerger.Type mergerType() { return TileEntityMerger.Type.SINGLE; }
                @FunctionalInterface public interface BlockTeFn { Object create(BlockState s, net.minecraft.world.IBlockReader w); }
                private static Object createGameHolder(BlockTeFn fn) { return null; }
                private static Supplier<Object> wrapFactory(Supplier<SampleTileEntity> factory) {
                    return () -> createGameHolder((blockState, world) -> factory.get());
                }
                public void placeTe(World world, BlockPos pos, SampleTileEntity te) {
                    String netVer = FMLNetworkConstants.NOVERSION;
                    Supplier<Object> wrapped = wrapFactory(SampleTileEntity::new);
                    world.setTileEntity(pos, te);
                }
            }
            """.trimIndent()
        )

        val result = MigrationEngine.run(modDir, routeCtx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())

        val gradleAfter = modDir.resolve("build.gradle").readText()
        assertFalse("parchmentmc" in gradleAfter, gradleAfter)
        assertTrue("version = '2.1.5'" in gradleAfter, gradleAfter)
        assertTrue("mappings channel: 'official', version: '1.18.2'" in gradleAfter, gradleAfter)
        assertTrue("mustRunAfter processResources" in gradleAfter, gradleAfter)
        assertTrue("doLast {" in gradleAfter, gradleAfter)
        assertTrue("classes.dependsOn 'replaceResources'" in gradleAfter, gradleAfter)
        val propsAfter = modDir.resolve("gradle.properties").readText()
        assertTrue("minecraft_range=[1.18.2,1.19)" in propsAfter, propsAfter)
        assertTrue("loader_range=[40,)" in propsAfter, propsAfter)
        assertTrue("forge_range=[40.3.0,)" in propsAfter, propsAfter)

        val rendAfter = pkgDir.resolve("SampleTileRenderer.java").readText()
        assertTrue("private final BlockEntityRenderDispatcher renderDispatcher;" in rendAfter, rendAfter)
        assertTrue("this.renderDispatcher = disp.getBlockEntityRenderDispatcher();" in rendAfter, rendAfter)

        val opsAfter = pkgDir.resolve("SampleSetupAndOps.java").readText()
        assertFalse("LogMarkers" in opsAfter, opsAfter)
        assertTrue("MarkerManager.getMarker(\"FORGEMOD\")" in opsAfter, opsAfter)
        assertTrue("Minecraft.getInstance().options" in opsAfter, opsAfter)
        assertTrue("Minecraft::getInstance" in opsAfter, opsAfter)
        assertTrue("new BlockEntityType<>(SampleTileEntity::new," in opsAfter, opsAfter)
        assertTrue("new SampleBewlr<>(() -> new SampleTileEntity(BlockPos.ZERO, Blocks.AIR.defaultBlockState()))" in opsAfter, opsAfter)
        assertTrue(".getCategory().isFriendly()" in opsAfter, opsAfter)
        assertTrue("a::getOpenNess" in opsAfter, opsAfter)
        assertTrue("single::getOpenNess" in opsAfter, opsAfter)
        assertTrue("outerLid::getOpenNess" in opsAfter, opsAfter)
        assertTrue("DoubleBlockCombiner.BlockType mergerType()" in opsAfter, opsAfter)
        assertTrue("DoubleBlockCombiner.BlockType.SINGLE" in opsAfter, opsAfter)
        assertTrue("import net.minecraftforge.network.NetworkConstants;" in opsAfter, opsAfter)
        assertFalse("net.minecraftforge.fml.network.FMLNetworkConstants" in opsAfter, opsAfter)
        assertTrue("NetworkConstants.NOVERSION" in opsAfter, opsAfter)
        assertTrue("wrapFactory(BiFunction<BlockPos, BlockState, SampleTileEntity> factory)" in opsAfter, opsAfter)
        assertTrue("wrapFactory(SampleTileEntity::new);" in opsAfter, opsAfter)
        assertTrue("world.setBlockEntity(te);" in opsAfter, opsAfter)

        val gpkg = Forge1165To1182GradleBuildPass(Forge1165SdkContext()).rewriteBuildGradle(
            source = "minecraft {\n    mappings channel: 'snapshot', version: \"\${version_mcp}\".toString()\n}\n",
            hasMixinConfig = false,
            atPaths = emptyList(),
            hasStagedLibs = false,
        )
        assertTrue("    mappings channel: 'official', version: '1.18.2'\n" in gpkg, gpkg)
        assertFalse(".toString()" in gpkg, gpkg)
    }
}
