package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.io.path.writeText

/**
 * Two-phase AST + symbol-ownership pass converting Mojang-mapped `net.minecraft.*` classes,
 * nested types, inherited nested types, static nested receivers, methods, fields, `@Override`
 * declarations (classes + Java 21 records), annotation elements (e.g. `@GameTest(template=...)`),
 * Mixin `@Mixin(targets=...)`, `@Inject`/`@Redirect`/`@ModifyArg` `method` (string or array),
 * `@At(target=...)`, `@Slice`, `@Accessor`, `@Invoker`, `@Shadow` members, and NeoForge
 * vanilla-patch helpers (`BlockTags.create`, `BlockState.isFlammable`) to Yarn 1.21.1 names.
 */
internal class NeoForgeToFabricMappingsPass(
    private val sdk: NeoForgeToFabricSdkContext,
) : Pass {
    override val name = "NeoForge 1.21.1 Mojang -> Fabric 1.21.1 Yarn Mappings"
    override val order = 20

    override val registeredRuleIds = setOf(
        "neo2fabric.map.class",
        "neo2fabric.map.method",
        "neo2fabric.map.field",
        "neo2fabric.map.override",
        "neo2fabric.map.mixin-target",
        "neo2fabric.map.vanilla-patch-helper",
        "neo2fabric.map.refuse-missing-mixin-target",
        "neo2fabric.map.ambiguous",
    )

    override fun isApplicable(projectDir: Path): Boolean =
        sdk.isMigratedProject(projectDir) ||
            NeoForgeToFabricProjectLayout.isNeoForgeProject(projectDir) ||
            projectDir.toAbsolutePath().normalize().resolve("build.gradle").toFile().isFile

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@1.21.1" &&
            context.target.platform == "fabric@1.21.1"

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private data class PlannedMethodRename(
        val node: MethodCallExpr,
        val owner: String,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedFieldRename(
        val node: FieldAccessExpr,
        val owner: String,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedMethodRefRename(
        val node: MethodReferenceExpr,
        val owner: String,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedOverrideRename(
        val node: MethodDeclaration,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedMixinStringRename(
        val node: StringLiteralExpr,
        val label: String,
        val oldVal: String,
        val newVal: String,
    )

    private data class PlannedShadowFieldRename(
        val mixinType: TypeDeclaration<*>,
        val varDecl: VariableDeclarator,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedShadowMethodRename(
        val mixinType: TypeDeclaration<*>,
        val methodDecl: MethodDeclaration,
        val oldName: String,
        val newName: String,
        val arity: Int,
    )

    private data class PlannedAnnotationPairRename(
        val pair: com.github.javaparser.ast.expr.MemberValuePair,
        val ownerAnn: String,
        val oldName: String,
        val newName: String,
    )

    private data class PlannedInheritedTypeRename(
        val node: ClassOrInterfaceType,
        val fullMoj: String,
        val newSimple: String,
    )

    private data class PlannedVanillaPatchRewrite(
        val call: MethodCallExpr,
        val kind: String, // "tag-create" or "is-flammable"
        val registryKeyName: String = "",
    )

    private val tagCreateHelperMap = mapOf(
        "net.minecraft.tags.BlockTags" to "BLOCK",
        "net.minecraft.tags.ItemTags" to "ITEM",
        "net.minecraft.tags.FluidTags" to "FLUID",
        "net.minecraft.tags.EntityTypeTags" to "ENTITY_TYPE",
    )

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = NeoForgeToFabricProjectLayout.inspect(root)
        val table = sdk.mappingTable
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (table.isEmpty) {
            notes.add(ReportNote("Mappings", "Mapping table empty (no paired --sdk-lock supplied with ProGuard + Intermediary + Yarn); skipped Mojang -> Yarn AST pass."))
            return PassResult(
                passName = name,
                changes = changes,
                notes = notes,
                refusals = refusals,
                acceptedMatches = accepted,
                registeredRuleIds = registeredRuleIds,
            )
        }

        val solver = sdk.createSourceSolver(info)
        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        if (solver != null) {
            parserCfg.setSymbolResolver(JavaSymbolSolver(solver))
        }
        val parser = JavaParser(parserCfg)
        val srcIndex = sdk.sourceIndex

        fun supertypes(fqn: String): List<String> = srcIndex?.supertypesOf(fqn).orEmpty()

        for (javaFile in info.allJavaFiles) {
            val parseResult = parser.parse(javaFile)
            if (!parseResult.isSuccessful || parseResult.result.isEmpty) {
                refusals.add(
                    RuleRefusal(
                        "neo2fabric.map.ambiguous",
                        javaFile,
                        1,
                        "Failed to parse Java file during Mojang -> Yarn mapping pass."
                    )
                )
                continue
            }
            val cu = parseResult.result.get()
            var fileChanged = false

            // Collect imports before mutating so lexical resolution stays accurate
            val explicitImports = linkedMapOf<String, String>()
            val wildcardMojangPackages = mutableListOf<String>()
            val staticImports = linkedMapOf<String, Pair<String, String>>()
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                when {
                    !imp.isStatic && !imp.isAsterisk -> explicitImports[fqn.substringAfterLast('.')] = fqn
                    !imp.isStatic && imp.isAsterisk && fqn.startsWith("net.minecraft.") -> wildcardMojangPackages.add(fqn)
                    imp.isStatic && !imp.isAsterisk -> {
                        val owner = fqn.substringBeforeLast('.')
                        val member = fqn.substringAfterLast('.')
                        staticImports[member] = owner to member
                    }
                }
            }
            val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val localTopLevelNames = cu.types.map { it.nameAsString }.toSet()

            fun resolveDeclaredTypeSimple(simple: String): String? {
                if (simple in localTopLevelNames) return if (pkgName.isEmpty()) simple else "$pkgName.$simple"
                explicitImports[simple]?.let { return it }
                for (wpkg in wildcardMojangPackages) {
                    val candidate = "$wpkg.$simple"
                    if (table.mapClass(candidate) != null) return candidate
                }
                return null
            }

            fun isShadowedByValue(name: String, anchor: Node): Boolean {
                var cur: Node? = anchor.parentNode.orElse(null)
                while (true) {
                    val n = cur ?: break
                    when (n) {
                        is LambdaExpr -> if (n.parameters.any { it.nameAsString == name }) return true
                        is CallableDeclaration<*> -> if (n.parameters.any { it.nameAsString == name }) return true
                        is ForEachStmt -> if (n.variable.variables.any { it.nameAsString == name }) return true
                        is TypeDeclaration<*> -> {
                            for (m in n.members) {
                                if (m is FieldDeclaration && m.variables.any { it.nameAsString == name }) return true
                            }
                        }
                    }
                    val parent = n.parentNode.orElse(null)
                    if (n is com.github.javaparser.ast.stmt.BlockStmt) {
                        for (stmt in n.statements) {
                            if (stmt === anchor || stmt.findAll(Node::class.java).any { it === anchor }) break
                            if (stmt.isExpressionStmt) {
                                val expr = stmt.asExpressionStmt().expression
                                if (expr is VariableDeclarationExpr && expr.variables.any { it.nameAsString == name }) {
                                    return true
                                }
                            }
                        }
                    }
                    cur = parent
                }
                return false
            }

            fun resolveStaticTypeChain(expr: Expression): String? {
                return when (expr) {
                    is NameExpr -> {
                        if (isShadowedByValue(expr.nameAsString, expr)) return null
                        val candidate = resolveDeclaredTypeSimple(expr.nameAsString) ?: return null
                        if (candidate.startsWith("net.minecraft.") || table.mapClass(candidate) != null) candidate else null
                    }
                    is FieldAccessExpr -> {
                        val raw = expr.toString()
                        if (raw.startsWith("net.minecraft.") && table.mapClass(raw) != null) return raw
                        val outer = resolveStaticTypeChain(expr.scope) ?: return null
                        val nested = "$outer.${expr.nameAsString}"
                        if (table.mapClass(nested) != null) nested else null
                    }
                    else -> null
                }
            }

            fun resolveTypeFqn(type: ClassOrInterfaceType): String? {
                val full = type.nameWithScope
                if (full.contains('.')) {
                    if (full.startsWith("net.minecraft.")) return full
                    if (table.mapClass(full) != null) return full
                    val head = full.substringBefore('.')
                    val tail = full.substringAfter('.')
                    val headMoj = resolveDeclaredTypeSimple(head)
                    if (headMoj != null && headMoj.startsWith("net.minecraft.")) {
                        return "$headMoj.$tail"
                    }
                    return runCatching { type.resolve().describe() }.getOrNull()?.substringBefore('<')
                }
                return resolveDeclaredTypeSimple(full)
                    ?: runCatching { type.resolve().describe() }.getOrNull()?.substringBefore('<')
            }

            fun directParentMojangTypes(td: TypeDeclaration<*>): List<String> {
                val parentTypes: List<ClassOrInterfaceType> = when (td) {
                    is ClassOrInterfaceDeclaration -> td.extendedTypes + td.implementedTypes
                    is RecordDeclaration -> td.implementedTypes.toList()
                    else -> emptyList()
                }
                return parentTypes.mapNotNull { resolveTypeFqn(it) }.filter { it.startsWith("net.minecraft.") }
            }

            fun enclosingMojangSupertypes(node: Node): List<String> {
                var cur: Node? = node.parentNode.orElse(null)
                while (true) {
                    val n = cur ?: break
                    if (n is TypeDeclaration<*>) {
                        val direct = directParentMojangTypes(n)
                        if (direct.isNotEmpty()) {
                            return direct.flatMap { listOf(it) + supertypes(it) }.distinct()
                        }
                    }
                    cur = n.parentNode.orElse(null)
                }
                return emptyList()
            }

            fun resolveMojangOwners(expr: Expression?): List<String> {
                if (expr == null) return emptyList()
                resolveStaticTypeChain(expr)?.let { chain ->
                    if (chain.startsWith("net.minecraft.")) return listOf(chain)
                }
                val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
                if (resolved != null && resolved.isReferenceType) {
                    val ref = resolved.asReferenceType()
                    val qname = ref.qualifiedName
                    if (qname.startsWith("net.minecraft.")) return listOf(qname)
                    // Mod subclass extending/implementing Mojang class (e.g. GlowCrystal extends BaseEntityBlock)
                    val mcAncestors = runCatching {
                        ref.allAncestors.map { it.qualifiedName }.filter { it.startsWith("net.minecraft.") }.distinct()
                    }.getOrDefault(emptyList())
                    if (mcAncestors.isNotEmpty()) return mcAncestors
                }
                if (expr is ThisExpr || expr is SuperExpr) {
                    return enclosingMojangSupertypes(expr)
                }
                return emptyList()
            }

            fun resolveExprOwner(expr: Expression?): String? = resolveMojangOwners(expr).firstOrNull()

            // =========================================================================
            // PHASE 1: READ-ONLY ANALYSIS ON PRISTINE MOJANG AST
            // =========================================================================

            val plannedMethods = mutableListOf<PlannedMethodRename>()
            val plannedVanillaPatches = mutableListOf<PlannedVanillaPatchRewrite>()
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val oldName = call.nameAsString
                val scopeExpr = call.scope.orElse(null)
                // Detect NeoForge vanilla-patched static tag helpers: BlockTags.create(id) / ItemTags.create(id)
                if (oldName == "create" && call.arguments.size == 1 && scopeExpr != null) {
                    val staticOwner = resolveStaticTypeChain(scopeExpr)
                    val regKey = staticOwner?.let { tagCreateHelperMap[it] }
                    if (regKey != null) {
                        plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "tag-create", regKey))
                        continue
                    }
                }
                // Detect NeoForge IBlockStateExtension.isFlammable(BlockGetter, BlockPos, Direction)
                if (oldName == "isFlammable" && call.arguments.size == 3 && scopeExpr != null) {
                    val scOwner = resolveExprOwner(scopeExpr)
                    if (scOwner == "net.minecraft.world.level.block.state.BlockState") {
                        plannedVanillaPatches.add(PlannedVanillaPatchRewrite(call, "is-flammable"))
                        continue
                    }
                }

                val resolvedDecl = runCatching { call.resolve() }.getOrNull()
                val paramTypeFqns = resolvedDecl?.let { rd ->
                    runCatching {
                        (0 until rd.numberOfParams).map { idx -> rd.getParam(idx).type.erasure().describe().substringBefore('<') }
                    }.getOrNull()
                }
                val ownerList = resolveMojangOwners(scopeExpr).ifEmpty {
                    val declOwner = resolvedDecl?.declaringType()?.qualifiedName
                    when {
                        declOwner != null && declOwner.startsWith("net.minecraft.") -> listOf(declOwner)
                        call.scope.isEmpty && staticImports[oldName]?.first?.startsWith("net.minecraft.") == true -> listOf(staticImports[oldName]!!.first)
                        call.scope.isEmpty -> enclosingMojangSupertypes(call)
                        else -> emptyList()
                    }
                }
                val owner = ownerList.firstOrNull() ?: continue
                if (!owner.startsWith("net.minecraft.")) continue
                val supers = (ownerList.drop(1) + ownerList.flatMap { supertypes(it) }).distinct()
                val mapped = table.resolveUniqueMethod(owner, oldName, call.arguments.size, supers, paramTypeFqns)
                    ?: continue
                if (mapped.yarnName != oldName) {
                    plannedMethods.add(PlannedMethodRename(call, owner, oldName, mapped.yarnName))
                }
            }

            val plannedFields = mutableListOf<PlannedFieldRename>()
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (resolveStaticTypeChain(fa) != null) continue
                val oldName = fa.nameAsString
                val owner = resolveExprOwner(fa.scope)
                    ?: (if (fa.scope is ThisExpr) enclosingMojangSupertypes(fa).firstOrNull() else null)
                    ?: continue
                if (!owner.startsWith("net.minecraft.")) continue
                val supers = if (fa.scope is ThisExpr) enclosingMojangSupertypes(fa) else supertypes(owner)
                val mapped = table.resolveUniqueField(owner, oldName, supers) ?: continue
                if (mapped.yarnName != oldName) {
                    plannedFields.add(PlannedFieldRename(fa, owner, oldName, mapped.yarnName))
                }
            }

            val plannedMethodRefs = mutableListOf<PlannedMethodRefRename>()
            for (mref in cu.findAll(MethodReferenceExpr::class.java)) {
                val oldName = mref.identifier
                val owner = resolveExprOwner(mref.scope) ?: continue
                if (!owner.startsWith("net.minecraft.")) continue
                val mapped = table.resolveUniqueMethod(owner, oldName, null, supertypes(owner)) ?: continue
                if (mapped.yarnName != oldName) {
                    plannedMethodRefs.add(PlannedMethodRefRename(mref, owner, oldName, mapped.yarnName))
                }
            }

            val plannedOverrides = mutableListOf<PlannedOverrideRename>()
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val parentFqns = directParentMojangTypes(td)
                if (parentFqns.isEmpty()) continue
                val allSupers = parentFqns.flatMap { listOf(it) + supertypes(it) }.distinct()
                for (method in td.methods) {
                    if (method.annotations.none { it.nameAsString == "Override" }) continue
                    val oldName = method.nameAsString
                    val paramTypeFqns = method.parameters.mapNotNull { p ->
                        val t = p.type
                        if (t.isClassOrInterfaceType) resolveTypeFqn(t.asClassOrInterfaceType())
                        else t.asString()
                    }.takeIf { it.size == method.parameters.size }
                    val mapped = allSupers.firstNotNullOfOrNull { sup ->
                        table.resolveUniqueMethod(sup, oldName, method.parameters.size, emptyList(), paramTypeFqns)
                    } ?: continue
                    if (mapped.yarnName != oldName) {
                        plannedOverrides.add(PlannedOverrideRename(method, oldName, mapped.yarnName))
                    }
                }
            }

            // Annotation parameter renaming for net.minecraft.* annotations (e.g. @GameTest(template = ...) -> templateName)
            val plannedAnnPairs = mutableListOf<PlannedAnnotationPairRename>()
            for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                val annFqn = resolveDeclaredTypeSimple(ann.nameAsString) ?: continue
                if (!annFqn.startsWith("net.minecraft.")) continue
                for (pair in ann.pairs) {
                    val mapped = table.resolveUniqueMethod(annFqn, pair.nameAsString, 0) ?: continue
                    if (mapped.yarnName != pair.nameAsString) {
                        plannedAnnPairs.add(PlannedAnnotationPairRename(pair, annFqn, pair.nameAsString, mapped.yarnName))
                    }
                }
            }

            // Inherited nested Mojang types (e.g. bare `Properties` inside subclass of Block / BaseEntityBlock)
            val plannedInheritedTypes = mutableListOf<PlannedInheritedTypeRename>()
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isPresent) continue
                val simple = t.nameAsString
                if (simple in localTopLevelNames || simple in explicitImports || resolveDeclaredTypeSimple(simple) != null) continue
                val resolvedFqn = runCatching { t.resolve().describe() }.getOrNull()?.substringBefore('<') ?: continue
                if (!resolvedFqn.startsWith("net.minecraft.")) continue
                val yarnFqn = table.mapClass(resolvedFqn) ?: continue
                val newSimple = yarnFqn.substringAfterLast('.')
                if (newSimple != simple) {
                    plannedInheritedTypes.add(PlannedInheritedTypeRename(t, resolvedFqn, newSimple))
                }
            }

            // Mixin targets (@Mixin(targets=...), @Inject/@Redirect method, @At(target=...), @Accessor, @Invoker) + @Shadow
            val plannedMixinStrings = mutableListOf<PlannedMixinStringRename>()
            val plannedShadowFields = mutableListOf<PlannedShadowFieldRename>()
            val plannedShadowMethods = mutableListOf<PlannedShadowMethodRename>()
            collectMixinMappings(
                cu = cu,
                javaFile = javaFile,
                table = table,
                targetIndex = sdk.targetIndex,
                resolveTypeFqn = ::resolveTypeFqn,
                supertypes = ::supertypes,
                outStrings = plannedMixinStrings,
                outShadowFields = plannedShadowFields,
                outShadowMethods = plannedShadowMethods,
                refusals = refusals,
            )

            // Collect static nested FieldAccessExpr rewrites BEFORE mutating imports/names
            val plannedStaticNested = mutableListOf<Triple<FieldAccessExpr, String, String>>()
            val staticCandidates = cu.findAll(FieldAccessExpr::class.java)
                .sortedByDescending { it.toString().length }
            val claimedStatic = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
            val extraImports = linkedSetOf<String>()
            for (fa in staticCandidates) {
                if (fa in claimedStatic) continue
                val fullMoj = resolveStaticTypeChain(fa) ?: continue
                val yarnFqn = table.mapClass(fullMoj) ?: continue
                val outerMoj = resolveStaticTypeChain(fa.scope)
                val targetCode = if (outerMoj != null) {
                    val outerYarn = table.mapClass(outerMoj) ?: outerMoj
                    if (yarnFqn.startsWith("$outerYarn.")) {
                        val rel = yarnFqn.removePrefix("$outerYarn.")
                        val outerYarnSimple = outerYarn.substringAfterLast('.')
                        if (outerMoj.substringAfterLast('.') !in explicitImports) {
                            extraImports.add(outerYarn)
                        }
                        "$outerYarnSimple.$rel"
                    } else {
                        yarnFqn
                    }
                } else {
                    yarnFqn
                }
                if (targetCode != fa.toString()) {
                    var cur: Expression? = fa
                    while (true) {
                        val faCur = cur as? FieldAccessExpr ?: break
                        claimedStatic.add(faCur)
                        cur = faCur.scope
                    }
                    val lastCur = cur
                    if (lastCur != null) claimedStatic.add(lastCur)
                    plannedStaticNested.add(Triple(fa, fullMoj, targetCode))
                }
            }

            // =========================================================================
            // PHASE 2: APPLY COLLECTED MEMBER, OVERRIDE, ANNOTATION, MIXIN & PATCH RENAMES
            // =========================================================================

            for (pm in plannedMethods) {
                val line = pm.node.begin.map { it.line }.orElse(1)
                pm.node.setName(pm.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mojang method to Yarn (${pm.owner})", pm.oldName, pm.newName, Confidence.HIGH, "neo2fabric.map.method"))
                accepted.add("neo2fabric.map.method")
            }
            for (pf in plannedFields) {
                val line = pf.node.begin.map { it.line }.orElse(1)
                pf.node.setName(pf.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mojang field to Yarn (${pf.owner})", pf.oldName, pf.newName, Confidence.HIGH, "neo2fabric.map.field"))
                accepted.add("neo2fabric.map.field")
            }
            for (pr in plannedMethodRefs) {
                val line = pr.node.begin.map { it.line }.orElse(1)
                pr.node.setIdentifier(pr.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mojang method ref to Yarn (${pr.owner})", pr.oldName, pr.newName, Confidence.HIGH, "neo2fabric.map.method"))
                accepted.add("neo2fabric.map.method")
            }
            for (po in plannedOverrides) {
                val line = po.node.begin.map { it.line }.orElse(1)
                po.node.setName(po.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map @Override method to Yarn", po.oldName, po.newName, Confidence.HIGH, "neo2fabric.map.override"))
                accepted.add("neo2fabric.map.override")
            }
            for (pa in plannedAnnPairs) {
                val line = pa.pair.begin.map { it.line }.orElse(1)
                pa.pair.setName(pa.newName)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mojang annotation parameter to Yarn (${pa.ownerAnn})", pa.oldName, pa.newName, Confidence.HIGH, "neo2fabric.map.method"))
                accepted.add("neo2fabric.map.method")
            }
            for (pmx in plannedMixinStrings) {
                val line = pmx.node.begin.map { it.line }.orElse(1)
                pmx.node.setValue(pmx.newVal)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mixin ${pmx.label} target to Yarn", pmx.oldVal, pmx.newVal, Confidence.HIGH, "neo2fabric.map.mixin-target"))
                accepted.add("neo2fabric.map.mixin-target")
            }
            for (sf in plannedShadowFields) {
                val line = sf.varDecl.begin.map { it.line }.orElse(1)
                sf.varDecl.setName(sf.newName)
                for (ne in sf.mixinType.findAll(NameExpr::class.java)) {
                    if (ne.nameAsString == sf.oldName) ne.setName(sf.newName)
                }
                for (fa in sf.mixinType.findAll(FieldAccessExpr::class.java)) {
                    if (fa.scope is ThisExpr && fa.nameAsString == sf.oldName) fa.setName(sf.newName)
                }
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mixin @Shadow field to Yarn", sf.oldName, sf.newName, Confidence.HIGH, "neo2fabric.map.mixin-target"))
                accepted.add("neo2fabric.map.mixin-target")
            }
            for (sm in plannedShadowMethods) {
                val line = sm.methodDecl.begin.map { it.line }.orElse(1)
                sm.methodDecl.setName(sm.newName)
                for (mc in sm.mixinType.findAll(MethodCallExpr::class.java)) {
                    val sc = mc.scope.orElse(null)
                    if (mc.nameAsString == sm.oldName && mc.arguments.size == sm.arity && (sc == null || sc is ThisExpr)) {
                        mc.setName(sm.newName)
                    }
                }
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mixin @Shadow method to Yarn", sm.oldName, sm.newName, Confidence.HIGH, "neo2fabric.map.mixin-target"))
                accepted.add("neo2fabric.map.mixin-target")
            }

            // Apply NeoForge vanilla-patch helpers AFTER inner arguments/scopes have been mapped to Yarn
            for (vp in plannedVanillaPatches) {
                val line = vp.call.begin.map { it.line }.orElse(1)
                val before = vp.call.toString()
                when (vp.kind) {
                    "tag-create" -> {
                        val arg = vp.call.arguments[0].toString()
                        val repl = "TagKey.of(RegistryKeys.${vp.registryKeyName}, $arg)"
                        vp.call.replace(Java21Parser.parseExpression(repl))
                        extraImports.add("net.minecraft.registry.tag.TagKey")
                        extraImports.add("net.minecraft.registry.RegistryKeys")
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Replace NeoForge *Tags.create with TagKey.of", before, repl, Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                        accepted.add("neo2fabric.map.vanilla-patch-helper")
                    }
                    "is-flammable" -> {
                        val stateCode = vp.call.scope.get().toString()
                        val repl = "(net.fabricmc.fabric.api.registry.FlammableBlockRegistry.getDefaultInstance().get($stateCode.getBlock()).getBurnChance() > 0)"
                        vp.call.replace(Java21Parser.parseExpression(repl))
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Replace NeoForge BlockState.isFlammable with Fabric FlammableBlockRegistry", before, repl, Confidence.HIGH, "neo2fabric.map.vanilla-patch-helper"))
                        accepted.add("neo2fabric.map.vanilla-patch-helper")
                    }
                }
            }

            // =========================================================================
            // PHASE 3: REWRITE IMPORTS, TYPES, STATIC NESTED RECEIVERS, AND NAME EXPRS
            // =========================================================================

            val simpleRenames = linkedMapOf<String, String>()
            val staticFieldRenames = linkedMapOf<String, String>()
            val wildcardUsedMojangPkgs = mutableSetOf<String>()

            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                when {
                    !imp.isStatic && !imp.isAsterisk -> {
                        if (!fqn.startsWith("net.minecraft.")) continue
                        val yarnFqn = table.mapClass(fqn) ?: continue
                        if (yarnFqn != fqn) {
                            val oldSimple = fqn.substringAfterLast('.')
                            val newSimple = yarnFqn.substringAfterLast('.')
                            if (oldSimple != newSimple) simpleRenames[oldSimple] = newSimple
                            val line = imp.begin.map { it.line }.orElse(1)
                            imp.setName(yarnFqn)
                            fileChanged = true
                            changes.add(Change(javaFile, line, "Map Mojang import to Yarn", fqn, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                            accepted.add("neo2fabric.map.class")
                        }
                    }
                    imp.isStatic && imp.isAsterisk -> {
                        if (!fqn.startsWith("net.minecraft.")) continue
                        val yarnFqn = table.mapClass(fqn) ?: continue
                        if (yarnFqn != fqn) {
                            val line = imp.begin.map { it.line }.orElse(1)
                            imp.setName(yarnFqn)
                            fileChanged = true
                            changes.add(Change(javaFile, line, "Map Mojang static wildcard import to Yarn", "$fqn.*", "$yarnFqn.*", Confidence.HIGH, "neo2fabric.map.class"))
                            accepted.add("neo2fabric.map.class")
                        }
                    }
                    imp.isStatic && !imp.isAsterisk -> {
                        val ownerFqn = fqn.substringBeforeLast('.')
                        val member = fqn.substringAfterLast('.')
                        if (!ownerFqn.startsWith("net.minecraft.")) continue
                        val yarnOwner = table.mapClass(ownerFqn) ?: ownerFqn
                        val mappedField = table.resolveUniqueField(ownerFqn, member, supertypes(ownerFqn))?.yarnName
                        val mappedMethod = if (mappedField == null) {
                            table.resolveUniqueMethod(ownerFqn, member, null, supertypes(ownerFqn))?.yarnName
                        } else null
                        val yarnMember = mappedField ?: mappedMethod ?: member
                        if (mappedField != null && mappedField != member) {
                            staticFieldRenames[member] = mappedField
                        }
                        val newFqn = "$yarnOwner.$yarnMember"
                        if (newFqn != fqn) {
                            val line = imp.begin.map { it.line }.orElse(1)
                            imp.setName(newFqn)
                            fileChanged = true
                            changes.add(Change(javaFile, line, "Map Mojang static import to Yarn", fqn, newFqn, Confidence.HIGH, "neo2fabric.map.class"))
                            accepted.add("neo2fabric.map.class")
                        }
                    }
                }
            }

            // Apply static nested FieldAccessExpr rewrites (e.g. BlockBehaviour.Properties -> AbstractBlock.Settings)
            for ((fa, fullMoj, targetCode) in plannedStaticNested) {
                val line = fa.begin.map { it.line }.orElse(1)
                fa.replace(Java21Parser.parseExpression(targetCode))
                fileChanged = true
                changes.add(Change(javaFile, line, "Map nested Mojang static class reference to Yarn", fullMoj, targetCode, Confidence.HIGH, "neo2fabric.map.class"))
                accepted.add("neo2fabric.map.class")
            }

            // Apply inherited nested Mojang type renames (e.g. Properties -> Settings in Block subclass)
            val rewrittenTypeNodes = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
            for (pit in plannedInheritedTypes) {
                val line = pit.node.begin.map { it.line }.orElse(1)
                pit.node.setName(pit.newSimple)
                rewrittenTypeNodes.add(pit.node)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map inherited nested Mojang type to Yarn", pit.fullMoj, pit.newSimple, Confidence.HIGH, "neo2fabric.map.class"))
                accepted.add("neo2fabric.map.class")
            }

            // Rewrite type usages referencing renamed imports, wildcard imports, nested Mojang types, or qualified net.minecraft.* names
            val typeNodes = cu.findAll(ClassOrInterfaceType::class.java)
                .sortedByDescending { it.nameWithScope.length }
            for (t in typeNodes) {
                if (t in rewrittenTypeNodes) continue
                val full = t.nameWithScope
                if (full.contains('.') && full.startsWith("net.minecraft.")) {
                    val yarnFqn = table.mapClass(full) ?: continue
                    if (yarnFqn != full) {
                        val line = t.begin.map { it.line }.orElse(1)
                        val parsed = Java21Parser.parseClassOrInterfaceType(yarnFqn)
                        var child: ClassOrInterfaceType? = t
                        while (child != null) {
                            rewrittenTypeNodes.add(child)
                            child = child.scope.orElse(null)
                        }
                        t.setScope(parsed.scope.orElse(null))
                        t.setName(parsed.nameAsString)
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Map qualified Mojang type to Yarn", full, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                        accepted.add("neo2fabric.map.class")
                    }
                } else if (full.contains('.')) {
                    val outerSimple = full.substringBefore('.')
                    if (outerSimple in localTopLevelNames) continue
                    val outerMoj = resolveDeclaredTypeSimple(outerSimple) ?: continue
                    if (!outerMoj.startsWith("net.minecraft.")) continue
                    val nestedRest = full.substringAfter('.')
                    val fullMoj = "$outerMoj.$nestedRest"
                    val yarnFqn = table.mapClass(fullMoj) ?: continue
                    val outerYarn = table.mapClass(outerMoj) ?: outerMoj
                    if (outerSimple !in explicitImports) {
                        extraImports.add(outerYarn)
                        wildcardUsedMojangPkgs.add(outerMoj.substringBeforeLast('.'))
                    }
                    if (yarnFqn.startsWith("$outerYarn.")) {
                        val newRel = yarnFqn.removePrefix("$outerYarn.")
                        val outerYarnSimple = outerYarn.substringAfterLast('.')
                        val newShort = "$outerYarnSimple.$newRel"
                        if (newShort != full) {
                            val line = t.begin.map { it.line }.orElse(1)
                            val parsed = Java21Parser.parseClassOrInterfaceType(newShort)
                            var child: ClassOrInterfaceType? = t
                            while (child != null) {
                                rewrittenTypeNodes.add(child)
                                child = child.scope.orElse(null)
                            }
                            t.setScope(parsed.scope.orElse(null))
                            t.setName(parsed.nameAsString)
                            fileChanged = true
                            changes.add(Change(javaFile, line, "Map nested Mojang type to Yarn", fullMoj, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                            accepted.add("neo2fabric.map.class")
                        }
                    } else if (yarnFqn != fullMoj) {
                        val line = t.begin.map { it.line }.orElse(1)
                        val parsed = Java21Parser.parseClassOrInterfaceType(yarnFqn)
                        var child: ClassOrInterfaceType? = t
                        while (child != null) {
                            rewrittenTypeNodes.add(child)
                            child = child.scope.orElse(null)
                        }
                        t.setScope(parsed.scope.orElse(null))
                        t.setName(parsed.nameAsString)
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Map nested Mojang type to Yarn", fullMoj, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                        accepted.add("neo2fabric.map.class")
                    }
                } else if (t.scope.isEmpty) {
                    if (t.nameAsString in localTopLevelNames) continue
                    val renamed = simpleRenames[t.nameAsString]
                    if (renamed != null) {
                        t.setName(renamed)
                        fileChanged = true
                    } else if (t.nameAsString !in explicitImports && wildcardMojangPackages.isNotEmpty()) {
                        val mojFqn = resolveDeclaredTypeSimple(t.nameAsString)
                        if (mojFqn != null && mojFqn.startsWith("net.minecraft.")) {
                            val yarnFqn = table.mapClass(mojFqn)
                            if (yarnFqn != null) {
                                extraImports.add(yarnFqn)
                                wildcardUsedMojangPkgs.add(mojFqn.substringBeforeLast('.'))
                                val newSimple = yarnFqn.substringAfterLast('.')
                                if (newSimple != t.nameAsString) {
                                    t.setName(newSimple)
                                }
                                fileChanged = true
                            }
                        }
                    }
                }
            }

            // Rewrite NameExpr static receivers matching renamed Mojang imports or wildcard imports or static-imported fields
            for (ne in cu.findAll(NameExpr::class.java)) {
                if (ne in claimedStatic) continue
                if (ne.nameAsString in localTopLevelNames) continue
                if (isShadowedByValue(ne.nameAsString, ne)) continue
                val parent = ne.parentNode.orElse(null)
                val isStaticScope =
                    (parent is MethodCallExpr && parent.scope.orElse(null) === ne) ||
                        (parent is FieldAccessExpr && parent.scope === ne) ||
                        (parent is MethodReferenceExpr && parent.scope === ne) ||
                        (parent is ClassExpr)
                if (isStaticScope) {
                    val newSimple = simpleRenames[ne.nameAsString]
                    if (newSimple != null) {
                        ne.setName(newSimple)
                        fileChanged = true
                    } else if (ne.nameAsString !in explicitImports && wildcardMojangPackages.isNotEmpty()) {
                        val mojFqn = resolveDeclaredTypeSimple(ne.nameAsString)
                        if (mojFqn != null && mojFqn.startsWith("net.minecraft.")) {
                            val yarnFqn = table.mapClass(mojFqn)
                            if (yarnFqn != null) {
                                extraImports.add(yarnFqn)
                                wildcardUsedMojangPkgs.add(mojFqn.substringBeforeLast('.'))
                                val mappedSimple = yarnFqn.substringAfterLast('.')
                                if (mappedSimple != ne.nameAsString) ne.setName(mappedSimple)
                                fileChanged = true
                            }
                        }
                    }
                } else {
                    val renamedField = staticFieldRenames[ne.nameAsString]
                    if (renamedField != null) {
                        ne.setName(renamedField)
                        fileChanged = true
                    }
                }
            }

            for (ce in cu.findAll(ClassExpr::class.java)) {
                val ct = ce.type as? ClassOrInterfaceType ?: continue
                val newSimple = simpleRenames[ct.nameAsString] ?: continue
                if (ct.scope.isEmpty && ct.nameAsString !in localTopLevelNames) {
                    ct.setName(newSimple)
                    fileChanged = true
                }
            }

            if (wildcardUsedMojangPkgs.isNotEmpty()) {
                cu.imports.removeIf { imp -> !imp.isStatic && imp.isAsterisk && imp.nameAsString in wildcardUsedMojangPkgs }
            }
            for (imp in extraImports) {
                if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == imp }) {
                    cu.addImport(imp)
                    fileChanged = true
                }
            }

            if (fileChanged && write) {
                javaFile.writeText(cu.toString(), UTF_8)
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

    private fun collectMixinMappings(
        cu: CompilationUnit,
        javaFile: Path,
        table: NeoForgeToFabricSdkContext.MappingTable,
        targetIndex: NeoForgeToFabricSdkContext.BytecodeIndex?,
        resolveTypeFqn: (ClassOrInterfaceType) -> String?,
        supertypes: (String) -> List<String>,
        outStrings: MutableList<PlannedMixinStringRename>,
        outShadowFields: MutableList<PlannedShadowFieldRename>,
        outShadowMethods: MutableList<PlannedShadowMethodRename>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val injectorAnns = setOf(
            "Inject", "Redirect", "ModifyArg", "ModifyArgs",
            "ModifyConstant", "ModifyVariable", "WrapOperation", "WrapWithCondition",
        )
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixinAnn = td.annotations.firstOrNull { it.nameAsString == "Mixin" } ?: continue
            val targetOwners = mutableListOf<String>()
            targetOwners.addAll(extractMixinClassTargets(mixinAnn, resolveTypeFqn))

            // Handle @Mixin(targets = "net.minecraft...$Inner") string targets
            if (mixinAnn.isNormalAnnotationExpr) {
                val targetsPair = mixinAnn.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == "targets" }
                if (targetsPair != null) {
                    val strLits = collectStringLiterals(targetsPair.value)
                    for (lit in strLits) {
                        val raw = lit.value
                        val dotNormalized = raw.replace('/', '.').replace('$', '.')
                        if (dotNormalized.startsWith("net.minecraft.")) {
                            targetOwners.add(dotNormalized)
                            val mapped = table.mapClassJvm(raw.replace('/', '.'))
                            if (mapped != null && mapped != raw) {
                                val outVal = if (raw.contains('/')) mapped.replace('.', '/') else mapped
                                outStrings.add(PlannedMixinStringRename(lit, "@Mixin(targets)", raw, outVal))
                            }
                        }
                    }
                }
            }

            val mcTargets = targetOwners.filter { it.startsWith("net.minecraft.") }.distinct()
            if (mcTargets.isEmpty()) continue
            val targetPool = mcTargets.flatMap { listOf(it) + supertypes(it) }.distinct()

            // Map @Shadow fields
            for (fd in td.fields) {
                if (fd.annotations.none { it.nameAsString == "Shadow" }) continue
                for (v in fd.variables) {
                    val oldName = v.nameAsString
                    val mapped = targetPool.firstNotNullOfOrNull { owner -> table.resolveUniqueField(owner, oldName) }
                        ?: continue
                    if (mapped.yarnName != oldName) {
                        outShadowFields.add(PlannedShadowFieldRename(td, v, oldName, mapped.yarnName))
                    }
                }
            }

            // Map @Shadow methods, @Accessor, @Invoker, and injector annotations
            for (method in td.methods) {
                if (method.annotations.any { it.nameAsString == "Shadow" }) {
                    val oldName = method.nameAsString
                    val paramTypeFqns = method.parameters.mapNotNull { p ->
                        val t = p.type
                        if (t.isClassOrInterfaceType) resolveTypeFqn(t.asClassOrInterfaceType()) else t.asString()
                    }.takeIf { it.size == method.parameters.size }
                    val mapped = targetPool.firstNotNullOfOrNull { owner ->
                        table.resolveUniqueMethod(owner, oldName, method.parameters.size, emptyList(), paramTypeFqns)
                    }
                    if (mapped != null && mapped.yarnName != oldName) {
                        outShadowMethods.add(PlannedShadowMethodRename(td, method, oldName, mapped.yarnName, method.parameters.size))
                    }
                }

                for (ann in method.annotations) {
                    val annName = ann.nameAsString
                    when {
                        annName == "Accessor" -> {
                            val lit = singleOrValueStringLiteral(ann) ?: continue
                            val mapped = targetPool.firstNotNullOfOrNull { owner -> table.resolveUniqueField(owner, lit.value) }
                            if (mapped != null && mapped.yarnName != lit.value) {
                                outStrings.add(PlannedMixinStringRename(lit, "@Accessor", lit.value, mapped.yarnName))
                            }
                        }
                        annName == "Invoker" -> {
                            val lit = singleOrValueStringLiteral(ann) ?: continue
                            val mapped = mapMixinMethodTarget(lit.value, targetPool, table)
                            if (mapped != null && mapped != lit.value) {
                                outStrings.add(PlannedMixinStringRename(lit, "@Invoker", lit.value, mapped))
                            }
                        }
                        annName in injectorAnns -> {
                            val norm = ann.asNormalAnnotationExprOrNull() ?: continue
                            val methodPair = norm.pairs.firstOrNull { it.nameAsString == "method" }
                            if (methodPair != null) {
                                for (lit in collectStringLiterals(methodPair.value)) {
                                    val mapped = mapMixinMethodTarget(lit.value, targetPool, table)
                                    if (mapped != null && mapped != lit.value) {
                                        outStrings.add(PlannedMixinStringRename(lit, "@$annName(method)", lit.value, mapped))
                                    }
                                }
                            }
                            // Map ALL nested @At(target = "...") inside `at` and `slice` and verify against target Fabric SDK!
                            for (atAnn in norm.findAll(NormalAnnotationExpr::class.java)) {
                                if (atAnn.nameAsString != "At") continue
                                val targetPair = atAnn.pairs.firstOrNull { it.nameAsString == "target" } ?: continue
                                val lit = targetPair.value as? StringLiteralExpr ?: continue
                                val mapped = table.mapMixinMemberTarget(lit.value, supertypes)
                                val effectiveTarget = mapped ?: lit.value
                                if (targetIndex != null && effectiveTarget.startsWith("Lnet/minecraft/")) {
                                    val semi = effectiveTarget.indexOf(';')
                                    if (semi > 1) {
                                        val ownerInt = effectiveTarget.substring(1, semi)
                                        val rest = effectiveTarget.substring(semi + 1)
                                        val lp = rest.indexOf('(')
                                        val col = rest.indexOf(':')
                                        val missing = when {
                                            lp >= 0 -> {
                                                val mName = rest.substring(0, lp)
                                                val mDesc = rest.substring(lp)
                                                !targetIndex.hasMethod(ownerInt, mName, mDesc)
                                            }
                                            col >= 0 -> {
                                                val fName = rest.substring(0, col)
                                                val fDesc = rest.substring(col + 1)
                                                !targetIndex.hasField(ownerInt, fName, fDesc)
                                            }
                                            else -> false
                                        }
                                        if (missing) {
                                            val line = lit.begin.map { it.line }.orElse(1)
                                            refusals.add(
                                                RuleRefusal(
                                                    "neo2fabric.map.refuse-missing-mixin-target",
                                                    javaFile,
                                                    line,
                                                    "[MISSING_TARGET_SDK] Mixin @At target '${lit.value}' (mapped to '$effectiveTarget') does not exist in target Fabric 1.21.1 SDK (likely a NeoForge-patched signature)."
                                                )
                                            )
                                            continue
                                        }
                                    }
                                }
                                if (mapped != null && mapped != lit.value) {
                                    outStrings.add(PlannedMixinStringRename(lit, "@At(target)", lit.value, mapped))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun collectStringLiterals(expr: Expression): List<StringLiteralExpr> = when {
        expr is StringLiteralExpr -> listOf(expr)
        expr.isArrayInitializerExpr -> expr.asArrayInitializerExpr().values.filterIsInstance<StringLiteralExpr>()
        else -> emptyList()
    }

    private fun singleOrValueStringLiteral(ann: AnnotationExpr): StringLiteralExpr? = when {
        ann.isSingleMemberAnnotationExpr -> ann.asSingleMemberAnnotationExpr().memberValue as? StringLiteralExpr
        ann.isNormalAnnotationExpr -> ann.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr
        else -> null
    }

    private fun AnnotationExpr.asNormalAnnotationExprOrNull() =
        if (this.isNormalAnnotationExpr) this.asNormalAnnotationExpr() else null

    private fun extractMixinClassTargets(
        mixinAnn: AnnotationExpr,
        resolveTypeFqn: (ClassOrInterfaceType) -> String?,
    ): List<String> {
        val expr = when {
            mixinAnn.isSingleMemberAnnotationExpr -> mixinAnn.asSingleMemberAnnotationExpr().memberValue
            mixinAnn.isNormalAnnotationExpr -> mixinAnn.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == "value" }?.value
            else -> null
        } ?: return emptyList()
        val items = if (expr.isArrayInitializerExpr) expr.asArrayInitializerExpr().values else listOf(expr)
        return items.mapNotNull { item ->
            if (item.isClassExpr) {
                val t = item.asClassExpr().type as? ClassOrInterfaceType ?: return@mapNotNull null
                resolveTypeFqn(t)
            } else null
        }
    }

    private fun mapMixinMethodTarget(
        raw: String,
        targetPool: List<String>,
        table: NeoForgeToFabricSdkContext.MappingTable,
    ): String? {
        if (raw == "<clinit>" || raw == "<init>") return null
        val lparen = raw.indexOf('(')
        if (lparen < 0) {
            val mapped = targetPool.firstNotNullOfOrNull { owner ->
                table.resolveUniqueMethod(owner, raw, null)
            } ?: return null
            return mapped.yarnName
        }
        val methodName = raw.substring(0, lparen)
        val desc = raw.substring(lparen)
        val yarnDesc = table.mapDescriptor(desc)
        if (methodName == "<init>" || methodName == "<clinit>") {
            return "$methodName$yarnDesc"
        }
        val arity = NeoForgeToFabricSdkContext.MappingTable.countDescriptorParams(desc)
        val paramTypes = NeoForgeToFabricSdkContext.MappingTable.descriptorParamTypes(desc)
        val mapped = targetPool.firstNotNullOfOrNull { owner ->
            table.resolveUniqueMethod(owner, methodName, arity, emptyList(), paramTypes)
        }
        val yarnName = mapped?.yarnName ?: methodName
        return "$yarnName$yarnDesc"
    }
}
