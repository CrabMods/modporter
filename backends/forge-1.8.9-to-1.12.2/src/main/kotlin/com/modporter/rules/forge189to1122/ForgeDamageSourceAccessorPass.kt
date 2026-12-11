package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Retains the distinct responsibility and immediate-projectile DamageSource virtual slots. */
internal class ForgeDamageSourceAccessorPass : Pass {
    override val name = "Forge damage source accessors"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val lines = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) return null
            val start = lines.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(token, it) }
        }
    }
    private data class Local(val source: Source, val type: ClassOrInterfaceDeclaration)
    private data class Edit(val offset: Int, val change: Change)
    private data class Scope(val local: Local, val method: MethodDeclaration)

    private fun run(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { file ->
                    Files.isRegularFile(file, NOFOLLOW_LINKS) && file.fileName.toString().endsWith(".java") &&
                        project.relativize(file).none { it.toString() in ignored }
                }.sorted().forEach { file ->
                    val text = Files.readString(file)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(file, text, unit)
                    else skipped += "Unparsed Java prevents safe damage-source type binding: $file"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        val topLevel = sources.flatMap { s -> s.unit.types.map { qualify(s.pkg, it.nameAsString) } }.toSet()
        if (topLevel.any { it in known }) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a competing native source or event type"))
        val localTypes = sources.flatMap { s -> s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { Local(s, it) } }
            .groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        // Scope is caller migration, not a custom virtual override declaration migration.
        val possibleOverride = sources.any { s -> s.unit.findAll(ClassOrInterfaceDeclaration::class.java).any scan@ { type ->
            val names = type.methods.filter { it.parameters.isEmpty() }.map { it.nameAsString }.toSet()
            if (names.none { it in sourceMethods || it == "getSource" }) return@scan false
            val inherits = ancestorNames(Local(s, type), localTypes, topLevel, mutableSetOf()).orEmpty()
            inherits.any { it in damageOwners } && names.any { it in sourceMethods } ||
                inherits.any { it in eventOwners } && "getSource" in names
        } }
        if (possibleOverride) return PassResult(name, emptyList(),
            skipped = listOf("Project defines a possible custom damage-source dispatch override"))
        val changes = mutableListOf<Change>()

        for (source in sources) {
            val edits = mutableListOf<Edit>()
            fun add(range: Range?, before: String, after: String, detail: String) {
                range ?: return
                val offset = source.offset(range, before) ?: return
                edits += Edit(offset, Change(source.path, range.begin.line, detail,
                    before, after, Confidence.HIGH, "forge189-damage-source-accessors"))
            }
            fun holder(node: Node): Scope? {
                val host = node.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration ?: return null
                val method = node.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
                if (host.parentNode.orElse(null) !== source.unit || method.parentNode.orElse(null) !== host ||
                    generateSequence<Node>(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return null
                val loc = Local(source, host)
                val parents = ancestorNames(loc, localTypes, topLevel, mutableSetOf()) ?: return null
                if (parents.any { it in damageOwners || it in eventOwners }) return null
                return Scope(loc, method)
            }
            fun eventOwner(expression: Expression, scope: Scope): String? {
                if (scope.method.annotations.none { resolve(source, it.nameAsString, topLevel) == subscription })
                    return null
                return whereFormal(expression, scope, topLevel)?.takeIf { it in eventOwners }
            }
            fun eventParameter(expression: Expression, scope: Scope): Boolean =
                eventOwner(expression, scope) != null
            for (field in source.unit.findAll(FieldAccessExpr::class.java)) {
                if (field.nameAsString != "source" || isWrite(field)) continue
                val m = holder(field) ?: continue
                val owner = eventOwner(field.scope, m) ?: continue
                if (owner == livingAttackEvent) {
                    val line = field.begin.map { it.line }.orElse(0)
                    skipped += "Legacy LivingAttackEvent.source at ${source.path}:$line requires a non-virtual field read; " +
                        "select ${ForgeTypedLegacyLivingAttackRuntime.profile} with its verified runtime"
                    continue
                }
                add(field.name.range.orElse(null), "source", "getSource()",
                    "Read original final Forge living-event DamageSource field through its direct getter")
            }
            for (call in source.unit.findAll(MethodCallExpr::class.java)) {
                val old = call.nameAsString
                val rename = getters[old] ?: continue
                if (call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
                val m = holder(call) ?: continue
                val receiver = unparen(call.scope.orElse(null) ?: continue)
                val typed = whereFormal(receiver, m, topLevel) in damageOwners || when (receiver) {
                    is FieldAccessExpr -> receiver.nameAsString == "source" &&
                        !isWrite(receiver) && eventOwner(receiver.scope, m)?.let { it != livingAttackEvent } == true
                    is MethodCallExpr -> receiver.nameAsString == "getSource" && receiver.arguments.isEmpty() &&
                        !receiver.typeArguments.isPresent && receiver.scope.orElse(null)?.let { eventParameter(it, m) } == true
                    else -> false
                }
                if (!typed) continue
                val srg = if (old == "getEntity") "func_76346_g" else "func_76364_f"
                add(call.name.range.orElse(null), old, rename,
                    "Rename exact DamageSource.$srg()Lnet/minecraft/entity/Entity; virtual slot")
            }
            if (write && edits.isNotEmpty()) {
                try {
                    var next = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        next = next.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.path, next)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.path}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun ancestorNames(local: Local, types: Map<String, List<Local>>, top: Set<String>, seen: MutableSet<String>): Set<String>? {
        val name = qualify(local.source.pkg, local.type.nameAsString)
        if (!seen.add(name)) return null
        try {
            if (local.type.findAll(TypeDeclaration::class.java).any { it !== local.type && it.nameAsString in sensitive } ||
                local.type.findAll(TypeParameter::class.java).any { it.nameAsString in sensitive }) return null
            val result = mutableSetOf<String>()
            for (edge in local.type.implementedTypes + local.type.extendedTypes) {
                val n = resolve(local.source, edge, top) ?: return null
                if (n in known) result += n
                else {
                    val parent = types[n]?.singleOrNull() ?: return null
                    result += (ancestorNames(parent, types, top, seen) ?: return null)
                }
            }
            return result
        } finally {
            seen.remove(name)
        }
    }

    private fun whereFormal(expr: Expression, scope: Scope, top: Set<String>): String? {
        val n = (unparen(expr) as? NameExpr)?.nameAsString ?: return null
        val p = scope.method.parameters.singleOrNull { it.nameAsString == n } ?: return null
        if (p.isVarArgs || scope.method.findAll(VariableDeclarator::class.java).any { it.nameAsString == n } ||
            scope.method.findAll(Parameter::class.java).any { it !== p && it.nameAsString == n }) return null
        return resolve(scope.local.source, p.type, top)
    }

    private fun resolve(source: Source, type: Type, top: Set<String>): String? {
        if (!type.isClassOrInterfaceType || type.asClassOrInterfaceType().typeArguments.isPresent) return null
        return resolve(source, type.asClassOrInterfaceType().nameWithScope, top)
    }

    private fun resolve(source: Source, name: String, top: Set<String>): String? {
        val first = name.substringBefore('.')
        if (source.unit.findAll(TypeParameter::class.java).any { it.nameAsString == first } ||
            source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == first &&
                it.parentNode.orElse(null) !== source.unit }) return null
        val imports = source.unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == first }
        val same = qualify(source.pkg, first)
        if (name.contains('.')) return name.takeIf { same !in top &&
            source.unit.imports.none { !it.isAsterisk && it.name.identifier == first } && (it in top || it in known) }
        if (imports.size == 1) return imports.single().nameAsString.takeIf { same !in top || same == it }
        if (imports.isNotEmpty() || source.unit.imports.any { it.isAsterisk }) return null
        return when {
            same in top -> same
            name == "Object" -> "java.lang.Object"
            else -> null
        }
    }

    private fun isWrite(node: Node): Boolean {
        var value = node
        var parent = value.parentNode.orElse(null)
        while (parent is EnclosedExpr) {
            value = parent
            parent = value.parentNode.orElse(null)
        }
        return parent is AssignExpr && parent.target === value ||
            parent is UnaryExpr && parent.operator in increments
    }
    private fun unparen(e: Expression): Expression = if (e is EnclosedExpr) unparen(e.inner) else e
    private fun qualify(pkg: String, name: String) = if (pkg.isEmpty()) name else "$pkg.$name"

    private companion object {
        val ignored = setOf(".git", ".gradle", "build")
        const val subscription = "net.minecraftforge.fml.common.eventhandler.SubscribeEvent"
        val damageOwners = setOf("net.minecraft.util.DamageSource", "net.minecraft.util.EntityDamageSource",
            "net.minecraft.util.EntityDamageSourceIndirect")
        const val livingAttackEvent = "net.minecraftforge.event.entity.living.LivingAttackEvent"
        val eventOwners = setOf(livingAttackEvent,
            "net.minecraftforge.event.entity.living.LivingHurtEvent", "net.minecraftforge.event.entity.living.LivingDropsEvent",
            "net.minecraftforge.event.entity.player.PlayerDropsEvent")
        val known = damageOwners + eventOwners + setOf(subscription, "java.lang.Object",
            "net.minecraft.entity.passive.EntityTameable", "net.minecraft.entity.IRangedAttackMob")
        val sensitive = known.map { it.substringAfterLast('.') }.toSet() + "net"
        val getters = mapOf("getEntity" to "getTrueSource", "getSourceOfDamage" to "getImmediateSource")
        val sourceMethods = getters.keys + getters.values
        val increments = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
    }
}
