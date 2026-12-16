package com.modporter.rules.forge1165to1182

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Whole-project typed AST pass for `--sdk-lock` Forge 1.16.5 -> 1.18.2 migrations.
 * Resolves 1.16.5 symbols against the paired 1.16.5 SDK before applying authoritative
 * 1.18.2 class/field/method rewrites, semantic contract migrations, Mixin remapping,
 * and static AccessTransformer emission (zero reflection, zero mod-specific hardcodes).
 */
internal class Forge1165To1182TypedApiPass(
    private val sdkContext: Forge1165SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.16.5 -> 1.18.2 typed API migration"
    override val order = 30
    override val registeredRuleIds = setOf(
        RULE_CLASS_RENAMES,
        RULE_MEMBER_RENAMES,
        RULE_SEMANTIC_CONTRACTS,
        RULE_MIXIN_REMAP,
    )

    companion object {
        const val RULE_CLASS_RENAMES = "forge1165-1182.typed-api-classes"
        const val RULE_MEMBER_RENAMES = "forge1165-1182.typed-api-members"
        const val RULE_SEMANTIC_CONTRACTS = "forge1165-1182.typed-api-semantics"
        const val RULE_MIXIN_REMAP = "forge1165-1182.mixin-remap"
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private data class ResolvedCall(
        val owner1165: String,
        val name: String,
        val arity: Int,
        val isStatic: Boolean,
    )

    private data class ResolvedField(
        val owner1165: String,
        val name: String,
    )

    private data class ResolvedOverride(
        val parentOwner1165: String,
        val name: String,
        val arity: Int,
    )

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        val targetIndex = sdkContext.targetIndex ?: return PassResult(name, emptyList())
        val mappings = sdkContext.mappings
        val javaFiles = Forge1165JavaLayout.javaFiles(project)
        if (javaFiles.isEmpty()) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }

        val solver = sdkContext.createSourceSolver(project)
        val config = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        if (solver != null) config.setSymbolResolver(JavaSymbolSolver(solver))
        StaticJavaParser.setConfiguration(config)

        val parsed = javaFiles.map { file ->
            val (before, isCleanUtf8) = Forge1165JavaLayout.readTextWithUtf8Flag(file)
            if (apply && !isCleanUtf8) {
                Files.writeString(file, before, UTF_8)
            }
            Triple(file, before, StaticJavaParser.parse(before))
        }

        val defaultModId = sdkContext.detectModId(project)
        val isOfficialSource = sdkContext.sourceMappingMode(project) == Forge1165SdkContext.MappingMode.MOJANG_OFFICIAL
        val rootSupportPkg = computeRootSupportPackage(parsed.map { it.third })
        val neededSupports = LinkedHashSet<String>()
        val registeredCapClasses = LinkedHashSet<String>()
        val primaryJavaRoot = Forge1165JavaLayout.sourceRoots(project, includeTests = false, resources = false)
            .map { project.resolve(it) }
            .firstOrNull { Files.isDirectory(it) }
            ?: javaFiles.first().parent
        val allUnits = parsed.map { it.third }
        val parsedImportMaps = parsed.associate { (_, _, cu) -> cu to buildImportMap(cu) }

        // Phase 0: Build whole-project type hierarchy, field/method return tables & orphaned packet specs
        val sourceHierarchy = LinkedHashMap<String, List<String>>()
        val sourceSuperclass = LinkedHashMap<String, String>()
        val sourceFieldTypes = LinkedHashMap<Pair<String, String>, String>()
        val sourceMethodReturnTypes = LinkedHashMap<Pair<String, String>, String>()
        val sourceMethodParamTypes = LinkedHashMap<Pair<String, String>, MutableList<List<String>>>()
        val sourceCtorParamTypes = LinkedHashMap<String, MutableList<List<String>>>()
        val sourceDeclaredMethodInfos = mutableListOf<Triple<String, String, List<String>>>()
        val sourceNonOverrideMethodKeys = HashSet<Triple<String, String, Int>>()
        val sourceClassFqns = LinkedHashSet<String>()
        for ((_, _, cu) in parsed) {
            val impMap = parsedImportMaps.getValue(cu)
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val fqn = typeFqn(cu, td)
                sourceClassFqns += fqn
                val parents = mutableListOf<String>()
                if (td is ClassOrInterfaceDeclaration) {
                    td.extendedTypes.firstOrNull()?.let { ext ->
                        val p = runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull()
                            ?: resolveTypeByImport(ext, impMap, cu)
                        if (p != null) {
                            sourceSuperclass[td.nameAsString] = p
                            parents += p
                        }
                    }
                    for (t in td.implementedTypes) {
                        val p = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                            ?: resolveTypeByImport(t, impMap, cu)
                        if (p != null) parents += p
                    }
                } else if (td is EnumDeclaration) {
                    for (t in td.implementedTypes) {
                        val p = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                            ?: resolveTypeByImport(t, impMap, cu)
                        if (p != null) parents += p
                    }
                }
                if (parents.isNotEmpty()) {
                    sourceHierarchy[fqn] = parents
                }
                for (fd in td.fields) {
                    val fieldTypeRaw = fd.commonType.asString()
                    val fieldClassType = fd.commonType as? ClassOrInterfaceType
                    val fieldTypeFqn = fieldClassType?.let { t ->
                        runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                            ?: resolveTypeByImport(t, impMap, cu)
                    } ?: fieldTypeRaw
                    val arg0Fqn = (fieldClassType?.typeArguments?.orElse(null)?.firstOrNull() as? ClassOrInterfaceType)?.let { t ->
                        runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                            ?: resolveTypeByImport(t, impMap, cu)
                    }
                    for (v in fd.variables) {
                        sourceFieldTypes[fqn to v.nameAsString] = fieldTypeFqn
                        sourceFieldTypes[td.nameAsString to v.nameAsString] = fieldTypeRaw
                        if (arg0Fqn != null) {
                            sourceFieldTypes["$fqn#${v.nameAsString}" to "<arg0>"] = arg0Fqn
                            sourceFieldTypes["${td.nameAsString}#${v.nameAsString}" to "<arg0>"] = arg0Fqn
                        }
                    }
                }
                for (md in td.methods) {
                    val retFqn = (md.type as? ClassOrInterfaceType)?.let { t ->
                        runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                            ?: resolveTypeByImport(t, impMap, cu)
                    } ?: md.type.asString()
                    sourceMethodReturnTypes[fqn to md.nameAsString] = retFqn
                    val pSimples = md.parameters.map { p -> p.typeAsString.substringBefore('<').substringAfterLast('.') }
                    sourceMethodParamTypes.getOrPut(fqn to md.nameAsString) { mutableListOf() } += pSimples
                    if (md.isStatic || md.annotations.none { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }) {
                        sourceDeclaredMethodInfos += Triple(fqn, md.nameAsString, pSimples)
                    }
                }
                for (cd in (td as? ClassOrInterfaceDeclaration)?.constructors.orEmpty()) {
                    val pSimples = cd.parameters.map { p -> p.typeAsString.substringBefore('<').substringAfterLast('.') }
                    sourceCtorParamTypes.getOrPut(fqn) { mutableListOf() } += pSimples
                    sourceCtorParamTypes.getOrPut(td.nameAsString) { mutableListOf() } += pSimples
                }
            }
            // Same-package type resolution fallback for parents missing explicit imports
            if (pkg.isNotEmpty()) {
                for (td in cu.findAll(TypeDeclaration::class.java)) {
                    val fqn = typeFqn(cu, td)
                    if (fqn in sourceHierarchy) continue
                    val extTypes = (td as? ClassOrInterfaceDeclaration)?.extendedTypes.orEmpty()
                    val implTypes = when (td) {
                        is ClassOrInterfaceDeclaration -> td.implementedTypes
                        is EnumDeclaration -> td.implementedTypes
                        else -> emptyList()
                    }
                    val rawParents = (extTypes + implTypes).mapNotNull { t ->
                        val simple = t.nameAsString.substringBefore('<')
                        if ("$pkg.$simple" in sourceClassFqns) "$pkg.$simple" else null
                    }
                    if (rawParents.isNotEmpty()) {
                        sourceHierarchy[fqn] = rawParents
                        extTypes.firstOrNull()?.let { ext ->
                            val simple = ext.nameAsString.substringBefore('<')
                            if ("$pkg.$simple" in sourceClassFqns) sourceSuperclass[td.nameAsString] = "$pkg.$simple"
                        }
                    }
                }
            }
        }
        val sourceSimpleNames = sourceClassFqns.mapTo(HashSet()) { it.substringAfterLast('.').substringAfterLast('$') }
        val sourceDeclaredMethodsByClass = HashMap<String, MutableSet<String>>()
        for ((ownerFqn, mName, pSimples) in sourceDeclaredMethodInfos) {
            sourceDeclaredMethodsByClass.getOrPut(ownerFqn) { HashSet() } += mName
            if (pSimples.any { it in sourceSimpleNames }) {
                sourceNonOverrideMethodKeys += Triple(ownerFqn, mName, pSimples.size)
            }
        }
        fun hasSourceDeclaredMethod(owner1165: String, name: String): Boolean {
            val visited = HashSet<String>()
            val q = ArrayDeque<String>()
            q += owner1165
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                if (!visited.add(cur)) continue
                if (sourceDeclaredMethodsByClass[cur]?.contains(name) == true) return true
                sourceHierarchy[cur]?.forEach { parent ->
                    if (parent in sourceClassFqns) q += parent
                }
            }
            return false
        }

        val catalogPrefixes = sdkContext.catalogPackagePrefixes
        val structuralCatalogRenames = resolveStructuralCatalogClasses(
            allUnits = allUnits,
            parsedImportMaps = parsedImportMaps,
            targetIndex = targetIndex,
            mappings = mappings,
            catalogPrefixes = catalogPrefixes,
            sourceClassFqns = sourceClassFqns,
            sourceHierarchy = sourceHierarchy,
            sourceFieldTypes = sourceFieldTypes,
            sourceMethodReturnTypes = sourceMethodReturnTypes,
        )
        fun mapCls(fqn: String, dotInner: Boolean = false): String {
            val structural = structuralCatalogRenames[fqn] ?: structuralCatalogRenames[fqn.replace('.', '$')]
            if (structural != null) return if (dotInner) structural.replace('$', '.') else structural
            return mappings.mapClassName(fqn, targetIndex, dotInner, catalogPrefixes)
        }

        val ancestorCache = HashMap<String, List<String>>()
        fun targetAncestorsOf(ownerFqn: String): List<String> = ancestorCache.getOrPut(ownerFqn) {
            val out = LinkedHashSet<String>()
            val visited = HashSet<String>()
            val queue = ArrayDeque<String>()
            queue += ownerFqn
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                sourceHierarchy[cur]?.forEach(queue::add)
                var variant = cur
                while ('.' in variant) {
                    val idx = variant.lastIndexOf('.')
                    variant = variant.substring(0, idx) + "$" + variant.substring(idx + 1)
                    sourceHierarchy[variant]?.forEach(queue::add)
                }
                val mapped = mapCls(cur)
                out += mapped
                out += targetIndex.ancestors(mapped)
                sdkContext.sourceIndex?.ancestors(cur)?.forEach { srcAnc ->
                    val mappedSrcAnc = mapCls(srcAnc)
                    out += mappedSrcAnc
                    out += targetIndex.ancestors(mappedSrcAnc)
                }
            }
            out.toList()
        }

        val blockRegsByClass = Forge1165SemanticRewriters.scanBlockRegistrations(allUnits, defaultModId)
        val tickableBeClasses = parsed.flatMap { (_, _, cu) ->
            cu.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { cls -> cls.implementedTypes.any { it.nameAsString == "ITickableTileEntity" } }
                .map { it.nameAsString }
        }.toSet()
        val tileEntityClasses = parsed.flatMap { (_, _, cu) ->
            cu.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { cls ->
                    val fqn = typeFqn(cu, cls)
                    "net.minecraft.world.level.block.entity.BlockEntity" in targetAncestorsOf(fqn) ||
                        cls.extendedTypes.any { it.nameAsString in setOf("TileEntity", "BlockEntity") }
                }
                .map { it.nameAsString }
        }.toSet()
        val superclassMap = sourceSuperclass.mapValues { (_, supFqn) ->
            mapCls(supFqn)
        }
        val heightAccessorHelpers = Forge1165SemanticRewriters.collectHeightAccessorHelpers(allUnits)
        val blockEntityFactoryHelpers = Forge1165SemanticRewriters.collectBlockEntityFactoryHelpers(allUnits, tileEntityClasses)
        val biFunctionAdaptedMethods = linkedSetOf<Triple<String, String, Int>>()
        for (cu0 in allUnits) {
            for (cls0 in cu0.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsFqn0 = typeFqn(cu0, cls0)
                for (m0 in cls0.methods) {
                    val supParam0 = m0.parameters.firstOrNull { p ->
                        val t = p.type as? ClassOrInterfaceType ?: return@firstOrNull false
                        if (t.nameAsString != "Supplier") return@firstOrNull false
                        val inner = t.typeArguments.orElse(null)?.firstOrNull()?.asString()?.substringBefore('<') ?: return@firstOrNull false
                        inner in tileEntityClasses
                    } ?: continue
                    val pName0 = supParam0.nameAsString
                    val has2ArgLambdaGet = m0.findAll(MethodCallExpr::class.java).any { c ->
                        c.nameAsString == "get" && c.arguments.isEmpty() &&
                            c.scope.map { it.toString() == pName0 }.orElse(false) &&
                            c.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).map { it.parameters.size == 2 }.orElse(false)
                    }
                    if (has2ArgLambdaGet) {
                        biFunctionAdaptedMethods += Triple(clsFqn0, m0.nameAsString, m0.parameters.size)
                    }
                }
            }
        }
        val postStructuralMethodParamTypes = sourceMethodParamTypes.mapValues { (key, sigList) ->
            if (biFunctionAdaptedMethods.none { it.first == key.first && it.second == key.second }) {
                sigList
            } else {
                sigList.map { params ->
                    if (Triple(key.first, key.second, params.size) in biFunctionAdaptedMethods) {
                        params.map { if (it == "Supplier") "BiFunction" else it }
                    } else params
                }
            }
        }
        val orphanedPackets = Forge1165SemanticRewriters.scanOrphanedPackets(allUnits, targetIndex, sourceClassFqns)
        val deferredRegistries = Forge1165SemanticRewriters.collectDeferredRegistries(allUnits, ::targetAncestorsOf, parsedImportMaps)
        val placementAndFeaturePlan = Forge1165SemanticRewriters.collectPlacementAndFeaturePlan(allUnits, parsedImportMaps)
        val staticGetAttributesClasses = parsed.flatMap { (_, _, cu) ->
            cu.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { cls ->
                    val fqn = typeFqn(cu, cls)
                    "net.minecraft.world.entity.LivingEntity" in targetAncestorsOf(fqn) &&
                        cls.methods.any { m -> m.isStatic && m.nameAsString == "getAttributes" && m.parameters.isEmpty() }
                }
                .map { typeFqn(cu, it) }
        }.toSet()

        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        for ((file, before, cu) in parsed) {
            val rel = project.relativize(file)
            // Phase A: Resolve 1.16.5 symbols BEFORE mutating AST or imports
            val resolvedCalls = IdentityHashMap<MethodCallExpr, ResolvedCall>()
            val resolvedFields = IdentityHashMap<FieldAccessExpr, ResolvedField>()
            val resolvedNameFields = IdentityHashMap<NameExpr, ResolvedField>()
            val resolvedMethodRefs = IdentityHashMap<com.github.javaparser.ast.expr.MethodReferenceExpr, Pair<String, String>>()
            val resolvedOverrides = IdentityHashMap<MethodDeclaration, ResolvedOverride>()
            val allOverrideMethods = LinkedHashSet<MethodDeclaration>()
            val resolvedTypeNames = IdentityHashMap<ClassOrInterfaceType, String>()
            val importMap = parsedImportMaps.getValue(cu)

            fun exprOwner(e: Expression): String? =
                resolveExprOwner1165(e, importMap, cu, sdkContext.sourceIndex, targetIndex, ::targetAncestorsOf, sourceFieldTypes, sourceMethodReturnTypes, sourceClassFqns)

            for (call in cu.findAll(MethodCallExpr::class.java)) {
                runCatching {
                    val resolved = call.resolve()
                    val owner = resolved.declaringType().qualifiedName
                    resolvedCalls[call] = ResolvedCall(owner, resolved.name, call.arguments.size, resolved.isStatic)
                }.onFailure {
                    val scopeExpr = call.scope.orElse(null)
                    val owner = when (scopeExpr) {
                        null -> enclosingTypeFqn(call, cu, importMap, sourceClassFqns)
                        is ThisExpr, is SuperExpr -> resolveThisOrSuperOwner(scopeExpr, cu, importMap, sourceClassFqns)
                        else -> exprOwner(scopeExpr)
                    }
                    if (owner != null) {
                        val isStatic = scopeExpr is NameExpr && importMap.containsKey(scopeExpr.nameAsString)
                        resolvedCalls[call] = ResolvedCall(owner, call.nameAsString, call.arguments.size, isStatic)
                    }
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                runCatching {
                    val resolved = fa.resolve()
                    if (resolved.isField) {
                        val f = resolved.asField()
                        val owner = f.declaringType().qualifiedName
                        resolvedFields[fa] = ResolvedField(owner, f.name)
                    }
                }.onFailure {
                    val owner = when (val sc = fa.scope) {
                        is ThisExpr, is SuperExpr -> resolveThisOrSuperOwner(sc, cu, importMap, sourceClassFqns)
                        else -> exprOwner(sc)
                    }
                    if (owner != null) {
                        resolvedFields[fa] = ResolvedField(owner, fa.nameAsString)
                    }
                }
            }
            for (ne in cu.findAll(NameExpr::class.java)) {
                runCatching {
                    val resolved = ne.resolve()
                    if (resolved.isField) {
                        val f = resolved.asField()
                        val owner = f.declaringType().qualifiedName
                        resolvedNameFields[ne] = ResolvedField(owner, f.name)
                    }
                }.onFailure {
                    val parent = ne.parentNode.orElse(null)
                    val isQualifier = (parent is FieldAccessExpr && parent.scope === ne) ||
                        (parent is MethodCallExpr && parent.scope.orElse(null) === ne)
                    if (!(isQualifier && ne.nameAsString in importMap) && !isLocalOrParamName(ne)) {
                        val encTd = ne.findAncestor(TypeDeclaration::class.java).orElse(null)
                        val declaredLocally = encTd?.fields?.any { f ->
                            f.variables.any { v -> v.nameAsString == ne.nameAsString }
                        } == true
                        val enc = if (!declaredLocally) enclosingTypeFqn(ne, cu, importMap, sourceClassFqns) else null
                        if (enc != null && targetAncestorsOf(enc).any { anc ->
                                mappings.mapField(anc, ne.nameAsString, targetIndex) != null
                            }
                        ) {
                            resolvedNameFields[ne] = ResolvedField(enc, ne.nameAsString)
                        }
                    }
                }
            }
            fun resolveMethodRefOwner(mref: com.github.javaparser.ast.expr.MethodReferenceExpr): String? {
                val sc = mref.scope
                return when (sc) {
                    is ThisExpr, is SuperExpr -> resolveThisOrSuperOwner(sc, cu, importMap, sourceClassFqns)
                    is com.github.javaparser.ast.expr.TypeExpr -> {
                        val ct = sc.type as? ClassOrInterfaceType
                        if (ct != null) {
                            val raw = ct.asString().substringBefore('<')
                            if ('.' !in raw) {
                                var walk: Node? = mref.parentNode.orElse(null)
                                var resolvedLocal: String? = null
                                while (walk != null && resolvedLocal == null) {
                                    when (walk) {
                                        is MethodDeclaration -> {
                                            val pt = walk.parameters.firstOrNull { it.nameAsString == raw }?.type as? ClassOrInterfaceType
                                            if (pt != null) resolvedLocal = resolveTypeByImport(pt, importMap, cu, sourceClassFqns)
                                        }
                                        is com.github.javaparser.ast.body.ConstructorDeclaration -> {
                                            val pt = walk.parameters.firstOrNull { it.nameAsString == raw }?.type as? ClassOrInterfaceType
                                            if (pt != null) resolvedLocal = resolveTypeByImport(pt, importMap, cu, sourceClassFqns)
                                        }
                                        is com.github.javaparser.ast.stmt.BlockStmt -> {
                                            val vt = walk.findAll(VariableDeclarator::class.java).firstOrNull { vd ->
                                                vd.nameAsString == raw &&
                                                    vd.begin.flatMap { b -> mref.begin.map { mb -> b.isBefore(mb) } }.orElse(true)
                                            }?.type as? ClassOrInterfaceType
                                            if (vt != null) resolvedLocal = resolveTypeByImport(vt, importMap, cu, sourceClassFqns)
                                        }
                                        is TypeDeclaration<*> -> {
                                            val fType = sourceFieldTypes[typeFqn(cu, walk) to raw]
                                            if (fType != null) {
                                                resolvedLocal = if ('.' in fType) fType else (importMap[fType] ?: fType)
                                            }
                                        }
                                    }
                                    walk = walk.parentNode.orElse(null)
                                }
                                if (resolvedLocal != null) return resolvedLocal
                            } else {
                                val parts = raw.split('.')
                                val candidateClass = resolvedTypeNames[ct] ?: resolveTypeByImport(ct, importMap, cu, sourceClassFqns)
                                val mappedCls = candidateClass?.let { mapCls(it) }
                                val srcIdx = sdkContext.sourceIndex
                                val isKnownClass = candidateClass != null && (
                                    (srcIdx != null && (srcIdx.has(candidateClass) || srcIdx.has(candidateClass.replace('.', '$')))) ||
                                        (mappedCls != null && (targetIndex.has(mappedCls) || targetIndex.has(mappedCls.replace('.', '$')))) ||
                                        candidateClass in sourceClassFqns ||
                                        candidateClass.let {
                                            val ld = it.lastIndexOf('.')
                                            ld > 0 && (it.substring(0, ld) + "$" + it.substring(ld + 1)) in sourceClassFqns
                                        }
                                    )
                                if (isKnownClass) return candidateClass
                                val headCls = resolveTypeByImport(StaticJavaParser.parseClassOrInterfaceType(parts[0]), importMap, cu, sourceClassFqns)
                                    ?: exprOwner(NameExpr(parts[0]))
                                if (headCls != null && parts.size >= 2) {
                                    var curType: String? = headCls
                                    for (i in 1 until parts.size) {
                                        val fldName = parts[i]
                                        val c = curType ?: break
                                        curType = sourceFieldTypes[c to fldName]?.let { if ('.' in it) it else (importMap[it] ?: it) }
                                            ?: run {
                                                val f = srcIdx?.findField(c.replace('.', '$'), fldName) ?: srcIdx?.findField(c, fldName)
                                                val desc = f?.desc ?: targetAncestorsOf(c).firstNotNullOfOrNull { anc ->
                                                    val mn = mappings.mapField(anc, fldName, targetIndex)?.mojName ?: fldName
                                                    targetIndex.findField(anc, mn)?.desc
                                                }
                                                if (desc != null && desc.startsWith("L") && desc.endsWith(";")) {
                                                    desc.substring(1, desc.length - 1).replace('/', '.')
                                                } else null
                                            }
                                    }
                                    if (curType != null) return curType
                                }
                            }
                            resolvedTypeNames[ct] ?: resolveTypeByImport(ct, importMap, cu, sourceClassFqns)
                        } else {
                            exprOwner(sc)
                        }
                    }
                    else -> exprOwner(sc)
                }
            }
            for (mref in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)) {
                val owner = resolveMethodRefOwner(mref)
                if (owner != null) {
                    resolvedMethodRefs[mref] = owner to mref.identifier
                }
            }
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val clsFqn = typeFqn(cu, td)
                val ancestors = targetAncestorsOf(clsFqn)
                for (method in td.methods) {
                    val hasOverride = method.annotations.any { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                    if (hasOverride) {
                        allOverrideMethods += method
                        if (ancestors.isEmpty()) continue
                        for (anc in ancestors) {
                            if (mappings.mapMethod(anc, method.nameAsString, method.parameters.size, targetIndex).isNotEmpty()) {
                                resolvedOverrides[method] = ResolvedOverride(anc, method.nameAsString, method.parameters.size)
                                break
                            }
                        }
                        continue
                    }
                    if (method.isStatic || method.isPrivate || ancestors.isEmpty()) continue
                    if (method.nameAsString in setOf("saveAdditional", "newBlockEntity", "getUpdatePacket", "getTicker", "load", "place")) continue
                    val arity = method.parameters.size
                    for (anc in ancestors) {
                        if (!targetIndex.has(anc)) continue
                        if (targetIndex.findMethodByArity(anc, method.nameAsString, arity).isNotEmpty()) continue
                        val cands = mappings.mapMethod(anc, method.nameAsString, arity, targetIndex)
                            .filter { cand ->
                                val paramsSig = cand.desc.substring(0, cand.desc.indexOf(')') + 1)
                                val tm = targetIndex.findMethod(anc, cand.mojName, paramsSig)
                                cand.mojName != method.nameAsString &&
                                    tm != null &&
                                    tm.isVisible &&
                                    !tm.isStatic &&
                                    !tm.isFinal &&
                                    (method.typeAsString == "void") == (tm.returnType == "V")
                            }
                            .filter { cand ->
                                val paramClasses = parseDescClasses(cand.desc)
                                paramClasses.size == arity && method.parameters.indices.all { idx ->
                                    val p = method.getParameter(idx)
                                    val expected = paramClasses[idx]
                                    if (expected.isEmpty() || expected == "java.lang.Object") true
                                    else {
                                        val pType = p.type as? ClassOrInterfaceType ?: return@all false
                                        val pFqn = runCatching { p.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                                            ?: resolveTypeByImport(pType, importMap, cu, sourceClassFqns)
                                            ?: return@all true
                                        val mappedP = mapCls(pFqn)
                                        mappedP == expected || targetIndex.isSubtype(mappedP, expected) || expected in targetAncestorsOf(pFqn)
                                    }
                                }
                            }
                        if (cands.map { it.mojName }.distinct().size == 1) {
                            resolvedOverrides[method] = ResolvedOverride(anc, method.nameAsString, arity)
                            break
                        }
                    }
                }
            }
            // Anonymous classes: new ItemGroup(...) { @Override public ItemStack createIcon() ... }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val body = oce.anonymousClassBody.orElse(null) ?: continue
                val baseFqn = runCatching { oce.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?: resolveTypeByImport(oce.type, importMap, cu, sourceClassFqns)
                    ?: continue
                val ancestors = targetAncestorsOf(baseFqn)
                for (method in body.filterIsInstance<MethodDeclaration>()) {
                    val hasOverride = method.annotations.any { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                    if (!hasOverride) continue
                    allOverrideMethods += method
                    for (anc in ancestors) {
                        if (mappings.mapMethod(anc, method.nameAsString, method.parameters.size, targetIndex).isNotEmpty()) {
                            resolvedOverrides[method] = ResolvedOverride(anc, method.nameAsString, method.parameters.size)
                            break
                        }
                    }
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                val fqn = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?: resolveTypeByImport(t, importMap, cu, sourceClassFqns)
                if (fqn != null) resolvedTypeNames[t] = fqn
            }

            // Phase B: Semantic contract rewrites & Mixin remapping
            val addImports = LinkedHashSet<String>()
            val semanticChanged = Forge1165SemanticRewriters.applyStructuralRewrites(
                cu = cu,
                project = project,
                sdkContext = sdkContext,
                blockRegsByClass = blockRegsByClass,
                tickableBeClasses = tickableBeClasses,
                addImports = addImports,
                tileEntityClasses = tileEntityClasses,
                superclassMap = superclassMap,
                targetAncestorsOf = ::targetAncestorsOf,
                exprOwnerOf = ::exprOwner,
                enclosingClassOf = { n -> enclosingTypeFqn(n, cu, importMap, sourceClassFqns) },
                orphanedPackets = orphanedPackets,
                fieldTypeLookup = { clsKey, fieldName -> sourceFieldTypes[clsKey to fieldName] },
                rootSupportPkg = rootSupportPkg,
                neededSupports = neededSupports,
                registeredCapClasses = registeredCapClasses,
                heightAccessorHelpers = heightAccessorHelpers,
                blockEntityFactoryHelpers = blockEntityFactoryHelpers,
                deferredRegistries = deferredRegistries,
                placementAndFeaturePlan = placementAndFeaturePlan,
                staticGetAttributesClasses = staticGetAttributesClasses,
            )
            val mixinChanged = Forge1165SemanticRewriters.rewriteMixinAnnotations(
                cu = cu,
                mappings = mappings,
                targetIndex = targetIndex,
                targetJar = sdkContext.sdkPair.target,
                addImports = addImports,
            )

            // Re-resolve MethodCallExpr / FieldAccessExpr / ClassOrInterfaceType clones introduced by Phase B rewrites
            if (semanticChanged || mixinChanged) {
                for (call in cu.findAll(MethodCallExpr::class.java)) {
                    if (call in resolvedCalls) continue
                    val scopeExpr = call.scope.orElse(null)
                    val owner = when (scopeExpr) {
                        null -> enclosingTypeFqn(call, cu, importMap, sourceClassFqns)
                        is ThisExpr, is SuperExpr -> resolveThisOrSuperOwner(scopeExpr, cu, importMap, sourceClassFqns)
                        else -> exprOwner(scopeExpr)
                    }
                    if (owner != null) {
                        val isStatic = scopeExpr is NameExpr && importMap.containsKey(scopeExpr.nameAsString)
                        resolvedCalls[call] = ResolvedCall(owner, call.nameAsString, call.arguments.size, isStatic)
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    if (fa in resolvedFields) continue
                    val owner = when (val sc = fa.scope) {
                        is ThisExpr, is SuperExpr -> resolveThisOrSuperOwner(sc, cu, importMap, sourceClassFqns)
                        else -> exprOwner(sc)
                    }
                    if (owner != null) {
                        resolvedFields[fa] = ResolvedField(owner, fa.nameAsString)
                    }
                }
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (t in resolvedTypeNames) continue
                    val fqn = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                        ?: resolveTypeByImport(t, importMap, cu, sourceClassFqns)
                    if (fqn != null) resolvedTypeNames[t] = fqn
                }
                for (mref in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)) {
                    if (mref in resolvedMethodRefs) continue
                    val owner = resolveMethodRefOwner(mref)
                    if (owner != null) {
                        resolvedMethodRefs[mref] = owner to mref.identifier
                    }
                }
            }

            // Phase C: Authoritative member & class renames
            var memberChanged = false
            val removedCatalogFqns = LinkedHashSet<String>()
            for ((call, rc) in resolvedCalls) {
                if (call.findCompilationUnit().isEmpty) continue // removed by semantic rewriter
                if (call.nameAsString != rc.name || call.arguments.size != rc.arity) continue // already rewritten in Phase B
                if (Triple(rc.owner1165, rc.name, rc.arity) in sourceNonOverrideMethodKeys) continue
                val ancestors = targetAncestorsOf(rc.owner1165)
                if (call.scope.isEmpty || call.scope.get() is ThisExpr) {
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (encCls != null && encCls.methods.any { m ->
                            m.nameAsString == rc.name && m.parameters.size == rc.arity && (
                                m.isPrivate || (
                                    m !in resolvedOverrides && ancestors.none { anc ->
                                        mappings.mapMethod(anc, rc.name, rc.arity, targetIndex).any { cand ->
                                            val candParams = cand.desc.substring(0, cand.desc.indexOf(')') + 1)
                                            targetIndex.findMethod(anc, cand.mojName, candParams)?.isVisible == true
                                        }
                                    }
                                )
                            )
                        }
                    ) {
                        continue
                    }
                }
                var matched = false
                var resolvedTargetDesc: String? = null
                val directOverloads = mutableListOf<String>()
                val alreadyValidOfficial = isOfficialSource && !rc.name.startsWith("func_") && ancestors.any { anc ->
                    targetIndex.declaredMethods(anc).any { it.name == rc.name && it.arity == rc.arity }
                }
                if (!alreadyValidOfficial) {
                    for (anc in ancestors) {
                        val candidates = mappings.mapMethod(anc, rc.name, rc.arity, targetIndex)
                        val validCandidates = candidates.filter { cand ->
                            val candParams = cand.desc.substring(0, cand.desc.indexOf(')') + 1)
                            targetIndex.findMethod(anc, cand.mojName, candParams) != null
                        }
                        val sameNameVisible = targetIndex.findMethodByArity(anc, rc.name, rc.arity).filter { it.isVisible }
                        val targetMember: Forge1165To1182Mappings.MethodTarget? = when {
                            validCandidates.size == 1 && (sameNameVisible.isEmpty() || validCandidates.single().mojName == rc.name) ->
                                validCandidates.single()
                            validCandidates.isNotEmpty() -> {
                                data class ScoredChoice(
                                    val mojName: String,
                                    val desc: String,
                                    val isRename: Boolean,
                                    val target: Forge1165To1182Mappings.MethodTarget?,
                                    val score: Int,
                                )
                                val choices = buildList {
                                    for (cand in validCandidates) {
                                        add(ScoredChoice(cand.mojName, cand.desc, cand.mojName != rc.name, cand, scoreCallAgainstDesc(call, cand.desc, ::exprOwner, ::mapCls, ::targetAncestorsOf, targetIndex)))
                                    }
                                    for (m in sameNameVisible) {
                                        if (validCandidates.none { it.mojName == m.name && it.desc == m.desc }) {
                                            add(ScoredChoice(m.name, m.desc, false, null, scoreCallAgainstDesc(call, m.desc, ::exprOwner, ::mapCls, ::targetAncestorsOf, targetIndex)))
                                        }
                                    }
                                }
                                val best = choices.maxWithOrNull(compareBy<ScoredChoice> { it.score }.thenBy { it.isRename })
                                if (best != null && best.target == null) {
                                    resolvedTargetDesc = best.desc
                                    matched = true
                                    null
                                } else {
                                    best?.target
                                }
                            }
                            else -> candidates.firstOrNull { cand ->
                                targetIndex.findMethod(anc, cand.mojName, cand.desc.substring(0, cand.desc.indexOf(')') + 1)) != null
                            }
                        }
                        if (matched) break
                        if (targetMember != null) {
                            val candParams = targetMember.desc.substring(0, targetMember.desc.indexOf(')') + 1)
                            val candVisible = targetIndex.findMethod(anc, targetMember.mojName, candParams)?.isVisible != false
                            if (targetMember.mojName != rc.name && !candVisible && sameNameVisible.isNotEmpty()) {
                                continue
                            }
                            if (call.nameAsString != targetMember.mojName) {
                                call.setName(targetMember.mojName)
                                memberChanged = true
                            }
                            resolvedTargetDesc = targetMember.desc
                            checkMemberAccess(project, anc, targetMember.mojName, targetMember.desc, isField = false, targetIndex, mappings)
                            matched = true
                            break
                        }
                    }
                }
                if (!matched) {
                    val primaryNewOwner = mapCls(rc.owner1165)
                    val direct = targetIndex.findMethodByArity(primaryNewOwner, rc.name, rc.arity)
                    if (direct.isNotEmpty()) {
                        directOverloads.addAll(direct.map { it.desc })
                        if (direct.size == 1) {
                            resolvedTargetDesc = direct.single().desc
                            if (!direct.single().isVisible) {
                                val m = direct.single()
                                checkMemberAccess(project, m.owner, m.name, m.desc, isField = false, targetIndex, mappings)
                            }
                        }
                    } else if (direct.isEmpty() && targetIndex.has(primaryNewOwner) &&
                        !primaryNewOwner.startsWith("net.minecraft.") && !primaryNewOwner.startsWith("net.minecraftforge.")
                    ) {
                        val caseCands = targetIndex.ancestors(primaryNewOwner).flatMap { anc ->
                            targetIndex.declaredMethods(anc).filter { m ->
                                m.arity == rc.arity && m.isStatic == rc.isStatic &&
                                    m.name.equals(rc.name, ignoreCase = true) && m.name != rc.name
                            }
                        }.distinctBy { it.name }
                        if (caseCands.size == 1) {
                            call.setName(caseCands.single().name)
                            resolvedTargetDesc = caseCands.single().desc
                            memberChanged = true
                        } else {
                            val catalogTermRename = mapOf(
                                "itemGroup" to "creativeModeTab",
                                "container" to "menu",
                                "tileEntity" to "blockEntity",
                                "simpleTileEntity" to "simpleBlockEntity",
                            )[rc.name]
                            val termCands = if (catalogTermRename != null) {
                                targetIndex.ancestors(primaryNewOwner).flatMap { anc ->
                                    targetIndex.declaredMethods(anc).filter { m ->
                                        m.arity == rc.arity && m.isStatic == rc.isStatic && m.name == catalogTermRename
                                    }
                                }.distinctBy { it.name }
                            } else emptyList()
                            if (termCands.size == 1) {
                                call.setName(termCands.single().name)
                                resolvedTargetDesc = termCands.single().desc
                                memberChanged = true
                            } else {
                                // Bytecode-driven prefix rename for evolved catalog libraries (e.g. pickBlock -> pick)
                                val prefixCands = targetIndex.ancestors(primaryNewOwner).flatMap { anc ->
                                    targetIndex.declaredMethods(anc).filter { m ->
                                        m.arity == rc.arity && m.isStatic == rc.isStatic &&
                                            m.name.length >= 3 && rc.name.startsWith(m.name) && rc.name != m.name
                                    }
                                }.distinctBy { it.name }
                                if (prefixCands.size == 1) {
                                    call.setName(prefixCands.single().name)
                                    resolvedTargetDesc = prefixCands.single().desc
                                    memberChanged = true
                                }
                            }
                        }
                    }
                    // Removed 1-arg RenderType textured helper on catalog RenderType subclass
                    if (direct.isEmpty() && resolvedTargetDesc == null && targetIndex.has(primaryNewOwner) &&
                        sdkContext.isCatalogPackage(rc.owner1165) && call.arguments.size == 1 &&
                        "net.minecraft.client.renderer.RenderType" in targetIndex.ancestors(primaryNewOwner) &&
                        "texture" in rc.name.lowercase()
                    ) {
                        val texArg = call.getArgument(0).clone()
                        val scopeName = call.scope.map { it.toString() }.orElse(primaryNewOwner.substringAfterLast('.'))
                        val hasRtTextured = targetIndex.declaredMethods(primaryNewOwner).any { it.name == "rtTextured" && it.arity == 5 }
                        if (hasRtTextured) {
                            call.replace(
                                StaticJavaParser.parseExpression<Expression>(
                                    "$scopeName.rtTextured($texArg, VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX, $texArg, b -> b.setShaderState(new RenderStateShard.ShaderStateShard(GameRenderer::getPositionTexShader)))"
                                )
                            )
                            addImports += "com.mojang.blaze3d.vertex.VertexFormat"
                            addImports += "com.mojang.blaze3d.vertex.DefaultVertexFormat"
                            addImports += "net.minecraft.client.renderer.RenderStateShard"
                            addImports += "net.minecraft.client.renderer.GameRenderer"
                            memberChanged = true
                            continue
                        } else {
                            call.replace(StaticJavaParser.parseExpression<Expression>("RenderType.entityTranslucent($texArg)"))
                            addImports += "net.minecraft.client.renderer.RenderType"
                            memberChanged = true
                            continue
                        }
                    }
                }
                // Trailing LevelHeightAccessor parameter injection when 1.18.2 overload expects +1 LevelHeightAccessor
                val ownerForHeight = mapCls(rc.owner1165)
                if (targetIndex.has(ownerForHeight) && injectTrailingLevelHeightAccessor(call, ownerForHeight, directOverloads, resolvedTargetDesc, ::exprOwner, targetIndex, addImports)) {
                    resolvedTargetDesc = targetIndex.findMethodByArity(ownerForHeight, call.nameAsString, call.arguments.size).singleOrNull()?.desc ?: resolvedTargetDesc
                    memberChanged = true
                }
                val descToAdapt = resolvedTargetDesc ?: directOverloads.firstOrNull()
                if (descToAdapt != null) {
                    if (adaptStringArgsToComponent(call, descToAdapt, ::exprOwner, addImports)) {
                        memberChanged = true
                    }
                    if (adaptMissingCatalogEnumArgs(call, descToAdapt, importMap, targetIndex, addImports, removedCatalogFqns, ::mapCls)) {
                        memberChanged = true
                    }
                    if (adaptIdentityLambdaToConsumer(call, descToAdapt)) {
                        memberChanged = true
                    }
                    if (adaptRenderTypeShaderState(call, descToAdapt, addImports)) {
                        memberChanged = true
                    }
                    if (adaptBiomeHolderArgs(call, descToAdapt, ::exprOwner, ::targetAncestorsOf)) {
                        memberChanged = true
                    }
                    // ChunkMap.getPlayers(...) or any List-returning call directly piped into Stream operations
                    if (descToAdapt.endsWith(")Ljava/util/List;")) {
                        val parent = call.parentNode.orElse(null)
                        if (parent is MethodCallExpr && parent.scope.orElse(null) === call &&
                            parent.nameAsString in setOf("filter", "map", "flatMap", "collect", "anyMatch", "allMatch", "noneMatch", "findFirst", "findAny")
                        ) {
                            val streamCall = MethodCallExpr(null, "stream")
                            parent.setScope(streamCall)
                            streamCall.setScope(call)
                            memberChanged = true
                        }
                    }
                }
                if (adaptBiomeHolderArgsFromMod(call, rc.owner1165, rc.name, sourceMethodParamTypes, ::targetAncestorsOf, ::exprOwner)) {
                    memberChanged = true
                }
                if (rc.name == "getArmorModel" &&
                    mapCls(rc.owner1165) == "net.minecraftforge.client.ForgeHooksClient" &&
                    adaptForgeHooksArmorModelCast(call)
                ) {
                    memberChanged = true
                }
            }

            for ((fa, rf) in resolvedFields) {
                if (fa.findCompilationUnit().isEmpty) continue
                if (rf.owner1165 to rf.name in sourceFieldTypes) continue
                val ancestors = targetAncestorsOf(rf.owner1165)
                var matched = false
                var targetFieldDesc: String? = null
                val alreadyValidOfficialField = isOfficialSource && !rf.name.startsWith("field_") && ancestors.any { anc ->
                    targetIndex.findField(anc, rf.name) != null
                }
                if (!alreadyValidOfficialField) {
                    for (anc in ancestors) {
                        val mappedField = mappings.mapField(anc, rf.name, targetIndex)
                        if (mappedField != null) {
                            if (fa.nameAsString != mappedField.mojName) {
                                fa.setName(mappedField.mojName)
                                memberChanged = true
                            }
                            targetFieldDesc = targetIndex.findField(anc, mappedField.mojName)?.desc
                            checkMemberAccess(project, anc, mappedField.mojName, "", isField = true, targetIndex, mappings)
                            matched = true
                            break
                        }
                    }
                }
                if (!matched) {
                    val primaryNewOwner = mapCls(rf.owner1165)
                    val direct = targetIndex.findField(primaryNewOwner, rf.name)
                    if (direct != null) {
                        targetFieldDesc = direct.desc
                        if (!direct.isVisible) {
                            checkMemberAccess(project, direct.owner, direct.name, "", isField = true, targetIndex, mappings)
                        }
                    } else if (!primaryNewOwner.startsWith("net.minecraft.") && !primaryNewOwner.startsWith("net.minecraftforge.") && targetIndex.has(primaryNewOwner)) {
                        val wantNorm = rf.name.replace("_", "").lowercase()
                        val fuzzyFields = targetIndex.ancestors(primaryNewOwner).flatMap { anc ->
                            targetIndex.declaredFields(anc).filter { f ->
                                f.name.replace("_", "").lowercase() == wantNorm
                            }
                        }.distinctBy { it.name }
                        if (fuzzyFields.size == 1) {
                            val hit = fuzzyFields.single()
                            if (fa.nameAsString != hit.name) {
                                fa.setName(hit.name)
                                memberChanged = true
                            }
                            targetFieldDesc = hit.desc
                        } else if (fa.scope.toString() == primaryNewOwner.substringAfterLast('.')) {
                            val pubStaticFields = targetIndex.declaredFields(primaryNewOwner)
                                .filter { it.isPublic && it.isStatic && it.isFinal && it.desc.startsWith("L") && it.desc.endsWith(";") }
                            val idTypeCounts = pubStaticFields
                                .map { it.desc.substring(1, it.desc.length - 1).replace('/', '.') }
                                .filter { fqnCand ->
                                    "net.minecraft.resources.ResourceLocation" in targetIndex.ancestors(fqnCand) &&
                                        targetIndex.constructors(fqnCand).any { it.isPublic && it.desc == "(Ljava/lang/String;Ljava/lang/String;)V" }
                                }
                                .groupingBy { it }
                                .eachCount()
                            val idTypeFqn = idTypeCounts.maxByOrNull { it.value }?.key
                            if (idTypeFqn != null && pubStaticFields.size >= 3) {
                                val pkgParts = primaryNewOwner.split('.')
                                val tldSet = setOf("com", "net", "org", "io", "me", "dev", "uk", "de", "fr", "jp", "cn", "ru", "app", "gg", "xyz", "top", "cc")
                                val ns = (if (pkgParts.firstOrNull() in tldSet) pkgParts.getOrNull(2) else pkgParts.getOrNull(1))
                                    ?.takeIf { it.isNotEmpty() } ?: "minecraft"
                                val snake = Regex("""([a-z0-9])([A-Z])""").replace(rf.name, "${'$'}1_${'$'}2").lowercase()
                                val idSimple = idTypeFqn.substringAfterLast('.').replace('$', '.')
                                fa.replace(StaticJavaParser.parseExpression<Expression>("new $idSimple(\"$ns\", \"$snake\")"))
                                addImports += if ('$' in idTypeFqn) idTypeFqn.substringBefore('$') else idTypeFqn
                                memberChanged = true
                            }
                        }
                    }
                }
                if (targetFieldDesc != null &&
                    targetFieldDesc.startsWith("Lnet/minecraftforge/common/ForgeConfigSpec$") &&
                    targetFieldDesc.endsWith("Value;")
                ) {
                    val parent = fa.parentNode.orElse(null)
                    val alreadyGet = parent is MethodCallExpr && parent.scope.orElse(null) === fa && parent.nameAsString == "get"
                    if (!alreadyGet) {
                        fa.replace(MethodCallExpr(fa.clone(), "get"))
                        memberChanged = true
                    }
                }
            }

            for ((ne, rf) in resolvedNameFields) {
                if (ne.findCompilationUnit().isEmpty) continue
                if (rf.owner1165 to rf.name in sourceFieldTypes) continue
                val ancestors = targetAncestorsOf(rf.owner1165)
                val alreadyValidOfficialField = isOfficialSource && !rf.name.startsWith("field_") && ancestors.any { anc ->
                    targetIndex.findField(anc, rf.name) != null
                }
                if (alreadyValidOfficialField) {
                    val directOwner = ancestors.firstOrNull { targetIndex.findField(it, rf.name) != null }
                    if (directOwner != null) {
                        checkMemberAccess(project, directOwner, rf.name, "", isField = true, targetIndex, mappings)
                    }
                    continue
                }
                for (anc in ancestors) {
                    val mappedField = mappings.mapField(anc, rf.name, targetIndex)
                    if (mappedField != null) {
                        if (ne.nameAsString != mappedField.mojName) {
                            ne.setName(mappedField.mojName)
                            memberChanged = true
                        }
                        checkMemberAccess(project, anc, mappedField.mojName, "", isField = true, targetIndex, mappings)
                        break
                    }
                }
            }

            for ((mref, ownerAndId) in resolvedMethodRefs) {
                if (mref.findCompilationUnit().isEmpty) continue
                val (owner1165, origId) = ownerAndId
                if (mref.identifier != origId || origId == "new") continue
                if (hasSourceDeclaredMethod(owner1165, origId)) continue
                val parentCall = mref.parentNode.orElse(null) as? MethodCallExpr
                val isSpawnPlacementArg = parentCall != null &&
                    parentCall.nameAsString == "register" &&
                    parentCall.arguments.size == 4 &&
                    parentCall.getArgument(3) === mref &&
                    parentCall.scope.map { it.toString() in setOf("EntitySpawnPlacementRegistry", "SpawnPlacements") }.orElse(false)
                val ancestors = targetAncestorsOf(owner1165)
                val alreadyValid = !origId.startsWith("func_") && !isSpawnPlacementArg && ancestors.any { anc ->
                    targetIndex.declaredMethods(anc).any { it.name == origId }
                }
                if (alreadyValid) continue
                val arities = if (isSpawnPlacementArg) listOf(5) else (0..5).toList()
                for (anc in ancestors) {
                    val cands = arities.flatMap { ar -> mappings.mapMethod(anc, origId, ar, targetIndex) }
                        .filter { cand -> targetIndex.declaredMethods(anc).any { it.name == cand.mojName } }
                        .distinctBy { it.mojName }
                    val chosen = cands.singleOrNull() ?: cands.firstOrNull { it.mojName != origId }
                    if (chosen != null) {
                        mref.setIdentifier(chosen.mojName)
                        checkMemberAccess(project, anc, chosen.mojName, chosen.desc, isField = false, targetIndex, mappings)
                        memberChanged = true
                        break
                    }
                }
            }

            for ((method, ro) in resolvedOverrides) {
                if (method.findCompilationUnit().isEmpty) continue
                // Skip methods already structurally rewritten (load / saveAdditional / getUpdatePacket / newBlockEntity / place)
                if (method.nameAsString in setOf("saveAdditional", "newBlockEntity", "getUpdatePacket", "getTicker")) continue
                if (method.nameAsString == "place" && method.parameters.size == 1) continue
                if (isOfficialSource && !ro.name.startsWith("func_") && targetAncestorsOf(ro.parentOwner1165).any { anc ->
                        targetIndex.declaredMethods(anc).any { it.name == ro.name && it.arity == ro.arity }
                    }
                ) {
                    continue
                }
                val candidates = mappings.mapMethod(ro.parentOwner1165, ro.name, ro.arity, targetIndex)
                val targetMember = when {
                    candidates.size <= 1 -> candidates.singleOrNull()
                    else -> {
                        val methodParamFqns = method.parameters.map { p ->
                            val raw = runCatching { p.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                                ?: (p.type as? ClassOrInterfaceType)?.let { resolveTypeByImport(it, importMap, cu, sourceClassFqns) }
                                ?: p.typeAsString
                            mapCls(raw)
                        }
                        candidates.maxByOrNull { cand ->
                            val candParams = parseDescClasses(cand.desc)
                            var s = 0
                            for (i in methodParamFqns.indices) {
                                val mp = methodParamFqns[i]
                                val cp = candParams.getOrNull(i) ?: continue
                                s += when {
                                    mp == cp -> 20
                                    cp == "java.lang.Object" -> 1
                                    targetIndex.isSubtype(mp, cp) || targetIndex.isSubtype(cp, mp) -> 10
                                    else -> -20
                                }
                            }
                            if (cand.mojName != ro.name) s += 1
                            s
                        }
                    }
                }
                if (targetMember != null && method.nameAsString != targetMember.mojName) {
                    method.setName(targetMember.mojName)
                    memberChanged = true
                }
            }

            // Generic @Override parameter alignment & stale-@Override cleanup against resolved targetIndex parents
            for (method in allOverrideMethods) {
                if (method.findCompilationUnit().isEmpty) continue
                if (method.nameAsString in setOf("saveAdditional", "newBlockEntity", "getUpdatePacket", "getTicker", "load")) continue
                if (method.nameAsString == "place" && method.parameters.size == 1) continue
                val enc = enclosingTypeFqn(method, cu, importMap, sourceClassFqns) ?: continue
                val ancestors = targetAncestorsOf(enc)
                val resolvedAncestors = ancestors.filter { targetIndex.has(it) }
                if (resolvedAncestors.isEmpty()) continue
                val mName = method.nameAsString
                val mArity = method.parameters.size
                if (mName == "place" && "net.minecraft.world.level.levelgen.feature.Feature" in resolvedAncestors) continue
                val matchingTargetMethods = resolvedAncestors.flatMap { anc ->
                    targetIndex.declaredMethods(anc).filter { it.name == mName && it.arity == mArity }
                }
                if (matchingTargetMethods.isEmpty()) {
                    // Only remove @Override when ALL declared external parents are known in targetIndex (avoid false positives)
                    val directParents = sourceHierarchy[enc].orEmpty()
                    val allParentsKnown = directParents.isNotEmpty() && directParents.all { p ->
                        p in sourceHierarchy || targetIndex.has(mapCls(p))
                    }
                    if (allParentsKnown) {
                        method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                        memberChanged = true
                    }
                } else {
                    val targetM = if (matchingTargetMethods.size == 1) {
                        matchingTargetMethods.single()
                    } else {
                        val methodParamFqns = method.parameters.map { p ->
                            val raw = runCatching { p.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                                ?: (p.type as? ClassOrInterfaceType)?.let { resolveTypeByImport(it, importMap, cu, sourceClassFqns) }
                                ?: p.typeAsString
                            mapCls(raw)
                        }
                        matchingTargetMethods.maxBy { tm ->
                            val candParams = parseDescClasses(tm.desc)
                            var s = 0
                            for (i in methodParamFqns.indices) {
                                val mp = methodParamFqns[i]
                                val cp = candParams.getOrNull(i) ?: continue
                                s += when {
                                    mp == cp -> 20
                                    cp == "java.lang.Object" -> 1
                                    targetIndex.isSubtype(mp, cp) || targetIndex.isSubtype(cp, mp) -> 10
                                    else -> -20
                                }
                            }
                            s
                        }
                    }
                    val retDesc = targetM.desc.substringAfter(')')
                    if (retDesc == "Lnet/minecraft/network/chat/Component;" && method.typeAsString == "String") {
                        method.setType("Component")
                        method.body.ifPresent { body ->
                            for (ret in body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)) {
                                val expr = ret.expression.orElse(null) ?: continue
                                ret.setExpression(
                                    ObjectCreationExpr(
                                        null,
                                        StaticJavaParser.parseClassOrInterfaceType("TextComponent"),
                                        com.github.javaparser.ast.NodeList(expr.clone()),
                                    )
                                )
                            }
                        }
                        addImports += "net.minecraft.network.chat.Component"
                        addImports += "net.minecraft.network.chat.TextComponent"
                        memberChanged = true
                    }
                    val targetParamFqns = if (mArity > 0) parseDescClasses(targetM.desc) else emptyList()
                    if (targetParamFqns.size == mArity) {
                        for ((idx, paramFqn) in targetParamFqns.withIndex()) {
                            if ('.' !in paramFqn || paramFqn == "java.lang.Object") continue
                            val expectedSimple = paramFqn.substringAfterLast('.').replace('$', '.')
                            val param = method.getParameter(idx)
                            val isTypeVar = runCatching { param.type.resolve().isTypeVariable }.getOrDefault(false) ||
                                method.findAncestor(ClassOrInterfaceDeclaration::class.java)
                                    .map { c -> c.typeParameters.any { it.nameAsString == param.typeAsString } }
                                    .orElse(false) ||
                                method.typeParameters.any { it.nameAsString == param.typeAsString }
                            if (isTypeVar) continue
                            val curResolved = runCatching { param.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                                ?: (param.type as? ClassOrInterfaceType)?.let { resolveTypeByImport(it, importMap, cu, sourceClassFqns) }
                                ?: continue
                            val mappedCur = mapCls(curResolved)
                            if (mappedCur != paramFqn &&
                                !targetIndex.isSubtype(mappedCur, paramFqn) &&
                                !targetIndex.isSubtype(paramFqn, mappedCur) &&
                                paramFqn !in targetAncestorsOf(curResolved) &&
                                mappedCur !in targetAncestorsOf(paramFqn) &&
                                param.typeAsString != expectedSimple
                            ) {
                                param.setType(StaticJavaParser.parseType(expectedSimple))
                                addImports += if ('$' in paramFqn) paramFqn.substringBefore('$') else paramFqn
                                memberChanged = true
                            }
                        }
                    }
                }
            }

            // Generic catalog marker interface removal & removed catalog Sound type -> SoundEvent
            if (catalogPrefixes.isNotEmpty()) {
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    for (impl in cls.implementedTypes.toList()) {
                        val orig = resolvedTypeNames[impl] ?: resolveTypeByImport(impl, importMap, cu, sourceClassFqns) ?: continue
                        val mapped = mapCls(orig)
                        if (sdkContext.isCatalogPackage(orig) && !targetIndex.has(mapped) && orig !in sourceClassFqns) {
                            impl.remove()
                            removedCatalogFqns += orig
                            memberChanged = true
                            val isModClass = cls.annotations.any { it.nameAsString == "Mod" || it.nameAsString.endsWith(".Mod") }
                            val origPkg = orig.substringBeforeLast('.', "")
                            if (isModClass && origPkg.isNotEmpty()) {
                                val allSetupCandidates = targetIndex.classesUnderPrefix("$origPkg.")
                                    .filter { '$' !in it }
                                    .filter { c ->
                                        targetIndex.declaredMethods(c).any {
                                            it.isStatic && it.isVisible && it.name == "setup" && it.desc == "(Ljava/lang/Object;)V"
                                        }
                                    }
                                val directPkgCandidates = allSetupCandidates.filter { it.substringBeforeLast('.') == origPkg }
                                val setupClassFqn = directPkgCandidates.singleOrNull() ?: allSetupCandidates.singleOrNull()
                                if (setupClassFqn != null) {
                                    val setupSimple = setupClassFqn.substringAfterLast('.').substringAfterLast('$')
                                    addImports += setupClassFqn
                                    if (cls.constructors.isEmpty()) {
                                        val ctor = cls.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                                        ctor.body.addStatement(StaticJavaParser.parseStatement("$setupSimple.setup(this);"))
                                    } else {
                                        for (ctor in cls.constructors) {
                                            val firstStmt = ctor.body.statements.firstOrNull()
                                            if (firstStmt is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt && firstStmt.isThis) {
                                                continue
                                            }
                                            if ("$setupSimple.setup(" !in ctor.body.toString()) {
                                                ctor.body.addStatement(StaticJavaParser.parseStatement("$setupSimple.setup(this);"))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val hasSoundContext = cu.findAll(FieldDeclaration::class.java).any { fd ->
                    val tStr = fd.commonType.asString()
                    tStr.endsWith("SoundRegister") ||
                        fd.annotations.any { it.nameAsString == "ObjectHolder" } ||
                        fd.parentNode.map { (it as? ClassOrInterfaceDeclaration)?.annotations?.any { a -> a.nameAsString == "ObjectHolder" } == true }.orElse(false)
                } || cu.types.any { td -> td.annotations.any { it.nameAsString == "ObjectHolder" } }
                if (hasSoundContext) {
                    for ((tNode, origFqn) in resolvedTypeNames.entries.toList()) {
                        if (tNode.findCompilationUnit().isEmpty) continue
                        val mapped = mapCls(origFqn)
                        val simple = origFqn.substringAfterLast('.').substringAfterLast('$')
                        if (sdkContext.isCatalogPackage(origFqn) && !targetIndex.has(mapped) &&
                            simple.endsWith("Sound") && !simple.endsWith("SoundType")
                        ) {
                            tNode.removeScope()
                            tNode.setName("SoundEvent")
                            resolvedTypeNames[tNode] = "net.minecraft.sounds.SoundEvent"
                            addImports += "net.minecraft.sounds.SoundEvent"
                            removedCatalogFqns += origFqn
                            memberChanged = true
                        }
                    }
                }
            }

            // Phase D: Rewrite ClassOrInterfaceType, static type qualifiers, annotations, and imports
            val classChanged = rewriteTypesAndImports(cu, resolvedTypeNames, importMap, addImports, mappings, targetIndex, removedCatalogFqns, catalogPrefixes, structuralCatalogRenames)
            val wildcardChanged = Forge1165SemanticRewriters.rewriteWildcardImports(cu, addImports, targetIndex, mappings)

            // Phase E: Post-rename contract rewrites operating on canonical 1.18.2 Mojmap names
            val postRenameChanged = Forge1165SemanticRewriters.applyPostRenameContractRewrites(
                cu = cu,
                project = project,
                sdkContext = sdkContext,
                addImports = addImports,
                targetAncestorsOf = ::targetAncestorsOf,
                enclosingClassOf = { n -> enclosingTypeFqn(n, cu, importMap, sourceClassFqns) },
                sourceClassFqns = sourceClassFqns,
                rootSupportPkg = rootSupportPkg,
                neededSupports = neededSupports,
                fieldTypeLookup = { clsKey, fieldName -> sourceFieldTypes[clsKey to fieldName] },
                methodReturnTypeLookup = { clsKey, methodName -> sourceMethodReturnTypes[clsKey to methodName] },
                tileEntityClasses = tileEntityClasses,
                sourceCtorParamTypes = sourceCtorParamTypes,
                sourceMethodParamTypes = postStructuralMethodParamTypes,
            )

            for (impFqn in addImports) {
                val mapped = mapCls(impFqn, dotInner = true)
                if ('.' in mapped && cu.imports.none { !it.isAsterisk && it.nameAsString == mapped }) {
                    cu.addImport(mapped)
                }
            }

            if (semanticChanged || mixinChanged || memberChanged || classChanged || wildcardChanged || postRenameChanged || addImports.isNotEmpty()) {
                val after = cu.toString()
                if (after != before) {
                    val ruleId = when {
                        mixinChanged -> RULE_MIXIN_REMAP
                        semanticChanged || postRenameChanged -> RULE_SEMANTIC_CONTRACTS
                        memberChanged -> RULE_MEMBER_RENAMES
                        else -> RULE_CLASS_RENAMES
                    }
                    changes += Change(rel, 1, "Migrate Forge 1.16.5 Java types, members & APIs to Forge 1.18.2",
                        "1.16.5 API", "1.18.2 Mojmap API", Confidence.HIGH, ruleId)
                    if (apply) {
                        Files.writeString(file, after, UTF_8)
                    }
                }
            }
        }

        if (neededSupports.isNotEmpty()) {
            emitSupportClassesAndWireModCtor(
                project = project,
                primaryJavaRoot = primaryJavaRoot,
                rootSupportPkg = rootSupportPkg,
                neededSupports = neededSupports,
                registeredCapClasses = registeredCapClasses,
                parsedFiles = parsed.map { it.first },
                apply = apply,
                changes = changes,
            )
        }

        return PassResult(name, changes, errors, registeredRuleIds = registeredRuleIds)
    }

    private fun checkMemberAccess(
        project: Path,
        targetOwner: String,
        mojName: String,
        desc: String,
        isField: Boolean,
        targetIndex: Forge1165SdkIndex,
        mappings: Forge1165To1182Mappings,
    ) {
        if (isField) {
            val member = targetIndex.findField(targetOwner, mojName) ?: return
            if (!member.isVisible) {
                val srg = mappings.srgField(member.owner, mojName, targetIndex) ?: return
                sdkContext.recordAtEntry(project, "public ${member.owner} $srg # $mojName")
            }
        } else {
            val params = desc.substring(0, desc.indexOf(')') + 1)
            val member = targetIndex.findMethod(targetOwner, mojName, params) ?: return
            if (!member.isVisible) {
                val srg = mappings.srgMethod(member.owner, mojName, member.desc, targetIndex) ?: return
                sdkContext.recordAtEntry(project, "public ${member.owner} $srg${member.desc} # $mojName")
            }
        }
    }

    private fun buildImportMap(cu: CompilationUnit): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (imp in cu.imports) {
            if (!imp.isAsterisk && !imp.isStatic) {
                val fqn = imp.nameAsString
                map[fqn.substringAfterLast('.')] = fqn
            }
        }
        return map
    }

    private fun typeFqn(cu: CompilationUnit, td: TypeDeclaration<*>): String {
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val chain = mutableListOf(td.nameAsString)
        var cur: Node? = td.parentNode.orElse(null)
        while (cur is TypeDeclaration<*>) {
            chain.add(0, cur.nameAsString)
            cur = cur.parentNode.orElse(null)
        }
        val nested = chain.joinToString("$")
        return if (pkg.isNotEmpty()) "$pkg.$nested" else nested
    }

    private fun enclosingTypeFqn(
        node: Node,
        cu: CompilationUnit,
        importMap: Map<String, String>,
        sourceClassFqns: Set<String>,
    ): String? {
        var cur: Node? = node
        var prev: Node? = null
        while (cur != null) {
            when (cur) {
                is ObjectCreationExpr -> {
                    val oce = cur
                    val inAnonBody = prev != null && oce.anonymousClassBody.map { body -> body.any { it === prev } }.orElse(false)
                    if (inAnonBody) {
                        return runCatching { oce.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                            ?: resolveTypeByImport(oce.type, importMap, cu, sourceClassFqns)
                    }
                }
                is TypeDeclaration<*> -> return typeFqn(cu, cur)
            }
            prev = cur
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun resolveThisOrSuperOwner(
        expr: Expression,
        cu: CompilationUnit,
        importMap: Map<String, String>,
        sourceClassFqns: Set<String>,
    ): String? {
        val typeName = when (expr) {
            is ThisExpr -> expr.typeName.orElse(null)?.asString()
            is SuperExpr -> expr.typeName.orElse(null)?.asString()
            else -> null
        }
        if (typeName != null) {
            val simpleWant = typeName.substringAfterLast('.')
            var cur: Node? = expr
            while (cur != null) {
                if (cur is TypeDeclaration<*> && (cur.nameAsString == typeName || cur.nameAsString == simpleWant)) {
                    return typeFqn(cu, cur)
                }
                cur = cur.parentNode.orElse(null)
            }
            importMap[typeName]?.let { return it }
            importMap[simpleWant]?.let { return it }
        }
        return enclosingTypeFqn(expr, cu, importMap, sourceClassFqns)
    }

    private fun isLocalOrParamName(ne: NameExpr): Boolean {
        val name = ne.nameAsString
        var cur: Node? = ne.parentNode.orElse(null)
        while (cur != null) {
            if (cur is MethodDeclaration && cur.parameters.any { it.nameAsString == name }) return true
            if (cur is com.github.javaparser.ast.body.ConstructorDeclaration && cur.parameters.any { it.nameAsString == name }) return true
            if (cur is com.github.javaparser.ast.expr.LambdaExpr && cur.parameters.any { it.nameAsString == name }) return true
            if (cur is com.github.javaparser.ast.stmt.CatchClause && cur.parameter.nameAsString == name) return true
            if (cur is com.github.javaparser.ast.stmt.BlockStmt) {
                if (cur.findAll(VariableDeclarator::class.java).any { vd ->
                        vd.nameAsString == name &&
                            vd.begin.flatMap { b -> ne.begin.map { nb -> b.isBefore(nb) } }.orElse(true)
                    }
                ) {
                    return true
                }
            }
            if (cur is TypeDeclaration<*>) break
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun injectTrailingLevelHeightAccessor(
        call: MethodCallExpr,
        ownerFqn: String,
        directOverloads: List<String>,
        resolvedTargetDesc: String?,
        exprOwnerOf: (Expression) -> String?,
        targetIndex: Forge1165SdkIndex,
        addImports: MutableSet<String>,
    ): Boolean {
        val mName = call.nameAsString
        val k = call.arguments.size
        val kPlus1 = targetIndex.findMethodByArity(ownerFqn, mName, k + 1)
            .filter { parseDescClasses(it.desc).lastOrNull() == "net.minecraft.world.level.LevelHeightAccessor" }
        if (kPlus1.isEmpty()) return false

        // Trigger when no k-arg overload exists OR existing k-arg overload's last param mismatches the call's last arg (e.g. Heightmap.Types vs LevelHeightAccessor)
        val hasDirectMatch = (resolvedTargetDesc != null || directOverloads.isNotEmpty()) && run {
            val checkDescs = if (resolvedTargetDesc != null) listOf(resolvedTargetDesc) else directOverloads
            checkDescs.any { desc ->
                val p = parseDescClasses(desc)
                p.size == k && p.lastOrNull() != "net.minecraft.world.level.LevelHeightAccessor"
            }
        }
        val mismatchedTrailing = (resolvedTargetDesc != null || directOverloads.isNotEmpty()) && run {
            val checkDescs = if (resolvedTargetDesc != null) listOf(resolvedTargetDesc) else directOverloads
            k > 0 && checkDescs.all { desc ->
                val p = parseDescClasses(desc)
                p.size == k && p.lastOrNull() == "net.minecraft.world.level.LevelHeightAccessor" &&
                    exprOwnerOf(call.getArgument(k - 1))?.let { o -> o != "net.minecraft.world.level.LevelHeightAccessor" && o !in targetIndex.ancestors(o) && !targetIndex.isSubtype(o, "net.minecraft.world.level.LevelHeightAccessor") } != false
            }
        }
        if (hasDirectMatch && !mismatchedTrailing) return false

        val encMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val heightAccessorTypes = setOf(
            "LevelHeightAccessor", "WorldGenLevel", "ISeedReader",
            "LevelReader", "IWorldReader", "LevelAccessor", "IWorld",
            "Level", "World", "ServerLevel", "ServerWorld",
            "ChunkAccess", "IChunk",
        )
        var heightExpr: Expression? = null
        for (p in encMethod.parameters) {
            val t = p.typeAsString
            if (t in heightAccessorTypes) {
                heightExpr = NameExpr(p.nameAsString); break
            }
        }
        if (heightExpr == null) {
            var cur: com.github.javaparser.ast.Node? = call
            while (cur != null && heightExpr == null) {
                val block = cur.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null) ?: break
                var childInBlock: com.github.javaparser.ast.Node? = cur
                while (childInBlock != null && childInBlock.parentNode.orElse(null) !== block) {
                    childInBlock = childInBlock.parentNode.orElse(null)
                }
                val stmts = block.statements
                val idx = if (childInBlock != null) stmts.indexOfFirst { it === childInBlock } else -1
                val limit = if (idx >= 0) idx else stmts.size
                for (i in 0 until limit) {
                    val vde = (stmts[i] as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression
                        as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
                    val vd = vde.variables.firstOrNull { it.typeAsString in heightAccessorTypes } ?: continue
                    heightExpr = NameExpr(vd.nameAsString)
                    break
                }
                if (encMethod.body.map { it === block }.orElse(false)) break
                cur = block
            }
        }
        if (heightExpr == null) {
            for (p in encMethod.parameters) {
                val t = p.typeAsString
                if (t.startsWith("PieceGenerator.Context") || t.startsWith("PieceGeneratorSupplier.Context") || t == "Context") {
                    heightExpr = StaticJavaParser.parseExpression("${p.nameAsString}.heightAccessor()"); break
                }
            }
        }
        if (heightExpr == null) {
            addImports += "net.minecraft.world.level.LevelHeightAccessor"
            if (encMethod.isStatic && encMethod.nameAsString !in setOf("generatePieces", "createPiecesGenerator")) {
                encMethod.addParameter("LevelHeightAccessor", "heightAccessor")
                heightExpr = NameExpr("heightAccessor")
                val cu = call.findCompilationUnit().orElse(null)
                val encCls = encMethod.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (cu != null && encCls != null) {
                    val mSimple = encMethod.nameAsString
                    val clsSimple = encCls.nameAsString
                    for (otherCall in cu.findAll(MethodCallExpr::class.java)) {
                        if (otherCall === call || otherCall.nameAsString != mSimple || otherCall.arguments.size != encMethod.parameters.size - 1) continue
                        val scName = otherCall.scope.map { it.toString() }.orElse(clsSimple)
                        if (scName == clsSimple || scName == "this") {
                            val callerMethod = otherCall.findAncestor(MethodDeclaration::class.java).orElse(null)
                            val callerHeight = callerMethod?.parameters?.firstOrNull {
                                it.typeAsString in heightAccessorTypes
                            }?.let { NameExpr(it.nameAsString) }
                                ?: callerMethod?.parameters?.firstOrNull { it.typeAsString.startsWith("PieceGenerator.Context") }
                                    ?.let { StaticJavaParser.parseExpression("${it.nameAsString}.heightAccessor()") }
                                ?: NameExpr("heightAccessor")
                            otherCall.addArgument(callerHeight)
                        }
                    }
                }
            }
        }
        if (heightExpr == null) return false
        call.addArgument(heightExpr)
        return true
    }

    private fun adaptMissingCatalogEnumArgs(
        call: MethodCallExpr,
        methodDesc: String,
        importMap: Map<String, String>,
        targetIndex: Forge1165SdkIndex,
        addImports: MutableSet<String>,
        removedCatalogFqns: MutableSet<String>,
        mapCls: (String, Boolean) -> String,
    ): Boolean {
        val paramClasses = parseDescClasses(methodDesc)
        var mutated = false
        for (idx in call.arguments.indices) {
            val paramRaw = paramClasses.getOrNull(idx)?.replace('/', '.') ?: continue
            if ('.' !in paramRaw || !targetIndex.has(paramRaw)) continue
            val fa = call.getArgument(idx) as? FieldAccessExpr ?: continue
            val scName = (fa.scope as? NameExpr)?.nameAsString ?: continue
            val argFqn = importMap[scName] ?: continue
            val mappedArg = mapCls(argFqn, false)
            if (sdkContext.isCatalogPackage(argFqn) && !targetIndex.has(mappedArg) &&
                targetIndex.findField(paramRaw, fa.nameAsString) != null
            ) {
                val outerDot = paramRaw.substringBeforeLast('$').replace('$', '.')
                val exprStr = if ('$' in paramRaw) {
                    "${outerDot.substringAfterLast('.')}.${paramRaw.substringAfterLast('$')}.${fa.nameAsString}"
                } else {
                    "${paramRaw.substringAfterLast('.')}.${fa.nameAsString}"
                }
                call.setArgument(idx, StaticJavaParser.parseExpression(exprStr))
                addImports += outerDot
                removedCatalogFqns += argFqn
                mutated = true
            }
        }
        return mutated
    }

    private fun parseDescClasses(desc: String): List<String> {
        val out = mutableListOf<String>()
        val end = desc.indexOf(')')
        if (!desc.startsWith("(") || end < 0) return out
        var i = 1
        while (i < end) {
            when (desc[i]) {
                '[' -> {
                    while (i < end && desc[i] == '[') i++
                    if (i < end && desc[i] == 'L') {
                        val semi = desc.indexOf(';', i)
                        if (semi < 0) break
                        out += desc.substring(i + 1, semi).replace('/', '.')
                        i = semi + 1
                    } else if (i < end) {
                        out += ""
                        i++
                    }
                }
                'L' -> {
                    val semi = desc.indexOf(';', i)
                    if (semi < 0) break
                    out += desc.substring(i + 1, semi).replace('/', '.')
                    i = semi + 1
                }
                else -> {
                    out += ""
                    i++
                }
            }
        }
        return out
    }

    private fun resolveStructuralCatalogClasses(
        allUnits: List<CompilationUnit>,
        parsedImportMaps: Map<CompilationUnit, Map<String, String>>,
        targetIndex: Forge1165SdkIndex,
        mappings: Forge1165To1182Mappings,
        catalogPrefixes: Set<String>,
        sourceClassFqns: Set<String>,
        sourceHierarchy: Map<String, List<String>>,
        sourceFieldTypes: Map<Pair<String, String>, String>,
        sourceMethodReturnTypes: Map<Pair<String, String>, String>,
    ): Map<String, String> {
        if (catalogPrefixes.isEmpty()) return emptyMap()
        val missingFqns = LinkedHashSet<String>()
        for (cu in allUnits) {
            for (imp in cu.imports) {
                if (imp.isAsterisk || imp.isStatic) continue
                val fqn = imp.nameAsString
                if (fqn in sourceClassFqns || !sdkContext.isCatalogPackage(fqn)) continue
                val mapped = mappings.mapClassName(fqn, targetIndex, dotInner = false, catalogPrefixes = catalogPrefixes)
                if (!targetIndex.has(mapped) && mapped == fqn) {
                    missingFqns += fqn
                }
            }
        }
        if (missingFqns.isEmpty()) return emptyMap()

        fun ancestorsOfClass(startFqn: String): List<String> {
            val out = LinkedHashSet<String>()
            val visited = HashSet<String>()
            val q = ArrayDeque<String>()
            q += startFqn
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                if (!visited.add(cur)) continue
                sourceHierarchy[cur]?.forEach(q::add)
                val mapped = mappings.mapClassName(cur, targetIndex, dotInner = false, catalogPrefixes = catalogPrefixes)
                out += mapped
                out += targetIndex.ancestors(mapped)
            }
            return out.toList()
        }

        val out = LinkedHashMap<String, String>()
        for (missingFqn in missingFqns) {
            val parts = missingFqn.split('.')
            val pkg = missingFqn.substringBeforeLast('.', "")
            val simpleName = missingFqn.substringAfterLast('.')
            if (parts.size < 2 || pkg.isEmpty() || simpleName.firstOrNull()?.isUpperCase() != true) continue
            val rootPrefix = "${parts[0]}.${parts[1]}."

            // Tier 0: superclass override parameter & return-type witness inference
            val witnessTargets = LinkedHashSet<String>()
            for (cu in allUnits) {
                val impMap = parsedImportMaps[cu].orEmpty()
                val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val importsMissing = impMap[simpleName] == missingFqn || (impMap[simpleName] == null && cuPkg == pkg)
                if (!importsMissing) continue

                fun resolveVarTypeFqn(name: String, ctxNode: Node): String? {
                    val encM = ctxNode.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val pType = encM?.parameters?.firstOrNull { it.nameAsString == name }?.type?.asString()
                    val lType = encM?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == name }?.type?.asString()
                    val encCls = ctxNode.findAncestor(TypeDeclaration::class.java).orElse(null)
                    val fType = encCls?.fields?.firstNotNullOfOrNull { fd ->
                        fd.variables.firstOrNull { it.nameAsString == name }?.let { fd.commonType.asString() }
                    }
                    val raw = (pType ?: lType ?: fType)?.substringBefore('<')?.substringBefore('[')?.trim() ?: return null
                    val rawFqn = if ('.' in raw) raw else impMap[raw] ?: if (cuPkg.isNotEmpty()) "$cuPkg.$raw" else raw
                    return mappings.mapClassName(rawFqn, targetIndex, dotInner = false, catalogPrefixes = catalogPrefixes)
                }

                // 0a. Subclass method parameter witnesses
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val clsFqn = typeFqn(cu, cls)
                    val ancs = ancestorsOfClass(clsFqn).filter { targetIndex.has(it) }
                    if (ancs.isEmpty()) continue
                    for (md in cls.methods) {
                        val matchingIndices = md.parameters.mapIndexedNotNull { idx, p ->
                            val erased = p.typeAsString.substringBefore('<').substringBefore('[').trim()
                            if (erased == simpleName || erased == missingFqn) idx else null
                        }
                        if (matchingIndices.isEmpty()) continue
                        val targetMethods = ancs.flatMap { anc ->
                            targetIndex.declaredMethods(anc).filter { tm ->
                                tm.isVisible && tm.name == md.nameAsString && tm.arity == md.parameters.size
                            }
                        }
                        if (targetMethods.isEmpty()) continue
                        for (idx in matchingIndices) {
                            val candFqns = targetMethods.mapNotNull { tm ->
                                val clsList = parseDescClasses(tm.desc)
                                val cand = clsList.getOrNull(idx).orEmpty()
                                if (cand.isEmpty() || cand == "java.lang.Object") null else cand
                            }.distinct()
                            if (candFqns.size == 1) {
                                val cand = candFqns.single()
                                if (cand != missingFqn && targetIndex.has(cand)) {
                                    witnessTargets += cand
                                }
                            }
                        }
                    }
                }

                // 0b. Variable-initializer return-type witnesses
                for (vd in cu.findAll(VariableDeclarator::class.java)) {
                    val erased = vd.type.asString().substringBefore('<').substringBefore('[').trim()
                    if (erased != simpleName) continue
                    val initCall = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
                    val sc = initCall.scope.orElse(null) ?: continue
                    val scFqn = when (sc) {
                        is NameExpr -> {
                            val impCls = impMap[sc.nameAsString]?.let { mappings.mapClassName(it, targetIndex, dotInner = false, catalogPrefixes = catalogPrefixes) }
                            resolveVarTypeFqn(sc.nameAsString, vd)?.takeIf { targetIndex.has(it) } ?: impCls?.takeIf { targetIndex.has(it) }
                        }
                        is ObjectCreationExpr -> {
                            val tRaw = sc.type.asString().substringBefore('<')
                            val tFqn = if ('.' in tRaw) tRaw else impMap[tRaw] ?: if (cuPkg.isNotEmpty()) "$cuPkg.$tRaw" else tRaw
                            mappings.mapClassName(tFqn, targetIndex, dotInner = false, catalogPrefixes = catalogPrefixes).takeIf { targetIndex.has(it) }
                        }
                        else -> null
                    } ?: continue
                    val retFqns = targetIndex.findMethodByArity(scFqn, initCall.nameAsString, initCall.arguments.size)
                        .filter { it.isVisible }
                        .mapNotNull { tm ->
                            val r = tm.returnType
                            if (r.startsWith("L") && r.endsWith(";")) r.substring(1, r.length - 1).replace('/', '.') else null
                        }
                        .distinct()
                    if (retFqns.size == 1) {
                        val cand = retFqns.single()
                        if (cand != missingFqn && cand != "java.lang.Object" && targetIndex.has(cand)) {
                            witnessTargets += cand
                        }
                    }
                }
            }
            if (witnessTargets.size == 1) {
                out[missingFqn] = witnessTargets.single()
                continue
            }

            val ctorArities = LinkedHashSet<Int>()
            val directMethodSigs = LinkedHashSet<Pair<String, Int>>()
            val chainedSigs = mutableListOf<Triple<Pair<String, Int>, String, Int>>() // (prevM/arity, nextM, nextArity)
            val returnMethodsOfSimple = sourceMethodReturnTypes.entries
                .filter { (_, rt) -> rt == missingFqn || rt.substringBefore('<').substringAfterLast('.') == simpleName }
                .map { it.key.second }
                .toSet()

            for (cu in allUnits) {
                val impMap = parsedImportMaps[cu].orEmpty()
                val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val importsMissing = impMap[simpleName] == missingFqn || (impMap[simpleName] == null && cuPkg == pkg)
                if (!importsMissing) continue

                for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                    if (oce.type.nameAsString.substringBefore('<') == simpleName) {
                        ctorArities += oce.arguments.size
                    }
                }

                fun isMissingTypedExpr(e: Expression): Boolean = when (e) {
                    is ObjectCreationExpr -> e.type.nameAsString.substringBefore('<') == simpleName
                    is NameExpr -> {
                        val n = e.nameAsString
                        val m = e.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val pMatch = m?.parameters?.any { it.nameAsString == n && it.typeAsString.substringBefore('<').substringAfterLast('.') == simpleName } == true
                        val lMatch = m?.findAll(VariableDeclarator::class.java)?.any { it.nameAsString == n && it.typeAsString.substringBefore('<').substringAfterLast('.') == simpleName } == true
                        val fMatch = e.findAncestor(TypeDeclaration::class.java).orElse(null)?.fields?.any { fd ->
                            fd.commonType.asString().substringBefore('<').substringAfterLast('.') == simpleName && fd.variables.any { it.nameAsString == n }
                        } == true
                        pMatch || lMatch || fMatch
                    }
                    is FieldAccessExpr -> {
                        sourceFieldTypes.entries.any { (k, v) ->
                            k.second == e.nameAsString && (v == missingFqn || v.substringBefore('<').substringAfterLast('.') == simpleName)
                        }
                    }
                    is MethodCallExpr -> e.nameAsString in returnMethodsOfSimple
                    else -> false
                }

                for (call in cu.findAll(MethodCallExpr::class.java)) {
                    val sc = call.scope.orElse(null) ?: continue
                    if (isMissingTypedExpr(sc)) {
                        directMethodSigs += (call.nameAsString to call.arguments.size)
                    } else if (sc is MethodCallExpr && sc.scope.map(::isMissingTypedExpr).orElse(false)) {
                        chainedSigs += Triple(sc.nameAsString to sc.arguments.size, call.nameAsString, call.arguments.size)
                    }
                }
            }
            if (directMethodSigs.isEmpty()) continue

            fun candidateMatches(cand: String): Boolean {
                val candJvmDesc = "L${cand.replace('.', '/')};"
                if (!ctorArities.all { ar -> targetIndex.constructors(cand).any { it.arity == ar && it.isVisible } }) return false
                if (!directMethodSigs.all { (mn, ar) -> targetIndex.findMethodByArity(cand, mn, ar).any { it.isVisible } }) return false
                for ((prev, nextName, nextArity) in chainedSigs) {
                    val prevReturnsSelf = targetIndex.findMethodByArity(cand, prev.first, prev.second)
                        .any { it.isVisible && it.returnType == candJvmDesc }
                    if (prevReturnsSelf && targetIndex.findMethodByArity(cand, nextName, nextArity).none { it.isVisible }) {
                        return false
                    }
                }
                return true
            }

            val directPkgPool = targetIndex.classesUnderPrefix("$pkg.")
                .filter { '$' !in it && it.substringBeforeLast('.') == pkg }
            val directMatches = directPkgPool.filter(::candidateMatches)
            if (directMatches.size == 1) {
                out[missingFqn] = directMatches.single()
            } else if (directMatches.isEmpty()) {
                val rootPool = targetIndex.classesUnderPrefix(rootPrefix).filter { '$' !in it }
                val rootMatches = rootPool.filter(::candidateMatches)
                if (rootMatches.size == 1) {
                    out[missingFqn] = rootMatches.single()
                }
            }
        }
        return out
    }

    private fun parseRawParamDescs(desc: String): List<String> {
        val out = mutableListOf<String>()
        val end = desc.indexOf(')')
        if (!desc.startsWith("(") || end < 0) return out
        var i = 1
        while (i < end) {
            when (desc[i]) {
                '[' -> {
                    val start = i
                    while (i < end && desc[i] == '[') i++
                    if (i < end && desc[i] == 'L') {
                        val semi = desc.indexOf(';', i)
                        if (semi < 0) break
                        out += desc.substring(start, semi + 1)
                        i = semi + 1
                    } else if (i < end) {
                        i++
                        out += desc.substring(start, i)
                    }
                }
                'L' -> {
                    val semi = desc.indexOf(';', i)
                    if (semi < 0) break
                    out += desc.substring(i, semi + 1)
                    i = semi + 1
                }
                else -> {
                    out += desc[i].toString()
                    i++
                }
            }
        }
        return out
    }

    private fun scoreCallAgainstDesc(
        call: MethodCallExpr,
        desc: String,
        exprOwnerOf: (Expression) -> String?,
        mapCls: (String) -> String,
        targetAncestorsOf: (String) -> List<String>,
        targetIndex: Forge1165SdkIndex,
    ): Int {
        val rawParams = parseRawParamDescs(desc)
        if (rawParams.size != call.arguments.size) return Int.MIN_VALUE / 2
        val boxedNums = setOf("java.lang.Byte", "java.lang.Short", "java.lang.Character", "java.lang.Integer", "java.lang.Long", "java.lang.Float", "java.lang.Double", "java.lang.Number")
        var score = 0
        for (i in call.arguments.indices) {
            val pd = rawParams[i]
            val arg = call.getArgument(i)
            val unwrapArg = (arg as? com.github.javaparser.ast.expr.UnaryExpr)?.expression ?: arg
            val isBoolLit = arg is com.github.javaparser.ast.expr.BooleanLiteralExpr
            val isNumLit = unwrapArg is com.github.javaparser.ast.expr.IntegerLiteralExpr ||
                unwrapArg is com.github.javaparser.ast.expr.LongLiteralExpr ||
                unwrapArg is com.github.javaparser.ast.expr.DoubleLiteralExpr
            val isNullLit = arg is com.github.javaparser.ast.expr.NullLiteralExpr
            val isStrLit = arg is com.github.javaparser.ast.expr.StringLiteralExpr
            val argOwner = when {
                isStrLit -> "java.lang.String"
                isBoolLit || isNumLit || isNullLit -> null
                else -> exprOwnerOf(arg)
            }
            when {
                pd == "Z" -> {
                    if (isBoolLit) score += 2
                    else if (isNumLit || isStrLit || isNullLit || (argOwner != null && argOwner != "java.lang.Boolean")) score -= 4
                }
                pd.length == 1 -> {
                    if (isNumLit) score += 1
                    else if (isBoolLit || isNullLit || isStrLit || (argOwner != null && argOwner !in boxedNums)) score -= 4
                }
                pd.startsWith("L") && pd.endsWith(";") -> {
                    val paramCls = pd.substring(1, pd.length - 1).replace('/', '.')
                    if (isNullLit) {
                        score += 1
                    } else if (isBoolLit) {
                        score += if (paramCls == "java.lang.Boolean" || paramCls == "java.lang.Object") 1 else -4
                    } else if (isNumLit) {
                        score += if (paramCls in boxedNums || paramCls == "java.lang.Object") 1 else -4
                    } else if (argOwner != null) {
                        val mappedArg = mapCls(argOwner)
                        score += when {
                            mappedArg == paramCls -> 5
                            targetIndex.isSubtype(mappedArg, paramCls) || paramCls in targetAncestorsOf(argOwner) ->
                                if (paramCls == "java.lang.Object") 1 else 3
                            paramCls == "java.lang.Object" -> 0
                            else -> -2
                        }
                    }
                }
            }
        }
        return score
    }

    private fun adaptRenderTypeShaderState(
        call: MethodCallExpr,
        methodDesc: String,
        addImports: MutableSet<String>,
    ): Boolean {
        val returnsRenderType = methodDesc.endsWith(")Lnet/minecraft/client/renderer/RenderType;") ||
            methodDesc.endsWith(")Lnet/minecraft/client/renderer/RenderType\$CompositeRenderType;")
        if (!returnsRenderType) return false
        val paramClasses = parseDescClasses(methodDesc)
        val fmtIdx = paramClasses.indexOf("com.mojang.blaze3d.vertex.VertexFormat")
        if (fmtIdx < 0 || fmtIdx >= call.arguments.size) return false
        val shaderGetter = Forge1165SemanticRewriters.shaderGetterForVertexFormat(call.getArgument(fmtIdx))
        val shaderExpr = "new RenderStateShard.ShaderStateShard(GameRenderer::$shaderGetter)"

        val consIdx = paramClasses.indexOf("java.util.function.Consumer")
        if (consIdx >= 0 && consIdx < call.arguments.size) {
            val consArg = call.getArgument(consIdx)
            if ("setShaderState" in consArg.toString()) return false
            if (consArg is com.github.javaparser.ast.expr.LambdaExpr) {
                val pName = consArg.parameters.singleOrNull()?.nameAsString ?: return false
                val stmt = StaticJavaParser.parseStatement("$pName.setShaderState($shaderExpr);")
                if (consArg.body is com.github.javaparser.ast.stmt.BlockStmt) {
                    (consArg.body as com.github.javaparser.ast.stmt.BlockStmt).statements.add(0, stmt)
                } else {
                    val existingBody = consArg.body
                    val block = com.github.javaparser.ast.stmt.BlockStmt()
                    block.addStatement(stmt)
                    consArg.setBody(block)
                    block.addStatement(existingBody)
                }
            } else {
                val andThenCall = MethodCallExpr(
                    null,
                    "andThen",
                    com.github.javaparser.ast.NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("b -> b.setShaderState($shaderExpr)")),
                )
                call.setArgument(consIdx, andThenCall)
                andThenCall.setScope(consArg)
            }
            addImports += "net.minecraft.client.renderer.RenderStateShard"
            addImports += "net.minecraft.client.renderer.GameRenderer"
            return true
        }

        val stateIdx = paramClasses.indexOf("net.minecraft.client.renderer.RenderType\$CompositeState")
        if (stateIdx >= 0 && stateIdx < call.arguments.size) {
            val stateArg = call.getArgument(stateIdx)
            if ("setShaderState" in stateArg.toString()) return false
            val createCall = stateArg as? MethodCallExpr ?: return false
            if (createCall.nameAsString !in setOf("createCompositeState", "build") || createCall.scope.isEmpty) return false
            val builderScope = createCall.scope.get()
            val setShaderCall = MethodCallExpr(
                null,
                "setShaderState",
                com.github.javaparser.ast.NodeList.nodeList(StaticJavaParser.parseExpression<Expression>(shaderExpr)),
            )
            createCall.setScope(setShaderCall)
            setShaderCall.setScope(builderScope)
            addImports += "net.minecraft.client.renderer.RenderStateShard"
            addImports += "net.minecraft.client.renderer.GameRenderer"
            return true
        }
        return false
    }

    private fun adaptIdentityLambdaToConsumer(call: MethodCallExpr, methodDesc: String): Boolean {
        var mutated = false
        val paramClasses = parseDescClasses(methodDesc)
        for ((idx, paramCls) in paramClasses.withIndex()) {
            if (paramCls != "java.util.function.Consumer") continue
            val arg = call.arguments.getOrNull(idx) as? com.github.javaparser.ast.expr.LambdaExpr ?: continue
            val bodyStmt = arg.body as? com.github.javaparser.ast.stmt.ExpressionStmt ?: continue
            if (bodyStmt.expression is NameExpr) {
                arg.setBody(com.github.javaparser.ast.stmt.BlockStmt())
                mutated = true
            }
        }
        return mutated
    }

    private fun adaptBiomeHolderArgsFromMod(
        call: MethodCallExpr,
        owner1165: String,
        methodName: String,
        sourceMethodParamTypes: Map<Pair<String, String>, List<List<String>>>,
        targetAncestorsOf: (String) -> List<String>,
        exprOwnerOf: (Expression) -> String?,
    ): Boolean {
        val candidates = (listOf(owner1165) + targetAncestorsOf(owner1165))
            .flatMap { anc -> sourceMethodParamTypes[anc to methodName].orEmpty() }
            .filter { it.size == call.arguments.size }
        if (candidates.isEmpty()) return false
        var mutated = false
        for (params in candidates) {
            for ((idx, simpleType) in params.withIndex()) {
                if (simpleType != "Biome") continue
                val arg = call.arguments.getOrNull(idx) as? MethodCallExpr ?: continue
                if (arg.nameAsString != "getBiome" || arg.arguments.size != 1 || arg.scope.isEmpty) continue
                val scOwner = exprOwnerOf(arg.scope.get())
                val scAnc = scOwner?.let(targetAncestorsOf).orEmpty()
                val isLevel = "net.minecraft.world.level.LevelReader" in scAnc ||
                    "net.minecraft.world.level.Level" in scAnc ||
                    arg.scope.get().toString().let { it.endsWith("level") || it.endsWith("world") || it == "worldIn" || it == "levelIn" }
                if (isLevel) {
                    call.setArgument(idx, MethodCallExpr(arg.clone(), "value"))
                    mutated = true
                }
            }
        }
        return mutated
    }

    private fun adaptBiomeHolderArgs(
        call: MethodCallExpr,
        methodDesc: String,
        exprOwnerOf: (Expression) -> String?,
        targetAncestorsOf: (String) -> List<String>,
    ): Boolean {
        var mutated = false
        val paramClasses = parseDescClasses(methodDesc)
        for ((idx, paramCls) in paramClasses.withIndex()) {
            if (paramCls != "net.minecraft.world.level.biome.Biome") continue
            val arg = call.arguments.getOrNull(idx) as? MethodCallExpr ?: continue
            if (arg.nameAsString != "getBiome" || arg.arguments.size != 1 || arg.scope.isEmpty) continue
            val scOwner = exprOwnerOf(arg.scope.get())
            val scAnc = scOwner?.let(targetAncestorsOf).orEmpty()
            val isLevel = "net.minecraft.world.level.LevelReader" in scAnc ||
                "net.minecraft.world.level.Level" in scAnc ||
                arg.scope.get().toString().let { it.endsWith("level") || it.endsWith("world") || it == "worldIn" || it == "levelIn" }
            if (isLevel) {
                call.setArgument(idx, MethodCallExpr(arg.clone(), "value"))
                mutated = true
            }
        }
        return mutated
    }

    private fun adaptForgeHooksArmorModelCast(call: MethodCallExpr): Boolean {
        val parent = call.parentNode.orElse(null) ?: return false
        if (parent is com.github.javaparser.ast.expr.CastExpr) return false
        val targetType: com.github.javaparser.ast.type.Type? = when (parent) {
            is com.github.javaparser.ast.stmt.ReturnStmt -> {
                parent.findAncestor(MethodDeclaration::class.java).orElse(null)?.type?.takeIf {
                    val s = it.asString()
                    s.startsWith("HumanoidModel") || s.startsWith("BipedModel")
                }
            }
            is VariableDeclarator -> parent.type.takeIf {
                val s = it.asString()
                s.startsWith("HumanoidModel") || s.startsWith("BipedModel")
            }
            is com.github.javaparser.ast.expr.AssignExpr -> run {
                val targetName = (parent.target as? NameExpr)?.nameAsString
                if (targetName != null) {
                    val md = parent.findAncestor(MethodDeclaration::class.java).orElse(null)
                    md?.parameters?.firstOrNull { it.nameAsString == targetName }?.type
                        ?: md?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == targetName }?.type
                        ?: parent.findAncestor(TypeDeclaration::class.java).orElse(null)?.fields
                            ?.flatMap { it.variables }?.firstOrNull { it.nameAsString == targetName }?.type
                } else null
            }?.takeIf {
                val s = it.asString()
                s.startsWith("HumanoidModel") || s.startsWith("BipedModel")
            }
            else -> null
        }
        if (targetType == null) return false
        call.replace(com.github.javaparser.ast.expr.CastExpr(targetType.clone(), call.clone()))
        return true
    }

    private fun adaptStringArgsToComponent(
        call: MethodCallExpr,
        desc: String,
        exprOwnerOf: (Expression) -> String?,
        addImports: MutableSet<String>,
    ): Boolean {
        val rawParamDescs = mutableListOf<String>()
        val end = desc.indexOf(')')
        if (!desc.startsWith("(") || end < 0) return false
        var i = 1
        while (i < end) {
            when (desc[i]) {
                '[' -> {
                    val start = i
                    while (i < end && desc[i] == '[') i++
                    if (i < end && desc[i] == 'L') {
                        val semi = desc.indexOf(';', i)
                        if (semi < 0) break
                        rawParamDescs += desc.substring(start, semi + 1)
                        i = semi + 1
                    } else if (i < end) {
                        rawParamDescs += desc.substring(start, i + 1)
                        i++
                    }
                }
                'L' -> {
                    val semi = desc.indexOf(';', i)
                    if (semi < 0) break
                    rawParamDescs += desc.substring(i, semi + 1)
                    i = semi + 1
                }
                else -> {
                    rawParamDescs += desc[i].toString()
                    i++
                }
            }
        }
        val componentDesc = "Lnet/minecraft/network/chat/Component;"
        val varargCompDesc = "[Lnet/minecraft/network/chat/Component;"
        var mutated = false
        for (idx in call.arguments.indices) {
            val pd = rawParamDescs.getOrNull(idx)
                ?: rawParamDescs.lastOrNull()?.takeIf { it == varargCompDesc }
                ?: continue
            if (pd != componentDesc && pd != varargCompDesc) continue
            val arg = call.getArgument(idx)
            val isStr = arg is com.github.javaparser.ast.expr.StringLiteralExpr ||
                exprOwnerOf(arg) == "java.lang.String"
            if (isStr) {
                call.setArgument(
                    idx,
                    ObjectCreationExpr(
                        null,
                        StaticJavaParser.parseClassOrInterfaceType("TranslatableComponent"),
                        com.github.javaparser.ast.NodeList(arg.clone()),
                    )
                )
                addImports += "net.minecraft.network.chat.TranslatableComponent"
                mutated = true
            }
        }
        return mutated
    }

    private fun resolveExprOwner1165(
        expr: Expression,
        importMap: Map<String, String>,
        cu: CompilationUnit,
        sourceIndex: Forge1165SdkIndex?,
        targetIndex: Forge1165SdkIndex? = null,
        targetAncestorsOf: (String) -> List<String> = { listOf(it) },
        sourceFieldTypes: Map<Pair<String, String>, String> = emptyMap(),
        sourceMethodReturnTypes: Map<Pair<String, String>, String> = emptyMap(),
        sourceClassFqns: Set<String> = emptySet(),
    ): String? {
        runCatching {
            val resolvedType = expr.calculateResolvedType()
            if (resolvedType.isReferenceType) {
                return resolvedType.asReferenceType().qualifiedName
            }
        }
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        fun resolveSimpleClass(simple: String): String? {
            importMap[simple]?.let { return it }
            if (pkg.isNotEmpty() && "$pkg.$simple" in sourceClassFqns) {
                return "$pkg.$simple"
            }
            for (imp in cu.imports) {
                if (imp.isAsterisk && !imp.isStatic) {
                    val cand = "${imp.nameAsString}.$simple"
                    if (cand in sdkContext.mappings.allClassRenames ||
                        sourceIndex?.has(cand) == true ||
                        targetIndex?.has(cand) == true
                    ) return cand
                }
            }
            return null
        }
        return when (expr) {
            is NameExpr -> {
                val name = expr.nameAsString
                val lambda = expr.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null)
                if (lambda != null && lambda.parameters.any { it.nameAsString == name && it.type is com.github.javaparser.ast.type.UnknownType }) {
                    val encCall = lambda.parentNode.orElse(null) as? MethodCallExpr
                    if (encCall?.nameAsString in setOf(
                            "setLightLevel", "lightLevel", "setSuffocates", "setBlocksVision",
                            "setNeedsPostProcessing", "setEmissiveRendering", "isValidSpawn",
                            "isRedstoneConductor", "isViewBlocking", "func_235838_a_"
                        )
                    ) {
                        return "net.minecraft.block.BlockState"
                    }
                    if (encCall?.nameAsString in setOf("filter", "map", "flatMap", "forEach", "peek", "anyMatch", "allMatch", "noneMatch")) {
                        var cur: Expression? = encCall?.scope?.orElse(null)
                        val passthroughOps = setOf("filter", "peek", "distinct", "sorted", "limit", "skip", "parallel", "sequential")
                        while (cur is MethodCallExpr && cur.nameAsString in passthroughOps) {
                            cur = cur.scope.orElse(null)
                        }
                        if (cur is MethodCallExpr && cur.nameAsString == "map" && cur.arguments.size == 1) {
                            val mapArg = cur.getArgument(0) as? com.github.javaparser.ast.expr.LambdaExpr
                            val bodyExpr: Expression? = when (val body = mapArg?.body) {
                                is com.github.javaparser.ast.stmt.ExpressionStmt -> body.expression
                                is com.github.javaparser.ast.stmt.BlockStmt ->
                                    (body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null)
                                else -> null
                            }
                            if (bodyExpr is ObjectCreationExpr) {
                                resolveTypeByImport(bodyExpr.type, importMap, cu, sourceClassFqns)?.let { return it }
                            } else if (bodyExpr != null) {
                                resolveExprOwner1165(
                                    bodyExpr, importMap, cu, sourceIndex, targetIndex,
                                    targetAncestorsOf, sourceFieldTypes, sourceMethodReturnTypes, sourceClassFqns
                                )?.let { return it }
                            }
                        }
                    }
                }
                val method = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
                method?.parameters?.firstOrNull { it.nameAsString == name }?.type?.let { t ->
                    if (t is ClassOrInterfaceType) resolveTypeByImport(t, importMap, cu, sourceClassFqns)?.let { return it }
                }
                method?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == name }?.type?.let { t ->
                    if (t is ClassOrInterfaceType) resolveTypeByImport(t, importMap, cu, sourceClassFqns)?.let { return it }
                }
                if (method?.parameters?.none { it.nameAsString == name } != false &&
                    method?.findAll(VariableDeclarator::class.java)?.none { it.nameAsString == name } != false
                ) {
                    resolveSimpleClass(name)?.let { return it }
                }
                val td = expr.findAncestor(TypeDeclaration::class.java).orElse(null)
                val encFqn = td?.let { typeFqn(cu, it) }
                if (encFqn != null) {
                    sourceFieldTypes[encFqn to name]?.let { fqn ->
                        return if ('.' in fqn) fqn else (importMap[fqn] ?: fqn)
                    }
                    for (anc in targetAncestorsOf(encFqn)) {
                        val mappedName = targetIndex?.let { sdkContext.mappings.mapField(anc, name, it)?.mojName } ?: name
                        val f = targetIndex?.findField(anc, mappedName)
                        val desc = f?.desc
                        if (desc != null && desc.startsWith("L") && desc.endsWith(";")) {
                            return desc.substring(1, desc.length - 1).replace('/', '.')
                        }
                    }
                    if (td != null && targetIndex != null) {
                        for (ann in td.annotations) {
                            if (ann.nameAsString == "Mixin" || ann.nameAsString.endsWith(".Mixin")) {
                                val rawTarget = when (ann) {
                                    is com.github.javaparser.ast.expr.SingleMemberAnnotationExpr -> ann.memberValue.toString().removeSuffix(".class").trim()
                                    is com.github.javaparser.ast.expr.NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value?.toString()?.removeSuffix(".class")?.trim()
                                    else -> null
                                }
                                val targetFqn = rawTarget?.let { r ->
                                    if ('.' in r) r else importMap[r]
                                }?.let { sdkContext.mappings.mapClassName(it, targetIndex) }
                                if (targetFqn != null) {
                                    for (anc in targetAncestorsOf(targetFqn)) {
                                        val mappedName = sdkContext.mappings.mapField(anc, name, targetIndex)?.mojName ?: name
                                        val desc = targetIndex.findField(anc, mappedName)?.desc
                                        if (desc != null && desc.startsWith("L") && desc.endsWith(";")) {
                                            return desc.substring(1, desc.length - 1).replace('/', '.')
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                null
            }
            is ThisExpr, is SuperExpr -> resolveThisOrSuperOwner(expr, cu, importMap, sourceClassFqns)
            is ObjectCreationExpr -> resolveTypeByImport(expr.type, importMap, cu, sourceClassFqns)
            is FieldAccessExpr -> {
                val fullText = expr.toString()
                if (fullText in sdkContext.mappings.allClassRenames ||
                    (sourceIndex != null && sourceIndex.has(fullText)) ||
                    (targetIndex != null && fullText.count { it == '.' } >= 2 && fullText.first().isLowerCase() &&
                        sdkContext.mappings.mapClassName(fullText, targetIndex, dotInner = true) != fullText)
                ) {
                    return fullText
                }
                val scopeName = (expr.scope as? NameExpr)?.nameAsString
                val headOwner = scopeName?.let(::resolveSimpleClass)
                if (headOwner != null) {
                    val binaryInner = "$headOwner$${expr.nameAsString}"
                    if (sourceIndex != null && sourceIndex.has(binaryInner)) return binaryInner
                    if (sourceIndex != null) {
                        for (anc in sourceIndex.ancestors(headOwner)) {
                            val inheritedInner = "$anc$${expr.nameAsString}"
                            if (sourceIndex.has(inheritedInner)) return inheritedInner
                        }
                    }
                    sourceFieldTypes[headOwner to expr.nameAsString]?.let { ft ->
                        return if ('.' in ft) ft else (importMap[ft] ?: ft)
                    }
                }
                val owner = resolveExprOwner1165(expr.scope, importMap, cu, sourceIndex, targetIndex, targetAncestorsOf, sourceFieldTypes, sourceMethodReturnTypes, sourceClassFqns)
                    ?: return null
                sourceFieldTypes[owner to expr.nameAsString]?.let { ft ->
                    return if ('.' in ft) ft else (importMap[ft] ?: ft)
                }
                val field = sourceIndex?.findField(owner.replace('.', '$'), expr.nameAsString)
                    ?: sourceIndex?.findField(owner, expr.nameAsString)
                val desc = field?.desc ?: targetAncestorsOf(owner).firstNotNullOfOrNull { anc ->
                    val mappedName = targetIndex?.let { sdkContext.mappings.mapField(anc, expr.nameAsString, it)?.mojName } ?: expr.nameAsString
                    targetIndex?.findField(anc, mappedName)?.desc
                }
                if (desc != null && desc.startsWith("L") && desc.endsWith(";")) {
                    desc.substring(1, desc.length - 1).replace('/', '.')
                } else {
                    null
                }
            }
            is MethodCallExpr -> {
                if (expr.nameAsString in setOf("get", "getValue") && expr.arguments.size == 1) {
                    val argStr = expr.getArgument(0).toString()
                    if (argStr.endsWith("FACING")) return "net.minecraft.util.Direction"
                }
                val scopeExpr = expr.scope.orElse(null)
                val owner = if (scopeExpr == null || scopeExpr is ThisExpr || scopeExpr is SuperExpr) {
                    enclosingTypeFqn(expr, cu, importMap, sourceClassFqns)
                } else {
                    resolveExprOwner1165(scopeExpr, importMap, cu, sourceIndex, targetIndex, targetAncestorsOf, sourceFieldTypes, sourceMethodReturnTypes, sourceClassFqns)
                } ?: return null
                sourceMethodReturnTypes[owner to expr.nameAsString]?.let { rt ->
                    if ('.' in rt) return rt
                }
                val binaryOwner = owner.let {
                    if (sourceIndex != null && !sourceIndex.has(it)) {
                        val lastDot = it.lastIndexOf('.')
                        if (lastDot > 0) it.substring(0, lastDot) + "$" + it.substring(lastDot + 1) else it
                    } else it
                }
                val members = sourceIndex?.findMethodByArity(binaryOwner, expr.nameAsString, expr.arguments.size).orEmpty()
                val ret = members.firstOrNull()?.returnType ?: if (targetIndex != null) {
                    targetAncestorsOf(owner).firstNotNullOfOrNull { anc ->
                        val mappedName = sdkContext.mappings.mapMethod(anc, expr.nameAsString, expr.arguments.size, targetIndex)
                            .firstOrNull()?.mojName ?: expr.nameAsString
                        targetIndex.findMethodByArity(anc, mappedName, expr.arguments.size).firstOrNull()?.returnType
                    }
                } else null
                if (ret == "Ljava/lang/Object;" && expr.nameAsString in setOf("with", "setValue", "cycle", "func_235896_a_", "func_206870_a")) {
                    return owner
                }
                if (owner == "net.minecraft.world.level.block.state.StateDefinition" &&
                    expr.nameAsString in setOf("getBaseState", "any", "func_177621_b")
                ) {
                    return "net.minecraft.world.level.block.state.BlockState"
                }
                if (ret != null && ret.startsWith("L") && ret.endsWith(";")) {
                    ret.substring(1, ret.length - 1).replace('/', '.')
                } else {
                    null
                }
            }
            is com.github.javaparser.ast.expr.StringLiteralExpr -> "java.lang.String"
            is com.github.javaparser.ast.expr.BinaryExpr -> {
                if (expr.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS &&
                    (resolveExprOwner1165(expr.left, importMap, cu, sourceIndex, targetIndex, targetAncestorsOf, sourceFieldTypes, sourceMethodReturnTypes, sourceClassFqns) == "java.lang.String" ||
                        resolveExprOwner1165(expr.right, importMap, cu, sourceIndex, targetIndex, targetAncestorsOf, sourceFieldTypes, sourceMethodReturnTypes, sourceClassFqns) == "java.lang.String")
                ) "java.lang.String" else null
            }
            else -> null
        }
    }

    private fun resolveTypeByImport(
        type: ClassOrInterfaceType,
        importMap: Map<String, String>,
        cu: CompilationUnit,
        sourceClassFqns: Set<String> = emptySet(),
    ): String? {
        val full = type.asString().substringBefore('<')
        if ('.' in full) {
            val head = full.substringBefore('.')
            val tail = full.substringAfter('.')
            importMap[head]?.let { return "$it.$tail" }
            val tailDollar = tail.replace('.', '$')
            for (imp in cu.imports) {
                if (imp.isAsterisk && !imp.isStatic) {
                    val pkg = imp.nameAsString
                    val candNested = "$pkg.$head$$tailDollar"
                    val candHead = "$pkg.$head"
                    if (candNested in sdkContext.mappings.allClassRenames ||
                        candHead in sdkContext.mappings.allClassRenames ||
                        sdkContext.targetIndex?.has(candNested) == true ||
                        sdkContext.targetIndex?.has(candHead) == true
                    ) {
                        return "$pkg.$head.$tail"
                    }
                }
            }
            return full
        }
        importMap[full]?.let { return it }
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        if (pkg.isNotEmpty() && "$pkg.$full" in sourceClassFqns) {
            return "$pkg.$full"
        }
        val nestedSamePkg = if (pkg.isNotEmpty()) sourceClassFqns.firstOrNull { it.startsWith("$pkg.") && it.endsWith("$$full") } else null
        if (nestedSamePkg != null) {
            return nestedSamePkg
        }
        for (imp in cu.imports) {
            if (imp.isAsterisk && !imp.isStatic) {
                val cand = "${imp.nameAsString}.$full"
                if (cand in sdkContext.mappings.allClassRenames ||
                    sdkContext.sourceIndex?.has(cand) == true ||
                    sdkContext.targetIndex?.has(cand) == true
                ) return cand
            }
        }
        return null
    }

    private fun rewriteTypesAndImports(
        cu: CompilationUnit,
        resolvedTypes: Map<ClassOrInterfaceType, String>,
        importMap: Map<String, String>,
        addImports: MutableSet<String>,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
        removedCatalogFqns: Set<String> = emptySet(),
        catalogPrefixes: Set<String> = emptySet(),
        structuralCatalogRenames: Map<String, String> = emptyMap(),
    ): Boolean {
        fun mapClsLocal(fqn: String, dotInner: Boolean): String {
            val s = structuralCatalogRenames[fqn] ?: structuralCatalogRenames[fqn.replace('.', '$')]
            if (s != null) return if (dotInner) s.replace('$', '.') else s
            return mappings.mapClassName(fqn, targetIndex, dotInner = dotInner, catalogPrefixes = catalogPrefixes)
        }
        var changed = false
        val simpleRenames = LinkedHashMap<String, String>()
        val outerRenames = LinkedHashMap<String, String>()

        // 1. Rewrite explicit non-static imports and collect simple-name renames
        val seenImports = LinkedHashSet<String>()
        val simpleToFqn = LinkedHashMap<String, String>()
        for (imp in cu.imports.toList()) {
            if (imp.isAsterisk) continue
            val orig = imp.nameAsString
            if (imp.isStatic) {
                val owner = orig.substringBeforeLast('.')
                val member = orig.substringAfterLast('.')
                val newOwnerRaw = mapClsLocal(owner, dotInner = false)
                val newOwner = newOwnerRaw.replace('$', '.')
                val isExistingStaticMember = member != "*" && targetIndex.has(newOwnerRaw) && (
                    targetIndex.findMethodsByName(newOwnerRaw, member).any { it.isStatic } ||
                        targetIndex.findField(newOwnerRaw, member)?.isStatic == true
                    )
                if (member != "*" && !isExistingStaticMember && member.firstOrNull()?.isUpperCase() == true) {
                    val mappedNestedRaw = mapClsLocal("$owner$$member", dotInner = false)
                    if (mappedNestedRaw != "$owner$$member" && mappedNestedRaw != "$newOwnerRaw$$member") {
                        if ('$' in mappedNestedRaw) {
                            imp.isStatic = true
                            imp.setName(mappedNestedRaw.replace('$', '.'))
                        } else {
                            imp.isStatic = false
                            imp.setName(mappedNestedRaw)
                        }
                        simpleRenames[member] = mappedNestedRaw.substringAfterLast('$').substringAfterLast('.')
                        changed = true
                        continue
                    }
                }
                var newMember = member
                if (member != "*") {
                    mappings.mapField(newOwnerRaw, member, targetIndex)?.let { newMember = it.mojName }
                        ?: (0..8).asSequence().flatMap { ar -> mappings.mapMethod(newOwnerRaw, member, ar, targetIndex) }
                            .map { it.mojName }.distinct().singleOrNull()?.let { newMember = it }
                }
                val newStatic = "$newOwner.$newMember"
                if (newStatic != orig) {
                    imp.setName(newStatic)
                    changed = true
                }
                continue
            }
            if (orig in removedCatalogFqns) {
                imp.remove()
                changed = true
                continue
            }
            val newFqn = mapClsLocal(orig, dotInner = true)
            if (newFqn != orig) {
                val oldSimple = orig.substringAfterLast('.')
                val newSimple = newFqn.substringAfterLast('.')
                if (oldSimple != newSimple) {
                    simpleRenames[oldSimple] = newSimple
                }
                simpleToFqn[newSimple] = newFqn
                if (seenImports.add(newFqn)) {
                    imp.setName(newFqn)
                } else {
                    imp.remove()
                }
                changed = true
            } else {
                seenImports.add(orig)
                simpleToFqn[orig.substringAfterLast('.')] = orig
            }
        }

        // 2. Map every resolved ClassOrInterfaceType cleanly (distinguishing package scopes vs real inner classes)
        for ((typeNode, oldFqn) in resolvedTypes) {
            if (typeNode.findCompilationUnit().isEmpty) continue
            val newRaw = mapClsLocal(oldFqn, dotInner = false)
            val newFqn = newRaw.replace('$', '.')
            if (newFqn == oldFqn) continue
            val oldAsStr = typeNode.nameAsString
            val newSimple = newFqn.substringAfterLast('.')
            val isInner = '$' in newRaw
            if (isInner) {
                val newOuterFqn = newRaw.substringBeforeLast('$').replace('$', '.')
                val newOuterSimple = newOuterFqn.substringAfterLast('.')
                if (typeNode.scope.isPresent) {
                    val oldScopeStr = typeNode.scope.get().asString()
                    if ('.' in oldScopeStr) {
                        typeNode.setScope(StaticJavaParser.parseClassOrInterfaceType(newOuterSimple))
                        changed = true
                    } else if (oldScopeStr != newOuterSimple) {
                        typeNode.scope.get().setName(newOuterSimple)
                        outerRenames[oldScopeStr] = newOuterSimple
                        changed = true
                    }
                    if ('.' in newOuterFqn) {
                        simpleToFqn.putIfAbsent(newOuterSimple, newOuterFqn)
                        if (newOuterFqn !in seenImports) addImports += newOuterFqn
                    }
                } else if (newFqn !in seenImports) {
                    addImports += newFqn
                }
            } else {
                if (typeNode.scope.isPresent) {
                    val existingForSimple = simpleToFqn[newSimple]
                    if (existingForSimple == null || existingForSimple == newFqn) {
                        typeNode.removeScope()
                        if (newFqn !in seenImports) {
                            addImports += newFqn
                            simpleToFqn[newSimple] = newFqn
                        }
                        changed = true
                    } else {
                        val pkgScope = newFqn.substringBeforeLast('.', "")
                        if (pkgScope.isNotEmpty() && typeNode.scope.get().asString() != pkgScope) {
                            typeNode.setScope(StaticJavaParser.parseClassOrInterfaceType(pkgScope))
                            changed = true
                        }
                    }
                } else {
                    if ('.' in newFqn) simpleToFqn.putIfAbsent(newSimple, newFqn)
                    if (newFqn !in seenImports) addImports += newFqn
                }
            }
            if (oldAsStr != newSimple) {
                simpleRenames[oldAsStr] = newSimple
                typeNode.setName(newSimple)
                changed = true
            }
        }
        for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
            if (t !in resolvedTypes && t.scope.isEmpty) {
                val newSimple = simpleRenames[t.nameAsString] ?: continue
                if (t.nameAsString != newSimple) {
                    t.setName(newSimple)
                    changed = true
                }
            }
        }

        // 2b. Rename annotations (e.g. @NoGroup -> @NoCategory, @KiwiModule.Group -> @KiwiModule.Category)
        for (ann in cu.findAll(AnnotationExpr::class.java)) {
            val rawName = ann.nameAsString
            if ('.' !in rawName) {
                simpleRenames[rawName]?.let { newSimple ->
                    if (newSimple != rawName) {
                        ann.setName(newSimple)
                        changed = true
                    }
                }
            } else {
                val head = rawName.substringBefore('.')
                val tail = rawName.substringAfter('.')
                val resolvedAnnFqn = importMap[head]?.let { "$it.$tail" }
                    ?: cu.imports.firstOrNull { !it.isAsterisk && !it.isStatic && it.nameAsString.endsWith(".$head") }
                        ?.nameAsString?.substringBeforeLast('.')?.let { "$it.$rawName" }
                if (resolvedAnnFqn != null) {
                    val mappedAnn = mapClsLocal(resolvedAnnFqn, dotInner = true)
                    if (mappedAnn != resolvedAnnFqn) {
                        val mappedHead = mapClsLocal(resolvedAnnFqn.substringBeforeLast('.'), dotInner = true)
                        val newHeadSimple = mappedHead.substringAfterLast('.')
                        val newTailSimple = mappedAnn.substringAfterLast('.')
                        ann.setName("$newHeadSimple.$newTailSimple")
                        if (mappedHead !in seenImports && '.' in mappedHead) addImports += mappedHead
                        changed = true
                    }
                }
            }
        }

        // 3. Rewrite NameExpr / FieldAccessExpr static type references (e.g. World.OVERWORLD -> Level.OVERWORLD, MathHelper.clamp -> Mth.clamp)
        // NOTE: Never apply outerRenames to bare NameExprs — inner-class qualifiers (e.g. Block.Properties -> BlockBehaviour.Properties) are handled per FieldAccessExpr below so Block.box is preserved.
        val wildcardPkgs = cu.imports.filter { it.isAsterisk && !it.isStatic }.map { it.nameAsString }
        for (ne in cu.findAll(NameExpr::class.java)) {
            val neName = ne.nameAsString
            val parent = ne.parentNode.orElse(null)
            val isCallOrFieldScope = (parent is MethodCallExpr && parent.scope.orElse(null) === ne) ||
                (parent is FieldAccessExpr && parent.scope === ne)
            if (!isCallOrFieldScope) continue
            if (isLocalOrParamName(ne)) continue
            val encTd = ne.findAncestor(TypeDeclaration::class.java).orElse(null)
            val declaredField = encTd?.fields?.any { f -> f.variables.any { v -> v.nameAsString == neName } } == true
            if (declaredField) continue
            val replacement = simpleRenames[neName]
            if (replacement != null) {
                ne.setName(replacement)
                changed = true
                continue
            }
            if (neName.firstOrNull()?.isUpperCase() == true) {
                for (pkg in wildcardPkgs) {
                    val cand = "$pkg.$neName"
                    if (cand in mappings.allClassRenames) {
                        val mappedFqn = mapClsLocal(cand, dotInner = true)
                        val newSimple = mappedFqn.substringAfterLast('.')
                        if (newSimple != neName) {
                            ne.setName(newSimple)
                            changed = true
                        }
                        if ('.' in mappedFqn) {
                            simpleToFqn.putIfAbsent(newSimple, mappedFqn)
                            if (mappedFqn !in seenImports) addImports += mappedFqn
                        }
                        break
                    }
                }
            }
        }
        // Also handle nested static qualifier BlockPos.Mutable.something, Block.Properties.from, or package-qualified net.minecraft.block.Blocks.TORCH
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val faStr = fa.toString()
            val mappedFa = mapClsLocal(faStr, dotInner = true)
            if (faStr in mappings.allClassRenames ||
                (mappedFa != faStr && faStr.count { it == '.' } >= 2 && faStr.first().isLowerCase())
            ) {
                val newSimple = mappedFa.substringAfterLast('.')
                if ('.' in mappedFa && mappedFa !in seenImports) addImports += mappedFa
                fa.replace(NameExpr(newSimple))
                changed = true
                continue
            }
            val parentNode = fa.parentNode.orElse(null)
            val isQualifierExpr = (parentNode is FieldAccessExpr && parentNode.scope === fa) ||
                (parentNode is MethodCallExpr && parentNode.scope.orElse(null) === fa) ||
                parentNode is com.github.javaparser.ast.expr.ClassExpr
            if (!isQualifierExpr) continue
            if (fa.nameAsString.firstOrNull()?.isUpperCase() != true) continue
            val scopeName = (fa.scope as? NameExpr)?.nameAsString ?: continue
            val ownerFqn = importMap[scopeName]
                ?: simpleToFqn[scopeName]
                ?: cu.imports.filter { it.isAsterisk && !it.isStatic }.firstNotNullOfOrNull { imp ->
                    val pkg = imp.nameAsString
                    val candOwner = "$pkg.$scopeName"
                    val candNested = "$candOwner$${fa.nameAsString}"
                    if (candNested in mappings.allClassRenames ||
                        candOwner in mappings.allClassRenames ||
                        targetIndex.has(candNested) ||
                        targetIndex.has(candOwner)
                    ) candOwner else null
                }
                ?: continue
            val mappedOwnerRaw = mapClsLocal(ownerFqn, dotInner = false)
            if (targetIndex.findField(mappedOwnerRaw, fa.nameAsString) != null) continue
            val candidateInner = "$ownerFqn$${fa.nameAsString}"
            val mappedInnerRaw = mapClsLocal(candidateInner, dotInner = false)
            if (mappedInnerRaw != candidateInner && '$' in mappedInnerRaw) {
                val newOuterFqn = mappedInnerRaw.substringBeforeLast('$').replace('$', '.')
                val newOuterSimple = newOuterFqn.substringAfterLast('.')
                val newInnerSimple = mappedInnerRaw.substringAfterLast('$')
                if (scopeName != newOuterSimple) {
                    fa.setScope(NameExpr(newOuterSimple))
                    if (newOuterFqn !in seenImports && '.' in newOuterFqn) addImports += newOuterFqn
                    changed = true
                }
                if (fa.nameAsString != newInnerSimple) {
                    fa.setName(newInnerSimple)
                    changed = true
                }
            }
        }

        return changed
    }

    private fun computeRootSupportPackage(units: List<CompilationUnit>): String {
        val pkgs = units.mapNotNull { it.packageDeclaration.map { pd -> pd.nameAsString }.orElse(null) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (pkgs.isEmpty()) return ""
        if (pkgs.size == 1) return pkgs.single()
        val split = pkgs.map { it.split('.') }
        val minLen = split.minOf { it.size }
        val prefix = mutableListOf<String>()
        for (i in 0 until minLen) {
            val seg = split[0][i]
            if (split.all { it[i] == seg }) prefix += seg else break
        }
        if (prefix.size >= 2) return prefix.joinToString(".")
        val modPkg = units.firstNotNullOfOrNull { cu ->
            val hasMod = cu.types.any { td -> td.annotations.any { it.nameAsString == "Mod" || it.nameAsString.endsWith(".Mod") } }
            if (hasMod) cu.packageDeclaration.map { it.nameAsString }.orElse(null)?.takeIf { it.isNotEmpty() } else null
        }
        return modPkg ?: pkgs.minByOrNull { it.length } ?: ""
    }

    private fun emitSupportClassesAndWireModCtor(
        project: Path,
        primaryJavaRoot: Path,
        rootSupportPkg: String,
        neededSupports: Set<String>,
        registeredCapClasses: Set<String>,
        parsedFiles: List<Path>,
        apply: Boolean,
        changes: MutableList<Change>,
    ) {
        val pkgDir = if (rootSupportPkg.isNotEmpty()) primaryJavaRoot.resolve(rootSupportPkg.replace('.', '/')) else primaryJavaRoot
        val pkgLine = if (rootSupportPkg.isNotEmpty()) "package $rootSupportPkg;\n\n" else ""

        if ("CapabilityStorageSupport" in neededSupports) {
            val outFile = pkgDir.resolve("CapabilityStorageSupport.java")
            val rel = project.relativize(outFile)
            val regBody = registeredCapClasses.sorted().joinToString("\n        ") { cls ->
                "event.register($cls.class);"
            }
            val code = buildString {
                append(pkgLine)
                append(
                    """
                    import java.util.Map;
                    import java.util.concurrent.Callable;
                    import java.util.concurrent.ConcurrentHashMap;
                    import net.minecraft.core.Direction;
                    import net.minecraft.nbt.Tag;
                    import net.minecraftforge.common.capabilities.Capability;
                    import net.minecraftforge.common.capabilities.RegisterCapabilitiesEvent;

                    public final class CapabilityStorageSupport {
                        public interface Storage<T> {
                            Tag writeNBT(Capability<T> capability, T instance, Direction side);
                            void readNBT(Capability<T> capability, T instance, Direction side, Tag nbt);
                        }

                        private static final Map<String, Storage<?>> STORAGES = new ConcurrentHashMap<>();

                        private CapabilityStorageSupport() {}

                        public static <T> void register(Class<T> type, Storage<T> storage, Callable<? extends T> factory) {
                            if (type != null && storage != null) {
                                STORAGES.put(type.getName(), storage);
                                STORAGES.put(type.getName().replace('.', '/'), storage);
                            }
                        }

                        @SuppressWarnings("unchecked")
                        public static <T> Storage<T> getStorage(Capability<T> capability) {
                            return capability == null ? null : (Storage<T>) STORAGES.get(capability.getName());
                        }

                        public static <T> Tag writeNBT(Capability<T> capability, T instance, Direction side) {
                            Storage<T> storage = getStorage(capability);
                            return storage != null ? storage.writeNBT(capability, instance, side) : null;
                        }

                        public static <T> void readNBT(Capability<T> capability, T instance, Direction side, Tag nbt) {
                            Storage<T> storage = getStorage(capability);
                            if (storage != null) {
                                storage.readNBT(capability, instance, side, nbt);
                            }
                        }

                        public static void registerCapabilities(RegisterCapabilitiesEvent event) {
                            ${if (regBody.isNotEmpty()) regBody else "// No capabilities captured"}
                        }
                    }
                    """.trimIndent()
                )
                append('\n')
            }
            changes += Change(rel, 1, "Emit zero-reflection CapabilityStorageSupport for Forge 1.18.2",
                "Capability.IStorage", "CapabilityStorageSupport", Confidence.HIGH, RULE_SEMANTIC_CONTRACTS)
            if (apply) {
                Files.createDirectories(pkgDir)
                Files.writeString(outFile, code, UTF_8)
            }

            if (registeredCapClasses.isNotEmpty()) {
                for (f in parsedFiles) {
                    if (!Files.isRegularFile(f)) continue
                    val content = Forge1165JavaLayout.readUtf8(f)
                    if ("@Mod" !in content && "@net.minecraftforge.fml.common.Mod" !in content) continue
                    val cu = runCatching { StaticJavaParser.parse(content) }.getOrNull() ?: continue
                    val modCls = cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull { c ->
                        c.annotations.any { it.nameAsString == "Mod" || it.nameAsString.endsWith(".Mod") }
                    } ?: continue
                    val callExpr = "CapabilityStorageSupport::registerCapabilities"
                    if (content.contains(callExpr)) break
                    val modPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                    val stmt = StaticJavaParser.parseStatement(
                        "FMLJavaModLoadingContext.get().getModEventBus().addListener($callExpr);"
                    )
                    val ctor = modCls.constructors.firstOrNull() ?: modCls.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                    ctor.body.statements.add(stmt)
                    if (cu.imports.none { it.nameAsString == "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext" }) {
                        cu.addImport("net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext")
                    }
                    if (rootSupportPkg.isNotEmpty() && rootSupportPkg != modPkg &&
                        cu.imports.none { it.nameAsString == "$rootSupportPkg.CapabilityStorageSupport" }
                    ) {
                        cu.addImport("$rootSupportPkg.CapabilityStorageSupport")
                    }
                    changes += Change(project.relativize(f), 1, "Register capabilities via RegisterCapabilitiesEvent",
                        "CapabilityManager.INSTANCE.register", "RegisterCapabilitiesEvent", Confidence.HIGH, RULE_SEMANTIC_CONTRACTS)
                    if (apply) {
                        Files.writeString(f, cu.toString(), UTF_8)
                    }
                    break
                }
            }
        }

        if ("ModelPartSupport" in neededSupports) {
            val outFile = pkgDir.resolve("ModelPartSupport.java")
            val rel = project.relativize(outFile)
            val code = buildString {
                append(pkgLine)
                append(
                    """
                    import java.util.ArrayList;
                    import java.util.Collections;
                    import java.util.LinkedHashMap;
                    import java.util.List;
                    import java.util.Map;
                    import java.util.WeakHashMap;
                    import net.minecraft.client.model.HumanoidModel;
                    import net.minecraft.client.model.Model;
                    import net.minecraft.client.model.geom.ModelPart;
                    import net.minecraft.client.model.geom.builders.CubeDeformation;
                    import net.minecraft.client.model.geom.builders.CubeListBuilder;

                    public final class ModelPartSupport {
                        private static final class PartState {
                            final List<ModelPart.Cube> cubes;
                            final Map<String, ModelPart> children;
                            int texW;
                            int texH;
                            int texU;
                            int texV;
                            boolean mirror;

                            PartState(List<ModelPart.Cube> cubes, Map<String, ModelPart> children, int texW, int texH, int texU, int texV) {
                                this.cubes = cubes;
                                this.children = children;
                                this.texW = texW > 0 ? texW : 64;
                                this.texH = texH > 0 ? texH : 32;
                                this.texU = texU;
                                this.texV = texV;
                            }
                        }

                        private static final Map<Model, int[]> MODEL_SIZES = Collections.synchronizedMap(new WeakHashMap<>());
                        private static final Map<ModelPart, PartState> PART_STATES = Collections.synchronizedMap(new WeakHashMap<>());

                        private ModelPartSupport() {}

                        private static int[] modelSize(Model model) {
                            return MODEL_SIZES.computeIfAbsent(model, m -> new int[]{64, 32});
                        }

                        private static ModelPart newMutablePart(int texW, int texH, int texU, int texV) {
                            List<ModelPart.Cube> cubes = new ArrayList<>();
                            Map<String, ModelPart> children = new LinkedHashMap<>();
                            ModelPart part = new ModelPart(cubes, children);
                            PART_STATES.put(part, new PartState(cubes, children, texW, texH, texU, texV));
                            return part;
                        }

                        public static ModelPart createHumanoidRoot(float inflate) {
                            Map<String, ModelPart> rootChildren = new LinkedHashMap<>();
                            CubeDeformation base = new CubeDeformation(inflate);
                            rootChildren.put("head", humanoidPart(0, 0, -4.0F, -8.0F, -4.0F, 8, 8, 8, base, false, 0.0F, 0.0F));
                            rootChildren.put("hat", humanoidPart(32, 0, -4.0F, -8.0F, -4.0F, 8, 8, 8, base.extend(0.5F), false, 0.0F, 0.0F));
                            rootChildren.put("body", humanoidPart(16, 16, -4.0F, 0.0F, -2.0F, 8, 12, 4, base, false, 0.0F, 0.0F));
                            rootChildren.put("right_arm", humanoidPart(40, 16, -3.0F, -2.0F, -2.0F, 4, 12, 4, base, false, -5.0F, 2.0F));
                            rootChildren.put("left_arm", humanoidPart(40, 16, -1.0F, -2.0F, -2.0F, 4, 12, 4, base, true, 5.0F, 2.0F));
                            rootChildren.put("right_leg", humanoidPart(0, 16, -2.0F, 0.0F, -2.0F, 4, 12, 4, base, false, -1.9F, 12.0F));
                            rootChildren.put("left_leg", humanoidPart(0, 16, -2.0F, 0.0F, -2.0F, 4, 12, 4, base, true, 1.9F, 12.0F));
                            return new ModelPart(new ArrayList<>(), rootChildren);
                        }

                        public static ModelPart createPlayerRoot(float inflate, boolean slim) {
                            Map<String, ModelPart> rootChildren = new LinkedHashMap<>();
                            CubeDeformation base = new CubeDeformation(inflate);
                            CubeDeformation sleeveDef = base.extend(0.25F);
                            rootChildren.put("head", humanoidPart(64, 64, 0, 0, -4.0F, -8.0F, -4.0F, 8, 8, 8, base, false, 0.0F, 0.0F));
                            rootChildren.put("hat", humanoidPart(64, 64, 32, 0, -4.0F, -8.0F, -4.0F, 8, 8, 8, base.extend(0.5F), false, 0.0F, 0.0F));
                            rootChildren.put("body", humanoidPart(64, 64, 16, 16, -4.0F, 0.0F, -2.0F, 8, 12, 4, base, false, 0.0F, 0.0F));
                            rootChildren.put("ear", humanoidPart(64, 64, 24, 0, -3.0F, -6.0F, -1.0F, 6, 6, 1, base, false, 0.0F, 0.0F));
                            rootChildren.put("cloak", humanoidPart(64, 32, 0, 0, -5.0F, 0.0F, -1.0F, 10, 16, 1, base, false, 0.0F, 0.0F));
                            if (slim) {
                                rootChildren.put("left_arm", humanoidPart(64, 64, 32, 48, -1.0F, -2.0F, -2.0F, 3, 12, 4, base, false, 5.0F, 2.5F));
                                rootChildren.put("right_arm", humanoidPart(64, 64, 40, 16, -2.0F, -2.0F, -2.0F, 3, 12, 4, base, false, -5.0F, 2.5F));
                                rootChildren.put("left_sleeve", humanoidPart(64, 64, 48, 48, -1.0F, -2.0F, -2.0F, 3, 12, 4, sleeveDef, false, 5.0F, 2.5F));
                                rootChildren.put("right_sleeve", humanoidPart(64, 64, 40, 32, -2.0F, -2.0F, -2.0F, 3, 12, 4, sleeveDef, false, -5.0F, 2.5F));
                            } else {
                                rootChildren.put("left_arm", humanoidPart(64, 64, 32, 48, -1.0F, -2.0F, -2.0F, 4, 12, 4, base, false, 5.0F, 2.0F));
                                rootChildren.put("right_arm", humanoidPart(64, 64, 40, 16, -3.0F, -2.0F, -2.0F, 4, 12, 4, base, false, -5.0F, 2.0F));
                                rootChildren.put("left_sleeve", humanoidPart(64, 64, 48, 48, -1.0F, -2.0F, -2.0F, 4, 12, 4, sleeveDef, false, 5.0F, 2.0F));
                                rootChildren.put("right_sleeve", humanoidPart(64, 64, 40, 32, -3.0F, -2.0F, -2.0F, 4, 12, 4, sleeveDef, false, -5.0F, 2.0F));
                            }
                            rootChildren.put("left_leg", humanoidPart(64, 64, 16, 48, -2.0F, 0.0F, -2.0F, 4, 12, 4, base, false, 1.9F, 12.0F));
                            rootChildren.put("right_leg", humanoidPart(64, 64, 0, 16, -2.0F, 0.0F, -2.0F, 4, 12, 4, base, false, -1.9F, 12.0F));
                            rootChildren.put("left_pants", humanoidPart(64, 64, 0, 48, -2.0F, 0.0F, -2.0F, 4, 12, 4, sleeveDef, false, 1.9F, 12.0F));
                            rootChildren.put("right_pants", humanoidPart(64, 64, 0, 32, -2.0F, 0.0F, -2.0F, 4, 12, 4, sleeveDef, false, -1.9F, 12.0F));
                            rootChildren.put("jacket", humanoidPart(64, 64, 16, 32, -4.0F, 0.0F, -2.0F, 8, 12, 4, sleeveDef, false, 0.0F, 0.0F));
                            return new ModelPart(new ArrayList<>(), rootChildren);
                        }

                        private static ModelPart humanoidPart(
                            int u, int v, float x, float y, float z, int dx, int dy, int dz,
                            CubeDeformation def, boolean mirror, float px, float py
                        ) {
                            return humanoidPart(64, 32, u, v, x, y, z, dx, dy, dz, def, mirror, px, py);
                        }

                        private static ModelPart humanoidPart(
                            int texW, int texH, int u, int v, float x, float y, float z, int dx, int dy, int dz,
                            CubeDeformation def, boolean mirror, float px, float py
                        ) {
                            ModelPart part = newMutablePart(texW, texH, u, v);
                            PartState st = PART_STATES.get(part);
                            st.mirror = mirror;
                            CubeListBuilder builder = CubeListBuilder.create().texOffs(u, v).mirror(mirror).addBox(x, y, z, dx, dy, dz, def);
                            st.cubes.add(builder.getCubes().get(0).bake(st.texW, st.texH));
                            part.setPos(px, py, 0.0F);
                            return part;
                        }

                        public static ModelPart create(Model model) {
                            int[] sz = modelSize(model);
                            return newMutablePart(sz[0], sz[1], 0, 0);
                        }

                        public static ModelPart create(Model model, int u, int v) {
                            int[] sz = modelSize(model);
                            return newMutablePart(sz[0], sz[1], u, v);
                        }

                        public static ModelPart create(int w, int h, int u, int v) {
                            return newMutablePart(w, h, u, v);
                        }

                        public static ModelPart reset(ModelPart part, Model model) {
                            int[] sz = modelSize(model);
                            return reset(part, sz[0], sz[1], 0, 0);
                        }

                        public static ModelPart reset(ModelPart part, Model model, int u, int v) {
                            int[] sz = modelSize(model);
                            return reset(part, sz[0], sz[1], u, v);
                        }

                        public static ModelPart reset(ModelPart part, int w, int h, int u, int v) {
                            PartState st = PART_STATES.get(part);
                            if (st != null) {
                                st.cubes.clear();
                                st.children.clear();
                                st.texW = w > 0 ? w : 64;
                                st.texH = h > 0 ? h : 32;
                                st.texU = u;
                                st.texV = v;
                            }
                            if (part != null) {
                                part.setPos(0.0F, 0.0F, 0.0F);
                                part.setRotation(0.0F, 0.0F, 0.0F);
                            }
                            return part;
                        }

                        public static void setTexWidth(Model model, int w) {
                            int[] sz = modelSize(model);
                            sz[0] = w;
                            applySizeToHumanoid(model, sz[0], sz[1]);
                        }

                        public static void setTexHeight(Model model, int h) {
                            int[] sz = modelSize(model);
                            sz[1] = h;
                            applySizeToHumanoid(model, sz[0], sz[1]);
                        }

                        public static void setTexSize(Model model, int w, int h) {
                            int[] sz = modelSize(model);
                            sz[0] = w;
                            sz[1] = h;
                            applySizeToHumanoid(model, w, h);
                        }

                        public static ModelPart setTexSize(ModelPart part, int w, int h) {
                            PartState st = PART_STATES.get(part);
                            if (st != null) {
                                st.texW = w > 0 ? w : 64;
                                st.texH = h > 0 ? h : 32;
                            }
                            return part;
                        }

                        private static void applySizeToHumanoid(Model model, int w, int h) {
                            if (model instanceof HumanoidModel<?> hm) {
                                for (ModelPart part : new ModelPart[]{hm.head, hm.hat, hm.body, hm.rightArm, hm.leftArm, hm.rightLeg, hm.leftLeg}) {
                                    PartState st = PART_STATES.get(part);
                                    if (st != null) {
                                        st.texW = w;
                                        st.texH = h;
                                    }
                                }
                            }
                        }

                        public static ModelPart texOffs(ModelPart part, int u, int v) {
                            PartState st = PART_STATES.get(part);
                            if (st != null) {
                                st.texU = u;
                                st.texV = v;
                            }
                            return part;
                        }

                        public static void setMirror(ModelPart part, boolean mirror) {
                            PartState st = PART_STATES.get(part);
                            if (st != null) {
                                st.mirror = mirror;
                            }
                        }

                        public static ModelPart addChild(ModelPart parent, ModelPart child) {
                            PartState st = PART_STATES.get(parent);
                            if (st != null && child != null) {
                                st.children.put("child_" + st.children.size(), child);
                            }
                            return parent;
                        }

                        public static ModelPart addBox(ModelPart part, String name, float x, float y, float z, int dx, int dy, int dz, float delta, int u, int v) {
                            PartState st = PART_STATES.get(part);
                            if (st != null) {
                                CubeListBuilder b = CubeListBuilder.create().texOffs(u, v).mirror(st.mirror)
                                    .addBox(x, y, z, (float) dx, (float) dy, (float) dz, new CubeDeformation(delta));
                                st.cubes.add(b.getCubes().get(0).bake(st.texW, st.texH));
                            }
                            return part;
                        }

                        public static ModelPart addBox(ModelPart part, float x, float y, float z, float dx, float dy, float dz) {
                            return addBox(part, x, y, z, dx, dy, dz, 0.0F, 0.0F, 0.0F);
                        }

                        public static ModelPart addBox(ModelPart part, float x, float y, float z, float dx, float dy, float dz, boolean mirror) {
                            PartState st = PART_STATES.get(part);
                            if (st != null) {
                                CubeListBuilder b = CubeListBuilder.create().texOffs(st.texU, st.texV).mirror(mirror)
                                    .addBox(x, y, z, dx, dy, dz, CubeDeformation.NONE);
                                st.cubes.add(b.getCubes().get(0).bake(st.texW, st.texH));
                            }
                            return part;
                        }

                        public static ModelPart addBox(ModelPart part, float x, float y, float z, float dx, float dy, float dz, float delta) {
                            return addBox(part, x, y, z, dx, dy, dz, delta, delta, delta);
                        }

                        public static ModelPart addBox(ModelPart part, float x, float y, float z, float dx, float dy, float dz, float delta, boolean mirror) {
                            PartState st = PART_STATES.get(part);
                            if (st != null) {
                                CubeListBuilder b = CubeListBuilder.create().texOffs(st.texU, st.texV).mirror(mirror)
                                    .addBox(x, y, z, dx, dy, dz, new CubeDeformation(delta));
                                st.cubes.add(b.getCubes().get(0).bake(st.texW, st.texH));
                            }
                            return part;
                        }

                        public static ModelPart addBox(ModelPart part, float x, float y, float z, float dx, float dy, float dz, float gx, float gy, float gz) {
                            PartState st = PART_STATES.get(part);
                            if (st != null) {
                                CubeListBuilder b = CubeListBuilder.create().texOffs(st.texU, st.texV).mirror(st.mirror)
                                    .addBox(x, y, z, dx, dy, dz, new CubeDeformation(gx, gy, gz));
                                st.cubes.add(b.getCubes().get(0).bake(st.texW, st.texH));
                            }
                            return part;
                        }
                    }
                    """.trimIndent()
                )
                append('\n')
            }
            changes += Change(rel, 1, "Emit zero-reflection ModelPartSupport for Forge 1.18.2",
                "ModelRenderer / HumanoidModel", "ModelPartSupport", Confidence.HIGH, RULE_SEMANTIC_CONTRACTS)
            if (apply) {
                Files.createDirectories(pkgDir)
                Files.writeString(outFile, code, UTF_8)
            }
        }

        if ("BiomeLayerSupport" in neededSupports) {
            val outFile = pkgDir.resolve("BiomeLayerSupport.java")
            val rel = project.relativize(outFile)
            val code = buildString {
                append(pkgLine)
                append(
                    """
                    import java.util.function.LongFunction;

                    public final class BiomeLayerSupport {
                        private BiomeLayerSupport() {}

                        public interface IArea {
                            int getValue(int x, int z);
                        }

                        public interface IAreaFactory<A extends IArea> {
                            A make();
                        }

                        public interface INoiseRandom {
                            int random(int bound);
                        }

                        public interface IExtendedNoiseRandom<R extends IArea> extends INoiseRandom {
                            void initRandom(long x, long z);
                            int random(int a, int b);
                            int random(int a, int b, int c, int d);
                            R makeArea(LazyArea.IOperator operator);
                        }

                        public static final class LazyArea implements IArea {
                            private final IOperator op;
                            public LazyArea(IOperator op) { this.op = op; }
                            @Override public int getValue(int x, int z) { return op.apply(x, z); }
                            public interface IOperator { int apply(int x, int z); }
                        }

                        public static final class LazyAreaLayerContext implements IExtendedNoiseRandom<LazyArea> {
                            private final long seedMix;
                            private long rval;
                            public LazyAreaLayerContext(int maxCache, long seed, long salt) {
                                long s = mix(seed, salt);
                                s = mix(s, salt);
                                s = mix(s, salt);
                                this.seedMix = s;
                            }
                            private static long mix(long a, long b) {
                                a *= a * 6364136223846793005L + 1442695040888963407L;
                                return a + b;
                            }
                            @Override public void initRandom(long x, long z) {
                                long l = seedMix;
                                l = mix(l, x);
                                l = mix(l, z);
                                l = mix(l, x);
                                l = mix(l, z);
                                this.rval = l;
                            }
                            @Override public int random(int bound) {
                                if (bound <= 0) return 0;
                                int i = Math.floorMod(rval >> 24, bound);
                                rval = mix(rval, seedMix);
                                return i;
                            }
                            @Override public int random(int a, int b) { return random(2) == 0 ? a : b; }
                            @Override public int random(int a, int b, int c, int d) {
                                int k = random(4);
                                return k == 0 ? a : k == 1 ? b : k == 2 ? c : d;
                            }
                            @Override public LazyArea makeArea(LazyArea.IOperator operator) { return new LazyArea(operator); }
                        }

                        public static final class Layer {
                            public final LazyArea field_215742_b;
                            public final LazyArea area;
                            public Layer(IAreaFactory<LazyArea> factory) {
                                LazyArea made = factory.make();
                                this.field_215742_b = made;
                                this.area = made;
                            }
                            public int getValue(int x, int z) { return area.getValue(x, z); }
                        }

                        public interface IDimOffset0Transformer {
                            default int getParentX(int x) { return x; }
                            default int getParentY(int z) { return z; }
                            default int getOffsetX(int x) { return getParentX(x); }
                            default int getOffsetZ(int z) { return getParentY(z); }
                        }

                        public interface IDimOffset1Transformer {
                            default int getParentX(int x) { return x - 1; }
                            default int getParentY(int z) { return z - 1; }
                            default int getOffsetX(int x) { return getParentX(x); }
                            default int getOffsetZ(int z) { return getParentY(z); }
                        }

                        public interface IAreaTransformer0 {
                            int apply(INoiseRandom rand, int x, int z);
                            default <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context) {
                                return () -> context.makeArea((x, z) -> {
                                    context.initRandom(x, z);
                                    return this.apply(context, x, z);
                                });
                            }
                        }

                        public interface IAreaTransformer1 {
                            int apply(IExtendedNoiseRandom<?> context, IArea area, int x, int z);
                            default <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> areaFactory) {
                                return () -> {
                                    R area = areaFactory.make();
                                    return context.makeArea((x, z) -> {
                                        context.initRandom(x, z);
                                        return this.apply(context, area, x, z);
                                    });
                                };
                            }
                        }

                        public interface IAreaTransformer2 {
                            int apply(INoiseRandom rand, IArea areaX, IArea areaY, int x, int z);
                            default <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> f1, IAreaFactory<R> f2) {
                                return () -> {
                                    R a1 = f1.make();
                                    R a2 = f2.make();
                                    return context.makeArea((x, z) -> {
                                        context.initRandom(x, z);
                                        return this.apply(context, a1, a2, x, z);
                                    });
                                };
                            }
                        }

                        public interface IC0Transformer extends IDimOffset0Transformer {
                            int apply(INoiseRandom rand, int value);
                            default <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> factory) {
                                return () -> {
                                    R parent = factory.make();
                                    return context.makeArea((x, z) -> {
                                        context.initRandom(x, z);
                                        return this.apply(context, parent.getValue(getParentX(x), getParentY(z)));
                                    });
                                };
                            }
                        }

                        public interface IC1Transformer extends IDimOffset1Transformer {
                            int apply(INoiseRandom rand, int value);
                            default <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> factory) {
                                return () -> {
                                    R parent = factory.make();
                                    return context.makeArea((x, z) -> {
                                        context.initRandom(x, z);
                                        return this.apply(context, parent.getValue(getParentX(x + 1), getParentY(z + 1)));
                                    });
                                };
                            }
                        }

                        public interface ICastleTransformer extends IDimOffset1Transformer {
                            int apply(INoiseRandom rand, int north, int west, int south, int east, int center);
                            default <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> factory) {
                                return () -> {
                                    R p = factory.make();
                                    return context.makeArea((x, z) -> {
                                        context.initRandom(x, z);
                                        return this.apply(context, p.getValue(x, z - 1), p.getValue(x + 1, z), p.getValue(x, z + 1), p.getValue(x - 1, z), p.getValue(x, z));
                                    });
                                };
                            }
                        }

                        public interface IBishopTransformer extends IDimOffset1Transformer {
                            int apply(INoiseRandom rand, int sw, int se, int ne, int nw, int center);
                            default <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> factory) {
                                return () -> {
                                    R p = factory.make();
                                    return context.makeArea((x, z) -> {
                                        context.initRandom(x, z);
                                        return this.apply(context, p.getValue(x - 1, z + 1), p.getValue(x + 1, z + 1), p.getValue(x + 1, z - 1), p.getValue(x - 1, z - 1), p.getValue(x, z));
                                    });
                                };
                            }
                        }

                        public interface ILayerRepeatable {
                            <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> factory);
                        }

                        public enum IslandLayer {
                            INSTANCE;
                            public <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context) {
                                return () -> context.makeArea((x, z) -> {
                                    context.initRandom(x, z);
                                    return (x == 0 && z == 0) ? 1 : (context.random(10) == 0 ? 1 : 0);
                                });
                            }
                        }

                        public enum ZoomLayer implements ILayerRepeatable {
                            NORMAL, FUZZY;
                            @Override public <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> factory) {
                                return () -> {
                                    R p = factory.make();
                                    return context.makeArea((x, z) -> {
                                        context.initRandom(x, z);
                                        return p.getValue(Math.floorDiv(x, 2), Math.floorDiv(z, 2));
                                    });
                                };
                            }
                        }

                        public enum SmoothLayer implements ILayerRepeatable {
                            INSTANCE;
                            @Override public <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> factory) {
                                return factory;
                            }
                        }

                        public static final class EdgeLayer {
                            public enum CoolWarm {
                                INSTANCE;
                                public <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> factory) {
                                    return factory;
                                }
                            }
                        }

                        public enum StartRiverLayer implements IC0Transformer {
                            INSTANCE;
                            @Override public int apply(INoiseRandom rand, int value) {
                                return value == 0 ? value : rand.random(299999) + 2;
                            }
                        }

                        public enum HillsLayer {
                            INSTANCE;
                            public <R extends IArea> IAreaFactory<R> apply(IExtendedNoiseRandom<R> context, IAreaFactory<R> f1, IAreaFactory<R> f2) {
                                return f1;
                            }
                        }

                        public enum EdgeBiomeLayer implements ICastleTransformer {
                            INSTANCE;
                            @Override public int apply(INoiseRandom rand, int n, int w, int s, int e, int center) {
                                return center;
                            }
                        }

                        public static final class LayerUtil {
                            private LayerUtil() {}
                            public static <R extends IArea, C extends IExtendedNoiseRandom<R>> IAreaFactory<R> repeat(long seed, ILayerRepeatable layer, IAreaFactory<R> factory, int count, LongFunction<C> contextFactory) {
                                IAreaFactory<R> out = factory;
                                for (int i = 0; i < count; i++) {
                                    out = layer.apply(contextFactory.apply(seed + i), out);
                                }
                                return out;
                            }
                        }
                    }
                    """.trimIndent()
                )
                append('\n')
            }
            changes += Change(rel, 1, "Emit zero-reflection BiomeLayerSupport for Forge 1.18.2",
                "1.16.5 net.minecraft.world.gen.layer", "BiomeLayerSupport", Confidence.HIGH, RULE_SEMANTIC_CONTRACTS)
            if (apply) {
                Files.createDirectories(pkgDir)
                Files.writeString(outFile, code, UTF_8)
            }
        }

        if ("SurfaceBuilderSupport" in neededSupports) {
            val outFile = pkgDir.resolve("SurfaceBuilderSupport.java")
            val rel = project.relativize(outFile)
            val code = buildString {
                append(pkgLine)
                append(
                    """
                    import net.minecraft.world.level.block.state.BlockState;

                    public final class SurfaceBuilderSupport {
                        private SurfaceBuilderSupport() {}

                        public interface ISurfaceBuilderConfig {
                            BlockState getTopMaterial();
                            BlockState getUnderMaterial();
                            BlockState getUnderwaterMaterial();
                        }

                        public static final class SurfaceBuilderConfig implements ISurfaceBuilderConfig {
                            private final BlockState top;
                            private final BlockState under;
                            private final BlockState underwater;
                            public SurfaceBuilderConfig(BlockState top, BlockState under, BlockState underwater) {
                                this.top = top;
                                this.under = under;
                                this.underwater = underwater;
                            }
                            @Override public BlockState getTopMaterial() { return top; }
                            @Override public BlockState getUnderMaterial() { return under; }
                            @Override public BlockState getUnderwaterMaterial() { return underwater; }
                        }

                        public static final class ConfiguredSurfaceBuilder<SC extends ISurfaceBuilderConfig> {
                            public final SC config;
                            public ConfiguredSurfaceBuilder(SC config) { this.config = config; }
                            public SC getConfig() { return config; }
                        }

                        public static final class SurfaceBuilder<SC extends ISurfaceBuilderConfig> {
                            public static final SurfaceBuilder<SurfaceBuilderConfig> DEFAULT = new SurfaceBuilder<>();
                            public <T extends ISurfaceBuilderConfig> ConfiguredSurfaceBuilder<T> func_242929_a(T cfg) {
                                return new ConfiguredSurfaceBuilder<>(cfg);
                            }
                            public <T extends ISurfaceBuilderConfig> ConfiguredSurfaceBuilder<T> configured(T cfg) {
                                return new ConfiguredSurfaceBuilder<>(cfg);
                            }
                        }
                    }
                    """.trimIndent()
                )
                append('\n')
            }
            changes += Change(rel, 1, "Emit zero-reflection SurfaceBuilderSupport for Forge 1.18.2",
                "1.16.5 SurfaceBuilder", "SurfaceBuilderSupport", Confidence.HIGH, RULE_SEMANTIC_CONTRACTS)
            if (apply) {
                Files.createDirectories(pkgDir)
                Files.writeString(outFile, code, UTF_8)
            }
        }

        if ("StructureSettingsSupport" in neededSupports) {
            val outFile = pkgDir.resolve("StructureSettingsSupport.java")
            val rel = project.relativize(outFile)
            val code = buildString {
                append(pkgLine)
                append(
                    """
                    import java.util.HashMap;
                    import java.util.Map;
                    import java.util.Optional;
                    import javax.annotation.Nullable;
                    import net.minecraft.core.Holder;
                    import net.minecraft.world.level.chunk.ChunkGenerator;
                    import net.minecraft.world.level.levelgen.feature.StructureFeature;
                    import net.minecraft.world.level.levelgen.structure.StructureSet;
                    import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
                    import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
                    import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

                    public final class StructureSettingsSupport {
                        private StructureSettingsSupport() {}

                        public static final class DimensionStructuresSettings {
                            private final Map<StructureFeature<?>, RandomSpreadStructurePlacement> structureConfig;
                            @Nullable
                            private final ConcentricRingsStructurePlacement stronghold;

                            public DimensionStructuresSettings(
                                Optional<ConcentricRingsStructurePlacement> stronghold,
                                Map<StructureFeature<?>, RandomSpreadStructurePlacement> structureConfig
                            ) {
                                this.stronghold = stronghold.orElse(null);
                                this.structureConfig = structureConfig;
                            }

                            public DimensionStructuresSettings(boolean defaultStronghold) {
                                this.stronghold = defaultStronghold ? new ConcentricRingsStructurePlacement(32, 3, 128) : null;
                                this.structureConfig = new HashMap<>();
                            }

                            public Map<StructureFeature<?>, RandomSpreadStructurePlacement> structureConfig() {
                                return this.structureConfig;
                            }

                            @Nullable
                            public RandomSpreadStructurePlacement getConfig(StructureFeature<?> feature) {
                                return this.structureConfig.get(feature);
                            }

                            @Nullable
                            public ConcentricRingsStructurePlacement stronghold() {
                                return this.stronghold;
                            }
                        }

                        public static DimensionStructuresSettings fromChunkGenerator(ChunkGenerator generator) {
                            Map<StructureFeature<?>, RandomSpreadStructurePlacement> placements = new HashMap<>();
                            ConcentricRingsStructurePlacement stronghold = null;
                            if (generator != null) {
                                for (Holder<StructureSet> setHolder : generator.possibleStructureSets().toList()) {
                                    StructureSet set = setHolder.value();
                                    StructurePlacement placement = set.placement();
                                    if (placement instanceof ConcentricRingsStructurePlacement rings && stronghold == null) {
                                        stronghold = rings;
                                    } else if (placement instanceof RandomSpreadStructurePlacement spread) {
                                        for (StructureSet.StructureSelectionEntry entry : set.structures()) {
                                            placements.putIfAbsent(entry.structure().value().feature, spread);
                                        }
                                    }
                                }
                            }
                            return new DimensionStructuresSettings(Optional.ofNullable(stronghold), placements);
                        }
                    }
                    """.trimIndent()
                )
                append('\n')
            }
            changes += Change(rel, 1, "Emit zero-reflection StructureSettingsSupport for Forge 1.18.2",
                "1.16.5 DimensionStructuresSettings", "StructureSettingsSupport", Confidence.HIGH, RULE_SEMANTIC_CONTRACTS)
            if (apply) {
                Files.createDirectories(pkgDir)
                Files.writeString(outFile, code, UTF_8)
            }
        }

        if ("RegistrySupport" in neededSupports) {
            val outFile = pkgDir.resolve("RegistrySupport.java")
            val rel = project.relativize(outFile)
            val code = buildString {
                append(pkgLine)
                append(
                    """
                    import net.minecraft.core.MappedRegistry;
                    import net.minecraft.core.Registry;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraftforge.registries.GameData;

                    public final class RegistrySupport {
                        private RegistrySupport() {}

                        public static void unfreezeRegistries() {
                            GameData.unfreezeData();
                        }

                        public static <T> T register(Registry<? super T> registry, String id, T value) {
                            if (registry instanceof MappedRegistry<?> mapped) {
                                mapped.unfreeze();
                            }
                            return Registry.register(registry, id, value);
                        }

                        public static <V, T extends V> T register(Registry<V> registry, ResourceLocation id, T value) {
                            if (registry instanceof MappedRegistry<?> mapped) {
                                mapped.unfreeze();
                            }
                            return Registry.register(registry, id, value);
                        }

                        public static <V, T extends V> T register(Registry<V> registry, ResourceKey<V> key, T value) {
                            if (registry instanceof MappedRegistry<?> mapped) {
                                mapped.unfreeze();
                            }
                            return Registry.register(registry, key, value);
                        }
                    }
                    """.trimIndent()
                )
                append('\n')
            }
            changes += Change(rel, 1, "Emit zero-reflection RegistrySupport for frozen 1.18.2 vanilla registries",
                "1.16.5 Registry.register", "RegistrySupport.register", Confidence.HIGH, RULE_SEMANTIC_CONTRACTS)
            if (apply) {
                Files.createDirectories(pkgDir)
                Files.writeString(outFile, code, UTF_8)
            }
        }
    }
}

private class IdentityHashMap<K, V> : java.util.IdentityHashMap<K, V>()
