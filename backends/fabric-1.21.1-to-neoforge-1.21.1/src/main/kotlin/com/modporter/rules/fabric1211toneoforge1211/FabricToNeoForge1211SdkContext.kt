package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.registry.SdkPair
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Paired SDK context for Fabric 1.21.1 (Yarn or Official) -> NeoForge 1.21.1 (Mojang).
 * Joins pinned Intermediary v2, Yarn v2, and official Mojang 1.21.1 ProGuard mappings
 * into exact class, method, and field translation tables (zero blind regex guessing).
 */
internal class FabricToNeoForge1211SdkContext(val sdkPair: SdkPair? = null) {

    data class MemberKey(val ownerObfOrMoj: String, val name: String, val descriptor: String? = null)

    data class MappingTables(
        val yarnToMojangClass: Map<String, String>,
        /** (yarnOwnerFqn, yarnMethodName, descWithoutReturnOrFull) -> mojangMethodName */
        val yarnToMojangMethods: Map<String, Map<String, Set<String>>>,
        /** (yarnOwnerFqn, yarnFieldName) -> mojangFieldName */
        val yarnToMojangFields: Map<String, Map<String, Set<String>>>,
        /** Detailed method mapping keyed by (yarnOwnerFqn, yarnName, yarnDesc) -> mojangName */
        val yarnMethodByDesc: Map<Triple<String, String, String>, String>,
        /** Detailed field mapping keyed by (yarnOwnerFqn, yarnName) -> mojangName (only when unique) */
        val yarnFieldUnique: Map<Pair<String, String>, String>,
        val mojangClassToSuper: Map<String, String>,
        val loaded: Boolean,
    ) {
        fun resolveClass(yarnFqn: String): String? = yarnToMojangClass[yarnFqn]

        fun resolveMethod(yarnOwnerFqn: String, yarnName: String, desc: String? = null): String? {
            if (desc != null) {
                yarnMethodByDesc[Triple(yarnOwnerFqn, yarnName, desc)]?.let { return it }
            }
            val names = yarnToMojangMethods[yarnOwnerFqn]?.get(yarnName) ?: return null
            return if (names.size == 1) names.single() else null
        }

        fun resolveField(yarnOwnerFqn: String, yarnName: String): String? =
            yarnFieldUnique[yarnOwnerFqn to yarnName]

        companion object {
            val EMPTY = MappingTables(
                yarnToMojangClass = emptyMap(),
                yarnToMojangMethods = emptyMap(),
                yarnToMojangFields = emptyMap(),
                yarnMethodByDesc = emptyMap(),
                yarnFieldUnique = emptyMap(),
                mojangClassToSuper = emptyMap(),
                loaded = false,
            )
        }
    }

    val mappings: MappingTables by lazy { loadMappings() }

    private fun findMappingFile(prefix: String, extension: String): Path? {
        val pair = sdkPair ?: return null
        val candidates = (pair.sourceClasspath + listOf(pair.source)).flatMap { path ->
            listOfNotNull(path, path.parent)
        }.distinct()
        for (c in candidates) {
            if (c.isRegularFile() && c.fileName.toString().startsWith(prefix) && c.fileName.toString().endsWith(extension)) {
                return c
            }
            if (c.isDirectory()) {
                Files.list(c).use { stream ->
                    val hit = stream.filter {
                        it.isRegularFile() && it.fileName.toString().startsWith(prefix) && it.fileName.toString().endsWith(extension)
                    }.findFirst().orElse(null)
                    if (hit != null) return hit
                }
            }
        }
        return null
    }

    private fun loadMappings(): MappingTables {
        val interJar = findMappingFile("intermediary-1.21.1", ".jar") ?: return MappingTables.EMPTY
        val yarnJar = findMappingFile("yarn-1.21.1", ".jar") ?: return MappingTables.EMPTY
        val mojangTxt = findMappingFile("mojang-client-mappings-1.21.1", ".txt") ?: return MappingTables.EMPTY
        return parseMappingJoin(interJar, yarnJar, mojangTxt.readText(UTF_8))
    }

