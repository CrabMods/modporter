package com.modporter.rules.forge1165to1122

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import kotlin.io.path.readText

// Read the forward backend's default templates from the checkout. This keeps
// generator drift visible and avoids maintaining copies of large Java files.
private val forward = Path.of(
    "backends/forge-1.12.2-to-forge-1.16.5/src/main/kotlin/com/modporter/rules/forge1122to1165"
)

private fun unquote(value: String): String = Json.parseToJsonElement(value).jsonPrimitive.content

internal fun forwardShim(pkg: String, helper: String): String {
    val file = when (helper) {
        "Loader", "BlockEnums", "Configuration" -> "ConfigAndLegacyFmlRewriter"
        "Models", "Registries", "WorldCompat" -> "LegacyModelAndFluidRewriter"
        "ResourceLocations" -> "To1165TypedApiPass"
        "Lwjgl" -> "LegacyLwjglRewriter"
        else -> error("Unknown generated fixture $helper")
    }
    val source = forward.resolve("Forge1122$file.kt").readText().replace("\r\n", "\n")
    val declaration = source.indexOf("class ModporterLegacy$helper {")
    val quotes = "\"\"\""
    val start = source.lastIndexOf(quotes + "package \$pkg;", declaration) + quotes.length
    val end = source.indexOf("\n$quotes\n", declaration) + 1
    val template = source.substring(start, end).replace("package \$pkg;", "package $pkg;")
    val disabled = Regex("""\$\{if \((?:dynamicDimensions|includeProfilerHelpers|includeAsmDataTable)\) ".*?" else (".*?")\}""")
    val noSprites = Regex("""\$\{if \(spriteOwner == null\) ("[^"]*") else (?:$quotes[\s\S]*?$quotes|"[^"]*")\}""")
    return template.replace(disabled) { unquote(it.groupValues[1]) }
        .replace(Regex("""\$\{if \(hasLwjglBridge\) $quotes[\s\S]*?$quotes else ""\}"""), "")
        .replace(noSprites) { unquote(it.groupValues[1]) }
        .replace(Regex("""\$\{(?:spriteOwner\?.*?|if \(spriteOwner != null\).*?)\}"""), "")
}

// Default registrar with no mod-specific items, tiles or entities.
internal fun forwardRegistrar(pkg: String, id: String): String = buildString {
    val source = forward.resolve("Forge1122RegistryWiringRewriter.kt").readText().replace("\r\n", "\n")
    val entities = source.substringAfter("private val vanillaEntityTypes = listOf(").substringBefore("\n    )")
    val body = source.substringAfter("val body = buildString {").substringBefore("\n        }")
    for (line in body.lines()) {
        if ("for ((clsFqn, etExpr) in vanillaEntityTypes)" in line) {
            for (match in Regex("\"([\\w.]+)\" to \"([\\w.]+)\"").findAll(entities)) {
                val (type, value) = match.destructured
                appendLine("        ENTITY_TYPES.put($type.class, () -> $value);")
            }
        }
        if (!line.startsWith("            appendLine(")) continue
        val value = line.substringAfter("appendLine(").removeSuffix(")")
        appendLine(if (value.isEmpty()) "" else unquote(value)
            .replace("\$pkg", pkg)
            .replace("\$modIdAnnotationExpr", "\"$id\"")
            .replace("\${metadata.modId}", id))
    }
}
