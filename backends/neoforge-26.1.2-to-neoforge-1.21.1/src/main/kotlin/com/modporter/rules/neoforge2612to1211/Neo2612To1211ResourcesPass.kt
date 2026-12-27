package com.modporter.rules.neoforge2612to1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Updates NeoForge 26.1.2 `pack.mcmeta` (`84.0`/`101.1` -> `34`/`48`) and stock cooking recipe carriers
 * to NeoForge 1.21.1. Does NOT re-pluralize data folders (1.21.1 retains singular folders).
 */
internal class Neo2612To1211ResourcesPass(
    private val context: MigrationContext,
    private val staging: NeoBackportStagingBuffer? = null
) : Pass {
    override val name = "Backport NeoForge 26.1.2 pack metadata and recipe carriers to 1.21.1"
    override val registeredRuleIds = setOf(
        "backport-standard-pack-envelope",
        "neo2612to1211-recipe-ingredient",
        "backport-looting-eligibility",
        NeoBackportItemModelResources.RULE_ID
    )
    override val order = 15
    override val migratesBuildRoot = false

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    override fun analyze(projectDir: Path): PassResult = process(projectDir, apply = false).report(projectDir)
    override fun apply(projectDir: Path): PassResult = process(projectDir, apply = true).report(projectDir, staging)

    private data class PlannedTextWrite(val file: Path, val before: String, val after: String, val isNewFile: Boolean = false)

    private fun process(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val plannedWrites = mutableListOf<PlannedTextWrite>()
        val plannedItemDeletes = mutableListOf<Path>()

        val packFile = project.resolve("src/main/resources/pack.mcmeta")
        if (Files.exists(packFile, NOFOLLOW_LINKS)) {
            if (!packFile.isRegularFile(NOFOLLOW_LINKS)) {
                errors += "src/main/resources/pack.mcmeta: unsupported non-regular file"
            } else {
                val before = packFile.readText()
                try {
                    val after = convertPackMcmeta(before)
                    if (before != after) {
                        plannedWrites += PlannedTextWrite(packFile, before, after)
                        changes += Change(
                            packFile, 1,
                            "Update pack.mcmeta format from 26.1.2 (84.0/101.1) to 1.21.1 (34/48)",
                            before, after, Confidence.HIGH, "backport-standard-pack-envelope"
                        )
                    }
                } catch (e: Exception) {
                    errors += "src/main/resources/pack.mcmeta: ${e.message ?: e::class.java.simpleName}"
                }
            }
        }

        val dataRoot = project.resolve("src/main/resources/data")
        if (Files.isDirectory(dataRoot, NOFOLLOW_LINKS)) {
            try {
                val modOwnedItems = scanModOwnedItems(project)
                val recipePlan = NeoBackportRecipeIngredients.plan(project, null, modOwnedItems)
                if (recipePlan.errors().isNotEmpty()) {
                    errors += recipePlan.errors()
                } else {
                    for (edit in recipePlan.edits()) {
                        plannedWrites += PlannedTextWrite(edit.file(), edit.before(), edit.after())
                        changes += Change(
                            edit.file(), 1,
                            "Use the native 1.21.1 recipe carrier with proven item identities",
                            edit.before(), edit.after(), Confidence.HIGH, "neo2612to1211-recipe-ingredient"
                        )
                    }
                }
            } catch (e: Exception) {
                errors += "recipes: ${e.message ?: e::class.java.simpleName}"
            }
        }

        try {
            NeoBackportEnchantment.plan(project)?.let { edit ->
                plannedWrites += PlannedTextWrite(edit.file(), edit.before(), edit.after())
                changes += Change(
                    edit.file(), 1,
                    "Keep vanilla Looting eligibility on 1.21.1 and preserve the equipment drop rates",
                    edit.before(), edit.after(), Confidence.HIGH, "backport-looting-eligibility"
                )
            }
        } catch (e: Exception) {
            errors += "enchantments: ${e.message ?: e::class.java.simpleName}"
        }

        try {
            NeoBackportLootPredicates.check(project)
        } catch (e: Exception) {
            errors += "loot predicates: ${e.message ?: e::class.java.simpleName}"
        }

        val itemModelPlan = NeoBackportItemModelResources.plan(project)
        for (edit in itemModelPlan.modelEdits) {
            plannedWrites += PlannedTextWrite(edit.file, edit.before, edit.after, isNewFile = edit.before.isEmpty())
            changes += Change(
                edit.file, 1,
                "Restore 1.21.1 item model definition from 26.1.2 items envelope",
                edit.before, edit.after, Confidence.HIGH, NeoBackportItemModelResources.RULE_ID
            )
        }
        for (itemJson in itemModelPlan.restorableItemJsons) {
            val before = itemJson.readText()
            plannedItemDeletes.add(itemJson)
            changes += Change(
                itemJson, 1,
                "Remove restored forward-generated 26.1.2 item definition carrier",
                before, "", Confidence.HIGH, NeoBackportItemModelResources.RULE_ID
            )
        }
        for (unrestorable in itemModelPlan.unrestorableItemJsons) {
            errors += "${project.relativize(unrestorable)}: Unsupported 26.1.2 item model definition with no verified 1.21.1 backport rule"
        }

        if (apply && errors.isEmpty()) {
            if (staging != null) {
                for (w in plannedWrites) {
                    staging.stageTextWrite(w.file, w.before, w.after, isNewFile = w.isNewFile)
                }
                for (itemJson in plannedItemDeletes) {
                    staging.stageDelete(itemJson, pruneEmptyParentNamed = "items")
                }
            } else {
                for (w in plannedWrites) {
                    if (w.isNewFile) {
                        require(!Files.exists(w.file, NOFOLLOW_LINKS)) {
                            "Item model unexpectedly created before apply: ${w.file}"
                        }
                        w.file.parent?.let { Files.createDirectories(it) }
                        w.file.writeText(w.after)
                    } else {
                        require(!Files.isSymbolicLink(w.file) && w.file.readText() == w.before) {
                            "Resource changed after planning: ${w.file}"
                        }
                        w.file.writeText(w.after)
                    }
                }
                for (itemJson in plannedItemDeletes) {
                    require(!Files.isSymbolicLink(itemJson)) { "Linked item definition: $itemJson" }
                    Files.deleteIfExists(itemJson)
                    val parent = itemJson.parent
                    if (parent != null && Files.isDirectory(parent, NOFOLLOW_LINKS)) {
                        val empty = Files.list(parent).use { it.findAny().isEmpty }
                        if (empty && parent.fileName.toString() == "items") {
                            Files.deleteIfExists(parent)
                        }
                    }
                }
            }
        }

        return PassResult(name, changes, errors)
    }

    /**
     * Scans project Java sources for proven mod-owned item registrations declared on
     * `DeferredRegister<Item>` or `DeferredRegister.Items` bound to a literal `@Mod` namespace.
     * Returns `modid:item_path -> provenMaxStackSize` (64 default, literal `stacksTo(N)`, or 1 for `durability(...)`).
     * Never admits foreign namespaces, dynamic IDs, or unproven items.
     */
    internal fun scanModOwnedItems(project: Path): Map<String, Int> {
        val javaRoot = project.resolve("src/main/java")
        if (!Files.isDirectory(javaRoot, NOFOLLOW_LINKS)) return emptyMap()
        val parser = com.github.javaparser.JavaParser(
            com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
        )
        val units = mutableListOf<com.github.javaparser.ast.CompilationUnit>()
        Files.walk(javaRoot).use { stream ->
            val files = stream.limit(4097).filter {
                !Files.isSymbolicLink(it) && Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")
            }.sorted().toList()
            for (f in files) {
                if (staging?.isDeleted(f) == true) continue
                if (Files.size(f) > 1_048_576L) continue
                val parsed = parser.parse(staging?.readText(f) ?: f.readText())
                if (parsed.isSuccessful) parsed.result.ifPresent { units += it }
            }
        }
        // Collect literal `static final String` constants by simple name and FQN.
        val stringConsts = mutableMapOf<String, String>()
        val simpleConsts = mutableMapOf<String, MutableSet<String>>()
        for (u in units) {
            val pkg = u.packageDeclaration.map { it.nameAsString + "." }.orElse("")
            for (t in u.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
                val fqOwner = pkg + t.nameAsString
                for (f in t.fields) {
                    if (!f.isStatic || !f.isFinal) continue
                    for (v in f.variables) {
                        val init = v.initializer.orElse(null)
                        if (init != null && init.isStringLiteralExpr) {
                            val valStr = init.asStringLiteralExpr().asString()
                            stringConsts["$fqOwner.${v.nameAsString}"] = valStr
                            stringConsts["${t.nameAsString}.${v.nameAsString}"] = valStr
                            simpleConsts.getOrPut(v.nameAsString) { mutableSetOf() } += valStr
                        }
                    }
                }
            }
        }
        fun resolveConst(expr: com.github.javaparser.ast.expr.Expression): String? {
            if (expr.isStringLiteralExpr) return expr.asStringLiteralExpr().asString()
            val raw = expr.toString().trim()
            stringConsts[raw]?.let { return it }
            if ('.' !in raw) simpleConsts[raw]?.singleOrNull()?.let { return it }
            return null
        }
        // Discover @Mod namespaces
        val modIds = mutableSetOf<String>()
        for (u in units) {
            val hasMod = u.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.neoforged.fml.common.Mod" }
            for (ann in u.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java)) {
                val isMod = ann.nameAsString == "net.neoforged.fml.common.Mod" || (hasMod && ann.nameAsString == "Mod")
                if (!isMod) continue
                val valueExpr = when (ann) {
                    is com.github.javaparser.ast.expr.SingleMemberAnnotationExpr -> ann.memberValue
                    is com.github.javaparser.ast.expr.NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value
                    else -> null
                } ?: continue
                val ns = resolveConst(valueExpr) ?: continue
                if (ns.matches(Regex("[a-z0-9_.-]+"))) modIds += ns
            }
        }
        if (modIds.isEmpty()) return emptyMap()

        // Discover DeferredRegister<Item> / DeferredRegister.Items fields bound to a proven modId.
        val registersByField = mutableMapOf<String, String>() // fieldName -> modId
        val result = linkedMapOf<String, Int>()
        for (u in units) {
            val hasDr = u.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.neoforged.neoforge.registries.DeferredRegister" }
            if (!hasDr && "DeferredRegister" !in u.toString()) continue
            val unitRegisters = mutableMapOf<String, String>()
            for (f in u.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)) {
                if (!f.isStatic || !f.isFinal) continue
                for (v in f.variables) {
                    val init = v.initializer.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: continue
                    val scope = init.scope.orElse(null)?.toString() ?: continue
                    if (scope != "DeferredRegister" && scope != "net.neoforged.neoforge.registries.DeferredRegister") continue
                    val nsExpr = when {
                        init.nameAsString == "createItems" && init.arguments.size == 1 -> init.getArgument(0)
                        init.nameAsString == "create" && init.arguments.size == 2 -> {
                            val regArg = init.getArgument(0).toString()
                            if (regArg.endsWith("Registries.ITEM") || regArg.endsWith("BuiltInRegistries.ITEM")) init.getArgument(1) else null
                        }
                        else -> null
                    } ?: continue
                    val ns = resolveConst(nsExpr) ?: continue
                    if (ns in modIds) {
                        unitRegisters[v.nameAsString] = ns
                        registersByField[v.nameAsString] = ns
                    }
                }
            }
            if (unitRegisters.isEmpty()) continue
            for (call in u.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java)) {
                if (call.nameAsString !in setOf("register", "registerItem", "registerSimpleItem")) continue
                if (call.arguments.isEmpty()) continue
                val scopeName = call.scope.orElse(null)?.toString()?.substringAfterLast('.') ?: continue
                val ns = unitRegisters[scopeName] ?: continue
                val itemPath = resolveConst(call.getArgument(0)) ?: continue
                if (!itemPath.matches(Regex("[a-z0-9_./-]+"))) continue
                val fullId = "$ns:$itemPath"
                val maxStack = inferMaxStackSize(call)
                result[fullId] = if (fullId in result) minOf(result.getValue(fullId), maxStack) else maxStack
            }
        }
        return result
    }

    private fun inferMaxStackSize(call: com.github.javaparser.ast.expr.MethodCallExpr): Int {
        var limit = 64
        var sawStacksTo = false
        for (mc in call.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java)) {
            if (mc.nameAsString == "durability") return 1
            if (mc.nameAsString == "stacksTo" && mc.arguments.size == 1) {
                val arg = mc.getArgument(0)
                if (arg.isIntegerLiteralExpr) {
                    val v = arg.asIntegerLiteralExpr().asNumber().toInt()
                    if (v in 1..99) {
                        limit = v
                        sawStacksTo = true
                    } else return 1
                } else return 1
            }
        }
        // Only default to 64 when Item.Properties is visible in the factory or registerSimpleItem is used.
        if (!sawStacksTo && call.nameAsString != "registerSimpleItem") {
            val hasProps = call.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)
                .any { it.type.nameWithScope.endsWith("Properties") } || "Properties" in call.toString()
            if (!hasProps) return 1
        }
        return limit
    }

    private fun convertPackMcmeta(input: String): String {
        val root = Json.parseToJsonElement(input).jsonObject
        val pack = root["pack"]?.jsonObject ?: return input
        val srcRes = context.source.resourcePackFormat ?: 84
        val srcResMinor = context.source.resourcePackMinor ?: 0
        val dstRes = context.target.resourcePackFormat ?: 34

        // Handle 26.1.2 format fields (`min_format`/`max_format` or `pack_format`) cleanly without guessing.
        val hasMinMax = "min_format" in pack || "max_format" in pack
        val hasPackFormat = "pack_format" in pack
        if (!hasMinMax && !hasPackFormat) return input

        // Delegate to NeoBackportRecipeIngredients.packMetadata when it accepts this exact shape.
        val delegated = runCatching {
            NeoBackportRecipeIngredients.packMetadata(
                input,
                srcRes, srcResMinor,
                context.source.dataPackFormat ?: 101,
                context.source.dataPackMinor ?: 1,
                dstRes,
                context.target.dataPackFormat ?: 48
            )
        }
        if (delegated.isSuccess) return delegated.getOrThrow()

        // Explicit 26.1.2 [84, 0] / 84 resource pack_format -> 34.
        val updatedPack = buildJsonObject {
            for ((k, v) in pack) {
                when (k) {
                    "min_format", "max_format", "supported_formats" -> Unit
                    "pack_format" -> {
                        val intVal = (v as? JsonPrimitive)?.content?.toIntOrNull()
                        if (intVal == srcRes) put("pack_format", JsonPrimitive(dstRes))
                        else if (intVal == dstRes) put("pack_format", v)
                        else throw IllegalArgumentException("Unexpected pack_format $v (expected $srcRes)")
                    }
                    else -> put(k, v)
                }
            }
            if (!hasPackFormat && hasMinMax) {
                val srcData = context.source.dataPackFormat ?: 101
                val dstData = context.target.dataPackFormat ?: 48
                fun extractMajor(el: JsonElement?): Int? = when (el) {
                    is JsonArray -> (el.firstOrNull() as? JsonPrimitive)?.content?.toIntOrNull()
                    is JsonPrimitive -> el.content.substringBefore('.').toIntOrNull()
                    else -> null
                }
                val minMajor = extractMajor(pack["min_format"])
                val maxMajor = pack["max_format"]?.let(::extractMajor)
                val targetFmt = when {
                    minMajor == srcRes && (maxMajor == null || maxMajor == srcRes) -> dstRes
                    minMajor == srcData && (maxMajor == null || maxMajor == srcData) -> dstData
                    else -> null
                }
                if (targetFmt != null) {
                    put("pack_format", JsonPrimitive(targetFmt))
                } else {
                    throw IllegalArgumentException("Unsupported pack min_format/max_format envelope: ${pack["min_format"]}")
                }
            }
        }
        val updatedRoot = JsonObject(root.toMutableMap().apply { put("pack", updatedPack) })
        return prettyJson.encodeToString(JsonObject.serializer(), updatedRoot) + "\n"
    }
}
