package com.modporter.rules.fabric2612toneoforge2612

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
import kotlin.io.path.writeText

/**
 * Generates the NeoForge 26.1.2 `@Mod` bootstrap class, dedicated client bootstrap holder
 * (when client entrypoints or client bridges exist), and ONLY the runtime bridge helpers
 * actually referenced by migrated Fabric API calls.
 *
 * Refuses to overwrite existing user files (`AMBIGUOUS_TARGET`) and refuses unsupported
 * Fabric entrypoint types (`preLaunch`, non-default adapters -> `UNSUPPORTED_LOADER_API`).
 */
internal class FabricToNeo2612EntrypointAndBridgePass(
    private val sdk: FabricToNeo2612SdkContext,
) : Pass {
    override val name = "Fabric 26.1.2 -> NeoForge 26.1.2 Entrypoints & Runtime Bridges"
    override val order = 20

    override val registeredRuleIds = setOf(
        FabricToNeo2612RuleIds.ENTRYPOINT_BOOTSTRAP,
        FabricToNeo2612RuleIds.ENTRYPOINT_CLIENT_BOOTSTRAP,
        FabricToNeo2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
    )

    override fun isApplicable(projectDir: Path): Boolean = FabricToNeo2612ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "neoforge@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeo2612ProjectLayout.inspect(root)
        val state = sdk.state(root)
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()

        val fmj = info.fabricModJson
        val meta = info.metadata
        if (fmj == null || meta == null) {
            exec.match(FabricToNeo2612RuleIds.ENTRYPOINT_BOOTSTRAP, fmj ?: root.resolve("src/main/resources/fabric.mod.json"), 1)
                .refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    info.fabricModJsonParseError ?: "Missing fabric.mod.json; cannot synthesize NeoForge @Mod entrypoint.",
                )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        val modId = meta.id
        if (!NEOFORGE_MOD_ID_RX.matches(modId)) {
            exec.match(FabricToNeo2612RuleIds.ENTRYPOINT_BOOTSTRAP, fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Fabric mod id '$modId' does not match NeoForge modId contract (${NEOFORGE_MOD_ID_RX.pattern}); renaming would break namespaces/saves.",
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        // Validate entrypoints strictly (fail loudly on preLaunch, unknown groups, or non-default adapters)
        val supportedGroups = setOf("main", "client", "server")
        val ignoredGroups = setOf("fabric-datagen")
        for ((group, specs) in meta.entrypoints) {
            if (group in ignoredGroups) continue
            if (group !in supportedGroups) {
                exec.match(FabricToNeo2612RuleIds.ENTRYPOINT_BOOTSTRAP, fmj, 1).refuse(
                    RefusalCategory.UNSUPPORTED_LOADER_API,
                    "Unsupported Fabric entrypoint group '$group' (${specs.joinToString { it.value }}) has no lossless NeoForge 26.1.2 equivalent.",
                )
                continue
            }
            for (spec in specs) {
                if (spec.adapter != "default") {
                    exec.match(FabricToNeo2612RuleIds.ENTRYPOINT_BOOTSTRAP, fmj, 1).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Non-default Fabric entrypoint adapter '${spec.adapter}' on '${spec.value}' is unsupported.",
                    )
                }
            }
        }

        val basePkg = state.basePackage.ifBlank { FabricToNeo2612ApiPass.deriveBasePackage(info) }
        state.basePackage = basePkg
        val bridgePkg = "$basePkg.modporter_neoforge"
        val bridgeDirRel = bridgePkg.replace('.', '/')

        val mainEps = meta.entrypoints["main"].orEmpty().filter { it.adapter == "default" }
        val clientEps = meta.entrypoints["client"].orEmpty().filter { it.adapter == "default" }
        val serverEps = meta.entrypoints["server"].orEmpty().filter { it.adapter == "default" }
        val needClientHolder = clientEps.isNotEmpty() || state.needsClientRuntimeBridge || state.needsClientBootstrap

        fun emitFile(ruleId: String, relPath: String, description: String, content: String) {
            val target = info.primaryJavaRoot.resolve(relPath)
            val m = exec.match(ruleId, target, 1)
            if (Files.exists(target) && (!target.isRegularFile() || target.readText() != content)) {
                m.refuse(
                    RefusalCategory.AMBIGUOUS_TARGET,
                    "Generated NeoForge support file '$relPath' collides with existing project file; refusing to overwrite.",
                )
                return
            }
            m.accept()
            changes.add(Change(target, 1, description, "(generated)", relPath, Confidence.HIGH, ruleId))
            if (write) {
                Files.createDirectories(target.parent)
                target.writeText(content)
            }
        }

        // 1. Optional bridge helper classes
        if (state.needsRegistryBridge) {
            emitFile(
                FabricToNeo2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterNeoForgeRegistry.java",
                "Generate RegisterEvent bridge for migrated Registry.register calls",
                renderRegistryBridge(bridgePkg),
            )
        }
        if (state.needsNetworkBridge) {
            emitFile(
                FabricToNeo2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterNeoForgeNetwork.java",
                "Generate RegisterPayloadHandlersEvent bridge for migrated Fabric networking",
                renderNetworkBridge(bridgePkg),
            )
        }
        if (state.needsRuntimeBridge) {
            emitFile(
                FabricToNeo2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterNeoForgeRuntime.java",
                "Generate BuildCreativeModeTabContentsEvent runtime bridge",
                renderRuntimeBridge(bridgePkg),
            )
        }
        if (state.needsClientRuntimeBridge) {
            emitFile(
                FabricToNeo2612RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterNeoForgeClientRuntime.java",
                "Generate client-side RegisterKeyMappingsEvent / AddClientReloadListenersEvent bridge",
                renderClientRuntimeBridge(bridgePkg),
            )
        }

        // 2. Client bootstrap holder (loaded ONLY on Dist.CLIENT so dedicated servers stay client-class-free)
        if (needClientHolder) {
            emitFile(
                FabricToNeo2612RuleIds.ENTRYPOINT_CLIENT_BOOTSTRAP,
                "$bridgeDirRel/ModporterNeoForgeClientBootstrap.java",
                "Generate Dist.CLIENT bootstrap holder for Fabric client entrypoints & client bridges",
                renderClientBootstrap(bridgePkg, clientEps, state.needsClientRuntimeBridge),
            )
        }

        // 3. Main @Mod("<modId>") bootstrap
        emitFile(
            FabricToNeo2612RuleIds.ENTRYPOINT_BOOTSTRAP,
            "$bridgeDirRel/ModporterNeoForgeBootstrap.java",
            "Generate NeoForge @Mod(\"$modId\") bootstrap wiring Fabric entrypoints and event bridges",
            renderModBootstrap(
                pkg = bridgePkg,
                modId = modId,
                mainEps = mainEps,
                serverEps = serverEps,
                hasClientBootstrap = needClientHolder,
                needsRegistry = state.needsRegistryBridge,
                needsNetwork = state.needsNetworkBridge,
                needsRuntime = state.needsRuntimeBridge,
            ),
        )

        return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
    }

    private fun invokeEntrypoint(spec: FabricToNeo2612ProjectLayout.EntrypointSpec, defaultMethod: String): String {
        val raw = spec.value.trim()
        return if ("::" in raw) {
            val (cls, member) = raw.split("::", limit = 2)
            "$cls.$member();"
        } else {
            "new $raw().$defaultMethod();"
        }
    }

    private fun renderModBootstrap(
        pkg: String,
        modId: String,
        mainEps: List<FabricToNeo2612ProjectLayout.EntrypointSpec>,
        serverEps: List<FabricToNeo2612ProjectLayout.EntrypointSpec>,
        hasClientBootstrap: Boolean,
        needsRegistry: Boolean,
        needsNetwork: Boolean,
        needsRuntime: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("package $pkg;")
        sb.appendLine()
        sb.appendLine("import net.neoforged.bus.api.IEventBus;")
        sb.appendLine("import net.neoforged.fml.ModContainer;")
        sb.appendLine("import net.neoforged.fml.common.Mod;")
        if (hasClientBootstrap || serverEps.isNotEmpty()) {
            sb.appendLine("import net.neoforged.fml.loading.FMLEnvironment;")
        }
        sb.appendLine()
        sb.appendLine("@Mod(\"$modId\")")
        sb.appendLine("public final class ModporterNeoForgeBootstrap {")
        sb.appendLine("    public ModporterNeoForgeBootstrap(IEventBus modEventBus, ModContainer modContainer) {")
        if (needsRegistry) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeRegistry::onRegister);")
        }
        if (needsNetwork) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeNetwork::onRegisterPayloads);")
        }
        if (needsRuntime) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeRuntime::onBuildCreativeTabContents);")
        }
        if (hasClientBootstrap) {
            sb.appendLine("        if (FMLEnvironment.getDist().isClient()) {")
            sb.appendLine("            ModporterNeoForgeClientBootstrap.registerListeners(modEventBus);")
            sb.appendLine("        }")
        }
        for (ep in mainEps) {
            sb.appendLine("        ${invokeEntrypoint(ep, "onInitialize")}")
        }
        if (hasClientBootstrap) {
            sb.appendLine("        if (FMLEnvironment.getDist().isClient()) {")
            sb.appendLine("            ModporterNeoForgeClientBootstrap.init();")
            sb.appendLine("        }")
        }
        if (serverEps.isNotEmpty()) {
            sb.appendLine("        if (FMLEnvironment.getDist().isDedicatedServer()) {")
            for (ep in serverEps) {
                sb.appendLine("            ${invokeEntrypoint(ep, "onInitializeServer")}")
            }
            sb.appendLine("        }")
        }
        sb.appendLine("    }")
        sb.appendLine("}")
        return sb.toString()
    }

    private fun renderClientBootstrap(
        pkg: String,
        clientEps: List<FabricToNeo2612ProjectLayout.EntrypointSpec>,
        needsClientRuntime: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("package $pkg;")
        sb.appendLine()
        sb.appendLine("import net.neoforged.bus.api.IEventBus;")
        sb.appendLine()
        sb.appendLine("public final class ModporterNeoForgeClientBootstrap {")
        sb.appendLine("    private ModporterNeoForgeClientBootstrap() {}")
        sb.appendLine()
        sb.appendLine("    public static void registerListeners(IEventBus modEventBus) {")
        if (needsClientRuntime) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeClientRuntime::onRegisterKeyMappings);")
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeClientRuntime::onAddClientReloadListeners);")
        }
        sb.appendLine("    }")
        sb.appendLine()
        sb.appendLine("    public static void init() {")
        for (ep in clientEps) {
            sb.appendLine("        ${invokeEntrypoint(ep, "onInitializeClient")}")
        }
        sb.appendLine("    }")
        sb.appendLine("}")
        return sb.toString()
    }

    private fun renderRegistryBridge(pkg: String): String = """package $pkg;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Registry;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.neoforged.neoforge.registries.RegisterEvent;

public final class ModporterNeoForgeRegistry {
    private record Entry(Identifier id, Object value) {}

    private static final Map<ResourceKey<? extends Registry<?>>, List<Entry>> PENDING = new LinkedHashMap<>();
    private static final Set<ResourceKey<? extends Registry<?>>> FIRED = new HashSet<>();

    private ModporterNeoForgeRegistry() {}

    public static synchronized <V, T extends V> T register(Registry<V> registry, Identifier id, T value) {
        ResourceKey<? extends Registry<?>> key = registry.key();
        if (FIRED.contains(key)) {
            throw new IllegalStateException("Cannot register " + id + " into " + key + " after RegisterEvent already ran");
        }
        PENDING.computeIfAbsent(key, k -> new ArrayList<>()).add(new Entry(id, value));
        return value;
    }

    public static synchronized <V, T extends V> T register(Registry<V> registry, String id, T value) {
        return register(registry, Identifier.parse(id), value);
    }

    public static synchronized <V, T extends V> T register(Registry<V> registry, ResourceKey<V> key, T value) {
        return register(registry, key.identifier(), value);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static synchronized void onRegister(RegisterEvent event) {
        ResourceKey<? extends Registry<?>> key = event.getRegistryKey();
        FIRED.add(key);
        List<Entry> entries = PENDING.remove(key);
        if (entries == null || entries.isEmpty()) {
            return;
        }
        event.register((ResourceKey) key, helper -> {
            for (Entry entry : entries) {
                helper.register(entry.id(), entry.value());
            }
        });
    }
}
"""

    private fun renderNetworkBridge(pkg: String): String = """package $pkg;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class ModporterNeoForgeNetwork {
    private record ChannelSpec<T extends CustomPacketPayload>(
        CustomPacketPayload.Type<T> type,
        StreamCodec<? super RegistryFriendlyByteBuf, T> codec
    ) {}

    private static final Map<CustomPacketPayload.Type<?>, ChannelSpec<?>> S2C_TYPES = new LinkedHashMap<>();
    private static final Map<CustomPacketPayload.Type<?>, ChannelSpec<?>> C2S_TYPES = new LinkedHashMap<>();
    private static final Map<CustomPacketPayload.Type<?>, IPayloadHandler<?>> CLIENT_HANDLERS = new LinkedHashMap<>();
    private static final Map<CustomPacketPayload.Type<?>, IPayloadHandler<?>> SERVER_HANDLERS = new LinkedHashMap<>();

    private ModporterNeoForgeNetwork() {}

    public static synchronized <T extends CustomPacketPayload> void registerClientboundPlay(
        CustomPacketPayload.Type<T> type,
        StreamCodec<? super RegistryFriendlyByteBuf, T> codec
    ) {
        S2C_TYPES.put(type, new ChannelSpec<>(type, codec));
    }

    public static synchronized <T extends CustomPacketPayload> void registerServerboundPlay(
        CustomPacketPayload.Type<T> type,
        StreamCodec<? super RegistryFriendlyByteBuf, T> codec
    ) {
        C2S_TYPES.put(type, new ChannelSpec<>(type, codec));
    }

    public static synchronized <T extends CustomPacketPayload> void registerClientReceiver(
        CustomPacketPayload.Type<T> type,
        IPayloadHandler<T> handler
    ) {
        CLIENT_HANDLERS.put(type, handler);
    }

    public static synchronized <T extends CustomPacketPayload> void registerServerReceiver(
        CustomPacketPayload.Type<T> type,
        IPayloadHandler<T> handler
    ) {
        SERVER_HANDLERS.put(type, handler);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static synchronized void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");
        for (ChannelSpec<?> spec : S2C_TYPES.values()) {
            IPayloadHandler handler = CLIENT_HANDLERS.getOrDefault(spec.type(), (payload, ctx) -> {});
            registrar.playToClient((CustomPacketPayload.Type) spec.type(), (StreamCodec) spec.codec(), handler);
        }
        for (ChannelSpec<?> spec : C2S_TYPES.values()) {
            IPayloadHandler handler = SERVER_HANDLERS.getOrDefault(spec.type(), (payload, ctx) -> {});
            registrar.playToServer((CustomPacketPayload.Type) spec.type(), (StreamCodec) spec.codec(), handler);
        }
    }
}
"""

    private fun renderRuntimeBridge(pkg: String): String = """package $pkg;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;

public final class ModporterNeoForgeRuntime {
    private static final Map<ResourceKey<CreativeModeTab>, List<Consumer<BuildCreativeModeTabContentsEvent>>> TAB_MODIFIERS = new LinkedHashMap<>();

    private ModporterNeoForgeRuntime() {}

    public static synchronized void modifyCreativeTab(
        ResourceKey<CreativeModeTab> tabKey,
        Consumer<BuildCreativeModeTabContentsEvent> modifier
    ) {
        TAB_MODIFIERS.computeIfAbsent(tabKey, k -> new ArrayList<>()).add(modifier);
    }

    public static synchronized void onBuildCreativeTabContents(BuildCreativeModeTabContentsEvent event) {
        List<Consumer<BuildCreativeModeTabContentsEvent>> modifiers = TAB_MODIFIERS.get(event.getTabKey());
        if (modifiers == null) {
            return;
        }
        for (Consumer<BuildCreativeModeTabContentsEvent> modifier : modifiers) {
            modifier.accept(event);
        }
    }
}
"""

    private fun renderClientRuntimeBridge(pkg: String): String = """package $pkg;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;

public final class ModporterNeoForgeClientRuntime {
    private static final List<KeyMapping> KEY_MAPPINGS = new ArrayList<>();
    private static final Map<Identifier, PreparableReloadListener> CLIENT_RELOADERS = new LinkedHashMap<>();

    private ModporterNeoForgeClientRuntime() {}

    public static synchronized KeyMapping registerKeyMapping(KeyMapping mapping) {
        KEY_MAPPINGS.add(mapping);
        return mapping;
    }

    public static synchronized void registerClientReloadListener(Identifier id, PreparableReloadListener listener) {
        CLIENT_RELOADERS.put(id, listener);
    }

    public static synchronized void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        for (KeyMapping mapping : KEY_MAPPINGS) {
            event.register(mapping);
        }
    }

    public static synchronized void onAddClientReloadListeners(AddClientReloadListenersEvent event) {
        for (Map.Entry<Identifier, PreparableReloadListener> entry : CLIENT_RELOADERS.entrySet()) {
            event.addListener(entry.getKey(), entry.getValue());
        }
    }
}
"""

    companion object {
        val NEOFORGE_MOD_ID_RX = Regex("^[a-z][a-z0-9_]{1,63}$")
    }
}
