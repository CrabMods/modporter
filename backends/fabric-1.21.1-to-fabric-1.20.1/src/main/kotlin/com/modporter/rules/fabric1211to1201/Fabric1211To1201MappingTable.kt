package com.modporter.rules.fabric1211to1201

import com.modporter.registry.SdkPair
import javassist.bytecode.ClassFile
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.util.jar.JarFile
import java.util.zip.ZipInputStream
import kotlin.io.path.isRegularFile

/**
 * Deterministic, fail-closed SDK-backed mapping and bytecode index for
 * Fabric 1.21.1 (Yarn) -> Fabric 1.20.1 (Yarn).
 *
 * Joins pinned `yarn-1.21.1+build.3-v2.jar` (intermediary <-> yarn 1.21.1) and
 * `yarn-1.20.1+build.10-v2.jar` (intermediary <-> yarn 1.20.1) via Fabric's stable
 * Intermediary IDs (`class_XXXX`, `field_XXXX`, `method_XXXX`), and indexes superclass/interface
 * hierarchy + member types directly from `minecraft-1.21.1-yarn.jar` and target class sets from
 * `minecraft-1.20.1-yarn.jar`. Collisions are dropped and recorded as ambiguous (never guessed).
 */
internal class Fabric1211To1201MappingTable(
    val yarn1211To1201Class: Map<String, String>,
    val ambiguousClasses: Set<String>,
    val yarn1211To1201Field: Map<Pair<String, String>, String>,
    val unchangedFields: Set<Pair<String, String>>,
    val ambiguousFields: Set<Pair<String, String>>,
    val yarn1211To1201Method: Map<Triple<String, String, Int>, String>,
    val unchangedMethods: Set<Triple<String, String, Int>>,
    val ambiguousMethods: Set<Triple<String, String, Int>>,
    val sourceHierarchy: Map<String, Set<String>>,
    val sourceFieldTypes: Map<Pair<String, String>, String>,
    val sourceMethodReturnTypes: Map<Pair<String, String>, String>,
    val sourceMinecraftClasses: Set<String>,
    val targetClasses: Set<String>,
) {
    sealed interface MemberLookup {
        data class Renamed(val targetName: String) : MemberLookup
        data object Unchanged : MemberLookup
        data class Ambiguous(val owner: String, val member: String) : MemberLookup
        data object NotFound : MemberLookup
    }

    fun lookupMethod(ownerFqn: String, methodName: String, arity: Int, extraHierarchy: Map<String, Set<String>> = emptyMap()): MemberLookup {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(ownerFqn.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val key = Triple(cur, methodName, arity)
            if (key in ambiguousMethods) return MemberLookup.Ambiguous(cur, methodName)
            yarn1211To1201Method[key]?.let { return MemberLookup.Renamed(it) }
            if (key in unchangedMethods) return MemberLookup.Unchanged
            sourceHierarchy[cur]?.forEach { queue.add(it) }
            extraHierarchy[cur]?.forEach { queue.add(it) }
        }
        return MemberLookup.NotFound
    }

    fun lookupOverride(superTypes: Collection<String>, methodName: String, arity: Int, extraHierarchy: Map<String, Set<String>> = emptyMap()): MemberLookup {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        superTypes.forEach { queue.add(it.replace('$', '.')) }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val key = Triple(cur, methodName, arity)
            if (key in ambiguousMethods) return MemberLookup.Ambiguous(cur, methodName)
            yarn1211To1201Method[key]?.let { return MemberLookup.Renamed(it) }
            if (key in unchangedMethods) return MemberLookup.Unchanged
            sourceHierarchy[cur]?.forEach { queue.add(it) }
            extraHierarchy[cur]?.forEach { queue.add(it) }
        }
        return MemberLookup.NotFound
    }

    fun lookupField(ownerFqn: String, fieldName: String, extraHierarchy: Map<String, Set<String>> = emptyMap()): MemberLookup {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(ownerFqn.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val key = cur to fieldName
            if (key in ambiguousFields) return MemberLookup.Ambiguous(cur, fieldName)
            yarn1211To1201Field[key]?.let { return MemberLookup.Renamed(it) }
            if (key in unchangedFields) return MemberLookup.Unchanged
            sourceHierarchy[cur]?.forEach { queue.add(it) }
            extraHierarchy[cur]?.forEach { queue.add(it) }
        }
        return MemberLookup.NotFound
    }

    fun remapDescriptorString(raw: String, extraClassMap: Map<String, String> = emptyMap()): String {
        if (!raw.contains('L') || !raw.contains(';')) return raw
        return DESC_TOKEN_RX.replace(raw) { m ->
            val internal = m.groupValues[1]
            val dot = internal.replace('/', '.').replace('$', '.')
            val mapped = extraClassMap[dot] ?: yarn1211To1201Class[dot]
            if (mapped != null) {
                "L${toJvmInternalName(mapped, internal)};"
            } else {
                m.value
            }
        }
    }

    private fun toJvmInternalName(mappedDot: String, originalInternal: String): String {
        if (mappedDot in targetClasses) return mappedDot.replace('.', '/')
        val parts = mappedDot.split('.')
        for (splitIdx in parts.size - 1 downTo 1) {
            val cand = parts.subList(0, splitIdx).joinToString(".") + "$" + parts.subList(splitIdx, parts.size).joinToString("$")
            if (cand in targetClasses) return cand.replace('.', '/')
        }
        val dollarCount = originalInternal.count { it == '$' }
        if (dollarCount > 0 && parts.size > dollarCount) {
            val pkg = parts.subList(0, parts.size - dollarCount - 1).joinToString("/")
            val cls = parts.subList(parts.size - dollarCount - 1, parts.size).joinToString("$")
            return if (pkg.isEmpty()) cls else "$pkg/$cls"
        }
        return mappedDot.replace('.', '/')
    }

    companion object {
        private val DESC_TOKEN_RX = Regex("""L([A-Za-z0-9_/$]+);""")

        val EMPTY = Fabric1211To1201MappingTable(
            yarn1211To1201Class = emptyMap(),
            ambiguousClasses = emptySet(),
            yarn1211To1201Field = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            yarn1211To1201Method = emptyMap(),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = emptySet(),
            targetClasses = emptySet(),
        )

        private data class TinyYarn(
            val interToNamedClass: Map<String, String>,
            val interFieldToNamed: Map<Pair<String, String>, String>, // (interClass, interField) -> namedField
            val interMethodToNamed: Map<Triple<String, String, Int>, String>, // (interClass, interMethod, arity) -> namedMethod
            val interMethodNamedWithArity: List<Triple<String, String, Pair<String, Int>>>, // (interClass, interMethod, (namedMethod, arity))
            val interFieldEntries: List<Triple<String, String, String>>, // (interClass, interField, namedField)
        )

        private fun parseTinyYarn(jar: Path): TinyYarn? {
            if (!jar.isRegularFile()) return null
            val classes = HashMap<String, String>(16384)
            val fields = HashMap<Pair<String, String>, String>(32768)
            val methods = HashMap<Triple<String, String, Int>, String>(65536)
            val methodList = ArrayList<Triple<String, String, Pair<String, Int>>>(65536)
            val fieldList = ArrayList<Triple<String, String, String>>(32768)
            JarFile(jar.toFile()).use { jf ->
                val entry = jf.getJarEntry("mappings/mappings.tiny") ?: return null
                jf.getInputStream(entry).bufferedReader(UTF_8).useLines { lines ->
                    var curInter = ""
                    for (line in lines) {
                        if (line.startsWith("c\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 3) {
                                curInter = parts[1]
                                classes[curInter] = parts[2]
                            }
                        } else if (curInter.isNotEmpty() && line.startsWith("\tf\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5) {
                                fields[curInter to parts[3]] = parts[4]
                                fieldList.add(Triple(curInter, parts[3], parts[4]))
                            }
                        } else if (curInter.isNotEmpty() && line.startsWith("\tm\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5) {
                                val arity = countDescriptorParams(parts[2])
                                methods[Triple(curInter, parts[3], arity)] = parts[4]
                                methodList.add(Triple(curInter, parts[3], parts[4] to arity))
                            }
                        }
                    }
                }
            }
            return TinyYarn(classes, fields, methods, methodList, fieldList)
        }

        private fun countDescriptorParams(desc: String): Int {
            if (!desc.startsWith("(")) return 0
            val end = desc.indexOf(')')
            if (end <= 1) return 0
            var i = 1
            var count = 0
            while (i < end) {
                when (desc[i]) {
                    '[' -> { i++; continue }
                    'L' -> {
                        val semi = desc.indexOf(';', i)
                        if (semi < 0) break
                        i = semi + 1
                        count++
                    }
                    else -> { i++; count++ }
                }
            }
            return count
        }

        fun load(sdkPair: SdkPair?): Fabric1211To1201MappingTable {
            val pair = sdkPair ?: return EMPTY
            return load(pair.source, pair.target, pair.sourceClasspath, pair.targetClasspath)
        }

        fun load(
            source: Path,
            target: Path,
            sourceClasspath: List<Path>,
            targetClasspath: List<Path>,
        ): Fabric1211To1201MappingTable {

            val srcHierarchy = linkedMapOf<String, MutableSet<String>>()
            val srcFieldTypes = linkedMapOf<Pair<String, String>, String>()
            val srcMethodRets = linkedMapOf<Pair<String, String>, String>()
            val srcMethodRetConflicts = mutableSetOf<Pair<String, String>>()
            val srcMcClasses = linkedSetOf<String>()

            indexBytecodeJar(source, isPrimaryMc = true, srcHierarchy, srcFieldTypes, srcMethodRets, srcMethodRetConflicts, srcMcClasses)
            for (cp in sourceClasspath) {
                indexBytecodeJar(cp, isPrimaryMc = false, srcHierarchy, srcFieldTypes, srcMethodRets, srcMethodRetConflicts, srcMcClasses)
            }
            srcMethodRetConflicts.forEach { srcMethodRets.remove(it) }

            val tgtClasses = linkedSetOf<String>()
            collectJarClassNames(target, tgtClasses)
            for (cp in targetClasspath) {
                collectJarClassNames(cp, tgtClasses)
            }

            val srcYarnJar = sourceClasspath.singleOrNull { it.fileName.toString().startsWith("yarn-1.21.1") }
            val tgtYarnJar = targetClasspath.singleOrNull { it.fileName.toString().startsWith("yarn-1.20.1") }
            val srcTiny = srcYarnJar?.let { parseTinyYarn(it) }
            val tgtTiny = tgtYarnJar?.let { parseTinyYarn(it) }
            if (srcTiny == null || tgtTiny == null) {
                return Fabric1211To1201MappingTable(
                    yarn1211To1201Class = emptyMap(),
                    ambiguousClasses = emptySet(),
                    yarn1211To1201Field = emptyMap(),
                    unchangedFields = emptySet(),
                    ambiguousFields = emptySet(),
                    yarn1211To1201Method = emptyMap(),
                    unchangedMethods = emptySet(),
                    ambiguousMethods = emptySet(),
                    sourceHierarchy = srcHierarchy,
                    sourceFieldTypes = srcFieldTypes,
                    sourceMethodReturnTypes = srcMethodRets,
                    sourceMinecraftClasses = srcMcClasses,
                    targetClasses = tgtClasses,
                )
            }

            // Join classes via stable Intermediary class IDs (fail closed on collisions)
            val clsMap = HashMap<String, String>(16384)
            val ambigCls = mutableSetOf<String>()
            for ((inter, srcNamed) in srcTiny.interToNamedClass) {
                val tgtNamed = tgtTiny.interToNamedClass[inter] ?: continue
                val srcDot = srcNamed.replace('/', '.').replace('$', '.')
                val tgtDot = tgtNamed.replace('/', '.').replace('$', '.')
                if (srcDot == tgtDot) continue
                val prev = clsMap.putIfAbsent(srcDot, tgtDot)
                if (prev != null && prev != tgtDot) ambigCls.add(srcDot)
            }
            ambigCls.forEach { clsMap.remove(it) }

            // Join fields via (interClass, interField)
            val fldMap = HashMap<Pair<String, String>, String>(16384)
            val unchFld = HashSet<Pair<String, String>>(16384)
            val ambigFld = mutableSetOf<Pair<String, String>>()
            for ((interCls, interFld, srcFld) in srcTiny.interFieldEntries) {
                val srcClsDot = srcTiny.interToNamedClass[interCls]?.replace('/', '.')?.replace('$', '.') ?: continue
                val tgtFld = tgtTiny.interFieldToNamed[interCls to interFld] ?: continue
                val key = srcClsDot to srcFld
                if (srcFld == tgtFld) {
                    if (key in fldMap) ambigFld.add(key) else unchFld.add(key)
                } else {
                    if (key in unchFld) ambigFld.add(key) else {
                        val prev = fldMap.putIfAbsent(key, tgtFld)
                        if (prev != null && prev != tgtFld) ambigFld.add(key)
                    }
                }
            }
            ambigFld.forEach { fldMap.remove(it); unchFld.remove(it) }

            // Join methods via (interClass, interMethod, arity) — ONLY when arity matches across 1.21.1 & 1.20.1!
            val mthMap = HashMap<Triple<String, String, Int>, String>(32768)
            val unchMth = HashSet<Triple<String, String, Int>>(32768)
            val ambigMth = mutableSetOf<Triple<String, String, Int>>()
            for ((interCls, interMth, pairNamed) in srcTiny.interMethodNamedWithArity) {
                val (srcMth, arity) = pairNamed
                val srcClsDot = srcTiny.interToNamedClass[interCls]?.replace('/', '.')?.replace('$', '.') ?: continue
                val tgtMth = tgtTiny.interMethodToNamed[Triple(interCls, interMth, arity)] ?: continue
                val key = Triple(srcClsDot, srcMth, arity)
                if (srcMth == tgtMth) {
                    if (key in mthMap) ambigMth.add(key) else unchMth.add(key)
                } else {
                    if (key in unchMth) ambigMth.add(key) else {
                        val prev = mthMap.putIfAbsent(key, tgtMth)
                        if (prev != null && prev != tgtMth) ambigMth.add(key)
                    }
                }
            }
            ambigMth.forEach { mthMap.remove(it); unchMth.remove(it) }

            return Fabric1211To1201MappingTable(
                yarn1211To1201Class = clsMap,
                ambiguousClasses = ambigCls,
                yarn1211To1201Field = fldMap,
                unchangedFields = unchFld,
                ambiguousFields = ambigFld,
                yarn1211To1201Method = mthMap,
                unchangedMethods = unchMth,
                ambiguousMethods = ambigMth,
                sourceHierarchy = srcHierarchy,
                sourceFieldTypes = srcFieldTypes,
                sourceMethodReturnTypes = srcMethodRets,
                sourceMinecraftClasses = srcMcClasses,
                targetClasses = tgtClasses,
            )
        }

        private fun jvmTypeToDot(desc: String): String? {
            val clean = desc.trim()
            if (clean.isEmpty() || clean == "V" || clean.startsWith("[")) return null
            return if (clean.startsWith("L") && clean.endsWith(";")) {
                clean.substring(1, clean.length - 1).replace('/', '.').replace('$', '.')
            } else null
        }

        private fun indexBytecodeJar(
            jar: Path,
            isPrimaryMc: Boolean,
            hierarchy: MutableMap<String, MutableSet<String>>,
            fieldTypes: MutableMap<Pair<String, String>, String>,
            methodRets: MutableMap<Pair<String, String>, String>,
            methodRetConflicts: MutableSet<Pair<String, String>>,
            mcClasses: MutableSet<String>,
        ) {
            if (!jar.isRegularFile()) return
            runCatching {
                JarFile(jar.toFile()).use { jf ->
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (e.isDirectory) continue
                        val name = e.name
                        if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                            jf.getInputStream(e).use { ins ->
                                indexClassBytes(ins.readBytes(), isPrimaryMc, hierarchy, fieldTypes, methodRets, methodRetConflicts, mcClasses)
                            }
                        } else if (name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                            val nested = jf.getInputStream(e).use { it.readBytes() }
                            ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
                                var sub = zis.nextEntry
                                while (sub != null) {
                                    if (!sub.isDirectory && sub.name.endsWith(".class") && !sub.name.startsWith("META-INF/")) {
                                        indexClassBytes(zis.readBytes(), false, hierarchy, fieldTypes, methodRets, methodRetConflicts, mcClasses)
                                    }
                                    sub = zis.nextEntry
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun indexClassBytes(
            bytes: ByteArray,
            isPrimaryMc: Boolean,
            hierarchy: MutableMap<String, MutableSet<String>>,
            fieldTypes: MutableMap<Pair<String, String>, String>,
            methodRets: MutableMap<Pair<String, String>, String>,
            methodRetConflicts: MutableSet<Pair<String, String>>,
            mcClasses: MutableSet<String>,
        ) {
            runCatching {
                val cf = ClassFile(DataInputStream(BufferedInputStream(ByteArrayInputStream(bytes))))
                val dotName = cf.name.replace('$', '.')
                if (isPrimaryMc) {
                    mcClasses.add(dotName)
                    mcClasses.add(cf.name)
                }
                val parents = hierarchy.computeIfAbsent(dotName) { linkedSetOf() }
                val sup = cf.superclass
                if (!sup.isNullOrEmpty() && sup != "java.lang.Object") {
                    parents.add(sup.replace('$', '.'))
                }
                for (iface in cf.interfaces) {
                    if (iface.isNotEmpty()) parents.add(iface.replace('$', '.'))
                }
                for (f in cf.fields) {
                    val ft = jvmTypeToDot(f.descriptor) ?: continue
                    fieldTypes.putIfAbsent(dotName to f.name, ft)
                }
                for (m in cf.methods) {
                    val mName = m.name
                    if (mName == "<init>" || mName == "<clinit>" || mName.contains('$')) continue
                    val desc = m.descriptor
                    val closeParen = desc.lastIndexOf(')')
                    if (closeParen < 0 || closeParen + 1 >= desc.length) continue
                    val retDot = jvmTypeToDot(desc.substring(closeParen + 1)) ?: continue
                    val key = dotName to mName
                    if (key in methodRetConflicts) continue
                    val prev = methodRets.putIfAbsent(key, retDot)
                    if (prev != null && prev != retDot) methodRetConflicts.add(key)
                }
            }
        }

        private fun collectJarClassNames(jar: Path, out: MutableSet<String>) {
            if (!jar.isRegularFile()) return
            runCatching {
                JarFile(jar.toFile()).use { jf ->
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (e.isDirectory) continue
                        val name = e.name
                        if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                            val cls = name.removeSuffix(".class").replace('/', '.')
                            out.add(cls)
                            out.add(cls.replace('$', '.'))
                        } else if (name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                            val nested = jf.getInputStream(e).use { it.readBytes() }
                            ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
                                var sub = zis.nextEntry
                                while (sub != null) {
                                    if (!sub.isDirectory && sub.name.endsWith(".class") && !sub.name.startsWith("META-INF/")) {
                                        val cls = sub.name.removeSuffix(".class").replace('/', '.')
                                        out.add(cls)
                                        out.add(cls.replace('$', '.'))
                                    }
                                    sub = zis.nextEntry
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
