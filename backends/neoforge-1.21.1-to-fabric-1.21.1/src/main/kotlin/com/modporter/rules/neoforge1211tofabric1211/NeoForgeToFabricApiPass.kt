package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.io.path.isDirectory

/**
 * AST-backed NeoForge 1.21.1 -> Fabric 1.21.1 cross-loader API pass (order 30, runs AFTER Mojang->Yarn mappings).
 *
 * Supported lossless transformations:
 * - `@Mod("modid")` (common, `Dist.CLIENT`, `Dist.DEDICATED_SERVER`) -> `ModInitializer` / `ClientModInitializer` / `DedicatedServerModInitializer`
 * - `DeferredRegister` in `@Mod` or helper classes (including `Holder`/`RegistryEntry` -> `Registry.registerReference` and helper `register(IEventBus)` stripping)
 * - `ModList.get().isLoaded`, `FMLLoader.getDist`, `FMLEnvironment.dist`, `FMLPaths.*`, `Dist.*`, `dist.isClient()`/`isDedicatedServer()`
 * - `SimpleTier` -> vanilla `ToolMaterial` with `Suppliers.memoize`
 * - `Tags.Items.*` / `Tags.Blocks.*` -> verified `c:` convention `TagKey.of(...)`
 * - Self-contained TOML-persisting `ModConfigSpec` / `ModConfig` / `ModConfigEvent` bridge (`ModPorterConfigSpec`)
 * - `@GameTestHolder` -> Fabric `fabric-gametest` entrypoint
 * - Pre-generated build-time datagen exclusion (ONLY when `src/generated/resources` exists with files AND zero runtime references exist)
 * - Event bridges (1-arg and 2-arg `addListener`, `@SubscribeEvent`, `@EventBusSubscriber`) with full signature + body rewrites
 *
 * Explicit refusals (fail closed, zero silent soft-degrades):
 * - Capabilities, Data Attachments, EventPriority / receiveCanceled, custom Event / ICancellableEvent,
 *   Mixins targeting `net.neoforged.*`, unmapped NeoForge events/tags, unsupported NightConfig APIs.
 */
