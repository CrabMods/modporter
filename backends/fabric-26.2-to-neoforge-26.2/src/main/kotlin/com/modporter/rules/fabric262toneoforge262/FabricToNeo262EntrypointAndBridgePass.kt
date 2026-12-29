package com.modporter.rules.fabric262toneoforge262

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
 * Generates the NeoForge 26.2 `@Mod` bootstrap class, dedicated client bootstrap holder
 * (when client entrypoints or client bridges exist), and ONLY the runtime bridge helpers
 * actually referenced by migrated Fabric API calls.
 *
 * Refuses to overwrite existing user files (`AMBIGUOUS_TARGET`) and refuses unsupported
 * Fabric entrypoint types (`preLaunch`, non-default adapters -> `UNSUPPORTED_LOADER_API`).
 */
internal class FabricToNeo262EntrypointAndBridgePass(
    private val sdk: FabricToNeo262SdkContext,
) : Pass {
    override val name = "Fabric 26.2 -> NeoForge 26.2 Entrypoints & Runtime Bridges"
    override val order = 20

    override val registeredRuleIds = setOf(
        FabricToNeo262RuleIds.ENTRYPOINT_BOOTSTRAP,
        FabricToNeo262RuleIds.ENTRYPOINT_CLIENT_BOOTSTRAP,
        FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
    )

    override fun isApplicable(projectDir: Path): Boolean = FabricToNeo262ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.2" &&
            context.target.platform == "neoforge@26.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeo262ProjectLayout.inspect(root)
        val state = sdk.state(root)
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()

        val fmj = info.fabricModJson
        val meta = info.metadata
        if (fmj == null || meta == null) {
            exec.match(FabricToNeo262RuleIds.ENTRYPOINT_BOOTSTRAP, fmj ?: root.resolve("src/main/resources/fabric.mod.json"), 1)
                .refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    info.fabricModJsonParseError ?: "Missing fabric.mod.json; cannot synthesize NeoForge @Mod entrypoint.",
                )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        val modId = meta.id
        if (!NEOFORGE_MOD_ID_RX.matches(modId)) {
            exec.match(FabricToNeo262RuleIds.ENTRYPOINT_BOOTSTRAP, fmj, 1).refuse(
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
                exec.match(FabricToNeo262RuleIds.ENTRYPOINT_BOOTSTRAP, fmj, 1).refuse(
                    RefusalCategory.UNSUPPORTED_LOADER_API,
                    "Unsupported Fabric entrypoint group '$group' (${specs.joinToString { it.value }}) has no lossless NeoForge 26.2 equivalent.",
                )
                continue
            }
            for (spec in specs) {
                if (spec.adapter != "default") {
                    exec.match(FabricToNeo262RuleIds.ENTRYPOINT_BOOTSTRAP, fmj, 1).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Non-default Fabric entrypoint adapter '${spec.adapter}' on '${spec.value}' is unsupported.",
                    )
                }
            }
        }

        val basePkg = state.basePackage.ifBlank { FabricToNeo262ApiPass.deriveBasePackage(info, modId) }
        if (!javax.lang.model.SourceVersion.isName(basePkg)) {
            exec.match(FabricToNeo262RuleIds.ENTRYPOINT_BOOTSTRAP, fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE, "Invalid Java package for generated support files: '$basePkg'.",
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }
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
        if (state.needsCallbackBinding) {
            emitFile(
                FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterCallback.java",
                "Capture the typed event callback before installing its listener",
                """
                package $bridgePkg;
                public final class ModporterCallback {
                    private ModporterCallback() {}
                    public static <C> void bind(C callback, java.util.function.Consumer<C> install) {
                        install.accept(callback);
                    }
                }
                """.trimIndent() + "\n",
            )
        }
        if (state.needsInteractionBridge) {
            emitFile(
                FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterInteractions.java",
                "Generate typed interaction adapters that bind callbacks at registration",
                renderInteractions(bridgePkg),
            )
        }
        if (state.needsArrayEvent) {
            emitFile(
                FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterArrayEvent.java",
                "Generate ordered, default-phase listener snapshots for project-defined callbacks",
                renderArrayEvent(bridgePkg),
            )
        }
        if (state.needsRegistryBridge) {
            emitFile(
                FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterNeoForgeRegistry.java",
                "Generate RegisterEvent bridge for migrated Registry.register calls",
                renderRegistryBridge(bridgePkg),
            )
        }
        if (state.needsNetworkBridge) {
            emitFile(
                FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterNeoForgeNetwork.java",
                "Generate RegisterPayloadHandlersEvent bridge for migrated Fabric networking",
                renderNetworkBridge(bridgePkg),
            )
        }
        if (state.needsRuntimeBridge) {
            emitFile(
                FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterNeoForgeRuntime.java",
                "Generate NeoForge mod-bus/data runtime bridge for migrated Fabric APIs",
                renderRuntimeBridge(
                    pkg = bridgePkg,
                    modId = modId,
                    withCreativeTab = state.needsCreativeTabBridge,
                    withEntityAttributes = state.needsEntityAttributesBridge,
                    withSpawnPlacements = state.needsSpawnPlacementsBridge,
                    withBiomeModifiers = state.needsBiomeModifierBridge,
                ),
            )
        }
        if (state.needsBiomeModifierBridge) {
            val bmRel = "data/$modId/neoforge/biome_modifier/modporter_runtime.json"
            val bmTarget = info.primaryResourceRoot.resolve(bmRel)
            val bmContent = "{\n  \"type\": \"$modId:modporter_runtime\"\n}\n"
            val m = exec.match(FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE, bmTarget, 1)
            if (Files.exists(bmTarget) && (!bmTarget.isRegularFile() || bmTarget.readText() != bmContent)) {
                m.refuse(
                    RefusalCategory.AMBIGUOUS_TARGET,
                    "Generated NeoForge biome modifier '$bmRel' collides with existing project resource.",
                )
            } else {
                m.accept()
                changes.add(Change(bmTarget, 1, "Generate NeoForge runtime biome modifier registration JSON", "(generated)", bmRel, Confidence.HIGH, FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE))
                if (write) {
                    Files.createDirectories(bmTarget.parent)
                    bmTarget.writeText(bmContent)
                }
            }
        }
        if (state.needsClientRuntimeBridge) {
            emitFile(
                FabricToNeo262RuleIds.ENTRYPOINT_RUNTIME_BRIDGE,
                "$bridgeDirRel/ModporterNeoForgeClientRuntime.java",
                "Generate client-side mod-bus runtime bridge (key mappings, reloaders, entity renderers, model layers)",
                renderClientRuntimeBridge(bridgePkg),
            )
        }

        // 2. Client bootstrap holder (loaded ONLY on Dist.CLIENT so dedicated servers stay client-class-free)
        if (needClientHolder) {
            emitFile(
                FabricToNeo262RuleIds.ENTRYPOINT_CLIENT_BOOTSTRAP,
                "$bridgeDirRel/ModporterNeoForgeClientBootstrap.java",
                "Generate Dist.CLIENT bootstrap holder for Fabric client entrypoints & client bridges",
                renderClientBootstrap(
                    pkg = bridgePkg,
                    clientEps = clientEps,
                    needsClientRuntime = state.needsClientRuntimeBridge,
                    needsClientEntityRenderers = state.needsClientEntityRendererBridge,
                    needsClientModelLayers = state.needsClientModelLayerBridge,
                ),
            )
        }

        // 3. Main @Mod("<modId>") bootstrap
        emitFile(
            FabricToNeo262RuleIds.ENTRYPOINT_BOOTSTRAP,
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
                needsCreativeTab = state.needsCreativeTabBridge,
                needsEntityAttributes = state.needsEntityAttributesBridge,
                needsSpawnPlacements = state.needsSpawnPlacementsBridge,
                needsBiomeModifiers = state.needsBiomeModifierBridge,
            ),
        )

        return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
    }

    private fun invokeEntrypoint(spec: FabricToNeo262ProjectLayout.EntrypointSpec, defaultMethod: String): String {
        return "new ${spec.value}().$defaultMethod();"
    }

    private fun renderInteractions(pkg: String) = """
        package $pkg;

        import java.util.Objects;
        import net.minecraft.core.BlockPos;
        import net.minecraft.core.Direction;
        import net.minecraft.world.InteractionHand;
        import net.minecraft.world.InteractionResult;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.phys.BlockHitResult;
        import net.minecraft.world.phys.EntityHitResult;
        import net.neoforged.neoforge.common.NeoForge;
        import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
        import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

        public final class ModporterInteractions {
            private ModporterInteractions() {}

            @FunctionalInterface public interface AttackBlock {
                InteractionResult interact(Player player, Level level, InteractionHand hand, BlockPos pos, Direction face);
            }
            @FunctionalInterface public interface UseBlock {
                InteractionResult interact(Player player, Level level, InteractionHand hand, BlockHitResult hit);
            }
            @FunctionalInterface public interface UseItem {
                InteractionResult interact(Player player, Level level, InteractionHand hand);
            }
            @FunctionalInterface public interface AttackEntity {
                InteractionResult interact(Player player, Level level, InteractionHand hand, Entity entity, EntityHitResult hit);
            }
            @FunctionalInterface public interface UseEntity {
                InteractionResult interact(Player player, Level level, InteractionHand hand, Entity entity, EntityHitResult hit);
            }

            public static void attackBlock(AttackBlock callback) {
                Objects.requireNonNull(callback, "callback");
                NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.LeftClickBlock event) -> {
                    InteractionResult result = callback.interact(event.getEntity(), event.getLevel(), event.getHand(),
                        event.getPos(), event.getFace());
                    if (result != InteractionResult.PASS) event.setCanceled(true);
                });
            }

            public static void useBlock(UseBlock callback) {
                Objects.requireNonNull(callback, "callback");
                NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickBlock event) -> {
                    InteractionResult result = callback.interact(event.getEntity(), event.getLevel(), event.getHand(),
                        event.getHitVec());
                    if (result != InteractionResult.PASS) {
                        event.setCanceled(true);
                        event.setCancellationResult(result);
                    }
                });
            }

            public static void useItem(UseItem callback) {
                Objects.requireNonNull(callback, "callback");
                NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickItem event) -> {
                    InteractionResult result = callback.interact(event.getEntity(), event.getLevel(), event.getHand());
                    if (result != InteractionResult.PASS) {
                        event.setCanceled(true);
                        event.setCancellationResult(result);
                    }
                });
            }

            public static void attackEntity(AttackEntity callback) {
                Objects.requireNonNull(callback, "callback");
                NeoForge.EVENT_BUS.addListener((AttackEntityEvent event) -> {
                    InteractionResult result = callback.interact(event.getEntity(), event.getEntity().level(),
                        InteractionHand.MAIN_HAND, event.getTarget(), null);
                    if (result != InteractionResult.PASS) event.setCanceled(true);
                });
            }

            public static void useEntity(UseEntity callback) {
                Objects.requireNonNull(callback, "callback");
                NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.EntityInteract event) -> {
                    EntityHitResult hit = event.getLocation() != null
                        ? new EntityHitResult(event.getTarget(), event.getLocation()) : null;
                    InteractionResult result = callback.interact(event.getEntity(), event.getLevel(), event.getHand(),
                        event.getTarget(), hit);
                    if (result != InteractionResult.PASS) {
                        event.setCanceled(true);
                        event.setCancellationResult(result);
                    }
                });
            }
        }
    """.trimIndent() + "\n"

    private fun renderArrayEvent(pkg: String) = """
        package $pkg;

        import java.util.Arrays;
        import java.util.Objects;
        import java.util.function.Function;

        public final class ModporterArrayEvent<T> {
            private final Function<T[], T> factory;
            private T[] listeners;
            private volatile T invoker;

            @SuppressWarnings("unchecked")
            public ModporterArrayEvent(Class<T> type, Function<T[], T> factory) {
                this.factory = factory;
                listeners = (T[]) java.lang.reflect.Array.newInstance(type, 0);
                invoker = factory.apply(listeners);
            }

            public synchronized void register(T listener) {
                Objects.requireNonNull(listener);
                T[] next = Arrays.copyOf(listeners, listeners.length + 1);
                next[listeners.length] = listener;
                listeners = next;
                invoker = factory.apply(next);
            }

            public T invoker() {
                return invoker;
            }
        }
    """.trimIndent() + "\n"

    private fun renderModBootstrap(
        pkg: String,
        modId: String,
        mainEps: List<FabricToNeo262ProjectLayout.EntrypointSpec>,
        serverEps: List<FabricToNeo262ProjectLayout.EntrypointSpec>,
        hasClientBootstrap: Boolean,
        needsRegistry: Boolean,
        needsNetwork: Boolean,
        needsCreativeTab: Boolean,
        needsEntityAttributes: Boolean,
        needsSpawnPlacements: Boolean,
        needsBiomeModifiers: Boolean,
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
        if (needsCreativeTab) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeRuntime::onBuildCreativeTabContents);")
        }
        if (needsEntityAttributes) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeRuntime::onEntityAttributeCreation);")
        }
        if (needsSpawnPlacements) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeRuntime::onRegisterSpawnPlacements);")
        }
        if (needsBiomeModifiers) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeRuntime::onRegisterBiomeModifierSerializer);")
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
        clientEps: List<FabricToNeo262ProjectLayout.EntrypointSpec>,
        needsClientRuntime: Boolean,
        needsClientEntityRenderers: Boolean,
        needsClientModelLayers: Boolean,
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
        if (needsClientEntityRenderers) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeClientRuntime::onRegisterEntityRenderers);")
        }
        if (needsClientModelLayers) {
            sb.appendLine("        modEventBus.addListener(ModporterNeoForgeClientRuntime::onRegisterLayerDefinitions);")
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
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.Registry;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.neoforged.neoforge.registries.RegisterEvent;

public final class ModporterNeoForgeRegistry {
    public interface Registrar<V> {
        void register(Identifier id, V value);

        default void register(String id, V value) {
            register(Identifier.parse(id), value);
        }

        default void register(ResourceKey<?> key, V value) {
            register(key.identifier(), value);
        }
    }

    private static final Map<ResourceKey<? extends Registry<?>>, List<Consumer<Registrar<Object>>>> PENDING = new LinkedHashMap<>();
    private static final Set<ResourceKey<? extends Registry<?>>> FIRED = new HashSet<>();

    private ModporterNeoForgeRegistry() {}

    public static synchronized <V, T extends V> T register(Registry<V> registry, Identifier id, T value) {
        registerDeferred(registry, id, () -> value, null);
        return value;
    }

    public static synchronized <V, T extends V> T register(Registry<V> registry, String id, T value) {
        return register(registry, Identifier.parse(id), value);
    }

    public static synchronized <V, T extends V> T register(Registry<V> registry, ResourceKey<V> key, T value) {
        return register(registry, key.identifier(), value);
    }

    @SuppressWarnings("unchecked")
    public static synchronized <V> void registerAction(Registry<V> registry, Consumer<Registrar<V>> action) {
        ResourceKey<? extends Registry<?>> key = registry.key();
        if (FIRED.contains(key)) {
            throw new IllegalStateException("Cannot queue registration into " + key + " after RegisterEvent already ran");
        }
        PENDING.computeIfAbsent(key, k -> new ArrayList<>()).add(raw -> action.accept((Registrar<V>) raw));
    }

    // Evaluate all source arguments in the caller. Only the reviewed constructor
    // runs in RegisterEvent, with immutable bridge parameters as its captures.
    public static synchronized <V, A, T extends V> void registerDeferred(
        Registry<V> registry, Identifier id, A argument, Function<A, T> constructor, Consumer<? super T> assigner
    ) {
        registerDeferred(registry, id, () -> constructor.apply(argument), assigner);
    }

    private static synchronized <V, T extends V> void registerDeferred(
        Registry<V> registry,
        Identifier id,
        Supplier<T> factory,
        Consumer<? super T> assigner
    ) {
        registerAction(registry, helper -> {
            T value = factory.get();
            helper.register(id, value);
            if (assigner != null) {
                assigner.accept(value);
            }
        });
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static synchronized void onRegister(RegisterEvent event) {
        ResourceKey<? extends Registry<?>> key = event.getRegistryKey();
        FIRED.add(key);
        List<Consumer<Registrar<Object>>> actions = PENDING.remove(key);
        if (actions == null || actions.isEmpty()) {
            return;
        }
        event.register((ResourceKey<? extends Registry<Object>>) (ResourceKey<?>) key, helper -> {
            Registrar<Object> registrar = helper::register;
            for (Consumer<Registrar<Object>> action : actions) {
                action.accept(registrar);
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
        if (S2C_TYPES.putIfAbsent(type, new ChannelSpec<>(type, codec)) != null) throw new IllegalStateException("Duplicate S2C_TYPES registration");
    }

    public static synchronized <T extends CustomPacketPayload> void registerServerboundPlay(
        CustomPacketPayload.Type<T> type,
        StreamCodec<? super RegistryFriendlyByteBuf, T> codec
    ) {
        if (C2S_TYPES.putIfAbsent(type, new ChannelSpec<>(type, codec)) != null) throw new IllegalStateException("Duplicate C2S_TYPES registration");
    }

    public static synchronized <T extends CustomPacketPayload> void registerClientReceiver(
        CustomPacketPayload.Type<T> type,
        IPayloadHandler<T> handler
    ) {
        if (CLIENT_HANDLERS.putIfAbsent(type, handler) != null) throw new IllegalStateException("Duplicate CLIENT_HANDLERS registration");
    }

    public static synchronized <T extends CustomPacketPayload> void registerServerReceiver(
        CustomPacketPayload.Type<T> type,
        IPayloadHandler<T> handler
    ) {
        if (SERVER_HANDLERS.putIfAbsent(type, handler) != null) throw new IllegalStateException("Duplicate SERVER_HANDLERS registration");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static synchronized void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");
        for (ChannelSpec<?> spec : S2C_TYPES.values()) {
            // Client initializers never run on the dedicated server. Resolve the
            // receiving-side handler only when a client actually handles this payload.
            IPayloadHandler handler = (payload, context) -> {
                IPayloadHandler receiver = java.util.Objects.requireNonNull(CLIENT_HANDLERS.get(spec.type()), "Missing client receiver");
                receiver.handle(payload, context);
            };
            registrar.playToClient((CustomPacketPayload.Type) spec.type(), (StreamCodec) spec.codec(), handler);
        }
        for (ChannelSpec<?> spec : C2S_TYPES.values()) {
            IPayloadHandler handler = java.util.Objects.requireNonNull(SERVER_HANDLERS.get(spec.type()), "Missing server receiver");
            registrar.playToServer((CustomPacketPayload.Type) spec.type(), (StreamCodec) spec.codec(), handler);
        }
    }
}
"""

    private fun renderRuntimeBridge(
        pkg: String,
        modId: String,
        withCreativeTab: Boolean,
        withEntityAttributes: Boolean,
        withSpawnPlacements: Boolean,
        withBiomeModifiers: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("package $pkg;")
        sb.appendLine()
        sb.appendLine("import java.util.ArrayList;")
        sb.appendLine("import java.util.LinkedHashMap;")
        sb.appendLine("import java.util.List;")
        sb.appendLine("import java.util.Map;")
        sb.appendLine("import java.util.function.Consumer;")
        if (withEntityAttributes || withSpawnPlacements || withBiomeModifiers) {
            sb.appendLine("import java.util.function.Supplier;")
        }
        if (withBiomeModifiers) {
            sb.appendLine("import java.util.function.Predicate;")
            sb.appendLine("import com.mojang.serialization.MapCodec;")
            sb.appendLine("import net.minecraft.core.Holder;")
            sb.appendLine("import net.minecraft.resources.Identifier;")
            sb.appendLine("import net.minecraft.world.entity.EntityType;")
            sb.appendLine("import net.minecraft.world.entity.MobCategory;")
            sb.appendLine("import net.minecraft.world.level.biome.Biome;")
            sb.appendLine("import net.minecraft.world.level.biome.MobSpawnSettings;")
            sb.appendLine("import net.neoforged.neoforge.common.world.BiomeModifier;")
            sb.appendLine("import net.neoforged.neoforge.common.world.ModifiableBiomeInfo;")
            sb.appendLine("import net.neoforged.neoforge.registries.NeoForgeRegistries;")
            sb.appendLine("import net.neoforged.neoforge.registries.RegisterEvent;")
        }
        if (withCreativeTab) {
            sb.appendLine("import net.minecraft.resources.ResourceKey;")
            sb.appendLine("import net.minecraft.world.item.CreativeModeTab;")
            sb.appendLine("import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;")
        }
        if (withEntityAttributes) {
            if (!withBiomeModifiers) sb.appendLine("import net.minecraft.world.entity.EntityType;")
            sb.appendLine("import net.minecraft.world.entity.LivingEntity;")
            sb.appendLine("import net.minecraft.world.entity.ai.attributes.AttributeSupplier;")
            sb.appendLine("import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;")
        }
        if (withSpawnPlacements) {
            sb.appendLine("import net.minecraft.world.entity.Entity;")
            if (!withBiomeModifiers && !withEntityAttributes) sb.appendLine("import net.minecraft.world.entity.EntityType;")
            sb.appendLine("import net.minecraft.world.entity.SpawnPlacementType;")
            sb.appendLine("import net.minecraft.world.entity.SpawnPlacements;")
            sb.appendLine("import net.minecraft.world.level.levelgen.Heightmap;")
            sb.appendLine("import net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent;")
        }
        sb.appendLine()
        sb.appendLine("public final class ModporterNeoForgeRuntime {")
        if (withCreativeTab) {
            sb.appendLine("    private static final Map<ResourceKey<CreativeModeTab>, List<Consumer<BuildCreativeModeTabContentsEvent>>> TAB_MODIFIERS = new LinkedHashMap<>();")
        }
        if (withEntityAttributes) {
            sb.appendLine("    private record EntityAttrSpec(Supplier<? extends EntityType<? extends LivingEntity>> type, Supplier<?> attributes) {}")
            sb.appendLine("    private static final List<EntityAttrSpec> ENTITY_ATTRIBUTES = new ArrayList<>();")
        }
        if (withSpawnPlacements) {
            sb.appendLine("    private record SpawnPlacementSpec<T extends Entity>(Supplier<EntityType<T>> type, SpawnPlacementType placement, Heightmap.Types heightmap, SpawnPlacements.SpawnPredicate<T> predicate) {}")
            sb.appendLine("    private static final List<SpawnPlacementSpec<?>> SPAWN_PLACEMENTS = new ArrayList<>();")
        }
        if (withBiomeModifiers) {
            sb.appendLine("    private record BiomeSpawnSpec(Predicate<Holder<Biome>> selector, MobCategory category, Supplier<? extends EntityType<?>> entityType, int weight, int minGroupSize, int maxGroupSize) {}")
            sb.appendLine("    private static final List<BiomeSpawnSpec> BIOME_SPAWNS = new ArrayList<>();")
            sb.appendLine()
            sb.appendLine("    public static final class RuntimeBiomeModifier implements BiomeModifier {")
            sb.appendLine("        public static final RuntimeBiomeModifier INSTANCE = new RuntimeBiomeModifier();")
            sb.appendLine("        public static final MapCodec<RuntimeBiomeModifier> CODEC = MapCodec.unit(INSTANCE);")
            sb.appendLine("        private RuntimeBiomeModifier() {}")
            sb.appendLine("        @Override")
            sb.appendLine("        public void modify(Holder<Biome> biome, Phase phase, ModifiableBiomeInfo.BiomeInfo.Builder builder) {")
            sb.appendLine("            if (phase != Phase.ADD) return;")
            sb.appendLine("            for (BiomeSpawnSpec spec : BIOME_SPAWNS) {")
            sb.appendLine("                if (spec.selector().test(biome)) {")
            sb.appendLine("                    EntityType<?> type = spec.entityType().get();")
            sb.appendLine("                    builder.getMobSpawnSettings().addSpawn(spec.category(), spec.weight(), new MobSpawnSettings.SpawnerData(type, spec.minGroupSize(), spec.maxGroupSize()));")
            sb.appendLine("                }")
            sb.appendLine("            }")
            sb.appendLine("        }")
            sb.appendLine("        @Override")
            sb.appendLine("        public MapCodec<? extends BiomeModifier> codec() { return CODEC; }")
            sb.appendLine("    }")
        }
        sb.appendLine()
        sb.appendLine("    private ModporterNeoForgeRuntime() {}")
        if (withCreativeTab) {
            sb.appendLine()
            sb.appendLine("    public static synchronized void modifyCreativeTab(ResourceKey<CreativeModeTab> tabKey, Consumer<BuildCreativeModeTabContentsEvent> modifier) {")
            sb.appendLine("        TAB_MODIFIERS.computeIfAbsent(tabKey, k -> new ArrayList<>()).add(modifier);")
            sb.appendLine("    }")
            sb.appendLine()
            sb.appendLine("    public static synchronized void onBuildCreativeTabContents(BuildCreativeModeTabContentsEvent event) {")
            sb.appendLine("        List<Consumer<BuildCreativeModeTabContentsEvent>> modifiers = TAB_MODIFIERS.get(event.getTabKey());")
            sb.appendLine("        if (modifiers == null) return;")
            sb.appendLine("        for (Consumer<BuildCreativeModeTabContentsEvent> modifier : modifiers) { modifier.accept(event); }")
            sb.appendLine("    }")
        }
        if (withEntityAttributes) {
            sb.appendLine()
            sb.appendLine("    public static synchronized void registerEntityAttributes(Supplier<? extends EntityType<? extends LivingEntity>> type, Supplier<?> attributes) {")
            sb.appendLine("        ENTITY_ATTRIBUTES.add(new EntityAttrSpec(type, attributes));")
            sb.appendLine("    }")
            sb.appendLine()
            sb.appendLine("    public static synchronized void onEntityAttributeCreation(EntityAttributeCreationEvent event) {")
            sb.appendLine("        for (EntityAttrSpec spec : ENTITY_ATTRIBUTES) {")
            sb.appendLine("            Object raw = spec.attributes().get();")
            sb.appendLine("            AttributeSupplier attrs = raw instanceof AttributeSupplier.Builder b ? b.build() : (AttributeSupplier) raw;")
            sb.appendLine("            event.put(spec.type().get(), attrs);")
            sb.appendLine("        }")
            sb.appendLine("    }")
        }
        if (withSpawnPlacements) {
            sb.appendLine()
            sb.appendLine("    public static synchronized <T extends Entity> void registerSpawnPlacement(Supplier<EntityType<T>> type, SpawnPlacementType placement, Heightmap.Types heightmap, SpawnPlacements.SpawnPredicate<T> predicate) {")
            sb.appendLine("        SPAWN_PLACEMENTS.add(new SpawnPlacementSpec<>(type, placement, heightmap, predicate));")
            sb.appendLine("    }")
            sb.appendLine()
            sb.appendLine("    @SuppressWarnings({\"unchecked\", \"rawtypes\"})")
            sb.appendLine("    public static synchronized void onRegisterSpawnPlacements(RegisterSpawnPlacementsEvent event) {")
            sb.appendLine("        for (SpawnPlacementSpec<?> spec : SPAWN_PLACEMENTS) {")
            sb.appendLine("            event.register((EntityType) spec.type().get(), spec.placement(), spec.heightmap(), (SpawnPlacements.SpawnPredicate) spec.predicate(), RegisterSpawnPlacementsEvent.Operation.REPLACE);")
            sb.appendLine("        }")
            sb.appendLine("    }")
        }
        if (withBiomeModifiers) {
            sb.appendLine()
            sb.appendLine("    public static synchronized void addBiomeSpawn(Predicate<Holder<Biome>> selector, MobCategory category, Supplier<? extends EntityType<?>> entityType, int weight, int minGroupSize, int maxGroupSize) {")
            sb.appendLine("        BIOME_SPAWNS.add(new BiomeSpawnSpec(selector, category, entityType, weight, minGroupSize, maxGroupSize));")
            sb.appendLine("    }")
            sb.appendLine()
            sb.appendLine("    public static synchronized void onRegisterBiomeModifierSerializer(RegisterEvent event) {")
            sb.appendLine("        if (!event.getRegistryKey().equals(NeoForgeRegistries.Keys.BIOME_MODIFIER_SERIALIZERS)) return;")
            sb.appendLine("        event.register(NeoForgeRegistries.Keys.BIOME_MODIFIER_SERIALIZERS, helper -> helper.register(Identifier.fromNamespaceAndPath(\"$modId\", \"modporter_runtime\"), RuntimeBiomeModifier.CODEC));")
            sb.appendLine("    }")
        }
        sb.appendLine("}")
        return sb.toString()
    }

    private fun renderClientRuntimeBridge(pkg: String): String = """package $pkg;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;

public final class ModporterNeoForgeClientRuntime {
    private record EntityRendererSpec<T extends Entity>(
        Supplier<? extends EntityType<? extends T>> type,
        EntityRendererProvider<T> provider
    ) {}

    private static final List<KeyMapping> KEY_MAPPINGS = new ArrayList<>();
    private static final Map<Identifier, PreparableReloadListener> CLIENT_RELOADERS = new LinkedHashMap<>();
    private static final List<EntityRendererSpec<?>> ENTITY_RENDERERS = new ArrayList<>();
    private static final Map<ModelLayerLocation, Supplier<LayerDefinition>> MODEL_LAYERS = new LinkedHashMap<>();

    private ModporterNeoForgeClientRuntime() {}

    public static synchronized KeyMapping registerKeyMapping(KeyMapping mapping) {
        KEY_MAPPINGS.add(mapping);
        return mapping;
    }

    public static synchronized void registerClientReloadListener(Identifier id, PreparableReloadListener listener) {
        if (CLIENT_RELOADERS.putIfAbsent(id, listener) != null) throw new IllegalStateException("Duplicate CLIENT_RELOADERS registration");
    }

    public static synchronized <T extends Entity> void registerEntityRenderer(
        Supplier<? extends EntityType<? extends T>> type,
        EntityRendererProvider<T> provider
    ) {
        ENTITY_RENDERERS.add(new EntityRendererSpec<>(type, provider));
    }

    public static synchronized void registerModelLayer(
        ModelLayerLocation location,
        Supplier<LayerDefinition> provider
    ) {
        if (MODEL_LAYERS.putIfAbsent(location, provider) != null) throw new IllegalStateException("Duplicate MODEL_LAYERS registration");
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

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static synchronized void onRegisterEntityRenderers(EntityRenderersEvent.RegisterRenderers event) {
        for (EntityRendererSpec<?> spec : ENTITY_RENDERERS) {
            event.registerEntityRenderer((EntityType) spec.type().get(), (EntityRendererProvider) spec.provider());
        }
    }

    public static synchronized void onRegisterLayerDefinitions(EntityRenderersEvent.RegisterLayerDefinitions event) {
        for (Map.Entry<ModelLayerLocation, Supplier<LayerDefinition>> entry : MODEL_LAYERS.entrySet()) {
            event.registerLayerDefinition(entry.getKey(), entry.getValue());
        }
    }
}
"""

    companion object {
        val NEOFORGE_MOD_ID_RX = Regex("^[a-z][a-z0-9_]{1,63}$")
    }
}
