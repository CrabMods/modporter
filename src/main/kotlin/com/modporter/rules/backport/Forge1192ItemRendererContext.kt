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
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Only the client renderer callback changes descriptor here. Display contexts
 * can be registered by mods. We preserve equality with a vanilla constant
 * and firstPerson(), not IDs, enum order, codec, name or fallback behaviour.
 * Never introduce the client-only legacy TransformType into a common class.
 */
internal object Forge1192ItemRendererContext : Pass {
    override val name = "Forge 1.19.2 item renderer display branches"
    override val order = 51
    private const val ID = "forge1192-item-renderer-context"
    override val registeredRuleIds = setOf(ID)
    private const val SOURCE = "net.minecraft.world.item.ItemDisplayContext"
    private const val TARGET = "net.minecraft.client.renderer.block.model.ItemTransforms.TransformType"
    private const val RENDERER = "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer"
    private const val METHOD = "renderByItem"
    private val signature = listOf("ItemStack", "ItemDisplayContext", "PoseStack", "MultiBufferSource", "int", "int")
    private val owners = setOf(SOURCE, TARGET, RENDERER, "net.minecraft.world.item.ItemStack",
        "com.mojang.blaze3d.vertex.PoseStack", "net.minecraft.client.renderer.MultiBufferSource", "java.lang.Override")
    private val slots = setOf("NONE", "THIRD_PERSON_LEFT_HAND", "THIRD_PERSON_RIGHT_HAND",
        "FIRST_PERSON_LEFT_HAND", "FIRST_PERSON_RIGHT_HAND", "HEAD", "GUI", "GROUND", "FIXED")
    private val reserved = signature.take(4).toSet() + setOf("BlockEntityWithoutLevelRenderer", "TransformType", "Override")
    private data class Edit(val start: Int, val change: Change)

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun plan(file: Path, code: String, unit: CompilationUnit): List<Edit> {
        require("\\u" !in code && code.none { Character.isIdentifierIgnorable(it) })
        require(unit.imports.none { it.isAsterisk || it.isStatic || it.name.identifier == "TransformType" })
        for (fqn in owners - setOf(TARGET, "java.lang.Override")) {
            require(unit.imports.singleOrNull { it.name.identifier == fqn.substringAfterLast('.') }?.nameAsString == fqn)
        }
        require(unit.imports.none { it.name.identifier == "Override" && it.nameAsString != "java.lang.Override" })
        val imported = unit.imports.single { it.nameAsString == SOURCE }
        val owner = requireNotNull(unit.types.singleOrNull() as? ClassOrInterfaceDeclaration)
        require(owner.isPublic && !owner.isInterface && !owner.isAbstract && owner.nameAsString !in reserved)
        require(owner.isFinal || owner.constructors.isNotEmpty() && owner.constructors.all { it.isPrivate })
        require(owner.extendedTypes.singleOrNull()?.toString() == "BlockEntityWithoutLevelRenderer")
        require(owner.implementedTypes.isEmpty() && unit.findAll(TypeDeclaration::class.java).size == 1)
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        require(unit.findAll(TypeParameter::class.java).none { it.nameAsString in reserved })
        require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in reserved })
        require(unit.findAll(Parameter::class.java).none { it.nameAsString in reserved })
        require(unit.findAll(TypePatternExpr::class.java).none { it.nameAsString in reserved })
        require(unit.findAll(SimpleName::class.java).none { it.identifier == "TransformType" })
        val entry = requireNotNull(owner.getMethodsByName(METHOD).singleOrNull())
        require(entry.isPublic && !entry.isStatic && entry.type.isVoidType && entry.typeParameters.isEmpty() &&
            entry.body.isPresent && entry.annotations.singleOrNull()?.nameAsString == "Override")
        require(entry.parameters.none { it.isVarArgs } && entry.parameters.map { it.type.toString() } == signature)
        val typed = owner.methods.filter { m -> m.parameters.any { it.type.toString() == "ItemDisplayContext" } }
        require(entry in typed && typed.size <= 2)
        val helper = typed.singleOrNull { it !== entry }
        if (helper != null) {
            require(helper.isPrivate && helper.isStatic && helper.type.isVoidType && helper.body.isPresent)
            require(helper.typeParameters.isEmpty() && helper.parameters.none { it.isVarArgs })
            require(owner.getMethodsByName(helper.nameAsString).size == 1)
        }
        val params = typed.associateWith { m -> requireNotNull(m.parameters.singleOrNull { it.type.toString() == "ItemDisplayContext" }) }
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "ItemDisplayContext" }
        require(types.size == params.size && types.all { t -> params.values.any { it.type === t } })
        require(unit.findAll(MethodReferenceExpr::class.java).none {
            it.identifier == METHOD || helper != null && it.identifier == helper.nameAsString
        })
        val calls = unit.findAll(MethodCallExpr::class.java)
        require(calls.none { it.nameAsString == METHOD })
        val forwarding = helper?.let { fn ->
            val call = requireNotNull(calls.singleOrNull { it.nameAsString == fn.nameAsString })
            val index = fn.parameters.indexOfFirst { it === params[fn] }
            require(call.scope.isEmpty && call.typeArguments.isEmpty && call.arguments.size == fn.parameters.size)
            require(call.findAncestor(MethodDeclaration::class.java).orElse(null) === entry)
            val arg = call.getArgument(index) as? NameExpr
            require(arg != null && arg.nameAsString == params.getValue(entry).nameAsString)
            arg
        }
        val scopes = mutableListOf<NameExpr>()
        for ((method, param) in params) {
            val n = param.nameAsString
            require(method.findAll(Parameter::class.java).none { it !== param && it.nameAsString == n })
            require(method.findAll(VariableDeclarator::class.java).none { it.nameAsString == n })
            require(method.findAll(TypePatternExpr::class.java).none { it.nameAsString == n })
            val references = method.findAll(NameExpr::class.java).filter { it.nameAsString == n }
            require(references.isNotEmpty())
            for (reference in references) {
                require(reference.findAncestor(LambdaExpr::class.java).isEmpty)
                if (reference === forwarding) continue
                when (val parent = reference.parentNode.orElse(null)) {
                    is MethodCallExpr -> require(parent.scope.orElse(null) === reference &&
                        parent.nameAsString == "firstPerson" && parent.arguments.isEmpty() && parent.typeArguments.isEmpty)
                    is BinaryExpr -> {
                        require(parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS)
                        val other = if (parent.left === reference) parent.right else parent.left
                        require(other is FieldAccessExpr && other.nameAsString in slots)
                        val scope = other.scope as? NameExpr
                        require(scope != null && scope.nameAsString == "ItemDisplayContext")
                        scopes += scope
                    }
                    else -> throw IllegalArgumentException("unproved context escape")
                }
            }
        }
        val allScopes = unit.findAll(NameExpr::class.java).filter { it.nameAsString == "ItemDisplayContext" }
        require(allScopes.size == scopes.size && allScopes.all { e -> scopes.any { it === e } })
        val starts = listOf(0) + code.indices.filter { code[it] == '\n' }.map { it + 1 }
        fun replace(node: Node, before: String, after: String): Edit {
            val range = requireNotNull(node.range.orElse(null))
            val start = starts[range.begin.line - 1] + range.begin.column - 1
            require(range.begin.line == range.end.line && range.end.column - range.begin.column + 1 == before.length)
            require(code.startsWith(before, start))
            return Edit(start, Change(file, range.begin.line,
                "Preserve native client renderer display branch and callback", before, after, Confidence.HIGH, ID))
        }
        return listOf(replace(imported.name, SOURCE, TARGET)) +
            (types.map { it.name } + scopes.map { it.name }).map { replace(it, "ItemDisplayContext", "TransformType") }
    }

    private const val ITEM_RENDERER = "net.minecraft.client.renderer.entity.ItemRenderer"
    private const val ENTITY_RENDERER = "net.minecraft.client.renderer.entity.EntityRenderer"
    private const val DISPATCH = "The native eight-argument ItemRenderer.renderStatic dispatch is not final; " +
        "the legacy shorter overload would discard Level"

    private fun rendererType(unit: CompilationUnit, type: Type, qualified: String): Boolean {
        val ref = type as? ClassOrInterfaceType ?: return false
        if (ref.nameWithScope == qualified) return true
        val name = qualified.substringAfterLast('.')
        if (ref.scope.isPresent || ref.nameAsString != name) return false
        val binding = unit.imports.singleOrNull { !it.isAsterisk && it.name.identifier == name }
        return binding != null && !binding.isStatic && binding.nameAsString == qualified
    }

    private fun receiverType(host: ClassOrInterfaceDeclaration, method: MethodDeclaration, call: MethodCallExpr): Type? {
        var receiver = call.scope.orElse(null) ?: return null
        while (receiver.isEnclosedExpr) receiver = receiver.asEnclosedExpr().inner
        fun field(name: String) = host.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == name }?.type
        if (receiver is FieldAccessExpr) {
            val self = receiver.scope as? ThisExpr ?: return null
            return if (self.typeName.isEmpty) field(receiver.nameAsString) else null
        }
        val name = (receiver as? NameExpr)?.nameAsString ?: return null
        if (method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return null
        val parameters = method.findAll(Parameter::class.java).filter { it.nameAsString == name }
        val locals = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString == name }
        if (parameters.isEmpty() && locals.isEmpty()) return field(name)
        if (parameters.size + locals.size != 1) return null
        parameters.singleOrNull()?.let { p ->
            return p.type.takeIf { p.parentNode.orElse(null) === method && !p.isVarArgs }
        }
        val local = locals.single()
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return null
        val declarationIndex = block.statements.indexOfFirst { it === statement }
        val usageIndex = block.statements.indexOfFirst { it.isAncestorOf(call) }
        return local.type.takeIf { declarationIndex in 0 until usageIndex }
    }

    // The source eight-argument instance method normally delegates to ten arguments,
    // but an override need not delegate. Even a final field initialized by the provider
    // context proves only the declared receiver type. Never skip that virtual dispatch,
    // substitute null for the caller's Level or change the argument evaluation order.
    private fun unresolvedDispatch(root: Path, files: Map<Path, String>, parser: JavaParser): List<RuleRefusal> {
        val candidates = files.filterValues {
            ("ItemRenderer" in it && "renderStatic" in it) || "\\u" in it
        }
        if (candidates.isEmpty() || Forge1192NativeOwnerCensus.conflict(root, setOf(ITEM_RENDERER, ENTITY_RENDERER)) != null)
            return emptyList()
        val refusals = mutableListOf<RuleRefusal>()
        val reservedTypes = setOf("ItemRenderer", "EntityRenderer", "net")
        for ((file, code) in candidates) {
            val result = parser.parse(code)
            val unit = result.result.orElse(null) ?: continue
            if (!result.isSuccessful || unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in reservedTypes } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString in reservedTypes }) continue
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "renderStatic" || call.arguments.size != 8) continue
                val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val host = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                if (host.parentNode.orElse(null) !== unit || host.isInterface || host.implementedTypes.isNotEmpty() ||
                    host.extendedTypes.any { !rendererType(unit, it, ENTITY_RENDERER) }) continue
                if (method.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent && it.isAncestorOf(call) } ||
                    method.findAll(TypeDeclaration::class.java).any { it.isAncestorOf(call) }) continue
                val receiver = receiverType(host, method, call) ?: continue
                if (!rendererType(unit, receiver, ITEM_RENDERER)) continue
                val line = call.name.begin.orElse(null)?.line ?: continue
                refusals.add(RuleRefusal(ID, file, line, DISPATCH))
            }
        }
        return refusals
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val files = Forge1192JavaSources.readSources(root)
        val candidates = files.filterValues { SOURCE in it && RENDERER in it && METHOD in it }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val unresolved = unresolvedDispatch(root, files, parser)
        if (candidates.isEmpty()) return PassResult(name, emptyList(), refusals = unresolved)
        var current = candidates.keys.first()
        fun held(why: String) = PassResult(name, emptyList(), refusals = unresolved + RuleRefusal(ID, current, 1, why))
        if (!Forge1192JavaSources.closedRoot(root)) return held("Renderer requires an unlinked, closed Java source graph")
        val updated = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        for ((file, code) in files) {
            if (file !in candidates && METHOD !in code && "\\u" !in code && "Override" !in code) continue
            current = file
            val parsed = parser.parse(code)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return held("Unproved renderer source")
            val unit = parsed.result.get()
            if (unit.types.any { it.nameAsString == "Override" }) return held("Unresolved Override annotation")
            if (unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == METHOD } ||
                unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == METHOD })
                return held("A direct call or method reference can expose a second renderer contract")
            if (file !in candidates) continue
            val plan = try { plan(file, code, unit) } catch (_: IllegalArgumentException) {
                return held("Unproved native item renderer, forwarded argument or display branch")
            }
            val out = StringBuilder(code)
            for ((start, change) in plan.sortedByDescending { it.start }) {
                out.replace(start, start + change.before.length, change.after)
            }
            updated[file] = out.toString()
            changes += plan.map { it.change }
        }
        Forge1192NativeOwnerCensus.conflict(root, owners, closedJavaTree = true)?.let { return held(it) }
        if (write && !Forge1192JavaSources.publish(root, files, updated))
            return held("Item renderer graph changed before publication")
        return PassResult(name, changes, refusals = unresolved)
    }
}
