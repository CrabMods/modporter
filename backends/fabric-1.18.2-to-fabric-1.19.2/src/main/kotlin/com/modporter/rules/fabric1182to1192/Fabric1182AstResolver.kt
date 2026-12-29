package com.modporter.rules.fabric1182to1192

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
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver

/**
 * JLS-accurate lexical type, nested-shadowing, and FQN symbol resolver for Fabric 1.18.2 -> 1.19.2.
 * Enforces exact lexical precedence (local class / type param / nested member / enclosing type /
 * same-CU top-level / explicit import / same-package / wildcard / java.lang) before falling back
 * to JavaSymbolSolver, and resolves unimported fully-qualified type chains.
 */
internal class Fabric1182AstResolver(
    private val cu: CompilationUnit,
    private val allTypes: Map<String, TypeDeclaration<*>>,
    private val knownTypeFqns: Set<String> = DEFAULT_KNOWN_TYPES,
    private val typeSolver: TypeSolver? = null,
    private val symbolSolverActive: Boolean = false,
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

    private fun isKnownType(fqn: String): Boolean {
        val dot = fqn.replace('$', '.')
        val dollar = dot.replace('.', '$')
        if (dot in knownTypeFqns || fqn in knownTypeFqns || dot in allTypes) return true
        val solver = typeSolver ?: return false
        if (runCatching { solver.tryToSolveType(dot).isSolved }.getOrDefault(false)) return true
        if (dollar != dot && runCatching { solver.tryToSolveType(fqn).isSolved }.getOrDefault(false)) return true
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
        }
        if (isKnownType(clean)) return clean
        return null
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
        while (cur is FieldAccessExpr) cur = cur.scope
        return cur as? NameExpr
    }

    fun resolveStaticTypeExpr(expr: Expression): String? =
        when (expr) {
            is NameExpr -> {
                if (findDeclaredVariableType(expr, expr.nameAsString) != null) null
                else resolveUnqualifiedType(expr.nameAsString, expr)
            }
            is FieldAccessExpr -> {
                val root = rootNameExpr(expr)
                if (root != null && findDeclaredVariableType(root, root.nameAsString) != null) null
                else extractQualifiedNameChain(expr)?.let { resolveQualifiedTypeFqn(it, expr) }
            }
            else -> null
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

    fun resolveExprType(expr: Expression, sdkIndex: Fabric1182SdkContext.BytecodeIndex? = null): String? {
        when (expr) {
            is EnclosedExpr -> return resolveExprType(expr.inner, sdkIndex)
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
                findDeclaredVariableType(expr, expr.nameAsString, sdkIndex)?.let { return it }
                // Also inspect inherited fields on enclosing Minecraft/project class
                val enc = findEnclosingType(expr)
                if (enc is ClassOrInterfaceDeclaration && sdkIndex != null) {
                    for (sup in collectHierarchyFqns(enc, sdkIndex)) {
                        val fDesc = sdkIndex.findFieldDescriptor(sup, expr.nameAsString) ?: continue
                        descriptorToFqn(fDesc)?.let { return it }
                    }
                }
                return resolveUnqualifiedType(expr.nameAsString, expr)
            }
            is FieldAccessExpr -> {
                val scopeType = resolveExprType(expr.scope, sdkIndex)
                if (scopeType != null) {
                    for (candOwner in expandHierarchy(scopeType, sdkIndex)) {
                        if (sdkIndex != null) {
                            val fDesc = sdkIndex.findFieldDescriptor(candOwner, expr.nameAsString)
                            if (fDesc != null) descriptorToFqn(fDesc)?.let { return it }
                        }
                        KNOWN_FIELD_TYPES[candOwner to expr.nameAsString]?.let { return it }
                    }
                }
            }
            is MethodCallExpr -> {
                val scopeType = expr.scope.orElse(null)?.let { resolveStaticTypeExpr(it) ?: resolveExprType(it, sdkIndex) }
                    ?: findEnclosingType(expr)?.let { typeDeclFqn(it) }
                if (scopeType != null) {
                    val owners = expandHierarchy(scopeType, sdkIndex)
                    if (sdkIndex != null) {
                        for (candOwner in owners) {
                            val sigs = sdkIndex.findMethodsByArity(candOwner, expr.nameAsString, expr.arguments.size)
                            val retFqns = sigs.mapNotNull { descriptorToFqn(it.returnType) }.distinct()
                            if (retFqns.size == 1) return retFqns.single()
                        }
                    }
                    for (candOwner in owners) {
                        val projDecl = allTypes[candOwner] as? ClassOrInterfaceDeclaration
                        if (projDecl != null) {
                            val projCu = projDecl.findCompilationUnit().orElse(null)
                            if (projCu != null) {
                                val subResolver = if (projCu === cu) this else Fabric1182AstResolver(projCu, allTypes, knownTypeFqns, typeSolver, symbolSolverActive)
                                val retFqns = projDecl.methods
                                    .filter { it.nameAsString == expr.nameAsString && it.parameters.size == expr.arguments.size }
                                    .mapNotNull { subResolver.resolveTypeFqn(it.type) }
                                    .distinct()
                                if (retFqns.size == 1) return retFqns.single()
                            }
                        }
                        KNOWN_METHOD_RETURN_TYPES[Triple(candOwner, expr.nameAsString, expr.arguments.size)]?.let { return it }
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

    fun collectHierarchyFqns(cls: ClassOrInterfaceDeclaration, sdkIndex: Fabric1182SdkContext.BytecodeIndex?): Set<String> {
        val visited = linkedSetOf<String>()
        val queue = ArrayDeque<String>()
        fun enqueueType(t: ClassOrInterfaceType) {
            resolveTypeFqn(t)?.replace('$', '.')?.let { queue.addLast(it) }
        }
        cls.extendedTypes.forEach(::enqueueType)
        cls.implementedTypes.forEach(::enqueueType)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            sdkIndex?.collectSuperTypes(cur)?.forEach { s ->
                val dot = s.replace('$', '.')
                if (dot !in visited) visited.add(dot)
            }
            KNOWN_SUPER_TYPES[cur]?.forEach { sup ->
                if (sup !in visited) queue.addLast(sup)
            }
            val projDecl = allTypes[cur] as? ClassOrInterfaceDeclaration
            if (projDecl != null) {
                val projCu = projDecl.findCompilationUnit().orElse(null)
                if (projCu != null) {
                    val subResolver = Fabric1182AstResolver(projCu, allTypes, knownTypeFqns, typeSolver, symbolSolverActive)
                    projDecl.extendedTypes.forEach { ext ->
                        subResolver.resolveTypeFqn(ext)?.replace('$', '.')?.let { if (it !in visited) queue.addLast(it) }
                    }
                    projDecl.implementedTypes.forEach { imp ->
                        subResolver.resolveTypeFqn(imp)?.replace('$', '.')?.let { if (it !in visited) queue.addLast(it) }
                    }
                }
            }
        }
        return visited
    }

    fun isSubtypeOf(typeFqn: String?, expectedSuperFqn: String, sdkIndex: Fabric1182SdkContext.BytecodeIndex?): Boolean {
        if (typeFqn == null) return false
        val clean = typeFqn.replace('$', '.')
        if (clean == expectedSuperFqn) return true
        if (sdkIndex != null && sdkIndex.isSubtype(clean, expectedSuperFqn)) return true
        if (expectedSuperFqn in expandKnownParents(clean, sdkIndex)) return true
        val projDecl = allTypes[clean] as? ClassOrInterfaceDeclaration
        if (projDecl != null) {
            val projCu = projDecl.findCompilationUnit().orElse(null)
            if (projCu != null) {
                val subResolver = Fabric1182AstResolver(projCu, allTypes, knownTypeFqns, typeSolver, symbolSolverActive)
                val parents = subResolver.collectHierarchyFqns(projDecl, sdkIndex)
                if (expectedSuperFqn in parents) return true
            }
        }
        return false
    }

    fun expandHierarchy(fqn: String, sdkIndex: Fabric1182SdkContext.BytecodeIndex?): Set<String> {
        val out = linkedSetOf<String>()
        val queue = ArrayDeque<String>()
        val start = fqn.replace('$', '.')
        out.add(start)
        queue.addLast(start)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            sdkIndex?.collectSuperTypes(cur)?.forEach { s ->
                val d = s.replace('$', '.')
                if (out.add(d)) queue.addLast(d)
            }
            KNOWN_SUPER_TYPES[cur]?.forEach { sup ->
                if (out.add(sup)) queue.addLast(sup)
            }
            val projDecl = allTypes[cur] as? ClassOrInterfaceDeclaration
            if (projDecl != null) {
                val projCu = projDecl.findCompilationUnit().orElse(null)
                if (projCu != null) {
                    val subResolver = if (projCu === cu) this else Fabric1182AstResolver(projCu, allTypes, knownTypeFqns, typeSolver, symbolSolverActive)
                    for (t in projDecl.extendedTypes + projDecl.implementedTypes) {
                        val sup = subResolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                        if (out.add(sup)) queue.addLast(sup)
                    }
                }
            }
        }
        return out
    }

    private fun expandKnownParents(fqn: String, sdkIndex: Fabric1182SdkContext.BytecodeIndex?): Set<String> =
        expandHierarchy(fqn, sdkIndex)

    fun isPureExpression(expr: Expression): Boolean =
        when (expr) {
            is NameExpr,
            is com.github.javaparser.ast.expr.LiteralExpr,
            is ThisExpr,
            is SuperExpr -> true
            is EnclosedExpr -> isPureExpression(expr.inner)
            is CastExpr -> isPureExpression(expr.expression)
            is FieldAccessExpr -> isPureExpression(expr.scope)
            else -> false
        }

    fun isPureUuidExpression(expr: Expression, sdkIndex: Fabric1182SdkContext.BytecodeIndex? = null): Boolean {
        if (isPureExpression(expr)) return true
        if (expr is MethodCallExpr && expr.arguments.isEmpty()) {
            val sc = expr.scope.orElse(null)
            if (sc != null && isPureExpression(sc)) {
                val scType = resolveExprType(sc, sdkIndex)?.replace('$', '.')
                if (expr.nameAsString == "getUuid" && isSubtypeOf(scType, "net.minecraft.entity.Entity", sdkIndex)) return true
                if (expr.nameAsString == "getId" && scType == "com.mojang.authlib.GameProfile") return true
            }
        }
        return false
    }

    /**
     * Recognize only a closed index of every enum value by its serialized name. The map
     * must never escape, and the decoder may do nothing except get the unmodified key.
     */
    fun isEnumNameLookup(call: MethodCallExpr): Boolean {
        val owner = call.findAncestor(EnumDeclaration::class.java).orElse(null) ?: return false
        if (owner.entries.any { it.classBody.isNotEmpty() } ||
            owner.implementedTypes.none { resolveTypeFqn(it) == "net.minecraft.util.StringIdentifiable" }) return false
        val codec = call.parentNode.orElse(null) as? VariableDeclarator ?: return false
        if (owner.fields.none { it.isStatic && it.variables.any { v -> v === codec } }) return false
        fun reference(expr: Expression): String? {
            val ref = expr as? MethodReferenceExpr ?: return null
            if (ref.scope.toString() != owner.nameAsString || isSimpleNameInVariableScope(ref, owner.nameAsString)) return null
            return ref.identifier
        }
        if (reference(call.arguments[0]) != "values") return false
        val decoder = reference(call.arguments[1]) ?: return false
        fun returned(method: MethodDeclaration): Expression? {
            if (method.isSynchronized || method.isNative) return null
            val stmt = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
            return stmt.expression.orElse(null)
        }
        val lookup = owner.methods.singleOrNull { it.nameAsString == decoder } ?: return false
        val key = lookup.parameters.singleOrNull() ?: return false
        if (!lookup.isStatic || resolveTypeFqn(key.type) != "java.lang.String") return false
        val get = returned(lookup) as? MethodCallExpr ?: return false
        val map = get.scope.orElse(null) as? NameExpr ?: return false
        if (get.nameAsString != "get" || (get.arguments.singleOrNull() as? NameExpr)?.nameAsString != key.nameAsString) return false
        val field = owner.fields.singleOrNull { it.variables.singleOrNull()?.nameAsString == map.nameAsString } ?: return false
        if (!field.isStatic || !field.isPrivate || !field.isFinal ||
            resolveTypeFqn(field.elementType) != "java.util.Map" ||
            cu.findAll(SimpleName::class.java).count { it.identifier == map.nameAsString } != 2) return false
        val collect = field.variables.single().initializer.orElse(null) as? MethodCallExpr ?: return false
        val stream = collect.scope.orElse(null) as? MethodCallExpr ?: return false
        val values = stream.arguments.singleOrNull() as? MethodCallExpr ?: return false
        if (values.scope.isPresent || values.nameAsString != "values" || values.arguments.isNotEmpty() ||
            stream.nameAsString != "stream" || stream.scope.orElse(null)?.let(::resolveStaticTypeExpr) != "java.util.Arrays" ||
            collect.nameAsString != "collect") return false
        val toMap = collect.arguments.singleOrNull() as? MethodCallExpr ?: return false
        if (toMap.nameAsString != "toMap" || toMap.arguments.size != 2 ||
            toMap.scope.orElse(null)?.let(::resolveStaticTypeExpr) != "java.util.stream.Collectors") return false
        val identity = toMap.arguments[1] as? LambdaExpr ?: return false
        val item = identity.parameters.singleOrNull() ?: return false
        if ((identity.expressionBody.orElse(null) as? NameExpr)?.nameAsString != item.nameAsString) return false
        fun nameField(methodName: String): String? {
            val method = owner.methods.singleOrNull { it.nameAsString == methodName } ?: return null
            if (method.isStatic || method.parameters.isNotEmpty() || resolveTypeFqn(method.type) != "java.lang.String") return null
            val access = returned(method) as? FieldAccessExpr ?: return null
            if (access.scope !is ThisExpr || access.scope.asThisExpr().typeName.isPresent) return null
            return access.nameAsString
        }
        val serialized = nameField("asString") ?: return false
        if (nameField(reference(toMap.arguments[0]) ?: return false) != serialized) return false
        return owner.fields.any { f ->
            !f.isStatic && f.isFinal && f.variables.any { it.nameAsString == serialized && resolveTypeFqn(it.type) == "java.lang.String" }
        }
    }

    fun isSimpleNameInVariableScope(anchor: Node, name: String): Boolean =
        findDeclaredVariableType(anchor, name) != null

    fun isVariableShadowedBetween(outerScope: Node, innerAnchor: Node, varName: String): Boolean {
        var cur: Node? = innerAnchor
        while (cur != null && cur !== outerScope) {
            when (cur) {
                is BlockStmt -> {
                    val child = findChildContaining(cur, innerAnchor)
                    for (stmt in cur.statements) {
                        if (child != null && stmt === child) break
                        if (stmt.isExpressionStmt) {
                            val expr = stmt.asExpressionStmt().expression
                            if (expr is VariableDeclarationExpr && expr.variables.any { it.nameAsString == varName }) {
                                return true
                            }
                        }
                    }
                }
                is ForEachStmt -> if (cur.variableDeclarator.nameAsString == varName) return true
                is ForStmt -> {
                    for (init in cur.initialization) {
                        if (init is VariableDeclarationExpr && init.variables.any { it.nameAsString == varName }) {
                            return true
                        }
                    }
                }
                is TryStmt -> {
                    for (res in cur.resources) {
                        if (res is VariableDeclarationExpr && res.variables.any { it.nameAsString == varName }) {
                            return true
                        }
                    }
                }
                is CallableDeclaration<*> -> if (cur.parameters.any { it.nameAsString == varName }) return true
                is LambdaExpr -> if (cur.parameters.any { it.nameAsString == varName }) return true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun findEnclosingType(node: Node): TypeDeclaration<*>? {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is TypeDeclaration<*>) return cur
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun findDeclaredVariableType(
        anchor: Node,
        varName: String,
        sdkIndex: Fabric1182SdkContext.BytecodeIndex? = null,
    ): String? {
        return when (val binding = variableDeclaration(anchor, varName)) {
            is VariableDeclarator -> resolveVarDeclType(binding, sdkIndex)
            is Parameter -> {
                if (!binding.type.isUnknownType) return resolveTypeFqn(binding.type)
                val lambda = binding.parentNode.orElse(null) as? LambdaExpr ?: return null
                val index = lambda.parameters.indexOfFirst { it === binding }
                resolveInferredLambdaParamType(lambda, index, sdkIndex)?.let { return it }
                if (symbolSolverActive) {
                    runCatching { binding.resolve().type.describe() }.getOrNull()?.let { desc ->
                        val clean = stripGenerics(desc)
                        if (clean.contains('.') || clean in PRIMITIVES) return clean
                    }
                }
                null
            }
            else -> null
        }
    }

    // A cleanup may only consume a reference bound to the very same declaration.
    // An inherited field in a nested class can hide an enclosing resource.
    fun resourceBinding(ref: NameExpr): Node? = variableDeclaration(ref, ref.nameAsString, stopAtType = true)

    private fun variableDeclaration(anchor: Node, varName: String, stopAtType: Boolean = false): Node? {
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
                                if (v != null) return v
                            }
                        }
                    }
                }
                is ForEachStmt -> {
                    val v = cur.variableDeclarator
                    if (v.nameAsString == varName) return v
                }
                is ForStmt -> {
                    for (init in cur.initialization) {
                        if (init is VariableDeclarationExpr) {
                            val v = init.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null) return v
                        }
                    }
                }
                is TryStmt -> {
                    for (res in cur.resources) {
                        if (res is VariableDeclarationExpr) {
                            val v = res.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null) return v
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
                                if (v != null) return v
                            }
                        }
                    }
                }
                is CatchClause -> if (cur.parameter.nameAsString == varName) return cur.parameter
                is CallableDeclaration<*> -> cur.parameters.firstOrNull { it.nameAsString == varName }?.let { return it }
                is LambdaExpr -> cur.parameters.firstOrNull { it.nameAsString == varName }?.let { return it }
                is ObjectCreationExpr -> if (cur.anonymousClassBody.isPresent) {
                    for (field in cur.anonymousClassBody.get().filterIsInstance<FieldDeclaration>()) {
                        field.variables.firstOrNull { it.nameAsString == varName }?.let { return it }
                    }
                    if (stopAtType) return null
                }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        val v = fd.variables.firstOrNull { it.nameAsString == varName }
                        if (v != null) return v
                    }
                    if (stopAtType) return null
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun resolveInferredLambdaParamType(
        lambda: LambdaExpr,
        paramIdx: Int,
        sdkIndex: Fabric1182SdkContext.BytecodeIndex?,
    ): String? {
        var argNode: Node = lambda
        while (argNode.parentNode.orElse(null) is EnclosedExpr) {
            argNode = argNode.parentNode.get()
        }
        val parent = argNode.parentNode.orElse(null) ?: return null
        if (sdkIndex != null) {
            val fiFqns: List<String> = when (parent) {
                is CastExpr -> listOfNotNull(resolveTypeFqn(parent.type))
                is VariableDeclarator -> if (!parent.type.isVarType) listOfNotNull(resolveTypeFqn(parent.type)) else emptyList()
                is MethodCallExpr -> {
                    val argIdx = parent.arguments.indexOfFirst { it === argNode }
                    if (argIdx < 0) emptyList() else {
                        val ownerType = parent.scope.orElse(null)?.let { sc ->
                            resolveStaticTypeExpr(sc) ?: resolveExprType(sc, sdkIndex)
                        } ?: findEnclosingType(parent)?.let { typeDeclFqn(it) }
                        if (ownerType == null) emptyList() else {
                            sdkIndex.findMethodsByArity(ownerType, parent.nameAsString, parent.arguments.size)
                                .mapNotNull { sig -> descriptorToFqn(sig.paramTypes[argIdx]) }
                                .distinct()
                        }
                    }
                }
                is ObjectCreationExpr -> {
                    val argIdx = parent.arguments.indexOfFirst { it === argNode }
                    val ownerType = resolveTypeFqn(parent.type)
                    if (argIdx < 0 || ownerType == null) emptyList() else {
                        sdkIndex.findConstructorsByArity(ownerType, parent.arguments.size)
                            .mapNotNull { sig -> descriptorToFqn(sig.paramTypes[argIdx]) }
                            .distinct()
                    }
                }
                else -> emptyList()
            }
            if (fiFqns.isNotEmpty()) {
                val paramTypes = fiFqns.mapNotNull { fi ->
                    val sam = sdkIndex.findSingleAbstractMethod(fi, lambda.parameters.size) ?: return@mapNotNull null
                    descriptorToFqn(sam.paramTypes[paramIdx])
                }.distinct()
                paramTypes.singleOrNull()?.takeIf { it != "java.lang.Object" }?.let { return it }
            }
        }
        if (parent is MethodCallExpr) {
            val argIdx = parent.arguments.indexOfFirst { it === argNode }
            if (argIdx >= 0) {
                val ownerType = parent.scope.orElse(null)?.let { sc ->
                    resolveStaticTypeExpr(sc) ?: resolveExprType(sc, sdkIndex)
                } ?: findEnclosingType(parent)?.let { typeDeclFqn(it) }
                if (ownerType != null) {
                    val knownParams = KNOWN_SAM_CALL_PARAMS[Triple(ownerType, parent.nameAsString, parent.arguments.size to argIdx)]
                    if (knownParams != null && knownParams.size == lambda.parameters.size) {
                        return knownParams[paramIdx]
                    }
                }
            }
        }
        return null
    }

    private fun resolveVarDeclType(
        v: VariableDeclarator,
        sdkIndex: Fabric1182SdkContext.BytecodeIndex? = null,
    ): String? {
        if (v.type.isVarType) return v.initializer.orElse(null)?.let { resolveExprType(it, sdkIndex) }
        return resolveTypeFqn(v.type)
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

    private fun rewriteTypeNode(
        t: ClassOrInterfaceType,
        fqnRenameMap: Map<String, String>,
        importedTargets: Set<String>,
        onRewrite: (String, String, Int) -> Unit,
    ): Int {
        val resolved = resolveTypeFqn(t)?.replace('$', '.')
        val targetFqn = if (resolved != null) fqnRenameMap[resolved]?.takeIf { it != resolved } else null
        var count = 0
        t.typeArguments.ifPresent { args ->
            for (arg in args.toList()) {
                if (arg is ClassOrInterfaceType) {
                    count += rewriteTypeNode(arg, fqnRenameMap, importedTargets, onRewrite)
                }
            }
        }
        if (targetFqn != null && resolved != null) {
            val line = t.begin.map { it.line }.orElse(1)
            val wasQualified = t.scope.isPresent
            val targetSimple = targetFqn.substringAfterLast('.')
            val canShorten = !wasQualified && targetFqn in importedTargets &&
                isSimpleNameSafeAt(t, targetSimple, targetFqn, willImportTarget = true, allowVarCollision = true)
            val replacement = if (canShorten) {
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
            count += rewriteTypeNode(t, fqnRenameMap, importedTargets, onRewrite)
        }
        return count
    }

    companion object {
        private val PRIMITIVES = setOf("boolean", "byte", "short", "char", "int", "long", "float", "double", "void")

        private val JAVA_LANG_TYPES = setOf(
            "Object", "String", "Class", "System", "Math", "Integer", "Long", "Float", "Double",
            "Boolean", "Byte", "Short", "Character", "StringBuilder", "Throwable", "Exception",
            "RuntimeException", "IllegalStateException", "IllegalArgumentException", "Error",
        )

        val DEFAULT_KNOWN_TYPES: Set<String> = buildSet {
            addAll(
                listOf(
                    "net.minecraft.util.Identifier",
                    "net.minecraft.text.Text",
                    "net.minecraft.text.MutableText",
                    "net.minecraft.text.LiteralText",
                    "net.minecraft.text.TranslatableText",
                    "net.minecraft.text.KeybindText",
                    "net.minecraft.text.SelectorText",
                    "net.minecraft.text.ScoreText",
                    "net.minecraft.text.BaseText",
                    "net.minecraft.text.NbtText",
                    "net.minecraft.text.NbtText.EntityNbtText",
                    "net.minecraft.text.NbtText.BlockNbtText",
                    "net.minecraft.text.NbtText.StorageNbtText",
                    "net.minecraft.text.BlockNbtDataSource",
                    "net.minecraft.text.EntityNbtDataSource",
                    "net.minecraft.text.StorageNbtDataSource",
                    "net.minecraft.text.TextContent",
                    "net.minecraft.text.LiteralTextContent",
                    "net.minecraft.text.TranslatableTextContent",
                    "net.minecraft.text.KeybindTextContent",
                    "net.minecraft.text.SelectorTextContent",
                    "net.minecraft.text.ScoreTextContent",
                    "net.minecraft.command.CommandRegistryAccess",
                    "net.minecraft.command.argument.BlockStateArgumentType",
                    "net.minecraft.command.argument.BlockPredicateArgumentType",
                    "net.minecraft.command.argument.ItemStackArgumentType",
                    "net.minecraft.command.argument.ItemPredicateArgumentType",
                    "net.minecraft.tag.BiomeTags",
                    "net.minecraft.util.math.random.Random",
                    "java.util.Random",
                    "net.minecraft.world.dimension.DimensionType",
                    "net.minecraft.world.World",
                    "net.minecraft.server.world.ServerWorld",
                    "net.minecraft.client.world.ClientWorld",
                    "net.minecraft.entity.Entity",
                    "net.minecraft.entity.LivingEntity",
                    "net.minecraft.entity.player.PlayerEntity",
                    "net.minecraft.server.network.ServerPlayerEntity",
                    "net.minecraft.client.network.AbstractClientPlayerEntity",
                    "net.minecraft.client.network.ClientPlayerEntity",
                    "net.minecraft.network.MessageType",
                    "net.minecraft.client.gui.hud.ChatHud",
                    "net.minecraft.client.MinecraftClient",
                    "net.minecraft.resource.ResourceManager",
                    "net.minecraft.resource.ResourceFactory",
                    "net.minecraft.resource.Resource",
                    "net.minecraft.block.AbstractBlock",
                    "net.minecraft.block.Block",
                    "net.minecraft.screen.ScreenHandler",
                    "net.minecraft.server.MinecraftServer",
                    "net.minecraft.server.PlayerManager",
                    "net.minecraft.server.command.CommandManager",
                    "net.minecraft.command.argument.BlockArgumentParser",
                    "net.minecraft.util.registry.Registry",
                    "net.minecraft.client.MinecraftClient",
                    "net.minecraft.client.render.WorldRenderer",
                    "net.minecraft.client.sound.SoundManager",
                    "net.minecraft.client.sound.SoundInstance",
                    "net.minecraft.util.math.BlockPos",
                    "net.minecraft.client.option.GameOptions",
                    "net.minecraft.client.option.SimpleOption",
                    "net.minecraft.resource.Resource",
                    "org.spongepowered.asm.mixin.Mixin",
                    "org.spongepowered.asm.mixin.injection.At",
                    "org.spongepowered.asm.mixin.injection.Inject",
                    "org.spongepowered.asm.mixin.injection.Redirect",
                    "org.spongepowered.asm.mixin.injection.callback.CallbackInfo",
                    "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable",
                    "net.minecraft.util.StringIdentifiable",
                    "net.minecraft.tag.TagKey",
                    "net.minecraft.tag.Tag",
                    "net.minecraft.world.biome.Biome",
                    "net.minecraft.world.biome.Biome.Category",
                    "net.minecraft.world.gen.feature.StructureFeature",
                    "net.minecraft.world.gen.feature.ConfiguredStructureFeature",
                    "net.minecraft.client.option.Option",
                    "net.minecraft.client.option.DoubleOption",
                    "net.minecraft.client.option.CyclingOption",
                    "net.minecraft.client.option.LogarithmicOption",
                    "net.minecraft.client.option.FullscreenOption",
                    "net.minecraft.network.packet.s2c.play.MobSpawnS2CPacket",
                    "net.minecraft.network.packet.s2c.play.PaintingSpawnS2CPacket",
                    "net.minecraft.network.packet.s2c.play.VibrationS2CPacket",
                    "net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback",
                    "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback",
                    "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking",
                    "net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking",
                    "net.fabricmc.fabric.api.networking.v1.ClientPlayNetworking",
                    "net.fabricmc.fabric.api.networking.v1.PacketSender",
                    "net.minecraft.server.network.ServerPlayNetworkHandler",
                    "net.minecraft.server.filter.TextStream",
                    "net.minecraft.server.filter.TextStream.Message",
                    "net.minecraft.server.network.ServerLoginNetworkHandler",
                    "net.minecraft.client.network.ClientPlayNetworkHandler",
                    "net.minecraft.network.PacketByteBuf",
                    "net.fabricmc.fabric.api.client.rendereregistry.v1.EntityRendererRegistry",
                    "net.fabricmc.fabric.api.client.rendereregistry.v1.BlockEntityRendererRegistry",
                    "net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry",
                    "net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry",
                    "net.fabricmc.fabric.api.biome.v1.BiomeSelectors",
                    "net.fabricmc.fabric.api.transfer.v1.storage.Storage",
                    "net.fabricmc.fabric.api.transfer.v1.storage.StorageUtil",
                    "net.fabricmc.fabric.api.loot.v1.event.LootTableLoadingCallback",
                    "net.fabricmc.fabric.api.network.ClientSidePacketRegistry",
                    "net.fabricmc.fabric.api.network.ServerSidePacketRegistry",
                    "net.fabricmc.fabric.api.network.PacketConsumer",
                    "net.fabricmc.fabric.api.network.PacketContext",
                    "net.fabricmc.fabric.api.network.PacketRegistry",
                    "net.fabricmc.fabric.api.container.ContainerProviderRegistry",
                    "net.fabricmc.fabric.api.container.ContainerFactory",
                    "net.fabricmc.fabric.api.client.screen.ScreenProviderRegistry",
                    "net.fabricmc.fabric.api.client.screen.ContainerScreenFactory",
                    "net.fabricmc.fabric.api.registry.CommandRegistry",
                    "net.fabricmc.fabric.api.server.PlayerStream",
                )
            )
            addAll(Fabric1182Mappings.classRenames.keys)
            addAll(Fabric1182Mappings.classRenames.values)
        }

        val KNOWN_SUPER_TYPES: Map<String, List<String>> = mapOf(
            "net.minecraft.server.world.ServerWorld" to listOf("net.minecraft.world.World"),
            "net.minecraft.client.world.ClientWorld" to listOf("net.minecraft.world.World"),
            "net.minecraft.entity.LivingEntity" to listOf("net.minecraft.entity.Entity"),
            "net.minecraft.entity.player.PlayerEntity" to listOf("net.minecraft.entity.LivingEntity"),
            "net.minecraft.server.network.ServerPlayerEntity" to listOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.client.network.AbstractClientPlayerEntity" to listOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.client.network.ClientPlayerEntity" to listOf("net.minecraft.client.network.AbstractClientPlayerEntity"),
            "net.minecraft.block.Block" to listOf("net.minecraft.block.AbstractBlock"),
            "net.minecraft.resource.ResourceManager" to listOf("net.minecraft.resource.ResourceFactory"),
            "net.minecraft.text.MutableText" to listOf("net.minecraft.text.Text"),
            "net.minecraft.text.BaseText" to listOf("net.minecraft.text.MutableText"),
            "net.minecraft.text.LiteralText" to listOf("net.minecraft.text.BaseText"),
            "net.minecraft.text.TranslatableText" to listOf("net.minecraft.text.BaseText"),
            "net.minecraft.text.KeybindText" to listOf("net.minecraft.text.BaseText"),
            "net.minecraft.text.SelectorText" to listOf("net.minecraft.text.BaseText"),
            "net.minecraft.text.ScoreText" to listOf("net.minecraft.text.BaseText"),
        )

        val KNOWN_METHOD_RETURN_TYPES: Map<Triple<String, String, Int>, String> = mapOf(
            Triple("net.minecraft.world.World", "getDimension", 0) to "net.minecraft.world.dimension.DimensionType",
            Triple("net.minecraft.world.World", "getRandom", 0) to "java.util.Random",
            Triple("net.minecraft.entity.Entity", "getRandom", 0) to "java.util.Random",
            Triple("net.minecraft.client.MinecraftClient", "getInstance", 0) to "net.minecraft.client.MinecraftClient",
            Triple("net.minecraft.client.MinecraftClient", "getResourceManager", 0) to "net.minecraft.resource.ResourceManager",
            Triple("net.minecraft.server.MinecraftServer", "getPlayerManager", 0) to "net.minecraft.server.PlayerManager",
            Triple("net.minecraft.text.Text", "of", 1) to "net.minecraft.text.Text",
            Triple("net.minecraft.resource.ResourceFactory", "getResource", 1) to "net.minecraft.resource.Resource",
            Triple("net.minecraft.resource.ResourceFactory", "getResourceOrThrow", 1) to "net.minecraft.resource.Resource",
        )

        val KNOWN_FIELD_TYPES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.world.World" to "random") to "java.util.Random",
            ("net.minecraft.entity.Entity" to "random") to "java.util.Random",
            ("net.minecraft.util.math.MathHelper" to "RANDOM") to "java.util.Random",
            ("net.minecraft.client.MinecraftClient" to "options") to "net.minecraft.client.option.GameOptions",
        )

        /**
         * Official Fabric API v1 networking callback SAM parameter types when Fabric API
         * submodules are resolved via Maven POM rather than embedded in the umbrella JAR.
         */
        val KNOWN_SAM_CALL_PARAMS: Map<Triple<String, String, Pair<Int, Int>>, List<String>> = mapOf(
            Triple("net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking", "registerGlobalReceiver", 2 to 1) to listOf(
                "net.minecraft.server.MinecraftServer",
                "net.minecraft.server.network.ServerPlayerEntity",
                "net.minecraft.server.network.ServerPlayNetworkHandler",
                "net.minecraft.network.PacketByteBuf",
                "net.fabricmc.fabric.api.networking.v1.PacketSender",
            ),
            Triple("net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking", "registerReceiver", 3 to 2) to listOf(
                "net.minecraft.server.MinecraftServer",
                "net.minecraft.server.network.ServerPlayerEntity",
                "net.minecraft.server.network.ServerPlayNetworkHandler",
                "net.minecraft.network.PacketByteBuf",
                "net.fabricmc.fabric.api.networking.v1.PacketSender",
            ),
            Triple("net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking", "registerGlobalReceiver", 2 to 1) to listOf(
                "net.minecraft.server.MinecraftServer",
                "net.minecraft.server.network.ServerLoginNetworkHandler",
                "boolean",
                "net.minecraft.network.PacketByteBuf",
                "net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking.LoginSynchronizer",
                "net.fabricmc.fabric.api.networking.v1.PacketSender",
            ),
            Triple("net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking", "registerReceiver", 3 to 2) to listOf(
                "net.minecraft.server.MinecraftServer",
                "net.minecraft.server.network.ServerLoginNetworkHandler",
                "boolean",
                "net.minecraft.network.PacketByteBuf",
                "net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking.LoginSynchronizer",
                "net.fabricmc.fabric.api.networking.v1.PacketSender",
            ),
            Triple("net.fabricmc.fabric.api.networking.v1.ClientPlayNetworking", "registerGlobalReceiver", 2 to 1) to listOf(
                "net.minecraft.client.MinecraftClient",
                "net.minecraft.client.network.ClientPlayNetworkHandler",
                "net.minecraft.network.PacketByteBuf",
                "net.fabricmc.fabric.api.networking.v1.PacketSender",
            ),
            Triple("net.fabricmc.fabric.api.networking.v1.ClientPlayNetworking", "registerReceiver", 2 to 1) to listOf(
                "net.minecraft.client.MinecraftClient",
                "net.minecraft.client.network.ClientPlayNetworkHandler",
                "net.minecraft.network.PacketByteBuf",
                "net.fabricmc.fabric.api.networking.v1.PacketSender",
            ),
        )

        fun descriptorToFqn(desc: String): String? =
            when {
                desc.startsWith("L") && desc.endsWith(";") -> desc.substring(1, desc.length - 1).replace('/', '.').replace('$', '.')
                desc == "Z" -> "boolean"
                desc == "B" -> "byte"
                desc == "S" -> "short"
                desc == "C" -> "char"
                desc == "I" -> "int"
                desc == "J" -> "long"
                desc == "F" -> "float"
                desc == "D" -> "double"
                desc == "V" -> "void"
                else -> null
            }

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
