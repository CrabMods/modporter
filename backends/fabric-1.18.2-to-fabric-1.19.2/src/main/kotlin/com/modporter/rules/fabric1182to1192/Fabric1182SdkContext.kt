package com.modporter.rules.fabric1182to1192

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.registry.SdkPair
import javassist.ClassPool
import javassist.CtClass
import javassist.bytecode.ConstPool
import javassist.bytecode.Opcode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import java.util.zip.ZipInputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Shared paired SDK context for a single Fabric 1.18.2 -> Fabric 1.19.2 `--sdk-lock` run.
 * Uses Javassist bytecode indices, JavaParser symbol solvers, and in-memory nested JiJ scanning.
 */
internal class Fabric1182SdkContext(
    val sdkPair: SdkPair? = null,
    private val sourceIndexOverride: BytecodeIndex? = null,
    private val targetIndexOverride: BytecodeIndex? = null,
) {
    data class ModInfo(val id: String, val version: String, val jar: Path)

    class BytecodeIndex(jars: List<Path>) {
        private val pool = ClassPool(false).apply {
            appendSystemPath()
        }
        private val loadedClassNames = mutableSetOf<String>()
        private val intermediaryToNamed = hashMapOf<String, String>()

        init {
            for (jar in jars) {
                if (!jar.isRegularFile()) continue
                // Skip raw obfuscated Mojang client JARs so unobfuscated class names (e.g. MinecraftServer)
                // never overwrite Yarn-mapped classes from pair.source / pair.target.
                if (jar.fileName.toString().startsWith("mojang-client-")) continue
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
            // Also try inner-class $ normalization for nested Yarn names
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

        fun findMethods(ownerFqn: String, methodName: String): List<String> {
            val ct = getClass(ownerFqn) ?: return emptyList()
            return ct.declaredMethods.filter { it.name == methodName }.map { it.signature }.sorted()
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

        data class Invocation(val opcode: Int, val operands: List<String>, val result: String)

        /** Match an exact @At(INVOKE) member against actual instructions in the selected method. */
        fun invocation(enclosing: MethodSig, target: String): Invocation? {
            if (!target.startsWith('L') || ';' !in target || '(' !in target) return null
            val owner = target.substringAfter('L').substringBefore(';').replace('/', '.')
            val name = target.substringAfter(';').substringBefore('(')
            val desc = target.substring(target.indexOf('('))
            val member = findAllMethodSigs(owner, name).singleOrNull { it.descriptor == desc } ?: return null
            val method = getClass(enclosing.owner)?.declaredMethods?.singleOrNull {
                it.name == enclosing.name && it.signature == enclosing.descriptor
            } ?: return null
            val code = method.methodInfo2.codeAttribute?.iterator() ?: return null
            val pool = method.methodInfo2.constPool
            val opcodes = mutableSetOf<Int>()
            while (code.hasNext()) {
                val pos = code.next()
                val op = code.byteAt(pos)
                if (op != Opcode.INVOKESTATIC && op != Opcode.INVOKEVIRTUAL &&
                    op != Opcode.INVOKEINTERFACE && op != Opcode.INVOKESPECIAL) continue
                val index = code.u16bitAt(pos + 1)
                val matches = when (pool.getTag(index)) {
                    ConstPool.CONST_Methodref -> pool.getMethodrefClassName(index) == owner &&
                        pool.getMethodrefName(index) == name && pool.getMethodrefType(index) == desc
                    ConstPool.CONST_InterfaceMethodref -> pool.getInterfaceMethodrefClassName(index) == owner &&
                        pool.getInterfaceMethodrefName(index) == name && pool.getInterfaceMethodrefType(index) == desc
                    else -> false
                }
                if (matches) opcodes.add(op)
            }
            val opcode = opcodes.singleOrNull() ?: return null
            if ((opcode == Opcode.INVOKESTATIC) != member.isStatic || opcode == Opcode.INVOKESPECIAL) return null
            val receiver = if (member.isStatic) emptyList() else listOf("L${owner.replace('.', '/')};")
            return Invocation(opcode, receiver + member.paramTypes, member.returnType)
        }

        fun findMethodsByArity(ownerFqn: String, methodName: String, arity: Int): List<MethodSig> {
            val out = mutableListOf<MethodSig>()
            for (owner in collectSuperTypes(ownerFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                for (m in ct.declaredMethods) {
                    if (m.name != methodName) continue
                    val parsed = parseMethodDescriptor(m.signature) ?: continue
                    if (parsed.first.size == arity) {
                        out.add(
                            MethodSig(
                                owner = owner,
                                name = m.name,
                                descriptor = m.signature,
                                paramTypes = parsed.first.map(::remapDescriptor),
                                returnType = remapDescriptor(parsed.second),
                                isStatic = javassist.Modifier.isStatic(m.modifiers),
                            )
                        )
                    }
                }
            }
            return out
        }

        fun findSingleAbstractMethod(interfaceFqn: String, arity: Int): MethodSig? {
            val concreteKeys = mutableSetOf<Pair<String, List<String>>>()
            val abstractByKey = linkedMapOf<Pair<String, List<String>>, MethodSig>()
            for (owner in collectSuperTypes(interfaceFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                for (m in ct.declaredMethods) {
                    val mods = m.modifiers
                    if (javassist.Modifier.isStatic(mods)) continue
                    val access = runCatching { m.methodInfo2.accessFlags }.getOrDefault(0)
                    if ((access and 0x1040) != 0) continue // skip bridge/synthetic
                    if ((m.name == "equals" && m.signature == "(Ljava/lang/Object;)Z") ||
                        (m.name == "hashCode" && m.signature == "()I") ||
                        (m.name == "toString" && m.signature == "()Ljava/lang/String;")
                    ) {
                        continue
                    }
                    val parsed = parseMethodDescriptor(m.signature) ?: continue
                    val remappedParams = parsed.first.map(::remapDescriptor)
                    val key = m.name to remappedParams
                    if (javassist.Modifier.isAbstract(mods)) {
                        if (key !in concreteKeys) {
                            abstractByKey.putIfAbsent(
                                key,
                                MethodSig(
                                    owner = owner,
                                    name = m.name,
                                    descriptor = m.signature,
                                    paramTypes = remappedParams,
                                    returnType = remapDescriptor(parsed.second),
                                    isStatic = false,
                                )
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
                    out.add(
                        MethodSig(
                            owner = ct.name,
                            name = "<init>",
                            descriptor = c.signature,
                            paramTypes = parsed.first.map(::remapDescriptor),
                            returnType = "V",
                            isStatic = false,
                        )
                    )
                }
            }
            return out
        }

        fun findFieldDescriptor(ownerFqn: String, fieldName: String): String? {
            for (owner in collectSuperTypes(ownerFqn)) {
                val ct = runCatching { pool.getOrNull(owner) }.getOrNull() ?: continue
                val f = runCatching { ct.getDeclaredField(fieldName) }.getOrNull()
                if (f != null) return remapDescriptor(f.signature)
            }
            return null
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

        fun hasField(ownerFqn: String, fieldName: String): Boolean =
            findFieldDescriptor(ownerFqn, fieldName) != null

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

    val targetModsById: Map<String, ModInfo> by lazy {
        val pair = sdkPair ?: return@lazy emptyMap()
        val map = linkedMapOf<String, ModInfo>()
        for (jar in pair.targetClasspath) {
            val info = readFabricModInfo(jar) ?: continue
            map.putIfAbsent(info.id, info)
        }
        map
    }

    val targetYarnVersion: String? by lazy {
        val pair = sdkPair ?: return@lazy null
        findYarnVersion(pair.targetClasspath)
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

    private fun findYarnVersion(jars: List<Path>): String? {
        for (jar in jars) {
            val name = jar.fileName.toString()
            val m = Regex("""^yarn-(1\.19\.2\+build\.\d+)-v2\.jar$""").find(name)
            if (m != null) return m.groupValues[1]
        }
        return null
    }

    fun createSourceSolver(info: Fabric1182ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric1182ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(info: Fabric1182ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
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
}
