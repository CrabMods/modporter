// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Static 1.21.1 trim-pattern resources needed by native four-argument smithing-trim datagen calls. */
internal class Neo2612TrimPatternDatagen(private val project: Path, private val units: List<CompilationUnit>) {
    private companion object {
        const val BUILDER = "net.minecraft.data.recipes.SmithingTrimRecipeBuilder"
        const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
        const val CATEGORY = "net.minecraft.data.recipes.RecipeCategory"
        val ID = Regex("[a-z0-9_.-]+:[a-z0-9/._-]+")
        val NAMESPACE = Regex("[a-z0-9_.-]+")
        val FIELDS = setOf("asset_id", "description", "template_item", "decal")
    }

    private data class Pattern(val id: String, val asset: String, val description: String, val decal: Boolean)

    private val module = GradleModLayout.modModule(project)
    private val sourceTypes = units.flatMap { unit ->
        unit.findAll(ClassOrInterfaceDeclaration::class.java).mapNotNull { it.fullyQualifiedName.orElse(null) }
    }.toSet()

    fun bootstrap(): Neo2612DatagenRegistryBootstrap? {
        if (!usesNativeBuilder()) return null
        refuseGeneratedPatterns()
        val patterns = sourcePatterns()
        if (patterns.isEmpty()) return null
        val source = buildString {
            append("    private static void bootstrapTrimPatterns(\n")
            append("            net.minecraft.data.worldgen.BootstrapContext<net.minecraft.world.item.equipment.trim.TrimPattern> context) {\n")
            for (pattern in patterns.sortedBy { it.id }) {
                append("        context.register(\n")
                append("                net.minecraft.resources.ResourceKey.create(\n")
                append("                        net.minecraft.core.registries.Registries.TRIM_PATTERN,\n")
                append("                        net.minecraft.resources.Identifier.parse(${javaString(pattern.id)})),\n")
                append("                new net.minecraft.world.item.equipment.trim.TrimPattern(\n")
                append("                        net.minecraft.resources.Identifier.parse(${javaString(pattern.asset)}),\n")
                append("                        ${pattern.description},\n")
                append("                        ${pattern.decal}));\n")
            }
            append("    }\n")
        }
        return Neo2612DatagenRegistryBootstrap(
            registry = "TRIM_PATTERN",
            method = "bootstrapTrimPatterns",
            source = source,
            notes = listOf(ReportNote(
                "Trim pattern datagen registry",
                "Registered ${patterns.size} source trim pattern${if (patterns.size == 1) "" else "s"} in the shared 26.1.2 datagen lookup " +
                    "(${patterns.sortedBy { it.id }.joinToString { it.id }}); native smithing-trim recipes now serialize real bound holders."
            ))
        )
    }

    private fun usesNativeBuilder(): Boolean = units.any { unit ->
        unit.findAll(MethodCallExpr::class.java).any callLoop@ { call ->
            if (call.nameAsString != "smithingTrim" || call.arguments.size != 4) return@callLoop false
            runCatching {
                val method = call.resolve()
                method.declaringType().qualifiedName == BUILDER && BUILDER !in sourceTypes && method.isStatic &&
                    method.numberOfParams == 4 && method.returnType.describe() == BUILDER &&
                    (0..2).all { method.getParam(it).type.describe() == INGREDIENT } &&
                    method.getParam(3).type.describe() == CATEGORY
            }.getOrDefault(false)
        }
    }

