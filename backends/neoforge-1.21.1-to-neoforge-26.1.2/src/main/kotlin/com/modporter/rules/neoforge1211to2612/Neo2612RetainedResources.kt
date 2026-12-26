// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Keep input data that native datagen can purge. An authored or regenerated resource takes precedence. */
internal object Neo2612RetainedResources {
    const val RULE = "neo2612-retained-datagen-data"
    const val ROOT = "src/modporter-retained/resources"
    private const val GENERATED = "src/generated/resources"
    private const val MAIN = "src/main/resources"
    private const val MARKER = "// ModPorter: retain input data when the target data generator has no replacement."

    data class Plan(val moves: Map<Path, Path>, val build: Path, val script: String)

    fun plan(project: Path, read: (Path) -> String): Plan? {
        val generated = project.resolve(GENERATED)
        val retained = project.resolve(ROOT)
        val data = generated.resolve("data")
        val moves = linkedMapOf<Path, Path>()
        val pendingTags = ArrayDeque<String>()
        // Also read the already moved definitions when a previous write stopped partway through the relocation.
        for (root in listOf(generated, retained)) {
            val rootData = root.resolve("data")
            if (!rootData.isDirectory()) continue
            for (namespace in rootData.listDirectoryEntries().filter { it.isDirectory() }.sorted()) {
                for (file in jsonFiles(namespace.resolve("enchantment"))) {
                    val enchantment = Json.parseToJsonElement(file.readText()) as? JsonObject
                        ?: throw IllegalArgumentException("Enchantment input is not a JSON object: $file")
                    listOf("supported_items", "primary_items").mapNotNullTo(pendingTags) { tagId(enchantment[it]) }
                    if (root == generated) moves[file] = retained.resolve(generated.relativize(file))
                }
                if (root == generated) for (file in jsonFiles(namespace.resolve("tags/enchantment"))) {
                    moves[file] = retained.resolve(generated.relativize(file))
                }
            }
        }
        // A checked-in or preserved pack may refer to a first-hop item tag that its native provider no longer writes.
        val mainData = project.resolve(MAIN).resolve("data")
        if (mainData.isDirectory() && data.isDirectory()) {
            for (namespace in mainData.listDirectoryEntries().filter { it.isDirectory() }.sorted()) {
                for (file in jsonFiles(namespace.resolve("enchantment"))) {
                    val enchantment = Json.parseToJsonElement(read(file)) as? JsonObject
                        ?: throw IllegalArgumentException("Enchantment input is not a JSON object: $file")
                    listOf("supported_items", "primary_items").mapNotNullTo(pendingTags) { tagId(enchantment[it]) }
                }
                for (file in jsonFiles(namespace.resolve("recipe"))) {
                    val recipe = Json.parseToJsonElement(read(file)) as? JsonObject ?: continue
                    Neo2612RecipeData.referencedTags(recipe, includeExternalStandard = true).mapNotNullTo(pendingTags, ::tagId)
                }
            }
        }
        val visited = mutableSetOf<String>()
        while (pendingTags.isNotEmpty()) {
            val tag = pendingTags.removeFirst()
            if (!visited.add(tag)) continue
            val relative = "data/${tag.substringBefore(':')}/tags/item/${tag.substringAfter(':')}.json"
            val source = generated.resolve(relative)
            val destination = retained.resolve(relative)
            val present = listOf(source, destination).firstOrNull { it.isRegularFile() } ?: continue
            val definition = Json.parseToJsonElement(present.readText()) as? JsonObject
                ?: throw IllegalArgumentException("Referenced item tag is not a JSON object: $present")
            val values = definition["values"] as? JsonArray
                ?: throw IllegalArgumentException("Referenced item tag has no values list: $present")
            values.mapNotNullTo(pendingTags) { value -> tagId(if (value is JsonObject) value["id"] else value) }
            if (present == source) moves[source] = destination
        }
        if (moves.isEmpty() && !retained.isDirectory()) return null

        val build = listOf(project.resolve("build.gradle"), project.resolve("build.gradle.kts")).filter { it.isRegularFile() }.singleOrNull()
            ?: throw IllegalArgumentException("Retained resources need one Gradle build file: $project")
        val script = read(build)
        if (MARKER in script) {
            // A rerun can see output from a new native data run. The checked-in fallback stays the frozen input.
            return Plan(emptyMap(), build, script)
        }
        require(moves.all { (_, to) -> !to.exists() }) { "A retained datagen resource already exists: $retained" }
        return Plan(moves, build, script.trimEnd() + "\n\n" + MARKER + "\n" + wiring(build.extension == "kts") + "\n")
    }

    private fun jsonFiles(directory: Path): List<Path> = if (!directory.isDirectory()) emptyList() else
        Files.walk(directory).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }

    private fun tagId(value: JsonElement?): String? {
        val text = (value as? JsonPrimitive)?.takeIf { it.isString && it.content.startsWith('#') }?.content?.removePrefix("#") ?: return null
        val id = if (':' in text) text else "minecraft:$text"
        val namespace = id.substringBefore(':')
        val segments = id.substringAfter(':').split('/')
        require(id.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) && namespace !in setOf(".", "..") && segments.none { it in setOf("", ".", "..") }) {
            "Unsupported retained item tag key: $text"
        }
        return id
    }

    private fun wiring(kotlin: Boolean): String = if (kotlin) """
        tasks.named<org.gradle.language.jvm.tasks.ProcessResources>("processResources") {
            val generatedResources = layout.projectDirectory.dir("$GENERATED")
            val authoredResources = layout.projectDirectory.dir("$MAIN")
            from(layout.projectDirectory.dir("$ROOT")) {
                includeEmptyDirs = false
                eachFile {
                    if (generatedResources.file(path).asFile.isFile || authoredResources.file(path).asFile.isFile) exclude()
                }
            }
        }
    """.trimIndent() else """
        tasks.named('processResources', org.gradle.language.jvm.tasks.ProcessResources) {
            def generatedResources = layout.projectDirectory.dir('$GENERATED')
            def authoredResources = layout.projectDirectory.dir('$MAIN')
            from(layout.projectDirectory.dir('$ROOT')) {
                includeEmptyDirs = false
                eachFile { details ->
                    if (generatedResources.file(details.path).asFile.isFile() || authoredResources.file(details.path).asFile.isFile()) {
                        details.exclude()
                    }
                }
            }
        }
    """.trimIndent()
}
