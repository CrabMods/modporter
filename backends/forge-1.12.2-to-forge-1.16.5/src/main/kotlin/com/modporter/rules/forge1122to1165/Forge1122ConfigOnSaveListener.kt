package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import com.github.javaparser.symbolsolver.javassistmodel.JavassistMethodDeclaration
import com.github.javaparser.resolution.TypeSolver

/** Proves the exact original owner-gated On save subscriber, not arbitrary callbacks or Post. */
internal object Forge1122ConfigOnSaveListener {
    private const val CONFIG = "net.minecraftforge.common.config.Configuration"
    private const val ON = "net.minecraftforge.fml.client.event.ConfigChangedEvent.OnConfigChangedEvent"
    private const val EVENT = "net.minecraftforge.fml.client.event.ConfigChangedEvent"
    private const val SUBSCRIBE = "net.minecraftforge.fml.common.eventhandler.SubscribeEvent"

    data class Evidence(val file: String, val sha256: String)
    fun observe(source: Path, solver: TypeSolver, listenerType: String): Evidence? {
        if (!listenerType.matches(Regex("[A-Za-z_$][A-Za-z_0-9$]*(\\.[A-Za-z_$][A-Za-z_0-9$]*)*"))) return null
        val relative = listenerType.replace('.', '/') + ".java"
        val file = source.resolve(relative)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || file.toRealPath() != file) return null
        val before = Files.readAllBytes(file)
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            .setSymbolResolver(JavaSymbolSolver(solver)))
        val parsed = parser.parse(before.decodeToString(throwOnInvalidSequence=true))
        if (!parsed.isSuccessful) return null
        val clazz = parsed.result.orElse(null)?.types?.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (clazz.resolve().qualifiedName != listenerType || !signature(clazz, listenerType) ||
            !Files.readAllBytes(file).contentEquals(before)) return null
        return Evidence(relative, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(before)))
    }

    private fun signature(clazz: ClassOrInterfaceDeclaration, listenerType: String): Boolean {
        if (clazz.isInterface || clazz.extendedTypes.isNotEmpty() || clazz.implementedTypes.isNotEmpty() ||
            clazz.annotations.isNotEmpty() || clazz.members.size != 4 || clazz.fields.size != 2) return false
        val owner = field(clazz, "java.lang.String") ?: return false
        val config = field(clazz, CONFIG) ?: return false
        val ctor = clazz.constructors.singleOrNull() ?: return false
        if (!ctor.isPublic || ctor.annotations.isNotEmpty() || ctor.parameters.size != 2) return false
        val (ownerParam, configParam) = ctor.parameters
        if (ownerParam.type.resolve().describe() != "java.lang.String" ||
            configParam.type.resolve().describe() != CONFIG || ctor.body.statements.size != 2) return false
        val pairs = listOf(owner to ownerParam, config to configParam)
        if (!pairs.all { (left, right) -> ctor.body.statements.count { assignment(it, listenerType, left, right) } == 1 }) return false
        val method = clazz.methods.singleOrNull() ?: return false
        if (!method.isPublic || method.isStatic || method.isSynchronized || !method.type.isVoidType ||
            method.annotations.singleOrNull()?.let { !it.isMarkerAnnotationExpr || it.resolve().qualifiedName != SUBSCRIBE } != false ||
            method.parameters.size != 1) return false
        val event = method.parameters.single()
        if (event.type.resolve().describe() != ON) return false
        val condition = method.body.orElse(null)?.statements?.singleOrNull()?.takeIf { it.isIfStmt }?.asIfStmt() ?: return false
        if (condition.elseStmt.isPresent) return false
        val equality = condition.condition.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        if (!matches(equality, "java.lang.String", "equals", listOf("java.lang.Object"), "boolean", false) ||
            !sameField(equality.scope.orElse(null), listenerType, owner)) return false
        val id = equality.arguments.singleOrNull()?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        if (!matches(id, EVENT, "getModID", emptyList(), "java.lang.String", true) ||
            !sameParameter(id.scope.orElse(null), event)) return false
        val then = condition.thenStmt.let { if (it.isBlockStmt) it.asBlockStmt().statements.singleOrNull() else it }
        val save = then?.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
            ?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        return sameField(save.scope.orElse(null), listenerType, config) &&
            matches(save, CONFIG, "save", emptyList(), "void", true)
    }

    private fun field(clazz: ClassOrInterfaceDeclaration, type: String) = clazz.fields
        .singleOrNull {
            it.isPrivate && it.isFinal && !it.isStatic && it.annotations.isEmpty() &&
                it.variables.singleOrNull()?.type?.resolve()?.describe() == type &&
                it.variables.single().initializer.isEmpty
        }

    private fun assignment(s: Statement, type: String, field: FieldDeclaration, p: Parameter): Boolean {
        val a = s.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
            ?.takeIf { it.isAssignExpr }?.asAssignExpr() ?: return false
        return a.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN &&
            sameField(a.target, type, field) && sameParameter(a.value,p)
    }

    private fun value(e: Expression?): ResolvedValueDeclaration? = when {
        e == null -> null
        e.isNameExpr -> e.asNameExpr().resolve()
        e.isFieldAccessExpr && e.asFieldAccessExpr().scope.isThisExpr -> e.asFieldAccessExpr().resolve()
        else -> null
    }

    private fun sameField(e: Expression?, type: String, field: FieldDeclaration): Boolean {
        val resolved = value(e)?.takeIf { it.isField }?.asField() ?: return false
        return resolved.name == field.variables.single().nameAsString && resolved.declaringType().qualifiedName == type
    }
    private fun sameParameter(e: Expression?, p: Parameter): Boolean =
        value(e)?.let { it.isParameter && it.name == p.nameAsString && it.toAst().orElse(null)?.range == p.range } == true

    private fun matches(c: MethodCallExpr, type: String, name: String, params: List<String>, result: String, native: Boolean): Boolean {
        if (c.nameAsString != name || c.arguments.size != params.size) return false
        val m = c.resolve()
        return (!native || m is JavassistMethodDeclaration) && m.declaringType().qualifiedName == type &&
            m.returnType.describe() == result && (0 until m.numberOfParams).map { m.getParam(it).type.describe() } == params
    }
}
