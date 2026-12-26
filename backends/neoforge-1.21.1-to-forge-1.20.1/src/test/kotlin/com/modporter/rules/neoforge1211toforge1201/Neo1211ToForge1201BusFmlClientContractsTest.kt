package com.modporter.rules.neoforge1211toforge1201

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Bus, FML, and client synthetic-SDK positive and negative contract suite covering all remaining
 * 184 Wave 17 declarative rule contracts on `neoforge-1.21.1-to-forge-1.20.1` (6 eventbus,
 * 69 FML/loading/util, 55 client core/events/gui/settings, and 54 client models),
 * completing 100% declarative contract coverage across all verified 1:1 rows in `api-types.json`.
 *
 * Keeps all project directories holding synthetic SDK JARs under a process-scoped temp root
 * (never `@TempDir`) so `JarTypeSolver` ZIP handles do not break Windows cleanup.
 */
class Neo1211ToForge1201BusFmlClientContractsTest {

    private val route = MigrationRoute(
        id = "neoforge-1.21.1-to-forge-1.20.1",
        from = "neoforge@1.21.1",
        to = "forge@1.20.1",
        rulePacks = listOf("neoforge1211-forge1201"),
        validationProfile = "forge-1.20.1-backport-strict",
        status = RouteStatus.EXPERIMENTAL,
    )

    private fun context() = MigrationContext(
        route,
        PlatformProfiles.get(PlatformCoordinate("neoforge", "1.21.1")),
        PlatformProfiles.get(PlatformCoordinate("forge", "1.20.1")),
        allowExperimental = true,
    )

    private fun baseBuildFiles(): Map<String, String> = mapOf(
        "gradle.properties" to """
            minecraft_version=1.21.1
            neo_version=21.1.230
            mod_id=w17backport
            mod_version=1.0.0
            mod_group_id=com.example.w17
        """.trimIndent() + "\n",
        "settings.gradle" to "rootProject.name = 'w17backport'\n",
        "build.gradle" to """
            plugins {
                id 'java-library'
                id 'net.neoforged.moddev' version '2.0.140'
            }
            java.toolchain.languageVersion = JavaLanguageVersion.of(21)
            neoForge { version = project.neo_version }
        """.trimIndent() + "\n",
    )

    private fun createSyntheticProject(prefix: String, files: Map<String, String>): Path {
        val project = Files.createTempDirectory(sdkTempRoot, "$prefix-")
        val artifactDir = project.resolve("build/moddev/artifacts").createDirectories()
        Files.copy(syntheticSdkJar, artifactDir.resolve("neoforge-21.1.230-synthetic.jar"))
        for ((rel, text) in baseBuildFiles() + files) {
            val path = project.resolve(rel)
            path.parent.createDirectories()
            path.writeText(text)
        }
        return project
    }

    private fun runPipeline(project: Path): PipelineResult {
        val ctx = context()
        val passes = Neo1211ToForge1201RulePackProvider().create(ctx, PipelineOptions(offline = true))
        return Pipeline(passes, dryRun = false, migrationContext = ctx).run(project)
    }

    @Test
    fun `api-types table binds all 184 Wave 17 bus, FML, and client verifiedInBothSdks contracts`() {
        val (verifiedMap, targetCounts) = loadVerifiedApiTypes()
        assertEquals(184, ALL_WAVE17_PAIRS.size)
        for ((from, to) in ALL_WAVE17_PAIRS) {
            val actual = assertNotNull(verifiedMap[from], "Expected verifiedInBothSdks=true binding for $from")
            assertEquals(to, actual, "Target mismatch in api-types.json for $from")
            assertEquals(1, targetCounts[to], "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 184 Wave 17 bus, FML, and client NeoForge 1_21_1 backport contracts with synthetic SDK`() {
        val groups = listOf(
            "BusContracts" to BUS_PAIRS,
            "FmlContracts" to FML_PAIRS,
            "ClientCoreAndEventsContracts" to CLIENT_CORE_PAIRS,
            "ClientModelContracts" to CLIENT_MODEL_PAIRS,
        )

        val javaFiles = groups.associate { (className, pairs) ->
            "src/main/java/com/example/w17/$className.java" to buildString {
                appendLine("package com.example.w17;")
                appendLine()
                for ((from, _) in pairs) {
                    appendLine("import $from;")
                }
                appendLine()
                appendLine("public class $className {")
                pairs.forEachIndexed { idx, (from, _) ->
                    val simple = from.substringAfterLast('.')
                    appendLine("    public $simple ref$idx;")
                }
                appendLine("}")
            }
        }

        val project = createSyntheticProject("w17-positive", javaFiles)
        val result = runPipeline(project)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))

        for ((className, pairs) in groups) {
            val out = project.resolve("src/main/java/com/example/w17/$className.java").readText()
            pairs.forEachIndexed { idx, (from, to) ->
                assertTrue("import $to;" in out, "Missing rewritten import $to in $className.java")
                assertFalse("import $from;" in out, "Stale import remained $from in $className.java")
                val targetSimple = to.substringAfterLast('.')
                assertTrue(
                    "public $targetSimple ref$idx;" in out || "public $to ref$idx;" in out,
                    "Expected rewritten field type $targetSimple (or $to) for ref$idx in $className.java",
                )
            }
        }
    }

