package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Query visibility only. Neither the returned Optional nor its Resource escapes this check. */
internal class ForgeReloadResourcePresence(private val output: ForwardOutput = ForwardOutput()) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): Pass? =
            if (!claimed && context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
                "forge1182-forge1192" in context.route.rulePacks && context.source.platform == "forge@1.18.2" &&
                context.target.platform == "forge@1.19.2") ForgeReloadResourcePresence(output) else null
    }

    override val name = "Forge datapack reload resource presence"
    override val order = 15
    private val rule = "forge-reload-resource-presence"
    private val listRule = "forge-reload-ordered-resource-keys"
    override val registeredRuleIds = setOf(rule, listRule)

    private val pkg = "net.minecraft.server.packs.resources"
    private val manager = "$pkg.ResourceManager"
    private val base = "$pkg.SimplePreparableReloadListener"
    private val location = "net.minecraft.resources.ResourceLocation"
    private val profiler = "net.minecraft.util.profiling.ProfilerFiller"
    private val reloadEvent = "net.minecraftforge.event.AddReloadListenerEvent"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val roles = setOf(manager, base, location, profiler, reloadEvent, subscribe, "$pkg.ResourceProvider",
        "$pkg.Resource", "$pkg.MultiPackResourceManager", "$pkg.FallbackResourceManager", "java.lang.Override")
    private data class Edit(val start: Int, val end: Int, val change: Change)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val root = src.resolve("main/java")
        if (listOf(src, root.parent, root).any(Files::isSymbolicLink) ||
            !Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val units = mutableListOf<CompilationUnit>()
        val owners by lazy { sourceOwnersWithCallbackUses(project, root, null, mutableSetOf()) { units += it }
            ?.mapTo(mutableSetOf()) { it.javaLookupKey() } }
        val changes = mutableListOf<Change>()
        val holds = mutableListOf<String>()
        Files.walk(root).use { walk ->
            for (file in walk.sorted().toList()) {
                if (!file.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (manager !in text || ("hasResource" !in text && "listResources" !in text)) continue
                val parsed = parser.parse(text)
                val unit = parsed.result.orElse(null)
                val calls = unit?.findAll(MethodCallExpr::class.java).orEmpty()
                val presence = calls.filter { it.nameAsString == "hasResource" }
                val listing = calls.filter { call -> call.nameAsString == "listResources" &&
                    (call.parentNode.orElse(null) as? ForEachStmt)?.iterable === call }
                val qualified = owners
                val admissible = parsed.isSuccessful && unit != null && qualified != null &&
                    roles.none { sourceOwnsQualifiedType(qualified, it) } &&
                    ForgeJavaLexicalLayout.stableEscapeLayout(text, unit)
                val combined = mutableListOf<Edit>()
                fun consider(names: List<MethodCallExpr>, ordered: Boolean, candidate: Boolean) {
                    if (names.isEmpty() && (parsed.isSuccessful || !candidate)) return
                    val plan = if (!admissible || unit == null || qualified == null) null
                        else plan(file, text, unit, qualified, units, names, ordered)
                    if (plan == null) {
                        val role = if (ordered) "ordered native reload resource keys" else "native reload resource presence"
                        holds += "${project.relativize(file)}: unproved $role; source retained"
                    } else combined += plan
                }
                consider(presence, false, "hasResource" in text)
                consider(listing, true, "listResources" in text)
                if (apply && combined.isNotEmpty()) {
                    if (Files.isSymbolicLink(file) || Files.readString(file) != text) {
                        holds += "${project.relativize(file)}: reload resource input changed; source retained"
                        continue
                    }
                    val after = StringBuilder(text)
                    combined.sortedByDescending(Edit::start).forEach { after.replace(it.start, it.end, it.change.after) }
                    output.writeString(file, after.toString())
                }
                changes += combined.map(Edit::change)
            }
        }
        return PassResult(name, changes, skipped = holds, acceptedMatches = changes.map { it.ruleId })
    }

    private fun plan(file: Path, text: String, u: CompilationUnit, owners: Set<String>, units: List<CompilationUnit>,
        names: List<MethodCallExpr>, ordered: Boolean): List<Edit>? {
        if ('\r' in text || u.imports.any { it.isAsterisk } || u.findAll(TypeDeclaration::class.java).size != 1) return null
        fun explicit(qualified: String): Boolean {
            val simple = qualified.substringAfterLast('.')
            val imp = u.imports.singleOrNull { it.name.identifier.javaLookupKey() == simple } ?: return false
            return !imp.isStatic && imp.nameAsString == qualified && unambiguousRoot(u, text, owners, simple, false)
        }
        if (!listOf(manager, base, profiler, location).all(::explicit) ||
            !unambiguousRoot(u, text, owners, "Override", true)) return null
        val owner = u.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!owner.isPublic || owner.isInterface || owner.isAbstract || owner.implementedTypes.isNotEmpty() ||
            owner.typeParameters.isNotEmpty()) return null
        val parent = owner.extendedTypes.singleOrNull() ?: return null
        if (parent.nameWithScope != "SimplePreparableReloadListener" ||
            parent.typeArguments.orElse(null)?.singleOrNull()?.toString() != "Void" ||
            !unambiguousRoot(u, text, owners, "Void", true) || sourceOwnsQualifiedType(owners, "java.lang.Void")) return null
        val apply = owner.methods.singleOrNull { it.nameAsString == "apply" } ?: return null
        if (!apply.isProtected || apply.isStatic || !apply.type.isVoidType || apply.parameters.size != 3 ||
            apply.parameters.map { it.type.toString() } != listOf("Void", "ResourceManager", "ProfilerFiller") ||
            apply.parameters.any { it.isVarArgs } || apply.typeParameters.isNotEmpty() || apply.receiverParameter.isPresent ||
            apply.annotations.singleOrNull()?.let { it.isMarkerAnnotationExpr && it.nameAsString == "Override" } != true)
            return null
        val holder = apply.parameters[1]
        val receiver = holder.nameAsString
        val body = apply.body.orElse(null) ?: return null
        if (body.findAll(VariableDeclarator::class.java).any { it.nameAsString.javaLookupKey() == receiver } ||
            body.findAll(Parameter::class.java).any { it.nameAsString.javaLookupKey() == receiver } ||
            body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString?.javaLookupKey() == receiver })
            return null
        // Detect authored callers, authored alternate descendants, and symbolic references.
        // Do not infer an independent receiver from a compatible-looking interface assignment.
        if (units.any { v ->
                v.findAll(MethodCallExpr::class.java).any {
                    val name = it.nameAsString.javaLookupKey()
                    name == "apply" && it.arguments.size == 3 || name == "reload" && it.arguments.size == 6
                } || v.findAll(MethodReferenceExpr::class.java).any {
                    it.identifier.javaLookupKey() in setOf("apply", "reload")
                } ||
                    v.findAll(ClassOrInterfaceDeclaration::class.java).any { d ->
                        d.extendedTypes.any { it.nameAsString.javaLookupKey() == owner.nameAsString.javaLookupKey() }
                    }
            }) return null
        if (!stockRegistration(owner, u, owners, units)) return null
        if (ordered) {
            val edits = names.map { orderEdit(file, text, receiver, apply, body, it) ?: return null }
            return edits.takeIf { it.isNotEmpty() }
        }
        val out = mutableListOf<Edit>()
        for (call in names) {
            if (call.findAncestor(MethodDeclaration::class.java).orElse(null) !== apply ||
                (call.scope.orElse(null) as? NameExpr)?.nameAsString != receiver ||
                call.arguments.singleOrNull() !is NameExpr || call.typeArguments.isPresent ||
                call.allContainedComments.isNotEmpty() || (call.parentNode.orElse(null) as? IfStmt)?.condition !== call)
                return null
            // The resource location is already computed in this Java method.
            val key = (call.arguments.single() as NameExpr).nameAsString
            val ifStatement = call.parentNode.orElse(null) as? IfStmt ?: return null
            val enclosing = ifStatement.parentNode.orElse(null) as? BlockStmt ?: return null
            val siblings = enclosing.statements.takeWhile { it !== ifStatement }
            val binding = siblings.mapNotNull { statement ->
                statement.toExpressionStmt().orElse(null)?.expression?.toVariableDeclarationExpr()?.orElse(null)
                    ?.variables?.singleOrNull()?.takeIf { it.nameAsString == key }
            }.singleOrNull() ?: return null
            if (binding.type.toString() != "ResourceLocation" || binding.initializer.isEmpty ||
                body.findAll(Parameter::class.java).any { it.nameAsString.javaLookupKey() == key }) return null
            var node = call.parentNode.orElse(null)
            while (node != null && node !== body) {
                if (node is com.github.javaparser.ast.expr.LambdaExpr || node is TypeDeclaration<*> ||
                    node is com.github.javaparser.ast.expr.ObjectCreationExpr && node.anonymousClassBody.isPresent) return null
                node = node.parentNode.orElse(null)
            }
            val span = call.range.orElse(null) ?: return null
            val methodName = call.name.range.orElse(null) ?: return null
            fun offset(line: Int, column: Int): Int {
                var pos = 0
                repeat(line - 1) { pos = text.indexOf('\n', pos) + 1 }
                return pos + column - 1
            }
            val first = offset(span.begin.line, span.begin.column)
            val end = offset(span.end.line, span.end.column) + 1
            val middle = offset(methodName.begin.line, methodName.begin.column)
            if (middle < first || middle + "hasResource".length > end || !text.startsWith("hasResource", middle)) return null
            val previous = text.substring(first, end)
            val next = previous.replaceRange(middle - first, middle - first + "hasResource".length, "getResource") + ".isPresent()"
            out += Edit(first, end, Change(file, span.begin.line, "Test the same resource key for presence without opening it",
                previous, next, Confidence.HIGH, rule))
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun orderEdit(file: Path, text: String, receiver: String, apply: MethodDeclaration,
        body: BlockStmt, call: MethodCallExpr): Edit? {
        if (call.findAncestor(MethodDeclaration::class.java).orElse(null) !== apply ||
            (call.scope.orElse(null) as? NameExpr)?.nameAsString != receiver ||
            call.arguments.size != 2 || call.typeArguments.isPresent || call.allContainedComments.isNotEmpty()) return null
        val each = call.parentNode.orElse(null) as? ForEachStmt ?: return null
        val loopKey = each.variable.variables.singleOrNull() ?: return null
        if (each.iterable !== call || loopKey.type.toString() != "ResourceLocation" || loopKey.initializer.isPresent)
            return null
        val prefix = call.arguments[0] as? StringLiteralExpr ?: return null
        val prefixText = prefix.asString()
        // Simple directory segment, no normalization or broader path rewrite.
        if (!Regex("[a-z0-9_-]+").matches(prefixText) || prefix.toString() != "\"$prefixText\"") return null
        val lambda = call.arguments[1] as? LambdaExpr ?: return null
        val formal = lambda.parameters.singleOrNull() ?: return null
        if (!formal.type.isUnknownType || formal.annotations.isNotEmpty() || formal.isVarArgs) return null
        val suffixCheck = lambda.expressionBody.orElse(null) as? MethodCallExpr ?: return null
        val ref = suffixCheck.scope.orElse(null) as? NameExpr ?: return null
        val suffix = suffixCheck.arguments.singleOrNull() as? StringLiteralExpr ?: return null
        val ending = suffix.asString()
        // No path separator: a pure suffix check cannot distinguish basename from
        // relative path. The stock map keeps one visible location in natural order.
        if (suffixCheck.nameAsString != "endsWith" || suffixCheck.typeArguments.isPresent ||
            ref.nameAsString != formal.nameAsString || !Regex("[a-z0-9._-]+").matches(ending) ||
            suffix.toString() != "\"$ending\"") return null
        var node = each.parentNode.orElse(null)
        while (node != null && node !== body) {
            if (node is LambdaExpr || node is TypeDeclaration<*> ||
                node is ObjectCreationExpr && node.anonymousClassBody.isPresent) return null
            node = node.parentNode.orElse(null)
        }
        val span = call.range.orElse(null) ?: return null
        val nameEnd = ref.range.orElse(null)?.end ?: return null
        fun offset(line: Int, column: Int): Int {
            var pos = 0
            repeat(line - 1) { pos = text.indexOf('\n', pos) + 1 }
            return pos + column - 1
        }
        val begin = offset(span.begin.line, span.begin.column)
        val end = offset(span.end.line, span.end.column) + 1
        val insertion = offset(nameEnd.line, nameEnd.column) + 1
        if (insertion !in begin..end) return null
        val old = text.substring(begin, end)
        val middle = insertion - begin
        val next = old.substring(0, middle) + ".getPath()" + old.substring(middle) + ".keySet()"
        return Edit(begin, end, Change(file, span.begin.line, "Iterate the visible resource keys in the same natural order",
            old, next, Confidence.HIGH, listRule))
    }

    private fun stockRegistration(owner: ClassOrInterfaceDeclaration, input: CompilationUnit, owners: Set<String>,
        units: List<CompilationUnit>): Boolean {
        val short = owner.nameAsString
        val ownerPackage = input.packageDeclaration.orElse(null)?.nameAsString ?: return false
        val full = "$ownerPackage.$short"
        val shortKey = short.javaLookupKey()
        if (units.any { u ->
                u.findAll(MethodReferenceExpr::class.java).any {
                    it.identifier == "new" && it.scope.toString().substringAfterLast('.').javaLookupKey() == shortKey
                } ||
                    u.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString.javaLookupKey() == "AddReloadListenerEvent" }
            }) return false
        val allocations = units.flatMap { u -> u.findAll(ObjectCreationExpr::class.java).filter {
            it.type.nameAsString.javaLookupKey() == shortKey
        }.map { u to it } }
        val (u, alloc) = allocations.singleOrNull() ?: return false
        if (alloc.arguments.isNotEmpty() || alloc.anonymousClassBody.isPresent || alloc.scope.isPresent ||
            alloc.typeArguments.isPresent || alloc.type.typeArguments.isPresent || alloc.type.nameWithScope != short ||
            u.imports.any { it.isAsterisk }) return false
        val imported = u.imports.filter { it.name.identifier.javaLookupKey() == shortKey }
        val packageName = u.packageDeclaration.orElse(null)?.nameAsString ?: return false
        if (if (imported.isEmpty()) packageName != ownerPackage
            else imported.singleOrNull()?.let { it.isStatic || it.nameAsString != full } != false) return false
        if (units.sumOf { x -> x.types.count { declaration ->
                x.packageDeclaration.orElse(null)?.nameAsString == ownerPackage &&
                    declaration.nameAsString.javaLookupKey() == shortKey
            } } != 1 || !unambiguousRoot(u, u.toString(), owners, short, false)) return false
        val call = alloc.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.nameAsString != "addListener" || call.typeArguments.isPresent || call.arguments.singleOrNull() !== alloc)
            return false
        val m = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val type = m.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (!type.isTopLevelType || type.extendedTypes.isNotEmpty() || type.implementedTypes.isNotEmpty()) return false
        val p = m.parameters.singleOrNull() ?: return false
        val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        if (!m.isPublic || !m.type.isVoidType || m.typeParameters.isNotEmpty() ||
            m.annotations.singleOrNull()?.let { it.isMarkerAnnotationExpr && it.nameAsString == "SubscribeEvent" } != true ||
            p.isVarArgs || p.type.toString() != "AddReloadListenerEvent" ||
            (call.scope.orElse(null) as? NameExpr)?.nameAsString != p.nameAsString ||
            m.body.orElse(null)?.statements?.singleOrNull() !== stmt) return false
        return listOf(reloadEvent, subscribe).all { qualified ->
            val simple = qualified.substringAfterLast('.')
            val imp = u.imports.singleOrNull { it.name.identifier.javaLookupKey() == simple }
            imp?.isStatic == false && imp.nameAsString == qualified && unambiguousRoot(u, u.toString(), owners, simple, false)
        }
    }

}
