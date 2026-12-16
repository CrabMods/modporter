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
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * A source copyWithCount first returns EMPTY for an empty receiver. Only
 * otherwise does it copy and set the count. Forge's helper has a different
 * fast path: count == 0, not input.isEmpty(). Do not collapse the two tests.
 *
 * The extra receiver read is a local parameter load, never a field or a
 * supplier. A positive decimal int has no evaluation to defer past isEmpty.
 * Both versions make ItemStack final. The target's own copy preserves its
 * capability payload; constructing a new stack would not be equivalent.
 */
internal object Forge1192ItemStackCopy : Pass {
    override val name = "Forge 1.19.2 count-preserving item stack copies"
    override val order = 105
    private const val ID = "forge1192-item-stack-copy"
    override val registeredRuleIds = setOf(ID)
    private const val MEMBER = "copyWithCount"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val HELPER = "net.minecraftforge.items.ItemHandlerHelper"
    private const val ENTITY = "net.minecraft.world.entity.Entity"
    private const val MIXIN = "org.spongepowered.asm.mixin"
    private const val CALLBACK = "$MIXIN.injection.callback.CallbackInfoReturnable"
    private const val BIND = "Cannot prove a direct native ItemStack parameter and unshadowed copy owners"
    private const val COUNT = "ItemStack.copyWithCount requires one positive decimal int literal"
    private const val CONTEXT = "Cannot preserve the ItemStack copy evaluation or its source text"
    private const val HANDLER = "Cannot prove a closed static HEAD handler for this ItemStack copy"
    private const val REFERENCE = "An ItemStack copy reference has no verified count or invocation shape"
    private const val OWNER = "A project declaration can replace an ItemStack copy owner"
    private const val GRAPH = "Cannot prove the source graph for ItemStack.copyWithCount"
    private val copyOwners = setOf(
        STACK, HELPER, "java.lang.Object", "net.minecraftforge.common.extensions.IForgeItemStack",
        "net.minecraftforge.common.capabilities.CapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilityProviderImpl",
        "net.minecraftforge.common.capabilities.ICapabilitySerializable",
        "net.minecraftforge.common.util.INBTSerializable",
    )
    private val entityOwners = setOf(
        ENTITY, "net.minecraft.world.Nameable", "net.minecraft.world.level.entity.EntityAccess",
        "net.minecraft.commands.CommandSource", "net.minecraftforge.common.extensions.IForgeEntity",
    )
    private val mixinOwners = setOf("$MIXIN.Mixin", "$MIXIN.injection.At", "$MIXIN.injection.Inject", CALLBACK)
    private val identifier = Regex("""[A-Za-z_$][A-Za-z0-9_$]*""")
    private val decimal = Regex("[1-9][0-9]{0,9}")

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun unwrap(value: Expression): Expression =
        if (value is EnclosedExpr) unwrap(value.inner) else value

    private fun imported(unit: CompilationUnit, fq: String): Boolean =
        unit.imports.singleOrNull { !it.isAsterisk && it.name.identifier == fq.substringAfterLast('.') }
            ?.let { !it.isStatic && it.nameAsString == fq } == true

    private fun stack(unit: CompilationUnit, spelling: String) =
        spelling == STACK || spelling == "ItemStack" && imported(unit, STACK)

