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

        // 3. Unmapped third-party dependencies fail closed atomically across ALL Groovy syntax forms
        val badDependencyForms = listOf(
            "implementation fg.deobf('mezz.jei:jei-1.16.5:7.7.1.153')",
            "implementation(fg.deobf('mezz.jei:jei-1.16.5:7.7.1.153'))",
            "runtimeOnly(group: 'a', name: 'b', version: '1.0')",
            "runtimeOnly group: 'a', name: 'b', version: '1.0'",
            "runtimeOnly(\n    group: 'a',\n    name: 'b',\n    version: '1.0'\n)",
            "implementation extraMod",
            "implementation('com.example:lib:1.0') { transitive = false }",
            "minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'; implementation extraMod",
            "compileOnly('org.jetbrains:annotations:24.0.0')",
        )
        for (badDep in badDependencyForms) {
            val origBg = baseBuildGradle(extraDeps = badDep)
            val origToml = baseModsToml()
            val (depDir, depRes) = runPipeline(
                mapOf(
                    "build.gradle" to origBg,
                    "src/main/resources/META-INF/mods.toml" to origToml,
                )
            )
            assertTrue(depRes.totalErrors > 0, "Expected refusal for dependency syntax: $badDep")
            assertTrue(
                depRes.passResults.flatMap { it.errors }.any { "Unmapped third-party dependency" in it },
                "Expected Unmapped third-party dependency error for: $badDep -> ${depRes.passResults.flatMap { it.errors }}",
            )
            assertEquals(origBg, depDir.resolve("build.gradle").readText(), "Zero disk mutation required for: $badDep")
            assertEquals(origToml, depDir.resolve("src/main/resources/META-INF/mods.toml").readText())
            assertFalse(depDir.resolve("src/main/resources/mcmod.info").exists(), "mcmod.info must not be created on refusal: $badDep")
        }

        // 3b. Positive: parenthesized minecraft(...) and allowlisted testImplementation('junit:junit:...') pass cleanly
        val (okParenDir, okParenRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(
                    extraDeps = "/* block comment */\n    testImplementation('junit:junit:4.13.2') // trailing comment"
                ).replace(
                    "minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'",
                    "minecraft('net.minecraftforge:forge:1.16.5-36.2.42')",
                ),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(),
            )
        )
        assertEquals(0, okParenRes.totalErrors, okParenRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("testCompile 'junit:junit:4.13.2'" in okParenDir.resolve("build.gradle").readText())

        // 4. Unmapped third-party repository fails closed (including setUrl and unknown DSL calls)
        for (badRepo in listOf(
            "maven { url = 'https://maven.thirdparty.invalid/' }",
            "maven { setUrl('https://maven.thirdparty.invalid/') }",
            "google()",
        )) {
            val (repoDir, repoRes) = runPipeline(
                mapOf(
                    "build.gradle" to baseBuildGradle(extraRepos = badRepo),
                    "src/main/resources/META-INF/mods.toml" to baseModsToml(),
                )
            )
            assertTrue(repoRes.totalErrors > 0, "Expected refusal for repo: $badRepo")
            assertTrue(repoRes.passResults.flatMap { it.errors }.any { "Unmapped third-party repository" in it })
            assertFalse(repoDir.resolve("src/main/resources/mcmod.info").exists())
        }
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

        // 1.16.5 InterModComms / ExtensionPoint / EntityRayTraceResult / GLFW / Mixin fail closed (never leak to javac)
        val (_, imcRes) = runPipeline(
            mapOf(
                "src/main/java/org/acme/Imc.java" to """
                    package org.acme;
                    import net.minecraftforge.fml.InterModComms;
                    import net.minecraftforge.fml.ExtensionPoint;
                    import net.minecraft.util.math.EntityRayTraceResult;
                    public class Imc { EntityRayTraceResult r; }
                """.trimIndent(),
                "src/main/java/org/acme/GlfwUse.java" to """
                    package org.acme;
                    import org.lwjgl.glfw.GLFW;
                    public class GlfwUse { int k = GLFW.GLFW_CURSOR; }
                """.trimIndent(),
                "src/main/java/org/acme/MixinUse.java" to """
                    package org.acme;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(Object.class)
                    public class MixinUse {}
                """.trimIndent(),
            )
        )
        assertTrue(imcRes.totalErrors >= 3)
        val imcErrs = imcRes.passResults.flatMap { it.errors }
        assertTrue(imcErrs.any { "InterModComms" in it }, imcErrs.joinToString("\n"))
        assertTrue(imcErrs.any { "LWJGL 3 GLFW" in it }, imcErrs.joinToString("\n"))
        assertTrue(imcErrs.any { "Sponge Mixin" in it }, imcErrs.joinToString("\n"))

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
    fun `handles inline Forge MDK TOML comments, and 1_16_x pack_format 4 to 6`() {
        val (dir, res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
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
        assertTrue(dir.resolve("src/main/resources/assets/mdktest/lang/en_us.lang").exists())
    }

    @Test
    fun `backports DeferredRegister potions, Effect subclasses, LivingEntity potion methods, and owned client ShaderGroup APIs`() {
        val (dir, res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "potmod", version = "\${version}"),
                "src/main/java/org/acme/potmod/PotMod.java" to """
                    package org.acme.potmod;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.potion.Effect;
                    import net.minecraft.potion.EffectInstance;
                    import net.minecraft.potion.Effects;
                    import net.minecraftforge.event.TickEvent.PlayerTickEvent;
                    import net.minecraftforge.eventbus.api.IEventBus;
                    import net.minecraftforge.fml.RegistryObject;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
                    import net.minecraftforge.registries.DeferredRegister;
                    import net.minecraftforge.registries.ForgeRegistries;
                    @Mod("potmod")
                    public class PotMod {
                        public static final String MOD_ID = "potmod";
                        public static final DeferredRegister<Effect> EFFECTS = DeferredRegister.create(ForgeRegistries.POTIONS, MOD_ID);
                        public static final RegistryObject<Effect> TINT = EFFECTS.register("tint", () -> new CustomEffect());
                        public PotMod() {
                            IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
                            EFFECTS.register(bus);
                        }
                        public void tick(PlayerEntity player) {
                            if (player.hasEffect(Effects.POISON)) {
                                int d = player.getEffect(Effects.POISON).getDuration();
                                player.removeEffectNoUpdate(Effects.POISON);
                                player.addEffect(new EffectInstance(TINT.get(), d));
                            }
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/potmod/CustomEffect.java" to """
                    package org.acme.potmod;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.potion.Effect;
                    import net.minecraft.potion.EffectType;
                    public class CustomEffect extends Effect {
                        public CustomEffect() { super(EffectType.NEUTRAL, 0x112233); }
                        @Override public void applyEffectTick(LivingEntity entity, int amp) {}
                        @Override public boolean isDurationEffectTick(int duration, int amp) { return false; }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/potmod/ClientFx.java" to """
                    package org.acme.potmod;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.entity.player.ClientPlayerEntity;
                    import net.minecraft.client.shader.ShaderGroup;
                    import net.minecraftforge.api.distmarker.Dist;
                    import net.minecraftforge.fml.common.Mod;
                    @Mod.EventBusSubscriber(Dist.CLIENT)
                    public class ClientFx {
                        public static void draw(ShaderGroup sg, float pt) {
                            Minecraft mc = Minecraft.getInstance();
                            ClientPlayerEntity p = Minecraft.getInstance().player;
                            if (p != null && p.hasEffect(PotMod.TINT.get())) {
                                sg.resize(mc.getWindow().getWidth(), mc.getWindow().getHeight());
                                sg.process(pt);
                                Minecraft.getInstance().getMainRenderTarget().bindWrite(false);
                            }
                        }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val modOut = dir.resolve("src/main/java/org/acme/potmod/PotMod.java").readText()
        assertTrue("import net.minecraftforge.fml.common.gameevent.TickEvent.PlayerTickEvent;" in modOut, modOut)
        assertTrue("onRegisterPotions(RegistryEvent.Register<Potion> event)" in modOut, modOut)
        assertTrue("player.isPotionActive(MobEffects.POISON)" in modOut, modOut)
        assertTrue("player.getActivePotionEffect(MobEffects.POISON)" in modOut, modOut)
        assertTrue("player.removeActivePotionEffect(MobEffects.POISON)" in modOut, modOut)
        assertTrue("player.addPotionEffect(new PotionEffect(TINT, d))" in modOut, modOut)
        val effOut = dir.resolve("src/main/java/org/acme/potmod/CustomEffect.java").readText()
        assertTrue("super(false, 0x112233);" in effOut && "performEffect(" in effOut && "isReady(" in effOut, effOut)
        assertFalse("EffectType" in effOut, effOut)
        val fxOut = dir.resolve("src/main/java/org/acme/potmod/ClientFx.java").readText()
        assertTrue("@Mod.EventBusSubscriber(Side.CLIENT)" in fxOut, fxOut)
        assertTrue("Minecraft.getMinecraft()" in fxOut && "sg.createBindFramebuffers(mc.displayWidth, mc.displayHeight)" in fxOut, fxOut)
        assertTrue("sg.render(pt)" in fxOut && "Minecraft.getMinecraft().getFramebuffer().bindFramebuffer(false)" in fxOut, fxOut)
    }

    @Test
    fun `round-trip unwraps forward lifecycle task, prunes dead shims and shim AT, and still refuses custom AT or conflicting mcmod`() {
        val (okDir, okRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "rtmod"),
                "src/main/resources/mcmod.info" to Forge1165To1122MetadataPass.renderMcmodInfo(
                    Forge1165ModInfo("rtmod", "Sample Mod", "1.2.3", "Sample Forge 1.16.5 mod", listOf("ModAuthor"), "", "", "MIT")
                ),
                "src/main/resources/META-INF/accesstransformer.cfg" to "public net.minecraft.entity.Entity field_70146_Z # rand\n",
                "src/main/java/org/acme/rt/ModporterLegacyLoader.java" to forwardShim("org.acme.rt", "Loader"),
                "src/main/java/org/acme/rt/ModporterLegacyWorldCompat.java" to forwardShim("org.acme.rt", "WorldCompat"),
                "src/main/java/org/acme/rt/RtMod.java" to """
                    package org.acme.rt;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraftforge.common.MinecraftForge;
                    import net.minecraftforge.event.entity.player.PlayerInteractEvent;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                    @Mod("rtmod")
                    public class RtMod {
                        public void init(net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent evt) {
                            final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();
                            Runnable modporterLifecycleTask = () -> {
                                System.setProperty("modporter.1165.loaderState", "INITIALIZATION");
                                try {
                                    MinecraftForge.EVENT_BUS.register(this);
                                } catch (Throwable modporterLifecycleErr) {
                                    throw new RuntimeException(modporterLifecycleErr);
                                }
                            };
                            if (evt != null) { evt.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }
                        }
                        public RtMod() {
                            net.minecraftforge.eventbus.api.IEventBus modEventBus = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();
                            modEventBus.addListener(net.minecraftforge.eventbus.api.EventPriority.LOW, this::init);
                        }
                        public double check(PlayerInteractEvent.RightClickBlock evt, ItemStack s) {
                            PlayerEntity p = evt.getPlayer();
                            Object e = net.minecraft.potion.Effects.REGENERATION;
                            return p.getPosX() + p.getPosY() + p.getPosZ() + s.getDamage();
                        }
                        public void onFp(ModporterLegacyLoader.FMLFingerprintViolationEvent evt) {
                            Object log = ModporterLegacyWorldCompat.FMLLog.log;
                        }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse(okDir.resolve("src/main/resources/META-INF/accesstransformer.cfg").exists())
        assertFalse(okDir.resolve("src/main/java/org/acme/rt/ModporterLegacyLoader.java").exists())
        val rtOut = okDir.resolve("src/main/java/org/acme/rt/RtMod.java").readText()
        assertTrue("@Mod.EventHandler" in rtOut && "MinecraftForge.EVENT_BUS.register(this);" in rtOut, rtOut)
        assertTrue("net.minecraft.init.MobEffects.REGENERATION" in rtOut, rtOut)
        assertTrue("net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent" in rtOut, rtOut)
        assertFalse(Regex("""@Mod\.EventHandler\s+public void onFp\(""").containsMatchIn(rtOut), rtOut)
        assertTrue("net.minecraftforge.fml.common.FMLLog.log" in rtOut, rtOut)
        assertTrue("EntityPlayer p = evt.getEntityPlayer();" in rtOut, rtOut)
        assertTrue("p.posX + p.posY + p.posZ + s.getItemDamage()" in rtOut, rtOut)
        assertFalse("modporterLifecycleTask" in rtOut, rtOut)

        // Custom user AT and conflicting existing mcmod.info MUST still fail closed
        val (_, badRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "rtmod"),
                "src/main/resources/mcmod.info" to """[{"modid":"otherid","name":"Other","version":"1.0","mcversion":"1.12.2"}]""",
                "src/main/resources/META-INF/accesstransformer.cfg" to "public net.minecraft.world.World field_custom\n",
            )
        )
        assertTrue(badRes.totalErrors >= 2)
        val badErrs = badRes.passResults.flatMap { it.errors }
        assertTrue(badErrs.any { "accesstransformer.cfg" in it }, badErrs.joinToString("\n"))
        assertTrue(badErrs.any { "conflicting modid" in it }, badErrs.joinToString("\n"))
    }

    @Test
    fun `fqn wildcard annotations unlowered effecttype itemparticle ownership and atomic disk refusal`() {
        // 1. FQN static call, FQN constant, FQN annotation, FQN ModLoadingContext, and wildcard-imported unsupported APIs MUST all fail closed
        val fqnCases = listOf(
            "FqnGlfwCall.java" to """
                package org.acme.bad;
                public class FqnGlfwCall {
                    void f() { org.lwjgl.glfw.GLFW.glfwSetCursorPos(0L, 0.0, 0.0); }
                }
            """.trimIndent(),
            "FqnGlfwConst.java" to """
                package org.acme.bad;
                public class FqnGlfwConst {
                    int c = org.lwjgl.glfw.GLFW.GLFW_CURSOR;
                }
            """.trimIndent(),
            "FqnMixinAnn.java" to """
                package org.acme.bad;
                @org.spongepowered.asm.mixin.Mixin(Object.class)
                public class FqnMixinAnn {}
            """.trimIndent(),
            "FqnModLoadingCtx.java" to """
                package org.acme.bad;
                public class FqnModLoadingCtx {
                    Object f() { return net.minecraftforge.fml.ModLoadingContext.get(); }
                }
            """.trimIndent(),
            "WildcardExtPoint.java" to """
                package org.acme.bad;
                import net.minecraftforge.fml.*;
                public class WildcardExtPoint {
                    Object f() { return ExtensionPoint.DISPLAYTEST; }
                }
            """.trimIndent(),
            "WildcardRayTrace.java" to """
                package org.acme.bad;
                import net.minecraft.util.math.*;
                public class WildcardRayTrace {
                    EntityRayTraceResult hit;
                }
            """.trimIndent(),
            "UnloweredEffectType.java" to """
                package org.acme.bad;
                import net.minecraft.potion.Effect;
                import net.minecraft.potion.EffectType;
                public class UnloweredEffectType extends Effect {
                    public UnloweredEffectType(EffectType t, int c) { super(t, c); }
                }
            """.trimIndent(),
            "StandaloneItemParticle.java" to """
                package org.acme.bad;
                import net.minecraft.item.ItemStack;
                import net.minecraft.particles.ItemParticleData;
                import net.minecraft.particles.ParticleTypes;
                public class StandaloneItemParticle {
                    Object make(ItemStack s) { return new ItemParticleData(ParticleTypes.ITEM, s); }
                }
            """.trimIndent(),
            "NewUnsupportedApis.java" to """
                package org.acme.bad;
                import net.minecraft.client.renderer.RenderType;
                import net.minecraft.fluid.Fluids;
                import net.minecraft.item.SpawnEggItem;
                import net.minecraft.entity.item.PaintingType;
                import net.minecraftforge.fml.loading.FMLEnvironment;
                public class NewUnsupportedApis {}
            """.trimIndent(),
        )
        for ((fileName, src) in fqnCases) {
            val (_, res) = runPipeline(
                mapOf(
                    "build.gradle" to baseBuildGradle(),
                    "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "badmod"),
                    "src/main/java/org/acme/bad/$fileName" to src,
                )
            )
            assertTrue(res.totalErrors > 0, "Expected fail-closed refusal for $fileName, got 0 errors")
        }

        // 2. Native 7-arg addParticle(new ItemParticleData(ParticleTypes.ITEM, stack), ...) preserves stack item ID/damage
        //    and Framebuffer.bindWrite requires proven Minecraft/Framebuffer ownership
        val (okDir, okRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "goodmod"),
                "src/main/java/org/acme/good/ParticleAndFb.java" to """
                    package org.acme.good;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.shader.Framebuffer;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.particles.ItemParticleData;
                    import net.minecraft.particles.ParticleTypes;
                    import net.minecraft.world.World;
                    public class ParticleAndFb {
                        public void spawn(World w, ItemStack st, Framebuffer fb, Object other) {
                            w.addParticle(new ItemParticleData(ParticleTypes.ITEM, st), 1, 2, 3, 0, 0, 0);
                            Minecraft.getInstance().getMainRenderTarget().bindWrite(true);
                            fb.bindWrite(false);
                        }
                    }
                    class UnownedTarget {
                        UnownedTarget getMainRenderTarget() { return this; }
                        void bindWrite(boolean b) {}
                        void test() { getMainRenderTarget().bindWrite(true); }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val pOut = okDir.resolve("src/main/java/org/acme/good/ParticleAndFb.java").readText()
        assertTrue(
            "w.spawnParticle(EnumParticleTypes.ITEM_CRACK, 1, 2, 3, 0, 0, 0, net.minecraft.item.Item.getIdFromItem(st.getItem()), st.getItemDamage())" in pOut,
            pOut,
        )
        assertTrue("Minecraft.getMinecraft().getFramebuffer().bindFramebuffer(true);" in pOut, pOut)
        assertTrue("fb.bindFramebuffer(false);" in pOut, pOut)
        assertTrue("getMainRenderTarget().bindWrite(true);" in pOut, pOut)

        // 3. Atomic refusal: when ANY file in the Java pass fails, ZERO dead shims are deleted and ZERO other Java files are mutated
        val goodBefore = """
            package org.acme.atomic;
            import net.minecraft.entity.player.PlayerEntity;
            public class GoodFile {
                public double x(PlayerEntity p) { return p.getPosX(); }
            }
        """.trimIndent()
        val (atomicDir, atomicRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "atomicmod"),
                "src/main/java/org/acme/atomic/ModporterLegacyLoader.java" to forwardShim("org.acme.atomic", "Loader"),
                "src/main/java/org/acme/atomic/GoodFile.java" to goodBefore,
                "src/main/java/org/acme/atomic/BadFile.java" to "package org.acme.atomic;\npublic class BadFile { int x = org.lwjgl.glfw.GLFW.GLFW_CURSOR; }\n",
            )
        )
        assertTrue(atomicRes.totalErrors > 0)
        assertTrue(atomicDir.resolve("src/main/java/org/acme/atomic/ModporterLegacyLoader.java").exists())
        assertEquals(goodBefore, atomicDir.resolve("src/main/java/org/acme/atomic/GoodFile.java").readText())
    }

    @Test
    fun `lowers forge event bus addListener fml player events entity itemstack text and legacy config`() {
        val (dir, res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "m3mod", version = "1.2.3"),
                "src/main/java/org/acme/m3/ModporterLegacyConfiguration.java" to forwardShim("org.acme.m3", "Configuration"),
                "src/main/java/org/acme/m3/M3Mod.java" to """
                    package org.acme.m3;
                    import java.io.File;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.player.ServerPlayerEntity;
                    import net.minecraft.entity.projectile.AbstractArrowEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraftforge.common.MinecraftForge;
                    import net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;
                    import net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus;
                    @Mod("m3mod")
                    @Mod.EventBusSubscriber(modid = "m3mod", bus = Bus.FORGE)
                    public class M3Mod {
                        private final ModporterLegacyConfiguration cfg = new ModporterLegacyConfiguration(new File("a.cfg"));
                        public M3Mod() {
                            MinecraftForge.EVENT_BUS.addListener(this::onLogin);
                            MinecraftForge.EVENT_BUS.addListener(this::onDim);
                        }
                        private void onLogin(PlayerLoggedInEvent e) {
                            ServerPlayerEntity p = (ServerPlayerEntity) e.getPlayer();
                            p.getPersistentData().putFloat("hp", p.getHealth());
                            String s = p.getDisplayName().getString();
                            boolean sneak = p.isSecondaryUseActive();
                        }
                        private void onDim(PlayerChangedDimensionEvent e) {
                            ServerPlayerEntity p = (ServerPlayerEntity) e.getPlayer();
                            p.setExperienceLevels(p.experienceLevel);
                        }
                        public boolean check(AbstractArrowEntity arrow, ItemStack stack) {
                            Entity shooter = arrow.getShooter();
                            if (stack.isDamaged() && shooter.isAlive()) {
                                float r = stack.getXpRepairRatio();
                                stack.setDamage(stack.getDamage() - (int) r);
                                return true;
                            }
                            return false;
                        }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse(dir.resolve("src/main/java/org/acme/m3/ModporterLegacyConfiguration.java").exists())
        val out = dir.resolve("src/main/java/org/acme/m3/M3Mod.java").readText()
        assertTrue("MinecraftForge.EVENT_BUS.register(this);" in out, out)
        assertTrue("@SubscribeEvent\n    public void onLogin(" in out, out)
        assertTrue("@SubscribeEvent\n    public void onDim(" in out, out)
        assertTrue("e.player;" in out, out)
        assertTrue("p.getEntityData().setFloat(" in out, out)
        assertTrue("p.getDisplayName().getUnformattedText()" in out, out)
        assertTrue("p.isSneaking()" in out, out)
        assertTrue("p.addExperienceLevel(0)" in out, out)
        assertTrue("arrow.shootingEntity;" in out, out)
        assertTrue("stack.isItemDamaged() && shooter.isEntityAlive()" in out, out)
        assertTrue("float r = 2.0F;" in out, out)
        assertTrue("stack.setItemDamage(stack.getItemDamage() - (int) r);" in out, out)
        assertTrue("net.minecraftforge.common.config.Configuration" in out, out)
        assertFalse("EventBusSubscriber.Bus" in out, out)
    }

    @Test
    fun `enforces cross-pass atomic zero-mutation on pass 3 and pass 4 refusals`() {
        val bgBefore = baseBuildGradle()
        val tomlBefore = baseModsToml(modId = "atomx", version = "1.0.0")
        val propsBefore = "minecraft_version=1.16.5\nforge_version=36.2.42\n"
        val packBefore = """{"pack":{"pack_format":6,"description":"atomx"}}"""

        // Pass 3 refusal after Passes 1 and 2 succeed MUST leave ALL files untouched on disk
        val (dir3, res3) = runPipeline(
            mapOf(
                "build.gradle" to bgBefore,
                "gradle.properties" to propsBefore,
                "src/main/resources/META-INF/mods.toml" to tomlBefore,
                "src/main/resources/pack.mcmeta" to packBefore,
                "src/main/java/org/acme/atomx/Bad.java" to "package org.acme.atomx;\npublic class Bad { Object x = net.minecraftforge.fml.ModLoadingContext.get(); }\n",
            )
        )
        assertTrue(res3.totalErrors > 0)
        assertEquals(0, res3.totalChanges)
        assertEquals(bgBefore, dir3.resolve("build.gradle").readText())
        assertEquals(propsBefore, dir3.resolve("gradle.properties").readText())
        assertTrue(dir3.resolve("src/main/resources/META-INF/mods.toml").exists())
        assertFalse(dir3.resolve("src/main/resources/mcmod.info").exists())
        assertEquals(packBefore, dir3.resolve("src/main/resources/pack.mcmeta").readText())

        // Pass 4 collision (existing target .lang and recipe) MUST fail cleanly as error (no uncaught exception) with ZERO disk mutations across Passes 1-4
        val goodJavaBefore = "package org.acme.atom4;\nimport net.minecraft.entity.player.PlayerEntity;\npublic class Good { double x(PlayerEntity p) { return p.getPosX(); } }\n"
        val (dir4, res4) = runPipeline(
            mapOf(
                "build.gradle" to bgBefore,
                "gradle.properties" to propsBefore,
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "atom4", version = "1.0.0"),
                "src/main/resources/pack.mcmeta" to packBefore,
                "src/main/resources/assets/atom4/lang/en_us.json" to """{"item.atom4.foo":"Foo"}""",
                "src/main/resources/assets/atom4/lang/en_us.lang" to "item.atom4.foo.name=Existing\n",
                "src/main/resources/data/atom4/recipes/bar.json" to """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:stick"}],"result":{"item":"minecraft:stick"}}""",
                "src/main/resources/assets/atom4/recipes/bar.json" to """{"existing":true}""",
                "src/main/java/org/acme/atom4/Good.java" to goodJavaBefore,
            )
        )
        assertTrue(res4.totalErrors >= 2, res4.passResults.flatMap { it.errors }.joinToString("\n"))
        assertEquals(0, res4.totalChanges)
        assertEquals(bgBefore, dir4.resolve("build.gradle").readText())
        assertEquals(propsBefore, dir4.resolve("gradle.properties").readText())
        assertTrue(dir4.resolve("src/main/resources/META-INF/mods.toml").exists())
        assertFalse(dir4.resolve("src/main/resources/mcmod.info").exists())
        assertEquals(goodJavaBefore, dir4.resolve("src/main/java/org/acme/atom4/Good.java").readText())
        assertEquals(packBefore, dir4.resolve("src/main/resources/pack.mcmeta").readText())
        assertTrue(dir4.resolve("src/main/resources/assets/atom4/lang/en_us.json").exists())
    }

    @Test
    fun `rewrites outer-imported PlayerEvent subevents tightens lifecycle wrapper checks and verifies purity and M4 rules`() {
        // 1. Outer-imported PlayerEvent.PlayerLoggedInEvent rewrites to FML gameevent and prunes unused outer import
        val (peDir, peRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "pemod", version = "1.0.0"),
                "src/main/java/org/acme/pe/PeOnlyFml.java" to """
                    package org.acme.pe;
                    import net.minecraftforge.event.entity.player.PlayerEvent;
                    import net.minecraftforge.eventbus.api.SubscribeEvent;
                    public class PeOnlyFml {
                        @SubscribeEvent
                        public void onIn(PlayerEvent.PlayerLoggedInEvent e) {
                            Object p = e.getPlayer();
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/pe/PeMixed.java" to """
                    package org.acme.pe;
                    import net.minecraftforge.event.entity.player.PlayerEvent;
                    import net.minecraftforge.eventbus.api.SubscribeEvent;
                    public class PeMixed {
                        @SubscribeEvent
                        public void onIn(PlayerEvent.PlayerLoggedInEvent e) { Object a = e.getPlayer(); }
                        @SubscribeEvent
                        public void onClone(PlayerEvent.Clone e) { Object b = e.getPlayer(); }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, peRes.totalErrors, peRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val fmlOut = peDir.resolve("src/main/java/org/acme/pe/PeOnlyFml.java").readText()
        assertTrue("net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerLoggedInEvent e" in fmlOut, fmlOut)
        assertTrue("Object p = e.player;" in fmlOut, fmlOut)
        assertFalse("import net.minecraftforge.event.entity.player.PlayerEvent;" in fmlOut, fmlOut)
        val mixedOut = peDir.resolve("src/main/java/org/acme/pe/PeMixed.java").readText()
        assertTrue("import net.minecraftforge.event.entity.player.PlayerEvent;" in mixedOut, mixedOut)
        assertTrue("net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerLoggedInEvent e" in mixedOut, mixedOut)
        assertTrue("Object a = e.player;" in mixedOut, mixedOut)
        assertTrue("Object b = e.getEntityPlayer();" in mixedOut, mixedOut)

        // 2. Forward lifecycle wrapper MUST refuse FMLPaths.GAMEDIR and ModLoadingContext inside user tryBlock,
        //    while allowing exact FMLPaths.CONFIGDIR.get().toFile()
        fun wrappedLifecycleJava(userStmt: String): String = """
            package org.acme.lc;
            import net.minecraftforge.fml.common.Mod;
            @Mod("lcmod")
            public class LcMod {
                public LcMod() {
                    net.minecraftforge.eventbus.api.IEventBus modEventBus = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();
                    modEventBus.addListener(this::init);
                }
                public void init(net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent evt) {
                    final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();
                    Runnable modporterLifecycleTask = () -> {
                        System.setProperty("modporter.1165.loaderState", "INITIALIZATION");
                        try {
                            $userStmt
                        } catch (Throwable modporterLifecycleErr) {
                            throw new RuntimeException(modporterLifecycleErr);
                        }
                    };
                    if (evt != null) { evt.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }
                }
            }
        """.trimIndent()

        val (_, badGameDirRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "lcmod", version = "1.0.0"),
                "src/main/java/org/acme/lc/LcMod.java" to wrappedLifecycleJava("Object g = net.minecraftforge.fml.loading.FMLPaths.GAMEDIR.get();"),
            )
        )
        assertTrue(badGameDirRes.totalErrors > 0, "Expected refusal for FMLPaths.GAMEDIR inside user body")

        val (_, badCtxRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "lcmod", version = "1.0.0"),
                "src/main/java/org/acme/lc/LcMod.java" to wrappedLifecycleJava("Object c = net.minecraftforge.fml.ModLoadingContext.get();"),
            )
        )
        assertTrue(badCtxRes.totalErrors > 0, "Expected refusal for ModLoadingContext inside user body")

        val (okCfgDir, okCfgRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "lcmod", version = "1.0.0"),
                "src/main/java/org/acme/lc/LcMod.java" to wrappedLifecycleJava("java.io.File cfg = net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile();"),
            )
        )
        assertEquals(0, okCfgRes.totalErrors, okCfgRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("net.minecraftforge.fml.common.Loader.instance().getConfigDir()" in okCfgDir.resolve("src/main/java/org/acme/lc/LcMod.java").readText())

        // 3. ItemParticleData recursive purity refuses impure FieldAccessExpr `nextHolder().stack`
        val (_, impureParticleRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "impmod", version = "1.0.0"),
                "src/main/java/org/acme/imp/ImpureParticle.java" to """
                    package org.acme.imp;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.particles.ItemParticleData;
                    import net.minecraft.particles.ParticleTypes;
                    import net.minecraft.world.World;
                    public class ImpureParticle {
                        static class Holder { ItemStack stack; }
                        Holder nextHolder() { return new Holder(); }
                        void f(World w) {
                            w.addParticle(new ItemParticleData(ParticleTypes.ITEM, nextHolder().stack), 0, 0, 0, 0, 0, 0);
                        }
                    }
                """.trimIndent(),
            )
        )
        assertTrue(impureParticleRes.totalErrors > 0, "Expected refusal for impure nextHolder().stack in ItemParticleData")

        // 4. M4 rules: DeferredRegister<SoundEvent>, SheepEntity.isSheared, entity.level/blockPosition, ForgeRegistries, new TranslationTextComponent.getString, org.gradle.java.home strip
        val (m4Dir, m4Res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "gradle.properties" to "minecraft_version=1.16.5\norg.gradle.java.home=C:\\\\Program Files\\\\Java\\\\jdk8\n",
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "m4mod", version = "1.0.0"),
                "src/main/java/org/acme/m4/M4Mod.java" to """
                    package org.acme.m4;
                    import net.minecraft.entity.passive.SheepEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.util.ResourceLocation;
                    import net.minecraft.util.SoundEvent;
                    import net.minecraft.util.text.TranslationTextComponent;
                    import net.minecraftforge.fml.RegistryObject;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.registries.DeferredRegister;
                    import net.minecraftforge.registries.ForgeRegistries;
                    @Mod("m4mod")
                    public class M4Mod {
                        public static final DeferredRegister<SoundEvent> SOUNDS = DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, "m4mod");
                        public static final RegistryObject<SoundEvent> SQUEAK = SOUNDS.register("squeak", () -> new SoundEvent(new ResourceLocation("m4mod", "squeak")));
                        public String inspect(SheepEntity sheep) {
                            Object w = sheep.level;
                            Object pos = sheep.blockPosition();
                            boolean sh = sheep.isSheared();
                            for (Item i : ForgeRegistries.ITEMS) {}
                            return new TranslationTextComponent("m4.key").getString() + w + pos + sh + SQUEAK.get();
                        }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, m4Res.totalErrors, m4Res.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse("org.gradle.java.home" in m4Dir.resolve("gradle.properties").readText())
        val m4Out = m4Dir.resolve("src/main/java/org/acme/m4/M4Mod.java").readText()
        assertTrue("import net.minecraftforge.fml.common.registry.ForgeRegistries;" in m4Out, m4Out)
        assertTrue("RegistryEvent.Register<SoundEvent>" in m4Out, m4Out)
        assertTrue("sheep.world;" in m4Out, m4Out)
        assertTrue("sheep.getPosition();" in m4Out, m4Out)
        assertTrue("sheep.getSheared();" in m4Out, m4Out)
        assertTrue("new TextComponentTranslation(\"m4.key\").getUnformattedText()" in m4Out, m4Out)

        // 5. Refuse ClickEvent.Action.COPY_TO_CLIPBOARD, FlowingFluidBlock, and net.minecraft.stats.Stats
        val (_, badClipRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "clipmod", version = "1.0.0"),
                "src/main/java/org/acme/clip/BadClip.java" to """
                    package org.acme.clip;
                    import net.minecraft.util.text.event.ClickEvent;
                    public class BadClip { Object a = ClickEvent.Action.COPY_TO_CLIPBOARD; }
                """.trimIndent(),
            )
        )
        assertTrue(badClipRes.totalErrors > 0)
        val (_, badFluidRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "flmod", version = "1.0.0"),
                "src/main/java/org/acme/fl/BadFluid.java" to """
                    package org.acme.fl;
                    import net.minecraft.block.FlowingFluidBlock;
                    public class BadFluid { FlowingFluidBlock b; }
                """.trimIndent(),
            )
        )
        assertTrue(badFluidRes.totalErrors > 0)
        val (badStatsDir, badStatsRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "stmod", version = "1.0.0"),
                "src/main/java/org/acme/st/BadStats.java" to """
                    package org.acme.st;
                    import net.minecraft.stats.Stats;
                    public class BadStats { Object s = Stats.ITEM_PICKED_UP; }
                """.trimIndent(),
            )
        )
        assertTrue(badStatsRes.totalErrors > 0)
        assertFalse(badStatsDir.resolve("src/main/resources/mcmod.info").exists())

        // 6. Client-only @SubscribeEvent gets @SideOnly(Side.CLIENT) on universal @Mod class; unshadowed System.exit -> FMLCommonHandler.exitJava
        val (sideExitDir, sideExitRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "semod", version = "1.0.0"),
                "src/main/java/org/acme/se/SideAndExitMod.java" to """
                    package org.acme.se;
                    import net.minecraftforge.client.event.RenderTooltipEvent;
                    import net.minecraftforge.event.entity.living.LivingEvent;
                    import net.minecraftforge.eventbus.api.SubscribeEvent;
                    import net.minecraftforge.fml.common.Mod;
                    @Mod("semod")
                    public class SideAndExitMod {
                        static class ShadowSys { void exit(int c) {} }
                        @SubscribeEvent
                        public void onTip(RenderTooltipEvent.Color e) {}
                        @SubscribeEvent
                        public void onTick(LivingEvent.LivingUpdateEvent e) {}
                        public void quitNow() { System.exit(0); }
                        public void shadowed(ShadowSys System) { System.exit(1); }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, sideExitRes.totalErrors, sideExitRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val seOut = sideExitDir.resolve("src/main/java/org/acme/se/SideAndExitMod.java").readText()
        assertTrue("@net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.CLIENT)\n    @SubscribeEvent\n    public void onTip(RenderTooltipEvent.Color e)" in seOut, seOut)
        assertFalse("@net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.CLIENT)\n    @SubscribeEvent\n    public void onTick" in seOut, seOut)
        assertTrue("net.minecraftforge.fml.common.FMLCommonHandler.instance().exitJava(0, false);" in seOut, seOut)
        assertTrue("public void shadowed(ShadowSys System) { System.exit(1); }" in seOut, seOut)
    }

    @Test
    fun `handles M5 hyphenated modid DISPLAYTEST acceptableRemoteVersions GUI InitGuiEvent RenderSystem fog and Entity getName`() {
        // 1. Positive: hyphenated modId quoting + DISPLAYTEST -> acceptableRemoteVersions="*" + InitGuiEvent + RenderSystem fog + @OnlyIn dedup + Entity.getName().getString()
        val (dir, res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "my-cool-mod", version = "1.2.0"),
                "src/main/java/org/acme/m5/CoolMod.java" to """
                    package org.acme.m5;
                    import org.apache.commons.lang3.tuple.Pair;
                    import net.minecraftforge.fml.ExtensionPoint;
                    import net.minecraftforge.fml.ModLoadingContext;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.fml.network.FMLNetworkConstants;
                    @Mod("my-cool-mod")
                    public class CoolMod {
                        public CoolMod() {
                            ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.DISPLAYTEST, () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (a, b) -> true));
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/m5/ClientStuff.java" to """
                    package org.acme.m5;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import net.minecraft.client.gui.screen.IngameMenuScreen;
                    import net.minecraft.client.gui.widget.button.Button;
                    import net.minecraft.entity.MobEntity;
                    import net.minecraftforge.api.distmarker.Dist;
                    import net.minecraftforge.api.distmarker.OnlyIn;
                    import net.minecraftforge.client.event.EntityViewRenderEvent;
                    import net.minecraftforge.client.event.GuiScreenEvent;
                    import net.minecraftforge.eventbus.api.SubscribeEvent;
                    public class ClientStuff {
                        @OnlyIn(Dist.CLIENT)
                        @SubscribeEvent
                        public void onFog(EntityViewRenderEvent.FogDensity e) {
                            RenderSystem.fogMode(com.mojang.blaze3d.platform.GlStateManager.FogMode.EXP);
                            RenderSystem.fogDensity(0.1F);
                        }
                        @SubscribeEvent
                        public static void onGui(GuiScreenEvent.InitGuiEvent.Post e) {
                            if (e.getGui() instanceof IngameMenuScreen) {
                                Button b = (Button) e.getWidgetList().get(0);
                                e.removeWidget(b);
                                e.addWidget(b);
                            }
                        }
                        public String mobName(MobEntity m) { return m.getName().getString(); }
                    }
                """.trimIndent(),
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val bgOut = dir.resolve("build.gradle").readText()
        assertTrue("'my-cool-mod' {" in bgOut, bgOut)
        val modOut = dir.resolve("src/main/java/org/acme/m5/CoolMod.java").readText()
        assertTrue("acceptableRemoteVersions = \"*\"" in modOut, modOut)
        assertFalse("ExtensionPoint" in modOut || "ModLoadingContext" in modOut || "FMLNetworkConstants" in modOut || "Pair" in modOut, modOut)
        val cliOut = dir.resolve("src/main/java/org/acme/m5/ClientStuff.java").readText()
        assertTrue("import net.minecraft.client.renderer.GlStateManager;" in cliOut, cliOut)
        assertFalse("com.mojang.blaze3d" in cliOut, cliOut)
        assertTrue("GlStateManager.setFog(net.minecraft.client.renderer.GlStateManager.FogMode.EXP);" in cliOut, cliOut)
        assertTrue("GlStateManager.setFogDensity(0.1F);" in cliOut, cliOut)
        assertEquals(1, Regex("@(?:net\\.minecraftforge\\.fml\\.relauncher\\.)?SideOnly\\(").findAll(cliOut.substringBefore("onFog")).count(), cliOut)
        assertEquals(1, Regex("@(?:net\\.minecraftforge\\.fml\\.relauncher\\.)?SideOnly\\(").findAll(cliOut.substringAfter("onFog").substringBefore("onGui")).count(), cliOut)
        assertTrue("GuiIngameMenu" in cliOut && "GuiButton" in cliOut, cliOut)
        assertTrue("e.getButtonList().get(0)" in cliOut, cliOut)
        assertTrue("e.getButtonList().remove(b);" in cliOut, cliOut)
        assertTrue("e.getButtonList().add(b);" in cliOut, cliOut)
        assertTrue("return m.getName();" in cliOut, cliOut)

        // 2. Negative fail-closed tests: non-true DISPLAYTEST predicate, CONFIGGUIFACTORY, unverified RenderSystem call, GatherDataEvent / net.minecraft.data
        val (_, badPred) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "bpmod", version = "1.0.0"),
                "src/main/java/org/acme/bp/BadPred.java" to """
                    package org.acme.bp;
                    import org.apache.commons.lang3.tuple.Pair;
                    import net.minecraftforge.fml.ExtensionPoint;
                    import net.minecraftforge.fml.ModLoadingContext;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.fml.network.FMLNetworkConstants;
                    @Mod("bpmod")
                    public class BadPred {
                        public BadPred() {
                            ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.DISPLAYTEST, () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (a, b) -> false));
                        }
                    }
                """.trimIndent(),
            )
        )
        assertTrue(badPred.totalErrors > 0, "Expected refusal for non-true DISPLAYTEST predicate")

        val (_, badRs) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "rsmod", version = "1.0.0"),
                "src/main/java/org/acme/rs/BadRs.java" to """
                    package org.acme.rs;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    public class BadRs { void draw() { RenderSystem.defaultAlphaFunc(); } }
                """.trimIndent(),
            )
        )
        assertTrue(badRs.totalErrors > 0, "Expected refusal for unverified RenderSystem call")

        val (badDataDir, badData) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "dtmod", version = "1.0.0"),
                "src/main/java/org/acme/dt/BadData.java" to """
                    package org.acme.dt;
                    import net.minecraft.data.DataGenerator;
                    import net.minecraftforge.fml.event.lifecycle.GatherDataEvent;
                    public class BadData { void onData(GatherDataEvent e) { DataGenerator g = e.getGenerator(); } }
                """.trimIndent(),
            )
        )
        assertTrue(badData.totalErrors > 0, "Expected refusal for 1.13+ net.minecraft.data / GatherDataEvent")
        assertFalse(badDataDir.resolve("src/main/resources/mcmod.info").exists())

        val (_, badLazyOpt) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "lomod", version = "1.0.0"),
                "src/main/java/org/acme/lo/BadLo.java" to """
                    package org.acme.lo;
                    import net.minecraftforge.common.util.LazyOptional;
                    public class BadLo { LazyOptional<Object> x; }
                """.trimIndent(),
            )
        )
        assertTrue(badLazyOpt.totalErrors > 0, "Expected refusal for LazyOptional")

        val (_, badArmorMat) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "ammod", version = "1.0.0"),
                "src/main/java/org/acme/am/BadArmorMat.java" to """
                    package org.acme.am;
                    import net.minecraft.item.IArmorMaterial;
                    public abstract class BadArmorMat implements IArmorMaterial {}
                """.trimIndent(),
            )
        )
        assertTrue(badArmorMat.totalErrors > 0, "Expected refusal for IArmorMaterial")
    }

    @Test
    fun `handles M6 Mojmap block item creative tab forward config biome hud dragon world APIs and fails closed`() {
        // 1. Positive: Mojmap AbstractBlock.Properties.of/strength, Item.Properties.tab/stacksTo/durability,
        //    ItemGroup.TABS/makeIcon/fillItemList, World.isClientSide/dimension()==World.END/getEntitiesOfClass,
        //    EnderDragonEntity/EnderCrystalEntity/DragonFightManager/AxisAlignedBB.inflate,
        //    forward PREINITIALIZATION/POSTINITIALIZATION + ModMetadata + ModporterLegacyConfiguration.@Config +
        //    RenderSystem matrix + FontRenderer.drawString(new MatrixStack(), ...) + getChunkBiome + project.property()
        val (dir, res) = runPipeline(
            mapOf(
                "gradle.properties" to "forge_version=1.16.5-36.2.42\n",
                "build.gradle" to """
                    plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
                    group = 'org.acme.m6'
                    version = '1.0.0'
                    archivesBaseName = 'm6mod'
                    dependencies {
                        minecraft 'net.minecraftforge:forge:' + project.property('forge_version')
                    }
                """.trimIndent(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "m6mod", version = "1.0.0"),
                "src/main/java/org/acme/m6/M6Blocks.java" to """
                    package org.acme.m6;
                    import net.minecraft.block.AbstractBlock;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.SoundType;
                    import net.minecraft.block.material.Material;
                    import net.minecraft.item.BlockItem;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.NonNullList;
                    import net.minecraftforge.fml.RegistryObject;
                    import net.minecraftforge.registries.DeferredRegister;
                    import net.minecraftforge.registries.ForgeRegistries;
                    public class M6Blocks {
                        public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, "m6mod");
                        public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "m6mod");
                        public static final RegistryObject<Block> RED = BLOCKS.register("red_plank", () -> new Block(AbstractBlock.Properties.of(Material.WOOD).strength(2.0F).sound(SoundType.WOOD)));
                        public static final RegistryObject<Item> RED_ITEM = ITEMS.register("red_plank", () -> new BlockItem(RED.get(), new Item.Properties().tab(null).stacksTo(16)));
                        public static final ItemGroup TAB = new CustomTab(ItemGroup.TABS.length, "m6tab");
                        public static class CustomTab extends ItemGroup {
                            public CustomTab(int idx, String label) { super(idx, label); }
                            @Override public ItemStack makeIcon() { return new ItemStack(RED.get()); }
                            @Override public void fillItemList(NonNullList<ItemStack> items) { super.fillItemList(items); }
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/m6/M6DragonAndHud.java" to """
                    package org.acme.m6;
                    import java.util.List;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.boss.dragon.EnderDragonEntity;
                    import net.minecraft.entity.item.EnderCrystalEntity;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import net.minecraft.world.biome.Biome;
                    import net.minecraft.world.chunk.Chunk;
                    import net.minecraft.world.end.DragonFightManager;
                    import net.minecraftforge.client.event.RenderGameOverlayEvent;
                    import net.minecraftforge.event.entity.EntityJoinWorldEvent;
                    import net.minecraftforge.eventbus.api.SubscribeEvent;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                    @Mod("m6mod")
                    public class M6DragonAndHud {
                        public M6DragonAndHud() {
                            net.minecraftforge.eventbus.api.IEventBus bus = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();
                            bus.addListener((FMLCommonSetupEvent evt) -> M6DragonAndHud.preInit(evt));
                        }
                        public static void preInit(FMLCommonSetupEvent event) {
                            final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();
                            Runnable modporterLifecycleTask = () -> {
                                System.setProperty("modporter.1165.loaderState", "PREINITIALIZATION");
                                try {
                                    ModporterLegacyLoader.ModMetadata meta = org.acme.m6.ModporterLegacyLoader.currentModMetadata();
                                    meta.autogenerated = false;
                                } catch (Throwable modporterLifecycleErr) {
                                    throw new RuntimeException(modporterLifecycleErr);
                                }
                            };
                            if (event != null) { event.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }
                        }
                        @SubscribeEvent
                        public static void onJoin(EntityJoinWorldEvent e) {
                            World level = e.getWorld();
                            Entity entity = e.getEntity();
                            if (!level.isClientSide && level.dimension() == World.END && entity instanceof EnderDragonEntity) {
                                DragonFightManager dfm = ((EnderDragonEntity) entity).getDragonFight();
                                List<EnderCrystalEntity> list = level.getEntitiesOfClass(EnderCrystalEntity.class, entity.getBoundingBox().inflate(320.0D));
                                for (EnderCrystalEntity c : list) c.kill();
                                dfm.setDragonKilled((EnderDragonEntity) entity);
                            }
                        }
                        @SubscribeEvent
                        public void onHud(RenderGameOverlayEvent.Text e) {
                            Minecraft mc = Minecraft.getInstance();
                            BlockPos pos = new BlockPos(mc.getRenderViewEntity().getPosX(), mc.getRenderViewEntity().getBoundingBox().minY, mc.getRenderViewEntity().getPosZ());
                            Chunk chunk = mc.world.getChunk(pos);
                            Biome b = org.acme.m6.ModporterLegacyWorldCompat.getChunkBiome(chunk, pos, org.acme.m6.ModporterLegacyWorldCompat.worldProvider(mc.world).getBiomeProvider());
                            RenderSystem.pushMatrix();
                            RenderSystem.scaled(1.0, 1.0, 1.0);
                            mc.fontRenderer.drawStringWithShadow(new com.mojang.blaze3d.matrix.MatrixStack(), b.getBiomeName(), 3, 3, 0xFFFFFF);
                            mc.fontRenderer.drawString(new com.mojang.blaze3d.matrix.MatrixStack(), b.getBiomeName(), 3, 15, 0xFFFFFF);
                            RenderSystem.popMatrix();
                        }
                        @SubscribeEvent
                        public static void onUpdate(net.minecraftforge.event.entity.living.LivingEvent.LivingUpdateEvent ev) {
                            ev.getEntity().setMotion(ev.getEntity().getMotion().x, ev.getEntity().getMotion().y - 0.03D, ev.getEntity().getMotion().z);
                            net.minecraft.entity.LivingEntity ent = ev.getEntityLiving();
                            if (((ent) instanceof org.acme.m6.ModporterLegacyWorldCompat.IEntityOwnable || (ent) instanceof net.minecraft.entity.passive.TameableEntity || (ent) instanceof net.minecraft.entity.passive.horse.AbstractHorseEntity)) {
                                Entity owner = org.acme.m6.ModporterLegacyWorldCompat.getOwner(ent);
                                if (owner != null && net.minecraft.potion.Effect.get(13) != null) {
                                    net.minecraft.util.text.Style st = net.minecraft.util.text.Style.EMPTY.setFormatting(net.minecraft.util.text.TextFormatting.AQUA);
                                    if (st != null) owner.getUniqueID();
                                }
                            }
                        }
                        @SubscribeEvent
                        public static void onInput(net.minecraftforge.client.event.InputUpdateEvent ev) {
                            ev.getPlayer().isInWater();
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/m6/M6Config.java" to """
                    package org.acme.m6;
                    import net.minecraftforge.eventbus.api.SubscribeEvent;
                    @ModporterLegacyConfiguration.Config(modid = "m6mod")
                    public class M6Config {
                        @ModporterLegacyConfiguration.Config.Name("Enabled")
                        public static boolean enabled = true;
                        @SubscribeEvent
                        public static void onCfg(ModporterLegacyConfiguration.ConfigChangedEvent.OnConfigChangedEvent e) {
                            ModporterLegacyConfiguration.ConfigManager.sync("m6mod", ModporterLegacyConfiguration.Config.Type.INSTANCE);
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/m6/ModporterLegacyLoader.java" to forwardShim("org.acme.m6", "Loader"),
                "src/main/java/org/acme/m6/ModporterLegacyConfiguration.java" to forwardShim("org.acme.m6", "Configuration"),
                "src/main/java/org/acme/m6/ModporterLegacyWorldCompat.java" to forwardShim("org.acme.m6", "WorldCompat"),
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse(dir.resolve("src/main/java/org/acme/m6/ModporterLegacyLoader.java").exists())
        assertFalse(dir.resolve("src/main/java/org/acme/m6/ModporterLegacyConfiguration.java").exists())
        assertFalse(dir.resolve("src/main/java/org/acme/m6/ModporterLegacyWorldCompat.java").exists())
        val blocksOut = dir.resolve("src/main/java/org/acme/m6/M6Blocks.java").readText()
        assertTrue("this.setHardness(2.0F); this.setResistance(2.0F); this.setSoundType(SoundType.WOOD);" in blocksOut, blocksOut)
        assertTrue("new ItemBlock(RED).setCreativeTab(null).setMaxStackSize(16)" in blocksOut, blocksOut)
        assertTrue("CreativeTabs.CREATIVE_TAB_ARRAY.length" in blocksOut, blocksOut)
        assertTrue("public ItemStack createIcon()" in blocksOut, blocksOut)
        assertTrue("public void displayAllRelevantItems(NonNullList<ItemStack> items)" in blocksOut, blocksOut)
        assertTrue("super.displayAllRelevantItems(items);" in blocksOut, blocksOut)
        val dhOut = dir.resolve("src/main/java/org/acme/m6/M6DragonAndHud.java").readText()
        assertTrue("@Mod.EventHandler\n    public static void preInit(FMLPreInitializationEvent event)" in dhOut, dhOut)
        assertTrue("net.minecraftforge.fml.common.ModMetadata meta = event.getModMetadata();" in dhOut, dhOut)
        assertTrue("!level.isRemote && level.provider.getDimension() == 1" in dhOut, dhOut)
        assertTrue("((EntityDragon) entity).getFightManager()" in dhOut, dhOut)
        assertTrue("level.getEntitiesWithinAABB(EntityEnderCrystal.class, entity.getEntityBoundingBox().grow(320.0D))" in dhOut, dhOut)
        assertTrue("c.onKillCommand();" in dhOut, dhOut)
        assertTrue("dfm.processDragonDeath((EntityDragon) entity);" in dhOut, dhOut)
        assertTrue("mc.getRenderViewEntity().posX" in dhOut && "mc.getRenderViewEntity().getEntityBoundingBox().minY" in dhOut, dhOut)
        assertTrue("chunk.getBiome(pos, mc.world.getBiomeProvider())" in dhOut, dhOut)
        assertTrue("GlStateManager.pushMatrix();" in dhOut && "GlStateManager.scale(1.0, 1.0, 1.0);" in dhOut, dhOut)
        assertTrue("mc.fontRenderer.drawStringWithShadow(b.getBiomeName(), 3, 3, 0xFFFFFF);" in dhOut, dhOut)
        assertTrue("mc.fontRenderer.drawString(b.getBiomeName(), 3, 15, 0xFFFFFF);" in dhOut, dhOut)
        assertTrue("final double _mpMotY = ev.getEntity().motionY - 0.03D;" in dhOut, dhOut)
        assertTrue("_mpMotEnt.motionY = _mpMotY;" in dhOut, dhOut)
        assertTrue("ent instanceof net.minecraft.entity.IEntityOwnable" in dhOut, dhOut)
        assertTrue("((net.minecraft.entity.IEntityOwnable) (ent)).getOwner()" in dhOut, dhOut)
        assertTrue("net.minecraft.potion.Potion.getPotionById(13)" in dhOut, dhOut)
        assertTrue("new net.minecraft.util.text.Style().setColor(net.minecraft.util.text.TextFormatting.AQUA)" in dhOut, dhOut)
        assertTrue("ev.getEntityPlayer().isInWater();" in dhOut, dhOut)
        val cfgOut = dir.resolve("src/main/java/org/acme/m6/M6Config.java").readText()
        assertTrue("@net.minecraftforge.common.config.Config(modid = \"m6mod\")" in cfgOut, cfgOut)
        assertTrue("@net.minecraftforge.common.config.Config.Name(\"Enabled\")" in cfgOut, cfgOut)
        assertTrue("net.minecraftforge.fml.client.event.ConfigChangedEvent.OnConfigChangedEvent" in cfgOut, cfgOut)
        assertTrue("net.minecraftforge.common.config.ConfigManager.sync(\"m6mod\", net.minecraftforge.common.config.Config.Type.INSTANCE);" in cfgOut, cfgOut)

        // 2. Negative fail-closed tests: unsupported MatrixStack usage, currentModMetadata outside PREINITIALIZATION, unresolved project.property()
        val (badMsDir, badMs) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "msmod", version = "1.0.0"),
                "src/main/java/org/acme/ms/BadMs.java" to """
                    package org.acme.ms;
                    import com.mojang.blaze3d.matrix.MatrixStack;
                    public class BadMs { void render(MatrixStack stack) { stack.pushPose(); } }
                """.trimIndent(),
            )
        )
        assertTrue(badMs.totalErrors > 0, "Expected refusal for MatrixStack parameter outside drawString")
        assertFalse(badMsDir.resolve("src/main/resources/mcmod.info").exists())

        val (_, badMeta) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "mmmod", version = "1.0.0"),
                "src/main/java/org/acme/mm/BadMeta.java" to """
                    package org.acme.mm;
                    public class BadMeta { Object m() { return ModporterLegacyLoader.currentModMetadata(); } }
                """.trimIndent(),
            )
        )
        assertTrue(badMeta.totalErrors > 0, "Expected refusal for currentModMetadata() outside PREINITIALIZATION")

        val (_, badProp) = runPipeline(
            mapOf(
                "build.gradle" to """
                    plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
                    group = 'org.acme.bp'
                    version = '1.0.0'
                    dependencies {
                        minecraft 'net.minecraftforge:forge:' + project.property('missing_forge_ver')
                    }
                """.trimIndent(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "bp2", version = "1.0.0"),
            )
        )
        assertTrue(badProp.totalErrors > 0, "Expected refusal for unresolved project.property() in dependencies")

        val (_, badRgb) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "rgbmod", version = "1.0.0"),
                "src/main/java/org/acme/rgb/BadRgb.java" to """
                    package org.acme.rgb;
                    import net.minecraft.util.text.Color;
                    import net.minecraft.util.text.Style;
                    public class BadRgb { Style s = Style.EMPTY.withColor(Color.fromRgb(0xFF0000)); }
                """.trimIndent(),
            )
        )
        assertTrue(badRgb.totalErrors > 0, "Expected refusal for 1.16+ RGB net.minecraft.util.text.Color")

        val (_, badMixedRs) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "mrsmod", version = "1.0.0"),
                "src/main/java/org/acme/mrs/BadMixedRs.java" to """
                    package org.acme.mrs;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    public class BadMixedRs {
                        void draw() {
                            RenderSystem.pushMatrix();
                            Object x = RenderSystem.class;
                            RenderSystem.popMatrix();
                        }
                    }
                """.trimIndent(),
            )
        )
        assertTrue(badMixedRs.totalErrors > 0, "Expected identity-tracked refusal when valid RenderSystem calls coexist with RenderSystem.class")
    }

    @Test
    fun `handles M7 Mojmap combat blockstate worldinfo pet-teleporter and construction-event rules and fails closed`() {
        val (dir, res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "m7mod", version = "1.0.0"),
                "src/main/java/org/acme/m7/M7Mod.java" to """
                    package org.acme.m7;
                    import java.util.List;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.RedstoneWireBlock;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.entity.passive.RabbitEntity;
                    import net.minecraft.entity.passive.TameableEntity;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.text.TextFormatting;
                    import net.minecraft.util.text.TranslationTextComponent;
                    import net.minecraft.world.Teleporter;
                    import net.minecraft.world.World;
                    import net.minecraft.world.server.ServerWorld;
                    import net.minecraftforge.event.entity.living.LivingAttackEvent;
                    import net.minecraftforge.event.entity.player.AttackEntityEvent;
                    import net.minecraftforge.event.entity.player.ItemTooltipEvent;
                    import net.minecraftforge.eventbus.api.SubscribeEvent;
                    import net.minecraftforge.fml.common.Mod;
                    import org.acme.m7.ModporterLegacyWorldCompat;
                    @Mod("m7mod")
                    public class M7Mod {
                        public void onConstruct(ModporterLegacyLoader.FMLConstructionEvent event) {
                            Object cls = ModporterLegacyWorldCompat.FMLLog.class;
                            if (cls != null) ModporterLegacyWorldCompat.ReflectionHelper.findField(ModporterLegacyWorldCompat.FMLLog.class, "log");
                        }
                        @SubscribeEvent
                        public static void onAttack(LivingAttackEvent event) {
                            Entity src = event.getSource().getDirectEntity();
                            if (src instanceof PlayerEntity) {
                                PlayerEntity p = (PlayerEntity) src;
                                LivingEntity v = event.getEntityLiving();
                                if (p.isCrouching()) {
                                    float yaw = p.yRot + p.xRot;
                                    v.knockback(0.5F, yaw, 0.0D);
                                }
                            }
                        }
                        public static void misc(World w, BlockPos pos, RabbitEntity r, TameableEntity pet, MinecraftServer srv, Teleporter tp, ItemStack st) {
                            if (w.getWorldInfo() instanceof net.minecraft.world.storage.IServerWorldInfo) {
                                ((net.minecraft.world.storage.IServerWorldInfo) w.getWorldInfo()).setRaining(false);
                            }
                            BlockState bs = w.getBlockState(pos);
                            int pow = bs.get(RedstoneWireBlock.POWER);
                            boolean solid = w.getBlockState(pos).isSolid();
                            long t = w.getGameTime();
                            r.entityDropItem(st);
                            boolean dmg = st.isDamageable();
                            double h = pet.getHeight();
                            boolean sit = pet.isQueuedToSit();
                            List<Entity> ents = org.acme.m7.ModporterLegacyWorldCompat.getLoadedEntities(w);
                            int dim = org.acme.m7.ModporterLegacyWorldCompat.dimensionId(pet);
                            ServerWorld sw = org.acme.m7.ModporterLegacyWorldCompat.getServerWorld(srv, org.acme.m7.ModporterLegacyWorldCompat.dimensionId(pet));
                            org.acme.m7.ModporterLegacyWorldCompat.changeDimension(pet, dim, tp);
                            RenderSystem.enableColorMaterial();
                            RenderSystem.disableColorMaterial();
                            if (pow > 0 && solid && t > 0 && h > 0 && sit && dmg && ents != null && sw != null) {}
                        }
                        @SubscribeEvent
                        public static void onTooltipAndAtk(ItemTooltipEvent ev) {
                            List<String> tips = org.acme.m7.ModporterLegacyWorldCompat.asStringTooltipList(ev.getToolTip());
                            TranslationTextComponent tc = new TranslationTextComponent("k");
                            tc.getStyle().setFormatting(TextFormatting.RED);
                            if (Screen.hasControlDown()) {
                                Minecraft.getInstance().ingameGUI.setOverlayMessage(new net.minecraft.util.text.StringTextComponent(tc), false);
                                ev.getToolTip().add(0, new net.minecraft.util.text.StringTextComponent(tc.getString()));
                            }
                            if (tips.isEmpty()) {}
                        }
                        @SubscribeEvent
                        public static void onAtkEntity(AttackEntityEvent ev) {
                            ev.getPlayer().isCreative();
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/m7/ModporterLegacyLoader.java" to forwardShim("org.acme.m7", "Loader"),
                "src/main/java/org/acme/m7/ModporterLegacyWorldCompat.java" to forwardShim("org.acme.m7", "WorldCompat"),
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse(dir.resolve("src/main/java/org/acme/m7/ModporterLegacyLoader.java").exists())
        assertFalse(dir.resolve("src/main/java/org/acme/m7/ModporterLegacyWorldCompat.java").exists())
        val out = dir.resolve("src/main/java/org/acme/m7/M7Mod.java").readText()
        assertFalse("ModporterLegacyWorldCompat" in out, out)
        assertTrue("@Mod.EventHandler\n    public void onConstruct(net.minecraftforge.fml.common.event.FMLConstructionEvent event)" in out, out)
        assertTrue("net.minecraftforge.fml.relauncher.ReflectionHelper.findField(net.minecraftforge.fml.common.FMLLog.class, \"log\")" in out, out)
        assertTrue("event.getSource().getImmediateSource()" in out, out)
        assertTrue("p.isSneaking()" in out, out)
        assertTrue("p.rotationYaw + p.rotationPitch" in out, out)
        assertTrue("v.knockBack(null, 0.5F, yaw, 0.0D);" in out, out)
        assertTrue("net.minecraft.world.storage.WorldInfo" in out, out)
        assertTrue("bs.getValue(BlockRedstoneWire.POWER)" in out, out)
        assertTrue("w.getBlockState(pos).getMaterial().isSolid()" in out, out)
        assertTrue("w.getTotalWorldTime()" in out, out)
        assertTrue("r.entityDropItem(st, 0.0F);" in out, out)
        assertTrue("st.isItemStackDamageable();" in out, out)
        assertTrue("double h = pet.height;" in out, out)
        assertTrue("boolean sit = pet.isSitting();" in out, out)
        assertTrue("w.loadedEntityList" in out, out)
        assertTrue("int dim = pet.dimension;" in out, out)
        assertTrue("srv.getWorld(pet.dimension)" in out, out)
        assertTrue("pet.changeDimension(dim, tp);" in out, out)
        assertTrue("GlStateManager.enableColorMaterial();" in out && "GlStateManager.disableColorMaterial();" in out, out)
        assertTrue("List<String> tips = ev.getToolTip();" in out, out)
        assertTrue("tc.getStyle().setColor(TextFormatting.RED);" in out, out)
        assertTrue("GuiScreen.isCtrlKeyDown()" in out, out)
        assertTrue("Minecraft.getMinecraft().ingameGUI.setOverlayMessage(tc, false);" in out, out)
        assertTrue("ev.getToolTip().add(0, tc.getUnformattedText());" in out, out)
        assertTrue("ev.getEntityPlayer().isCreative();" in out, out)

        // Negative: non-identifier dimensionId(world.getDimensionKey()) must NOT be rewritten to .dimension (keeps shim -> fails closed)
        val (badDimDir, badDimRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "bdim", version = "1.0.0"),
                "src/main/java/org/acme/bd/BadDim.java" to """
                    package org.acme.bd;
                    import net.minecraft.world.World;
                    public class BadDim {
                        int d(World w) { return org.acme.bd.ModporterLegacyWorldCompat.dimensionId(w.getDimensionKey()); }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/bd/ModporterLegacyWorldCompat.java" to forwardShim("org.acme.bd", "WorldCompat"),
            )
        )
        assertTrue(badDimRes.totalErrors > 0, "Expected fail-closed refusal when dimensionId(world.getDimensionKey()) keeps shim alive")
        assertFalse(badDimDir.resolve("src/main/resources/mcmod.info").exists())

        // Negative: non-Entity NameExpr in dimensionId(nonEntity) must NOT rewrite to .dimension; post-rewrite residual shim guard fails closed atomically
        val (badNonEntDir, badNonEntRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "bdim2", version = "1.0.0"),
                "src/main/java/org/acme/bd2/BadNonEntDim.java" to """
                    package org.acme.bd2;
                    public class BadNonEntDim {
                        int d(Object dimKey) { return org.acme.bd2.ModporterLegacyWorldCompat.dimensionId(dimKey); }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/bd2/ModporterLegacyWorldCompat.java" to forwardShim("org.acme.bd2", "WorldCompat"),
            )
        )
        assertTrue(badNonEntRes.totalErrors > 0, "Expected fail-closed refusal for non-Entity dimensionId(dimKey)")
        assertFalse(badNonEntDir.resolve("src/main/resources/mcmod.info").exists())

        // Negative: asStringTooltipList(x) on same line as unsupported shim call must NOT swallow the unsupported call
        val (badSameLineDir, badSameLineRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "bsl", version = "1.0.0"),
                "src/main/java/org/acme/bsl/BadSameLine.java" to """
                    package org.acme.bsl;
                    import java.util.List;
                    public class BadSameLine {
                        void pair(Object a, Object b) {}
                        void f(List<String> tips) {
                            pair(org.acme.bsl.ModporterLegacyWorldCompat.asStringTooltipList(tips), org.acme.bsl.ModporterLegacyWorldCompat.unsupportedCall());
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/bsl/ModporterLegacyWorldCompat.java" to forwardShim("org.acme.bsl", "WorldCompat"),
            )
        )
        assertTrue(badSameLineRes.totalErrors > 0, "Expected fail-closed refusal when unsupported shim call shares line with asStringTooltipList")
        assertFalse(badSameLineDir.resolve("src/main/resources/mcmod.info").exists())
    }

    @Test
    fun `handles M8 RenderSystem color4f models resource-locations registries loot-context block-log-axis and fails closed`() {
        val (dir, res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "m8mod", version = "1.0.0"),
                "src/main/resources/META-INF/accesstransformer.cfg" to "public-f net.minecraft.item.Item field_77701_a # group\n",
                "src/main/java/org/acme/m8/M8Mod.java" to """
                    package org.acme.m8;
                    import java.util.Random;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.IGrowable;
                    import net.minecraft.block.RotatedPillarBlock;
                    import net.minecraft.client.renderer.model.ModelResourceLocation;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.inventory.IInventory;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.util.NonNullList;
                    import net.minecraft.util.ResourceLocation;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import net.minecraft.world.server.ServerWorld;
                    import net.minecraftforge.event.world.BlockEvent;
                    import net.minecraftforge.fml.common.Mod;
                    import org.acme.m8.ModporterLegacyModels;
                    import org.acme.m8.ModporterLegacyResourceLocations;
                    import org.acme.m8.ModporterLegacyRegistries;
                    import org.acme.m8.ModporterLegacyBlockEnums;
                    import org.acme.m8.ModporterLegacyWorldCompat;
                    @Mod("m8mod")
                    public class M8Mod {
                        public void demo(
                            World w, BlockPos pos, Entity ent, PlayerEntity p, IInventory inv,
                            Item item, Block blk, IGrowable ig, Random rand, BlockEvent.EntityPlaceEvent pev,
                            NonNullList<ItemStack> drops
                        ) {
                            RenderSystem.color4f(1.0F, 0.5F, 0.25F, 1.0F);
                            RenderSystem.color3f(1.0F, 1.0F, 1.0F);
                            ResourceLocation rl = org.acme.m8.ModporterLegacyResourceLocations.of("m8mod", "thing");
                            org.acme.m8.ModporterLegacyModels.setCustomModelResourceLocation(item, 0, new ModelResourceLocation(rl, "inventory"));
                            Block b2 = org.acme.m8.ModporterLegacyRegistries.blocks().getObject(rl);
                            Item i2 = org.acme.m8.ModporterLegacyRegistries.items().getObject(rl);
                            Item i3 = org.acme.m8.ModporterLegacyWorldCompat.getItemByNameOrId("minecraft:stone");
                            Object rec = new org.acme.m8.ModporterLegacyWorldCompat.ShapelessOreRecipe(rl, i3);
                            boolean isDirt = b2 instanceof ModporterLegacyWorldCompat.BlockDirt || b2 instanceof ModporterLegacyWorldCompat.BlockTorch;
                            org.acme.m8.ModporterLegacyWorldCompat.spawnEntity(w, ent);
                            PlayerEntity ep = org.acme.m8.ModporterLegacyWorldCompat.getEventPlayer(pev);
                            Object eh = org.acme.m8.ModporterLegacyWorldCompat.getEventHand(pev);
                            org.acme.m8.ModporterLegacyWorldCompat.displayGUIChest(ep, inv);
                            LootTable lt = org.acme.m8.ModporterLegacyWorldCompat.getLootTableManager(w).getLootTableFromLocation(rl);
                            net.minecraft.loot.LootContext.Builder lb = new net.minecraft.loot.LootContext.Builder((ServerWorld) w);
                            lb.withLuck(1.0F).withNullableParameter(net.minecraft.loot.LootParameters.LAST_DAMAGE_PLAYER, p);
                            lt.fillInventory(inv, rand, lb.build(org.acme.m8.ModporterLegacyWorldCompat.LEGACY_LOOT_PARAMETER_SET));
                            org.acme.m8.ModporterLegacyWorldCompat.growBlock(ig, w, rand, pos, w.getBlockState(pos));
                            org.acme.m8.ModporterLegacyWorldCompat.collectBlockDrops(drops, blk, w, pos, w.getBlockState(pos), 0);
                            if (w.getBlockState(pos).getValues().get(RotatedPillarBlock.AXIS).equals(ModporterLegacyBlockEnums.BlockLogEnumAxis.Y)) {
                                BlockState s = w.getBlockState(pos).with(RotatedPillarBlock.AXIS, (ModporterLegacyBlockEnums.BlockLogEnumAxis.NONE).toAxis());
                                if (s != null && isDirt && i2 != null && rec != null && eh != null) {}
                            }
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/m8/ModporterLegacyModels.java" to forwardShim("org.acme.m8", "Models"),
                "src/main/java/org/acme/m8/ModporterLegacyResourceLocations.java" to forwardShim("org.acme.m8", "ResourceLocations"),
                "src/main/java/org/acme/m8/ModporterLegacyRegistries.java" to forwardShim("org.acme.m8", "Registries"),
                "src/main/java/org/acme/m8/ModporterLegacyBlockEnums.java" to forwardShim("org.acme.m8", "BlockEnums"),
                "src/main/java/org/acme/m8/ModporterLegacyWorldCompat.java" to forwardShim("org.acme.m8", "WorldCompat"),
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse(dir.resolve("src/main/resources/META-INF/accesstransformer.cfg").exists())
        for (shim in listOf("ModporterLegacyModels.java", "ModporterLegacyResourceLocations.java", "ModporterLegacyRegistries.java", "ModporterLegacyBlockEnums.java", "ModporterLegacyWorldCompat.java")) {
            assertFalse(dir.resolve("src/main/java/org/acme/m8/$shim").exists(), "Expected $shim to be pruned")
        }
        val out = dir.resolve("src/main/java/org/acme/m8/M8Mod.java").readText()
        assertFalse("ModporterLegacy" in out, out)
        assertFalse("RotatedPillarBlock" in out, out)
        assertFalse("LootParameters" in out, out)
        assertTrue("GlStateManager.color(1.0F, 0.5F, 0.25F, 1.0F);" in out, out)
        assertTrue("GlStateManager.color(1.0F, 1.0F, 1.0F);" in out, out)
        assertTrue("new net.minecraft.util.ResourceLocation(\"m8mod\", \"thing\")" in out, out)
        assertTrue("net.minecraftforge.client.model.ModelLoader.setCustomModelResourceLocation(item, 0," in out, out)
        assertTrue("net.minecraft.block.Block.REGISTRY.getObject(rl)" in out, out)
        assertTrue("net.minecraft.item.Item.REGISTRY.getObject(rl)" in out, out)
        assertTrue("net.minecraft.item.Item.getByNameOrId(\"minecraft:stone\")" in out, out)
        assertTrue("new net.minecraftforge.oredict.ShapelessOreRecipe(rl, i3)" in out, out)
        assertTrue("net.minecraft.block.BlockDirt" in out && "net.minecraft.block.BlockTorch" in out, out)
        assertTrue("w.spawnEntity(ent);" in out, out)
        assertTrue("pev.getPlayer()" in out && "pev.getHand()" in out, out)
        assertTrue("ep.displayGUIChest(inv);" in out, out)
        assertTrue("w.getLootTableManager().getLootTableFromLocation(rl)" in out, out)
        assertTrue("net.minecraft.world.storage.loot.LootContext.Builder lb = new net.minecraft.world.storage.loot.LootContext.Builder((WorldServer) w);" in out, out)
        assertTrue("lb.withLuck(1.0F).withPlayer(p);" in out, out)
        assertTrue("lt.fillInventory(inv, rand, lb.build());" in out, out)
        assertTrue("ig.grow(w, rand, pos, w.getBlockState(pos));" in out, out)
        assertTrue("blk.getDrops(drops, w, pos, w.getBlockState(pos), 0);" in out, out)
        assertTrue("w.getBlockState(pos).getProperties().get(net.minecraft.block.BlockLog.LOG_AXIS).equals(net.minecraft.block.BlockLog.EnumAxis.Y)" in out, out)
        assertTrue("w.getBlockState(pos).withProperty(net.minecraft.block.BlockLog.LOG_AXIS, net.minecraft.block.BlockLog.EnumAxis.NONE)" in out, out)

        // Negative: unsupported LootParameters key must fail closed atomically
        val (badLpDir, badLpRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "blp", version = "1.0.0"),
                "src/main/java/org/acme/blp/BadLp.java" to """
                    package org.acme.blp;
                    public class BadLp {
                        Object x() { return net.minecraft.loot.LootParameters.TOOL; }
                    }
                """.trimIndent(),
            )
        )
        assertTrue(badLpRes.totalErrors > 0, "Expected fail-closed refusal for unsupported LootParameters.TOOL")
        assertFalse(badLpDir.resolve("src/main/resources/mcmod.info").exists())

        // Negative: live un-restored ModporterLegacyModels call must fail closed atomically
        val (badModDir, badModRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "bmod", version = "1.0.0"),
                "src/main/java/org/acme/bm/BadModels.java" to """
                    package org.acme.bm;
                    public class BadModels {
                        void f() { org.acme.bm.ModporterLegacyModels.setItemStackRenderer(null, null); }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/bm/ModporterLegacyModels.java" to forwardShim("org.acme.bm", "Models"),
            )
        )
        assertTrue(badModRes.totalErrors > 0, "Expected fail-closed refusal for live un-restored ModporterLegacyModels shim")
        assertFalse(badModDir.resolve("src/main/resources/mcmod.info").exists())
    }

    @Test
    fun `handles M8 Wave 2 SidedProxy proxy-lifecycle AbstractGui blit EntityAITasks OreDictionary LWJGL MapGen and fails closed on conflicts`() {
        val (dir, res) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "m8w2", version = "1.0.0"),
                "src/main/java/org/acme/m8w2/CommonProxy.java" to """
                    package org.acme.m8w2;
                    import java.io.File;
                    import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                    public class CommonProxy {
                        public void preinit(FMLCommonSetupEvent event) { loadCfg(event); }
                        public void init(FMLCommonSetupEvent event) {}
                        private void loadCfg(FMLCommonSetupEvent event) {
                            File f = new File(net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile(), "m8w2.cfg");
                            if (f.exists()) {}
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/m8w2/ClientProxy.java" to """
                    package org.acme.m8w2;
                    import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                    public class ClientProxy extends CommonProxy {
                        @Override
                        public void preinit(FMLCommonSetupEvent event) { super.preinit(event); }
                        @Override
                        public void init(FMLCommonSetupEvent event) { super.init(event); }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/m8w2/M8W2Mod.java" to """
                    package org.acme.m8w2;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.HorizontalBlock;
                    import net.minecraft.block.IGrowable;
                    import net.minecraft.block.ShulkerBoxBlock;
                    import net.minecraft.client.gui.AbstractGui;
                    import net.minecraft.client.settings.KeyBinding;
                    import net.minecraft.entity.EntityClassification;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.entity.ai.attributes.Attributes;
                    import net.minecraft.entity.ai.goal.Goal;
                    import net.minecraft.entity.passive.ChickenEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.nbt.CompoundNBT;
                    import net.minecraft.util.ResourceLocation;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import net.minecraft.world.biome.Biome;
                    import net.minecraft.world.biome.Biomes;
                    import net.minecraftforge.client.event.RenderGameOverlayEvent;
                    import net.minecraftforge.client.gui.ForgeIngameGui;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                    @Mod("m8w2")
                    public class M8W2Mod {
                        public static CommonProxy proxy;
                        private static final class ModporterClientProxyCreator {
                            static java.util.function.Supplier<CommonProxy> supplier() { return () -> new org.acme.m8w2.ClientProxy(); }
                        }
                        private static final class ModporterServerProxyCreator {
                            static java.util.function.Supplier<CommonProxy> supplier() { return () -> new org.acme.m8w2.CommonProxy(); }
                        }
                        public M8W2Mod() {
                            proxy = net.minecraftforge.fml.DistExecutor.unsafeRunForDist(() -> ModporterClientProxyCreator.supplier(), () -> ModporterServerProxyCreator.supplier());
                            net.minecraftforge.eventbus.api.IEventBus modEventBus = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();
                            modEventBus.addListener(this::preinit);
                            modEventBus.addListener(net.minecraftforge.eventbus.api.EventPriority.LOW, this::init);
                        }
                        public void preinit(FMLCommonSetupEvent event) {
                            final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();
                            Runnable modporterLifecycleTask = () -> {
                                System.setProperty("modporter.1165.loaderState", "PREINITIALIZATION");
                                try {
                                    proxy.preinit(event);
                                } catch (Throwable modporterLifecycleErr) {
                                    throw new RuntimeException(modporterLifecycleErr);
                                }
                            };
                            if (event != null) { event.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }
                        }
                        public void init(FMLCommonSetupEvent event) {
                            final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();
                            Runnable modporterLifecycleTask = () -> {
                                System.setProperty("modporter.1165.loaderState", "INITIALIZATION");
                                try {
                                    proxy.init(event);
                                } catch (Throwable modporterLifecycleErr) {
                                    throw new RuntimeException(modporterLifecycleErr);
                                }
                            };
                            if (event != null) { event.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }
                        }
                        public static void helpers(World w, BlockPos pos, Object growable, ChickenEntity c, ItemStack st, KeyBinding kb, Item it, ModporterLegacyWorldCompat.InitMapGenEvent mge) {
                            AbstractGui.blit(new com.mojang.blaze3d.matrix.MatrixStack(), 1, 2, 0.0F, 0.0F, 9, 9, 9, 9);
                            org.acme.m8w2.ModporterLegacyWorldCompat.growBlock(((IGrowable) growable), w, w.rand, pos, w.getBlockState(pos));
                            c.goalSelector.addGoal(org.acme.m8w2.ModporterLegacyWorldCompat.getTaskEntries(c.goalSelector).size(), null);
                            ResourceLocation egg = org.acme.m8w2.ModporterLegacyWorldCompat.getSpawnEggEntityId(st);
                            int[] ids = ModporterLegacyWorldCompat.OreDictionary.getOreIDs(st);
                            boolean shift = ModporterLegacyLwjgl.Keyboard.isKeyDown(ModporterLegacyLwjgl.Keyboard.KEY_LSHIFT) && ModporterLegacyLwjgl.Keyboard.isKeyDown(kb.getKey().getKeyCode());
                            Biome b = org.acme.m8w2.ModporterLegacyWorldCompat.worldProvider(w).getBiome(pos);
                            boolean swamp = org.acme.m8w2.ModporterLegacyWorldCompat.isBiome(b, Biomes.SWAMP) || org.acme.m8w2.ModporterLegacyWorldCompat.isBiome(b, Biomes.SNOWY_TAIGA);
                            Object regIt = org.acme.m8w2.ModporterModBusRegistrations.noopTranslationKey(org.acme.m8w2.ModporterModBusRegistrations.setCreativeTab(it, ItemGroup.MISC), "m8w2:it");
                            Object spawns = org.acme.m8w2.ModporterModBusRegistrations.getMutableBiomeSpawnList(b, EntityClassification.MONSTER);
                            ResourceLocation ek = org.acme.m8w2.ModporterModBusRegistrations.getEntityKey(ChickenEntity.class);
                            BlockState bs = w.getBlockState(pos);
                            boolean hasFace = bs.hasProperty(HorizontalBlock.HORIZONTAL_FACING);
                            boolean guiFlag = ForgeIngameGui.renderHelmet;
                            ResourceLocation icons = AbstractGui.GUI_ICONS_LOCATION;
                            Class<?> shulk = ShulkerBoxBlock.class;
                            if (st.hasTag()) { st.getTag().putInt("k", 1); } else { st.setTag(new CompoundNBT()); }
                            if (egg != null && ids != null && shift && swamp && regIt != null && mge != null && spawns != null && ek != null && hasFace && guiFlag && icons != null && shulk != null) {}
                        }
                        public static double hud(LivingEntity le, RenderGameOverlayEvent.Post ev) {
                            return le.getAttribute(Attributes.ARMOR_TOUGHNESS).getValue() + ev.getWindow().getScaledWidth();
                        }
                        static class DummyGoal extends Goal {
                            @Override public boolean shouldExecute() { return false; }
                            @Override public void tick() {}
                        }
                        static class DummyItem extends Item {
                            public DummyItem() { super(new net.minecraft.item.Item.Properties().group(ItemGroup.MISC).maxStackSize(1)); }
                            @Override
                            public void addInformation(ItemStack stack, World world, java.util.List<net.minecraft.util.text.ITextComponent> tooltip, net.minecraft.client.util.ITooltipFlag flag) {
                                tooltip.add(new net.minecraft.util.text.StringTextComponent(new net.minecraft.util.text.TranslationTextComponent("k").getString()));
                                getOrCreateTag(stack).putInt("xp", 1);
                            }
                            private CompoundNBT getOrCreateTag(ItemStack stack) {
                                if (!stack.hasTag()) stack.setTag(new CompoundNBT());
                                return stack.getTag();
                            }
                            @Override
                            public void setDamage(ItemStack stack, int damage) {
                                if (!org.acme.m8w2.ModporterLegacyWorldCompat.enterItemSetDamage(DummyItem.class, stack)) {
                                    super.setDamage(stack, damage);
                                    return;
                                }
                                try {
                                    int x = damage;
                                    if (x < 0) {}
                                } finally {
                                    org.acme.m8w2.ModporterLegacyWorldCompat.exitItemSetDamage(DummyItem.class, stack);
                                }
                            }
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/m8w2/ModporterLegacyWorldCompat.java" to forwardShim("org.acme.m8w2", "WorldCompat"),
                "src/main/java/org/acme/m8w2/ModporterLegacyLwjgl.java" to forwardShim("org.acme.m8w2", "Lwjgl"),
                "src/main/java/org/acme/m8w2/ModporterModBusRegistrations.java" to forwardRegistrar("org.acme.m8w2", "m8w2"),
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse(dir.resolve("src/main/java/org/acme/m8w2/ModporterLegacyWorldCompat.java").exists())
        assertFalse(dir.resolve("src/main/java/org/acme/m8w2/ModporterLegacyLwjgl.java").exists())
        assertFalse(dir.resolve("src/main/java/org/acme/m8w2/ModporterModBusRegistrations.java").exists())
        val modOut = dir.resolve("src/main/java/org/acme/m8w2/M8W2Mod.java").readText()
        assertTrue("@net.minecraftforge.fml.common.SidedProxy(clientSide = \"org.acme.m8w2.ClientProxy\", serverSide = \"org.acme.m8w2.CommonProxy\")" in modOut, modOut)
        assertFalse("ModporterClientProxyCreator" in modOut || "DistExecutor" in modOut || "ModporterLegacy" in modOut || "ModporterModBusRegistrations" in modOut, modOut)
        assertTrue("Gui.drawModalRectWithCustomSizedTexture(1, 2, 0.0F, 0.0F, 9, 9, 9, 9);" in modOut, modOut)
        assertTrue("((IGrowable) growable).grow(w, w.rand, pos, w.getBlockState(pos));" in modOut, modOut)
        assertTrue("c.tasks.addTask(c.tasks.taskEntries.size(), null);" in modOut, modOut)
        assertTrue("net.minecraft.item.ItemMonsterPlacer.getNamedIdFrom(st)" in modOut, modOut)
        assertTrue("net.minecraftforge.oredict.OreDictionary.getOreIDs(st)" in modOut, modOut)
        assertTrue("org.lwjgl.input.Keyboard.isKeyDown(org.lwjgl.input.Keyboard.KEY_LSHIFT)" in modOut, modOut)
        assertTrue("org.lwjgl.input.Keyboard.isKeyDown(kb.getKeyCode())" in modOut, modOut)
        assertTrue("w.getBiome(pos)" in modOut, modOut)
        assertTrue("(b == Biomes.SWAMPLAND) || (b == Biomes.COLD_TAIGA)" in modOut, modOut)
        assertTrue("it.setCreativeTab(CreativeTabs.MISC).setTranslationKey(\"m8w2:it\")" in modOut, modOut)
        assertTrue("b.getSpawnableList(EnumCreatureType.MONSTER)" in modOut, modOut)
        assertTrue("net.minecraft.entity.EntityList.getKey(EntityChicken.class)" in modOut, modOut)
        assertTrue("bs.getPropertyKeys().contains(BlockHorizontal.FACING)" in modOut, modOut)
        assertTrue("GuiIngameForge.renderHelmet" in modOut, modOut)
        assertTrue("Gui.ICONS" in modOut, modOut)
        assertTrue("BlockShulkerBox.class" in modOut, modOut)
        assertTrue("st.hasTagCompound()" in modOut && "st.getTagCompound().setInteger(\"k\", 1)" in modOut && "st.setTagCompound(new NBTTagCompound())" in modOut, modOut)
        assertTrue("le.getEntityAttribute(SharedMonsterAttributes.ARMOR_TOUGHNESS).getAttributeValue() + ev.getResolution().getScaledWidth()" in modOut, modOut)
        assertTrue("public void updateTask() {}" in modOut, modOut)
        assertTrue("super();\n        this.setCreativeTab(CreativeTabs.MISC);\n        this.setMaxStackSize(1);" in modOut, modOut)
        assertTrue("java.util.List<String> tooltip" in modOut, modOut)
        assertTrue("tooltip.add(new net.minecraft.util.text.TextComponentTranslation(\"k\").getUnformattedText());" in modOut, modOut)
        assertTrue("getOrCreateTag(stack).setInteger(\"xp\", 1);" in modOut, modOut)
        assertTrue("int x = damage;" in modOut && "enterItemSetDamage" !in modOut, modOut)
        val commonOut = dir.resolve("src/main/java/org/acme/m8w2/CommonProxy.java").readText()
        assertTrue("public void preinit(FMLPreInitializationEvent event)" in commonOut, commonOut)
        assertTrue("public void init(FMLInitializationEvent event)" in commonOut, commonOut)
        assertTrue("private void loadCfg(FMLPreInitializationEvent event)" in commonOut, commonOut)
        assertTrue("event.getModConfigurationDirectory()" in commonOut, commonOut)
        assertFalse("FMLPaths" in commonOut || "FMLCommonSetupEvent" in commonOut, commonOut)
        val clientOut = dir.resolve("src/main/java/org/acme/m8w2/ClientProxy.java").readText()
        assertTrue("public void preinit(FMLPreInitializationEvent event)" in clientOut, clientOut)
        assertTrue("public void init(FMLInitializationEvent event)" in clientOut, clientOut)

        // Negative: proxy method invoked from CONFLICTING phases (PREINITIALIZATION and INITIALIZATION) must fail closed atomically
        val (badConfDir, badConfRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "bconf", version = "1.0.0"),
                "src/main/java/org/acme/bc/P.java" to """
                    package org.acme.bc;
                    import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                    public class P { public void shared(FMLCommonSetupEvent e) {} }
                """.trimIndent(),
                "src/main/java/org/acme/bc/M.java" to """
                    package org.acme.bc;
                    import net.minecraftforge.fml.common.Mod;
                    import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                    @Mod("bconf")
                    public class M {
                        P p = new P();
                        public M() {
                            net.minecraftforge.eventbus.api.IEventBus b = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();
                            b.addListener(this::a); b.addListener(this::b);
                        }
                        public void a(FMLCommonSetupEvent e) {
                            final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();
                            Runnable modporterLifecycleTask = () -> { System.setProperty("modporter.1165.loaderState", "PREINITIALIZATION"); try { p.shared(e); } catch (Throwable modporterLifecycleErr) { throw new RuntimeException(modporterLifecycleErr); } };
                            if (e != null) { e.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }
                        }
                        public void b(FMLCommonSetupEvent e) {
                            final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();
                            Runnable modporterLifecycleTask = () -> { System.setProperty("modporter.1165.loaderState", "INITIALIZATION"); try { p.shared(e); } catch (Throwable modporterLifecycleErr) { throw new RuntimeException(modporterLifecycleErr); } };
                            if (e != null) { e.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }
                        }
                    }
                """.trimIndent(),
            )
        )
        assertTrue(badConfRes.passResults.flatMap { it.errors }.any { "conflicting Forge lifecycle phases" in it })
        assertFalse(badConfDir.resolve("src/main/resources/mcmod.info").exists())

        // Negative: any shade coordinate must still fail closed atomically
        val (badShadeDir, badShadeRes) = runPipeline(
            mapOf(
                "build.gradle" to baseBuildGradle().replace(
                    "minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'",
                    "minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'\n    shade 'com.example:unmapped:1.0.0'",
                ),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(modId = "bshd", version = "1.0.0"),
                "src/main/java/org/acme/bshd/ModA.java" to "package org.acme.bshd;\npublic class ModA {}\n",
            )
        )
        assertTrue(badShadeRes.totalErrors > 0, "Expected fail-closed refusal for unmapped shade coordinate")
        assertFalse(badShadeDir.resolve("src/main/resources/mcmod.info").exists())
    }

    @Test
    fun refusesModifiedWrappersAndUnprovenOwnersAtomically() {
        val samples = listOf(
            """
                package demo;
                import net.minecraft.item.Item;
                import net.minecraft.item.ItemStack;
                class Custom extends Item {
                    public void setDamage(ItemStack stack, int damage) {
                        if (!demo.ModporterLegacyWorldCompat.enterItemSetDamage(Custom.class, stack)) {
                            super.setDamage(stack, damage);
                            return;
                        }
                        try { update(); } finally {
                            persist();
                            demo.ModporterLegacyWorldCompat.exitItemSetDamage(Custom.class, stack);
                        }
                    }
                }
            """.trimIndent() to "Modified setDamage guard",
            """
                package demo;
                @net.minecraftforge.fml.common.Mod("samplemod")
                class Custom {
                    private static final class ModporterClientProxyCreator {
                        static final Object important = register();
                        static java.util.function.Supplier<Object> supplier() { return () -> new demo.Client(); }
                    }
                }
            """.trimIndent() to "Modified forward proxy creator",
            """
                package demo;
                class Custom {
                    void fill(Other builder) {
                        builder.withNullableParameter(net.minecraft.loot.LootParameters.THIS_ENTITY, null);
                    }
                }
            """.trimIndent() to "Unsupported 1.16.5 LootParameters",
            """
                package demo;
                import net.minecraft.block.Blocks;
                class Custom { Object species = Blocks.OAK_LOG; }
            """.trimIndent() to "Ambiguous flattened log species",
        )
        for ((source, diagnostic) in samples) {
            val files = mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(),
                "src/main/java/demo/Custom.java" to source,
                "src/main/java/demo/ModporterLegacyWorldCompat.java" to forwardShim("demo", "WorldCompat"),
            )
            val (dir, result) = runPipeline(files)
            val errors = result.passResults.flatMap { it.errors }
            assertTrue(errors.any { diagnostic in it }, "$diagnostic missing from $errors")
            for ((path, text) in files) assertEquals(text, dir.resolve(path).readText())
            assertFalse(dir.resolve("src/main/resources/mcmod.info").exists())
        }
    }

    @Test
    fun preservesUnrelatedBridgeAndOverlayNames() {
        val src = """
            package demo;
            import net.minecraftforge.client.event.RenderGameOverlayEvent;
            class Custom {
                int hud(RenderGameOverlayEvent.Post event) { return event.getWindow().getScaledWidth(); }
                Object own(Other event) { return event.getWindow(); }
                Object make() { return vendor.ModporterLegacyResourceLocations.of("custom"); }
                Object local() { return ModporterModBusRegistrations.noopTranslationKey(this, "demo"); }
            }
        """.trimIndent()
        val helper = "package demo;\npublic final class ModporterModBusRegistrations { public static Object noopTranslationKey(Object o, String key) { return o; } }"
        val helperPath = "src/main/java/demo/ModporterModBusRegistrations.java"
        val (dir, result) = runPipeline(mapOf(
            "build.gradle" to baseBuildGradle(),
            "src/main/resources/META-INF/mods.toml" to baseModsToml(),
            "src/main/java/demo/Custom.java" to src,
            helperPath to helper,
        ))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(helper, dir.resolve(helperPath).readText())
        val out = dir.resolve("src/main/java/demo/Custom.java").readText()
        assertTrue("event.getResolution().getScaledWidth()" in out, out)
        assertTrue("return event.getWindow();" in out, out)
        assertTrue("vendor.ModporterLegacyResourceLocations.of(\"custom\")" in out, out)
        assertTrue("ModporterModBusRegistrations.noopTranslationKey(this, \"demo\")" in out, out)
    }

    @Test
    fun refusesEagerClientLinkageFromCommonSetupOnly() {
        val handler = """
            package demo;
            import net.minecraft.client.Minecraft;
            class Hud { private final Minecraft game = Minecraft.getInstance(); }
        """.trimIndent()
        for (statement in listOf(
            "MinecraftForge.EVENT_BUS.register(new Hud());",
            "net.minecraftforge.fml.client.registry.ClientRegistry.registerKeyBinding(key);",
        )) {
            val main = """
                package demo;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.common.MinecraftForge;
                import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                @Mod("samplemod")
                public class Example {
                    public Example() {
                        net.minecraftforge.eventbus.api.IEventBus bus = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();
                        bus.addListener(this::setup);
                    }
                    public void setup(FMLCommonSetupEvent e) { $statement }
                }
            """.trimIndent()
            val files = mapOf(
                "build.gradle" to baseBuildGradle(),
                "src/main/resources/META-INF/mods.toml" to baseModsToml(),
                "src/main/java/demo/Example.java" to main,
                "src/main/java/demo/Hud.java" to handler,
            )
            val (dir, result) = runPipeline(files)
            val errors = result.passResults.flatMap { it.errors }
            assertTrue(errors.any { "no proven physical client boundary" in it }, errors.toString())
            for ((path, text) in files) assertEquals(text, dir.resolve(path).readText())
            assertFalse(dir.resolve("src/main/resources/mcmod.info").exists())

            val (clientDir, clientResult) = runPipeline(files + (
                "src/main/java/demo/Example.java" to main.replace("FMLCommonSetupEvent", "FMLClientSetupEvent")
            ))
            assertEquals(0, clientResult.totalErrors, clientResult.passResults.flatMap { it.errors }.joinToString())
            val out = clientDir.resolve("src/main/java/demo/Example.java").readText()
            assertTrue("e.getSide().isClient()" in out && statement in out, out)
        }
    }

    @Test
    fun rejectsUnresolvedBuildTokensAndFlattenedVanillaRecipeItemsAtomically() {
        val java = "src/main/java/demo/Example.java"
        val recipe = "src/main/resources/data/demo/recipes/test.json"
        val files = mapOf(
            "build.gradle" to baseBuildGradle(),
            "src/main/resources/META-INF/mods.toml" to baseModsToml(),
            java to "package demo;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(Example.ID) class Example { static final String ID = \"samplemod\"; }",
            recipe to """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"samplemod:bone_meal"}],"result":{"item":"minecraft:stone"}}""",
        )
        val (valid, passed) = runPipeline(files)
        assertEquals(0, passed.totalErrors, passed.passResults.flatMap { it.errors }.joinToString())
        assertEquals(files.getValue(recipe), valid.resolve("src/main/resources/assets/demo/recipes/test.json").readText())
        for ((path, replacement, diagnostic) in listOf(
            Triple(java, files.getValue(java).replace("samplemod", "@MODID@"), "Unresolved build token"),
            Triple(recipe, files.getValue(recipe).replace("samplemod:bone_meal", "minecraft:bone_meal"), "flattened recipe item"),
        )) {
            val input = files + (path to replacement)
            val (dir, result) = runPipeline(input)
            val errors = result.passResults.flatMap { it.errors }
            assertTrue(errors.any { diagnostic in it }, errors.toString())
            for ((rel, text) in input) assertEquals(text, dir.resolve(rel).readText())
            assertFalse(dir.resolve("src/main/resources/mcmod.info").exists())
        }
    }

    private fun auditFiles(source: String) = mapOf(
        "build.gradle" to baseBuildGradle(),
        "src/main/resources/META-INF/mods.toml" to baseModsToml(),
        "src/main/java/demo/Example.java" to source,
    )

    private fun assertUnchanged(dir: Path, files: Map<String, String>) {
        val paths = Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) }.map { dir.relativize(it).joinToString("/") }.toList()
        }
        assertEquals(files.keys, paths.toSet())
        for ((path, source) in files) {
            assertTrue(source.toByteArray(UTF_8).contentEquals(Files.readAllBytes(dir.resolve(path))), path)
        }
    }

    @Test
    fun prunesOnlyExactGeneratedShims() {
        val real = forwardShim("demo", "ResourceLocations")
        val path = "src/main/java/demo/ModporterLegacyResourceLocations.java"
        val lookalike = "src/main/java/demo/ModporterLegacyNotes.java"
        val notes = "package demo; /* Preserves 1.12.2 permissive ResourceLocation casing */ class ModporterLegacyNotes { int custom; }"
        val files = auditFiles("package demo; class Example {}") + (lookalike to notes)
        val (dir, result) = runPipeline(files + (path to real))
        assertEquals(0, result.totalErrors)
        assertFalse(dir.resolve(path).exists())
        assertEquals(notes, dir.resolve(lookalike).readText())

        val edited = real.substringBeforeLast('}') + "    public int authored;\n}\n"
        val input = files + (path to edited)
        val (editedDir, editedResult) = runPipeline(input)
        assertEquals(edited, editedDir.resolve(path).readText())
        if (editedResult.totalErrors > 0) assertUnchanged(editedDir, input)
    }

    @Test
    fun rechecksShimBytesBeforeCommitting() {
        val path = temp.resolve("demo/ModporterLegacyLoader.java")
        Files.createDirectories(path.parent)
        val original = forwardShim("demo", "Loader")
        Files.writeString(path, original)
        val staged = Forge1165To1122StagedWorkspace().also { it.bind(temp) }
        staged.stageShimDelete(path, assertNotNull(verifiedForwardShim(temp, path)))
        staged.stageWrite(temp.resolve("new.java"), "class New {}")
        Files.writeString(path, original + "// authored\n")
        assertFailsWith<IllegalArgumentException> { staged.commitIfClean() }
        assertEquals(original + "// authored\n", path.readText())
        assertFalse(temp.resolve("new.java").exists())
    }

    @Test
    fun motionSwapAndThrowPreserveEvaluationOrder() {
        val source = """
            package demo;
            import net.minecraft.entity.Entity;
            public class Example implements Runnable {
                String trace = "";
                double step(String s, double n) { trace += s; return n; }
                double fail() { trace += "b"; throw new IllegalStateException(); }
                public void run() {
                    Entity e = new Entity();
                    double _mpMotX = 42;
                    e.setMotion(e.getMotion().y, e.getMotion().x, e.getMotion().z);
                    if (e.motionX != 2 || e.motionY != 1 || e.motionZ != 3) throw new AssertionError("swap");
                    try {
                        e.setMotion(step("a", _mpMotX), fail(), step("c", 7));
                        throw new AssertionError("missing throw");
                    } catch (IllegalStateException ok) {}
                    if (!"ab".equals(trace) || e.motionX != 2 || e.motionY != 1 || e.motionZ != 3) throw new AssertionError(trace);
                    Entity saved = e;
                    e.setMotion(step("e.getMotion().x", 7), (e = new Entity()).motionX, e.getMotion().y);
                    if (saved.motionX != 7 || saved.motionY != 1 || saved.motionZ != 2 || e.motionX != 1) throw new AssertionError("receiver");
                }
            }
        """.trimIndent()
        val (dir, result) = runPipeline(auditFiles(source))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        val example = dir.resolve("src/main/java/demo/Example.java")
        assertTrue("step(\"e.getMotion().x\", 7)" in example.readText())
        val stub = dir.resolve("Entity.java")
        Files.writeString(stub, "package net.minecraft.entity; public class Entity { public double motionX=1, motionY=2, motionZ=3; }")
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        assertEquals(0, compiler.run(null, null, null, "--release", "8", "-d", dir.toString(), stub.toString(), example.toString()))
        java.net.URLClassLoader(arrayOf(dir.toUri().toURL())).use { loader ->
            (loader.loadClass("demo.Example").getDeclaredConstructor().newInstance() as Runnable).run()
        }
    }

    private fun setupSource(statement: String) = """
        package demo;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
        @Mod("samplemod")
        public class Example {
            public Example() {
                net.minecraftforge.eventbus.api.IEventBus bus = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();
                bus.addListener(this::setup);
            }
            public void setup(FMLCommonSetupEvent e) { $statement }
        }
    """.trimIndent()

    private fun wrappedSetup(statement: String) = setupSource("""
        final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();
        Runnable modporterLifecycleTask = () -> {
            System.setProperty("modporter.1165.loaderState", "INITIALIZATION");
            try { $statement } catch (Throwable modporterLifecycleErr) { throw new RuntimeException(modporterLifecycleErr); }
        };
        if (e != null) { e.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }
    """.trimIndent())

    @Test
    fun refusesAlteredLifecycleScaffoldingAtomically() {
        val source = wrappedSetup("userWork();")
        for ((key, replacement) in listOf(
            "modporterLifecycleTask.run(); }" to "modporterLifecycleTask.run(); } persist();",
            "throw new RuntimeException(modporterLifecycleErr);" to "persist();",
            "throw new RuntimeException(modporterLifecycleErr); }" to "throw new RuntimeException(modporterLifecycleErr); } finally { persist(); }",
            "e.enqueueWork(modporterLifecycleTask);" to "e.enqueueWork(modporterLifecycleTask); persist();",
            "e != null" to "e == null",
        )) {
            val files = auditFiles(source.replace(key, replacement))
            val (dir, result) = runPipeline(files)
            assertTrue(result.passResults.flatMap { it.errors }.any { "lifecycle wrapper" in it }, replacement)
            assertUnchanged(dir, files)
        }
    }

    @Test
    fun restoresLifecycleCallsWithoutTouchingLiterals() {
        val literal = """log("ModporterLegacyRegistries.items()"); log("net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile()");"""
        val files = auditFiles(wrappedSetup("$literal consume(ModporterLegacyRegistries.items());")) +
            ("src/main/java/demo/ModporterLegacyRegistries.java" to forwardShim("demo", "Registries"))
        val (dir, result) = runPipeline(files)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        val out = dir.resolve("src/main/java/demo/Example.java").readText()
        assertTrue(literal in out, out)
        assertTrue("consume(net.minecraft.item.Item.REGISTRY);" in out, out)
        assertFalse("modporterLifecycleTask" in out)
        val foreign = "consume(vendor.ModporterLegacyRegistries.items());"
        val (other, status) = runPipeline(auditFiles(wrappedSetup(foreign)))
        assertEquals(0, status.totalErrors)
        assertTrue(foreign in other.resolve("src/main/java/demo/Example.java").readText())
    }

    @Test
    fun resolvesReceiversInTheirOwnLexicalScope() {
        val source = """
            package demo;
            import net.minecraft.entity.Entity;
            class Example {
                Entity e;
                Object owned(Entity e) { return e.getBoundingBox(); }
                Object foreign(Other e) { return e.getBoundingBox(); }
                void blocks() {
                    { Entity e = make(); e.getBoundingBox(); }
                    { Other e = other(); e.getBoundingBox(); }
                    e.getBoundingBox();
                }
                static class Nested {
                    Object own(Other e) { return e.getBoundingBox(); }
                    void motion(Other e) { e.setMotion(e.getMotion().y, 1, 2); }
                }
            }
        """.trimIndent()
        val (dir, result) = runPipeline(auditFiles(source))
        assertEquals(0, result.totalErrors)
        val out = dir.resolve("src/main/java/demo/Example.java").readText()
        assertEquals(source.replace("owned(Entity e) { return e.getBoundingBox()", "owned(Entity e) { return e.getEntityBoundingBox()")
            .replace("make(); e.getBoundingBox()", "make(); e.getEntityBoundingBox()")
            .replace("\n        e.getBoundingBox();", "\n        e.getEntityBoundingBox();"), out)
    }

    @Test
    fun rejectsEagerConstructionInNestedCommonSetupOnly() {
        val register = "MinecraftForge.EVENT_BUS.register(new Hud());"
        for (member in listOf(
            "private final Minecraft game; Hud() { game = Minecraft.getInstance(); }",
            "private final Minecraft game; { game = Minecraft.getInstance(); }",
            "private final Minecraft game = Minecraft.getInstance();",
            "Hud() { this(1); } Hud(int ignored) { Minecraft.getInstance(); }",
        )) {
            val handler = "package demo; import net.minecraft.client.Minecraft; class Hud { $member }"
            for (body in listOf(register, "{ $register }", "if (enabled()) { $register }")) {
                val source = setupSource(body)
                val files = auditFiles(source) + ("src/main/java/demo/Hud.java" to handler)
                val (dir, result) = runPipeline(files)
                assertTrue(result.passResults.flatMap { it.errors }.any { "no proven physical client boundary" in it }, member)
                assertUnchanged(dir, files)
                val (client, status) = runPipeline(files + auditFiles(source.replace("FMLCommonSetupEvent", "FMLClientSetupEvent")))
                assertEquals(0, status.totalErrors, status.passResults.flatMap { it.errors }.joinToString())
                val out = client.resolve("src/main/java/demo/Example.java").readText()
                assertTrue("if (e.getSide().isClient()) { $body }" in out, out)
            }
        }
    }

    @Test
    fun preservesForeignKeyboardAndOreDictionaryOwners() {
        val source = """
            package demo;
            import vendor.ModporterLegacyLwjgl;
            import vendor.ModporterLegacyWorldCompat;
            class Example {
                vendor.ModporterLegacyLwjgl.Keyboard key;
                vendor.ModporterLegacyWorldCompat.OreDictionary ores;
                ModporterLegacyLwjgl.Keyboard other;
                ModporterLegacyWorldCompat.OreDictionary dictionary;
                int code = vendor.ModporterLegacyLwjgl.Keyboard.KEY_LSHIFT;
                int value = vendor.ModporterLegacyWorldCompat.OreDictionary.WILDCARD_VALUE;
                int more = ModporterLegacyLwjgl.Keyboard.KEY_LSHIFT;
                int wildcard = ModporterLegacyWorldCompat.OreDictionary.WILDCARD_VALUE;
            }
        """.trimIndent()
        val (dir, result) = runPipeline(auditFiles(source))
        assertEquals(0, result.totalErrors)
        assertEquals(source, dir.resolve("src/main/java/demo/Example.java").readText())
    }

    @Test
    fun authoredFilesAndEditedShimsSurviveAcrossSuccessAndAtomicRefusal() {
        val authoredJavaPath = "src/main/java/demo/AuthoredUtility.java"
        val authoredJava = "package demo;\npublic final class AuthoredUtility { public static final String NOTE = \"keep\"; }\n"
        val authoredResourcePath = "src/main/resources/assets/samplemod/notes.txt"
        val authoredResource = "authored-resource-v1\n"
        val lookalikePath = "src/main/java/demo/ModporterLegacyNotes.java"
        val lookalike = "package demo; /* Preserves 1.12.2 permissive ResourceLocation casing */ class ModporterLegacyNotes { int custom; }\n"
        val realResPath = "src/main/java/demo/ModporterLegacyResourceLocations.java"
        val realRes = forwardShim("demo", "ResourceLocations")
        val realRegPath = "src/main/java/demo/ModporterModBusRegistrations.java"
        val realReg = forwardRegistrar("demo", "samplemod")

        val successFiles = auditFiles("package demo; class Example {}") + mapOf(
            authoredJavaPath to authoredJava,
            authoredResourcePath to authoredResource,
            lookalikePath to lookalike,
            realResPath to realRes,
            realRegPath to realReg,
        )
        val (okDir, okResult) = runPipeline(successFiles)
        assertEquals(0, okResult.totalErrors, okResult.passResults.flatMap { it.errors }.joinToString())
        assertFalse(okDir.resolve(realResPath).exists())
        assertFalse(okDir.resolve(realRegPath).exists())
        assertEquals(authoredJava, okDir.resolve(authoredJavaPath).readText())
        assertEquals(authoredResource, okDir.resolve(authoredResourcePath).readText())
        assertEquals(lookalike, okDir.resolve(lookalikePath).readText())

        // An edited shim containing 1.16.5 APIs must refuse atomically without mutating or pruning any file.
        val editedWorldPath = "src/main/java/demo/ModporterLegacyWorldCompat.java"
        val editedWorld = forwardShim("demo", "WorldCompat").substringBeforeLast('}') + "    public int authoredMarker;\n}\n"
        val editedWorldFiles = successFiles + (editedWorldPath to editedWorld)
        val (refusedWorldDir, refusedWorldResult) = runPipeline(editedWorldFiles)
        assertTrue(refusedWorldResult.totalErrors > 0)
        assertTrue(
            refusedWorldResult.passResults.flatMap { it.errors }.any { editedWorldPath in it },
            refusedWorldResult.passResults.flatMap { it.errors }.joinToString(),
        )
        assertUnchanged(refusedWorldDir, editedWorldFiles)

        // An unverified ModporterLegacy* file with rewritable 1.16.5 APIs must also refuse atomically without edits.
        val rewritableHelper = """
            package demo;
            import net.minecraft.util.text.StringTextComponent;
            class ModporterLegacyNotes { Object msg() { return new StringTextComponent("authored"); } }
        """.trimIndent() + "\n"
        val rewritableHelperFiles = successFiles + (lookalikePath to rewritableHelper)
        val (refusedHelperDir, refusedHelperResult) = runPipeline(rewritableHelperFiles)
        assertTrue(refusedHelperResult.totalErrors > 0)
        assertTrue(
            refusedHelperResult.passResults.flatMap { it.errors }.any { "unverified forward helper" in it },
            refusedHelperResult.passResults.flatMap { it.errors }.joinToString(),
        )
        assertUnchanged(refusedHelperDir, rewritableHelperFiles)

        // An authored line inside META-INF/accesstransformer.cfg must refuse atomically with zero disk writes.
        val atPath = "src/main/resources/META-INF/accesstransformer.cfg"
        val authoredAt = "public net.minecraft.entity.Entity field_70146_Z\npublic net.minecraft.world.World authored_custom_field\n"
        val authoredAtFiles = successFiles + (atPath to authoredAt)
        val (refusedAtDir, refusedAtResult) = runPipeline(authoredAtFiles)
        assertTrue(refusedAtResult.totalErrors > 0)
        assertTrue(
            refusedAtResult.passResults.flatMap { it.errors }.any { "accesstransformer.cfg" in it },
            refusedAtResult.passResults.flatMap { it.errors }.joinToString(),
        )
        assertUnchanged(refusedAtDir, authoredAtFiles)
    }

    @Test
    fun setMotionEvaluatesAllArgumentsBeforeMutationInAllContexts() {
        val source = """
            package demo;
            import net.minecraft.entity.Entity;
            public class Example implements Runnable {
                String trace = "";
                double step(String tag, double value) { trace += tag; return value; }
                double fail3() { trace += "3"; throw new IllegalStateException("third"); }
                public void run() {
                    Entity e = new Entity();
                    try {
                        e.setMotion(step("1", 10), step("2", 20), fail3());
                        throw new AssertionError("missing third-arg throw");
                    } catch (IllegalStateException ok) {}
                    if (!"123".equals(trace) || e.motionX != 1 || e.motionY != 2 || e.motionZ != 3) {
                        throw new AssertionError("third:" + trace + ":" + e.motionX + "," + e.motionY + "," + e.motionZ);
                    }
                    trace = "";
                    Entity absent = null;
                    try {
                        absent.setMotion(step("x", 4), step("y", 5), step("z", 6));
                        throw new AssertionError("missing npe");
                    } catch (NullPointerException ok) {}
                    if (!"xyz".equals(trace)) throw new AssertionError("null-receiver:" + trace);
                    boolean flag = true;
                    if (flag) e.setMotion(e.getMotion().z, e.getMotion().y, e.getMotion().x);
                    else throw new AssertionError("else");
                    if (e.motionX != 3 || e.motionY != 2 || e.motionZ != 1) throw new AssertionError("if-branch");
                    Runnable lambda = () -> e.setMotion(e.getMotion().y, e.getMotion().z, e.getMotion().x);
                    lambda.run();
                    if (e.motionX != 2 || e.motionY != 1 || e.motionZ != 3) throw new AssertionError("lambda");
                }
            }
        """.trimIndent()
        val (dir, result) = runPipeline(auditFiles(source))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        val example = dir.resolve("src/main/java/demo/Example.java")
        val stub = dir.resolve("Entity.java")
        Files.writeString(stub, "package net.minecraft.entity; public class Entity { public double motionX=1, motionY=2, motionZ=3; }")
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        assertEquals(0, compiler.run(null, null, null, "--release", "8", "-d", dir.toString(), stub.toString(), example.toString()))
        java.net.URLClassLoader(arrayOf(dir.toUri().toURL())).use { loader ->
            (loader.loadClass("demo.Example").getDeclaredConstructor().newInstance() as Runnable).run()
        }
    }

    private fun faultAt(fault: String) {
        val root = Files.createTempDirectory(temp, "rollback")
        val files = listOf("first", "obsolete", "last").map { Files.writeString(root.resolve(it), it) }
        fun identities() = files.map {
            Files.readAttributes(it, java.nio.file.attribute.BasicFileAttributes::class.java).fileKey()
        }
        val original = identities()
        val visited = mutableListOf<String>()
        val plan = Forge1165To1122StagedWorkspace {
            visited += it.fileName.toString()
            if (visited.last() == fault) throw java.io.IOException("fault $fault")
        }
        plan.bind(root)
        plan.stageWrite(files[0], "changed")
        plan.stageWrite(root.resolve("new/second"), "new")
        plan.stageDelete(files[1])
        plan.stageDelete(files[2])
        val error = assertFailsWith<java.io.IOException> { plan.commitIfClean() }
        assertEquals("fault $fault", error.message)
        assertTrue(error.suppressed.isEmpty())
        assertEquals(if (fault == "second") 2 else 4, visited.size)
        assertEquals(original, identities())
        assertEquals(files.toSet(), Files.list(root).use { it.toList().toSet() })
        for (file in files) assertEquals(file.fileName.toString(), file.readText())
    }

    @Test
    fun rollbackOnSecondWriteRestoresIdentity() = faultAt("second")

    @Test
    fun rollbackOnFinalDeletionRestoresWritesParentsAndDeletes() = faultAt("last")

    @Test
    fun rollbackRefusesChangedOccupantAndRetainsOriginalJournal() {
        val first = Files.writeString(temp.resolve("first"), "original")
        val plan = Forge1165To1122StagedWorkspace {
            if (it.fileName.toString() == "second") {
                Files.writeString(first, "concurrent edit")
                throw java.io.IOException("second")
            }
        }
        plan.bind(temp)
        plan.stageWrite(first, "staged")
        plan.stageWrite(temp.resolve("second"), "new")
        val error = assertFailsWith<java.io.IOException> { plan.commitIfClean() }
        assertTrue(error.suppressed.any { "Journal retained" in it.message.orEmpty() })
        assertEquals("concurrent edit", first.readText())
        val journal = Files.list(temp).use { paths -> paths.filter { it.fileName.toString().startsWith(".mp-journal-") }.toList().single() }
        assertEquals("original", journal.resolve("original-0").readText())
    }

    @Test
    fun readSetAndAbsentTargetsAreRecheckedBeforeCommit() {
        val input = Files.writeString(temp.resolve("input"), "input")
        val output = temp.resolve("output")
        val plan = Forge1165To1122StagedWorkspace { error("must not publish") }
        plan.bind(temp)
        assertEquals("input", plan.readInput(input))
        plan.stageWrite(output, "result")
        Files.writeString(input, "changed")
        assertFailsWith<IllegalArgumentException> { plan.commitIfClean() }
        assertFalse(output.exists())
        val second = Forge1165To1122StagedWorkspace()
        second.bind(temp)
        second.stageWrite(output, "ours")
        Files.writeString(output, "theirs")
        assertFailsWith<IllegalArgumentException> { second.commitIfClean() }
        assertEquals("theirs", output.readText())
    }

    @Test
    fun linkedWrapperDestinationAndAncestorsCannotTouchSentinels() {
        val outside = Files.createDirectory(temp.resolve("outside"))
        val sentinel = Files.writeString(outside.resolve("gradle-wrapper.properties"), "sentinel")
        for (parent in listOf(false, true)) {
            val root = Files.createTempDirectory(temp, "linked")
            val wrapper = root.resolve("gradle/wrapper")
            Files.createDirectories(wrapper.parent)
            if (parent) Files.createSymbolicLink(wrapper, outside)
            else Files.createSymbolicLink(Files.createDirectory(wrapper).resolve(sentinel.fileName), sentinel)
            Files.writeString(root.resolve("build.gradle"), baseBuildGradle())
            val toml = Files.createDirectories(root.resolve("src/main/resources/META-INF")).resolve("mods.toml")
            Files.writeString(toml, baseModsToml())
            val result = Forge1165To1122GradleBuildPass().apply(root)
            assertTrue(result.errors.isNotEmpty())
            assertEquals(baseBuildGradle(), root.resolve("build.gradle").readText())
            assertEquals("sentinel", sentinel.readText())
            Files.createSymbolicLink(root.resolve("src/main/resources/mcmod.info"), sentinel)
            assertTrue(Forge1165To1122MetadataPass().apply(root).errors.isNotEmpty())
            assertEquals(baseModsToml(), toml.readText())
            assertEquals("sentinel", sentinel.readText())
            val plan = Forge1165To1122StagedWorkspace()
            plan.bind(root)
            assertFailsWith<IllegalArgumentException> { plan.stageDelete(root.resolve("../outside/gradle-wrapper.properties")) }
        }
    }

    @Test
    fun lateLinkedParentRestoresEarlierWrite() {
        val root = Files.createDirectory(temp.resolve("project"))
        val external = Files.createDirectory(temp.resolve("external"))
        val first = Files.writeString(root.resolve("first"), "original")
        val plan = Forge1165To1122StagedWorkspace {
            if (it.fileName.toString() == "next") Files.createSymbolicLink(root.resolve("generated"), external)
        }
        plan.bind(root)
        plan.stageWrite(first, "modified")
        plan.stageWrite(root.resolve("generated/next"), "unsafe")
        assertFailsWith<IllegalArgumentException> { plan.commitIfClean() }
        assertFalse(external.resolve("next").exists())
        assertEquals("original", first.readText())
    }

    @Test
    fun refuseUnclassifiedGradleOwnersAndGeneratedFilesBeforeWriting() {
        val build = baseBuildGradle()
        val settings = "rootProject.name = 'distinct-project'\n"
        val wrapper = "gradle/wrapper/gradle-wrapper.properties"
        val inputs = mapOf("build.gradle" to build, "settings.gradle" to settings,
            "src/main/resources/META-INF/mods.toml" to baseModsToml())
        val cases = listOf(
            "settings.gradle" to settings + "include ':another'",
            "settings.gradle" to settings + "rootProject.name = 'other'",
            "build.gradle" to build + "\nversion = 'different'",
            "build.gradle" to build + "\ntasks.register('extra') { doLast { println 'owned' } }",
            "build.gradle" to build + "\npublishing { repositories { maven { url 'file:repo' } } }",
            "build.gradle" to build.replace("group = 'org.acme.samplemod'", "ext { group = 'wrong' }"),
            "build.gradle" to build.replace("archivesBaseName = 'samplemod'", "// archivesBaseName = 'ignored'"),
            "build.gradle" to build.replace("mavenCentral()", "mavenCentral() { content { includeGroup 'x' } }"),
            wrapper to "distributionUrl=https://example.invalid/custom.zip\n",
            "src/main/resources/mcmod.info" to """[{"modid":"samplemod","name":"authored"}]""",
        )
        for (case in cases) {
            val (dir, result) = runPipeline(inputs + case)
            assertTrue(result.totalErrors > 0, case.toString())
            for ((path, text) in inputs + case) assertEquals(text, dir.resolve(path).readText())
            if (case.first != wrapper) assertFalse(dir.resolve(wrapper).exists())
        }
        val (dir, result) = runPipeline(inputs)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.toString())
        assertEquals(settings, dir.resolve("settings.gradle").readText())
        assertTrue("archivesBaseName = 'samplemod'" in dir.resolve("build.gradle").readText())
    }

    @Test
    fun rejectUntypedDuplicateUnknownOrOptionalTomlDependencies() {
        val input = baseModsToml()
        val toml = "src/main/resources/META-INF/mods.toml"
        val cases = listOf(
            input.replace("mandatory=true", "mandatory=\"true\""),
            input.replace("mandatory=true", "mandatory=false"),
            input.replace("mandatory=true", "mandatory=true\nmandatory=false"),
            input.replace("mandatory=true", "mandatory=true\ncustom=true"),
            input.replace("mandatory=true", ""),
            input.replace("side=\"BOTH\"", "side=\"SERVER\""),
            input.replace("dependencies.samplemod", "dependencies.other"),
            input.replace("modId=\"forge\"", "modId=\"external\""),
            input.replace("modId=\"minecraft\"", "modId=\"forge\""),
            input.replace("license=\"MIT\"", "license=\"MIT\"\nlicense=\"Other\""),
            input + "\n[unreviewed]\nflag=true",
            input + "\n[[dependencies.samplemod]]\nmodId=\"forge\"\nmandatory=false",
        )
        for (source in cases) {
            val (dir, result) = runPipeline(mapOf("build.gradle" to baseBuildGradle(), toml to source))
            assertTrue(result.totalErrors > 0, source)
            assertEquals(source, dir.resolve(toml).readText())
            assertFalse(dir.resolve("src/main/resources/mcmod.info").exists())
            assertFalse(dir.resolve("gradle/wrapper/gradle-wrapper.properties").exists())
        }
    }

    @Test
    fun unsupportedShadeAndUnprovenPropertiesRejectTheEntirePlan() {
        val inputs = mapOf("gradle.properties" to "name=unrelated\nversion=unrelated\n",
            "src/main/resources/META-INF/mods.toml" to baseModsToml())
        for (build in listOf(
            baseBuildGradle(extraDeps = "shade 'javax.vecmath:vecmath:1.5.2'"),
            baseBuildGradle().replace("'samplemod'", "project.name"),
            baseBuildGradle().replace("'samplemod'", "project.property('name')"),
            baseBuildGradle().replace("'samplemod'", "name"),
            baseBuildGradle().replace("'1.2.3'", "project.version"),
        )) {
            val files = inputs + ("build.gradle" to build)
            val (dir, result) = runPipeline(files)
            assertTrue(result.totalErrors > 0, build)
            assertEquals(0, result.totalChanges)
            assertUnchanged(dir, files)
        }
    }

    @Test
    fun projectAndBuildscriptRepositoryPrecedenceRemainIndependent() {
        val forge = "maven { url = 'https://maven.minecraftforge.net/' }"
        val build = baseBuildGradle()
            .replace("maven { url = 'https://maven.minecraftforge.net' }; mavenCentral()", "mavenCentral(); $forge")
            .replace("mavenCentral()\n", "mavenLocal(); $forge; mavenCentral()\n")
        val (dir, result) = runPipeline(mapOf("build.gradle" to build,
            "src/main/resources/META-INF/mods.toml" to baseModsToml()))
        assertEquals(0, result.totalErrors, result.toString())
        val rendered = dir.resolve("build.gradle").readText()
        assertTrue("mavenCentral()\n        $forge" in rendered, rendered)
        assertTrue("mavenLocal()\n    $forge\n    mavenCentral()" in rendered, rendered)
        assertTrue(result.totalChanges > 0)
        assertTrue(result.passResults.dropLast(1).all { it.changes.isEmpty() })
        assertTrue(result.passResults.last().changes.any { it.ruleId == Forge1165To1122MetadataPass.RULE_MCMOD_INFO })
    }

    @Test
    fun pluginManagementRequiresMatchingForgePluginAndExactRepositoryOrder() {
        val forge = "maven { url = 'https://maven.minecraftforge.net/' }"
        val name = "rootProject.name = 'samplemod'\n"
        fun settings(repos: String) = "pluginManagement { repositories { $repos } }\n$name"
        val plugins = "plugins { id 'net.minecraftforge.gradle' version '5.1.+' }\n" +
            baseBuildGradle().substringAfter("apply plugin: 'net.minecraftforge.gradle'\n")
        val files = mapOf("build.gradle" to plugins, "settings.gradle" to settings("$forge; mavenCentral()"),
            "src/main/resources/META-INF/mods.toml" to baseModsToml())
        val (dir, result) = runPipeline(files)
        assertEquals(0, result.totalErrors, result.toString())
        assertEquals(name, dir.resolve("settings.gradle").readText())
        val rendered = dir.resolve("build.gradle").readText()
        assertTrue("buildscript {\n    repositories {\n        $forge\n        mavenCentral()\n    }" in rendered, rendered)

        for (case in listOf(
            "settings.gradle" to settings("mavenCentral(); $forge"),
            "settings.gradle" to settings("gradlePluginPortal(); $forge"),
            "settings.gradle" to settings("$forge; mavenCentral(); mavenCentral()"),
            "settings.gradle" to settings(forge),
            "settings.gradle" to settings(""),
            "settings.gradle" to name + "pluginManagement { repositories { $forge; mavenCentral() } }",
            "build.gradle" to baseBuildGradle(),
        )) {
            val inputs = files + case
            val (project, refused) = runPipeline(inputs)
            assertTrue(refused.totalErrors > 0, case.toString())
            assertEquals(0, refused.totalChanges)
            assertUnchanged(project, inputs)
        }
    }

    @Test
    fun pinnedSourceAndMetadataMustAgreeBeforeDiscardingToml() {
        val path = "src/main/resources/META-INF/mods.toml"
        val exact = baseModsToml().replace("versionRange=\"[36,)\"", "versionRange=\"[36.2.42]\"")
        val files = mapOf("build.gradle" to baseBuildGradle(), path to exact)
        for (case in listOf(
            "build.gradle" to baseBuildGradle().replace("36.2.42", "36.1.0"),
            path to exact.replace("[36.2.42]", "[36.2.43]"),
            path to exact.replace("[36,)", "[37,)"),
            path to exact.replace("[1.16.5,1.17)", "[1.16.4]"),
            path to exact.replace("MIT", "  "),
        )) {
            val (dir, result) = runPipeline(files + case)
            assertTrue(result.totalErrors > 0)
            assertEquals(0, result.totalChanges)
            assertUnchanged(dir, files + case)
            assertTrue(Forge1165To1122MetadataPass().apply(dir).errors.isNotEmpty())
            assertUnchanged(dir, files + case)
        }
        val (dir, result) = runPipeline(files)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue("\"license\": \"MIT\"" in dir.resolve("src/main/resources/mcmod.info").readText())
        assertFalse(dir.resolve(path).exists())
    }
}
