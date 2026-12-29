package com.modporter.rules.neoforge2612tofabric2612

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleFallback
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.report.ReportGenerator
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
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

        val results = runPipeline(proj, write = true, sdkPair = mixinSdk())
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
                repositoriesMode = RepositoriesMode.PREFER_PROJECT
                repositories {
                    mavenCentral()
                }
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
                    CreativeModeTab.Builder tab = CreativeModeTab.builder();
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
        assertTrue(settings.contains("RepositoriesMode.PREFER_PROJECT"))
        assertTrue(settings.contains("maven.fabricmc.net"))

        val build = proj.resolve("build.gradle").readText()
        assertFalse(build.contains("generateModMetadata"))
        assertFalse(build.contains("ideSyncTask"))
        assertFalse(build.contains("neoforge_version_range"))
        assertFalse(build.contains("mezz.jei"))
        assertTrue(build.contains("localRuntime\n"))
        assertTrue(build.contains("'fabric.mod.json'"))

        val mdkBus = proj.resolve("src/main/java/com/synth/mdk/modporter_fabric/ModporterFabricBus.java").readText()
        assertTrue(mdkBus.contains("Registries.ENTITY_TYPE") && mdkBus.contains("Registries.ITEM"), mdkBus)
        assertTrue(mdkBus.contains("deferredRegisters.sort(Comparator.comparingInt(DeferredEntry::priority))"), mdkBus)

        // Networking + client bridges emitted cleanly
        assertTrue(proj.resolve("src/main/java/com/synth/mdk/modporter_fabric/ModporterFabricNetworking.java").exists())
        val clientEv = proj.resolve("src/main/java/com/synth/mdk/modporter_fabric/ModporterFabricClientEvents.java").readText()
        assertTrue(clientEv.contains("BlockColorRegistry.register"))
        assertTrue(clientEv.contains("ParticleProviderRegistry.getInstance().register"))
        assertTrue(clientEv.contains("KeyMapping.Category.register"))
        assertTrue(clientEv.contains("ClientPlayNetworking.registerGlobalReceiver"))

        val mdkJava = proj.resolve("src/main/java/com/synth/mdk/MdkMod.java").readText()
        assertTrue(mdkJava.contains("FabricCreativeModeTab.builder()"))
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
                    import net.neoforged.fml.config.IConfigSpec;
                    import net.neoforged.fml.config.ModConfig;
                    import net.neoforged.neoforge.attachment.AttachmentType;
                    import net.neoforged.neoforge.client.gui.ConfigurationScreen;
                    import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
                    import net.neoforged.neoforge.common.brewing.IBrewingRecipe;
                    import net.neoforged.neoforge.entity.PartEntity;
                    import net.neoforged.neoforge.registries.datamaps.DataMapType;
                    import net.neoforged.neoforge.transfer.transaction.Transaction;
                    public class UnsupportedNeoApis {
                        void useAll(ModContainer c, IConfigSpec s, AttachmentType<?> a, DataMapType<?, ?> d, Transaction t, PartEntity<?> p, IBrewingRecipe b) {
                            c.registerConfig(ModConfig.Type.COMMON, s);
                            c.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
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
        assertTrue(edgeRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("registerExtensionPoint") }, "$edgeRefusals")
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
        val markerBytes = markerClass("net.minecraft.world.entity.Entity")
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
    fun `migrates M5 HUD layers, Screen events, LivingDamagePost, SpecialModelRenderer, MenuScreens, FakePlayer, EnumArgument and enforces JLS 7_6 and unmapped refusals`() {
        // Positive: HUD layers + GuiLayer + VanillaGuiLayers + ScreenEvent.KeyPressed.Pre/Render.Post +
        // LivingDamageEvent.Post + RegisterSpecialModelRendererEvent + RegisterMenuScreensEvent +
        // FakePlayer/FakePlayerFactory + EnumArgument
        val posProj = tempDir.resolve("m5-rich-positive")
        writeNeoForge2612Project(
            root = posProj,
            modId = "m5rich",
            javaFiles = mapOf(
                "com/synth/m5/Mode.java" to """
                    package com.synth.m5;
                    public enum Mode { ALPHA, BETA }
                """.trimIndent(),
                "com/synth/m5/M5RichMod.java" to """
                    package com.synth.m5;

                    import net.minecraft.client.DeltaTracker;
                    import net.minecraft.client.gui.GuiGraphicsExtractor;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.server.level.ServerLevel;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.client.event.EntityRenderersEvent;
                    import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
                    import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
                    import net.neoforged.neoforge.client.event.RegisterSpecialModelRendererEvent;
                    import net.neoforged.neoforge.client.event.ScreenEvent;
                    import net.neoforged.neoforge.client.gui.GuiLayer;
                    import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.common.util.FakePlayer;
                    import net.neoforged.neoforge.common.util.FakePlayerFactory;
                    import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
                    import net.neoforged.neoforge.server.command.EnumArgument;

                    @Mod("m5rich")
                    public class M5RichMod {
                        public M5RichMod(IEventBus modBus, Dist dist) {
                            NeoForge.EVENT_BUS.addListener(this::onDamagePost);
                            if (dist.isClient()) {
                                modBus.addListener(RegisterGuiLayersEvent.class, ClientSide::onHud);
                                NeoForge.EVENT_BUS.addListener(ClientSide::onScreenKey);
                                NeoForge.EVENT_BUS.addListener(ClientSide::onScreenRender);
                            }
                            Object arg = EnumArgument.enumArgument(Mode.class);
                        }

                        public void onDamagePost(LivingDamageEvent.Post event) {
                            float dmg = event.getNewDamage();
                        }

                        public FakePlayer makeFake(ServerLevel level) {
                            return FakePlayerFactory.getMinecraft(level);
                        }

                        @EventBusSubscriber(modid = "m5rich", value = Dist.CLIENT)
                        public static class ClientSide {
                            public static final class HudOverlay implements GuiLayer {
                                @Override
                                public void render(GuiGraphicsExtractor g, DeltaTracker d) {}
                            }

                            public static void onHud(RegisterGuiLayersEvent event) {
                                event.registerAbove(VanillaGuiLayers.CAMERA_OVERLAYS, Identifier.fromNamespaceAndPath("m5rich", "tint"), new HudOverlay());
                                event.registerAbove(VanillaGuiLayers.HOTBAR, Identifier.fromNamespaceAndPath("m5rich", "bar"), (g, d) -> {});
                            }

                            @SubscribeEvent
                            public static void onSpecial(RegisterSpecialModelRendererEvent event) {}

                            @SubscribeEvent
                            public static void onMenus(RegisterMenuScreensEvent event) {}

                            @SubscribeEvent
                            public static void onRenderers(EntityRenderersEvent.RegisterRenderers event) {}

                            public static void onScreenKey(ScreenEvent.KeyPressed.Pre event) {
                                event.setCanceled(true);
                            }

                            public static void onScreenRender(ScreenEvent.Render.Post event) {
                                GuiGraphicsExtractor g = event.getGuiGraphics();
                            }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRefusals = runPipeline(posProj, write = true).flatMap { it.refusals }
        assertTrue(posRefusals.isEmpty(), "Expected zero refusals, got: $posRefusals")
        val migrated = posProj.resolve("src/main/java/com/synth/m5/M5RichMod.java").readText()
        assertFalse(migrated.contains("net.neoforged."), migrated)
        assertTrue(migrated.contains("VanillaHudElements.MISC_OVERLAYS"))
        assertTrue(migrated.contains("VanillaHudElements.HOTBAR"))
        assertTrue(migrated.contains("FakePlayer.get(level)"))
        assertTrue(migrated.contains("import net.fabricmc.fabric.api.entity.FakePlayer;"))
        assertTrue(migrated.contains("ModporterFabricEnumArgument.enumArgument(Mode.class)"))
        assertTrue(migrated.contains("ModporterFabricClientEvents.GuiLayer"))
        assertTrue(migrated.contains("ModporterFabricClientEvents.ScreenKeyPressedPreEvent"))
        assertTrue(migrated.contains("ModporterFabricClientEvents.ScreenRenderPostEvent"))
        assertTrue(migrated.contains("ModporterFabricEvents.LivingDamagePostEvent"))
        val enumArgFile = posProj.resolve("src/main/java/com/synth/m5/modporter_fabric/ModporterFabricEnumArgument.java")
        assertTrue(enumArgFile.exists(), "Expected ModporterFabricEnumArgument.java to be generated")
        assertTrue(enumArgFile.readText().contains("ArgumentTypeRegistry.registerArgumentType"))
        val bootstrap = posProj.resolve("src/main/java/com/synth/m5/modporter_fabric/ModporterFabricBootstrap.java").readText()
        assertTrue(bootstrap.contains("ModporterFabricEnumArgument.register(MOD_ID);"))
        val clientEvents = posProj.resolve("src/main/java/com/synth/m5/modporter_fabric/ModporterFabricClientEvents.java").readText()
        assertTrue(clientEvents.contains("HudElementRegistry.attachElementAfter"))
        assertTrue(clientEvents.contains("SpecialModelRenderers.ID_MAPPER.put"))
        assertTrue(clientEvents.contains("BlockEntityRenderers.register"))
        assertTrue(clientEvents.contains("MenuScreens.register"))
        assertTrue(clientEvents.contains("ScreenKeyboardEvents.allowKeyPress"))
        assertTrue(clientEvents.contains("ScreenEvents.afterExtract"))

        // Negative 1: Unmapped VanillaGuiLayers constant refused fail-closed without disk mutation
        val badHudProj = tempDir.resolve("refuse-unmapped-vanilla-gui-layer")
        writeNeoForge2612Project(
            root = badHudProj,
            modId = "badhud",
            javaFiles = mapOf(
                "com/synth/m5/BadHudMod.java" to """
                    package com.synth.m5;
                    import net.minecraft.resources.Identifier;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
                    import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
                    @Mod("badhud")
                    public class BadHudMod {
                        public BadHudMod(IEventBus modBus) {
                            modBus.addListener((RegisterGuiLayersEvent e) ->
                                e.registerAbove(VanillaGuiLayers.NON_EXISTENT_NEO_LAYER, Identifier.fromNamespaceAndPath("badhud", "x"), (g, d) -> {}));
                        }
                    }
                """.trimIndent(),
            ),
        )
        val badHudRefusals = runPipeline(badHudProj, write = true).flatMap { it.refusals }
        assertTrue(badHudRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("NON_EXISTENT_NEO_LAYER") }, "$badHudRefusals")
        assertFalse(badHudProj.resolve("src/main/resources/fabric.mod.json").exists())

        // Negative 2: Unsupported FakePlayerFactory method refused fail-closed
        val badFpProj = tempDir.resolve("refuse-unsupported-fakeplayer-factory")
        writeNeoForge2612Project(
            root = badFpProj,
            modId = "badfp",
            javaFiles = mapOf(
                "com/synth/m5/BadFpMod.java" to """
                    package com.synth.m5;
                    import net.minecraft.server.level.ServerLevel;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.util.FakePlayerFactory;
                    @Mod("badfp")
                    public class BadFpMod {
                        public void cleanup(ServerLevel level) { FakePlayerFactory.unloadLevel(level); }
                    }
                """.trimIndent(),
            ),
        )
        val badFpRefusals = runPipeline(badFpProj, write = true).flatMap { it.refusals }
        assertTrue(badFpRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("unloadLevel") }, "$badFpRefusals")
        assertFalse(badFpProj.resolve("src/main/resources/fabric.mod.json").exists())

        // Negative 3 (Carbon M4 defensive note): Secondary package-private top-level @Mod/@EventBusSubscriber in differently-named .java file -> JLS §7.6 refusal!
        val jlsProj = tempDir.resolve("refuse-jls76-secondary-toplevel")
        val jlsSrc = """
            package com.synth.m5;
            import net.neoforged.fml.common.Mod;
            public class HolderFile {}
            @Mod("jlsbad")
            class SecondaryModEntry {}
        """.trimIndent()
        writeNeoForge2612Project(
            root = jlsProj,
            modId = "jlsbad",
            javaFiles = mapOf("com/synth/m5/HolderFile.java" to jlsSrc),
        )
        val jlsRefusals = runPipeline(jlsProj, write = true).flatMap { it.refusals }
        assertTrue(jlsRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("JLS") }, "$jlsRefusals")
        assertEquals(jlsSrc, jlsProj.resolve("src/main/java/com/synth/m5/HolderFile.java").readText())
        assertFalse(jlsProj.resolve("src/main/resources/fabric.mod.json").exists())
    }

    @Test
    fun `refuses FAIL_ON_PROJECT_REPOS and FAIL_ON_PROJECT_RULES atomically while preserving comments, strings, and scoped DSL blocks`() {
        // Negative 1: Real Groovy settings.gradle with RepositoriesMode.FAIL_ON_PROJECT_REPOS -> fail-closed atomic refusal, file 100% untouched!
        val repoPolicyProj = tempDir.resolve("refuse-fail-on-project-repos")
        writeNeoForge2612Project(
            root = repoPolicyProj,
            modId = "strictrepos",
            javaFiles = mapOf(
                "com/synth/policy/StrictReposMod.java" to """
                    package com.synth.policy;
                    import net.neoforged.fml.common.Mod;
                    @Mod("strictrepos")
                    public class StrictReposMod {}
                """.trimIndent(),
            ),
        )
        val strictSettings = """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    mavenCentral()
                }
            }
            rootProject.name = 'strictrepos'
        """.trimIndent() + "\n"
        repoPolicyProj.resolve("settings.gradle").writeText(strictSettings)
        val origBuild = repoPolicyProj.resolve("build.gradle").readText()

        val repoRefusals = runPipeline(repoPolicyProj, write = true).flatMap { it.refusals }
        assertTrue(
            repoRefusals.any {
                it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("FAIL_ON_PROJECT_REPOS")
            },
            "Expected fail-closed refusal for FAIL_ON_PROJECT_REPOS, got: $repoRefusals",
        )
        assertEquals(strictSettings, repoPolicyProj.resolve("settings.gradle").readText(), "settings.gradle must remain untouched and never weakened to PREFER_PROJECT")
        assertEquals(origBuild, repoPolicyProj.resolve("build.gradle").readText(), "build.gradle must remain untouched on atomic rollback")
        assertFalse(repoPolicyProj.resolve("src/main/resources/fabric.mod.json").exists())

        // Negative 2: Real Kotlin settings.gradle.kts with RulesMode.FAIL_ON_PROJECT_RULES -> fail-closed atomic refusal!
        val rulesPolicyProj = tempDir.resolve("refuse-fail-on-project-rules")
        writeNeoForge2612Project(
            root = rulesPolicyProj,
            modId = "strictrules",
            isKts = true,
            javaFiles = mapOf(
                "com/synth/policy/StrictRulesMod.java" to """
                    package com.synth.policy;
                    import net.neoforged.fml.common.Mod;
                    @Mod("strictrules")
                    public class StrictRulesMod {}
                """.trimIndent(),
            ),
        )
        val strictRulesSettings = """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                rulesMode.set(RulesMode.FAIL_ON_PROJECT_RULES)
                repositories {
                    mavenCentral()
                }
            }
            rootProject.name = "strictrules"
        """.trimIndent() + "\n"
        rulesPolicyProj.resolve("settings.gradle.kts").writeText(strictRulesSettings)

        val rulesRefusals = runPipeline(rulesPolicyProj, write = true).flatMap { it.refusals }
        assertTrue(
            rulesRefusals.any {
                it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("FAIL_ON_PROJECT_RULES")
            },
            "Expected fail-closed refusal for FAIL_ON_PROJECT_RULES, got: $rulesRefusals",
        )
        assertEquals(strictRulesSettings, rulesPolicyProj.resolve("settings.gradle.kts").readText(), "settings.gradle.kts must remain untouched")
        assertFalse(rulesPolicyProj.resolve("src/main/resources/fabric.mod.json").exists())

        // Positive 1: Comments and string literals mentioning FAIL_ON_PROJECT_REPOS/RULES and moddev plugins stay untouched;
        // Fabric Maven is inserted strictly inside pluginManagement.repositories & dependencyResolutionManagement.repositories!
        val scopedProj = tempDir.resolve("pass-comment-string-scoped-gradle")
        writeNeoForge2612Project(
            root = scopedProj,
            modId = "scopedmod",
            javaFiles = mapOf(
                "com/synth/policy/ScopedMod.java" to """
                    package com.synth.policy;
                    import net.neoforged.fml.common.Mod;
                    @Mod("scopedmod")
                    public class ScopedMod {}
                """.trimIndent(),
            ),
        )
        scopedProj.resolve("settings.gradle").writeText(
            """
            // Note: RepositoriesMode.FAIL_ON_PROJECT_REPOS is intentionally disabled here
            /* RulesMode.FAIL_ON_PROJECT_RULES and id 'net.neoforged.moddev.repositories' in block comment */
            pluginManagement {
                repositories { gradlePluginPortal(); maven { url = 'https://maven.neoforged.net/releases' } }
            }
            plugins {
                id 'net.neoforged.moddev.repositories' version '2.0.148'
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
                repositories {
                    mavenCentral()
                }
            }
            rootProject.name = 'FAIL_ON_PROJECT_REPOS_note'
            """.trimIndent() + "\n"
        )
        scopedProj.resolve("build.gradle").writeText(
            """
            // Commented plugin: id 'net.neoforged.moddev' version '2.0.148'
            /* Multi-line commented NeoForge dep:
               compileOnly "top.theillusivec4.curios:curios-neoforge:1.0"
               id 'net.neoforged.moddev' version '2.0.148'
            */
            plugins {
                id 'java-library'
                id 'net.neoforged.moddev' version '2.0.148'
            }
            processResources {
                // Keep comment: "META-INF/neoforge.mods.toml"
                filesMatching("META-INF/neoforge.mods.toml") {
                    expand(mod_id: 'scopedmod')
                }
            }
            """.trimIndent() + "\n"
        )
        // Also delete gradle-wrapper.properties to prove missing wrapper creation works cleanly!
        Files.deleteIfExists(scopedProj.resolve("gradle/wrapper/gradle-wrapper.properties"))

        val scopedResults = runPipeline(scopedProj, write = true)
        assertTrue(scopedResults.flatMap { it.refusals }.isEmpty(), "Refusals: ${scopedResults.flatMap { it.refusals }}")
        assertTrue(scopedResults.flatMap { it.errors }.isEmpty(), "Errors: ${scopedResults.flatMap { it.errors }}")

        val migratedSettings = scopedProj.resolve("settings.gradle").readText()
        assertTrue(migratedSettings.contains("// Note: RepositoriesMode.FAIL_ON_PROJECT_REPOS is intentionally disabled here"))
        assertTrue(migratedSettings.contains("/* RulesMode.FAIL_ON_PROJECT_RULES and id 'net.neoforged.moddev.repositories' in block comment */"))
        assertTrue(migratedSettings.contains("rootProject.name = 'FAIL_ON_PROJECT_REPOS_note'"))
        assertTrue(migratedSettings.contains("RepositoriesMode.PREFER_PROJECT"))
        assertEquals(2, Regex("""maven\.fabricmc\.net""").findAll(migratedSettings).count(), "Fabric Maven must be added to both pluginManagement and dependencyResolutionManagement")
        assertFalse(migratedSettings.contains("} gradlePluginPortal()"), "Inserted Fabric repo must terminate with newline before single-line sibling statements:\n$migratedSettings")
        val pluginsBlock = NeoToFabric2612BuildAndMetadataPass.findGradleBlock(migratedSettings, "plugins")!!
        assertFalse(migratedSettings.substring(pluginsBlock.first, pluginsBlock.last + 1).contains("net.neoforged.moddev.repositories"))

        val migratedBuild = scopedProj.resolve("build.gradle").readText()
        assertTrue(migratedBuild.contains("// Commented plugin: id 'net.neoforged.moddev' version '2.0.148'"))
        assertTrue(migratedBuild.contains("compileOnly \"top.theillusivec4.curios:curios-neoforge:1.0\""))
        assertTrue(migratedBuild.contains("// Keep comment: \"META-INF/neoforge.mods.toml\""))
        assertTrue(migratedBuild.contains("filesMatching(\"fabric.mod.json\")"))
        assertTrue(migratedBuild.contains("id 'net.fabricmc.fabric-loom' version '1.17.21'"))

        val createdWrapper = scopedProj.resolve("gradle/wrapper/gradle-wrapper.properties")
        assertTrue(createdWrapper.exists(), "Missing gradle-wrapper.properties should be created")
        assertTrue(createdWrapper.readText().contains("gradle-9.5.0-bin.zip"))
    }

    @Test
    fun `migrates cross-file alphabetical listener, ItemStack_getTagEnchantments, Holder_getKey, ScreenInitPost addListener, SDK-differential auto-AW, and name-only Mixin refusal`() {
        // Build tiny spec-compliant source (NeoForge) and target (Fabric) JVM bytecode SDK JARs
        val sdkDir = tempDir.resolve("m5b2-sdk")
        Files.createDirectories(sdkDir)
        val sourceSdkJar = sdkDir.resolve("source-neo2612.jar")
        val targetSdkJar = sdkDir.resolve("target-fab2612.jar")
        writeMinimalSdkJar(
            sourceSdkJar,
            mapOf(
                "net/minecraft/client/Minecraft" to Triple(
                    "java/lang/Object",
                    listOf(Triple(0x0001, "gameRenderer", "Lnet/minecraft/client/renderer/GameRenderer;")),
                    listOf(Triple(0x0009, "getInstance", "()Lnet/minecraft/client/Minecraft;")),
                ),
                "net/minecraft/client/renderer/GameRenderer" to Triple(
                    "java/lang/Object",
                    emptyList(),
                    listOf(Triple(0x0001, "setPostEffect", "(Lnet/minecraft/resources/Identifier;)V")),
                ),
                "net/minecraft/world/inventory/AnvilMenu" to Triple(
                    "java/lang/Object",
                    emptyList(),
                    listOf(
                        Triple(0x0001, "createResult", "()V"),
                        Triple(0x0001, "createResultInternal", "()V"),
                    ),
                ),
                "net/minecraft/client/gui/components/EditBox" to Triple(
                    "java/lang/Object",
                    emptyList(),
                    listOf(
                        Triple(0x0001, "setValue", "(Ljava/lang/String;)V"),
                        Triple(0x0001, "setFilter", "(Ljava/util/function/Predicate;)V"),
                    ),
                ),
            ),
        )
        writeMinimalSdkJar(
            targetSdkJar,
            mapOf(
                "net/minecraft/client/Minecraft" to Triple(
                    "java/lang/Object",
                    listOf(Triple(0x0001, "gameRenderer", "Lnet/minecraft/client/renderer/GameRenderer;")),
                    listOf(Triple(0x0009, "getInstance", "()Lnet/minecraft/client/Minecraft;")),
                ),
                "net/minecraft/client/renderer/GameRenderer" to Triple(
                    "java/lang/Object",
                    emptyList(),
                    listOf(Triple(0x0002, "setPostEffect", "(Lnet/minecraft/resources/Identifier;)V")), // private in Fabric!
                ),
                "net/minecraft/world/inventory/AnvilMenu" to Triple(
                    "java/lang/Object",
                    emptyList(),
                    listOf(Triple(0x0001, "createResult", "()V")), // NO createResultInternal in Fabric!
                ),
                "net/minecraft/client/gui/components/EditBox" to Triple(
                    "java/lang/Object",
                    emptyList(),
                    listOf(Triple(0x0001, "setValue", "(Ljava/lang/String;)V")), // NO setFilter in Fabric!
                ),
            ),
        )
        fun sha256Hex(p: Path): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
        val lockFile = sdkDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "neoforge-26.1.2-to-fabric-26.1.2",
              "source": { "path": "source-neo2612.jar", "sha256": "${sha256Hex(sourceSdkJar)}" },
              "target": { "path": "target-fab2612.jar", "sha256": "${sha256Hex(targetSdkJar)}" },
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent() + "\n"
        )
        val route = MigrationRoutes.get("neoforge-26.1.2-to-fabric-26.1.2")!!
        val ctx = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target), allowExperimental = true)
        val sdkPair = SdkPair.resolve(lockFile, ctx)!!

        // Positive: alphabetical AlphaKeyHandler processed before ZetaMod + vanilla extension methods + ScreenInitPost.addListener + auto-AW!
        val posProj = tempDir.resolve("m5-batch2-positive")
        writeNeoForge2612Project(
            root = posProj,
            modId = "m5b2",
            javaFiles = mapOf(
                "com/synth/m5b2/AlphaKeyHandler.java" to """
                    package com.synth.m5b2;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.gui.components.Button;
                    import net.minecraft.core.Holder;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.world.item.ItemStack;
                    import net.neoforged.neoforge.client.event.ScreenEvent;
                    public class AlphaKeyHandler {
                        public static void onScreenKey(ScreenEvent.KeyPressed.Pre event) {
                            event.setCanceled(true);
                            Minecraft.getInstance().gameRenderer.setPostEffect(Identifier.withDefaultNamespace("blur"));
                        }
                        public static void onScreenInit(ScreenEvent.Init.Post event, Button btn) {
                            event.addListener(btn);
                        }
                        public static Object inspect(ItemStack stack, Holder<?> holder) {
                            var ench = stack.getTagEnchantments();
                            var key = holder.getKey();
                            Object deep = new StringBuilder()
                                .append(1).append(2).append(3).append(4).append(5).append(6).append(7).append(8)
                                .append(9).append(10).append(11).append(12).append(13).append(14).append(15).append(16)
                                .append(17).append(18).append(19).append(20).append(21).append(22).append(23).append(24)
                                .append(25).append(26).append(27).append(28).append(29).append(30);
                            return (ench != null && deep != null) ? key : null;
                        }
                    }
                """.trimIndent(),
                "com/synth/m5b2/ZetaMod.java" to """
                    package com.synth.m5b2;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.NeoForge;
                    @Mod("m5b2")
                    public class ZetaMod {
                        public ZetaMod() {
                            NeoForge.EVENT_BUS.addListener(AlphaKeyHandler::onScreenKey);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posResults = runPipeline(posProj, write = true, sdkPair = sdkPair)
        assertTrue(posResults.flatMap { it.refusals }.isEmpty(), "Refusals: ${posResults.flatMap { it.refusals }}")
        assertTrue(posResults.flatMap { it.errors }.isEmpty(), "Errors: ${posResults.flatMap { it.errors }}")

        val zetaMigrated = posProj.resolve("src/main/java/com/synth/m5b2/ZetaMod.java").readText()
        assertTrue(
            zetaMigrated.contains("ModporterFabricClientEvents.EVENT_BUS.addListener(com.synth.m5b2.modporter_fabric.ModporterFabricClientEvents.ScreenKeyPressedPreEvent.class, AlphaKeyHandler::onScreenKey)"),
            "Cross-file alphabetical listener must resolve already-migrated wrapper back to client event:\n$zetaMigrated",
        )
        val alphaMigrated = posProj.resolve("src/main/java/com/synth/m5b2/AlphaKeyHandler.java").readText()
        assertTrue(alphaMigrated.contains("stack.getEnchantments()"), alphaMigrated)
        assertTrue(alphaMigrated.contains("holder.unwrapKey().orElse(null)"), alphaMigrated)

        val clientBridge = posProj.resolve("src/main/java/com/synth/m5b2/modporter_fabric/ModporterFabricClientEvents.java").readText()
        assertTrue(clientBridge.contains("public void addListener(AbstractWidget widget) { Screens.getWidgets(screen).add(widget); }"))

        val autoAw = posProj.resolve("src/main/resources/m5b2.accesswidener")
        assertTrue(autoAw.exists(), "Expected auto-widened m5b2.accesswidener to be emitted")
        val awText = autoAw.readText()
        assertTrue(awText.contains("accessWidener v2 official"), awText)
        assertTrue(awText.contains("accessible method net/minecraft/client/renderer/GameRenderer setPostEffect (Lnet/minecraft/resources/Identifier;)V"), awText)
        assertTrue(posProj.resolve("src/main/resources/fabric.mod.json").readText().contains("\"accessWidener\": \"m5b2.accesswidener\""))
        assertTrue(posProj.resolve("build.gradle").readText().contains("accessWidenerPath = file('src/main/resources/m5b2.accesswidener')"))

        // Negative: Name-only Mixin targeting NeoForge-only AnvilMenu.createResultInternal -> refused atomically [MISSING_TARGET_SDK]!
        val badMixinProj = tempDir.resolve("refuse-name-only-mixin-neoforge-method")
        writeNeoForge2612Project(
            root = badMixinProj,
            modId = "badmixin",
            mixinConfigs = mapOf(
                "badmixin.mixins.json" to """{"required":true,"package":"com.synth.badmixin.mixin","mixins":["AnvilMenuMixin"]}""",
            ),
            javaFiles = mapOf(
                "com/synth/badmixin/BadMixinMod.java" to """
                    package com.synth.badmixin;
                    import net.neoforged.fml.common.Mod;
                    @Mod("badmixin")
                    public class BadMixinMod {}
                """.trimIndent(),
                "com/synth/badmixin/mixin/AnvilMenuMixin.java" to """
                    package com.synth.badmixin.mixin;
                    import net.minecraft.world.inventory.AnvilMenu;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(AnvilMenu.class)
                    public class AnvilMenuMixin {
                        @Inject(method = "createResultInternal", at = @At("HEAD"))
                        private void onCreateResult(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val mixinRefusals = runPipeline(badMixinProj, write = true, sdkPair = sdkPair).flatMap { it.refusals }
        assertTrue(
            mixinRefusals.any {
                it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("createResultInternal")
            },
            "Expected name-only Mixin refusal for createResultInternal, got: $mixinRefusals",
        )
        assertFalse(badMixinProj.resolve("src/main/resources/fabric.mod.json").exists(), "Disk must remain untouched on atomic rollback")

        // Negative 2: NeoForge-patched vanilla method EditBox.setFilter absent in Fabric 26.1.2 SDK -> refused atomically [MISSING_TARGET_SDK]!
        val badEditBoxProj = tempDir.resolve("refuse-neoforge-patched-editbox-setfilter")
        writeNeoForge2612Project(
            root = badEditBoxProj,
            modId = "badeditbox",
            javaFiles = mapOf(
                "com/synth/badeditbox/BadEditBoxMod.java" to """
                    package com.synth.badeditbox;
                    import net.minecraft.client.gui.components.EditBox;
                    import net.neoforged.fml.common.Mod;
                    @Mod("badeditbox")
                    public class BadEditBoxMod {
                        public static void setup(EditBox box) {
                            box.setFilter(s -> true);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val editBoxRefusals = runPipeline(badEditBoxProj, write = true, sdkPair = sdkPair).flatMap { it.refusals }
        assertTrue(
            editBoxRefusals.any {
                it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("EditBox.setFilter")
            },
            "Expected SDK-differential refusal for NeoForge-patched EditBox.setFilter, got: $editBoxRefusals",
        )
        assertFalse(badEditBoxProj.resolve("src/main/resources/fabric.mod.json").exists(), "Disk must remain untouched on atomic rollback")
    }

    private fun writeMinimalSdkJar(
        jarPath: Path,
        classes: Map<String, Triple<String, List<Triple<Int, String, String>>, List<Triple<Int, String, String>>>>,
    ) {
        JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            for ((internalName, spec) in classes) {
                val (superName, fields, methods) = spec
                jos.putNextEntry(JarEntry("$internalName.class"))
                jos.write(buildMinimalClassBytes(internalName, superName, fields, methods))
                jos.closeEntry()
            }
        }
    }

    private fun buildMinimalClassBytes(
        internalName: String,
        superName: String,
        fields: List<Triple<Int, String, String>>,
        methods: List<Triple<Int, String, String>>,
    ): ByteArray {
        val utf8Indices = linkedMapOf<String, Int>()
        val cpEntries = mutableListOf<ByteArray>()
        fun addUtf8(s: String): Int = utf8Indices.getOrPut(s) {
            val b = ByteArrayOutputStream()
            DataOutputStream(b).apply { writeByte(1); writeUTF(s) }
            cpEntries.add(b.toByteArray())
            cpEntries.size
        }
        fun addClass(name: String): Int {
            val idx = addUtf8(name)
            val b = ByteArrayOutputStream()
            DataOutputStream(b).apply { writeByte(7); writeShort(idx) }
            cpEntries.add(b.toByteArray())
            return cpEntries.size
        }
        val thisIdx = addClass(internalName)
        val superIdx = addClass(superName)
        val encodedFields = fields.map { (acc, n, d) -> Triple(acc, addUtf8(n), addUtf8(d)) }
        val encodedMethods = methods.map { (acc, n, d) -> Triple(acc, addUtf8(n), addUtf8(d)) }

        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeInt(0xCAFEBABE.toInt())
            writeShort(0) // minor
            writeShort(65) // major (Java 21)
            writeShort(cpEntries.size + 1)
            for (e in cpEntries) write(e)
            writeShort(0x0021) // public super
            writeShort(thisIdx)
            writeShort(superIdx)
            writeShort(0) // interfaces
            writeShort(encodedFields.size)
            for ((acc, n, d) in encodedFields) {
                writeShort(acc); writeShort(n); writeShort(d); writeShort(0)
            }
            writeShort(encodedMethods.size)
            for ((acc, n, d) in encodedMethods) {
                writeShort(acc); writeShort(n); writeShort(d); writeShort(0)
            }
            writeShort(0) // class attributes
        }
        return out.toByteArray()
    }

    @Test
    fun `migrates M6 ModConfigSpec TOML bridge, ConventionalTags, TagsUpdatedEvent, creative tab insertBefore-After, and addListener SubscribeEvent while refusing IConfigScreenFactory and unmapped tags atomically`() {
        // 1. Positive: full M6 feature set
        val posProj = tempDir.resolve("m6-pos-config-tags")
        writeNeoForge2612Project(
            root = posProj,
            modId = "m6demo",
            javaFiles = mapOf(
                "com/synth/m6/DemoConfig.java" to """
                    package com.synth.m6;
                    import java.util.List;
                    import net.neoforged.neoforge.common.ModConfigSpec;
                    public final class DemoConfig {
                        public enum Mode { FAST, SAFE }
                        public static final ModConfigSpec SPEC;
                        public static final ModConfigSpec.BooleanValue ENABLED;
                        public static final ModConfigSpec.IntValue RADIUS;
                        public static final ModConfigSpec.DoubleValue SCALE;
                        public static final ModConfigSpec.EnumValue<Mode> MODE;
                        public static final ModConfigSpec.ConfigValue<List<? extends String>> BLOCKS;
                        static {
                            ModConfigSpec.Builder b = new ModConfigSpec.Builder();
                            b.comment("General settings").push("general");
                            ENABLED = b.comment("Enable feature").define("enabled", true);
                            RADIUS = b.defineInRange("radius", 4, 1, 16);
                            SCALE = b.defineInRange("scale", 1.5, 0.0, 5.0);
                            MODE = b.defineEnum("mode", Mode.FAST);
                            BLOCKS = b.defineListAllowEmpty(List.of("blocks"), () -> List.of("minecraft:stone"), o -> o instanceof String);
                            b.pop();
                            SPEC = b.build();
                        }
                    }
                """.trimIndent(),
                "com/synth/m6/M6DemoMod.java" to """
                    package com.synth.m6;
                    import net.minecraft.world.item.CreativeModeTab;
                    import net.minecraft.world.item.CreativeModeTabs;
                    import net.minecraft.world.item.Items;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.config.ModConfig;
                    import net.neoforged.fml.event.config.ModConfigEvent;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.common.Tags;
                    import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
                    import net.neoforged.neoforge.event.TagsUpdatedEvent;
                    import net.neoforged.neoforge.event.tick.ServerTickEvent;
                    @Mod("m6demo")
                    public class M6DemoMod {
                        public M6DemoMod(IEventBus modBus, ModContainer container) {
                            container.registerConfig(ModConfig.Type.COMMON, DemoConfig.SPEC);
                            modBus.addListener((ModConfigEvent.Loading e) -> {});
                            modBus.addListener((ModConfigEvent.Reloading e) -> {});
                            modBus.addListener(this::onTabs);
                            NeoForge.EVENT_BUS.addListener(this::onTags);
                            NeoForge.EVENT_BUS.addListener(this::onTick);
                        }
                        private void onTabs(BuildCreativeModeTabContentsEvent e) {
                            if (e.getTabKey() == CreativeModeTabs.BUILDING_BLOCKS) {
                                e.insertBefore(Items.STONE.getDefaultInstance(), Items.DIRT.getDefaultInstance(), CreativeModeTab.TabVisibility.PARENT_AND_SEARCH_TABS);
                                e.insertAfter(Items.STONE.getDefaultInstance(), Items.GRAVEL.getDefaultInstance(), CreativeModeTab.TabVisibility.PARENT_AND_SEARCH_TABS);
                            }
                        }
                        private void onTags(TagsUpdatedEvent.ServerDataLoad e) {}
                        @SubscribeEvent
                        public void onTick(ServerTickEvent.Post e) {}
                        public static boolean isOreOrStorage(BlockState state) {
                            return state.is(Tags.Blocks.ORES) || state.is(Tags.Blocks.STORAGE_BLOCKS);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRefusals = runPipeline(posProj, write = true).flatMap { it.refusals }
        assertTrue(posRefusals.isEmpty(), "Expected zero refusals, got: $posRefusals")
        val cfgMigrated = posProj.resolve("src/main/java/com/synth/m6/DemoConfig.java").readText()
        val modMigrated = posProj.resolve("src/main/java/com/synth/m6/M6DemoMod.java").readText()
        assertFalse(cfgMigrated.contains("net.neoforged."))
        assertFalse(modMigrated.contains("net.neoforged."))
        assertTrue(cfgMigrated.contains("com.synth.m6.modporter_fabric.ModporterFabricConfig.ModConfigSpec.Builder"))
        assertTrue(cfgMigrated.contains("com.synth.m6.modporter_fabric.ModporterFabricConfig.ModConfigSpec.ConfigValue<List<? extends String>>"))
        assertTrue(modMigrated.contains("com.synth.m6.modporter_fabric.ModporterFabricConfig.ModConfig.Type.COMMON"))
        assertTrue(modMigrated.contains("ConventionalBlockTags.ORES"))
        assertTrue(modMigrated.contains("ConventionalBlockTags.STORAGE_BLOCKS"))
        assertTrue(modMigrated.contains("import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;"))
        assertTrue(modMigrated.contains("ModporterFabricEvents.TagsUpdatedServerDataLoadEvent"))
        assertTrue(modMigrated.contains("ModporterFabricEvents.ModConfigLoadingEvent"))
        assertTrue(modMigrated.contains("ModporterFabricEvents.ModConfigReloadingEvent"))
        assertFalse(modMigrated.contains("@SubscribeEvent"))
        val cfgBridge = posProj.resolve("src/main/java/com/synth/m6/modporter_fabric/ModporterFabricConfig.java").readText()
        assertTrue(cfgBridge.contains("defineListAllowEmpty"))
        assertTrue(cfgBridge.contains("FabricLoader.getInstance().getConfigDir()"))
        val eventsBridge = posProj.resolve("src/main/java/com/synth/m6/modporter_fabric/ModporterFabricEvents.java").readText()
        assertTrue(eventsBridge.contains("CommonLifecycleEvents.TAGS_LOADED"))
        assertTrue(eventsBridge.contains("public void insertBefore(ItemStack existingEntry, ItemStack newEntry"))
        assertTrue(eventsBridge.contains("public void insertAfter(ItemStack existingEntry, ItemStack newEntry"))
        val containerBridge = posProj.resolve("src/main/java/com/synth/m6/modporter_fabric/ModporterFabricModContainer.java").readText()
        assertTrue(containerBridge.contains("public void registerConfig("))
        val bootstrapBridge = posProj.resolve("src/main/java/com/synth/m6/modporter_fabric/ModporterFabricBootstrap.java").readText()
        assertTrue(bootstrapBridge.contains("new ModporterFabricModContainer(MOD_ID, modBus);"))

        // 2. Negative: IConfigScreenFactory / ConfigurationScreen paired with valid ModConfigSpec -> refused atomically!
        val guiRefuseProj = tempDir.resolve("m6-neg-config-screen")
        writeNeoForge2612Project(
            root = guiRefuseProj,
            modId = "cfgscreen",
            javaFiles = mapOf(
                "com/synth/cfg/GuiConfigMod.java" to """
                    package com.synth.cfg;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.config.ModConfig;
                    import net.neoforged.neoforge.client.gui.ConfigurationScreen;
                    import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
                    import net.neoforged.neoforge.common.ModConfigSpec;
                    @Mod("cfgscreen")
                    public class GuiConfigMod {
                        public static final ModConfigSpec SPEC = new ModConfigSpec.Builder().build();
                        public GuiConfigMod(ModContainer c) {
                            c.registerConfig(ModConfig.Type.COMMON, SPEC);
                            c.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val origGuiMod = guiRefuseProj.resolve("src/main/java/com/synth/cfg/GuiConfigMod.java").readText()
        val origGuiBuild = guiRefuseProj.resolve("build.gradle").readText()
        val guiRefusals = runPipeline(guiRefuseProj, write = true).flatMap { it.refusals }
        assertTrue(guiRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("registerExtensionPoint") }, "$guiRefusals")
        assertEquals(origGuiMod, guiRefuseProj.resolve("src/main/java/com/synth/cfg/GuiConfigMod.java").readText())
        assertEquals(origGuiBuild, guiRefuseProj.resolve("build.gradle").readText())
        assertFalse(Files.exists(guiRefuseProj.resolve("src/main/java/com/synth/cfg/modporter_fabric/ModporterFabricConfig.java")))

        // 3. Negative: unmapped NeoForge tag constant -> MISSING_TARGET_SDK + atomic rollback!
        val tagRefuseProj = tempDir.resolve("m6-neg-unmapped-tag")
        writeNeoForge2612Project(
            root = tagRefuseProj,
            modId = "badtag",
            javaFiles = mapOf(
                "com/synth/tag/BadTagMod.java" to """
                    package com.synth.tag;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.Tags;
                    @Mod("badtag")
                    public class BadTagMod {
                        public static boolean check(BlockState s) {
                            return s.is(Tags.Blocks.NEOFORGE_ONLY_NONEXISTENT_TAG);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val origTagMod = tagRefuseProj.resolve("src/main/java/com/synth/tag/BadTagMod.java").readText()
        val tagRefusals = runPipeline(tagRefuseProj, write = true).flatMap { it.refusals }
        assertTrue(tagRefusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && it.reason.contains("NEOFORGE_ONLY_NONEXISTENT_TAG") }, "$tagRefusals")
        assertEquals(origTagMod, tagRefuseProj.resolve("src/main/java/com/synth/tag/BadTagMod.java").readText())

        // 4. Negative: orphaned @SubscribeEvent NOT passed to addListener -> still refused atomically!
        val orphanProj = tempDir.resolve("m6-neg-orphan-sub")
        writeNeoForge2612Project(
            root = orphanProj,
            modId = "orphansub",
            javaFiles = mapOf(
                "com/synth/orphan/OrphanSubMod.java" to """
                    package com.synth.orphan;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.event.tick.ServerTickEvent;
                    @Mod("orphansub")
                    public class OrphanSubMod {
                        @SubscribeEvent
                        public void neverWired(ServerTickEvent.Post e) {}
                    }
                """.trimIndent(),
            ),
        )
        val origOrphan = orphanProj.resolve("src/main/java/com/synth/orphan/OrphanSubMod.java").readText()
        val orphanRefusals = runPipeline(orphanProj, write = true).flatMap { it.refusals }
        assertTrue(orphanRefusals.isNotEmpty(), "Orphaned @SubscribeEvent must be refused")
        assertEquals(origOrphan, orphanProj.resolve("src/main/java/com/synth/orphan/OrphanSubMod.java").readText())

        // 5. Multiline TOML description with JSON \n escapes and zero ${...} placeholders must NOT route fabric.mod.json through Groovy expand
        val multilineProj = tempDir.resolve("m6-pos-multiline-desc")
        writeNeoForge2612Project(
            root = multilineProj,
            modId = "multidesc",
            javaFiles = mapOf(
                "com/synth/md/MultiDescMod.java" to """
                    package com.synth.md;
                    import net.neoforged.fml.common.Mod;
                    @Mod("multidesc")
                    public class MultiDescMod {}
                """.trimIndent(),
            ),
        )
        multilineProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            """
            modLoader = "javafml"
            license = "MIT"
            [[mods]]
            modId = "multidesc"
            version = "1.2.0"
            displayName = "Multi Desc"
            description = '''Line 1
            Line 2 with "quotes"'''
            """.trimIndent() + "\n"
        )
        val mdRefusals = runPipeline(multilineProj, write = true).flatMap { it.refusals }
        assertTrue(mdRefusals.isEmpty(), "Expected zero refusals, got: $mdRefusals")
        val mdFmj = multilineProj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(mdFmj.contains("\\n"), "Multiline description must be JSON-escaped:\n$mdFmj")
        val mdBuild = multilineProj.resolve("build.gradle").readText()
        assertFalse(mdBuild.contains("filesMatching(\"fabric.mod.json\")"), "Resolved JSON with escapes must not be routed through Groovy expand:\n$mdBuild")
        assertFalse(mdBuild.contains("com.electronwill.night-config"), "Mods without NightConfig must not add night-config deps:\n$mdBuild")

        // 6. Direct NeoForge-transitive NightConfig core/toml usage -> auto-declared + JiJ-bundled on Fabric Loom
        val ncProj = tempDir.resolve("m6-pos-nightconfig-jij")
        writeNeoForge2612Project(
            root = ncProj,
            modId = "ncdemo",
            javaFiles = mapOf(
                "com/synth/nc/NcMod.java" to """
                    package com.synth.nc;
                    import com.electronwill.nightconfig.core.Config;
                    import com.electronwill.nightconfig.toml.TomlFormat;
                    import net.neoforged.fml.common.Mod;
                    @Mod("ncdemo")
                    public class NcMod {
                        public static Config empty() { return TomlFormat.newConfig(); }
                    }
                """.trimIndent(),
            ),
        )
        val ncRefusals = runPipeline(ncProj, write = true).flatMap { it.refusals }
        assertTrue(ncRefusals.isEmpty(), "Expected zero refusals, got: $ncRefusals")
        val ncBuild = ncProj.resolve("build.gradle").readText()
        assertTrue(ncBuild.contains("implementation \"com.electronwill.night-config:core:3.8.3\""), ncBuild)
        assertTrue(ncBuild.contains("include \"com.electronwill.night-config:core:3.8.3\""), ncBuild)
        assertTrue(ncBuild.contains("implementation \"com.electronwill.night-config:toml:3.8.3\""), ncBuild)
        assertTrue(ncBuild.contains("include \"com.electronwill.night-config:toml:3.8.3\""), ncBuild)
    }

    private fun clientGetterSdk(): SdkPair {
        val dir = Files.createDirectories(tempDir.resolve("screen-sdk"))
        val screen = "net/minecraft/client/gui/screens/Screen"
        val desc = "Lnet/minecraft/client/Minecraft;"
        val key = "Lcom/mojang/blaze3d/platform/InputConstants\$Key;"
        val source = dir.resolve("neo.jar")
        val target = dir.resolve("fabric.jar")
        writeMinimalSdkJar(source, mapOf(
            "net/minecraft/client/KeyMapping" to Triple("java/lang/Object", emptyList(), listOf(Triple(1, "getKey", "()$key"))),
            screen to Triple("java/lang/Object", emptyList(), listOf(Triple(1, "getMinecraft", "()$desc"))),
        ))
        writeMinimalSdkJar(target, mapOf(
            "net/fabricmc/fabric/api/client/keymapping/v1/KeyMappingHelper" to Triple(
                "java/lang/Object", emptyList(), listOf(Triple(9, "getBoundKeyOf", "(Lnet/minecraft/client/KeyMapping;)$key")),
            ),
            screen to Triple("java/lang/Object", listOf(Triple(4, "minecraft", desc)), emptyList()),
        ))
        fun sha(p: Path) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
        val lock = dir.resolve("sdk-lock.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "neoforge-26.1.2-to-fabric-26.1.2",
              "source": { "path": "neo.jar", "sha256": "${sha(source)}" },
              "target": { "path": "fabric.jar", "sha256": "${sha(target)}" },
              "sourceClasspath": [], "targetClasspath": []
            }
            """.trimIndent()
        )
        val route = MigrationRoutes.get("neoforge-26.1.2-to-fabric-26.1.2")!!
        val ctx = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target), allowExperimental = true)
        return SdkPair.resolve(lock, ctx)!!
    }

    @Test
    fun `screen access without a pinned SDK refuses before writing`() {
        val proj = tempDir.resolve("screen-no-sdk")
        val path = "com/synth/nosdk/NoSdk.java"
        val source = """
            package com.synth.nosdk;
            import net.minecraft.client.gui.screens.Screen;
            import net.neoforged.fml.common.Mod;
            @Mod("nosdk")
            public class NoSdk {
                Object read(Screen s) { return s.getMinecraft(); }
                Object current(net.minecraft.client.KeyMapping mapping) { return mapping.getKey(); }
            }
        """.trimIndent()
        writeNeoForge2612Project(root = proj, modId = "nosdk", javaFiles = mapOf(path to source))
        val refusals = runPipeline(proj).flatMap { it.refusals }
        assertTrue(refusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && "getMinecraft" in it.reason }, "$refusals")
        assertTrue(refusals.any { it.reason.startsWith("[MISSING_TARGET_SDK]") && "KeyMapping.getKey" in it.reason }, "$refusals")
        assertEquals(source, proj.resolve("src/main/java/$path").readText())
        assertFalse(proj.resolve("src/main/resources/fabric.mod.json").exists())
    }

    @Test
    fun `supports M7 lossless rules (EntityInteract, BreakBlockEvent, Screen getMinecraft AW, ServerLifecycleHooks, server-safe client guards) and refuses unsafe variants atomically`() {
        // 1. Positive: EntityInteract + EntityInteractSpecific + BreakBlockEvent + Screen.getMinecraft() AW + ServerLifecycleHooks.getCurrentServer() + server-safe client-event guards
        val posProj = tempDir.resolve("m7-pos-rules")
        writeNeoForge2612Project(
            root = posProj,
            modId = "m7demo",
            javaFiles = mapOf(
                "com/synth/m7/M7Mod.java" to """
                    package com.synth.m7;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.server.MinecraftServer;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
                    import net.neoforged.neoforge.client.event.ClientTickEvent;
                    import net.neoforged.neoforge.client.event.ScreenEvent;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.server.ServerLifecycleHooks;

                    @Mod("m7demo")
                    public class M7Mod {
                        public M7Mod(IEventBus modBus) {
                            modBus.addListener(this::onClientSetup);
                            NeoForge.EVENT_BUS.register(new ClientOnlyHandler());
                        }
                        private void onClientSetup(FMLClientSetupEvent event) {
                            NeoForge.EVENT_BUS.addListener(this::onScreenInit);
                        }
                        private void onScreenInit(ScreenEvent.Init.Post event) {
                            Screen s = event.getScreen();
                            Object mc = s.getMinecraft();
                            if (mc != null) { mc.toString(); }
                        }
                        public static Object bound(net.minecraft.client.KeyMapping mapping) {
                            return mapping.getKey();
                        }
                        public static MinecraftServer currentServer() {
                            return ServerLifecycleHooks.getCurrentServer();
                        }
                        static abstract class OwnScreen extends Screen {
                            public net.minecraft.client.Minecraft getMinecraft() { return null; }
                            Object own() { return getMinecraft(); }
                        }
                        public static class CustomNonScreen {
                            public Object getMinecraft() { return null; }
                            public Object getKey() { return null; }
                        }
                        public static Object keepUnrelated(CustomNonScreen h) {
                            return h.getMinecraft() != null ? h.getMinecraft() : h.getKey();
                        }
                    }

                    class ClientOnlyHandler {
                        @SubscribeEvent
                        public void onClientTick(ClientTickEvent.Post event) {}
                    }
                """.trimIndent(),
                "com/synth/m7/M7Events.java" to """
                    package com.synth.m7;
                    import net.minecraft.world.InteractionResult;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
                    import net.neoforged.neoforge.event.level.block.BreakBlockEvent;

                    @EventBusSubscriber(modid = "m7demo")
                    public class M7Events {
                        @SubscribeEvent
                        public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
                            if (event.getTarget() != null) {
                                event.setCancellationResult(InteractionResult.SUCCESS);
                                event.setCanceled(true);
                            }
                        }
                        @SubscribeEvent
                        public static void onEntityInteractSpecific(PlayerInteractEvent.EntityInteractSpecific event) {
                            if (event.getSide().isServer() && event.getLocalPos() != null) {
                                event.setCancellationResult(InteractionResult.SUCCESS);
                                event.setCanceled(true);
                            }
                        }
                        @SubscribeEvent
                        public static void onBreakBlock(BreakBlockEvent event) {
                            if (event.getPlayer() != null && event.getPos() != null) {
                                event.setCanceled(true);
                            }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRefusals = runPipeline(posProj, write = true, sdkPair = clientGetterSdk()).flatMap { it.refusals }
        assertTrue(posRefusals.isEmpty(), "Expected zero refusals for M7 lossless rules, got: $posRefusals")
        val migrated = posProj.resolve("src/main/java/com/synth/m7/M7Mod.java").readText()
        assertFalse(migrated.contains("net.neoforged."), migrated)
        assertTrue(migrated.contains("return getMinecraft();"), migrated)
        assertTrue(migrated.contains("KeyMappingHelper.getBoundKeyOf(mapping)"), migrated)
        assertTrue(migrated.contains("h.getKey()"), migrated)
        assertTrue(migrated.contains("s.minecraft"), "Screen.getMinecraft() must rewrite to Screen.minecraft:\n$migrated")
        assertTrue(migrated.contains("h.getMinecraft()"), "Unrelated CustomNonScreen.getMinecraft() must stay untouched:\n$migrated")
        assertTrue(migrated.contains("ModporterFabricEvents.getCurrentServer()"), migrated)
        val guard = "FabricLoader.getInstance().getEnvironmentType() == net.fabricmc.api.EnvType.CLIENT"
        assertEquals(3, migrated.split(guard).size - 1, migrated)
        assertTrue(migrated.substringAfter(guard).substringAfter(guard).substringBefore("}").contains("new ClientOnlyHandler()"), migrated)
        val awFile = posProj.resolve("src/main/resources/m7demo.accesswidener")
        assertTrue(awFile.exists(), "Screen.minecraft AW file must be emitted")
        assertTrue(
            awFile.readText().contains("accessible field net/minecraft/client/gui/screens/Screen minecraft Lnet/minecraft/client/Minecraft;"),
            awFile.readText(),
        )
        val eventsBridge = posProj.resolve("src/main/java/com/synth/m7/modporter_fabric/ModporterFabricEvents.java").readText()
        val events = posProj.resolve("src/main/java/com/synth/m7/M7Events.java").readText()
        assertTrue(events.contains("!event.getLevel().isClientSide()"), events)
        assertTrue(eventsBridge.contains("UseEntityCallback.EVENT.register"))
        assertTrue(eventsBridge.contains("if (hitResult == null) return InteractionResult.PASS;"))
        assertFalse(eventsBridge.contains("Vec3.ZERO"))
        assertTrue(eventsBridge.contains("PlayerBlockBreakEvents.BEFORE.register"))
        assertTrue(eventsBridge.contains("public static MinecraftServer getCurrentServer()"))
        val bootstrapBridge = posProj.resolve("src/main/java/com/synth/m7/modporter_fabric/ModporterFabricBootstrap.java").readText()
        assertTrue(bootstrapBridge.contains("ModporterFabricEvents.initServerTracking();"))

        // 2. Negative: BreakBlockEvent.setNotifyClient(...) -> NON_LOSSLESS_FEATURE + atomic rollback
        val breakNotifyProj = tempDir.resolve("m7-neg-break-notify")
        writeNeoForge2612Project(
            root = breakNotifyProj,
            modId = "bnmod",
            javaFiles = mapOf(
                "com/synth/bn/BnMod.java" to """
                    package com.synth.bn;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.event.level.block.BreakBlockEvent;
                    @Mod("bnmod")
                    @EventBusSubscriber(modid = "bnmod")
                    public class BnMod {
                        @SubscribeEvent
                        public static void onBreak(BreakBlockEvent event) {
                            event.setNotifyClient(false);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val origBn = breakNotifyProj.resolve("src/main/java/com/synth/bn/BnMod.java").readText()
        val bnRefusals = runPipeline(breakNotifyProj, write = true).flatMap { it.refusals }
        assertTrue(bnRefusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && it.reason.contains("setNotifyClient") }, "$bnRefusals")
        assertEquals(origBn, breakNotifyProj.resolve("src/main/java/com/synth/bn/BnMod.java").readText())
        assertFalse(breakNotifyProj.resolve("src/main/resources/fabric.mod.json").exists())

        // 3. Negative: Unsupported ServerLifecycleHooks internal method (handleExit) -> UNSUPPORTED_LOADER_API + atomic rollback
        val hooksProj = tempDir.resolve("m7-neg-server-hooks")
        writeNeoForge2612Project(
            root = hooksProj,
            modId = "hooksmod",
            javaFiles = mapOf(
                "com/synth/hk/HooksMod.java" to """
                    package com.synth.hk;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.server.ServerLifecycleHooks;
                    @Mod("hooksmod")
                    public class HooksMod {
                        public static void bad() { ServerLifecycleHooks.handleExit(0); }
                    }
                """.trimIndent(),
            ),
        )
        val origHk = hooksProj.resolve("src/main/java/com/synth/hk/HooksMod.java").readText()
        val hkRefusals = runPipeline(hooksProj, write = true).flatMap { it.refusals }
        assertTrue(hkRefusals.any { it.reason.startsWith("[UNSUPPORTED_LOADER_API]") && it.reason.contains("ServerLifecycleHooks.handleExit") }, "$hkRefusals")
        assertEquals(origHk, hooksProj.resolve("src/main/java/com/synth/hk/HooksMod.java").readText())
        assertFalse(hooksProj.resolve("src/main/resources/fabric.mod.json").exists())
    }

    @Test
    fun `jvm classfile parser extracts fields and methods from compiled bytecode`() {
        val bytes = NeoToFabric2612ContractsMarker::class.java.getResourceAsStream(
            "/com/modporter/rules/neoforge2612tofabric2612/NeoToFabric2612MigrationTest\$NeoToFabric2612ContractsMarker.class"
        )!!.use { it.readBytes() }
        val members = NeoToFabric2612SdkContext.parseJvmClassMembers(bytes)
        assertTrue(members.internalName.endsWith("NeoToFabric2612ContractsMarker"))
        assertTrue(("markerField" to "I") in members.fields)
        assertTrue(("markerField" to "I") in members.publicFields)
        assertTrue(("hiddenField" to "I") in members.fields)
        assertFalse(("hiddenField" to "I") in members.publicFields)
        assertTrue(("markerMethod" to "(Ljava/lang/String;)Z") in members.methods)
        assertTrue(("markerMethod" to "(Ljava/lang/String;)Z") in members.publicMethods)
        assertTrue(("hiddenMethod" to "()V") in members.methods)
        assertFalse(("hiddenMethod" to "()V") in members.publicMethods)
    }

    private val neoToml = "src/main/resources/META-INF/neoforge.mods.toml"

    @Test
    fun externalTransformerSentinelSurvivesPreviewAndApply() {
        val sentinel = tempDir.resolve("external.cfg")
        sentinel.writeText("# never retire this file\n")
        val absolute = sentinel.toAbsolutePath().toString().replace('\\', '/')
        val cases = listOf(absolute, "../../../../external.cfg", "C:external.cfg", "C:/external.cfg", "//server/share/input.cfg")
        for ((i, file) in cases.withIndex()) {
            val root = tempDir.resolve("at-$i")
            writeNeoForge2612Project(root, extraDepsToml = "[[accessTransformers]]\nfile = '$file'")
            val original = root.resolve(neoToml).readText()
            for (apply in listOf(false, true)) {
                val refusals = runPipeline(root, write = apply).flatMap { it.refusals }
                assertTrue(refusals.isNotEmpty())
                assertTrue(refusals.none { it.file.isAbsolute || absolute in it.reason })
                assertEquals("# never retire this file\n", sentinel.readText())
                assertEquals(original, root.resolve(neoToml).readText())
                assertFalse(root.resolve("src/main/resources/fabric.mod.json").exists())
            }
        }
    }

    @Test
    fun redirectedSourceMixinAndLinkedTransformerAreRefused() {
        val external = Files.createDirectories(tempDir.resolve("outside"))
        val config = external.resolve("linked.json")
        val body = """{"package":"demo.mixin","mixins":["Outside"]}"""
        config.writeText(body)
        for (i in 0..2) {
            val root = tempDir.resolve("redirect-$i")
            writeNeoForge2612Project(root)
            when (i) {
                0 -> Files.writeString(root.resolve("build.gradle"), "\njava.srcDir '../outside'\n", java.nio.file.StandardOpenOption.APPEND)
                1 -> Files.writeString(root.resolve(neoToml), "\n[[mixins]]\nconfig='../../../../outside/linked.json'\n", java.nio.file.StandardOpenOption.APPEND)
                else -> Files.createSymbolicLink(root.resolve("src/main/resources/META-INF/accesstransformer.cfg"), config)
            }
            for (apply in listOf(false, true)) {
                assertTrue(runPipeline(root, apply).any { it.refusals.isNotEmpty() })
                assertEquals(body, config.readText())
                assertTrue(root.resolve(neoToml).exists())
            }
        }
    }

    private fun checkRollback(phase: String, breakRestore: Boolean = false) {
        val root = Files.createDirectories(tempDir.resolve("rollback"))
        val state = NeoToFabric2612SdkContext().state(root)
        val first = root.resolve("existing.txt")
        val nested = root.resolve("generated/deep/new.txt")
        val retired = listOf(root.resolve("one.cfg"), root.resolve("two.cfg"))
        first.writeText("old")
        state.stageWrite(first, "new")
        state.stageWrite(nested, "generated")
        for (path in retired) {
            path.writeText(path.fileName.toString())
            state.stageDelete(path)
        }
        var hits = 0
        val error = assertThrows(IllegalStateException::class.java) {
            state.commitStagedToDisk { action, _ ->
                if (action == phase && ++hits == 2) throw java.io.IOException("Injected $phase failure")
                if (breakRestore && action == "restore") throw java.io.IOException("Injected rollback failure")
            }
        }
        assertEquals(2, hits)
        assertFalse(root.resolve("generated").exists())
        val recovery = Files.list(root).use { files ->
            files.filter { it.fileName.toString().startsWith(".modporter-recovery-") }.toList()
        }
        if (breakRestore) {
            assertTrue(error.message.orEmpty().contains("Rollback incomplete"))
            assertEquals("old", recovery.single().resolve("original/existing.txt").readText())
            assertEquals("one.cfg", recovery.single().resolve("original/one.cfg").readText())
        } else {
            assertTrue(recovery.isEmpty())
            assertEquals("old", first.readText())
            retired.forEach { assertEquals(it.fileName.toString(), it.readText()) }
        }
    }

    @Test
    fun failedSecondWriteRestoresOriginal() = checkRollback("write")

    @Test
    fun failureAfterFinalMoveRemovesNewFilesAndRestoresOriginal() = checkRollback("published")

    @Test
    fun failedSecondDeleteRestoresRetirementsAndNewDirectories() = checkRollback("delete")

    @Test
    fun rollbackFailureRetainsRecoveryTree() = checkRollback("delete", breakRestore = true)

    @Test
    fun userOwnedDescriptorAndWidenerBlockRetirement() {
        for (name in listOf("demo_neo.accesswidener", "fabric.mod.json")) {
            val root = tempDir.resolve(name)
            writeNeoForge2612Project(root, accessTransformerContent = "# owned input")
            val destination = root.resolve("src/main/resources/$name")
            destination.writeText("hand authored")
            val result = runPipeline(root)
            assertTrue(result.flatMap { it.refusals }.any { it.reason.startsWith("[AMBIGUOUS_TARGET]") })
            assertEquals("hand authored", destination.readText())
            assertTrue(root.resolve(neoToml).exists())
            assertEquals("# owned input", root.resolve("src/main/resources/META-INF/accesstransformer.cfg").readText())
        }
    }

    @Test
    fun datagenCannotRetireServiceReflectionOrNestedTypes() {
        for (case in listOf("provider", "service", "method", "reflection", "nested", "entrypoint")) {
            val root = tempDir.resolve(case)
            val extra = when (case) {
                "provider", "method" -> "public void run() {}"
                "nested" -> "public static class RuntimeType {}"
                else -> ""
            }
            val source = """
                package demo;
                import net.neoforged.bus.api.SubscribeEvent;
                import net.neoforged.neoforge.data.event.GatherDataEvent;
                public class Provider ${if (case == "provider") "implements Runnable" else ""} {
                    @SubscribeEvent public static void gather(GatherDataEvent.Client event) {}
                    $extra
                }
            """.trimIndent()
            val sources = mutableMapOf("demo/Provider.java" to source)
            if (case == "reflection") sources["demo/Caller.java"] =
                """package demo; class Caller { Class<?> find(String n) throws Exception { return Class.forName(n); } }"""
            writeNeoForge2612Project(root, javaFiles = sources)
            val resources = root.resolve("src/main/resources")
            if (case == "provider" || case == "service") {
                Files.createDirectories(resources.resolve("META-INF/services")).resolve("java.lang.Runnable").writeText("demo.Provider\n")
            }
            if (case == "entrypoint") resources.resolve("plugin.json").writeText("""{"main":"demo.Provider"}""")
            val refusals = runPipeline(root).flatMap { it.refusals }
            assertTrue(refusals.any { it.ruleId == NeoToFabric2612RuleIds.BUILD_DATAGEN_CLEANUP }, "$case $refusals")
            assertEquals(source, root.resolve("src/main/java/demo/Provider.java").readText())
        }
    }

    @Test
    fun refusesBothCreativeTabOrderingsIncludingFieldEvaluation() {
        for (method in listOf("withTabsBefore", "withTabsAfter")) {
            val root = tempDir.resolve(method)
            val source = """
                package demo;
                import net.minecraft.world.item.CreativeModeTab;
                import net.minecraft.world.item.CreativeModeTabs;
                class Tabs {
                    void build(Tabs holder) {
                        CreativeModeTab.builder().$method(${if (method == "withTabsBefore") "CreativeModeTabs.COMBAT" else "holder.key"});
                    }
                    Object key;
                }
            """.trimIndent()
            writeNeoForge2612Project(root, javaFiles = mapOf("demo/Tabs.java" to source))
            val refusals = runPipeline(root).flatMap { it.refusals }
            assertTrue(refusals.any { it.reason.startsWith("[NON_LOSSLESS_FEATURE]") && method in it.reason }, "$refusals")
            assertEquals(source, root.resolve("src/main/java/demo/Tabs.java").readText())
        }
    }

    @Test
    fun optionalDependencyRemovalPreservesNeighborAndRefusesLargeResources() {
        for (large in listOf(false, true)) {
            val root = tempDir.resolve("optional-$large")
            writeNeoForge2612Project(root)
            val build = root.resolve("build.gradle")
            val needed = """implementation("demo:needed:1")"""
            val original = build.readText() + "\ndependencies {\n    compileOnly(\"mezz.jei:jei-26-neoforge-api:1\"); $needed // keep\n}\n"
            build.writeText(original)
            if (large) Files.write(root.resolve("src/main/resources/large.bin"), ByteArray(2 * 1024 * 1024 + 1))
            val refusals = runPipeline(root).flatMap { it.refusals }
            if (large) {
                assertTrue(refusals.any { "mezz.jei" in it.reason })
                assertEquals(original, build.readText())
            } else {
                assertTrue(refusals.isEmpty(), "$refusals")
                assertTrue("$needed // keep" in build.readText())
                assertFalse("mezz.jei" in build.readText())
            }
        }
    }

    @Test
    fun mapsIncompatibleBoundsAndRefusesUnknownTypesOwnersAndSides() {
        for (case in listOf("both", "client", "owner", "unknown", "complex")) {
            val root = tempDir.resolve(case)
            writeNeoForge2612Project(root, extraDepsToml = """
                [[dependencies.${if (case == "owner") "foreign" else "demo_neo"}]]
                modId="badlib"
                type="${if (case == "unknown") "typo" else "incompatible"}"
                side="${if (case == "client") "CLIENT" else "BOTH"}"
                versionRange="${if (case == "complex") "(,2],[4,)" else "[2,3)"}"
            """.trimIndent())
            val refusals = runPipeline(root).flatMap { it.refusals }
            if (case == "both") {
                assertTrue(refusals.isEmpty(), "$refusals")
                val metadata = root.resolve("src/main/resources/fabric.mod.json").readText()
                assertTrue("\"breaks\"" in metadata && "\"badlib\": \">=2 <3\"" in metadata)
            } else {
                assertTrue(refusals.isNotEmpty(), case)
                assertTrue(root.resolve(neoToml).exists())
            }
        }
    }

    @Test
    fun missingMalformedOrInvalidMixinListsBlockMetadataReplacement() {
        val inputs = listOf(null, "{", "{}", """{"package":"bad/package","client":["A"]}""",
            """{"package":"demo","required":"true","mixins":["A"]}""",
            """{"package":"demo","mixins":["A",1]}""", """{"package":"demo","server":"A"}""",
            """{"package":"demo","mixins":["A"],"injectors":{"defaultRequire":3}}""", "invalid-utf8")
        for ((index, body) in inputs.withIndex()) {
            val root = tempDir.resolve("invalid-mixin-$index")
            writeNeoForge2612Project(root, extraDepsToml = "[[mixins]]\nconfig = 'test.json'")
            val config = root.resolve("src/main/resources/test.json")
            if (body == "invalid-utf8") Files.write(config, byteArrayOf(-1)) else body?.let { config.writeText(it) }
            val original = root.resolve(neoToml).readText()
            val refusals = runPipeline(root).flatMap { it.refusals }
            assertTrue(refusals.any { "Mixin" in it.reason }, "$refusals")
            assertEquals(original, root.resolve(neoToml).readText())
            assertFalse(root.resolve("src/main/resources/fabric.mod.json").exists())
        }
    }

    @Test
    fun mixinConfigSupportsDefaultTargetAndResolvedPackageTemplateAndReportsExactErrors() {
        val sdk = mixinSdk()
        val sampleMixinBody = """
            package demo.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(targets = "demo.First")
            public abstract class SampleMixin {
                @Inject(method = "twice()V", at = @At("HEAD"))
                private void onTwice() {}
            }
        """.trimIndent()

        // 1. target = @env(DEFAULT) is provably portable on Fabric SpongeMixin
        val defaultTargetRoot = tempDir.resolve("mixin-default-target")
        writeNeoForge2612Project(
            defaultTargetRoot,
            extraDepsToml = "[[mixins]]\nconfig = 'default-target.mixins.json'",
            javaFiles = mapOf("demo/mixin/SampleMixin.java" to sampleMixinBody),
        )
        defaultTargetRoot.resolve("src/main/resources/default-target.mixins.json").writeText(
            """{"required":true,"package":"demo.mixin","compatibilityLevel":"JAVA_21","refmap":"demo.refmap.json","target":"@env(DEFAULT)","client":["SampleMixin"]}"""
        )
        val okRefusals = runPipeline(defaultTargetRoot, write = true, sdkPair = sdk).flatMap { it.refusals }
        assertTrue(okRefusals.isEmpty(), "$okRefusals")
        val normalized = defaultTargetRoot.resolve("src/main/resources/default-target.mixins.json").readText()
        assertTrue("\"target\": \"@env(DEFAULT)\"" in normalized, normalized)
        assertTrue("\"compatibilityLevel\": \"JAVA_25\"" in normalized, normalized)
        assertFalse("refmap" in normalized, normalized)

        // 2. Non-default target phase is refused with specific target diagnostic (not generic malformed)
        val preinitRoot = tempDir.resolve("mixin-preinit-target")
        writeNeoForge2612Project(preinitRoot, extraDepsToml = "[[mixins]]\nconfig = 'preinit.mixins.json'")
        preinitRoot.resolve("src/main/resources/preinit.mixins.json").writeText(
            """{"required":true,"package":"demo.mixin","target":"@env(PREINIT)","mixins":["SampleMixin"]}"""
        )
        val preinitRefusals = runPipeline(preinitRoot, write = true, sdkPair = sdk).flatMap { it.refusals }
        assertTrue(preinitRefusals.any { "unsupported 'target' value '@env(PREINIT)'" in it.reason }, "$preinitRefusals")
        assertTrue(preinitRoot.resolve(neoToml).exists())

        // 3. Unknown field reports exact field name (not generic malformed)
        val unknownFieldRoot = tempDir.resolve("mixin-unknown-field")
        writeNeoForge2612Project(unknownFieldRoot, extraDepsToml = "[[mixins]]\nconfig = 'unknown.mixins.json'")
        unknownFieldRoot.resolve("src/main/resources/unknown.mixins.json").writeText(
            """{"required":true,"package":"demo.mixin","plugin":"demo.CustomPlugin","mixins":["SampleMixin"]}"""
        )
        val unknownRefusals = runPipeline(unknownFieldRoot, write = true, sdkPair = sdk).flatMap { it.refusals }
        assertTrue(unknownRefusals.any { "unsupported field(s): plugin" in it.reason }, "$unknownRefusals")
        assertTrue(unknownFieldRoot.resolve(neoToml).exists())

        // 4. Templated package resolved from gradle.properties is materialized into src/main/resources
        val tplRoot = tempDir.resolve("mixin-template-resolved")
        writeNeoForge2612Project(
            tplRoot,
            extraDepsToml = "[[mixins]]\nconfig = 'tpl.mixins.json'",
            javaFiles = mapOf("crazywoddman/demo/mixins/SampleMixin.java" to sampleMixinBody.replace("package demo.mixin;", "package crazywoddman.demo.mixins;")),
        )
        Files.writeString(tplRoot.resolve("gradle.properties"), "mod_group=crazywoddman.demo\n", java.nio.file.StandardOpenOption.APPEND)
        val tplDir = Files.createDirectories(tplRoot.resolve("src/main/templates"))
        tplDir.resolve("tpl.mixins.json").writeText(
            """{"required":true,"package":"${'$'}{mod_group}.mixins","compatibilityLevel":"JAVA_25","mixins":["SampleMixin"]}"""
        )
        val tplRefusals = runPipeline(tplRoot, write = true, sdkPair = sdk).flatMap { it.refusals }
        assertTrue(tplRefusals.isEmpty(), "$tplRefusals")
        val materialized = tplRoot.resolve("src/main/resources/tpl.mixins.json")
        assertTrue(materialized.exists(), "Template mixin config must be materialized into src/main/resources")
        assertFalse(tplDir.resolve("tpl.mixins.json").exists(), "Template mixin config must be retired after materialization")
        assertTrue("\"package\": \"crazywoddman.demo.mixins\"" in materialized.readText(), materialized.readText())

        // 5. Unresolved template placeholder in package is refused with specific placeholder diagnostic
        val unresolvedRoot = tempDir.resolve("mixin-template-unresolved")
        writeNeoForge2612Project(unresolvedRoot, extraDepsToml = "[[mixins]]\nconfig = 'unresolved.mixins.json'")
        unresolvedRoot.resolve("src/main/resources/unresolved.mixins.json").writeText(
            """{"required":true,"package":"${'$'}{missing_group}.mixins","mixins":["SampleMixin"]}"""
        )
        val unresolvedRefusals = runPipeline(unresolvedRoot, write = true, sdkPair = sdk).flatMap { it.refusals }
        assertTrue(unresolvedRefusals.any { "unresolved template placeholder in 'package'" in it.reason }, "$unresolvedRefusals")
        assertTrue(unresolvedRoot.resolve(neoToml).exists())
    }

    @Test
    fun configFilenamesRequireSafeLiteralAndBridgeRechecksEverySave() {
        for ((i, name) in listOf("\"../other.toml\"", "\"/root.toml\"", "\"C:drive.toml\"", "dynamic()", "\"safe.toml\"").withIndex()) {
            val root = tempDir.resolve("config-$i")
            val source = """
                package demo;
                import net.neoforged.fml.ModContainer;
                import net.neoforged.fml.common.Mod;
                import net.neoforged.fml.config.ModConfig;
                import net.neoforged.neoforge.common.ModConfigSpec;
                @Mod("demo_neo")
                public class Settings {
                    static final ModConfigSpec SPEC = new ModConfigSpec.Builder().build();
                    String dynamic() { return "name.toml"; }
                    public Settings(ModContainer c) { c.registerConfig(ModConfig.Type.COMMON, SPEC, $name); }
                }
            """.trimIndent()
            writeNeoForge2612Project(root, javaFiles = mapOf("demo/Settings.java" to source))
            val refusals = runPipeline(root).flatMap { it.refusals }
            if (name != "\"safe.toml\"") {
                assertTrue(refusals.any { "safe literal" in it.reason }, "$refusals")
                assertEquals(source, root.resolve("src/main/java/demo/Settings.java").readText())
            } else {
                assertTrue(refusals.isEmpty(), "$refusals")
                val bridge = root.resolve("src/main/java/demo/modporter_fabric/ModporterFabricConfig.java").readText()
                assertTrue(CONFIG_FILE_NAME.pattern in bridge)
                assertTrue("attrs.isSymbolicLink()" in bridge && "dos:attributes" in bridge)
                assertTrue("Files.createTempFile(parent" in bridge && "ATOMIC_MOVE" in bridge)
                assertFalse("resolveSibling" in bridge)
                assertTrue("Path path = checkedPath(cfg.getFileName())" in bridge)
            }
        }
    }

    @Test
    fun configRecoveryKeepsOriginalLinesRootScopeAndSaveFailureOrdering() {
        val root = tempDir.resolve("config-recovery")
        writeNeoForge2612Project(root)
        val sdk = NeoToFabric2612SdkContext()
        val state = sdk.state(root)
        state.basePackage = "demo"
        state.needsConfigBridge = true
        val result = NeoToFabric2612EntrypointAndBridgePass(sdk).analyze(root)
        assertTrue(result.refusals.isEmpty())
        val bridge = state.stagedWrites.entries.single { it.key.fileName.toString() == "ModporterFabricConfig.java" }.value
        assertFalse("regenerating defaults" in bridge)
        assertTrue("new TomlParser().parse(original" in bridge)
        assertTrue("Objects.equals(original, readOriginal(cfg))" in bridge)
        assertTrue("entry == null ||" in bridge && "out.append(line)" in bridge)
        assertTrue("append(line.substring(end))" in bridge)
        val flushRoot = bridge.indexOf("appendMissing(out, missing.remove(table))")
        assertTrue(flushRoot >= 0 && flushRoot < bridge.indexOf("table = keyPath("))
        val save = bridge.substringAfter("public synchronized void save()").substringBefore("private void writeToml")
        assertTrue("writeToml(cfg);" in save && save.indexOf("writeToml(cfg);") < save.indexOf("bus.fireConfigReloading"))
        assertTrue("throw new IllegalStateException(\"Cannot save config\"" in bridge)
    }

    private fun markerClass(owner: String): ByteArray {
        val marker = NeoToFabric2612ContractsMarker::class.java
        val file = marker.getResourceAsStream("/" + marker.name.replace('.', '/') + ".class")!!.use {
            javassist.bytecode.ClassFile(java.io.DataInputStream(it))
        }
        file.setName(owner)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { file.write(it) }
        return output.toByteArray()
    }

    private fun mixinSdk(): SdkPair {
        val dir = Files.createDirectories(tempDir.resolve("mixin-sdk"))
        val source = dir.resolve("neo.jar")
        val target = dir.resolve("fabric.jar")
        writeMinimalSdkJar(source, mapOf("demo/Source" to Triple("java/lang/Object", emptyList(), emptyList())))
        JarOutputStream(Files.newOutputStream(target)).use { output ->
            for (owner in listOf("demo.First", "demo.Second", "net.minecraft.world.entity.player.Player")) {
                output.putNextEntry(JarEntry(owner.replace('.', '/') + ".class"))
                output.write(if (owner == "demo.Second") {
                    buildMinimalClassBytes("demo/Second", "java/lang/Object", emptyList(), emptyList())
                } else markerClass(owner))
                output.closeEntry()
            }
        }
        fun sha(p: Path) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
        val lock = dir.resolve("sdk-lock.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "neoforge-26.1.2-to-fabric-26.1.2",
              "source": { "path": "neo.jar", "sha256": "${sha(source)}" },
              "target": { "path": "fabric.jar", "sha256": "${sha(target)}" },
              "sourceClasspath": [], "targetClasspath": []
            }
            """.trimIndent()
        )
        val route = MigrationRoutes.get("neoforge-26.1.2-to-fabric-26.1.2")!!
        val ctx = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target), allowExperimental = true)
        return SdkPair.resolve(lock, ctx)!!
    }

    @Test
    fun mixinMustProveEveryTargetDescriptorSiteOrdinalAndCount() {
        val sdk = mixinSdk()
        val invoke = """@At(value="INVOKE", target="Ldemo/First;hiddenMethod()V""""
        val cases = listOf(
            Triple("\"demo.First\"", """method="twice()V", at=$invoke), require=2, allow=2""", true),
            Triple("""{"demo.First","demo.Second"}""", """method="twice()V", at=@At("HEAD")""", false),
            Triple("\"demo.First\"", """method="twice(I)V", at=@At("HEAD")""", false),
            Triple("\"demo.First\"", """method="twice*", at=@At("HEAD")""", false),
            Triple("\"demo.First\"", """method="hiddenMethod()V", at=$invoke)""", false),
            Triple("\"demo.First\"", """method="twice()V", at=$invoke, ordinal=2)""", false),
            Triple("\"demo.First\"", """method="twice()V", at=$invoke), allow=1""", false),
            Triple("\"demo.First\"", """method="twice()V", at=$invoke), require=3""", false),
            Triple("\"demo.First\"", """method="twice()V", at=@At("UNKNOWN")""", false),
            Triple("\"demo.Local\"", """method="twice()V", at=@At("HEAD")""", false),
        )
        for ((index, case) in cases.withIndex()) {
            val (targets, args, valid) = case
            val root = tempDir.resolve("mixin-$index")
            val source = """
                package demo;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.Inject;
                import org.spongepowered.asm.mixin.injection.At;
                @Mixin(targets = $targets)
                public abstract class Hook {
                    @Inject($args) private void handle() {}
                }
                class Local {}
            """.trimIndent()
            writeNeoForge2612Project(root, javaFiles = mapOf("demo/Hook.java" to source))
            val result = NeoToFabric2612ValidationPass(NeoToFabric2612SdkContext(sdk)).analyze(root)
            assertEquals(valid, result.refusals.isEmpty(), "$args ${result.refusals}")
        }
    }

    @Test
    fun reportsRedactUnixWindowsAndUncRootsFromEveryDecision() {
        val secrets = listOf("/home/private-a/preview/src/Bad.java", "C:\\Users\\private-b\\test.java", "\\\\private-c\\share\\Bad.java")
        val detail = secrets.joinToString(" ")
        val pass = PassResult(
            "test",
            listOf(Change(Path.of(secrets.first()), 1, detail, detail, detail, Confidence.LOW, "test.rule")),
            errors = listOf(detail), skipped = listOf(detail), notes = listOf(ReportNote("notes", detail)),
            refusals = secrets.map { RuleRefusal("test.rule", Path.of(it), 4, "Failed '$it'") },
            fallbacks = secrets.map { RuleFallback("test.rule", Path.of(it), 5, "Failed '$it'") },
        )
        val result = PipelineResult(listOf(pass), dryRun = true)
        val json = tempDir.resolve("report.json")
        val markdown = tempDir.resolve("report.md")
        ReportGenerator().apply {
            generateRuleReport(result, json)
            generate(result, markdown)
        }
        for (report in listOf(json.readText(), markdown.readText())) {
            assertTrue("test.rule" in report)
            for (secret in listOf("private-a", "private-b", "private-c", "/home/", "C:\\")) assertFalse(secret in report, report)
        }
    }

    internal class NeoToFabric2612ContractsMarker {
        @JvmField
        var markerField: Int = 7
        private var hiddenField: Int = 3
        fun markerMethod(s: String): Boolean = s.isNotEmpty()
        private fun hiddenMethod() { hiddenField++ }
        fun twice() { hiddenMethod(); hiddenMethod() }
    }
}
