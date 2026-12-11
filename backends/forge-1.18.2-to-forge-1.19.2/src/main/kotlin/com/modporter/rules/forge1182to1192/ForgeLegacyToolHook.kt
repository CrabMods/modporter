package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Adapts only exact native ancestry, restoring old override-first and hoe-fallback behavior. */
internal class ForgeLegacyToolHook(private val separatelyProved: Boolean = false) : Pass {
    override val name = "Forge legacy tool-action context hook"
    override val order = 25
    override val registeredRuleIds = setOf("forge-legacy-tool-action-context")
    private val replacement = "com.modporter.compat.forge1192.toolaction.LegacyToolHooks"
    private val methodName = "getToolModifiedState"
    private val parameterTypes = linkedMapOf(
        "BlockState" to "net.minecraft.world.level.block.state.BlockState",
        "Level" to "net.minecraft.world.level.Level",
        "BlockPos" to "net.minecraft.core.BlockPos",
        "Player" to "net.minecraft.world.entity.player.Player",
        "ItemStack" to "net.minecraft.world.item.ItemStack",
        "ToolAction" to "net.minecraftforge.common.ToolAction",
    )
    private val nativeParent = "net.minecraft.world.level.block.RotatedPillarBlock"
    private data class Edit(val start: Int, val end: Int, val value: String)
    data class Plan(val file: Path, val before: String, val text: String, val changes: List<Change>)

    override fun analyze(projectDir: Path) = inspect(projectDir)
    override fun apply(projectDir: Path) = inspect(projectDir)

    private fun inspect(project: Path): PassResult {
        if (separatelyProved) return PassResult(name, emptyList())
        val plans = runCatching { candidates(project) }.getOrElse {
            return unmodified(it.message ?: "Unverified legacy-tool source layout")
        }
        // Do not embed a per-project copy: two ordinary Forge modules containing
        // this package fail during JPMS resolution, even when its classes match.
        return PassResult(name, emptyList(), refusals = plans.map { candidate ->
            RuleRefusal("forge-legacy-tool-action-context", candidate.file, candidate.changes.first().line,
                "Legacy tool context requires one verified shared Forge runtime; no per-mod helper was emitted")
        })
    }

