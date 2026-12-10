package com.modporter.core.transforms.structural

import java.nio.file.Path

/** Shared lexical facts over exact source strings, scoped to one structural pass. */
internal class StructuralSourceAnalysis {
    val executableSource = recentSources<String>()
    val explicitMethodRanges = recentSources<List<JavaMethodRange>>()
    val inclusiveMethodRanges = recentSources<List<JavaMethodRange>>()

    private var valueFacts: Pair<List<Pair<Path, String>>, ProjectValueFacts>? = null

    fun valueFactsFor(sources: List<Pair<Path, String>>, collect: () -> ProjectValueFacts): ProjectValueFacts {
        val previous = valueFacts
        // Source contents and traversal order both contribute to the assembled project facts.
        if (previous != null && previous.first == sources) return previous.second
        return collect().also { valueFacts = sources to it }
    }

    private fun <T> recentSources(): MutableMap<String, T> =
        object : LinkedHashMap<String, T>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>): Boolean = size > 8
        }
}
