package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*

/** Physical side and optional mod availability are independent conditions. */
internal object GuardedMenuSubscribers {
    private fun parser() = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))

    private fun loaded(expr: Expression): Boolean = when (expr) {
        is EnclosedExpr -> loaded(expr.inner)
        is BinaryExpr -> expr.operator == BinaryExpr.Operator.AND && loaded(expr.left) && loaded(expr.right)
        is MethodCallExpr -> {
            val get = expr.scope.orElse(null) as? MethodCallExpr
            expr.nameAsString == "isLoaded" &&
                (expr.arguments.singleOrNull() as? StringLiteralExpr)?.value?.matches(Regex("[a-z][a-z0-9_]{1,63}")) == true &&
                get != null && get.nameAsString == "get" && get.arguments.isEmpty() &&
                get.scope.orElse(null)?.toString() in setOf("ModList", "net.neoforged.fml.ModList")
        }
        else -> false
    }

    private fun statements(stmt: Statement) = if (stmt is BlockStmt) stmt.statements.toList() else listOf(stmt)
    private fun registration(call: MethodCallExpr, param: String) = call.nameAsString == "register" &&
        call.scope.orElse(null)?.toString() in setOf(param, "event") && call.arguments.size == 2

    private fun queued(queue: MethodCallExpr, param: String): List<MethodCallExpr>? {
        if (queue.nameAsString != "enqueueWork" || queue.scope.orElse(null)?.toString() != param) return null
        val lambda = queue.arguments.singleOrNull() as? LambdaExpr ?: return null
        if (lambda.parameters.isNotEmpty()) return null
        return statements(lambda.body).map {
            val call = (it as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            if (!registration(call, param)) return null
            call
        }
    }

    /** Change the event on the whole method. Do not move individual calls through control flow. */
    fun retarget(body: String, param: String): String? {
        if (!Regex("""\b(?:event|${Regex.escape(param)})\.register\s*\(""").containsMatchIn(body)) return null
        val block = parser().parseBlock("{$body}").result.orElseThrow {
            IllegalArgumentException("Cannot prove menu registration scope")
        }
        val calls = block.findAll(MethodCallExpr::class.java).filter { registration(it, param) }
        if (calls.isEmpty()) return null
        if (block.findAll(IfStmt::class.java).isEmpty()) {
            val locals = block.findAll(VariableDeclarationExpr::class.java).flatMap { it.variables }.map { it.nameAsString }
            for (call in calls) {
                val stmt = call.parentNode.orElse(null)
                if (stmt is ExpressionStmt && stmt.parentNode.orElse(null) === block) {
                    require(call.arguments.none { arg -> arg.findAll(NameExpr::class.java).any { it.nameAsString in locals } }) {
                        "Menu registration captures a local value"
                    }
                    continue
                }
                val queue = (block.statements.singleOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr
                require(queue != null && queued(queue, param)?.size == calls.size) {
                    "Cannot split a nested or mixed queued menu registration"
                }
            }
            return null
        }
        val branch = block.statements.singleOrNull() as? IfStmt
        require(branch != null && !branch.elseStmt.isPresent && loaded(branch.condition)) {
            "Cannot prove the complete menu registration availability guard or evaluation order"
        }
        val registrations = statements(branch.thenStmt).flatMap { action ->
            val call = (action as? ExpressionStmt)?.expression as? MethodCallExpr
            require(call != null) { "Unsupported guarded menu statement" }
            if (registration(call, param)) listOf(call)
            else requireNotNull(queued(call, param)) { "Cannot separate guarded menu side effects" }
        }
        require(registrations.size == calls.size && registrations.all { call ->
            call.arguments.none { arg -> arg.findAll(NameExpr::class.java).any { it.nameAsString == param } }
        }) { "Menu registration captures the setup event" }
        val target = BlockStmt()
        registrations.forEach { target.addStatement(it.clone().setScope(NameExpr(param))) }
        branch.setThenStmt(target)
        return block.toString().removePrefix("{").removeSuffix("}")
    }

    /** A method reference from the main class would introduce an additional entry into this unit. */
    fun retain(source: String, owner: JavaTypeBlock, main: String): Boolean {
        val body = source.substring(owner.bodyStart, owner.end)
        if (!body.contains("isLoaded") || !body.contains("RegisterMenuScreensEvent")) return false
        val cu = parser().parse(source).result.orElseThrow { IllegalArgumentException("Cannot resolve guarded subscriber") }
        val name = cu.packageDeclaration.map { it.nameAsString + "." }.orElse("") + owner.referenceName
        val type = cu.findAll(ClassOrInterfaceDeclaration::class.java).singleOrNull {
            it.fullyQualifiedName.orElse("") == name
        } ?: error("Ambiguous guarded subscriber $name")
        val hooks = type.methods.filter { it.isAnnotationPresent("SubscribeEvent") }
        // A different helper in this class may independently test an optional mod.
        if (hooks.none { method ->
                method.parameters.singleOrNull()?.typeAsString?.substringAfterLast('.') == "RegisterMenuScreensEvent" &&
                    method.findAll(MethodCallExpr::class.java).any { it.nameAsString == "isLoaded" }
            }) return false
        val imports = cu.imports.filterNot { it.isAsterisk || it.isStatic }.map { it.nameAsString }
        fun platform(fqn: String) = imports.filter { it.substringAfterLast('.') == fqn.substringAfterLast('.') } == listOf(fqn)
        require(platform("net.neoforged.fml.common.EventBusSubscriber") && platform("net.neoforged.bus.api.SubscribeEvent") &&
            platform("net.neoforged.neoforge.client.event.RegisterMenuScreensEvent") &&
            (platform("net.neoforged.fml.ModList") || !Regex("""(?<!\.)\bModList\b""").containsMatchIn(body)) &&
            cu.findAll(ClassOrInterfaceDeclaration::class.java).none { it.nameAsString == "ModList" } &&
            type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty() && (type.isTopLevelType || type.isStatic) &&
            type.members.none { it is InitializerDeclaration && it.isStatic } &&
            type.fields.none { field -> field.isStatic && field.variables.any { it.initializer.map { e -> e !is LiteralExpr }.orElse(false) } }) {
            "Unproven imports or observable initialization in guarded subscriber $name"
        }
        require(hooks.isNotEmpty() && hooks.all { method ->
            val guard = method.body.orElse(null)?.statements?.singleOrNull() as? IfStmt
            method.isStatic && method.type.isVoidType && method.parameters.size == 1 &&
                type.getMethodsByName(method.nameAsString).size == 1 && guard != null &&
                !guard.elseStmt.isPresent && loaded(guard.condition) &&
                !Regex("""\b${Regex.escape(owner.name)}\s*::\s*${Regex.escape(method.nameAsString)}\b""").containsMatchIn(main)
        }) { "Ambiguous, duplicate or unguarded subscriber $name" }
        return true
    }
}