    private fun sourcePatterns(): List<Pattern> {
        val data = module.resolve("src/main/resources/data")
        if (!data.isDirectory()) return emptyList()
        val patterns = linkedMapOf<String, Pattern>()
        val templates = linkedMapOf<String, String>()
        for (namespace in data.listDirectoryEntries().filter { it.isDirectory() }.sorted()) {
            val folder = namespace.resolve("trim_pattern")
            if (!folder.isDirectory()) continue
            require(namespace.name.matches(NAMESPACE)) { "Source trim pattern has an invalid namespace: $namespace" }
            val files = Files.walk(folder).use { stream ->
                stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList()
            }
            for (file in files) {
                val path = folder.relativize(file).invariantSeparatorsPathString.removeSuffix(".json")
                val id = identifier("${namespace.name}:$path", "registry id of $file")
                require(id !in patterns) { "Duplicate source trim pattern $id: $file and its earlier canonical resource" }
                val json = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrElse {
                    throw IllegalArgumentException("Source trim pattern $id is not a JSON object: $file", it)
                }
                val conditions = json.keys.filter { it == "conditions" || it.endsWith(":conditions") }
                require(conditions.isEmpty()) { "Conditional source trim pattern $id cannot be bootstrapped unconditionally: $file" }
                val unknown = json.keys - FIELDS
                require(unknown.isEmpty()) { "Source trim pattern $id has unsupported fields ${unknown.sorted()}: $file" }
                val template = identifier(literal(json, "template_item", id, file), "template_item of $id")
                val asset = identifier(literal(json, "asset_id", id, file), "asset_id of $id")
                val description = component(json["description"], id, file)
                val decal = boolean(json["decal"], id, file)
                val earlier = templates.putIfAbsent(template, id)
                require(earlier == null) { "Duplicate source trim pattern template_item $template belongs to both $earlier and $id" }
                patterns[id] = Pattern(id, asset, description, decal)
            }
        }
        return patterns.values.toList()
    }

    private fun refuseGeneratedPatterns() {
        val roots = (listOf(module.resolve("src/generated/resources")) + Neo2612CarriedOutputs.roots(project)).distinct()
        val conflicts = roots.flatMap { root ->
            val data = root.resolve("data")
            if (!data.isDirectory()) emptyList() else Files.walk(data).use { stream ->
                stream.filter { file ->
                    file.isRegularFile() && file.extension == "json" && data.relativize(file).let { relative ->
                        relative.nameCount >= 3 && relative.getName(1).toString() == "trim_pattern"
                    }
                }.sorted().toList()
            }
        }
        require(conflicts.isEmpty()) {
            "Generated or carried trim pattern resources cannot supply the immutable source bootstrap: ${conflicts.joinToString()}"
        }
    }

    private fun literal(json: JsonObject, field: String, id: String, file: Path): String {
        val value = json[field] as? JsonPrimitive
        require(value != null && value.isString) { "Source trim pattern $id has no literal $field: $file" }
        return value.content
    }

    private fun component(value: JsonElement?, id: String, file: Path): String = when (value) {
        is JsonPrimitive -> {
            require(value.isString) { "Source trim pattern $id has an unsupported description: $file" }
            "net.minecraft.network.chat.Component.literal(${javaString(value.content)})"
        }
        is JsonObject -> {
            require(value.size == 1) { "Source trim pattern $id has an unsupported description: $file" }
            val (kind, text) = value.entries.single()
            val literal = text as? JsonPrimitive
            require(kind in setOf("text", "translate") && literal != null && literal.isString) {
                "Source trim pattern $id has an unsupported description: $file"
            }
            val method = if (kind == "translate") "translatable" else "literal"
            "net.minecraft.network.chat.Component.$method(${javaString(literal.content)})"
        }
        else -> throw IllegalArgumentException("Source trim pattern $id has no supported description: $file")
    }

    private fun boolean(value: JsonElement?, id: String, file: Path): Boolean {
        if (value == null) return false
        val primitive = value as? JsonPrimitive
        require(primitive != null && !primitive.isString && primitive.booleanOrNull != null) {
            "Source trim pattern $id has a non-boolean decal: $file"
        }
        return primitive.boolean
    }

    private fun identifier(value: String, where: String): String {
        val result = if (':' in value) value else "minecraft:$value"
        require(result.matches(ID)) { "Source trim pattern has an invalid identifier for $where: $value" }
        return result
    }

    private fun javaString(value: String) = StringLiteralExpr().setString(value).toString()
}
