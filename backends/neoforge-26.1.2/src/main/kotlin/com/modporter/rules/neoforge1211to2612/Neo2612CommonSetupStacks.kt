package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Defers `FMLCommonSetupEvent` (phase 0) and sided setup (phase 1) statements whose transitive project
 * call graph or triggered class initializers construct `ItemStack`s before 26.1.2 binds item default
 * components (`DefaultDataComponentsBoundEvent`).
 */
internal class Neo2612CommonSetupStacks(
    private val project: Path,
    private val units: Collection<CompilationUnit>,
    private val types: TypeSolver
) {
    private val enabled: Boolean by lazy {
        !Neo2612LibraryClientContracts.isLibrary(project) &&
            Neo2612ModMetadata.modIdOrNull(project) != null
    }
    private val modId: String? by lazy { Neo2612ModMetadata.modIdOrNull(project) }
    private val helperPkg: String by lazy { "com.modporter.generated.${requireNotNull(modId)}.v2612.lifecycle" }
    private val helperFqn: String by lazy { "$helperPkg.LegacyDeferredSetup" }
    private var used = false
    private val report = linkedSetOf<ReportNote>()
    private val projectDeclaredTypes: Set<String> by lazy { Neo2612LibraryApiSurfaces.projectDeclaredTypes(units) }

    private data class DeferredStmt(val stmt: ExpressionStmt, val phase: Int)

    private val planByUnit: IdentityHashMap<CompilationUnit, List<DeferredStmt>> by lazy {
        computePlan()
    }

    private fun isAsyncLambda(lambda: LambdaExpr): Boolean {
        val parentCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        return parentCall.nameAsString in ASYNC_OR_DEFERRED_LAMBDAS
    }

    private fun isRegistrationCallback(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "addPlugin" || call.arguments.size != 1) return false
        if (!Neo2612LibraryApiSurfaces.isExternalLibraryType("net.createmod.ponder.foundation.PonderIndex", projectDeclaredTypes)) return false
        val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
        return owner == "net.createmod.ponder.foundation.PonderIndex" ||
            call.scope.map { it.toString().substringAfterLast('.') == "PonderIndex" }.orElse(false)
    }

    private fun walkSync(node: Node, visit: (Node) -> Unit) = walkSyncNode(node, node, visit)

    private fun walkSyncNode(node: Node, root: Node, visit: (Node) -> Unit) {
        if (node is LambdaExpr && isAsyncLambda(node)) return
        if (node is MethodCallExpr && isRegistrationCallback(node)) return
        if (node !== root && (node is TypeDeclaration<*> || node is MethodDeclaration || node is ConstructorDeclaration)) return
        visit(node)
        for (child in node.childNodes) {
            walkSyncNode(child, root, visit)
        }
    }

    private fun hasEarlyStackDirect(root: Node, unit: CompilationUnit): Boolean {
        val itemImported = unit.imports.any { !it.isStatic && (it.nameAsString == ITEM_STACK || it.isAsterisk) }
        var hit = false
        walkSync(root) { node ->
            if (hit) return@walkSync
            when (node) {
                is ObjectCreationExpr -> {
                    if (node.type.nameAsString == "ItemStack") {
                        val created = runCatching { node.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        if (created == ITEM_STACK || (created == null && node.arguments.isNotEmpty() && itemImported)) {
                            hit = true
                        }
                    }
                }
                is MethodCallExpr -> {
                    if (node.nameAsString == "getDefaultInstance" && node.arguments.isEmpty()) {
                        val owner = runCatching { Neo2612Resolution.method(node, types).declaringType().qualifiedName }.getOrNull()
                        if (owner == ITEM) hit = true
                    }
                }
            }
        }
        return hit
    }

    private fun computePlan(): IdentityHashMap<CompilationUnit, List<DeferredStmt>> {
        val result = IdentityHashMap<CompilationUnit, List<DeferredStmt>>()
        if (!enabled) return result

        data class SetupMethod(val unit: CompilationUnit, val method: MethodDeclaration, val paramName: String)
        val commonMethods = mutableListOf<SetupMethod>()
        val sidedMethods = mutableListOf<SetupMethod>()
        for (unit in units) {
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val param = method.parameters.singleOrNull() ?: continue
                val rawSimple = param.type.asString().substringBefore('<').substringAfterLast('.')
                if (rawSimple !in names) continue
                val desc = runCatching { param.type.resolve().describe() }.getOrNull() ?: continue
                when (desc) {
                    COMMON_SETUP -> commonMethods += SetupMethod(unit, method, param.nameAsString)
                    in SIDED_SETUPS -> sidedMethods += SetupMethod(unit, method, param.nameAsString)
                }
            }
        }
        if (commonMethods.isEmpty() && sidedMethods.isEmpty()) return result

        fun hasUnsafeLambdaCapture(stmt: ExpressionStmt, method: MethodDeclaration): Boolean {
            val mutatedLocals = hashSetOf<String>()
            val body = method.body.orElse(null) ?: return false
            body.findAll(AssignExpr::class.java).forEach { (it.target as? NameExpr)?.let { n -> mutatedLocals += n.nameAsString } }
            body.findAll(UnaryExpr::class.java).forEach { (it.expression as? NameExpr)?.let { n -> mutatedLocals += n.nameAsString } }
            val localNames = body.findAll(VariableDeclarator::class.java).map { it.nameAsString }.toSet() +
                method.parameters.map { it.nameAsString }
            return stmt.findAll(NameExpr::class.java).any { n -> n.nameAsString in localNames && n.nameAsString in mutatedLocals }
        }

        fun throwsCheckedException(expr: Expression): Boolean {
            var checked = false
            expr.findAll(MethodCallExpr::class.java).forEach { call ->
                val exns = runCatching { Neo2612Resolution.method(call, types).specifiedExceptions }.getOrNull().orEmpty()
                if (exns.isNotEmpty()) checked = true
            }
            return checked
        }

        fun isSetupCandidate(stmt: ExpressionStmt, eventParam: String, inEnqueuedLambda: Boolean, enclosingMethod: MethodDeclaration): Boolean {
            val expr = stmt.expression
            if (expr is com.github.javaparser.ast.expr.VariableDeclarationExpr) return false
            if (expr is MethodCallExpr) {
                if ((expr.scope.orElse(null) as? NameExpr)?.nameAsString == eventParam) return false
                val owner = runCatching { Neo2612Resolution.method(expr, types).declaringType().qualifiedName }.getOrNull()
                if (owner != null && (owner.startsWith("com.modporter.generated.") || owner in KEEP_IMMEDIATE_OWNERS)) return false
            }
            if (inEnqueuedLambda || enclosingMethod.thrownExceptions.isEmpty()) return true
            return !throwsCheckedException(expr)
        }

        fun candidateStatements(method: MethodDeclaration, eventParam: String): List<List<ExpressionStmt>> {
            val body = method.body.orElse(null) ?: return emptyList()
            val groups = mutableListOf<List<ExpressionStmt>>()
            val topStmts = mutableListOf<ExpressionStmt>()
            for (st in body.statements) {
                val es = st as? ExpressionStmt ?: continue
                val call = es.expression as? MethodCallExpr
                if (call != null && call.nameAsString == "enqueueWork" && call.arguments.size == 1 &&
                    (call.scope.orElse(null) as? NameExpr)?.nameAsString == eventParam
                ) {
                    val lambda = call.getArgument(0) as? LambdaExpr ?: continue
                    val workStmts = when (val lBody = lambda.body) {
                        is BlockStmt -> lBody.statements.filterIsInstance<ExpressionStmt>()
                        is ExpressionStmt -> listOf(lBody)
                        else -> emptyList()
                    }
                    val filtered = workStmts.filter { !hasUnsafeLambdaCapture(it, method) && isSetupCandidate(it, eventParam, true, method) }
                    if (filtered.isNotEmpty()) groups += filtered
                } else if (!hasUnsafeLambdaCapture(es, method) && isSetupCandidate(es, eventParam, false, method)) {
                    topStmts += es
                }
            }
            if (topStmts.isNotEmpty()) groups += topStmts
            return groups
        }

        val commonCandidates = commonMethods.map { it to candidateStatements(it.method, it.paramName) }.filter { it.second.isNotEmpty() }
        val sidedCandidates = sidedMethods.map { it to candidateStatements(it.method, it.paramName) }.filter { it.second.isNotEmpty() }
        if (commonCandidates.isEmpty() && sidedCandidates.isEmpty()) return result

        val unitOf = IdentityHashMap<CallableDeclaration<*>, CompilationUnit>()
        val typeUnitOf = IdentityHashMap<TypeDeclaration<*>, CompilationUnit>()
        val typesByFqn = mutableMapOf<String, TypeDeclaration<*>>()
        val methodsByFqnKey = mutableMapOf<String, MutableList<MethodDeclaration>>()
        val ctorsByFqnArity = mutableMapOf<String, MutableList<ConstructorDeclaration>>()
        val projectMethodNames = hashSetOf<String>()
        val projectSimpleTypeNames = hashSetOf<String>()
        val projectStaticFieldNames = hashSetOf<String>()

        for (unit in units) {
            for (typeDecl in unit.findAll(TypeDeclaration::class.java)) {
                val fqn = typeDecl.fullyQualifiedName.orElse(null) ?: continue
                typesByFqn[fqn] = typeDecl
                typeUnitOf[typeDecl] = unit
                projectSimpleTypeNames += typeDecl.nameAsString
                if (typeDecl is EnumDeclaration) {
                    typeDecl.entries.forEach { projectStaticFieldNames += it.nameAsString }
                }
                for (field in typeDecl.fields) {
                    if (field.isStatic) {
                        field.variables.forEach { projectStaticFieldNames += it.nameAsString }
                    }
                }
                for (m in typeDecl.methods) {
                    unitOf[m] = unit
                    projectMethodNames += m.nameAsString
                    methodsByFqnKey.getOrPut("$fqn#${m.nameAsString}#${m.parameters.size}") { mutableListOf() } += m
                }
                for (c in typeDecl.constructors) {
                    unitOf[c] = unit
                    ctorsByFqnArity.getOrPut("$fqn#${c.parameters.size}") { mutableListOf() } += c
                }
            }
        }

        fun resolveMethodTargets(call: MethodCallExpr): List<MethodDeclaration> {
            if (call.nameAsString !in projectMethodNames) return emptyList()
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return emptyList()
            val ownerFqn = runCatching { resolved.declaringType().qualifiedName }.getOrNull() ?: return emptyList()
            val list = methodsByFqnKey["$ownerFqn#${resolved.name}#${resolved.numberOfParams}"] ?: return emptyList()
            if (resolved.isStatic) return list
            val sig = runCatching { resolved.qualifiedSignature }.getOrNull()
            return list.filter { m -> sig == null || runCatching { m.resolve().qualifiedSignature }.getOrNull() == sig }.ifEmpty { list }
        }

        fun resolveCtorTargets(creation: ObjectCreationExpr): List<ConstructorDeclaration> {
            if (creation.type.nameAsString !in projectSimpleTypeNames) return emptyList()
            val resolved = runCatching { creation.resolve() }.getOrNull() ?: return emptyList()
            val ownerFqn = runCatching { resolved.declaringType().qualifiedName }.getOrNull() ?: return emptyList()
            return ctorsByFqnArity["$ownerFqn#${resolved.numberOfParams}"].orEmpty()
        }

        fun referencedFieldTypes(typeDecl: TypeDeclaration<*>): Set<String> {
            val acc = hashSetOf<String>()
            for (field in typeDecl.fields) {
                for (cit in field.elementType.findAll(ClassOrInterfaceType::class.java)) {
                    if (cit.nameAsString !in projectSimpleTypeNames) continue
                    val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull()
                    if (fqn != null && fqn in typesByFqn) acc += fqn
                }
            }
            if (typeDecl is ClassOrInterfaceDeclaration) {
                for (ext in typeDecl.extendedTypes) {
                    if (ext.nameAsString !in projectSimpleTypeNames) continue
                    val fqn = runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull()
                    if (fqn != null && fqn in typesByFqn) acc += fqn
                }
            }
            return acc
        }

        fun staticInitNodes(typeDecl: TypeDeclaration<*>): List<Node> {
            val nodes = mutableListOf<Node>()
            if (typeDecl is EnumDeclaration) {
                nodes += typeDecl.entries
            }
            for (member in typeDecl.members) {
                when (member) {
                    is FieldDeclaration -> if (member.isStatic) nodes += member
                    is InitializerDeclaration -> if (member.isStatic) nodes += member
                    else -> {}
                }
            }
            return nodes
        }

        fun staticInitTypesForNode(node: Node): Set<String> {
            val acc = hashSetOf<String>()
            when (node) {
                is ClassExpr -> {
                    val cit = node.type as? ClassOrInterfaceType
                    if (cit != null && cit.nameAsString in projectSimpleTypeNames) {
                        val qn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull()
                        if (qn != null && qn in typesByFqn) acc += qn
                    }
                }
                is ObjectCreationExpr -> {
                    if (node.type.nameAsString in projectSimpleTypeNames) {
                        val qn = runCatching { node.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        if (qn != null && qn in typesByFqn) acc += qn
                    }
                }
                is FieldAccessExpr -> {
                    if (node.nameAsString in projectStaticFieldNames) {
                        val f = runCatching { node.resolve() }.getOrNull()
                        if (f != null && f.isField) {
                            val decl = runCatching { f.asField().declaringType().qualifiedName }.getOrNull()
                            if (decl != null && decl in typesByFqn) acc += decl
                        }
                    }
                }
                is NameExpr -> {
                    if (node.nameAsString in projectStaticFieldNames) {
                        val f = runCatching { node.resolve() }.getOrNull()
                        if (f != null && f.isField) {
                            val decl = runCatching { f.asField().declaringType().qualifiedName }.getOrNull()
                            if (decl != null && decl in typesByFqn) acc += decl
                        }
                    }
                }
                is MethodCallExpr -> {
                    if (node.nameAsString in projectMethodNames) {
                        val m = runCatching { Neo2612Resolution.method(node, types) }.getOrNull()
                        if (m != null && m.isStatic) {
                            val decl = runCatching { m.declaringType().qualifiedName }.getOrNull()
                            if (decl != null && decl in typesByFqn) acc += decl
                        }
                    }
                }
            }
            return acc
        }

        val callEdges = IdentityHashMap<CallableDeclaration<*>, MutableSet<CallableDeclaration<*>>>()
        val callableTypeTriggers = IdentityHashMap<CallableDeclaration<*>, MutableSet<String>>()
        val directStack = Collections.newSetFromMap(IdentityHashMap<CallableDeclaration<*>, Boolean>())
        val staticFields = IdentityHashMap<CallableDeclaration<*>, MutableSet<String>>()

        fun recordStaticField(expr: Node, targetSet: MutableSet<String>) {
            when (expr) {
                is FieldAccessExpr -> {
                    if (expr.nameAsString !in projectStaticFieldNames) return
                    val f = runCatching { expr.resolve() }.getOrNull()
                    if (f != null && f.isField) {
                        val fld = f.asField()
                        val decl = runCatching { fld.declaringType().qualifiedName }.getOrNull()
                        if (fld.isStatic && decl in typesByFqn) targetSet += "$decl#${fld.name}"
                    }
                }
                is NameExpr -> {
                    if (expr.nameAsString !in projectStaticFieldNames) return
                    val f = runCatching { expr.resolve() }.getOrNull()
                    if (f != null && f.isField) {
                        val fld = f.asField()
                        val decl = runCatching { fld.declaringType().qualifiedName }.getOrNull()
                        if (fld.isStatic && decl in typesByFqn) targetSet += "$decl#${fld.name}"
                    }
                }
            }
        }

        val staticStackTypes = hashSetOf<String>()
        val typeReflectEdges = mutableMapOf<String, MutableSet<String>>()
        val typeInitEdges = mutableMapOf<String, MutableSet<CallableDeclaration<*>>>()

        val visitedCallables = Collections.newSetFromMap(IdentityHashMap<CallableDeclaration<*>, Boolean>())
        val visitedTypes = hashSetOf<String>()
        val callableQueue = ArrayDeque<CallableDeclaration<*>>()
        val typeQueue = ArrayDeque<String>()

        fun enqueueCallable(c: CallableDeclaration<*>) {
            if (c in unitOf && visitedCallables.add(c)) callableQueue.addLast(c)
        }

        fun enqueueType(fqn: String) {
            if (fqn in typesByFqn && visitedTypes.add(fqn)) typeQueue.addLast(fqn)
        }

        for ((_, groups) in commonCandidates) {
            for (group in groups) for (st in group) {
                walkSync(st.expression) { node ->
                    when (node) {
                        is MethodCallExpr -> resolveMethodTargets(node).forEach(::enqueueCallable)
                        is ObjectCreationExpr -> resolveCtorTargets(node).forEach(::enqueueCallable)
                    }
                    staticInitTypesForNode(node).forEach(::enqueueType)
                }
            }
        }
        for ((_, groups) in sidedCandidates) {
            for (group in groups) for (st in group) {
                walkSync(st.expression) { node ->
                    when (node) {
                        is MethodCallExpr -> resolveMethodTargets(node).forEach(::enqueueCallable)
                        is ObjectCreationExpr -> resolveCtorTargets(node).forEach(::enqueueCallable)
                    }
                    staticInitTypesForNode(node).forEach(::enqueueType)
                }
            }
        }

        while (callableQueue.isNotEmpty() || typeQueue.isNotEmpty()) {
            while (typeQueue.isNotEmpty()) {
                val fqn = typeQueue.removeFirst()
                val typeDecl = typesByFqn[fqn] ?: continue
                val u = typeUnitOf[typeDecl] ?: continue
                val refs = referencedFieldTypes(typeDecl).toMutableSet()
                refs.forEach(::enqueueType)
                typeReflectEdges[fqn] = refs
                val initCalls = Collections.newSetFromMap(IdentityHashMap<CallableDeclaration<*>, Boolean>())
                for (initNode in staticInitNodes(typeDecl)) {
                    if (hasEarlyStackDirect(initNode, u)) staticStackTypes += fqn
                    walkSync(initNode) { n ->
                        when (n) {
                            is MethodCallExpr -> resolveMethodTargets(n).forEach { initCalls += it; enqueueCallable(it) }
                            is ObjectCreationExpr -> resolveCtorTargets(n).forEach { initCalls += it; enqueueCallable(it) }
                        }
                        staticInitTypesForNode(n).forEach { depFqn ->
                            typeReflectEdges.getValue(fqn) += depFqn
                            enqueueType(depFqn)
                        }
                    }
                }
                typeInitEdges[fqn] = initCalls
            }
            while (callableQueue.isNotEmpty()) {
                val callable = callableQueue.removeFirst()
                val unit = unitOf[callable] ?: continue
                if (hasEarlyStackDirect(callable, unit)) directStack += callable
                val edges = Collections.newSetFromMap(IdentityHashMap<CallableDeclaration<*>, Boolean>())
                val triggers = hashSetOf<String>()
                val fields = hashSetOf<String>()
                walkSync(callable) { node ->
                    when (node) {
                        is MethodCallExpr -> resolveMethodTargets(node).forEach { edges += it; enqueueCallable(it) }
                        is ObjectCreationExpr -> resolveCtorTargets(node).forEach { edges += it; enqueueCallable(it) }
                    }
                    staticInitTypesForNode(node).forEach { depFqn ->
                        triggers += depFqn
                        enqueueType(depFqn)
                    }
                    recordStaticField(node, fields)
                }
                callEdges[callable] = edges
                callableTypeTriggers[callable] = triggers
                staticFields[callable] = fields
            }
        }

        val createsStack = Collections.newSetFromMap(IdentityHashMap<CallableDeclaration<*>, Boolean>())
        createsStack.addAll(directStack)
        var changed = true
        while (changed) {
            changed = false
            for ((fqn, initCalls) in typeInitEdges) {
                if (fqn !in staticStackTypes && (initCalls.any { it in createsStack } ||
                        typeReflectEdges[fqn].orEmpty().any { it in staticStackTypes })
                ) {
                    staticStackTypes += fqn
                    changed = true
                }
            }
            for (callable in visitedCallables) {
                if (callable in createsStack) continue
                if (callEdges[callable].orEmpty().any { it in createsStack } ||
                    callableTypeTriggers[callable].orEmpty().any { it in staticStackTypes }
                ) {
                    createsStack += callable
                    changed = true
                }
            }
        }

        val transitiveFields = IdentityHashMap<CallableDeclaration<*>, Set<String>>()
        fun fieldsOf(callable: CallableDeclaration<*>): Set<String> {
            transitiveFields[callable]?.let { return it }
            val visited = Collections.newSetFromMap(IdentityHashMap<CallableDeclaration<*>, Boolean>())
            val acc = hashSetOf<String>()
            val queue = ArrayDeque<CallableDeclaration<*>>()
            queue += callable
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                acc += staticFields[cur].orEmpty()
                callEdges[cur].orEmpty().forEach { if (it !in visited) queue += it }
            }
            transitiveFields[callable] = acc
            return acc
        }

        fun exprCreatesStack(expr: Expression, unit: CompilationUnit): Boolean {
            var hit = false
            val itemImported = unit.imports.any { !it.isStatic && (it.nameAsString == ITEM_STACK || it.isAsterisk) }
            walkSync(expr) { node ->
                if (hit) return@walkSync
                when (node) {
                    is ObjectCreationExpr -> {
                        if (node.type.nameAsString == "ItemStack" || node.type.nameAsString in projectSimpleTypeNames) {
                            val created = runCatching { node.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                            if (created == ITEM_STACK || (created == null && node.type.nameAsString == "ItemStack" && node.arguments.isNotEmpty() && itemImported) ||
                                resolveCtorTargets(node).any { it in createsStack }
                            ) {
                                hit = true
                            }
                        }
                    }
                    is MethodCallExpr -> {
                        if (node.nameAsString == "getDefaultInstance" && node.arguments.isEmpty()) {
                            val owner = runCatching { Neo2612Resolution.method(node, types).declaringType().qualifiedName }.getOrNull()
                            if (owner == ITEM) hit = true
                        }
                        if (!hit && resolveMethodTargets(node).any { it in createsStack }) hit = true
                    }
                }
                if (!hit && staticInitTypesForNode(node).any { it in staticStackTypes }) {
                    hit = true
                }
            }
            return hit
        }

        fun exprStaticFields(expr: Expression): Set<String> {
            val acc = hashSetOf<String>()
            walkSync(expr) { node ->
                recordStaticField(node, acc)
                when (node) {
                    is MethodCallExpr -> resolveMethodTargets(node).forEach { acc += fieldsOf(it) }
                    is ObjectCreationExpr -> resolveCtorTargets(node).forEach { acc += fieldsOf(it) }
                }
            }
            return acc
        }

        val deferredByUnit = IdentityHashMap<CompilationUnit, MutableList<DeferredStmt>>()
        val phase0Fields = hashSetOf<String>()

        for ((sm, groups) in commonCandidates) {
            for (group in groups) {
                val blockDeferredFields = hashSetOf<String>()
                for (st in group) {
                    val creates = exprCreatesStack(st.expression, sm.unit)
                    val fields = exprStaticFields(st.expression)
                    if (creates || fields.any { it in blockDeferredFields }) {
                        deferredByUnit.getOrPut(sm.unit) { mutableListOf() } += DeferredStmt(st, 0)
                        blockDeferredFields += fields
                        phase0Fields += fields
                    }
                }
            }
        }

        for ((sm, groups) in sidedCandidates) {
            for (group in groups) {
                for (st in group) {
                    val creates = exprCreatesStack(st.expression, sm.unit)
                    val fields = exprStaticFields(st.expression)
                    if (creates || fields.any { it in phase0Fields }) {
                        deferredByUnit.getOrPut(sm.unit) { mutableListOf() } += DeferredStmt(st, 1)
                    }
                }
            }
        }

        deferredByUnit.forEach { (u, list) -> result[u] = list }
        return result
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val deferred = planByUnit[unit].orEmpty()
        if (deferred.isNotEmpty()) {
            used = true
            val unitFile = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElse("<source>")
            report += ReportNote(
                "Common setup item stacks",
                "`$unitFile`: deferred ${deferred.size} setup statement(s) that build ItemStacks (or read their state) until 26.1.2 DefaultDataComponentsBoundEvent"
            )
        }
        return emptyList()
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val deferred = planByUnit[unit].orEmpty()
        if (deferred.isEmpty()) return emptyList()
        used = true
        val helper = helperFqn
        return deferred.map { (stmt, phase) ->
            {
                if (stmt.parentNode.isPresent) {
                    val wrapped = StaticJavaParser.parseStatement("$helper.defer($phase, () -> { $stmt });")
                    check(stmt.replace(wrapped)) { "Cannot wrap setup statement for component binding deferral: $stmt" }
                }
            }
        }
    }

    fun generated(): Map<Path, String> {
        if (!used || !enabled) return emptyMap()
        val mod = requireNotNull(modId)
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyDeferredSetup.java.template")) {
            "Missing template LegacyDeferredSetup.java.template"
        }.bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", helperPkg)
            .replace("@MODID@", mod)
        return mapOf(project.resolve("src/main/java/${helperFqn.replace('.', '/')}.java") to text)
    }

    fun notes(): List<ReportNote> = report.toList()

    companion object {
        private const val ITEM = "net.minecraft.world.item.Item"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val COMMON_SETUP = "net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent"
        private val SIDED_SETUPS = setOf(
            "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent",
            "net.neoforged.fml.event.lifecycle.FMLDedicatedServerSetupEvent",
            "net.neoforged.neoforge.client.event.RegisterMenuScreensEvent"
        )
        private val ASYNC_OR_DEFERRED_LAMBDAS = setOf(
            "register", "icon", "displayItems", "addListener", "memoize", "defer", "replace", "enqueueWork", "addPlugin"
        )
        private val KEEP_IMMEDIATE_OWNERS = setOf(
            "net.minecraft.client.renderer.item.ItemProperties",
            "terrablender.api.Regions",
            "terrablender.api.SurfaceRuleManager"
        )
        val names = listOf(
            "FMLCommonSetupEvent",
            "FMLClientSetupEvent",
            "FMLDedicatedServerSetupEvent",
            "RegisterMenuScreensEvent"
        )
    }
}
