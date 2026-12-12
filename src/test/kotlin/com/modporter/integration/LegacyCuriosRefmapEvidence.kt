package com.modporter.integration

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

internal object LegacyCuriosRefmapEvidence {
    private const val jarName = "curios-neoforge-9.2.3+1.21.1.jar"
    private const val jarSha = "c8e5e3be32863682e1084c9ee616978ab9e6aa66bd872873a79f2e668889fd40"
    private const val refmap = "curios.refmap.json"
    private val configNames = setOf("curios.mixins.json", "curios.neoforge.mixins.json")
    private val warning = Regex(
        """^\[[^\]]+] \[main/WARN] \[mixin/]: Reference map 'curios\.refmap\.json' for ([a-z.]+) could not be read\. If this is a development environment you can ignore this message$"""
    )
    private val mixing = Regex("""\[mixin/]: Mixing ([a-zA-Z0-9_.$]+) from ([a-z.]+) into """)

    fun configName(line: String): String? =
        warning.matchEntire(line)?.groupValues?.get(1)?.takeIf { it in configNames }

    // The official Curios artifact declares a missing map (Curios issue #618). Require evidence of actual mixin application.
    fun appliedConfigs(lines: List<String>): Set<String> = runCatching {
        val jars = lines.filter { "[ne.ne.fm.lo.mo.ModFile/LOADING]: Loading mod file " in it && "$jarName with languages " in it }
            .map { Path.of(it.substringAfter("Loading mod file ").substringBefore(" with languages ")) }.distinct()
        val jar = jars.singleOrNull() ?: return emptySet()
        if (!jar.isAbsolute || jar.fileName.toString() != jarName || Files.size(jar) != 389806L ||
            LegacyBenchmarkReceiptCache.hash(jar) != jarSha) return emptySet()
        ZipFile(jar.toFile()).use { zip ->
            if (zip.getEntry(refmap) != null) return emptySet()
            val verified = configNames.associateWith { config ->
                val entry = zip.getEntry(config) ?: return emptySet()
                val json = zip.getInputStream(entry).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                if (json["refmap"]?.jsonPrimitive?.content != refmap) return emptySet()
                listOf("mixins", "client", "server").flatMap { json[it]?.jsonArray.orEmpty() }
                    .map { it.jsonPrimitive.content }.toSet()
            }
            lines.mapNotNull { mixing.find(it) }.mapNotNull { match ->
                val (mixinClass, config) = match.destructured
                config.takeIf { mixinClass in verified[it].orEmpty() }
            }.toSet()
        }
    }.getOrDefault(emptySet())
}
