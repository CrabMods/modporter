package com.modporter.rules.fabric262toneoforge262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.VoidType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Pure JavaParser AST + symbol-ownership pass migrating Fabric 26.2 Loader & Fabric API calls
 * to NeoForge 26.2.0.95 equivalents.
 *
 * Ownership is checked on JavaParser nodes. Unsupported forms must survive
 * to final validation or record a refusal before the owning import is removed.
 */
internal class FabricToNeo262ApiPass(
    private val sdk: FabricToNeo262SdkContext,
) : Pass {
    override val name = "Fabric 26.2 -> NeoForge 26.2 Loader & Fabric API"
    override val order = 10

    override val registeredRuleIds = setOf(
        FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE,
        FabricToNeo262RuleIds.ENTRYPOINT_ENVIRONMENT,
        FabricToNeo262RuleIds.LOADER_FABRIC_LOADER,
        FabricToNeo262RuleIds.LOADER_ENV_TYPE,
        FabricToNeo262RuleIds.API_SERVER_LIFECYCLE,
        FabricToNeo262RuleIds.API_ARRAY_EVENT,
        FabricToNeo262RuleIds.API_TICK_EVENTS,
        FabricToNeo262RuleIds.API_WORLD_ENTITY_EVENTS,
        FabricToNeo262RuleIds.API_CONNECTION_EVENTS,
        FabricToNeo262RuleIds.API_COMMANDS,
        FabricToNeo262RuleIds.API_CREATIVE_TABS,
        FabricToNeo262RuleIds.API_TOOLTIPS,
        FabricToNeo262RuleIds.API_KEY_MAPPINGS,
        FabricToNeo262RuleIds.API_RESOURCE_RELOAD,
        FabricToNeo262RuleIds.API_SCREEN_EVENTS,
        FabricToNeo262RuleIds.API_INTERACT_EVENTS,
        FabricToNeo262RuleIds.API_NETWORKING,
        FabricToNeo262RuleIds.API_REGISTRY,
        FabricToNeo262RuleIds.API_LOOT_TABLES,
        FabricToNeo262RuleIds.API_ENTITIES,
        FabricToNeo262RuleIds.API_BIOME_MODIFICATIONS,
        FabricToNeo262RuleIds.BUILD_DATAGEN_CLEANUP,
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
        val modId = meta?.id?.trim().orEmpty()
        if (fmj == null || meta == null || modId.isBlank()) {
            exec.match(
                FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE,
                fmj ?: root.resolve("src/main/resources/fabric.mod.json"),
                1,
            ).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                info.fabricModJsonParseError
                    ?: "fabric.mod.json is missing or omits required non-blank 'id'; refusing without guessing a modId.",
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }
        state.modId = modId
        state.basePackage = deriveBasePackage(info, modId)
        val bridgePkg = "${state.basePackage}.modporter_neoforge"

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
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
                exec.match(FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE, file, 1)
                    .refuse(RefusalCategory.NON_LOSSLESS_FEATURE, "Failed to parse Java source.")
                continue
            }
            parsed[file] = res.result.get()
        }

        val modifiedFiles = linkedSetOf<Path>()

        // Do not let the last declaration or import win when source roots overlap.
        val owners = parsed.values.flatMap { cu ->
            val pkg = cu.packageDeclaration.map { it.nameAsString + "." }.orElse("")
            cu.types.map { pkg + it.nameAsString }
        }
        val ambiguous = owners.groupingBy { it }.eachCount().filter { (type, count) ->
            count > 1 || type.startsWith("net.fabricmc.") || type.startsWith("net.neoforged.")
        }
        if (ambiguous.isNotEmpty()) {
            exec.match(FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE, fmj, 1).refuse(
                RefusalCategory.SHADOWED_OWNER, "Duplicate or loader-owned project types: ${ambiguous.keys}",
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }
        for ((file, unit) in parsed) {
            val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }
            val conflicts = imports.distinct().groupBy { it.substringAfterLast('.') }.filterValues { it.size > 1 }
            if (conflicts.isNotEmpty()) {
                exec.match(FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE, file, 1).refuse(
                    RefusalCategory.SHADOWED_OWNER, "Competing explicit imports: $conflicts",
                )
            }
            val fabricNames = imports.filter { it.startsWith("net.fabricmc.") }.map { it.substringAfterLast('.') }
            if (unit.findAll(com.github.javaparser.ast.expr.TypePatternExpr::class.java).any { it.nameAsString in fabricNames }) {
                exec.match(FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE, file, 1).refuse(
                    RefusalCategory.SHADOWED_OWNER, "Pattern binding overlaps an imported Fabric owner.",
                )
            }
            if (sdk.hasTargetSdk()) {
                for (owner in imports.filter { it.startsWith("net.fabricmc.") }) {
                    if (sourceSolver?.tryToSolveType(owner)?.isSolved != true) {
                        exec.match(FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE, file, 1).refuse(
                            RefusalCategory.UNSUPPORTED_LOADER_API, "Missing Fabric 26.2 SDK owner $owner.",
                        )
                    }
                }
            }
        }

        // Step 0a: Remove AST-proven unreachable build-time fabric-datagen sources
        // (runtime data/assets are preserved in src/main/generated or src/main/resources).
        cleanupUnreachableDatagenFiles(
            parsed = parsed,
            sourceSolver = sourceSolver,
            info = info,
            state = state,
            write = write,
            changes = changes,
            exec = exec,
        )

        val allTypes = FabricToNeo262AstResolver.collectProjectTypes(parsed)

        val requiredInitializers = mapOf("main" to "net.fabricmc.api.ModInitializer",
            "client" to "net.fabricmc.api.ClientModInitializer", "server" to "net.fabricmc.api.DedicatedServerModInitializer")
        for ((group, entries) in meta.entrypoints) {
            val expected = requiredInitializers[group] ?: continue
            for (entry in entries) {
                val owner = allTypes[entry.value] as? ClassOrInterfaceDeclaration
                val unit = owner?.findCompilationUnit()?.orElse(null)
                val resolution = unit?.let {
                    FabricToNeo262AstResolver(it, allTypes, sourceSolver != null, KNOWN_FABRIC_TYPES, sourceSolver)
                }
                if (owner == null || !owner.isTopLevelType || !owner.isPublic || owner.isInterface || owner.isAbstract ||
                    owner.constructors.isNotEmpty() && owner.constructors.none { it.isPublic && it.parameters.isEmpty() } ||
                    owner.implementedTypes.none { resolution?.resolveTypeFqn(it) == expected } ||
                    owner.methods.none { it.nameAsString == ENTRYPOINT_INTERFACES[expected] && it.isPublic &&
                        !it.isStatic && it.type.isVoidType && it.parameters.isEmpty() && it.body.isPresent }) {
                    exec.match(FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE, fmj, 1).refuse(
                        RefusalCategory.SHADOWED_OWNER, "Unproven $group initializer class or method: ${entry.value}",
                    )
                }
            }
        }

        // Only a declared main initializer is known to load before the registration event.
        val mainOwners = meta.entrypoints["main"].orEmpty().map { it.value }.toSet()
        val helpersReady = deferStaticIntrusiveRegistrationHelpers(
            parsed = parsed,
            mainOwners = mainOwners,
            allTypes = allTypes,
            sourceSolver = sourceSolver,
            bridgePkg = bridgePkg,
            state = state,
            changes = changes,
            exec = exec,
            modifiedFiles = modifiedFiles,
            parseExpr = ::parseExpr,
            parseType = ::parseType,
            parseStmt = ::parseStmt,
        )
        if (!helpersReady) return exec.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))

        for ((file, cu) in parsed) {
            val resolver = FabricToNeo262AstResolver(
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
                        FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE,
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
                        val type = ann.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                        val argument = (ann as? com.github.javaparser.ast.expr.SingleMemberAnnotationExpr)?.memberValue as? FieldAccessExpr
                        val group = when (argument?.nameAsString) {
                            "CLIENT" -> "client"
                            "SERVER" -> "server"
                            else -> null
                        }
                        if (type == null || argument == null || group == null ||
                            resolver.resolveStaticTypeExpr(argument.scope) != "net.fabricmc.api.EnvType" ||
                            meta.entrypoints[group].orEmpty().none { it.value == resolver.typeDeclFqn(type) }) {
                            exec.match(FabricToNeo262RuleIds.ENTRYPOINT_ENVIRONMENT, file, line).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE, "Environment stripping requires a matching side-gated initializer.",
                            )
                            continue
                        }
                        val before = ann.toString()
                        ann.remove()
                        removableFabricImports.add("net.fabricmc.api.Environment")
                        removableFabricImports.add("net.fabricmc.api.EnvType")
                        recordEdit(
                            FabricToNeo262RuleIds.ENTRYPOINT_ENVIRONMENT,
                            line,
                            "Remove Fabric @Environment annotation (NeoForge 26.2 / FML 11 uses explicit Dist guards)",
                            before,
                            "(removed)",
                        )
                    }
                    "net.fabricmc.api.EnvironmentInterface", "net.fabricmc.api.EnvironmentInterfaces" -> {
                        exec.match(FabricToNeo262RuleIds.ENTRYPOINT_ENVIRONMENT, file, line).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Fabric @EnvironmentInterface performs class-load-time interface stripping with no lossless NeoForge 26.2 equivalent.",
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
                    FabricToNeo262RuleIds.LOADER_FABRIC_LOADER,
                    line,
                    "Migrate FabricLoader environment check to FMLEnvironment.getDist().$checkMethod()",
                    before,
                    exprStr,
                )
            }

            // 4. Walk a snapshot deepest-lambda-first (preserving pre-order within the same lambda
            // nesting level so chained calls like FabricLoader.getInstance().isModLoaded(...) still
            // visit outer before inner, while nested API calls inside event lambdas migrate before
            // the enclosing event registration wraps the lambda).
            fun lambdaDepth(node: com.github.javaparser.ast.Node): Int {
                var depth = 0
                var cur = node.parentNode.orElse(null)
                while (cur != null) {
                    if (cur is LambdaExpr) depth++
                    cur = cur.parentNode.orElse(null)
                }
                return depth
            }
            for (call in cu.findAll(MethodCallExpr::class.java).sortedByDescending(::lambdaDepth)) {
                if (!call.findCompilationUnit().isPresent) continue
                val line = call.begin.map { it.line }.orElse(1)
                val scope = call.scope.orElse(null)
                fun canUseBridge(rule: String) = checkBridgeRoot(call, resolver, bridgePkg, file, exec, rule)

                if (scope != null && call.nameAsString == "createArrayBacked" &&
                    resolver.resolveStaticTypeExpr(scope) == EVENT_FACTORY
                ) {
                    val variable = call.parentNode.orElse(null) as? VariableDeclarator
                    val field = variable?.parentNode?.orElse(null) as? FieldDeclaration
                    val owner = field?.parentNode?.orElse(null) as? ClassOrInterfaceDeclaration
                    val type = variable?.type as? ClassOrInterfaceType
                    val parameter = type?.typeArguments?.orElse(null)?.singleOrNull()
                    val literal = call.arguments.firstOrNull() as? ClassExpr
                    val factory = call.arguments.getOrNull(1) as? LambdaExpr
                    val callback = owner?.let { resolver.typeDeclFqn(it) }
                    if (variable == null || field == null || owner == null || !owner.isInterface ||
                        !owner.isTopLevelType || owner.extendedTypes.isNotEmpty() || owner.typeParameters.isNotEmpty() ||
                        field.variables.size != 1 || type == null || resolver.resolveTypeFqn(type) != EVENT ||
                        parameter == null || resolver.resolveTypeFqn(parameter) != callback ||
                        literal == null || resolver.resolveTypeFqn(literal.type) != callback ||
                        call.arguments.size != 2 || call.typeArguments.isPresent || factory == null ||
                        factory.parameters.size != 1 || factory.expressionBody.orElse(null) !is LambdaExpr ||
                        EVENT_FACTORY in allTypes || EVENT in allTypes ||
                        !usesOnlyDefaultPhase(parsed.values, allTypes, resolver.typeDeclFqn(owner), variable.nameAsString)
                    ) {
                        exec.match(FabricToNeo262RuleIds.API_ARRAY_EVENT, file, line).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Expected Event<Self> on a standalone callback interface, a matching class literal, " +
                                "a listener-array lambda and only direct default-phase register/invoker uses.",
                        )
                        continue
                    }
                    val before = variable.toString()
                    if (!canUseBridge(FabricToNeo262RuleIds.API_ARRAY_EVENT)) continue
                    val bridge = "$bridgePkg.ModporterArrayEvent"
                    type.replace(parseType("$bridge<$parameter>"))
                    val creation = ObjectCreationExpr().setType(parseType("$bridge<$parameter>"))
                    call.arguments.forEach { creation.addArgument(it.clone()) }
                    call.replace(creation)
                    state.needsArrayEvent = true
                    removableFabricImports.addAll(listOf(EVENT, EVENT_FACTORY))
                    recordEdit(FabricToNeo262RuleIds.API_ARRAY_EVENT, line,
                        "Keep the callback's own ordered dispatch and cancellation logic", before, variable.toString())
                    continue
                }

                // 4a. FabricLoader.getInstance().<method>(...)
                if (scope is MethodCallExpr && isFabricLoaderGetInstance(scope, resolver)) {
                    val before = call.toString()
                    when (call.nameAsString) {
                        "isModLoaded" -> if (call.arguments.size == 1) {
                            val arg = call.getArgument(0).toString()
                            if (isInsideMixinConfigPlugin(call, resolver)) {
                                val after = "(FMLLoader.getCurrent().getLoadingModList().getModFileById($arg) != null)"
                                call.replace(parseExpr(after))
                                neededImports.add("net.neoforged.fml.loading.FMLLoader")
                                removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                                recordEdit(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.isModLoaded (in IMixinConfigPlugin) -> FMLLoader.getCurrent().getLoadingModList().getModFileById != null", before, after)
                            } else {
                                val after = "ModList.get().isLoaded($arg)"
                                call.replace(parseExpr(after))
                                neededImports.add("net.neoforged.fml.ModList")
                                removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                                recordEdit(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.isModLoaded -> ModList.get().isLoaded", before, after)
                            }
                            continue
                        }
                        "getConfigDir" -> if (call.arguments.isEmpty()) {
                            val after = "FMLPaths.CONFIGDIR.get()"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.loading.FMLPaths")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getConfigDir -> FMLPaths.CONFIGDIR.get()", before, after)
                            continue
                        }
                        "getGameDir" -> if (call.arguments.isEmpty()) {
                            val after = "FMLPaths.GAMEDIR.get()"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.loading.FMLPaths")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getGameDir -> FMLPaths.GAMEDIR.get()", before, after)
                            continue
                        }
                        "isDevelopmentEnvironment" -> if (call.arguments.isEmpty()) {
                            val after = "(!FMLLoader.getCurrent().isProduction())"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.loading.FMLLoader")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.isDevelopmentEnvironment -> !FMLLoader.getCurrent().isProduction()", before, after)
                            continue
                        }
                        "getEnvironmentType" -> if (call.arguments.isEmpty()) {
                            val after = "FMLEnvironment.getDist()"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.loading.FMLEnvironment")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getEnvironmentType -> FMLEnvironment.getDist()", before, after)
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
                                recordEdit(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getModContainer(id).isPresent() -> ModList.get().isLoaded(id)", parent.toString(), after)
                                continue
                            }
                            // Only allow if parent doesn't require Fabric ModMetadata-only APIs; map getModContainer -> ModList.get().getModContainerById
                            val after = "ModList.get().getModContainerById($arg)"
                            call.replace(parseExpr(after))
                            neededImports.add("net.neoforged.fml.ModList")
                            removableFabricImports.add("net.fabricmc.loader.api.FabricLoader")
                            recordEdit(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, line, "FabricLoader.getModContainer -> ModList.get().getModContainerById", before, after)
                            continue
                        }
                        "getObjectShare", "getEntrypoints", "getEntrypointContainers", "invokeEntrypoints", "getMappingResolver", "getLaunchArguments" -> {
                            exec.match(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, file, line).refuse(
                                RefusalCategory.UNSUPPORTED_LOADER_API,
                                "FabricLoader.${call.nameAsString}() has no lossless NeoForge 26.2 equivalent.",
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
                            resolver = resolver,
                            parsed = parsed,
                            bridgePkg = bridgePkg,
                            state = state,
                            modifiedFiles = modifiedFiles,
                            parseExpr = ::parseExpr,
                            neededImports = neededImports,
                            removableFabricImports = removableFabricImports,
                            recordEdit = ::recordEdit,
                        )
                        if (handled) continue
                    }
                }

                // 4c. CreativeModeTabEvents.modifyOutputEvent(tabKey).register(cb) (26.2)
                //     and ItemGroupEvents.modifyEntriesEvent(tabKey).register(cb) (legacy compat)
                if (call.nameAsString == "register" && call.arguments.size == 1 && scope is MethodCallExpr &&
                    (scope.nameAsString == "modifyOutputEvent" || scope.nameAsString == "modifyEntriesEvent") && scope.arguments.size == 1
                ) {
                    val igOwner = scope.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                    if (igOwner == "net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents" ||
                        igOwner == "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents"
                    ) {
                        val tabKeyExpr = scope.getArgument(0)
                        val cb = call.getArgument(0)
                        if (cb is LambdaExpr && cb.parameters.size == 1) {
                            val before = call.toString()
                            val paramName = cb.parameters[0].nameAsString
                            val bodyNode = cb.body.clone()
                            val rewriteErr = rewriteFabricItemGroupEntries(bodyNode, paramName, ::parseExpr)
                            if (rewriteErr != null) {
                                exec.match(FabricToNeo262RuleIds.API_CREATIVE_TABS, file, line).refuse(
                                    RefusalCategory.NON_LOSSLESS_FEATURE,
                                    rewriteErr,
                                )
                            } else {
                                val bodyStr = when (bodyNode) {
                                    is BlockStmt -> bodyNode.toString()
                                    is ExpressionStmt -> bodyNode.expression.toString()
                                    else -> "{ $bodyNode }"
                                }
                                if (!canUseBridge(FabricToNeo262RuleIds.API_CREATIVE_TABS)) continue
                                val after = "$bridgePkg.ModporterNeoForgeRuntime.modifyCreativeTab($tabKeyExpr, ($paramName) -> $bodyStr)"
                                call.replace(parseExpr(after))
                                state.needsRuntimeBridge = true
                                state.needsCreativeTabBridge = true
                                removableFabricImports.add("net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents")
                                removableFabricImports.add("net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTabOutput")
                                removableFabricImports.add("net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents")
                                removableFabricImports.add("net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries")
                                recordEdit(
                                    FabricToNeo262RuleIds.API_CREATIVE_TABS,
                                    line,
                                    "Migrate ${igOwner.substringAfterLast('.')}.${scope.nameAsString} to BuildCreativeModeTabContentsEvent bridge",
                                    before,
                                    after,
                                )
                            }
                            continue
                        } else {
                            exec.match(FabricToNeo262RuleIds.API_CREATIVE_TABS, file, line).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "${igOwner.substringAfterLast('.')}.${scope.nameAsString} requires a 1-parameter lambda to safely rewrite creative tab output operations.",
                            )
                            continue
                        }
                    }
                }

                // 4d. FabricCreativeModeTab.builder() / FabricItemGroup.builder() -> CreativeModeTab.builder()
                if (call.nameAsString == "builder" && call.arguments.isEmpty() && scope != null) {
                    val ownerFqn = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (ownerFqn == "net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab" ||
                        ownerFqn == "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup"
                    ) {
                        val before = call.toString()
                        val after = "CreativeModeTab.builder()"
                        call.replace(parseExpr(after))
                        neededImports.add("net.minecraft.world.item.CreativeModeTab")
                        removableFabricImports.add(ownerFqn)
                        recordEdit(FabricToNeo262RuleIds.API_CREATIVE_TABS, line, "${ownerFqn.substringAfterLast('.')}.builder() -> CreativeModeTab.builder()", before, after)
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
                        if (!canUseBridge(FabricToNeo262RuleIds.API_KEY_MAPPINGS)) continue
                        val after = "$bridgePkg.ModporterNeoForgeClientRuntime.registerKeyMapping($arg)"
                        call.replace(parseExpr(after))
                        state.needsClientRuntimeBridge = true
                        state.needsClientKeyMappingBridge = true
                        state.needsClientBootstrap = true
                        removableFabricImports.add(ownerFqn)
                        recordEdit(FabricToNeo262RuleIds.API_KEY_MAPPINGS, line, "Migrate Fabric KeyMappingHelper to RegisterKeyMappingsEvent bridge", before, after)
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
                            exec.match(FabricToNeo262RuleIds.API_RESOURCE_RELOAD, file, line).refuse(
                                RefusalCategory.AMBIGUOUS_TARGET,
                                "Cannot statically determine PackType (SERVER_DATA vs CLIENT_RESOURCES) in $call",
                            )
                            continue
                        }
                        if ((call.nameAsString == "registerReloadListener" || call.nameAsString == "registerReloader") && call.arguments.size == 2) {
                            val idArg = call.getArgument(0)
                            val listenerArg = call.getArgument(1)
                            if (!FabricToNeo262AstResolver.isEvaluationOrderPure(idArg)) {
                                exec.match(FabricToNeo262RuleIds.API_RESOURCE_RELOAD, file, line).refuse(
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
                                if (!canUseBridge(FabricToNeo262RuleIds.API_RESOURCE_RELOAD)) continue
                                val after = "$bridgePkg.ModporterNeoForgeClientRuntime.registerClientReloadListener($idArg, $listenerArg)"
                                call.replace(parseExpr(after))
                                state.needsClientRuntimeBridge = true
                                state.needsClientReloadBridge = true
                                state.needsClientBootstrap = true
                            }
                            removableFabricImports.add(helperOwner)
                            recordEdit(FabricToNeo262RuleIds.API_RESOURCE_RELOAD, line, "Migrate Fabric ResourceLoader to NeoForge reload listener event", before, call.toString())
                            continue
                        } else {
                            exec.match(FabricToNeo262RuleIds.API_RESOURCE_RELOAD, file, line).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "Legacy ResourceManagerHelper.registerReloadListener(IdentifiableResourceReloadListener) requires explicit Identifier argument (use 26.2 ResourceLoader.registerReloader(id, listener)).",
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
                                exec.match(FabricToNeo262RuleIds.API_NETWORKING, file, line).refuse(
                                    RefusalCategory.UNSUPPORTED_LOADER_API,
                                    "PayloadTypeRegistry.${scope.nameAsString}() channel phase has no automatic bridge in this pack.",
                                )
                                continue
                            }
                        }
                        if (!canUseBridge(FabricToNeo262RuleIds.API_NETWORKING)) continue
                        val after = "$bridgePkg.ModporterNeoForgeNetwork.$bridgeMethod($typeArg, $codecArg)"
                        call.replace(parseExpr(after))
                        state.needsNetworkBridge = true
                        removableFabricImports.add(regOwner)
                        recordEdit(FabricToNeo262RuleIds.API_NETWORKING, line, "Migrate PayloadTypeRegistry.${scope.nameAsString}().register to RegisterPayloadHandlersEvent bridge", before, after)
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
                                recordEdit(FabricToNeo262RuleIds.API_NETWORKING, line, "ServerPlayNetworking.send -> PacketDistributor.sendToPlayer", before, after)
                                continue
                            }
                            "canSend" -> if (call.arguments.size == 2) {
                                val playerArg = call.getArgument(0)
                                val typeArg = call.getArgument(1)
                                val after = "($playerArg.connection.hasChannel($typeArg))"
                                call.replace(parseExpr(after))
                                removableFabricImports.add(netOwner)
                                recordEdit(FabricToNeo262RuleIds.API_NETWORKING, line, "ServerPlayNetworking.canSend -> player.connection.hasChannel", before, after)
                                continue
                            }
                            "registerGlobalReceiver" -> if (call.arguments.size == 2) {
                                val typeArg = call.getArgument(0)
                                val cb = call.getArgument(1)
                                val adapted = adaptPlayNetworkingReceiver(cb, isClient = false, parseExpr = ::parseExpr)
                                if (adapted == null) {
                                    exec.match(FabricToNeo262RuleIds.API_NETWORKING, file, line).refuse(
                                        RefusalCategory.NON_LOSSLESS_FEATURE,
                                        "ServerPlayNetworking.registerGlobalReceiver callback must be a 2-parameter lambda to map Fabric Context cleanly to IPayloadContext.",
                                    )
                                } else {
                                    if (!canUseBridge(FabricToNeo262RuleIds.API_NETWORKING)) continue
                                    val after = "$bridgePkg.ModporterNeoForgeNetwork.registerServerReceiver($typeArg, $adapted)"
                                    call.replace(parseExpr(after))
                                    state.needsNetworkBridge = true
                                    removableFabricImports.add(netOwner)
                                    recordEdit(FabricToNeo262RuleIds.API_NETWORKING, line, "Migrate ServerPlayNetworking.registerGlobalReceiver to NeoForge IPayloadHandler bridge", before, after)
                                }
                                continue
                            }
                            else -> {
                                exec.match(FabricToNeo262RuleIds.API_NETWORKING, file, line).refuse(
                                    RefusalCategory.UNSUPPORTED_LOADER_API,
                                    "ServerPlayNetworking.${call.nameAsString}() has no automatic NeoForge 26.2 mapping.",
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
                                recordEdit(FabricToNeo262RuleIds.API_NETWORKING, line, "ClientPlayNetworking.send -> ClientPacketDistributor.sendToServer", before, after)
                                continue
                            }
                            "canSend" -> if (call.arguments.size == 1) {
                                val typeArg = call.getArgument(0)
                                if (!FabricToNeo262AstResolver.isEvaluationOrderPure(typeArg)) {
                                    exec.match(FabricToNeo262RuleIds.API_NETWORKING, file, line).refuse(
                                        RefusalCategory.EVALUATION_ORDER_UNSAFE,
                                        "ClientPlayNetworking.canSend argument '$typeArg' is not evaluation-order pure.",
                                    )
                                    continue
                                }
                                val after = "(Minecraft.getInstance().getConnection() != null && Minecraft.getInstance().getConnection().hasChannel($typeArg))"
                                call.replace(parseExpr(after))
                                neededImports.add("net.minecraft.client.Minecraft")
                                removableFabricImports.add(netOwner)
                                recordEdit(FabricToNeo262RuleIds.API_NETWORKING, line, "ClientPlayNetworking.canSend -> connection.hasChannel", before, after)
                                continue
                            }
                            "registerGlobalReceiver" -> if (call.arguments.size == 2) {
                                val typeArg = call.getArgument(0)
                                val cb = call.getArgument(1)
                                val adapted = adaptPlayNetworkingReceiver(cb, isClient = true, parseExpr = ::parseExpr)
                                if (adapted == null) {
                                    exec.match(FabricToNeo262RuleIds.API_NETWORKING, file, line).refuse(
                                        RefusalCategory.NON_LOSSLESS_FEATURE,
                                        "ClientPlayNetworking.registerGlobalReceiver callback must be a 2-parameter lambda to map Fabric Context cleanly to IPayloadContext.",
                                    )
                                } else {
                                    if (!canUseBridge(FabricToNeo262RuleIds.API_NETWORKING)) continue
                                    val after = "$bridgePkg.ModporterNeoForgeNetwork.registerClientReceiver($typeArg, $adapted)"
                                    call.replace(parseExpr(after))
                                    state.needsNetworkBridge = true
                                    removableFabricImports.add(netOwner)
                                    recordEdit(FabricToNeo262RuleIds.API_NETWORKING, line, "Migrate ClientPlayNetworking.registerGlobalReceiver to NeoForge IPayloadHandler bridge", before, after)
                                }
                                continue
                            }
                            else -> {
                                exec.match(FabricToNeo262RuleIds.API_NETWORKING, file, line).refuse(
                                    RefusalCategory.UNSUPPORTED_LOADER_API,
                                    "ClientPlayNetworking.${call.nameAsString}() has no automatic NeoForge 26.2 mapping.",
                                )
                                continue
                            }
                        }
                    }
                }

                // 4i. Registry.register(BuiltInRegistries.<X>, id, value) -> ModporterNeoForgeRegistry.register(...) / registerDeferred(...)
                if (scope != null && (call.nameAsString == "register" || call.nameAsString == "registerForHolder")) {
                    val regOwner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (regOwner == "net.minecraft.core.Registry") {
                        if (call.nameAsString == "register" && (call.arguments.size != 3 ||
                                builtInRegistryFieldName(call.getArgument(0), resolver) == null)) {
                            exec.match(FabricToNeo262RuleIds.API_REGISTRY, file, line).refuse(
                                RefusalCategory.AMBIGUOUS_TARGET, "Cannot prove built-in Registry.register binding: $call",
                            )
                            continue
                        }
                        if (call.nameAsString == "registerForHolder") {
                            exec.match(FabricToNeo262RuleIds.API_REGISTRY, file, line).refuse(
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "Registry.registerForHolder(...) returns a bound Holder.Reference immediately on Fabric; on NeoForge registries remain frozen until RegisterEvent.",
                            )
                            continue
                        }
                        if (call.arguments.size == 3) {
                            val firstArg = call.getArgument(0)
                            val builtInField = builtInRegistryFieldName(firstArg, resolver)
                            if (builtInField != null) {
                                if (!canUseBridge(FabricToNeo262RuleIds.API_REGISTRY)) continue
                                val idArg = call.getArgument(1)
                                val valArg = call.getArgument(2)
                                val before = call.toString()
                                if (builtInField !in INTRUSIVE_BUILT_IN_REGISTRIES) {
                                    val after = "$bridgePkg.ModporterNeoForgeRegistry.register($firstArg, $idArg, $valArg)"
                                    call.replace(parseExpr(after))
                                    state.needsRegistryBridge = true
                                    recordEdit(
                                        FabricToNeo262RuleIds.API_REGISTRY,
                                        line,
                                        "Defer Registry.register(BuiltInRegistries.$builtInField) into NeoForge RegisterEvent bridge",
                                        before,
                                        after,
                                    )
                                    continue
                                }

                                // Intrusive-holder registries (ITEM, BLOCK, FLUID, ENTITY_TYPE, GAME_EVENT) are frozen on
                                // NeoForge 26.2 during mod construction, so value construction MUST be deferred into RegisterEvent.
                                val parent = call.parentNode.orElse(null)
                                val factory = itemFactory(call, resolver, allTypes, file, exec)
                                val field = (parent as? VariableDeclarator)?.nameAsString
                                if (factory == null || (parent is ExpressionStmt && !isFinalInitializerStatement(parent, meta))) {
                                    exec.match(FabricToNeo262RuleIds.API_REGISTRY, file, line).refuse(
                                        RefusalCategory.EVALUATION_ORDER_UNSAFE,
                                        "Cannot prove a capture-free deferred constructor and registration order for " +
                                            "${field ?: "statement"} in BuiltInRegistries.$builtInField.",
                                    )
                                    continue
                                }
                                if (parent is ExpressionStmt) {
                                    val after = "$bridgePkg.ModporterNeoForgeRegistry.registerDeferred($firstArg, $idArg, $factory, null)"
                                    call.replace(parseExpr(after))
                                    state.needsRegistryBridge = true
                                    recordEdit(
                                        FabricToNeo262RuleIds.API_REGISTRY,
                                        line,
                                        "Defer intrusive Registry.register(BuiltInRegistries.$builtInField) statement into RegisterEvent supplier",
                                        before,
                                        after,
                                    )
                                    continue
                                }

                                val varDecl = parent as? VariableDeclarator
                                val fieldDecl = varDecl?.parentNode?.orElse(null) as? FieldDeclaration
                                val enclosing = fieldDecl?.parentNode?.orElse(null) as? ClassOrInterfaceDeclaration
                                if (varDecl != null && fieldDecl != null && enclosing != null &&
                                    fieldDecl.isStatic && fieldDecl.isFinal && fieldDecl.variables.size == 1 &&
                                    enclosing.isTopLevelType && !enclosing.isInterface && resolver.typeDeclFqn(enclosing) in mainOwners &&
                                    resolver.resolveTypeFqn(varDecl.type) == ITEM && varDecl.nameAsString != "_mpRegVal"
                                ) {
                                    val fieldName = varDecl.nameAsString
                                    if (hasUnprovenRead(parsed, cu, fieldName, resolver)) {
                                        exec.match(FabricToNeo262RuleIds.API_REGISTRY, file, line).refuse(
                                            RefusalCategory.EVALUATION_ORDER_UNSAFE,
                                            "Static field '$fieldName' initialized by Registry.register(BuiltInRegistries.$builtInField, ...) is read eagerly during mod construction before NeoForge RegisterEvent unfreezes the registry.",
                                        )
                                        continue
                                    }
                                    fieldDecl.modifiers.removeIf { it.keyword == Modifier.Keyword.FINAL }
                                    val paramDecl = if (varDecl.type.isVarType) "_mpRegVal" else "${varDecl.type} _mpRegVal"
                                    val deferredStmt = "$bridgePkg.ModporterNeoForgeRegistry.registerDeferred($firstArg, $idArg, $factory, ($paramDecl) -> $fieldName = _mpRegVal);"
                                    varDecl.removeInitializer()
                                    val initBlock = BlockStmt(NodeList(parseStmt(deferredStmt)))
                                    val staticInit = InitializerDeclaration(true, initBlock)
                                    val insertIdx = enclosing.members.indexOf(fieldDecl)
                                    if (insertIdx >= 0) {
                                        enclosing.members.add(insertIdx + 1, staticInit)
                                    } else {
                                        enclosing.members.add(staticInit)
                                    }
                                    state.needsRegistryBridge = true
                                    recordEdit(
                                        FabricToNeo262RuleIds.API_REGISTRY,
                                        line,
                                        "Defer intrusive static field '$fieldName' (BuiltInRegistries.$builtInField) into RegisterEvent supplier + assigner",
                                        before,
                                        deferredStmt,
                                    )
                                    continue
                                }

                                exec.match(FabricToNeo262RuleIds.API_REGISTRY, file, line).refuse(
                                    RefusalCategory.EVALUATION_ORDER_UNSAFE,
                                    "Registry.register(BuiltInRegistries.$builtInField, ...) constructs an intrusive-holder object while NeoForge registries are frozen and cannot be deferred at this expression site.",
                                )
                                continue
                            }
                        }
                    }
                }
                // 4j. Entity rendering, model layers, entity attributes, spawn placements & biome spawns
                if (scope != null) {
                    val entOwner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    when {
                        entOwner == "net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry" &&
                            call.nameAsString == "register" && call.arguments.size == 2 -> {
                            val before = call.toString()
                            if (!canUseBridge(FabricToNeo262RuleIds.API_ENTITIES)) continue
                            val after = "$bridgePkg.ModporterNeoForgeClientRuntime.registerEntityRenderer(() -> ${call.getArgument(0)}, ${call.getArgument(1)})"
                            call.replace(parseExpr(after))
                            state.needsClientRuntimeBridge = true
                            state.needsClientEntityRendererBridge = true
                            state.needsClientBootstrap = true
                            removableFabricImports.add(entOwner)
                            recordEdit(FabricToNeo262RuleIds.API_ENTITIES, line, "EntityRendererRegistry.register -> EntityRenderersEvent.RegisterRenderers bridge", before, after)
                            continue
                        }
                        entOwner == "net.fabricmc.fabric.api.client.rendering.v1.ModelLayerRegistry" &&
                            call.nameAsString == "registerModelLayer" && call.arguments.size == 2 -> {
                            val before = call.toString()
                            if (!canUseBridge(FabricToNeo262RuleIds.API_ENTITIES)) continue
                            val after = "$bridgePkg.ModporterNeoForgeClientRuntime.registerModelLayer(${call.getArgument(0)}, ${call.getArgument(1)})"
                            call.replace(parseExpr(after))
                            state.needsClientRuntimeBridge = true
                            state.needsClientModelLayerBridge = true
                            state.needsClientBootstrap = true
                            removableFabricImports.add(entOwner)
                            recordEdit(FabricToNeo262RuleIds.API_ENTITIES, line, "ModelLayerRegistry.registerModelLayer -> EntityRenderersEvent.RegisterLayerDefinitions bridge", before, after)
                            continue
                        }
                        entOwner == "net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry" &&
                            call.nameAsString == "register" && call.arguments.size == 2 -> {
                            val before = call.toString()
                            if (!canUseBridge(FabricToNeo262RuleIds.API_ENTITIES)) continue
                            val after = "$bridgePkg.ModporterNeoForgeRuntime.registerEntityAttributes(() -> ${call.getArgument(0)}, () -> ${call.getArgument(1)})"
                            call.replace(parseExpr(after))
                            state.needsRuntimeBridge = true
                            state.needsEntityAttributesBridge = true
                            removableFabricImports.add(entOwner)
                            recordEdit(FabricToNeo262RuleIds.API_ENTITIES, line, "FabricDefaultAttributeRegistry.register -> EntityAttributeCreationEvent bridge", before, after)
                            continue
                        }
                        entOwner == "net.minecraft.world.entity.SpawnPlacements" &&
                            call.nameAsString == "register" && call.arguments.size == 4 -> {
                            val before = call.toString()
                            if (!canUseBridge(FabricToNeo262RuleIds.API_ENTITIES)) continue
                            val after = "$bridgePkg.ModporterNeoForgeRuntime.registerSpawnPlacement(() -> ${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)})"
                            call.replace(parseExpr(after))
                            state.needsRuntimeBridge = true
                            state.needsSpawnPlacementsBridge = true
                            recordEdit(FabricToNeo262RuleIds.API_ENTITIES, line, "SpawnPlacements.register -> RegisterSpawnPlacementsEvent bridge", before, after)
                            continue
                        }
                        entOwner == "net.fabricmc.fabric.api.biome.v1.BiomeModifications" &&
                            call.nameAsString == "addSpawn" && call.arguments.size == 6 -> {
                            val selectorPred = translateBiomeSelector(call.getArgument(0), resolver)
                            if (!FabricToNeo262AstResolver.isEvaluationOrderPure(call.getArgument(2))) {
                                exec.match(FabricToNeo262RuleIds.API_BIOME_MODIFICATIONS, file, line).refuse(
                                    RefusalCategory.EVALUATION_ORDER_UNSAFE, "Entity supplier would defer an effectful expression.",
                                )
                                continue
                            }
                            if (selectorPred == null) {
                                exec.match(FabricToNeo262RuleIds.API_BIOME_MODIFICATIONS, file, line).refuse(
                                    RefusalCategory.UNSUPPORTED_LOADER_API,
                                    "BiomeModifications.addSpawn selector '${call.getArgument(0)}' has no supported NeoForge 26.2 BiomeModifier predicate translation.",
                                )
                            } else {
                                val before = call.toString()
                                if (!canUseBridge(FabricToNeo262RuleIds.API_BIOME_MODIFICATIONS)) continue
                                val after = "$bridgePkg.ModporterNeoForgeRuntime.addBiomeSpawn($selectorPred, ${call.getArgument(1)}, () -> ${call.getArgument(2)}, ${call.getArgument(3)}, ${call.getArgument(4)}, ${call.getArgument(5)})"
                                call.replace(parseExpr(after))
                                state.needsRuntimeBridge = true
                                state.needsBiomeModifierBridge = true
                                removableFabricImports.add(entOwner)
                                removableFabricImports.add("net.fabricmc.fabric.api.biome.v1.BiomeSelectors")
                                recordEdit(FabricToNeo262RuleIds.API_BIOME_MODIFICATIONS, line, "BiomeModifications.addSpawn -> NeoForge RuntimeBiomeModifier bridge", before, after)
                            }
                            continue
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
                recordEdit(FabricToNeo262RuleIds.LOADER_ENV_TYPE, line, "EnvType.${fa.nameAsString} -> $mapped", before, mapped)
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
                    recordEdit(FabricToNeo262RuleIds.LOADER_ENV_TYPE, line, "EnvType -> Dist", before, "Dist")
                } else if (fqn == "net.fabricmc.loader.api.ModContainer") {
                    val line = t.begin.map { it.line }.orElse(1)
                    val before = t.asString()
                    t.replace(parseType("ModContainer"))
                    neededImports.add("net.neoforged.fml.ModContainer")
                    removableFabricImports.add("net.fabricmc.loader.api.ModContainer")
                    recordEdit(FabricToNeo262RuleIds.LOADER_FABRIC_LOADER, line, "Fabric ModContainer -> NeoForge ModContainer", before, "ModContainer")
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
                val obscuresBridge = simple == bridgePkg.substringBefore('.') &&
                    (cu.findAll(FieldAccessExpr::class.java).any { resolver.extractQualifiedNameChain(it) == bridgePkg } ||
                        cu.findAll(ClassOrInterfaceType::class.java).any { resolver.extractTypeNameChain(it) == bridgePkg })
                val collides = obscuresBridge ||
                    cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == simple && it.nameAsString != impFqn } ||
                    cu.types.any { it.nameAsString == simple }
                if (collides || cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any {
                        it.nameAsString == simple
                    } || allTypes.containsKey("${resolver.pkgName}.$simple") ||
                    cu.findAll(VariableDeclarator::class.java).any { it.nameAsString == simple } ||
                    cu.findAll(Parameter::class.java).any { it.nameAsString == simple }) {
                    exec.match(FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE, file, 1).refuse(
                        RefusalCategory.SHADOWED_OWNER, "Generated target $impFqn is shadowed.",
                    )
                } else if (!alreadyImported) {
                    cu.addImport(impFqn)
                    mutated = true
                }
            }

            if (mutated) {
                modifiedFiles.add(file)
            }
        }

        if (write) {
            for (f in modifiedFiles) {
                val cu = parsed[f] ?: continue
                f.writeText(cu.toString())
            }
        }

        val base = PassResult(name, changes, registeredRuleIds = registeredRuleIds)
        return exec.recordIn(base)
    }

    /** In a qualified expression Java may bind the first name to a value or type.
     * Check the original, still attached call before replacing it or moving its initializer. */
    private fun checkBridgeRoot(
        site: MethodCallExpr,
        resolver: FabricToNeo262AstResolver,
        bridgePkg: String,
        file: Path,
        exec: RuleExecution,
        rule: String,
        introduced: String? = null,
    ): Boolean {
        val root = bridgePkg.substringBefore('.')
        val shadowed = root == introduced || resolver.hasDeclaredVariable(site, root) ||
            resolver.resolveUnqualifiedType(root, site) != null || root in resolver.staticImports ||
            resolver.staticWildcardOwners.isNotEmpty() ||
            resolver.wildcardPackages.any { !sdk.hasTargetSdk() || sdk.targetHasClass("$it.$root") } ||
            generateSequence<Node>(site) { it.parentNode.orElse(null) }.any { scope ->
                when (scope) {
                    is VariableDeclarator -> scope.nameAsString == root
                    // Flow-sensitive patterns may still be in scope after a guard returns.
                    is BlockStmt -> scope.findAll(TypePatternExpr::class.java).any { it.nameAsString == root }
                    // Unattributed inherited members can also obscure a package name.
                    is ClassOrInterfaceDeclaration -> scope.extendedTypes.isNotEmpty() ||
                        scope.implementedTypes.any { resolver.resolveTypeFqn(it) !in ENTRYPOINT_INTERFACES.keys }
                    is ObjectCreationExpr -> scope.anonymousClassBody.isPresent
                    else -> false
                }
            }
        if (!shadowed) return true
        exec.match(rule, file, site.begin.map { it.line }.orElse(1)).refuse(
            RefusalCategory.SHADOWED_OWNER, "Cannot prove that the generated bridge root names a package here.",
        )
        return false
    }

    private fun usesOnlyDefaultPhase(
        units: Collection<CompilationUnit>,
        types: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        owner: String,
        field: String,
    ): Boolean {
        for (unit in units) {
            val resolver = FabricToNeo262AstResolver(unit, types, false)
            if (unit.imports.any { it.isStatic &&
                    (it.nameAsString.substringAfterLast('.') == field || it.isAsterisk && it.nameAsString == owner)
                }) return false
            if (unit.findAll(NameExpr::class.java).any { it.nameAsString == field }) return false
            for (access in unit.findAll(FieldAccessExpr::class.java)) {
                if (access.nameAsString != field) continue
                val target = resolver.resolveStaticTypeExpr(access.scope) ?: return false
                if (target != owner) {
                    // Only a declaration on the qualifier itself proves a distinct field.
                    // An inherited field can still be the callback through any number of supertypes.
                    val qualifier = types[target] ?: return false
                    if (qualifier.fields.none { it.variables.any { v -> v.nameAsString == field } }) return false
                    continue
                }
                val method = access.parentNode.orElse(null) as? MethodCallExpr ?: return false
                if (method.scope.orElse(null) !== access) return false
                if (method.nameAsString == "register" && method.arguments.size == 1) continue
                if (method.nameAsString == "invoker" && method.arguments.isEmpty()) continue
                return false
            }
        }
        return true
    }

    private fun migrateStaticEventRegister(
        call: MethodCallExpr,
        ownerFqn: String,
        eventField: String,
        callback: Expression,
        file: Path,
        line: Int,
        exec: RuleExecution,
        resolver: FabricToNeo262AstResolver,
        parsed: Map<Path, CompilationUnit>,
        bridgePkg: String,
        state: FabricToNeo262SdkContext.ProjectState,
        modifiedFiles: MutableSet<Path>,
        parseExpr: (String) -> Expression,
        neededImports: MutableSet<String>,
        removableFabricImports: MutableSet<String>,
        recordEdit: (String, Int, String, String, String, Confidence) -> Unit,
    ): Boolean {
        val before = call.toString()
        val reserved = setOf("_mpEv", "_mpCallback", "_mpArg0", "_mpArg1", "_mpReplaced")
        if (reserved.any { resolver.hasDeclaredVariable(call, it) } ||
            callback.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier in reserved }) {
            exec.match(FabricToNeo262RuleIds.ENTRYPOINT_INTERFACE, file, line).refuse(
                RefusalCategory.SHADOWED_OWNER, "Event adaptation would capture a source identifier.",
            )
            return true
        }

        // Preserve Java's registration-time method-reference conversion. In particular,
        // factory()::method evaluates factory once and throws on a null receiver here.
        fun listener(rule: String, event: String, body: String, signature: String): String? {
            val registration = "NeoForge.EVENT_BUS.addListener(($event _mpEv) -> $body)"
            if (callback !is MethodReferenceExpr) return registration
            if (!checkBridgeRoot(call, resolver, bridgePkg, file, exec, rule)) return null
            state.needsCallbackBinding = true
            return "$bridgePkg.ModporterCallback.<java.util.function.$signature>bind($callback, _mpCallback -> $registration)"
        }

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
                        "{ var $p = $argExtract; $body }"
                    }
                }
                callback is MethodReferenceExpr && callback.identifier != "new" -> {
                    "_mpCallback.accept($argExtract)"
                }
                else -> {
                    exec.match(ruleId, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Fabric event ${ownerFqn.substringAfterLast('.')}.$eventField requires an inline lambda or method reference for exact NeoForge event bridging.",
                    )
                    return true
                }
            }
            val type = if (argExtract == "Minecraft.getInstance()") "net.minecraft.client.Minecraft"
                else "net.minecraft.server.MinecraftServer"
            val after = listener(ruleId, evSimple, invocation, "Consumer<$type>") ?: return true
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
            val signature = when (ownerFqn) {
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents" -> "Consumer<net.minecraft.server.level.ServerLevel>"
                "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents" -> "Consumer<net.minecraft.client.multiplayer.ClientLevel>"
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents",
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents" ->
                    "BiConsumer<net.minecraft.server.MinecraftServer, net.minecraft.server.level.ServerLevel>"
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents" ->
                    "BiConsumer<net.minecraft.world.entity.Entity, net.minecraft.server.level.ServerLevel>"
                else -> null
            }
            val inner = when {
                callback is LambdaExpr && callback.parameters.size == expectedArity -> {
                    val names = callback.parameters.map { it.nameAsString }
                    val bindings = paramBindings(names)
                    val bodyStmts = when (val b = callback.body) {
                        is BlockStmt -> b.statements.joinToString(" ") { it.toString() }
                        else -> b.toString()
                    }
                    "{ $bindings $bodyStmts }"
                }
                callback is MethodReferenceExpr && callback.identifier != "new" && signature != null -> {
                    val names = (0 until expectedArity).map { "_mpArg$it" }
                    val bindings = paramBindings(names)
                    "{ $bindings _mpCallback.accept(${names.joinToString(", ")}); }"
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
            val after = listener(ruleId, evSimple, guarded, signature.orEmpty()) ?: return true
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
                "SERVER_STARTING" -> wrapSingleParam(FabricToNeo262RuleIds.API_SERVER_LIFECYCLE, "net.neoforged.neoforge.event.server.ServerStartingEvent", "_mpEv.getServer()", "ServerLifecycleEvents.SERVER_STARTING -> ServerStartingEvent")
                "SERVER_STARTED" -> wrapSingleParam(FabricToNeo262RuleIds.API_SERVER_LIFECYCLE, "net.neoforged.neoforge.event.server.ServerStartedEvent", "_mpEv.getServer()", "ServerLifecycleEvents.SERVER_STARTED -> ServerStartedEvent")
                "SERVER_STOPPING" -> wrapSingleParam(FabricToNeo262RuleIds.API_SERVER_LIFECYCLE, "net.neoforged.neoforge.event.server.ServerStoppingEvent", "_mpEv.getServer()", "ServerLifecycleEvents.SERVER_STOPPING -> ServerStoppingEvent")
                "SERVER_STOPPED" -> wrapSingleParam(FabricToNeo262RuleIds.API_SERVER_LIFECYCLE, "net.neoforged.neoforge.event.server.ServerStoppedEvent", "_mpEv.getServer()", "ServerLifecycleEvents.SERVER_STOPPED -> ServerStoppedEvent")
                else -> {
                    exec.match(FabricToNeo262RuleIds.API_SERVER_LIFECYCLE, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "ServerLifecycleEvents.$eventField has no lossless NeoForge 26.2 event mapping.",
                    )
                    true
                }
            }
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents" -> when (eventField) {
                "START_SERVER_TICK" -> wrapSingleParam(FabricToNeo262RuleIds.API_TICK_EVENTS, "net.neoforged.neoforge.event.tick.ServerTickEvent.Pre", "_mpEv.getServer()", "ServerTickEvents.START_SERVER_TICK -> ServerTickEvent.Pre")
                "END_SERVER_TICK" -> wrapSingleParam(FabricToNeo262RuleIds.API_TICK_EVENTS, "net.neoforged.neoforge.event.tick.ServerTickEvent.Post", "_mpEv.getServer()", "ServerTickEvents.END_SERVER_TICK -> ServerTickEvent.Post")
                "START_LEVEL_TICK", "START_WORLD_TICK" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.event.tick.LevelTickEvent.Pre",
                    1,
                    { (w) -> "net.minecraft.server.level.ServerLevel $w = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "ServerTickEvents.$eventField -> LevelTickEvent.Pre",
                )
                "END_LEVEL_TICK", "END_WORLD_TICK" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.event.tick.LevelTickEvent.Post",
                    1,
                    { (w) -> "net.minecraft.server.level.ServerLevel $w = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "ServerTickEvents.$eventField -> LevelTickEvent.Post",
                )
                else -> false
            }
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents" -> when (eventField) {
                "START_CLIENT_TICK" -> wrapSingleParam(
                    FabricToNeo262RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.client.event.ClientTickEvent.Pre",
                    "Minecraft.getInstance()",
                    "ClientTickEvents.START_CLIENT_TICK -> ClientTickEvent.Pre",
                    listOf("net.minecraft.client.Minecraft"),
                )
                "END_CLIENT_TICK" -> wrapSingleParam(
                    FabricToNeo262RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.client.event.ClientTickEvent.Post",
                    "Minecraft.getInstance()",
                    "ClientTickEvents.END_CLIENT_TICK -> ClientTickEvent.Post",
                    listOf("net.minecraft.client.Minecraft"),
                )
                "START_LEVEL_TICK", "START_WORLD_TICK" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.event.tick.LevelTickEvent.Pre",
                    1,
                    { (w) -> "net.minecraft.client.multiplayer.ClientLevel $w = (net.minecraft.client.multiplayer.ClientLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel",
                    "ClientTickEvents.$eventField -> LevelTickEvent.Pre",
                )
                "END_LEVEL_TICK", "END_WORLD_TICK" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_TICK_EVENTS,
                    "net.neoforged.neoforge.event.tick.LevelTickEvent.Post",
                    1,
                    { (w) -> "net.minecraft.client.multiplayer.ClientLevel $w = (net.minecraft.client.multiplayer.ClientLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel",
                    "ClientTickEvents.$eventField -> LevelTickEvent.Post",
                )
                else -> false
            }
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents" -> when (eventField) {
                "LOAD" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_WORLD_ENTITY_EVENTS,
                    "net.neoforged.neoforge.event.level.LevelEvent.Load",
                    2,
                    { (srv, lvl) -> "net.minecraft.server.level.ServerLevel $lvl = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel(); net.minecraft.server.MinecraftServer $srv = $lvl.getServer();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "${ownerFqn.substringAfterLast('.')}.LOAD -> LevelEvent.Load",
                )
                "UNLOAD" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_WORLD_ENTITY_EVENTS,
                    "net.neoforged.neoforge.event.level.LevelEvent.Unload",
                    2,
                    { (srv, lvl) -> "net.minecraft.server.level.ServerLevel $lvl = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel(); net.minecraft.server.MinecraftServer $srv = $lvl.getServer();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "${ownerFqn.substringAfterLast('.')}.UNLOAD -> LevelEvent.Unload",
                )
                else -> false
            }
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents" -> when (eventField) {
                "ENTITY_LOAD" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_WORLD_ENTITY_EVENTS,
                    "net.neoforged.neoforge.event.entity.EntityJoinLevelEvent",
                    2,
                    { (ent, lvl) -> "net.minecraft.world.entity.Entity $ent = _mpEv.getEntity(); net.minecraft.server.level.ServerLevel $lvl = (net.minecraft.server.level.ServerLevel) _mpEv.getLevel();" },
                    "_mpEv.getLevel() instanceof net.minecraft.server.level.ServerLevel",
                    "ServerEntityEvents.ENTITY_LOAD -> EntityJoinLevelEvent",
                )
                "ENTITY_UNLOAD" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_WORLD_ENTITY_EVENTS,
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
                    FabricToNeo262RuleIds.API_COMMANDS,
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
                    FabricToNeo262RuleIds.API_TOOLTIPS,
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
                    FabricToNeo262RuleIds.API_SCREEN_EVENTS,
                    "net.neoforged.neoforge.client.event.ScreenEvent.Init.Pre",
                    4,
                    { (client, screen, w, h) ->
                        "var $client = Minecraft.getInstance(); var $screen = _mpEv.getScreen(); int $w = $screen.width; int $h = $screen.height;"
                    },
                    desc = "ScreenEvents.BEFORE_INIT -> ScreenEvent.Init.Pre",
                    extraImports = listOf("net.minecraft.client.Minecraft"),
                )
                "AFTER_INIT" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_SCREEN_EVENTS,
                    "net.neoforged.neoforge.client.event.ScreenEvent.Init.Post",
                    4,
                    { (client, screen, w, h) ->
                        "var $client = Minecraft.getInstance(); var $screen = _mpEv.getScreen(); int $w = $screen.width; int $h = $screen.height;"
                    },
                    desc = "ScreenEvents.AFTER_INIT -> ScreenEvent.Init.Post",
                    extraImports = listOf("net.minecraft.client.Minecraft"),
                )
                else -> {
                    exec.match(FabricToNeo262RuleIds.API_SCREEN_EVENTS, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "ScreenEvents.$eventField has no automatic NeoForge 26.2 mapping.",
                    )
                    true
                }
            }
            "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents" -> when (eventField) {
                "DISCONNECT" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_CONNECTION_EVENTS,
                    "net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent",
                    2,
                    { (handler, srv) ->
                        "var $handler = ((net.minecraft.server.level.ServerPlayer) _mpEv.getEntity()).connection; var $srv = _mpEv.getEntity().level().getServer();"
                    },
                    "_mpEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer",
                    "ServerPlayConnectionEvents.DISCONNECT -> PlayerLoggedOutEvent",
                )
                else -> {
                    exec.match(FabricToNeo262RuleIds.API_CONNECTION_EVENTS, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "ServerPlayConnectionEvents.$eventField passes Fabric PacketSender which has no direct NeoForge event parameter.",
                    )
                    true
                }
            }
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents" -> when (eventField) {
                "DISCONNECT" -> wrapLambdaOnly(
                    FabricToNeo262RuleIds.API_CONNECTION_EVENTS,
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
                        exec.match(FabricToNeo262RuleIds.API_INTERACT_EVENTS, file, line).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "PlayerBlockBreakEvents.BEFORE requires an inline 5-parameter lambda.",
                        )
                        true
                    } else {
                        val (world, player, pos, stateVar, beVar) = callback.parameters.map { it.nameAsString }
                        val bodyExpr = callback.expressionBody.map { it.toString() }.orElse("")
                        val helperCall = "((java.util.function.BooleanSupplier) () -> { var $player = _mpEv.getPlayer(); var $pos = _mpEv.getPos(); var $stateVar = _mpEv.getState(); var $beVar = $world.getBlockEntity($pos); ${if (callback.body is BlockStmt) (callback.body as BlockStmt).statements.joinToString(" ") else "return $bodyExpr;"} }).getAsBoolean()"
                        val after = "NeoForge.EVENT_BUS.addListener((BreakBlockEvent _mpEv) -> { if (_mpEv.getLevel() instanceof net.minecraft.world.level.Level $world && !$helperCall) _mpEv.setCanceled(true); })"
                        call.replace(parseExpr(after))
                        neededImports.add("net.neoforged.neoforge.common.NeoForge")
                        neededImports.add("net.neoforged.neoforge.event.level.block.BreakBlockEvent")
                        removableFabricImports.add(ownerFqn)
                        recordEdit(FabricToNeo262RuleIds.API_INTERACT_EVENTS, line, "PlayerBlockBreakEvents.BEFORE -> BreakBlockEvent", before, after, Confidence.HIGH)
                        true
                    }
                }
                else -> false
            }
            "net.fabricmc.fabric.api.event.player.AttackBlockCallback",
            "net.fabricmc.fabric.api.event.player.UseBlockCallback",
            "net.fabricmc.fabric.api.event.player.UseItemCallback",
            "net.fabricmc.fabric.api.event.player.AttackEntityCallback",
            "net.fabricmc.fabric.api.event.player.UseEntityCallback" -> {
                if (eventField != "EVENT") return false
                val (adapter, arity) = when (ownerFqn.substringAfterLast('.')) {
                    "AttackBlockCallback" -> "attackBlock" to 5
                    "UseBlockCallback" -> "useBlock" to 4
                    "UseItemCallback" -> "useItem" to 3
                    "AttackEntityCallback" -> "attackEntity" to 5
                    "UseEntityCallback" -> "useEntity" to 5
                    else -> return false
                }
                if (!(callback is LambdaExpr && callback.parameters.size == arity ||
                        callback is MethodReferenceExpr && callback.identifier != "new")) {
                    exec.match(FabricToNeo262RuleIds.API_INTERACT_EVENTS, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "$ownerFqn.EVENT requires an inline $arity-parameter lambda or method reference.",
                    )
                    return true
                }
                // Keep the entire method reference in argument position. Java binds and
                // null-checks its receiver here, before the adapter installs a listener.
                if (!checkBridgeRoot(call, resolver, bridgePkg, file, exec, FabricToNeo262RuleIds.API_INTERACT_EVENTS)) return true
                val after = "$bridgePkg.ModporterInteractions.$adapter($callback)"
                call.replace(parseExpr(after))
                state.needsInteractionBridge = true
                removableFabricImports.add(ownerFqn)
                recordEdit(FabricToNeo262RuleIds.API_INTERACT_EVENTS, line,
                    "Bind $ownerFqn.EVENT at registration via ModporterInteractions.$adapter", before, after, Confidence.HIGH)
                true
            }
            "net.fabricmc.fabric.api.loot.v3.LootTableEvents" -> when (eventField) {
                "REPLACE" -> migrateLootTableReplace(
                    call = call,
                    callback = callback,
                    file = file,
                    line = line,
                    exec = exec,
                    resolver = resolver,
                    parsed = parsed,
                    modifiedFiles = modifiedFiles,
                    parseExpr = parseExpr,
                    neededImports = neededImports,
                    removableFabricImports = removableFabricImports,
                    recordEdit = recordEdit,
                )
                else -> false
            }
            else -> false
        }
    }

    private fun migrateLootTableReplace(
        call: MethodCallExpr,
        callback: Expression,
        file: Path,
        line: Int,
        exec: RuleExecution,
        resolver: FabricToNeo262AstResolver,
        parsed: Map<Path, CompilationUnit>,
        modifiedFiles: MutableSet<Path>,
        parseExpr: (String) -> Expression,
        neededImports: MutableSet<String>,
        removableFabricImports: MutableSet<String>,
        recordEdit: (String, Int, String, String, String, Confidence) -> Unit,
    ): Boolean {
        val before = call.toString()
        when (callback) {
            is MethodReferenceExpr -> {
                val targetOwnerFqn = resolver.resolveStaticTypeExpr(callback.scope)?.replace('$', '.')
                val targetMethodName = callback.identifier
                if (targetOwnerFqn == null || targetMethodName == "new") {
                    exec.match(FabricToNeo262RuleIds.API_LOOT_TABLES, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "LootTableEvents.REPLACE callback '$callback' target class cannot be statically resolved.",
                    )
                    return true
                }
                val found = findProjectMethod(parsed, targetOwnerFqn, targetMethodName, 4)
                if (found == null) {
                    exec.match(FabricToNeo262RuleIds.API_LOOT_TABLES, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "LootTableEvents.REPLACE callback '$targetOwnerFqn::$targetMethodName' was not found in project sources to verify LootTableSource usage.",
                    )
                    return true
                }
                val (targetFile, targetCu, targetMethod) = found
                val srcParam = targetMethod.parameters[2]
                val body = targetMethod.body.orElse(null)
                if (body == null || body.findAll(NameExpr::class.java).any { it.nameAsString == srcParam.nameAsString }) {
                    exec.match(FabricToNeo262RuleIds.API_LOOT_TABLES, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "LootTableEvents.REPLACE callback '$targetOwnerFqn::$targetMethodName' reads Fabric LootTableSource parameter '${srcParam.nameAsString}', which has no lossless NeoForge LootTableLoadEvent equivalent.",
                    )
                    return true
                }
                // Retire the unobserved source parameter only for a closed, unique callback.
                // A public ABI, another caller or another parameter use would require a separate port.
                val sourceType = "net.fabricmc.fabric.api.loot.v3.LootTableSource"
                val unique = parsed.values.none { unit ->
                    unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == targetMethodName } ||
                        unit.findAll(MethodReferenceExpr::class.java).any { it !== callback && it.identifier == targetMethodName }
                }
                if (!unique || targetMethod.isPublic || targetMethod.isProtected ||
                    targetCu.findAll(MethodDeclaration::class.java).count { it.nameAsString == targetMethodName } != 1 ||
                    targetCu.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "LootTableSource" } != 1 ||
                    (srcParam.type.asString() != sourceType && (srcParam.type.asString() != "LootTableSource" ||
                        targetCu.imports.none { it.nameAsString == sourceType }))) {
                    exec.match(FabricToNeo262RuleIds.API_LOOT_TABLES, file, line).refuse(
                        RefusalCategory.AMBIGUOUS_TARGET, "Expected an unshared, non-public static LootTableSource callback.",
                    )
                    return true
                }
                targetMethod.parameters.removeAt(2)
                targetCu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.fabricmc.fabric.api.loot.v3.LootTableSource" }
                modifiedFiles.add(targetFile)
                val after = "NeoForge.EVENT_BUS.addListener((LootTableLoadEvent _mpEv) -> { net.minecraft.world.level.storage.loot.LootTable _mpReplaced = ${callback.scope}.$targetMethodName(_mpEv.getKey(), _mpEv.getTable(), _mpEv.getRegistries()); if (_mpReplaced != null) { _mpEv.setTable(_mpReplaced); } })"
                call.replace(parseExpr(after))
                neededImports.add("net.neoforged.neoforge.common.NeoForge")
                neededImports.add("net.neoforged.neoforge.event.LootTableLoadEvent")
                removableFabricImports.add("net.fabricmc.fabric.api.loot.v3.LootTableEvents")
                removableFabricImports.add("net.fabricmc.fabric.api.loot.v3.LootTableSource")
                recordEdit(FabricToNeo262RuleIds.API_LOOT_TABLES, line, "LootTableEvents.REPLACE -> LootTableLoadEvent", before, after, Confidence.HIGH)
                return true
            }
            is LambdaExpr -> if (callback.parameters.size == 4) {
                val (keyVar, origVar, srcVar, regVar) = callback.parameters.map { it.nameAsString }
                if (callback.body.findAll(NameExpr::class.java).any { it.nameAsString == srcVar }) {
                    exec.match(FabricToNeo262RuleIds.API_LOOT_TABLES, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "LootTableEvents.REPLACE lambda reads Fabric LootTableSource parameter '$srcVar', which has no lossless NeoForge LootTableLoadEvent equivalent.",
                    )
                    return true
                }
                val bodyCode = when (val b = callback.body) {
                    is BlockStmt -> b.statements.joinToString(" ") { it.toString() }
                    is ExpressionStmt -> "return ${b.expression};"
                    else -> return false
                }
                val after = "NeoForge.EVENT_BUS.addListener((LootTableLoadEvent _mpEv) -> { net.minecraft.world.level.storage.loot.LootTable _mpReplaced = ((java.util.function.Supplier<net.minecraft.world.level.storage.loot.LootTable>) () -> { var $keyVar = _mpEv.getKey(); var $origVar = _mpEv.getTable(); var $regVar = _mpEv.getRegistries(); $bodyCode }).get(); if (_mpReplaced != null) { _mpEv.setTable(_mpReplaced); } })"
                call.replace(parseExpr(after))
                neededImports.add("net.neoforged.neoforge.common.NeoForge")
                neededImports.add("net.neoforged.neoforge.event.LootTableLoadEvent")
                removableFabricImports.add("net.fabricmc.fabric.api.loot.v3.LootTableEvents")
                removableFabricImports.add("net.fabricmc.fabric.api.loot.v3.LootTableSource")
                recordEdit(FabricToNeo262RuleIds.API_LOOT_TABLES, line, "LootTableEvents.REPLACE -> LootTableLoadEvent", before, after, Confidence.HIGH)
                return true
            } else {
                exec.match(FabricToNeo262RuleIds.API_LOOT_TABLES, file, line).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "LootTableEvents.REPLACE requires a 4-parameter lambda or static method reference.",
                )
                return true
            }
            else -> {
                exec.match(FabricToNeo262RuleIds.API_LOOT_TABLES, file, line).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "LootTableEvents.REPLACE requires a 4-parameter lambda or static method reference.",
                )
                return true
            }
        }
    }

    private fun findProjectMethod(
        parsed: Map<Path, CompilationUnit>,
        ownerFqn: String,
        methodName: String,
        arity: Int,
    ): Triple<Path, CompilationUnit, MethodDeclaration>? {
        val pkg = ownerFqn.substringBeforeLast('.', "")
        val simple = ownerFqn.substringAfterLast('.')
        for ((f, cu) in parsed) {
            val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            if (cuPkg != pkg) continue
            val cls = cu.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull { it.nameAsString == simple } ?: continue
            val m = cls.methods.singleOrNull { it.isStatic && it.nameAsString == methodName && it.parameters.size == arity } ?: continue
            return Triple(f, cu, m)
        }
        return null
    }

    private fun translateBiomeSelector(expr: Expression, resolver: FabricToNeo262AstResolver): String? {
        if (expr !is MethodCallExpr) return null
        val sc = expr.scope.orElse(null) ?: return null
        val owner = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: return null
        if (owner != "net.fabricmc.fabric.api.biome.v1.BiomeSelectors") return null
        if (expr.arguments.any { !FabricToNeo262AstResolver.isEvaluationOrderPure(it) }) return null
        return when (expr.nameAsString) {
            "all" -> if (expr.arguments.isEmpty()) "(_mpBiome -> true)" else null
            "foundInOverworld" -> if (expr.arguments.isEmpty()) "(_mpBiome -> _mpBiome.is(net.minecraft.tags.BiomeTags.IS_OVERWORLD))" else null
            "foundInTheNether" -> if (expr.arguments.isEmpty()) "(_mpBiome -> _mpBiome.is(net.minecraft.tags.BiomeTags.IS_NETHER))" else null
            "foundInTheEnd" -> if (expr.arguments.isEmpty()) "(_mpBiome -> _mpBiome.is(net.minecraft.tags.BiomeTags.IS_END))" else null
            "tag" -> if (expr.arguments.size == 1) "(_mpBiome -> _mpBiome.is(${expr.getArgument(0)}))" else null
            "includeByKey" -> if (expr.arguments.isNotEmpty()) {
                val args = expr.arguments.joinToString(", ") { it.toString() }
                "(_mpBiome -> java.util.List.of($args).stream().anyMatch(_mpBiome::is))"
            } else null
            "excludeByKey" -> if (expr.arguments.isNotEmpty()) {
                val args = expr.arguments.joinToString(", ") { it.toString() }
                "(_mpBiome -> java.util.List.of($args).stream().noneMatch(_mpBiome::is))"
            } else null
            else -> null
        }
    }

    private fun cleanupUnreachableDatagenFiles(
        parsed: MutableMap<Path, CompilationUnit>,
        sourceSolver: com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver?,
        info: FabricToNeo262ProjectLayout.ProjectInfo,
        state: FabricToNeo262SdkContext.ProjectState,
        write: Boolean,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ) {
        val datagenEps = info.metadata?.entrypoints?.get("fabric-datagen").orEmpty()
            .map { it.value.substringBefore("::") }.toSet()
        val runtimeEps = info.metadata?.entrypoints.orEmpty()
            .filterKeys { it != "fabric-datagen" }
            .values.flatten()
            .map { it.value.substringBefore("::") }.toSet()
        val mixinFqns = info.mixinDeclarations.flatMap { decl ->
            val pkg = decl.packageName.orEmpty().trimEnd('.')
            (decl.commonMixins + decl.clientMixins + decl.serverMixins).map { m ->
                if (pkg.isBlank()) m else "$pkg.$m"
            }
        }.toSet()

        // Prove ownership of the entire deletion set before touching even the private tree.
        val types = FabricToNeo262AstResolver.collectProjectTypes(parsed)
        val candidates = linkedMapOf<String, Path>()
        val resolvers = parsed.mapValues { (_, cu) ->
            FabricToNeo262AstResolver(cu, types, sourceSolver != null, KNOWN_FABRIC_TYPES, sourceSolver)
        }
        fun refuse(file: Path, detail: String) {
            exec.match(FabricToNeo262RuleIds.BUILD_DATAGEN_CLEANUP, file, 1)
                .refuse(RefusalCategory.NON_LOSSLESS_FEATURE, detail)
        }
        for ((file, cu) in parsed) {
            val resolver = resolvers.getValue(file)
            for (type in cu.types) {
                val owner = resolver.typeDeclFqn(type)
                val cls = type as? ClassOrInterfaceDeclaration
                val parents = if (cls == null) emptyList() else cls.extendedTypes + cls.implementedTypes
                val datagenParents = parents.mapNotNull { resolver.resolveTypeFqn(it) }.filter {
                    it.startsWith("net.fabricmc.fabric.api.datagen.v1.") ||
                        it.startsWith("net.fabricmc.fabric.api.client.datagen.v1.")
                }
                if (owner !in datagenEps && datagenParents.isEmpty()) continue
                if (cls == null || cls.isInterface || datagenParents.isEmpty() || datagenParents.size != parents.size ||
                    (owner in datagenEps && "net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint" !in datagenParents) ||
                    cu.findAll(TypeDeclaration::class.java).size != 1 ||
                    owner in runtimeEps || owner in mixinFqns || file.fileName.toString() != "${type.nameAsString}.java") {
                    return refuse(file, "Cannot prove exclusive datagen ownership of the source and every declaration.")
                }
                candidates[owner] = file
            }
        }
        val descriptor = requireNotNull(info.fabricModJson)
        if (!candidates.keys.containsAll(datagenEps) ||
            info.metadata?.entrypoints?.get("fabric-datagen").orEmpty().any { it.adapter != "default" }) {
            return refuse(descriptor, "Unresolved datagen entrypoint or adapter.")
        }
        if (candidates.isEmpty()) return
        if (parsed.size != info.allJavaFiles.size || info.mixinDeclarations.any { it.configPath == null }) {
            return refuse(descriptor, "Incomplete Java or mixin inventory for datagen cleanup.")
        }

        // Only resolved, executable type uses may establish that a provider belongs
        // to an entrypoint. Any possible incoming runtime edge vetoes the whole set,
        // so a retained provider can never lose one of its transitive dependencies.
        val edges = mutableMapOf<Path, MutableSet<Path>>()
        for ((file, cu) in parsed) {
            val resolver = resolvers.getValue(file)
            val resolved = buildSet<String> {
                cu.findAll(ClassOrInterfaceType::class.java).forEach { resolver.resolveTypeFqn(it)?.let(::add) }
                cu.findAll(NameExpr::class.java).forEach { resolver.resolveStaticTypeExpr(it)?.let(::add) }
                cu.findAll(AnnotationExpr::class.java).forEach { resolveAnnotationFqn(it, resolver)?.let(::add) }
            }
            // Name includes marker annotations, import qualifiers and module services.
            val names = cu.findAll(Name::class.java).map { it.identifier }.toSet() +
                cu.findAll(SimpleName::class.java).map { it.identifier }
            val rendered = cu.toString()
            for ((owner, target) in candidates) {
                if (target == file) continue
                val simple = owner.substringAfterLast('.')
                if (owner in resolved) edges.getOrPut(file) { mutableSetOf() }.add(target)
                if (file !in candidates.values && (owner in resolved || simple in names ||
                        owner in rendered || owner.replace('.', '/') in rendered)) {
                    return refuse(target, "Runtime or unresolved Java reference to datagen declaration $owner.")
                }
            }
        }
        val reachable = datagenEps.mapTo(mutableSetOf()) { candidates.getValue(it) }
        val pending = ArrayDeque(reachable)
        while (pending.isNotEmpty()) {
            for (target in edges[pending.removeFirst()].orEmpty()) {
                if (reachable.add(target)) pending.addLast(target)
            }
        }
        for ((_, file) in candidates) if (file !in reachable) {
            return refuse(file, "Datagen provider is not exclusively reachable from a declared generator.")
        }
        val files = Files.walk(info.root).use { paths -> paths.filter { Files.isRegularFile(it) }.toList() }
        for (file in files) {
            if (file == descriptor || file in parsed) continue
            val relative = info.root.relativize(file).joinToString("/")
            if (relative.endsWith(".java") || relative.endsWith(".kt") || relative.endsWith(".scala") ||
                relative.endsWith(".groovy")) {
                return refuse(file, "Unattributed project source prevents datagen deletion.")
            }
            // Runtime lookups can read class names from any resource, regardless of suffix.
            if ("META-INF/services/" !in relative && info.resourceRoots.none { file.startsWith(it) }) continue
            val text = try {
                Files.readString(file)
            } catch (_: java.io.IOException) {
                return refuse(file, "Cannot read a runtime resource for datagen ownership.")
            }
            if ('\u0000' in text) return refuse(file, "Opaque runtime resource prevents datagen ownership proof.")
            for ((owner, target) in candidates) {
                if (file.fileName.toString() == owner || owner in text || owner.replace('.', '/') in text ||
                    owner.substringAfterLast('.') in text) {
                    return refuse(target, "Runtime resource or service references datagen declaration $owner.")
                }
            }
        }

        for (df in candidates.values) {
            exec.match(FabricToNeo262RuleIds.BUILD_DATAGEN_CLEANUP, df, 1).accept()
            changes.add(
                Change(
                    df,
                    1,
                    "Remove unreachable build-time Fabric datagen source (pre-generated resources preserved)",
                    df.fileName.toString(),
                    "(removed)",
                    Confidence.HIGH,
                    FabricToNeo262RuleIds.BUILD_DATAGEN_CLEANUP,
                )
            )
            state.removedDatagenFiles.add(df.toAbsolutePath().normalize())
            parsed.remove(df)
            if (write) {
                Files.deleteIfExists(df)
            }
        }
    }

    private fun isFinalInitializerStatement(
        statement: ExpressionStmt, meta: FabricToNeo262ProjectLayout.FabricModMetadata,
    ): Boolean {
        val body = statement.parentNode.orElse(null) as? BlockStmt ?: return false
        val method = body.parentNode.orElse(null) as? MethodDeclaration ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return body.statements.lastOrNull() === statement && method.nameAsString == "onInitialize" &&
            method.parameters.isEmpty() && !method.isStatic &&
            meta.entrypoints["main"].orEmpty().any { it.value == owner.fullyQualifiedName.orElse(null) }
    }

    /** The reviewed Item factory has no user callback, argument alias, or delayed expression.
     * Properties and the registry key are built in the original order, before enqueueing. */
    private fun itemFactory(
        call: MethodCallExpr,
        resolver: FabricToNeo262AstResolver,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        file: Path,
        exec: RuleExecution,
    ): String? {
        if (builtInRegistryFieldName(call.getArgument(0), resolver) != "ITEM") return null
        val id = call.getArgument(1) as? NameExpr ?: return null
        if (resolver.findDeclaredVariableType(id, id.nameAsString) != IDENTIFIER) return null
        val item = call.getArgument(2) as? ObjectCreationExpr ?: return null
        if (item.anonymousClassBody.isPresent || item.scope.isPresent || item.typeArguments.isPresent ||
            item.type.typeArguments.isPresent || resolver.resolveTypeFqn(item.type) != ITEM) return null
        val setId = item.arguments.singleOrNull() as? MethodCallExpr ?: return null
        val props = setId.scope.orElse(null) as? ObjectCreationExpr ?: return null
        if (setId.nameAsString != "setId" || setId.typeArguments.isPresent ||
            props.scope.isPresent || props.anonymousClassBody.isPresent || props.arguments.isNotEmpty() ||
            resolver.resolveTypeFqn(props.type) != "$ITEM.Properties") return null
        val create = setId.arguments.singleOrNull() as? MethodCallExpr ?: return null
        if (create.nameAsString != "create" || create.arguments.size != 2 || create.typeArguments.isPresent ||
            create.scope.orElse(null)?.let(resolver::resolveStaticTypeExpr) != "net.minecraft.resources.ResourceKey" ||
            (create.getArgument(1) as? NameExpr)?.nameAsString != id.nameAsString) return null
        val key = create.getArgument(0) as? FieldAccessExpr ?: return null
        if (key.nameAsString != "ITEM" || resolver.resolveStaticTypeExpr(key.scope) != "net.minecraft.core.registries.Registries" ||
            allTypes.keys.any { it.startsWith("net.minecraft.") }) return null
        if (sdk.hasTargetSdk()) {
            val members = sdk.accessOwner("net/minecraft/world/item/Item") ?: return null
            if (("<init>" to "(Lnet/minecraft/world/item/Item\$Properties;)V") !in members.methods) return null
            val resolved = try {
                call.resolve().declaringType().qualifiedName == "net.minecraft.core.Registry" &&
                    item.resolve().declaringType().qualifiedName == ITEM &&
                    setId.resolve().declaringType().qualifiedName == "$ITEM.Properties" &&
                    create.resolve().declaringType().qualifiedName == "net.minecraft.resources.ResourceKey"
            } catch (_: RuntimeException) {
                exec.match(FabricToNeo262RuleIds.API_REGISTRY, file, call.begin.map { it.line }.orElse(1))
                    .refuse(RefusalCategory.AMBIGUOUS_TARGET, "Cannot resolve the intrusive factory against the source SDK.")
                return null
            }
            if (!resolved) return null
        }
        return "$setId, ${item.type}::new"
    }

    private fun deferStaticIntrusiveRegistrationHelpers(
        parsed: Map<Path, CompilationUnit>,
        mainOwners: Set<String>,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        sourceSolver: com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver?,
        bridgePkg: String,
        state: FabricToNeo262SdkContext.ProjectState,
        changes: MutableList<Change>,
        exec: RuleExecution,
        modifiedFiles: MutableSet<Path>,
        parseExpr: (String) -> Expression,
        parseType: (String) -> ClassOrInterfaceType,
        parseStmt: (String) -> Statement,
    ): Boolean {
        data class CallSite(
            val file: Path,
            val cu: CompilationUnit,
            val call: MethodCallExpr,
            val varDecl: VariableDeclarator,
            val fieldDecl: FieldDeclaration,
            val hostCls: ClassOrInterfaceDeclaration,
        )

        val resolvers = parsed.mapValues { (_, cu) ->
            FabricToNeo262AstResolver(
                cu = cu,
                allTypes = allTypes,
                symbolSolverActive = sourceSolver != null,
                knownTypeFqns = KNOWN_FABRIC_TYPES,
                typeSolver = sourceSolver,
            )
        }

        for ((helperFile, helperCu) in parsed) {
            val helperResolver = resolvers[helperFile] ?: continue
            val pkg = helperCu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (ownerCls in helperCu.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                if (ownerCls.isInterface) continue
                val ownerFqn = if (pkg.isBlank()) ownerCls.nameAsString else "$pkg.${ownerCls.nameAsString}"
                for (m in ownerCls.methods.toList()) {
                    if (!m.isStatic || m.type is VoidType) continue
                    val body = m.body.orElse(null) ?: continue
                    val returns = body.findAll(ReturnStmt::class.java)
                    if (returns.size != 1 || body.statements.lastOrNull() !== returns[0]) continue
                    val retExpr = returns[0].expression.orElse(null) as? MethodCallExpr ?: continue
                    if (retExpr.nameAsString != "register" || retExpr.arguments.size != 3) continue
                    val regScope = retExpr.scope.orElse(null) ?: continue
                    if (helperResolver.resolveStaticTypeExpr(regScope)?.replace('$', '.') != "net.minecraft.core.Registry") continue
                    val builtInField = builtInRegistryFieldName(retExpr.getArgument(0), helperResolver) ?: continue
                    if (builtInField !in INTRUSIVE_BUILT_IN_REGISTRIES) continue
                    // A helper may only forward one Identifier to the same reviewed
                    // constructor. Never wrap arbitrary statements or parameter reads.
                    val factory = itemFactory(retExpr, helperResolver, allTypes, helperFile, exec)
                    if (factory == null || ownerFqn !in mainOwners || !m.isPrivate || m.isSynchronized || m.typeParameters.isNotEmpty() ||
                        m.parameters.size != 1 || m.parameters.single().nameAsString != retExpr.getArgument(1).toString() ||
                        m.parameters.single().nameAsString == "_mpAssigner" || body.statements.size != 1 ||
                        helperResolver.resolveTypeFqn(m.type) != ITEM) continue
                    val otherRegCalls = body.findAll(MethodCallExpr::class.java).count {
                        it !== retExpr && it.nameAsString == "register" &&
                            it.scope.map { s -> helperResolver.resolveStaticTypeExpr(s)?.replace('$', '.') == "net.minecraft.core.Registry" }.orElse(false)
                    }
                    if (otherRegCalls > 0 || ownerCls.methods.count { it.nameAsString == m.nameAsString } != 1 ||
                        parsed.values.any { unit -> unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == m.nameAsString } }
                    ) continue

                    // Collect every call site to ownerFqn.m across the project
                    val sites = mutableListOf<CallSite>()
                    var unsafeCallSite = false
                    for ((cf, ccu) in parsed) {
                        val cResolver = resolvers[cf] ?: continue
                        val staticImports = ccu.imports.filter { it.isStatic }.map { it.nameAsString }.toSet()
                        for (mc in ccu.findAll(MethodCallExpr::class.java)) {
                            if (mc.nameAsString != m.nameAsString || mc.arguments.size != m.parameters.size) continue
                            val matchesOwner = if (mc.scope.isEmpty) {
                                (cf == helperFile && mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === ownerCls) ||
                                    "$ownerFqn.${m.nameAsString}" in staticImports ||
                                    ownerFqn in staticImports
                            } else {
                                cResolver.resolveStaticTypeExpr(mc.scope.get())?.replace('$', '.') == ownerFqn
                            }
                            if (!matchesOwner) {
                                // A private helper may also be called from a nestmate.
                                if (cf == helperFile) unsafeCallSite = true
                                continue
                            }
                            val vd = mc.parentNode.orElse(null) as? VariableDeclarator
                            val fd = vd?.parentNode?.orElse(null) as? FieldDeclaration
                            val host = fd?.parentNode?.orElse(null) as? ClassOrInterfaceDeclaration
                            if (vd == null || fd == null || host == null || host !== ownerCls || !fd.isStatic || !fd.isFinal ||
                                fd.variables.size != 1 || host.isInterface || vd.nameAsString == "_mpRegVal" ||
                                cResolver.resolveTypeFqn(vd.type) != ITEM ||
                                hasUnprovenRead(parsed, ccu, vd.nameAsString, cResolver)
                            ) {
                                unsafeCallSite = true
                                break
                            }
                            sites.add(CallSite(cf, ccu, mc, vd, fd, host))
                        }
                        if (unsafeCallSite) break
                    }
                    if (unsafeCallSite || sites.isEmpty()) continue
                    if (!checkBridgeRoot(retExpr, helperResolver, bridgePkg, helperFile, exec,
                            FabricToNeo262RuleIds.API_REGISTRY, introduced = "_mpAssigner")) return false

                    // Transform helper method m and all its static-field call sites atomically
                    val line = m.begin.map { it.line }.orElse(1)
                    val origRetType = m.type.clone()
                    val firstArg = retExpr.getArgument(0).clone()
                    val idArg = retExpr.getArgument(1).clone()
                    val wrappedStmt = parseStmt(
                        "$bridgePkg.ModporterNeoForgeRegistry.registerDeferred($firstArg, $idArg, $factory, _mpAssigner);"
                    )
                    m.setType(VoidType())
                    m.addParameter(Parameter(parseType("java.util.function.Consumer<? super $origRetType>"), "_mpAssigner"))
                    m.setBody(BlockStmt(NodeList(wrappedStmt)))
                    state.needsRegistryBridge = true
                    modifiedFiles.add(helperFile)
                    exec.match(FabricToNeo262RuleIds.API_REGISTRY, helperFile, line).accept()
                    changes.add(
                        Change(
                            helperFile,
                            line,
                            "Defer static intrusive-holder registration helper '${ownerCls.nameAsString}.${m.nameAsString}' (BuiltInRegistries.$builtInField) into RegisterEvent action",
                            retExpr.toString(),
                            "ModporterNeoForgeRegistry.registerDeferred(BuiltInRegistries.$builtInField, ...)",
                            Confidence.HIGH,
                            FabricToNeo262RuleIds.API_REGISTRY,
                        )
                    )

                    for (site in sites) {
                        val sLine = site.call.begin.map { it.line }.orElse(1)
                        val beforeCall = site.call.toString()
                        site.fieldDecl.modifiers.removeIf { it.keyword == Modifier.Keyword.FINAL }
                        val fieldName = site.varDecl.nameAsString
                        val paramDecl = if (site.varDecl.type.isVarType) "_mpRegVal" else "${site.varDecl.type} _mpRegVal"
                        val newCall = site.call.clone()
                        newCall.addArgument(parseExpr("($paramDecl) -> $fieldName = _mpRegVal"))
                        site.varDecl.removeInitializer()
                        val staticInit = InitializerDeclaration(true, BlockStmt(NodeList(ExpressionStmt(newCall))))
                        val idx = site.hostCls.members.indexOf(site.fieldDecl)
                        if (idx >= 0) site.hostCls.members.add(idx + 1, staticInit) else site.hostCls.members.add(staticInit)
                        modifiedFiles.add(site.file)
                        exec.match(FabricToNeo262RuleIds.API_REGISTRY, site.file, sLine).accept()
                        changes.add(
                            Change(
                                site.file,
                                sLine,
                                "Defer static field '$fieldName' via RegisterEvent registration helper '${m.nameAsString}'",
                                beforeCall,
                                newCall.toString(),
                                Confidence.HIGH,
                                FabricToNeo262RuleIds.API_REGISTRY,
                            )
                        )
                    }
                }
            }
        }
        return true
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
                        val replacement = "$paramName.insertFirst(new net.minecraft.world.item.ItemStack($added), net.minecraft.world.item.CreativeModeTab.TabVisibility.PARENT_AND_SEARCH_TABS)"
                        mc.replace(parseExpr(replacement))
                    } else {
                        return "CreativeModeTabEvents.prepend with ${mc.arguments.size} arguments has no direct NeoForge insertFirst mapping."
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
                else -> return null
            }
        }
        val bodyText = when (body) {
            is BlockStmt -> body.toString()
            else -> "{ $body; }"
        }
        return "($payloadParam, $ctxParam) -> $bodyText"
    }

    private fun resolveAnnotationFqn(ann: AnnotationExpr, resolver: FabricToNeo262AstResolver): String? {
        val raw = ann.nameAsString
        return if (raw.contains('.')) resolver.resolveQualifiedTypeFqn(raw, ann)?.replace('$', '.')
        else resolver.resolveUnqualifiedType(raw, ann)?.replace('$', '.')
    }

    private fun isInsideMixinConfigPlugin(node: com.github.javaparser.ast.Node, resolver: FabricToNeo262AstResolver): Boolean {
        var cur: com.github.javaparser.ast.Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                if (cur.implementedTypes.any { impl ->
                        val fqn = resolver.resolveTypeFqn(impl)?.replace('$', '.')
                        fqn == "org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin" ||
                            impl.nameAsString == "IMixinConfigPlugin"
                    }
                ) {
                    return true
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isFabricLoaderGetInstance(call: MethodCallExpr, resolver: FabricToNeo262AstResolver): Boolean {
        if (call.nameAsString != "getInstance" || call.arguments.isNotEmpty()) return false
        val sc = call.scope.orElse(null) ?: return false
        return resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.fabricmc.loader.api.FabricLoader"
    }

    private fun extractEnvComparison(
        envCallSide: Expression,
        constSide: Expression,
        resolver: FabricToNeo262AstResolver,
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

    private fun builtInRegistryFieldName(expr: Expression, resolver: FabricToNeo262AstResolver): String? {
        if (expr is FieldAccessExpr) {
            val owner = resolver.resolveStaticTypeExpr(expr.scope)?.replace('$', '.')
            if (owner == "net.minecraft.core.registries.BuiltInRegistries") return expr.nameAsString
        }
        return null
    }

    /** A method, anonymous class or lambda can execute synchronously. Allow a read
     * only inside the specific event callback whose adapter we also own. */
    private fun hasUnprovenRead(
        parsed: Map<Path, CompilationUnit>,
        origin: CompilationUnit,
        field: String,
        resolver: FabricToNeo262AstResolver,
    ): Boolean {
        for (unit in parsed.values) {
            val uses: List<Expression> = unit.findAll(NameExpr::class.java).filter { it.nameAsString == field } +
                unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == field }
            for (use in uses) {
                if (unit !== origin) return true
                val callback = use.findAncestor(LambdaExpr::class.java).orElse(null) ?: return true
                val register = callback.parentNode.orElse(null) as? MethodCallExpr ?: return true
                val event = register.scope.orElse(null) as? MethodCallExpr ?: return true
                val owner = event.scope.orElse(null)?.let(resolver::resolveStaticTypeExpr) ?: return true
                if (register.nameAsString != "register" || register.arguments.singleOrNull() !== callback ||
                    event.arguments.size != 1 || callback.parameters.size != 1 ||
                    (owner to event.nameAsString) !in CREATIVE_EVENTS) return true
            }
        }
        return false
    }

    private fun isSimpleNameStillUsedAsFabric(cu: CompilationUnit, fqn: String, resolver: FabricToNeo262AstResolver): Boolean {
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
        private const val ITEM = "net.minecraft.world.item.Item"
        private const val IDENTIFIER = "net.minecraft.resources.Identifier"
        private const val EVENT = "net.fabricmc.fabric.api.event.Event"
        private const val EVENT_FACTORY = "net.fabricmc.fabric.api.event.EventFactory"
        private val INTRUSIVE_BUILT_IN_REGISTRIES = setOf(
            "ITEM",
            "BLOCK",
            "FLUID",
            "ENTITY_TYPE",
            "GAME_EVENT",
        )

        private val CREATIVE_EVENTS = setOf(
            "net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents" to "modifyOutputEvent",
            "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents" to "modifyEntriesEvent",
        )

        private val ENTRYPOINT_INTERFACES = mapOf(
            "net.fabricmc.api.ModInitializer" to "onInitialize",
            "net.fabricmc.api.ClientModInitializer" to "onInitializeClient",
            "net.fabricmc.api.DedicatedServerModInitializer" to "onInitializeServer",
        )

        private val KNOWN_FABRIC_TYPES = setOf(
            EVENT, EVENT_FACTORY,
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
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents",
            "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback",
            "net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents",
            "net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab",
            "net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTabOutput",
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
            "net.fabricmc.fabric.api.event.player.AttackBlockCallback",
            "net.fabricmc.fabric.api.event.player.UseBlockCallback",
            "net.fabricmc.fabric.api.event.player.UseItemCallback",
            "net.fabricmc.fabric.api.event.player.AttackEntityCallback",
            "net.fabricmc.fabric.api.event.player.UseEntityCallback",
            "net.fabricmc.fabric.api.loot.v3.LootTableEvents",
            "net.fabricmc.fabric.api.loot.v3.LootTableSource",
            "net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry",
            "net.fabricmc.fabric.api.client.rendering.v1.ModelLayerRegistry",
            "net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry",
            "net.fabricmc.fabric.api.biome.v1.BiomeModifications",
            "net.fabricmc.fabric.api.biome.v1.BiomeSelectors",
            "net.minecraft.world.entity.SpawnPlacements",
            "net.minecraft.core.Registry",
            "net.minecraft.core.registries.BuiltInRegistries",
        )

        fun deriveBasePackage(info: FabricToNeo262ProjectLayout.ProjectInfo, modId: String): String {
            require(modId.isNotBlank()) { "modId must be non-blank" }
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
            val cleanId = modId.lowercase().replace(Regex("[^a-z0-9_]"), "_")
            return "com.modporter.ported.$cleanId"
        }
    }
}
