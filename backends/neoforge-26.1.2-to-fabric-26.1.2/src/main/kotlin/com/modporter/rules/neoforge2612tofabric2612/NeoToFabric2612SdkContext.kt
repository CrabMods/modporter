package com.modporter.rules.neoforge2612tofabric2612

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.registry.SdkPair
import javassist.bytecode.ClassFile
import java.io.ByteArrayInputStream
import java.io.DataInputStream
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
 * Paired SDK context for unobfuscated Java 25 `neoforge@26.1.2 -> fabric@26.1.2`.
 * Provides JavaParser SymbolSolvers (with nested JiJ JARs), lightweight Java 25 classfile
 * inspection against the Fabric 26.1.2 target SDK, and shared per-project pass state.
 */
internal class NeoToFabric2612SdkContext(val sdkPair: SdkPair? = null) {
    data class ClassMembers(
        val internalName: String,
        val superInternalName: String?,
        val interfaceInternalNames: List<String>,
        val fields: Set<Pair<String, String>>,
        val methods: Set<Pair<String, String>>,
        val publicFields: Set<Pair<String, String>> = emptySet(),
        val publicMethods: Set<Pair<String, String>> = emptySet(),
    )

    enum class ModCtorParam {
        BUS,
        CONTAINER,
        DIST,
    }

    enum class TargetSide {
        BOTH,
        CLIENT,
        SERVER,
    }

    data class ModEntrypointSpec(
        val classFqn: String,
        val ctorParams: List<ModCtorParam>,
        val side: TargetSide,
    )

    data class SubscriberMethodSpec(
        val classFqn: String,
        val methodName: String,
        val eventFqn: String,
        val isModBusEvent: Boolean,
        val side: TargetSide,
    )

    data class BiomeSpawnEntry(
        val biomeSelectorExpr: String,
        val entityTypeId: String,
        val weight: Int,
        val minCount: Int,
        val maxCount: Int,
    )

    class ProjectState(root: Path) {
        val project = OwnedProject(root)
        private val generated = linkedSetOf<Path>()
        var modId: String = ""
        var basePackage: String = ""
        val modEntrypoints: MutableList<ModEntrypointSpec> = mutableListOf()
        val subscriberMethods: MutableList<SubscriberMethodSpec> = mutableListOf()
        val biomeSpawns: MutableList<BiomeSpawnEntry> = mutableListOf()
        var needsBusBridge: Boolean = false
        var needsRegistryBridge: Boolean = false
        var needsEventsBridge: Boolean = false
        var needsNetworkingBridge: Boolean = false
        var needsClientEventsBridge: Boolean = false
        var needsClientBootstrap: Boolean = false
        var needsServerBootstrap: Boolean = false
        var needsEnumArgumentBridge: Boolean = false
        var needsConfigBridge: Boolean = false
        var needsServerHooks: Boolean = false
        var needsNightConfigCore: Boolean = false
        var needsNightConfigToml: Boolean = false
        var convertedAccessWidenerFileName: String? = null
        val autoWidenedAwEntries: MutableSet<String> = linkedSetOf()
        val removedDatagenFiles: MutableSet<Path> = linkedSetOf()
        val generatedMainEntrypointFqn: MutableList<String> = mutableListOf()
        val generatedClientEntrypointFqn: MutableList<String> = mutableListOf()
        val generatedServerEntrypointFqn: MutableList<String> = mutableListOf()
        val stagedWrites: MutableMap<Path, String> = linkedMapOf()
        val stagedDeletes: MutableSet<Path> = linkedSetOf()
        var hasBlockingFindings: Boolean = false

