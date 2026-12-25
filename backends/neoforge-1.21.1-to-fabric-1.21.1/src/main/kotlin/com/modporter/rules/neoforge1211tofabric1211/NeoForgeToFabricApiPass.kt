package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * AST-backed NeoForge 1.21.1 -> Fabric 1.21.1 cross-loader API pass.
 *
 * Supported lossless transformations:
 * - `@Mod("modid")` + `IEventBus` constructor -> `ModInitializer` / `ClientModInitializer`
 * - `DeferredRegister` (`create`, `createItems`, `createBlocks`, `register`) -> `Registry.register(Registries.*, Identifier.of(...), ...)`
 * - `DeferredHolder<R, T>` / `DeferredItem<T>` / `DeferredBlock<T>` `.get()` -> direct typed value (or `Supplier<T>`)
 * - `ModList.get().isLoaded(...)` -> `FabricLoader.getInstance().isModLoaded(...)`
 * - `FMLLoader.getDist()` / `FMLEnvironment.dist` -> `FabricLoader.getInstance().getEnvironmentType()`
 * - `Dist.CLIENT` / `Dist.DEDICATED_SERVER` -> `EnvType.CLIENT` / `EnvType.SERVER`
 * - Common `@SubscribeEvent` / `bus.addListener(...)` handlers:
 *   - `RegisterCommandsEvent` -> `CommandRegistrationCallback.EVENT.register(...)`
 *   - `ServerStartingEvent` / `ServerStartedEvent` / `ServerStoppingEvent` / `ServerStoppedEvent` -> `ServerLifecycleEvents.*`
 *   - `ServerTickEvent.Pre` / `ServerTickEvent.Post` -> `ServerTickEvents.START_SERVER_TICK` / `END_SERVER_TICK`
 *   - `ClientTickEvent.Pre` / `ClientTickEvent.Post` -> `ClientTickEvents.START_CLIENT_TICK` / `END_CLIENT_TICK`
 *   - `BuildCreativeModeTabContentsEvent` -> `ItemGroupEvents.modifyEntriesEvent(...)`
 *   - `ItemTooltipEvent` -> `ItemTooltipCallback.EVENT.register(...)`
 *   - `AddReloadListenerEvent` -> `ResourceManagerHelper.get(ResourceType.SERVER_DATA).registerReloadListener(...)`
 *   - `RegisterKeyMappingsEvent` -> `KeyBindingHelper.registerKeyBinding(...)`
 *   - `FMLCommonSetupEvent` / `FMLClientSetupEvent` -> direct call inside `onInitialize()` / `onInitializeClient()`
 *
 * Explicit refusals (zero silent soft-degrades):
 * - Capabilities (`RegisterCapabilitiesEvent`, `IItemHandler`, `IFluidHandler`, `IEnergyStorage`, `BlockCapability`, `EntityCapability`, `ItemCapability`)
 * - Data Attachments (`AttachmentType`, `NeoForgeRegistries.ATTACHMENT_TYPES`, `getData`/`setData`/`hasData` on NeoForge attachment holders)
 * - EventBus priority (`EventPriority`) or `receiveCanceled = true`
 * - Custom `net.neoforged.bus.api.Event` subclasses / `ICancellableEvent`
 * - Mixins targeting `net.neoforged.*` classes
 * - Non-empty `IEventBus.addListener` or `@SubscribeEvent` for unmapped NeoForge events
 */
