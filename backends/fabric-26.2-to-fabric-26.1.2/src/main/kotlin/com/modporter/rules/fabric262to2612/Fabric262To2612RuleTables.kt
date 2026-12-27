package com.modporter.rules.fabric262to2612

import java.nio.charset.StandardCharsets.UTF_8

/**
 * Loads declarative, paired-SDK-verified Fabric 26.2 -> Fabric 26.1.2 backport tables
 * from classpath resources under `/rules/fabric262-fabric2612/`.
 * Fails loudly on missing resources, malformed rows, or duplicate keys.
 */
internal object Fabric262To2612RuleTables {
    private const val BASE = "/rules/fabric262-fabric2612"

    data class StaticFieldTarget(
        val newOwnerFqn: String,
        val newFieldName: String,
    )

    data class MemberUnwrapping(
        val rootOwnerFqn: String,
        val delegatePath: String, // e.g. "gui", "gui.hud", "hud", "gameRenderer"
        val oldKind: String, // "method" | "field-any"
        val oldMember: String,
        val arity: Int,
        val newMember: String,
        val newKind: String, // "method" | "field"
    )

    data class CollectionFieldUnwrapping(
        val oldOwnerFqn: String,
        val collectionField: String,
        val accessorChain: String, // e.g. "red()", "weathering().exposed()", "block()"
        val newOwnerFqn: String,
        val newFieldName: String,
    )

    val classRenames: Map<String, String> by lazy {
        val out = linkedMapOf<String, String>()
        for ((lineNo, cols) in readTsv("class-renames.tsv", expectedCols = 2)) {
            val from = cols[0]
            val to = cols[1]
            check(from != to) { "class-renames.tsv:$lineNo self-mapping for $from" }
            check(out.put(from, to) == null) { "class-renames.tsv:$lineNo duplicate key $from" }
        }
        out
    }

    val staticFieldRelocations: Map<Pair<String, String>, StaticFieldTarget> by lazy {
        val out = linkedMapOf<Pair<String, String>, StaticFieldTarget>()
        for ((lineNo, cols) in readTsv("static-field-relocations.tsv", expectedCols = 4)) {
            val key = cols[0] to cols[1]
            val target = StaticFieldTarget(cols[2], cols[3])
            check(out.put(key, target) == null) { "static-field-relocations.tsv:$lineNo duplicate key $key" }
        }
        out
    }

    val methodRenames: Map<Triple<String, String, Int>, String> by lazy {
        val out = linkedMapOf<Triple<String, String, Int>, String>()
        for ((lineNo, cols) in readTsv("method-renames.tsv", expectedCols = 5)) {
            require(cols[0] == "M") { "method-renames.tsv:$lineNo expected kind 'M', got '${cols[0]}'" }
            val arity = cols[3].toIntOrNull()
                ?: error("method-renames.tsv:$lineNo invalid arity '${cols[3]}'")
            val key = Triple(cols[1], cols[2], arity)
            check(out.put(key, cols[4]) == null) { "method-renames.tsv:$lineNo duplicate key $key" }
        }
        out
    }

    val memberUnwrappings: List<MemberUnwrapping> by lazy {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<MemberUnwrapping>()
        for ((lineNo, cols) in readTsv("member-unwrappings.tsv", expectedCols = 7)) {
            val arity = cols[4].toIntOrNull()
                ?: error("member-unwrappings.tsv:$lineNo invalid arity '${cols[4]}'")
            val item = MemberUnwrapping(
                rootOwnerFqn = cols[0],
                delegatePath = cols[1],
                oldKind = cols[2],
                oldMember = cols[3],
                arity = arity,
                newMember = cols[5],
                newKind = cols[6],
            )
            val uniq = "${item.rootOwnerFqn}|${item.delegatePath}|${item.oldKind}|${item.oldMember}|${item.arity}"
            check(seen.add(uniq)) { "member-unwrappings.tsv:$lineNo duplicate key $uniq" }
            out.add(item)
        }
        // Longer delegate chains first (e.g. gui.hud before hud)
        out.sortedByDescending { it.delegatePath.count { ch -> ch == '.' } }
    }

    val collectionFieldUnwrappings: Map<Triple<String, String, String>, CollectionFieldUnwrapping> by lazy {
        val out = linkedMapOf<Triple<String, String, String>, CollectionFieldUnwrapping>()
        for ((lineNo, cols) in readTsv("collection-field-unwrappings.tsv", expectedCols = 5)) {
            val item = CollectionFieldUnwrapping(
                oldOwnerFqn = cols[0],
                collectionField = cols[1],
                accessorChain = cols[2],
                newOwnerFqn = cols[3],
                newFieldName = cols[4],
            )
            val key = Triple(item.oldOwnerFqn, item.collectionField, item.accessorChain)
            check(out.put(key, item) == null) { "collection-field-unwrappings.tsv:$lineNo duplicate key $key" }
        }
        out
    }

    /** Set of `(ownerFqn, collectionField)` pairs that changed to collection wrappers in 26.2. */
    val collectionFieldKeys: Set<Pair<String, String>> by lazy {
        collectionFieldUnwrappings.keys.mapTo(linkedSetOf()) { it.first to it.second }
    }

    private fun readTsv(fileName: String, expectedCols: Int): List<Pair<Int, List<String>>> {
        val path = "$BASE/$fileName"
        val stream = Fabric262To2612RuleTables::class.java.getResourceAsStream(path)
            ?: error("Missing required rule table resource: $path")
        val text = stream.bufferedReader(UTF_8).use { it.readText() }
        val rows = mutableListOf<Pair<Int, List<String>>>()
        text.lineSequence().forEachIndexed { idx, raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed
            val cols = raw.split('\t').map { it.trim() }
            require(cols.size == expectedCols && cols.all { it.isNotEmpty() }) {
                "$path:${idx + 1} expected $expectedCols non-empty tab-separated columns, got ${cols.size}: $raw"
            }
            rows.add((idx + 1) to cols)
        }
        return rows
    }
}