        fun resetForRun() {
            modId = ""
            basePackage = ""
            modEntrypoints.clear()
            subscriberMethods.clear()
            biomeSpawns.clear()
            needsBusBridge = false
            needsRegistryBridge = false
            needsEventsBridge = false
            needsNetworkingBridge = false
            needsClientEventsBridge = false
            needsClientBootstrap = false
            needsServerBootstrap = false
            needsEnumArgumentBridge = false
            needsConfigBridge = false
            needsServerHooks = false
            needsNightConfigCore = false
            needsNightConfigToml = false
            convertedAccessWidenerFileName = null
            autoWidenedAwEntries.clear()
            removedDatagenFiles.clear()
            generatedMainEntrypointFqn.clear()
            generatedClientEntrypointFqn.clear()
            generatedServerEntrypointFqn.clear()
            stagedWrites.clear()
            stagedDeletes.clear()
            generated.clear()
            hasBlockingFindings = false
        }

        fun stageGenerated(path: Path, content: String): Boolean {
            val target = project.checkPath(path)
            if (!Files.notExists(target) && !target.isRegularFile()) return false
            if (target in stagedDeletes || stagedWrites[target]?.let { it != content } == true) return false
            if (!Files.notExists(target) && !Files.readAllBytes(target).contentEquals(content.toByteArray(UTF_8))) return false
            generated.add(target)
            stagedWrites[target] = content
            return true
        }

        fun stageWrite(path: Path, content: String) {
            val norm = project.checkFile(path)
            require(norm !in stagedDeletes && norm !in generated) { "Conflicting staged write" }
            stagedWrites[norm] = content
        }

        fun stageDelete(path: Path) {
            val norm = project.checkFile(path)
            require(norm !in stagedWrites) { "Conflicting staged retirement" }
            stagedDeletes.add(norm)
        }

        fun readEffectiveText(path: Path): String? {
            val norm = project.checkFile(path)
            if (norm in stagedDeletes) return null
            stagedWrites[norm]?.let { return it }
            return if (norm.isRegularFile()) norm.readText() else null
        }

        fun recordBlocking(result: PassResult) {
            if (result.refusals.isNotEmpty() || result.errors.isNotEmpty()) {
                hasBlockingFindings = true
            }
        }

        fun commitStagedToDisk(before: (String, Path) -> Unit = { _, _ -> }) {
            try {
                if (!hasBlockingFindings) project.publish(stagedWrites, stagedDeletes, generated, before)
            } finally {
                stagedWrites.clear()
                stagedDeletes.clear()
                generated.clear()
            }
        }
    }

    private val states = ConcurrentHashMap<Path, ProjectState>()
    private val targetClassBytesCache = ConcurrentHashMap<String, ByteArray>()
    private val targetClassPresentCache = ConcurrentHashMap<String, Boolean>()
    private val targetMembersCache = ConcurrentHashMap<String, ClassMembers>()
    private val targetMissingClasses = ConcurrentHashMap.newKeySet<String>()
    private val sourceClassBytesCache = ConcurrentHashMap<String, ByteArray>()
    private val sourceMembersCache = ConcurrentHashMap<String, ClassMembers>()
    private val sourceMissingClasses = ConcurrentHashMap.newKeySet<String>()

    fun state(projectDir: Path): ProjectState =
        states.computeIfAbsent(projectDir.toAbsolutePath().normalize()) { ProjectState(it) }

    private val sourceJars: List<Path> by lazy {
        val pair = sdkPair ?: return@lazy emptyList()
        listOf(pair.source) + pair.sourceClasspath
    }

    private val targetJars: List<Path> by lazy {
        val pair = sdkPair ?: return@lazy emptyList()
        listOf(pair.target) + pair.targetClasspath
    }

    fun hasTargetSdk(): Boolean = sdkPair != null

    fun targetBytecode(owner: String): ClassFile? {
        val members = targetClassMembers(owner) ?: return null
        val actual = members.internalName.replace('/', '.')
        if (actual != owner && actual.replace('$', '.') != owner) return null
        val bytes = targetClassBytesCache[candidateClassEntries(owner).first()] ?: return null
        return runCatching { DataInputStream(ByteArrayInputStream(bytes)).use { ClassFile(it) } }.getOrNull()
    }

