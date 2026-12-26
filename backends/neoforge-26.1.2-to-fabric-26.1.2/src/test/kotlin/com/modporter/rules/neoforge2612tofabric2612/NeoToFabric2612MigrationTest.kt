package com.modporter.rules.neoforge2612tofabric2612

import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class NeoToFabric2612MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeNeoForge2612Project(
        root: Path,
        modId: String = "demo_neo",
        isKts: Boolean = false,
        javaFiles: Map<String, String> = emptyMap(),
        accessTransformerContent: String? = null,
        mixinConfigs: Map<String, String> = emptyMap(),
        extraDepsToml: String = "",
        biomeModifiers: Map<String, String> = emptyMap(),
    ) {
        Files.createDirectories(root.resolve("gradle/wrapper"))
        Files.createDirectories(root.resolve("src/main/java"))
        Files.createDirectories(root.resolve("src/main/resources/META-INF"))

        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            """
            distributionBase=GRADLE_USER_HOME
            distributionPath=wrapper/dists
            distributionUrl=https\://services.gradle.org/distributions/gradle-9.2.1-bin.zip
            distributionSha256Sum=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f
            zipStoreBase=GRADLE_USER_HOME
            zipStorePath=wrapper/dists
            """.trimIndent() + "\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            minecraft_version=26.1.2
            neo_version=26.1.2.126
            neo_version_range=[26.1.2.126,)
            loader_version_range=[1,)
            mod_group_id=com.synth.demo
            mod_version=1.2.3
            """.trimIndent() + "\n"
        )
        if (isKts) {
            root.resolve("settings.gradle.kts").writeText(
                """
                pluginManagement {
                    repositories {
                        maven { url = uri("https://maven.neoforged.net/releases") }
                        gradlePluginPortal()
                    }
                }
                rootProject.name = "$modId"
                """.trimIndent() + "\n"
            )
            root.resolve("build.gradle.kts").writeText(
                """
                plugins {
                    id("java")
                    id("net.neoforged.moddev") version "2.0.148"
                }
                neoForge {
                    version = "26.1.2.126"
                }
                """.trimIndent() + "\n"
            )
        } else {
            root.resolve("settings.gradle").writeText(
                """
                pluginManagement {
                    repositories {
                        maven { name = 'NeoForged'; url = 'https://maven.neoforged.net/releases' }
                        gradlePluginPortal()
                    }
                }
                rootProject.name = '$modId'
                """.trimIndent() + "\n"
            )
            root.resolve("build.gradle").writeText(
                """
                plugins {
                    id 'java'
                    id 'net.neoforged.moddev' version '2.0.148'
                }
                neoForge {
                    version = project.neo_version
                    mods {
                        $modId {
                            sourceSet(sourceSets.main)
                        }
                    }
                }
                processResources {
                    inputs.property "version", project.version
                    inputs.property "neo_version", project.neo_version
                    filesMatching("META-INF/neoforge.mods.toml") {
                        expand "version": project.version,
                                "neo_version": project.neo_version
                    }
                }
                """.trimIndent() + "\n"
            )
        }

        val mixinToml = mixinConfigs.keys.joinToString("\n") {
            """
            [[mixins]]
            config = "$it"
            """.trimIndent()
        }
        for ((name, body) in mixinConfigs) {
            root.resolve("src/main/resources/$name").writeText(body)
        }
        val atToml = if (accessTransformerContent != null) {
            root.resolve("src/main/resources/META-INF/accesstransformer.cfg").writeText(accessTransformerContent)
            """
            [[accessTransformers]]
            file = "META-INF/accesstransformer.cfg"
            """.trimIndent()
        } else ""

        root.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            """
            license = "MIT"
            issueTrackerURL = "https://example.org/demo/issues"

            [[mods]]
            modId = "$modId"
            version = "${'$'}{mod_version}"
            displayName = "Demo NeoForge Mod"
            displayURL = "https://example.org/demo"
            authors = "Alice, Bob"
            description = '''
            Demo NeoForge 26.1.2 mod
            '''
            $mixinToml
            $atToml

            [[dependencies.$modId]]
            modId = "neoforge"
            type = "required"
            versionRange = "[26.1.2.126,)"
            ordering = "NONE"
            side = "BOTH"

            [[dependencies.$modId]]
            modId = "minecraft"
            type = "required"
            versionRange = "[26.1.2]"
            ordering = "NONE"
            side = "BOTH"
            $extraDepsToml
            """.trimIndent() + "\n"
        )

        for ((rel, body) in javaFiles) {
            val f = root.resolve("src/main/java/$rel")
            Files.createDirectories(f.parent)
            f.writeText(body)
        }
        for ((rel, body) in biomeModifiers) {
            val f = root.resolve("src/main/resources/data/$modId/neoforge/biome_modifier/$rel")
            Files.createDirectories(f.parent)
            f.writeText(body)
        }
    }

    private fun runPipeline(projectDir: Path, write: Boolean = true, sdkPair: SdkPair? = null): List<PassResult> {
        val sdk = NeoToFabric2612SdkContext(sdkPair)
        val passes = listOf(
            NeoToFabric2612ApiPass(sdk),
            NeoToFabric2612EntrypointAndBridgePass(sdk),
            NeoToFabric2612BuildAndMetadataPass(sdk),
            NeoToFabric2612ValidationPass(sdk),
        )
        return passes.map { if (write) it.apply(projectDir) else it.analyze(projectDir) }
    }

    @Test
    fun `migrates full NeoForge 26_1_2 mod with DeferredRegister, events, client subscribers, biome modifier, and Groovy build`() {
        val proj = tempDir.resolve("full-neo-mod")
        writeNeoForge2612Project(
            root = proj,
            modId = "demo_neo",
            mixinConfigs = mapOf(
                "demo_neo.mixins.json" to """{"required": true, "package": "com.synth.demo.mixin", "compatibilityLevel": "JAVA_21", "mixins": ["PlayerMixin"]}"""
            ),
            biomeModifiers = mapOf(
                "add_birds.json" to """{"type": "neoforge:add_spawns", "biomes": "#minecraft:is_forest", "spawners": {"type": "demo_neo:bird", "weight": 8, "minCount": 2, "maxCount": 4}}"""
            ),
            javaFiles = mapOf(
                "com/synth/demo/DemoNeoMod.java" to """
                    package com.synth.demo;
                    import net.minecraft.commands.Commands;
                    import net.minecraft.world.InteractionResult;
                    import net.minecraft.world.item.CreativeModeTabs;
                    import net.minecraft.world.item.Item;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.ModList;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
                    import net.neoforged.fml.loading.FMLLoader;
                    import net.neoforged.fml.loading.FMLPaths;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
                    import net.neoforged.neoforge.event.LootTableLoadEvent;
                    import net.neoforged.neoforge.event.RegisterCommandsEvent;
                    import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
                    import net.neoforged.neoforge.event.server.ServerStartedEvent;
                    import net.neoforged.neoforge.event.tick.ServerTickEvent;
                    import net.neoforged.neoforge.registries.DeferredItem;
                    import net.neoforged.neoforge.registries.DeferredRegister;

                    @Mod("demo_neo")
                    public class DemoNeoMod {
                        public static final String MOD_ID = "demo_neo";
                        public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
                        public static final DeferredItem<Item> GEM = ITEMS.registerSimpleItem("gem");

                        public DemoNeoMod(IEventBus modEventBus, ModContainer container) {
                            ITEMS.register(modEventBus);
                            modEventBus.addListener(this::onCommon);
                            modEventBus.addListener(this::onTabs);
                            boolean client = FMLLoader.getCurrent().getDist() == Dist.CLIENT;
                            boolean clientCall = FMLLoader.getCurrent().getDist().isClient();
                            java.util.function.Consumer<BuildCreativeModeTabContentsEvent> tabRef = this::onTabs;
                            boolean prod = FMLLoader.getCurrent().isProduction();
                            boolean loaded = ModList.get().isLoaded("demo_neo");
                            boolean early = FMLLoader.getCurrent().getLoadingModList().getModFileById("demo_neo") != null;
                            var cfg = FMLPaths.CONFIGDIR.get();
                            NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> {});
                            NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post e) -> {});
                            NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> e.getDispatcher().register(Commands.literal("demo")));
                            NeoForge.EVENT_BUS.addListener((LootTableLoadEvent e) -> {
                                if (e.getKey() != null && e.getRegistries() != null) e.setTable(e.getTable());
                            });
                            NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickBlock e) -> {
                                e.setCanceled(true);
                                e.setCancellationResult(InteractionResult.SUCCESS);
                            });
                        }

                        private void onCommon(FMLCommonSetupEvent e) { e.enqueueWork(() -> {}); }
                        private void onTabs(BuildCreativeModeTabContentsEvent e) {
                            if (e.getTabKey() == CreativeModeTabs.INGREDIENTS) e.accept(GEM);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoClientEvents.java" to """
                    package com.synth.demo;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
                    import net.neoforged.neoforge.client.event.ClientTickEvent;

                    @EventBusSubscriber(modid = "demo_neo", value = Dist.CLIENT)
                    public class DemoClientEvents {
                        @SubscribeEvent
                        public static void onClient(FMLClientSetupEvent event) { event.enqueueWork(() -> {}); }
                        @SubscribeEvent
                        public static void onTick(ClientTickEvent.Post event) {}
                    }
                """.trimIndent(),
                "com/synth/demo/ShadowedOwnerControl.java" to """
                    package com.synth.demo;
                    public class ShadowedOwnerControl {
                        static class ModList {
                            static ModList get() { return new ModList(); }
                            boolean isLoaded(String id) { return "local".equals(id); }
                        }
                        boolean check() {
                            return ModList.get().isLoaded("local");
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/PlayerMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.world.entity.player.Player;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(Player.class)
                    public abstract class PlayerMixin {}
                """.trimIndent(),
            ),
        )

        val results = runPipeline(proj, write = true)
        val allRefusals = results.flatMap { it.refusals }
        assertTrue(allRefusals.isEmpty(), "Expected zero refusals, got: $allRefusals")

        val modSrc = proj.resolve("src/main/java/com/synth/demo/DemoNeoMod.java").readText()
        assertFalse(modSrc.contains("net.neoforged."))
        assertFalse(modSrc.contains("@Mod"))
        assertTrue(modSrc.contains("FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT"))
        assertTrue(modSrc.contains("((FabricLoader.getInstance().getEnvironmentType()) == EnvType.CLIENT)"))
        assertTrue(modSrc.contains("Consumer<com.synth.demo.modporter_fabric.ModporterFabricEvents.BuildCreativeModeTabContentsEvent>"))
        assertTrue(modSrc.contains("(!FabricLoader.getInstance().isDevelopmentEnvironment())"))
        assertTrue(modSrc.contains("FabricLoader.getInstance().isModLoaded(\"demo_neo\")"))
        assertTrue(modSrc.contains("FabricLoader.getInstance().getConfigDir()"))
        assertTrue(modSrc.contains("ModporterFabricRegistry.DeferredRegister.Items"))
        assertTrue(modSrc.contains("ModporterFabricEvents.EVENT_BUS"))

        val clientSrc = proj.resolve("src/main/java/com/synth/demo/DemoClientEvents.java").readText()
        assertFalse(clientSrc.contains("net.neoforged."))
        assertFalse(clientSrc.contains("@EventBusSubscriber"))
        assertFalse(clientSrc.contains("@SubscribeEvent"))

        val shadowed = proj.resolve("src/main/java/com/synth/demo/ShadowedOwnerControl.java").readText()
        assertTrue(shadowed.contains("return ModList.get().isLoaded(\"local\");"))
        assertFalse(shadowed.contains("FabricLoader"))

        // Generated Fabric bootstraps & bridges
        val bootstrap = proj.resolve("src/main/java/com/synth/demo/modporter_fabric/ModporterFabricBootstrap.java").readText()
        assertTrue(bootstrap.contains("implements ModInitializer"))
        assertTrue(bootstrap.contains("new com.synth.demo.DemoNeoMod(modBus, modContainer);"))
        assertTrue(bootstrap.contains("BiomeModifications.addSpawn"))
        assertFalse(proj.resolve("src/main/resources/data/demo_neo/neoforge/biome_modifier/add_birds.json").exists())

        val clientBootstrap = proj.resolve("src/main/java/com/synth/demo/modporter_fabric/ModporterFabricClientBootstrap.java").readText()
        assertTrue(clientBootstrap.contains("implements ClientModInitializer"))
        assertTrue(clientBootstrap.contains("DemoClientEvents::onClient"))
        assertTrue(clientBootstrap.contains("DemoClientEvents::onTick"))

        // Build & metadata
        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("id 'net.fabricmc.fabric-loom' version '1.17.21'"))
        assertFalse(build.contains("net.neoforged.moddev"))
        assertFalse(build.contains("neo_version"))
        assertTrue(build.contains("filesMatching(\"fabric.mod.json\")"))
        assertTrue(build.contains("net.fabricmc.fabric-api:fabric-api:0.155.5+26.1.2"))

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertFalse(proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
        assertTrue(fmj.contains("\"id\": \"demo_neo\""))
        assertTrue(fmj.contains("\"version\": \"1.2.3\""))
        assertTrue(fmj.contains("\"license\": \"MIT\""))
        assertTrue(fmj.contains("com.synth.demo.modporter_fabric.ModporterFabricBootstrap"))
        assertTrue(fmj.contains("com.synth.demo.modporter_fabric.ModporterFabricClientBootstrap"))

        val mixinJson = proj.resolve("src/main/resources/demo_neo.mixins.json").readText()
        assertTrue(mixinJson.contains("\"compatibilityLevel\": \"JAVA_25\""))

        val wrapper = proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue(wrapper.contains("gradle-9.5.0-bin.zip"))
    }

    @Test
    fun `migrates Kotlin DSL build and converts class and method AccessTransformer to Fabric AccessWidener`() {
        val proj = tempDir.resolve("kts-at-mod")
        writeNeoForge2612Project(
            root = proj,
            modId = "kts_neo",
            isKts = true,
            accessTransformerContent = """
                # Allow access to Minecraft class and method
                public net.minecraft.world.entity.Entity
                public-f net.minecraft.world.entity.Entity tick()V
            """.trimIndent() + "\n",
            javaFiles = mapOf(
                "com/synth/kts/KtsMod.java" to """
                    package com.synth.kts;
                    import net.neoforged.fml.common.Mod;
                    @Mod("kts_neo")
                    public class KtsMod {
                        public KtsMod() {}
                    }
                """.trimIndent(),
            ),
        )
        val results = runPipeline(proj, write = true)
        val refusals = results.flatMap { it.refusals }
        assertTrue(refusals.isEmpty(), "Expected zero refusals, got: $refusals")

        val aw = proj.resolve("src/main/resources/kts_neo.accesswidener").readText()
        assertTrue(aw.contains("accessWidener v2 official"))
        assertTrue(aw.contains("accessible class net/minecraft/world/entity/Entity"))
        assertTrue(aw.contains("accessible method net/minecraft/world/entity/Entity tick ()V"))
        assertTrue(aw.contains("extendable method net/minecraft/world/entity/Entity tick ()V"))
        assertFalse(proj.resolve("src/main/resources/META-INF/accesstransformer.cfg").exists())

        val kts = proj.resolve("build.gradle.kts").readText()
        assertTrue(kts.contains("""id("net.fabricmc.fabric-loom") version "1.17.21""""))
        assertTrue(kts.contains("""accessWidenerPath.set(file("src/main/resources/kts_neo.accesswidener"))"""))
        val settings = proj.resolve("settings.gradle.kts").readText()
        assertTrue(settings.contains("maven.fabricmc.net"))
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains(""""accessWidener": "kts_neo.accesswidener""""))
    }

    @Test
    fun `refuses missing or blank modId, version, or license in neoforge_mods_toml without mutating build_gradle`() {
        val sampleJava = mapOf(
            "com/synth/meta/MetaMod.java" to """
                package com.synth.meta;
                import net.neoforged.fml.common.Mod;
                @Mod("metaneo")
                public class MetaMod {}
            """.trimIndent(),
        )

        // 1. Missing META-INF/neoforge.mods.toml completely
        val missingToml = tempDir.resolve("refuse-missing-toml")
        writeNeoForge2612Project(root = missingToml, modId = "metaneo", javaFiles = sampleJava)
        Files.delete(missingToml.resolve("src/main/resources/META-INF/neoforge.mods.toml"))
        val origBuild1 = missingToml.resolve("build.gradle").readText()
        val r1 = runPipeline(missingToml, write = true).flatMap { it.refusals }
        assertTrue(r1.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") }, "$r1")
        assertEquals(origBuild1, missingToml.resolve("build.gradle").readText(), "build.gradle must remain untouched")

        // 2. Missing/blank modId
        val blankId = tempDir.resolve("refuse-blank-id")
        writeNeoForge2612Project(root = blankId, modId = "metaneo", javaFiles = sampleJava)
        blankId.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            """
            license = "MIT"
            [[mods]]
            modId = "   "
            version = "1.2.3"
            """.trimIndent() + "\n"
        )
        val origBuild2 = blankId.resolve("build.gradle").readText()
        val r2 = runPipeline(blankId, write = true).flatMap { it.refusals }
        assertTrue(r2.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("'modId'") }, "$r2")
        assertEquals(origBuild2, blankId.resolve("build.gradle").readText(), "build.gradle must remain untouched")
        assertFalse(blankId.resolve("src/main/resources/fabric.mod.json").exists())

        // 3. Missing version
        val missingVer = tempDir.resolve("refuse-missing-version")
        writeNeoForge2612Project(root = missingVer, modId = "metaneo", javaFiles = sampleJava)
        missingVer.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            """
            license = "MIT"
            [[mods]]
            modId = "metaneo"
            """.trimIndent() + "\n"
        )
        val origBuild3 = missingVer.resolve("build.gradle").readText()
        val r3 = runPipeline(missingVer, write = true).flatMap { it.refusals }
        assertTrue(r3.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("'version'") }, "$r3")
        assertEquals(origBuild3, missingVer.resolve("build.gradle").readText(), "build.gradle must remain untouched")
        assertFalse(missingVer.resolve("src/main/resources/fabric.mod.json").exists())

        // 4. Missing license
        val missingLic = tempDir.resolve("refuse-missing-license")
        writeNeoForge2612Project(root = missingLic, modId = "metaneo", javaFiles = sampleJava)
        missingLic.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            """
            [[mods]]
            modId = "metaneo"
            version = "1.2.3"
            """.trimIndent() + "\n"
        )
        val origBuild4 = missingLic.resolve("build.gradle").readText()
        val r4 = runPipeline(missingLic, write = true).flatMap { it.refusals }
        assertTrue(r4.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("'license'") }, "$r4")
        assertEquals(origBuild4, missingLic.resolve("build.gradle").readText(), "build.gradle must remain untouched")
        assertFalse(missingLic.resolve("src/main/resources/fabric.mod.json").exists())
    }

    @Test
    fun `refuses all Unified Rule Architecture v2 refusal categories cleanly`() {
        // SHADOWED_OWNER
        val shadowProj = tempDir.resolve("refuse-shadow")
        writeNeoForge2612Project(
            root = shadowProj,
            modId = "shadowmod",
            javaFiles = mapOf(
                "com/synth/shadow/ShadowMod.java" to """
                    package com.synth.shadow;
                    import net.neoforged.fml.ModList;
                    public class ShadowMod {
                        static class ModList {}
                        ModList field;
                    }
                """.trimIndent(),
            ),
        )
        val shadowRefusals = runPipeline(shadowProj, write = true).flatMap { it.refusals }
        assertTrue(shadowRefusals.any { it.reason.startsWith("[SHADOWED_OWNER]") }, "$shadowRefusals")

        // MISSING_TARGET_SDK (required NeoForge dependency + AT field entry without SDK lock)
        val missingSdkProj = tempDir.resolve("refuse-missing-sdk")
        writeNeoForge2612Project(
            root = missingSdkProj,
            modId = "sdkmod",
            accessTransformerContent = "public net.minecraft.world.entity.Entity dimensions\n",
            extraDepsToml = """
                [[dependencies.sdkmod]]
                modId = "curios"
                type = "required"
                versionRange = "[1.0,)"
                side = "BOTH"
            """.trimIndent(),
            javaFiles = mapOf(
                "com/synth/sdk/SdkMod.java" to """
                    package com.synth.sdk;
                    import net.neoforged.fml.common.Mod;
                    @Mod("sdkmod")
                    public class SdkMod {}
                """.trimIndent(),
            ),
        )
        val missingSdkRefusals = runPipeline(missingSdkProj, write = true).flatMap { it.refusals }
        assertTrue(missingSdkRefusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("curios") }, "$missingSdkRefusals")

        // Field AT without SDK lock (when metadata deps are clean)
        val fieldAtProj = tempDir.resolve("refuse-field-at")
        writeNeoForge2612Project(
            root = fieldAtProj,
            modId = "fieldat",
            accessTransformerContent = "public net.minecraft.world.entity.Entity dimensions\n",
            javaFiles = mapOf(
                "com/synth/at/AtMod.java" to """
                    package com.synth.at;
                    import net.neoforged.fml.common.Mod;
                    @Mod("fieldat")
                    public class AtMod {}
                """.trimIndent(),
            ),
        )
        val fieldAtRefusals = runPipeline(fieldAtProj, write = true).flatMap { it.refusals }
        assertTrue(fieldAtRefusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("dimensions") }, "$fieldAtRefusals")

        // AMBIGUOUS_TARGET (multiple [[mods]] entries)
        val multiModProj = tempDir.resolve("refuse-ambiguous")
        writeNeoForge2612Project(root = multiModProj, modId = "multimod")
        multiModProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            """
            license = "MIT"
            [[mods]]
            modId = "mod_a"
            version = "1.0.0"
            [[mods]]
            modId = "mod_b"
            version = "1.0.0"
            """.trimIndent() + "\n"
        )
        val ambRefusals = runPipeline(multiModProj, write = true).flatMap { it.refusals }
        assertTrue(ambRefusals.any { it.reason.startsWith("[AMBIGUOUS_TARGET]") }, "$ambRefusals")

        // NON_LOSSLESS_FEATURE (wildcard AT + dynamic EVENT_BUS.register) + UNSUPPORTED_LOADER_API (capabilities + NeoForge mixin target + unsupported biome modifier) + EVALUATION_ORDER_UNSAFE
        val mixedProj = tempDir.resolve("refuse-mixed")
        writeNeoForge2612Project(
            root = mixedProj,
            modId = "mixedmod",
            accessTransformerContent = "public net.minecraft.world.entity.Entity *\n",
            biomeModifiers = mapOf(
                "custom.json" to """{"type": "mixedmod:custom_modifier", "biomes": "#minecraft:is_forest"}"""
            ),
            javaFiles = mapOf(
                "com/synth/mixed/MixedMod.java" to """
                    package com.synth.mixed;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.capabilities.Capabilities;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.server.ServerStartedEvent;
                    @Mod("mixedmod")
                    public class MixedMod {
                        public MixedMod(IEventBus bus) {
                            NeoForge.EVENT_BUS.register(this);
                            NeoForge.EVENT_BUS.addListener(computePriority(), (ServerStartedEvent e) -> {});
                            Object cap = Capabilities.ItemHandler.BLOCK;
                        }
                        private static Object computePriority() { return null; }
                    }
                """.trimIndent(),
                "com/synth/mixed/BadMixin.java" to """
                    package com.synth.mixed;
                    import net.neoforged.neoforge.common.NeoForge;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(NeoForge.class)
                    public abstract class BadMixin {}
                """.trimIndent(),
            ),
        )
        val mixedRefusals = runPipeline(mixedProj, write = true).flatMap { it.refusals }
        assertTrue(mixedRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("Wildcard") }, "$mixedRefusals")
        assertTrue(mixedRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("EVENT_BUS.register") }, "$mixedRefusals")
        assertTrue(mixedRefusals.any { it.reason.startsWith("[EVALUATION_ORDER_UNSAFE]") }, "$mixedRefusals")
        assertTrue(mixedRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("capabilities") }, "$mixedRefusals")
        assertTrue(mixedRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("BadMixin") }, "$mixedRefusals")
        assertTrue(mixedRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("custom_modifier") }, "$mixedRefusals")
    }

    @Test
    fun `analyze mode is strictly read-only`() {
        val proj = tempDir.resolve("analyze-readonly")
        writeNeoForge2612Project(
            root = proj,
            modId = "readonlymod",
            javaFiles = mapOf(
                "com/synth/ro/RoMod.java" to """
                    package com.synth.ro;
                    import net.neoforged.fml.ModList;
                    import net.neoforged.fml.common.Mod;
                    @Mod("readonlymod")
                    public class RoMod {
                        public RoMod() { ModList.get().isLoaded("readonlymod"); }
                    }
                """.trimIndent(),
            ),
        )
        val origJava = proj.resolve("src/main/java/com/synth/ro/RoMod.java").readText()
        val origBuild = proj.resolve("build.gradle").readText()
        val sdk = NeoToFabric2612SdkContext(null)
        val r1 = NeoToFabric2612ApiPass(sdk).analyze(proj)
        val r2 = NeoToFabric2612EntrypointAndBridgePass(sdk).analyze(proj)
        val r3 = NeoToFabric2612BuildAndMetadataPass(sdk).analyze(proj)
        val r4 = NeoToFabric2612ValidationPass(sdk).analyze(proj)
        assertTrue(listOf(r1, r2, r3, r4).flatMap { it.refusals }.isEmpty())
        assertTrue(r1.changes.isNotEmpty() && r2.changes.isNotEmpty() && r3.changes.isNotEmpty())
        assertEquals(origJava, proj.resolve("src/main/java/com/synth/ro/RoMod.java").readText())
        assertEquals(origBuild, proj.resolve("build.gradle").readText())
        assertTrue(proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
        assertFalse(proj.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(proj.resolve("src/main/java/com/synth/ro/modporter_fabric/ModporterFabricBootstrap.java").exists())
    }

    @Test
    fun `migrates NeoForge 26_1_2 MDK layout with inline TOML comments, networking, particles, block colors, and unreachable datagen cleanup`() {
        val proj = tempDir.resolve("mdk-full-mod")
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        Files.createDirectories(proj.resolve("src/main/java/com/synth/mdk/datagen"))
        Files.createDirectories(proj.resolve("src/main/templates/META-INF"))
        Files.createDirectories(proj.resolve("src/generated/resources/assets/mdk_demo/lang"))
        proj.resolve("src/generated/resources/assets/mdk_demo/lang/en_us.json").writeText("""{"item.mdk_demo.orb":"Orb"}""")

        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            """
            org.gradle.configuration-cache=true
            minecraft_version=26.1.2
            neo_version=26.1.2.130
            neoforge_version_range=[26.1,)
            loader_version_range=[4,)
            mod_id=mdk_demo
            mod_name=MDK Demo
            mod_license=MIT
            mod_version=2.0.0
            mod_group_id=com.synth.mdk
            """.trimIndent() + "\n"
        )
        proj.resolve("settings.gradle").writeText(
            """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                }
            }
            plugins {
                id 'net.neoforged.moddev.repositories' version '2.0.134'
            }
            dependencyResolutionManagement {
                repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
                rulesMode = RulesMode.FAIL_ON_PROJECT_RULES
            }
            rootProject.name = 'mdk_demo'
            """.trimIndent() + "\n"
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'java-library'
                id 'net.neoforged.moddev' version '2.0.151'
            }
            configurations {
                runtimeClasspath.extendsFrom localRuntime
            }
            neoForge {
                version = project.neo_version
            }
            dependencies {
                compileOnly "mezz.jei:jei-26.1.2-neoforge-api:29.0.0"
                localRuntime "mezz.jei:jei-26.1.2-neoforge:29.0.0"
            }
            var generateModMetadata = tasks.register("generateModMetadata", ProcessResources) {
                var replaceProperties = [
                    neo_version: neo_version,
                    neoforge_version_range: neoforge_version_range,
                    loader_version_range: loader_version_range,
                    mod_id: mod_id,
                    mod_version: mod_version
                ]
                inputs.properties replaceProperties
                expand replaceProperties
                from "src/main/templates"
                into "build/generated/sources/modMetadata"
            }
            sourceSets.main.resources.srcDir generateModMetadata
            neoForge.ideSyncTask generateModMetadata
            tasks.withType(ProcessResources).configureEach {
                var props = [mod_id: mod_id, neoforge_version_range: neoforge_version_range, loader_version_range: loader_version_range]
                filesMatching(['META-INF/neoforge.mods.toml']) {
                    expand props
                }
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/templates/META-INF/neoforge.mods.toml").writeText(
            """
            modLoader="javafml" #mandatory
            license="${'$'}{mod_license}"
            [[mods]] #mandatory
            modId="${'$'}{mod_id}" #mandatory
            version="${'$'}{mod_version}" #mandatory
            displayName="${'$'}{mod_name}" #mandatory
            description='''MDK test mod'''
            [[dependencies.${'$'}{ mod_id }]] #optional
            modId="neoforge" #mandatory
            type="required" #mandatory
            versionRange="${'$'}{neoforge_version_range}"
            ordering="NONE"
            side="BOTH"
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/java/com/synth/mdk/Ref.java").writeText(
            """
            package com.synth.mdk;
            public final class Ref {
                public static final String MOD_ID = "mdk_demo";
            }
            """.trimIndent()
        )
        proj.resolve("src/main/java/com/synth/mdk/MdkMod.java").writeText(
            """
            package com.synth.mdk;
            import java.util.List;
            import net.minecraft.client.KeyMapping;
            import net.minecraft.client.color.block.BlockTintSources;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
            import net.minecraft.resources.Identifier;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.CreativeModeTabs;
            import net.minecraft.world.level.block.Blocks;
            import javax.annotation.Nullable;
            import net.neoforged.api.distmarker.Dist;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
            import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
            import net.neoforged.neoforge.client.network.ClientPacketDistributor;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
            import net.neoforged.neoforge.network.PacketDistributor;
            import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
            import net.neoforged.neoforge.network.handling.IPayloadContext;
            import net.neoforged.neoforge.network.registration.PayloadRegistrar;

            @Mod(Ref.MOD_ID)
            public class MdkMod {
                public record PingPayload() implements CustomPacketPayload {
                    public static final Type<PingPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(Ref.MOD_ID, "ping"));
                    public static final StreamCodec<RegistryFriendlyByteBuf, PingPayload> CODEC = StreamCodec.unit(new PingPayload());
                    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                    public static void handle(PingPayload p, IPayloadContext ctx) { ctx.enqueueWork(() -> {}); }
                }
                public MdkMod(IEventBus bus) {
                    CreativeModeTab.Builder tab = CreativeModeTab.builder().withTabsBefore(CreativeModeTabs.COMBAT);
                    NeoForge.EVENT_BUS.addListener(ServerAboutToStartEvent.class, e -> PacketDistributor.sendToAllPlayers(new PingPayload()));
                }
                @Nullable public Object helper() { return null; }
                @EventBusSubscriber(modid = Ref.MOD_ID)
                public static class NetEvents {
                    @SubscribeEvent
                    public static void onNet(RegisterPayloadHandlersEvent event) {
                        PayloadRegistrar reg = event.registrar(Ref.MOD_ID).versioned("1").optional();
                        reg.playToServer(PingPayload.TYPE, PingPayload.CODEC, PingPayload::handle);
                        reg.playToClient(PingPayload.TYPE, PingPayload.CODEC, PingPayload::handle);
                    }
                }
                @EventBusSubscriber(modid = Ref.MOD_ID, value = Dist.CLIENT)
                public static class ClientEvents {
                    @SubscribeEvent
                    public static void onKeys(RegisterKeyMappingsEvent event) {
                        event.registerCategory(new KeyMapping.Category(Identifier.fromNamespaceAndPath(Ref.MOD_ID, "cat")));
                    }
                    @SubscribeEvent
                    public static void onTint(RegisterColorHandlersEvent.BlockTintSources event) {
                        event.register(List.of(BlockTintSources.grassBlock()), Blocks.STONE);
                    }
                    @SubscribeEvent
                    public static void onParticles(RegisterParticleProvidersEvent event) {
                        ClientPacketDistributor.sendToServer(new PingPayload());
                    }
                }
            }
            """.trimIndent()
        )
        proj.resolve("src/main/java/com/synth/mdk/datagen/MdkDatagen.java").writeText(
            """
            package com.synth.mdk.datagen;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            @EventBusSubscriber
            public class MdkDatagen {
                @SubscribeEvent
                public static void gatherData(GatherDataEvent.Client event) {
                    event.createProvider(MdkLangProvider::new);
                }
            }
            """.trimIndent()
        )
        proj.resolve("src/main/java/com/synth/mdk/datagen/MdkLangProvider.java").writeText(
            """
            package com.synth.mdk.datagen;
            import net.minecraft.data.PackOutput;
            import net.neoforged.neoforge.common.data.LanguageProvider;
            public class MdkLangProvider extends LanguageProvider {
                public MdkLangProvider(PackOutput out) { super(out, "mdk_demo", "en_us"); }
                @Override protected void addTranslations() {}
            }
            """.trimIndent()
        )

        val results = runPipeline(proj, write = true)
        val refusals = results.flatMap { it.refusals }
        assertTrue(refusals.isEmpty(), "Expected zero refusals, got: $refusals")

        // Unreachable datagen files deleted; generated resources preserved
        assertFalse(proj.resolve("src/main/java/com/synth/mdk/datagen/MdkDatagen.java").exists())
        assertFalse(proj.resolve("src/main/java/com/synth/mdk/datagen/MdkLangProvider.java").exists())
        assertTrue(proj.resolve("src/generated/resources/assets/mdk_demo/lang/en_us.json").exists())

        // Metadata & build
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains(""""id": "mdk_demo""""))
        assertTrue(fmj.contains(""""version": "2.0.0""""))
        assertTrue(fmj.contains(""""license": "MIT""""))
        assertFalse(proj.resolve("src/main/templates/META-INF/neoforge.mods.toml").exists())

        val props = proj.resolve("gradle.properties").readText()
        assertFalse(props.contains("org.gradle.configuration-cache"))
        assertFalse(props.contains("neoforge_version_range"))

        val settings = proj.resolve("settings.gradle").readText()
        assertFalse(settings.contains("net.neoforged.moddev.repositories"))
        assertFalse(settings.contains("FAIL_ON_PROJECT_REPOS"))
        assertFalse(settings.contains("FAIL_ON_PROJECT_RULES"))

        val build = proj.resolve("build.gradle").readText()
        assertFalse(build.contains("generateModMetadata"))
        assertFalse(build.contains("ideSyncTask"))
        assertFalse(build.contains("neoforge_version_range"))
        assertFalse(build.contains("mezz.jei"))
        assertTrue(build.contains("localRuntime\n"))
        assertTrue(build.contains("'fabric.mod.json'"))

        // Networking + client bridges emitted cleanly
        assertTrue(proj.resolve("src/main/java/com/synth/mdk/modporter_fabric/ModporterFabricNetworking.java").exists())
        val clientEv = proj.resolve("src/main/java/com/synth/mdk/modporter_fabric/ModporterFabricClientEvents.java").readText()
        assertTrue(clientEv.contains("BlockColorRegistry.register"))
        assertTrue(clientEv.contains("ParticleProviderRegistry.getInstance().register"))
        assertTrue(clientEv.contains("KeyMapping.Category.register"))
        assertTrue(clientEv.contains("ClientPlayNetworking.registerGlobalReceiver"))

        val mdkJava = proj.resolve("src/main/java/com/synth/mdk/MdkMod.java").readText()
        assertTrue(mdkJava.contains("FabricCreativeModeTab.builder()"))
        assertFalse(mdkJava.contains("withTabsBefore"))
        assertTrue(mdkJava.contains("import org.jetbrains.annotations.Nullable;"))
        assertFalse(mdkJava.contains("javax.annotation.Nullable"))
    }

    @Test
    fun `refuses runtime-referenced GatherDataEvent datagen class and additional NeoForge 26_1_2 edge cases`() {
        // 1. Runtime-referenced datagen class -> UNSUPPORTED_LOADER_API (must NOT delete!)
        val dgRefProj = tempDir.resolve("refuse-runtime-datagen")
        writeNeoForge2612Project(
            root = dgRefProj,
            modId = "dgref",
            javaFiles = mapOf(
                "com/synth/dg/DgMod.java" to """
                    package com.synth.dg;
                    import net.neoforged.fml.common.Mod;
                    @Mod("dgref")
                    public class DgMod {
                        public DgMod() { Object x = BadLangProvider.class; }
                    }
                """.trimIndent(),
                "com/synth/dg/BadLangProvider.java" to """
                    package com.synth.dg;
                    import net.minecraft.data.PackOutput;
                    import net.neoforged.neoforge.common.data.LanguageProvider;
                    public class BadLangProvider extends LanguageProvider {
                        public BadLangProvider(PackOutput out) { super(out, "dgref", "en_us"); }
                        @Override protected void addTranslations() {}
                    }
                """.trimIndent(),
            ),
        )
        val dgRefusals = runPipeline(dgRefProj, write = true).flatMap { it.refusals }
        assertTrue(dgRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("BadLangProvider") }, "$dgRefusals")
        assertTrue(dgRefProj.resolve("src/main/java/com/synth/dg/BadLangProvider.java").exists())

        // 2. Mismatched @Mod("wrong_id"), unsupported @Mod ctor, non-static @SubscribeEvent, and unsupported NeoForge 26.1.2 APIs
        val edgeProj = tempDir.resolve("refuse-edges")
        writeNeoForge2612Project(
            root = edgeProj,
            modId = "edgemod",
            javaFiles = mapOf(
                "com/synth/edge/WrongIdMod.java" to """
                    package com.synth.edge;
                    import net.neoforged.fml.common.Mod;
                    @Mod("other_id")
                    public class WrongIdMod {}
                """.trimIndent(),
                "com/synth/edge/BadCtorMod.java" to """
                    package com.synth.edge;
                    import net.neoforged.fml.common.Mod;
                    @Mod("edgemod")
                    public class BadCtorMod {
                        public BadCtorMod(String unsupported) {}
                    }
                """.trimIndent(),
                "com/synth/edge/NonStaticSub.java" to """
                    package com.synth.edge;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.event.server.ServerStartedEvent;
                    @EventBusSubscriber(modid = "edgemod")
                    public class NonStaticSub {
                        @SubscribeEvent
                        public void instanceHandler(ServerStartedEvent e) {}
                    }
                """.trimIndent(),
                "com/synth/edge/UnsupportedNeoApis.java" to """
                    package com.synth.edge;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.config.ModConfig;
                    import net.neoforged.neoforge.attachment.AttachmentType;
                    import net.neoforged.neoforge.common.ModConfigSpec;
                    import net.neoforged.neoforge.common.brewing.IBrewingRecipe;
                    import net.neoforged.neoforge.entity.PartEntity;
                    import net.neoforged.neoforge.registries.datamaps.DataMapType;
                    import net.neoforged.neoforge.transfer.transaction.Transaction;
                    public class UnsupportedNeoApis {
                        void useAll(ModContainer c, ModConfigSpec s, AttachmentType<?> a, DataMapType<?, ?> d, Transaction t, PartEntity<?> p, IBrewingRecipe b) {
                            c.registerConfig(ModConfig.Type.COMMON, s);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val edgeRefusals = runPipeline(edgeProj, write = true).flatMap { it.refusals }
        assertTrue(edgeRefusals.any { it.reason.startsWith("[AMBIGUOUS_TARGET]") && it.reason.contains("other_id") }, "$edgeRefusals")
        assertTrue(edgeRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("BadCtorMod") }, "$edgeRefusals")
        assertTrue(edgeRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("instanceHandler") }, "$edgeRefusals")
        assertTrue(edgeRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("registerConfig") }, "$edgeRefusals")
        assertTrue(edgeRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("AttachmentType") }, "$edgeRefusals")
        assertTrue(edgeRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("DataMapType") }, "$edgeRefusals")
        assertTrue(edgeRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("Transaction") }, "$edgeRefusals")
        assertTrue(edgeRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("PartEntity") }, "$edgeRefusals")
        assertTrue(edgeRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("IBrewingRecipe") }, "$edgeRefusals")

        // 3. Non-javafml modLoader (e.g. kotlinforforge) refused BEFORE mutating build.gradle
        val kffProj = tempDir.resolve("refuse-kff")
        writeNeoForge2612Project(root = kffProj, modId = "kffmod")
        kffProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            """
            modLoader = "kotlinforforge"
            license = "MIT"
            [[mods]]
            modId = "kffmod"
            version = "1.0.0"
            """.trimIndent() + "\n"
        )
        val origKffBuild = kffProj.resolve("build.gradle").readText()
        val kffRefusals = runPipeline(kffProj, write = true).flatMap { it.refusals }
        assertTrue(kffRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("kotlinforforge") }, "$kffRefusals")
        assertEquals(origKffBuild, kffProj.resolve("build.gradle").readText())

        // 4. Target-missing @Mixin and AT class against a real resolved SdkPair JAR lock -> MISSING_TARGET_SDK
        val sdkDir = tempDir.resolve("fake-sdk-lock")
        Files.createDirectories(sdkDir)
        val markerBytes = NeoToFabric2612ContractsMarker::class.java.getResourceAsStream(
            "/com/modporter/rules/neoforge2612tofabric2612/NeoToFabric2612MigrationTest\$NeoToFabric2612ContractsMarker.class"
        )!!.use { it.readBytes() }
        val srcJar = sdkDir.resolve("source-neo.jar")
        JarOutputStream(Files.newOutputStream(srcJar)).use { jos ->
            jos.putNextEntry(JarEntry("net/minecraft/world/entity/Entity.class"))
            jos.write(markerBytes)
            jos.closeEntry()
            jos.putNextEntry(JarEntry("META-INF/source-marker.txt"))
            jos.write("source".toByteArray())
            jos.closeEntry()
        }
        val tgtJar = sdkDir.resolve("target-fabric.jar")
        JarOutputStream(Files.newOutputStream(tgtJar)).use { jos ->
            jos.putNextEntry(JarEntry("net/minecraft/world/entity/Entity.class"))
            jos.write(markerBytes)
            jos.closeEntry()
        }
        fun sha256Hex(p: Path): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
        val lockFile = sdkDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "neoforge-26.1.2-to-fabric-26.1.2",
              "source": { "path": "source-neo.jar", "sha256": "${sha256Hex(srcJar)}" },
              "target": { "path": "target-fabric.jar", "sha256": "${sha256Hex(tgtJar)}" },
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent() + "\n"
        )
        val route = MigrationRoutes.get("neoforge-26.1.2-to-fabric-26.1.2")!!
        val ctx = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target), allowExperimental = true)
        val sdkPair = SdkPair.resolve(lockFile, ctx)!!
        val sdkCheckProj = tempDir.resolve("refuse-missing-target-class")
        writeNeoForge2612Project(
            root = sdkCheckProj,
            modId = "sdkchk",
            accessTransformerContent = "public net.minecraft.nonexistent.GhostBlock\n",
            javaFiles = mapOf(
                "com/synth/sdkchk/SdkChkMod.java" to """
                    package com.synth.sdkchk;
                    import net.neoforged.fml.common.Mod;
                    @Mod("sdkchk")
                    public class SdkChkMod {}
                """.trimIndent(),
                "com/synth/sdkchk/GhostMixin.java" to """
                    package com.synth.sdkchk;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(targets = "net.minecraft.nonexistent.GhostTarget")
                    public abstract class GhostMixin {}
                """.trimIndent(),
                "com/synth/sdkchk/PatchedSignatureMixin.java" to """
                    package com.synth.sdkchk;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.ModifyArg;
                    @Mixin(targets = "net.minecraft.world.entity.Entity")
                    public abstract class PatchedSignatureMixin {
                        @Inject(method = "markerMethod(Ljava/lang/String;)Z", at = @At("HEAD"))
                        private void validMethodCheck() {}
                        @Inject(method = "neoPatchedOnly(I)V", at = @At("HEAD"))
                        private void badMethodCheck() {}
                        @ModifyArg(method = "markerMethod(Ljava/lang/String;)Z", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;addCloudsPass(Lnet/minecraft/world/entity/Entity;)V"))
                        private int badAtTarget(int x) { return x; }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCheckRefusals = runPipeline(sdkCheckProj, write = true, sdkPair = sdkPair).flatMap { it.refusals }
        assertTrue(sdkCheckRefusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("GhostBlock") }, "$sdkCheckRefusals")
        assertTrue(sdkCheckRefusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("GhostTarget") }, "$sdkCheckRefusals")
        assertTrue(sdkCheckRefusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("neoPatchedOnly(I)V") }, "$sdkCheckRefusals")
        assertTrue(sdkCheckRefusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("addCloudsPass") }, "$sdkCheckRefusals")
        assertFalse(sdkCheckRefusals.any { it.reason.contains("markerMethod(Ljava/lang/String;)Z") }, "Valid SDK method must NOT be refused: $sdkCheckRefusals")
    }

    @Test
    fun `rolls back all staged writes and deletes atomically when ValidationPass refuses FQN NeoForge annotation or API`() {
        val proj = tempDir.resolve("atomic-rollback-fqn-ann")
        writeNeoForge2612Project(
            root = proj,
            modId = "atomic_neo",
            biomeModifiers = mapOf(
                "add_birds.json" to """{"type": "neoforge:add_spawns", "biomes": "#minecraft:is_forest", "spawners": {"type": "atomic_neo:bird", "weight": 8, "minCount": 2, "maxCount": 4}}"""
            ),
            javaFiles = mapOf(
                "com/synth/atomic/AtomicMod.java" to """
                    package com.synth.atomic;
                    import net.neoforged.fml.ModList;
                    import net.neoforged.fml.common.Mod;
                    @Mod("atomic_neo")
                    public class AtomicMod {
                        public AtomicMod() { ModList.get().isLoaded("atomic_neo"); }
                    }
                """.trimIndent(),
                "com/synth/atomic/FqnAnnotated.java" to """
                    package com.synth.atomic;
                    public class FqnAnnotated {
                        @net.neoforged.bus.api.SubscribeEvent
                        public static void strayHandler(Object ignored) {}
                    }
                """.trimIndent(),
            ),
        )
        val origModJava = proj.resolve("src/main/java/com/synth/atomic/AtomicMod.java").readText()
        val origFqnJava = proj.resolve("src/main/java/com/synth/atomic/FqnAnnotated.java").readText()
        val origBuild = proj.resolve("build.gradle").readText()
        val origSettings = proj.resolve("settings.gradle").readText()
        val origProps = proj.resolve("gradle.properties").readText()
        val origWrapper = proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        val origToml = proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        val bmPath = proj.resolve("src/main/resources/data/atomic_neo/neoforge/biome_modifier/add_birds.json")

        val results = runPipeline(proj, write = true)
        val refusals = results.flatMap { it.refusals }
        assertTrue(
            refusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("@net.neoforged.bus.api.SubscribeEvent") },
            "Expected FQN annotation refusal, got: $refusals",
        )
        // Strict cross-pass atomicity: ZERO disk mutations or deletes on refusal!
        assertEquals(origModJava, proj.resolve("src/main/java/com/synth/atomic/AtomicMod.java").readText())
        assertEquals(origFqnJava, proj.resolve("src/main/java/com/synth/atomic/FqnAnnotated.java").readText())
        assertEquals(origBuild, proj.resolve("build.gradle").readText())
        assertEquals(origSettings, proj.resolve("settings.gradle").readText())
        assertEquals(origProps, proj.resolve("gradle.properties").readText())
        assertEquals(origWrapper, proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText())
        assertEquals(origToml, proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText())
        assertTrue(bmPath.exists(), "Biome modifier must NOT be deleted when a later pass refuses")
        assertFalse(proj.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(proj.resolve("src/main/java/com/synth/atomic/modporter_fabric/ModporterFabricBootstrap.java").exists())
    }

    @Test
    fun `hardened BUILD_DATAGEN_CLEANUP never deletes non-subscriber imports, mixed record or enum files, FieldAccessExpr callers, or mixin-listed classes`() {
        // 1. Class importing GatherDataEvent with NO @SubscribeEvent method must NOT be deleted
        val bareImportProj = tempDir.resolve("dg-bare-import")
        writeNeoForge2612Project(
            root = bareImportProj,
            modId = "dgbare",
            javaFiles = mapOf(
                "com/synth/dg/BareMod.java" to """
                    package com.synth.dg;
                    import net.neoforged.fml.common.Mod;
                    @Mod("dgbare")
                    public class BareMod {}
                """.trimIndent(),
                "com/synth/dg/HelperImportingGatherData.java" to """
                    package com.synth.dg;
                    import net.neoforged.neoforge.data.event.GatherDataEvent;
                    public class HelperImportingGatherData {
                        public static String tag() { return GatherDataEvent.class.getName(); }
                    }
                """.trimIndent(),
            ),
        )
        val bareRefusals = runPipeline(bareImportProj, write = true).flatMap { it.refusals }
        assertTrue(bareRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("GatherDataEvent") }, "$bareRefusals")
        assertTrue(bareImportProj.resolve("src/main/java/com/synth/dg/HelperImportingGatherData.java").exists())
        assertFalse(bareImportProj.resolve("src/main/resources/fabric.mod.json").exists())

        // 2. File with a DataProvider class PLUS a top-level record or enum must NOT be deleted
        val mixedDeclProj = tempDir.resolve("dg-mixed-top-types")
        writeNeoForge2612Project(
            root = mixedDeclProj,
            modId = "dgmix",
            javaFiles = mapOf(
                "com/synth/dg/MixMod.java" to """
                    package com.synth.dg;
                    import net.neoforged.fml.common.Mod;
                    @Mod("dgmix")
                    public class MixMod {}
                """.trimIndent(),
                "com/synth/dg/ProviderWithRecord.java" to """
                    package com.synth.dg;
                    import net.minecraft.data.PackOutput;
                    import net.neoforged.neoforge.common.data.LanguageProvider;
                    public class ProviderWithRecord extends LanguageProvider {
                        public ProviderWithRecord(PackOutput out) { super(out, "dgmix", "en_us"); }
                        @Override protected void addTranslations() {}
                    }
                    record SharedRecord(int count) {}
                """.trimIndent(),
                "com/synth/dg/ProviderWithEnum.java" to """
                    package com.synth.dg;
                    import net.minecraft.data.PackOutput;
                    import net.neoforged.neoforge.common.data.LanguageProvider;
                    public class ProviderWithEnum extends LanguageProvider {
                        public ProviderWithEnum(PackOutput out) { super(out, "dgmix", "en_us"); }
                        @Override protected void addTranslations() {}
                    }
                    enum SharedMode { ON, OFF }
                """.trimIndent(),
            ),
        )
        val mixedDeclRefusals = runPipeline(mixedDeclProj, write = true).flatMap { it.refusals }
        assertTrue(mixedDeclRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("LanguageProvider") }, "$mixedDeclRefusals")
        assertTrue(mixedDeclProj.resolve("src/main/java/com/synth/dg/ProviderWithRecord.java").exists())
        assertTrue(mixedDeclProj.resolve("src/main/java/com/synth/dg/ProviderWithEnum.java").exists())

        // 3. Datagen class referenced via qualified FieldAccessExpr (no import!) -> UNSUPPORTED_LOADER_API & preserved
        val fieldRefProj = tempDir.resolve("dg-field-access-ref")
        writeNeoForge2612Project(
            root = fieldRefProj,
            modId = "dgfa",
            javaFiles = mapOf(
                "com/synth/app/AppMod.java" to """
                    package com.synth.app;
                    import net.neoforged.fml.common.Mod;
                    @Mod("dgfa")
                    public class AppMod {
                        public static final String KEY = com.synth.dg.FqnProvider.KEY;
                    }
                """.trimIndent(),
                "com/synth/dg/FqnProvider.java" to """
                    package com.synth.dg;
                    import net.minecraft.data.PackOutput;
                    import net.neoforged.neoforge.common.data.LanguageProvider;
                    public class FqnProvider extends LanguageProvider {
                        public static final String KEY = "dgfa";
                        public FqnProvider(PackOutput out) { super(out, "dgfa", "en_us"); }
                        @Override protected void addTranslations() {}
                    }
                """.trimIndent(),
            ),
        )
        val faRefusals = runPipeline(fieldRefProj, write = true).flatMap { it.refusals }
        assertTrue(faRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("FqnProvider") }, "$faRefusals")
        assertTrue(fieldRefProj.resolve("src/main/java/com/synth/dg/FqnProvider.java").exists())

        // 4. Datagen class listed in mixin config -> UNSUPPORTED_LOADER_API & preserved
        val mixinRefProj = tempDir.resolve("dg-mixin-ref")
        writeNeoForge2612Project(
            root = mixinRefProj,
            modId = "dgmx",
            mixinConfigs = mapOf(
                "dgmx.mixins.json" to """{"required": true, "package": "com.synth.dg", "compatibilityLevel": "JAVA_21", "mixins": ["MixinListedProvider"]}"""
            ),
            javaFiles = mapOf(
                "com/synth/dg/MxMod.java" to """
                    package com.synth.dg;
                    import net.neoforged.fml.common.Mod;
                    @Mod("dgmx")
                    public class MxMod {}
                """.trimIndent(),
                "com/synth/dg/MixinListedProvider.java" to """
                    package com.synth.dg;
                    import net.minecraft.data.PackOutput;
                    import net.neoforged.neoforge.common.data.LanguageProvider;
                    public class MixinListedProvider extends LanguageProvider {
                        public MixinListedProvider(PackOutput out) { super(out, "dgmx", "en_us"); }
                        @Override protected void addTranslations() {}
                    }
                """.trimIndent(),
            ),
        )
        val mxRefusals = runPipeline(mixinRefProj, write = true).flatMap { it.refusals }
        assertTrue(mxRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("MixinListedProvider") }, "$mxRefusals")
        assertTrue(mixinRefProj.resolve("src/main/java/com/synth/dg/MixinListedProvider.java").exists())
    }

    @Test
    fun `refuses stripping optional JEI dependency when slash-named Java ref or resource service or JSON references mezz_jei`() {
        // 1. Slash-named "mezz/jei/" in Java (e.g. ASM/Mixin target string)
        val slashProj = tempDir.resolve("jei-slash-java")
        writeNeoForge2612Project(
            root = slashProj,
            modId = "jeislash",
            javaFiles = mapOf(
                "com/synth/jei/JeiSlashMod.java" to """
                    package com.synth.jei;
                    import net.neoforged.fml.common.Mod;
                    @Mod("jeislash")
                    public class JeiSlashMod {
                        public static final String INTERNAL = "mezz/jei/api/IModPlugin";
                    }
                """.trimIndent(),
            ),
        )
        val buildWithJei = slashProj.resolve("build.gradle").readText() + "\ndependencies {\n    compileOnly \"mezz.jei:jei-26.1.2-neoforge-api:29.0.0\"\n}\n"
        slashProj.resolve("build.gradle").writeText(buildWithJei)
        val rSlash = runPipeline(slashProj, write = true).flatMap { it.refusals }
        assertTrue(rSlash.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("mezz.jei") }, "$rSlash")
        assertEquals(buildWithJei, slashProj.resolve("build.gradle").readText(), "build.gradle must stay untouched on refusal")
        assertFalse(slashProj.resolve("src/main/resources/fabric.mod.json").exists())

        // 2. Resource META-INF/services or JSON file referencing "mezz.jei."
        val resProj = tempDir.resolve("jei-resource-ref")
        writeNeoForge2612Project(
            root = resProj,
            modId = "jeires",
            javaFiles = mapOf(
                "com/synth/jei/JeiResMod.java" to """
                    package com.synth.jei;
                    import net.neoforged.fml.common.Mod;
                    @Mod("jeires")
                    public class JeiResMod {}
                """.trimIndent(),
            ),
        )
        val resBuildWithJei = resProj.resolve("build.gradle").readText() + "\ndependencies {\n    compileOnly \"mezz.jei:jei-26.1.2-neoforge-api:29.0.0\"\n}\n"
        resProj.resolve("build.gradle").writeText(resBuildWithJei)
        val svcPath = resProj.resolve("src/main/resources/META-INF/services/mezz.jei.api.IModPlugin")
        Files.createDirectories(svcPath.parent)
        svcPath.writeText("mezz.jei.api.IModPlugin\n")
        val rRes = runPipeline(resProj, write = true).flatMap { it.refusals }
        assertTrue(rRes.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("mezz.jei") }, "$rRes")
        assertEquals(resBuildWithJei, resProj.resolve("build.gradle").readText(), "build.gradle must stay untouched on refusal")
        assertFalse(resProj.resolve("src/main/resources/fabric.mod.json").exists())
    }

    @Test
    fun `migrates statically-proven EVENT_BUS_register_this, dead imports, package-private subscribers, DataComponents, and SDK-verified events with fail-closed negative controls`() {
        val posProj = tempDir.resolve("pos-register-this-and-events")
        writeNeoForge2612Project(
            root = posProj,
            modId = "staticbus",
            javaFiles = mapOf(
                "com/synth/sb/ExternalHandler.java" to """
                    package com.synth.sb;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.event.entity.player.PlayerEvent;
                    public class ExternalHandler {
                        public record SyncMsg() implements CustomPacketPayload {
                            public static final Type<SyncMsg> TYPE = new Type<>(Identifier.fromNamespaceAndPath("staticbus", "sync"));
                            @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                        }
                        @SubscribeEvent
                        public void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
                            if (event.getEntity() instanceof ServerPlayer sp) {
                                sp.connection.send(new SyncMsg());
                            }
                        }
                    }
                """.trimIndent(),
                "com/synth/sb/StaticBusMod.java" to """
                    package com.synth.sb;
                    import net.minecraft.core.component.DataComponentType;
                    import net.minecraft.core.registries.Registries;
                    import net.minecraft.util.Unit;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.config.ModConfig;
                    import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
                    import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
                    import net.neoforged.neoforge.client.event.RegisterConditionalItemModelPropertyEvent;
                    import net.neoforged.neoforge.client.event.RegisterRangeSelectItemModelPropertyEvent;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
                    import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
                    import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
                    import net.neoforged.neoforge.registries.DeferredHolder;
                    import net.neoforged.neoforge.registries.DeferredRegister;

                    @Mod("staticbus")
                    public class StaticBusMod {
                        public static final DeferredRegister.DataComponents COMPONENTS =
                            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, "staticbus");
                        public static final DeferredHolder<DataComponentType<?>, DataComponentType<Unit>> FLAG =
                            COMPONENTS.registerComponentType("flag", b -> b.persistent(Unit.CODEC));

                        public StaticBusMod(IEventBus modBus, Dist dist) {
                            COMPONENTS.register(modBus);
                            if (dist.isClient()) {
                                modBus.addListener(ClientHandlers::onClientSetup);
                            }
                            NeoForge.EVENT_BUS.register(this);
                            NeoForge.EVENT_BUS.register(new ExternalHandler());
                            NeoForge.EVENT_BUS.addListener((LivingIncomingDamageEvent e) -> {
                                if (e.getAmount() > 100f) e.setCanceled(true);
                            });
                            NeoForge.EVENT_BUS.addListener((LivingDeathEvent e) -> e.setCanceled(false));
                        }

                        @SubscribeEvent
                        public void onJoin(EntityJoinLevelEvent event) {}

                        @EventBusSubscriber(modid = "staticbus", value = Dist.CLIENT)
                        static class ClientHandlers {
                            @SubscribeEvent
                            static void onClientSetup(FMLClientSetupEvent event) {}
                            @SubscribeEvent
                            static void onRange(RegisterRangeSelectItemModelPropertyEvent event) {}
                            @SubscribeEvent
                            static void onCond(RegisterConditionalItemModelPropertyEvent event) {}
                            @SubscribeEvent
                            static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {}
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRefusals = runPipeline(posProj, write = true).flatMap { it.refusals }
        assertTrue(posRefusals.isEmpty(), "Expected zero refusals, got: $posRefusals")
        val migrated = posProj.resolve("src/main/java/com/synth/sb/StaticBusMod.java").readText()
        assertFalse(migrated.contains("net.neoforged."))
        assertFalse(migrated.contains("ModConfig"))
        assertTrue(migrated.contains("ModporterFabricEvents.EVENT_BUS.addListener(com.synth.sb.modporter_fabric.ModporterFabricEvents.EntityJoinLevelEvent.class, this::onJoin);"))
        assertTrue(migrated.contains("new ExternalHandler()"))
        assertTrue(migrated.contains("_mpReg0::onLogin"))
        assertTrue(migrated.contains("public static class ClientHandlers"))
        assertTrue(migrated.contains("public static void onClientSetup"))
        assertTrue(migrated.contains("ModporterFabricRegistry.DeferredRegister.DataComponents"))
        val extMigrated = posProj.resolve("src/main/java/com/synth/sb/ExternalHandler.java").readText()
        assertFalse(extMigrated.contains("net.neoforged."))
        assertTrue(extMigrated.contains("new net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket(new SyncMsg())"))
        val sbBootstrap = posProj.resolve("src/main/java/com/synth/sb/modporter_fabric/ModporterFabricBootstrap.java").readText()
        assertTrue(sbBootstrap.contains("new com.synth.sb.StaticBusMod(modBus, net.fabricmc.loader.api.FabricLoader.getInstance().getEnvironmentType());"))
        val sbEvents = posProj.resolve("src/main/java/com/synth/sb/modporter_fabric/ModporterFabricEvents.java").readText()
        assertTrue(sbEvents.contains("public ItemStack getItemStack()"))

        // Negative 1: EVENT_BUS.register(this) inside a subclass (could inherit unseen @SubscribeEvent) -> refused!
        val subProj = tempDir.resolve("refuse-register-this-subclass")
        writeNeoForge2612Project(
            root = subProj,
            modId = "subbus",
            javaFiles = mapOf(
                "com/synth/sb/BaseMod.java" to "package com.synth.sb; public class BaseMod {}",
                "com/synth/sb/ChildMod.java" to """
                    package com.synth.sb;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.server.ServerStartedEvent;
                    @Mod("subbus")
                    public class ChildMod extends BaseMod {
                        public ChildMod() { NeoForge.EVENT_BUS.register(this); }
                        @SubscribeEvent public void onStart(ServerStartedEvent e) {}
                    }
                """.trimIndent(),
            ),
        )
        val subRefusals = runPipeline(subProj, write = true).flatMap { it.refusals }
        assertTrue(subRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("EVENT_BUS.register") }, "$subRefusals")
        assertFalse(subProj.resolve("src/main/resources/fabric.mod.json").exists())

        // Negative 2: LivingIncomingDamageEvent.setAmount(...) is non-lossless -> refused without disk mutation!
        val amtProj = tempDir.resolve("refuse-damage-setamount")
        writeNeoForge2612Project(
            root = amtProj,
            modId = "amtmod",
            javaFiles = mapOf(
                "com/synth/sb/AmtMod.java" to """
                    package com.synth.sb;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
                    @Mod("amtmod")
                    public class AmtMod {
                        public AmtMod() {
                            NeoForge.EVENT_BUS.addListener((LivingIncomingDamageEvent e) -> e.setAmount(1.0f));
                        }
                    }
                """.trimIndent(),
            ),
        )
        val amtRefusals = runPipeline(amtProj, write = true).flatMap { it.refusals }
        assertTrue(amtRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("setAmount") }, "$amtRefusals")
        assertFalse(amtProj.resolve("src/main/resources/fabric.mod.json").exists())
    }

    @Test
    fun `jvm classfile parser extracts fields and methods from compiled bytecode`() {
        val bytes = NeoToFabric2612ContractsMarker::class.java.getResourceAsStream(
            "/com/modporter/rules/neoforge2612tofabric2612/NeoToFabric2612MigrationTest\$NeoToFabric2612ContractsMarker.class"
        )!!.use { it.readBytes() }
        val members = NeoToFabric2612SdkContext.parseJvmClassMembers(bytes)
        assertTrue(members.internalName.endsWith("NeoToFabric2612ContractsMarker"))
        assertTrue(("markerField" to "I") in members.fields)
        assertTrue(("markerMethod" to "(Ljava/lang/String;)Z") in members.methods)
    }

    internal class NeoToFabric2612ContractsMarker {
        @JvmField
        var markerField: Int = 7
        fun markerMethod(s: String): Boolean = s.isNotEmpty()
    }
}