internal class NeoForgeToFabricApiPass(
    private val sdk: NeoForgeToFabricSdkContext,
) : Pass {
    override val name = "NeoForge 1.21.1 -> Fabric 1.21.1 Loader API"
    override val order = 30

    override val registeredRuleIds = setOf(
        "neo2fabric.api.mod-entrypoint",
        "neo2fabric.api.deferred-register",
        "neo2fabric.api.loader-env",
        "neo2fabric.api.event-bridge",
        "neo2fabric.api.player-interact",
        "neo2fabric.api.entity-attributes",
        "neo2fabric.api.spawn-placements",
        "neo2fabric.api.entity-renderers",
        "neo2fabric.api.particle-providers",
        "neo2fabric.api.loot-table",
        "neo2fabric.api.networking",
        "neo2fabric.api.menu-screens",
        "neo2fabric.api.gui-layers",
        "neo2fabric.api.spawn-egg",
        "neo2fabric.api.event-hooks",
        "neo2fabric.api.server-holder",
        "neo2fabric.api.simple-tier",
        "neo2fabric.api.convention-tags",
        "neo2fabric.api.config-bridge",
        "neo2fabric.api.gametest-holder",
        "neo2fabric.api.strip-pregenerated-datagen",
        "neo2fabric.api.refuse-capabilities",
        "neo2fabric.api.refuse-attachments",
        "neo2fabric.api.refuse-eventbus-priority",
        "neo2fabric.api.refuse-custom-event",
        "neo2fabric.api.refuse-neoforge-mixin",
        "neo2fabric.api.refuse-networking",
        "neo2fabric.api.refuse-extended-menu",
        "neo2fabric.api.refuse-unmapped-event",
    )

    private val capabilityTypes = setOf(
        "net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent",
        "net.neoforged.neoforge.capabilities.BlockCapability",
        "net.neoforged.neoforge.capabilities.EntityCapability",
        "net.neoforged.neoforge.capabilities.ItemCapability",
        "net.neoforged.neoforge.items.IItemHandler",
        "net.neoforged.neoforge.items.IItemHandlerModifiable",
        "net.neoforged.neoforge.fluids.capability.IFluidHandler",
        "net.neoforged.neoforge.energy.IEnergyStorage",
    )

    private val attachmentTypes = setOf(
        "net.neoforged.neoforge.attachment.AttachmentType",
        "net.neoforged.neoforge.attachment.AttachmentHolder",
        "net.neoforged.neoforge.attachment.IAttachmentHolder",
    )

    private val datagenBaseClasses = setOf(
        "BlockTagsProvider",
        "BlockTagProvider",
        "ItemTagsProvider",
        "ItemTagProvider",
        "ItemModelProvider",
        "BlockStateProvider",
        "LanguageProvider",
        "DatapackBuiltinEntriesProvider",
        "FluidTagsProvider",
        "FluidTagProvider",
        "EntityTypeTagsProvider",
        "EntityTypeTagProvider",
        "BiomeTagsProvider",
        "BiomeTagProvider",
        "LootTableProvider",
        "EntityLootSubProvider",
        "BlockLootSubProvider",
        "EntityLootTableGenerator",
        "BlockLootTableGenerator",
        "BlockLootTableProvider",
        "EntityLootTableProvider",
        "DataMapProvider",
        "RecipeProvider",
        "BlockModelProvider",
        "SoundDefinitionsProvider",
        "ParticleDescriptionProvider",
        "SpriteSourceProvider",
        "AdvancementProvider",
    )

    private val deferredRegisterMap = mapOf(
        "createItems" to "Registries.ITEM",
        "createBlocks" to "Registries.BLOCK",
        "createDataComponents" to "Registries.DATA_COMPONENT_TYPE",
        "createEntities" to "Registries.ENTITY_TYPE",
    )

    private val registryFieldMap = mapOf(
        "ITEMS" to "Registries.ITEM",
        "ITEM" to "Registries.ITEM",
        "BLOCKS" to "Registries.BLOCK",
        "BLOCK" to "Registries.BLOCK",
        "BLOCK_ENTITY_TYPES" to "Registries.BLOCK_ENTITY_TYPE",
        "BLOCK_ENTITY_TYPE" to "Registries.BLOCK_ENTITY_TYPE",
        "ENTITY_TYPES" to "Registries.ENTITY_TYPE",
        "ENTITY_TYPE" to "Registries.ENTITY_TYPE",
        "SOUND_EVENTS" to "Registries.SOUND_EVENT",
        "SOUND_EVENT" to "Registries.SOUND_EVENT",
        "PARTICLE_TYPES" to "Registries.PARTICLE_TYPE",
        "PARTICLE_TYPE" to "Registries.PARTICLE_TYPE",
        "CREATIVE_MODE_TABS" to "Registries.ITEM_GROUP",
        "CREATIVE_MODE_TAB" to "Registries.ITEM_GROUP",
        "ITEM_GROUPS" to "Registries.ITEM_GROUP",
        "ITEM_GROUP" to "Registries.ITEM_GROUP",
        "MENU_TYPES" to "Registries.SCREEN_HANDLER",
        "MENU" to "Registries.SCREEN_HANDLER",
        "SCREEN_HANDLER" to "Registries.SCREEN_HANDLER",
        "RECIPE_TYPES" to "Registries.RECIPE_TYPE",
        "RECIPE_TYPE" to "Registries.RECIPE_TYPE",
        "RECIPE_SERIALIZERS" to "Registries.RECIPE_SERIALIZER",
        "RECIPE_SERIALIZER" to "Registries.RECIPE_SERIALIZER",
        "MOB_EFFECTS" to "Registries.STATUS_EFFECT",
        "MOB_EFFECT" to "Registries.STATUS_EFFECT",
        "STATUS_EFFECT" to "Registries.STATUS_EFFECT",
        "POTIONS" to "Registries.POTION",
        "POTION" to "Registries.POTION",
        "FLUIDS" to "Registries.FLUID",
        "FLUID" to "Registries.FLUID",
        "ATTRIBUTES" to "Registries.ATTRIBUTE",
        "ATTRIBUTE" to "Registries.ATTRIBUTE",
        "DATA_COMPONENT_TYPES" to "Registries.DATA_COMPONENT_TYPE",
        "DATA_COMPONENT_TYPE" to "Registries.DATA_COMPONENT_TYPE",
        "FEATURES" to "Registries.FEATURE",
        "FEATURE" to "Registries.FEATURE",
        "COMMAND_ARGUMENT_TYPES" to "Registries.COMMAND_ARGUMENT_TYPE",
        "COMMAND_ARGUMENT_TYPE" to "Registries.COMMAND_ARGUMENT_TYPE",
        "CUSTOM_STATS" to "Registries.CUSTOM_STAT",
        "CUSTOM_STAT" to "Registries.CUSTOM_STAT",
        "ENCHANTMENT_EFFECT_COMPONENT_TYPES" to "Registries.ENCHANTMENT_EFFECT_COMPONENT_TYPE",
        "ENCHANTMENT_EFFECT_COMPONENT_TYPE" to "Registries.ENCHANTMENT_EFFECT_COMPONENT_TYPE",
        "ARMOR_MATERIALS" to "Registries.ARMOR_MATERIAL",
        "ARMOR_MATERIAL" to "Registries.ARMOR_MATERIAL",
        "LOOT_FUNCTION_TYPE" to "Registries.LOOT_FUNCTION_TYPE",
        "LOOT_CONDITION_TYPE" to "Registries.LOOT_CONDITION_TYPE",
        "LOOT_POOL_ENTRY_TYPE" to "Registries.LOOT_POOL_ENTRY_TYPE",
        "TRIGGER_TYPE" to "Registries.CRITERION",
        "CRITERION" to "Registries.CRITERION",
        "POINT_OF_INTEREST_TYPE" to "Registries.POINT_OF_INTEREST_TYPE",
        "VILLAGER_PROFESSION" to "Registries.VILLAGER_PROFESSION",
        "MEMORY_MODULE_TYPE" to "Registries.MEMORY_MODULE_TYPE",
        "SENSOR_TYPE" to "Registries.SENSOR_TYPE",
        "ACTIVITY" to "Registries.ACTIVITY",
        "SCHEDULE" to "Registries.SCHEDULE",
        "STRUCTURE_TYPE" to "Registries.STRUCTURE_TYPE",
        "STRUCTURE_PIECE" to "Registries.STRUCTURE_PIECE",
        "STRUCTURE_PLACEMENT" to "Registries.STRUCTURE_PLACEMENT",
        "PLACEMENT_MODIFIER_TYPE" to "Registries.PLACEMENT_MODIFIER_TYPE",
        "PLACEMENT_MODIFIER_TYPES" to "Registries.PLACEMENT_MODIFIER_TYPE",
        "STRUCTURE_PROCESSOR" to "Registries.STRUCTURE_PROCESSOR",
    )

    private val lifecycleEventMap = mapOf(
        "ServerAboutToStartEvent" to ("ServerLifecycleEvents.SERVER_STARTING" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
        "ServerStartingEvent" to ("ServerLifecycleEvents.SERVER_STARTED" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
        "ServerStartedEvent" to ("ServerLifecycleEvents.SERVER_STARTED" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
        "ServerStoppingEvent" to ("ServerLifecycleEvents.SERVER_STOPPING" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
        "ServerStoppedEvent" to ("ServerLifecycleEvents.SERVER_STOPPED" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
    )

    private val tickEventMap = mapOf(
        "ServerTickEvent.Pre" to ("ServerTickEvents.START_SERVER_TICK" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents"),
        "ServerTickEvent.Post" to ("ServerTickEvents.END_SERVER_TICK" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents"),
        "LevelTickEvent.Pre" to ("ServerTickEvents.START_WORLD_TICK" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents"),
        "LevelTickEvent.Post" to ("ServerTickEvents.END_WORLD_TICK" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents"),
        "ClientTickEvent.Pre" to ("ClientTickEvents.START_CLIENT_TICK" to "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents"),
        "ClientTickEvent.Post" to ("ClientTickEvents.END_CLIENT_TICK" to "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents"),
    )

    private val playerConnEventMap = mapOf(
        "PlayerEvent.PlayerLoggedInEvent" to ("ServerPlayConnectionEvents.JOIN" to "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents"),
        "PlayerLoggedInEvent" to ("ServerPlayConnectionEvents.JOIN" to "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents"),
        "PlayerEvent.PlayerLoggedOutEvent" to ("ServerPlayConnectionEvents.DISCONNECT" to "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents"),
        "PlayerLoggedOutEvent" to ("ServerPlayConnectionEvents.DISCONNECT" to "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents"),
    )

    private val clientConnEventMap = mapOf(
        "ClientPlayerNetworkEvent.LoggingIn" to ("ClientPlayConnectionEvents.JOIN" to "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents"),
        "net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingIn" to ("ClientPlayConnectionEvents.JOIN" to "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents"),
        "ClientPlayerNetworkEvent.LoggingOut" to ("ClientPlayConnectionEvents.DISCONNECT" to "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents"),
        "net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut" to ("ClientPlayConnectionEvents.DISCONNECT" to "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents"),
    )

    // Verified NeoForge 1.21.1 c: convention tag prefixes (matching Fabric API fabric-convention-tags-v2)
    private val conventionTagPrefixes = listOf(
        "STORAGE_BLOCKS_" to "storage_blocks/",
        "RAW_MATERIALS_" to "raw_materials/",
        "MUSIC_DISCS_" to "music_discs/",
        "INGOTS_" to "ingots/",
        "GEMS_" to "gems/",
        "NUGGETS_" to "nuggets/",
        "ORES_" to "ores/",
        "DUSTS_" to "dusts/",
        "RODS_" to "rods/",
        "PLATES_" to "plates/",
        "DYES_" to "dyes/",
        "CROPS_" to "crops/",
        "SEEDS_" to "seeds/",
        "FOODS_" to "foods/",
        "TOOLS_" to "tools/",
        "ARMORS_" to "armors/",
        "BUCKETS_" to "buckets/",
        "CHESTS_" to "chests/",
        "GLASS_BLOCKS_" to "glass_blocks/",
        "GLASS_PANES_" to "glass_panes/",
        "FENCES_" to "fences/",
        "FENCE_GATES_" to "fence_gates/",
        "STONES_" to "stones/",
        "COBBLESTONES_" to "cobblestones/",
        "SANDS_" to "sands/",
        "GRAVELS_" to "gravels/",
    )

    private class ParsedUnit(
        val file: Path,
        val cu: CompilationUnit,
        var refused: Boolean = false,
        var deletedDatagen: Boolean = false,
        var guiLayersBound: Boolean = false,
        var changed: Boolean = false,
        val addedImports: MutableSet<String> = linkedSetOf(),
        val migratedNeoImports: MutableSet<String> = linkedSetOf(),
    )

    private data class DeferredRegInfo(
        val registryRef: String,
        val modIdExpr: String,
    )

    private data class ConfigHandlerInfo(
        val classSimple: String,
        val loadingMethods: List<String>,
        val reloadingMethods: List<String>,
    )

    override fun isApplicable(projectDir: Path): Boolean =
        sdk.isMigratedProject(projectDir) || NeoForgeToFabricProjectLayout.isNeoForgeProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@1.21.1" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = NeoForgeToFabricProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        val units = mutableListOf<ParsedUnit>()
        for (javaFile in sdk.effectiveJavaFiles(root, info.allJavaFiles)) {
            val text = sdk.readEffectiveText(root, javaFile) ?: continue
            val res = parser.parse(text)
            if (!res.isSuccessful || res.result.isEmpty) {
                refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, 1,
                    "Cannot check subscriber call sites in an unparseable compilation unit."))
                continue
            }
            val cu = res.result.get()
            units.add(ParsedUnit(javaFile, cu))
        }

        // Inspect pristine units, before constructors, listener registrations or datagen are removed.
        val referencedHandlers = referencedNestedHandlers(units, info)

        // =========================================================================
        // PHASE 0: Pre-generated build-time datagen exclusion (strictly guarded!)
        // ONLY when src/generated/resources exists with files AND zero non-datagen
        // runtime classes reference the datagen class.
        // =========================================================================
        val genResDir = root.resolve("src/generated/resources")
        val mainAssetsDir = root.resolve("src/main/resources/assets")
        val mainDataDir = root.resolve("src/main/resources/data")
        fun dirHasNonCacheFiles(dir: Path): Boolean =
            dir.isDirectory() && Files.walk(dir).use { s ->
                s.anyMatch { Files.isRegularFile(it) && !it.toString().contains(".cache") }
            }
        val hasPreGeneratedResources = dirHasNonCacheFiles(genResDir) ||
            dirHasNonCacheFiles(mainAssetsDir) ||
            dirHasNonCacheFiles(mainDataDir)
        if (hasPreGeneratedResources) {
            val datagenCandidates = units.filter { isBuildTimeOnlyDatagenUnit(it.cu) }
            val nonDatagenUnits = units.filter { it !in datagenCandidates }

            // First strip GatherDataEvent methods and modEventBus.addListener(this::gatherData) calls on hybrid runtime classes
            for (rt in nonDatagenUnits) {
                var strippedGather = false
                for (td in rt.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val strippedGatherNames = mutableSetOf<String>()
                    for (m in td.methods.toList()) {
                        val isGather = m.parameters.singleOrNull()?.typeAsString == "GatherDataEvent"
                        if (isGather) {
                            val line = m.begin.map { it.line }.orElse(1)
                            strippedGatherNames.add(m.nameAsString)
                            m.remove()
                            strippedGather = true
                            rt.changed = true
                            rt.migratedNeoImports.add("net.neoforged.neoforge.data.event.GatherDataEvent")
                            rt.migratedNeoImports.add("net.neoforged.neoforge.common.data.ExistingFileHelper")
                            changes.add(
                                Change(
                                    rt.file,
                                    line,
                                    "Strip build-time GatherDataEvent method '${m.nameAsString}' (pre-generated src/generated/resources present)",
                                    "GatherDataEvent ${m.nameAsString}",
                                    "(stripped build-time datagen method)",
                                    Confidence.HIGH,
                                    "neo2fabric.api.strip-pregenerated-datagen",
                                )
                            )
                            accepted.add("neo2fabric.api.strip-pregenerated-datagen")
                        }
                    }
                    if (strippedGatherNames.isNotEmpty()) {
                        for (es in td.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
                            val mc = es.expression as? MethodCallExpr ?: continue
                            if (mc.nameAsString != "addListener" || mc.arguments.size != 1) continue
                            val arg = mc.arguments[0]
                            val matchesGather = (arg is MethodReferenceExpr && arg.identifier in strippedGatherNames) ||
                                (arg is LambdaExpr && arg.parameters.singleOrNull()?.typeAsString == "GatherDataEvent")
                            if (matchesGather) {
                                val line = es.begin.map { it.line }.orElse(1)
                                es.remove()
                                rt.changed = true
                                changes.add(
                                    Change(
                                        rt.file,
                                        line,
                                        "Strip build-time GatherDataEvent listener registration (pre-generated src/generated/resources present)",
                                        mc.toString(),
                                        "(stripped build-time datagen listener)",
                                        Confidence.HIGH,
                                        "neo2fabric.api.strip-pregenerated-datagen",
                                    )
                                )
                                accepted.add("neo2fabric.api.strip-pregenerated-datagen")
                            }
                        }
                    }
                }
                if (strippedGather) {
                    rt.cu.imports.removeIf { imp ->
                        imp.nameAsString in setOf(
                            "net.minecraft.data.DataGenerator",
                            "net.minecraft.data.DataOutput",
                            "net.minecraft.data.PackOutput",
                        ) && !rt.cu.toString().substringAfter("class ").contains(imp.nameAsString.substringAfterLast('.'))
                    }
                }
            }

            if (datagenCandidates.isNotEmpty()) {
                val nonDatagenBodyText = nonDatagenUnits.joinToString("\n") { u -> u.cu.types.joinToString("\n") { it.toString() } }
                val deletedDatagenFqns = mutableSetOf<String>()
                for (dg in datagenCandidates) {
                    val primaryName = dg.cu.primaryTypeName.orElse(null)
                        ?: dg.cu.types.firstOrNull()?.nameAsString
                        ?: continue
                    val referencedAtRuntime = Regex("""\b${Regex.escape(primaryName)}\b""").containsMatchIn(nonDatagenBodyText)
                    if (!referencedAtRuntime) {
                        dg.deletedDatagen = true
                        val dgPkg = dg.cu.packageDeclaration.map { it.nameAsString }.orElse("")
                        deletedDatagenFqns.add(if (dgPkg.isEmpty()) primaryName else "$dgPkg.$primaryName")
                        changes.add(
                            Change(
                                dg.file,
                                1,
                                "Exclude unreferenced build-time NeoForge datagen class (pre-generated src/generated/resources present)",
                                info.relativeUnix(dg.file),
                                "(excluded build-time datagen)",
                                Confidence.HIGH,
                                "neo2fabric.api.strip-pregenerated-datagen",
                            )
                        )
                        accepted.add("neo2fabric.api.strip-pregenerated-datagen")
                        sdk.stageDelete(root, dg.file)
                    } else if (!Regex("""\bnew\s+${Regex.escape(primaryName)}\b""").containsMatchIn(nonDatagenBodyText)) {
                        // Hybrid tag/constants provider referenced ONLY for static constants (e.g. BlockTags.IGNORE):
                        // strip datagen superclass, constructors, and @Override methods while keeping static constants!
                        val stripped = stripDatagenInheritanceKeepConstants(dg)
                        if (stripped) {
                            changes.add(
                                Change(
                                    dg.file,
                                    1,
                                    "Strip build-time datagen superclass/methods from '$primaryName' while preserving runtime static constants",
                                    info.relativeUnix(dg.file),
                                    "$primaryName (runtime constants only)",
                                    Confidence.HIGH,
                                    "neo2fabric.api.strip-pregenerated-datagen",
                                )
                            )
                            accepted.add("neo2fabric.api.strip-pregenerated-datagen")
                        }
                    }
                }
                if (deletedDatagenFqns.isNotEmpty()) {
                    for (rt in nonDatagenUnits) {
                        if (rt.cu.imports.removeIf { imp -> imp.nameAsString in deletedDatagenFqns }) {
                            rt.changed = true
                        }
                    }
                }
            }
        }

        val activeUnits = units.filter { !it.deletedDatagen }

        // Check explicit refusals on all remaining runtime units
        for (u in activeUnits) {
            if (checkExplicitRefusals(u.cu, u.file, refusals)) {
                u.refused = true
            }
        }

        val origProps = sdk.cachedProperties(root) ?: info.properties
        val hadToml = sdk.hadSourceModsTomlFile(root) || info.modsToml != null
        val defaultModId = if (hadToml) {
            (sdk.cachedModsToml(root) ?: info.parsedToml)?.mods?.firstOrNull()?.modId
                ?.takeIf { it.isNotBlank() && !it.contains("\${") }
        } else {
            info.primaryModId ?: origProps["mod_id"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
        }
        if (defaultModId.isNullOrBlank()) {
            val msg = if (hadToml) {
                "[MALFORMED_SOURCE_METADATA] Present META-INF/neoforge.mods.toml has no valid [[mods]] modId entry; refusing to fall back to gradle.properties."
            } else {
                "[MISSING_SOURCE_METADATA] Missing explicit modId in neoforge.mods.toml and gradle.properties; refusing to guess a default mod id."
            }
            refusals.add(
                RuleRefusal(
                    "neo2fabric.api.mod-entrypoint",
                    info.modsToml ?: root,
                    1,
                    msg
                )
            )
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
        }
        val defaultModIdExpr = "\"$defaultModId\""

        // =========================================================================
        // PHASE 0.5: Detect ModConfigSpec usage -> generate self-contained TOML bridge
        // =========================================================================
        val usesConfigSpec = activeUnits.any { u ->
            !u.refused && u.cu.imports.any {
                it.nameAsString == "net.neoforged.neoforge.common.ModConfigSpec" ||
                    it.nameAsString.startsWith("net.neoforged.neoforge.common.ModConfigSpec.")
            }
        }
        val usesUnsupportedNightConfig = activeUnits.any { u ->
            !u.refused && u.cu.imports.any { it.nameAsString.startsWith("com.electronwill.nightconfig.") }
        }
        val configBridgePkg: String? = if (usesConfigSpec && !usesUnsupportedNightConfig) {
            val modPkg = activeUnits.firstNotNullOfOrNull { u ->
                if (!u.refused && u.cu.findAll(ClassOrInterfaceDeclaration::class.java).any { td -> td.annotations.any { it.nameAsString == "Mod" } }) {
                    u.cu.packageDeclaration.map { it.nameAsString }.orElse("")
                } else null
            } ?: activeUnits.firstOrNull { !it.refused }?.cu?.packageDeclaration?.map { it.nameAsString }?.orElse("") ?: ""
            val genPath = NeoForgeToFabricConfigBridgeGenerator.targetPath(info.primaryJavaRoot, modPkg)
            sdk.stageWrite(root, genPath, NeoForgeToFabricConfigBridgeGenerator.renderJava(modPkg))
            changes.add(
                Change(
                    genPath,
                    1,
                    "Generate self-contained TOML-persisting ModPorterConfigSpec bridge",
                    "net.neoforged.neoforge.common.ModConfigSpec",
                    if (modPkg.isEmpty()) "ModPorterConfigSpec" else "$modPkg.ModPorterConfigSpec",
                    Confidence.HIGH,
                    "neo2fabric.api.config-bridge",
                )
            )
            accepted.add("neo2fabric.api.config-bridge")
            modPkg
        } else null

        val configBridgeFqn = configBridgePkg?.let { if (it.isEmpty()) "ModPorterConfigSpec" else "$it.ModPorterConfigSpec" }

        // PHASE 0.6: Detect ServerLifecycleHooks.getCurrentServer() or PacketDistributor.sendToAllPlayers() -> generate ModPorterServerHolder
        val usesPacketDistributor = activeUnits.any { u ->
            !u.refused && (
                u.cu.imports.any { it.nameAsString == "net.neoforged.neoforge.network.PacketDistributor" } ||
                    u.cu.findAll(MethodCallExpr::class.java).any { mc ->
                        mc.scope.map { it.toString() }.orElse("") == "net.neoforged.neoforge.network.PacketDistributor"
                    }
                )
        }
        val usesSendToAllPlayers = usesPacketDistributor && activeUnits.any { u ->
            !u.refused && u.cu.findAll(MethodCallExpr::class.java).any { mc ->
                val sc = mc.scope.map { it.toString() }.orElse("")
                (sc == "PacketDistributor" || sc == "net.neoforged.neoforge.network.PacketDistributor") && mc.nameAsString == "sendToAllPlayers"
            }
        }
        val usesServerLifecycleHooks = usesSendToAllPlayers || activeUnits.any { u ->
            !u.refused && u.cu.imports.any { it.nameAsString == "net.neoforged.neoforge.server.ServerLifecycleHooks" }
        }
        val serverHolderFqn: String? = if (usesServerLifecycleHooks) {
            val holderPkg = activeUnits.firstNotNullOfOrNull { u ->
                if (!u.refused && u.cu.findAll(ClassOrInterfaceDeclaration::class.java).any { td -> td.annotations.any { it.nameAsString == "Mod" } }) {
                    u.cu.packageDeclaration.map { it.nameAsString }.orElse("")
                } else null
            } ?: activeUnits.firstOrNull { !it.refused }?.cu?.packageDeclaration?.map { it.nameAsString }?.orElse("") ?: ""
            val holderFqn = if (holderPkg.isEmpty()) "ModPorterServerHolder" else "$holderPkg.ModPorterServerHolder"
            val holderPath = info.primaryJavaRoot.resolve((if (holderPkg.isEmpty()) "" else "${holderPkg.replace('.', '/')}/") + "ModPorterServerHolder.java")
            val pkgLine = if (holderPkg.isEmpty()) "" else "package $holderPkg;\n\n"
            sdk.stageWrite(
                root,
                holderPath,
                """${pkgLine}import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;

public final class ModPorterServerHolder implements ModInitializer {
    private static volatile MinecraftServer currentServer;

    public static MinecraftServer getCurrentServer() {
        return currentServer;
    }

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> currentServer = server);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            if (currentServer == server) currentServer = null;
        });
    }
}
""",
            )
            sdk.addMainEntrypoint(root, holderFqn)
            changes.add(Change(holderPath, 1, "Generate ModPorterServerHolder for ServerLifecycleHooks.getCurrentServer()", "ServerLifecycleHooks", holderFqn, Confidence.HIGH, "neo2fabric.api.server-holder"))
            accepted.add("neo2fabric.api.server-holder")
            holderFqn
        } else null

        // PHASE 0.7: Detect NeoForge Play networking -> generate side-safe ModPorterPayloadContext / ModPorterClientNetworking / ModPorterPacketDistributor
        val networkingImports = setOf(
            "net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent",
            "net.neoforged.neoforge.network.registration.PayloadRegistrar",
            "net.neoforged.neoforge.network.handling.IPayloadContext",
            "net.neoforged.neoforge.network.handling.IPayloadHandler",
            "net.neoforged.neoforge.network.PacketDistributor",
        )
        val usesNetworking = usesPacketDistributor || activeUnits.any { u ->
            !u.refused && (
                u.cu.imports.any { it.nameAsString in networkingImports } ||
                    u.cu.findAll(ClassOrInterfaceType::class.java).any { it.asString() in networkingImports }
                )
        }
        val netBridgePkg: String? = if (usesNetworking) {
            val netPkg = activeUnits.firstNotNullOfOrNull { u ->
                if (!u.refused && u.cu.findAll(ClassOrInterfaceDeclaration::class.java).any { td -> td.annotations.any { it.nameAsString == "Mod" } }) {
                    u.cu.packageDeclaration.map { it.nameAsString }.orElse("")
                } else null
            } ?: activeUnits.firstOrNull { !it.refused }?.cu?.packageDeclaration?.map { it.nameAsString }?.orElse("") ?: ""
            val ctxPath = NeoForgeToFabricNetworkingBridgeGenerator.payloadContextPath(info.primaryJavaRoot, netPkg)
            sdk.stageWrite(root, ctxPath, NeoForgeToFabricNetworkingBridgeGenerator.renderPayloadContext(netPkg))
            val clientNetPath = NeoForgeToFabricNetworkingBridgeGenerator.clientNetworkingPath(info.primaryJavaRoot, netPkg)
            sdk.stageWrite(root, clientNetPath, NeoForgeToFabricNetworkingBridgeGenerator.renderClientNetworking(netPkg))
            if (usesPacketDistributor) {
                val distPath = NeoForgeToFabricNetworkingBridgeGenerator.packetDistributorPath(info.primaryJavaRoot, netPkg)
                sdk.stageWrite(root, distPath, NeoForgeToFabricNetworkingBridgeGenerator.renderPacketDistributor(netPkg, serverHolderFqn != null))
            }
            val ctxFqn = if (netPkg.isEmpty()) "ModPorterPayloadContext" else "$netPkg.ModPorterPayloadContext"
            changes.add(Change(ctxPath, 1, "Generate side-safe Fabric Play networking bridge (ModPorterPayloadContext/ModPorterClientNetworking)", "net.neoforged.neoforge.network.*", ctxFqn, Confidence.HIGH, "neo2fabric.api.networking"))
            accepted.add("neo2fabric.api.networking")
            netPkg
        } else null
        val netBridgeFqn = netBridgePkg?.let { if (it.isEmpty()) "ModPorterPayloadContext" else "$it.ModPorterPayloadContext" }
        val packetDistFqn = netBridgePkg?.let { if (it.isEmpty()) "ModPorterPacketDistributor" else "$it.ModPorterPacketDistributor" }

        // Collect ModConfigEvent listener methods on all non-refused classes BEFORE Phase B
        val configHandlersByClass = linkedMapOf<String, ConfigHandlerInfo>()
        val configHandlersByOwner = IdentityHashMap<ClassOrInterfaceDeclaration, ConfigHandlerInfo>()
        if (configBridgeFqn != null) {
            for (u in activeUnits) {
                if (u.refused) continue
                for (td in u.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val loading = mutableListOf<String>()
                    val reloading = mutableListOf<String>()
                    for (m in td.methods) {
                        val sub = m.annotations.firstOrNull { it.nameAsString == "SubscribeEvent" } ?: continue
                        val pType = m.parameters.singleOrNull()?.typeAsString ?: continue
                        when (pType) {
                            "ModConfigEvent.Loading", "ModConfigEvent" -> {
                                loading.add(m.nameAsString)
                                sub.remove()
                                u.migratedNeoImports.add("net.neoforged.bus.api.SubscribeEvent")
                                u.changed = true
                            }
                            "ModConfigEvent.Reloading" -> {
                                reloading.add(m.nameAsString)
                                sub.remove()
                                u.migratedNeoImports.add("net.neoforged.bus.api.SubscribeEvent")
                                u.changed = true
                            }
                        }
                    }
                    if (loading.isNotEmpty() || reloading.isNotEmpty()) {
                        val listeners = ConfigHandlerInfo(td.nameAsString, loading, reloading)
                        configHandlersByClass[td.nameAsString] = listeners
                        configHandlersByOwner[td] = listeners
                    }
                }
            }
        }

        // =========================================================================
        // PHASE A: Convert DeferredRegister in ALL classes (@Mod + helper classes)
        // =========================================================================
        val convertedRegisterClasses = linkedMapOf<Pair<String, String>, DeferredRegInfo>()
        val convertedHelperClassesWithRegister = linkedSetOf<String>()
        val convertedBusHelpers = linkedSetOf<Pair<String, String>>()
        val convertedHoldersByClass = linkedMapOf<String, MutableSet<String>>()
        val convertedHoldersByFqn = linkedMapOf<String, MutableSet<String>>()

        for (u in activeUnits) {
            if (u.refused) continue
            val pkgName = u.cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val hasDeferredImport = u.cu.imports.any { it.nameAsString.startsWith("net.neoforged.neoforge.registries.Deferred") }
            for (td in u.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val hasDeferredField = td.fields.any { it.elementType.asString().startsWith("DeferredRegister") }
                if (!hasDeferredImport && !hasDeferredField) continue
                val isModClass = td.annotations.any { it.nameAsString == "Mod" }
                val res = convertDeferredRegistersInClass(
                    td = td,
                    defaultModIdExpr = defaultModIdExpr,
                    isModClass = isModClass,
                    addedImports = u.addedImports,
                    migratedNeoImports = u.migratedNeoImports,
                    javaFile = u.file,
                    changes = changes,
                    accepted = accepted,
                )
                if (res.regFields.isNotEmpty() || res.holderFieldNames.isNotEmpty() || res.unwrappedAnyTypes || res.convertedBusMethodNames.isNotEmpty()) {
                    u.changed = true
                    u.migratedNeoImports.addAll(
                        listOf(
                            "net.neoforged.neoforge.registries.DeferredRegister",
                            "net.neoforged.neoforge.registries.DeferredHolder",
                            "net.neoforged.neoforge.registries.DeferredItem",
                            "net.neoforged.neoforge.registries.DeferredBlock",
                            "net.neoforged.bus.api.IEventBus",
                        )
                    )
                    val clsSimple = td.nameAsString
                    val clsFqn = enclosingClassJvmFqn(pkgName, td)
                    for ((rf, rInfo) in res.regFields) {
                        convertedRegisterClasses[clsSimple to rf] = rInfo
                    }
                    for (bm in res.convertedBusMethodNames) {
                        convertedBusHelpers.add(clsSimple to bm)
                    }
                    if (!isModClass && (res.regFields.isNotEmpty() || res.convertedBusMethodNames.isNotEmpty())) {
                        convertedHelperClassesWithRegister.add(clsSimple)
                    }
                    if (res.holderFieldNames.isNotEmpty()) {
                        convertedHoldersByClass.computeIfAbsent(clsSimple) { linkedSetOf() }.addAll(res.holderFieldNames)
                        convertedHoldersByFqn.computeIfAbsent(clsFqn) { linkedSetOf() }.addAll(res.holderFieldNames)
                    }
                }
            }
        }

        // =========================================================================
        // PHASE A.5: Helper methods taking `(IEventBus[, ModContainer])`
        // invoking `bus.addListener(...)`, `NeoForge.EVENT_BUS.addListener(...)`,
        // `container.registerConfig(...)`, or `SomeClass.REG.register(bus)`
        // (e.g. ModNetworking.register(modEventBus), ClientHandler.registerHandlers(modBus, modContainer),
        // or private `addRegistries(IEventBus)` helpers inside `@Mod` classes)
        // =========================================================================
        for (u in activeUnits) {
            if (u.refused) continue
            for (td in u.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val isModCls = td.annotations.any { it.nameAsString == "Mod" }
                for (m in td.methods) {
                    if (!isModCls && !m.isStatic) continue
                    if (m.parameters.isEmpty()) continue
                    if (!m.parameters.all { it.typeAsString in setOf("IEventBus", "ModContainer") }) continue
                    val busParam = m.parameters.firstOrNull { it.typeAsString == "IEventBus" }?.nameAsString ?: continue
                    val containerParam = m.parameters.firstOrNull { it.typeAsString == "ModContainer" }?.nameAsString
                    val body = m.body.orElse(null) ?: continue
                    val helperInitStmts = mutableListOf<String>()
                    val helperRefusals = mutableListOf<RuleRefusal>()
                    var convertedAny = false
                    var allClean = true
                    val remainingStmts = mutableListOf<com.github.javaparser.ast.stmt.Statement>()
                    for (stmt in body.statements) {
                        val mc = (stmt as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr
                        val scopeStr = mc?.scope?.map { it.toString() }?.orElse("") ?: ""
                        when {
                            mc != null && (scopeStr == busParam || scopeStr == "NeoForge.EVENT_BUS") && mc.nameAsString == "addListener" -> {
                                if (scopeStr == "NeoForge.EVENT_BUS") {
                                    u.migratedNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                                }
                                if (convertAddListenerCall(td, u, activeUnits, mc, helperInitStmts, helperRefusals, accepted, configBridgeFqn, netBridgeFqn)) {
                                    convertedAny = true
                                    accepted.add("neo2fabric.api.event-bridge")
                                } else {
                                    allClean = false
                                }
                            }
                            mc != null && containerParam != null && scopeStr == containerParam && mc.nameAsString == "registerConfig" && configBridgeFqn != null -> {
                                u.addedImports.add(configBridgeFqn)
                                val argsStr = mc.arguments.joinToString(", ") { it.toString() }
                                helperInitStmts.add("ModPorterConfigSpec.register(\"$defaultModId\", $argsStr);")
                                convertedAny = true
                                accepted.add("neo2fabric.api.config-bridge")
                            }
                            mc != null && mc.nameAsString == "register" && mc.arguments.size == 1 && mc.arguments[0].toString() == busParam -> {
                                if (scopeStr in convertedHelperClassesWithRegister) {
                                    helperInitStmts.add("$scopeStr.register();")
                                    convertedAny = true
                                } else if (scopeStr.contains('.')) {
                                    val ownerCls = scopeStr.substringBeforeLast('.')
                                    if (ownerCls in convertedHelperClassesWithRegister) {
                                        helperInitStmts.add("$ownerCls.register();")
                                        convertedAny = true
                                    } else {
                                        allClean = false
                                    }
                                } else {
                                    allClean = false
                                }
                            }
                            mc != null && (scopeStr to mc.nameAsString) in convertedBusHelpers &&
                                mc.arguments.isNotEmpty() &&
                                mc.arguments.all { it.toString() == busParam || (containerParam != null && it.toString() == containerParam) } -> {
                                helperInitStmts.add("$scopeStr.${mc.nameAsString}();")
                                convertedAny = true
                            }
                            stmt.findAll(NameExpr::class.java).any { it.nameAsString == busParam || (containerParam != null && it.nameAsString == containerParam) } -> {
                                allClean = false
                            }
                            else -> {
                                remainingStmts.add(stmt.clone())
                            }
                        }
                    }
                    if (convertedAny && allClean && helperRefusals.isEmpty()) {
                        val mName = m.nameAsString
                        val oldSig = m.parameters.joinToString(", ") { it.typeAsString }
                        m.setParameters(NodeList())
                        val newBody = BlockStmt()
                        for (st in remainingStmts) newBody.addStatement(st)
                        for (raw in helperInitStmts) newBody.addStatement(Java21Parser.parseStatement(raw))
                        m.setBody(newBody)
                        convertedBusHelpers.add(td.nameAsString to mName)
                        if (!isModCls && mName == "register") {
                            convertedHelperClassesWithRegister.add(td.nameAsString)
                        }
                        u.migratedNeoImports.add("net.neoforged.bus.api.IEventBus")
                        if (containerParam != null) u.migratedNeoImports.add("net.neoforged.fml.ModContainer")
                        u.changed = true
                        val line = m.begin.map { it.line }.orElse(1)
                        changes.add(Change(u.file, line, "Convert IEventBus helper method '${td.nameAsString}.$mName($oldSig)' to 0-arg Fabric registrar", "$mName($oldSig)", "$mName()", Confidence.HIGH, "neo2fabric.api.event-bridge"))
                    }
                }
            }
        }

        // =========================================================================
        // PHASE B: Loader env, FMLPaths, SimpleTier, Tags, ConfigBridge, @Mod,
        // @EventBusSubscriber, @GameTestHolder, events, and cross-file .get() unwrap
        // =========================================================================
        for (u in activeUnits) {
            if (u.refused) continue
            val cu = u.cu
            val javaFile = u.file
            val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val hasImport = { fqn: String -> cu.imports.any { !it.isAsterisk && it.nameAsString == fqn } }

            // 1. Config bridge import & type rewrites
            if (configBridgeFqn != null) {
                val cfgImports = cu.imports.filter {
                    val n = it.nameAsString
                    n == "net.neoforged.neoforge.common.ModConfigSpec" ||
                        n.startsWith("net.neoforged.neoforge.common.ModConfigSpec.") ||
                        n == "net.neoforged.fml.config.ModConfig" ||
                        n == "net.neoforged.fml.event.config.ModConfigEvent"
                }
                if (cfgImports.isNotEmpty()) {
                    for (imp in cfgImports) {
                        val n = imp.nameAsString
                        when {
                            n == "net.neoforged.neoforge.common.ModConfigSpec" -> {
                                u.migratedNeoImports.add(n)
                                u.addedImports.add(configBridgeFqn)
                                // Rewrite ModConfigSpec types/scopes to ModPorterConfigSpec
                                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                                    if (t.nameAsString == "ModConfigSpec") t.setName("ModPorterConfigSpec")
                                }
                                for (ne in cu.findAll(NameExpr::class.java)) {
                                    if (ne.nameAsString == "ModConfigSpec") ne.setName("ModPorterConfigSpec")
                                }
                                u.changed = true
                            }
                            n.startsWith("net.neoforged.neoforge.common.ModConfigSpec.") -> {
                                val nested = n.removePrefix("net.neoforged.neoforge.common.ModConfigSpec.")
                                u.migratedNeoImports.add(n)
                                u.addedImports.add("$configBridgeFqn.$nested")
                                u.changed = true
                            }
                            n == "net.neoforged.fml.config.ModConfig" -> {
                                u.migratedNeoImports.add(n)
                                u.addedImports.add("$configBridgeFqn.ModConfig")
                                u.changed = true
                            }
                            n == "net.neoforged.fml.event.config.ModConfigEvent" -> {
                                u.migratedNeoImports.add(n)
                                u.addedImports.add("$configBridgeFqn.ModConfigEvent")
                                u.changed = true
                            }
                        }
                    }
                }
            }

            // 1.5. Networking bridge rewrites (IPayloadContext, IPayloadHandler, PacketDistributor) with fail-closed validation
            if (netBridgeFqn != null) {
                val hasInlineCtxFqn = cu.findAll(ClassOrInterfaceType::class.java)
                    .any { it.asString() == "net.neoforged.neoforge.network.handling.IPayloadContext" }
                if (hasImport("net.neoforged.neoforge.network.handling.IPayloadContext") || hasInlineCtxFqn) {
                    val allowedCtxMethods = setOf("enqueueWork", "player", "reply", "disconnect")
                    var ctxRefused = false
                    for (m in cu.findAll(MethodDeclaration::class.java)) {
                        val ctxParams = m.parameters.filter {
                            it.typeAsString == "IPayloadContext" ||
                                it.typeAsString == "net.neoforged.neoforge.network.handling.IPayloadContext"
                        }.map { it.nameAsString }.toSet()
                        if (ctxParams.isEmpty()) continue
                        val b = m.body.orElse(null) ?: continue
                        for (mc in b.findAll(MethodCallExpr::class.java)) {
                            val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                            if (sc.nameAsString in ctxParams && mc.nameAsString !in allowedCtxMethods) {
                                val line = mc.begin.map { it.line }.orElse(1)
                                refusals.add(
                                    RuleRefusal(
                                        "neo2fabric.api.refuse-networking",
                                        javaFile,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] Unsupported IPayloadContext.${mc.nameAsString}(...) has no lossless Fabric PlayNetworking.Context equivalent."
                                    )
                                )
                                ctxRefused = true
                            }
                        }
                    }
                    for (lam in cu.findAll(LambdaExpr::class.java)) {
                        val ctxParams = lam.parameters.filter {
                            it.typeAsString == "IPayloadContext" ||
                                it.typeAsString == "net.neoforged.neoforge.network.handling.IPayloadContext"
                        }.map { it.nameAsString }.toSet()
                        if (ctxParams.isEmpty()) continue
                        for (mc in lam.body.findAll(MethodCallExpr::class.java)) {
                            val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                            if (sc.nameAsString in ctxParams && mc.nameAsString !in allowedCtxMethods) {
                                val line = mc.begin.map { it.line }.orElse(1)
                                refusals.add(
                                    RuleRefusal(
                                        "neo2fabric.api.refuse-networking",
                                        javaFile,
                                        line,
                                        "[NON_LOSSLESS_FEATURE] Unsupported IPayloadContext.${mc.nameAsString}(...) has no lossless Fabric PlayNetworking.Context equivalent."
                                    )
                                )
                                ctxRefused = true
                            }
                        }
                    }
                    if (ctxRefused) {
                        u.refused = true
                        continue
                    }
                    for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                        if (t.nameAsString == "IPayloadContext" && (t.scope.isEmpty || t.asString() == "net.neoforged.neoforge.network.handling.IPayloadContext")) {
                            t.removeScope()
                            t.setName("ModPorterPayloadContext")
                        }
                    }
                    u.migratedNeoImports.add("net.neoforged.neoforge.network.handling.IPayloadContext")
                    u.addedImports.add(netBridgeFqn)
                    u.changed = true
                    accepted.add("neo2fabric.api.networking")
                }
                val hasInlineHandlerFqn = cu.findAll(ClassOrInterfaceType::class.java)
                    .any { it.asString() == "net.neoforged.neoforge.network.handling.IPayloadHandler" }
                if (hasImport("net.neoforged.neoforge.network.handling.IPayloadHandler") || hasInlineHandlerFqn) {
                    for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                        if (t.nameAsString == "IPayloadHandler" && (t.scope.isEmpty || t.asString() == "net.neoforged.neoforge.network.handling.IPayloadHandler")) {
                            t.setScope(ClassOrInterfaceType(null, "ModPorterPayloadContext"))
                            t.setName("Handler")
                        }
                    }
                    u.migratedNeoImports.add("net.neoforged.neoforge.network.handling.IPayloadHandler")
                    u.addedImports.add(netBridgeFqn)
                    u.changed = true
                    accepted.add("neo2fabric.api.networking")
                }
                val hasInlineDistFqn = cu.findAll(MethodCallExpr::class.java)
                    .any { it.scope.map { s -> s.toString() }.orElse("") == "net.neoforged.neoforge.network.PacketDistributor" }
                if (packetDistFqn != null && (hasImport("net.neoforged.neoforge.network.PacketDistributor") || hasInlineDistFqn)) {
                    val supportedDistMethods = setOf(
                        "sendToServer",
                        "sendToPlayer",
                        "sendToPlayersInDimension",
                        "sendToPlayersNear",
                        "sendToAllPlayers",
                        "sendToPlayersTrackingEntity",
                        "sendToPlayersTrackingEntityAndSelf",
                        "sendToPlayersTrackingChunk",
                    )
                    var distRefused = false
                    for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                        val scStr = mc.scope.map { it.toString() }.orElse("")
                        if (scStr != "PacketDistributor" && scStr != "net.neoforged.neoforge.network.PacketDistributor") continue
                        if (mc.nameAsString !in supportedDistMethods) {
                            val line = mc.begin.map { it.line }.orElse(1)
                            refusals.add(
                                RuleRefusal(
                                    "neo2fabric.api.refuse-networking",
                                    javaFile,
                                    line,
                                    "[UNSUPPORTED_LOADER_API] Unsupported PacketDistributor.${mc.nameAsString}(...) has no registered Fabric networking bridge."
                                )
                            )
                            distRefused = true
                        } else {
                            val line = mc.begin.map { it.line }.orElse(1)
                            mc.setScope(NameExpr("ModPorterPacketDistributor"))
                            u.changed = true
                            changes.add(Change(javaFile, line, "Bridge PacketDistributor.${mc.nameAsString} to ModPorterPacketDistributor", "PacketDistributor.${mc.nameAsString}", "ModPorterPacketDistributor.${mc.nameAsString}", Confidence.HIGH, "neo2fabric.api.networking"))
                            accepted.add("neo2fabric.api.networking")
                        }
                    }
                    if (distRefused) {
                        u.refused = true
                        continue
                    }
                    u.migratedNeoImports.add("net.neoforged.neoforge.network.PacketDistributor")
                    u.addedImports.add(packetDistFqn)
                }
            }

            // 2. ModList / FMLLoader / FMLEnvironment / FMLPaths / Dist -> FabricLoader / EnvType
            val needsLoaderRewrite = hasImport("net.neoforged.fml.ModList") ||
                hasImport("net.neoforged.fml.loading.FMLLoader") ||
                hasImport("net.neoforged.fml.loading.FMLEnvironment") ||
                hasImport("net.neoforged.fml.loading.FMLPaths") ||
                hasImport("net.neoforged.api.distmarker.Dist")
            if (needsLoaderRewrite) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val scopeStr = call.scope.map { it.toString() }.orElse("")
                    when {
                        scopeStr == "ModList.get()" && call.nameAsString == "isLoaded" -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            call.setScope(NameExpr("FabricLoader.getInstance()"))
                            call.setName("isModLoaded")
                            u.addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            u.migratedNeoImports.add("net.neoforged.fml.ModList")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace ModList.get().isLoaded with FabricLoader.getInstance().isModLoaded", "ModList.get().isLoaded", "FabricLoader.getInstance().isModLoaded", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        (scopeStr == "FMLEnvironment.dist" || scopeStr == "FMLLoader.getDist()") &&
                            call.nameAsString == "isClient" && call.arguments.isEmpty() -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            call.replace(Java21Parser.parseExpression("(FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT)"))
                            u.addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            u.addedImports.add("net.fabricmc.api.EnvType")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLEnvironment")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLLoader")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace $scopeStr.isClient() with FabricLoader EnvType.CLIENT check", "$scopeStr.isClient()", "(FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT)", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        (scopeStr == "FMLEnvironment.dist" || scopeStr == "FMLLoader.getDist()") &&
                            call.nameAsString == "isDedicatedServer" && call.arguments.isEmpty() -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            call.replace(Java21Parser.parseExpression("(FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER)"))
                            u.addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            u.addedImports.add("net.fabricmc.api.EnvType")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLEnvironment")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLLoader")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace $scopeStr.isDedicatedServer() with FabricLoader EnvType.SERVER check", "$scopeStr.isDedicatedServer()", "(FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER)", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        scopeStr == "FMLLoader" && call.nameAsString == "getDist" -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            call.setScope(NameExpr("FabricLoader.getInstance()"))
                            call.setName("getEnvironmentType")
                            u.addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLLoader")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace FMLLoader.getDist() with FabricLoader.getInstance().getEnvironmentType()", "FMLLoader.getDist()", "FabricLoader.getInstance().getEnvironmentType()", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        scopeStr == "FMLPaths.GAMEDIR" && call.nameAsString == "get" && call.arguments.isEmpty() -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            call.replace(Java21Parser.parseExpression("FabricLoader.getInstance().getGameDir()"))
                            u.addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLPaths")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace FMLPaths.GAMEDIR.get() with FabricLoader.getInstance().getGameDir()", "FMLPaths.GAMEDIR.get()", "FabricLoader.getInstance().getGameDir()", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        scopeStr == "FMLPaths.CONFIGDIR" && call.nameAsString == "get" && call.arguments.isEmpty() -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            call.replace(Java21Parser.parseExpression("FabricLoader.getInstance().getConfigDir()"))
                            u.addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLPaths")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace FMLPaths.CONFIGDIR.get() with FabricLoader.getInstance().getConfigDir()", "FMLPaths.CONFIGDIR.get()", "FabricLoader.getInstance().getConfigDir()", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        scopeStr == "FMLPaths.MODSDIR" && call.nameAsString == "get" && call.arguments.isEmpty() -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            call.replace(Java21Parser.parseExpression("FabricLoader.getInstance().getGameDir().resolve(\"mods\")"))
                            u.addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLPaths")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace FMLPaths.MODSDIR.get() with FabricLoader gameDir/mods", "FMLPaths.MODSDIR.get()", "FabricLoader.getInstance().getGameDir().resolve(\"mods\")", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    when (fa.toString()) {
                        "FMLEnvironment.dist" -> {
                            val line = fa.begin.map { it.line }.orElse(1)
                            fa.replace(Java21Parser.parseExpression("FabricLoader.getInstance().getEnvironmentType()"))
                            u.addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLEnvironment")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace FMLEnvironment.dist with FabricLoader.getInstance().getEnvironmentType()", "FMLEnvironment.dist", "FabricLoader.getInstance().getEnvironmentType()", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        "Dist.CLIENT" -> {
                            if (fa.findAncestor(AnnotationExpr::class.java).isEmpty) {
                                fa.setScope(NameExpr("EnvType"))
                                u.addedImports.add("net.fabricmc.api.EnvType")
                                u.migratedNeoImports.add("net.neoforged.api.distmarker.Dist")
                                u.changed = true
                            }
                        }
                        "Dist.DEDICATED_SERVER" -> {
                            if (fa.findAncestor(AnnotationExpr::class.java).isEmpty) {
                                fa.setScope(NameExpr("EnvType"))
                                fa.setName("SERVER")
                                u.addedImports.add("net.fabricmc.api.EnvType")
                                u.migratedNeoImports.add("net.neoforged.api.distmarker.Dist")
                                u.changed = true
                            }
                        }
                    }
                }
            }

            // 3. SimpleTier -> anonymous vanilla ToolMaterial with Suppliers.memoize
            if (hasImport("net.neoforged.neoforge.common.SimpleTier")) {
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.type.nameAsString == "SimpleTier" && oce.arguments.size == 6) {
                        val line = oce.begin.map { it.line }.orElse(1)
                        val invTag = oce.arguments[0]
                        val dur = oce.arguments[1]
                        val speed = oce.arguments[2]
                        val dmg = oce.arguments[3]
                        val ench = oce.arguments[4]
                        val repair = oce.arguments[5]
                        val anon = """
                            new ToolMaterial() {
                                private final com.google.common.base.Supplier<Ingredient> repairIngredient = com.google.common.base.Suppliers.memoize(((java.util.function.Supplier<Ingredient>) ($repair))::get);
                                @Override public int getDurability() { return $dur; }
                                @Override public float getMiningSpeedMultiplier() { return $speed; }
                                @Override public float getAttackDamage() { return $dmg; }
                                @Override public net.minecraft.registry.tag.TagKey<net.minecraft.block.Block> getInverseTag() { return $invTag; }
                                @Override public int getEnchantability() { return $ench; }
                                @Override public Ingredient getRepairIngredient() { return repairIngredient.get(); }
                            }
                        """.trimIndent()
                        oce.replace(Java21Parser.parseExpression(anon))
                        u.migratedNeoImports.add("net.neoforged.neoforge.common.SimpleTier")
                        u.addedImports.add("net.minecraft.item.ToolMaterial")
                        u.addedImports.add("net.minecraft.recipe.Ingredient")
                        u.changed = true
                        changes.add(Change(javaFile, line, "Replace NeoForge SimpleTier with vanilla ToolMaterial", "new SimpleTier(...)", "new ToolMaterial() { ... }", Confidence.HIGH, "neo2fabric.api.simple-tier"))
                        accepted.add("neo2fabric.api.simple-tier")
                    }
                }
            }

            // 4. NeoForge Tags.Items.* / Tags.Blocks.* -> verified c: convention TagKey.of(...)
            if (hasImport("net.neoforged.neoforge.common.Tags")) {
                var allTagsMapped = true
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    val raw = fa.toString()
                    val (regKey, fieldName) = when {
                        raw.startsWith("Tags.Items.") -> "RegistryKeys.ITEM" to raw.removePrefix("Tags.Items.")
                        raw.startsWith("Tags.Blocks.") -> "RegistryKeys.BLOCK" to raw.removePrefix("Tags.Blocks.")
                        else -> continue
                    }
                    val cPath = mapConventionTagField(fieldName)
                    if (cPath == null) {
                        allTagsMapped = false
                        continue
                    }
                    val line = fa.begin.map { it.line }.orElse(1)
                    val repl = "TagKey.of($regKey, Identifier.of(\"c\", \"$cPath\"))"
                    fa.replace(Java21Parser.parseExpression(repl))
                    u.addedImports.add("net.minecraft.registry.tag.TagKey")
                    u.addedImports.add("net.minecraft.registry.RegistryKeys")
                    u.addedImports.add("net.minecraft.util.Identifier")
                    u.changed = true
                    changes.add(Change(javaFile, line, "Map NeoForge $raw to c:$cPath TagKey", raw, repl, Confidence.HIGH, "neo2fabric.api.convention-tags"))
                    accepted.add("neo2fabric.api.convention-tags")
                }
                if (allTagsMapped) {
                    u.migratedNeoImports.add("net.neoforged.neoforge.common.Tags")
                }
            }

            // 4.5. @OnlyIn(Dist.*) -> @Environment(EnvType.*)
            if (hasImport("net.neoforged.api.distmarker.OnlyIn")) {
                for (ann in cu.findAll(AnnotationExpr::class.java).toList()) {
                    if (ann.nameAsString != "OnlyIn") continue
                    val distVal = extractAnnotationEnumArg(ann, "value") ?: continue
                    val envVal = if (distVal == "CLIENT") "EnvType.CLIENT" else "EnvType.SERVER"
                    val line = ann.begin.map { it.line }.orElse(1)
                    ann.replace(Java21Parser.parseAnnotation("@Environment($envVal)"))
                    u.addedImports.add("net.fabricmc.api.Environment")
                    u.addedImports.add("net.fabricmc.api.EnvType")
                    u.migratedNeoImports.add("net.neoforged.api.distmarker.OnlyIn")
                    u.migratedNeoImports.add("net.neoforged.api.distmarker.Dist")
                    u.changed = true
                    changes.add(Change(javaFile, line, "Replace @OnlyIn(Dist.$distVal) with @Environment($envVal)", "@OnlyIn(Dist.$distVal)", "@Environment($envVal)", Confidence.HIGH, "neo2fabric.api.loader-env"))
                    accepted.add("neo2fabric.api.loader-env")
                }
            }

            // 4.6. DeferredSpawnEggItem -> vanilla SpawnEggItem
            if (hasImport("net.neoforged.neoforge.common.DeferredSpawnEggItem")) {
                var replacedEgg = false
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    if (t.nameAsString == "DeferredSpawnEggItem") {
                        t.setName("SpawnEggItem")
                        replacedEgg = true
                    }
                }
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.type.nameAsString == "SpawnEggItem" || oce.type.nameAsString == "DeferredSpawnEggItem") {
                        oce.type.setName("SpawnEggItem")
                        if (oce.arguments.size == 4 && oce.arguments[0] is LambdaExpr) {
                            val unwrapped = unwrapZeroArgLambda(oce.arguments[0].toString())
                            oce.setArgument(0, Java21Parser.parseExpression(unwrapped))
                        }
                        replacedEgg = true
                    }
                }
                if (replacedEgg) {
                    u.addedImports.add("net.minecraft.item.SpawnEggItem")
                    u.migratedNeoImports.add("net.neoforged.neoforge.common.DeferredSpawnEggItem")
                    u.changed = true
                    changes.add(Change(javaFile, 1, "Replace NeoForge DeferredSpawnEggItem with vanilla SpawnEggItem", "DeferredSpawnEggItem", "SpawnEggItem", Confidence.HIGH, "neo2fabric.api.spawn-egg"))
                    accepted.add("neo2fabric.api.spawn-egg")
                }
            }

            // 4.7. EventHooks helpers (canEntityGrief, onSleepFinished)
            if (hasImport("net.neoforged.neoforge.event.EventHooks")) {
                var allEventHooksHandled = true
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.map { it.toString() }.orElse("")
                    if (sc != "EventHooks") continue
                    when {
                        mc.nameAsString == "canEntityGrief" && mc.arguments.size == 2 -> {
                            val line = mc.begin.map { it.line }.orElse(1)
                            val levelExpr = mc.arguments[0].toString()
                            val repl = "$levelExpr.getGameRules().getBoolean(GameRules.DO_MOB_GRIEFING)"
                            mc.replace(Java21Parser.parseExpression(repl))
                            u.addedImports.add("net.minecraft.world.GameRules")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace EventHooks.canEntityGrief with GameRules.DO_MOB_GRIEFING", "EventHooks.canEntityGrief(...)", repl, Confidence.HIGH, "neo2fabric.api.event-hooks"))
                            accepted.add("neo2fabric.api.event-hooks")
                        }
                        mc.nameAsString == "onSleepFinished" && mc.arguments.size == 3 -> {
                            val line = mc.begin.map { it.line }.orElse(1)
                            val newTimeExpr = mc.arguments[1].clone()
                            mc.replace(newTimeExpr)
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace EventHooks.onSleepFinished with vanilla target day time", "EventHooks.onSleepFinished(...)", newTimeExpr.toString(), Confidence.HIGH, "neo2fabric.api.event-hooks"))
                            accepted.add("neo2fabric.api.event-hooks")
                        }
                        else -> allEventHooksHandled = false
                    }
                }
                if (allEventHooksHandled) {
                    u.migratedNeoImports.add("net.neoforged.neoforge.event.EventHooks")
                }
            }

            // 4.8. ServerLifecycleHooks.getCurrentServer() -> ModPorterServerHolder.getCurrentServer()
            if (serverHolderFqn != null && hasImport("net.neoforged.neoforge.server.ServerLifecycleHooks")) {
                var allSlhHandled = true
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.map { it.toString() }.orElse("")
                    if (sc != "ServerLifecycleHooks") continue
                    if (mc.nameAsString == "getCurrentServer" && mc.arguments.isEmpty()) {
                        val line = mc.begin.map { it.line }.orElse(1)
                        mc.setScope(NameExpr("ModPorterServerHolder"))
                        u.addedImports.add(serverHolderFqn)
                        u.changed = true
                        changes.add(Change(javaFile, line, "Replace ServerLifecycleHooks.getCurrentServer() with ModPorterServerHolder.getCurrentServer()", "ServerLifecycleHooks.getCurrentServer()", "ModPorterServerHolder.getCurrentServer()", Confidence.HIGH, "neo2fabric.api.server-holder"))
                        accepted.add("neo2fabric.api.server-holder")
                    } else {
                        allSlhHandled = false
                    }
                }
                if (allSlhHandled) {
                    u.migratedNeoImports.add("net.neoforged.neoforge.server.ServerLifecycleHooks")
                }
            }

            // 5. @GameTestHolder -> Fabric fabric-gametest entrypoint + NeoForge template prefixing
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val gtAnn = td.annotations.firstOrNull { it.nameAsString == "GameTestHolder" } ?: continue
                val holderModId = extractAnnotationStringArg(gtAnn, "value") ?: defaultModId
                val prefixAnn = td.annotations.firstOrNull { it.nameAsString == "PrefixGameTestTemplate" }
                val prefixWithClass = extractAnnotationBoolArg(prefixAnn, "value") ?: true
                prefixAnn?.remove()
                if (prefixAnn != null) u.migratedNeoImports.add("net.neoforged.neoforge.gametest.PrefixGameTestTemplate")

                // Rewrite @GameTest(templateName = "empty") -> "<modid>:<class.lowercase()>.empty" and handle templateNamespace
                for (m in td.methods) {
                    for (ann in m.annotations) {
                        if (ann.nameAsString != "GameTest" || !ann.isNormalAnnotationExpr) continue
                        val normal = ann.asNormalAnnotationExpr()
                        val nsPair = normal.pairs.firstOrNull { it.nameAsString == "templateNamespace" }
                        val explicitNs = (nsPair?.value as? StringLiteralExpr)?.asString()
                        nsPair?.remove()
                        for (pair in normal.pairs) {
                            if (pair.nameAsString == "templateName" || pair.nameAsString == "template") {
                                val strLit = pair.value as? StringLiteralExpr ?: continue
                                val raw = strLit.asString()
                                if (explicitNs == "neoforge") {
                                    // Map NeoForge built-in floor/empty templates to Fabric GameTest built-in empty template
                                    strLit.setString("fabric-gametest-api-v1:empty")
                                } else if (raw.isNotEmpty() && !raw.contains(':')) {
                                    val ns = explicitNs ?: holderModId
                                    val qualified = if (explicitNs != null || !prefixWithClass) {
                                        "$ns:$raw"
                                    } else {
                                        "$ns:${td.nameAsString.lowercase()}.$raw"
                                    }
                                    strLit.setString(qualified)
                                }
                            }
                        }
                    }
                }

                val fqn = enclosingClassJvmFqn(pkgName, td)
                gtAnn.remove()
                sdk.addGameTestEntrypoint(root, fqn)
                u.migratedNeoImports.add("net.neoforged.neoforge.gametest.GameTestHolder")
                u.changed = true
                val line = td.begin.map { it.line }.orElse(1)
                changes.add(Change(javaFile, line, "Migrate @GameTestHolder '${td.nameAsString}' to Fabric fabric-gametest entrypoint", "@GameTestHolder", "fabric-gametest:$fqn", Confidence.HIGH, "neo2fabric.api.gametest-holder"))
                accepted.add("neo2fabric.api.gametest-holder")
            }

            // 6. @Mod classes -> ModInitializer / ClientModInitializer / DedicatedServerModInitializer
            val modClasses = cu.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { td -> td.annotations.any { it.nameAsString == "Mod" } }
            val commonOwner = modClasses.singleOrNull()?.takeIf { owner ->
                owner.isPublic && owner.parentNode.orElse(null) is CompilationUnit &&
                    matchesEventOwner(u, "Mod", "net.neoforged.fml.common.Mod") &&
                    owner.annotations.singleOrNull { it.nameAsString == "Mod" }?.let { ann ->
                        ann.isSingleMemberAnnotationExpr &&
                            subscriberModId(owner, ann.asSingleMemberAnnotationExpr().memberValue) == defaultModId
                    } == true
            }

            for (td in modClasses) {
                val modAnn = td.annotations.first { it.nameAsString == "Mod" }
                val distValue = extractAnnotationEnumArg(modAnn, "dist")
                val isClientMod = distValue == "CLIENT"
                val isServerMod = distValue == "DEDICATED_SERVER"
                val fqn = enclosingClassJvmFqn(pkgName, td)
                val (iface, ifaceFqn, initMethodName) = when {
                    isClientMod -> Triple("ClientModInitializer", "net.fabricmc.api.ClientModInitializer", "onInitializeClient")
                    isServerMod -> Triple("DedicatedServerModInitializer", "net.fabricmc.api.DedicatedServerModInitializer", "onInitializeServer")
                    else -> Triple("ModInitializer", "net.fabricmc.api.ModInitializer", "onInitialize")
                }

                if (td.implementedTypes.none { it.nameAsString == iface }) {
                    td.addImplementedType(iface)
                    u.addedImports.add(ifaceFqn)
                }
                modAnn.remove()
                td.annotations.firstOrNull { it.nameAsString == "EventBusSubscriber" }?.let { ebs ->
                    ebs.remove()
                    u.migratedNeoImports.add("net.neoforged.fml.common.EventBusSubscriber")
                }
                u.migratedNeoImports.add("net.neoforged.fml.common.Mod")
                u.migratedNeoImports.add("net.neoforged.api.distmarker.Dist")
                when {
                    isClientMod -> sdk.addClientEntrypoint(root, fqn)
                    isServerMod -> sdk.addServerEntrypoint(root, fqn)
                    else -> sdk.addMainEntrypoint(root, fqn)
                }

                val initStmts = mutableListOf<String>()
                val ownRegNames = convertedRegisterClasses.keys.filter { it.first == td.nameAsString }.map { it.second }.toSet()

                val ctors = td.constructors.filter { c ->
                    c.parameters.any { p -> p.typeAsString in setOf("IEventBus", "ModContainer", "Dist") }
                }
                for (ctor in ctors) {
                    val busParamName = ctor.parameters.firstOrNull { it.typeAsString == "IEventBus" }?.nameAsString
                    val containerParamName = ctor.parameters.firstOrNull { it.typeAsString == "ModContainer" }?.nameAsString
                    val distParamName = ctor.parameters.firstOrNull { it.typeAsString == "Dist" }?.nameAsString
                    u.migratedNeoImports.add("net.neoforged.bus.api.IEventBus")
                    u.migratedNeoImports.add("net.neoforged.fml.ModContainer")
                    if (distParamName != null) {
                        rewriteDistParamCalls(ctor.body, distParamName, u.addedImports)
                    }
                    processModCtorStatements(
                        stmts = ctor.body.statements,
                        td = td,
                        ownerUnit = u,
                        activeUnits = activeUnits,
                        busParamName = busParamName,
                        containerParamName = containerParamName,
                        ownRegNames = ownRegNames,
                        convertedHelperClassesWithRegister = convertedHelperClassesWithRegister,
                        convertedBusHelpers = convertedBusHelpers,
                        defaultModId = defaultModId,
                        configBridgeFqn = configBridgeFqn,
                        netBridgeFqn = netBridgeFqn,
                        configHandlersByClass = configHandlersByClass,
                        initStmts = initStmts,
                        notes = notes,
                        refusals = refusals,
                        accepted = accepted,
                    )
                    ctor.remove()
                }

                // Convert any @SubscribeEvent methods directly on the @Mod class
                convertSubscribedMethods(td, u, u, null, initStmts, refusals, accepted, configBridgeFqn, netBridgeFqn, activeUnits)

                val existingInit = td.methods.firstOrNull { it.nameAsString == initMethodName && it.parameters.isEmpty() }
                val targetBlock = if (existingInit != null) {
                    existingInit.body.orElseGet { val b = BlockStmt(); existingInit.setBody(b); b }
                } else {
                    val m = td.addMethod(initMethodName, Modifier.Keyword.PUBLIC)
                    m.addAnnotation("Override")
                    m.body.get()
                }
                for (code in initStmts) {
                    targetBlock.addStatement(Java21Parser.parseStatement(code))
                }

                u.changed = true
                val line = td.begin.map { it.line }.orElse(1)
                changes.add(
                    Change(
                        javaFile,
                        line,
                        "Convert @Mod class '${td.nameAsString}' to Fabric $iface",
                        "@Mod ${td.nameAsString}",
                        "${td.nameAsString} implements $iface",
                        Confidence.HIGH,
                        "neo2fabric.api.mod-entrypoint",
                    )
                )
                accepted.add("neo2fabric.api.mod-entrypoint")
            }

            // 7. Standalone or nested @EventBusSubscriber classes (including ModConfigEvent subscribers!)
            val subClasses = cu.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { td -> td.annotations.any { it.nameAsString == "EventBusSubscriber" } && td !in modClasses }
            for (td in subClasses) {
                val subAnn = td.annotations.first { it.nameAsString == "EventBusSubscriber" }
                val distVal = extractAnnotationEnumArg(subAnn, "value") ?: extractAnnotationEnumArg(subAnn, "dist")
                val isClient = distVal == "CLIENT"
                val fqn = enclosingClassJvmFqn(pkgName, td)
                val initStmts = mutableListOf<String>()
                val handlers = td.methods.filter { m -> m.annotations.any { it.nameAsString == "SubscribeEvent" } }
                val staticEntry = "modPorterRegisterEvents"
                // A non-public member's implicit constructor is inaccessible to Fabric Loader.
                // Keep the handlers on their original class and expose only a client method on the mod.
                val bridgeName = "modPorterRegister${td.nameAsString}"
                val bridgeOwner = if (!td.isPublic && td.parentNode.orElse(null) !is CompilationUnit && handlers.isNotEmpty()) {
                    if (commonOwner == null || td.parentNode.orElse(null) !== commonOwner ||
                        handlers.any { it in referencedHandlers } ||
                        !canBridgeClientSubscriber(u, commonOwner, td, subAnn, handlers, bridgeName, defaultModId) ||
                        td.nameAsString in configHandlersByClass
                    ) {
                        refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile,
                            td.begin.map { it.line }.orElse(1),
                            "Cannot prove a unique enclosing client registration method for '$fqn'."))
                        continue
                    }
                    commonOwner
                } else null
                val qualifier = if (bridgeOwner != null) "${td.nameAsString}." else null
                convertSubscribedMethods(td, u, u, qualifier, initStmts, refusals, accepted, configBridgeFqn, netBridgeFqn, activeUnits)

                // Also attach any ModConfigEvent listeners collected in Phase 0.5!
                val cfgInfo = configHandlersByOwner[td]
                if (cfgInfo != null && configBridgeFqn != null) {
                    u.addedImports.add(configBridgeFqn)
                    for (lm in cfgInfo.loadingMethods) {
                        initStmts.add("ModPorterConfigSpec.addLoadingListener(${td.nameAsString}::$lm);")
                    }
                    for (rm in cfgInfo.reloadingMethods) {
                        initStmts.add("ModPorterConfigSpec.addReloadingListener(${td.nameAsString}::$rm);")
                    }
                }

                if (initStmts.isNotEmpty()) {
                    // NeoForge subscribes static methods without instantiating their owner.
                    // Fabric Loader's Class::method adapter likewise needs no constructor,
                    // but resolves by member name alone (including fields and overloads).
                    if (bridgeOwner == null &&
                        (!isPublicSubscriberOwner(td) ||
                            !matchesEventOwner(u, "EventBusSubscriber", "net.neoforged.fml.common.EventBusSubscriber") ||
                            !matchesEventOwner(u, "SubscribeEvent", "net.neoforged.bus.api.SubscribeEvent") ||
                            (handlers.isEmpty() && cfgInfo == null) || handlers.any { !it.isStatic } ||
                            (cfgInfo != null && !hasStaticConfigHandlers(u, td, cfgInfo)) ||
                            subAnn.isSingleMemberAnnotationExpr ||
                            (subAnn.isNormalAnnotationExpr && subAnn.asNormalAnnotationExpr().pairs.any {
                                it.nameAsString !in setOf("modid", "bus") &&
                                    !(it.nameAsString == "value" && it.value.toString() == "Dist.CLIENT" &&
                                        matchesEventOwner(u, "Dist", "net.neoforged.api.distmarker.Dist"))
                            }) ||
                            td.methods.any { it.nameAsString == staticEntry } ||
                            td.fields.any { field -> field.variables.any { it.nameAsString == staticEntry } })
                    ) {
                        refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile,
                            td.begin.map { it.line }.orElse(1),
                            "Cannot prove a public static subscriber entrypoint with a unique member name for '$fqn'."))
                        continue
                    }
                    subAnn.remove()
                    u.migratedNeoImports.add("net.neoforged.fml.common.EventBusSubscriber")
                    u.migratedNeoImports.add("net.neoforged.api.distmarker.Dist")
                    val owner = bridgeOwner ?: td
                    val method = if (bridgeOwner != null) bridgeName else staticEntry
                    val entry = "${enclosingClassJvmFqn(pkgName, owner)}::$method"
                    val m = owner.addMethod(method, Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
                    val body = m.body.get()
                    for (code in initStmts) {
                        body.addStatement(Java21Parser.parseStatement(code))
                    }
                    if (isClient) sdk.addClientEntrypoint(root, entry) else sdk.addMainEntrypoint(root, entry)
                    u.changed = true
                    val line = td.begin.map { it.line }.orElse(1)
                    changes.add(Change(javaFile, line, "Register static @EventBusSubscriber '${td.nameAsString}' on Fabric", "@EventBusSubscriber", entry, Confidence.HIGH, "neo2fabric.api.event-bridge"))
                    accepted.add("neo2fabric.api.event-bridge")
                }
                // Empty @EventBusSubscriber after stripping GatherDataEvent: remove annotation cleanly
                if (initStmts.isEmpty() && td.methods.none { it.annotations.any { a -> a.nameAsString == "SubscribeEvent" } }) {
                    subAnn.remove()
                    u.migratedNeoImports.add("net.neoforged.fml.common.EventBusSubscriber")
                    u.migratedNeoImports.add("net.neoforged.api.distmarker.Dist")
                    u.changed = true
                }
            }

            // 7.5. Standalone NeoForge.EVENT_BUS.addListener(...) calls outside @Mod constructors
            for (es in cu.findAll(ExpressionStmt::class.java).toList()) {
                val mc = es.expression as? MethodCallExpr ?: continue
                if (mc.scope.map { it.toString() }.orElse("") != "NeoForge.EVENT_BUS" || mc.nameAsString != "addListener") continue
                val enclosingTd = es.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val line = mc.begin.map { it.line }.orElse(1)
                val subStmts = mutableListOf<String>()
                if (convertAddListenerCall(enclosingTd, u, activeUnits, mc, subStmts, refusals, accepted, configBridgeFqn, netBridgeFqn) && subStmts.isNotEmpty()) {
                    val replacementStmt = if (subStmts.size == 1) {
                        Java21Parser.parseStatement(subStmts.single())
                    } else {
                        BlockStmt().apply { subStmts.forEach { addStatement(Java21Parser.parseStatement(it)) } }
                    }
                    es.replace(replacementStmt)
                    u.migratedNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                    u.changed = true
                    changes.add(Change(javaFile, line, "Bridge standalone NeoForge.EVENT_BUS.addListener(...) to Fabric event", mc.toString(), subStmts.joinToString(" "), Confidence.HIGH, "neo2fabric.api.event-bridge"))
                    accepted.add("neo2fabric.api.event-bridge")
                } else {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported NeoForge.EVENT_BUS.addListener(...) expression: $mc"))
                }
            }

            // 7.8. Cross-class Owner.REG.register(name, supplier) calls (e.g. registerBlockItem calling ModItems.ITEMS.register)
            if (convertedRegisterClasses.isNotEmpty()) {
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "register" || mc.arguments.size != 2) continue
                    val scopeFa = mc.scope.orElse(null) as? FieldAccessExpr ?: continue
                    val ownerSimple = scopeFa.scope.toString().substringAfterLast('.')
                    val regInfo = convertedRegisterClasses[ownerSimple to scopeFa.nameAsString] ?: continue
                    val nameExpr = mc.arguments[0]
                    val valueCode = unwrapSupplierExpr(mc.arguments[1])
                    val modOwner = regInfo.modIdExpr.substringBefore('.')
                    val safeModId = if (regInfo.modIdExpr.startsWith("\"") ||
                        cu.imports.any { it.nameAsString.endsWith(".$modOwner") } ||
                        cu.types.any { it.nameAsString == modOwner }
                    ) regInfo.modIdExpr else defaultModIdExpr
                    val repl = "Registry.register(${regInfo.registryRef}, Identifier.of($safeModId, $nameExpr), $valueCode)"
                    val line = mc.begin.map { it.line }.orElse(1)
                    mc.replace(Java21Parser.parseExpression(repl))
                    u.addedImports.add("net.minecraft.registry.Registry")
                    u.addedImports.add("net.minecraft.registry.Registries")
                    u.addedImports.add("net.minecraft.util.Identifier")
                    u.changed = true
                    changes.add(Change(javaFile, line, "Convert cross-class DeferredRegister.register to Registry.register", mc.toString(), repl, Confidence.HIGH, "neo2fabric.api.deferred-register"))
                    accepted.add("neo2fabric.api.deferred-register")
                }
            }

            // 8. Cross-file DeferredHolder .get() unwrapping
            if (convertedHoldersByClass.isNotEmpty()) {
                val staticImportedHolders = mutableSetOf<String>()
                for (imp in cu.imports) {
                    if (!imp.isStatic) continue
                    val raw = imp.nameAsString
                    if (imp.isAsterisk) {
                        convertedHoldersByFqn[raw]?.let { staticImportedHolders.addAll(it) }
                        convertedHoldersByClass[raw.substringAfterLast('.')]?.let { staticImportedHolders.addAll(it) }
                    } else {
                        val owner = raw.substringBeforeLast('.')
                        val member = raw.substringAfterLast('.')
                        if (convertedHoldersByFqn[owner]?.contains(member) == true ||
                            convertedHoldersByClass[owner.substringAfterLast('.')]?.contains(member) == true
                        ) {
                            staticImportedHolders.add(member)
                        }
                    }
                }
                fun isConvertedHolderExpr(expr: Expression, anchor: com.github.javaparser.ast.Node): Boolean = when (expr) {
                    is FieldAccessExpr -> {
                        val ownerSimple = expr.scope.toString().substringAfterLast('.')
                        convertedHoldersByClass[ownerSimple]?.contains(expr.nameAsString) == true
                    }
                    is NameExpr -> {
                        if (expr.nameAsString in staticImportedHolders) true
                        else {
                            val enclosingCls = anchor.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.nameAsString
                            enclosingCls != null && convertedHoldersByClass[enclosingCls]?.contains(expr.nameAsString) == true
                        }
                    }
                    else -> false
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "get" && mc.arguments.isEmpty()) {
                        val scope = mc.scope.orElse(null) ?: continue
                        if (isConvertedHolderExpr(scope, mc)) {
                            val line = mc.begin.map { it.line }.orElse(1)
                            mc.replace(scope.clone())
                            u.changed = true
                            changes.add(Change(javaFile, line, "Unwrap converted DeferredHolder.get()", "$scope.get()", scope.toString(), Confidence.HIGH, "neo2fabric.api.deferred-register"))
                            accepted.add("neo2fabric.api.deferred-register")
                        }
                    } else if (mc.nameAsString == "itemMatches" && mc.arguments.size == 1 && isConvertedHolderExpr(mc.arguments[0], mc)) {
                        val line = mc.begin.map { it.line }.orElse(1)
                        val before = mc.toString()
                        mc.setName("isOf")
                        u.changed = true
                        changes.add(Change(javaFile, line, "Retarget ItemStack.itemMatches(converted DeferredItem) to ItemStack.isOf(Item)", before, mc.toString(), Confidence.HIGH, "neo2fabric.api.deferred-register"))
                        accepted.add("neo2fabric.api.deferred-register")
                    }
                }
            }
        }

        // =========================================================================
        // PHASE B2: Finalize imports & write modified units (order-independent!)
        // =========================================================================
        for (u in activeUnits) {
            if (u.refused) continue
            val cu = u.cu
            val javaFile = u.file
            val bodyText = cu.types.joinToString("\n") { it.toString() }
            val unusedMdkBoilerplateImports = setOf(
                "net.neoforged.neoforge.common.NeoForge",
                "net.neoforged.bus.api.IEventBus",
                "net.neoforged.bus.api.SubscribeEvent",
                "net.neoforged.fml.ModContainer",
                "net.neoforged.fml.common.EventBusSubscriber",
                "net.neoforged.fml.config.ModConfig",
                "net.neoforged.fml.event.config.ModConfigEvent",
                "net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent",
                "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent",
                "net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent",
                "net.neoforged.neoforge.event.server.ServerStartingEvent",
                "net.neoforged.neoforge.registries.DeferredBlock",
                "net.neoforged.neoforge.registries.DeferredItem",
                "net.neoforged.neoforge.registries.DeferredHolder",
                "net.neoforged.neoforge.registries.DeferredRegister",
                "net.neoforged.neoforge.registries.NeoForgeRegistries",
            )
            if (cu.imports.removeIf { imp ->
                    !imp.isAsterisk && !imp.isStatic &&
                        (imp.nameAsString in unusedMdkBoilerplateImports || imp.nameAsString.startsWith("net.neoforged.")) &&
                        !Regex("""\b${Regex.escape(imp.nameAsString.substringAfterLast('.'))}\b""").containsMatchIn(bodyText)
                }
            ) {
                u.changed = true
            }
            if (u.changed) {
                cu.imports.removeIf { imp ->
                    val n = imp.nameAsString
                    (imp.isAsterisk && n == "net.neoforged.fml" && "net.neoforged.fml.ModContainer" in u.migratedNeoImports) ||
                        n in u.migratedNeoImports ||
                        (n.startsWith("net.neoforged.neoforge.event.tick.ServerTickEvent") && "net.neoforged.neoforge.event.tick.ServerTickEvent" in u.migratedNeoImports) ||
                        (n.startsWith("net.neoforged.neoforge.event.tick.LevelTickEvent") && "net.neoforged.neoforge.event.tick.LevelTickEvent" in u.migratedNeoImports) ||
                        (n.startsWith("net.neoforged.neoforge.client.event.ClientTickEvent") && "net.neoforged.neoforge.client.event.ClientTickEvent" in u.migratedNeoImports) ||
                        (n.startsWith("net.neoforged.neoforge.client.event.EntityRenderersEvent") && "net.neoforged.neoforge.client.event.EntityRenderersEvent" in u.migratedNeoImports) ||
                        (n.startsWith("net.neoforged.neoforge.client.event.RegisterColorHandlersEvent") && "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent" in u.migratedNeoImports) ||
                        (n.startsWith("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent") && "net.neoforged.neoforge.event.entity.player.PlayerInteractEvent" in u.migratedNeoImports) ||
                        (n.startsWith("net.neoforged.neoforge.event.entity.player.PlayerEvent") && "net.neoforged.neoforge.event.entity.player.PlayerEvent" in u.migratedNeoImports) ||
                        (n.startsWith("net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent") && "net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent" in u.migratedNeoImports) ||
                        (n.startsWith("net.neoforged.neoforge.event.level.BlockEvent") && "net.neoforged.neoforge.event.level.BlockEvent" in u.migratedNeoImports)
                }
                for (imp in u.addedImports) {
                    if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == imp }) {
                        cu.addImport(imp)
                    }
                }
                sdk.stageWrite(root, javaFile, cu.toString())
            } else if (cu.imports.any { it.nameAsString.startsWith("net.neoforged.") }) {
                notes.add(ReportNote("API", "File retains NeoForge imports requiring review: ${info.relativeUnix(javaFile)}"))
            }
        }

        return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
    }

    private fun isBuildTimeOnlyDatagenUnit(cu: CompilationUnit): Boolean {
        val classes = cu.types.filterIsInstance<ClassOrInterfaceDeclaration>()
        if (classes.isEmpty()) return false
        return classes.all { td ->
            val extendsDatagen = td.extendedTypes.any { it.nameAsString in datagenBaseClasses }
            val implCond = td.implementedTypes.any { it.nameAsString == "IConditionBuilder" }
            val subMethods = td.methods.filter { m -> m.annotations.any { it.nameAsString == "SubscribeEvent" } }
            val onlyGatherData = td.annotations.any { it.nameAsString == "EventBusSubscriber" } &&
                subMethods.isNotEmpty() &&
                subMethods.all { m -> m.parameters.singleOrNull()?.typeAsString == "GatherDataEvent" }
            extendsDatagen || implCond || onlyGatherData
        }
    }

    private fun mapConventionTagField(fieldName: String): String? {
        for ((prefix, pathPrefix) in conventionTagPrefixes) {
            if (fieldName.startsWith(prefix)) {
                val tail = fieldName.removePrefix(prefix).lowercase()
                if (tail.isNotEmpty()) return "$pathPrefix$tail"
            }
        }
        return when (fieldName) {
            "INGOTS" -> "ingots"
            "GEMS" -> "gems"
            "NUGGETS" -> "nuggets"
            "ORES" -> "ores"
            "DUSTS" -> "dusts"
            "RODS" -> "rods"
            "RAW_MATERIALS" -> "raw_materials"
            "STORAGE_BLOCKS" -> "storage_blocks"
            "DYES" -> "dyes"
            "CROPS" -> "crops"
            "SEEDS" -> "seeds"
            "FOODS" -> "foods"
            "TOOLS" -> "tools"
            "ARMORS" -> "armors"
            "STONES" -> "stones"
            "COBBLESTONES" -> "cobblestones"
            "OBSIDIANS" -> "obsidians"
            "CHESTS" -> "chests"
            else -> null
        }
    }

    private fun rewriteDistParamCalls(body: BlockStmt, distParam: String, addedImports: MutableSet<String>) {
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            val sc = mc.scope.orElse(null) as? NameExpr ?: continue
            if (sc.nameAsString != distParam || mc.arguments.isNotEmpty()) continue
            when (mc.nameAsString) {
                "isClient" -> {
                    mc.replace(Java21Parser.parseExpression("(FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT)"))
                    addedImports.add("net.fabricmc.loader.api.FabricLoader")
                    addedImports.add("net.fabricmc.api.EnvType")
                }
                "isDedicatedServer" -> {
                    mc.replace(Java21Parser.parseExpression("(FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER)"))
                    addedImports.add("net.fabricmc.loader.api.FabricLoader")
                    addedImports.add("net.fabricmc.api.EnvType")
                }
            }
        }
    }

    private fun isOnlyConfigScreenRegistration(stmt: com.github.javaparser.ast.stmt.Statement, containerParam: String): Boolean {
        val stmts = if (stmt.isBlockStmt) stmt.asBlockStmt().statements else listOf(stmt)
        if (stmts.size != 1) return false
        val mc = (stmts[0] as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
        val sc = mc.scope.orElse(null)?.toString()
        return sc == containerParam && mc.nameAsString == "registerExtensionPoint" &&
            mc.arguments.firstOrNull()?.toString() == "IConfigScreenFactory.class"
    }

    private fun enclosingClassJvmFqn(pkgName: String, td: ClassOrInterfaceDeclaration): String {
        val chain = mutableListOf(td.nameAsString)
        var cur = td.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) chain.add(cur.nameAsString)
            cur = cur.parentNode.orElse(null)
        }
        chain.reverse()
        val rel = chain.joinToString("$")
        return if (pkgName.isEmpty()) rel else "$pkgName.$rel"
    }

    private fun checkExplicitRefusals(
        cu: CompilationUnit,
        javaFile: Path,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        var refused = false
        for (imp in cu.imports) {
            val n = imp.nameAsString
            val line = imp.begin.map { it.line }.orElse(1)
            when {
                n in capabilityTypes || n.startsWith("net.neoforged.neoforge.capabilities.") -> {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-capabilities", javaFile, line, "[NON_LOSSLESS_FEATURE] NeoForge capability API '$n' has no lossless generic Fabric equivalent; migrate explicitly to Fabric Transfer API or custom API."))
                    refused = true
                }
                n in attachmentTypes || n.startsWith("net.neoforged.neoforge.attachment.") -> {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-attachments", javaFile, line, "[NON_LOSSLESS_FEATURE] NeoForge Data Attachment API '$n' has no lossless generic Fabric equivalent; migrate explicitly to Fabric Data Attachment API or Cardinal Components."))
                    refused = true
                }
                n == "net.neoforged.bus.api.EventPriority" -> {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-eventbus-priority", javaFile, line, "[NON_LOSSLESS_FEATURE] NeoForge EventPriority ordering has no lossless equivalent in Fabric event callbacks."))
                    refused = true
                }
                n == "net.neoforged.bus.api.ICancellableEvent" -> {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-custom-event", javaFile, line, "[NON_LOSSLESS_FEATURE] NeoForge ICancellableEvent has no lossless automatic Fabric equivalent."))
                    refused = true
                }
                n == "net.neoforged.neoforge.common.extensions.IMenuTypeExtension" || n == "net.neoforged.neoforge.network.IContainerFactory" -> {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-extended-menu", javaFile, line, "[NON_LOSSLESS_FEATURE] NeoForge $n passes raw RegistryFriendlyByteBuf opening data without a typed Fabric ExtendedScreenHandlerType PacketCodec."))
                    refused = true
                }
                n == "net.neoforged.neoforge.network.registration.HandlerThread" ||
                    n == "net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent" ||
                    n == "net.neoforged.neoforge.network.configuration.ICustomConfigurationTask" -> {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-networking", javaFile, line, "[NON_LOSSLESS_FEATURE] NeoForge $n has no lossless generic Fabric Play networking equivalent."))
                    refused = true
                }
            }
        }

        for (ann in cu.findAll(AnnotationExpr::class.java)) {
            if (ann.nameAsString == "SubscribeEvent" && ann.isNormalAnnotationExpr) {
                val pairs = ann.asNormalAnnotationExpr().pairs
                if (pairs.any { it.nameAsString == "priority" || it.nameAsString == "receiveCanceled" }) {
                    val line = ann.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-eventbus-priority", javaFile, line, "[NON_LOSSLESS_FEATURE] @SubscribeEvent priority/receiveCanceled has no lossless Fabric equivalent."))
                    refused = true
                }
            }
        }

        for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.extendedTypes.any { it.nameAsString == "Event" || it.nameWithScope == "net.neoforged.bus.api.Event" }) {
                if (cu.imports.any { it.nameAsString == "net.neoforged.bus.api.Event" } ||
                    td.extendedTypes.any { it.nameWithScope == "net.neoforged.bus.api.Event" }
                ) {
                    val line = td.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-custom-event", javaFile, line, "[NON_LOSSLESS_FEATURE] Custom NeoForge Event subclass '${td.nameAsString}' has no lossless automatic Fabric equivalent."))
                    refused = true
                }
            }
            val mixinAnn = td.annotations.firstOrNull { it.nameAsString == "Mixin" } ?: continue
            val expr = when {
                mixinAnn.isSingleMemberAnnotationExpr -> mixinAnn.asSingleMemberAnnotationExpr().memberValue
                mixinAnn.isNormalAnnotationExpr -> mixinAnn.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == "value" }?.value
                else -> null
            } ?: continue
            val items = if (expr.isArrayInitializerExpr) expr.asArrayInitializerExpr().values else listOf(expr)
            for (item in items) {
                val ce = item as? ClassExpr ?: continue
                val t = ce.type as? ClassOrInterfaceType ?: continue
                val full = t.nameWithScope
                val imported = cu.imports.firstOrNull { !it.isAsterisk && it.nameAsString.endsWith(".$full") }?.nameAsString
                val fqn = if (full.contains('.')) full else imported
                if (fqn != null && fqn.startsWith("net.neoforged.")) {
                    val line = ce.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-neoforge-mixin", javaFile, line, "[UNSUPPORTED_LOADER_API] Mixin targets NeoForge-exclusive class '$fqn', which does not exist on Fabric."))
                    refused = true
                }
            }
        }
        return refused
    }

    private data class DeferredConversionResult(
        val regFields: Map<String, DeferredRegInfo>,
        val holderFieldNames: Set<String>,
        val convertedBusMethodNames: Set<String> = emptySet(),
        val unwrappedAnyTypes: Boolean = false,
    )

    private fun unwrapDeferredHolderTypeName(typeStr: String): String? {
        val raw = typeStr.trim()
        val prefixes = listOf("DeferredBlock<", "DeferredItem<", "DeferredHolder<")
        if (prefixes.none { raw.startsWith(it) } || !raw.endsWith(">")) return null
        val inside = raw.substringAfter('<').substringBeforeLast('>')
        val inner = if (raw.startsWith("DeferredHolder<")) {
            var depth = 0
            var splitIdx = -1
            for (i in inside.indices) {
                when (inside[i]) {
                    '<' -> depth++
                    '>' -> depth--
                    ',' -> if (depth == 0) splitIdx = i
                }
            }
            if (splitIdx < 0) return null
            inside.substring(splitIdx + 1).trim()
        } else {
            inside.trim()
        }
        // Wildcard type arguments (e.g. `? extends Item`) cannot be used as standalone variable/parameter/return types.
        if (inner.isEmpty() || inner.startsWith("?")) return null
        return inner
    }

    private fun unwrapRegisterLambda(expr: Expression, idExpr: String): String {
        if (expr is LambdaExpr && expr.parameters.size == 1) {
            val pName = expr.parameters[0].nameAsString
            val clonedBody = expr.body.clone()
            for (ne in clonedBody.findAll(NameExpr::class.java).toList()) {
                if (ne.nameAsString == pName) {
                    ne.replace(Java21Parser.parseExpression(idExpr))
                }
            }
            return when (clonedBody) {
                is ExpressionStmt -> clonedBody.expression.toString()
                is BlockStmt -> {
                    val singleRet = clonedBody.statements.singleOrNull() as? ReturnStmt
                    if (singleRet != null && singleRet.expression.isPresent) singleRet.expression.get().toString()
                    else unwrapZeroArgLambda(expr.toString())
                }
                else -> unwrapZeroArgLambda(expr.toString())
            }
        }
        return unwrapSupplierExpr(expr)
    }

    private fun unwrapSupplierExpr(expr: Expression): String {
        return when {
            expr is LambdaExpr && expr.parameters.isEmpty() -> unwrapZeroArgLambda(expr.toString())
            expr is MethodReferenceExpr && expr.identifier == "new" -> "new ${expr.scope}()"
            expr is MethodReferenceExpr -> "${expr.scope}.${expr.identifier}()"
            else -> "($expr).get()"
        }
    }

    private fun convertDeferredRegistersInClass(
        td: ClassOrInterfaceDeclaration,
        defaultModIdExpr: String,
        isModClass: Boolean,
        addedImports: MutableSet<String>,
        migratedNeoImports: MutableSet<String>,
        javaFile: Path,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ): DeferredConversionResult {
        val registerFields = linkedMapOf<String, DeferredRegInfo>()
        val toRemove = mutableListOf<FieldDeclaration>()

        for (fd in td.fields) {
            val v = fd.variables.firstOrNull() ?: continue
            val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
            val scope = init.scope.map { it.toString() }.orElse("")
            if (scope != "DeferredRegister") continue
            val (regRef, modIdArg) = when (init.nameAsString) {
                in deferredRegisterMap -> {
                    val reg = deferredRegisterMap[init.nameAsString]!!
                    val modArg = init.arguments.lastOrNull()?.toString() ?: defaultModIdExpr
                    reg to modArg
                }
                "create" -> {
                    val firstArg = init.arguments.firstOrNull()?.toString().orEmpty()
                    val key = firstArg.substringAfterLast('.')
                    val reg = registryFieldMap[key]
                        ?: sdk.mappingTable.resolveBuiltInRegistryField(key)?.let { "Registries.$it" }
                        ?: continue
                    val modArg = init.arguments.getOrNull(1)?.toString() ?: defaultModIdExpr
                    reg to modArg
                }
                else -> continue
            }
            registerFields[v.nameAsString] = DeferredRegInfo(regRef, modIdArg)
            toRemove.add(fd)
        }

        if (registerFields.isNotEmpty()) {
            addedImports.add("net.minecraft.registry.Registry")
            addedImports.add("net.minecraft.registry.Registries")
            addedImports.add("net.minecraft.util.Identifier")
        }

        val holderFieldNames = linkedSetOf<String>()
        for (fd in td.fields) {
            if (fd in toRemove) continue
            val v = fd.variables.firstOrNull() ?: continue
            val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
            val scope = init.scope.map { it.toString() }.orElse("")
            val regInfo = registerFields[scope] ?: continue
            val entryNameExpr = init.arguments.firstOrNull() ?: continue
            val valueExpr = when (init.nameAsString) {
                "register" -> {
                    val supplierArg = init.arguments.getOrNull(1) ?: continue
                    unwrapRegisterLambda(supplierArg, "Identifier.of(${regInfo.modIdExpr}, $entryNameExpr)")
                }
                "registerSimpleItem" -> {
                    addedImports.add("net.minecraft.item.Item")
                    val props = init.arguments.getOrNull(1)?.toString() ?: "new Item.Settings()"
                    "new Item($props)"
                }
                "registerItem" -> {
                    val factory = init.arguments.getOrNull(1) ?: continue
                    val props = init.arguments.getOrNull(2)?.toString() ?: "new Item.Settings()"
                    if (init.arguments.size == 2) addedImports.add("net.minecraft.item.Item")
                    applyFactoryWithArg(factory, props)
                }
                "registerSimpleBlock" -> {
                    addedImports.add("net.minecraft.block.Block")
                    val props = init.arguments.getOrNull(1)?.toString() ?: continue
                    "new Block($props)"
                }
                "registerBlock" -> {
                    val factory = init.arguments.getOrNull(1) ?: continue
                    val props = init.arguments.getOrNull(2)?.toString() ?: continue
                    applyFactoryWithArg(factory, props)
                }
                "registerSimpleBlockItem" -> {
                    addedImports.add("net.minecraft.item.BlockItem")
                    addedImports.add("net.minecraft.item.Item")
                    when (init.arguments.size) {
                        2 -> "new BlockItem(${init.arguments[1]}, new Item.Settings())"
                        3 -> "new BlockItem(${init.arguments[1]}, ${init.arguments[2]})"
                        else -> continue
                    }
                }
                else -> continue
            }

            val typeName = fd.elementType.asString()
            val isRegistryEntryField = typeName.startsWith("RegistryEntry<") || typeName.startsWith("Holder<")
            val line = fd.begin.map { it.line }.orElse(1)
            if (isRegistryEntryField) {
                // Keep RegistryEntry<T> / Holder<T> field type and emit Registry.registerReference(...)!
                val newInit = "Registry.registerReference(${regInfo.registryRef}, Identifier.of(${regInfo.modIdExpr}, $entryNameExpr), $valueExpr)"
                v.setInitializer(Java21Parser.parseExpression(newInit))
                changes.add(Change(javaFile, line, "Convert DeferredRegister RegistryEntry '${v.nameAsString}' to Registry.registerReference", init.toString(), newInit, Confidence.HIGH, "neo2fabric.api.deferred-register"))
                accepted.add("neo2fabric.api.deferred-register")
            } else {
                val innerType = if (typeName.contains('<') && typeName.endsWith('>')) {
                    typeName.substringAfter('<').substringBeforeLast('>').substringAfterLast(',').trim()
                } else {
                    when (regInfo.registryRef) {
                        "Registries.ITEM" -> "Item"
                        "Registries.BLOCK" -> "Block"
                        else -> "Object"
                    }
                }
                val newInit = "Registry.register(${regInfo.registryRef}, Identifier.of(${regInfo.modIdExpr}, $entryNameExpr), $valueExpr)"
                v.setType(innerType)
                v.setInitializer(Java21Parser.parseExpression(newInit))
                holderFieldNames.add(v.nameAsString)
                changes.add(Change(javaFile, line, "Convert DeferredRegister entry '${v.nameAsString}' to Registry.register", init.toString(), newInit, Confidence.HIGH, "neo2fabric.api.deferred-register"))
                accepted.add("neo2fabric.api.deferred-register")
            }
        }

        // Also convert statement-level `REG.register(name, () -> expr);` calls inside static blocks / methods
        for (es in td.findAll(ExpressionStmt::class.java).toList()) {
            val mc = es.expression as? MethodCallExpr ?: continue
            val sc = mc.scope.orElse(null)?.toString() ?: continue
            val regInfo = registerFields[sc] ?: continue
            if (mc.nameAsString != "register" || mc.arguments.size != 2) continue
            val nameExpr = mc.arguments[0]
            val supplierCode = unwrapZeroArgLambda(mc.arguments[1].toString())
            val line = es.begin.map { it.line }.orElse(1)
            val parsedVal = runCatching { Java21Parser.parseExpression(supplierCode) }.getOrNull() as? MethodCallExpr
            val valScope = parsedVal?.scope?.map { it.toString() }?.orElse("")
            if (parsedVal != null && parsedVal.nameAsString == "registerByClass" && parsedVal.arguments.size == 2 &&
                (valScope == "ArgumentTypes" || valScope == "ArgumentTypeInfos")
            ) {
                val clsArg = parsedVal.arguments[0]
                val serArg = parsedVal.arguments[1]
                val repl = "ArgumentTypeRegistry.registerArgumentType(Identifier.of(${regInfo.modIdExpr}, $nameExpr), $clsArg, $serArg);"
                es.replace(Java21Parser.parseStatement(repl))
                addedImports.add("net.fabricmc.fabric.api.command.v2.ArgumentTypeRegistry")
                changes.add(Change(javaFile, line, "Convert DeferredRegister ArgumentTypeInfos.registerByClass to Fabric ArgumentTypeRegistry", mc.toString(), repl, Confidence.HIGH, "neo2fabric.api.deferred-register"))
                accepted.add("neo2fabric.api.deferred-register")
            } else {
                val repl = "Registry.register(${regInfo.registryRef}, Identifier.of(${regInfo.modIdExpr}, $nameExpr), $supplierCode);"
                es.replace(Java21Parser.parseStatement(repl))
                changes.add(Change(javaFile, line, "Convert statement-level DeferredRegister.register to Registry.register", mc.toString(), repl, Confidence.HIGH, "neo2fabric.api.deferred-register"))
                accepted.add("neo2fabric.api.deferred-register")
            }
        }

        // Convert helper methods using DeferredBlock<T> / DeferredItem<T> / DeferredHolder<R, T>
        // (e.g. registerBlock(String, Supplier<T>) / registerBlockItem(String, DeferredBlock<T>))
        var unwrappedAnyTypes = false
        for (m in td.methods) {
            unwrapDeferredHolderTypeName(m.typeAsString)?.let { unwrapped ->
                m.setType(unwrapped)
                unwrappedAnyTypes = true
            }
            val unwrappedParams = mutableSetOf<String>()
            for (p in m.parameters) {
                unwrapDeferredHolderTypeName(p.typeAsString)?.let { unwrapped ->
                    p.setType(unwrapped)
                    unwrappedParams.add(p.nameAsString)
                    unwrappedAnyTypes = true
                }
            }
            val returnsSupplier = m.typeAsString.trim().startsWith("Supplier<")
            val mBody = m.body.orElse(null) ?: continue
            if (returnsSupplier) {
                for (ret in mBody.findAll(ReturnStmt::class.java).toList()) {
                    val mc = ret.expression.orElse(null) as? MethodCallExpr ?: continue
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    val regInfo = registerFields[sc.nameAsString] ?: continue
                    if (mc.nameAsString != "register" || mc.arguments.size != 2) continue
                    val nameExpr = mc.arguments[0]
                    val valCode = unwrapRegisterLambda(mc.arguments[1], "Identifier.of(${regInfo.modIdExpr}, $nameExpr)")
                    val line = ret.begin.map { it.line }.orElse(1)
                    val replBlock = "{ var _mpReg = Registry.register(${regInfo.registryRef}, Identifier.of(${regInfo.modIdExpr}, $nameExpr), $valCode); return () -> _mpReg; }"
                    ret.replace(Java21Parser.parseStatement(replBlock))
                    changes.add(Change(javaFile, line, "Convert DeferredRegister.register in Supplier helper '${m.nameAsString}' to eager Registry.register + Supplier", mc.toString(), replBlock, Confidence.HIGH, "neo2fabric.api.deferred-register"))
                    accepted.add("neo2fabric.api.deferred-register")
                }
            }
            for (vde in mBody.findAll(com.github.javaparser.ast.expr.VariableDeclarationExpr::class.java).toList()) {
                unwrapDeferredHolderTypeName(vde.elementType.asString())?.let { unwrapped ->
                    vde.variables.forEach { v ->
                        v.setType(unwrapped)
                        unwrappedParams.add(v.nameAsString)
                    }
                }
            }
            for (mc in mBody.findAll(MethodCallExpr::class.java).toList()) {
                val sc = mc.scope.orElse(null)
                if (mc.nameAsString == "get" && mc.arguments.isEmpty() && sc is NameExpr && sc.nameAsString in unwrappedParams) {
                    mc.replace(sc.clone())
                    continue
                }
                val regInfo = if (sc is NameExpr) registerFields[sc.nameAsString] else null
                if (regInfo != null && mc.nameAsString == "register" && mc.arguments.size == 2) {
                    val nameExpr = mc.arguments[0]
                    val valCode = unwrapSupplierExpr(mc.arguments[1])
                    val line = mc.begin.map { it.line }.orElse(1)
                    val repl = "Registry.register(${regInfo.registryRef}, Identifier.of(${regInfo.modIdExpr}, $nameExpr), $valCode)"
                    mc.replace(Java21Parser.parseExpression(repl))
                    changes.add(Change(javaFile, line, "Convert DeferredRegister.register in helper '${m.nameAsString}' to Registry.register", mc.toString(), repl, Confidence.HIGH, "neo2fabric.api.deferred-register"))
                    accepted.add("neo2fabric.api.deferred-register")
                }
            }
        }

        // Unwrap any remaining DeferredBlock<T> / DeferredItem<T> / DeferredHolder<R, T> fields initialized via local helpers
        for (fd in td.fields) {
            if (fd in toRemove) continue
            val unwrapped = unwrapDeferredHolderTypeName(fd.elementType.asString()) ?: continue
            for (v in fd.variables) {
                v.setType(unwrapped)
                holderFieldNames.add(v.nameAsString)
            }
        }

        // Wrap unwrapped holder field names used directly inside Supplier<...> / List<Supplier<...>> field initializers
        if (holderFieldNames.isNotEmpty()) {
            for (fd in td.fields) {
                if (fd in toRemove) continue
                if (!fd.elementType.asString().contains("Supplier<")) continue
                for (v in fd.variables) {
                    val init = v.initializer.orElse(null) ?: continue
                    for (ne in init.findAll(NameExpr::class.java).toList()) {
                        if (ne.nameAsString !in holderFieldNames) continue
                        val parent = ne.parentNode.orElse(null)
                        if (parent is MethodCallExpr && parent.scope.orElse(null) === ne) continue
                        ne.replace(Java21Parser.parseExpression("() -> ${ne.nameAsString}"))
                    }
                }
            }
        }

        toRemove.forEach { it.remove() }

        // Rewrite helper `public static void register/init(IEventBus eventBus) { ITEMS.register(eventBus); }` -> 0-arg `{}`
        var convertedExistingRegister = false
        val convertedBusMethods = linkedSetOf<String>()
        for (m in td.methods) {
            if (m.isStatic && m.parameters.size == 1 && m.parameters[0].typeAsString == "IEventBus") {
                val b = m.body.orElse(null) ?: continue
                if (b.statements.isEmpty()) continue
                val paramName = m.parameters[0].nameAsString
                val onlyRegCalls = b.statements.all { st ->
                    val mc = (st as? ExpressionStmt)?.expression as? MethodCallExpr ?: return@all false
                    val sc = mc.scope.orElse(null)?.toString() ?: return@all false
                    sc in registerFields && mc.nameAsString == "register" && mc.arguments.size == 1 && mc.arguments[0].toString() == paramName
                }
                if (onlyRegCalls) {
                    m.setParameters(NodeList())
                    b.statements.clear()
                    migratedNeoImports.add("net.neoforged.bus.api.IEventBus")
                    convertedBusMethods.add(m.nameAsString)
                    if (m.nameAsString == "register") convertedExistingRegister = true
                }
            }
        }

        if (!isModClass && registerFields.isNotEmpty() && !convertedExistingRegister &&
            td.methods.none { it.nameAsString == "register" && it.parameters.isEmpty() }
        ) {
            val trigger = td.addMethod("register", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
            trigger.setBody(BlockStmt())
        }

        return DeferredConversionResult(registerFields.toMap(), holderFieldNames, convertedBusMethods, unwrappedAnyTypes)
    }

    private fun applyFactoryWithArg(factory: Expression, argCode: String): String {
        if (factory is MethodReferenceExpr && factory.identifier == "new") {
            return "new ${factory.scope}($argCode)"
        }
        return "($factory).apply($argCode)"
    }

    private fun unwrapZeroArgLambda(raw: String): String {
        val t = raw.trim()
        return if (t.startsWith("() ->")) t.removePrefix("() ->").trim() else t
    }

    private fun stripDatagenInheritanceKeepConstants(dg: ParsedUnit): Boolean {
        var stripped = false
        for (td in dg.cu.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
            val hadDatagenExt = td.extendedTypes.any { it.nameAsString in datagenBaseClasses }
            if (!hadDatagenExt) continue
            val hasStaticField = td.fields.any { it.isStatic }
            if (!hasStaticField) continue
            td.extendedTypes.clear()
            td.implementedTypes.removeIf { it.nameAsString == "IConditionBuilder" }
            for (ctor in td.constructors.toList()) {
                ctor.remove()
            }
            for (m in td.methods.toList()) {
                if (m.annotations.any { it.nameAsString == "Override" } || m.nameAsString in setOf("addTags", "registerModels", "addTranslations", "buildRecipes", "registerStatesAndModels")) {
                    m.remove()
                }
            }
            stripped = true
        }
        if (stripped) {
            dg.cu.imports.removeIf { imp ->
                val n = imp.nameAsString
                n.startsWith("net.neoforged.neoforge.common.data.") ||
                    n.startsWith("net.neoforged.neoforge.client.model.generators.") ||
                    n == "net.minecraft.data.DataOutput" ||
                    n == "net.minecraft.data.PackOutput" ||
                    n == "net.minecraft.registry.RegistryWrapper" ||
                    n == "net.minecraft.core.HolderLookup" ||
                    n == "java.util.concurrent.CompletableFuture" ||
                    n == "net.minecraft.block.Blocks"
            }
            dg.changed = true
        }
        return stripped
    }

    private fun processModCtorStatements(
        stmts: List<Statement>,
        td: ClassOrInterfaceDeclaration,
        ownerUnit: ParsedUnit,
        activeUnits: List<ParsedUnit>,
        busParamName: String?,
        containerParamName: String?,
        ownRegNames: Set<String>,
        convertedHelperClassesWithRegister: Set<String>,
        convertedBusHelpers: Set<Pair<String, String>>,
        defaultModId: String,
        configBridgeFqn: String?,
        netBridgeFqn: String?,
        configHandlersByClass: Map<String, ConfigHandlerInfo>,
        initStmts: MutableList<String>,
        notes: MutableList<ReportNote>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        val javaFile = ownerUnit.file
        for (stmt in stmts) {
            if (stmt is IfStmt) {
                if (containerParamName != null && isOnlyConfigScreenRegistration(stmt.thenStmt, containerParamName) && stmt.elseStmt.isEmpty) {
                    ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.client.gui.IConfigScreenFactory")
                    ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.client.gui.ConfigurationScreen")
                    notes.add(ReportNote("ConfigGUI", "Omitted NeoForge-only built-in IConfigScreenFactory/ConfigurationScreen registration in ${td.nameAsString} (TOML config file remains active)."))
                    continue
                }
                val thenSrc = if (stmt.thenStmt.isBlockStmt) stmt.thenStmt.asBlockStmt().statements else listOf(stmt.thenStmt)
                val transformedThen = mutableListOf<String>()
                processModCtorStatements(
                    stmts = thenSrc,
                    td = td,
                    ownerUnit = ownerUnit,
                    activeUnits = activeUnits,
                    busParamName = busParamName,
                    containerParamName = containerParamName,
                    ownRegNames = ownRegNames,
                    convertedHelperClassesWithRegister = convertedHelperClassesWithRegister,
                    convertedBusHelpers = convertedBusHelpers,
                    defaultModId = defaultModId,
                    configBridgeFqn = configBridgeFqn,
                    netBridgeFqn = netBridgeFqn,
                    configHandlersByClass = configHandlersByClass,
                    initStmts = transformedThen,
                    notes = notes,
                    refusals = refusals,
                    accepted = accepted,
                )
                val transformedElse = mutableListOf<String>()
                if (stmt.elseStmt.isPresent) {
                    val es = stmt.elseStmt.get()
                    val elseSrc = if (es.isBlockStmt) es.asBlockStmt().statements else listOf(es)
                    processModCtorStatements(
                        stmts = elseSrc,
                        td = td,
                        ownerUnit = ownerUnit,
                        activeUnits = activeUnits,
                        busParamName = busParamName,
                        containerParamName = containerParamName,
                        ownRegNames = ownRegNames,
                        convertedHelperClassesWithRegister = convertedHelperClassesWithRegister,
                        convertedBusHelpers = convertedBusHelpers,
                        defaultModId = defaultModId,
                        configBridgeFqn = configBridgeFqn,
                        netBridgeFqn = netBridgeFqn,
                        configHandlersByClass = configHandlersByClass,
                        initStmts = transformedElse,
                        notes = notes,
                        refusals = refusals,
                        accepted = accepted,
                    )
                }
                if (transformedThen.isNotEmpty() || transformedElse.isNotEmpty()) {
                    val thenCode = transformedThen.joinToString("\n")
                    val elseCode = if (transformedElse.isNotEmpty()) " else {\n${transformedElse.joinToString("\n")}\n}" else ""
                    initStmts.add("if (${stmt.condition}) {\n$thenCode\n}$elseCode")
                }
                continue
            }

            val exprStmt = stmt as? ExpressionStmt
            val mc = exprStmt?.expression as? MethodCallExpr
            if (mc != null) {
                val scopeStr = mc.scope.map { it.toString() }.orElse("")
                when {
                    containerParamName != null && scopeStr == containerParamName && mc.nameAsString == "registerConfig" && configBridgeFqn != null -> {
                        ownerUnit.addedImports.add(configBridgeFqn)
                        val argsStr = mc.arguments.joinToString(", ") { it.toString() }
                        initStmts.add("ModPorterConfigSpec.register(\"$defaultModId\", $argsStr);")
                        continue
                    }
                    containerParamName != null && scopeStr == containerParamName && mc.nameAsString == "registerExtensionPoint" &&
                        mc.arguments.firstOrNull()?.toString() == "IConfigScreenFactory.class" -> {
                        ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.client.gui.IConfigScreenFactory")
                        ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.client.gui.ConfigurationScreen")
                        notes.add(ReportNote("ConfigGUI", "Omitted NeoForge-only IConfigScreenFactory registration in ${td.nameAsString}."))
                        continue
                    }
                    busParamName != null && scopeStr == busParamName && mc.nameAsString == "register" &&
                        mc.arguments.size == 1 && mc.arguments[0] is ClassExpr && configBridgeFqn != null -> {
                        val targetCls = (mc.arguments[0] as ClassExpr).type.asString().substringAfterLast('.')
                        val handlerInfo = configHandlersByClass[targetCls]
                        if (handlerInfo != null) {
                            ownerUnit.addedImports.add(configBridgeFqn)
                            for (lm in handlerInfo.loadingMethods) {
                                initStmts.add("ModPorterConfigSpec.addLoadingListener($targetCls::$lm);")
                            }
                            for (rm in handlerInfo.reloadingMethods) {
                                initStmts.add("ModPorterConfigSpec.addReloadingListener($targetCls::$rm);")
                            }
                            continue
                        }
                    }
                    busParamName != null && (scopeStr.ifEmpty { td.nameAsString } to mc.nameAsString) in convertedBusHelpers &&
                        mc.arguments.isNotEmpty() &&
                        mc.arguments.all { it.toString() == busParamName || (containerParamName != null && it.toString() == containerParamName) } -> {
                        val callStmt = if (scopeStr.isEmpty()) "${mc.nameAsString}();" else "$scopeStr.${mc.nameAsString}();"
                        if (callStmt !in initStmts) initStmts.add(callStmt)
                        continue
                    }
                    mc.nameAsString == "register" && busParamName != null &&
                        mc.arguments.size == 1 && mc.arguments[0].toString() == busParamName -> {
                        if (scopeStr in ownRegNames) {
                            // Same @Mod class: static fields run on entrypoint load
                        } else if (scopeStr in convertedHelperClassesWithRegister) {
                            val callStmt = "$scopeStr.register();"
                            if (callStmt !in initStmts) initStmts.add(callStmt)
                        } else if (scopeStr.contains('.')) {
                            val ownerCls = scopeStr.substringBeforeLast('.')
                            val callStmt = "$ownerCls.register();"
                            if (callStmt !in initStmts) initStmts.add(callStmt)
                        }
                        continue
                    }
                    busParamName != null && scopeStr == busParamName && mc.nameAsString == "addListener" -> {
                        if (convertAddListenerCall(td, ownerUnit, activeUnits, mc, initStmts, refusals, accepted, configBridgeFqn, netBridgeFqn)) {
                            accepted.add("neo2fabric.api.event-bridge")
                        } else {
                            val line = mc.begin.map { it.line }.orElse(1)
                            refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported modEventBus.addListener(...) expression: $mc"))
                        }
                        continue
                    }
                    scopeStr == "NeoForge.EVENT_BUS" && mc.nameAsString == "addListener" -> {
                        ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                        if (convertAddListenerCall(td, ownerUnit, activeUnits, mc, initStmts, refusals, accepted, configBridgeFqn, netBridgeFqn)) {
                            accepted.add("neo2fabric.api.event-bridge")
                        } else {
                            val line = mc.begin.map { it.line }.orElse(1)
                            refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported NeoForge.EVENT_BUS.addListener(...) expression: $mc"))
                        }
                        continue
                    }
                    scopeStr == "NeoForge.EVENT_BUS" && mc.nameAsString == "register" -> {
                        ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                        val targetArg = mc.arguments.firstOrNull()
                        val targetExpr = targetArg?.toString()
                        if (targetExpr == "this") {
                            convertSubscribedMethods(td, ownerUnit, ownerUnit, null, initStmts, refusals, accepted, configBridgeFqn, netBridgeFqn, activeUnits)
                        } else if (targetArg is ClassExpr) {
                            val targetSimple = targetArg.type.asString().substringAfterLast('.')
                            val match = activeUnits.firstNotNullOfOrNull { candUnit ->
                                if (candUnit.refused) null
                                else candUnit.cu.findAll(ClassOrInterfaceDeclaration::class.java)
                                    .firstOrNull { it.nameAsString == targetSimple }
                                    ?.let { candUnit to it }
                            }
                            if (match != null) {
                                val (candUnit, candTd) = match
                                val subStmts = mutableListOf<String>()
                                convertSubscribedMethods(candTd, candUnit, ownerUnit, "$targetSimple.", subStmts, refusals, accepted, configBridgeFqn, netBridgeFqn, activeUnits)
                                if (subStmts.isNotEmpty()) {
                                    candUnit.changed = true
                                    initStmts.addAll(subStmts)
                                } else {
                                    val line = mc.begin.map { it.line }.orElse(1)
                                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "No convertible @SubscribeEvent handlers found on '$targetSimple' for NeoForge.EVENT_BUS.register($targetArg)."))
                                }
                            } else {
                                val line = mc.begin.map { it.line }.orElse(1)
                                refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported NeoForge.EVENT_BUS.register($targetExpr) call; register explicit handlers."))
                            }
                        } else if (targetArg is ObjectCreationExpr) {
                            val targetSimple = targetArg.type.nameAsString
                            val match = activeUnits.firstNotNullOfOrNull { candUnit ->
                                if (candUnit.refused) null
                                else candUnit.cu.findAll(ClassOrInterfaceDeclaration::class.java)
                                    .firstOrNull { it.nameAsString == targetSimple }
                                    ?.let { candUnit to it }
                            }
                            if (match != null) {
                                val (candUnit, candTd) = match
                                val varName = "_mpListener${initStmts.size + 1}"
                                val subStmts = mutableListOf<String>()
                                convertSubscribedMethods(candTd, candUnit, ownerUnit, "$varName.", subStmts, refusals, accepted, configBridgeFqn, netBridgeFqn)
                                if (subStmts.isNotEmpty()) {
                                    candUnit.changed = true
                                    initStmts.add("var $varName = $targetArg;")
                                    initStmts.addAll(subStmts)
                                } else {
                                    val line = mc.begin.map { it.line }.orElse(1)
                                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "No convertible @SubscribeEvent handlers found on '$targetSimple' for NeoForge.EVENT_BUS.register($targetArg)."))
                                }
                            } else {
                                val line = mc.begin.map { it.line }.orElse(1)
                                refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported NeoForge.EVENT_BUS.register($targetExpr) call; register explicit handlers."))
                            }
                        } else {
                            val line = mc.begin.map { it.line }.orElse(1)
                            refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported NeoForge.EVENT_BUS.register($targetExpr) call; register explicit handlers."))
                        }
                        continue
                    }
                }
            }
            initStmts.add(stmt.toString())
        }
    }

    private fun convertInlineEventLambda(
        ownerUnit: ParsedUnit,
        eventType: String,
        handlerArg: LambdaExpr,
        initStmts: MutableList<String>,
    ): Boolean {
        if (handlerArg.parameters.size != 1) return false
        val pName = handlerArg.parameters[0].nameAsString
        val bodyBlock = if (handlerArg.body.isBlockStmt) {
            handlerArg.body.asBlockStmt().clone()
        } else {
            BlockStmt().apply { addStatement(handlerArg.body.clone()) }
        }
        return when {
            eventType in setOf("FMLCommonSetupEvent", "FMLClientSetupEvent", "FMLLoadCompleteEvent") -> {
                for (stmt in bodyBlock.findAll(ExpressionStmt::class.java).toList()) {
                    val mc = stmt.expression as? MethodCallExpr ?: continue
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "enqueueWork" && mc.arguments.size == 1) {
                        val arg = mc.arguments[0]
                        if (arg is LambdaExpr && arg.parameters.isEmpty()) {
                            stmt.replace(arg.body.clone())
                        } else if (arg is MethodReferenceExpr) {
                            stmt.setExpression(Java21Parser.parseExpression("${arg.scope}.${arg.identifier}()"))
                        } else {
                            stmt.setExpression(Java21Parser.parseExpression("($arg).run()"))
                        }
                    }
                }
                if (hasRemainingEventRefs(bodyBlock, pName)) return false
                ownerUnit.migratedNeoImports.add("net.neoforged.fml.event.lifecycle.$eventType")
                for (st in bodyBlock.statements) initStmts.add(st.toString())
                true
            }
            eventType in lifecycleEventMap -> {
                val (hook, fqn) = lifecycleEventMap[eventType]!!
                val safeParam = if (bodyBlock.toString().contains("server")) "_mpServer" else "server"
                rewriteEventGetters(bodyBlock, pName, mapOf("getServer" to safeParam))
                if (hasRemainingEventRefs(bodyBlock, pName)) return false
                ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.event.server.$eventType")
                ownerUnit.addedImports.add(fqn)
                initStmts.add("$hook.register($safeParam -> $bodyBlock);")
                true
            }
            eventType in tickEventMap -> {
                val (hook, fqn) = tickEventMap[eventType]!!
                val isClient = eventType.startsWith("ClientTickEvent")
                val isLevel = eventType.startsWith("LevelTickEvent")
                val safeParam = when {
                    isClient -> "_mpClient"
                    isLevel -> "_mpWorld"
                    else -> "_mpServer"
                }
                if (isLevel) {
                    rewriteEventGetters(bodyBlock, pName, mapOf("getLevel" to safeParam))
                } else if (!isClient) {
                    rewriteEventGetters(bodyBlock, pName, mapOf("getServer" to safeParam))
                }
                if (hasRemainingEventRefs(bodyBlock, pName)) return false
                when {
                    isClient -> ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.client.event.ClientTickEvent")
                    isLevel -> ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.event.tick.LevelTickEvent")
                    else -> ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.event.tick.ServerTickEvent")
                }
                ownerUnit.addedImports.add(fqn)
                initStmts.add("$hook.register($safeParam -> $bodyBlock);")
                true
            }
            eventType in playerConnEventMap -> {
                val (hook, fqn) = playerConnEventMap[eventType]!!
                val isJoin = eventType.endsWith("PlayerLoggedInEvent")
                rewriteEventGetters(bodyBlock, pName, mapOf("getEntity" to "_mpHandler.getPlayer()"))
                if (hasRemainingEventRefs(bodyBlock, pName)) return false
                ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                ownerUnit.addedImports.add(fqn)
                val params = if (isJoin) "(_mpHandler, _mpSender, _mpServer)" else "(_mpHandler, _mpServer)"
                initStmts.add("$hook.register($params -> $bodyBlock);")
                true
            }
            eventType == "RegisterKeyMappingsEvent" -> {
                for (mc in bodyBlock.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "register" && mc.arguments.size == 1) {
                        mc.replace(Java21Parser.parseExpression("KeyBindingHelper.registerKeyBinding(${mc.arguments[0]})"))
                    }
                }
                if (hasRemainingEventRefs(bodyBlock, pName)) return false
                ownerUnit.migratedNeoImports.add("net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent")
                ownerUnit.addedImports.add("net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper")
                for (st in bodyBlock.statements) initStmts.add(st.toString())
                true
            }
            else -> false
        }
    }

    private fun convertAddListenerCall(
        td: ClassOrInterfaceDeclaration,
        ownerUnit: ParsedUnit,
        activeUnits: List<ParsedUnit>,
        mc: MethodCallExpr,
        initStmts: MutableList<String>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
        configBridgeFqn: String? = null,
        netBridgeFqn: String? = null,
    ): Boolean {
        if (mc.arguments.size == 1) {
            val arg = mc.arguments[0]
            if (arg.isMethodReferenceExpr) {
                val mref = arg.asMethodReferenceExpr()
                val methodName = mref.identifier
                val scopeStr = mref.scope.toString()
                if (scopeStr == "this" || scopeStr == td.nameAsString) {
                    val method = td.methods.firstOrNull { it.nameAsString == methodName } ?: return false
                    val ok = emitEventRegistration(method, ownerUnit, ownerUnit, null, initStmts, refusals, accepted, configBridgeFqn, netBridgeFqn, activeUnits)
                    if (ok) {
                        method.annotations.firstOrNull { it.nameAsString == "SubscribeEvent" }?.let {
                            it.remove()
                            ownerUnit.migratedNeoImports.add("net.neoforged.bus.api.SubscribeEvent")
                        }
                    }
                    return ok
                }
                val targetSimple = scopeStr.substringAfterLast('.')
                for (candUnit in activeUnits) {
                    if (candUnit.refused) continue
                    for (candTd in candUnit.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                        if (candTd.nameAsString != targetSimple) continue
                        val method = candTd.methods.firstOrNull { it.nameAsString == methodName } ?: continue
                        val ok = emitEventRegistration(method, candUnit, ownerUnit, "$scopeStr.", initStmts, refusals, accepted, configBridgeFqn, netBridgeFqn, activeUnits)
                        if (ok) {
                            method.annotations.firstOrNull { it.nameAsString == "SubscribeEvent" }?.let {
                                it.remove()
                                candUnit.migratedNeoImports.add("net.neoforged.bus.api.SubscribeEvent")
                            }
                            candUnit.changed = true
                        }
                        return ok
                    }
                }
                return false
            }
            if (arg is LambdaExpr && arg.parameters.size == 1 && !arg.parameters[0].type.isUnknownType) {
                return convertInlineEventLambda(ownerUnit, arg.parameters[0].typeAsString, arg, initStmts)
            }
            return false
        }
        if (mc.arguments.size == 2) {
            val clsArg = mc.arguments[0] as? ClassExpr ?: return false
            val eventType = clsArg.type.asString()
            val handlerArg = mc.arguments[1]
            if (handlerArg is MethodReferenceExpr) {
                // The class-token overload fixes T independently of the method reference.
                // Only bind a unique local instance method on the correct event bus.
                if (handlerArg.scope.toString() != "this" || handlerArg.typeArguments.isPresent ||
                    mc.typeArguments.isPresent) return false
                val target = td.methods.singleOrNull { it.nameAsString == handlerArg.identifier } ?: return false
                val param = target.parameters.singleOrNull() ?: return false
                if (target.isStatic || target.typeParameters.isNotEmpty() || param.isVarArgs ||
                    target.annotations.any { it.name.identifier == "SubscribeEvent" }) return false
                val scope = mc.scope.orElse(null) ?: return false
                val enclosing = mc.findAncestor(CallableDeclaration::class.java).orElse(null) ?: return false
                if (td.typeParameters.isNotEmpty() || enclosing.typeParameters.isNotEmpty()) return false
                val owner = when {
                    scope.toString() == "NeoForge.EVENT_BUS" &&
                        matchesEventOwner(ownerUnit, "NeoForge", "net.neoforged.neoforge.common.NeoForge") &&
                        ownerUnit.cu.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                            .none { it.nameAsString == "NeoForge" } &&
                        enclosing.parameters.none { it.nameAsString == "NeoForge" } ->
                        "net.neoforged.neoforge.event.level.BlockEvent.BreakEvent"
                    scope is NameExpr && enclosing.parameters.any {
                        it.nameAsString == scope.nameAsString && it.typeAsString == "IEventBus"
                    } && matchesEventOwner(ownerUnit, "IEventBus", "net.neoforged.bus.api.IEventBus") ->
                        "net.neoforged.neoforge.client.event.RegisterGuiLayersEvent"
                    else -> return false
                }
                if (!matchesEventOwner(ownerUnit, eventType, owner) ||
                    !matchesEventOwner(ownerUnit, param.typeAsString, owner)) return false
                return emitEventRegistration(target, ownerUnit, ownerUnit, null, initStmts, refusals,
                    accepted, configBridgeFqn, netBridgeFqn, activeUnits)
            }
            if (handlerArg is LambdaExpr) {
                return convertInlineEventLambda(ownerUnit, eventType, handlerArg, initStmts)
            }
        }
        return false
    }

    private fun subscriberModId(owner: ClassOrInterfaceDeclaration, id: Expression): String? {
        val literal = when (id) {
            is StringLiteralExpr -> id
            is FieldAccessExpr -> {
                if (id.scope.toString() != owner.nameAsString) return null
                owner.fields.filter { it.isStatic && it.isFinal }.flatMap { it.variables }
                    .singleOrNull { it.nameAsString == id.nameAsString }?.initializer?.orElse(null) as? StringLiteralExpr
            }
            else -> null
        }
        return literal?.asString()
    }

    private fun referencedNestedHandlers(
        units: List<ParsedUnit>,
        info: NeoForgeToFabricProjectLayout.ProjectInfo,
    ): Set<MethodDeclaration> {
        val handlers = units.flatMap { unit ->
            unit.cu.findAll(ClassOrInterfaceDeclaration::class.java).filter { type ->
                !type.isPublic && type.parentNode.orElse(null) !is CompilationUnit &&
                    type.annotations.any { it.nameAsString == "EventBusSubscriber" }
            }.flatMap { type ->
                type.methods.filter { it.annotations.any { ann -> ann.nameAsString == "SubscribeEvent" } }
            }
        }.groupBy { it.nameAsString }
        if (handlers.isEmpty()) return emptySet()

        // The event types disappear on Fabric. Without a proved independent binding even
        // an unresolved reference could require the original descriptor.
        val referenced = java.util.Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
        val solver = JavaSymbolSolver(sdk.projectSourceSolver(info))
        fun record(name: String, resolveOwner: () -> String) {
            val candidates = handlers[name] ?: return
            val owner = runCatching(resolveOwner).getOrNull()
            for (method in candidates) {
                val type = method.parentNode.get() as ClassOrInterfaceDeclaration
                val target = type.fullyQualifiedName.orElse(null)
                if (owner == null || target == null || owner.replace('$', '.') == target) referenced.add(method)
            }
        }
        for (unit in units) {
            solver.inject(unit.cu)
            for (call in unit.cu.findAll(MethodCallExpr::class.java)) {
                if (call.arguments.size == 1) record(call.nameAsString) { call.resolve().declaringType().qualifiedName }
            }
            for (ref in unit.cu.findAll(MethodReferenceExpr::class.java)) {
                record(ref.identifier) { ref.resolve().declaringType().qualifiedName }
            }
        }
        return referenced
    }

    private fun canBridgeClientSubscriber(
        unit: ParsedUnit,
        owner: ClassOrInterfaceDeclaration,
        td: ClassOrInterfaceDeclaration,
        annotation: AnnotationExpr,
        handlers: List<MethodDeclaration>,
        bridge: String,
        modId: String,
    ): Boolean {
        if (!td.isStatic || td.isInterface || td.isPrivate || td.isProtected || td.constructors.isNotEmpty() ||
            td.extendedTypes.isNotEmpty() || td.implementedTypes.isNotEmpty() || owner.extendedTypes.isNotEmpty() ||
            owner.methods.any { it.nameAsString == bridge } ||
            owner.fields.any { f -> f.variables.any { it.nameAsString in setOf(bridge, td.nameAsString) } } ||
            !matchesEventOwner(unit, "EventBusSubscriber", "net.neoforged.fml.common.EventBusSubscriber") ||
            !matchesEventOwner(unit, "SubscribeEvent", "net.neoforged.bus.api.SubscribeEvent") ||
            !matchesEventOwner(unit, "Dist", "net.neoforged.api.distmarker.Dist") ||
            !annotation.isNormalAnnotationExpr
        ) return false
        val pairs = annotation.asNormalAnnotationExpr().pairs
        val args = pairs.associate { it.nameAsString to it.value }
        if (pairs.size != 3 || args["value"].toString() != "Dist.CLIENT" ||
            args["bus"].toString() != "EventBusSubscriber.Bus.MOD") return false
        if (subscriberModId(owner, args["modid"] ?: return false) != modId) return false
        return handlers.all { method ->
            val type = method.parameters.singleOrNull()?.takeUnless { it.isVarArgs }?.typeAsString ?: return@all false
            val eventOwner = when (type) {
                "FMLClientSetupEvent" -> "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent"
                "RegisterMenuScreensEvent" -> "net.neoforged.neoforge.client.event.RegisterMenuScreensEvent"
                else -> return@all false
            }
            method.isStatic && method.type.isVoidType && method.body.isPresent && method.thrownExceptions.isEmpty() &&
                method.annotations.singleOrNull { it.nameAsString == "SubscribeEvent" }?.isMarkerAnnotationExpr == true &&
                td.methods.count { it.nameAsString == method.nameAsString } == 1 &&
                matchesEventOwner(unit, type, eventOwner)
        }
    }

    private fun convertSubscribedMethods(
        td: ClassOrInterfaceDeclaration,
        methodUnit: ParsedUnit,
        callerUnit: ParsedUnit = methodUnit,
        qualifierPrefix: String? = null,
        initStmts: MutableList<String>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
        configBridgeFqn: String? = null,
        netBridgeFqn: String? = null,
        activeUnits: List<ParsedUnit> = emptyList(),
    ) {
        for (method in td.methods.toList()) {
            val subAnn = method.annotations.firstOrNull { it.nameAsString == "SubscribeEvent" } ?: continue
            if (emitEventRegistration(method, methodUnit, callerUnit, qualifierPrefix, initStmts, refusals, accepted, configBridgeFqn, netBridgeFqn, activeUnits)) {
                subAnn.remove()
                methodUnit.migratedNeoImports.add("net.neoforged.bus.api.SubscribeEvent")
                accepted.add("neo2fabric.api.event-bridge")
            }
        }
    }

    private fun isPublicSubscriberOwner(td: ClassOrInterfaceDeclaration): Boolean {
        if (!td.isPublic || td.isInterface) return false
        return when (val parent = td.parentNode.orElse(null)) {
            is CompilationUnit -> true
            is ClassOrInterfaceDeclaration -> td.isStatic && isPublicSubscriberOwner(parent)
            else -> false
        }
    }

    // Config listeners have already had @SubscribeEvent removed. Require the
    // actual declaring class and unambiguous static targets for the method references.
    private fun hasStaticConfigHandlers(
        unit: ParsedUnit,
        td: ClassOrInterfaceDeclaration,
        info: ConfigHandlerInfo,
    ): Boolean {
        if (!matchesEventOwner(unit, "ModConfigEvent", "net.neoforged.fml.event.config.ModConfigEvent")) return false
        return (info.loadingMethods + info.reloadingMethods).all { name ->
            val method = td.methods.singleOrNull { it.nameAsString == name } ?: return@all false
            method.isStatic && method.type.isVoidType && method.body.isPresent && method.thrownExceptions.isEmpty()
        }
    }

    private fun matchesEventOwner(unit: ParsedUnit, type: String, owner: String): Boolean {
        if (type == owner) return true
        if (!owner.endsWith(".$type")) return false
        val root = type.substringBefore('.')
        if (unit.cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)
                .any { it.nameAsString == root }) return false
        val binding = unit.cu.imports.singleOrNull { !it.isAsterisk && it.name.identifier == root }
        return binding?.nameAsString == owner.removeSuffix(type.removePrefix(root))
    }

    private fun hasRemainingEventRefs(body: BlockStmt, paramName: String): Boolean =
        body.findAll(NameExpr::class.java).any { it.nameAsString == paramName }

    private fun rewriteEventGetters(body: BlockStmt, paramName: String, getterToExpr: Map<String, String>) {
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            val sc = mc.scope.orElse(null) as? NameExpr ?: continue
            if (sc.nameAsString != paramName || mc.arguments.isNotEmpty()) continue
            val replacement = getterToExpr[mc.nameAsString] ?: continue
            mc.replace(Java21Parser.parseExpression(replacement))
        }
    }

    private fun rewriteInteractCancellation(
        method: MethodDeclaration,
        body: BlockStmt,
        pName: String,
        typedItemStackReturn: Boolean,
        playerVar: String,
        handVar: String,
    ) {
        for (es in body.findAll(ExpressionStmt::class.java).toList()) {
            val mc = es.expression as? MethodCallExpr ?: continue
            val sc = mc.scope.orElse(null) as? NameExpr ?: continue
            if (sc.nameAsString != pName) continue
            when {
                mc.nameAsString == "setCancellationResult" && mc.arguments.size == 1 -> {
                    es.replace(Java21Parser.parseStatement("_mpResult = ${mc.arguments[0]};"))
                }
                mc.nameAsString == "setCanceled" && mc.arguments.size == 1 -> {
                    es.replace(Java21Parser.parseStatement("_mpCanceled = ${mc.arguments[0]};"))
                }
            }
        }
        val retExpr = if (typedItemStackReturn) {
            "(_mpCanceled ? new TypedActionResult<>(_mpResult == ActionResult.PASS ? ActionResult.FAIL : _mpResult, $playerVar.getStackInHand($handVar)) : TypedActionResult.pass($playerVar.getStackInHand($handVar)))"
        } else {
            "(_mpCanceled ? (_mpResult == ActionResult.PASS ? ActionResult.FAIL : _mpResult) : ActionResult.PASS)"
        }
        for (rs in body.findAll(ReturnStmt::class.java).toList()) {
            if (rs.expression.isPresent) continue
            val enclosingLambda = rs.findAncestor(LambdaExpr::class.java).orElse(null)
            if (enclosingLambda != null && body.isAncestorOf(enclosingLambda)) continue
            val enclosingCallable = rs.findAncestor(CallableDeclaration::class.java).orElse(null)
            if (enclosingCallable !== method) continue
            rs.replace(Java21Parser.parseStatement("return $retExpr;"))
        }
        body.statements.add(0, Java21Parser.parseStatement("boolean _mpCanceled = false;"))
        body.statements.add(0, Java21Parser.parseStatement("ActionResult _mpResult = ActionResult.PASS;"))
        if (body.statements.lastOrNull() !is ReturnStmt) {
            body.addStatement(Java21Parser.parseStatement("return $retExpr;"))
        }
    }

    private fun emitEventRegistration(
        method: MethodDeclaration,
        methodUnit: ParsedUnit,
        callerUnit: ParsedUnit,
        qualifierPrefix: String?,
        initStmts: MutableList<String>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
        configBridgeFqn: String? = null,
        netBridgeFqn: String? = null,
        activeUnits: List<ParsedUnit> = emptyList(),
    ): Boolean {
        val param = method.parameters.singleOrNull() ?: return false
        val eventType = param.typeAsString
        val pName = param.nameAsString
        val mName = method.nameAsString
        val callTarget = "${qualifierPrefix.orEmpty()}$mName"
        val body = method.body.orElse(null) ?: return false
        val javaFile = methodUnit.file
        val line = method.begin.map { it.line }.orElse(1)
        val addedImports = methodUnit.addedImports
        val migratedNeoImports = methodUnit.migratedNeoImports
        val enclosingType = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)

        return when {
            eventType in setOf("FMLCommonSetupEvent", "FMLClientSetupEvent", "FMLLoadCompleteEvent") -> {
                for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                    val mc = stmt.expression as? MethodCallExpr ?: continue
                    val scopeStr = mc.scope.map { it.toString() }.orElse("")
                    if (scopeStr == pName && mc.nameAsString == "enqueueWork" && mc.arguments.size == 1) {
                        val arg = mc.arguments[0]
                        if (arg is LambdaExpr && arg.parameters.isEmpty()) {
                            stmt.replace(arg.body.clone())
                        } else {
                            stmt.setExpression(Java21Parser.parseExpression("($arg).run()"))
                        }
                    } else if (scopeStr == "NeoForge.EVENT_BUS" && mc.nameAsString == "addListener" && enclosingType != null && activeUnits.isNotEmpty()) {
                        val nestedStmts = mutableListOf<String>()
                        if (convertAddListenerCall(enclosingType, methodUnit, activeUnits, mc, nestedStmts, refusals, accepted, configBridgeFqn, netBridgeFqn)) {
                            migratedNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                            accepted.add("neo2fabric.api.event-bridge")
                            if (nestedStmts.size == 1) {
                                stmt.replace(Java21Parser.parseStatement(nestedStmts[0]))
                            } else {
                                val blk = BlockStmt()
                                nestedStmts.forEach { blk.addStatement(Java21Parser.parseStatement(it)) }
                                stmt.replace(blk)
                            }
                        }
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.fml.event.lifecycle.$eventType")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                true
            }
            eventType in lifecycleEventMap -> {
                val (hook, fqn) = lifecycleEventMap[eventType]!!
                val safeParam = if (body.toString().contains("server")) "_mpServer" else "server"
                rewriteEventGetters(body, pName, mapOf("getServer" to safeParam))
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.server.$eventType")
                callerUnit.addedImports.add(fqn)
                addedImports.add("net.minecraft.server.MinecraftServer")
                method.setParameters(NodeList(Parameter(Java21Parser.parseClassOrInterfaceType("MinecraftServer"), safeParam)))
                initStmts.add("$hook.register(server -> $callTarget(server));")
                true
            }
            eventType in tickEventMap -> {
                val (hook, fqn) = tickEventMap[eventType]!!
                val isClient = eventType.startsWith("ClientTickEvent")
                val isLevel = eventType.startsWith("LevelTickEvent")
                val safeParam = when {
                    isClient -> if (body.toString().contains("client")) "_mpClient" else "client"
                    isLevel -> if (body.toString().contains("world")) "_mpWorld" else "world"
                    else -> if (body.toString().contains("server")) "_mpServer" else "server"
                }
                if (isLevel) {
                    rewriteEventGetters(body, pName, mapOf("getLevel" to safeParam))
                } else if (!isClient) {
                    rewriteEventGetters(body, pName, mapOf("getServer" to safeParam))
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                callerUnit.addedImports.add(fqn)
                when {
                    isClient -> {
                        migratedNeoImports.add("net.neoforged.neoforge.client.event.ClientTickEvent")
                        addedImports.add("net.minecraft.client.MinecraftClient")
                        method.setParameters(NodeList(Parameter(Java21Parser.parseClassOrInterfaceType("MinecraftClient"), safeParam)))
                        initStmts.add("$hook.register(client -> $callTarget(client));")
                    }
                    isLevel -> {
                        migratedNeoImports.add("net.neoforged.neoforge.event.tick.LevelTickEvent")
                        addedImports.add("net.minecraft.server.world.ServerWorld")
                        method.setParameters(NodeList(Parameter(Java21Parser.parseClassOrInterfaceType("ServerWorld"), safeParam)))
                        initStmts.add("$hook.register(world -> $callTarget(world));")
                    }
                    else -> {
                        migratedNeoImports.add("net.neoforged.neoforge.event.tick.ServerTickEvent")
                        addedImports.add("net.minecraft.server.MinecraftServer")
                        method.setParameters(NodeList(Parameter(Java21Parser.parseClassOrInterfaceType("MinecraftServer"), safeParam)))
                        initStmts.add("$hook.register(server -> $callTarget(server));")
                    }
                }
                true
            }
            eventType in clientConnEventMap -> {
                val (hook, fqn) = clientConnEventMap[eventType]!!
                val isJoin = eventType.endsWith("LoggingIn")
                rewriteEventGetters(body, pName, mapOf("getPlayer" to "_mpClient.player"))
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent")
                callerUnit.addedImports.add(fqn)
                if (body.findAll(NameExpr::class.java).any { it.nameAsString == "_mpClient" }) {
                    addedImports.add("net.minecraft.client.MinecraftClient")
                    method.setParameters(NodeList(Parameter(Java21Parser.parseClassOrInterfaceType("MinecraftClient"), "_mpClient")))
                    if (isJoin) {
                        initStmts.add("$hook.register((handler, sender, client) -> $callTarget(client));")
                    } else {
                        initStmts.add("$hook.register((handler, client) -> $callTarget(client));")
                    }
                } else {
                    method.setParameters(NodeList())
                    if (isJoin) {
                        initStmts.add("$hook.register((handler, sender, client) -> $callTarget());")
                    } else {
                        initStmts.add("$hook.register((handler, client) -> $callTarget());")
                    }
                }
                true
            }
            eventType in playerConnEventMap -> {
                val (hook, fqn) = playerConnEventMap[eventType]!!
                val isJoin = eventType.endsWith("PlayerLoggedInEvent")
                rewriteEventGetters(body, pName, mapOf("getEntity" to "_mpPlayer"))
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                callerUnit.addedImports.add(fqn)
                addedImports.add("net.minecraft.server.network.ServerPlayerEntity")
                method.setParameters(NodeList(Parameter(Java21Parser.parseClassOrInterfaceType("ServerPlayerEntity"), "_mpPlayer")))
                val lambda = if (isJoin) "(_mpHandler, _mpSender, _mpServer) -> $callTarget(_mpHandler.getPlayer())" else "(_mpHandler, _mpServer) -> $callTarget(_mpHandler.getPlayer())"
                initStmts.add("$hook.register($lambda);")
                true
            }
            eventType == "EntityAttributeCreationEvent" -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "put" && mc.arguments.size == 2) {
                        mc.setScope(NameExpr("FabricDefaultAttributeRegistry"))
                        mc.setName("register")
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported EntityAttributeCreationEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent")
                addedImports.add("net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                accepted.add("neo2fabric.api.entity-attributes")
                true
            }
            eventType == "RegisterSpawnPlacementsEvent" -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "register" && mc.arguments.size == 5) {
                        mc.setScope(NameExpr("SpawnRestriction"))
                        mc.setName("register")
                        mc.arguments.removeAt(4)
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterSpawnPlacementsEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent")
                addedImports.add("net.minecraft.entity.SpawnRestriction")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                accepted.add("neo2fabric.api.spawn-placements")
                true
            }
            eventType == "EntityRenderersEvent.RegisterRenderers" || eventType == "RegisterRenderers" -> {
                var usedEntity = false
                var usedBlockEntity = false
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString != pName) continue
                    when {
                        mc.nameAsString == "registerEntityRenderer" && mc.arguments.size == 2 -> {
                            mc.setScope(NameExpr("EntityRendererRegistry"))
                            mc.setName("register")
                            usedEntity = true
                        }
                        mc.nameAsString == "registerBlockEntityRenderer" && mc.arguments.size == 2 -> {
                            mc.setScope(NameExpr("BlockEntityRendererFactories"))
                            mc.setName("register")
                            usedBlockEntity = true
                        }
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported EntityRenderersEvent.RegisterRenderers member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.EntityRenderersEvent")
                if (usedEntity) addedImports.add("net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry")
                if (usedBlockEntity) addedImports.add("net.minecraft.client.render.block.entity.BlockEntityRendererFactories")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                accepted.add("neo2fabric.api.entity-renderers")
                true
            }
            eventType == "EntityRenderersEvent.RegisterLayerDefinitions" || eventType == "RegisterLayerDefinitions" -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "registerLayerDefinition" && mc.arguments.size == 2) {
                        mc.setScope(NameExpr("EntityModelLayerRegistry"))
                        mc.setName("registerModelLayer")
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported EntityRenderersEvent.RegisterLayerDefinitions member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.EntityRenderersEvent")
                addedImports.add("net.fabricmc.fabric.api.client.rendering.v1.EntityModelLayerRegistry")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                accepted.add("neo2fabric.api.entity-renderers")
                true
            }
            eventType == "RegisterParticleProvidersEvent" -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName &&
                        (mc.nameAsString == "registerSpriteSet" || mc.nameAsString == "registerSpecial") &&
                        mc.arguments.size == 2
                    ) {
                        mc.setScope(Java21Parser.parseExpression("ParticleFactoryRegistry.getInstance()"))
                        mc.setName("register")
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterParticleProvidersEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent")
                addedImports.add("net.fabricmc.fabric.api.client.particle.v1.ParticleFactoryRegistry")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                accepted.add("neo2fabric.api.particle-providers")
                true
            }
            (eventType == "ModConfigEvent.Loading" || eventType == "ModConfigEvent") && configBridgeFqn != null -> {
                val methodRef = if (qualifierPrefix != null) "${qualifierPrefix.removeSuffix(".")}::$mName" else "this::$mName"
                callerUnit.addedImports.add(configBridgeFqn)
                initStmts.add("ModPorterConfigSpec.addLoadingListener($methodRef);")
                accepted.add("neo2fabric.api.config-bridge")
                true
            }
            eventType == "ModConfigEvent.Reloading" && configBridgeFqn != null -> {
                val methodRef = if (qualifierPrefix != null) "${qualifierPrefix.removeSuffix(".")}::$mName" else "this::$mName"
                callerUnit.addedImports.add(configBridgeFqn)
                initStmts.add("ModPorterConfigSpec.addReloadingListener($methodRef);")
                accepted.add("neo2fabric.api.config-bridge")
                true
            }
            eventType == "RegisterMenuScreensEvent" -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "register" && mc.arguments.size == 2) {
                        mc.setScope(NameExpr("HandledScreens"))
                        mc.setName("register")
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterMenuScreensEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.RegisterMenuScreensEvent")
                addedImports.add("net.minecraft.client.gui.screen.ingame.HandledScreens")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                accepted.add("neo2fabric.api.menu-screens")
                true
            }
            eventType == "RegisterPayloadHandlersEvent" && netBridgeFqn != null -> {
                val disallowedRegistrarCalls = setOf(
                    "configurationToClient",
                    "configurationToServer",
                    "configurationBidirectional",
                    "commonToClient",
                    "commonToServer",
                    "commonBidirectional",
                    "executesOn",
                )
                for (mc in body.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString in disallowedRegistrarCalls) {
                        val callLine = mc.begin.map { it.line }.orElse(line)
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.api.refuse-networking",
                                javaFile,
                                callLine,
                                "[NON_LOSSLESS_FEATURE] PayloadRegistrar.${mc.nameAsString}(...) has no lossless generic Fabric Play networking equivalent in '$mName'."
                            )
                        )
                        return false
                    }
                }
                fun unwindRegistrarChain(expr: Expression, regVars: Set<String>): List<MethodCallExpr>? {
                    val chain = mutableListOf<MethodCallExpr>()
                    var cur: Expression = expr
                    while (cur is MethodCallExpr) {
                        chain.add(cur)
                        val sc = cur.scope.orElse(null) ?: return null
                        cur = sc
                    }
                    val root = cur as? NameExpr ?: return null
                    chain.reverse()
                    if (root.nameAsString == pName) {
                        if (chain.isEmpty() || chain[0].nameAsString != "registrar") return null
                        return chain
                    }
                    if (root.nameAsString in regVars) return chain
                    return null
                }
                val registrarVars = linkedSetOf<String>()
                // Pass 1: Collect & strip local `PayloadRegistrar registrar = event.registrar(...)` declarations
                for (es in body.findAll(ExpressionStmt::class.java).toList()) {
                    val vde = es.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
                    if (vde.variables.size != 1) continue
                    val vd = vde.variables[0]
                    val init = vd.initializer.orElse(null) ?: continue
                    val chain = unwindRegistrarChain(init, registrarVars) ?: continue
                    val emitted = mutableListOf<String>()
                    for (step in chain) {
                        when {
                            step.nameAsString in setOf("registrar", "versioned", "optional") -> {}
                            step.nameAsString == "playToServer" && step.arguments.size == 3 ->
                                emitted.add("ModPorterPayloadContext.registerPlayToServer(${step.arguments[0]}, ${step.arguments[1]}, ${step.arguments[2]});")
                            step.nameAsString == "playToClient" && step.arguments.size == 3 ->
                                emitted.add("ModPorterPayloadContext.registerPlayToClient(${step.arguments[0]}, ${step.arguments[1]}, ${step.arguments[2]});")
                            step.nameAsString == "playBidirectional" && step.arguments.size == 3 -> {
                                val hArg = step.arguments[2]
                                val dirOce = hArg as? ObjectCreationExpr
                                if (dirOce != null && dirOce.type.nameAsString == "DirectionalPayloadHandler" && dirOce.arguments.size == 2) {
                                    migratedNeoImports.add("net.neoforged.neoforge.network.handling.DirectionalPayloadHandler")
                                    emitted.add("ModPorterPayloadContext.registerPlayBidirectional(${step.arguments[0]}, ${step.arguments[1]}, () -> ${dirOce.arguments[0]}, ${dirOce.arguments[1]});")
                                } else {
                                    emitted.add("ModPorterPayloadContext.registerPlayBidirectional(${step.arguments[0]}, ${step.arguments[1]}, ${step.arguments[2]});")
                                }
                            }
                            else -> {
                                refusals.add(RuleRefusal("neo2fabric.api.refuse-networking", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported PayloadRegistrar call '${step.nameAsString}' in '$mName'."))
                                return false
                            }
                        }
                    }
                    registrarVars.add(vd.nameAsString)
                    when (emitted.size) {
                        0 -> es.remove()
                        1 -> es.replace(Java21Parser.parseStatement(emitted[0]))
                        else -> es.replace(BlockStmt().apply { emitted.forEach { addStatement(Java21Parser.parseStatement(it)) } })
                    }
                }
                // Pass 2: Rewrite registrar.playTo*(...) / event.registrar(...).playTo*(...) chains
                for (es in body.findAll(ExpressionStmt::class.java).toList()) {
                    val mc = es.expression as? MethodCallExpr ?: continue
                    val chain = unwindRegistrarChain(mc, registrarVars) ?: continue
                    val emitted = mutableListOf<String>()
                    for (step in chain) {
                        when {
                            step.nameAsString in setOf("registrar", "versioned", "optional") -> {}
                            step.nameAsString == "playToServer" && step.arguments.size == 3 ->
                                emitted.add("ModPorterPayloadContext.registerPlayToServer(${step.arguments[0]}, ${step.arguments[1]}, ${step.arguments[2]});")
                            step.nameAsString == "playToClient" && step.arguments.size == 3 ->
                                emitted.add("ModPorterPayloadContext.registerPlayToClient(${step.arguments[0]}, ${step.arguments[1]}, ${step.arguments[2]});")
                            step.nameAsString == "playBidirectional" && step.arguments.size == 3 -> {
                                val hArg = step.arguments[2]
                                val dirOce = hArg as? ObjectCreationExpr
                                if (dirOce != null && dirOce.type.nameAsString == "DirectionalPayloadHandler" && dirOce.arguments.size == 2) {
                                    migratedNeoImports.add("net.neoforged.neoforge.network.handling.DirectionalPayloadHandler")
                                    emitted.add("ModPorterPayloadContext.registerPlayBidirectional(${step.arguments[0]}, ${step.arguments[1]}, () -> ${dirOce.arguments[0]}, ${dirOce.arguments[1]});")
                                } else {
                                    emitted.add("ModPorterPayloadContext.registerPlayBidirectional(${step.arguments[0]}, ${step.arguments[1]}, ${step.arguments[2]});")
                                }
                            }
                            else -> {
                                refusals.add(RuleRefusal("neo2fabric.api.refuse-networking", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported PayloadRegistrar call '${step.nameAsString}' in '$mName'."))
                                return false
                            }
                        }
                    }
                    when (emitted.size) {
                        0 -> es.remove()
                        1 -> es.replace(Java21Parser.parseStatement(emitted[0]))
                        else -> es.replace(BlockStmt().apply { emitted.forEach { addStatement(Java21Parser.parseStatement(it)) } })
                    }
                }
                if (hasRemainingEventRefs(body, pName) || registrarVars.any { rv -> hasRemainingEventRefs(body, rv) }) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-networking", javaFile, line, "[UNSUPPORTED_LOADER_API] Unconverted RegisterPayloadHandlersEvent/PayloadRegistrar usage remains in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent")
                migratedNeoImports.add("net.neoforged.neoforge.network.registration.PayloadRegistrar")
                addedImports.add(netBridgeFqn)
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                accepted.add("neo2fabric.api.networking")
                true
            }
            eventType == "LootTableLoadEvent" -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    if (mc.nameAsString == "addPool" && mc.arguments.size == 1 && isZeroArgCallOn(sc, pName, "getTable")) {
                        mc.setScope(NameExpr("_mpTableBuilder"))
                        mc.setName("pool")
                    }
                }
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getName" to "_mpKey.getValue()",
                        "getKey" to "_mpKey",
                    ),
                )
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[NON_LOSSLESS_FEATURE] Unsupported LootTableLoadEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.LootTableLoadEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.loot.v3.LootTableEvents")
                addedImports.add("net.minecraft.registry.RegistryKey")
                addedImports.add("net.minecraft.loot.LootTable")
                addedImports.add("net.fabricmc.fabric.api.loot.v3.LootTableSource")
                addedImports.add("net.minecraft.registry.RegistryWrapper")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("RegistryKey<LootTable>"), "_mpKey"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("LootTable.Builder"), "_mpTableBuilder"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("LootTableSource"), "_mpSource"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("RegistryWrapper.WrapperLookup"), "_mpRegistries"),
                    )
                )
                initStmts.add("LootTableEvents.MODIFY.register((key, tableBuilder, source, registries) -> $callTarget(key, tableBuilder, source, registries));")
                accepted.add("neo2fabric.api.loot-table")
                true
            }
            eventType == "PlayerInteractEvent.RightClickBlock" || eventType == "RightClickBlock" -> {
                val rcbGetters = mapOf(
                    "getEntity" to "_mpPlayer",
                    "getLevel" to "_mpWorld",
                    "getHand" to "_mpHand",
                    "getHitVec" to "_mpHitResult",
                    "getPos" to "_mpHitResult.getBlockPos()",
                    "getFace" to "_mpHitResult.getSide()",
                    "getItemStack" to "_mpPlayer.getStackInHand(_mpHand)",
                )
                // Rewrite same-class helper methods that take RightClickBlock as a parameter (e.g. `Success(event, isPortal)`).
                // Collect ALL call sites BEFORE mutating helper parameter lists so repeated calls to the same helper all match!
                val enclosingTd = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (enclosingTd != null) {
                    data class HelperCallSite(
                        val es: ExpressionStmt,
                        val mc: MethodCallExpr,
                        val scStr: String,
                        val evArgIdx: Int,
                        val helperM: MethodDeclaration,
                    )
                    val matchedCalls = mutableListOf<HelperCallSite>()
                    for (es in body.findAll(ExpressionStmt::class.java).toList()) {
                        val mc = es.expression as? MethodCallExpr ?: continue
                        val scStr = mc.scope.map { it.toString() }.orElse("")
                        if (scStr.isNotEmpty() && scStr != "this" && scStr != enclosingTd.nameAsString) continue
                        val evArgIdx = mc.arguments.indexOfFirst { it is NameExpr && it.nameAsString == pName }
                        if (evArgIdx < 0) continue
                        val helperM = enclosingTd.methods.firstOrNull { hm ->
                            hm !== method &&
                                hm.nameAsString == mc.nameAsString &&
                                hm.parameters.size == mc.arguments.size &&
                                hm.parameters[evArgIdx].typeAsString in setOf("RightClickBlock", "PlayerInteractEvent.RightClickBlock")
                        } ?: continue
                        if (helperM.body.isEmpty) continue
                        matchedCalls.add(HelperCallSite(es, mc, scStr, evArgIdx, helperM))
                    }
                    val rewrittenHelpers = linkedSetOf<MethodDeclaration>()
                    for (call in matchedCalls) {
                        val helperM = call.helperM
                        if (helperM !in rewrittenHelpers) {
                            val helperBody = helperM.body.get()
                            val hpName = helperM.parameters[call.evArgIdx].nameAsString
                            rewriteEventGetters(helperBody, hpName, rcbGetters)
                            rewriteInteractCancellation(helperM, helperBody, hpName, typedItemStackReturn = false, playerVar = "_mpPlayer", handVar = "_mpHand")
                            if (hasRemainingEventRefs(helperBody, hpName)) {
                                refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[NON_LOSSLESS_FEATURE] Unsupported PlayerInteractEvent.RightClickBlock member usage on '$hpName' in helper '${helperM.nameAsString}'."))
                                return false
                            }
                            helperM.setType("ActionResult")
                            val newParams = NodeList<Parameter>()
                            for ((idx, hp) in helperM.parameters.withIndex()) {
                                if (idx == call.evArgIdx) {
                                    newParams.add(Parameter(Java21Parser.parseClassOrInterfaceType("PlayerEntity"), "_mpPlayer"))
                                    newParams.add(Parameter(Java21Parser.parseClassOrInterfaceType("World"), "_mpWorld"))
                                    newParams.add(Parameter(Java21Parser.parseClassOrInterfaceType("Hand"), "_mpHand"))
                                    newParams.add(Parameter(Java21Parser.parseClassOrInterfaceType("BlockHitResult"), "_mpHitResult"))
                                } else {
                                    newParams.add(hp.clone())
                                }
                            }
                            helperM.setParameters(newParams)
                            rewrittenHelpers.add(helperM)
                        }
                        val callArgs = mutableListOf<String>()
                        for ((idx, arg) in call.mc.arguments.withIndex()) {
                            if (idx == call.evArgIdx) {
                                callArgs.addAll(listOf("_mpPlayer", "_mpWorld", "_mpHand", "_mpHitResult"))
                            } else {
                                callArgs.add(arg.toString())
                            }
                        }
                        val prefix = if (call.scStr.isEmpty()) "" else "${call.scStr}."
                        call.es.replace(
                            Java21Parser.parseStatement(
                                "{ ActionResult _mpSub = ${prefix}${call.mc.nameAsString}(${callArgs.joinToString(", ")}); if (_mpSub != ActionResult.PASS) { _mpResult = _mpSub; _mpCanceled = true; } }"
                            )
                        )
                    }
                }
                rewriteEventGetters(body, pName, rcbGetters)
                rewriteInteractCancellation(method, body, pName, typedItemStackReturn = false, playerVar = "_mpPlayer", handVar = "_mpHand")
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[NON_LOSSLESS_FEATURE] Unsupported PlayerInteractEvent.RightClickBlock member usage on '$pName' (e.g. setUseBlock/setUseItem TriState) in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.event.player.UseBlockCallback")
                addedImports.add("net.minecraft.entity.player.PlayerEntity")
                addedImports.add("net.minecraft.world.World")
                addedImports.add("net.minecraft.util.Hand")
                addedImports.add("net.minecraft.util.hit.BlockHitResult")
                addedImports.add("net.minecraft.util.ActionResult")
                method.setType("ActionResult")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("PlayerEntity"), "_mpPlayer"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("World"), "_mpWorld"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("Hand"), "_mpHand"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("BlockHitResult"), "_mpHitResult"),
                    )
                )
                initStmts.add("UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> $callTarget(player, world, hand, hitResult));")
                accepted.add("neo2fabric.api.player-interact")
                true
            }
            eventType == "PlayerInteractEvent.RightClickItem" || eventType == "RightClickItem" -> {
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getEntity" to "_mpPlayer",
                        "getLevel" to "_mpWorld",
                        "getHand" to "_mpHand",
                        "getPos" to "_mpPlayer.getBlockPos()",
                        "getItemStack" to "_mpPlayer.getStackInHand(_mpHand)",
                    )
                )
                rewriteInteractCancellation(method, body, pName, typedItemStackReturn = true, playerVar = "_mpPlayer", handVar = "_mpHand")
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[NON_LOSSLESS_FEATURE] Unsupported PlayerInteractEvent.RightClickItem member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.event.player.UseItemCallback")
                addedImports.add("net.minecraft.entity.player.PlayerEntity")
                addedImports.add("net.minecraft.world.World")
                addedImports.add("net.minecraft.util.Hand")
                addedImports.add("net.minecraft.item.ItemStack")
                addedImports.add("net.minecraft.util.ActionResult")
                addedImports.add("net.minecraft.util.TypedActionResult")
                method.setType(Java21Parser.parseClassOrInterfaceType("TypedActionResult<ItemStack>"))
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("PlayerEntity"), "_mpPlayer"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("World"), "_mpWorld"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("Hand"), "_mpHand"),
                    )
                )
                initStmts.add("UseItemCallback.EVENT.register((player, world, hand) -> $callTarget(player, world, hand));")
                accepted.add("neo2fabric.api.player-interact")
                true
            }
            eventType == "PlayerInteractEvent.LeftClickBlock" || eventType == "LeftClickBlock" -> {
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getEntity" to "_mpPlayer",
                        "getLevel" to "_mpWorld",
                        "getHand" to "_mpHand",
                        "getPos" to "_mpPos",
                        "getFace" to "_mpDir",
                        "getItemStack" to "_mpPlayer.getStackInHand(_mpHand)",
                    )
                )
                rewriteInteractCancellation(method, body, pName, typedItemStackReturn = false, playerVar = "_mpPlayer", handVar = "_mpHand")
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[NON_LOSSLESS_FEATURE] Unsupported PlayerInteractEvent.LeftClickBlock member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.event.player.AttackBlockCallback")
                addedImports.add("net.minecraft.entity.player.PlayerEntity")
                addedImports.add("net.minecraft.world.World")
                addedImports.add("net.minecraft.util.Hand")
                addedImports.add("net.minecraft.util.math.BlockPos")
                addedImports.add("net.minecraft.util.math.Direction")
                addedImports.add("net.minecraft.util.ActionResult")
                method.setType("ActionResult")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("PlayerEntity"), "_mpPlayer"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("World"), "_mpWorld"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("Hand"), "_mpHand"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("BlockPos"), "_mpPos"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("Direction"), "_mpDir"),
                    )
                )
                initStmts.add("AttackBlockCallback.EVENT.register((player, world, hand, pos, dir) -> $callTarget(player, world, hand, pos, dir));")
                accepted.add("neo2fabric.api.player-interact")
                true
            }
            eventType == "PlayerInteractEvent.EntityInteract" || eventType == "EntityInteract" -> {
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getEntity" to "_mpPlayer",
                        "getLevel" to "_mpWorld",
                        "getHand" to "_mpHand",
                        "getTarget" to "_mpEntity",
                        "getPos" to "_mpEntity.getBlockPos()",
                        "getItemStack" to "_mpPlayer.getStackInHand(_mpHand)",
                    )
                )
                rewriteInteractCancellation(method, body, pName, typedItemStackReturn = false, playerVar = "_mpPlayer", handVar = "_mpHand")
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[NON_LOSSLESS_FEATURE] Unsupported PlayerInteractEvent.EntityInteract member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.event.player.UseEntityCallback")
                addedImports.add("net.minecraft.entity.player.PlayerEntity")
                addedImports.add("net.minecraft.world.World")
                addedImports.add("net.minecraft.util.Hand")
                addedImports.add("net.minecraft.entity.Entity")
                addedImports.add("net.minecraft.util.hit.EntityHitResult")
                addedImports.add("net.minecraft.util.ActionResult")
                method.setType("ActionResult")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("PlayerEntity"), "_mpPlayer"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("World"), "_mpWorld"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("Hand"), "_mpHand"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("Entity"), "_mpEntity"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("EntityHitResult"), "_mpHit"),
                    )
                )
                initStmts.add("UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> $callTarget(player, world, hand, entity, hit));")
                accepted.add("neo2fabric.api.player-interact")
                true
            }
            matchesEventOwner(methodUnit, eventType, "net.neoforged.neoforge.event.RegisterCommandsEvent") -> {
                // A local dispatcher alias or a reference to an existing field must not
                // become a self-initializer or a capture of a generated parameter.
                val reserved = setOf("_mpDispatcher", "_mpRegistryAccess", "_mpEnvironment")
                if (method.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier in reserved } ||
                    callerUnit.cu.findAll(CallableDeclaration::class.java).any { callable ->
                        (callable !is MethodDeclaration || callable.nameAsString in setOf("onInitialize", "onInitializeServer", "onInitializeClient")) &&
                            callable.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier in reserved }
                    }
                ) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line,
                        "RegisterCommandsEvent callback parameters would capture an existing name in '$mName'."))
                    return false
                }
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getDispatcher" to "_mpDispatcher",
                        "getBuildContext" to "_mpRegistryAccess",
                        "getCommandSelection" to "_mpEnvironment",
                    )
                )
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterCommandsEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.RegisterCommandsEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback")
                addedImports.add("com.mojang.brigadier.CommandDispatcher")
                addedImports.add("net.minecraft.server.command.ServerCommandSource")
                addedImports.add("net.minecraft.command.CommandRegistryAccess")
                addedImports.add("net.minecraft.server.command.CommandManager")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("CommandDispatcher<ServerCommandSource>"), "_mpDispatcher"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("CommandRegistryAccess"), "_mpRegistryAccess"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("CommandManager.RegistrationEnvironment"), "_mpEnvironment"),
                    )
                )
                initStmts.add("CommandRegistrationCallback.EVENT.register((_mpDispatcher, _mpRegistryAccess, _mpEnvironment) -> $callTarget(_mpDispatcher, _mpRegistryAccess, _mpEnvironment));")
                true
            }
            eventType == "RegisterClientCommandsEvent" -> {
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getDispatcher" to "dispatcher",
                        "getBuildContext" to "registryAccess",
                    )
                )
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterClientCommandsEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                val enclosingCls = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val serverOnlySourceMethods = setOf(
                    "getServer", "hasPermissionLevel", "getPlayerOrThrow", "getPlayerOrException",
                    "withLevel", "withEntity", "withPosition", "isExecutedByPlayer",
                )
                val scopeNode: com.github.javaparser.ast.Node = enclosingCls ?: body
                for (mc in scopeNode.findAll(MethodCallExpr::class.java)) {
                    val scStr = mc.scope.map { it.toString() }.orElse("")
                    val isCmdSource = scStr.endsWith(".getSource()") || scStr == "source"
                    if (isCmdSource && (mc.nameAsString in serverOnlySourceMethods || (mc.nameAsString == "sendFeedback" && mc.arguments.size != 1))) {
                        val mLine = mc.begin.map { it.line }.orElse(line)
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.api.refuse-unmapped-event",
                                javaFile,
                                mLine,
                                "[NON_LOSSLESS_FEATURE] Client command uses server-only CommandSourceStack.${mc.nameAsString}(...) which has no lossless FabricClientCommandSource equivalent."
                            )
                        )
                        return false
                    }
                }
                for (mc in scopeNode.findAll(MethodCallExpr::class.java)) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if ((sc.nameAsString == "CommandManager" || sc.nameAsString == "Commands") &&
                        mc.nameAsString in setOf("literal", "argument")
                    ) {
                        sc.setName("ClientCommandManager")
                    }
                }
                for (t in scopeNode.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.nameAsString == "ServerCommandSource" || t.nameAsString == "CommandSourceStack") {
                        t.removeScope()
                        t.setName("FabricClientCommandSource")
                    }
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.RegisterClientCommandsEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback")
                addedImports.add("net.fabricmc.fabric.api.client.command.v2.ClientCommandManager")
                addedImports.add("net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource")
                addedImports.add("com.mojang.brigadier.CommandDispatcher")
                addedImports.add("net.minecraft.command.CommandRegistryAccess")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("CommandDispatcher<FabricClientCommandSource>"), "dispatcher"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("CommandRegistryAccess"), "registryAccess"),
                    )
                )
                initStmts.add("ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> $callTarget(dispatcher, registryAccess));")
                true
            }
            eventType == "ItemTooltipEvent" -> {
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getItemStack" to "stack",
                        "getContext" to "context",
                        "getFlags" to "type",
                        "getToolTip" to "lines",
                    )
                )
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[NON_LOSSLESS_FEATURE] Unsupported ItemTooltipEvent member usage on '$pName' (e.g. getEntity()) in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.player.ItemTooltipEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback")
                addedImports.add("net.minecraft.item.Item")
                addedImports.add("net.minecraft.item.ItemStack")
                addedImports.add("net.minecraft.item.tooltip.TooltipType")
                addedImports.add("net.minecraft.text.Text")
                addedImports.add("java.util.List")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("ItemStack"), "stack"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("Item.TooltipContext"), "context"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("TooltipType"), "type"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("List<Text>"), "lines"),
                    )
                )
                initStmts.add("ItemTooltipCallback.EVENT.register((stack, context, type, lines) -> $callTarget(stack, context, type, lines));")
                true
            }
            eventType == "RegisterKeyMappingsEvent" -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "register" && mc.arguments.size == 1) {
                        mc.setScope(NameExpr("KeyBindingHelper"))
                        mc.setName("registerKeyBinding")
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterKeyMappingsEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent")
                addedImports.add("net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                true
            }
            eventType == "RegisterMenuScreensEvent" -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "register" && mc.arguments.size == 2) {
                        mc.setScope(NameExpr("HandledScreens"))
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterMenuScreensEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.RegisterMenuScreensEvent")
                addedImports.add("net.minecraft.client.gui.screen.ingame.HandledScreens")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                true
            }
            eventType == "RegisterColorHandlersEvent.Block" || eventType == "Block" && methodUnit.cu.imports.any { it.nameAsString == "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Block" } -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "register" && mc.arguments.size >= 2) {
                        mc.setScope(Java21Parser.parseExpression("ColorProviderRegistry.BLOCK"))
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterColorHandlersEvent.Block member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.RegisterColorHandlersEvent")
                addedImports.add("net.fabricmc.fabric.api.client.rendering.v1.ColorProviderRegistry")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                true
            }
            eventType == "RegisterColorHandlersEvent.Item" || eventType == "Item" && methodUnit.cu.imports.any { it.nameAsString == "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item" } -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "register" && mc.arguments.size >= 2) {
                        mc.setScope(Java21Parser.parseExpression("ColorProviderRegistry.ITEM"))
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterColorHandlersEvent.Item member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.RegisterColorHandlersEvent")
                addedImports.add("net.fabricmc.fabric.api.client.rendering.v1.ColorProviderRegistry")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                true
            }
            eventType == "EntityRenderersEvent.RegisterLayerDefinitions" || eventType == "RegisterLayerDefinitions" -> {
                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "registerLayerDefinition" && mc.arguments.size == 2) {
                        mc.setScope(NameExpr("EntityModelLayerRegistry"))
                        mc.setName("registerModelLayer")
                        val arg1 = mc.arguments[1]
                        if (arg1 !is LambdaExpr && arg1 !is MethodReferenceExpr) {
                            mc.setArgument(1, Java21Parser.parseExpression("() -> ($arg1).get()"))
                        }
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported EntityRenderersEvent.RegisterLayerDefinitions member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.EntityRenderersEvent")
                addedImports.add("net.fabricmc.fabric.api.client.rendering.v1.EntityModelLayerRegistry")
                method.setParameters(NodeList())
                initStmts.add("$callTarget();")
                true
            }
            eventType == "PlayerEvent.PlayerChangedDimensionEvent" || eventType == "PlayerChangedDimensionEvent" -> {
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getEntity" to "_mpPlayer",
                        "getFrom" to "_mpOrigin.getRegistryKey()",
                        "getTo" to "_mpDestination.getRegistryKey()",
                    )
                )
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported PlayerChangedDimensionEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents")
                addedImports.add("net.minecraft.server.network.ServerPlayerEntity")
                addedImports.add("net.minecraft.server.world.ServerWorld")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("ServerPlayerEntity"), "_mpPlayer"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("ServerWorld"), "_mpOrigin"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("ServerWorld"), "_mpDestination"),
                    )
                )
                initStmts.add("ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) -> $callTarget(player, origin, destination));")
                true
            }
            eventType == "PlayerEvent.PlayerRespawnEvent" || eventType == "PlayerRespawnEvent" -> {
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getEntity" to "_mpNewPlayer",
                        "isEndConquered" to "_mpAlive",
                    )
                )
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported PlayerRespawnEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents")
                addedImports.add("net.minecraft.server.network.ServerPlayerEntity")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("ServerPlayerEntity"), "_mpNewPlayer"),
                        Parameter(com.github.javaparser.ast.type.PrimitiveType.booleanType(), "_mpAlive"),
                    )
                )
                initStmts.add("ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> $callTarget(newPlayer, alive));")
                true
            }
            matchesEventOwner(methodUnit, eventType, "net.neoforged.neoforge.client.event.RegisterGuiLayersEvent") -> {
                val layerCalls = body.findAll(MethodCallExpr::class.java).filter { mc ->
                    (mc.scope.orElse(null) as? NameExpr)?.nameAsString == pName
                }
                if (layerCalls.isEmpty() || !layerCalls.all { it.nameAsString == "registerAboveAll" && it.arguments.size == 2 }) {
                    refusals.add(
                        RuleRefusal(
                            "neo2fabric.api.refuse-unmapped-event",
                            javaFile,
                            line,
                            "[NON_LOSSLESS_FEATURE] RegisterGuiLayersEvent handler '$mName' uses relative layer ordering or unsupported calls; only registerAboveAll maps losslessly to Fabric HudRenderCallback."
                        )
                    )
                    return false
                }
                // Keep both arguments at registration time, in source order. A lambda or
                // method reference needs the mapped Layer SAM as its assignment target;
                // constructing an object from the render callback would repeat its effects.
                val reserved = setOf("_mpLayerIds", "_mpLayerId", "_mpLayer")
                if (!method.type.isVoidType || methodUnit.guiLayersBound || activeUnits.any { it.guiLayersBound } ||
                    method.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier in reserved } ||
                    layerCalls.any { it.parentNode.orElse(null) !is ExpressionStmt ||
                        it.findAncestor(LambdaExpr::class.java).filter { lambda -> body.isAncestorOf(lambda) }.isPresent ||
                        it.findAncestor(CallableDeclaration::class.java).orElse(null) !== method }
                ) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line,
                        "[NON_LOSSLESS_FEATURE] GUI layers require one registration handler with standalone calls and unambiguous local names."))
                    return false
                }
                methodUnit.guiLayersBound = true
                body.statements.add(0, Java21Parser.parseStatement(
                    "java.util.Set<net.minecraft.util.Identifier> _mpLayerIds = new java.util.HashSet<>();"
                ))
                for (mc in layerCalls) {
                    val stmt = mc.parentNode.get() as ExpressionStmt
                    stmt.replace(Java21Parser.parseStatement(
                        "{ final net.minecraft.util.Identifier _mpLayerId = ${mc.arguments[0]}; " +
                            "final net.minecraft.client.gui.LayeredDrawer.Layer _mpLayer = ${mc.arguments[1]}; " +
                            "if (!_mpLayerIds.add(java.util.Objects.requireNonNull(_mpLayerId))) " +
                            "throw new IllegalArgumentException(\"Layer already registered: \" + _mpLayerId); " +
                            "HudRenderCallback.EVENT.register(_mpLayer::render); }"
                    ))
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterGuiLayersEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.client.event.RegisterGuiLayersEvent")
                addedImports.add("net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback")
                accepted.add("neo2fabric.api.gui-layers")
                method.setParameters(NodeList())
                // A common @Mod constructor can subscribe to a client-only event.
                // Never evaluate the layer id, renderer or client classes on a server.
                initStmts.add(
                    "if (net.fabricmc.loader.api.FabricLoader.getInstance().getEnvironmentType() == " +
                        "net.fabricmc.api.EnvType.CLIENT) { $callTarget(); }"
                )
                true
            }
            matchesEventOwner(methodUnit, eventType, "net.neoforged.neoforge.event.level.BlockEvent.BreakEvent") -> {
                // A NeoForge cancellation mutates the event. It does not return from the
                // handler. Keep its void control flow (including finally) and read the final
                // cancellation state only after the handler returns to the Fabric callback.
                val generated = setOf("_mpWorld", "_mpPlayer", "_mpPos", "_mpState", "_mpBlockEntity", "_mpCanceled")
                if (!method.type.isVoidType ||
                    method.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier in generated } ||
                    callerUnit.cu.findAll(CallableDeclaration::class.java).any { existing ->
                        (existing !is MethodDeclaration || existing.nameAsString in setOf("onInitialize", "onInitializeClient", "onInitializeServer")) &&
                            existing.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier in generated }
                    } ||
                    body.findAll(NameExpr::class.java).any { ref ->
                        ref.nameAsString == pName && (ref.findAncestor(CallableDeclaration::class.java).orElse(null) !== method ||
                            ref.findAncestor(LambdaExpr::class.java).filter { body.isAncestorOf(it) }.isPresent)
                    }
                ) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line,
                        "[UNSUPPORTED_LOADER_API] Break event in '$mName' escapes its handler or conflicts with the generated callback."))
                    return false
                }
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getLevel" to "_mpWorld",
                        "getPlayer" to "_mpPlayer",
                        "getPos" to "_mpPos",
                        "getState" to "_mpState",
                        "isCanceled" to "_mpCanceled[0]",
                    ),
                )
                for (es in body.findAll(ExpressionStmt::class.java).toList()) {
                    val mc = es.expression as? MethodCallExpr ?: continue
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "setCanceled" && mc.arguments.size == 1) {
                        mc.replace(Java21Parser.parseExpression("_mpCanceled[0] = ${mc.arguments[0]}"))
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported BlockEvent.BreakEvent member or delegation on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.level.BlockEvent")
                migratedNeoImports.add("net.neoforged.neoforge.event.level.BlockEvent.BreakEvent")
                callerUnit.addedImports.add("net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents")
                addedImports.addAll(
                    listOf(
                        "net.minecraft.world.WorldAccess",
                        "net.minecraft.entity.player.PlayerEntity",
                        "net.minecraft.util.math.BlockPos",
                        "net.minecraft.block.BlockState",
                        "net.minecraft.block.entity.BlockEntity",
                    )
                )
                method.setParameters(
                    NodeList(
                        // BlockEvent#getLevel is LevelAccessor. Keep that static type so
                        // instanceof World world pattern variables remain legal in Java.
                        Parameter(Java21Parser.parseClassOrInterfaceType("WorldAccess"), "_mpWorld"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("PlayerEntity"), "_mpPlayer"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("BlockPos"), "_mpPos"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("BlockState"), "_mpState"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("BlockEntity"), "_mpBlockEntity"),
                        Parameter(com.github.javaparser.ast.type.ArrayType(com.github.javaparser.ast.type.PrimitiveType.booleanType()), "_mpCanceled"),
                    )
                )
                initStmts.add(
                    "PlayerBlockBreakEvents.BEFORE.register((_mpWorld, _mpPlayer, _mpPos, _mpState, _mpBlockEntity) -> { " +
                        "boolean[] _mpCanceled = new boolean[1]; " +
                        "$callTarget(_mpWorld, _mpPlayer, _mpPos, _mpState, _mpBlockEntity, _mpCanceled); " +
                        "return !_mpCanceled[0]; });"
                )
                true
            }
            eventType == "BuildCreativeModeTabContentsEvent" -> {
                val helperMethodsToConvert = linkedSetOf<MethodDeclaration>()
                val tabHooks = convertBuildCreativeTabBody(body, pName, enclosingType, helperMethodsToConvert)
                if (tabHooks == null) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[NON_LOSSLESS_FEATURE] BuildCreativeModeTabContentsEvent handler '$mName' uses non-trivial logic without a lossless automatic ItemGroupEvents mapping."))
                    return false
                }
                for (hm in helperMethodsToConvert) {
                    rewriteCreativeTabHelperMethod(hm)
                    addedImports.add("net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries")
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent")
                addedImports.add("net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents")
                method.setParameters(NodeList())
                body.statements.clear()
                for (hookStmt in tabHooks) {
                    body.addStatement(Java21Parser.parseStatement(hookStmt))
                }
                initStmts.add("$callTarget();")
                true
            }
            else -> {
                refusals.add(
                    RuleRefusal(
                        "neo2fabric.api.refuse-unmapped-event",
                        javaFile,
                        line,
                        "[UNSUPPORTED_LOADER_API] NeoForge event '$eventType' on handler '$mName' has no registered lossless Fabric API bridge."
                    )
                )
                false
            }
        }
    }

    private fun extractTabKeyFromCond(cond: Expression, pName: String, tabVarName: String? = null): String? {
        val isTabExpr = { e: Expression ->
            isZeroArgCallOn(e, pName, "getTabKey") || (tabVarName != null && e is NameExpr && e.nameAsString == tabVarName)
        }
        if (cond is BinaryExpr && cond.operator == BinaryExpr.Operator.EQUALS) {
            return when {
                isTabExpr(cond.left) -> cond.right.toString()
                isTabExpr(cond.right) -> cond.left.toString()
                else -> null
            }
        }
        if (cond is MethodCallExpr && cond.nameAsString == "equals" && cond.arguments.size == 1) {
            val sc = cond.scope.orElse(null) ?: return null
            return when {
                isTabExpr(sc) -> cond.arguments[0].toString()
                isTabExpr(cond.arguments[0]) -> sc.toString()
                else -> null
            }
        }
        return null
    }

    private fun extractTabKeyFromNegatedCond(cond: Expression, pName: String, tabVarName: String? = null): String? {
        val isTabExpr = { e: Expression ->
            isZeroArgCallOn(e, pName, "getTabKey") || (tabVarName != null && e is NameExpr && e.nameAsString == tabVarName)
        }
        if (cond is BinaryExpr && cond.operator == BinaryExpr.Operator.NOT_EQUALS) {
            return when {
                isTabExpr(cond.left) -> cond.right.toString()
                isTabExpr(cond.right) -> cond.left.toString()
                else -> null
            }
        }
        if (cond is com.github.javaparser.ast.expr.UnaryExpr && cond.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
            return extractTabKeyFromCond(cond.expression, pName, tabVarName)
        }
        return null
    }

    private fun formatCreativeInsertCall(entriesVar: String, isAfter: Boolean, args: List<Expression>): String {
        val methodName = if (isAfter) "addAfter" else "addBefore"
        if (args.size >= 3) {
            val visStr = args[2].toString()
            if (!visStr.endsWith("PARENT_AND_SEARCH_TABS")) {
                return "$entriesVar.$methodName(${args[0]}, java.util.List.of(${args[1]}), $visStr);"
            }
        }
        return "$entriesVar.$methodName(${args[0]}, ${args[1]});"
    }

    private fun isValidCreativeTabHelper(hm: MethodDeclaration): Boolean {
        if (hm.parameters.isEmpty() || hm.parameters[0].typeAsString != "BuildCreativeModeTabContentsEvent") return false
        val hBody = hm.body.orElse(null) ?: return false
        val hpName = hm.parameters[0].nameAsString
        val eventCalls = hBody.findAll(MethodCallExpr::class.java).filter { mc ->
            (mc.scope.orElse(null) as? NameExpr)?.nameAsString == hpName
        }
        if (eventCalls.isEmpty()) return false
        val allSupported = eventCalls.all { mc ->
            (mc.nameAsString == "accept" && mc.arguments.size == 1) ||
                (mc.nameAsString == "acceptAll" && mc.arguments.size == 1) ||
                (mc.nameAsString == "insertAfter" && mc.arguments.size >= 2) ||
                (mc.nameAsString == "insertBefore" && mc.arguments.size >= 2)
        }
        if (!allSupported) return false
        val totalNameRefs = hBody.findAll(NameExpr::class.java).count { it.nameAsString == hpName }
        return totalNameRefs == eventCalls.size
    }

    private fun rewriteCreativeTabHelperMethod(hm: MethodDeclaration) {
        if (hm.parameters.isEmpty() || hm.parameters[0].typeAsString != "BuildCreativeModeTabContentsEvent") return
        val hpName = hm.parameters[0].nameAsString
        hm.parameters[0].setType(Java21Parser.parseClassOrInterfaceType("FabricItemGroupEntries"))
        val hBody = hm.body.orElse(null) ?: return
        for (es in hBody.findAll(ExpressionStmt::class.java).toList()) {
            val mc = es.expression as? MethodCallExpr ?: continue
            val sc = mc.scope.orElse(null) as? NameExpr ?: continue
            if (sc.nameAsString != hpName) continue
            when {
                mc.nameAsString == "accept" && mc.arguments.size == 1 ->
                    es.replace(Java21Parser.parseStatement("$hpName.add(${mc.arguments[0]});"))
                mc.nameAsString == "acceptAll" && mc.arguments.size == 1 ->
                    es.replace(Java21Parser.parseStatement("(${mc.arguments[0]}).forEach($hpName::add);"))
                mc.nameAsString == "insertAfter" && mc.arguments.size >= 2 ->
                    es.replace(Java21Parser.parseStatement(formatCreativeInsertCall(hpName, true, mc.arguments)))
                mc.nameAsString == "insertBefore" && mc.arguments.size >= 2 ->
                    es.replace(Java21Parser.parseStatement(formatCreativeInsertCall(hpName, false, mc.arguments)))
            }
        }
    }

    private fun convertCreativeTabStatements(
        stmts: List<com.github.javaparser.ast.stmt.Statement>,
        pName: String,
        enclosingType: ClassOrInterfaceDeclaration?,
        helperMethodsToConvert: MutableSet<MethodDeclaration>,
    ): List<String>? {
        val addCalls = mutableListOf<String>()
        for (ts in stmts) {
            val es = ts as? ExpressionStmt ?: return null
            val mc = es.expression as? MethodCallExpr ?: return null
            val sc = mc.scope.orElse(null)
            if (sc is NameExpr && sc.nameAsString == pName) {
                when {
                    mc.nameAsString == "accept" && mc.arguments.size == 1 -> addCalls.add("entries.add(${mc.arguments[0]});")
                    mc.nameAsString == "acceptAll" && mc.arguments.size == 1 -> addCalls.add("(${mc.arguments[0]}).forEach(entries::add);")
                    mc.nameAsString == "insertAfter" && mc.arguments.size >= 2 -> addCalls.add(formatCreativeInsertCall("entries", true, mc.arguments))
                    mc.nameAsString == "insertBefore" && mc.arguments.size >= 2 -> addCalls.add(formatCreativeInsertCall("entries", false, mc.arguments))
                    else -> return null
                }
            } else if ((sc == null || sc is ThisExpr) && enclosingType != null &&
                mc.arguments.isNotEmpty() && (mc.arguments[0] as? NameExpr)?.nameAsString == pName
            ) {
                val helper = enclosingType.methods.firstOrNull { hm ->
                    hm.nameAsString == mc.nameAsString && hm.parameters.size == mc.arguments.size && isValidCreativeTabHelper(hm)
                } ?: return null
                helperMethodsToConvert.add(helper)
                val restArgs = mc.arguments.drop(1).joinToString(", ") { it.toString() }
                val prefix = if (sc is ThisExpr) "this." else ""
                val callArgs = if (restArgs.isEmpty()) "entries" else "entries, $restArgs"
                addCalls.add("$prefix${mc.nameAsString}($callArgs);")
            } else {
                return null
            }
        }
        return addCalls
    }

    private fun convertCreativeTabIfChain(
        stmt: IfStmt,
        pName: String,
        tabVarName: String?,
        enclosingType: ClassOrInterfaceDeclaration?,
        helperMethodsToConvert: MutableSet<MethodDeclaration>,
        out: MutableList<String>,
    ): Boolean {
        val tabKeyExpr = extractTabKeyFromCond(stmt.condition, pName, tabVarName) ?: return false
        val thenStmts = if (stmt.thenStmt.isBlockStmt) stmt.thenStmt.asBlockStmt().statements else listOf(stmt.thenStmt)
        val addCalls = convertCreativeTabStatements(thenStmts, pName, enclosingType, helperMethodsToConvert) ?: return false
        out.add("ItemGroupEvents.modifyEntriesEvent($tabKeyExpr).register(entries -> { ${addCalls.joinToString(" ")} });")
        if (stmt.elseStmt.isPresent) {
            val elseS = stmt.elseStmt.get()
            if (elseS !is IfStmt) return false
            return convertCreativeTabIfChain(elseS, pName, tabVarName, enclosingType, helperMethodsToConvert, out)
        }
        return true
    }

    private fun convertBuildCreativeTabBody(
        body: BlockStmt,
        pName: String,
        enclosingType: ClassOrInterfaceDeclaration? = null,
        helperMethodsToConvert: MutableSet<MethodDeclaration> = linkedSetOf(),
    ): List<String>? {
        if (body.statements.isEmpty()) return emptyList()
        var startIdx = 0
        var tabVarName: String? = null
        val firstEs = body.statements[0] as? ExpressionStmt
        val firstVde = firstEs?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr
        if (firstVde != null && firstVde.variables.size == 1) {
            val v = firstVde.variables[0]
            val init = v.initializer.orElse(null)
            if (init != null && isZeroArgCallOn(init, pName, "getTabKey")) {
                tabVarName = v.nameAsString
                startIdx = 1
            }
        }
        val remaining = body.statements.drop(startIdx)
        if (remaining.isEmpty()) return emptyList()

        // Guard-clause idiom: `if (tab != CreativeModeTabs.X) return; event.accept(...);`
        val firstIf = remaining[0] as? IfStmt
        if (firstIf != null && firstIf.elseStmt.isEmpty && remaining.size >= 2) {
            val guardThen = if (firstIf.thenStmt.isBlockStmt) firstIf.thenStmt.asBlockStmt().statements else listOf(firstIf.thenStmt)
            if (guardThen.size == 1 && guardThen[0] is ReturnStmt) {
                val tabKeyExpr = extractTabKeyFromNegatedCond(firstIf.condition, pName, tabVarName)
                if (tabKeyExpr != null) {
                    val addCalls = convertCreativeTabStatements(remaining.drop(1), pName, enclosingType, helperMethodsToConvert) ?: return null
                    return listOf("ItemGroupEvents.modifyEntriesEvent($tabKeyExpr).register(entries -> { ${addCalls.joinToString(" ")} });")
                }
            }
        }

        val hooks = mutableListOf<String>()
        for (stmt in remaining) {
            if (stmt !is IfStmt) return null
            if (!convertCreativeTabIfChain(stmt, pName, tabVarName, enclosingType, helperMethodsToConvert, hooks)) return null
        }
        return hooks
    }

    private fun isZeroArgCallOn(expr: Expression, targetName: String, methodName: String): Boolean {
        val mc = expr as? MethodCallExpr ?: return false
        val sc = mc.scope.orElse(null) as? NameExpr ?: return false
        return sc.nameAsString == targetName && mc.nameAsString == methodName && mc.arguments.isEmpty()
    }

    private fun extractAnnotationEnumArg(ann: AnnotationExpr, key: String): String? {
        val expr = when {
            ann.isNormalAnnotationExpr -> ann.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == key }?.value
            ann.isSingleMemberAnnotationExpr && key == "value" -> ann.asSingleMemberAnnotationExpr().memberValue
            else -> null
        } ?: return null
        val s = expr.toString()
        return s.substringAfterLast('.').takeIf { it == "CLIENT" || it == "DEDICATED_SERVER" }
    }

    private fun extractAnnotationStringArg(ann: AnnotationExpr, key: String): String? {
        val expr = when {
            ann.isNormalAnnotationExpr -> ann.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == key }?.value
            ann.isSingleMemberAnnotationExpr && key == "value" -> ann.asSingleMemberAnnotationExpr().memberValue
            else -> null
        } ?: return null
        return (expr as? StringLiteralExpr)?.asString()
    }

    private fun extractAnnotationBoolArg(ann: AnnotationExpr?, key: String): Boolean? {
        if (ann == null) return null
        val expr = when {
            ann.isNormalAnnotationExpr -> ann.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == key }?.value
            ann.isSingleMemberAnnotationExpr && key == "value" -> ann.asSingleMemberAnnotationExpr().memberValue
            else -> null
        } ?: return null
        return (expr as? BooleanLiteralExpr)?.value
    }
}
