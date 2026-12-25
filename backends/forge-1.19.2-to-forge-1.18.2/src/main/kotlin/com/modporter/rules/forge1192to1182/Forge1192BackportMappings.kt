package com.modporter.rules.forge1192to1182

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/** Authoritative Forge 1.19.2 (Official) -> Forge 1.18.2 (Official) mapping tables. */
internal class Forge1192BackportMappings private constructor(
    val classRenames: Map<String, String>,
) {
    fun mapClassName(
        fqn: String,
        targetIndex: Forge1192BackportSdkIndex? = null,
        dotInner: Boolean = false,
    ): String {
        val raw = mapClassInternal(fqn, targetIndex)
        return if (dotInner) raw.replace('$', '.') else raw
    }

    private fun mapClassInternal(fqn: String, targetIndex: Forge1192BackportSdkIndex?): String {
        classRenames[fqn]?.let { return it }
        if (targetIndex != null) {
            val dotParts = fqn.split('.')
            if (dotParts.size >= 2) {
                var split = dotParts.size - 1
                while (split >= 1) {
                    val outerDots = dotParts.subList(0, split).joinToString(".")
                    val innerDollar = dotParts.subList(split, dotParts.size).joinToString("$")
                    val combined = "$outerDots$$innerDollar"
                    classRenames[combined]?.let { return it }
                    if (classRenames.containsKey(outerDots)) {
                        val mappedOuter = classRenames.getValue(outerDots)
                        val candidate = "$mappedOuter$$innerDollar"
                        if (targetIndex.has(candidate)) return candidate
                        for (anc in targetIndex.ancestors(mappedOuter)) {
                            val inherited = "$anc$$innerDollar"
                            if (targetIndex.has(inherited)) return inherited
                        }
                    }
                    if (targetIndex.has(combined)) return combined
                    split--
                }
            }
            if (targetIndex.has(fqn)) return fqn
            val dollar = fqn.lastIndexOf('$')
            if (dollar > 0) {
                val outer = mapClassInternal(fqn.substring(0, dollar), targetIndex)
                val inner = fqn.substring(dollar + 1)
                val candidate = "$outer$$inner"
                if (targetIndex.has(candidate)) return candidate
                for (anc in targetIndex.ancestors(outer)) {
                    val inherited = "$anc$$inner"
                    if (targetIndex.has(inherited)) return inherited
                }
            }
        }
        return fqn
    }

    companion object {
        val INSTANCE: Forge1192BackportMappings by lazy { load() }

        private fun readTsv(path: String, gzipped: Boolean): Sequence<List<String>> {
            val stream = Forge1192BackportMappings::class.java.getResourceAsStream(path)
                ?: error("Missing forge1192to1182 mapping resource: $path")
            val raw = if (gzipped) GZIPInputStream(stream) else stream
            val reader = BufferedReader(InputStreamReader(raw, StandardCharsets.UTF_8))
            return sequence {
                reader.use {
                    while (true) {
                        val line = it.readLine() ?: break
                        if (line.isNotEmpty()) yield(line.split('\t'))
                    }
                }
            }
        }

        private fun load(): Forge1192BackportMappings {
            val clsMap = HashMap<String, String>(256)
            for (cols in readTsv("/routes/forge1192to1182/class-renames.tsv", false)) {
                if (cols.size >= 2) clsMap[cols[0]] = cols[1]
            }
            return Forge1192BackportMappings(clsMap)
        }
    }
}
