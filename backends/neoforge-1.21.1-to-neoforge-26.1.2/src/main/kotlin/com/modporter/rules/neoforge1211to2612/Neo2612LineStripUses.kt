package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Proves the source uses supported by the 1.21.1 line-strip replay adapter.
 *
 * The accepted root is a method-local VertexConsumer initialized directly by the selected
 * MultiBufferSource#getBuffer(RenderType#lineStrip()) call. The local may be unused. Every other reference must either
 * be the receiver of one complete addVertex(...).setColor(...).setNormal(...) expression statement, or be passed
 * directly to a same-compilation-unit static void helper whose corresponding VertexConsumer parameter obeys
 * the same rules. Strips require private helpers. Independent lines wrap the selected buffer only, so a shared
 * helper may also receive other buffers. Reassignment, aliases, escaping calls, deferred capture and extra elements are
 * refused before any source mutation.
 */
internal object Neo2612LineStripUses {
    private const val MULTI_BUFFER = "net.minecraft.client.renderer.MultiBufferSource"
    private const val RENDER_TYPE = "net.minecraft.client.renderer.RenderType"
    private const val VERTEX_CONSUMER = "com.mojang.blaze3d.vertex.VertexConsumer"

    private val forbiddenElements = setOf(
        "setUv", "setUv1", "setUv2", "setOverlay", "setLight", "setLineWidth", "uv", "overlayCoords", "uv2"
    )

    fun requireSupported(unit: CompilationUnit, buffer: MethodCallExpr, types: TypeSolver, segments: Boolean = false) {
        require(buffer.findCompilationUnit().orElse(null) === unit) {
            "Line-strip getBuffer call is not owned by the supplied compilation unit: $buffer"
        }
        val getBuffer = resolve(buffer, types, "line-strip getBuffer")
        val source = if (segments && getBuffer.declaringType().qualifiedName == "$MULTI_BUFFER.BufferSource")
            "$MULTI_BUFFER.BufferSource" else MULTI_BUFFER
        requireMethod(getBuffer, source, "getBuffer", 1, VERTEX_CONSUMER, buffer)

        val layer = buffer.getArgument(0)
        if (segments && layer is com.github.javaparser.ast.expr.FieldAccessExpr) {
            val field = layer.resolve().asField()
            require(field.isStatic && field.name == "LINES" && field.declaringType().qualifiedName == RENDER_TYPE &&
                field.type.describe().replace('$', '.') in setOf(RENDER_TYPE, "$RENDER_TYPE.CompositeRenderType")) {
                "Not the vanilla LINES field: $layer"
            }
        } else {
            val lineStrip = layer as? MethodCallExpr ?: refuse("Line-strip getBuffer argument is not a method call", buffer)
            val factory = if (segments) "lines" else "lineStrip"
            val resolvedLineStrip = resolve(lineStrip, types, "RenderType.$factory")
            requireMethod(resolvedLineStrip, RENDER_TYPE, factory, 0, RENDER_TYPE, lineStrip)
        }

        val variable = buffer.parentNode.orElse(null) as? VariableDeclarator
            ?: refuse("Line-strip getBuffer must directly initialize a method-local VertexConsumer", buffer)
        if (variable.initializer.orElse(null) !== buffer) {
            refuse("Line-strip getBuffer must be the complete local initializer", buffer)
        }
        if (variable.parentNode.orElse(null) !is VariableDeclarationExpr) {
            refuse("Line-strip getBuffer owner is not a method-local variable", variable)
        }
        val owner = variable.findAncestor(MethodDeclaration::class.java).orElse(null)
            ?: refuse("Line-strip local is not declared inside a method", variable)
        boundaryBetween(variable, owner)?.let { boundary ->
            refuse("Line-strip local may not be declared across a $boundary boundary", variable)
        }
        val localType = runCatching { variable.resolve().type.describe() }.getOrElse { failure ->
            refuse("Cannot resolve line-strip local `${variable.nameAsString}` type: ${failure.message}", variable)
        }
        if (localType != VERTEX_CONSUMER) {
            refuse("Line-strip local `${variable.nameAsString}` has type $localType, expected $VERTEX_CONSUMER", variable)
        }

        Proof(unit, types, segments).verify(variable, owner)
    }

    private class Proof(private val unit: CompilationUnit, private val types: TypeSolver, private val segments: Boolean) {
        private val complete = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        private val active = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())

        fun verify(declaration: Node, owner: MethodDeclaration) {
            if (declaration in complete) return
            if (!active.add(declaration)) {
                refuse("Recursive line-strip helper propagation is not supported for `${nameOf(declaration)}`", declaration)
            }
            try {
                for (use in references(declaration, owner)) verifyUse(use, owner)
                complete += declaration
            } finally {
                active.remove(declaration)
            }
        }

