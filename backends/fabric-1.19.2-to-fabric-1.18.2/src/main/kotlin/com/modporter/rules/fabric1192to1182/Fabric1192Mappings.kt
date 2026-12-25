package com.modporter.rules.fabric1192to1182

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets.UTF_8

/**
 * Declarative 1-to-1 reverse mapping tables for Yarn Fabric 1.19.2 -> Yarn Fabric 1.18.2.
 * Loaded from classpath resources registered in docs/rules/pipelines/fabric-1.19.2-to-fabric-1.18.2.json.
 */
internal object Fabric1192Mappings {
    private const val CLASS_RENAMES_RESOURCE = "routes/fabric1192to1182/class-renames.tsv"

    val classRenames: Map<String, String> by lazy { loadTsv(CLASS_RENAMES_RESOURCE) }

    private fun loadTsv(resourcePath: String): Map<String, String> {
        val stream = Fabric1192Mappings::class.java.classLoader.getResourceAsStream(resourcePath)
            ?: error("Missing required Fabric 1.19.2 -> 1.18.2 mapping resource: $resourcePath")
        val result = linkedMapOf<String, String>()
        BufferedReader(InputStreamReader(stream, UTF_8)).useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split('\t')
                require(parts.size == 2) { "Expected 2 tab-separated columns in $resourcePath: $line" }
                val from = parts[0].trim()
                val to = parts[1].trim()
                require(from.isNotEmpty() && to.isNotEmpty()) { "Empty entry in $resourcePath: $line" }
                val prev = result.putIfAbsent(from, to)
                require(prev == null || prev == to) { "Duplicate conflicting mapping for $from in $resourcePath" }
            }
        }
        return result
    }
}
