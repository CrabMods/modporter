package com.modporter.rules.neoforge262to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.Parameter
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
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.nodeTypes.NodeWithImplements
import com.github.javaparser.ast.nodeTypes.NodeWithParameters
import com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Source bindings only. A value with unknown type still hides a type qualifier. */
internal class Neo262To2612JavaBindings(private val cu: CompilationUnit) {
    private val imports = cu.imports.filterNot { it.isStatic || it.isAsterisk }
        .groupBy({ it.nameAsString.substringAfterLast('.') }, { it.nameAsString })
    private val packages = cu.imports.filter { it.isAsterisk && !it.isStatic }.map { it.nameAsString }.toSet() +
        cu.packageDeclaration.map { it.nameAsString }.orElse("")
    private val staticImports = cu.imports.filter { it.isStatic }
    private val patterns by lazy { cu.findAll(TypePatternExpr::class.java) }

    private fun scopes(site: Node) = generateSequence(site) { it.parentNode.orElse(null) }

    private fun valueAt(site: Node, name: String): Node? {
        // Pattern scope can extend past the condition (including a negated early return).
        // Do not infer a binding from an outer declaration across such a pattern.
        val callable = scopes(site).firstOrNull { it is CallableDeclaration<*> }
        patterns.firstOrNull { it.nameAsString == name && (callable == null || callable.isAncestorOf(it)) }?.let { return it }
        var child = site
        for (scope in scopes(site).drop(1)) {
            if (scope is NodeWithParameters<*>) scope.parameters.firstOrNull { it.nameAsString == name }?.let { return it }
            if (scope is CatchClause && scope.parameter.nameAsString == name) return scope.parameter
            if (scope is EnumDeclaration) scope.entries.firstOrNull { it.nameAsString == name }?.let { return it }
            val members = when (scope) {
                is TypeDeclaration<*> -> scope.members
                is ObjectCreationExpr -> scope.anonymousClassBody.orElse(null)
                is EnumConstantDeclaration -> scope.classBody
                else -> null
            }
            members?.filterIsInstance<FieldDeclaration>()?.forEach { field ->
                field.variables.firstOrNull { it.nameAsString == name }?.let { return it }
            }
            val declarations = when (scope) {
                is BlockStmt, is SwitchEntry -> scope.childNodes.takeWhile { it !== child }
                    .filterIsInstance<ExpressionStmt>().map { it.expression }
                is ForStmt -> scope.initialization
                is ForEachStmt -> if (scope.body === child) listOf(scope.variable) else emptyList()
                is TryStmt -> if (scope.tryBlock === child) scope.resources else emptyList()
                is VariableDeclarationExpr -> listOf(scope)
                else -> emptyList()
            }
            for (decl in declarations.filterIsInstance<VariableDeclarationExpr>()) {
                decl.variables.firstOrNull { it.nameAsString == name }?.let { return it }
            }
            child = scope
        }
        return null
    }

    private fun refersTo(site: Node, raw: String, fqn: String): Boolean {
        val head = raw.substringBefore('.')
        if (scopes(site).any { scope ->
                (scope is NodeWithTypeParameters<*> && scope.typeParameters.any { it.nameAsString == head }) ||
                    (scope is TypeDeclaration<*> && (scope.nameAsString == head ||
                        scope.members.any { it is TypeDeclaration<*> && it.nameAsString == head })) ||
                    (scope is CompilationUnit && scope.types.any { it.nameAsString == head }) ||
                    (scope is BlockStmt && scope.statements.any { it.isLocalClassDeclarationStmt &&
                        it.asLocalClassDeclarationStmt().classDeclaration.nameAsString == head })
            }) return false
        if (raw == fqn) return head !in imports
        if (raw != fqn.substringAfterLast('.')) return false
        return imports[raw]?.let { it.singleOrNull() == fqn } ?: (fqn.substringBeforeLast('.') in packages)
    }

    fun staticOwner(site: Node, raw: String, fqn: String): Boolean {
        if (raw != fqn && raw != fqn.substringAfterLast('.')) return false
        val head = raw.substringBefore('.')
        return refersTo(site, raw, fqn) && valueAt(site, head) == null &&
            staticImports.none { !it.isAsterisk && it.nameAsString.substringAfterLast('.') == head }
    }

