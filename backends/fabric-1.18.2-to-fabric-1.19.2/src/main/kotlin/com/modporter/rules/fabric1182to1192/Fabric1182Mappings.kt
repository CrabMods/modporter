package com.modporter.rules.fabric1182to1192

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets.UTF_8

/**
 * Loads declarative 1-to-1 Yarn Fabric 1.18.2 -> Fabric 1.19.2 class rename tables
 * from component resources so rules remain data-driven and auditable via scripts/rules.py.
 */
internal object Fabric1182Mappings {
    private const val CLASS_RENAMES_RESOURCE = "/routes/fabric1182to1192/class-renames.tsv"

    val classRenames: Map<String, String> by lazy { loadClassRenames() }

    private fun loadClassRenames(): Map<String, String> {
        val stream = Fabric1182Mappings::class.java.getResourceAsStream(CLASS_RENAMES_RESOURCE)
            ?: error("Missing required Fabric 1.18.2 -> 1.19.2 mapping table: $CLASS_RENAMES_RESOURCE")
        val map = linkedMapOf<String, String>()
        BufferedReader(InputStreamReader(stream, UTF_8)).use { reader ->
            reader.lineSequence().forEachIndexed { idx, raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val parts = line.split('\t')
                require(parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    "Malformed row ${idx + 1} in $CLASS_RENAMES_RESOURCE: $raw"
                }
                val prev = map.put(parts[0].trim(), parts[1].trim())
                require(prev == null) {
                    "Duplicate source class '${parts[0].trim()}' in $CLASS_RENAMES_RESOURCE"
                }
            }
        }
        return map
    }
}
