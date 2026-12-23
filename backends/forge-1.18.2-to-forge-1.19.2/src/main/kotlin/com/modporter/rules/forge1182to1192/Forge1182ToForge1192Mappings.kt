package com.modporter.rules.forge1182to1192

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/** Authoritative Forge 1.18.2 (Official) -> Forge 1.19.2 (Official/SRG) mapping tables. */
internal class Forge1182ToForge1192Mappings private constructor(
    val classRenames: Map<String, String>,
    val fieldRenames: Map<Pair<String, String>, FieldTarget>,
    val methodRenames: Map<MethodKey, List<MethodTarget>>,
    val srg1192Fields: Map<Pair<String, String>, String>,
    val srg1192Methods: Map<Triple<String, String, String>, String>,
) {
    data class FieldTarget(val mojName: String, val srgName: String)
    data class MethodKey(val owner: String, val oldName: String, val arity: Int)
    data class MethodTarget(val mojName: String, val desc: String, val srgName: String)

    fun mapClassName(
        fqn: String,
        targetIndex: Forge1182SdkIndex? = null,
        dotInner: Boolean = false,
        catalogPrefixes: Set<String> = emptySet(),
    ): String {
        val raw = mapClassInternal(fqn, targetIndex, catalogPrefixes)
        return if (dotInner) raw.replace('$', '.') else raw
    }

    private val versionTagSuffix = Regex("""(?<=[a-zA-Z])\d+[a-z]?$""")

    private fun normalizePkgPrefix(pkg: String): String =
        pkg.split('.').joinToString(".") { it.replace(versionTagSuffix, "") }

    private fun matchingCatalogPrefixes(fqn: String, catalogPrefixes: Set<String>): Set<String> {
        if (catalogPrefixes.isEmpty()) return emptySet()
        val fqnPkg = fqn.substringBeforeLast('.', "")
        val normFqn = normalizePkgPrefix(fqn)
        val normPkg = normalizePkgPrefix(fqnPkg)
        return catalogPrefixes.filterTo(linkedSetOf()) { pref ->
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

    internal fun isCatalogPackage(fqn: String, catalogPrefixes: Set<String>): Boolean =
        matchingCatalogPrefixes(fqn, catalogPrefixes).isNotEmpty()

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

    private fun mapClassInternal(fqn: String, targetIndex: Forge1182SdkIndex?, catalogPrefixes: Set<String> = emptySet()): String {
        classRenames[fqn]?.let { return it }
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
                    if (targetIndex.has(outerDots) && targetIndex.ancestors(outerDots).any { targetIndex.has("$it$$innerDollar") }) {
                        return fqn
                    }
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
                resolveCatalogClass(fqn, targetIndex, effectiveCatalogPrefixes)?.let { return it }
            }
        }
        return fqn
    }

    private fun resolveCatalogClass(
        fqn: String,
        targetIndex: Forge1182SdkIndex,
        catalogPrefixes: Set<String> = emptySet(),
    ): String? {
        if (fqn in targetIndex.classes) return fqn
        val simpleName = fqn.substringAfterLast('.')
        val origPkg = fqn.substringBeforeLast('.', "")
        val normOrigPkg = normalizePkgPrefix(origPkg)
        val sameNorm = targetIndex.classes.keys.filter { cand ->
            cand.endsWith(".$simpleName") && normalizePkgPrefix(cand.substringBeforeLast('.', "")) == normOrigPkg
        }
        if (sameNorm.size == 1) return sameNorm.single()
        if (origPkg.isNotEmpty()) {
            val legacyFlipTargets = when {
                simpleName.startsWith("Item") && simpleName.length > 4 && simpleName[4].isUpperCase() ->
                    listOf("${simpleName.removePrefix("Item")}Item")
                simpleName.startsWith("Entity") && simpleName.length > 6 && simpleName[6].isUpperCase() ->
                    listOf("${simpleName.removePrefix("Entity")}Entity")
                simpleName.startsWith("Block") && simpleName.length > 5 && simpleName[5].isUpperCase() ->
                    listOf("${simpleName.removePrefix("Block")}Block")
                simpleName.startsWith("Tile") && simpleName.length > 4 && simpleName[4].isUpperCase() ->
                    listOf("${simpleName.removePrefix("Tile")}BlockEntity", "${simpleName.removePrefix("Tile")}Tile")
                else -> emptyList()
            }
            for (alt in legacyFlipTargets) {
                val cand = "$origPkg.$alt"
                if (cand in targetIndex.classes) return cand
            }
            if (simpleName.startsWith("Mod") && simpleName.length > 3 && simpleName[3].isUpperCase()) {
                val suffix = simpleName.removePrefix("Mod")
                val pkgPrefix = "$origPkg."
                val modMatches = targetIndex.classes.keys.filter { cand ->
                    cand.startsWith(pkgPrefix) &&
                        '.' !in cand.substring(pkgPrefix.length) &&
                        '$' !in cand &&
                        cand.endsWith(suffix)
                }
                if (modMatches.size == 1) return modMatches.single()
            }
        }
        val owningPrefixes = matchingCatalogPrefixes(
            fqn,
            if (catalogPrefixes.isNotEmpty()) catalogPrefixes else targetIndex.catalogPrefixes,
        )
        val samePrefix = if (owningPrefixes.isEmpty()) {
            emptyList()
        } else {
            targetIndex.classes.keys.filter { cand ->
                cand.endsWith(".$simpleName") &&
                    ".shaded." !in cand &&
                    isCatalogPackage(cand, owningPrefixes)
            }
        }
        if (samePrefix.size == 1) return samePrefix.single()
        return null
    }

    fun mapField(
        targetOwner: String,
        oldFieldName: String,
        targetIndex: Forge1182SdkIndex? = null,
    ): FieldTarget? {
        fieldRenames[targetOwner to oldFieldName]?.let { return it }
        if (targetIndex != null) {
            for (anc in targetIndex.ancestors(targetOwner)) {
                fieldRenames[anc to oldFieldName]?.let { return it }
            }
        }
        return null
    }

    fun mapMethod(
        targetOwner: String,
        oldMethodName: String,
        arity: Int,
        targetIndex: Forge1182SdkIndex? = null,
    ): List<MethodTarget> {
        methodRenames[MethodKey(targetOwner, oldMethodName, arity)]?.let { return it }
        if (targetIndex != null) {
            for (anc in targetIndex.ancestors(targetOwner)) {
                methodRenames[MethodKey(anc, oldMethodName, arity)]?.let { return it }
            }
        }
        return emptyList()
    }

    fun srgField(owner: String, mojName: String, targetIndex: Forge1182SdkIndex? = null): String? {
        srg1192Fields[owner to mojName]?.let { return it }
        if (targetIndex != null) {
            for (anc in targetIndex.ancestors(owner)) {
                srg1192Fields[anc to mojName]?.let { return it }
            }
        }
        return null
    }

    fun srgMethod(owner: String, mojName: String, desc: String, targetIndex: Forge1182SdkIndex? = null): String? {
        srg1192Methods[Triple(owner, mojName, desc)]?.let { return it }
        if (targetIndex != null) {
            for (anc in targetIndex.ancestors(owner)) {
                srg1192Methods[Triple(anc, mojName, desc)]?.let { return it }
            }
        }
        return null
    }

    companion object {
        val INSTANCE: Forge1182ToForge1192Mappings by lazy { load() }

        private fun readTsv(path: String, gzipped: Boolean): Sequence<List<String>> {
            val stream = Forge1182ToForge1192Mappings::class.java.getResourceAsStream(path)
                ?: error("Missing forge1182to1192 mapping resource: $path")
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

        private fun load(): Forge1182ToForge1192Mappings {
            val base = "/routes/forge1182to1192"
            val clsMap = HashMap<String, String>(512)
            for (cols in readTsv("$base/class-renames.tsv", false)) {
                if (cols.size >= 2) clsMap[cols[0]] = cols[1]
            }
            val fieldMap = HashMap<Pair<String, String>, FieldTarget>(64)
            for (cols in readTsv("$base/field-renames.tsv.gz", true)) {
                if (cols.size >= 3) fieldMap[cols[0] to cols[1]] = FieldTarget(cols[2], cols.getOrNull(3).orEmpty())
            }
            val methodMap = HashMap<MethodKey, MutableList<MethodTarget>>(128)
            for (cols in readTsv("$base/method-renames.tsv.gz", true)) {
                if (cols.size >= 5) {
                    val key = MethodKey(cols[0], cols[1], cols[2].toInt())
                    methodMap.getOrPut(key) { mutableListOf() }
                        .add(MethodTarget(cols[3], cols[4], cols.getOrNull(5).orEmpty()))
                }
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
            return Forge1182ToForge1192Mappings(clsMap, fieldMap, methodMap, srgFields, srgMethods)
        }
    }
}
