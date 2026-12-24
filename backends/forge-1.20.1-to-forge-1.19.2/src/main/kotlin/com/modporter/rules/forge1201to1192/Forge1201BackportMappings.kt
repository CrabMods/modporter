package com.modporter.rules.forge1201to1192

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/** Authoritative Forge 1.20.1 (Official) -> Forge 1.19.2 (Official/SRG) mapping tables. */
internal class Forge1201BackportMappings private constructor(
    val classRenames: Map<String, String>,
    val srg1192Fields: Map<Pair<String, String>, String>,
    val srg1192Methods: Map<Triple<String, String, String>, String>,
) {
    fun mapClassName(
        fqn: String,
        targetIndex: Forge1201BackportSdkIndex? = null,
        dotInner: Boolean = false,
        catalogPrefixes: Set<String> = emptySet(),
    ): String {
        val raw = mapClassInternal(fqn, targetIndex, catalogPrefixes)
        return if (dotInner) raw.replace('$', '.') else raw
    }

    private val versionTagSuffix = Regex("""(?<=[a-zA-Z])\d+[a-z]?$""")

    private fun normalizePkgPrefix(pkg: String): String =
        pkg.split('.').joinToString(".") { it.replace(versionTagSuffix, "") }

    internal fun isCatalogPackage(fqn: String, catalogPrefixes: Set<String>): Boolean {
        if (catalogPrefixes.isEmpty()) return false
        val fqnPkg = fqn.substringBeforeLast('.', "")
        val normFqn = normalizePkgPrefix(fqn)
        val normPkg = normalizePkgPrefix(fqnPkg)
        return catalogPrefixes.any { pref ->
            fqn == pref || fqn.startsWith("$pref.") ||
                run {
                    val normPref = normalizePkgPrefix(pref)
                    normPref.isNotEmpty() && (
                        normFqn == normPref || normFqn.startsWith("$normPref.") ||
                            normPkg == normPref || normPkg.startsWith("$normPref.")
                        )
                }
        }
    }

    private fun isStandardOrJdkOrLoaderPackage(fqn: String): Boolean =
        fqn.startsWith("java.") || fqn.startsWith("javax.") ||
            fqn.startsWith("sun.") || fqn.startsWith("jdk.") ||
            fqn.startsWith("net.minecraft.") || fqn.startsWith("net.minecraftforge.") ||
            fqn.startsWith("com.mojang.") || fqn.startsWith("org.apache.") ||
            fqn.startsWith("com.google.") || fqn.startsWith("io.netty.") ||
            fqn.startsWith("it.unimi.") || fqn.startsWith("org.spongepowered.") ||
            fqn.startsWith("cpw.mods.") || fqn.startsWith("org.lwjgl.") ||
            fqn.startsWith("org.objectweb.") || fqn.startsWith("joptsimple.") ||
            fqn.startsWith("com.electronwill.")

    private fun mapClassInternal(fqn: String, targetIndex: Forge1201BackportSdkIndex?, catalogPrefixes: Set<String>): String {
        classRenames[fqn]?.let { mapped ->
            if (targetIndex == null || targetIndex.hasSourceOrBinary(mapped)) return mapped
        }
        val effectiveCatalogPrefixes = if (catalogPrefixes.isNotEmpty()) catalogPrefixes else targetIndex?.catalogPrefixes.orEmpty()
        val allowCatalog = !isStandardOrJdkOrLoaderPackage(fqn) && isCatalogPackage(fqn, effectiveCatalogPrefixes)
        if (targetIndex != null) {
            val dotParts = fqn.split('.')
            if (dotParts.size >= 2) {
                var split = dotParts.size - 1
                while (split >= 1) {
                    val outerDots = dotParts.subList(0, split).joinToString(".")
                    val innerDollar = dotParts.subList(split, dotParts.size).joinToString("$")
                    val combined = "$outerDots$$innerDollar"
                    classRenames[combined]?.let { mapped ->
                        if (targetIndex.hasSourceOrBinary(mapped)) return mapped
                    }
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
                val outer = mapClassInternal(fqn.substring(0, dollar), targetIndex, effectiveCatalogPrefixes)
                val inner = fqn.substring(dollar + 1)
                val candidate = "$outer$$inner"
                if (targetIndex.has(candidate)) return candidate
                for (anc in targetIndex.ancestors(outer)) {
                    val inherited = "$anc$$inner"
                    if (targetIndex.has(inherited)) return inherited
                }
            }
            if (allowCatalog) {
                resolveCatalogClass(fqn, targetIndex)?.let { return it }
            }
        }
        return fqn
    }

    private fun resolveCatalogClass(fqn: String, targetIndex: Forge1201BackportSdkIndex): String? {
        if (fqn in targetIndex.classes) return fqn
        val simpleName = fqn.substringAfterLast('.')
        val normOrigPkg = normalizePkgPrefix(fqn.substringBeforeLast('.', ""))
        val sameNorm = targetIndex.classes.keys.filter { cand ->
            cand.endsWith(".$simpleName") && normalizePkgPrefix(cand.substringBeforeLast('.', "")) == normOrigPkg
        }
        if (sameNorm.size == 1) return sameNorm.single()
        val samePrefix = targetIndex.classes.keys.filter { cand ->
            cand.endsWith(".$simpleName") && isCatalogPackage(cand, targetIndex.catalogPrefixes)
        }
        if (samePrefix.size == 1) return samePrefix.single()
        return null
    }

    fun srgField(owner: String, mojName: String, targetIndex: Forge1201BackportSdkIndex? = null): String? {
        srg1192Fields[owner to mojName]?.let { return it }
        if (targetIndex != null) {
            for (anc in targetIndex.ancestors(owner)) {
                srg1192Fields[anc to mojName]?.let { return it }
            }
        }
        return null
    }

    private val srg1192MethodsByOwnerDesc: Map<Pair<String, String>, List<Pair<String, String>>> by lazy {
        val grouped = HashMap<Pair<String, String>, MutableList<Pair<String, String>>>()
        for ((key, srg) in srg1192Methods) {
            grouped.getOrPut(key.first to key.third) { mutableListOf() }.add(key.second to srg)
        }
        grouped
    }

    fun srgMethod(owner: String, mojName: String, desc: String, targetIndex: Forge1201BackportSdkIndex? = null): String? {
        srg1192Methods[Triple(owner, mojName, desc)]?.let { return it }
        if (targetIndex != null) {
            for (anc in targetIndex.ancestors(owner)) {
                srg1192Methods[Triple(anc, mojName, desc)]?.let { return it }
            }
        }
        return null
    }

    fun resolveSrg1192Method(
        owner: String,
        oldSrg: String,
        newDesc: String,
        commentHint: String? = null,
        targetIndex: Forge1201BackportSdkIndex? = null,
    ): String? {
        val candidateOwners = buildList {
            add(owner)
            if (targetIndex != null) addAll(targetIndex.ancestors(owner))
        }
        for (cls in candidateOwners) {
            val entries = srg1192MethodsByOwnerDesc[cls to newDesc] ?: continue
            if (entries.any { it.second == oldSrg }) return oldSrg
        }
        for (cls in candidateOwners) {
            val entries = srg1192MethodsByOwnerDesc[cls to newDesc] ?: continue
            if (commentHint != null) {
                val hinted = entries.filter { it.first == commentHint }.map { it.second }.distinct()
                if (hinted.size == 1) return hinted.single()
            }
            val uniqueSrgs = entries.map { it.second }.distinct()
            if (uniqueSrgs.size == 1) return uniqueSrgs.single()
            return null
        }
        return null
    }

    companion object {
        val INSTANCE: Forge1201BackportMappings by lazy { load() }

        private fun readTsv(path: String, gzipped: Boolean): Sequence<List<String>> {
            val stream = Forge1201BackportMappings::class.java.getResourceAsStream(path)
                ?: error("Missing forge1201to1192 mapping resource: $path")
            val raw = if (gzipped) GZIPInputStream(stream) else stream
            val reader = BufferedReader(InputStreamReader(raw, StandardCharsets.UTF_8))
            return sequence {
                reader.use {
                    while (true) {
                        val line = it.readLine() ?: break
                        if (line.isNotEmpty() && !line.startsWith("#")) yield(line.split('\t'))
                    }
                }
            }
        }

        private fun load(): Forge1201BackportMappings {
            val base = "/routes/forge1201to1192"
            val clsMap = HashMap<String, String>(64)
            for (cols in readTsv("$base/class-renames.tsv", false)) {
                if (cols.size >= 2) clsMap[cols[0]] = cols[1]
            }
            val srgFields = HashMap<Pair<String, String>, String>(32768)
            val srgMethods = HashMap<Triple<String, String, String>, String>(65536)
            for (cols in readTsv("$base/srg-1192.tsv.gz", true)) {
                if (cols.size >= 5) {
                    when (cols[0]) {
                        "F" -> srgFields[cols[1] to cols[2]] = cols[4]
                        "M" -> srgMethods[Triple(cols[1], cols[2], cols[3])] = cols[4]
                    }
                }
            }
            return Forge1201BackportMappings(clsMap, srgFields, srgMethods)
        }
    }
}
