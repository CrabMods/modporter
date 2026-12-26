package com.modporter.rules.fabric1192to1182

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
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
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver

/**
 * JLS lexical + project + SDK-bytecode AST resolver for Fabric 1.19.2 -> Fabric 1.18.2.
 */
internal class Fabric1192AstResolver(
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
    private val wildcardPackages: List<String> = cu.imports
        .filter { !it.isStatic && it.isAsterisk }
        .map { it.nameAsString }

    private fun isKnownType(fqn: String): Boolean {
        if (fqn in knownTypeFqns || fqn in allTypes) return true
        val ts = typeSolver
        if (ts != null) {
            val r = runCatching { ts.tryToSolveType(fqn) }.getOrNull()
            if (r != null && r.isSolved) return true
        }
        return false
    }

    private fun typeDeclFqn(td: TypeDeclaration<*>): String {
        val parts = mutableListOf(td.nameAsString)
        var p = td.parentNode.orElse(null)
        while (p is TypeDeclaration<*>) {
            parts.add(p.nameAsString)
            p = p.parentNode.orElse(null)
        }
        parts.reverse()
        return if (pkgName.isEmpty()) parts.joinToString(".") else "$pkgName.${parts.joinToString(".")}"
    }

    private fun findLexicalType(simpleName: String, anchor: Node?): String? {
        var cur: Node? = anchor
        while (cur != null) {
            when (cur) {
                is BlockStmt -> {
                    for (stmt in cur.statements) {
                        if (stmt is LocalClassDeclarationStmt && stmt.classDeclaration.nameAsString == simpleName) {
                            return "<local>:$simpleName"
                        }
                    }
                }
                is TypeDeclaration<*> -> {
                    if (cur.nameAsString == simpleName) return typeDeclFqn(cur)
                    val nested = cur.members.filterIsInstance<TypeDeclaration<*>>().firstOrNull { it.nameAsString == simpleName }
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
        if (headLex != null && !headLex.startsWith("<typevar>:") && !headLex.startsWith("<local>:")) {
            return "$headLex.$tail"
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
            is TypeExpr -> resolveTypeFqn(expr.type)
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

    fun resolveExprType(expr: Expression, sdkIndex: Fabric1192SdkContext.BytecodeIndex? = null): String? {
        when (expr) {
            is EnclosedExpr -> return resolveExprType(expr.inner, sdkIndex)
            is CastExpr -> return resolveTypeFqn(expr.type)
            is ObjectCreationExpr -> return resolveTypeFqn(expr.type)
            is ThisExpr -> return findEnclosingType(expr)?.let { typeDeclFqn(it) }
            is SuperExpr -> {
                val td = findEnclosingType(expr) as? ClassOrInterfaceDeclaration ?: return null
                return td.extendedTypes.firstOrNull()?.let { resolveTypeFqn(it) }
            }
            is NameExpr -> {
                findDeclaredVariableType(expr, expr.nameAsString, sdkIndex)?.let { return it }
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
                                val subResolver = if (projCu === cu) this else Fabric1192AstResolver(projCu, allTypes, knownTypeFqns, typeSolver, symbolSolverActive)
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

    fun collectHierarchyFqns(cls: ClassOrInterfaceDeclaration, sdkIndex: Fabric1192SdkContext.BytecodeIndex?): Set<String> {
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
                    val subResolver = if (projCu === cu) this else Fabric1192AstResolver(projCu, allTypes, knownTypeFqns, typeSolver, symbolSolverActive)
                    for (t in projDecl.extendedTypes + projDecl.implementedTypes) {
                        val sup = subResolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                        if (sup !in visited) queue.addLast(sup)
                    }
                }
            }
        }
        return visited
    }

    fun expandHierarchy(fqn: String, sdkIndex: Fabric1192SdkContext.BytecodeIndex?): Set<String> {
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
                    val subResolver = if (projCu === cu) this else Fabric1192AstResolver(projCu, allTypes, knownTypeFqns, typeSolver, symbolSolverActive)
                    for (t in projDecl.extendedTypes + projDecl.implementedTypes) {
                        val sup = subResolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                        if (out.add(sup)) queue.addLast(sup)
                    }
                }
            }
        }
        return out
    }

    fun isSubtypeOf(typeFqn: String?, expectedSuperFqn: String, sdkIndex: Fabric1192SdkContext.BytecodeIndex?): Boolean {
        if (typeFqn == null) return false
        val clean = typeFqn.replace('$', '.')
        if (clean == expectedSuperFqn) return true
        if (sdkIndex != null && sdkIndex.isSubtype(clean, expectedSuperFqn)) return true
        return expectedSuperFqn in expandHierarchy(clean, sdkIndex)
    }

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
        sdkIndex: Fabric1192SdkContext.BytecodeIndex? = null,
    ): String? {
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
                                if (v != null) return resolveVarDeclType(v, sdkIndex)
                            }
                        }
                    }
                }
                is ForEachStmt -> if (cur.variableDeclarator.nameAsString == varName) return resolveVarDeclType(cur.variableDeclarator, sdkIndex)
                is ForStmt -> {
                    for (init in cur.initialization) {
                        if (init is VariableDeclarationExpr) {
                            val v = init.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null) return resolveVarDeclType(v, sdkIndex)
                        }
                    }
                }
                is TryStmt -> {
                    for (res in cur.resources) {
                        if (res is VariableDeclarationExpr) {
                            val v = res.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null) return resolveVarDeclType(v, sdkIndex)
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
                                if (v != null) return resolveVarDeclType(v, sdkIndex)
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
                        if (!p.type.isUnknownType) return resolveTypeFqn(p.type)
                        resolveInferredLambdaParamType(cur, idx, sdkIndex)?.let { return it }
                        if (symbolSolverActive) {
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
                        if (v != null) return resolveVarDeclType(v, sdkIndex)
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun resolveInferredLambdaParamType(
        lambda: LambdaExpr,
        paramIdx: Int,
        sdkIndex: Fabric1192SdkContext.BytecodeIndex?,
    ): String? {
        var argNode: Node = lambda
        while (argNode.parentNode.orElse(null) is EnclosedExpr) argNode = argNode.parentNode.get()
        val parent = argNode.parentNode.orElse(null) ?: return null
        if (parent is MethodCallExpr && lambda.parameters.size == 1 && paramIdx == 0 &&
            parent.nameAsString in setOf("forEach", "removeIf", "filter", "map", "flatMap", "anyMatch", "allMatch", "noneMatch")
        ) {
            val recv = parent.scope.orElse(null)
            if (recv != null) {
                resolveCollectionElementType(recv, sdkIndex)?.let { return it }
            }
        }
        if (sdkIndex != null && parent is MethodCallExpr &&
            parent.nameAsString == "register" && parent.arguments.size == 1 && parent.arguments[0] === argNode
        ) {
            val sc = parent.scope.orElse(null)
            if (sc is FieldAccessExpr) {
                val fieldOwner = resolveStaticTypeExpr(sc.scope) ?: resolveExprType(sc.scope, sdkIndex)
                if (fieldOwner != null) {
                    val eventTypeArg = sdkIndex.findFieldTypeArg(fieldOwner, sc.nameAsString)
                    if (eventTypeArg != null) {
                        val sam = sdkIndex.findSingleAbstractMethod(eventTypeArg, lambda.parameters.size)
                        val paramDesc = sam?.paramTypes?.getOrNull(paramIdx)
                        paramDesc?.let { descriptorToFqn(it) }?.takeIf { it != "java.lang.Object" }?.let { return it }
                    }
                }
            }
        }
        if (sdkIndex != null && parent is MethodCallExpr) {
            val argIdx = parent.arguments.indexOfFirst { it === argNode }
            if (argIdx >= 0) {
                val ownerType = parent.scope.orElse(null)?.let { sc ->
                    resolveStaticTypeExpr(sc) ?: resolveExprType(sc, sdkIndex)
                } ?: findEnclosingType(parent)?.let { typeDeclFqn(it) }
                if (ownerType != null) {
                    val fiFqns = sdkIndex.findMethodsByArity(ownerType, parent.nameAsString, parent.arguments.size)
                        .mapNotNull { sig -> descriptorToFqn(sig.paramTypes[argIdx]) }
                        .distinct()
                    val paramTypes = fiFqns.mapNotNull { fi ->
                        val sam = sdkIndex.findSingleAbstractMethod(fi, lambda.parameters.size) ?: return@mapNotNull null
                        descriptorToFqn(sam.paramTypes[paramIdx])
                    }.distinct()
                    paramTypes.singleOrNull()?.takeIf { it != "java.lang.Object" }?.let { return it }
                }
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
                    if (knownParams != null && knownParams.size == lambda.parameters.size) return knownParams[paramIdx]
                }
            }
        }
        return null
    }

    private fun resolveCollectionElementType(
        expr: Expression,
        sdkIndex: Fabric1192SdkContext.BytecodeIndex?,
    ): String? {
        when (expr) {
            is EnclosedExpr -> return resolveCollectionElementType(expr.inner, sdkIndex)
            is MethodCallExpr -> {
                if (expr.nameAsString == "stream" && expr.arguments.isEmpty()) {
                    return expr.scope.orElse(null)?.let { resolveCollectionElementType(it, sdkIndex) }
                }
                val ownerType = expr.scope.orElse(null)?.let { sc ->
                    resolveStaticTypeExpr(sc) ?: resolveExprType(sc, sdkIndex)
                } ?: findEnclosingType(expr)?.let { typeDeclFqn(it) } ?: return null
                sdkIndex?.findMethodReturnTypeArg(ownerType, expr.nameAsString, expr.arguments.size)?.let { return it }
                KNOWN_COLLECTION_ELEMENT_RETURNS[Triple(ownerType.replace('$', '.'), expr.nameAsString, expr.arguments.size)]?.let { return it }
                return null
            }
            is NameExpr -> {
                val astType = findDeclaredVariableAstType(expr, expr.nameAsString, sdkIndex) ?: return null
                val cit = astType as? ClassOrInterfaceType ?: return null
                val firstArg = cit.typeArguments.orElse(null)?.firstOrNull() ?: return null
                return resolveTypeFqn(firstArg)?.replace('$', '.')
            }
            else -> return null
        }
    }

    private fun findDeclaredVariableAstType(
        anchor: Node,
        varName: String,
        sdkIndex: Fabric1192SdkContext.BytecodeIndex?,
    ): com.github.javaparser.ast.type.Type? {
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
                                if (v != null) {
                                    if (!v.type.isVarType) return v.type
                                    val elem = v.initializer.orElse(null)?.let { resolveCollectionElementType(it, sdkIndex) }
                                    if (elem != null) return ClassOrInterfaceType(null, "java.util.Collection").setTypeArguments(buildQualifiedType(elem))
                                    return null
                                }
                            }
                        }
                    }
                }
                is ForStmt -> {
                    for (init in cur.initialization) {
                        if (init is VariableDeclarationExpr) {
                            val v = init.variables.firstOrNull { it.nameAsString == varName }
                            if (v != null && !v.type.isVarType) return v.type
                        }
                    }
                }
                is CallableDeclaration<*> -> {
                    cur.parameters.firstOrNull { it.nameAsString == varName }?.let { return it.type }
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

    private fun resolveVarDeclType(v: VariableDeclarator, sdkIndex: Fabric1192SdkContext.BytecodeIndex? = null): String? {
        if (v.type.isVarType) return v.initializer.orElse(null)?.let { resolveExprType(it, sdkIndex) }
        return resolveTypeFqn(v.type)
    }

    private fun findChildContaining(parent: Node, descendant: Node): Node? {
        var cur: Node? = descendant
        while (cur != null && cur.parentNode.orElse(null) !== parent) cur = cur.parentNode.orElse(null)
        return cur
    }

    fun buildQualifiedType(fqn: String, original: ClassOrInterfaceType? = null): ClassOrInterfaceType {
        val parts = fqn.replace('$', '.').split('.')
        var current: ClassOrInterfaceType? = null
        for (part in parts) current = ClassOrInterfaceType(current, part)
        if (original != null) {
            original.typeArguments.ifPresent { args -> current!!.setTypeArguments(NodeList(args.map { it.clone() })) }
            original.annotations.forEach { ann -> current!!.addAnnotation(ann.clone()) }
        }
        return current!!
    }

    fun buildQualifiedExpr(fqn: String): Expression {
        val parts = fqn.replace('$', '.').split('.')
        var current: Expression = NameExpr(parts[0])
        for (i in 1 until parts.size) current = FieldAccessExpr(current, parts[i])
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
                if (arg is ClassOrInterfaceType) count += rewriteTypeNode(arg, fqnRenameMap, importedTargets, onRewrite)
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
        t.scope.ifPresent { sc -> count += rewriteTypeNode(sc, fqnRenameMap, importedTargets, onRewrite) }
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
            !(p is ClassOrInterfaceType && p.scope.orElse(null) === t)
        }
        for (root in roots) {
            if (!root.parentNode.isPresent) continue
            count += rewriteTypeNode(root, fqnRenameMap, importedTargets, onRewrite)
        }
        return count
    }

    companion object {
        private val PRIMITIVES = setOf("boolean", "byte", "short", "char", "int", "long", "float", "double", "void")

        private val JAVA_LANG_TYPES = setOf(
            "Object", "String", "Boolean", "Byte", "Short", "Character", "Integer", "Long", "Float", "Double",
            "Number", "Math", "System", "Throwable", "Exception", "RuntimeException", "Error", "IllegalArgumentException",
            "IllegalStateException", "NullPointerException", "Class", "Enum", "Iterable", "Comparable", "Runnable",
            "Thread", "Override", "Deprecated", "SuppressWarnings", "FunctionalInterface", "Void", "CharSequence",
        )

        val DEFAULT_KNOWN_TYPES: Set<String> = buildSet {
            addAll(
                listOf(
                    "net.minecraft.text.Text",
                    "net.minecraft.text.MutableText",
                    "net.minecraft.text.LiteralText",
                    "net.minecraft.text.TranslatableText",
                    "net.minecraft.text.KeybindText",
                    "net.minecraft.text.SelectorText",
                    "net.minecraft.text.ScoreText",
                    "net.minecraft.text.NbtText",
                    "net.minecraft.text.TextContent",
                    "net.minecraft.text.LiteralTextContent",
                    "net.minecraft.text.TranslatableTextContent",
                    "net.minecraft.text.KeybindTextContent",
                    "net.minecraft.text.SelectorTextContent",
                    "net.minecraft.text.ScoreTextContent",
                    "net.minecraft.text.BlockNbtDataSource",
                    "net.minecraft.text.EntityNbtDataSource",
                    "net.minecraft.text.StorageNbtDataSource",
                    "net.minecraft.util.math.random.Random",
                    "java.util.Random",
                    "net.minecraft.util.Util",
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
                    "net.minecraft.server.MinecraftServer",
                    "net.minecraft.server.PlayerManager",
                    "net.minecraft.server.command.CommandManager",
                    "net.minecraft.command.CommandRegistryAccess",
                    "net.minecraft.command.argument.BlockStateArgumentType",
                    "net.minecraft.command.argument.BlockPredicateArgumentType",
                    "net.minecraft.command.argument.ItemStackArgumentType",
                    "net.minecraft.command.argument.ItemPredicateArgumentType",
                    "net.minecraft.resource.Resource",
                    "net.minecraft.resource.ResourceFactory",
                    "net.minecraft.resource.ResourceManager",
                    "net.minecraft.block.AbstractBlock",
                    "net.minecraft.block.Block",
                    "net.minecraft.util.StringIdentifiable",
                    "net.minecraft.tag.TagKey",
                    "net.minecraft.client.MinecraftClient",
                    "net.minecraft.client.option.GameOptions",
                    "net.minecraft.client.option.SimpleOption",
                    "net.minecraft.network.message.SignedMessage",
                    "net.minecraft.network.encryption.PlayerPublicKey",
                    "net.minecraft.network.message.MessageSignatureData",
                    "net.minecraft.network.message.MessageMetadata",
                    "net.minecraft.entity.mob.WardenEntity",
                    "net.minecraft.entity.passive.AllayEntity",
                    "net.minecraft.entity.passive.FrogEntity",
                    "net.minecraft.entity.passive.TadpoleEntity",
                    "net.minecraft.block.SculkShriekerBlock",
                    "net.minecraft.block.SculkCatalystBlock",
                    "net.minecraft.block.entity.SculkSpreadManager",
                    "net.minecraft.item.GoatHornItem",
                    "net.minecraft.world.gen.structure.Structure",
                    "net.minecraft.world.gen.structure.StructureType",
                    "net.minecraft.structure.StructureSet",
                    "net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback",
                    "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback",
                    "net.fabricmc.fabric.api.loot.v2.LootTableEvents",
                    "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking",
                    "net.fabricmc.fabric.api.networking.v1.ClientPlayNetworking",
                    "net.fabricmc.fabric.mixin.object.builder.SpawnRestrictionAccessor",
                    "net.minecraft.entity.SpawnRestriction",
                    "net.minecraft.entity.mob.MobEntity",
                    "net.minecraft.world.Heightmap",
                    "net.minecraft.util.math.BlockPos",
                    "net.minecraft.util.math.MathHelper",
                    "net.minecraft.client.gui.screen.Screen",
                    "net.minecraft.client.gui.widget.EntryListWidget",
                    "net.minecraft.client.util.math.MatrixStack",
                    "net.minecraft.client.render.WorldRenderer",
                    "net.minecraft.client.render.BackgroundRenderer",
                    "net.minecraft.client.render.LightmapTextureManager",
                    "net.minecraft.client.render.Camera",
                    "net.minecraft.server.world.ServerChunkManager",
                    "net.minecraft.command.argument.BlockArgumentParser",
                    "net.minecraft.world.level.storage.LevelStorage",
                    "net.minecraft.resource.ResourcePackManager",
                    "net.minecraft.server.SaveLoader",
                    "net.minecraft.client.main.Main",
                    "net.minecraft.server.integrated.IntegratedServer",
                    "net.minecraft.server.WorldGenerationProgressListenerFactory",
                    "com.mojang.authlib.minecraft.MinecraftSessionService",
                    "com.mojang.authlib.GameProfileRepository",
                    "net.minecraft.util.UserCache",
                    "net.minecraft.util.registry.Registry",
                    "net.minecraft.server.ServerMetadata",
                    "net.minecraft.server.command.CommandOutput",
                    "net.minecraft.server.command.ServerCommandSource",
                    "net.minecraft.world.event.GameEvent",
                    "net.minecraft.item.PickaxeItem",
                    "net.minecraft.item.AxeItem",
                    "net.minecraft.item.HoeItem",
                    "net.minecraft.inventory.SimpleInventory",
                    "net.minecraft.entity.attribute.DefaultAttributeContainer",
                    "net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry",
                    "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagProvider",
                    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
                    "net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket",
                    "net.minecraft.network.packet.s2c.play.PlaySoundFromEntityS2CPacket",
                    "net.minecraft.network.packet.s2c.play.PlaySoundIdS2CPacket",
                    "org.spongepowered.asm.mixin.Mixin",
                )
            )
            addAll(Fabric1192TypedApiPass.NON_LOSSLESS_1192_ONLY_TYPES.keys)
            addAll(Fabric1192Mappings.classRenames.keys)
            addAll(Fabric1192Mappings.classRenames.values)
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
            "net.minecraft.text.LiteralText" to listOf("net.minecraft.text.MutableText", "net.minecraft.text.Text"),
            "net.minecraft.text.TranslatableText" to listOf("net.minecraft.text.MutableText", "net.minecraft.text.Text"),
            "net.minecraft.text.KeybindText" to listOf("net.minecraft.text.MutableText", "net.minecraft.text.Text"),
            "net.minecraft.text.SelectorText" to listOf("net.minecraft.text.MutableText", "net.minecraft.text.Text"),
            "net.minecraft.text.ScoreText" to listOf("net.minecraft.text.MutableText", "net.minecraft.text.Text"),
            "net.minecraft.text.NbtText" to listOf("net.minecraft.text.MutableText", "net.minecraft.text.Text"),
            "net.minecraft.server.MinecraftServer" to listOf("net.minecraft.server.command.CommandOutput"),
        )

        val KNOWN_COLLECTION_ELEMENT_RETURNS: Map<Triple<String, String, Int>, String> = mapOf(
            Triple("net.minecraft.world.World", "getPlayers", 0) to "net.minecraft.entity.player.PlayerEntity",
            Triple("net.minecraft.server.world.ServerWorld", "getPlayers", 0) to "net.minecraft.server.network.ServerPlayerEntity",
            Triple("net.minecraft.server.PlayerManager", "getPlayerList", 0) to "net.minecraft.server.network.ServerPlayerEntity",
        )

        val KNOWN_METHOD_RETURN_TYPES: Map<Triple<String, String, Int>, String> = mapOf(
            Triple("net.minecraft.world.World", "getDimension", 0) to "net.minecraft.world.dimension.DimensionType",
            Triple("net.minecraft.world.World", "getRandom", 0) to "net.minecraft.util.math.random.Random",
            Triple("net.minecraft.world.World", "getServer", 0) to "net.minecraft.server.MinecraftServer",
            Triple("net.minecraft.entity.Entity", "getRandom", 0) to "net.minecraft.util.math.random.Random",
            Triple("net.minecraft.server.MinecraftServer", "getPlayerManager", 0) to "net.minecraft.server.PlayerManager",
            Triple("net.minecraft.server.MinecraftServer", "getCommandManager", 0) to "net.minecraft.server.command.CommandManager",
            Triple("net.minecraft.client.MinecraftClient", "getInstance", 0) to "net.minecraft.client.MinecraftClient",
            Triple("net.minecraft.text.Text", "literal", 1) to "net.minecraft.text.MutableText",
            Triple("net.minecraft.text.Text", "translatable", 1) to "net.minecraft.text.MutableText",
            Triple("net.minecraft.text.Text", "empty", 0) to "net.minecraft.text.MutableText",
            Triple("net.minecraft.text.Text", "of", 1) to "net.minecraft.text.Text",
        )

        val KNOWN_FIELD_TYPES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.world.World" to "random") to "net.minecraft.util.math.random.Random",
            ("net.minecraft.entity.Entity" to "random") to "net.minecraft.util.math.random.Random",
            ("net.minecraft.client.MinecraftClient" to "options") to "net.minecraft.client.option.GameOptions",
        )

        val KNOWN_SAM_CALL_PARAMS: Map<Triple<String, String, Pair<Int, Int>>, List<String>> = mapOf(
            Triple("net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking", "registerGlobalReceiver", 2 to 1) to listOf(
                "net.minecraft.server.MinecraftServer",
                "net.minecraft.server.network.ServerPlayerEntity",
                "net.minecraft.server.network.ServerPlayNetworkHandler",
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