    // The generated access roots at "net" in expression context, so a field
    // or a binding is just as significant as a type of that name. For an
    // inherited owner admit only the audited, direct native Entity ancestry.
    private fun lexicalScope(unit: CompilationUnit, method: MethodDeclaration): Boolean {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (host.isInterface || host !== method.parentNode.orElse(null) || unit.packageDeclaration.isEmpty ||
            host.implementedTypes.isNotEmpty() || host.nameAsString in setOf("ItemStack", "net", "Entity") ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in setOf("ItemStack", "net", "Entity") } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString == "net" } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == "net" } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString == "net" } ||
            unit.imports.any { it.isAsterisk || it.isStatic || it.name.identifier == "net" }) return false
        if (host.extendedTypes.isEmpty()) return true
        val base = host.extendedTypes.singleOrNull()?.asString() ?: return false
        return base == ENTITY || base == "Entity" && imported(unit, ENTITY)
    }

    // Do not infer a target receiver, field or remapping from a mixin.
    // An unchanged literal HEAD selector and a direct static argument permit
    // a body-only edit. This does not certify the injection point at runtime.
    private fun staticHandler(unit: CompilationUnit, method: MethodDeclaration): Boolean {
        val host = unit.types.single() as ClassOrInterfaceDeclaration
        if (!host.isAbstract || host.extendedTypes.isNotEmpty() || host.members.singleOrNull() !== method ||
            !method.isPrivate || !method.isStatic || !method.type.isVoidType ||
            method.typeParameters.isNotEmpty() || host.typeParameters.isNotEmpty() ||
            unit.findAll(AnnotationExpr::class.java).size != 3 || mixinOwners.any { !imported(unit, it) }) return false
        val mark = host.annotations.singleOrNull() as? NormalAnnotationExpr ?: return false
        val options = mark.pairs.associate { it.nameAsString to it.value }
        if (mark.nameAsString != "Mixin" || mark.pairs.size != 2 || options.keys != setOf("value", "remap") ||
            (options["remap"] as? BooleanLiteralExpr)?.value != false) return false
        val target = (options["value"] as? ClassExpr)?.type?.asString() ?: return false
        val external = unit.imports.singleOrNull { it.name.identifier == target }?.nameAsString ?: return false
        if (external.startsWith("net.minecraft.") || external.startsWith("net.minecraftforge.")) return false
        val injection = method.annotations.singleOrNull() as? NormalAnnotationExpr ?: return false
        val entries = injection.pairs.associate { it.nameAsString to it.value }
        if (injection.nameAsString != "Inject" || entries.size != injection.pairs.size ||
            entries.keys.any { it !in setOf("method", "at", "cancellable") } ||
            "cancellable" in entries && entries["cancellable"] !is BooleanLiteralExpr) return false
        val selector = (entries["method"] as? StringLiteralExpr)?.asString() ?: return false
        if (selector == MEMBER || selector.startsWith("m_") || !identifier.matches(selector)) return false
        val at = entries["at"] as? SingleMemberAnnotationExpr ?: return false
        val callback = method.parameters.lastOrNull()?.type ?: return false
        return at.nameAsString == "At" && (at.memberValue as? StringLiteralExpr)?.asString() == "HEAD" &&
            callback.isClassOrInterfaceType && callback.asClassOrInterfaceType().nameWithScope == "CallbackInfoReturnable"
    }

    private data class Edit(val start: Int, val change: Change)

    private fun nativeReceiver(unit: CompilationUnit, site: Node, receiver: Expression): Boolean {
        val target = unwrap(receiver)
        // JavaParser can represent a *bound* value::member as a TypeExpr.
        // Check a parameter first: even a value spelled ItemStack may have a
        // project type. A reference is only diagnosed, never lowered as a call.
        val method = site.findAncestor(MethodDeclaration::class.java).orElse(null)
        val name = when (target) {
            is NameExpr -> target.nameAsString
            is TypeExpr -> (target.type as? ClassOrInterfaceType)?.takeIf {
                site is MethodReferenceExpr && it.scope.isEmpty && it.typeArguments.isEmpty && it.annotations.isEmpty()
            }?.nameAsString
            else -> null
        }
        val param = method?.parameters?.singleOrNull { it.nameAsString == name }
        if (param != null) return stack(unit, param.type.asString())
        if (site is MethodReferenceExpr) {
            val type = (target as? TypeExpr)?.type?.asString() ?: target.toString()
            if (stack(unit, type) || type.endsWith(".EMPTY") && stack(unit, type.removeSuffix(".EMPTY")))
                return true
        }
        if (target is FieldAccessExpr && target.nameAsString == "EMPTY" && stack(unit, target.scope.toString()))
            return true
        if (name == null) return false
        return unit.findAll(VariableDeclarator::class.java).any {
            it.nameAsString == name && stack(unit, it.type.asString()) &&
                it.findAncestor(MethodDeclaration::class.java).orElse(null).let { owner -> owner == null || owner === method }
        }
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val none = PassResult(name, emptyList())
        val input = Forge1192JavaSources.readSources(root)
        val candidates = input.filterValues { MEMBER in it && "ItemStack" in it }
        if (candidates.isEmpty()) return none
        fun refuse(path: Path, line: Int, why: String) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, path, line, why)))
        fun first(why: String): PassResult {
            val (file, source) = candidates.entries.first()
            return refuse(file, source.lineSequence().indexOfFirst { MEMBER in it } + 1, why)
        }

        val conventional = Forge1192JavaSources.snapshotWithPeers(root)
        val nested = if (conventional == null) Forge1192JavaSources.coordinateWitness(root) else null
        val graph = conventional ?: nested?.java ?: return first(GRAPH)
        val main = root.resolve("src/main/java")
        if (graph.filterKeys { it.startsWith(main) } != input) return first(GRAPH)

        val owners = copyOwners.toMutableSet()
        val changes = mutableListOf<Change>()
        val after = linkedMapOf<Path, String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        for ((file, source) in candidates) {
            val result = parser.parse(source)
            if (!result.isSuccessful || result.result.isEmpty) return first(GRAPH)
            val unit = result.result.get()
            for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier == MEMBER && nativeReceiver(unit, ref, ref.scope))
                    return refuse(file, ref.begin.get().line, REFERENCE)
            }
            val lines = listOf(0) + source.indices.filter { source[it] == '\n' }.map { it + 1 }
            val edits = mutableListOf<Edit>()
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != MEMBER) continue
                val receiver = call.scope.orElse(null) ?: continue
                if (!nativeReceiver(unit, call, receiver)) continue
                val range = call.range.orElse(null) ?: return first(GRAPH)
                val line = range.begin.line
                fun hold(why: String) = refuse(file, line, why)
                val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return hold(BIND)
                val local = (receiver as? NameExpr)?.nameAsString ?: return hold(BIND)
                val parameter = method.parameters.singleOrNull { it.nameAsString == local } ?: return hold(BIND)
                if (parameter.isVarArgs || !identifier.matches(local) || !lexicalScope(unit, method) ||
                    "\\u" in source || source.any(Character::isIdentifierIgnorable)) return hold(BIND)
                if ((unit.types.single() as ClassOrInterfaceDeclaration).extendedTypes.isNotEmpty())
                    owners.addAll(entityOwners)
                if (unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) {
                    if (!staticHandler(unit, method)) return hold(HANDLER)
                    owners.addAll(mixinOwners)
                }
                val token = (call.arguments.singleOrNull() as? IntegerLiteralExpr)?.value ?: return hold(COUNT)
                if (!decimal.matches(token) || token.toIntOrNull() == null) return hold(COUNT)
                val parent = call.parentNode.orElse(null)
                if (parent !is MethodCallExpr && parent !is ReturnStmt && parent !is VariableDeclarator ||
                    call.typeArguments.isPresent || call.findAncestor(LambdaExpr::class.java).isPresent ||
                    method.findAll(AssignExpr::class.java).any {
                        (unwrap(it.target) as? NameExpr)?.nameAsString == local
                    }) return hold(CONTEXT)

                // Replace a single, exact invocation. Preserve all surrounding
                // trivia and reject comments between its tokens rather than
                // deleting them or reprinting the user's compilation unit.
                if (range.end.line != line) return hold(CONTEXT)
                val base = lines.getOrNull(line - 1) ?: return hold(CONTEXT)
                val start = base + range.begin.column - 1
                val end = base + range.end.column
                val text = call.tokenRange.orElse(null)?.toString() ?: return hold(CONTEXT)
                if (start !in 0 until end || end > source.length || source.substring(start, end) != text ||
                    text.filterNot { it == ' ' || it == '\t' } != "$local.$MEMBER($token)") return hold(CONTEXT)
                val replacement = "($local.isEmpty() ? $STACK.EMPTY : $HELPER.copyStackWithSize($local, $token))"
                edits += Edit(start, Change(file, line, "Preserve empty stack identity and positive copy count",
                    text, replacement, Confidence.HIGH, ID))
            }
            if (edits.isEmpty()) continue
            var rendered = source
            for ((offset, edit) in edits.sortedByDescending { it.start }) {
                if (!rendered.startsWith(edit.before, offset)) return first(GRAPH)
                rendered = rendered.replaceRange(offset, offset + edit.before.length, edit.after)
            }
            if (!parser.parse(rendered).isSuccessful) return first(GRAPH)
            after[file] = rendered
            changes += edits.map { it.change }
        }
        if (changes.isEmpty()) return none
        // A project mixin may itself replace the native operations. Do not
        // treat the bytecode census as a proof for such a transformed owner.
        for (text in graph.values) {
            if ("Mixin" !in text || ("ItemStack" !in text && "ItemHandlerHelper" !in text)) continue
            val view = parser.parse(text)
            if (!view.isSuccessful || view.result.isEmpty) return first(GRAPH)
            if (view.result.get().findAll(AnnotationExpr::class.java).any {
                    it.name.identifier == "Mixin" &&
                        ("ItemStack" in it.toString() || "ItemHandlerHelper" in it.toString())
                }) return first(OWNER)
        }
        if (Forge1192NativeOwnerCensus.conflict(root, owners) != null)
            return refuse(changes.first().file, changes.first().line, OWNER)
        if (write) {
            val stable = if (nested != null) Forge1192JavaSources.publishCoordinates(root, nested, after)
                else Forge1192JavaSources.publishMainWithPeers(root, graph, after)
            if (!stable) return first(GRAPH)
        }
        return PassResult(name, changes)
    }
}
