package com.modporter.rules.forge189to1122

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import javax.tools.ToolProvider
import kotlin.io.path.createTempDirectory
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Forge189To1122TypedApiPassTest {
    @Test
    fun planningIndexHonorsEqualStatementsAndDiscardsCachedPositionsBeforeWrites() {
        val block = com.github.javaparser.StaticJavaParser.parseBlock("{ work(); other(); work(); }")
        val statements = Forge189TypedEngine.PlanningStatements(block.statements)
        block.setStatements(statements)
        val duplicate = statements[2]
        statements.start()
        assertTrue(statements.indexOf(duplicate) == 0)
        assertTrue(statements.indexOf(duplicate) == 0)
        statements.finish()
        statements.removeAt(0)
        assertTrue(statements.indexOf(duplicate) == 1)
    }

    @Test
    fun onlyBodyReferencesCanBeShadowedByParameters() {
        val type = com.github.javaparser.StaticJavaParser.parse("""
            class Example {
                @Marker(VALUE) Example(int VALUE) { use(VALUE); }
                @Marker(VALUE) void f(int VALUE) {
                    use(VALUE);
                    class Nested { void g() { use(VALUE); } }
                    Runnable task = () -> use(VALUE);
                }
            }
        """.trimIndent())
        val bindings = Forge189TypedEngine.LocalBindings()
        val refs = type.findAll(com.github.javaparser.ast.expr.NameExpr::class.java)
            .filter { it.nameAsString == "VALUE" }.sortedBy { it.range.get().begin }
        org.junit.jupiter.api.Assertions.assertEquals(
            listOf(false, true, false, true, false, true), refs.map { bindings.contains(it) })
    }

    private fun sdkRoot(): Path? = System.getenv("MODPORTER_FORGE1122_SDK")
        ?.takeIf { it.isNotBlank() }?.let { Path.of(it) }

    private fun realSdkPair(): Pair<Path, Path>? {
        val root = sdkRoot() ?: return null
        val src = root.resolve("source/forge-1.8.9-11.15.1.2318-named.jar")
        val tgt = root.resolve("target/forge-1.12.2-14.23.5.2860-named.jar")
        return if (Files.isRegularFile(src) && Files.isRegularFile(tgt)) src to tgt else null
    }

    private fun realSourceClasspath(): String {
        val libsDir = sdkRoot()?.resolve("source-libs") ?: return ""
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
            assertTrue("LegacyBiomes.getBiomeId(" in ported)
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
                import net.minecraft.client.renderer.texture.IIconCreator;
                import net.minecraft.client.renderer.texture.TextureManager;
                import net.minecraft.client.renderer.texture.TextureMap;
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
                import net.minecraft.stats.AchievementList;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.ResourceLocation;
                import net.minecraft.util.text.ITextComponent;
                import net.minecraft.world.World;
                import net.minecraftforge.client.model.IFlexibleBakedModel;
                import net.minecraftforge.client.model.IModel;
                import net.minecraftforge.client.model.IModelPart;
                import net.minecraftforge.client.model.IModelState;
                import net.minecraftforge.client.model.IPerspectiveAwareModel;
                import net.minecraftforge.client.model.IRetexturableModel;
                import net.minecraftforge.client.model.ISmartItemModel;
                import net.minecraftforge.client.model.pipeline.UnpackedBakedQuad;
                import net.minecraftforge.common.ForgeHooks;
                import net.minecraftforge.event.entity.player.PlayerUseItemEvent;
                import net.minecraftforge.oredict.ShapedOreRecipe;
                import net.minecraftforge.fml.common.event.FMLMissingMappingsEvent;
                import net.minecraftforge.fml.common.registry.EntityRegistry;
                import net.minecraftforge.fml.common.registry.GameRegistry;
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

                    public static void checkHelpers(Entity e, GuiScreen scr, TextureManager tm, ItemStack st, IModelState ms, IModel model, EntityPlayer ep, PlayerUseItemEvent.Start useEv, FMLMissingMappingsEvent mmEv) {
                        boolean boss = e instanceof IBossDisplayData;
                        tm.mapTextureObjects.clear();
                        scr.drawGradientRect(0, 0, 1, 1, 0, 0);
                        st.getSubCompound("k", false);
                        ms.apply(Optional.<IModelPart>absent());
                        IPerspectiveAwareModel.MapWrapper.handlePerspective(null, null, null);
                        new UnpackedBakedQuad.Builder(null).build();
                        if (model instanceof IRetexturableModel) {
                            ((IRetexturableModel) model).retexture(null);
                        }
                        useEv.duration -= 5;
                        useEv.item.getItem();
                        ep.triggerAchievement(AchievementList.overkill);
                        if (mmEv.get().isEmpty() && mmEv.get().get(0).type == GameRegistry.Type.ITEM) {}
                        IIconCreator iconCreator = new IIconCreator() {
                            @Override public void registerSprites(TextureMap tmIn) {}
                        };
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
            assertTrue("ITextureMapPopulator" in sample)
            assertTrue("LivingEntityUseItemEvent.Start" in sample)
            assertTrue("setDuration(useEv.getDuration() - (5))" in sample)
            assertTrue("useEv.getItem()" in sample)
            assertTrue("LegacyAchievementList.overkill" in sample)
            assertTrue("LegacyMissingMappingsEvent" in sample)
            assertTrue("LegacyGameRegistry.Type.ITEM" in sample)
            assertFalse("IRetexturableModel" in sample)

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

    @Test
    fun `migrates tier3 pass2 interact, inventory, combat, model, arrow and dispenser apis without reflection`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-tier3-pass2")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("Pass2Sample.java"), """
                package com.example.mod;
                import net.minecraft.block.Block;
                import net.minecraft.block.BlockDispenser;
                import net.minecraft.client.model.ModelBiped;
                import net.minecraft.dispenser.IBlockSource;
                import net.minecraft.enchantment.Enchantment;
                import net.minecraft.enchantment.EnchantmentData;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.EntityLivingBase;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.entity.player.InventoryPlayer;
                import net.minecraft.entity.projectile.EntityArrow;
                import net.minecraft.init.Items;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemArmor;
                import net.minecraft.item.ItemStack;
                import net.minecraft.stats.StatList;
                import net.minecraft.util.BlockPos;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.Vec3;
                import net.minecraft.world.World;
                import net.minecraftforge.common.util.EnumHelper;
                import net.minecraftforge.event.entity.living.LivingAttackEvent;
                import net.minecraftforge.event.entity.living.LivingHurtEvent;
                import net.minecraftforge.event.entity.player.ArrowNockEvent;
                import net.minecraftforge.event.entity.player.EntityInteractEvent;
                import net.minecraftforge.event.entity.player.PlayerInteractEvent;
                import net.minecraftforge.fml.common.eventhandler.Event;

                public class Pass2Sample extends InventoryPlayer {
                    public Pass2Sample(EntityPlayer player, InventoryPlayer other) {
                        super(player);
                        this.mainInventory = new ItemStack[other.mainInventory.length];
                        ItemArmor.ArmorMaterial mat = EnumHelper.addArmorMaterial("test", "", 25, new int[]{3, 7, 5, 3}, 15);
                    }

                    @Override
                    public boolean hasItem(Item item) {
                        return super.hasItem(item);
                    }

                    @Override
                    public boolean consumeInventoryItem(Item item) {
                        return super.consumeInventoryItem(item);
                    }

                    @Override
                    public void setCurrentItem(Item item, int meta, boolean match, boolean creative) {
                        super.setCurrentItem(item, meta, match, creative);
                    }

                    @Override
                    public float getStrVsBlock(Block block) {
                        return super.getStrVsBlock(block);
                    }

                    public boolean interactMatches(PlayerInteractEvent event, PlayerInteractEvent.Action action) {
                        return event.action == PlayerInteractEvent.Action.RIGHT_CLICK_BLOCK || event.action == action;
                    }

                    public void testApis(
                        EntityPlayer player,
                        EntityLivingBase living,
                        Entity target,
                        World world,
                        BlockPos pos,
                        EnumFacing face,
                        Vec3 localPos,
                        PlayerInteractEvent interact,
                        ArrowNockEvent nock,
                        LivingHurtEvent hurt,
                        LivingAttackEvent attack,
                        ModelBiped model,
                        EntityArrow arrow,
                        IBlockSource dispenser,
                        ItemStack stack,
                        Enchantment ench
                    ) {
                        PlayerInteractEvent copy = new PlayerInteractEvent(player, interact.action, pos, face, interact.world, interact.localPos);
                        copy.useItem = interact.useItem;
                        copy.useBlock = Event.Result.DENY;
                        EntityInteractEvent entEv = new EntityInteractEvent(player, target);
                        ItemStack held = player.getCurrentEquippedItem();
                        player.destroyCurrentEquippedItem();
                        boolean using = player.isUsingItem();
                        ItemStack inUse = player.getItemInUse();
                        int dur = player.getItemInUseDuration();
                        player.clearItemInUse();
                        ItemStack slot3 = living.getEquipmentInSlot(3);
                        boolean hit = target.interactFirst(player);
                        ItemStack used = stack.useItemRightClick(world, player);
                        Object attrs = stack.getAttributeModifiers();
                        ItemStack book = Items.enchanted_book.getEnchantedItemStack(new EnchantmentData(ench, 1));
                        Enchantment byId = Enchantment.getEnchantmentById(1);
                        nock.result = held;
                        ItemStack nockRes = nock.result;
                        nock.setCanceled(true);
                        hurt.ammount = attack.ammount + 1.0F;
                        model.heldItemLeft = 1;
                        model.heldItemRight = model.heldItemLeft;
                        arrow.canBePickedUp = 1;
                        int pu = arrow.canBePickedUp;
                        world.markBlockForUpdate(pos);
                        EnumFacing dFace = BlockDispenser.getFacing(dispenser.getBlockMetadata());
                        player.addStat(StatList.damageDealtStat, 1);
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

            val ported = Files.readString(pkg.resolve("Pass2Sample.java"))
            assertTrue("LegacyInventory.resizeMain(this, other.mainInventory.size())" in ported, ported)
            assertTrue("EnumHelper.addArmorMaterial(\"test\", \"\", 25, new int[] { 3, 7, 5, 3 }, 15, net.minecraft.init.SoundEvents.ITEM_ARMOR_EQUIP_GENERIC, 0.0F)" in ported || "SoundEvents.ITEM_ARMOR_EQUIP_GENERIC" in ported, ported)
            assertTrue("LegacyInventory.hasItem(this, item)" in ported, ported)
            assertTrue("LegacyInventory.consumeInventoryItem(this, item)" in ported, ported)
            assertTrue("LegacyInventory.setCurrentItem(this, item, meta, match, creative)" in ported, ported)
            assertTrue("public float getDestroySpeed(" in ported && "super.getDestroySpeed(com.modporter1122.LegacyWorlds.defaultStateOrAir(block))" in ported, ported)
            assertTrue("LegacyPlayerInteract.Action" in ported, ported)
            assertTrue("LegacyPlayerInteract.getAction(event) == LegacyPlayerInteract.Action.RIGHT_CLICK_BLOCK" in ported || "LegacyPlayerInteract.Action.RIGHT_CLICK_BLOCK" in ported, ported)
            assertTrue("LegacyPlayerInteract.create(player, LegacyPlayerInteract.getAction(interact), pos, face, interact.getWorld(), LegacyPlayerInteract.getLocalPos(interact))" in ported || "LegacyPlayerInteract.create(" in ported, ported)
            assertTrue("LegacyPlayerInteract.setUseItem(copy, com.modporter1122.LegacyPlayerInteract.getUseItem(interact))" in ported, ported)
            assertTrue("LegacyPlayerInteract.setUseBlock(copy, Event.Result.DENY)" in ported, ported)
            assertTrue("new PlayerInteractEvent.EntityInteract(player, net.minecraft.util.EnumHand.MAIN_HAND, target)" in ported || "PlayerInteractEvent.EntityInteract" in ported, ported)
            assertTrue("player.getHeldItemMainhand()" in ported, ported)
            assertTrue("player.setHeldItem(net.minecraft.util.EnumHand.MAIN_HAND, net.minecraft.item.ItemStack.EMPTY)" in ported, ported)
            assertTrue("player.isHandActive()" in ported, ported)
            assertTrue("player.getActiveItemStack()" in ported, ported)
            assertTrue("player.getItemInUseMaxCount()" in ported, ported)
            assertTrue("player.resetActiveHand()" in ported, ported)
            assertTrue("living.getItemStackFromSlot(" in ported && "LegacyEntities.equipmentSlot(3)" in ported, ported)
            assertTrue("target.processInitialInteract(player, net.minecraft.util.EnumHand.MAIN_HAND)" in ported, ported)
            assertTrue("stack.useItemRightClick(world, player, net.minecraft.util.EnumHand.MAIN_HAND).getResult()" in ported, ported)
            assertTrue("stack.getAttributeModifiers(net.minecraft.inventory.EntityEquipmentSlot.MAINHAND)" in ported, ported)
            assertTrue("ItemEnchantedBook.getEnchantedItemStack(" in ported, ported)
            assertTrue("Enchantment.getEnchantmentByID(1)" in ported, ported)
            assertTrue("LegacyPlayerInteract.setArrowNockResult(nock, held)" in ported, ported)
            assertTrue("LegacyPlayerInteract.getArrowNockResult(nock)" in ported, ported)
            assertTrue("LegacyPlayerInteract.setArrowNockCanceled(nock, true)" in ported, ported)
            assertTrue("hurt.setAmount(attack.getAmount() + 1.0F)" in ported, ported)
            assertTrue("model.leftArmPose = " in ported && "LegacyModels.armPoseFromLegacy(1)" in ported, ported)
            assertTrue("model.rightArmPose = " in ported && "LegacyModels.armPoseFromLegacy(com.modporter1122.LegacyModels.legacyFromArmPose(model.leftArmPose))" in ported, ported)
            assertTrue("arrow.pickupStatus = net.minecraft.entity.projectile.EntityArrow.PickupStatus.getByOrdinal(1)" in ported, ported)
            assertTrue("arrow.pickupStatus.ordinal()" in ported, ported)
            assertTrue("LegacyWorlds.markBlockForUpdate(world, pos)" in ported, ported)
            assertTrue("EnumFacing.getFront((com.modporter1122.LegacyWorlds.getBlockMetadata(dispenser)) & 7)" in ported, ported)
            assertTrue("StatList.DAMAGE_DEALT" in ported, ported)

            val compatDir = dir.resolve("src/main/java/com/modporter1122")
            assertTrue(Files.isRegularFile(compatDir.resolve("LegacyPlayerInteract.java")))
            assertTrue(Files.isRegularFile(compatDir.resolve("LegacyWorlds.java")))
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
    fun `migrates tier3 phase4 blocks, items, armor, commands, enchants, arrows, models and root ATs without reflection`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-tier3-phase4")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val resDir = dir.resolve("src/main/resources")
            Files.createDirectories(resDir)
            Files.writeString(resDir.resolve("custom_at.cfg"),
                "public net.minecraft.entity.projectile.EntityArrow field_145791_d # xTile\n" +
                "public net.minecraft.entity.projectile.EntityArrow field_145789_f # zTile\n" +
                "public net.minecraft.stats.AchievementList field_75999_a # removedClass\n" +
                "public net.minecraft.client.renderer.block.model.ModelBakery func_177578_a(Lnet/minecraft/client/renderer/block/model/ModelBlock;Lnet/minecraft/client/renderer/block/model/ModelRotation;Z)Lnet/minecraft/client/renderer/block/model/IBakedModel;\n")

            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("Phase4Sample.java"), """
                package com.example.mod;
                import com.google.common.collect.HashMultimap;
                import com.google.common.collect.Multimap;
                import java.io.IOException;
                import java.util.Collections;
                import java.util.List;
                import net.minecraft.block.Block;
                import net.minecraft.block.material.Material;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.client.model.ModelBiped;
                import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
                import net.minecraft.client.renderer.block.model.ModelBlock;
                import net.minecraft.client.renderer.entity.RenderItem;
                import net.minecraft.client.renderer.entity.RenderPlayer;
                import net.minecraft.client.renderer.entity.layers.LayerArmorBase;
                import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
                import net.minecraft.client.renderer.vertex.VertexFormat;
                import net.minecraft.client.resources.model.IBakedModel;
                import net.minecraft.command.CommandBase;
                import net.minecraft.command.CommandException;
                import net.minecraft.command.ICommandSender;
                import net.minecraft.command.PlayerNotFoundException;
                import net.minecraft.creativetab.CreativeTabs;
                import net.minecraft.enchantment.Enchantment;
                import net.minecraft.enchantment.EnumEnchantmentType;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.EntityLivingBase;
                import net.minecraft.entity.monster.EntitySkeleton;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.entity.player.EntityPlayerMP;
                import net.minecraft.entity.projectile.EntityArrow;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemArmor;
                import net.minecraft.item.ItemStack;
                import net.minecraft.nbt.NBTTagCompound;
                import net.minecraft.server.management.ItemInWorldManager;
                import net.minecraft.tileentity.TileEntity;
                import net.minecraft.util.AxisAlignedBB;
                import net.minecraft.util.BlockPos;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.MovingObjectPosition;
                import net.minecraft.util.ResourceLocation;
                import net.minecraft.world.World;
                import net.minecraftforge.client.ForgeHooksClient;
                import net.minecraftforge.client.model.IFlexibleBakedModel;
                import net.minecraftforge.client.model.IModel;
                import net.minecraftforge.client.model.ModelLoader;
                import net.minecraftforge.client.model.animation.Animation;

                public class Phase4Sample {
                    public static class MyTile extends TileEntity {
                        @Override
                        public void writeToNBT(NBTTagCompound tag) {
                            super.writeToNBT(tag);
                        }
                        @Override
                        public net.minecraft.network.Packet getDescriptionPacket() {
                            return null;
                        }
                    }

                    public static class MyTesr extends TileEntitySpecialRenderer<MyTile> {
                        @Override
                        public void renderTileEntityAt(MyTile te, double x, double y, double z, float pt, int dmg) {}
                    }

                    public static class MyBlock extends Block {
                        public MyBlock() { super(Material.wood); }
                        @Override
                        public int getRenderType() { return 3; }
                        @Override
                        public boolean isOpaqueCube() { return false; }
                        @Override
                        public boolean isFullCube() { return false; }
                        @Override
                        public void getSubBlocks(Item item, CreativeTabs tab, List<ItemStack> list) {}
                        @Override
                        public AxisAlignedBB getSelectedBoundingBox(World w, BlockPos p) { return getCollisionBoundingBox(w, p, null); }
                        @Override
                        public AxisAlignedBB getCollisionBoundingBox(World w, BlockPos p, IBlockState s) { return super.getCollisionBoundingBox(w, p, s); }
                    }

                    public static class MyCommand extends CommandBase {
                        @Override
                        public String getCommandName() { return "test"; }
                        @Override
                        public String getCommandUsage(ICommandSender s) { return "/test"; }
                        @Override
                        public boolean canCommandSenderUseCommand(ICommandSender s) { return true; }
                        @Override
                        public List<String> addTabCompletionOptions(ICommandSender s, String[] a, BlockPos p) { return Collections.emptyList(); }
                        @Override
                        public void processCommand(ICommandSender s, String[] a) throws CommandException {
                            if (a.length == 0) throw new PlayerNotFoundException();
                            EntityPlayerMP p = getPlayer(s, a[0]);
                        }
                    }

                    public static class MyEnch extends Enchantment {
                        public MyEnch() {
                            super(90, new ResourceLocation("example:test"), 5, EnumEnchantmentType.ALL);
                            addToBookList(this);
                        }
                    }

                    public static class MyArrow extends EntityArrow {
                        public MyArrow(World w, EntityLivingBase e, float f) { super(w, e, f); }
                        public MyArrow(World w, EntityLivingBase a, EntityLivingBase b, float f, float g) { super(w, a, b, f, g); }
                    }

                    public static class MyArmor extends ItemArmor {
                        public MyArmor(ArmorMaterial m) { super(m, 1, 0); }
                        @Override
                        public Multimap getAttributeModifiers(ItemStack s) { return HashMultimap.create(); }
                        @Override
                        public boolean canHarvestBlock(Block b) { return false; }
                        @Override
                        public String getArmorTexture(ItemStack s, Entity e, int slot, String type) { return "a"; }
                        @Override
                        public ModelBiped getArmorModel(EntityLivingBase e, ItemStack s, int slot) { return null; }
                        @Override
                        public boolean onItemUseFirst(ItemStack s, EntityPlayer p, World w, BlockPos pos, EnumFacing f, float x, float y, float z) { return true; }
                        @Override
                        public boolean doesSneakBypassUse(World w, BlockPos pos, EntityPlayer p) { return true; }
                    }

                    public void testCalls(
                        Block block, World world, BlockPos pos, EntityPlayerMP player, EnumFacing face,
                        MovingObjectPosition mop, Item item, ItemStack stack, Item.ToolMaterial mat,
                        ModelLoader loader, ResourceLocation loc, IBakedModel baked, VertexFormat fmt,
                        RenderItem renderItem, LayerArmorBase armorLayer, EntitySkeleton skeleton,
                        ItemInWorldManager imgr
                    ) throws IOException {
                        if (mop.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK && !block.isAir(world, pos)) {
                            ItemStack pick = block.getPickBlock(mop, world, pos, player);
                        }
                        int rt = block.getRenderType();
                        boolean sameMat = mat == Item.ToolMaterial.EMERALD;
                        boolean eq = stack.getIsItemStackEqual(stack);
                        boolean ok1 = item.onItemUseFirst(stack, player, world, pos, face, 0, 0, 0);
                        boolean ok2 = item.doesSneakBypassUse(world, pos, player);
                        boolean ok3 = item.isValidArmor(stack, 0, player);
                        boolean ok4 = stack.onItemUse(player, world, pos, face, 0, 0, 0);
                        boolean eat = player.isEating();
                        player.setEating(false);
                        int skType = skeleton.getSkeletonType();
                        boolean moved = player.playerNetServerHandler.hasMoved;
                        boolean act = imgr.activateBlockOrUseItem(player, world, stack, pos, face, 0, 0, 0);
                        ModelLoader.addVariantName(item, "a", "b");
                        IModel mod = loader.getModel(loc);
                        IBakedModel wrapped = new IFlexibleBakedModel.Wrapper(baked, fmt);
                        Animation.INSTANCE.loadVanillaAnimation(loc);
                        ModelBlock mb = new ModelBlock(null, Collections.emptyList(), Collections.emptyMap(), false, false, ItemCameraTransforms.DEFAULT);
                        renderItem.renderItemModelForEntity(stack, player, ItemCameraTransforms.TransformType.FIRST_PERSON);
                        ModelBiped am = ForgeHooksClient.getArmorModel(player, stack, 1, (ModelBiped) armorLayer.getArmorModel(1));
                        Object tp = ItemCameraTransforms.DEFAULT.thirdPerson.scale;
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val srcCp = realSourceClasspath()
            if (srcCp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", srcCp)
            val gradleRes = Forge189To1122GradleBuildPass().apply(dir)
            assertTrue(gradleRes.errors.isEmpty(), gradleRes.errors.toString())
            val resPassRes = Forge189To1122ResourcePass().apply(dir)
            assertTrue(resPassRes.errors.isEmpty(), resPassRes.errors.toString())
            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())

            val ported = Files.readString(pkg.resolve("Phase4Sample.java"))
            assertTrue("public net.minecraft.nbt.NBTTagCompound writeToNBT(" in ported, ported)
            assertTrue("getUpdatePacket()" in ported, ported)
            assertTrue("public void render(MyTile a0" in ported, ported)
            assertTrue("EnumBlockRenderType getRenderType(" in ported, ported)
            assertTrue("LegacyWorlds.enumRenderType(" in ported, ported)
            assertTrue("isOpaqueCube(net.minecraft.block.state.IBlockState" in ported, ported)
            assertTrue("isFullCube(net.minecraft.block.state.IBlockState" in ported, ported)
            assertTrue("getSubBlocks(net.minecraft.creativetab.CreativeTabs" in ported, ported)
            assertTrue("getSelectedBoundingBox(net.minecraft.block.state.IBlockState" in ported, ported)
            assertTrue("LegacyWorlds.localSpaceBox(" in ported && "LegacyWorlds.worldSpaceBox(" in ported, ported)
            assertTrue("public void execute(" in ported && "checkPermission(" in ported && "getTabCompletions(" in ported, ported)
            assertTrue("PlayerNotFoundException(\"commands.generic.player.notFound\")" in ported, ported)
            assertTrue("CommandBase.getPlayer(net.minecraftforge.fml.common.FMLCommonHandler.instance().getMinecraftServerInstance()" in ported, ported)
            assertTrue("LegacyEnchantments.rarityFromWeight(" in ported && "LegacyEnchantments.register(this" in ported, ported)
            assertTrue("LegacyEnchantments.addToBookList(this)" in ported, ported)
            assertTrue("LegacyEntities.initArrow(this" in ported && "LegacyEntities.initAimedArrow(this" in ported, ported)
            assertTrue("getArrowStack()" in ported, ported)
            assertTrue("LegacyItemStacks.armorSlotFromIndex(" in ported, ported)
            assertTrue("getArmorTexture(net.minecraft.item.ItemStack" in ported, ported)
            assertTrue("getArmorModel(net.minecraft.entity.EntityLivingBase" in ported, ported)
            assertTrue("RayTraceResult.Type.BLOCK" in ported, ported)
            assertTrue("block.isAir(world.getBlockState(pos), world, pos)" in ported, ported)
            assertTrue("block.getPickBlock(world.getBlockState(pos), mop, world, pos, player)" in ported, ported)
            assertTrue("LegacyWorlds.legacyRenderType(block.getDefaultState().getRenderType())" in ported, ported)
            assertTrue("Item.ToolMaterial.DIAMOND" in ported, ported)
            assertTrue("LegacyItemStacks.areItemStacksEqual(" in ported, ported)
            assertTrue("LegacyEntities.isEating(player)" in ported && "LegacyEntities.setEating(player, false)" in ported, ported)
            assertTrue("LegacyEntities.getSkeletonType(skeleton)" in ported, ported)
            assertTrue("processRightClickBlock(player, world, stack, net.minecraft.util.EnumHand.MAIN_HAND, pos, face, 0, 0, 0)" in ported, ported)
            assertTrue("LegacyModels.addVariantName(item, \"a\", \"b\")" in ported, ported)
            assertTrue("LegacyModels.getModel(loc)" in ported, ported)
            assertTrue("ModelBlockAnimation.loadVanillaAnimation(" in ported, ported)
            assertTrue("Collections.<net.minecraft.client.renderer.block.model.ItemOverride>emptyList()" in ported, ported)
            assertTrue("LegacyModels.renderItemForEntity(" in ported, ported)
            assertTrue("TransformType.FIRST_PERSON_RIGHT_HAND" in ported, ported)
            assertTrue("thirdperson_right.scale" in ported, ported)
            assertTrue("armorLayer.getModelFromSlot(" in ported, ported)

            val mergedAt = Files.readString(resDir.resolve("META-INF/modporter_at.cfg"))
            assertTrue("field_145791_d" in mergedAt, mergedAt)
            assertTrue("field_145789_f" in mergedAt, mergedAt)
            assertTrue("net.minecraft.client.renderer.block.model.ModelBakery" in mergedAt, mergedAt)
            assertFalse("AchievementList" in mergedAt, mergedAt)

            val compatDir = dir.resolve("src/main/java/com/modporter1122")
            assertTrue(Files.isRegularFile(compatDir.resolve("LegacyEnchantments.java")))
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
    fun `migrates inventory size recursion arraycopy nonnull returns and enchantment list access`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-phase6")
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
                import net.minecraftforge.fml.common.Mod;
                @Mod(modid = "example", version = "1.0")
                public class ExampleMod {}
            """.trimIndent())
            Files.writeString(pkg.resolve("Phase6Sample.java"), """
                package com.example.mod;
                import java.lang.reflect.Field;
                import net.minecraft.enchantment.Enchantment;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.entity.player.InventoryPlayer;
                import net.minecraft.item.ItemStack;
                public class Phase6Sample extends InventoryPlayer {
                    private ItemStack[] extra = new ItemStack[4];
                    public Phase6Sample(EntityPlayer player) {
                        super(player);
                    }
                    public void expand() {
                        ItemStack[] temp = new ItemStack[mainInventory.length + 1];
                        System.arraycopy(mainInventory, 0, temp, 0, mainInventory.length);
                    }
                    @Override
                    public int getSizeInventory() {
                        return this.mainInventory.length + this.armorInventory.length;
                    }
                    @Override
                    public ItemStack getStackInSlot(int index) {
                        if (index >= 100) {
                            return extra[index - 100];
                        }
                        return super.getStackInSlot(index);
                    }
                    public static int maxEnchantCount() throws Exception {
                        Field f = Enchantment.class.getDeclaredFields()[0];
                        f.setAccessible(true);
                        return ((Enchantment[]) f.get(null)).length;
                    }
                    public static Class<?> unwrapArg(Object arg) {
                        return com.google.common.primitives.Primitives.unwrap(arg.getClass());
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

            val ported = Files.readString(pkg.resolve("Phase6Sample.java"))
            assertTrue("return super.getSizeInventory();" in ported, ported)
            assertTrue("LegacyItemStacks.toArray(mainInventory)" in ported, ported)
            assertTrue("LegacyItemStacks.nonNull(extra[index - 100])" in ported, ported)
            assertTrue("return super.getStackInSlot(index);" in ported, ported)
            assertTrue("LegacyEnchantments.enchantmentsList()" in ported && ".length" in ported, ported)
            assertTrue("LegacyTypes.unwrapClass(arg.getClass())" in ported, ported)

            val enchCompat = dir.resolve("src/main/java/com/example/mod/modporter1122/LegacyEnchantments.java")
            assertTrue(Files.isRegularFile(enchCompat))
            assertTrue("enchantmentsList()" in Files.readString(enchCompat))
            val typesCompat = dir.resolve("src/main/java/com/example/mod/modporter1122/LegacyTypes.java")
            assertTrue(Files.isRegularFile(typesCompat))
            assertTrue("getSuperclass().isEnum()" in Files.readString(typesCompat))
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `promotes init-phase item model and variant registration to ModelRegistryEvent without reflection`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-phase8")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("ClientProxy.java"), """
                package com.example.mod;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.renderer.ItemMeshDefinition;
                import net.minecraft.client.renderer.ItemModelMesher;
                import net.minecraft.client.resources.model.ModelBakery;
                import net.minecraft.client.resources.model.ModelResourceLocation;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemStack;
                public class ClientProxy {
                    private Object cachedModels;
                    public Object models() {
                        if (this.cachedModels == null) {
                            this.cachedModels = Minecraft.getMinecraft().getRenderItem().getItemModelMesher().getModelManager();
                        }
                        return this.cachedModels;
                    }
                    public void registerItemRenderers() {
                        Item item = new Item();
                        ModelBakery.addVariantName(item);
                        ModelBakery.addVariantName(item, "example:a", "example:b");
                        ItemModelMesher mesher = Minecraft.getMinecraft().getRenderItem().getItemModelMesher();
                        mesher.register(item, 0, new ModelResourceLocation("example:a", "inventory"));
                        mesher.register(item, new ItemMeshDefinition() {
                            @Override
                            public ModelResourceLocation getModelLocation(ItemStack stack) {
                                return new ModelResourceLocation("example:a", "inventory");
                            }
                        });
                        Minecraft.getMinecraft().getRenderManager().entityRenderMap.put(
                            net.minecraft.entity.Entity.class,
                            new net.minecraft.client.renderer.entity.RenderSnowball(
                                Minecraft.getMinecraft().getRenderManager(),
                                item,
                                Minecraft.getMinecraft().getRenderItem()
                            )
                        );
                    }
                }
            """.trimIndent())
            Files.writeString(pkg.resolve("ExampleMod.java"), """
                package com.example.mod;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.fml.common.Optional.Interface;
                import net.minecraftforge.fml.common.Optional.Method;
                import net.minecraftforge.fml.common.event.FMLInitializationEvent;
                import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
                @Mod(modid = "example", version = "1.0")
                @Interface(modid = "SomeMod", iface = "java.lang.Runnable")
                public class ExampleMod implements Runnable {
                    public static ClientProxy proxy = new ClientProxy();
                    @Mod.EventHandler
                    public void preInit(FMLPreInitializationEvent event) {
                        boolean loaded = net.minecraftforge.fml.common.Loader.isModLoaded("SomeMod");
                        proxy.toString();
                    }
                    @Mod.EventHandler
                    public void init(FMLInitializationEvent event) {
                        proxy.registerItemRenderers();
                    }
                    @Method(modid = "SomeMod")
                    public void run() {}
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

            val clientProxy = Files.readString(pkg.resolve("ClientProxy.java"))
            assertTrue("LegacyModels.itemModelMesher(" in clientProxy, clientProxy)
            assertTrue("LegacyModels.registerItemModel(" in clientProxy, clientProxy)
            assertFalse(".register(" in clientProxy, clientProxy)
            assertTrue("LegacyModels.registerItemMesh(" in clientProxy, clientProxy)
            assertTrue("LegacyModels.addVariantName(" in clientProxy, clientProxy)
            assertTrue("LegacyModels.onRenderManagerReady(" in clientProxy, clientProxy)
            val query = clientProxy.substringAfter("Object models()").substringBefore("void registerItemRenderers()")
            assertTrue("this.cachedModels =" in query, query)
            assertFalse("onRenderManagerReady(" in query, query)

            val modSrc = Files.readString(pkg.resolve("ExampleMod.java"))
            assertTrue("if (event.getSide().isClient())" in modSrc, modSrc)
            assertTrue("@Interface(modid = \"somemod\", iface = \"java.lang.Runnable\")" in modSrc, modSrc)
            assertTrue("@Method(modid = \"somemod\")" in modSrc, modSrc)
            assertTrue("LegacyModels.onModelRegistry(" in modSrc, modSrc)
            assertTrue("proxy.registerItemRenderers();" in modSrc, modSrc)
            val initSection = modSrc.substringAfter("public void init(")
            assertFalse("proxy.registerItemRenderers();" in initSection, modSrc)

            val modelsCompat = Files.readString(dir.resolve("src/main/java/com/example/mod/modporter1122/LegacyModels.java"))
            assertTrue("ModelBakery.registerItemVariants(item);" in modelsCompat, modelsCompat)
            val regCompat = Files.readString(dir.resolve("src/main/java/com/example/mod/modporter1122/LegacyGameRegistry.java"))
            assertTrue("hasInventoryBlockState(" in regCompat, regCompat)
            assertTrue("public static final class ModelRegistryHandler" in modelsCompat, modelsCompat)
            assertTrue("public static final class RenderManagerReadyHandler" in modelsCompat, modelsCompat)
            assertTrue("public static void onRenderManagerReady(" in modelsCompat, modelsCompat)
            assertTrue("ModelLoader.setCustomMeshDefinition" in modelsCompat, modelsCompat)
            assertTrue("ModelBakery.registerItemVariants" in modelsCompat, modelsCompat)
            assertFalse("java.lang.reflect" in modelsCompat, modelsCompat)
            assertFalse("Class.forName" in modelsCompat, modelsCompat)
            assertFalse("ReflectionHelper" in modelsCompat, modelsCompat)
            assertFalse("ObfuscationReflectionHelper" in modelsCompat, modelsCompat)
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `migrates smart block models, boss status, qualified wildcard types, and isolates compat package from target deps`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-phase9")
        val depDir = createTempDirectory("fg189-dep-compat")
        try {
            val depSrc = depDir.resolve("src/other/dep/modporter1122/LegacyItemStacks.java")
            Files.createDirectories(depSrc.parent)
            Files.writeString(depSrc, "package other.dep.modporter1122; public final class LegacyItemStacks {}", StandardCharsets.UTF_8)
            val depOut = depDir.resolve("out")
            Files.createDirectories(depOut)
            val compiler = ToolProvider.getSystemJavaCompiler()
            val ok = compiler.run(null, null, null, "-d", depOut.toString(), depSrc.toString())
            assertTrue(ok == 0, "External dep compilation failed")
            val depJar = depDir.resolve("external-dep.jar")
            JarOutputStream(Files.newOutputStream(depJar)).use { out ->
                out.putNextEntry(ZipEntry("other/dep/modporter1122/LegacyItemStacks.class"))
                Files.copy(depOut.resolve("other/dep/modporter1122/LegacyItemStacks.class"), out)
                out.closeEntry()
            }

            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("ExampleMod.java"), """
                package com.example.mod;
                import net.minecraftforge.fml.common.Mod;
                @Mod(modid = "example", version = "1.0")
                public class ExampleMod {}
            """.trimIndent())
            Files.writeString(pkg.resolve("BlockModelSample.java"), """
                package com.example.mod;
                import java.util.List;
                import java.util.Map;
                import com.google.common.collect.Maps;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.client.renderer.block.model.BakedQuad;
                import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
                import net.minecraft.client.renderer.texture.TextureAtlasSprite;
                import net.minecraft.client.resources.model.IBakedModel;
                import net.minecraft.client.resources.model.ModelResourceLocation;
                import net.minecraft.entity.EntityLiving;
                import net.minecraft.entity.boss.BossStatus;
                import net.minecraft.entity.boss.IBossDisplayData;
                import net.minecraft.util.EnumFacing;
                import net.minecraftforge.client.model.ISmartBlockModel;
                public class BlockModelSample implements ISmartBlockModel {
                    public static final Map<ModelResourceLocation, Class<? extends net.minecraft.client.resources.model.IBakedModel>> MODELS = Maps.newHashMap();
                    private final IBakedModel base;
                    public BlockModelSample(IBakedModel base) { this.base = base; }
                    @Override public IBakedModel handleBlockState(IBlockState state) { return base; }
                    @Override public List<BakedQuad> getFaceQuads(EnumFacing side) { return null; }
                    @Override public List<BakedQuad> getGeneralQuads() { return null; }
                    @Override public boolean isAmbientOcclusion() { return false; }
                    @Override public boolean isGui3d() { return false; }
                    @Override public boolean isBuiltInRenderer() { return false; }
                    @Override public TextureAtlasSprite getParticleTexture() { return null; }
                    @Override public ItemCameraTransforms getItemCameraTransforms() { return null; }
                    public static void renderBoss(EntityLiving entity) {
                        if (entity instanceof IBossDisplayData) {
                            BossStatus.setBossStatus((IBossDisplayData) entity, true);
                        }
                    }
                }
            """.trimIndent())

            Files.writeString(pkg.resolve("UnimportedWildcardSample.java"), """
                package com.example.mod;
                import java.util.Map;
                import com.google.common.collect.Maps;
                import net.minecraft.client.resources.model.ModelResourceLocation;
                public class UnimportedWildcardSample {
                    public static final Map<ModelResourceLocation, Class<? extends net.minecraft.client.resources.model.IBakedModel>> MODELS = Maps.newHashMap();
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val srcCp = realSourceClasspath()
            if (srcCp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", srcCp)
            System.setProperty("modporter.forge189.targetClasspath", depJar.toString())
            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())

            val ported = Files.readString(pkg.resolve("BlockModelSample.java"))
            val unimportedPorted = Files.readString(pkg.resolve("UnimportedWildcardSample.java"))
            assertFalse("other.dep.modporter1122" in ported, ported)
            assertTrue("SmartBlockModel" in ported, ported)
            assertTrue("ItemCameraTransforms.DEFAULT" in ported, ported)
            assertTrue("ItemOverrideList getOverrides()" in ported, ported)
            assertTrue("ItemOverrideList.NONE" in ported, ported)
            assertTrue(Regex("""\bgetOverrides\s*\(""").findAll(ported).count() == 1, ported)
            assertTrue("LegacyEntities.BossStatus" in ported, ported)
            assertTrue("LegacyEntities.BossMarker" in ported, ported)
            assertTrue("Class<? extends IBakedModel>" in ported, ported)
            assertTrue("Class<? extends net.minecraft.client.renderer.block.model.IBakedModel>" in unimportedPorted, unimportedPorted)
            assertTrue("getQuads(net.minecraft.block.state.IBlockState a0, net.minecraft.util.EnumFacing a1, long a2)" in ported, ported)
            assertTrue("Collections.emptyList()" in ported, ported)

            val ownEntities = dir.resolve("src/main/java/com/example/mod/modporter1122/LegacyEntities.java")
            val ownModels = dir.resolve("src/main/java/com/example/mod/modporter1122/LegacyModels.java")
            assertTrue(Files.isRegularFile(ownEntities))
            assertTrue(Files.isRegularFile(ownModels))
            assertTrue("public static final class BossStatus" in Files.readString(ownEntities))
            assertTrue("public interface SmartBlockModel extends IBakedModel" in Files.readString(ownModels))
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            System.clearProperty("modporter.forge189.targetClasspath")
            dir.toFile().deleteRecursively()
            depDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `migrates nested enum imports, switch labels, particles, blocks, loot hooks, merchants, and launcher helpers cleanly`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-phase10")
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
                import java.lang.reflect.Method;
                import java.util.Random;
                import com.google.common.primitives.Ints;
                import net.minecraft.block.Block;
                import net.minecraft.block.material.Material;
                import net.minecraft.client.particle.EntityFX;
                import net.minecraft.client.multiplayer.PlayerControllerMP;
                import net.minecraft.client.renderer.block.model.BakedQuad;
                import net.minecraft.client.renderer.block.model.ItemCameraTransforms.TransformType;
                import net.minecraft.client.renderer.entity.RenderArrow;
                import net.minecraft.client.renderer.entity.RenderManager;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.EntityCreature;
                import net.minecraft.entity.EntityLivingBase;
                import net.minecraft.entity.IEntityOwnable;
                import net.minecraft.entity.IMerchant;
                import net.minecraft.entity.ai.EntityAIBase;
                import net.minecraft.entity.monster.EntitySlime;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.entity.projectile.EntityArrow;
                import net.minecraft.init.Items;
                import net.minecraft.item.ItemArmor;
                import net.minecraft.item.ItemBlock;
                import net.minecraft.item.ItemStack;
                import net.minecraft.nbt.NBTTagCompound;
                import net.minecraft.util.DamageSource;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.MovingObjectPosition;
                import net.minecraft.util.MovingObjectPosition.MovingObjectType;
                import net.minecraft.util.ResourceLocation;
                import net.minecraft.util.Vec3i;
                import net.minecraft.util.WeightedRandomChestContent;
                import net.minecraft.village.MerchantRecipe;
                import net.minecraft.village.MerchantRecipeList;
                import net.minecraft.world.World;
                import net.minecraft.world.WorldSavedData;
                import net.minecraft.world.gen.structure.StructureBoundingBox;
                import net.minecraftforge.common.ChestGenHooks;
                import net.minecraftforge.event.entity.player.PlayerUseItemEvent;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.fml.common.registry.GameRegistry;
                import net.minecraftforge.fml.relauncher.ReflectionHelper;
                @Mod(modid = "example", version = "1.0")
                public class ExampleMod {
                    public static class CustomItemBlock extends ItemBlock {
                        public CustomItemBlock(Block block, String... variants) { super(block); }
                    }
                    public static class SampleBlock extends Block {
                        public SampleBlock() {
                            super(Material.ROCK);
                            setBlockBounds(0.1F, 0.0F, 0.1F, 0.9F, 0.8F, 0.9F);
                        }
                        @Override public int getMobilityFlag() { return 2; }
                        @Override public void setBlockBoundsBasedOnState(net.minecraft.world.IBlockAccess w, net.minecraft.util.BlockPos p) {}
                    }
                    public static class SampleFx extends EntityFX {
                        public SampleFx(World w, double x, double y, double z) { super(w, x, y, z); }
                        public void tickFx(EntityFX other) {
                            this.setDead();
                            this.moveEntity(0.1D, 0.0D, 0.1D);
                            other.posX = this.posX;
                        }
                        @Override public int getBrightnessForRender(float partial) { return super.getBrightnessForRender(partial); }
                    }
                    public static class SampleData extends WorldSavedData {
                        public SampleData(String name) { super(name); }
                        @Override public void readFromNBT(NBTTagCompound nbt) {}
                        @Override public void writeToNBT(NBTTagCompound nbt) {}
                    }
                    public static class SampleOwnable extends Entity implements IEntityOwnable, IMerchant {
                        public SampleOwnable(World w) { super(w); }
                        @Override protected void entityInit() {}
                        @Override protected void readEntityFromNBT(NBTTagCompound c) {}
                        @Override protected void writeEntityToNBT(NBTTagCompound c) {}
                        @Override public String getOwnerId() { return ""; }
                        public String readSelfOwner() { return getOwnerId(); }
                        @Override public Entity getOwner() { return null; }
                        @Override public void setCustomer(EntityPlayer p) {}
                        @Override public EntityPlayer getCustomer() { return null; }
                        @Override public MerchantRecipeList getRecipes(EntityPlayer p) { return null; }
                        @Override public void setRecipes(MerchantRecipeList l) {}
                        @Override public void useRecipe(MerchantRecipe r) {}
                        @Override public void verifySellingItem(ItemStack s) {}
                        @Override public net.minecraft.util.IChatComponent getDisplayName() { return null; }
                    }
                    public static class SampleArrowRender extends RenderArrow {
                        public SampleArrowRender(RenderManager rm) { super(rm); }
                        @Override protected ResourceLocation getEntityTexture(EntityArrow a) { return super.getEntityTexture(a); }
                    }
                    public static class SampleSlime extends EntitySlime {
                        public SampleSlime(World w) { super(w); }
                        @Override protected void func_175451_e(EntityLivingBase target) { super.func_175451_e(target); }
                    }
                    public static class SampleAi<T extends EntityCreature & Runnable> extends EntityAIBase {
                        protected final T actor;
                        public SampleAi(T actor) { this.actor = actor; }
                        @Override public boolean shouldExecute() {
                            this.actor.getNavigator().clearPathEntity();
                            double d = actor.getDistanceToEntity(actor.getAttackTarget());
                            return d > 0.0D;
                        }
                    }
                    public static BakedQuad buildQuad(int[] a, int[] b, EnumFacing f) {
                        return new BakedQuad(Ints.concat(a, b), 0, f);
                    }
                    public static int armorReduction(ItemArmor armor) {
                        return armor.getArmorMaterial().getDamageReductionAmount(armor.armorType);
                    }
                    public static DamageSource explosionSrc() {
                        return DamageSource.setExplosionSource(null);
                    }
                    public static void runSamples(World w, StructureBoundingBox box, MovingObjectPosition mop, TransformType t, PlayerUseItemEvent.Start ev, Random r, EntityPlayer p, PlayerControllerMP pc) {
                        Block b1 = new SampleBlock();
                        Block b2 = new SampleBlock();
                        GameRegistry.registerBlock(b1, null, "b1");
                        GameRegistry.registerBlock(b2, CustomItemBlock.class, "b2", new Object[]{new String[]{"a", "b"}});
                        Vec3i center = box.getCenter();
                        boolean isEnt = mop.typeOfHit == MovingObjectType.ENTITY;
                        EntityPlayer ep = ev.entityPlayer;
                        switch (t) {
                            case FIRST_PERSON: break;
                            default: break;
                        }
                        ChestGenHooks hooks = ChestGenHooks.getInfo("custom_loot");
                        hooks.setMin(1);
                        hooks.setMax(3);
                        WeightedRandomChestContent[] arr = new WeightedRandomChestContent[] { new WeightedRandomChestContent(Items.APPLE, 0, 1, 2, 5) };
                        Method m = ReflectionHelper.findMethod(EntityLivingBase.class, p, new String[]{"func_70665_d", "damageEntity"}, DamageSource.class, float.class);
                        pc.sendUseItem(p, w, p.getHeldItem());
                        boolean used = pc.sendUseItem(p, w, p.getHeldItem());
                        GameRegistry.registerTileEntity(net.minecraft.tileentity.TileEntityChest.class, "example:chest");
                        GameRegistry.registerTileEntityWithAlternatives(net.minecraft.tileentity.TileEntityChest.class, "example:chest2", "example:chest_old");
                        net.minecraft.item.ItemMultiTexture mt = new net.minecraft.item.ItemMultiTexture(b1, b1, (com.google.common.base.Function<ItemStack, String>) null);
                        boolean stackEq = ItemStack.areItemStacksEqual(p.getHeldItem(), null) && ItemStack.areItemsEqual(p.getHeldItem(), null) && ItemStack.areItemStackTagsEqual(p.getHeldItem(), null);
                        if (center != null && isEnt && ep != null && m != null && mt != null && arr.length > 0 && used && stackEq) m.toString();
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val srcCp = realSourceClasspath()
            if (srcCp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", srcCp)
            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())

            val ported = Files.readString(pkg.resolve("ExampleMod.java"))
            assertTrue("LegacyGameRegistry.registerBlock(b1, (net.minecraft.item.ItemBlock) null, \"b1\")" in ported, ported)
            assertTrue("LegacyGameRegistry.registerTileEntity(net.minecraft.tileentity.TileEntityChest.class, \"example:chest\")" in ported, ported)
            assertTrue("LegacyGameRegistry.registerTileEntity(net.minecraft.tileentity.TileEntityChest.class, \"example:chest2\")" in ported, ported)
            assertTrue("LegacyItemStacks.itemMultiTextureMapper(" in ported, ported)
            assertFalse("LegacyModels.itemMultiTextureMapper" in ported, ported)
            assertTrue("LegacyItemStacks.areItemStacksEqual(p.getHeldItemMainhand(), null)" in ported, ported)
            assertTrue("LegacyItemStacks.areItemsEqual(p.getHeldItemMainhand(), null)" in ported, ported)
            assertTrue("LegacyItemStacks.areItemStackTagsEqual(p.getHeldItemMainhand(), null)" in ported, ported)
            assertTrue(
                "new com.example.mod.ExampleMod.CustomItemBlock(b2, new String[] { \"a\", \"b\" })" in ported ||
                    "new com.example.mod.ExampleMod.CustomItemBlock(b2, new String[]{\"a\", \"b\"})" in ported,
                ported
            )
            assertTrue("LegacyWorlds.structureCenter(box)" in ported, ported)
            assertTrue("LegacyWorlds.stateOverlayAccess(a1, a2, a0)" in ported, ported)
            assertTrue("Type.ENTITY" in ported, ported)
            assertTrue("case FIRST_PERSON_RIGHT_HAND:" in ported, ported)
            assertFalse("case net.minecraft.client.renderer.block.model.ItemCameraTransforms.TransformType.FIRST_PERSON_RIGHT_HAND:" in ported, ported)
            assertTrue("this.setExpired();" in ported, ported)
            assertFalse("public int getBrightnessForRender()" in ported, ported)
            assertTrue("this.move(0.1D, 0.0D, 0.1D);" in ported, ported)
            assertTrue("getBoundingBox(" in ported, ported)
            assertTrue("EnumPushReaction getMobilityFlag(" in ported, ported)
            assertTrue("public NBTTagCompound writeToNBT(" in ported || "public net.minecraft.nbt.NBTTagCompound writeToNBT(" in ported, ported)
            assertTrue("public BlockPos getPos()" in ported || "public net.minecraft.util.math.BlockPos getPos()" in ported, ported)
            assertTrue("public java.util.UUID getOwnerId()" in ported, ported)
            assertTrue("RenderTippedArrow.RES_ARROW" in ported, ported)
            assertTrue("findMethod(EntityLivingBase.class, \"damageEntity\", \"func_70665_d\", DamageSource.class, float.class)" in ported, ported)
            assertTrue("ev.getEntityLiving() instanceof EntityPlayer" in ported || "ev.getEntityLiving() instanceof net.minecraft.entity.player.EntityPlayer" in ported, ported)
            assertTrue("pc.processRightClick(p, w, net.minecraft.util.EnumHand.MAIN_HAND);" in ported, ported)
            assertTrue("(pc.processRightClick(p, w, net.minecraft.util.EnumHand.MAIN_HAND) == net.minecraft.util.EnumActionResult.SUCCESS)" in ported, ported)
            assertTrue("this.actor.getNavigator().clearPath();" in ported, ported)
            assertTrue("actor.getDistance(actor.getAttackTarget())" in ported, ported)
            assertTrue("LegacyModels.bakedQuad(" in ported, ported)
            assertTrue("return getOwnerId__modporter189();" in ported, ported)
            assertTrue(
                "DamageSource.causeExplosionDamage((net.minecraft.world.Explosion) null)" in ported ||
                    "DamageSource.causeExplosionDamage((net.minecraft.world.Explosion) (null))" in ported,
                ported
            )
            assertTrue("LegacyItemStacks.armorSlotFromIndex(" in ported, ported)
            assertTrue("protected void dealDamage(EntityLivingBase target)" in ported, ported)
            assertTrue("super.dealDamage(target);" in ported, ported)
            assertFalse("func_175451_e" in ported, ported)
            val modCfg = Files.readString(dir.resolve("src/main/resources/META-INF/modporter_at.cfg"))
            assertTrue("field_187126_f" in modCfg, modCfg)
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `migrates tier4 generic patterns without reflection`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-tier4-generics")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("Tier4Sample.java"), """
                package com.example.mod;
                import java.util.Collections;
                import java.util.List;
                import net.minecraft.block.Block;
                import net.minecraft.block.material.Material;
                import net.minecraft.block.properties.PropertyEnum;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.client.renderer.block.model.BakedQuad;
                import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
                import net.minecraft.client.renderer.block.statemap.IStateMapper;
                import net.minecraft.client.renderer.texture.TextureAtlasSprite;
                import net.minecraft.client.resources.model.IBakedModel;
                import net.minecraft.creativetab.CreativeTabs;
                import net.minecraft.init.Items;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemStack;
                import net.minecraft.item.crafting.FurnaceRecipes;
                import net.minecraft.tileentity.TileEntity;
                import net.minecraft.tileentity.TileEntityFurnace;
                import net.minecraft.util.BlockPos;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.IStringSerializable;
                import net.minecraft.world.World;
                import net.minecraftforge.client.event.ModelBakeEvent;
                import net.minecraftforge.client.event.TextureStitchEvent;
                import net.minecraftforge.client.model.ISmartBlockModel;
                import net.minecraftforge.client.model.ModelLoader;
                import net.minecraftforge.common.ForgeChunkManager;
                import net.minecraftforge.common.MinecraftForge;
                import net.minecraftforge.event.entity.player.FillBucketEvent;
                import net.minecraftforge.fluids.Fluid;
                import net.minecraftforge.fluids.FluidContainerRegistry;
                import net.minecraftforge.fluids.FluidStack;
                import net.minecraftforge.fluids.FluidTankInfo;
                import net.minecraftforge.fluids.IFluidContainerItem;
                import net.minecraftforge.fluids.IFluidHandler;
                import net.minecraftforge.fml.common.Loader;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.fml.common.Optional;
                import net.minecraftforge.fml.common.event.FMLInitializationEvent;
                import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
                import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
                import net.minecraftforge.fml.common.registry.GameRegistry;
                import net.minecraftforge.oredict.OreDictionary;
                import net.minecraftforge.oredict.ShapedOreRecipe;

                @Mod(modid = Tier4Sample.MODID, version = "1.0", dependencies = "required-after:DepMod;after:OtherMod")
                public class Tier4Sample {
                    public static final String MODID = "MixedMod";
                    @Mod.Instance("MixedMod")
                    public static Tier4Sample instance;

                    public enum SampleVariant implements IStringSerializable {
                        TYPE_A;
                        @Override public String getName() { return "Type-Name"; }
                    }

                    public static final PropertyEnum<SampleVariant> VARIANT = PropertyEnum.create("Type-Name", SampleVariant.class);

                    @Mod.EventHandler
                    public void preInit(FMLPreInitializationEvent event) {}

                    @Mod.EventHandler
                    public void init(FMLInitializationEvent event) {
                        MinecraftForge.EVENT_BUS.register(new EarlyClientHooks());
                        MinecraftForge.EVENT_BUS.register(new BucketHooks());
                    }

                    public static class EarlyClientHooks {
                        @SubscribeEvent public void onBake(ModelBakeEvent event) {}
                        @SubscribeEvent public void onStitch(TextureStitchEvent.Pre event) {}
                    }

                    public static class BucketHooks {
                        @SubscribeEvent
                        public void onBucket(FillBucketEvent event) {
                            BlockPos p = event.target.getBlockPos();
                            if (p != null) {}
                        }
                    }

                    @Optional.Method(modid = "OptionalMod")
                    public void optionalMethod() {}

                    public static class CustomOreRecipe extends ShapedOreRecipe {
                        public CustomOreRecipe() {
                            super(new ItemStack(Items.apple), "A", 'A', Items.stick);
                        }
                        public Object[] inspectInputs() { return super.getInput(); }
                    }

                    public static class CustomSubBlock extends Block {
                        public CustomSubBlock() { super(Material.ROCK); }
                        @Override
                        public void getSubBlocks(Item itemIn, CreativeTabs tab, List<ItemStack> list) {
                            super.getSubBlocks(itemIn, tab, list);
                        }
                    }

                    public static class CustomSubItem extends Item {
                        @Override
                        public void getSubItems(Item itemIn, CreativeTabs tab, List<ItemStack> subItems) {
                            super.getSubItems(itemIn, tab, subItems);
                        }
                    }

                    public static class FluidTile implements IFluidHandler, IFluidContainerItem {
                        @Override public int fill(EnumFacing from, FluidStack resource, boolean doFill) { return 0; }
                        @Override public FluidStack drain(EnumFacing from, FluidStack resource, boolean doDrain) { return null; }
                        @Override public FluidStack drain(EnumFacing from, int maxDrain, boolean doDrain) { return null; }
                        @Override public boolean canFill(EnumFacing from, Fluid fluid) { return false; }
                        @Override public boolean canDrain(EnumFacing from, Fluid fluid) { return false; }
                        @Override public FluidTankInfo[] getTankInfo(EnumFacing from) { return new FluidTankInfo[0]; }
                        @Override public FluidStack getFluid(ItemStack container) { return null; }
                        @Override public int getCapacity(ItemStack container) { return 1000; }
                        @Override public int fill(ItemStack container, FluidStack resource, boolean doFill) { return 0; }
                        @Override public FluidStack drain(ItemStack container, int maxDrain, boolean doDrain) { return null; }
                    }

                    public static abstract class AbstractSmartBlock implements ISmartBlockModel {
                        @Override public List<BakedQuad> getFaceQuads(EnumFacing f) { return Collections.emptyList(); }
                        @Override public boolean isAmbientOcclusion() { return false; }
                        @Override public boolean isGui3d() { return false; }
                        @Override public boolean isBuiltInRenderer() { return false; }
                        @Override public TextureAtlasSprite getParticleTexture() { return null; }
                        @Override public ItemCameraTransforms getItemCameraTransforms() { return ItemCameraTransforms.DEFAULT; }
                    }

                    public static class ConcreteSmartBlock extends AbstractSmartBlock {
                        @Override public IBakedModel handleBlockState(IBlockState state) { return this; }
                        @Override public List<BakedQuad> getGeneralQuads() { return Collections.emptyList(); }
                    }

                    public static class QuadsFirstSmartBlock extends AbstractSmartBlock {
                        @Override public List<BakedQuad> getGeneralQuads() { return Collections.emptyList(); }
                        @Override public IBakedModel handleBlockState(IBlockState state) { return this; }
                    }

                    public static class SelfStateTile extends TileEntity {
                        public void updateOwnState() {
                            this.worldObj.setBlockState(getPos(), getBlockType().getDefaultState().withProperty(VARIANT, SampleVariant.TYPE_A));
                        }
                    }

                    public static class CustomRefreshTile extends TileEntity {
                        public void updateOwnState(BlockPos pos) {
                            this.worldObj.setBlockState(pos, getBlockType().getDefaultState().withProperty(VARIANT, SampleVariant.TYPE_A));
                        }
                        @Override
                        public boolean shouldRefresh(World world, BlockPos pos, IBlockState oldState, IBlockState newSate) {
                            return false;
                        }
                    }

                    public static class ReplacingTile extends TileEntity {
                        public void clearSelf() {
                            this.worldObj.setBlockState(getPos(), net.minecraft.init.Blocks.air.getDefaultState());
                        }
                    }

                    public void checkHelpers(ItemStack st, World w, Block blk, IStateMapper mapper, Fluid fl) {
                        boolean missing = st == null || st.getItem() == null;
                        boolean fuel = TileEntityFurnace.isItemFuel(st);
                        int burn = TileEntityFurnace.getItemBurnTime(st);
                        ItemStack smelted = FurnaceRecipes.instance().getSmeltingResult(st);
                        int fuelVal = GameRegistry.getFuelValue(st);
                        int[] oreIds = OreDictionary.getOreIDs(st);
                        boolean loaded = Loader.isModLoaded("DepMod");
                        ModelLoader.setCustomStateMapper(blk, mapper);
                        ShapedOreRecipe mirrored = new ShapedOreRecipe(new ItemStack(Items.apple), true, new Object[] { "A", 'A', Items.stick });
                        FluidContainerRegistry.FluidContainerData data = new FluidContainerRegistry.FluidContainerData(new FluidStack(fl, 1000), st, new ItemStack(Items.bucket));
                        FluidContainerRegistry.registerFluidContainer(data);
                        ForgeChunkManager.setForcedChunkLoadingCallback(this, (tickets, world) -> {});
                        ForgeChunkManager.Ticket ticket = ForgeChunkManager.requestTicket(this, w, ForgeChunkManager.Type.NORMAL);
                        if (missing && fuel && burn > 0 && smelted != null && fuelVal > 0 && oreIds.length >= 0 && loaded && mirrored != null && ticket != null) {}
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

            val ported = Files.readString(pkg.resolve("Tier4Sample.java"))
            assertTrue("public static final String MODID = \"mixedmod\"" in ported, ported)
            assertTrue("@Mod.Instance(\"mixedmod\")" in ported, ported)
            assertTrue("dependencies = \"required-after:depmod;after:othermod\"" in ported, ported)
            assertTrue("@Optional.Method(modid = \"optionalmod\")" in ported, ported)
            assertTrue("if (event.getTarget() == null) {" in ported, ported)
            val preInitSlice = ported.substringAfter("void preInit(").substringBefore("void init(")
            val initSlice = ported.substringAfter("void init(").substringBefore("class EarlyClientHooks")
            assertTrue("EarlyClientHooks" in preInitSlice, preInitSlice)
            assertFalse("EarlyClientHooks" in initSlice, initSlice)
            assertTrue("BucketHooks" in initSlice, initSlice)
            assertTrue("LegacyGameRegistry.normalizeShapedRecipe" in ported, ported)
            assertTrue("LegacyGameRegistry.getOreRecipeInputArray(super.getIngredients())" in ported, ported)
            assertTrue("super.getSubBlocks(tab, " in ported, ported)
            assertTrue("super.getSubItems(tab, " in ported, ported)
            assertTrue("LegacyWorlds.sanitizeStateName(" in ported, ported)
            assertTrue("LegacyFluids.FluidHandler" in ported, ported)
            assertTrue("LegacyFluids.FluidContainerItem" in ported, ported)
            assertTrue("LegacyFluids.FluidContainerData" in ported, ported)
            assertTrue("ContainerRegistry.registerFluidContainer" in ported, ported)
            assertTrue("LegacyModels.SmartBlockModel" in ported, ported)
            assertTrue("LegacyModels.invokeSmartBlockModel" in ported, ported)
            assertTrue("LegacyModels.setCustomStateMapper(blk, mapper)" in ported, ported)
            assertTrue("LegacyItemStacks.isEmpty(st)" in ported, ported)
            assertTrue("TileEntityFurnace.isItemFuel(k4unl" !in ported && "TileEntityFurnace.isItemFuel(" in ported && "LegacyItemStacks.nonNull(st)" in ported, ported)
            assertTrue("LegacyItemStacks.getOreIDs(st)" in ported, ported)
            assertTrue("LegacyGameRegistry.isModLoaded(\"DepMod\")" in ported, ported)
            assertTrue("LegacyWorlds.setForcedChunkLoadingCallback(" in ported, ported)
            assertTrue("LegacyWorlds.requestChunkTicket(" in ported, ported)

            val selfStateSlice = ported.substringAfter("class SelfStateTile").substringBefore("class CustomRefreshTile")
            val customRefreshSlice = ported.substringAfter("class CustomRefreshTile").substringBefore("class ReplacingTile")
            val replacingSlice = ported.substringAfter("class ReplacingTile").substringBefore("public void checkHelpers(")
            assertTrue("return oldState.getBlock() != newState.getBlock();" in selfStateSlice, selfStateSlice)
            assertTrue(selfStateSlice.split("shouldRefresh(").size == 2, selfStateSlice)
            assertTrue(customRefreshSlice.split("shouldRefresh(").size == 2, customRefreshSlice)
            assertFalse("shouldRefresh(" in replacingSlice, replacingSlice)

            val compatDir = pkg.resolve("modporter1122")
            assertTrue(Files.isDirectory(compatDir))
            Files.walk(compatDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { f ->
                    val txt = Files.readString(f)
                    assertFalse("java.lang.reflect" in txt, "Reflection found in $f")
                    assertFalse("Class.forName" in txt, "Class.forName found in $f")
                    assertFalse("ReflectionHelper" in txt, "ReflectionHelper found in $f")
                    assertFalse("ObfuscationReflectionHelper" in txt, "ObfuscationReflectionHelper found in $f")
                    assertFalse("Unsafe" in txt, "Unsafe found in $f")
                    assertFalse("setAccessible" in txt, "setAccessible found in $f")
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
    fun `migrates FishingHooks, WeightedRandomFishable, and extended ChestGenHooks without reflection`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-fishing-chest")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val pkg = dir.resolve("src/main/java/com/example/loot")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("FishingAndChestSample.java"), """
                package com.example.loot;
                import com.google.common.base.Predicate;
                import java.util.Collections;
                import java.util.Random;
                import net.minecraft.init.Items;
                import net.minecraft.item.ItemStack;
                import net.minecraft.util.WeightedRandomChestContent;
                import net.minecraft.util.WeightedRandomFishable;
                import net.minecraftforge.common.ChestGenHooks;
                import net.minecraftforge.common.FishingHooks;
                import net.minecraftforge.fml.common.Mod;

                @Mod(modid = "sampleloot")
                public class FishingAndChestSample {
                    public void configureLoot(Random rand) {
                        WeightedRandomFishable fishable = new WeightedRandomFishable(new ItemStack(Items.diamond), 10)
                            .setMaxDamagePercent(0.5F)
                            .setEnchantable();
                        FishingHooks.addFish(fishable);
                        FishingHooks.addJunk(fishable);
                        FishingHooks.addTreasure(fishable);
                        FishingHooks.removeFish(new Predicate<WeightedRandomFishable>() {
                            public boolean apply(WeightedRandomFishable input) {
                                return input.itemWeight > 0;
                            }
                        });
                        FishingHooks.FishableCategory cat = FishingHooks.getFishableCategory(0.2F, 1, 1);
                        ItemStack picked = FishingHooks.getRandomFishable(rand, 0.2F);
                        ItemStack fromFishable = fishable.getItemStack(rand);

                        WeightedRandomChestContent content = new WeightedRandomChestContent(new ItemStack(Items.emerald), 1, 2, 5);
                        ChestGenHooks.init("customCategory", Collections.singletonList(content), 1, 3);
                        ChestGenHooks.removeItem(ChestGenHooks.DUNGEON_CHEST, new ItemStack(Items.saddle));
                        if (cat != null && picked != null && fromFishable != null) {}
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

            val ported = Files.readString(pkg.resolve("FishingAndChestSample.java"))
            assertTrue("LegacyFishingHooks.addFish(" in ported, ported)
            assertTrue("LegacyFishingHooks.removeFish(" in ported, ported)
            assertTrue("LegacyFishingHooks.FishableCategory" in ported, ported)
            assertTrue("LegacyWeightedRandomFishable" in ported, ported)
            assertTrue("LegacyChestGenHooks.init(" in ported, ported)
            assertTrue("LegacyChestGenHooks.removeItem(" in ported, ported)
            assertFalse("net.minecraftforge.common.FishingHooks" in ported, ported)
            assertFalse("net.minecraft.util.WeightedRandomFishable" in ported, ported)

            val compatDir = pkg.resolve("modporter1122")
            assertTrue(Files.isRegularFile(compatDir.resolve("LegacyFishingHooks.java")))
            assertTrue(Files.isRegularFile(compatDir.resolve("LegacyWeightedRandomFishable.java")))
            assertTrue(Files.isRegularFile(compatDir.resolve("LegacyChestGenHooks.java")))
            val chestHelper = Files.readString(compatDir.resolve("LegacyChestGenHooks.java"))
            assertTrue("chestInfo" in chestHelper)
            assertTrue("contents" in chestHelper)
            assertTrue("removeItem(" in chestHelper)
            Files.walk(compatDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { f ->
                    val txt = Files.readString(f)
                    assertFalse("java.lang.reflect" in txt, "Reflection found in $f")
                    assertFalse("Class.forName" in txt, "Class.forName found in $f")
                    assertFalse("ReflectionHelper" in txt, "ReflectionHelper found in $f")
                    assertFalse("ObfuscationReflectionHelper" in txt, "ObfuscationReflectionHelper found in $f")
                    assertFalse("Unsafe" in txt, "Unsafe found in $f")
                    assertFalse("setAccessible" in txt, "setAccessible found in $f")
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
    fun `migrates block subtypes, records, materials, inventory lists, recipes, commands and entity list without reflection`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-stage7-blocks-entities")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val pkg = dir.resolve("src/main/java/com/example/mech")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("MechanicsSample.java"), """
                package com.example.mech;
                import com.google.common.base.Predicate;
                import java.util.Arrays;
                import java.util.List;
                import java.util.Random;
                import net.minecraft.block.Block;
                import net.minecraft.block.BlockButton;
                import net.minecraft.block.BlockChest;
                import net.minecraft.block.BlockFence;
                import net.minecraft.block.BlockPressurePlate;
                import net.minecraft.block.BlockSlab;
                import net.minecraft.block.material.Material;
                import net.minecraft.block.properties.IProperty;
                import net.minecraft.block.properties.PropertyEnum;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.client.renderer.tileentity.TileEntityChestRenderer;
                import net.minecraft.command.CommandBase;
                import net.minecraft.command.ICommandSender;
                import net.minecraft.enchantment.Enchantment;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.EntityList;
                import net.minecraft.entity.EntityLivingBase;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.entity.projectile.EntityThrowable;
                import net.minecraft.init.Blocks;
                import net.minecraft.init.Items;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemArmor;
                import net.minecraft.item.ItemDoor;
                import net.minecraft.item.ItemMonsterPlacer;
                import net.minecraft.item.ItemRecord;
                import net.minecraft.item.ItemStack;
                import net.minecraft.item.crafting.CraftingManager;
                import net.minecraft.item.crafting.IRecipe;
                import net.minecraft.potion.Potion;
                import net.minecraft.tileentity.TileEntityChest;
                import net.minecraft.util.BlockPos;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.IStringSerializable;
                import net.minecraft.util.ResourceLocation;
                import net.minecraft.world.World;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.oredict.ShapedOreRecipe;
                import net.minecraftforge.oredict.ShapelessOreRecipe;

                @Mod(modid = "samplemech")
                public class MechanicsSample {
                    public static class CustomButton extends BlockButton {
                        protected CustomButton() { super(true); }
                    }
                    public static class CustomFence extends BlockFence {
                        public CustomFence() { super(Material.wood); this.maxY = 1.5; }
                        @Override public Material getMaterial() { return Material.wood; }
                        @Override public float getAmbientOcclusionLightValue() { return 1.0F; }
                        @Override public boolean hasComparatorInputOverride() { return true; }
                        @Override public int getComparatorInputOverride(World w, BlockPos p) { return 1; }
                        @Override public Item getItem(World w, BlockPos p) { return Items.stick; }
                    }
                    public static class CustomPlate extends BlockPressurePlate {
                        public CustomPlate() { super(Material.wood, Sensitivity.EVERYTHING); }
                        public List probePlate(World w, BlockPos p) {
                            return w.getEntitiesWithinAABB(Entity.class, this.getSensitiveAABB(p));
                        }
                    }
                    public enum StubVar implements IStringSerializable { ALL; @Override public String getName() { return "all"; } }
                    public static class CustomSlab extends BlockSlab {
                        public static final PropertyEnum VAR = PropertyEnum.create("v", StubVar.class);
                        public CustomSlab() { super(Material.rock); }
                        @Override public String getUnlocalizedName(int m) { return "slab"; }
                        @Override public boolean isDouble() { return false; }
                        @Override public IProperty getVariantProperty() { return VAR; }
                        @Override public Object getVariant(ItemStack st) { return StubVar.ALL; }
                    }
                    public static class CustomChest extends BlockChest {
                        public CustomChest() { super(0); this.setStepSound(Block.soundTypeWood); }
                    }
                    public static class CustomChestRenderer extends TileEntityChestRenderer {
                        @Override public void renderTileEntityAt(TileEntityChest te, double x, double y, double z, float pt, int d) {}
                    }
                    public static class CustomRecord extends ItemRecord {
                        public CustomRecord() { super("custom_track"); }
                        @Override public ResourceLocation getRecordResource(String name) { return new ResourceLocation("samplemech", name); }
                    }
                    public static class CustomThrown extends EntityThrowable {
                        public CustomThrown(World w) { super(w); }
                        @Override protected float getInaccuracy() { return 0.0F; }
                        @Override protected void onImpact(net.minecraft.util.MovingObjectPosition pos) {}
                    }
                    public static class CustomSender implements ICommandSender {
                        @Override public String getName() { return "@"; }
                        @Override public net.minecraft.util.IChatComponent getDisplayName() { return null; }
                        @Override public void addChatMessage(net.minecraft.util.IChatComponent c) {}
                        @Override public boolean canCommandSenderUseCommand(int l, String s) { return true; }
                        @Override public BlockPos getPosition() { return BlockPos.ORIGIN; }
                        @Override public net.minecraft.util.Vec3 getPositionVector() { return null; }
                        @Override public World getEntityWorld() { return null; }
                        @Override public Entity getCommandSenderEntity() { return null; }
                        @Override public boolean sendCommandFeedback() { return false; }
                        @Override public void setCommandStat(net.minecraft.command.CommandResultStats.Type t, int a) {}
                    }
                    public static class CustomShaped extends ShapedOreRecipe {
                        public CustomShaped() { super(Items.apple, "A", 'A', Items.stick); }
                        public CustomShaped(ItemStack output) {
                            super(output, "XYX", "YZY", "XYX", 'X', Items.stick, 'Y', Items.apple, 'Z', Blocks.stone);
                        }
                        @Override public Object[] getInput() { return this.input; }
                    }
                    public static class CustomShapeless extends ShapelessOreRecipe {
                        public CustomShapeless() { super(Items.apple, Items.stick); }
                        @Override public java.util.ArrayList<Object> getInput() { return this.input; }
                    }
                    public void exerciseAll(World w, BlockPos p, EntityLivingBase elb, EntityPlayer pl, ICommandSender cs, Item.ToolMaterial tm, ItemArmor.ArmorMaterial am) throws Exception {
                        float hard = Blocks.stone.getBlockHardness(null, p);
                        int op = Blocks.stone.getLightOpacity();
                        boolean ore = Blocks.stone.isReplaceableOreGen(w, p, new Predicate<IBlockState>() {
                            @Override public boolean apply(IBlockState s) { return true; }
                        });
                        Blocks.stone.setStepSound(Block.soundTypeStone);
                        ItemDoor.placeDoor(w, p, EnumFacing.NORTH, Blocks.oak_door);
                        ItemStack st = new ItemStack(Items.apple);
                        st.setItem(Items.diamond);
                        List<ItemStack> invList = Arrays.asList(pl.inventory.mainInventory);
                        ItemStack[] mobInv = elb.getInventory();
                        tm.customCraftingMaterial = Items.iron_ingot;
                        am.customCraftingMaterial = Items.gold_ingot;
                        Entity target = CommandBase.getEntity(cs, "p", Entity.class);
                        Object pots = Potion.getPotionLocations();
                        int ew = Enchantment.sharpness.getWeight();
                        CraftingManager cm = CraftingManager.getInstance();
                        List<IRecipe> recs = CraftingManager.getInstance().getRecipeList();
                        Object e1 = EntityList.classToStringMapping;
                        Object e2 = EntityList.stringToClassMapping;
                        Object e3 = EntityList.idToClassMapping;
                        Object e4 = EntityList.entityEggs;
                        String sId = EntityList.getStringFromID(1);
                        int eId = EntityList.getEntityID(target);
                        Entity spawned = ItemMonsterPlacer.spawnCreature(w, 1, 0, 64, 0);
                        java.io.File dataDir = net.minecraft.server.MinecraftServer.getServer().getDataDirectory();
                        if (hard > 0 && op >= 0 && ore && invList != null && mobInv != null && pots != null && ew > 0 && cm != null && recs != null && e1 != null && e2 != null && e3 != null && e4 != null && sId != null && eId >= 0 && spawned != null && dataDir != null) {}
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

            val ported = Files.readString(pkg.resolve("MechanicsSample.java"))
            val compact = ported.filterNot { it.isWhitespace() }
            assertTrue("""normalizeShapedRecipe("XYX","YZY","XYX",'X',Items.STICK,'Y',Items.APPLE,'Z',Blocks.STONE)""" in compact, ported)
            assertTrue("playReleaseSound(" in ported, ported)
            assertTrue("LegacyWorlds.setMaxY(this, 1.5)" in ported, ported)
            assertTrue("public net.minecraft.block.material.Material getMaterial(net.minecraft.block.state.IBlockState a0)" in ported, ported)
            assertTrue("public int getComparatorInputOverride(net.minecraft.block.state.IBlockState a0" in ported, ported)
            assertTrue("public net.minecraft.item.ItemStack getItem(net.minecraft.world.World a0, net.minecraft.util.math.BlockPos a1, net.minecraft.block.state.IBlockState a2)" in ported, ported)
            assertTrue("public java.lang.Comparable<?> getTypeForItem(net.minecraft.item.ItemStack a0)" in ported, ported)
            assertTrue("public void render(TileEntityChest a0" in ported, ported)
            assertTrue("LegacySounds.recordSound(" in ported, ported)
            assertTrue("public net.minecraft.server.MinecraftServer getServer()" in ported, ported)
            assertTrue("LegacyWorlds.getBlockHardness(Blocks.STONE, null, p)" in ported, ported)
            assertTrue("Blocks.STONE.getLightOpacity(Blocks.STONE.getDefaultState())" in ported, ported)
            assertTrue("LegacyWorlds.setSoundType(Blocks.STONE" in ported, ported)
            assertTrue("LegacyItemStacks.setItem(st, Items.DIAMOND)" in ported, ported)
            assertTrue("List<ItemStack> invList = pl.inventory.mainInventory;" in ported, ported)
            assertTrue("LegacyEntities.getInventoryArray(elb)" in ported, ported)
            assertTrue("LegacyItemStacks.setRepairItem(tm, Items.IRON_INGOT)" in ported, ported)
            assertTrue("Potion.REGISTRY.getKeys()" in ported, ported)
            assertTrue("getRarity().getWeight()" in ported, ported)
            assertTrue("LegacyGameRegistry.craftingManager()" in ported, ported)
            assertTrue("LegacyGameRegistry.getRecipeList()" in ported, ported)
            assertTrue("LegacyEntities.entityEggsById()" in ported, ported)
            assertTrue("LegacyEntities.spawnCreatureById(" in ported, ported)
            assertTrue("LegacyGameRegistry.getOreRecipeInputArray(this.getIngredients())" in ported || "LegacyGameRegistry.getOreRecipeInputArray(super.getIngredients())" in ported, ported)
            assertTrue("LegacyWorlds.getDataDirectory(net.minecraftforge.fml.common.FMLCommonHandler.instance().getMinecraftServerInstance())" in ported, ported)

            val worldsCompat = Files.readString(pkg.resolve("modporter1122/LegacyWorlds.java"))
            assertTrue("public static java.io.File getDataDirectory(net.minecraft.server.MinecraftServer" in worldsCompat, worldsCompat)
            val registryCompat = Files.readString(pkg.resolve("modporter1122/LegacyGameRegistry.java"))
            assertTrue("EnumBlockRenderType.ENTITYBLOCK_ANIMATED" in registryCompat, registryCompat)
            assertTrue("hasBlockStateResource(" in registryCompat, registryCompat)

            val compatDir = pkg.resolve("modporter1122")
            assertTrue(Files.isDirectory(compatDir))
            Files.walk(compatDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { f ->
                    val txt = Files.readString(f)
                    assertFalse("java.lang.reflect" in txt, "Reflection found in $f")
                    assertFalse("Class.forName" in txt, "Class.forName found in $f")
                    assertFalse("ReflectionHelper" in txt, "ReflectionHelper found in $f")
                    assertFalse("ObfuscationReflectionHelper" in txt, "ObfuscationReflectionHelper found in $f")
                    assertFalse("Unsafe" in txt, "Unsafe found in $f")
                    assertFalse("setAccessible" in txt, "setAccessible found in $f")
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
    fun `migrates MultiModel Baked, AnimalChest IInvBasic, AttachCapabilitiesEvent subevents, PathEntity, and JEI Translator without reflection`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val jei189 = srcSdk.parent.parent.resolve("deps-source/jei_1.8.9-2.28.1.162.jar")
        val jei1122 = srcSdk.parent.parent.resolve("deps-target/jei_1.12.2-4.16.1.302-api.jar")
        val hasJei = Files.isRegularFile(jei189) && Files.isRegularFile(jei1122)

        val dir = createTempDirectory("fg189-stage7b-headers")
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
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.gui.GuiScreen;
                import net.minecraftforge.fml.client.IModGuiFactory;
                import net.minecraftforge.fml.client.IModGuiFactory.RuntimeOptionCategoryElement;
                import net.minecraftforge.fml.client.IModGuiFactory.RuntimeOptionGuiHandler;
                import net.minecraftforge.fml.common.Mod;
                @Mod(modid = "example", version = "1.0")
                public class ExampleMod {
                    public static class GuiFactory implements IModGuiFactory {
                        @Override public void initialize(Minecraft mc) {}
                        @Override public Class<? extends GuiScreen> mainConfigGuiClass() { return null; }
                        @Override public java.util.Set<RuntimeOptionCategoryElement> runtimeGuiCategories() { return null; }
                        @Override public RuntimeOptionGuiHandler getHandlerFor(RuntimeOptionCategoryElement element) { return null; }
                    }
                }
            """.trimIndent())
            Files.writeString(pkg.resolve("Stage7HeaderSample.java"), """
                package com.example.mod;
                import com.google.common.collect.ImmutableMap;
                import net.minecraft.client.resources.model.IBakedModel;
                import net.minecraft.inventory.AnimalChest;
                import net.minecraft.inventory.IInvBasic;
                import net.minecraft.inventory.InventoryBasic;
                import net.minecraft.pathfinding.PathEntity;
                import net.minecraftforge.client.model.IFlexibleBakedModel;
                import net.minecraftforge.client.model.MultiModel.Baked;
                import net.minecraftforge.event.AttachCapabilitiesEvent.Entity;
                import net.minecraftforge.event.AttachCapabilitiesEvent.Item;
                import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
                public class Stage7HeaderSample implements IInvBasic {
                    private AnimalChest chest = new AnimalChest("c", 2);
                    private PathEntity path;
                    @Override
                    public void onInventoryChanged(InventoryBasic inv) {}
                    public Baked bake(IFlexibleBakedModel base, ImmutableMap<String, IFlexibleBakedModel> parts) {
                        Baked a = new Baked(base, parts);
                        Baked b = new Baked(null, true, base, parts);
                        return a != null ? a : b;
                    }
                    @SubscribeEvent
                    public void onAttachCapabilities(Entity event) {
                        if (event.getEntity() != null) {}
                    }
                    @SubscribeEvent
                    public void onAttachCapabilities(Item event) {
                        if (event.getItemStack() != null && event.getItem() != null) {}
                    }
                }
            """.trimIndent())
            if (hasJei) {
                Files.writeString(pkg.resolve("JeiTransSample.java"), """
                    package com.example.mod;
                    import mezz.jei.util.Translator;
                    public class JeiTransSample {
                        public String label() {
                            return Translator.translateToLocal("x") + Translator.translateToLocalFormatted("y", 1, 2);
                        }
                    }
                """.trimIndent())
                Files.writeString(pkg.resolve("JeiTransferSample.java"), """
                    package com.example.mod;
                    import mezz.jei.api.gui.IRecipeLayout;
                    import mezz.jei.api.recipe.transfer.IRecipeTransferError;
                    import mezz.jei.api.recipe.transfer.IRecipeTransferHandler;
                    import mezz.jei.api.recipe.transfer.IRecipeTransferRegistry;
                    import mezz.jei.gui.ingredients.IGuiIngredient;
                    import net.minecraft.entity.player.EntityPlayer;
                    import net.minecraft.inventory.Container;
                    public class JeiTransferSample implements IRecipeTransferHandler {
                        @Override public Class<? extends Container> getContainerClass() { return Container.class; }
                        @Override public String getRecipeCategoryUid() { return "minecraft.crafting"; }
                        @Override public IRecipeTransferError transferRecipe(Container c, IRecipeLayout layout, EntityPlayer p, boolean max, boolean doTransfer) {
                            IGuiIngredient<?> ing = layout.getItemStacks().getGuiIngredients().get(0);
                            return ing == null ? null : null;
                        }
                        public void registerHandler(IRecipeTransferRegistry registry) {
                            registry.addRecipeTransferHandler(this);
                        }
                    }
                """.trimIndent())
            }

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val srcCp = listOfNotNull(
                realSourceClasspath().takeIf { it.isNotEmpty() },
                jei189.toAbsolutePath().toString().takeIf { hasJei }
            ).joinToString(File.pathSeparator)
            if (srcCp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", srcCp)
            if (hasJei) System.setProperty("modporter.forge189.targetClasspath", jei1122.toAbsolutePath().toString())

            val gradleRes = Forge189To1122GradleBuildPass().apply(dir)
            assertTrue(gradleRes.errors.isEmpty(), gradleRes.errors.toString())
            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())
            val fmlRes = Forge189To1122FmlPass().apply(dir)
            assertTrue(fmlRes.errors.isEmpty(), fmlRes.errors.toString())

            val modSrc = Files.readString(pkg.resolve("ExampleMod.java"))
            assertFalse("RuntimeOptionGuiHandler" in modSrc, modSrc)
            assertTrue("hasConfigGui()" in modSrc, modSrc)

            val sampleSrc = Files.readString(pkg.resolve("Stage7HeaderSample.java"))
            assertFalse("MultiModel.Baked" in sampleSrc, sampleSrc)
            assertTrue("LegacyModels.BakedMultiModel" in sampleSrc, sampleSrc)
            assertTrue("ContainerHorseChest" in sampleSrc, sampleSrc)
            assertTrue("IInventoryChangedListener" in sampleSrc, sampleSrc)
            assertTrue("public void onInventoryChanged(net.minecraft.inventory.IInventory a0)" in sampleSrc, sampleSrc)
            assertFalse("PathEntity" in sampleSrc, sampleSrc)
            assertTrue("AttachCapabilitiesEvent<net.minecraft.entity.Entity>" in sampleSrc, sampleSrc)
            assertTrue("AttachCapabilitiesEvent<net.minecraft.item.ItemStack>" in sampleSrc, sampleSrc)
            assertTrue("onAttachCapabilities__ItemStack" in sampleSrc, sampleSrc)
            assertTrue("event.getObject()" in sampleSrc, sampleSrc)

            if (hasJei) {
                val jeiSrc = Files.readString(pkg.resolve("JeiTransSample.java"))
                assertFalse("mezz.jei.util.Translator" in jeiSrc, jeiSrc)
                assertTrue("LegacyJei.translateToLocal(\"x\")" in jeiSrc, jeiSrc)
                assertTrue("LegacyJei.translateToLocalFormatted(\"y\", 1, 2)" in jeiSrc, jeiSrc)
                val jeiTransferSrc = Files.readString(pkg.resolve("JeiTransferSample.java"))
                assertFalse("mezz.jei.gui.ingredients" in jeiTransferSrc, jeiTransferSrc)
                assertTrue("mezz.jei.api.gui.IGuiIngredient" in jeiTransferSrc, jeiTransferSrc)
                assertTrue("LegacyJei.LegacyRecipeTransferHandler" in jeiTransferSrc, jeiTransferSrc)
                assertTrue("LegacyJei.addRecipeTransferHandler(registry, this)" in jeiTransferSrc, jeiTransferSrc)
            }

            val compatDir = pkg.resolve("modporter1122")
            Files.walk(compatDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { f ->
                    val txt = Files.readString(f)
                    assertFalse("java.lang.reflect" in txt, "Reflection found in $f")
                    assertFalse("Class.forName" in txt, "Class.forName found in $f")
                    assertFalse("ReflectionHelper" in txt, "ReflectionHelper found in $f")
                    assertFalse("ObfuscationReflectionHelper" in txt, "ObfuscationReflectionHelper found in $f")
                    assertFalse("Unsafe" in txt, "Unsafe found in $f")
                    assertFalse("setAccessible" in txt, "setAccessible found in $f")
                }
            }
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            System.clearProperty("modporter.forge189.targetClasspath")
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `migrates soundtype, particle split hierarchy, chunk generators, crafting, renderer and entity bridges without reflection`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-stage7b-phase4")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("ModEntry.java"), """
                package com.example.mod;
                import net.minecraftforge.fml.common.Mod;
                @Mod(modid = "example", version = "1.0")
                public class ModEntry {}
            """.trimIndent())
            Files.writeString(pkg.resolve("Phase4Sample.java"), """
                package com.example.mod;
                import java.util.List;
                import java.util.Random;
                import java.util.jar.JarFile;
                import net.minecraft.block.Block;
                import net.minecraft.block.BlockDirectional;
                import net.minecraft.block.Block.SoundType;
                import net.minecraft.block.BlockFalling;
                import net.minecraft.block.BlockPistonBase;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.entity.AbstractClientPlayer;
                import net.minecraft.client.entity.EntityPlayerSP;
                import net.minecraft.client.model.ModelBiped;
                import net.minecraft.client.particle.EntityBreakingFX;
                import net.minecraft.client.particle.EntityFX;
                import net.minecraft.client.particle.EntityLavaFX;
                import net.minecraft.client.renderer.ActiveRenderInfo;
                import net.minecraft.client.renderer.ItemRenderer;
                import net.minecraft.client.renderer.entity.RenderLiving;
                import net.minecraft.client.renderer.entity.RenderManager;
                import net.minecraft.client.renderer.entity.layers.LayerBipedArmor;
                import net.minecraft.client.renderer.texture.TextureAtlasSprite;
                import net.minecraft.client.renderer.vertex.VertexFormat;
                import net.minecraft.client.resources.model.IBakedModel;
                import net.minecraft.client.renderer.block.model.BakedQuad;
                import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
                import net.minecraft.enchantment.EnchantmentHelper;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.EntityCreature;
                import net.minecraft.entity.EntityList;
                import net.minecraft.entity.EntityLiving;
                import net.minecraft.entity.EntityLivingBase;
                import net.minecraft.entity.ai.EntityAIAttackOnCollide;
                import net.minecraft.entity.monster.EntitySlime;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.init.Blocks;
                import net.minecraft.inventory.InventoryCrafting;
                import net.minecraft.item.ItemBlock;
                import net.minecraft.item.ItemStack;
                import net.minecraft.item.crafting.CraftingManager;
                import net.minecraft.item.crafting.IRecipe;
                import net.minecraft.item.crafting.ShapedRecipes;
                import net.minecraft.item.crafting.ShapelessRecipes;
                import net.minecraft.network.play.server.S29PacketSoundEffect;
                import net.minecraft.pathfinding.PathNavigateGround;
                import net.minecraft.server.management.PreYggdrasilConverter;
                import net.minecraft.tileentity.TileEntity;
                import net.minecraft.util.BlockPos;
                import net.minecraft.util.DamageSource;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.IRegistry;
                import net.minecraft.util.LongHashMap;
                import net.minecraft.util.ResourceLocation;
                import net.minecraft.util.Vec3;
                import net.minecraft.world.World;
                import net.minecraft.world.WorldProvider;
                import net.minecraft.world.biome.BiomeGenBase;
                import net.minecraft.world.chunk.IChunkProvider;
                import net.minecraft.world.gen.ChunkProviderFlat;
                import net.minecraft.world.gen.ChunkProviderGenerate;
                import net.minecraft.world.gen.ChunkProviderServer;
                import net.minecraft.world.gen.feature.WorldGenAbstractTree;
                import net.minecraft.world.gen.structure.MapGenVillage;
                import net.minecraftforge.client.model.IFlexibleBakedModel;
                import net.minecraftforge.common.BiomeDictionary;
                import net.minecraftforge.fml.common.asm.transformers.ModAccessTransformer;
                import net.minecraftforge.fml.common.registry.GameRegistry;

                public class Phase4Sample {
                    private static final SoundType CUSTOM_SOUND = new SoundType("example:crystal", 1.0F, 1.0F) {
                        @Override public float getFrequency() { return 1.1F; }
                        @Override public String getBreakSound() { return "example:break"; }
                        @Override public String getStepSound() { return "step.stone"; }
                    };

                    public IBakedModel makeAnonModel() {
                        return new IFlexibleBakedModel() {
                            @Override public VertexFormat getFormat() { return null; }
                            @Override public List<BakedQuad> getFaceQuads(EnumFacing facing) { return null; }
                            @Override public List<BakedQuad> getGeneralQuads() { return null; }
                            @Override public boolean isAmbientOcclusion() { return false; }
                            @Override public boolean isGui3d() { return false; }
                            @Override public boolean isBuiltInRenderer() { return false; }
                            @Override public TextureAtlasSprite getParticleTexture() { return null; }
                            @Override public ItemCameraTransforms getItemCameraTransforms() { return null; }
                        };
                    }

                    public static class CustomParticle extends EntityFX {
                        public CustomParticle(World w, double x, double y, double z) {
                            super(w, x, y, z);
                            this.noClip = true;
                        }
                        @Override public void onUpdate() {
                            if (this.isEntityAlive()) {
                                int d = this.dimension;
                            }
                        }
                        @Override public float getBrightness(float partialTicks) {
                            return super.getBrightness(partialTicks);
                        }
                    }

                    public static class CustomEntity extends EntityLiving {
                        public CustomEntity(World w) { super(w); }
                        @Override public void playSound(String name, float vol, float pitch) {
                            super.playSound(name, vol, pitch);
                        }
                        @Override public void moveEntityWithHeading(float strafe, float forward) {
                            super.moveEntityWithHeading(strafe, forward);
                        }
                    }

                    public static class CustomAI extends EntityAIAttackOnCollide {
                        public CustomAI(EntityCreature c, Class<? extends Entity> target) {
                            super(c, target, 1.0D, true);
                        }
                    }

                    public static class CustomRender extends RenderLiving {
                        public CustomRender(RenderManager rm) { super(rm, null, 0.5F); }
                        protected void rotateCorpse(CustomEntity e, float a, float b, float c) {
                            super.rotateCorpse(e, a, b, c);
                        }
                        protected void rotateCorpse(EntityLivingBase e, float a, float b, float c) {
                            this.rotateCorpse((CustomEntity) e, a, b, c);
                        }
                        @Override protected ResourceLocation getEntityTexture(Entity e) { return null; }
                    }

                    public static class CustomTile extends TileEntity {
                        @Override public net.minecraft.network.Packet getDescriptionPacket() {
                            return super.getDescriptionPacket();
                        }
                    }

                    public static class CustomItemBlock extends ItemBlock {
                        public CustomItemBlock(Block b) { super(b); }
                    }

                    public static class CustomDirectionalBlock extends BlockDirectional {
                        public CustomDirectionalBlock() { super(net.minecraft.block.material.Material.rock); }
                        public Object facingProp() { return BlockDirectional.FACING; }
                    }

                    public static class CustomFluidBlock extends net.minecraftforge.fluids.BlockFluidFinite {
                        public CustomFluidBlock(net.minecraftforge.fluids.Fluid f) { super(f, net.minecraft.block.material.Material.lava); }
                        @Override public int getMaxRenderHeightMeta() { return 16; }
                    }

                    public static void registerViaHelper(Block b, Class<? extends ItemBlock> cls, String name) {
                        GameRegistry.registerBlock(b, cls, name);
                    }

                    public static class CustomBreakingFx extends EntityBreakingFX {
                        protected CustomBreakingFx(World w, double x, double y, double z, net.minecraft.item.Item item) {
                            super(w, x, y, z, item);
                        }
                    }

                    public static class CustomBiome extends BiomeGenBase {
                        public CustomBiome(int id) {
                            super(id);
                            this.setHeight(new Height(0.2F, 0.2F));
                            this.setTemperatureRainfall(0.7F, 0.6F);
                            this.setBiomeName("Arcane Grove");
                            this.setColor(0x112233);
                            this.setDisableRain();
                        }

                        @Override
                        public WorldGenAbstractTree genBigTreeChance(Random rand) {
                            return null;
                        }
                    }

                    public void exerciseApis(
                        World world, BlockPos pos, IBlockState state, EntityPlayer player,
                        EntitySlime slime, PathNavigateGround nav, InventoryCrafting inv,
                        ShapedRecipes shaped, ShapelessRecipes shapeless, ItemStack stack,
                        WorldProvider provider, Minecraft mc, ItemRenderer ir,
                        AbstractClientPlayer clientPlayer, EntityPlayerSP sp, LayerBipedArmor armorLayer,
                        ModelBiped biped, BlockFalling falling, TileEntity tile,
                        IRegistry<ResourceLocation, Object> registry, JarFile jarFile
                    ) throws Exception {
                        world.playSound(0.0, 64.0, 0.0, "example:sound", 1.0F, 1.0F, false);
                        Object pkt = new S29PacketSoundEffect("example:sound", 0.0, 64.0, 0.0, 1.0F, 1.0F);
                        boolean push = BlockPistonBase.canPush(Blocks.stone, world, pos, EnumFacing.UP, false);
                        Vec3 cam = ActiveRenderInfo.getPosition();
                        int col = Blocks.stone.getBlockColor() + state.getBlock().getRenderColor(state);
                        int dmg = state.getBlock().getDamageValue(world, pos);
                        boolean spwn = state.getBlock().canCreatureSpawn(world, pos, EntityLiving.SpawnPlacementType.ON_GROUND);
                        slime.setSlimeSize(2);
                        int fort = EnchantmentHelper.getFortuneModifier(player);
                        int prot = EnchantmentHelper.getEnchantmentModifierDamage(new ItemStack[]{stack}, DamageSource.generic);
                        String suf = provider.getInternalNameSuffix();
                        ItemStack crafted = CraftingManager.getInstance().findMatchingRecipe(inv, world);
                        ItemStack[] rem = CraftingManager.getInstance().func_180303_b(inv, world);
                        CraftingManager.getInstance().addRecipe((IRecipe) shaped);
                        ItemStack s1 = shaped.recipeItems[0];
                        ItemStack s2 = shapeless.recipeItems.get(0);
                        IChunkProvider cp = world.getChunkProvider();
                        while (cp != null && cp instanceof ChunkProviderServer) {
                            cp = ((ChunkProviderServer) cp).serverChunkGenerator;
                        }
                        if (cp instanceof ChunkProviderGenerate) {
                            MapGenVillage v = ((ChunkProviderGenerate) cp).villageGenerator;
                            BlockPos vp = v.getClosestStrongholdPos(world, pos);
                        } else if (cp instanceof ChunkProviderFlat) {
                            for (Object o : ((ChunkProviderFlat) cp).structureGenerators) {}
                        }
                        mc.entityRenderer.renderWorldDirections(0.0F);
                        float ep = ir.equippedProgress + ir.prevEquippedProgress;
                        ir.setLightMapFromPlayer(clientPlayer);
                        ir.rotateWithPlayerRotations(sp, 0.0F);
                        ir.renderPlayerArm(clientPlayer, ep, 0.0F);
                        ItemStack chest = armorLayer.getCurrentArmor(player, 2);
                        armorLayer.setModelPartVisible(biped, 2);
                        ResourceLocation tex = armorLayer.getArmorResource(player, stack, 2, null);
                        String uuid = PreYggdrasilConverter.getStringUUIDFromName("Notch");
                        int chunks = world.activeChunkSet.size();
                        boolean avoids = nav.getAvoidsWater();
                        boolean fall = BlockFalling.canFallInto(world, pos);
                        falling.onEndFalling(world, pos);
                        EntityList.EntityEggInfo egg = new EntityList.EntityEggInfo(99, 0, 1);
                        List<String> tip = stack.getTooltip(player, false);
                        player.riddenByEntity = null;
                        player.addToPlayerScore(player, 5);
                        player.addRandomDrop();
                        world.notifyBlockOfStateChange(pos, Blocks.stone);
                        stack.onBlockDestroyed(world, Blocks.stone, pos, player);
                        Object dp = tile.getDescriptionPacket();
                        Class<?> cls = EntityList.getClassFromID(99);
                        LongHashMap<String> lhm = new LongHashMap<String>();
                        lhm.add(1L, "ok");
                        EntityFX lava = new EntityLavaFX.Factory().getEntityFX(0, world, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
                        CustomBiome biome = new CustomBiome(192);
                        BiomeDictionary.registerBiomeType(biome, BiomeDictionary.Type.FROZEN, BiomeDictionary.Type.DESERT);
                        ModAccessTransformer.addJar(jarFile);
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val cp = realSourceClasspath()
            if (cp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", cp)

            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())

            val out = Files.readString(pkg.resolve("Phase4Sample.java"))
            assertTrue("LegacySounds.LegacySoundType" in out, out)
            assertFalse("getServer()" in out, "EntityFX subclass must not inherit ICommandSender#getServer: $out")
            assertTrue("getOverrides()" in out, "Anonymous IBakedModel missing getOverrides(): $out")
            assertTrue("((Object) this) instanceof" in out, out)
            assertTrue("LegacyParticles.setNoClip(this, true)" in out, out)
            assertTrue("this.isAlive()" in out, out)
            assertTrue("super.playSound(" in out, out)
            assertTrue("legacyNameOf(" in out, out)
            assertTrue("super.travel(" in out, out)
            assertTrue("LegacyEntities.setSlimeSize(slime, 2)" in out, out)
            assertTrue("ChunkGeneratorOverworld" in out, out)
            assertFalse("ChunkGeneratorEnd" in out, out)
            assertTrue("Object cp = world.getChunkProvider();" in out, out)
            assertTrue("CraftingManager.findMatchingResult" in out, out)
            assertTrue("LegacyGameRegistry.getRecipeItemStackArray" in out, out)
            assertTrue("LegacyGameRegistry.getRecipeItemStackList" in out, out)
            assertTrue("LegacyModels.renderPlayerArm" in out, out)
            assertTrue("LegacyEntities.equipmentSlot" in out, out)
            assertTrue("ITooltipFlag.TooltipFlags.NORMAL" in out, out)
            assertTrue("BlockFalling.canFallThrough" in out, out)
            assertTrue("LegacyEntities.newEntityEggInfo(99, 0, 1)" in out, out)
            assertTrue("LegacyWorlds.notifyBlockOfStateChange(world, pos, Blocks.STONE)" in out, out)
            assertTrue("stack.onBlockDestroyed(world, world.getBlockState(pos), pos, player)" in out, out)
            assertTrue("super.getUpdatePacket()" in out, out)
            assertTrue("tile.getUpdatePacket()" in out, out)
            assertTrue("extends BlockHorizontal" in out, out)
            assertTrue("BlockHorizontal.FACING" in out, out)
            assertFalse("BlockDirectional" in out, out)
            assertTrue("getMaxRenderHeightMeta__modporter189()" in out, out)
            assertTrue("m > 15 ? 15 : m" in out, out)
            assertTrue("LegacyEntities.getClassFromId(99)" in out, out)
            assertTrue("net.minecraft.util.registry.IRegistry" in out, out)
            assertTrue("extends ParticleBreaking" in out, out)
            assertTrue("new ParticleLava.Factory().createParticle(" in out, out)
            assertTrue("LegacyLongHashMap<String>" in out, out)
            assertTrue("extends Biome" in out, out)
            assertTrue("LegacyBiomes.createProperties(id)" in out, out)
            assertTrue("LegacyBiomes.initBiome(this, id, true)" in out, out)
            assertTrue("LegacyBiomes.setHeight(this, new com.example.mod.modporter1122.LegacyBiomes.Height(0.2F, 0.2F))" in out, out)
            assertTrue("LegacyBiomes.setBiomeName(this, \"Arcane Grove\")" in out, out)
            assertTrue("LegacyBiomes.setDisableRain(this)" in out, out)
            assertTrue("getRandomTreeFeature(java.util.Random a0)" in out, out)
            assertTrue("LegacyBiomeDictionary.registerBiomeType(biome, net.minecraftforge.common.BiomeDictionary.Type.SNOWY, net.minecraftforge.common.BiomeDictionary.Type.SANDY)" in out, out)
            assertTrue("LegacyWorlds.addModAccessTransformerJar(jarFile)" in out, out)

            // Verify zero duplicate rotateCorpse->applyRotations bridge in CustomRender
            assertTrue(Regex("""protected void applyRotations\(""").findAll(out).count() == 1, out)

            val atCfg = Files.readString(dir.resolve("src/main/resources/META-INF/modporter_at.cfg"))
            assertTrue("field_187469_f" in atCfg, atCfg)
            assertTrue("func_187456_a" in atCfg, atCfg)
            assertTrue("func_70799_a(IZ)V" in atCfg, atCfg)
            assertTrue("field_186005_x" in atCfg, atCfg)
            assertTrue("field_76791_y" in atCfg, atCfg)
            assertTrue("field_190017_n" in atCfg, atCfg)

            val compatDir = pkg.resolve("modporter1122")
            val regText = Files.readString(compatDir.resolve("LegacyGameRegistry.java"))
            assertTrue("if (itemClass == com.example.mod.Phase4Sample.CustomItemBlock.class) { return new com.example.mod.Phase4Sample.CustomItemBlock(block); }" in regText, regText)
            val entitiesCompat = Files.readString(compatDir.resolve("LegacyEntities.java"))
            assertFalse("EntityList.getClassFromID" in entitiesCompat, entitiesCompat)
            assertFalse("EntityList.getClassFromName" in entitiesCompat, entitiesCompat)
            assertFalse("EntityList.getID(" in entitiesCompat, entitiesCompat)
            val soundsCompat = Files.readString(compatDir.resolve("LegacySounds.java"))
            assertFalse(".getSoundName()" in soundsCompat, soundsCompat)
            assertTrue("@net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.CLIENT)" in soundsCompat, soundsCompat)
            val biomesCompat = Files.readString(compatDir.resolve("LegacyBiomes.java"))
            assertFalse(".getBiomeName()" in biomesCompat, biomesCompat)
            assertTrue("biome.biomeName" in biomesCompat, biomesCompat)
            val worldsCompat = Files.readString(compatDir.resolve("LegacyWorlds.java"))
            assertTrue("@net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.CLIENT)" in worldsCompat, worldsCompat)
            Files.walk(compatDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { f ->
                    val txt = Files.readString(f)
                    assertFalse("java.lang.reflect" in txt, "Reflection found in $f")
                    assertFalse("Class.forName" in txt, "Class.forName found in $f")
                    assertFalse("ReflectionHelper" in txt, "ReflectionHelper found in $f")
                    assertFalse("ObfuscationReflectionHelper" in txt, "ObfuscationReflectionHelper found in $f")
                    assertFalse("Unsafe" in txt, "Unsafe found in $f")
                    assertFalse("setAccessible" in txt, "setAccessible found in $f")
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
    fun `migrates stage 7c particles interface bridges inventory assign dynamic lookup dimensions and structures`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = createTempDirectory("fg189-stage7c-stepb")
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
                import net.minecraftforge.fml.common.Mod;
                @Mod(modid = "example", version = "1.0")
                public class ExampleMod {}
            """.trimIndent())
            Files.writeString(pkg.resolve("Stage7cSample.java"), """
                package com.example.mod;

                import java.io.IOException;
                import java.lang.reflect.Method;
                import java.util.Collections;
                import java.util.EnumSet;
                import java.util.List;
                import java.util.Random;
                import net.minecraft.block.Block;
                import net.minecraft.block.BlockPistonBase;
                import net.minecraft.block.BlockRedstoneDiode;
                import net.minecraft.block.material.MapColor;
                import net.minecraft.block.material.Material;
                import net.minecraft.block.properties.PropertyEnum;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.client.particle.EntityFX;
                import net.minecraft.client.renderer.BlockRendererDispatcher;
                import net.minecraft.client.renderer.entity.RenderManager;
                import net.minecraft.client.renderer.texture.TextureAtlasSprite;
                import net.minecraft.enchantment.EnchantmentHelper;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.EntityLiving;
                import net.minecraft.entity.EntityLivingBase;
                import net.minecraft.entity.EnumCreatureType;
                import net.minecraft.entity.ai.EntityMoveHelper;
                import net.minecraft.entity.monster.EntityMob;
                import net.minecraft.entity.monster.EntitySlime;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.init.Blocks;
                import net.minecraft.inventory.InventoryCrafting;
                import net.minecraft.item.EnumDyeColor;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemStack;
                import net.minecraft.item.crafting.IRecipe;
                import net.minecraft.nbt.NBTTagCompound;
                import net.minecraft.pathfinding.PathPoint;
                import net.minecraft.util.AxisAlignedBB;
                import net.minecraft.util.BlockPos;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.IProgressUpdate;
                import net.minecraft.util.MovingObjectPosition;
                import net.minecraft.util.ResourceLocation;
                import net.minecraft.world.IBlockAccess;
                import net.minecraft.world.World;
                import net.minecraft.world.WorldProvider;
                import net.minecraft.world.biome.BiomeGenBase;
                import net.minecraft.world.biome.WorldChunkManagerHell;
                import net.minecraft.world.chunk.Chunk;
                import net.minecraft.world.chunk.IChunkProvider;
                import net.minecraft.world.gen.structure.StructureBoundingBox;
                import net.minecraft.world.gen.structure.StructureComponent;
                import net.minecraft.world.pathfinder.NodeProcessor;
                import net.minecraftforge.client.model.IModel;
                import net.minecraftforge.client.model.ModelLoaderRegistry;
                import net.minecraftforge.common.DimensionManager;
                import net.minecraftforge.event.ForgeEventFactory;
                import net.minecraftforge.event.entity.player.PlayerInteractEvent;
                import net.minecraftforge.fml.relauncher.ReflectionHelper;

                public class Stage7cSample {
                    public interface SubRecipe extends IRecipe {
                        @Override
                        ItemStack[] getRemainingItems(InventoryCrafting inv);
                    }

                    public static class ClassFx extends EntityFX {
                        public static ClassFx make(World w) { return new ClassFx(w, 0, 0, 0); }
                        protected ClassFx(World w, double x, double y, double z) {
                            super(w, x, y, z);
                        }
                        public void tickFx(TextureAtlasSprite sprite, Entity e, BlockPos pos) {
                            this.noClip = true;
                            boolean nc = this.noClip;
                            this.particleIcon = sprite;
                            TextureAtlasSprite cur = this.particleIcon;
                            this.isDead = false;
                            boolean dead = this.isDead;
                            this.lastTickPosX = 1.0;
                            double lx = this.lastTickPosX;
                            this.rotationYaw = 90.0F;
                            float ry = this.rotationYaw;
                            this.rotationPitch = 45.0F;
                            float rp = this.rotationPitch;
                            this.pushOutOfBlocks(posX, posY, posZ);
                            AxisAlignedBB box = this.getEntityBoundingBox();
                            double d1 = this.getDistanceSqToEntity(e);
                            double d2 = this.getDistanceSq(1.0, 2.0, 3.0);
                            double d3 = this.getDistanceSqToCenter(pos);
                            EntityPlayer p = this.worldObj.getClosestPlayerToEntity(this, 8.0);
                            this.worldObj.playSoundAtEntity(this, "random.orb", 1.0F, 1.0F);
                            this.setAngles(10.0F, 20.0F);
                        }
                    }

                    public static class AngledFx extends EntityFX {
                        protected AngledFx(World w, double x, double y, double z) { super(w, x, y, z); }
                        @Override public void setAngles(float yaw, float pitch) {}
                    }

                    public static class CustomDimProvider extends WorldProvider {
                        @Override
                        public void registerWorldChunkManager() {
                            this.worldChunkMgr = new WorldChunkManagerHell(BiomeGenBase.plains, 0.0F);
                            this.dimensionId = 7;
                        }
                        @Override
                        public IChunkProvider createChunkGenerator() {
                            return new CustomChunkProvider();
                        }
                        @Override
                        public String getDimensionName() { return "Arcane"; }
                    }

                    public static class CustomChunkProvider implements IChunkProvider {
                        @Override public boolean chunkExists(int x, int z) { return true; }
                        @Override public Chunk provideChunk(int x, int z) { return null; }
                        @Override public Chunk provideChunk(BlockPos pos) { return null; }
                        @Override public void populate(IChunkProvider p, int x, int z) {}
                        @Override public boolean populateChunk(IChunkProvider p, Chunk c, int x, int z) { return false; }
                        @Override public boolean saveChunks(boolean b, IProgressUpdate u) { return false; }
                        @Override public boolean unloadQueuedChunks() { return false; }
                        @Override public boolean canSave() { return false; }
                        @Override public String makeString() { return "Custom"; }
                        @Override public List<BiomeGenBase.SpawnListEntry> getPossibleCreatures(EnumCreatureType c, BlockPos p) { return Collections.emptyList(); }
                        @Override public BlockPos getStrongholdGen(World w, String s, BlockPos p) { return null; }
                        @Override public int getLoadedChunkCount() { return 0; }
                        @Override public void recreateStructures(Chunk c, int x, int z) {}
                        @Override public void saveExtraData() {}
                    }

                    public static class CustomNodeProcessor extends NodeProcessor {
                        @Override public void initProcessor(IBlockAccess access, Entity ent) { super.initProcessor(access, ent); }
                        @Override public PathPoint getPathPointTo(Entity ent) { return null; }
                        @Override public PathPoint getPathPointToCoords(Entity ent, double x, double y, double z) { return null; }
                        @Override public int findPathOptions(PathPoint[] opts, Entity ent, PathPoint cur, PathPoint target, float maxDist) { return 0; }
                    }

                    public static class CustomStructure extends StructureComponent {
                        @Override protected void writeStructureToNBT(NBTTagCompound tagCompound) {}
                        @Override protected void readStructureFromNBT(NBTTagCompound tagCompound) {}
                        @Override public boolean addComponentParts(World worldIn, Random randomIn, StructureBoundingBox structureBoundingBoxIn) {
                            int m = this.getMetadataWithOffset(Blocks.oak_stairs, 2);
                            this.placeDoorCurrentPosition(worldIn, structureBoundingBoxIn, randomIn, 1, 1, 0, EnumFacing.NORTH);
                            return this.generateChestContents(worldIn, structureBoundingBoxIn, randomIn, 0, 0, 0, Collections.emptyList(), 1);
                        }
                    }

                    public static class CustomSlime extends EntitySlime {
                        public CustomSlime(World w) { super(w); }
                        @Override public void setSlimeSize(int size) { super.setSlimeSize(size); }
                        @Override public void moveFlying(float strafe, float forward, float friction) { super.moveFlying(strafe, forward, friction); }
                    }

                    public static class CustomMob extends EntityMob {
                        public CustomMob(World w) { super(w); }
                        @Override protected float updateRotation(float a, float b, float c) { return a; }
                    }

                    public static class CustomBlock extends Block {
                        public static final PropertyEnum<EnumDyeColor> COLOR = PropertyEnum.create("color", EnumDyeColor.class);
                        public CustomBlock() { super(Material.rock); }
                        @Override public int getMixedBrightnessForBlock(IBlockAccess w, BlockPos p) { return 0; }
                        @Override public int getExpDrop(IBlockAccess w, BlockPos p, int fortune) { return 1; }
                        @Override public boolean canBeReplacedByLeaves(IBlockAccess w, BlockPos p) { return true; }
                        @Override public boolean isAir(IBlockAccess w, BlockPos p) { return false; }
                        @Override public int getLightOpacity(IBlockAccess w, BlockPos p) { return 0; }
                        @Override public int getComparatorInputOverride(World w, BlockPos p) { return 0; }
                        @Override protected ItemStack createStackedBlock(IBlockState state) { return null; }
                    }

                    public static class CustomMaterial extends Material {
                        public CustomMaterial(MapColor c) { super(c); }
                        @Override public int getMaterialMobility() { return 1; }
                    }

                    public static ItemStack createStacked(IBlockState state) throws Exception {
                        Method m = ReflectionHelper.findMethod(Block.class, state.getBlock(), new String[] { "createStackedBlock", "func_180643_i", "i" }, IBlockState.class);
                        return (ItemStack) m.invoke(state.getBlock(), state);
                    }

                    public static void exerciseMore(
                        World world, BlockPos pos, IBlockState state, EntityPlayer player,
                        Item item, ItemStack stack, EntityLivingBase elb, EntityMoveHelper mh,
                        RenderManager rm, BlockRendererDispatcher brd, BlockRedstoneDiode diode,
                        MovingObjectPosition mop, AxisAlignedBB bb, AngledFx angledFx
                    ) {
                        ItemStack[] backup = null;
                        backup = player.inventory.armorInventory;
                        DimensionManager.registerProviderType(7, CustomDimProvider.class, false);
                        DimensionManager.registerDimension(7, 7);
                        double minX = state.getBlock().getBlockBoundsMinX();
                        int bright = state.getBlock().getMixedBrightnessForBlock(world, pos);
                        boolean solid = state.getBlock().isBlockSolid(world, pos, EnumFacing.UP);
                        EnumFacing face = BlockPistonBase.getFacingFromEntity(world, pos, elb);
                        boolean sameDiode = diode.isAssociated(Blocks.unpowered_repeater);
                        MapColor dyeColor = EnumDyeColor.BLUE.getMapColor();
                        MapColor propColor = state.getValue(CustomBlock.COLOR).getMapColor();
                        boolean mhUpd = mh.isUpdating();
                        rm.renderEntityWithPosYaw(player, 0.0, 0.0, 0.0, 0.0F, 0.0F);
                        brd.getModelFromBlockState(state, world, pos);
                        float str = item.getStrVsBlock(stack, null);
                        boolean silk = EnchantmentHelper.getSilkTouchModifier(elb);
                        ItemStack bkt = ForgeEventFactory.onBucketUse(player, world, stack, mop);
                        ForgeEventFactory.onPlayerInteract(player, PlayerInteractEvent.Action.RIGHT_CLICK_BLOCK, world, pos, EnumFacing.UP);
                        ForgeEventFactory.onNeighborNotify(world, pos, state, EnumSet.of(EnumFacing.UP));
                        List<AxisAlignedBB> boxes = world.getCollisionBoxes(bb);
                        Block ground = world.getGroundAboveSeaLevel(pos);
                        angledFx.setAngles(30.0F, 60.0F);
                        try { IModel im = ModelLoaderRegistry.getModel(new ResourceLocation("example:block/test")); } catch (IOException ignored) {}
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val cp = realSourceClasspath()
            if (cp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", cp)

            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())

            val out = Files.readString(pkg.resolve("Stage7cSample.java"))
            assertTrue("default net.minecraft.util.NonNullList<net.minecraft.item.ItemStack> getRemainingItems(" in out, out)
            assertFalse("abstract default" in out, out)
            assertTrue("LegacyParticles.setNoClip(this, true)" in out, out)
            assertTrue("LegacyParticles.setParticleIcon(this, sprite)" in out, out)
            assertTrue("LegacyParticles.distanceSq(this, e)" in out, out)
            assertTrue("LegacyWorlds.getClosestPlayer(this.world, this, 8.0)" in out, out)
            assertTrue("LegacySounds.playAtEntity(this.world, this, \"random.orb\", 1.0F, 1.0F)" in out, out)
            assertTrue("LegacyItemStacks.toArray(player.inventory.armorInventory)" in out, out)
            assertFalse("findMethod" in out, "Expected reflection findMethod removal: $out")
            assertFalse(".invoke(" in out, "Expected reflection invoke removal: $out")
            assertTrue(".getSilkTouchDrop(state)" in out, out)
            assertTrue("this.setDimension(7)" in out, out)
            assertTrue("BiomeProviderSingle(" in out, out)
            assertTrue("LegacyWorlds.asChunkGenerator(" in out, out)
            assertTrue("getDimensionType()" in out, out)
            assertTrue("isChunkGeneratedAt(int a0, int a1)" in out, out)
            assertTrue("getPathNodeType(" in out, out)
            assertTrue("getStart()" in out, out)
            assertTrue("LegacyChestGenHooks.generateChestContents(this," in out, out)
            assertTrue("LegacyWorlds.getMetadataWithOffset(this, Blocks.OAK_STAIRS, 2)" in out, out)
            assertTrue("public void setSlimeSize(int a0, boolean a1)" in out, out)
            assertTrue("super.moveRelative(strafe, 0.0F, forward, friction)" in out, out)
            assertTrue("LegacyModels.renderEntityWithPosYaw(rm, player, 0.0, 0.0, 0.0, 0.0F, 0.0F)" in out, out)
            assertTrue("brd.getModelForState(state)" in out, out)
            assertTrue("item.getDestroySpeed(stack," in out && "LegacyWorlds.defaultStateOrAir(null)" in out, out)
            assertTrue("EnchantmentHelper.getMaxEnchantmentLevel(net.minecraft.init.Enchantments.SILK_TOUCH, elb) > 0" in out, out)
            assertTrue("LegacyPlayerInteract.onBucketUse(" in out, out)
            assertTrue("LegacyPlayerInteract.firePlayerInteract(" in out, out)
            assertTrue("ForgeEventFactory.onNeighborNotify(world, pos, state, EnumSet.of(EnumFacing.UP), false)" in out, out)
            assertTrue("world.getCollisionBoxes(null, bb)" in out, out)
            assertTrue("world.getGroundAboveSeaLevel(pos).getBlock()" in out, out)
            assertTrue("LegacyEntities.noop()" in out, out)
            assertFalse(".turn(" in out, out)
            assertTrue("MapColor.getBlockColor(state.getValue(CustomBlock.COLOR))" in out, out)
            assertFalse(".getMapColor()" in out, out)
            assertTrue("public net.minecraft.item.ItemStack getSilkTouchDrop(" in out, out)
            assertFalse("protected net.minecraft.item.ItemStack getSilkTouchDrop(" in out, out)
            assertTrue("this.generateDoor(worldIn, structureBoundingBoxIn, randomIn, 1, 1, 0, EnumFacing.NORTH, (net.minecraft.block.BlockDoor) net.minecraft.init.Blocks.OAK_DOOR)" in out, out)
            assertFalse("@Override\n        protected float updateRotation" in out.replace("\r\n", "\n"), out)
            assertTrue("angledFx.setAngles(30.0F, 60.0F)" in out, out)
            assertTrue("LegacyModels.getModel(new ResourceLocation(\"example:block/test\"))" in out, out)
            assertFalse("ModelLoaderRegistry.getModel(" in out, out)

            val atCfg = Files.readString(dir.resolve("src/main/resources/META-INF/modporter_at.cfg"))
            listOf(
                "field_190017_n",
                "field_187119_C",
                "field_187133_m",
                "field_74885_f",
                "func_74865_a",
                "func_180643_i"
            ).forEach { expectedAt ->
                assertTrue(expectedAt in atCfg, "Missing AT $expectedAt in:\n$atCfg")
            }

            val compatDir = pkg.resolve("modporter1122")
            assertTrue(Files.isRegularFile(compatDir.resolve("LegacyParticles.java")))
            val particlesCompat = Files.readString(compatDir.resolve("LegacyParticles.java"))
            assertTrue("@net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.CLIENT)" in particlesCompat, particlesCompat)
            Files.walk(compatDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { f ->
                    val txt = Files.readString(f)
                    assertFalse("java.lang.reflect" in txt, "Reflection found in $f")
                    assertFalse("Class.forName" in txt, "Class.forName found in $f")
                    assertFalse("ReflectionHelper" in txt, "ReflectionHelper found in $f")
                    assertFalse("ObfuscationReflectionHelper" in txt, "ObfuscationReflectionHelper found in $f")
                    assertFalse("Unsafe" in txt, "Unsafe found in $f")
                    assertFalse("setAccessible" in txt, "setAccessible found in $f")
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
    fun `guards client-only events, avoids client-only player or sheep methods, promotes init item reg, and defers transitive model or render helpers`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = Files.createTempDirectory("modporter-1122-sideonly-fml-")
        try {
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript { dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' } }
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft { version = "1.8.9-11.15.1.2318"; mappings = "stable_22" }
            """.trimIndent())
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("ModItems.java"), """
                package com.example.mod;
                import net.minecraft.item.Item;
                import net.minecraftforge.fml.common.registry.GameRegistry;
                public class ModItems {
                    public static Item MY_ITEM;
                    public static void init() {
                        MY_ITEM = new Item();
                        GameRegistry.registerItem(MY_ITEM, "my_item");
                    }
                }
            """.trimIndent())
            Files.writeString(pkg.resolve("ClientRenderers.java"), """
                package com.example.mod;
                import net.minecraft.client.Minecraft;
                import net.minecraft.entity.monster.EntityZombie;
                import net.minecraft.client.renderer.entity.Render;
                import net.minecraft.init.Blocks;
                import net.minecraftforge.fml.client.registry.RenderingRegistry;
                public class ClientRenderers {
                    public void registerAllModels() {
                        Minecraft.getMinecraft().getRenderItem().getItemModelMesher();
                        this.setupSubModels();
                        this.setupEntities();
                    }
                    public void setupSubModels() {
                        Minecraft.getMinecraft().getRenderItem().getItemModelMesher().getModelManager().getBlockModelShapes().registerBuiltInBlocks(Blocks.chest);
                    }
                    public void setupEntities() {
                        RenderingRegistry.registerEntityRenderingHandler(EntityZombie.class, (Render) null);
                        Minecraft.getMinecraft().getRenderManager();
                    }
                }
            """.trimIndent())
            Files.writeString(pkg.resolve("SideSafetyMod.java"), """
                package com.example.mod;
                import net.minecraft.entity.passive.EntitySheep;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.item.EnumDyeColor;
                import net.minecraft.item.ItemStack;
                import net.minecraftforge.event.entity.player.ItemTooltipEvent;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.fml.common.event.FMLInitializationEvent;
                import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
                import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
                @Mod(modid = "sidesafetymod", version = "1.0")
                public class SideSafetyMod {
                    public static ClientRenderers proxy = new ClientRenderers();
                    @Mod.EventHandler
                    public void preInit(FMLPreInitializationEvent event) {}
                    @Mod.EventHandler
                    public void init(FMLInitializationEvent event) {
                        ModItems.init();
                        proxy.registerAllModels();
                    }
                    @SubscribeEvent
                    public void onTooltip(ItemTooltipEvent event) {
                        ItemStack stack = event.entityPlayer.inventory.armorItemInSlot(0);
                        float[] rgb = EntitySheep.getDyeRgb(EnumDyeColor.RED);
                        if (stack != null && rgb.length > 0) {}
                    }
                    public static class CustomAxe extends net.minecraft.item.ItemAxe {
                        public CustomAxe(net.minecraft.item.Item.ToolMaterial mat) {
                            super(mat);
                        }
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val cp = realSourceClasspath()
            if (cp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", cp)

            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())
            val fmlRes = Forge189To1122FmlPass().apply(dir)
            assertTrue(fmlRes.errors.isEmpty(), fmlRes.errors.toString())

            val modText = Files.readString(pkg.resolve("SideSafetyMod.java"))
            assertTrue("@net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.CLIENT)" in modText, modText)
            assertTrue("LegacyInventory.armorItemInSlot(event.getEntityPlayer().inventory, 0)" in modText, modText)
            assertTrue(".getColorComponentValues()" in modText, modText)
            assertFalse("armorItemInSlot(0)" in modText, modText)
            assertFalse("EntitySheep.getDyeRgb" in modText, modText)
            assertTrue("LegacyItemStacks.axeDamage(mat)" in modText, modText)
            assertTrue("LegacyItemStacks.axeSpeed(mat)" in modText, modText)

            val preSlice = modText.substringAfter("void preInit(").substringBefore("void init(")
            val initSlice = modText.substringAfter("void init(").substringBefore("@SubscribeEvent")
            assertTrue("ModItems.init();" in preSlice, preSlice)
            assertTrue(preSlice.indexOf("ModItems.init();") < preSlice.indexOf("onModelRegistry("), preSlice)
            assertFalse("ModItems.init();" in initSlice, initSlice)

            val clientText = Files.readString(pkg.resolve("ClientRenderers.java"))
            val subSlice = clientText.substringAfter("void setupSubModels(").substringBefore("void setupEntities(")
            val entSlice = clientText.substringAfter("void setupEntities(")
            assertTrue("LegacyModels.onRenderManagerReady(" in subSlice, subSlice)
            assertTrue("LegacyModels.onRenderManagerReady(" in entSlice, entSlice)

            val compatDir = pkg.resolve("modporter1122")
            val invCompat = Files.readString(compatDir.resolve("LegacyInventory.java"))
            assertTrue("inv.timesChanged" in invCompat, invCompat)
            assertFalse("inv.getTimesChanged()" in invCompat, invCompat)
            assertTrue("armorItemInSlot(InventoryPlayer inv, int slot)" in invCompat, invCompat)

            val modelsCompat = Files.readString(compatDir.resolve("LegacyModels.java"))
            assertTrue("RenderingRegistry.loadEntityRenderers(mc.getRenderManager().entityRenderMap)" in modelsCompat, modelsCompat)
            val stacksCompat = Files.readString(compatDir.resolve("LegacyItemStacks.java"))
            assertTrue("axeDamage(" in stacksCompat && "axeSpeed(" in stacksCompat, stacksCompat)

            val atCfg = Files.readString(dir.resolve("src/main/resources/META-INF/modporter_at.cfg"))
            assertTrue("field_194017_h" in atCfg, atCfg)
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `rewrites IModel null getDefaultState to identity and guards ISmartBlockModel handleBlockState nulls`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = Files.createTempDirectory("modporter-1122-imodel-state-")
        try {
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("CustomSampleModel.java"), """
                package com.example.mod;
                import java.util.Collection;
                import java.util.Collections;
                import java.util.List;
                import com.google.common.base.Function;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.client.renderer.block.model.BakedQuad;
                import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
                import net.minecraft.client.renderer.texture.TextureAtlasSprite;
                import net.minecraft.client.renderer.vertex.VertexFormat;
                import net.minecraft.client.resources.model.IBakedModel;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.ResourceLocation;
                import net.minecraftforge.client.model.IModel;
                import net.minecraftforge.client.model.IModelState;
                import net.minecraftforge.client.model.ISmartBlockModel;
                public class CustomSampleModel implements IModel {
                    private static final ResourceLocation ACHIEVEMENT_BG = new ResourceLocation("textures/gui/achievement/achievement_background.png");
                    private static final ResourceLocation ACHIEVEMENT_BG_NS = new ResourceLocation("minecraft:textures/gui/achievement/achievement_background.png");
                    @Override public Collection<ResourceLocation> getDependencies() { return Collections.emptyList(); }
                    @Override public Collection<ResourceLocation> getTextures() { return Collections.emptyList(); }
                    @Override public IBakedModel bake(IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter) { return new SampleBaked(); }
                    @Override public IModelState getDefaultState() { return null; }
                    public static class SampleBaked implements ISmartBlockModel {
                        @Override public IBakedModel handleBlockState(IBlockState state) { return this; }
                        @Override public List<BakedQuad> getFaceQuads(EnumFacing f) { return Collections.emptyList(); }
                        @Override public List<BakedQuad> getGeneralQuads() { return Collections.emptyList(); }
                        @Override public boolean isAmbientOcclusion() { return false; }
                        @Override public boolean isGui3d() { return false; }
                        @Override public boolean isBuiltInRenderer() { return false; }
                        @Override public TextureAtlasSprite getParticleTexture() { return null; }
                        @Override public ItemCameraTransforms getItemCameraTransforms() { return ItemCameraTransforms.DEFAULT; }
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val cp = realSourceClasspath()
            if (cp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", cp)

            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())
            val fmlRes = Forge189To1122FmlPass().apply(dir)
            assertTrue(fmlRes.errors.isEmpty(), fmlRes.errors.toString())

            val ported = Files.readString(pkg.resolve("CustomSampleModel.java"))
            assertTrue("return net.minecraftforge.common.model.TRSRTransformation.identity();" in ported, ported)
            assertTrue("LegacyModels.invokeSmartBlockModel(this::handleBlockState, this, a0, a1, a2)" in ported, ported)
            assertTrue("\"textures/gui/toasts.png\"" in ported, ported)
            assertTrue("\"minecraft:textures/gui/toasts.png\"" in ported, ported)
            assertTrue("achievement_background.png" !in ported, ported)

            val modelsCompat = Files.readString(dir.resolve("src/main/java/com/modporter1122/LegacyModels.java"))
            assertTrue("Function<IBlockState, IBakedModel> handler" in modelsCompat, modelsCompat)
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `bridges Entity casts on non-EntityFX receivers to LegacyEntities and compiles`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = Files.createTempDirectory("modporter-1122-entity-cast-particle-")
        try {
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("SampleEntityCast.java"), """
                package com.example.mod;
                import java.util.ArrayList;
                import net.minecraft.entity.Entity;
                public class SampleEntityCast {
                    private final ArrayList rawList = new ArrayList();
                    public boolean checkDead(Object rawObj, Entity realEntity) {
                        if (((Entity) rawObj).isDead) {
                            ((Entity) rawObj).setDead();
                            return ((Entity) rawObj).isEntityAlive();
                        }
                        if (((Entity) realEntity).isDead) {
                            ((Entity) rawObj).isDead = true;
                        }
                        return ((Entity) rawList.get(0)).isDead;
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val cp = realSourceClasspath()
            if (cp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", cp)

            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())

            val ported = Files.readString(pkg.resolve("SampleEntityCast.java"))
            assertTrue("LegacyEntities.isDead(rawList.get(0))" in ported, ported)
            assertTrue("LegacyEntities.isDead(rawObj)" in ported, ported)
            assertTrue("LegacyEntities.setDead(rawObj)" in ported, ported)
            assertTrue("LegacyEntities.isEntityAlive(rawObj)" in ported, ported)
            assertTrue("LegacyEntities.setDead(rawObj, true)" in ported, ported)
            assertTrue("((Entity) realEntity).isDead" in ported, ported)

            val compatDir = dir.resolve("src/main/java/com/modporter1122")
            val compatFile = compatDir.resolve("LegacyEntities.java")
            val compatCode = Files.readString(compatFile)
            assertTrue("ClientParticles" in compatCode && "Particle" in compatCode, compatCode)
            assertTrue("import net.minecraft.client.particle.Particle;" !in compatCode, compatCode)

            val sliceIdx = compatCode.indexOf("public static boolean isDead(Object obj)")
            assertTrue(sliceIdx > 0, compatCode)

            val javac = ToolProvider.getSystemJavaCompiler()
            val outDir = Files.createTempDirectory("modporter-1122-entity-cast-compile-")
            val compileSrcDir = Files.createTempDirectory("modporter-1122-entity-cast-src-")
            try {
                val slicedEntities = compileSrcDir.resolve("LegacyEntities.java")
                Files.writeString(
                    slicedEntities,
                    "package com.modporter1122;\nimport net.minecraft.entity.Entity;\npublic final class LegacyEntities {\n" +
                        compatCode.substring(sliceIdx)
                )
                val errBuf = java.io.ByteArrayOutputStream()
                val rc = javac.run(
                    null, System.out, errBuf,
                    "-cp", tgtSdk.toString(),
                    "-d", outDir.toString(),
                    pkg.resolve("SampleEntityCast.java").toString(),
                    slicedEntities.toString()
                )
                assertTrue(rc == 0, "SampleEntityCast + LegacyEntities slice failed to compile (rc=$rc): ${errBuf.toString(StandardCharsets.UTF_8)}")
            } finally {
                outDir.toFile().deleteRecursively()
                compileSrcDir.toFile().deleteRecursively()
            }
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `bridges ItemStackHandler stacks and Block comparator and pick-item calls cleanly`() {
        val sdks = realSdkPair()
        assumeTrue(sdks != null, "Paired 1.8.9 and 1.12.2 SDK jars not staged")
        val (srcSdk, tgtSdk) = sdks!!
        val dir = Files.createTempDirectory("modporter-1122-stacks-block-calls-")
        try {
            val pkg = dir.resolve("src/main/java/com/example/mod")
            Files.createDirectories(pkg)
            Files.writeString(pkg.resolve("SampleStacksAndBlock.java"), """
                package com.example.mod;
                import net.minecraft.block.Block;
                import net.minecraft.block.material.Material;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemStack;
                import net.minecraft.util.BlockPos;
                import net.minecraft.world.World;
                import net.minecraftforge.items.ItemStackHandler;
                public class SampleStacksAndBlock extends Block {
                    public SampleStacksAndBlock() { super(Material.rock); }
                    public boolean checkComparator(Block other) {
                        return super.hasComparatorInputOverride() || other.hasComparatorInputOverride();
                    }
                    public Item pickItem(Block other, World world, BlockPos pos) {
                        Item a = super.getItem(world, pos);
                        return a != null ? a : other.getItem(world, pos);
                    }
                    public static class CustomHandler extends ItemStackHandler {
                        public CustomHandler(ItemStack[] backing) {
                            super(backing.length);
                            this.stacks = backing;
                        }
                        public ItemStack readFirst() {
                            return this.stacks.length > 0 ? this.stacks[0] : null;
                        }
                    }
                }
            """.trimIndent())

            System.setProperty("modporter.forge189.sourceSdk", srcSdk.toString())
            System.setProperty("modporter.forge189.targetSdk", tgtSdk.toString())
            val cp = realSourceClasspath()
            if (cp.isNotEmpty()) System.setProperty("modporter.forge189.sourceClasspath", cp)

            val typedRes = Forge189To1122TypedApiPass().apply(dir)
            assertTrue(typedRes.errors.isEmpty(), typedRes.errors.toString())

            val ported = Files.readString(pkg.resolve("SampleStacksAndBlock.java"))
            assertTrue("super.hasComparatorInputOverride(this.getDefaultState())" in ported, ported)
            assertTrue("other.hasComparatorInputOverride(other.getDefaultState())" in ported, ported)
            assertTrue("LegacyWorlds.itemFromStack(super.getItem(world, pos, world.getBlockState(pos)))" in ported, ported)
            assertTrue("LegacyWorlds.getItem(other, world, pos)" in ported, ported)
            assertTrue("this.stacks = com.modporter1122.LegacyInventory.wrapArray(backing);" in ported, ported)
            assertTrue("this.stacks.size() > 0" in ported, ported)
            assertTrue("this.stacks.get(0)" in ported, ported)

            val compatDir = dir.resolve("src/main/java/com/modporter1122")
            val worldsCode = Files.readString(compatDir.resolve("LegacyWorlds.java"))
            val worldsSliceIdx = worldsCode.indexOf("public static Item itemFromStack(ItemStack stack)")
            assertTrue(worldsSliceIdx > 0, worldsCode)
            val worldsEndIdx = worldsCode.indexOf("public static boolean canPistonPush(", worldsSliceIdx)
            assertTrue(worldsEndIdx > worldsSliceIdx, worldsCode)

            val invCode = Files.readString(compatDir.resolve("LegacyInventory.java"))
            val invSliceIdx = invCode.indexOf("public static NonNullList<ItemStack> wrapArray(")
            assertTrue(invSliceIdx > 0, invCode)

            val javac = ToolProvider.getSystemJavaCompiler()
            val outDir = Files.createTempDirectory("modporter-1122-stacks-compile-")
            val sliceDir = Files.createTempDirectory("modporter-1122-stacks-slice-")
            try {
                val slicedStacks = sliceDir.resolve("LegacyItemStacks.java")
                Files.writeString(
                    slicedStacks,
                    "package com.modporter1122;\nimport net.minecraft.item.ItemStack;\n" +
                        "public final class LegacyItemStacks { public static ItemStack nonNull(ItemStack s) { return s == null ? ItemStack.EMPTY : s; } }\n"
                )
                val slicedInv = sliceDir.resolve("LegacyInventory.java")
                Files.writeString(
                    slicedInv,
                    "package com.modporter1122;\nimport net.minecraft.item.ItemStack;\nimport net.minecraft.util.NonNullList;\n" +
                        "public final class LegacyInventory {\n" + invCode.substring(invSliceIdx)
                )
                val slicedWorlds = sliceDir.resolve("LegacyWorlds.java")
                Files.writeString(
                    slicedWorlds,
                    "package com.modporter1122;\nimport net.minecraft.block.Block;\nimport net.minecraft.init.Items;\n" +
                        "import net.minecraft.item.Item;\nimport net.minecraft.item.ItemStack;\nimport net.minecraft.util.math.BlockPos;\n" +
                        "import net.minecraft.world.World;\nimport net.minecraftforge.fml.common.FMLCommonHandler;\n" +
                        "import net.minecraftforge.fml.relauncher.Side;\nimport net.minecraftforge.fml.relauncher.SideOnly;\n" +
                        "public final class LegacyWorlds {\n" + worldsCode.substring(worldsSliceIdx, worldsEndIdx) + "\n}\n"
                )
                val errBuf = java.io.ByteArrayOutputStream()
                val rc = javac.run(
                    null, System.out, errBuf,
                    "-cp", tgtSdk.toString(),
                    "-d", outDir.toString(),
                    pkg.resolve("SampleStacksAndBlock.java").toString(),
                    slicedStacks.toString(),
                    slicedInv.toString(),
                    slicedWorlds.toString()
                )
                assertTrue(rc == 0, "SampleStacksAndBlock + sliced compat failed to compile (rc=$rc): ${errBuf.toString(StandardCharsets.UTF_8)}")
            } finally {
                outDir.toFile().deleteRecursively()
                sliceDir.toFile().deleteRecursively()
            }
        } finally {
            System.clearProperty("modporter.forge189.sourceSdk")
            System.clearProperty("modporter.forge189.targetSdk")
            System.clearProperty("modporter.forge189.sourceClasspath")
            dir.toFile().deleteRecursively()
        }
    }
}
