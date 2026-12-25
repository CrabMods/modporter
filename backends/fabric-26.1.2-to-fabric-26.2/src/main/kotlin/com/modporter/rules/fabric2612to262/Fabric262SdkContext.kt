package com.modporter.rules.fabric2612to262

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.registry.SdkPair
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Shared paired SDK context for an unobfuscated Fabric 26.1.2 -> 26.2 run.
 * Indexes nested Fabric API JiJ JARs (`META-INF/jars`) into JavaParser SymbolSolvers
 * and reads exact declared member tables (including private/package-private members
 * needed for Mixin target verification) directly from target JAR bytecode.
 */
internal class Fabric262SdkContext(
    val sdkPair: SdkPair? = null,
    private val sourceJarOverride: Path? = null,
    private val targetJarOverride: Path? = null,
) {
    data class ModInfo(val id: String, val version: String, val jar: Path)
    data class ClassMembers(
        val fields: Set<String>,
        val methods: Set<String>,
        val methodDescriptors: Map<String, List<String>> = emptyMap(),
    )
    data class ParsedMethodDescriptor(
        val raw: String,
        val paramTypes: List<String>,
        val rawParamJvmTypes: List<String>,
        val returnType: String,
    )

    private val sourceMemberCache = mutableMapOf<String, ClassMembers?>()
    private val targetMemberCache = mutableMapOf<String, ClassMembers?>()

    val targetModsById: Map<String, ModInfo> by lazy {
        val pair = sdkPair ?: return@lazy emptyMap()
        val map = linkedMapOf<String, ModInfo>()
        for (jar in pair.targetClasspath) {
            val info = readFabricModInfo(jar) ?: continue
            map.putIfAbsent(info.id, info)
        }
        map
    }

    val sourceModsById: Map<String, ModInfo> by lazy {
        val pair = sdkPair ?: return@lazy emptyMap()
        val map = linkedMapOf<String, ModInfo>()
        for (jar in pair.sourceClasspath) {
            val info = readFabricModInfo(jar) ?: continue
            map.putIfAbsent(info.id, info)
        }
        map
    }

    fun createSourceSolver(info: Fabric262ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric262ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    /**
     * Returns ALL declared field/method names and exact JVM method descriptors
     * for [fqnOrInternal] from the source 26.1.2 SDK JAR, or `null` if unavailable.
     */
    fun declaredMembersInSource(fqnOrInternal: String): ClassMembers? {
        val sourceJar = sourceJarOverride ?: sdkPair?.source ?: return null
        val sourceCp = sdkPair?.sourceClasspath.orEmpty()
        val internal = fqnOrInternal.replace('.', '/')
        return sourceMemberCache.getOrPut(internal) {
            val entryName = "$internal.class"
            val bytes = readClassEntry(sourceJar, entryName)
                ?: sourceCp.firstNotNullOfOrNull { readClassEntry(it, entryName, includeJij = true) }
                ?: return@getOrPut null
            parseClassMembers(bytes)
        }
    }

    /**
     * Returns ALL declared field and method names (including private/package-private)
     * and exact JVM method descriptors for [fqnOrInternal] from the target 26.2 SDK JAR,
     * or `null` if no SDK pair is attached or the class does not exist in target SDK.
     */
    fun declaredMembersInTarget(fqnOrInternal: String): ClassMembers? {
        val targetJar = targetJarOverride ?: sdkPair?.target ?: return null
        val targetCp = sdkPair?.targetClasspath.orEmpty()
        val internal = fqnOrInternal.replace('.', '/')
        return targetMemberCache.getOrPut(internal) {
            val entryName = "$internal.class"
            val bytes = readClassEntry(targetJar, entryName)
                ?: targetCp.firstNotNullOfOrNull { readClassEntry(it, entryName, includeJij = true) }
                ?: return@getOrPut null
            parseClassMembers(bytes)
        }
    }

    private fun readClassEntry(jar: Path, entryName: String, includeJij: Boolean = false): ByteArray? {
        if (!jar.isRegularFile()) return null
        return runCatching {
            JarFile(jar.toFile()).use { jf ->
                val direct = jf.getJarEntry(entryName)
                if (direct != null) {
                    return@use jf.getInputStream(direct).use { it.readBytes() }
                }
                if (includeJij) {
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (!e.isDirectory && e.name.startsWith("META-INF/jars/") && e.name.endsWith(".jar")) {
                            val nestedBytes = jf.getInputStream(e).use { it.readBytes() }
                            val hit = readZipEntry(nestedBytes, entryName)
                            if (hit != null) return@use hit
                        }
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun readZipEntry(zipBytes: ByteArray, entryName: String): ByteArray? {
        java.util.zip.ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var ze = zis.nextEntry
            while (ze != null) {
                if (ze.name == entryName) return zis.readBytes()
                ze = zis.nextEntry
            }
        }
        return null
    }

    private fun parseClassMembers(bytes: ByteArray): ClassMembers? {
        return runCatching {
            val dis = DataInputStream(ByteArrayInputStream(bytes))
            if (dis.readInt() != 0xCAFEBABE.toInt()) return null
            dis.readUnsignedShort() // minor
            dis.readUnsignedShort() // major
            val cpCount = dis.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(cpCount)
            var i = 1
            while (i < cpCount) {
                when (dis.readUnsignedByte()) {
                    1 -> utf8[i] = dis.readUTF()
                    3, 4 -> dis.skipBytes(4)
                    5, 6 -> {
                        dis.skipBytes(8)
                        i++
                    }
                    7, 8, 16, 19, 20 -> dis.skipBytes(2)
                    9, 10, 11, 12, 17, 18 -> dis.skipBytes(4)
                    15 -> dis.skipBytes(3)
                    else -> return null
                }
                i++
            }
            dis.skipBytes(6) // access, this, super
            val ifaceCount = dis.readUnsignedShort()
            dis.skipBytes(ifaceCount * 2)

            fun skipAttrs() {
                val attrCount = dis.readUnsignedShort()
                repeat(attrCount) {
                    dis.skipBytes(2)
                    val len = dis.readInt()
                    dis.skipBytes(len)
                }
            }

            val fields = linkedSetOf<String>()
            val fieldCount = dis.readUnsignedShort()
            repeat(fieldCount) {
                dis.skipBytes(2) // access
                val nameIdx = dis.readUnsignedShort()
                dis.skipBytes(2) // desc
                skipAttrs()
                utf8.getOrNull(nameIdx)?.let { fields.add(it) }
            }

            val methods = linkedSetOf<String>()
            val methodDescriptors = linkedMapOf<String, MutableList<String>>()
            val methodCount = dis.readUnsignedShort()
            repeat(methodCount) {
                dis.skipBytes(2) // access
                val nameIdx = dis.readUnsignedShort()
                val descIdx = dis.readUnsignedShort()
                skipAttrs()
                val mName = utf8.getOrNull(nameIdx)
                val mDesc = utf8.getOrNull(descIdx)
                if (mName != null) {
                    methods.add(mName)
                    if (mDesc != null) {
                        methodDescriptors.getOrPut(mName) { mutableListOf() }.add(mDesc)
                    }
                }
            }
            ClassMembers(fields = fields, methods = methods, methodDescriptors = methodDescriptors)
        }.getOrNull()
    }

    companion object {
        fun parseMethodDescriptor(desc: String): ParsedMethodDescriptor? {
            if (!desc.startsWith("(")) return null
            val close = desc.indexOf(')')
            if (close < 1) return null
            val params = mutableListOf<String>()
            val rawJvmParams = mutableListOf<String>()
            var idx = 1
            while (idx < close) {
                val parsed = readDescriptorType(desc, idx) ?: return null
                params.add(parsed.first.replace('$', '.'))
                rawJvmParams.add(parsed.first)
                idx = parsed.second
            }
            val ret = readDescriptorType(desc, close + 1) ?: return null
            return ParsedMethodDescriptor(
                raw = desc,
                paramTypes = params,
                rawParamJvmTypes = rawJvmParams,
                returnType = ret.first.replace('$', '.'),
            )
        }

        private fun readDescriptorType(desc: String, start: Int): Pair<String, Int>? {
            if (start >= desc.length) return null
            var dims = 0
            var i = start
            while (i < desc.length && desc[i] == '[') {
                dims++
                i++
            }
            if (i >= desc.length) return null
            val base: String
            val next: Int
            when (desc[i]) {
                'B' -> { base = "byte"; next = i + 1 }
                'C' -> { base = "char"; next = i + 1 }
                'D' -> { base = "double"; next = i + 1 }
                'F' -> { base = "float"; next = i + 1 }
                'I' -> { base = "int"; next = i + 1 }
                'J' -> { base = "long"; next = i + 1 }
                'S' -> { base = "short"; next = i + 1 }
                'Z' -> { base = "boolean"; next = i + 1 }
                'V' -> { base = "void"; next = i + 1 }
                'L' -> {
                    val semi = desc.indexOf(';', i + 1)
                    if (semi < 0) return null
                    base = desc.substring(i + 1, semi).replace('/', '.')
                    next = semi + 1
                }
                else -> return null
            }
            val suffix = "[]".repeat(dims)
            return (base + suffix) to next
        }
    }

    private fun buildSolver(info: Fabric262ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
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
}
