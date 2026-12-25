package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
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
 * nested types, static nested receivers, methods, fields, `@Override` declarations, and
 * Mixin targets to Yarn 1.21.1 names strictly verified against the pinned SDK mapping join.
 *
 * Runs BEFORE `NeoForgeToFabricApiPass` (order 20) so `JavaSymbolSolver` operates on a 100%
 * pristine NeoForge + Mojang AST, and collects all member renames BEFORE mutating the AST so
 * chained expressions (e.g. `BlockBehaviour.Properties.of().strength(2.0f)`) resolve cleanly.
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

    private data class PlannedMixinRename(
        val node: StringLiteralExpr,
        val annName: String,
        val oldVal: String,
        val newVal: String,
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
            val staticImports = linkedMapOf<String, Pair<String, String>>() // member -> (ownerFqn, member)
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
                    // Check preceding local variable declarations in block scopes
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

            fun resolveExprOwner(expr: Expression?): String? {
                if (expr == null) return null
                resolveStaticTypeChain(expr)?.let { return it }
                val resolved = runCatching { expr.calculateResolvedType() }.getOrNull() ?: return null
                if (!resolved.isReferenceType) return null
                return resolved.asReferenceType().qualifiedName
            }

            fun enclosingMojangSupertypes(node: Node): List<String> {
                var cur: Node? = node.parentNode.orElse(null)
                while (true) {
                    val n = cur ?: break
                    if (n is ClassOrInterfaceDeclaration) {
                        val direct = (n.extendedTypes + n.implementedTypes)
                            .mapNotNull { resolveTypeFqn(it) }
                            .filter { it.startsWith("net.minecraft.") }
                        if (direct.isNotEmpty()) {
                            return direct.flatMap { listOf(it) + supertypes(it) }.distinct()
                        }
                    }
                    cur = n.parentNode.orElse(null)
                }
                return emptyList()
            }

            // =========================================================================
            // PHASE 1: READ-ONLY ANALYSIS ON PRISTINE MOJANG AST
            // Collect all method/field/ref/override/mixin renames BEFORE mutating any node,
            // so chained calls (e.g. Properties.of().strength(2f)) resolve cleanly!
            // =========================================================================

            val plannedMethods = mutableListOf<PlannedMethodRename>()
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val oldName = call.nameAsString
                val resolvedDecl = runCatching { call.resolve() }.getOrNull()
                val paramTypeFqns = resolvedDecl?.let { rd ->
                    runCatching {
                        (0 until rd.numberOfParams).map { idx -> rd.getParam(idx).type.erasure().describe().substringBefore('<') }
                    }.getOrNull()
                }
                val owner = resolveExprOwner(call.scope.orElse(null))
                    ?: resolvedDecl?.declaringType()?.qualifiedName
                    ?: (if (call.scope.isEmpty) staticImports[oldName]?.first else null)
                    ?: (if (call.scope.isEmpty) enclosingMojangSupertypes(call).firstOrNull() else null)
                    ?: continue
                if (!owner.startsWith("net.minecraft.")) continue
                val supers = if (call.scope.isEmpty && resolveExprOwner(null) == null && resolvedDecl == null) {
                    enclosingMojangSupertypes(call)
                } else {
                    supertypes(owner)
                }
                val mapped = table.resolveUniqueMethod(owner, oldName, call.arguments.size, supers, paramTypeFqns)
                    ?: continue
                if (mapped.yarnName != oldName) {
                    plannedMethods.add(PlannedMethodRename(call, owner, oldName, mapped.yarnName))
                }
            }

            val plannedFields = mutableListOf<PlannedFieldRename>()
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                // Do not treat nested static type references (e.g. BlockBehaviour.Properties) as fields
                if (resolveStaticTypeChain(fa) != null) continue
                val oldName = fa.nameAsString
                val owner = resolveExprOwner(fa.scope) ?: continue
                if (!owner.startsWith("net.minecraft.")) continue
                val mapped = table.resolveUniqueField(owner, oldName, supertypes(owner)) ?: continue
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
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val parentFqns = (td.extendedTypes + td.implementedTypes)
                    .mapNotNull { resolveTypeFqn(it) }
                    .filter { it.startsWith("net.minecraft.") }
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

            val plannedMixins = collectMixinTargetRenames(cu, table, ::resolveTypeFqn, ::supertypes)

            // Collect static nested FieldAccessExpr rewrites BEFORE mutating imports/names
            val plannedStaticNested = mutableListOf<Triple<FieldAccessExpr, String, String>>() // node, fullMoj, targetCode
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
            // PHASE 2: APPLY COLLECTED MEMBER & MIXIN RENAMES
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
            for (pmx in plannedMixins) {
                val line = pmx.node.begin.map { it.line }.orElse(1)
                pmx.node.setValue(pmx.newVal)
                fileChanged = true
                changes.add(Change(javaFile, line, "Map Mixin @${pmx.annName} method target to Yarn", pmx.oldVal, pmx.newVal, Confidence.HIGH, "neo2fabric.map.mixin-target"))
                accepted.add("neo2fabric.map.mixin-target")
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
                fa.replace(StaticJavaParser.parseExpression<Expression>(targetCode))
                fileChanged = true
                changes.add(Change(javaFile, line, "Map nested Mojang static class reference to Yarn", fullMoj, targetCode, Confidence.HIGH, "neo2fabric.map.class"))
                accepted.add("neo2fabric.map.class")
            }

            // Rewrite type usages referencing renamed imports, wildcard imports, nested Mojang types, or qualified net.minecraft.* names
            val typeNodes = cu.findAll(ClassOrInterfaceType::class.java)
                .sortedByDescending { it.nameWithScope.length }
            val rewrittenTypeNodes = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
            for (t in typeNodes) {
                if (t in rewrittenTypeNodes) continue
                val full = t.nameWithScope
                if (full.contains('.') && full.startsWith("net.minecraft.")) {
                    val yarnFqn = table.mapClass(full) ?: continue
                    if (yarnFqn != full) {
                        val line = t.begin.map { it.line }.orElse(1)
                        val parsed = StaticJavaParser.parseClassOrInterfaceType(yarnFqn)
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
                    // Handle imported outer + nested Mojang types e.g. Item.Properties -> Item.Settings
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
                            val parsed = StaticJavaParser.parseClassOrInterfaceType(newShort)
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
                        val parsed = StaticJavaParser.parseClassOrInterfaceType(yarnFqn)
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

            // Cover ClassExpr wrapping renamed simple types
            for (ce in cu.findAll(ClassExpr::class.java)) {
                val ct = ce.type as? ClassOrInterfaceType ?: continue
                val newSimple = simpleRenames[ct.nameAsString] ?: continue
                if (ct.scope.isEmpty && ct.nameAsString !in localTopLevelNames) {
                    ct.setName(newSimple)
                    fileChanged = true
                }
            }

            // Remove expanded Mojang wildcard imports & add explicit Yarn imports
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

    private fun collectMixinTargetRenames(
        cu: CompilationUnit,
        table: NeoForgeToFabricSdkContext.MappingTable,
        resolveTypeFqn: (ClassOrInterfaceType) -> String?,
        supertypes: (String) -> List<String>,
    ): List<PlannedMixinRename> {
        val out = mutableListOf<PlannedMixinRename>()
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixinAnn = td.annotations.firstOrNull { it.nameAsString == "Mixin" } ?: continue
            val targetOwners = extractMixinTargets(mixinAnn, resolveTypeFqn)
                .filter { it.startsWith("net.minecraft.") }
            if (targetOwners.isEmpty()) continue
            val targetPool = targetOwners.flatMap { listOf(it) + supertypes(it) }.distinct()

            for (method in td.findAll(MethodDeclaration::class.java)) {
                for (ann in method.annotations) {
                    if (ann.nameAsString !in setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyConstant", "ModifyVariable", "WrapOperation")) continue
                    val methodPair = ann.asNormalAnnotationExprOrNull()?.pairs?.firstOrNull { it.nameAsString == "method" } ?: continue
                    val lit = methodPair.value as? StringLiteralExpr ?: continue
                    val raw = lit.value
                    val mapped = mapMixinMethodTarget(raw, targetPool, table)
                    if (mapped != null && mapped != raw) {
                        out.add(PlannedMixinRename(lit, ann.nameAsString, raw, mapped))
                    }
                }
            }
        }
        return out
    }

    private fun AnnotationExpr.asNormalAnnotationExprOrNull() =
        if (this.isNormalAnnotationExpr) this.asNormalAnnotationExpr() else null

    private fun extractMixinTargets(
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
        val lparen = raw.indexOf('(')
        if (lparen < 0) {
            val mapped = targetPool.firstNotNullOfOrNull { owner ->
                table.resolveUniqueMethod(owner, raw, null)
            } ?: return null
            return mapped.yarnName
        }
        val methodName = raw.substring(0, lparen)
        val desc = raw.substring(lparen)
        val arity = NeoForgeToFabricSdkContext.MappingTable.countDescriptorParams(desc)
        val mapped = targetPool.firstNotNullOfOrNull { owner ->
            table.resolveUniqueMethod(owner, methodName, arity)
        }
        val yarnName = mapped?.yarnName ?: methodName
        val yarnDesc = table.mapDescriptor(desc)
        return "$yarnName$yarnDesc"
    }
}
