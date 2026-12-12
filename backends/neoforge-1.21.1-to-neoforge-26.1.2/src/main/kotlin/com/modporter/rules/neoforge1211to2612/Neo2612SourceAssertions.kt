package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.SourceMask
import java.nio.file.Path
import kotlin.io.path.readText

/** Source-based JUnit contracts must follow the same API moves as their subject.
 * Only translate an exact positive probe of a uniquely identified source file.
 * Neither the assertion nor its inputs, expected arguments or task selection change. */
internal object Neo2612SourceAssertions {
    private val markers = listOf("LightTexture.FULL_BRIGHT", "Sheets\\\\.translucentCullBlockSheet",
        ".renderItem(", ".getLong(", "new CustomModelData(", "ResourceLocation ")
    private val bridge = Regex("""com\.modporter\.generated\.[\w$]+\.v2612\.client\.model\.LegacyRenderTypes\.translucentCullBlockSheet\(\)""")

    fun plan(project: Path, parser: JavaParser, inputs: Map<Path, Pair<String, CompilationUnit>>,
             updates: MutableMap<Path, String>, changes: MutableList<Change>) {
        val root = project.toAbsolutePath().normalize()
        val main = root.resolve("src/main/java")
        for (test in Neo2612SourceSets.javaFiles(root.resolve("src/test/java"))) {
            val text = updates[test] ?: test.readText()
            if (!text.contains("assertTrue(") || "org.junit.jupiter" !in text || markers.none(text::contains)) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElseThrow()
            val offsets = mutableListOf(0)
            text.forEachIndexed { i, c -> if (c == '\n') offsets.add(i + 1) }
            val replacements = sortedMapOf<Int, Pair<Int, String>>()
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (!method.getAnnotationByName("Test").isPresent) continue
                val locals = method.findAll(VariableDeclarator::class.java)
                val fields = method.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                    .orElse(null)?.fields.orEmpty().flatMap { it.variables }
                for (assertion in method.findAll(MethodCallExpr::class.java)) {
                    if (assertion.nameAsString != "assertTrue" || assertion.arguments.isEmpty()) continue
                    val check = assertion.getArgument(0) as? MethodCallExpr ?: continue
                    val (variable, literal) = probe(check, fields, unit) ?: continue
                    val local = locals.singleOrNull { it.nameAsString == variable } ?: continue
                    if (method.findAll(AssignExpr::class.java).any { it.target.toString() == variable }) continue
                    val read = local.initializer.orElse(null) as? MethodCallExpr ?: continue
                    if (read.nameAsString !in setOf("readSource", "readJava", "read") || read.arguments.size != 1) continue
                    val path = subject(read.getArgument(0), fields) ?: continue
                    val source = if (path.startsWith("src/main/java/")) root.resolve(path) else
                        inputs.keys.singleOrNull { it.startsWith(main) && it.endsWith(path) } ?: continue
                    if (!source.startsWith(main) || source.normalize() != source) continue
                    val original = inputs[source]?.first ?: continue
                    val target = updates[source] ?: continue
                    val translation = translate(literal.asString(), original, target, check.nameAsString == "find") ?: continue
                    val range = literal.range.orElse(null) ?: continue
                    if (range.begin.line != range.end.line) continue
                    val start = offsets[range.begin.line - 1] + range.begin.column - 1
                    val end = offsets[range.end.line - 1] + range.end.column
                    if (text.substring(start, end) != literal.toString()) continue
                    val result = StringLiteralExpr().setString(translation).toString()
                    if (replacements.put(start, end to result) == null) {
                        changes += Change(test, range.begin.line, "Follow the migrated API in a source assertion for ${root.relativize(source)}",
                            literal.toString(), result, Confidence.MEDIUM, "neo2612-source-assertion")
                    }
                }
            }
            if (replacements.isNotEmpty()) {
                val out = StringBuilder(text)
                replacements.entries.reversed().forEach { (start, edit) -> out.replace(start, edit.first, edit.second) }
                updates[test] = out.toString()
            }
        }
    }

    private fun subject(argument: Expression, fields: List<VariableDeclarator>): String? {
        if (argument is StringLiteralExpr) return argument.asString().takeIf {
            it.endsWith(".java") && it.matches(Regex("""[\w/$]+\.java"""))
        }
        if (argument !is NameExpr) return null
        val constant = fields.singleOrNull { it.nameAsString == argument.nameAsString &&
            it.parentNode.orElse(null).let { field -> field is com.github.javaparser.ast.body.FieldDeclaration && field.isFinal && field.isStatic } }
        val path = constant?.initializer?.orElse(null) as? MethodCallExpr ?: return null
        if (path.scope.orElse(null).toString() + "." + path.nameAsString !in setOf("Paths.get", "Path.of") ||
            path.arguments.any { it !is StringLiteralExpr }) return null
        return path.arguments.joinToString("/") { it.asStringLiteralExpr().asString() }.takeIf {
            it.startsWith("src/main/java/") && it.matches(Regex("""[\w/$]+\.java"""))
        }
    }

    private fun probe(check: MethodCallExpr, fields: List<VariableDeclarator>, unit: CompilationUnit): Pair<String, StringLiteralExpr>? {
        if (check.nameAsString == "contains" && check.arguments.size == 1) {
            val local = check.scope.orElse(null) as? NameExpr ?: return null
            return local.nameAsString to (check.getArgument(0) as? StringLiteralExpr ?: return null)
        }
        if (check.nameAsString != "find" || check.arguments.isNotEmpty()) return null
        val match = check.scope.orElse(null) as? MethodCallExpr ?: return null
        if (match.nameAsString != "matcher" || match.arguments.size != 1) return null
        val local = match.getArgument(0) as? NameExpr ?: return null
        val pattern = match.scope.orElse(null) as? NameExpr ?: return null
        if (unit.findAll(NameExpr::class.java).count { it.nameAsString == pattern.nameAsString } != 1) return null
        val compile = fields.singleOrNull { it.nameAsString == pattern.nameAsString }?.initializer?.orElse(null) as? MethodCallExpr ?: return null
        if (compile.scope.orElse(null).toString() != "Pattern" || compile.nameAsString != "compile" || compile.arguments.size != 1) return null
        return local.nameAsString to (compile.getArgument(0) as? StringLiteralExpr ?: return null)
    }

    private fun translate(value: String, before: String, after: String, pattern: Boolean): String? {
        if (pattern) {
            if (value != """Sheets\.translucentCullBlockSheet\(\)""" ||
                "import net.minecraft.client.renderer.Sheets;" !in before ||
                "Sheets.translucentCullBlockSheet()" !in SourceMask.mask(before)) return null
            val actual = bridge.find(SourceMask.mask(after))?.value ?: return null
            return Regex.escape(actual)
        }
        if (value.isBlank() || value !in SourceMask.mask(before)) return null
        val expected = when {
            value == "LightTexture.FULL_BRIGHT" && "import net.minecraft.client.renderer.LightTexture;" in before ->
                "net.minecraft.util.LightCoordsUtil.FULL_BRIGHT"
            value.matches(Regex("""\w+\.renderItem\(.+\)""")) && "import net.minecraft.client.gui.GuiGraphics;" in before ->
                value.replaceFirst(".renderItem(", ".item(")
            value.matches(Regex("""\w+\.getLong\(\w+\)""")) && "import net.minecraft.nbt.CompoundTag;" in before ->
                value.dropLast(1).replace(".getLong(", ".getLongOr(") + ", 0L)"
            value.matches(Regex("""new CustomModelData\(\w+\.\w+\(\)\)""")) && "import net.minecraft.world.item.component.CustomModelData;" in before ->
                "new CustomModelData(java.util.List.of((float) ${value.removePrefix("new CustomModelData(").dropLast(1)}), java.util.List.of(), java.util.List.of(), java.util.List.of())"
            value.startsWith("public ") && "ResourceLocation " in value && "import net.minecraft.resources.ResourceLocation;" in before ->
                value.replace(Regex("""\bResourceLocation\b"""), "Identifier")
            else -> return null
        }
        val code = SourceMask.mask(after)
        return expected.takeIf { it in code && value !in code }
    }
}
