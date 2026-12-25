package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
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
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * AST-backed NeoForge 1.21.1 -> Fabric 1.21.1 cross-loader API pass (order 30, runs AFTER Mojang->Yarn mappings).
 *
 * Supported lossless transformations:
 * - `@Mod("modid")` + `IEventBus` constructor -> `ModInitializer` / `ClientModInitializer`
 * - `DeferredRegister` in `@Mod` OR helper classes (`create`, `createItems`, `createBlocks`, `createDataComponents`,
 *   `register`, `registerSimpleItem`, `registerItem`, `registerSimpleBlock`, `registerBlock`, `registerSimpleBlockItem`)
 *   -> `Registry.register(Registries.*, Identifier.of(...), ...)` + helper `register()` trigger + cross-file `.get()` unwrapping
 * - `ModList.get().isLoaded(...)`, `FMLLoader.getDist()`, `FMLEnvironment.dist`, `Dist.CLIENT`/`DEDICATED_SERVER`
 * - `@SubscribeEvent` / `bus.addListener(...)` handlers with full signature AND `event.get*()` body rewrites:
 *   - `FMLCommonSetupEvent` / `FMLClientSetupEvent` (including `event.enqueueWork(...)`)
 *   - `ServerStartingEvent` / `ServerStartedEvent` / `ServerStoppingEvent` / `ServerStoppedEvent`
 *   - `ServerTickEvent.Pre` / `ServerTickEvent.Post`
 *   - `ClientTickEvent.Pre` / `ClientTickEvent.Post`
 *   - `RegisterCommandsEvent`
 *   - `ItemTooltipEvent`
 *   - `RegisterKeyMappingsEvent`
 *   - `BuildCreativeModeTabContentsEvent` (lossless `if (event.getTabKey() == X) { event.accept(...); }` shape)
 *
 * Explicit refusals (fail closed, zero silent soft-degrades):
 * - Capabilities, Data Attachments, EventPriority / receiveCanceled, custom Event / ICancellableEvent,
 *   Mixins targeting `net.neoforged.*`, unmapped NeoForge events, and unmapped `event.*` calls.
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
        "createEntities" to "Registries.ENTITY_TYPE",
    )

    private val registryFieldMap = mapOf(
        // Mojang / Yarn registry field names -> Yarn Registries.<FIELD>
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

    private class ParsedUnit(
        val file: Path,
        val cu: CompilationUnit,
        var refused: Boolean = false,
        var changed: Boolean = false,
        val addedImports: MutableSet<String> = linkedSetOf(),
        val migratedNeoImports: MutableSet<String> = linkedSetOf(),
    )

    private data class DeferredRegInfo(
        val registryRef: String,
        val modIdExpr: String,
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
            val u = ParsedUnit(javaFile, cu)
            if (checkExplicitRefusals(cu, javaFile, refusals)) {
                u.refused = true
            }
            units.add(u)
        }

        val defaultModIdExpr = "\"${info.primaryModId ?: "mod"}\""

        // =========================================================================
        // PHASE A: Convert DeferredRegister in ALL classes (@Mod + helper classes)
        // and collect cross-file holder/register registries!
        // =========================================================================
        val convertedRegisterClasses = linkedMapOf<Pair<String, String>, String>() // (ClassSimple, regField) -> ClassSimple
        val convertedHoldersByClass = linkedMapOf<String, MutableSet<String>>() // ClassSimple -> set of holder field names
        val convertedHoldersByFqn = linkedMapOf<String, MutableSet<String>>() // ClassFqn -> set of holder field names

        for (u in units) {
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
                        )
                    )
                    val clsSimple = td.nameAsString
                    val clsFqn = enclosingClassJvmFqn(pkgName, td)
                    for (rf in res.regFieldNames) {
                        convertedRegisterClasses[clsSimple to rf] = clsSimple
                    }
                    if (res.holderFieldNames.isNotEmpty()) {
                        convertedHoldersByClass.computeIfAbsent(clsSimple) { linkedSetOf() }.addAll(res.holderFieldNames)
                        convertedHoldersByFqn.computeIfAbsent(clsFqn) { linkedSetOf() }.addAll(res.holderFieldNames)
                    }
                }
            }
        }

        // =========================================================================
        // PHASE B: Loader env checks, @Mod entrypoints, @EventBusSubscriber, events,
        // and cross-file DeferredHolder .get() unwrapping
        // =========================================================================
        for (u in units) {
            if (u.refused) continue
            val cu = u.cu
            val javaFile = u.file
            val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val hasImport = { fqn: String -> cu.imports.any { !it.isAsterisk && it.nameAsString == fqn } }
            val hasImportPrefix = { prefix: String -> cu.imports.any { it.nameAsString.startsWith(prefix) } }

            // 1. ModList / FMLLoader / FMLEnvironment / Dist -> FabricLoader / EnvType
            val needsFabricLoader = hasImport("net.neoforged.fml.ModList") ||
                hasImport("net.neoforged.fml.loading.FMLLoader") ||
                hasImport("net.neoforged.fml.loading.FMLEnvironment")
            val needsEnvType = hasImport("net.neoforged.api.distmarker.Dist")
            if (needsFabricLoader || needsEnvType) {
                for (call in cu.findAll(MethodCallExpr::class.java)) {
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
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    when (fa.toString()) {
                        "FMLEnvironment.dist" -> {
                            val line = fa.begin.map { it.line }.orElse(1)
                            fa.replace(StaticJavaParser.parseExpression<Expression>("FabricLoader.getInstance().getEnvironmentType()"))
                            u.addedImports.add("net.fabricmc.loader.api.FabricLoader")
                            u.migratedNeoImports.add("net.neoforged.fml.loading.FMLEnvironment")
                            u.changed = true
                            changes.add(Change(javaFile, line, "Replace FMLEnvironment.dist with FabricLoader.getInstance().getEnvironmentType()", "FMLEnvironment.dist", "FabricLoader.getInstance().getEnvironmentType()", Confidence.HIGH, "neo2fabric.api.loader-env"))
                            accepted.add("neo2fabric.api.loader-env")
                        }
                        "Dist.CLIENT" -> {
                            fa.setScope(NameExpr("EnvType"))
                            u.addedImports.add("net.fabricmc.api.EnvType")
                            u.migratedNeoImports.add("net.neoforged.api.distmarker.Dist")
                            u.changed = true
                        }
                        "Dist.DEDICATED_SERVER" -> {
                            fa.setScope(NameExpr("EnvType"))
                            fa.setName("SERVER")
                            u.addedImports.add("net.fabricmc.api.EnvType")
                            u.migratedNeoImports.add("net.neoforged.api.distmarker.Dist")
                            u.changed = true
                        }
                    }
                }
            }

            // 2. @Mod classes -> ModInitializer / ClientModInitializer
            val modClasses = cu.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { td -> td.annotations.any { it.nameAsString == "Mod" } }

            for (td in modClasses) {
                val modAnn = td.annotations.first { it.nameAsString == "Mod" }
                val distValue = extractAnnotationEnumArg(modAnn, "dist")
                val isClientMod = distValue == "CLIENT"
                val fqn = enclosingClassJvmFqn(pkgName, td)
                val iface = if (isClientMod) "ClientModInitializer" else "ModInitializer"
                val ifaceFqn = if (isClientMod) "net.fabricmc.api.ClientModInitializer" else "net.fabricmc.api.ModInitializer"
                val initMethodName = if (isClientMod) "onInitializeClient" else "onInitialize"

                if (td.implementedTypes.none { it.nameAsString == iface }) {
                    td.addImplementedType(iface)
                    u.addedImports.add(ifaceFqn)
                }
                modAnn.remove()
                u.migratedNeoImports.add("net.neoforged.fml.common.Mod")
                if (isClientMod) sdk.addClientEntrypoint(root, fqn) else sdk.addMainEntrypoint(root, fqn)

                val initStmts = mutableListOf<String>()
                val ownRegNames = convertedRegisterClasses.keys.filter { it.first == td.nameAsString }.map { it.second }.toSet()

                val ctors = td.constructors.filter { c ->
                    c.parameters.any { p -> p.typeAsString in setOf("IEventBus", "ModContainer") }
                }
                for (ctor in ctors) {
                    val busParamName = ctor.parameters.firstOrNull { it.typeAsString == "IEventBus" }?.nameAsString
                    u.migratedNeoImports.add("net.neoforged.bus.api.IEventBus")
                    u.migratedNeoImports.add("net.neoforged.fml.ModContainer")
                    for (stmt in ctor.body.statements) {
                        val exprStmt = stmt as? ExpressionStmt
                        val mc = exprStmt?.expression as? MethodCallExpr
                        if (mc != null) {
                            val scopeStr = mc.scope.map { it.toString() }.orElse("")
                            when {
                                // e.g. ITEMS.register(modEventBus); or ModItems.ITEMS.register(modEventBus);
                                mc.nameAsString == "register" && busParamName != null &&
                                    mc.arguments.size == 1 && mc.arguments[0].toString() == busParamName -> {
                                    if (scopeStr in ownRegNames) {
                                        // Same @Mod class: static initializers already execute on entrypoint class load
                                    } else if (scopeStr.contains('.')) {
                                        val ownerCls = scopeStr.substringBeforeLast('.')
                                        val fieldName = scopeStr.substringAfterLast('.')
                                        if ((ownerCls to fieldName) in convertedRegisterClasses) {
                                            initStmts.add("$ownerCls.register();")
                                        } else {
                                            initStmts.add("$ownerCls.register();")
                                        }
                                    } else {
                                        // DeferredRegister in same class already handled
                                    }
                                    continue
                                }
                                // e.g. modEventBus.addListener(this::commonSetup);
                                busParamName != null && scopeStr == busParamName && mc.nameAsString == "addListener" -> {
                                    val arg = mc.arguments.firstOrNull()
                                    if (arg != null && convertEventListener(td, arg, initStmts, u.addedImports, u.migratedNeoImports, javaFile, refusals)) {
                                        accepted.add("neo2fabric.api.event-bridge")
                                    } else if (arg != null) {
                                        val line = mc.begin.map { it.line }.orElse(1)
                                        refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported modEventBus.addListener(...) expression: $mc"))
                                    }
                                    continue
                                }
                                // e.g. NeoForge.EVENT_BUS.addListener(this::onTick);
                                scopeStr == "NeoForge.EVENT_BUS" && mc.nameAsString == "addListener" -> {
                                    u.migratedNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                                    val arg = mc.arguments.firstOrNull()
                                    if (arg != null && convertEventListener(td, arg, initStmts, u.addedImports, u.migratedNeoImports, javaFile, refusals)) {
                                        accepted.add("neo2fabric.api.event-bridge")
                                    } else if (arg != null) {
                                        val line = mc.begin.map { it.line }.orElse(1)
                                        refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported NeoForge.EVENT_BUS.addListener(...) expression: $mc"))
                                    }
                                    continue
                                }
                                // e.g. NeoForge.EVENT_BUS.register(this);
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

                // Also convert any remaining @SubscribeEvent methods directly on the @Mod class
                convertSubscribedMethods(td, initStmts, u.addedImports, u.migratedNeoImports, javaFile, refusals, accepted)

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
                    targetBlock.addStatement(StaticJavaParser.parseStatement(code))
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

            // 3. Standalone or nested @EventBusSubscriber classes
            val subClasses = cu.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { td -> td.annotations.any { it.nameAsString == "EventBusSubscriber" } && td !in modClasses }
            for (td in subClasses) {
                val subAnn = td.annotations.first { it.nameAsString == "EventBusSubscriber" }
                val distVal = extractAnnotationEnumArg(subAnn, "value") ?: extractAnnotationEnumArg(subAnn, "dist")
                val isClient = distVal == "CLIENT"
                val fqn = enclosingClassJvmFqn(pkgName, td)
                val initStmts = mutableListOf<String>()
                convertSubscribedMethods(td, initStmts, u.addedImports, u.migratedNeoImports, javaFile, refusals, accepted)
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
                        body.addStatement(StaticJavaParser.parseStatement(code))
                    }
                    if (isClient) sdk.addClientEntrypoint(root, fqn) else sdk.addMainEntrypoint(root, fqn)
                    u.changed = true
                    val line = td.begin.map { it.line }.orElse(1)
                    changes.add(Change(javaFile, line, "Convert @EventBusSubscriber '${td.nameAsString}' to Fabric $iface", "@EventBusSubscriber", iface, Confidence.HIGH, "neo2fabric.api.event-bridge"))
                    accepted.add("neo2fabric.api.event-bridge")
                }
            }

            // 4. Cross-file DeferredHolder .get() unwrapping (e.g. ModItems.RUBY.get() -> ModItems.RUBY)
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
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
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
                        val replacement = scope.clone()
                        mc.replace(replacement)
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

    private data class DeferredConversionResult(
        val regFieldNames: Set<String>,
        val holderFieldNames: Set<String>,
    )

    private fun convertDeferredRegistersInClass(
        td: ClassOrInterfaceDeclaration,
        defaultModIdExpr: String,
        isModClass: Boolean,
        addedImports: MutableSet<String>,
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
            val innerType = if (typeName.contains('<') && typeName.endsWith('>')) {
                typeName.substringAfter('<').substringBeforeLast('>').substringAfterLast(',').trim()
            } else {
                when (regInfo.registryRef) {
                    "Registries.ITEM" -> "Item"
                    "Registries.BLOCK" -> "Block"
                    else -> "Object"
                }
            }
            val line = fd.begin.map { it.line }.orElse(1)
            val newInit = "Registry.register(${regInfo.registryRef}, Identifier.of(${regInfo.modIdExpr}, $entryNameExpr), $valueExpr)"
            v.setType(innerType)
            v.setInitializer(StaticJavaParser.parseExpression<Expression>(newInit))
            holderFieldNames.add(v.nameAsString)
            changes.add(Change(javaFile, line, "Convert DeferredRegister entry '${v.nameAsString}' to Registry.register", init.toString(), newInit, Confidence.HIGH, "neo2fabric.api.deferred-register"))
            accepted.add("neo2fabric.api.deferred-register")
        }

        toRemove.forEach { it.remove() }

        // For helper classes (not @Mod), add a static register() trigger method so ModInitializer can force <clinit>
        if (!isModClass && holderFieldNames.isNotEmpty() &&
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

    private fun convertEventListener(
        td: ClassOrInterfaceDeclaration,
        arg: Expression,
        initStmts: MutableList<String>,
        addedImports: MutableSet<String>,
        migratedNeoImports: MutableSet<String>,
        javaFile: Path,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val methodName = when {
            arg.isMethodReferenceExpr -> arg.asMethodReferenceExpr().identifier
            else -> return false
        }
        val method = td.methods.firstOrNull { it.nameAsString == methodName } ?: return false
        return emitEventRegistration(method, initStmts, addedImports, migratedNeoImports, javaFile, refusals)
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
            mc.replace(StaticJavaParser.parseExpression<Expression>(replacement))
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
                // Rewrite event.enqueueWork(() -> { ... }) or event.enqueueWork(r) to direct execution
                for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                    val mc = stmt.expression as? MethodCallExpr ?: continue
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString == pName && mc.nameAsString == "enqueueWork" && mc.arguments.size == 1) {
                        val arg = mc.arguments[0]
                        if (arg is LambdaExpr && arg.parameters.isEmpty()) {
                            stmt.replace(arg.body.clone())
                        } else {
                            stmt.setExpression(StaticJavaParser.parseExpression<Expression>("($arg).run()"))
                        }
                    }
                }
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.fml.event.lifecycle.$eventType")
                method.setParameters(NodeList())
                initStmts.add("$mName();")
                true
            }
            eventType in lifecycleEventMap -> {
                val (hook, fqn) = lifecycleEventMap[eventType]!!
                rewriteEventGetters(body, pName, mapOf("getServer" to "server"))
                if (hasRemainingEventRefs(body, pName)) {
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.server.$eventType")
                addedImports.add(fqn)
                addedImports.add("net.minecraft.server.MinecraftServer")
                method.setParameters(NodeList(Parameter(StaticJavaParser.parseClassOrInterfaceType("MinecraftServer"), "server")))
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
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported $eventType member usage on '$pName' in '$mName'."))
                    return false
                }
                addedImports.add(fqn)
                if (isClient) {
                    migratedNeoImports.add("net.neoforged.neoforge.client.event.ClientTickEvent")
                    addedImports.add("net.minecraft.client.MinecraftClient")
                    method.setParameters(NodeList(Parameter(StaticJavaParser.parseClassOrInterfaceType("MinecraftClient"), "client")))
                    initStmts.add("$hook.register(client -> $mName(client));")
                } else {
                    migratedNeoImports.add("net.neoforged.neoforge.event.tick.ServerTickEvent")
                    addedImports.add("net.minecraft.server.MinecraftServer")
                    method.setParameters(NodeList(Parameter(StaticJavaParser.parseClassOrInterfaceType("MinecraftServer"), "server")))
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
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported RegisterCommandsEvent member usage on '$pName' in '$mName'."))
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
                        Parameter(StaticJavaParser.parseClassOrInterfaceType("CommandDispatcher<ServerCommandSource>"), "dispatcher"),
                        Parameter(StaticJavaParser.parseClassOrInterfaceType("CommandRegistryAccess"), "registryAccess"),
                        Parameter(StaticJavaParser.parseClassOrInterfaceType("CommandManager.RegistrationEnvironment"), "environment"),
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
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported ItemTooltipEvent member usage on '$pName' (e.g. getEntity()) in '$mName'."))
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
                        Parameter(StaticJavaParser.parseClassOrInterfaceType("ItemStack"), "stack"),
                        Parameter(StaticJavaParser.parseClassOrInterfaceType("Item.TooltipContext"), "context"),
                        Parameter(StaticJavaParser.parseClassOrInterfaceType("TooltipType"), "type"),
                        Parameter(StaticJavaParser.parseClassOrInterfaceType("List<Text>"), "lines"),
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
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "Unsupported RegisterKeyMappingsEvent member usage on '$pName' in '$mName'."))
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
                    refusals.add(RuleRefusal("neo2fabric.api.refuse-unmapped-event", javaFile, line, "BuildCreativeModeTabContentsEvent handler '$mName' uses non-trivial logic without a lossless automatic ItemGroupEvents mapping."))
                    return false
                }
                migratedNeoImports.add("net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent")
                addedImports.add("net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents")
                method.setParameters(NodeList())
                body.statements.clear()
                for (hookStmt in tabHooks) {
                    body.addStatement(StaticJavaParser.parseStatement(hookStmt))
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
                        "NeoForge event '$eventType' on handler '$mName' has no registered lossless Fabric API bridge."
                    )
                )
                false
            }
        }
    }

    /**
     * Converts pure `if (event.getTabKey() == TAB_KEY) { event.accept(ITEM); ... }` blocks to
     * `ItemGroupEvents.modifyEntriesEvent(TAB_KEY).register(entries -> { entries.add(ITEM); ... });`.
     * Returns null (triggering explicit refusal) if any statement deviates from this lossless shape.
     */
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
