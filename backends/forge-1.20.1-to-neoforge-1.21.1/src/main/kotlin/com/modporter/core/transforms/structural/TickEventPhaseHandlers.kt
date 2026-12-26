package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.BodyDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

private data class NativeTickEventFamily(val canonical: String)

private val nativeTickEventFamilies = listOf(
    NativeTickEventFamily("net.neoforged.neoforge.client.event.ClientTickEvent"),
    NativeTickEventFamily("net.neoforged.neoforge.event.tick.ServerTickEvent"),
    NativeTickEventFamily("net.neoforged.neoforge.event.tick.LevelTickEvent"),
    NativeTickEventFamily("net.neoforged.neoforge.event.tick.PlayerTickEvent")
)

/**
 * Split a legacy phase-filtered subscription only when the source proves either one selected
 * native phase or the closed two-phase dispatch shape used by legacy client tick handlers.
 */
internal fun StructuralRefactorPass.migrateUnsplitTickEventHandlers(source: String): String {
    if (!source.contains(".phase")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    LexicalPreservingPrinter.setup(unit)
    var changed = false
    for (method in unit.findAll(MethodDeclaration::class.java).toList()) {
        val split = splitMixedTickEventHandler(method, typing, source, this)
        if (split != null) {
            // Clones retain LexicalPreservingPrinter's old NodeText. Reparse completed ASTs
            // before insertion so printing cannot resurrect the original Post body/type.
            val pre = parser.parseBodyDeclaration<MethodDeclaration>(split.first.toString())
                .result.orElse(null) ?: continue
            val post = parser.parseBodyDeclaration<MethodDeclaration>(split.second.toString())
                .result.orElse(null) ?: continue
            val owner = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: continue
            val index = owner.members.indexOf(method)
            if (index < 0) continue
            owner.members[index] = pre as BodyDeclaration<*>
            owner.members.add(index + 1, post as BodyDeclaration<*>)
            changed = true
            continue
        }

        if (retargetSingleStartPhasePostHandler(method, typing, source, this)) {
            changed = true
            continue
        }

        val parameter = method.parameters.singleOrNull() ?: continue
        if (!method.type.isVoidType) continue
        val event = nativeTickEventFamilies.singleOrNull {
            typing.isTypeName(parameter.typeAsString, it.canonical) ||
                typing.isTypeName(parameter.typeAsString, "${it.canonical}.Post")
        } ?: continue
        val body = method.body.orElse(null) ?: continue
        val selected = rewriteTickPhaseBody(body, parameter.nameAsString, source, this) ?: continue
        if (!parameter.typeAsString.endsWith(".$selected")) {
            parameter.setType("${event.canonical}.$selected")
        }
        changed = true
    }
    for (lambda in unit.findAll(LambdaExpr::class.java).toList()) {
        val parameter = lambda.parameters.singleOrNull() ?: continue
        if (parameter.type.isUnknownType) continue
        val event = nativeTickEventFamilies.singleOrNull {
            typing.isTypeName(parameter.typeAsString, it.canonical) ||
                typing.isTypeName(parameter.typeAsString, "${it.canonical}.Post")
        } ?: continue
        val body = lambda.body as? BlockStmt ?: continue
        val selected = rewriteTickPhaseBody(body, parameter.nameAsString, source, this) ?: continue
        if (!parameter.typeAsString.endsWith(".$selected")) {
            parameter.setType("${event.canonical}.$selected")
        }
        changed = true
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

private fun rewriteTickPhaseBody(
    body: BlockStmt,
    paramName: String,
    source: String,
    pass: StructuralRefactorPass
): String? {
    val phaseUses = body.findAll(FieldAccessExpr::class.java).filter {
        it.nameAsString == "phase" && it.scope.toString() == paramName
    }
    if (phaseUses.size != 1) return null
    val phaseUse = phaseUses.single()
    val guard = body.statements.firstOrNull() as? IfStmt ?: return null
    if (guard.elseStmt.isPresent) return null

    // Case 1 & 2: early-return guard `if (e.phase != P) return;` or `if (e.phase != P || rest) return;`
    val returned = when (val then = guard.thenStmt) {
        is ReturnStmt -> then
        is BlockStmt -> then.statements.singleOrNull() as? ReturnStmt
        else -> null
    }
    if (returned != null && returned.expression.isEmpty) {
        extractPhaseGuardCondition(guard.condition, phaseUse, BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS, BinaryExpr.Operator.OR, source, pass)
            ?.let { (selected, remaining) ->
                if (remaining == null) guard.remove() else guard.setCondition(remaining.clone())
                return selected
            }
        return null
    }

    // Case 3 & 4: sole wrapping `if (e.phase == P) { ... }` or `if (e.phase == P && rest) { ... }`
    if (body.statements.size == 1) {
        val (selected, remaining) = extractPhaseGuardCondition(
            guard.condition,
            phaseUse,
            BinaryExpr.Operator.NOT_EQUALS,
            BinaryExpr.Operator.EQUALS,
            BinaryExpr.Operator.AND,
            source,
            pass
        ) ?: return null
        if (remaining != null) {
            guard.setCondition(remaining.clone())
            return selected
        }
        val unwrapped = when (val then = guard.thenStmt) {
            is BlockStmt -> then.statements.map { it.clone() }
            else -> listOf(then.clone())
        }
        body.statements.clear()
        unwrapped.forEach { body.addStatement(it) }
        return selected
    }
    return null
}

private fun extractPhaseGuardCondition(
    condition: Expression,
    phaseUse: FieldAccessExpr,
    startMeansPostOp: BinaryExpr.Operator,
    startMeansPreOp: BinaryExpr.Operator,
    compoundOp: BinaryExpr.Operator,
    source: String,
    pass: StructuralRefactorPass
): Pair<String, Expression?>? {
    val expr = condition as? BinaryExpr ?: return null
    val sides = listOf(expr.left, expr.right)
    if (sides.any { it === phaseUse }) {
        val token = sides.single { it !== phaseUse }.toString()
        val provenPhase = legacyPhaseToken(token, source, pass, hasProvenTickEventParam = true) ?: return null
        val selected = when (expr.operator) {
            startMeansPostOp -> if (provenPhase == "START") "Post" else "Pre"
            startMeansPreOp -> if (provenPhase == "START") "Pre" else "Post"
            else -> return null
        }
        return selected to null
    }
    if (expr.operator == compoundOp) {
        extractPhaseGuardCondition(expr.left, phaseUse, startMeansPostOp, startMeansPreOp, compoundOp, source, pass)
            ?.let { (selected, rem) ->
                return selected to (if (rem == null) expr.right else BinaryExpr(rem.clone(), expr.right.clone(), compoundOp))
            }
        extractPhaseGuardCondition(expr.right, phaseUse, startMeansPostOp, startMeansPreOp, compoundOp, source, pass)
            ?.let { (selected, rem) ->
                return selected to (if (rem == null) expr.left else BinaryExpr(expr.left.clone(), rem.clone(), compoundOp))
            }
    }
    return null
}

private fun splitMixedTickEventHandler(
    method: MethodDeclaration,
    typing: SourceValueTypes,
    source: String,
    pass: StructuralRefactorPass
): Pair<MethodDeclaration, MethodDeclaration>? {
    val parameter = method.parameters.singleOrNull() ?: return null
    if (!method.type.isVoidType) return null
    val family = nativeTickEventFamilies.singleOrNull {
        typing.isTypeName(parameter.typeAsString, "${it.canonical}.Post")
    } ?: return null
    if (method.annotations.none {
            typing.isTypeName(it.nameAsString, "net.neoforged.bus.api.SubscribeEvent")
        }) {
        return null
    }

    val body = method.body.orElse(null) ?: return null
    val phaseUses = body.findAll(FieldAccessExpr::class.java).filter {
        it.nameAsString == "phase" && it.scope.toString() == parameter.nameAsString
    }
    val phaseUse = phaseUses.singleOrNull() ?: return null
    val phaseDispatch = phaseUse.findAncestor(IfStmt::class.java).orElse(null) ?: return null
    if (phaseDispatch.parentNode.orElse(null) !== body || phaseDispatch.elseStmt.isPresent) return null
    val comparison = phaseDispatch.condition as? BinaryExpr ?: return null
    if (comparison.operator != BinaryExpr.Operator.EQUALS) return null
    val phaseField = listOf(comparison.left, comparison.right).filterIsInstance<FieldAccessExpr>()
        .singleOrNull { it === phaseUse } ?: return null
    val phaseToken = listOf(comparison.left, comparison.right).single { it !== phaseField }.toString()
    val selectedPhase = legacyPhaseToken(phaseToken, source, pass) ?: return null

    val allowedSharedGetters = when (family.canonical) {
        "net.neoforged.neoforge.event.tick.ServerTickEvent" -> setOf("getServer", "hasTime")
        "net.neoforged.neoforge.event.tick.LevelTickEvent" -> setOf("getLevel", "hasTime")
        "net.neoforged.neoforge.event.tick.PlayerTickEvent" -> setOf("getEntity")
        else -> emptySet()
    }
    val eventNames = body.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }
    val allEventUsesSafe = eventNames.all { nameExpr ->
        val parent = nameExpr.parentNode.orElse(null)
        parent === phaseUse ||
            (parent is MethodCallExpr &&
                parent.scope.orElse(null) === nameExpr &&
                parent.arguments.isEmpty() &&
                parent.nameAsString in allowedSharedGetters)
    }
    if (!allEventUsesSafe) return null

    val branch = phaseDispatch.thenStmt as? BlockStmt ?: return null
    if (branch.statements.size < 2 || !definitelyExitsTickPhase(branch)) return null
    val dispatchIndex = body.statements.indexOf(phaseDispatch)
    if (dispatchIndex < 0 || dispatchIndex == body.statements.lastIndex) return null

    val owner = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: return null
    val collides = owner.methods.filter { it !== method && it.nameAsString == method.nameAsString }.any { existing ->
        val existingParameter = existing.parameters.singleOrNull() ?: return@any false
        typing.isTypeName(existingParameter.typeAsString, "${family.canonical}.Pre") ||
            typing.isTypeName(existingParameter.typeAsString, "${family.canonical}.Post")
    }
    if (collides) return null

    val prefix = body.statements.take(dispatchIndex)
    val tail = body.statements.drop(dispatchIndex + 1)
    val phaseMethod = method.clone()
    phaseMethod.parameters[0].setType("${family.canonical}.${if (selectedPhase == "START") "Pre" else "Post"}")
    phaseMethod.setBody(BlockStmt().also { target ->
        prefix.forEach { target.addStatement(it.clone()) }
        branch.statements.forEach { target.addStatement(it.clone()) }
    })
    val otherMethod = method.clone()
    otherMethod.parameters[0].setType("${family.canonical}.${if (selectedPhase == "START") "Post" else "Pre"}")
    otherMethod.setBody(BlockStmt().also { target ->
        prefix.forEach { target.addStatement(it.clone()) }
        tail.forEach { target.addStatement(it.clone()) }
    })
    return if (selectedPhase == "START") phaseMethod to otherMethod else otherMethod to phaseMethod
}

private fun retargetSingleStartPhasePostHandler(
    method: MethodDeclaration,
    typing: SourceValueTypes,
    source: String,
    pass: StructuralRefactorPass
): Boolean {
    val parameter = method.parameters.singleOrNull() ?: return false
    if (!method.type.isVoidType) return false
    val family = nativeTickEventFamilies.singleOrNull {
        typing.isTypeName(parameter.typeAsString, "${it.canonical}.Post")
    } ?: return false
    if (method.annotations.none {
            typing.isTypeName(it.nameAsString, "net.neoforged.bus.api.SubscribeEvent")
        }) {
        return false
    }
    val body = method.body.orElse(null) ?: return false
    val phaseUses = body.findAll(FieldAccessExpr::class.java).filter {
        it.nameAsString == "phase" && it.scope.toString() == parameter.nameAsString
    }
    val phaseUse = phaseUses.singleOrNull() ?: return false
    val comparison = phaseUse.parentNode.orElse(null) as? BinaryExpr ?: return false
    if (comparison.operator != BinaryExpr.Operator.EQUALS) return false
    val phaseToken = listOf(comparison.left, comparison.right).single { it !== phaseUse }.toString()
    if (legacyPhaseToken(phaseToken, source, pass) != "START") return false

    val ifStmt = comparison.findAncestor(IfStmt::class.java).orElse(null) ?: return false
    if (ifStmt.parentNode.orElse(null) !== body) return false
    val isDirectCond = ifStmt.condition === comparison
    val isAndCond = ifStmt.condition is BinaryExpr &&
        (ifStmt.condition as BinaryExpr).operator == BinaryExpr.Operator.AND &&
        ((ifStmt.condition as BinaryExpr).left === comparison || (ifStmt.condition as BinaryExpr).right === comparison)
    if (!isDirectCond && !isAndCond) return false
    if (isDirectCond && definitelyExitsTickPhase(ifStmt.thenStmt)) return false
    val elseStmt = ifStmt.elseStmt.orElse(null)
    if (elseStmt != null) {
        if (!isDirectCond) return false
        val elseIsVoidReturn = when (elseStmt) {
            is ReturnStmt -> !elseStmt.expression.isPresent
            is BlockStmt -> (elseStmt.statements.singleOrNull() as? ReturnStmt)?.expression?.isPresent == false
            else -> false
        }
        if (!elseIsVoidReturn) return false
    } else if (body.statements.lastOrNull() !== ifStmt) {
        // Trailing statements after an un-elsed START block run on both phases; do not drop END execution.
        return false
    }

    val owner = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: return false
    val collides = owner.methods.filter { it !== method && it.nameAsString == method.nameAsString }.any { existing ->
        val existingParameter = existing.parameters.singleOrNull() ?: return@any false
        typing.isTypeName(existingParameter.typeAsString, "${family.canonical}.Pre")
    }
    if (collides) return false

    val rewrittenType = if (parameter.typeAsString.endsWith(".Post")) {
        parameter.typeAsString.removeSuffix(".Post") + ".Pre"
    } else {
        "${family.canonical}.Pre"
    }
    parameter.setType(rewrittenType)
    return true
}

private fun legacyPhaseToken(
    token: String,
    source: String,
    pass: StructuralRefactorPass,
    hasProvenTickEventParam: Boolean = false
): String? {
    when (token) {
        "net.minecraftforge.event.TickEvent.Phase.START",
        "net.neoforged.neoforge.event.TickEvent.Phase.START" -> return "START"
        "net.minecraftforge.event.TickEvent.Phase.END",
        "net.neoforged.neoforge.event.TickEvent.Phase.END" -> return "END"
    }
    val executableSource = with(pass) { maskJavaCommentsAndLiterals(source) }
    if (token == "TickEvent.Phase.START" || token == "TickEvent.Phase.END") {
        if (hasProvenTickEventParam) return token.substringAfterLast('.')
        val importsLegacyTickEvent = Regex(
            """(?m)^\s*import\s+net\.(?:minecraftforge|neoforged\.neoforge)\.event\.(?:tick\.)?TickEvent\s*;"""
        ).containsMatchIn(executableSource)
        val tickEventUnbound =
            !Regex("""(?m)^\s*import\s+(?:static\s+)?[\w.]*\bTickEvent(?:\.[\w*]+)*\s*;""")
                .containsMatchIn(executableSource) &&
                !Regex("""\b(?:class|interface|enum|record)\s+TickEvent\b""")
                    .containsMatchIn(executableSource)
        return token.substringAfterLast('.').takeIf { importsLegacyTickEvent || tickEventUnbound }
    }
    if (token != "Phase.START" && token != "Phase.END") return null
    val importsLegacyPhase = Regex(
        """(?m)^\s*import\s+net\.(?:minecraftforge|neoforged\.neoforge)\.event\.(?:tick\.)?TickEvent\.Phase\s*;"""
    ).containsMatchIn(executableSource)
    return token.substringAfterLast('.').takeIf { importsLegacyPhase }
}

private fun definitelyExitsTickPhase(statement: Statement): Boolean = when (statement) {
    is ReturnStmt, is ThrowStmt -> true
    is BlockStmt -> statement.statements.lastOrNull()?.let(::definitelyExitsTickPhase) == true
    else -> false
}