        private data class DeclarationIdentity(
            val file: Path,
            val range: Range,
            val kind: String,
            val name: String,
            val type: String,
            val owner: String,
            val ownerRange: Range
        )

        private fun references(declaration: Node, owner: MethodDeclaration): List<NameExpr> {
            val name = nameOf(declaration)
            val result = mutableListOf<NameExpr>()
            for (candidate in owner.findAll(NameExpr::class.java).filter { it.nameAsString == name }) {
                if (canonicalDeclaration(candidate) !== declaration) continue
                boundaryBetween(candidate, owner) { segments && isImmediate(it) }?.let { boundary ->
                    refuse("Line-strip `${nameOf(declaration)}` is captured across a $boundary boundary", candidate)
                }
                result += candidate
            }
            return result
        }

        /**
         * JavaParserTypeSolver parses source files independently, and a resolved local can expose the enclosing
         * VariableDeclarationExpr instead of its VariableDeclarator. Normalize that wrapper, then map the foreign
         * declaration to the one exact local/parameter in this rule's current AST. Textual name matching alone would
         * conflate same-named declarations in nested methods.
         */
        private fun canonicalDeclaration(reference: NameExpr): Node? {
            val resolved = runCatching { reference.resolve() }.getOrElse { failure ->
                refuse("Cannot resolve possible line-strip reference `$reference`: ${failure.message}", reference)
            }
            if (!resolved.isVariable && !resolved.isParameter) return null
            val raw = runCatching { resolved.toAst().orElse(null) }.getOrElse { failure ->
                refuse("Cannot locate source declaration for line-strip reference `$reference`: ${failure.message}", reference)
            } ?: refuse("Line-strip reference `$reference` has no source declaration", reference)
            val normalized = when (raw) {
                is VariableDeclarator -> raw
                is VariableDeclarationExpr -> {
                    val matches = raw.variables.filter { it.nameAsString == reference.nameAsString }
                    if (matches.size != 1) {
                        refuse(
                            "Line-strip reference `$reference` resolves to a declaration containing ${matches.size} named variables",
                            reference
                        )
                    }
                    matches.single()
                }
                is Parameter -> raw
                else -> refuse(
                    "Line-strip reference `$reference` resolves to unsupported ${raw.javaClass.simpleName}",
                    reference
                )
            }
            if (normalized.findCompilationUnit().orElse(null) === unit) return normalized

            val identity = declarationIdentity(normalized, reference)
            val matches = currentDeclarations(identity.name).filter { candidate ->
                declarationIdentity(candidate, reference) == identity
            }
            if (matches.size != 1) {
                refuse(
                    "Line-strip reference `$reference` does not map to exactly one current source declaration " +
                        "(found ${matches.size})",
                    reference
                )
            }
            return matches.single()
        }

        private fun currentDeclarations(name: String): List<Node> = buildList {
            addAll(unit.findAll(VariableDeclarator::class.java).filter {
                it.nameAsString == name && it.parentNode.orElse(null) is VariableDeclarationExpr
            })
            addAll(unit.findAll(Parameter::class.java).filter { it.nameAsString == name })
        }

        private fun declarationIdentity(declaration: Node, reference: NameExpr): DeclarationIdentity {
            val file = declaration.findCompilationUnit().flatMap { it.storage }
                .map { it.path.toAbsolutePath().normalize() }.orElse(null)
                ?: refuse("Line-strip declaration for `$reference` has no source file", declaration)
            val range = declaration.range.orElse(null)
                ?: refuse("Line-strip declaration for `$reference` has no source range", declaration)
            val owner = declaration.findAncestor(CallableDeclaration::class.java).orElse(null)
                ?: refuse("Line-strip declaration for `$reference` is not owned by a callable", declaration)
            val ownerRange = owner.range.orElse(null)
                ?: refuse("Line-strip declaration owner for `$reference` has no source range", owner)
            val kind: String
            val name: String
            val type: String
            when (declaration) {
                is VariableDeclarator -> {
                    kind = "local"
                    name = declaration.nameAsString
                    type = declaration.typeAsString
                }
                is Parameter -> {
                    kind = "parameter"
                    name = declaration.nameAsString
                    type = declaration.typeAsString + if (declaration.isVarArgs) "..." else ""
                }
                else -> refuse(
                    "Unsupported line-strip declaration node ${declaration.javaClass.simpleName}",
                    declaration
                )
            }
            return DeclarationIdentity(file, range, kind, name, type, owner.signature.asString(), ownerRange)
        }

