package com.modporter.rules.fabric1201to1211

import java.nio.charset.StandardCharsets.UTF_8

/**
 * Loads the declarative 1-to-1 Yarn 1.20.1 -> 1.21.1 type rename table
 * (`routes/fabric1201to1211/type-renames.tsv`) and filters entries against
 * the pinned target SDK bytecode index when available.
 */
internal object Fabric1201TypeRenameTable {
    private const val RESOURCE_PATH = "/routes/fabric1201to1211/type-renames.tsv"

    private val RULE_ID_OVERRIDES = mapOf(
        "net.minecraft.client.item.TooltipContext" to "fabric.h1.tooltip-context",
        "net.minecraft.client.item.TooltipData" to "fabric.h1.tooltip-data",
        "net.minecraft.item.FoodComponent" to "fabric.h1.food-component",
    )

    val entries: Map<String, String> by lazy { loadTable() }

    fun ruleIdFor(sourceFqn: String): String =
        RULE_ID_OVERRIDES[sourceFqn] ?: "fabric.h1.type-rename"

    fun activeRenames(sdk: Fabric1201SdkContext): Map<String, String> {
        val targetIndex = sdk.targetIndex ?: return entries
        val out = linkedMapOf<String, String>()
        for ((src, dst) in entries) {
            if (targetIndex.hasClass(dst)) {
                out[src] = dst
            }
        }
        return out
    }

    private fun loadTable(): Map<String, String> {
        val stream = Fabric1201TypeRenameTable::class.java.getResourceAsStream(RESOURCE_PATH)
            ?: error("Missing required type rename table resource: $RESOURCE_PATH")
        val text = stream.bufferedReader(UTF_8).use { it.readText() }
        val map = linkedMapOf<String, String>()
        for ((idx, rawLine) in text.lineSequence().withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val cols = line.split('\t')
            require(cols.size == 2 && cols[0].isNotBlank() && cols[1].isNotBlank()) {
                "Invalid row at $RESOURCE_PATH:${idx + 1}: expected exactly 2 tab-separated columns"
            }
            val src = cols[0].trim()
            val dst = cols[1].trim()
            require(src !in map) {
                "Duplicate source type '$src' in $RESOURCE_PATH:${idx + 1}"
            }
            map[src] = dst
        }
        return map
    }
}