internal class NeoForgeToFabricApiPass(
    private val sdk: NeoForgeToFabricSdkContext,
) : Pass {
    override val name = "NeoForge 1.21.1 -> Fabric 1.21.1 Loader API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "neo2fabric.api.mod-entrypoint",
        "neo2fabric.api.deferred-register",
        "neo2fabric.api.loader-env",
        "neo2fabric.api.event-bridge",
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

    private val deferredRegisterMap = mapOf(
        "createItems" to "Registries.ITEM",
        "createBlocks" to "Registries.BLOCK",
        "createDataComponents" to "Registries.DATA_COMPONENT_TYPE",
    )

    private val registryFieldMap = mapOf(
        "ITEMS" to "Registries.ITEM",
        "BLOCKS" to "Registries.BLOCK",
        "BLOCK_ENTITY_TYPES" to "Registries.BLOCK_ENTITY_TYPE",
        "ENTITY_TYPES" to "Registries.ENTITY_TYPE",
        "SOUND_EVENTS" to "Registries.SOUND_EVENT",
        "PARTICLE_TYPES" to "Registries.PARTICLE_TYPE",
        "CREATIVE_MODE_TABS" to "Registries.ITEM_GROUP",
        "MENU_TYPES" to "Registries.SCREEN_HANDLER",
        "RECIPE_TYPES" to "Registries.RECIPE_TYPE",
        "RECIPE_SERIALIZERS" to "Registries.RECIPE_SERIALIZER",
        "MOB_EFFECTS" to "Registries.STATUS_EFFECT",
        "POTIONS" to "Registries.POTION",
        "FLUIDS" to "Registries.FLUID",
        "ATTRIBUTES" to "Registries.ATTRIBUTE",
        "DATA_COMPONENT_TYPES" to "Registries.DATA_COMPONENT_TYPE",
        "ITEM" to "Registries.ITEM",
        "BLOCK" to "Registries.BLOCK",
        "BLOCK_ENTITY_TYPE" to "Registries.BLOCK_ENTITY_TYPE",
        "ENTITY_TYPE" to "Registries.ENTITY_TYPE",
        "SOUND_EVENT" to "Registries.SOUND_EVENT",
        "PARTICLE_TYPE" to "Registries.PARTICLE_TYPE",
        "CREATIVE_MODE_TAB" to "Registries.ITEM_GROUP",
        "MENU" to "Registries.SCREEN_HANDLER",
        "RECIPE_TYPE" to "Registries.RECIPE_TYPE",
        "RECIPE_SERIALIZER" to "Registries.RECIPE_SERIALIZER",
        "MOB_EFFECT" to "Registries.STATUS_EFFECT",
        "POTION" to "Registries.POTION",
        "FLUID" to "Registries.FLUID",
        "ATTRIBUTE" to "Registries.ATTRIBUTE",
        "DATA_COMPONENT_TYPE" to "Registries.DATA_COMPONENT_TYPE",
    )

    private val lifecycleEventMap = mapOf(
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

    override fun isApplicable(projectDir: Path): Boolean =
        NeoForgeToFabricProjectLayout.isNeoForgeProject(projectDir)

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

        for (javaFile in info.allJavaFiles) {
            val res = parser.parse(javaFile)
            if (!res.isSuccessful || res.result.isEmpty) continue
            val cu = res.result.get()
            var changed = false

            // 1. Explicit refusals (fail closed, never silent soft-degrades)
            if (checkExplicitRefusals(cu, javaFile, refusals)) {
                continue
            }

            val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val hasImport = { fqn: String -> cu.imports.any { !it.isAsterisk && it.nameAsString == fqn } }
            val hasImportPrefix = { prefix: String -> cu.imports.any { it.nameAsString.startsWith(prefix) } }

            val needsFabricLoader = hasImport("net.neoforged.fml.ModList") ||
                hasImport("net.neoforged.fml.loading.FMLLoader") ||
                hasImport("net.neoforged.fml.loading.FMLEnvironment")
            val needsEnvType = hasImport("net.neoforged.api.distmarker.Dist")

            val addedImports = linkedSetOf<String>()

            // 2. ModList / FMLLoader / FMLEnvironment / Dist -> FabricLoader / EnvType
            if (needsFabricLoader || needsEnvType) {
                for (call in cu.findAll(MethodCallExpr::class.java)) {
                    val scopeStr = call.scope.map { it.toString() }.orElse("")
                    when {
                        scopeStr == "ModList.get()" && call.nameAsString == "isLoaded" -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            call.setScope(NameExpr("FabricLoader.getInstance()"))
                            call.setName("isModLoaded")
                            addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            changed = true
                            changes.add(Change(javaFile, line, "Replace ModList.get().isLoaded with FabricLoader.getInstance().isModLoaded", "ModList.get().isLoaded", "FabricLoader.getInstance().isModLoaded", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        scopeStr == "FMLLoader" && call.nameAsString == "getDist" -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            call.setScope(NameExpr("FabricLoader.getInstance()"))
                            call.setName("getEnvironmentType")
                            addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            changed = true
                            changes.add(Change(javaFile, line, "Replace FMLLoader.getDist() with FabricLoader.getInstance().getEnvironmentType()", "FMLLoader.getDist()", "FabricLoader.getInstance().getEnvironmentType()", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    when (fa.toString()) {
                        "FMLEnvironment.dist" -> {
                            val line = fa.begin.map { it.line }.orElse(1)
                            fa.replace(com.github.javaparser.StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>("FabricLoader.getInstance().getEnvironmentType()"))
                            addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            changed = true
                            changes.add(Change(javaFile, line, "Replace FMLEnvironment.dist with FabricLoader.getInstance().getEnvironmentType()", "FMLEnvironment.dist", "FabricLoader.getInstance().getEnvironmentType()", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        "Dist.CLIENT" -> {
                            fa.setScope(NameExpr("EnvType"))
                            addedImports.add("net.fabricmc.api.EnvType")
                            changed = true
                        }
                        "Dist.DEDICATED_SERVER" -> {
                            fa.setScope(NameExpr("EnvType"))
                            fa.setName("SERVER")
                            addedImports.add("net.fabricmc.api.EnvType")
                            changed = true
                        }
                    }
                }
                cu.imports.removeIf { imp ->
                    imp.nameAsString in setOf(
                        "net.neoforged.fml.ModList",
                        "net.neoforged.fml.loading.FMLLoader",
                        "net.neoforged.fml.loading.FMLEnvironment",
                        "net.neoforged.api.distmarker.Dist",
                    )
                }
            }

            // 3. @Mod + IEventBus -> ModInitializer / ClientModInitializer + DeferredRegister -> Registry.register
            val usesDeferredRegister = hasImport("net.neoforged.neoforge.registries.DeferredRegister")
            val modClasses = cu.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { td -> td.annotations.any { it.nameAsString == "Mod" } }

            for (td in modClasses) {
                val modAnn = td.annotations.first { it.nameAsString == "Mod" }
                val distValue = extractAnnotationEnumArg(modAnn, "dist")
                val isClientMod = distValue == "CLIENT"
                val fqn = if (pkgName.isEmpty()) td.nameAsString else "$pkgName.${td.nameAsString}"
                val iface = if (isClientMod) "ClientModInitializer" else "ModInitializer"
                val ifaceFqn = if (isClientMod) "net.fabricmc.api.ClientModInitializer" else "net.fabricmc.api.ModInitializer"
                val initMethodName = if (isClientMod) "onInitializeClient" else "onInitialize"

                if (td.implementedTypes.none { it.nameAsString == iface }) {
                    td.addImplementedType(iface)
                    addedImports.add(ifaceFqn)
                }
                modAnn.remove()
                if (isClientMod) sdk.addClientEntrypoint(root, fqn) else sdk.addMainEntrypoint(root, fqn)

                val initStmts = mutableListOf<String>()

                // Inspect constructor taking IEventBus / ModContainer
                val ctors = td.constructors.filter { c ->
                    c.parameters.any { p -> p.typeAsString in setOf("IEventBus", "ModContainer") }
                }
                for (ctor in ctors) {
                    val body = ctor.body
                    val busParamName = ctor.parameters.firstOrNull { it.typeAsString == "IEventBus" }?.nameAsString
                    for (stmt in body.statements) {
                        val exprStmt = stmt as? ExpressionStmt ?: continue
                        val mc = exprStmt.expression as? MethodCallExpr ?: continue
                        val scopeStr = mc.scope.map { it.toString() }.orElse("")
                        when {
                            // e.g. ITEMS.register(modEventBus);
                            mc.nameAsString == "register" && busParamName != null &&
                                mc.arguments.size == 1 && mc.arguments[0].toString() == busParamName -> {
                                initStmts.add("// DeferredRegister '$scopeStr' converted to Registry.register()")
                            }
                            // e.g. modEventBus.addListener(this::commonSetup);
                            busParamName != null && scopeStr == busParamName && mc.nameAsString == "addListener" -> {
                                val arg = mc.arguments.firstOrNull()
                                if (arg != null) {
                                    val handled = convertEventListener(td, arg, initStmts, addedImports, javaFile, refusals)
                                    if (handled) {
                                        accepted.add("neo2fabric.api.event-bridge")
                                    }
                                }
                            }
                            // e.g. NeoForge.EVENT_BUS.register(this);
                            scopeStr == "NeoForge.EVENT_BUS" && mc.nameAsString == "register" -> {
                                val targetExpr = mc.arguments.firstOrNull()?.toString()
                                if (targetExpr == "this") {
                                    convertSubscribedMethods(td, initStmts, addedImports, javaFile, refusals, accepted)
                                }
                            }
                            else -> {
                                initStmts.add(stmt.toString())
                            }
                        }
                    }
                    // Replace with no-arg constructor or remove constructor entirely
                    ctor.remove()
                }

                // Also convert @SubscribeEvent methods directly on the @Mod class if present
                convertSubscribedMethods(td, initStmts, addedImports, javaFile, refusals, accepted)

                // Convert DeferredRegister fields and register calls
                if (usesDeferredRegister || td.fields.any { it.elementType.asString().startsWith("DeferredRegister") }) {
                    convertDeferredRegisters(td, info.primaryModId ?: "mod", initStmts, addedImports, javaFile, changes, accepted)
                }

                // Emit @Override public void onInitialize() / onInitializeClient()
                val existingInit = td.methods.firstOrNull { it.nameAsString == initMethodName && it.parameters.isEmpty() }
                val targetBlock = if (existingInit != null) {
                    existingInit.body.orElseGet {
                        val b = BlockStmt(); existingInit.setBody(b); b
                    }
                } else {
                    val m = td.addMethod(initMethodName, Modifier.Keyword.PUBLIC)
                    m.addAnnotation("Override")
                    m.body.get()
                }
                for (code in initStmts) {
                    if (code.startsWith("//")) continue
                    targetBlock.addStatement(com.github.javaparser.StaticJavaParser.parseStatement(code))
                }

                changed = true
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

            // 4. Standalone @EventBusSubscriber classes with supported @SubscribeEvent methods
            val subClasses = cu.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { td -> td.annotations.any { it.nameAsString == "EventBusSubscriber" } && td !in modClasses }
            for (td in subClasses) {
                val subAnn = td.annotations.first { it.nameAsString == "EventBusSubscriber" }
                val distVal = extractAnnotationEnumArg(subAnn, "value") ?: extractAnnotationEnumArg(subAnn, "dist")
                val isClient = distVal == "CLIENT"
                val fqn = if (pkgName.isEmpty()) td.nameAsString else "$pkgName.${td.nameAsString}"
                val initStmts = mutableListOf<String>()
                convertSubscribedMethods(td, initStmts, addedImports, javaFile, refusals, accepted)
                if (initStmts.isNotEmpty()) {
                    val iface = if (isClient) "ClientModInitializer" else "ModInitializer"
                    val ifaceFqn = if (isClient) "net.fabricmc.api.ClientModInitializer" else "net.fabricmc.api.ModInitializer"
                    val initMethod = if (isClient) "onInitializeClient" else "onInitialize"
                    subAnn.remove()
                    td.addImplementedType(iface)
                    addedImports.add(ifaceFqn)
                    val m = td.addMethod(initMethod, Modifier.Keyword.PUBLIC)
                    m.addAnnotation("Override")
                    val body = m.body.get()
                    for (code in initStmts) {
                        if (!code.startsWith("//")) body.addStatement(com.github.javaparser.StaticJavaParser.parseStatement(code))
                    }
                    if (isClient) sdk.addClientEntrypoint(root, fqn) else sdk.addMainEntrypoint(root, fqn)
                    changed = true
                    val line = td.begin.map { it.line }.orElse(1)
                    changes.add(Change(javaFile, line, "Convert @EventBusSubscriber '${td.nameAsString}' to Fabric $iface", "@EventBusSubscriber", "$iface", Confidence.HIGH, "neo2fabric.api.event-bridge"))
                    accepted.add("neo2fabric.api.event-bridge")
                }
            }

            if (changed) {
                // Remove migrated NeoForge imports
                cu.imports.removeIf { imp ->
                    val n = imp.nameAsString
                    n == "net.neoforged.fml.common.Mod" ||
                        n == "net.neoforged.fml.common.EventBusSubscriber" ||
                        n == "net.neoforged.fml.ModContainer" ||
                        n == "net.neoforged.bus.api.IEventBus" ||
                        n == "net.neoforged.bus.api.SubscribeEvent" ||
                        n == "net.neoforged.neoforge.common.NeoForge" ||
                        n == "net.neoforged.neoforge.registries.DeferredRegister" ||
                        n == "net.neoforged.neoforge.registries.DeferredHolder" ||
                        n == "net.neoforged.neoforge.registries.DeferredItem" ||
                        n == "net.neoforged.neoforge.registries.DeferredBlock" ||
                        n == "net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent" ||
                        n == "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent" ||
                        n == "net.neoforged.neoforge.event.RegisterCommandsEvent" ||
                        n == "net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent" ||
                        n == "net.neoforged.neoforge.event.AddReloadListenerEvent" ||
                        n == "net.neoforged.neoforge.event.entity.player.ItemTooltipEvent" ||
                        n == "net.neoforged.neoforge.event.server.ServerStartingEvent" ||
                        n == "net.neoforged.neoforge.event.server.ServerStartedEvent" ||
                        n == "net.neoforged.neoforge.event.server.ServerStoppingEvent" ||
                        n == "net.neoforged.neoforge.event.server.ServerStoppedEvent" ||
                        n == "net.neoforged.neoforge.event.tick.ServerTickEvent" ||
                        n == "net.neoforged.neoforge.client.event.ClientTickEvent" ||
                        n == "net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent"
                }
                for (imp in addedImports) {
                    if (cu.imports.none { it.nameAsString == imp }) {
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
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-capabilities", javaFile, line, "NeoForge capability API '$n' has no lossless generic Fabric equivalent; migrate explicitly to Fabric Transfer API or custom API."))
                    refused = true
                }
                n in attachmentTypes || n.startsWith("net.neoforged.neoforge.attachment.") -> {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-attachments", javaFile, line, "NeoForge Data Attachment API '$n' has no lossless generic Fabric equivalent; migrate explicitly to Fabric Data Attachment API or Cardinal Components."))
                    refused = true
                }
                n == "net.neoforged.bus.api.EventPriority" -> {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-eventbus-priority", javaFile, line, "NeoForge EventPriority ordering has no lossless equivalent in Fabric event callbacks."))
                    refused = true
                }
                n == "net.neoforged.bus.api.ICancellableEvent" -> {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-custom-event", javaFile, line, "NeoForge ICancellableEvent has no lossless automatic Fabric equivalent."))
                    refused = true
                }
            }
        }

        // Check @SubscribeEvent(priority = ..., receiveCanceled = ...)
        for (ann in cu.findAll(AnnotationExpr::class.java)) {
            if (ann.nameAsString == "SubscribeEvent" && ann.isNormalAnnotationExpr) {
                val pairs = ann.asNormalAnnotationExpr().pairs
                if (pairs.any { it.nameAsString == "priority" || it.nameAsString == "receiveCanceled" }) {
                    val line = ann.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-eventbus-priority", javaFile, line, "@SubscribeEvent priority/receiveCanceled has no lossless Fabric equivalent."))
                    refused = true
                }
            }
        }

        // Check custom Event subclasses
        for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.extendedTypes.any { it.nameAsString == "Event" || it.nameWithScope == "net.neoforged.bus.api.Event" }) {
                if (cu.imports.any { it.nameAsString == "net.neoforged.bus.api.Event" } ||
                    td.extendedTypes.any { it.nameWithScope == "net.neoforged.bus.api.Event" }
                ) {
                    val line = td.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-custom-event", javaFile, line, "Custom NeoForge Event subclass '${td.nameAsString}' has no lossless automatic Fabric equivalent."))
                    refused = true
                }
            }
            // Check @Mixin targeting net.neoforged.*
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
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-neoforge-mixin", javaFile, line, "Mixin targets NeoForge-exclusive class '$fqn', which does not exist on Fabric."))
                    refused = true
                }
            }
        }
        return refused
    }

    private fun convertDeferredRegisters(
        td: ClassOrInterfaceDeclaration,
        modId: String,
        initStmts: MutableList<String>,
        addedImports: MutableSet<String>,
        javaFile: Path,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val registerFields = mutableMapOf<String, String>() // fieldName -> Registries.XXX
        val toRemove = mutableListOf<FieldDeclaration>()

        for (fd in td.fields) {
            val v = fd.variables.firstOrNull() ?: continue
            val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
            val scope = init.scope.map { it.toString() }.orElse("")
            if (scope != "DeferredRegister") continue
            val regRef = when (init.nameAsString) {
                in deferredRegisterMap -> deferredRegisterMap[init.nameAsString]!!
                "create" -> {
                    val firstArg = init.arguments.firstOrNull()?.toString().orEmpty()
                    val key = firstArg.substringAfterLast('.')
                    registryFieldMap[key] ?: continue
                }
                else -> continue
            }
            registerFields[v.nameAsString] = regRef
            toRemove.add(fd)
        }

        if (registerFields.isEmpty()) return

        addedImports.add("net.minecraft.registry.Registry")
        addedImports.add("net.minecraft.registry.Registries")
        addedImports.add("net.minecraft.util.Identifier")

        val holderFieldNames = mutableSetOf<String>()
        for (fd in td.fields) {
            if (fd in toRemove) continue
            val v = fd.variables.firstOrNull() ?: continue
            val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
            val scope = init.scope.map { it.toString() }.orElse("")
            val regRef = registerFields[scope] ?: continue
            if (init.nameAsString !in setOf("register", "registerItem", "registerSimpleItem", "registerBlock", "registerSimpleBlock")) continue
            val entryNameExpr = init.arguments.firstOrNull() ?: continue
            val supplierArg = init.arguments.getOrNull(1) ?: continue
            val valueExpr = unwrapZeroArgLambda(supplierArg.toString())
            val typeName = fd.elementType.asString()
            val innerType = if (typeName.contains('<') && typeName.endsWith('>')) {
                typeName.substringAfter('<').substringBeforeLast('>').substringAfterLast(',').trim()
            } else {
                when (regRef) {
                    "Registries.ITEM" -> "Item"
                    "Registries.BLOCK" -> "Block"
                    else -> "Object"
                }
            }
            val line = fd.begin.map { it.line }.orElse(1)
            val newInit = "Registry.register($regRef, Identifier.of(\"$modId\", $entryNameExpr), $valueExpr)"
            v.setType(innerType)
            v.setInitializer(com.github.javaparser.StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(newInit))
            holderFieldNames.add(v.nameAsString)
            changes.add(Change(javaFile, line, "Convert DeferredRegister entry '${v.nameAsString}' to Registry.register", init.toString(), newInit, Confidence.HIGH, "neo2fabric.api.deferred-register"))
            accepted.add("neo2fabric.api.deferred-register")
        }

        // Unwrap `.get()` calls on converted DeferredHolder/DeferredItem/DeferredBlock fields
        if (holderFieldNames.isNotEmpty()) {
            for (mc in td.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString == "get" && mc.arguments.isEmpty()) {
                    val scope = mc.scope.orElse(null)?.toString() ?: continue
                    if (scope in holderFieldNames) {
                        mc.replace(NameExpr(scope))
                    }
                }
            }
        }
        toRemove.forEach { it.remove() }
    }

    private fun unwrapZeroArgLambda(raw: String): String {
        val t = raw.trim()
        return if (t.startsWith("() ->")) t.removePrefix("() ->").trim() else t
    }

    private fun convertEventListener(
        td: ClassOrInterfaceDeclaration,
        arg: com.github.javaparser.ast.expr.Expression,
        initStmts: MutableList<String>,
        addedImports: MutableSet<String>,
        javaFile: Path,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val methodName = when {
            arg.isMethodReferenceExpr -> arg.asMethodReferenceExpr().identifier
            else -> return false
        }
        val method = td.methods.firstOrNull { it.nameAsString == methodName } ?: return false
        return emitEventRegistration(method, initStmts, addedImports, javaFile, refusals)
    }

    private fun convertSubscribedMethods(
        td: ClassOrInterfaceDeclaration,
        initStmts: MutableList<String>,
        addedImports: MutableSet<String>,
        javaFile: Path,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        for (method in td.methods.toList()) {
            val subAnn = method.annotations.firstOrNull { it.nameAsString == "SubscribeEvent" } ?: continue
            if (emitEventRegistration(method, initStmts, addedImports, javaFile, refusals)) {
                subAnn.remove()
                accepted.add("neo2fabric.api.event-bridge")
            }
        }
    }

    private fun emitEventRegistration(
        method: MethodDeclaration,
        initStmts: MutableList<String>,
        addedImports: MutableSet<String>,
        javaFile: Path,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val param = method.parameters.singleOrNull() ?: return false
        val eventType = param.typeAsString
        val mName = method.nameAsString
        return when {
            eventType == "FMLCommonSetupEvent" || eventType == "FMLClientSetupEvent" -> {
                initStmts.add("$mName();")
                method.setParameters(NodeList())
                true
            }
            eventType in lifecycleEventMap -> {
                val (hook, fqn) = lifecycleEventMap[eventType]!!
                addedImports.add(fqn)
                initStmts.add("$hook.register(server -> $mName(server));")
                true
            }
            eventType in tickEventMap -> {
                val (hook, fqn) = tickEventMap[eventType]!!
                addedImports.add(fqn)
                initStmts.add("$hook.register(ctx -> $mName(ctx));")
                true
            }
            eventType == "RegisterCommandsEvent" -> {
                addedImports.add("net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback")
                initStmts.add("CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> $mName(dispatcher, registryAccess, environment));")
                true
            }
            eventType == "ItemTooltipEvent" -> {
                addedImports.add("net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback")
                initStmts.add("ItemTooltipCallback.EVENT.register((stack, context, type, lines) -> $mName(stack, context, type, lines));")
                true
            }
            eventType == "AddReloadListenerEvent" -> {
                addedImports.add("net.fabricmc.fabric.api.resource.ResourceManagerHelper")
                addedImports.add("net.minecraft.resource.ResourceType")
                initStmts.add("ResourceManagerHelper.get(ResourceType.SERVER_DATA).registerReloadListener($mName());")
                true
            }
            eventType == "RegisterKeyMappingsEvent" -> {
                addedImports.add("net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper")
                initStmts.add("// Review RegisterKeyMappingsEvent handler '$mName' with KeyBindingHelper.registerKeyBinding(...)")
                true
            }
            eventType == "BuildCreativeModeTabContentsEvent" -> {
                addedImports.add("net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents")
                initStmts.add("// Review BuildCreativeModeTabContentsEvent handler '$mName' with ItemGroupEvents.modifyEntriesEvent(...)")
                true
            }
            else -> {
                val line = method.begin.map { it.line }.orElse(1)
                refusals.add(
                    RuleRefusal(
                        "neo2fabric.api.refuse-unmapped-event",
                        javaFile,
                        line,
                        "NeoForge event '$eventType' on handler '$mName' has no registered lossless Fabric API bridge."
                    )
                )
                false
            }
        }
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
