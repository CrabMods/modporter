package com.modporter.rules.fabric1201to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.BreakStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ContinueStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver

/**
 * JLS-accurate lexical type, nested-shadowing, and FQN symbol resolver for Fabric 1.20.1 -> 1.21.1.
 * Enforces exact lexical precedence (local class / type param / nested member / enclosing type /
 * same-CU top-level / explicit import / same-package / wildcard / java.lang) before falling back
 * to JavaSymbolSolver, and resolves unimported fully-qualified type chains.
 */
internal class Fabric1201AstResolver(
    private val cu: CompilationUnit,
    private val allTypes: Map<String, TypeDeclaration<*>>,
    private val knownTypeFqns: Set<String> = DEFAULT_KNOWN_TYPES,
    private val typeSolver: TypeSolver? = null,
    private val knownMethodReturnTypes: Map<Pair<String, String>, String> = YARN_METHOD_RETURNS,
    private val knownFieldTypes: Map<Pair<String, String>, String> = YARN_FIELD_TYPES,
    private val hierarchyParents: Map<String, Set<String>> = YARN_HIERARCHY,
    private val symbolSolverActive: Boolean = false,
    private val bytecodeIndex: Fabric1201SdkContext.BytecodeIndex? = null,
) {
    private val pkgName: String = cu.packageDeclaration.map { it.nameAsString }.orElse("")

    private val explicitImports: Map<String, String> = buildMap {
        for (imp in cu.imports) {
            if (!imp.isStatic && !imp.isAsterisk) {
                val fqn = imp.nameAsString
                put(fqn.substringAfterLast('.'), fqn)
            }
        }
    }

    private val wildcardPackages: List<String> = buildList {
        for (imp in cu.imports) {
            if (!imp.isStatic && imp.isAsterisk) {
                add(imp.nameAsString)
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
        val dollar = dot.replace('.', '$')
        if (dot in knownTypeFqns || fqn in knownTypeFqns || dot in allTypes || dot in hierarchyParents) return true
        val solver = typeSolver
        if (solver != null) {
            if (runCatching { solver.tryToSolveType(dot).isSolved }.getOrDefault(false)) return true
            if (dollar != dot && runCatching { solver.tryToSolveType(fqn).isSolved }.getOrDefault(false)) return true
        }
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
                    if (cur.nameAsString == simpleName) {
                        return typeDeclFqn(cur)
                    }
                    val nested = cur.members.filterIsInstance<TypeDeclaration<*>>()
                        .firstOrNull { it.nameAsString == simpleName }
                    if (nested != null) {
                        return typeDeclFqn(nested)
                    }
                    if (cur is ClassOrInterfaceDeclaration && cur.typeParameters.any { it.nameAsString == simpleName }) {
                        return "<typevar>:$simpleName"
                    }
                    if (cur is RecordDeclaration && cur.typeParameters.any { it.nameAsString == simpleName }) {
                        return "<typevar>:$simpleName"
                    }
                    if (cur is ClassOrInterfaceDeclaration) {
                        findInheritedMemberType(cur, simpleName)?.let { return it }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun findInheritedMemberType(td: ClassOrInterfaceDeclaration, simpleName: String, visited: MutableSet<String> = mutableSetOf()): String? {
        val selfFqn = typeDeclFqn(td)
        if (!visited.add(selfFqn)) return null
        val supers = td.extendedTypes + td.implementedTypes
        for (sup in supers) {
            val supName = stripGenerics(sup.nameAsString)
            val supFqn = explicitImports[supName]
                ?: (if (pkgName.isEmpty()) supName else "$pkgName.$supName").takeIf { it in allTypes }
                ?: continue
            if (simpleName == "Settings" && supFqn !in allTypes) {
                if (isSubtypeOrEqual(supFqn, setOf("net.minecraft.block.AbstractBlock"))) return "net.minecraft.block.AbstractBlock.Settings"
                if (isSubtypeOrEqual(supFqn, setOf("net.minecraft.item.Item"))) return "net.minecraft.item.Item.Settings"
            }
            val supTd = allTypes[supFqn] ?: continue
            val nested = supTd.members.filterIsInstance<TypeDeclaration<*>>()
                .firstOrNull { it.nameAsString == simpleName }
            if (nested != null) return "$supFqn.$simpleName"
            if (supTd is ClassOrInterfaceDeclaration) {
                findInheritedMemberType(supTd, simpleName, visited)?.let { return it }
            }
        }
        return null
    }

    fun resolveUnqualifiedType(simpleName: String, anchor: Node?): String? {
        findLexicalType(simpleName, anchor)?.let { return it }
        cu.types.firstOrNull { it.nameAsString == simpleName }?.let { return typeDeclFqn(it) }
        explicitImports[simpleName]?.let { return it }
        val samePkg = if (pkgName.isEmpty()) simpleName else "$pkgName.$simpleName"
        if (samePkg in allTypes) return samePkg
        for (wp in wildcardPackages) {
            val cand = "$wp.$simpleName"
            if (isKnownType(cand)) return cand
        }
        if (simpleName in JAVA_LANG_TYPES) return "java.lang.$simpleName"
        return null
    }

    fun resolveQualifiedTypeFqn(chain: String, anchor: Node?): String? {
        val clean = stripGenerics(chain).trim()
        if (!clean.contains('.')) return resolveUnqualifiedType(clean, anchor)
        val head = clean.substringBefore('.')
        val tail = clean.substringAfter('.')
        val headLex = findLexicalType(head, anchor)
            ?: cu.types.firstOrNull { it.nameAsString == head }?.let { typeDeclFqn(it) }
            ?: explicitImports[head]
            ?: (if (pkgName.isEmpty()) head else "$pkgName.$head").takeIf { it in allTypes }
        if (headLex != null && !headLex.startsWith("<typevar>:")) {
            val cand = "$headLex.$tail"
            if (isKnownType(cand) || cand in allTypes) return cand
            // Check nested member inside headLex if it's a project type
            val headTd = allTypes[headLex]
            if (headTd != null) {
                var curTd: TypeDeclaration<*>? = headTd
                var ok = true
                for (seg in tail.split('.')) {
                    curTd = curTd?.members?.filterIsInstance<TypeDeclaration<*>>()?.firstOrNull { it.nameAsString == seg }
                    if (curTd == null) { ok = false; break }
                }
                if (ok) return cand
            }
        }
        if (isKnownType(clean)) return clean
        return null
    }

    fun resolveTypeName(rawName: String, anchor: Node? = null): String? {
        val clean = stripGenerics(rawName).trim()
        if (clean.isEmpty()) return null
        return if (clean.contains('.')) resolveQualifiedTypeFqn(clean, anchor) else resolveUnqualifiedType(clean, anchor)
    }

    fun resolveTypeFqn(type: Type): String? {
        if (type.isPrimitiveType) return type.asString()
        if (type.isVoidType) return "void"
        if (type !is ClassOrInterfaceType) return null
        val name = type.nameAsString
        val scope = type.scope.orElse(null)
        if (scope == null) {
            resolveUnqualifiedType(name, type)?.let { return it }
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
        return chain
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
        while (cur is FieldAccessExpr) {
            cur = cur.scope
        }
        return cur as? NameExpr
    }

    fun resolveStaticTypeExpr(expr: Expression): String? {
        return when (expr) {
            is com.github.javaparser.ast.expr.TypeExpr -> resolveTypeFqn(expr.type)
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

    fun isSimpleNameSafeAt(
        anchor: Node,
        simpleName: String,
        expectedFqn: String,
        willImportTarget: Boolean = true,
        allowVarCollision: Boolean = true,
    ): Boolean {
        if (!allowVarCollision && findDeclaredVariableType(anchor, simpleName) != null) return false
        val resolved = resolveUnqualifiedType(simpleName, anchor)
        return when {
            resolved == expectedFqn -> true
            resolved != null -> false
            else -> willImportTarget
        }
    }

    fun resolveExprType(expr: Expression): String? {
        when (expr) {
            is EnclosedExpr -> return resolveExprType(expr.inner)
            is CastExpr -> return resolveTypeFqn(expr.type)
            is ObjectCreationExpr -> return resolveTypeFqn(expr.type)
            is ThisExpr -> {
                val td = findEnclosingType(expr) ?: return null
                return resolveMixinTargets(td).firstOrNull() ?: typeDeclFqn(td)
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
                resolveStaticTypeExpr(expr)?.let { return it }
                if (expr.scope is ThisExpr) {
                    findEnclosingType(expr)?.let { td ->
                        lookupFieldType(typeDeclFqn(td), expr.nameAsString)?.let { return it }
                    }
                }
                val scopeFqn = resolveExprType(expr.scope) ?: return null
                lookupFieldType(scopeFqn, expr.nameAsString)?.let { return it }
            }
            is MethodCallExpr -> {
                val scopeOpt = expr.scope
                val ownerFqn = if (scopeOpt.isPresent) {
                    resolveExprType(scopeOpt.get())
                } else {
                    val td = findEnclosingType(expr) ?: return null
                    resolveMixinTargets(td).firstOrNull() ?: typeDeclFqn(td)
                }
                if (ownerFqn != null) {
                    lookupMethodReturnType(ownerFqn, expr.nameAsString)?.let { return it }
                    if (expr.nameAsString == "get" && expr.arguments.size == 1 && scopeOpt.isPresent &&
                        (ownerFqn == "java.util.List" || ownerFqn == "java.util.ArrayList" || ownerFqn == "java.util.LinkedList")
                    ) {
                        resolveCollectionFirstTypeArg(scopeOpt.get())?.let { return it }
                    }
                }
            }
        }
        if (symbolSolverActive) {
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()?.let { desc ->
                val clean = stripGenerics(desc)
                if (clean.contains('.') || clean in PRIMITIVES) return clean
            }
        }
        return null
    }

    fun isSubtypeOrEqual(fqn: String, allowedOwners: Set<String>): Boolean {
        val clean = stripGenerics(fqn).replace('$', '.')
        if (clean in allowedOwners) return true
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(clean)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            if (cur in allowedOwners) return true
            hierarchyParents[cur]?.forEach { queue.add(it) }
            bytecodeIndex?.directParents(cur)?.forEach { queue.add(it) }
            val td = allTypes[cur]
            if (td is ClassOrInterfaceDeclaration) {
                val isSameCu = td.findCompilationUnit().orElse(null) == cu
                for (ext in td.extendedTypes) {
                    val parent = if (isSameCu) resolveTypeFqn(ext) else resolveAcrossProject(td, ext.nameAsString)
                    if (parent != null) queue.add(parent)
                }
                for (impl in td.implementedTypes) {
                    val parent = if (isSameCu) resolveTypeFqn(impl) else resolveAcrossProject(td, impl.nameAsString)
                    if (parent != null) queue.add(parent)
                }
            }
        }
        return false
    }

    private fun resolveAcrossProject(td: TypeDeclaration<*>, rawName: String): String? {
        val otherCu = td.findCompilationUnit().orElse(null) ?: return null
        val otherPkg = otherCu.packageDeclaration.map { it.nameAsString }.orElse("")
        val clean = stripGenerics(rawName)
        if (clean.contains('.')) return clean
        otherCu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$clean") }
            ?.let { return it.nameAsString }
        val samePkg = if (otherPkg.isEmpty()) clean else "$otherPkg.$clean"
        if (samePkg in allTypes) return samePkg
        for (imp in otherCu.imports) {
            if (!imp.isStatic && imp.isAsterisk) {
                val cand = "${imp.nameAsString}.$clean"
                if (cand in allTypes || isKnownType(cand)) return cand
            }
        }
        if (clean in JAVA_LANG_TYPES) return "java.lang.$clean"
        return null
    }

    fun resolveMixinTargets(td: TypeDeclaration<*>): Set<String> {
        val result = linkedSetOf<String>()
        for (ann in td.annotations) {
            if (ann.nameAsString != "Mixin" && ann.nameAsString != "org.spongepowered.asm.mixin.Mixin") continue
            when (ann) {
                is SingleMemberAnnotationExpr -> extractClassOrTarget(ann.memberValue, result, isTargets = false)
                is NormalAnnotationExpr -> {
                    for (pair in ann.pairs) {
                        when (pair.nameAsString) {
                            "value" -> extractClassOrTarget(pair.value, result, isTargets = false)
                            "targets" -> extractClassOrTarget(pair.value, result, isTargets = true)
                        }
                    }
                }
            }
        }
        return result
    }

    private fun extractClassOrTarget(expr: Expression, out: MutableSet<String>, isTargets: Boolean) {
        when (expr) {
            is ArrayInitializerExpr -> expr.values.forEach { extractClassOrTarget(it, out, isTargets) }
            is ClassExpr -> resolveTypeFqn(expr.type)?.let { out.add(it) }
            is StringLiteralExpr -> if (isTargets) out.add(expr.value.replace('/', '.'))
            else -> Unit
        }
    }

    /**
     * Strict fail-closed variant of [resolveMixinTargets]: returns `null` if `@Mixin` is missing,
     * empty, or contains ANY unresolvable `ClassExpr`, blank/malformed target string, or
     * non-literal element (never silently drops unproven targets).
     */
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
                if (fqn.isNullOrBlank() || fqn.startsWith("<typevar>:") || !fqn.contains('.')) false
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

    private fun lookupFieldType(ownerFqn: String, fieldName: String): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(stripGenerics(ownerFqn).replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            knownFieldTypes[cur to fieldName]?.let { return it }
            allTypes[cur]?.let { td ->
                for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                    val v = fd.variables.firstOrNull { it.nameAsString == fieldName } ?: continue
                    return if (td.findCompilationUnit().orElse(null) == cu) resolveTypeFqn(v.type)
                    else resolveAcrossProject(td, v.type.asString())
                }
            }
            hierarchyParents[cur]?.forEach { queue.add(it) }
        }
        return null
    }

    private fun lookupMethodReturnType(ownerFqn: String, methodName: String): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(stripGenerics(ownerFqn).replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            knownMethodReturnTypes[cur to methodName]?.let { return it }
            allTypes[cur]?.let { td ->
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.nameAsString == methodName) {
                        return if (td.findCompilationUnit().orElse(null) == cu) resolveTypeFqn(md.type)
                        else resolveAcrossProject(td, md.type.asString())
                    }
                }
            }
            hierarchyParents[cur]?.forEach { queue.add(it) }
        }
        return null
    }

    private fun findEnclosingType(node: Node): TypeDeclaration<*>? {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is TypeDeclaration<*>) return cur
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun findDeclaredVariableType(anchor: Node, varName: String): String? {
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
                        } else if (stmt is IfStmt && stmt.elseStmt.isEmpty && definitelyExits(stmt.thenStmt)) {
                            // JLS §6.3.1.6 guard-clause flow scoping: if (!(x instanceof T v)) return;
                            val pat = findNegatedGuardPattern(stmt.condition, varName)
                            if (pat != null) return resolveTypeFqn(pat.type)
                        }
                    }
                }
                is ForEachStmt -> {
                    val v = cur.variableDeclarator
                    if (v.nameAsString == varName) return resolveVarDeclType(v)
                }
                is ForStmt -> {
                    for (init in cur.initialization) {
                        if (init is VariableDeclarationExpr) {
                            val v = init.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null) return resolveVarDeclType(v)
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
                }
                is CatchClause -> {
                    if (cur.parameter.nameAsString == varName) return resolveTypeFqn(cur.parameter.type)
                }
                is IfStmt -> {
                    val pat = cur.condition.findAll(TypePatternExpr::class.java).firstOrNull { it.nameAsString == varName }
                    if (pat != null) return resolveTypeFqn(pat.type)
                }
                is BinaryExpr -> {
                    if (cur.operator == BinaryExpr.Operator.AND) {
                        val pat = cur.left.findAll(TypePatternExpr::class.java).firstOrNull { it.nameAsString == varName }
                        if (pat != null) return resolveTypeFqn(pat.type)
                    }
                }
                is SwitchEntry -> {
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
                is CallableDeclaration<*> -> {
                    val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (p != null) return resolveTypeFqn(p.type)
                }
                is LambdaExpr -> {
                    val idx = cur.parameters.indexOfFirst { it.nameAsString == varName }
                    if (idx >= 0) {
                        val p = cur.parameters[idx]
                        return if (!p.type.isUnknownType) {
                            resolveTypeFqn(p.type)
                        } else {
                            resolveLambdaParamType(cur, idx)
                        }
                    }
                }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        val v = fd.variables.firstOrNull { it.nameAsString == varName }
                        if (v != null) return resolveVarDeclType(v)
                    }
                    for (tgt in resolveMixinTargets(cur)) {
                        lookupFieldType(tgt, varName)?.let { return it }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun resolveVarDeclType(v: VariableDeclarator): String? {
        if (v.type.isVarType) {
            return v.initializer.orElse(null)?.let { resolveExprType(it) }
        }
        return resolveTypeFqn(v.type)
    }

    /**
     * Infers the FQN of an untyped lambda parameter from its enclosing functional-interface target
     * (assignment, variable declaration, cast, or Map<K, V>.put / defaultReturnValue), verified
     * against either the paired SDK bytecode index or verified Yarn SAM signatures.
     */
    fun resolveLambdaFunctionalInterface(lambda: LambdaExpr): String? {
        var child: Node = lambda
        var parent: Node? = lambda.parentNode.orElse(null)
        while (parent is EnclosedExpr) {
            child = parent
            parent = parent.parentNode.orElse(null)
        }
        return when (parent) {
            is AssignExpr -> if (parent.value === child) resolveExprType(parent.target)?.replace('$', '.') else null
            is VariableDeclarator -> if (parent.initializer.orElse(null) === child) resolveVarDeclType(parent)?.replace('$', '.') else null
            is CastExpr -> if (parent.expression === child) resolveTypeFqn(parent.type)?.replace('$', '.') else null
            is MethodCallExpr -> {
                val argIdx = parent.arguments.indexOfFirst { it === child }
                if (argIdx < 0) return null
                // Map.put(k, v) / Object2ObjectOpenHashMap.defaultReturnValue(v)
                if ((parent.nameAsString == "defaultReturnValue" && argIdx == 0) ||
                    (parent.nameAsString == "put" && argIdx == 1)
                ) {
                    val mapScope = parent.scope.orElse(null)
                    val mapRawType = mapScope?.let { resolveMapValueTypeArg(it) }
                    if (mapRawType != null) return mapRawType
                }
                // Fabric Event.register(listener)
                if (parent.nameAsString == "register" && argIdx == 0) {
                    val sc = parent.scope.orElse(null)
                    if (sc is FieldAccessExpr && sc.nameAsString == "EVENT") {
                        val owner = resolveStaticTypeExpr(sc.scope)?.replace('$', '.')
                        if (owner != null) return owner
                    }
                }
                null
            }
            else -> null
        }
    }

    private fun resolveMapValueTypeArg(mapExpr: Expression): String? {
        // Walk up enclosing MethodDeclaration return type or FieldDeclaration/VariableDeclarator generic args
        if (mapExpr is NameExpr) {
            val varName = mapExpr.nameAsString
            var cur: Node? = mapExpr.parentNode.orElse(null)
            while (cur != null) {
                when (cur) {
                    is BlockStmt -> {
                        for (stmt in cur.statements) {
                            if (stmt.isExpressionStmt) {
                                val e = stmt.asExpressionStmt().expression
                                if (e is VariableDeclarationExpr) {
                                    val v = e.variables.firstOrNull { it.nameAsString == varName }
                                    if (v != null) return extractLastTypeArgFqn(v.type)
                                }
                            }
                        }
                    }
                    is CallableDeclaration<*> -> {
                        val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                        if (p != null) return extractLastTypeArgFqn(p.type)
                    }
                    is LambdaExpr -> {
                        val idx = cur.parameters.indexOfFirst { it.nameAsString == varName }
                        if (idx == 0) {
                            // e.g. Util.make(new Object2ObjectOpenHashMap<>(), (map) -> { map.defaultReturnValue(...); })
                            val outerCall = cur.parentNode.orElse(null) as? MethodCallExpr
                            if (outerCall != null && outerCall.nameAsString == "make" && outerCall.arguments.size == 2) {
                                val arg0 = outerCall.getArgument(0)
                                if (arg0 is ObjectCreationExpr) {
                                    extractLastTypeArgFqn(arg0.type)?.let { return it }
                                }
                                val retMethod = outerCall.findAncestor(MethodDeclaration::class.java).orElse(null)
                                if (retMethod != null) {
                                    extractLastTypeArgFqn(retMethod.type)?.let { return it }
                                }
                            }
                        }
                    }
                    is TypeDeclaration<*> -> {
                        for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                            val v = fd.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null) return extractLastTypeArgFqn(v.type)
                        }
                    }
                }
                cur = cur.parentNode.orElse(null)
            }
        }
        return null
    }

    private fun extractLastTypeArgFqn(type: Type): String? {
        val cit = type as? ClassOrInterfaceType ?: return null
        val args = cit.typeArguments.orElse(null) ?: return null
        if (args.isEmpty()) return null
        return resolveTypeFqn(args.last())?.replace('$', '.')
    }

    private fun extractFirstTypeArgFqn(type: Type): String? {
        val cit = type as? ClassOrInterfaceType ?: return null
        val args = cit.typeArguments.orElse(null) ?: return null
        if (args.isEmpty()) return null
        return resolveTypeFqn(args.first())?.replace('$', '.')
    }

    private fun resolveCollectionFirstTypeArg(expr: Expression): String? {
        var curExpr = expr
        while (curExpr is EnclosedExpr) curExpr = curExpr.inner
        val varName = when (curExpr) {
            is NameExpr -> curExpr.nameAsString
            is FieldAccessExpr -> if (curExpr.scope is ThisExpr) curExpr.nameAsString else return null
            else -> return null
        }
        var cur: Node? = expr.parentNode.orElse(null)
        while (cur != null) {
            when (cur) {
                is BlockStmt -> {
                    for (stmt in cur.statements) {
                        if (stmt.isExpressionStmt) {
                            val e = stmt.asExpressionStmt().expression
                            if (e is VariableDeclarationExpr) {
                                val v = e.variables.firstOrNull { it.nameAsString == varName }
                                if (v != null) return extractFirstTypeArgFqn(v.type)
                            }
                        }
                    }
                }
                is CallableDeclaration<*> -> {
                    val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (p != null) return extractFirstTypeArgFqn(p.type)
                }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        val v = fd.variables.firstOrNull { it.nameAsString == varName }
                        if (v != null) return extractFirstTypeArgFqn(v.type)
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun definitelyExits(stmt: Statement): Boolean = when (stmt) {
        is ReturnStmt, is ThrowStmt, is BreakStmt, is ContinueStmt -> true
        is BlockStmt -> stmt.statements.lastOrNull()?.let { definitelyExits(it) } == true
        else -> false
    }

    private fun findNegatedGuardPattern(cond: Expression, varName: String): TypePatternExpr? {
        var cur = cond
        while (cur is EnclosedExpr) cur = cur.inner
        if (cur is UnaryExpr && cur.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
            return cur.expression.findAll(TypePatternExpr::class.java).firstOrNull { it.nameAsString == varName }
        }
        return null
    }

    private fun resolveLambdaParamType(lambda: LambdaExpr, paramIdx: Int): String? {
        val fiFqn = resolveLambdaFunctionalInterface(lambda)
        if (fiFqn != null) {
            YARN_SAM_PARAMS[fiFqn]?.getOrNull(paramIdx)?.let { return it }
            val ct = bytecodeIndex?.getClass(fiFqn)
            if (ct != null) {
                val objectMethods = setOf("equals", "hashCode", "toString")
                val abstractMethods = runCatching {
                    ct.methods.filter { m ->
                        javassist.Modifier.isAbstract(m.modifiers) && m.name !in objectMethods
                    }
                }.getOrNull().orEmpty()
                if (abstractMethods.size == 1) {
                    val params = runCatching { abstractMethods[0].parameterTypes }.getOrNull()
                    params?.getOrNull(paramIdx)?.name?.replace('$', '.')?.let { return it }
                }
            }
        }
        // Generic Registry<T>/TagKey<T> -> 1-param functional-interface unification against declared method signatures
        if (lambda.parameters.size == 1 && paramIdx == 0) {
            inferGenericRegistryLambdaParamType(lambda)?.let { return it }
        }
        if (symbolSolverActive) {
            runCatching { lambda.parameters[paramIdx].resolve().type.describe() }.getOrNull()?.let { desc ->
                val clean = stripGenerics(desc).replace('$', '.')
                if (clean.contains('.')) return clean
            }
        }
        return null
    }

    private fun inferGenericRegistryLambdaParamType(lambda: LambdaExpr): String? {
        var child: Node = lambda
        var parent: Node? = lambda.parentNode.orElse(null)
        while (parent is EnclosedExpr) {
            child = parent
            parent = parent.parentNode.orElse(null)
        }
        val mc = parent as? MethodCallExpr ?: return null
        val argIdx = mc.arguments.indexOfFirst { it === child }
        if (argIdx < 0) return null
        val ownerFqn = mc.scope.orElse(null)?.let { sc ->
            resolveStaticTypeExpr(sc) ?: resolveExprType(sc)
        }?.replace('$', '.') ?: findEnclosingType(mc)?.let { typeDeclFqn(it) } ?: return null
        val ownerTd = allTypes[ownerFqn] ?: return null
        val candidates = ownerTd.members.filterIsInstance<MethodDeclaration>().filter { md ->
            md.nameAsString == mc.nameAsString && md.parameters.size == mc.arguments.size
        }
        val singleArgFiNames = setOf("Predicate", "Consumer", "Function", "UnaryOperator")
        val registryContainerNames = setOf("Registry", "DefaultedRegistry", "RegistryKey", "TagKey")
        val bindings = linkedSetOf<String>()
        for (md in candidates) {
            val tpNames = md.typeParameters.map { it.nameAsString }.toSet()
            if (tpNames.isEmpty()) continue
            val lambdaParamType = md.parameters[argIdx].type as? ClassOrInterfaceType ?: continue
            if (lambdaParamType.nameAsString !in singleArgFiNames) continue
            val fiArgs = lambdaParamType.typeArguments.orElse(null) ?: continue
            val boundTp = (fiArgs.firstOrNull() as? ClassOrInterfaceType)?.takeIf { it.scope.isEmpty && it.nameAsString in tpNames }?.nameAsString
                ?: continue
            for (j in md.parameters.indices) {
                if (j == argIdx) continue
                val pt = md.parameters[j].type as? ClassOrInterfaceType ?: continue
                if (pt.nameAsString !in registryContainerNames) continue
                val ptArgs = pt.typeArguments.orElse(null) ?: continue
                val refTp = (ptArgs.firstOrNull() as? ClassOrInterfaceType)?.takeIf { it.scope.isEmpty }?.nameAsString
                if (refTp != boundTp) continue
                val elemFqn = resolveRegistryElementType(mc.arguments[j]) ?: continue
                bindings.add(elemFqn)
            }
        }
        return bindings.singleOrNull()
    }

    private fun resolveRegistryElementType(expr: Expression): String? {
        var cur = expr
        while (cur is EnclosedExpr) cur = cur.inner
        val regFieldMap = mapOf(
            "ITEM" to "net.minecraft.item.Item",
            "BLOCK" to "net.minecraft.block.Block",
            "ENTITY_TYPE" to "net.minecraft.entity.EntityType",
            "FLUID" to "net.minecraft.fluid.Fluid",
            "STATUS_EFFECT" to "net.minecraft.entity.effect.StatusEffect",
            "BLOCK_ENTITY_TYPE" to "net.minecraft.block.entity.BlockEntityType",
            "POTION" to "net.minecraft.potion.Potion",
            "ENCHANTMENT" to "net.minecraft.enchantment.Enchantment",
            "SOUND_EVENT" to "net.minecraft.sound.SoundEvent",
        )
        if (cur is FieldAccessExpr) {
            val scFqn = resolveStaticTypeExpr(cur.scope)?.replace('$', '.')
            if (scFqn == "net.minecraft.registry.Registries" || scFqn == "net.minecraft.registry.RegistryKeys") {
                return regFieldMap[cur.nameAsString]
            }
        }
        if (cur is MethodCallExpr && cur.nameAsString == "of" && cur.arguments.size == 2) {
            val scFqn = cur.scope.orElse(null)?.let { resolveStaticTypeExpr(it)?.replace('$', '.') }
            if (scFqn == "net.minecraft.registry.tag.TagKey") {
                return resolveRegistryElementType(cur.getArgument(0))
            }
        }
        return null
    }

    private fun findChildContaining(parent: Node, descendant: Node): Node? {
        var cur: Node? = descendant
        while (cur != null && cur.parentNode.orElse(null) !== parent) {
            cur = cur.parentNode.orElse(null)
        }
        return cur
    }

    fun buildQualifiedType(fqn: String, original: ClassOrInterfaceType? = null): ClassOrInterfaceType {
        val parts = fqn.replace('$', '.').split('.')
        var current: ClassOrInterfaceType? = null
        for (part in parts) {
            current = ClassOrInterfaceType(current, part)
        }
        if (original != null) {
            original.typeArguments.ifPresent { args ->
                current!!.setTypeArguments(NodeList(args.map { it.clone() }))
            }
            original.annotations.forEach { ann ->
                current!!.addAnnotation(ann.clone())
            }
        }
        return current!!
    }

    fun buildQualifiedExpr(fqn: String): Expression {
        val parts = fqn.replace('$', '.').split('.')
        var current: Expression = NameExpr(parts[0])
        for (i in 1 until parts.size) {
            current = FieldAccessExpr(current, parts[i])
        }
        return current
    }

    private fun isTypeSafeToShorten(anchor: Node, targetFqn: String, importedTargets: Set<String>): Boolean {
        val parts = targetFqn.replace('$', '.').split('.')
        val willImport = targetFqn in importedTargets
        // Check if targetFqn itself is directly imported
        if (willImport) {
            return isSimpleNameSafeAt(anchor, parts.last(), targetFqn, willImportTarget = true, allowVarCollision = true)
        }
        return false
    }

    private fun rewriteTypeNode(
        t: ClassOrInterfaceType,
        fqnRenameMap: Map<String, String>,
        importedTargets: Set<String>,
        onRewrite: (String, String, Int) -> Unit,
    ): Int {
        // Resolve BEFORE mutating children/scopes so lexical lookup uses original names
        val resolved = resolveTypeFqn(t)?.replace('$', '.')
        val targetFqn = if (resolved != null) fqnRenameMap[resolved]?.takeIf { it != resolved } else null
        var count = 0
        // Rewrite type arguments & annotations bottom-up FIRST so inner generic types are never orphaned!
        t.typeArguments.ifPresent { args ->
            for (arg in args.toList()) {
                if (arg is ClassOrInterfaceType) {
                    count += rewriteTypeNode(arg, fqnRenameMap, importedTargets, onRewrite)
                } else {
                    val directInners = arg.findAll(ClassOrInterfaceType::class.java).filter { inner ->
                        val p = inner.parentNode.orElse(null)
                        if (p is ClassOrInterfaceType && p.scope.orElse(null) === inner) return@filter false
                        var anc = p
                        while (anc != null && anc !== arg) {
                            if (anc is ClassOrInterfaceType) return@filter false
                            anc = anc.parentNode.orElse(null)
                        }
                        true
                    }
                    for (inner in directInners) {
                        count += rewriteTypeNode(inner, fqnRenameMap, importedTargets, onRewrite)
                    }
                }
            }
        }
        if (targetFqn != null && resolved != null) {
            val line = t.begin.map { it.line }.orElse(1)
            val wasQualified = t.scope.isPresent
            val targetSimple = targetFqn.substringAfterLast('.')
            // Handle nested class imported via outer class (e.g. CustomPayload.Id -> CustomPacketPayload.Type)
            val targetOuterFqn = targetFqn.substringBeforeLast('.', "")
            val outerImported = targetOuterFqn.isNotEmpty() && targetOuterFqn in importedTargets
            val replacement = if (wasQualified && outerImported && isSimpleNameSafeAt(t, targetOuterFqn.substringAfterLast('.'), targetOuterFqn, willImportTarget = true, allowVarCollision = true)) {
                ClassOrInterfaceType(ClassOrInterfaceType(null, targetOuterFqn.substringAfterLast('.')), targetSimple).apply {
                    t.typeArguments.ifPresent { args -> setTypeArguments(NodeList(args.map { it.clone() })) }
                    t.annotations.forEach { ann -> addAnnotation(ann.clone()) }
                }
            } else if (!wasQualified && isTypeSafeToShorten(t, targetFqn, importedTargets)) {
                ClassOrInterfaceType(null, targetSimple).apply {
                    t.typeArguments.ifPresent { args -> setTypeArguments(NodeList(args.map { it.clone() })) }
                    t.annotations.forEach { ann -> addAnnotation(ann.clone()) }
                }
            } else {
                buildQualifiedType(targetFqn, t)
            }
            t.replace(replacement)
            onRewrite(resolved, targetFqn, line)
            return count + 1
        }
        // Outer type didn't match; recurse into its scope (e.g. CustomPayload in CustomPayload.Other)
        t.scope.ifPresent { sc ->
            count += rewriteTypeNode(sc, fqnRenameMap, importedTargets, onRewrite)
        }
        return count
    }

    fun rewriteTypeReferences(
        fqnRenameMap: Map<String, String>,
        importedTargets: Set<String>,
        onRewrite: (String, String, Int) -> Unit = { _, _, _ -> },
    ): Int {
        var count = 0
        // 1. Walk top-level ClassOrInterfaceType roots (avoids double-visiting scopes or orphaned cloned typeArgs)
        val roots = cu.findAll(ClassOrInterfaceType::class.java).filter { t ->
            val p = t.parentNode.orElse(null)
            if (p is ClassOrInterfaceType && p.scope.orElse(null) === t) return@filter false
            // Skip type args whose ancestor is another ClassOrInterfaceType (handled inside rewriteTypeNode)
            var anc = p
            while (anc != null) {
                if (anc is ClassOrInterfaceType) return@filter false
                anc = anc.parentNode.orElse(null)
            }
            true
        }
        for (t in roots) {
            count += rewriteTypeNode(t, fqnRenameMap, importedTargets, onRewrite)
        }

        // 2. Outermost matching static-type FieldAccessExpr chains (e.g. net.minecraft.text.TextContent)
        val replacedExprs = mutableSetOf<Node>()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (isInsideReplaced(fa, replacedExprs)) continue
            val resolved = resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
            val targetFqn = fqnRenameMap[resolved] ?: continue
            if (targetFqn == resolved) continue
            val line = fa.begin.map { it.line }.orElse(1)
            fa.replace(buildQualifiedExpr(targetFqn))
            replacedExprs.add(fa)
            onRewrite(resolved, targetFqn, line)
            count++
        }

        // 3. Unqualified static-type NameExpr references (never variables, never shadowed types!)
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            if (isInsideReplaced(ne, replacedExprs)) continue
            val resolved = resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
            val targetFqn = fqnRenameMap[resolved] ?: continue
            if (targetFqn == resolved) continue
            val line = ne.begin.map { it.line }.orElse(1)
            val targetSimple = targetFqn.substringAfterLast('.')
            val willImport = targetFqn in importedTargets
            val useQualified = !isSimpleNameSafeAt(ne, targetSimple, targetFqn, willImport, allowVarCollision = false)
            if (useQualified) {
                ne.replace(buildQualifiedExpr(targetFqn))
            } else {
                ne.setName(targetSimple)
            }
            replacedExprs.add(ne)
            onRewrite(resolved, targetFqn, line)
            count++
        }
        return count
    }

    private fun isInsideReplaced(node: Node, replaced: Set<Node>): Boolean {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur in replaced) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    companion object {
        private val PRIMITIVES = setOf("boolean", "byte", "short", "char", "int", "long", "float", "double", "void")

        private val JAVA_LANG_TYPES = setOf(
            "Object", "String", "Class", "System", "Math", "Integer", "Long", "Float", "Double",
            "Boolean", "Byte", "Short", "Character", "StringBuilder", "Throwable", "Exception",
            "RuntimeException", "IllegalStateException", "IllegalArgumentException", "Error",
        )

        val MIXIN_INJECTORS = setOf(
            "org.spongepowered.asm.mixin.injection.Inject",
            "org.spongepowered.asm.mixin.injection.Redirect",
            "org.spongepowered.asm.mixin.injection.ModifyArg",
            "org.spongepowered.asm.mixin.injection.ModifyArgs",
            "org.spongepowered.asm.mixin.injection.ModifyConstant",
            "org.spongepowered.asm.mixin.injection.ModifyVariable",
            "com.llamalad7.mixinextras.injector.ModifyReturnValue",
            "com.llamalad7.mixinextras.injector.ModifyExpressionValue",
            "com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation",
            "com.llamalad7.mixinextras.injector.WrapWithCondition",
            "com.llamalad7.mixinextras.injector.v2.WrapWithCondition",
        )

        val DEFAULT_KNOWN_TYPES: Set<String> = MIXIN_INJECTORS + setOf(
            "org.spongepowered.asm.mixin.Mixin",
            "org.spongepowered.asm.mixin.injection.At",
            "org.spongepowered.asm.mixin.injection.invoke.arg.Args",
            "net.minecraft.util.Identifier",
            "net.minecraft.client.item.TooltipContext",
            "net.minecraft.client.item.TooltipData",
            "net.minecraft.item.tooltip.TooltipType",
            "net.minecraft.item.tooltip.TooltipData",
            "net.minecraft.item.Item",
            "net.minecraft.item.Item.TooltipContext",
            "net.minecraft.item.ItemStack",
            "net.minecraft.item.FoodComponent",
            "net.minecraft.component.type.FoodComponent",
            "net.minecraft.component.DataComponentTypes",
            "net.minecraft.text.TextContent",
            "net.minecraft.text.PlainTextContent",
            "net.minecraft.text.PlainTextContent.Literal",
            "net.minecraft.text.LiteralTextContent",
            "net.minecraft.text.Text",
            "net.minecraft.entity.Entity",
            "net.minecraft.entity.LivingEntity",
            "net.minecraft.entity.mob.MobEntity",
            "net.minecraft.entity.mob.SlimeEntity",
            "net.minecraft.entity.mob.MagmaCubeEntity",
            "net.minecraft.entity.player.PlayerEntity",
            "net.minecraft.entity.effect.StatusEffectInstance",
            "net.minecraft.entity.effect.StatusEffect",
            "net.minecraft.entity.effect.StatusEffectCategory",
            "net.minecraft.registry.entry.RegistryEntry",
            "net.minecraft.client.MinecraftClient",
            "net.minecraft.client.option.GameOptions",
            "net.minecraft.client.gui.hud.DebugHud",
            "net.minecraft.client.util.Session",
            "net.minecraft.client.session.Session",
            "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket",
            "net.minecraft.network.packet.c2s.play.CustomPayloadC2SPacket",
            "net.minecraft.network.packet.s2c.common.CustomPayloadS2CPacket",
            "net.minecraft.network.packet.c2s.common.CustomPayloadC2SPacket",
            "net.minecraft.network.ClientConnection",
            "net.minecraft.server.PlayerManager",
            "net.minecraft.server.network.ConnectedClientData",
            "net.minecraft.server.network.ServerPlayerEntity",
            "net.minecraft.block.enums.Instrument",
            "net.minecraft.block.enums.NoteBlockInstrument",
            "net.minecraft.particle.DefaultParticleType",
            "net.minecraft.particle.SimpleParticleType",
            "net.minecraft.client.gui.DrawContext",
            "net.minecraft.client.gui.Drawable",
            "net.minecraft.client.gui.Element",
            "net.minecraft.client.gui.ParentElement",
            "net.minecraft.client.gui.AbstractParentElement",
            "net.minecraft.client.gui.screen.Screen",
            "net.minecraft.client.gui.screen.ingame.HandledScreen",
            "net.minecraft.client.gui.screen.ingame.AbstractInventoryScreen",
            "net.minecraft.client.gui.screen.ingame.GenericContainerScreen",
            "net.minecraft.client.gui.widget.ClickableWidget",
            "net.minecraft.client.gui.widget.ButtonWidget",
            "net.minecraft.client.gui.widget.TexturedButtonWidget",
            "net.minecraft.client.gui.widget.EntryListWidget",
            "net.minecraft.client.gui.widget.AlwaysSelectedEntryListWidget",
            "net.minecraft.potion.Potion",
            "net.minecraft.potion.Potions",
            "net.minecraft.potion.PotionUtil",
            "net.minecraft.item.map.MapIcon",
            "net.minecraft.item.map.MapIcon.Type",
            "net.minecraft.item.map.MapDecoration",
            "net.minecraft.item.map.MapDecorationTypes",
            "net.minecraft.item.map.MapState",
            "net.minecraft.screen.ScreenHandler",
            "net.minecraft.block.AbstractBlock",
            "net.minecraft.block.AbstractBlock.Settings",
            "net.minecraft.block.Block",
            "net.minecraft.block.BlockWithEntity",
            "net.minecraft.block.FallingBlock",
            "net.minecraft.block.HorizontalFacingBlock",
            "net.minecraft.block.FacingBlock",
            "net.minecraft.block.BarrelBlock",
            "net.minecraft.block.ChestBlock",
            "net.minecraft.block.ShulkerBoxBlock",
            "net.minecraft.block.BlockState",
            "net.minecraft.block.entity.BlockEntity",
            "net.minecraft.block.entity.LockableContainerBlockEntity",
            "net.minecraft.block.entity.LootableContainerBlockEntity",
            "net.minecraft.block.entity.ChestBlockEntity",
            "net.minecraft.block.entity.BarrelBlockEntity",
            "net.minecraft.block.entity.ShulkerBoxBlockEntity",
            "net.minecraft.inventory.Inventory",
            "net.minecraft.inventory.Inventories",
            "net.minecraft.inventory.LootableInventory",
            "net.minecraft.loot.LootTables",
            "net.minecraft.registry.RegistryKey",
            "net.minecraft.registry.RegistryKeys",
            "net.minecraft.entity.decoration.painting.PaintingVariant",
            "net.minecraft.block.cauldron.CauldronBehavior",
            "net.minecraft.block.AbstractCauldronBlock",
            "net.minecraft.fluid.Fluid",
            "net.minecraft.fluid.FlowableFluid",
            "net.minecraft.entity.mob.ShulkerEntity",
            "net.minecraft.inventory.RecipeInputInventory",
            "net.minecraft.recipe.Recipe",
            "net.minecraft.recipe.CraftingRecipe",
            "net.minecraft.recipe.ShapedRecipe",
            "net.minecraft.recipe.ShapelessRecipe",
            "net.minecraft.recipe.SpecialCraftingRecipe",
            "net.minecraft.recipe.ShulkerBoxColoringRecipe",
            "net.minecraft.recipe.RecipeSerializer",
            "net.minecraft.recipe.SpecialRecipeSerializer",
            "net.minecraft.recipe.RawShapedRecipe",
            "net.minecraft.recipe.input.CraftingRecipeInput",
            "net.minecraft.recipe.book.CraftingRecipeCategory",
            "net.minecraft.registry.DynamicRegistryManager",
            "net.minecraft.item.ItemUsageContext",
            "net.minecraft.util.math.Direction",
            "net.minecraft.world.spawner.Spawner",
            "net.minecraft.world.spawner.SpecialSpawner",
            "net.minecraft.client.render.entity.feature.SnowmanPumpkinFeatureRenderer",
            "net.minecraft.client.render.entity.feature.SnowGolemPumpkinFeatureRenderer",
            "net.minecraft.item.FoodComponent.Builder",
            "net.minecraft.component.type.FoodComponent.Builder",
            "net.minecraft.item.ToolItem",
            "net.minecraft.item.ToolMaterial",
            "net.minecraft.item.SwordItem",
            "net.minecraft.item.MiningToolItem",
            "net.minecraft.item.PickaxeItem",
            "net.minecraft.item.AxeItem",
            "net.minecraft.item.ShovelItem",
            "net.minecraft.item.HoeItem",
            "net.fabricmc.fabric.api.datagen.v1.FabricDataOutput",
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricLanguageProvider",
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricRecipeProvider",
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricBlockLootTableProvider",
            "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback",
            "net.minecraft.client.render.RenderTickCounter",
            "net.minecraft.client.render.TexturedRenderLayers",
            "net.minecraft.client.util.SpriteIdentifier",
            "net.minecraft.block.ConcretePowderBlock",
            "net.minecraft.entity.mob.PathAwareEntity",
            "net.minecraft.entity.mob.HostileEntity",
            "net.minecraft.entity.mob.ZombieEntity",
            "net.minecraft.entity.passive.GolemEntity",
            "net.minecraft.entity.passive.SnowGolemEntity",
            "net.minecraft.data.server.recipe.RecipeJsonProvider",
            "net.minecraft.data.server.recipe.RecipeExporter",
            "net.minecraft.nbt.NbtCompound",
            "net.minecraft.registry.RegistryWrapper",
            "net.minecraft.registry.RegistryWrapper.WrapperLookup",
            "net.fabricmc.fabric.api.item.v1.FabricItemSettings",
            "net.minecraft.item.Item.Settings",
            "net.minecraft.util.ActionResult",
            "net.minecraft.util.DyeColor",
            "net.minecraft.util.Hand",
            "net.minecraft.util.hit.BlockHitResult",
            "net.minecraft.util.math.BlockPos",
            "net.minecraft.util.math.BlockPointer",
            "net.minecraft.util.math.BlockPointerImpl",
            "net.minecraft.world.World",
            "net.minecraft.world.BlockView",
            "net.minecraft.world.WorldView",
            "net.minecraft.server.world.ServerWorld",
            "net.minecraft.client.model.Model",
            "net.minecraft.client.model.ModelPart",
            "net.minecraft.client.render.entity.EntityRenderer",
            "net.minecraft.client.render.entity.LivingEntityRenderer",
            "net.minecraft.client.render.entity.model.EntityModel",
            "net.minecraft.client.render.entity.model.AnimalModel",
            "net.minecraft.client.render.entity.model.TintableAnimalModel",
            "net.minecraft.client.render.entity.model.WolfEntityModel",
            "net.minecraft.client.render.entity.model.SinglePartEntityModel",
            "net.minecraft.client.render.entity.model.SheepEntityModel",
            "net.minecraft.client.render.entity.model.PigEntityModel",
            "net.minecraft.entity.EntityType",
            "net.minecraft.entity.EntityData",
            "net.minecraft.entity.SpawnReason",
            "net.minecraft.entity.mob.MobEntity",
            "net.minecraft.entity.passive.PassiveEntity",
            "net.minecraft.entity.passive.AnimalEntity",
            "net.minecraft.entity.passive.TameableEntity",
            "net.minecraft.entity.passive.WolfEntity",
            "net.minecraft.entity.damage.DamageSource",
            "net.minecraft.entity.data.DataTracker",
            "net.minecraft.entity.passive.SheepEntity",
            "net.minecraft.world.LocalDifficulty",
            "net.minecraft.world.ServerWorldAccess",
            "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable",
            "net.minecraft.util.math.ColorHelper",
            "net.minecraft.util.math.ColorHelper.Argb",
            "net.minecraft.util.ItemActionResult",
            "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback",
            "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking",
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking",
            "com.mojang.datafixers.util.Pair",
            "com.mojang.serialization.Codec",
            "com.mojang.serialization.MapCodec",
            "com.mojang.serialization.codecs.RecordCodecBuilder",
            "net.minecraft.nbt.NbtIo",
            "net.minecraft.nbt.NbtSizeTracker",
            "net.minecraft.structure.processor.StructureProcessor",
            "net.minecraft.structure.processor.StructureProcessorType",
            "net.minecraft.entity.ai.pathing.NavigationType",
            "net.minecraft.client.gui.screen.ConfirmLinkScreen",
            "net.minecraft.client.gui.screen.ConfirmScreen",
            "java.io.InputStream",
            "java.io.FileInputStream",
            "java.io.BufferedInputStream",
            "java.io.ByteArrayInputStream",
            "java.io.File",
            "java.nio.file.Path",
            "mezz.jei.fabric.platform.RenderHelper",
            "net.minecraft.client.render.VertexConsumer",
            "net.minecraft.item.Equipment",
            "net.minecraft.item.ItemConvertible",
            "net.minecraft.entity.EquipmentSlot",
            "net.minecraft.village.TradeOfferList",
            "net.minecraft.village.TradeOffer",
            "net.minecraft.village.TradedItem",
            "net.minecraft.entity.passive.MerchantEntity",
            "net.minecraft.entity.passive.VillagerEntity",
            "net.minecraft.entity.passive.WanderingTraderEntity",
            "net.minecraft.client.render.model.BakedQuadFactory",
            "net.minecraft.entity.attribute.EntityAttributeModifier",
            "net.minecraft.entity.attribute.EntityAttributeModifier.Operation",
            "net.minecraft.world.PersistentState",
            "net.minecraft.world.PersistentState.Type",
            "net.minecraft.world.PersistentStateManager",
            "net.minecraft.block.HorizontalConnectingBlock",
            "net.minecraft.nbt.NbtOps",
            "net.minecraft.registry.Registries",
            "net.minecraft.registry.tag.BlockTags",
            "net.minecraft.registry.tag.TagKey",
            "net.minecraft.block.Block.Settings",
            "net.minecraft.block.ExperienceDroppingBlock",
            "net.minecraft.block.SandBlock",
            "net.minecraft.block.ColoredFallingBlock",
            "net.minecraft.block.FluidDrainable",
            "net.minecraft.util.ColorCode",
            "net.minecraft.world.WorldAccess",
            "net.minecraft.util.math.intprovider.IntProvider",
            "net.minecraft.util.math.intprovider.UniformIntProvider",
            "net.minecraft.util.math.intprovider.ConstantIntProvider",
            "net.minecraft.util.math.intprovider.BiasedToBottomIntProvider",
            "net.minecraft.util.math.intprovider.ClampedIntProvider",
            "net.minecraft.util.math.intprovider.ClampedNormalIntProvider",
            "net.minecraft.util.math.intprovider.WeightedListIntProvider",
            "net.minecraft.entity.AreaEffectCloudEntity",
            "net.minecraft.particle.EntityEffectParticleEffect",
            "net.minecraft.particle.ParticleTypes",
            "net.minecraft.server.MinecraftServer",
            "com.mojang.authlib.minecraft.MinecraftSessionService",
            "com.mojang.authlib.minecraft.MinecraftProfileTexture",
            "com.mojang.authlib.minecraft.MinecraftProfileTexture.Type",
            "com.mojang.authlib.minecraft.MinecraftProfileTextures",
        )

        val YARN_HIERARCHY: Map<String, Set<String>> = mapOf(
            "net.minecraft.client.network.ClientPlayerEntity" to setOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.server.network.ServerPlayerEntity" to setOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.entity.player.PlayerEntity" to setOf("net.minecraft.entity.LivingEntity"),
            "net.minecraft.entity.mob.MagmaCubeEntity" to setOf("net.minecraft.entity.mob.SlimeEntity"),
            "net.minecraft.entity.mob.SlimeEntity" to setOf("net.minecraft.entity.mob.MobEntity"),
            "net.minecraft.entity.mob.MobEntity" to setOf("net.minecraft.entity.LivingEntity"),
            "net.minecraft.entity.mob.PathAwareEntity" to setOf("net.minecraft.entity.mob.MobEntity"),
            "net.minecraft.entity.mob.HostileEntity" to setOf("net.minecraft.entity.mob.PathAwareEntity"),
            "net.minecraft.entity.mob.ZombieEntity" to setOf("net.minecraft.entity.mob.HostileEntity"),
            "net.minecraft.entity.passive.GolemEntity" to setOf("net.minecraft.entity.mob.PathAwareEntity"),
            "net.minecraft.entity.passive.SnowGolemEntity" to setOf("net.minecraft.entity.passive.GolemEntity"),
            "net.minecraft.entity.passive.PassiveEntity" to setOf("net.minecraft.entity.mob.PathAwareEntity"),
            "net.minecraft.entity.passive.AnimalEntity" to setOf("net.minecraft.entity.passive.PassiveEntity"),
            "net.minecraft.entity.passive.TameableEntity" to setOf("net.minecraft.entity.passive.AnimalEntity"),
            "net.minecraft.entity.passive.WolfEntity" to setOf("net.minecraft.entity.passive.TameableEntity"),
            "net.minecraft.entity.passive.SheepEntity" to setOf("net.minecraft.entity.passive.AnimalEntity"),
            "net.minecraft.entity.LivingEntity" to setOf("net.minecraft.entity.Entity"),
            "net.minecraft.client.render.entity.LivingEntityRenderer" to setOf("net.minecraft.client.render.entity.EntityRenderer"),
            "net.minecraft.client.render.entity.model.EntityModel" to setOf("net.minecraft.client.model.Model"),
            "net.minecraft.client.render.entity.model.AnimalModel" to setOf("net.minecraft.client.render.entity.model.EntityModel"),
            "net.minecraft.client.render.entity.model.TintableAnimalModel" to setOf("net.minecraft.client.render.entity.model.AnimalModel"),
            "net.minecraft.client.render.entity.model.WolfEntityModel" to setOf("net.minecraft.client.render.entity.model.TintableAnimalModel"),
            "net.minecraft.client.render.entity.model.SinglePartEntityModel" to setOf("net.minecraft.client.render.entity.model.EntityModel"),
            "net.minecraft.client.render.entity.model.SheepEntityModel" to setOf("net.minecraft.client.render.entity.model.AnimalModel"),
            "net.minecraft.client.render.entity.model.PigEntityModel" to setOf("net.minecraft.client.render.entity.model.AnimalModel"),
            "net.minecraft.item.BlockItem" to setOf("net.minecraft.item.Item"),
            "net.minecraft.world.World" to setOf("net.minecraft.world.WorldView"),
            "net.minecraft.server.world.ServerWorld" to setOf("net.minecraft.world.World"),
            "net.minecraft.world.WorldView" to setOf("net.minecraft.world.BlockView"),
            "net.minecraft.component.type.FoodComponent" to emptySet(),
            "net.minecraft.item.FoodComponent" to emptySet(),
            "net.minecraft.client.gui.ParentElement" to setOf("net.minecraft.client.gui.Element"),
            "net.minecraft.client.gui.AbstractParentElement" to setOf("net.minecraft.client.gui.ParentElement"),
            "net.minecraft.client.gui.screen.Screen" to setOf(
                "net.minecraft.client.gui.AbstractParentElement",
                "net.minecraft.client.gui.Drawable",
            ),
            "net.minecraft.client.gui.screen.ConfirmScreen" to setOf("net.minecraft.client.gui.screen.Screen"),
            "net.minecraft.client.gui.screen.ConfirmLinkScreen" to setOf("net.minecraft.client.gui.screen.ConfirmScreen"),
            "java.io.FileInputStream" to setOf("java.io.InputStream"),
            "java.io.BufferedInputStream" to setOf("java.io.InputStream"),
            "java.io.ByteArrayInputStream" to setOf("java.io.InputStream"),
            "net.minecraft.client.gui.screen.ingame.HandledScreen" to setOf("net.minecraft.client.gui.screen.Screen"),
            "net.minecraft.client.gui.screen.ingame.AbstractInventoryScreen" to setOf("net.minecraft.client.gui.screen.ingame.HandledScreen"),
            "net.minecraft.client.gui.screen.ingame.GenericContainerScreen" to setOf("net.minecraft.client.gui.screen.ingame.HandledScreen"),
            "net.minecraft.client.gui.widget.ClickableWidget" to setOf("net.minecraft.client.gui.Element", "net.minecraft.client.gui.Drawable"),
            "net.minecraft.client.gui.widget.ButtonWidget" to setOf("net.minecraft.client.gui.widget.ClickableWidget"),
            "net.minecraft.client.gui.widget.TexturedButtonWidget" to setOf("net.minecraft.client.gui.widget.ButtonWidget"),
            "net.minecraft.client.gui.widget.EntryListWidget" to setOf("net.minecraft.client.gui.widget.ClickableWidget", "net.minecraft.client.gui.AbstractParentElement", "net.minecraft.client.gui.Drawable"),
            "net.minecraft.client.gui.widget.AlwaysSelectedEntryListWidget" to setOf("net.minecraft.client.gui.widget.EntryListWidget"),
            "net.minecraft.block.Block" to setOf("net.minecraft.block.AbstractBlock"),
            "net.minecraft.block.BlockWithEntity" to setOf("net.minecraft.block.Block"),
            "net.minecraft.block.FallingBlock" to setOf("net.minecraft.block.Block"),
            "net.minecraft.block.ConcretePowderBlock" to setOf("net.minecraft.block.FallingBlock"),
            "net.minecraft.block.HorizontalFacingBlock" to setOf("net.minecraft.block.Block"),
            "net.minecraft.block.FacingBlock" to setOf("net.minecraft.block.Block"),
            "net.minecraft.block.BarrelBlock" to setOf("net.minecraft.block.BlockWithEntity"),
            "net.minecraft.block.ChestBlock" to setOf("net.minecraft.block.BlockWithEntity"),
            "net.minecraft.block.ShulkerBoxBlock" to setOf("net.minecraft.block.BlockWithEntity"),
            "net.minecraft.block.entity.LockableContainerBlockEntity" to setOf("net.minecraft.block.entity.BlockEntity", "net.minecraft.inventory.Inventory"),
            "net.minecraft.block.entity.LootableContainerBlockEntity" to setOf("net.minecraft.block.entity.LockableContainerBlockEntity", "net.minecraft.inventory.LootableInventory"),
            "net.minecraft.block.entity.ChestBlockEntity" to setOf("net.minecraft.block.entity.LootableContainerBlockEntity"),
            "net.minecraft.block.entity.BarrelBlockEntity" to setOf("net.minecraft.block.entity.LootableContainerBlockEntity"),
            "net.minecraft.block.entity.ShulkerBoxBlockEntity" to setOf("net.minecraft.block.entity.LootableContainerBlockEntity"),
            "net.minecraft.inventory.LootableInventory" to setOf("net.minecraft.inventory.Inventory"),
            "net.minecraft.item.ToolItem" to setOf("net.minecraft.item.Item"),
            "net.minecraft.item.SwordItem" to setOf("net.minecraft.item.ToolItem"),
            "net.minecraft.item.MiningToolItem" to setOf("net.minecraft.item.ToolItem"),
            "net.minecraft.item.PickaxeItem" to setOf("net.minecraft.item.MiningToolItem"),
            "net.minecraft.item.AxeItem" to setOf("net.minecraft.item.MiningToolItem"),
            "net.minecraft.item.ShovelItem" to setOf("net.minecraft.item.MiningToolItem"),
            "net.minecraft.item.HoeItem" to setOf("net.minecraft.item.MiningToolItem"),
            "net.minecraft.recipe.CraftingRecipe" to setOf("net.minecraft.recipe.Recipe"),
            "net.minecraft.recipe.ShapedRecipe" to setOf("net.minecraft.recipe.CraftingRecipe"),
            "net.minecraft.recipe.ShapelessRecipe" to setOf("net.minecraft.recipe.CraftingRecipe"),
            "net.minecraft.recipe.SpecialCraftingRecipe" to setOf("net.minecraft.recipe.CraftingRecipe"),
            "net.minecraft.recipe.ShulkerBoxColoringRecipe" to setOf("net.minecraft.recipe.SpecialCraftingRecipe"),
            "net.minecraft.block.AbstractCauldronBlock" to setOf("net.minecraft.block.Block"),
            "net.minecraft.block.HorizontalConnectingBlock" to setOf("net.minecraft.block.Block"),
            "net.minecraft.fluid.FlowableFluid" to setOf("net.minecraft.fluid.Fluid"),
            "net.minecraft.entity.passive.MerchantEntity" to setOf("net.minecraft.entity.passive.PassiveEntity"),
            "net.minecraft.entity.passive.VillagerEntity" to setOf("net.minecraft.entity.passive.MerchantEntity"),
            "net.minecraft.entity.passive.WanderingTraderEntity" to setOf("net.minecraft.entity.passive.MerchantEntity"),
            "net.minecraft.item.Item" to setOf("net.minecraft.item.ItemConvertible"),
            "net.fabricmc.fabric.api.item.v1.FabricItemSettings" to setOf("net.minecraft.item.Item.Settings"),
            "net.minecraft.block.Block.Settings" to setOf("net.minecraft.block.AbstractBlock.Settings"),
            "net.minecraft.block.ExperienceDroppingBlock" to setOf("net.minecraft.block.Block"),
            "net.minecraft.block.SandBlock" to setOf("net.minecraft.block.FallingBlock"),
            "net.minecraft.block.ColoredFallingBlock" to setOf("net.minecraft.block.FallingBlock"),
            "net.minecraft.block.FluidBlock" to setOf("net.minecraft.block.Block", "net.minecraft.block.FluidDrainable"),
            "net.minecraft.block.PowderSnowBlock" to setOf("net.minecraft.block.Block", "net.minecraft.block.FluidDrainable"),
            "net.minecraft.util.math.intprovider.UniformIntProvider" to setOf("net.minecraft.util.math.intprovider.IntProvider"),
            "net.minecraft.util.math.intprovider.ConstantIntProvider" to setOf("net.minecraft.util.math.intprovider.IntProvider"),
            "net.minecraft.util.math.intprovider.BiasedToBottomIntProvider" to setOf("net.minecraft.util.math.intprovider.IntProvider"),
            "net.minecraft.util.math.intprovider.ClampedIntProvider" to setOf("net.minecraft.util.math.intprovider.IntProvider"),
            "net.minecraft.util.math.intprovider.ClampedNormalIntProvider" to setOf("net.minecraft.util.math.intprovider.IntProvider"),
            "net.minecraft.util.math.intprovider.WeightedListIntProvider" to setOf("net.minecraft.util.math.intprovider.IntProvider"),
            "net.minecraft.entity.AreaEffectCloudEntity" to setOf("net.minecraft.entity.Entity"),
        )

        val YARN_SAM_PARAMS: Map<String, List<String>> = mapOf(
            "net.minecraft.block.cauldron.CauldronBehavior" to listOf(
                "net.minecraft.block.BlockState",
                "net.minecraft.world.World",
                "net.minecraft.util.math.BlockPos",
                "net.minecraft.entity.player.PlayerEntity",
                "net.minecraft.util.Hand",
                "net.minecraft.item.ItemStack",
            ),
            "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" to listOf(
                "net.minecraft.item.ItemStack",
                "net.minecraft.client.item.TooltipContext",
                "java.util.List",
            ),
            "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback" to listOf(
                "net.minecraft.client.gui.DrawContext",
                "float",
            ),
        )

        val YARN_FIELD_TYPES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.client.MinecraftClient" to "options") to "net.minecraft.client.option.GameOptions",
            ("net.minecraft.client.option.GameOptions" to "debugEnabled") to "boolean",
            ("net.minecraft.text.TextContent" to "EMPTY") to "net.minecraft.text.TextContent",
            ("net.minecraft.text.PlainTextContent" to "EMPTY") to "net.minecraft.text.PlainTextContent",
            ("net.minecraft.item.ItemStack" to "EMPTY") to "net.minecraft.item.ItemStack",
        )

        val YARN_METHOD_RETURNS: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.item.ItemStack" to "getItem") to "net.minecraft.item.Item",
            ("net.minecraft.item.ItemUsageContext" to "getStack") to "net.minecraft.item.ItemStack",
            ("net.minecraft.inventory.RecipeInputInventory" to "getStack") to "net.minecraft.item.ItemStack",
            ("net.minecraft.recipe.input.CraftingRecipeInput" to "getStackInSlot") to "net.minecraft.item.ItemStack",
            ("net.minecraft.item.Item" to "getFoodComponent") to "net.minecraft.item.FoodComponent",
            ("net.minecraft.item.Item" to "isFood") to "boolean",
            ("net.minecraft.item.ItemStack" to "get") to "net.minecraft.component.type.FoodComponent",
            ("net.minecraft.entity.effect.StatusEffectInstance" to "getEffectType") to "net.minecraft.entity.effect.StatusEffect",
            ("net.minecraft.client.MinecraftClient" to "getInstance") to "net.minecraft.client.MinecraftClient",
            ("net.minecraft.client.MinecraftClient" to "getDebugHud") to "net.minecraft.client.gui.hud.DebugHud",
            ("net.minecraft.client.item.TooltipContext" to "isAdvanced") to "boolean",
            ("net.minecraft.item.tooltip.TooltipType" to "isAdvanced") to "boolean",
            ("net.minecraft.item.FoodComponent.Builder" to "hunger") to "net.minecraft.item.FoodComponent.Builder",
            ("net.minecraft.item.FoodComponent.Builder" to "nutrition") to "net.minecraft.item.FoodComponent.Builder",
            ("net.minecraft.item.FoodComponent.Builder" to "saturationModifier") to "net.minecraft.item.FoodComponent.Builder",
            ("net.minecraft.item.FoodComponent.Builder" to "alwaysEdible") to "net.minecraft.item.FoodComponent.Builder",
            ("net.minecraft.item.FoodComponent.Builder" to "snack") to "net.minecraft.item.FoodComponent.Builder",
            ("net.minecraft.item.FoodComponent.Builder" to "meat") to "net.minecraft.item.FoodComponent.Builder",
            ("net.minecraft.item.FoodComponent.Builder" to "statusEffect") to "net.minecraft.item.FoodComponent.Builder",
            ("net.minecraft.component.type.FoodComponent.Builder" to "hunger") to "net.minecraft.component.type.FoodComponent.Builder",
            ("net.minecraft.component.type.FoodComponent.Builder" to "nutrition") to "net.minecraft.component.type.FoodComponent.Builder",
            ("net.minecraft.component.type.FoodComponent.Builder" to "saturationModifier") to "net.minecraft.component.type.FoodComponent.Builder",
            ("net.minecraft.component.type.FoodComponent.Builder" to "alwaysEdible") to "net.minecraft.component.type.FoodComponent.Builder",
            ("net.minecraft.component.type.FoodComponent.Builder" to "snack") to "net.minecraft.component.type.FoodComponent.Builder",
            ("net.minecraft.component.type.FoodComponent.Builder" to "meat") to "net.minecraft.component.type.FoodComponent.Builder",
            ("net.minecraft.component.type.FoodComponent.Builder" to "statusEffect") to "net.minecraft.component.type.FoodComponent.Builder",
            ("net.minecraft.component.type.FoodComponent.Builder" to "usingConvertsTo") to "net.minecraft.component.type.FoodComponent.Builder",
            ("net.minecraft.item.Item" to "getDefaultStack") to "net.minecraft.item.ItemStack",
            ("net.minecraft.client.render.VertexConsumer" to "vertex") to "net.minecraft.client.render.VertexConsumer",
            ("net.minecraft.client.render.VertexConsumer" to "color") to "net.minecraft.client.render.VertexConsumer",
            ("net.minecraft.client.render.VertexConsumer" to "texture") to "net.minecraft.client.render.VertexConsumer",
            ("net.minecraft.client.render.VertexConsumer" to "overlay") to "net.minecraft.client.render.VertexConsumer",
            ("net.minecraft.client.render.VertexConsumer" to "light") to "net.minecraft.client.render.VertexConsumer",
            ("net.minecraft.client.render.VertexConsumer" to "normal") to "net.minecraft.client.render.VertexConsumer",
            ("net.minecraft.client.render.VertexConsumer" to "fixedColor") to "net.minecraft.client.render.VertexConsumer",
            ("net.minecraft.item.Item.Settings" to "maxCount") to "net.minecraft.item.Item.Settings",
            ("net.minecraft.item.Item.Settings" to "maxDamage") to "net.minecraft.item.Item.Settings",
            ("net.minecraft.item.Item.Settings" to "maxDamageIfAbsent") to "net.minecraft.item.Item.Settings",
            ("net.minecraft.item.Item.Settings" to "recipeRemainder") to "net.minecraft.item.Item.Settings",
            ("net.minecraft.item.Item.Settings" to "rarity") to "net.minecraft.item.Item.Settings",
            ("net.minecraft.item.Item.Settings" to "fireproof") to "net.minecraft.item.Item.Settings",
            ("net.minecraft.item.Item.Settings" to "food") to "net.minecraft.item.Item.Settings",
            ("net.minecraft.item.Item.Settings" to "attributeModifiers") to "net.minecraft.item.Item.Settings",
            ("net.minecraft.item.Item.Settings" to "component") to "net.minecraft.item.Item.Settings",
            ("net.fabricmc.fabric.api.item.v1.FabricItemSettings" to "maxCount") to "net.fabricmc.fabric.api.item.v1.FabricItemSettings",
            ("net.fabricmc.fabric.api.item.v1.FabricItemSettings" to "maxDamage") to "net.fabricmc.fabric.api.item.v1.FabricItemSettings",
            ("net.fabricmc.fabric.api.item.v1.FabricItemSettings" to "maxDamageIfAbsent") to "net.fabricmc.fabric.api.item.v1.FabricItemSettings",
            ("net.minecraft.nbt.NbtCompound" to "getCompound") to "net.minecraft.nbt.NbtCompound",
            ("net.minecraft.world.BlockView" to "getBlockState") to "net.minecraft.block.BlockState",
            ("net.minecraft.entity.LivingEntity" to "getMainHandStack") to "net.minecraft.item.ItemStack",
            ("net.minecraft.entity.LivingEntity" to "getOffHandStack") to "net.minecraft.item.ItemStack",
            ("net.minecraft.server.MinecraftServer" to "getSessionService") to "com.mojang.authlib.minecraft.MinecraftSessionService",
            ("net.minecraft.block.AbstractBlock.Settings" to "copy") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "create") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "of") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "strength") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "requiresTool") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "sounds") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "luminance") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "nonOpaque") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "noCollision") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "hardness") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "resistance") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "dropsNothing") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "ticksRandomly") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "mapColor") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "instrument") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "pistonBehavior") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "solid") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.block.AbstractBlock.Settings" to "notSolid") to "net.minecraft.block.AbstractBlock.Settings",
            ("net.minecraft.util.math.intprovider.UniformIntProvider" to "create") to "net.minecraft.util.math.intprovider.UniformIntProvider",
            ("net.minecraft.util.math.intprovider.ConstantIntProvider" to "create") to "net.minecraft.util.math.intprovider.ConstantIntProvider",
            ("net.minecraft.util.math.intprovider.BiasedToBottomIntProvider" to "create") to "net.minecraft.util.math.intprovider.BiasedToBottomIntProvider",
            ("net.minecraft.util.math.intprovider.ClampedIntProvider" to "create") to "net.minecraft.util.math.intprovider.ClampedIntProvider",
            ("net.minecraft.util.math.intprovider.ClampedNormalIntProvider" to "create") to "net.minecraft.util.math.intprovider.ClampedNormalIntProvider",
        )

        fun stripGenerics(raw: String): String {
            val sb = StringBuilder(raw.length)
            var depth = 0
            for (c in raw) {
                when (c) {
                    '<' -> depth++
                    '>' -> if (depth > 0) depth--
                    else -> if (depth == 0) sb.append(c)
                }
            }
            return sb.toString().trim().removeSuffix("[]").trim()
        }

        fun collectProjectTypes(parsed: Map<java.nio.file.Path, CompilationUnit>): Map<String, TypeDeclaration<*>> {
            val out = linkedMapOf<String, TypeDeclaration<*>>()
            for (cu in parsed.values) {
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                for (t in cu.findAll(TypeDeclaration::class.java)) {
                    if (t.findAncestor(LocalClassDeclarationStmt::class.java).isPresent) continue
                    val parts = mutableListOf(t.nameAsString)
                    var p = t.parentNode.orElse(null)
                    while (p is TypeDeclaration<*>) {
                        parts.add(p.nameAsString)
                        p = p.parentNode.orElse(null)
                    }
                    parts.reverse()
                    val fqn = if (pkg.isEmpty()) parts.joinToString(".") else "$pkg.${parts.joinToString(".")}"
                    out[fqn] = t
                }
            }
            return out
        }
    }
}
