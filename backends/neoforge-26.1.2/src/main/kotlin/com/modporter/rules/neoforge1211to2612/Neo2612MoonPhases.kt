package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedClassDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * 1.21.1 LevelTimeAccess#getMoonPhase evaluates dimensionType(), then dayTime(), then invokes the type's
 * moonPhase(long). Vanilla uses signed Java division, independent of fixedTime. Project DimensionType hooks
 * are admitted only through the existing legacy-clock proof, whose multiplier supplies the old int period.
 */
internal class Neo2612MoonPhases(private val units: List<CompilationUnit>) {
    private var checked = false

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, levels: Neo2612LevelInternals,
             actions: MutableList<Pair<Node, () -> Unit>>, helper: () -> String, use: () -> Unit,
             note: (Node, String, String) -> Unit) {
        if (!types.tryToSolveType(TIME_ACCESS).isSolved) return
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != "getMoonPhase") continue
            val resolution = runCatching { reference.resolve() }
            if (resolution.isFailure) {
                val scope = runCatching { Neo2612Resolution.referenceScope(reference.scope, types) }.getOrNull()
                require(scope?.isReferenceType != true || scope.asReferenceType().typeDeclaration.orElse(null)?.let(::timeOwner) != true) {
                    "Cannot bind possible legacy moon phase method reference: $reference"
                }
                continue
            }
            val method = resolution.getOrThrow()
            require(method.numberOfParams != 0 || !timeOwner(method.declaringType())) {
                "Legacy moon phase method references need a creation-time receiver capture transport: $reference"
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getMoonPhase" || call.arguments.isNotEmpty()) continue
            val method = try { Neo2612Resolution.method(call, types) } catch (failure: Exception) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(TIME_ACCESS), types)) continue
                throw IllegalArgumentException("Cannot bind possible legacy moon phase query: $call", failure)
            }
            if (method.isStatic || method.numberOfParams != 0 || method.returnType.describe() != "int" || !timeOwner(method.declaringType())) continue
            require(method.declaringType().qualifiedName == TIME_ACCESS) {
                "A moon phase override needs its original virtual dispatch: $call"
            }
            val receiver = call.scope.orElse(null)
            require(receiver != null && receiver !is SuperExpr) { "Implicit or super moon phase dispatch needs an explicit transport: $call" }
            require(levelReceiver(receiver, types)) {
                "A non-Level LevelTimeAccess receiver needs its own day-time transport: $call"
            }
            if (!checked) {
                validateSourceDefaults()
                require(levels.levelDataProof() == null) { "Moon phase day-time storage is not proven: ${levels.levelDataProof()}" }
                levels.legacyClock.requireMoonDispatch(project)
                checked = true
            }
            require(!com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                "Moon phase helper package is shadowed by a source value named com: $call"
            }
            use()
            note(call, "1.21.1 moon phase", "uses LegacyServerApis.getMoonPhase: the original receiver is evaluated once; dimensionType is captured " +
                "before the existing legacy day-time dispatch, and its null check precedes the moon formula. The formula keeps Java's truncating " +
                "division and positive modulo, ignores fixedTime, and uses the source-proved legacy clock multiplier when present. Native ServerLevel " +
                "and ClientLevel receivers are supported; other runtime subclasses, source overrides and method references require explicit transports. " +
                "The day-time provider retains its already documented 26.1.2 clock-phase boundaries; this is not a target MoonPhase enum substitution.")
            actions += call to {
                call.setScope(StaticJavaParser.parseExpression(helper()))
                call.arguments.addFirst(receiver)
            }
        }
    }

    private fun levelReceiver(receiver: Expression, types: TypeSolver): Boolean {
        fun level(type: com.github.javaparser.resolution.types.ResolvedType?): Boolean = runCatching {
            val erased = type?.erasure() ?: return@runCatching false
            if (!erased.isReferenceType) return@runCatching false
            var declaration = erased.asReferenceType().typeDeclaration.orElse(null)
            val seen = mutableSetOf<String>()
            while (declaration != null && seen.add(declaration.qualifiedName)) {
                if (declaration.qualifiedName == LEVEL) return@runCatching true
                declaration = (declaration as? ResolvedClassDeclaration)?.superClass?.orElse(null)?.typeDeclaration?.orElse(null)
            }
            false
        }.getOrDefault(false)
        if (level(runCatching { Neo2612Resolution.type(receiver, types) }.getOrNull())) return true
        val name = receiver as? NameExpr ?: return false
        var node = name.parentNode.orElse(null)
        while (node != null) {
            if (node is LambdaExpr) {
                val index = node.parameters.indexOfFirst { it.nameAsString == name.nameAsString }
                if (index >= 0) {
                    val parameter = node.getParameter(index)
                    val type = if (parameter.type.isUnknownType) Neo2612Resolution.lambdaParameterErasure(node, index, types)
                        else runCatching { parameter.type.resolve() }.getOrNull()
                    return level(type)
                }
            }
            // An inner class/method can shadow a captured lambda parameter. A same-name lexical search cannot prove it.
            if (node is MethodDeclaration || node is com.github.javaparser.ast.body.TypeDeclaration<*> ||
                node is ObjectCreationExpr && node.anonymousClassBody.isPresent) return false
            node = node.parentNode.orElse(null)
        }
        return false
    }

    private fun validateSourceDefaults() {
        val shadows = setOf(TIME_ACCESS, "net.minecraft.world.level.LevelAccessor", LEVEL, SERVER_LEVEL,
            "net.minecraft.client.multiplayer.ClientLevel", DIMENSION_TYPE)
        require(units.none { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).any { it.fullyQualifiedName.orElse("") in shadows } }) {
            "A source shadow of a native moon/day-time type needs an explicit transport"
        }
        for (method in units.flatMap { it.findAll(MethodDeclaration::class.java) }) {
            if (method.nameAsString !in DEFAULT_HOOKS || method.parameters.isNotEmpty() || method.isStatic || method.isPrivate) continue
            // An abstract shadow only names a native method; it does not replace its implementation.
            if (method.body.isEmpty && method.getAnnotationByName("Shadow").isPresent) continue
            val owner = method.resolve().declaringType()
            require(!timeOwner(owner)) {
                "Source ${method.nameAsString} override changes the legacy moon/default day-time dispatch: ${method.declarationAsString}"
            }
        }
    }

    private fun timeOwner(type: ResolvedReferenceTypeDeclaration): Boolean = inherits(type, TIME_ACCESS)
    private fun inherits(type: ResolvedReferenceTypeDeclaration, name: String): Boolean =
        type.qualifiedName == name || type.allAncestors.any { it.qualifiedName == name }

    companion object {
        private const val TIME_ACCESS = "net.minecraft.world.level.LevelTimeAccess"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private const val DIMENSION_TYPE = "net.minecraft.world.level.dimension.DimensionType"
        private val DEFAULT_HOOKS = setOf("getMoonPhase", "dayTime", "dimensionType", "getLevelData")
        val names = listOf(TIME_ACCESS, "getMoonPhase")
    }
}