    fun createSourceSolver(info: FabricToNeoForge1211ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: FabricToNeoForge1211ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(info: FabricToNeoForge1211ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        for (dir in info.javaRoots) {
            if (dir.isDirectory()) solver.add(JavaParserTypeSolver(dir, cfg))
        }
        for (jar in jars) {
            addJarAndNestedJij(solver, jar)
        }
        return solver
    }

    private fun addJarAndNestedJij(solver: CombinedTypeSolver, jar: Path) {
        if (!jar.isRegularFile()) return
        runCatching {
            Files.newInputStream(jar).use { solver.add(JarTypeSolver(it)) }
        }
        runCatching {
            JarFile(jar.toFile()).use { jf ->
                val entries = jf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.name.startsWith("META-INF/jars/") && entry.name.endsWith(".jar")) {
                        val bytes = jf.getInputStream(entry).use { it.readBytes() }
                        runCatching {
                            ByteArrayInputStream(bytes).use { solver.add(JarTypeSolver(it)) }
                        }
                    }
                }
            }
        }
    }

    companion object {
        private data class ObfMemberKey(val obfOwner: String, val obfName: String, val obfDesc: String)

        private fun typeToDesc(typeName: String, mojToObf: Map<String, String>): String {
            val trimmed = typeName.trim()
            if (trimmed.endsWith("[]")) {
                return "[" + typeToDesc(trimmed.removeSuffix("[]"), mojToObf)
            }
            return when (trimmed) {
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
                    val slash = trimmed.replace('.', '/')
                    val obf = mojToObf[slash] ?: slash
                    "L$obf;"
                }
            }
        }

        private fun remapDesc(desc: String, fromToTo: Map<String, String>): String {
            val sb = StringBuilder(desc.length)
            var i = 0
            while (i < desc.length) {
                val ch = desc[i]
                if (ch == 'L') {
                    val semi = desc.indexOf(';', i + 1)
                    if (semi < 0) {
                        sb.append(desc.substring(i))
                        break
                    }
                    val cls = desc.substring(i + 1, semi)
                    sb.append('L').append(fromToTo[cls] ?: cls).append(';')
                    i = semi + 1
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString()
        }

        /**
         * Joins Intermediary Tiny v2 + Yarn Tiny v2 + Official Mojang ProGuard mappings.
         * Class names are joined via Intermediary -> Obf -> Mojang.
         * Method/field names are joined via (ObfOwner, ObfName, ObfDesc) -> MojangName.
         */
        fun parseMappingJoin(interJar: Path, yarnJar: Path, mojangProguardText: String): MappingTables {
            val interTiny = JarFile(interJar.toFile()).use { jf ->
                jf.getInputStream(jf.getJarEntry("mappings/mappings.tiny")).bufferedReader(UTF_8).use { it.readText() }
            }
            val yarnTiny = JarFile(yarnJar.toFile()).use { jf ->
                jf.getInputStream(jf.getJarEntry("mappings/mappings.tiny")).bufferedReader(UTF_8).use { it.readText() }
            }
            return parseMappingJoinFromText(interTiny, yarnTiny, mojangProguardText)
        }

        fun parseMappingJoinFromText(interTiny: String, yarnTiny: String, mojangProguardText: String): MappingTables {
            // 1. Parse Mojang ProGuard mappings: mojClass -> obfClass, obfClass -> mojClass
            val mojToObfClass = HashMap<String, String>(16384)
            val obfToMojClass = HashMap<String, String>(16384)
            for (line in mojangProguardText.lineSequence()) {
                if (line.isEmpty() || line.startsWith("#") || line[0].isWhitespace()) continue
                val arrow = line.indexOf(" -> ")
                if (arrow <= 0) continue
                val moj = line.substring(0, arrow).replace('.', '/')
                val obf = line.substring(arrow + 4).trimEnd(':').replace('.', '/')
                mojToObfClass[moj] = obf
                obfToMojClass[obf] = moj
            }

            // 2. Parse Mojang members keyed by (obfOwner, obfName, obfDesc) for methods and (obfOwner, obfName) for fields
            val obfMethodToMoj = HashMap<ObfMemberKey, String>(65536)
            val obfFieldToMoj = HashMap<Pair<String, String>, String>(65536)
            var currentObfClass: String? = null
            for (line in mojangProguardText.lineSequence()) {
                if (line.isEmpty() || line.startsWith("#")) continue
                if (!line[0].isWhitespace()) {
                    val arrow = line.indexOf(" -> ")
                    currentObfClass = if (arrow > 0) line.substring(arrow + 4).trimEnd(':').replace('.', '/') else null
                    continue
                }
                val owner = currentObfClass ?: continue
                val trimmed = line.trim()
                val arrow = trimmed.indexOf(" -> ")
                if (arrow <= 0) continue
                val left = trimmed.substring(0, arrow).trim()
                val obfMember = trimmed.substring(arrow + 4).trim()
                val parenOpen = left.indexOf('(')
                if (parenOpen >= 0) {
                    // Method: [start:end:]returnType methodName(arg1,arg2) -> obfName
                    val parenClose = left.indexOf(')', parenOpen)
                    if (parenClose < 0) continue
                    var sigPart = left.substring(0, parenOpen)
                    val lastColon = sigPart.lastIndexOf(':')
                    if (lastColon >= 0) sigPart = sigPart.substring(lastColon + 1)
                    val sp = sigPart.lastIndexOf(' ')
                    if (sp <= 0) continue
                    val retType = sigPart.substring(0, sp)
                    val mojName = sigPart.substring(sp + 1)
                    val argsStr = left.substring(parenOpen + 1, parenClose).trim()
                    val argDesc = if (argsStr.isEmpty()) "" else argsStr.split(',').joinToString("") { typeToDesc(it, mojToObfClass) }
                    val obfDesc = "($argDesc)${typeToDesc(retType, mojToObfClass)}"
                    obfMethodToMoj[ObfMemberKey(owner, obfMember, obfDesc)] = mojName
                } else {
                    // Field: fieldType fieldName -> obfName
                    val sp = left.lastIndexOf(' ')
                    if (sp <= 0) continue
                    val mojName = left.substring(sp + 1)
                    obfFieldToMoj[owner to obfMember] = mojName
                }
            }

            // 3. Parse Intermediary Tiny v2 (official -> intermediary)
            val interToObfClass = HashMap<String, String>(16384)
            val interMethodToObf = HashMap<Pair<String, String>, Pair<String, String>>(65536) // (interOwner, interName+desc) -> (obfName, obfDesc)
            val interMethodByNameDesc = HashMap<Triple<String, String, String>, Pair<String, String>>(65536)
            val interFieldToObf = HashMap<Pair<String, String>, String>(65536) // (interOwner, interName) -> obfName
            var curInterClass: String? = null
            for (line in interTiny.lineSequence()) {
                if (line.startsWith("c\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 3) {
                        interToObfClass[parts[2]] = parts[1]
                        curInterClass = parts[2]
                    }
                } else if (curInterClass != null && line.startsWith("\tm\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 5) {
                        val obfDesc = parts[2]
                        val obfName = parts[3]
                        val interName = parts[4]
                        interMethodByNameDesc[Triple(curInterClass, interName, obfDesc)] = obfName to obfDesc
                        interMethodToObf[curInterClass to interName] = obfName to obfDesc
                    }
                } else if (curInterClass != null && line.startsWith("\tf\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 5) {
                        interFieldToObf[curInterClass to parts[4]] = parts[3]
                    }
                }
            }

            // 4. Parse Yarn Tiny v2 (intermediary -> named)
            val obfToInterClass = HashMap<String, String>(interToObfClass.size)
            for ((inter, obf) in interToObfClass) obfToInterClass[obf] = inter

            val yarnToMojClass = HashMap<String, String>(16384)
            val yarnToMojMethods = HashMap<String, MutableMap<String, MutableSet<String>>>(8192)
            val yarnToMojFields = HashMap<String, MutableMap<String, MutableSet<String>>>(8192)
            val yarnMethodByDesc = HashMap<Triple<String, String, String>, String>(65536)
            val yarnFieldUnique = HashMap<Pair<String, String>, String>(65536)
            val interToYarnClass = HashMap<String, String>(16384)

            // First pass on Yarn classes so descriptor remapping works cleanly
            for (line in yarnTiny.lineSequence()) {
                if (line.startsWith("c\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 3) {
                        val inter = parts[1]
                        val yarn = parts[2]
                        interToYarnClass[inter] = yarn
                        val obf = interToObfClass[inter] ?: continue
                        val moj = obfToMojClass[obf] ?: continue
                        yarnToMojClass[yarn.replace('/', '.')] = moj.replace('/', '.')
                    }
                }
            }

            val yarnToObfClass = HashMap<String, String>(interToYarnClass.size)
            for ((inter, yarn) in interToYarnClass) {
                val obf = interToObfClass[inter] ?: continue
                yarnToObfClass[yarn] = obf
            }

            // Build (interOwner, interName, obfDesc) lookup
            var curInter: String? = null
            var curYarnFqn: String? = null
            var curObfOwner: String? = null
            val interMethodByInterDesc = HashMap<Triple<String, String, String>, Pair<String, String>>(65536)
            for ((k, v) in interMethodByNameDesc) {
                val interDesc = remapDesc(k.third, obfToInterClass)
                interMethodByInterDesc[Triple(k.first, k.second, interDesc)] = v
            }

            for (line in yarnTiny.lineSequence()) {
                if (line.startsWith("c\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 3) {
                        curInter = parts[1]
                        curYarnFqn = parts[2].replace('/', '.')
                        curObfOwner = interToObfClass[curInter]
                    } else {
                        curInter = null; curYarnFqn = null; curObfOwner = null
                    }
                } else if (curInter != null && curYarnFqn != null && curObfOwner != null && line.startsWith("\tm\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 5) {
                        val interDesc = parts[2]
                        val interName = parts[3]
                        val yarnName = parts[4]
                        val obfPair = interMethodByInterDesc[Triple(curInter, interName, interDesc)] ?: continue
                        val mojName = obfMethodToMoj[ObfMemberKey(curObfOwner, obfPair.first, obfPair.second)] ?: continue
                        val yarnDesc = remapDesc(interDesc, interToYarnClass)
                        yarnMethodByDesc[Triple(curYarnFqn, yarnName, yarnDesc)] = mojName
                        yarnToMojMethods
                            .getOrPut(curYarnFqn) { mutableMapOf() }
                            .getOrPut(yarnName) { mutableSetOf() }
                            .add(mojName)
                    }
                } else if (curInter != null && curYarnFqn != null && curObfOwner != null && line.startsWith("\tf\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 5) {
                        val interName = parts[3]
                        val yarnName = parts[4]
                        val obfField = interFieldToObf[curInter to interName] ?: continue
                        val mojName = obfFieldToMoj[curObfOwner to obfField] ?: continue
                        val bucket = yarnToMojFields
                            .getOrPut(curYarnFqn) { mutableMapOf() }
                            .getOrPut(yarnName) { mutableSetOf() }
                        bucket.add(mojName)
                    }
                }
            }

            for ((owner, byName) in yarnToMojFields) {
                for ((yarnName, mojNames) in byName) {
                    if (mojNames.size == 1) {
                        yarnFieldUnique[owner to yarnName] = mojNames.single()
                    }
                }
            }

            return MappingTables(
                yarnToMojangClass = yarnToMojClass,
                yarnToMojangMethods = yarnToMojMethods,
                yarnToMojangFields = yarnToMojFields,
                yarnMethodByDesc = yarnMethodByDesc,
                yarnFieldUnique = yarnFieldUnique,
                mojangClassToSuper = emptyMap(),
                loaded = yarnToMojClass.isNotEmpty(),
            )
        }
    }
}
