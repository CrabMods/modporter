package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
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
    fun plan(project: Path, roots: List<Path>, read: (Path) -> String): Plan {
        val lists = roots.distinct().map { it.resolve(value("sourceList")) }.filter { it.isRegularFile() }
        if (lists.isEmpty()) return Plan()
        require(lists.size == 1) { "Global loot lists in several resource roots need their pack override order proved: $lists" }
        val source = lists.single()
        val root = roots.distinct().single { it.resolve(value("sourceList")) == source }
        require(root == project.resolve("src/main/resources")) {
            "Generated global loot lists need datagen priority transport before their cache can be regenerated: $source"
        }
        rejectGenerators(project)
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
        val updates = linkedMapOf<Path, String>()
        val moves = linkedMapOf<Path, Path>()
        val archive = root.resolve(value("archiveList"))
        require(!archive.exists()) { "Archived global loot source already exists: $archive" }
        moves[source] = archive
        val default = contract.getValue("defaultPriority").jsonPrimitive.int
        val priorities = entries.mapIndexed { index, id -> id to Math.addExact(default, entries.size - index - 1) }.toMap()
        for ((index, file) in selected.withIndex()) {
            val json = Json.parseToJsonElement(read(file)).jsonObject
            require("priority" !in json) { "Authored priority conflicts with source global loot ordering: $file" }
            require(json["type"]?.jsonPrimitive?.isString == true) { "Global loot definition has no registered codec id: $file" }
            updates[file] = Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(json + ("priority" to JsonPrimitive(priorities.getValue(entries[index]))))) + "\n"
        }
        for (file in definitions.filter { it !in selected }) {
            val target = root.resolve(value("disabledRoot")).resolve("$mod/${directory.relativize(file).toString().replace('\\', '/')}")
            require(!target.exists()) { "Inactive global loot archive already exists: $target" }
            moves[file] = target
        }
        return Plan(updates, moves, listOf(ReportNote("Global loot modifiers",
            "The source append-only list selects ${entries.size} $mod modifiers in this order: ${entries.joinToString()}. " +
                "Native 26.1.2 priorities ${priorities.entries.joinToString { "${it.key}=${it.value}" }} preserve this contribution's order; " +
                "other mods follow the native priority model. The original list and ${definitions.size - selected.size} unselected definitions " +
                "are retained under META-INF/modporter outside active data discovery.")))
    }

    /** Until source provider output ids are bound, regenerating a provider's default priorities would undo this plan. */
    private fun rejectGenerators(project: Path) {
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
        for (type in types.filter { it.nameAsString in providers }) require(type.findAll(MethodCallExpr::class.java).none {
            it.nameAsString == "add" && (it.scope.isEmpty || it.scope.orElseThrow().toString() in setOf("this", "super"))
        }) { "Global loot provider ${type.nameAsString} emits data and needs source-id-bound datagen priority transport" }
    }
}
