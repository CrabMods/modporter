package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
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
import kotlin.io.path.isDirectory
import kotlin.io.path.writeText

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
        "STRUCTURE_PROCESSOR" to "Registries.STRUCTURE_PROCESSOR",
    )

    private val lifecycleEventMap = mapOf(
        "ServerAboutToStartEvent" to ("ServerLifecycleEvents.SERVER_STARTING" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
        "ServerStartingEvent" to ("ServerLifecycleEvents.SERVER_STARTING" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
        "ServerStartedEvent" to ("ServerLifecycleEvents.SERVER_STARTED" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
        "ServerStoppingEvent" to ("ServerLifecycleEvents.SERVER_STOPPING" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
        "ServerStoppedEvent" to ("ServerLifecycleEvents.SERVER_STOPPED" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"),
    )

    private val tickEventMap = mapOf(
        "ServerTickEvent.Pre" to ("ServerTickEvents.START_SERVER_TICK" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents"),
        "ServerTickEvent.Post" to ("ServerTickEvents.END_SERVER_TICK" to "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents"),
        "ClientTickEvent.Pre" to ("ClientTickEvents.START_CLIENT_TICK" to "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents"),
        "ClientTickEvent.Post" to ("ClientTickEvents.END_CLIENT_TICK" to "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents"),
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
        for (javaFile in info.allJavaFiles) {
            val res = parser.parse(javaFile)
            if (!res.isSuccessful || res.result.isEmpty) continue
            val cu = res.result.get()
            units.add(ParsedUnit(javaFile, cu))
        }

        // =========================================================================
        // PHASE 0: Pre-generated build-time datagen exclusion (strictly guarded!)
        // ONLY when src/generated/resources exists with files AND zero non-datagen
        // runtime classes reference the datagen class.
        // =========================================================================
        val genResDir = root.resolve("src/generated/resources")
        val hasPreGeneratedResources = genResDir.isDirectory() && Files.walk(genResDir).use { s ->
            s.anyMatch { Files.isRegularFile(it) && !it.toString().contains(".cache") }
        }
        if (hasPreGeneratedResources) {
            val datagenCandidates = units.filter { isBuildTimeOnlyDatagenUnit(it.cu) }
            if (datagenCandidates.isNotEmpty()) {
                val nonDatagenUnits = units.filter { it !in datagenCandidates }
                val nonDatagenText = nonDatagenUnits.joinToString("\n") { it.cu.toString() }
                for (dg in datagenCandidates) {
                    val primaryName = dg.cu.primaryTypeName.orElse(null)
                        ?: dg.cu.types.firstOrNull()?.nameAsString
                        ?: continue
                    val referencedAtRuntime = Regex("""\b${Regex.escape(primaryName)}\b""").containsMatchIn(nonDatagenText)
                    if (!referencedAtRuntime) {
                        dg.deletedDatagen = true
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
                        if (write) Files.deleteIfExists(dg.file)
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

        val defaultModId = sdk.cachedModsToml(root)?.mods?.firstOrNull()?.modId ?: info.primaryModId ?: "mod"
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
            val genPath = if (write) {
                NeoForgeToFabricConfigBridgeGenerator.generate(info.primaryJavaRoot, modPkg)
            } else {
                info.primaryJavaRoot.resolve((if (modPkg.isEmpty()) "" else "${modPkg.replace('.', '/')}/") + "ModPorterConfigSpec.java")
            }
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

        // Collect ModConfigEvent listener methods on all non-refused classes BEFORE Phase B
        val configHandlersByClass = linkedMapOf<String, ConfigHandlerInfo>()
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
                        configHandlersByClass[td.nameAsString] = ConfigHandlerInfo(td.nameAsString, loading, reloading)
                    }
                }
            }
        }

        // =========================================================================
        // PHASE A: Convert DeferredRegister in ALL classes (@Mod + helper classes)
        // =========================================================================
        val convertedRegisterClasses = linkedMapOf<Pair<String, String>, String>()
        val convertedHelperClassesWithRegister = linkedSetOf<String>()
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
                if (res.regFieldNames.isNotEmpty() || res.holderFieldNames.isNotEmpty()) {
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
                    for (rf in res.regFieldNames) {
                        convertedRegisterClasses[clsSimple to rf] = clsSimple
                    }
                    if (!isModClass) convertedHelperClassesWithRegister.add(clsSimple)
                    if (res.holderFieldNames.isNotEmpty()) {
                        convertedHoldersByClass.computeIfAbsent(clsSimple) { linkedSetOf() }.addAll(res.holderFieldNames)
                        convertedHoldersByFqn.computeIfAbsent(clsFqn) { linkedSetOf() }.addAll(res.holderFieldNames)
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
            val hasImportPrefix = { prefix: String -> cu.imports.any { it.nameAsString.startsWith(prefix) } }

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

            // 5. @GameTestHolder -> Fabric fabric-gametest entrypoint
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val gtAnn = td.annotations.firstOrNull { it.nameAsString == "GameTestHolder" } ?: continue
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
                    for (stmt in ctor.body.statements) {
                        // Handle `if (dist.isClient()) { container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new); }`
                        if (stmt is IfStmt && containerParamName != null && isOnlyConfigScreenRegistration(stmt.thenStmt, containerParamName) && stmt.elseStmt.isEmpty) {
                            u.migratedNeoImports.add("net.neoforged.neoforge.client.gui.IConfigScreenFactory")
                            u.migratedNeoImports.add("net.neoforged.neoforge.client.gui.ConfigurationScreen")
                            notes.add(ReportNote("ConfigGUI", "Omitted NeoForge-only built-in IConfigScreenFactory/ConfigurationScreen registration in ${td.nameAsString} (TOML config file remains active)."))
                            continue
                        }
                        val exprStmt = stmt as? ExpressionStmt
                        val mc = exprStmt?.expression as? MethodCallExpr
                        if (mc != null) {
                            val scopeStr = mc.scope.map { it.toString() }.orElse("")
                            when {
                                // container.registerConfig(ModConfig.Type.X, spec)
                                containerParamName != null && scopeStr == containerParamName && mc.nameAsString == "registerConfig" && configBridgeFqn != null -> {
                                    u.addedImports.add(configBridgeFqn)
                                    val argsStr = mc.arguments.joinToString(", ") { it.toString() }
                                    initStmts.add("ModPorterConfigSpec.register(\"$defaultModId\", $argsStr);")
                                    continue
                                }
                                // container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new)
                                containerParamName != null && scopeStr == containerParamName && mc.nameAsString == "registerExtensionPoint" &&
                                    mc.arguments.firstOrNull()?.toString() == "IConfigScreenFactory.class" -> {
                                    u.migratedNeoImports.add("net.neoforged.neoforge.client.gui.IConfigScreenFactory")
                                    u.migratedNeoImports.add("net.neoforged.neoforge.client.gui.ConfigurationScreen")
                                    notes.add(ReportNote("ConfigGUI", "Omitted NeoForge-only IConfigScreenFactory registration in ${td.nameAsString}."))
                                    continue
                                }
                                // eventBus.register(ConfigClass.class)
                                busParamName != null && scopeStr == busParamName && mc.nameAsString == "register" &&
                                    mc.arguments.size == 1 && mc.arguments[0] is ClassExpr && configBridgeFqn != null -> {
                                    val targetCls = (mc.arguments[0] as ClassExpr).type.asString().substringAfterLast('.')
                                    val handlerInfo = configHandlersByClass[targetCls]
                                    if (handlerInfo != null) {
                                        u.addedImports.add(configBridgeFqn)
                                        for (lm in handlerInfo.loadingMethods) {
                                            initStmts.add("ModPorterConfigSpec.addLoadingListener($targetCls::$lm);")
                                        }
                                        for (rm in handlerInfo.reloadingMethods) {
                                            initStmts.add("ModPorterConfigSpec.addReloadingListener($targetCls::$rm);")
                                        }
                                        continue
                                    }
                                }
                                // Helper.ITEMS.register(modEventBus); or Helper.register(modEventBus);
                                mc.nameAsString == "register" && busParamName != null &&
                                    mc.arguments.size == 1 && mc.arguments[0].toString() == busParamName -> {
                                    if (scopeStr in ownRegNames) {
                                        // Same @Mod class: static fields run on entrypoint load
                                    } else if (scopeStr in convertedHelperClassesWithRegister) {
                                        initStmts.add("$scopeStr.register();")
                                    } else if (scopeStr.contains('.')) {
                                        val ownerCls = scopeStr.substringBeforeLast('.')
                                        initStmts.add("$ownerCls.register();")
                                    }
                                    continue
                                }
                                // modEventBus.addListener(...)
                                busParamName != null && scopeStr == busParamName && mc.nameAsString == "addListener" -> {
                                    if (convertAddListenerCall(td, mc, initStmts, u.addedImports, u.migratedNeoImports, javaFile, refusals)) {
                                        accepted.add("neo2fabric.api.event-bridge")
                                    } else {
                                        val line = mc.begin.map { it.line }.orElse(1)
                                        refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported modEventBus.addListener(...) expression: $mc"))
                                    }
                                    continue
                                }
                                // NeoForge.EVENT_BUS.addListener(...)
                                scopeStr == "NeoForge.EVENT_BUS" && mc.nameAsString == "addListener" -> {
                                    u.migratedNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                                    if (convertAddListenerCall(td, mc, initStmts, u.addedImports, u.migratedNeoImports, javaFile, refusals)) {
                                        accepted.add("neo2fabric.api.event-bridge")
                                    } else {
                                        val line = mc.begin.map { it.line }.orElse(1)
                                        refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported NeoForge.EVENT_BUS.addListener(...) expression: $mc"))
                                    }
                                    continue
                                }
                                // NeoForge.EVENT_BUS.register(this);
                                scopeStr == "NeoForge.EVENT_BUS" && mc.nameAsString == "register" -> {
                                    u.migratedNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                                    val targetExpr = mc.arguments.firstOrNull()?.toString()
                                    if (targetExpr == "this") {
                                        convertSubscribedMethods(td, initStmts, u.addedImports, u.migratedNeoImports, javaFile, refusals, accepted)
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
                    ctor.remove()
                }

                // Convert any @SubscribeEvent methods directly on the @Mod class
                convertSubscribedMethods(td, initStmts, u.addedImports, u.migratedNeoImports, javaFile, refusals, accepted)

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
                convertSubscribedMethods(td, initStmts, u.addedImports, u.migratedNeoImports, javaFile, refusals, accepted)

                // Also attach any ModConfigEvent listeners collected in Phase 0.5!
                val cfgInfo = configHandlersByClass[td.nameAsString]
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
                    val iface = if (isClient) "ClientModInitializer" else "ModInitializer"
                    val ifaceFqn = if (isClient) "net.fabricmc.api.ClientModInitializer" else "net.fabricmc.api.ModInitializer"
                    val initMethod = if (isClient) "onInitializeClient" else "onInitialize"
                    subAnn.remove()
                    u.migratedNeoImports.add("net.neoforged.fml.common.EventBusSubscriber")
                    u.migratedNeoImports.add("net.neoforged.api.distmarker.Dist")
                    if (td.implementedTypes.none { it.nameAsString == iface }) {
                        td.addImplementedType(iface)
                        u.addedImports.add(ifaceFqn)
                    }
                    val m = td.addMethod(initMethod, Modifier.Keyword.PUBLIC)
                    m.addAnnotation("Override")
                    val body = m.body.get()
                    for (code in initStmts) {
                        body.addStatement(Java21Parser.parseStatement(code))
                    }
                    if (isClient) sdk.addClientEntrypoint(root, fqn) else sdk.addMainEntrypoint(root, fqn)
                    u.changed = true
                    val line = td.begin.map { it.line }.orElse(1)
                    changes.add(Change(javaFile, line, "Convert @EventBusSubscriber '${td.nameAsString}' to Fabric $iface", "@EventBusSubscriber", iface, Confidence.HIGH, "neo2fabric.api.event-bridge"))
                    accepted.add("neo2fabric.api.event-bridge")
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
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "get" || mc.arguments.isNotEmpty()) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val shouldUnwrap = when (scope) {
                        is FieldAccessExpr -> {
                            val ownerSimple = scope.scope.toString().substringAfterLast('.')
                            convertedHoldersByClass[ownerSimple]?.contains(scope.nameAsString) == true
                        }
                        is NameExpr -> {
                            if (scope.nameAsString in staticImportedHolders) true
                            else {
                                val enclosingCls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.nameAsString
                                enclosingCls != null && convertedHoldersByClass[enclosingCls]?.contains(scope.nameAsString) == true
                            }
                        }
                        else -> false
                    }
                    if (shouldUnwrap) {
                        val line = mc.begin.map { it.line }.orElse(1)
                        mc.replace(scope.clone())
                        u.changed = true
                        changes.add(Change(javaFile, line, "Unwrap converted DeferredHolder.get()", "$scope.get()", scope.toString(), Confidence.HIGH, "neo2fabric.api.deferred-register"))
                        accepted.add("neo2fabric.api.deferred-register")
                    }
                }
            }

            if (u.changed) {
                cu.imports.removeIf { imp ->
                    val n = imp.nameAsString
                    n in u.migratedNeoImports ||
                        (n.startsWith("net.neoforged.neoforge.event.tick.ServerTickEvent") && "net.neoforged.neoforge.event.tick.ServerTickEvent" in u.migratedNeoImports) ||
                        (n.startsWith("net.neoforged.neoforge.client.event.ClientTickEvent") && "net.neoforged.neoforge.client.event.ClientTickEvent" in u.migratedNeoImports)
                }
                for (imp in u.addedImports) {
                    if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == imp }) {
                        cu.addImport(imp)
                    }
                }
                if (write) {
                    javaFile.writeText(cu.toString(), UTF_8)
                }
            } else if (hasImportPrefix("net.neoforged.")) {
                notes.add(ReportNote("API", "File retains NeoForge imports requiring review: ${info.relativeUnix(javaFile)}"))
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun isBuildTimeOnlyDatagenUnit(cu: CompilationUnit): Boolean {
        val classes = cu.types.filterIsInstance<ClassOrInterfaceDeclaration>()
        if (classes.isEmpty()) return false
        return classes.all { td ->
            val extendsDatagen = td.extendedTypes.any { it.nameAsString in datagenBaseClasses }
            val implCond = td.implementedTypes.any { it.nameAsString == "IConditionBuilder" }
            val onlyGatherData = td.annotations.any { it.nameAsString == "EventBusSubscriber" } &&
                td.methods.isNotEmpty() &&
                td.methods.all { m -> m.parameters.singleOrNull()?.typeAsString == "GatherDataEvent" }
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
        val regFieldNames: Set<String>,
        val holderFieldNames: Set<String>,
    )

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
                    val reg = registryFieldMap[key] ?: continue
                    val modArg = init.arguments.getOrNull(1)?.toString() ?: defaultModIdExpr
                    reg to modArg
                }
                else -> continue
            }
            registerFields[v.nameAsString] = DeferredRegInfo(regRef, modIdArg)
            toRemove.add(fd)
        }

        if (registerFields.isEmpty()) return DeferredConversionResult(emptySet(), emptySet())

        addedImports.add("net.minecraft.registry.Registry")
        addedImports.add("net.minecraft.registry.Registries")
        addedImports.add("net.minecraft.util.Identifier")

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
                    unwrapZeroArgLambda(supplierArg.toString())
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

        toRemove.forEach { it.remove() }

        // Rewrite helper `public static void register(IEventBus eventBus) { ITEMS.register(eventBus); }` -> `public static void register() {}`
        var convertedExistingRegister = false
        for (m in td.methods) {
            if (m.nameAsString == "register" && m.parameters.size == 1 && m.parameters[0].typeAsString == "IEventBus") {
                val b = m.body.orElse(null) ?: continue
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
                    convertedExistingRegister = true
                }
            }
        }

        if (!isModClass && !convertedExistingRegister &&
            td.methods.none { it.nameAsString == "register" && it.parameters.isEmpty() }
        ) {
            val trigger = td.addMethod("register", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
            trigger.setBody(BlockStmt())
        }

        return DeferredConversionResult(registerFields.keys.toSet(), holderFieldNames)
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

    private fun convertAddListenerCall(
        td: ClassOrInterfaceDeclaration,
        mc: MethodCallExpr,
        initStmts: MutableList<String>,
        addedImports: MutableSet<String>,
        migratedNeoImports: MutableSet<String>,
        javaFile: Path,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        if (mc.arguments.size == 1) {
            val arg = mc.arguments[0]
            if (arg.isMethodReferenceExpr) {
                val methodName = arg.asMethodReferenceExpr().identifier
                val method = td.methods.firstOrNull { it.nameAsString == methodName } ?: return false
                return emitEventRegistration(method, initStmts, addedImports, migratedNeoImports, javaFile, refusals)
            }
            return false
        }
        if (mc.arguments.size == 2) {
            val clsArg = mc.arguments[0] as? ClassExpr ?: return false
            val eventType = clsArg.type.asString()
            val handlerArg = mc.arguments[1]
            if (handlerArg is LambdaExpr && handlerArg.parameters.size == 1) {
                val pName = handlerArg.parameters[0].nameAsString
                val bodyBlock = if (handlerArg.body.isBlockStmt) {
                    handlerArg.body.asBlockStmt().clone()
                } else {
                    BlockStmt().apply { addStatement(handlerArg.body.clone()) }
                }
                if (eventType in lifecycleEventMap) {
                    val (hook, fqn) = lifecycleEventMap[eventType]!!
                    val safeParam = if (bodyBlock.toString().contains("server")) "_mpServer" else "server"
                    rewriteEventGetters(bodyBlock, pName, mapOf("getServer" to safeParam))
                    if (hasRemainingEventRefs(bodyBlock, pName)) return false
                    migratedNeoImports.add("net.neoforged.neoforge.event.server.$eventType")
                    addedImports.add(fqn)
                    initStmts.add("$hook.register($safeParam -> $bodyBlock);")
                    return true
                }
            }
        }
        return false
    }

    private fun convertSubscribedMethods(
        td: ClassOrInterfaceDeclaration,
        initStmts: MutableList<String>,
        addedImports: MutableSet<String>,
        migratedNeoImports: MutableSet<String>,
        javaFile: Path,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        for (method in td.methods.toList()) {
            val subAnn = method.annotations.firstOrNull { it.nameAsString == "SubscribeEvent" } ?: continue
            if (emitEventRegistration(method, initStmts, addedImports, migratedNeoImports, javaFile, refusals)) {
                subAnn.remove()
                migratedNeoImports.add("net.neoforged.bus.api.SubscribeEvent")
                accepted.add("neo2fabric.api.event-bridge")
            }
        }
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

    private fun emitEventRegistration(
        method: MethodDeclaration,
        initStmts: MutableList<String>,
        addedImports: MutableSet<String>,
        migratedNeoImports: MutableSet<String>,
        javaFile: Path,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val param = method.parameters.singleOrNull() ?: return false
        val eventType = param.typeAsString
        val pName = param.nameAsString
        val mName = method.nameAsString
        val body = method.body.orElse(null) ?: return false
        val line = method.begin.map { it.line }.orElse(1)

        return when {
            eventType == "FMLCommonSetupEvent" || eventType == "FMLClientSetupEvent" -> {
                for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                    val mc = stmt.expression as? MethodCallExpr ?: continue
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "enqueueWork" && mc.arguments.size == 1) {
                        val arg = mc.arguments[0]
                        if (arg is LambdaExpr && arg.parameters.isEmpty()) {
                            stmt.replace(arg.body.clone())
                        } else {
                            stmt.setExpression(Java21Parser.parseExpression("($arg).run()"))
                        }
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.fml.event.lifecycle.$eventType")
                method.setParameters(NodeList())
                initStmts.add("$mName();")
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
                addedImports.add(fqn)
                addedImports.add("net.minecraft.server.MinecraftServer")
                method.setParameters(NodeList(Parameter(Java21Parser.parseClassOrInterfaceType("MinecraftServer"), safeParam)))
                initStmts.add("$hook.register(server -> $mName(server));")
                true
            }
            eventType in tickEventMap -> {
                val (hook, fqn) = tickEventMap[eventType]!!
                val isClient = eventType.startsWith("ClientTickEvent")
                if (!isClient) {
                    rewriteEventGetters(body, pName, mapOf("getServer" to "server"))
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                addedImports.add(fqn)
                if (isClient) {
                    migratedNeoImports.add("net.neoforged.neoforge.client.event.ClientTickEvent")
                    addedImports.add("net.minecraft.client.MinecraftClient")
                    method.setParameters(NodeList(Parameter(Java21Parser.parseClassOrInterfaceType("MinecraftClient"), "client")))
                    initStmts.add("$hook.register(client -> $mName(client));")
                } else {
                    migratedNeoImports.add("net.neoforged.neoforge.event.tick.ServerTickEvent")
                    addedImports.add("net.minecraft.server.MinecraftServer")
                    method.setParameters(NodeList(Parameter(Java21Parser.parseClassOrInterfaceType("MinecraftServer"), "server")))
                    initStmts.add("$hook.register(server -> $mName(server));")
                }
                true
            }
            eventType == "RegisterCommandsEvent" -> {
                rewriteEventGetters(
                    body,
                    pName,
                    mapOf(
                        "getDispatcher" to "dispatcher",
                        "getBuildContext" to "registryAccess",
                        "getCommandSelection" to "environment",
                    )
                )
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[UNSUPPORTED_LOADER_API] Unsupported RegisterCommandsEvent member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.RegisterCommandsEvent")
                addedImports.add("net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback")
                addedImports.add("com.mojang.brigadier.CommandDispatcher")
                addedImports.add("net.minecraft.server.command.ServerCommandSource")
                addedImports.add("net.minecraft.command.CommandRegistryAccess")
                addedImports.add("net.minecraft.server.command.CommandManager")
                method.setParameters(
                    NodeList(
                        Parameter(Java21Parser.parseClassOrInterfaceType("CommandDispatcher<ServerCommandSource>"), "dispatcher"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("CommandRegistryAccess"), "registryAccess"),
                        Parameter(Java21Parser.parseClassOrInterfaceType("CommandManager.RegistrationEnvironment"), "environment"),
                    )
                )
                initStmts.add("CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> $mName(dispatcher, registryAccess, environment));")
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
                addedImports.add("net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback")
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
                initStmts.add("ItemTooltipCallback.EVENT.register((stack, context, type, lines) -> $mName(stack, context, type, lines));")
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
                initStmts.add("$mName();")
                true
            }
            eventType == "BuildCreativeModeTabContentsEvent" -> {
                val tabHooks = convertBuildCreativeTabBody(body, pName)
                if (tabHooks == null) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "[NON_LOSSLESS_FEATURE] BuildCreativeModeTabContentsEvent handler '$mName' uses non-trivial logic without a lossless automatic ItemGroupEvents mapping."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent")
                addedImports.add("net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents")
                method.setParameters(NodeList())
                body.statements.clear()
                for (hookStmt in tabHooks) {
                    body.addStatement(Java21Parser.parseStatement(hookStmt))
                }
                initStmts.add("$mName();")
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

    private fun convertBuildCreativeTabBody(body: BlockStmt, pName: String): List<String>? {
        if (body.statements.isEmpty()) return emptyList()
        val hooks = mutableListOf<String>()
        for (stmt in body.statements) {
            if (stmt !is IfStmt || stmt.elseStmt.isPresent) return null
            val cond = stmt.condition as? BinaryExpr ?: return null
            if (cond.operator != BinaryExpr.Operator.EQUALS) return null
            val tabKeyExpr = when {
                isZeroArgCallOn(cond.left, pName, "getTabKey") -> cond.right.toString()
                isZeroArgCallOn(cond.right, pName, "getTabKey") -> cond.left.toString()
                else -> return null
            }
            val thenStmts = if (stmt.thenStmt.isBlockStmt) stmt.thenStmt.asBlockStmt().statements else listOf(stmt.thenStmt)
            val addCalls = mutableListOf<String>()
            for (ts in thenStmts) {
                val es = ts as? ExpressionStmt ?: return null
                val mc = es.expression as? MethodCallExpr ?: return null
                val sc = mc.scope.orElse(null) as? NameExpr ?: return null
                if (sc.nameAsString != pName || mc.nameAsString != "accept" || mc.arguments.size != 1) return null
                addCalls.add("entries.add(${mc.arguments[0]});")
            }
            hooks.add("ItemGroupEvents.modifyEntriesEvent($tabKeyExpr).register(entries -> { ${addCalls.joinToString(" ")} });")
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
}