    @Test
    fun `leaves custom same-name classes untouched across Wave 17 bus, FML, and client symbols`() {
        val customNames = listOf(
            "BusBuilderImpl",
            "LogMarkers",
            "CrashReportCallables",
            "FMLModContainer",
            "VersionInfo",
            "SidedThreadGroups",
            "ChunkRenderTypeSet",
            "ComputeFovModifierEvent",
            "ToastAddEvent",
            "UnitTextureAtlasSprite",
            "BakedModelWrapper",
            "MultipartModelData",
            "IUnbakedGeometry",
            "ITextureRenderTypeLookup",
        )

        val files = linkedMapOf<String, String>()
        for (name in customNames) {
            files["src/main/java/com/example/custom/$name.java"] = "package com.example.custom; public class $name {}\n"
        }

        val beforeUnrelated = buildString {
            appendLine("package com.example.use;")
            appendLine()
            for (name in customNames) {
                appendLine("import com.example.custom.$name;")
            }
            appendLine()
            appendLine("public class CustomWave17Symbols {")
            customNames.forEachIndexed { idx, name ->
                appendLine("    public $name local$idx;")
            }
            appendLine("}")
        }
        files["src/main/java/com/example/use/CustomWave17Symbols.java"] = beforeUnrelated

        val project = createSyntheticProject("w17-negative", files)
        val result = runPipeline(project)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))

        val out = project.resolve("src/main/java/com/example/use/CustomWave17Symbols.java").readText()
        assertEquals(beforeUnrelated, out, "Unrelated custom symbols must stay unchanged")
        assertFalse("net.minecraftforge." in out, out)
    }

    companion object {
        private val BUS_PAIRS: List<Pair<String, String>> = listOf(
            "net.neoforged.bus.BusBuilderImpl" to "net.minecraftforge.eventbus.BusBuilderImpl",
            "net.neoforged.bus.EventBus" to "net.minecraftforge.eventbus.EventBus",
            "net.neoforged.bus.EventBusErrorMessage" to "net.minecraftforge.eventbus.EventBusErrorMessage",
            "net.neoforged.bus.ListenerList" to "net.minecraftforge.eventbus.ListenerList",
            "net.neoforged.bus.LockHelper" to "net.minecraftforge.eventbus.LockHelper",
            "net.neoforged.bus.LogMarkers" to "net.minecraftforge.eventbus.LogMarkers",
        )

        private val FML_PAIRS: List<Pair<String, String>> = listOf(
            "net.neoforged.fml.CrashReportCallables" to "net.minecraftforge.fml.CrashReportCallables",
            "net.neoforged.fml.DeferredWorkQueue" to "net.minecraftforge.fml.DeferredWorkQueue",
            "net.neoforged.fml.IBindingsProvider" to "net.minecraftforge.fml.IBindingsProvider",
            "net.neoforged.fml.IExtensionPoint" to "net.minecraftforge.fml.IExtensionPoint",
            "net.neoforged.fml.ISystemReportExtender" to "net.minecraftforge.fml.ISystemReportExtender",
            "net.neoforged.fml.Logging" to "net.minecraftforge.fml.Logging",
            "net.neoforged.fml.ModLoadingException" to "net.minecraftforge.fml.ModLoadingException",
            "net.neoforged.fml.ModWorkManager" to "net.minecraftforge.fml.ModWorkManager",
            "net.neoforged.fml.VersionChecker" to "net.minecraftforge.fml.VersionChecker",
            "net.neoforged.fml.config.ConfigTracker" to "net.minecraftforge.fml.config.ConfigTracker",
            "net.neoforged.fml.event.lifecycle.FMLConstructModEvent" to "net.minecraftforge.fml.event.lifecycle.FMLConstructModEvent",
            "net.neoforged.fml.event.lifecycle.ModLifecycleEvent" to "net.minecraftforge.fml.event.lifecycle.ModLifecycleEvent",
            "net.neoforged.fml.event.lifecycle.ParallelDispatchEvent" to "net.minecraftforge.fml.event.lifecycle.ParallelDispatchEvent",
            "net.neoforged.fml.javafmlmod.AutomaticEventSubscriber" to "net.minecraftforge.fml.javafmlmod.AutomaticEventSubscriber",
            "net.neoforged.fml.javafmlmod.FMLJavaModLanguageProvider" to "net.minecraftforge.fml.javafmlmod.FMLJavaModLanguageProvider",
            "net.neoforged.fml.javafmlmod.FMLModContainer" to "net.minecraftforge.fml.javafmlmod.FMLModContainer",
            "net.neoforged.fml.loading.BackgroundWaiter" to "net.minecraftforge.fml.loading.BackgroundWaiter",
            "net.neoforged.fml.loading.ClasspathLocatorUtils" to "net.minecraftforge.fml.loading.ClasspathLocatorUtils",
            "net.neoforged.fml.loading.ClasspathTransformerDiscoverer" to "net.minecraftforge.fml.loading.ClasspathTransformerDiscoverer",
            "net.neoforged.fml.loading.FMLConfig" to "net.minecraftforge.fml.loading.FMLConfig",
            "net.neoforged.fml.loading.FMLServiceProvider" to "net.minecraftforge.fml.loading.FMLServiceProvider",
            "net.neoforged.fml.loading.FileUtils" to "net.minecraftforge.fml.loading.FileUtils",
            "net.neoforged.fml.loading.ImmediateWindowHandler" to "net.minecraftforge.fml.loading.ImmediateWindowHandler",
            "net.neoforged.fml.loading.JarVersionLookupHandler" to "net.minecraftforge.fml.loading.JarVersionLookupHandler",
            "net.neoforged.fml.loading.LauncherVersion" to "net.minecraftforge.fml.loading.LauncherVersion",
            "net.neoforged.fml.loading.LibraryFinder" to "net.minecraftforge.fml.loading.LibraryFinder",
            "net.neoforged.fml.loading.LoadingModList" to "net.minecraftforge.fml.loading.LoadingModList",
            "net.neoforged.fml.loading.LogMarkers" to "net.minecraftforge.fml.loading.LogMarkers",
            "net.neoforged.fml.loading.MavenCoordinateResolver" to "net.minecraftforge.fml.loading.MavenCoordinateResolver",
            "net.neoforged.fml.loading.ModDirTransformerDiscoverer" to "net.minecraftforge.fml.loading.ModDirTransformerDiscoverer",
            "net.neoforged.fml.loading.ModSorter" to "net.minecraftforge.fml.loading.ModSorter",
            "net.neoforged.fml.loading.StringSubstitutor" to "net.minecraftforge.fml.loading.StringSubstitutor",
            "net.neoforged.fml.loading.StringUtils" to "net.minecraftforge.fml.loading.StringUtils",
            "net.neoforged.fml.loading.TracingPrintStream" to "net.minecraftforge.fml.loading.TracingPrintStream",
            "net.neoforged.fml.loading.UniqueModListBuilder" to "net.minecraftforge.fml.loading.UniqueModListBuilder",
            "net.neoforged.fml.loading.VersionInfo" to "net.minecraftforge.fml.loading.VersionInfo",
            "net.neoforged.fml.loading.VersionSupportMatrix" to "net.minecraftforge.fml.loading.VersionSupportMatrix",
            "net.neoforged.fml.loading.log4j.ForgeHighlight" to "net.minecraftforge.fml.loading.log4j.ForgeHighlight",
            "net.neoforged.fml.loading.log4j.SLF4JFixerLaunchPluginService" to "net.minecraftforge.fml.loading.log4j.SLF4JFixerLaunchPluginService",
            "net.neoforged.fml.loading.moddiscovery.CoreModFile" to "net.minecraftforge.fml.loading.moddiscovery.CoreModFile",
            "net.neoforged.fml.loading.moddiscovery.ModDiscoverer" to "net.minecraftforge.fml.loading.moddiscovery.ModDiscoverer",
            "net.neoforged.fml.loading.moddiscovery.ModFile" to "net.minecraftforge.fml.loading.moddiscovery.ModFile",
            "net.neoforged.fml.loading.moddiscovery.ModFileInfo" to "net.minecraftforge.fml.loading.moddiscovery.ModFileInfo",
            "net.neoforged.fml.loading.moddiscovery.ModFileParser" to "net.minecraftforge.fml.loading.moddiscovery.ModFileParser",
            "net.neoforged.fml.loading.moddiscovery.ModInfo" to "net.minecraftforge.fml.loading.moddiscovery.ModInfo",
            "net.neoforged.fml.loading.moddiscovery.ModJarMetadata" to "net.minecraftforge.fml.loading.moddiscovery.ModJarMetadata",
            "net.neoforged.fml.loading.moddiscovery.ModListHandler" to "net.minecraftforge.fml.loading.moddiscovery.ModListHandler",
            "net.neoforged.fml.loading.moddiscovery.ModValidator" to "net.minecraftforge.fml.loading.moddiscovery.ModValidator",
            "net.neoforged.fml.loading.moddiscovery.NightConfigWrapper" to "net.minecraftforge.fml.loading.moddiscovery.NightConfigWrapper",
            "net.neoforged.fml.loading.progress.Message" to "net.minecraftforge.fml.loading.progress.Message",
            "net.neoforged.fml.loading.progress.ProgressMeter" to "net.minecraftforge.fml.loading.progress.ProgressMeter",
            "net.neoforged.fml.loading.progress.StartupNotificationManager" to "net.minecraftforge.fml.loading.progress.StartupNotificationManager",
            "net.neoforged.fml.loading.targets.ArgumentList" to "net.minecraftforge.fml.loading.targets.ArgumentList",
            "net.neoforged.fml.loading.targets.CommonClientLaunchHandler" to "net.minecraftforge.fml.loading.targets.CommonClientLaunchHandler",
            "net.neoforged.fml.loading.targets.CommonDevLaunchHandler" to "net.minecraftforge.fml.loading.targets.CommonDevLaunchHandler",
            "net.neoforged.fml.loading.targets.CommonLaunchHandler" to "net.minecraftforge.fml.loading.targets.CommonLaunchHandler",
            "net.neoforged.fml.loading.targets.CommonServerLaunchHandler" to "net.minecraftforge.fml.loading.targets.CommonServerLaunchHandler",
            "net.neoforged.fml.loading.targets.CommonUserdevLaunchHandler" to "net.minecraftforge.fml.loading.targets.CommonUserdevLaunchHandler",
            "net.neoforged.fml.loading.toposort.CyclePresentException" to "net.minecraftforge.fml.loading.toposort.CyclePresentException",
            "net.neoforged.fml.loading.toposort.StronglyConnectedComponentDetector" to "net.minecraftforge.fml.loading.toposort.StronglyConnectedComponentDetector",
            "net.neoforged.fml.loading.toposort.TopologicalSort" to "net.minecraftforge.fml.loading.toposort.TopologicalSort",
            "net.neoforged.fml.util.CertificateHelper" to "net.minecraftforge.fml.util.CertificateHelper",
            "net.neoforged.fml.util.EnhancedRuntimeException" to "net.minecraftforge.fml.util.EnhancedRuntimeException",
            "net.neoforged.fml.util.LoaderException" to "net.minecraftforge.fml.util.LoaderException",
            "net.neoforged.fml.util.LoaderExceptionModCrash" to "net.minecraftforge.fml.util.LoaderExceptionModCrash",
            "net.neoforged.fml.util.ObfuscationReflectionHelper" to "net.minecraftforge.fml.util.ObfuscationReflectionHelper",
            "net.neoforged.fml.util.thread.EffectiveSide" to "net.minecraftforge.fml.util.thread.EffectiveSide",
            "net.neoforged.fml.util.thread.SidedThreadGroup" to "net.minecraftforge.fml.util.thread.SidedThreadGroup",
            "net.neoforged.fml.util.thread.SidedThreadGroups" to "net.minecraftforge.fml.util.thread.SidedThreadGroups",
        )

        private val CLIENT_CORE_PAIRS: List<Pair<String, String>> = listOf(
            "net.neoforged.neoforge.client.ChunkRenderTypeSet" to "net.minecraftforge.client.ChunkRenderTypeSet",
            "net.neoforged.neoforge.client.ColorResolverManager" to "net.minecraftforge.client.ColorResolverManager",
            "net.neoforged.neoforge.client.CreativeModeTabSearchRegistry" to "net.minecraftforge.client.CreativeModeTabSearchRegistry",
            "net.neoforged.neoforge.client.DimensionSpecialEffectsManager" to "net.minecraftforge.client.DimensionSpecialEffectsManager",
            "net.neoforged.neoforge.client.EntitySpectatorShaderManager" to "net.minecraftforge.client.EntitySpectatorShaderManager",
            "net.neoforged.neoforge.client.ExtendedServerListData" to "net.minecraftforge.client.ExtendedServerListData",
            "net.neoforged.neoforge.client.FireworkShapeFactoryRegistry" to "net.minecraftforge.client.FireworkShapeFactoryRegistry",
            "net.neoforged.neoforge.client.IArmPoseTransformer" to "net.minecraftforge.client.IArmPoseTransformer",
            "net.neoforged.neoforge.client.ItemDecoratorHandler" to "net.minecraftforge.client.ItemDecoratorHandler",
            "net.neoforged.neoforge.client.NamedRenderTypeManager" to "net.minecraftforge.client.NamedRenderTypeManager",
            "net.neoforged.neoforge.client.PresetEditorManager" to "net.minecraftforge.client.PresetEditorManager",
            "net.neoforged.neoforge.client.RecipeBookManager" to "net.minecraftforge.client.RecipeBookManager",
            "net.neoforged.neoforge.client.StencilManager" to "net.minecraftforge.client.StencilManager",
            "net.neoforged.neoforge.client.event.ClientChatReceivedEvent" to "net.minecraftforge.client.event.ClientChatReceivedEvent",
            "net.neoforged.neoforge.client.event.ClientPlayerChangeGameTypeEvent" to "net.minecraftforge.client.event.ClientPlayerChangeGameTypeEvent",
            "net.neoforged.neoforge.client.event.ComputeFovModifierEvent" to "net.minecraftforge.client.event.ComputeFovModifierEvent",
            "net.neoforged.neoforge.client.event.CustomizeGuiOverlayEvent" to "net.minecraftforge.client.event.CustomizeGuiOverlayEvent",
            "net.neoforged.neoforge.client.event.MovementInputUpdateEvent" to "net.minecraftforge.client.event.MovementInputUpdateEvent",
            "net.neoforged.neoforge.client.event.RecipesUpdatedEvent" to "net.minecraftforge.client.event.RecipesUpdatedEvent",
            "net.neoforged.neoforge.client.event.RegisterClientTooltipComponentFactoriesEvent" to "net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent",
            "net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent" to "net.minecraftforge.client.event.RegisterDimensionSpecialEffectsEvent",
            "net.neoforged.neoforge.client.event.RegisterEntitySpectatorShadersEvent" to "net.minecraftforge.client.event.RegisterEntitySpectatorShadersEvent",
            "net.neoforged.neoforge.client.event.RegisterItemDecorationsEvent" to "net.minecraftforge.client.event.RegisterItemDecorationsEvent",
            "net.neoforged.neoforge.client.event.RegisterNamedRenderTypesEvent" to "net.minecraftforge.client.event.RegisterNamedRenderTypesEvent",
            "net.neoforged.neoforge.client.event.RegisterPresetEditorsEvent" to "net.minecraftforge.client.event.RegisterPresetEditorsEvent",
            "net.neoforged.neoforge.client.event.RegisterRecipeBookCategoriesEvent" to "net.minecraftforge.client.event.RegisterRecipeBookCategoriesEvent",
            "net.neoforged.neoforge.client.event.RegisterShadersEvent" to "net.minecraftforge.client.event.RegisterShadersEvent",
            "net.neoforged.neoforge.client.event.RenderArmEvent" to "net.minecraftforge.client.event.RenderArmEvent",
            "net.neoforged.neoforge.client.event.RenderBlockScreenEffectEvent" to "net.minecraftforge.client.event.RenderBlockScreenEffectEvent",
            "net.neoforged.neoforge.client.event.RenderGuiEvent" to "net.minecraftforge.client.event.RenderGuiEvent",
            "net.neoforged.neoforge.client.event.RenderHandEvent" to "net.minecraftforge.client.event.RenderHandEvent",
            "net.neoforged.neoforge.client.event.RenderHighlightEvent" to "net.minecraftforge.client.event.RenderHighlightEvent",
            "net.neoforged.neoforge.client.event.RenderItemInFrameEvent" to "net.minecraftforge.client.event.RenderItemInFrameEvent",
            "net.neoforged.neoforge.client.event.RenderNameTagEvent" to "net.minecraftforge.client.event.RenderNameTagEvent",
            "net.neoforged.neoforge.client.event.ScreenshotEvent" to "net.minecraftforge.client.event.ScreenshotEvent",
            "net.neoforged.neoforge.client.event.ToastAddEvent" to "net.minecraftforge.client.event.ToastAddEvent",
            "net.neoforged.neoforge.client.event.sound.PlaySoundEvent" to "net.minecraftforge.client.event.sound.PlaySoundEvent",
            "net.neoforged.neoforge.client.event.sound.PlaySoundSourceEvent" to "net.minecraftforge.client.event.sound.PlaySoundSourceEvent",
            "net.neoforged.neoforge.client.event.sound.PlayStreamingSourceEvent" to "net.minecraftforge.client.event.sound.PlayStreamingSourceEvent",
            "net.neoforged.neoforge.client.event.sound.SoundEngineLoadEvent" to "net.minecraftforge.client.event.sound.SoundEngineLoadEvent",
            "net.neoforged.neoforge.client.event.sound.SoundEvent" to "net.minecraftforge.client.event.sound.SoundEvent",
            "net.neoforged.neoforge.client.gui.ClientTooltipComponentManager" to "net.minecraftforge.client.gui.ClientTooltipComponentManager",
            "net.neoforged.neoforge.client.gui.CreativeTabsScreenPage" to "net.minecraftforge.client.gui.CreativeTabsScreenPage",
            "net.neoforged.neoforge.client.gui.LoadingErrorScreen" to "net.minecraftforge.client.gui.LoadingErrorScreen",
            "net.neoforged.neoforge.client.gui.ModListScreen" to "net.minecraftforge.client.gui.ModListScreen",
            "net.neoforged.neoforge.client.gui.ModMismatchDisconnectedScreen" to "net.minecraftforge.client.gui.ModMismatchDisconnectedScreen",
            "net.neoforged.neoforge.client.gui.ScreenUtils" to "net.minecraftforge.client.gui.ScreenUtils",
            "net.neoforged.neoforge.client.gui.widget.ModListWidget" to "net.minecraftforge.client.gui.widget.ModListWidget",
            "net.neoforged.neoforge.client.gui.widget.UnicodeGlyphButton" to "net.minecraftforge.client.gui.widget.UnicodeGlyphButton",
            "net.neoforged.neoforge.client.loading.ClientModLoader" to "net.minecraftforge.client.loading.ClientModLoader",
            "net.neoforged.neoforge.client.loading.NoVizFallback" to "net.minecraftforge.client.loading.NoVizFallback",
            "net.neoforged.neoforge.client.settings.IKeyConflictContext" to "net.minecraftforge.client.settings.IKeyConflictContext",
            "net.neoforged.neoforge.client.settings.KeyMappingLookup" to "net.minecraftforge.client.settings.KeyMappingLookup",
            "net.neoforged.neoforge.client.settings.KeyModifier" to "net.minecraftforge.client.settings.KeyModifier",
            "net.neoforged.neoforge.client.textures.UnitTextureAtlasSprite" to "net.minecraftforge.client.textures.UnitTextureAtlasSprite",
        )

        private val CLIENT_MODEL_PAIRS: List<Pair<String, String>> = listOf(
            "net.neoforged.neoforge.client.model.BakedModelWrapper" to "net.minecraftforge.client.model.BakedModelWrapper",
            "net.neoforged.neoforge.client.model.CompositeModel" to "net.minecraftforge.client.model.CompositeModel",
            "net.neoforged.neoforge.client.model.DynamicFluidContainerModel" to "net.minecraftforge.client.model.DynamicFluidContainerModel",
            "net.neoforged.neoforge.client.model.ElementsModel" to "net.minecraftforge.client.model.ElementsModel",
            "net.neoforged.neoforge.client.model.EmptyModel" to "net.minecraftforge.client.model.EmptyModel",
            "net.neoforged.neoforge.client.model.ExtendedBlockModelDeserializer" to "net.minecraftforge.client.model.ExtendedBlockModelDeserializer",
            "net.neoforged.neoforge.client.model.IDynamicBakedModel" to "net.minecraftforge.client.model.IDynamicBakedModel",
            "net.neoforged.neoforge.client.model.IModelBuilder" to "net.minecraftforge.client.model.IModelBuilder",
            "net.neoforged.neoforge.client.model.IQuadTransformer" to "net.minecraftforge.client.model.IQuadTransformer",
            "net.neoforged.neoforge.client.model.ItemLayerModel" to "net.minecraftforge.client.model.ItemLayerModel",
            "net.neoforged.neoforge.client.model.QuadTransformers" to "net.minecraftforge.client.model.QuadTransformers",
            "net.neoforged.neoforge.client.model.SeparateTransformsModel" to "net.minecraftforge.client.model.SeparateTransformsModel",
            "net.neoforged.neoforge.client.model.SimpleModelState" to "net.minecraftforge.client.model.SimpleModelState",
            "net.neoforged.neoforge.client.model.data.ModelDataManager" to "net.minecraftforge.client.model.data.ModelDataManager",
            "net.neoforged.neoforge.client.model.data.ModelProperty" to "net.minecraftforge.client.model.data.ModelProperty",
            "net.neoforged.neoforge.client.model.data.MultipartModelData" to "net.minecraftforge.client.model.data.MultipartModelData",
            "net.neoforged.neoforge.client.model.generators.BlockModelBuilder" to "net.minecraftforge.client.model.generators.BlockModelBuilder",
            "net.neoforged.neoforge.client.model.generators.ConfiguredModel" to "net.minecraftforge.client.model.generators.ConfiguredModel",
            "net.neoforged.neoforge.client.model.generators.CustomLoaderBuilder" to "net.minecraftforge.client.model.generators.CustomLoaderBuilder",
            "net.neoforged.neoforge.client.model.generators.IGeneratedBlockState" to "net.minecraftforge.client.model.generators.IGeneratedBlockState",
            "net.neoforged.neoforge.client.model.generators.ItemModelBuilder" to "net.minecraftforge.client.model.generators.ItemModelBuilder",
            "net.neoforged.neoforge.client.model.generators.ModelBuilder" to "net.minecraftforge.client.model.generators.ModelBuilder",
            "net.neoforged.neoforge.client.model.generators.ModelFile" to "net.minecraftforge.client.model.generators.ModelFile",
            "net.neoforged.neoforge.client.model.generators.ModelProvider" to "net.minecraftforge.client.model.generators.ModelProvider",
            "net.neoforged.neoforge.client.model.generators.MultiPartBlockStateBuilder" to "net.minecraftforge.client.model.generators.MultiPartBlockStateBuilder",
            "net.neoforged.neoforge.client.model.generators.VariantBlockStateBuilder" to "net.minecraftforge.client.model.generators.VariantBlockStateBuilder",
            "net.neoforged.neoforge.client.model.generators.loaders.CompositeModelBuilder" to "net.minecraftforge.client.model.generators.loaders.CompositeModelBuilder",
            "net.neoforged.neoforge.client.model.generators.loaders.DynamicFluidContainerModelBuilder" to "net.minecraftforge.client.model.generators.loaders.DynamicFluidContainerModelBuilder",
            "net.neoforged.neoforge.client.model.generators.loaders.ItemLayerModelBuilder" to "net.minecraftforge.client.model.generators.loaders.ItemLayerModelBuilder",
            "net.neoforged.neoforge.client.model.generators.loaders.ObjModelBuilder" to "net.minecraftforge.client.model.generators.loaders.ObjModelBuilder",
            "net.neoforged.neoforge.client.model.generators.loaders.SeparateTransformsModelBuilder" to "net.minecraftforge.client.model.generators.loaders.SeparateTransformsModelBuilder",
            "net.neoforged.neoforge.client.model.geometry.BlockGeometryBakingContext" to "net.minecraftforge.client.model.geometry.BlockGeometryBakingContext",
            "net.neoforged.neoforge.client.model.geometry.GeometryLoaderManager" to "net.minecraftforge.client.model.geometry.GeometryLoaderManager",
            "net.neoforged.neoforge.client.model.geometry.IGeometryBakingContext" to "net.minecraftforge.client.model.geometry.IGeometryBakingContext",
            "net.neoforged.neoforge.client.model.geometry.IGeometryLoader" to "net.minecraftforge.client.model.geometry.IGeometryLoader",
            "net.neoforged.neoforge.client.model.geometry.IUnbakedGeometry" to "net.minecraftforge.client.model.geometry.IUnbakedGeometry",
            "net.neoforged.neoforge.client.model.geometry.SimpleUnbakedGeometry" to "net.minecraftforge.client.model.geometry.SimpleUnbakedGeometry",
            "net.neoforged.neoforge.client.model.geometry.StandaloneGeometryBakingContext" to "net.minecraftforge.client.model.geometry.StandaloneGeometryBakingContext",
            "net.neoforged.neoforge.client.model.geometry.UnbakedGeometryHelper" to "net.minecraftforge.client.model.geometry.UnbakedGeometryHelper",
            "net.neoforged.neoforge.client.model.lighting.FlatQuadLighter" to "net.minecraftforge.client.model.lighting.FlatQuadLighter",
            "net.neoforged.neoforge.client.model.lighting.QuadLighter" to "net.minecraftforge.client.model.lighting.QuadLighter",
            "net.neoforged.neoforge.client.model.lighting.SmoothQuadLighter" to "net.minecraftforge.client.model.lighting.SmoothQuadLighter",
            "net.neoforged.neoforge.client.model.obj.ObjLoader" to "net.minecraftforge.client.model.obj.ObjLoader",
            "net.neoforged.neoforge.client.model.obj.ObjMaterialLibrary" to "net.minecraftforge.client.model.obj.ObjMaterialLibrary",
            "net.neoforged.neoforge.client.model.obj.ObjModel" to "net.minecraftforge.client.model.obj.ObjModel",
            "net.neoforged.neoforge.client.model.obj.ObjTokenizer" to "net.minecraftforge.client.model.obj.ObjTokenizer",
            "net.neoforged.neoforge.client.model.pipeline.QuadBakingVertexConsumer" to "net.minecraftforge.client.model.pipeline.QuadBakingVertexConsumer",
            "net.neoforged.neoforge.client.model.pipeline.RemappingVertexPipeline" to "net.minecraftforge.client.model.pipeline.RemappingVertexPipeline",
            "net.neoforged.neoforge.client.model.pipeline.TransformingVertexPipeline" to "net.minecraftforge.client.model.pipeline.TransformingVertexPipeline",
            "net.neoforged.neoforge.client.model.pipeline.VertexConsumerWrapper" to "net.minecraftforge.client.model.pipeline.VertexConsumerWrapper",
            "net.neoforged.neoforge.client.model.renderable.BakedModelRenderable" to "net.minecraftforge.client.model.renderable.BakedModelRenderable",
            "net.neoforged.neoforge.client.model.renderable.CompositeRenderable" to "net.minecraftforge.client.model.renderable.CompositeRenderable",
            "net.neoforged.neoforge.client.model.renderable.IRenderable" to "net.minecraftforge.client.model.renderable.IRenderable",
            "net.neoforged.neoforge.client.model.renderable.ITextureRenderTypeLookup" to "net.minecraftforge.client.model.renderable.ITextureRenderTypeLookup",
        )

        private val ALL_WAVE17_PAIRS: List<Pair<String, String>> =
            BUS_PAIRS + FML_PAIRS + CLIENT_CORE_PAIRS + CLIENT_MODEL_PAIRS

        // JarTypeSolver holds open ZIP file handles until JVM exit on Windows; keep JARs out of @TempDir.
        private val sdkTempRoot: Path = Files.createTempDirectory("modporter-neo1211-forge1201-w17-contracts-").also {
            it.toFile().deleteOnExit()
        }

        private fun loadVerifiedApiTypes(): Pair<Map<String, String>, Map<String, Int>> {
            val stream = requireNotNull(
                Neo1211ToForge1201ApiPass::class.java.getResourceAsStream("/rules/neoforge1211toforge1201/api-types.json"),
            )
            val root = Json.parseToJsonElement(stream.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }).jsonObject
            val types = root.getValue("types").jsonArray
            val verified = linkedMapOf<String, String>()
            val targetCounts = linkedMapOf<String, Int>()
            for (el in types) {
                val obj = el.jsonObject
                val from = obj.getValue("from").jsonPrimitive.content
                val to = obj.getValue("to").jsonPrimitive.content
                targetCounts[to] = (targetCounts[to] ?: 0) + 1
                if (obj.size == 3 && obj["verifiedInBothSdks"]?.jsonPrimitive?.content == "true") {
                    verified[from] = to
                }
            }
            return verified to targetCounts
        }

        private val syntheticSdkJar: Path by lazy {
            val sources = ALL_WAVE17_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            compileStubJar(
                sdkTempRoot.resolve("synthetic-sdk-build"),
                sdkTempRoot.resolve("neoforge-21.1.230-w17-synthetic.jar"),
                sources,
            )
        }

        private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
            val classesDir = srcRoot.resolve("classes").createDirectories()
            val javaFiles = sources.map { (rel, body) ->
                val p = srcRoot.resolve("src/$rel")
                p.parent.createDirectories()
                p.writeText(body)
                p
            }
            val javac = ToolProvider.getSystemJavaCompiler()
            val fm = javac.getStandardFileManager(null, null, null)
            val ok = javac.getTask(
                null,
                fm,
                null,
                listOf("-d", classesDir.toString()),
                null,
                fm.getJavaFileObjectsFromPaths(javaFiles),
            ).call()
            fm.close()
            assertTrue(ok, "Synthetic NeoForge 1.21.1 Wave 17 SDK stub compilation failed for $outJar")
            JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                        jar.write(Files.readAllBytes(cls))
                        jar.closeEntry()
                    }
                }
            }
            return outJar
        }
    }
}
