// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * Registers static or previously generated datapack registry JSON entries (`banner_pattern`, `enchantment`)
 * into the shared datagen lookup when the project does not already bootstrap that registry via a `RegistrySetBuilder`,
 * and preserves generated-dir JSON entries in `src/main/resources` so `HashCache` retains them during `:runData`.
 */
internal class Neo2612StaticDatapackRegistriesDatagen(
    private val project: Path,
    private val units: List<CompilationUnit>
) {
    private data class JsonEntry(
        val id: String,
        val namespace: String,
        val relPath: String,
        val file: Path,
        val fromGenerated: Boolean,
        val rawText: String,
        val json: JsonObject
    )

    private val module = GradleModLayout.modModule(project)
    private val active = hasGatherDataLookup()
    private val preserved = linkedMapOf<Path, String>()
    private val retired = linkedMapOf<Path, String>()
    private val builtBootstraps: List<Neo2612DatagenRegistryBootstrap>

    init {
        builtBootstraps = if (!active) emptyList() else listOfNotNull(
            bannerPatternBootstrap(),
            enchantmentBootstrap()
        )
    }

    fun bootstraps(): List<Neo2612DatagenRegistryBootstrap> = builtBootstraps

    fun preservedResources(): Map<Path, String> = preserved.toMap()

    fun retiredFiles(): Map<Path, String> = retired.toMap()

    private fun hasGatherDataLookup(): Boolean = units.any { unit ->
        unit.findAll(MethodDeclaration::class.java).any { method ->
            val event = method.parameters.filter(::gatherDataParameter).singleOrNull() ?: return@any false
            method.body.isPresent && method.findAll(MethodCallExpr::class.java).any { call ->
                call.nameAsString == "getLookupProvider" &&
                    call.arguments.isEmpty() &&
                    (call.scope.orElse(null) as? NameExpr)?.nameAsString == event.nameAsString &&
                    runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == GATHER_DATA
            }
        }
    }

    private fun gatherDataParameter(parameter: Parameter): Boolean =
        runCatching { parameter.type.resolve().describe() }.getOrNull() in GATHER_EVENTS

    private fun isAlreadyBootstrapped(registryConstant: String): Boolean = units.any { unit ->
        unit.findAll(MethodCallExpr::class.java).any { call ->
            if (call.nameAsString != "add" || call.arguments.size != 2) return@any false
            val arg0 = call.getArgument(0) as? FieldAccessExpr ?: return@any false
            if (arg0.nameAsString != registryConstant) return@any false
            val scopeName = arg0.scope.toString()
            scopeName == "Registries" || scopeName == "net.minecraft.core.registries.Registries"
        }
    }

    private fun scanJsonEntries(folderName: String): List<JsonEntry> {
        val seen = linkedMapOf<String, JsonEntry>()
        val roots = listOf(
            module.resolve("src/main/resources/data") to false,
            module.resolve("src/generated/resources/data") to true
        )
        for ((dataRoot, isGenerated) in roots) {
            if (!dataRoot.isDirectory()) continue
            for (namespaceDir in dataRoot.listDirectoryEntries().filter { it.isDirectory() }.sorted()) {
                val ns = namespaceDir.name
                if (!ns.matches(NAMESPACE)) continue
                val folder = namespaceDir.resolve(folderName)
                if (!folder.isDirectory()) continue
                val files = Files.walk(folder).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList()
                }
                for (file in files) {
                    val relPath = folder.relativize(file).invariantSeparatorsPathString.removeSuffix(".json")
                    val id = "$ns:$relPath"
                    if (!id.matches(ID) || id in seen) continue
                    val rawText = runCatching { file.readText() }.getOrNull() ?: continue
                    val obj = runCatching { Json.parseToJsonElement(rawText).jsonObject }.getOrNull() ?: continue
                    seen[id] = JsonEntry(id, ns, relPath, file, isGenerated, rawText, obj)
                }
            }
        }
        return seen.values.sortedBy { it.id }
    }

    private fun preserveIfGenerated(folderName: String, entry: JsonEntry) {
        if (!entry.fromGenerated) return
        val target = module.resolve("src/main/resources/data/${entry.namespace}/$folderName/${entry.relPath}.json")
        if (!target.exists() && target !in preserved) {
            preserved[target] = entry.rawText
            retired[entry.file] = entry.rawText
        }
    }

    private fun bannerPatternBootstrap(): Neo2612DatagenRegistryBootstrap? {
        if (isAlreadyBootstrapped("BANNER_PATTERN")) return null
        val entries = scanJsonEntries("banner_pattern").mapNotNull { entry ->
            val assetId = (entry.json["asset_id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val translationKey = (entry.json["translation_key"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            Triple(entry, assetId, translationKey)
        }
        if (entries.isEmpty()) return null
        val source = buildString {
            append("    private static void bootstrapBannerPatterns(\n")
            append("            net.minecraft.data.worldgen.BootstrapContext<net.minecraft.world.level.block.entity.BannerPattern> context) {\n")
            for ((entry, assetId, translationKey) in entries) {
                preserveIfGenerated("banner_pattern", entry)
                append("        context.register(\n")
                append("                net.minecraft.resources.ResourceKey.create(\n")
                append("                        net.minecraft.core.registries.Registries.BANNER_PATTERN,\n")
                append("                        net.minecraft.resources.Identifier.parse(${javaString(entry.id)})),\n")
                append("                new net.minecraft.world.level.block.entity.BannerPattern(\n")
                append("                        net.minecraft.resources.Identifier.parse(${javaString(assetId)}),\n")
                append("                        ${javaString(translationKey)}));\n")
            }
            append("    }\n")
        }
        return Neo2612DatagenRegistryBootstrap(
            registry = "BANNER_PATTERN",
            method = "bootstrapBannerPatterns",
            source = source,
            notes = listOf(
                ReportNote(
                    "Static banner-pattern datagen registry",
                    "Registered ${entries.size} static/generated banner pattern${if (entries.size == 1) "" else "s"} " +
                        "into the shared 26.1.2 datagen lookup and preserved generated definitions in src/main/resources."
                )
            )
        )
    }

    private fun enchantmentBootstrap(): Neo2612DatagenRegistryBootstrap? {
        if (isAlreadyBootstrapped("ENCHANTMENT")) return null
        val entries = scanJsonEntries("enchantment")
        if (entries.isEmpty()) return null
        val source = buildString {
            append("    private static void bootstrapEnchantments(\n")
            append("            net.minecraft.data.worldgen.BootstrapContext<net.minecraft.world.item.enchantment.Enchantment> context) {\n")
            for (entry in entries) {
                preserveIfGenerated("enchantment", entry)
                val weight = (entry.json["weight"] as? JsonPrimitive)?.intOrNull ?: 1
                val maxLevel = (entry.json["max_level"] as? JsonPrimitive)?.intOrNull ?: 1
                val minCostObj = entry.json["min_cost"] as? JsonObject
                val minBase = (minCostObj?.get("base") as? JsonPrimitive)?.intOrNull ?: 1
                val minPer = (minCostObj?.get("per_level_above_first") as? JsonPrimitive)?.intOrNull ?: 1
                val maxCostObj = entry.json["max_cost"] as? JsonObject
                val maxBase = (maxCostObj?.get("base") as? JsonPrimitive)?.intOrNull ?: 10
                val maxPer = (maxCostObj?.get("per_level_above_first") as? JsonPrimitive)?.intOrNull ?: 1
                val anvilCost = (entry.json["anvil_cost"] as? JsonPrimitive)?.intOrNull ?: 1
                val slotNames = (entry.json["slots"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(SLOT_MAP::get) }
                    ?.takeIf { it.isNotEmpty() }
                    ?: listOf("ANY")
                val slotsExpr = slotNames.joinToString(", ") { "net.minecraft.world.entity.EquipmentSlotGroup.$it" }
                append("        context.register(\n")
                append("                net.minecraft.resources.ResourceKey.create(\n")
                append("                        net.minecraft.core.registries.Registries.ENCHANTMENT,\n")
                append("                        net.minecraft.resources.Identifier.parse(${javaString(entry.id)})),\n")
                append("                net.minecraft.world.item.enchantment.Enchantment.enchantment(\n")
                append("                        net.minecraft.world.item.enchantment.Enchantment.definition(\n")
                append("                                net.minecraft.core.HolderSet.empty(),\n")
                append("                                $weight,\n")
                append("                                $maxLevel,\n")
                append("                                net.minecraft.world.item.enchantment.Enchantment.dynamicCost($minBase, $minPer),\n")
                append("                                net.minecraft.world.item.enchantment.Enchantment.dynamicCost($maxBase, $maxPer),\n")
                append("                                $anvilCost,\n")
                append("                                $slotsExpr))\n")
                append("                        .build(net.minecraft.resources.Identifier.parse(${javaString(entry.id)})));\n")
            }
            append("    }\n")
        }
        return Neo2612DatagenRegistryBootstrap(
            registry = "ENCHANTMENT",
            method = "bootstrapEnchantments",
            source = source,
            notes = listOf(
                ReportNote(
                    "Static enchantment datagen registry",
                    "Registered ${entries.size} static/generated enchantment${if (entries.size == 1) "" else "s"} " +
                        "into the shared 26.1.2 datagen lookup and preserved generated definitions in src/main/resources."
                )
            )
        )
    }

    private fun javaString(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }

    private companion object {
        const val GATHER_DATA = "net.neoforged.neoforge.data.event.GatherDataEvent"
        val GATHER_EVENTS = setOf(GATHER_DATA, "$GATHER_DATA.Client", "$GATHER_DATA.Server")
        val ID = Regex("[a-z0-9_.-]+:[a-z0-9/._-]+")
        val NAMESPACE = Regex("[a-z0-9_.-]+")
        val SLOT_MAP = mapOf(
            "any" to "ANY",
            "mainhand" to "MAINHAND",
            "offhand" to "OFFHAND",
            "hand" to "HAND",
            "feet" to "FEET",
            "legs" to "LEGS",
            "chest" to "CHEST",
            "head" to "HEAD",
            "armor" to "ARMOR",
            "body" to "BODY",
            "saddle" to "SADDLE"
        )
    }
}
