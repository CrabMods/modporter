package com.modporter.rules.fabric1211to2612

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
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.CharLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LongLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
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
 * Enforces lexical enclosing scopes (local classes, type parameters, nested member types,
 * anonymous-class members, enclosing types, same-CU top-level types) BEFORE imports/same-package/
 * wildcard/java.lang/symbolSolver, and resolves unimported fully-qualified type chains.
 */
internal class Fabric2612AstResolver(
    private val cu: CompilationUnit,
    val allTypes: Map<String, TypeDeclaration<*>>,
    private val knownMethodReturnTypes: Map<Pair<String, String>, String>,
    private val knownFieldTypes: Map<Pair<String, String>, String>,
    private val hierarchyParents: Map<String, Set<String>>,
    private val symbolSolverActive: Boolean,
    private val knownTypeFqns: Set<String> = emptySet(),
    private val typeSolver: TypeSolver? = null,
    private val mappings: Fabric2612Mappings? = null,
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

    fun superTypesOf(ownerFqn: String): Set<String> {
        val clean = stripGenerics(ownerFqn).replace('$', '.')
        val out = linkedSetOf<String>()
        hierarchyParents[clean]?.let { out.addAll(it) }
        val td = allTypes[clean]
        if (td is ClassOrInterfaceDeclaration) {
            val isSameCu = td.findCompilationUnit().orElse(null) == cu
            for (sup in td.extendedTypes + td.implementedTypes) {
                val p = if (isSameCu) resolveTypeFqn(sup) else resolveAcrossProject(td, sup.nameAsString)
                if (p != null) out.add(p.replace('$', '.'))
            }
        } else if (td is RecordDeclaration) {
            for (sup in td.implementedTypes) {
                val p = resolveAcrossProject(td, sup.nameAsString)
                if (p != null) out.add(p.replace('$', '.'))
            }
        }
        val solver = typeSolver
        if (solver != null) {
            val visitedSolver = mutableSetOf<String>()
            val queue = ArrayDeque<String>()
            queue.add(clean)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visitedSolver.add(cur)) continue
                val solved = runCatching { solver.tryToSolveType(cur) }.getOrNull() ?: continue
                if (!solved.isSolved) continue
                val ancestors = runCatching { solved.correspondingDeclaration.getAncestors(true) }.getOrDefault(emptyList())
                for (anc in ancestors) {
                    val ancName = runCatching { anc.qualifiedName.replace('$', '.') }.getOrNull() ?: continue
                    if (ancName != "java.lang.Object" && out.add(ancName)) {
                        queue.add(ancName)
                    }
                }
            }
        }
        return out
    }

    /**
     * Returns JVM method descriptors for methods named [methodName] declared directly on [ownerFqn]
     * (from project AST or bytecode TypeSolver). Used to disambiguate overridden Mixin targets whose
     * superclass has multiple same-name Yarn overloads mapping to distinct Official names.
     */
    fun declaredMethodDescriptorsOn(
        ownerFqn: String,
        methodName: String,
        dotToInternal: (String) -> String,
    ): List<String> {
        fun typeToJvmDesc(rawType: String): String? {
            var t = stripGenerics(rawType).trim()
            if (t.isEmpty() || t.startsWith("<")) return null
            var dims = 0
            while (t.endsWith("[]")) {
                dims++
                t = t.removeSuffix("[]").trim()
            }
            if (t.endsWith("...")) {
                dims++
                t = t.removeSuffix("...").trim()
            }
            val base = when (t) {
                "void" -> "V"
                "boolean" -> "Z"
                "byte" -> "B"
                "short" -> "S"
                "char" -> "C"
                "int" -> "I"
                "long" -> "J"
                "float" -> "F"
                "double" -> "D"
                else -> "L${dotToInternal(t)};"
            }
            return "[".repeat(dims) + base
        }

        val clean = stripGenerics(ownerFqn).replace('$', '.')
        val solver = typeSolver ?: return emptyList()
        val solved = runCatching { solver.tryToSolveType(clean) }.getOrNull() ?: return emptyList()
        if (!solved.isSolved) return emptyList()
        val decl = solved.correspondingDeclaration
        val out = linkedSetOf<String>()
        val methods = runCatching { decl.declaredMethods }.getOrDefault(emptySet())
        for (m in methods) {
            if (m.name != methodName) continue
            val paramsDesc = StringBuilder()
            var ok = true
            for (i in 0 until m.numberOfParams) {
                val pRaw = runCatching { m.getParam(i).type.erasure().describe() }
                    .getOrElse { runCatching { m.getParam(i).describeType() }.getOrNull() }
                val pDesc = pRaw?.let(::typeToJvmDesc)
                if (pDesc == null) {
                    ok = false
                    break
                }
                paramsDesc.append(pDesc)
            }
            if (!ok) continue
            val rRaw = runCatching { m.returnType.erasure().describe() }
                .getOrElse { runCatching { m.returnType.describe() }.getOrNull() }
            val rDesc = rRaw?.let(::typeToJvmDesc) ?: continue
            out.add("($paramsDesc)$rDesc")
        }
        return out.toList()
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
            for (sup in superTypesOf(cur)) queue.add(sup)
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
            // Inherited nested member type (e.g. Yarn Block.Settings -> AbstractBlock.Settings -> BlockBehaviour.Properties)
            val visitedSupers = mutableSetOf(headResolved.replace('$', '.'))
            val queue = ArrayDeque<String>()
            superTypesOf(headResolved).forEach { queue.add(it.replace('$', '.')) }
            val inheritedMatches = linkedSetOf<String>()
            while (queue.isNotEmpty()) {
                val sup = queue.removeFirst()
                if (!visitedSupers.add(sup)) continue
                val supCand = "$sup.$tail"
                if (isKnownType(supCand)) {
                    inheritedMatches.add(supCand)
                } else {
                    superTypesOf(sup).forEach { queue.add(it.replace('$', '.')) }
                }
            }
            if (inheritedMatches.size == 1) return inheritedMatches.single()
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
                if (isLambdaParameter(expr, expr.nameAsString) || findDeclaredVariableType(expr, expr.nameAsString) != null) return null
                resolveUnqualifiedType(expr.nameAsString, expr)
            }
            is FieldAccessExpr -> {
                val root = rootNameExpr(expr)
                if (root != null && (isLambdaParameter(root, root.nameAsString) || findDeclaredVariableType(root, root.nameAsString) != null)) return null
                val chain = extractQualifiedNameChain(expr) ?: return null
                resolveQualifiedTypeFqn(chain, expr)
            }
            else -> null
        }
    }

    fun isStaticTypeRef(nameExpr: NameExpr): Boolean = resolveStaticTypeExpr(nameExpr) != null

    fun isSimpleNameSafeAt(
        anchor: Node,
        simpleName: String,
        expectedFqn: String,
        willImportTarget: Boolean = true,
        allowVarCollision: Boolean = true,
    ): Boolean {
        if (!allowVarCollision && findDeclaredVariableType(anchor, simpleName) != null) return false
        val resolved = resolveUnqualifiedType(simpleName, anchor)?.replace('$', '.')
        val expectedDot = expectedFqn.replace('$', '.')
        return when {
            resolved == expectedDot -> true
            resolved != null -> false
            else -> willImportTarget
        }
    }

    fun isLocalOrParamOrOwnField(anchor: Node, name: String): Boolean =
        isLambdaParameter(anchor, name) || findDeclaredVariableType(anchor, name, includeMixinTargetFields = false) != null

    private fun isLambdaParameter(anchor: Node, name: String): Boolean {
        // An implicit lambda parameter shadows an inherited field even when its
        // functional interface is unknown. Nested callbacks can capture it too.
        var scope: Node? = anchor.parentNode.orElse(null)
        while (scope != null && scope !is TypeDeclaration<*>) {
            if (scope is LambdaExpr && scope.parameters.any { it.nameAsString == name }) return true
            scope = scope.parentNode.orElse(null)
        }
        return false
    }

    fun enclosingClassChain(node: Node): List<String> {
        val out = mutableListOf<String>()
        var cur: Node? = node
        while (cur != null) {
            if (cur is TypeDeclaration<*>) {
                val mixinTargets = resolveMixinTargets(cur)
                if (mixinTargets.isNotEmpty()) out.addAll(mixinTargets)
                out.add(typeDeclFqn(cur))
            }
            cur = cur.parentNode.orElse(null)
        }
        return out
    }

    fun declaresOwnField(ownerFqn: String, fieldName: String): Boolean {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(stripGenerics(ownerFqn).replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val td = allTypes[cur] ?: continue
            if (td.members.filterIsInstance<FieldDeclaration>().any { fd -> fd.variables.any { it.nameAsString == fieldName } }) {
                return true
            }
            if (td is ClassOrInterfaceDeclaration) {
                val isSameCu = td.findCompilationUnit().orElse(null) == cu
                for (sup in td.extendedTypes) {
                    val p = if (isSameCu) resolveTypeFqn(sup) else resolveAcrossProject(td, sup.nameAsString)
                    if (p != null && p.replace('$', '.') in allTypes) queue.add(p.replace('$', '.'))
                }
            }
        }
        return false
    }

    fun resolveExprType(expr: Expression): String? {
        when (expr) {
            is EnclosedExpr -> return resolveExprType(expr.inner)
            is CastExpr -> return resolveTypeFqn(expr.type)
            is ObjectCreationExpr -> return resolveTypeFqn(expr.type)
            is StringLiteralExpr -> return "java.lang.String"
            is IntegerLiteralExpr -> return "int"
            is LongLiteralExpr -> return "long"
            is DoubleLiteralExpr -> return if (expr.value.endsWith("f", ignoreCase = true)) "float" else "double"
            is BooleanLiteralExpr -> return "boolean"
            is CharLiteralExpr -> return "char"
            is NullLiteralExpr -> return "<null>"
            is BinaryExpr -> {
                if (expr.operator in setOf(
                        BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS,
                        BinaryExpr.Operator.LESS, BinaryExpr.Operator.LESS_EQUALS,
                        BinaryExpr.Operator.GREATER, BinaryExpr.Operator.GREATER_EQUALS,
                        BinaryExpr.Operator.AND, BinaryExpr.Operator.OR,
                    )
                ) return "boolean"
                val lt = resolveExprType(expr.left)
                val rt = resolveExprType(expr.right)
                if (expr.operator == BinaryExpr.Operator.PLUS && (lt == "java.lang.String" || rt == "java.lang.String")) {
                    return "java.lang.String"
                }
                if (lt != null && rt == lt) return lt
            }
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
                if (isLambdaParameter(expr, expr.nameAsString)) return null
                resolveUnqualifiedType(expr.nameAsString, expr)?.let { return it }
                for (enc in enclosingClassChain(expr)) {
                    lookupFieldType(enc, expr.nameAsString)?.let { return it }
                }
            }
            is FieldAccessExpr -> {
                resolveStaticTypeExpr(expr)?.let { return it }
                if (expr.scope is ThisExpr) {
                    val td = findEnclosingType(expr)
                    if (td != null) {
                        for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                            val v = fd.variables.firstOrNull { it.nameAsString == expr.nameAsString }
                            if (v != null) return resolveVarDeclType(v)
                        }
                    }
                }
                val scopeFqn = resolveExprType(expr.scope) ?: return null
                lookupFieldType(scopeFqn, expr.nameAsString)?.let { return it }
            }
            is com.github.javaparser.ast.expr.TypeExpr -> {
                val t = expr.type
                if (t is ClassOrInterfaceType && t.scope.isPresent) {
                    val chain = extractTypeNameChain(t)
                    resolveQualifiedTypeFqn(chain, expr)?.let { return it }
                    val scopeChain = extractTypeNameChain(t.scope.get())
                    val scopeFqn = (if (!scopeChain.contains('.')) findDeclaredVariableType(expr, scopeChain) else null)
                        ?: resolveQualifiedTypeFqn(scopeChain, expr)
                    if (scopeFqn != null) {
                        lookupFieldType(scopeFqn, t.nameAsString)?.let { return it }
                    }
                }
                resolveTypeFqn(t)?.let { return it }
            }
            is com.github.javaparser.ast.expr.ConditionalExpr -> {
                val thenT = resolveExprType(expr.thenExpr)
                val elseT = resolveExprType(expr.elseExpr)
                if (thenT != null && (elseT == null || elseT == thenT)) return thenT
                if (elseT != null && thenT == null) return elseT
            }
            is MethodCallExpr -> {
                if (expr.nameAsString in setOf("requireNonNull", "requireNonNullElse", "requireNonNullElseGet") &&
                    expr.arguments.isNotEmpty() &&
                    expr.scope.map { it.toString().substringAfterLast('.') == "Objects" }.orElse(false)
                ) {
                    resolveExprType(expr.getArgument(0))?.let { return it }
                }
                val scopeOpt = expr.scope
                if (scopeOpt.isPresent) {
                    val scopeExpr = scopeOpt.get()
                    // Yarn World.getBiome(BlockPos) returns RegistryEntry<Biome>. Its
                    // erased value() return type alone cannot identify the biome.
                    if (expr.nameAsString == "value" && expr.arguments.isEmpty() &&
                        scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getBiome" &&
                        scopeExpr.arguments.size == 1 && "net.minecraft.util.Identifier" in knownTypeFqns
                    ) {
                        val world = scopeExpr.scope.map { resolveExprType(it) }.orElse(null)
                        if (world in setOf(
                                "net.minecraft.world.World", "net.minecraft.client.world.ClientWorld",
                                "net.minecraft.server.world.ServerWorld", "net.minecraft.world.WorldView",
                            )
                        ) return "net.minecraft.world.biome.Biome"
                    }
                    // Unwrap Optional<Resource>.get() / .orElseThrow() when produced by ResourceProvider/ResourceManager.getResource(...)
                    if (expr.nameAsString in setOf("get", "orElseThrow") && expr.arguments.isEmpty() && scopeExpr is MethodCallExpr) {
                        val innerName = scopeExpr.nameAsString
                        if (innerName == "getResource" && scopeExpr.arguments.size == 1) {
                            val innerOwner = scopeExpr.scope.map { resolveExprType(it) }.orElse(null)
                            if (innerOwner != null && isSubtypeOrEqual(
                                    innerOwner,
                                    setOf(
                                        "net.minecraft.server.packs.resources.ResourceProvider",
                                        "net.minecraft.server.packs.resources.ResourceManager",
                                        "net.minecraft.resource.ResourceFactory",
                                        "net.minecraft.resource.ResourceManager",
                                    ),
                                )
                            ) {
                                return if ("net.minecraft.util.Identifier" in knownTypeFqns) {
                                    "net.minecraft.resource.Resource"
                                } else {
                                    "net.minecraft.server.packs.resources.Resource"
                                }
                            }
                        }
                    }
                    if (scopeExpr is ThisExpr) {
                        val td = findEnclosingType(expr)
                        if (td != null) {
                            lookupMethodReturnType(typeDeclFqn(td), expr.nameAsString, expr.arguments.size)?.let { return it }
                        }
                    }
                    val ownerFqn = resolveExprType(scopeExpr)
                    if (ownerFqn != null) {
                        lookupMethodReturnType(ownerFqn, expr.nameAsString, expr.arguments.size)?.let { return it }
                    }
                } else {
                    for (enc in enclosingClassChain(expr)) {
                        lookupMethodReturnType(enc, expr.nameAsString, expr.arguments.size)?.let { return it }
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

    private fun isDirectTypeArgOf(node: ClassOrInterfaceType, owner: ClassOrInterfaceType): Boolean {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur === owner) return true
            if (cur is ClassOrInterfaceType) return false
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun rewriteTypeNode(
        t: ClassOrInterfaceType,
        fqnRenameMap: Map<String, String>,
        importedTargets: Set<String>,
    ): Int {
        // Resolve BEFORE mutating children/scopes so lexical lookup sees original names
        val resolved = resolveTypeFqn(t)?.replace('$', '.')
        val targetFqn = if (resolved != null) fqnRenameMap[resolved]?.takeIf { it != resolved } else null
        var count = 0
        // Rewrite type arguments bottom-up FIRST so inner generic types (e.g. RegistryByteBuf, CustomPayload) are never orphaned!
        t.typeArguments.ifPresent { args ->
            for (arg in args.toList()) {
                if (arg is ClassOrInterfaceType) {
                    count += rewriteTypeNode(arg, fqnRenameMap, importedTargets)
                } else {
                    val directInners = arg.findAll(ClassOrInterfaceType::class.java).filter { inner ->
                        val p = inner.parentNode.orElse(null)
                        if (p is ClassOrInterfaceType && p.scope.orElse(null) === inner) return@filter false
                        // Only top-level ClassOrInterfaceType inside this type argument (nested ones handled recursively)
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
                isSimpleNameSafeAt(t, targetOuterFqn.substringAfterLast('.'), targetOuterFqn, willImportTarget = true, allowVarCollision = true)
            ) {
                ClassOrInterfaceType(ClassOrInterfaceType(null, targetOuterFqn.substringAfterLast('.')), targetSimple).apply {
                    t.typeArguments.ifPresent { args -> setTypeArguments(NodeList(args.map { it.clone() })) }
                    t.annotations.forEach { ann -> addAnnotation(ann.clone()) }
                }
            } else if (!wasQualified && willImport && isSimpleNameSafeAt(t, targetSimple, targetFqn, willImportTarget = true, allowVarCollision = true)) {
                ClassOrInterfaceType(null, targetSimple).apply {
                    t.typeArguments.ifPresent { args -> setTypeArguments(NodeList(args.map { it.clone() })) }
                    t.annotations.forEach { ann -> addAnnotation(ann.clone()) }
                }
            } else {
                buildQualifiedType(targetFqn, t)
            }
            val parent = t.parentNode.orElse(null)
            if (parent is com.github.javaparser.ast.expr.TypePatternExpr && parent.type === t) {
                parent.setType(replacement)
            } else if (parent is com.github.javaparser.ast.expr.InstanceOfExpr && parent.type === t) {
                parent.setType(replacement)
            } else if (!t.replace(replacement)) {
                t.setName(replacement.nameAsString)
                if (replacement.scope.isPresent) t.setScope(replacement.scope.get()) else t.removeScope()
            }
            return count + 1
        }
        // Outer type didn't match; recurse into its scope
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
        // 1. Walk top-level ClassOrInterfaceType roots bottom-up (fixes generic type args & avoids double-renames)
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
        // 1b. Explicitly rewrite Java 16+/21 instanceof TypePatternExpr types (e.g. `entity instanceof ServerPlayerEntity player`)
        for (tpe in cu.findAll(com.github.javaparser.ast.expr.TypePatternExpr::class.java).toList()) {
            val pt = tpe.type as? ClassOrInterfaceType ?: continue
            val resolved = resolveTypeFqn(pt)?.replace('$', '.') ?: continue
            if (fqnRenameMap[resolved]?.takeIf { it != resolved } != null) {
                count += rewriteTypeNode(pt, fqnRenameMap, importedTargets)
            }
        }

        // 2. Outermost matching static-type FieldAccessExpr chains (e.g. net.minecraft.util.Identifier)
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

        // 3. Unqualified static-type NameExpr references (never variables, never shadowed types!)
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            if (isInsideReplaced(ne, replacedExprs)) continue
            val resolved = resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
            val targetFqn = fqnRenameMap[resolved] ?: continue
            if (targetFqn == resolved) continue
            val targetSimple = targetFqn.substringAfterLast('.')
            val willImport = targetFqn in importedTargets
            val useQualified = !isSimpleNameSafeAt(ne, targetSimple, targetFqn, willImport, allowVarCollision = false)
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
            for (sup in superTypesOf(cur)) queue.add(sup)
        }
        if (mappings != null && mappings.isLoaded) {
            mappings.lookupFieldType(ownerFqn, fieldName) { superTypesOf(it) }?.let { return it }
        }
        return null
    }

    private fun lookupMethodReturnType(ownerFqn: String, methodName: String, arity: Int): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(stripGenerics(ownerFqn).replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            knownMethodReturnTypes[cur to methodName]?.let { return it }
            allTypes[cur]?.let { td ->
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.nameAsString == methodName && md.parameters.size == arity) {
                        return if (td.findCompilationUnit().orElse(null) == cu) resolveTypeFqn(md.type)
                        else resolveAcrossProject(td, md.type.asString())
                    }
                }
            }
            for (sup in superTypesOf(cur)) queue.add(sup)
        }
        if (mappings != null && mappings.isLoaded) {
            mappings.lookupMethodReturnType(ownerFqn, methodName, arity) { superTypesOf(it) }?.let { return it }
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

    private fun isDescendantOrSelf(node: Node, ancestor: Node): Boolean {
        var cur: Node? = node
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun unwrapParen(expr: Expression): Expression {
        var cur = expr
        while (cur is EnclosedExpr) cur = cur.inner
        return cur
    }

    private fun isAlwaysExitsStmt(stmt: com.github.javaparser.ast.stmt.Statement): Boolean = when (stmt) {
        is com.github.javaparser.ast.stmt.ReturnStmt,
        is com.github.javaparser.ast.stmt.ThrowStmt,
        is com.github.javaparser.ast.stmt.ContinueStmt,
        is com.github.javaparser.ast.stmt.BreakStmt -> true
        is BlockStmt -> stmt.statements.lastOrNull()?.let { isAlwaysExitsStmt(it) } == true
        else -> false
    }

    private fun findPositiveTypePattern(expr: Expression, varName: String): com.github.javaparser.ast.expr.TypePatternExpr? =
        when (val u = unwrapParen(expr)) {
            is com.github.javaparser.ast.expr.InstanceOfExpr ->
                u.pattern.orElse(null)?.let { it as? com.github.javaparser.ast.expr.TypePatternExpr }?.takeIf { it.nameAsString == varName }
            is com.github.javaparser.ast.expr.BinaryExpr ->
                if (u.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.AND) {
                    findPositiveTypePattern(u.left, varName) ?: findPositiveTypePattern(u.right, varName)
                } else null
            else -> null
        }

    private fun findDeclaredVariableType(anchor: Node, varName: String, includeMixinTargetFields: Boolean = true): String? {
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
                        } else if (stmt is com.github.javaparser.ast.stmt.IfStmt && stmt.elseStmt.isEmpty) {
                            val cond = stmt.condition
                            val unwrapped = if (cond is com.github.javaparser.ast.expr.UnaryExpr && cond.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
                                unwrapParen(cond.expression)
                            } else null
                            if (unwrapped != null && isAlwaysExitsStmt(stmt.thenStmt)) {
                                findPositiveTypePattern(unwrapped, varName)?.let { return resolveTypeFqn(it.type) }
                            }
                        }
                    }
                }
                is com.github.javaparser.ast.stmt.IfStmt -> {
                    if (isDescendantOrSelf(anchor, cur.thenStmt)) {
                        findPositiveTypePattern(cur.condition, varName)?.let { return resolveTypeFqn(it.type) }
                    }
                }
                is com.github.javaparser.ast.expr.BinaryExpr -> {
                    if (cur.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.AND && isDescendantOrSelf(anchor, cur.right)) {
                        findPositiveTypePattern(cur.left, varName)?.let { return resolveTypeFqn(it.type) }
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
                        } else if (stmt is com.github.javaparser.ast.stmt.IfStmt && stmt.elseStmt.isEmpty) {
                            val cond = stmt.condition
                            val unwrapped = if (cond is com.github.javaparser.ast.expr.UnaryExpr && cond.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
                                unwrapParen(cond.expression)
                            } else null
                            if (unwrapped != null && isAlwaysExitsStmt(stmt.thenStmt)) {
                                findPositiveTypePattern(unwrapped, varName)?.let { return resolveTypeFqn(it.type) }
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
                        val paramIdx = cur.parameters.indexOf(p)
                        // BiomeModification.add accepts either a Consumer of the
                        // modification context or a BiConsumer with selection first.
                        var argument: Expression = cur
                        while (argument.parentNode.orElse(null) is EnclosedExpr) {
                            argument = argument.parentNode.get() as EnclosedExpr
                        }
                        // Resolve the element before an erased Iterable can make it Object.
                        // An intervening map may change the type, so require a direct forEach.
                        val consumer = argument.parentNode.orElse(null) as? MethodCallExpr
                        if (consumer?.nameAsString == "forEach" && consumer.arguments.singleOrNull() === argument &&
                            cur.parameters.size == 1
                        ) {
                            val factory = consumer.scope.orElse(null)?.let { unwrapParen(it) } as? MethodCallExpr
                            if (factory != null && factory.arguments.size == 4) {
                                val owner = factory.scope.map { resolveStaticTypeExpr(it) }.orElse(null)
                                if ((owner == "net.minecraft.util.math.BlockPos" && factory.nameAsString == "iterateOutwards") ||
                                    (owner == "net.minecraft.core.BlockPos" && factory.nameAsString == "withinManhattan")
                                ) return owner
                            }
                        }
                        val add = consumer
                        if (add != null && add.nameAsString == "add" && add.arguments.size == 3 &&
                            add.getArgument(2) === argument && cur.parameters.size in 1..2 &&
                            paramIdx == cur.parameters.lastIndex
                        ) {
                            val receiver = add.scope.orElse(null)
                            if (receiver is MethodCallExpr && receiver.nameAsString == "create" &&
                                receiver.arguments.size == 1 &&
                                receiver.scope.map { resolveStaticTypeExpr(it) }.orElse(null) ==
                                    "net.fabricmc.fabric.api.biome.v1.BiomeModifications"
                            ) return "net.fabricmc.fabric.api.biome.v1.BiomeModificationContext"
                        }
                        val parentCall = cur.parentNode.orElse(null) as? MethodCallExpr
                        if (parentCall != null &&
                            parentCall.nameAsString in setOf("withStyle", "styled") &&
                            parentCall.arguments.size == 1 &&
                            parentCall.getArgument(0) === cur &&
                            paramIdx == 0
                        ) {
                            val styleScope = parentCall.scope.map { resolveExprType(it)?.replace('$', '.') }.orElse(null)
                            if (styleScope != null && isSubtypeOrEqual(
                                    styleScope,
                                    setOf(
                                        "net.minecraft.network.chat.MutableComponent",
                                        "net.minecraft.network.chat.Component",
                                        "net.minecraft.text.MutableText",
                                        "net.minecraft.text.Text",
                                    ),
                                )
                            ) {
                                return if ("net.minecraft.util.Identifier" in knownTypeFqns) {
                                    "net.minecraft.text.Style"
                                } else {
                                    "net.minecraft.network.chat.Style"
                                }
                            }
                        }
                        if (cur.parameters.size == 6 && paramIdx in 0..5) {
                            val pNode = cur.parentNode.orElse(null)
                            val declType = when (pNode) {
                                is VariableDeclarator -> resolveTypeFqn(pNode.type)?.replace('$', '.')
                                is CastExpr -> resolveTypeFqn(pNode.type)?.replace('$', '.')
                                else -> null
                            }
                            if (declType in setOf(
                                    "net.minecraft.core.cauldron.CauldronInteraction",
                                    "net.minecraft.block.cauldron.CauldronBehavior",
                                )
                            ) {
                                val isYarnMode = "net.minecraft.util.Identifier" in knownTypeFqns
                                return if (isYarnMode) {
                                    listOf(
                                        "net.minecraft.block.BlockState",
                                        "net.minecraft.world.World",
                                        "net.minecraft.util.math.BlockPos",
                                        "net.minecraft.entity.player.PlayerEntity",
                                        "net.minecraft.util.Hand",
                                        "net.minecraft.item.ItemStack",
                                    )[paramIdx]
                                } else {
                                    listOf(
                                        "net.minecraft.world.level.block.state.BlockState",
                                        "net.minecraft.world.level.Level",
                                        "net.minecraft.core.BlockPos",
                                        "net.minecraft.world.entity.player.Player",
                                        "net.minecraft.world.InteractionHand",
                                        "net.minecraft.world.item.ItemStack",
                                    )[paramIdx]
                                }
                            }
                        }
                        if (parentCall != null &&
                            parentCall.nameAsString == "registerGlobalReceiver" &&
                            parentCall.arguments.size == 2 &&
                            parentCall.getArgument(1) === cur &&
                            paramIdx == 1
                        ) {
                            val netScope = parentCall.scope.map { resolveExprType(it) }.orElse(null)
                            when (netScope) {
                                "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" ->
                                    return "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context"
                                "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" ->
                                    return "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.Context"
                            }
                        }
                        if (parentCall != null &&
                            parentCall.nameAsString == "register" &&
                            parentCall.arguments.size == 1 &&
                            parentCall.getArgument(0) === cur
                        ) {
                            val eventExpr = parentCall.scope.orElse(null) as? FieldAccessExpr
                            if (eventExpr != null) {
                                val eventOwner = resolveStaticTypeExpr(eventExpr.scope)?.replace('$', '.')
                                val eventField = eventExpr.nameAsString
                                val isYarnMode = "net.minecraft.util.Identifier" in knownTypeFqns
                                if (eventOwner == "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents" &&
                                    eventField in setOf("BEFORE_INIT", "AFTER_INIT") && cur.parameters.size == 4
                                ) {
                                    return when (paramIdx) {
                                        0 -> if (isYarnMode) "net.minecraft.client.MinecraftClient" else "net.minecraft.client.Minecraft"
                                        1 -> if (isYarnMode) "net.minecraft.client.gui.screen.Screen" else "net.minecraft.client.gui.screens.Screen"
                                        else -> "int"
                                    }
                                }
                                val inferred = inferFabricEventLambdaParam(eventOwner, eventField, paramIdx, isYarnMode)
                                if (inferred != null) return inferred
                            }
                        }
                        if (parentCall != null &&
                            parentCall.nameAsString in setOf("entries", "displayItems") &&
                            parentCall.arguments.size == 1 &&
                            parentCall.getArgument(0) === cur &&
                            paramIdx == 1
                        ) {
                            val builderFqn = parentCall.scope.map { resolveExprType(it)?.replace('$', '.') }.orElse(null)
                            if (builderFqn in setOf("net.minecraft.item.ItemGroup.Builder", "net.minecraft.world.item.CreativeModeTab.Builder")) {
                                return if ("net.minecraft.util.Identifier" in knownTypeFqns) {
                                    "net.minecraft.item.ItemGroup.Entries"
                                } else {
                                    "net.minecraft.world.item.CreativeModeTab.Output"
                                }
                            }
                        }
                        if (parentCall != null &&
                            parentCall.nameAsString == "requires" &&
                            parentCall.arguments.size == 1 &&
                            parentCall.getArgument(0) === cur &&
                            paramIdx == 0 &&
                            isBrigadierCommandBuilderChain(parentCall.scope.orElse(null))
                        ) {
                            return if ("net.minecraft.util.Identifier" in knownTypeFqns) {
                                "net.minecraft.server.command.ServerCommandSource"
                            } else {
                                "net.minecraft.commands.CommandSourceStack"
                            }
                        }
                        if (parentCall != null &&
                            parentCall.nameAsString == "executes" &&
                            parentCall.arguments.size == 1 &&
                            parentCall.getArgument(0) === cur &&
                            paramIdx == 0 &&
                            isBrigadierCommandBuilderChain(parentCall.scope.orElse(null))
                        ) {
                            return "com.mojang.brigadier.context.CommandContext"
                        }
                        if (parentCall != null &&
                            parentCall.nameAsString in setOf("filter", "anyMatch", "allMatch", "noneMatch", "map", "flatMap", "forEach") &&
                            paramIdx == 0 &&
                            isTagStreamChain(parentCall.scope.orElse(null))
                        ) {
                            return if ("net.minecraft.util.Identifier" in knownTypeFqns) {
                                "net.minecraft.registry.tag.TagKey"
                            } else {
                                "net.minecraft.tags.TagKey"
                            }
                        }
                        if (parentCall != null &&
                            parentCall.nameAsString in setOf("filter", "anyMatch", "allMatch", "noneMatch", "map", "flatMap", "forEach") &&
                            paramIdx == 0 &&
                            isRegistryKeySetStreamChain(parentCall.scope.orElse(null))
                        ) {
                            return if ("net.minecraft.util.Identifier" in knownTypeFqns) {
                                "net.minecraft.util.Identifier"
                            } else {
                                "net.minecraft.resources.Identifier"
                            }
                        }
                        if (symbolSolverActive) {
                            runCatching { p.resolve().type.describe() }.getOrNull()?.let { desc ->
                                val clean = stripGenerics(desc)
                                if (clean.contains('.') || clean in PRIMITIVES) return clean
                            }
                        }
                        return null
                    }
                }
                is ObjectCreationExpr -> {
                    val body = cur.anonymousClassBody.orElse(null)
                    if (body != null) {
                        for (m in body) {
                            if (m is FieldDeclaration) {
                                val v = m.variables.firstOrNull { it.nameAsString == varName }
                                if (v != null) return resolveVarDeclType(v)
                            }
                        }
                        if (includeMixinTargetFields) {
                            resolveTypeFqn(cur.type)?.let { superFqn ->
                                lookupFieldType(superFqn, varName)?.let { return it }
                            }
                        }
                    }
                }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        val v = fd.variables.firstOrNull { it.nameAsString == varName }
                        if (v != null) return resolveVarDeclType(v)
                    }
                    if (includeMixinTargetFields) {
                        for (sup in superTypesOf(typeDeclFqn(cur))) {
                            lookupFieldType(sup, varName)?.let { return it }
                        }
                        for (tgt in resolveMixinTargets(cur)) {
                            lookupFieldType(tgt, varName)?.let { return it }
                        }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun inferFabricEventLambdaParam(
        eventOwner: String?,
        eventField: String,
        paramIdx: Int,
        isYarn: Boolean,
    ): String? {
        if (eventOwner == null) return null
        return when (eventOwner) {
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents" -> when (eventField) {
                "START_WORLD_TICK", "END_WORLD_TICK", "START_LEVEL_TICK", "END_LEVEL_TICK" ->
                    if (paramIdx == 0) (if (isYarn) "net.minecraft.client.world.ClientWorld" else "net.minecraft.client.multiplayer.ClientLevel") else null
                "START_CLIENT_TICK", "END_CLIENT_TICK" ->
                    if (paramIdx == 0) (if (isYarn) "net.minecraft.client.MinecraftClient" else "net.minecraft.client.Minecraft") else null
                else -> null
            }
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents" -> when (eventField) {
                "CLIENT_STARTED", "CLIENT_STOPPING" ->
                    if (paramIdx == 0) (if (isYarn) "net.minecraft.client.MinecraftClient" else "net.minecraft.client.Minecraft") else null
                else -> null
            }
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents" -> when (eventField) {
                "SERVER_STARTING", "SERVER_STARTED", "SERVER_STOPPING", "SERVER_STOPPED" ->
                    if (paramIdx == 0) "net.minecraft.server.MinecraftServer" else null
                else -> null
            }
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents" -> when (eventField) {
                "START_WORLD_TICK", "END_WORLD_TICK", "START_LEVEL_TICK", "END_LEVEL_TICK" ->
                    if (paramIdx == 0) (if (isYarn) "net.minecraft.server.world.ServerWorld" else "net.minecraft.server.level.ServerLevel") else null
                "START_SERVER_TICK", "END_SERVER_TICK" ->
                    if (paramIdx == 0) "net.minecraft.server.MinecraftServer" else null
                else -> null
            }
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents" -> when (paramIdx) {
                0 -> "net.minecraft.server.MinecraftServer"
                1 -> if (isYarn) "net.minecraft.server.world.ServerWorld" else "net.minecraft.server.level.ServerLevel"
                else -> null
            }
            "net.fabricmc.fabric.api.loot.v3.LootTableEvents" -> when (eventField) {
                "MODIFY" -> when (paramIdx) {
                    0 -> if (isYarn) "net.minecraft.registry.RegistryKey" else "net.minecraft.resources.ResourceKey"
                    1 -> if (isYarn) "net.minecraft.loot.LootTable.Builder" else "net.minecraft.world.level.storage.loot.LootTable.Builder"
                    2 -> "net.fabricmc.fabric.api.loot.v3.LootTableSource"
                    3 -> if (isYarn) "net.minecraft.registry.RegistryWrapper.WrapperLookup" else "net.minecraft.core.HolderLookup.Provider"
                    else -> null
                }
                "REPLACE" -> when (paramIdx) {
                    0 -> if (isYarn) "net.minecraft.registry.RegistryKey" else "net.minecraft.resources.ResourceKey"
                    1 -> if (isYarn) "net.minecraft.loot.LootTable" else "net.minecraft.world.level.storage.loot.LootTable"
                    2 -> "net.fabricmc.fabric.api.loot.v3.LootTableSource"
                    3 -> if (isYarn) "net.minecraft.registry.RegistryWrapper.WrapperLookup" else "net.minecraft.core.HolderLookup.Provider"
                    else -> null
                }
                else -> null
            }
            "net.fabricmc.fabric.api.event.player.AttackEntityCallback",
            "net.fabricmc.fabric.api.event.player.UseEntityCallback" -> when (paramIdx) {
                0 -> if (isYarn) "net.minecraft.entity.player.PlayerEntity" else "net.minecraft.world.entity.player.Player"
                1 -> if (isYarn) "net.minecraft.world.World" else "net.minecraft.world.level.Level"
                2 -> if (isYarn) "net.minecraft.util.Hand" else "net.minecraft.world.InteractionHand"
                3 -> if (isYarn) "net.minecraft.entity.Entity" else "net.minecraft.world.entity.Entity"
                4 -> if (isYarn) "net.minecraft.util.hit.EntityHitResult" else "net.minecraft.world.phys.EntityHitResult"
                else -> null
            }
            "net.fabricmc.fabric.api.event.player.AttackBlockCallback" -> when (paramIdx) {
                0 -> if (isYarn) "net.minecraft.entity.player.PlayerEntity" else "net.minecraft.world.entity.player.Player"
                1 -> if (isYarn) "net.minecraft.world.World" else "net.minecraft.world.level.Level"
                2 -> if (isYarn) "net.minecraft.util.Hand" else "net.minecraft.world.InteractionHand"
                3 -> if (isYarn) "net.minecraft.util.math.BlockPos" else "net.minecraft.core.BlockPos"
                4 -> if (isYarn) "net.minecraft.util.math.Direction" else "net.minecraft.core.Direction"
                else -> null
            }
            "net.fabricmc.fabric.api.event.player.UseBlockCallback" -> when (paramIdx) {
                0 -> if (isYarn) "net.minecraft.entity.player.PlayerEntity" else "net.minecraft.world.entity.player.Player"
                1 -> if (isYarn) "net.minecraft.world.World" else "net.minecraft.world.level.Level"
                2 -> if (isYarn) "net.minecraft.util.Hand" else "net.minecraft.world.InteractionHand"
                3 -> if (isYarn) "net.minecraft.util.hit.BlockHitResult" else "net.minecraft.world.phys.BlockHitResult"
                else -> null
            }
            "net.fabricmc.fabric.api.event.player.UseItemCallback" -> when (paramIdx) {
                0 -> if (isYarn) "net.minecraft.entity.player.PlayerEntity" else "net.minecraft.world.entity.player.Player"
                1 -> if (isYarn) "net.minecraft.world.World" else "net.minecraft.world.level.Level"
                2 -> if (isYarn) "net.minecraft.util.Hand" else "net.minecraft.world.InteractionHand"
                else -> null
            }
            "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents" -> when (paramIdx) {
                0 -> if (isYarn) "net.minecraft.world.World" else "net.minecraft.world.level.Level"
                1 -> if (isYarn) "net.minecraft.entity.player.PlayerEntity" else "net.minecraft.world.entity.player.Player"
                2 -> if (isYarn) "net.minecraft.util.math.BlockPos" else "net.minecraft.core.BlockPos"
                3 -> if (isYarn) "net.minecraft.block.BlockState" else "net.minecraft.world.level.block.state.BlockState"
                4 -> if (isYarn) "net.minecraft.block.entity.BlockEntity" else "net.minecraft.world.level.block.entity.BlockEntity"
                else -> null
            }
            "net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents" -> when (paramIdx) {
                0 -> if (isYarn) "net.minecraft.entity.LivingEntity" else "net.minecraft.world.entity.LivingEntity"
                1 -> if (isYarn) "net.minecraft.util.math.BlockPos" else "net.minecraft.core.BlockPos"
                else -> null
            }
            "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback" -> when (paramIdx) {
                0 -> "com.mojang.brigadier.CommandDispatcher"
                1 -> if (isYarn) "net.minecraft.command.CommandRegistryAccess" else "net.minecraft.commands.CommandBuildContext"
                2 -> if (isYarn) "net.minecraft.server.command.CommandManager.RegistrationEnvironment" else "net.minecraft.commands.Commands.CommandSelection"
                else -> null
            }
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientWorldEvents",
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents" -> when (paramIdx) {
                0 -> if (isYarn) "net.minecraft.client.MinecraftClient" else "net.minecraft.client.Minecraft"
                1 -> if (isYarn) "net.minecraft.client.world.ClientWorld" else "net.minecraft.client.multiplayer.ClientLevel"
                else -> null
            }
            "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" -> when (paramIdx) {
                0 -> if (isYarn) "net.minecraft.item.ItemStack" else "net.minecraft.world.item.ItemStack"
                1 -> if (isYarn) "net.minecraft.item.Item.TooltipContext" else "net.minecraft.world.item.Item.TooltipContext"
                2 -> if (isYarn) "net.minecraft.item.tooltip.TooltipType" else "net.minecraft.world.item.TooltipFlag"
                3 -> "java.util.List"
                else -> null
            }
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents" -> when (eventField) {
                "JOIN" -> when (paramIdx) {
                    0 -> if (isYarn) "net.minecraft.client.network.ClientPlayNetworkHandler" else "net.minecraft.client.multiplayer.ClientPacketListener"
                    1 -> "net.fabricmc.fabric.api.networking.v1.PacketSender"
                    2 -> if (isYarn) "net.minecraft.client.MinecraftClient" else "net.minecraft.client.Minecraft"
                    else -> null
                }
                "INIT", "DISCONNECT" -> when (paramIdx) {
                    0 -> if (isYarn) "net.minecraft.client.network.ClientPlayNetworkHandler" else "net.minecraft.client.multiplayer.ClientPacketListener"
                    1 -> if (isYarn) "net.minecraft.client.MinecraftClient" else "net.minecraft.client.Minecraft"
                    else -> null
                }
                else -> null
            }
            "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents" -> when (eventField) {
                "JOIN" -> when (paramIdx) {
                    0 -> if (isYarn) "net.minecraft.server.network.ServerPlayNetworkHandler" else "net.minecraft.server.network.ServerGamePacketListenerImpl"
                    1 -> "net.fabricmc.fabric.api.networking.v1.PacketSender"
                    2 -> "net.minecraft.server.MinecraftServer"
                    else -> null
                }
                "INIT", "DISCONNECT" -> when (paramIdx) {
                    0 -> if (isYarn) "net.minecraft.server.network.ServerPlayNetworkHandler" else "net.minecraft.server.network.ServerGamePacketListenerImpl"
                    1 -> "net.minecraft.server.MinecraftServer"
                    else -> null
                }
                else -> null
            }
            else -> null
        }
    }

    private fun isBrigadierCommandBuilderChain(expr: Expression?): Boolean {
        var cur: Expression? = expr
        while (cur is MethodCallExpr) {
            if (cur.nameAsString in setOf("literal", "argument")) {
                val scopeFqn = cur.scope.map { resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (scopeFqn in setOf("net.minecraft.server.command.CommandManager", "net.minecraft.commands.Commands")) {
                    return true
                }
            }
            if (cur.nameAsString in setOf("requires", "then", "executes", "redirect", "fork", "forward", "suggests")) {
                cur = cur.scope.orElse(null)
            } else {
                break
            }
        }
        val baseFqn = cur?.let { resolveExprType(it)?.replace('$', '.') }
        return baseFqn in setOf(
            "com.mojang.brigadier.builder.ArgumentBuilder",
            "com.mojang.brigadier.builder.LiteralArgumentBuilder",
            "com.mojang.brigadier.builder.RequiredArgumentBuilder",
        )
    }

    private fun isTagStreamChain(expr: Expression?): Boolean {
        var cur: Expression? = expr
        while (cur is MethodCallExpr) {
            if (cur.nameAsString in setOf("tags", "streamTags") && cur.arguments.isEmpty()) return true
            if (cur.nameAsString in setOf("filter", "distinct", "sorted", "limit", "skip", "peek", "parallel", "sequential")) {
                cur = cur.scope.orElse(null)
            } else {
                break
            }
        }
        return false
    }

    private fun isRegistryKeySetStreamChain(expr: Expression?): Boolean {
        var cur: Expression? = expr
        while (cur is MethodCallExpr) {
            if (cur.nameAsString == "stream" && cur.arguments.isEmpty()) {
                val src = cur.scope.orElse(null) as? MethodCallExpr ?: return false
                if (src.nameAsString in setOf("keySet", "getIds") && src.arguments.isEmpty()) {
                    val regScope = src.scope.orElse(null) ?: return false
                    val regFqn = resolveExprType(regScope)?.replace('$', '.') ?: return false
                    return isSubtypeOrEqual(regFqn, setOf("net.minecraft.core.Registry", "net.minecraft.registry.Registry"))
                }
                return false
            }
            if (cur.nameAsString in setOf("filter", "distinct", "sorted", "limit", "skip", "peek", "parallel", "sequential")) {
                cur = cur.scope.orElse(null)
            } else {
                break
            }
        }
        return false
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
            "RuntimeException", "IllegalStateException", "IllegalArgumentException", "Error", "Runnable",
        )

        private val KNOWN_WILDCARD_TYPES = setOf(
            "net.minecraft.text.Text",
            "net.minecraft.text.MutableText",
            "net.minecraft.text.OrderedText",
            "net.minecraft.text.CharacterVisitor",
            "net.minecraft.text.StringVisitable",
            "net.minecraft.text.Style",
            "net.minecraft.text.TextContent",
            "net.minecraft.text.PlainTextContent",
            "net.minecraft.text.TextVisitFactory",
            "net.minecraft.network.chat.Component",
            "net.minecraft.network.chat.MutableComponent",
            "net.minecraft.network.chat.FormattedText",
            "net.minecraft.network.chat.Style",
            "net.minecraft.network.chat.ComponentContents",
            "net.minecraft.client.DeltaTracker",
            "net.minecraft.client.DeltaTracker.Timer",
            "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents",
            "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.BeforeRender",
            "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.AfterRender",
            "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.BeforeExtract",
            "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.AfterExtract",
        )

        fun stripGenerics(raw: String): String {
            if (raw == "<null>" || raw.startsWith("<typevar>:")) return raw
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

        val YARN_HIERARCHY: Map<String, Set<String>> = mapOf(
            "net.minecraft.client.network.ClientPlayerEntity" to setOf("net.minecraft.client.network.AbstractClientPlayerEntity"),
            "net.minecraft.client.network.AbstractClientPlayerEntity" to setOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.server.network.ServerPlayerEntity" to setOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.entity.player.PlayerEntity" to setOf("net.minecraft.entity.LivingEntity"),
            "net.minecraft.entity.LivingEntity" to setOf("net.minecraft.entity.Entity"),
            "net.minecraft.client.world.ClientWorld" to setOf("net.minecraft.world.World"),
            "net.minecraft.server.world.ServerWorld" to setOf("net.minecraft.world.World"),
            "net.minecraft.text.MutableText" to setOf("net.minecraft.text.Text"),
            "net.minecraft.text.Text" to setOf("net.minecraft.text.StringVisitable"),
            "net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener" to setOf("net.minecraft.resource.SynchronousResourceReloadListener"),
            "net.minecraft.item.ItemStack" to setOf("net.minecraft.component.ComponentHolder"),
            "net.minecraft.registry.DefaultedRegistry" to setOf("net.minecraft.registry.Registry"),
            "net.minecraft.registry.SimpleRegistry" to setOf("net.minecraft.registry.Registry"),
            "net.minecraft.registry.SimpleDefaultedRegistry" to setOf("net.minecraft.registry.DefaultedRegistry", "net.minecraft.registry.SimpleRegistry"),
            "net.minecraft.registry.Registry" to setOf("net.minecraft.util.collection.IndexedIterable"),
            "net.minecraft.registry.DynamicRegistryManager" to setOf("net.minecraft.registry.RegistryWrapper.WrapperLookup"),
            "net.minecraft.block.Block" to setOf("net.minecraft.block.AbstractBlock"),
        )

        val YARN_FIELD_TYPES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.server.network.ServerPlayNetworkHandler" to "player") to "net.minecraft.server.network.ServerPlayerEntity",
            ("net.minecraft.client.MinecraftClient" to "player") to "net.minecraft.client.network.ClientPlayerEntity",
            ("net.minecraft.client.MinecraftClient" to "world") to "net.minecraft.client.world.ClientWorld",
            ("net.minecraft.client.MinecraftClient" to "inGameHud") to "net.minecraft.client.gui.hud.InGameHud",
            ("net.minecraft.client.MinecraftClient" to "textRenderer") to "net.minecraft.client.font.TextRenderer",
            ("net.minecraft.client.MinecraftClient" to "options") to "net.minecraft.client.option.GameOptions",
            ("net.minecraft.client.MinecraftClient" to "IS_SYSTEM_MAC") to "boolean",
            ("net.minecraft.client.gui.screen.Screen" to "client") to "net.minecraft.client.MinecraftClient",
            ("net.minecraft.registry.Registries" to "ITEM") to "net.minecraft.registry.DefaultedRegistry",
            ("net.minecraft.registry.Registries" to "BLOCK") to "net.minecraft.registry.DefaultedRegistry",
            ("net.minecraft.registry.Registries" to "ENTITY_TYPE") to "net.minecraft.registry.DefaultedRegistry",
            ("net.minecraft.registry.Registries" to "FLUID") to "net.minecraft.registry.DefaultedRegistry",
            ("net.minecraft.registry.Registries" to "BLOCK_ENTITY_TYPE") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "SOUND_EVENT") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "STATUS_EFFECT") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "PARTICLE_TYPE") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "RECIPE_TYPE") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "RECIPE_SERIALIZER") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "SCREEN_HANDLER") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "DATA_COMPONENT_TYPE") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "ITEM_GROUP") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "POTION") to "net.minecraft.registry.Registry",
            ("net.minecraft.registry.Registries" to "ATTRIBUTE") to "net.minecraft.registry.Registry",
        )

        val YARN_METHOD_RETURNS: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.client.MinecraftClient" to "getInstance") to "net.minecraft.client.MinecraftClient",
            ("net.minecraft.client.MinecraftClient" to "getWindow") to "net.minecraft.client.util.Window",
            ("net.minecraft.client.MinecraftClient" to "getDebugHud") to "net.minecraft.client.gui.hud.DebugHud",
            ("net.minecraft.client.MinecraftClient" to "getTextureManager") to "net.minecraft.client.texture.TextureManager",
            ("net.minecraft.client.MinecraftClient" to "getResourceManager") to "net.minecraft.resource.ResourceManager",
            ("net.minecraft.client.MinecraftClient" to "getSoundManager") to "net.minecraft.client.sound.SoundManager",
            ("net.minecraft.client.MinecraftClient" to "getCameraEntity") to "net.minecraft.entity.Entity",
            ("net.minecraft.entity.player.PlayerEntity" to "getInventory") to "net.minecraft.entity.player.PlayerInventory",
            ("net.minecraft.entity.player.PlayerEntity" to "getHungerManager") to "net.minecraft.entity.player.HungerManager",
            ("net.minecraft.entity.Entity" to "getWorld") to "net.minecraft.world.World",
            ("net.minecraft.entity.Entity" to "getEntityWorld") to "net.minecraft.world.World",
            ("net.minecraft.entity.LivingEntity" to "getMainHandStack") to "net.minecraft.item.ItemStack",
            ("net.minecraft.entity.LivingEntity" to "getOffHandStack") to "net.minecraft.item.ItemStack",
            ("net.minecraft.entity.Entity" to "getRegistryManager") to "net.minecraft.registry.DynamicRegistryManager",
            ("net.minecraft.client.gui.DrawContext" to "getMatrices") to "net.minecraft.client.util.math.MatrixStack",
            ("net.minecraft.world.World" to "getGameRules") to "net.minecraft.world.GameRules",
            ("net.minecraft.world.World" to "getLevelProperties") to "net.minecraft.world.WorldProperties",
            ("net.minecraft.item.ItemStack" to "get") to "net.minecraft.component.type.FoodComponent",
            ("net.minecraft.entity.effect.StatusEffectInstance" to "getEffectType") to "net.minecraft.registry.entry.RegistryEntry",
            ("net.minecraft.component.type.FoodComponent.StatusEffectEntry" to "effect") to "net.minecraft.entity.effect.StatusEffectInstance",
            ("net.minecraft.component.type.FoodComponent.PossibleEffect" to "effect") to "net.minecraft.entity.effect.StatusEffectInstance",
            ("net.minecraft.text.Text" to "getContent") to "net.minecraft.text.TextContent",
            ("net.minecraft.text.Text" to "asOrderedText") to "net.minecraft.text.OrderedText",
            ("net.minecraft.text.Text" to "of") to "net.minecraft.text.Text",
            ("net.minecraft.util.Util" to "getOperatingSystem") to "net.minecraft.util.Util.OperatingSystem",
            ("net.minecraft.util.Identifier" to "of") to "net.minecraft.util.Identifier",
            ("net.minecraft.util.Identifier" to "ofVanilla") to "net.minecraft.util.Identifier",
            ("net.fabricmc.loader.api.entrypoint.EntrypointContainer" to "getProvider") to "net.fabricmc.loader.api.ModContainer",
            ("net.fabricmc.loader.api.ModContainer" to "getMetadata") to "net.fabricmc.loader.api.metadata.ModMetadata",
            ("net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context" to "client") to "net.minecraft.client.MinecraftClient",
            ("net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context" to "player") to "net.minecraft.client.network.ClientPlayerEntity",
            ("net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.Context" to "player") to "net.minecraft.server.network.ServerPlayerEntity",
            ("net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.Context" to "server") to "net.minecraft.server.MinecraftServer",
            ("net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup" to "builder") to "net.minecraft.item.ItemGroup.Builder",
            ("net.minecraft.item.ItemGroup.Builder" to "icon") to "net.minecraft.item.ItemGroup.Builder",
            ("net.minecraft.item.ItemGroup.Builder" to "displayName") to "net.minecraft.item.ItemGroup.Builder",
            ("net.minecraft.item.ItemGroup.Builder" to "entries") to "net.minecraft.item.ItemGroup.Builder",
            ("net.minecraft.item.ItemGroup.Builder" to "noScrollbar") to "net.minecraft.item.ItemGroup.Builder",
            ("net.minecraft.item.ItemGroup.Builder" to "noRenderedName") to "net.minecraft.item.ItemGroup.Builder",
            ("net.minecraft.item.ItemGroup.Builder" to "special") to "net.minecraft.item.ItemGroup.Builder",
            ("net.minecraft.item.ItemGroup.Builder" to "texture") to "net.minecraft.item.ItemGroup.Builder",
            ("com.mojang.brigadier.context.CommandContext" to "getSource") to "net.minecraft.server.command.ServerCommandSource",
            ("net.minecraft.server.command.ServerCommandSource" to "getPlayer") to "net.minecraft.server.network.ServerPlayerEntity",
            ("net.minecraft.server.command.ServerCommandSource" to "getPlayerOrThrow") to "net.minecraft.server.network.ServerPlayerEntity",
        )

        val OFFICIAL_HIERARCHY: Map<String, Set<String>> = mapOf(
            "net.minecraft.client.player.LocalPlayer" to setOf("net.minecraft.client.player.AbstractClientPlayer"),
            "net.minecraft.client.player.AbstractClientPlayer" to setOf("net.minecraft.world.entity.player.Player"),
            "net.minecraft.server.level.ServerPlayer" to setOf("net.minecraft.world.entity.player.Player"),
            "net.minecraft.world.entity.player.Player" to setOf("net.minecraft.world.entity.LivingEntity"),
            "net.minecraft.world.entity.LivingEntity" to setOf("net.minecraft.world.entity.Entity"),
            "net.minecraft.client.multiplayer.ClientLevel" to setOf("net.minecraft.world.level.Level"),
            "net.minecraft.server.level.ServerLevel" to setOf("net.minecraft.world.level.Level"),
            "net.minecraft.world.level.Level" to setOf("net.minecraft.world.level.LevelHeightAccessor"),
            "net.minecraft.world.level.block.Block" to setOf("net.minecraft.world.level.block.state.BlockBehaviour"),
            "net.minecraft.world.level.block.NetherPortalBlock" to setOf("net.minecraft.world.level.block.Block"),
            "net.minecraft.world.entity.npc.Villager" to setOf("net.minecraft.world.entity.npc.AbstractVillager"),
            "net.minecraft.world.entity.npc.villager.Villager" to setOf("net.minecraft.world.entity.npc.villager.AbstractVillager"),
            "net.minecraft.world.entity.npc.AbstractVillager" to setOf("net.minecraft.world.entity.Entity"),
            "net.minecraft.world.entity.npc.villager.AbstractVillager" to setOf("net.minecraft.world.entity.Entity"),
            "net.minecraft.client.gui.components.Button" to setOf("net.minecraft.client.gui.components.AbstractButton"),
            "net.minecraft.client.gui.components.AbstractButton" to setOf("net.minecraft.client.gui.components.AbstractWidget"),
            "net.minecraft.client.gui.components.EditBox" to setOf("net.minecraft.client.gui.components.AbstractWidget"),
            "net.minecraft.client.gui.components.AbstractWidget" to setOf("net.minecraft.client.gui.components.Renderable"),
            "net.minecraft.network.RegistryFriendlyByteBuf" to setOf("net.minecraft.network.FriendlyByteBuf"),
            "net.minecraft.world.level.chunk.LevelChunk" to setOf("net.minecraft.world.level.chunk.ChunkAccess"),
            "net.minecraft.world.level.storage.PrimaryLevelData" to setOf("net.minecraft.world.level.storage.WorldData", "net.minecraft.world.level.storage.ServerLevelData"),
            "net.minecraft.world.level.storage.ServerLevelData" to setOf("net.minecraft.world.level.storage.WritableLevelData"),
            "net.minecraft.world.level.storage.WritableLevelData" to setOf("net.minecraft.world.level.storage.LevelData"),
            "net.minecraft.client.multiplayer.ClientLevel.ClientLevelData" to setOf("net.minecraft.world.level.storage.WritableLevelData"),
            "net.minecraft.client.Minecraft" to setOf("net.minecraft.util.thread.ReentrantBlockableEventLoop"),
            "net.minecraft.server.MinecraftServer" to setOf("net.minecraft.util.thread.ReentrantBlockableEventLoop"),
            "net.minecraft.util.thread.ReentrantBlockableEventLoop" to setOf("net.minecraft.util.thread.BlockableEventLoop"),
            "net.minecraft.client.multiplayer.ClientPacketListener" to setOf("net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl"),
            "net.minecraft.world.entity.vehicle.Boat" to setOf("net.minecraft.world.entity.Entity"),
            "net.minecraft.world.entity.vehicle.boat.Boat" to setOf("net.minecraft.world.entity.vehicle.boat.AbstractBoat"),
            "net.minecraft.world.entity.vehicle.boat.AbstractBoat" to setOf("net.minecraft.world.entity.Entity"),
            "net.minecraft.client.resources.sounds.AbstractSoundInstance" to setOf("net.minecraft.client.resources.sounds.SoundInstance"),
            "net.minecraft.client.resources.sounds.SimpleSoundInstance" to setOf("net.minecraft.client.resources.sounds.AbstractSoundInstance"),
            "net.minecraft.world.level.saveddata.maps.MapItemSavedData" to setOf("net.minecraft.world.level.saveddata.SavedData"),
            "net.minecraft.world.entity.raid.Raids" to setOf("net.minecraft.world.level.saveddata.SavedData"),
            "net.minecraft.world.level.ForcedChunksSavedData" to setOf("net.minecraft.world.level.saveddata.SavedData"),
            "net.minecraft.world.RandomSequences" to setOf("net.minecraft.world.level.saveddata.SavedData"),
            "net.minecraft.core.MappedRegistry" to setOf("net.minecraft.core.Registry"),
            "net.minecraft.core.DefaultedRegistry" to setOf("net.minecraft.core.Registry"),
            "net.minecraft.core.DefaultedMappedRegistry" to setOf("net.minecraft.core.DefaultedRegistry", "net.minecraft.core.MappedRegistry"),
            "net.minecraft.core.RegistryAccess.Frozen" to setOf("net.minecraft.core.RegistryAccess"),
            "net.minecraft.network.chat.MutableComponent" to setOf("net.minecraft.network.chat.Component"),
            "net.minecraft.network.chat.Component" to setOf("net.minecraft.network.chat.FormattedText"),
            "net.minecraft.server.packs.resources.ResourceManager" to setOf("net.minecraft.server.packs.resources.ResourceProvider"),
            "net.minecraft.client.gui.GuiGraphicsExtractor" to setOf("net.minecraft.client.gui.GuiGraphics"),
            "net.minecraft.client.gui.screens.Screen" to setOf("net.minecraft.client.gui.components.events.AbstractContainerEventHandler"),
            "net.minecraft.client.gui.components.events.AbstractContainerEventHandler" to setOf("net.minecraft.client.gui.components.events.ContainerEventHandler"),
            "net.minecraft.client.gui.components.events.ContainerEventHandler" to setOf("net.minecraft.client.gui.components.events.GuiEventListener"),
            "net.minecraft.client.gui.components.AbstractWidget" to setOf("net.minecraft.client.gui.components.events.GuiEventListener"),
            "net.minecraft.client.gui.components.EditBox" to setOf("net.minecraft.client.gui.components.AbstractWidget"),
            "net.minecraft.client.gui.components.AbstractButton" to setOf("net.minecraft.client.gui.components.AbstractWidget"),
            "net.minecraft.client.gui.components.Button" to setOf("net.minecraft.client.gui.components.AbstractButton"),
            "net.minecraft.client.gui.components.AbstractScrollArea" to setOf("net.minecraft.client.gui.components.AbstractWidget"),
            "net.minecraft.client.gui.components.AbstractContainerWidget" to setOf("net.minecraft.client.gui.components.AbstractScrollArea"),
            "net.minecraft.client.gui.components.AbstractSelectionList" to setOf("net.minecraft.client.gui.components.AbstractContainerWidget"),
            "net.minecraft.client.gui.components.ObjectSelectionList" to setOf("net.minecraft.client.gui.components.AbstractSelectionList"),
            "net.minecraft.client.gui.components.ContainerObjectSelectionList" to setOf("net.minecraft.client.gui.components.AbstractSelectionList"),
            "net.minecraft.client.gui.components.ObjectSelectionList.Entry" to setOf("net.minecraft.client.gui.components.AbstractSelectionList.Entry"),
            "net.minecraft.client.gui.components.ContainerObjectSelectionList.Entry" to setOf("net.minecraft.client.gui.components.AbstractSelectionList.Entry"),
            "net.minecraft.client.gui.components.AbstractSelectionList.Entry" to setOf("net.minecraft.client.gui.components.events.GuiEventListener"),
        )

        val OFFICIAL_FIELD_TYPES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.server.network.ServerGamePacketListenerImpl" to "player") to "net.minecraft.server.level.ServerPlayer",
            ("net.minecraft.client.Minecraft" to "player") to "net.minecraft.client.player.LocalPlayer",
            ("net.minecraft.client.Minecraft" to "level") to "net.minecraft.client.multiplayer.ClientLevel",
            ("net.minecraft.client.Minecraft" to "gui") to "net.minecraft.client.gui.Gui",
            ("net.minecraft.client.Minecraft" to "gameRenderer") to "net.minecraft.client.renderer.GameRenderer",
            ("net.minecraft.client.Minecraft" to "options") to "net.minecraft.client.Options",
            ("net.minecraft.client.Minecraft" to "gameMode") to "net.minecraft.client.multiplayer.MultiPlayerGameMode",
            ("net.minecraft.client.Minecraft" to "font") to "net.minecraft.client.gui.Font",
            ("net.minecraft.client.Minecraft" to "ON_OSX") to "boolean",
            ("net.minecraft.client.player.LocalPlayer" to "input") to "net.minecraft.client.player.ClientInput",
            ("net.minecraft.client.gui.screens.Screen" to "minecraft") to "net.minecraft.client.Minecraft",
            ("net.minecraft.client.gui.GuiGraphics" to "pose") to "org.joml.Matrix3x2fStack",
            ("net.minecraft.client.gui.GuiGraphicsExtractor" to "pose") to "org.joml.Matrix3x2fStack",
            ("net.minecraft.server.level.ServerPlayer" to "connection") to "net.minecraft.server.network.ServerGamePacketListenerImpl",
            ("net.minecraft.core.registries.BuiltInRegistries" to "ITEM") to "net.minecraft.core.DefaultedRegistry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "BLOCK") to "net.minecraft.core.DefaultedRegistry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "ENTITY_TYPE") to "net.minecraft.core.DefaultedRegistry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "BLOCK_ENTITY_TYPE") to "net.minecraft.core.Registry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "DATA_COMPONENT_TYPE") to "net.minecraft.core.Registry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "MENU") to "net.minecraft.core.Registry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "RECIPE_TYPE") to "net.minecraft.core.Registry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "RECIPE_SERIALIZER") to "net.minecraft.core.Registry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "SOUND_EVENT") to "net.minecraft.core.Registry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "PARTICLE_TYPE") to "net.minecraft.core.Registry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "MOB_EFFECT") to "net.minecraft.core.Registry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "FLUID") to "net.minecraft.core.DefaultedRegistry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "POTION") to "net.minecraft.core.Registry",
            ("net.minecraft.core.registries.BuiltInRegistries" to "CREATIVE_MODE_TAB") to "net.minecraft.core.Registry",
        )

        val OFFICIAL_METHOD_RETURNS: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.client.Minecraft" to "getInstance") to "net.minecraft.client.Minecraft",
            ("net.minecraft.client.Minecraft" to "getGameProfile") to "com.mojang.authlib.GameProfile",
            ("net.minecraft.client.Minecraft" to "getWindow") to "com.mojang.blaze3d.platform.Window",
            ("net.minecraft.client.Minecraft" to "getTextureManager") to "net.minecraft.client.renderer.texture.TextureManager",
            ("net.minecraft.client.Minecraft" to "getResourceManager") to "net.minecraft.server.packs.resources.ResourceManager",
            ("net.minecraft.client.Minecraft" to "getSoundManager") to "net.minecraft.client.sounds.SoundManager",
            ("net.minecraft.client.Minecraft" to "getCameraEntity") to "net.minecraft.world.entity.Entity",
            ("net.minecraft.client.renderer.GameRenderer" to "getMainCamera") to "net.minecraft.client.Camera",
            ("net.minecraft.client.gui.Gui" to "getChat") to "net.minecraft.client.gui.components.ChatComponent",
            ("net.minecraft.world.entity.Entity" to "getVehicle") to "net.minecraft.world.entity.Entity",
            ("net.minecraft.network.chat.Component" to "literal") to "net.minecraft.network.chat.MutableComponent",
            ("net.minecraft.network.chat.Component" to "translatable") to "net.minecraft.network.chat.MutableComponent",
            ("net.minecraft.network.chat.Component" to "empty") to "net.minecraft.network.chat.MutableComponent",
            ("net.minecraft.network.chat.MutableComponent" to "append") to "net.minecraft.network.chat.MutableComponent",
            ("net.minecraft.network.chat.MutableComponent" to "withStyle") to "net.minecraft.network.chat.MutableComponent",
            ("net.minecraft.world.entity.player.Player" to "getInventory") to "net.minecraft.world.entity.player.Inventory",
            ("net.minecraft.world.entity.player.Player" to "getFoodData") to "net.minecraft.world.food.FoodData",
            ("net.minecraft.world.entity.Entity" to "level") to "net.minecraft.world.level.Level",
            ("net.minecraft.world.entity.Entity" to "getType") to "net.minecraft.world.entity.EntityType",
            ("net.minecraft.world.level.Level" to "getLevelData") to "net.minecraft.world.level.storage.LevelData",
            ("net.minecraft.client.multiplayer.MultiPlayerGameMode" to "useItem") to "net.minecraft.world.InteractionResult",
            ("net.minecraft.client.multiplayer.MultiPlayerGameMode" to "useItemOn") to "net.minecraft.world.InteractionResult",
            ("net.minecraft.world.level.Level" to "getGameRules") to "net.minecraft.world.level.GameRules",
            ("net.minecraft.world.level.Level" to "getServer") to "net.minecraft.server.MinecraftServer",
            ("net.minecraft.world.level.Level" to "dimension") to "net.minecraft.resources.ResourceKey",
            ("net.minecraft.world.level.Level" to "registryAccess") to "net.minecraft.core.RegistryAccess",
            ("net.minecraft.server.level.ServerLevel" to "getDataStorage") to "net.minecraft.world.level.storage.DimensionDataStorage",
            ("net.minecraft.core.RegistryAccess" to "registryOrThrow") to "net.minecraft.core.Registry",
            ("net.minecraft.core.RegistryAccess" to "lookupOrThrow") to "net.minecraft.core.Registry",
            ("net.minecraft.server.MinecraftServer" to "getWorldData") to "net.minecraft.world.level.storage.WorldData",
            ("net.minecraft.server.MinecraftServer" to "getPlayerList") to "net.minecraft.server.players.PlayerList",
            ("net.minecraft.world.entity.player.Player" to "getGameProfile") to "com.mojang.authlib.GameProfile",
            ("net.minecraft.client.multiplayer.PlayerInfo" to "getProfile") to "com.mojang.authlib.GameProfile",
            ("net.minecraft.world.entity.npc.Villager" to "getVillagerData") to "net.minecraft.world.entity.npc.villager.VillagerData",
            ("net.minecraft.world.entity.npc.villager.Villager" to "getVillagerData") to "net.minecraft.world.entity.npc.villager.VillagerData",
            ("net.minecraft.server.level.ServerPlayer" to "level") to "net.minecraft.server.level.ServerLevel",
            ("net.minecraft.server.level.ServerPlayer" to "serverLevel") to "net.minecraft.server.level.ServerLevel",
            ("net.minecraft.world.entity.Entity" to "getServer") to "net.minecraft.server.MinecraftServer",
            ("net.minecraft.world.level.storage.WorldData" to "overworldData") to "net.minecraft.world.level.storage.PrimaryLevelData",
            ("net.minecraft.world.food.FoodProperties.StatusEffectEntry" to "effect") to "net.minecraft.world.effect.MobEffectInstance",
            ("net.minecraft.world.food.FoodProperties.PossibleEffect" to "effect") to "net.minecraft.world.effect.MobEffectInstance",
            ("net.minecraft.client.gui.GuiGraphics" to "pose") to "org.joml.Matrix3x2fStack",
            ("net.minecraft.client.gui.GuiGraphicsExtractor" to "pose") to "org.joml.Matrix3x2fStack",
            ("net.minecraft.resources.ResourceLocation" to "fromNamespaceAndPath") to "net.minecraft.resources.ResourceLocation",
            ("net.minecraft.resources.ResourceLocation" to "parse") to "net.minecraft.resources.ResourceLocation",
            ("net.minecraft.resources.ResourceLocation" to "tryParse") to "net.minecraft.resources.ResourceLocation",
            ("net.minecraft.resources.ResourceLocation" to "withDefaultNamespace") to "net.minecraft.resources.ResourceLocation",
            ("net.minecraft.resources.Identifier" to "fromNamespaceAndPath") to "net.minecraft.resources.Identifier",
            ("net.minecraft.resources.Identifier" to "parse") to "net.minecraft.resources.Identifier",
            ("net.minecraft.resources.Identifier" to "tryParse") to "net.minecraft.resources.Identifier",
            ("net.minecraft.resources.Identifier" to "withDefaultNamespace") to "net.minecraft.resources.Identifier",
            ("net.minecraft.resources.ResourceKey" to "create") to "net.minecraft.resources.ResourceKey",
            ("net.minecraft.util.Util" to "getPlatform") to "net.minecraft.util.Util.OS",
            ("net.minecraft.client.renderer.texture.TextureManager" to "getTexture") to "net.minecraft.client.renderer.texture.AbstractTexture",
            ("net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context" to "client") to "net.minecraft.client.Minecraft",
            ("net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context" to "player") to "net.minecraft.client.player.LocalPlayer",
            ("net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.Context" to "player") to "net.minecraft.server.level.ServerPlayer",
            ("net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.Context" to "server") to "net.minecraft.server.MinecraftServer",
            ("net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab" to "builder") to "net.minecraft.world.item.CreativeModeTab.Builder",
            ("net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup" to "builder") to "net.minecraft.world.item.CreativeModeTab.Builder",
            ("net.minecraft.world.item.CreativeModeTab.Builder" to "icon") to "net.minecraft.world.item.CreativeModeTab.Builder",
            ("net.minecraft.world.item.CreativeModeTab.Builder" to "title") to "net.minecraft.world.item.CreativeModeTab.Builder",
            ("net.minecraft.world.item.CreativeModeTab.Builder" to "displayItems") to "net.minecraft.world.item.CreativeModeTab.Builder",
            ("net.minecraft.advancements.criterion.ItemPredicate.Builder" to "item") to "net.minecraft.advancements.criterion.ItemPredicate.Builder",
            ("net.minecraft.advancements.critereon.ItemPredicate.Builder" to "item") to "net.minecraft.advancements.critereon.ItemPredicate.Builder",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "of") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "ofFullCopy") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "ofLegacyCopy") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "mapColor") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "noOcclusion") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "noCollission") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "noCollision") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "randomTicks") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "instabreak") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "sound") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "strength") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("net.minecraft.world.level.block.state.BlockBehaviour.Properties" to "pushReaction") to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            ("com.mojang.brigadier.context.CommandContext" to "getSource") to "net.minecraft.commands.CommandSourceStack",
            ("net.minecraft.commands.CommandSourceStack" to "getPlayer") to "net.minecraft.server.level.ServerPlayer",
            ("net.minecraft.commands.CommandSourceStack" to "getPlayerOrThrow") to "net.minecraft.server.level.ServerPlayer",
            ("net.minecraft.nbt.CompoundTag" to "getCompound") to "net.minecraft.nbt.CompoundTag",
            ("net.minecraft.nbt.CompoundTag" to "getCompoundOrEmpty") to "net.minecraft.nbt.CompoundTag",
            ("net.minecraft.network.chat.Style" to "withColor") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withBold") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withItalic") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withUnderline") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withUnderlined") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withStrikethrough") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withObfuscated") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withClickEvent") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withHoverEvent") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withInsertion") to "net.minecraft.network.chat.Style",
            ("net.minecraft.network.chat.Style" to "withFont") to "net.minecraft.network.chat.Style",
        )
    }
}
