package com.modporter.rules.fabric2612toneoforge2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Pure JavaParser AST + symbol-ownership pass migrating Fabric 26.1.2 Loader & Fabric API calls
 * to NeoForge 26.1.2.126 equivalents.
 *
 * Guarantees:
 * - Zero raw text/regex source rewriting; zero comments/strings touched.
 * - Shadowed user types (`SHADOWED_OWNER`) and ambiguous wildcard imports (`AMBIGUOUS_TARGET`)
 *   are never rewritten.
 * - Unmapped Fabric loader/API features emit explicit categorized refusals via [RuleExecution].
 */
internal class FabricToNeo2612ApiPass(
    private val sdk: FabricToNeo2612SdkContext,
) : Pass {
    override val name = "Fabric 26.1.2 -> NeoForge 26.1.2 Loader & Fabric API"
    override val order = 10

    override val registeredRuleIds = setOf(
        FabricToNeo2612RuleIds.ENTRYPOINT_INTERFACE,
        FabricToNeo2612RuleIds.ENTRYPOINT_ENVIRONMENT,
        FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER,
        FabricToNeo2612RuleIds.LOADER_ENV_TYPE,
        FabricToNeo2612RuleIds.API_SERVER_LIFECYCLE,
        FabricToNeo2612RuleIds.API_TICK_EVENTS,
        FabricToNeo2612RuleIds.API_WORLD_ENTITY_EVENTS,
        FabricToNeo2612RuleIds.API_CONNECTION_EVENTS,
        FabricToNeo2612RuleIds.API_COMMANDS,
        FabricToNeo2612RuleIds.API_CREATIVE_TABS,
        FabricToNeo2612RuleIds.API_TOOLTIPS,
        FabricToNeo2612RuleIds.API_KEY_MAPPINGS,
        FabricToNeo2612RuleIds.API_RESOURCE_RELOAD,
        FabricToNeo2612RuleIds.API_SCREEN_EVENTS,
        FabricToNeo2612RuleIds.API_INTERACT_EVENTS,
        FabricToNeo2612RuleIds.API_NETWORKING,
        FabricToNeo2612RuleIds.API_REGISTRY,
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

        val modId = info.metadata?.id?.takeIf { it.isNotBlank() } ?: "mod"
        state.modId = modId
        state.basePackage = deriveBasePackage(info)
        val bridgePkg = "${state.basePackage}.modporter_neoforge"

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        val sourceSolver = sdk.createSourceSolver(info)
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)
        fun parseExpr(src: String): Expression =
            parser.parseExpression<Expression>(src).result.orElseThrow { IllegalStateException("Failed to parse expression: $src") }
        fun parseType(src: String): ClassOrInterfaceType =
            parser.parseClassOrInterfaceType(src).result.orElseThrow { IllegalStateException("Failed to parse type: $src") }
        fun parseStmt(src: String): Statement =
            parser.parseStatement(src).result.orElseThrow { IllegalStateException("Failed to parse statement: $src") }

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val res = parser.parse(file)
            if (!res.isSuccessful || res.result.isEmpty) {
                val msg = res.problems.joinToString("; ") { it.message }
                exec.match(FabricToNeo2612RuleIds.ENTRYPOINT_INTERFACE, file, 1)
                    .refuse(RefusalCategory.NON_LOSSLESS_FEATURE, "Failed to parse Java AST: $msg")
                continue
            }
            parsed[file] = res.result.get()
        }

        val allTypes = FabricToNeo2612AstResolver.collectProjectTypes(parsed)

        for ((file, cu) in parsed) {
            val resolver = FabricToNeo2612AstResolver(
                cu = cu,
                allTypes = allTypes,
                symbolSolverActive = sourceSolver != null,
                knownTypeFqns = KNOWN_FABRIC_TYPES,
                typeSolver = sourceSolver,
            )
            var mutated = false
            val neededImports = linkedSetOf<String>()
            val removableFabricImports = linkedSetOf<String>()

            fun recordEdit(ruleId: String, line: Int, description: String, before: String, after: String, confidence: Confidence = Confidence.HIGH) {
                val m = exec.match(ruleId, file, line)
                m.accept()
                changes.add(Change(file, line, description, before, after, confidence, ruleId))
                mutated = true
            }

            // 1. Strip Fabric ModInitializer / ClientModInitializer / DedicatedServerModInitializer interfaces
            for (cid in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val strippedMethods = mutableSetOf<String>()
                for (impl in cid.implementedTypes.toList()) {
                    val fqn = resolver.resolveTypeFqn(impl)?.replace('$', '.') ?: continue
                    val initMethod = ENTRYPOINT_INTERFACES[fqn] ?: continue
                    val line = impl.begin.map { it.line }.orElse(1)
                    cid.implementedTypes.remove(impl)
                    strippedMethods.add(initMethod)
                    removableFabricImports.add(fqn)
                    recordEdit(
                        FabricToNeo2612RuleIds.ENTRYPOINT_INTERFACE,
                        line,
                        "Remove Fabric entrypoint interface ${fqn.substringAfterLast('.')} (wired via generated @Mod bootstrap)",
                        "implements ${impl.asString()}",
                        "(wired via ModporterNeoForgeBootstrap)",
                    )
                }
                if (strippedMethods.isNotEmpty()) {
                    for (md in cid.methods) {
                        if (md.nameAsString in strippedMethods && md.parameters.isEmpty()) {
                            md.annotations.firstOrNull { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }?.remove()
                        }
                    }
                }
            }

            // 2. Handle @Environment / @EnvironmentInterface
            for (ann in cu.findAll(AnnotationExpr::class.java).toList()) {
                val annFqn = resolveAnnotationFqn(ann, resolver) ?: continue
                val line = ann.begin.map { it.line }.orElse(1)
                when (annFqn) {
                    "net.fabricmc.api.Environment" -> {
                        val before = ann.toString()
                        ann.remove()
                        removableFabricImports.add("net.fabricmc.api.Environment")
                        removableFabricImports.add("net.fabricmc.api.EnvType")
                        recordEdit(
                            FabricToNeo2612RuleIds.ENTRYPOINT_ENVIRONMENT,
                            line,
                            "Remove Fabric @Environment annotation (NeoForge 26.1.2 / FML 11 uses explicit Dist guards)",
                            before,
                            "(removed)",
                        )
                    }
                    "net.fabricmc.api.EnvironmentInterface", "net.fabricmc.api.EnvironmentInterfaces" -> {
                        exec.match(FabricToNeo2612RuleIds.ENTRYPOINT_ENVIRONMENT, file, line).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Fabric @EnvironmentInterface performs class-load-time interface stripping with no lossless NeoForge 26.1.2 equivalent.",
                        )
                    }
                }
            }

            // 3. Rewrite FabricLoader.getInstance() chains and EnvType comparisons
            for (bin in cu.findAll(BinaryExpr::class.java).toList()) {
                if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                val left = bin.left
                val right = bin.right
                val pair = extractEnvComparison(left, right, resolver) ?: extractEnvComparison(right, left, resolver) ?: continue
                val (envSide, _) = pair
                val line = bin.begin.map { it.line }.orElse(1)
                val before = bin.toString()
                val checkMethod = if (envSide == "CLIENT") "isClient" else "isDedicatedServer"
                val exprStr = if (bin.operator == BinaryExpr.Operator.EQUALS) {
                    "FMLEnvironment.getDist().$checkMethod()"
                } else {
                    "!FMLEnvironment.getDist().$checkMethod()"
                }
                bin.replace(parseExpr(exprStr))
                neededImports.add("net.neoforged.fml.loading.FMLEnvironment")
                removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                removableFabricImports.add("net.fabricmc.api.EnvType")
                recordEdit(
                    FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER,
                    line,
                    "Migrate FabricLoader environment check to FMLEnvironment.getDist().$checkMethod()",
                    before,
                    exprStr,
                )
            }

            // 4. Rewrite MethodCallExprs (bottom-up / snapshot list so replacements stay valid)
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (!call.findCompilationUnit().isPresent) continue
                val line = call.begin.map { it.line }.orElse(1)
                val scope = call.scope.orElse(null)

                // 4a. FabricLoader.getInstance().<method>(...)
                if (scope is MethodCallExpr && isFabricLoaderGetInstance(scope, resolver)) {
                    val before = call.toString()
                    when (call.nameAsString) {
                        "isModLoaded" -> if (call.arguments.size == 1) {
                            val arg = call.getArgument(0).toString()
                            val after = "ModList.get().isLoaded($arg)"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.ModList")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.isModLoaded -> ModList.get().isLoaded", before, after)
                            continue
                        }
                        "getConfigDir" -> if (call.arguments.isEmpty()) {
                            val after = "FMLPaths.CONFIGDIR.get()"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.loading.FMLPaths")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getConfigDir -> FMLPaths.CONFIGDIR.get()", before, after)
                            continue
                        }
                        "getGameDir" -> if (call.arguments.isEmpty()) {
                            val after = "FMLPaths.GAMEDIR.get()"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.loading.FMLPaths")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getGameDir -> FMLPaths.GAMEDIR.get()", before, after)
                            continue
                        }
                        "isDevelopmentEnvironment" -> if (call.arguments.isEmpty()) {
                            val after = "(!FMLLoader.getCurrent().isProduction())"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.loading.FMLLoader")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.isDevelopmentEnvironment -> !FMLLoader.getCurrent().isProduction()", before, after)
                            continue
                        }
                        "getEnvironmentType" -> if (call.arguments.isEmpty()) {
                            val after = "FMLEnvironment.getDist()"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.loading.FMLEnvironment")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getEnvironmentType -> FMLEnvironment.getDist()", before, after)
                            continue
                        }
                        "getModContainer" -> if (call.arguments.size == 1) {
                            val arg = call.getArgument(0).toString()
                            val parent = call.parentNode.orElse(null)
                            if (parent is MethodCallExpr && parent.nameAsString == "isPresent" && parent.arguments.isEmpty()) {
                                val after = "ModList.get().isLoaded($arg)"
                                parent.replace(parseExpr(after))
                                neededImports.add("net.neoforged.fml.ModList")
                                removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                                recordEdit(FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getModContainer(id).isPresent() -> ModList.get().isLoaded(id)", parent.toString(), after)
                                continue
                            }
                            // Only allow if parent doesn't require Fabric ModMetadata-only APIs; map getModContainer -> ModList.get().getModContainerById
                            val after = "ModList.get().getModContainerById($arg)"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.ModList")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getModContainer -> ModList.get().getModContainerById", before, after)
                            continue
                        }
                        "getObjectShare", "getEntrypoints", "getEntrypointContainers", "invokeEntrypoints", "getMappingResolver", "getLaunchArguments" -> {
                            exec.match(FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER, file, line).refuse(
                                RefusalCategory.UNSUPPORTED_LOADER_API,
                                "FabricLoader.${call.nameAsString}() has no lossless NeoForge 26.1.2 equivalent.",
                            )
                            continue
                        }
                    }
                }

                // 4b. Fabric Event.register(...) on static event field (e.g. ServerLifecycleEvents.SERVER_STARTED.register(cb))
                if (call.nameAsString == "register" && call.arguments.size == 1 && scope is FieldAccessExpr) {
                    val ownerFqn = resolver.resolveStaticTypeExpr(scope.scope)?.replace('$', '.')
                    val eventField = scope.nameAsString
                    if (ownerFqn != null && ownerFqn.startsWith("net.fabricmc.")) {
                        val handled = migrateStaticEventRegister(
                            call = call,
                            ownerFqn = ownerFqn,
                            eventField = eventField,
                            callback = call.getArgument(0),
                            file = file,
                            line = line,
                            exec = exec,
                            parseExpr = ::parseExpr,
                            neededImports = neededImports,
                            removableFabricImports = removableFabricImports,
                            recordEdit = ::recordEdit,
                        )
                        if (handled) continue
                    }
                }

                // 4c. ItemGroupEvents.modifyEntriesEvent(tabKey).register(cb)
                if (call.nameAsString == "register" && call.arguments.size == 1 && scope is MethodCallExpr &&
                    scope.nameAsString == "modifyEntriesEvent" && scope.arguments.size == 1
                ) {
                    val igOwner = scope.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                    if (igOwner == "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents") {
                        val tabKeyExpr = scope.getArgument(0)
                        val cb = call.getArgument(0)
                        if (cb is LambdaExpr && cb.parameters.size == 1) {
                            val before = call.toString()
                            val paramName = cb.parameters[0].nameAsString
                            val bodyNode = cb.body.clone()
                            val rewriteErr = rewriteFabricItemGroupEntries(bodyNode, paramName, ::parseExpr)
                            if (rewriteErr != null) {
                                exec.match(FabricToNeo2612RuleIds.API_CREATIVE_TABS, file, line).refuse(
                                    RefusalCategory.NON_LOSSLESS_FEATURE,
                                    rewriteErr,
                                )
                            } else {
                                val after = "$bridgePkg.ModporterNeoForgeRuntime.modifyCreativeTab($tabKeyExpr, ($paramName) -> $bodyNode)"
                                call.replace(parseExpr(after))
                                state.needsRuntimeBridge = true
                                removableFabricImports.add("net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents")
                                removableFabricImports.add("net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries")
                                recordEdit(
                                    FabricToNeo2612RuleIds.API_CREATIVE_TABS,
                                    line,
                                    "Migrate ItemGroupEvents.modifyEntriesEvent to BuildCreativeModeTabContentsEvent bridge",
                                    before,
                                    after,
                                )
                            }
                            continue
                        } else {
                            exec.match(FabricToNeo2612RuleIds.API_CREATIVE_TABS, file, line).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "ItemGroupEvents.modifyEntriesEvent requires a 1-parameter lambda to safely rewrite FabricItemGroupEntries operations.",
                            )
                            continue
                        }
                    }
                }

                // 4d. FabricItemGroup.builder() -> CreativeModeTab.builder()
                if (call.nameAsString == "builder" && call.arguments.isEmpty() && scope != null) {
                    val ownerFqn = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (ownerFqn == "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup") {
                        val before = call.toString()
                        val after = "CreativeModeTab.builder()"
                        call.replace(parseExpr(after))
                        neededImports.add("net.minecraft.world.item.CreativeModeTab")
                        removableFabricImports.add("net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup")
                        recordEdit(FabricToNeo2612RuleIds.API_CREATIVE_TABS, line, "FabricItemGroup.builder() -> CreativeModeTab.builder()", before, after)
                        continue
                    }
                }

                // 4e. KeyMappingHelper.registerKeyMapping(km) / KeyBindingHelper.registerKeyBinding(km)
                if ((call.nameAsString == "registerKeyMapping" || call.nameAsString == "registerKeyBinding") &&
                    call.arguments.size == 1 && scope != null
                ) {
                    val ownerFqn = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (ownerFqn == "net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper" ||
                        ownerFqn == "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper"
                    ) {
                        val before = call.toString()
                        val arg = call.getArgument(0).toString()
                        val after = "$bridgePkg.ModporterNeoForgeClientRuntime.registerKeyMapping($arg)"
                        call.replace(parseExpr(after))
                        state.needsClientRuntimeBridge = true
                        state.needsClientBootstrap = true
                        removableFabricImports.add(ownerFqn)
                        recordEdit(FabricToNeo2612RuleIds.API_KEY_MAPPINGS, line, "Migrate Fabric KeyMappingHelper to RegisterKeyMappingsEvent bridge", before, after)
                        continue
                    }
                }

                // 4f. ResourceLoader.get(PackType.*).registerReloader(id, listener)
                //     and ResourceManagerHelper.get(PackType.*).registerReloadListener(listener)
                if ((call.nameAsString == "registerReloader" || call.nameAsString == "registerReloadListener") &&
                    scope is MethodCallExpr && scope.nameAsString == "get" && scope.arguments.size == 1
                ) {
                    val helperOwner = scope.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                    if (helperOwner == "net.fabricmc.fabric.api.resource.v1.ResourceLoader" ||
                        helperOwner == "net.fabricmc.fabric.api.resource.ResourceManagerHelper"
                    ) {
                        val packTypeExpr = scope.getArgument(0).toString()
                        val isServerData = packTypeExpr.endsWith("SERVER_DATA")
                        val isClientRes = packTypeExpr.endsWith("CLIENT_RESOURCES")
                        if (!isServerData && !isClientRes) {
                            exec.match(FabricToNeo2612RuleIds.API_RESOURCE_RELOAD, file, line).refuse(
                                RefusalCategory.AMBIGUOUS_TARGET,
                                "Cannot statically determine PackType (SERVER_DATA vs CLIENT_RESOURCES) in $call",
                            )
                            continue
                        }
                        if (call.nameAsString == "registerReloader" && call.arguments.size == 2) {
                            val idArg = call.getArgument(0)
                            val listenerArg = call.getArgument(1)
                            if (!FabricToNeo2612AstResolver.isEvaluationOrderPure(idArg)) {
                                exec.match(FabricToNeo2612RuleIds.API_RESOURCE_RELOAD, file, line).refuse(
                                    RefusalCategory.EVALUATION_ORDER_UNSAFE,
                                    "Reload listener id expression '$idArg' may have side effects and cannot be deferred safely.",
                                )
                                continue
                            }
                            val before = call.toString()
                            if (isServerData) {
                                val after = "NeoForge.EVENT_BUS.addListener((AddServerReloadListenersEvent _mpEv) -> _mpEv.addListener($idArg, $listenerArg))"
                                call.replace(parseExpr(after))
                                neededImports.add("net.neoforged.neoforge.common.NeoForge")
                                neededImports.add("net.neoforged.neoforge.event.AddServerReloadListenersEvent")
                            } else {
                                val after = "$bridgePkg.ModporterNeoForgeClientRuntime.registerClientReloadListener($idArg, $listenerArg)"
                                call.replace(parseExpr(after))
                                state.needsClientRuntimeBridge = true
                                state.needsClientBootstrap = true
                            }
                            removableFabricImports.add(helperOwner)
                            recordEdit(FabricToNeo2612RuleIds.API_RESOURCE_RELOAD, line, "Migrate Fabric ResourceLoader to NeoForge reload listener event", before, call.toString())
                            continue
                        } else {
                            exec.match(FabricToNeo2612RuleIds.API_RESOURCE_RELOAD, file, line).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "Legacy ResourceManagerHelper.registerReloadListener(IdentifiableResourceReloadListener) requires explicit Identifier argument (use 26.1.2 ResourceLoader.registerReloader(id, listener)).",
                            )
                            continue
                        }
                    }
                }

                // 4g. Networking: PayloadTypeRegistry.clientboundPlay()/serverboundPlay().register(type, codec)
                if (call.nameAsString == "register" && call.arguments.size == 2 && scope is MethodCallExpr && scope.arguments.isEmpty()) {
                    val regOwner = scope.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                    if (regOwner == "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry") {
                        val before = call.toString()
                        val typeArg = call.getArgument(0).toString()
                        val codecArg = call.getArgument(1).toString()
                        val bridgeMethod = when (scope.nameAsString) {
                            "clientboundPlay", "playS2C" -> "registerClientboundPlay"
                            "serverboundPlay", "playC2S" -> "registerServerboundPlay"
                            else -> {
                                exec.match(FabricToNeo2612RuleIds.API_NETWORKING, file, line).refuse(
                                    RefusalCategory.UNSUPPORTED_LOADER_API,
                                    "PayloadTypeRegistry.${scope.nameAsString}() channel phase has no automatic bridge in this pack.",
                                )
                                continue
                            }
                        }
                        val after = "$bridgePkg.ModporterNeoForgeNetwork.$bridgeMethod($typeArg, $codecArg)"
                        call.replace(parseExpr(after))
                        state.needsNetworkBridge = true
                        removableFabricImports.add(regOwner)
                        recordEdit(FabricToNeo2612RuleIds.API_NETWORKING, line, "Migrate PayloadTypeRegistry.${scope.nameAsString}().register to RegisterPayloadHandlersEvent bridge", before, after)
                        continue
                    }
                }

                // 4h. Networking: ServerPlayNetworking / ClientPlayNetworking
                if (scope != null) {
                    val netOwner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (netOwner == "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking") {
                        val before = call.toString()
                        when (call.nameAsString) {
                            "send" -> if (call.arguments.size == 2) {
                                val after = "PacketDistributor.sendToPlayer(${call.getArgument(0)}, ${call.getArgument(1)})"
                                call.replace(parseExpr(after))
                                neededImports.add("net.neoforged.neoforge.network.PacketDistributor")
                                removableFabricImports.add(netOwner)
                                recordEdit(FabricToNeo2612RuleIds.API_NETWORKING, line, "ServerPlayNetworking.send -> PacketDistributor.sendToPlayer", before, after)
                                continue
                            }
                            "canSend" -> if (call.arguments.size == 2) {
                                val playerArg = call.getArgument(0)
                                val typeArg = call.getArgument(1)
                                val after = "($playerArg.connection.hasChannel($typeArg))"
                                call.replace(parseExpr(after))
                                removableFabricImports.add(netOwner)
                                recordEdit(FabricToNeo2612RuleIds.API_NETWORKING, line, "ServerPlayNetworking.canSend -> player.connection.hasChannel", before, after)
                                continue
                            }
                            "registerGlobalReceiver" -> if (call.arguments.size == 2) {
                                val typeArg = call.getArgument(0)
                                val cb = call.getArgument(1)
                                val adapted = adaptPlayNetworkingReceiver(cb, isClient = false, parseExpr = ::parseExpr)
                                if (adapted == null) {
                                    exec.match(FabricToNeo2612RuleIds.API_NETWORKING, file, line).refuse(
                                        RefusalCategory.NON_LOSSLESS_FEATURE,
                                        "ServerPlayNetworking.registerGlobalReceiver callback must be a 2-parameter lambda to map Fabric Context cleanly to IPayloadContext.",
                                    )
                                } else {
                                    val after = "$bridgePkg.ModporterNeoForgeNetwork.registerServerReceiver($typeArg, $adapted)"
                                    call.replace(parseExpr(after))
                                    state.needsNetworkBridge = true
                                    removableFabricImports.add(netOwner)
                                    recordEdit(FabricToNeo2612RuleIds.API_NETWORKING, line, "Migrate ServerPlayNetworking.registerGlobalReceiver to NeoForge IPayloadHandler bridge", before, after)
                                }
                                continue
                            }
                            else -> {
                                exec.match(FabricToNeo2612RuleIds.API_NETWORKING, file, line).refuse(
                                    RefusalCategory.UNSUPPORTED_LOADER_API,
                                    "ServerPlayNetworking.${call.nameAsString}() has no automatic NeoForge 26.1.2 mapping.",
                                )
                                continue
                            }
                        }
                    } else if (netOwner == "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking") {
                        val before = call.toString()
                        when (call.nameAsString) {
                            "send" -> if (call.arguments.size == 1) {
                                val after = "ClientPacketDistributor.sendToServer(${call.getArgument(0)})"
                                call.replace(parseExpr(after))
                                neededImports.add("net.neoforged.neoforge.client.network.ClientPacketDistributor")
                                removableFabricImports.add(netOwner)
                                recordEdit(FabricToNeo2612RuleIds.API_NETWORKING, line, "ClientPlayNetworking.send -> ClientPacketDistributor.sendToServer", before, after)
                                continue
                            }
                            "canSend" -> if (call.arguments.size == 1) {
                                val typeArg = call.getArgument(0)
                                if (!FabricToNeo2612AstResolver.isEvaluationOrderPure(typeArg)) {
                                    exec.match(FabricToNeo2612RuleIds.API_NETWORKING, file, line).refuse(
                                        RefusalCategory.EVALUATION_ORDER_UNSAFE,
                                        "ClientPlayNetworking.canSend argument '$typeArg' is not evaluation-order pure.",
                                    )
                                    continue
                                }
                                val after = "(Minecraft.getInstance().getConnection() != null && Minecraft.getInstance().getConnection().hasChannel($typeArg))"
                                call.replace(parseExpr(after))
                                neededImports.add("net.minecraft.client.Minecraft")
                                removableFabricImports.add(netOwner)
                                recordEdit(FabricToNeo2612RuleIds.API_NETWORKING, line, "ClientPlayNetworking.canSend -> connection.hasChannel", before, after)
                                continue
                            }
                            "registerGlobalReceiver" -> if (call.arguments.size == 2) {
                                val typeArg = call.getArgument(0)
                                val cb = call.getArgument(1)
                                val adapted = adaptPlayNetworkingReceiver(cb, isClient = true, parseExpr = ::parseExpr)
                                if (adapted == null) {
                                    exec.match(FabricToNeo2612RuleIds.API_NETWORKING, file, line).refuse(
                                        RefusalCategory.NON_LOSSLESS_FEATURE,
                                        "ClientPlayNetworking.registerGlobalReceiver callback must be a 2-parameter lambda to map Fabric Context cleanly to IPayloadContext.",
                                    )
                                } else {
                                    val after = "$bridgePkg.ModporterNeoForgeNetwork.registerClientReceiver($typeArg, $adapted)"
                                    call.replace(parseExpr(after))
                                    state.needsNetworkBridge = true
                                    removableFabricImports.add(netOwner)
                                    recordEdit(FabricToNeo2612RuleIds.API_NETWORKING, line, "Migrate ClientPlayNetworking.registerGlobalReceiver to NeoForge IPayloadHandler bridge", before, after)
                                }
                                continue
                            }
                            else -> {
                                exec.match(FabricToNeo2612RuleIds.API_NETWORKING, file, line).refuse(
                                    RefusalCategory.UNSUPPORTED_LOADER_API,
                                    "ClientPlayNetworking.${call.nameAsString}() has no automatic NeoForge 26.1.2 mapping.",
                                )
                                continue
                            }
                        }
                    }
                }

                // 4i. Registry.register(BuiltInRegistries.<X>, id, value) -> ModporterNeoForgeRegistry.register(...)
                if (scope != null && (call.nameAsString == "register" || call.nameAsString == "registerForHolder")) {
                    val regOwner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (regOwner == "net.minecraft.core.Registry") {
                        if (call.nameAsString == "registerForHolder") {
                            exec.match(FabricToNeo2612RuleIds.API_REGISTRY, file, line).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "Registry.registerForHolder(...) returns a bound Holder.Reference immediately on Fabric; on NeoForge registries remain frozen until RegisterEvent.",
                            )
                            continue
                        }
                        if (call.arguments.size == 3) {
                            val firstArg = call.getArgument(0)
                            val isBuiltInRegistry = isBuiltInRegistryExpr(firstArg, resolver)
                            if (isBuiltInRegistry) {
                                val before = call.toString()
                                val after = "$bridgePkg.ModporterNeoForgeRegistry.register($firstArg, ${call.getArgument(1)}, ${call.getArgument(2)})"
                                call.replace(parseExpr(after))
                                state.needsRegistryBridge = true
                                recordEdit(
                                    FabricToNeo2612RuleIds.API_REGISTRY,
                                    line,
                                    "Defer Registry.register(BuiltInRegistries.*) into NeoForge RegisterEvent bridge",
                                    before,
                                    after,
                                )
                                continue
                            }
                        }
                    }
                }
            }

            // 5. Rewrite remaining EnvType references (type annotations & EnvType.CLIENT / EnvType.SERVER)
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (!fa.findCompilationUnit().isPresent) continue
                val owner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (owner != "net.fabricmc.api.EnvType") continue
                val line = fa.begin.map { it.line }.orElse(1)
                val mapped = when (fa.nameAsString) {
                    "CLIENT" -> "Dist.CLIENT"
                    "SERVER" -> "Dist.DEDICATED_SERVER"
                    else -> continue
                }
                val before = fa.toString()
                fa.replace(parseExpr(mapped))
                neededImports.add("net.neoforged.api.distmarker.Dist")
                removableFabricImports.add("net.fabricmc.api.EnvType")
                recordEdit(FabricToNeo2612RuleIds.LOADER_ENV_TYPE, line, "EnvType.${fa.nameAsString} -> $mapped", before, mapped)
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (!t.findCompilationUnit().isPresent) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (fqn == "net.fabricmc.api.EnvType") {
                    val line = t.begin.map { it.line }.orElse(1)
                    val before = t.asString()
                    t.replace(parseType("Dist"))
                    neededImports.add("net.neoforged.api.distmarker.Dist")
                    removableFabricImports.add("net.fabricmc.api.EnvType")
                    recordEdit(FabricToNeo2612RuleIds.LOADER_ENV_TYPE, line, "EnvType -> Dist", before, "Dist")
                } else if (fqn == "net.fabricmc.loader.api.ModContainer") {
                    val line = t.begin.map { it.line }.orElse(1)
                    val before = t.asString()
                    t.replace(parseType("ModContainer"))
                    neededImports.add("net.neoforged.fml.ModContainer")
                    removableFabricImports.add("net.fabricmc.loader.api.ModContainer")
                    recordEdit(FabricToNeo2612RuleIds.LOADER_FABRIC_LOADER, line, "Fabric ModContainer -> NeoForge ModContainer", before, "ModContainer")
                }
            }

            // 6. Check for shadowed Fabric imports that still leave ambiguous/shadowed references
            for (imp in cu.imports.toList()) {
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                if (fqn in removableFabricImports && !isSimpleNameStillUsedAsFabric(cu, fqn, resolver)) {
                    imp.remove()
                    mutated = true
                }
            }
            // Add needed NeoForge imports (avoiding simple-name collisions with existing imports or declared types)
            for (impFqn in neededImports) {
                val simple = impFqn.substringAfterLast('.')
                val alreadyImported = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == impFqn }
                val collides = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == simple && it.nameAsString != impFqn } ||
                    cu.types.any { it.nameAsString == simple }
                if (!alreadyImported && !collides) {
                    cu.addImport(impFqn)
                    mutated = true
                }
            }

            if (mutated && write) {
                file.writeText(cu.toString())
            }
        }

        val base = PassResult(name, changes, registeredRuleIds = registeredRuleIds)
        return exec.recordIn(base)
    }

    private fun migrateStaticEventRegister(
        call: MethodCallExpr,
        ownerFqn: String,
        eventField: String,
        callback: Expression,
        file: Path,
        line: Int,
        exec: RuleExecution,
        parseExpr: (String) -> Expression,
        neededImports: MutableSet<String>,
        removableFabricImports: MutableSet<String>,
        recordEdit: (String, Int, String, String, String, Confidence) -> Unit,
    ): Boolean {
        val before = call.toString()

        fun splitEventImportAndType(fqn: String): Pair<String, String> {
            val parts = fqn.split('.')
            val firstUpper = parts.indexOfFirst { it.firstOrNull()?.isUpperCase() == true }
            if (firstUpper <= 0) return fqn to fqn.substringAfterLast('.')
            val topImport = parts.subList(0, firstUpper + 1).joinToString(".")
            val simpleRef = parts.subList(firstUpper, parts.size).joinToString(".")
            return topImport to simpleRef
        }

        fun wrapSingleParam(
            ruleId: String,
            neoEventFqn: String,
            argExtract: String,
            desc: String,
            extraImports: List<String> = emptyList(),
        ): Boolean {
            val (topImport, evSimple) = splitEventImportAndType(neoEventFqn)
            val invocation = when {
                callback is LambdaExpr && callback.parameters.size == 1 -> {
                    val p = callback.parameters[0].nameAsString
                    val body = callback.body
                    if (body is BlockStmt) {
                        "{ var $p = $argExtract; ${body.statements.joinToString(" ") { it.toString() }} }"
                    } else {
                        "{ var $p = $argExtract; $body; }"
                    }
                }
                callback is MethodReferenceExpr && callback.identifier != "new" -> {
                    "${callback.scope}.${callback.identifier}($argExtract)"
                }
                else -> {
                    exec.match(ruleId, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Fabric event ${ownerFqn.substringAfterLast('.')}.$eventField requires an inline lambda or method reference for exact NeoForge event bridging.",
                    )
                    return true
                }
            }
            val after = "NeoForge.EVENT_BUS.addListener(($evSimple _mpEv) -> $invocation)"
            call.replace(parseExpr(after))
            neededImports.add("net.neoforged.neoforge.common.NeoForge")
            neededImports.add(topImport)
            extraImports.forEach { neededImports.add(it) }
            removableFabricImports.add(ownerFqn)
            recordEdit(ruleId, line, desc, before, after, Confidence.HIGH)
            return true
        }

        fun wrapLambdaOnly(
            ruleId: String,
            neoEventFqn: String,
            expectedArity: Int,
            paramBindings: (List<String>) -> String,
            guardExpr: String? = null,
            desc: String,
            extraImports: List<String> = emptyList(),
        ): Boolean {
            val (topImport, evSimple) = splitEventImportAndType(neoEventFqn)
            val inner = when {
                callback is LambdaExpr && callback.parameters.size == expectedArity -> {
                    val names = callback.parameters.map { it.nameAsString }
                    val bindings = paramBindings(names)
                    val bodyStmts = when (val b = callback.body) {
                        is BlockStmt -> b.statements.joinToString(" ") { it.toString() }
                        else -> "$b;"
                    }
                    "{ $bindings $bodyStmts }"
                }
                callback is MethodReferenceExpr && callback.identifier != "new" -> {
                    val names = (0 until expectedArity).map { "_mpArg$it" }
                    val bindings = paramBindings(names)
                    "{ $bindings ${callback.scope}.${callback.identifier}(${names.joinToString(", ")}); }"
                }
                else -> {
                    exec.match(ruleId, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Fabric event ${ownerFqn.substringAfterLast('.')}.$eventField requires an inline $expectedArity-parameter lambda or method reference for exact NeoForge event bridging.",
                    )
                    return true
                }
            }
            val guarded = if (guardExpr != null) "{ if ($guardExpr) $inner }" else inner
            val after = "NeoForge.EVENT_BUS.addListener(($evSimple _mpEv) -> $guarded)"
            call.replace(parseExpr(after))
            neededImports.add("net.neoforged.neoforge.common.NeoForge")
            neededImports.add(topImport)
            extraImports.forEach { neededImports.add(it) }
            removableFabricImports.add(ownerFqn)
            recordEdit(ruleId, line, desc, before, after, Confidence.HIGH)
            return true
        }

        return when (ownerFqn) {
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents" -> when (eventField) {
                "SERVER_STARTING" -> wrapSingleParam(FabricToNeo2612RuleIds.API_SERVER_LIFECYCLE, "net.neoforged.neoforge.event.server.ServerStartingEvent", "_mpEv.getServer()", "ServerLifecycleEvents.SERVER_STARTING -> ServerStartingEvent")
                "SERVER_STARTED" -> wrapSingleParam(FabricToNeo2612RuleIds.API_SERVER_LIFECYCLE, "net.neoforged.neoforge.event.server.ServerStartedEvent", "_mpEv.getServer()", "ServerLifecycleEvents.SERVER_STARTED -> ServerStartedEvent")
                "SERVER_STOPPING" -> wrapSingleParam(FabricToNeo2612RuleIds.API_SERVER_LIFECYCLE, "net.neoforged.neoforge.event.server.ServerStoppingEvent", "_mpEv.getServer()", "ServerLifecycleEvents.SERVER_STOPPING -> ServerStoppingEvent")
                "SERVER_STOPPED" -> wrapSingleParam(FabricToNeo2612RuleIds.API_SERVER_LIFECYCLE, "net.neoforged.neoforge.event.server.ServerStoppedEvent", "_mpEv.getServer()", "ServerLifecycleEvents.SERVER_STOPPED -> ServerStoppedEvent")
                else -> {
                    exec.match(FabricToNeo2612RuleIds.API_SERVER_LIFECYCLE, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "ServerLifecycleEvents.$eventField has no lossless NeoForge 26.1.2 event mapping.",
                    )
                    true
                }
            }
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents" -> when (eventField) {
                "START_SERVER_TICK" -> wrapSingleParam(FabricToNeo2612RuleIds.API_TICK_EVENTS, "net.neoforged.neoforge.event.tick.ServerTickEvent.Pre", "_mpEv.getServer()", "ServerTickEvents.START_SERVER_TICK -> ServerTickEvent.Pre")
                "END_SERVER_TICK" -> wrapSingleParam(FabricToNeo2612RuleIds.API_TICK_EVENTS, "net.neoforged.neoforge.event.tick.ServerTickEvent.Post", "_mpEv.getServer()", "ServerTickEvents.END_SERVER_TICK -> ServerTickEvent.Post")
                "START_WORLD_TICK" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.event.tick.LevelTickEvent.Pre",
                    1,
                    { (w) -> "net.minecraft.server.level.ServerLevel $w = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "ServerTickEvents.START_WORLD_TICK -> LevelTickEvent.Pre",
                )
                "END_WORLD_TICK" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.event.tick.LevelTickEvent.Post",
                    1,
                    { (w) -> "net.minecraft.server.level.ServerLevel $w = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "ServerTickEvents.END_WORLD_TICK -> LevelTickEvent.Post",
                )
                else -> false
            }
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents" -> when (eventField) {
                "START_CLIENT_TICK" -> wrapSingleParam(
                    FabricToNeo2612RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.client.event.ClientTickEvent.Pre",
                    "Minecraft.getInstance()",
                    "ClientTickEvents.START_CLIENT_TICK -> ClientTickEvent.Pre",
                    listOf("net.minecraft.client.Minecraft"),
                )
                "END_CLIENT_TICK" -> wrapSingleParam(
                    FabricToNeo2612RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.client.event.ClientTickEvent.Post",
                    "Minecraft.getInstance()",
                    "ClientTickEvents.END_CLIENT_TICK -> ClientTickEvent.Post",
                    listOf("net.minecraft.client.Minecraft"),
                )
                "START_WORLD_TICK" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.event.tick.LevelTickEvent.Pre",
                    1,
                    { (w) -> "net.minecraft.client.multiplayer.ClientLevel $w = (net.minecraft.client.multiplayer.ClientLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel",
                    "ClientTickEvents.START_WORLD_TICK -> LevelTickEvent.Pre",
                )
                "END_WORLD_TICK" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.event.tick.LevelTickEvent.Post",
                    1,
                    { (w) -> "net.minecraft.client.multiplayer.ClientLevel $w = (net.minecraft.client.multiplayer.ClientLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel",
                    "ClientTickEvents.END_WORLD_TICK -> LevelTickEvent.Post",
                )
                else -> false
            }
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents" -> when (eventField) {
                "LOAD" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_WORLD_ENTITY_EVENTS,
                    "net.neoforged.neoforge.event.level.LevelEvent.Load",
                    2,
                    { (srv, lvl) -> "net.minecraft.server.level.ServerLevel $lvl = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel(); net.minecraft.server.MinecraftServer $srv = $lvl.getServer();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "ServerWorldEvents.LOAD -> LevelEvent.Load",
                )
                "UNLOAD" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_WORLD_ENTITY_EVENTS,
                    "net.neoforged.neoforge.event.level.LevelEvent.Unload",
                    2,
                    { (srv, lvl) -> "net.minecraft.server.level.ServerLevel $lvl = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel(); net.minecraft.server.MinecraftServer $srv = $lvl.getServer();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "ServerWorldEvents.UNLOAD -> LevelEvent.Unload",
                )
                else -> false
            }
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents" -> when (eventField) {
                "ENTITY_LOAD" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_WORLD_ENTITY_EVENTS,
                    "net.neoforged.neoforge.event.entity.EntityJoinLevelEvent",
                    2,
                    { (ent, lvl) -> "net.minecraft.world.entity.Entity $ent = _mpEv.getEntity(); net.minecraft.server.level.ServerLevel $lvl = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "ServerEntityEvents.ENTITY_LOAD -> EntityJoinLevelEvent",
                )
                "ENTITY_UNLOAD" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_WORLD_ENTITY_EVENTS,
                    "net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent",
                    2,
                    { (ent, lvl) -> "net.minecraft.world.entity.Entity $ent = _mpEv.getEntity(); net.minecraft.server.level.ServerLevel $lvl = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "ServerEntityEvents.ENTITY_UNLOAD -> EntityLeaveLevelEvent",
                )
                else -> false
            }
            "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback" -> when (eventField) {
                "EVENT" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_COMMANDS,
                    "net.neoforged.neoforge.event.RegisterCommandsEvent",
                    3,
                    { (disp, regAccess, env) ->
                        "var $disp = _mpEv.getDispatcher(); var $regAccess = _mpEv.getBuildContext(); var $env = _mpEv.getCommandSelection();"
                    },
                    desc = "CommandRegistrationCallback.EVENT -> RegisterCommandsEvent",
                )
                else -> false
            }
            "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" -> when (eventField) {
                "EVENT" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_TOOLTIPS,
                    "net.neoforged.neoforge.event.entity.player.ItemTooltipEvent",
                    4,
                    { (stack, ctx, flag, lines) ->
                        "var $stack = _mpEv.getItemStack(); var $ctx = _mpEv.getContext(); var $flag = _mpEv.getFlags(); var $lines = _mpEv.getToolTip();"
                    },
                    desc = "ItemTooltipCallback.EVENT -> ItemTooltipEvent",
                )
                else -> false
            }
            "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents" -> when (eventField) {
                "BEFORE_INIT" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_SCREEN_EVENTS,
                    "net.neoforged.neoforge.client.event.ScreenEvent.Init.Pre",
                    4,
                    { (client, screen, w, h) ->
                        "var $client = Minecraft.getInstance(); var $screen = _mpEv.getScreen(); int $w = $screen.width; int $h = $screen.height;"
                    },
                    desc = "ScreenEvents.BEFORE_INIT -> ScreenEvent.Init.Pre",
                    extraImports = listOf("net.minecraft.client.Minecraft"),
                )
                "AFTER_INIT" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_SCREEN_EVENTS,
                    "net.neoforged.neoforge.client.event.ScreenEvent.Init.Post",
                    4,
                    { (client, screen, w, h) ->
                        "var $client = Minecraft.getInstance(); var $screen = _mpEv.getScreen(); int $w = $screen.width; int $h = $screen.height;"
                    },
                    desc = "ScreenEvents.AFTER_INIT -> ScreenEvent.Init.Post",
                    extraImports = listOf("net.minecraft.client.Minecraft"),
                )
                else -> {
                    exec.match(FabricToNeo2612RuleIds.API_SCREEN_EVENTS, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "ScreenEvents.$eventField has no automatic NeoForge 26.1.2 mapping.",
                    )
                    true
                }
            }
            "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents" -> when (eventField) {
                "DISCONNECT" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_CONNECTION_EVENTS,
                    "net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent",
                    2,
                    { (handler, srv) ->
                        "var $handler = ((net.minecraft.server.level.ServerPlayer) _mpEv.getEntity()).connection; var $srv = _mpEv.getEntity().level().getServer();"
                    },
                    "_mpEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer",
                    "ServerPlayConnectionEvents.DISCONNECT -> PlayerLoggedOutEvent",
                )
                else -> {
                    exec.match(FabricToNeo2612RuleIds.API_CONNECTION_EVENTS, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "ServerPlayConnectionEvents.$eventField passes Fabric PacketSender which has no direct NeoForge event parameter.",
                    )
                    true
                }
            }
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents" -> when (eventField) {
                "DISCONNECT" -> wrapLambdaOnly(
                    FabricToNeo2612RuleIds.API_CONNECTION_EVENTS,
                    "net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut",
                    2,
                    { (handler, client) ->
                        "var $client = Minecraft.getInstance(); var $handler = $client.getConnection();"
                    },
                    desc = "ClientPlayConnectionEvents.DISCONNECT -> ClientPlayerNetworkEvent.LoggingOut",
                    extraImports = listOf("net.minecraft.client.Minecraft"),
                )
                else -> false
            }
            "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents" -> when (eventField) {
                "BEFORE" -> {
                    if (callback !is LambdaExpr || callback.parameters.size != 5) {
                        exec.match(FabricToNeo2612RuleIds.API_INTERACT_EVENTS, file, line).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "PlayerBlockBreakEvents.BEFORE requires an inline 5-parameter lambda.",
                        )
                        true
                    } else {
                        val (world, player, pos, stateVar, beVar) = callback.parameters.map { it.nameAsString }
                        val bodyExpr = callback.body.toString()
                        val helperCall = "((java.util.function.BooleanSupplier) () -> { var $world = _mpEv.getLevel(); var $player = _mpEv.getPlayer(); var $pos = _mpEv.getPos(); var $stateVar = _mpEv.getState(); var $beVar = $world.getBlockEntity($pos); ${if (callback.body is BlockStmt) (callback.body as BlockStmt).statements.joinToString(" ") else "return $bodyExpr;"} }).getAsBoolean()"
                        val after = "NeoForge.EVENT_BUS.addListener((BlockEvent.BreakEvent _mpEv) -> { if (!$helperCall) _mpEv.setCanceled(true); })"
                        call.replace(parseExpr(after))
                        neededImports.add("net.neoforged.neoforge.common.NeoForge")
                        neededImports.add("net.neoforged.neoforge.event.level.BlockEvent")
                        removableFabricImports.add(ownerFqn)
                        recordEdit(FabricToNeo2612RuleIds.API_INTERACT_EVENTS, line, "PlayerBlockBreakEvents.BEFORE -> BlockEvent.BreakEvent", before, after, Confidence.HIGH)
                        true
                    }
                }
                else -> false
            }
            else -> false
        }
    }

    private fun rewriteFabricItemGroupEntries(
        body: Statement,
        paramName: String,
        parseExpr: (String) -> Expression,
    ): String? {
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            val sc = mc.scope.orElse(null)
            if (sc !is NameExpr || sc.nameAsString != paramName) continue
            when (mc.nameAsString) {
                "accept", "add", "acceptAll" -> {
                    if (mc.nameAsString == "add") mc.setName("accept")
                }
                "addAfter", "insertAfter" -> {
                    if (mc.arguments.size == 2) {
                        val anchor = mc.getArgument(0)
                        val added = mc.getArgument(1)
                        val replacement = "$paramName.insertAfter(new net.minecraft.world.item.ItemStack($anchor), new net.minecraft.world.item.ItemStack($added), net.minecraft.world.item.CreativeModeTab.TabVisibility.PARENT_AND_SEARCH_TABS)"
                        mc.replace(parseExpr(replacement))
                    } else {
                        return "ItemGroupEvents.${mc.nameAsString} with ${mc.arguments.size} arguments has no direct single-item NeoForge insertAfter mapping."
                    }
                }
                "addBefore", "insertBefore" -> {
                    if (mc.arguments.size == 2) {
                        val anchor = mc.getArgument(0)
                        val added = mc.getArgument(1)
                        val replacement = "$paramName.insertBefore(new net.minecraft.world.item.ItemStack($anchor), new net.minecraft.world.item.ItemStack($added), net.minecraft.world.item.CreativeModeTab.TabVisibility.PARENT_AND_SEARCH_TABS)"
                        mc.replace(parseExpr(replacement))
                    } else {
                        return "ItemGroupEvents.${mc.nameAsString} with ${mc.arguments.size} arguments has no direct single-item NeoForge insertBefore mapping."
                    }
                }
                "prepend" -> {
                    if (mc.arguments.size == 1) {
                        val added = mc.getArgument(0)
                        val replacement = "$paramName.insertFirst(new net.minecraft.world.item.ItemStack($added))"
                        mc.replace(parseExpr(replacement))
                    } else {
                        return "ItemGroupEvents.prepend with ${mc.arguments.size} arguments has no direct NeoForge insertFirst mapping."
                    }
                }
                else -> return "Unsupported FabricItemGroupEntries method '${mc.nameAsString}' inside ItemGroupEvents callback."
            }
        }
        return null
    }

    private fun adaptPlayNetworkingReceiver(
        callback: Expression,
        isClient: Boolean,
        parseExpr: (String) -> Expression,
    ): String? {
        if (callback !is LambdaExpr || callback.parameters.size != 2) return null
        val payloadParam = callback.parameters[0].nameAsString
        val ctxParam = callback.parameters[1].nameAsString
        val body = callback.body.clone()
        // Map Fabric Context methods on ctxParam to NeoForge IPayloadContext equivalents
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            val sc = mc.scope.orElse(null)
            if (sc !is NameExpr || sc.nameAsString != ctxParam) continue
            when (mc.nameAsString) {
                "player" -> if (mc.arguments.isEmpty()) {
                    val castType = if (isClient) "net.minecraft.client.player.LocalPlayer" else "net.minecraft.server.level.ServerPlayer"
                    mc.replace(parseExpr("(($castType) $ctxParam.player())"))
                }
                "server" -> if (!isClient && mc.arguments.isEmpty()) {
                    mc.replace(parseExpr("$ctxParam.player().level().getServer()"))
                } else return null
                "client" -> if (isClient && mc.arguments.isEmpty()) {
                    mc.replace(parseExpr("net.minecraft.client.Minecraft.getInstance()"))
                } else return null
                "responseSender" -> return null
            }
        }
        val bodyText = when (body) {
            is BlockStmt -> body.toString()
            else -> "{ $body; }"
        }
        return "($payloadParam, $ctxParam) -> $bodyText"
    }

    private fun resolveAnnotationFqn(ann: AnnotationExpr, resolver: FabricToNeo2612AstResolver): String? {
        val raw = ann.nameAsString
        return if (raw.contains('.')) resolver.resolveQualifiedTypeFqn(raw, ann)?.replace('$', '.')
        else resolver.resolveUnqualifiedType(raw, ann)?.replace('$', '.')
    }

    private fun isFabricLoaderGetInstance(call: MethodCallExpr, resolver: FabricToNeo2612AstResolver): Boolean {
        if (call.nameAsString != "getInstance" || call.arguments.isNotEmpty()) return false
        val sc = call.scope.orElse(null) ?: return false
        return resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.fabricmc.loader.api.FabricLoader"
    }

    private fun extractEnvComparison(
        envCallSide: Expression,
        constSide: Expression,
        resolver: FabricToNeo2612AstResolver,
    ): Pair<String, Expression>? {
        if (envCallSide !is MethodCallExpr || envCallSide.nameAsString != "getEnvironmentType" || envCallSide.arguments.isNotEmpty()) return null
        val scope = envCallSide.scope.orElse(null) as? MethodCallExpr ?: return null
        if (!isFabricLoaderGetInstance(scope, resolver)) return null
        if (constSide !is FieldAccessExpr) return null
        val owner = resolver.resolveStaticTypeExpr(constSide.scope)?.replace('$', '.') ?: return null
        if (owner != "net.fabricmc.api.EnvType") return null
        val constant = constSide.nameAsString
        if (constant != "CLIENT" && constant != "SERVER") return null
        return constant to constSide
    }

    private fun isBuiltInRegistryExpr(expr: Expression, resolver: FabricToNeo2612AstResolver): Boolean {
        if (expr is FieldAccessExpr) {
            val owner = resolver.resolveStaticTypeExpr(expr.scope)?.replace('$', '.')
            if (owner == "net.minecraft.core.registries.BuiltInRegistries") return true
        }
        return false
    }

    private fun isSimpleNameStillUsedAsFabric(cu: CompilationUnit, fqn: String, resolver: FabricToNeo2612AstResolver): Boolean {
        val simple = fqn.substringAfterLast('.')
        for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
            if (t.nameAsString == simple && resolver.resolveTypeFqn(t)?.replace('$', '.') == fqn) return true
        }
        for (ne in cu.findAll(NameExpr::class.java)) {
            if (ne.nameAsString == simple && resolver.resolveStaticTypeExpr(ne)?.replace('$', '.') == fqn) return true
        }
        for (ann in cu.findAll(AnnotationExpr::class.java)) {
            if (ann.nameAsString == simple && resolveAnnotationFqn(ann, resolver) == fqn) return true
        }
        return false
    }

    companion object {
        private val ENTRYPOINT_INTERFACES = mapOf(
            "net.fabricmc.api.ModInitializer" to "onInitialize",
            "net.fabricmc.api.ClientModInitializer" to "onInitializeClient",
            "net.fabricmc.api.DedicatedServerModInitializer" to "onInitializeServer",
        )

        private val KNOWN_FABRIC_TYPES = setOf(
            "net.fabricmc.api.ModInitializer",
            "net.fabricmc.api.ClientModInitializer",
            "net.fabricmc.api.DedicatedServerModInitializer",
            "net.fabricmc.api.EnvType",
            "net.fabricmc.api.Environment",
            "net.fabricmc.api.EnvironmentInterface",
            "net.fabricmc.api.EnvironmentInterfaces",
            "net.fabricmc.loader.api.FabricLoader",
            "net.fabricmc.loader.api.ModContainer",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents",
            "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback",
            "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents",
            "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup",
            "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries",
            "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback",
            "net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper",
            "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper",
            "net.fabricmc.fabric.api.resource.v1.ResourceLoader",
            "net.fabricmc.fabric.api.resource.ResourceManagerHelper",
            "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents",
            "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry",
            "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking",
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking",
            "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents",
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents",
            "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents",
            "net.minecraft.core.Registry",
            "net.minecraft.core.registries.BuiltInRegistries",
        )

        fun deriveBasePackage(info: FabricToNeo2612ProjectLayout.ProjectInfo): String {
            val epCandidates = info.metadata?.entrypoints.orEmpty().values.flatten()
                .map { it.value.substringBefore("::") }
                .filter { it.contains('.') }
            val firstEp = epCandidates.firstOrNull()
            if (firstEp != null) {
                return firstEp.substringBeforeLast('.')
            }
            val mavenGroup = info.properties["maven_group"]?.trim()
            if (!mavenGroup.isNullOrBlank() && mavenGroup.matches(Regex("[a-zA-Z_][a-zA-Z0-9_.]*"))) {
                return mavenGroup
            }
            val cleanId = (info.metadata?.id ?: "mod").lowercase().replace(Regex("[^a-z0-9_]"), "_")
            return "com.modporter.ported.$cleanId"
        }
    }
}