        private fun verifyUse(use: NameExpr, owner: MethodDeclaration) {
            val parent = use.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === use) {
                refuse("Line-strip `${use.nameAsString}` is reassigned", parent)
            }

            if (parent is MethodCallExpr && parent.scope.orElse(null) === use) {
                if (parent.nameAsString in forbiddenElements) {
                    refuse("Line-strip `${use.nameAsString}` writes unsupported `${parent.nameAsString}` data", parent)
                }
                if (parent.nameAsString != "addVertex") {
                    refuse("Line-strip `${use.nameAsString}` calls unsupported `${parent.nameAsString}`; expected addVertex", parent)
                }
                verifyVertexChain(parent)
                return
            }

            if (parent is MethodCallExpr) {
                val argument = parent.arguments.indexOfFirst { it === use }
                if (argument >= 0) {
                    verifyHelperCall(parent, argument, owner)
                    return
                }
            }

            refuse("Line-strip `${use.nameAsString}` escapes its proven local/helper flow at `${parent ?: use}`", use)
        }

        private fun verifyVertexChain(addVertex: MethodCallExpr) {
            requireVertexMethod(addVertex, "addVertex")
            val setColor = nextCall(addVertex, "setColor")
            requireVertexMethod(setColor, "setColor")
            val setNormal = nextCall(setColor, "setNormal")
            requireVertexMethod(setNormal, "setNormal")
            if (setNormal.parentNode.orElse(null) !is ExpressionStmt) {
                refuse("Completed line-strip vertex chain must be a standalone expression statement", setNormal)
            }
        }

        private fun nextCall(scope: MethodCallExpr, expected: String): MethodCallExpr {
            val next = scope.parentNode.orElse(null) as? MethodCallExpr
                ?: refuse("Incomplete line-strip vertex chain after `${scope.nameAsString}`; expected $expected", scope)
            if (next.scope.orElse(null) !== scope) {
                refuse("Line-strip vertex chain loses receiver identity before $expected", next)
            }
            if (next.nameAsString in forbiddenElements) {
                refuse("Line-strip vertex chain writes unsupported `${next.nameAsString}` data", next)
            }
            if (next.nameAsString != expected) {
                refuse("Line-strip vertex chain calls `${next.nameAsString}` after `${scope.nameAsString}`; expected $expected", next)
            }
            return next
        }

        private fun requireVertexMethod(call: MethodCallExpr, expected: String) {
            val method = resolve(call, types, "line-strip $expected")
            if (method.declaringType().qualifiedName != VERTEX_CONSUMER || method.name != expected || method.isStatic ||
                method.returnType.describe() != VERTEX_CONSUMER) {
                refuse(
                    "Line-strip `$call` resolves to ${method.declaringType().qualifiedName}#${method.name} " +
                        "returning ${method.returnType.describe()}, expected $VERTEX_CONSUMER#$expected",
                    call
                )
            }
        }

        /** VoxelShape enumerates its edges inline. A project walker is only
         * equivalent if its Consumer parameter is used solely for direct calls. */
        private fun isImmediate(lambda: LambdaExpr): Boolean {
            val call = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
            val index = call.arguments.indexOfFirst { it === lambda }
            if (index < 0 || call.parentNode.orElse(null) !is ExpressionStmt) return false
            val target = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
            if (target.numberOfParams != call.arguments.size || target.hasVariadicParameter() || !target.returnType.isVoid) return false
            val parameterType = target.getParam(index).type
            if (!parameterType.isReferenceType) return false
            val parameter = parameterType.asReferenceType().qualifiedName
            if (target.declaringType().qualifiedName == "net.minecraft.world.phys.shapes.VoxelShape" &&
                target.name == "forAllEdges" && !target.isStatic && target.numberOfParams == 1) {
                return parameter.replace('$', '.') == "net.minecraft.world.phys.shapes.Shapes.DoubleLineConsumer"
            }
            if (!target.isStatic || parameter != "java.util.function.Consumer") return false
            val walker = sourceHelper(target, call)
            if (!walker.isPrivate || !walker.body.isPresent) return false
            val callback = walker.getParameter(index)
            val reads = walker.body.get().findAll(NameExpr::class.java).filter { it.nameAsString == callback.nameAsString }
            return reads.isNotEmpty() && reads.all { read ->
                val invocation = read.parentNode.orElse(null) as? MethodCallExpr
                invocation != null && invocation.scope.orElse(null) === read && invocation.nameAsString == "accept" &&
                    invocation.arguments.size == 1 && invocation.parentNode.orElse(null) is ExpressionStmt &&
                    boundaryBetween(read, walker) == null && canonicalDeclaration(read) === callback
            }
        }

        private fun verifyHelperCall(call: MethodCallExpr, argument: Int, owner: MethodDeclaration) {
            if (call.parentNode.orElse(null) !is ExpressionStmt) {
                refuse("Line-strip helper call must be a standalone expression statement", call)
            }
            val resolved = resolve(call, types, "line-strip helper `${call.nameAsString}`")
            if (segments &&
                resolved.declaringType().qualifiedName == "net.minecraft.client.renderer.LevelRenderer" &&
                resolved.name == "renderLineBox" &&
                resolved.isStatic &&
                resolved.returnType.describe() == "void" &&
                !resolved.hasVariadicParameter() &&
                resolved.numberOfParams in setOf(7, 12, 15) &&
                argument == 1 &&
                resolved.getParam(1).type.describe() == VERTEX_CONSUMER
            ) {
                return
            }
            val helper = sourceHelper(resolved, call)
            if ((!segments && !helper.isPrivate) || !helper.isStatic || !helper.body.isPresent ||
                resolved.returnType.describe() != "void" || helper.parameters.any { it.isVarArgs }) {
                val contract = if (segments) "static void" else "private static void"
                refuse("Line-strip helper `${helper.nameAsString}` must be $contract with a body and non-varargs", helper)
            }
            if (argument >= helper.parameters.size || argument >= resolved.numberOfParams) {
                refuse("Line-strip helper `${helper.nameAsString}` has no parameter for argument $argument", call)
            }
            val parameterType = resolved.getParam(argument).type.describe()
            if (parameterType != VERTEX_CONSUMER) {
                refuse(
                    "Line-strip helper `${helper.nameAsString}` parameter $argument has type $parameterType, expected $VERTEX_CONSUMER",
                    helper.getParameter(argument)
                )
            }
            verify(helper.getParameter(argument), helper)
        }

        private fun sourceHelper(resolved: ResolvedMethodDeclaration, call: MethodCallExpr): MethodDeclaration {
            val direct = resolved.toAst().orElse(null) as? MethodDeclaration
            if (direct?.findCompilationUnit()?.orElse(null) === unit) return direct
            val signature = resolved.qualifiedSignature
            val matches = unit.findAll(MethodDeclaration::class.java).filter { candidate ->
                runCatching { candidate.resolve().qualifiedSignature }.getOrNull() == signature
            }
            if (matches.size != 1) {
                refuse(
                    "Line-strip `$call` does not bind to exactly one helper in this compilation unit " +
                        "(resolved $signature, found ${matches.size})",
                    call
                )
            }
            return matches.single()
        }
    }

    private fun requireMethod(
        method: ResolvedMethodDeclaration,
        owner: String,
        name: String,
        parameters: Int,
        returns: String,
        source: MethodCallExpr
    ) {
        if (method.declaringType().qualifiedName != owner || method.name != name || method.numberOfParams != parameters ||
            method.returnType.describe() != returns) {
            refuse(
                "`$source` resolves to ${method.declaringType().qualifiedName}#${method.name}/${method.numberOfParams} " +
                    "returning ${method.returnType.describe()}, expected $owner#$name/$parameters returning $returns",
                source
            )
        }
    }

    private fun resolve(call: MethodCallExpr, types: TypeSolver, label: String): ResolvedMethodDeclaration =
        runCatching { Neo2612Resolution.method(call, types) }.getOrElse { failure ->
            refuse("Cannot resolve $label `$call`: ${failure.message}", call)
        }

    private fun boundaryBetween(node: Node, owner: MethodDeclaration, inlineCall: (LambdaExpr) -> Boolean = { false }): String? {
        var current = node.parentNode.orElse(null)
        while (current != null && current !== owner) {
            when (current) {
                is LambdaExpr -> if (!inlineCall(current)) return "lambda"
                is ObjectCreationExpr -> if (current.anonymousClassBody.isPresent) return "anonymous-class"
                is TypeDeclaration<*> -> return "nested-type"
                is MethodDeclaration -> return "nested-method"
            }
            current = current.parentNode.orElse(null)
        }
        return if (current === owner) null else "out-of-owner"
    }

    private fun nameOf(declaration: Node): String = when (declaration) {
        is VariableDeclarator -> declaration.nameAsString
        is Parameter -> declaration.nameAsString
        else -> refuse("Unsupported line-strip declaration node ${declaration.javaClass.simpleName}", declaration)
    }

    private fun refuse(message: String, at: Node): Nothing {
        val location = at.range.map { " at ${it.begin.line}:${it.begin.column}" }.orElse("")
        throw IllegalArgumentException(message + location)
    }
}
