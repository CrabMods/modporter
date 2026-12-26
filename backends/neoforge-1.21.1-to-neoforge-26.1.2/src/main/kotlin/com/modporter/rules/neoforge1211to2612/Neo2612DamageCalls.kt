package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.util.Collections
import java.util.IdentityHashMap

/** Source boolean damage uses the native split dispatcher; source-owned callbacks retain their two side bodies. */
internal class Neo2612DamageCalls(private val units: List<CompilationUnit>, private val types: TypeSolver,
                                  private val overrides: Neo2612DamageOverrides) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var calls = 0
    private var bridges = 0
    private fun parameters(method: ResolvedMethodDeclaration) =
        (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() }
    private fun isA(type: ResolvedReferenceTypeDeclaration, name: String) = type.qualifiedName == name || type.allAncestors.any { it.qualifiedName == name }
    private fun hurt(method: ResolvedMethodDeclaration) = method.name == "hurt" && parameters(method) == listOf(DAMAGE, "float") && isA(method.declaringType(), ENTITY)
    private fun pureSideFreeExpr(expr: Expression): Boolean =
        expr is NameExpr || (expr is FieldAccessExpr && expr.scope.let { it is ThisExpr && it.typeName.isEmpty })
    private fun inGoalContext(call: MethodCallExpr): Boolean {
        val enclosingClass = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val resolved = runCatching { enclosingClass.resolve() }.getOrNull() ?: return false
        return isA(resolved, GOAL)
    }
    private val java17Parser = com.github.javaparser.JavaParser(
        com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17)
    )
    private fun parseJava17Stmt(code: String) =
        com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(java17Parser.parseStatement(code).result.orElseThrow())
    private fun parseJava17Expr(code: String) =
        com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(java17Parser.parseExpression<Expression>(code).result.orElseThrow())
    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }

    init {
        val attacks = mutableListOf<Triple<CompilationUnit, ClassOrInterfaceDeclaration, MethodDeclaration>>()
        val attackMethods = Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
        val levelOverrides = mutableListOf<MethodDeclaration>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.isStatic) continue
            if (method.nameAsString == "level" && method.parameters.isEmpty()) {
                val declaration = method.resolve().declaringType()
                if (isA(declaration, ENTITY)) levelOverrides += method
            }
            if (method.nameAsString == "hurtOrSimulate" && method.parameters.size == 2) {
                val declaration = method.resolve()
                require(parameters(declaration) != listOf(DAMAGE, "float") || !isA(declaration.declaringType(), ENTITY)) {
                    "A source hurtOrSimulate method collides with the target final dispatcher: $method"
                }
            }
            if (method.nameAsString != "doHurtTarget" || method.parameters.size != 1) continue
            val declaration = method.resolve()
            if (parameters(declaration) != listOf(ENTITY) || !isA(declaration.declaringType(), LIVING_ENTITY)) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit)) { "A mixin doHurtTarget override needs target-descriptor transport: $method" }
            val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                ?: throw IllegalArgumentException("Anonymous mob attack overrides need a named compatibility callback: $method")
            require(method.isPublic && method.type.asString() == "boolean" && method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty()) {
                "Source mob attack callback is not a public non-generic boolean hook: $method"
            }
            require(owner.resolve().allMethods.none { it.name == "doHurtTarget" && parameters(it.declaration) == listOf(SERVER_LEVEL, ENTITY) }) {
                "Source mob class already has the target doHurtTarget(ServerLevel,Entity) hook: ${owner.nameAsString}"
            }
            attacks += Triple(unit, owner, method)
            attackMethods += method
        }
        val attackOwners = attacks.map { it.second.resolve().qualifiedName }.toSet()
        for ((unit, owner, method) in attacks) {
            // Keep the old virtual descriptor for project callers and subclasses, and add the new native entry point.
            // Replacing only the call inside the old method would compile while silently losing the Mob callback.
            val inheritedBridge = owner.resolve().allAncestors.any { it.qualifiedName in attackOwners }
            add(unit) {
                method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                if (!inheritedBridge) owner.addMember(StaticJavaParser.parseBodyDeclaration(
                    "@Override public boolean doHurtTarget($SERVER_LEVEL modporterLevel, $ENTITY modporterTarget) { " +
                        "return this.doHurtTarget(modporterTarget); }"))
            }
            if (!inheritedBridge) bridges++
        }
        val superHurtBridges = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "hurt" && call.arguments.size == 2 && !overrides.owns(call)) {
                    val method = Neo2612Resolution.method(call, types)
                    if (!hurt(method)) continue
                    val scope = call.scope.orElse(null)
                    if (scope is SuperExpr) {
                        val enclosingClass = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val resolvedEnclosing = enclosingClass?.takeIf { !it.isInterface && !Neo2612EntityRendering.isMixinUnit(unit) }
                            ?.let { runCatching { it.resolve() }.getOrNull() }
                        require(
                            scope.typeName.isEmpty &&
                                enclosingClass != null &&
                                resolvedEnclosing != null &&
                                isA(resolvedEnclosing, LIVING_ENTITY) &&
                                enclosingClass.methods.none { it.nameAsString == "modporterSuperHurt" }
                        ) {
                            "A source super.hurt outside a transported server override needs its exact base body: $call"
                        }
                        if (superHurtBridges.add(enclosingClass)) {
                            add(unit) {
                                enclosingClass.addMember(StaticJavaParser.parseBodyDeclaration(
                                    "private boolean modporterSuperHurt($DAMAGE modporterSource, float modporterAmount) { " +
                                        "return this.level() instanceof $SERVER_LEVEL " +
                                        "? super.hurtServer(($SERVER_LEVEL) this.level(), modporterSource, modporterAmount) " +
                                        ": super.hurtClient(modporterSource); }"
                                ))
                            }
                            bridges++
                        }
                        add(unit) {
                            call.setScope(ThisExpr())
                            call.setName("modporterSuperHurt")
                        }
                        calls++
                        continue
                    }
                    add(unit) { call.setName("hurtOrSimulate") }
                    calls++
                } else if (call.nameAsString == "doHurtTarget" && call.arguments.size == 1) {
                    val method = Neo2612Resolution.method(call, types)
                    if (parameters(method) != listOf(ENTITY) || !isA(method.declaringType(), LIVING_ENTITY)) continue
                    if (method.declaringType().qualifiedName !in attackOwners) {
                        val scope = call.scope.orElse(null)
                        val arg = call.getArgument(0)
                        val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                        when {
                            scope is SuperExpr && scope.typeName.isEmpty && pureSideFreeExpr(arg) -> {
                                if (stmt != null) {
                                    add(unit) {
                                        check(stmt.replace(parseJava17Stmt(
                                            "if (this.level() instanceof $SERVER_LEVEL modporterSl) { super.doHurtTarget(modporterSl, $arg); }")))
                                    }
                                } else {
                                    add(unit) {
                                        check(call.replace(parseJava17Expr(
                                            "(this.level() instanceof $SERVER_LEVEL modporterSl && super.doHurtTarget(modporterSl, $arg))")))
                                    }
                                }
                            }
                            scope is SuperExpr && scope.typeName.isEmpty && stmt != null -> {
                                val targetName = freshVarName(call, "modporterTarget", listOf(arg.toString()))
                                val slName = freshVarName(call, "modporterSl", listOf(arg.toString(), targetName))
                                add(unit) {
                                    check(stmt.replace(parseJava17Stmt(
                                        "{ $ENTITY $targetName = $arg; if (this.level() instanceof $SERVER_LEVEL $slName) { super.doHurtTarget($slName, $targetName); } }")))
                                }
                            }
                            inGoalContext(call) && (scope == null || pureSideFreeExpr(scope)) && pureSideFreeExpr(arg) -> {
                                val receiver = if (scope == null) "this" else scope.toString()
                                add(unit) { call.arguments.addFirst(StaticJavaParser.parseExpression("($SERVER_LEVEL)$receiver.level()")) }
                            }
                            inGoalContext(call) && (scope == null || pureSideFreeExpr(scope)) && stmt != null -> {
                                val receiver = if (scope == null) "this" else scope.toString()
                                val targetName = freshVarName(call, "modporterTarget", listOf(receiver, arg.toString()))
                                add(unit) {
                                    check(stmt.replace(parseJava17Stmt(
                                        "{ $ENTITY $targetName = $arg; $receiver.doHurtTarget(($SERVER_LEVEL)$receiver.level(), $targetName); }")))
                                }
                            }
                            scope != null && scope !is ThisExpr && pureSideFreeExpr(scope) && pureSideFreeExpr(arg) &&
                                call.findAncestor(MethodDeclaration::class.java).orElse(null) in attackMethods -> {
                                if (stmt != null) {
                                    add(unit) {
                                        check(stmt.replace(parseJava17Stmt(
                                            "if ($scope.level() instanceof $SERVER_LEVEL modporterSl) { $scope.doHurtTarget(modporterSl, $arg); }")))
                                    }
                                } else {
                                    add(unit) {
                                        check(call.replace(parseJava17Expr(
                                            "($scope.level() instanceof $SERVER_LEVEL modporterSl && $scope.doHurtTarget(modporterSl, $arg))")))
                                    }
                                }
                            }
                            isStaticLivingDoHurtForwarder(call, method, scope, arg) -> {
                                val returnStmt = call.parentNode.orElse(null) as com.github.javaparser.ast.stmt.ReturnStmt
                                val slName = freshLocalName(call, scope, arg)
                                add(unit) {
                                    check(returnStmt.replace(parseJava17Stmt(
                                        "if ($scope.level() instanceof $SERVER_LEVEL $slName) { return $scope.doHurtTarget($slName, $arg); } else { $scope.setLastHurtMob($arg); return false; }")))
                                }
                                calls++
                            }
                            method.declaringType().qualifiedName == LIVING_ENTITY &&
                                scope != null && scope !is ThisExpr && scope !is SuperExpr &&
                                pureSideFreeExpr(scope) && pureSideFreeExpr(arg) && stmt != null -> {
                                val slName = freshLocalName(call, scope, arg)
                                val wrapped = stmt.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.BlockStmt
                                val body = "if ($scope.level() instanceof $SERVER_LEVEL $slName) { $scope.doHurtTarget($slName, $arg); } else { $scope.setLastHurtMob($arg); }"
                                add(unit) {
                                    check(stmt.replace(parseJava17Stmt(if (wrapped) "{ $body }" else body)))
                                }
                                calls++
                            }
                            (scope == null || scope is ThisExpr && scope.typeName.isEmpty) &&
                                arg is NameExpr && serverContext(call, mutableSetOf()) -> {
                                add(unit) { call.arguments.addFirst(StaticJavaParser.parseExpression("($SERVER_LEVEL)this.level()")) }
                            }
                            (scope == null || scope is ThisExpr && scope.typeName.isEmpty) && stmt != null -> {
                                val slName = freshVarName(call, "modporterSl", listOf(arg.toString()))
                                val wrapped = stmt.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.BlockStmt
                                if (pureSideFreeExpr(arg)) {
                                    val body = "if (this.level() instanceof $SERVER_LEVEL $slName) { this.doHurtTarget($slName, $arg); }"
                                    add(unit) {
                                        check(stmt.replace(parseJava17Stmt(if (wrapped) "{ $body }" else body)))
                                    }
                                } else {
                                    val targetName = freshVarName(call, "modporterTarget", listOf(arg.toString(), slName))
                                    add(unit) {
                                        check(stmt.replace(parseJava17Stmt(
                                            "{ $ENTITY $targetName = $arg; if (this.level() instanceof $SERVER_LEVEL $slName) { this.doHurtTarget($slName, $targetName); } }")))
                                    }
                                }
                                calls++
                            }
                            else -> {
                                require(false) {
                                    "A native mob attack call needs a proven ServerLevel or a source-compatible native body: $call"
                                }
                            }
                        }
                    }
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier == "hurt") {
                    val method = reference.resolve()
                    if (!hurt(method)) continue
                    require(!reference.scope.isSuperExpr) { "A super damage method reference needs captured server context: $reference" }
                    add(unit) { reference.setIdentifier("hurtOrSimulate") }
                    calls++
                } else if (reference.identifier == "doHurtTarget") {
                    val method = reference.resolve()
                    if (parameters(method) == listOf(ENTITY) && isA(method.declaringType(), LIVING_ENTITY)) require(method.declaringType().qualifiedName in attackOwners) {
                        "A native mob attack method reference needs captured server context: $reference"
                    }
                }
            }
        }
        require(calls == 0 || levelOverrides.isEmpty()) {
            "An Entity#level override needs its own split damage-dispatch proof: ${levelOverrides.first()}"
        }
    }

    /**
     * A public static forwarding wrapper `public static boolean f(LivingEntity a, Entity b) { return a.doHurtTarget(b); }`
     * preserves 1.21.1 LivingEntity#doHurtTarget semantics on both sides: ServerLevel dispatches to
     * `a.doHurtTarget(serverLevel, b)` (covering Mob and subclass overrides), while non-server levels
     * execute 1.21.1 LivingEntity#doHurtTarget's exact body (`a.setLastHurtMob(b); return false;`).
     */
    private fun isStaticLivingDoHurtForwarder(
        call: MethodCallExpr,
        method: ResolvedMethodDeclaration,
        scope: Expression?,
        arg: Expression
    ): Boolean {
        if (method.declaringType().qualifiedName != LIVING_ENTITY) return false
        if (scope !is NameExpr || arg !is NameExpr) return false
        val returnStmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ReturnStmt ?: return false
        if (returnStmt.expression.orElse(null) !== call) return false
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (!enclosing.isPublic || !enclosing.isStatic || enclosing.type.asString() != "boolean") return false
        if (enclosing.parameters.size != 2) return false
        val body = enclosing.body.orElse(null) ?: return false
        if (body.statements.size != 1 || body.statements[0] !== returnStmt) return false
        val recvParam = enclosing.getParameter(0)
        val targetParam = enclosing.getParameter(1)
        if (scope.nameAsString != recvParam.nameAsString || arg.nameAsString != targetParam.nameAsString) return false
        val resolvedEnclosing = runCatching { enclosing.resolve() }.getOrNull() ?: return false
        return parameters(resolvedEnclosing) == listOf(LIVING_ENTITY, ENTITY)
    }

    private fun freshLocalName(call: MethodCallExpr, scope: Expression, arg: Expression): String =
        freshVarName(call, "modporterSl", listOf(scope.toString(), arg.toString()), fallbackPrefix = "modporterServerLevel")

    private fun freshVarName(
        call: MethodCallExpr,
        base: String,
        extra: List<String>,
        fallbackPrefix: String = base
    ): String {
        val used = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            ?.findAll(SimpleName::class.java)?.map { it.identifier }?.toSet().orEmpty() + extra
        if (base !in used) return base
        var index = 1
        while ("$fallbackPrefix$index" in used) index++
        return "$fallbackPrefix$index"
    }

    /** Follow only private source helper callers; the source Entity.level() guard is the authority, not a tick name. */
    private fun serverContext(call: MethodCallExpr, visiting: MutableSet<String>): Boolean {
        if (call.scope.map { it !is ThisExpr || it.typeName.isPresent }.orElse(false)) return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== method }
                .filterIsInstance<IfStmt>().any { branch -> branch.thenStmt.isAncestorOf(call) && serverGuard(branch.condition) }) return true
        if (!method.isPrivate) return false
        val signature = method.resolve().qualifiedSignature
        if (!visiting.add(signature)) return false
        val references = units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.filter { it.identifier == method.nameAsString }
        if (references.any { it.resolve().qualifiedSignature == signature }) return false
        val callers = units.flatMap { it.findAll(MethodCallExpr::class.java) }
            .filter { it.nameAsString == method.nameAsString && it.arguments.size == method.parameters.size }
            .filter { Neo2612Resolution.method(it, types).qualifiedSignature == signature }
        val result = callers.isNotEmpty() && callers.all { serverContext(it, visiting.toMutableSet()) }
        visiting.remove(signature)
        return result
    }

    private fun serverGuard(expression: Expression): Boolean {
        if (expression is EnclosedExpr) return serverGuard(expression.inner)
        if (expression is BinaryExpr && expression.operator == BinaryExpr.Operator.AND)
            return serverGuard(expression.left) || serverGuard(expression.right)
        if (expression !is UnaryExpr || expression.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) return false
        val side = if (expression.expression is EnclosedExpr) expression.expression.asEnclosedExpr().inner else expression.expression
        val level = when (side) {
            is FieldAccessExpr -> if (side.nameAsString == "isClientSide" && side.resolve().isField &&
                side.resolve().asField().declaringType().qualifiedName == "net.minecraft.world.level.Level") side.scope else null
            is MethodCallExpr -> if (side.nameAsString == "isClientSide" && side.arguments.isEmpty() &&
                Neo2612Resolution.method(side, types).declaringType().qualifiedName == "net.minecraft.world.level.Level") side.scope.orElse(null) else null
            else -> null
        } as? MethodCallExpr ?: return false
        if (level.nameAsString != "level" || level.arguments.isNotEmpty() ||
            level.scope.map { it !is ThisExpr || it.typeName.isPresent }.orElse(false)) return false
        return Neo2612Resolution.method(level, types).declaringType().qualifiedName == ENTITY
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun notes(): List<ReportNote> = if (calls == 0 && bridges == 0) emptyList() else listOf(ReportNote("Entity damage dispatch",
        "$calls source boolean damage calls/references use the native hurtServer/hurtClient dispatcher; owned project defaults and " +
            "overrides retain their source client bodies. Native entity damage, blocking and invulnerability changes remain 26.1.2 platform behavior. " +
            "$bridges mob callbacks gain the ServerLevel entry point while retaining their original virtual Entity-only descriptor."))

    private companion object {
        const val ENTITY = "net.minecraft.world.entity.Entity"
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val GOAL = "net.minecraft.world.entity.ai.goal.Goal"
        const val DAMAGE = "net.minecraft.world.damagesource.DamageSource"
        const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
    }
}
