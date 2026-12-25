package com.modporter.rules.fabric2612to262

import java.nio.charset.StandardCharsets.UTF_8

/**
 * Loads declarative, SDK-verified Fabric 26.1.2 -> Fabric 26.2 migration tables
 * from classpath resources under `/rules/fabric2612-fabric262/`.
 * Fails loudly on missing resources, malformed rows, or duplicate keys.
 */
internal object Fabric262RuleTables {
    private const val BASE = "/rules/fabric2612-fabric262"

    data class StaticFieldTarget(
        val newOwnerFqn: String,
        val newFieldName: String,
    )

    data class MemberDelegation(
        val ownerFqn: String,
        val kind: String, // "method" | "field-read" | "field-any"
        val oldMember: String,
        val arity: Int,
        val delegatePath: String, // e.g. "gui", "gui.hud", "hud", "gameRenderer"
        val newMember: String,
        val newKind: String, // "method" | "field"
    )

    data class CollectionFieldTarget(
        val newOwnerFqn: String,
        val collectionField: String,
        val accessorChain: String, // e.g. "red()", "weathering().exposed()", "block()"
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

    val memberDelegations: Map<Triple<String, String, Int>, MemberDelegation> by lazy {
        val out = linkedMapOf<Triple<String, String, Int>, MemberDelegation>()
        for ((lineNo, cols) in readTsv("member-delegations.tsv", expectedCols = 7)) {
            val arity = cols[3].toIntOrNull()
                ?: error("member-delegations.tsv:$lineNo invalid arity '${cols[3]}'")
            val decl = MemberDelegation(
                ownerFqn = cols[0],
                kind = cols[1],
                oldMember = cols[2],
                arity = arity,
                delegatePath = cols[4],
                newMember = cols[5],
                newKind = cols[6],
            )
            val key = Triple(decl.ownerFqn, "${decl.kind}:${decl.oldMember}", decl.arity)
            check(out.put(key, decl) == null) { "member-delegations.tsv:$lineNo duplicate key $key" }
        }
        out
    }

    val collectionFieldRewrites: Map<Pair<String, String>, CollectionFieldTarget> by lazy {
        val out = linkedMapOf<Pair<String, String>, CollectionFieldTarget>()
        for ((lineNo, cols) in readTsv("collection-field-rewrites.tsv", expectedCols = 5)) {
            val key = cols[0] to cols[1]
            val target = CollectionFieldTarget(cols[2], cols[3], cols[4])
            check(out.put(key, target) == null) { "collection-field-rewrites.tsv:$lineNo duplicate key $key" }
        }
        out
    }

    /** Exact verified methods relocated verbatim from `Gui` (26.1.2) to `Hud` (26.2). */
    val guiMovedToHudMethods: Set<String> by lazy {
        memberDelegations.values
            .filter { it.ownerFqn == "net.minecraft.client.gui.Gui" && it.kind == "method" && it.delegatePath == "hud" }
            .map { it.oldMember }
            .toSet()
    }

    private fun readTsv(fileName: String, expectedCols: Int): List<Pair<Int, List<String>>> {
        val path = "$BASE/$fileName"
        val stream = Fabric262RuleTables::class.java.getResourceAsStream(path)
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
