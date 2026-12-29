package com.modporter.rules.fabric1201to1192

import com.modporter.registry.SdkPair
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.SignatureAttribute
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
 * Fabric 1.20.1 (Yarn) -> Fabric 1.19.2 (Yarn).
 *
 * Joins pinned `yarn-1.20.1+build.10-v2.jar` and `yarn-1.19.2+build.28-v2.jar` via Fabric's
 * stable Intermediary IDs (`class_XXXX`, `field_XXXX`, `method_XXXX`), and indexes bytecode
 * hierarchy, member types, functional SAM parameters, and Fabric `Event<T>` callback types
 * directly from `minecraft-1.20.1-yarn.jar` + `sourceClasspath`. Any collision is dropped and
 * recorded as ambiguous (never guessed).
 */
internal class Fabric1201To1192MappingTable(
    val yarn1201To1192Class: Map<String, String>,
    val ambiguousClasses: Set<String>,
    val yarn1201To1192Field: Map<Pair<String, String>, String>,
    val unchangedFields: Set<Pair<String, String>>,
    val ambiguousFields: Set<Pair<String, String>>,
    val yarn1201To1192Method: Map<Triple<String, String, Int>, String>,
    val unchangedMethods: Set<Triple<String, String, Int>>,
    val ambiguousMethods: Set<Triple<String, String, Int>>,
    val sourceHierarchy: Map<String, Set<String>>,
    val sourceFieldTypes: Map<Pair<String, String>, String>,
    val sourceMethodReturnTypes: Map<Pair<String, String>, String>,
    val sourceMinecraftClasses: Set<String>,
    val targetClasses: Set<String>,
    val functionalSamParams: Map<String, List<String>> = emptyMap(),
    val fabricEventCallbackTypes: Map<Pair<String, String>, String> = emptyMap(),
    val targetMethodDescriptors: Map<Pair<String, String>, Set<String>> = emptyMap(),
    val targetFields: Set<Pair<String, String>> = emptySet(),
    val targetHierarchy: Map<String, Set<String>> = emptyMap(),
    val targetFieldDescriptors: Map<Pair<String, String>, String> = emptyMap(),
    private val injectionTargets: InjectionTargets? = null,
    val directSoundEvents: Set<String> = emptySet(),
    val canPrefixIdentifier: Boolean = false,
) {
    /** Bare Intermediary selectors need an exact join, independent of the arity-based Java index. */
    internal class InjectionTargets(
        private val source: Path,
        private val target: Path,
        private val names: Map<Pair<String, String>, Pair<String, String>>,
    ) {
        fun resolve(owner: String, id: String): String? {
            val (from, to) = names[owner to id] ?: return null
            if (!declares(source, owner, from, id) || !declares(target, owner, to, id)) return null
            return "${to}()V"
        }

        private fun declares(jar: Path, owner: String, name: String, id: String): Boolean =
            JarFile(jar.toFile()).use { jf ->
                val entry = jf.getJarEntry(owner.replace('.', '/') + ".class") ?: return false
                val cf = DataInputStream(jf.getInputStream(entry).buffered()).use { ClassFile(it) }
                if (cf.name != owner || cf.methods.any { it.name == id }) return false
                val method = cf.methods.singleOrNull { it.name == name && it.descriptor == "()V" } ?: return false
                method.accessFlags and (AccessFlag.STATIC or AccessFlag.ABSTRACT or AccessFlag.NATIVE) == 0 &&
                    (method.codeAttribute?.codeLength ?: 0) > 0
            }
    }

    fun resolveIntermediaryInjection(owner: String, id: String): String? = injectionTargets?.resolve(owner, id)

    fun lookupTargetFieldDescriptor(ownerFqn: String, fieldName: String): String? {
        val clean = ownerFqn.replace('$', '.')
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(clean)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            targetFieldDescriptors[cur to fieldName]?.let { return it }
            targetHierarchy[cur]?.forEach { queue.add(it) }
        }
        return null
    }
    fun hasTargetField(ownerFqn: String, fieldName: String): Boolean {
        val clean = ownerFqn.replace('$', '.')
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(clean)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            if ((cur to fieldName) in targetFields) return true
            targetHierarchy[cur]?.forEach { queue.add(it) }
        }
        return false
    }

    fun lookupTargetMethodDescriptors(ownerFqn: String, methodName: String, includeSupers: Boolean = false): Set<String> {
        val clean = ownerFqn.replace('$', '.')
        if (!includeSupers) return targetMethodDescriptors[clean to methodName].orEmpty()
        val out = linkedSetOf<String>()
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(clean)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            targetMethodDescriptors[cur to methodName]?.let { out.addAll(it) }
            targetHierarchy[cur]?.forEach { queue.add(it) }
        }
        return out
    }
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
            yarn1201To1192Method[key]?.let { return MemberLookup.Renamed(it) }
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
            yarn1201To1192Method[key]?.let { return MemberLookup.Renamed(it) }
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
            yarn1201To1192Field[key]?.let { return MemberLookup.Renamed(it) }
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
            val mapped = extraClassMap[dot] ?: yarn1201To1192Class[dot]
            if (mapped != null) {
                "L${toJvmInternalName(mapped, internal)};"
            } else {
                m.value
            }
        }
    }

    internal fun toJvmInternalName(mappedDot: String, originalInternal: String): String {
        val parts = mappedDot.split('.')
        for (splitIdx in parts.size - 1 downTo 1) {
            val cand = parts.subList(0, splitIdx).joinToString(".") + "$" + parts.subList(splitIdx, parts.size).joinToString("$")
            if (cand in targetClasses) return cand.replace('.', '/')
        }
        if (mappedDot in targetClasses) return mappedDot.replace('.', '/')
        val dollarCount = originalInternal.count { it == '$' }
        if (dollarCount > 0 && parts.size > dollarCount) {
            val pkg = parts.subList(0, parts.size - dollarCount - 1).joinToString("/")
            val cls = parts.subList(parts.size - dollarCount - 1, parts.size).joinToString("$")
            return if (pkg.isEmpty()) cls else "$pkg/$cls"
        }
        return mappedDot.replace('.', '/')
    }

    companion object {
        private const val SOUNDS = "net.minecraft.sound.SoundEvents"
        private const val IDENTIFIER = "net.minecraft.util.Identifier"
        private const val ID_DESC = "Lnet/minecraft/util/Identifier;"
        private const val STRING_DESC = "Ljava/lang/String;"

        private fun primaryClass(jar: Path, owner: String): ClassFile? = JarFile(jar.toFile()).use { jf ->
            val entry = jf.getJarEntry(owner.replace('.', '/') + ".class") ?: return null
            DataInputStream(jf.getInputStream(entry).buffered()).use { ClassFile(it) }.takeIf { it.name == owner }
        }

        private fun ClassFile.publicInstance(name: String, descriptor: String): Boolean {
            val method = methods.singleOrNull { it.name == name && it.descriptor == descriptor } ?: return false
            return method.accessFlags and (AccessFlag.PUBLIC or AccessFlag.STATIC) == AccessFlag.PUBLIC
        }

        private fun supportsPrefix(source: Path, target: Path): Boolean {
            val from = primaryClass(source, IDENTIFIER) ?: return false
            val to = primaryClass(target, IDENTIFIER) ?: return false
            return from.publicInstance("withPrefixedPath", "($STRING_DESC)$ID_DESC") &&
                to.publicInstance("getPath", "()$STRING_DESC") &&
                to.publicInstance("getNamespace", "()$STRING_DESC") &&
                to.publicInstance("<init>", "($STRING_DESC$STRING_DESC)V")
        }

        /** Require both a stable Yarn field join and the exact generic type in the primary game jar. */
        private fun directSounds(source: Path, target: Path, from: TinyYarn, to: TinyYarn): Set<String> {
            val owner = from.interToNamedClass.entries.singleOrNull { it.value == SOUNDS.replace('.', '/') } ?: return emptySet()
            if (!from.validHeader || !to.validHeader ||
                to.interToNamedClass.entries.singleOrNull { it.value == owner.value }?.key != owner.key
            ) return emptySet()
            val sourceFields = primaryClass(source, SOUNDS)?.fields ?: return emptySet()
            val targetFields = primaryClass(target, SOUNDS)?.fields ?: return emptySet()
            val flags = AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL
            val sound = "Lnet/minecraft/sound/SoundEvent;"
            val reference = "Lnet/minecraft/registry/entry/RegistryEntry\$Reference"
            val old = from.interFieldEntries.filter { it.first == owner.key }
            val new = to.interFieldEntries.filter { it.first == owner.key }
            return sourceFields.mapNotNullTo(mutableSetOf()) { field ->
                if (field.accessFlags and flags != flags || field.descriptor != "$reference;") return@mapNotNullTo null
                val signature = field.getAttribute(SignatureAttribute.tag) as? SignatureAttribute
                if (signature?.signature != "$reference<$sound>;") return@mapNotNullTo null
                val key = old.singleOrNull { it.third == field.name } ?: return@mapNotNullTo null
                if (old.singleOrNull { it.second == key.second } != key ||
                    new.singleOrNull { it.second == key.second || it.third == field.name } != key
                ) return@mapNotNullTo null
                val direct = targetFields.singleOrNull { it.name == field.name } ?: return@mapNotNullTo null
                field.name.takeIf { direct.accessFlags and flags == flags && direct.descriptor == sound }
            }
        }

        private val DESC_TOKEN_RX = Regex("""L([A-Za-z0-9_/$]+);""")
        private val EVENT_SIG_RX = Regex("""^Lnet/fabricmc/fabric/api/event/Event<L([^;<]+)(?:<[^>]*>)?;>;$""")

        val EMPTY = Fabric1201To1192MappingTable(
            yarn1201To1192Class = emptyMap(),
            ambiguousClasses = emptySet(),
            yarn1201To1192Field = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            yarn1201To1192Method = emptyMap(),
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
            val interFieldToNamed: Map<Pair<String, String>, String>,
            val interMethodToNamed: Map<Triple<String, String, Int>, String>,
            val interMethodNamedWithArity: List<Triple<String, String, Pair<String, Int>>>,
            val interFieldEntries: List<Triple<String, String, String>>,
            val voidMethods: Map<Pair<String, String>, String>,
            val validHeader: Boolean,
        )

        private fun uniqueYarn(classpath: List<Path>, minecraft: String): Path? {
            val jar = classpath.singleOrNull { it.fileName.toString().startsWith("yarn-", ignoreCase = true) }
                ?: return null
            val filename = Regex("""yarn-${Regex.escape(minecraft)}\+build\.[1-9][0-9]*-v2\.jar""")
            return jar.takeIf { filename.matches(it.fileName.toString()) }
        }

        internal fun targetYarnVersion(classpath: List<Path>): String? {
            val jar = uniqueYarn(classpath, "1.19.2") ?: return null
            val version = jar.fileName.toString().removePrefix("yarn-").removeSuffix("-v2.jar")
            val mapping = try {
                parseTinyYarn(jar)
            } catch (_: java.io.IOException) {
                null
            } ?: return null
            return version.takeIf { mapping.validHeader && mapping.interToNamedClass.isNotEmpty() }
        }

        private fun parseTinyYarn(jar: Path): TinyYarn? {
            if (!jar.isRegularFile()) return null
            val classes = HashMap<String, String>(16384)
            val fields = HashMap<Pair<String, String>, String>(32768)
            val methods = HashMap<Triple<String, String, Int>, String>(65536)
            val methodList = ArrayList<Triple<String, String, Pair<String, Int>>>(65536)
            val fieldList = ArrayList<Triple<String, String, String>>(32768)
            val voidMethods = mutableMapOf<Pair<String, String>, String>()
            val seen = mutableSetOf<Pair<String, String>>()
            var validForSelectors = true
            JarFile(jar.toFile()).use { jf ->
                val entry = jf.entries().asSequence().singleOrNull { it.name == "mappings/mappings.tiny" } ?: return null
                jf.getInputStream(entry).bufferedReader(UTF_8).useLines { lines ->
                    var curInter = ""
                    for ((index, line) in lines.withIndex()) {
                        if (index == 0 && line != "tiny\t2\t0\tintermediary\tnamed") validForSelectors = false
                        if (line.startsWith("c\t")) {
                            val parts = line.split('\t')
                            if (parts.size != 3 || parts[1].isBlank() || parts[2].isBlank()) validForSelectors = false
                            if (parts.size >= 3) {
                                curInter = parts[1]
                                if (curInter in classes) validForSelectors = false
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
                                val key = curInter to parts[3]
                                if (!seen.add(key)) voidMethods.remove(key)
                                else if (parts[2] == "()V") voidMethods[key] = parts[4]
                            }
                        }
                    }
                }
            }
            return TinyYarn(classes, fields, methods, methodList, fieldList, if (validForSelectors) voidMethods else emptyMap(), validForSelectors)
        }

        internal fun countDescriptorParams(desc: String): Int {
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

        private fun parseMethodParamTypes(desc: String): List<String>? {
            val open = desc.indexOf('(')
            val close = desc.lastIndexOf(')')
            if (open != 0 || close <= open) return null
            val params = mutableListOf<String>()
            var i = 1
            while (i < close) {
                var arr = 0
                while (i < close && desc[i] == '[') {
                    arr++
                    i++
                }
                if (i >= close) return null
                when (desc[i]) {
                    'Z' -> { params.add(if (arr == 0) "boolean" else "java.lang.Object"); i++ }
                    'B' -> { params.add(if (arr == 0) "byte" else "java.lang.Object"); i++ }
                    'C' -> { params.add(if (arr == 0) "char" else "java.lang.Object"); i++ }
                    'S' -> { params.add(if (arr == 0) "short" else "java.lang.Object"); i++ }
                    'I' -> { params.add(if (arr == 0) "int" else "java.lang.Object"); i++ }
                    'J' -> { params.add(if (arr == 0) "long" else "java.lang.Object"); i++ }
                    'F' -> { params.add(if (arr == 0) "float" else "java.lang.Object"); i++ }
                    'D' -> { params.add(if (arr == 0) "double" else "java.lang.Object"); i++ }
                    'L' -> {
                        val semi = desc.indexOf(';', i + 1)
                        if (semi < 0 || semi > close) return null
                        val cls = desc.substring(i + 1, semi).replace('/', '.').replace('$', '.')
                        params.add(if (arr == 0) cls else "java.lang.Object")
                        i = semi + 1
                    }
                    else -> return null
                }
            }
            return params
        }

        fun load(sdkPair: SdkPair?): Fabric1201To1192MappingTable {
            val pair = sdkPair ?: return EMPTY
            return load(pair.source, pair.target, pair.sourceClasspath, pair.targetClasspath)
        }

        fun load(
            source: Path,
            target: Path,
            sourceClasspath: List<Path>,
            targetClasspath: List<Path>,
        ): Fabric1201To1192MappingTable {
            val srcHierarchy = linkedMapOf<String, MutableSet<String>>()
            val srcFieldTypes = linkedMapOf<Pair<String, String>, String>()
            val srcMethodRets = linkedMapOf<Pair<String, String>, String>()
            val srcMethodRetConflicts = mutableSetOf<Pair<String, String>>()
            val srcMcClasses = linkedSetOf<String>()
            val samParams = linkedMapOf<String, List<String>>()
            val eventCallbacks = linkedMapOf<Pair<String, String>, String>()

            indexBytecodeJar(source, true, srcHierarchy, srcFieldTypes, srcMethodRets, srcMethodRetConflicts, srcMcClasses, samParams, eventCallbacks)
            for (cp in sourceClasspath) {
                indexBytecodeJar(cp, false, srcHierarchy, srcFieldTypes, srcMethodRets, srcMethodRetConflicts, srcMcClasses, samParams, eventCallbacks)
            }
            srcMethodRetConflicts.forEach { srcMethodRets.remove(it) }

            val tgtClasses = linkedSetOf<String>()
            val tgtMethodDescs = linkedMapOf<Pair<String, String>, MutableSet<String>>()
            val tgtMethodArities = HashSet<Triple<String, String, Int>>(65536)
            val tgtFields = HashSet<Pair<String, String>>(32768)
            val tgtFieldDescs = HashMap<Pair<String, String>, String>(32768)
            val tgtHierarchy = linkedMapOf<String, MutableSet<String>>()
            indexTargetBytecodeJar(target, tgtClasses, tgtMethodDescs, tgtMethodArities, tgtFields, tgtFieldDescs, tgtHierarchy)
            for (cp in targetClasspath) {
                indexTargetBytecodeJar(cp, tgtClasses, tgtMethodDescs, tgtMethodArities, tgtFields, tgtFieldDescs, tgtHierarchy)
            }

            val srcYarnJar = uniqueYarn(sourceClasspath, "1.20.1")
            val tgtYarnJar = uniqueYarn(targetClasspath, "1.19.2")
            val srcTiny = srcYarnJar?.let { parseTinyYarn(it) }
            val tgtTiny = tgtYarnJar?.let { parseTinyYarn(it) }
            if (srcTiny == null || tgtTiny == null) {
                return Fabric1201To1192MappingTable(
                    yarn1201To1192Class = emptyMap(),
                    ambiguousClasses = emptySet(),
                    yarn1201To1192Field = emptyMap(),
                    unchangedFields = emptySet(),
                    ambiguousFields = emptySet(),
                    yarn1201To1192Method = emptyMap(),
                    unchangedMethods = emptySet(),
                    ambiguousMethods = emptySet(),
                    sourceHierarchy = srcHierarchy,
                    sourceFieldTypes = srcFieldTypes,
                    sourceMethodReturnTypes = srcMethodRets,
                    sourceMinecraftClasses = srcMcClasses,
                    targetClasses = tgtClasses,
                    functionalSamParams = samParams,
                    fabricEventCallbackTypes = eventCallbacks,
                    targetMethodDescriptors = tgtMethodDescs,
                    targetFields = tgtFields,
                    targetHierarchy = tgtHierarchy,
                    targetFieldDescriptors = tgtFieldDescs,
                )
            }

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

            val fldMap = HashMap<Pair<String, String>, String>(16384)
            val unchFld = HashSet<Pair<String, String>>(16384)
            val ambigFld = mutableSetOf<Pair<String, String>>()
            for ((interCls, interFld, srcFld) in srcTiny.interFieldEntries) {
                val srcClsDot = srcTiny.interToNamedClass[interCls]?.replace('/', '.')?.replace('$', '.') ?: continue
                val tgtClsDot = tgtTiny.interToNamedClass[interCls]?.replace('/', '.')?.replace('$', '.') ?: srcClsDot
                val tgtFld = tgtTiny.interFieldToNamed[interCls to interFld]
                    ?: interFld.takeIf { (tgtClsDot to interFld) in tgtFields }
                    ?: continue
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

            val mthMap = HashMap<Triple<String, String, Int>, String>(32768)
            val unchMth = HashSet<Triple<String, String, Int>>(32768)
            val ambigMth = mutableSetOf<Triple<String, String, Int>>()
            for ((interCls, interMth, pairNamed) in srcTiny.interMethodNamedWithArity) {
                val (srcMth, arity) = pairNamed
                val srcClsDot = srcTiny.interToNamedClass[interCls]?.replace('/', '.')?.replace('$', '.') ?: continue
                val tgtClsDot = tgtTiny.interToNamedClass[interCls]?.replace('/', '.')?.replace('$', '.') ?: srcClsDot
                val tgtMth = tgtTiny.interMethodToNamed[Triple(interCls, interMth, arity)]
                    ?: interMth.takeIf { Triple(tgtClsDot, interMth, arity) in tgtMethodArities }
                    ?: continue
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

            val injectionNames = mutableMapOf<Pair<String, String>, Pair<String, String>>()
            val ambiguous = mutableSetOf<Pair<String, String>>()
            for ((key, from) in srcTiny.voidMethods) {
                val to = tgtTiny.voidMethods[key] ?: continue
                val owner = srcTiny.interToNamedClass[key.first] ?: continue
                if (owner != tgtTiny.interToNamedClass[key.first]) continue
                val selector = owner.replace('/', '.') to key.second
                if (injectionNames.put(selector, from to to) != null) ambiguous.add(selector)
            }
            ambiguous.forEach(injectionNames::remove)

            return Fabric1201To1192MappingTable(
                yarn1201To1192Class = clsMap,
                ambiguousClasses = ambigCls,
                yarn1201To1192Field = fldMap,
                unchangedFields = unchFld,
                ambiguousFields = ambigFld,
                yarn1201To1192Method = mthMap,
                unchangedMethods = unchMth,
                ambiguousMethods = ambigMth,
                sourceHierarchy = srcHierarchy,
                sourceFieldTypes = srcFieldTypes,
                sourceMethodReturnTypes = srcMethodRets,
                sourceMinecraftClasses = srcMcClasses,
                targetClasses = tgtClasses,
                functionalSamParams = samParams,
                fabricEventCallbackTypes = eventCallbacks,
                targetMethodDescriptors = tgtMethodDescs,
                targetFields = tgtFields,
                targetHierarchy = tgtHierarchy,
                targetFieldDescriptors = tgtFieldDescs,
                injectionTargets = InjectionTargets(source, target, injectionNames),
                directSoundEvents = directSounds(source, target, srcTiny, tgtTiny),
                canPrefixIdentifier = supportsPrefix(source, target),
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
            samParams: MutableMap<String, List<String>>,
            eventCallbacks: MutableMap<Pair<String, String>, String>,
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
                                indexClassBytes(ins.readBytes(), isPrimaryMc, hierarchy, fieldTypes, methodRets, methodRetConflicts, mcClasses, samParams, eventCallbacks)
                            }
                        } else if (name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                            val nested = jf.getInputStream(e).use { it.readBytes() }
                            ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
                                var sub = zis.nextEntry
                                while (sub != null) {
                                    if (!sub.isDirectory && sub.name.endsWith(".class") && !sub.name.startsWith("META-INF/")) {
                                        indexClassBytes(zis.readBytes(), false, hierarchy, fieldTypes, methodRets, methodRetConflicts, mcClasses, samParams, eventCallbacks)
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
            samParams: MutableMap<String, List<String>>,
            eventCallbacks: MutableMap<Pair<String, String>, String>,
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
                    if (ft == "net.fabricmc.fabric.api.event.Event") {
                        val sigAttr = f.getAttribute(SignatureAttribute.tag) as? SignatureAttribute
                        val sig = sigAttr?.signature
                        if (sig != null) {
                            val m = EVENT_SIG_RX.matchEntire(sig)
                            if (m != null) {
                                val cbDot = m.groupValues[1].replace('/', '.').replace('$', '.')
                                eventCallbacks.putIfAbsent(dotName to f.name, cbDot)
                            }
                        }
                    }
                }
                val abstractSamMethods = mutableListOf<String>()
                for (m in cf.methods) {
                    val mName = m.name
                    if (mName == "<init>" || mName == "<clinit>" || mName.contains('$')) continue
                    val desc = m.descriptor
                    if (cf.isInterface && (m.accessFlags and AccessFlag.ABSTRACT) != 0 &&
                        (m.accessFlags and AccessFlag.STATIC) == 0 &&
                        mName !in setOf("equals", "hashCode", "toString")
                    ) {
                        abstractSamMethods.add(desc)
                    }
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
                if (cf.isInterface && abstractSamMethods.size == 1) {
                    parseMethodParamTypes(abstractSamMethods[0])?.let { params ->
                        samParams.putIfAbsent(dotName, params)
                    }
                }
            }
        }

        private fun indexTargetClassBytes(
            bytes: ByteArray,
            outClasses: MutableSet<String>,
            outMethodDescs: MutableMap<Pair<String, String>, MutableSet<String>>,
            outMethodArities: MutableSet<Triple<String, String, Int>>,
            outFields: MutableSet<Pair<String, String>>,
            outFieldDescs: MutableMap<Pair<String, String>, String>,
            outHierarchy: MutableMap<String, MutableSet<String>>,
        ) {
            runCatching {
                val cf = ClassFile(DataInputStream(BufferedInputStream(ByteArrayInputStream(bytes))))
                val dotName = cf.name.replace('$', '.')
                outClasses.add(cf.name)
                outClasses.add(dotName)
                val parents = outHierarchy.computeIfAbsent(dotName) { linkedSetOf() }
                val sup = cf.superclass
                if (!sup.isNullOrEmpty() && sup != "java.lang.Object") {
                    parents.add(sup.replace('$', '.'))
                }
                for (iface in cf.interfaces) {
                    if (iface.isNotEmpty()) parents.add(iface.replace('$', '.'))
                }
                for (f in cf.fields) {
                    outFields.add(dotName to f.name)
                    outFieldDescs.putIfAbsent(dotName to f.name, f.descriptor)
                }
                for (m in cf.methods) {
                    val mName = m.name
                    val desc = m.descriptor
                    outMethodDescs.computeIfAbsent(dotName to mName) { linkedSetOf() }.add(desc)
                    outMethodArities.add(Triple(dotName, mName, countDescriptorParams(desc)))
                }
            }
        }

        private fun indexTargetBytecodeJar(
            jar: Path,
            outClasses: MutableSet<String>,
            outMethodDescs: MutableMap<Pair<String, String>, MutableSet<String>>,
            outMethodArities: MutableSet<Triple<String, String, Int>>,
            outFields: MutableSet<Pair<String, String>>,
            outFieldDescs: MutableMap<Pair<String, String>, String>,
            outHierarchy: MutableMap<String, MutableSet<String>>,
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
                            val bytes = jf.getInputStream(e).use { it.readBytes() }
                            indexTargetClassBytes(bytes, outClasses, outMethodDescs, outMethodArities, outFields, outFieldDescs, outHierarchy)
                        } else if (name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                            val nested = jf.getInputStream(e).use { it.readBytes() }
                            ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
                                var sub = zis.nextEntry
                                while (sub != null) {
                                    if (!sub.isDirectory && sub.name.endsWith(".class") && !sub.name.startsWith("META-INF/")) {
                                        indexTargetClassBytes(zis.readBytes(), outClasses, outMethodDescs, outMethodArities, outFields, outFieldDescs, outHierarchy)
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
