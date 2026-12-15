package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Port callers of final ItemStack's zero-argument Forge extension methods.
 * Both versions dispatch through the original stack to a stack-sensitive
 * Item method. Do not replace it with a call on the item, fold paired reads,
 * or migrate a project's virtual overrides as if they were ordinary calls.
 */
internal class ForgeStackExtensionReads private constructor(
    private val output: ForwardOutput,
) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeStackExtensionReads? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeStackExtensionReads(output)
        }
    }

    override val name = "Forge stack extension callers"
    override val order = 27
    private class Read(val target: String, val rule: String, val description: String)
    private val remaining = "forge-native-stack-crafting-remainder"
    private val reads = mapOf(
        "getItemEnchantability" to Read("getEnchantmentValue", "forge-native-stack-enchantment-value",
            "Read the native stack enchantment value"),
        "hasContainerItem" to Read("hasCraftingRemainingItem", remaining, "Check the native stack crafting remainder"),
        "getContainerItem" to Read("getCraftingRemainingItem", remaining, "Read the native stack crafting remainder"),
    )
    override val registeredRuleIds = reads.values.map { it.rule }.toSet()
    private val hooks = reads.keys + reads.values.map { it.target }
    private val stack = "net.minecraft.world.item.ItemStack"
    private val receivers = setOf(stack, "net.minecraft.world.item.Item",
        "net.minecraftforge.common.extensions.IForgeItemStack", "net.minecraftforge.common.extensions.IForgeItem")

    private class Candidate(val path: Path, val text: String, val unit: CompilationUnit, val sites: List<MethodCallExpr>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val roots = listOf("src", "src/main", "src/main/java").map { project.resolve(it) }
        if (roots.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        val java = roots.last()
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val candidates = mutableListOf<Candidate>()
        val skipped = mutableListOf<String>()
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if ("ItemStack" !in text || reads.keys.none { it in text }) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    skipped += "${project.relativize(file)}: invalid stack extension source"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == stack }) continue
                val sites = unit.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString in reads && it.arguments.isEmpty()
                }
                if (sites.isEmpty()) continue
                val candidatesByName = unit.findAll(Parameter::class.java).filter {
                    (it.type as? ClassOrInterfaceType)?.nameAsString == "ItemStack"
                }.mapTo(mutableSetOf()) { it.nameAsString }
                for (declaration in unit.findAll(VariableDeclarationExpr::class.java)) {
                    if (!declaration.isFinal && declaration.parentNode.orElse(null) !is ForEachStmt) continue
                    for (local in declaration.variables) {
                        if ((local.type as? ClassOrInterfaceType)?.nameAsString == "ItemStack")
                            candidatesByName += local.nameAsString
                    }
                }
                val fields = mutableSetOf<String>()
                for (declaration in unit.findAll(FieldDeclaration::class.java)) {
                    for (field in declaration.variables) {
                        if ((field.type as? ClassOrInterfaceType)?.nameAsString == "ItemStack")
                            fields += field.nameAsString
                    }
                }
                if (sites.none { site ->
                        when (val read = site.scope.orElse(null)) {
                            is NameExpr -> read.nameAsString in candidatesByName
                            is FieldAccessExpr -> read.scope is ThisExpr && read.nameAsString in fields
                            else -> false
                        }
                    }) continue
                candidates += Candidate(file, text, unit, sites)
            }
        }
        if (candidates.isEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        fun hold(): PassResult {
            for (item in candidates) skipped += "${project.relativize(item.path)}: unproved native stack extension caller group"
            return PassResult(name, emptyList(), skipped = skipped)
        }
        if (skipped.isNotEmpty()) return hold()
        val owners = census(project, java, candidates.sumOf { it.sites.size }) ?: return hold()
        val plans = candidates.map { it to (plan(it, owners) ?: return hold()) }
        if (apply) {
            if (candidates.any { Files.isSymbolicLink(it.path) || Files.readString(it.path) != it.text }) return hold()
            for ((item, edits) in plans) {
                val revised = StringBuilder(item.text)
                for ((at, change) in edits.toSortedMap(reverseOrder()))
                    revised.replace(at, at + change.before.length, change.after)
                output.writeString(item.path, revised.toString())
            }
        }
        val changes = plans.flatMap { it.second.toSortedMap().values }
        return PassResult(name, changes, acceptedMatches = changes.map { it.ruleId })
    }

    // Match the production source roots handled by the decoded owner census.
    // A second generated caller or an authored override is not migrated here.
    private fun census(project: Path, java: Path, count: Int): Set<String>? {
        val generated = project.resolve("src/generated/java")
        val src = project.resolve("src")
        val unknown = try {
            Files.walk(src).use { paths ->
                paths.anyMatch { p ->
                    if (p.startsWith(src.resolve("test")) || p.startsWith(src.resolve("main/resources")) ||
                        p.startsWith(src.resolve("generated/resources"))) return@anyMatch false
                    Files.isSymbolicLink(p) || when (p.fileName.toString().substringAfterLast('.', "")) {
                        "java" -> !p.startsWith(java) && !p.startsWith(generated)
                        "kt", "kts", "scala", "groovy", "class" -> true
                        else -> false
                    }
                }
            }
        } catch (_: Exception) {
            return null
        }
        if (unknown) return null

        var calls = 0
        val uses = mutableSetOf<String>()
        val owners = sourceOwnersWithCallbackUses(project, java, null, uses) { unit ->
            require(unit.imports.none { it.isStatic && !it.isAsterisk && it.name.identifier.javaLookupKey() in hooks })
            require(unit.findAll(MethodDeclaration::class.java).none { it.nameAsString.javaLookupKey() in hooks })
            for (site in unit.findAll(MethodCallExpr::class.java)) {
                val method = site.nameAsString.javaLookupKey()
                if (method in hooks) require(site.arguments.isEmpty())
                if (method in reads) calls++
            }
        }?.mapTo(mutableSetOf()) { it.javaLookupKey() } ?: return null
        if (calls != count || uses.any { it in hooks } || receivers.any { sourceOwnsQualifiedType(owners, it) })
            return null
        return owners
    }

    private fun loopElement(loop: ForEachStmt, site: MethodCallExpr, key: String): Boolean {
        // The element's scope is the body only. A same-named field in the
        // iterable, or in an adjacent statement, does not denote this element.
        var use: Node = site
        while (use.parentNode.orElse(null) !== loop) use = use.parentNode.orElse(null) ?: return false
        if (use !== loop.body) return false
        for (assignment in loop.body.findAll(AssignExpr::class.java)) {
            var target = assignment.target
            while (target is EnclosedExpr) target = target.inner
            if (target is NameExpr && target.nameAsString.javaLookupKey() == key) return false
        }
        return true
    }

    // A local's declared class fixes the dispatch just as a formal parameter
    // does. Do not inline its initializer or move a read across a branch.
    private fun declaredReceiver(method: MethodDeclaration, site: MethodCallExpr, key: String): Boolean {
        val parameters = method.findAll(Parameter::class.java).filter { it.nameAsString.javaLookupKey() == key }
        val locals = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString.javaLookupKey() == key }
        val receiver = if (locals.isEmpty()) {
            val arg = parameters.singleOrNull() ?: return false
            if (method.parameters.none { it === arg } || arg.nameAsString != key || arg.isVarArgs) return false
            arg.type
        } else {
            val local = locals.singleOrNull() ?: return false
            if (parameters.isNotEmpty() || local.nameAsString != key) return false
            val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
            if (declaration.variables.singleOrNull() !== local) return false
            val enclosing = declaration.parentNode.orElse(null)
            if (enclosing is ForEachStmt) {
                if (local.initializer.isPresent || enclosing.variable !== declaration ||
                    !loopElement(enclosing, site, key)) return false
            } else {
                if (!declaration.isFinal || local.initializer.isEmpty) return false
                val statement = enclosing as? ExpressionStmt ?: return false
                val body = method.body.orElse(null) ?: return false
                if (statement.expression !== declaration || statement.parentNode.orElse(null) !== body) return false
                // Compare statement identities, not text or line numbers. A preceding
                // read may still denote a field, even on the very same line.
                var use: Node = site
                while (use.parentNode.orElse(null) !== body) use = use.parentNode.orElse(null) ?: return false
                val start = body.statements.indexOfFirst { it === statement }
                if (start < 0 || body.statements.indexOfFirst { it === use } <= start) return false
            }
            local.type
        }
        val type = receiver as? ClassOrInterfaceType ?: return false
        return type.scope.isEmpty && type.typeArguments.isEmpty && type.nameAsString == "ItemStack"
    }

    private fun fieldReceiver(owner: ClassOrInterfaceDeclaration, read: FieldAccessExpr): Boolean {
        // Unlike a bare name, this.field still denotes the field when the
        // method has a same-named parameter. Never infer a field via its initializer.
        val self = read.scope as? ThisExpr ?: return false
        val key = read.nameAsString
        if (!owner.isFinal || self.typeName.isPresent || read.typeArguments.isPresent ||
            key.javaLookupKey() != key) return false
        val slot = owner.fields.flatMap { it.variables }.singleOrNull { it.nameAsString.javaLookupKey() == key }
            ?: return false
        val field = slot.parentNode.orElse(null) as? FieldDeclaration ?: return false
        if (field.parentNode.orElse(null) !== owner || field.variables.singleOrNull() !== slot ||
            !field.isPrivate || !field.isFinal || field.isStatic || field.isVolatile || slot.nameAsString != key)
            return false
        val type = slot.type as? ClassOrInterfaceType ?: return false
        return type.scope.isEmpty && type.typeArguments.isEmpty && type.nameAsString == "ItemStack"
    }

    private fun plan(item: Candidate, owners: Set<String>): Map<Int, Change>? {
        val unit = item.unit
        if (unit.imports.any { it.isStatic || it.isAsterisk } ||
            unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == "ItemStack" }?.nameAsString != stack ||
            !unambiguousRoot(unit, item.text, owners, "net", true) ||
            unit.findAll(AnnotationExpr::class.java).isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            unit.findAll(LambdaExpr::class.java).isNotEmpty()) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.typeParameters.isNotEmpty() || owner.extendedTypes.isNotEmpty() ||
            owner.implementedTypes.isNotEmpty() || owner.nameAsString.javaLookupKey() == "ItemStack") return null

        val offsets = mutableListOf(0)
        item.text.forEachIndexed { index, ch -> if (ch == '\n') offsets += index + 1 }
        val edits = mutableMapOf<Int, Change>()
        for (site in item.sites) {
            if (site.typeArguments.isPresent) return null
            var parent = site.parentNode.orElse(null)
            while (parent != null && parent !is MethodDeclaration) parent = parent.parentNode.orElse(null)
            val method = parent as? MethodDeclaration ?: return null
            if (method.parentNode.orElse(null) !== owner || method.typeParameters.isNotEmpty()) return null
            when (val read = site.scope.orElse(null)) {
                is NameExpr -> {
                    val key = read.nameAsString.javaLookupKey()
                    if (!method.isStatic || key != read.nameAsString ||
                        method.findAll(TypePatternExpr::class.java).any { it.nameAsString.javaLookupKey() == key } ||
                        !declaredReceiver(method, site, key)) return null
                }
                is FieldAccessExpr -> if (method.isStatic || !fieldReceiver(owner, read)) return null
                else -> return null
            }
            val pos = site.name.begin.orElse(null) ?: return null
            val at = (offsets.getOrNull(pos.line - 1) ?: return null) + pos.column - 1
            val before = site.nameAsString
            val role = reads[before] ?: return null
            if (at < 0 || at in edits || !item.text.startsWith(before, at)) return null
            edits[at] = Change(item.path, pos.line, role.description, before, role.target, Confidence.HIGH, role.rule)
        }
        return edits
    }
}
