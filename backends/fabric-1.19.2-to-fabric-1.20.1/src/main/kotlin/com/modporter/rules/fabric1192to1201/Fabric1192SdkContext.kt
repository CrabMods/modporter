package com.modporter.rules.fabric1192to1201

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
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
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Shared paired SDK context for a single Fabric 1.19.2 -> Fabric 1.20.1 `--sdk-lock` run.
 * Uses Javassist bytecode indices, JavaParser symbol solvers, and in-memory nested JiJ scanning.
 */
internal class Fabric1192SdkContext(
    val sdkPair: SdkPair? = null,
    val stageAcrossPasses: Boolean = false,
    val install: Fabric1192Install = Fabric1192Install(),
    val yarnPins: Fabric1192YarnPins = Fabric1192YarnPins(),
) {
    data class GeneratedJava(
        val relPath: String,
        val source: String,
        val description: String,
        val ruleId: String,
    )

    data class ModInfo(val id: String, val version: String, val jar: Path)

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
                            val bytes = jf.getInputStream(entry).use { it.readBytes() }
                            registerClassBytes(bytes)
                        } else if (name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                            val nestedBytes = jf.getInputStream(entry).use { it.readBytes() }
                            ZipInputStream(ByteArrayInputStream(nestedBytes)).use { zis ->
                                var sub = zis.nextEntry
                                while (sub != null) {
                                    if (!sub.isDirectory && sub.name.endsWith(".class") && !sub.name.startsWith("META-INF/")) {
                                        registerClassBytes(zis.readBytes())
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
                val clsName = javassist.bytecode.ClassFile(java.io.DataInputStream(ByteArrayInputStream(bytes))).name
                if (clsName in loadedClassNames) return
                val ct = pool.makeClass(ByteArrayInputStream(bytes), false)
                loadedClassNames.add(ct.name)
            }
        }

        fun hasClass(fqn: String): Boolean = fqn in loadedClassNames || runCatching { pool.getOrNull(fqn) != null }.getOrDefault(false)

        fun getClass(fqn: String): CtClass? = runCatching { pool.getOrNull(fqn) }.getOrNull()

        fun hasMethod(ownerFqn: String, methodName: String, descriptor: String? = null): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return ct.declaredMethods.any { m ->
                m.name == methodName && (descriptor == null || m.signature == descriptor)
            }
        }

        fun hasMethodInHierarchy(ownerFqn: String, methodName: String, descriptor: String? = null): Boolean {
            val visited = hashSetOf<String>()
            val queue = ArrayDeque<String>()
            queue.add(ownerFqn)
            var steps = 0
            while (queue.isNotEmpty() && steps < 64) {
                steps++
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                val ct = getClass(cur) ?: continue
                if (ct.declaredMethods.any { m -> m.name == methodName && (descriptor == null || m.signature == descriptor) }) {
                    return true
                }
                runCatching { ct.superclass }.getOrNull()?.let { queue.add(it.name) }
                runCatching { ct.interfaces }.getOrNull()?.forEach { queue.add(it.name) }
            }
            return false
        }

        fun hasMethodWithArity(ownerFqn: String, methodName: String, arity: Int): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return ct.declaredMethods.any { m ->
                m.name == methodName &&
                    runCatching { javassist.bytecode.Descriptor.numOfParameters(m.signature) == arity }.getOrDefault(false)
            }
        }

        fun isMethodProtected(ownerFqn: String, methodName: String, arity: Int): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return ct.declaredMethods.any { m ->
                m.name == methodName &&
                    javassist.Modifier.isProtected(m.modifiers) &&
                    runCatching { javassist.bytecode.Descriptor.numOfParameters(m.signature) == arity }.getOrDefault(false)
            }
        }

        fun hasConstructorWithArity(ownerFqn: String, arity: Int): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return ct.declaredConstructors.any { c ->
                runCatching { javassist.bytecode.Descriptor.numOfParameters(c.signature) == arity }.getOrDefault(false)
            }
        }

        fun hasField(ownerFqn: String, fieldName: String): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return runCatching { ct.getDeclaredField(fieldName) != null }.getOrDefault(false)
        }

        fun hasFieldInHierarchy(ownerFqn: String, fieldName: String): Boolean {
            val visited = hashSetOf<String>()
            val queue = ArrayDeque<String>()
            queue.add(ownerFqn)
            var steps = 0
            while (queue.isNotEmpty() && steps < 64) {
                steps++
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                val ct = getClass(cur) ?: continue
                if (runCatching { ct.getDeclaredField(fieldName) != null }.getOrDefault(false)) {
                    return true
                }
                runCatching { ct.superclass }.getOrNull()?.let { queue.add(it.name) }
                runCatching { ct.interfaces }.getOrNull()?.forEach { queue.add(it.name) }
            }
            return false
        }

        fun isFieldPublic(ownerFqn: String, fieldName: String): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            val f = runCatching { ct.getDeclaredField(fieldName) }.getOrNull() ?: return false
            return javassist.Modifier.isPublic(f.modifiers)
        }

        fun getFieldDescriptor(ownerFqn: String, fieldName: String): String? {
            val ct = getClass(ownerFqn) ?: return null
            return runCatching { ct.getDeclaredField(fieldName).signature }.getOrNull()
        }

        fun getMethodSignatures(ownerFqn: String, methodName: String): List<String> {
            val ct = getClass(ownerFqn) ?: return emptyList()
            return ct.declaredMethods.filter { it.name == methodName }.map { it.signature }
        }

        fun getConstructorSignatures(ownerFqn: String): List<String> {
            val ct = getClass(ownerFqn) ?: return emptyList()
            return ct.declaredConstructors.map { it.signature }
        }

        fun isStrictSubtype(subFqn: String, superFqn: String): Boolean {
            val normSub = subFqn.replace('$', '.')
            val normSup = superFqn.replace('$', '.')
            if (normSub == normSup) return false
            val visited = hashSetOf<String>()
            val queue = ArrayDeque<String>()
            queue.add(subFqn)
            var steps = 0
            while (queue.isNotEmpty() && steps < 64) {
                steps++
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                val ct = getClass(cur) ?: continue
                val sup = runCatching { ct.superclass }.getOrNull()
                if (sup != null) {
                    val sName = sup.name
                    if (sName.replace('$', '.') == normSup) return true
                    queue.add(sName)
                }
                val ifaces = runCatching { ct.interfaces }.getOrNull() ?: emptyArray()
                for (iface in ifaces) {
                    val iName = iface.name
                    if (iName.replace('$', '.') == normSup) return true
                    queue.add(iName)
                }
            }
            return false
        }

        /**
         * Verifies whether the `ordinal`-th INVOKE instruction matching `invokeTarget`
         * (supporting both JVM `Lowner/Class;name(args)ret` and Mixin dot `owner/Class.name(args)ret`
         * syntax) exists in the bytecode of `ownerFqn.methodName` with descriptor `methodDesc`.
         */
        fun hasInvokeTarget(
            ownerFqn: String,
            methodName: String,
            methodDesc: String?,
            invokeTarget: String,
            ordinal: Int = 0,
        ): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            val trimmed = invokeTarget.trim()
            val jvmRx = Regex("""^L([^;]+);([^(\s]+)\s*(\(.+)$""")
            val dotRx = Regex("""^([^.;(\s]+)\.([^(\s]+)\s*(\(.+)$""")
            val tm = jvmRx.matchEntire(trimmed) ?: dotRx.matchEntire(trimmed) ?: return false
            val wantOwner = tm.groupValues[1].replace('/', '.')
            val wantName = tm.groupValues[2]
            val wantDesc = tm.groupValues[3]

            val candidates = ct.declaredMethods.filter { m ->
                m.name == methodName && (methodDesc == null || m.signature == methodDesc)
            }
            if (candidates.size != 1) return false
            val method = candidates.first()
            val codeAttr = method.methodInfo.codeAttribute ?: return false
            val cp = method.methodInfo.constPool
            val iter = codeAttr.iterator()
            var seen = 0
            while (iter.hasNext()) {
                val pc = iter.next()
                val op = iter.byteAt(pc)
                val (refOwner, refName, refDesc) = when (op) {
                    javassist.bytecode.Opcode.INVOKEVIRTUAL,
                    javassist.bytecode.Opcode.INVOKESPECIAL,
                    javassist.bytecode.Opcode.INVOKESTATIC -> {
                        val idx = iter.u16bitAt(pc + 1)
                        Triple(cp.getMethodrefClassName(idx), cp.getMethodrefName(idx), cp.getMethodrefType(idx))
                    }
                    javassist.bytecode.Opcode.INVOKEINTERFACE -> {
                        val idx = iter.u16bitAt(pc + 1)
                        Triple(cp.getInterfaceMethodrefClassName(idx), cp.getInterfaceMethodrefName(idx), cp.getInterfaceMethodrefType(idx))
                    }
                    else -> continue
                }
                if (refOwner == wantOwner && refName == wantName && refDesc == wantDesc) {
                    if (seen == ordinal) return true
                    seen++
                }
            }
            return false
        }

        /**
         * Inspects target bytecode to return the ordered JVM descriptors of live local variables
         * (excluding `this` and method parameters) at the `ordinal`-th INVOKE matching `invokeTarget`
         * (`Lowner/Class;methodName(args)ret`). Returns null if the class/method/LVT/opcode cannot be resolved.
         */
        fun getLiveLocalsAtInvoke(
            ownerFqn: String,
            methodName: String,
            methodDesc: String?,
            invokeTarget: String,
            ordinal: Int = 0,
        ): List<String>? {
            val ct = getClass(ownerFqn) ?: return null
            val targetRx = Regex("""^L([^;]+);([^(]+)(\(.+)$""")
            val tm = targetRx.matchEntire(invokeTarget.trim()) ?: return null
            val wantOwner = tm.groupValues[1].replace('/', '.')
            val wantName = tm.groupValues[2]
            val wantDesc = tm.groupValues[3]

            val candidates = ct.declaredMethods.filter { m ->
                m.name == methodName && (methodDesc == null || m.signature == methodDesc)
            }
            if (candidates.size != 1) return null
            val method = candidates.first()
            val codeAttr = method.methodInfo.codeAttribute ?: return null
            val lvt = codeAttr.getAttribute(javassist.bytecode.LocalVariableAttribute.tag) as? javassist.bytecode.LocalVariableAttribute
                ?: return null
            val cp = method.methodInfo.constPool
            val iter = codeAttr.iterator()
            var seen = 0
            var matchedPc = -1
            while (iter.hasNext()) {
                val pc = iter.next()
                val op = iter.byteAt(pc)
                val (refOwner, refName, refDesc) = when (op) {
                    javassist.bytecode.Opcode.INVOKEVIRTUAL,
                    javassist.bytecode.Opcode.INVOKESPECIAL,
                    javassist.bytecode.Opcode.INVOKESTATIC -> {
                        val idx = iter.u16bitAt(pc + 1)
                        Triple(cp.getMethodrefClassName(idx), cp.getMethodrefName(idx), cp.getMethodrefType(idx))
                    }
                    javassist.bytecode.Opcode.INVOKEINTERFACE -> {
                        val idx = iter.u16bitAt(pc + 1)
                        Triple(cp.getInterfaceMethodrefClassName(idx), cp.getInterfaceMethodrefName(idx), cp.getInterfaceMethodrefType(idx))
                    }
                    else -> continue
                }
                if (refOwner == wantOwner && refName == wantName && refDesc == wantDesc) {
                    if (seen == ordinal) {
                        matchedPc = pc
                        break
                    }
                    seen++
                }
            }
            if (matchedPc < 0) return null

            val isStatic = javassist.Modifier.isStatic(method.modifiers)
            val firstLocalSlot = (if (isStatic) 0 else 1) + countParameterSlots(method.signature)
            val liveBySlot = sortedMapOf<Int, String>()
            for (i in 0 until lvt.tableLength()) {
                val start = lvt.startPc(i)
                val end = start + lvt.codeLength(i)
                val slot = lvt.index(i)
                if (slot >= firstLocalSlot && matchedPc in start until end) {
                    liveBySlot[slot] = lvt.descriptor(i)
                }
            }
            return liveBySlot.values.toList()
        }

        private fun countParameterSlots(methodDesc: String): Int {
            var slots = 0
            var i = 1 // skip '('
            while (i < methodDesc.length && methodDesc[i] != ')') {
                when (methodDesc[i]) {
                    'J', 'D' -> { slots += 2; i++ }
                    'L' -> {
                        slots += 1
                        val semi = methodDesc.indexOf(';', i)
                        if (semi < 0) break
                        i = semi + 1
                    }
                    '[' -> {
                        slots += 1
                        while (i < methodDesc.length && methodDesc[i] == '[') i++
                        if (i < methodDesc.length && methodDesc[i] == 'L') {
                            val semi = methodDesc.indexOf(';', i)
                            if (semi < 0) break
                            i = semi + 1
                        } else {
                            i++
                        }
                    }
                    else -> { slots += 1; i++ }
                }
            }
            return slots
        }
    }

    val classRenames: Map<String, String> by lazy { loadClassRenamesTable() }

    private fun loadClassRenamesTable(): Map<String, String> {
        val stream = Fabric1192SdkContext::class.java.getResourceAsStream("/routes/fabric1192to1201/class-renames.tsv")
            ?: return emptyMap()
        val result = linkedMapOf<String, String>()
        stream.bufferedReader(UTF_8).useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split('\t')
                if (parts.size >= 2) {
                    result[parts[0].trim()] = parts[1].trim()
                }
            }
        }
        return result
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
        val pair = sdkPair ?: return@lazy emptyMap()
        val map = linkedMapOf<String, ModInfo>()
        for (jar in pair.targetClasspath) {
            val info = readFabricModInfo(jar) ?: continue
            map.putIfAbsent(info.id, info)
        }
        map
    }

    val sourceYarnBuild by lazy { sdkPair?.let { yarnPins.source(it.sourceClasspath) } }
    val targetYarnBuild by lazy { sdkPair?.let { yarnPins.target(it.targetClasspath) } }
    val targetYarnVersion: String? get() = targetYarnBuild?.let { "1.20.1+build.$it" }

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

    fun createSourceSolver(info: Fabric1192ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric1192ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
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
        for (lib in jars) addJar(lib)
        return solver
    }

    private val generatedJava = ConcurrentHashMap<Path, MutableMap<String, GeneratedJava>>()
    private val addedMainEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val addedClientEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val addedMixinClasses = ConcurrentHashMap<Path, MutableSet<String>>()
    private val addedAccessWidenerEntries = ConcurrentHashMap<Path, MutableSet<String>>()
    private val stagedWrites = ConcurrentHashMap<Path, MutableMap<Path, String>>()
    private val stagedRefusalCounts = ConcurrentHashMap<Path, Int>()

    private val stagedChanges = ConcurrentHashMap<Path, MutableList<Change>>()

    fun beginPipelineRun(project: Path) = discardStagedWrites(project)

    /** Apply reports only installed edits. Analysis can display the plan immediately. */
    fun reportChanges(project: Path, changes: List<Change>, write: Boolean, refused: Boolean): List<Change> {
        if (!write) return changes
        if (refused) return emptyList()
        if (!stageAcrossPasses) return changes
        stagedChanges.computeIfAbsent(project) { mutableListOf() }.addAll(changes)
        return emptyList()
    }

    fun plannedChanges(project: Path): List<Change> = stagedChanges[project].orEmpty()

    fun stageWrite(project: Path, file: Path, content: String) {
        val normProj = project.toAbsolutePath().normalize()
        val normFile = file.toAbsolutePath().normalize()
        stagedWrites.computeIfAbsent(normProj) { linkedMapOf() }[normFile] = content
    }

    fun stageWrites(project: Path, writes: Map<Path, String>) {
        if (writes.isEmpty()) return
        val normProj = project.toAbsolutePath().normalize()
        val map = stagedWrites.computeIfAbsent(normProj) { linkedMapOf() }
        for ((k, v) in writes) map[k.toAbsolutePath().normalize()] = v
    }

    fun readEffectiveText(project: Path, file: Path): String {
        val normProj = project.toAbsolutePath().normalize()
        val normFile = file.toAbsolutePath().normalize()
        return stagedWrites[normProj]?.get(normFile) ?: normFile.readText()
    }

    fun effectiveExists(project: Path, file: Path): Boolean {
        val normProj = project.toAbsolutePath().normalize()
        val normFile = file.toAbsolutePath().normalize()
        return stagedWrites[normProj]?.containsKey(normFile) == true || Files.exists(normFile)
    }

    fun stagedJavaFiles(project: Path): Set<Path> {
        val normProj = project.toAbsolutePath().normalize()
        return stagedWrites[normProj]?.keys?.filter { it.fileName.toString().endsWith(".java") }?.toSet().orEmpty()
    }

    fun recordRefusals(project: Path, count: Int) {
        if (count <= 0) return
        val normProj = project.toAbsolutePath().normalize()
        stagedRefusalCounts.merge(normProj, count, Int::plus)
    }

    fun totalRefusalCount(project: Path): Int =
        stagedRefusalCounts[project.toAbsolutePath().normalize()] ?: 0

    fun flushStagedWrites(project: Path) = try {
        check(totalRefusalCount(project) == 0)
        install.publish(project, stagedWrites[project.toAbsolutePath().normalize()].orEmpty())
    } finally {
        discardStagedWrites(project)
    }

    fun discardStagedWrites(project: Path) {
        val normProj = project.toAbsolutePath().normalize()
        stagedWrites.remove(normProj)
        stagedChanges.remove(normProj)
        stagedRefusalCounts.remove(normProj)
        generatedJava.remove(normProj)
        addedMainEntrypoints.remove(normProj)
        addedClientEntrypoints.remove(normProj)
        addedMixinClasses.remove(normProj)
        addedAccessWidenerEntries.remove(normProj)
    }

    fun recordGeneratedJava(project: Path, item: GeneratedJava) {
        generatedJava.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedMapOf() }[item.relPath] = item
    }

    fun generatedJava(project: Path): List<GeneratedJava> =
        generatedJava[project.toAbsolutePath().normalize()]?.values?.toList().orEmpty()

    fun addMainEntrypoint(project: Path, fqn: String) {
        addedMainEntrypoints.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(fqn)
    }

    fun mainEntrypoints(project: Path): Set<String> =
        addedMainEntrypoints[project.toAbsolutePath().normalize()].orEmpty()

    fun addClientEntrypoint(project: Path, fqn: String) {
        addedClientEntrypoints.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(fqn)
    }

    fun clientEntrypoints(project: Path): Set<String> =
        addedClientEntrypoints[project.toAbsolutePath().normalize()].orEmpty()

    fun addMixinClass(project: Path, relClass: String) {
        addedMixinClasses.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(relClass)
    }

    fun mixinClasses(project: Path): Set<String> =
        addedMixinClasses[project.toAbsolutePath().normalize()].orEmpty()

    fun addAccessWidenerEntry(project: Path, entry: String) {
        addedAccessWidenerEntries.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(entry)
    }

    fun accessWidenerEntries(project: Path): Set<String> =
        addedAccessWidenerEntries[project.toAbsolutePath().normalize()].orEmpty()
}
