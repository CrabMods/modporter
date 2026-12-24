package com.modporter.rules.forge1201to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList

/**
 * Emits generated 1.19.2 JSON / Java / AccessTransformer entries recorded during TypedApiPass,
 * partitions client-only mixins into `"client"` in `*.mixins.json`, and validates that no
 * Forge 1.20.1-only imports survive migration.
 */
internal class Forge1201ToForge1192ValidationPass(
    private val sdkContext: Forge1201BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.20.1 -> 1.19.2 validation & generated JSON/AT emitter"
    override val order = 40
    override val registeredRuleIds = setOf(
        RULE_EMIT_GENERATED_JSON,
        RULE_EMIT_COMPAT_JAVA,
        RULE_EMIT_ACCESS_TRANSFORMER,
        RULE_MIXIN_CLIENT_SPLIT,
        RULE_REMOVED_1201_API_CHECK,
    )

    companion object {
        const val RULE_EMIT_GENERATED_JSON = "forge1201-1192.emit-generated-json"
        const val RULE_EMIT_COMPAT_JAVA = "forge1201-1192.emit-compat-java"
        const val RULE_EMIT_ACCESS_TRANSFORMER = "forge1201-1192.emit-access-transformer"
        const val RULE_MIXIN_CLIENT_SPLIT = "forge1201-1192.mixin-client-split"
        const val RULE_REMOVED_1201_API_CHECK = "forge1201-1192.removed-1201-api-check"
        private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }

        private val FORBIDDEN_1201_IMPORTS = setOf(
            "net.minecraft.world.level.material.MapColor",
            "net.minecraft.client.gui.GuiGraphics",
            "net.minecraft.client.gui.components.Renderable",
            "net.minecraft.world.level.storage.loot.predicates.AnyOfCondition",
            "net.minecraft.core.registries.BuiltInRegistries",
            "net.minecraft.core.registries.Registries",
            "net.minecraft.world.item.ItemDisplayContext",
            "net.minecraft.world.item.CreativeModeTabs",
            "net.minecraftforge.event.BuildCreativeModeTabContentsEvent",
            "net.minecraft.client.gui.components.Tooltip",
            "net.minecraft.data.PackOutput",
            "net.minecraft.data.loot.BlockLootSubProvider",
            "net.minecraft.data.loot.LootTableSubProvider",
            "net.minecraft.data.recipes.RecipeCategory",
            "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer",
            "net.minecraft.world.item.crafting.CraftingBookCategory",
            "net.minecraft.world.level.chunk.ChunkGeneratorStructureState",
            "net.minecraftforge.common.extensions.IForgeTransformation",
            "net.minecraft.client.telemetry.ClientTelemetryManager",
            "net.minecraft.client.resources.model.AtlasSet",
            "org.joml.Matrix3f",
            "org.joml.Matrix4f",
            "org.joml.Quaternionf",
            "org.joml.Vector3d",
            "org.joml.Vector3f",
            "org.joml.Vector4f",
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val accepted = mutableListOf<String>()
        val resRoots = Forge1201BackportJavaLayout.resourceRoots(project)
        val primaryRes = resRoots.firstOrNull()

        val emissions = sdkContext.generatedJson(project)
        if (primaryRes != null) {
            for (em in emissions) {
                val dest = primaryRes.resolve(em.relPath)
                val before = if (Files.isRegularFile(dest)) Files.readString(dest, UTF_8) else ""
                val isTagJson = em.relPath.startsWith("data/") && "/tags/" in em.relPath
                val finalBody = if (isTagJson && before.isNotBlank()) {
                    mergeTagJson(before, em.jsonBody) ?: continue
                } else {
                    em.jsonBody
                }
                if (before == finalBody) continue
                if (apply) {
                    Files.createDirectories(dest.parent)
                    Files.writeString(dest, finalBody, UTF_8)
                }
                changes += Change(dest, 1, em.description, before, finalBody.trim(), Confidence.HIGH, RULE_EMIT_GENERATED_JSON)
            }
        }

        val javaEmissions = sdkContext.generatedJava(project)
        val primaryJavaRoot = Forge1201BackportJavaLayout.sourceRoots(project, includeTests = false, resources = false)
            .firstOrNull()?.let { project.resolve(it) }
        if (javaEmissions.isNotEmpty() && primaryJavaRoot != null) {
            for (em in javaEmissions) {
                val dest = primaryJavaRoot.resolve(em.relPath)
                val before = if (Files.isRegularFile(dest)) Files.readString(dest, UTF_8) else ""
                if (before == em.javaSource) continue
                if (apply) {
                    Files.createDirectories(dest.parent)
                    Files.writeString(dest, em.javaSource, UTF_8)
                }
                changes += Change(dest, 1, em.description, before, em.javaSource.trim(), Confidence.HIGH, RULE_EMIT_COMPAT_JAVA)
            }
        }

        val atEntries = sdkContext.atEntries(project)
        if (atEntries.isNotEmpty() && primaryRes != null) {
            val atFile = primaryRes.resolve("META-INF/accesstransformer.cfg")
            val before = if (Files.isRegularFile(atFile)) Files.readString(atFile, UTF_8) else ""
            val existingLines = before.lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
            val added = atEntries.filter { it.trim() !in existingLines }
            if (added.isNotEmpty()) {
                val merged = (before.lines().filter { it.isNotBlank() } + added).joinToString("\n") + "\n"
                if (apply) {
                    Files.createDirectories(atFile.parent)
                    Files.writeString(atFile, merged, UTF_8)
                    ensureAccessTransformerEnabledInGradle(project)
                }
                changes += Change(atFile, 1, "Append ${added.size} Forge 1.19.2 AccessTransformer entry(ies)",
                    before.trim(), merged.trim(), Confidence.HIGH, RULE_EMIT_ACCESS_TRANSFORMER)
            }
        }

        pruneRemovedMixins(project, resRoots, apply, changes)

        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        )
        var anyForbidden = false
        for (file in Forge1201BackportJavaLayout.javaFiles(project, includeTests = false)) {
            val text = Forge1201BackportJavaLayout.readUtf8(file)
            val cu = runCatching { parser.parse(text).result.orElse(null) }.getOrNull() ?: continue
            for (imp in cu.imports) {
                val name = imp.nameAsString
                if (name in FORBIDDEN_1201_IMPORTS) {
                    anyForbidden = true
                    errors += "Remaining 1.20.1-only import '$name' in ${project.relativize(file)}:${imp.begin.map { it.line }.orElse(1)}"
                }
            }
        }
        if (!anyForbidden) {
            accepted += RULE_REMOVED_1201_API_CHECK
        }

        return PassResult(name, changes, errors, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }

    private fun mergeTagJson(existingText: String, incomingText: String): String? {
        val existingObj = runCatching { prettyJson.parseToJsonElement(existingText) as? JsonObject }.getOrNull() ?: return null
        val incomingObj = runCatching { prettyJson.parseToJsonElement(incomingText) as? JsonObject }.getOrNull() ?: return null
        val replaceFlag = (existingObj["replace"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
        if (replaceFlag == true) return null
        val existingValues = (existingObj["values"] as? JsonArray)?.toList() ?: emptyList()
        val incomingValues = (incomingObj["values"] as? JsonArray)?.toList() ?: emptyList()
        val mergedValues = existingValues.toMutableList()
        var added = false
        for (item in incomingValues) {
            if (item !in mergedValues) {
                mergedValues += item
                added = true
            }
        }
        if (!added) return null
        val merged = LinkedHashMap<String, JsonElement>(existingObj)
        merged["values"] = JsonArray(mergedValues)
        return prettyJson.encodeToString(JsonElement.serializer(), JsonObject(merged)) + "\n"
    }

    private fun pruneRemovedMixins(project: Path, resRoots: List<Path>, apply: Boolean, changes: MutableList<Change>) {
        val pruned = sdkContext.prunedMixins(project)
        if (pruned.isEmpty()) return
        for (root in resRoots) {
            val jsonFiles = Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".mixins.json") }.toList()
            }
            for (cfgFile in jsonFiles) {
                val before = Files.readString(cfgFile, UTF_8)
                val obj = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: continue
                val pkg = (obj["package"] as? JsonPrimitive)?.content ?: continue
                val updatedMap = LinkedHashMap<String, JsonElement>(obj)
                var removedCount = 0
                for (key in listOf("mixins", "client", "server")) {
                    val arr = (obj[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: continue
                    val kept = arr.filter { entry ->
                        val drop = "$pkg.$entry" in pruned
                        if (drop) removedCount++
                        !drop
                    }
                    updatedMap[key] = buildJsonArray { kept.forEach { add(JsonPrimitive(it)) } }
                }
                if (removedCount == 0) continue
                val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updatedMap)) + "\n"
                if (apply) Files.writeString(cfgFile, after, UTF_8)
                changes += Change(cfgFile, 1, "Prune $removedCount removed Mixin entry(ies) from ${cfgFile.fileName}",
                    before.trim(), after.trim(), Confidence.HIGH, RULE_MIXIN_CLIENT_SPLIT)
            }
        }
    }

    private fun ensureAccessTransformerEnabledInGradle(project: Path) {
        val modRoot = Forge1201BackportJavaLayout.forgeModuleRoot(project)
        val buildGradle = modRoot.resolve("build.gradle")
        if (!Files.isRegularFile(buildGradle)) return
        val content = Files.readString(buildGradle, UTF_8)
        val mainAtRef = "src/main/resources/META-INF/accesstransformer.cfg"
        val uncommented = content.lineSequence().filter { !it.trimStart().startsWith("//") }.joinToString("\n")
        if (mainAtRef in uncommented) return
        val uncommentedListRe = Regex("""(?m)^([ \t]*accessTransformers\s*=\s*\[)([^\]]*)(\])""")
        val listMatch = uncommentedListRe.find(content)
        if (listMatch != null && !listMatch.value.trimStart().startsWith("//")) {
            val inner = listMatch.groupValues[2].trim()
            val updatedInner = if (inner.isEmpty()) "file('$mainAtRef')" else "$inner, file('$mainAtRef')"
            val updated = content.replaceRange(listMatch.range, "${listMatch.groupValues[1]}$updatedInner${listMatch.groupValues[3]}")
            Files.writeString(buildGradle, updated, UTF_8)
            return
        }
        val singleMatch = Regex("""(?m)^([ \t]*)accessTransformer\s*=\s*(.+)$""").findAll(content)
            .firstOrNull { !it.value.trimStart().startsWith("//") }
        if (singleMatch != null) {
            val indent = singleMatch.groupValues[1]
            val existing = singleMatch.groupValues[2].trim()
            val updated = content.replaceRange(singleMatch.range, "${indent}accessTransformers = [$existing, file('$mainAtRef')]")
            Files.writeString(buildGradle, updated, UTF_8)
            return
        }
        val mcIdx = Regex("""(?m)^\s*minecraft\s*\{""").find(content)?.range?.last ?: return
        val inserted = buildString {
            append(content, 0, mcIdx + 1)
            append("\n    accessTransformer = file('$mainAtRef')")
            append(content, mcIdx + 1, content.length)
        }
        Files.writeString(buildGradle, inserted, UTF_8)
    }
}
