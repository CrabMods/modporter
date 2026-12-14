package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Retains the old nullable humanoid armor contract under Forge's new client hook. */
internal class ForgeArmorItemExtensions : Pass {
    private var output = ProjectCopy.PortOutput()

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput) = also { it.output = files }

    override val name = "Forge nullable humanoid armor hook"
    override val order = 16
    private val old = "net.minecraftforge.client.IItemRenderProperties"
    private val next = "net.minecraftforge.client.extensions.common.IClientItemExtensions"
    private val oldSimple = old.substringAfterLast('.')
    private val nextSimple = next.substringAfterLast('.')
    private val nativeTypes = mapOf(
        "Consumer" to "java.util.function.Consumer",
        "HumanoidModel" to "net.minecraft.client.model.HumanoidModel",
        "LivingEntity" to "net.minecraft.world.entity.LivingEntity",
        "ItemStack" to "net.minecraft.world.item.ItemStack",
        "EquipmentSlot" to "net.minecraft.world.entity.EquipmentSlot",
    )
    private val model = "HumanoidModel<?>"
    private val arguments = listOf("LivingEntity", "ItemStack", "EquipmentSlot", model)
    private data class Edit(val start: Int, val end: Int, val value: String)
    private class Refusal(val reason: String) : IllegalArgumentException() {
        constructor() : this("armor hook has an unproven callback or result shape")
    }
    private fun requireShape(ok: Boolean) { if (!ok) throw Refusal() }

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parents = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parents.last()
        if (parents.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val declarations = lazy(LazyThreadSafetyMode.NONE) { sourceDeclaredOwners(project, java) }
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (old !in text || "getArmorModel" !in text) continue
                try {
                    val itemBases = mutableSetOf<String>()
                    val (edits, receipt) = plan(text, file, java, parser, itemBases)
                    if (edits.isNotEmpty()) {
                        val owners = declarations.value
                        val why = when {
                            owners == null -> "armor source-owner census unavailable"
                            next in owners -> "project declares $next"
                            old in owners -> "project declares $old"
                            else -> itemBases.firstOrNull { it in owners }?.let { "project declares $it" }
                        }
                        if (why != null) {
                            skipped += "${project.relativize(file)}: $why; armor import left unchanged"
                            continue
                        }
                    }
                    if (apply && edits.isNotEmpty()) output.writeString(file, edits.sortedByDescending(Edit::start).fold(text) {
                        source, edit -> source.replaceRange(edit.start, edit.end, edit.value)
                    })
                    changes.addAll(receipt)
                } catch (refusal: Refusal) {
                    skipped += "${project.relativize(file)}: ${refusal.reason}"
                }
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }

    private fun nativeItemBase(
        owner: ClassOrInterfaceDeclaration, unit: CompilationUnit, java: Path, parser: JavaParser,
        visited: Set<String> = emptySet(),
    ): String? {
        if (owner.isInterface || owner.extendedTypes.size != 1) return null
        val base = owner.extendedTypes.single()
        if (base.scope.isPresent || unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == base.nameAsString })
            return null
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == base.nameAsString }
        if (imports.size > 1) return null
        val sourceName = imports.singleOrNull()?.nameAsString ?:
            unit.packageDeclaration.orElse(null)?.nameAsString?.let { "$it.${base.nameAsString}" } ?: return null
        if (sourceName in setOf("net.minecraft.world.item.Item", "net.minecraft.world.item.ArmorItem")) return sourceName
        if (sourceName in visited || visited.size >= 8) return null
        val parent = java.resolve(sourceName.replace('.', '/') + ".java")
        if (!Files.isRegularFile(parent, NOFOLLOW_LINKS) || (java.relativize(parent).toList().runningFold(java) { dir, step ->
                dir.resolve(step)
            }).any(Files::isSymbolicLink)) return null
        val parsed = parser.parse(Files.readString(parent))
        if (!parsed.isSuccessful) return null
        val parentUnit = parsed.result.orElseThrow()
        if (parentUnit.packageDeclaration.orElse(null)?.nameAsString != sourceName.substringBeforeLast('.')) return null
        val parentType = parentUnit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
            .singleOrNull { it.nameAsString == base.nameAsString } ?: return null
        if (parentType.methods.any { it.nameAsString == "initializeClient" }) return null
        return nativeItemBase(parentType, parentUnit, java, parser, visited + sourceName)
    }

    private fun freshLocal(stem: String, identifiers: Set<String>): String {
        var name = stem
        var suffix = 0
        while (name in identifiers) name = stem + (++suffix)
        return name
    }

    // Ignore grouping for inspection only. Keep the exact return text for the edit.
    private fun withoutParentheses(expression: Expression): Expression {
        var current = expression
        while (current is EnclosedExpr) current = current.inner
        return current
    }

    private fun plan(
        text: String, file: Path, java: Path, parser: JavaParser, itemBases: MutableSet<String>,
    ): Pair<List<Edit>, List<Change>> {
        requireShape(!Regex("\\r(?!\\n)").containsMatchIn(text))
        val parsed = parser.parse(text)
        requireShape(parsed.isSuccessful)
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
        val imp = imports[oldSimple]?.singleOrNull()?.takeIf { it.nameAsString == old }
            ?: return emptyList<Edit>() to emptyList()
        val typeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        val allNames = unit.findAll(SimpleName::class.java)
        // Reserve declarations and references, including those captured in nested scopes.
        val identifiers = allNames.mapTo(mutableSetOf()) { it.identifier.javaLookupKey() }
        if (Regex("""\\u+[0-9a-fA-F]{4}""").containsMatchIn(text)) {
            // Use the compiler's lexical view only for name freshness, not edit offsets.
            val decoded = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setPreprocessUnicodeEscapes(true)).parse(text)
            requireShape(decoded.isSuccessful)
            decoded.result.orElseThrow().findAll(SimpleName::class.java).mapTo(identifiers) { it.identifier.javaLookupKey() }
        }
        val entryFallbackName = freshLocal("modporterArmorEntryFallback", identifiers)
        val resultName = freshLocal("modporterArmorResult", identifiers)
        requireShape(oldSimple !in typeNames && imports[nextSimple].isNullOrEmpty() && allNames.none { it.identifier == nextSimple })
        requireShape(nativeTypes.all { (simple, qualified) ->
            simple !in typeNames && imports[simple]?.singleOrNull()?.nameAsString == qualified
        })
        fun lineStart(p: Position): Int {
            var start = 0
            repeat(p.line - 1) { start = text.indexOf('\n', start) + 1 }
            return start
        }
        fun offset(p: Position) = lineStart(p) + p.column - 1
        fun edit(node: Node, value: String): Edit {
            val r = node.range.orElseThrow()
            return Edit(offset(r.begin), offset(r.end) + 1, value)
        }
        val edits = mutableListOf(edit(imp.name, next))
        val receipts = mutableListOf<Change>()
        for (registration in unit.findAll(MethodDeclaration::class.java)) {
            val param = registration.parameters.singleOrNull() ?: continue
            val consumer = param.type as? ClassOrInterfaceType ?: continue
            val oldType = consumer.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: continue
            if (registration.nameAsString != "initializeClient" || consumer.nameWithScope != "Consumer" ||
                oldType.nameWithScope != oldSimple) continue
            val owner = registration.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: throw Refusal()
            requireShape(registration.isPublic && !registration.isStatic && registration.type.isVoidType &&
                !param.isVarArgs && registration.annotations.any { it.nameAsString == "Override" })
            val itemBase = nativeItemBase(owner, unit, java, parser) ?: throw Refusal()
            val statement = registration.body.orElse(null)?.statements?.singleOrNull() as? ExpressionStmt ?: throw Refusal()
            val accept = statement.expression as? MethodCallExpr ?: throw Refusal()
            val receiver = accept.scope.orElse(null) as? NameExpr ?: throw Refusal()
            val registrationArg = accept.arguments.singleOrNull() as? ObjectCreationExpr ?: throw Refusal()
            requireShape(receiver.nameAsString == param.nameAsString && accept.nameAsString == "accept" &&
                registrationArg.type.nameWithScope == oldSimple && registrationArg.arguments.isEmpty())
            val hook = registrationArg.anonymousClassBody.orElse(null)?.singleOrNull() as? MethodDeclaration ?: throw Refusal()
            requireShape(hook.nameAsString == "getArmorModel" && hook.typeAsString == model &&
                hook.parameters.map { it.typeAsString } == arguments && hook.isPublic && !hook.isStatic &&
                hook.annotations.any { it.nameAsString == "Override" })
            val exit = hook.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: throw Refusal()
            val expression = exit.expression.orElse(null) ?: throw Refusal()
            requireShape(expression.findAll(MethodCallExpr::class.java).none { it.nameAsString in setOf("getArmorModel", "getBaseArmorModel") })
            // A helper may retain the old callback. Renaming a reference would expose the
            // renderer's fallback to callers that could previously observe a raw null.
            var call = withoutParentheses(expression) as? MethodCallExpr
            while (call != null) {
                for (argument in call.arguments) {
                    val arg = withoutParentheses(argument)
                    if (arg !is MethodReferenceExpr || arg.identifier != "getArmorModel" || arg.typeArguments.isPresent) continue
                    val self = withoutParentheses(arg.scope) as? ThisExpr ?: continue
                    if (!self.typeName.isPresent) {
                        throw Refusal("this::getArmorModel can expose the original null result; armor hook left unchanged")
                    }
                }
                // Follow only calls in the receiver chain, not nested argument or anonymous class bodies.
                val callReceiver = call.scope.orElse(null) ?: break
                call = withoutParentheses(callReceiver) as? MethodCallExpr
            }
            val before = exit.begin.orElseThrow()
            val from = offset(before)
            val after = offset(exit.end.orElseThrow()) + 1
            requireShape(text.startsWith("return", from) && text.getOrNull(after - 1) == ';')
            val indent = text.substring(lineStart(before), from)
            val eol = if ("\r\n" in text) "\r\n" else "\n"
            val join = if (indent.all { it == ' ' || it == '\t' }) eol + indent else " "
            val fallback = hook.parameters.last().nameAsString

            // Only the terminal base of a matched hook matters, not unrelated item classes in the project.
            itemBases += itemBase
            edits += edit(oldType.name, nextSimple)
            edits += edit(registrationArg.type.name, nextSimple)
            edits += edit(hook.name, "getHumanoidArmorModel")
            // The original renderer retains the entry model even if the callback reassigns its parameter.
            edits += Edit(from, from + "return".length,
                "final $model $entryFallbackName = $fallback;$join" + "final $model $resultName =")
            edits += Edit(after, after, "${join}return $resultName == null ? $entryFallbackName : $resultName;")
            receipts += Change(file, hook.name.begin.orElseThrow().line, "Use the native humanoid hook while retaining the old null fallback",
                "getArmorModel", "getHumanoidArmorModel with original fallback", Confidence.MEDIUM, "forge-humanoid-armor-fallback")
        }
        if (receipts.isEmpty()) return emptyList<Edit>() to emptyList()
        requireShape(allNames.filter { it.identifier == oldSimple }.all { token ->
            val start = offset(token.begin.orElseThrow())
            edits.any { start in it.start until it.end }
        })
        return edits to receipts
    }
}
