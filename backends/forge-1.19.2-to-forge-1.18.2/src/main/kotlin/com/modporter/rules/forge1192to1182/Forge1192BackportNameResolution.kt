package com.modporter.rules.forge1192to1182

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.report.ReportPaths
import java.nio.file.Path

/**
 * Shared lexical-scope, ownership, and structured-refusal helper for Forge 1.19.2 -> 1.18.2.
 */
internal object Forge1192BackportNameResolution {
    const val CAT_SHADOWED_OWNER = "SHADOWED_OWNER"
    const val CAT_MISSING_TARGET_SDK = "MISSING_TARGET_SDK"
    const val CAT_AMBIGUOUS_TARGET = "AMBIGUOUS_TARGET"
    const val CAT_NON_LOSSLESS_FEATURE = "NON_LOSSLESS_FEATURE"
    const val CAT_UNSUPPORTED_LOADER_API = "UNSUPPORTED_LOADER_API"
    const val CAT_EVALUATION_ORDER_UNSAFE = "EVALUATION_ORDER_UNSAFE"

    fun lineOf(node: Node): Int = node.begin.map { it.line }.orElse(1)

    fun refusal(
        ruleId: String,
        file: Path,
        node: Node?,
        category: String,
        detail: String,
    ): RuleRefusal = RuleRefusal(
        ruleId = ruleId,
        file = Path.of(ReportPaths.file(file)),
        line = node?.let(::lineOf) ?: 1,
        reason = "[$category] " + ReportPaths.safe(detail),
    )

    fun refusalAtLine(
        ruleId: String,
        file: Path,
        line: Int,
        category: String,
        detail: String,
    ): RuleRefusal = RuleRefusal(
        ruleId = ruleId,
        file = Path.of(ReportPaths.file(file)),
        line = line,
        reason = "[$category] " + ReportPaths.safe(detail),
    )

    fun explicitImports(cu: CompilationUnit): Map<String, String> =
        cu.imports
            .filter { !it.isStatic && !it.isAsterisk }
            .associate { it.name.identifier to it.nameAsString }

    fun wildcardPackages(cu: CompilationUnit): Set<String> =
        cu.imports
            .filter { !it.isStatic && it.isAsterisk }
            .mapTo(linkedSetOf()) { it.nameAsString }

