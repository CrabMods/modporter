package com.modporter.rules.forge189to1122

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Forge189To1122TypedApiPassTest {
    private fun realSdkPair(): Pair<Path, Path>? {
        val root = Path.of("""S:\modporter-189-to-1122-work\sdk""")
        val src = root.resolve("source/forge-1.8.9-11.15.1.2318-named.jar")
        val tgt = root.resolve("target/forge-1.12.2-14.23.5.2860-named.jar")
        return if (Files.isRegularFile(src) && Files.isRegularFile(tgt)) src to tgt else null
    }

    private fun realSourceClasspath(): String {
        val libsDir = Path.of("""S:\modporter-189-to-1122-work\sdk\source-libs""")
        if (!Files.isDirectory(libsDir)) return ""
        return Files.list(libsDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar") }
                .sorted()
                .map { it.toAbsolutePath().toString() }
                .toList()
                .joinToString(File.pathSeparator)
        }
    }

    @Test
    fun `migrates core 1_8_9 patterns without reflection and emits static ATs`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-typed")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("ExampleMod.java"), """
                package com.example.mod;
                import java.util.Random;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.gui.GuiButton;
                import net.minecraft.client.gui.GuiScreen;
                import net.minecraft.crash.CrashReport;
                import net.minecraft.crash.CrashReportCategory;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.entity.player.InventoryPlayer;
                import net.minecraft.inventory.Slot;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemStack;
                import net.minecraft.nbt.NBTTagCompound;
                import net.minecraft.stats.Achievement;
                import net.minecraft.util.BlockPos;
                import net.minecraft.util.MathHelper;
                import net.minecraft.world.World;
                import net.minecraft.world.biome.BiomeGenBase;
                import net.minecraft.world.chunk.IChunkProvider;
                import net.minecraftforge.common.BiomeDictionary;
                import net.minecraftforge.common.ChestGenHooks;
                import net.minecraftforge.common.IExtendedEntityProperties;
                import net.minecraftforge.event.terraingen.DecorateBiomeEvent;
                import net.minecraftforge.fml.client.IModGuiFactory;
                import net.minecraftforge.fml.common.IWorldGenerator;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
                import net.minecraftforge.fml.common.registry.GameRegistry;

                @Mod(modid = "example", version = "1.0", acceptedMinecraftVersions = "[1.8.9]")
                public class ExampleMod extends InventoryPlayer implements IWorldGenerator, IExtendedEntityProperties {
                    public ExampleMod(EntityPlayer p) {
                        super(p);
                        this.mainInventory = new ItemStack[36];
                        this.mainInventory[0] = null;
                        ItemStack s = this.mainInventory[0];
                        if (s != null) { s.stackSize--; s.stackSize += 2; }
                        if (this.mainInventory[0] != null) { s = this.mainInventory[0]; }
                        int total = this.armorInventory.length + this.mainInventory.length;
                        int x = MathHelper.floor_double(1.5);
                        int y = BiomeGenBase.birchForest.biomeID;
                        String bname = BiomeGenBase.plains.biomeName;
                        BiomeDictionary.Type[] types = BiomeDictionary.getTypesForBiome(BiomeGenBase.plains);
                        String typeName = types[0].name();
                        CrashReportCategory cat = CrashReport.makeCrashReport(new Throwable(), "x").makeCategory("c");
                        cat.addCrashSectionCallable("n", new java.util.concurrent.Callable<String>() { public String call() { return "ok"; } });
                    }
                    private int storeItemStack(ItemStack s) { return -1; }
                    public static class TestSlot extends Slot {
                        public TestSlot(InventoryPlayer inv) { super(inv, 0, 0, 0); }
                        @Override public void onPickupFromSlot(EntityPlayer p, ItemStack s) { super.onPickupFromSlot(p, s); }
                    }
                    @SubscribeEvent
                    public boolean onDecorate(DecorateBiomeEvent.Decorate e) {
                        BlockPos p = e.pos;
                        return false;
                    }
                    @Override
                    public void generate(Random r, int cx, int cz, World w, IChunkProvider cg, IChunkProvider cp) {}
                    @Override public void saveNBTData(NBTTagCompound c) {}
                    @Override public void loadNBTData(NBTTagCompound c) {}
                    @Override public void init(Entity e, World w) {}
                    public static class GuiFactory implements IModGuiFactory {
                        @Override public void initialize(Minecraft mc) {}
                        @Override public Class<? extends GuiScreen> mainConfigGuiClass() { return GuiScreen.class; }
                        @Override public java.util.Set<RuntimeOptionCategoryElement> runtimeGuiCategories() { return null; }
                        @Override public RuntimeOptionGuiHandler getHandlerFor(RuntimeOptionCategoryElement e) { return null; }
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val srcCp = realSourceClasspath()
            if (srcCp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", srcCp)
            val gradleRes = Forge189To1122GradleBuildPass().apply(dir)
            assertTrue(gradleRes.errors.isEmpty(), gradleRes.errors.toString())
            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())
            val fmlRes = Forge189To1122FmlPass().apply(dir)
            assertTrue(fmlRes.errors.isEmpty(), fmlRes.errors.toString())

            val ported = Files.readString(pkg.resolve("ExampleMod.java"))
            assertTrue("net.minecraft.util.math.BlockPos" in ported || "import net.minecraft.util.math.BlockPos;" in ported)
            assertTrue("MathHelper.floor(" in ported)
            assertTrue("Biomes.BIRCH_FOREST" in ported)
            assertTrue("Biome.getIdForBiome(" in ported)
            assertTrue("getName()" in ported)
            assertTrue("(net.minecraft.world.chunk.IChunkProvider) null" in ported)
            assertTrue("e.getPos()" in ported)
            assertTrue("LegacyInventory.resizeMain" in ported)
            assertTrue("int total = this.getSizeInventory();" in ported)
            assertTrue("LegacyItemStacks.nonNull" in ported)
            assertTrue("LegacyItemStacks.isEmpty(s)" in ported)
            assertTrue("LegacyItemStacks.isEmpty(this.mainInventory.get(0))" in ported)
            assertTrue("LegacyItemStacks.postDec" in ported)
            assertTrue(".grow(2)" in ported)
            assertTrue("IChunkGenerator" in ported)
            assertTrue("hasConfigGui()" in ported)
            assertTrue("createConfigGui(" in ported)
            assertFalse("getHandlerFor(" in ported)
            assertTrue("Biomes.PLAINS.biomeName" in ported)
            assertTrue("LegacyCrashReports.addDetail" in ported)
            assertTrue("public int storeItemStack(" in ported)
            assertTrue("public net.minecraft.item.ItemStack onTake(" in ported)
            assertTrue("super.onTake(" in ported)
            assertTrue("onDecorate__modporterEvent" in ported)
            assertTrue("[1.12.2]" in ported)

            // Verify static AT file emitted with SRG names and zero reflection used anywhere
            val atCfg = Files.readString(dir.resolve("src/main/resources/META-INF/modporter_at.cfg"))
            assertTrue("field_70462_a" in atCfg)
            assertTrue("field_184440_g" in atCfg)
            assertTrue("field_76791_y" in atCfg)
            assertFalse(" mainInventory " in atCfg)
            assertTrue("FMLAT" in Files.readString(dir.resolve("build.gradle")))
            val compatDir = pkg.resolve("modporter1122")
            assertTrue(Files.isDirectory(compatDir))
            Files.walk(compatDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { f ->
                    val txt = Files.readString(f)
                    assertFalse("java.lang.reflect" in txt, "Reflection found in $f")
                    assertFalse("Class.forName" in txt, "Class.forName found in $f")
                }
            }
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `migrates tier2 generic patterns, AT merges, ASM notch remaps, and return clashes without reflection`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-tier2-generics")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                def forgeVersion = "1.8.9-11.15.1.1764"
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
                jar { manifest { attributes "FMLCorePlugin": "com.example.mod.TestTransformer", "FMLAT": "legacy_at.cfg" } }
            """.trimIndent())
            val metaInf = dir.resolve("src/main/resources/META-INF")
            Files.createDirectories(metaInf)
            Files.writeString(metaInf.resolve("legacy_at.cfg"), "public net.minecraft.client.gui.Gui field_73735_i # zLevel\n")

            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("Tier2Sample.java"), """
                package com.example.mod;
                import java.util.List;
                import java.util.Random;
                import com.google.common.base.Function;
                import com.google.common.base.Optional;
                import com.google.common.collect.ImmutableList;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.gui.GuiScreen;
                import net.minecraft.client.renderer.block.model.BakedQuad;
                import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
                import net.minecraft.client.renderer.texture.TextureAtlasSprite;
                import net.minecraft.client.renderer.texture.TextureManager;
                import net.minecraft.client.renderer.vertex.VertexFormat;
                import net.minecraft.client.resources.model.IBakedModel;
                import net.minecraft.creativetab.CreativeTabs;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.EntityAgeable;
                import net.minecraft.entity.EntityLiving;
                import net.minecraft.entity.EntityLivingBase;
                import net.minecraft.entity.IRangedAttackMob;
                import net.minecraft.entity.boss.IBossDisplayData;
                import net.minecraft.entity.passive.EntityTameable;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.entity.projectile.EntityArrow;
                import net.minecraft.init.Items;
                import net.minecraft.inventory.IInventory;
                import net.minecraft.inventory.InventoryCrafting;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemStack;
                import net.minecraft.item.crafting.IRecipe;
                import net.minecraft.launchwrapper.IClassTransformer;
                import net.minecraft.potion.Potion;
                import net.minecraft.potion.PotionEffect;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.ResourceLocation;
                import net.minecraft.util.text.ITextComponent;
                import net.minecraft.world.World;
                import net.minecraftforge.client.model.IFlexibleBakedModel;
                import net.minecraftforge.client.model.IModel;
                import net.minecraftforge.client.model.IModelPart;
                import net.minecraftforge.client.model.IModelState;
                import net.minecraftforge.client.model.IPerspectiveAwareModel;
                import net.minecraftforge.client.model.ISmartItemModel;
                import net.minecraftforge.client.model.pipeline.UnpackedBakedQuad;
                import net.minecraftforge.common.ForgeHooks;
                import net.minecraftforge.oredict.ShapedOreRecipe;
                import net.minecraftforge.fml.common.registry.EntityRegistry;
                import net.minecraftforge.fml.relauncher.Side;
                import net.minecraftforge.fml.relauncher.SideOnly;

                @net.minecraftforge.fml.common.Mod(modid = "tier2sample", version = "1.0")
                public class Tier2Sample {
                    public static final CreativeTabs TAB = new CreativeTabs("sample") {
                        @Override public Item getTabIconItem() { return Items.apple; }
                    };

                    public static class CustomPotion extends Potion {
                        public CustomPotion(ResourceLocation loc, boolean bad, int color) {
                            super(loc, bad, color);
                        }
                        public PotionEffect makePoison() { return new PotionEffect(Potion.poison.id, 40, 0); }
                    }

                    public static class CustomInv implements IInventory {
                        @Override public int getSizeInventory() { return 0; }
                        @Override public ItemStack getStackInSlot(int i) { return null; }
                        @Override public ItemStack decrStackSize(int i, int c) { return null; }
                        @Override public ItemStack removeStackFromSlot(int i) { return null; }
                        @Override public void setInventorySlotContents(int i, ItemStack s) {}
                        @Override public int getInventoryStackLimit() { return 64; }
                        @Override public void markDirty() {}
                        public boolean isUseableByPlayer(EntityPlayer p) { return true; }
                        @Override public void openInventory(EntityPlayer p) {}
                        @Override public void closeInventory(EntityPlayer p) {}
                        @Override public boolean isItemValidForSlot(int i, ItemStack s) { return true; }
                        @Override public int getField(int id) { return 0; }
                        @Override public void setField(int id, int v) {}
                        @Override public int getFieldCount() { return 0; }
                        @Override public void clear() {}
                        @Override public String getName() { return "x"; }
                        @Override public boolean hasCustomName() { return false; }
                        @Override public ITextComponent getDisplayName() { return null; }
                    }

                    public interface LegacyRecipe extends IRecipe {
                        default String getRegistryName() { return "legacy_recipe"; }
                    }

                    public static class CustomRecipe implements LegacyRecipe {
                        @Override public boolean matches(InventoryCrafting inv, World w) { return false; }
                        @Override public ItemStack getCraftingResult(InventoryCrafting inv) { return null; }
                        @Override public int getRecipeSize() { return 4; }
                        @Override public ItemStack getRecipeOutput() { return null; }
                        @Override public ItemStack[] getRemainingItems(InventoryCrafting inv) { return ForgeHooks.defaultRecipeGetRemainingItems(inv); }
                        public String callName() { return getRegistryName(); }
                    }

                    public static class SampleShapedRecipe extends ShapedOreRecipe {
                        public SampleShapedRecipe() { super(new ItemStack(Items.apple), "A", 'A', Items.stick); }
                    }

                    public static class SampleMob extends EntityLiving implements IRangedAttackMob {
                        public SampleMob(World w) { super(w); this.dataWatcher.addObject(18, Byte.valueOf((byte) 1)); }
                        @Override public void attackEntityWithRangedAttack(EntityLivingBase t, float d) {
                            this.playSound("mob.skeleton.say", 1.0F, 1.0F);
                        }
                        @Override protected String getDeathSound() { return "mob.skeleton.death"; }
                    }

                    public static class SampleLiving extends EntityLivingBase {
                        public SampleLiving(World w) { super(w); }
                        @Override public void moveEntity(double x, double y, double z) {}
                        @Override public ItemStack getHeldItem() { return null; }
                        @Override public ItemStack getEquipmentInSlot(int s) { return null; }
                        @Override public ItemStack getCurrentArmor(int s) { return null; }
                        @Override public void setCurrentItemOrArmor(int s, ItemStack i) {}
                        @Override public ItemStack[] getInventory() { return new ItemStack[0]; }
                    }

                    public static class SampleDisplayItem extends Item {
                        @Override @SideOnly(Side.CLIENT)
                        public final String getItemStackDisplayName(ItemStack s) {
                            return s.getTagCompound().getString("n");
                        }
                    }

                    public static class SampleTameable extends EntityTameable {
                        public SampleTameable(World w) { super(w); }
                        @Override public EntityAgeable createChild(EntityAgeable ageable) { return null; }
                        public void resetSit() {
                            this.aiSit.setSitting(false);
                            this.getAISit();
                        }
                    }

                    public static class SmartPalette implements IFlexibleBakedModel, ISmartItemModel {
                        @Override public List<BakedQuad> getFaceQuads(EnumFacing f) { return ImmutableList.of(); }
                        @Override public List<BakedQuad> getGeneralQuads() { return ImmutableList.of(); }
                        @Override public boolean isAmbientOcclusion() { return false; }
                        @Override public boolean isGui3d() { return false; }
                        @Override public boolean isBuiltInRenderer() { return false; }
                        @Override public TextureAtlasSprite getParticleTexture() { return null; }
                        @Override public ItemCameraTransforms getItemCameraTransforms() { return ItemCameraTransforms.DEFAULT; }
                        @Override public VertexFormat getFormat() { return null; }
                        @Override public IBakedModel handleItemState(ItemStack stack) { return this; }
                    }

                    public static class SampleModel implements IModel {
                        @Override public java.util.Collection<ResourceLocation> getDependencies() { return ImmutableList.of(); }
                        @Override public java.util.Collection<ResourceLocation> getTextures() { return ImmutableList.of(); }
                        @Override public IFlexibleBakedModel bake(IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> getter) {
                            state.apply(Optional.<IModelPart>absent());
                            return new SmartPalette();
                        }
                        @Override public IModelState getDefaultState() { return null; }
                    }

                    public static void checkHelpers(Entity e, GuiScreen scr, TextureManager tm, ItemStack st, IModelState ms) {
                        boolean boss = e instanceof IBossDisplayData;
                        tm.mapTextureObjects.clear();
                        scr.drawGradientRect(0, 0, 1, 1, 0, 0);
                        st.getSubCompound("k", false);
                        ms.apply(Optional.<IModelPart>absent());
                        IPerspectiveAwareModel.MapWrapper.handlePerspective(null, null, null);
                        new UnpackedBakedQuad.Builder(null).build();
                        EntityRegistry.registerModEntity(SampleMob.class, "sample_mob", 0, null, 64, 3, true);
                    }
                }
            """.trimIndent())

            Files.writeString(pkg.resolve("TestTransformer.java"), """
                package com.example.mod;
                import net.minecraft.launchwrapper.IClassTransformer;
                import org.objectweb.asm.ClassWriter;
                public class TestTransformer implements IClassTransformer {
                    @Override public byte[] transform(String name, String transformedName, byte[] bytes) {
                        boolean obf = "ayl".equals(name) || "net.minecraft.client.gui.inventory.GuiContainer".equals(name);
                        String w = obf ? "bfd" : "net.minecraft.client.renderer.WorldRenderer";
                        String m = obf ? "a" : "renderItemOverlayIntoGUI";
                        String d = obf ? "(Lavn;Lzx;IILjava/lang/String;)V" : "(Lnet/minecraft/client/gui/FontRenderer;Lnet/minecraft/item/ItemStack;IILjava/lang/String;)V";
                        String[] arr = { "func_70639_aQ", "getLivingSound" };
                        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                        return cw.toByteArray();
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val srcCp = realSourceClasspath()
            if (srcCp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", srcCp)
            val gradleRes = Forge189To1122GradleBuildPass().apply(dir)
            assertTrue(gradleRes.errors.isEmpty(), gradleRes.errors.toString())
            val asmRes = Forge189To1122AsmRemapPass().apply(dir)
            assertTrue(asmRes.errors.isEmpty(), asmRes.errors.toString())
            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())

            val sample = Files.readString(pkg.resolve("Tier2Sample.java"))
            assertTrue("getTabIconItem__modporter189" in sample)
            assertTrue("LegacyItemStacks.fromItem" in sample)
            assertTrue("LegacyPotions.register(this, loc)" in sample)
            assertTrue("MobEffects.POISON" in sample)
            assertTrue("isUsableByPlayer(" in sample)
            assertTrue(sample.split("public boolean isUseableByPlayer(").size == 2, "Duplicate isUseableByPlayer generated")
            assertTrue("getRegistryName__modporterLegacy" in sample)
            assertTrue("canFit(int a0, int a1)" in sample)
            assertTrue("getRemainingItems__modporter189" in sample)
            assertTrue("LegacyItemStacks.toNonNullList" in sample)
            assertTrue("super((net.minecraft.util.ResourceLocation) null" in sample)
            assertTrue("setSwingingArms(" in sample)
            assertTrue("getDeathSound__modporter189" in sample)
            assertTrue("LegacySounds.playEntitySound" in sample)
            assertTrue("LegacyDataWatcher.addObject" in sample)
            assertTrue("LegacyEntities.isBoss(" in sample)
            assertTrue("LegacyModels.itemOverrides" in sample)
            assertTrue("getQuads(" in sample)
            assertTrue("LegacyItemStacks.getSubCompound" in sample)
            assertTrue("LegacyModels.applyState" in sample)
            assertTrue("java.util.function.Function" in sample)
            assertTrue("PerspectiveMapWrapper.handlePerspective" in sample)
            assertTrue("LegacyGameRegistry.qualify" in sample)
            assertTrue("setItemStackToSlot(net.minecraft.inventory.EntityEquipmentSlot" in sample)
            assertTrue("getArmorInventoryList()" in sample)
            assertTrue("move(net.minecraft.entity.MoverType" in sample)
            assertTrue("public boolean isEmpty()" in sample)
            assertTrue("getItemStackDisplayName__modporter189" in sample)
            assertTrue("LegacyModels.buildQuad(" in sample)
            assertTrue("LegacyEntities.aiSit(this)" in sample)

            val transformer = Files.readString(pkg.resolve("TestTransformer.java"))
            assertTrue("\"bmg\"" in transformer)
            assertTrue("\"buk\"" in transformer)
            assertTrue("net.minecraft.client.renderer.BufferBuilder" in transformer)
            assertTrue("Lbip;Laip;" in transformer)
            assertTrue("func_184639_G" in transformer)
            assertTrue("getAmbientSound" in transformer)
            assertTrue("COMPUTE_FRAMES" in transformer)
            assertTrue("getCommonSuperClass" in transformer)
            assertFalse("Class.forName" in transformer)

            val buildGradle = Files.readString(dir.resolve("build.gradle"))
            assertTrue("'FMLAT': 'modporter_at.cfg'" in buildGradle || "\"FMLAT\": \"modporter_at.cfg\"" in buildGradle)
            assertTrue("14.23.5.2860" in buildGradle)
            assertFalse("11.15.1." in buildGradle)

            val atCfg = Files.readString(dir.resolve("src/main/resources/META-INF/modporter_at.cfg"))
            assertTrue("field_73735_i" in atCfg)
            assertTrue("field_110585_a" in atCfg)
            assertTrue("func_73733_a" in atCfg)
            assertTrue("field_187233_b" in atCfg)
            assertTrue("field_70911_d" in atCfg)

            val compatDir = pkg.resolve("modporter1122")
            assertTrue(Files.isDirectory(compatDir))
            assertTrue(Files.isRegularFile(compatDir.resolve("LegacyModels.java")))
            Files.walk(compatDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { f ->
                    val txt = Files.readString(f)
                    assertFalse("java.lang.reflect" in txt, "Reflection found in $f")
                    assertFalse("Class.forName" in txt, "Class.forName found in $f")
                    assertFalse("ReflectionHelper" in txt, "ReflectionHelper found in $f")
                    assertFalse("unreflect" in txt, "unreflect found in $f")
                }
            }
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            dir.toFile().deleteRecursively()
        }
    }
}
