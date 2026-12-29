package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.SdkPair
import java.io.IOException
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Paired SDK context for Fabric 1.21.1 (Yarn or Official) -> NeoForge 1.21.1 (Mojang).
 * Joins pinned Intermediary v2, Yarn v2, official Mojang 1.21.1 ProGuard mappings,
 * and bytecode class hierarchy from the pinned Yarn Minecraft SDK JAR into exact
 * class, method (arity & descriptor aware), field, and Mixin descriptor tables.
 */
internal class FabricToNeoForge1211SdkContext(
    val sdkPair: SdkPair? = null,
    val stagedPipeline: Boolean = false,
    private val boundary: (Fabric1211ProjectFiles.Step, Path) -> Unit = { _, _ -> },
) {
    private val stagedWrites = LinkedHashMap<Path, String>()
    private val stagedExecutables = LinkedHashSet<Path>()
    private val stagedDeletes = LinkedHashSet<Path>()
    private var priorRefusal = false
    private val synthesizedModAnnotationsByRoot = LinkedHashSet<Path>()

    private var transaction: Fabric1211ProjectFiles? = null
    val files: Fabric1211ProjectFiles get() = checkNotNull(transaction)
    private val pendingChanges = mutableListOf<Change>()
    private val pendingMatches = mutableListOf<String>()

    fun readProjectText(path: Path): String = stagedWrites[path] ?: files.read(path)

    fun stageWrite(path: Path, content: String, executable: Boolean = false) {
        files.exists(path)
        owned(path !in stagedDeletes, "Conflicting write and deletion")
        stagedWrites[path] = content
        if (executable) stagedExecutables.add(path)
    }

    fun stageDelete(path: Path) {
        owned(files.exists(path) && path !in stagedWrites, "Unowned or conflicting deletion")
        stagedDeletes.add(path)
    }

    fun markSynthesizedModAnnotation(root: Path) {
        synthesizedModAnnotationsByRoot.add(root.toAbsolutePath().normalize())
    }

    fun hasSynthesizedModAnnotation(root: Path): Boolean =
        root.toAbsolutePath().normalize() in synthesizedModAnnotationsByRoot

    fun discard(clearModFlag: Boolean = true) {
        transaction = null
        stagedWrites.clear()
        stagedExecutables.clear()
        stagedDeletes.clear()
        pendingChanges.clear()
        pendingMatches.clear()
        priorRefusal = false
        if (clearModFlag) synthesizedModAnnotationsByRoot.clear()
    }

    /** The publisher owns applied counts. Planning passes still return their own refusals and IDs. */
    fun runPass(
        pass: Pass, projectDir: Path, write: Boolean, last: Boolean,
        plan: (FabricToNeoForge1211ProjectLayout.ProjectInfo) -> PassResult,
    ): PassResult {
        val root = projectDir.toAbsolutePath()
        val finish = last || !stagedPipeline
        var result = PassResult(pass.name, emptyList(), registeredRuleIds = pass.registeredRuleIds)
        try {
            if (transaction == null) transaction = Fabric1211ProjectFiles(root)
            val info = FabricToNeoForge1211ProjectLayout.inspect(root, files)
            result = Fabric1211Reports.relative(root, plan(info))
            if (result.errorCount != 0 || result.skipped.isNotEmpty()) priorRefusal = true
            if (!write) return result
            pendingChanges.addAll(result.changes)
            pendingMatches.addAll(result.acceptedMatches)
            result = result.copy(changes = emptyList(), acceptedMatches = emptyList())
            if (!finish || priorRefusal) return result
            files.publish(stagedWrites, stagedExecutables, stagedDeletes, boundary)
            return result.copy(
                changes = pendingChanges.toList(), acceptedMatches = pendingMatches.toList(),
                registeredRuleIds = result.registeredRuleIds + pendingChanges.map { it.ruleId } + pendingMatches,
            )
        } catch (failure: IOException) {
            priorRefusal = true
            val reason = if (failure is FabricProjectProblem) failure.message else "Project I/O failed"
            val id = "f2n.1211.project.ownership-and-publication"
            return result.copy(changes = emptyList(), acceptedMatches = emptyList(),
                registeredRuleIds = result.registeredRuleIds + id,
                refusals = result.refusals + RuleRefusal(id, Path.of("."), 1, "NON_LOSSLESS_FEATURE: $reason"))
        } finally {
            if (finish) discard(clearModFlag = last)
        }
    }

    data class MethodSignature(
        val yarnOwnerDot: String,
        val yarnName: String,
        val yarnDesc: String,
        val paramCount: Int,
        val paramTypesDot: List<String>,
        val mojangName: String,
    )

    sealed class MemberResolution {
        data class Unique(val mojangName: String) : MemberResolution()
        data class Ambiguous(val candidates: Set<String>) : MemberResolution()
        data object NotFound : MemberResolution()
    }

    data class ClassMetadata(
        val parents: Map<String, Set<String>> = emptyMap(),
        val methodReturnTypes: Map<Triple<String, String, Int>, Set<String>> = emptyMap(),
        val methodParamTypes: Map<Triple<String, String, Int>, List<List<String>>> = emptyMap(),
        val fieldTypes: Map<Pair<String, String>, String> = emptyMap(),
        val fieldGenericFirstArg: Map<Pair<String, String>, String> = emptyMap(),
        val samMethodParams: Map<String, List<String>> = emptyMap(),
        val declaredMethodDescs: Map<Pair<String, String>, Set<String>> = emptyMap(),
    ) {
        companion object {
            val EMPTY = ClassMetadata()
        }
    }

    data class MappingTables(
        /** Both dotted (Outer.Inner) and binary-$ (Outer$Inner) Yarn FQN -> Mojang FQN (dotted). */
        val yarnToMojangClass: Map<String, String>,
        /** Binary slash Yarn class (net/minecraft/item/Item$Settings) -> Binary slash Mojang class. */
        val yarnToMojangBinaryClass: Map<String, String>,
        /** Dotted Yarn owner -> yarnMethodName -> all MethodSignatures */
        val yarnMethodsByOwner: Map<String, Map<String, List<MethodSignature>>>,
        /** Detailed method mapping keyed by (yarnOwnerBinaryOrDot, yarnName, yarnDesc) -> mojangName */
        val yarnMethodByDesc: Map<Triple<String, String, String>, String>,
        /** Detailed field mapping keyed by (yarnOwnerDot, yarnName) -> mojangName (only when unique) */
        val yarnFieldUnique: Map<Pair<String, String>, String>,
        /** Detailed field mapping keyed by (yarnOwnerDot, yarnName) -> all Mojang names (detects ambiguity) */
        val yarnFieldAll: Map<Pair<String, String>, Set<String>>,
        /** Dotted Yarn class -> direct parent dotted Yarn classes (superclass + interfaces) from SDK JAR */
        val yarnClassToParents: Map<String, Set<String>>,
        /** (yarnOwnerDot, yarnMethodName, arity) -> return type dot FQNs from Yarn SDK JAR + Yarn Tiny */
        val yarnMethodReturnTypes: Map<Triple<String, String, Int>, Set<String>> = emptyMap(),
        /** (yarnOwnerDot, yarnMethodName, arity) -> parameter type lists from Yarn SDK JAR + Yarn Tiny */
        val yarnMethodParamTypes: Map<Triple<String, String, Int>, List<List<String>>> = emptyMap(),
        /** (yarnOwnerDot, yarnFieldName) -> field type dot FQN from Yarn SDK JAR */
        val yarnFieldTypes: Map<Pair<String, String>, String> = emptyMap(),
        /** (ownerDot, fieldName) -> first generic type arg dot FQN from Signature attr (e.g. Event<Join> -> Join) */
        val yarnFieldGenericFirstArg: Map<Pair<String, String>, String> = emptyMap(),
        /** Single-abstract-method interface dot FQN -> SAM parameter types dot from Yarn SDK / Fabric API JARs */
        val yarnSamParams: Map<String, List<String>> = emptyMap(),
        /** Enclosing Yarn owner dot -> (simpleInnerName -> fullNestedYarnDot) */
        val yarnNestedTypesByOwner: Map<String, Map<String, String>> = emptyMap(),
        /** (yarnOwnerDot, yarnMethodName) -> exact JVM descriptors declared directly in that Yarn classfile */
        val yarnDeclaredMethodDescs: Map<Pair<String, String>, Set<String>> = emptyMap(),
        val loaded: Boolean,
    ) {
        fun resolveClass(yarnFqn: String): String? {
            yarnToMojangClass[yarnFqn]?.let { return it }
            val dot = yarnFqn.replace('$', '.')
            yarnToMojangClass[dot]?.let { return it }
            val parts = dot.split('.')
            for (i in parts.size - 1 downTo 1) {
                val candidate = parts.subList(0, i).joinToString(".") + "$" + parts.subList(i, parts.size).joinToString("$")
                yarnToMojangClass[candidate]?.let { return it }
            }
            return null
        }

        fun resolveBinaryClass(yarnSlashOrDot: String): String? {
            val slash = yarnSlashOrDot.replace('.', '/')
            yarnToMojangBinaryClass[slash]?.let { return it }
            val parts = slash.split('/')
            for (i in parts.size - 1 downTo 1) {
                val candidate = parts.subList(0, i).joinToString("/") + "$" + parts.subList(i, parts.size).joinToString("$")
                yarnToMojangBinaryClass[candidate]?.let { return it }
            }
            return null
        }

        fun ancestorsOf(yarnFqn: String): List<String> {
            val start = yarnFqn.replace('$', '.')
            val visited = LinkedHashSet<String>()
            val queue = ArrayDeque<String>()
            queue.add(start)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                yarnClassToParents[cur]?.forEach { parent ->
                    if (parent !in visited) queue.add(parent)
                }
            }
            return visited.toList()
        }

        fun isSubtypeOrEqual(yarnSubFqn: String, targetYarnFqns: Set<String>): Boolean {
            val normalizedTargets = targetYarnFqns.map { it.replace('$', '.') }.toSet()
            return ancestorsOf(yarnSubFqn).any { it in normalizedTargets }
        }

        fun resolveMethod(yarnOwnerFqn: String, yarnName: String, desc: String? = null): String? =
            when (val r = resolveMethodDetailed(yarnOwnerFqn, yarnName, desc = desc)) {
                is MemberResolution.Unique -> r.mojangName
                else -> null
            }

        fun resolveMethodDetailed(
            yarnOwnerFqn: String,
            yarnName: String,
            arity: Int? = null,
            argTypesDot: List<String?>? = null,
            desc: String? = null,
        ): MemberResolution {
            val owners = ancestorsOf(yarnOwnerFqn)
            if (desc != null) {
                for (owner in owners) {
                    yarnMethodByDesc[Triple(owner, yarnName, desc)]?.let { return MemberResolution.Unique(it) }
                }
            }
            val collected = mutableListOf<MethodSignature>()
            for (owner in owners) {
                val sigs = yarnMethodsByOwner[owner]?.get(yarnName)
                if (sigs != null) collected.addAll(sigs)
            }
            if (collected.isEmpty()) return MemberResolution.NotFound

            var filtered = if (arity != null) {
                val exact = collected.filter { it.paramCount == arity }
                if (exact.isNotEmpty()) exact
                else collected.filter { sig ->
                    sig.paramTypesDot.lastOrNull()?.endsWith("[]") == true && arity >= sig.paramCount - 1
                }
            } else {
                collected
            }
            if (filtered.isEmpty()) return MemberResolution.NotFound

            val distinctNames = filtered.map { it.mojangName }.toSet()
            if (distinctNames.size == 1) return MemberResolution.Unique(distinctNames.single())

            if (argTypesDot != null && argTypesDot.any { it != null }) {
                // JLS overload specificity ranking:
                // Score 0 = exact non-Object match, 1 = non-Object subtype/unboxed match, 2 = Object erasure/wildcard match, -1 = incompatible
                val scored = filtered.mapNotNull { sig ->
                    val isVarargsCompat = sig.paramTypesDot.size != argTypesDot.size &&
                        sig.paramTypesDot.lastOrNull()?.endsWith("[]") == true &&
                        argTypesDot.size >= sig.paramTypesDot.size - 1
                    if (sig.paramTypesDot.size != argTypesDot.size && !isVarargsCompat) return@mapNotNull null
                    var worstTier = if (isVarargsCompat) 1 else 0
                    var totalPenalty = if (isVarargsCompat) 1 else 0
                    val varargsElem = if (isVarargsCompat) sig.paramTypesDot.last().removeSuffix("[]") else null
                    for (i in argTypesDot.indices) {
                        val actual = argTypesDot[i]
                        if (actual == null) {
                            totalPenalty += 1
                            continue
                        }
                        val expected = if (isVarargsCompat && i >= sig.paramTypesDot.size - 1) {
                            varargsElem!!
                        } else {
                            sig.paramTypesDot[i]
                        }
                        val tier = typeMatchTier(actual, expected)
                        if (tier < 0) return@mapNotNull null
                        if (tier > worstTier) worstTier = tier
                        totalPenalty += tier
                    }
                    Triple(sig, worstTier, totalPenalty)
                }
                if (scored.isNotEmpty()) {
                    val minTier = scored.minOf { it.second }
                    val bestTier = scored.filter { it.second == minTier }
                    val bestTierNames = bestTier.map { it.first.mojangName }.toSet()
                    if (bestTierNames.size == 1) return MemberResolution.Unique(bestTierNames.single())
                    val minPenalty = bestTier.minOf { it.third }
                    val bestPenalty = bestTier.filter { it.third == minPenalty }
                    filtered = bestPenalty.map { it.first }
                    val names = filtered.map { it.mojangName }.toSet()
                    if (names.size == 1) return MemberResolution.Unique(names.single())
                }
            }

            // If a subclass overrides or declares a unique method at the closest owner level, prefer closest owner
            for (owner in owners) {
                val atOwner = filtered.filter { it.yarnOwnerDot == owner }
                if (atOwner.isNotEmpty()) {
                    val names = atOwner.map { it.mojangName }.toSet()
                    if (names.size == 1) return MemberResolution.Unique(names.single())
                }
            }

            return MemberResolution.Ambiguous(filtered.map { it.mojangName }.toSet())
        }

        private fun typeMatchTier(actualRaw: String, expectedRaw: String): Int {
            val actual = normalizeTypeName(actualRaw)
            val expected = normalizeTypeName(expectedRaw)
            if (actual == expected) return 0
            if (unboxPrimitive(actual) == unboxPrimitive(expected)) return 0
            if (actual == "null") return if (expected !in PRIMITIVES) 2 else -1
            if (expected == "java.lang.Object") return if (actual !in PRIMITIVES) 2 else 3
            // Numeric primitive widening (JLS 5.1.2): byte -> short/int/long/float/double, int -> long/float/double, float -> double
            if (actual in PRIMITIVES && expected in PRIMITIVES) {
                return if (isPrimitiveWidening(actual, expected)) 1 else -1
            }
            if (actual.substringAfterLast('.') == expected.substringAfterLast('.') && !actual.contains('.')) return 1
            if (expected in ancestorsOf(actual)) return 1
            return -1
        }

        private fun isPrimitiveWidening(from: String, to: String): Boolean = when (from) {
            "byte" -> to in setOf("short", "int", "long", "float", "double")
            "short", "char" -> to in setOf("int", "long", "float", "double")
            "int" -> to in setOf("long", "float", "double")
            "long" -> to in setOf("float", "double")
            "float" -> to == "double"
            else -> false
        }

        private fun normalizeTypeName(raw: String): String {
            var s = raw.trim().replace('$', '.')
            val lt = s.indexOf('<')
            if (lt >= 0) s = s.substring(0, lt)
            return s
        }

        private fun unboxPrimitive(t: String): String = when (t) {
            "java.lang.Boolean" -> "boolean"
            "java.lang.Byte" -> "byte"
            "java.lang.Character" -> "char"
            "java.lang.Short" -> "short"
            "java.lang.Integer" -> "int"
            "java.lang.Long" -> "long"
            "java.lang.Float" -> "float"
            "java.lang.Double" -> "double"
            else -> t
        }

        fun resolveField(yarnOwnerFqn: String, yarnName: String): String? =
            when (val r = resolveFieldDetailed(yarnOwnerFqn, yarnName)) {
                is MemberResolution.Unique -> r.mojangName
                else -> null
            }

        fun resolveFieldDetailed(yarnOwnerFqn: String, yarnName: String): MemberResolution {
            for (owner in ancestorsOf(yarnOwnerFqn)) {
                val all = yarnFieldAll[owner to yarnName] ?: continue
                if (all.size == 1) return MemberResolution.Unique(all.single())
                if (all.size > 1) return MemberResolution.Ambiguous(all)
            }
            return MemberResolution.NotFound
        }

        fun resolveMethodReturnType(yarnOwnerFqn: String, methodName: String, arity: Int): String? {
            fun selectMostSpecific(candidates: Collection<String>): String? {
                val clean = candidates.filter { it != "void" && it != "java.lang.Object" }.distinct()
                if (clean.isEmpty()) return null
                if (clean.size == 1) return clean.single()
                // Covariant return types (e.g. LootPool.Builder overrides LootConditionConsumingBuilder):
                // prefer the unique most-specific subtype whose ancestor set contains all other return candidates.
                val mostSpecific = clean.filter { cand ->
                    val anc = ancestorsOf(cand).toSet()
                    clean.all { it in anc }
                }
                return if (mostSpecific.size == 1) mostSpecific.single() else null
            }
            for (owner in ancestorsOf(yarnOwnerFqn)) {
                yarnMethodReturnTypes[Triple(owner, methodName, arity)]?.let { rets ->
                    selectMostSpecific(rets)?.let { return it }
                }
                // Varargs fallback: check signatures with pCount <= arity + 1 whose last param is an array
                val varargRets = linkedSetOf<String>()
                for (pCount in 1..(arity + 1)) {
                    val key = Triple(owner, methodName, pCount)
                    val paramsList = yarnMethodParamTypes[key] ?: continue
                    if (paramsList.any { it.lastOrNull()?.endsWith("[]") == true }) {
                        yarnMethodReturnTypes[key]?.let { varargRets.addAll(it) }
                    }
                }
                selectMostSpecific(varargRets)?.let { return it }
            }
            return null
        }

        fun resolveFieldType(yarnOwnerFqn: String, fieldName: String): String? {
            for (owner in ancestorsOf(yarnOwnerFqn)) {
                yarnFieldTypes[owner to fieldName]?.let { return it }
            }
            return null
        }

        fun resolveInheritedNestedType(enclosingYarnFqn: String, simpleName: String): String? {
            for (owner in ancestorsOf(enclosingYarnFqn)) {
                yarnNestedTypesByOwner[owner]?.get(simpleName)?.let { return it }
            }
            return null
        }

        fun resolveMethodLambdaParamTypes(yarnOwnerFqn: String, methodName: String, arity: Int, argIndex: Int): List<String>? {
            for (owner in ancestorsOf(yarnOwnerFqn)) {
                val sigs = yarnMethodParamTypes[Triple(owner, methodName, arity)] ?: continue
                val candidates = sigs.mapNotNull { params ->
                    val iface = params.getOrNull(argIndex) ?: return@mapNotNull null
                    yarnSamParams[iface]
                }.distinct()
                if (candidates.size == 1) return candidates.single()
            }
            return null
        }

        fun resolveEventRegisterLambdaParamTypes(eventOwnerFqn: String, eventFieldName: String): List<String>? {
            for (owner in ancestorsOf(eventOwnerFqn)) {
                val callbackIface = yarnFieldGenericFirstArg[owner to eventFieldName] ?: continue
                yarnSamParams[callbackIface]?.let { return it }
            }
            return null
        }

        fun remapJvmDescriptor(yarnDesc: String): String =
            remapDesc(yarnDesc, yarnToMojangBinaryClass)

        /**
         * Remaps a Mixin target selector string (e.g. from @Inject(method=...), @At(target=...),
         * @Redirect(method=...), @Accessor, @Invoker) from Yarn 1.21.1 to Official Mojang 1.21.1.
         * Supports:
         * - Full method selector: "Lnet/minecraft/pkg/Cls;methodName(L...;)L...;"
         * - Full field selector:  "Lnet/minecraft/pkg/Cls;fieldName:L...;"
         * - Ownerless method+desc: "methodName(L...;)L...;" (resolved against mixinTargetOwners)
         * - Ownerless bare method: "methodName" or "methodName*" (resolved against mixinTargetOwners)
         */
        fun remapMixinSelector(selector: String, mixinTargetOwnersDot: Set<String> = emptySet()): String? {
            val trimmed = selector.trim()
            if (trimmed.isEmpty()) return null

            // Case 1: Full owner-qualified selector Lowner;member...
            if (trimmed.startsWith("L")) {
                val semi = trimmed.indexOf(';')
                if (semi > 1) {
                    val yarnOwnerSlash = trimmed.substring(1, semi)
                    val rest = trimmed.substring(semi + 1)
                    val mojOwnerSlash = yarnToMojangBinaryClass[yarnOwnerSlash] ?: yarnOwnerSlash
                    val yarnOwnerDot = yarnOwnerSlash.replace('/', '.').replace('$', '.')

                    val paren = rest.indexOf('(')
                    val colon = rest.indexOf(':')
                    if (paren >= 0) {
                        val memberName = rest.substring(0, paren)
                        val yarnDesc = rest.substring(paren)
                        val mojDesc = remapJvmDescriptor(yarnDesc)
                        val mojName = if (memberName == "<init>" || memberName == "<clinit>") {
                            memberName
                        } else {
                            resolveMethod(yarnOwnerDot, memberName, desc = yarnDesc) ?: memberName
                        }
                        val out = "L$mojOwnerSlash;$mojName$mojDesc"
                        return if (out != trimmed) out else null
                    } else if (colon >= 0) {
                        val fieldName = rest.substring(0, colon)
                        val yarnFieldDesc = rest.substring(colon + 1)
                        val mojFieldDesc = remapJvmDescriptor(yarnFieldDesc)
                        val mojField = resolveField(yarnOwnerDot, fieldName) ?: fieldName
                        val out = "L$mojOwnerSlash;$mojField:$mojFieldDesc"
                        return if (out != trimmed) out else null
                    } else if (rest.isEmpty()) {
                        val out = "L$mojOwnerSlash;"
                        return if (out != trimmed) out else null
                    }
                }
            }

            // Case 2: Ownerless method + descriptor: name(desc)ret
            val paren = trimmed.indexOf('(')
            if (paren > 0 && !trimmed.contains(';') || (paren > 0 && trimmed.indexOf(';') > paren)) {
                val memberName = trimmed.substring(0, paren)
                val yarnDesc = trimmed.substring(paren)
                val mojDesc = remapJvmDescriptor(yarnDesc)
                var mojName = memberName
                if (memberName != "<init>" && memberName != "<clinit>") {
                    for (owner in mixinTargetOwnersDot) {
                        val mapped = resolveMethod(owner, memberName, desc = yarnDesc)
                        if (mapped != null) {
                            mojName = mapped
                            break
                        }
                    }
                }
                val out = "$mojName$mojDesc"
                return if (out != trimmed) out else null
            }

            // Case 3: Ownerless bare method name (optional trailing '*')
            if (mixinTargetOwnersDot.isNotEmpty() && Regex("""^[A-Za-z_][A-Za-z0-9_$]*\*?$""").matches(trimmed)) {
                val hasStar = trimmed.endsWith("*")
                val bare = trimmed.removeSuffix("*")
                val resolvedNames = mixinTargetOwnersDot.mapNotNull { owner ->
                    resolveMethod(owner, bare) ?: run {
                        // Bytecode-proven subclass disambiguation: Tiny v2 only lists overridden methods
                        // on the declaring superclass (which may also declare another overload with a
                        // different Mojang name). If the Mixin target classfile itself declares method(s)
                        // named `bare` that map uniquely by exact JVM descriptor, resolve directly.
                        val declared = yarnDeclaredMethodDescs[owner.replace('$', '.') to bare].orEmpty()
                        val mapped = declared.mapNotNull { d -> resolveMethod(owner, bare, desc = d) }.toSet()
                        if (mapped.size == 1) mapped.single() else null
                    }
                }.toSet()
                if (resolvedNames.size == 1) {
                    val mojName = resolvedNames.single()
                    // Disambiguate Yarn->Mojang overload collapse: when two distinct Yarn methods on a target
                    // class collapse onto the same overloaded Mojang method name (e.g. HandledScreen.isPointWithinBounds
                    // and isPointOverSlot -> AbstractContainerScreen.isHovering), emitting bare `mojName` causes Mixin
                    // to bind the wrong overload at runtime. Emit `mojName + mojDesc` when `bare` has a unique descriptor.
                    if (!hasStar && mixinTargetOwnersDot.size == 1) {
                        val targetOwner = mixinTargetOwnersDot.single().replace('$', '.')
                        val ancs = ancestorsOf(targetOwner)
                        val bareMojDescs = linkedSetOf<String>()
                        val allSameMojNameDescs = linkedSetOf<String>()
                        for (anc in ancs) {
                            val ownerMap = yarnMethodsByOwner[anc] ?: continue
                            ownerMap[bare]?.forEach { sig ->
                                if (sig.mojangName == mojName) bareMojDescs.add(remapJvmDescriptor(sig.yarnDesc))
                            }
                            for ((_, sigs) in ownerMap) {
                                for (sig in sigs) {
                                    if (sig.mojangName == mojName) allSameMojNameDescs.add(remapJvmDescriptor(sig.yarnDesc))
                                }
                            }
                        }
                        if (bareMojDescs.size == 1 && allSameMojNameDescs.size > 1) {
                            val out = "$mojName${bareMojDescs.single()}"
                            return if (out != trimmed) out else null
                        }
                    }
                    val out = mojName + if (hasStar) "*" else ""
                    return if (out != trimmed) out else null
                }
            }

            return null
        }

        companion object {
            private val PRIMITIVES = setOf("void", "boolean", "byte", "char", "short", "int", "long", "float", "double")

            val EMPTY = MappingTables(
                yarnToMojangClass = emptyMap(),
                yarnToMojangBinaryClass = emptyMap(),
                yarnMethodsByOwner = emptyMap(),
                yarnMethodByDesc = emptyMap(),
                yarnFieldUnique = emptyMap(),
                yarnFieldAll = emptyMap(),
                yarnClassToParents = emptyMap(),
                loaded = false,
            )
        }
    }

    val mappings: MappingTables by lazy { loadMappings() }

    private val targetClassMethodInvokesCache =
        java.util.concurrent.ConcurrentHashMap<String, Map<Pair<String, String>, Set<String>>>()

    /**
     * Lazily inspects a single class file inside the pinned target NeoForge Minecraft JAR
     * and returns a map of (methodName, jvmDescriptor) -> set of directly invoked JVM targets
     * ("LownerSlash;methodName(desc)ret"). Used for bytecode-proven Mixin overload verification.
     */
    fun getTargetClassMethodInvokes(mojangOwnerSlash: String): Map<Pair<String, String>, Set<String>> {
        val jarPath = sdkPair?.target?.takeIf { it.isRegularFile() } ?: return emptyMap()
        return targetClassMethodInvokesCache.computeIfAbsent(mojangOwnerSlash) { owner ->
            readTargetClassMethodInvokes(jarPath, owner)
        }
    }

    private fun findMappingFile(prefix: String, extension: String): Path? {
        val pair = sdkPair ?: return null
        val jars = pair.sourceClasspath + listOf(pair.source)
        // Only locked JARs participate in attribution. Text mappings live beside the originals.
        val candidates = if (extension == ".jar") jars else jars.map(pair::originalDirectory).distinct()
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
        val jarsToScan = buildList {
            sdkPair?.source?.takeIf { it.isRegularFile() }?.let { add(it) }
            sdkPair?.sourceClasspath?.filter {
                it.isRegularFile() && it.fileName.toString().startsWith("fabric-api-") && it.fileName.toString().endsWith(".jar")
            }?.forEach { add(it) }
        }
        val meta = if (jarsToScan.isNotEmpty()) readClassMetadataFromJars(jarsToScan) else ClassMetadata.EMPTY
        return parseMappingJoin(interJar, yarnJar, mojangTxt.readText(UTF_8), meta)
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

        /**
         * Reads exact JVM classfile headers (thisClass -> superClass + interfaces) from a JAR
         * with zero external bytecode library dependencies. Supports Java 8..25 classfile constant pools.
         */
        fun readClassHierarchyFromJar(jarPath: Path): Map<String, Set<String>> =
            readClassMetadataFromJar(jarPath).parents

        fun readClassMetadataFromJar(jarPath: Path): ClassMetadata =
            readClassMetadataFromJars(listOf(jarPath))

        /**
         * Reads exact JVM classfile metadata (parents, field types, generic field Signature type args,
         * method return/param types, and SAM interface signatures) from one or more JARs (including
         * nested Fabric JiJ META-INF/jars modules) with zero external bytecode library dependencies.
         */
        fun readClassMetadataFromJars(jarPaths: List<Path>): ClassMetadata {
            val parents = HashMap<String, MutableSet<String>>(8192)
            val methodReturns = HashMap<Triple<String, String, Int>, MutableSet<String>>(65536)
            val methodParams = HashMap<Triple<String, String, Int>, MutableList<List<String>>>(65536)
            val fieldTypes = HashMap<Pair<String, String>, String>(32768)
            val fieldGenericFirstArg = HashMap<Pair<String, String>, String>(4096)
            val samParams = HashMap<String, List<String>>(2048)
            val declaredMethodDescs = HashMap<Pair<String, String>, MutableSet<String>>(65536)

            fun scanZipStream(zis: java.util.zip.ZipInputStream) {
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.endsWith(".class") &&
                        entry.name != "module-info.class" && !entry.name.endsWith("/package-info.class")
                    ) {
                        val bytes = zis.readBytes()
                        runCatching {
                            parseClassFileInfo(
                                DataInputStream(ByteArrayInputStream(bytes)),
                                parents,
                                methodReturns,
                                methodParams,
                                fieldTypes,
                                fieldGenericFirstArg,
                                samParams,
                                declaredMethodDescs,
                            )
                        }
                    }
                }
            }

            for (jarPath in jarPaths) {
                runCatching {
                    JarFile(jarPath.toFile()).use { jf ->
                        val entries = jf.entries()
                        while (entries.hasMoreElements()) {
                            val entry = entries.nextElement()
                            if (entry.isDirectory) continue
                            if (entry.name.startsWith("META-INF/jars/") && entry.name.endsWith(".jar")) {
                                runCatching {
                                    jf.getInputStream(entry).buffered().use { nestedRaw ->
                                        java.util.zip.ZipInputStream(nestedRaw).use { zis -> scanZipStream(zis) }
                                    }
                                }
                                continue
                            }
                            if (!entry.name.endsWith(".class")) continue
                            if (entry.name == "module-info.class" || entry.name.endsWith("/package-info.class")) continue
                            runCatching {
                                jf.getInputStream(entry).buffered().use { raw ->
                                    parseClassFileInfo(
                                        DataInputStream(raw),
                                        parents,
                                        methodReturns,
                                        methodParams,
                                        fieldTypes,
                                        fieldGenericFirstArg,
                                        samParams,
                                        declaredMethodDescs,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            return ClassMetadata(
                parents = parents,
                methodReturnTypes = methodReturns,
                methodParamTypes = methodParams,
                fieldTypes = fieldTypes,
                fieldGenericFirstArg = fieldGenericFirstArg,
                samMethodParams = samParams,
                declaredMethodDescs = declaredMethodDescs,
            )
        }

        private fun skipFully(dis: DataInputStream, count: Int) {
            var remaining = count
            while (remaining > 0) {
                val skipped = dis.skipBytes(remaining)
                if (skipped > 0) {
                    remaining -= skipped
                } else {
                    dis.readByte()
                    remaining--
                }
            }
        }

        fun readTargetClassMethodInvokes(jarPath: Path, ownerSlash: String): Map<Pair<String, String>, Set<String>> {
            val entryName = "$ownerSlash.class"
            return runCatching {
                JarFile(jarPath.toFile()).use { jf ->
                    val entry = jf.getJarEntry(entryName) ?: return emptyMap()
                    val bytes = jf.getInputStream(entry).use { it.readBytes() }
                    readClassMethodInvokes(bytes)
                }
            }.getOrElse { emptyMap() }
        }

        /**
         * Pure zero-dependency JVM bytecode Code-attribute scanner (JVMS 6.5).
         * Returns (methodName, methodDesc) -> set of invoked "Lowner;name(desc)ret" targets.
         */
        fun readClassMethodInvokes(classBytes: ByteArray): Map<Pair<String, String>, Set<String>> {
            val dis = DataInputStream(ByteArrayInputStream(classBytes))
            if (dis.readInt() != 0xCAFEBABE.toInt()) return emptyMap()
            dis.readUnsignedShort() // minor
            dis.readUnsignedShort() // major
            val cpCount = dis.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(cpCount)
            val classNameIdx = IntArray(cpCount)
            val refClassIdx = IntArray(cpCount)
            val refNatIdx = IntArray(cpCount)
            val natNameIdx = IntArray(cpCount)
            val natDescIdx = IntArray(cpCount)
            var i = 1
            while (i < cpCount) {
                when (dis.readUnsignedByte()) {
                    1 -> utf8[i] = dis.readUTF()
                    3, 4 -> skipFully(dis, 4)
                    5, 6 -> {
                        skipFully(dis, 8)
                        i++
                    }
                    7 -> classNameIdx[i] = dis.readUnsignedShort()
                    8, 16, 19, 20 -> skipFully(dis, 2)
                    9, 10, 11 -> {
                        refClassIdx[i] = dis.readUnsignedShort()
                        refNatIdx[i] = dis.readUnsignedShort()
                    }
                    12 -> {
                        natNameIdx[i] = dis.readUnsignedShort()
                        natDescIdx[i] = dis.readUnsignedShort()
                    }
                    15 -> skipFully(dis, 3)
                    17, 18 -> skipFully(dis, 4)
                    else -> return emptyMap()
                }
                i++
            }
            fun resolveInvokeTarget(cpIdx: Int): String? {
                if (cpIdx <= 0 || cpIdx >= cpCount) return null
                val cIdx = refClassIdx[cpIdx]
                val nIdx = refNatIdx[cpIdx]
                if (cIdx <= 0 || cIdx >= cpCount || nIdx <= 0 || nIdx >= cpCount) return null
                val owner = utf8.getOrNull(classNameIdx[cIdx]) ?: return null
                val mName = utf8.getOrNull(natNameIdx[nIdx]) ?: return null
                val mDesc = utf8.getOrNull(natDescIdx[nIdx]) ?: return null
                return "L$owner;$mName$mDesc"
            }

            dis.readUnsignedShort() // access
            dis.readUnsignedShort() // this
            dis.readUnsignedShort() // super
            val ifaceCount = dis.readUnsignedShort()
            skipFully(dis, ifaceCount * 2)

            val fieldCount = dis.readUnsignedShort()
            repeat(fieldCount) {
                skipFully(dis, 6)
                val attrCount = dis.readUnsignedShort()
                repeat(attrCount) {
                    dis.readUnsignedShort()
                    val len = dis.readInt()
                    skipFully(dis, len)
                }
            }

            val result = linkedMapOf<Pair<String, String>, Set<String>>()
            val methodCount = dis.readUnsignedShort()
            repeat(methodCount) {
                dis.readUnsignedShort() // access
                val nameIdx = dis.readUnsignedShort()
                val descIdx = dis.readUnsignedShort()
                val mName = utf8.getOrNull(nameIdx)
                val mDesc = utf8.getOrNull(descIdx)
                val attrCount = dis.readUnsignedShort()
                val invokes = linkedSetOf<String>()
                repeat(attrCount) {
                    val attrNameIdx = dis.readUnsignedShort()
                    val attrLen = dis.readInt()
                    if (utf8.getOrNull(attrNameIdx) == "Code" && attrLen >= 8) {
                        dis.readUnsignedShort() // max_stack
                        dis.readUnsignedShort() // max_locals
                        val codeLen = dis.readInt()
                        if (codeLen >= 0 && 8 + codeLen <= attrLen) {
                            val code = ByteArray(codeLen)
                            dis.readFully(code)
                            scanBytecodeInvokes(code, ::resolveInvokeTarget, invokes)
                            skipFully(dis, attrLen - 8 - codeLen)
                        } else {
                            skipFully(dis, attrLen - 8)
                        }
                    } else {
                        skipFully(dis, attrLen)
                    }
                }
                if (mName != null && mDesc != null) {
                    result[mName to mDesc] = invokes
                }
            }
            return result
        }

        private fun readU2(code: ByteArray, pos: Int): Int =
            ((code[pos].toInt() and 0xFF) shl 8) or (code[pos + 1].toInt() and 0xFF)

        private fun readS4(code: ByteArray, pos: Int): Int =
            ((code[pos].toInt() and 0xFF) shl 24) or
                ((code[pos + 1].toInt() and 0xFF) shl 16) or
                ((code[pos + 2].toInt() and 0xFF) shl 8) or
                (code[pos + 3].toInt() and 0xFF)

        private fun scanBytecodeInvokes(
            code: ByteArray,
            resolveTarget: (Int) -> String?,
            out: MutableSet<String>,
        ) {
            var pc = 0
            val n = code.size
            while (pc < n) {
                val op = code[pc].toInt() and 0xFF
                when (op) {
                    in 0x00..0x0F,
                    in 0x1A..0x35,
                    in 0x3B..0x83,
                    in 0x85..0x98,
                    in 0xAC..0xB1,
                    0xBE, 0xBF,
                    0xC2, 0xC3 -> pc += 1

                    0x10, 0x12,
                    in 0x15..0x19,
                    in 0x36..0x3A,
                    0xA9, 0xBC -> pc += 2

                    0x11, 0x13, 0x14, 0x84,
                    in 0x99..0xA8,
                    in 0xB2..0xB5,
                    0xBB, 0xBD, 0xC0, 0xC1, 0xC6, 0xC7 -> pc += 3

                    0xB6, 0xB7, 0xB8 -> {
                        if (pc + 2 < n) {
                            resolveTarget(readU2(code, pc + 1))?.let { out.add(it) }
                        }
                        pc += 3
                    }

                    0xB9 -> {
                        if (pc + 2 < n) {
                            resolveTarget(readU2(code, pc + 1))?.let { out.add(it) }
                        }
                        pc += 5
                    }

                    0xBA, 0xC8, 0xC9 -> pc += 5
                    0xC5 -> pc += 4

                    0xAA -> {
                        val pad = (4 - ((pc + 1) % 4)) % 4
                        val base = pc + 1 + pad
                        if (base + 12 > n) return
                        val low = readS4(code, base + 4)
                        val high = readS4(code, base + 8)
                        val count = high - low + 1
                        if (count < 0) return
                        pc = base + 12 + count * 4
                    }

                    0xAB -> {
                        val pad = (4 - ((pc + 1) % 4)) % 4
                        val base = pc + 1 + pad
                        if (base + 8 > n) return
                        val npairs = readS4(code, base + 4)
                        if (npairs < 0) return
                        pc = base + 8 + npairs * 8
                    }

                    0xC4 -> {
                        if (pc + 1 >= n) return
                        val sub = code[pc + 1].toInt() and 0xFF
                        pc += if (sub == 0x84) 6 else 4
                    }

                    else -> return
                }
            }
        }

        private fun parseClassFileInfo(
            dis: DataInputStream,
            parentsOut: MutableMap<String, MutableSet<String>>,
            methodReturnsOut: MutableMap<Triple<String, String, Int>, MutableSet<String>>,
            methodParamsOut: MutableMap<Triple<String, String, Int>, MutableList<List<String>>>,
            fieldTypesOut: MutableMap<Pair<String, String>, String>,
            fieldGenericFirstArgOut: MutableMap<Pair<String, String>, String>,
            samParamsOut: MutableMap<String, List<String>>,
            declaredMethodDescsOut: MutableMap<Pair<String, String>, MutableSet<String>>,
        ) {
            if (dis.readInt() != 0xCAFEBABE.toInt()) return
            dis.readUnsignedShort() // minor
            dis.readUnsignedShort() // major
            val cpCount = dis.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(cpCount)
            val classNameIdx = IntArray(cpCount)
            var i = 1
            while (i < cpCount) {
                when (dis.readUnsignedByte()) {
                    1 -> utf8[i] = dis.readUTF()
                    3, 4 -> skipFully(dis, 4)
                    5, 6 -> {
                        skipFully(dis, 8)
                        i++ // Long & Double take two constant pool slots
                    }
                    7 -> classNameIdx[i] = dis.readUnsignedShort()
                    8, 16, 19, 20 -> skipFully(dis, 2)
                    9, 10, 11, 12, 17, 18 -> skipFully(dis, 4)
                    15 -> skipFully(dis, 3)
                    else -> return
                }
                i++
            }
            val classAccess = dis.readUnsignedShort()
            val thisIdx = dis.readUnsignedShort()
            val superIdx = dis.readUnsignedShort()
            val ifaceCount = dis.readUnsignedShort()
            fun resolveClassDot(cpIdx: Int): String? {
                if (cpIdx <= 0 || cpIdx >= cpCount) return null
                val nameIdx = classNameIdx[cpIdx]
                if (nameIdx <= 0 || nameIdx >= cpCount) return null
                return utf8[nameIdx]?.replace('/', '.')?.replace('$', '.')
            }
            val thisDot = resolveClassDot(thisIdx) ?: return
            val clsParents = linkedSetOf<String>()
            resolveClassDot(superIdx)?.takeIf { it != "java.lang.Object" }?.let { clsParents.add(it) }
            repeat(ifaceCount) {
                resolveClassDot(dis.readUnsignedShort())?.let { clsParents.add(it) }
            }
            if (clsParents.isNotEmpty()) {
                parentsOut.getOrPut(thisDot) { linkedSetOf() }.addAll(clsParents)
            }

            // Fields
            val fieldCount = dis.readUnsignedShort()
            repeat(fieldCount) {
                dis.readUnsignedShort() // access_flags
                val nameIdx = dis.readUnsignedShort()
                val descIdx = dis.readUnsignedShort()
                val attrCount = dis.readUnsignedShort()
                var fieldSig: String? = null
                repeat(attrCount) {
                    val attrNameIdx = dis.readUnsignedShort()
                    val attrLen = dis.readInt()
                    if (utf8.getOrNull(attrNameIdx) == "Signature" && attrLen == 2) {
                        fieldSig = utf8.getOrNull(dis.readUnsignedShort())
                    } else {
                        skipFully(dis, attrLen)
                    }
                }
                val fName = utf8.getOrNull(nameIdx)
                val fDesc = utf8.getOrNull(descIdx)
                if (fName != null && fDesc != null) {
                    parseSingleJvmType(fDesc)?.let { ft ->
                        fieldTypesOut[thisDot to fName] = ft
                    }
                    fieldSig?.let { extractFirstGenericClassArg(it) }?.let { argDot ->
                        fieldGenericFirstArgOut[thisDot to fName] = argDot
                    }
                }
            }

            // Methods
            val isInterface = (classAccess and 0x0200) != 0
            val abstractSamCandidates = mutableListOf<List<String>>()
            val methodCount = dis.readUnsignedShort()
            repeat(methodCount) {
                val mAccess = dis.readUnsignedShort()
                val nameIdx = dis.readUnsignedShort()
                val descIdx = dis.readUnsignedShort()
                val attrCount = dis.readUnsignedShort()
                repeat(attrCount) {
                    dis.readUnsignedShort()
                    val attrLen = dis.readInt()
                    skipFully(dis, attrLen)
                }
                val mName = utf8.getOrNull(nameIdx) ?: return@repeat
                val mDesc = utf8.getOrNull(descIdx) ?: return@repeat
                if (mName == "<init>" || mName == "<clinit>") return@repeat
                // Skip JVM synthetic/bridge methods so covariant fluent builders keep their concrete Self return type
                if ((mAccess and 0x1040) != 0) return@repeat
                val params = parseMethodDescParams(mDesc)
                val ret = parseMethodReturnType(mDesc)
                val key = Triple(thisDot, mName, params.size)
                declaredMethodDescsOut.getOrPut(thisDot to mName) { linkedSetOf() }.add(mDesc)
                if (ret != null) {
                    methodReturnsOut.getOrPut(key) { linkedSetOf() }.add(ret)
                }
                methodParamsOut.getOrPut(key) { mutableListOf() }.add(params)

                if (isInterface &&
                    (mAccess and 0x0400) != 0 && // ACC_ABSTRACT
                    (mAccess and 0x0008) == 0 && // !ACC_STATIC
                    mName !in setOf("equals", "hashCode", "toString")
                ) {
                    abstractSamCandidates.add(params)
                }
            }
            if (isInterface && abstractSamCandidates.size == 1) {
                samParamsOut[thisDot] = abstractSamCandidates.single()
            }
        }

        internal fun extractFirstGenericClassArg(sig: String): String? {
            val lt = sig.indexOf('<')
            if (lt < 0 || lt + 2 >= sig.length) return null
            var i = lt + 1
            while (i < sig.length && (sig[i] == '+' || sig[i] == '-')) i++
            if (i >= sig.length || sig[i] != 'L') return null
            val start = i + 1
            var end = start
            while (end < sig.length && sig[end] != ';' && sig[end] != '<') end++
            if (end <= start) return null
            return sig.substring(start, end).replace('/', '.').replace('$', '.')
        }

        internal fun parseSingleJvmType(desc: String): String? {
            if (desc.isEmpty()) return null
            var i = 0
            var dims = 0
            while (i < desc.length && desc[i] == '[') {
                dims++
                i++
            }
            if (i >= desc.length) return null
            val base = when (desc[i]) {
                'V' -> "void"
                'Z' -> "boolean"
                'B' -> "byte"
                'C' -> "char"
                'S' -> "short"
                'I' -> "int"
                'J' -> "long"
                'F' -> "float"
                'D' -> "double"
                'L' -> {
                    val semi = desc.indexOf(';', i + 1)
                    if (semi < 0) return null
                    desc.substring(i + 1, semi).replace('/', '.').replace('$', '.')
                }
                else -> return null
            }
            return base + "[]".repeat(dims)
        }

        internal fun parseMethodReturnType(desc: String): String? {
            val close = desc.indexOf(')')
            if (close < 0 || close + 1 >= desc.length) return null
            return parseSingleJvmType(desc.substring(close + 1))
        }

        internal fun parseMethodDescParams(desc: String): List<String> {
            val open = desc.indexOf('(')
            val close = desc.indexOf(')')
            if (open < 0 || close <= open) return emptyList()
            val body = desc.substring(open + 1, close)
            val params = mutableListOf<String>()
            var i = 0
            while (i < body.length) {
                var dims = 0
                while (i < body.length && body[i] == '[') {
                    dims++
                    i++
                }
                if (i >= body.length) break
                val base = when (body[i]) {
                    'Z' -> { i++; "boolean" }
                    'B' -> { i++; "byte" }
                    'C' -> { i++; "char" }
                    'S' -> { i++; "short" }
                    'I' -> { i++; "int" }
                    'J' -> { i++; "long" }
                    'F' -> { i++; "float" }
                    'D' -> { i++; "double" }
                    'L' -> {
                        val semi = body.indexOf(';', i + 1)
                        if (semi < 0) {
                            i = body.length
                            "java.lang.Object"
                        } else {
                            val cls = body.substring(i + 1, semi).replace('/', '.').replace('$', '.')
                            i = semi + 1
                            cls
                        }
                    }
                    else -> { i++; "java.lang.Object" }
                }
                params.add(base + "[]".repeat(dims))
            }
            return params
        }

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

        internal fun remapDesc(desc: String, fromToTo: Map<String, String>): String {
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

        fun parseMappingJoin(
            interJar: Path,
            yarnJar: Path,
            mojangProguardText: String,
            yarnMeta: ClassMetadata = ClassMetadata.EMPTY,
        ): MappingTables {
            val interTiny = JarFile(interJar.toFile()).use { jf ->
                jf.getInputStream(jf.getJarEntry("mappings/mappings.tiny")).bufferedReader(UTF_8).use { it.readText() }
            }
            val yarnTiny = JarFile(yarnJar.toFile()).use { jf ->
                jf.getInputStream(jf.getJarEntry("mappings/mappings.tiny")).bufferedReader(UTF_8).use { it.readText() }
            }
            return parseMappingJoinFromText(interTiny, yarnTiny, mojangProguardText, yarnMeta.parents, yarnMeta)
        }

        fun parseMappingJoinFromText(
            interTiny: String,
            yarnTiny: String,
            mojangProguardText: String,
            yarnHierarchy: Map<String, Set<String>> = emptyMap(),
            yarnMeta: ClassMetadata = ClassMetadata.EMPTY,
        ): MappingTables {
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

            // 2. Parse Mojang members keyed by (obfOwner, obfName, obfDesc) and (obfOwner, obfName)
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
                    val sp = left.lastIndexOf(' ')
                    if (sp <= 0) continue
                    val mojName = left.substring(sp + 1)
                    obfFieldToMoj[owner to obfMember] = mojName
                }
            }

            // 3. Parse Intermediary Tiny v2 (official -> intermediary)
            val interToObfClass = HashMap<String, String>(16384)
            val interMethodByNameDesc = HashMap<Triple<String, String, String>, Pair<String, String>>(65536)
            val interFieldToObf = HashMap<Pair<String, String>, String>(65536)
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

            val yarnToMojClass = HashMap<String, String>(32768)
            val yarnToMojBinaryClass = HashMap<String, String>(16384)
            val yarnMethodsByOwner = HashMap<String, MutableMap<String, MutableList<MethodSignature>>>(8192)
            val yarnMethodByDesc = HashMap<Triple<String, String, String>, String>(65536)
            val yarnFieldAll = HashMap<Pair<String, String>, MutableSet<String>>(65536)
            val yarnFieldUnique = HashMap<Pair<String, String>, String>(65536)
            val interToYarnClass = HashMap<String, String>(16384)

            for (line in yarnTiny.lineSequence()) {
                if (line.startsWith("c\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 3) {
                        val inter = parts[1]
                        val yarnSlash = parts[2]
                        interToYarnClass[inter] = yarnSlash
                        val obf = interToObfClass[inter] ?: continue
                        val mojSlash = obfToMojClass[obf] ?: continue
                        yarnToMojBinaryClass[yarnSlash] = mojSlash
                        val mojDot = mojSlash.replace('/', '.').replace('$', '.')
                        val yarnRawDot = yarnSlash.replace('/', '.')
                        val yarnNormDot = yarnRawDot.replace('$', '.')
                        yarnToMojClass[yarnRawDot] = mojDot
                        yarnToMojClass[yarnNormDot] = mojDot
                    }
                }
            }

            val interMethodByInterDesc = HashMap<Triple<String, String, String>, Pair<String, String>>(65536)
            for ((k, v) in interMethodByNameDesc) {
                val interDesc = remapDesc(k.third, obfToInterClass)
                interMethodByInterDesc[Triple(k.first, k.second, interDesc)] = v
            }

            var curInter: String? = null
            var curYarnDot: String? = null
            var curObfOwner: String? = null

            for (line in yarnTiny.lineSequence()) {
                if (line.startsWith("c\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 3) {
                        curInter = parts[1]
                        curYarnDot = parts[2].replace('/', '.').replace('$', '.')
                        curObfOwner = interToObfClass[curInter]
                    } else {
                        curInter = null; curYarnDot = null; curObfOwner = null
                    }
                } else if (curInter != null && curYarnDot != null && curObfOwner != null && line.startsWith("\tm\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 5) {
                        val interDesc = parts[2]
                        val interName = parts[3]
                        val yarnName = parts[4]
                        val obfPair = interMethodByInterDesc[Triple(curInter, interName, interDesc)] ?: continue
                        val mojName = obfMethodToMoj[ObfMemberKey(curObfOwner, obfPair.first, obfPair.second)] ?: continue
                        val yarnDesc = remapDesc(interDesc, interToYarnClass)
                        val paramTypes = parseMethodDescParams(yarnDesc)
                        val sig = MethodSignature(curYarnDot, yarnName, yarnDesc, paramTypes.size, paramTypes, mojName)
                        yarnMethodByDesc[Triple(curYarnDot, yarnName, yarnDesc)] = mojName
                        yarnMethodsByOwner
                            .getOrPut(curYarnDot) { mutableMapOf() }
                            .getOrPut(yarnName) { mutableListOf() }
                            .add(sig)
                    }
                } else if (curInter != null && curYarnDot != null && curObfOwner != null && line.startsWith("\tf\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 5) {
                        val interName = parts[3]
                        val yarnName = parts[4]
                        val obfField = interFieldToObf[curInter to interName] ?: continue
                        val mojName = obfFieldToMoj[curObfOwner to obfField] ?: continue
                        yarnFieldAll.getOrPut(curYarnDot to yarnName) { linkedSetOf() }.add(mojName)
                    }
                }
            }

            // 4b. Index unnamed Intermediary methods/fields (e.g. method_52836 in Yarn Mixins) to exact Mojang names
            for ((k, obfPair) in interMethodByInterDesc) {
                val (interOwner, interName, interDesc) = k
                val obfOwner = interToObfClass[interOwner] ?: continue
                val mojName = obfMethodToMoj[ObfMemberKey(obfOwner, obfPair.first, obfPair.second)] ?: continue
                val yarnOwnerDot = (interToYarnClass[interOwner] ?: interOwner).replace('/', '.').replace('$', '.')
                val yarnDesc = remapDesc(interDesc, interToYarnClass)
                val descKey = Triple(yarnOwnerDot, interName, yarnDesc)
                if (descKey !in yarnMethodByDesc) {
                    yarnMethodByDesc[descKey] = mojName
                    val paramTypes = parseMethodDescParams(yarnDesc)
                    val sig = MethodSignature(yarnOwnerDot, interName, yarnDesc, paramTypes.size, paramTypes, mojName)
                    yarnMethodsByOwner
                        .getOrPut(yarnOwnerDot) { mutableMapOf() }
                        .getOrPut(interName) { mutableListOf() }
                        .add(sig)
                }
            }
            for ((k, obfField) in interFieldToObf) {
                val (interOwner, interName) = k
                val obfOwner = interToObfClass[interOwner] ?: continue
                val mojField = obfFieldToMoj[obfOwner to obfField] ?: continue
                val yarnOwnerDot = (interToYarnClass[interOwner] ?: interOwner).replace('/', '.').replace('$', '.')
                yarnFieldAll.putIfAbsent(yarnOwnerDot to interName, linkedSetOf(mojField))
            }

            for ((key, mojNames) in yarnFieldAll) {
                if (mojNames.size == 1) {
                    yarnFieldUnique[key] = mojNames.single()
                }
            }

            val interDotToYarnDot = HashMap<String, String>(interToYarnClass.size)
            for ((interSlash, yarnSlash) in interToYarnClass) {
                interDotToYarnDot[interSlash.replace('/', '.').replace('$', '.')] =
                    yarnSlash.replace('/', '.').replace('$', '.')
            }
            fun remapInterDotType(t: String): String {
                val base = t.removeSuffix("[]")
                val arrSuffix = t.substring(base.length)
                return (interDotToYarnDot[base] ?: base) + arrSuffix
            }

            val mergedReturns = HashMap<Triple<String, String, Int>, MutableSet<String>>(yarnMeta.methodReturnTypes.size + 4096)
            for ((k, v) in yarnMeta.methodReturnTypes) {
                val remappedKey = Triple(remapInterDotType(k.first), k.second, k.third)
                mergedReturns.getOrPut(remappedKey) { linkedSetOf() }.addAll(v.map { remapInterDotType(it) })
            }
            val mergedParams = HashMap<Triple<String, String, Int>, MutableList<List<String>>>(yarnMeta.methodParamTypes.size + 4096)
            for ((k, v) in yarnMeta.methodParamTypes) {
                val remappedKey = Triple(remapInterDotType(k.first), k.second, k.third)
                mergedParams.getOrPut(remappedKey) { mutableListOf() }.addAll(v.map { pl -> pl.map { remapInterDotType(it) } })
            }
            val remappedFieldTypes = HashMap<Pair<String, String>, String>(yarnMeta.fieldTypes.size)
            for ((k, v) in yarnMeta.fieldTypes) {
                remappedFieldTypes[remapInterDotType(k.first) to k.second] = remapInterDotType(v)
            }

            for ((ownerDot, byName) in yarnMethodsByOwner) {
                for ((mName, sigs) in byName) {
                    for (sig in sigs) {
                        val key = Triple(ownerDot, mName, sig.paramCount)
                        parseMethodReturnType(sig.yarnDesc)?.let { ret ->
                            mergedReturns.getOrPut(key) { linkedSetOf() }.add(ret)
                        }
                        if (key !in mergedParams) {
                            mergedParams.getOrPut(key) { mutableListOf() }.add(sig.paramTypesDot)
                        }
                    }
                }
            }

            val nestedByOwner = HashMap<String, MutableMap<String, String>>(4096)
            for (yarnSlash in yarnToMojBinaryClass.keys) {
                val dollar = yarnSlash.lastIndexOf('$')
                if (dollar <= 0 || dollar >= yarnSlash.length - 1) continue
                val outerDot = yarnSlash.substring(0, dollar).replace('/', '.').replace('$', '.')
                val simpleInner = yarnSlash.substring(dollar + 1)
                if (simpleInner.all { it.isDigit() }) continue
                val fullDot = "$outerDot.$simpleInner"
                nestedByOwner.getOrPut(outerDot) { linkedMapOf() }[simpleInner] = fullDot
            }

            val remappedSamParams = HashMap<String, List<String>>(yarnMeta.samMethodParams.size)
            for ((iface, params) in yarnMeta.samMethodParams) {
                remappedSamParams[remapInterDotType(iface)] = params.map { remapInterDotType(it) }
            }
            val remappedFieldGenericFirstArg = HashMap<Pair<String, String>, String>(yarnMeta.fieldGenericFirstArg.size)
            for ((k, v) in yarnMeta.fieldGenericFirstArg) {
                remappedFieldGenericFirstArg[remapInterDotType(k.first) to k.second] = remapInterDotType(v)
            }
            val remappedDeclaredDescs = HashMap<Pair<String, String>, MutableSet<String>>(yarnMeta.declaredMethodDescs.size)
            for ((k, descs) in yarnMeta.declaredMethodDescs) {
                val rk = remapInterDotType(k.first) to k.second
                remappedDeclaredDescs.getOrPut(rk) { linkedSetOf() }.addAll(descs.map { remapDesc(it, interToYarnClass) })
            }

            return MappingTables(
                yarnToMojangClass = yarnToMojClass,
                yarnToMojangBinaryClass = yarnToMojBinaryClass,
                yarnMethodsByOwner = yarnMethodsByOwner,
                yarnMethodByDesc = yarnMethodByDesc,
                yarnFieldUnique = yarnFieldUnique,
                yarnFieldAll = yarnFieldAll,
                yarnClassToParents = yarnHierarchy,
                yarnMethodReturnTypes = mergedReturns,
                yarnMethodParamTypes = mergedParams,
                yarnFieldTypes = remappedFieldTypes,
                yarnFieldGenericFirstArg = remappedFieldGenericFirstArg,
                yarnSamParams = remappedSamParams,
                yarnNestedTypesByOwner = nestedByOwner,
                yarnDeclaredMethodDescs = remappedDeclaredDescs,
                loaded = yarnToMojClass.isNotEmpty(),
            )
        }
    }
}
