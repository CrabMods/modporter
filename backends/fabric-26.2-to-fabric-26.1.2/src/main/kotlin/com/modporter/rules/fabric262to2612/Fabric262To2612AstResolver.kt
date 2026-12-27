package com.modporter.rules.fabric262to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayInitializerExpr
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
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver

/**
 * Deterministic, fail-closed JLS-accurate AST + JavaSymbolSolver type and ownership resolver
 * for unobfuscated Fabric 26.2 -> Fabric 26.1.2.
 *
 * Lexical enclosing scopes (local classes, type variables, nested/inherited member types,
 * anonymous-class members, enclosing types, same-CU top-level types) ALWAYS take precedence
 * over imports, same-package types, wildcard imports, `java.lang`, and SDK symbol solvers.
 */
internal class Fabric262To2612AstResolver(
    private val cu: CompilationUnit,
    private val allTypes: Map<String, TypeDeclaration<*>>,
    private val knownMethodReturnTypes: Map<Pair<String, String>, String> = OFFICIAL_METHOD_RETURNS,
    private val knownFieldTypes: Map<Pair<String, String>, String> = OFFICIAL_FIELD_TYPES,
    private val hierarchyParents: Map<String, Set<String>> = OFFICIAL_HIERARCHY,
    private val knownTypeFqns: Set<String> = emptySet(),
    private val sourceSolver: TypeSolver? = null,
    private val targetSolver: TypeSolver? = null,
    private val sdk: Fabric262To2612SdkContext? = null,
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

    private val staticFieldImports: Map<String, Pair<String, String>> = buildMap {
        for (imp in cu.imports) {
            if (imp.isStatic && !imp.isAsterisk) {
                val fqn = imp.nameAsString
                val lastDot = fqn.lastIndexOf('.')
                if (lastDot > 0) {
                    val owner = fqn.substring(0, lastDot)
                    val member = fqn.substring(lastDot + 1)
                    put(member, owner to member)
                }
            }
        }
    }

    private val staticWildcardOwners: List<String> = buildList {
        for (imp in cu.imports) {
            if (imp.isStatic && imp.isAsterisk) {
                add(imp.nameAsString)
            }
        }
    }

    private val knownTypeCache = HashMap<String, Boolean>()
    private val fieldTypeCache = HashMap<Pair<String, String>, String?>()
    private val methodReturnCache = HashMap<Triple<String, String, Int>, String?>()
    private val exprTypeCache = java.util.IdentityHashMap<Expression, String>()
    private val exprTypeMiss = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Expression, Boolean>())

    fun clearExprCache() {
        exprTypeCache.clear()
        exprTypeMiss.clear()
    }

    fun staticImportOwnerFor(simpleMember: String): String? = staticFieldImports[simpleMember]?.first

    fun staticWildcardImportedOwners(): List<String> = staticWildcardOwners

    private fun typeDeclFqn(td: TypeDeclaration<*>): String {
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

    fun isKnownType(fqn: String): Boolean {
        return knownTypeCache.getOrPut(fqn) {
            val dot = fqn.replace('$', '.')
            if (dot in knownTypeFqns || fqn in knownTypeFqns || dot in allTypes || dot in hierarchyParents || dot in JAVA_UTIL_FUNCTION_TYPES) {
                return@getOrPut true
            }
            if (sdk != null && (sdk.hasClassInSourceSdk(dot) || sdk.hasClassInTargetSdk(dot))) {
                return@getOrPut true
            }
            for (solver in listOfNotNull(sourceSolver, targetSolver)) {
                if (runCatching { solver.tryToSolveType(dot).isSolved }.getOrDefault(false)) return@getOrPut true
                if (fqn != dot && runCatching { solver.tryToSolveType(fqn).isSolved }.getOrDefault(false)) return@getOrPut true
            }
            false
        }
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
                    if (cur is ClassOrInterfaceDeclaration || cur is RecordDeclaration || cur is EnumDeclaration) {
                        findInheritedMemberType(cur, simpleName)?.let { return it }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun findInheritedMemberType(
        td: TypeDeclaration<*>,
        simpleName: String,
        visited: MutableSet<String> = mutableSetOf(),
    ): String? {
        val selfFqn = typeDeclFqn(td)
        if (!visited.add(selfFqn)) return null
        val supers: List<ClassOrInterfaceType> = when (td) {
            is ClassOrInterfaceDeclaration -> td.extendedTypes + td.implementedTypes
            is RecordDeclaration -> td.implementedTypes.toList()
            is EnumDeclaration -> td.implementedTypes.toList()
            else -> emptyList()
        }
        val queue = ArrayDeque<String>()
        for (sup in supers) {
            val supChain = extractTypeNameChain(sup)
            val supFqn = if (supChain.contains('.')) {
                val head = supChain.substringBefore('.')
                val tail = supChain.substringAfter('.')
                val headImp = explicitImports[head]
                when {
                    headImp != null -> "$headImp.$tail"
                    isKnownType(supChain) -> supChain
                    else -> null
                }
            } else {
                explicitImports[supChain]
                    ?: (if (pkgName.isEmpty()) supChain else "$pkgName.$supChain").takeIf { it in allTypes }
                    ?: (if (pkgName.isEmpty()) supChain else "$pkgName.$supChain").takeIf { isKnownType(it) }
            }
            if (supFqn != null) queue.add(supFqn.replace('$', '.'))
        }
        val seenSupers = mutableSetOf<String>()
        while (queue.isNotEmpty()) {
            val supFqn = queue.removeFirst()
            if (!seenSupers.add(supFqn)) continue
            val supTd = allTypes[supFqn]
            if (supTd != null) {
                val nested = supTd.members.filterIsInstance<TypeDeclaration<*>>()
                    .firstOrNull { it.nameAsString == simpleName }
                if (nested != null) return "$supFqn.$simpleName"
                if (supTd is ClassOrInterfaceDeclaration || supTd is RecordDeclaration || supTd is EnumDeclaration) {
                    findInheritedMemberType(supTd, simpleName, visited)?.let { return it }
                }
            }
            val memberCand = "$supFqn.$simpleName"
            if (isKnownType(memberCand)) return memberCand
            hierarchyParents[supFqn]?.forEach { queue.add(it.replace('$', '.')) }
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
            val td = allTypes[cur]
            if (td is ClassOrInterfaceDeclaration) {
                val isSameCu = td.findCompilationUnit().orElse(null) == cu
                for (ext in td.extendedTypes) {
                    val parentFqn = if (isSameCu) resolveTypeFqn(ext) else resolveAcrossProject(td, ext.nameAsString)
                    if (parentFqn != null) queue.add(parentFqn)
                }
                for (impl in td.implementedTypes) {
                    val parentFqn = if (isSameCu) resolveTypeFqn(impl) else resolveAcrossProject(td, impl.nameAsString)
                    if (parentFqn != null) queue.add(parentFqn)
                }
            } else if (td is RecordDeclaration) {
                for (impl in td.implementedTypes) {
                    val parentFqn = resolveAcrossProject(td, impl.nameAsString)
                    if (parentFqn != null) queue.add(parentFqn)
                }
            }
        }
        return false
    }

    private fun resolveAcrossProject(td: TypeDeclaration<*>, rawName: String): String? {
        val otherCu = td.findCompilationUnit().orElse(null) ?: return null
        val otherPkg = otherCu.packageDeclaration.map { it.nameAsString }.orElse("")
        val clean = stripGenerics(rawName)
        if (clean.contains('.')) {
            val head = clean.substringBefore('.')
            val tail = clean.substringAfter('.')
            val headImp = otherCu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$head") }
            if (headImp != null) return "${headImp.nameAsString}.$tail"
            return clean
        }
        otherCu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$clean") }
            ?.let { return it.nameAsString }
        val samePkg = if (otherPkg.isEmpty()) clean else "$otherPkg.$clean"
        if (samePkg in allTypes) return samePkg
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
            is StringLiteralExpr -> if (isTargets) out.add(expr.value.trim().removePrefix("L").removeSuffix(";").replace('/', '.'))
            else -> Unit
        }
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
        val headResolved = findLexicalType(head, anchor)
            ?: cu.types.firstOrNull { it.nameAsString == head }?.let { typeDeclFqn(it) }
            ?: explicitImports[head]
            ?: (if (pkgName.isEmpty()) head else "$pkgName.$head").takeIf { it in allTypes }
        if (headResolved != null && !headResolved.startsWith("<typevar>:")) {
            val cand = "$headResolved.$tail"
            if (isKnownType(cand)) return cand
            val headTd = allTypes[headResolved]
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

    fun resolveTypeFqn(type: Type): String? {
        if (type.isPrimitiveType) return type.asString()
        if (type.isVoidType) return "void"
        if (type is ArrayType) {
            val elem = resolveTypeFqn(type.componentType) ?: return null
            return "$elem[]"
        }
        if (type !is ClassOrInterfaceType) return null
        val scope = type.scope.orElse(null)
        if (scope == null) {
            resolveUnqualifiedType(type.nameAsString, type)?.let { return it }
            if (sourceSolver != null || targetSolver != null) {
                runCatching { type.resolve().describe() }.getOrNull()?.let { desc ->
                    val clean = stripGenerics(desc)
                    if (clean.contains('.') || clean in PRIMITIVES) return clean
                }
            }
            return null
        }
        val chain = extractTypeNameChain(type)
        resolveQualifiedTypeFqn(chain, type)?.let { return it }
        if (sourceSolver != null || targetSolver != null) {
            runCatching { type.resolve().describe() }.getOrNull()?.let { desc ->
                val clean = stripGenerics(desc)
                if (clean.contains('.') || clean in PRIMITIVES) return clean
            }
        }
        return chain
    }

    fun resolveStaticTypeExpr(expr: Expression): String? {
        return when (expr) {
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
        replacingOldFqn: String? = null,
    ): Boolean {
        if (!allowVarCollision && findDeclaredVariableType(anchor, simpleName) != null) return false
        val resolved = resolveUnqualifiedType(simpleName, anchor)?.replace('$', '.')
        val expectedDot = expectedFqn.replace('$', '.')
        val replacingDot = replacingOldFqn?.replace('$', '.')
        return when {
            resolved == expectedDot -> true
            replacingDot != null && resolved == replacingDot &&
                findLexicalType(simpleName, anchor) == null &&
                cu.types.none { it.nameAsString == simpleName } -> willImportTarget
            resolved != null -> false
            else -> willImportTarget
        }
    }

    fun resolveExprType(expr: Expression): String? {
        exprTypeCache[expr]?.let { return it }
        if (expr in exprTypeMiss) return null
        val computed = resolveExprTypeUncached(expr)
        if (computed != null) {
            exprTypeCache[expr] = computed
        } else {
            exprTypeMiss.add(expr)
        }
        return computed
    }

    private fun resolveExprTypeUncached(expr: Expression): String? {
        when (expr) {
            is EnclosedExpr -> return resolveExprType(expr.inner)
            is CastExpr -> return resolveTypeFqn(expr.type)
            is ObjectCreationExpr -> return resolveTypeFqn(expr.type)
            is ThisExpr -> {
                val enclosingNode = findEnclosingTypeOrAnon(expr) ?: return null
                if (enclosingNode is ObjectCreationExpr && enclosingNode.anonymousClassBody.isPresent) {
                    return resolveTypeFqn(enclosingNode.type)
                }
                val td = enclosingNode as TypeDeclaration<*>
                return resolveMixinTargets(td).firstOrNull() ?: typeDeclFqn(td)
            }
            is SuperExpr -> {
                val enclosingNode = findEnclosingTypeOrAnon(expr) ?: return null
                if (enclosingNode is ObjectCreationExpr && enclosingNode.anonymousClassBody.isPresent) {
                    return resolveTypeFqn(enclosingNode.type)
                }
                val td = enclosingNode as? ClassOrInterfaceDeclaration ?: return null
                return td.extendedTypes.firstOrNull()?.let { resolveTypeFqn(it) }
            }
            is NameExpr -> {
                findDeclaredVariableType(expr, expr.nameAsString)?.let { return it }
                return resolveUnqualifiedType(expr.nameAsString, expr)
            }
            is FieldAccessExpr -> {
                resolveStaticTypeExpr(expr)?.let { return it }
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
                    if (ownerFqn.replace('$', '.') == "com.mojang.brigadier.context.CommandContext" &&
                        expr.nameAsString == "getSource" &&
                        expr.arguments.isEmpty() &&
                        scopeOpt.isPresent
                    ) {
                        val sc = scopeOpt.get()
                        if (sc is NameExpr) {
                            findDeclaredVariableTypeArg0(sc, sc.nameAsString)?.let { return it }
                        }
                    }
                    if (ownerFqn.replace('$', '.') in setOf("net.minecraft.core.Holder", "net.minecraft.core.Holder.Reference") &&
                        expr.nameAsString == "value" &&
                        expr.arguments.isEmpty() &&
                        scopeOpt.isPresent
                    ) {
                        val sc = scopeOpt.get()
                        if (sc is NameExpr) {
                            findDeclaredVariableTypeArg0(sc, sc.nameAsString)?.let { return it }
                        }
                    }
                    val lookedUp = lookupMethodReturnType(ownerFqn, expr.nameAsString, expr.arguments.size)
                    if (lookedUp != null && (lookedUp != "java.lang.Object" || (sourceSolver == null && targetSolver == null))) {
                        return lookedUp
                    }
                    if (lookedUp == "java.lang.Object") {
                        runCatching { expr.calculateResolvedType().describe() }.getOrNull()?.let { desc ->
                            val clean = stripGenerics(desc)
                            if (clean.contains('.') || clean in PRIMITIVES) return clean
                        }
                        return lookedUp
                    }
                }
            }
        }
        if ((sourceSolver != null || targetSolver != null) &&
            expr !is com.github.javaparser.ast.expr.LiteralExpr &&
            expr !is LambdaExpr &&
            expr !is ArrayInitializerExpr &&
            expr !is ClassExpr
        ) {
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()?.let { desc ->
                val clean = stripGenerics(desc)
                if (clean.contains('.') || clean in PRIMITIVES) return clean
            }
        }
        return null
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
            original.annotations.forEach { ann -> current!!.addAnnotation(ann.clone()) }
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

    private fun rewriteTypeNode(
        t: ClassOrInterfaceType,
        fqnRenameMap: Map<String, String>,
        importedTargets: Set<String>,
        onHit: (String, String, Int) -> Unit,
    ): Int {
        val resolved = resolveTypeFqn(t)?.replace('$', '.')
        val targetFqn = if (resolved != null) fqnRenameMap[resolved]?.takeIf { it != resolved } else null
        var count = 0
        t.typeArguments.ifPresent { args ->
            for (arg in args.toList()) {
                if (arg is ClassOrInterfaceType) {
                    count += rewriteTypeNode(arg, fqnRenameMap, importedTargets, onHit)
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
                        count += rewriteTypeNode(inner, fqnRenameMap, importedTargets, onHit)
                    }
                }
            }
        }
        if (targetFqn != null && resolved != null) {
            val line = t.begin.map { it.line }.orElse(1)
            val wasQualified = t.scope.isPresent
            val targetSimple = targetFqn.substringAfterLast('.')
            val targetOuterFqn = targetFqn.substringBeforeLast('.', "")
            val outerImported = targetOuterFqn.isNotEmpty() && targetOuterFqn in importedTargets
            val willImport = targetFqn in importedTargets
            val replacement = if (outerImported &&
                isSimpleNameSafeAt(t, targetOuterFqn.substringAfterLast('.'), targetOuterFqn, willImportTarget = true, allowVarCollision = true)
            ) {
                ClassOrInterfaceType(ClassOrInterfaceType(null, targetOuterFqn.substringAfterLast('.')), targetSimple).apply {
                    t.typeArguments.ifPresent { args -> setTypeArguments(NodeList(args.map { it.clone() })) }
                    t.annotations.forEach { ann -> addAnnotation(ann.clone()) }
                }
            } else if (!wasQualified && willImport && isSimpleNameSafeAt(t, targetSimple, targetFqn, willImportTarget = true, allowVarCollision = true, replacingOldFqn = resolved)) {
                ClassOrInterfaceType(null, targetSimple).apply {
                    t.typeArguments.ifPresent { args -> setTypeArguments(NodeList(args.map { it.clone() })) }
                    t.annotations.forEach { ann -> addAnnotation(ann.clone()) }
                }
            } else {
                buildQualifiedType(targetFqn, t)
            }
            t.replace(replacement)
            onHit(resolved, targetFqn, line)
            return count + 1
        }
        t.scope.ifPresent { sc ->
            count += rewriteTypeNode(sc, fqnRenameMap, importedTargets, onHit)
        }
        return count
    }

    fun rewriteTypeReferences(
        fqnRenameMap: Map<String, String>,
        importedTargets: Set<String>,
        onHit: (String, String, Int) -> Unit = { _, _, _ -> },
    ): Int {
        var count = 0
        val roots = cu.findAll(ClassOrInterfaceType::class.java).filter { t ->
            val p = t.parentNode.orElse(null)
            if (p is ClassOrInterfaceType && p.scope.orElse(null) === t) return@filter false
            var anc = p
            while (anc != null) {
                if (anc is ClassOrInterfaceType) return@filter false
                anc = anc.parentNode.orElse(null)
            }
            true
        }
        for (t in roots) {
            count += rewriteTypeNode(t, fqnRenameMap, importedTargets, onHit)
        }

        val replacedExprs = mutableSetOf<Node>()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (isInsideReplaced(fa, replacedExprs)) continue
            val resolved = resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
            val targetFqn = fqnRenameMap[resolved] ?: continue
            if (targetFqn == resolved) continue
            val line = fa.begin.map { it.line }.orElse(1)
            fa.replace(buildQualifiedExpr(targetFqn))
            replacedExprs.add(fa)
            onHit(resolved, targetFqn, line)
            count++
        }

        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            if (isInsideReplaced(ne, replacedExprs)) continue
            val resolved = resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
            val targetFqn = fqnRenameMap[resolved] ?: continue
            if (targetFqn == resolved) continue
            val line = ne.begin.map { it.line }.orElse(1)
            val targetSimple = targetFqn.substringAfterLast('.')
            val willImport = targetFqn in importedTargets
            val useQualified = !isSimpleNameSafeAt(ne, targetSimple, targetFqn, willImport, allowVarCollision = false, replacingOldFqn = resolved)
            if (useQualified) {
                ne.replace(buildQualifiedExpr(targetFqn))
            } else {
                ne.setName(targetSimple)
            }
            replacedExprs.add(ne)
            onHit(resolved, targetFqn, line)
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

    private fun lookupFieldType(ownerFqn: String, fieldName: String): String? {
        val key = stripGenerics(ownerFqn).replace('$', '.') to fieldName
        if (key in fieldTypeCache) return fieldTypeCache[key]
        val computed = lookupFieldTypeUncached(key.first, fieldName)
        fieldTypeCache[key] = computed
        return computed
    }

    private fun lookupFieldTypeUncached(ownerFqn: String, fieldName: String): String? {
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
                if (td is ClassOrInterfaceDeclaration) {
                    val sameCu = td.findCompilationUnit().orElse(null) == cu
                    for (ext in td.extendedTypes) {
                        val p = if (sameCu) resolveTypeFqn(ext) else resolveAcrossProject(td, ext.nameAsString)
                        if (p != null) queue.add(p)
                    }
                    for (impl in td.implementedTypes) {
                        val p = if (sameCu) resolveTypeFqn(impl) else resolveAcrossProject(td, impl.nameAsString)
                        if (p != null) queue.add(p)
                    }
                }
            }
            KNOWN_ENUM_CONSTANTS[cur]?.let { consts ->
                if (fieldName in consts) return cur
            }
            for (solver in listOfNotNull(sourceSolver, targetSolver)) {
                val solved = runCatching { solver.tryToSolveType(cur) }.getOrNull() ?: continue
                if (solved.isSolved) {
                    val decl = solved.correspondingDeclaration
                    if (decl.isEnum && decl.asEnum().enumConstants.any { it.name == fieldName }) {
                        return cur
                    }
                    val field = runCatching { decl.getField(fieldName) }.getOrNull()
                    if (field != null) {
                        return runCatching { stripGenerics(field.type.describe()) }.getOrNull()
                    }
                }
            }
            hierarchyParents[cur]?.forEach { queue.add(it) }
        }
        return null
    }

    private fun lookupMethodReturnType(ownerFqn: String, methodName: String, arity: Int = 0): String? {
        val key = Triple(stripGenerics(ownerFqn).replace('$', '.'), methodName, arity)
        if (key in methodReturnCache) return methodReturnCache[key]
        val computed = lookupMethodReturnTypeUncached(key.first, methodName, arity)
        methodReturnCache[key] = computed
        return computed
    }

    private fun lookupMethodReturnTypeUncached(ownerFqn: String, methodName: String, arity: Int): String? {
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
            sdk?.lookupMethodReturnTypeInSource(cur, methodName, arity)?.let { return it }
            hierarchyParents[cur]?.forEach { queue.add(it) }
        }
        return null
    }

    private fun findDeclaredVariableTypeArg0(anchor: Node, varName: String): String? {
        fun extractArg0(t: Type): String? {
            val cit = t as? ClassOrInterfaceType ?: return null
            val args = cit.typeArguments.orElse(null) ?: return null
            return if (args.size == 1) resolveTypeFqn(args[0]) else null
        }
        var cur: Node? = anchor
        while (cur != null) {
            when (cur) {
                is BlockStmt -> {
                    val child = findChildContaining(cur, anchor)
                    for (stmt in cur.statements) {
                        if (child != null && stmt === child) break
                        if (stmt.isExpressionStmt) {
                            val vde = stmt.asExpressionStmt().expression as? VariableDeclarationExpr ?: continue
                            val v = vde.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null) return extractArg0(v.type)
                        }
                    }
                }
                is CallableDeclaration<*> -> {
                    val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (p != null) return extractArg0(p.type)
                }
                is LambdaExpr -> {
                    val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (p != null) {
                        if (!p.type.isUnknownType) return extractArg0(p.type)
                        resolveStreamLambdaParamType(cur)?.let { raw ->
                            val lt = raw.indexOf('<')
                            val gt = raw.lastIndexOf('>')
                            if (lt > 0 && gt > lt + 1) {
                                val inner = stripGenerics(raw.substring(lt + 1, gt).trim())
                                if (inner.contains('.') && !inner.contains(',')) return inner
                            }
                        }
                        if (sourceSolver != null || targetSolver != null) {
                            runCatching { p.resolve().type.describe() }.getOrNull()?.let { desc ->
                                val lt = desc.indexOf('<')
                                val gt = desc.lastIndexOf('>')
                                if (lt > 0 && gt > lt + 1) {
                                    val inner = stripGenerics(desc.substring(lt + 1, gt).trim())
                                    if (inner.contains('.') && !inner.contains(',')) return inner
                                }
                            }
                        }
                        return null
                    }
                }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        val v = fd.variables.firstOrNull { it.nameAsString == varName }
                        if (v != null) return extractArg0(v.type)
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    fun findEnclosingTypeAndFqn(node: Node): Pair<TypeDeclaration<*>, String>? {
        val td = findEnclosingType(node) ?: return null
        return td to typeDeclFqn(td)
    }

    private fun findEnclosingType(node: Node): TypeDeclaration<*>? {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is TypeDeclaration<*>) return cur
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun findEnclosingTypeOrAnon(node: Node): Node? {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ObjectCreationExpr && cur.anonymousClassBody.isPresent) return cur
            if (cur is TypeDeclaration<*>) return cur
            cur = cur.parentNode.orElse(null)
        }
        return null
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
                    val v = cur.variableDeclarator
                    if (v.nameAsString == varName) {
                        return if (v.type.isVarType) {
                            resolveForEachElementType(cur.iterable)
                        } else {
                            resolveTypeFqn(v.type)
                        }
                    }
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
                    val p: Parameter? = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (p != null) {
                        if (!p.type.isUnknownType) return resolveTypeFqn(p.type)
                        val pIdx = cur.parameters.indexOf(p)
                        resolveEventLambdaParamType(cur, pIdx)?.let { return it }
                        resolveSameCuCallLambdaParamType(cur, pIdx)?.let { return it }
                        if (pIdx == 0) {
                            resolveStreamLambdaParamType(cur)?.let { return stripGenerics(it) }
                        }
                        if (sourceSolver != null || targetSolver != null) {
                            runCatching { p.resolve().type.describe() }.getOrNull()?.let { desc ->
                                val clean = stripGenerics(desc)
                                if (clean.contains('.') || clean in PRIMITIVES) return clean
                            }
                        }
                        return null
                    }
                }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        val v = fd.variables.firstOrNull { it.nameAsString == varName }
                        if (v != null) return resolveVarDeclType(v)
                    }
                    if (cur is ClassOrInterfaceDeclaration) {
                        for (ext in cur.extendedTypes) {
                            resolveTypeFqn(ext)?.let { sup ->
                                lookupFieldType(sup, varName)?.let { return it }
                            }
                        }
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

    private fun resolveStreamLambdaParamType(lambda: LambdaExpr): String? {
        if (lambda.parameters.size != 1) return null
        val call = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.arguments.size != 1 || call.getArgument(0) !== lambda) return null
        if (call.nameAsString !in setOf("filter", "map", "flatMap", "forEach", "forEachOrdered", "peek", "anyMatch", "allMatch", "noneMatch")) {
            return null
        }
        val sc = call.scope.orElse(null) ?: return null
        resolveStreamElementType(sc)?.let { return it }
        if (call.nameAsString == "forEach") {
            return extractSingleTypeArgFromExpr(sc)
        }
        return null
    }

    private fun resolveStreamElementType(expr: Expression): String? {
        if (expr !is MethodCallExpr) return null
        val sc = expr.scope.orElse(null) ?: return null
        return when (expr.nameAsString) {
            "filter", "peek", "distinct", "sorted", "limit", "skip", "parallel", "sequential", "unordered" ->
                resolveStreamElementType(sc)
            "stream" -> {
                if (expr.arguments.isNotEmpty()) return null
                extractSingleTypeArgFromExpr(sc)
            }
            "map" -> {
                if (expr.arguments.size != 1) return null
                val arg = expr.getArgument(0)
                if (arg is com.github.javaparser.ast.expr.MethodReferenceExpr && arg.identifier == "wrapAsHolder") {
                    val inner = resolveStreamElementType(sc) ?: return null
                    "net.minecraft.core.Holder<$inner>"
                } else null
            }
            else -> null
        }
    }

    private fun extractSingleTypeArgFromExpr(expr: Expression): String? {
        if (expr is NameExpr) return findDeclaredVariableTypeArg0(expr, expr.nameAsString)
        if (expr is FieldAccessExpr && sdk != null) {
            val ownerFqn = resolveStaticTypeExpr(expr.scope)?.replace('$', '.') ?: return null
            val sig = sdk.declaredMembersInSource(ownerFqn)?.fieldSignatures?.get(expr.nameAsString)
                ?: sdk.declaredMembersInTarget(ownerFqn)?.fieldSignatures?.get(expr.nameAsString)
                ?: return null
            val lt = sig.indexOf('<')
            val gt = sig.lastIndexOf('>')
            if (lt < 0 || gt <= lt + 2) return null
            val arg = sig.substring(lt + 1, gt)
            if (arg.startsWith("L") && arg.endsWith(";") && !arg.dropLast(1).contains(';')) {
                return arg.substring(1, arg.length - 1).substringBefore('<').replace('/', '.').replace('$', '.')
            }
        }
        return null
    }

    private fun resolveVarDeclType(v: VariableDeclarator): String? {
        if (v.type.isVarType) {
            return v.initializer.orElse(null)?.let { resolveExprType(it) }
        }
        return resolveTypeFqn(v.type)
    }

    private fun resolveSameCuCallLambdaParamType(lambda: LambdaExpr, paramIndex: Int): String? {
        if (paramIndex != 0) return null
        val parentCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val argIdx = parentCall.arguments.indexOfFirst { it === lambda }
        if (argIdx < 0) return null
        val enclType = findEnclosingType(parentCall) ?: return null
        val enclFqn = typeDeclFqn(enclType).replace('$', '.')
        val cands = enclType.members.filterIsInstance<MethodDeclaration>().filter {
            it.nameAsString == parentCall.nameAsString && it.parameters.size == parentCall.arguments.size
        }
        if (cands.size != 1) return null
        val targetMethod = cands[0]
        val scope = parentCall.scope.orElse(null)
        if (scope != null) {
            val scopeOk = when (scope) {
                is ThisExpr -> {
                    val qual = scope.typeName.orElse(null)?.asString()
                    qual == null || resolveQualifiedTypeFqn(qual, scope)?.replace('$', '.') == enclFqn
                }
                else -> {
                    if (!targetMethod.isStatic) {
                        false
                    } else {
                        val staticFqn = resolveStaticTypeExpr(scope)?.replace('$', '.')
                        staticFqn != null && staticFqn == enclFqn
                    }
                }
            }
            if (!scopeOk) return null
        }
        val paramType = targetMethod.parameters[argIdx].type as? ClassOrInterfaceType ?: return null
        val paramFqn = resolveTypeFqn(paramType)?.replace('$', '.') ?: return null
        if (paramFqn !in JAVA_UTIL_FUNCTION_TYPES) return null
        val typeArgs = paramType.typeArguments.orElse(null) ?: return null
        if (typeArgs.isEmpty()) return null
        return resolveTypeFqn(typeArgs[0])
    }

    private fun resolveEventLambdaParamType(lambda: LambdaExpr, paramIndex: Int): String? {
        if (paramIndex < 0) return null
        val parentCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (parentCall.nameAsString != "register") return null
        val argIdx = parentCall.arguments.indexOfFirst { it === lambda }
        if (argIdx < 0 || argIdx != parentCall.arguments.size - 1) return null
        val scopeFa = parentCall.scope.orElse(null) as? FieldAccessExpr ?: return null
        val ownerFqn = resolveStaticTypeExpr(scopeFa.scope)?.replace('$', '.') ?: return null
        val fieldName = scopeFa.nameAsString

        for (solver in listOfNotNull(sourceSolver, targetSolver)) {
            val solvedOwner = runCatching { solver.tryToSolveType(ownerFqn) }.getOrNull() ?: continue
            if (!solvedOwner.isSolved) continue
            val fieldDecl = runCatching { solvedOwner.correspondingDeclaration.getField(fieldName) }.getOrNull() ?: continue
            val fieldType = runCatching { fieldDecl.type }.getOrNull() ?: continue
            if (!fieldType.isReferenceType) continue
            val tpVals = runCatching { fieldType.asReferenceType().typeParametersValues() }.getOrNull() ?: continue
            if (tpVals.size != 1 || !tpVals[0].isReferenceType) continue
            val cbDecl = runCatching { tpVals[0].asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            val abstractMethods = cbDecl.declaredMethods.filter { !it.isStatic && it.isAbstract }
            if (abstractMethods.size == 1) {
                val sam = abstractMethods[0]
                if (paramIndex in 0 until sam.numberOfParams) {
                    val pDesc = runCatching { stripGenerics(sam.getParam(paramIndex).type.describe()) }.getOrNull()
                    if (pDesc != null && (pDesc.contains('.') || pDesc in PRIMITIVES)) {
                        return pDesc
                    }
                }
            }
        }
        return null
    }

    private fun resolveForEachElementType(iterable: Expression): String? {
        if (iterable is MethodCallExpr && iterable.nameAsString == "values" && iterable.arguments.isEmpty()) {
            val sc = iterable.scope.orElse(null)
            if (sc != null) {
                resolveStaticTypeExpr(sc)?.let { return it }
            }
        }
        if (iterable is NameExpr) {
            val declType = findDeclaredAstType(iterable, iterable.nameAsString)
            if (declType != null) {
                extractElementTypeFromAstType(declType)?.let { return it }
            }
        }
        if (sourceSolver != null || targetSolver != null) {
            runCatching { iterable.calculateResolvedType() }.getOrNull()?.let { rt ->
                if (rt.isArray) {
                    val elem = stripGenerics(rt.asArrayType().componentType.describe())
                    if (elem.contains('.') || elem in PRIMITIVES) return elem
                } else if (rt.isReferenceType) {
                    val tpVals = rt.asReferenceType().typeParametersValues()
                    if (tpVals.size == 1) {
                        val elem = stripGenerics(tpVals[0].describe())
                        if (elem.contains('.') || elem in PRIMITIVES) return elem
                    }
                }
            }
        }
        return null
    }

    private fun extractElementTypeFromAstType(t: Type): String? = when (t) {
        is ArrayType -> resolveTypeFqn(t.componentType)
        is ClassOrInterfaceType -> {
            val args = t.typeArguments.orElse(null)
            if (args != null && args.size == 1) resolveTypeFqn(args[0]) else null
        }
        else -> null
    }

    private fun findDeclaredAstType(anchor: Node, varName: String): Type? {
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
                                if (v != null && !v.type.isVarType) return v.type
                            }
                        }
                    }
                }
                is CallableDeclaration<*> -> {
                    val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (p != null) return p.type
                }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        val v = fd.variables.firstOrNull { it.nameAsString == varName }
                        if (v != null && !v.type.isVarType) return v.type
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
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

    companion object {
        private val PRIMITIVES = setOf("boolean", "byte", "short", "char", "int", "long", "float", "double", "void")

        private val JAVA_LANG_TYPES = setOf(
            "Object", "String", "Class", "System", "Math", "Integer", "Long", "Float", "Double",
            "Boolean", "Byte", "Short", "Character", "StringBuilder", "StringBuffer", "CharSequence",
            "Number", "Enum", "Void", "Record", "Thread", "Runnable", "Comparable", "Iterable",
            "AutoCloseable", "ClassLoader", "StackTraceElement", "Throwable", "Exception",
            "RuntimeException", "IllegalStateException", "IllegalArgumentException", "Error",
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

        private val JAVA_UTIL_FUNCTION_TYPES = setOf(
            "java.util.function.Function",
            "java.util.function.UnaryOperator",
            "java.util.function.Consumer",
            "java.util.function.Predicate",
        )

        val KNOWN_ENUM_CONSTANTS: Map<String, Set<String>> = mapOf(
            "net.minecraft.world.entity.EntitySpawnReason" to setOf(
                "NATURAL", "CHUNK_GENERATION", "SPAWNER", "STRUCTURE", "BREEDING",
                "MOB_SUMMONED", "JOCKEY", "EVENT", "CONVERSION", "REINFORCEMENT",
                "TRIGGERED", "BUCKET", "SPAWN_ITEM_USE", "COMMAND", "DISPENSER",
                "PATROL", "TRIAL_SPAWNER", "LOAD", "DIMENSION_TRAVEL",
            ),
            "net.minecraft.ChatFormatting" to setOf(
                "BLACK", "DARK_BLUE", "DARK_GREEN", "DARK_AQUA", "DARK_RED", "DARK_PURPLE",
                "GOLD", "GRAY", "DARK_GRAY", "BLUE", "GREEN", "AQUA", "RED", "LIGHT_PURPLE",
                "YELLOW", "WHITE", "OBFUSCATED", "BOLD", "STRIKETHROUGH", "UNDERLINE",
                "ITALIC", "RESET",
            ),
        )

        val OFFICIAL_HIERARCHY: Map<String, Set<String>> = mapOf(
            "net.minecraft.client.player.LocalPlayer" to setOf("net.minecraft.client.player.AbstractClientPlayer"),
            "net.minecraft.client.player.AbstractClientPlayer" to setOf("net.minecraft.world.entity.player.Player"),
            "net.minecraft.server.level.ServerPlayer" to setOf("net.minecraft.world.entity.player.Player"),
            "net.minecraft.world.entity.player.Player" to setOf("net.minecraft.world.entity.LivingEntity"),
            "net.minecraft.world.entity.LivingEntity" to setOf("net.minecraft.world.entity.Entity"),
            "net.minecraft.client.multiplayer.ClientLevel" to setOf("net.minecraft.world.level.Level"),
            "net.minecraft.server.level.ServerLevel" to setOf("net.minecraft.world.level.Level"),
            "net.minecraft.world.level.Level" to setOf("net.minecraft.world.level.CollisionGetter"),
            "net.minecraft.network.chat.MutableComponent" to setOf("net.minecraft.network.chat.Component"),
            "net.minecraft.network.chat.Component" to setOf("net.minecraft.network.chat.FormattedText"),
            "net.minecraft.world.level.block.PointedDripstoneBlock" to setOf("net.minecraft.world.level.block.SpeleothemBlock"),
            "net.minecraft.world.level.block.SpeleothemBlock" to setOf("net.minecraft.world.level.block.Block"),
            "net.minecraft.world.entity.monster.cubemob.Slime" to setOf("net.minecraft.world.entity.monster.cubemob.AbstractCubeMob"),
            "net.minecraft.world.entity.monster.cubemob.MagmaCube" to setOf("net.minecraft.world.entity.monster.cubemob.Slime"),
            "net.minecraft.core.BlockPos.MutableBlockPos" to setOf("net.minecraft.core.BlockPos"),
            "net.minecraft.core.BlockPos" to setOf("net.minecraft.core.Vec3i"),
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.BlockTagsProvider" to setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider"),
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.ItemTagsProvider" to setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider"),
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.EntityTypeTagsProvider" to setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider"),
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.FluidTagsProvider" to setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider"),
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.BlockEntityTypeTagsProvider" to setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider"),
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider" to setOf("net.minecraft.data.tags.TagsProvider"),
            "net.minecraft.data.tags.BlockItemTagAppender" to setOf("net.minecraft.data.tags.TagAppender"),
            "net.minecraft.data.tags.TagAppender" to setOf("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagAppender"),
        )

        val OFFICIAL_FIELD_TYPES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.client.Minecraft" to "player") to "net.minecraft.client.player.LocalPlayer",
            ("net.minecraft.client.Minecraft" to "level") to "net.minecraft.client.multiplayer.ClientLevel",
            ("net.minecraft.client.Minecraft" to "gui") to "net.minecraft.client.gui.Gui",
            ("net.minecraft.client.Minecraft" to "gameRenderer") to "net.minecraft.client.renderer.GameRenderer",
            ("net.minecraft.client.Minecraft" to "levelRenderer") to "net.minecraft.client.renderer.LevelRenderer",
            ("net.minecraft.client.Minecraft" to "screen") to "net.minecraft.client.gui.screens.Screen",
            ("net.minecraft.client.Minecraft" to "options") to "net.minecraft.client.Options",
            ("net.minecraft.client.Minecraft" to "font") to "net.minecraft.client.gui.Font",
            ("net.minecraft.client.gui.Gui" to "hud") to "net.minecraft.client.gui.Hud",
            ("net.minecraft.client.gui.screens.Screen" to "minecraft") to "net.minecraft.client.Minecraft",
            ("net.minecraft.client.gui.Gui" to "minecraft") to "net.minecraft.client.Minecraft",
            ("net.minecraft.client.gui.Hud" to "minecraft") to "net.minecraft.client.Minecraft",
        )

        val OFFICIAL_METHOD_RETURNS: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.client.Minecraft" to "getInstance") to "net.minecraft.client.Minecraft",
            ("net.minecraft.client.Minecraft" to "getWindow") to "com.mojang.blaze3d.platform.Window",
            ("net.minecraft.client.gui.Gui" to "screen") to "net.minecraft.client.gui.screens.Screen",
            ("net.minecraft.client.gui.Gui" to "overlay") to "net.minecraft.client.gui.screens.Overlay",
            ("net.minecraft.client.gui.Gui" to "chatListener") to "net.minecraft.client.multiplayer.chat.ChatListener",
            ("net.minecraft.client.gui.Gui" to "toastManager") to "net.minecraft.client.gui.components.toasts.ToastManager",
            ("net.minecraft.client.gui.Gui" to "splashManager") to "net.minecraft.client.resources.SplashManager",
            ("net.minecraft.client.renderer.GameRenderer" to "getMinecraft") to "net.minecraft.client.Minecraft",
            ("net.minecraft.client.renderer.GameRenderer" to "mainRenderTarget") to "com.mojang.blaze3d.pipeline.RenderTarget",
            ("net.minecraft.client.renderer.GameRenderer" to "renderBuffers") to "net.minecraft.client.renderer.RenderBuffers",
            ("net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context" to "client") to "net.minecraft.client.Minecraft",
            ("net.minecraft.world.phys.shapes.CollisionContext" to "empty") to "net.minecraft.world.phys.shapes.CollisionContext",
            ("net.minecraft.world.phys.shapes.CollisionContext" to "emptyWithFluidCollisions") to "net.minecraft.world.phys.shapes.CollisionContext",
            ("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider" to "builder") to "net.minecraft.data.tags.TagAppender",
            ("net.minecraft.data.tags.TagsProvider" to "tag") to "net.minecraft.data.tags.TagAppender",
            ("net.minecraft.data.tags.TagAppender" to "add") to "net.minecraft.data.tags.TagAppender",
            ("net.minecraft.data.tags.TagAppender" to "addAll") to "net.minecraft.data.tags.TagAppender",
            ("net.minecraft.data.tags.TagAppender" to "addTag") to "net.minecraft.data.tags.TagAppender",
            ("net.minecraft.data.tags.TagAppender" to "addOptional") to "net.minecraft.data.tags.TagAppender",
            ("net.minecraft.data.tags.TagAppender" to "addOptionalTag") to "net.minecraft.data.tags.TagAppender",
            ("net.minecraft.data.tags.TagAppender" to "setReplace") to "net.minecraft.data.tags.TagAppender",
            ("net.minecraft.data.tags.TagAppender" to "forceAddTag") to "net.minecraft.data.tags.TagAppender",
            ("net.minecraft.world.phys.shapes.CollisionContext" to "of") to "net.minecraft.world.phys.shapes.CollisionContext",
            ("net.minecraft.world.phys.shapes.CollisionContext" to "positionContext") to "net.minecraft.world.phys.shapes.CollisionContext",
            ("net.minecraft.world.phys.shapes.CollisionContext" to "placementContext") to "net.minecraft.world.phys.shapes.CollisionContext",
            ("net.minecraft.world.phys.shapes.CollisionContext" to "withPosition") to "net.minecraft.world.phys.shapes.CollisionContext",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "of") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "ofFullCopy") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "ofLegacyCopy") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "strength") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "destroyTime") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "explosionResistance") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "requiresCorrectToolForDrops") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "lightLevel") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "sound") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "isValidSpawn") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "isRedstoneConductor") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "isSuffocating") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "isViewBlocking") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "emissiveRendering") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "noOcclusion") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "noCollision") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "mapColor") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "setId") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "ignitedByLava") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "randomTicks") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "pushReaction") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "dynamicShape") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "instabreak") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "friction") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "speedFactor") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "jumpFactor") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "noLootTable") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "replaceable") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "instrument") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
        )
    }
}