    /**
     * Checks whether an internal or dotted class name exists in the pinned Fabric 26.1.2 target
     * SDK or target classpath (including nested JiJ JARs under META-INF/jars).
     */
    fun targetHasClass(className: String): Boolean {
        val pair = sdkPair ?: return false
        val entries = candidateClassEntries(className)
        if (entries.isEmpty()) return false
        val cacheKey = entries.first()
        return targetClassPresentCache.computeIfAbsent(cacheKey) {
            findClassBytesInJars(listOf(pair.target) + pair.targetClasspath, entries) != null
        }
    }

    /**
     * Reads declared fields and methods `(name, descriptor)` from a class inside the pinned
     * Fabric 26.1.2 target SDK/classpath. Handles Java 25 classfiles (major version 69) cleanly.
     */
    fun targetClassMembers(className: String): ClassMembers? {
        if (sdkPair == null) return null
        val entries = candidateClassEntries(className)
        if (entries.isEmpty()) return null
        val key = entries.first()
        targetMembersCache[key]?.let { return it }
        if (key in targetMissingClasses) return null
        val bytes = targetClassBytesCache[key] ?: findClassBytesInJars(targetJars, entries)?.also {
            targetClassBytesCache[key] = it
        } ?: run {
            targetMissingClasses.add(key)
            return null
        }
        val parsed = runCatching { parseJvmClassMembers(bytes) }.getOrNull() ?: run {
            targetMissingClasses.add(key)
            return null
        }
        targetMembersCache[key] = parsed
        return parsed
    }

    /**
     * Reads declared fields and methods `(name, descriptor)` and public visibility sets from a class
     * inside the pinned NeoForge 26.1.2 source SDK/classpath (handles Java 25 / major 69 classfiles).
     */
    fun sourceClassMembers(className: String): ClassMembers? {
        if (sdkPair == null) return null
        val entries = candidateClassEntries(className)
        if (entries.isEmpty()) return null
        val key = entries.first()
        sourceMembersCache[key]?.let { return it }
        if (key in sourceMissingClasses) return null
        val bytes = sourceClassBytesCache[key] ?: findClassBytesInJars(sourceJars, entries)?.also {
            sourceClassBytesCache[key] = it
        } ?: run {
            sourceMissingClasses.add(key)
            return null
        }
        val parsed = runCatching { parseJvmClassMembers(bytes) }.getOrNull() ?: run {
            sourceMissingClasses.add(key)
            return null
        }
        sourceMembersCache[key] = parsed
        return parsed
    }

    /**
     * Java-25-safe JVM bytecode field type lookup across the class's superclass hierarchy in the
     * pinned source (or target) SDK. Returns an exact dotted type name for non-Object reference types.
     */
    fun resolveJvmFieldType(ownerDot: String, fieldName: String): String? {
        if (sdkPair == null) return null
        val visited = linkedSetOf<String>()
        var cur: String? = ownerDot
        while (cur != null && cur != "java/lang/Object" && cur != "java.lang.Object" && visited.add(cur)) {
            val members = sourceClassMembers(cur) ?: targetClassMembers(cur) ?: return null
            val matches = members.fields.filter { it.first == fieldName }
            if (matches.size == 1) {
                return jvmDescriptorToObjectDot(matches.single().second)
            }
            cur = members.superInternalName
        }
        return null
    }

