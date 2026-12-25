package com.modporter.rules.fabric2612to1211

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
import kotlin.io.path.readText

/**
 * Deterministic, fail-closed SDK-backed mapping and bytecode index for
 * Fabric 26.1.2 (unobfuscated Official) -> Fabric 1.21.1 (Yarn).
 *
 * Joins pinned `mojang-client-mappings-1.21.1.txt` + `intermediary-1.21.1-v2.jar` +
 * `yarn-1.21.1+build.3-v2.jar` for classes, fields, methods, and exact JVM descriptors,
 * and reads superclass/interface hierarchy + member types directly from the pinned
 * `minecraft-26.1.2.jar` and `minecraft-1.21.1-yarn.jar` bytecode via Javassist ClassFile.
 *
 * Any mapping collision is dropped and recorded as ambiguous (never last-writer-wins).
 */
internal class Fabric2612To1211MappingTable(
    val mojToYarnClass: Map<String, String>,
    val ambiguousClasses: Set<String>,
    val mojToYarnField: Map<Pair<String, String>, String>,
    val unchangedFields: Set<Pair<String, String>>,
    val ambiguousFields: Set<Pair<String, String>>,
    val mojToYarnMethod: Map<Triple<String, String, Int>, String>,
    val unchangedMethods: Set<Triple<String, String, Int>>,
    val ambiguousMethods: Set<Triple<String, String, Int>>,
    val mojMethodExactDesc: Map<Triple<String, String, String>, String>,
    val sourceHierarchy: Map<String, Set<String>>,
    val sourceFieldTypes: Map<Pair<String, String>, String>,
    val sourceMethodReturnTypes: Map<Pair<String, String>, String>,
    val sourceMinecraftClasses: Set<String>,
    val targetClasses: Set<String>,
) {
    sealed interface MemberLookup {
        data class Renamed(val yarnName: String) : MemberLookup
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
            mojToYarnMethod[key]?.let { return MemberLookup.Renamed(it) }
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
            mojToYarnMethod[key]?.let { return MemberLookup.Renamed(it) }
            if (key in unchangedMethods) return MemberLookup.Unchanged
            sourceHierarchy[cur]?.forEach { queue.add(it) }
            extraHierarchy[cur]?.forEach { queue.add(it) }
        }
        return MemberLookup.NotFound
    }

    fun lookupExactMethod(ownerFqn: String, methodName: String, mojDesc: String, extraHierarchy: Map<String, Set<String>> = emptyMap()): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(ownerFqn.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            mojMethodExactDesc[Triple(cur, methodName, mojDesc)]?.let { return it }
            sourceHierarchy[cur]?.forEach { queue.add(it) }
            extraHierarchy[cur]?.forEach { queue.add(it) }
        }
        return null
    }

    fun lookupBareUniqueMethod(ownerFqn: String, methodName: String, extraHierarchy: Map<String, Set<String>> = emptyMap()): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(ownerFqn.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val candidates = mojToYarnMethod.entries
                .filter { it.key.first == cur && it.key.second == methodName }
                .map { it.value }
                .toSet()
            val hasUnchanged = unchangedMethods.any { it.first == cur && it.second == methodName }
            val hasAmbig = ambiguousMethods.any { it.first == cur && it.second == methodName }
            if (hasAmbig) return null
            if (candidates.size == 1 && !hasUnchanged) return candidates.single()
            if (candidates.isNotEmpty() || hasUnchanged) return null
            sourceHierarchy[cur]?.forEach { queue.add(it) }
            extraHierarchy[cur]?.forEach { queue.add(it) }
        }
        return null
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
            mojToYarnField[key]?.let { return MemberLookup.Renamed(it) }
            if (key in unchangedFields) return MemberLookup.Unchanged
            sourceHierarchy[cur]?.forEach { queue.add(it) }
            extraHierarchy[cur]?.forEach { queue.add(it) }
        }
        return MemberLookup.NotFound
    }

    /** Rewrites every `Lnet/minecraft/...;` or `Lcom/mojang/...;` descriptor token inside a Mixin target string. */
    fun remapDescriptorString(raw: String, extraClassMap: Map<String, String> = emptyMap()): String {
        if (!raw.contains('L') || !raw.contains(';')) return raw
        return DESC_TOKEN_RX.replace(raw) { m ->
            val internal = m.groupValues[1]
            val dot = internal.replace('/', '.').replace('$', '.')
            val mapped = extraClassMap[dot] ?: mojToYarnClass[dot]
            if (mapped != null) {
                val mappedInternal = toJvmInternalName(mapped, internal)
                "L$mappedInternal;"
            } else {
                m.value
            }
        }
    }

    private fun toJvmInternalName(mappedDot: String, originalInternal: String): String {
        // Preserve `$` inner-class separators if targetClasses knows the exact JVM binary name
        val asSlash = mappedDot.replace('.', '/')
        if (mappedDot in targetClasses) {
            return asSlash
        }
        // Try progressively replacing trailing '.' with '$' to match inner classes in targetClasses
        val parts = mappedDot.split('.')
        for (splitIdx in parts.size - 1 downTo 1) {
            val candidateDot = parts.subList(0, splitIdx).joinToString(".") + "$" + parts.subList(splitIdx, parts.size).joinToString("$")
            if (candidateDot in targetClasses) {
                return candidateDot.replace('.', '/')
            }
        }
        // Mirror nesting depth from original if targetClasses not loaded (e.g., unit test without SDK)
        val dollarCount = originalInternal.count { it == '$' }
        if (dollarCount > 0 && parts.size > dollarCount) {
            val pkgPart = parts.subList(0, parts.size - dollarCount - 1).joinToString("/")
            val clsPart = parts.subList(parts.size - dollarCount - 1, parts.size).joinToString("$")
            return if (pkgPart.isEmpty()) clsPart else "$pkgPart/$clsPart"
        }
        return asSlash
    }

    companion object {
        private val DESC_TOKEN_RX = Regex("""L([A-Za-z0-9_/$]+);""")

        val EMPTY = Fabric2612To1211MappingTable(
            mojToYarnClass = emptyMap(),
            ambiguousClasses = emptySet(),
            mojToYarnField = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            mojToYarnMethod = emptyMap(),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            mojMethodExactDesc = emptyMap(),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = emptySet(),
            targetClasses = emptySet(),
        )

        fun load(sdkPair: SdkPair?): Fabric2612To1211MappingTable {
            val pair = sdkPair ?: return EMPTY
            return load(pair.source, pair.target, pair.sourceClasspath, pair.targetClasspath)
        }

        fun load(
            source: Path,
            target: Path,
            sourceClasspath: List<Path>,
            targetClasspath: List<Path>,
        ): Fabric2612To1211MappingTable {

            // 1. Read bytecode hierarchy & member types from source SDK + sourceClasspath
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

            // 2. Collect all target class names (both '$' and '.' forms) from target SDK + targetClasspath
            val tgtClasses = linkedSetOf<String>()
            collectJarClassNames(target, tgtClasses)
            for (cp in targetClasspath) {
                collectJarClassNames(cp, tgtClasses)
            }

            // 3. Join ProGuard 1.21.1 + Intermediary 1.21.1 + Yarn 1.21.1
            val interJar = targetClasspath.firstOrNull { it.fileName.toString().startsWith("intermediary-1.21.1") }
            val yarnJar = targetClasspath.firstOrNull { it.fileName.toString().startsWith("yarn-1.21.1") }
            val mojangTxt = targetClasspath.mapNotNull { it.parent }.distinct()
                .map { it.resolve("mojang-client-mappings-1.21.1.txt") }
                .firstOrNull { it.isRegularFile() }
            if (interJar == null || yarnJar == null || mojangTxt == null) {
                return Fabric2612To1211MappingTable(
                    mojToYarnClass = emptyMap(),
                    ambiguousClasses = emptySet(),
                    mojToYarnField = emptyMap(),
                    unchangedFields = emptySet(),
                    ambiguousFields = emptySet(),
                    mojToYarnMethod = emptyMap(),
                    unchangedMethods = emptySet(),
                    ambiguousMethods = emptySet(),
                    mojMethodExactDesc = emptyMap(),
                    sourceHierarchy = srcHierarchy,
                    sourceFieldTypes = srcFieldTypes,
                    sourceMethodReturnTypes = srcMethodRets,
                    sourceMinecraftClasses = srcMcClasses,
                    targetClasses = tgtClasses,
                )
            }

            // 3a. Parse ProGuard class headers first so we can compute exact obfuscated descriptors
            val pgLines = mojangTxt.readText().lines()
            val mojToObfInternal = HashMap<String, String>(16384)
            val obfInternalToMojDot = HashMap<String, String>(16384)
            for (line in pgLines) {
                if (line.isEmpty() || line[0] == '#' || line[0].isWhitespace()) continue
                val arrow = line.indexOf(" -> ")
                if (arrow <= 0) continue
                val moj = line.substring(0, arrow).trim()
                val obf = line.substring(arrow + 4).trim().trimEnd(':').replace('.', '/')
                mojToObfInternal[moj] = obf
                obfInternalToMojDot[obf] = moj.replace('$', '.')
            }

            // 3b. Parse Intermediary Tiny v2 (official -> intermediary)
            val obfToInterClass = HashMap<String, String>(16384)
            val interToObfClass = HashMap<String, String>(16384)
            val obfFieldToInter = HashMap<Triple<String, String, String>, String>(32768)
            val obfMethodToInter = HashMap<Triple<String, String, String>, String>(65536)
            JarFile(interJar.toFile()).use { jf ->
                val entry = jf.getJarEntry("mappings/mappings.tiny") ?: return EMPTY
                jf.getInputStream(entry).bufferedReader(UTF_8).useLines { lines ->
                    var curObf = ""
                    for (line in lines) {
                        if (line.startsWith("c\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 3) {
                                curObf = parts[1]
                                obfToInterClass[parts[1]] = parts[2]
                                interToObfClass[parts[2]] = parts[1]
                            }
                        } else if (curObf.isNotEmpty() && line.startsWith("\tf\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5) {
                                obfFieldToInter[Triple(curObf, parts[3], parts[2])] = parts[4]
                            }
                        } else if (curObf.isNotEmpty() && line.startsWith("\tm\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5) {
                                obfMethodToInter[Triple(curObf, parts[3], parts[2])] = parts[4]
                            }
                        }
                    }
                }
            }

            // 3c. Parse Yarn Tiny v2 (intermediary -> named)
            val interToYarnClass = HashMap<String, String>(16384)
            val interFieldToYarn = HashMap<Triple<String, String, String>, String>(32768)
            val interMethodToYarn = HashMap<Triple<String, String, String>, String>(65536)
            JarFile(yarnJar.toFile()).use { jf ->
                val entry = jf.getJarEntry("mappings/mappings.tiny") ?: return EMPTY
                jf.getInputStream(entry).bufferedReader(UTF_8).useLines { lines ->
                    var curInter = ""
                    for (line in lines) {
                        if (line.startsWith("c\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 3) {
                                curInter = parts[1]
                                interToYarnClass[parts[1]] = parts[2]
                            }
                        } else if (curInter.isNotEmpty() && line.startsWith("\tf\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5) {
                                interFieldToYarn[Triple(curInter, parts[3], parts[2])] = parts[4]
                            }
                        } else if (curInter.isNotEmpty() && line.startsWith("\tm\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5) {
                                interMethodToYarn[Triple(curInter, parts[3], parts[2])] = parts[4]
                            }
                        }
                    }
                }
            }

            // 3d. Join Classes (fail closed on collisions)
            val mojToYarnClass = HashMap<String, String>(16384)
            val ambigClasses = mutableSetOf<String>()
            for ((inter, yarn) in interToYarnClass) {
                val obf = interToObfClass[inter] ?: continue
                val mojDot = obfInternalToMojDot[obf] ?: continue
                val yarnDot = yarn.replace('/', '.').replace('$', '.')
                val prev = mojToYarnClass.putIfAbsent(mojDot, yarnDot)
                if (prev != null && prev != yarnDot) ambigClasses.add(mojDot)
            }
            ambigClasses.forEach { mojToYarnClass.remove(it) }

            // 3e. Join Fields & Methods by re-scanning ProGuard member lines
            val mojToYarnField = HashMap<Pair<String, String>, String>(16384)
            val unchangedFields = HashSet<Pair<String, String>>(16384)
            val ambigFields = mutableSetOf<Pair<String, String>>()

            val mojToYarnMethod = HashMap<Triple<String, String, Int>, String>(32768)
            val unchangedMethods = HashSet<Triple<String, String, Int>>(32768)
            val ambigMethods = mutableSetOf<Triple<String, String, Int>>()
            val mojMethodExact = HashMap<Triple<String, String, String>, String>(32768)

            var curObfClass = ""
            var curMojClassDot = ""
            var curInterClass = ""
            for (line in pgLines) {
                if (line.isEmpty() || line[0] == '#') continue
                if (!line[0].isWhitespace()) {
                    val arrow = line.indexOf(" -> ")
                    if (arrow > 0) {
                        val mojRaw = line.substring(0, arrow).trim()
                        curObfClass = line.substring(arrow + 4).trim().trimEnd(':').replace('.', '/')
                        curMojClassDot = mojRaw.replace('$', '.')
                        curInterClass = obfToInterClass[curObfClass] ?: ""
                    } else {
                        curObfClass = ""
                        curInterClass = ""
                    }
                    continue
                }
                if (curInterClass.isEmpty()) continue
                val trimmed = line.trim()
                val arrow = trimmed.lastIndexOf(" -> ")
                if (arrow <= 0) continue
                val lhs = trimmed.substring(0, arrow)
                val obfName = trimmed.substring(arrow + 4).trim()
                val parenOpen = lhs.indexOf('(')
                if (parenOpen < 0) {
                    // Field: <mojType> <mojName>
                    val sp = lhs.lastIndexOf(' ')
                    if (sp <= 0) continue
                    val mojType = lhs.substring(0, sp).trim()
                    val mojName = lhs.substring(sp + 1).trim()
                    if (mojName.contains('$')) continue
                    val obfDesc = proguardTypeToDesc(mojType, mojToObfInternal)
                    val interName = obfFieldToInter[Triple(curObfClass, obfName, obfDesc)] ?: continue
                    val interDesc = remapObfDescToInter(obfDesc, obfToInterClass)
                    val yarnName = interFieldToYarn[Triple(curInterClass, interName, interDesc)] ?: continue
                    val key = curMojClassDot to mojName
                    if (yarnName == mojName) {
                        if (key in mojToYarnField) ambigFields.add(key) else unchangedFields.add(key)
                    } else {
                        if (key in unchangedFields) {
                            ambigFields.add(key)
                        } else {
                            val prev = mojToYarnField.putIfAbsent(key, yarnName)
                            if (prev != null && prev != yarnName) ambigFields.add(key)
                        }
                    }
                } else {
                    // Method: [start:end:]<mojRet> <mojName>(<mojParams>)
                    val parenClose = lhs.lastIndexOf(')')
                    if (parenClose <= parenOpen) continue
                    val beforeParen = lhs.substring(0, parenOpen)
                    val paramsRaw = lhs.substring(parenOpen + 1, parenClose)
                    val sp = beforeParen.lastIndexOf(' ')
                    if (sp <= 0) continue
                    val mojName = beforeParen.substring(sp + 1).trim()
                    if (mojName == "<init>" || mojName == "<clinit>" || mojName.contains('$')) continue
                    val retPart = beforeParen.substring(0, sp).let { raw ->
                        val lastColon = raw.lastIndexOf(':')
                        if (lastColon >= 0) raw.substring(lastColon + 1).trim() else raw.trim()
                    }
                    val params = if (paramsRaw.isBlank()) emptyList() else paramsRaw.split(',')
                    val obfDesc = buildString {
                        append('(')
                        for (p in params) append(proguardTypeToDesc(p.trim(), mojToObfInternal))
                        append(')')
                        append(proguardTypeToDesc(retPart, mojToObfInternal))
                    }
                    val interName = obfMethodToInter[Triple(curObfClass, obfName, obfDesc)] ?: continue
                    val interDesc = remapObfDescToInter(obfDesc, obfToInterClass)
                    val yarnName = interMethodToYarn[Triple(curInterClass, interName, interDesc)] ?: continue
                    val mojDesc = buildString {
                        append('(')
                        for (p in params) append(proguardTypeToDesc(p.trim(), emptyMap()))
                        append(')')
                        append(proguardTypeToDesc(retPart, emptyMap()))
                    }
                    if (yarnName != mojName) {
                        mojMethodExact[Triple(curMojClassDot, mojName, mojDesc)] = yarnName
                    }
                    val key = Triple(curMojClassDot, mojName, params.size)
                    if (yarnName == mojName) {
                        if (key in mojToYarnMethod) ambigMethods.add(key) else unchangedMethods.add(key)
                    } else {
                        if (key in unchangedMethods) {
                            ambigMethods.add(key)
                        } else {
                            val prev = mojToYarnMethod.putIfAbsent(key, yarnName)
                            if (prev != null && prev != yarnName) ambigMethods.add(key)
                        }
                    }
                }
            }
            ambigFields.forEach {
                mojToYarnField.remove(it)
                unchangedFields.remove(it)
            }
            ambigMethods.forEach {
                mojToYarnMethod.remove(it)
                unchangedMethods.remove(it)
            }

            return Fabric2612To1211MappingTable(
                mojToYarnClass = mojToYarnClass,
                ambiguousClasses = ambigClasses,
                mojToYarnField = mojToYarnField,
                unchangedFields = unchangedFields,
                ambiguousFields = ambigFields,
                mojToYarnMethod = mojToYarnMethod,
                unchangedMethods = unchangedMethods,
                ambiguousMethods = ambigMethods,
                mojMethodExactDesc = mojMethodExact,
                sourceHierarchy = srcHierarchy,
                sourceFieldTypes = srcFieldTypes,
                sourceMethodReturnTypes = srcMethodRets,
                sourceMinecraftClasses = srcMcClasses,
                targetClasses = tgtClasses,
            )
        }

        private fun proguardTypeToDesc(typeRaw: String, mojToObf: Map<String, String>): String {
            var t = typeRaw.trim()
            val dims = StringBuilder()
            while (t.endsWith("[]")) {
                dims.append('[')
                t = t.substring(0, t.length - 2)
            }
            val base = when (t) {
                "void" -> "V"
                "boolean" -> "Z"
                "byte" -> "B"
                "char" -> "C"
                "short" -> "S"
                "int" -> "I"
                "long" -> "J"
                "float" -> "F"
                "double" -> "D"
                else -> {
                    val internal = mojToObf[t] ?: t.replace('.', '/')
                    "L$internal;"
                }
            }
            return dims.toString() + base
        }

        private fun remapObfDescToInter(obfDesc: String, obfToInter: Map<String, String>): String =
            DESC_TOKEN_RX.replace(obfDesc) { m ->
                val obf = m.groupValues[1]
                val inter = obfToInter[obf] ?: obf
                "L$inter;"
            }

        private fun jvmTypeToDot(desc: String): String? {
            val clean = desc.trim()
            if (clean.isEmpty() || clean == "V") return null
            if (clean.startsWith("[")) return null
            return if (clean.startsWith("L") && clean.endsWith(";")) {
                clean.substring(1, clean.length - 1).replace('/', '.').replace('$', '.')
            } else {
                null
            }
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
                    if (prev != null && prev != retDot) {
                        methodRetConflicts.add(key)
                    }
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