    fun candidates(project: Path): List<Plan> {
        val roots = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val root = roots.last()
        require(roots.none(Files::isSymbolicLink)) { "Java source root is linked" }
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return emptyList()
        val helper = root.resolve(replacement.replace('.', '/') + ".java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val plans = mutableListOf<Plan>()
        Files.walk(root).use { files ->
            for (file in files.sorted().toList()) {
                if (file == helper || !file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (nativeParent !in text || methodName !in text || Regex("\\r(?!\\n)").containsMatchIn(text)) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful) continue
                val unit = parsed.result.orElseThrow()
                val known = parameterTypes.values + nativeParent
                val simple = known.map { it.substringAfterLast('.') }.toSet() + setOf("Override", "SuppressWarnings", "com", "net")
                val typeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                if (typeNames.any { it in simple } || unit.imports.any { it.isStatic || it.isAsterisk ||
                        it.name.identifier in setOf("Override", "SuppressWarnings", "com", "net", "LegacyToolHooks") }) continue
                val imports = unit.imports.groupBy { it.name.identifier }
                if (unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == "com" } ||
                    unit.findAll(Parameter::class.java).any { it.nameAsString == "com" }) continue
                if (known.any { imports[it.substringAfterLast('.')]?.singleOrNull()?.nameAsString != it }) continue
                val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
                if (owner.isInterface || owner.implementedTypes.isNotEmpty() || owner.typeParameters.isNotEmpty() ||
                    owner.extendedTypes.singleOrNull()?.nameWithScope != "RotatedPillarBlock" ||
                    owner.findAll(MethodReferenceExpr::class.java).any { it.identifier == methodName }) continue
                val method = owner.methods.singleOrNull { it.nameAsString == methodName } ?: continue
                if (!method.isPublic || method.isStatic || method.isSynchronized || method.typeAsString != "BlockState" ||
                    method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty() ||
                    method.parameters.map { it.typeAsString } != parameterTypes.keys.toList() ||
                    method.parameters.any { it.isVarArgs || !it.annotations.isEmpty() }) continue
                if (method.annotations.any { it.nameAsString !in setOf("SuppressWarnings", "Override", "Nullable") } ||
                    (method.annotations.any { it.nameAsString == "Nullable" } &&
                        (imports["Nullable"]?.singleOrNull()?.nameAsString != "javax.annotation.Nullable" || "Nullable" in typeNames)))
                    continue
                val annotation = method.annotations.singleOrNull { it.nameAsString == "Override" } as? MarkerAnnotationExpr ?: continue
                val body = method.body.orElse(null) ?: continue
                val tail = body.statements.lastOrNull() as? ReturnStmt ?: continue
                val base = tail.expression.orElse(null) as? MethodCallExpr ?: continue
                val access = base.scope.orElse(null) as? SuperExpr ?: continue
                val params = method.parameters.map { it.nameAsString }
                if (access.typeName.isPresent || base.nameAsString != methodName || base.typeArguments.isPresent ||
                    base.arguments.map { (it as? NameExpr)?.nameAsString } != params ||
                    body.findAll(MethodCallExpr::class.java).count { it.nameAsString == methodName } != 1) continue

                fun line(p: Int): Int {
                    var start = 0
                    repeat(p - 1) { start = text.indexOf('\n', start) + 1 }
                    return start
                }
                fun edit(node: Node, replacement: String): Edit? {
                    val span = node.range.orElseThrow()
                    val begin = line(span.begin.line) + span.begin.column - 1
                    val end = line(span.end.line) + span.end.column
                    val previous = text.substring(begin, end)
                    if ("/*" in previous || "//" in previous) return null
                    return Edit(begin, end, replacement)
                }
                val beginning = method.begin.orElseThrow()
                val start = line(beginning.line)
                val indent = text.substring(start, start + beginning.column - 1)
                if (indent.any { it != ' ' && it != '\t' }) continue
                val eol = if ("\r\n" in text) "\r\n" else "\n"
                val modern = listOf(
                    "@java.lang.Override",
                    "public BlockState $methodName(BlockState state, net.minecraft.world.item.context.UseOnContext context, ToolAction action, boolean simulate) {",
                    "  return $replacement.invoke(state, context, action, simulate, this::$methodName);",
                    "}",
                    "",
                ).joinToString(eol) { if (it.isEmpty()) "" else indent + it } + eol
                val tokenRemoval = edit(annotation, "") ?: continue
                val annotationLine = line(annotation.begin.orElseThrow().line)
                val following = text.indexOf('\n', tokenRemoval.end)
                val removeAnnotation = if (following >= 0 &&
                    text.substring(annotationLine, following).trim() == "@Override") {
                    Edit(annotationLine, following + 1, "")
                } else tokenRemoval
                val replaced = edit(base, "$replacement.defaultAction(${params[0]}, ${params[4]}, ${params[5]})") ?: continue
                val plan = listOf(Edit(start, start, modern), removeAnnotation, replaced)
                val after = plan.sortedWith(compareByDescending<Edit> { it.start }.thenByDescending { it.end }).fold(text) { before, edit ->
                    before.replaceRange(edit.start, edit.end, edit.value)
                }
                plans += Plan(file, text, after, listOf(
                    Change(file, beginning.line, "Bridge the new context to the original virtual override",
                        methodName, "$methodName with old context and fallback", Confidence.MEDIUM, "forge-legacy-tool-action-context"),
                    Change(file, base.begin.orElseThrow().line, "Retain the old superclass action before the hoe fallback",
                        "super.$methodName", "$replacement.defaultAction", Confidence.MEDIUM, "forge-legacy-tool-default-action"),
                ))
            }
        }
        return plans
    }

    private fun unmodified(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))

}
