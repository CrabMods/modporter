package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.ast.type.VarType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * AST + SDK-hierarchy + symbol-ownership pass converting Yarn-mapped Minecraft 1.21.1 sources
 * (classes, nested classes, overloaded methods, fields, overrides, method references, and
 * Mixin annotations/@Shadow/@Accessor/@Invoker targets) to Official Mojang 1.21.1 names
 * using the pinned Intermediary v2 + Yarn v2 + ProGuard mapping join.
 * Official Mojang-mapped Fabric 1.21.1 inputs pass through untouched (no-op).
 */
internal class FabricToNeoForge1211MappingPass(
    private val sdk: FabricToNeoForge1211SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> NeoForge 1.21.1 Yarn-to-Mojang Mapping"
    override val order = 10

    override val registeredRuleIds = setOf(
        "f2n.1211.mapping.class-rename",
        "f2n.1211.mapping.method-rename",
        Fabric1211BoundFieldCall.RULE,
        "f2n.1211.mapping.mixin-unique-call",
        "f2n.1211.mapping.field-rename",
        "f2n.1211.mapping.override-rename",
        "f2n.1211.mapping.method-ref-rename",
        "f2n.1211.mapping.mixin-target-remap",
        "f2n.1211.mapping.mixin-neoforge-overload-bridge",
        "f2n.1211.mapping.mixin-neoforge-itemstack-hook-bridge",
        Fabric1211ClientLanguageBridge.RULE,
        "f2n.1211.mapping.neoforge-private-field-getter",
        "f2n.1211.mapping.entity-builder-build-null",
        "f2n.1211.mapping.refusal-ambiguous-mode",
        "f2n.1211.mapping.refusal-missing-tables",
        "f2n.1211.mapping.refusal-ambiguous-member",
    )

    companion object {
        private val MIXIN_METHOD_SELECTOR_ANNOTATIONS = setOf(
            "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
            "ModifyConstant", "ModifyExpressionValue", "WrapOperation", "WrapWithCondition",
            "WrapMethod", "ModifyReturnValue", "ModifyReceiver",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean =
        FabricToNeoForge1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "neoforge@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeoForge1211ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val notes = mutableListOf<ReportNote>()
        val exec = RuleExecution()

        fun finish(): PassResult {
            val result = exec.recordIn(
                PassResult(
                    passName = name,
                    changes = changes,
                    notes = notes,
                    registeredRuleIds = registeredRuleIds,
                )
            )
            if (result.refusals.isNotEmpty()) {
                sdk.recordRefusal()
            }
            if (!sdk.stagedPipeline) {
                sdk.flushOrDiscard(write = write, clearModFlag = false)
            }
            return result
        }

        if (info.mappingMode == FabricToNeoForge1211ProjectLayout.MappingMode.AMBIGUOUS) {
            exec.match("f2n.1211.mapping.refusal-ambiguous-mode", root.resolve("build.gradle"), 1)
                .refuse("AMBIGUOUS_TARGET: build.gradle declares both Yarn and officialMojangMappings.")
            return finish()
        }

        if (info.mappingMode == FabricToNeoForge1211ProjectLayout.MappingMode.OFFICIAL) {
            notes.add(ReportNote("Mapping", "Source project uses Official Mojang mappings; Yarn->Mojang rename pass is a no-op (running target-SDK Mixin overload bridge check)."))
            val offParser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            )
            for (javaFile in info.allJavaFiles) {
                val cu = offParser.parse(sdk.readProjectText(javaFile)).result.orElse(null) ?: continue
                val bridgedMixin = applyNeoForgeMixinOverloadBridges(cu, javaFile, changes, exec)
                val bridgedField = applyNeoForgePrivateFieldGetterBridges(cu, javaFile, changes, exec)
                if (bridgedMixin || bridgedField) {
                    sdk.stageWrite(javaFile, cu.toString())
                }
            }
            return finish()
        }

        val tables = sdk.mappings
        if (!tables.loaded) {
            exec.match("f2n.1211.mapping.refusal-missing-tables", root.resolve("build.gradle"), 1)
                .refuse("MISSING_TARGET_SDK: Yarn->Mojang mapping tables are missing from --sdk-lock source classpath (need intermediary-1.21.1, yarn-1.21.1, mojang-client-mappings-1.21.1.txt).")
            return finish()
        }

        val sourceSolver = sdk.createSourceSolver(info)
        val parserConfig = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        if (sourceSolver != null) {
            parserConfig.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        }
        val parser = JavaParser(parserConfig)

        // Pre-parse all project files once and build project-wide mod class hierarchy & field type index
        val parsedCus = linkedMapOf<Path, CompilationUnit>()
        val projectClassParents = hashMapOf<String, MutableList<String>>()
        val projectFieldTypes = hashMapOf<Pair<String, String>, String>()
        val projectFieldFirstTypeArg = hashMapOf<Pair<String, String>, String>()
        val projectMethodReturnTypes = hashMapOf<Triple<String, String, Int>, MutableSet<String>>()

        fun computeTypeDeclFqn(td: TypeDeclaration<*>, pkg: String): String {
            val parts = mutableListOf(td.nameAsString)
            var anc = td.parentNode.orElse(null)
            while (anc is TypeDeclaration<*>) {
                parts.add(anc.nameAsString)
                anc = anc.parentNode.orElse(null)
            }
            val rel = parts.asReversed().joinToString(".")
            return if (pkg.isEmpty()) rel else "$pkg.$rel"
        }

        fun resolveSimpleWithCu(
            raw: String,
            pkg: String,
            explicitImps: Map<String, String>,
            wildcardPkgs: List<String>,
            localTypes: Map<String, String>,
        ): String? {
            val clean = raw.trim().substringBefore('<')
            if (clean.contains('.')) {
                if (tables.resolveClass(clean) != null) return clean
                val head = clean.substringBefore('.')
                val tail = clean.substringAfter('.')
                explicitImps[head]?.let { return "$it.$tail" }
                localTypes[head]?.let { return "$it.$tail" }
                return clean
            }
            localTypes[clean]?.let { return it }
            explicitImps[clean]?.let { return it }
            for (w in wildcardPkgs) {
                val cand = "$w.$clean"
                if (tables.resolveClass(cand) != null) return cand
            }
            if (pkg.isNotEmpty()) return "$pkg.$clean"
            return clean
        }

        for (javaFile in info.allJavaFiles) {
            val orig = sdk.readProjectText(javaFile)
            val parseRes = parser.parse(orig)
            val cu = parseRes.result.orElse(null)
            if (cu == null) {
                notes.add(ReportNote("Mapping", "Skipped unparseable Java file ${javaFile.fileName} during mapping pass: ${parseRes.problems.firstOrNull()?.message}"))
                continue
            }
            parsedCus[javaFile] = cu
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val expImps = linkedMapOf<String, String>()
            val wPkgs = mutableListOf<String>()
            for (imp in cu.imports) {
                if (!imp.isStatic && !imp.isAsterisk) expImps[imp.nameAsString.substringAfterLast('.')] = imp.nameAsString
                else if (!imp.isStatic && imp.isAsterisk) wPkgs.add(imp.nameAsString)
            }
            val localMap = cu.findAll(TypeDeclaration::class.java).associate { it.nameAsString to computeTypeDeclFqn(it, pkg) }
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val fqn = computeTypeDeclFqn(td, pkg)
                val parents = projectClassParents.getOrPut(fqn) { mutableListOf() }
                when (td) {
                    is ClassOrInterfaceDeclaration -> {
                        for (sup in td.extendedTypes + td.implementedTypes) {
                            resolveSimpleWithCu(buildTypeChain(sup), pkg, expImps, wPkgs, localMap)?.let { parents.add(it) }
                        }
                    }
                    is RecordDeclaration -> {
                        for (sup in td.implementedTypes) {
                            resolveSimpleWithCu(buildTypeChain(sup), pkg, expImps, wPkgs, localMap)?.let { parents.add(it) }
                        }
                        for (rp in td.parameters) {
                            val rt = rp.type
                            if (rt is ClassOrInterfaceType) {
                                resolveSimpleWithCu(buildTypeChain(rt), pkg, expImps, wPkgs, localMap)?.let { rType ->
                                    projectMethodReturnTypes.getOrPut(Triple(fqn, rp.nameAsString, 0)) { linkedSetOf() }.add(rType)
                                }
                            }
                        }
                    }
                }
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    val mt = md.type
                    if (mt is ClassOrInterfaceType) {
                        resolveSimpleWithCu(buildTypeChain(mt), pkg, expImps, wPkgs, localMap)?.let { rType ->
                            projectMethodReturnTypes.getOrPut(Triple(fqn, md.nameAsString, md.parameters.size)) { linkedSetOf() }.add(rType)
                        }
                    }
                }
                for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                    for (vd in fd.variables) {
                        val t = vd.type
                        if (t is ClassOrInterfaceType) {
                            resolveSimpleWithCu(buildTypeChain(t), pkg, expImps, wPkgs, localMap)?.let { fType ->
                                projectFieldTypes[fqn to vd.nameAsString] = fType
                            }
                            t.typeArguments.ifPresent { args ->
                                val firstArg = args.firstOrNull() as? ClassOrInterfaceType
                                if (firstArg != null) {
                                    resolveSimpleWithCu(buildTypeChain(firstArg), pkg, expImps, wPkgs, localMap)?.let { aType ->
                                        projectFieldFirstTypeArg[fqn to vd.nameAsString] = aType
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val localEventParams = parsedCus.values.mapNotNull { source ->
            val event = Fabric1211ArrayEvent.plan(source, parsedCus.values) ?: return@mapNotNull null
            event.key to event.parameterOwners()
        }.toMap()

        fun isKnownYarnOwner(ownerFqn: String): Boolean {
            val norm = ownerFqn.replace('$', '.')
            return tables.resolveClass(norm) != null ||
                norm in tables.yarnMethodsByOwner ||
                norm in tables.yarnClassToParents
        }

        fun resolveToYarnOwners(fqn: String): List<String> {
            val start = fqn.replace('$', '.')
            if (isKnownYarnOwner(start)) return listOf(start)
            val result = linkedSetOf<String>()
            val visited = hashSetOf(start)
            val queue = ArrayDeque<String>()
            queue.add(start)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                val parents = projectClassParents[cur] ?: continue
                for (p in parents) {
                    val norm = p.replace('$', '.')
                    if (isKnownYarnOwner(norm)) {
                        result.add(norm)
                    } else if (visited.add(norm)) {
                        queue.add(norm)
                    }
                }
            }
            return result.toList()
        }

        for ((javaFile, cu) in parsedCus) {
            var fileModified = false
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val explicitImports = linkedMapOf<String, String>() // simpleName -> original FQN
            val wildcardPackages = mutableListOf<String>()
            val staticMemberImports = linkedMapOf<String, String>() // member -> owner FQN

            for (imp in cu.imports) {
                val impName = imp.nameAsString
                when {
                    imp.isStatic && !imp.isAsterisk -> {
                        val dot = impName.lastIndexOf('.')
                        if (dot > 0) staticMemberImports[impName.substring(dot + 1)] = impName.substring(0, dot)
                    }
                    !imp.isStatic && imp.isAsterisk -> wildcardPackages.add(impName)
                    !imp.isStatic && !imp.isAsterisk -> explicitImports[impName.substringAfterLast('.')] = impName
                }
            }

            val localDeclaredTypes = cu.findAll(TypeDeclaration::class.java).associate { it.nameAsString to computeTypeDeclFqn(it, pkg) }
            val localDeclaredTypeNames = localDeclaredTypes.keys

            fun resolveAnyTypeFromName(raw: String): String? {
                val clean = raw.trim().substringBefore('<')
                if (clean.contains('.')) {
                    if (tables.resolveClass(clean) != null) return clean
                    val head = clean.substringBefore('.')
                    val tail = clean.substringAfter('.')
                    explicitImports[head]?.let { return "$it.$tail" }
                    localDeclaredTypes[head]?.let { return "$it.$tail" }
                    return if (clean in projectClassParents) clean else null
                }
                localDeclaredTypes[clean]?.let { return it }
                explicitImports[clean]?.let { return it }
                for (w in wildcardPackages) {
                    val cand = "$w.$clean"
                    if (tables.resolveClass(cand) != null || cand in projectClassParents) return cand
                }
                if (pkg.isNotEmpty()) {
                    val samePkg = "$pkg.$clean"
                    if (samePkg in projectClassParents || projectFieldTypes.keys.any { it.first == samePkg }) return samePkg
                }
                return null
            }

            fun resolveYarnTypeFromName(raw: String): String? {
                val clean = raw.trim().substringBefore('<')
                if (clean.contains('.')) {
                    if (tables.resolveClass(clean) != null) return clean
                    val head = clean.substringBefore('.')
                    val tail = clean.substringAfter('.')
                    val headImp = explicitImports[head]
                    if (headImp != null) {
                        val candidate = "$headImp.$tail"
                        if (tables.resolveClass(candidate) != null) return candidate
                    }
                    return null
                }
                if (clean in localDeclaredTypeNames) return null
                explicitImports[clean]?.let { imp ->
                    if (tables.resolveClass(imp) != null) return imp
                    return imp
                }
                for (w in wildcardPackages) {
                    val cand = "$w.$clean"
                    if (tables.resolveClass(cand) != null) return cand
                }
                return null
            }

            fun resolveEnclosingYarnOwners(anchor: Node): List<String> {
                val out = linkedSetOf<String>()
                var cur: Node? = anchor.parentNode.orElse(null)
                while (cur != null) {
                    if (cur is TypeDeclaration<*>) {
                        val fqn = computeTypeDeclFqn(cur, pkg)
                        out.addAll(resolveToYarnOwners(fqn))
                        for (ann in cur.annotations) {
                            if (ann.nameAsString.substringAfterLast('.') != "Mixin") continue
                            fun collect(expr: Expression, isStr: Boolean) {
                                when (expr) {
                                    is ArrayInitializerExpr -> expr.values.forEach { collect(it, isStr) }
                                    is ClassExpr -> {
                                        val tp = expr.type
                                        if (tp is ClassOrInterfaceType) {
                                            resolveYarnTypeFromName(buildTypeChain(tp))?.let { out.add(it.replace('$', '.')) }
                                        }
                                    }
                                    is StringLiteralExpr -> if (isStr) {
                                        val norm = expr.value.trim().removePrefix("L").removeSuffix(";").replace('/', '.').replace('$', '.')
                                        if (norm.isNotEmpty()) out.add(norm)
                                    }
                                }
                            }
                            when (ann) {
                                is SingleMemberAnnotationExpr -> collect(ann.memberValue, false)
                                is NormalAnnotationExpr -> ann.pairs.forEach { p ->
                                    if (p.nameAsString == "value") collect(p.value, false)
                                    else if (p.nameAsString == "targets") collect(p.value, true)
                                }
                            }
                        }
                    }
                    cur = cur.parentNode.orElse(null)
                }
                return out.toList()
            }

            fun resolveTypeNodeAnyFqn(t: ClassOrInterfaceType): String? {
                val fullChain = buildTypeChain(t)
                if (fullChain.contains('.')) {
                    if (tables.resolveClass(fullChain) != null) return fullChain
                    val head = fullChain.substringBefore('.')
                    val tail = fullChain.substringAfter('.')
                    explicitImports[head]?.let { return "$it.$tail" }
                    localDeclaredTypes[head]?.let { return "$it.$tail" }
                } else {
                    resolveAnyTypeFromName(fullChain)?.let { return it }
                    for (anc in resolveEnclosingYarnOwners(t)) {
                        tables.resolveInheritedNestedType(anc, fullChain)?.let { return it }
                    }
                }
                return runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
            }

            fun resolveTypeNodeYarnFqn(t: ClassOrInterfaceType): String? =
                resolveTypeNodeAnyFqn(t)?.takeIf { isKnownYarnOwner(it) }

            fun resolveTypeNodeOrBrigadierCtx(t: ClassOrInterfaceType): String? {
                val rawName = buildTypeChain(t)
                if (rawName == "CommandContext" || rawName == "com.mojang.brigadier.context.CommandContext") {
                    val firstArg = t.typeArguments.orElse(null)?.firstOrNull() as? ClassOrInterfaceType
                    if (firstArg != null) {
                        resolveTypeNodeAnyFqn(firstArg)?.let { return "__brigadier_cmd_ctx__:$it" }
                    }
                }
                return resolveTypeNodeAnyFqn(t)
            }

            lateinit var resolveExprAnyType: (Expression, Int) -> String?

            fun resolveSamParamTypeFromTypeNode(samTypeNode: ClassOrInterfaceType, pIdx: Int): String? {
                val rawChain = buildTypeChain(samTypeNode)
                val samFqn = resolveTypeNodeAnyFqn(samTypeNode)
                    ?: if (!rawChain.contains('.')) {
                        val stdCandidates = listOf(
                            "com.google.gson.JsonSerializer",
                            "com.google.gson.JsonDeserializer",
                            "java.util.function.Consumer",
                            "java.util.function.Predicate",
                            "java.util.function.UnaryOperator",
                            "java.util.function.Function",
                            "java.util.function.ToIntFunction",
                            "java.util.function.ToLongFunction",
                            "java.util.function.ToDoubleFunction",
                            "java.util.function.BiConsumer",
                            "java.util.function.BiPredicate",
                            "java.util.function.BiFunction",
                            "java.util.function.ToIntBiFunction",
                            "java.util.function.ToLongBiFunction",
                            "java.util.function.ToDoubleBiFunction",
                            "java.util.function.BinaryOperator",
                            "java.util.Comparator",
                        )
                        stdCandidates.firstOrNull { fqn ->
                            val fqnPkg = fqn.substringBeforeLast('.')
                            val fqnSimple = fqn.substringAfterLast('.')
                            fqnSimple == rawChain && (explicitImports[rawChain] == fqn || fqnPkg in wildcardPackages)
                        }
                    } else rawChain
                if (samFqn == null) return null
                tables.yarnSamParams[samFqn]?.getOrNull(pIdx)?.let { return it }
                val typeArgs = samTypeNode.typeArguments.orElse(null)?.map { arg ->
                    (arg as? ClassOrInterfaceType)?.let { resolveTypeNodeOrBrigadierCtx(it) }
                } ?: emptyList()
                return when (samFqn) {
                    "com.google.gson.JsonSerializer" -> when (pIdx) {
                        0 -> typeArgs.getOrNull(0)
                        1 -> "java.lang.reflect.Type"
                        2 -> "com.google.gson.JsonSerializationContext"
                        else -> null
                    }
                    "com.google.gson.JsonDeserializer" -> when (pIdx) {
                        0 -> "com.google.gson.JsonElement"
                        1 -> "java.lang.reflect.Type"
                        2 -> "com.google.gson.JsonDeserializationContext"
                        else -> null
                    }
                    "java.util.function.Consumer",
                    "java.util.function.Predicate",
                    "java.util.function.UnaryOperator",
                    "java.util.function.Function",
                    "java.util.function.ToIntFunction",
                    "java.util.function.ToLongFunction",
                    "java.util.function.ToDoubleFunction" -> if (pIdx == 0) typeArgs.getOrNull(0) else null
                    "java.util.function.BiConsumer",
                    "java.util.function.BiPredicate",
                    "java.util.function.BiFunction",
                    "java.util.function.ToIntBiFunction",
                    "java.util.function.ToLongBiFunction",
                    "java.util.function.ToDoubleBiFunction" -> when (pIdx) {
                        0 -> typeArgs.getOrNull(0)
                        1 -> typeArgs.getOrNull(1)
                        else -> null
                    }
                    "java.util.function.BinaryOperator",
                    "java.util.Comparator" -> if (pIdx == 0 || pIdx == 1) typeArgs.getOrNull(0) else null
                    else -> null
                }
            }

            fun findAstVarAnyType(anchor: Node, varName: String, depth: Int): String? {
                if (depth > 8) return null
                var cur: Node? = anchor.parentNode.orElse(null)
                while (true) {
                    val node = cur ?: break
                    if (node is LambdaExpr) {
                        val pIdx = node.parameters.indexOfFirst { it.nameAsString == varName }
                        if (pIdx >= 0) {
                            val p = node.parameters[pIdx]
                            if (p.type is ClassOrInterfaceType) {
                                return resolveTypeNodeOrBrigadierCtx(p.type as ClassOrInterfaceType)
                            }
                            if (p.type is UnknownType) {
                                var lambdaWrapper: Node = node
                                while (lambdaWrapper.parentNode.orElse(null) is EnclosedExpr) {
                                    lambdaWrapper = lambdaWrapper.parentNode.get()
                                }
                                val lambdaParent = lambdaWrapper.parentNode.orElse(null)
                                val explicitSamType = when (lambdaParent) {
                                    is CastExpr -> lambdaParent.type as? ClassOrInterfaceType
                                    is com.github.javaparser.ast.body.VariableDeclarator -> lambdaParent.type as? ClassOrInterfaceType
                                    else -> null
                                }
                                if (explicitSamType != null) {
                                    resolveSamParamTypeFromTypeNode(explicitSamType, pIdx)?.let { return it }
                                }
                                val enclosingCall = lambdaParent as? MethodCallExpr
                                if (enclosingCall != null) {
                                    val argIdx = enclosingCall.arguments.indexOfFirst { it === lambdaWrapper }
                                    if (argIdx >= 0) {
                                        // Brigadier ArgumentBuilder.requires(source -> ...) / executes(context -> ...) / suggests((context, builder) -> ...)
                                        if ((enclosingCall.nameAsString == "requires" || enclosingCall.nameAsString == "executes" || enclosingCall.nameAsString == "suggests") &&
                                            enclosingCall.arguments.size == 1 && pIdx == 0
                                        ) {
                                            var cmdSrcFqn: String? = null
                                            val encMethod = node.findAncestor(MethodDeclaration::class.java).orElse(null)
                                            val retType = encMethod?.type as? ClassOrInterfaceType
                                            val retFirstArg = retType?.typeArguments?.orElse(null)?.firstOrNull() as? ClassOrInterfaceType
                                            if (retFirstArg != null) {
                                                cmdSrcFqn = resolveTypeNodeAnyFqn(retFirstArg)
                                            }
                                            if (cmdSrcFqn == null) {
                                                var curCall: MethodCallExpr? = enclosingCall
                                                while (curCall != null) {
                                                    var chainSc: Expression? = curCall.scope.orElse(null)
                                                    while (chainSc is MethodCallExpr) {
                                                        val scName = chainSc.scope.map { it.toString() }.orElse("")
                                                        if (scName == "CommandManager" && (chainSc.nameAsString == "literal" || chainSc.nameAsString == "argument")) {
                                                            cmdSrcFqn = "net.minecraft.server.command.ServerCommandSource"
                                                            break
                                                        }
                                                        if (scName == "ClientCommandManager" && (chainSc.nameAsString == "literal" || chainSc.nameAsString == "argument")) {
                                                            cmdSrcFqn = "net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource"
                                                            break
                                                        }
                                                        chainSc = chainSc.scope.orElse(null)
                                                    }
                                                    if (cmdSrcFqn != null) break
                                                    curCall = curCall.parentNode.orElse(null) as? MethodCallExpr
                                                }
                                            }
                                            if (cmdSrcFqn != null) {
                                                return if (enclosingCall.nameAsString == "requires") cmdSrcFqn else "__brigadier_cmd_ctx__:$cmdSrcFqn"
                                            }
                                        }
                                        val scExpr = enclosingCall.scope.orElse(null)
                                        // Fabric API Event<Callback>.register((p0, p1, ...) -> ...) resolved via SDK bytecode Field Signature + SAM interface
                                        if (enclosingCall.nameAsString == "register" && enclosingCall.arguments.size == 1 && scExpr is FieldAccessExpr) {
                                            val eventOwnerFqn = resolveAnyTypeFromName(scExpr.scope.toString())
                                            if (eventOwnerFqn != null) {
                                                val local = localEventParams[eventOwnerFqn to scExpr.nameAsString]
                                                if (local != null && local.size == node.parameters.size) {
                                                    local[pIdx]?.takeIf { tables.resolveClass(it) != null }?.let { return it }
                                                }
                                                val evParams = tables.resolveEventRegisterLambdaParamTypes(eventOwnerFqn, scExpr.nameAsString)
                                                if (evParams != null && pIdx < evParams.size) {
                                                    return evParams[pIdx]
                                                }
                                            }
                                        }
                                        val scFqn = scExpr?.let { resolveExprAnyType(it, depth + 1) }
                                        if (scFqn != null) {
                                            // Check direct SDK/Fabric-API class first (e.g. ClientPlayNetworking.registerGlobalReceiver)
                                            tables.resolveMethodLambdaParamTypes(scFqn, enclosingCall.nameAsString, enclosingCall.arguments.size, argIdx)
                                                ?.getOrNull(pIdx)?.let { return it }
                                            for (yOwner in resolveToYarnOwners(scFqn)) {
                                                val lamParams = tables.resolveMethodLambdaParamTypes(yOwner, enclosingCall.nameAsString, enclosingCall.arguments.size, argIdx)
                                                if (lamParams != null && pIdx < lamParams.size) {
                                                    return lamParams[pIdx]
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (node is CallableDeclaration<*>) {
                        val p = node.parameters.firstOrNull { it.nameAsString == varName }
                        if (p != null && p.type is ClassOrInterfaceType) {
                            return resolveTypeNodeOrBrigadierCtx(p.type as ClassOrInterfaceType)
                        }
                    }
                    if (node is com.github.javaparser.ast.stmt.BlockStmt) {
                        for (stmt in node.statements) {
                            for (vd in stmt.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                                if (vd.nameAsString == varName) {
                                    if (vd.type is ClassOrInterfaceType) {
                                        return resolveTypeNodeOrBrigadierCtx(vd.type as ClassOrInterfaceType)
                                    }
                                    if (vd.type is VarType && vd.initializer.isPresent) {
                                        val init = vd.initializer.get()
                                        if (!isInsideAny(anchor, setOf(init)) && anchor !== init) {
                                            return resolveExprAnyType(init, depth + 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (node is TypeDeclaration<*>) {
                        val clsFqn = computeTypeDeclFqn(node, pkg)
                        projectFieldTypes[clsFqn to varName]?.let { return it }
                        for (fd in node.members.filterIsInstance<FieldDeclaration>()) {
                            val vd = fd.variables.firstOrNull { it.nameAsString == varName }
                            if (vd != null && vd.type is ClassOrInterfaceType) {
                                return resolveTypeNodeAnyFqn(vd.type as ClassOrInterfaceType)
                            }
                        }
                        for (yAnc in resolveToYarnOwners(clsFqn)) {
                            tables.resolveFieldType(yAnc, varName)?.let { return it }
                        }
                    }
                    cur = node.parentNode.orElse(null)
                }
                return null
            }

            fun resolveFieldGenericTypeArg(expr: Expression): String? {
                return when (expr) {
                    is FieldAccessExpr -> {
                        val scType = resolveExprAnyType(expr.scope, 2) ?: return null
                        projectFieldFirstTypeArg[scType to expr.nameAsString]
                            ?: resolveToYarnOwners(scType).firstNotNullOfOrNull { yOwner ->
                                tables.yarnFieldGenericFirstArg[yOwner to expr.nameAsString]
                            }
                    }
                    is NameExpr -> {
                        val encTd = expr.findAncestor(TypeDeclaration::class.java).orElse(null)
                        val encFqn = encTd?.let { computeTypeDeclFqn(it, pkg) }
                        if (encFqn != null) projectFieldFirstTypeArg[encFqn to expr.nameAsString]?.let { return it }
                        staticMemberImports[expr.nameAsString]?.let { owner ->
                            projectFieldFirstTypeArg[owner to expr.nameAsString]
                                ?: resolveToYarnOwners(owner).firstNotNullOfOrNull { yOwner ->
                                    tables.yarnFieldGenericFirstArg[yOwner to expr.nameAsString]
                                }
                        }
                    }
                    else -> null
                }
            }

            resolveExprAnyType = fun(expr: Expression, depth: Int): String? {
                if (depth > 8) return null
                when (expr) {
                    is EnclosedExpr -> return resolveExprAnyType(expr.inner, depth + 1)
                    is CastExpr -> if (expr.type is ClassOrInterfaceType) return resolveTypeNodeAnyFqn(expr.type as ClassOrInterfaceType)
                    is ObjectCreationExpr -> return resolveTypeNodeAnyFqn(expr.type)
                    is ThisExpr -> {
                        val encTd = expr.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return null
                        val fqn = computeTypeDeclFqn(encTd, pkg)
                        if (resolveToYarnOwners(fqn).isNotEmpty()) return fqn
                        return resolveEnclosingYarnOwners(expr).firstOrNull() ?: fqn
                    }
                    is SuperExpr -> {
                        val encCls = expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
                        return encCls.extendedTypes.firstOrNull()?.let { resolveTypeNodeAnyFqn(it) }
                    }
                    is NameExpr -> {
                        findAstVarAnyType(expr, expr.nameAsString, depth + 1)?.let { return it }
                        staticMemberImports[expr.nameAsString]?.let { owner ->
                            projectFieldTypes[owner to expr.nameAsString]?.let { return it }
                            for (yOwner in resolveToYarnOwners(owner)) {
                                tables.resolveFieldType(yOwner, expr.nameAsString)?.let { return it }
                            }
                        }
                        resolveAnyTypeFromName(expr.nameAsString)?.let { return it }
                    }
                    is FieldAccessExpr -> {
                        val staticChain = extractStaticChain(expr)
                        if (staticChain != null) {
                            resolveYarnTypeFromName(staticChain)?.takeIf { tables.resolveClass(it) != null }?.let { return it }
                            resolveAnyTypeFromName(staticChain)?.takeIf { it in projectClassParents || tables.resolveClass(it) != null }?.let { return it }
                        }
                        val scType = resolveExprAnyType(expr.scope, depth + 1)
                        if (scType != null) {
                            projectFieldTypes[scType to expr.nameAsString]?.let { return it }
                            for (yOwner in resolveToYarnOwners(scType)) {
                                tables.resolveFieldType(yOwner, expr.nameAsString)?.let { return it }
                            }
                        }
                    }
                    is MethodCallExpr -> {
                        val scName = expr.scope.map { it.toString() }.orElse("")
                        if (expr.nameAsString == "builder" && expr.arguments.isEmpty() && scName == "FabricItemGroup") {
                            return "net.minecraft.item.ItemGroup.Builder"
                        }
                        if (expr.nameAsString == "register" && expr.arguments.size == 3 && scName == "Registry") {
                            resolveExprAnyType(expr.arguments[2], depth + 1)?.let { return it }
                        }
                        if (expr.nameAsString == "getOrDefault" && expr.arguments.size == 2) {
                            resolveExprAnyType(expr.arguments[1], depth + 1)?.let { return it }
                        }
                        if (expr.nameAsString == "orElse" && expr.arguments.size == 1) {
                            resolveExprAnyType(expr.arguments[0], depth + 1)?.let { return it }
                        }
                        if (expr.nameAsString == "requireNonNull" && expr.arguments.size in 1..2 &&
                            (scName == "Objects" || scName == "java.util.Objects")
                        ) {
                            resolveExprAnyType(expr.arguments[0], depth + 1)?.let { return it }
                        }
                        if (expr.nameAsString == "get" && expr.arguments.size == 1) {
                            val arg0 = expr.arguments[0]
                            if (arg0 is FieldAccessExpr) {
                                val ownerFqn = resolveAnyTypeFromName(arg0.scope.toString())
                                if (ownerFqn != null) {
                                    for (yOwner in resolveToYarnOwners(ownerFqn)) {
                                        tables.yarnFieldGenericFirstArg[yOwner to arg0.nameAsString]?.let { return it }
                                    }
                                }
                            }
                            val scExpr = expr.scope.orElse(null)
                            if (scExpr != null) {
                                val recType = resolveExprAnyType(scExpr, depth + 1)
                                val isSingleArgContainer = recType != null && (
                                    tables.isSubtypeOrEqual(recType, setOf("net.minecraft.registry.Registry")) ||
                                        recType.endsWith("Registry") ||
                                        recType == "java.util.List" ||
                                        recType == "java.util.ArrayList"
                                    )
                                if (isSingleArgContainer) {
                                    resolveFieldGenericTypeArg(scExpr)?.let { return it }
                                }
                            }
                        }
                        val scType = if (expr.scope.isPresent) {
                            resolveExprAnyType(expr.scope.get(), depth + 1)
                        } else {
                            expr.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { computeTypeDeclFqn(it, pkg) }
                        }
                        if (scType != null) {
                            if (expr.nameAsString == "getSource" && expr.arguments.isEmpty() && scType.startsWith("__brigadier_cmd_ctx__:")) {
                                return scType.removePrefix("__brigadier_cmd_ctx__:")
                            }
                            // Project-declared method & record-accessor return type lookup (BFS across project hierarchy; fail-closed if ambiguous)
                            val projQueue = ArrayDeque<String>()
                            val projVisited = hashSetOf<String>()
                            projQueue.add(scType)
                            if (expr.scope.isEmpty) {
                                staticMemberImports[expr.nameAsString]?.let { projQueue.add(it) }
                            }
                            while (projQueue.isNotEmpty()) {
                                val curOwner = projQueue.removeFirst()
                                if (!projVisited.add(curOwner)) continue
                                val rets = projectMethodReturnTypes[Triple(curOwner, expr.nameAsString, expr.arguments.size)]
                                if (rets != null) {
                                    if (rets.size == 1) return rets.single()
                                    break
                                }
                                projectClassParents[curOwner]?.forEach { p ->
                                    if (p !in projVisited) projQueue.add(p)
                                }
                            }
                            if ((expr.nameAsString == "get" || expr.nameAsString == "getOrDefault") && expr.arguments.isNotEmpty()) {
                                resolveFieldGenericTypeArg(expr.arguments[0])?.let { return it }
                            }
                            // Check direct SDK/Fabric-API owner return type (e.g. ClientPlayNetworking.Context#client() -> MinecraftClient)
                            tables.resolveMethodReturnType(scType, expr.nameAsString, expr.arguments.size)?.let { return it }
                            for (yOwner in resolveToYarnOwners(scType)) {
                                tables.resolveMethodReturnType(yOwner, expr.nameAsString, expr.arguments.size)?.let { return it }
                            }
                        }
                    }
                }
                return runCatching { expr.calculateResolvedType().describe().substringBefore('<') }.getOrNull()
            }

            fun resolveExprYarnType(expr: Expression): String? {
                val raw = resolveExprAnyType(expr, 0) ?: return null
                return resolveToYarnOwners(raw).firstOrNull()
            }

            fun resolveMixinTargets(td: TypeDeclaration<*>): Set<String> {
                val out = linkedSetOf<String>()
                for (ann in td.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    if (annSimple != "Mixin") continue
                    fun collect(expr: Expression, isStringTarget: Boolean) {
                        when (expr) {
                            is ArrayInitializerExpr -> expr.values.forEach { collect(it, isStringTarget) }
                            is ClassExpr -> {
                                val type = expr.type
                                if (type is ClassOrInterfaceType) {
                                    resolveTypeNodeYarnFqn(type)?.let { out.add(it.replace('$', '.')) }
                                }
                            }
                            is StringLiteralExpr -> {
                                if (isStringTarget) {
                                    val norm = expr.value.trim().removePrefix("L").removeSuffix(";").replace('/', '.').replace('$', '.')
                                    if (norm.isNotEmpty()) out.add(norm)
                                }
                            }
                        }
                    }
                    when (ann) {
                        is SingleMemberAnnotationExpr -> collect(ann.memberValue, false)
                        is NormalAnnotationExpr -> {
                            for (p in ann.pairs) {
                                when (p.nameAsString) {
                                    "value" -> collect(p.value, false)
                                    "targets" -> collect(p.value, true)
                                }
                            }
                        }
                    }
                }
                return out
            }

            fun isMixinAnnotation(annotation: AnnotationExpr, simple: String): Boolean {
                val pkgName = "org.spongepowered.asm.mixin"
                val qualified = "$pkgName.$simple"
                if (annotation.nameAsString == qualified) return true
                if (annotation.nameAsString != simple || simple in localDeclaredTypeNames) return false
                val imported = explicitImports[simple]
                return if (imported != null) imported == qualified else pkgName in wildcardPackages
            }

            // =========================================================================
            // PHASE 1: MethodCallExpr renames (BEFORE mutating imports/types!)
            // =========================================================================
            val pendingMethodRenames = mutableListOf<Pair<MethodCallExpr, String>>()
            val boundFields = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<FieldAccessExpr, Boolean>())
            val boundCalls = mutableListOf<Pair<MethodCallExpr, Fabric1211BoundFieldCall.Rename>>()
            val pendingEntityBuilderBuildNull = mutableListOf<MethodCallExpr>()
            // A Mixin can shadow just one overload. The other target SDK overloads are not
            // Java members of this class, even when their arity equals an expanded call's.
            val shadowVarargCalls = java.util.IdentityHashMap<MethodCallExpr, Int>()
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val oldName = call.nameAsString
                val scopeOpt = call.scope
                val boundCall = Fabric1211BoundFieldCall.inspect(call, tables) { owner, method, descriptor ->
                    (method to descriptor) in sdk.getTargetClassMethodInvokes(owner)
                }
                when (boundCall) {
                    is Fabric1211BoundFieldCall.Rename -> {
                        boundFields.add(boundCall.field)
                        boundCalls.add(call to boundCall)
                        continue
                    }
                    is Fabric1211BoundFieldCall.Refuse -> {
                        exec.match("f2n.1211.mapping.refusal-ambiguous-member", javaFile, call.begin.map { it.line }.orElse(1))
                            .refuse("AMBIGUOUS_TARGET: ${boundCall.reason}.")
                        continue
                    }
                    null -> Unit
                }
                if (scopeOpt.isEmpty || scopeOpt.get().isThisExpr && scopeOpt.get().asThisExpr().typeName.isEmpty) {
                    val enclosing = call.findAncestor(TypeDeclaration::class.java).orElse(null)
                    // A target's methods are not inherited by the Mixin. In particular a
                    // same-arity @Unique helper can have a different parameter descriptor.
                    if (enclosing is ClassOrInterfaceDeclaration && enclosing.annotations.any { isMixinAnnotation(it, "Mixin") }) {
                        val local = enclosing.getMethodsByName(oldName).filter {
                            it.parameters.size == call.arguments.size ||
                                it.parameters.lastOrNull()?.isVarArgs == true && call.arguments.size >= it.parameters.size - 1
                        }
                        if (local.any { it.annotations.any { ann -> isMixinAnnotation(ann, "Unique") } } &&
                            resolveMixinTargets(enclosing).any {
                                tables.resolveMethodDetailed(it, oldName, arity = call.arguments.size) !is FabricToNeoForge1211SdkContext.MemberResolution.NotFound
                            }
                        ) {
                            val helper = local.singleOrNull()
                            val resolvedOwner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                            val line = call.begin.map { it.line }.orElse(1)
                            if (helper == null || helper.parameters.any { it.isVarArgs } ||
                                helper.annotations.any { it.name.identifier in setOf("Shadow", "Overwrite", "Override") } ||
                                resolvedOwner != computeTypeDeclFqn(enclosing, pkg)
                            ) {
                                exec.match("f2n.1211.mapping.refusal-ambiguous-member", javaFile, line)
                                    .refuse("AMBIGUOUS_TARGET: Cannot prove local @Unique binding for '$oldName'.")
                            } else {
                                exec.match("f2n.1211.mapping.mixin-unique-call", javaFile, line).accept()
                            }
                            continue
                        }
                    }
                    if (enclosing is ClassOrInterfaceDeclaration && enclosing.extendedTypes.isEmpty() &&
                        enclosing.implementedTypes.isEmpty() && enclosing.annotations.any { it.name.identifier == "Mixin" } &&
                        oldName !in staticMemberImports
                    ) {
                        val local = enclosing.getMethodsByName(oldName).singleOrNull()
                        if (local != null && local.parameters.lastOrNull()?.isVarArgs == true &&
                            local.annotations.any { it.name.identifier == "Shadow" } &&
                            call.arguments.size >= local.parameters.size - 1 && resolveMixinTargets(enclosing).isNotEmpty()
                        ) {
                            shadowVarargCalls[call] = local.parameters.size
                            continue // Phase 5 resolves this call with its declaration.
                        }
                    }
                }
                val candidateOwners: List<String> = run {
                    val solverOwner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    if (solverOwner != null && isKnownYarnOwner(solverOwner)) return@run listOf(solverOwner)
                    if (scopeOpt.isPresent) {
                        val sc = scopeOpt.get()
                        if (sc is ThisExpr || sc is SuperExpr) {
                            val encOwners = resolveEnclosingYarnOwners(call)
                            if (encOwners.isNotEmpty()) return@run encOwners
                        }
                        val scRaw = resolveExprAnyType(sc, 0)
                        if (scRaw != null) {
                            val yOwners = resolveToYarnOwners(scRaw)
                            if (yOwners.isNotEmpty()) return@run yOwners
                        }
                    } else {
                        val staticOwner = staticMemberImports[oldName]
                        if (staticOwner != null && isKnownYarnOwner(staticOwner)) return@run listOf(staticOwner)
                        val encOwners = resolveEnclosingYarnOwners(call)
                        if (encOwners.isNotEmpty()) return@run encOwners
                    }
                    emptyList()
                }
                if (candidateOwners.isEmpty()) continue
                // Fabric Yarn 1.21.1 EntityType.Builder.build() (0-arg) -> Mojang 1.21.1 EntityType.Builder.build(null)
                if (oldName == "build" && call.arguments.isEmpty() &&
                    candidateOwners.any { "net.minecraft.entity.EntityType.Builder" in tables.ancestorsOf(it) }
                ) {
                    pendingEntityBuilderBuildNull.add(call)
                    continue
                }
                val argTypes = call.arguments.map { arg ->
                    when {
                        arg.isNullLiteralExpr -> "null"
                        arg.isBooleanLiteralExpr -> "boolean"
                        arg.isCharLiteralExpr -> "char"
                        arg.isStringLiteralExpr -> "java.lang.String"
                        arg.isIntegerLiteralExpr -> "int"
                        arg.isLongLiteralExpr -> "long"
                        arg.isDoubleLiteralExpr -> {
                            val raw = arg.asDoubleLiteralExpr().value
                            if (raw.endsWith("f") || raw.endsWith("F")) "float" else "double"
                        }
                        else -> runCatching { arg.calculateResolvedType().describe().substringBefore('<') }.getOrNull()
                            ?: resolveExprYarnType(arg)
                    }
                }
                for (ownerFqn in candidateOwners) {
                    when (val res = tables.resolveMethodDetailed(ownerFqn, oldName, arity = call.arguments.size, argTypesDot = argTypes)) {
                        is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> {
                            if (res.mojangName != oldName) {
                                pendingMethodRenames.add(call to res.mojangName)
                            }
                            break
                        }
                        is FabricToNeoForge1211SdkContext.MemberResolution.Ambiguous -> {
                            val line = call.begin.map { it.line }.orElse(1)
                            exec.match("f2n.1211.mapping.refusal-ambiguous-member", javaFile, line)
                                .refuse("AMBIGUOUS_TARGET: Overloaded Yarn method '$ownerFqn#$oldName(${call.arguments.size} args)' maps to multiple Mojang names ${res.candidates.sorted()}.")
                            break
                        }
                        is FabricToNeoForge1211SdkContext.MemberResolution.NotFound -> {}
                    }
                }
            }

            // =========================================================================
            // PHASE 2: FieldAccessExpr & NameExpr field renames
            // =========================================================================
            val pendingFieldRenames = mutableListOf<Pair<FieldAccessExpr, String>>()
            val pendingNameFieldRenames = mutableListOf<Pair<NameExpr, String>>()

            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (fa in boundFields) continue
                val chain = extractStaticChain(fa)
                // Do not treat fully-qualified class names (net.minecraft.util.Identifier) as field accesses!
                if (chain != null && tables.resolveClass(chain) != null) continue
                val oldName = fa.nameAsString
                val ownerFqn: String? = run {
                    val resolved = runCatching { fa.resolve() }.getOrNull()
                    if (resolved != null && resolved.isField) {
                        val dt = runCatching { resolved.asField().declaringType().qualifiedName }.getOrNull()
                        if (dt != null && isKnownYarnOwner(dt)) return@run dt
                    }
                    val scType = resolveExprYarnType(fa.scope)
                    if (scType != null && isKnownYarnOwner(scType)) return@run scType
                    null
                }
                if (ownerFqn == null) continue
                when (val res = tables.resolveFieldDetailed(ownerFqn, oldName)) {
                    is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> {
                        if (res.mojangName != oldName) pendingFieldRenames.add(fa to res.mojangName)
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.Ambiguous -> {
                        val line = fa.begin.map { it.line }.orElse(1)
                        exec.match("f2n.1211.mapping.refusal-ambiguous-member", javaFile, line)
                            .refuse("AMBIGUOUS_TARGET: Yarn field '$ownerFqn#$oldName' maps to multiple Mojang names ${res.candidates.sorted()}.")
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.NotFound -> {}
                }
            }

            for (ne in cu.findAll(NameExpr::class.java)) {
                val oldName = ne.nameAsString
                val ownerFqn: String? = run {
                    val resolved = runCatching { ne.resolve() }.getOrNull()
                    if (resolved != null && resolved.isField) {
                        val dt = runCatching { resolved.asField().declaringType().qualifiedName }.getOrNull()
                        if (dt != null && isKnownYarnOwner(dt)) return@run dt
                    }
                    val staticOwner = staticMemberImports[oldName]
                    if (staticOwner != null && isKnownYarnOwner(staticOwner)) return@run staticOwner
                    null
                }
                if (ownerFqn == null) continue
                when (val res = tables.resolveFieldDetailed(ownerFqn, oldName)) {
                    is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> {
                        if (res.mojangName != oldName) pendingNameFieldRenames.add(ne to res.mojangName)
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.Ambiguous -> {
                        val line = ne.begin.map { it.line }.orElse(1)
                        exec.match("f2n.1211.mapping.refusal-ambiguous-member", javaFile, line)
                            .refuse("AMBIGUOUS_TARGET: Yarn field '$ownerFqn#$oldName' maps to multiple Mojang names ${res.candidates.sorted()}.")
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.NotFound -> {}
                }
            }

            // =========================================================================
            // PHASE 3: MethodReferenceExpr renames (e.g. MathHelper::floor, Identifier::of)
            // =========================================================================
            val pendingMethodRefRenames = mutableListOf<Pair<MethodReferenceExpr, String>>()
            for (mr in cu.findAll(MethodReferenceExpr::class.java)) {
                val oldName = mr.identifier
                if (oldName == "new") continue
                val ownerFqn = resolveExprYarnType(mr.scope)?.takeIf { isKnownYarnOwner(it) } ?: continue
                when (val res = tables.resolveMethodDetailed(ownerFqn, oldName)) {
                    is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> {
                        if (res.mojangName != oldName) pendingMethodRefRenames.add(mr to res.mojangName)
                    }
                    else -> {}
                }
            }

            // =========================================================================
            // PHASE 4: Override MethodDeclaration renames on MC subclasses/implementations
            // =========================================================================
            val pendingOverrideRenames = mutableListOf<Pair<MethodDeclaration, String>>()
            for (md in cu.findAll(MethodDeclaration::class.java)) {
                val parent = md.parentNode.orElse(null)
                val superFqns = linkedSetOf<String>()
                when (parent) {
                    is ClassOrInterfaceDeclaration -> {
                        if (resolveMixinTargets(parent).isNotEmpty()) {
                            val mixinHandlerAnns = setOf(
                                "Shadow", "Overwrite", "Accessor", "Invoker", "Inject", "Redirect", "Unique",
                                "ModifyArg", "ModifyArgs", "ModifyConstant", "ModifyExpressionValue",
                                "ModifyReturnValue", "ModifyVariable", "WrapOperation", "WrapWithCondition",
                                "WrapMethod", "ModifyReceiver", "Definition",
                            )
                            val mdAnnNames = md.annotations.map { it.nameAsString.substringAfterLast('.') }.toSet()
                            if ("Override" !in mdAnnNames || mdAnnNames.any { it in mixinHandlerAnns }) continue
                        }
                        for (sup in parent.extendedTypes + parent.implementedTypes) {
                            resolveTypeNodeAnyFqn(sup)?.let { superFqns.addAll(resolveToYarnOwners(it)) }
                        }
                    }
                    is RecordDeclaration -> {
                        for (sup in parent.implementedTypes) {
                            resolveTypeNodeAnyFqn(sup)?.let { superFqns.addAll(resolveToYarnOwners(it)) }
                        }
                    }
                    is ObjectCreationExpr -> {
                        resolveTypeNodeAnyFqn(parent.type)?.let { superFqns.addAll(resolveToYarnOwners(it)) }
                    }
                }
                if (superFqns.isEmpty()) continue
                val paramTypes = md.parameters.map { p ->
                    val pt = p.type
                    if (pt is ClassOrInterfaceType) resolveTypeNodeYarnFqn(pt) ?: pt.nameAsString
                    else pt.asString()
                }
                for (sup in superFqns) {
                    val res = tables.resolveMethodDetailed(sup, md.nameAsString, arity = md.parameters.size, argTypesDot = paramTypes)
                    if (res is FabricToNeoForge1211SdkContext.MemberResolution.Unique && res.mojangName != md.nameAsString) {
                        pendingOverrideRenames.add(md to res.mojangName)
                        break
                    }
                }
            }

            // =========================================================================
            // PHASE 5: @Mixin @Shadow / @Accessor / @Invoker / @Inject / @At remapping
            // =========================================================================
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val mixinTargets = resolveMixinTargets(td)
                if (mixinTargets.isEmpty()) continue

                fun extractConstString(expr: Expression): String? = when (expr) {
                    is StringLiteralExpr -> expr.value
                    is EnclosedExpr -> extractConstString(expr.inner)
                    is com.github.javaparser.ast.expr.BinaryExpr ->
                        if (expr.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS) {
                            val l = extractConstString(expr.left)
                            val r = extractConstString(expr.right)
                            if (l != null && r != null) l + r else null
                        } else null
                    else -> null
                }
                fun collectAnnotationStringExprs(expr: Expression): List<Expression> = when (expr) {
                    is ArrayInitializerExpr -> expr.values.toList()
                    else -> listOf(expr)
                }

                // 5a. Remap string targets in @Mixin(targets = "...") preserving JVM binary '$' for inner/anonymous classes
                for (ann in td.annotations) {
                    if (ann.nameAsString.substringAfterLast('.') != "Mixin") continue
                    if (ann is NormalAnnotationExpr) {
                        for (pair in ann.pairs) {
                            if (pair.nameAsString == "targets") {
                                for (strExpr in collectAnnotationStringExprs(pair.value)) {
                                    val raw = extractConstString(strExpr)?.trim() ?: continue
                                    val isDesc = raw.startsWith("L") && raw.endsWith(";") && raw.length > 2
                                    val innerRaw = if (isDesc) raw.substring(1, raw.length - 1) else raw
                                    val slash = isDesc || innerRaw.contains('/')
                                    val mappedBinary = tables.resolveBinaryClass(innerRaw)
                                    if (mappedBinary != null) {
                                        val formatted = if (slash) mappedBinary else mappedBinary.replace('/', '.')
                                        val replacement = if (isDesc) "L$formatted;" else formatted
                                        if (replacement != raw) {
                                            val line = strExpr.begin.map { it.line }.orElse(1)
                                            if (strExpr is StringLiteralExpr) strExpr.setString(replacement)
                                            else strExpr.replace(StringLiteralExpr(replacement))
                                            changes.add(Change(javaFile, line, "Remap @Mixin targets string '$raw' -> '$replacement'", raw, replacement, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                                            exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                                            fileModified = true
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 5b. Remap @Shadow fields & methods + internal references inside this mixin class (arity-aware for overloaded @Shadow methods!)
                val renamedShadowFields = linkedMapOf<String, String>()
                val renamedShadowMethodsByArity = linkedMapOf<Pair<String, Int>, MutableSet<String>>()
                val unrenamedShadowMethodNames = linkedSetOf<String>()
                for (member in td.members) {
                    if (member is FieldDeclaration && member.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" }) {
                        for (v in member.variables) {
                            val oldName = v.nameAsString
                            val mapped = mixinTargets.mapNotNull { tables.resolveField(it, oldName) }.distinct()
                            if (mapped.size == 1 && mapped.single() != oldName) {
                                val newName = mapped.single()
                                val line = v.begin.map { it.line }.orElse(1)
                                renamedShadowFields[oldName] = newName
                                v.setName(newName)
                                changes.add(Change(javaFile, line, "Remap @Shadow field '$oldName' -> '$newName'", oldName, newName, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                                exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                                fileModified = true
                            }
                        }
                    } else if (member is MethodDeclaration && member.annotations.any {
                            val annSimple = it.nameAsString.substringAfterLast('.')
                            annSimple == "Shadow" || annSimple == "Overwrite"
                        }
                    ) {
                        val isOverwrite = member.annotations.any { it.nameAsString.substringAfterLast('.') == "Overwrite" }
                        val annLabel = if (isOverwrite) "@Overwrite" else "@Shadow"
                        val oldName = member.nameAsString
                        val paramTypes = member.parameters.map { p ->
                            val pt = p.type
                            if (pt is ClassOrInterfaceType) resolveTypeNodeYarnFqn(pt) ?: pt.nameAsString
                            else pt.asString()
                        }
                        val mapped = mutableListOf<String>()
                        var sawAmbiguous = false
                        for (tOwner in mixinTargets) {
                            when (val r = tables.resolveMethodDetailed(tOwner, oldName, arity = member.parameters.size, argTypesDot = paramTypes)) {
                                is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> mapped.add(r.mojangName)
                                is FabricToNeoForge1211SdkContext.MemberResolution.Ambiguous -> sawAmbiguous = true
                                is FabricToNeoForge1211SdkContext.MemberResolution.NotFound -> {}
                            }
                        }
                        val distinctMapped = mapped.distinct()
                        if (isOverwrite && (sawAmbiguous || distinctMapped.size > 1)) {
                            val line = member.begin.map { it.line }.orElse(1)
                            exec.match("f2n.1211.mapping.refusal-ambiguous-member", javaFile, line)
                                .refuse("AMBIGUOUS_TARGET: Mixin @Overwrite method '$oldName' has ambiguous Mojang target on $mixinTargets.")
                        } else if (distinctMapped.size == 1 && distinctMapped.single() != oldName) {
                            val newName = distinctMapped.single()
                            val line = member.begin.map { it.line }.orElse(1)
                            renamedShadowMethodsByArity.getOrPut(oldName to member.parameters.size) { linkedSetOf() }.add(newName)
                            member.setName(newName)
                            changes.add(Change(javaFile, line, "Remap $annLabel method '$oldName' -> '$newName'", oldName, newName, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                            exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                            fileModified = true
                        } else {
                            unrenamedShadowMethodNames.add(oldName)
                        }
                    } else if (member is MethodDeclaration) {
                        // 5c. @Accessor and @Invoker annotations
                        val accAnn = member.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Accessor" }
                        if (accAnn != null && remapAccessorAnnotation(accAnn, member, mixinTargets, tables, javaFile, changes, exec)) {
                            fileModified = true
                        }
                        val invAnn = member.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" }
                        if (invAnn != null && remapInvokerAnnotation(invAnn, member, mixinTargets, tables, javaFile, changes, exec)) {
                            fileModified = true
                        }
                    }
                }
                if (renamedShadowFields.isNotEmpty()) {
                    for (ne in td.findAll(NameExpr::class.java)) {
                        if (ne.findAncestor(TypeDeclaration::class.java).orElse(null) !== td) continue
                        val mapped = renamedShadowFields[ne.nameAsString] ?: continue
                        if (isShadowedByLocalParamOrVar(ne, ne.nameAsString, td)) continue
                        ne.setName(mapped)
                        fileModified = true
                    }
                    for (fa in td.findAll(FieldAccessExpr::class.java)) {
                        if (fa.findAncestor(TypeDeclaration::class.java).orElse(null) !== td) continue
                        if (fa.scope.isThisExpr) {
                            val mapped = renamedShadowFields[fa.nameAsString] ?: continue
                            fa.setName(mapped)
                            fileModified = true
                        }
                    }
                }
                if (renamedShadowMethodsByArity.isNotEmpty()) {
                    for (mc in td.findAll(MethodCallExpr::class.java)) {
                        if (mc.findAncestor(TypeDeclaration::class.java).orElse(null) !== td) continue
                        if (mc.scope.isEmpty || mc.scope.map { it.isThisExpr }.orElse(false)) {
                            val declaredArity = shadowVarargCalls[mc] ?: mc.arguments.size
                            val cands = renamedShadowMethodsByArity[mc.nameAsString to declaredArity] ?: continue
                            if (cands.size == 1) {
                                mc.setName(cands.single())
                                fileModified = true
                            }
                        }
                    }
                    for (mr in td.findAll(MethodReferenceExpr::class.java)) {
                        if (mr.findAncestor(TypeDeclaration::class.java).orElse(null) !== td) continue
                        if (mr.identifier in unrenamedShadowMethodNames) continue
                        val cands = renamedShadowMethodsByArity.entries
                            .filter { it.key.first == mr.identifier }
                            .flatMap { it.value }
                            .distinct()
                        if (cands.size == 1) {
                            mr.setIdentifier(cands.single())
                            fileModified = true
                        }
                    }
                }

                // 5d. Remap Mixin @Inject/@Redirect/... `method` and @At `target` selector strings (including '+' concatenated string expressions!)
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    if (annSimple in MIXIN_METHOD_SELECTOR_ANNOTATIONS && ann is NormalAnnotationExpr) {
                        for (pair in ann.pairs) {
                            if (pair.nameAsString == "method") {
                                for (strExpr in collectAnnotationStringExprs(pair.value)) {
                                    val oldVal = extractConstString(strExpr) ?: continue
                                    val remapped = tables.remapMixinSelector(oldVal, mixinTargets) ?: continue
                                    val line = strExpr.begin.map { it.line }.orElse(1)
                                    if (strExpr is StringLiteralExpr) strExpr.setString(remapped)
                                    else strExpr.replace(StringLiteralExpr(remapped))
                                    changes.add(Change(javaFile, line, "Remap Mixin @$annSimple method selector '$oldVal' -> '$remapped'", oldVal, remapped, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                                    fileModified = true
                                }
                            }
                        }
                    } else if (annSimple == "At" && ann is NormalAnnotationExpr) {
                        for (pair in ann.pairs) {
                            if (pair.nameAsString == "target") {
                                for (strExpr in collectAnnotationStringExprs(pair.value)) {
                                    val oldVal = extractConstString(strExpr) ?: continue
                                    val remapped = tables.remapMixinSelector(oldVal, mixinTargets) ?: continue
                                    val line = strExpr.begin.map { it.line }.orElse(1)
                                    if (strExpr is StringLiteralExpr) strExpr.setString(remapped)
                                    else strExpr.replace(StringLiteralExpr(remapped))
                                    changes.add(Change(javaFile, line, "Remap Mixin @At target '$oldVal' -> '$remapped'", oldVal, remapped, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                                    fileModified = true
                                }
                            }
                        }
                    }
                }
            }

            // Apply queued member renames
            for ((call, plan) in boundCalls) {
                val field = plan.field
                val old = "${field.nameAsString}.${call.nameAsString}"
                val replacement = "${plan.fieldName}.${plan.methodName}"
                if (old == replacement) continue
                val line = call.begin.map { it.line }.orElse(1)
                field.setName(plan.fieldName)
                call.setName(plan.methodName)
                changes.add(Change(javaFile, line, "Map field call on a bounded parameter", old, replacement, Confidence.HIGH, Fabric1211BoundFieldCall.RULE))
                exec.match(Fabric1211BoundFieldCall.RULE, javaFile, line).accept()
                fileModified = true
            }
            for ((call, mapped) in pendingMethodRenames) {
                val old = call.nameAsString
                val line = call.begin.map { it.line }.orElse(1)
                call.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn method '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.method-rename"))
                exec.match("f2n.1211.mapping.method-rename", javaFile, line).accept()
                fileModified = true
            }
            for (call in pendingEntityBuilderBuildNull) {
                val line = call.begin.map { it.line }.orElse(1)
                call.addArgument(StringLiteralExpr(""))
                changes.add(Change(javaFile, line, "Add empty DataFixer id to EntityType.Builder.build(\"\")", "EntityType.Builder.build()", "EntityType.Builder.build(\"\")", Confidence.HIGH, "f2n.1211.mapping.entity-builder-build-null"))
                exec.match("f2n.1211.mapping.entity-builder-build-null", javaFile, line).accept()
                fileModified = true
            }
            for ((fa, mapped) in pendingFieldRenames) {
                val old = fa.nameAsString
                val line = fa.begin.map { it.line }.orElse(1)
                fa.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn field '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.field-rename"))
                exec.match("f2n.1211.mapping.field-rename", javaFile, line).accept()
                fileModified = true
            }
            for ((ne, mapped) in pendingNameFieldRenames) {
                val old = ne.nameAsString
                val line = ne.begin.map { it.line }.orElse(1)
                ne.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn field '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.field-rename"))
                exec.match("f2n.1211.mapping.field-rename", javaFile, line).accept()
                fileModified = true
            }
            for ((mr, mapped) in pendingMethodRefRenames) {
                val old = mr.identifier
                val line = mr.begin.map { it.line }.orElse(1)
                mr.setIdentifier(mapped)
                changes.add(Change(javaFile, line, "Map Yarn method ref '::$old' -> Mojang '::$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.method-ref-rename"))
                exec.match("f2n.1211.mapping.method-ref-rename", javaFile, line).accept()
                fileModified = true
            }
            for ((md, mapped) in pendingOverrideRenames) {
                val old = md.nameAsString
                val line = md.begin.map { it.line }.orElse(1)
                md.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn override '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.override-rename"))
                exec.match("f2n.1211.mapping.override-rename", javaFile, line).accept()
                fileModified = true
            }

            // =========================================================================
            // PHASE 6: Rewrite Type References, Static Qualifiers, and Imports
            // =========================================================================
            val importedYarnToMoj = linkedMapOf<String, String>()
            val simpleNameToYarn = linkedMapOf<String, String>()
            val extraMojImports = linkedSetOf<String>()
            val mustFullyQualifySimpleToMoj = linkedMapOf<String, String>()

            val nonMcImportSimples = cu.imports
                .filter { !it.isStatic && !it.isAsterisk && tables.resolveClass(it.nameAsString) == null }
                .map { it.nameAsString.substringAfterLast('.') }
                .toSet()
            val claimedMojSimples = linkedSetOf<String>()

            for (imp in cu.imports.toList()) {
                val impName = imp.nameAsString
                if (imp.isAsterisk) continue
                if (imp.isStatic) {
                    val lastDot = impName.lastIndexOf('.')
                    if (lastDot <= 0) continue
                    val owner = impName.substring(0, lastDot)
                    val member = impName.substring(lastDot + 1)
                    val mojOwner = tables.resolveClass(owner)
                    val mojMember = tables.resolveField(owner, member) ?: tables.resolveMethod(owner, member)
                    val newOwner = mojOwner ?: owner
                    val newMember = mojMember ?: member
                    val newImp = "$newOwner.$newMember"
                    if (newImp != impName) {
                        val line = imp.begin.map { it.line }.orElse(1)
                        imp.setName(newImp)
                        changes.add(Change(javaFile, line, "Map Yarn static import -> Mojang", impName, newImp, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                        exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                        fileModified = true
                    }
                    continue
                }
                val moj = tables.resolveClass(impName) ?: continue
                val oldSimple = impName.substringAfterLast('.')
                val newSimple = moj.substringAfterLast('.')
                importedYarnToMoj[impName] = moj
                simpleNameToYarn[oldSimple] = impName

                val collidesWithLocal = newSimple != oldSimple && newSimple in localDeclaredTypeNames
                val collidesWithNonMcImport = newSimple != oldSimple && newSimple in nonMcImportSimples
                val collidesWithSamePkg = newSimple != oldSimple && pkg.isNotEmpty() && "$pkg.$newSimple" in projectClassParents
                val collidesWithOtherMoj = newSimple in claimedMojSimples
                if (collidesWithLocal || collidesWithNonMcImport || collidesWithSamePkg || collidesWithOtherMoj) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    mustFullyQualifySimpleToMoj[oldSimple] = moj
                    cu.imports.remove(imp)
                    changes.add(Change(javaFile, line, "Qualify Yarn class '$oldSimple' -> '$moj' to avoid simple-name collision on '$newSimple'", impName, moj, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    fileModified = true
                } else {
                    claimedMojSimples.add(newSimple)
                    if (moj != impName) {
                        val line = imp.begin.map { it.line }.orElse(1)
                        imp.setName(moj)
                        changes.add(Change(javaFile, line, "Map Yarn class import -> Mojang", impName, moj, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                        exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                        fileModified = true
                    }
                }
            }

            // Expand wildcard Yarn package imports for any types used in this CU
            if (wildcardPackages.isNotEmpty()) {
                val referencedSimple = linkedSetOf<String>()
                cu.findAll(ClassOrInterfaceType::class.java).filter { it.scope.isEmpty }.forEach { referencedSimple.add(it.nameAsString) }
                cu.findAll(NameExpr::class.java).forEach { referencedSimple.add(it.nameAsString) }
                for (simple in referencedSimple) {
                    if (simple in simpleNameToYarn || simple in localDeclaredTypeNames) continue
                    for (wPkg in wildcardPackages) {
                        val yarnCand = "$wPkg.$simple"
                        val moj = tables.resolveClass(yarnCand)
                        if (moj != null) {
                            importedYarnToMoj[yarnCand] = moj
                            simpleNameToYarn[simple] = yarnCand
                            extraMojImports.add(moj)
                            break
                        }
                    }
                }
            }

            // 6a. Bottom-up ClassOrInterfaceType rewrites (handles generics + nested Outer.Inner atomically)
            val rootTypes = cu.findAll(ClassOrInterfaceType::class.java).filter { t ->
                val p = t.parentNode.orElse(null)
                if (p is ClassOrInterfaceType && p.scope.orElse(null) === t) return@filter false
                var anc = p
                while (anc != null) {
                    if (anc is ClassOrInterfaceType) return@filter false
                    anc = anc.parentNode.orElse(null)
                }
                true
            }
            for (rt in rootTypes) {
                if (rewriteTypeNodeBottomUp(rt, simpleNameToYarn, importedYarnToMoj, mustFullyQualifySimpleToMoj, tables, javaFile, changes, exec, ::resolveEnclosingYarnOwners)) {
                    fileModified = true
                }
            }

            // 6b. Qualified static-type FieldAccessExpr chains (e.g. net.minecraft.util.Identifier.of -> net.minecraft.resources.ResourceLocation...)
            val replacedExprs = mutableSetOf<Node>()
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (isInsideAny(fa, replacedExprs)) continue
                val chain = extractStaticChain(fa) ?: continue
                val yarnFqn = if (tables.resolveClass(chain) != null) chain
                else {
                    val head = chain.substringBefore('.')
                    val tail = chain.substringAfter('.')
                    val headYarn = simpleNameToYarn[head]
                    if (headYarn != null && tables.resolveClass("$headYarn.$tail") != null) "$headYarn.$tail" else null
                } ?: continue
                val mojFqn = tables.resolveClass(yarnFqn) ?: continue
                if (mojFqn == yarnFqn && chain == mojFqn) continue
                val line = fa.begin.map { it.line }.orElse(1)
                // If outer was imported (e.g. Item.Settings -> Item.Properties) without collision, keep short Outer.Inner
                val head = chain.substringBefore('.')
                val replacementExpr = if (head in simpleNameToYarn && head !in mustFullyQualifySimpleToMoj && mojFqn.count { it == '.' } >= 2) {
                    val headYarn = simpleNameToYarn.getValue(head)
                    val headMoj = importedYarnToMoj[headYarn]
                    if (headMoj != null && mojFqn.startsWith("$headMoj.")) {
                        val rel = mojFqn.removePrefix("$headMoj.")
                        buildQualifiedExpr("${headMoj.substringAfterLast('.')}.$rel")
                    } else {
                        buildQualifiedExpr(mojFqn)
                    }
                } else {
                    buildQualifiedExpr(mojFqn)
                }
                if (replacementExpr.toString() != fa.toString()) {
                    fa.replace(replacementExpr)
                    replacedExprs.add(fa)
                    changes.add(Change(javaFile, line, "Map Yarn qualified static type '$chain' -> '$replacementExpr'", chain, replacementExpr.toString(), Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    fileModified = true
                }
            }

            // 6c. Unqualified static class qualifier NameExprs (e.g., MathHelper.floor, Identifier.fromNamespaceAndPath, ItemStack::getItem)
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (isInsideAny(ne, replacedExprs)) continue
                val parent = ne.parentNode.orElse(null)
                val isStaticQualifier = when (parent) {
                    is MethodCallExpr -> parent.scope.orElse(null) === ne
                    is FieldAccessExpr -> parent.scope === ne
                    is MethodReferenceExpr -> parent.scope === ne
                    else -> false
                }
                if (!isStaticQualifier) continue
                val oldSimple = ne.nameAsString
                if (oldSimple in localDeclaredTypeNames) continue
                if (isShadowedByLocalVariable(ne, oldSimple)) continue
                val fullQualMoj = mustFullyQualifySimpleToMoj[oldSimple]
                if (fullQualMoj != null) {
                    val line = ne.begin.map { it.line }.orElse(1)
                    ne.replace(buildQualifiedExpr(fullQualMoj))
                    replacedExprs.add(ne)
                    changes.add(Change(javaFile, line, "Qualify Yarn class qualifier '$oldSimple' -> '$fullQualMoj'", oldSimple, fullQualMoj, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    fileModified = true
                    continue
                }
                val yarnFqn = simpleNameToYarn[oldSimple] ?: continue
                val mojFqn = importedYarnToMoj[yarnFqn] ?: continue
                val newSimple = mojFqn.substringAfterLast('.')
                if (newSimple != oldSimple) {
                    val line = ne.begin.map { it.line }.orElse(1)
                    ne.setName(newSimple)
                    changes.add(Change(javaFile, line, "Map Yarn class qualifier '$oldSimple' -> Mojang '$newSimple'", oldSimple, newSimple, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    fileModified = true
                }
            }

            // 6d. Add any expanded wildcard imports & remove Yarn wildcard imports whose package no longer exists in Mojang
            for (imp in extraMojImports) {
                cu.addImport(imp)
                fileModified = true
            }
            if (wildcardPackages.isNotEmpty() && extraMojImports.isNotEmpty()) {
                cu.imports.removeIf { imp ->
                    imp.isAsterisk && !imp.isStatic && imp.nameAsString.startsWith("net.minecraft.") &&
                        tables.yarnToMojangClass.keys.any { k -> k.startsWith(imp.nameAsString + ".") && tables.yarnToMojangClass[k]?.startsWith(imp.nameAsString + ".") == false }
                }
            }
            // Deduplicate imports cleanly
            val seenImports = linkedSetOf<String>()
            cu.imports.removeIf { imp -> !seenImports.add("${imp.isStatic}:${imp.isAsterisk}:${imp.nameAsString}") }

            // Phase 6e: Target NeoForge SDK bytecode-verified delegating-overload Mixin bridge
            // (e.g., Camera.setRotation(FF)V delegates to setRotation(FFF)V in NeoForge 1.21.1)
            if (applyNeoForgeMixinOverloadBridges(cu, javaFile, changes, exec)) {
                fileModified = true
            }
            if (applyNeoForgePrivateFieldGetterBridges(cu, javaFile, changes, exec)) {
                fileModified = true
            }

            if (fileModified) {
                sdk.stageWrite(javaFile, cu.toString())
            }
        }

        return finish()
    }

    private fun remapAccessorAnnotation(
        ann: AnnotationExpr,
        md: MethodDeclaration,
        mixinTargets: Set<String>,
        tables: FabricToNeoForge1211SdkContext.MappingTables,
        javaFile: Path,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): Boolean {
        val line = ann.begin.map { it.line }.orElse(1)
        when (ann) {
            is SingleMemberAnnotationExpr -> {
                val lit = ann.memberValue as? StringLiteralExpr ?: return false
                val oldField = lit.value
                val mapped = mixinTargets.mapNotNull { tables.resolveField(it, oldField) }.distinct()
                if (mapped.size == 1 && mapped.single() != oldField) {
                    lit.setString(mapped.single())
                    changes.add(Change(javaFile, line, "Remap @Accessor(\"$oldField\") -> \"${mapped.single()}\"", oldField, mapped.single(), Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                    return true
                }
            }
            is NormalAnnotationExpr -> {
                val valPair = ann.pairs.firstOrNull { it.nameAsString == "value" }
                val lit = valPair?.value as? StringLiteralExpr ?: return false
                val oldField = lit.value
                val mapped = mixinTargets.mapNotNull { tables.resolveField(it, oldField) }.distinct()
                if (mapped.size == 1 && mapped.single() != oldField) {
                    lit.setString(mapped.single())
                    changes.add(Change(javaFile, line, "Remap @Accessor(value=\"$oldField\") -> \"${mapped.single()}\"", oldField, mapped.single(), Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                    return true
                }
            }
            else -> {
                // Marker @Accessor — infer field name from getFoo/setFoo/isFoo
                val inferred = inferAccessorFieldName(md.nameAsString) ?: return false
                val mapped = mixinTargets.mapNotNull { tables.resolveField(it, inferred) }.distinct()
                if (mapped.size == 1 && mapped.single() != inferred) {
                    ann.replace(SingleMemberAnnotationExpr(Name("Accessor"), StringLiteralExpr(mapped.single())))
                    changes.add(Change(javaFile, line, "Pin @Accessor inferred field '$inferred' -> \"${mapped.single()}\"", "@Accessor", "@Accessor(\"${mapped.single()}\")", Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                    return true
                }
            }
        }
        return false
    }

    private fun remapInvokerAnnotation(
        ann: AnnotationExpr,
        md: MethodDeclaration,
        mixinTargets: Set<String>,
        tables: FabricToNeoForge1211SdkContext.MappingTables,
        javaFile: Path,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): Boolean {
        val line = ann.begin.map { it.line }.orElse(1)
        when (ann) {
            is SingleMemberAnnotationExpr -> {
                val lit = ann.memberValue as? StringLiteralExpr ?: return false
                val oldMethod = lit.value
                val mapped = tables.remapMixinSelector(oldMethod, mixinTargets) ?: return false
                lit.setString(mapped)
                changes.add(Change(javaFile, line, "Remap @Invoker(\"$oldMethod\") -> \"$mapped\"", oldMethod, mapped, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                return true
            }
            is NormalAnnotationExpr -> {
                val valPair = ann.pairs.firstOrNull { it.nameAsString == "value" }
                val lit = valPair?.value as? StringLiteralExpr ?: return false
                val oldMethod = lit.value
                val mapped = tables.remapMixinSelector(oldMethod, mixinTargets) ?: return false
                lit.setString(mapped)
                changes.add(Change(javaFile, line, "Remap @Invoker(value=\"$oldMethod\") -> \"$mapped\"", oldMethod, mapped, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                return true
            }
            else -> {
                val inferred = inferInvokerMethodName(md.nameAsString) ?: return false
                val mapped = mixinTargets.mapNotNull {
                    when (val r = tables.resolveMethodDetailed(it, inferred, arity = md.parameters.size)) {
                        is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> r.mojangName
                        else -> null
                    }
                }.distinct()
                if (mapped.size == 1 && mapped.single() != inferred) {
                    ann.replace(SingleMemberAnnotationExpr(Name("Invoker"), StringLiteralExpr(mapped.single())))
                    changes.add(Change(javaFile, line, "Pin @Invoker inferred method '$inferred' -> \"${mapped.single()}\"", "@Invoker", "@Invoker(\"${mapped.single()}\")", Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                    return true
                }
            }
        }
        return false
    }

    private fun inferAccessorFieldName(methodName: String): String? {
        val stripped = when {
            methodName.startsWith("get") && methodName.length > 3 -> methodName.substring(3)
            methodName.startsWith("set") && methodName.length > 3 -> methodName.substring(3)
            methodName.startsWith("is") && methodName.length > 2 -> methodName.substring(2)
            else -> return null
        }
        return if (stripped.all { it.isUpperCase() || it == '_' || it.isDigit() }) stripped
        else stripped.replaceFirstChar { it.lowercaseChar() }
    }

    private fun inferInvokerMethodName(methodName: String): String? {
        val stripped = when {
            methodName.startsWith("invoke") && methodName.length > 6 -> methodName.substring(6)
            methodName.startsWith("call") && methodName.length > 4 -> methodName.substring(4)
            else -> return null
        }
        return stripped.replaceFirstChar { it.lowercaseChar() }
    }

    private fun rewriteTypeNodeBottomUp(
        t: ClassOrInterfaceType,
        simpleNameToYarn: Map<String, String>,
        importedYarnToMoj: Map<String, String>,
        mustFullyQualifySimpleToMoj: Map<String, String>,
        tables: FabricToNeoForge1211SdkContext.MappingTables,
        javaFile: Path,
        changes: MutableList<Change>,
        exec: RuleExecution,
        resolveEnclosingOwners: (Node) -> List<String>,
    ): Boolean {
        var modified = false
        // 1. Rewrite generic type arguments bottom-up FIRST
        t.typeArguments.ifPresent { args ->
            for (arg in args.toList()) {
                if (arg is ClassOrInterfaceType) {
                    if (rewriteTypeNodeBottomUp(arg, simpleNameToYarn, importedYarnToMoj, mustFullyQualifySimpleToMoj, tables, javaFile, changes, exec, resolveEnclosingOwners)) {
                        modified = true
                    }
                } else {
                    val innerRoots = arg.findAll(ClassOrInterfaceType::class.java).filter { inner ->
                        val p = inner.parentNode.orElse(null)
                        if (p is ClassOrInterfaceType && p.scope.orElse(null) === inner) return@filter false
                        var anc = p
                        while (anc != null && anc !== arg) {
                            if (anc is ClassOrInterfaceType) return@filter false
                            anc = anc.parentNode.orElse(null)
                        }
                        true
                    }
                    for (inner in innerRoots) {
                        if (rewriteTypeNodeBottomUp(inner, simpleNameToYarn, importedYarnToMoj, mustFullyQualifySimpleToMoj, tables, javaFile, changes, exec, resolveEnclosingOwners)) {
                            modified = true
                        }
                    }
                }
            }
        }

        // 2. Match full chain (e.g., Item.Settings, CustomPayload.Id, net.minecraft.util.Identifier)
        val fullChain = buildTypeChain(t)
        val line = t.begin.map { it.line }.orElse(1)
        if (t.scope.isEmpty) {
            val fullQualMoj = mustFullyQualifySimpleToMoj[fullChain]
            if (fullQualMoj != null) {
                val replacement = buildQualifiedType(fullQualMoj, t)
                rewriteTypeName(t, replacement)
                changes.add(Change(javaFile, line, "Qualify Yarn type '$fullChain' -> '$fullQualMoj'", fullChain, fullQualMoj, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                return true
            }
            val yarnFqn = simpleNameToYarn[fullChain]
            val mojFqn = yarnFqn?.let { importedYarnToMoj[it] }
            if (mojFqn != null) {
                val newSimple = mojFqn.substringAfterLast('.')
                if (newSimple != fullChain) {
                    t.setName(newSimple)
                    changes.add(Change(javaFile, line, "Map Yarn type '$fullChain' -> Mojang '$newSimple'", fullChain, newSimple, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    return true
                }
            } else {
                for (encOwner in resolveEnclosingOwners(t)) {
                    val inheritedYarn = tables.resolveInheritedNestedType(encOwner, fullChain) ?: continue
                    val inheritedMoj = tables.resolveClass(inheritedYarn) ?: continue
                    val newSimple = inheritedMoj.substringAfterLast('.')
                    if (newSimple != fullChain) {
                        t.setName(newSimple)
                        changes.add(Change(javaFile, line, "Map inherited nested Yarn type '$fullChain' ($inheritedYarn) -> Mojang '$newSimple'", fullChain, newSimple, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                        exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                        return true
                    }
                    break
                }
            }
            return modified
        }

        // Scoped type: check direct FQN match OR imported Outer.Inner match
        val directMoj = tables.resolveClass(fullChain)
        if (directMoj != null && directMoj != fullChain) {
            val replacement = buildQualifiedType(directMoj, t)
            rewriteTypeName(t, replacement)
            changes.add(Change(javaFile, line, "Map Yarn FQN type '$fullChain' -> Mojang '$directMoj'", fullChain, directMoj, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
            exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
            return true
        }

        val head = fullChain.substringBefore('.')
        val tail = fullChain.substringAfter('.')
        val headYarn = simpleNameToYarn[head]
        if (headYarn != null) {
            val nestedYarn = "$headYarn.$tail"
            val nestedMoj = tables.resolveClass(nestedYarn)
            if (nestedMoj != null) {
                val headMoj = importedYarnToMoj[headYarn]
                val replacement = if (headMoj != null && head !in mustFullyQualifySimpleToMoj && nestedMoj.startsWith("$headMoj.")) {
                    val rel = nestedMoj.removePrefix("$headMoj.")
                    buildQualifiedType("${headMoj.substringAfterLast('.')}.$rel", t)
                } else {
                    buildQualifiedType(nestedMoj, t)
                }
                if (replacement.toString() != t.toString()) {
                    rewriteTypeName(t, replacement)
                    changes.add(Change(javaFile, line, "Map Yarn nested type '$fullChain' -> Mojang '${buildTypeChain(replacement)}'", fullChain, buildTypeChain(replacement), Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    return true
                }
                return modified
            }
        }

        // Recurse into scope if outer type didn't match as a combined nested class
        t.scope.ifPresent { sc ->
            if (rewriteTypeNodeBottomUp(sc, simpleNameToYarn, importedYarnToMoj, mustFullyQualifySimpleToMoj, tables, javaFile, changes, exec, resolveEnclosingOwners)) {
                modified = true
            }
        }
        return modified
    }

    private fun buildTypeChain(t: ClassOrInterfaceType): String {
        val parts = mutableListOf(t.nameAsString)
        var sc = t.scope.orElse(null)
        while (sc != null) {
            parts.add(sc.nameAsString)
            sc = sc.scope.orElse(null)
        }
        return parts.asReversed().joinToString(".")
    }

    // JavaParser shares the type node between an instanceof check and its pattern.
    // Replacing a single parent edge leaves the other reference with the old spelling.
    private fun rewriteTypeName(type: ClassOrInterfaceType, replacement: ClassOrInterfaceType) {
        type.setScope(replacement.scope.orElse(null))
        type.setName(replacement.nameAsString)
    }

    private fun buildQualifiedType(fqn: String, original: ClassOrInterfaceType): ClassOrInterfaceType {
        val parts = fqn.replace('$', '.').split('.')
        var current: ClassOrInterfaceType? = null
        for (part in parts) {
            current = ClassOrInterfaceType(current, part)
        }
        original.typeArguments.ifPresent { args ->
            current!!.setTypeArguments(NodeList(args.map { it.clone() }))
        }
        original.annotations.forEach { ann ->
            current!!.addAnnotation(ann.clone())
        }
        return current!!
    }

    private fun buildQualifiedExpr(fqn: String): Expression {
        val parts = fqn.replace('$', '.').split('.')
        var current: Expression = NameExpr(parts[0])
        for (i in 1 until parts.size) {
            current = FieldAccessExpr(current, parts[i])
        }
        return current
    }

    private fun extractStaticChain(expr: Expression): String? {
        val parts = mutableListOf<String>()
        var cur: Expression = expr
        while (cur is FieldAccessExpr) {
            parts.add(cur.nameAsString)
            cur = cur.scope
        }
        if (cur is NameExpr) {
            parts.add(cur.nameAsString)
            return parts.asReversed().joinToString(".")
        }
        return null
    }

    private fun isInsideAny(node: Node, replaced: Set<Node>): Boolean {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur in replaced) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isShadowedByLocalParamOrVar(ne: NameExpr, name: String, stopAt: TypeDeclaration<*>): Boolean {
        var cur: Node? = ne.parentNode.orElse(null)
        while (cur != null && cur !== stopAt) {
            if (cur is CallableDeclaration<*> && cur.parameters.any { it.nameAsString == name }) return true
            if (cur is LambdaExpr && cur.parameters.any { it.nameAsString == name }) return true
            if (cur is com.github.javaparser.ast.stmt.CatchClause && cur.parameter.nameAsString == name) return true
            if (cur is com.github.javaparser.ast.stmt.BlockStmt) {
                for (stmt in cur.statements) {
                    if (isInsideAny(ne, setOf(stmt)) || ne === stmt) break
                    if (stmt.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == name }) {
                        return true
                    }
                }
            }
            if (cur is com.github.javaparser.ast.stmt.ForEachStmt && cur.variableDeclarator.nameAsString == name) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isShadowedByLocalVariable(ne: NameExpr, name: String): Boolean {
        var cur: Node? = ne.parentNode.orElse(null)
        while (cur != null) {
            if (cur is CallableDeclaration<*> && cur.parameters.any { it.nameAsString == name }) return true
            if (cur is TypeDeclaration<*>) {
                val hasField = cur.members.filterIsInstance<FieldDeclaration>()
                    .any { fd -> fd.variables.any { it.nameAsString == name } }
                if (hasField) return true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    /**
     * Target-SDK bytecode-verified Mixin delegating-overload bridge:
     * When a Fabric @Inject targets method `M(P1..Pk)R` with `@At(value = "INVOKE", target = T)`,
     * and target NeoForge bytecode proves `M(P1..Pk)R` no longer invokes `T` directly because
     * NeoForge patched `M(P1..Pk)R` to delegate to a unique same-name overload `M(P1..Pk, Extra...)R`
     * that DOES invoke `T` (e.g. `Camera.setRotation(FF)V` -> `Camera.setRotation(FFF)V`),
     * rewrite the @Inject selector to the delegating overload and insert matching extra handler parameter(s)
     * immediately before CallbackInfo/CallbackInfoReturnable when target parameters are captured.
     */
    private fun applyNeoForgeMixinOverloadBridges(
        cu: CompilationUnit,
        javaFile: Path,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): Boolean {
        var modified = false
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val explicitImports = linkedMapOf<String, String>()
        for (imp in cu.imports) {
            if (!imp.isStatic && !imp.isAsterisk) {
                explicitImports[imp.nameAsString.substringAfterLast('.')] = imp.nameAsString
            }
        }
        val typeParser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        fun resolveTargetSlash(rawChain: String): String {
            val clean = rawChain.trim().substringBefore('<')
            if (clean.contains('.')) {
                val head = clean.substringBefore('.')
                val tail = clean.substringAfter('.')
                val headImp = explicitImports[head]
                return if (headImp != null) {
                    "${headImp.replace('.', '/')}${'$'}${tail.replace('.', '$')}"
                } else {
                    clean.replace('.', '/')
                }
            }
            explicitImports[clean]?.let { return it.replace('.', '/') }
            return if (pkg.isEmpty()) clean else "${pkg.replace('.', '/')}/$clean"
        }

        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixinTargetsSlash = linkedSetOf<String>()
            for (ann in td.annotations) {
                if (ann.nameAsString.substringAfterLast('.') != "Mixin") continue
                fun collect(expr: Expression, isStr: Boolean) {
                    when (expr) {
                        is ArrayInitializerExpr -> expr.values.forEach { collect(it, isStr) }
                        is ClassExpr -> {
                            val tp = expr.type
                            if (tp is ClassOrInterfaceType) {
                                mixinTargetsSlash.add(resolveTargetSlash(buildTypeChain(tp)))
                            }
                        }
                        is StringLiteralExpr -> if (isStr) {
                            val norm = expr.value.trim().removePrefix("L").removeSuffix(";").replace('.', '/')
                            if (norm.isNotEmpty()) mixinTargetsSlash.add(norm)
                        }
                    }
                }
                when (ann) {
                    is SingleMemberAnnotationExpr -> collect(ann.memberValue, false)
                    is NormalAnnotationExpr -> ann.pairs.forEach { p ->
                        if (p.nameAsString == "value") collect(p.value, false)
                        else if (p.nameAsString == "targets") collect(p.value, true)
                    }
                }
            }
            if (mixinTargetsSlash.isEmpty()) continue

            for (md in td.methods) {
                val injAnn = md.annotations.firstOrNull {
                    it.nameAsString.substringAfterLast('.') in MIXIN_METHOD_SELECTOR_ANNOTATIONS && it is NormalAnnotationExpr
                } as? NormalAnnotationExpr ?: continue
                val annSimple = injAnn.nameAsString.substringAfterLast('.')

                val methodPair = injAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                val methodLits = methodPair.value.findAll(StringLiteralExpr::class.java)
                if (methodLits.size != 1) continue
                val methodLit = methodLits.single()
                val rawSel = methodLit.value.trim()
                if (rawSel.isEmpty()) continue

                if (Fabric1211ClientLanguageBridge.OWNER in mixinTargetsSlash &&
                    Fabric1211ClientLanguageBridge.matches(annSimple, rawSel)
                ) {
                    val line = methodLit.begin.map { it.line }.orElse(1)
                    val rule = Fabric1211ClientLanguageBridge.RULE
                    val match = exec.match(rule, javaFile, line)
                    if (mixinTargetsSlash.size == 1 && Fabric1211ClientLanguageBridge.rewrite(
                            md, injAnn, methodLit, explicitImports,
                            sdk.getTargetClassMethodInvokes(Fabric1211ClientLanguageBridge.OWNER)
                        )) {
                        changes.add(Change(javaFile, line, "Forward the NeoForge ClientLanguage component map or callback",
                            rawSel, methodLit.value, Confidence.HIGH, rule))
                        match.accept()
                        modified = true
                    } else {
                        match.refuse("AMBIGUOUS_TARGET: Cannot prove the ClientLanguage component wiring for @$annSimple $rawSel.")
                    }
                    continue
                }

                val hasOwnerPrefix = rawSel.startsWith("L") && rawSel.indexOf(';') > 1
                val semiIdx = if (hasOwnerPrefix) rawSel.indexOf(';') else -1
                val prefixOwner = if (hasOwnerPrefix) rawSel.substring(0, semiIdx + 1) else ""
                val memberPart = if (hasOwnerPrefix) rawSel.substring(semiIdx + 1) else rawSel
                val parenIdx = memberPart.indexOf('(')
                val closeIdx = if (parenIdx > 0) memberPart.indexOf(')', parenIdx + 1) else -1

                val mName: String
                val mDesc: String?
                if (parenIdx > 0 && closeIdx > parenIdx) {
                    mName = memberPart.substring(0, parenIdx)
                    mDesc = memberPart.substring(parenIdx)
                } else if (Regex("""^[A-Za-z_][A-Za-z0-9_$]*$""").matches(memberPart)) {
                    mName = memberPart
                    mDesc = null
                } else {
                    continue
                }

                val atPair = injAnn.pairs.firstOrNull { it.nameAsString == "at" }
                val invokeTargets = mutableListOf<String>()
                if (atPair != null) {
                    for (atAnn in atPair.value.findAll(NormalAnnotationExpr::class.java)) {
                        if (atAnn.nameAsString.substringAfterLast('.') != "At") continue
                        val valLit = (atAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.value
                        if (valLit != "INVOKE") continue
                        val tgtLit = (atAnn.pairs.firstOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr)?.value?.trim()
                        if (!tgtLit.isNullOrEmpty()) invokeTargets.add(tgtLit)
                    }
                }

                for (ownerSlash in mixinTargetsSlash) {
                    val invokesByMethod = sdk.getTargetClassMethodInvokes(ownerSlash)
                    if (invokesByMethod.isEmpty()) continue

                    // Bridge NeoForge IItemStackExtension bytecode patches where vanilla `Item;method(args)ret`
                    // was patched to `ItemStack;method(args)ret` inside the target method body.
                    if (atPair != null) {
                        val directInvokes: Set<String>? = if (mDesc != null) {
                            invokesByMethod[mName to mDesc]
                        } else {
                            val sameName = invokesByMethod.entries.filter { it.key.first == mName }
                            if (sameName.size == 1) sameName.single().value else null
                        }
                        if (directInvokes != null) {
                            for (atAnn in atPair.value.findAll(NormalAnnotationExpr::class.java)) {
                                if (atAnn.nameAsString.substringAfterLast('.') != "At") continue
                                val valLit = (atAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.value
                                if (valLit != "INVOKE") continue
                                val tgtLit = atAnn.pairs.firstOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr ?: continue
                                val oldTgt = tgtLit.value.trim()
                                if (!oldTgt.startsWith("Lnet/minecraft/world/item/Item;") || oldTgt in directInvokes) continue
                                val stackTgt = "Lnet/minecraft/world/item/ItemStack;" + oldTgt.removePrefix("Lnet/minecraft/world/item/Item;")
                                if (stackTgt !in directInvokes) continue
                                val line = tgtLit.begin.map { it.line }.orElse(1)
                                var bridged = false
                                when (annSimple) {
                                    "Inject" -> {
                                        tgtLit.setString(stackTgt)
                                        bridged = true
                                    }
                                    "WrapOperation" -> {
                                        val recvParam = md.parameters.firstOrNull()
                                        val recvSimple = recvParam?.typeAsString?.substringAfterLast('.')
                                        val opParam = md.parameters.firstOrNull {
                                            it.typeAsString.substringAfterLast('.').substringBefore('<') == "Operation"
                                        }
                                        val body = md.body.orElse(null)
                                        if (recvParam != null && recvSimple == "Item" && opParam != null && body != null) {
                                            val p0 = recvParam.nameAsString
                                            val opName = opParam.nameAsString
                                            val allUses = body.findAll(NameExpr::class.java).filter { it.nameAsString == p0 }
                                            val opCallUses = allUses.filter { ne ->
                                                val mc = ne.parentNode.orElse(null) as? MethodCallExpr
                                                mc != null && mc.nameAsString == "call" &&
                                                    mc.scope.map { it.toString() == opName }.orElse(false) &&
                                                    mc.arguments.firstOrNull() === ne
                                            }
                                            val stackType = typeParser.parseType("ItemStack").result.orElse(null)
                                            if (stackType != null) {
                                                cu.addImport("net.minecraft.world.item.ItemStack")
                                                if (opCallUses.size == allUses.size) {
                                                    recvParam.setType(stackType)
                                                } else {
                                                    recvParam.setType(stackType)
                                                    recvParam.setName("_f2nStack")
                                                    for (ne in opCallUses) {
                                                        ne.setName("_f2nStack")
                                                    }
                                                    typeParser.parseStatement("net.minecraft.world.item.Item $p0 = _f2nStack.getItem();").result.ifPresent { st ->
                                                        body.statements.add(0, st)
                                                    }
                                                }
                                                tgtLit.setString(stackTgt)
                                                bridged = true
                                            }
                                        }
                                    }
                                    "Redirect", "WrapWithCondition" -> {
                                        val recvParam = md.parameters.firstOrNull()
                                        val recvSimple = recvParam?.typeAsString?.substringAfterLast('.')
                                        val body = md.body.orElse(null)
                                        if (recvParam != null && recvSimple == "Item" && body != null) {
                                            val p0 = recvParam.nameAsString
                                            val stackType = typeParser.parseType("ItemStack").result.orElse(null)
                                            if (stackType != null) {
                                                cu.addImport("net.minecraft.world.item.ItemStack")
                                                recvParam.setType(stackType)
                                                recvParam.setName("_f2nStack")
                                                if (body.findAll(NameExpr::class.java).any { it.nameAsString == p0 }) {
                                                    typeParser.parseStatement("net.minecraft.world.item.Item $p0 = _f2nStack.getItem();").result.ifPresent { st ->
                                                        body.statements.add(0, st)
                                                    }
                                                }
                                                tgtLit.setString(stackTgt)
                                                bridged = true
                                            }
                                        }
                                    }
                                }
                                if (bridged) {
                                    changes.add(
                                        Change(
                                            javaFile,
                                            line,
                                            "Bridge Mixin @$annSimple @At(INVOKE) '$oldTgt' -> '$stackTgt' for NeoForge IItemStackExtension patch on $ownerSlash#$mName",
                                            oldTgt,
                                            stackTgt,
                                            Confidence.HIGH,
                                            "f2n.1211.mapping.mixin-neoforge-itemstack-hook-bridge",
                                        )
                                    )
                                    exec.match("f2n.1211.mapping.mixin-neoforge-itemstack-hook-bridge", javaFile, line).accept()
                                    modified = true
                                }
                            }
                        }
                    }

                    var resolvedOrigDesc: String? = null
                    var resolvedCandDesc: String? = null

                    if (mDesc != null) {
                        val origInvokes = invokesByMethod[mName to mDesc] ?: continue
                        val descParamsPrefix = mDesc.substring(0, mDesc.indexOf(')'))
                        val descReturnSuffix = mDesc.substring(mDesc.indexOf(')'))

                        if (invokeTargets.isNotEmpty() && !invokeTargets.all { it in origInvokes }) {
                            val matchingOverloads = invokesByMethod.entries.filter { (key, candInvokes) ->
                                val (candName, candDesc) = key
                                candName == mName &&
                                    candDesc != mDesc &&
                                    "L$ownerSlash;$candName$candDesc" in origInvokes &&
                                    candDesc.startsWith(descParamsPrefix) &&
                                    candDesc.endsWith(descReturnSuffix) &&
                                    invokeTargets.all { it in candInvokes }
                            }
                            if (matchingOverloads.size == 1) {
                                resolvedOrigDesc = mDesc
                                resolvedCandDesc = matchingOverloads.single().key.second
                            }
                        } else if (origInvokes.size == 1) {
                            val soleTarget = origInvokes.single()
                            val matchingOverloads = invokesByMethod.entries.filter { (key, candInvokes) ->
                                val (candName, candDesc) = key
                                candName == mName &&
                                    candDesc != mDesc &&
                                    soleTarget == "L$ownerSlash;$candName$candDesc" &&
                                    candDesc.startsWith(descParamsPrefix) &&
                                    candDesc.endsWith(descReturnSuffix) &&
                                    (invokeTargets.isEmpty() || invokeTargets.all { it in candInvokes })
                            }
                            if (matchingOverloads.size == 1) {
                                resolvedOrigDesc = mDesc
                                resolvedCandDesc = matchingOverloads.single().key.second
                            }
                        }
                    } else {
                        val sameNameEntries = invokesByMethod.entries.filter { it.key.first == mName }
                        if (sameNameEntries.size >= 2) {
                            val allDescs = sameNameEntries.map { it.key.second }.toSet()
                            val delegatorToTarget = linkedMapOf<String, String>()
                            for ((key, inv) in sameNameEntries) {
                                if (inv.size != 1) continue
                                val dDesc = key.second
                                val closeP = dDesc.indexOf(')')
                                if (closeP <= 0) continue
                                val dPrefix = dDesc.substring(0, closeP)
                                val dRet = dDesc.substring(closeP)
                                val sole = inv.single()
                                val expectedPrefix = "L$ownerSlash;$mName"
                                if (!sole.startsWith(expectedPrefix)) continue
                                val targetDesc = sole.substring(expectedPrefix.length)
                                if (targetDesc != dDesc &&
                                    targetDesc in allDescs &&
                                    targetDesc.startsWith(dPrefix) &&
                                    targetDesc.endsWith(dRet)
                                ) {
                                    delegatorToTarget[dDesc] = targetDesc
                                }
                            }
                            val realImpls = sameNameEntries.filter { it.key.second !in delegatorToTarget }
                            if (delegatorToTarget.isNotEmpty() && realImpls.size == 1) {
                                val (realKey, realInvokes) = realImpls.single()
                                val realDesc = realKey.second
                                if (delegatorToTarget.values.all { it == realDesc } &&
                                    (invokeTargets.isEmpty() || invokeTargets.all { it in realInvokes })
                                ) {
                                    resolvedOrigDesc = delegatorToTarget.keys.singleOrNull()
                                    resolvedCandDesc = realDesc
                                }
                            }
                        }
                    }

                    val candDesc = resolvedCandDesc ?: continue
                    val newSel = "$prefixOwner$mName$candDesc"
                    if (newSel == rawSel) continue
                    val line = methodLit.begin.map { it.line }.orElse(1)
                    methodLit.setString(newSel)

                    if (resolvedOrigDesc != null) {
                        val origParams = FabricToNeoForge1211SdkContext.parseMethodDescParams(resolvedOrigDesc)
                        val candParams = FabricToNeoForge1211SdkContext.parseMethodDescParams(candDesc)
                        if (candParams.size > origParams.size && origParams.isNotEmpty()) {
                            val extras = candParams.subList(origParams.size, candParams.size)
                            if (annSimple == "Inject") {
                                val ciIdx = md.parameters.indexOfFirst { p ->
                                    val simple = p.typeAsString.substringAfterLast('.').substringBefore('<')
                                    simple == "CallbackInfo" || simple == "CallbackInfoReturnable"
                                }
                                if (ciIdx == origParams.size) {
                                    for ((offset, extraTypeStr) in extras.withIndex()) {
                                        val parsedType = typeParser.parseType(extraTypeStr).result.orElse(null) ?: continue
                                        md.parameters.add(
                                            ciIdx + offset,
                                            com.github.javaparser.ast.body.Parameter(parsedType, "_f2nExtra${origParams.size + offset}")
                                        )
                                    }
                                }
                            } else if (annSimple == "ModifyVariable" && md.parameters.size == 1 + origParams.size) {
                                for ((offset, extraTypeStr) in extras.withIndex()) {
                                    val parsedType = typeParser.parseType(extraTypeStr).result.orElse(null) ?: continue
                                    md.parameters.add(
                                        com.github.javaparser.ast.body.Parameter(parsedType, "_f2nExtra${origParams.size + offset}")
                                    )
                                }
                            }
                        }
                    }

                    changes.add(
                        Change(
                            javaFile,
                            line,
                            "Bridge Mixin @$annSimple selector '$rawSel' -> '$newSel' for NeoForge delegating overload on $ownerSlash",
                            rawSel,
                            newSel,
                            Confidence.HIGH,
                            "f2n.1211.mapping.mixin-neoforge-overload-bridge",
                        )
                    )
                    exec.match("f2n.1211.mapping.mixin-neoforge-overload-bridge", javaFile, line).accept()
                    modified = true
                    break
                }
            }
        }
        return modified
    }

    /**
     * Bridges Fabric transitive-AW-widened public fields that remain private on NeoForge 1.21.1
     * when NeoForge/Mojang exposes a paired-SDK-verified 1:1 public getter on the exact owner class
     * (e.g., `net.minecraft.world.SimpleContainer#items` -> `getItems()`).
     */
    private fun applyNeoForgePrivateFieldGetterBridges(
        cu: CompilationUnit,
        javaFile: Path,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): Boolean {
        val getterByOwnerField = mapOf(
            ("net.minecraft.world.SimpleContainer" to "items") to "getItems",
        )
        val trackedFieldNames = getterByOwnerField.keys.map { it.second }.toSet()
        val fieldAccesses = cu.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in trackedFieldNames }
        if (fieldAccesses.isEmpty()) return false

        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val explicitImports = linkedMapOf<String, String>()
        val wildcardPkgs = linkedSetOf<String>()
        for (imp in cu.imports) {
            if (imp.isStatic) continue
            if (imp.isAsterisk) wildcardPkgs.add(imp.nameAsString)
            else explicitImports[imp.nameAsString.substringAfterLast('.')] = imp.nameAsString
        }
        val localTypes = linkedMapOf<String, String>()
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val fqn = if (pkg.isEmpty()) td.nameAsString else "$pkg.${td.nameAsString}"
            localTypes[td.nameAsString] = fqn
        }
        fun resolveTypeFqn(raw: String): String {
            val clean = raw.trim().substringBefore('<')
            if (clean.contains('.')) return clean
            localTypes[clean]?.let { return it }
            explicitImports[clean]?.let { return it }
            if (clean == "SimpleContainer" && "net.minecraft.world" in wildcardPkgs) {
                return "net.minecraft.world.SimpleContainer"
            }
            return if (pkg.isEmpty()) clean else "$pkg.$clean"
        }

        val classFields = hashMapOf<Pair<String, String>, String>()
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val ownerFqn = if (pkg.isEmpty()) td.nameAsString else "$pkg.${td.nameAsString}"
            for (fd in td.fields) {
                val ft = fd.elementType as? ClassOrInterfaceType ?: continue
                val fqn = resolveTypeFqn(buildTypeChain(ft))
                for (v in fd.variables) {
                    classFields[ownerFqn to v.nameAsString] = fqn
                }
            }
        }

        fun resolveExprFqn(expr: Expression, depth: Int = 0): String? {
            if (depth > 8) return null
            return when (expr) {
                is EnclosedExpr -> resolveExprFqn(expr.inner, depth + 1)
                is ObjectCreationExpr -> resolveTypeFqn(buildTypeChain(expr.type))
                is CastExpr -> (expr.type as? ClassOrInterfaceType)?.let { resolveTypeFqn(buildTypeChain(it)) }
                is ThisExpr -> expr.findAncestor(TypeDeclaration::class.java).orElse(null)?.let {
                    if (pkg.isEmpty()) it.nameAsString else "$pkg.${it.nameAsString}"
                }
                is FieldAccessExpr -> {
                    val scFqn = resolveExprFqn(expr.scope, depth + 1) ?: return null
                    classFields[scFqn to expr.nameAsString]
                }
                is NameExpr -> {
                    val vName = expr.nameAsString
                    var cur: Node? = expr.parentNode.orElse(null)
                    while (cur != null) {
                        if (cur is com.github.javaparser.ast.stmt.BlockStmt) {
                            for (st in cur.statements) {
                                if (st.begin.isPresent && expr.begin.isPresent && st.begin.get().isAfter(expr.begin.get())) break
                                val exprStmt = st as? com.github.javaparser.ast.stmt.ExpressionStmt ?: continue
                                val vde = exprStmt.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
                                for (vd in vde.variables) {
                                    if (vd.nameAsString == vName) {
                                        val vt = vd.type
                                        if (vt is ClassOrInterfaceType) return resolveTypeFqn(buildTypeChain(vt))
                                        if (vt is VarType) {
                                            return vd.initializer.orElse(null)?.let { resolveExprFqn(it, depth + 1) }
                                        }
                                    }
                                }
                            }
                        } else if (cur is CallableDeclaration<*>) {
                            cur.parameters.firstOrNull { it.nameAsString == vName }?.let { p ->
                                (p.type as? ClassOrInterfaceType)?.let { return resolveTypeFqn(buildTypeChain(it)) }
                            }
                        } else if (cur is TypeDeclaration<*>) {
                            val ownerFqn = if (pkg.isEmpty()) cur.nameAsString else "$pkg.${cur.nameAsString}"
                            classFields[ownerFqn to vName]?.let { return it }
                        }
                        cur = cur.parentNode.orElse(null)
                    }
                    null
                }
                else -> null
            }
        }

        var modified = false
        for (fa in fieldAccesses) {
            val parentAssign = fa.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr
            if (parentAssign != null && parentAssign.target === fa) continue
            val ownerFqn = resolveExprFqn(fa.scope) ?: continue
            val getter = getterByOwnerField[ownerFqn to fa.nameAsString] ?: continue
            val line = fa.begin.map { it.line }.orElse(1)
            val oldStr = fa.toString()
            fa.replace(MethodCallExpr(fa.scope.clone(), getter))
            changes.add(
                Change(
                    javaFile,
                    line,
                    "Replace private NeoForge field read '$ownerFqn#${fa.nameAsString}' with public getter '$getter()'",
                    oldStr,
                    "${fa.scope}.$getter()",
                    Confidence.HIGH,
                    "f2n.1211.mapping.neoforge-private-field-getter",
                )
            )
            exec.match("f2n.1211.mapping.neoforge-private-field-getter", javaFile, line).accept()
            modified = true
        }
        return modified
    }
}

/** NeoForge carries rich text alongside the vanilla string translations. */
internal object Fabric1211ClientLanguageBridge {
    const val RULE = "f2n.1211.mapping.mixin-client-language-components"
    const val OWNER = "net/minecraft/client/resources/language/ClientLanguage"
    private const val COMPONENT = "net.minecraft.network.chat.Component"
    private const val CONSTRUCTOR = "(Ljava/util/Map;Z)V"
    private const val RICH_CONSTRUCTOR = "(Ljava/util/Map;ZLjava/util/Map;)V"
    private const val APPEND = "(Ljava/lang/String;Ljava/util/List;Ljava/util/Map;)V"
    private const val RICH_APPEND = "(Ljava/lang/String;Ljava/util/List;Ljava/util/Map;Ljava/util/Map;)V"
    private const val LOAD = "(Lnet/minecraft/server/packs/resources/ResourceManager;Ljava/util/List;Z)L$OWNER;"
    private const val JSON = "Lnet/minecraft/locale/Language;loadFromJson(Ljava/io/InputStream;Ljava/util/function/BiConsumer;"
    private const val RICH_JSON = "${JSON}Ljava/util/function/BiConsumer;)V"
    private const val EXTRA = "_f2nLanguageComponents"

    fun matches(annotation: String, selector: String): Boolean =
        (annotation == "Inject" && selector in setOf("<init>", "<init>$CONSTRUCTOR")) ||
            (annotation == "Redirect" && selector == "appendFrom$APPEND")

    fun rewrite(
        handler: MethodDeclaration,
        annotation: NormalAnnotationExpr,
        selector: StringLiteralExpr,
        imports: Map<String, String>,
        calls: Map<Pair<String, String>, Set<String>>,
    ): Boolean {
        val load = calls["loadFrom" to LOAD] ?: return false
        val types = handler.parameters.map { p ->
            val raw = p.type.asString().substringBefore('<')
            imports[raw] ?: raw
        }
        if (!handler.type.isVoidType || handler.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
                .any { it.identifier == EXTRA }) return false
        val parameterType: String
        val next: String
        val redirects: List<MethodCallExpr>
        val target: StringLiteralExpr?
        if (selector.value.startsWith("<init>")) {
            if (handler.isStatic || types != listOf("java.util.Map", "boolean",
                    "org.spongepowered.asm.mixin.injection.callback.CallbackInfo")) return false
            next = "<init>$RICH_CONSTRUCTOR"
            val callee = "L$OWNER;$next"
            if (callee !in load || callee !in calls["<init>" to CONSTRUCTOR].orEmpty() ||
                ("<init>" to RICH_CONSTRUCTOR) !in calls) return false
            parameterType = "java.util.Map<java.lang.String, $COMPONENT>"
            target = null
            redirects = emptyList()
        } else {
            if (!handler.isStatic || types.size < 2 || types.take(2) != listOf("java.io.InputStream", "java.util.function.BiConsumer") ||
                types.drop(2) !in listOf(emptyList(), listOf("String"), listOf("java.lang.String"))) return false
            next = "appendFrom$RICH_APPEND"
            val callee = "L$OWNER;$next"
            val rich = calls["appendFrom" to RICH_APPEND] ?: return false
            if (callee !in load || callee !in calls["appendFrom" to APPEND].orEmpty() ||
                RICH_JSON !in rich || "$JSON)V" in rich) return false
            val at = annotation.pairs.singleOrNull { it.nameAsString == "at" }?.value as? NormalAnnotationExpr ?: return false
            fun literal(name: String) = at.pairs.singleOrNull { it.nameAsString == name }?.value as? StringLiteralExpr
            target = literal("target") ?: return false
            if (literal("value")?.value != "INVOKE" || target.value != "$JSON)V") return false
            val input = handler.parameters[0].nameAsString
            val consumer = handler.parameters[1].nameAsString
            redirects = handler.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "loadFromJson" }
            if (redirects.isEmpty() || redirects.any { call ->
                    val scope = call.scope.orElse(null)?.toString() ?: return@any true
                    val arg = call.arguments.getOrNull(1)
                    val forwardsConsumer = arg is NameExpr && arg.nameAsString == consumer ||
                        arg is MethodCallExpr && arg.nameAsString == "andThen" &&
                            arg.scope.orElse(null)?.toString() == consumer && arg.arguments.size == 1
                    (imports[scope] ?: scope) != "net.minecraft.locale.Language" || call.arguments.size != 2 ||
                        call.arguments[0].toString() != input || !forwardsConsumer
                }) return false
            parameterType = "java.util.function.BiConsumer<java.lang.String, $COMPONENT>"
        }
        val type = JavaParser().parseType(parameterType).result.orElseThrow()
        handler.parameters.add(2, com.github.javaparser.ast.body.Parameter(type, EXTRA))
        selector.setString(next)
        target?.setString(RICH_JSON)
        redirects.forEach { it.addArgument(NameExpr(EXTRA)) }
        return true
    }
}
