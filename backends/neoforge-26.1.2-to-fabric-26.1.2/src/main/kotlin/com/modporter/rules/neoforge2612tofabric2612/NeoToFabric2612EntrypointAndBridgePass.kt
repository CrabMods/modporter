package com.modporter.rules.neoforge2612tofabric2612

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Generates clean, side-isolated Fabric 26.1.2 entrypoint bootstraps (`ModInitializer`,
 * `ClientModInitializer`, optional `DedicatedServerModInitializer`) and minimal runtime bridges
 * (`ModporterFabricBus`, `ModporterFabricModContainer`, `ModporterFabricRegistry`,
 * `ModporterFabricEvents`, `ModporterFabricClientEvents`) in `<basePkg>.modporter_fabric`.
 */
internal class NeoToFabric2612EntrypointAndBridgePass(
    private val sdk: NeoToFabric2612SdkContext,
) : Pass {
    override val name = "NeoForge 26.1.2 -> Fabric 26.1.2 Entrypoints & Runtime Bridges"
    override val order = 20

    override val registeredRuleIds = setOf(
        NeoToFabric2612RuleIds.ENTRYPOINT_BOOTSTRAP,
        NeoToFabric2612RuleIds.ENTRYPOINT_CLIENT_BOOTSTRAP,
        NeoToFabric2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
    )

    override fun isApplicable(projectDir: Path): Boolean = NeoToFabric2612ProjectLayout.isNeoForgeProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@26.1.2" &&
            context.target.platform == "fabric@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir)
    override fun apply(projectDir: Path): PassResult = execute(projectDir)

    private fun execute(projectDir: Path): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = NeoToFabric2612ProjectLayout.inspect(root)
        val state = sdk.state(root)
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()

        fun finish(): PassResult {
            val result = exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            state.recordBlocking(result)
            return result
        }

        val modsToml = info.modsTomlFile
        val meta = info.metadata
        if (modsToml == null || meta == null) {
            exec.match(
                NeoToFabric2612RuleIds.ENTRYPOINT_BOOTSTRAP,
                modsToml ?: root.resolve("src/main/resources/META-INF/neoforge.mods.toml"),
                1,
            ).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                info.modsTomlParseError ?: "Missing META-INF/neoforge.mods.toml; cannot synthesize Fabric entrypoints.",
            )
            return finish()
        }

        val modId = meta.modId.trim()
        if (meta.modsBlockCount > 1 || modId.isBlank() || meta.version.isBlank() || meta.license.isBlank() ||
            (meta.modLoader.isNotBlank() && meta.modLoader != "javafml")
        ) {
            // Refused fail-closed by BuildAndMetadataPass / ApiPass; do not emit files
            return finish()
        }
        if (!FABRIC_MOD_ID_RX.matches(modId)) {
            exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_BOOTSTRAP, modsToml, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Mod id '$modId' does not match Fabric modId contract (${FABRIC_MOD_ID_RX.pattern}); renaming would break namespaces/saves.",
            )
            return finish()
        }

        val basePkg = state.basePackage.ifBlank {
            NeoToFabric2612ApiPass.deriveBasePackage(info, emptyMap(), modId)
        }
        state.basePackage = basePkg
        val bridgePkg = "$basePkg.modporter_fabric"
        val bridgeDirRel = bridgePkg.replace('.', '/')

        fun emitFile(ruleId: String, relPath: String, description: String, content: String) {
            val target = info.primaryJavaRoot.resolve(relPath).toAbsolutePath().normalize()
            val m = exec.match(ruleId, target, 1)
            val collides = when {
                target in state.stagedDeletes -> false
                target in state.stagedWrites -> state.stagedWrites[target] != content
                Files.exists(target) -> !target.isRegularFile() || target.readText() != content
                else -> false
            }
            if (collides) {
                m.refuse(
                    RefusalCategory.AMBIGUOUS_TARGET,
                    "Generated Fabric support file '$relPath' collides with existing project file; refusing to overwrite.",
                )
                return
            }
            m.accept()
            changes.add(Change(target, 1, description, "(generated)", relPath, Confidence.HIGH, ruleId))
            state.stageWrite(target, content)
        }

        val mainMods = state.modEntrypoints.filter { it.side == NeoToFabric2612SdkContext.TargetSide.BOTH }
        val clientMods = state.modEntrypoints.filter { it.side == NeoToFabric2612SdkContext.TargetSide.CLIENT }
        val serverMods = state.modEntrypoints.filter { it.side == NeoToFabric2612SdkContext.TargetSide.SERVER }

        val mainSubs = state.subscriberMethods.filter { it.side == NeoToFabric2612SdkContext.TargetSide.BOTH }
        val clientSubs = state.subscriberMethods.filter { it.side == NeoToFabric2612SdkContext.TargetSide.CLIENT }
        val serverSubs = state.subscriberMethods.filter { it.side == NeoToFabric2612SdkContext.TargetSide.SERVER }

        val needMainBootstrap = mainMods.isNotEmpty() || mainSubs.isNotEmpty() || state.biomeSpawns.isNotEmpty() || state.needsNetworkingBridge || state.needsEnumArgumentBridge || state.needsServerHooks
        val needClientBootstrap = state.needsClientBootstrap || clientMods.isNotEmpty() || clientSubs.isNotEmpty() || state.needsClientEventsBridge || state.needsNetworkingBridge
        val needServerBootstrap = state.needsServerBootstrap || serverMods.isNotEmpty() || serverSubs.isNotEmpty()

        val needNetworking = state.needsNetworkingBridge
        val needConfig = state.needsConfigBridge
        val needBus = state.needsBusBridge || state.needsRegistryBridge || needNetworking || needConfig || mainSubs.any { it.isModBusEvent }
        val needEvents = state.needsEventsBridge || state.needsServerHooks || needBus || needNetworking || needConfig || mainSubs.any { !it.isModBusEvent } || serverSubs.isNotEmpty()
        val needClientEvents = state.needsClientEventsBridge || needNetworking || clientSubs.isNotEmpty()

        if (needNetworking) {
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterFabricNetworking.java",
                "Generate server-safe Fabric 26.1.2 custom payload networking bridge",
                generateNetworkingBridge(bridgePkg),
            )
        }
        if (needConfig) {
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterFabricConfig.java",
                "Generate server-safe Fabric 26.1.2 TOML ModConfigSpec persistence bridge",
                generateConfigBridge(bridgePkg),
            )
        }
        if (needEvents) {
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterFabricEvents.java",
                "Generate server-safe Fabric 26.1.2 common event bridge",
                generateCommonEventsBridge(bridgePkg, needNetworking, needConfig),
            )
        }
        if (needBus) {
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterFabricBus.java",
                "Generate Fabric 26.1.2 mod-lifecycle bus bridge",
                generateBusBridge(bridgePkg, needNetworking, needConfig),
            )
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterFabricModContainer.java",
                "Generate Fabric 26.1.2 ModContainer bridge",
                generateModContainerBridge(bridgePkg, needConfig),
            )
        }
        if (state.needsRegistryBridge) {
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterFabricRegistry.java",
                "Generate Fabric 26.1.2 DeferredRegister / DeferredHolder registry bridge",
                generateRegistryBridge(bridgePkg),
            )
        }
        if (state.needsEnumArgumentBridge) {
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterFabricEnumArgument.java",
                "Generate Fabric 26.1.2 EnumArgument ArgumentTypeRegistry bridge",
                generateEnumArgumentBridge(bridgePkg),
            )
        }
        if (needClientEvents) {
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterFabricClientEvents.java",
                "Generate client-isolated Fabric 26.1.2 client event bridge",
                generateClientEventsBridge(bridgePkg, needNetworking),
            )
        }

        if (needMainBootstrap) {
            val fqn = "$bridgePkg.ModporterFabricBootstrap"
            state.generatedMainEntrypointFqn.add(fqn)
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_BOOTSTRAP,
                "$bridgeDirRel/ModporterFabricBootstrap.java",
                "Generate Fabric ModInitializer bootstrap for '$modId'",
                generateMainBootstrap(bridgePkg, modId, mainMods, mainSubs, state.biomeSpawns, needBus, needNetworking, state.needsEnumArgumentBridge, state.needsServerHooks),
            )
        }
        if (needClientBootstrap) {
            val fqn = "$bridgePkg.ModporterFabricClientBootstrap"
            state.generatedClientEntrypointFqn.add(fqn)
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_CLIENT_BOOTSTRAP,
                "$bridgeDirRel/ModporterFabricClientBootstrap.java",
                "Generate Fabric ClientModInitializer bootstrap for '$modId'",
                generateClientBootstrap(bridgePkg, modId, clientMods, clientSubs, needBus, needClientEvents, needNetworking),
            )
        }
        if (needServerBootstrap) {
            val fqn = "$bridgePkg.ModporterFabricServerBootstrap"
            state.generatedServerEntrypointFqn.add(fqn)
            emitFile(
                NeoToFabric2612RuleIds.ENTRYPOINT_BOOTSTRAP,
                "$bridgeDirRel/ModporterFabricServerBootstrap.java",
                "Generate Fabric DedicatedServerModInitializer bootstrap for '$modId'",
                generateServerBootstrap(bridgePkg, modId, serverMods, serverSubs, needBus),
            )
        }

        return finish()
    }

    private fun instantiateModStmt(spec: NeoToFabric2612SdkContext.ModEntrypointSpec): String {
        val args = spec.ctorParams.joinToString(", ") { param ->
            when (param) {
                NeoToFabric2612SdkContext.ModCtorParam.BUS -> "modBus"
                NeoToFabric2612SdkContext.ModCtorParam.CONTAINER -> "modContainer"
                NeoToFabric2612SdkContext.ModCtorParam.DIST -> "net.fabricmc.loader.api.FabricLoader.getInstance().getEnvironmentType()"
            }
        }
        return "new ${spec.classFqn}($args);"
    }

    private fun needsBusOrContainer(mods: List<NeoToFabric2612SdkContext.ModEntrypointSpec>): Boolean =
        mods.any {
            NeoToFabric2612SdkContext.ModCtorParam.BUS in it.ctorParams ||
                NeoToFabric2612SdkContext.ModCtorParam.CONTAINER in it.ctorParams
        }

    private fun generateMainBootstrap(
        bridgePkg: String,
        modId: String,
        mods: List<NeoToFabric2612SdkContext.ModEntrypointSpec>,
        subs: List<NeoToFabric2612SdkContext.SubscriberMethodSpec>,
        biomeSpawns: List<NeoToFabric2612SdkContext.BiomeSpawnEntry>,
        needBus: Boolean,
        needNetworking: Boolean,
        needEnumArgument: Boolean,
        needServerHooks: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("package $bridgePkg;")
        sb.appendLine()
        sb.appendLine("import net.fabricmc.api.ModInitializer;")
        sb.appendLine()
        sb.appendLine("public final class ModporterFabricBootstrap implements ModInitializer {")
        sb.appendLine("    public static final String MOD_ID = \"$modId\";")
        sb.appendLine()
        sb.appendLine("    @Override")
        sb.appendLine("    public void onInitialize() {")
        if (needServerHooks) {
            sb.appendLine("        ModporterFabricEvents.initServerTracking();")
        }
        if (needEnumArgument) {
            sb.appendLine("        ModporterFabricEnumArgument.register(MOD_ID);")
        }
        if (needNetworking) {
            sb.appendLine("        ModporterFabricNetworking.initServerLifecycle();")
        }
        if (needBus) {
            sb.appendLine("        ModporterFabricBus modBus = new ModporterFabricBus();")
            sb.appendLine("        ModporterFabricModContainer modContainer = new ModporterFabricModContainer(MOD_ID, modBus);")
        }
        for (m in mods) {
            sb.appendLine("        ${instantiateModStmt(m)}")
        }
        for (sub in subs) {
            val evSpec = NeoToFabric2612ApiPass.SUPPORTED_EVENTS[sub.eventFqn] ?: continue
            val wrapperFqn = "$bridgePkg.ModporterFabricEvents.${evSpec.wrapperSimpleName}"
            if (sub.isModBusEvent) {
                sb.appendLine("        modBus.addListener($wrapperFqn.class, ${sub.classFqn}::${sub.methodName});")
            } else {
                sb.appendLine("        ModporterFabricEvents.EVENT_BUS.addListener($wrapperFqn.class, ${sub.classFqn}::${sub.methodName});")
            }
        }
        if (needBus) {
            sb.appendLine("        modBus.dispatchInit();")
        }
        for (sp in biomeSpawns) {
            sb.appendLine("        {")
            sb.appendLine("            net.minecraft.world.entity.EntityType<?> _mpType = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getValue(net.minecraft.resources.Identifier.parse(\"${sp.entityTypeId}\"));")
            sb.appendLine("            if (_mpType != null) {")
            sb.appendLine("                net.fabricmc.fabric.api.biome.v1.BiomeModifications.addSpawn(${sp.biomeSelectorExpr}, _mpType.getCategory(), _mpType, ${sp.weight}, ${sp.minCount}, ${sp.maxCount});")
            sb.appendLine("            }")
            sb.appendLine("        }")
        }
        sb.appendLine("    }")
        sb.appendLine("}")
        return sb.toString()
    }

    private fun generateClientBootstrap(
        bridgePkg: String,
        modId: String,
        mods: List<NeoToFabric2612SdkContext.ModEntrypointSpec>,
        subs: List<NeoToFabric2612SdkContext.SubscriberMethodSpec>,
        needBus: Boolean,
        needClientEvents: Boolean,
        needNetworking: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("package $bridgePkg;")
        sb.appendLine()
        sb.appendLine("import net.fabricmc.api.ClientModInitializer;")
        sb.appendLine()
        sb.appendLine("public final class ModporterFabricClientBootstrap implements ClientModInitializer {")
        sb.appendLine("    @Override")
        sb.appendLine("    public void onInitializeClient() {")
        if (needBus && needsBusOrContainer(mods)) {
            sb.appendLine("        ModporterFabricBus modBus = new ModporterFabricBus();")
            sb.appendLine("        ModporterFabricModContainer modContainer = new ModporterFabricModContainer(\"$modId\", modBus);")
        }
        for (m in mods) {
            sb.appendLine("        ${instantiateModStmt(m)}")
        }
        for (sub in subs) {
            val evSpec = NeoToFabric2612ApiPass.SUPPORTED_EVENTS[sub.eventFqn] ?: continue
            val owner = if (evSpec.isClientOnly) "$bridgePkg.ModporterFabricClientEvents" else "$bridgePkg.ModporterFabricEvents"
            val wrapperFqn = "$owner.${evSpec.wrapperSimpleName}"
            if (evSpec.isClientOnly && sub.isModBusEvent) {
                sb.appendLine("        ModporterFabricClientEvents.addModListener($wrapperFqn.class, ${sub.classFqn}::${sub.methodName});")
            } else if (evSpec.isClientOnly) {
                sb.appendLine("        ModporterFabricClientEvents.EVENT_BUS.addListener($wrapperFqn.class, ${sub.classFqn}::${sub.methodName});")
            } else if (sub.isModBusEvent && needBus) {
                sb.appendLine("        ModporterFabricBus _mpClientBus = new ModporterFabricBus();")
                sb.appendLine("        _mpClientBus.addListener($wrapperFqn.class, ${sub.classFqn}::${sub.methodName});")
                sb.appendLine("        _mpClientBus.dispatchInit();")
            } else {
                sb.appendLine("        ModporterFabricEvents.EVENT_BUS.addListener($wrapperFqn.class, ${sub.classFqn}::${sub.methodName});")
            }
        }
        if (needBus && needsBusOrContainer(mods)) {
            sb.appendLine("        modBus.dispatchInit();")
        }
        if (needClientEvents) {
            sb.appendLine("        ModporterFabricClientEvents.dispatchClientInit();")
        }
        if (needNetworking) {
            sb.appendLine("        ModporterFabricClientEvents.registerPendingClientReceivers();")
        }
        sb.appendLine("    }")
        sb.appendLine("}")
        return sb.toString()
    }

    private fun generateServerBootstrap(
        bridgePkg: String,
        modId: String,
        mods: List<NeoToFabric2612SdkContext.ModEntrypointSpec>,
        subs: List<NeoToFabric2612SdkContext.SubscriberMethodSpec>,
        needBus: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("package $bridgePkg;")
        sb.appendLine()
        sb.appendLine("import net.fabricmc.api.DedicatedServerModInitializer;")
        sb.appendLine()
        sb.appendLine("public final class ModporterFabricServerBootstrap implements DedicatedServerModInitializer {")
        sb.appendLine("    @Override")
        sb.appendLine("    public void onInitializeServer() {")
        if (needBus && needsBusOrContainer(mods)) {
            sb.appendLine("        ModporterFabricBus modBus = new ModporterFabricBus();")
            sb.appendLine("        ModporterFabricModContainer modContainer = new ModporterFabricModContainer(\"$modId\", modBus);")
        }
        for (m in mods) {
            sb.appendLine("        ${instantiateModStmt(m)}")
        }
        for (sub in subs) {
            val evSpec = NeoToFabric2612ApiPass.SUPPORTED_EVENTS[sub.eventFqn] ?: continue
            val wrapperFqn = "$bridgePkg.ModporterFabricEvents.${evSpec.wrapperSimpleName}"
            sb.appendLine("        ModporterFabricEvents.EVENT_BUS.addListener($wrapperFqn.class, ${sub.classFqn}::${sub.methodName});")
        }
        if (needBus && needsBusOrContainer(mods)) {
            sb.appendLine("        modBus.dispatchInit();")
        }
        sb.appendLine("    }")
        sb.appendLine("}")
        return sb.toString()
    }

    private fun generateModContainerBridge(bridgePkg: String, needConfig: Boolean): String {
        val configMethods = if (needConfig) {
            """

    public void registerConfig(ModporterFabricConfig.ModConfig.Type type, ModporterFabricConfig.ModConfigSpec spec) {
        registerConfig(type, spec, this.modId + "-" + type.extension() + ".toml");
    }

    public void registerConfig(ModporterFabricConfig.ModConfig.Type type, ModporterFabricConfig.ModConfigSpec spec, String fileName) {
        ModporterFabricConfig.ModConfig cfg = ModporterFabricConfig.registerAndLoad(this.modId, type, spec, fileName, this.modBus);
        if (cfg != null && this.modBus != null) {
            this.modBus.queueConfigLoaded(cfg);
        }
    }
"""
        } else ""
        return """package $bridgePkg;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

public final class ModporterFabricModContainer {
    private final String modId;
    private final ModporterFabricBus modBus;

    public ModporterFabricModContainer(String modId) {
        this(modId, null);
    }

    public ModporterFabricModContainer(String modId, ModporterFabricBus modBus) {
        this.modId = modId;
        this.modBus = modBus;
    }

    public String getModId() {
        return this.modId;
    }

    public String getNamespace() {
        return this.modId;
    }

    public ModContainer getFabricContainer() {
        return FabricLoader.getInstance().getModContainer(this.modId).orElse(null);
    }$configMethods}
"""
    }

    private fun generateBusBridge(bridgePkg: String, needNetworking: Boolean, needConfig: Boolean): String {
        val netField = if (needNetworking) {
            "    private final List<Consumer<ModporterFabricEvents.RegisterPayloadHandlersEvent>> payloadListeners = new ArrayList<>();\n"
        } else ""
        val netBranch = if (needNetworking) {
            """        } else if (cls == ModporterFabricEvents.RegisterPayloadHandlersEvent.class) {
            payloadListeners.add((Consumer<ModporterFabricEvents.RegisterPayloadHandlersEvent>) listener);
"""
        } else ""
        val netDispatch = if (needNetworking) {
            """
        if (!payloadListeners.isEmpty()) {
            ModporterFabricEvents.RegisterPayloadHandlersEvent ev = new ModporterFabricEvents.RegisterPayloadHandlersEvent();
            for (Consumer<ModporterFabricEvents.RegisterPayloadHandlersEvent> listener : payloadListeners) {
                listener.accept(ev);
            }
        }
"""
        } else ""
        val cfgFields = if (needConfig) {
            """    private final List<ModporterFabricConfig.ModConfig> pendingLoadedConfigs = new ArrayList<>();
    private final List<Consumer<ModporterFabricEvents.ModConfigEvent>> configAnyListeners = new ArrayList<>();
    private final List<Consumer<ModporterFabricEvents.ModConfigLoadingEvent>> configLoadingListeners = new ArrayList<>();
    private final List<Consumer<ModporterFabricEvents.ModConfigReloadingEvent>> configReloadingListeners = new ArrayList<>();
"""
        } else ""
        val cfgBranches = if (needConfig) {
            """        } else if (cls == ModporterFabricEvents.ModConfigEvent.class) {
            configAnyListeners.add((Consumer<ModporterFabricEvents.ModConfigEvent>) listener);
        } else if (cls == ModporterFabricEvents.ModConfigLoadingEvent.class) {
            configLoadingListeners.add((Consumer<ModporterFabricEvents.ModConfigLoadingEvent>) listener);
        } else if (cls == ModporterFabricEvents.ModConfigReloadingEvent.class) {
            configReloadingListeners.add((Consumer<ModporterFabricEvents.ModConfigReloadingEvent>) listener);
"""
        } else ""
        val cfgMethods = if (needConfig) {
            """
    public void queueConfigLoaded(ModporterFabricConfig.ModConfig config) {
        if (dispatched) {
            fireConfigLoading(config);
        } else {
            pendingLoadedConfigs.add(config);
        }
    }

    public void fireConfigLoading(ModporterFabricConfig.ModConfig config) {
        if (configLoadingListeners.isEmpty() && configAnyListeners.isEmpty()) return;
        ModporterFabricEvents.ModConfigLoadingEvent ev = new ModporterFabricEvents.ModConfigLoadingEvent(config);
        for (Consumer<ModporterFabricEvents.ModConfigLoadingEvent> listener : configLoadingListeners) {
            listener.accept(ev);
        }
        for (Consumer<ModporterFabricEvents.ModConfigEvent> listener : configAnyListeners) {
            listener.accept(ev);
        }
    }

    public void fireConfigReloading(ModporterFabricConfig.ModConfig config) {
        if (configReloadingListeners.isEmpty() && configAnyListeners.isEmpty()) return;
        ModporterFabricEvents.ModConfigReloadingEvent ev = new ModporterFabricEvents.ModConfigReloadingEvent(config);
        for (Consumer<ModporterFabricEvents.ModConfigReloadingEvent> listener : configReloadingListeners) {
            listener.accept(ev);
        }
        for (Consumer<ModporterFabricEvents.ModConfigEvent> listener : configAnyListeners) {
            listener.accept(ev);
        }
    }
"""
        } else ""
        val cfgDispatch = if (needConfig) {
            """
        for (ModporterFabricConfig.ModConfig cfg : pendingLoadedConfigs) {
            fireConfigLoading(cfg);
        }
        pendingLoadedConfigs.clear();
"""
        } else ""
        return """package $bridgePkg;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;

public final class ModporterFabricBus {
    private record DeferredEntry(int priority, Runnable action) {}

    private final List<DeferredEntry> deferredRegisters = new ArrayList<>();
    private final List<Consumer<ModporterFabricEvents.RegisterEvent>> registerListeners = new ArrayList<>();
    private final List<Consumer<ModporterFabricEvents.EntityAttributeCreationEvent>> attributeListeners = new ArrayList<>();
    private final List<Consumer<ModporterFabricEvents.RegisterSpawnPlacementsEvent>> spawnPlacementListeners = new ArrayList<>();
    private final List<Consumer<ModporterFabricEvents.BuildCreativeModeTabContentsEvent>> tabListeners = new ArrayList<>();
    private final List<Consumer<ModporterFabricEvents.FMLCommonSetupEvent>> commonSetupListeners = new ArrayList<>();
$netField$cfgFields    private boolean dispatched = false;

    private static int registryOrderPriority(ResourceKey<? extends Registry<?>> key) {
        if (key == null) return 60;
        if (key.equals(Registries.BLOCK)) return 10;
        if (key.equals(Registries.FLUID)) return 15;
        if (key.equals(Registries.SOUND_EVENT)) return 18;
        if (key.equals(Registries.MOB_EFFECT)) return 20;
        if (key.equals(Registries.DATA_COMPONENT_TYPE)) return 22;
        if (key.equals(Registries.ENTITY_TYPE)) return 25;
        if (key.equals(Registries.POTION)) return 28;
        if (key.equals(Registries.ITEM)) return 40;
        if (key.equals(Registries.CREATIVE_MODE_TAB)) return 90;
        return 60;
    }

    public void addDeferredRegister(Runnable action) {
        addDeferredRegister(null, action);
    }

    public void addDeferredRegister(ResourceKey<? extends Registry<?>> registryKey, Runnable action) {
        if (dispatched) {
            action.run();
        } else {
            deferredRegisters.add(new DeferredEntry(registryOrderPriority(registryKey), action));
        }
    }
$cfgMethods
    @SuppressWarnings("unchecked")
    public <E> void addListener(Class<E> cls, Consumer<E> listener) {
        if (cls == ModporterFabricEvents.RegisterEvent.class) {
            registerListeners.add((Consumer<ModporterFabricEvents.RegisterEvent>) listener);
        } else if (cls == ModporterFabricEvents.EntityAttributeCreationEvent.class) {
            attributeListeners.add((Consumer<ModporterFabricEvents.EntityAttributeCreationEvent>) listener);
        } else if (cls == ModporterFabricEvents.RegisterSpawnPlacementsEvent.class) {
            spawnPlacementListeners.add((Consumer<ModporterFabricEvents.RegisterSpawnPlacementsEvent>) listener);
        } else if (cls == ModporterFabricEvents.BuildCreativeModeTabContentsEvent.class) {
            tabListeners.add((Consumer<ModporterFabricEvents.BuildCreativeModeTabContentsEvent>) listener);
        } else if (cls == ModporterFabricEvents.FMLCommonSetupEvent.class) {
            commonSetupListeners.add((Consumer<ModporterFabricEvents.FMLCommonSetupEvent>) listener);
$netBranch$cfgBranches        } else {
            throw new IllegalArgumentException("Unsupported Fabric mod-bus event class: " + cls.getName());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public void dispatchInit() {
        if (dispatched) return;
        dispatched = true;

        deferredRegisters.sort(Comparator.comparingInt(DeferredEntry::priority));
        for (DeferredEntry entry : deferredRegisters) {
            entry.action().run();
        }

        if (!registerListeners.isEmpty()) {
            for (ResourceKey<? extends Registry<?>> key : BuiltInRegistries.REGISTRY.registryKeySet()) {
                Registry<?> reg = BuiltInRegistries.REGISTRY.getValue((ResourceKey) key);
                if (reg == null) continue;
                ModporterFabricEvents.RegisterEvent ev = new ModporterFabricEvents.RegisterEvent(key, reg);
                for (Consumer<ModporterFabricEvents.RegisterEvent> listener : registerListeners) {
                    listener.accept(ev);
                }
            }
        }
$netDispatch
        if (!attributeListeners.isEmpty()) {
            ModporterFabricEvents.EntityAttributeCreationEvent ev = new ModporterFabricEvents.EntityAttributeCreationEvent();
            for (Consumer<ModporterFabricEvents.EntityAttributeCreationEvent> listener : attributeListeners) {
                listener.accept(ev);
            }
        }

        if (!spawnPlacementListeners.isEmpty()) {
            ModporterFabricEvents.RegisterSpawnPlacementsEvent ev = new ModporterFabricEvents.RegisterSpawnPlacementsEvent();
            for (Consumer<ModporterFabricEvents.RegisterSpawnPlacementsEvent> listener : spawnPlacementListeners) {
                listener.accept(ev);
            }
        }

        if (!tabListeners.isEmpty()) {
            CreativeModeTabEvents.MODIFY_OUTPUT_ALL.register((tab, output) -> {
                ResourceKey<net.minecraft.world.item.CreativeModeTab> tabKey = BuiltInRegistries.CREATIVE_MODE_TAB.getResourceKey(tab).orElse(null);
                if (tabKey == null) return;
                ModporterFabricEvents.BuildCreativeModeTabContentsEvent ev =
                    new ModporterFabricEvents.BuildCreativeModeTabContentsEvent(tabKey, tab, output);
                for (Consumer<ModporterFabricEvents.BuildCreativeModeTabContentsEvent> listener : tabListeners) {
                    listener.accept(ev);
                }
            });
        }
$cfgDispatch
        if (!commonSetupListeners.isEmpty()) {
            ModporterFabricEvents.FMLCommonSetupEvent ev = new ModporterFabricEvents.FMLCommonSetupEvent();
            for (Consumer<ModporterFabricEvents.FMLCommonSetupEvent> listener : commonSetupListeners) {
                listener.accept(ev);
            }
            ev.flushWork();
        }
    }
}
"""
    }

    private fun generateRegistryBridge(bridgePkg: String): String = """package $bridgePkg;

import com.mojang.datafixers.util.Either;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;

public final class ModporterFabricRegistry {
    private ModporterFabricRegistry() {}

    public static class DeferredHolder<R, T extends R> implements Holder<R>, Supplier<T> {
        protected final ResourceKey<R> key;
        protected volatile Holder.Reference<R> bound;
        protected volatile T value;

        public DeferredHolder(ResourceKey<R> key) {
            this.key = key;
        }

        @SuppressWarnings("unchecked")
        void bind(Holder.Reference<R> ref, T val) {
            this.bound = ref;
            this.value = val;
        }

        public ResourceKey<R> getKey() {
            return this.key;
        }

        public Identifier getId() {
            return this.key.identifier();
        }

        @Override
        public T get() {
            T v = this.value;
            if (v == null) {
                throw new IllegalStateException("Registry Object not present: " + this.key.identifier());
            }
            return v;
        }

        @Override
        public R value() {
            return get();
        }

        @Override
        public boolean isBound() {
            return this.bound != null;
        }

        @Override
        public boolean areComponentsBound() {
            return this.bound != null && this.bound.areComponentsBound();
        }

        @Override
        public DataComponentMap components() {
            return this.bound != null ? this.bound.components() : DataComponentMap.EMPTY;
        }

        @Override
        public boolean is(Identifier id) {
            return this.key.identifier().equals(id);
        }

        @Override
        public boolean is(ResourceKey<R> other) {
            return this.key.equals(other);
        }

        @Override
        public boolean is(Predicate<ResourceKey<R>> pred) {
            return pred.test(this.key);
        }

        @Override
        public boolean is(TagKey<R> tag) {
            return this.bound != null && this.bound.is(tag);
        }

        @Override
        public boolean is(Holder<R> other) {
            return this.bound != null ? this.bound.is(other) : other.unwrapKey().map(this.key::equals).orElse(false);
        }

        @Override
        public Stream<TagKey<R>> tags() {
            return this.bound != null ? this.bound.tags() : Stream.empty();
        }

        @Override
        public Either<ResourceKey<R>, R> unwrap() {
            return Either.left(this.key);
        }

        @Override
        public Optional<ResourceKey<R>> unwrapKey() {
            return Optional.of(this.key);
        }

        @Override
        public Holder.Kind kind() {
            return Holder.Kind.REFERENCE;
        }

        @Override
        public boolean canSerializeIn(HolderOwner<R> owner) {
            return this.bound == null || this.bound.canSerializeIn(owner);
        }

        @Override
        public String getRegisteredName() {
            return this.key.identifier().toString();
        }
    }

    public static final class DeferredItem<T extends Item> extends DeferredHolder<Item, T> implements ItemLike {
        public DeferredItem(ResourceKey<Item> key) {
            super(key);
        }

        @Override
        public Item asItem() {
            return get();
        }
    }

    public static final class DeferredBlock<T extends Block> extends DeferredHolder<Block, T> implements ItemLike {
        public DeferredBlock(ResourceKey<Block> key) {
            super(key);
        }

        @Override
        public Item asItem() {
            return get().asItem();
        }
    }

    public static class DeferredRegister<T> {
        protected final ResourceKey<? extends Registry<T>> registryKey;
        protected final Registry<T> directRegistry;
        protected final String namespace;
        protected final Map<DeferredHolder<T, ? extends T>, Function<Identifier, ? extends T>> entries = new LinkedHashMap<>();
        private boolean registered = false;

        protected DeferredRegister(ResourceKey<? extends Registry<T>> registryKey, Registry<T> directRegistry, String namespace) {
            this.registryKey = registryKey;
            this.directRegistry = directRegistry;
            this.namespace = namespace;
        }

        public static <T> DeferredRegister<T> create(ResourceKey<? extends Registry<T>> key, String namespace) {
            return new DeferredRegister<>(key, null, namespace);
        }

        public static <T> DeferredRegister<T> create(Registry<T> registry, String namespace) {
            return new DeferredRegister<>(registry.key(), registry, namespace);
        }

        public static Items createItems(String namespace) {
            return new Items(namespace);
        }

        public static Blocks createBlocks(String namespace) {
            return new Blocks(namespace);
        }

        public static DataComponents createDataComponents(ResourceKey<Registry<DataComponentType<?>>> registryKey, String namespace) {
            return new DataComponents(registryKey, namespace);
        }

        public static DataComponents createDataComponents(String namespace) {
            return new DataComponents(Registries.DATA_COMPONENT_TYPE, namespace);
        }

        public static Entities createEntities(String namespace) {
            return new Entities(namespace);
        }

        public String getNamespace() {
            return this.namespace;
        }

        public ResourceKey<? extends Registry<T>> getRegistryKey() {
            return this.registryKey;
        }

        public Collection<DeferredHolder<T, ? extends T>> getEntries() {
            return Collections.unmodifiableSet(this.entries.keySet());
        }

        public <I extends T> DeferredHolder<T, I> register(String name, Supplier<? extends I> sup) {
            return register(name, id -> sup.get());
        }

        public <I extends T> DeferredHolder<T, I> register(String name, Function<Identifier, ? extends I> func) {
            ResourceKey<T> key = ResourceKey.create(this.registryKey, Identifier.fromNamespaceAndPath(this.namespace, name));
            DeferredHolder<T, I> holder = new DeferredHolder<>(key);
            this.entries.put(holder, func);
            return holder;
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        public void register(ModporterFabricBus bus) {
            if (registered) return;
            registered = true;
            bus.addDeferredRegister(this.registryKey, () -> {
                Registry<T> reg = this.directRegistry != null
                    ? this.directRegistry
                    : (Registry<T>) BuiltInRegistries.REGISTRY.getValue((ResourceKey) this.registryKey);
                if (reg == null) {
                    throw new IllegalStateException("Unknown built-in registry for DeferredRegister: " + this.registryKey);
                }
                for (Map.Entry<DeferredHolder<T, ? extends T>, Function<Identifier, ? extends T>> e : this.entries.entrySet()) {
                    DeferredHolder holder = e.getKey();
                    T val = e.getValue().apply(holder.getId());
                    Holder.Reference<T> ref = Registry.registerForHolder(reg, holder.getId(), val);
                    holder.bind(ref, val);
                }
            });
        }

        public static final class Items extends DeferredRegister<Item> {
            private Items(String namespace) {
                super(Registries.ITEM, BuiltInRegistries.ITEM, namespace);
            }

            public <I extends Item> DeferredItem<I> registerItem(String name, Function<Item.Properties, ? extends I> factory) {
                return registerItem(name, factory, UnaryOperator.identity());
            }

            public <I extends Item> DeferredItem<I> registerItem(String name, Function<Item.Properties, ? extends I> factory, UnaryOperator<Item.Properties> propsOp) {
                ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(this.namespace, name));
                DeferredItem<I> holder = new DeferredItem<>(key);
                this.entries.put(holder, id -> factory.apply(propsOp.apply(new Item.Properties().setId(key))));
                return holder;
            }

            public <I extends Item> DeferredItem<I> registerItem(String name, Function<Item.Properties, ? extends I> factory, Item.Properties props) {
                ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(this.namespace, name));
                DeferredItem<I> holder = new DeferredItem<>(key);
                this.entries.put(holder, id -> factory.apply(props.setId(key)));
                return holder;
            }

            public <I extends Item> DeferredItem<I> registerItem(String name, Function<Item.Properties, ? extends I> factory, Supplier<Item.Properties> propsSup) {
                ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(this.namespace, name));
                DeferredItem<I> holder = new DeferredItem<>(key);
                this.entries.put(holder, id -> factory.apply(propsSup.get().setId(key)));
                return holder;
            }

            public DeferredItem<Item> registerSimpleItem(String name) {
                return registerItem(name, Item::new);
            }

            public DeferredItem<Item> registerSimpleItem(String name, Item.Properties props) {
                return registerItem(name, Item::new, props);
            }

            public DeferredItem<Item> registerSimpleItem(String name, UnaryOperator<Item.Properties> propsOp) {
                return registerItem(name, Item::new, propsOp);
            }

            public DeferredItem<Item> registerSimpleItem(String name, Supplier<Item.Properties> propsSup) {
                return registerItem(name, Item::new, propsSup);
            }

            public DeferredItem<BlockItem> registerSimpleBlockItem(String name, Supplier<? extends Block> block) {
                return registerItem(name, props -> new BlockItem(block.get(), props.useBlockDescriptionPrefix()));
            }

            public DeferredItem<BlockItem> registerSimpleBlockItem(String name, Supplier<? extends Block> block, Item.Properties props) {
                return registerItem(name, p -> new BlockItem(block.get(), p.useBlockDescriptionPrefix()), props);
            }

            public DeferredItem<BlockItem> registerSimpleBlockItem(DeferredBlock<?> block) {
                return registerSimpleBlockItem(block.getId().getPath(), block);
            }

            public DeferredItem<BlockItem> registerSimpleBlockItem(DeferredBlock<?> block, Item.Properties props) {
                return registerSimpleBlockItem(block.getId().getPath(), block, props);
            }
        }

        public static final class Blocks extends DeferredRegister<Block> {
            private Blocks(String namespace) {
                super(Registries.BLOCK, BuiltInRegistries.BLOCK, namespace);
            }

            public <B extends Block> DeferredBlock<B> registerBlock(String name, Function<BlockBehaviour.Properties, ? extends B> factory) {
                return registerBlock(name, factory, UnaryOperator.identity());
            }

            public <B extends Block> DeferredBlock<B> registerBlock(String name, Function<BlockBehaviour.Properties, ? extends B> factory, UnaryOperator<BlockBehaviour.Properties> propsOp) {
                ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(this.namespace, name));
                DeferredBlock<B> holder = new DeferredBlock<>(key);
                this.entries.put(holder, id -> factory.apply(propsOp.apply(BlockBehaviour.Properties.of().setId(key))));
                return holder;
            }

            public <B extends Block> DeferredBlock<B> registerBlock(String name, Function<BlockBehaviour.Properties, ? extends B> factory, BlockBehaviour.Properties props) {
                ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(this.namespace, name));
                DeferredBlock<B> holder = new DeferredBlock<>(key);
                this.entries.put(holder, id -> factory.apply(props.setId(key)));
                return holder;
            }

            public <B extends Block> DeferredBlock<B> registerBlock(String name, Function<BlockBehaviour.Properties, ? extends B> factory, Supplier<BlockBehaviour.Properties> propsSup) {
                ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(this.namespace, name));
                DeferredBlock<B> holder = new DeferredBlock<>(key);
                this.entries.put(holder, id -> factory.apply(propsSup.get().setId(key)));
                return holder;
            }

            public DeferredBlock<Block> registerSimpleBlock(String name) {
                return registerBlock(name, Block::new);
            }

            public DeferredBlock<Block> registerSimpleBlock(String name, BlockBehaviour.Properties props) {
                return registerBlock(name, Block::new, props);
            }

            public DeferredBlock<Block> registerSimpleBlock(String name, UnaryOperator<BlockBehaviour.Properties> propsOp) {
                return registerBlock(name, Block::new, propsOp);
            }

            public DeferredBlock<Block> registerSimpleBlock(String name, Supplier<BlockBehaviour.Properties> propsSup) {
                return registerBlock(name, Block::new, propsSup);
            }
        }

        public static final class DataComponents extends DeferredRegister<DataComponentType<?>> {
            private DataComponents(ResourceKey<Registry<DataComponentType<?>>> registryKey, String namespace) {
                super(registryKey, BuiltInRegistries.DATA_COMPONENT_TYPE, namespace);
            }

            public <D> DeferredHolder<DataComponentType<?>, DataComponentType<D>> registerComponentType(
                String name,
                UnaryOperator<DataComponentType.Builder<D>> builderOperator
            ) {
                return register(name, () -> builderOperator.apply(DataComponentType.builder()).build());
            }
        }

        public static final class Entities extends DeferredRegister<EntityType<?>> {
            private Entities(String namespace) {
                super(Registries.ENTITY_TYPE, BuiltInRegistries.ENTITY_TYPE, namespace);
            }

            public <E extends Entity> DeferredHolder<EntityType<?>, EntityType<E>> registerEntityType(
                String name,
                EntityType.EntityFactory<E> factory,
                MobCategory category
            ) {
                return registerEntityType(name, factory, category, UnaryOperator.identity());
            }

            public <E extends Entity> DeferredHolder<EntityType<?>, EntityType<E>> registerEntityType(
                String name,
                EntityType.EntityFactory<E> factory,
                MobCategory category,
                UnaryOperator<EntityType.Builder<E>> builderOperator
            ) {
                return register(name, id -> builderOperator.apply(EntityType.Builder.of(factory, category))
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, id)));
            }
        }
    }
}
"""

    private fun generateNetworkingBridge(bridgePkg: String): String = """package $bridgePkg;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;

public final class ModporterFabricNetworking {
    private ModporterFabricNetworking() {}

    private static volatile MinecraftServer currentServer;
    private static boolean lifecycleRegistered = false;
    private static final List<ClientReceiverEntry<?>> PENDING_CLIENT_RECEIVERS = new ArrayList<>();

    public static void initServerLifecycle() {
        if (lifecycleRegistered) return;
        lifecycleRegistered = true;
        ServerLifecycleEvents.SERVER_STARTING.register(server -> currentServer = server);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            if (currentServer == server) currentServer = null;
        });
    }

    public static List<ClientReceiverEntry<?>> drainClientReceivers() {
        List<ClientReceiverEntry<?>> copy = new ArrayList<>(PENDING_CLIENT_RECEIVERS);
        PENDING_CLIENT_RECEIVERS.clear();
        return copy;
    }

    public record ClientReceiverEntry<T extends CustomPacketPayload>(
        CustomPacketPayload.Type<T> type,
        IPayloadHandler<T> handler
    ) {}

    public interface IPayloadContext {
        Player player();
        CompletableFuture<Void> enqueueWork(Runnable task);
        void reply(CustomPacketPayload payload);
        void disconnect(Component reason);
    }

    @FunctionalInterface
    public interface IPayloadHandler<T extends CustomPacketPayload> {
        void handle(T payload, IPayloadContext context);
    }

    public static IPayloadContext serverContext(ServerPlayNetworking.Context ctx) {
        return new IPayloadContext() {
            @Override
            public Player player() {
                return ctx.player();
            }

            @Override
            public CompletableFuture<Void> enqueueWork(Runnable task) {
                return ctx.server().submit(task);
            }

            @Override
            public void reply(CustomPacketPayload payload) {
                ctx.responseSender().sendPacket(payload);
            }

            @Override
            public void disconnect(Component reason) {
                ctx.responseSender().disconnect(reason);
            }
        };
    }

    public static final class PayloadRegistrar {
        public PayloadRegistrar versioned(String version) {
            return this;
        }

        public PayloadRegistrar optional() {
            return this;
        }

        public <T extends CustomPacketPayload> PayloadRegistrar playToServer(
            CustomPacketPayload.Type<T> type,
            StreamCodec<? super RegistryFriendlyByteBuf, T> codec,
            IPayloadHandler<T> handler
        ) {
            PayloadTypeRegistry.serverboundPlay().register(type, codec);
            ServerPlayNetworking.registerGlobalReceiver(type, (payload, ctx) -> handler.handle(payload, serverContext(ctx)));
            return this;
        }

        public <T extends CustomPacketPayload> PayloadRegistrar playToClient(
            CustomPacketPayload.Type<T> type,
            StreamCodec<? super RegistryFriendlyByteBuf, T> codec,
            IPayloadHandler<T> handler
        ) {
            PayloadTypeRegistry.clientboundPlay().register(type, codec);
            PENDING_CLIENT_RECEIVERS.add(new ClientReceiverEntry<>(type, handler));
            return this;
        }

        public <T extends CustomPacketPayload> PayloadRegistrar playBidirectional(
            CustomPacketPayload.Type<T> type,
            StreamCodec<? super RegistryFriendlyByteBuf, T> codec,
            IPayloadHandler<T> handler
        ) {
            playToServer(type, codec, handler);
            playToClient(type, codec, handler);
            return this;
        }
    }

    public static final class PacketDistributor {
        private PacketDistributor() {}

        public static void sendToPlayer(ServerPlayer player, CustomPacketPayload payload, CustomPacketPayload... more) {
            ServerPlayNetworking.send(player, payload);
            for (CustomPacketPayload extra : more) ServerPlayNetworking.send(player, extra);
        }

        public static void sendToAllPlayers(CustomPacketPayload payload, CustomPacketPayload... more) {
            MinecraftServer server = currentServer;
            if (server == null) return;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                sendToPlayer(player, payload, more);
            }
        }

        public static void sendToPlayersInDimension(ServerLevel level, CustomPacketPayload payload, CustomPacketPayload... more) {
            for (ServerPlayer player : level.players()) {
                sendToPlayer(player, payload, more);
            }
        }

        public static void sendToPlayersNear(
            ServerLevel level,
            ServerPlayer excluded,
            double x,
            double y,
            double z,
            double radius,
            CustomPacketPayload payload,
            CustomPacketPayload... more
        ) {
            double rSq = radius * radius;
            for (ServerPlayer player : level.players()) {
                if (player == excluded) continue;
                if (player.distanceToSqr(x, y, z) <= rSq) {
                    sendToPlayer(player, payload, more);
                }
            }
        }

        public static void sendToPlayersTrackingEntity(Entity entity, CustomPacketPayload payload, CustomPacketPayload... more) {
            for (ServerPlayer player : PlayerLookup.tracking(entity)) {
                sendToPlayer(player, payload, more);
            }
        }

        public static void sendToPlayersTrackingEntityAndSelf(Entity entity, CustomPacketPayload payload, CustomPacketPayload... more) {
            for (ServerPlayer player : PlayerLookup.tracking(entity)) {
                sendToPlayer(player, payload, more);
            }
            if (entity instanceof ServerPlayer self) {
                sendToPlayer(self, payload, more);
            }
        }

        public static void sendToPlayersTrackingChunk(ServerLevel level, ChunkPos pos, CustomPacketPayload payload, CustomPacketPayload... more) {
            for (ServerPlayer player : PlayerLookup.tracking(level, pos)) {
                sendToPlayer(player, payload, more);
            }
        }
    }
}
"""

    private fun generateCommonEventsBridge(bridgePkg: String, needNetworking: Boolean, needConfig: Boolean): String {
        val payloadEventClass = if (needNetworking) {
            """
    public static final class RegisterPayloadHandlersEvent {
        public ModporterFabricNetworking.PayloadRegistrar registrar(String versionOrNamespace) {
            return new ModporterFabricNetworking.PayloadRegistrar();
        }
    }
"""
        } else ""
        val configEventClasses = if (needConfig) {
            """
    public static class ModConfigEvent {
        private final ModporterFabricConfig.ModConfig config;
        public ModConfigEvent(ModporterFabricConfig.ModConfig config) { this.config = config; }
        public ModporterFabricConfig.ModConfig getConfig() { return config; }
    }

    public static final class ModConfigLoadingEvent extends ModConfigEvent {
        public ModConfigLoadingEvent(ModporterFabricConfig.ModConfig config) { super(config); }
    }

    public static final class ModConfigReloadingEvent extends ModConfigEvent {
        public ModConfigReloadingEvent(ModporterFabricConfig.ModConfig config) { super(config); }
    }
"""
        } else ""
        return """package $bridgePkg;

import com.mojang.brigadier.CommandDispatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.fabricmc.api.EnvType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTabOutput;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.SpawnPlacementType;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class ModporterFabricEvents {
    private ModporterFabricEvents() {}

    public static final GameBus EVENT_BUS = new GameBus();
    private static volatile MinecraftServer currentServer;
    private static boolean serverTrackingRegistered = false;

    public static void initServerTracking() {
        if (serverTrackingRegistered) return;
        serverTrackingRegistered = true;
        ServerLifecycleEvents.SERVER_STARTING.register(s -> currentServer = s);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> { if (currentServer == s) currentServer = null; });
    }

    public static MinecraftServer getCurrentServer() {
        return currentServer;
    }

    public static final class FMLCommonSetupEvent {
        private final List<Runnable> work = new ArrayList<>();
        public void enqueueWork(Runnable r) { work.add(r); }
        void flushWork() { for (Runnable r : work) r.run(); }
    }

    public static final class RegisterEvent {
        private final ResourceKey<? extends Registry<?>> registryKey;
        private final Registry<?> registry;
        public RegisterEvent(ResourceKey<? extends Registry<?>> registryKey, Registry<?> registry) {
            this.registryKey = registryKey;
            this.registry = registry;
        }
        public ResourceKey<? extends Registry<?>> getRegistryKey() { return registryKey; }
        @SuppressWarnings("unchecked")
        public <T> void register(ResourceKey<? extends Registry<T>> key, Consumer<RegisterHelper<T>> consumer) {
            if (this.registryKey.equals(key)) {
                Registry<T> reg = (Registry<T>) this.registry;
                consumer.accept((id, value) -> Registry.register(reg, id, value));
            }
        }
        @SuppressWarnings("unchecked")
        public <T> void register(ResourceKey<? extends Registry<T>> key, Identifier id, Supplier<T> sup) {
            if (this.registryKey.equals(key)) {
                Registry<T> reg = (Registry<T>) this.registry;
                Registry.register(reg, id, sup.get());
            }
        }
        @FunctionalInterface
        public interface RegisterHelper<T> {
            void register(Identifier id, T value);
        }
    }

    public static final class BuildCreativeModeTabContentsEvent {
        private final ResourceKey<CreativeModeTab> tabKey;
        private final CreativeModeTab tab;
        private final FabricCreativeModeTabOutput output;
        public BuildCreativeModeTabContentsEvent(ResourceKey<CreativeModeTab> tabKey, CreativeModeTab tab, FabricCreativeModeTabOutput output) {
            this.tabKey = tabKey;
            this.tab = tab;
            this.output = output;
        }
        public ResourceKey<CreativeModeTab> getTabKey() { return tabKey; }
        public CreativeModeTab getTab() { return tab; }
        public void accept(ItemLike item) { output.accept(item); }
        public void accept(ItemLike item, CreativeModeTab.TabVisibility visibility) { output.accept(new ItemStack(item), visibility); }
        public void accept(ItemStack stack) { output.accept(stack); }
        public void accept(ItemStack stack, CreativeModeTab.TabVisibility visibility) { output.accept(stack, visibility); }
        public void insertBefore(ItemStack existingEntry, ItemStack newEntry, CreativeModeTab.TabVisibility visibility) {
            output.insertBefore(existingEntry, List.of(newEntry), visibility);
        }
        public void insertAfter(ItemStack existingEntry, ItemStack newEntry, CreativeModeTab.TabVisibility visibility) {
            output.insertAfter(existingEntry, List.of(newEntry), visibility);
        }
        public void insertBefore(ItemLike existingEntry, ItemStack newEntry, CreativeModeTab.TabVisibility visibility) {
            output.insertBefore(existingEntry, List.of(newEntry), visibility);
        }
        public void insertAfter(ItemLike existingEntry, ItemStack newEntry, CreativeModeTab.TabVisibility visibility) {
            output.insertAfter(existingEntry, List.of(newEntry), visibility);
        }
        public void insertBefore(ItemLike existingEntry, ItemLike newEntry, CreativeModeTab.TabVisibility visibility) {
            output.insertBefore(existingEntry, List.of(new ItemStack(newEntry)), visibility);
        }
        public void insertAfter(ItemLike existingEntry, ItemLike newEntry, CreativeModeTab.TabVisibility visibility) {
            output.insertAfter(existingEntry, List.of(new ItemStack(newEntry)), visibility);
        }
        public void insertFirst(ItemStack newEntry) { output.prepend(newEntry); }
        public void insertFirst(ItemStack newEntry, CreativeModeTab.TabVisibility visibility) { output.prepend(newEntry, visibility); }
        public void insertFirst(ItemLike newEntry) { output.prepend(newEntry); }
        public void insertFirst(ItemLike newEntry, CreativeModeTab.TabVisibility visibility) { output.prepend(newEntry, visibility); }
    }

    public static final class EntityAttributeCreationEvent {
        public void put(EntityType<? extends LivingEntity> type, AttributeSupplier supplier) {
            FabricDefaultAttributeRegistry.register(type, supplier);
        }
    }

    public static final class RegisterSpawnPlacementsEvent {
        public enum Operation { AND, OR, REPLACE }
        public <T extends Mob> void register(
            EntityType<T> type,
            SpawnPlacementType placementType,
            Heightmap.Types heightmap,
            SpawnPlacements.SpawnPredicate<T> predicate,
            Operation operation
        ) {
            SpawnPlacements.register(type, placementType, heightmap, predicate);
        }
    }

    public static final class ServerAboutToStartEvent {
        private final MinecraftServer server;
        public ServerAboutToStartEvent(MinecraftServer server) { this.server = server; }
        public MinecraftServer getServer() { return server; }
    }

    public static final class ServerStartingEvent {
        private final MinecraftServer server;
        public ServerStartingEvent(MinecraftServer server) { this.server = server; }
        public MinecraftServer getServer() { return server; }
    }

    public static final class ServerStartedEvent {
        private final MinecraftServer server;
        public ServerStartedEvent(MinecraftServer server) { this.server = server; }
        public MinecraftServer getServer() { return server; }
    }

    public static final class ServerStoppingEvent {
        private final MinecraftServer server;
        public ServerStoppingEvent(MinecraftServer server) { this.server = server; }
        public MinecraftServer getServer() { return server; }
    }

    public static final class ServerStoppedEvent {
        private final MinecraftServer server;
        public ServerStoppedEvent(MinecraftServer server) { this.server = server; }
        public MinecraftServer getServer() { return server; }
    }

    public static final class ServerTickPreEvent {
        private final MinecraftServer server;
        public ServerTickPreEvent(MinecraftServer server) { this.server = server; }
        public MinecraftServer getServer() { return server; }
    }

    public static final class ServerTickPostEvent {
        private final MinecraftServer server;
        public ServerTickPostEvent(MinecraftServer server) { this.server = server; }
        public MinecraftServer getServer() { return server; }
    }

    public static final class LevelTickPreEvent {
        private final Level level;
        public LevelTickPreEvent(Level level) { this.level = level; }
        public Level getLevel() { return level; }
    }

    public static final class LevelTickPostEvent {
        private final Level level;
        public LevelTickPostEvent(Level level) { this.level = level; }
        public Level getLevel() { return level; }
    }

    public static final class LevelLoadEvent {
        private final ServerLevel level;
        public LevelLoadEvent(ServerLevel level) { this.level = level; }
        public ServerLevel getLevel() { return level; }
    }

    public static final class LevelUnloadEvent {
        private final ServerLevel level;
        public LevelUnloadEvent(ServerLevel level) { this.level = level; }
        public ServerLevel getLevel() { return level; }
    }

    public static final class RegisterCommandsEvent {
        private final CommandDispatcher<CommandSourceStack> dispatcher;
        private final CommandBuildContext buildContext;
        private final Commands.CommandSelection selection;
        public RegisterCommandsEvent(CommandDispatcher<CommandSourceStack> d, CommandBuildContext b, Commands.CommandSelection s) {
            this.dispatcher = d;
            this.buildContext = b;
            this.selection = s;
        }
        public CommandDispatcher<CommandSourceStack> getDispatcher() { return dispatcher; }
        public CommandBuildContext getBuildContext() { return buildContext; }
        public Commands.CommandSelection getCommandSelection() { return selection; }
    }

    public static final class AddServerReloadListenersEvent {
        public void addListener(Identifier id, PreparableReloadListener listener) {
            ResourceLoader.get(PackType.SERVER_DATA).registerReloadListener(id, listener);
        }
    }

    public static final class LootTableLoadEvent {
        private final ResourceKey<LootTable> key;
        private final HolderLookup.Provider registries;
        private LootTable table;
        public LootTableLoadEvent(ResourceKey<LootTable> key, LootTable table, HolderLookup.Provider registries) {
            this.key = key; this.table = table; this.registries = registries;
        }
        public ResourceKey<LootTable> getKey() { return key; }
        public Identifier getName() { return key.identifier(); }
        public HolderLookup.Provider getRegistries() { return registries; }
        public LootTable getTable() { return table; }
        public void setTable(LootTable table) { this.table = table; }
    }

    public static final class LeftClickBlockEvent {
        private final Player player;
        private final Level level;
        private final InteractionHand hand;
        private final BlockPos pos;
        private final Direction face;
        private boolean canceled = false;
        private InteractionResult result = InteractionResult.PASS;
        public LeftClickBlockEvent(Player player, Level level, InteractionHand hand, BlockPos pos, Direction face) {
            this.player = player; this.level = level; this.hand = hand; this.pos = pos; this.face = face;
        }
        public Player getEntity() { return player; }
        public Level getLevel() { return level; }
        public InteractionHand getHand() { return hand; }
        public ItemStack getItemStack() { return player.getItemInHand(hand); }
        public BlockPos getPos() { return pos; }
        public Direction getFace() { return face; }
        public boolean isCanceled() { return canceled; }
        public void setCanceled(boolean c) { this.canceled = c; }
        public InteractionResult getCancellationResult() { return result; }
        public void setCancellationResult(InteractionResult r) { this.result = r; }
    }

    public static final class RightClickBlockEvent {
        private final Player player;
        private final Level level;
        private final InteractionHand hand;
        private final BlockHitResult hitVec;
        private boolean canceled = false;
        private InteractionResult result = InteractionResult.PASS;
        public RightClickBlockEvent(Player player, Level level, InteractionHand hand, BlockHitResult hitVec) {
            this.player = player; this.level = level; this.hand = hand; this.hitVec = hitVec;
        }
        public Player getEntity() { return player; }
        public Level getLevel() { return level; }
        public InteractionHand getHand() { return hand; }
        public ItemStack getItemStack() { return player.getItemInHand(hand); }
        public BlockPos getPos() { return hitVec.getBlockPos(); }
        public Direction getFace() { return hitVec.getDirection(); }
        public BlockHitResult getHitVec() { return hitVec; }
        public boolean isCanceled() { return canceled; }
        public void setCanceled(boolean c) { this.canceled = c; }
        public InteractionResult getCancellationResult() { return result; }
        public void setCancellationResult(InteractionResult r) { this.result = r; }
    }

    public static final class RightClickItemEvent {
        private final Player player;
        private final Level level;
        private final InteractionHand hand;
        private boolean canceled = false;
        private InteractionResult result = InteractionResult.PASS;
        public RightClickItemEvent(Player player, Level level, InteractionHand hand) {
            this.player = player; this.level = level; this.hand = hand;
        }
        public Player getEntity() { return player; }
        public Level getLevel() { return level; }
        public InteractionHand getHand() { return hand; }
        public ItemStack getItemStack() { return player.getItemInHand(hand); }
        public EnvType getSide() { return level.isClientSide() ? EnvType.CLIENT : EnvType.SERVER; }
        public boolean isCanceled() { return canceled; }
        public void setCanceled(boolean c) { this.canceled = c; }
        public InteractionResult getCancellationResult() { return result; }
        public void setCancellationResult(InteractionResult r) { this.result = r; }
    }

    public static final class EntityInteractEvent {
        private final Player player;
        private final Level level;
        private final InteractionHand hand;
        private final Entity target;
        private boolean canceled = false;
        private InteractionResult result = InteractionResult.PASS;
        public EntityInteractEvent(Player player, Level level, InteractionHand hand, Entity target) {
            this.player = player; this.level = level; this.hand = hand; this.target = target;
        }
        public Player getEntity() { return player; }
        public Level getLevel() { return level; }
        public InteractionHand getHand() { return hand; }
        public BlockPos getPos() { return target.blockPosition(); }
        public ItemStack getItemStack() { return player.getItemInHand(hand); }
        public EnvType getSide() { return level.isClientSide() ? EnvType.CLIENT : EnvType.SERVER; }
        public Entity getTarget() { return target; }
        public boolean isCanceled() { return canceled; }
        public void setCanceled(boolean c) { this.canceled = c; }
        public InteractionResult getCancellationResult() { return result; }
        public void setCancellationResult(InteractionResult r) { this.result = r; }
    }

    public static final class EntityInteractSpecificEvent {
        private final Player player;
        private final Level level;
        private final InteractionHand hand;
        private final Entity target;
        private final Vec3 localPos;
        private boolean canceled = false;
        private InteractionResult result = InteractionResult.PASS;
        public EntityInteractSpecificEvent(Player player, Level level, InteractionHand hand, Entity target, Vec3 localPos) {
            this.player = player; this.level = level; this.hand = hand; this.target = target; this.localPos = localPos;
        }
        public Player getEntity() { return player; }
        public Level getLevel() { return level; }
        public InteractionHand getHand() { return hand; }
        public BlockPos getPos() { return target.blockPosition(); }
        public ItemStack getItemStack() { return player.getItemInHand(hand); }
        public EnvType getSide() { return level.isClientSide() ? EnvType.CLIENT : EnvType.SERVER; }
        public Entity getTarget() { return target; }
        public Vec3 getLocalPos() { return localPos; }
        public boolean isCanceled() { return canceled; }
        public void setCanceled(boolean c) { this.canceled = c; }
        public InteractionResult getCancellationResult() { return result; }
        public void setCancellationResult(InteractionResult r) { this.result = r; }
    }

    public static final class BreakBlockEvent {
        private final Level level;
        private final Player player;
        private final BlockPos pos;
        private final BlockState state;
        private boolean canceled = false;
        public BreakBlockEvent(Level level, Player player, BlockPos pos, BlockState state) {
            this.level = level; this.player = player; this.pos = pos; this.state = state;
        }
        public Level getLevel() { return level; }
        public Player getPlayer() { return player; }
        public BlockPos getPos() { return pos; }
        public BlockState getState() { return state; }
        public boolean isCanceled() { return canceled; }
        public void setCanceled(boolean c) { this.canceled = c; }
    }

    public static final class PlayerLoggedInEvent {
        private final Player player;
        public PlayerLoggedInEvent(Player player) { this.player = player; }
        public Player getEntity() { return player; }
    }

    public static final class PlayerLoggedOutEvent {
        private final Player player;
        public PlayerLoggedOutEvent(Player player) { this.player = player; }
        public Player getEntity() { return player; }
    }

    public static final class EntityJoinLevelEvent {
        private final Entity entity;
        private final ServerLevel level;
        public EntityJoinLevelEvent(Entity entity, ServerLevel level) { this.entity = entity; this.level = level; }
        public Entity getEntity() { return entity; }
        public ServerLevel getLevel() { return level; }
    }

    public static final class EntityLeaveLevelEvent {
        private final Entity entity;
        private final ServerLevel level;
        public EntityLeaveLevelEvent(Entity entity, ServerLevel level) { this.entity = entity; this.level = level; }
        public Entity getEntity() { return entity; }
        public ServerLevel getLevel() { return level; }
    }

    public static final class LivingIncomingDamageEvent {
        private final LivingEntity entity;
        private final DamageSource source;
        private final float amount;
        private boolean canceled = false;
        public LivingIncomingDamageEvent(LivingEntity entity, DamageSource source, float amount) {
            this.entity = entity; this.source = source; this.amount = amount;
        }
        public LivingEntity getEntity() { return entity; }
        public DamageSource getSource() { return source; }
        public float getAmount() { return amount; }
        public boolean isCanceled() { return canceled; }
        public void setCanceled(boolean canceled) { this.canceled = canceled; }
    }

    public static final class LivingDamagePostEvent {
        private final LivingEntity entity;
        private final DamageSource source;
        private final float originalDamage;
        private final float newDamage;
        private final boolean blocked;
        public LivingDamagePostEvent(LivingEntity entity, DamageSource source, float originalDamage, float newDamage, boolean blocked) {
            this.entity = entity; this.source = source; this.originalDamage = originalDamage; this.newDamage = newDamage; this.blocked = blocked;
        }
        public LivingEntity getEntity() { return entity; }
        public DamageSource getSource() { return source; }
        public float getOriginalDamage() { return originalDamage; }
        public float getNewDamage() { return newDamage; }
        public float getBlockedDamage() { return blocked ? Math.max(0.0F, originalDamage - newDamage) : 0.0F; }
    }

    public static final class LivingDeathEvent {
        private final LivingEntity entity;
        private final DamageSource source;
        private boolean canceled = false;
        public LivingDeathEvent(LivingEntity entity, DamageSource source) {
            this.entity = entity; this.source = source;
        }
        public LivingEntity getEntity() { return entity; }
        public DamageSource getSource() { return source; }
        public boolean isCanceled() { return canceled; }
        public void setCanceled(boolean canceled) { this.canceled = canceled; }
    }
    public static class TagsUpdatedEvent {
        public enum UpdateCause {
            SERVER_DATA_LOAD,
            CLIENT_PACKET_RECEIVED
        }
        private final RegistryAccess registries;
        private final UpdateCause updateCause;
        public TagsUpdatedEvent(RegistryAccess registries, UpdateCause updateCause) {
            this.registries = registries;
            this.updateCause = updateCause;
        }
        public HolderLookup.Provider getLookupProvider() { return registries; }
        public RegistryAccess getRegistryAccess() { return registries; }
        public UpdateCause getUpdateCause() { return updateCause; }
        public boolean shouldUpdateStaticData() { return updateCause == UpdateCause.SERVER_DATA_LOAD; }
    }

    public static final class TagsUpdatedServerDataLoadEvent extends TagsUpdatedEvent {
        public TagsUpdatedServerDataLoadEvent(RegistryAccess registries) {
            super(registries, UpdateCause.SERVER_DATA_LOAD);
        }
    }
$payloadEventClass$configEventClasses
    public static final class GameBus {
        @SuppressWarnings("unchecked")
        public <E> void addListener(Class<E> cls, Consumer<E> listener) {
            if (cls == ServerAboutToStartEvent.class) {
                Consumer<ServerAboutToStartEvent> l = (Consumer<ServerAboutToStartEvent>) listener;
                ServerLifecycleEvents.SERVER_STARTING.register(s -> l.accept(new ServerAboutToStartEvent(s)));
            } else if (cls == ServerStartingEvent.class) {
                Consumer<ServerStartingEvent> l = (Consumer<ServerStartingEvent>) listener;
                ServerLifecycleEvents.SERVER_STARTING.register(s -> l.accept(new ServerStartingEvent(s)));
            } else if (cls == ServerStartedEvent.class) {
                Consumer<ServerStartedEvent> l = (Consumer<ServerStartedEvent>) listener;
                ServerLifecycleEvents.SERVER_STARTED.register(s -> l.accept(new ServerStartedEvent(s)));
            } else if (cls == ServerStoppingEvent.class) {
                Consumer<ServerStoppingEvent> l = (Consumer<ServerStoppingEvent>) listener;
                ServerLifecycleEvents.SERVER_STOPPING.register(s -> l.accept(new ServerStoppingEvent(s)));
            } else if (cls == ServerStoppedEvent.class) {
                Consumer<ServerStoppedEvent> l = (Consumer<ServerStoppedEvent>) listener;
                ServerLifecycleEvents.SERVER_STOPPED.register(s -> l.accept(new ServerStoppedEvent(s)));
            } else if (cls == ServerTickPreEvent.class) {
                Consumer<ServerTickPreEvent> l = (Consumer<ServerTickPreEvent>) listener;
                ServerTickEvents.START_SERVER_TICK.register(s -> l.accept(new ServerTickPreEvent(s)));
            } else if (cls == ServerTickPostEvent.class) {
                Consumer<ServerTickPostEvent> l = (Consumer<ServerTickPostEvent>) listener;
                ServerTickEvents.END_SERVER_TICK.register(s -> l.accept(new ServerTickPostEvent(s)));
            } else if (cls == LevelTickPreEvent.class) {
                Consumer<LevelTickPreEvent> l = (Consumer<LevelTickPreEvent>) listener;
                ServerTickEvents.START_LEVEL_TICK.register(lvl -> l.accept(new LevelTickPreEvent(lvl)));
            } else if (cls == LevelTickPostEvent.class) {
                Consumer<LevelTickPostEvent> l = (Consumer<LevelTickPostEvent>) listener;
                ServerTickEvents.END_LEVEL_TICK.register(lvl -> l.accept(new LevelTickPostEvent(lvl)));
            } else if (cls == LevelLoadEvent.class) {
                Consumer<LevelLoadEvent> l = (Consumer<LevelLoadEvent>) listener;
                ServerLevelEvents.LOAD.register((s, lvl) -> l.accept(new LevelLoadEvent(lvl)));
            } else if (cls == LevelUnloadEvent.class) {
                Consumer<LevelUnloadEvent> l = (Consumer<LevelUnloadEvent>) listener;
                ServerLevelEvents.UNLOAD.register((s, lvl) -> l.accept(new LevelUnloadEvent(lvl)));
            } else if (cls == RegisterCommandsEvent.class) {
                Consumer<RegisterCommandsEvent> l = (Consumer<RegisterCommandsEvent>) listener;
                CommandRegistrationCallback.EVENT.register((d, b, s) -> l.accept(new RegisterCommandsEvent(d, b, s)));
            } else if (cls == AddServerReloadListenersEvent.class) {
                Consumer<AddServerReloadListenersEvent> l = (Consumer<AddServerReloadListenersEvent>) listener;
                l.accept(new AddServerReloadListenersEvent());
            } else if (cls == TagsUpdatedEvent.class) {
                Consumer<TagsUpdatedEvent> l = (Consumer<TagsUpdatedEvent>) listener;
                CommonLifecycleEvents.TAGS_LOADED.register((registries, client) ->
                    l.accept(new TagsUpdatedEvent(registries, client ? TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED : TagsUpdatedEvent.UpdateCause.SERVER_DATA_LOAD)));
            } else if (cls == TagsUpdatedServerDataLoadEvent.class) {
                Consumer<TagsUpdatedServerDataLoadEvent> l = (Consumer<TagsUpdatedServerDataLoadEvent>) listener;
                CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> {
                    if (!client) l.accept(new TagsUpdatedServerDataLoadEvent(registries));
                });
            } else if (cls == LootTableLoadEvent.class) {
                Consumer<LootTableLoadEvent> l = (Consumer<LootTableLoadEvent>) listener;
                LootTableEvents.REPLACE.register((key, orig, source, regs) -> {
                    LootTableLoadEvent ev = new LootTableLoadEvent(key, orig, regs);
                    l.accept(ev);
                    return ev.getTable() == orig ? null : ev.getTable();
                });
            } else if (cls == LeftClickBlockEvent.class) {
                Consumer<LeftClickBlockEvent> l = (Consumer<LeftClickBlockEvent>) listener;
                AttackBlockCallback.EVENT.register((player, world, hand, pos, dir) -> {
                    LeftClickBlockEvent ev = new LeftClickBlockEvent(player, world, hand, pos, dir);
                    l.accept(ev);
                    if (ev.isCanceled()) return ev.getCancellationResult() == InteractionResult.PASS ? InteractionResult.FAIL : ev.getCancellationResult();
                    return ev.getCancellationResult();
                });
            } else if (cls == RightClickBlockEvent.class) {
                Consumer<RightClickBlockEvent> l = (Consumer<RightClickBlockEvent>) listener;
                UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
                    RightClickBlockEvent ev = new RightClickBlockEvent(player, world, hand, hit);
                    l.accept(ev);
                    if (ev.isCanceled()) return ev.getCancellationResult() == InteractionResult.PASS ? InteractionResult.FAIL : ev.getCancellationResult();
                    return ev.getCancellationResult();
                });
            } else if (cls == RightClickItemEvent.class) {
                Consumer<RightClickItemEvent> l = (Consumer<RightClickItemEvent>) listener;
                UseItemCallback.EVENT.register((player, world, hand) -> {
                    RightClickItemEvent ev = new RightClickItemEvent(player, world, hand);
                    l.accept(ev);
                    if (ev.isCanceled()) return ev.getCancellationResult() == InteractionResult.PASS ? InteractionResult.FAIL : ev.getCancellationResult();
                    return ev.getCancellationResult();
                });
            } else if (cls == EntityInteractEvent.class) {
                Consumer<EntityInteractEvent> l = (Consumer<EntityInteractEvent>) listener;
                UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
                    EntityInteractEvent ev = new EntityInteractEvent(player, world, hand, entity);
                    l.accept(ev);
                    if (ev.isCanceled()) return ev.getCancellationResult() == InteractionResult.PASS ? InteractionResult.FAIL : ev.getCancellationResult();
                    return InteractionResult.PASS;
                });
            } else if (cls == EntityInteractSpecificEvent.class) {
                Consumer<EntityInteractSpecificEvent> l = (Consumer<EntityInteractSpecificEvent>) listener;
                UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
                    if (hitResult == null) return InteractionResult.PASS;
                    Vec3 localPos = hitResult.getLocation().subtract(entity.position());
                    EntityInteractSpecificEvent ev = new EntityInteractSpecificEvent(player, world, hand, entity, localPos);
                    l.accept(ev);
                    if (ev.isCanceled()) return ev.getCancellationResult() == InteractionResult.PASS ? InteractionResult.FAIL : ev.getCancellationResult();
                    return InteractionResult.PASS;
                });
            } else if (cls == BreakBlockEvent.class) {
                Consumer<BreakBlockEvent> l = (Consumer<BreakBlockEvent>) listener;
                PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
                    BreakBlockEvent ev = new BreakBlockEvent(world, player, pos, state);
                    l.accept(ev);
                    return !ev.isCanceled();
                });
            } else if (cls == PlayerLoggedInEvent.class) {
                Consumer<PlayerLoggedInEvent> l = (Consumer<PlayerLoggedInEvent>) listener;
                ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> l.accept(new PlayerLoggedInEvent(handler.getPlayer())));
            } else if (cls == PlayerLoggedOutEvent.class) {
                Consumer<PlayerLoggedOutEvent> l = (Consumer<PlayerLoggedOutEvent>) listener;
                ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> l.accept(new PlayerLoggedOutEvent(handler.getPlayer())));
            } else if (cls == EntityJoinLevelEvent.class) {
                Consumer<EntityJoinLevelEvent> l = (Consumer<EntityJoinLevelEvent>) listener;
                ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> l.accept(new EntityJoinLevelEvent(entity, world)));
            } else if (cls == EntityLeaveLevelEvent.class) {
                Consumer<EntityLeaveLevelEvent> l = (Consumer<EntityLeaveLevelEvent>) listener;
                ServerEntityEvents.ENTITY_UNLOAD.register((entity, world) -> l.accept(new EntityLeaveLevelEvent(entity, world)));
            } else if (cls == LivingIncomingDamageEvent.class) {
                Consumer<LivingIncomingDamageEvent> l = (Consumer<LivingIncomingDamageEvent>) listener;
                ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
                    LivingIncomingDamageEvent ev = new LivingIncomingDamageEvent(entity, source, amount);
                    l.accept(ev);
                    return !ev.isCanceled();
                });
            } else if (cls == LivingDamagePostEvent.class) {
                Consumer<LivingDamagePostEvent> l = (Consumer<LivingDamagePostEvent>) listener;
                ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamageTaken, damageTaken, blocked) ->
                    l.accept(new LivingDamagePostEvent(entity, source, baseDamageTaken, damageTaken, blocked)));
            } else if (cls == LivingDeathEvent.class) {
                Consumer<LivingDeathEvent> l = (Consumer<LivingDeathEvent>) listener;
                ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, damageAmount) -> {
                    LivingDeathEvent ev = new LivingDeathEvent(entity, source);
                    l.accept(ev);
                    return !ev.isCanceled();
                });
            } else {
                throw new IllegalArgumentException("Unsupported Fabric game-bus event class: " + cls.getName());
            }
        }
    }
}
"""
    }

    private fun generateClientEventsBridge(bridgePkg: String, needNetworking: Boolean): String {
        val netImports = if (needNetworking) {
            """import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.entity.player.Player;
"""
        } else ""
        val netBody = if (needNetworking) {
            """
    public static final class ClientPacketDistributor {
        private ClientPacketDistributor() {}

        public static void sendToServer(CustomPacketPayload payload, CustomPacketPayload... more) {
            ClientPlayNetworking.send(payload);
            for (CustomPacketPayload extra : more) ClientPlayNetworking.send(extra);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void registerPendingClientReceivers() {
        for (ModporterFabricNetworking.ClientReceiverEntry<?> raw : ModporterFabricNetworking.drainClientReceivers()) {
            registerSingleClientReceiver((ModporterFabricNetworking.ClientReceiverEntry) raw);
        }
    }

    private static <T extends CustomPacketPayload> void registerSingleClientReceiver(
        ModporterFabricNetworking.ClientReceiverEntry<T> entry
    ) {
        ClientPlayNetworking.registerGlobalReceiver(entry.type(), (payload, ctx) -> {
            ModporterFabricNetworking.IPayloadContext bridged = new ModporterFabricNetworking.IPayloadContext() {
                @Override
                public Player player() {
                    return ctx.player();
                }

                @Override
                public CompletableFuture<Void> enqueueWork(Runnable task) {
                    return ctx.client().submit(task);
                }

                @Override
                public void reply(CustomPacketPayload replyPayload) {
                    ctx.responseSender().sendPacket(replyPayload);
                }

                @Override
                public void disconnect(Component reason) {
                    ctx.responseSender().disconnect(reason);
                }
            };
            entry.handler().handle(payload, bridged);
        });
    }
"""
        } else ""
        return """package $bridgePkg;

import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
${netImports}import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.particle.v1.ParticleProviderRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.BlockColorRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.ModelLayerRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.item.properties.conditional.ConditionalItemModelProperties;
import net.minecraft.client.renderer.item.properties.conditional.ConditionalItemModelProperty;
import net.minecraft.client.renderer.item.properties.numeric.RangeSelectItemModelProperties;
import net.minecraft.client.renderer.item.properties.numeric.RangeSelectItemModelProperty;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.renderer.special.SpecialModelRenderers;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

public final class ModporterFabricClientEvents {
    private ModporterFabricClientEvents() {}

    public static final ClientGameBus EVENT_BUS = new ClientGameBus();
    private static final List<Runnable> CLIENT_INIT_ACTIONS = new ArrayList<>();
    private static boolean clientDispatched = false;

    public static final class FMLClientSetupEvent {
        private final List<Runnable> work = new ArrayList<>();
        public void enqueueWork(Runnable r) { work.add(r); }
        void flushWork() { for (Runnable r : work) r.run(); }
    }

    public static final class RegisterKeyMappingsEvent {
        public void register(KeyMapping mapping) {
            KeyMappingHelper.registerKeyMapping(mapping);
        }
        public void registerCategory(KeyMapping.Category category) {
            KeyMapping.Category.register(category.id());
        }
    }

    public static final class BlockTintSourcesEvent {
        public void register(List<BlockTintSource> sources, Block... blocks) {
            BlockColorRegistry.register(sources, blocks);
        }
    }

    public static final class RegisterParticleProvidersEvent {
        @FunctionalInterface
        public interface SpriteParticleRegistration<T extends ParticleOptions> {
            ParticleProvider<T> create(SpriteSet sprites);
        }

        public <T extends ParticleOptions> void registerSpriteSet(
            ParticleType<T> type,
            SpriteParticleRegistration<T> registration
        ) {
            ParticleProviderRegistry.getInstance().register(type, sprites -> registration.create(sprites));
        }

        public <T extends ParticleOptions> void registerSpecial(
            ParticleType<T> type,
            ParticleProvider<T> provider
        ) {
            ParticleProviderRegistry.getInstance().register(type, provider);
        }
    }

    public static final class RegisterRenderers {
        public <T extends Entity> void registerEntityRenderer(EntityType<? extends T> type, EntityRendererProvider<T> provider) {
            EntityRendererRegistry.register(type, provider);
        }

        public <T extends BlockEntity, S extends BlockEntityRenderState> void registerBlockEntityRenderer(
            BlockEntityType<? extends T> type,
            BlockEntityRendererProvider<T, S> provider
        ) {
            BlockEntityRenderers.register(type, provider);
        }
    }

    public static final class RegisterLayerDefinitions {
        public void registerLayerDefinition(ModelLayerLocation location, Supplier<LayerDefinition> supplier) {
            ModelLayerRegistry.registerModelLayer(location, supplier::get);
        }
    }

    public static final class AddClientReloadListenersEvent {
        public void addListener(Identifier id, PreparableReloadListener listener) {
            ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloadListener(id, listener);
        }
    }

    public static final class RegisterRangeSelectItemModelPropertyEvent {
        public void register(Identifier id, MapCodec<? extends RangeSelectItemModelProperty> codec) {
            RangeSelectItemModelProperties.ID_MAPPER.put(id, codec);
        }
    }

    public static final class RegisterConditionalItemModelPropertyEvent {
        public void register(Identifier id, MapCodec<? extends ConditionalItemModelProperty> codec) {
            ConditionalItemModelProperties.ID_MAPPER.put(id, codec);
        }
    }

    public static final class RegisterSpecialModelRendererEvent {
        public void register(Identifier id, MapCodec<? extends SpecialModelRenderer.Unbaked<?>> codec) {
            SpecialModelRenderers.ID_MAPPER.put(id, codec);
        }
    }

    @FunctionalInterface
    public interface GuiLayer {
        void render(GuiGraphicsExtractor guiGraphics, DeltaTracker deltaTracker);
    }

    public static final class RegisterGuiLayersEvent {
        public void registerAbove(Identifier other, Identifier id, GuiLayer layer) {
            HudElementRegistry.attachElementAfter(other, id, layer::render);
        }

        public void registerBelow(Identifier other, Identifier id, GuiLayer layer) {
            HudElementRegistry.attachElementBefore(other, id, layer::render);
        }

        public void registerAboveAll(Identifier id, GuiLayer layer) {
            HudElementRegistry.addLast(id, layer::render);
        }

        public void registerBelowAll(Identifier id, GuiLayer layer) {
            HudElementRegistry.addFirst(id, layer::render);
        }
    }

    public static final class RegisterMenuScreensEvent {
        public <M extends AbstractContainerMenu, U extends Screen & MenuAccess<M>> void register(
            MenuType<? extends M> type,
            MenuScreens.ScreenConstructor<M, U> factory
        ) {
            MenuScreens.register(type, factory);
        }
    }

    public static final class ClientLoggingInEvent {
        private final MultiPlayerGameMode gameMode;
        private final LocalPlayer player;
        private final Connection connection;
        public ClientLoggingInEvent(MultiPlayerGameMode gameMode, LocalPlayer player, Connection connection) {
            this.gameMode = gameMode; this.player = player; this.connection = connection;
        }
        public MultiPlayerGameMode getMultiPlayerGameMode() { return gameMode; }
        public LocalPlayer getPlayer() { return player; }
        public Connection getConnection() { return connection; }
    }

    public static final class ClientLoggingOutEvent {
        private final MultiPlayerGameMode gameMode;
        private final LocalPlayer player;
        private final Connection connection;
        public ClientLoggingOutEvent(MultiPlayerGameMode gameMode, LocalPlayer player, Connection connection) {
            this.gameMode = gameMode; this.player = player; this.connection = connection;
        }
        public MultiPlayerGameMode getMultiPlayerGameMode() { return gameMode; }
        public LocalPlayer getPlayer() { return player; }
        public Connection getConnection() { return connection; }
    }

    public static final class ClientTickPreEvent {}
    public static final class ClientTickPostEvent {}

    public static final class ItemTooltipEvent {
        private final ItemStack stack;
        private final Item.TooltipContext context;
        private final TooltipFlag flags;
        private final List<Component> tooltip;
        public ItemTooltipEvent(ItemStack stack, Item.TooltipContext context, TooltipFlag flags, List<Component> tooltip) {
            this.stack = stack; this.context = context; this.flags = flags; this.tooltip = tooltip;
        }
        public ItemStack getItemStack() { return stack; }
        public Item.TooltipContext getContext() { return context; }
        public TooltipFlag getFlags() { return flags; }
        public List<Component> getToolTip() { return tooltip; }
    }

    public static final class ScreenInitPostEvent {
        private final Screen screen;
        public ScreenInitPostEvent(Screen screen) { this.screen = screen; }
        public Screen getScreen() { return screen; }
        public void addListener(AbstractWidget widget) { Screens.getWidgets(screen).add(widget); }
    }

    public static final class ScreenKeyPressedPreEvent {
        private final Screen screen;
        private final KeyEvent keyEvent;
        private boolean canceled = false;
        public ScreenKeyPressedPreEvent(Screen screen, KeyEvent keyEvent) {
            this.screen = screen; this.keyEvent = keyEvent;
        }
        public Screen getScreen() { return screen; }
        public KeyEvent getKeyEvent() { return keyEvent; }
        public int getKeyCode() { return keyEvent.key(); }
        public boolean isCanceled() { return canceled; }
        public void setCanceled(boolean canceled) { this.canceled = canceled; }
    }

    public static final class ScreenRenderPostEvent {
        private final Screen screen;
        private final GuiGraphicsExtractor guiGraphics;
        private final int mouseX;
        private final int mouseY;
        private final float partialTick;
        public ScreenRenderPostEvent(Screen screen, GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) {
            this.screen = screen; this.guiGraphics = guiGraphics; this.mouseX = mouseX; this.mouseY = mouseY; this.partialTick = partialTick;
        }
        public Screen getScreen() { return screen; }
        public GuiGraphicsExtractor getGuiGraphics() { return guiGraphics; }
        public int getMouseX() { return mouseX; }
        public int getMouseY() { return mouseY; }
        public float getPartialTick() { return partialTick; }
    }
$netBody
    private static void queueOrRun(Runnable r) {
        if (clientDispatched) r.run(); else CLIENT_INIT_ACTIONS.add(r);
    }

    @SuppressWarnings("unchecked")
    public static <E> void addModListener(Class<E> cls, Consumer<E> listener) {
        if (cls == FMLClientSetupEvent.class) {
            Consumer<FMLClientSetupEvent> l = (Consumer<FMLClientSetupEvent>) listener;
            queueOrRun(() -> { FMLClientSetupEvent ev = new FMLClientSetupEvent(); l.accept(ev); ev.flushWork(); });
        } else if (cls == RegisterKeyMappingsEvent.class) {
            Consumer<RegisterKeyMappingsEvent> l = (Consumer<RegisterKeyMappingsEvent>) listener;
            queueOrRun(() -> l.accept(new RegisterKeyMappingsEvent()));
        } else if (cls == BlockTintSourcesEvent.class) {
            Consumer<BlockTintSourcesEvent> l = (Consumer<BlockTintSourcesEvent>) listener;
            queueOrRun(() -> l.accept(new BlockTintSourcesEvent()));
        } else if (cls == RegisterParticleProvidersEvent.class) {
            Consumer<RegisterParticleProvidersEvent> l = (Consumer<RegisterParticleProvidersEvent>) listener;
            queueOrRun(() -> l.accept(new RegisterParticleProvidersEvent()));
        } else if (cls == RegisterRenderers.class) {
            Consumer<RegisterRenderers> l = (Consumer<RegisterRenderers>) listener;
            queueOrRun(() -> l.accept(new RegisterRenderers()));
        } else if (cls == RegisterLayerDefinitions.class) {
            Consumer<RegisterLayerDefinitions> l = (Consumer<RegisterLayerDefinitions>) listener;
            queueOrRun(() -> l.accept(new RegisterLayerDefinitions()));
        } else if (cls == AddClientReloadListenersEvent.class) {
            Consumer<AddClientReloadListenersEvent> l = (Consumer<AddClientReloadListenersEvent>) listener;
            queueOrRun(() -> l.accept(new AddClientReloadListenersEvent()));
        } else if (cls == RegisterRangeSelectItemModelPropertyEvent.class) {
            Consumer<RegisterRangeSelectItemModelPropertyEvent> l = (Consumer<RegisterRangeSelectItemModelPropertyEvent>) listener;
            queueOrRun(() -> l.accept(new RegisterRangeSelectItemModelPropertyEvent()));
        } else if (cls == RegisterConditionalItemModelPropertyEvent.class) {
            Consumer<RegisterConditionalItemModelPropertyEvent> l = (Consumer<RegisterConditionalItemModelPropertyEvent>) listener;
            queueOrRun(() -> l.accept(new RegisterConditionalItemModelPropertyEvent()));
        } else if (cls == RegisterSpecialModelRendererEvent.class) {
            Consumer<RegisterSpecialModelRendererEvent> l = (Consumer<RegisterSpecialModelRendererEvent>) listener;
            queueOrRun(() -> l.accept(new RegisterSpecialModelRendererEvent()));
        } else if (cls == RegisterGuiLayersEvent.class) {
            Consumer<RegisterGuiLayersEvent> l = (Consumer<RegisterGuiLayersEvent>) listener;
            queueOrRun(() -> l.accept(new RegisterGuiLayersEvent()));
        } else if (cls == RegisterMenuScreensEvent.class) {
            Consumer<RegisterMenuScreensEvent> l = (Consumer<RegisterMenuScreensEvent>) listener;
            queueOrRun(() -> l.accept(new RegisterMenuScreensEvent()));
        } else {
            throw new IllegalArgumentException("Unsupported Fabric client mod-bus event class: " + cls.getName());
        }
    }

    public static void dispatchClientInit() {
        if (clientDispatched) return;
        clientDispatched = true;
        for (Runnable r : CLIENT_INIT_ACTIONS) r.run();
    }

    public static final class ClientGameBus {
        @SuppressWarnings("unchecked")
        public <E> void addListener(Class<E> cls, Consumer<E> listener) {
            if (cls == ClientTickPreEvent.class) {
                Consumer<ClientTickPreEvent> l = (Consumer<ClientTickPreEvent>) listener;
                ClientTickEvents.START_CLIENT_TICK.register(c -> l.accept(new ClientTickPreEvent()));
            } else if (cls == ClientTickPostEvent.class) {
                Consumer<ClientTickPostEvent> l = (Consumer<ClientTickPostEvent>) listener;
                ClientTickEvents.END_CLIENT_TICK.register(c -> l.accept(new ClientTickPostEvent()));
            } else if (cls == ItemTooltipEvent.class) {
                Consumer<ItemTooltipEvent> l = (Consumer<ItemTooltipEvent>) listener;
                ItemTooltipCallback.EVENT.register((stack, ctx, type, lines) -> l.accept(new ItemTooltipEvent(stack, ctx, type, lines)));
            } else if (cls == ScreenInitPostEvent.class) {
                Consumer<ScreenInitPostEvent> l = (Consumer<ScreenInitPostEvent>) listener;
                ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> l.accept(new ScreenInitPostEvent(screen)));
            } else if (cls == ScreenKeyPressedPreEvent.class) {
                Consumer<ScreenKeyPressedPreEvent> l = (Consumer<ScreenKeyPressedPreEvent>) listener;
                ScreenEvents.AFTER_INIT.register((client, screen, w, h) ->
                    ScreenKeyboardEvents.allowKeyPress(screen).register((s, keyEvent) -> {
                        ScreenKeyPressedPreEvent ev = new ScreenKeyPressedPreEvent(s, keyEvent);
                        l.accept(ev);
                        return !ev.isCanceled();
                    }));
            } else if (cls == ScreenRenderPostEvent.class) {
                Consumer<ScreenRenderPostEvent> l = (Consumer<ScreenRenderPostEvent>) listener;
                ScreenEvents.AFTER_INIT.register((client, screen, w, h) ->
                    ScreenEvents.afterExtract(screen).register((s, graphics, mouseX, mouseY, partialTick) ->
                        l.accept(new ScreenRenderPostEvent(s, graphics, mouseX, mouseY, partialTick))));
            } else if (cls == ClientLoggingInEvent.class) {
                Consumer<ClientLoggingInEvent> l = (Consumer<ClientLoggingInEvent>) listener;
                ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
                    l.accept(new ClientLoggingInEvent(client.gameMode, client.player, handler.getConnection())));
            } else if (cls == ClientLoggingOutEvent.class) {
                Consumer<ClientLoggingOutEvent> l = (Consumer<ClientLoggingOutEvent>) listener;
                ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
                    l.accept(new ClientLoggingOutEvent(client.gameMode, client.player, handler.getConnection())));
            } else {
                throw new IllegalArgumentException("Unsupported Fabric client game-bus event class: " + cls.getName());
            }
        }
    }
}
"""
    }

    private fun generateEnumArgumentBridge(bridgePkg: String): String = """package $bridgePkg;

import com.google.gson.JsonObject;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.Dynamic2CommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.command.v2.ArgumentTypeRegistry;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.synchronization.ArgumentTypeInfo;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

public final class ModporterFabricEnumArgument<T extends Enum<T>> implements ArgumentType<T> {
    private static final Dynamic2CommandExceptionType INVALID_ENUM = new Dynamic2CommandExceptionType(
        (found, constants) -> Component.literal("Invalid enum value '" + found + "'; expected one of " + constants)
    );
    private static boolean registered = false;

    private final Class<T> enumClass;

    private ModporterFabricEnumArgument(Class<T> enumClass) {
        this.enumClass = enumClass;
    }

    public static <R extends Enum<R>> ModporterFabricEnumArgument<R> enumArgument(Class<R> enumClass) {
        return new ModporterFabricEnumArgument<>(enumClass);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void register(String modId) {
        if (registered) return;
        registered = true;
        Class<? extends ModporterFabricEnumArgument<?>> cls = (Class) ModporterFabricEnumArgument.class;
        ArgumentTypeRegistry.registerArgumentType(
            Identifier.fromNamespaceAndPath(modId, "enum_argument"),
            cls,
            new Info()
        );
    }

    @Override
    public T parse(StringReader reader) throws CommandSyntaxException {
        String name = reader.readUnquotedString();
        T[] constants = enumClass.getEnumConstants();
        for (T constant : constants) {
            if (constant.name().equals(name)) {
                return constant;
            }
        }
        for (T constant : constants) {
            if (constant.name().equalsIgnoreCase(name)) {
                return constant;
            }
        }
        throw INVALID_ENUM.createWithContext(
            reader,
            name,
            Arrays.stream(constants).map(Enum::name).collect(Collectors.joining(", "))
        );
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder) {
        return SharedSuggestionProvider.suggest(
            Stream.of(enumClass.getEnumConstants()).map(e -> e.name().toLowerCase(Locale.ROOT)),
            builder
        );
    }

    @Override
    public Collection<String> getExamples() {
        return Stream.of(enumClass.getEnumConstants()).map(Enum::name).limit(2).collect(Collectors.toList());
    }

    public static final class Info implements ArgumentTypeInfo<ModporterFabricEnumArgument<?>, Info.Template> {
        @Override
        public void serializeToNetwork(Template template, FriendlyByteBuf buffer) {
            buffer.writeUtf(template.enumClass.getName());
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public Template deserializeFromNetwork(FriendlyByteBuf buffer) {
            String className = buffer.readUtf();
            try {
                Class<?> raw = Class.forName(className);
                if (!raw.isEnum()) {
                    throw new IllegalArgumentException("Not an enum class: " + className);
                }
                return new Template((Class) raw);
            } catch (ClassNotFoundException e) {
                throw new IllegalArgumentException("Unknown enum class: " + className, e);
            }
        }

        @Override
        public void serializeToJson(Template template, JsonObject json) {
            json.addProperty("enum", template.enumClass.getName());
        }

        @Override
        public Template unpack(ModporterFabricEnumArgument<?> argument) {
            return new Template(argument.enumClass);
        }

        public final class Template implements ArgumentTypeInfo.Template<ModporterFabricEnumArgument<?>> {
            final Class<? extends Enum<?>> enumClass;

            Template(Class<? extends Enum<?>> enumClass) {
                this.enumClass = enumClass;
            }

            @Override
            @SuppressWarnings({"unchecked", "rawtypes"})
            public ModporterFabricEnumArgument<?> instantiate(CommandBuildContext context) {
                return new ModporterFabricEnumArgument(enumClass);
            }

            @Override
            public ArgumentTypeInfo<ModporterFabricEnumArgument<?>, ?> type() {
                return Info.this;
            }
        }
    }
}
"""

    private fun generateConfigBridge(bridgePkg: String): String = """package $bridgePkg;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModporterFabricConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("modporter-fabric-config");

    private ModporterFabricConfig() {}

    public static final class ModConfig {
        public enum Type {
            COMMON("common"),
            CLIENT("client"),
            SERVER("server"),
            STARTUP("startup");

            private final String ext;

            Type(String ext) {
                this.ext = ext;
            }

            public String extension() {
                return this.ext;
            }
        }

        private final String modId;
        private final Type type;
        private final ModConfigSpec spec;
        private final String fileName;
        private final Path fullPath;

        ModConfig(String modId, Type type, ModConfigSpec spec, String fileName, Path fullPath) {
            this.modId = modId;
            this.type = type;
            this.spec = spec;
            this.fileName = fileName;
            this.fullPath = fullPath;
        }

        public String getModId() { return modId; }
        public Type getType() { return type; }
        public ModConfigSpec getSpec() { return spec; }
        public String getFileName() { return fileName; }
        public Path getFullPath() { return fullPath; }
    }

    static ModConfig registerAndLoad(
        String modId,
        ModConfig.Type type,
        ModConfigSpec spec,
        String fileName,
        ModporterFabricBus modBus
    ) {
        if (type == ModConfig.Type.CLIENT && FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT) {
            return null;
        }
        Path fullPath = FabricLoader.getInstance().getConfigDir().resolve(fileName);
        ModConfig cfg = new ModConfig(modId, type, spec, fileName, fullPath);
        spec.bindAndLoad(cfg, modBus);
        return cfg;
    }

    public static final class ModConfigSpec {
        private final List<ConfigValue<?>> entries;
        private final Map<List<String>, ConfigValue<?>> byPath;
        private final Map<List<String>, List<String>> sectionComments;
        private volatile ModConfig modConfig;
        private volatile ModporterFabricBus modBus;
        private volatile boolean loaded = false;

        ModConfigSpec(
            List<ConfigValue<?>> entries,
            Map<List<String>, List<String>> sectionComments
        ) {
            this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
            Map<List<String>, ConfigValue<?>> map = new LinkedHashMap<>();
            for (ConfigValue<?> entry : entries) {
                entry.attachSpec(this);
                map.put(entry.path, entry);
            }
            this.byPath = Collections.unmodifiableMap(map);
            this.sectionComments = Collections.unmodifiableMap(new LinkedHashMap<>(sectionComments));
        }

        public ConfigValue<?> getEntry(List<String> path) {
            return this.byPath.get(path);
        }

        public boolean isLoaded() {
            return this.loaded;
        }

        public boolean isCorrecting() {
            return false;
        }

        public ModConfig getModConfig() {
            return this.modConfig;
        }

        public void afterReload() {}

        synchronized void bindAndLoad(ModConfig cfg, ModporterFabricBus bus) {
            this.modConfig = cfg;
            this.modBus = bus;
            boolean dirty = false;
            Path path = cfg.getFullPath();
            if (Files.isRegularFile(path)) {
                try {
                    String text = Files.readString(path, StandardCharsets.UTF_8);
                    Map<List<String>, Object> parsed = parseToml(text);
                    for (ConfigValue<?> entry : entries) {
                        if (parsed.containsKey(entry.path)) {
                            if (!entry.applyParsedValue(parsed.get(entry.path))) {
                                entry.resetToDefault();
                                dirty = true;
                            }
                        } else {
                            entry.resetToDefault();
                            dirty = true;
                        }
                    }
                } catch (Exception e) {
                    LOGGER.warn("Could not read TOML config '{}'; regenerating defaults: {}", path, e.toString());
                    for (ConfigValue<?> entry : entries) {
                        entry.resetToDefault();
                    }
                    dirty = true;
                }
            } else {
                for (ConfigValue<?> entry : entries) {
                    entry.resetToDefault();
                }
                dirty = true;
            }
            this.loaded = true;
            if (dirty) {
                writeToml(path);
            }
        }

        public synchronized void save() {
            ModConfig cfg = this.modConfig;
            if (cfg == null) return;
            writeToml(cfg.getFullPath());
            ModporterFabricBus bus = this.modBus;
            if (bus != null) {
                bus.fireConfigReloading(cfg);
            }
        }

        private void writeToml(Path path) {
            try {
                Path parent = path.getParent();
                if (parent != null) Files.createDirectories(parent);
                String content = serializeToml();
                Path tmp = path.resolveSibling(path.getFileName().toString() + ".tmp");
                Files.writeString(tmp, content, StandardCharsets.UTF_8);
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                LOGGER.warn("Could not write TOML config '{}': {}", path, e.toString());
            }
        }

        private String serializeToml() {
            Map<List<String>, List<ConfigValue<?>>> grouped = new LinkedHashMap<>();
            for (ConfigValue<?> entry : entries) {
                List<String> table = entry.path.size() > 1
                    ? entry.path.subList(0, entry.path.size() - 1)
                    : Collections.emptyList();
                grouped.computeIfAbsent(table, k -> new ArrayList<>()).add(entry);
            }
            StringBuilder sb = new StringBuilder();
            boolean firstSection = true;
            for (Map.Entry<List<String>, List<ConfigValue<?>>> sec : grouped.entrySet()) {
                List<String> table = sec.getKey();
                if (!firstSection) sb.append('\n');
                firstSection = false;
                if (!table.isEmpty()) {
                    List<String> sComments = sectionComments.get(table);
                    if (sComments != null) {
                        appendComments(sb, sComments);
                    }
                    sb.append('[');
                    for (int i = 0; i < table.size(); i++) {
                        if (i > 0) sb.append('.');
                        sb.append(formatTomlKey(table.get(i)));
                    }
                    sb.append("]\n");
                }
                for (ConfigValue<?> entry : sec.getValue()) {
                    if (!entry.comments.isEmpty()) {
                        appendComments(sb, entry.comments);
                    }
                    String key = entry.path.get(entry.path.size() - 1);
                    sb.append(formatTomlKey(key)).append(" = ").append(formatTomlValue(entry.getRawValue())).append('\n');
                }
            }
            return sb.toString();
        }

        private static void appendComments(StringBuilder sb, List<String> comments) {
            for (String raw : comments) {
                if (raw == null) continue;
                for (String line : raw.split("\\r?\\n", -1)) {
                    sb.append("# ").append(line).append('\n');
                }
            }
        }

        private static String formatTomlKey(String key) {
            if (key.matches("[A-Za-z0-9_-]+")) return key;
            return formatTomlString(key);
        }

        private static String formatTomlString(String s) {
            StringBuilder out = new StringBuilder(s.length() + 2);
            out.append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '\\' -> out.append("\\\\");
                    case '"' -> out.append("\\\"");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    default -> out.append(c);
                }
            }
            out.append('"');
            return out.toString();
        }

        private static String formatTomlValue(Object val) {
            if (val instanceof Boolean b) return b ? "true" : "false";
            if (val instanceof Integer || val instanceof Long) return val.toString();
            if (val instanceof Double d) return Double.isFinite(d) ? Double.toString(d) : "0.0";
            if (val instanceof Float f) return Float.isFinite(f) ? Float.toString(f) : "0.0";
            if (val instanceof Enum<?> e) return formatTomlString(e.name());
            if (val instanceof String s) return formatTomlString(s);
            if (val instanceof List<?> list) {
                StringBuilder out = new StringBuilder("[");
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) out.append(", ");
                    out.append(formatTomlValue(list.get(i)));
                }
                out.append(']');
                return out.toString();
            }
            return formatTomlString(String.valueOf(val));
        }

        private static Map<List<String>, Object> parseToml(String text) {
            Map<List<String>, Object> result = new LinkedHashMap<>();
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            String[] lines = text.split("\\r?\\n");
            List<String> currentTable = Collections.emptyList();
            String pendingKey = null;
            StringBuilder pendingVal = null;
            int bracketDepth = 0;

            for (String rawLine : lines) {
                String line = stripTomlComment(rawLine).trim();
                if (line.isEmpty()) continue;

                if (pendingKey != null) {
                    pendingVal.append(' ').append(line);
                    bracketDepth += countBracketsOutsideStrings(line);
                    if (bracketDepth <= 0) {
                        List<String> fullPath = new ArrayList<>(currentTable);
                        fullPath.addAll(splitTomlKeyPath(pendingKey));
                        result.put(fullPath, parseTomlValue(pendingVal.toString().trim()));
                        pendingKey = null;
                        pendingVal = null;
                        bracketDepth = 0;
                    }
                    continue;
                }

                if (line.startsWith("[") && line.endsWith("]") && !line.startsWith("[[")) {
                    String inner = line.substring(1, line.length() - 1).trim();
                    currentTable = splitTomlKeyPath(inner);
                    continue;
                }

                int eq = findUnquotedChar(line, '=');
                if (eq <= 0) continue;
                String keyPart = line.substring(0, eq).trim();
                String valPart = line.substring(eq + 1).trim();
                int delta = countBracketsOutsideStrings(valPart);
                if (delta > 0) {
                    pendingKey = keyPart;
                    pendingVal = new StringBuilder(valPart);
                    bracketDepth = delta;
                } else {
                    List<String> fullPath = new ArrayList<>(currentTable);
                    fullPath.addAll(splitTomlKeyPath(keyPart));
                    result.put(fullPath, parseTomlValue(valPart));
                }
            }
            return result;
        }

        private static String stripTomlComment(String line) {
            boolean inDouble = false;
            boolean inSingle = false;
            boolean escape = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (escape) { escape = false; continue; }
                if (inDouble) {
                    if (c == '\\') escape = true;
                    else if (c == '"') inDouble = false;
                } else if (inSingle) {
                    if (c == '\'') inSingle = false;
                } else {
                    if (c == '"') inDouble = true;
                    else if (c == '\'') inSingle = true;
                    else if (c == '#') return line.substring(0, i);
                }
            }
            return line;
        }

        private static int findUnquotedChar(String s, char target) {
            boolean inDouble = false;
            boolean inSingle = false;
            boolean escape = false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (escape) { escape = false; continue; }
                if (inDouble) {
                    if (c == '\\') escape = true;
                    else if (c == '"') inDouble = false;
                } else if (inSingle) {
                    if (c == '\'') inSingle = false;
                } else {
                    if (c == '"') inDouble = true;
                    else if (c == '\'') inSingle = true;
                    else if (c == target) return i;
                }
            }
            return -1;
        }

        private static int countBracketsOutsideStrings(String s) {
            int depth = 0;
            boolean inDouble = false;
            boolean inSingle = false;
            boolean escape = false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (escape) { escape = false; continue; }
                if (inDouble) {
                    if (c == '\\') escape = true;
                    else if (c == '"') inDouble = false;
                } else if (inSingle) {
                    if (c == '\'') inSingle = false;
                } else {
                    if (c == '"') inDouble = true;
                    else if (c == '\'') inSingle = true;
                    else if (c == '[') depth++;
                    else if (c == ']') depth--;
                }
            }
            return depth;
        }

        private static List<String> splitTomlKeyPath(String raw) {
            List<String> parts = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            boolean inDouble = false;
            boolean inSingle = false;
            boolean escape = false;
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (escape) { cur.append(c); escape = false; continue; }
                if (inDouble) {
                    if (c == '\\') escape = true;
                    else if (c == '"') inDouble = false;
                    else cur.append(c);
                } else if (inSingle) {
                    if (c == '\'') inSingle = false;
                    else cur.append(c);
                } else {
                    if (c == '"') inDouble = true;
                    else if (c == '\'') inSingle = true;
                    else if (c == '.') {
                        String p = cur.toString().trim();
                        if (!p.isEmpty()) parts.add(p);
                        cur.setLength(0);
                    } else {
                        cur.append(c);
                    }
                }
            }
            String tail = cur.toString().trim();
            if (!tail.isEmpty()) parts.add(tail);
            return parts;
        }

        private static Object parseTomlValue(String raw) {
            if (raw.isEmpty()) return "";
            if (raw.equals("true")) return Boolean.TRUE;
            if (raw.equals("false")) return Boolean.FALSE;
            if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                return unescapeDoubleQuoted(raw.substring(1, raw.length() - 1));
            }
            if (raw.length() >= 2 && raw.startsWith("'") && raw.endsWith("'")) {
                return raw.substring(1, raw.length() - 1);
            }
            if (raw.startsWith("[") && raw.endsWith("]")) {
                String inner = raw.substring(1, raw.length() - 1).trim();
                List<Object> list = new ArrayList<>();
                if (inner.isEmpty()) return list;
                for (String elem : splitTomlArray(inner)) {
                    String t = elem.trim();
                    if (!t.isEmpty()) list.add(parseTomlValue(t));
                }
                return list;
            }
            String num = raw.replace("_", "");
            if (num.matches("[+-]?[0-9]+")) {
                try {
                    long lv = Long.parseLong(num);
                    if (lv >= Integer.MIN_VALUE && lv <= Integer.MAX_VALUE) return (int) lv;
                    return lv;
                } catch (NumberFormatException ignored) {}
            }
            try {
                double dv = Double.parseDouble(num);
                if (Double.isFinite(dv)) return dv;
            } catch (NumberFormatException ignored) {}
            return raw;
        }

        private static List<String> splitTomlArray(String inner) {
            List<String> out = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            boolean inDouble = false;
            boolean inSingle = false;
            boolean escape = false;
            int nested = 0;
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (escape) { cur.append(c); escape = false; continue; }
                if (inDouble) {
                    cur.append(c);
                    if (c == '\\') escape = true;
                    else if (c == '"') inDouble = false;
                } else if (inSingle) {
                    cur.append(c);
                    if (c == '\'') inSingle = false;
                } else {
                    if (c == '"') { inDouble = true; cur.append(c); }
                    else if (c == '\'') { inSingle = true; cur.append(c); }
                    else if (c == '[') { nested++; cur.append(c); }
                    else if (c == ']') { nested--; cur.append(c); }
                    else if (c == ',' && nested == 0) {
                        out.add(cur.toString());
                        cur.setLength(0);
                    } else {
                        cur.append(c);
                    }
                }
            }
            if (cur.length() > 0) out.add(cur.toString());
            return out;
        }

        private static String unescapeDoubleQuoted(String s) {
            StringBuilder out = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length()) {
                    char n = s.charAt(++i);
                    switch (n) {
                        case '\\' -> out.append('\\');
                        case '"' -> out.append('"');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        default -> out.append(n);
                    }
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }

        public static class ConfigValue<T> implements Supplier<T> {
            final List<String> path;
            final Supplier<T> defaultSupplier;
            final Predicate<Object> validator;
            final List<String> comments;
            final boolean isList;
            final boolean allowEmptyList;
            final Predicate<Object> listElementValidator;
            volatile T value;
            volatile ModConfigSpec spec;

            ConfigValue(
                List<String> path,
                Supplier<T> defaultSupplier,
                Predicate<Object> validator,
                List<String> comments,
                boolean isList,
                boolean allowEmptyList,
                Predicate<Object> listElementValidator
            ) {
                this.path = Collections.unmodifiableList(new ArrayList<>(path));
                this.defaultSupplier = defaultSupplier;
                this.validator = validator;
                this.comments = Collections.unmodifiableList(new ArrayList<>(comments));
                this.isList = isList;
                this.allowEmptyList = allowEmptyList;
                this.listElementValidator = listElementValidator;
                this.value = copyIfList(defaultSupplier.get());
            }

            void attachSpec(ModConfigSpec spec) {
                this.spec = spec;
            }

            @SuppressWarnings("unchecked")
            private static <V> V copyIfList(V v) {
                if (v instanceof List<?> l) {
                    return (V) Collections.unmodifiableList(new ArrayList<>(l));
                }
                return v;
            }

            void resetToDefault() {
                this.value = copyIfList(defaultSupplier.get());
            }

            Object getRawValue() {
                return this.value;
            }

            @SuppressWarnings("unchecked")
            boolean applyParsedValue(Object parsed) {
                if (isList) {
                    if (!(parsed instanceof List<?> rawList)) return false;
                    if (!allowEmptyList && rawList.isEmpty()) return false;
                    List<Object> accepted = new ArrayList<>(rawList.size());
                    for (Object elem : rawList) {
                        if (listElementValidator != null && !listElementValidator.test(elem)) return false;
                        accepted.add(elem);
                    }
                    this.value = (T) Collections.unmodifiableList(accepted);
                    return true;
                }
                if (validator != null && !validator.test(parsed)) return false;
                try {
                    this.value = (T) parsed;
                    return true;
                } catch (ClassCastException e) {
                    return false;
                }
            }

            public List<String> getPath() { return path; }
            public ModConfigSpec getSpec() { return spec; }

            @Override
            public T get() {
                return this.value;
            }

            public T getDefault() {
                return copyIfList(defaultSupplier.get());
            }

            public void set(T value) {
                Objects.requireNonNull(value, "Config value must not be null");
                this.value = copyIfList(value);
            }

            public void save() {
                ModConfigSpec s = this.spec;
                if (s != null) s.save();
            }
        }

        public static final class BooleanValue extends ConfigValue<Boolean> implements BooleanSupplier {
            BooleanValue(List<String> path, Supplier<Boolean> defaultSupplier, List<String> comments) {
                super(path, defaultSupplier, o -> o instanceof Boolean, comments, false, true, null);
            }

            @Override
            public boolean getAsBoolean() {
                return Boolean.TRUE.equals(get());
            }
        }

        public static final class IntValue extends ConfigValue<Integer> implements IntSupplier {
            private final int min;
            private final int max;

            IntValue(List<String> path, Supplier<Integer> defaultSupplier, int min, int max, List<String> comments) {
                super(path, defaultSupplier, o -> o instanceof Number, comments, false, true, null);
                this.min = min;
                this.max = max;
            }

            @Override
            boolean applyParsedValue(Object parsed) {
                if (!(parsed instanceof Number n)) return false;
                long lv = n.longValue();
                if (lv < min || lv > max) return false;
                this.value = (int) lv;
                return true;
            }

            @Override
            public int getAsInt() {
                return get();
            }
        }

        public static final class LongValue extends ConfigValue<Long> implements LongSupplier {
            private final long min;
            private final long max;

            LongValue(List<String> path, Supplier<Long> defaultSupplier, long min, long max, List<String> comments) {
                super(path, defaultSupplier, o -> o instanceof Number, comments, false, true, null);
                this.min = min;
                this.max = max;
            }

            @Override
            boolean applyParsedValue(Object parsed) {
                if (!(parsed instanceof Number n)) return false;
                long lv = n.longValue();
                if (lv < min || lv > max) return false;
                this.value = lv;
                return true;
            }

            @Override
            public long getAsLong() {
                return get();
            }
        }

        public static final class DoubleValue extends ConfigValue<Double> implements DoubleSupplier {
            private final double min;
            private final double max;

            DoubleValue(List<String> path, Supplier<Double> defaultSupplier, double min, double max, List<String> comments) {
                super(path, defaultSupplier, o -> o instanceof Number, comments, false, true, null);
                this.min = min;
                this.max = max;
            }

            @Override
            boolean applyParsedValue(Object parsed) {
                if (!(parsed instanceof Number n)) return false;
                double dv = n.doubleValue();
                if (Double.isNaN(dv) || dv < min || dv > max) return false;
                this.value = dv;
                return true;
            }

            @Override
            public double getAsDouble() {
                return get();
            }
        }

        public static final class EnumValue<T extends Enum<T>> extends ConfigValue<T> {
            private final Class<T> enumClass;

            EnumValue(List<String> path, Supplier<T> defaultSupplier, Class<T> enumClass, Predicate<Object> validator, List<String> comments) {
                super(path, defaultSupplier, validator, comments, false, true, null);
                this.enumClass = enumClass;
            }

            @Override
            boolean applyParsedValue(Object parsed) {
                T resolved = null;
                if (enumClass.isInstance(parsed)) {
                    resolved = enumClass.cast(parsed);
                } else if (parsed instanceof String s) {
                    for (T constant : enumClass.getEnumConstants()) {
                        if (constant.name().equals(s) || constant.name().equalsIgnoreCase(s)) {
                            resolved = constant;
                            break;
                        }
                    }
                }
                if (resolved == null) return false;
                if (validator != null && !validator.test(resolved)) return false;
                this.value = resolved;
                return true;
            }
        }

        public static final class Builder {
            private final Deque<String> currentPath = new ArrayDeque<>();
            private final List<String> pendingComments = new ArrayList<>();
            private final List<ConfigValue<?>> entries = new ArrayList<>();
            private final Map<List<String>, List<String>> sectionComments = new LinkedHashMap<>();

            public Builder comment(String comment) {
                if (comment != null) pendingComments.add(comment);
                return this;
            }

            public Builder comment(String... comments) {
                if (comments != null) {
                    for (String c : comments) {
                        if (c != null) pendingComments.add(c);
                    }
                }
                return this;
            }

            public Builder translation(String translationKey) { return this; }
            public Builder worldRestart() { return this; }
            public Builder gameRestart() { return this; }

            public Builder push(String path) {
                return push(splitPath(path));
            }

            public Builder push(List<String> path) {
                for (String seg : path) currentPath.addLast(seg);
                if (!pendingComments.isEmpty()) {
                    sectionComments.put(new ArrayList<>(currentPath), new ArrayList<>(pendingComments));
                    pendingComments.clear();
                }
                return this;
            }

            public Builder pop() {
                return pop(1);
            }

            public Builder pop(int count) {
                for (int i = 0; i < count && !currentPath.isEmpty(); i++) {
                    currentPath.removeLast();
                }
                return this;
            }

            private List<String> resolvePath(List<String> sub) {
                List<String> full = new ArrayList<>(currentPath);
                full.addAll(sub);
                return full;
            }

            private static List<String> splitPath(String path) {
                if (!path.contains(".")) return Collections.singletonList(path);
                return Arrays.asList(path.split("\\."));
            }

            private List<String> consumeComments() {
                if (pendingComments.isEmpty()) return Collections.emptyList();
                List<String> copy = new ArrayList<>(pendingComments);
                pendingComments.clear();
                return copy;
            }

            public BooleanValue define(String path, boolean defaultValue) {
                return define(splitPath(path), defaultValue);
            }

            public BooleanValue define(List<String> path, boolean defaultValue) {
                return define(path, () -> defaultValue);
            }

            public BooleanValue define(String path, Supplier<Boolean> defaultSupplier) {
                return define(splitPath(path), defaultSupplier);
            }

            public BooleanValue define(List<String> path, Supplier<Boolean> defaultSupplier) {
                BooleanValue v = new BooleanValue(resolvePath(path), defaultSupplier, consumeComments());
                entries.add(v);
                return v;
            }

            public <T> ConfigValue<T> define(String path, T defaultValue) {
                return define(splitPath(path), defaultValue);
            }

            public <T> ConfigValue<T> define(List<String> path, T defaultValue) {
                return define(path, defaultValue, o -> o != null && (defaultValue == null || defaultValue.getClass().isInstance(o)));
            }

            public <T> ConfigValue<T> define(String path, T defaultValue, Predicate<Object> validator) {
                return define(splitPath(path), () -> defaultValue, validator);
            }

            public <T> ConfigValue<T> define(List<String> path, T defaultValue, Predicate<Object> validator) {
                return define(path, () -> defaultValue, validator);
            }

            public <T> ConfigValue<T> define(String path, Supplier<T> defaultSupplier, Predicate<Object> validator) {
                return define(splitPath(path), defaultSupplier, validator);
            }

            public <T> ConfigValue<T> define(List<String> path, Supplier<T> defaultSupplier, Predicate<Object> validator) {
                ConfigValue<T> v = new ConfigValue<>(resolvePath(path), defaultSupplier, validator, consumeComments(), false, true, null);
                entries.add(v);
                return v;
            }

            public <T> ConfigValue<T> defineInList(String path, T defaultValue, Collection<? extends T> acceptableValues) {
                return define(path, defaultValue, acceptableValues::contains);
            }

            public <T> ConfigValue<T> defineInList(List<String> path, T defaultValue, Collection<? extends T> acceptableValues) {
                return define(path, defaultValue, acceptableValues::contains);
            }

            public IntValue defineInRange(String path, int defaultValue, int min, int max) {
                return defineInRange(splitPath(path), defaultValue, min, max);
            }

            public IntValue defineInRange(List<String> path, int defaultValue, int min, int max) {
                return defineInRange(path, () -> defaultValue, min, max);
            }

            public IntValue defineInRange(String path, Supplier<Integer> defaultSupplier, int min, int max) {
                return defineInRange(splitPath(path), defaultSupplier, min, max);
            }

            public IntValue defineInRange(List<String> path, Supplier<Integer> defaultSupplier, int min, int max) {
                IntValue v = new IntValue(resolvePath(path), defaultSupplier, min, max, consumeComments());
                entries.add(v);
                return v;
            }

            public LongValue defineInRange(String path, long defaultValue, long min, long max) {
                return defineInRange(splitPath(path), defaultValue, min, max);
            }

            public LongValue defineInRange(List<String> path, long defaultValue, long min, long max) {
                return defineInRange(path, () -> defaultValue, min, max);
            }

            public LongValue defineInRange(String path, Supplier<Long> defaultSupplier, long min, long max) {
                return defineInRange(splitPath(path), defaultSupplier, min, max);
            }

            public LongValue defineInRange(List<String> path, Supplier<Long> defaultSupplier, long min, long max) {
                LongValue v = new LongValue(resolvePath(path), defaultSupplier, min, max, consumeComments());
                entries.add(v);
                return v;
            }

            public DoubleValue defineInRange(String path, double defaultValue, double min, double max) {
                return defineInRange(splitPath(path), defaultValue, min, max);
            }

            public DoubleValue defineInRange(List<String> path, double defaultValue, double min, double max) {
                return defineInRange(path, () -> defaultValue, min, max);
            }

            public DoubleValue defineInRange(String path, Supplier<Double> defaultSupplier, double min, double max) {
                return defineInRange(splitPath(path), defaultSupplier, min, max);
            }

            public DoubleValue defineInRange(List<String> path, Supplier<Double> defaultSupplier, double min, double max) {
                DoubleValue v = new DoubleValue(resolvePath(path), defaultSupplier, min, max, consumeComments());
                entries.add(v);
                return v;
            }

            public <V extends Enum<V>> EnumValue<V> defineEnum(String path, V defaultValue) {
                return defineEnum(splitPath(path), defaultValue);
            }

            public <V extends Enum<V>> EnumValue<V> defineEnum(List<String> path, V defaultValue) {
                return defineEnum(path, defaultValue, o -> true);
            }

            public <V extends Enum<V>> EnumValue<V> defineEnum(String path, V defaultValue, Predicate<Object> validator) {
                return defineEnum(splitPath(path), defaultValue, validator);
            }

            public <V extends Enum<V>> EnumValue<V> defineEnum(List<String> path, V defaultValue, Predicate<Object> validator) {
                @SuppressWarnings("unchecked")
                Class<V> cls = (Class<V>) defaultValue.getDeclaringClass();
                EnumValue<V> v = new EnumValue<>(resolvePath(path), () -> defaultValue, cls, validator, consumeComments());
                entries.add(v);
                return v;
            }

            public <V extends Enum<V>> EnumValue<V> defineEnum(String path, V defaultValue, Collection<V> acceptableValues) {
                return defineEnum(splitPath(path), defaultValue, acceptableValues::contains);
            }

            @SafeVarargs
            public final <V extends Enum<V>> EnumValue<V> defineEnum(String path, V defaultValue, V... acceptableValues) {
                List<V> allowed = Arrays.asList(acceptableValues);
                return defineEnum(splitPath(path), defaultValue, allowed::contains);
            }

            public <T> ConfigValue<List<? extends T>> defineList(String path, List<? extends T> defaultValue, Predicate<Object> elementValidator) {
                return defineList(splitPath(path), () -> defaultValue, elementValidator);
            }

            public <T> ConfigValue<List<? extends T>> defineList(List<String> path, List<? extends T> defaultValue, Predicate<Object> elementValidator) {
                return defineList(path, () -> defaultValue, elementValidator);
            }

            public <T> ConfigValue<List<? extends T>> defineList(String path, Supplier<List<? extends T>> defaultSupplier, Predicate<Object> elementValidator) {
                return defineList(splitPath(path), defaultSupplier, elementValidator);
            }

            public <T> ConfigValue<List<? extends T>> defineList(List<String> path, Supplier<List<? extends T>> defaultSupplier, Predicate<Object> elementValidator) {
                ConfigValue<List<? extends T>> v = new ConfigValue<>(resolvePath(path), defaultSupplier, null, consumeComments(), true, false, elementValidator);
                entries.add(v);
                return v;
            }

            public <T> ConfigValue<List<? extends T>> defineList(String path, List<? extends T> defaultValue, Supplier<T> newElementSupplier, Predicate<Object> elementValidator) {
                return defineList(splitPath(path), () -> defaultValue, elementValidator);
            }

            public <T> ConfigValue<List<? extends T>> defineList(List<String> path, List<? extends T> defaultValue, Supplier<T> newElementSupplier, Predicate<Object> elementValidator) {
                return defineList(path, () -> defaultValue, elementValidator);
            }

            public <T> ConfigValue<List<? extends T>> defineListAllowEmpty(String path, List<? extends T> defaultValue, Predicate<Object> elementValidator) {
                return defineListAllowEmpty(splitPath(path), () -> defaultValue, elementValidator);
            }

            public <T> ConfigValue<List<? extends T>> defineListAllowEmpty(List<String> path, List<? extends T> defaultValue, Predicate<Object> elementValidator) {
                return defineListAllowEmpty(path, () -> defaultValue, elementValidator);
            }

            public <T> ConfigValue<List<? extends T>> defineListAllowEmpty(String path, Supplier<List<? extends T>> defaultSupplier, Predicate<Object> elementValidator) {
                return defineListAllowEmpty(splitPath(path), defaultSupplier, elementValidator);
            }

            public <T> ConfigValue<List<? extends T>> defineListAllowEmpty(List<String> path, Supplier<List<? extends T>> defaultSupplier, Predicate<Object> elementValidator) {
                ConfigValue<List<? extends T>> v = new ConfigValue<>(resolvePath(path), defaultSupplier, null, consumeComments(), true, true, elementValidator);
                entries.add(v);
                return v;
            }

            public <T> ConfigValue<List<? extends T>> defineListAllowEmpty(String path, List<? extends T> defaultValue, Supplier<T> newElementSupplier, Predicate<Object> elementValidator) {
                return defineListAllowEmpty(splitPath(path), () -> defaultValue, elementValidator);
            }

            public <T> ConfigValue<List<? extends T>> defineListAllowEmpty(List<String> path, List<? extends T> defaultValue, Supplier<T> newElementSupplier, Predicate<Object> elementValidator) {
                return defineListAllowEmpty(path, () -> defaultValue, elementValidator);
            }

            public ModConfigSpec build() {
                return new ModConfigSpec(entries, sectionComments);
            }

            public <T> Pair<T, ModConfigSpec> configure(Function<Builder, T> consumer) {
                T o = consumer.apply(this);
                return Pair.of(o, this.build());
            }
        }
    }
}
"""

    companion object {
        private val FABRIC_MOD_ID_RX = Regex("^[a-z][a-z0-9-_]{1,63}$")
    }
}
