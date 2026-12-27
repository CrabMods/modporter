package com.modporter.rules.fabric1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Updates fabric.mod.json, mixin compatibility levels, and pack.mcmeta
 * (resource=9, data=10) for Fabric 1.19.2, and validates that zero deleted
 * 1.18.2 imports or qualified type references remain after migration.
 */
internal class Fabric1182ResourceAndValidationPass(
    private val sdk: Fabric1182SdkContext,
    edits: Fabric1182Edits? = null,
) : Fabric1182PlannedPass(edits, last = true) {
    override val name = "Fabric 1.18.2 -> 1.19.2 Resources & Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric.1182.fabric-mod-json",
        "fabric.1182.mixin-compat-level",
        "fabric.1182.pack-mcmeta",
        "fabric.1182.worldgen-layout",
        "fabric.1182.validate-no-deleted-imports",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    private val deleted1182Types: Set<String> by lazy {
        setOf(
            "net.minecraft.text.LiteralText",
            "net.minecraft.text.TranslatableText",
            "net.minecraft.text.KeybindText",
            "net.minecraft.text.SelectorText",
            "net.minecraft.text.ScoreText",
            "net.minecraft.text.BaseText",
            "net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback",
        ) + Fabric1182Mappings.classRenames.keys
    }

    // Fabric arrays are alternatives. Keep their shape and never turn a patch pin into
    // permission to load on every 1.19 release. Null means we cannot prove the rewrite.
    private fun migrateMinecraftDependency(value: JsonElement): JsonElement? {
        val alternatives = if (value is JsonArray) value else listOf(value)
        if (alternatives.isEmpty()) return null
        val migrated = alternatives.map { entry ->
            if (entry !is JsonPrimitive || !entry.isString) return null
            val range = entry.content.trim()
            when {
                range.isEmpty() -> return null
                range in setOf("1.18.2", "=1.18.2", "~1.18.2") ->
                    JsonPrimitive(range.replace("1.18.2", "1.19.2"))
                range in setOf("1.18.x", "1.18.*", "~1.18", "~1.18.x") -> JsonPrimitive("~1.19")
                Regex(""">=1\.18(?:\.[012])?\s+<1\.19(?:\.0)?""").matches(range) ->
                    JsonPrimitive(range.replace("<1.19", "<1.20").replace(">=1.18", ">=1.19"))
                Regex(""">=1\.18(?:\.[012])?""").matches(range) -> entry
                Regex("""\b1\.18\b""").containsMatchIn(range) -> return null
                else -> entry
            }
        }
        // An unchanged alternative could expand the target range or advertise an old
        // version for code compiled against the new SDK. Do not guess at that union.
        val changed = migrated.indices.count { migrated[it] != alternatives[it] }
        if (changed != 0 && changed != alternatives.size) return null
        // Parse every branch, including unchanged ones. A malformed branch can invalidate
        // the entire dependency even when another branch would match.
        val admitsTarget = migrated.map { admitsMinecraft1192(it.jsonPrimitive.content) ?: return null }
        if (admitsTarget.none { it }) return null
        return if (value is JsonArray) JsonArray(migrated) else migrated.single()
    }

    // Fabric Loader 0.16.10 splits predicates on spaces (AND), zero-fills missing
    // components, and treats ~ and ^ as minor and major floors respectively.
    // Restrict the proof to numeric releases. Null means unsupported, not a match.
    private fun admitsMinecraft1192(requirement: String): Boolean? {
        val target = listOf(1, 19, 2)
        var matches = true
        for (term in requirement.trim(' ').split(' ')) {
            if (term.isEmpty() || term == "*") continue
            val match = versionTerm.matchEntire(term) ?: return null
            val (operator, version) = match.destructured
            val parts = version.split('.')
            val wildcard = parts.last() in setOf("x", "X", "*")
            if (wildcard && operator !in setOf("", "=")) return null
            val components = (if (wildcard) parts.dropLast(1) else parts).map { it.toIntOrNull() ?: return null }
            val comparison = target.indices.firstNotNullOfOrNull { i ->
                target[i].compareTo(components.getOrElse(i) { 0 }).takeIf { it != 0 }
            } ?: 0
            val satisfied = when {
                wildcard -> target.take(components.size) == components
                operator == ">=" -> comparison >= 0
                operator == ">" -> comparison > 0
                operator == "<=" -> comparison <= 0
                operator == "<" -> comparison < 0
                operator == "^" -> comparison >= 0 && target[0] == components[0]
                operator == "~" -> comparison >= 0 && target.take(2) == components.take(2)
                else -> comparison == 0
            }
            if (!satisfied) matches = false
        }
        return matches
    }

    private val versionTerm = Regex("""(>=|<=|>|<|=|~|\^)?([0-9]+(?:\.[0-9]+)?(?:\.(?:[0-9]+|[xX*]))?)""")

    override fun isApplicable(projectDir: Path): Boolean = Fabric1182ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.18.2" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    override fun plan(projectDir: Path, edits: Fabric1182Edits): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1182ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        // 1. Only the required Minecraft dependency belongs to this rule.
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val obj = runCatching { Json.parseToJsonElement(fmj.readText()).jsonObject }.getOrNull()
            val dependencies = obj?.get("depends")
            val deps = dependencies as? JsonObject
            val original = deps?.get("minecraft")
            val migrated = original?.let(::migrateMinecraftDependency)
            val rule = "fabric.1182.fabric-mod-json"
            when {
                obj == null || (dependencies != null && deps == null) ->
                    refusals.add(RuleRefusal(rule, fmj, 1, "[INVALID_METADATA] Expected fabric.mod.json and depends to be objects."))
                original != null && migrated == null ->
                    refusals.add(RuleRefusal(rule, fmj, 1, "[AMBIGUOUS_TARGET] Cannot prove a safe depends.minecraft requirement admitting 1.19.2."))
                deps != null && migrated != null && migrated != original -> {
                    val updatedDeps = JsonObject(deps + ("minecraft" to migrated))
                    val updated = JsonObject(obj + ("depends" to updatedDeps))
                    edits.replace(fmj, prettyJson.encodeToString(JsonObject.serializer(), updated) + "\n")
                    changes.add(Change(fmj, 1, "Retarget the Minecraft version requirement for Fabric 1.19.2",
                        "depends.minecraft=$original", "depends.minecraft=$migrated", Confidence.HIGH, rule))
                    accepted.add(rule)
                }
            }
        }

        // 2. Update *.mixins.json compatibilityLevel if older than JAVA_17
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!cfgPath.isRegularFile()) continue
            val obj = runCatching { Json.parseToJsonElement(cfgPath.readText()).jsonObject.toMutableMap() }.getOrNull() ?: continue
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat == "JAVA_16" || oldCompat == "JAVA_8") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_17")
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Update mixin config compatibilityLevel to JAVA_17",
                        "${decl.configName} ($oldCompat)",
                        "${decl.configName} (JAVA_17)",
                        Confidence.HIGH,
                        "fabric.1182.mixin-compat-level",
                    )
                )
                accepted.add("fabric.1182.mixin-compat-level")
                edits.replace(cfgPath, rendered)
            }
        }

        // 3. Update pack.mcmeta pack_format for Minecraft 1.19.2 (resource=9, data=10)
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        for (resRoot in info.resourceRoots) {
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(metadata.readText()).jsonObject
            } catch (_: IllegalArgumentException) {
                refusals.add(
                    RuleRefusal(
                        "fabric.1182.pack-mcmeta",
                        metadata,
                        1,
                        "Invalid pack.mcmeta JSON. Expected a JSON object."
                    )
                )
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.1182.pack-mcmeta",
                        metadata,
                        1,
                        "Missing 'pack' object in pack.mcmeta."
                    )
                )
                continue
            }
            val targetFormat = when {
                hasData && !hasAssets -> 10
                hasAssets && !hasData -> 9
                else -> 9 // Minecraft 1.19.2 client/resource pack_format is 9; data pack is 10
            }
            val updatedPack = JsonObject(pack + ("pack_format" to JsonPrimitive(targetFormat)))
            val migrated = JsonObject(document + ("pack" to updatedPack))
            if (migrated != document) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                val beforeFmt = pack["pack_format"]?.toString() ?: "(none)"
                changes.add(
                    Change(
                        metadata,
                        1,
                        "Migrate pack.mcmeta pack_format for Minecraft 1.19.2 ($targetFormat)",
                        "pack_format=$beforeFmt",
                        "pack_format=$targetFormat",
                        Confidence.HIGH,
                        "fabric.1182.pack-mcmeta",
                    )
                )
                accepted.add("fabric.1182.pack-mcmeta")
                edits.replace(metadata, rendered)
            }
        }

        // 3b. Relocate 1.18.2 configured_structure_feature datapack paths to 1.19.2 structure paths
        for (resRoot in info.resourceRoots) {
            val dataDir = resRoot.resolve("data")
            if (!Files.isDirectory(dataDir)) continue
            val jsonFiles = Files.walk(dataDir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.sorted().toList()
            }
            for (file in jsonFiles) {
                val rel = resRoot.relativize(file).toString().replace('\\', '/')
                if ("/tags/worldgen/configured_structure_feature/" in rel) {
                    val targetRel = rel.replace("/tags/worldgen/configured_structure_feature/", "/tags/worldgen/structure/")
                    val targetFile = resRoot.resolve(targetRel)
                    val content = file.readText()
                    edits.relocate(file, targetFile, content)
                    changes.add(
                        Change(
                            targetFile,
                            1,
                            "Relocate configured_structure_feature tag to 1.19.2 tags/worldgen/structure",
                            rel,
                            targetRel,
                            Confidence.HIGH,
                            "fabric.1182.worldgen-layout",
                        )
                    )
                    accepted.add("fabric.1182.worldgen-layout")
                } else if ("/worldgen/configured_structure_feature/" in rel) {
                    val targetRel = rel.replace("/worldgen/configured_structure_feature/", "/worldgen/structure/")
                    val targetFile = resRoot.resolve(targetRel)
                    val parsed = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull() ?: continue
                    val entries = LinkedHashMap<String, JsonElement>()
                    for ((k, v) in parsed) {
                        when (k) {
                            "config" -> if (v is JsonObject) {
                                for ((ck, cv) in v) entries[ck] = cv
                            }
                            "adapt_noise" -> {
                                val adapt = (v as? JsonPrimitive)?.content == "true"
                                entries["terrain_adaptation"] = JsonPrimitive(if (adapt) "beard_thin" else "none")
                            }
                            else -> entries[k] = v
                        }
                    }
                    entries.putIfAbsent("step", JsonPrimitive("surface_structures"))
                    entries.putIfAbsent("terrain_adaptation", JsonPrimitive("none"))
                    entries.putIfAbsent("spawn_overrides", buildJsonObject {})
                    if (entries.containsKey("start_pool")) {
                        entries.putIfAbsent("start_height", buildJsonObject { put("absolute", JsonPrimitive(0)) })
                        entries.putIfAbsent("project_start_to_heightmap", JsonPrimitive("WORLD_SURFACE_WG"))
                        entries.putIfAbsent("max_distance_from_center", JsonPrimitive(80))
                        entries.putIfAbsent("use_expansion_hack", JsonPrimitive(false))
                    }
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(entries)) + "\n"
                    edits.relocate(file, targetFile, rendered)
                    changes.add(
                        Change(
                            targetFile,
                            1,
                            "Relocate and flatten 1.18.2 configured_structure_feature JSON to 1.19.2 worldgen/structure",
                            rel,
                            targetRel,
                            Confidence.HIGH,
                            "fabric.1182.worldgen-layout",
                        )
                    )
                    accepted.add("fabric.1182.worldgen-layout")
                }
            }
        }

        edits.conflict()?.let { conflict ->
            refusals.add(RuleRefusal("fabric.1182.worldgen-layout", conflict, 1,
                "[AMBIGUOUS_TARGET] Conflicting project file or resource destination."))
        }

        // Validate proposed Java, including unchanged files, before any pass touches disk.
        run {
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val parsedUpdated = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (file in info.allJavaFiles) {
                val res = parser.parse(edits.effectiveText(file))
                if (!res.isSuccessful || res.result.isEmpty) {
                    refusals.add(
                        RuleRefusal("fabric.1182.validate-no-deleted-imports", file, 1, "Failed to parse Java AST during validation.")
                    )
                    continue
                }
                parsedUpdated[file] = res.result.get()
            }
            val allTypes = Fabric1182AstResolver.collectProjectTypes(parsedUpdated)
            for ((file, cu) in parsedUpdated) {
                val resolver = Fabric1182AstResolver(cu, allTypes)
                for (imp in cu.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in deleted1182Types) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1182.validate-no-deleted-imports",
                                file,
                                imp.begin.map { it.line }.orElse(1),
                                "Deleted 1.18.2 import remains after migration: ${imp.nameAsString}"
                            )
                        )
                    }
                }
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.scope.isEmpty) continue
                    val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    if (fqn in deleted1182Types) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1182.validate-no-deleted-imports",
                                file,
                                t.begin.map { it.line }.orElse(1),
                                "Deleted 1.18.2 qualified type reference remains after migration: $fqn"
                            )
                        )
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                    if (fqn in deleted1182Types) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1182.validate-no-deleted-imports",
                                file,
                                fa.begin.map { it.line }.orElse(1),
                                "Deleted 1.18.2 qualified static reference remains after migration: $fqn"
                            )
                        )
                    }
                }
            }
            if (refusals.none { it.ruleId == "fabric.1182.validate-no-deleted-imports" }) {
                accepted.add("fabric.1182.validate-no-deleted-imports")
                notes.add(
                    ReportNote(
                        "Validation",
                        "Verified zero deleted 1.18.2 imports or qualified references remain across ${info.allJavaFiles.size} Java files."
                    )
                )
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
