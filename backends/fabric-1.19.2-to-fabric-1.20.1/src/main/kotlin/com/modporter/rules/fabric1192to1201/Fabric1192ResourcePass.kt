package com.modporter.rules.fabric1192to1201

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
        "net.minecraft.loot.context.LootContext.Dropper",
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

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false).forReport(projectDir)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true).forReport(projectDir)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()
        val passWrites = linkedMapOf<Path, String>()

        fun readEffective(p: Path): String {
            val norm = p.toAbsolutePath().normalize()
            return passWrites[norm] ?: sdk.readEffectiveText(root, norm)
        }

        fun existsEffective(p: Path): Boolean {
            val norm = p.toAbsolutePath().normalize()
            return norm in passWrites || sdk.effectiveExists(root, norm)
        }

        fun stage(p: Path, content: String) {
            passWrites[p.toAbsolutePath().normalize()] = content
        }

        // 1. Emit generated Java helpers without overwriting differing user files
        for (gen in sdk.generatedJava(root)) {
            val javaRoot = if (gen.source.contains("@Environment(EnvType.CLIENT)")) info.clientJavaRoot else info.primaryJavaRoot
            val target = javaRoot.resolve(gen.relPath).toAbsolutePath().normalize()
            val collides = existsEffective(target) && (Files.isDirectory(target) || readEffective(target) != gen.source)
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
            stage(target, gen.source)
        }

        // 2. Update fabric.mod.json (+ generated accessWidener if requested)
        val awEntries = sdk.accessWidenerEntries(root)
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = readEffective(fmj)
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            var changed = false

            if (awEntries.isNotEmpty()) {
                val existingAwName = (obj["accessWidener"] as? JsonPrimitive)?.content
                val awName = existingAwName ?: "modporter-1192.accesswidener"
                val awTarget = if (existingAwName != null) {
                    info.resourceRoots.map { it.resolve(existingAwName) }.firstOrNull { existsEffective(it) }
                        ?: info.resourceRoots.first().resolve(existingAwName)
                } else {
                    info.resourceRoots.first().resolve(awName)
                }
                val existingText = if (existsEffective(awTarget) && !Files.isDirectory(awTarget)) readEffective(awTarget) else "accessWidener v2 named\n"
                val existingLines = existingText.lines().map { it.trim() }.toSet()
                val missing = awEntries.filter { it.trim() !in existingLines }
                if (missing.isNotEmpty() || !existsEffective(awTarget)) {
                    val updatedAw = buildString {
                        append(existingText.trimEnd())
                        append('\n')
                        for (entry in missing) append(entry).append('\n')
                    }
                    changes.add(Change(awTarget, 1, "Emit Fabric v2 accessWidener entries for narrowed/internal 1.20.1 APIs", "(accessWidener)", missing.joinToString("; "), Confidence.HIGH, "fabric1192.emit-generated-java"))
                    accepted.add("fabric1192.emit-generated-java")
                    stage(awTarget, updatedAw)
                }
                if (existingAwName == null) {
                    obj["accessWidener"] = JsonPrimitive(awName)
                    changed = true
                    val bf = info.buildGradleFile
                    if (bf != null && bf.isRegularFile()) {
                        val bOrig = readEffective(bf)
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
                            stage(bf, bOrig.trimEnd() + "\n" + snippet)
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
                            val s = mcEl.content.trim()
                            val openEndedLowerBound = Regex("""^>=\s*1\.19(?:\.\d+)?$""").matches(s)
                            !s.contains("\${") && "1.19" in s && "1.20" !in s && !openEndedLowerBound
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
                val rendered = (prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n")
                    .replace(Regex("""\$(?!\{)""")) { "\\u0024" }
                changes.add(Change(fmj, 1, "Update fabric.mod.json minecraft/loader dependencies and entrypoints", "fabric.mod.json (1.19.2)", "fabric.mod.json (1.20.1)", Confidence.HIGH, "fabric1192.fabric-mod-json"))
                accepted.add("fabric1192.fabric-mod-json")
                stage(fmj, rendered)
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
                    info.resourceRoots.map { it.resolve(name) }.firstOrNull { existsEffective(it) }
                }
                if (mixinFile != null) {
                    val mOrig = readEffective(mixinFile)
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
                        stage(mixinFile, rendered)
                    }
                }
            }
        }

        // 3. Migrate pack.mcmeta, smithing recipes, loot conditions, weather functions
        for (resRoot in info.resourceRoots) {
            if (!Files.isDirectory(resRoot)) continue
            migratePackMcmeta(resRoot, ::readEffective, ::stage, changes, refusals, accepted)
            migrateResourceFiles(resRoot, ::readEffective, ::stage, changes, accepted)
        }

        // 4. Validate zero deleted 1.19.2 imports or static/type refs remain (inspecting staged in-memory contents)
        if (write || sdk.stageAcrossPasses) {
            val allJavaFiles = linkedSetOf<Path>()
            for (f in info.allJavaFiles) allJavaFiles.add(f.toAbsolutePath().normalize())
            for (f in sdk.stagedJavaFiles(root)) allJavaFiles.add(f.toAbsolutePath().normalize())
            for (f in passWrites.keys) if (f.fileName.toString().endsWith(".java")) allJavaFiles.add(f)

            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val parsedUpdated = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (file in allJavaFiles) {
                val res = parser.parse(readEffective(file))
                if (!res.isSuccessful || res.result.isEmpty) {
                    refusals.add(RuleRefusal("fabric1192.validate-no-deleted-imports", file, 1, "Failed to parse Java AST during validation."))
                    continue
                }
                parsedUpdated[file] = res.result.get()
            }
            val allTypes = Fabric1192AstResolver.collectProjectTypes(parsedUpdated)
            val deletedSet = deleted1192Imports
            val deletedPackages = deletedSet.map { it.substringBeforeLast('.', "") }.filter { it.isNotEmpty() }.toSet()
            val knownWithDeleted = Fabric1192AstResolver.DEFAULT_KNOWN_TYPES + deletedSet
            for ((file, cu) in parsedUpdated) {
                val resolver = Fabric1192AstResolver(cu, allTypes, knownTypeFqns = knownWithDeleted)
                val reported = hashSetOf<Pair<Int, String>>()
                fun refuseDeleted(line: Int, fqn: String, kind: String) {
                    if (reported.add(line to fqn)) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.validate-no-deleted-imports",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] Deleted 1.19.2 $kind remains after migration: $fqn"
                            )
                        )
                    }
                }
                for (imp in cu.imports) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    if (imp.isStatic) {
                        val name = imp.nameAsString
                        if (name in deletedSet) {
                            refuseDeleted(line, name, "static import")
                        } else if (!imp.isAsterisk) {
                            val owner = name.substringBeforeLast('.', "")
                            if (owner in deletedSet) {
                                refuseDeleted(line, owner, "static import")
                            }
                        }
                    } else if (imp.isAsterisk && imp.nameAsString in setOf("net.minecraft.util.registry", "net.minecraft.tag")) {
                        refuseDeleted(line, "${imp.nameAsString}.*", "wildcard package import")
                    } else if (!imp.isAsterisk && imp.nameAsString in deletedSet) {
                        refuseDeleted(line, imp.nameAsString, "import")
                    }
                }
                val hasWildcards = cu.imports.any { !it.isStatic && it.isAsterisk }
                val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val checkUnqualified = hasWildcards || cuPkg in deletedPackages
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.scope.isEmpty && !checkUnqualified) continue
                    val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    if (fqn in deletedSet) {
                        refuseDeleted(t.begin.map { it.line }.orElse(1), fqn, "type reference")
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    val scopeFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
                    if (scopeFqn != null && scopeFqn in deletedSet) {
                        refuseDeleted(line, scopeFqn, "static field reference")
                    }
                    val selfFqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.')
                    if (selfFqn != null && selfFqn in deletedSet) {
                        refuseDeleted(line, selfFqn, "qualified static reference")
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val scopeFqn = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: continue
                    if (scopeFqn in deletedSet) {
                        refuseDeleted(mc.begin.map { it.line }.orElse(1), scopeFqn, "static method call")
                    }
                }
            }
            if (refusals.none { it.ruleId == "fabric1192.validate-no-deleted-imports" }) {
                accepted.add("fabric1192.validate-no-deleted-imports")
                notes.add(ReportNote("Validation", "Verified zero deleted 1.19.2 imports or static/type refs remain across ${allJavaFiles.size} Java files."))
            }
        }

        var reported: List<Change> = if (write && refusals.isNotEmpty()) emptyList() else changes
        if (sdk.stageAcrossPasses) {
            if (passWrites.isNotEmpty()) sdk.stageWrites(root, passWrites)
            if (refusals.isNotEmpty()) sdk.recordRefusals(root, refusals.size)
            if (write && sdk.totalRefusalCount(root) == 0) {
                val planned = sdk.plannedChanges(root)
                notes.addAll(sdk.flushStagedWrites(root))
                reported = planned + changes
            } else {
                if (write) reported = emptyList()
                sdk.discardStagedWrites(root)
            }
        } else if (write && refusals.isEmpty()) {
            notes.addAll(sdk.install.publish(root, passWrites))
        }

        return PassResult(
            passName = name,
            changes = reported,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds + reported.map { it.ruleId },
        )
    }

    private fun migratePackMcmeta(
        resRoot: Path,
        readEffective: (Path) -> String,
        stage: (Path, String) -> Unit,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        val metadata = resRoot.resolve("pack.mcmeta")
        if (!metadata.isRegularFile()) return
        val document = try {
            Json.parseToJsonElement(readEffective(metadata)).jsonObject
        } catch (ex: Exception) {
            refusals.add(RuleRefusal("fabric1192.pack-mcmeta", metadata, 1, "Invalid pack.mcmeta JSON (${ex.javaClass.simpleName})"))
            return
        }
        if ("overlays" in document) {
            refusals.add(RuleRefusal("fabric1192.pack-mcmeta", metadata, 1, "Pack overlays require separately migrated format contracts."))
            return
        }
        val pack = document["pack"] as? JsonObject
        if (pack == null) {
            refusals.add(RuleRefusal("fabric1192.pack-mcmeta", metadata, 1, "Missing 'pack' object in pack.mcmeta."))
            return
        }
        val updatedPack = pack.filterKeys { it != "pack_format" } + ("pack_format" to JsonPrimitive(15))
        val migrated = JsonObject(document + ("pack" to JsonObject(updatedPack)))
        if (migrated != document) {
            val beforeFmt = pack["pack_format"]?.toString() ?: "(none)"
            val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
            changes.add(Change(metadata, 1, "Update pack.mcmeta pack_format to 15 for Minecraft 1.20.1", "pack_format=$beforeFmt", "pack_format=15", Confidence.HIGH, "fabric1192.pack-mcmeta"))
            accepted.add("fabric1192.pack-mcmeta")
            stage(metadata, rendered)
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
        readEffective: (Path) -> String,
        stage: (Path, String) -> Unit,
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
                        val before = readEffective(file)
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
                            stage(file, after)
                        }
                    }
                    lootRx.matches(rel) -> {
                        val before = readEffective(file)
                        if ("minecraft:alternative" !in before) return@forEach
                        val parsed = runCatching { prettyJson.parseToJsonElement(before) }.getOrNull() ?: return@forEach
                        val updated = rewriteAlternativeConditions(parsed)
                        if (updated != parsed) {
                            val after = prettyJson.encodeToString(JsonElement.serializer(), updated) + "\n"
                            changes.add(Change(file, 1, "Rename minecraft:alternative loot condition to minecraft:any_of", "minecraft:alternative", "minecraft:any_of", Confidence.HIGH, "fabric1192.loot-any-of"))
                            accepted.add("fabric1192.loot-any-of")
                            stage(file, after)
                        }
                    }
                    fnRx.matches(rel) -> {
                        val before = readEffective(file)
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
                            stage(file, after)
                        }
                    }
                }
            }
        }
    }
}