    /**
     * Java-25-safe JVM bytecode method return type lookup across the class's hierarchy in the
     * pinned source (or target) SDK. Returns an exact dotted type name only when all arity matches
     * agree on a single non-`java.lang.Object` reference return type.
     */
    fun resolveJvmMethodReturnType(ownerDot: String, methodName: String, arity: Int): String? {
        if (sdkPair == null) return null
        val visited = linkedSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(ownerDot)
        visited.add(ownerDot)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (cur == "java/lang/Object" || cur == "java.lang.Object") continue
            val members = sourceClassMembers(cur) ?: targetClassMembers(cur) ?: continue
            val retTypes = members.methods
                .filter { it.first == methodName && jvmMethodArity(it.second) == arity }
                .mapNotNull { (_, desc) ->
                    val close = desc.indexOf(')')
                    if (close >= 0) jvmDescriptorToObjectDot(desc.substring(close + 1)) else null
                }
                .distinct()
            if (retTypes.size == 1 && retTypes.single() != "java.lang.Object") {
                return retTypes.single()
            }
            members.superInternalName?.let { if (visited.add(it)) queue.add(it) }
            for (iface in members.interfaceInternalNames) {
                if (visited.add(iface)) queue.add(iface)
            }
        }
        return null
    }

    /** Verify the declaration in the source hierarchy, never a similarly named target method. */
    fun inheritsScreenGetter(owner: String): Boolean {
        var current = owner.replace('.', '/')
        val visited = linkedSetOf<String>()
        while (visited.add(current)) {
            if (current == "net/minecraft/client/gui/screens/Screen") return true
            val members = sourceClassMembers(current) ?: return false
            if (members.methods.any { it.first == "getMinecraft" && it.second.startsWith("()") }) return false
            current = members.superInternalName ?: return false
        }
        return false
    }

    fun hasBoundKeyMapping(): Boolean {
        val source = sourceClassMembers("net.minecraft.client.KeyMapping") ?: return false
        val helper = targetClassMembers("net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper") ?: return false
        val key = "Lcom/mojang/blaze3d/platform/InputConstants\$Key;"
        return ("getKey" to "()$key") in source.publicMethods &&
            ("getBoundKeyOf" to "(Lnet/minecraft/client/KeyMapping;)$key") in helper.publicMethods
    }

    fun hasScreenGetterMapping(): Boolean {
        val screen = "net.minecraft.client.gui.screens.Screen"
        val desc = "Lnet/minecraft/client/Minecraft;"
        val source = sourceClassMembers(screen) ?: return false
        val target = targetClassMembers(screen) ?: return false
        return ("getMinecraft" to "()$desc") in source.publicMethods && ("minecraft" to desc) in target.fields
    }

    /**
     * SDK-differential check: detects when a vanilla (`net.minecraft.*` / `com.mojang.*`) method is
     * non-public in the pinned Fabric 26.1.2 target SDK yet widened to `public` by NeoForge 26.1.2's
     * built-in access transformers, returning an unambiguous Fabric AccessWidener v2 line.
     */
    fun findNeoForgeWidenedVanillaMethodAw(ownerDot: String, methodName: String, arity: Int): String? {
        if (sdkPair == null) return null
        if (!ownerDot.startsWith("net.minecraft.") && !ownerDot.startsWith("com.mojang.")) return null
        val visited = linkedSetOf<String>()
        var cur: String? = ownerDot
        while (cur != null && cur != "java/lang/Object" && cur != "java.lang.Object" && visited.add(cur)) {
            val tMembers = targetClassMembers(cur) ?: return null
            val tMatches = tMembers.methods.filter { it.first == methodName && jvmMethodArity(it.second) == arity }
            if (tMatches.isNotEmpty()) {
                if (tMatches.any { it in tMembers.publicMethods }) return null
                val sMembers = sourceClassMembers(cur) ?: return null
                val widened = tMatches.filter { it in sMembers.publicMethods }
                return if (tMatches.size == 1 && widened.size == 1) {
                    "accessible method ${tMembers.internalName} $methodName ${widened.single().second}"
                } else {
                    null
                }
            }
            cur = tMembers.superInternalName
        }
        return null
    }

    /**
     * SDK-differential check: returns `true` ONLY when a method `(methodName, arity)` called on a
     * vanilla (`net.minecraft.*` / `com.mojang.*`) class IS declared on a vanilla/NeoForge class or
     * interface in the pinned NeoForge 26.1.2 source SDK, AND is provably absent from the ENTIRE
     * indexed hierarchy of that class in the pinned Fabric 26.1.2 target SDK (e.g. NeoForge vanilla
     * patches such as `EditBox.setFilter`).
     */
    fun isNeoForgePatchedVanillaMethodMissingInTarget(ownerDot: String, methodName: String, arity: Int): Boolean {
        if (sdkPair == null) return false
        if (!ownerDot.startsWith("net.minecraft.") && !ownerDot.startsWith("com.mojang.")) return false

        // Step 1: Confirm the method exists on a vanilla/NeoForge type in the NeoForge 26.1.2 source SDK hierarchy
        val srcRoot = sourceClassMembers(ownerDot) ?: return false
        var foundInSource = false
        val srcVisited = linkedSetOf(srcRoot.internalName)
        val srcQueue = ArrayDeque<ClassMembers>()
        srcQueue.add(srcRoot)
        while (srcQueue.isNotEmpty()) {
            val cur = srcQueue.removeFirst()
            if (cur.internalName.startsWith("net/minecraft/") ||
                cur.internalName.startsWith("com/mojang/") ||
                cur.internalName.startsWith("net/neoforged/")
            ) {
                if (cur.methods.any { it.first == methodName && jvmMethodArity(it.second) == arity }) {
                    foundInSource = true
                    break
                }
            }
            val parents = buildList {
                cur.superInternalName?.let { add(it) }
                addAll(cur.interfaceInternalNames)
            }
            for (p in parents) {
                if (p == "java/lang/Object" || !srcVisited.add(p)) continue
                sourceClassMembers(p)?.let { srcQueue.add(it) }
            }
        }
        if (!foundInSource) return false

        // Step 2: Check whether ANY class/interface in the Fabric 26.1.2 target SDK hierarchy declares it
        val tgtRoot = targetClassMembers(ownerDot) ?: return false
        val tgtVisited = linkedSetOf(tgtRoot.internalName)
        val tgtQueue = ArrayDeque<ClassMembers>()
        tgtQueue.add(tgtRoot)
        while (tgtQueue.isNotEmpty()) {
            val cur = tgtQueue.removeFirst()
            if (cur.methods.any { it.first == methodName && jvmMethodArity(it.second) == arity }) {
                return false
            }
            val parents = buildList {
                cur.superInternalName?.let { add(it) }
                addAll(cur.interfaceInternalNames)
            }
            for (p in parents) {
                if (p == "java/lang/Object" || !tgtVisited.add(p)) continue
                val pm = targetClassMembers(p)
                if (pm != null) {
                    tgtQueue.add(pm)
                } else {
                    // Unindexed JDK / third-party ancestor: stay conservative and avoid false refusal
                    return false
                }
            }
        }
        return true
    }

    /**
     * SDK-differential check for vanilla fields widened to `public` by NeoForge 26.1.2.
     */
    fun findNeoForgeWidenedVanillaFieldAw(ownerDot: String, fieldName: String): String? {
        if (sdkPair == null) return null
        if (!ownerDot.startsWith("net.minecraft.") && !ownerDot.startsWith("com.mojang.")) return null
        val visited = linkedSetOf<String>()
        var cur: String? = ownerDot
        while (cur != null && cur != "java/lang/Object" && cur != "java.lang.Object" && visited.add(cur)) {
            val tMembers = targetClassMembers(cur) ?: return null
            val tMatches = tMembers.fields.filter { it.first == fieldName }
            if (tMatches.isNotEmpty()) {
                if (tMatches.any { it in tMembers.publicFields }) return null
                val sMembers = sourceClassMembers(cur) ?: return null
                val widened = tMatches.filter { it in sMembers.publicFields }
                return if (tMatches.size == 1 && widened.size == 1) {
                    "accessible field ${tMembers.internalName} $fieldName ${widened.single().second}"
                } else {
                    null
                }
            }
            cur = tMembers.superInternalName
        }
        return null
    }

    /**
     * Checks whether `(memberName, memberDesc)` exists on [ownerClass] or any of its superclasses /
     * interfaces in the pinned Fabric 26.1.2 target SDK.
     *
     * Returns `null` when [ownerClass] itself is not present in the target SDK (e.g. JDK or
     * mod-defined class), `true` when found (or safely uncheckable external ancestor), and `false`
     * when [ownerClass] is in the target SDK and provably lacks the member across its hierarchy.
     */
    fun targetHasMemberInHierarchy(
        ownerClass: String,
        memberName: String,
        memberDesc: String,
        isMethod: Boolean,
    ): Boolean? {
        val rootMembers = targetClassMembers(ownerClass) ?: return null
        val visited = linkedSetOf<String>()
        val queue = ArrayDeque<ClassMembers>()
        queue.add(rootMembers)
        visited.add(rootMembers.internalName)
        val hasMcTypeInDesc = memberDesc.contains("Lnet/minecraft/") || memberDesc.contains("Lcom/mojang/")

        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val set = if (isMethod) cur.methods else cur.fields
            if ((memberName to memberDesc) in set) return true

            val parents = buildList {
                cur.superInternalName?.let { add(it) }
                addAll(cur.interfaceInternalNames)
            }
            for (parent in parents) {
                if (parent == "java/lang/Object" || parent in visited) continue
                visited.add(parent)
                val parentMembers = targetClassMembers(parent)
                if (parentMembers != null) {
                    queue.add(parentMembers)
                } else if (parent.startsWith("java/") || parent.startsWith("javax/")) {
                    // JDK types can never declare signatures referencing Minecraft/Mojang types
                    if (!hasMcTypeInDesc) return true
                } else {
                    // Unindexed third-party library ancestor — avoid false refusal
                    return true
                }
            }
        }
        return false
    }

    fun createSourceSolver(info: NeoToFabric2612ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: NeoToFabric2612ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(info: NeoToFabric2612ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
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
                    if (!entry.isDirectory && entry.name.endsWith(".jar") &&
                        (entry.name.startsWith("META-INF/jars/") || entry.name.startsWith("META-INF/jarjar/"))
                    ) {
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
        fun candidateClassEntries(className: String): List<String> {
            val clean = className.trim()
                .removePrefix("L")
                .removeSuffix(";")
                .replace('.', '/')
                .trim('/')
                .removeSuffix(".class")
            if (clean.isEmpty()) return emptyList()
            val entries = linkedSetOf("$clean.class")
            val parts = clean.split('/')
            if (parts.size >= 2) {
                var idx = parts.size - 1
                while (idx >= 1) {
                    val outer = parts.subList(0, idx).joinToString("/")
                    val inner = parts.subList(idx, parts.size).joinToString("$")
                    entries.add("$outer$$inner.class")
                    idx--
                }
            }
            return entries.toList()
        }

        private fun findClassBytesInJars(jars: List<Path>, classEntries: List<String>): ByteArray? {
            val wanted = classEntries.toSet()
            for (jar in jars) {
                if (!jar.isRegularFile()) continue
                val found = runCatching {
                    JarFile(jar.toFile()).use outer@{ jf ->
                        for (w in classEntries) {
                            val e = jf.getJarEntry(w)
                            if (e != null && !e.isDirectory) {
                                return@outer jf.getInputStream(e).use { it.readBytes() }
                            }
                        }
                        val entries = jf.entries()
                        while (entries.hasMoreElements()) {
                            val e = entries.nextElement()
                            if (!e.isDirectory && e.name.endsWith(".jar") &&
                                (e.name.startsWith("META-INF/jars/") || e.name.startsWith("META-INF/jarjar/"))
                            ) {
                                val nested = jf.getInputStream(e).use { it.readBytes() }
                                ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
                                    var sub = zis.nextEntry
                                    while (sub != null) {
                                        if (!sub.isDirectory && sub.name in wanted) {
                                            return@outer zis.readBytes()
                                        }
                                        sub = zis.nextEntry
                                    }
                                }
                            }
                        }
                        null
                    }
                }.getOrNull()
                if (found != null) return found
            }
            return null
        }

        /**
         * Minimal, spec-compliant JVM classfile reader (supports up to Java 25 / major 69)
         * extracting the internal name, declared fields `(name, descriptor)`, and declared
         * methods `(name, descriptor)`.
         */
        fun parseJvmClassMembers(bytes: ByteArray): ClassMembers {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            val magic = input.readInt()
            require(magic == 0xCAFEBABE.toInt()) { "Invalid classfile magic" }
            input.readUnsignedShort() // minor
            input.readUnsignedShort() // major
            val cpCount = input.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(cpCount)
            val classNameIdx = IntArray(cpCount)
            var idx = 1
            while (idx < cpCount) {
                when (val tag = input.readUnsignedByte()) {
                    1 -> utf8[idx] = input.readUTF()
                    3, 4 -> input.skipBytes(4)
                    5, 6 -> {
                        input.skipBytes(8)
                        idx++
                    }
                    7 -> classNameIdx[idx] = input.readUnsignedShort()
                    8, 16, 19, 20 -> input.skipBytes(2)
                    9, 10, 11, 12, 17, 18 -> input.skipBytes(4)
                    15 -> input.skipBytes(3)
                    else -> error("Unknown constant pool tag $tag")
                }
                idx++
            }
            input.readUnsignedShort() // access_flags
            val thisClass = input.readUnsignedShort()
            val superClass = input.readUnsignedShort()
            val interfacesCount = input.readUnsignedShort()
            val ifaceIndices = IntArray(interfacesCount) { input.readUnsignedShort() }

            fun readMembers(): Pair<Set<Pair<String, String>>, Set<Pair<String, String>>> {
                val count = input.readUnsignedShort()
                val out = linkedSetOf<Pair<String, String>>()
                val pub = linkedSetOf<Pair<String, String>>()
                repeat(count) {
                    val accessFlags = input.readUnsignedShort()
                    val nameIndex = input.readUnsignedShort()
                    val descIndex = input.readUnsignedShort()
                    val attrCount = input.readUnsignedShort()
                    repeat(attrCount) {
                        input.readUnsignedShort()
                        val attrLen = input.readInt()
                        var rem = attrLen
                        while (rem > 0) {
                            val skipped = input.skipBytes(rem)
                            if (skipped <= 0) break
                            rem -= skipped
                        }
                    }
                    val n = utf8.getOrNull(nameIndex)
                    val d = utf8.getOrNull(descIndex)
                    if (n != null && d != null) {
                        val pair = n to d
                        out.add(pair)
                        if ((accessFlags and 0x0001) != 0) pub.add(pair)
                    }
                }
                return out to pub
            }

            val (fields, publicFields) = readMembers()
            val (methods, publicMethods) = readMembers()
            val internalName = utf8.getOrNull(classNameIdx.getOrElse(thisClass) { 0 }).orEmpty()
            val superInternalName = if (superClass == 0) null else utf8.getOrNull(classNameIdx.getOrElse(superClass) { 0 })
            val interfaceInternalNames = ifaceIndices.asIterable().mapNotNull { i -> utf8.getOrNull(classNameIdx.getOrElse(i) { 0 }) }
            return ClassMembers(
                internalName = internalName,
                superInternalName = superInternalName,
                interfaceInternalNames = interfaceInternalNames,
                fields = fields,
                methods = methods,
                publicFields = publicFields,
                publicMethods = publicMethods,
            )
        }

        fun jvmMethodArity(desc: String): Int {
            if (!desc.startsWith("(")) return -1
            val end = desc.indexOf(')')
            if (end < 0) return -1
            var i = 1
            var count = 0
            while (i < end) {
                when (desc[i]) {
                    '[' -> i++
                    'L' -> {
                        val semi = desc.indexOf(';', i)
                        if (semi < 0 || semi > end) return -1
                        count++
                        i = semi + 1
                    }
                    'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z' -> {
                        count++
                        i++
                    }
                    else -> return -1
                }
            }
            return count
        }

        private fun jvmDescriptorToObjectDot(desc: String): String? {
            if (desc.startsWith("L") && desc.endsWith(";") && desc.length > 2) {
                return desc.substring(1, desc.length - 1).replace('/', '.').replace('$', '.')
            }
            return null
        }
    }
}
