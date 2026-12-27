package com.modporter.rules.neoforge2612tofabric2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * AST + SymbolSolver-backed NeoForge 26.1.2 -> Fabric 26.1.2 migration pass.
 * Handles `@Mod`, `@EventBusSubscriber`/`@SubscribeEvent`, `FMLLoader`/`FMLEnvironment`/`ModList`/
 * `FMLPaths`/`Dist`, `DeferredRegister`/`DeferredHolder`/`DeferredItem`/`DeferredBlock`,
 * `RegisterEvent`, `NeoForge.EVENT_BUS`, `IEventBus` listeners, and `neoforge:add_spawns` JSON
 * biome modifiers — while leaving shadowed user types untouched and refusing non-lossless APIs.
 */
internal class NeoToFabric2612ApiPass(
    private val sdk: NeoToFabric2612SdkContext,
) : Pass {
    override val name = "NeoForge 26.1.2 -> Fabric 26.1.2 Loader, Registry & Event APIs"
    override val order = 10

    override val registeredRuleIds = setOf(
        NeoToFabric2612RuleIds.ENTRYPOINT_MOD_ANNOTATION,
        NeoToFabric2612RuleIds.ENTRYPOINT_EVENT_SUBSCRIBER,
        NeoToFabric2612RuleIds.LOADER_FML_LOADER,
        NeoToFabric2612RuleIds.LOADER_DIST,
        NeoToFabric2612RuleIds.API_DEFERRED_REGISTER,
        NeoToFabric2612RuleIds.API_REGISTER_EVENT,
        NeoToFabric2612RuleIds.API_SERVER_LIFECYCLE,
        NeoToFabric2612RuleIds.API_TICK_EVENTS,
        NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS,
        NeoToFabric2612RuleIds.API_CONNECTION_EVENTS,
        NeoToFabric2612RuleIds.API_COMMANDS,
        NeoToFabric2612RuleIds.API_CREATIVE_TABS,
        NeoToFabric2612RuleIds.API_TOOLTIPS,
        NeoToFabric2612RuleIds.API_KEY_MAPPINGS,
        NeoToFabric2612RuleIds.API_RESOURCE_RELOAD,
        NeoToFabric2612RuleIds.API_SCREEN_EVENTS,
        NeoToFabric2612RuleIds.API_INTERACT_EVENTS,
        NeoToFabric2612RuleIds.API_LOOT_TABLES,
        NeoToFabric2612RuleIds.API_ENTITIES,
        NeoToFabric2612RuleIds.API_BIOME_MODIFIERS,
        NeoToFabric2612RuleIds.API_MOD_LIFECYCLE,
        NeoToFabric2612RuleIds.API_NETWORKING,
        NeoToFabric2612RuleIds.API_PARTICLES,
        NeoToFabric2612RuleIds.API_BLOCK_COLORS,
        NeoToFabric2612RuleIds.API_CONFIG,
        NeoToFabric2612RuleIds.API_TAGS,
        NeoToFabric2612RuleIds.BUILD_DATAGEN_CLEANUP,
    )

    internal data class EventBridgeSpec(
        val neoFqn: String,
        val wrapperSimpleName: String,
        val isModBus: Boolean,
        val isClientOnly: Boolean,
        val ruleId: String,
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
        state.resetForRun()
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()

        fun finish(): PassResult {
            val result = exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds)).safeDecisions(root)
            state.recordBlocking(result)
            return result
        }

        // Fail-closed metadata gate BEFORE mutating any Java files
        val modsToml = info.modsTomlFile
        val meta = info.metadata
        val modId = meta?.modId?.trim().orEmpty()
        if (modsToml == null || meta == null || modId.isBlank()) {
            exec.match(
                NeoToFabric2612RuleIds.ENTRYPOINT_MOD_ANNOTATION,
                modsToml ?: root.resolve("src/main/resources/META-INF/neoforge.mods.toml"),
                1,
            ).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                info.modsTomlParseError
                    ?: "META-INF/neoforge.mods.toml is missing or omits required non-blank 'modId'; refusing without guessing a modId.",
            )
            return finish()
        }
        if (meta.modsBlockCount > 1) {
            exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_MOD_ANNOTATION, modsToml, 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET,
                "META-INF/neoforge.mods.toml declares ${meta.modsBlockCount} [[mods]] entries; refusing ambiguous mod migration.",
            )
            return finish()
        }
        if (meta.version.isBlank() || meta.license.isBlank() || (meta.modLoader.isNotBlank() && meta.modLoader != "javafml")) {
            // Defer refusal reporting cleanly to BuildAndMetadataPass without mutating Java files here
            return finish()
        }

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        val sourceSolver = sdk.createSourceSolver(info)
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)
        fun parseExpr(src: String): Expression =
            parser.parseExpression<Expression>(src).result.orElseThrow { IllegalStateException("Failed to parse expression: $src") }
        fun parseStmt(src: String): Statement =
            parser.parseStatement(src).result.orElseThrow { IllegalStateException("Failed to parse statement: $src") }
        fun parseType(src: String): ClassOrInterfaceType =
            parser.parseClassOrInterfaceType(src).result.orElseThrow { IllegalStateException("Failed to parse type: $src") }

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val res = parser.parse(file)
            if (!res.isSuccessful || res.result.isEmpty) {
                exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_MOD_ANNOTATION, file, 1)
                    .refuse(RefusalCategory.NON_LOSSLESS_FEATURE, "Failed to parse Java AST (${res.problems.size} problems).")
                continue
            }
            parsed[file] = res.result.get()
        }

        val allTypes = NeoToFabric2612AstResolver.collectProjectTypes(parsed)
        state.modId = modId
        state.basePackage = deriveBasePackage(info, parsed, modId)
        val bridgePkg = "${state.basePackage}.modporter_fabric"

        // Step 0: Migrate NeoForge JSON biome modifiers (neoforge:add_spawns -> Fabric BiomeModifications)
        migrateBiomeModifierJsons(info, state, changes, exec)

        // Step 0b: AST-proven build-time GatherDataEvent datagen cleanup (only when zero runtime callers exist)
        cleanupUnreachableDatagen(info, parsed, allTypes, state, changes, exec)

        // Step 1: Migrate each Java CompilationUnit
        val crossFileModified = linkedSetOf<Path>()
        var syntheticRegCounter = 0
        for ((file, cu) in parsed) {
            val resolver = NeoToFabric2612AstResolver(
                cu = cu,
                allTypes = allTypes,
                symbolSolverActive = sourceSolver != null,
                knownTypeFqns = KNOWN_NEOFORGE_TYPES,
                typeSolver = sourceSolver,
                sdk = sdk,
            )

            var modified = false
            val neededImports = linkedSetOf<String>()
            val removableNeoImports = linkedSetOf<String>()

            fun recordEdit(ruleId: String, line: Int, desc: String, before: String, after: String) {
                exec.match(ruleId, file, line).accept()
                changes.add(Change(file, line, desc, before, after, Confidence.HIGH, ruleId))
                modified = true
            }

            // 1a. Detect shadowed NeoForge owners when explicit/wildcard NeoForge import is also present
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isPresent) continue
                val simple = t.nameAsString
                val expectedNeo = SHADOW_CHECK_TYPES[simple] ?: continue
                if (resolver.isShadowedNeoForgeType(simple, t, expectedNeo)) {
                    val line = t.begin.map { it.line }.orElse(1)
                    exec.match(NeoToFabric2612RuleIds.LOADER_FML_LOADER, file, line).refuse(
                        RefusalCategory.SHADOWED_OWNER,
                        "Type '$simple' is shadowed by a local/nested/same-package declaration while NeoForge '$expectedNeo' is also imported; refusing ambiguous rewrite.",
                    )
                }
            }

            // 1b. Process @Mod and @EventBusSubscriber annotations
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsFqn = resolver.typeDeclFqn(cls)

                // @Mod
                val modAnns = cls.annotations.filter { resolveAnnotationFqn(it, resolver) == "net.neoforged.fml.common.Mod" }
                for (ann in modAnns) {
                    val line = ann.begin.map { it.line }.orElse(1)
                    val (declaredId, side) = parseModAnnotation(ann, cls, resolver, allTypes)
                    if (declaredId != null && declaredId != modId) {
                        exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_MOD_ANNOTATION, file, line).refuse(
                            RefusalCategory.AMBIGUOUS_TARGET,
                            "@Mod on '${cls.nameAsString}' declares modId '$declaredId' which does not match neoforge.mods.toml modId '$modId'.",
                        )
                        continue
                    }
                    val ctorParams = detectModConstructorParams(cls, resolver)
                    if (ctorParams == null) {
                        exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_MOD_ANNOTATION, file, line).refuse(
                            RefusalCategory.UNSUPPORTED_LOADER_API,
                            "@Mod class '${cls.nameAsString}' has unsupported constructor parameters (supported: any combination of IEventBus, ModContainer, Dist).",
                        )
                        continue
                    }
                    if (!ensurePublicForCrossPackageBootstrap(cls, file)) {
                        exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_MOD_ANNOTATION, file, line).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "@Mod class '${cls.nameAsString}' in '${file.fileName}' cannot be legally promoted to public for cross-package Fabric bootstrap (JLS §7.6 / private visibility).",
                        )
                        continue
                    }
                    val before = ann.toString()
                    ann.remove()
                    for (ctor in cls.constructors) {
                        if (!ctor.isPublic && !ctor.isPrivate) {
                            ctor.setProtected(false)
                            ctor.modifiers.add(0, Modifier.publicModifier())
                        }
                    }
                    state.modEntrypoints.add(NeoToFabric2612SdkContext.ModEntrypointSpec(clsFqn, ctorParams, side))
                    if (NeoToFabric2612SdkContext.ModCtorParam.BUS in ctorParams ||
                        NeoToFabric2612SdkContext.ModCtorParam.CONTAINER in ctorParams
                    ) {
                        state.needsBusBridge = true
                    }
                    if (side == NeoToFabric2612SdkContext.TargetSide.CLIENT) state.needsClientBootstrap = true
                    if (side == NeoToFabric2612SdkContext.TargetSide.SERVER) state.needsServerBootstrap = true
                    removableNeoImports.add("net.neoforged.fml.common.Mod")
                    removableNeoImports.add("net.neoforged.api.distmarker.Dist")
                    recordEdit(
                        NeoToFabric2612RuleIds.ENTRYPOINT_MOD_ANNOTATION,
                        line,
                        "Convert @Mod entrypoint '${cls.nameAsString}' ($side) for Fabric bootstrap",
                        before,
                        "(registered via ModporterFabricBootstrap)",
                    )
                }

                // @EventBusSubscriber
                val subAnns = cls.annotations.filter {
                    resolveAnnotationFqn(it, resolver) == "net.neoforged.fml.common.EventBusSubscriber"
                }
                for (ann in subAnns) {
                    val line = ann.begin.map { it.line }.orElse(1)
                    val (declaredModId, side) = parseEventBusSubscriberAnnotation(ann, cls, resolver, allTypes)
                    if (declaredModId != null && declaredModId != modId) {
                        exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_EVENT_SUBSCRIBER, file, line).refuse(
                            RefusalCategory.AMBIGUOUS_TARGET,
                            "@EventBusSubscriber on '${cls.nameAsString}' targets modId '$declaredModId' != '$modId'.",
                        )
                        continue
                    }
                    var subscriberOk = true
                    for (m in cls.methods) {
                        val subMethodAnns = m.annotations.filter {
                            resolveAnnotationFqn(it, resolver) == "net.neoforged.bus.api.SubscribeEvent"
                        }
                        if (subMethodAnns.isEmpty()) continue
                        val mLine = m.begin.map { it.line }.orElse(line)
                        if (!m.isStatic || m.parameters.size != 1) {
                            exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_EVENT_SUBSCRIBER, file, mLine).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "@SubscribeEvent method '${cls.nameAsString}#${m.nameAsString}' must be static with 1 event parameter.",
                            )
                            subscriberOk = false
                            continue
                        }
                        val paramFqn = resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.')
                        val evSpec = paramFqn?.let { SUPPORTED_EVENTS[it] }
                        if (evSpec == null) {
                            exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_EVENT_SUBSCRIBER, file, mLine).refuse(
                                RefusalCategory.UNSUPPORTED_LOADER_API,
                                "@SubscribeEvent method '${cls.nameAsString}#${m.nameAsString}' uses unsupported NeoForge event '${paramFqn ?: m.parameters[0].type}'.",
                            )
                            subscriberOk = false
                            continue
                        }
                        val effectiveSide = if (evSpec.isClientOnly) NeoToFabric2612SdkContext.TargetSide.CLIENT else side
                        state.subscriberMethods.add(
                            NeoToFabric2612SdkContext.SubscriberMethodSpec(
                                classFqn = clsFqn,
                                methodName = m.nameAsString,
                                eventFqn = evSpec.neoFqn,
                                isModBusEvent = evSpec.isModBus,
                                side = effectiveSide,
                            )
                        )
                        if (evSpec.isModBus) state.needsBusBridge = true
                        if (evSpec.neoFqn == "net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent") {
                            state.needsNetworkingBridge = true
                            state.needsClientEventsBridge = true
                            state.needsClientBootstrap = true
                        }
                        if (evSpec.neoFqn.startsWith("net.neoforged.fml.event.config.ModConfigEvent")) {
                            state.needsConfigBridge = true
                        }
                        if (evSpec.isClientOnly) {
                            state.needsClientEventsBridge = true
                            state.needsClientBootstrap = true
                        } else {
                            state.needsEventsBridge = true
                            if (effectiveSide == NeoToFabric2612SdkContext.TargetSide.CLIENT) state.needsClientBootstrap = true
                            if (effectiveSide == NeoToFabric2612SdkContext.TargetSide.SERVER) state.needsServerBootstrap = true
                        }
                        if (!ensurePublicForCrossPackageBootstrap(cls, file)) {
                            exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_EVENT_SUBSCRIBER, file, mLine).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "@EventBusSubscriber class '${cls.nameAsString}' in '${file.fileName}' cannot be legally promoted to public for cross-package Fabric bootstrap (JLS §7.6 / private visibility).",
                            )
                            subscriberOk = false
                            continue
                        }
                        for (ma in subMethodAnns) ma.remove()
                        if (!m.isPublic && !m.isPrivate) {
                            m.setProtected(false)
                            m.modifiers.add(0, Modifier.publicModifier())
                        }
                        removableNeoImports.add("net.neoforged.bus.api.SubscribeEvent")
                        recordEdit(
                            NeoToFabric2612RuleIds.ENTRYPOINT_EVENT_SUBSCRIBER,
                            mLine,
                            "Register @SubscribeEvent '${cls.nameAsString}#${m.nameAsString}' on Fabric bridge",
                            "@SubscribeEvent ${m.nameAsString}",
                            "(wired in Fabric bootstrap)",
                        )
                    }
                    if (subscriberOk) {
                        val before = ann.toString()
                        ann.remove()
                        removableNeoImports.add("net.neoforged.fml.common.EventBusSubscriber")
                        removableNeoImports.add("net.neoforged.api.distmarker.Dist")
                        recordEdit(
                            NeoToFabric2612RuleIds.ENTRYPOINT_EVENT_SUBSCRIBER,
                            line,
                            "Remove @EventBusSubscriber on '${cls.nameAsString}'",
                            before,
                            "(wired in Fabric bootstrap)",
                        )
                    }
                }
            }

            // Detect NeoForge-transitive NightConfig (core / toml) direct usage so BuildPass declares & JiJ-bundles it on Fabric Loom
            for (imp in cu.imports) {
                val impName = imp.nameAsString
                if (impName == "com.electronwill.nightconfig.toml" || impName.startsWith("com.electronwill.nightconfig.toml.")) {
                    state.needsNightConfigCore = true
                    state.needsNightConfigToml = true
                } else if (impName == "com.electronwill.nightconfig.core" || impName.startsWith("com.electronwill.nightconfig.core.")) {
                    state.needsNightConfigCore = true
                }
            }
            val rawCuText = cu.toString()
            if (rawCuText.contains("com.electronwill.nightconfig.toml.")) {
                state.needsNightConfigCore = true
                state.needsNightConfigToml = true
            } else if (rawCuText.contains("com.electronwill.nightconfig.core.")) {
                state.needsNightConfigCore = true
            }

            // 1c. BinaryExpr: FMLLoader.getCurrent().getLoadingModList().getModFileById(x) != null / == null
            for (bin in cu.findAll(BinaryExpr::class.java).toList()) {
                if (bin.operator != BinaryExpr.Operator.NOT_EQUALS && bin.operator != BinaryExpr.Operator.EQUALS) continue
                val (callExpr, isNullCheck) = when {
                    bin.left is MethodCallExpr && bin.right.isNullLiteralExpr -> bin.left as MethodCallExpr to true
                    bin.right is MethodCallExpr && bin.left.isNullLiteralExpr -> bin.right as MethodCallExpr to true
                    else -> continue
                }
                if (!isNullCheck) continue
                if (isLoadingModListGetModFileById(callExpr, resolver)) {
                    val line = bin.begin.map { it.line }.orElse(1)
                    val before = bin.toString()
                    val arg = callExpr.getArgument(0).toString()
                    val after = if (bin.operator == BinaryExpr.Operator.NOT_EQUALS) {
                        "FabricLoader.getInstance().isModLoaded($arg)"
                    } else {
                        "(!FabricLoader.getInstance().isModLoaded($arg))"
                    }
                    bin.replace(parseExpr(after))
                    neededImports.add("net.fabricmc.loader.api.FabricLoader")
                    removableNeoImports.add("net.neoforged.fml.loading.FMLLoader")
                    recordEdit(NeoToFabric2612RuleIds.LOADER_FML_LOADER, line, "FMLLoader loading mod check -> FabricLoader.isModLoaded", before, after)
                }
            }

            // 1d. MethodCallExpr rewrites (deepest-first)
            val calls = cu.findAll(MethodCallExpr::class.java).sortedByDescending { nodeDepth(it) }
            // Establish ownership on the source AST before rewriting the inner builder call.
            val orderedTabs = calls.filter { candidate ->
                candidate.nameAsString in setOf("withTabsBefore", "withTabsAfter") &&
                    candidate.scope.map { isCreativeTabBuilderChain(it, resolver) }.orElse(false)
            }
            for (call in calls) {
                if (call.findAncestor(CompilationUnit::class.java).isEmpty) continue
                val line = call.begin.map { it.line }.orElse(1)
                val scope = call.scope.orElse(null)

                // FMLLoader.getCurrent().getDist() / FMLEnvironment.getDist()
                if (call.nameAsString == "getDist" && call.arguments.isEmpty() && scope != null) {
                    if (isFmlLoaderCurrentOrEnv(scope, resolver)) {
                        val before = call.toString()
                        val after = "FabricLoader.getInstance().getEnvironmentType()"
                        call.replace(parseExpr(after))
                        neededImports.add("net.fabricmc.loader.api.FabricLoader")
                        removableNeoImports.add("net.neoforged.fml.loading.FMLLoader")
                        removableNeoImports.add("net.neoforged.fml.loading.FMLEnvironment")
                        recordEdit(NeoToFabric2612RuleIds.LOADER_FML_LOADER, line, "FMLLoader/FMLEnvironment.getDist() -> FabricLoader.getEnvironmentType()", before, after)
                        continue
                    }
                }

                // FMLLoader.getCurrent().isProduction() / FMLEnvironment.isProduction()
                if (call.nameAsString == "isProduction" && call.arguments.isEmpty() && scope != null) {
                    if (isFmlLoaderCurrentOrEnv(scope, resolver)) {
                        val before = call.toString()
                        val after = "(!FabricLoader.getInstance().isDevelopmentEnvironment())"
                        call.replace(parseExpr(after))
                        neededImports.add("net.fabricmc.loader.api.FabricLoader")
                        removableNeoImports.add("net.neoforged.fml.loading.FMLLoader")
                        removableNeoImports.add("net.neoforged.fml.loading.FMLEnvironment")
                        recordEdit(NeoToFabric2612RuleIds.LOADER_FML_LOADER, line, "FMLLoader/FMLEnvironment.isProduction() -> !FabricLoader.isDevelopmentEnvironment()", before, after)
                        continue
                    }
                }

                // ModList.get().isLoaded(id) / ModList.get().getModContainerById(id)
                if ((call.nameAsString == "isLoaded" || call.nameAsString == "getModContainerById") &&
                    call.arguments.size == 1 && scope is MethodCallExpr && scope.nameAsString == "get" && scope.arguments.isEmpty()
                ) {
                    val mlOwner = scope.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                    if (mlOwner == "net.neoforged.fml.ModList") {
                        val before = call.toString()
                        val arg = call.getArgument(0).toString()
                        val after = if (call.nameAsString == "isLoaded") {
                            "FabricLoader.getInstance().isModLoaded($arg)"
                        } else {
                            "FabricLoader.getInstance().getModContainer($arg)"
                        }
                        call.replace(parseExpr(after))
                        neededImports.add("net.fabricmc.loader.api.FabricLoader")
                        removableNeoImports.add("net.neoforged.fml.ModList")
                        recordEdit(NeoToFabric2612RuleIds.LOADER_FML_LOADER, line, "ModList.${call.nameAsString} -> FabricLoader", before, after)
                        continue
                    }
                }

                // FMLPaths.CONFIGDIR.get() / FMLPaths.GAMEDIR.get()
                if (call.nameAsString == "get" && call.arguments.isEmpty() && scope is FieldAccessExpr) {
                    val pathOwner = resolver.resolveStaticTypeExpr(scope.scope)?.replace('$', '.')
                    if (pathOwner == "net.neoforged.fml.loading.FMLPaths") {
                        val targetMethod = when (scope.nameAsString) {
                            "CONFIGDIR" -> "getConfigDir"
                            "GAMEDIR" -> "getGameDir"
                            else -> null
                        }
                        if (targetMethod != null) {
                            val before = call.toString()
                            val after = "FabricLoader.getInstance().$targetMethod()"
                            call.replace(parseExpr(after))
                            neededImports.add("net.fabricmc.loader.api.FabricLoader")
                            removableNeoImports.add("net.neoforged.fml.loading.FMLPaths")
                            recordEdit(NeoToFabric2612RuleIds.LOADER_FML_LOADER, line, "FMLPaths.${scope.nameAsString}.get() -> FabricLoader.$targetMethod()", before, after)
                            continue
                        }
                    }
                }

                // Logical side is derived from the event level, including on an integrated server.
                if (call.nameAsString in setOf("isClient", "isServer") && call.arguments.isEmpty() &&
                    scope is MethodCallExpr && scope.nameAsString == "getSide" && scope.arguments.isEmpty()
                ) {
                    val receiver = scope.scope.orElse(null)
                    val type = receiver?.let { resolver.resolveExprType(it)?.replace('$', '.') }
                    if (receiver != null && type in setOf(
                            "net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickItem",
                            "net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteract",
                            "net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteractSpecific",
                        )
                    ) {
                        val before = call.toString()
                        val predicate = if (call.nameAsString == "isServer") "!" else ""
                        val after = "($predicate$receiver.getLevel().isClientSide())"
                        call.replace(parseExpr(after))
                        recordEdit(NeoToFabric2612RuleIds.API_INTERACT_EVENTS, line, "Resolve player interaction side from its level", before, after)
                        continue
                    }
                }

                // Dist.isClient() / Dist.isDedicatedServer() (also matches scope already rewritten to FabricLoader.getInstance().getEnvironmentType())
                if ((call.nameAsString == "isClient" || call.nameAsString == "isDedicatedServer") &&
                    call.arguments.isEmpty() && scope != null
                ) {
                    val scopeType = resolver.resolveExprType(scope)?.replace('$', '.')
                    val isRewrittenEnvType = scope is MethodCallExpr &&
                        scope.nameAsString == "getEnvironmentType" &&
                        scope.toString().contains("FabricLoader.getInstance()")
                    if (scopeType == "net.neoforged.api.distmarker.Dist" ||
                        scopeType == "net.fabricmc.api.EnvType" ||
                        isRewrittenEnvType
                    ) {
                        val before = call.toString()
                        val envConst = if (call.nameAsString == "isClient") "EnvType.CLIENT" else "EnvType.SERVER"
                        val after = "(($scope) == $envConst)"
                        call.replace(parseExpr(after))
                        neededImports.add("net.fabricmc.api.EnvType")
                        removableNeoImports.add("net.neoforged.api.distmarker.Dist")
                        recordEdit(NeoToFabric2612RuleIds.LOADER_DIST, line, "Dist.${call.nameAsString}() -> == $envConst", before, after)
                        continue
                    }
                }

                // NeoForge CreativeModeTab.builder() (0-arg patch) -> FabricCreativeModeTab.builder()
                if (call.nameAsString == "builder" && call.arguments.isEmpty() && scope != null) {
                    val owner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (owner == "net.minecraft.world.item.CreativeModeTab") {
                        val before = call.toString()
                        val after = "FabricCreativeModeTab.builder()"
                        call.replace(parseExpr(after))
                        neededImports.add("net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab")
                        recordEdit(NeoToFabric2612RuleIds.API_CREATIVE_TABS, line, "CreativeModeTab.builder() -> FabricCreativeModeTab.builder()", before, after)
                        continue
                    }
                }

                // Even a constant tab key changes user-visible order. Do not discard its evaluation.
                if (orderedTabs.any { it === call }) {
                    exec.match(NeoToFabric2612RuleIds.API_CREATIVE_TABS, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "CreativeModeTab.Builder.${call.nameAsString} has no proven Fabric ordering equivalent.",
                    )
                    continue
                }

                // ModContainer.registerConfig (lossless for ModConfig.Type + ModConfigSpec) vs registerExtensionPoint (always refused)
                if ((call.nameAsString == "registerConfig" || call.nameAsString == "registerExtensionPoint") && scope != null) {
                    val scopeType = resolver.resolveExprType(scope)?.replace('$', '.')
                    if (scopeType == "net.neoforged.fml.ModContainer") {
                        if (call.nameAsString == "registerConfig" && call.arguments.size in 2..3) {
                            val typeArg = call.getArgument(0)
                            val specArg = call.getArgument(1)
                            val typeArgFqn = resolver.resolveExprType(typeArg)?.replace('$', '.')
                            val specArgFqn = resolveModConfigSpecExprFqn(specArg, resolver)
                            val fileNameOk = if (call.arguments.size == 3) {
                                val fnArg = call.getArgument(2)
                                fnArg is StringLiteralExpr && CONFIG_FILE_NAME.matches(fnArg.asString()) &&
                                    runCatching {
                                        // The loader repeats this check against its actual runtime config directory.
                                        state.project.checkFile(root.resolve("config").resolve(fnArg.asString()))
                                    }.isSuccess
                            } else true
                            if (!fileNameOk) {
                                exec.match(NeoToFabric2612RuleIds.API_CONFIG, file, line).refuse(
                                    RefusalCategory.NON_LOSSLESS_FEATURE,
                                    "registerConfig requires a proven safe literal config filename.",
                                )
                                continue
                            }
                            val validType = typeArgFqn == "net.neoforged.fml.config.ModConfig.Type" ||
                                typeArgFqn == "$bridgePkg.ModporterFabricConfig.ModConfig.Type"
                            val validSpec = specArgFqn == "net.neoforged.neoforge.common.ModConfigSpec" ||
                                specArgFqn == "$bridgePkg.ModporterFabricConfig.ModConfigSpec"
                            if (validType && validSpec) {
                                state.needsConfigBridge = true
                                state.needsBusBridge = true
                                state.needsEventsBridge = true
                                recordEdit(
                                    NeoToFabric2612RuleIds.API_CONFIG,
                                    line,
                                    "Bind ModContainer.registerConfig to Fabric TOML config bridge",
                                    call.toString(),
                                    call.toString(),
                                )
                                continue
                            }
                            exec.match(NeoToFabric2612RuleIds.API_CONFIG, file, line).refuse(
                                RefusalCategory.UNSUPPORTED_LOADER_API,
                                "ModContainer.registerConfig requires statically proven ModConfig.Type and ModConfigSpec arguments (resolved type='${typeArgFqn ?: "unknown"}', spec='${specArgFqn ?: "unknown"}').",
                            )
                            continue
                        }
                        exec.match(NeoToFabric2612RuleIds.LOADER_FML_LOADER, file, line).refuse(
                            RefusalCategory.UNSUPPORTED_LOADER_API,
                            "ModContainer.${call.nameAsString} uses NeoForge extension-point/config APIs with no lossless Fabric 26.1.2 equivalent.",
                        )
                        continue
                    }
                }

                // Statically-proven NeoForge.EVENT_BUS.register(this | new ExactClass(...)) -> explicit addListener calls; refuse dynamic reflection
                if (call.nameAsString == "register" && scope != null && isNeoForgeEventBus(scope, resolver)) {
                    if (tryRewriteStaticEventBusRegister(
                            call = call,
                            currentFile = file,
                            resolver = resolver,
                            parsed = parsed,
                            allTypes = allTypes,
                            sourceSolver = sourceSolver,
                            bridgePkg = bridgePkg,
                            state = state,
                            nextRegIdx = { syntheticRegCounter++ },
                            crossFileModified = crossFileModified,
                            parseStmt = ::parseStmt,
                            parseExpr = ::parseExpr,
                            removableNeoImports = removableNeoImports,
                            recordEdit = ::recordEdit,
                        )
                    ) {
                        continue
                    }
                    exec.match(NeoToFabric2612RuleIds.ENTRYPOINT_EVENT_SUBSCRIBER, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Dynamic NeoForge.EVENT_BUS.register(...) reflection registration cannot be proven lossless; use explicit addListener(...) or @EventBusSubscriber.",
                    )
                    continue
                }

                // NeoForge ServerCommonPacketListenerImpl.send(CustomPacketPayload) -> send(new ClientboundCustomPayloadPacket(payload))
                if (call.nameAsString == "send" && call.arguments.size == 1 && scope != null) {
                    if (isServerPacketListenerExpr(scope, resolver)) {
                        val arg = call.getArgument(0)
                        val argTypeFqn = resolver.resolveExprType(arg)?.replace('$', '.')
                        if (argTypeFqn != null && isCustomPacketPayloadType(argTypeFqn, allTypes, sourceSolver)) {
                            val before = call.toString()
                            call.setArgument(
                                0,
                                parseExpr("new net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket($arg)"),
                            )
                            recordEdit(
                                NeoToFabric2612RuleIds.API_NETWORKING,
                                line,
                                "Wrap CustomPacketPayload in ClientboundCustomPayloadPacket for ServerCommonPacketListenerImpl.send",
                                before,
                                call.toString(),
                            )
                            continue
                        }
                    }
                }

                // FakePlayerFactory.getMinecraft(level) / FakePlayerFactory.get(level, profile) -> Fabric FakePlayer.get(...)
                if (scope != null && resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') == "net.neoforged.neoforge.common.util.FakePlayerFactory") {
                    if (call.nameAsString == "getMinecraft" && call.arguments.size == 1) {
                        val before = call.toString()
                        val after = "FakePlayer.get(${call.getArgument(0)})"
                        call.replace(parseExpr(after))
                        neededImports.add("net.fabricmc.fabric.api.entity.FakePlayer")
                        removableNeoImports.add("net.neoforged.neoforge.common.util.FakePlayerFactory")
                        recordEdit(NeoToFabric2612RuleIds.API_ENTITIES, line, "FakePlayerFactory.getMinecraft -> Fabric FakePlayer.get", before, after)
                        continue
                    } else if (call.nameAsString == "get" && call.arguments.size == 2) {
                        val before = call.toString()
                        val after = "FakePlayer.get(${call.getArgument(0)}, ${call.getArgument(1)})"
                        call.replace(parseExpr(after))
                        neededImports.add("net.fabricmc.fabric.api.entity.FakePlayer")
                        removableNeoImports.add("net.neoforged.neoforge.common.util.FakePlayerFactory")
                        recordEdit(NeoToFabric2612RuleIds.API_ENTITIES, line, "FakePlayerFactory.get -> Fabric FakePlayer.get", before, after)
                        continue
                    } else {
                        exec.match(NeoToFabric2612RuleIds.API_ENTITIES, file, line).refuse(
                            RefusalCategory.UNSUPPORTED_LOADER_API,
                            "FakePlayerFactory.${call.nameAsString} has no lossless Fabric 26.1.2 FakePlayer equivalent.",
                        )
                        continue
                    }
                }

                // ServerLifecycleHooks.getCurrentServer() -> ModporterFabricEvents.getCurrentServer(); refuse other internal hooks
                if (scope != null && resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') == "net.neoforged.neoforge.server.ServerLifecycleHooks") {
                    if (call.nameAsString == "getCurrentServer" && call.arguments.isEmpty()) {
                        val before = call.toString()
                        val after = "$bridgePkg.ModporterFabricEvents.getCurrentServer()"
                        call.replace(parseExpr(after))
                        state.needsEventsBridge = true
                        state.needsServerHooks = true
                        removableNeoImports.add("net.neoforged.neoforge.server.ServerLifecycleHooks")
                        recordEdit(
                            NeoToFabric2612RuleIds.API_SERVER_LIFECYCLE,
                            line,
                            "ServerLifecycleHooks.getCurrentServer() -> ModporterFabricEvents.getCurrentServer()",
                            before,
                            after,
                        )
                        continue
                    } else {
                        exec.match(NeoToFabric2612RuleIds.API_SERVER_LIFECYCLE, file, line).refuse(
                            RefusalCategory.UNSUPPORTED_LOADER_API,
                            "ServerLifecycleHooks.${call.nameAsString} has no lossless Fabric 26.1.2 equivalent.",
                        )
                        continue
                    }
                }

                // Refuse non-lossless LivingIncomingDamageEvent.setAmount(...) mutation (Fabric ALLOW_DAMAGE only supports cancel/allow)
                if (call.nameAsString == "setAmount" && scope != null) {
                    val scopeType = resolver.resolveExprType(scope)?.replace('$', '.')
                    if (scopeType == "net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent") {
                        exec.match(NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS, file, line).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "LivingIncomingDamageEvent.setAmount(...) mutates damage amount, which has no lossless equivalent in Fabric ServerLivingEntityEvents.ALLOW_DAMAGE.",
                        )
                        continue
                    }
                }

                // Refuse non-lossless BreakBlockEvent.setNotifyClient(...) / shouldNotifyClient() (not exposed by Fabric PlayerBlockBreakEvents.BEFORE)
                if ((call.nameAsString == "setNotifyClient" || call.nameAsString == "shouldNotifyClient") && scope != null) {
                    val scopeType = resolver.resolveExprType(scope)?.replace('$', '.')
                    if (scopeType == "net.neoforged.neoforge.event.level.block.BreakBlockEvent") {
                        exec.match(NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS, file, line).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "BreakBlockEvent.${call.nameAsString}(...) has no lossless equivalent in Fabric PlayerBlockBreakEvents.BEFORE.",
                        )
                        continue
                    }
                }

                // Bus addListener(...) routing: inspect event type so client-only events route to ModporterFabricClientEvents!
                if (call.nameAsString == "addListener" && scope != null && call.arguments.isNotEmpty()) {
                    val isGameBus = isNeoForgeEventBus(scope, resolver)
                    val isModBus = !isGameBus && resolver.resolveExprType(scope)?.replace('$', '.') == "net.neoforged.bus.api.IEventBus"
                    if (isGameBus || isModBus) {
                        if (call.arguments.size >= 2) {
                            val firstArg = call.getArgument(0)
                            if (firstArg !is ClassExpr && !NeoToFabric2612AstResolver.isEvaluationOrderPure(firstArg)) {
                                exec.match(NeoToFabric2612RuleIds.API_MOD_LIFECYCLE, file, line).refuse(
                                    RefusalCategory.EVALUATION_ORDER_UNSAFE,
                                    "addListener argument '$firstArg' is non-pure and cannot be safely reordered/bridged.",
                                )
                                continue
                            }
                        }
                        val detectedEventFqn = detectListenerEventFqn(call, resolver, cu, allTypes)
                        val evSpec = detectedEventFqn?.let { SUPPORTED_EVENTS[it] }
                        if (evSpec != null && evSpec.isClientOnly) {
                            val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                            val explicitToken = call.arguments.size == 2 && call.getArgument(0) is ClassExpr
                            if (stmt == null || (call.arguments.size != 1 && !explicitToken)) {
                                exec.match(evSpec.ruleId, file, line).refuse(
                                    RefusalCategory.NON_LOSSLESS_FEATURE,
                                    "Cannot guard this client listener registration without changing its evaluation: $call",
                                )
                                continue
                            }
                            stripRedundantSubscribeEventOnAddListenerTarget(
                                call, evSpec, resolver, cu, allTypes, parsed, crossFileModified, removableNeoImports, ::recordEdit,
                            )
                            val before = call.toString()
                            val owner = "$bridgePkg.ModporterFabricClientEvents"
                            if (explicitToken) {
                                removableNeoImports.add(evSpec.neoFqn)
                                outerEventImport(evSpec.neoFqn)?.let { removableNeoImports.add(it) }
                            }
                            val newCall = MethodCallExpr(
                                parseExpr(if (isModBus) owner else "$owner.EVENT_BUS"),
                                if (isModBus) "addModListener" else "addListener",
                                NodeList<Expression>(parseExpr("$owner.${evSpec.wrapperSimpleName}.class"), call.arguments.last().clone()),
                            )
                            val guarded = IfStmt(parseExpr(CLIENT_ENV), BlockStmt(NodeList(ExpressionStmt(newCall))), null)
                            // A block preserves the binding of an enclosing if/else or expression lambda.
                            stmt.replace(if (stmt.parentNode.orElse(null) is BlockStmt) guarded else BlockStmt(NodeList(guarded)))
                            state.needsClientEventsBridge = true
                            state.needsClientBootstrap = true
                            removableNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                            recordEdit(evSpec.ruleId, line, "Guard client event ${evSpec.neoFqn.substringAfterLast('.')}", before, guarded.toString())
                            continue
                        } else if (evSpec != null) {
                            stripRedundantSubscribeEventOnAddListenerTarget(
                                call, evSpec, resolver, cu, allTypes, parsed, crossFileModified, removableNeoImports, ::recordEdit,
                            )
                            if (isGameBus) state.needsEventsBridge = true else state.needsBusBridge = true
                            if (evSpec.neoFqn == "net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent") {
                                state.needsNetworkingBridge = true
                                state.needsClientEventsBridge = true
                                state.needsClientBootstrap = true
                            }
                            if (evSpec.neoFqn.startsWith("net.neoforged.fml.event.config.ModConfigEvent")) {
                                state.needsConfigBridge = true
                            }
                            if (call.arguments.size == 1) {
                                val before = call.toString()
                                val wrapperClassExpr = "$bridgePkg.ModporterFabricEvents.${evSpec.wrapperSimpleName}.class"
                                call.arguments.add(0, parseExpr(wrapperClassExpr))
                                recordEdit(evSpec.ruleId, line, "Bind explicit event token ${evSpec.wrapperSimpleName}.class in addListener", before, call.toString())
                            } else if (call.arguments.size == 2 && call.getArgument(0) is ClassExpr) {
                                removableNeoImports.add(evSpec.neoFqn)
                                outerEventImport(evSpec.neoFqn)?.let { removableNeoImports.add(it) }
                            }
                        } else if (detectedEventFqn != null && detectedEventFqn.startsWith("net.neoforged.")) {
                            exec.match(NeoToFabric2612RuleIds.API_MOD_LIFECYCLE, file, line).refuse(
                                RefusalCategory.UNSUPPORTED_LOADER_API,
                                "Unsupported NeoForge event '$detectedEventFqn' in addListener has no lossless Fabric 26.1.2 equivalent.",
                            )
                            continue
                        } else if (call.arguments.size == 1) {
                            exec.match(NeoToFabric2612RuleIds.API_MOD_LIFECYCLE, file, line).refuse(
                                RefusalCategory.AMBIGUOUS_TARGET,
                                "Cannot statically resolve event type for 1-argument addListener call '$call'.",
                            )
                            continue
                        }
                    }
                }

                // NeoForge vanilla extension methods: ItemStack.getTagEnchantments() -> getEnchantments(), Holder.getKey() -> unwrapKey().orElse(null)
                if (call.nameAsString == "getTagEnchantments" && call.arguments.isEmpty() && scope != null) {
                    val scopeType = resolver.resolveExprType(scope)?.replace('$', '.')
                    if (scopeType == "net.minecraft.world.item.ItemStack") {
                        val before = call.toString()
                        call.setName("getEnchantments")
                        recordEdit(
                            NeoToFabric2612RuleIds.API_ENTITIES,
                            line,
                            "ItemStack.getTagEnchantments() -> ItemStack.getEnchantments()",
                            before,
                            call.toString(),
                        )
                        continue
                    }
                }
                if (call.nameAsString == "getKey" && call.arguments.isEmpty() && scope != null) {
                    val scopeType = resolver.resolveExprType(scope)?.replace('$', '.')
                    if (scopeType == "net.minecraft.client.KeyMapping") {
                        if (!sdk.hasBoundKeyMapping()) {
                            exec.match(NeoToFabric2612RuleIds.API_KEY_MAPPINGS, file, line).refuse(
                                RefusalCategory.MISSING_TARGET_SDK,
                                "KeyMapping.getKey() requires the pinned source getter and Fabric KeyMappingHelper.getBoundKeyOf.",
                            )
                            continue
                        }
                        val before = call.toString()
                        val after = "net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.getBoundKeyOf($scope)"
                        call.replace(parseExpr(after))
                        recordEdit(NeoToFabric2612RuleIds.API_KEY_MAPPINGS, line, "Read the currently bound key", before, after)
                        continue
                    }
                    if (scopeType == "net.minecraft.core.Holder" || (scopeType != null && scopeType.startsWith("net.minecraft.core.Holder."))) {
                        val before = call.toString()
                        val after = "$scope.unwrapKey().orElse(null)"
                        call.replace(parseExpr(after))
                        recordEdit(
                            NeoToFabric2612RuleIds.API_DEFERRED_REGISTER,
                            line,
                            "Holder.getKey() -> Holder.unwrapKey().orElse(null)",
                            before,
                            after,
                        )
                        continue
                    }
                }

                // NeoForge Screen.getMinecraft() (1-line getter for protected final Screen.minecraft) -> Screen.minecraft + SDK-verified AW v2
                if (call.nameAsString == "getMinecraft" && call.arguments.isEmpty()) {
                    val screenRecvType = if (scope != null) {
                        resolver.resolveExprType(scope)?.replace('$', '.')
                    } else {
                        call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let(resolver::typeDeclFqn)
                    }
                    // The general vanilla check below uses the superclass for implicit receivers.
                    // A local declaration owns this call and must not be checked as a Screen patch.
                    if (scope == null && screenRecvType != null && allTypes[screenRecvType]?.methods?.any {
                            it.nameAsString == "getMinecraft" && it.parameters.isEmpty()
                        } == true
                    ) continue
                    if (screenRecvType != null && inheritsScreenGetter(screenRecvType, allTypes, sourceSolver, sdk)) {
                        if (!sdk.hasScreenGetterMapping()) {
                            exec.match(NeoToFabric2612RuleIds.API_SCREEN_EVENTS, file, line).refuse(
                                RefusalCategory.MISSING_TARGET_SDK,
                                "Screen.getMinecraft() requires the pinned NeoForge getter and Fabric Screen.minecraft field.",
                            )
                            continue
                        }
                        if (call.parentNode.orElse(null) is ExpressionStmt) {
                            exec.match(NeoToFabric2612RuleIds.API_SCREEN_EVENTS, file, line).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "A bare Screen.getMinecraft() statement cannot be replaced by a Java field read.",
                            )
                            continue
                        }
                        val before = call.toString()
                        // Qualify inherited field access through Screen even if a subclass hides minecraft.
                        val receiver = scope?.clone() ?: ThisExpr()
                        val fieldAccess = if (screenRecvType == "net.minecraft.client.gui.screens.Screen" || receiver.isSuperExpr) {
                            FieldAccessExpr(receiver, "minecraft")
                        } else {
                            parseExpr("((net.minecraft.client.gui.screens.Screen) ($receiver)).minecraft")
                        }
                        call.replace(fieldAccess)
                        state.autoWidenedAwEntries.add(
                            "accessible field net/minecraft/client/gui/screens/Screen minecraft Lnet/minecraft/client/Minecraft;"
                        )
                        recordEdit(
                            NeoToFabric2612RuleIds.API_SCREEN_EVENTS,
                            line,
                            "Screen.getMinecraft() -> Screen.minecraft (with Fabric AccessWidener v2)",
                            before,
                            fieldAccess.toString(),
                        )
                        continue
                    }
                }

                // SDK-differential NeoForge-widened vanilla method -> emit Fabric AccessWidener v2 entry
                if (sdk.hasTargetSdk()) {
                    val recvType = if (scope != null) {
                        resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                            ?: resolver.resolveExprType(scope)?.replace('$', '.')
                    } else {
                        call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            ?.extendedTypes?.firstOrNull()
                            ?.let { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                    }
                    if (recvType != null && (recvType.startsWith("net.minecraft.") || recvType.startsWith("com.mojang."))) {
                        val awEntry = sdk.findNeoForgeWidenedVanillaMethodAw(recvType, call.nameAsString, call.arguments.size)
                        if (awEntry != null) {
                            state.autoWidenedAwEntries.add(awEntry)
                        } else if (sdk.isNeoForgePatchedVanillaMethodMissingInTarget(recvType, call.nameAsString, call.arguments.size)) {
                            exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, file, line).refuse(
                                RefusalCategory.MISSING_TARGET_SDK,
                                "Vanilla method '$recvType.${call.nameAsString}(...)' exists in NeoForge 26.1.2 (NeoForge vanilla patch/extension) but does not exist in pinned Fabric 26.1.2 SDK.",
                            )
                            continue
                        }
                    }
                }
            }

            // 1e. FieldAccessExpr rewrites (Dist.CLIENT/DEDICATED_SERVER, NeoForge.EVENT_BUS, DeferredRegister.*)
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findAncestor(CompilationUnit::class.java).isEmpty) continue
                val line = fa.begin.map { it.line }.orElse(1)
                val staticOwner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
                if (sdk.hasTargetSdk()) {
                    val fieldRecv = staticOwner ?: resolver.resolveExprType(fa.scope)?.replace('$', '.')
                    if (fieldRecv != null && (fieldRecv.startsWith("net.minecraft.") || fieldRecv.startsWith("com.mojang."))) {
                        sdk.findNeoForgeWidenedVanillaFieldAw(fieldRecv, fa.nameAsString)?.let { awEntry ->
                            state.autoWidenedAwEntries.add(awEntry)
                        }
                    }
                }
                val owner = staticOwner ?: continue
                if (owner == "net.neoforged.api.distmarker.Dist") {
                    val rep = when (fa.nameAsString) {
                        "CLIENT" -> "EnvType.CLIENT"
                        "DEDICATED_SERVER" -> "EnvType.SERVER"
                        else -> null
                    }
                    if (rep != null) {
                        val before = fa.toString()
                        fa.replace(parseExpr(rep))
                        neededImports.add("net.fabricmc.api.EnvType")
                        removableNeoImports.add("net.neoforged.api.distmarker.Dist")
                        recordEdit(NeoToFabric2612RuleIds.LOADER_DIST, line, "$before -> $rep", before, rep)
                    }
                } else if (owner == "net.neoforged.neoforge.common.NeoForge" && fa.nameAsString == "EVENT_BUS") {
                    val before = fa.toString()
                    val rep = "$bridgePkg.ModporterFabricEvents.EVENT_BUS"
                    fa.replace(parseExpr(rep))
                    state.needsEventsBridge = true
                    removableNeoImports.add("net.neoforged.neoforge.common.NeoForge")
                    recordEdit(NeoToFabric2612RuleIds.API_SERVER_LIFECYCLE, line, "NeoForge.EVENT_BUS -> Fabric event bridge", before, rep)
                } else if (owner == "net.neoforged.fml.config.ModConfig.Type") {
                    if (fa.nameAsString in setOf("COMMON", "CLIENT", "SERVER", "STARTUP")) {
                        val before = fa.toString()
                        val rep = "$bridgePkg.ModporterFabricConfig.ModConfig.Type.${fa.nameAsString}"
                        fa.replace(parseExpr(rep))
                        state.needsConfigBridge = true
                        state.needsBusBridge = true
                        state.needsEventsBridge = true
                        removableNeoImports.add("net.neoforged.fml.config.ModConfig")
                        removableNeoImports.add("net.neoforged.fml.config.ModConfig.Type")
                        recordEdit(NeoToFabric2612RuleIds.API_CONFIG, line, "ModConfig.Type.${fa.nameAsString} -> Fabric config bridge", before, rep)
                    } else {
                        exec.match(NeoToFabric2612RuleIds.API_CONFIG, file, line).refuse(
                            RefusalCategory.UNSUPPORTED_LOADER_API,
                            "Unsupported ModConfig.Type constant '${fa.nameAsString}'.",
                        )
                    }
                } else if (owner in NEOFORGE_TO_FABRIC_TAG_CLASS) {
                    val fabricTagFqn = NEOFORGE_TO_FABRIC_TAG_CLASS.getValue(owner)
                    val fieldName = fa.nameAsString
                    val existsInTarget = if (sdk.hasTargetSdk()) {
                        sdk.targetClassMembers(fabricTagFqn)?.publicFields?.any { it.first == fieldName } == true
                    } else {
                        VERIFIED_FABRIC_CONVENTION_TAGS[fabricTagFqn]?.contains(fieldName) == true
                    }
                    if (existsInTarget) {
                        val fabricSimple = fabricTagFqn.substringAfterLast('.')
                        val before = fa.toString()
                        val rep = "$fabricSimple.$fieldName"
                        fa.replace(parseExpr(rep))
                        neededImports.add(fabricTagFqn)
                        removableNeoImports.add("net.neoforged.neoforge.common.Tags")
                        removableNeoImports.add(owner)
                        recordEdit(NeoToFabric2612RuleIds.API_TAGS, line, "$before -> $rep", before, rep)
                    } else {
                        exec.match(NeoToFabric2612RuleIds.API_TAGS, file, line).refuse(
                            RefusalCategory.MISSING_TARGET_SDK,
                            "NeoForge tag '$owner.$fieldName' does not exist in Fabric 26.1.2 '$fabricTagFqn'.",
                        )
                    }
                } else if (owner == "net.neoforged.neoforge.client.gui.VanillaGuiLayers") {
                    val mapped = VANILLA_GUI_LAYERS_MAP[fa.nameAsString]
                    if (mapped != null) {
                        val before = fa.toString()
                        val rep = "VanillaHudElements.$mapped"
                        fa.replace(parseExpr(rep))
                        neededImports.add("net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements")
                        removableNeoImports.add("net.neoforged.neoforge.client.gui.VanillaGuiLayers")
                        recordEdit(NeoToFabric2612RuleIds.API_SCREEN_EVENTS, line, "VanillaGuiLayers.${fa.nameAsString} -> VanillaHudElements.$mapped", before, rep)
                    } else {
                        exec.match(NeoToFabric2612RuleIds.API_SCREEN_EVENTS, file, line).refuse(
                            RefusalCategory.UNSUPPORTED_LOADER_API,
                            "VanillaGuiLayers.${fa.nameAsString} has no lossless Fabric 26.1.2 VanillaHudElements equivalent.",
                        )
                    }
                }
            }

            // 1f. Static NameExpr owner rewrites (DeferredRegister.*, RegisterSpawnPlacementsEvent.Operation.*)
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (ne.findAncestor(CompilationUnit::class.java).isEmpty) continue
                val parent = ne.parentNode.orElse(null)
                if (parent !is MethodCallExpr && parent !is FieldAccessExpr) continue
                val resolved = resolver.resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
                when (resolved) {
                    "net.neoforged.neoforge.registries.DeferredRegister" -> {
                        val line = ne.begin.map { it.line }.orElse(1)
                        val before = ne.toString()
                        val rep = "$bridgePkg.ModporterFabricRegistry.DeferredRegister"
                        ne.replace(parseExpr(rep))
                        state.needsRegistryBridge = true
                        state.needsBusBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.registries.DeferredRegister")
                        recordEdit(NeoToFabric2612RuleIds.API_DEFERRED_REGISTER, line, "DeferredRegister -> Fabric registry bridge", before, rep)
                    }
                    "net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent" -> {
                        val line = ne.begin.map { it.line }.orElse(1)
                        val before = ne.toString()
                        val rep = "$bridgePkg.ModporterFabricEvents.RegisterSpawnPlacementsEvent"
                        ne.replace(parseExpr(rep))
                        state.needsEventsBridge = true
                        state.needsBusBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent")
                        recordEdit(NeoToFabric2612RuleIds.API_ENTITIES, line, "RegisterSpawnPlacementsEvent -> Fabric bridge", before, rep)
                    }
                    "net.neoforged.neoforge.network.PacketDistributor" -> {
                        val line = ne.begin.map { it.line }.orElse(1)
                        val before = ne.toString()
                        val rep = "$bridgePkg.ModporterFabricNetworking.PacketDistributor"
                        ne.replace(parseExpr(rep))
                        state.needsNetworkingBridge = true
                        state.needsClientEventsBridge = true
                        state.needsClientBootstrap = true
                        removableNeoImports.add("net.neoforged.neoforge.network.PacketDistributor")
                        recordEdit(NeoToFabric2612RuleIds.API_NETWORKING, line, "PacketDistributor -> Fabric networking bridge", before, rep)
                    }
                    "net.neoforged.neoforge.client.network.ClientPacketDistributor" -> {
                        val line = ne.begin.map { it.line }.orElse(1)
                        val before = ne.toString()
                        val rep = "$bridgePkg.ModporterFabricClientEvents.ClientPacketDistributor"
                        ne.replace(parseExpr(rep))
                        state.needsNetworkingBridge = true
                        state.needsClientEventsBridge = true
                        state.needsClientBootstrap = true
                        removableNeoImports.add("net.neoforged.neoforge.client.network.ClientPacketDistributor")
                        recordEdit(NeoToFabric2612RuleIds.API_NETWORKING, line, "ClientPacketDistributor -> Fabric client networking bridge", before, rep)
                    }
                    "net.neoforged.neoforge.server.command.EnumArgument" -> {
                        val line = ne.begin.map { it.line }.orElse(1)
                        val before = ne.toString()
                        val rep = "$bridgePkg.ModporterFabricEnumArgument"
                        ne.replace(parseExpr(rep))
                        state.needsEnumArgumentBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.server.command.EnumArgument")
                        recordEdit(NeoToFabric2612RuleIds.API_COMMANDS, line, "EnumArgument -> Fabric ArgumentTypeRegistry bridge", before, rep)
                    }
                }
            }

            // 1g. ClassOrInterfaceType rewrites (deepest-first; skip only qualifier scope of a larger qualified type like ServerTickEvent in ServerTickEvent.Post, never skip generic type arguments!)
            val typeNodes = cu.findAll(ClassOrInterfaceType::class.java).sortedByDescending { nodeDepth(it) }
            for (t in typeNodes) {
                if (t.findAncestor(CompilationUnit::class.java).isEmpty) continue
                if (t.parentNode.map { it is ClassOrInterfaceType && it.scope.orElse(null) === t }.orElse(false)) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (!fqn.startsWith("net.neoforged.")) continue
                val line = t.begin.map { it.line }.orElse(1)
                val typeArgs = t.typeArguments.orElse(null)

                fun replaceTypeWith(newTypeName: String, ruleId: String, desc: String, importToAdd: String? = null) {
                    val before = t.toString()
                    val parsedNew = parseType(newTypeName)
                    if (typeArgs != null && typeArgs.isNonEmpty) {
                        parsedNew.setTypeArguments(typeArgs)
                    }
                    t.replace(parsedNew)
                    if (importToAdd != null) neededImports.add(importToAdd)
                    recordEdit(ruleId, line, desc, before, parsedNew.toString())
                }

                when (fqn) {
                    "net.neoforged.api.distmarker.Dist" -> {
                        removableNeoImports.add(fqn)
                        replaceTypeWith("EnvType", NeoToFabric2612RuleIds.LOADER_DIST, "Dist -> EnvType", "net.fabricmc.api.EnvType")
                    }
                    "net.neoforged.bus.api.IEventBus" -> {
                        state.needsBusBridge = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricBus", NeoToFabric2612RuleIds.API_MOD_LIFECYCLE, "IEventBus -> ModporterFabricBus")
                    }
                    "net.neoforged.fml.ModContainer" -> {
                        state.needsBusBridge = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricModContainer", NeoToFabric2612RuleIds.LOADER_FML_LOADER, "ModContainer -> ModporterFabricModContainer")
                    }
                    "net.neoforged.neoforge.registries.DeferredRegister" -> {
                        state.needsRegistryBridge = true
                        state.needsBusBridge = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricRegistry.DeferredRegister", NeoToFabric2612RuleIds.API_DEFERRED_REGISTER, "DeferredRegister -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.registries.DeferredRegister.Items" -> {
                        state.needsRegistryBridge = true
                        state.needsBusBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.registries.DeferredRegister")
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricRegistry.DeferredRegister.Items", NeoToFabric2612RuleIds.API_DEFERRED_REGISTER, "DeferredRegister.Items -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.registries.DeferredRegister.Blocks" -> {
                        state.needsRegistryBridge = true
                        state.needsBusBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.registries.DeferredRegister")
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricRegistry.DeferredRegister.Blocks", NeoToFabric2612RuleIds.API_DEFERRED_REGISTER, "DeferredRegister.Blocks -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.registries.DeferredRegister.DataComponents" -> {
                        state.needsRegistryBridge = true
                        state.needsBusBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.registries.DeferredRegister")
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricRegistry.DeferredRegister.DataComponents", NeoToFabric2612RuleIds.API_DEFERRED_REGISTER, "DeferredRegister.DataComponents -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.registries.DeferredRegister.Entities" -> {
                        state.needsRegistryBridge = true
                        state.needsBusBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.registries.DeferredRegister")
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricRegistry.DeferredRegister.Entities", NeoToFabric2612RuleIds.API_DEFERRED_REGISTER, "DeferredRegister.Entities -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.registries.DeferredHolder" -> {
                        state.needsRegistryBridge = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricRegistry.DeferredHolder", NeoToFabric2612RuleIds.API_DEFERRED_REGISTER, "DeferredHolder -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.registries.DeferredItem" -> {
                        state.needsRegistryBridge = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricRegistry.DeferredItem", NeoToFabric2612RuleIds.API_DEFERRED_REGISTER, "DeferredItem -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.registries.DeferredBlock" -> {
                        state.needsRegistryBridge = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricRegistry.DeferredBlock", NeoToFabric2612RuleIds.API_DEFERRED_REGISTER, "DeferredBlock -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.registries.RegisterEvent.RegisterHelper" -> {
                        state.needsEventsBridge = true
                        state.needsBusBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.registries.RegisterEvent")
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricEvents.RegisterEvent.RegisterHelper", NeoToFabric2612RuleIds.API_REGISTER_EVENT, "RegisterEvent.RegisterHelper -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent.Operation" -> {
                        state.needsEventsBridge = true
                        state.needsBusBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent")
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricEvents.RegisterSpawnPlacementsEvent.Operation", NeoToFabric2612RuleIds.API_ENTITIES, "RegisterSpawnPlacementsEvent.Operation -> Fabric bridge")
                    }
                    "net.neoforged.neoforge.network.registration.PayloadRegistrar" -> {
                        state.needsNetworkingBridge = true
                        state.needsClientEventsBridge = true
                        state.needsClientBootstrap = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricNetworking.PayloadRegistrar", NeoToFabric2612RuleIds.API_NETWORKING, "PayloadRegistrar -> Fabric networking bridge")
                    }
                    "net.neoforged.neoforge.network.handling.IPayloadContext" -> {
                        state.needsNetworkingBridge = true
                        state.needsClientEventsBridge = true
                        state.needsClientBootstrap = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricNetworking.IPayloadContext", NeoToFabric2612RuleIds.API_NETWORKING, "IPayloadContext -> Fabric networking bridge")
                    }
                    "net.neoforged.neoforge.network.handling.IPayloadHandler" -> {
                        state.needsNetworkingBridge = true
                        state.needsClientEventsBridge = true
                        state.needsClientBootstrap = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricNetworking.IPayloadHandler", NeoToFabric2612RuleIds.API_NETWORKING, "IPayloadHandler -> Fabric networking bridge")
                    }
                    "net.neoforged.neoforge.network.PacketDistributor" -> {
                        state.needsNetworkingBridge = true
                        state.needsClientEventsBridge = true
                        state.needsClientBootstrap = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricNetworking.PacketDistributor", NeoToFabric2612RuleIds.API_NETWORKING, "PacketDistributor -> Fabric networking bridge")
                    }
                    "net.neoforged.neoforge.client.network.ClientPacketDistributor" -> {
                        state.needsNetworkingBridge = true
                        state.needsClientEventsBridge = true
                        state.needsClientBootstrap = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricClientEvents.ClientPacketDistributor", NeoToFabric2612RuleIds.API_NETWORKING, "ClientPacketDistributor -> Fabric client networking bridge")
                    }
                    "net.neoforged.neoforge.common.util.FakePlayer" -> {
                        removableNeoImports.add(fqn)
                        replaceTypeWith("FakePlayer", NeoToFabric2612RuleIds.API_ENTITIES, "NeoForge FakePlayer -> Fabric FakePlayer", "net.fabricmc.fabric.api.entity.FakePlayer")
                    }
                    "net.neoforged.neoforge.client.gui.GuiLayer" -> {
                        state.needsClientEventsBridge = true
                        state.needsClientBootstrap = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricClientEvents.GuiLayer", NeoToFabric2612RuleIds.API_SCREEN_EVENTS, "GuiLayer -> Fabric HudElement bridge")
                    }
                    "net.neoforged.neoforge.server.command.EnumArgument" -> {
                        state.needsEnumArgumentBridge = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricEnumArgument", NeoToFabric2612RuleIds.API_COMMANDS, "EnumArgument -> Fabric ArgumentTypeRegistry bridge")
                    }
                    "net.neoforged.neoforge.common.ModConfigSpec" -> {
                        state.needsConfigBridge = true
                        state.needsBusBridge = true
                        state.needsEventsBridge = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricConfig.ModConfigSpec", NeoToFabric2612RuleIds.API_CONFIG, "ModConfigSpec -> Fabric TOML config bridge")
                    }
                    "net.neoforged.neoforge.common.ModConfigSpec.Builder",
                    "net.neoforged.neoforge.common.ModConfigSpec.BooleanValue",
                    "net.neoforged.neoforge.common.ModConfigSpec.IntValue",
                    "net.neoforged.neoforge.common.ModConfigSpec.LongValue",
                    "net.neoforged.neoforge.common.ModConfigSpec.DoubleValue",
                    "net.neoforged.neoforge.common.ModConfigSpec.EnumValue",
                    "net.neoforged.neoforge.common.ModConfigSpec.ConfigValue" -> {
                        val inner = fqn.substringAfterLast('.')
                        state.needsConfigBridge = true
                        state.needsBusBridge = true
                        state.needsEventsBridge = true
                        removableNeoImports.add("net.neoforged.neoforge.common.ModConfigSpec")
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricConfig.ModConfigSpec.$inner", NeoToFabric2612RuleIds.API_CONFIG, "ModConfigSpec.$inner -> Fabric TOML config bridge")
                    }
                    "net.neoforged.fml.config.ModConfig" -> {
                        state.needsConfigBridge = true
                        state.needsBusBridge = true
                        state.needsEventsBridge = true
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricConfig.ModConfig", NeoToFabric2612RuleIds.API_CONFIG, "ModConfig -> Fabric TOML config bridge")
                    }
                    "net.neoforged.fml.config.ModConfig.Type" -> {
                        state.needsConfigBridge = true
                        state.needsBusBridge = true
                        state.needsEventsBridge = true
                        removableNeoImports.add("net.neoforged.fml.config.ModConfig")
                        removableNeoImports.add(fqn)
                        replaceTypeWith("$bridgePkg.ModporterFabricConfig.ModConfig.Type", NeoToFabric2612RuleIds.API_CONFIG, "ModConfig.Type -> Fabric TOML config bridge")
                    }
                    else -> {
                        val evSpec = SUPPORTED_EVENTS[fqn]
                        if (evSpec != null) {
                            if (evSpec.neoFqn == "net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent") {
                                state.needsNetworkingBridge = true
                                state.needsClientEventsBridge = true
                                state.needsClientBootstrap = true
                            }
                            if (evSpec.neoFqn.startsWith("net.neoforged.fml.event.config.ModConfigEvent")) {
                                state.needsConfigBridge = true
                            }
                            val bridgeClass = if (evSpec.isClientOnly) {
                                state.needsClientEventsBridge = true
                                state.needsClientBootstrap = true
                                "$bridgePkg.ModporterFabricClientEvents"
                            } else {
                                if (evSpec.isModBus) state.needsBusBridge = true
                                state.needsEventsBridge = true
                                "$bridgePkg.ModporterFabricEvents"
                            }
                            removableNeoImports.add(fqn)
                            // Also mark outer event class import removable (e.g. ServerTickEvent, PlayerInteractEvent, ScreenEvent)
                            val outerFqn = outerEventImport(fqn)
                            if (outerFqn != null) removableNeoImports.add(outerFqn)
                            replaceTypeWith(
                                "$bridgeClass.${evSpec.wrapperSimpleName}",
                                evSpec.ruleId,
                                "${evSpec.neoFqn.substringAfterLast('.')} -> Fabric event wrapper",
                            )
                        }
                    }
                }
            }

            // 1h. Import hygiene (also migrate NeoForge-transitive javax.annotation.Nullable/Nonnull -> JetBrains annotations on Fabric classpath)
            for (imp in cu.imports.toList()) {
                if (imp.isStatic || imp.isAsterisk) continue
                when (imp.nameAsString) {
                    "javax.annotation.Nullable" -> {
                        val line = imp.begin.map { it.line }.orElse(1)
                        imp.remove()
                        neededImports.add("org.jetbrains.annotations.Nullable")
                        recordEdit(
                            NeoToFabric2612RuleIds.LOADER_FML_LOADER,
                            line,
                            "javax.annotation.Nullable -> org.jetbrains.annotations.Nullable (Fabric compile classpath)",
                            "import javax.annotation.Nullable;",
                            "import org.jetbrains.annotations.Nullable;",
                        )
                    }
                    "javax.annotation.Nonnull" -> {
                        val line = imp.begin.map { it.line }.orElse(1)
                        imp.remove()
                        neededImports.add("org.jetbrains.annotations.NotNull")
                        for (ann in cu.findAll(AnnotationExpr::class.java)) {
                            if (ann.nameAsString == "Nonnull") ann.setName("NotNull")
                        }
                        recordEdit(
                            NeoToFabric2612RuleIds.LOADER_FML_LOADER,
                            line,
                            "javax.annotation.Nonnull -> org.jetbrains.annotations.NotNull (Fabric compile classpath)",
                            "import javax.annotation.Nonnull;",
                            "import org.jetbrains.annotations.NotNull;",
                        )
                    }
                }
            }
            for (impFqn in neededImports) {
                if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == impFqn }) {
                    cu.addImport(impFqn)
                }
            }
            if (removableNeoImports.isNotEmpty()) {
                val postResolver = NeoToFabric2612AstResolver(cu, allTypes, false, KNOWN_NEOFORGE_TYPES, sourceSolver)
                val toRemove = cu.imports.filter { imp ->
                    !imp.isStatic && !imp.isAsterisk &&
                        imp.nameAsString in removableNeoImports &&
                        !isSimpleNameStillUsedAsNeo(cu, imp.nameAsString, postResolver)
                }
                for (imp in toRemove) imp.remove()
            }
            // Remove AST-proven 100% dead single-type net.neoforged.* imports (JLS 7.5.1: zero compile/runtime effect)
            val usedSimpleNames = buildSet {
                for (td in cu.types) {
                    for (sn in td.findAll(SimpleName::class.java)) add(sn.identifier)
                    for (nm in td.findAll(Name::class.java)) add(nm.identifier)
                }
                cu.packageDeclaration.ifPresent { pd ->
                    for (ann in pd.annotations) {
                        for (sn in ann.findAll(SimpleName::class.java)) add(sn.identifier)
                        for (nm in ann.findAll(Name::class.java)) add(nm.identifier)
                    }
                }
            }
            for (imp in cu.imports.toList()) {
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                if (!fqn.startsWith("net.neoforged.")) continue
                val simple = fqn.substringAfterLast('.')
                if (simple !in usedSimpleNames) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    imp.remove()
                    recordEdit(
                        NeoToFabric2612RuleIds.LOADER_FML_LOADER,
                        line,
                        "Remove AST-proven unused NeoForge import '$fqn'",
                        "import $fqn;",
                        "(removed unused import)",
                    )
                }
            }

            if (modified) {
                state.stageWrite(file, cu.toString())
            }
        }

        // Re-clean dead NeoForge imports and re-stage any cross-file target modified by EVENT_BUS.register(new ExactClass(...))
        for (modFile in crossFileModified) {
            val targetCu = parsed[modFile] ?: continue
            val usedSimple = buildSet {
                for (td in targetCu.types) {
                    for (sn in td.findAll(SimpleName::class.java)) add(sn.identifier)
                    for (nm in td.findAll(Name::class.java)) add(nm.identifier)
                }
                targetCu.packageDeclaration.ifPresent { pd ->
                    for (ann in pd.annotations) {
                        for (sn in ann.findAll(SimpleName::class.java)) add(sn.identifier)
                        for (nm in ann.findAll(Name::class.java)) add(nm.identifier)
                    }
                }
            }
            for (imp in targetCu.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString.startsWith("net.neoforged.")) {
                    if (imp.nameAsString.substringAfterLast('.') !in usedSimple) imp.remove()
                }
            }
            state.stageWrite(modFile, targetCu.toString())
        }

        return finish()
    }

    private fun migrateBiomeModifierJsons(
        info: NeoToFabric2612ProjectLayout.ProjectInfo,
        state: NeoToFabric2612SdkContext.ProjectState,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ) {
        for (bmFile in info.biomeModifierFiles) {
            val parsed = runCatching { Json.parseToJsonElement(bmFile.readText()).jsonObject }.getOrNull()
            if (parsed == null) {
                exec.match(NeoToFabric2612RuleIds.API_BIOME_MODIFIERS, bmFile, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Malformed NeoForge biome modifier JSON '${bmFile.fileName}'.",
                )
                continue
            }
            val typeStr = (parsed["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            if (typeStr != "neoforge:add_spawns") {
                exec.match(NeoToFabric2612RuleIds.API_BIOME_MODIFIERS, bmFile, 1).refuse(
                    RefusalCategory.UNSUPPORTED_LOADER_API,
                    "NeoForge biome modifier '${bmFile.fileName}' with type '$typeStr' has no lossless Fabric 26.1.2 equivalent.",
                )
                continue
            }
            val biomeSelector = parseBiomeSelectorExpr(parsed["biomes"])
            if (biomeSelector == null) {
                exec.match(NeoToFabric2612RuleIds.API_BIOME_MODIFIERS, bmFile, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "NeoForge biome modifier '${bmFile.fileName}' has unsupported 'biomes' selector: ${parsed["biomes"]}.",
                )
                continue
            }
            val spawnersEl = parsed["spawners"]
            val spawnerObjs = when (spawnersEl) {
                is JsonObject -> listOf(spawnersEl)
                is JsonArray -> spawnersEl.mapNotNull { it as? JsonObject }
                else -> emptyList()
            }
            if (spawnerObjs.isEmpty()) {
                exec.match(NeoToFabric2612RuleIds.API_BIOME_MODIFIERS, bmFile, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "NeoForge biome modifier '${bmFile.fileName}' omits valid 'spawners' entries.",
                )
                continue
            }
            var allValid = true
            val entries = mutableListOf<NeoToFabric2612SdkContext.BiomeSpawnEntry>()
            for (sp in spawnerObjs) {
                val entType = (sp["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                val weight = (sp["weight"] as? JsonPrimitive)?.intOrNull
                val minC = (sp["minCount"] as? JsonPrimitive)?.intOrNull
                val maxC = (sp["maxCount"] as? JsonPrimitive)?.intOrNull
                if (entType.isEmpty() || weight == null || minC == null || maxC == null) {
                    allValid = false
                    break
                }
                entries.add(NeoToFabric2612SdkContext.BiomeSpawnEntry(biomeSelector, entType, weight, minC, maxC))
            }
            if (!allValid) {
                exec.match(NeoToFabric2612RuleIds.API_BIOME_MODIFIERS, bmFile, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "NeoForge biome modifier '${bmFile.fileName}' has invalid spawner fields.",
                )
                continue
            }
            state.biomeSpawns.addAll(entries)
            exec.match(NeoToFabric2612RuleIds.API_BIOME_MODIFIERS, bmFile, 1).accept()
            changes.add(
                Change(
                    bmFile,
                    1,
                    "Convert NeoForge neoforge:add_spawns JSON '${bmFile.fileName}' to Fabric BiomeModifications.addSpawn",
                    bmFile.fileName.toString(),
                    "BiomeModifications.addSpawn (${entries.size} entries)",
                    Confidence.HIGH,
                    NeoToFabric2612RuleIds.API_BIOME_MODIFIERS,
                )
            )
            state.stageDelete(bmFile)
        }
    }

    private fun parseBiomeSelectorExpr(el: kotlinx.serialization.json.JsonElement?): String? {
        return when (el) {
            is JsonPrimitive -> {
                if (!el.isString) return null
                val raw = el.content.trim()
                when {
                    raw.startsWith("#") -> {
                        val tagId = raw.removePrefix("#")
                        """net.fabricmc.fabric.api.biome.v1.BiomeSelectors.tag(net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BIOME, net.minecraft.resources.Identifier.parse("$tagId")))"""
                    }
                    raw.contains(':') -> {
                        """net.fabricmc.fabric.api.biome.v1.BiomeSelectors.includeByKey(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BIOME, net.minecraft.resources.Identifier.parse("$raw")))"""
                    }
                    else -> null
                }
            }
            is JsonArray -> {
                val ids = el.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }
                if (ids.size != el.size || ids.isEmpty() || ids.any { it.startsWith("#") || !it.contains(':') }) null
                else {
                    val keys = ids.joinToString(", ") {
                        """net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BIOME, net.minecraft.resources.Identifier.parse("$it"))"""
                    }
                    "net.fabricmc.fabric.api.biome.v1.BiomeSelectors.includeByKey($keys)"
                }
            }
            else -> null
        }
    }

    private fun resolveAnnotationFqn(ann: AnnotationExpr, resolver: NeoToFabric2612AstResolver): String? =
        resolver.resolveQualifiedTypeFqn(ann.nameAsString, ann)?.replace('$', '.')

    /**
     * Removes AST-proven unreachable NeoForge build-time datagen files (`GatherDataEvent` handlers
     * and `DataProvider`/`LanguageProvider`/`ModelProvider`/`BlockTagsProvider`/`ItemTagsProvider`/
     * `LootTableProvider`/`RecipeProvider` subclasses). Refuses fail-closed if any runtime class
     * references a candidate datagen type.
     */
    private fun cleanupUnreachableDatagen(
        info: NeoToFabric2612ProjectLayout.ProjectInfo,
        parsed: MutableMap<Path, CompilationUnit>,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        state: NeoToFabric2612SdkContext.ProjectState,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ) {
        val candidateFiles = linkedSetOf<Path>()
        for ((file, cu) in parsed) {
            if (cu.types.isEmpty()) continue
            val resolver = NeoToFabric2612AstResolver(cu, allTypes, false, KNOWN_NEOFORGE_TYPES)
            val allClasses = cu.findAll(ClassOrInterfaceDeclaration::class.java)
            val hasModAnn = allClasses.any { cls ->
                cls.annotations.any { resolveAnnotationFqn(it, resolver) == "net.neoforged.fml.common.Mod" }
            }
            if (hasModAnn) continue

            val allTopTypesArePureDatagen = cu.types.all { td ->
                if (td !is ClassOrInterfaceDeclaration) return@all false
                val tdSubMethods = td.methods.filter { m ->
                    m.annotations.any { resolveAnnotationFqn(it, resolver) == "net.neoforged.bus.api.SubscribeEvent" }
                }
                val allTdSubsAreGatherData = tdSubMethods.isNotEmpty() && tdSubMethods.all { m ->
                    m.parameters.size == 1 &&
                        (resolver.resolveTypeFqn(m.parameters[0].type)?.replace('$', '.')
                            ?.let { it == "net.neoforged.neoforge.data.event.GatherDataEvent" || it.startsWith("net.neoforged.neoforge.data.event.GatherDataEvent.") } == true)
                }
                val extendsDatagenProvider = td.extendedTypes.any { ext ->
                    val fqn = resolver.resolveTypeFqn(ext)?.replace('$', '.') ?: return@any false
                    fqn in DATAGEN_BASE_TYPES || fqn.startsWith("net.neoforged.neoforge.common.data.") || fqn.startsWith("net.neoforged.neoforge.client.data.")
                }
                if (!extendsDatagenProvider && !allTdSubsAreGatherData) return@all false
                val mixed = td.isInterface || td.implementedTypes.isNotEmpty() ||
                    (td.extendedTypes.isNotEmpty() && !extendsDatagenProvider) ||
                    td.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).size != 1 ||
                    td.annotations.any { resolveAnnotationFqn(it, resolver) != "net.neoforged.fml.common.EventBusSubscriber" } ||
                    td.members.any { member ->
                        when (member) {
                            is MethodDeclaration -> if (member in tdSubMethods) {
                                !allTdSubsAreGatherData || !member.isStatic
                            } else {
                                !extendsDatagenProvider || !member.isProtected || !member.isAnnotationPresent("Override")
                            }
                            is com.github.javaparser.ast.body.ConstructorDeclaration -> !extendsDatagenProvider
                            else -> true
                        }
                    }
                if (mixed) {
                    exec.match(NeoToFabric2612RuleIds.BUILD_DATAGEN_CLEANUP, file, 1).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Mixed datagen class '${td.nameAsString}' may expose runtime members or services.",
                    )
                }
                !mixed
            }
            if (allTopTypesArePureDatagen) {
                candidateFiles.add(file)
            }
        }
        if (candidateFiles.isEmpty()) return

        // Map all declared FQNs in candidate datagen files
        val candidateTypes = linkedMapOf<String, Path>()
        for (file in candidateFiles) {
            val cu = parsed[file] ?: continue
            val resolver = NeoToFabric2612AstResolver(cu, allTypes, false, KNOWN_NEOFORGE_TYPES)
            for (td in cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
                candidateTypes[resolver.typeDeclFqn(td)] = file
            }
        }

        // Reverse-reachability check across ALL non-datagen files and mixin configs
        val referencedByRuntime = linkedMapOf<Path, Pair<Path, String>>()
        for ((otherFile, otherCu) in parsed) {
            if (otherFile in candidateFiles) continue
            val dynamicLookup = otherCu.findAll(MethodCallExpr::class.java).any {
                it.nameAsString in setOf("forName", "loadClass", "findClass", "findLoadedClass")
            } || otherCu.findAll(MethodReferenceExpr::class.java).any {
                it.identifier in setOf("forName", "loadClass", "findClass")
            }
            val literals = otherCu.findAll(StringLiteralExpr::class.java).map { it.asString() }
            for ((candidate, path) in candidateTypes) {
                if (dynamicLookup || literals.any { candidate.substringAfterLast('.') in it }) {
                    referencedByRuntime.putIfAbsent(path, otherFile to candidate)
                }
            }
            val resolver = NeoToFabric2612AstResolver(otherCu, allTypes, false, KNOWN_NEOFORGE_TYPES)
            for (imp in otherCu.imports) {
                val impName = imp.nameAsString
                for ((candFqn, candFile) in candidateTypes) {
                    if (impName == candFqn || impName.startsWith("$candFqn.")) {
                        referencedByRuntime.putIfAbsent(candFile, otherFile to candFqn)
                    }
                }
            }
            for (t in otherCu.findAll(ClassOrInterfaceType::class.java)) {
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                val candFile = candidateTypes[fqn]
                if (candFile != null) referencedByRuntime.putIfAbsent(candFile, otherFile to fqn)
            }
            for (ne in otherCu.findAll(NameExpr::class.java)) {
                val fqn = resolver.resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
                val candFile = candidateTypes[fqn]
                if (candFile != null) referencedByRuntime.putIfAbsent(candFile, otherFile to fqn)
            }
            for (fa in otherCu.findAll(FieldAccessExpr::class.java)) {
                val chain = resolver.extractQualifiedNameChain(fa)
                if (chain != null) {
                    for ((candFqn, candFile) in candidateTypes) {
                        if (chain == candFqn || chain.startsWith("$candFqn.")) {
                            referencedByRuntime.putIfAbsent(candFile, otherFile to candFqn)
                        }
                    }
                }
                for (exprToCheck in listOf(fa, fa.scope)) {
                    val fqn = resolver.resolveStaticTypeExpr(exprToCheck)?.replace('$', '.') ?: continue
                    val candFile = candidateTypes[fqn]
                    if (candFile != null) referencedByRuntime.putIfAbsent(candFile, otherFile to fqn)
                }
            }
        }
        // Service providers, entrypoint metadata and reflective class names need no Java caller.
        for (dir in info.resourceRoots.filter { Files.isDirectory(it) }) {
            Files.walk(dir).use { files ->
                files.filter { Files.isRegularFile(it) }.forEach { resource ->
                    val text = runCatching {
                        val path = state.project.checkFile(resource)
                        if (Files.size(path) > 2L * 1024 * 1024) null
                        else Files.readAllBytes(path).toString(Charsets.ISO_8859_1)
                    }.getOrNull()
                    for ((candidate, path) in candidateTypes) {
                        val simple = candidate.substringAfterLast('.')
                        if (text == null || simple in text || simple in resource.fileName.toString()) {
                            referencedByRuntime.putIfAbsent(path, resource to candidate)
                        }
                    }
                }
            }
        }
        for (decl in info.mixinDeclarations) {
            val pkg = decl.packageName
            val cfgFile = decl.configPath
            for (relClass in decl.commonMixins + decl.clientMixins + decl.serverMixins) {
                val clean = relClass.trim().replace('/', '.').replace('$', '.')
                if (clean.isEmpty()) continue
                val fullFqn = "$pkg.$clean"
                val matchedFqn = when {
                    candidateTypes.containsKey(fullFqn) -> fullFqn
                    candidateTypes.containsKey(clean) -> clean
                    else -> null
                }
                if (matchedFqn != null) {
                    referencedByRuntime.putIfAbsent(candidateTypes.getValue(matchedFqn), cfgFile to matchedFqn)
                }
            }
        }

        if (referencedByRuntime.isNotEmpty()) {
            for ((candFile, ref) in referencedByRuntime) {
                val (callerFile, fqn) = ref
                exec.match(NeoToFabric2612RuleIds.BUILD_DATAGEN_CLEANUP, candFile, 1).refuse(
                    RefusalCategory.UNSUPPORTED_LOADER_API,
                    "NeoForge build-time datagen class '$fqn' is referenced by runtime file '${callerFile.fileName}'; refusing datagen cleanup.",
                )
            }
            return
        }

        for (df in candidateFiles) {
            exec.match(NeoToFabric2612RuleIds.BUILD_DATAGEN_CLEANUP, df, 1).accept()
            changes.add(
                Change(
                    df,
                    1,
                    "Remove AST-proven unreachable NeoForge build-time GatherDataEvent/DataProvider file (generated resources preserved)",
                    df.fileName.toString(),
                    "(removed build-time datagen source)",
                    Confidence.HIGH,
                    NeoToFabric2612RuleIds.BUILD_DATAGEN_CLEANUP,
                )
            )
            state.removedDatagenFiles.add(df)
            parsed.remove(df)
            state.stageDelete(df)
        }
    }

    private fun ensurePublicForCrossPackageBootstrap(cls: ClassOrInterfaceDeclaration, file: Path): Boolean {
        val chain = mutableListOf<ClassOrInterfaceDeclaration>()
        var cur: Node? = cls
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                if (cur.isPrivate) return false
                if (!cur.isPublic && cur.isTopLevelType && file.fileName.toString() != "${cur.nameAsString}.java") {
                    return false
                }
                chain.add(cur)
            }
            cur = cur.parentNode.orElse(null)
        }
        for (c in chain) {
            if (!c.isPublic) {
                c.setProtected(false)
                c.modifiers.add(0, Modifier.publicModifier())
            }
        }
        return true
    }

    private fun tryRewriteStaticEventBusRegister(
        call: MethodCallExpr,
        currentFile: Path,
        resolver: NeoToFabric2612AstResolver,
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        sourceSolver: com.github.javaparser.resolution.TypeSolver?,
        bridgePkg: String,
        state: NeoToFabric2612SdkContext.ProjectState,
        nextRegIdx: () -> Int,
        crossFileModified: MutableSet<Path>,
        parseStmt: (String) -> Statement,
        parseExpr: (String) -> Expression,
        removableNeoImports: MutableSet<String>,
        recordEdit: (String, Int, String, String, String) -> Unit,
    ): Boolean {
        if (call.arguments.size != 1) return false
        val arg = call.getArgument(0)
        val exprStmt = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = exprStmt.parentNode.orElse(null) as? BlockStmt ?: return false

        val targetCls: ClassOrInterfaceDeclaration
        val targetResolver: NeoToFabric2612AstResolver
        val targetFile: Path
        val receiverExpr: String
        var initStmt: Statement? = null

        when (arg) {
            is ThisExpr -> {
                targetCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
                targetResolver = resolver
                targetFile = currentFile
                receiverExpr = "this"
            }
            is ObjectCreationExpr -> {
                if (arg.anonymousClassBody.isPresent) return false
                val targetFqn = resolver.resolveTypeFqn(arg.type)?.replace('$', '.') ?: return false
                val td = allTypes[targetFqn] as? ClassOrInterfaceDeclaration ?: return false
                val targetCu = td.findCompilationUnit().orElse(null) ?: return false
                val foundFile = parsed.entries.firstOrNull { it.value === targetCu }?.key ?: return false
                targetCls = td
                targetResolver = NeoToFabric2612AstResolver(targetCu, allTypes, false, KNOWN_NEOFORGE_TYPES, sourceSolver)
                targetFile = foundFile
                val varName = "_mpReg${nextRegIdx()}"
                receiverExpr = varName
                initStmt = parseStmt("final $targetFqn $varName = $arg;")
            }
            else -> return false
        }

        if (targetCls.extendedTypes.isNonEmpty) return false

        val subMethods = targetCls.methods.filter { m ->
            m.annotations.any { resolveAnnotationFqn(it, targetResolver) == "net.neoforged.bus.api.SubscribeEvent" }
        }
        if (subMethods.isEmpty() || subMethods.any { it.isStatic }) return false
        if (targetFile != currentFile && subMethods.any { it.isPrivate }) return false

        val resolvedPairs = mutableListOf<Pair<MethodDeclaration, EventBridgeSpec>>()
        for (m in subMethods) {
            if (m.parameters.size != 1) return false
            val paramType = m.parameters[0].type
            val paramFqn = targetResolver.resolveTypeFqn(paramType)?.replace('$', '.')
            val paramChain = (paramType as? ClassOrInterfaceType)?.let { targetResolver.extractTypeNameChain(it) }
            val evSpec = paramFqn?.let { SUPPORTED_EVENTS[it] }
                ?: SUPPORTED_EVENTS.values.firstOrNull { ev ->
                    val owner = if (ev.isClientOnly) "$bridgePkg.ModporterFabricClientEvents" else "$bridgePkg.ModporterFabricEvents"
                    val expected = "$owner.${ev.wrapperSimpleName}"
                    paramFqn == expected || paramChain == expected
                }
                ?: return false
            if (evSpec.isModBus) return false
            resolvedPairs.add(m to evSpec)
        }

        val idx = block.statements.indexOf(exprStmt)
        if (idx < 0) return false
        val line = call.begin.map { it.line }.orElse(1)
        val before = call.toString()
        val replacements = mutableListOf<Statement>()
        // Keep construction and all uses of a client-only receiver inside one guard.
        val guardReceiver = initStmt != null && resolvedPairs.all { it.second.isClientOnly }
        if (initStmt != null) replacements.add(initStmt)
        for ((m, evSpec) in resolvedPairs) {
            if (targetFile != currentFile) {
                ensurePublicForCrossPackageBootstrap(targetCls, targetFile)
                if (!m.isPublic && !m.isPrivate) {
                    m.setProtected(false)
                    m.modifiers.add(0, Modifier.publicModifier())
                }
            }
            val owner = if (evSpec.isClientOnly) {
                state.needsClientEventsBridge = true
                state.needsClientBootstrap = true
                "$bridgePkg.ModporterFabricClientEvents"
            } else {
                state.needsEventsBridge = true
                "$bridgePkg.ModporterFabricEvents"
            }
            val listener = parseStmt("$owner.EVENT_BUS.addListener($owner.${evSpec.wrapperSimpleName}.class, $receiverExpr::${m.nameAsString});")
            replacements.add(
                if (evSpec.isClientOnly && !guardReceiver) IfStmt(parseExpr(CLIENT_ENV), BlockStmt(NodeList(listener)), null)
                else listener
            )
            for (ma in m.annotations.filter { resolveAnnotationFqn(it, targetResolver) == "net.neoforged.bus.api.SubscribeEvent" }.toList()) {
                ma.remove()
            }
        }
        if (guardReceiver) {
            val guarded = IfStmt(parseExpr(CLIENT_ENV), BlockStmt(NodeList(replacements)), null)
            replacements.clear()
            replacements.add(guarded)
        }
        if (targetFile != currentFile) {
            crossFileModified.add(targetFile)
        }
        block.statements.removeAt(idx)
        for ((offset, st) in replacements.withIndex()) {
            block.statements.add(idx + offset, st)
        }
        removableNeoImports.add("net.neoforged.neoforge.common.NeoForge")
        removableNeoImports.add("net.neoforged.bus.api.SubscribeEvent")
        recordEdit(
            NeoToFabric2612RuleIds.ENTRYPOINT_EVENT_SUBSCRIBER,
            line,
            "Rewrite statically-proven NeoForge.EVENT_BUS.register($arg) to ${resolvedPairs.size} explicit Fabric addListener call(s)",
            before,
            replacements.joinToString(" "),
        )
        return true
    }

    private fun inheritsScreenGetter(
        fqn: String,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        sourceSolver: com.github.javaparser.resolution.TypeSolver?,
        sdk: NeoToFabric2612SdkContext,
    ): Boolean {
        val screenFqn = "net.minecraft.client.gui.screens.Screen"
        val visited = linkedSetOf<String>()
        var cur = fqn
        while (visited.add(cur)) {
            if (cur == screenFqn) return true
            val td = allTypes[cur] as? ClassOrInterfaceDeclaration ?: return sdk.inheritsScreenGetter(cur)
            if (td.methods.any { it.nameAsString == "getMinecraft" && it.parameters.isEmpty() }) return false
            val cu = td.findCompilationUnit().orElse(null) ?: return false
            val resolver = NeoToFabric2612AstResolver(cu, allTypes, false, KNOWN_NEOFORGE_TYPES, sourceSolver)
            val ext = td.extendedTypes.singleOrNull() ?: return false
            cur = resolver.resolveTypeFqn(ext)?.replace('$', '.') ?: return false
        }
        return false
    }

    private fun isServerPacketListenerExpr(expr: Expression, resolver: NeoToFabric2612AstResolver): Boolean {
        val exprType = resolver.resolveExprType(expr)?.replace('$', '.')
        if (exprType == "net.minecraft.server.network.ServerGamePacketListenerImpl" ||
            exprType == "net.minecraft.server.network.ServerCommonPacketListenerImpl"
        ) {
            return true
        }
        if (expr is FieldAccessExpr && expr.nameAsString == "connection") {
            val ownerType = resolver.resolveExprType(expr.scope)?.replace('$', '.')
            if (ownerType == "net.minecraft.server.level.ServerPlayer") return true
        }
        return false
    }

    private fun isCustomPacketPayloadType(
        fqn: String,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        sourceSolver: com.github.javaparser.resolution.TypeSolver?,
    ): Boolean {
        if (fqn == "net.minecraft.network.protocol.common.custom.CustomPacketPayload") return true
        val td = allTypes[fqn]
        if (td != null) {
            val tdCu = td.findCompilationUnit().orElse(null)
            val tdResolver = tdCu?.let { NeoToFabric2612AstResolver(it, allTypes, false, KNOWN_NEOFORGE_TYPES, sourceSolver) }
            val impls = when (td) {
                is ClassOrInterfaceDeclaration -> td.implementedTypes
                is RecordDeclaration -> td.implementedTypes
                else -> emptyList()
            }
            for (impl in impls) {
                val implFqn = tdResolver?.resolveTypeFqn(impl)?.replace('$', '.') ?: impl.nameAsString
                if (implFqn == "net.minecraft.network.protocol.common.custom.CustomPacketPayload" ||
                    implFqn == "CustomPacketPayload"
                ) {
                    return true
                }
            }
        }
        if (sourceSolver != null) {
            val solved = runCatching { sourceSolver.tryToSolveType(fqn) }.getOrNull()
            if (solved != null && solved.isSolved) {
                val ancestors = runCatching { solved.correspondingDeclaration.getAllAncestors() }.getOrDefault(emptyList())
                if (ancestors.any { it.qualifiedName == "net.minecraft.network.protocol.common.custom.CustomPacketPayload" }) {
                    return true
                }
            }
        }
        return false
    }

    private fun parseModAnnotation(
        ann: AnnotationExpr,
        cls: ClassOrInterfaceDeclaration,
        resolver: NeoToFabric2612AstResolver,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
    ): Pair<String?, NeoToFabric2612SdkContext.TargetSide> {
        var modIdVal: String? = null
        var side = NeoToFabric2612SdkContext.TargetSide.BOTH
        when (ann) {
            is SingleMemberAnnotationExpr -> {
                modIdVal = resolveStringConstant(ann.memberValue, cls, resolver, allTypes)
            }
            is NormalAnnotationExpr -> {
                for (pair in ann.pairs) {
                    when (pair.nameAsString) {
                        "value" -> modIdVal = resolveStringConstant(pair.value, cls, resolver, allTypes)
                        "dist" -> side = parseDistExpr(pair.value)
                    }
                }
            }
        }
        return modIdVal to side
    }

    private fun parseEventBusSubscriberAnnotation(
        ann: AnnotationExpr,
        cls: ClassOrInterfaceDeclaration,
        resolver: NeoToFabric2612AstResolver,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
    ): Pair<String?, NeoToFabric2612SdkContext.TargetSide> {
        var modIdVal: String? = null
        var side = NeoToFabric2612SdkContext.TargetSide.BOTH
        when (ann) {
            is SingleMemberAnnotationExpr -> {
                val s = resolveStringConstant(ann.memberValue, cls, resolver, allTypes)
                if (s != null) modIdVal = s else side = parseDistExpr(ann.memberValue)
            }
            is NormalAnnotationExpr -> {
                for (pair in ann.pairs) {
                    when (pair.nameAsString) {
                        "modid" -> modIdVal = resolveStringConstant(pair.value, cls, resolver, allTypes)
                        "value", "dist" -> side = parseDistExpr(pair.value)
                    }
                }
            }
        }
        return modIdVal to side
    }

    private fun parseDistExpr(expr: Expression): NeoToFabric2612SdkContext.TargetSide {
        val tokens = when (expr) {
            is ArrayInitializerExpr -> expr.values.map { it.toString() }
            else -> listOf(expr.toString())
        }
        val hasClient = tokens.any { it.endsWith("CLIENT") }
        val hasServer = tokens.any { it.endsWith("DEDICATED_SERVER") }
        return when {
            hasClient && !hasServer -> NeoToFabric2612SdkContext.TargetSide.CLIENT
            hasServer && !hasClient -> NeoToFabric2612SdkContext.TargetSide.SERVER
            else -> NeoToFabric2612SdkContext.TargetSide.BOTH
        }
    }

    private fun resolveStringConstant(
        expr: Expression,
        cls: ClassOrInterfaceDeclaration,
        resolver: NeoToFabric2612AstResolver,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
    ): String? = when (expr) {
        is StringLiteralExpr -> expr.value
        is NameExpr -> cls.fields.flatMap { it.variables }
            .firstOrNull { it.nameAsString == expr.nameAsString }
            ?.initializer?.orElse(null)?.let { (it as? StringLiteralExpr)?.value }
        is FieldAccessExpr -> {
            val scopeFqn = resolver.resolveStaticTypeExpr(expr.scope)?.replace('$', '.')
            val targetType = when {
                expr.scope.toString() == cls.nameAsString -> cls
                scopeFqn != null -> allTypes[scopeFqn]
                else -> null
            }
            targetType?.fields?.flatMap { it.variables }
                ?.firstOrNull { it.nameAsString == expr.nameAsString }
                ?.initializer?.orElse(null)?.let { (it as? StringLiteralExpr)?.value }
        }
        else -> null
    }

    private fun detectModConstructorParams(
        cls: ClassOrInterfaceDeclaration,
        resolver: NeoToFabric2612AstResolver,
    ): List<NeoToFabric2612SdkContext.ModCtorParam>? {
        val ctors = cls.constructors
        if (ctors.isEmpty()) return emptyList()
        for (ctor in ctors) {
            val mapped = mutableListOf<NeoToFabric2612SdkContext.ModCtorParam>()
            var ok = true
            for (p in ctor.parameters) {
                when (resolver.resolveTypeFqn(p.type)?.replace('$', '.')) {
                    "net.neoforged.bus.api.IEventBus" -> mapped.add(NeoToFabric2612SdkContext.ModCtorParam.BUS)
                    "net.neoforged.fml.ModContainer" -> mapped.add(NeoToFabric2612SdkContext.ModCtorParam.CONTAINER)
                    "net.neoforged.api.distmarker.Dist" -> mapped.add(NeoToFabric2612SdkContext.ModCtorParam.DIST)
                    else -> {
                        ok = false
                        break
                    }
                }
            }
            if (ok && mapped.distinct().size == mapped.size) return mapped
        }
        return null
    }

    private fun mapBridgeWrapperToNeoEvent(resolvedFqn: String?, rawTypeText: String): String? {
        fun tryWrapper(text: String): String? {
            val clean = text.replace('$', '.').trim()
            val isBridgeWrapper = clean.contains(".modporter_fabric.ModporterFabricEvents.") ||
                clean.contains(".modporter_fabric.ModporterFabricClientEvents.") ||
                clean.startsWith("ModporterFabricEvents.") ||
                clean.startsWith("ModporterFabricClientEvents.")
            if (isBridgeWrapper) {
                val simple = clean.substringAfterLast('.')
                return SUPPORTED_EVENTS_BY_WRAPPER[simple]?.neoFqn
            }
            return null
        }
        if (!resolvedFqn.isNullOrBlank()) {
            val clean = resolvedFqn.replace('$', '.')
            if (clean in SUPPORTED_EVENTS) return clean
            tryWrapper(clean)?.let { return it }
            return clean
        }
        return tryWrapper(rawTypeText)
    }

    private fun resolveModConfigSpecExprFqn(expr: Expression, resolver: NeoToFabric2612AstResolver): String? {
        resolver.resolveExprType(expr)?.replace('$', '.')?.let { return it }
        if (expr is MethodCallExpr && expr.nameAsString == "build" && expr.arguments.isEmpty()) {
            val s = expr.scope.orElse(null)
            val sType = s?.let { resolver.resolveExprType(it)?.replace('$', '.') }
            if (sType == "net.neoforged.neoforge.common.ModConfigSpec.Builder" ||
                (sType != null && sType.endsWith(".ModporterFabricConfig.ModConfigSpec.Builder"))
            ) {
                return "net.neoforged.neoforge.common.ModConfigSpec"
            }
        }
        return null
    }

    private fun stripRedundantSubscribeEventOnAddListenerTarget(
        call: MethodCallExpr,
        evSpec: EventBridgeSpec,
        resolver: NeoToFabric2612AstResolver,
        cu: CompilationUnit,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        parsed: Map<Path, CompilationUnit>,
        crossFileModified: MutableSet<Path>,
        removableNeoImports: MutableSet<String>,
        recordEdit: (String, Int, String, String, String) -> Unit,
    ) {
        val mref = call.arguments.filterIsInstance<MethodReferenceExpr>().firstOrNull() ?: return
        val methodName = mref.identifier
        val ownerFqn = resolver.resolveStaticTypeExpr(mref.scope)?.replace('$', '.')
            ?: resolver.resolveExprType(mref.scope)?.replace('$', '.')
        val localMatch = cu.findAll(MethodDeclaration::class.java).firstOrNull { m ->
            m.nameAsString == methodName && m.parameters.size == 1 &&
                (ownerFqn == null || m.findAncestor(ClassOrInterfaceDeclaration::class.java)
                    .map { resolver.typeDeclFqn(it) == ownerFqn }.orElse(true))
        }
        if (localMatch != null) {
            val pType = localMatch.parameters[0].type
            val pFqn = mapBridgeWrapperToNeoEvent(resolver.resolveTypeFqn(pType)?.replace('$', '.'), pType.asString())
            if (pFqn == evSpec.neoFqn) {
                val subAnns = localMatch.annotations.filter {
                    resolveAnnotationFqn(it, resolver) == "net.neoforged.bus.api.SubscribeEvent"
                }
                if (subAnns.isNotEmpty()) {
                    val mLine = localMatch.begin.map { it.line }.orElse(1)
                    for (a in subAnns) a.remove()
                    removableNeoImports.add("net.neoforged.bus.api.SubscribeEvent")
                    recordEdit(
                        evSpec.ruleId,
                        mLine,
                        "Strip redundant @SubscribeEvent on method '$methodName' explicitly registered via addListener",
                        "@SubscribeEvent $methodName",
                        methodName,
                    )
                }
            }
            return
        }
        if (ownerFqn != null) {
            val otherTd = allTypes[ownerFqn] ?: return
            val otherCu = otherTd.findCompilationUnit().orElse(null) ?: return
            val otherFile = parsed.entries.firstOrNull { it.value === otherCu }?.key ?: return
            val otherResolver = NeoToFabric2612AstResolver(otherCu, allTypes, false, KNOWN_NEOFORGE_TYPES)
            val otherM = otherTd.methods.firstOrNull { it.nameAsString == methodName && it.parameters.size == 1 } ?: return
            val pType = otherM.parameters[0].type
            val pFqn = mapBridgeWrapperToNeoEvent(otherResolver.resolveTypeFqn(pType)?.replace('$', '.'), pType.asString())
            if (pFqn == evSpec.neoFqn) {
                val subAnns = otherM.annotations.filter {
                    resolveAnnotationFqn(it, otherResolver) == "net.neoforged.bus.api.SubscribeEvent"
                }
                if (subAnns.isNotEmpty()) {
                    for (a in subAnns) a.remove()
                    crossFileModified.add(otherFile)
                }
            }
        }
    }

    private fun detectListenerEventFqn(
        call: MethodCallExpr,
        resolver: NeoToFabric2612AstResolver,
        cu: CompilationUnit,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
    ): String? {
        for (arg in call.arguments) {
            when (arg) {
                is ClassExpr -> {
                    val resolved = resolver.resolveTypeFqn(arg.type)?.replace('$', '.')
                    mapBridgeWrapperToNeoEvent(resolved, arg.type.asString())?.let { return it }
                }
                is LambdaExpr -> {
                    val p = arg.parameters.firstOrNull()
                    if (p != null && !p.type.isUnknownType) {
                        val resolved = resolver.resolveTypeFqn(p.type)?.replace('$', '.')
                        mapBridgeWrapperToNeoEvent(resolved, p.type.asString())?.let { return it }
                    }
                }
                is MethodReferenceExpr -> {
                    val methodName = arg.identifier
                    val ownerFqn = resolver.resolveStaticTypeExpr(arg.scope)?.replace('$', '.')
                        ?: resolver.resolveExprType(arg.scope)?.replace('$', '.')
                    val matchingMethod = cu.findAll(MethodDeclaration::class.java).firstOrNull { m ->
                        m.nameAsString == methodName && m.parameters.size == 1 &&
                            (ownerFqn == null || m.findAncestor(ClassOrInterfaceDeclaration::class.java)
                                .map { resolver.typeDeclFqn(it) == ownerFqn }.orElse(true))
                    }
                    if (matchingMethod != null) {
                        val pType = matchingMethod.parameters[0].type
                        val resolved = resolver.resolveTypeFqn(pType)?.replace('$', '.')
                        mapBridgeWrapperToNeoEvent(resolved, pType.asString())?.let { return it }
                    }
                    if (ownerFqn != null) {
                        val otherTd = allTypes[ownerFqn]
                        val otherCu = otherTd?.findCompilationUnit()?.orElse(null)
                        if (otherTd != null && otherCu != null) {
                            val otherResolver = NeoToFabric2612AstResolver(otherCu, allTypes, false, KNOWN_NEOFORGE_TYPES)
                            val otherM = otherTd.methods.firstOrNull { it.nameAsString == methodName && it.parameters.size == 1 }
                            if (otherM != null) {
                                val pType = otherM.parameters[0].type
                                val resolved = otherResolver.resolveTypeFqn(pType)?.replace('$', '.')
                                mapBridgeWrapperToNeoEvent(resolved, pType.asString())?.let { return it }
                            }
                        }
                    }
                }
            }
        }
        return null
    }

    private fun isCreativeTabBuilderChain(expr: Expression, resolver: NeoToFabric2612AstResolver): Boolean {
        val resolved = resolver.resolveExprType(expr)?.replace('$', '.')
        if (resolved == "net.minecraft.world.item.CreativeModeTab.Builder") return true
        var cur: Expression? = expr
        while (cur is MethodCallExpr) {
            if (cur.nameAsString == "builder" && cur.arguments.isEmpty()) {
                val owner = cur.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (owner == "net.minecraft.world.item.CreativeModeTab") return true
            }
            cur = cur.scope.orElse(null)
        }
        return false
    }

    private fun isLoadingModListGetModFileById(call: MethodCallExpr, resolver: NeoToFabric2612AstResolver): Boolean {
        if (call.nameAsString != "getModFileById" || call.arguments.size != 1) return false
        val lmlCall = call.scope.orElse(null) as? MethodCallExpr ?: return false
        if (lmlCall.nameAsString != "getLoadingModList" || lmlCall.arguments.isNotEmpty()) return false
        val fmlScope = lmlCall.scope.orElse(null) ?: return false
        return isFmlLoaderCurrentOrEnv(fmlScope, resolver)
    }

    private fun isFmlLoaderCurrentOrEnv(expr: Expression, resolver: NeoToFabric2612AstResolver): Boolean {
        val staticFqn = resolver.resolveStaticTypeExpr(expr)?.replace('$', '.')
        if (staticFqn == "net.neoforged.fml.loading.FMLLoader" || staticFqn == "net.neoforged.fml.loading.FMLEnvironment") {
            return true
        }
        if (expr is MethodCallExpr && expr.nameAsString == "getCurrent" && expr.arguments.isEmpty()) {
            val owner = expr.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
            return owner == "net.neoforged.fml.loading.FMLLoader"
        }
        return false
    }

    private fun isNeoForgeEventBus(expr: Expression, resolver: NeoToFabric2612AstResolver): Boolean {
        if (expr !is FieldAccessExpr || expr.nameAsString != "EVENT_BUS") return false
        return resolver.resolveStaticTypeExpr(expr.scope)?.replace('$', '.') == "net.neoforged.neoforge.common.NeoForge"
    }

    private fun outerEventImport(fqn: String): String? {
        val parts = fqn.split('.')
        val firstCap = parts.indexOfFirst { it.isNotEmpty() && it[0].isUpperCase() }
        if (firstCap < 0 || firstCap == parts.lastIndex) return null
        return parts.subList(0, firstCap + 1).joinToString(".")
    }

    private fun nodeDepth(node: Node): Int {
        var d = 0
        var cur = node.parentNode.orElse(null)
        while (cur != null) { d++; cur = cur.parentNode.orElse(null) }
        return d
    }

    private fun isSimpleNameStillUsedAsNeo(cu: CompilationUnit, fqn: String, resolver: NeoToFabric2612AstResolver): Boolean {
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
        private const val CLIENT_ENV = "net.fabricmc.loader.api.FabricLoader.getInstance().getEnvironmentType() == net.fabricmc.api.EnvType.CLIENT"
        private val SHADOW_CHECK_TYPES = mapOf(
            "Mod" to "net.neoforged.fml.common.Mod",
            "EventBusSubscriber" to "net.neoforged.fml.common.EventBusSubscriber",
            "FMLLoader" to "net.neoforged.fml.loading.FMLLoader",
            "FMLEnvironment" to "net.neoforged.fml.loading.FMLEnvironment",
            "ModList" to "net.neoforged.fml.ModList",
            "FMLPaths" to "net.neoforged.fml.loading.FMLPaths",
            "NeoForge" to "net.neoforged.neoforge.common.NeoForge",
            "Dist" to "net.neoforged.api.distmarker.Dist",
            "DeferredRegister" to "net.neoforged.neoforge.registries.DeferredRegister",
        )

        internal val SUPPORTED_EVENTS: Map<String, EventBridgeSpec> = listOf(
            // Mod-bus common events
            EventBridgeSpec("net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent", "FMLCommonSetupEvent", true, false, NeoToFabric2612RuleIds.API_MOD_LIFECYCLE),
            EventBridgeSpec("net.neoforged.fml.event.config.ModConfigEvent", "ModConfigEvent", true, false, NeoToFabric2612RuleIds.API_CONFIG),
            EventBridgeSpec("net.neoforged.fml.event.config.ModConfigEvent.Loading", "ModConfigLoadingEvent", true, false, NeoToFabric2612RuleIds.API_CONFIG),
            EventBridgeSpec("net.neoforged.fml.event.config.ModConfigEvent.Reloading", "ModConfigReloadingEvent", true, false, NeoToFabric2612RuleIds.API_CONFIG),
            EventBridgeSpec("net.neoforged.neoforge.registries.RegisterEvent", "RegisterEvent", true, false, NeoToFabric2612RuleIds.API_REGISTER_EVENT),
            EventBridgeSpec("net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent", "BuildCreativeModeTabContentsEvent", true, false, NeoToFabric2612RuleIds.API_CREATIVE_TABS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent", "EntityAttributeCreationEvent", true, false, NeoToFabric2612RuleIds.API_ENTITIES),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent", "RegisterSpawnPlacementsEvent", true, false, NeoToFabric2612RuleIds.API_ENTITIES),
            EventBridgeSpec("net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent", "RegisterPayloadHandlersEvent", true, false, NeoToFabric2612RuleIds.API_NETWORKING),
            // Mod-bus client events
            EventBridgeSpec("net.neoforged.fml.event.lifecycle.FMLClientSetupEvent", "FMLClientSetupEvent", true, true, NeoToFabric2612RuleIds.API_MOD_LIFECYCLE),
            EventBridgeSpec("net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent", "RegisterKeyMappingsEvent", true, true, NeoToFabric2612RuleIds.API_KEY_MAPPINGS),
            EventBridgeSpec("net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers", "RegisterRenderers", true, true, NeoToFabric2612RuleIds.API_ENTITIES),
            EventBridgeSpec("net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterLayerDefinitions", "RegisterLayerDefinitions", true, true, NeoToFabric2612RuleIds.API_ENTITIES),
            EventBridgeSpec("net.neoforged.neoforge.client.event.AddClientReloadListenersEvent", "AddClientReloadListenersEvent", true, true, NeoToFabric2612RuleIds.API_RESOURCE_RELOAD),
            EventBridgeSpec("net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.BlockTintSources", "BlockTintSourcesEvent", true, true, NeoToFabric2612RuleIds.API_BLOCK_COLORS),
            EventBridgeSpec("net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent", "RegisterParticleProvidersEvent", true, true, NeoToFabric2612RuleIds.API_PARTICLES),
            EventBridgeSpec("net.neoforged.neoforge.client.event.RegisterRangeSelectItemModelPropertyEvent", "RegisterRangeSelectItemModelPropertyEvent", true, true, NeoToFabric2612RuleIds.API_ENTITIES),
            EventBridgeSpec("net.neoforged.neoforge.client.event.RegisterConditionalItemModelPropertyEvent", "RegisterConditionalItemModelPropertyEvent", true, true, NeoToFabric2612RuleIds.API_ENTITIES),
            EventBridgeSpec("net.neoforged.neoforge.client.event.RegisterSpecialModelRendererEvent", "RegisterSpecialModelRendererEvent", true, true, NeoToFabric2612RuleIds.API_ENTITIES),
            EventBridgeSpec("net.neoforged.neoforge.client.event.RegisterGuiLayersEvent", "RegisterGuiLayersEvent", true, true, NeoToFabric2612RuleIds.API_SCREEN_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.client.event.RegisterMenuScreensEvent", "RegisterMenuScreensEvent", true, true, NeoToFabric2612RuleIds.API_SCREEN_EVENTS),
            // Game-bus common/server events
            EventBridgeSpec("net.neoforged.neoforge.event.server.ServerAboutToStartEvent", "ServerAboutToStartEvent", false, false, NeoToFabric2612RuleIds.API_SERVER_LIFECYCLE),
            EventBridgeSpec("net.neoforged.neoforge.event.server.ServerStartingEvent", "ServerStartingEvent", false, false, NeoToFabric2612RuleIds.API_SERVER_LIFECYCLE),
            EventBridgeSpec("net.neoforged.neoforge.event.server.ServerStartedEvent", "ServerStartedEvent", false, false, NeoToFabric2612RuleIds.API_SERVER_LIFECYCLE),
            EventBridgeSpec("net.neoforged.neoforge.event.server.ServerStoppingEvent", "ServerStoppingEvent", false, false, NeoToFabric2612RuleIds.API_SERVER_LIFECYCLE),
            EventBridgeSpec("net.neoforged.neoforge.event.server.ServerStoppedEvent", "ServerStoppedEvent", false, false, NeoToFabric2612RuleIds.API_SERVER_LIFECYCLE),
            EventBridgeSpec("net.neoforged.neoforge.event.tick.ServerTickEvent.Pre", "ServerTickPreEvent", false, false, NeoToFabric2612RuleIds.API_TICK_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.tick.ServerTickEvent.Post", "ServerTickPostEvent", false, false, NeoToFabric2612RuleIds.API_TICK_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.tick.LevelTickEvent.Pre", "LevelTickPreEvent", false, false, NeoToFabric2612RuleIds.API_TICK_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.tick.LevelTickEvent.Post", "LevelTickPostEvent", false, false, NeoToFabric2612RuleIds.API_TICK_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.level.LevelEvent.Load", "LevelLoadEvent", false, false, NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.level.LevelEvent.Unload", "LevelUnloadEvent", false, false, NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.RegisterCommandsEvent", "RegisterCommandsEvent", false, false, NeoToFabric2612RuleIds.API_COMMANDS),
            EventBridgeSpec("net.neoforged.neoforge.event.AddServerReloadListenersEvent", "AddServerReloadListenersEvent", false, false, NeoToFabric2612RuleIds.API_RESOURCE_RELOAD),
            EventBridgeSpec("net.neoforged.neoforge.event.TagsUpdatedEvent", "TagsUpdatedEvent", false, false, NeoToFabric2612RuleIds.API_TAGS),
            EventBridgeSpec("net.neoforged.neoforge.event.TagsUpdatedEvent.ServerDataLoad", "TagsUpdatedServerDataLoadEvent", false, false, NeoToFabric2612RuleIds.API_TAGS),
            EventBridgeSpec("net.neoforged.neoforge.event.LootTableLoadEvent", "LootTableLoadEvent", false, false, NeoToFabric2612RuleIds.API_LOOT_TABLES),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.LeftClickBlock", "LeftClickBlockEvent", false, false, NeoToFabric2612RuleIds.API_INTERACT_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock", "RightClickBlockEvent", false, false, NeoToFabric2612RuleIds.API_INTERACT_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickItem", "RightClickItemEvent", false, false, NeoToFabric2612RuleIds.API_INTERACT_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteract", "EntityInteractEvent", false, false, NeoToFabric2612RuleIds.API_INTERACT_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteractSpecific", "EntityInteractSpecificEvent", false, false, NeoToFabric2612RuleIds.API_INTERACT_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.level.block.BreakBlockEvent", "BreakBlockEvent", false, false, NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent", "PlayerLoggedInEvent", false, false, NeoToFabric2612RuleIds.API_CONNECTION_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent", "PlayerLoggedOutEvent", false, false, NeoToFabric2612RuleIds.API_CONNECTION_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.EntityJoinLevelEvent", "EntityJoinLevelEvent", false, false, NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent", "EntityLeaveLevelEvent", false, false, NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent", "LivingIncomingDamageEvent", false, false, NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post", "LivingDamagePostEvent", false, false, NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.living.LivingDeathEvent", "LivingDeathEvent", false, false, NeoToFabric2612RuleIds.API_WORLD_ENTITY_EVENTS),
            // Game-bus client events
            EventBridgeSpec("net.neoforged.neoforge.client.event.ClientTickEvent.Pre", "ClientTickPreEvent", false, true, NeoToFabric2612RuleIds.API_TICK_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.client.event.ClientTickEvent.Post", "ClientTickPostEvent", false, true, NeoToFabric2612RuleIds.API_TICK_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingIn", "ClientLoggingInEvent", false, true, NeoToFabric2612RuleIds.API_CONNECTION_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut", "ClientLoggingOutEvent", false, true, NeoToFabric2612RuleIds.API_CONNECTION_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.event.entity.player.ItemTooltipEvent", "ItemTooltipEvent", false, true, NeoToFabric2612RuleIds.API_TOOLTIPS),
            EventBridgeSpec("net.neoforged.neoforge.client.event.ScreenEvent.Init.Post", "ScreenInitPostEvent", false, true, NeoToFabric2612RuleIds.API_SCREEN_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.client.event.ScreenEvent.KeyPressed.Pre", "ScreenKeyPressedPreEvent", false, true, NeoToFabric2612RuleIds.API_SCREEN_EVENTS),
            EventBridgeSpec("net.neoforged.neoforge.client.event.ScreenEvent.Render.Post", "ScreenRenderPostEvent", false, true, NeoToFabric2612RuleIds.API_SCREEN_EVENTS),
        ).associateBy { it.neoFqn }

        private val SUPPORTED_EVENTS_BY_WRAPPER: Map<String, EventBridgeSpec> =
            SUPPORTED_EVENTS.values.associateBy { it.wrapperSimpleName }

        private val NEOFORGE_TO_FABRIC_TAG_CLASS: Map<String, String> = mapOf(
            "net.neoforged.neoforge.common.Tags.Blocks" to "net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags",
            "net.neoforged.neoforge.common.Tags.Items" to "net.fabricmc.fabric.api.tag.convention.v2.ConventionalItemTags",
            "net.neoforged.neoforge.common.Tags.Biomes" to "net.fabricmc.fabric.api.tag.convention.v2.ConventionalBiomeTags",
            "net.neoforged.neoforge.common.Tags.EntityTypes" to "net.fabricmc.fabric.api.tag.convention.v2.ConventionalEntityTypeTags",
            "net.neoforged.neoforge.common.Tags.Fluids" to "net.fabricmc.fabric.api.tag.convention.v2.ConventionalFluidTags",
            "net.neoforged.neoforge.common.Tags.Enchantments" to "net.fabricmc.fabric.api.tag.convention.v2.ConventionalEnchantmentTags",
            "net.neoforged.neoforge.common.Tags.Structures" to "net.fabricmc.fabric.api.tag.convention.v2.ConventionalStructureTags",
        )

        private val VERIFIED_FABRIC_CONVENTION_TAGS: Map<String, Set<String>> = mapOf(
            "net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags" to setOf(
                "STONES", "COBBLESTONES", "DEEPSLATE_COBBLESTONES", "INFESTED_COBBLESTONES",
                "MOSSY_COBBLESTONES", "NORMAL_COBBLESTONES", "NETHERRACKS", "END_STONES",
                "GRAVELS", "OBSIDIANS", "NORMAL_OBSIDIANS", "CRYING_OBSIDIANS", "FROGLIGHTS",
                "ORES", "COAL_ORES", "COPPER_ORES", "DIAMOND_ORES", "EMERALD_ORES", "GOLD_ORES",
                "IRON_ORES", "LAPIS_ORES", "NETHERITE_SCRAP_ORES", "QUARTZ_ORES", "REDSTONE_ORES",
                "BARRELS", "WOODEN_BARRELS", "BOOKSHELVES", "CHESTS", "WOODEN_CHESTS",
                "TRAPPED_CHESTS", "ENDER_CHESTS", "GLASS_BLOCKS", "GLASS_BLOCKS_COLORLESS",
                "GLASS_BLOCKS_CHEAP", "GLASS_BLOCKS_TINTED", "GLASS_PANES", "GLASS_PANES_COLORLESS",
                "GLAZED_TERRACOTTAS", "CONCRETES", "BUDDING_BLOCKS", "BUDS", "CLUSTERS",
                "VILLAGER_JOB_SITES", "STORAGE_BLOCKS", "SANDS", "SANDSTONE_BLOCKS",
            ),
            "net.fabricmc.fabric.api.tag.convention.v2.ConventionalItemTags" to setOf(
                "ORES", "STORAGE_BLOCKS", "INGOTS", "NUGGETS", "GEMS", "DUSTS", "RAW_MATERIALS",
                "TOOLS", "MELEE_WEAPON_TOOLS", "RANGED_WEAPON_TOOLS", "MINING_TOOL_TOOLS",
                "SHEAR_TOOLS", "SHIELD_TOOLS", "BOW_TOOLS", "CROSSBOW_TOOLS", "FOODS", "DRINKS",
                "SEEDS", "CROPS", "DYES", "CHESTS", "GLASS_BLOCKS", "GLASS_PANES", "STONES",
            ),
            "net.fabricmc.fabric.api.tag.convention.v2.ConventionalBiomeTags" to setOf(
                "IS_OVERWORLD", "IS_NETHER", "IS_END", "IS_HOT", "IS_COLD", "IS_TEMPERATE",
                "IS_WET", "IS_DRY", "IS_FOREST", "IS_PLAINS", "IS_DESERT", "IS_SWAMP",
                "IS_OCEAN", "IS_RIVER", "IS_BEACH", "IS_MOUNTAIN", "IS_CAVE", "IS_TAIGA",
                "IS_JUNGLE", "IS_SAVANNA", "IS_BADLANDS", "IS_SNOWY", "IS_ICY",
            ),
            "net.fabricmc.fabric.api.tag.convention.v2.ConventionalEntityTypeTags" to setOf(
                "BOSSES", "MINECARTS", "BOATS", "CAPTURING_NOT_SUPPORTED", "TELEPORTING_NOT_SUPPORTED",
            ),
            "net.fabricmc.fabric.api.tag.convention.v2.ConventionalFluidTags" to setOf(
                "WATER", "LAVA", "MILK", "GASEOUS", "HONEY", "EXPERIENCE", "POTION",
            ),
            "net.fabricmc.fabric.api.tag.convention.v2.ConventionalEnchantmentTags" to setOf(
                "INCREASE_BLOCK_DROPS", "INCREASE_ENTITY_DROPS", "WEAPON_DAMAGE_ENHANCEMENTS",
                "ENTITY_SPEED_ENHANCEMENTS", "ENTITY_DEFENSE_ENHANCEMENTS", "ENTITY_AUXILIARY_MOVEMENT_ENHANCEMENTS",
            ),
            "net.fabricmc.fabric.api.tag.convention.v2.ConventionalStructureTags" to setOf(
                "HIDDEN_FROM_DISPLAYERS", "HIDDEN_FROM_LOCATOR_SELECTION",
            ),
        )

        private val VANILLA_GUI_LAYERS_MAP: Map<String, String> = mapOf(
            "CAMERA_OVERLAYS" to "MISC_OVERLAYS",
            "CROSSHAIR" to "CROSSHAIR",
            "SPECTATOR_MENU" to "SPECTATOR_MENU",
            "HOTBAR" to "HOTBAR",
            "ARMOR_LEVEL" to "ARMOR_BAR",
            "PLAYER_HEALTH" to "HEALTH_BAR",
            "FOOD_LEVEL" to "FOOD_BAR",
            "AIR_LEVEL" to "AIR_BAR",
            "VEHICLE_HEALTH" to "MOUNT_HEALTH",
            "EXPERIENCE_LEVEL" to "EXPERIENCE_LEVEL",
            "SELECTED_ITEM_NAME" to "HELD_ITEM_TOOLTIP",
            "SPECTATOR_TOOLTIP" to "SPECTATOR_TOOLTIP",
            "EFFECTS" to "MOB_EFFECTS",
            "BOSS_OVERLAY" to "BOSS_BAR",
            "SLEEP_OVERLAY" to "SLEEP",
            "DEMO_OVERLAY" to "DEMO_TIMER",
            "SCOREBOARD_SIDEBAR" to "SCOREBOARD",
            "OVERLAY_MESSAGE" to "OVERLAY_MESSAGE",
            "TITLE" to "TITLE_AND_SUBTITLE",
            "CHAT" to "CHAT",
            "TAB_LIST" to "PLAYER_LIST",
            "SUBTITLE_OVERLAY" to "SUBTITLES",
        )

        private val KNOWN_NEOFORGE_TYPES: Set<String> = buildSet {
            add("net.neoforged.fml.common.Mod")
            add("net.neoforged.fml.common.EventBusSubscriber")
            add("net.neoforged.bus.api.SubscribeEvent")
            add("net.neoforged.bus.api.IEventBus")
            add("net.neoforged.fml.ModContainer")
            add("net.neoforged.fml.ModList")
            add("net.neoforged.fml.loading.FMLLoader")
            add("net.neoforged.fml.loading.FMLEnvironment")
            add("net.neoforged.fml.loading.FMLPaths")
            add("net.neoforged.api.distmarker.Dist")
            add("net.neoforged.neoforge.common.NeoForge")
            add("net.neoforged.neoforge.registries.DeferredRegister")
            add("net.neoforged.neoforge.registries.DeferredRegister.Items")
            add("net.neoforged.neoforge.registries.DeferredRegister.Blocks")
            add("net.neoforged.neoforge.registries.DeferredRegister.DataComponents")
            add("net.neoforged.neoforge.registries.DeferredRegister.Entities")
            add("net.neoforged.neoforge.registries.DeferredHolder")
            add("net.neoforged.neoforge.registries.DeferredItem")
            add("net.neoforged.neoforge.registries.DeferredBlock")
            add("net.neoforged.neoforge.event.tick.ServerTickEvent")
            add("net.neoforged.neoforge.event.tick.LevelTickEvent")
            add("net.neoforged.neoforge.event.level.LevelEvent")
            add("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")
            add("net.neoforged.neoforge.event.entity.player.PlayerEvent")
            add("net.neoforged.neoforge.client.event.ClientTickEvent")
            add("net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent")
            add("net.neoforged.neoforge.client.event.EntityRenderersEvent")
            add("net.neoforged.neoforge.client.event.RegisterColorHandlersEvent")
            add("net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent")
            add("net.neoforged.neoforge.client.event.RegisterRangeSelectItemModelPropertyEvent")
            add("net.neoforged.neoforge.client.event.RegisterConditionalItemModelPropertyEvent")
            add("net.neoforged.neoforge.client.event.RegisterSpecialModelRendererEvent")
            add("net.neoforged.neoforge.client.event.RegisterGuiLayersEvent")
            add("net.neoforged.neoforge.client.event.RegisterMenuScreensEvent")
            add("net.neoforged.neoforge.client.gui.GuiLayer")
            add("net.neoforged.neoforge.client.gui.VanillaGuiLayers")
            add("net.neoforged.neoforge.common.util.FakePlayer")
            add("net.neoforged.neoforge.common.util.FakePlayerFactory")
            add("net.neoforged.neoforge.server.ServerLifecycleHooks")
            add("net.neoforged.neoforge.server.command.EnumArgument")
            add("net.neoforged.neoforge.common.ModConfigSpec")
            add("net.neoforged.neoforge.common.ModConfigSpec.Builder")
            add("net.neoforged.neoforge.common.ModConfigSpec.BooleanValue")
            add("net.neoforged.neoforge.common.ModConfigSpec.IntValue")
            add("net.neoforged.neoforge.common.ModConfigSpec.LongValue")
            add("net.neoforged.neoforge.common.ModConfigSpec.DoubleValue")
            add("net.neoforged.neoforge.common.ModConfigSpec.EnumValue")
            add("net.neoforged.neoforge.common.ModConfigSpec.ConfigValue")
            add("net.neoforged.fml.config.ModConfig")
            add("net.neoforged.fml.config.ModConfig.Type")
            add("net.neoforged.fml.event.config.ModConfigEvent")
            add("net.neoforged.neoforge.common.Tags")
            add("net.neoforged.neoforge.common.Tags.Blocks")
            add("net.neoforged.neoforge.common.Tags.Items")
            add("net.neoforged.neoforge.common.Tags.Biomes")
            add("net.neoforged.neoforge.common.Tags.EntityTypes")
            add("net.neoforged.neoforge.common.Tags.Fluids")
            add("net.neoforged.neoforge.common.Tags.Enchantments")
            add("net.neoforged.neoforge.common.Tags.Structures")
            add("net.neoforged.neoforge.event.TagsUpdatedEvent")
            add("net.neoforged.neoforge.event.entity.living.LivingDamageEvent")
            add("net.neoforged.neoforge.client.event.ScreenEvent")
            add("net.neoforged.neoforge.client.event.ScreenEvent.Init")
            add("net.neoforged.neoforge.client.event.ScreenEvent.KeyPressed")
            add("net.neoforged.neoforge.client.event.ScreenEvent.Render")
            add("net.neoforged.neoforge.network.registration.PayloadRegistrar")
            add("net.neoforged.neoforge.network.handling.IPayloadContext")
            add("net.neoforged.neoforge.network.handling.IPayloadHandler")
            add("net.neoforged.neoforge.network.PacketDistributor")
            add("net.neoforged.neoforge.client.network.ClientPacketDistributor")
            add("net.neoforged.neoforge.data.event.GatherDataEvent")
            add("net.neoforged.neoforge.data.event.GatherDataEvent.Client")
            add("net.neoforged.neoforge.data.event.GatherDataEvent.Server")
            addAll(SUPPORTED_EVENTS.keys)
        }

        private val DATAGEN_BASE_TYPES = setOf(
            "net.minecraft.data.DataProvider",
            "net.minecraft.data.loot.LootTableProvider",
            "net.minecraft.data.recipes.RecipeProvider",
            "net.minecraft.client.data.models.ModelProvider",
            "net.neoforged.neoforge.common.data.BlockTagsProvider",
            "net.neoforged.neoforge.common.data.ItemTagsProvider",
            "net.neoforged.neoforge.common.data.LanguageProvider",
            "net.neoforged.neoforge.common.data.DataMapProvider",
            "net.neoforged.neoforge.common.data.DatapackBuiltinEntriesProvider",
            "net.neoforged.neoforge.common.data.SoundDefinitionsProvider",
            "net.neoforged.neoforge.common.data.GlobalLootModifierProvider",
            "net.neoforged.neoforge.client.data.SpriteSourceProvider",
        )

        fun deriveBasePackage(
            info: NeoToFabric2612ProjectLayout.ProjectInfo,
            parsed: Map<Path, CompilationUnit>,
            modId: String,
        ): String {
            require(modId.isNotBlank()) { "modId must be non-blank" }
            val pkgs = parsed.values.mapNotNull { cu -> cu.packageDeclaration.map { it.nameAsString }.orElse(null) }
                .filter { it.isNotBlank() && !it.endsWith(".modporter_neoforge") && !it.endsWith(".mixin") && !it.contains(".mixin.") }
                .sortedBy { it.length }
            pkgs.firstOrNull()?.let { return it }
            val mavenGroup = info.properties["mod_group_id"]?.trim()
                ?: info.properties["maven_group"]?.trim()
            if (!mavenGroup.isNullOrBlank() && mavenGroup.matches(Regex("[a-zA-Z_][a-zA-Z0-9_.]*"))) {
                return mavenGroup
            }
            val cleanId = modId.lowercase().replace(Regex("[^a-z0-9_]"), "_")
            return "com.modporter.ported.$cleanId"
        }
    }
}
