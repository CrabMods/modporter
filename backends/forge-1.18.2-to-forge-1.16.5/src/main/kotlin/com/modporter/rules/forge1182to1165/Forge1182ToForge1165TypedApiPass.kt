package com.modporter.rules.forge1182to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.CharLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LongLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.TextBlockLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.VarType
import com.github.javaparser.resolution.types.ResolvedArrayType
import com.github.javaparser.resolution.types.ResolvedPrimitiveType
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1182to1165.Forge1182ToForge1165Mappings.ObjectVararg
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Whole-project SDK-backed Java 17 (1.18.2 Mojang) -> Java 8 (1.16.5 MCP/SRG) AST migration pass.
 *
 * Guarantees:
 * - Strictly checks reverse mapping uniqueness and target SDK presence before rewriting.
 * - Resolves whole-project subclass hierarchies for method overrides, inherited fields/methods,
 *   super/this calls, method references, nested classes, and wildcard imports.
 * - Leaves unrelated symbols and locally shadowed members untouched.
 * - Explicitly refuses Java 9-17 syntax that cannot be safely emitted as Java 8, ambiguous
 *   reverse mappings, and 1.17/1.18-only Minecraft/Forge APIs.
 */
internal class Forge1182ToForge1165TypedApiPass(
    private val sdkContext: Forge1182BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.16.5 Typed AST & Java 8 backport"
    override val order = 30
    override val registeredRuleIds = setOf(
        RULE_CLASS_RENAME,
        RULE_FIELD_RENAME,
        RULE_METHOD_RENAME,
        RULE_OVERRIDE_RENAME,
        RULE_METHOD_REF_RENAME,
        RULE_WILDCARD_IMPORT,
        RULE_JAVA17_TEXT_BLOCK,
        RULE_JAVA17_VAR,
        RULE_REFUSAL_JAVA17_SYNTAX,
        RULE_REFUSAL_AMBIGUOUS,
        RULE_REFUSAL_UNSUPPORTED_FEATURE,
        Forge1182SemanticRewriters.RULE_LOGGING,
        Forge1182SemanticRewriters.RULE_CONSTANTS,
        Forge1182SemanticRewriters.RULE_BLOCK_ENTITY,
        Forge1182SemanticRewriters.RULE_COMMON_IDIOMS,
        Forge1182SemanticRewriters.RULE_BLAZE3D,
        Forge1182SemanticRewriters.RULE_ENTITY_REMOVAL,
        Forge1182SemanticRewriters.RULE_ENTITY_RENDERER,
        Forge1182SemanticRewriters.RULE_BLOCK_ENTITY_RENDERER,
        Forge1182SemanticRewriters.RULE_EXTENSION_POINT,
        Forge1182SemanticRewriters.RULE_IMC_MESSAGE,
        Forge1182SemanticRewriters.RULE_PLAYER_REACH,
        Forge1182SemanticRewriters.RULE_ITEM_DURABILITY_BAR,
        Forge1182SemanticRewriters.RULE_BLOCK_ENTITY_VALID,
        Forge1182SemanticRewriters.RULE_FORGE_LOG_MARKER,
        Forge1182SemanticRewriters.RULE_JETBRAINS_NULLABILITY,
        Forge1182SemanticRewriters.RULE_ENTITY_FIELD_GETTERS,
        Forge1182SemanticRewriters.RULE_CHECK_RESULT,
        Forge1182SemanticRewriters.RULE_WORLD_BUILD_HEIGHT,
        Forge1182SemanticRewriters.RULE_REGISTRY_UNFREEZE,
        Forge1182SemanticRewriters.RULE_OVERLAY_ELEMENT,
        Forge1182SemanticRewriters.RULE_SRG_REFLECTION,
        Forge1182SemanticRewriters.RULE_CONTAINER_BACKPORT,
        Forge1182SemanticRewriters.RULE_JAVA8_STDLIB,
        Forge1182OverlayRegistryBackport.RULE_OVERLAY_REGISTRY,
        Forge1182BlockEntityTickerBackport.RULE_BLOCK_ENTITY_TICKER,
        Forge1182TagKeyBackport.RULE_TAG_KEY,
        Forge1182Java8Downleveler.RULE_RECORD_DOWNLEVEL,
        Forge1182Java8Downleveler.RULE_PATTERN_INSTANCEOF,
        Forge1182Java8Downleveler.RULE_SWITCH_DOWNLEVEL,
        Forge1182Java8Downleveler.RULE_FOREACH_VAR,
        Forge1182MixinRewriter.RULE_MIXIN_ACCESSOR,
        Forge1182MixinRewriter.RULE_MIXIN_SHADOW,
        Forge1182MixinRewriter.RULE_MIXIN_INJECT,
        Forge1182MixinRewriter.RULE_MIXIN_INVOKER,
        Forge1182MixinRewriter.RULE_MIXIN_OVERWRITE,
    )

    companion object {
        const val RULE_CLASS_RENAME = "forge1182-1165.api.class-rename"
        const val RULE_FIELD_RENAME = "forge1182-1165.api.field-rename"
        const val RULE_METHOD_RENAME = "forge1182-1165.api.method-rename"
        const val RULE_OVERRIDE_RENAME = "forge1182-1165.api.method-override-rename"
        const val RULE_METHOD_REF_RENAME = "forge1182-1165.api.method-ref-rename"
        const val RULE_WILDCARD_IMPORT = "forge1182-1165.api.wildcard-import"
        const val RULE_JAVA17_TEXT_BLOCK = "forge1182-1165.java8.text-block"
        const val RULE_JAVA17_VAR = "forge1182-1165.java8.var-downlevel"
        const val RULE_REFUSAL_JAVA17_SYNTAX = "forge1182-1165.refusal.java17-syntax"
        const val RULE_REFUSAL_AMBIGUOUS = "forge1182-1165.refusal.ambiguous-reverse"
        const val RULE_REFUSAL_UNSUPPORTED_FEATURE = "forge1182-1165.refusal.unsupported-feature"

        private val MIN_BUILD_HEIGHT_METHODS = setOf("getMinBuildHeight", "getMinSection", "getMaxSection")
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    internal data class ProjectHierarchy(
        val directParents: Map<String, List<String>>,
        val declaredFields: Map<String, Set<String>>,
        val declaredMethods: Map<String, Set<Pair<String, Int>>>,
        val sourceClassFqns: Set<String>,
        val trailingPosStateBlockEntities: Map<String, Set<Int>>,
    )

    private fun run(project: Path, apply: Boolean): PassResult {
        if (!sdkContext.deferFlush) sdkContext.resetRunState()
        sdkContext.bind(project)
        val sourceIndex = sdkContext.sourceIndex
        val targetIndex = sdkContext.targetIndex
        if (sourceIndex == null || targetIndex == null) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("[MISSING_TARGET_SDK] Forge 1.18.2 -> 1.16.5 Typed AST pass requires --sdk-lock with source and target SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val javaFiles = Forge1182BackportJavaLayout.javaFiles(project, includeTests = false)
        if (javaFiles.isEmpty()) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }

        val solver = sdkContext.createSourceSolver(project)
        val parserConfig = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .apply {
                if (solver != null) setSymbolResolver(JavaSymbolSolver(solver))
            }
        val parser = JavaParser(parserConfig)
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val refusals = mutableListOf<RuleRefusal>()

        // Phase 0: Parse all Java files to build whole-project hierarchy & zero-arg BlockEntity candidates
        val parsedFiles = mutableListOf<Triple<Path, Path, CompilationUnit>>()
        for (file in javaFiles) {
            val rel = project.relativize(file)
            val original = sdkContext.readSource(file)
            val parseResult = parser.parse(original)
            val cu = parseResult.result.orElse(null)
            if (cu == null || !parseResult.isSuccessful) {
                errors += "$rel: failed to parse Java 17 source: ${parseResult.problems.joinToString("; ") { it.verboseMessage }}"
                continue
            }
            parsedFiles += Triple(file, rel, cu)
        }

        val hierarchy = buildProjectHierarchy(parsedFiles.map { it.third }, sourceIndex, targetIndex)
        val tickerPlan = Forge1182BlockEntityTickerBackport.planProjectTickers(
            parsedFiles = parsedFiles,
            targetIndex = targetIndex,
            ancestorsOf = { fqn -> collectAncestors(fqn, hierarchy.directParents, sourceIndex) },
            typeFqn = { unit, cls -> typeFqn(unit, cls) },
            resolveTypeFqnInCu = { unit, cit ->
                val imp = buildSimpleImportMap(unit)
                val wc = buildWildcardPackageList(unit)
                val p = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                resolveTypeFqn(cit, imp, wc, p, hierarchy.sourceClassFqns, sourceIndex)
            },
        )
        val tagIndex = Forge1182TagKeyBackport.planProjectTagKeys(
            parsedFiles = parsedFiles,
            typeFqn = { unit, td -> typeFqn(unit, td) },
            resolveTypeFqnInCu = { unit, cit ->
                val imp = buildSimpleImportMap(unit)
                val wc = buildWildcardPackageList(unit)
                val p = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                resolveTypeFqn(cit, imp, wc, p, hierarchy.sourceClassFqns, sourceIndex)
            },
        )
        val bridgePackage = parsedFiles
            .mapNotNull { it.third.packageDeclaration.map { pd -> pd.nameAsString }.orElse(null)?.takeIf(String::isNotEmpty) }
            .distinct()
            .sortedWith(compareBy<String> { it.length }.thenBy { it })
            .firstOrNull()
            ?: "modporter.overlay"
        // Bind on the original project trees. A caller may precede the declaring file
        // and may have no other edits that would cause it to be published.
        val mixinEdits = parsedFiles.associate { (_, rel, _) ->
            rel to mutableListOf<Forge1182MixinRewriter.PlannedMixinEdit>()
        }
        val shadowUnits by lazy {
            val units = parsedFiles.associateTo(linkedMapOf()) { (_, rel, cu) -> rel to cu }
            // Test sources are outside the write set. Refuse a rename if they depend on it.
            for (file in Forge1182BackportJavaLayout.javaFiles(project, includeTests = true)) {
                val rel = project.relativize(file)
                if (rel in units) continue
                val result = parser.parse(sdkContext.readSource(file))
                if (result.isSuccessful) units[rel] = result.result.get()
                else errors += "$rel: [AMBIGUOUS_TARGET] Cannot verify @Shadow usages in unparsed source"
            }
            units
        }
        for ((_, rel, cu) in parsedFiles) {
            val imports = buildSimpleImportMap(cu)
            val wildcards = buildWildcardPackageList(cu)
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            Forge1182MixinRewriter.planMixinRewrites(
                cu, rel, imports, pkg, hierarchy.sourceClassFqns, sourceIndex, targetIndex, sdkContext.mappings,
                resolveTypeFqn = { cit -> resolveTypeFqn(cit, imports, wildcards, pkg, hierarchy.sourceClassFqns, sourceIndex) },
                isLocallyShadowed = ::isLocallyShadowed,
                shadowUnits = { shadowUnits },
                editsByFile = mixinEdits,
                errors = errors,
            )
        }
        val pendingWrites = LinkedHashMap<Path, String>()
        var needsOverlayBridge = false

        for ((file, rel, cu) in parsedFiles) {
            val fileChanges = mutableListOf<Change>()
            val fileErrors = mutableListOf<String>()
            val fileUsedBridge = transformCompilationUnit(
                cu, rel, sourceIndex, targetIndex, hierarchy, fileChanges, fileErrors, refusals,
                bridgePackage, tickerPlan, tagIndex, mixinEdits.getValue(rel),
            )
            if (fileUsedBridge) needsOverlayBridge = true
            errors += fileErrors

            // Stage clean rewritten files in memory only; never write partial per-file edits to disk.
            if (fileChanges.isNotEmpty() && fileErrors.isEmpty()) {
                changes += fileChanges
                pendingWrites[file] = cu.toString()
            }
        }

        if (needsOverlayBridge && errors.isEmpty()) {
            val mainJavaRoot = Forge1182BackportJavaLayout.javaRoots(project).firstOrNull()
                ?: project.resolve("src/main/java")
            val pkgPath = bridgePackage.replace('.', '/')
            val bridgeFile = mainJavaRoot.resolve(pkgPath).resolve("${Forge1182OverlayRegistryBackport.BRIDGE_SIMPLE_NAME}.java")
            val relBridge = project.relativize(bridgeFile)
            val generated = Forge1182OverlayRegistryBackport.generateBridgeSource(bridgePackage)
            if (bridgeFile in pendingWrites || !sdkContext.ownsGeneratedDestination(bridgeFile, generated)) {
                errors += "$relBridge: [AMBIGUOUS_TARGET] Refusing to overwrite authored overlay bridge"
            } else {
                changes += Change(
                    relBridge,
                    1,
                    "Generate Forge 1.16.5 RenderGameOverlayEvent bridge for verified 1.18.2 OverlayRegistry/IIngameOverlay usages",
                    "OverlayRegistry",
                    "$bridgePackage.${Forge1182OverlayRegistryBackport.BRIDGE_SIMPLE_NAME}",
                    Confidence.HIGH,
                    Forge1182OverlayRegistryBackport.RULE_OVERLAY_REGISTRY,
                )
                pendingWrites[bridgeFile] = generated
            }
        }

        val published = sdkContext.commitOrStage(pendingWrites, changes, apply, errors.isNotEmpty() || refusals.isNotEmpty())
        return PassResult(name, published, errors, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    private fun buildProjectHierarchy(
        units: List<CompilationUnit>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
    ): ProjectHierarchy {
        val directParents = LinkedHashMap<String, List<String>>()
        val declaredFields = LinkedHashMap<String, MutableSet<String>>()
        val declaredMethods = LinkedHashMap<String, MutableSet<Pair<String, Int>>>()
        val sourceClassFqns = LinkedHashSet<String>()

        for (cu in units) {
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                sourceClassFqns += typeFqn(cu, td)
            }
        }
        for (cu in units) {
            val impMap = buildSimpleImportMap(cu)
            val wildcardPkgs = buildWildcardPackageList(cu)
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val fqn = typeFqn(cu, td)
                val parents = mutableListOf<String>()
                val rawParentTypes = when (td) {
                    is ClassOrInterfaceDeclaration -> td.extendedTypes + td.implementedTypes
                    is EnumDeclaration -> td.implementedTypes
                    else -> emptyList()
                }
                for (pt in rawParentTypes) {
                    val resolved = resolveTypeFqn(pt, impMap, wildcardPkgs, pkg, sourceClassFqns, sourceIndex)
                    if (resolved != null) parents += resolved
                }
                if (parents.isNotEmpty()) directParents[fqn] = parents

                val fSet = declaredFields.getOrPut(fqn) { HashSet() }
                for (fd in td.fields) {
                    for (v in fd.variables) fSet += v.nameAsString
                }
                val mSet = declaredMethods.getOrPut(fqn) { HashSet() }
                for (md in td.methods) {
                    mSet += md.nameAsString to md.parameters.size
                }
            }
        }

        fun ancestorsOf(fqn: String): List<String> = collectAncestors(fqn, directParents, sourceIndex)
        val trailingPosStateBEs = Forge1182SemanticRewriters.findTrailingPosStateBlockEntities(
            units = units,
            ancestorsOf = ::ancestorsOf,
            directSuperOf = { fqn -> directParents[fqn]?.firstOrNull() },
            mappings = sdkContext.mappings,
            targetIndex = targetIndex,
            typeFqn = { cu, cls -> typeFqn(cu, cls) },
        )

        return ProjectHierarchy(directParents, declaredFields, declaredMethods, sourceClassFqns, trailingPosStateBEs)
    }

    private fun collectAncestors(
        fqn: String,
        directParents: Map<String, List<String>>,
        sourceIndex: Forge1182BackportSdkIndex,
    ): List<String> {
        val seen = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()
        queue += fqn
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur)) continue
            directParents[cur]?.forEach { queue += it }
            val resolvedBin = sourceIndex.resolveBinaryName(cur)
                ?: sdkContext.mappings.canonicalizeSourceEventOwner(cur, sourceIndex)
            resolvedBin?.let { bin ->
                if (bin != cur && bin !in seen) queue += bin
                for (anc in sourceIndex.ancestors(bin)) {
                    if (anc != bin) queue += anc
                }
            }
        }
        return seen.toList()
    }

    internal fun transformCompilationUnit(
        cu: CompilationUnit,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        hierarchy: ProjectHierarchy = ProjectHierarchy(emptyMap(), emptyMap(), emptyMap(), emptySet(), emptyMap()),
        changes: MutableList<Change>,
        errors: MutableList<String>,
        refusals: MutableList<RuleRefusal>,
        bridgePackage: String = cu.packageDeclaration.map { it.nameAsString }.orElse("").ifEmpty { "modporter.overlay" },
        tickerPlan: Forge1182BlockEntityTickerBackport.ProjectTickerPlan = Forge1182BlockEntityTickerBackport.ProjectTickerPlan.EMPTY,
        tagIndex: Forge1182TagKeyBackport.ProjectTagIndex = Forge1182TagKeyBackport.ProjectTagIndex.EMPTY,
        mixinEdits: List<Forge1182MixinRewriter.PlannedMixinEdit>,
    ): Boolean {
        val mappings = sdkContext.mappings
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")

        // 1. Collect original 1.18.2 imports BEFORE mutating AST so symbol solver resolves source types cleanly.
        val simpleToOldFqn = buildSimpleImportMap(cu)
        val wildcardPackages = buildWildcardPackageList(cu)
        val simpleToNewFqn = LinkedHashMap<String, String>()

        fun ancestorsOf(fqn: String): List<String> = collectAncestors(fqn, hierarchy.directParents, sourceIndex)

        fun enclosingTypeAncestors(node: Node): Pair<String?, List<String>> {
            var cur: Node? = node.parentNode.orElse(null)
            while (cur != null) {
                if (cur is ObjectCreationExpr && cur.anonymousClassBody.isPresent) {
                    val anonBase = resolveTypeFqn(cur.type, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)
                    if (anonBase != null) {
                        return null to ancestorsOf(anonBase)
                    }
                }
                if (cur is TypeDeclaration<*>) {
                    val fqn = typeFqn(cu, cur)
                    return fqn to ancestorsOf(fqn)
                }
                cur = cur.parentNode.orElse(null)
            }
            return null to emptyList()
        }

        // 2b. Semantic rewriters (SLF4J->Log4j2, Block/NBT constants, BlockEntity->TileEntity, SRG reflection, Java 8 stdlib)
        fun overrides(method: MethodDeclaration) =
            method.annotations.any { it.nameAsString.substringAfterLast('.') == "Override" }
        val originalOverrides = cu.findAll(MethodDeclaration::class.java).filter(::overrides)
        val neededImports = Forge1182SemanticRewriters.applyPreImportRewrites(
            cu = cu,
            rel = rel,
            simpleToOldFqn = simpleToOldFqn,
            sourceIndex = sourceIndex,
            targetIndex = targetIndex,
            mappings = mappings,
            ancestorsOf = ::ancestorsOf,
            directSuperOf = { fqn -> hierarchy.directParents[fqn]?.firstOrNull() },
            typeFqn = { unit, cls -> typeFqn(unit, cls) },
            trailingPosStateBlockEntities = hierarchy.trailingPosStateBlockEntities,
            resolveOwner = { expr -> resolveOwnerType(expr, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, ::enclosingTypeAncestors) },
            resolveTypeFqn = { cit -> resolveTypeFqn(cit, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex) },
            changes = changes,
            errors = errors,
        ).toMutableSet()

        val usedOverlayBridge = Forge1182OverlayRegistryBackport.rewriteCompilationUnit(
            cu = cu,
            rel = rel,
            bridgePackage = bridgePackage,
            simpleToOldFqn = simpleToOldFqn,
            targetIndex = targetIndex,
            resolveOwner = { expr -> resolveOwnerType(expr, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, ::enclosingTypeAncestors) },
            neededImports = neededImports,
            changes = changes,
            errors = errors,
        )

        Forge1182BlockEntityTickerBackport.rewriteBlockFile(
            cu = cu,
            rel = rel,
            plan = tickerPlan,
            simpleToOldFqn = simpleToOldFqn,
            changes = changes,
            errors = errors,
        )

        Forge1182TagKeyBackport.rewriteCompilationUnit(
            cu = cu,
            rel = rel,
            simpleToOldFqn = simpleToOldFqn,
            sourceIndex = sourceIndex,
            targetIndex = targetIndex,
            projectTagIndex = tagIndex,
            ancestorsOf = ::ancestorsOf,
            typeFqn = { unit, td -> typeFqn(unit, td) },
            resolveOwner = { expr -> resolveOwnerType(expr, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, ::enclosingTypeAncestors) },
            resolveTypeFqn = { cit -> resolveTypeFqn(cit, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex) },
            neededImports = neededImports,
            changes = changes,
            errors = errors,
        )

        // 3. SDK-verified reverse field renames (planned against intact 1.18.2 AST before import/type mutations)
        val fieldEdits = mutableListOf<Triple<FieldAccessExpr, String, String>>()
        val nestedClassFieldEdits = mutableListOf<Triple<FieldAccessExpr, String, String>>()
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            val owner1182 = resolveOwnerType(fa.scope, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, ::enclosingTypeAncestors) ?: continue
            val fieldName = fa.nameAsString
            // Fail closed on 1.17/1.18-only ParticleTypes constants absent from 1.16.5 SDK
            val ownerBin = sourceIndex.resolveBinaryName(owner1182) ?: owner1182
            if (ownerBin == "net.minecraft.core.particles.ParticleTypes" &&
                fieldName in Forge1182ToForge1165Mappings.UNSUPPORTED_117_118_PARTICLE_TYPES
            ) {
                val line = fa.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [MISSING_TARGET_SDK] 1.17/1.18 ParticleTypes.$fieldName does not exist in Minecraft 1.16.5"
                continue
            }
            // Check if this is actually a renamed nested class qualifier (e.g. Player.BedSleepingProblem)
            val nestedCandidate = "$owner1182\$$fieldName"
            val mappedNested = mappings.mapClassName(nestedCandidate, targetIndex, dotInner = false)
            if (mappedNested != null) {
                val mappedInnerSimple = mappedNested.substringAfterLast('$')
                if (mappedInnerSimple != fieldName) {
                    nestedClassFieldEdits += Triple(fa, mappedInnerSimple, nestedCandidate)
                    continue
                }
            }
            val mappedField = mapFieldAcrossHierarchy(owner1182, fieldName, hierarchy, sourceIndex, targetIndex)
            if (mappedField != null && mappedField != fieldName) {
                fieldEdits += Triple(fa, mappedField, owner1182)
            }
        }

        // 3b. Unqualified inherited MC field accesses (NameExpr) inside MC/Forge subclasses (strictly respecting shadowing)
        val sourceSimpleNames = hierarchy.sourceClassFqns.mapTo(HashSet()) { it.substringAfterLast('.').substringAfterLast('$') }
        val unqualifiedFieldEdits = mutableListOf<Triple<NameExpr, String, String>>()
        for (ne in cu.findAll(NameExpr::class.java)) {
            val name = ne.nameAsString
            if (name in simpleToOldFqn || name in sourceSimpleNames) continue
            if (isLocallyShadowed(ne, name)) continue
            val (enclFqn, ancs) = enclosingTypeAncestors(ne)
            if (ancs.isEmpty()) continue
            if (enclFqn != null && isModFieldShadowed(enclFqn, name, hierarchy)) continue
            val mcAnc = ancs.firstOrNull { anc ->
                val bin = sourceIndex.resolveBinaryName(anc) ?: return@firstOrNull false
                sourceIndex.findField(bin, name) != null || mappings.hasForgeReverseFieldRename(bin, name)
            } ?: continue
            val mcBin = sourceIndex.resolveBinaryName(mcAnc) ?: continue
            val mappedField = mappings.mapField(mcBin, name, sourceIndex, targetIndex)
            if (mappedField != null && mappedField != name) {
                unqualifiedFieldEdits += Triple(ne, mappedField, mcBin)
            }
        }

        // 4. SDK-verified reverse method renames (qualified, this., super., unqualified) + refusals
        fun sdkMethodOwner(owner: String, name: String, arity: Int? = null): String? =
            (listOf(owner) + ancestorsOf(owner)).firstNotNullOfOrNull { candidate ->
                val bin = sourceIndex.resolveBinaryName(candidate) ?: return@firstNotNullOfOrNull null
                if (!bin.startsWith("net.minecraft.") && !bin.startsWith("net.minecraftforge.") &&
                    !bin.startsWith("com.mojang.")) return@firstNotNullOfOrNull null
                bin.takeIf {
                    sourceIndex.findMethodsByName(bin, name).any {
                        arity == null || it.arity == arity || (it.isVarArgs && arity >= it.arity - 1)
                    }
                }
            }
        val unresolvedCalls = mutableListOf<Pair<MethodCallExpr, String>>()
        val methodEdits = mutableListOf<Triple<MethodCallExpr, String, String>>()
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val line = mc.begin.map { it.line }.orElse(1)
            val scopeExpr = mc.scope.orElse(null)
            val methodName = mc.nameAsString
            val arity = mc.arguments.size

            val ownerCandidates: List<String> = if (scopeExpr != null) {
                val resolved = resolveOwnerType(scopeExpr, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, ::enclosingTypeAncestors)
                if (resolved != null) listOf(resolved) else emptyList()
            } else {
                val (enclFqn, ancs) = enclosingTypeAncestors(mc)
                if (enclFqn != null && isModMethodShadowed(enclFqn, methodName, arity, hierarchy, sourceIndex)) {
                    emptyList()
                } else {
                    ancs.filter { sourceIndex.resolveBinaryName(it) != null }
                }
            }
            if (ownerCandidates.isEmpty()) continue

            val primaryOwner = ownerCandidates.first()
            val primaryBin = sourceIndex.resolveBinaryName(primaryOwner) ?: primaryOwner

            // Explicit refusal for 1.17/1.18 variable/negative world height API
            if (methodName in MIN_BUILD_HEIGHT_METHODS && (primaryBin == "net.minecraft.world.level.LevelHeightAccessor" || sourceIndex.isSubtype(primaryBin, "net.minecraft.world.level.LevelHeightAccessor"))) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] 1.17/1.18 variable world height method '$primaryBin#$methodName' has no equivalent in 1.16.5 (fixed y in [0, 256))"
                continue
            }

            val argHints = mc.arguments.map { arg ->
                resolveArgTypeHint(arg, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, ::enclosingTypeAncestors)
            }

            // Explicit refusal for known ambiguous method reverse mappings
            val subtypeCheck: (String, String) -> Boolean = { sub, sup -> sup in collectAncestors(sub, hierarchy.directParents, sourceIndex) }
            val matchingExcl = sourceIndex.findMethodByArity(primaryBin, methodName, arity)
                .filter { m -> mappings.descriptorMatchesHints(m.desc, argHints, sourceIndex, subtypeCheck) }
                .firstNotNullOfOrNull { m -> mappings.methodExclusion(m.owner, m.name, m.desc) }
            if (matchingExcl != null) {
                errors += "$rel:$line: [AMBIGUOUS_TARGET] ambiguous reverse method mapping for '$primaryBin#$methodName' (${matchingExcl.candidates})"
                continue
            }

            // Equal arity does not prove that the last argument is a direct array.
            val method = sourceIndex.declaredMethods(primaryBin).singleOrNull { it.name == methodName }
            val single = method?.let { mappings.singleObjectVararg(it, argHints, sourceIndex, subtypeCheck) }
            val needsExpansionProof = single == ObjectVararg.EXPANDED || single == ObjectVararg.UNKNOWN
            val mappedMethod = if (method != null && method.isVarArgs && method.isPublic && method.isStatic &&
                (arity != method.arity || needsExpansionProof) && arity >= method.arity - 1 && scopeExpr is NameExpr &&
                simpleToOldFqn[scopeExpr.nameAsString] == primaryBin &&
                sourceIndex.findMethodsByName(primaryBin, methodName).size == 1
            ) {
                val target = mappings.mapClassName(primaryBin, targetIndex)
                val candidate = mappings.mapMethodByArity(primaryBin, methodName, method.arity, sourceIndex, targetIndex)
                val dst = if (candidate != null && target != null) {
                    targetIndex.findMethodsByName(target, candidate).singleOrNull()
                } else null
                if (candidate != null &&
                    (dst == null || !dst.isVarArgs || !dst.isPublic || !dst.isStatic || dst.desc != method.desc)
                ) {
                    errors += "$rel:$line: [AMBIGUOUS_TARGET] unverified varargs signature for $primaryBin#$methodName"
                    continue
                }
                candidate
            } else {
                mapMethodAcrossHierarchy(primaryOwner, methodName, arity, argHints, hierarchy, sourceIndex, targetIndex)
            }
            if (mappedMethod == null) {
                sdkMethodOwner(primaryOwner, methodName, arity)?.let { owner ->
                    unresolvedCalls += mc to "$owner#$methodName"
                }
            } else if (mappedMethod != methodName) {
                methodEdits += Triple(mc, mappedMethod, primaryOwner)
            }
        }

        // 4b. Method override declarations (MethodDeclaration inside MC/Forge subclasses)
        val overrideEdits = mutableListOf<Triple<MethodDeclaration, String, String>>()
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            if (md.isStatic || md.isPrivate) continue
            // A semantic rule can explicitly convert an override into an ordinary project method.
            if (!overrides(md) && originalOverrides.any { it === md }) continue
            val methodName = md.nameAsString
            val arity = md.parameters.size
            val (_, ancs) = enclosingTypeAncestors(md)
            val mcAnc = ancs.firstOrNull { anc ->
                val bin = sourceIndex.resolveBinaryName(anc) ?: return@firstOrNull false
                sourceIndex.findMethodByArity(bin, methodName, arity).any { !it.isStatic }
            } ?: continue
            val mcBin = sourceIndex.resolveBinaryName(mcAnc) ?: continue
            val line = md.begin.map { it.line }.orElse(1)
            val matchingExcl = sourceIndex.findMethodByArity(mcBin, methodName, arity)
                .firstNotNullOfOrNull { m -> mappings.methodExclusion(m.owner, m.name, m.desc) }
            if (matchingExcl != null) {
                errors += "$rel:$line: [AMBIGUOUS_TARGET] ambiguous reverse override mapping for '$mcBin#$methodName' (${matchingExcl.candidates})"
                continue
            }
            val paramHints = md.parameters.map { it.typeAsString.substringBefore('<').substringAfterLast('.') }
            val mappedMethod = mappings.mapMethodByArity(mcBin, methodName, arity, sourceIndex, targetIndex, paramHints)
            if (mappedMethod == null && sdkMethodOwner(mcBin, methodName, arity) != null) {
                refusals += RuleRefusal(RULE_OVERRIDE_RENAME, rel, line,
                    "[MISSING_TARGET_SDK] Unverified override descriptor for $mcBin#$methodName")
            } else if (mappedMethod != null && mappedMethod != methodName) {
                overrideEdits += Triple(md, mappedMethod, mcBin)
            }
        }

        // 4c. Method references (MethodReferenceExpr e.g. BlockPos::below -> BlockPos::down)
        val methodRefEdits = mutableListOf<Triple<MethodReferenceExpr, String, String>>()
        for (mr in cu.findAll(MethodReferenceExpr::class.java)) {
            val ident = mr.identifier
            if (ident == "new") continue
            val owner1182 = when (val scope = mr.scope) {
                is TypeExpr -> resolveTypeFqn(scope.type as? ClassOrInterfaceType, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)
                else -> resolveOwnerType(scope, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, ::enclosingTypeAncestors)
            } ?: continue
            if (ident in Forge1182SemanticRewriters.checkResultComponents &&
                sourceIndex.resolveBinaryName(owner1182) == Forge1182SemanticRewriters.CHECK_RESULT
            ) {
                val line = mr.begin.map { it.line }.orElse(1)
                refusals += RuleRefusal(Forge1182SemanticRewriters.RULE_CHECK_RESULT, rel, line,
                    "[NON_LOSSLESS_FEATURE] Forge CheckResult::$ident cannot reference a field")
                continue
            }
            val mappedMethod = mapMethodAnyArityAcrossHierarchy(owner1182, ident, hierarchy, sourceIndex, targetIndex)
            if (mappedMethod == null && sdkMethodOwner(owner1182, ident) != null) {
                refusals += RuleRefusal(RULE_METHOD_REF_RENAME, rel, mr.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Unverified method reference descriptor for $owner1182::$ident")
            } else if (mappedMethod != null && mappedMethod != ident) {
                methodRefEdits += Triple(mr, mappedMethod, owner1182)
            }
        }

        // 4d. Plan post-resolution expression rewrites (Entity/Player getters -> fields, isOutsideBuildHeight -> World.isOutsideBuildHeight)
        val postExprEdits = Forge1182SemanticRewriters.planPostResolveExprRewrites(
            cu = cu,
            rel = rel,
            sourceIndex = sourceIndex,
            targetIndex = targetIndex,
            ancestorsOf = ::ancestorsOf,
            typeFqn = { unit, cls -> typeFqn(unit, cls) },
            resolveOwner = { expr -> resolveOwnerType(expr, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, ::enclosingTypeAncestors) },
            neededImports = neededImports,
            errors = errors,
            refusals = refusals,
        )

        for ((call, member) in unresolvedCalls) {
            if (postExprEdits.none { it.call === call }) {
                refusals += RuleRefusal(RULE_METHOD_RENAME, rel, call.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Unverified call descriptor for $member")
            }
        }

        // 4f. Plan scoped inner-class ObjectCreationExpr renames (e.g. outerExpr.new WorldListEntry(...) -> outerExpr.new Entry(...))
        val scopedInnerCtorEdits = mutableListOf<Triple<ObjectCreationExpr, String, String>>()
        for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
            val scopeExpr = oce.scope.orElse(null) ?: continue
            if (oce.type.scope.isPresent) continue
            val outer1182 = resolveOwnerType(scopeExpr, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, ::enclosingTypeAncestors) ?: continue
            val innerSimple = oce.type.nameAsString
            val nestedFqn = "$outer1182\$$innerSimple"
            val mappedNested = mappings.mapClassName(nestedFqn, targetIndex, dotInner = false) ?: continue
            val mappedInnerSimple = mappedNested.substringAfterLast('$')
            if (mappedInnerSimple != innerSimple) {
                scopedInnerCtorEdits += Triple(oce, mappedInnerSimple, nestedFqn)
            }
        }

        // 5. Java 10 `var` local variable & enhanced-for type inference (resolved against intact 1.18.2 AST)
        val forEachVarEdits = Forge1182Java8Downleveler.planForEachVarEdits(cu, rel, mappings, targetIndex, neededImports, errors)
        val varEdits = mutableListOf<Pair<VariableDeclarationExpr, String>>()
        for (vde in cu.findAll(VariableDeclarationExpr::class.java)) {
            if (vde.elementType !is VarType) continue
            if (vde.parentNode.orElse(null) is ForEachStmt) continue
            val line = vde.begin.map { it.line }.orElse(1)
            val init = vde.variables.singleOrNull()?.initializer?.orElse(null)
            if (init == null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 10 'var' declaration without single initializer cannot be backported to Java 8"
                continue
            }
            val resolvedType = runCatching { init.calculateResolvedType() }.getOrNull()
            if (resolvedType == null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 10 'var' type for '${vde.variables.firstOrNull()?.nameAsString}' could not be unambiguously resolved for Java 8"
                continue
            }
            val mappedDesc = Forge1182Java8Downleveler.formatResolvedTypeFor1165(resolvedType, mappings, targetIndex, neededImports)
            if (mappedDesc == null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 10 'var' type for '${vde.variables.firstOrNull()?.nameAsString}' resolved to non-denotable Java 8 type"
                continue
            }
            varEdits += vde to mappedDesc
        }

        // 6. Apply planned field, method, override, method-ref, `var`, and deterministic Java 15 text block edits
        for ((fa, mappedInner, nestedCandidate) in nestedClassFieldEdits) {
            val line = fa.begin.map { it.line }.orElse(1)
            val oldName = fa.nameAsString
            fa.setName(mappedInner)
            changes += Change(rel, line, "Reverse-map nested class qualifier $nestedCandidate -> $mappedInner", oldName, mappedInner, Confidence.HIGH, RULE_CLASS_RENAME)
        }
        for ((fa, mappedField, owner1182) in fieldEdits) {
            val line = fa.begin.map { it.line }.orElse(1)
            val oldName = fa.nameAsString
            fa.setName(mappedField)
            changes += Change(rel, line, "Reverse-map field $owner1182#$oldName -> $mappedField", oldName, mappedField, Confidence.HIGH, RULE_FIELD_RENAME)
        }
        for ((ne, mappedField, owner1182) in unqualifiedFieldEdits) {
            val line = ne.begin.map { it.line }.orElse(1)
            val oldName = ne.nameAsString
            ne.setName(mappedField)
            changes += Change(rel, line, "Reverse-map inherited field $owner1182#$oldName -> $mappedField", oldName, mappedField, Confidence.HIGH, RULE_FIELD_RENAME)
        }
        val renamedMethodCallNodes = methodEdits.mapTo(HashSet()) { it.first }
        for ((mc, mappedMethod, owner1182) in methodEdits) {
            val line = mc.begin.map { it.line }.orElse(1)
            val oldName = mc.nameAsString
            val arity = mc.arguments.size
            mc.setName(mappedMethod)
            changes += Change(rel, line, "Reverse-map method $owner1182#$oldName/$arity -> $mappedMethod", oldName, mappedMethod, Confidence.HIGH, RULE_METHOD_RENAME)
        }
        for ((md, mappedMethod, owner1182) in overrideEdits) {
            val line = md.begin.map { it.line }.orElse(1)
            val oldName = md.nameAsString
            val arity = md.parameters.size
            // Guard against accidental self-recursion when renaming an @Override (e.g. Container#getItem -> IInventory#getStackInSlot)
            // collides with an inherited superclass method (e.g. ItemStackHandler#getStackInSlot) called inside the method body.
            val collidingInheritedCalls = md.body.orElse(null)?.findAll(MethodCallExpr::class.java).orEmpty().filter { inner ->
                inner !in renamedMethodCallNodes &&
                    inner.nameAsString == mappedMethod &&
                    inner.arguments.size == arity &&
                    (inner.scope.isEmpty || inner.scope.get() is ThisExpr) &&
                    inner.findAncestor(MethodDeclaration::class.java).orElse(null) === md
            }
            if (collidingInheritedCalls.isNotEmpty()) {
                val enclCls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val enclFqn = enclCls?.let { typeFqn(cu, it) }
                val hasConcreteSuper = enclCls != null && enclCls.extendedTypes.isNonEmpty() && enclFqn != null && run {
                    // Walk concrete superclass chain (excluding interfaces) in project hierarchy + sourceIndex
                    var cur: String? = enclCls.extendedTypes.firstOrNull()?.let {
                        resolveTypeFqn(it, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)
                    }
                    val visited = HashSet<String>()
                    var found = false
                    while (cur != null) {
                        val curName = cur ?: break
                        if (!visited.add(curName)) break
                        if (hierarchy.declaredMethods[curName]?.contains(mappedMethod to arity) == true) {
                            found = true
                            break
                        }
                        val bin = sourceIndex.resolveBinaryName(curName)
                        if (bin != null) {
                            val info = sourceIndex.classes[bin]
                            if (info != null && !info.isInterface) {
                                if (sourceIndex.findMethodByArity(bin, mappedMethod, arity).any { m ->
                                        val ownerCls = sourceIndex.classes[m.owner]
                                        ownerCls != null && !ownerCls.isInterface
                                    }
                                ) {
                                    found = true
                                    break
                                }
                            }
                            cur = info?.superName
                        } else {
                            cur = hierarchy.directParents[curName]?.firstOrNull { parent ->
                                val pBin = sourceIndex.resolveBinaryName(parent)
                                pBin == null || sourceIndex.classes[pBin]?.isInterface != true
                            }
                        }
                    }
                    found
                }
                if (hasConcreteSuper) {
                    for (inner in collidingInheritedCalls) {
                        val callLine = inner.begin.map { it.line }.orElse(line)
                        inner.setScope(SuperExpr())
                        changes += Change(
                            rel,
                            callLine,
                            "Qualify inherited call $mappedMethod/$arity with super.$mappedMethod to avoid self-recursion after renaming $oldName -> $mappedMethod",
                            "$mappedMethod(...)",
                            "super.$mappedMethod(...)",
                            Confidence.HIGH,
                            RULE_OVERRIDE_RENAME,
                        )
                    }
                } else {
                    errors += "$rel:$line: [SHADOWED_OWNER] renaming override '$oldName' -> '$mappedMethod' would collide with unqualified '$mappedMethod/$arity' call without a verified concrete superclass target"
                    continue
                }
            }
            md.setName(mappedMethod)
            // Widen override visibility to `public` when the 1.16.5 overridden target method is public (e.g. containerTick -> public tick)
            val targetOwner = mappings.mapClassName(owner1182, targetIndex, dotInner = false) ?: owner1182.takeIf { targetIndex.has(it) }
            if (targetOwner != null && !md.isPublic && !md.isPrivate) {
                val tgtMethods = targetIndex.findMethodByArity(targetOwner, mappedMethod, arity)
                if (tgtMethods.isNotEmpty() && tgtMethods.all { it.isPublic }) {
                    md.setProtected(false)
                    md.setPublic(true)
                }
            }
            changes += Change(rel, line, "Reverse-map method override $owner1182#$oldName -> $mappedMethod", oldName, mappedMethod, Confidence.HIGH, RULE_OVERRIDE_RENAME)
        }
        for ((mr, mappedMethod, owner1182) in methodRefEdits) {
            val line = mr.begin.map { it.line }.orElse(1)
            val oldName = mr.identifier
            mr.setIdentifier(mappedMethod)
            changes += Change(rel, line, "Reverse-map method reference $owner1182::$oldName -> $mappedMethod", oldName, mappedMethod, Confidence.HIGH, RULE_METHOD_REF_RENAME)
        }
        // Apply post-resolution expression rewrites (reverse document order so inner nodes mutate before outer nodes)
        for (edit in postExprEdits.asReversed()) {
            val line = edit.call.begin.map { it.line }.orElse(1)
            if (edit.call.findCompilationUnit().isPresent) {
                edit.call.replace(edit.buildReplacement())
                changes += Change(rel, line, edit.description, edit.before, edit.after, Confidence.HIGH, edit.ruleId)
            }
        }
        // Apply paired-SDK Mixin rewrites (@Accessor, @Shadow, @Inject, @Invoker, @At)
        for (edit in mixinEdits) {
            edit.applyAction()
            changes += Change(rel, edit.line, edit.description, edit.before, edit.after, Confidence.HIGH, edit.ruleId)
        }
        // Apply scoped inner-class ObjectCreationExpr renames
        for ((oce, mappedInner, nestedFqn) in scopedInnerCtorEdits) {
            val line = oce.begin.map { it.line }.orElse(1)
            val oldInner = oce.type.nameAsString
            oce.type.setName(mappedInner)
            changes += Change(rel, line, "Reverse-map scoped inner constructor $nestedFqn -> $mappedInner", oldInner, mappedInner, Confidence.HIGH, RULE_CLASS_RENAME)
        }
        for ((vde, mappedDesc) in forEachVarEdits) {
            val line = vde.begin.map { it.line }.orElse(1)
            vde.variables.forEach { it.setType(mappedDesc) }
            changes += Change(rel, line, "Downlevel Java 10 enhanced-for 'var' to explicit Java 8 type '$mappedDesc'", "var", mappedDesc, Confidence.HIGH, Forge1182Java8Downleveler.RULE_FOREACH_VAR)
        }
        for ((vde, mappedDesc) in varEdits) {
            val line = vde.begin.map { it.line }.orElse(1)
            vde.variables.forEach { it.setType(mappedDesc) }
            changes += Change(rel, line, "Downlevel Java 10 'var' to explicit Java 8 type '$mappedDesc'", "var", mappedDesc, Confidence.MEDIUM, RULE_JAVA17_VAR)
        }
        for (tb in cu.findAll(TextBlockLiteralExpr::class.java)) {
            val line = tb.begin.map { it.line }.orElse(1)
            val unescaped = tb.stripIndent()
            val literal = StringLiteralExpr()
            literal.setString(unescaped)
            tb.replace(literal)
            changes += Change(rel, line, "Downlevel Java 15 text block to Java 8 string literal", "\"\"\"...\"\"\"", "\"...\"", Confidence.HIGH, RULE_JAVA17_TEXT_BLOCK)
        }

        // 6b. Downlevel provably-lossless Java 14-16 syntax (records, pattern instanceof, switches) BEFORE import/type rewrites
        Forge1182Java8Downleveler.downlevelJava17Syntax(cu, rel, neededImports, changes, errors)

        // 7. Inspect and rewrite imports (refuse unsupported/ambiguous 1.18.2 classes)
        val seenImportsAfter = HashSet<String>()
        for (imp in cu.imports.toList()) {
            val fqn = imp.nameAsString
            val line = imp.begin.map { it.line }.orElse(1)

            if (imp.isAsterisk) {
                if (!imp.isStatic) {
                    val mappedPkg = mappings.mapWildcardPackage(fqn)
                    if (mappedPkg != null && mappedPkg != fqn) {
                        imp.setName(mappedPkg)
                        changes += Change(rel, line, "Reverse-map wildcard package import $fqn.* -> $mappedPkg.*", "$fqn.*", "$mappedPkg.*", Confidence.HIGH, RULE_WILDCARD_IMPORT)
                    } else if (mappedPkg == null &&
                        (fqn.startsWith("net.minecraft.") || fqn.startsWith("net.minecraftforge.") || fqn.startsWith("com.mojang.")) &&
                        !targetIndex.hasPackage(fqn)
                    ) {
                        // Dead 1.18.2-only package whose used types were expanded to explicit 1.16.5 imports
                        imp.remove()
                        changes += Change(rel, line, "Remove dead 1.18.2-only wildcard package import $fqn.*", "$fqn.*", "", Confidence.HIGH, RULE_WILDCARD_IMPORT)
                    }
                }
                continue
            }

            // Drop 1.18.2-only imports replaced by semantic rewriters when no longer referenced
            if (!imp.isStatic && fqn in Forge1182SemanticRewriters.REMOVED_SEMANTIC_IMPORTS) {
                val impSimple = fqn.substringAfterLast('.')
                val stillReferenced = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == impSimple } ||
                    cu.findAll(NameExpr::class.java).any { it.nameAsString == impSimple }
                if (!stillReferenced) {
                    imp.remove()
                    continue
                }
            }

            // SLF4J / LogUtils -> Log4j2 import rewrite
            if (!imp.isStatic) {
                val mappedLog = Forge1182SemanticRewriters.rewriteLoggingImport(fqn)
                if (mappedLog != null) {
                    if (!seenImportsAfter.add(mappedLog)) {
                        imp.remove()
                    } else {
                        imp.setName(mappedLog)
                    }
                    changes += Change(rel, line, "Backport logging import $fqn -> $mappedLog", fqn, mappedLog, Confidence.HIGH, Forge1182SemanticRewriters.RULE_LOGGING)
                    continue
                }
            }

            // Check 1.17/1.18-only unsupported feature
            val unsupportedReason = mappings.unsupportedFeatureReason(fqn)
            if (unsupportedReason != null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported 1.17/1.18 API '$fqn': $unsupportedReason"
                continue
            }
            // Check explicit ambiguous/semantic exclusion ledger
            val classExcl = mappings.classExclusion(fqn)
            if (classExcl != null) {
                errors += "$rel:$line: [AMBIGUOUS_TARGET] ambiguous or semantic-only reverse mapping for '$fqn' (${classExcl.kind}: ${classExcl.reason}; candidates: ${classExcl.candidates})"
                continue
            }
            // Check static import of member
            if (imp.isStatic) {
                val owner = fqn.substringBeforeLast('.', "")
                val member = fqn.substringAfterLast('.')
                if (owner == "net.minecraft.core.particles.ParticleTypes" &&
                    member in Forge1182ToForge1165Mappings.UNSUPPORTED_117_118_PARTICLE_TYPES
                ) {
                    errors += "$rel:$line: [MISSING_TARGET_SDK] 1.17/1.18 ParticleTypes.$member does not exist in Minecraft 1.16.5"
                    continue
                }
                val ownerUnsupported = mappings.unsupportedFeatureReason(owner)
                if (ownerUnsupported != null) {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported 1.17/1.18 static import from '$owner': $ownerUnsupported"
                    continue
                }
                val mappedOwner = mappings.mapClassName(owner, targetIndex, dotInner = true)
                val mappedField = mappings.mapField(owner, member, sourceIndex, targetIndex)
                if (mappedOwner != null) {
                    val newMember = mappedField ?: member
                    val newFqn = "$mappedOwner.$newMember"
                    if (newFqn != fqn) {
                        imp.setName(newFqn)
                        changes += Change(rel, line, "Reverse-map static import $fqn -> $newFqn", fqn, newFqn, Confidence.HIGH, RULE_CLASS_RENAME)
                    }
                }
                continue
            }

            // Regular class import
            val oldSimple = fqn.substringAfterLast('.')
            val mapped = mappings.mapClassName(fqn, targetIndex, dotInner = true)
            if (mapped != null && mapped != fqn) {
                if (!seenImportsAfter.add(mapped)) {
                    imp.remove()
                } else {
                    imp.setName(mapped)
                }
                simpleToNewFqn[oldSimple] = mapped
                changes += Change(rel, line, "Reverse-map class import $fqn -> $mapped", fqn, mapped, Confidence.HIGH, RULE_CLASS_RENAME)
            } else {
                seenImportsAfter.add(fqn)
            }
        }

        // Add any newly required 1.16.5 imports emitted by semantic rewriters / var downleveling
        val existingSimpleImports = cu.imports.filterNot { it.isAsterisk || it.isStatic }.mapTo(HashSet()) { it.nameAsString.substringAfterLast('.') }
        for (req in neededImports) {
            val reqSimple = req.substringAfterLast('.')
            if (req !in seenImportsAfter && reqSimple !in existingSimpleImports) {
                cu.addImport(req)
                seenImportsAfter += req
                existingSimpleImports += reqSimple
            }
        }

        // 8. Rewrite simple, nested, & qualified type references matching renamed explicit or wildcard imports (never touching unrelated types)
        val targetWildcardPkgs = cu.imports.filter { it.isAsterisk && !it.isStatic }.mapTo(HashSet()) { it.nameAsString }
        for (cit in cu.findAll(ClassOrInterfaceType::class.java)) {
            val simple = cit.nameAsString
            val scopeStr = cit.scope.map { it.toString() }.orElse(null)
            val line = cit.begin.map { it.line }.orElse(1)

            // Handle nested type with imported outer scope (explicit or wildcard; arbitrary depth: Outer.Inner or Outer.Mid.Inner)
            val leadingScope = scopeStr?.substringBefore('.')
            val outerFqn1182 = if (scopeStr != null && leadingScope != null) {
                simpleToOldFqn[leadingScope] ?: resolveWildcardSimple(leadingScope, wildcardPackages, sourceIndex, mappings)
            } else {
                null
            }
            if (scopeStr != null && outerFqn1182 != null) {
                val midSegments = if ('.' in scopeStr) scopeStr.substringAfter('.').replace('.', '$') else null
                val nestedFqn = if (midSegments != null) "$outerFqn1182\$$midSegments\$$simple" else "$outerFqn1182\$$simple"
                val nestedUnsupported = mappings.unsupportedFeatureReason(nestedFqn)
                if (nestedUnsupported != null) {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported 1.17/1.18 API '$nestedFqn': $nestedUnsupported"
                    continue
                }
                val nestedExcl = mappings.classExclusion(nestedFqn)
                if (nestedExcl != null) {
                    errors += "$rel:$line: [AMBIGUOUS_TARGET] ambiguous reverse mapping for '$nestedFqn' (${nestedExcl.reason})"
                    continue
                }
                val mappedNested = mappings.mapClassName(nestedFqn, targetIndex, dotInner = false)
                if (mappedNested != null) {
                    val parent1182 = if (midSegments != null) "$outerFqn1182\$$midSegments" else outerFqn1182
                    val mappedParent = mappings.mapClassName(parent1182, targetIndex, dotInner = false) ?: parent1182
                    val nestedTargetParent = if ('$' in mappedNested) mappedNested.substringBeforeLast('$') else null
                    if (nestedTargetParent != null && nestedTargetParent != mappedParent) {
                        val dotted = mappedNested.replace('$', '.')
                        cit.setScope(null)
                        cit.setName(dotted)
                        changes += Change(rel, line, "Reverse-map reparented nested type $scopeStr.$simple -> $dotted", "$scopeStr.$simple", dotted, Confidence.HIGH, RULE_CLASS_RENAME)
                    } else {
                        val mappedInnerSimple = mappedNested.substringAfterLast('$')
                        if (mappedInnerSimple != simple) {
                            cit.setName(mappedInnerSimple)
                            changes += Change(rel, line, "Reverse-map nested type $scopeStr.$simple -> $mappedInnerSimple", simple, mappedInnerSimple, Confidence.HIGH, RULE_CLASS_RENAME)
                        }
                    }
                }
                continue
            }

            // Unqualified nested types inherited from an SDK superclass (e.g. Button.OnPress)
            // are not imports. Qualify the destination to avoid collisions with local names.
            if (scopeStr == null && simple !in simpleToOldFqn && simple !in sourceSimpleNames) {
                val (enclosing, lineage) = enclosingTypeAncestors(cit)
                val candidates = lineage.map { "$it\$$simple" }.filter { sourceIndex.has(it) }.distinct()
                if (enclosing != null && candidates.isNotEmpty() &&
                    lineage.none { "$it\$$simple" in hierarchy.sourceClassFqns } &&
                    cu.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).none { it.nameAsString == simple }
                ) {
                    val source = candidates.singleOrNull()
                    val renamed = source?.let { mappings.mapClassName(it, dotInner = false) }
                    if (source != null && renamed != null && renamed.substringAfterLast('$') != simple) {
                        val dest = targetIndex.classes[renamed]
                        if (sourceIndex.classes[source]?.isPublic != true || dest == null || !dest.isPublic ||
                            dest.outer != null || sourceIndex.classes[source]?.outer != null ||
                            mappings.mapClassName(source.substringBeforeLast('$'), targetIndex) != renamed.substringBeforeLast('$')
                        ) {
                            errors += "$rel:$line: [MISSING_TARGET_SDK] unverified inherited nested type $source -> $renamed"
                            continue
                        }
                        val dotted = renamed.replace('$', '.')
                        cit.setScope(com.github.javaparser.StaticJavaParser.parseClassOrInterfaceType(dotted.substringBeforeLast('.')))
                        cit.setName(dotted.substringAfterLast('.'))
                        changes += Change(rel, line, "Reverse-map inherited nested type $source", simple, dotted,
                            Confidence.HIGH, RULE_CLASS_RENAME)
                        continue
                    }
                }
            }
            val fromWildcard = scopeStr == null && simple !in simpleToOldFqn
            val fullName = when {
                scopeStr != null -> "$scopeStr.$simple"
                simple in simpleToOldFqn -> simpleToOldFqn.getValue(simple)
                else -> resolveWildcardSimple(simple, wildcardPackages, sourceIndex, mappings) ?: continue
            }
            val citUnsupported = mappings.unsupportedFeatureReason(fullName)
            if (citUnsupported != null) {
                if (scopeStr != null || fromWildcard) errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported 1.17/1.18 API '$fullName': $citUnsupported"
                continue
            }
            val citExcl = mappings.classExclusion(fullName)
            if (citExcl != null) {
                if (scopeStr != null || fromWildcard) errors += "$rel:$line: [AMBIGUOUS_TARGET] ambiguous reverse mapping for '$fullName' (${citExcl.reason})"
                continue
            }

            val mapped = mappings.mapClassName(fullName, targetIndex, dotInner = true) ?: continue
            if (mapped != fullName) {
                val mappedSimple = mapped.substringAfterLast('.')
                val mappedPkg = mapped.substringBeforeLast('.', "")
                if (scopeStr != null) {
                    cit.setScope(null)
                    cit.setName(mapped)
                    changes += Change(rel, line, "Reverse-map qualified type $fullName -> $mapped", fullName, mapped, Confidence.HIGH, RULE_CLASS_RENAME)
                } else {
                    if (fromWildcard && mappedPkg.isNotEmpty() && mappedPkg !in targetWildcardPkgs && mapped !in seenImportsAfter && mappedSimple !in existingSimpleImports) {
                        cu.addImport(mapped)
                        seenImportsAfter += mapped
                        existingSimpleImports += mappedSimple
                    }
                    if (mappedSimple != simple) {
                        cit.setName(mappedSimple)
                        changes += Change(rel, line, "Reverse-map type reference $simple -> $mappedSimple", simple, mappedSimple, Confidence.HIGH, RULE_CLASS_RENAME)
                    }
                }
            }
        }

        // 9. Rewrite static qualifier references (e.g. Blocks.STONE, Level.OVERWORLD) when imported explicitly or via wildcard
        for (ne in cu.findAll(NameExpr::class.java)) {
            val oldSimple = ne.nameAsString
            val fromWildcard = oldSimple !in simpleToOldFqn
            val newFqn = (
                if (!fromWildcard) {
                    simpleToNewFqn[oldSimple]
                } else if (wildcardPackages.isNotEmpty() && !isLocallyShadowed(ne, oldSimple)) {
                    resolveWildcardSimple(oldSimple, wildcardPackages, sourceIndex, mappings)?.let { full ->
                        mappings.mapClassName(full, targetIndex, dotInner = true)
                    }
                } else {
                    null
                }
                ) ?: continue
            val newSimple = newFqn.substringAfterLast('.')
            val newPkg = newFqn.substringBeforeLast('.', "")
            if (fromWildcard && newPkg.isNotEmpty() && newPkg !in targetWildcardPkgs && newFqn !in seenImportsAfter && newSimple !in existingSimpleImports) {
                cu.addImport(newFqn)
                seenImportsAfter += newFqn
                existingSimpleImports += newSimple
            }
            if (newSimple != oldSimple) {
                val line = ne.begin.map { it.line }.orElse(1)
                ne.setName(newSimple)
                changes += Change(rel, line, "Reverse-map type qualifier $oldSimple -> $newSimple", oldSimple, newSimple, Confidence.HIGH, RULE_CLASS_RENAME)
            }
        }

        // 10. Inject 1.16.5 ITickableTileEntity#tick() onto target BlockEntity subclasses after all renames complete
        Forge1182BlockEntityTickerBackport.applyBlockEntityTicks(
            cu = cu,
            rel = rel,
            plan = tickerPlan,
            typeFqn = { unit, cls -> typeFqn(unit, cls) },
            changes = changes,
        )
        return usedOverlayBridge
    }

    private fun buildSimpleImportMap(cu: CompilationUnit): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        for (imp in cu.imports) {
            if (imp.isAsterisk || imp.isStatic) continue
            val fqn = imp.nameAsString
            map[fqn.substringAfterLast('.')] = fqn
        }
        return map
    }

    private fun buildWildcardPackageList(cu: CompilationUnit): List<String> =
        cu.imports.filter { it.isAsterisk && !it.isStatic }.map { it.nameAsString }

    private fun resolveWildcardSimple(
        simple: String,
        wildcardPackages: List<String>,
        sourceIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
    ): String? {
        if (wildcardPackages.isEmpty() || simple.isEmpty() || !simple[0].isUpperCase()) return null
        for (wPkg in wildcardPackages) {
            val cand = "$wPkg.$simple"
            if (sourceIndex.has(cand) ||
                cand in mappings.allClassRenames ||
                mappings.unsupportedFeatureReason(cand) != null ||
                mappings.classExclusion(cand) != null
            ) {
                return cand
            }
        }
        return null
    }

    private fun typeFqn(cu: CompilationUnit, td: TypeDeclaration<*>): String {
        val parts = ArrayDeque<String>()
        var cur: Node? = td
        while (cur != null) {
            if (cur is TypeDeclaration<*>) parts.addFirst(cur.nameAsString)
            cur = cur.parentNode.orElse(null)
        }
        val nested = parts.joinToString("$")
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        return if (pkg.isEmpty()) nested else "$pkg.$nested"
    }

    private fun resolveTypeFqn(
        cit: ClassOrInterfaceType?,
        impMap: Map<String, String>,
        wildcardPackages: List<String>,
        pkg: String,
        sourceClassFqns: Set<String>,
        sourceIndex: Forge1182BackportSdkIndex,
    ): String? {
        if (cit == null) return null
        val simple = cit.nameAsString
        val scope = cit.scope.map { it.toString() }.orElse(null)
        if (scope == null) {
            // A lexical type variable owns the name even when its bound cannot be resolved.
            var cur: Node? = cit.parentNode.orElse(null)
            while (cur != null) {
                val typeParams = when (cur) {
                    is MethodDeclaration -> cur.typeParameters
                    is ConstructorDeclaration -> cur.typeParameters
                    is ClassOrInterfaceDeclaration -> cur.typeParameters
                    else -> null
                }
                val match = typeParams?.firstOrNull { it.nameAsString == simple }
                if (match != null) {
                    val bound = match.typeBound.firstOrNull()
                    return if (bound != null && bound !== cit) {
                        resolveTypeFqn(bound, impMap, wildcardPackages, pkg, sourceClassFqns, sourceIndex)
                    } else {
                        null
                    }
                }
                cur = cur.parentNode.orElse(null)
            }
        }
        val resolved = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull()
        if (resolved != null) return sourceIndex.resolveBinaryName(resolved) ?: resolved
        if (scope != null) {
            val lead = scope.substringBefore('.')
            val base = impMap[lead] ?: resolveWildcardSimple(lead, wildcardPackages, sourceIndex, sdkContext.mappings)
            val expanded = if (base != null) {
                if ('.' in scope) "$base\$${scope.substringAfter('.').replace('.', '$')}\$$simple" else "$base\$$simple"
            } else {
                "$scope\$$simple"
            }
            return sourceIndex.resolveBinaryName(expanded)
                ?: sdkContext.mappings.canonicalizeSourceEventOwner(expanded, sourceIndex)
                ?: sourceIndex.resolveBinaryName("$scope.$simple")
                ?: "$scope.$simple"
        }
        impMap[simple]?.let { return sourceIndex.resolveBinaryName(it) ?: it }
        resolveWildcardSimple(simple, wildcardPackages, sourceIndex, sdkContext.mappings)?.let {
            return sourceIndex.resolveBinaryName(it) ?: it
        }
        if (pkg.isNotEmpty() && "$pkg.$simple" in sourceClassFqns) return "$pkg.$simple"
        return null
    }

    private fun resolveOwnerType(
        expr: Expression,
        simpleToOldFqn: Map<String, String>,
        wildcardPackages: List<String>,
        pkg: String,
        hierarchy: ProjectHierarchy,
        sourceIndex: Forge1182BackportSdkIndex,
        enclosingTypeAncestors: (Node) -> Pair<String?, List<String>>,
    ): String? {
        if (expr is ThisExpr || expr is SuperExpr) {
            val (enclFqn, ancs) = enclosingTypeAncestors(expr)
            if (expr is SuperExpr) {
                return ancs.firstOrNull { it != enclFqn && sourceIndex.resolveBinaryName(it) != null }
                    ?: ancs.firstOrNull { it != enclFqn }
            }
            return enclFqn ?: ancs.firstOrNull()
        }
        val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
        if (resolved?.isTypeVariable == true) {
            val bound = runCatching {
                resolved.asTypeVariable().asTypeParameter().bounds.firstOrNull()?.type?.asReferenceType()?.qualifiedName
            }.getOrNull()
            if (bound != null) return sourceIndex.resolveBinaryName(bound) ?: bound
            val declaration = findDeclaredAstType(expr, expr) as? ClassOrInterfaceType ?: return null
            return resolveTypeFqn(declaration, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)
        }
        val resolvedQn = (resolved as? ResolvedReferenceType)?.qualifiedName
        if (resolvedQn != null && resolvedQn != "java.lang.Object" && resolvedQn != "java.lang.Comparable") {
            sourceIndex.resolveBinaryName(resolvedQn)?.let { return it }
            return resolvedQn
        }
        if (expr is ObjectCreationExpr) {
            resolveTypeFqn(expr.type, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)?.let { return it }
        }
        if (expr is NameExpr) {
            findDeclaredAstType(expr, expr)?.let { declType ->
                resolveTypeFqn(declType as? ClassOrInterfaceType, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)?.let { return it }
            }
            // Infer untyped lambda parameter type (Predicate.and, Arrays.stream(...).forEach, Map.forEach, Collection.forEach, Brigadier requires)
            inferLambdaParamType(expr, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors)?.let { return it }
            val mapped = simpleToOldFqn[expr.nameAsString]
            if (mapped != null) {
                return sourceIndex.resolveBinaryName(mapped) ?: mapped
            }
            resolveWildcardSimple(expr.nameAsString, wildcardPackages, sourceIndex, sdkContext.mappings)?.let {
                return sourceIndex.resolveBinaryName(it) ?: it
            }
            if (pkg.isNotEmpty() && "$pkg.${expr.nameAsString}" in hierarchy.sourceClassFqns) {
                return "$pkg.${expr.nameAsString}"
            }
            // Inherited SDK field in enclosing MC/Forge subclass (e.g. Screen#title, Screen#font)
            val (_, ancs) = enclosingTypeAncestors(expr)
            for (anc in ancs) {
                val ancBin = sourceIndex.resolveBinaryName(anc) ?: continue
                val f = sourceIndex.findField(ancBin, expr.nameAsString)
                if (f != null) {
                    descriptorObjectClass(f.desc)?.let { return sourceIndex.resolveBinaryName(it) ?: it }
                }
            }
        }
        if (expr is FieldAccessExpr) {
            val outer = resolveOwnerType(expr.scope, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors)
            if (outer != null) {
                val ancs = collectAncestors(outer, hierarchy.directParents, sourceIndex)
                for (anc in ancs) {
                    val ancBin = sourceIndex.resolveBinaryName(anc) ?: continue
                    val innerCand = "$ancBin\$${expr.nameAsString}"
                    sourceIndex.resolveBinaryName(innerCand)?.let { return it }
                }
                for (anc in ancs) {
                    val ancBin = sourceIndex.resolveBinaryName(anc) ?: continue
                    val field = sourceIndex.findField(ancBin, expr.nameAsString)
                    if (field != null) {
                        descriptorObjectClass(field.desc)?.let { return sourceIndex.resolveBinaryName(it) ?: it }
                    }
                }
            }
        }
        if (expr is MethodCallExpr) {
            val scope = expr.scope.orElse(null)
            if (scope != null) {
                val scopeOwner = resolveOwnerType(scope, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors)
                if (scopeOwner != null) {
                    val binOwner = sourceIndex.resolveBinaryName(scopeOwner) ?: scopeOwner
                    // StateHolder#getValue(Property<T>) -> infer T from DirectionProperty / BooleanProperty / IntegerProperty / generic Property<T>
                    if (expr.nameAsString == "getValue" && expr.arguments.size == 1 &&
                        (binOwner == "net.minecraft.world.level.block.state.StateHolder" ||
                            sourceIndex.isSubtype(binOwner, "net.minecraft.world.level.block.state.StateHolder"))
                    ) {
                        val propOwner = resolveOwnerType(expr.arguments[0], simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors)
                        when (propOwner) {
                            "net.minecraft.world.level.block.state.properties.DirectionProperty" -> return "net.minecraft.core.Direction"
                            "net.minecraft.world.level.block.state.properties.BooleanProperty" -> return "java.lang.Boolean"
                            "net.minecraft.world.level.block.state.properties.IntegerProperty" -> return "java.lang.Integer"
                        }
                    }
                    val matches = sourceIndex.findMethodByArity(binOwner, expr.nameAsString, expr.arguments.size)
                        .ifEmpty {
                            sdkContext.mappings.canonicalSourceMethodForTarget(binOwner, expr.nameAsString, expr.arguments.size, sourceIndex)
                                ?.let { canon -> sourceIndex.findMethodByArity(binOwner, canon, expr.arguments.size) }
                                .orEmpty()
                        }
                    val retTypes = matches.mapNotNull { descriptorObjectClass(it.returnType) }.distinct()
                    if (retTypes.size == 1) {
                        val rt = retTypes.single()
                        if (rt != "java.lang.Object") return sourceIndex.resolveBinaryName(rt) ?: rt
                        // A type witness proves the return type only if the SDK declares that relationship.
                        val witness = expr.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType
                        val signature = matches.singleOrNull()?.signature
                        if (witness != null && signature != null) {
                            val generic = javassist.bytecode.SignatureAttribute.toMethodSignature(signature)
                            val variable = generic.returnType as? javassist.bytecode.SignatureAttribute.TypeVariable
                            if (variable != null && variable.name == generic.typeParameters.singleOrNull()?.name) {
                                return resolveTypeFqn(witness, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)
                            }
                        }
                    }
                }
            }
        }
        return resolvedQn
    }

    private fun resolveArgTypeHint(
        arg: Expression,
        simpleToOldFqn: Map<String, String>,
        wildcardPackages: List<String>,
        pkg: String,
        hierarchy: ProjectHierarchy,
        sourceIndex: Forge1182BackportSdkIndex,
        enclosingTypeAncestors: (Node) -> Pair<String?, List<String>>,
    ): String? {
        return when (arg) {
            is NullLiteralExpr -> "<null>"
            is LambdaExpr -> "<lambda>"
            is IntegerLiteralExpr -> "int"
            is LongLiteralExpr -> "long"
            is DoubleLiteralExpr -> if (arg.value.endsWith("f", ignoreCase = true)) "float" else "double"
            is BooleanLiteralExpr -> "boolean"
            is CharLiteralExpr -> "char"
            is StringLiteralExpr -> "java.lang.String"
            is UnaryExpr -> resolveArgTypeHint(arg.expression, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors)
            is CastExpr -> when (val t = arg.type) {
                is PrimitiveType -> t.asString()
                is ArrayType -> {
                    var element: Type = t
                    var dimensions = 0
                    while (element is ArrayType) {
                        element = element.componentType
                        dimensions++
                    }
                    val base = when (element) {
                        is PrimitiveType -> element.asString()
                        is ClassOrInterfaceType -> resolveTypeFqn(element, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)
                        else -> null
                    }
                    base?.let { it + "[]".repeat(dimensions) }
                }
                is ClassOrInterfaceType -> resolveTypeFqn(t, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)
                else -> null
            }
            else -> {
                resolveOwnerType(arg, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors)?.let { return it }
                val rt = runCatching { arg.calculateResolvedType() }.getOrNull()
                when (rt) {
                    is ResolvedPrimitiveType -> rt.describe()
                    is ResolvedReferenceType -> sourceIndex.resolveBinaryName(rt.qualifiedName) ?: rt.qualifiedName
                    is ResolvedArrayType -> {
                        val comp = rt.componentType
                        val base = when (comp) {
                            is ResolvedPrimitiveType -> comp.describe()
                            is ResolvedReferenceType -> sourceIndex.resolveBinaryName(comp.qualifiedName) ?: comp.qualifiedName
                            else -> null
                        }
                        base?.let { "$it[]" }
                    }
                    else -> null
                }
            }
        }
    }

    private fun descriptorObjectClass(desc: String): String? {
        if (!desc.startsWith("L") || !desc.endsWith(";")) return null
        return desc.substring(1, desc.length - 1).replace('/', '.')
    }

    private fun inferLambdaParamType(
        ne: NameExpr,
        simpleToOldFqn: Map<String, String>,
        wildcardPackages: List<String>,
        pkg: String,
        hierarchy: ProjectHierarchy,
        sourceIndex: Forge1182BackportSdkIndex,
        enclosingTypeAncestors: (Node) -> Pair<String?, List<String>>,
    ): String? {
        val lambda = ne.findAncestor(LambdaExpr::class.java).orElse(null) ?: return null
        val paramIndex = lambda.parameters.indexOfFirst { it.nameAsString == ne.nameAsString }
        if (paramIndex < 0) return null
        val param = lambda.parameters[paramIndex]
        if (!param.type.isUnknownType) return null
        val parentCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val callScope = parentCall.scope.orElse(null) ?: return null
        val callName = parentCall.nameAsString

        // 0. Brigadier ArgumentBuilder<CommandSourceStack, ?>#requires(source -> source.hasPermission(n))
        if (paramIndex == 0 && callName == "requires") {
            val hasCss = simpleToOldFqn["CommandSourceStack"] == "net.minecraft.commands.CommandSourceStack" ||
                "net.minecraft.commands" in wildcardPackages
            val hasCommands = simpleToOldFqn["Commands"] == "net.minecraft.commands.Commands" ||
                "net.minecraft.commands" in wildcardPackages
            if ((hasCss || hasCommands) && sourceIndex.has("net.minecraft.commands.CommandSourceStack")) {
                val scopeStr = callScope.toString()
                val enclMethod = lambda.findAncestor(MethodDeclaration::class.java).orElse(null)
                val hasCmdDispatcherParam = enclMethod != null && enclMethod.parameters.any {
                    it.typeAsString.contains("CommandDispatcher") && it.typeAsString.contains("CommandSourceStack")
                }
                if (hasCmdDispatcherParam || scopeStr.startsWith("Commands.literal(") || scopeStr.startsWith("Commands.argument(")) {
                    return "net.minecraft.commands.CommandSourceStack"
                }
            }
        }

        // 0b. OverlayRegistry / ModPorterOverlayBridge overlay callback lambdas: (gui, poseStack, partialTick, width, height) -> ...
        if (callName in setOf("registerOverlayTop", "registerOverlayBottom", "registerOverlayAbove", "registerOverlayBelow") &&
            callScope.toString() in setOf("OverlayRegistry", "net.minecraftforge.client.gui.OverlayRegistry", Forge1182OverlayRegistryBackport.BRIDGE_SIMPLE_NAME)
        ) {
            if (paramIndex == 0) return "net.minecraftforge.client.gui.ForgeIngameGui"
            if (paramIndex == 1) return "com.mojang.blaze3d.vertex.PoseStack"
        }

        // 0c. ItemStack#hurtAndBreak(int amount, T entity, Consumer<T> onBroken) -> lambda param 0 inherits arg 1's LivingEntity subtype
        if (paramIndex == 0 && callName == "hurtAndBreak" && parentCall.arguments.size == 3 && parentCall.arguments[2] === lambda) {
            val stackOwner = resolveOwnerType(callScope, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors)
            if (stackOwner == "net.minecraft.world.item.ItemStack") {
                resolveOwnerType(parentCall.arguments[1], simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors)?.let { return it }
                return "net.minecraft.world.entity.LivingEntity"
            }
        }

        // 0d. EntityGetter#getEntitiesOfClass(Class<T>, AABB, Predicate<? super T>) -> lambda param 0 is T
        if (paramIndex == 0 && callName == "getEntitiesOfClass" && parentCall.arguments.size == 3 && parentCall.arguments[2] === lambda) {
            val clsExpr = parentCall.arguments[0] as? ClassExpr
            if (clsExpr != null) {
                resolveTypeFqn(clsExpr.type as? ClassOrInterfaceType, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)?.let { return it }
            }
        }

        // 1. Predicate<T>.and(t -> ...) / or(t -> ...) on an SDK field
        if (callName in setOf("and", "or") && callScope is FieldAccessExpr) {
            val fieldOwner = resolveOwnerType(callScope.scope, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors) ?: return null
            val binOwner = sourceIndex.resolveBinaryName(fieldOwner) ?: fieldOwner
            val sig = sourceIndex.findField(binOwner, callScope.nameAsString)?.signature ?: return null
            val m = Regex("""Ljava/util/function/Predicate<L([^;<>]+);>;""").find(sig)
            if (m != null) {
                val target = m.groupValues[1].replace('/', '.')
                return sourceIndex.resolveBinaryName(target) ?: target
            }
        }

        // 2. Stream operations: Arrays.stream(T.values()).forEach(x -> ...) / col.stream().forEach/map/filter(x -> ...)
        if (paramIndex == 0 && callName in setOf("forEach", "forEachOrdered", "map", "filter", "flatMap", "anyMatch", "allMatch", "noneMatch", "peek")) {
            if (callScope is MethodCallExpr && callScope.nameAsString == "stream") {
                val streamArg = callScope.arguments.singleOrNull()
                if (streamArg != null) {
                    // Arrays.stream(EnumType.values()) or Arrays.stream(arrVar)
                    if (streamArg is MethodCallExpr && streamArg.nameAsString == "values" && streamArg.arguments.isEmpty()) {
                        val enumScope = streamArg.scope.orElse(null)
                        if (enumScope != null) {
                            resolveOwnerType(enumScope, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex, enclosingTypeAncestors)?.let { return it }
                        }
                    }
                    val arrType = findDeclaredAstType(streamArg, ne)
                    if (arrType is ArrayType) {
                        resolveTypeFqn(arrType.componentType as? ClassOrInterfaceType, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)?.let { return it }
                    }
                } else {
                    val colScope = callScope.scope.orElse(null)
                    if (colScope != null) {
                        extractDeclaredTypeArg(colScope, ne, 0, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex)?.let { return it }
                    }
                }
            }
        }

        // 3. Map<K, V>.forEach((k, v) -> ...) and Iterable<T>.forEach(x -> ...)
        if (callName == "forEach") {
            extractDeclaredTypeArg(callScope, ne, paramIndex, simpleToOldFqn, wildcardPackages, pkg, hierarchy, sourceIndex)?.let { return it }
        }
        return null
    }

    private fun extractDeclaredTypeArg(
        expr: Expression,
        contextNode: Node,
        argIndex: Int,
        simpleToOldFqn: Map<String, String>,
        wildcardPackages: List<String>,
        pkg: String,
        hierarchy: ProjectHierarchy,
        sourceIndex: Forge1182BackportSdkIndex,
    ): String? {
        val declType = findDeclaredAstType(expr, contextNode) as? ClassOrInterfaceType ?: return null
        val typeArgs = declType.typeArguments.orElse(null) ?: return null
        if (argIndex !in 0 until typeArgs.size) return null
        val argType = typeArgs[argIndex] as? ClassOrInterfaceType ?: return null
        return resolveTypeFqn(argType, simpleToOldFqn, wildcardPackages, pkg, hierarchy.sourceClassFqns, sourceIndex)
    }

    private fun findDeclaredAstType(expr: Expression, contextNode: Node): Type? {
        val varName = when (expr) {
            is NameExpr -> expr.nameAsString
            is FieldAccessExpr -> if (expr.scope is ThisExpr) expr.nameAsString else return null
            else -> return null
        }
        var cur: Node? = contextNode
        while (cur != null) {
            when (cur) {
                is MethodDeclaration -> {
                    cur.parameters.firstOrNull { it.nameAsString == varName }?.let { return it.type }
                    cur.findAll(VariableDeclarator::class.java).firstOrNull { it.nameAsString == varName }?.let { return it.type }
                }
                is ConstructorDeclaration -> {
                    cur.parameters.firstOrNull { it.nameAsString == varName }?.let { return it.type }
                    cur.findAll(VariableDeclarator::class.java).firstOrNull { it.nameAsString == varName }?.let { return it.type }
                }
                is ClassOrInterfaceDeclaration -> {
                    for (fd in cur.fields) {
                        fd.variables.firstOrNull { it.nameAsString == varName }?.let { return it.type }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun mapFieldAcrossHierarchy(
        owner1182: String,
        fieldName: String,
        hierarchy: ProjectHierarchy,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
    ): String? {
        val mappings = sdkContext.mappings
        val directBin = sourceIndex.resolveBinaryName(owner1182)
        if (directBin != null) {
            return mappings.mapField(directBin, fieldName, sourceIndex, targetIndex)
        }
        if (isModFieldShadowed(owner1182, fieldName, hierarchy)) return null
        for (anc in collectAncestors(owner1182, hierarchy.directParents, sourceIndex)) {
            val bin = sourceIndex.resolveBinaryName(anc) ?: continue
            mappings.mapField(bin, fieldName, sourceIndex, targetIndex)?.let { return it }
        }
        return null
    }

    private fun mapMethodAcrossHierarchy(
        owner1182: String,
        methodName: String,
        arity: Int,
        paramHints: List<String?>?,
        hierarchy: ProjectHierarchy,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
    ): String? {
        val mappings = sdkContext.mappings
        val subtypeCheck: (String, String) -> Boolean = { sub, sup -> sup in collectAncestors(sub, hierarchy.directParents, sourceIndex) }
        val directBin = sourceIndex.resolveBinaryName(owner1182)
            ?: mappings.canonicalizeSourceEventOwner(owner1182, sourceIndex)
        if (directBin != null) {
            return mappings.mapMethodByArity(directBin, methodName, arity, sourceIndex, targetIndex, paramHints, subtypeCheck)
        }
        if (isModMethodShadowed(owner1182, methodName, arity, hierarchy, sourceIndex)) return null
        for (anc in collectAncestors(owner1182, hierarchy.directParents, sourceIndex)) {
            val bin = sourceIndex.resolveBinaryName(anc) ?: continue
            if (sourceIndex.findMethodByArity(bin, methodName, arity).isNotEmpty()) {
                return mappings.mapMethodByArity(bin, methodName, arity, sourceIndex, targetIndex, paramHints, subtypeCheck)
            }
        }
        return null
    }

    private fun mapMethodAnyArityAcrossHierarchy(
        owner1182: String,
        methodName: String,
        hierarchy: ProjectHierarchy,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
    ): String? {
        val mappings = sdkContext.mappings
        val directBin = sourceIndex.resolveBinaryName(owner1182)
        if (directBin != null) {
            return mappings.mapMethodAnyArity(directBin, methodName, sourceIndex, targetIndex)
        }
        for (anc in collectAncestors(owner1182, hierarchy.directParents, sourceIndex)) {
            val bin = sourceIndex.resolveBinaryName(anc) ?: continue
            if (sourceIndex.findMethodsByName(bin, methodName).isNotEmpty()) {
                return mappings.mapMethodAnyArity(bin, methodName, sourceIndex, targetIndex)
            }
        }
        return null
    }

    private fun isModFieldShadowed(ownerFqn: String, fieldName: String, hierarchy: ProjectHierarchy): Boolean {
        val seen = HashSet<String>()
        val queue = ArrayDeque(listOf(ownerFqn))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur) || cur !in hierarchy.sourceClassFqns) continue
            if (hierarchy.declaredFields[cur]?.contains(fieldName) == true) return true
            hierarchy.directParents[cur]?.forEach { if (it in hierarchy.sourceClassFqns) queue += it }
        }
        return false
    }

    private fun isModMethodShadowed(
        ownerFqn: String,
        methodName: String,
        arity: Int,
        hierarchy: ProjectHierarchy,
        sourceIndex: Forge1182BackportSdkIndex,
    ): Boolean {
        val seen = HashSet<String>()
        val queue = ArrayDeque(listOf(ownerFqn))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur) || cur !in hierarchy.sourceClassFqns) continue
            if (hierarchy.declaredMethods[cur]?.contains(methodName to arity) == true) {
                // Only shadows if the mod class method does NOT override an MC/Forge method
                val overridesMc = collectAncestors(cur, hierarchy.directParents, sourceIndex).any { anc ->
                    val bin = sourceIndex.resolveBinaryName(anc) ?: return@any false
                    sourceIndex.findMethodByArity(bin, methodName, arity).isNotEmpty()
                }
                if (!overridesMc) return true
            }
            hierarchy.directParents[cur]?.forEach { if (it in hierarchy.sourceClassFqns) queue += it }
        }
        return false
    }

    private fun isLocallyShadowed(ne: NameExpr, name: String): Boolean {
        var cur: Node? = ne.parentNode.orElse(null)
        while (cur != null) {
            when (cur) {
                is LambdaExpr -> if (cur.parameters.any { it.nameAsString == name }) return true
                is CatchClause -> if (cur.parameter.nameAsString == name) return true
                is ForEachStmt -> if (cur.variable.variables.any { it.nameAsString == name }) return true
                is MethodDeclaration -> {
                    if (cur.parameters.any { it.nameAsString == name }) return true
                    val locals = cur.findAll(VariableDeclarator::class.java)
                        .filter { it.parentNode.orElse(null) is VariableDeclarationExpr }
                    if (locals.any { it.nameAsString == name }) return true
                    return false
                }
                is ConstructorDeclaration -> {
                    if (cur.parameters.any { it.nameAsString == name }) return true
                    val locals = cur.findAll(VariableDeclarator::class.java)
                        .filter { it.parentNode.orElse(null) is VariableDeclarationExpr }
                    if (locals.any { it.nameAsString == name }) return true
                    return false
                }
                is TypeDeclaration<*> -> return false
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }
}
