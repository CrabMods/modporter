package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.SdkPair
import javassist.ClassPool
import javassist.CtClass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarFile
import java.util.zip.ZipInputStream
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Shared paired SDK context for a single `neoforge@1.21.1 -> fabric@1.21.1` `--sdk-lock` run.
 * Joins official Mojang ProGuard mappings, Intermediary Tiny v2, and Yarn Tiny v2 strictly from
 * the verified SDK lock directory (zero hardcoded guesses or blind regex tables).
 */
internal class NeoForgeToFabricSdkContext(
    val sdkPair: SdkPair? = null,
    private val overrideMappingTable: MappingTable? = null,
    val deferFlushToFinalPass: Boolean = false,
    private val overrideTargetClasspath: List<Path>? = null,
    private val fixtureSourceRoot: Path? = null,
) {
    data class ModInfo(val id: String, val version: String, val jar: Path)

    data class MappedMethod(
        val ownerMojang: String,
        val mojangName: String,
        val yarnName: String,
        val mojangDesc: String,
        val yarnDesc: String,
    ) {
        val paramCount: Int get() = MappingTable.countDescriptorParams(mojangDesc)
    }

    data class MappedField(
        val ownerMojang: String,
        val mojangName: String,
        val yarnName: String,
        val mojangDesc: String,
        val yarnDesc: String,
    )

    class MappingTable(
        val mojangToYarnClass: Map<String, String>,
        val yarnToMojangClass: Map<String, String>,
        val methodsByOwnerAndName: Map<Pair<String, String>, List<MappedMethod>>,
        val fieldsByOwnerAndName: Map<Pair<String, String>, List<MappedField>>,
    ) {
        val isEmpty: Boolean get() = mojangToYarnClass.isEmpty()

        fun mapClass(mojangFqn: String): String? =
            mojangToYarnClass[mojangFqn] ?: mojangToYarnClass[mojangFqn.replace('$', '.')]

        fun mapClassJvm(mojangJvmFqn: String): String? =
            mojangToYarnClass[mojangJvmFqn]
                ?: mojangToYarnClass[mojangJvmFqn.replace('$', '.')]

        fun mapClassInternal(mojangInternal: String): String? =
            mojangToYarnClass[mojangInternal.replace('/', '.')]?.replace('.', '/')

        /**
         * Maps a Mixin `@At(target = ...)` descriptor string from Mojang to Yarn:
         * - `Lowner;method(args)ret` (INVOKE / constructor `<init>`)
         * - `Lowner;field:desc` (FIELD)
         * - `Lowner;` (NEW / class)
         */
        fun mapMixinMemberTarget(rawTarget: String, supertypesLookup: (String) -> List<String> = { emptyList() }): String? {
            if (!rawTarget.startsWith("L")) {
                // Bare internal class name e.g. net/minecraft/world/item/PotionItem
                if (isMojangInternal(rawTarget)) {
                    return mapClassInternal(rawTarget)
                }
                return null
            }
            val semi = rawTarget.indexOf(';')
            if (semi < 0) return null
            val ownerInternal = rawTarget.substring(1, semi)
            if (!isMojangInternal(ownerInternal)) return null
            val mappedOwner = mapClassInternal(ownerInternal) ?: return null
            val rest = rawTarget.substring(semi + 1)
            if (rest.isEmpty()) {
                return "L$mappedOwner;"
            }
            val ownerDot = ownerInternal.replace('/', '.').replace('$', '.')
            val lparen = rest.indexOf('(')
            if (lparen >= 0) {
                val mName = rest.substring(0, lparen)
                val desc = rest.substring(lparen)
                val mappedDesc = mapDescriptor(desc)
                val mappedName = if (mName == "<init>" || mName == "<clinit>") {
                    mName
                } else {
                    val arity = countDescriptorParams(desc)
                    val pTypes = descriptorParamTypes(desc)
                    resolveUniqueMethod(ownerDot, mName, arity, supertypesLookup(ownerDot), pTypes, desc)?.yarnName ?: return null
                }
                return "L$mappedOwner;$mappedName$mappedDesc"
            }
            val colon = rest.indexOf(':')
            if (colon >= 0) {
                val fName = rest.substring(0, colon)
                val fDesc = rest.substring(colon + 1)
                val mappedFieldDesc = mapDescriptor(fDesc)
                val mappedFieldName = resolveUniqueField(ownerDot, fName, supertypesLookup(ownerDot))?.yarnName ?: return null
                return "L$mappedOwner;$mappedFieldName:$mappedFieldDesc"
            }
            return null
        }

        fun mapDescriptor(mojangDesc: String): String {
            val out = StringBuilder(mojangDesc.length + 16)
            var i = 0
            while (i < mojangDesc.length) {
                val c = mojangDesc[i]
                if (c == 'L') {
                    val semi = mojangDesc.indexOf(';', i + 1)
                    if (semi < 0) {
                        out.append(mojangDesc.substring(i))
                        break
                    }
                    val internal = mojangDesc.substring(i + 1, semi)
                    val mapped = mapClassInternal(internal) ?: internal
                    out.append('L').append(mapped).append(';')
                    i = semi + 1
                } else {
                    out.append(c)
                    i++
                }
            }
            return out.toString()
        }

        /** Filter by the declaration signature before applying shadowing. Arity
         * is declaration arity, never a guess about array expansion at a call. */
        fun resolveUniqueMethod(
            ownerMojang: String,
            mojangName: String,
            paramCount: Int?,
            supertypes: List<String> = emptyList(),
            paramTypeFqns: List<String>? = null,
            descriptor: String? = null,
        ): MappedMethod? {
            if (paramTypeFqns != null && paramCount != null && paramTypeFqns.size != paramCount) return null
            val owners = (listOf(ownerMojang) + supertypes).map { it.replace('$', '.') }.distinct()
            val matches = mutableListOf<MappedMethod>()
            for (owner in owners) {
                val candidates = methodsByOwnerAndName[owner to mojangName].orEmpty().filter {
                    (paramCount == null || it.paramCount == paramCount) &&
                        (descriptor == null || it.mojangDesc == descriptor) &&
                        (paramTypeFqns == null || descriptorParamTypes(it.mojangDesc) == paramTypeFqns)
                }.distinct()
                if (candidates.isEmpty()) continue
                if (mapClass(owner) == null || candidates.size != 1) return null
                val method = candidates.single()
                if (method.ownerMojang.replace('$', '.') != owner || method.mojangName != mojangName) return null
                if (owner == owners.first() && (descriptor != null || paramTypeFqns != null)) return method
                matches.add(method)
            }
            return matches.singleOrNull()
        }

        fun resolveUniqueField(
            ownerMojang: String,
            mojangName: String,
            supertypes: List<String> = emptyList(),
        ): MappedField? {
            val matches = mutableListOf<MappedField>()
            val searchOrder = (listOf(ownerMojang) + supertypes).map { it.replace('$', '.') }.distinct()
            for (owner in searchOrder) {
                val candidates = fieldsByOwnerAndName[owner to mojangName] ?: continue
                if (mapClass(owner) == null) return null
                val selected = candidates.distinct().singleOrNull() ?: return null
                if (owner == searchOrder.first()) return selected
                matches.add(selected)
            }
            return matches.singleOrNull()
        }

        /**
         * Resolves a Mojang `Registries.<FIELD>` / `BuiltInRegistries.<FIELD>` or already-mapped Yarn
         * `RegistryKeys.<FIELD>` / `Registries.<FIELD>` constant strictly against the paired SDK's
         * `BuiltInRegistries` -> Yarn `Registries` mapping table. Fails closed (`null`) if unmapped.
         */
        fun resolveBuiltInRegistryField(yarnOrMojangFieldName: String): String? {
            val builtInOwner = "net.minecraft.core.registries.BuiltInRegistries"
            val keysOwner = "net.minecraft.core.registries.Registries"
            for ((pair, fields) in fieldsByOwnerAndName) {
                if (pair.first == builtInOwner) {
                    fields.firstOrNull { it.yarnName == yarnOrMojangFieldName }?.let { return it.yarnName }
                }
            }
            fieldsByOwnerAndName[builtInOwner to yarnOrMojangFieldName]?.singleOrNull()?.let { return it.yarnName }
            val mojangKeyName = fieldsByOwnerAndName.entries
                .firstOrNull { (pair, fields) -> pair.first == keysOwner && fields.any { it.yarnName == yarnOrMojangFieldName } }
                ?.key?.second
            if (mojangKeyName != null) {
                fieldsByOwnerAndName[builtInOwner to mojangKeyName]?.singleOrNull()?.let { return it.yarnName }
            }
            return null
        }

        companion object {
            val EMPTY = MappingTable(emptyMap(), emptyMap(), emptyMap(), emptyMap())

            fun isMojangNamespace(fqn: String): Boolean =
                fqn.startsWith("net.minecraft.") ||
                    fqn.startsWith("com.mojang.blaze3d.") ||
                    fqn.startsWith("com.mojang.math.") ||
                    fqn.startsWith("com.mojang.realmsclient.")

            fun isMojangInternal(internal: String): Boolean =
                internal.startsWith("net/minecraft/") ||
                    internal.startsWith("com/mojang/blaze3d/") ||
                    internal.startsWith("com/mojang/math/") ||
                    internal.startsWith("com/mojang/realmsclient/")

            fun descriptorReturnType(desc: String): String? {
                val close = desc.indexOf(')')
                if (close < 0 || close + 1 >= desc.length) return null
                val ret = desc.substring(close + 1)
                if (ret.startsWith("L") && ret.endsWith(";")) {
                    return ret.substring(1, ret.length - 1).replace('/', '.').replace('$', '.')
                }
                return null
            }

            fun descriptorParamTypes(desc: String): List<String> {
                val start = desc.indexOf('(')
                val end = desc.indexOf(')')
                if (start < 0 || end <= start) return emptyList()
                val out = mutableListOf<String>()
                var i = start + 1
                while (i < end) {
                    var dims = 0
                    while (i < end && desc[i] == '[') {
                        dims++
                        i++
                    }
                    if (i >= end) break
                    val base = when (desc[i]) {
                        'Z' -> { i++; "boolean" }
                        'B' -> { i++; "byte" }
                        'S' -> { i++; "short" }
                        'C' -> { i++; "char" }
                        'I' -> { i++; "int" }
                        'J' -> { i++; "long" }
                        'F' -> { i++; "float" }
                        'D' -> { i++; "double" }
                        'L' -> {
                            val semi = desc.indexOf(';', i + 1)
                            if (semi < 0 || semi >= end) return out
                            val internal = desc.substring(i + 1, semi)
                            i = semi + 1
                            internal.replace('/', '.').replace('$', '.')
                        }
                        else -> { i++; "?" }
                    }
                    out.add(base + "[]".repeat(dims))
                }
                return out
            }

            fun countDescriptorParams(desc: String): Int {
                val start = desc.indexOf('(')
                val end = desc.indexOf(')')
                if (start < 0 || end <= start) return 0
                var count = 0
                var i = start + 1
                while (i < end) {
                    when (desc[i]) {
                        'L' -> {
                            val semi = desc.indexOf(';', i + 1)
                            if (semi < 0 || semi >= end) return count
                            i = semi + 1
                            count++
                        }
                        '[' -> i++
                        else -> {
                            i++
                            count++
                        }
                    }
                }
                return count
            }

            /**
             * Joins ProGuard client mappings (mojang -> obf), Intermediary Tiny v2 (obf -> inter),
             * and Yarn Tiny v2 (inter -> yarn) into an exact Mojang -> Yarn mapping table.
             */
            fun fromFiles(mojangProguardTxt: Path, intermediaryTinyJar: Path, yarnTinyJar: Path): MappingTable {
                val interText = readTinyFromJar(intermediaryTinyJar) ?: return EMPTY
                val yarnText = readTinyFromJar(yarnTinyJar) ?: return EMPTY
                val mojangText = mojangProguardTxt.readText(UTF_8)
                return fromTexts(mojangText, interText, yarnText)
            }

            fun fromTexts(mojangProguardText: String, intermediaryTinyText: String, yarnTinyText: String): MappingTable {
                // Step 1: Parse Intermediary Tiny v2 (header usually: tiny 2 0 official intermediary)
                val obfToInterClass = HashMap<String, String>(16384)
                val interToObfClass = HashMap<String, String>(16384)
                val obfToInterMethod = HashMap<Triple<String, String, String>, String>(65536)
                val obfToInterField = HashMap<Triple<String, String, String>, String>(65536)

                var curObfClass: String? = null
                for (rawLine in intermediaryTinyText.lineSequence()) {
                    if (rawLine.isEmpty() || rawLine.startsWith("tiny\t")) continue
                    val parts = rawLine.split('\t')
                    when {
                        parts[0] == "c" && parts.size >= 3 -> {
                            curObfClass = parts[1]
                            val inter = parts[2]
                            obfToInterClass[parts[1]] = inter
                            interToObfClass[inter] = parts[1]
                        }
                        parts[0].isEmpty() && parts.size >= 5 && curObfClass != null -> {
                            when (parts[1]) {
                                "m" -> obfToInterMethod[Triple(curObfClass, parts[3], parts[2])] = parts[4]
                                "f" -> obfToInterField[Triple(curObfClass, parts[3], parts[2])] = parts[4]
                            }
                        }
                    }
                }

                // Step 2: Parse Yarn Tiny v2 (header: tiny 2 0 intermediary named)
                val interToYarnClass = HashMap<String, String>(16384)
                val interToYarnMethod = HashMap<String, String>(65536) // interName -> yarnName
                val interToYarnField = HashMap<String, String>(65536) // interName -> yarnName
                val interMethodByOwnerName = HashMap<Pair<String, String>, String>(65536)
                val interFieldByOwnerName = HashMap<Pair<String, String>, String>(65536)

                var curInterClass: String? = null
                for (rawLine in yarnTinyText.lineSequence()) {
                    if (rawLine.isEmpty() || rawLine.startsWith("tiny\t")) continue
                    val parts = rawLine.split('\t')
                    when {
                        parts[0] == "c" && parts.size >= 3 -> {
                            curInterClass = parts[1]
                            interToYarnClass[parts[1]] = parts[2]
                        }
                        parts[0].isEmpty() && parts.size >= 5 && curInterClass != null -> {
                            when (parts[1]) {
                                "m" -> {
                                    interMethodByOwnerName[curInterClass to parts[3]] = parts[4]
                                    interToYarnMethod[parts[3]] = parts[4]
                                }
                                "f" -> {
                                    interFieldByOwnerName[curInterClass to parts[3]] = parts[4]
                                    interToYarnField[parts[3]] = parts[4]
                                }
                            }
                        }
                    }
                }

                // Step 3: Parse Mojang ProGuard mappings (class: mojang.Pkg.Cls -> obf:)
                val obfToMojClass = HashMap<String, String>(16384)
                val mojToObfClass = HashMap<String, String>(16384)
                val mojangToYarnClass = HashMap<String, String>(16384)
                val yarnToMojangClass = HashMap<String, String>(16384)

                // First pass: classes only (so method/field descriptors can be converted to obf descriptors)
                for (rawLine in mojangProguardText.lineSequence()) {
                    if (rawLine.isEmpty() || rawLine.startsWith('#') || rawLine[0].isWhitespace()) continue
                    val arrow = rawLine.indexOf(" -> ")
                    if (arrow < 0) continue
                    val moj = rawLine.substring(0, arrow).trim()
                    val obf = rawLine.substring(arrow + 4).trim().trimEnd(':')
                    val mojInternal = moj.replace('.', '/')
                    val obfInternal = obf.replace('.', '/')
                    obfToMojClass[obfInternal] = mojInternal
                    mojToObfClass[moj] = obfInternal
                    val inter = obfToInterClass[obfInternal] ?: continue
                    val yarnInternal = interToYarnClass[inter] ?: inter
                    val mojDot = mojInternal.replace('/', '.').replace('$', '.')
                    val yarnDot = yarnInternal.replace('/', '.').replace('$', '.')
                    mojangToYarnClass[mojDot] = yarnDot
                    mojangToYarnClass[mojInternal.replace('/', '.')] = yarnInternal.replace('/', '.')
                    yarnToMojangClass[yarnDot] = mojDot
                    yarnToMojangClass[yarnInternal.replace('/', '.')] = mojInternal.replace('/', '.')
                }

                fun mojTypeToObfDesc(type: String): String {
                    var t = type.trim()
                    val dims = StringBuilder()
                    while (t.endsWith("[]")) {
                        dims.append('[')
                        t = t.substring(0, t.length - 2)
                    }
                    val base = when (t) {
                        "void" -> "V"
                        "boolean" -> "Z"
                        "byte" -> "B"
                        "short" -> "S"
                        "char" -> "C"
                        "int" -> "I"
                        "long" -> "J"
                        "float" -> "F"
                        "double" -> "D"
                        else -> "L${mojToObfClass[t] ?: t.replace('.', '/')};"
                    }
                    return dims.toString() + base
                }

                fun mojTypeToMojDesc(type: String): String {
                    var t = type.trim()
                    val dims = StringBuilder()
                    while (t.endsWith("[]")) {
                        dims.append('[')
                        t = t.substring(0, t.length - 2)
                    }
                    val base = when (t) {
                        "void" -> "V"
                        "boolean" -> "Z"
                        "byte" -> "B"
                        "short" -> "S"
                        "char" -> "C"
                        "int" -> "I"
                        "long" -> "J"
                        "float" -> "F"
                        "double" -> "D"
                        else -> "L${t.replace('.', '/')};"
                    }
                    return dims.toString() + base
                }

                fun descObfToYarn(obfDesc: String): String {
                    val out = StringBuilder(obfDesc.length + 16)
                    var i = 0
                    while (i < obfDesc.length) {
                        val c = obfDesc[i]
                        if (c == 'L') {
                            val semi = obfDesc.indexOf(';', i + 1)
                            if (semi < 0) {
                                out.append(obfDesc.substring(i))
                                break
                            }
                            val obfInternal = obfDesc.substring(i + 1, semi)
                            val inter = obfToInterClass[obfInternal]
                            val yarn = inter?.let { interToYarnClass[it] ?: it } ?: obfInternal
                            out.append('L').append(yarn).append(';')
                            i = semi + 1
                        } else {
                            out.append(c)
                            i++
                        }
                    }
                    return out.toString()
                }

                // Second pass: methods & fields
                val methodsByOwnerAndName = HashMap<Pair<String, String>, MutableList<MappedMethod>>(65536)
                val fieldsByOwnerAndName = HashMap<Pair<String, String>, MutableList<MappedField>>(32768)
                var curMojDot: String? = null
                var curObfInternal: String? = null
                var curInterInternal: String? = null

                for (rawLine in mojangProguardText.lineSequence()) {
                    if (rawLine.isEmpty() || rawLine.startsWith('#')) continue
                    if (!rawLine[0].isWhitespace()) {
                        val arrow = rawLine.indexOf(" -> ")
                        if (arrow < 0) {
                            curMojDot = null; curObfInternal = null; curInterInternal = null
                            continue
                        }
                        val moj = rawLine.substring(0, arrow).trim()
                        val obf = rawLine.substring(arrow + 4).trim().trimEnd(':')
                        curMojDot = moj.replace('$', '.')
                        curObfInternal = obf.replace('.', '/')
                        curInterInternal = obfToInterClass[curObfInternal]
                        continue
                    }
                    val ownerMoj = curMojDot ?: continue
                    val ownerObf = curObfInternal ?: continue
                    val ownerInter = curInterInternal ?: continue
                    var trimmed = rawLine.trim()
                    // Strip optional leading line number range e.g. 12:34:
                    while (trimmed.isNotEmpty() && trimmed[0].isDigit()) {
                        val colon = trimmed.indexOf(':')
                        if (colon < 0) break
                        trimmed = trimmed.substring(colon + 1)
                    }
                    val arrow = trimmed.indexOf(" -> ")
                    if (arrow < 0) continue
                    val lhs = trimmed.substring(0, arrow).trim()
                    val obfName = trimmed.substring(arrow + 4).trim()
                    val lparen = lhs.indexOf('(')
                    if (lparen >= 0) {
                        val rparen = lhs.indexOf(')', lparen)
                        if (rparen < 0) continue
                        val beforeParen = lhs.substring(0, lparen).trim()
                        val sp = beforeParen.lastIndexOf(' ')
                        if (sp < 0) continue
                        val retType = beforeParen.substring(0, sp).trim()
                        val mojName = beforeParen.substring(sp + 1).trim()
                        if (mojName == "<init>" || mojName == "<clinit>" || mojName.startsWith("lambda$")) continue
                        val paramsRaw = lhs.substring(lparen + 1, rparen).trim()
                        val params = if (paramsRaw.isEmpty()) emptyList() else paramsRaw.split(',').map { it.trim() }
                        val obfDesc = "(${params.joinToString("", transform = ::mojTypeToObfDesc)})${mojTypeToObfDesc(retType)}"
                        val mojDesc = "(${params.joinToString("", transform = ::mojTypeToMojDesc)})${mojTypeToMojDesc(retType)}"
                        val interName = obfToInterMethod[Triple(ownerObf, obfName, obfDesc)] ?: continue
                        val yarnName = interMethodByOwnerName[ownerInter to interName]
                            ?: interToYarnMethod[interName]
                            ?: interName
                        val yarnDesc = descObfToYarn(obfDesc)
                        val entry = MappedMethod(ownerMoj, mojName, yarnName, mojDesc, yarnDesc)
                        methodsByOwnerAndName.computeIfAbsent(ownerMoj to mojName) { mutableListOf() }.add(entry)
                    } else {
                        val sp = lhs.lastIndexOf(' ')
                        if (sp < 0) continue
                        val fieldType = lhs.substring(0, sp).trim()
                        val mojName = lhs.substring(sp + 1).trim()
                        val obfDesc = mojTypeToObfDesc(fieldType)
                        val mojDesc = mojTypeToMojDesc(fieldType)
                        val interName = obfToInterField[Triple(ownerObf, obfName, obfDesc)] ?: continue
                        val yarnName = interFieldByOwnerName[ownerInter to interName]
                            ?: interToYarnField[interName]
                            ?: interName
                        val yarnDesc = descObfToYarn(obfDesc)
                        val entry = MappedField(ownerMoj, mojName, yarnName, mojDesc, yarnDesc)
                        fieldsByOwnerAndName.computeIfAbsent(ownerMoj to mojName) { mutableListOf() }.add(entry)
                    }
                }

                return MappingTable(mojangToYarnClass, yarnToMojangClass, methodsByOwnerAndName, fieldsByOwnerAndName)
            }

            private fun readTinyFromJar(jar: Path): String? {
                if (!jar.isRegularFile()) return null
                return runCatching {
                    JarFile(jar.toFile()).use { jf ->
                        val entry = jf.getJarEntry("mappings/mappings.tiny") ?: return null
                        jf.getInputStream(entry).bufferedReader(UTF_8).use { it.readText() }
                    }
                }.getOrNull()
            }
        }
    }

    class BytecodeIndex(jars: List<Path>) {
        private val pool = ClassPool(false).apply { appendSystemPath() }
        private val loadedClassNames = mutableSetOf<String>()

        init {
            for (jar in jars) {
                if (!jar.isRegularFile()) continue
                indexJar(jar)
            }
        }

        private fun indexJar(jar: Path) {
            runCatching {
                JarFile(jar.toFile()).use { jf ->
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val name = entry.name
                        if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                            register(jf.getInputStream(entry).use { it.readBytes() })
                        } else if (name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                            val nested = jf.getInputStream(entry).use { it.readBytes() }
                            ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
                                var sub = zis.nextEntry
                                while (sub != null) {
                                    if (!sub.isDirectory && sub.name.endsWith(".class") && !sub.name.startsWith("META-INF/")) {
                                        register(zis.readBytes())
                                    }
                                    sub = zis.nextEntry
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun register(bytes: ByteArray) {
            runCatching {
                val ct = pool.makeClass(ByteArrayInputStream(bytes), false)
                loadedClassNames.add(ct.name)
                loadedClassNames.add(ct.name.replace('$', '.'))
            }
        }

        fun containsSdkClass(fqn: String): Boolean = fqn in loadedClassNames

        fun hasClass(fqn: String): Boolean =
            fqn in loadedClassNames ||
                fqn.replace('$', '.') in loadedClassNames ||
                runCatching { pool.getOrNull(fqn) != null }.getOrDefault(false)

        fun getClass(fqn: String): CtClass? {
            runCatching { pool.getOrNull(fqn) }.getOrNull()?.let { return it }
            var candidate = fqn
            while (candidate.contains('.')) {
                val lastDot = candidate.lastIndexOf('.')
                candidate = candidate.substring(0, lastDot) + '$' + candidate.substring(lastDot + 1)
                runCatching { pool.getOrNull(candidate) }.getOrNull()?.let { return it }
            }
            return null
        }

        fun supertypesOf(fqn: String): List<String> {
            val result = linkedSetOf<String>()
            val queue = ArrayDeque<String>()
            queue.add(fqn)
            val visited = mutableSetOf<String>()
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                val ct = getClass(cur) ?: continue
                runCatching { ct.superclass }.getOrNull()?.name?.replace('$', '.')?.let { sup ->
                    if (sup != "java.lang.Object" && result.add(sup)) queue.add(sup)
                }
                runCatching { ct.interfaces }.getOrNull()?.forEach { iface ->
                    val name = iface.name.replace('$', '.')
                    if (result.add(name)) queue.add(name)
                }
            }
            return result.toList()
        }

        fun hasMethod(ownerInternalOrFqn: String, methodName: String, jvmDesc: String): Boolean {
            if (methodName == "<clinit>") return true
            val dotFqn = ownerInternalOrFqn.replace('/', '.')
            val searchOrder = listOf(dotFqn) + supertypesOf(dotFqn)
            for (clsName in searchOrder) {
                val ct = getClass(clsName) ?: continue
                if (methodName == "<init>") {
                    if (runCatching { ct.getConstructor(jvmDesc) != null }.getOrDefault(false)) return true
                } else {
                    if (runCatching { ct.getMethod(methodName, jvmDesc) != null }.getOrDefault(false)) return true
                }
            }
            return false
        }

        fun hasField(ownerInternalOrFqn: String, fieldName: String, jvmDesc: String? = null): Boolean {
            val dotFqn = ownerInternalOrFqn.replace('/', '.')
            val searchOrder = listOf(dotFqn) + supertypesOf(dotFqn)
            for (clsName in searchOrder) {
                val ct = getClass(clsName) ?: continue
                val matched = runCatching {
                    val f = ct.getDeclaredField(fieldName)
                    jvmDesc == null || f.signature == jvmDesc
                }.getOrDefault(false)
                if (matched) return true
            }
            return false
        }

        private fun visibilityRank(mods: Int): Int = when {
            javassist.Modifier.isPublic(mods) -> 3
            javassist.Modifier.isProtected(mods) -> 2
            javassist.Modifier.isPrivate(mods) -> 0
            else -> 1
        }

        fun fieldModifiers(ownerInternalOrFqn: String, fieldName: String, jvmDesc: String? = null): Int? {
            val dotFqn = ownerInternalOrFqn.replace('/', '.')
            val searchOrder = listOf(dotFqn) + supertypesOf(dotFqn)
            for (clsName in searchOrder) {
                val ct = getClass(clsName) ?: continue
                val mods = runCatching {
                    val f = ct.getDeclaredField(fieldName)
                    if (jvmDesc == null || f.signature == jvmDesc) f.modifiers else null
                }.getOrNull()
                if (mods != null) return mods
            }
            return null
        }

        fun fieldVisibilityRank(ownerInternalOrFqn: String, fieldName: String, jvmDesc: String? = null): Int? =
            fieldModifiers(ownerInternalOrFqn, fieldName, jvmDesc)?.let(::visibilityRank)

        fun declaresMethod(owner: String, name: String, descriptor: String, variadic: Boolean): Boolean {
            if (!containsSdkClass(owner)) return false
            val declaration = getClass(owner)?.declaredMethods?.singleOrNull {
                it.name == name && it.signature == descriptor
            } ?: return false
            return ((declaration.modifiers and javassist.bytecode.AccessFlag.VARARGS) != 0) == variadic
        }

        fun methodVisibilityRank(ownerInternalOrFqn: String, methodName: String, jvmDesc: String): Int? {
            if (methodName.startsWith("<")) return null
            val dotFqn = ownerInternalOrFqn.replace('/', '.')
            val searchOrder = listOf(dotFqn) + supertypesOf(dotFqn)
            for (clsName in searchOrder) {
                val ct = getClass(clsName) ?: continue
                val mods = runCatching { ct.getMethod(methodName, jvmDesc)?.modifiers }.getOrNull()
                if (mods != null) return visibilityRank(mods)
            }
            return null
        }
    }

    val mappingTable: MappingTable by lazy {
        overrideMappingTable?.let { return@lazy it }
        val pair = sdkPair ?: return@lazy MappingTable.EMPTY
        val allJars = pair.sourceClasspath + pair.targetClasspath
        val interJar = allJars.firstOrNull { it.fileName.toString().startsWith("intermediary-1.21.1") }
        val yarnJar = allJars.firstOrNull { it.fileName.toString().startsWith("yarn-1.21.1") }
        val mojangTxt = allJars.mapNotNull { it.parent }.distinct()
            .map { it.resolve("mojang-client-mappings-1.21.1.txt") }
            .firstOrNull { it.isRegularFile() }
        if (interJar == null || yarnJar == null || mojangTxt == null) {
            return@lazy MappingTable.EMPTY
        }
        MappingTable.fromFiles(mojangTxt, interJar, yarnJar)
    }

    val sourceIndex: BytecodeIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        BytecodeIndex(listOf(pair.source) + pair.sourceClasspath)
    }

    val targetIndex: BytecodeIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        BytecodeIndex(listOf(pair.target) + pair.targetClasspath)
    }

    val targetModsById: Map<String, ModInfo> by lazy {
        val targetCp = overrideTargetClasspath ?: sdkPair?.targetClasspath ?: return@lazy emptyMap()
        val map = linkedMapOf<String, ModInfo>()
        for (jar in targetCp) {
            val info = readFabricModInfo(jar) ?: continue
            map.putIfAbsent(info.id, info)
        }
        map
    }

    val targetYarnVersion: String? by lazy {
        val targetCp = overrideTargetClasspath ?: sdkPair?.targetClasspath ?: return@lazy null
        for (jar in targetCp) {
            val m = Regex("""^yarn-(1\.21\.1\+build\.\d+)-v2\.jar$""").find(jar.fileName.toString())
            if (m != null) return@lazy m.groupValues[1]
        }
        null
    }

    private fun readFabricModInfo(jar: Path): ModInfo? {
        if (!jar.isRegularFile()) return null
        return runCatching {
            JarFile(jar.toFile()).use { jf ->
                val entry = jf.getJarEntry("fabric.mod.json") ?: return null
                val text = jf.getInputStream(entry).bufferedReader(UTF_8).use { it.readText() }
                val obj = Json.parseToJsonElement(text).jsonObject
                val id = obj["id"]?.jsonPrimitive?.content ?: return null
                val version = obj["version"]?.jsonPrimitive?.content ?: return null
                ModInfo(id, version, jar)
            }
        }.getOrNull()
    }

    fun createSourceSolver(info: NeoForgeToFabricProjectLayout.ProjectInfo): CombinedTypeSolver? {
        // Injected mapping fixtures still need Java source and JDK symbol ownership.
        if (sdkPair == null && overrideMappingTable != null) {
            val roots = info.javaRoots + listOfNotNull(fixtureSourceRoot)
            return buildSolver(info.copy(javaRoots = roots), emptyList())
        }
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun projectSourceSolver(info: NeoForgeToFabricProjectLayout.ProjectInfo): CombinedTypeSolver =
        buildSolver(info, emptyList())

    private fun buildSolver(info: NeoForgeToFabricProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        for (dir in info.javaRoots) {
            if (dir.isDirectory()) solver.add(JavaParserTypeSolver(dir, cfg))
        }
        for (jar in jars) {
            if (!jar.isRegularFile()) continue
            runCatching { Files.newInputStream(jar).use { solver.add(JarTypeSolver(it)) } }
            runCatching {
                JarFile(jar.toFile()).use { jf ->
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (!e.isDirectory && e.name.startsWith("META-INF/jars/") && e.name.endsWith(".jar")) {
                            val bytes = jf.getInputStream(e).use { it.readBytes() }
                            runCatching { ByteArrayInputStream(bytes).use { solver.add(JarTypeSolver(it)) } }
                        }
                    }
                }
            }
        }
        return solver
    }

    // Per-project shared state accumulated across passes
    private val migratedProjects = ConcurrentHashMap.newKeySet<Path>()
    private val cachedSourceProperties = ConcurrentHashMap<Path, Map<String, String>>()
    private val cachedSourceModsToml = ConcurrentHashMap<Path, NeoForgeToFabricProjectLayout.ParsedNeoForgeModsToml>()
    private val cachedHadSourceModsToml = ConcurrentHashMap<Path, Boolean>()
    private val mainEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val clientEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val serverEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val gametestEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val accessWidenerFiles = ConcurrentHashMap<Path, String>()
    private val autoAccessWidenerEntries = ConcurrentHashMap<Path, MutableSet<String>>()
    private val stagedWrites = ConcurrentHashMap<Path, LinkedHashMap<Path, String>>()
    private val stagedDeletes = ConcurrentHashMap<Path, LinkedHashSet<Path>>()
    private val stagedChanges = mutableMapOf<Path, MutableList<Change>>()
    private val stagedNotes = mutableMapOf<Path, MutableList<ReportNote>>()
    private val originals = mutableMapOf<Path, MutableMap<Path, OriginalFile>>()
    private val refusedProjects = ConcurrentHashMap.newKeySet<Path>()

    fun cacheSourceMetadata(
        project: Path,
        properties: Map<String, String>,
        parsedToml: NeoForgeToFabricProjectLayout.ParsedNeoForgeModsToml?,
        hadModsTomlFile: Boolean = parsedToml != null,
    ) {
        val key = project.toAbsolutePath().normalize()
        cachedSourceProperties.putIfAbsent(key, properties)
        cachedHadSourceModsToml.putIfAbsent(key, hadModsTomlFile)
        if (parsedToml != null) cachedSourceModsToml.putIfAbsent(key, parsedToml)
    }

    fun hadSourceModsTomlFile(project: Path): Boolean =
        cachedHadSourceModsToml[project.toAbsolutePath().normalize()] ?: false

    private fun original(root: Path, file: Path): OriginalFile =
        originals.getOrPut(root) { linkedMapOf() }.getOrPut(file) { OriginalFile.capture(root, file) }

    fun sourceSnapshot(root: Path, file: Path): OriginalFile =
        synchronized(stagedWrites) { original(root, file) }

    private fun metadataInputs(root: Path) = originals[root].orEmpty().filterKeys {
        it == root.resolve("gradle.properties") || it.fileName.toString() == "neoforge.mods.toml"
    }

    fun inspectSource(root: Path) = NeoForgeToFabricProjectLayout.inspect(root) { sourceSnapshot(root, it) }

    fun verifyMetadataInputs(root: Path) = synchronized(stagedWrites) {
        if (cachedSourceProperties.containsKey(root)) {
            // Includes absence pins for each alternate descriptor location.
            val inputs = metadataInputs(root)
            check(root.resolve("gradle.properties") in inputs) { "Missing source metadata snapshot" }
            inputs.values.forEach { it.verify() }
        }
    }

    fun rememberOriginal(project: Path, input: OriginalFile) {
        synchronized(stagedWrites) {
            val root = project.toAbsolutePath().normalize()
            require(input.path.startsWith(root))
            originals.getOrPut(root) { linkedMapOf() }.putIfAbsent(input.path, input)?.verify()
        }
    }

    fun stageWrite(project: Path, file: Path, content: String) {
        val root = project.toAbsolutePath().normalize()
        val target = file.toAbsolutePath()
        synchronized(stagedWrites) {
            original(root, target)
            stagedDeletes[root]?.remove(target)
            stagedWrites.computeIfAbsent(root) { linkedMapOf() }[target] = content
        }
    }

    fun stageDelete(project: Path, file: Path) {
        val root = project.toAbsolutePath().normalize()
        val target = file.toAbsolutePath()
        synchronized(stagedWrites) {
            original(root, target)
            stagedWrites[root]?.remove(target)
            stagedDeletes.computeIfAbsent(root) { linkedSetOf() }.add(target)
        }
    }

    fun markRefusal(project: Path) {
        val root = project.toAbsolutePath().normalize()
        refusedProjects.add(root)
        synchronized(stagedWrites) {
            discardEdits(root)
            clearMetadata(root)
        }
    }

    fun hasPriorRefusal(project: Path): Boolean =
        project.toAbsolutePath().normalize() in refusedProjects

    // A veto must survive subsequent passes, and intermediate publication must retain
    // the source metadata and entrypoints needed by the resource pass.
    private fun discardEdits(root: Path) {
        synchronized(stagedWrites) {
            stagedWrites.remove(root)
            stagedDeletes.remove(root)
            stagedChanges.remove(root)
            stagedNotes.remove(root)
            originals.remove(root)
        }
    }

    private fun clearMetadata(root: Path) {
        cachedSourceProperties.remove(root)
        cachedSourceModsToml.remove(root)
        cachedHadSourceModsToml.remove(root)
    }

    fun clearStaged(project: Path) {
        val root = project.toAbsolutePath().normalize()
        synchronized(stagedWrites) {
            discardEdits(root)
            migratedProjects.remove(root)
            refusedProjects.remove(root)
            clearMetadata(root)
            mainEntrypoints.remove(root)
            clientEntrypoints.remove(root)
            serverEntrypoints.remove(root)
            gametestEntrypoints.remove(root)
            accessWidenerFiles.remove(root)
            autoAccessWidenerEntries.remove(root)
        }
    }

    fun effectiveFileExists(project: Path, file: Path): Boolean {
        val root = project.toAbsolutePath().normalize()
        val target = file.toAbsolutePath().normalize()
        synchronized(stagedWrites) {
            if (stagedDeletes[root]?.contains(target) == true) return false
            if (stagedWrites[root]?.containsKey(target) == true) return true
        }
        return sourceSnapshot(root, target).bytes != null
    }

    fun readEffectiveText(project: Path, file: Path): String? {
        val root = project.toAbsolutePath().normalize()
        val target = file.toAbsolutePath()
        synchronized(stagedWrites) {
            if (stagedDeletes[root]?.contains(target) == true) return null
            stagedWrites[root]?.get(target)?.let { return it }
            return original(root, target).bytes?.decodeToString(throwOnInvalidSequence = true)
        }
    }

    fun effectiveJavaFiles(project: Path, baseJavaFiles: List<Path>): List<Path> {
        val root = project.toAbsolutePath().normalize()
        val out = linkedSetOf<Path>()
        synchronized(stagedWrites) {
            val deletes = stagedDeletes[root].orEmpty()
            val writes = stagedWrites[root].orEmpty()
            for (f in baseJavaFiles) {
                val norm = f.toAbsolutePath().normalize()
                if (norm !in deletes) out.add(norm)
            }
            for (wf in writes.keys) {
                if (wf.extension == "java" && wf !in deletes) out.add(wf)
            }
        }
        return out.sorted()
    }

    /**
     * Only the publishing pass can attest to edits. Keep match counts and
     * refusals on the pass that checked them, even when publication is vetoed.
     */
    fun finishPass(
        root: Path,
        write: Boolean,
        pass: Pass,
        changes: List<Change>,
        notes: List<ReportNote>,
        refusals: List<RuleRefusal>,
        accepted: List<String>,
        isFinalPass: Boolean,
    ): PassResult = synchronized(stagedWrites) {
        try {
            val result = PassResult(pass.name, emptyList(), registeredRuleIds = pass.registeredRuleIds,
                acceptedMatches = accepted, refusals = refusals.map {
                    it.copy(file = reportPath(root, it.file), reason = reportText(it.reason))
                })
            if (refusals.isNotEmpty() || hasPriorRefusal(root)) {
                markRefusal(root)
                return@synchronized result
            }
            val edits = changes.map {
                it.copy(file = reportPath(root, it.file), description = reportText(it.description),
                    before = reportText(it.before), after = reportText(it.after))
            }
            val decisions = notes.map { it.copy(text = reportText(it.text)) }
            if (!write) {
                return@synchronized result.copy(changes = edits, notes = decisions)
            }
            val pending = stagedChanges.getOrPut(root) { mutableListOf() }
            pending.addAll(edits)
            val pendingNotes = stagedNotes.getOrPut(root) { mutableListOf() }
            pendingNotes.addAll(decisions)
            if (deferFlushToFinalPass && !isFinalPass) return@synchronized result
            val warnings = flushStagedToDisk(root)
            result.copy(changes = pending, notes = pendingNotes + warnings,
                registeredRuleIds = pass.registeredRuleIds + pending.map { it.ruleId })
        } finally {
            if (isFinalPass) clearStaged(root)
        }
    }

    private fun reportPath(root: Path, file: Path): Path {
        val target = root.resolve(file).normalize()
        return if (target == root || !target.startsWith(root)) Path.of(".") else root.relativize(target)
    }

    // Source excerpts, metadata and diagnostics are untrusted. Withhold the
    // whole excerpt when it may contain a host location or credential.
    private val privateText = Regex(
        """(?i)file:|[\\]|(?:^|[^\p{L}\d_./-])/(?=\S)|[a-z]:/|password|secret|token\s*[:=]|api[_-]?key|credential"""
    )
    private fun reportText(text: String): String =
        if (privateText.containsMatchIn(text)) "[private detail omitted]" else text.take(320)

    fun flushStagedToDisk(project: Path, beforePublish: (Path) -> Unit = {}): List<ReportNote> {
        val root = project.toAbsolutePath().normalize()
        return synchronized(stagedWrites) {
            val retained = if (cachedSourceProperties.containsKey(root)) metadataInputs(root).toMutableMap() else null
            val warnings = publishProject(root, originals[root].orEmpty(), stagedWrites[root].orEmpty(),
                stagedDeletes[root].orEmpty(), beforePublish, onVerified = { installed ->
                    // A build publishes new Gradle properties while the resource
                    // pass still needs the source properties for TOML interpolation.
                    retained?.replaceAll { path, original ->
                        installed[path]?.let { original.withInstalledContent(it) } ?: original
                    }
                })
            discardEdits(root)
            if (retained != null) originals[root] = retained
            warnings
        }
    }

    fun cachedProperties(project: Path): Map<String, String>? =
        cachedSourceProperties[project.toAbsolutePath().normalize()]

    fun cachedModsToml(project: Path): NeoForgeToFabricProjectLayout.ParsedNeoForgeModsToml? =
        cachedSourceModsToml[project.toAbsolutePath().normalize()]

    fun markMigratedProject(project: Path) {
        migratedProjects.add(project.toAbsolutePath().normalize())
    }

    fun isMigratedProject(project: Path): Boolean =
        project.toAbsolutePath().normalize() in migratedProjects

    fun addMainEntrypoint(project: Path, fqn: String) {
        mainEntrypoints.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(fqn)
    }

    fun mainEntrypoints(project: Path): Set<String> =
        mainEntrypoints[project.toAbsolutePath().normalize()].orEmpty()

    fun addClientEntrypoint(project: Path, fqn: String) {
        clientEntrypoints.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(fqn)
    }

    fun clientEntrypoints(project: Path): Set<String> =
        clientEntrypoints[project.toAbsolutePath().normalize()].orEmpty()

    fun addServerEntrypoint(project: Path, fqn: String) {
        serverEntrypoints.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(fqn)
    }

    fun serverEntrypoints(project: Path): Set<String> =
        serverEntrypoints[project.toAbsolutePath().normalize()].orEmpty()

    fun addGameTestEntrypoint(project: Path, fqn: String) {
        gametestEntrypoints.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(fqn)
    }

    fun gameTestEntrypoints(project: Path): Set<String> =
        gametestEntrypoints[project.toAbsolutePath().normalize()].orEmpty()

    fun setAccessWidener(project: Path, fileName: String) {
        accessWidenerFiles[project.toAbsolutePath().normalize()] = fileName
    }

    fun accessWidener(project: Path): String? =
        accessWidenerFiles[project.toAbsolutePath().normalize()]

    fun addAutoAccessWidenerEntry(project: Path, entry: String) {
        autoAccessWidenerEntries.computeIfAbsent(project.toAbsolutePath().normalize()) { java.util.Collections.synchronizedSet(linkedSetOf()) }.add(entry)
    }

    fun autoAccessWidenerEntries(project: Path): Set<String> =
        autoAccessWidenerEntries[project.toAbsolutePath().normalize()]?.toSet().orEmpty()
}

internal object Java21Parser {
    private val localParser = ThreadLocal.withInitial {
        com.github.javaparser.JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )
    }

    fun parseStatement(code: String): com.github.javaparser.ast.stmt.Statement =
        localParser.get().parseStatement(code).result
            .orElseThrow { IllegalArgumentException("Failed to parse Java 21 statement: $code") }

    fun parseExpression(code: String): com.github.javaparser.ast.expr.Expression =
        localParser.get().parseExpression<com.github.javaparser.ast.expr.Expression>(code).result
            .orElseThrow { IllegalArgumentException("Failed to parse Java 21 expression: $code") }

    fun parseClassOrInterfaceType(code: String): com.github.javaparser.ast.type.ClassOrInterfaceType =
        localParser.get().parseClassOrInterfaceType(code).result
            .orElseThrow { IllegalArgumentException("Failed to parse Java 21 type: $code") }

    fun parseAnnotation(code: String): com.github.javaparser.ast.expr.AnnotationExpr =
        localParser.get().parseAnnotation(code).result
            .orElseThrow { IllegalArgumentException("Failed to parse Java 21 annotation: $code") }
}
