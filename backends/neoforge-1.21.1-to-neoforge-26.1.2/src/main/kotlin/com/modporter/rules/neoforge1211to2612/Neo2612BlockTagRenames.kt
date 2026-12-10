package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** One semantic block-tag rename binds its Java field, literal registry key and data-pack contributions. */
internal object Neo2612BlockTagRenames {
    const val RULE = "neo2612-block-tag-renames"
    private data class Rename(val owner: String, val sourceField: String, val targetField: String, val sourceId: String, val targetId: String)
    private val renames: List<Rename> by lazy {
        val data = Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/block-tag-renames.json"))
            .bufferedReader().use { it.readText() }).jsonObject
        require(data.getValue("from").jsonPrimitive.content == "neoforge@1.21.1" && data.getValue("to").jsonPrimitive.content == "neoforge@26.1.2")
        data.getValue("tags").jsonArray.map { node -> node.jsonObject.let { r ->
            fun text(key: String) = r.getValue(key).jsonPrimitive.content
            Rename(text("owner"), text("sourceField"), text("targetField"), text("sourceId"), text("targetId"))
        } }
    }
    val names: List<String> get() = renames.map { it.owner } + "net.minecraft.tags.TagKey"

    fun plan(unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val changed = linkedSetOf<Rename>()
        for (field in unit.findAll(FieldAccessExpr::class.java).filter { f -> renames.any { it.sourceField == f.nameAsString } }) {
            val declaration = Neo2612Resolution.field(field, types)
            if (!declaration.isField) continue
            val rule = renames.singleOrNull { it.sourceField == field.nameAsString && it.owner == declaration.asField().declaringType().qualifiedName } ?: continue
            // Keeping the receiver also keeps evaluation of a static field qualifier expressed through an instance.
            actions += field to { field.setName(rule.targetField) };changed += rule
        }
        for (name in unit.findAll(NameExpr::class.java).filter { n -> renames.any { it.sourceField == n.nameAsString } }) {
            val declaration = runCatching { name.resolve() }.getOrNull()?.takeIf { it.isField } ?: continue
            val rule = renames.singleOrNull { it.sourceField == name.nameAsString && it.owner == declaration.asField().declaringType().qualifiedName } ?: continue
            require(!JavaParserFactory.getContext(name, types).solveSymbol("net").isSolved) { "Block tag owner package is shadowed by a source value: $name" }
            actions += name to { name.replace(StaticJavaParser.parseExpression("${rule.owner}.${rule.targetField}")) };changed += rule
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            val scope = (reference.scope as? TypeExpr)?.type as? ClassOrInterfaceType ?: continue
            val candidates = renames.filter { it.sourceField == scope.nameAsString }
            if (candidates.isEmpty() || scope.scope.isEmpty) continue
            val prefix = scope.scope.orElseThrow().toString()
            val context = JavaParserFactory.getContext(reference, types)
            if (context.solveSymbol(prefix.substringBefore('.')).isSolved) continue
            val owner = context.solveType(prefix)
            val rule = if (owner.isSolved) candidates.singleOrNull { it.owner == owner.correspondingDeclaration.qualifiedName } else null
            if (rule == null) continue
            actions += reference to { reference.setScope(StaticJavaParser.parseExpression("$prefix.${rule.targetField}")) };changed += rule
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "create" && it.arguments.size == 2 }) {
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != "net.minecraft.tags.TagKey") continue
            val registry = call.getArgument(0) as? FieldAccessExpr ?: continue
            val field = Neo2612Resolution.field(registry, types)
            if (!field.isField || field.name != "BLOCK" || field.asField().declaringType().qualifiedName != "net.minecraft.core.registries.Registries") continue
            val id = call.getArgument(1) as? MethodCallExpr ?: continue
            if (Neo2612Resolution.method(id, types).declaringType().qualifiedName != "net.minecraft.resources.ResourceLocation") continue
            val literals = id.arguments.map { it as? StringLiteralExpr }
            val source = when {
                id.nameAsString == "fromNamespaceAndPath" && literals.size == 2 && literals.all { it != null } -> "${literals[0]!!.asString()}:${literals[1]!!.asString()}"
                id.nameAsString in setOf("parse", "withDefaultNamespace") && literals.size == 1 && literals[0] != null -> literals[0]!!.asString().let { if (':' in it) it else "minecraft:$it" }
                else -> continue
            }
            val rule = renames.singleOrNull { it.sourceId == source } ?: continue
            actions += id to {
                if (id.nameAsString == "fromNamespaceAndPath") {
                    literals[0]!!.setValue(rule.targetId.substringBefore(':'));literals[1]!!.setValue(rule.targetId.substringAfter(':'))
                } else literals[0]!!.setValue(if (id.nameAsString == "withDefaultNamespace") rule.targetId.substringAfter(':') else rule.targetId)
            }
        }
        for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk }) {
            val rule = changed.singleOrNull { imported.nameAsString == "${it.owner}.${it.sourceField}" } ?: continue
            actions += imported to { imported.remove() }
        }
        return actions
    }

    fun resources(roots: List<Path>, read: (Path) -> String, update: (Path, String) -> Unit, move: (Path, Path) -> Unit): List<ReportNote> {
        val notes = mutableListOf<ReportNote>()
        val json = Json { prettyPrint = true }
        fun tagged(value: JsonElement): JsonElement = when (value) {
            is JsonPrimitive -> renames.singleOrNull { value.isString && value.content in setOf("#${it.sourceId}", if (it.sourceId.startsWith("minecraft:")) "#${it.sourceId.substringAfter(':')}" else "#${it.sourceId}") }?.let { JsonPrimitive("#${it.targetId}") } ?: value
            is JsonObject -> JsonObject(value.mapValues { (key, child) -> if (key == "id") tagged(child) else child })
            else -> value
        }
        fun predicates(value: JsonElement): JsonElement = when (value) {
            is JsonArray -> JsonArray(value.map(::predicates))
            is JsonObject -> {
                val blockTag = (value["type"] as? JsonPrimitive)?.content in setOf("matching_block_tag", "minecraft:matching_block_tag")
                JsonObject(value.mapValues { (key, child) ->
                    if (blockTag && key == "tag" && child is JsonPrimitive) renames.singleOrNull { it.sourceId == child.content.let { id -> if (':' in id) id else "minecraft:$id" } }?.let { JsonPrimitive(it.targetId) } ?: child
                    else predicates(child)
                })
            }
            else -> value
        }
        val definitions = mutableMapOf<String, Pair<Path, Boolean>>()
        for (root in roots.distinctBy { it.toAbsolutePath().normalize() }) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            val files = Files.walk(data).use { stream -> stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }
            for (file in files) {
                val relative = data.relativize(file).toString().replace('\\', '/')
                val namespace = relative.substringBefore('/')
                val path = relative.substringAfter('/')
                val isBlockTag = path.startsWith("tags/block/")
                val id = if (isBlockTag) "$namespace:${path.removePrefix("tags/block/").removeSuffix(".json")}" else null
                val rename = renames.singleOrNull { it.sourceId == id }
                if (id != null) {
                    val targetId = rename?.targetId ?: id
                    val previous = definitions.put(targetId, file to (rename != null))
                    require(previous == null || !(previous.second || rename != null)) {
                        "Renamed block tag definitions collide across resource roots: ${previous?.first} and $file"
                    }
                }
                val text = read(file)
                // Unknown data directories can contain application JSON that Minecraft does not parse at all.
                // A tag rename must not make unrelated files pass a new JSON parser gate.
                if (rename == null && renames.none { text.contains(it.sourceId) || it.sourceId.startsWith("minecraft:") && text.contains(it.sourceId.substringAfter(':')) }) continue
                val original = Json.parseToJsonElement(text)
                var after = predicates(original)
                if (isBlockTag && after is JsonObject && after["values"] is JsonArray) {
                    after = JsonObject(after + ("values" to JsonArray(after.getValue("values").jsonArray.map(::tagged))))
                }
                if (rename != null) {
                    val target = data.resolve(rename.targetId.substringBefore(':')).resolve("tags/block/${rename.targetId.substringAfter(':')}.json")
                    require(!target.exists()) { "Renamed block tag conflicts with an existing definition: $target" }
                    require(file.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize()) && target.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize())) { "Block tag rename leaves its resource root" }
                    move(file, target);update(target, json.encodeToString(JsonElement.serializer(), after) + "\n")
                    notes += ReportNote("Block tags", "${rename.sourceId} -> ${rename.targetId}: moved this pack's definition with its replace flag and values; the target vanilla tag keeps all 16 source-version blocks and adds pale_moss_block")
                } else if (after != original) update(file, json.encodeToString(JsonElement.serializer(), after) + "\n")
            }
        }
        return notes
    }
}
