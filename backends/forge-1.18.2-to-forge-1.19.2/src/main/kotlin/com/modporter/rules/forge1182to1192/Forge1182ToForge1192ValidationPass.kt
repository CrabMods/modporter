package com.modporter.rules.forge1182to1192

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
import kotlinx.serialization.json.buildJsonObject
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList

/**
 * Emits generated 1.19.2 datapack JSON / AccessTransformer entries recorded during TypedApiPass,
 * partitions client-only mixins into `"client"` in `*.mixins.json`, and validates that no deleted
 * Forge 1.18.2 APIs remain in Java sources.
 */
internal class Forge1182ToForge1192ValidationPass(
    private val sdkContext: Forge1182SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.19.2 validation & generated datapack/AT emitter"
    override val order = 40
    override val registeredRuleIds = setOf(
        RULE_EMIT_GENERATED_JSON,
        RULE_EMIT_ACCESS_TRANSFORMER,
        RULE_MIXIN_CLIENT_SPLIT,
        RULE_DELETED_1182_API_CHECK,
    )

    companion object {
        const val RULE_EMIT_GENERATED_JSON = "forge1182-1192.emit-generated-json"
        const val RULE_EMIT_ACCESS_TRANSFORMER = "forge1182-1192.emit-access-transformer"
        const val RULE_MIXIN_CLIENT_SPLIT = "forge1182-1192.mixin-client-split"
        const val RULE_DELETED_1182_API_CHECK = "forge1182-1192.deleted-1182-api-check"
        private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }

        private val FORBIDDEN_1182_IMPORTS = setOf(
            "net.minecraft.network.chat.TextComponent",
            "net.minecraft.network.chat.TranslatableComponent",
            "net.minecraft.network.chat.KeybindComponent",
            "net.minecraft.network.chat.SelectorComponent",
            "net.minecraft.network.chat.ScoreComponent",
            "net.minecraft.network.chat.NbtComponent",
            "net.minecraft.network.chat.BaseComponent",
            "net.minecraftforge.event.RegistryEvent",
            "net.minecraftforge.registries.ForgeRegistryEntry",
            "net.minecraftforge.registries.IForgeRegistryEntry",
            "net.minecraftforge.event.world.BiomeLoadingEvent",
            "net.minecraftforge.common.BiomeDictionary",
            "net.minecraftforge.client.ClientRegistry",
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val accepted = mutableListOf<String>()
        val resRoots = Forge1182JavaLayout.resourceRoots(project)
        val primaryRes = resRoots.firstOrNull()

        // 1. Emit generated JSON resources (e.g. data/<modid>/forge/biome_modifier/*.json)
        val emissions = sdkContext.generatedJson(project)
        if (primaryRes != null) {
            for (em in emissions) {
                val dest = primaryRes.resolve(em.relPath)
                val before = if (Files.isRegularFile(dest)) Files.readString(dest, UTF_8) else ""
                if (before == em.jsonBody) continue
                if (apply) {
                    Files.createDirectories(dest.parent)
                    Files.writeString(dest, em.jsonBody, UTF_8)
                }
                changes += Change(
                    file = dest,
                    line = 1,
                    description = em.description,
                    before = before,
                    after = em.jsonBody.trim(),
                    confidence = Confidence.HIGH,
                    ruleId = RULE_EMIT_GENERATED_JSON,
                )
            }
        }

        // 2. Emit AccessTransformer entries into META-INF/accesstransformer.cfg if any were recorded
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
                changes += Change(
                    file = atFile,
                    line = 1,
                    description = "Append ${added.size} Forge 1.19.2 AccessTransformer entry(ies)",
                    before = before.trim(),
                    after = merged.trim(),
                    confidence = Confidence.HIGH,
                    ruleId = RULE_EMIT_ACCESS_TRANSFORMER,
                )
            }
        }

        // 3. Partition client-only Mixins in *.mixins.json into "client" array so Dedicated Server does not load client classes
        partitionClientMixins(project, resRoots, apply, changes)

        // 4. Validate no deleted 1.18.2 imports survived migration
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        )
        var anyForbidden = false
        for (file in Forge1182JavaLayout.javaFiles(project, includeTests = false)) {
            val text = Forge1182JavaLayout.readUtf8(file)
            val cu = runCatching { parser.parse(text).result.orElse(null) }.getOrNull() ?: continue
            for (imp in cu.imports) {
                val name = imp.nameAsString
                if (name in FORBIDDEN_1182_IMPORTS) {
                    anyForbidden = true
                    errors += "Remaining deleted 1.18.2 import '$name' in ${project.relativize(file)}:${imp.begin.map { it.line }.orElse(1)}"
                }
            }
        }
        if (!anyForbidden) {
            accepted += RULE_DELETED_1182_API_CHECK
        }

        return PassResult(
            passName = name,
            changes = changes,
            errors = errors,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun partitionClientMixins(
        project: Path,
        resRoots: List<Path>,
        apply: Boolean,
        changes: MutableList<Change>,
    ) {
        val javaFiles = Forge1182JavaLayout.javaFiles(project, includeTests = false)
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        )
        val clientOnlyMixinFqns = linkedSetOf<String>()
        for (file in javaFiles) {
            val text = Forge1182JavaLayout.readUtf8(file)
            if ("@Mixin" !in text) continue
            val cu = runCatching { parser.parse(text).result.orElse(null) }.getOrNull() ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val hasClientImport = cu.imports.any {
                val n = it.nameAsString
                n.startsWith("net.minecraft.client.") || n.startsWith("net.minecraftforge.client.")
            }
            if (!hasClientImport) continue
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.annotations.any { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }) {
                    val fqn = if (pkg.isNotEmpty()) "$pkg.${td.nameAsString}" else td.nameAsString
                    clientOnlyMixinFqns += fqn
                }
            }
        }
        if (clientOnlyMixinFqns.isEmpty()) return

        for (root in resRoots) {
            val jsonFiles = Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".mixins.json") }.toList()
            }
            for (cfgFile in jsonFiles) {
                val before = Files.readString(cfgFile, UTF_8)
                val obj = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: continue
                val pkg = (obj["package"] as? JsonPrimitive)?.content ?: continue
                val mixinsArr = (obj["mixins"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: continue
                val clientArr = ((obj["client"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()).toMutableList()
                val keptCommon = mutableListOf<String>()
                var moved = 0
                for (entry in mixinsArr) {
                    val full = "$pkg.$entry"
                    if (full in clientOnlyMixinFqns) {
                        if (entry !in clientArr) clientArr += entry
                        moved++
                    } else {
                        keptCommon += entry
                    }
                }
                if (moved == 0) continue
                val updatedMap = LinkedHashMap<String, JsonElement>(obj)
                updatedMap["mixins"] = buildJsonArray { keptCommon.forEach { add(JsonPrimitive(it)) } }
                updatedMap["client"] = buildJsonArray { clientArr.forEach { add(JsonPrimitive(it)) } }
                val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updatedMap)) + "\n"
                if (apply) {
                    Files.writeString(cfgFile, after, UTF_8)
                }
                changes += Change(
                    file = cfgFile,
                    line = 1,
                    description = "Move $moved client-only Mixin(s) into \"client\" array in ${cfgFile.fileName}",
                    before = before.trim(),
                    after = after.trim(),
                    confidence = Confidence.HIGH,
                    ruleId = RULE_MIXIN_CLIENT_SPLIT,
                )
            }
        }
    }

    private fun ensureAccessTransformerEnabledInGradle(project: Path) {
        val modRoot = Forge1182JavaLayout.forgeModuleRoot(project)
        val buildGradle = modRoot.resolve("build.gradle")
        if (!Files.isRegularFile(buildGradle)) return
        val content = Forge1182JavaLayout.readUtf8(buildGradle)
        if (Regex("""(?m)^\s*accessTransformer\s*=""").containsMatchIn(content)) return
        val mcIdx = Regex("""(?m)^\s*minecraft\s*\{""").find(content)?.range?.last ?: return
        val inserted = buildString {
            append(content, 0, mcIdx + 1)
            append("\n    accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')")
            append(content, mcIdx + 1, content.length)
        }
        Files.writeString(buildGradle, inserted, UTF_8)
    }
}
