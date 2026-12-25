package com.modporter.rules.fabric1192to1201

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
import java.nio.file.LinkOption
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
 * Migrates Fabric 1.19.2 -> 1.20.1 metadata & datapack/resource files
 * (`fabric.mod.json`, `pack.mcmeta`, smithing recipes, loot `alternative` -> `any_of`,
 * weather durations) and validates that zero deleted 1.19.2 imports remain.
 */
internal class Fabric1192ResourcePass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.20.1 Resources & Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric1192.emit-generated-java",
        "fabric1192.fabric-mod-json",
        "fabric1192.pack-mcmeta",
        "fabric1192.smithing-recipes",
        "fabric1192.loot-any-of",
        "fabric1192.weather-duration",
        "fabric1192.validate-no-deleted-imports",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  "; ignoreUnknownKeys = true }

    private val extraDeleted1192Imports = setOf(
        "net.minecraft.block.Material",
        "net.minecraft.block.StoneButtonBlock",
        "net.minecraft.block.WoodenButtonBlock",
        "net.minecraft.client.gui.DrawableHelper",
        "net.minecraft.entity.damage.EntityDamageSource",
        "net.minecraft.entity.damage.ProjectileDamageSource",
        "net.minecraft.util.registry.BuiltinRegistries",
        "net.minecraft.world.gen.structure.Structures",
        "net.minecraft.network.message.MessageMetadata",
        "net.minecraft.network.message.MessageHeader",
        "net.minecraft.network.message.DecoratedContents",
        "net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder",
        "net.fabricmc.fabric.api.event.client.ClientSpriteRegistryCallback",
    )

    private val deleted1192Imports: Set<String>
        get() = sdk.classRenames.keys + extraDeleted1192Imports

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        // 1. Emit generated Java helpers without overwriting differing user files
        for (gen in sdk.generatedJava(root)) {
            val target = info.primaryJavaRoot.resolve(gen.relPath)
            val collides = Files.exists(target) && (!target.isRegularFile() || target.readText() != gen.source)
            if (collides) {
                refusals.add(
                    RuleRefusal(
                        "fabric1192.emit-generated-java",
                        target,
                        1,
                        "Generated file '${gen.relPath}' collides with existing user file; refusing to overwrite."
                    )
                )
                continue
            }
            changes.add(Change(target, 1, gen.description, "(generated)", gen.relPath, Confidence.HIGH, "fabric1192.emit-generated-java"))
            accepted.add(gen.ruleId)
            if (write) {
                Files.createDirectories(target.parent)
                target.writeText(gen.source)
            }
        }

        // 2. Update fabric.mod.json (+ generated accessWidener if requested)
        val awEntries = sdk.accessWidenerEntries(root)
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = fmj.readText()
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            var changed = false

            if (awEntries.isNotEmpty()) {
                val existingAwName = (obj["accessWidener"] as? JsonPrimitive)?.content
                val awName = existingAwName ?: "modporter-1192.accesswidener"
                val awTarget = if (existingAwName != null) {
                    info.resourceRoots.map { it.resolve(existingAwName) }.firstOrNull { it.isRegularFile() }
                        ?: info.resourceRoots.first().resolve(existingAwName)
                } else {
                    info.resourceRoots.first().resolve(awName)
                }
                val existingText = if (awTarget.isRegularFile()) awTarget.readText() else "accessWidener v2 named\n"
                val existingLines = existingText.lines().map { it.trim() }.toSet()
                val missing = awEntries.filter { it.trim() !in existingLines }
                if (missing.isNotEmpty() || !awTarget.isRegularFile()) {
                    val updatedAw = buildString {
                        append(existingText.trimEnd())
                        append('\n')
                        for (entry in missing) append(entry).append('\n')
                    }
                    changes.add(Change(awTarget, 1, "Emit Fabric v2 accessWidener entries for narrowed/internal 1.20.1 APIs", "(accessWidener)", missing.joinToString("; "), Confidence.HIGH, "fabric1192.emit-generated-java"))
                    accepted.add("fabric1192.emit-generated-java")
                    if (write) {
                        Files.createDirectories(awTarget.parent)
                        awTarget.writeText(updatedAw)
                    }
                }
                if (existingAwName == null) {
                    obj["accessWidener"] = JsonPrimitive(awName)
                    changed = true
                    val bf = info.buildGradleFile
                    if (bf != null && bf.isRegularFile()) {
                        val bOrig = bf.readText()
                        if (awName !in bOrig) {
                            val isKts = bf.fileName.toString().endsWith(".kts")
                            val relAw = root.relativize(awTarget).toString().replace('\\', '/')
                            val snippet = if (isKts) {
                                "\nloom {\n    accessWidenerPath.set(file(\"$relAw\"))\n}\n"
                            } else {
                                "\nloom {\n    accessWidenerPath = file(\"$relAw\")\n}\n"
                            }
                            changes.add(Change(bf, 1, "Register generated accessWidener '$relAw' in Loom block", "(no accessWidenerPath)", relAw, Confidence.HIGH, "fabric1192.emit-generated-java"))
                            accepted.add("fabric1192.emit-generated-java")
                            if (write) bf.writeText(bOrig.trimEnd() + "\n" + snippet)
                        }
                    }
                }
            }

            val mainEntries = sdk.mainEntrypoints(root)
            val clientEntries = sdk.clientEntrypoints(root)
            if (mainEntries.isNotEmpty() || clientEntries.isNotEmpty()) {
                val epMap = (obj["entrypoints"] as? JsonObject)?.toMutableMap() ?: linkedMapOf()
                if (mainEntries.isNotEmpty()) {
                    val existing = (epMap["main"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableList() ?: mutableListOf()
                    for (fqn in mainEntries) if (fqn !in existing) { existing.add(fqn); changed = true }
                    epMap["main"] = buildJsonArray { existing.forEach { add(JsonPrimitive(it)) } }
                }
                if (clientEntries.isNotEmpty()) {
                    val existing = (epMap["client"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableList() ?: mutableListOf()
                    for (fqn in clientEntries) if (fqn !in existing) { existing.add(fqn); changed = true }
                    epMap["client"] = buildJsonArray { existing.forEach { add(JsonPrimitive(it)) } }
                }
                obj["entrypoints"] = JsonObject(epMap)
            }

            val depsMap = (obj["depends"] as? JsonObject)?.toMutableMap()
            if (depsMap != null) {
                if (depsMap.containsKey("minecraft")) {
                    val mcEl = depsMap["minecraft"]
                    val needsUpdate = when (mcEl) {
                        is JsonPrimitive -> {
                            val s = mcEl.content
                            !s.contains("\${") && "1.19" in s && "1.20" !in s && !s.startsWith(">=")
                        }
                        is JsonArray -> {
                            val items = mcEl.mapNotNull { (it as? JsonPrimitive)?.content }
                            items.isNotEmpty() && items.all { "1.19" in it && "1.20" !in it }
                        }
                        else -> false
                    }
                    if (needsUpdate) {
                        depsMap["minecraft"] = JsonPrimitive(">=1.20.1 <1.21")
                        obj["depends"] = JsonObject(depsMap)
                        changed = true
                    }
                }
                if (depsMap.containsKey("fabricloader")) {
                    val oldLoader = (depsMap["fabricloader"] as? JsonPrimitive)?.content
                    val targetLoader = sdk.targetModsById["fabricloader"]?.version ?: "0.16.10"
                    val newLoader = ">=$targetLoader"
                    if (oldLoader != null && !oldLoader.contains("\${") && oldLoader != "*" && oldLoader != newLoader && !oldLoader.startsWith(">=$targetLoader")) {
                        depsMap["fabricloader"] = JsonPrimitive(newLoader)
                        obj["depends"] = JsonObject(depsMap)
                        changed = true
                    }
                }
            }

            if (changed) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(Change(fmj, 1, "Update fabric.mod.json minecraft/loader dependencies and entrypoints", "fabric.mod.json (1.19.2)", "fabric.mod.json (1.20.1)", Confidence.HIGH, "fabric1192.fabric-mod-json"))
                accepted.add("fabric1192.fabric-mod-json")
                if (write) fmj.writeText(rendered)
            }

            // 2b. Register any generated Mixin accessor classes in the project's primary mixins.json
            val addedMixins = sdk.mixinClasses(root)
            if (addedMixins.isNotEmpty()) {
                val mixinConfigName = (obj["mixins"] as? JsonArray)?.firstNotNullOfOrNull { el ->
                    when (el) {
                        is JsonPrimitive -> el.content
                        is JsonObject -> (el["config"] as? JsonPrimitive)?.content
                        else -> null
                    }
                }
                val mixinFile = mixinConfigName?.let { name ->
                    info.resourceRoots.map { it.resolve(name) }.firstOrNull { it.isRegularFile() }
                }
                if (mixinFile != null) {
                    val mOrig = mixinFile.readText()
                    val mObj = Json.parseToJsonElement(mOrig).jsonObject.toMutableMap()
                    val existing = (mObj["mixins"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableList() ?: mutableListOf()
                    var mChanged = false
                    for (relCls in addedMixins) {
                        if (relCls !in existing) {
                            existing.add(relCls)
                            mChanged = true
                        }
                    }
                    if (mChanged) {
                        mObj["mixins"] = buildJsonArray { existing.forEach { add(JsonPrimitive(it)) } }
                        val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(mObj)) + "\n"
                        changes.add(Change(mixinFile, 1, "Register generated Mixin accessor(s) in ${mixinFile.fileName}", "mixins.json", addedMixins.joinToString(", "), Confidence.HIGH, "fabric1192.emit-generated-java"))
                        accepted.add("fabric1192.emit-generated-java")
                        if (write) mixinFile.writeText(rendered)
                    }
                }
            }
        }

        // 3. Migrate pack.mcmeta, smithing recipes, loot conditions, weather functions
        for (resRoot in info.resourceRoots) {
            if (!Files.isDirectory(resRoot)) continue
            migratePackMcmeta(resRoot, write, changes, refusals, accepted)
            migrateResourceFiles(resRoot, write, changes, accepted)
        }

        // 4. Validate zero deleted 1.19.2 imports remain after apply
        if (write) {
            val updatedInfo = Fabric1192ProjectLayout.inspect(root)
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val parsedUpdated = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (file in updatedInfo.allJavaFiles) {
                val res = parser.parse(file)
                if (!res.isSuccessful || res.result.isEmpty) {
                    refusals.add(RuleRefusal("fabric1192.validate-no-deleted-imports", file, 1, "Failed to parse Java AST during validation."))
                    continue
                }
                parsedUpdated[file] = res.result.get()
            }
            val allTypes = Fabric1192AstResolver.collectProjectTypes(parsedUpdated)
            val deletedSet = deleted1192Imports
            for ((file, cu) in parsedUpdated) {
                val resolver = Fabric1192AstResolver(cu, allTypes)
                for (imp in cu.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in deletedSet) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.validate-no-deleted-imports",
                                file,
                                imp.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Deleted 1.19.2 import remains after migration: ${imp.nameAsString}"
                            )
                        )
                    }
                }
                val hasWildcards = cu.imports.any { !it.isStatic && it.isAsterisk }
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.scope.isEmpty && !hasWildcards) continue
                    val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    if (fqn in deletedSet) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.validate-no-deleted-imports",
                                file,
                                t.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Deleted 1.19.2 type reference remains after migration: $fqn"
                            )
                        )
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                    if (fqn in deletedSet) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.validate-no-deleted-imports",
                                file,
                                fa.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Deleted 1.19.2 qualified static reference remains after migration: $fqn"
                            )
                        )
                    }
                }
            }
            if (refusals.none { it.ruleId == "fabric1192.validate-no-deleted-imports" }) {
                accepted.add("fabric1192.validate-no-deleted-imports")
                notes.add(ReportNote("Validation", "Verified zero deleted 1.19.2 imports or qualified refs remain across ${updatedInfo.allJavaFiles.size} Java files."))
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

    private fun migratePackMcmeta(
        resRoot: Path,
        write: Boolean,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        val metadata = resRoot.resolve("pack.mcmeta")
        if (!metadata.isRegularFile()) return
        val document = try {
            Json.parseToJsonElement(metadata.readText()).jsonObject
        } catch (ex: Exception) {
            refusals.add(RuleRefusal("fabric1192.pack-mcmeta", metadata, 1, "Invalid pack.mcmeta JSON: ${ex.message}"))
            return
        }
        if ("overlays" in document) {
            refusals.add(RuleRefusal("fabric1192.pack-mcmeta", metadata, 1, "Pack overlays require separately migrated format contracts: $metadata"))
            return
        }
        val pack = document["pack"] as? JsonObject
        if (pack == null) {
            refusals.add(RuleRefusal("fabric1192.pack-mcmeta", metadata, 1, "Missing 'pack' object in pack.mcmeta: $metadata"))
            return
        }
        val updatedPack = pack.filterKeys { it != "pack_format" } + ("pack_format" to JsonPrimitive(15))
        val migrated = JsonObject(document + ("pack" to JsonObject(updatedPack)))
        if (migrated != document) {
            val beforeFmt = pack["pack_format"]?.toString() ?: "(none)"
            val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
            changes.add(Change(metadata, 1, "Update pack.mcmeta pack_format to 15 for Minecraft 1.20.1", "pack_format=$beforeFmt", "pack_format=15", Confidence.HIGH, "fabric1192.pack-mcmeta"))
            accepted.add("fabric1192.pack-mcmeta")
            if (write) metadata.writeText(rendered)
        }
    }

    private fun rewriteAlternativeConditions(value: JsonElement): JsonElement = when (value) {
        is JsonArray -> JsonArray(value.map(::rewriteAlternativeConditions))
        is JsonObject -> JsonObject(value.mapValues { (key, child) ->
            if (key == "condition" && child == JsonPrimitive("minecraft:alternative") && value["terms"] is JsonArray)
                JsonPrimitive("minecraft:any_of")
            else rewriteAlternativeConditions(child)
        })
        else -> value
    }

    private fun migrateResourceFiles(
        resRoot: Path,
        write: Boolean,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val recipeRx = Regex("""data/[^/]+/recipes/.+\.json""")
        val lootRx = Regex("""data/[^/]+/(loot_tables|loot_modifiers|predicates)/.+\.json""")
        val fnRx = Regex("""data/[^/]+/functions/.+\.mcfunction""")
        val weatherRx = Regex("""(?m)^([ \t]*(?:minecraft:)?weather[ \t]+(?:clear|rain|thunder))[ \t]+([0-9]{1,7})[ \t]*(?=\r?$)""")
        Files.walk(resRoot).use { files ->
            files.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.forEach { file ->
                val rel = resRoot.relativize(file).toString().replace('\\', '/')
                when {
                    recipeRx.matches(rel) -> {
                        val before = Files.readString(file, UTF_8)
                        if ("minecraft:smithing" !in before) return@forEach
                        val obj = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: return@forEach
                        if (obj["type"] != JsonPrimitive("minecraft:smithing")) return@forEach
                        val newMap = LinkedHashMap<String, JsonElement>(obj)
                        newMap["type"] = JsonPrimitive("minecraft:smithing_transform")
                        if (!newMap.containsKey("template")) {
                            newMap["template"] = buildJsonObject { put("item", JsonPrimitive("minecraft:netherite_upgrade_smithing_template")) }
                        }
                        val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(newMap)) + "\n"
                        if (after != before) {
                            changes.add(Change(file, 1, "Migrate legacy minecraft:smithing recipe to minecraft:smithing_transform", "minecraft:smithing", "minecraft:smithing_transform", Confidence.HIGH, "fabric1192.smithing-recipes"))
                            accepted.add("fabric1192.smithing-recipes")
                            if (write) Files.writeString(file, after, UTF_8)
                        }
                    }
                    lootRx.matches(rel) -> {
                        val before = Files.readString(file, UTF_8)
                        if ("minecraft:alternative" !in before) return@forEach
                        val parsed = runCatching { prettyJson.parseToJsonElement(before) }.getOrNull() ?: return@forEach
                        val updated = rewriteAlternativeConditions(parsed)
                        if (updated != parsed) {
                            val after = prettyJson.encodeToString(JsonElement.serializer(), updated) + "\n"
                            changes.add(Change(file, 1, "Rename minecraft:alternative loot condition to minecraft:any_of", "minecraft:alternative", "minecraft:any_of", Confidence.HIGH, "fabric1192.loot-any-of"))
                            accepted.add("fabric1192.loot-any-of")
                            if (write) Files.writeString(file, after, UTF_8)
                        }
                    }
                    fnRx.matches(rel) -> {
                        val before = Files.readString(file, UTF_8)
                        val after = weatherRx.replace(before) { m ->
                            val (cmd, raw) = m.destructured
                            when (val s = raw.toInt()) {
                                0 -> cmd
                                in 1..1_000_000 -> "$cmd ${s}s"
                                else -> m.value
                            }
                        }
                        if (after != before) {
                            changes.add(Change(file, 1, "Update weather command duration to 1.20.1 seconds suffix", before.trim(), after.trim(), Confidence.HIGH, "fabric1192.weather-duration"))
                            accepted.add("fabric1192.weather-duration")
                            if (write) Files.writeString(file, after, UTF_8)
                        }
                    }
                }
            }
        }
    }
}
