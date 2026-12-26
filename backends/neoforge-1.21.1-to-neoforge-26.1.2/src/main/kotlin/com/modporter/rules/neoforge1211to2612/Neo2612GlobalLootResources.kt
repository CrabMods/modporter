package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** A static source-owned GLM selection becomes native priorities; unselected definitions stay inactive. */
internal object Neo2612GlobalLootResources {
    const val RULE = "neo2612-global-loot-modifier-priorities"
    data class Plan(val updates: Map<Path, String> = emptyMap(), val moves: Map<Path, Path> = emptyMap(), val notes: List<ReportNote> = emptyList())
    private val contract by lazy {
        Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/loot-modifier-priorities.json"))
            .bufferedReader().use { it.readText() }).jsonObject
    }
    private fun value(key: String) = contract.getValue(key).jsonPrimitive.content

    /** Maps `"<mod>:<name>"` from a valid source `global_loot_modifiers.json` to its deterministic descending priority, or null. */
    fun selectionPriorities(project: Path): Map<String, Int>? {
        val mainRoot = project.resolve("src/main/resources")
        val generatedRoot = project.resolve("src/generated/resources")
        val lists = listOf(mainRoot, generatedRoot).map { it.resolve(value("sourceList")) }.filter { it.isRegularFile() }
        if (lists.size != 1) return null
        val source = lists.single()
        val mod = Neo2612ModMetadata.modIdOrNull(project) ?: return null
        val document = runCatching { Json.parseToJsonElement(source.readText()).jsonObject }.getOrNull() ?: return null
        if (document.keys != setOf("replace", "entries") || document["replace"] != JsonPrimitive(false)) return null
        val entries = (document["entries"] as? JsonArray)?.map {
            (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null
        } ?: return null
        if (entries.distinct().size != entries.size) return null
        if (entries.any { id -> id.substringBefore(':', "") != mod || !id.substringAfter(':').split('/').all { s -> s !in setOf("", ".", "..") && s.matches(Regex("[a-z0-9_.-]+")) } }) return null
        val default = contract.getValue("defaultPriority").jsonPrimitive.int
        return entries.mapIndexed { index, id -> id to Math.addExact(default, entries.size - index - 1) }.toMap()
    }

    fun plan(project: Path, roots: List<Path>, read: (Path) -> String): Plan {
        val lists = roots.distinct().map { it.resolve(value("sourceList")) }.filter { it.isRegularFile() }
        if (lists.isEmpty()) return Plan()
        require(lists.size == 1) { "Global loot lists in several resource roots need their pack override order proved: $lists" }
        val source = lists.single()
        val root = roots.distinct().single { it.resolve(value("sourceList")) == source }
        val mainRoot = project.resolve("src/main/resources")
        val generatedRoot = project.resolve("src/generated/resources")
        require(root == mainRoot || root == generatedRoot) {
            "Generated global loot lists need datagen priority transport before their cache can be regenerated: $source"
        }
        val providerCalls = collectProviderAddCalls(project)
        if (root == generatedRoot && providerCalls.isEmpty()) {
            throw IllegalArgumentException("Generated global loot lists need datagen priority transport before their cache can be regenerated: $source")
        }
        val mod = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) { "Global loot selection needs a literal owning mod id" }
        val document = Json.parseToJsonElement(read(source)).jsonObject
        require(document.keys == setOf("replace", "entries") && document["replace"] == JsonPrimitive(false)) {
            "Global loot list needs an append-only source-owned selection; replace/extra fields need cross-pack transport: $source"
        }
        val entries = (document["entries"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
            ?: throw IllegalArgumentException("Global loot entry is not a literal resource id: $source") }
            ?: throw IllegalArgumentException("Global loot list has no entries array: $source")
        require(entries.distinct().size == entries.size) { "Repeated global loot entries need their source duplicate semantics proved: $source" }
        val directory = root.resolve("data/$mod/loot_modifiers")
        val selected = entries.map { id ->
            require(id.substringBefore(':', "") == mod && id.substringAfter(':').split('/').all { it !in setOf("", ".", "..") && it.matches(Regex("[a-z0-9_.-]+")) }) {
                "Global loot selection reaches a foreign or unsafe id whose ordering cannot be assigned here: $id"
            }
            directory.resolve(id.substringAfter(':') + ".json").also { require(it.isRegularFile()) { "Selected global loot definition is absent: $id" } }
        }
        val definitions = roots.distinct().flatMap { resourceRoot ->
            val data = resourceRoot.resolve("data")
            if (!data.isDirectory()) emptyList() else data.listDirectoryEntries().filter { it.isDirectory() }.flatMap { namespace ->
                val folder = namespace.resolve("loot_modifiers")
                if (!folder.isDirectory()) emptyList() else Files.walk(folder).use { files ->
                    files.filter { it.isRegularFile() && it.extension == "json" && it != source }.toList()
                }
            }
        }
        require(definitions.all { it.startsWith(directory) }) { "Global loot definitions in other namespaces/roots need source pack selection transport" }
        val default = contract.getValue("defaultPriority").jsonPrimitive.int
        val priorities = entries.mapIndexed { index, id -> id to Math.addExact(default, entries.size - index - 1) }.toMap()
        verifyDatagenTransport(providerCalls, mod, priorities, default)
        val updates = linkedMapOf<Path, String>()
        val moves = linkedMapOf<Path, Path>()
        val archive = mainRoot.resolve(value("archiveList"))
        require(!archive.exists()) { "Archived global loot source already exists: $archive" }
        moves[source] = archive
        for ((index, file) in selected.withIndex()) {
            val json = Json.parseToJsonElement(read(file)).jsonObject
            require("priority" !in json) { "Authored priority conflicts with source global loot ordering: $file" }
            require(json["type"]?.jsonPrimitive?.isString == true) { "Global loot definition has no registered codec id: $file" }
            updates[file] = Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(json + ("priority" to JsonPrimitive(priorities.getValue(entries[index]))))) + "\n"
        }
        for (file in definitions.filter { it !in selected }) {
            val target = mainRoot.resolve(value("disabledRoot")).resolve("$mod/${directory.relativize(file).toString().replace('\\', '/')}")
            require(!target.exists()) { "Inactive global loot archive already exists: $target" }
            moves[file] = target
        }
        return Plan(updates, moves, listOf(ReportNote("Global loot modifiers",
            "The source append-only list selects ${entries.size} $mod modifiers in this order: ${entries.joinToString()}. " +
                "Native 26.1.2 priorities ${priorities.entries.joinToString { "${it.key}=${it.value}" }} preserve this contribution's order; " +
                "other mods follow the native priority model. The original list and ${definitions.size - selected.size} unselected definitions " +
                "are retained under META-INF/modporter outside active data discovery.")))
    }

    private fun collectProviderAddCalls(project: Path): List<Pair<ClassOrInterfaceDeclaration, MethodCallExpr>> {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val units = Neo2612SourceSets.conventionalJavaRoots(project).take(1).flatMap { Neo2612SourceSets.javaFiles(it) }
            .map { parser.parse(it.readText()).result.orElseThrow() }
        val types = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        val providers = mutableSetOf<String>()
        var changed: Boolean
        do {
            changed = false
            for (type in types) if (type.extendedTypes.any { parent ->
                    parent.asString() == "net.neoforged.neoforge.common.data.GlobalLootModifierProvider" ||
                        parent.nameAsString in providers || parent.nameAsString == "GlobalLootModifierProvider" && type.findCompilationUnit().orElseThrow().imports.any {
                            it.nameAsString == "net.neoforged.neoforge.common.data.GlobalLootModifierProvider" || it.isAsterisk && it.nameAsString == "net.neoforged.neoforge.common.data"
                        }
                }) changed = providers.add(type.nameAsString) || changed
        } while (changed)
        return types.filter { it.nameAsString in providers }.flatMap { type ->
            type.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "add" && (it.scope.isEmpty || it.scope.orElseThrow().toString() in setOf("this", "super"))
            }.map { type to it }
        }
    }

    /** Verifies source-id-bound datagen priorities match [priorities], or fails closed if a provider can overwrite them. */
    private fun verifyDatagenTransport(
        addCalls: List<Pair<ClassOrInterfaceDeclaration, MethodCallExpr>>,
        mod: String,
        priorities: Map<String, Int>,
        default: Int
    ) {
        if (addCalls.isEmpty()) return
        fun ownReturns(method: MethodDeclaration): List<ReturnStmt> =
            method.findAll(ReturnStmt::class.java).filter {
                it.findAncestor(MethodDeclaration::class.java).orElse(null) === method &&
                    !it.findAncestor(LambdaExpr::class.java).isPresent
            }
        fun isMutated(method: MethodDeclaration, name: String): Boolean =
            method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name } ||
                method.findAll(UnaryExpr::class.java).any {
                    it.operator in setOf(
                        UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
                        UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT
                    ) && (it.expression as? NameExpr)?.nameAsString == name
                }
        fun matchingOverloads(provider: ClassOrInterfaceDeclaration, name: String, argCount: Int): List<MethodDeclaration> {
            val all = provider.getMethodsByName(name)
            val exact = all.filter { m -> m.parameters.none { it.isVarArgs } && m.parameters.size == argCount }
            return if (exact.isNotEmpty()) exact else all.filter { m ->
                m.parameters.lastOrNull()?.isVarArgs == true && argCount >= m.parameters.size - 1
            }
        }
        fun provenPriorityParamIndex(provider: ClassOrInterfaceDeclaration, method: MethodDeclaration, visited: Set<MethodDeclaration>): Int? {
            if (method.body.isEmpty || method in visited) return null
            val rets = ownReturns(method)
            if (rets.isEmpty()) return null
            val nextVisited = visited + method
            val indices = mutableListOf<Int>()
            for (ret in rets) {
                val expr = ret.expression.orElse(null) ?: return null
                val paramName = when (expr) {
                    is ObjectCreationExpr -> (expr.arguments.getOrNull(1) as? NameExpr)?.nameAsString
                    is MethodCallExpr -> if (expr.scope.map { it.isThisExpr || it.toString() == provider.nameAsString }.orElse(true)) {
                        val candidates = matchingOverloads(provider, expr.nameAsString, expr.arguments.size)
                            .filter { it !in nextVisited }
                        if (candidates.isEmpty()) null else {
                            val subIndices = candidates.map { provenPriorityParamIndex(provider, it, nextVisited) ?: return null }.distinct()
                            val calleeIdx = subIndices.singleOrNull() ?: return null
                            (expr.arguments.getOrNull(calleeIdx) as? NameExpr)?.nameAsString
                        }
                    } else null
                    else -> null
                } ?: return null
                val idx = method.parameters.indexOfFirst { it.nameAsString == paramName }
                if (idx < 0 || method.getParameter(idx).type.asString() != "int" || isMutated(method, paramName)) return null
                indices += idx
            }
            return indices.distinct().singleOrNull()
        }
        fun extractPriorityExpr(provider: ClassOrInterfaceDeclaration, expr: Expression): Expression? {
            return when (expr) {
                is ObjectCreationExpr -> expr.arguments.getOrNull(1)
                is MethodCallExpr -> if (expr.scope.map { it.isThisExpr || it.toString() == provider.nameAsString }.orElse(true)) {
                    val candidates = matchingOverloads(provider, expr.nameAsString, expr.arguments.size)
                    if (candidates.isEmpty()) null else {
                        val indices = candidates.map { provenPriorityParamIndex(provider, it, emptySet()) ?: return null }.distinct()
                        val idx = indices.singleOrNull() ?: return null
                        expr.arguments.getOrNull(idx)
                    }
                } else null
                else -> null
            }
        }

        val seenIds = mutableSetOf<String>()
        for ((provider, call) in addCalls) {
            fun fail(): Nothing = throw IllegalArgumentException("Global loot provider ${provider.nameAsString} emits data and needs source-id-bound datagen priority transport")
            val nameExpr = (call.arguments.getOrNull(0) as? com.github.javaparser.ast.expr.StringLiteralExpr) ?: fail()
            val id = "$mod:${nameExpr.asString()}"
            val expected = priorities[id] ?: fail()
            if (!seenIds.add(id)) fail()
            val arg1 = call.arguments.getOrNull(1)?.let { extractPriorityExpr(provider, it) } ?: fail()
            val matches = (arg1 as? com.github.javaparser.ast.expr.IntegerLiteralExpr)?.asNumber()?.toInt() == expected ||
                (expected == default && arg1.toString().endsWith("DEFAULT_PRIORITY"))
            if (!matches) fail()
        }
        if (seenIds != priorities.keys) {
            val firstProvider = addCalls.first().first.nameAsString
            throw IllegalArgumentException("Global loot provider $firstProvider emits data and needs source-id-bound datagen priority transport")
        }
    }
}
