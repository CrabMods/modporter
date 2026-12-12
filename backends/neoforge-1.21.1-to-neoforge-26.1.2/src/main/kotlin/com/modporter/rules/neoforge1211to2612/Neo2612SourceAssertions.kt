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
        ".renderItem(", ".getLong(", "new CustomModelData(", "ResourceLocation ", "CycleButton.builder(",
        "timeoutTicks = ", "batch = ", "\"overrides\"")
    private val bridge = Regex("""com\.modporter\.generated\.[\w$]+\.v2612\.client\.model\.LegacyRenderTypes\.translucentCullBlockSheet\(\)""")

    fun plan(project: Path, parser: JavaParser, inputs: Map<Path, Pair<String, CompilationUnit>>,
             updates: MutableMap<Path, String>, changes: MutableList<Change>) {
        val root = project.toAbsolutePath().normalize()
        val main = root.resolve("src/main/java")
        for (test in Neo2612SourceSets.javaFiles(root.resolve("src/test/java"))) {
            val text = updates[test] ?: test.readText()
            if ("org.junit.jupiter" !in text || markers.none(text::contains)) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElseThrow()
            val offsets = mutableListOf(0)
            text.forEachIndexed { i, c -> if (c == '\n') offsets.add(i + 1) }
            val replacements = sortedMapOf<Int, Pair<Int, String>>()
            fun edit(node: com.github.javaparser.ast.Node, after: String, description: String) {
                val range = node.range.orElse(null) ?: return
                val start = offsets[range.begin.line - 1] + range.begin.column - 1
                val end = offsets[range.end.line - 1] + range.end.column
                val before = text.substring(start, end)
                if (before != node.toString() || start in replacements) return
                replacements[start] = end to after
                changes += Change(test, range.begin.line, description, before, after, Confidence.MEDIUM, "neo2612-source-assertion")
            }
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (!method.getAnnotationByName("Test").isPresent) continue
                val locals = method.findAll(VariableDeclarator::class.java)
                val fields = method.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                    .orElse(null)?.fields.orEmpty().flatMap { it.variables }
                if (unit.types.size == 1 && method.parentNode.orElse(null) === unit.types.single() &&
                    "modporterReadModelWithOverrides" !in text && "\"overrides\"" in text) {
                    val call = itemDefinitionReader(method, locals, fields)
                    val end = unit.types.single().end.orElse(null)
                    if (call != null && end != null) {
                        val offset = offsets[end.line - 1] + end.column - 1
                        if (text[offset] == '}' && call.toString() in text) {
                            edit(call, call.clone().setName("modporterReadModelWithOverrides").toString(),
                                "Read the target custom model data dispatch for the existing override assertions")
                            replacements[offset] = offset to modelReader
                        }
                    }
                }
                for (assertion in method.findAll(MethodCallExpr::class.java)) {
                    if (assertion.nameAsString == "assertContains" && assertion.arguments.size == 2) {
                        val replacement = gameRegistration(assertion, locals, root, parser, inputs, updates) ?: continue
                        edit(assertion, replacement, "Check the converted GameTest environments and exact test registrations")
                        continue
                    }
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
                    val translation = translate(literal.asString(), original.replace("\r\n", "\n"), target.replace("\r\n", "\n"),
                        check.nameAsString == "find") ?: continue
                    edit(literal, StringLiteralExpr().setString(translation).toString(),
                        "Follow the migrated API in a source assertion for ${root.relativize(source)}")
                }
            }
            if (replacements.isNotEmpty()) {
                val out = StringBuilder(text)
                replacements.entries.reversed().forEach { (start, edit) -> out.replace(start, edit.first, edit.second) }
                updates[test] = out.toString()
            }
        }
    }

    /** A source test for @GameTest attributes now reads the registrar. Derive the timeout, batch,
     * structure and method from the original annotation, and bind the environment variable by id. */
    private fun gameRegistration(assertion: MethodCallExpr, locals: List<VariableDeclarator>, root: Path,
                                 parser: JavaParser, inputs: Map<Path, Pair<String, CompilationUnit>>,
                                 updates: Map<Path, String>): String? {
        val expected = (assertion.getArgument(1) as? StringLiteralExpr)?.asString() ?: return null
        if (!expected.startsWith("timeoutTicks = ") && !expected.startsWith("batch = ")) return null
        val variable = assertion.getArgument(0) as? NameExpr ?: return null
        val reader = locals.singleOrNull { it.nameAsString == variable.nameAsString }?.initializer?.orElse(null) as? MethodCallExpr ?: return null
        if (reader.nameAsString != "read" || reader.arguments.size != 1 || reader.scope.isPresent ||
            assertion.scope.isPresent || assertion.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.ExpressionStmt) return null
        val subject = subject(reader.getArgument(0), emptyList()) ?: return null
        if (!subject.startsWith("src/main/java/")) return null
        val before = inputs[root.resolve(subject)]?.first ?: return null
        if (expected !in before || "import net.minecraft.gametest.framework.GameTest;" !in before) return null
        val unit = parser.parse(before).result.orElse(null) ?: return null
        val registrar = updates.keys.singleOrNull { it.startsWith(root.resolve("src/main/java/com/modporter/generated")) &&
            it.endsWith("v2612/gametest/LegacyGameTests.java") } ?: return null
        val target = updates.getValue(registrar)
        val id = Neo2612ModMetadata.modIdOrNull(root) ?: return null
        val read = reader.clone().setArgument(0, StringLiteralExpr(root.relativize(registrar).toString().replace('\\', '/')))
        val checks = linkedSetOf<String>()
        for (annotation in unit.findAll(NormalAnnotationExpr::class.java)) {
            if (annotation.nameAsString != "GameTest" || annotation.pairs.none { it.toString() == expected }) continue
            val method = annotation.parentNode.orElse(null) as? MethodDeclaration ?: return null
            val fields = (method.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration)?.fields ?: return null
            fun constant(name: String): Expression? {
                val value = annotation.pairs.singleOrNull { it.nameAsString == name }?.value ?: return null
                if (value !is NameExpr) return value
                return fields.filter { it.isStatic && it.isFinal }.flatMap { it.variables }
                    .singleOrNull { it.nameAsString == value.nameAsString }?.initializer?.orElse(null)
            }
            val template = (constant("template") as? StringLiteralExpr)?.asString() ?: return null
            val batch = (constant("batch") as? StringLiteralExpr)?.asString() ?: return null
            val ticks = (constant("timeoutTicks") as? IntegerLiteralExpr)?.value?.replace("_", "")?.toIntOrNull() ?: return null
            val registration = "event.registerEnvironment(net.minecraft.resources.Identifier.parse(\"$id:$batch\"));"
            val binding = Regex("""\b(batch\d+) =\s+""" + Regex.escape(registration)).findAll(target).singleOrNull() ?: return null
            val environment = binding.groupValues[1]
            val row = "test(event, \"$id:${method.nameAsString}\", $environment, \"$id:$template\", $ticks,"
            if (row !in SourceMask.mask(target, literals = false)) return null
            checks += binding.value.replace("\r\n", "\n")
            checks += row
        }
        if (checks.isEmpty()) return null
        return checks.joinToString(";\n        ") { "assertContains($read, ${StringLiteralExpr().setString(it)})" }
    }

    /** Keep the test's independent expected IDs, counts and models. Decode the actual
     * range dispatch into the predicate shape its existing loop consumes. */
    private fun itemDefinitionReader(method: MethodDeclaration, locals: List<VariableDeclarator>,
                                     fields: List<VariableDeclarator>): MethodCallExpr? {
        val body = method.toString()
        if (".get(\"custom_model_data\").getAsInt()" !in body || "\"predicate\"" !in body ||
            "\"model\"" !in body || "\"overrides\"" !in body) return null
        val array = method.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "array" && it.arguments.size == 3 && it.getArgument(1).toString() == "\"overrides\""
        } ?: return null
        val variable = array.getArgument(0) as? NameExpr ?: return null
        if (method.findAll(NameExpr::class.java).count { it.nameAsString == variable.nameAsString } != 1) return null
        val read = locals.singleOrNull { it.nameAsString == variable.nameAsString && it.typeAsString == "JsonObject" }
            ?.initializer?.orElse(null) as? MethodCallExpr ?: return null
        if (read.nameAsString != "readObject" || read.scope.isPresent || read.arguments.size != 1) return null
        val resolve = read.getArgument(0) as? MethodCallExpr ?: return null
        if (resolve.nameAsString != "resolve" || resolve.arguments.size != 1) return null
        val directory = resolve.scope.orElse(null) as? NameExpr ?: return null
        val path = fields.singleOrNull { it.nameAsString == directory.nameAsString && it.typeAsString == "Path" }
            ?.initializer?.orElse(null)?.toString() ?: return null
        if (!path.endsWith(".resolve(\"models\").resolve(\"item\")") || ".resolve(\"assets\")" !in path) return null
        return read
    }

    private val modelReader = """
        |    private static JsonObject modporterReadModelWithOverrides(Path path) throws java.io.IOException {
        |        JsonObject base = readObject(path);
        |        Path namespace = path.getParent().getParent().getParent();
        |        String name = path.getFileName().toString().replaceFirst("\\.json$", "");
        |        String id = namespace.getFileName() + ":" + name;
        |        JsonObject model = readObject(namespace.resolve("items").resolve(path.getFileName())).getAsJsonObject("model");
        |        if (model.get("type").getAsString().equals(namespace.getFileName() + ":modporter_legacy_registered_item")) {
        |            if (!id.equals(model.get("item").getAsString())) throw new AssertionError("Wrong item for " + id);
        |            model = model.getAsJsonObject("model");
        |        }
        |        if (!"minecraft:range_dispatch".equals(model.get("type").getAsString())
        |                || !"minecraft:custom_model_data".equals(model.get("property").getAsString())
        |                || (model.has("index") && model.get("index").getAsBigDecimal().intValueExact() != 0)
        |                || (model.has("scale") && model.get("scale").getAsDouble() != 1.0)) {
        |            throw new AssertionError("Unexpected custom model selector for " + id);
        |        }
        |        JsonArray overrides = new JsonArray();
        |        Integer previous = null;
        |        for (com.google.gson.JsonElement element : model.getAsJsonArray("entries")) {
        |            JsonObject entry = element.getAsJsonObject();
        |            int threshold = entry.get("threshold").getAsBigDecimal().intValueExact();
        |            if (previous != null && previous >= threshold) throw new AssertionError("Unordered thresholds for " + id);
        |            previous = threshold;
        |            JsonObject leaf = entry.getAsJsonObject("model");
        |            if (!"minecraft:model".equals(leaf.get("type").getAsString())) throw new AssertionError("Wrong leaf for " + id);
        |            JsonObject predicate = new JsonObject();
        |            predicate.addProperty("custom_model_data", threshold);
        |            JsonObject row = new JsonObject();
        |            row.add("predicate", predicate);
        |            row.add("model", leaf.get("model"));
        |            overrides.add(row);
        |        }
        |        base.add("overrides", overrides);
        |        return base;
        |    }
        |
    """.trimMargin()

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
            value.matches(Regex("""CycleButton\.builder\(\w+::\w+\)""")) && "import net.minecraft.client.gui.components.CycleButton;" in before -> {
                val chain = Regex(Regex.escape(value) + """(?:\s*\.\w+\([^()]*\))*?\s*\.withInitialValue\((\w+)\)""")
                val initial = chain.findAll(SourceMask.mask(before)).singleOrNull()?.groupValues?.get(1) ?: return null
                value.dropLast(1) + ", $initial)"
            }
            value.startsWith("public ") || value.startsWith("@Nullable\n    public ") -> {
                if ("ResourceLocation " !in value || "import net.minecraft.resources.ResourceLocation;" !in before) return null
                value.replace(Regex("""\bResourceLocation\b"""), "Identifier")
            }
            else -> return null
        }
        val code = SourceMask.mask(after)
        return expected.takeIf { it in code && value !in code }
    }
}