    private fun typed(expr: Expression, fqn: String): Boolean {
        val type = when (expr) {
            is EnclosedExpr -> return typed(expr.inner, fqn)
            is CastExpr -> expr.type
            is ObjectCreationExpr -> expr.type
            is NameExpr -> when (val decl = valueAt(expr, expr.nameAsString)) {
                is Parameter -> if (decl.isVarArgs) return false else decl.type
                is VariableDeclarator -> decl.type
                else -> return false
            }
            is FieldAccessExpr -> {
                if (expr.scope !is ThisExpr || expr.scope.asThisExpr().typeName.isPresent) return false
                val owner = scopes(expr).firstOrNull { it is TypeDeclaration<*> || it is ObjectCreationExpr }
                if (owner !is TypeDeclaration<*>) return false
                owner.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == expr.nameAsString }?.type
            }
            else -> null
        }
        return type is ClassOrInterfaceType && refersTo(type, type.nameWithScope, fqn)
    }

    private fun importedMethod(call: MethodCallExpr, owner: String): Boolean {
        val name = call.nameAsString
        // An enclosing or inherited method takes priority over a static import.
        if (scopes(call).any {
                (it is TypeDeclaration<*> && it.getMethodsByName(name).isNotEmpty()) ||
                    (it is ClassOrInterfaceDeclaration && it.extendedTypes.isNotEmpty()) ||
                    (it is NodeWithImplements<*> && it.implementedTypes.isNotEmpty()) ||
                    (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) || it is EnumConstantDeclaration
            }) return false
        val providers = staticImports.filter { it.isAsterisk || it.nameAsString.substringAfterLast('.') == name }
            .map { if (it.isAsterisk) it.nameAsString else it.nameAsString.substringBeforeLast('.') }.toSet()
        return providers == setOf(owner)
    }

    /** Only the four SDK pairs differing solely at the request slot are lossless. */
    fun spawnRequestSlot(call: MethodCallExpr, owner: String, request: String, index: Neo262To2612MixinTargetEntry): Int? {
        val name = call.nameAsString
        val load = name == "loadEntityRecursive"
        val args = call.arguments
        val instance = name == "create" && args.size == 2
        if (!instance && !(load && args.size == 4) && !(name == "create" && args.size == 3)) return null
        val slot = if (instance) 1 else 2
        val ctor = args[slot] as? ObjectCreationExpr ?: return null
        if (ctor.arguments.size != 2 || ctor.anonymousClassBody.isPresent || !refersTo(ctor, ctor.type.nameWithScope, request)) return null
        val scope = call.scope.orElse(null)
        when {
            instance -> if (scope == null || !typed(scope, owner)) return null
            scope == null -> if (!importedMethod(call, owner)) return null
            !staticOwner(call, scope.toString(), owner) -> return null
        }
        val level = "net.minecraft.world.level.Level"
        if (!typed(args[slot - 1], level)) return null
        val params = mutableListOf<String>()
        if (!instance) {
            val input = "net.minecraft.world.level.storage.ValueInput"
            val tag = "net.minecraft.nbt.CompoundTag"
            params += when {
                typed(args[0], input) -> input
                load && typed(args[0], tag) -> tag
                else -> return null
            }
        }
        params += level
        params += request
        if (load) {
            val processor = "net.minecraft.world.entity.EntityProcessor"
            val arg = args[3]
            if (!(arg is LambdaExpr && arg.parameters.size == 1) && !typed(arg, processor)) return null
            params += processor
        }
        val result = if (instance || load) "net.minecraft.world.entity.Entity" else "java.util.Optional"
        fun descriptor(fqn: String) = "L${fqn.replace('.', '/')};"
        val source = params.joinToString("", "$name(", ")${descriptor(result)}", transform = ::descriptor)
        val target = source.replace(descriptor(request), descriptor("net.minecraft.world.entity.EntitySpawnReason"))
        return slot.takeIf { source in index.removedMethodDescs && target in index.targetOverloads }
    }
}
