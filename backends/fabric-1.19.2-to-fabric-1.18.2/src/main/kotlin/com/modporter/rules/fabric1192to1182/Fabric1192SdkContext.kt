package com.modporter.rules.fabric1192to1182

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportPaths
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.SdkPair
import javassist.ClassPool
import javassist.CtClass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.jar.JarFile
import java.util.zip.ZipInputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Shared paired SDK context for a single Fabric 1.19.2 -> Fabric 1.18.2 `--sdk-lock` run.
 * Uses Javassist bytecode indices (with Tiny v2 intermediary->named remapping), JavaParser
 * symbol solvers, in-memory nested JiJ scanning while skipping obfuscated Mojang classes,
 * and atomic cross-pass staged writes.
 */
internal class Fabric1192SdkContext(
    val sdkPair: SdkPair? = null,
    private val sourceIndexOverride: BytecodeIndex? = null,
    private val targetIndexOverride: BytecodeIndex? = null,
    private val targetModsOverride: Map<String, ModInfo>? = null,
    val deferFlush: Boolean = true,
    private val sourceModsOverride: Map<String, ModInfo>? = null,
    private val beforeMove: (Path, Boolean) -> Unit = { _, _ -> },
    private val afterMove: (Path) -> Unit = {},
) {
    data class ModInfo(val id: String, val version: String, val jar: Path)

    private lateinit var projectFiles: Fabric1192ProjectFiles
    private val pending = linkedMapOf<Path, String>()
    val stagedWrites: Map<Path, String> get() = pending

    fun bindProject(root: Path) {
        if (pending.isEmpty()) projectFiles = Fabric1192ProjectFiles(root)
        else projectFiles.checked(root)
    }

    fun guarded(root: Path, pass: String, rules: Set<String>, rule: String, run: () -> PassResult): PassResult {
        return try {
            bindProject(root)
            val result = run()
            result.copy(refusals = result.refusals.map { it.copy(reason = ReportPaths.text(it.reason)) })
        } catch (error: InvalidProjectInput) {
            recordRefusal()
            PassResult(pass, emptyList(), registeredRuleIds = rules,
                refusals = listOf(RuleRefusal(rule, error.file, 1, error.message ?: "Invalid project input")))
        }
    }

    fun discardWrites() = pending.clear()
    var hasPriorRefusal: Boolean = false

    fun stageWrite(path: Path, content: String) {
        val owned = projectFiles.checked(path)
        if (!hasPriorRefusal) pending[owned] = content
    }

    fun readEffectiveText(path: Path): String {
        val norm = projectFiles.checked(path)
        return stagedWrites[norm] ?: norm.readText()
    }

    fun recordRefusal() {
        hasPriorRefusal = true
        discardWrites()
    }

    fun flushStagedWrites() {
        if (hasPriorRefusal) {
            discardWrites()
            return
        }
        try {
            projectFiles.publish(pending, beforeMove, afterMove)
        } catch (failure: Throwable) {
            recordRefusal()
            throw failure
        }
        discardWrites()
    }

    class BytecodeIndex(val jars: List<Path>) {
        private val pool = ClassPool(false).apply {
            appendSystemPath()
        }
        private val loadedClassNames = mutableSetOf<String>()
        private val intermediaryToNamed = hashMapOf<String, String>()
        private val blockAssetIds = hashSetOf<String>()
        private val itemAssetIds = hashSetOf<String>()
        private val vanillaTagPaths = hashSetOf<String>()
        private val vanillaIdsCache = hashMapOf<String, Set<String>>()

        init {
            for (jar in jars) {
                if (!jar.isRegularFile()) continue
                val skipClasses = jar.fileName.toString().startsWith("mojang-client-")
                indexJar(jar, skipClasses)
            }
        }

        private fun indexJar(jar: Path, skipClasses: Boolean) {
            runCatching {
                JarFile(jar.toFile()).use { jf ->
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val name = entry.name
                        if (name.startsWith("assets/minecraft/blockstates/") && name.endsWith(".json")) {
                            blockAssetIds.add(name.removePrefix("assets/minecraft/blockstates/").removeSuffix(".json"))
                        } else if (name.startsWith("assets/minecraft/models/item/") && name.endsWith(".json")) {
                            itemAssetIds.add(name.removePrefix("assets/minecraft/models/item/").removeSuffix(".json"))
                        } else if (name.startsWith("data/minecraft/tags/") && name.endsWith(".json")) {
                            vanillaTagPaths.add(name.removePrefix("data/minecraft/tags/").removeSuffix(".json"))
                        }
                        if (skipClasses) continue
                        if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                            val clsName = name.removeSuffix(".class").replace('/', '.')
                            if (clsName !in loadedClassNames) {
                                val bytes = jf.getInputStream(entry).use { it.readBytes() }
                                registerClassBytes(bytes)
                            }
                        } else if (name == "mappings/mappings.tiny") {
                            jf.getInputStream(entry).bufferedReader(UTF_8).useLines { lines ->
                                val it = lines.iterator()
                                if (it.hasNext()) {
                                    val header = it.next().split('\t')
                                    if (header.size >= 5 && header[0] == "tiny" && header[1] == "2") {
                                        val interCol = header.indexOf("intermediary")
                                        val namedCol = header.indexOf("named")
                                        if (interCol >= 3 && namedCol >= 3) {
                                            val srcIdx = 1 + (interCol - 3)
                                            val dstIdx = 1 + (namedCol - 3)
                                            while (it.hasNext()) {
                                                val line = it.next()
                                                if (!line.startsWith("c\t")) continue
                                                val parts = line.split('\t')
                                                if (parts.size > maxOf(srcIdx, dstIdx)) {
                                                    val inter = parts[srcIdx]
                                                    val named = parts[dstIdx]
                                                    if (inter.isNotEmpty() && named.isNotEmpty()) {
                                                        intermediaryToNamed[inter.replace('/', '.')] = named.replace('/', '.')
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                            val nestedBytes = jf.getInputStream(entry).use { it.readBytes() }
                            ZipInputStream(ByteArrayInputStream(nestedBytes)).use { zis ->
                                var sub = zis.nextEntry
                                while (sub != null) {
                                    if (!sub.isDirectory && sub.name.endsWith(".class") && !sub.name.startsWith("META-INF/")) {
                                        val clsName = sub.name.removeSuffix(".class").replace('/', '.')
                                        if (clsName !in loadedClassNames) {
                                            registerClassBytes(zis.readBytes())
                                        }
                                    }
                                    sub = zis.nextEntry
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun registerClassBytes(bytes: ByteArray) {
            runCatching {
                val ct = pool.makeClass(ByteArrayInputStream(bytes), false)
                loadedClassNames.add(ct.name)
            }
        }

        data class MethodSig(
            val owner: String,
            val name: String,
            val descriptor: String,
            val paramTypes: List<String>,
            val returnType: String,
            val isStatic: Boolean,
        )

        private val superCache = hashMapOf<String, Set<String>>()

        fun hasClass(fqn: String): Boolean =
            fqn in loadedClassNames || runCatching { pool.getOrNull(fqn) != null }.getOrDefault(false)

        fun getClass(fqn: String): CtClass? {
            val direct = runCatching { pool.getOrNull(fqn) }.getOrNull()
            if (direct != null) return direct
            val parts = fqn.split('.')
            for (splitIdx in parts.size - 1 downTo 1) {
                val cand = parts.take(splitIdx).joinToString(".") + "$" + parts.drop(splitIdx).joinToString("$")
                val found = runCatching { pool.getOrNull(cand) }.getOrNull()
                if (found != null) return found
            }
            return null
        }

        fun mapClassName(fqn: String): String = intermediaryToNamed[fqn] ?: fqn

        fun remapDescriptor(desc: String): String {
            var i = 0
            while (i < desc.length && desc[i] == '[') i++
            if (i < desc.length && desc[i] == 'L' && desc.endsWith(";")) {
                val prefix = desc.substring(0, i)
                val dot = desc.substring(i + 1, desc.length - 1).replace('/', '.')
                val mapped = intermediaryToNamed[dot]
                if (mapped != null) return "${prefix}L${mapped.replace('.', '/')};"
            }
            return desc
        }

        fun collectSuperTypes(fqn: String): Set<String> {
            superCache[fqn]?.let { return it }
            val visited = linkedSetOf<String>()
            val queue = ArrayDeque<String>()
            val start = getClass(fqn) ?: return emptySet()
            queue.addLast(start.name)
            while (queue.isNotEmpty()) {
                val curName = queue.removeFirst()
                if (!visited.add(curName)) continue
                val ct = runCatching { pool.getOrNull(curName) }.getOrNull() ?: continue
                runCatching { ct.classFile2.superclass }.getOrNull()?.let { sup ->
                    if (sup.isNotBlank() && sup != "java.lang.Object") {
                        val mapped = mapClassName(sup)
                        queue.addLast(if (runCatching { pool.getOrNull(mapped) != null }.getOrDefault(false)) mapped else sup)
                    }
                }
                runCatching { ct.classFile2.interfaces }.getOrNull()?.forEach { iface ->
                    if (iface.isNotBlank()) {
                        val mapped = mapClassName(iface)
                        queue.addLast(if (runCatching { pool.getOrNull(mapped) != null }.getOrDefault(false)) mapped else iface)
                    }
                }
            }
            superCache[fqn] = visited
            return visited
        }

        fun isSubtype(subFqn: String, superFqn: String): Boolean {
            if (subFqn == superFqn) return true
            val normalizedSuper = getClass(superFqn)?.name ?: superFqn
            return normalizedSuper in collectSuperTypes(subFqn)
        }

        fun findAllMethodSigs(ownerFqn: String, methodName: String): List<MethodSig> {
            val byParams = linkedMapOf<List<String>, MethodSig>()
            for (owner in collectSuperTypes(ownerFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                for (m in ct.declaredMethods) {
                    if (m.name != methodName) continue
                    val access = runCatching { m.methodInfo2.accessFlags }.getOrDefault(0)
                    if ((access and 0x1040) != 0) continue
                    val parsed = parseMethodDescriptor(m.signature) ?: continue
                    val remappedParams = parsed.first.map(::remapDescriptor)
                    byParams.putIfAbsent(
                        remappedParams,
                        MethodSig(
                            owner = owner,
                            name = m.name,
                            descriptor = m.signature,
                            paramTypes = remappedParams,
                            returnType = remapDescriptor(parsed.second),
                            isStatic = javassist.Modifier.isStatic(m.modifiers),
                        )
                    )
                }
            }
            return byParams.values.toList()
        }

        fun findMethodsByArity(ownerFqn: String, methodName: String, arity: Int): List<MethodSig> =
            findAllMethodSigs(ownerFqn, methodName).filter { it.paramTypes.size == arity }

        fun findSingleAbstractMethod(interfaceFqn: String, arity: Int): MethodSig? {
            val concreteKeys = mutableSetOf<Pair<String, List<String>>>()
            val abstractByKey = linkedMapOf<Pair<String, List<String>>, MethodSig>()
            for (owner in collectSuperTypes(interfaceFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                for (m in ct.declaredMethods) {
                    val mods = m.modifiers
                    if (javassist.Modifier.isStatic(mods)) continue
                    val access = runCatching { m.methodInfo2.accessFlags }.getOrDefault(0)
                    if ((access and 0x1040) != 0) continue
                    if ((m.name == "equals" && m.signature == "(Ljava/lang/Object;)Z") ||
                        (m.name == "hashCode" && m.signature == "()I") ||
                        (m.name == "toString" && m.signature == "()Ljava/lang/String;")
                    ) continue
                    val parsed = parseMethodDescriptor(m.signature) ?: continue
                    val remappedParams = parsed.first.map(::remapDescriptor)
                    val key = m.name to remappedParams
                    if (javassist.Modifier.isAbstract(mods)) {
                        if (key !in concreteKeys) {
                            abstractByKey.putIfAbsent(
                                key,
                                MethodSig(owner, m.name, m.signature, remappedParams, remapDescriptor(parsed.second), false)
                            )
                        }
                    } else {
                        concreteKeys.add(key)
                        abstractByKey.remove(key)
                    }
                }
            }
            if (abstractByKey.size != 1) return null
            val sam = abstractByKey.values.single()
            return if (sam.paramTypes.size == arity) sam else null
        }

        fun findConstructorsByArity(ownerFqn: String, arity: Int): List<MethodSig> {
            val ct = getClass(ownerFqn) ?: return emptyList()
            val out = mutableListOf<MethodSig>()
            for (c in ct.declaredConstructors) {
                val parsed = parseMethodDescriptor(c.signature) ?: continue
                if (parsed.first.size == arity) {
                    out.add(MethodSig(ct.name, "<init>", c.signature, parsed.first.map(::remapDescriptor), "V", false))
                }
            }
            return out
        }

        fun hasField(ownerFqn: String, fieldName: String): Boolean =
            findFieldDescriptor(ownerFqn, fieldName) != null

        fun isPrivateField(ownerFqn: String, fieldName: String): Boolean {
            for (owner in collectSuperTypes(ownerFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                val f = runCatching { ct.getDeclaredField(fieldName) }.getOrNull()
                if (f != null) return javassist.Modifier.isPrivate(f.modifiers)
            }
            return false
        }

        fun accessibleConstructor(owner: String, parameters: List<String>): Boolean {
            val descriptor = parameters.joinToString("", "(", ")V")
            return getClass(owner)?.declaredConstructors?.any {
                it.signature == descriptor && (javassist.Modifier.isProtected(it.modifiers) || javassist.Modifier.isPublic(it.modifiers))
            } == true
        }

        fun hasProtectedConstructor(ownerFqn: String, arity: Int): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            var foundProtected = false
            for (c in ct.declaredConstructors) {
                val parsed = parseMethodDescriptor(c.signature) ?: continue
                if (parsed.first.size != arity) continue
                if (javassist.Modifier.isPublic(c.modifiers)) return false
                if (javassist.Modifier.isProtected(c.modifiers)) foundProtected = true
            }
            return foundProtected
        }

        fun findMethodReturnTypeArg(ownerFqn: String, methodName: String, arity: Int): String? {
            for (owner in collectSuperTypes(ownerFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                for (m in ct.declaredMethods) {
                    if (m.name != methodName) continue
                    val parsed = parseMethodDescriptor(m.signature) ?: continue
                    if (parsed.first.size != arity) continue
                    val gsig = runCatching { m.genericSignature }.getOrNull() ?: continue
                    val closeIdx = gsig.indexOf(')')
                    if (closeIdx < 0) continue
                    val retSig = gsig.substring(closeIdx + 1)
                    val mArg = Regex("""<[+\-]?L([A-Za-z0-9_$/]+)(?:<[^>]*>)?;""").find(retSig) ?: continue
                    val raw = mArg.groupValues[1].replace('/', '.')
                    return mapClassName(raw).replace('$', '.')
                }
            }
            return null
        }

        fun findFieldTypeArg(ownerFqn: String, fieldName: String): String? {
            for (owner in collectSuperTypes(ownerFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                val f = runCatching { ct.getDeclaredField(fieldName) }.getOrNull() ?: continue
                val gsig = runCatching { f.genericSignature }.getOrNull() ?: continue
                val mArg = Regex("""<[+\-]?L([A-Za-z0-9_$/]+)(?:<[^>]*>)?;""").find(gsig) ?: continue
                val raw = mArg.groupValues[1].replace('/', '.')
                return mapClassName(raw)
            }
            return null
        }

        fun isPublicClass(fqn: String): Boolean {
            val ct = getClass(fqn) ?: return true
            return javassist.Modifier.isPublic(ct.modifiers)
        }

        fun findFieldDescriptor(ownerFqn: String, fieldName: String): String? {
            for (owner in collectSuperTypes(ownerFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                val f = runCatching { ct.getDeclaredField(fieldName) }.getOrNull()
                if (f != null) return remapDescriptor(f.signature)
            }
            return null
        }

        fun publicInstanceMethod(owner: String, name: String, descriptor: String): Boolean {
            val selected = findAllMethodSigs(owner, name).singleOrNull {
                !it.isStatic && it.descriptor == descriptor
            } ?: return false
            return getClass(selected.owner)?.declaredMethods?.any {
                it.name == name && it.signature == descriptor && javassist.Modifier.isPublic(it.modifiers)
            } == true
        }

        fun hasMethod(ownerFqn: String, methodName: String, descriptor: String? = null): Boolean {
            for (owner in collectSuperTypes(ownerFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                if (ct.declaredMethods.any { m -> m.name == methodName && (descriptor == null || m.signature == descriptor) }) {
                    return true
                }
            }
            return false
        }

        fun collectVanillaIds(holderFqn: String): Set<String> {
            vanillaIdsCache[holderFqn]?.let { return it }
            val ct = getClass(holderFqn) ?: return emptySet()
            val out = hashSetOf<String>()
            val idRx = Regex("""^[a-z0-9_]+$""")
            for (f in ct.declaredFields) {
                val lower = f.name.lowercase(Locale.ROOT)
                if (idRx.matches(lower)) out.add(lower)
            }
            val cp = ct.classFile2.constPool
            for (i in 1 until cp.size) {
                if (cp.getTag(i) == javassist.bytecode.ConstPool.CONST_String) {
                    val s = runCatching { cp.getStringInfo(i) }.getOrNull() ?: continue
                    if (idRx.matches(s)) out.add(s)
                }
            }
            vanillaIdsCache[holderFqn] = out
            return out
        }

        fun vanillaBlockIds(): Set<String> = collectVanillaIds("net.minecraft.block.Blocks") + blockAssetIds

        fun vanillaItemIds(): Set<String> =
            collectVanillaIds("net.minecraft.item.Items") + collectVanillaIds("net.minecraft.block.Blocks") + itemAssetIds + blockAssetIds

        fun vanillaEntityTypeIds(): Set<String> = collectVanillaIds("net.minecraft.entity.EntityType")

        fun vanillaBiomeIds(): Set<String> = collectVanillaIds("net.minecraft.world.biome.BiomeKeys")

        fun vanillaTags(): Set<String> = vanillaTagPaths

        fun parseMethodDescriptor(desc: String): Pair<List<String>, String>? {
            if (!desc.startsWith("(")) return null
            val close = desc.indexOf(')')
            if (close < 0) return null
            val params = mutableListOf<String>()
            var i = 1
            while (i < close) {
                val start = i
                while (i < close && desc[i] == '[') i++
                if (i >= close) return null
                if (desc[i] == 'L') {
                    val semi = desc.indexOf(';', i)
                    if (semi < 0 || semi > close) return null
                    i = semi + 1
                } else {
                    i++
                }
                params.add(desc.substring(start, i))
            }
            return params to desc.substring(close + 1)
        }
    }

    val sourceIndex: BytecodeIndex? by lazy {
        sourceIndexOverride?.let { return@lazy it }
        val pair = sdkPair ?: return@lazy null
        BytecodeIndex(listOf(pair.source) + pair.sourceClasspath)
    }

    val targetIndex: BytecodeIndex? by lazy {
        targetIndexOverride?.let { return@lazy it }
        val pair = sdkPair ?: return@lazy null
        BytecodeIndex(listOf(pair.target) + pair.targetClasspath)
    }

    internal fun bindings(jars: List<Path>): Map<String, ModInfo> =
        jars.flatMap(::readFabricModInfos).groupBy { it.id }.mapNotNull { (id, entries) ->
            // An alias inherits its provider version. Never choose the first of conflicting versions.
            entries.distinct().singleOrNull()?.let { id to it }
        }.toMap()

    val sourceModsById: Map<String, ModInfo> by lazy {
        sourceModsOverride ?: bindings(sdkPair?.sourceClasspath.orEmpty())
    }

    val targetModsById: Map<String, ModInfo> by lazy {
        targetModsOverride ?: bindings(sdkPair?.targetClasspath.orEmpty())
    }

    val targetYarnVersion: String? by lazy {
        val pair = sdkPair ?: return@lazy null
        findYarnVersion(pair.targetClasspath)
    }

    private fun parseModInfosFromJson(text: String, jar: Path): List<ModInfo> {
        val obj = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        fun field(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
        val id = field("id") ?: return emptyList()
        val version = field("version") ?: return emptyList()
        val out = mutableListOf(ModInfo(id, version, jar))
        val provides = obj["provides"] as? JsonArray
        if (provides != null) {
            for (el in provides) {
                val alias = (el as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (!alias.isNullOrBlank()) out.add(ModInfo(alias, version, jar))
            }
        }
        return out
    }

    private fun readFabricModInfos(jar: Path): List<ModInfo> {
        if (!jar.isRegularFile()) return emptyList()
        val out = mutableListOf<ModInfo>()
        runCatching {
            JarFile(jar.toFile()).use { jf ->
                jf.getJarEntry("fabric.mod.json")?.let { entry ->
                    val text = jf.getInputStream(entry).bufferedReader(UTF_8).use { it.readText() }
                    out.addAll(parseModInfosFromJson(text, jar))
                }
                val entries = jf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.name.startsWith("META-INF/jars/") && entry.name.endsWith(".jar")) {
                        val nestedBytes = jf.getInputStream(entry).use { it.readBytes() }
                        ZipInputStream(ByteArrayInputStream(nestedBytes)).use { zis ->
                            var sub = zis.nextEntry
                            while (sub != null) {
                                if (!sub.isDirectory && sub.name == "fabric.mod.json") {
                                    val nestedText = zis.readBytes().toString(UTF_8)
                                    out.addAll(parseModInfosFromJson(nestedText, jar))
                                }
                                sub = zis.nextEntry
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    private fun findYarnVersion(jars: List<Path>): String? {
        for (jar in jars) {
            val name = jar.fileName.toString()
            val m = Regex("""^yarn-(1\.18\.2\+build\.\d+)-v2\.jar$""").find(name)
            if (m != null) return m.groupValues[1]
        }
        return null
    }

    fun createSourceSolver(info: Fabric1192ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val jars = sdkPair?.let { listOf(it.source) + it.sourceClasspath } ?: sourceIndexOverride?.jars ?: return null
        return buildSolver(info, jars)
    }

    private fun buildSolver(info: Fabric1192ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        for (dir in info.javaRoots) {
            if (dir.isDirectory()) solver.add(JavaParserTypeSolver(dir, cfg))
        }
        fun addJar(jar: Path) {
            if (!jar.isRegularFile()) return
            if (jar.fileName.toString().startsWith("mojang-client-")) return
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
                            runCatching { ByteArrayInputStream(bytes).use { solver.add(JarTypeSolver(it)) } }
                        }
                    }
                }
            }
        }
        for (lib in jars) addJar(lib)
        return solver
    }
}
