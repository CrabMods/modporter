package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Keep a typed pose transform family together. Mapping Axis to Vector3f loses
 * both the source trigonometry and the multiplication order of adjacent calls.
 * No arbitrary quaternion, raw matrix, substituted stack or axis alias. */
internal object Forge1192PoseAxes : Pass {
    override val name = "Forge 1.19.2 cardinal pose transforms"
    override val order = 52
    private const val ID = "forge1192-cardinal-pose"
    override val registeredRuleIds = setOf(ID)
    private const val AXIS = "com.mojang.math.Axis"
    private const val POSE = "com.mojang.blaze3d.vertex.PoseStack"
    private const val ITEM = "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer"
    private const val ENTITY = "net.minecraft.client.renderer.entity.EntityRenderer"
    private const val BUFFER = "net.minecraft.client.renderer.MultiBufferSource"
    private const val MODEL = "net.minecraft.client.model.EntityModel"
    private val owners = setOf(AXIS, POSE, ITEM, ENTITY, BUFFER, MODEL, "net.minecraft.world.item.ItemStack",
        "net.minecraft.world.item.ItemDisplayContext", "net.minecraft.client.renderer.block.model.ItemTransforms.TransformType",
        "net.minecraft.util.Mth", "java.lang.Math", "java.lang.Override", "java.nio.FloatBuffer")
    private val axes = setOf("XN", "XP", "YN", "YP", "ZN", "ZP")
    private val reserved = owners.mapTo(mutableSetOf()) { it.substringAfterLast('.') } + setOf("java", "net")
    private data class Edit(val start: Int, val change: Change)
    private data class Family(val entry: MethodDeclaration?, val helper: MethodDeclaration?)

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun family(owner: ClassOrInterfaceDeclaration, typed: List<MethodDeclaration>): Family {
        require(typed.isNotEmpty())
        for (m in typed) {
            require(m.type.isVoidType && m.body.isPresent && m.typeParameters.isEmpty())
            require(m.parameters.none { it.isVarArgs } && owner.getMethodsByName(m.nameAsString).size == 1)
        }
        if (owner.extendedTypes.isEmpty()) {
            require(owner.isFinal && typed.size == 1)
            val f = typed.single()
            require(f.isStatic && f.annotations.isEmpty() && f.parameters.all {
                it.type.toString() in setOf("PoseStack", "float", "double", "int", "float[]", "double[]", "int[]")
            })
            return Family(null, null)
        }
        val base = owner.extendedTypes.single()
        val entity = base.nameAsString == "EntityRenderer"
        require(entity || base.toString() == "BlockEntityWithoutLevelRenderer")
        val entry = owner.getMethodsByName(if (entity) "render" else "renderByItem").single()
        require(typed.any { it === entry } && entry.isPublic && !entry.isStatic)
        require(entry.annotations.singleOrNull()?.nameAsString == "Override")
        val signature = entry.parameters.map { it.type.toString() }
        if (entity) {
            val t = base.typeArguments.orElseThrow().single().toString()
            require(base.scope.isEmpty && t.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")))
            require(typed.size == 1 && signature == listOf(t, "float", "float", "PoseStack", "MultiBufferSource", "int"))
        } else {
            require(owner.isFinal || owner.constructors.isNotEmpty() && owner.constructors.all { it.isPrivate })
            val context = signature[1]
            require(context in setOf("ItemDisplayContext", "TransformType"))
            require(signature == listOf("ItemStack", context, "PoseStack", "MultiBufferSource", "int", "int"))
            require(typed.size <= 2)
        }
        val helper = typed.singleOrNull { it !== entry }
        if (helper != null) require(helper.isPrivate && helper.isStatic && helper.annotations.isEmpty())
        return Family(entry, helper)
    }

    // The source maps both (FFF) and (DDD); our adapter takes only (DDD).
    // A long can round twice through double, and an invocation can infer
    // Float or Double from its target. Check every position, even next to
    // an explicit double. These primitive expressions keep their own type;
    // int and float values widen exactly before the adapter narrows them.
    private fun stableCoordinate(method: MethodDeclaration, argument: Expression): Boolean {
        var value = argument
        while (true) {
            if (value.isEnclosedExpr) {
                value = value.asEnclosedExpr().inner
            } else if (value.isUnaryExpr) {
                val signed = value.asUnaryExpr()
                if (signed.operator != UnaryExpr.Operator.PLUS && signed.operator != UnaryExpr.Operator.MINUS)
                    return false
                value = signed.expression
            } else break
        }
        if (value.isIntegerLiteralExpr || value.isDoubleLiteralExpr) return true
        if (value.isBinaryExpr) return additiveCoordinate(method, value.asBinaryExpr())
        val primitive = setOf("int", "float", "double")
        if (value.isCastExpr) return value.asCastExpr().type.toString() in primitive
        // The closed family already excludes nested types, anonymous
        // subclasses and lambda uses of the stack. Resolve only parameters.
        val indexed = value.isArrayAccessExpr
        val base = if (indexed) value.asArrayAccessExpr().name else value
        if (!base.isNameExpr) return false
        val binding = method.parameters.singleOrNull { it.nameAsString == base.asNameExpr().nameAsString }
            ?: return false
        if (indexed) return binding.type.isArrayType && binding.type.asArrayType().componentType.toString() in primitive
        return binding.type.toString() in primitive
    }

    /**
     * Only the result of the addition/subtraction is converted at the call.
     * Two independently bound primitive operands give int, float or double
     * under binary numeric promotion. Keeping the original expression intact
     * preserves int overflow and float rounding before the adapter's widening.
     * A long result would permit a different second rounding; do not admit it.
     */
    private fun additiveCoordinate(method: MethodDeclaration, sum: BinaryExpr): Boolean {
        if (sum.operator != BinaryExpr.Operator.PLUS && sum.operator != BinaryExpr.Operator.MINUS)
            return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val body = method.body.orElseThrow()
        val use = sum.findAncestor(ExpressionStmt::class.java).orElse(null) ?: return false
        val position = body.statements.indexOfFirst { it === use }
        if (position < 0) return false
        val numeric = setOf("int", "float", "double")
        fun bound(term: Expression): Boolean {
            var value = term
            while (value.isEnclosedExpr) value = value.asEnclosedExpr().inner
            if (value.isIntegerLiteralExpr || value.isDoubleLiteralExpr) return true
            if (value.isUnaryExpr) {
                val sign = value.asUnaryExpr()
                if (sign.operator != UnaryExpr.Operator.PLUS && sign.operator != UnaryExpr.Operator.MINUS)
                    return false
                var operand = sign.expression
                while (operand.isEnclosedExpr) operand = operand.asEnclosedExpr().inner
                // Preserve the Java literal and its sign, including -0.0F and -2147483648.
                // Never admit a long operand, an update or an inferred expression here.
                return operand.isIntegerLiteralExpr || operand.isDoubleLiteralExpr
            }
            if (!value.isNameExpr) return false
            val name = value.asNameExpr().nameAsString
            if (method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return false
            val parameters = method.findAll(Parameter::class.java).filter { it.nameAsString == name }
            val locals = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString == name }
            val fields = owner.fields.flatMap { it.variables }.filter { it.nameAsString == name }
            if (parameters.size + locals.size + fields.size != 1) return false
            val parameter = parameters.singleOrNull()
            if (parameter != null) {
                return method.parameters.any { it === parameter } && !parameter.isVarArgs &&
                    parameter.type.isPrimitiveType && parameter.type.toString() in numeric
            }
            val variable = (locals + fields).single()
            if (!variable.type.isPrimitiveType || variable.type.toString() !in numeric) return false
            val init = variable.initializer.orElse(null) ?: return false
            if (locals.isEmpty()) {
                val field = owner.fields.singleOrNull { it.variables.singleOrNull() === variable } ?: return false
                return field.isPrivate && field.isStatic && field.isFinal &&
                    (init.isDoubleLiteralExpr || init.isIntegerLiteralExpr)
            }
            return body.statements.take(position).any { statement ->
                if (!statement.isExpressionStmt) false else {
                    val declaration = statement.asExpressionStmt().expression
                    declaration.isVariableDeclarationExpr &&
                        declaration.asVariableDeclarationExpr().variables.singleOrNull() === variable
                }
            }
        }
        return bound(sum.left) && bound(sum.right)
    }

    private fun plan(file: Path, code: String, unit: CompilationUnit): List<Edit> {
        require("\\u" !in code && code.none(Character::isIdentifierIgnorable))
        require(unit.imports.none { it.isStatic || it.isAsterisk })
        require(unit.imports.none { it.name.identifier in reserved && it.nameAsString !in owners })
        val imports = unit.imports.map { it.nameAsString }
        require(imports.distinct().size == imports.size && AXIS in imports && POSE in imports)
        val owner = unit.types.single() as ClassOrInterfaceDeclaration
        require(owner.isPublic && !owner.isAbstract && !owner.isInterface && owner.annotations.isEmpty())
        require(owner.implementedTypes.isEmpty() && unit.findAll(TypeDeclaration::class.java).size == 1)
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        require(unit.findAll(SimpleName::class.java).none { it.identifier == "ModPortPose" || it.identifier == "mpPoseFrame" })
        require(owner.typeParameters.isEmpty() && owner.nameAsString !in reserved)
        require(unit.findAll(Parameter::class.java).none { it.nameAsString in reserved })
        require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in reserved })
        require(unit.findAll(TypePatternExpr::class.java).none { it.nameAsString in reserved })
        val typed = owner.methods.filter { m -> m.parameters.any { it.type.toString() == "PoseStack" } }
        val (entry, helper) = family(owner, typed)
        val params = typed.associateWith { m -> m.parameters.single { it.type.toString() == "PoseStack" } }
        if (entry != null) {
            require(BUFFER in imports)
            if (entry.nameAsString == "render") require(ENTITY in imports)
            else require(ITEM in imports && owners.single { it.endsWith("." + entry.parameters[1].type) } in imports &&
                "net.minecraft.world.item.ItemStack" in imports)
        }
        val names = typed.map { it.nameAsString }
        require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier in names })
        val calls = unit.findAll(MethodCallExpr::class.java)
        val forwarded = helper?.let { fn ->
            val call = calls.single { it.nameAsString == fn.nameAsString }
            require(call.scope.isEmpty && call.typeArguments.isEmpty && call.arguments.size == fn.parameters.size)
            require(call.findAncestor(MethodDeclaration::class.java).orElse(null) === entry)
            require(call.parentNode.orElse(null) is ExpressionStmt &&
                call.parentNode.get().parentNode.orElse(null) === requireNotNull(entry).body.orElseThrow())
            val index = fn.parameters.indexOfFirst { it === params.getValue(fn) }
            val arg = call.getArgument(index) as NameExpr
            require(arg.nameAsString == params.getValue(requireNotNull(entry)).nameAsString)
            arg
        }
        val starts = listOf(0) + code.indices.filter { code[it] == '\n' }.map { it + 1 }
        val edits = mutableListOf<Edit>()
        fun first(n: Node) = n.range.get().begin.let { starts[it.line - 1] + it.column - 1 }
        fun last(n: Node) = n.range.get().end.let { starts[it.line - 1] + it.column }
        fun source(n: Node) = code.substring(first(n), last(n))
        fun replace(n: Node, replacement: String) {
            val before = source(n)
            require(before == n.tokenRange.get().toString() && "/*" !in before && "//" !in before)
            edits += Edit(first(n), Change(file, n.range.get().begin.line,
                "Keep the typed pose and normal transform order", before, replacement, Confidence.HIGH, ID))
        }
        val nl = if ("\r\n" in code) "\r\n" else "\n"
        val seen = mutableListOf<SimpleName>()
        for ((m, param) in params) {
            val stack = param.nameAsString
            require(m.findAll(Parameter::class.java).none { it !== param && it.nameAsString == stack })
            require(m.findAll(VariableDeclarator::class.java).none { it.nameAsString == stack })
            require(m.findAll(TypePatternExpr::class.java).none { it.nameAsString == stack })
            val refs = m.findAll(NameExpr::class.java).filter { it.nameAsString == stack }.sortedBy(::first)
            require(refs.isNotEmpty())
            // A bound method reference such as p::popPose can parse its left
            // side as a type rather than a NameExpr. Account for the spelling
            // of every binding too; a traversal of NameExpr alone misses this.
            val spellings = m.findAll(SimpleName::class.java).filter { it.identifier == stack }
            require(spellings.size == refs.size + 1 && spellings.all { spelling ->
                spelling === param.name || refs.any { it.name === spelling }
            })
            val block = m.body.orElseThrow()
            var consumed = false
            var pushed = false
            var popped = false
            val previous = edits.size
            for ((index, ref) in refs.withIndex()) {
                require(ref.findAncestor(LambdaExpr::class.java).isEmpty)
                if (ref === forwarded) {
                    require(!consumed && !popped)
                    consumed = true
                    continue
                }
                val call = ref.parentNode.get() as MethodCallExpr
                require(call.typeArguments.isEmpty && call.parentNode.get() is ExpressionStmt)
                if (call.scope.orElse(null) !== ref) {
                    require(entry != null && m === entry)
                    consumed = true
                    // Only the model sink or the untouched parent callback may consume a stack.
                    val target = call.scope.orElseThrow()
                    if (target.isSuperExpr) {
                        require(call.nameAsString == entry.nameAsString && call.arguments.size == entry.parameters.size)
                        require(entry.parameters.indices.all { call.getArgument(it).toString() == entry.parameters[it].nameAsString })
                    } else {
                        require(MODEL in imports && call.nameAsString == "renderToBuffer" && call.arguments.size == 8)
                        require(call.getArgument(0) === ref && target.isNameExpr)
                        val model = m.findAll(VariableDeclarator::class.java).single {
                            it.nameAsString == target.asNameExpr().nameAsString
                        }
                        require(model.type.isClassOrInterfaceType &&
                            model.type.asClassOrInterfaceType().scope.isEmpty &&
                            model.type.asClassOrInterfaceType().nameAsString == "EntityModel")
                    }
                    continue
                }
                when (val method = call.nameAsString) {
                    "pushPose", "popPose" -> {
                        require(call.arguments.isEmpty() && call.parentNode.get().parentNode.orElse(null) === block)
                        if (method == "pushPose") {
                            require(index == 0)
                            pushed = true
                        } else {
                            require(pushed && !popped)
                            popped = true
                        }
                    }
                    "translate", "scale" -> {
                        require(!consumed && !popped && call.arguments.size == 3)
                        if (method == "translate") require(call.arguments.all { stableCoordinate(m, it) })
                        val args = call.arguments.joinToString(", ") { source(it) }
                        replace(call, "mpPoseFrame.$method($stack, $args)")
                    }
                    "mulPose" -> {
                        require(!consumed && !popped)
                        val turn = call.arguments.single() as MethodCallExpr
                        require(turn.typeArguments.isEmpty)
                        val unitName = when (turn.nameAsString) {
                            "rotationDegrees" -> "DEGREES"
                            "rotation" -> "RADIANS"
                            else -> errorShape()
                        }
                        val axis = turn.scope.orElseThrow() as FieldAccessExpr
                        val type = axis.scope as NameExpr
                        require(type.nameAsString == "Axis" && axis.nameAsString in axes && axis.typeArguments.isEmpty)
                        seen += type.name
                        val angle = source(turn.arguments.single())
                        replace(call, "mpPoseFrame.rotate($stack, ModPortPose.${axis.nameAsString}, ModPortPose.$unitName, $angle)")
                    }
                    else -> errorShape()
                }
            }
            require(pushed == popped)
            if (edits.size > previous) {
                // One local history per frame. Never infer a second identity shortcut from
                // numerical equality (for example after an explicit zero rotation).
                require(helper == null || m === helper)
                val start = first(block)
                require(code[start] == '{')
                val after = "{${nl}        var mpPoseFrame = new ModPortPose();"
                edits += Edit(start, Change(file, block.range.get().begin.line,
                    "Bind one arithmetic history to this pose invocation", "{", after, Confidence.HIGH, ID))
            }
        }
        val axisNames = unit.findAll(SimpleName::class.java).filter { it.identifier == "Axis" }
        require(seen.isNotEmpty() && seen.size == axisNames.size && axisNames.all { x -> seen.any { it === x } })
        replace(unit.imports.single { it.nameAsString == AXIS }, "")
        val end = last(owner) - 1
        require(code[end] == '}')
        val adapter = Forge1192PoseMath.source.prependIndent("    ").replace("\n", nl)
        edits += Edit(end, Change(file, owner.range.get().end.line,
            "Keep cardinal rotation arithmetic private to this pose consumer", "}", "$nl$adapter$nl}",
            Confidence.HIGH, ID))
        return edits
    }

    private fun errorShape(): Nothing = throw IllegalArgumentException("unsupported pose contract")

    // Discover owners from parsed declarations and uses, not literal spellings in
    // prose. Discovery is not authorization: a wildcard, static import or fully
    // qualified use must still pass the same explicit-import plan as every peer.
    private fun spelling(value: String) = value.filterNot(Character::isIdentifierIgnorable)

    private fun usesOwner(unit: CompilationUnit, owner: String): Boolean {
        val simple = owner.substringAfterLast('.')
        val pkg = owner.substringBeforeLast('.')
        if (unit.imports.any {
                val imported = spelling(it.nameAsString)
                imported == owner || it.isStatic && imported.startsWith("$owner.")
            }) return true
        if (unit.findAll(ClassOrInterfaceType::class.java).any { spelling(it.nameWithScope) == owner }) return true
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (spelling(access.nameAsString) != simple) continue
            var scope = access.scope
            var prefix = pkg
            while (scope.isFieldAccessExpr && '.' in prefix) {
                val part = scope.asFieldAccessExpr()
                if (spelling(part.nameAsString) != prefix.substringAfterLast('.')) break
                prefix = prefix.substringBeforeLast('.')
                scope = part.scope
            }
            if (scope.isNameExpr && spelling(scope.asNameExpr().nameAsString) == prefix) return true
        }
        // A single-type import takes precedence over a package on-demand import.
        if (unit.imports.any { !it.isAsterisk && spelling(it.name.identifier) == simple }) return false
        val declared = unit.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
        if (spelling(declared) != pkg &&
            unit.imports.none { !it.isStatic && it.isAsterisk && spelling(it.nameAsString) == pkg }) return false
        return unit.findAll(SimpleName::class.java).any { spelling(it.identifier) == simple }
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val inspected = mutableMapOf<Path, CompilationUnit>()
        val candidates = Forge1192JavaSources.readSources(root).filter { (file, code) ->
            val possible = "Axis" in code && "PoseStack" in code && "mulPose" in code
            if (!possible && "\\u" !in code && code.none(Character::isIdentifierIgnorable)) return@filter false
            val parsed = parser.parse(code)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return@filter possible
            val unit = parsed.result.get()
            if (!usesOwner(unit, AXIS) || !usesOwner(unit, POSE)) return@filter false
            if (!possible && unit.findAll(SimpleName::class.java).none { spelling(it.identifier) == "mulPose" } &&
                unit.findAll(MethodReferenceExpr::class.java).none { spelling(it.identifier) == "mulPose" })
                return@filter false
            inspected[file] = unit
            true
        }
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        var current = candidates.keys.first()
        fun held(why: String) = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, current, 1, why)))
        // Nested sources may replace a native stack or configure arithmetic.
        // They must pass the same audit as other peers, never become targets.
        val conventional = Forge1192JavaSources.snapshotWithPeers(root)
        val nested = if (conventional == null) Forge1192JavaSources.coordinateWitness(root) else null
        val graph = conventional ?: nested?.java ?: return held("Open pose source graph")
        if (candidates.any { (file, code) -> graph[file] != code }) return held("Stale pose input")
        val changes = mutableListOf<Change>()
        val updated = linkedMapOf<Path, String>()
        // A deferred reference can expose the same mutable arithmetic settings as a call.
        val settings = setOf("setProperty", "setProperties", "getProperties")
        for ((file, code) in graph) {
            current = file
            val unit = inspected[file] ?: run {
                val parsed = parser.parse(code)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return held("Unproved pose peer")
                parsed.result.get()
            }
            if (unit.findAll(MethodCallExpr::class.java).any { it.nameAsString in settings } ||
                unit.findAll(MethodReferenceExpr::class.java).any { it.identifier in settings })
                return held("Non-stock source arithmetic")
            if (unit.types.any { it.nameAsString in setOf("Override", "java", "net") } ||
                unit.findAll(ClassOrInterfaceDeclaration::class.java).any { c ->
                    c.extendedTypes.any { it.nameAsString == "PoseStack" }
                } || unit.findAll(ObjectCreationExpr::class.java).any {
                    it.anonymousClassBody.isPresent && it.type.nameAsString == "PoseStack"
                }) return held("Overridden pose stack or shadowed owner")
            if (unit.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).any {
                    it.name.identifier in setOf("Mixin", "Overwrite") &&
                        (it.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).size != 1 ||
                            it.toString().contains("PoseStack") || it.toString().contains("Axis") ||
                            it.toString().contains("Matrix") || it.toString().contains("Quaternion"))
                }) return held("Substituted pose implementation")
            if (file !in candidates) continue
            val reason = "Unproved typed pose signature, axis or stack use"
            val edits = try {
                plan(file, code, unit)
            } catch (_: IllegalArgumentException) {
                return held(reason)
            } catch (_: NoSuchElementException) {
                return held(reason)
            } catch (_: IndexOutOfBoundsException) {
                return held(reason)
            } catch (_: ClassCastException) {
                return held(reason)
            }
            val out = StringBuilder(code)
            var boundary = code.length
            for ((start, change) in edits.sortedByDescending { it.start }) {
                if (start + change.before.length > boundary) return held("Overlapping pose edits")
                out.replace(start, start + change.before.length, change.after)
                boundary = start
            }
            val target = out.toString()
            if (!parser.parse(target).isSuccessful) return held("Invalid pose output")
            updated[file] = target
            changes += edits.map { it.change }
        }
        Forge1192NativeOwnerCensus.conflict(root, owners)?.let { return held(it) }
        if (write) {
            val published = if (nested != null) Forge1192JavaSources.publishCoordinates(root, nested, updated)
                else Forge1192JavaSources.publishMainWithPeers(root, graph, updated)
            if (!published) return held("Pose family changed before publication")
        }
        return PassResult(name, changes)
    }
}
