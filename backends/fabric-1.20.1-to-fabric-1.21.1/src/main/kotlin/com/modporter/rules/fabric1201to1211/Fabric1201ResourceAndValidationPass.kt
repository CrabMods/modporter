package com.modporter.rules.fabric1201to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import com.modporter.rules.fabric1201to1211.Fabric1201ProjectLayout.MinecraftRange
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

/**
 * Emits generated Java helpers/accessors/initializers, updates fabric.mod.json
 * and mixin configurations for Java 21 / Fabric Loader 0.18.4, and validates
 * that no deleted 1.20.1 symbols or client/server boundary leaks remain.
 */
internal class Fabric1201ResourceAndValidationPass(
    sdk: Fabric1201SdkContext,
) : Fabric1201ProjectPass(sdk, endsRun = true) {
    override val name = "Fabric 1.20.1 -> 1.21.1 Resources & Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric.h1.emit-generated-java",
        "fabric.h1.emit-generated-resource",
        "fabric.h1.fabric-mod-json",
        "fabric.h1.mixin-compat-level",
        "fabric.h1.retire-empty-mixin-entry",
        "fabric.h1.mixin-client-relocation",
        "fabric.h1.optional-mixin-guard",
        "fabric.h1.pack-mcmeta",
        "fabric.h1.datapack-singular-dirs",
        "fabric.h1.recipe-json-schema",
        "fabric.h1.loot-table-schema",
        "fabric.h1.advancement-json-schema",
        "fabric.h1.validate-no-deleted-imports",
        "fabric.h1.mixin-shadow-validation",
        "fabric.h1.mixin-target-validation",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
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

    override fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1201ProjectLayout.inspect(root)
        val staging = sdk.staging(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        // 1. Write generated Java helpers without overwriting differing user files
        val generatedRelLower = linkedSetOf<String>()
        for (gen in sdk.generatedJava(root)) {
            val targetRoot = if (gen.clientSide && info.isSplitEnvironment) info.clientJavaRoot else info.primaryJavaRoot
            val target = targetRoot.resolve(gen.relPath)
            val collides = staging.exists(target) && (!staging.isRegularFile(target) || staging.readText(target) != gen.source)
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
                staging.stageWrite(target, gen.source)
            }
        }

        // 1b. Write/merge generated resources (e.g., assets/minecraft/atlases/gui.json, data/<ns>/painting_variant/*.json)
        for (res in sdk.generatedResources(root)) {
            val target = info.primaryResourceRoot.resolve(res.relPath)
            if (res.atlasSourceType == null && staging.exists(target) && (!staging.isRegularFile(target) || staging.readText(target) != res.content)) {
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
            val contentToWrite = if (res.atlasSourceType != null && staging.isRegularFile(target)) {
                val existing = Json.parseToJsonElement(staging.readText(target)).jsonObject.toMutableMap()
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
                    if (staging.isRegularFile(target)) res.relPath else "(generated)",
                    res.relPath,
                    Confidence.HIGH,
                    "fabric.h1.emit-generated-resource",
                )
            )
            accepted.add("fabric.h1.emit-generated-resource")
            if (write) {
                staging.stageWrite(target, contentToWrite)
            }
        }

        // 2. Update fabric.mod.json across root and pure-Fabric subprojects (loader range + generated entrypoints)
        val allFmjs = buildList {
            info.fabricModJson?.let { add(it) }
            for (rr in info.resourceRoots) {
                val cand = rr.resolve("fabric.mod.json")
                if (cand.isRegularFile() && cand !in this) add(cand)
            }
        }
        for (fmj in allFmjs) {
            if (!fmj.isRegularFile()) continue
            val isPrimaryFmj = (fmj == info.fabricModJson)
            val orig = fmj.readText().removePrefix("\uFEFF")
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            var changed = false

            val mainEntries = if (isPrimaryFmj) sdk.mainEntrypoints(root) else emptyList()
            val clientEntries = if (isPrimaryFmj) sdk.clientEntrypoints(root) else emptyList()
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
                depsMap["minecraft"]?.let { requirement ->
                    val alternatives = if (requirement is JsonArray) requirement else listOf(requirement)
                    val ranges = alternatives.map { element ->
                        val literal = (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                            ?: return@map MinecraftRange.UNSUPPORTED
                        val key = Regex("""\$\{([A-Za-z0-9_.-]+)\}""").matchEntire(literal)?.groupValues?.get(1)
                        if (key == null) return@map Fabric1201ProjectLayout.minecraftRange(literal)
                        // Prove the effective expansion from the staged properties, not the source value.
                        val props = root.resolve("gradle.properties")
                        if (!staging.isRegularFile(props)) return@map MinecraftRange.UNSUPPORTED
                        val property = Regex("""\s*${Regex.escape(key)}\s*=\s*(.+)""")
                        val value = staging.readText(props).lineSequence()
                            .mapNotNull { property.matchEntire(it)?.groupValues?.get(1) }.singleOrNull()
                        if (value == null || Fabric1201ProjectLayout.minecraftRange(value) != MinecraftRange.COMPATIBLE)
                            MinecraftRange.UNSUPPORTED else MinecraftRange.COMPATIBLE
                    }
                    when {
                        MinecraftRange.COMPATIBLE in ranges && MinecraftRange.UNSUPPORTED !in ranges -> Unit
                        MinecraftRange.RETARGET in ranges && ranges.all {
                            it == MinecraftRange.RETARGET || it == MinecraftRange.OLDER_RELEASE
                        } -> {
                            depsMap["minecraft"] = JsonPrimitive("~1.21.1")
                            depsChanged = true
                        }
                        else -> refusals.add(RuleRefusal("fabric.h1.fabric-mod-json", fmj, 1,
                            "Required Minecraft dependency does not prove 1.21.1 admission: ${ranges.joinToString()}."))
                    }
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
                if (recMc != null && recMc.isString && Fabric1201ProjectLayout.is120LockedMinecraftRange(recMc.content)) {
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
                if (write) staging.stageWrite(fmj, rendered)
            }
        }

        // Parse virtual (staged) project Java ASTs once for client-mixin relocation + optional mixin guard
        val mixinParser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        )
        val stagedJavaAsts = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
        for (jf in staging.allStagedJavaFiles(info.allJavaFiles)) {
            val res = mixinParser.parse(staging.readText(jf))
            if (res.isSuccessful && res.result.isPresent) stagedJavaAsts[jf] = res.result.get()
        }
        val stagedAllTypes = Fabric1201AstResolver.collectProjectTypes(stagedJavaAsts)

        // 3. Update *.mixins.json compatibilityLevel -> JAVA_21, register generated client mixins,
        //    retire empty mixins, and relocate client-only-target mixins from common "mixins" to "client"
        val extraClientMixins = sdk.clientMixins(root)
        val retiredMixins = sdk.retiredMixinClasses(root)
        var attachedClientMixins = false
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!staging.isRegularFile(cfgPath)) continue
            val orig = staging.readText(cfgPath).removePrefix("\uFEFF")
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            var changed = false
            val retiredRemoved = mutableListOf<String>()
            val relocatedToClient = mutableListOf<String>()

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

            val mixinPkg = decl.packageName?.takeIf { it.isNotBlank() }
            if (retiredMixins.isNotEmpty() && mixinPkg != null) {
                for (sectionKey in listOf("mixins", "client", "server")) {
                    val arr = obj[sectionKey] as? JsonArray ?: continue
                    val kept = mutableListOf<JsonElement>()
                    for (el in arr) {
                        val name = (el as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val fqn = if (name != null) "$mixinPkg.$name" else null
                        if (name != null && fqn != null && fqn in retiredMixins) {
                            retiredRemoved.add(name)
                        } else {
                            kept.add(el)
                        }
                    }
                    if (kept.size != arr.size) {
                        obj[sectionKey] = JsonArray(kept)
                    }
                }
            }

            // Relocate strictly client-targeted mixins (all @Mixin targets under net.minecraft.client.*)
            // out of common "mixins" into "client" so dedicated servers do not emit ClassNotFoundException warnings.
            if (mixinPkg != null) {
                val commonArr = obj["mixins"] as? JsonArray
                if (commonArr != null && commonArr.isNotEmpty()) {
                    val keptCommon = mutableListOf<JsonElement>()
                    val clientList = (obj["client"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }?.toMutableList()
                        ?: mutableListOf()
                    for (el in commonArr) {
                        val name = (el as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val fqn = if (name != null) "$mixinPkg.$name" else null
                        val td = fqn?.let { stagedAllTypes[it] }
                        val tdCu = td?.findCompilationUnit()?.orElse(null)
                        val isClientOnlyTarget = if (td != null && tdCu != null) {
                            val r = Fabric1201AstResolver(tdCu, stagedAllTypes, bytecodeIndex = sdk.targetIndex ?: sdk.sourceIndex)
                            val targets = r.resolveExactMixinTargets(td)
                            targets != null && targets.isNotEmpty() && targets.all { it.startsWith("net.minecraft.client.") }
                        } else false
                        if (isClientOnlyTarget && name != null) {
                            relocatedToClient.add(name)
                            if (name !in clientList) clientList.add(name)
                        } else {
                            keptCommon.add(el)
                        }
                    }
                    if (relocatedToClient.isNotEmpty()) {
                        obj["mixins"] = JsonArray(keptCommon)
                        obj["client"] = buildJsonArray { clientList.forEach { add(JsonPrimitive(it)) } }
                    }
                }
            }

            if (changed || retiredRemoved.isNotEmpty() || relocatedToClient.isNotEmpty()) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                if (changed) {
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
                }
                if (retiredRemoved.isNotEmpty()) {
                    changes.add(
                        Change(
                            cfgPath,
                            1,
                            "Remove empty retired mixin entry ${retiredRemoved.joinToString(", ")} from ${decl.configName}",
                            retiredRemoved.joinToString(", "),
                            "(retired)",
                            Confidence.HIGH,
                            "fabric.h1.retire-empty-mixin-entry",
                        )
                    )
                    accepted.add("fabric.h1.retire-empty-mixin-entry")
                }
                if (relocatedToClient.isNotEmpty()) {
                    changes.add(
                        Change(
                            cfgPath,
                            1,
                            "Relocate client-only-target mixin(s) ${relocatedToClient.joinToString(", ")} from common 'mixins' to 'client' in ${decl.configName}",
                            "mixins: [${relocatedToClient.joinToString(", ")}]",
                            "client: [${relocatedToClient.joinToString(", ")}]",
                            Confidence.HIGH,
                            "fabric.h1.mixin-client-relocation",
                        )
                    )
                    accepted.add("fabric.h1.mixin-client-relocation")
                }
                if (write) staging.stageWrite(cfgPath, rendered)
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
            val optAllTypes = stagedAllTypes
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
                if (!staging.isRegularFile(cfgPath)) continue
                val obj = Json.parseToJsonElement(staging.readText(cfgPath).removePrefix("\uFEFF")).jsonObject.toMutableMap()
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
                    staging.stageWrite(cand.pluginPath, pluginSrc)
                    staging.stageWrite(cand.cfgPath, rendered)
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
                if (write) staging.stageWrite(metadata, rendered)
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
                    val filesToMove = staging.listRegularFilesUnder(oldDir)
                    if (filesToMove.isEmpty()) return
                    var blocked = false
                    for (srcFile in filesToMove) {
                        val rel = oldDir.relativize(srcFile)
                        val dstFile = newDir.resolve(rel)
                        val blocker = staging.blockedAncestor(dstFile)
                        if (blocker != null) {
                            refusals.add(RuleRefusal(
                                "fabric.h1.datapack-singular-dirs", srcFile, 1,
                                "[AMBIGUOUS_TARGET] Cannot create '${info.relativeUnix(dstFile)}' under '${info.relativeUnix(blocker)}'."
                            ))
                            blocked = true
                            continue
                        }
                        if (staging.exists(dstFile)) {
                            val same = staging.isRegularFile(dstFile) && staging.readBytes(srcFile).contentEquals(staging.readBytes(dstFile))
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
                            if (staging.exists(dstFile)) {
                                staging.stageDelete(srcFile)
                            } else {
                                staging.stageMove(srcFile, dstFile)
                            }
                        }
                        staging.stageCleanupEmptyDir(oldDir)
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
                    nsDir.resolve("recipe"),
                    nsDir.resolve("recipes").takeIf { !write },
                )
                for (rDir in recipeDirs) {
                    val jsonFiles = staging.listRegularFilesUnder(rDir).filter { it.fileName.toString().endsWith(".json") }
                    for (rf in jsonFiles) {
                        val rootObj = runCatching { Json.parseToJsonElement(staging.readText(rf).removePrefix("\uFEFF")).jsonObject }.getOrNull() ?: continue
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
                            if (write) staging.stageWrite(rf, rendered)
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
                        nsDir.resolve("loot_table"),
                        nsDir.resolve("loot_tables").takeIf { !write },
                    )
                    for (lDir in lootDirs) {
                        val jsonFiles = staging.listRegularFilesUnder(lDir).filter { it.fileName.toString().endsWith(".json") }
                        for (lf in jsonFiles) {
                            val rootObj = runCatching { Json.parseToJsonElement(staging.readText(lf).removePrefix("\uFEFF")).jsonObject }.getOrNull() ?: continue
                            var changed = false
                            var refused = false
                            fun transformEl(el: JsonElement): JsonElement = when (el) {
                                is JsonArray -> JsonArray(el.map(::transformEl))
                                is JsonObject -> {
                                    val fnRaw = (el["function"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    val fnNorm = fnRaw?.let { if (':' in it) it else "minecraft:$it" }
                                    when {
                                        fnNorm == "minecraft:looting_enchant" -> {
                                            changed = true
                                            val mapped = linkedMapOf<String, JsonElement>()
                                            mapped["function"] = JsonPrimitive("minecraft:enchanted_count_increase")
                                            mapped["enchantment"] = JsonPrimitive("minecraft:looting")
                                            for ((k, v) in el) {
                                                if (k != "function" && k != "enchantment") {
                                                    mapped[k] = transformEl(v)
                                                }
                                            }
                                            JsonObject(mapped)
                                        }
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
                                if (write) staging.stageWrite(lf, rendered)
                            }
                        }
                    }
                }
            }
        }

        // 3f. Migrate 1.20.1 advancement JSON display.icon.item -> display.icon.id (refusing legacy icon.nbt)
        run {
            for (resRoot in info.resourceRoots) {
                val dataDir = resRoot.resolve("data")
                if (!Files.isDirectory(dataDir)) continue
                val namespaces = Files.list(dataDir).use { s -> s.filter { Files.isDirectory(it) }.sorted().toList() }
                for (nsDir in namespaces) {
                    val advDirs = listOfNotNull(
                        nsDir.resolve("advancement"),
                        nsDir.resolve("advancements").takeIf { !write },
                    )
                    for (advDir in advDirs) {
                    val advFiles = staging.listRegularFilesUnder(advDir).filter { it.fileName.toString().endsWith(".json") }
                    for (af in advFiles) {
                        val raw = staging.readText(af).removePrefix("\uFEFF")
                        val rootObj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: continue
                        val displayObj = rootObj["display"] as? JsonObject ?: continue
                        val iconObj = displayObj["icon"] as? JsonObject ?: continue
                        if (iconObj.containsKey("nbt")) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.advancement-json-schema",
                                    af,
                                    1,
                                    "[NON_LOSSLESS_FEATURE] Advancement '${info.relativeUnix(af)}' display.icon uses removed 1.20.1 'nbt' string field; cannot map losslessly to 1.21.1 DataComponents."
                                )
                            )
                            continue
                        }
                        val itemVal = iconObj["item"]
                        if (itemVal is JsonPrimitive && itemVal.isString && !iconObj.containsKey("id")) {
                            val newIcon = linkedMapOf<String, JsonElement>()
                            for ((k, v) in iconObj) {
                                if (k == "item") newIcon["id"] = v else newIcon[k] = v
                            }
                            val newDisplay = displayObj.toMutableMap()
                            newDisplay["icon"] = JsonObject(newIcon)
                            val newRoot = rootObj.toMutableMap()
                            newRoot["display"] = JsonObject(newDisplay)
                            val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(newRoot)) + "\n"
                            changes.add(
                                Change(
                                    af,
                                    1,
                                    "Migrate advancement display.icon.item to 1.21.1 display.icon.id",
                                    "display.icon.item",
                                    "display.icon.id",
                                    Confidence.HIGH,
                                    "fabric.h1.advancement-json-schema",
                                )
                            )
                            accepted.add("fabric.h1.advancement-json-schema")
                            if (write) staging.stageWrite(af, rendered)
                        }
                    }
                    }
                }
            }
        }

        // 4. Validate zero deleted 1.20.1 imports, qualified refs, or Identifier constructors remain on staged virtual Java files BEFORE flushing
        if (write) {
            val allJavaFiles = staging.allStagedJavaFiles(info.allJavaFiles)
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val parsedUpdated = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (file in allJavaFiles) {
                val res = parser.parse(staging.readText(file))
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
                notes.add(ReportNote("Validation", "Verified zero deleted 1.20.1 imports, qualified refs, or Identifier constructors remain across ${allJavaFiles.size} Java files."))
            }

            // 4b. Paired-SDK @Shadow method descriptor validation on required net.minecraft.* mixins:
            // Fails closed when a @Shadow method's exact JVM descriptor existed in 1.20.1 bytecode but is missing in 1.21.1.
            val srcIdx = sdk.sourceIndex
            val tgtIdx = sdk.targetIndex
            if (srcIdx != null && tgtIdx != null) {
                val optionalMixinFqns = buildSet {
                    for (decl in info.mixinDeclarations) {
                        if (decl.required) continue
                        val pkg = decl.packageName?.takeIf { it.isNotBlank() } ?: continue
                        for (m in decl.commonMixins + decl.clientMixins + decl.serverMixins) add("$pkg.$m")
                    }
                }
                fun toJvmDesc(type: com.github.javaparser.ast.type.Type, r: Fabric1201AstResolver): String? {
                    if (type.isVoidType) return "V"
                    if (type.isPrimitiveType) {
                        return when (type.asPrimitiveType().type) {
                            com.github.javaparser.ast.type.PrimitiveType.Primitive.BOOLEAN -> "Z"
                            com.github.javaparser.ast.type.PrimitiveType.Primitive.BYTE -> "B"
                            com.github.javaparser.ast.type.PrimitiveType.Primitive.CHAR -> "C"
                            com.github.javaparser.ast.type.PrimitiveType.Primitive.SHORT -> "S"
                            com.github.javaparser.ast.type.PrimitiveType.Primitive.INT -> "I"
                            com.github.javaparser.ast.type.PrimitiveType.Primitive.LONG -> "J"
                            com.github.javaparser.ast.type.PrimitiveType.Primitive.FLOAT -> "F"
                            com.github.javaparser.ast.type.PrimitiveType.Primitive.DOUBLE -> "D"
                            null -> return null
                        }
                    }
                    if (type.isArrayType) {
                        val elem = toJvmDesc(type.asArrayType().componentType, r) ?: return null
                        return "[$elem"
                    }
                    if (type.isClassOrInterfaceType) {
                        val fqn = r.resolveTypeFqn(type.asClassOrInterfaceType()) ?: return null
                        val ct = srcIdx.getClass(fqn) ?: tgtIdx.getClass(fqn)
                        val jvmName = (ct?.name ?: fqn).replace('.', '/')
                        return "L$jvmName;"
                    }
                    return null
                }
                fun hasMethodInHierarchy(idx: Fabric1201SdkContext.BytecodeIndex, ownerFqn: String, methodName: String, desc: String): Boolean {
                    val visited = mutableSetOf<String>()
                    val queue = ArrayDeque<String>()
                    queue.add(ownerFqn)
                    while (queue.isNotEmpty()) {
                        val cur = queue.removeFirst()
                        if (!visited.add(cur)) continue
                        if (idx.hasMethod(cur, methodName, desc)) return true
                        for (p in idx.directParents(cur)) queue.add(p)
                    }
                    return false
                }
                fun hasFieldInHierarchy(idx: Fabric1201SdkContext.BytecodeIndex, ownerFqn: String, fieldName: String, desc: String?): Boolean {
                    val visited = mutableSetOf<String>()
                    val queue = ArrayDeque<String>()
                    queue.add(ownerFqn)
                    while (queue.isNotEmpty()) {
                        val cur = queue.removeFirst()
                        if (!visited.add(cur)) continue
                        val actual = idx.fieldDescriptor(cur, fieldName)
                        if (actual != null && (desc == null || actual == desc)) return true
                        for (p in idx.directParents(cur)) queue.add(p)
                    }
                    return false
                }
                for ((file, cu) in parsedUpdated) {
                    val r = Fabric1201AstResolver(cu, allTypes, bytecodeIndex = srcIdx)
                    for (td in cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
                        val tdFqn = r.typeDeclFqn(td).replace('$', '.')
                        if (tdFqn in optionalMixinFqns) continue
                        val mixinAnn = td.annotations.firstOrNull {
                            it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin"
                        } ?: continue
                        val remapFalse = (mixinAnn as? com.github.javaparser.ast.expr.NormalAnnotationExpr)?.pairs
                            ?.firstOrNull { it.nameAsString == "remap" }?.value?.toString() == "false"
                        if (remapFalse) continue
                        val targets = r.resolveExactMixinTargets(td) ?: continue
                        if (targets.isEmpty() || !targets.all { it.startsWith("net.minecraft.") }) continue
                        val hasNoSuperclass = (td as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration)?.extendedTypes?.isEmpty() != false
                        for (m in td.methods) {
                            val shadowAnn = m.annotations.firstOrNull {
                                it.nameAsString == "Shadow" || it.nameAsString == "org.spongepowered.asm.mixin.Shadow"
                            } ?: continue
                            if (m.nameAsString.startsWith("shadow\$")) continue
                            val shadowNorm = shadowAnn as? com.github.javaparser.ast.expr.NormalAnnotationExpr
                            if (shadowNorm?.pairs?.any { it.nameAsString == "aliases" || (it.nameAsString == "remap" && it.value.toString() == "false") } == true) {
                                continue
                            }
                            val pDescs = m.parameters.map { toJvmDesc(it.type, r) }
                            val rDesc = toJvmDesc(m.type, r)
                            if (rDesc == null || pDescs.any { it == null }) continue
                            val desc = "(${pDescs.joinToString("")})$rDesc"
                            for (target in targets) {
                                val missingInHierarchy = hasMethodInHierarchy(srcIdx, target, m.nameAsString, desc) &&
                                    !hasMethodInHierarchy(tgtIdx, target, m.nameAsString, desc)
                                val movedOutOfDirectTarget = hasNoSuperclass &&
                                    srcIdx.hasMethod(target, m.nameAsString, desc) &&
                                    !tgtIdx.hasMethod(target, m.nameAsString, desc)
                                if (missingInHierarchy || movedOutOfDirectTarget) {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h1.mixin-shadow-validation",
                                            file,
                                            m.begin.map { it.line }.orElse(1),
                                            "[NON_LOSSLESS_FEATURE] @Shadow method ${m.nameAsString}$desc on $target existed in 1.20.1 but changed, moved out of target class, or was removed in 1.21.1 target SDK."
                                        )
                                    )
                                }
                            }
                        }
                        for (fd in td.fields) {
                            val shadowAnn = fd.annotations.firstOrNull {
                                it.nameAsString == "Shadow" || it.nameAsString == "org.spongepowered.asm.mixin.Shadow"
                            } ?: continue
                            val shadowNorm = shadowAnn as? com.github.javaparser.ast.expr.NormalAnnotationExpr
                            if (shadowNorm?.pairs?.any { it.nameAsString == "aliases" || (it.nameAsString == "remap" && it.value.toString() == "false") } == true) {
                                continue
                            }
                            for (v in fd.variables) {
                                val fName = v.nameAsString
                                if (fName.startsWith("shadow\$")) continue
                                val fDesc = toJvmDesc(v.type, r)
                                for (target in targets) {
                                    val removedByName = hasFieldInHierarchy(srcIdx, target, fName, null) &&
                                        !hasFieldInHierarchy(tgtIdx, target, fName, null)
                                    val changedDesc = !removedByName && fDesc != null &&
                                        hasFieldInHierarchy(srcIdx, target, fName, fDesc) &&
                                        !hasFieldInHierarchy(tgtIdx, target, fName, fDesc)
                                    val movedOutOfDirectTarget = hasNoSuperclass &&
                                        srcIdx.hasField(target, fName) &&
                                        !tgtIdx.hasField(target, fName)
                                    if (removedByName || changedDesc || movedOutOfDirectTarget) {
                                        refusals.add(
                                            RuleRefusal(
                                                "fabric.h1.mixin-shadow-validation",
                                                file,
                                                v.begin.map { it.line }.orElse(1),
                                                "[NON_LOSSLESS_FEATURE] @Shadow field $fName${fDesc?.let { ":$it" } ?: ""} on $target existed in 1.20.1 but changed, moved out of target class, or was removed in 1.21.1 target SDK."
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        if (targets.size == 1 && r.resolveTypeName(mixinAnn.nameAsString, mixinAnn) == "org.spongepowered.asm.mixin.Mixin") {
                            val target = targets.first()
                            val descRx = Regex("""^([A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*)(\([^)]*\).+)$""")
                            val bareRx = Regex("""^([A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*)$""")
                            for (m in td.methods) {
                                for (ann in m.annotations) {
                                    if (r.resolveTypeName(ann.nameAsString, ann) !in Fabric1201AstResolver.MIXIN_INJECTORS) continue
                                    val norm = ann as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
                                    if (norm.pairs.any {
                                            (it.nameAsString == "remap" && it.value.toString() == "false") ||
                                                (it.nameAsString == "require" && it.value.toString() == "0")
                                        }
                                    ) continue
                                    val methodVal = norm.pairs.firstOrNull { it.nameAsString == "method" }?.value ?: continue
                                    val specs = when (methodVal) {
                                        is com.github.javaparser.ast.expr.StringLiteralExpr -> listOf(methodVal.asString())
                                        is com.github.javaparser.ast.expr.ArrayInitializerExpr -> methodVal.values
                                            .filterIsInstance<com.github.javaparser.ast.expr.StringLiteralExpr>()
                                            .map { it.asString() }
                                        else -> emptyList()
                                    }
                                    val targetJvmPrefix = "L${target.replace('.', '/')};"
                                    for (rawSpec in specs) {
                                        val spec = rawSpec.trim().removePrefix(targetJvmPrefix)
                                        if (spec.isEmpty() || spec.startsWith("<") || spec.startsWith("L") ||
                                            spec.startsWith("method_") || "*" in spec || "?" in spec
                                        ) continue
                                        val dm = descRx.matchEntire(spec)
                                        val bm = if (dm == null) bareRx.matchEntire(spec) else null
                                        val missing = when {
                                            dm != null -> {
                                                val mName = dm.groupValues[1]
                                                val mDesc = dm.groupValues[2]
                                                srcIdx.hasMethod(target, mName, mDesc) && !tgtIdx.hasMethod(target, mName, mDesc)
                                            }
                                            bm != null -> {
                                                val mName = bm.groupValues[1]
                                                srcIdx.findMethods(target, mName).isNotEmpty() && tgtIdx.findMethods(target, mName).isEmpty()
                                            }
                                            else -> false
                                        }
                                        if (missing) {
                                            refusals.add(
                                                RuleRefusal(
                                                    "fabric.h1.mixin-target-validation",
                                                    file,
                                                    ann.begin.map { it.line }.orElse(1),
                                                    "[NON_LOSSLESS_FEATURE] @${ann.nameAsString} target '$rawSpec' on $target existed in 1.20.1 but changed or was removed in 1.21.1 target SDK."
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (refusals.none { it.ruleId == "fabric.h1.mixin-shadow-validation" }) {
                    accepted.add("fabric.h1.mixin-shadow-validation")
                }
                if (refusals.none { it.ruleId == "fabric.h1.mixin-target-validation" }) {
                    accepted.add("fabric.h1.mixin-target-validation")
                }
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
