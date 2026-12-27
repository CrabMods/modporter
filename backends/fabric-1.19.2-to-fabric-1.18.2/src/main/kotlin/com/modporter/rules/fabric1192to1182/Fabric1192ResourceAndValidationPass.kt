package com.modporter.rules.fabric1192to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Backports Fabric 1.19.2 metadata (`fabric.mod.json`, mixin configs, `pack.mcmeta`) to Fabric 1.18.2,
 * validates required runtime dependencies and non-optional datapack tag references against the target 1.18.2 SDK,
 * validates that zero 1.19.2-only imports or references remain across staged outputs in both analyze() and apply(),
 * and atomically flushes all staged writes once strictly when zero refusals occurred across all passes.
 */
internal class Fabric1192ResourceAndValidationPass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.18.2 Resources & Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric.1192.mod-json",
        "fabric.1192.mixin-compat-level",
        "fabric.1192.pack-mcmeta",
        "fabric.1192.datapack-tags",
        "fabric.1192.datapack-recipes",
        "fabric.1192.validate-no-1192-only-imports",
    )

    private val resourceId = Regex("""(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+""")
    private fun isBoolean(value: JsonElement) = value is JsonPrimitive && !value.isString && value.booleanOrNull != null

    private val prettyJson = Json { prettyPrint = true }

    private fun compatible(id: String, range: JsonElement, source: Boolean): Boolean {
        val mods = if (source) sdk.sourceModsById else sdk.targetModsById
        val version = if (id == "java") "17" else mods[id]?.version ?: return false
        return Fabric1192Predicates.accepts(range, version)
    }

    private val forbidden1192Types = setOf(
        "net.minecraft.util.math.random.Random",
        "net.minecraft.text.LiteralTextContent",
        "net.minecraft.text.TranslatableTextContent",
        "net.minecraft.command.CommandRegistryAccess",
        "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback",
    ) + Fabric1192TypedApiPass.NON_LOSSLESS_1192_ONLY_TYPES.keys + Fabric1192Mappings.classRenames.keys

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.18.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult =
        sdk.guarded(projectDir, name, registeredRuleIds, "fabric.1192.mod-json") { executeOwned(projectDir, write) }

    private fun executeOwned(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root, sdk::readEffectiveText)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()
        val pendingWrites = linkedMapOf<Path, String>()

        if (info.mappingMode != Fabric1192ProjectLayout.MappingMode.YARN) {
            if (sdk.hasPriorRefusal) sdk.recordRefusal()
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        // 1. fabric.mod.json depends.minecraft -> ~1.18.2 & required target-SDK dependency check
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val origFmjText = sdk.readEffectiveText(fmj)
            val parsed = runCatching { Json.parseToJsonElement(origFmjText).jsonObject }.getOrNull()
            if (parsed == null) {
                refusals.add(RuleRefusal("fabric.1192.mod-json", fmj, 1, "Invalid fabric.mod.json"))
            } else {
                val depends = parsed["depends"] as? JsonObject
                if ("depends" in parsed && depends == null) {
                    refusals.add(RuleRefusal("fabric.1192.mod-json", fmj, 1, "Expected a dependency object"))
                }
                if (depends != null) {
                    val updatedDepEntries = depends.toMutableMap()
                    fun reject(message: String) {
                        refusals.add(RuleRefusal("fabric.1192.mod-json", fmj, 1, message))
                    }
                    for ((id, range) in depends) {
                        if (id == "minecraft") {
                            val replacement = Fabric1192Predicates.minecraft(range)
                            if (replacement == null) {
                                reject("Minecraft predicate is incompatible or unproved for this route")
                            } else if (replacement != range) {
                                updatedDepEntries[id] = replacement
                                changes.add(Change(fmj, 1, "Retarget Minecraft dependency", "minecraft=$range",
                                    "minecraft=$replacement", Confidence.HIGH, "fabric.1192.mod-json"))
                                accepted.add("fabric.1192.mod-json")
                            }
                            continue
                        }
                        if (id == "fabric-loot-api-v2") {
                            reject("[NON_LOSSLESS_FEATURE] Required '$id' does not exist in Fabric API 1.18.2.")
                            continue
                        }
                        val targetId = if (id == "fabric-command-api-v2") "fabric-command-api-v1" else id
                        if (!compatible(id, range, source = true) || !compatible(targetId, range, source = false)) {
                            reject("[MISSING_TARGET_SDK] Unproved source or target version predicate for '$id' -> '$targetId'.")
                            continue
                        }
                        if (targetId != id) {
                            if (targetId in depends && depends[targetId] != range) {
                                reject("Conflicting command API predicates for '$targetId'")
                                continue
                            }
                            updatedDepEntries.remove(id)
                            updatedDepEntries[targetId] = range
                            changes.add(Change(fmj, 1, "Backport command API dependency", "$id=$range",
                                "$targetId=$range", Confidence.HIGH, "fabric.1192.mod-json"))
                            accepted.add("fabric.1192.mod-json")
                        }
                    }
                    val dependsModified = updatedDepEntries != depends
                    if (dependsModified) {
                        val updatedRoot = JsonObject(parsed + ("depends" to JsonObject(updatedDepEntries)))
                        var rendered = prettyJson.encodeToString(JsonObject.serializer(), updatedRoot) + "\n"
                        if (origFmjText.contains("\\u0024")) {
                            // Preserve Groovy processResources expand-safe \u0024 inner-class escapes (keep ${...} placeholders intact)
                            rendered = Regex("""\$(?=[A-Za-z_])""").replace(rendered) { """\u0024""" }
                        }
                        pendingWrites[fmj.toAbsolutePath().normalize()] = rendered
                    }
                }
            }
        }

        // 2. Mixin config compatibilityLevel -> JAVA_17
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath
            val obj = runCatching { Json.parseToJsonElement(sdk.readEffectiveText(cfgPath)).jsonObject }.getOrNull()
            if (obj == null) {
                refusals.add(RuleRefusal("fabric.1192.mixin-compat-level", cfgPath, 1, "Invalid declared Mixin config"))
                continue
            }
            val oldCompat = (obj["compatibilityLevel"] as? JsonPrimitive)?.content
            if (oldCompat != null && oldCompat != "JAVA_17") {
                val updated = JsonObject(obj + ("compatibilityLevel" to JsonPrimitive("JAVA_17")))
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), updated) + "\n"
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Set mixin config compatibilityLevel to JAVA_17",
                        "${decl.configName} ($oldCompat)",
                        "${decl.configName} (JAVA_17)",
                        Confidence.HIGH,
                        "fabric.1192.mixin-compat-level",
                    )
                )
                accepted.add("fabric.1192.mixin-compat-level")
                pendingWrites[cfgPath.toAbsolutePath().normalize()] = rendered
            }
        }

        // 3. pack.mcmeta pack_format for Minecraft 1.18.2 (resource=8, data=9)
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        for (resRoot in info.resourceRoots) {
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = runCatching { Json.parseToJsonElement(sdk.readEffectiveText(metadata)).jsonObject }.getOrNull()
            if (document == null) {
                refusals.add(RuleRefusal("fabric.1192.pack-mcmeta", metadata, 1, "Invalid pack.mcmeta JSON"))
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                refusals.add(RuleRefusal("fabric.1192.pack-mcmeta", metadata, 1, "Missing 'pack' object in pack.mcmeta"))
                continue
            }
            val targetFormat = if (hasData && !hasAssets) 9 else 8
            val updatedPack = JsonObject(pack + ("pack_format" to JsonPrimitive(targetFormat)))
            val migrated = JsonObject(document + ("pack" to updatedPack))
            if (migrated != document) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                changes.add(
                    Change(
                        metadata,
                        1,
                        "Backport pack.mcmeta pack_format for Minecraft 1.18.2 ($targetFormat)",
                        "pack_format=${pack["pack_format"] ?: "(none)"}",
                        "pack_format=$targetFormat",
                        Confidence.HIGH,
                        "fabric.1192.pack-mcmeta",
                    )
                )
                accepted.add("fabric.1192.pack-mcmeta")
                pendingWrites[metadata.toAbsolutePath().normalize()] = rendered
            }
        }

        // 3b. Validate non-optional minecraft:* datapack tag references against target 1.18.2 SDK registry IDs
        val dataFiles = info.resourceRoots.flatMap { resRoot ->
            val dataRoot = resRoot.resolve("data")
            if (!dataRoot.isDirectory()) emptyList() else Files.walk(dataRoot).use { stream ->
                stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList().map {
                    dataRoot.relativize(it).toString().replace('\\', '/') to it
                }
            }
        }
        val resourcePaths = dataFiles.mapTo(hashSetOf()) { it.first }
        val targetIdx = sdk.targetIndex
        run {
            val blockIds = targetIdx?.vanillaBlockIds().orEmpty()
            val itemIds = targetIdx?.vanillaItemIds().orEmpty()
            val entityIds = targetIdx?.vanillaEntityTypeIds().orEmpty()
            val biomeIds = targetIdx?.vanillaBiomeIds().orEmpty()
            val vanillaTags = targetIdx?.vanillaTags().orEmpty()

            for ((rel, tagFile) in dataFiles) {
                val parts = rel.split('/')
                if (parts.size < 4 || parts[1] != "tags") continue
                val category = if (parts[2] == "worldgen" && parts.size >= 5) "${parts[2]}/${parts[3]}" else parts[2]
                val allowedIds: Set<String> = when (category) {
                    "blocks" -> blockIds
                    "items" -> itemIds
                    "entity_types" -> entityIds
                    "worldgen/biome" -> biomeIds
                    else -> emptySet()
                }
                val doc = runCatching { Json.parseToJsonElement(sdk.readEffectiveText(tagFile)).jsonObject }.getOrNull()
                val values = doc?.get("values") as? JsonArray
                val replace = doc?.get("replace")
                if (values == null || (replace != null && !isBoolean(replace))) {
                    refusals.add(RuleRefusal("fabric.1192.datapack-tags", tagFile, 1, "Invalid tag JSON or values array"))
                    continue
                }
                for (entry in values) {
                    val id = (if (entry is JsonObject) entry["id"] else entry) as? JsonPrimitive
                    val flag = (entry as? JsonObject)?.get("required")
                    if (id == null || !id.isString || !resourceId.matches(id.content.removePrefix("#")) ||
                        (flag != null && !isBoolean(flag))) {
                        refusals.add(RuleRefusal("fabric.1192.datapack-tags", tagFile, 1, "Malformed tag entry"))
                        continue
                    }
                    val rawId = id.content
                    val required = flag != JsonPrimitive(false)
                    if (!required) continue
                    if (info.modId != null && rawId.startsWith("#${info.modId}:")) {
                        val requiredPath = "${info.modId}/tags/$category/${rawId.substringAfter(':')}.json"
                        if (requiredPath !in resourcePaths) {
                            refusals.add(RuleRefusal("fabric.1192.datapack-tags", tagFile, 1,
                                "Missing required local tag '$requiredPath'"))
                        }
                    } else if (rawId.startsWith("#minecraft:")) {
                        val tagPath = "$category/${rawId.removePrefix("#minecraft:")}"
                        if (vanillaTags.isNotEmpty() && tagPath !in vanillaTags) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.1192.datapack-tags",
                                    tagFile,
                                    1,
                                    "[NON_LOSSLESS_FEATURE] Datapack tag references unknown Minecraft 1.18.2 tag '$rawId' in '$category'."
                                )
                            )
                        }
                    } else if (rawId.startsWith("minecraft:")) {
                        val idPath = rawId.removePrefix("minecraft:")
                        if (allowedIds.isNotEmpty() && idPath !in allowedIds) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.1192.datapack-tags",
                                    tagFile,
                                    1,
                                    "[NON_LOSSLESS_FEATURE] Datapack tag references unknown Minecraft 1.18.2 $category ID '$rawId'."
                                )
                            )
                        }
                    }
                }
            }
            if (refusals.none { it.ruleId == "fabric.1192.datapack-tags" }) {
                accepted.add("fabric.1192.datapack-tags")
            }
        }

        // 3c. Validate unguarded datapack recipes do not require unported third-party recipe serializer namespaces
        run {
            val ownModId = info.modId
            for ((rel, rf) in dataFiles) {
                val parts = rel.split('/')
                if (parts.size < 3 || parts[1] != "recipes") continue
                val doc = runCatching { Json.parseToJsonElement(sdk.readEffectiveText(rf)).jsonObject }.getOrNull()
                val type = doc?.get("type") as? JsonPrimitive
                if (doc == null || type == null || !type.isString || !resourceId.matches(type.content) ||
                    listOf("fabric:load_conditions", "conditions").any { key ->
                        key in doc && (doc[key] as? JsonArray)?.let { entries ->
                            entries.isNotEmpty() && entries.all { it is JsonObject && it.isNotEmpty() }
                        } != true
                    }) {
                    refusals.add(RuleRefusal("fabric.1192.datapack-recipes", rf, 1, "Invalid recipe JSON, type or conditions"))
                    continue
                }
                if ("fabric:load_conditions" in doc || "conditions" in doc) continue
                val rawType = type.content
                if (':' !in rawType) continue
                val ns = rawType.substringBefore(':')
                if (ns == "minecraft" || ns == "fabric" || ns == ownModId || ns in sdk.targetModsById) continue
                refusals.add(
                    RuleRefusal(
                        "fabric.1192.datapack-recipes",
                        rf,
                        1,
                        "[MISSING_TARGET_SDK] Datapack recipe declares external recipe type '$rawType' whose mod namespace '$ns' is not in target 1.18.2 SDK."
                    )
                )
            }
            if (refusals.none { it.ruleId == "fabric.1192.datapack-recipes" }) {
                accepted.add("fabric.1192.datapack-recipes")
            }
        }

        // 4. Validate zero 1.19.2-only imports or qualified/static references remain across staged outputs (both analyze() and apply())
        if (!sdk.hasPriorRefusal && refusals.isEmpty()) {
            val updatedInfo = Fabric1192ProjectLayout.inspect(root, sdk::readEffectiveText)
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val parsedUpdated = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (file in updatedInfo.allJavaFiles) {
                val res = parser.parse(sdk.readEffectiveText(file))
                if (!res.isSuccessful || res.result.isEmpty) {
                    refusals.add(RuleRefusal("fabric.1192.validate-no-1192-only-imports", file, 1, "Failed to parse Java AST during validation."))
                    continue
                }
                parsedUpdated[file] = res.result.get()
            }
            val allTypes = Fabric1192AstResolver.collectProjectTypes(parsedUpdated)
            for ((file, cu) in parsedUpdated) {
                val resolver = Fabric1192AstResolver(cu, allTypes)
                val emitted = hashSetOf<String>()
                fun refuseRemaining(line: Int, msg: String) {
                    if (emitted.add("$line:$msg")) {
                        refusals.add(RuleRefusal("fabric.1192.validate-no-1192-only-imports", file, line, msg))
                    }
                }
                for (imp in cu.imports) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in forbidden1192Types) {
                        refuseRemaining(line, "1.19.2-only import remains after backport: ${imp.nameAsString}")
                    } else if (imp.isStatic) {
                        val cands = if (imp.isAsterisk) listOf(imp.nameAsString) else listOf(imp.nameAsString, imp.nameAsString.substringBeforeLast('.', ""))
                        for (c in cands) {
                            if (c in forbidden1192Types) {
                                refuseRemaining(line, "1.19.2-only static import remains after backport: $c")
                            }
                        }
                    }
                }
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.scope.isEmpty) continue
                    val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    if (fqn in forbidden1192Types) {
                        refuseRemaining(t.begin.map { it.line }.orElse(1), "1.19.2-only qualified type remains after backport: $fqn")
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    for (expr in listOf(fa.scope, fa)) {
                        val fqn = resolver.resolveStaticTypeExpr(expr)?.replace('$', '.') ?: continue
                        if (fqn in forbidden1192Types) {
                            refuseRemaining(line, "1.19.2-only static reference remains after backport: $fqn")
                        }
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val fqn = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: continue
                    if (fqn in forbidden1192Types) {
                        refuseRemaining(mc.begin.map { it.line }.orElse(1), "1.19.2-only static call remains after backport: $fqn")
                    }
                }
            }
            if (refusals.none { it.ruleId == "fabric.1192.validate-no-1192-only-imports" }) {
                accepted.add("fabric.1192.validate-no-1192-only-imports")
                notes.add(ReportNote("Validation", "Verified zero 1.19.2-only imports or qualified references remain across ${updatedInfo.allJavaFiles.size} Java files."))
            }
        }

        if (refusals.isNotEmpty() || sdk.hasPriorRefusal) {
            sdk.recordRefusal()
        } else {
            for ((p, content) in pendingWrites) sdk.stageWrite(p, content)
            if (write) {
                sdk.flushStagedWrites()
            } else {
                sdk.discardWrites()
            }
        }

        return PassResult(name, changes, notes = notes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }
}
