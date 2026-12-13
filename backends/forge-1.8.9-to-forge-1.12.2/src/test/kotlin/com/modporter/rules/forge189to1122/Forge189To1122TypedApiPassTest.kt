package com.modporter.rules.forge189to1122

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
            dir.toFile().deleteRecursively()
        }
    }
}
