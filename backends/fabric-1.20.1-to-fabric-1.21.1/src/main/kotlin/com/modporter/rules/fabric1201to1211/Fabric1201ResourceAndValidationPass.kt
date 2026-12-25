package com.modporter.rules.fabric1201to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Emits generated Java helpers/accessors/initializers, updates fabric.mod.json
 * and mixin configurations for Java 21 / Fabric Loader 0.18.4, and validates
 * that no deleted 1.20.1 symbols or client/server boundary leaks remain.
 */
internal class Fabric1201ResourceAndValidationPass(
    private val sdk: Fabric1201SdkContext,
) : Pass {
    override val name = "Fabric 1.20.1 -> 1.21.1 Resources & Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric.h1.emit-generated-java",
        "fabric.h1.emit-generated-resource",
        "fabric.h1.fabric-mod-json",
        "fabric.h1.mixin-compat-level",
        "fabric.h1.optional-mixin-guard",
        "fabric.h1.pack-mcmeta",
        "fabric.h1.datapack-singular-dirs",
        "fabric.h1.recipe-json-schema",
        "fabric.h1.loot-table-schema",
        "fabric.h1.validate-no-deleted-imports",
    )

    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    private val deleted1201Imports = listOf(
        "net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket",
        "net.minecraft.network.packet.c2s.play.CustomPayloadC2SPacket",
        "net.minecraft.client.item.TooltipContext",
        "net.minecraft.client.item.TooltipData",
        "net.minecraft.block.enums.Instrument",
        "net.minecraft.particle.DefaultParticleType",
        "net.minecraft.client.util.Session",
        "net.minecraft.text.LiteralTextContent",
        "net.minecraft.util.math.BlockPointerImpl",
        "net.fabricmc.fabric.api.item.v1.FabricItemSettings",
        "net.minecraft.potion.PotionUtil",
        "net.minecraft.item.map.MapIcon",
        "net.minecraft.data.server.recipe.RecipeJsonProvider",
        "net.minecraft.client.render.entity.feature.SnowmanPumpkinFeatureRenderer",
        "net.minecraft.world.spawner.Spawner",
    )

    private val singularDataDirs = mapOf(
        "recipes" to "recipe",
        "loot_tables" to "loot_table",
        "advancements" to "advancement",
        "functions" to "function",
        "predicates" to "predicate",
        "item_modifiers" to "item_modifier",
        "structures" to "structure",
    )

    private val singularTagDirs = mapOf(
        "blocks" to "block",
        "items" to "item",
        "entity_types" to "entity_type",
        "fluids" to "fluid",
        "game_events" to "game_event",
        "functions" to "function",
    )

    private fun is120LockedMinecraftRange(raw: String): Boolean {
        val v = raw.trim()
        if (v.startsWith("\${") || v == "*") return false
        return v == "1.20.1" ||
            v == "=1.20.1" ||
            v == "~1.20" ||
            v == "~1.20.1" ||
            v == "1.20.x" ||
            v == "1.20" ||
            Regex("""^>=1\.20(?:\.\d+)?\s+<1\.21(?:\.0)?$""").matches(v) ||
            Regex("""^>=1\.20(?:\.\d+)?\s+<=1\.20(?:\.\d+)?$""").matches(v)
    }

    private fun isBelowJava21Constraint(raw: String): Boolean {
        val v = raw.trim()
        val m = Regex("""^(?:>=|=)?(\d+)$""").matchEntire(v) ?: return false
        val major = m.groupValues[1].toIntOrNull() ?: return false
        return major in 8..20
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1201ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        // 1. Write generated Java helpers without overwriting differing user files
        val generatedRelLower = linkedSetOf<String>()
        for (gen in sdk.generatedJava(root)) {
            val targetRoot = if (gen.clientSide && info.isSplitEnvironment) info.clientJavaRoot else info.primaryJavaRoot
            val target = targetRoot.resolve(gen.relPath)
            val collides = Files.exists(target) && (!target.isRegularFile() || target.readText() != gen.source)
            if (collides) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.emit-generated-java",
                        target,
                        1,
                        "Generated file '${gen.relPath}' collides with existing user file; refusing to overwrite."
                    )
                )
                continue
            }
            generatedRelLower.add(gen.relPath.replace('\\', '/').lowercase())
            changes.add(
                Change(
                    target,
                    1,
                    gen.description,
                    "(generated)",
                    gen.relPath,
                    Confidence.HIGH,
                    "fabric.h1.emit-generated-java",
                )
            )
            accepted.add(gen.ruleId)
            if (write) {
                Files.createDirectories(target.parent)
                target.writeText(gen.source)
            }
        }

        // 1b. Write/merge generated resources (e.g., assets/minecraft/atlases/gui.json, data/<ns>/painting_variant/*.json)
        for (res in sdk.generatedResources(root)) {
            val target = info.primaryResourceRoot.resolve(res.relPath)
            if (res.atlasSourceType == null && Files.exists(target) && (!target.isRegularFile() || target.readText() != res.content)) {
                refusals.add(
                    RuleRefusal(
                        res.ruleId,
                        target,
                        1,
                        "Generated resource '${res.relPath}' collides with existing differing user file; refusing to overwrite."
                    )
                )
                continue
            }
            val contentToWrite = if (res.atlasSourceType != null && target.isRegularFile()) {
                val existing = Json.parseToJsonElement(target.readText()).jsonObject.toMutableMap()
                val existingSources = (existing["sources"] as? JsonArray)?.toMutableList() ?: mutableListOf()
                val alreadyPresent = existingSources.any { el ->
                    (el as? JsonObject)?.get("type")?.jsonPrimitive?.content == res.atlasSourceType
                }
                if (!alreadyPresent) {
                    existingSources.add(buildJsonObject { put("type", JsonPrimitive(res.atlasSourceType)) })
                }
                existing["sources"] = JsonArray(existingSources)
                prettyJson.encodeToString(JsonObject.serializer(), JsonObject(existing)) + "\n"
            } else {
                res.content
            }
            changes.add(
                Change(
                    target,
                    1,
                    res.description,
                    if (target.isRegularFile()) res.relPath else "(generated)",
                    res.relPath,
                    Confidence.HIGH,
                    "fabric.h1.emit-generated-resource",
                )
            )
            accepted.add("fabric.h1.emit-generated-resource")
            if (write) {
                Files.createDirectories(target.parent)
                target.writeText(contentToWrite)
            }
        }

        // 2. Update fabric.mod.json (loader range + generated entrypoints)
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = fmj.readText().removePrefix("\uFEFF")
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            var changed = false

            val mainEntries = sdk.mainEntrypoints(root)
            val clientEntries = sdk.clientEntrypoints(root)
            if (mainEntries.isNotEmpty() || clientEntries.isNotEmpty()) {
                val epMap = (obj["entrypoints"] as? JsonObject)?.toMutableMap() ?: linkedMapOf()
                fun entryKey(el: JsonElement): String? = when (el) {
                    is JsonPrimitive -> el.content
                    is JsonObject -> (el["value"] as? JsonPrimitive)?.content
                    else -> null
                }
                if (mainEntries.isNotEmpty()) {
                    val existingEls = (epMap["main"] as? JsonArray)?.toMutableList() ?: mutableListOf()
                    val existingKeys = existingEls.mapNotNull(::entryKey).toSet()
                    val toPrepend = mainEntries.filter { it !in existingKeys }.map { JsonPrimitive(it) }
                    if (toPrepend.isNotEmpty()) {
                        existingEls.addAll(0, toPrepend)
                        changed = true
                    }
                    epMap["main"] = JsonArray(existingEls)
                }
                if (clientEntries.isNotEmpty()) {
                    val existingEls = (epMap["client"] as? JsonArray)?.toMutableList() ?: mutableListOf()
                    val existingKeys = existingEls.mapNotNull(::entryKey).toSet()
                    val toPrepend = clientEntries.filter { it !in existingKeys }.map { JsonPrimitive(it) }
                    if (toPrepend.isNotEmpty()) {
                        existingEls.addAll(0, toPrepend)
                        changed = true
                    }
                    epMap["client"] = JsonArray(existingEls)
                }
                obj["entrypoints"] = JsonObject(epMap)
            }

            val depsMap = (obj["depends"] as? JsonObject)?.toMutableMap()
            if (depsMap != null) {
                var depsChanged = false
                if (depsMap.containsKey("fabricloader")) {
                    val targetLoader = sdk.targetModsById["fabricloader"]?.version ?: "0.18.4"
                    val newRange = ">=$targetLoader"
                    val oldRange = (depsMap["fabricloader"] as? JsonPrimitive)?.content
                    if (oldRange != null && !oldRange.startsWith("\${") && oldRange != newRange) {
                        depsMap["fabricloader"] = JsonPrimitive(newRange)
                        depsChanged = true
                    }
                }
                val mcDep = depsMap["minecraft"]
                when (mcDep) {
                    is JsonPrimitive -> {
                        if (mcDep.isString && is120LockedMinecraftRange(mcDep.content)) {
                            depsMap["minecraft"] = JsonPrimitive("~1.21.1")
                            depsChanged = true
                        }
                    }
                    is JsonArray -> {
                        val elems = mcDep.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                        if (elems.isNotEmpty() && elems.size == mcDep.size && elems.all { is120LockedMinecraftRange(it) }) {
                            depsMap["minecraft"] = JsonPrimitive("~1.21.1")
                            depsChanged = true
                        }
                    }
                    else -> Unit
                }
                val javaDep = depsMap["java"] as? JsonPrimitive
                if (javaDep != null && javaDep.isString && isBelowJava21Constraint(javaDep.content)) {
                    depsMap["java"] = JsonPrimitive(">=21")
                    depsChanged = true
                }
                if (depsChanged) {
                    obj["depends"] = JsonObject(depsMap)
                    changed = true
                }
            }
            val recMap = (obj["recommends"] as? JsonObject)?.toMutableMap()
            if (recMap != null) {
                val recMc = recMap["minecraft"] as? JsonPrimitive
                if (recMc != null && recMc.isString && is120LockedMinecraftRange(recMc.content)) {
                    recMap["minecraft"] = JsonPrimitive("~1.21.1")
                    obj["recommends"] = JsonObject(recMap)
                    changed = true
                }
            }

            if (changed) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(
                    Change(
                        fmj,
                        1,
                        "Update fabric.mod.json loader dependency and generated entrypoints",
                        "fabric.mod.json (1.20.1)",
                        "fabric.mod.json (1.21.1)",
                        Confidence.HIGH,
                        "fabric.h1.fabric-mod-json",
                    )
                )
                accepted.add("fabric.h1.fabric-mod-json")
                if (write) fmj.writeText(rendered)
            }
        }

        // 3. Update *.mixins.json compatibilityLevel -> JAVA_21 and register generated client mixins
        val extraClientMixins = sdk.clientMixins(root)
        var attachedClientMixins = false
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!cfgPath.isRegularFile()) continue
            val orig = cfgPath.readText().removePrefix("\uFEFF")
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            var changed = false

            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat == "JAVA_17" || oldCompat == "JAVA_16" || oldCompat == "JAVA_8") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_21")
                changed = true
            }

            if (decl.required && !attachedClientMixins && extraClientMixins.isNotEmpty() && obj.containsKey("client")) {
                val existing = (obj["client"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableList() ?: mutableListOf()
                for (simple in extraClientMixins) {
                    if (simple !in existing) {
                        existing.add(simple)
                        changed = true
                    }
                }
                obj["client"] = buildJsonArray { existing.forEach { add(JsonPrimitive(it)) } }
                attachedClientMixins = true
            }

            if (changed) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Update mixin config compatibilityLevel to JAVA_21 and register generated client accessors",
                        decl.configName + " ($oldCompat)",
                        decl.configName + " (JAVA_21)",
                        Confidence.HIGH,
                        "fabric.h1.mixin-compat-level",
                    )
                )
                accepted.add("fabric.h1.mixin-compat-level")
                if (write) cfgPath.writeText(rendered)
            }
        }

        if (extraClientMixins.isNotEmpty() && !attachedClientMixins) {
            refusals.add(
                RuleRefusal(
                    "fabric.h1.mixin-compat-level",
                    root,
                    1,
                    "Generated client mixin(s) $extraClientMixins could not be attached to a required mixin config."
                )
            )
        }

        // 3a. Optional mixin guard plugin: for "required": false mixin configs without an existing "plugin",
        //     prove every @Mixin target class's owning optional mod ID from target SDK classpath (fail closed on
        //     unknown, core/non-optional, mixed, ambiguous owners, or plugin name collisions) and generate an
        //     IMixinConfigPlugin using Map.ofEntries(...) checking FabricLoader.isModLoaded(...).
        if (sdk.sdkPair != null) {
            val optParserCfg = ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            val optParser = JavaParser(optParserCfg)
            val optParsed = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (jf in info.allJavaFiles) {
                val res = optParser.parse(jf)
                if (res.isSuccessful && res.result.isPresent) optParsed[jf] = res.result.get()
            }
            val optAllTypes = Fabric1201AstResolver.collectProjectTypes(optParsed)
            val optTargetSolver = sdk.createTargetSolver(info)
            data class PlannedPlugin(
                val cfgPath: Path,
                val configName: String,
                val obj: MutableMap<String, kotlinx.serialization.json.JsonElement>,
                val mixinPkg: String,
                val pluginSimple: String,
                val pluginFqn: String,
                val pluginRel: String,
                val pluginPath: Path,
                val classToModId: Map<String, String>,
            )
            val candidates = mutableListOf<PlannedPlugin>()
            for (decl in info.mixinDeclarations) {
                if (decl.required) continue
                val cfgPath = decl.configPath ?: continue
                val mixinPkg = decl.packageName?.takeIf { it.isNotBlank() } ?: continue
                if (!cfgPath.isRegularFile()) continue
                val obj = Json.parseToJsonElement(cfgPath.readText()).jsonObject.toMutableMap()
                if (obj.containsKey("plugin")) continue
                val mixinNames = (decl.commonMixins + decl.clientMixins + decl.serverMixins).distinct()
                if (mixinNames.isEmpty()) continue
                val classToModId = linkedMapOf<String, String>()
                var allProved = true
                for (mName in mixinNames) {
                    val mFqn = "$mixinPkg.$mName"
                    val td = optAllTypes[mFqn]
                    val cu = td?.findCompilationUnit()?.orElse(null)
                    if (td == null || cu == null) { allProved = false; break }
                    val r = Fabric1201AstResolver(cu, optAllTypes, typeSolver = optTargetSolver)
                    val targets = r.resolveExactMixinTargets(td)
                    if (targets == null || targets.isEmpty()) { allProved = false; break }
                    val mixinOwners = linkedSetOf<String>()
                    for (t in targets) {
                        if (t in optAllTypes || t.replace('$', '.') in optAllTypes) {
                            allProved = false
                            break
                        }
                        val ownership = sdk.resolveOptionalModOwnership(t.replace('.', '/'))
                        if (ownership !is Fabric1201SdkContext.OptionalTargetOwnership.Unique) {
                            allProved = false
                            break
                        }
                        mixinOwners.add(ownership.modId)
                    }
                    if (!allProved || mixinOwners.size != 1) { allProved = false; break }
                    classToModId[mFqn] = mixinOwners.single()
                }
                if (!allProved || classToModId.isEmpty()) continue
                val baseName = decl.configName
                    .removeSuffix(".mixins.json")
                    .removeSuffix(".json")
                    .split(Regex("[^A-Za-z0-9]+"))
                    .filter { it.isNotEmpty() }
                    .joinToString("") { part -> part.replaceFirstChar { it.uppercaseChar() } }
                if (baseName.isEmpty() || !Character.isJavaIdentifierStart(baseName[0])) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.optional-mixin-guard",
                            cfgPath,
                            1,
                            "Cannot derive valid Java class name for optional mixin config '${decl.configName}'."
                        )
                    )
                    continue
                }
                val pluginSimple = "${baseName}OptionalMixinPlugin"
                val pluginFqn = "$mixinPkg.$pluginSimple"
                val pluginRel = pluginFqn.replace('.', '/') + ".java"
                val isClientOnlyConfig = decl.commonMixins.isEmpty() && decl.serverMixins.isEmpty() && decl.clientMixins.isNotEmpty()
                val pluginRoot = if (isClientOnlyConfig && info.isSplitEnvironment) info.clientJavaRoot else info.primaryJavaRoot
                val pluginPath = pluginRoot.resolve(pluginRel)
                candidates.add(PlannedPlugin(cfgPath, decl.configName, obj, mixinPkg, pluginSimple, pluginFqn, pluginRel, pluginPath, classToModId))
            }
            fun hasExistingCollision(cand: PlannedPlugin): Boolean {
                if (optAllTypes.keys.any { it.equals(cand.pluginFqn, ignoreCase = true) }) return true
                if (generatedRelLower.contains(cand.pluginRel.replace('\\', '/').lowercase())) return true
                return info.javaRoots.any { rootDir ->
                    val p = rootDir.resolve(cand.pluginRel)
                    if (Files.exists(p)) return@any true
                    val parent = p.parent
                    if (parent != null && Files.isDirectory(parent)) {
                        Files.list(parent).use { s ->
                            s.anyMatch { it.fileName.toString().equals(p.fileName.toString(), ignoreCase = true) }
                        }
                    } else false
                }
            }
            fun escapeJava(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
            val byFqnLower = candidates.groupBy { it.pluginFqn.lowercase() }
            for (cand in candidates) {
                val crossConfigCollision = (byFqnLower[cand.pluginFqn.lowercase()]?.size ?: 0) > 1
                if (crossConfigCollision || hasExistingCollision(cand)) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h1.optional-mixin-guard",
                            cand.cfgPath,
                            1,
                            "Generated optional mixin guard plugin '${cand.pluginFqn}' collides with existing or conflicting class '${cand.pluginRel}'; refusing to overwrite."
                        )
                    )
                    continue
                }
                val mapEntries = cand.classToModId.entries.joinToString(",\n        ") { (k, v) ->
                    "Map.entry(\"${escapeJava(k)}\", \"${escapeJava(v)}\")"
                }
                val pluginSrc = """package ${cand.mixinPkg};

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Generated guard plugin for optional mixin config `${cand.configName}`.
 * Applies each mixin ONLY when its owning optional mod is loaded (fails loudly if present and broken).
 */
public final class ${cand.pluginSimple} implements IMixinConfigPlugin {
    private static final Map<String, String> REQUIRED_MODS = Map.ofEntries(
        $mapEntries
    );

    @Override
    public void onLoad(String mixinPackage) {}

    @Override
    public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String modId = REQUIRED_MODS.get(mixinClassName);
        return modId == null || FabricLoader.getInstance().isModLoaded(modId);
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() { return null; }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
"""
                cand.obj["plugin"] = JsonPrimitive(cand.pluginFqn)
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(cand.obj)) + "\n"
                changes.add(
                    Change(
                        cand.cfgPath,
                        1,
                        "Guard optional mixin config '${cand.configName}' with generated IMixinConfigPlugin checking FabricLoader.isModLoaded",
                        cand.configName,
                        "${cand.pluginSimple} (${cand.classToModId.values.distinct().joinToString(",")})",
                        Confidence.HIGH,
                        "fabric.h1.optional-mixin-guard",
                    )
                )
                changes.add(
                    Change(
                        cand.pluginPath,
                        1,
                        "Generate optional mixin guard plugin ${cand.pluginSimple}",
                        "(generated)",
                        cand.pluginRel,
                        Confidence.HIGH,
                        "fabric.h1.optional-mixin-guard",
                    )
                )
                accepted.add("fabric.h1.optional-mixin-guard")
                if (write) {
                    Files.createDirectories(cand.pluginPath.parent)
                    cand.pluginPath.writeText(pluginSrc)
                    cand.cfgPath.writeText(rendered)
                }
            }
        }

        // 3b. Update pack.mcmeta pack_format for Minecraft 1.21.1 (resource=34, data=48)
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        for (resRoot in info.resourceRoots) {
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(metadata.readText().removePrefix("\uFEFF")).jsonObject
            } catch (ex: Exception) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.pack-mcmeta",
                        metadata,
                        1,
                        "Invalid pack.mcmeta JSON: ${ex.message}"
                    )
                )
                continue
            }
            if ("overlays" in document) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.pack-mcmeta",
                        metadata,
                        1,
                        "Pack overlays require separately migrated format contracts: $metadata"
                    )
                )
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h1.pack-mcmeta",
                        metadata,
                        1,
                        "Missing 'pack' object in pack.mcmeta: $metadata"
                    )
                )
                continue
            }
            val basePack = pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") }
            val updatedPackFields = when {
                hasAssets && !hasData -> basePack + ("pack_format" to JsonPrimitive(34))
                hasData && !hasAssets -> basePack + ("pack_format" to JsonPrimitive(48))
                else -> basePack + mapOf(
                    "pack_format" to JsonPrimitive(48),
                    "supported_formats" to buildJsonObject {
                        put("min_inclusive", JsonPrimitive(34))
                        put("max_inclusive", JsonPrimitive(48))
                    },
                )
            }
            val migrated = JsonObject(document + ("pack" to JsonObject(updatedPackFields)))
            if (migrated != document) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                val beforeFmt = pack["pack_format"]?.toString() ?: "(none)"
                val afterFmt = if (hasAssets && !hasData) "34" else if (hasData && !hasAssets) "48" else "48 [34..48]"
                changes.add(
                    Change(
                        metadata,
                        1,
                        "Migrate pack.mcmeta format for Minecraft 1.21.1 ($afterFmt)",
                        "pack_format=$beforeFmt",
                        "pack_format=$afterFmt",
                        Confidence.HIGH,
                        "fabric.h1.pack-mcmeta",
                    )
                )
                accepted.add("fabric.h1.pack-mcmeta")
                if (write) metadata.writeText(rendered)
            }
        }

        // 3c. Rename 1.20.1 plural data pack directories to 1.21 singular directories (pack_format 48)
        for (resRoot in info.resourceRoots) {
            val dataDir = resRoot.resolve("data")
            if (!Files.isDirectory(dataDir)) continue
            val namespaces = Files.list(dataDir).use { stream ->
                stream.filter { Files.isDirectory(it) }.sorted().toList()
            }
            for (nsDir in namespaces) {
                fun migratePluralDir(oldDir: Path, newDir: Path) {
                    if (!Files.isDirectory(oldDir)) return
                    val filesToMove = Files.walk(oldDir).use { s ->
                        s.filter { Files.isRegularFile(it) }.sorted().toList()
                    }
                    if (filesToMove.isEmpty()) return
                    var blocked = false
                    for (srcFile in filesToMove) {
                        val rel = oldDir.relativize(srcFile)
                        val dstFile = newDir.resolve(rel)
                        if (Files.exists(dstFile)) {
                            val same = dstFile.isRegularFile() && Files.readAllBytes(srcFile).contentEquals(Files.readAllBytes(dstFile))
                            if (!same) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h1.datapack-singular-dirs",
                                        srcFile,
                                        1,
                                        "[AMBIGUOUS_TARGET] Both plural '${info.relativeUnix(srcFile)}' and differing singular '${info.relativeUnix(dstFile)}' exist."
                                    )
                                )
                                blocked = true
                            }
                        }
                    }
                    if (blocked) return
                    changes.add(
                        Change(
                            oldDir,
                            1,
                            "Rename 1.20.1 data pack directory '${info.relativeUnix(oldDir)}' to 1.21 singular '${info.relativeUnix(newDir)}' (${filesToMove.size} file(s))",
                            info.relativeUnix(oldDir),
                            info.relativeUnix(newDir),
                            Confidence.HIGH,
                            "fabric.h1.datapack-singular-dirs",
                        )
                    )
                    accepted.add("fabric.h1.datapack-singular-dirs")
                    if (write) {
                        for (srcFile in filesToMove) {
                            val rel = oldDir.relativize(srcFile)
                            val dstFile = newDir.resolve(rel)
                            Files.createDirectories(dstFile.parent)
                            if (Files.exists(dstFile)) {
                                Files.deleteIfExists(srcFile)
                            } else {
                                Files.move(srcFile, dstFile)
                            }
                        }
                        // Clean up now-empty plural directories bottom-up
                        Files.walk(oldDir).use { s ->
                            s.sorted(Comparator.reverseOrder()).forEach { p ->
                                if (Files.isDirectory(p) && Files.list(p).use { it.findAny().isEmpty }) {
                                    Files.deleteIfExists(p)
                                }
                            }
                        }
                    }
                }
                for ((plural, singular) in singularDataDirs) {
                    migratePluralDir(nsDir.resolve(plural), nsDir.resolve(singular))
                }
                val tagsDir = nsDir.resolve("tags")
                if (Files.isDirectory(tagsDir)) {
                    for ((plural, singular) in singularTagDirs) {
                        migratePluralDir(tagsDir.resolve(plural), tagsDir.resolve(singular))
                    }
                }
            }
        }

        // 3d. Migrate 1.20.1 vanilla + migrated custom ShapedRecipe JSON result schema to 1.21 (result.item -> result.id, cooking/stonecutting object result)
        val objectResultRecipeTypes = setOf(
            "minecraft:crafting_shaped",
            "minecraft:crafting_shapeless",
            "minecraft:smithing_transform",
        ) + sdk.migratedShapedRecipeTypeIds(root)
        val cookingRecipeTypes = setOf(
            "minecraft:smelting",
            "minecraft:blasting",
            "minecraft:smoking",
            "minecraft:campfire_cooking",
        )
        for (resRoot in info.resourceRoots) {
            val dataDir = resRoot.resolve("data")
            if (!Files.isDirectory(dataDir)) continue
            val namespaces = Files.list(dataDir).use { s -> s.filter { Files.isDirectory(it) }.sorted().toList() }
            for (nsDir in namespaces) {
                val recipeDirs = listOfNotNull(
                    nsDir.resolve("recipe").takeIf { Files.isDirectory(it) },
                    nsDir.resolve("recipes").takeIf { !write && Files.isDirectory(it) },
                )
                for (rDir in recipeDirs) {
                    val jsonFiles = Files.walk(rDir).use { s ->
                        s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.sorted().toList()
                    }
                    for (rf in jsonFiles) {
                        val rootObj = runCatching { Json.parseToJsonElement(rf.readText().removePrefix("\uFEFF")).jsonObject }.getOrNull() ?: continue
                        val recipeType = (rootObj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                        val normType = if (':' in recipeType) recipeType else "minecraft:$recipeType"
                        val resultEl = rootObj["result"] ?: continue
                        var updatedObj: JsonObject? = null
                        when {
                            normType in objectResultRecipeTypes && resultEl is JsonObject -> {
                                if ("nbt" in resultEl) {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h1.recipe-json-schema",
                                            rf,
                                            1,
                                            "[NON_LOSSLESS_FEATURE] Recipe '${info.relativeUnix(rf)}' uses legacy result.nbt which requires DataComponents migration in 1.21.1."
                                        )
                                    )
                                    continue
                                }
                                val itemVal = resultEl["item"]
                                if (itemVal != null && "id" !in resultEl) {
                                    val newResult = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
                                    for ((k, v) in resultEl) {
                                        if (k == "item") newResult["id"] = v else newResult[k] = v
                                    }
                                    val newRoot = rootObj.toMutableMap()
                                    newRoot["result"] = JsonObject(newResult)
                                    updatedObj = JsonObject(newRoot)
                                }
                            }
                            normType in cookingRecipeTypes && resultEl is JsonPrimitive && resultEl.isString -> {
                                val newRoot = rootObj.toMutableMap()
                                newRoot["result"] = buildJsonObject { put("id", resultEl) }
                                updatedObj = JsonObject(newRoot)
                            }
                            normType == "minecraft:stonecutting" && resultEl is JsonPrimitive && resultEl.isString -> {
                                val newRoot = rootObj.toMutableMap()
                                val countEl = newRoot.remove("count")
                                newRoot["result"] = buildJsonObject {
                                    put("id", resultEl)
                                    if (countEl != null) put("count", countEl)
                                }
                                updatedObj = JsonObject(newRoot)
                            }
                        }
                        if (updatedObj != null && updatedObj != rootObj) {
                            val rendered = prettyJson.encodeToString(JsonObject.serializer(), updatedObj) + "\n"
                            changes.add(
                                Change(
                                    rf,
                                    1,
                                    "Migrate 1.20.1 recipe '$normType' result schema to 1.21 result.id format",
                                    "result (1.20.1)",
                                    "result.id (1.21.1)",
                                    Confidence.HIGH,
                                    "fabric.h1.recipe-json-schema",
                                )
                            )
                            accepted.add("fabric.h1.recipe-json-schema")
                            if (write) rf.writeText(rendered)
                        }
                    }
                }
            }
        }

        // 3e. Migrate 1.20.1 loot table JSON functions to 1.21.1 (set_contents type -> component, copy_nbt -> copy_components)
        run {
            val blockEntityNbtToComponent = mapOf(
                ("Lock" to "BlockEntityTag.Lock") to "minecraft:lock",
                ("LootTable" to "BlockEntityTag.LootTable") to "minecraft:container_loot",
                ("LootTableSeed" to "BlockEntityTag.LootTableSeed") to "minecraft:container_loot",
                ("CustomName" to "BlockEntityTag.CustomName") to "minecraft:custom_name",
                ("Items" to "BlockEntityTag.Items") to "minecraft:container",
                ("Bees" to "BlockEntityTag.Bees") to "minecraft:bees",
            )
            for (resRoot in info.resourceRoots) {
                val dataDir = resRoot.resolve("data")
                if (!Files.isDirectory(dataDir)) continue
                val namespaces = Files.list(dataDir).use { s -> s.filter { Files.isDirectory(it) }.sorted().toList() }
                for (nsDir in namespaces) {
                    val lootDirs = listOfNotNull(
                        nsDir.resolve("loot_table").takeIf { Files.isDirectory(it) },
                        nsDir.resolve("loot_tables").takeIf { !write && Files.isDirectory(it) },
                    )
                    for (lDir in lootDirs) {
                        val jsonFiles = Files.walk(lDir).use { s ->
                            s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.sorted().toList()
                        }
                        for (lf in jsonFiles) {
                            val rootObj = runCatching { Json.parseToJsonElement(lf.readText().removePrefix("\uFEFF")).jsonObject }.getOrNull() ?: continue
                            var changed = false
                            var refused = false
                            fun transformEl(el: JsonElement): JsonElement = when (el) {
                                is JsonArray -> JsonArray(el.map(::transformEl))
                                is JsonObject -> {
                                    val fnRaw = (el["function"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    val fnNorm = fnRaw?.let { if (':' in it) it else "minecraft:$it" }
                                    when {
                                        fnNorm == "minecraft:set_contents" && "type" in el && "component" !in el -> {
                                            changed = true
                                            val mapped = linkedMapOf<String, JsonElement>()
                                            for ((k, v) in el) {
                                                if (k == "type") {
                                                    mapped["component"] = JsonPrimitive("minecraft:container")
                                                } else {
                                                    mapped[k] = transformEl(v)
                                                }
                                            }
                                            JsonObject(mapped)
                                        }
                                        fnNorm == "minecraft:copy_nbt" -> {
                                            val srcEl = el["source"]
                                            val isBlockEntitySrc = when (srcEl) {
                                                is JsonPrimitive -> srcEl.isString && srcEl.content == "block_entity"
                                                is JsonObject -> (srcEl["type"] as? JsonPrimitive)?.content in setOf("minecraft:context", "context") &&
                                                    (srcEl["target"] as? JsonPrimitive)?.content == "block_entity"
                                                else -> false
                                            }
                                            val opsArr = el["ops"] as? JsonArray
                                            val mappedComponents = linkedSetOf<String>()
                                            var allOpsLossless = isBlockEntitySrc && opsArr != null && opsArr.isNotEmpty()
                                            if (allOpsLossless && opsArr != null) {
                                                for (opEl in opsArr) {
                                                    val opObj = opEl as? JsonObject
                                                    val opKind = (opObj?.get("op") as? JsonPrimitive)?.takeIf { it.isString }?.content
                                                    val srcKey = (opObj?.get("source") as? JsonPrimitive)?.takeIf { it.isString }?.content
                                                    val dstKey = (opObj?.get("target") as? JsonPrimitive)?.takeIf { it.isString }?.content
                                                    val comp = if (opKind == "replace" && srcKey != null && dstKey != null) {
                                                        blockEntityNbtToComponent[srcKey to dstKey]
                                                    } else null
                                                    if (comp == null) {
                                                        allOpsLossless = false
                                                        break
                                                    }
                                                    mappedComponents.add(comp)
                                                }
                                            }
                                            if (allOpsLossless) {
                                                changed = true
                                                val mapped = linkedMapOf<String, JsonElement>()
                                                mapped["function"] = JsonPrimitive("minecraft:copy_components")
                                                mapped["source"] = JsonPrimitive("block_entity")
                                                mapped["include"] = JsonArray(mappedComponents.map { JsonPrimitive(it) })
                                                el["conditions"]?.let { mapped["conditions"] = transformEl(it) }
                                                JsonObject(mapped)
                                            } else {
                                                refused = true
                                                refusals.add(
                                                    RuleRefusal(
                                                        "fabric.h1.loot-table-schema",
                                                        lf,
                                                        1,
                                                        "[NON_LOSSLESS_FEATURE] Loot table '${info.relativeUnix(lf)}' uses removed 1.20.1 minecraft:copy_nbt with non-vanilla source/ops that cannot be mapped losslessly to minecraft:copy_components."
                                                    )
                                                )
                                                el
                                            }
                                        }
                                        else -> JsonObject(el.mapValues { (_, v) -> transformEl(v) })
                                    }
                                }
                                else -> el
                            }
                            val updated = transformEl(rootObj) as JsonObject
                            if (changed && !refused && updated != rootObj) {
                                val rendered = prettyJson.encodeToString(JsonObject.serializer(), updated) + "\n"
                                changes.add(
                                    Change(
                                        lf,
                                        1,
                                        "Migrate 1.20.1 loot table functions (set_contents / copy_nbt) to 1.21.1 DataComponent schema",
                                        "loot_table (1.20.1)",
                                        "loot_table (1.21.1)",
                                        Confidence.HIGH,
                                        "fabric.h1.loot-table-schema",
                                    )
                                )
                                accepted.add("fabric.h1.loot-table-schema")
                                if (write) lf.writeText(rendered)
                            }
                        }
                    }
                }
            }
        }

        // 4. Validate zero deleted 1.20.1 imports, qualified refs, or Identifier constructors remain after apply
        if (write) {
            val updatedInfo = Fabric1201ProjectLayout.inspect(root)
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
                        RuleRefusal("fabric.h1.validate-no-deleted-imports", file, 1, "Failed to parse Java AST during validation.")
                    )
                    continue
                }
                parsedUpdated[file] = res.result.get()
            }
            val allTypes = Fabric1201AstResolver.collectProjectTypes(parsedUpdated)
            val deletedSet = deleted1201Imports.toSet()
            for ((file, cu) in parsedUpdated) {
                val resolver = Fabric1201AstResolver(cu, allTypes)
                for (imp in cu.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in deletedSet) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.validate-no-deleted-imports",
                                file,
                                imp.begin.map { it.line }.orElse(1),
                                "Deleted 1.20.1 import remains after migration: ${imp.nameAsString}"
                            )
                        )
                    }
                }
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.scope.isEmpty) continue
                    val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    if (fqn in deletedSet) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.validate-no-deleted-imports",
                                file,
                                t.begin.map { it.line }.orElse(1),
                                "Deleted 1.20.1 qualified type reference remains after migration: $fqn"
                            )
                        )
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                    if (fqn in deletedSet) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.validate-no-deleted-imports",
                                file,
                                fa.begin.map { it.line }.orElse(1),
                                "Deleted 1.20.1 qualified static reference remains after migration: $fqn"
                            )
                        )
                    }
                }
                for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                    val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (fqn == "net.minecraft.util.Identifier") {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h1.validate-no-deleted-imports",
                                file,
                                oce.begin.map { it.line }.orElse(1),
                                "Removed 1.20.1 Identifier constructor remains after migration: $oce"
                            )
                        )
                    }
                }
            }
            if (refusals.none { it.ruleId == "fabric.h1.validate-no-deleted-imports" }) {
                accepted.add("fabric.h1.validate-no-deleted-imports")
                notes.add(ReportNote("Validation", "Verified zero deleted 1.20.1 imports, qualified refs, or Identifier constructors remain across ${updatedInfo.allJavaFiles.size} Java files."))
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
