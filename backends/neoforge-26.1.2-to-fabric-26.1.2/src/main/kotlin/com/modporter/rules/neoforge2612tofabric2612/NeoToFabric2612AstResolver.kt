package com.modporter.rules.neoforge2612tofabric2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * Deterministic, fail-closed JLS-accurate AST + SymbolSolver ownership resolver for
 * `neoforge@26.1.2 -> fabric@26.1.2`.
 * Resolves lexical scopes (local classes, type parameters, nested/enclosing/same-CU types,
 * declared variables/parameters/fields) BEFORE imports, same-package types, wildcard imports,
 * and `TypeSolver`, so shadowed user symbols are NEVER corrupted.
 */
internal class NeoToFabric2612AstResolver(
    private val cu: CompilationUnit,
    private val allTypes: Map<String, TypeDeclaration<*>>,
    private val symbolSolverActive: Boolean,
    private val knownTypeFqns: Set<String> = emptySet(),
    private val typeSolver: TypeSolver? = null,
    private val sdk: NeoToFabric2612SdkContext? = null,
) {
    val pkgName: String = cu.packageDeclaration.map { it.nameAsString }.orElse("")

    val explicitImports: Map<String, String> = buildMap {
        for (imp in cu.imports) {
            if (!imp.isStatic && !imp.isAsterisk) {
                val fqn = imp.nameAsString
                put(fqn.substringAfterLast('.'), fqn)
            }
        }
    }

    val wildcardPackages: List<String> = buildList {
        for (imp in cu.imports) {
            if (!imp.isStatic && imp.isAsterisk) {
                add(imp.nameAsString)
            }
        }
    }

    val staticImports: Map<String, String> = buildMap {
        for (imp in cu.imports) {
            if (imp.isStatic && !imp.isAsterisk) {
                val fqn = imp.nameAsString
                put(fqn.substringAfterLast('.'), fqn)
            }
        }
    }

    fun typeDeclFqn(td: TypeDeclaration<*>): String {
        val parts = mutableListOf(td.nameAsString)
        var parent = td.parentNode.orElse(null)
        while (parent != null) {
            if (parent is TypeDeclaration<*>) {
                parts.add(parent.nameAsString)
            } else if (parent is ObjectCreationExpr && parent.anonymousClassBody.isPresent) {
                parts.add("\$anon")
            }
            parent = parent.parentNode.orElse(null)
        }
        parts.reverse()
        val rel = parts.joinToString(".")
        return if (pkgName.isEmpty()) rel else "$pkgName.$rel"
    }

    private fun localTypeFqn(td: TypeDeclaration<*>): String {
        val line = td.begin.map { it.line }.orElse(0)
        val col = td.begin.map { it.column }.orElse(0)
        val prefix = if (pkgName.isEmpty()) "" else "$pkgName."
        return "${prefix}<local:${line}:${col}>.${td.nameAsString}"
    }

    private fun isKnownType(fqn: String): Boolean {
        val dot = fqn.replace('$', '.')
        if (dot in knownTypeFqns || fqn in knownTypeFqns || dot in allTypes) return true
        val solver = typeSolver ?: return false
        if (runCatching { solver.tryToSolveType(dot).isSolved }.getOrDefault(false)) return true
        if (fqn != dot && runCatching { solver.tryToSolveType(fqn).isSolved }.getOrDefault(false)) return true
        return false
    }

    private fun findLexicalType(simpleName: String, anchor: Node?): String? {
        if (anchor == null) return null
        var cur: Node? = anchor
        while (cur != null) {
            when (cur) {
                is BlockStmt -> {
                    val child = findChildContaining(cur, anchor)
                    for (stmt in cur.statements) {
                        if (child != null && stmt === child) break
                        if (stmt is LocalClassDeclarationStmt && stmt.classDeclaration.nameAsString == simpleName) {
                            return localTypeFqn(stmt.classDeclaration)
                        }
                    }
                }
                is SwitchEntry -> {
                    val child = findChildContaining(cur, anchor)
                    for (stmt in cur.statements) {
                        if (child != null && stmt === child) break
                        if (stmt is LocalClassDeclarationStmt && stmt.classDeclaration.nameAsString == simpleName) {
                            return localTypeFqn(stmt.classDeclaration)
                        }
                    }
                }
                is CallableDeclaration<*> -> {
                    if (cur.typeParameters.any { it.nameAsString == simpleName }) {
                        return "<typevar>:$simpleName"
                    }
                }
                is ObjectCreationExpr -> {
                    val body = cur.anonymousClassBody.orElse(null)
                    if (body != null) {
                        for (m in body) {
                            if (m is TypeDeclaration<*> && m.nameAsString == simpleName) {
                                return typeDeclFqn(m)
                            }
                        }
                    }
                }
                is TypeDeclaration<*> -> {
                    if (cur.nameAsString == simpleName) return typeDeclFqn(cur)
                    val nested = cur.members.filterIsInstance<TypeDeclaration<*>>()
                        .firstOrNull { it.nameAsString == simpleName }
                    if (nested != null) return typeDeclFqn(nested)
                    if (cur is ClassOrInterfaceDeclaration && cur.typeParameters.any { it.nameAsString == simpleName }) {
                        return "<typevar>:$simpleName"
                    }
                    if (cur is RecordDeclaration && cur.typeParameters.any { it.nameAsString == simpleName }) {
                        return "<typevar>:$simpleName"
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    fun extractTypeNameChain(type: ClassOrInterfaceType): String {
        val parts = mutableListOf(type.nameAsString)
        var s = type.scope.orElse(null)
        while (s != null) {
            parts.add(s.nameAsString)
            s = s.scope.orElse(null)
        }
        parts.reverse()
        return parts.joinToString(".")
    }

    fun extractQualifiedNameChain(expr: Expression): String? {
        val parts = mutableListOf<String>()
        var cur: Expression? = expr
        while (cur != null) {
            when (cur) {
                is FieldAccessExpr -> {
                    parts.add(cur.nameAsString)
                    cur = cur.scope
                }
                is NameExpr -> {
                    parts.add(cur.nameAsString)
                    cur = null
                }
                else -> return null
            }
        }
        parts.reverse()
        return parts.joinToString(".")
    }

    private fun rootNameExpr(expr: Expression): NameExpr? {
        var cur: Expression = expr
        while (cur is FieldAccessExpr) cur = cur.scope
        return cur as? NameExpr
    }

    fun resolveUnqualifiedType(simpleName: String, anchor: Node?): String? {
        findLexicalType(simpleName, anchor)?.let { return it }
        cu.types.firstOrNull { it.nameAsString == simpleName }?.let { return typeDeclFqn(it) }
        explicitImports[simpleName]?.let { return it }
        val samePkg = if (pkgName.isEmpty()) simpleName else "$pkgName.$simpleName"
        if (samePkg in allTypes) return samePkg
        val wildcardHits = wildcardPackages.map { "$it.$simpleName" }.filter { isKnownType(it) }.distinct()
        if (wildcardHits.size == 1) return wildcardHits.single()
        if (wildcardHits.size > 1) return "<ambiguous>:$simpleName"
        if (simpleName in JAVA_LANG_TYPES) return "java.lang.$simpleName"
        return null
    }

    fun resolveQualifiedTypeFqn(chain: String, anchor: Node?): String? {
        val clean = stripGenerics(chain).trim()
        if (!clean.contains('.')) return resolveUnqualifiedType(clean, anchor)
        val head = clean.substringBefore('.')
        val tail = clean.substringAfter('.')
        val headResolved = findLexicalType(head, anchor)
            ?: cu.types.firstOrNull { it.nameAsString == head }?.let { typeDeclFqn(it) }
            ?: explicitImports[head]
            ?: (if (pkgName.isEmpty()) head else "$pkgName.$head").takeIf { it in allTypes }
        if (headResolved != null && !headResolved.startsWith("<")) {
            val cand = "$headResolved.$tail"
            if (isKnownType(cand)) return cand
            val headTd = allTypes[headResolved]
            if (headTd != null) {
                var curTd: TypeDeclaration<*>? = headTd
                var ok = true
                for (seg in tail.split('.')) {
                    curTd = curTd?.members?.filterIsInstance<TypeDeclaration<*>>()
                        ?.firstOrNull { it.nameAsString == seg }
                    if (curTd == null) { ok = false; break }
                }
                if (ok) return cand
            }
            if (headResolved.startsWith("net.neoforged.") || headResolved.startsWith("net.minecraft.") || headResolved.startsWith("net.fabricmc.")) {
                return cand
            }
        }
        if (isKnownType(clean)) return clean
        if (clean.startsWith("net.neoforged.") || clean.startsWith("net.minecraft.") || clean.startsWith("net.fabricmc.")) {
            return clean
        }
        return null
    }

    fun resolveTypeFqn(type: Type): String? {
        if (type.isPrimitiveType) return type.asString()
        if (type.isVoidType) return "void"
        if (type !is ClassOrInterfaceType) return null
        val scope = type.scope.orElse(null)
        if (scope == null) {
            resolveUnqualifiedType(type.nameAsString, type)?.let { return it }
            if (symbolSolverActive) {
                runCatching { type.resolve().describe() }.getOrNull()?.let { desc ->
                    val clean = stripGenerics(desc)
                    if (clean.contains('.') || clean in PRIMITIVES) return clean
                }
            }
            return null
        }
        val chain = extractTypeNameChain(type)
        resolveQualifiedTypeFqn(chain, type)?.let { return it }
        if (symbolSolverActive) {
            runCatching { type.resolve().describe() }.getOrNull()?.let { desc ->
                val clean = stripGenerics(desc)
                if (clean.contains('.') || clean in PRIMITIVES) return clean
            }
        }
        return null
    }

    fun resolveStaticTypeExpr(expr: Expression): String? {
        return when (expr) {
            is TypeExpr -> resolveTypeFqn(expr.type)
            is NameExpr -> {
                if (findDeclaredVariableType(expr, expr.nameAsString) != null) return null
                resolveUnqualifiedType(expr.nameAsString, expr)
            }
            is FieldAccessExpr -> {
                val root = rootNameExpr(expr)
                if (root != null && findDeclaredVariableType(root, root.nameAsString) != null) return null
                val chain = extractQualifiedNameChain(expr) ?: return null
                resolveQualifiedTypeFqn(chain, expr)
            }
            else -> null
        }
    }

    /**
     * Checks whether [simpleName] at [anchor] is shadowed by a lexical/local/nested/same-package
     * non-NeoForge type when an explicit or wildcard NeoForge import is also present.
     */
    fun isShadowedNeoForgeType(simpleName: String, anchor: Node, expectedNeoFqn: String): Boolean {
        val resolved = resolveUnqualifiedType(simpleName, anchor)?.replace('$', '.') ?: return false
        if (resolved == expectedNeoFqn) return false
        val hasNeoImport = explicitImports[simpleName] == expectedNeoFqn ||
            wildcardPackages.any { "$it.$simpleName" == expectedNeoFqn }
        return hasNeoImport
    }

    fun resolveExprType(expr: Expression): String? {
        var precomputedScopeFqn: String? = null
        when (expr) {
            is EnclosedExpr -> return resolveExprType(expr.inner)
            is CastExpr -> return resolveTypeFqn(expr.type)
            is ObjectCreationExpr -> return resolveTypeFqn(expr.type)
            is ThisExpr -> {
                val td = findEnclosingType(expr) ?: return null
                return typeDeclFqn(td)
            }
            is SuperExpr -> {
                val td = findEnclosingType(expr) as? ClassOrInterfaceDeclaration ?: return null
                return td.extendedTypes.firstOrNull()?.let { resolveTypeFqn(it) }
            }
            is NameExpr -> {
                findDeclaredVariableType(expr, expr.nameAsString)?.let { return it }
                return resolveUnqualifiedType(expr.nameAsString, expr)
            }
            is FieldAccessExpr -> {
                val scopeFqn = resolveStaticTypeExpr(expr.scope)?.replace('$', '.')
                    ?: resolveExprType(expr.scope)?.replace('$', '.')
                precomputedScopeFqn = scopeFqn
                if (scopeFqn == "net.neoforged.neoforge.common.NeoForge" && expr.nameAsString == "EVENT_BUS") {
                    return "net.neoforged.bus.api.IEventBus"
                }
                if (scopeFqn == "net.neoforged.fml.config.ModConfig.Type" &&
                    expr.nameAsString in setOf("COMMON", "CLIENT", "SERVER", "STARTUP")
                ) {
                    return "net.neoforged.fml.config.ModConfig.Type"
                }
                if (scopeFqn != null) {
                    val targetTd = allTypes[scopeFqn]
                    val fieldVar = targetTd?.fields?.flatMap { it.variables }
                        ?.firstOrNull { it.nameAsString == expr.nameAsString }
                    if (fieldVar != null) {
                        val fieldCu = targetTd.findCompilationUnit().orElse(null)
                        val fieldResolver = if (fieldCu === cu) {
                            this
                        } else {
                            fieldCu?.let {
                                NeoToFabric2612AstResolver(it, allTypes, symbolSolverActive, knownTypeFqns, typeSolver, sdk)
                            }
                        }
                        fieldResolver?.resolveTypeFqn(fieldVar.type)?.replace('$', '.')?.let { return it }
                        val rawType = stripGenerics(fieldVar.type.asString()).trim()
                        if (rawType.contains('.')) return rawType
                    }
                }
                resolveStaticTypeExpr(expr)?.let { return it }
            }
            is MethodCallExpr -> {
                val scopeExpr = expr.scope.orElse(null)
                val scopeFqn = if (scopeExpr != null) {
                    resolveStaticTypeExpr(scopeExpr)?.replace('$', '.')
                        ?: resolveExprType(scopeExpr)?.replace('$', '.')
                } else {
                    val enc = findEnclosingType(expr) as? ClassOrInterfaceDeclaration
                    enc?.extendedTypes?.firstOrNull()?.let { resolveTypeFqn(it)?.replace('$', '.') }
                }
                precomputedScopeFqn = scopeFqn
                if (scopeFqn == "net.neoforged.fml.ModList" && expr.nameAsString == "get") {
                    return "net.neoforged.fml.ModList"
                }
                if (scopeFqn == "net.neoforged.fml.loading.FMLLoader" && expr.nameAsString == "getCurrent") {
                    return "net.neoforged.fml.loading.FMLLoader"
                }
                if (scopeFqn == "net.neoforged.fml.loading.FMLLoader" && expr.nameAsString == "getLoadingModList") {
                    return "net.neoforged.fml.loading.LoadingModList"
                }
            }
        }
        if (symbolSolverActive) {
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()?.let { desc ->
                val clean = stripGenerics(desc)
                if (clean.contains('.') || clean in PRIMITIVES) return clean
            }
        }
        if (sdk != null && sdk.hasTargetSdk() && precomputedScopeFqn != null &&
            (precomputedScopeFqn.startsWith("net.minecraft.") ||
                precomputedScopeFqn.startsWith("com.mojang.") ||
                precomputedScopeFqn.startsWith("net.neoforged."))
        ) {
            when (expr) {
                is FieldAccessExpr -> sdk.resolveJvmFieldType(precomputedScopeFqn, expr.nameAsString)?.let { return it }
                is MethodCallExpr -> sdk.resolveJvmMethodReturnType(precomputedScopeFqn, expr.nameAsString, expr.arguments.size)?.let { return it }
            }
        }
        return null
    }

    fun resolveExactMixinTargets(td: TypeDeclaration<*>): Set<String>? {
        val result = linkedSetOf<String>()
        var sawMixin = false
        for (ann in td.annotations) {
            if (ann.nameAsString != "Mixin" && ann.nameAsString != "org.spongepowered.asm.mixin.Mixin") continue
            sawMixin = true
            when (ann) {
                is SingleMemberAnnotationExpr -> {
                    if (!extractExactClassOrTarget(ann.memberValue, result, isTargets = false)) return null
                }
                is NormalAnnotationExpr -> {
                    var sawTargetAttr = false
                    for (pair in ann.pairs) {
                        when (pair.nameAsString) {
                            "value" -> {
                                sawTargetAttr = true
                                if (!extractExactClassOrTarget(pair.value, result, isTargets = false)) return null
                            }
                            "targets" -> {
                                sawTargetAttr = true
                                if (!extractExactClassOrTarget(pair.value, result, isTargets = true)) return null
                            }
                        }
                    }
                    if (!sawTargetAttr) return null
                }
                else -> return null
            }
        }
        return if (sawMixin && result.isNotEmpty()) result else null
    }

    private fun extractExactClassOrTarget(expr: Expression, out: MutableSet<String>, isTargets: Boolean): Boolean =
        when (expr) {
            is ArrayInitializerExpr -> expr.values.isNotEmpty() && expr.values.all { extractExactClassOrTarget(it, out, isTargets) }
            is ClassExpr -> {
                val fqn = resolveTypeFqn(expr.type)
                if (fqn.isNullOrBlank() || fqn.startsWith("<") || !fqn.contains('.')) false
                else {
                    out.add(fqn)
                    true
                }
            }
            is StringLiteralExpr -> {
                val norm = expr.value.trim().removePrefix("L").removeSuffix(";").replace('/', '.')
                if (!isTargets || norm.isEmpty() || !norm.matches(Regex("[A-Za-z0-9_.$]+"))) false
                else {
                    out.add(norm)
                    true
                }
            }
            else -> false
        }

    fun findDeclaredVariableType(anchor: Node, varName: String): String? {
        var cur: Node? = anchor
        while (cur != null) {
            when (cur) {
                is BlockStmt -> {
                    val anchorPos = findChildContaining(cur, anchor)
                    for (stmt in cur.statements) {
                        if (anchorPos != null && stmt === anchorPos) break
                        if (stmt.isExpressionStmt) {
                            val expr = stmt.asExpressionStmt().expression
                            if (expr is VariableDeclarationExpr) {
                                val v = expr.variables.firstOrNull { it.nameAsString == varName }
                                if (v != null) return resolveVarDeclType(v)
                            }
                        }
                    }
                }
                is ForEachStmt -> {
                    val v = cur.variable.variables.firstOrNull { it.nameAsString == varName }
                    if (v != null) return resolveVarDeclType(v)
                }
                is ForStmt -> {
                    for (init in cur.initialization) {
                        if (init is VariableDeclarationExpr) {
                            val v = init.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null) return resolveVarDeclType(v)
                        }
                    }
                }
                is IfStmt -> {
                    if (isAncestor(cur.thenStmt, anchor)) {
                        for (ioe in cur.condition.findAll(InstanceOfExpr::class.java)) {
                            val pat = ioe.pattern.orElse(null) as? TypePatternExpr ?: continue
                            if (pat.nameAsString == varName) {
                                return resolveTypeFqn(pat.type) ?: "<var>:$varName"
                            }
                        }
                    }
                }
                is TryStmt -> {
                    for (res in cur.resources) {
                        if (res is VariableDeclarationExpr) {
                            val v = res.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null) return resolveVarDeclType(v)
                        }
                    }
                    for (cc in cur.catchClauses) {
                        if (cc.parameter.nameAsString == varName && isAncestor(cc.body, anchor)) {
                            return resolveTypeFqn(cc.parameter.type) ?: "<var>:$varName"
                        }
                    }
                }
                is LambdaExpr -> {
                    val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (p != null) return resolveParamType(p)
                }
                is CallableDeclaration<*> -> {
                    val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (p != null) return resolveParamType(p)
                }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        val v = fd.variables.firstOrNull { it.nameAsString == varName }
                        if (v != null) return resolveVarDeclType(v)
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun resolveParamType(p: Parameter): String =
        if (p.type.isUnknownType) "<var>:${p.nameAsString}"
        else resolveTypeFqn(p.type) ?: "<var>:${p.nameAsString}"

    private fun resolveVarDeclType(v: VariableDeclarator): String {
        if (!v.type.isVarType) {
            resolveTypeFqn(v.type)?.let { return it }
        }
        v.initializer.orElse(null)?.let { init ->
            resolveExprType(init)?.let { return it }
        }
        return "<var>:${v.nameAsString}"
    }

    private fun findEnclosingType(node: Node): TypeDeclaration<*>? {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is TypeDeclaration<*>) return cur
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun findChildContaining(parent: Node, target: Node): Node? {
        var cur: Node? = target
        while (cur != null) {
            val p = cur.parentNode.orElse(null)
            if (p === parent) return cur
            cur = p
        }
        return null
    }

    private fun isAncestor(ancestor: Node, node: Node): Boolean {
        var cur: Node? = node
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    companion object {
        private val PRIMITIVES = setOf("boolean", "byte", "short", "char", "int", "long", "float", "double", "void")
        private val JAVA_LANG_TYPES = setOf(
            "Object", "String", "Class", "Enum", "Record", "System", "Math", "Thread", "Runnable",
            "Throwable", "Exception", "RuntimeException", "Error", "IllegalStateException",
            "IllegalArgumentException", "NullPointerException", "UnsupportedOperationException",
            "Boolean", "Byte", "Short", "Character", "Integer", "Long", "Float", "Double", "Void",
            "Number", "Iterable", "Comparable", "CharSequence", "StringBuilder", "StringBuffer",
            "Override", "Deprecated", "SuppressWarnings", "FunctionalInterface", "SafeVarargs",
        )

        fun stripGenerics(typeName: String): String {
            val sb = StringBuilder()
            var depth = 0
            for (ch in typeName) {
                when (ch) {
                    '<' -> depth++
                    '>' -> if (depth > 0) depth--
                    else -> if (depth == 0) sb.append(ch)
                }
            }
            return sb.toString().trim()
        }

        fun collectProjectTypes(parsed: Map<Path, CompilationUnit>): Map<String, TypeDeclaration<*>> {
            val map = linkedMapOf<String, TypeDeclaration<*>>()
            fun walk(pkg: String, prefix: String, td: TypeDeclaration<*>) {
                val rel = if (prefix.isEmpty()) td.nameAsString else "$prefix.${td.nameAsString}"
                val fqn = if (pkg.isEmpty()) rel else "$pkg.$rel"
                map[fqn] = td
                for (m in td.members.filterIsInstance<TypeDeclaration<*>>()) {
                    walk(pkg, rel, m)
                }
            }
            for (cu in parsed.values) {
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                for (td in cu.types) walk(pkg, "", td)
            }
            return map
        }

        fun isEvaluationOrderPure(expr: Expression): Boolean = when (expr) {
            is LiteralExpr, is NameExpr, is ThisExpr, is SuperExpr, is ClassExpr -> true
            is EnclosedExpr -> isEvaluationOrderPure(expr.inner)
            is FieldAccessExpr -> isEvaluationOrderPure(expr.scope)
            is CastExpr -> isEvaluationOrderPure(expr.expression)
            is UnaryExpr -> expr.operator !in setOf(
                UnaryExpr.Operator.PREFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT,
                UnaryExpr.Operator.POSTFIX_DECREMENT,
            ) && isEvaluationOrderPure(expr.expression)
            is BinaryExpr -> isEvaluationOrderPure(expr.left) && isEvaluationOrderPure(expr.right)
            is ConditionalExpr -> isEvaluationOrderPure(expr.condition) &&
                isEvaluationOrderPure(expr.thenExpr) && isEvaluationOrderPure(expr.elseExpr)
            is AssignExpr, is MethodCallExpr, is ObjectCreationExpr -> false
            else -> false
        }
    }
}
