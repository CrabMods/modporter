package com.modporter.rules.forge1165to1122

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Forge1165To1122RulesTest {
    @TempDir
    lateinit var temp: Path

    private fun runPipeline(files: Map<String, String>): Pair<Path, PipelineResult> {
        val dir = Files.createTempDirectory(temp, "f1165-1122-")
        for ((rel, content) in files) {
            val dst = dir.resolve(rel)
            Files.createDirectories(dst.parent)
            Files.writeString(dst, content, UTF_8)
        }
        val route = assertNotNull(MigrationRoutes.get("forge-1.16.5-to-forge-1.12.2"))
        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val passes = Forge1165To1122RulePackProvider().create(ctx, PipelineOptions())
        val pipeline = Pipeline(passes, dryRun = false, migrationContext = ctx)
        return dir to pipeline.run(dir)
    }

    private fun baseModsToml(modId: String = "samplemod", version: String = "\${file.jarVersion}", extra: String = ""): String = """
        modLoader="javafml"
        loaderVersion="[36,)"
        license="MIT"
        [[mods]]
        modId="$modId"
        version="$version"
        displayName="Sample Mod"
        authors="ModAuthor"
        description='''Sample Forge 1.16.5 mod'''
        [[dependencies.$modId]]
        modId="forge"
        mandatory=true
        versionRange="[36,)"
        ordering="NONE"
        side="BOTH"
        [[dependencies.$modId]]
        modId="minecraft"
        mandatory=true
        versionRange="[1.16.5,1.17)"
        ordering="NONE"
        side="BOTH"
        $extra
    """.trimIndent()

    private fun baseBuildGradle(extraDeps: String = "", extraRepos: String = ""): String = """
        buildscript {
            repositories { maven { url = 'https://maven.minecraftforge.net' }; mavenCentral() }
            dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '4.1.+', changing: true }
        }
        apply plugin: 'net.minecraftforge.gradle'
        version = '1.2.3'
        group = 'org.acme.samplemod'
        archivesBaseName = 'samplemod'
        repositories {
            mavenCentral()
            $extraRepos
        }
        minecraft { mappings channel: 'snapshot', version: '20210309-1.16.5' }
        dependencies {
            minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
            $extraDeps
        }
    """.trimIndent()

    @Test
    fun `route is registered as experimental single hop and class rename table is strictly injective`() {
        val route = assertNotNull(MigrationRoutes.get("forge-1.16.5-to-forge-1.12.2"))
        assertEquals(PlatformCoordinate("forge", "1.16.5"), route.source)
        assertEquals(PlatformCoordinate("forge", "1.12.2"), route.target)
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        assertEquals(1, plan.steps.size)
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan, allowExperimental = false) }

        val renames = Forge1165To1122TypedApiPass.loadClassRenames()
        assertTrue(renames.size >= 150, "Expected rich injective class rename table")
        assertEquals(renames.size, renames.values.toSet().size, "Class rename table must be strictly injective")
        assertEquals("net.minecraft.util.text.TextComponentString", renames["net.minecraft.util.text.StringTextComponent"])
        assertEquals("net.minecraft.nbt.NBTTagCompound", renames["net.minecraft.nbt.CompoundNBT"])
        assertFalse("net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent" in renames)
    }

    @Test
    fun `end to end project backports build metadata deferred register block item properties nbt text lang and recipes`() {
        val (dir, res) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.16.5\nforge_version=36.2.42\nmod_id=samplemod\n",
                "settings.gradle" to "rootProject.name = 'samplemod'\n",
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(),
                "src/main/resources/pack.mcmeta" to """{"pack":{"description":"Sample","pack_format":6}}""",
                "src/main/resources/assets/samplemod/lang/en_us.json" to """{"block.samplemod.test_block":"Test Block","item.samplemod.test_item":"Test Item"}""",
                "src/main/resources/data/samplemod/recipes/test_item.json" to """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:stick"}],"result":{"item":"samplemod:test_item","count":1}}""",
                "src/main/java/org/acme/samplemod/SampleMod.java" to """
                    package org.acme.samplemod;
                    import net.minecraft.block.AbstractBlock;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.SoundType;
                    import net.minecraft.block.material.Material;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.BlockItem;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.nbt.CompoundNBT;
                    import net.minecraft.util.ActionResultType;
                    import net.minecraft.util.Direction;
                    import net.minecraft.util.Hand;
                    import net.minecraft.util.Util;
                    import net.minecraft.util.text.StringTextComponent;
                    import net.minecraftforge.api.distmarker.Dist;
                    import net.minecraftforge.api.distmarker.OnlyIn;
                    import net.minecraftforge.eventbus.api.IEventBus;
                    import net.minecraftforge.eventbus.api.SubscribeEvent;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                    import net.minecraftforge.fml.event.server.FMLServerStartedEvent;
                    import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
                    import net.minecraftforge.fml.server.ServerLifecycleHooks;
                    import net.minecraftforge.fml.RegistryObject;
                    import net.minecraftforge.registries.DeferredRegister;
                    import net.minecraftforge.registries.ForgeRegistries;
                    @Mod("samplemod")
                    public class SampleMod {
                        public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, "samplemod");
                        public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "samplemod");
                        public static final RegistryObject<Block> TEST_BLOCK = BLOCKS.register("test_block", () -> new Block(AbstractBlock.Properties.create(Material.EARTH).hardnessAndResistance(1.5F, 3.0F).sound(SoundType.STONE)));
                        public static final RegistryObject<Item> TEST_ITEM = ITEMS.register("test_item", () -> new Item(new Item.Properties().maxStackSize(16).group(ItemGroup.MISC)));
                        public static final RegistryObject<Item> TEST_BLOCK_ITEM = ITEMS.register("test_block", () -> new BlockItem(TEST_BLOCK.get(), new Item.Properties().group(ItemGroup.BUILDING_BLOCKS)));

                        public SampleMod() {
                            IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
                            BLOCKS.register(bus);
                            ITEMS.register(bus);
                            bus.addListener(this::setup);
                        }

                        private void setup(FMLCommonSetupEvent event) {
                            CompoundNBT tag = new CompoundNBT();
                            tag.putString("k", "v");
                            tag.putInt("n", 7);
                            if (tag.contains("n")) {
                                int x = tag.getInt("n");
                                tag.remove("n");
                            }
                        }

                        @SubscribeEvent
                        public void onServerStarted(FMLServerStartedEvent event) {
                            Object srv = ServerLifecycleHooks.getCurrentServer();
                            if (srv != null && TEST_BLOCK.get() != null) {
                                Direction d = Direction.NORTH;
                                Hand h = Hand.MAIN_HAND;
                            }
                        }

                        @OnlyIn(Dist.CLIENT)
                        public ActionResultType greet(PlayerEntity player) {
                            player.sendMessage(new StringTextComponent("hello"), Util.DUMMY_UUID);
                            return ActionResultType.CONSUME;
                        }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))

        val bg = dir.resolve("build.gradle").readText()
        assertTrue("net.minecraftforge.gradle:ForgeGradle:3.0.197" in bg, bg)
        assertTrue("net.minecraftforge:forge:1.12.2-14.23.5.2860" in bg, bg)
        assertTrue("group = 'org.acme.samplemod'" in bg, bg)
        assertTrue("version = '1.2.3'" in bg, bg)
        assertTrue("jar.finalizedBy('reobfJar')" in bg, bg)
        assertTrue("options.encoding = 'UTF-8'" in bg, bg)
        val wrapper = dir.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue("gradle-4.9-bin.zip" in wrapper, wrapper)

        assertFalse(dir.resolve("src/main/resources/META-INF/mods.toml").exists())
        val mcmod = dir.resolve("src/main/resources/mcmod.info").readText()
        assertTrue("\"modid\": \"samplemod\"" in mcmod && "\"version\": \"1.2.3\"" in mcmod && "\"mcversion\": \"1.12.2\"" in mcmod, mcmod)

        val pack = dir.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue("\"pack_format\": 3" in pack, pack)

        assertFalse(dir.resolve("src/main/resources/assets/samplemod/lang/en_us.json").exists())
        val lang = dir.resolve("src/main/resources/assets/samplemod/lang/en_us.lang").readText()
        assertTrue("tile.samplemod.test_block.name=Test Block" in lang, lang)
        assertTrue("item.samplemod.test_item.name=Test Item" in lang, lang)

        assertFalse(dir.resolve("src/main/resources/data/samplemod/recipes/test_item.json").exists())
        assertTrue(dir.resolve("src/main/resources/assets/samplemod/recipes/test_item.json").exists())

        val javaOut = dir.resolve("src/main/java/org/acme/samplemod/SampleMod.java").readText()
        assertTrue("import net.minecraftforge.fml.common.event.FMLInitializationEvent;" in javaOut, javaOut)
        assertTrue("import net.minecraftforge.event.RegistryEvent;" in javaOut, javaOut)
        assertTrue("import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;" in javaOut, javaOut)
        assertTrue("import net.minecraftforge.fml.common.FMLCommonHandler;" in javaOut, javaOut)
        assertTrue("@Mod(modid = \"samplemod\", name = \"Sample Mod\", version = \"1.2.3\")" in javaOut, javaOut)
        assertTrue("public static Block TEST_BLOCK;" in javaOut, javaOut)
        assertTrue("public static final class ModPorterRegistryBridge" in javaOut, javaOut)
        assertTrue("Material.GROUND" in javaOut && "setHardness(1.5F)" in javaOut && "setResistance(3.0F)" in javaOut && "setSoundType(SoundType.STONE)" in javaOut, javaOut)
        assertTrue("new Item().setMaxStackSize(16).setCreativeTab(CreativeTabs.MISC)" in javaOut, javaOut)
        assertTrue("new ItemBlock(TEST_BLOCK).setCreativeTab(CreativeTabs.BUILDING_BLOCKS)" in javaOut, javaOut)
        assertTrue("@Mod.EventHandler" in javaOut && "FMLInitializationEvent" in javaOut, javaOut)
        assertTrue("NBTTagCompound tag = new NBTTagCompound();" in javaOut, javaOut)
        assertTrue("tag.setString(\"k\", \"v\")" in javaOut && "tag.setInteger(\"n\", 7)" in javaOut && "tag.hasKey(\"n\")" in javaOut && "tag.getInteger(\"n\")" in javaOut && "tag.removeTag(\"n\")" in javaOut, javaOut)
        assertTrue("FMLCommonHandler.instance().getMinecraftServerInstance()" in javaOut, javaOut)
        assertTrue("player.sendMessage(new TextComponentString(\"hello\"))" in javaOut, javaOut)
        assertTrue("return EnumActionResult.SUCCESS;" in javaOut, javaOut)
        assertTrue("@SideOnly(Side.CLIENT)" in javaOut, javaOut)
        assertFalse("DeferredRegister" in javaOut || "FMLJavaModLoadingContext" in javaOut || "Util.DUMMY_UUID" in javaOut, javaOut)
    }

    @Test
    fun `build pass enforces no guessed defaults, no silently dropped deps or repos, and refuses Kotlin DSL`() {
        // 1. Kotlin DSL refused with zero mutations to gradle.properties
        val ktsProps = "minecraft_version=1.16.5\nmod_id=ktsmod\n"
        val (ktsDir, ktsRes) = runPipeline(
            mapOf(
                "gradle.properties" to ktsProps,
                "build.gradle.kts" to "plugins { java }\n",
            )
        )
        assertTrue(ktsRes.totalErrors > 0)
        assertTrue(ktsRes.passResults.flatMap { it.errors }.any { "Kotlin DSL" in it })
        assertEquals(ktsProps, ktsDir.resolve("gradle.properties").readText())

        // 2. Missing group / version refused (never guesses com.example or 1.0.0)
        val (_, noMetaRes) = runPipeline(
            mapOf(
                "build.gradle" to """
                    apply plugin: 'net.minecraftforge.gradle'
                    dependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }
                """.trimIndent(),
            )
        )
        assertTrue(noMetaRes.totalErrors > 0)
        assertTrue(noMetaRes.passResults.flatMap { it.errors }.any { "group" in it.lowercase() })

        // 3. Unmapped third-party dependency fails closed
        val (_, depRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(extraDeps = "implementation fg.deobf('mezz.jei:jei-1.16.5:7.7.1.153')"),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(),
            )
        )
        assertTrue(depRes.totalErrors > 0)
        assertTrue(depRes.passResults.flatMap { it.errors }.any { "Unmapped third-party dependency" in it })

        // 4. Unmapped third-party repository fails closed
        val (_, repoRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(extraRepos = "maven { url = 'https://maven.thirdparty.invalid/' }"),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(),
            )
        )
        assertTrue(repoRes.totalErrors > 0)
        assertTrue(repoRes.passResults.flatMap { it.errors }.any { "Unmapped third-party repository" in it })
    }

    @Test
    fun `unrelated user classes are untouched and shadowed MC types are refused`() {
        val (unrelatedDir, unrelatedRes) = runPipeline(
            mapOf(
                "src/main/java/org/acme/UserCode.java" to """
                    package org.acme;
                    import com.custom.CompoundNBT;
                    import com.custom.BlockState;
                    public class UserCode {
                        public void work(CompoundNBT nbt, BlockState state) {
                            nbt.putInt("a", 1);
                        }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, unrelatedRes.totalErrors)
        val out = unrelatedDir.resolve("src/main/java/org/acme/UserCode.java").readText()
        assertTrue("import com.custom.CompoundNBT;" in out && "nbt.putInt(\"a\", 1);" in out, out)
        assertFalse("NBTTagCompound" in out || "IBlockState" in out, out)

        val (_, shadowRes) = runPipeline(
            mapOf(
                "src/main/java/org/acme/CompoundNBT.java" to """
                    package org.acme;
                    import net.minecraft.nbt.CompoundNBT;
                    public class CompoundNBT {}
                """.trimIndent(),
            )
        )
        assertTrue(shadowRes.totalErrors > 0)
        assertTrue(shadowRes.passResults.flatMap { it.errors }.any { "shadows renamed" in it })
    }

    @Test
    fun `registry object get unwrapping respects owner scope and local shadowing`() {
        val (dir, res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(),
                "src/main/java/org/acme/samplemod/ModItems.java" to """
                    package org.acme.samplemod;
                    import net.minecraft.item.Item;
                    import net.minecraftforge.fml.RegistryObject;
                    import net.minecraftforge.registries.DeferredRegister;
                    import net.minecraftforge.registries.ForgeRegistries;
                    public class ModItems {
                        public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "samplemod");
                        public static final RegistryObject<Item> TOKEN = ITEMS.register("token", () -> new Item(new Item.Properties()));
                        public Object sameOwner() { return TOKEN.get(); }
                        public Object shadowedParam(java.util.function.Supplier<String> TOKEN) { return TOKEN.get(); }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/other/UnrelatedHolder.java" to """
                    package org.acme.other;
                    import java.util.function.Supplier;
                    import org.acme.samplemod.ModItems;
                    public class UnrelatedHolder {
                        private final Supplier<String> TOKEN = () -> "keep";
                        public String unrelatedUnqualified() { return TOKEN.get(); }
                        public Object qualifiedModItem() { return ModItems.TOKEN.get(); }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val itemsOut = dir.resolve("src/main/java/org/acme/samplemod/ModItems.java").readText()
        assertTrue("public Object sameOwner() { return TOKEN; }" in itemsOut, itemsOut)
        assertTrue("public Object shadowedParam(java.util.function.Supplier<String> TOKEN) { return TOKEN.get(); }" in itemsOut, itemsOut)
        val otherOut = dir.resolve("src/main/java/org/acme/other/UnrelatedHolder.java").readText()
        assertTrue("public String unrelatedUnqualified() { return TOKEN.get(); }" in otherOut, otherOut)
        assertTrue("public Object qualifiedModItem() { return ModItems.TOKEN; }" in otherOut, otherOut)
    }

    @Test
    fun `explicitly refuses unsupported 1_16_5 APIs and datapack resources`() {
        // Brigadier commands
        val (_, brigRes) = runPipeline(
            mapOf(
                "src/main/java/org/acme/Cmd.java" to """
                    package org.acme;
                    import com.mojang.brigadier.CommandDispatcher;
                    public class Cmd { void reg(CommandDispatcher<?> d) {} }
                """.trimIndent(),
            )
        )
        assertTrue(brigRes.totalErrors > 0 && brigRes.passResults.flatMap { it.errors }.any { "Brigadier" in it })

        // ForgeConfigSpec
        val (_, cfgRes) = runPipeline(
            mapOf(
                "src/main/java/org/acme/Cfg.java" to """
                    package org.acme;
                    import net.minecraftforge.common.ForgeConfigSpec;
                    public class Cfg { ForgeConfigSpec.Builder b; }
                """.trimIndent(),
            )
        )
        assertTrue(cfgRes.totalErrors > 0 && cfgRes.passResults.flatMap { it.errors }.any { "ForgeConfigSpec" in it })

        // 1.16.5 InterModComms / ExtensionPoint / EntityRayTraceResult fail closed (never leak to javac)
        val (_, imcRes) = runPipeline(
            mapOf(
                "src/main/java/org/acme/Imc.java" to """
                    package org.acme;
                    import net.minecraftforge.fml.InterModComms;
                    import net.minecraftforge.fml.ExtensionPoint;
                    import net.minecraft.util.math.EntityRayTraceResult;
                    public class Imc { EntityRayTraceResult r; }
                """.trimIndent(),
            )
        )
        assertTrue(imcRes.totalErrors > 0 && imcRes.passResults.flatMap { it.errors }.any { "InterModComms" in it })

        // Datapack tags + tag-based recipe + smithing recipe
        val (_, resErr) = runPipeline(
            mapOf(
                "src/main/resources/data/samplemod/tags/items/ingots.json" to """{"values":["minecraft:iron_ingot"]}""",
                "src/main/resources/data/samplemod/recipes/tag_rec.json" to """{"type":"minecraft:crafting_shapeless","ingredients":[{"tag":"forge:ingots/iron"}],"result":{"item":"minecraft:iron_block"}}""",
                "src/main/resources/data/samplemod/recipes/smith.json" to """{"type":"minecraft:smithing","base":{"item":"minecraft:diamond_sword"},"addition":{"item":"minecraft:netherite_ingot"},"result":{"item":"minecraft:netherite_sword"}}""",
            )
        )
        assertEquals(3, resErr.totalErrors, resErr.passResults.flatMap { it.errors }.joinToString("\n"))
    }

    @Test
    fun `handles Forge MDK publishing repo block, inline TOML comments, and 1_16_x pack_format 4 to 6`() {
        val (dir, res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle() + """
                    publishing {
                        repositories {
                            maven { url "file://${'$'}{project.projectDir}/mcmodsrepo" }
                        }
                    }
                """.trimIndent(),
                "src/main/resources/META-INF/mods.toml" to """
                    modLoader="javafml" #mandatory
                    loaderVersion="[36,)" #mandatory
                    license="MIT"
                    [[mods]] #mandatory
                    modId="mdktest" #mandatory
                    version="${'$'}{file.jarVersion}" #mandatory
                    displayName="MDK Test" #mandatory
                    description='''Inline triple quoted''' #mandatory
                    [[dependencies.mdktest]] #optional
                    modId="forge" #mandatory
                    mandatory=true
                    versionRange="[36,)"
                    ordering="NONE"
                    side="BOTH"
                """.trimIndent(),
                "src/main/resources/pack.mcmeta" to """{"pack":{"description":"MDK","pack_format":4}}""",
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("\"modid\": \"mdktest\"" in dir.resolve("src/main/resources/mcmod.info").readText())
        assertTrue("\"pack_format\": 3" in dir.resolve("src/main/resources/pack.mcmeta").readText())
    }
}
