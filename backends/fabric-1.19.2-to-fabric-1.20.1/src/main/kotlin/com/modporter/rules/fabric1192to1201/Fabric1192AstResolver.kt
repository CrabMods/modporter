package com.modporter.rules.fabric1192to1201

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
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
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
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.UnaryExpr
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
import java.nio.file.Path

/**
 * JLS-accurate lexical type, nested-shadowing, and FQN symbol resolver for
 * Yarn Fabric 1.19.2 -> 1.20.1. Enforces lexical precedence (local class,
 * type param, nested member, enclosing type, same-CU top-level, explicit import,
 * same-package, wildcard import, java.lang) before consulting JavaSymbolSolver.
 */
internal class Fabric1192AstResolver(
    private val cu: CompilationUnit,
    private val allTypes: Map<String, TypeDeclaration<*>>,
    private val knownTypeFqns: Set<String> = DEFAULT_KNOWN_TYPES,
    private val typeSolver: TypeSolver? = null,
    private val hierarchyParents: Map<String, Set<String>> = YARN_HIERARCHY,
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

    internal fun typeDeclFqn(td: TypeDeclaration<*>): String {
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
        return "${prefix}<local:$line:$col>.${td.nameAsString}"
    }

    private fun isKnownType(fqn: String): Boolean {
        val dot = fqn.replace('$', '.')
        if (dot in knownTypeFqns || fqn in knownTypeFqns || dot in allTypes || dot in hierarchyParents) return true
        val solver = typeSolver ?: return false
        if (runCatching { solver.tryToSolveType(dot).isSolved }.getOrDefault(false)) return true
        val dollar = dot.replace('.', '$')
        return dollar != dot && runCatching { solver.tryToSolveType(fqn).isSolved }.getOrDefault(false)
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
                is TypeDeclaration<*> -> {
                    if (cur.nameAsString == simpleName) return typeDeclFqn(cur)
                    cur.members.filterIsInstance<TypeDeclaration<*>>()
                        .firstOrNull { it.nameAsString == simpleName }
                        ?.let { return typeDeclFqn(it) }
                    if (simpleName == "Settings") {
                        val curFqn = typeDeclFqn(cur)
                        if (isSubtypeOrEqual(curFqn, setOf("net.minecraft.block.AbstractBlock"))) {
                            return "net.minecraft.block.AbstractBlock.Settings"
                        }
                        if (isSubtypeOrEqual(curFqn, setOf("net.minecraft.item.Item"))) {
                            return "net.minecraft.item.Item.Settings"
                        }
                    }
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
        if (samePkg in allTypes || isKnownType(samePkg)) return samePkg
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
        val headLex = resolveUnqualifiedType(head, anchor)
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

    fun resolveStaticTypeExpr(expr: Expression): String? = when (expr) {
        is TypeExpr -> resolveTypeFqn(expr.type)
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

    fun resolveExprType(expr: Expression): String? {
        when (expr) {
            is EnclosedExpr -> return resolveExprType(expr.inner)
            is CastExpr -> return resolveTypeFqn(expr.type)
            is ObjectCreationExpr -> return resolveTypeFqn(expr.type)
            is ThisExpr -> {
                val qual = expr.typeName.orElse(null)?.asString()
                if (qual != null) {
                    return resolveQualifiedTypeFqn(qual, expr) ?: qual
                }
                var prev: Node = expr
                var cur: Node? = expr.parentNode.orElse(null)
                while (cur != null) {
                    if (cur is ObjectCreationExpr && cur.anonymousClassBody.isPresent &&
                        cur.anonymousClassBody.get().any { it === prev || it.isAncestorOf(expr) }
                    ) {
                        return resolveTypeFqn(cur.type)
                    }
                    if (cur is TypeDeclaration<*>) {
                        return resolveMixinTargets(cur).firstOrNull() ?: typeDeclFqn(cur)
                    }
                    prev = cur
                    cur = cur.parentNode.orElse(null)
                }
                return null
            }
            is SuperExpr -> {
                val qual = expr.typeName.orElse(null)?.asString()
                if (qual != null) {
                    return resolveQualifiedTypeFqn(qual, expr) ?: qual
                }
                val td = findEnclosingType(expr) as? ClassOrInterfaceDeclaration ?: return null
                return td.extendedTypes.firstOrNull()?.let { resolveTypeFqn(it) }
            }
            is DoubleLiteralExpr -> {
                val raw = expr.value
                return if (raw.endsWith("f", ignoreCase = true)) "float" else "double"
            }
            is IntegerLiteralExpr -> return "int"
            is LongLiteralExpr -> return "long"
            is BooleanLiteralExpr -> return "boolean"
            is StringLiteralExpr -> return "java.lang.String"
            is UnaryExpr -> return resolveExprType(expr.expression)
            is BinaryExpr -> {
                val op = expr.operator
                if (op == BinaryExpr.Operator.PLUS || op == BinaryExpr.Operator.MINUS ||
                    op == BinaryExpr.Operator.MULTIPLY || op == BinaryExpr.Operator.DIVIDE ||
                    op == BinaryExpr.Operator.REMAINDER
                ) {
                    val lt = resolveExprType(expr.left)
                    val rt = resolveExprType(expr.right)
                    if (lt == "java.lang.String" || rt == "java.lang.String") return "java.lang.String"
                    if (lt == "double" || rt == "double" || lt == "java.lang.Double" || rt == "java.lang.Double") return "double"
                    if (lt == "float" || rt == "float" || lt == "java.lang.Float" || rt == "java.lang.Float") return "float"
                    if (lt == "long" || rt == "long" || lt == "java.lang.Long" || rt == "java.lang.Long") return "long"
                    if (lt == "int" && rt == "int") return "int"
                }
            }
            is NameExpr -> {
                findDeclaredVariableType(expr, expr.nameAsString)?.let { return it }
                resolveUnqualifiedType(expr.nameAsString, expr)?.let { return it }
            }
            is FieldAccessExpr -> {
                resolveStaticTypeExpr(expr)?.let { return it }
                val scopeFqn = resolveExprType(expr.scope)?.replace('$', '.') ?: return null
                if (scopeFqn == "net.minecraft.client.MinecraftClient") {
                    when (expr.nameAsString) {
                        "player" -> return "net.minecraft.client.network.ClientPlayerEntity"
                        "world" -> return "net.minecraft.client.world.ClientWorld"
                    }
                }
                if (expr.nameAsString == "currentScreenHandler" && isSubtypeOrEqual(scopeFqn, setOf("net.minecraft.entity.player.PlayerEntity"))) {
                    return "net.minecraft.screen.ScreenHandler"
                }
                if (expr.nameAsString == "world" && isSubtypeOrEqual(scopeFqn, setOf("net.minecraft.entity.Entity"))) {
                    return "net.minecraft.world.World"
                }
                allTypes[scopeFqn]?.let { td ->
                    val targetCu = td.findCompilationUnit().orElse(null)
                    val targetResolver = if (targetCu != null && targetCu !== cu) {
                        Fabric1192AstResolver(targetCu, allTypes, knownTypeFqns, typeSolver, hierarchyParents, symbolSolverActive)
                    } else this
                    for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                        val v = fd.variables.firstOrNull { it.nameAsString == expr.nameAsString } ?: continue
                        return targetResolver.resolveVarDeclType(v)
                    }
                }
            }
            is MethodCallExpr -> {
                // Brigadier CommandContext<S>.getSource() -> S (Brigadier is an external library jar)
                if (expr.nameAsString == "getSource" && expr.arguments.isEmpty() && expr.scope.isPresent) {
                    val sc = expr.scope.get()
                    if (sc is NameExpr) {
                        val rawType = findDeclaredVariableTypeNode(sc, sc.nameAsString) as? ClassOrInterfaceType
                        if (rawType != null && rawType.nameAsString == "CommandContext") {
                            val typeArg = rawType.typeArguments.orElse(null)?.firstOrNull()
                            if (typeArg != null) {
                                resolveTypeFqn(typeArg)?.let { return it }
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
                val ownerFqn = (if (expr.scope.isPresent) resolveExprType(expr.scope.get())
                else findEnclosingType(expr)?.let { resolveMixinTargets(it).firstOrNull() ?: typeDeclFqn(it) })?.replace('$', '.')
                if (ownerFqn == "net.minecraft.util.math.Vec3d" &&
                    expr.nameAsString in setOf("add", "subtract", "multiply", "normalize", "negate", "crossProduct", "lerp")
                ) {
                    return "net.minecraft.util.math.Vec3d"
                }
                if (ownerFqn != null && expr.arguments.isEmpty()) {
                    if (expr.nameAsString == "getServer" && isSubtypeOrEqual(ownerFqn, setOf("net.minecraft.world.World"))) {
                        return "net.minecraft.server.MinecraftServer"
                    }
                    if (expr.nameAsString == "getLootManager" && ownerFqn == "net.minecraft.server.MinecraftServer") {
                        return "net.minecraft.loot.LootManager"
                    }
                    if (expr.nameAsString == "getWorld" && isSubtypeOrEqual(ownerFqn, setOf("net.minecraft.entity.Entity"))) {
                        return "net.minecraft.world.World"
                    }
                }
                if ((ownerFqn == "net.minecraft.loot.context.LootContext.Builder" ||
                        ownerFqn == "net.minecraft.loot.context.LootContextParameterSet.Builder") &&
                    expr.nameAsString in setOf("parameter", "optionalParameter", "add", "addOptional", "luck", "random", "addDynamicDrop", "putDrop")
                ) {
                    return ownerFqn
                }
                if (ownerFqn != null) {
                    val td = allTypes[ownerFqn]
                    if (td != null) {
                        val targetCu = td.findCompilationUnit().orElse(null)
                        val targetResolver = if (targetCu != null && targetCu !== cu) {
                            Fabric1192AstResolver(targetCu, allTypes, knownTypeFqns, typeSolver, hierarchyParents, symbolSolverActive)
                        } else this
                        if (td is RecordDeclaration && expr.arguments.isEmpty()) {
                            td.parameters.firstOrNull { it.nameAsString == expr.nameAsString }
                                ?.let { return targetResolver.resolveTypeFqn(it.type) }
                        }
                        td.members.filterIsInstance<MethodDeclaration>()
                            .firstOrNull { it.nameAsString == expr.nameAsString && it.parameters.size == expr.arguments.size }
                            ?.let { return targetResolver.resolveTypeFqn(it.type) }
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
            val td = allTypes[cur]
            if (td is ClassOrInterfaceDeclaration) {
                for (ext in td.extendedTypes) resolveTypeFqn(ext)?.let { queue.add(it) }
                for (impl in td.implementedTypes) resolveTypeFqn(impl)?.let { queue.add(it) }
            }
        }
        val solver = typeSolver
        if (symbolSolverActive && solver != null) {
            val resolved = runCatching { solver.tryToSolveType(clean) }.getOrNull()
            if (resolved != null && resolved.isSolved) {
                val ancestors = runCatching { resolved.correspondingDeclaration.asReferenceType().allAncestors }.getOrNull()
                if (ancestors != null) {
                    for (a in ancestors) {
                        if (a.qualifiedName.replace('$', '.') in allowedOwners) return true
                    }
                }
            }
        }
        return false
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

    fun findEnclosingType(node: Node): TypeDeclaration<*>? {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is TypeDeclaration<*>) return cur
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    fun isInsideTypeOrMixin(node: Node, allowedOwners: Set<String>): Boolean {
        val td = findEnclosingType(node) ?: return false
        val mixinTargets = resolveMixinTargets(td)
        if (mixinTargets.isNotEmpty()) {
            return mixinTargets.any { isSubtypeOrEqual(it, allowedOwners) }
        }
        val fqn = typeDeclFqn(td)
        return isSubtypeOrEqual(fqn, allowedOwners)
    }

    fun isInsideEntityTypeOrMixin(node: Node): Boolean =
        isInsideTypeOrMixin(node, setOf("net.minecraft.entity.Entity"))

    fun isSideEffectFreeExpr(expr: Expression): Boolean = when (expr) {
        is NameExpr, is ThisExpr, is SuperExpr -> true
        is EnclosedExpr -> isSideEffectFreeExpr(expr.inner)
        is CastExpr -> isSideEffectFreeExpr(expr.expression)
        is FieldAccessExpr -> isSideEffectFreeExpr(expr.scope)
        else -> false
    }

    fun findNearestVarOfType(anchor: Node, allowedTypes: Set<String>): String? {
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
                                for (v in expr.variables) {
                                    val t = resolveVarDeclType(v)?.replace('$', '.') ?: continue
                                    if (isSubtypeOrEqual(t, allowedTypes)) return v.nameAsString
                                }
                            }
                        }
                    }
                }
                is ForEachStmt -> {
                    val t = resolveVarDeclType(cur.variableDeclarator)?.replace('$', '.')
                    if (t != null && isSubtypeOrEqual(t, allowedTypes)) return cur.variableDeclarator.nameAsString
                }
                is CallableDeclaration<*> -> {
                    for (p in cur.parameters) {
                        val t = resolveTypeFqn(p.type)?.replace('$', '.') ?: continue
                        if (isSubtypeOrEqual(t, allowedTypes)) return p.nameAsString
                    }
                }
                is LambdaExpr -> {
                    for (p in cur.parameters) {
                        val t = if (!p.type.isUnknownType) resolveTypeFqn(p.type)?.replace('$', '.') else null
                        if (t != null && isSubtypeOrEqual(t, allowedTypes)) return p.nameAsString
                    }
                }
                is TypeDeclaration<*> -> {
                    val enclosingCallable = anchor.findAncestor(CallableDeclaration::class.java).orElse(null)
                    val isStaticContext = enclosingCallable?.isStatic == true
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        if (isStaticContext && !fd.isStatic) continue
                        for (v in fd.variables) {
                            val t = resolveVarDeclType(v)?.replace('$', '.') ?: continue
                            if (isSubtypeOrEqual(t, allowedTypes)) return v.nameAsString
                        }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    fun hasLocalOrParamNamed(anchor: Node, varName: String): Boolean {
        var cur: Node? = anchor
        while (cur != null) {
            when (cur) {
                is BlockStmt -> {
                    val anchorPos = findChildContaining(cur, anchor)
                    for (stmt in cur.statements) {
                        if (anchorPos != null && stmt === anchorPos) break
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
                        if (init is VariableDeclarationExpr && init.variables.any { it.nameAsString == varName }) return true
                    }
                }
                is TryStmt -> {
                    for (res in cur.resources) {
                        if (res is VariableDeclarationExpr && res.variables.any { it.nameAsString == varName }) return true
                    }
                }
                is SwitchEntry -> {
                    val anchorPos = findChildContaining(cur, anchor)
                    for (stmt in cur.statements) {
                        if (anchorPos != null && stmt === anchorPos) break
                        if (stmt.isExpressionStmt) {
                            val expr = stmt.asExpressionStmt().expression
                            if (expr is VariableDeclarationExpr && expr.variables.any { it.nameAsString == varName }) {
                                return true
                            }
                        }
                    }
                }
                is CallableDeclaration<*> -> {
                    if (cur.parameters.any { it.nameAsString == varName }) return true
                }
                is LambdaExpr -> {
                    if (cur.parameters.any { it.nameAsString == varName }) return true
                }
                is TypeDeclaration<*> -> {
                    // Stop at enclosing type — we check declared fields separately
                    if (cur.members.filterIsInstance<FieldDeclaration>().any { fd ->
                            fd.variables.any { it.nameAsString == varName } &&
                                fd.annotations.none { it.nameAsString == "Shadow" || it.nameAsString.endsWith(".Shadow") }
                        }
                    ) {
                        return true
                    }
                    return false
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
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
                                expr.variables.firstOrNull { it.nameAsString == varName }
                                    ?.let { return resolveVarDeclType(it) }
                            }
                        }
                    }
                }
                is ForEachStmt -> {
                    if (cur.variableDeclarator.nameAsString == varName) return resolveVarDeclType(cur.variableDeclarator)
                }
                is ForStmt -> {
                    for (init in cur.initialization) {
                        if (init is VariableDeclarationExpr) {
                            init.variables.firstOrNull { it.nameAsString == varName }
                                ?.let { return resolveVarDeclType(it) }
                        }
                    }
                }
                is TryStmt -> {
                    for (res in cur.resources) {
                        if (res is VariableDeclarationExpr) {
                            res.variables.firstOrNull { it.nameAsString == varName }
                                ?.let { return resolveVarDeclType(it) }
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
                                expr.variables.firstOrNull { it.nameAsString == varName }
                                    ?.let { return resolveVarDeclType(it) }
                            }
                        }
                    }
                }
                is CallableDeclaration<*> -> {
                    cur.parameters.firstOrNull { it.nameAsString == varName }
                        ?.let { return resolveTypeFqn(it.type) }
                }
                is LambdaExpr -> {
                    val idx = cur.parameters.indexOfFirst { it.nameAsString == varName }
                    if (idx >= 0) {
                        val p = cur.parameters[idx]
                        if (!p.type.isUnknownType) return resolveTypeFqn(p.type)
                        resolveUntypedLambdaParamType(cur, idx)?.let { return it }
                        return null
                    }
                }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        fd.variables.firstOrNull { it.nameAsString == varName }
                            ?.let { return resolveVarDeclType(it) }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun findDeclaredVariableTypeNode(anchor: Node, varName: String): Type? {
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
                                expr.variables.firstOrNull { it.nameAsString == varName }?.let { return it.type }
                            }
                        }
                    }
                }
                is ForEachStmt -> if (cur.variableDeclarator.nameAsString == varName) return cur.variableDeclarator.type
                is CallableDeclaration<*> -> cur.parameters.firstOrNull { it.nameAsString == varName }?.let { return it.type }
                is TypeDeclaration<*> -> {
                    for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                        fd.variables.firstOrNull { it.nameAsString == varName }?.let { return it.type }
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun resolveVarDeclType(v: VariableDeclarator): String? {
        if (v.type.isVarType) return v.initializer.orElse(null)?.let { resolveExprType(it) }
        return resolveTypeFqn(v.type)
    }

    private fun resolveUntypedLambdaParamType(lambda: LambdaExpr, paramIdx: Int): String? {
        val parent = lambda.parentNode.orElse(null) ?: return null
        val funcIfaceFqn: String? = when (parent) {
            is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt -> {
                val argIdx = parent.arguments.indexOfFirst { it === lambda }
                if (argIdx < 0) null else {
                    val enclosing = findEnclosingType(parent) as? ClassOrInterfaceDeclaration
                    val targetClsFqn = if (parent.isThis) {
                        enclosing?.let { typeDeclFqn(it) }
                    } else {
                        enclosing?.extendedTypes?.firstOrNull()?.let { resolveTypeFqn(it)?.replace('$', '.') }
                    }
                    val targetTd = targetClsFqn?.let { allTypes[it] } as? ClassOrInterfaceDeclaration
                    val targetCu = targetTd?.findCompilationUnit()?.orElse(null)
                    val ctor = targetTd?.constructors?.firstOrNull { it.parameters.size == parent.arguments.size }
                    if (ctor != null && targetCu != null) {
                        val targetResolver = Fabric1192AstResolver(targetCu, allTypes, knownTypeFqns, typeSolver, hierarchyParents, symbolSolverActive)
                        targetResolver.resolveTypeFqn(ctor.parameters[argIdx].type)?.replace('$', '.')
                    } else null
                }
            }
            is ObjectCreationExpr -> {
                val argIdx = parent.arguments.indexOfFirst { it === lambda }
                if (argIdx < 0) null else {
                    val targetClsFqn = resolveTypeFqn(parent.type)?.replace('$', '.')
                    val targetTd = targetClsFqn?.let { allTypes[it] } as? ClassOrInterfaceDeclaration
                    val targetCu = targetTd?.findCompilationUnit()?.orElse(null)
                    val ctor = targetTd?.constructors?.firstOrNull { it.parameters.size == parent.arguments.size }
                    if (ctor != null && targetCu != null) {
                        val targetResolver = Fabric1192AstResolver(targetCu, allTypes, knownTypeFqns, typeSolver, hierarchyParents, symbolSolverActive)
                        targetResolver.resolveTypeFqn(ctor.parameters[argIdx].type)?.replace('$', '.')
                    } else null
                }
            }
            is MethodCallExpr -> {
                val argIdx = parent.arguments.indexOfFirst { it === lambda }
                if (argIdx < 0) null else {
                    val ownerFqn = parent.scope.orElse(null)?.let { resolveStaticTypeExpr(it) ?: resolveExprType(it) }
                        ?: findEnclosingType(parent)?.let { typeDeclFqn(it) }
                    val cleanOwner = ownerFqn?.replace('$', '.')
                    if (cleanOwner == "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" &&
                        parent.nameAsString == "registerGlobalReceiver" && argIdx == 1 && lambda.parameters.size == 4
                    ) {
                        val params = listOf(
                            "net.minecraft.client.MinecraftClient",
                            "net.minecraft.client.network.ClientPlayNetworkHandler",
                            "net.minecraft.network.PacketByteBuf",
                            "net.fabricmc.fabric.api.networking.v1.PacketSender",
                        )
                        return params.getOrNull(paramIdx)
                    }
                    if (cleanOwner == "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" &&
                        parent.nameAsString == "registerGlobalReceiver" && argIdx == 1 && lambda.parameters.size == 5
                    ) {
                        val params = listOf(
                            "net.minecraft.server.MinecraftServer",
                            "net.minecraft.server.network.ServerPlayerEntity",
                            "net.minecraft.server.network.ServerPlayNetworkHandler",
                            "net.minecraft.network.PacketByteBuf",
                            "net.fabricmc.fabric.api.networking.v1.PacketSender",
                        )
                        return params.getOrNull(paramIdx)
                    }
                    val targetTd = cleanOwner?.let { allTypes[it] } as? ClassOrInterfaceDeclaration
                    val targetCu = targetTd?.findCompilationUnit()?.orElse(null)
                    val md = targetTd?.methods?.firstOrNull { it.nameAsString == parent.nameAsString && it.parameters.size == parent.arguments.size }
                    if (md != null && targetCu != null) {
                        val targetResolver = Fabric1192AstResolver(targetCu, allTypes, knownTypeFqns, typeSolver, hierarchyParents, symbolSolverActive)
                        targetResolver.resolveTypeFqn(md.parameters[argIdx].type)?.replace('$', '.')
                    } else null
                }
            }
            else -> null
        }
        val ifaceTd = funcIfaceFqn?.let { allTypes[it] } as? ClassOrInterfaceDeclaration ?: return null
        val ifaceCu = ifaceTd.findCompilationUnit().orElse(null) ?: return null
        val sam = ifaceTd.methods.firstOrNull { !it.isDefault && !it.isStatic && it.parameters.size == lambda.parameters.size } ?: return null
        val ifaceResolver = Fabric1192AstResolver(ifaceCu, allTypes, knownTypeFqns, typeSolver, hierarchyParents, symbolSolverActive)
        return ifaceResolver.resolveTypeFqn(sam.parameters[paramIdx].type)?.replace('$', '.')
    }

    private fun findChildContaining(parent: Node, descendant: Node): Node? {
        var cur: Node? = descendant
        while (cur != null && cur.parentNode.orElse(null) !== parent) cur = cur.parentNode.orElse(null)
        return cur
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

    companion object {
        private val PRIMITIVES = setOf("boolean", "byte", "short", "char", "int", "long", "float", "double", "void")
        private val JAVA_LANG_TYPES = setOf(
            "Object", "String", "Class", "Integer", "Long", "Double", "Float", "Boolean",
            "Byte", "Short", "Character", "Void", "Number", "Enum", "Record", "Iterable",
            "Comparable", "Throwable", "Exception", "RuntimeException", "Error", "System",
            "Math", "StringBuilder", "StringBuffer", "Thread", "Runnable", "Override",
            "Deprecated", "SuppressWarnings", "FunctionalInterface",
        )

        val DEFAULT_KNOWN_TYPES: Set<String> = setOf(
            "net.minecraft.block.Material",
            "net.minecraft.block.MapColor",
            "net.minecraft.block.AbstractBlock",
            "net.minecraft.block.AbstractBlock.Settings",
            "net.minecraft.block.Block",
            "net.minecraft.block.BlockWithEntity",
            "net.minecraft.block.AbstractFurnaceBlock",
            "net.minecraft.block.FurnaceBlock",
            "net.minecraft.block.BlockState",
            "net.minecraft.item.ItemUsageContext",
            "net.minecraft.item.ItemPlacementContext",
            "net.minecraft.block.AbstractButtonBlock",
            "net.minecraft.block.ButtonBlock",
            "net.minecraft.block.OreBlock",
            "net.minecraft.block.ExperienceDroppingBlock",
            "net.minecraft.block.WoodType",
            "net.minecraft.block.entity.BlockEntity",
            "net.minecraft.item.Item",
            "net.minecraft.item.Item.Settings",
            "net.minecraft.item.ArmorItem",
            "net.minecraft.item.ArmorItem.Type",
            "net.minecraft.item.ArmorMaterial",
            "net.minecraft.entity.EquipmentSlot",
            "net.minecraft.item.BlockItem",
            "net.minecraft.item.ItemGroup",
            "net.minecraft.item.ItemGroups",
            "net.minecraft.client.item.TooltipContext",
            "net.minecraft.client.item.TooltipContext.Default",
            "net.fabricmc.fabric.api.item.v1.FabricItemSettings",
            "net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder",
            "net.minecraft.util.SignType",
            "net.minecraft.util.registry.Registry",
            "net.minecraft.util.registry.RegistryKey",
            "net.minecraft.util.registry.RegistryEntry",
            "net.minecraft.util.registry.RegistryEntryList",
            "net.minecraft.util.registry.BuiltinRegistries",
            "net.minecraft.util.registry.DefaultedRegistry",
            "net.minecraft.util.registry.SimpleRegistry",
            "net.minecraft.util.registry.MutableRegistry",
            "net.minecraft.util.registry.DynamicRegistryManager",
            "net.minecraft.registry.Registry",
            "net.minecraft.registry.Registries",
            "net.minecraft.registry.RegistryKey",
            "net.minecraft.registry.RegistryKeys",
            "net.minecraft.registry.entry.RegistryEntry",
            "net.minecraft.registry.entry.RegistryEntryList",
            "net.minecraft.tag.TagKey",
            "net.minecraft.tag.BlockTags",
            "net.minecraft.tag.ItemTags",
            "net.minecraft.tag.FluidTags",
            "net.minecraft.tag.BiomeTags",
            "net.minecraft.tag.EntityTypeTags",
            "net.minecraft.registry.tag.TagKey",
            "net.minecraft.registry.tag.BlockTags",
            "net.minecraft.registry.tag.ItemTags",
            "net.minecraft.registry.tag.FluidTags",
            "net.minecraft.registry.tag.BiomeTags",
            "net.minecraft.registry.tag.EntityTypeTags",
            "net.minecraft.util.math.Vec3f",
            "net.minecraft.util.math.Matrix4f",
            "net.minecraft.util.math.Matrix3f",
            "net.minecraft.util.math.Quaternion",
            "net.minecraft.util.math.Vector4f",
            "net.minecraft.util.math.RotationAxis",
            "org.joml.Vector3f",
            "org.joml.Vector4f",
            "org.joml.Vector3d",
            "org.joml.Matrix4f",
            "org.joml.Matrix3f",
            "org.joml.Quaternionf",
            "net.minecraft.network.Packet",
            "net.minecraft.network.packet.Packet",
            "net.minecraft.world.TickPriority",
            "net.minecraft.world.tick.TickPriority",
            "net.minecraft.client.gui.DrawableHelper",
            "net.minecraft.client.gui.DrawContext",
            "net.minecraft.client.gui.Drawable",
            "net.minecraft.client.gui.hud.InGameHud",
            "net.minecraft.client.gui.screen.Screen",
            "net.minecraft.client.gui.screen.ingame.HandledScreen",
            "net.minecraft.client.gui.widget.ClickableWidget",
            "net.minecraft.client.gui.widget.ButtonWidget",
            "net.minecraft.client.gui.widget.EntryListWidget",
            "net.minecraft.client.gui.widget.EntryListWidget.Entry",
            "net.minecraft.client.gui.widget.AlwaysSelectedEntryListWidget",
            "net.minecraft.client.gui.widget.AlwaysSelectedEntryListWidget.Entry",
            "net.minecraft.client.gui.widget.ElementListWidget",
            "net.minecraft.client.gui.widget.ElementListWidget.Entry",
            "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback",
            "net.minecraft.client.render.item.ItemRenderer",
            "net.minecraft.loot.LootManager",
            "net.minecraft.loot.LootTable",
            "net.minecraft.loot.context.LootContext",
            "net.minecraft.loot.context.LootContext.Builder",
            "net.minecraft.loot.context.LootContextType",
            "net.minecraft.loot.context.LootContextTypes",
            "net.minecraft.loot.context.LootContextParameterSet",
            "net.minecraft.loot.context.LootContextParameterSet.Builder",
            "net.minecraft.world.biome.Biome",
            "net.minecraft.enchantment.Enchantment",
            "net.minecraft.enchantment.EnchantmentTarget",
            "net.minecraft.world.gen.chunk.ChunkGenerator",
            "net.minecraft.world.gen.chunk.placement.StructurePlacementCalculator",
            "net.minecraft.server.world.ServerChunkManager",
            "net.minecraft.world.gen.structure.Structure",
            "net.minecraft.world.gen.structure.Structures",
            "net.minecraft.world.gen.structure.StructureKeys",
            "net.minecraft.client.util.math.MatrixStack",
            "net.minecraft.client.font.TextRenderer",
            "net.minecraft.client.font.TextVisitFactory",
            "net.minecraft.text.TextVisitFactory",
            "net.minecraft.entity.damage.DamageSource",
            "net.minecraft.entity.damage.DamageSources",
            "net.minecraft.entity.damage.DamageType",
            "net.minecraft.entity.damage.DamageTypes",
            "net.minecraft.registry.tag.DamageTypeTags",
            "net.minecraft.command.CommandRegistryWrapper",
            "net.minecraft.registry.RegistryWrapper",
            "net.minecraft.registry.SimpleDefaultedRegistry",
            "net.minecraft.entity.damage.EntityDamageSource",
            "net.minecraft.entity.damage.ProjectileDamageSource",
            "net.minecraft.client.gui.tooltip.TooltipComponent",
            "net.minecraft.screen.ScreenHandler",
            "net.minecraft.screen.ScreenHandlerType",
            "net.minecraft.resource.featuretoggle.FeatureFlags",
            "net.minecraft.predicate.entity.EntityPredicate",
            "net.minecraft.predicate.entity.EntityPredicate.Extended",
            "net.minecraft.predicate.entity.LootContextPredicate",
            "net.minecraft.sound.SoundEvent",
            "net.minecraft.sound.SoundEvents",
            "net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket",
            "net.minecraft.server.world.ChunkHolder",
            "net.minecraft.server.world.ChunkHolder.LevelType",
            "net.minecraft.server.world.ChunkLevelType",
            "net.minecraft.util.math.BlockPos",
            "net.minecraft.util.math.Vec3d",
            "net.minecraft.util.math.Vec3i",
            "net.minecraft.util.math.Position",
            "net.minecraft.util.math.MathHelper",
            "net.minecraft.world.World",
            "net.minecraft.world.WorldAccess",
            "net.minecraft.server.world.ServerWorld",
            "net.minecraft.client.world.ClientWorld",
            "net.minecraft.fluid.Fluid",
            "net.minecraft.fluid.FlowableFluid",
            "net.minecraft.client.MinecraftClient",
            "net.minecraft.client.network.AbstractClientPlayerEntity",
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking",
            "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking",
            "net.minecraft.client.render.model.json.ModelTransformation",
            "net.minecraft.client.render.model.json.ModelTransformation.Mode",
            "net.minecraft.client.render.model.json.ModelTransformationMode",
            "net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket",
            "net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket.Flag",
            "net.minecraft.network.packet.s2c.play.PositionFlag",
            "net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket",
            "net.minecraft.network.packet.s2c.play.EntityTrackerUpdateS2CPacket",
            "net.minecraft.network.packet.s2c.play.PlayerListS2CPacket",
            "net.minecraft.network.packet.s2c.play.PlayerListS2CPacket.Action",
            "net.minecraft.network.packet.s2c.play.PlayerRemoveS2CPacket",
            "net.minecraft.network.listener.ClientPlayPacketListener",
            "net.minecraft.entity.data.DataTracker",
            "net.minecraft.server.command.ServerCommandSource",
            "net.minecraft.server.network.ServerPlayNetworkHandler",
            "net.minecraft.server.network.ServerLoginNetworkHandler",
            "net.minecraft.client.Keyboard",
            "com.mojang.blaze3d.systems.RenderSystem",
            "net.minecraft.client.gui.widget.TextFieldWidget",
            "net.minecraft.client.gui.widget.PressableWidget",
            "net.minecraft.entity.Entity",
            "net.minecraft.entity.LivingEntity",
            "net.minecraft.entity.player.PlayerEntity",
            "net.minecraft.server.network.ServerPlayerEntity",
            "net.minecraft.client.network.ClientPlayerEntity",
            "net.minecraft.entity.projectile.ProjectileEntity",
            "net.minecraft.entity.projectile.PersistentProjectileEntity",
            "net.minecraft.entity.projectile.thrown.ThrownEntity",
            "net.minecraft.entity.projectile.thrown.ThrownItemEntity",
            "net.minecraft.entity.Tameable",
            "net.minecraft.entity.passive.AnimalEntity",
            "net.minecraft.entity.passive.TameableEntity",
            "net.minecraft.world.EntityView",
            "net.minecraft.server.MinecraftServer",
            "net.minecraft.loot.LootManager",
            "net.minecraft.loot.LootTable",
            "net.minecraft.loot.context.LootContext",
            "net.minecraft.loot.context.LootContext.Builder",
            "net.minecraft.loot.context.LootContextParameterSet",
            "net.minecraft.loot.context.LootContextParameterSet.Builder",
            "net.minecraft.util.math.random.Random",
            "net.minecraft.network.message.MessageMetadata",
            "net.minecraft.network.message.MessageHeader",
            "net.minecraft.network.message.DecoratedContents",
            "net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings",
        )

        val YARN_HIERARCHY: Map<String, Set<String>> = mapOf(
            "net.minecraft.entity.LivingEntity" to setOf("net.minecraft.entity.Entity"),
            "net.minecraft.entity.player.PlayerEntity" to setOf("net.minecraft.entity.LivingEntity"),
            "net.minecraft.server.network.ServerPlayerEntity" to setOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.client.network.AbstractClientPlayerEntity" to setOf("net.minecraft.entity.player.PlayerEntity"),
            "net.minecraft.client.network.ClientPlayerEntity" to setOf("net.minecraft.client.network.AbstractClientPlayerEntity"),
            "net.minecraft.fluid.FlowableFluid" to setOf("net.minecraft.fluid.Fluid"),
            "net.minecraft.world.World" to setOf("net.minecraft.world.WorldAccess", "net.minecraft.world.EntityView"),
            "net.minecraft.entity.mob.MobEntity" to setOf("net.minecraft.entity.LivingEntity"),
            "net.minecraft.entity.ExperienceOrbEntity" to setOf("net.minecraft.entity.Entity"),
            "net.minecraft.entity.ItemEntity" to setOf("net.minecraft.entity.Entity"),
            "net.minecraft.entity.projectile.ProjectileEntity" to setOf("net.minecraft.entity.Entity"),
            "net.minecraft.entity.projectile.PersistentProjectileEntity" to setOf("net.minecraft.entity.projectile.ProjectileEntity"),
            "net.minecraft.entity.projectile.thrown.ThrownEntity" to setOf("net.minecraft.entity.projectile.ProjectileEntity"),
            "net.minecraft.entity.projectile.thrown.ThrownItemEntity" to setOf("net.minecraft.entity.projectile.thrown.ThrownEntity"),
            "net.minecraft.entity.passive.AnimalEntity" to setOf("net.minecraft.entity.mob.MobEntity"),
            "net.minecraft.entity.passive.TameableEntity" to setOf("net.minecraft.entity.passive.AnimalEntity", "net.minecraft.entity.Tameable"),
            "net.minecraft.server.world.ServerWorld" to setOf("net.minecraft.world.World"),
            "net.minecraft.client.world.ClientWorld" to setOf("net.minecraft.world.World"),
            "net.minecraft.util.math.Vec3d" to setOf("net.minecraft.util.math.Position"),
            "net.minecraft.util.math.BlockPos" to setOf("net.minecraft.util.math.Vec3i"),
            "net.fabricmc.fabric.api.item.v1.FabricItemSettings" to setOf("net.minecraft.item.Item.Settings"),
            "net.minecraft.item.BlockItem" to setOf("net.minecraft.item.Item"),
            "net.minecraft.item.AliasedBlockItem" to setOf("net.minecraft.item.BlockItem"),
            "net.minecraft.item.ToolItem" to setOf("net.minecraft.item.Item"),
            "net.minecraft.item.SwordItem" to setOf("net.minecraft.item.ToolItem"),
            "net.minecraft.item.MiningToolItem" to setOf("net.minecraft.item.ToolItem"),
            "net.minecraft.item.ArmorItem" to setOf("net.minecraft.item.Item"),
            "net.minecraft.item.RangedWeaponItem" to setOf("net.minecraft.item.Item"),
            "net.minecraft.item.BowItem" to setOf("net.minecraft.item.RangedWeaponItem"),
            "net.minecraft.item.ItemPlacementContext" to setOf("net.minecraft.item.ItemUsageContext"),
            "net.minecraft.block.Block" to setOf("net.minecraft.block.AbstractBlock"),
            "net.minecraft.block.BlockWithEntity" to setOf("net.minecraft.block.Block"),
            "net.minecraft.block.AbstractFurnaceBlock" to setOf("net.minecraft.block.BlockWithEntity"),
            "net.minecraft.block.FurnaceBlock" to setOf("net.minecraft.block.AbstractFurnaceBlock"),
            "net.minecraft.client.gui.screen.Screen" to setOf("net.minecraft.client.gui.Drawable"),
            "net.minecraft.client.gui.screen.ingame.HandledScreen" to setOf("net.minecraft.client.gui.screen.Screen"),
            "net.minecraft.client.gui.widget.ClickableWidget" to setOf("net.minecraft.client.gui.Drawable"),
            "net.minecraft.client.gui.widget.PressableWidget" to setOf("net.minecraft.client.gui.widget.ClickableWidget"),
            "net.minecraft.client.gui.widget.ButtonWidget" to setOf("net.minecraft.client.gui.widget.PressableWidget"),
            "net.minecraft.client.gui.widget.TexturedButtonWidget" to setOf("net.minecraft.client.gui.widget.ButtonWidget"),
            "net.minecraft.client.gui.widget.TextFieldWidget" to setOf("net.minecraft.client.gui.widget.ClickableWidget"),
            "net.minecraft.client.gui.widget.EntryListWidget" to setOf("net.minecraft.client.gui.Drawable"),
            "net.minecraft.client.gui.widget.AlwaysSelectedEntryListWidget" to setOf("net.minecraft.client.gui.widget.EntryListWidget"),
            "net.minecraft.client.gui.widget.ElementListWidget" to setOf("net.minecraft.client.gui.widget.EntryListWidget"),
            "net.minecraft.client.gui.widget.AlwaysSelectedEntryListWidget.Entry" to setOf("net.minecraft.client.gui.widget.EntryListWidget.Entry"),
            "net.minecraft.client.gui.widget.ElementListWidget.Entry" to setOf("net.minecraft.client.gui.widget.EntryListWidget.Entry"),
            "net.minecraft.entity.damage.EntityDamageSource" to setOf("net.minecraft.entity.damage.DamageSource"),
            "net.minecraft.entity.damage.ProjectileDamageSource" to setOf("net.minecraft.entity.damage.EntityDamageSource"),
            "net.minecraft.recipe.AbstractCookingRecipe" to setOf("net.minecraft.recipe.Recipe"),
            "net.minecraft.recipe.SmeltingRecipe" to setOf("net.minecraft.recipe.AbstractCookingRecipe"),
            "net.minecraft.recipe.BlastingRecipe" to setOf("net.minecraft.recipe.AbstractCookingRecipe"),
            "net.minecraft.recipe.SmokingRecipe" to setOf("net.minecraft.recipe.AbstractCookingRecipe"),
            "net.minecraft.recipe.CampfireCookingRecipe" to setOf("net.minecraft.recipe.AbstractCookingRecipe"),
            "net.minecraft.recipe.CraftingRecipe" to setOf("net.minecraft.recipe.Recipe"),
            "net.minecraft.recipe.CuttingRecipe" to setOf("net.minecraft.recipe.Recipe"),
            "net.minecraft.recipe.StonecuttingRecipe" to setOf("net.minecraft.recipe.CuttingRecipe"),
            "net.minecraft.recipe.SmithingRecipe" to setOf("net.minecraft.recipe.Recipe"),
        )

        fun stripGenerics(raw: String): String {
            val sb = StringBuilder()
            var depth = 0
            for (ch in raw) {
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
                for (m in td.members.filterIsInstance<TypeDeclaration<*>>()) walk(pkg, rel, m)
            }
            for (cu in parsed.values) {
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                for (t in cu.types) walk(pkg, "", t)
            }
            return map
        }
    }
}
