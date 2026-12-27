package com.modporter.rules.fabric1201to1192

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LongLiteralExpr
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
 * Deterministic, fail-closed JLS-accurate AST + JavaSymbolSolver type and ownership resolver
 * for Yarn Fabric 1.20.1 -> Fabric 1.19.2.
 */
internal class Fabric1201To1192AstResolver(
    private val cu: CompilationUnit,
    private val allTypes: Map<String, TypeDeclaration<*>>,
    private val knownMethodReturnTypes: Map<Pair<String, String>, String>,
    private val knownFieldTypes: Map<Pair<String, String>, String>,
    private val hierarchyParents: Map<String, Set<String>>,
    private val symbolSolverActive: Boolean,
    private val knownTypeFqns: Set<String> = emptySet(),
    private val typeSolver: TypeSolver? = null,
    private val functionalSamParams: Map<String, List<String>> = emptyMap(),
    private val fabricEventCallbackTypes: Map<Pair<String, String>, String> = emptyMap(),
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
            if (!imp.isStatic && imp.isAsterisk) add(imp.nameAsString)
        }
    }

    private fun typeDeclFqn(td: TypeDeclaration<*>): String {
        val parts = mutableListOf(td.nameAsString)
        var parent = td.parentNode.orElse(null)
        while (parent != null) {
            if (parent is TypeDeclaration<*>) parts.add(parent.nameAsString)
            else if (parent is ObjectCreationExpr && parent.anonymousClassBody.isPresent) parts.add("\$anon")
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
        if (dot in knownTypeFqns || fqn in knownTypeFqns || dot in allTypes || dot in hierarchyParents) return true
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
                    if (cur.typeParameters.any { it.nameAsString == simpleName }) return "<typevar>:$simpleName"
                }
                is ObjectCreationExpr -> {
                    cur.anonymousClassBody.orElse(null)?.forEach { m ->
                        if (m is TypeDeclaration<*> && m.nameAsString == simpleName) return typeDeclFqn(m)
                    }
                }
                is TypeDeclaration<*> -> {
                    if (cur.nameAsString == simpleName) return typeDeclFqn(cur)
                    cur.members.filterIsInstance<TypeDeclaration<*>>().firstOrNull { it.nameAsString == simpleName }
                        ?.let { return typeDeclFqn(it) }
                    if (cur is ClassOrInterfaceDeclaration && cur.typeParameters.any { it.nameAsString == simpleName }) return "<typevar>:$simpleName"
                    if (cur is RecordDeclaration && cur.typeParameters.any { it.nameAsString == simpleName }) return "<typevar>:$simpleName"
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    fun buildProjectHierarchy(): Map<String, Set<String>> {
        val out = linkedMapOf<String, MutableSet<String>>()
        for ((k, v) in hierarchyParents) {
            out.computeIfAbsent(k) { linkedSetOf() }.addAll(v)
        }
        for ((fqn, td) in allTypes) {
            val isSameCu = td.findCompilationUnit().orElse(null) == cu
            val supers: List<ClassOrInterfaceType> = when (td) {
                is ClassOrInterfaceDeclaration -> td.extendedTypes + td.implementedTypes
                is RecordDeclaration -> td.implementedTypes.toList()
                is EnumDeclaration -> td.implementedTypes.toList()
                else -> emptyList()
            }
            for (sup in supers) {
                val supFqn = (if (isSameCu) resolveTypeFqn(sup) else resolveAcrossProject(td, sup.nameAsString))
                    ?.replace('$', '.') ?: continue
                out.computeIfAbsent(fqn.replace('$', '.')) { linkedSetOf() }.add(supFqn)
            }
        }
        return out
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
                    val p = if (isSameCu) resolveTypeFqn(ext) else resolveAcrossProject(td, ext.nameAsString)
                    if (p != null) queue.add(p)
                }
                for (impl in td.implementedTypes) {
                    val p = if (isSameCu) resolveTypeFqn(impl) else resolveAcrossProject(td, impl.nameAsString)
                    if (p != null) queue.add(p)
                }
            } else if (td is RecordDeclaration) {
                for (impl in td.implementedTypes) {
                    val p = resolveAcrossProject(td, impl.nameAsString)
                    if (p != null) queue.add(p)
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
                is SingleMemberAnnotationExpr -> extractClassOrTarget(ann.memberValue, result, false)
                is NormalAnnotationExpr -> {
                    for (pair in ann.pairs) {
                        when (pair.nameAsString) {
                            "value" -> extractClassOrTarget(pair.value, result, false)
                            "targets" -> extractClassOrTarget(pair.value, result, true)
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
                is FieldAccessExpr -> { parts.add(cur.nameAsString); cur = cur.scope }
                is NameExpr -> { parts.add(cur.nameAsString); cur = null }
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
        val headResolved = resolveUnqualifiedType(head, anchor)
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
        if (type.scope.isEmpty) {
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

    fun resolveStaticTypeExpr(expr: Expression): String? = when (expr) {
        is NameExpr -> if (findDeclaredVariableType(expr, expr.nameAsString) != null) null else resolveUnqualifiedType(expr.nameAsString, expr)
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

    fun hasDeclaredVariable(anchor: Node, varName: String): Boolean =
        findDeclaredVariableType(anchor, varName) != null

    fun resolveExprType(expr: Expression): String? {
        when (expr) {
            is DoubleLiteralExpr -> return if (expr.value.endsWith("f", ignoreCase = true)) "float" else "double"
            is IntegerLiteralExpr -> return "int"
            is LongLiteralExpr -> return "long"
            is BooleanLiteralExpr -> return "boolean"
            is EnclosedExpr -> return resolveExprType(expr.inner)
            is CastExpr -> return resolveTypeFqn(expr.type)
            is ObjectCreationExpr -> return resolveTypeFqn(expr.type)
            is ThisExpr -> {
                val enc = findEnclosingTypeOrAnon(expr) ?: return null
                if (enc is ObjectCreationExpr && enc.anonymousClassBody.isPresent) return resolveTypeFqn(enc.type)
                val td = enc as TypeDeclaration<*>
                return resolveMixinTargets(td).firstOrNull() ?: typeDeclFqn(td)
            }
            is SuperExpr -> {
                val enc = findEnclosingTypeOrAnon(expr) ?: return null
                if (enc is ObjectCreationExpr && enc.anonymousClassBody.isPresent) return resolveTypeFqn(enc.type)
                val td = enc as? ClassOrInterfaceDeclaration ?: return null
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
                    if (expr.nameAsString == "getSource" && expr.arguments.isEmpty() &&
                        ownerFqn.replace('$', '.') == "com.mojang.brigadier.context.CommandContext" &&
                        scopeOpt.isPresent
                    ) {
                        resolveGenericTypeArgOfExpr(scopeOpt.get(), 0)?.let { return it }
                    }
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
        customReplace: ((ClassOrInterfaceType) -> Unit)? = null,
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
                    for (inner in directInners) count += rewriteTypeNode(inner, fqnRenameMap, importedTargets)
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
            if (customReplace != null) customReplace(replacement) else t.replace(replacement)
            return count + 1
        }
        t.scope.ifPresent { sc -> count += rewriteTypeNode(sc, fqnRenameMap, importedTargets) }
        return count
    }

    fun rewriteTypeReferences(fqnRenameMap: Map<String, String>, importedTargets: Set<String>): Int {
        var count = 0
        for (pat in cu.findAll(TypePatternExpr::class.java).toList()) {
            val pt = pat.type as? ClassOrInterfaceType ?: continue
            count += rewriteTypeNode(pt, fqnRenameMap, importedTargets) { rep -> pat.setType(rep) }
        }
        for (ioe in cu.findAll(InstanceOfExpr::class.java).toList()) {
            val it = ioe.type as? ClassOrInterfaceType ?: continue
            val resolved = resolveTypeFqn(it)?.replace('$', '.')
            if (resolved != null && fqnRenameMap[resolved]?.takeIf { it != resolved } != null) {
                count += rewriteTypeNode(it, fqnRenameMap, importedTargets) { rep -> ioe.setType(rep) }
            }
        }
        val roots = cu.findAll(ClassOrInterfaceType::class.java).filter { t ->
            val p = t.parentNode.orElse(null)
            if (p is TypePatternExpr) return@filter false
            if (p is ClassOrInterfaceType && p.scope.orElse(null) === t) return@filter false
            var anc = p
            while (anc != null) {
                if (anc is ClassOrInterfaceType) return@filter false
                anc = anc.parentNode.orElse(null)
            }
            true
        }
        for (t in roots) count += rewriteTypeNode(t, fqnRenameMap, importedTargets)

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
            if (!isSimpleNameSafeAt(ne, targetSimple, targetFqn, willImport, allowVarCollision = false, fqnRenameMap = fqnRenameMap)) {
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

    private fun collectPatternVarTypes(expr: Expression, negated: Boolean, out: MutableMap<String, String>) {
        when (expr) {
            is EnclosedExpr -> collectPatternVarTypes(expr.inner, negated, out)
            is UnaryExpr -> if (expr.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) collectPatternVarTypes(expr.expression, !negated, out)
            is InstanceOfExpr -> if (!negated) {
                expr.pattern.ifPresent { pat ->
                    if (pat is TypePatternExpr) resolveTypeFqn(pat.type)?.let { out[pat.nameAsString] = it }
                }
            }
            is BinaryExpr -> {
                if (!negated && expr.operator == BinaryExpr.Operator.AND) {
                    collectPatternVarTypes(expr.left, false, out)
                    collectPatternVarTypes(expr.right, false, out)
                } else if (negated && expr.operator == BinaryExpr.Operator.OR) {
                    collectPatternVarTypes(expr.left, true, out)
                    collectPatternVarTypes(expr.right, true, out)
                }
            }
        }
    }

    private fun definitelyExits(stmt: Statement): Boolean = when (stmt) {
        is ReturnStmt, is ThrowStmt, is BreakStmt, is ContinueStmt -> true
        is BlockStmt -> stmt.statements.lastOrNull()?.let { definitelyExits(it) } == true
        else -> false
    }

    private fun resolveGenericTypeArgOfExpr(expr: Expression, argIdx: Int): String? {
        val varName = (expr as? NameExpr)?.nameAsString ?: return null
        var cur: Node? = expr
        while (cur != null) {
            when (cur) {
                is CallableDeclaration<*> -> {
                    val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (p != null) {
                        val ct = p.type as? ClassOrInterfaceType ?: return null
                        val arg = ct.typeArguments.orElse(null)?.getOrNull(argIdx) ?: return null
                        return resolveTypeFqn(arg)
                    }
                }
                is BlockStmt -> {
                    val anchorPos = findChildContaining(cur, expr)
                    for (stmt in cur.statements) {
                        if (anchorPos != null && stmt === anchorPos) break
                        if (stmt.isExpressionStmt) {
                            val e = stmt.asExpressionStmt().expression
                            if (e is VariableDeclarationExpr) {
                                val v = e.variables.firstOrNull { it.nameAsString == varName }
                                if (v != null) {
                                    val ct = v.type as? ClassOrInterfaceType ?: return null
                                    val arg = ct.typeArguments.orElse(null)?.getOrNull(argIdx) ?: return null
                                    return resolveTypeFqn(arg)
                                }
                            }
                        }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun resolveUntypedLambdaParamType(lambda: LambdaExpr, paramIndex: Int): String? {
        val param = lambda.parameters.getOrNull(paramIndex) ?: return null
        if (symbolSolverActive) {
            runCatching { param.resolve().type.describe() }.getOrNull()?.let { desc ->
                val clean = stripGenerics(desc)
                if (clean.contains('.') || clean in PRIMITIVES) return clean
            }
        }
        val parentCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val argIdx = parentCall.arguments.indexOfFirst { it === lambda }
        if (parentCall.nameAsString == "register" && argIdx == 0 && parentCall.scope.isPresent) {
            val evScope = parentCall.scope.get()
            if (evScope is FieldAccessExpr) {
                val owner = resolveStaticTypeExpr(evScope.scope)?.replace('$', '.')
                    ?: resolveExprType(evScope.scope)?.replace('$', '.')
                if (owner != null) {
                    val cbFqn = fabricEventCallbackTypes[owner to evScope.nameAsString]
                    if (cbFqn != null) functionalSamParams[cbFqn]?.getOrNull(paramIndex)?.let { return it }
                }
            }
        }
        return null
    }

    private fun findDeclaredVariableType(anchor: Node, varName: String): String? {
        var cur: Node? = anchor
        var prev: Node? = null
        while (cur != null) {
            when (cur) {
                is BinaryExpr -> if (prev != null && prev === cur.right) {
                    val patMap = linkedMapOf<String, String>()
                    if (cur.operator == BinaryExpr.Operator.AND) collectPatternVarTypes(cur.left, false, patMap)
                    else if (cur.operator == BinaryExpr.Operator.OR) collectPatternVarTypes(cur.left, true, patMap)
                    patMap[varName]?.let { return it }
                }
                is ConditionalExpr -> {
                    val patMap = linkedMapOf<String, String>()
                    if (prev != null && prev === cur.thenExpr) collectPatternVarTypes(cur.condition, false, patMap)
                    else if (prev != null && prev === cur.elseExpr) collectPatternVarTypes(cur.condition, true, patMap)
                    patMap[varName]?.let { return it }
                }
                is IfStmt -> {
                    val patMap = linkedMapOf<String, String>()
                    if (prev != null && prev === cur.thenStmt) collectPatternVarTypes(cur.condition, false, patMap)
                    else if (prev != null && cur.elseStmt.isPresent && prev === cur.elseStmt.get()) collectPatternVarTypes(cur.condition, true, patMap)
                    patMap[varName]?.let { return it }
                }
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
                        } else if (stmt is IfStmt && definitelyExits(stmt.thenStmt)) {
                            val patMap = linkedMapOf<String, String>()
                            collectPatternVarTypes(stmt.condition, true, patMap)
                            patMap[varName]?.let { return it }
                        }
                    }
                }
                is ForEachStmt -> if (cur.variableDeclarator.nameAsString == varName) return resolveVarDeclType(cur.variableDeclarator)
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
                    val pIdx = cur.parameters.indexOfFirst { it.nameAsString == varName }
                    if (pIdx >= 0) {
                        val p = cur.parameters[pIdx]
                        return if (!p.type.isUnknownType) resolveTypeFqn(p.type) else resolveUntypedLambdaParamType(cur, pIdx)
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
                    val supers: List<ClassOrInterfaceType> = when (cur) {
                        is ClassOrInterfaceDeclaration -> cur.extendedTypes + cur.implementedTypes
                        is RecordDeclaration -> cur.implementedTypes.toList()
                        is EnumDeclaration -> cur.implementedTypes.toList()
                        else -> emptyList()
                    }
                    for (sup in supers) {
                        val supFqn = resolveTypeFqn(sup)?.replace('$', '.') ?: continue
                        lookupFieldType(supFqn, varName)?.let { return it }
                    }
                }
            }
            prev = cur
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun resolveVarDeclType(v: VariableDeclarator): String? {
        if (v.type.isVarType) return v.initializer.orElse(null)?.let { resolveExprType(it) }
        return resolveTypeFqn(v.type)
    }

    private fun findChildContaining(parent: Node, descendant: Node): Node? {
        var cur: Node? = descendant
        while (cur != null && cur.parentNode.orElse(null) !== parent) cur = cur.parentNode.orElse(null)
        return cur
    }

    companion object {
        private val PRIMITIVES = setOf("boolean", "byte", "short", "char", "int", "long", "float", "double", "void")
        private val JAVA_LANG_TYPES = setOf(
            "Object", "String", "Class", "System", "Math", "Integer", "Long", "Float", "Double",
            "Boolean", "Byte", "Short", "Character", "StringBuilder", "Throwable", "Exception",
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

        val YARN_1201_HIERARCHY: Map<String, Set<String>> = mapOf(
            "net.minecraft.client.network.ClientPlayerEntity" to setOf("net.minecraft.client.network.AbstractClientPlayerEntity"),
            "net.minecraft.client.network.AbstractClientPlayerEntity" to setOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.server.network.ServerPlayerEntity" to setOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.entity.player.PlayerEntity" to setOf("net.minecraft.entity.LivingEntity"),
            "net.minecraft.entity.passive.AbstractHorseEntity" to setOf("net.minecraft.entity.passive.AnimalEntity"),
            "net.minecraft.entity.passive.AnimalEntity" to setOf("net.minecraft.entity.mob.MobEntity"),
            "net.minecraft.entity.mob.MobEntity" to setOf("net.minecraft.entity.LivingEntity"),
            "net.minecraft.entity.LivingEntity" to setOf("net.minecraft.entity.Entity"),
            "net.minecraft.client.world.ClientWorld" to setOf("net.minecraft.world.World"),
            "net.minecraft.server.world.ServerWorld" to setOf("net.minecraft.world.World"),
            "net.minecraft.block.BlockState" to setOf("net.minecraft.block.AbstractBlock.AbstractBlockState"),
            "net.minecraft.block.Block" to setOf("net.minecraft.block.AbstractBlock"),
            "net.minecraft.item.ItemPlacementContext" to setOf("net.minecraft.item.ItemUsageContext"),
            "net.minecraft.text.MutableText" to setOf("net.minecraft.text.Text"),
            "net.minecraft.text.Text" to setOf("net.minecraft.text.StringVisitable"),
            "net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings" to setOf("net.minecraft.block.AbstractBlock.Settings"),
            "net.fabricmc.fabric.api.item.v1.FabricItemSettings" to setOf("net.minecraft.item.Item.Settings"),
        )

        val YARN_1201_FIELD_TYPES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.client.MinecraftClient" to "player") to "net.minecraft.client.network.ClientPlayerEntity",
            ("net.minecraft.client.MinecraftClient" to "world") to "net.minecraft.client.world.ClientWorld",
            ("net.minecraft.client.MinecraftClient" to "inGameHud") to "net.minecraft.client.gui.hud.InGameHud",
            ("net.minecraft.client.MinecraftClient" to "textRenderer") to "net.minecraft.client.font.TextRenderer",
            ("net.minecraft.client.gui.screen.Screen" to "client") to "net.minecraft.client.MinecraftClient",
        )

        val YARN_1201_METHOD_RETURNS: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.client.MinecraftClient" to "getInstance") to "net.minecraft.client.MinecraftClient",
            ("net.minecraft.entity.Entity" to "getWorld") to "net.minecraft.world.World",
            ("net.minecraft.entity.LivingEntity" to "getMainHandStack") to "net.minecraft.item.ItemStack",
            ("net.minecraft.entity.LivingEntity" to "getOffHandStack") to "net.minecraft.item.ItemStack",
            ("net.minecraft.item.ItemStack" to "getItem") to "net.minecraft.item.Item",
            ("net.minecraft.server.command.ServerCommandSource" to "getServer") to "net.minecraft.server.MinecraftServer",
            ("net.minecraft.server.command.ServerCommandSource" to "getWorld") to "net.minecraft.server.world.ServerWorld",
            ("net.minecraft.text.Text" to "literal") to "net.minecraft.text.MutableText",
            ("net.minecraft.text.Text" to "translatable") to "net.minecraft.text.MutableText",
            ("net.minecraft.text.Text" to "empty") to "net.minecraft.text.MutableText",
        )
    }
}
