package com.modporter.rules.fabric1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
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
import kotlin.io.path.writeText

/**
 * Updates fabric.mod.json, mixin compatibility levels, and pack.mcmeta
 * (resource=9, data=10) for Fabric 1.19.2, and validates that zero deleted
 * 1.18.2 imports or qualified type references remain after migration.
 */
internal class Fabric1182ResourceAndValidationPass(
    private val sdk: Fabric1182SdkContext,
) : Pass {
    override val name = "Fabric 1.18.2 -> 1.19.2 Resources & Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric.1182.fabric-mod-json",
        "fabric.1182.mixin-compat-level",
        "fabric.1182.pack-mcmeta",
        "fabric.1182.worldgen-layout",
        "fabric.1182.validate-no-deleted-imports",
    )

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

    private fun isPinned118Range(range: String): Boolean {
        val r = range.trim()
        if (r in setOf("1.18.2", "=1.18.2", "1.18.x", "~1.18.2", "~1.18", "~1.18.x", "1.18.*")) return true
        if (r.contains("1.18") && (r.contains("<1.19") || r.contains("<=1.18"))) return true
        return false
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1182ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.18.2" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1182ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        // 1. Update fabric.mod.json minecraft dependency range if it pins 1.18.x
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = fmj.readText()
            val obj = runCatching { Json.parseToJsonElement(orig).jsonObject.toMutableMap() }.getOrNull()
            if (obj != null) {
                var changed = false
                val depsMap = (obj["depends"] as? JsonObject)?.toMutableMap()
                if (depsMap != null) {
                    val mcEl = depsMap["minecraft"]
                    if (mcEl is JsonPrimitive && mcEl.isString && isPinned118Range(mcEl.content)) {
                        depsMap["minecraft"] = JsonPrimitive("~1.19")
                        changed = true
                    } else if (mcEl is JsonArray && mcEl.isNotEmpty() && mcEl.all { it is JsonPrimitive && it.isString && isPinned118Range(it.content) }) {
                        depsMap["minecraft"] = JsonPrimitive("~1.19")
                        changed = true
                    }
                    if (changed) {
                        obj["depends"] = JsonObject(depsMap)
                    }
                }
                if (changed) {
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                    changes.add(
                        Change(
                            fmj,
                            1,
                            "Update fabric.mod.json minecraft dependency range for Fabric 1.19.2",
                            "fabric.mod.json (1.18.2)",
                            "fabric.mod.json (~1.19)",
                            Confidence.HIGH,
                            "fabric.1182.fabric-mod-json",
                        )
                    )
                    accepted.add("fabric.1182.fabric-mod-json")
                    if (write) fmj.writeText(rendered)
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
                if (write) cfgPath.writeText(rendered)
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
            } catch (ex: Exception) {
                refusals.add(
                    RuleRefusal(
                        "fabric.1182.pack-mcmeta",
                        metadata,
                        1,
                        "Invalid pack.mcmeta JSON: ${ex.message}"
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
                        "Missing 'pack' object in pack.mcmeta: $metadata"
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
                if (write) metadata.writeText(rendered)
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
                    if (Files.exists(targetFile)) continue
                    val content = file.readText()
                    if (write) {
                        Files.createDirectories(targetFile.parent)
                        targetFile.writeText(content)
                        Files.deleteIfExists(file)
                    }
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
                    if (Files.exists(targetFile)) continue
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
                    if (write) {
                        Files.createDirectories(targetFile.parent)
                        targetFile.writeText(rendered)
                        Files.deleteIfExists(file)
                    }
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

        // 4. Validate zero deleted 1.18.2 imports or qualified references remain after apply
        if (write) {
            val updatedInfo = Fabric1182ProjectLayout.inspect(root)
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val parsedUpdated = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (file in updatedInfo.allJavaFiles) {
                val res = parser.parse(file)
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
                        "Verified zero deleted 1.18.2 imports or qualified references remain across ${updatedInfo.allJavaFiles.size} Java files."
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
