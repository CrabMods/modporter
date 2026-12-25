package com.modporter.rules.fabric2612to1211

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
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver

/**
 * Deterministic, fail-closed JLS-accurate AST + JavaSymbolSolver type and ownership resolver.
 * Checks lexical enclosing scopes (local classes, type parameters, nested member types,
 * enclosing types, same-CU top-level types) BEFORE imports/same-package/wildcard/java.lang/solver.
 */
internal class Fabric2612To1211AstResolver(
    private val cu: CompilationUnit,
    private val allTypes: Map<String, TypeDeclaration<*>>,
    private val knownMethodReturnTypes: Map<Pair<String, String>, String>,
    private val knownFieldTypes: Map<Pair<String, String>, String>,
    private val hierarchyParents: Map<String, Set<String>>,
    private val symbolSolverActive: Boolean,
    private val knownTypeFqns: Set<String> = emptySet(),
    private val typeSolver: TypeSolver? = null,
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
        if (dot in knownTypeFqns || fqn in knownTypeFqns || dot in allTypes || dot in hierarchyParents || dot in KNOWN_WILDCARD_TYPES) {
            return true
        }
        val solver = typeSolver
        if (solver != null) {
            if (runCatching { solver.tryToSolveType(dot).isSolved }.getOrDefault(false)) return true
            if (fqn != dot && runCatching { solver.tryToSolveType(fqn).isSolved }.getOrDefault(false)) return true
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
                    ?: (if (pkgName.isEmpty()) supChain else "$pkgName.$supChain").takeIf { it in allTypes || isKnownType(it) }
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

    fun hasSuperType(td: TypeDeclaration<*>, targetFqns: Set<String>): Boolean =
        isSubtypeOrEqual(typeDeclFqn(td), targetFqns)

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
        return chain
    }

    fun resolveTypeName(rawName: String, anchor: Node? = null): String? {
        val clean = stripGenerics(rawName).trim()
        if (clean.isEmpty()) return null
        return if (clean.contains('.')) resolveQualifiedTypeFqn(clean, anchor) else resolveUnqualifiedType(clean, anchor)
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
        fqnRenameMap: Map<String, String> = emptyMap(),
    ): Boolean {
        if (!allowVarCollision && findDeclaredVariableType(anchor, simpleName) != null) return false
        val resolved = resolveUnqualifiedType(simpleName, anchor)?.replace('$', '.')
        val expectedDot = expectedFqn.replace('$', '.')
        val remapped = if (resolved != null && fqnRenameMap.isNotEmpty() && findLexicalType(simpleName, anchor) == null) {
            fqnRenameMap[resolved]?.replace('$', '.') ?: resolved
        } else resolved
        return when {
            remapped == expectedDot -> true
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
                resolveUnqualifiedType(expr.nameAsString, expr)?.let { return it }
            }
            is FieldAccessExpr -> {
                resolveStaticTypeExpr(expr)?.let { return it }
                val scopeFqn = resolveExprType(expr.scope)
                if (scopeFqn != null) lookupFieldType(scopeFqn, expr.nameAsString)?.let { return it }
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
    ): Int {
        val resolved = resolveTypeFqn(t)?.replace('$', '.')
        val targetFqn = if (resolved != null) fqnRenameMap[resolved]?.takeIf { it != resolved } else null
        var count = 0
        t.typeArguments.ifPresent { args ->
            for (arg in args.toList()) {
                if (arg is ClassOrInterfaceType) {
                    count += rewriteTypeNode(arg, fqnRenameMap, importedTargets)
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
                        count += rewriteTypeNode(inner, fqnRenameMap, importedTargets)
                    }
                }
            }
        }
        if (targetFqn != null && resolved != null) {
            val wasQualified = t.scope.isPresent
            val targetSimple = targetFqn.substringAfterLast('.')
            val targetOuterFqn = targetFqn.substringBeforeLast('.', "")
            val outerImported = targetOuterFqn.isNotEmpty() && targetOuterFqn in importedTargets
            val willImport = targetFqn in importedTargets
            val replacement = if (outerImported &&
                isSimpleNameSafeAt(t, targetOuterFqn.substringAfterLast('.'), targetOuterFqn, willImportTarget = true, allowVarCollision = true, fqnRenameMap = fqnRenameMap)
            ) {
                ClassOrInterfaceType(ClassOrInterfaceType(null, targetOuterFqn.substringAfterLast('.')), targetSimple).apply {
                    t.typeArguments.ifPresent { args -> setTypeArguments(NodeList(args.map { it.clone() })) }
                    t.annotations.forEach { ann -> addAnnotation(ann.clone()) }
                }
            } else if (!wasQualified && willImport && isSimpleNameSafeAt(t, targetSimple, targetFqn, willImportTarget = true, allowVarCollision = true, fqnRenameMap = fqnRenameMap)) {
                ClassOrInterfaceType(null, targetSimple).apply {
                    t.typeArguments.ifPresent { args -> setTypeArguments(NodeList(args.map { it.clone() })) }
                    t.annotations.forEach { ann -> addAnnotation(ann.clone()) }
                }
            } else {
                buildQualifiedType(targetFqn, t)
            }
            t.replace(replacement)
            return count + 1
        }
        t.scope.ifPresent { sc ->
            count += rewriteTypeNode(sc, fqnRenameMap, importedTargets)
        }
        return count
    }

    fun rewriteTypeReferences(
        fqnRenameMap: Map<String, String>,
        importedTargets: Set<String>,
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
            count += rewriteTypeNode(t, fqnRenameMap, importedTargets)
        }

        val replacedExprs = mutableSetOf<Node>()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (isInsideReplaced(fa, replacedExprs)) continue
            val resolved = resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
            val targetFqn = fqnRenameMap[resolved] ?: continue
            if (targetFqn == resolved) continue
            fa.replace(buildQualifiedExpr(targetFqn))
            replacedExprs.add(fa)
            count++
        }

        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            if (isInsideReplaced(ne, replacedExprs)) continue
            val resolved = resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
            val targetFqn = fqnRenameMap[resolved] ?: continue
            if (targetFqn == resolved) continue
            val targetSimple = targetFqn.substringAfterLast('.')
            val willImport = targetFqn in importedTargets
            val useQualified = !isSimpleNameSafeAt(ne, targetSimple, targetFqn, willImport, allowVarCollision = false, fqnRenameMap = fqnRenameMap)
            if (useQualified) {
                ne.replace(buildQualifiedExpr(targetFqn))
            } else {
                ne.setName(targetSimple)
            }
            replacedExprs.add(ne)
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

    private fun findEnclosingTypeOrAnon(node: Node): Node? {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ObjectCreationExpr && cur.anonymousClassBody.isPresent) return cur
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
                        return if (!p.type.isUnknownType) resolveTypeFqn(p.type) else null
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
            "Boolean", "Byte", "Short", "Character", "StringBuilder", "Throwable", "Exception",
            "RuntimeException", "IllegalStateException", "IllegalArgumentException", "Error",
        )

        private val KNOWN_WILDCARD_TYPES = setOf(
            "net.minecraft.network.chat.Component",
            "net.minecraft.network.chat.MutableComponent",
            "net.minecraft.network.chat.FormattedText",
            "net.minecraft.network.chat.Style",
            "net.minecraft.network.chat.ComponentContents",
            "net.minecraft.network.chat.contents.PlainTextContents",
            "net.minecraft.util.FormattedCharSequence",
            "net.minecraft.util.FormattedCharSink",
            "net.minecraft.text.Text",
            "net.minecraft.text.MutableText",
            "net.minecraft.text.OrderedText",
            "net.minecraft.text.CharacterVisitor",
            "net.minecraft.text.StringVisitable",
            "net.minecraft.text.Style",
            "net.minecraft.text.TextContent",
            "net.minecraft.text.PlainTextContent",
            "net.minecraft.text.TextVisitFactory",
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

        val OFFICIAL_HIERARCHY: Map<String, Set<String>> = mapOf(
            "net.minecraft.client.player.LocalPlayer" to setOf("net.minecraft.client.player.AbstractClientPlayer"),
            "net.minecraft.client.player.AbstractClientPlayer" to setOf("net.minecraft.world.entity.player.Player"),
            "net.minecraft.server.level.ServerPlayer" to setOf("net.minecraft.world.entity.player.Player"),
            "net.minecraft.world.entity.player.Player" to setOf("net.minecraft.world.entity.LivingEntity"),
            "net.minecraft.world.entity.LivingEntity" to setOf("net.minecraft.world.entity.Entity"),
            "net.minecraft.client.multiplayer.ClientLevel" to setOf("net.minecraft.world.level.Level"),
            "net.minecraft.server.level.ServerLevel" to setOf("net.minecraft.world.level.Level"),
            "net.minecraft.network.chat.MutableComponent" to setOf("net.minecraft.network.chat.Component"),
            "net.minecraft.network.chat.Component" to setOf("net.minecraft.network.chat.FormattedText"),
            "net.minecraft.world.item.ItemStack" to setOf("net.minecraft.core.component.DataComponentHolder"),
            "net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener" to setOf("net.minecraft.server.packs.resources.ResourceManagerReloadListener"),
        )

        val OFFICIAL_FIELD_TYPES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.client.Minecraft" to "player") to "net.minecraft.client.player.LocalPlayer",
            ("net.minecraft.client.Minecraft" to "level") to "net.minecraft.client.multiplayer.ClientLevel",
            ("net.minecraft.client.Minecraft" to "gui") to "net.minecraft.client.gui.Gui",
            ("net.minecraft.client.Minecraft" to "font") to "net.minecraft.client.gui.Font",
            ("net.minecraft.client.gui.screens.Screen" to "minecraft") to "net.minecraft.client.Minecraft",
        )

        val OFFICIAL_METHOD_RETURNS: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.client.Minecraft" to "getInstance") to "net.minecraft.client.Minecraft",
            ("net.minecraft.client.Minecraft" to "getWindow") to "com.mojang.blaze3d.platform.Window",
            ("net.minecraft.client.Minecraft" to "getDebugOverlay") to "net.minecraft.client.gui.components.DebugScreenOverlay",
            ("net.minecraft.client.Minecraft" to "getTextureManager") to "net.minecraft.client.renderer.texture.TextureManager",
            ("net.minecraft.client.Minecraft" to "getResourceManager") to "net.minecraft.server.packs.resources.ResourceManager",
            ("net.minecraft.world.entity.player.Player" to "getFoodData") to "net.minecraft.world.food.FoodData",
            ("net.minecraft.world.entity.Entity" to "level") to "net.minecraft.world.level.Level",
            ("net.minecraft.world.entity.LivingEntity" to "getMainHandItem") to "net.minecraft.world.item.ItemStack",
            ("net.minecraft.world.entity.LivingEntity" to "getOffhandItem") to "net.minecraft.world.item.ItemStack",
            ("net.minecraft.world.level.Level" to "getGameRules") to "net.minecraft.world.level.gamerules.GameRules",
            ("net.minecraft.client.gui.GuiGraphics" to "pose") to "com.mojang.blaze3d.vertex.PoseStack",
            ("net.minecraft.client.gui.GuiGraphicsExtractor" to "pose") to "org.joml.Matrix3x2fStack",
            ("net.minecraft.resources.Identifier" to "fromNamespaceAndPath") to "net.minecraft.resources.Identifier",
            ("net.minecraft.resources.Identifier" to "parse") to "net.minecraft.resources.Identifier",
            ("net.minecraft.resources.Identifier" to "withDefaultNamespace") to "net.minecraft.resources.Identifier",
            ("net.minecraft.resources.ResourceLocation" to "fromNamespaceAndPath") to "net.minecraft.resources.ResourceLocation",
            ("net.minecraft.resources.ResourceLocation" to "parse") to "net.minecraft.resources.ResourceLocation",
            ("net.minecraft.util.Util" to "getPlatform") to "net.minecraft.util.Util.OS",
            ("net.minecraft.network.chat.Component" to "getContents") to "net.minecraft.network.chat.ComponentContents",
            ("net.minecraft.network.chat.Component" to "getVisualOrderText") to "net.minecraft.util.FormattedCharSequence",
            ("net.minecraft.network.chat.Component" to "nullToEmpty") to "net.minecraft.network.chat.Component",
            ("net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry" to "clientboundPlay") to "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry",
            ("net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry" to "serverboundPlay") to "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry",
            ("net.fabricmc.loader.api.entrypoint.EntrypointContainer" to "getProvider") to "net.fabricmc.loader.api.ModContainer",
            ("net.fabricmc.loader.api.ModContainer" to "getMetadata") to "net.fabricmc.loader.api.metadata.ModMetadata",
        )
    }
}