    fun isTypeShadowed(node: Node, simpleName: String): Boolean {
        var prev: Node = node
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            when (cur) {
                is TypeDeclaration<*> -> {
                    val inBody = cur.members.any { it === prev } ||
                        (cur is EnumDeclaration && cur.entries.any { it === prev })
                    if (inBody && cur.members.any { it is TypeDeclaration<*> && it.nameAsString == simpleName }) {
                        return true
                    }
                    if (cur.nameAsString == simpleName) return true
                    val tps = when (cur) {
                        is ClassOrInterfaceDeclaration -> cur.typeParameters
                        is RecordDeclaration -> cur.typeParameters
                        else -> emptyList()
                    }
                    if (tps.any { it.nameAsString == simpleName }) return true
                }
                is MethodDeclaration -> if (cur.typeParameters.any { it.nameAsString == simpleName }) return true
                is ConstructorDeclaration -> if (cur.typeParameters.any { it.nameAsString == simpleName }) return true
                is BlockStmt -> {
                    val idx = cur.statements.indexOfFirst { it === prev }
                    if (idx >= 0) {
                        for (i in idx downTo 0) {
                            val stmt = cur.statements[i]
                            if (stmt is LocalClassDeclarationStmt && stmt.classDeclaration.nameAsString == simpleName) {
                                return true
                            }
                        }
                    }
                }
            }
            prev = cur
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    fun isValueShadowed(node: Node, simpleName: String): Boolean {
        var prev: Node = node
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            when (cur) {
                is BlockStmt -> {
                    val idx = cur.statements.indexOfFirst { it === prev }
                    if (idx >= 0) {
                        for (i in idx downTo 0) {
                            val stmt = cur.statements[i]
                            if (stmt is ExpressionStmt && stmt.expression is VariableDeclarationExpr) {
                                val vde = stmt.expression as VariableDeclarationExpr
                                if (vde.variables.any { it.nameAsString == simpleName }) return true
                            }
                        }
                    }
                }
                is ForStmt -> if (cur.initialization.none { it === prev }) {
                    if (cur.initialization.filterIsInstance<VariableDeclarationExpr>()
                            .any { vde -> vde.variables.any { it.nameAsString == simpleName } }
                    ) return true
                }
                is ForEachStmt -> if (prev === cur.body && cur.variable.variables.any { it.nameAsString == simpleName }) return true
                is TryStmt -> if (prev === cur.tryBlock && cur.resources.filterIsInstance<VariableDeclarationExpr>()
                        .any { vde -> vde.variables.any { it.nameAsString == simpleName } }
                ) return true
                is CatchClause -> if (prev === cur.body && cur.parameter.nameAsString == simpleName) return true
                is LambdaExpr -> if (prev === cur.body && cur.parameters.any { it.nameAsString == simpleName }) return true
                is MethodDeclaration -> if (cur.body.orElse(null) === prev && cur.parameters.any { it.nameAsString == simpleName }) return true
                is ConstructorDeclaration -> if (cur.body === prev && cur.parameters.any { it.nameAsString == simpleName }) return true
                is TypeDeclaration<*> -> {
                    val inBody = cur.members.any { it === prev }
                    if (inBody && cur.members.filterIsInstance<FieldDeclaration>()
                            .any { fd -> fd.variables.any { it.nameAsString == simpleName } }
                    ) return true
                }
            }
            prev = cur
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    fun hasTopLevelOrImportCollision(
        cu: CompilationUnit,
        simpleName: String,
        targetFqn: String,
    ): Boolean {
        if (cu.types.any { it.nameAsString == simpleName }) return true
        if (cu.findAll(TypeDeclaration::class.java).any { it.nameAsString == simpleName }) return true
        return cu.imports.any {
            !it.isStatic && !it.isAsterisk && it.name.identifier == simpleName && it.nameAsString != targetFqn
        }
    }

    fun targetTypeRef(
        cu: CompilationUnit,
        fqn: String,
        neededImports: MutableSet<String>,
    ): String {
        val dotFqn = fqn.replace('$', '.')
        val simple = dotFqn.substringAfterLast('.')
        return if (hasTopLevelOrImportCollision(cu, simple, dotFqn)) {
            dotFqn
        } else {
            neededImports += dotFqn
            simple
        }
    }

    fun matchesTypeRef(
        rawName: String,
        fqn: String,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
    ): Boolean {
        val clean = rawName.substringBefore('<').trim()
        val dotFqn = fqn.replace('$', '.')
        if (clean == dotFqn) return true
        val simple = dotFqn.substringAfterLast('.')
        val pkg = dotFqn.substringBeforeLast('.', "")
        if (clean == simple) {
            if (explicitImports[simple] == dotFqn) return true
            if (pkg in wildcardPackages && simple !in explicitImports) return true
        }
        // Nested type form like Outer.Inner where Outer is imported
        if ('.' in clean && '$' in fqn) {
            val outerFqn = fqn.substringBefore('$')
            val innerSuffix = fqn.substringAfter('$').replace('$', '.')
            val outerSimple = outerFqn.substringAfterLast('.')
            if (clean == "$outerSimple.$innerSuffix") {
                if (explicitImports[outerSimple] == outerFqn) return true
                val outerPkg = outerFqn.substringBeforeLast('.', "")
                if (outerPkg in wildcardPackages && outerSimple !in explicitImports) return true
            }
        }
        return false
    }

    fun resolveTypeFqn(
        rawName: String,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        sdkContext: Forge1192BackportSdkContext,
    ): String? {
        val clean = rawName.substringBefore('<').trim()
        if (clean.isEmpty()) return null
        if ('.' !in clean) {
            explicitImports[clean]?.let { return it }
            for (pkg in wildcardPackages) {
                val cand = "$pkg.$clean"
                if (sdkContext.sourceIndex?.hasSourceOrBinary(cand) == true ||
                    sdkContext.targetIndex?.hasSourceOrBinary(cand) == true
                ) {
                    return cand
                }
            }
            val unitPkg = cu.packageDeclaration.orElse(null)?.nameAsString
            if (!unitPkg.isNullOrEmpty() && cu.types.any { it.nameAsString == clean }) {
                return "$unitPkg.$clean"
            }
            return null
        }
        val first = clean.substringBefore('.')
        val rest = clean.substringAfter('.')
        val importedFirst = explicitImports[first]
        if (importedFirst != null) {
            return "$importedFirst.$rest"
        }
        if (sdkContext.sourceIndex?.hasSourceOrBinary(clean) == true ||
            sdkContext.targetIndex?.hasSourceOrBinary(clean) == true
        ) {
            return clean
        }
        return clean
    }

    fun resolveExprTypeFqn(
        expr: Expression,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        sdkContext: Forge1192BackportSdkContext,
    ): String? {
        if (expr is EnclosedExpr) {
            return resolveExprTypeFqn(expr.inner, cu, explicitImports, wildcardPackages, sdkContext)
        }
        if (expr is CastExpr) {
            val cit = expr.type as? ClassOrInterfaceType ?: return null
            return resolveTypeFqn(cit.nameWithScope, cu, explicitImports, wildcardPackages, sdkContext)
        }
        if (expr is ObjectCreationExpr) {
            return resolveTypeFqn(expr.type.nameWithScope, cu, explicitImports, wildcardPackages, sdkContext)
        }
        if (expr is ThisExpr) {
            val enc = expr.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return null
            val pkg = cu.packageDeclaration.orElse(null)?.nameAsString
            return if (pkg.isNullOrEmpty()) enc.nameAsString else "$pkg.${enc.nameAsString}"
        }
        if (expr is SuperExpr) {
            val enc = expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
            val ext = enc.extendedTypes.firstOrNull() ?: return null
            return resolveTypeFqn(ext.nameWithScope, cu, explicitImports, wildcardPackages, sdkContext)
        }
        // Try JavaParser SymbolSolver first
        val solved = runCatching { expr.calculateResolvedType().describe().substringBefore('<') }.getOrNull()
        if (!solved.isNullOrBlank()) return solved

        // Lexical AST fallback for parameters, locals, and fields in the same CompilationUnit
        if (expr is NameExpr) {
            val name = expr.nameAsString
            findDeclaredTypeOfName(expr, name)?.let { raw ->
                return resolveTypeFqn(raw, cu, explicitImports, wildcardPackages, sdkContext)
            }
            // Check inherited fields on SDK superclasses of enclosing class
            val encCls = expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val srcIdx = sdkContext.sourceIndex
            if (encCls != null && srcIdx != null) {
                for (ext in encCls.extendedTypes) {
                    val parentFqn = resolveTypeFqn(ext.nameWithScope, cu, explicitImports, wildcardPackages, sdkContext) ?: continue
                    val bin = srcIdx.resolveBinaryName(parentFqn) ?: parentFqn
                    val fld = srcIdx.findField(bin, name)
                    if (fld != null && fld.desc.startsWith("L") && fld.desc.endsWith(";")) {
                        return fld.desc.substring(1, fld.desc.length - 1).replace('/', '.').replace('$', '.')
                    }
                }
            }
            resolveTypeFqn(name, cu, explicitImports, wildcardPackages, sdkContext)?.let { return it }
        }
        if (expr is FieldAccessExpr && expr.scope is ThisExpr) {
            val enc = expr.findAncestor(TypeDeclaration::class.java).orElse(null)
            val fieldType = enc?.fields?.flatMap { it.variables }
                ?.firstOrNull { it.nameAsString == expr.nameAsString }
                ?.typeAsString
            if (fieldType != null) {
                return resolveTypeFqn(fieldType, cu, explicitImports, wildcardPackages, sdkContext)
            }
        }
        if (expr is MethodCallExpr) {
            val scope = expr.scope.orElse(null)
            if (scope != null) {
                val scopeFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                val srcIdx = sdkContext.sourceIndex
                if (scopeFqn != null && srcIdx != null) {
                    val bin = srcIdx.resolveBinaryName(scopeFqn) ?: scopeFqn
                    val retDesc = srcIdx.findMethodByArity(bin, expr.nameAsString, expr.arguments.size)
                        .firstOrNull()?.returnType
                    if (retDesc != null && retDesc.startsWith("L") && retDesc.endsWith(";")) {
                        return retDesc.substring(1, retDesc.length - 1).replace('/', '.').replace('$', '.')
                    }
                }
            }
        }
        return null
    }

    private fun findDeclaredTypeOfName(node: Node, name: String): String? {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            when (cur) {
                is LambdaExpr -> {
                    cur.parameters.firstOrNull { it.nameAsString == name }?.let { p ->
                        val t = p.typeAsString
                        if (t.isNotBlank() && t != "var") return t
                    }
                }
                is MethodDeclaration -> {
                    cur.parameters.firstOrNull { it.nameAsString == name }?.let { return it.typeAsString }
                    cur.body.orElse(null)?.findAll(VariableDeclarator::class.java)
                        ?.firstOrNull { it.nameAsString == name }
                        ?.let { vd ->
                            val t = vd.typeAsString
                            if (t.isNotBlank() && t != "var") return t
                        }
                    cur.body.orElse(null)?.findAll(TypePatternExpr::class.java)
                        ?.firstOrNull { it.nameAsString == name }
                        ?.let { return it.typeAsString }
                }
                is ConstructorDeclaration -> {
                    cur.parameters.firstOrNull { it.nameAsString == name }?.let { return it.typeAsString }
                    cur.body.findAll(VariableDeclarator::class.java)
                        .firstOrNull { it.nameAsString == name }
                        ?.let { vd ->
                            val t = vd.typeAsString
                            if (t.isNotBlank() && t != "var") return t
                        }
                }
                is TypeDeclaration<*> -> {
                    cur.fields.flatMap { it.variables }
                        .firstOrNull { it.nameAsString == name }
                        ?.let { return it.typeAsString }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private val CANONICAL_SDK_PARENTS = mapOf(
        "net.minecraft.server.level.ServerPlayer" to "net.minecraft.world.entity.player.Player",
        "net.minecraft.client.player.LocalPlayer" to "net.minecraft.world.entity.player.Player",
        "net.minecraft.world.entity.player.Player" to "net.minecraft.world.entity.LivingEntity",
        "net.minecraft.world.entity.LivingEntity" to "net.minecraft.world.entity.Entity",
        "net.minecraftforge.client.model.BakedModelWrapper" to "net.minecraft.client.resources.model.BakedModel",
        "net.minecraftforge.client.model.IDynamicBakedModel" to "net.minecraft.client.resources.model.BakedModel",
        "net.minecraftforge.client.model.data.IDynamicBakedModel" to "net.minecraft.client.resources.model.BakedModel",
        "net.minecraftforge.client.event.RenderGuiOverlayEvent.Pre" to "net.minecraftforge.client.event.RenderGuiOverlayEvent",
        "net.minecraftforge.client.event.RenderGuiOverlayEvent.Post" to "net.minecraftforge.client.event.RenderGuiOverlayEvent",
        "net.minecraftforge.client.event.RenderGameOverlayEvent.PreLayer" to "net.minecraftforge.client.event.RenderGameOverlayEvent",
        "net.minecraftforge.client.event.RenderGameOverlayEvent.PostLayer" to "net.minecraftforge.client.event.RenderGameOverlayEvent",
    )

    fun isSubtypeOf(
        fqn: String?,
        ancestorFqn: String,
        sdkContext: Forge1192BackportSdkContext,
    ): Boolean {
        if (fqn == null) return false
        val clean = fqn.substringBefore('<').trim()
        val ancDot = ancestorFqn.replace('$', '.')
        if (clean == ancDot || clean == ancestorFqn) return true
        val srcIdx = sdkContext.sourceIndex
        if (srcIdx != null && srcIdx.isSubtype(clean, ancestorFqn)) return true
        val dstIdx = sdkContext.targetIndex
        if (dstIdx != null && dstIdx.isSubtype(clean, ancestorFqn)) return true
        var cur: String? = clean.replace('$', '.')
        while (cur != null) {
            cur = CANONICAL_SDK_PARENTS[cur]
            if (cur == ancDot || cur == ancestorFqn) return true
        }
        return false
    }

    fun isClassExtendingSdk(
        cls: ClassOrInterfaceDeclaration,
        ancestorFqn: String,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        sdkContext: Forge1192BackportSdkContext,
    ): Boolean {
        for (parent in cls.extendedTypes + cls.implementedTypes) {
            val pFqn = resolveTypeFqn(parent.nameWithScope, cu, explicitImports, wildcardPackages, sdkContext)
            if (isSubtypeOf(pFqn, ancestorFqn, sdkContext)) return true
            val mapped = pFqn?.let { sdkContext.mappings.mapClassName(it, sdkContext.targetIndex, dotInner = true) }
            if (isSubtypeOf(mapped, ancestorFqn, sdkContext)) return true
        }
        return false
    }
}
