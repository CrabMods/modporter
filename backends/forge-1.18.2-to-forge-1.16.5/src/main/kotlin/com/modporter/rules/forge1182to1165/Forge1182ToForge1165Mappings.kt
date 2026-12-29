package com.modporter.rules.forge1182to1165

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/**
 * Strictly-unique reverse Forge 1.18.2 (Official Mojang) -> Forge 1.16.5 (MCP/SRG) mapping tables.
 * Ambiguous reverse rows and semantic non-drop-in classes are explicitly excluded and audited.
 */
internal class Forge1182ToForge1165Mappings private constructor(
    val classRenames: Map<String, String>,
    val fieldRenames: Map<Pair<String, String>, ReverseMember>,
    val methodRenames: Map<MethodKey, ReverseMember>,
    val methodsByOwnerName: Map<Pair<String, String>, List<Pair<String, ReverseMember>>>,
    val excludedEntries: Map<String, ExclusionRecord>,
    val srgFieldByOwner: Map<Pair<String, String>, SrgReverseEntry>,
    val srgFieldById: Map<String, List<SrgReverseEntry>>,
    val srgMethodByOwnerDesc: Map<Triple<String, String, String>, SrgReverseEntry>,
    val srgMethodById: Map<String, List<SrgReverseEntry>>,
) {
    data class ReverseMember(val mcpName: String, val srgName: String)
    data class MethodKey(val owner1182: String, val mojName: String, val desc1182: String)
    data class ExclusionRecord(val kind: String, val symbol: String, val candidates: String, val reason: String)
    data class SrgReverseEntry(
        val owner1182: String,
        val mojName: String,
        val desc1182: String,
        val srg1165: String,
        val mcp1165: String,
    )
    enum class SrgLookupStatus { FOUND, AMBIGUOUS, MISSING }
    data class SrgLookupResult(
        val status: SrgLookupStatus,
        val entry: SrgReverseEntry? = null,
        val candidates: List<String> = emptyList(),
    )

    val allClassRenames: Map<String, String> by lazy {
        buildMap {
            putAll(classRenames)
            putAll(FORGE_REVERSE_CLASS_MOVES)
        }
    }

    /** Check if a 1.18.2 class FQN was explicitly excluded due to ambiguity or semantic divergence. */
    fun classExclusion(fqn1182: String): ExclusionRecord? = excludedEntries[fqn1182]

    /** Check if a 1.18.2 field key was explicitly excluded due to ambiguity. */
    fun fieldExclusion(owner1182: String, mojName: String): ExclusionRecord? =
        excludedEntries["$owner1182#$mojName"]

    /** Check if a 1.18.2 method key was explicitly excluded due to ambiguity. */
    fun methodExclusion(owner1182: String, mojName: String, desc1182: String): ExclusionRecord? =
        excludedEntries["$owner1182#$mojName$desc1182"]

    /** Check if a 1.18.2 field/method/class is a known 1.17/1.18-only feature without a lossless 1.16.5 equivalent. */
    fun unsupportedFeatureReason(fqnOrMember: String): String? = UNSUPPORTED_117_118_FEATURES[fqnOrMember]

    /** True if (owner1182, mojName) has an explicit verified reverse field rename entry. */
    fun hasForgeReverseFieldRename(owner1182: String, mojName: String): Boolean =
        (owner1182 to mojName) in FORGE_REVERSE_FIELD_RENAMES

    /** If [targetName] is the 1.16.5 target of a verified Forge reverse method rename on an ancestor of [owner1182], return the canonical 1.18.2 method name. */
    fun canonicalSourceMethodForTarget(
        owner1182: String,
        targetName: String,
        arity: Int,
        sourceIndex: Forge1182BackportSdkIndex,
    ): String? {
        for (anc in sourceIndex.ancestors(owner1182)) {
            for ((key, mappedTarget) in FORGE_REVERSE_METHOD_RENAMES) {
                if (key.first == anc && key.third == arity && mappedTarget == targetName) {
                    return key.second
                }
            }
        }
        return null
    }

    /** Canonicalize hybrid ScreenEvent$InitGuiEvent names (emitted by 1.16.5->1.18.2 forward ports) to 1.18.2 InitScreenEvent when present in sourceIndex. */
    fun canonicalizeSourceEventOwner(owner: String, sourceIndex: Forge1182BackportSdkIndex): String? {
        if (sourceIndex.resolveBinaryName(owner) != null) return null
        val normalized = owner.replace('.', '$')
        val prefix = "net\$minecraftforge\$client\$event\$ScreenEvent\$InitGuiEvent"
        if (!normalized.startsWith(prefix)) return null
        val suffix = normalized.substring(prefix.length)
        val cand = "net.minecraftforge.client.event.ScreenEvent\$InitScreenEvent$suffix"
        return sourceIndex.resolveBinaryName(cand)
    }

    /** Map a 1.18.2 Mojang class FQN to its unique 1.16.5 MCP FQN if present and verified in targetIndex. */
    fun mapClassName(fqn: String, targetIndex: Forge1182BackportSdkIndex? = null, dotInner: Boolean = false): String? {
        if (fqn in excludedEntries) return null
        val mapped = lookupClassInternal(fqn, targetIndex) ?: return null
        if (targetIndex != null && !targetIndex.hasSourceOrBinary(mapped)) return null
        return if (dotInner) mapped.replace('$', '.') else mapped
    }

    private fun lookupClassInternal(fqn: String, targetIndex: Forge1182BackportSdkIndex?): String? {
        allClassRenames[fqn]?.let { return it }
        // Handle dot-separated inner classes (e.g., Foo.Bar -> Foo$Bar)
        val dotParts = fqn.split('.')
        if (dotParts.size >= 2) {
            var split = dotParts.size - 1
            while (split >= 1) {
                val outerDots = dotParts.subList(0, split).joinToString(".")
                val innerDollar = dotParts.subList(split, dotParts.size).joinToString("$")
                val combined = "$outerDots$$innerDollar"
                if (combined in excludedEntries) return null
                allClassRenames[combined]?.let { return it }
                if (allClassRenames.containsKey(outerDots)) {
                    val mappedOuter = allClassRenames.getValue(outerDots)
                    val candidate = "$mappedOuter$$innerDollar"
                    if (targetIndex == null || targetIndex.has(candidate)) return candidate
                }
                split--
            }
        }
        val dollar = fqn.lastIndexOf('$')
        if (dollar > 0) {
            val outer = fqn.substring(0, dollar)
            val inner = fqn.substring(dollar + 1)
            val mappedOuter = lookupClassInternal(outer, targetIndex) ?: return null
            val candidate = "$mappedOuter$$inner"
            if (targetIndex == null || targetIndex.has(candidate)) return candidate
        }
        return null
    }

    /**
     * Resolve a 1.18.2 field access on [owner1182] to its unique 1.16.5 MCP name.
     * Requires both unique reverse mapping AND presence on mapped owner (or ancestor) in [targetIndex].
     */
    fun mapField(
        owner1182: String,
        mojName: String,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
    ): String? {
        if ("$owner1182#$mojName" in excludedEntries) return null
        val targetOwner = mapClassName(owner1182, targetIndex) ?: owner1182.takeIf { targetIndex.has(it) } ?: return null
        for (anc1182 in sourceIndex.ancestors(owner1182)) {
            if ("$anc1182#$mojName" in excludedEntries) return null
            FORGE_REVERSE_FIELD_RENAMES[anc1182 to mojName]?.let { forgeTarget ->
                if (targetIndex.findField(targetOwner, forgeTarget) != null) return forgeTarget
            }
            val rev = fieldRenames[anc1182 to mojName]
            if (rev != null) {
                val targetName = rev.mcpName.ifEmpty { rev.srgName }
                if (targetName.isNotEmpty() && targetIndex.findField(targetOwner, targetName) != null) {
                    return targetName
                }
            }
            // Stop walking ancestors when the declaring class defines `mojName` and its mapped 1.16.5 target
            // declares the same unchanged field name (e.g. TextComponent.EMPTY vs FormattedText.EMPTY).
            val targetAnc = mapClassName(anc1182, targetIndex) ?: anc1182.takeIf { targetIndex.has(it) }
            if (sourceIndex.declaredFields(anc1182).any { it.name == mojName } &&
                targetAnc != null &&
                targetIndex.declaredFields(targetAnc).any { it.name == mojName }
            ) {
                return null
            }
        }
        return null
    }

    /** Resolve one actual source declaration, then prove the complete mapped JVM signature. */
    fun verifiedMethod(
        owner: String,
        source: Forge1182BackportSdkIndex.Member,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
    ): Forge1182BackportSdkIndex.Member? {
        if (classExclusion(owner) != null) return null
        val targetOwner = mapClassName(owner, targetIndex) ?: owner.takeIf(targetIndex::has) ?: return null
        val desc = mapJvmMethodDescriptor(source.desc, targetIndex).first ?: return null
        val names = linkedSetOf<String>()
        for (ancestor in sourceIndex.ancestors(owner)) {
            if (methodExclusion(ancestor, source.name, source.desc) != null) return null
            methodRenames[MethodKey(ancestor, source.name, source.desc)]?.let {
                names += it.mcpName.ifEmpty { it.srgName }
            }
            val rule = FORGE_REVERSE_METHOD_RENAMES[Triple(ancestor, source.name, source.arity)]
            if (rule != null && sourceIndex.declaredMethods(ancestor).singleOrNull {
                    it.name == source.name && it.arity == source.arity
                }?.desc == source.desc) names += rule
        }
        val name = if (names.isEmpty()) source.name else names.singleOrNull() ?: return null
        val candidates = if (name == "<init>" || name == "<clinit>") {
            targetIndex.declaredMethods(targetOwner).filter { it.name == name }
        } else targetIndex.findMethodsByName(targetOwner, name)
        return mostSpecific(candidates.filter { it.desc == desc && it.isStatic == source.isStatic }, targetIndex)
    }

    // A declaration inherited through an override is not another callable overload.
    // Unrelated declaring owners and incompatible return types remain ambiguous.
    private fun mostSpecific(
        candidates: List<Forge1182BackportSdkIndex.Member>,
        index: Forge1182BackportSdkIndex,
    ): Forge1182BackportSdkIndex.Member? {
        fun reference(desc: String) = desc.removePrefix("L").removeSuffix(";").replace('/', '.')
        return candidates.singleOrNull { member ->
            candidates.all { other ->
                member === other || (member.params == other.params && member.isStatic == other.isStatic &&
                    member.owner != other.owner && index.isSubtype(member.owner, other.owner) &&
                    (member.returnType == other.returnType ||
                        (member.returnType.startsWith("L") && other.returnType.startsWith("L") &&
                            index.isSubtype(reference(member.returnType), reference(other.returnType)))))
            }
        }
    }

    /** A target spelling needs a unique, explicit reverse relationship in addition to bytecode. */
    fun selectorTarget(
        owner: String, name: String, desc: String,
        sourceIndex: Forge1182BackportSdkIndex, targetIndex: Forge1182BackportSdkIndex,
    ): Forge1182BackportSdkIndex.Member? {
        val declared = name == "<init>" || name == "<clinit>"
        val sources = if (declared) sourceIndex.declaredMethods(owner).filter { it.name == name }
            else sourceIndex.findMethodsByName(owner, name)
        if (sources.isNotEmpty()) {
            val source = sources.singleOrNull { it.desc == desc } ?: return null
            return verifiedMethod(owner, source, sourceIndex, targetIndex)
        }
        if (declared) return null
        val matches = sourceIndex.ancestors(owner).flatMap(sourceIndex::declaredMethods).filter { method ->
            val reverse = methodRenames[MethodKey(method.owner, method.name, method.desc)]
            (reverse != null && reverse.mcpName.ifEmpty { reverse.srgName } == name) ||
                FORGE_REVERSE_METHOD_RENAMES[Triple(method.owner, method.name, method.arity)] == name
        }.filter { mapJvmMethodDescriptor(it.desc, targetIndex).first == desc }
        val source = matches.singleOrNull() ?: return null
        return verifiedMethod(owner, source, sourceIndex, targetIndex)?.takeIf { it.name == name && it.desc == desc }
    }

    fun mapMethodByArity(
        owner1182: String,
        mojName: String,
        arity: Int,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        paramTypeHints: List<String?>? = null,
        projectSubtypeCheck: ((String, String) -> Boolean)? = null,
    ): String? {
        val candidates = sourceIndex.findMethodByArity(owner1182, mojName, arity)
        val source = mostSpecific(candidates.filter { method ->
            paramTypeHints == null || descriptorMatchesHints(method.desc, paramTypeHints, sourceIndex, projectSubtypeCheck)
        }, sourceIndex) ?: return null
        val target = verifiedMethod(owner1182, source, sourceIndex, targetIndex) ?: return null
        // Unknown trailing hints cannot prove fixed arity on the ordinary overload path.
        if (source.isVarArgs && paramTypeHints != null && paramTypeHints.lastOrNull() == null && !target.isVarArgs) return null
        return target.name
    }

    internal fun descriptorMatchesHints(
        desc: String,
        hints: List<String?>,
        sourceIndex: Forge1182BackportSdkIndex,
        projectSubtypeCheck: ((String, String) -> Boolean)? = null,
    ): Boolean {
        val params = descriptorParamTypes(desc)
        if (params.size != hints.size) return false
        for (i in params.indices) {
            val hint = hints[i] ?: continue
            val param = params[i]
            if (!hintMatchesParam(hint, param, sourceIndex, projectSubtypeCheck)) return false
        }
        return true
    }

    internal enum class ObjectVararg { DIRECT_ARRAY, EXPANDED, UNKNOWN }

    internal fun singleObjectVararg(
        method: Forge1182BackportSdkIndex.Member,
        hints: List<String?>,
        sourceIndex: Forge1182BackportSdkIndex,
        projectSubtypeCheck: (String, String) -> Boolean,
    ): ObjectVararg? {
        if (!method.isVarArgs || hints.size != method.arity) return null
        val params = descriptorParamTypes(method.desc)
        if (params.lastOrNull() != "java.lang.Object[]") return null
        for (i in 0 until params.lastIndex) {
            val hint = hints[i] ?: return null
            if (!hintMatchesParam(hint, params[i], sourceIndex, projectSubtypeCheck)) return null
        }
        return when (val last = hints.last()) {
            null -> ObjectVararg.UNKNOWN
            "<lambda>", "void" -> null
            "<null>" -> ObjectVararg.DIRECT_ARRAY
            else -> if (isObjectArray(last)) ObjectVararg.DIRECT_ARRAY else ObjectVararg.EXPANDED
        }
    }

    // int[] is one Object, whereas int[][] and String[] are both Object[].
    private fun isObjectArray(hint: String) =
        hint.endsWith("[]") && hint.removeSuffix("[]") !in primitives

    private val primitives = setOf("boolean", "byte", "char", "short", "int", "long", "float", "double")

    private fun hintMatchesParam(
        hint: String,
        param: String,
        sourceIndex: Forge1182BackportSdkIndex,
        projectSubtypeCheck: ((String, String) -> Boolean)? = null,
    ): Boolean {
        if (hint == "<null>") return param !in primitives
        if (hint == "<lambda>") {
            if (param in primitives || param.endsWith("[]")) return false
            val info = sourceIndex.resolveBinaryName(param)?.let { sourceIndex.classes[it] }
            if (info != null) return info.isInterface
            return param.startsWith("java.util.function.") || param == "java.lang.Runnable" || param == "java.util.Comparator"
        }
        if (hint == param) return true
        if (param == "java.lang.Object[]") return isObjectArray(hint)
        // Numeric primitive widening
        if (hint in primitives && param in primitives) {
            return when (hint) {
                "byte" -> param in setOf("short", "int", "long", "float", "double")
                "short", "char" -> param in setOf("int", "long", "float", "double")
                "int" -> param in setOf("long", "float", "double")
                "long" -> param in setOf("float", "double")
                "float" -> param == "double"
                else -> false
            }
        }
        // An array parameter is not a scalar overload. Expanded varargs need separate proof.
        if (param.endsWith("[]") && !hint.endsWith("[]")) return false
        // Simple-name hint (from MethodDeclaration overrides)
        if ('.' !in hint && hint !in primitives) {
            val paramSimple = param.substringAfterLast('.').substringAfterLast('$')
            if (hint == paramSimple) return true
            return false
        }
        // Reference subtype check against 1.18.2 SDK + whole-project subclass hierarchy
        if (param == "java.lang.Object" && hint !in primitives) return true
        val hintBin = sourceIndex.resolveBinaryName(hint) ?: hint
        val paramBin = sourceIndex.resolveBinaryName(param) ?: param
        if (hintBin == paramBin) return true
        if (sourceIndex.isSubtype(hintBin, paramBin)) return true
        if (projectSubtypeCheck != null && projectSubtypeCheck(hintBin, paramBin)) return true
        return false
    }

    private fun descriptorParamTypes(desc: String): List<String> {
        val end = desc.indexOf(')')
        if (!desc.startsWith("(") || end < 0) return emptyList()
        val out = mutableListOf<String>()
        var i = 1
        var arrayDims = 0
        while (i < end) {
            when (val ch = desc[i]) {
                '[' -> {
                    arrayDims++
                    i++
                }
                'L' -> {
                    val semi = desc.indexOf(';', i)
                    if (semi < 0) break
                    val fqn = desc.substring(i + 1, semi).replace('/', '.')
                    out += fqn + "[]".repeat(arrayDims)
                    arrayDims = 0
                    i = semi + 1
                }
                else -> {
                    val prim = when (ch) {
                        'Z' -> "boolean"
                        'B' -> "byte"
                        'C' -> "char"
                        'S' -> "short"
                        'I' -> "int"
                        'J' -> "long"
                        'F' -> "float"
                        'D' -> "double"
                        else -> ch.toString()
                    }
                    out += prim + "[]".repeat(arrayDims)
                    arrayDims = 0
                    i++
                }
            }
        }
        return out
    }

    /**
     * Unambiguous arity-independent method rename lookup (used for MethodReferenceExpr).
     * Requires one source declaration and one exact target descriptor.
     */
    fun mapMethodAnyArity(
        owner1182: String,
        mojName: String,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
    ): String? {
        val source = mostSpecific(sourceIndex.findMethodsByName(owner1182, mojName), sourceIndex) ?: return null
        return verifiedMethod(owner1182, source, sourceIndex, targetIndex)?.name
    }

    /** Strictly 1-to-1 reverse package relocations for wildcard imports (never ambiguous merged packages). */
    fun mapWildcardPackage(pkg1182: String): String? = WILDCARD_REVERSE_PACKAGE_MOVES[pkg1182]

    /** Lookup a 1.18.2 SRG field (`f_XXXXX_`) to its unique 1.16.5 SRG (`field_XXXXX_y`) entry. */
    fun lookupSrgField(
        srg1182: String,
        owner1182: String?,
        sourceIndex: Forge1182BackportSdkIndex,
    ): SrgLookupResult {
        if (owner1182 != null) {
            for (anc in sourceIndex.ancestors(owner1182)) {
                val excl = excludedEntries["$anc#$srg1182"]
                if (excl != null) {
                    return SrgLookupResult(SrgLookupStatus.AMBIGUOUS, candidates = excl.candidates.split(','))
                }
                srgFieldByOwner[anc to srg1182]?.let { return SrgLookupResult(SrgLookupStatus.FOUND, it) }
            }
        }
        val list = srgFieldById[srg1182].orEmpty()
        if (list.isEmpty()) return SrgLookupResult(SrgLookupStatus.MISSING)
        val distinct = list.map { it.srg1165 }.distinct()
        return if (distinct.size == 1) {
            SrgLookupResult(SrgLookupStatus.FOUND, list.first())
        } else {
            SrgLookupResult(SrgLookupStatus.AMBIGUOUS, candidates = distinct)
        }
    }

    /** Lookup a 1.18.2 SRG method (`m_XXXXX_`) to its unique 1.16.5 SRG (`func_XXXXX_y`) entry. */
    fun lookupSrgMethod(
        srg1182: String,
        owner1182: String?,
        desc1182: String?,
        sourceIndex: Forge1182BackportSdkIndex,
    ): SrgLookupResult {
        if (owner1182 != null && desc1182 != null) {
            for (anc in sourceIndex.ancestors(owner1182)) {
                val excl = excludedEntries["$anc#$srg1182$desc1182"]
                if (excl != null) {
                    return SrgLookupResult(SrgLookupStatus.AMBIGUOUS, candidates = excl.candidates.split(','))
                }
                srgMethodByOwnerDesc[Triple(anc, srg1182, desc1182)]?.let {
                    return SrgLookupResult(SrgLookupStatus.FOUND, it)
                }
            }
        }
        val list = srgMethodById[srg1182].orEmpty()
        if (owner1182 != null && list.isNotEmpty()) {
            val ancs = sourceIndex.ancestors(owner1182).toSet()
            val ownerFiltered = list.filter { it.owner1182 in ancs }
            if (ownerFiltered.isNotEmpty()) {
                val distinct = ownerFiltered.map { it.srg1165 }.distinct()
                return if (distinct.size == 1) {
                    SrgLookupResult(SrgLookupStatus.FOUND, ownerFiltered.first())
                } else {
                    SrgLookupResult(SrgLookupStatus.AMBIGUOUS, candidates = distinct)
                }
            }
        }
        if (list.isEmpty()) return SrgLookupResult(SrgLookupStatus.MISSING)
        val distinct = list.map { it.srg1165 }.distinct()
        return if (distinct.size == 1) {
            SrgLookupResult(SrgLookupStatus.FOUND, list.first())
        } else {
            SrgLookupResult(SrgLookupStatus.AMBIGUOUS, candidates = distinct)
        }
    }

    /**
     * Map a 1.18.2 JVM method descriptor (e.g. `(Lcom/mojang/blaze3d/vertex/PoseStack;)V`) to 1.16.5.
     * Returns `(mappedDesc, null)` on success or `(null, errorReason)` if any class is missing/ambiguous/1.17+.
     */
    fun mapJvmMethodDescriptor(desc: String, targetIndex: Forge1182BackportSdkIndex): Pair<String?, String?> {
        val end = desc.indexOf(')')
        if (!desc.startsWith("(") || end < 0) {
            return null to "[NON_LOSSLESS_FEATURE] malformed JVM method descriptor '$desc'"
        }
        val sb = StringBuilder()
        var i = 0
        while (i < desc.length) {
            val ch = desc[i]
            if (ch == 'L') {
                val semi = desc.indexOf(';', i)
                if (semi < 0) return null to "[NON_LOSSLESS_FEATURE] unterminated class token in descriptor '$desc'"
                val internal = desc.substring(i + 1, semi)
                val fqn1182 = internal.replace('/', '.')
                val unsupported = unsupportedFeatureReason(fqn1182)
                if (unsupported != null) {
                    return null to "[NON_LOSSLESS_FEATURE] descriptor references 1.17/1.18-only class '$fqn1182': $unsupported"
                }
                val excl = classExclusion(fqn1182)
                if (excl != null) {
                    return null to "[AMBIGUOUS_TARGET] descriptor references ambiguous class '$fqn1182' (${excl.reason})"
                }
                val mapped = mapClassName(fqn1182, targetIndex, dotInner = false)
                if (mapped != null) {
                    sb.append('L').append(mapped.replace('.', '/')).append(';')
                } else if (targetIndex.has(fqn1182) || !(fqn1182.startsWith("net.minecraft.") || fqn1182.startsWith("net.minecraftforge.") || fqn1182.startsWith("com.mojang."))) {
                    sb.append('L').append(internal).append(';')
                } else {
                    return null to "[MISSING_TARGET_SDK] descriptor references class '$fqn1182' missing from 1.16.5 target SDK"
                }
                i = semi + 1
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString() to null
    }

    private fun descriptorParamSimples(desc: String): List<String> {
        val end = desc.indexOf(')')
        if (!desc.startsWith("(") || end < 0) return emptyList()
        val out = mutableListOf<String>()
        var i = 1
        var arrayDims = 0
        while (i < end) {
            when (val ch = desc[i]) {
                '[' -> {
                    arrayDims++
                    i++
                }
                'L' -> {
                    val semi = desc.indexOf(';', i)
                    if (semi < 0) break
                    val raw = desc.substring(i + 1, semi)
                    val simple = raw.substringAfterLast('/').substringAfterLast('$')
                    out += simple + "[]".repeat(arrayDims)
                    arrayDims = 0
                    i = semi + 1
                }
                else -> {
                    val prim = when (ch) {
                        'Z' -> "boolean"
                        'B' -> "byte"
                        'C' -> "char"
                        'S' -> "short"
                        'I' -> "int"
                        'J' -> "long"
                        'F' -> "float"
                        'D' -> "double"
                        else -> ch.toString()
                    }
                    out += prim + "[]".repeat(arrayDims)
                    arrayDims = 0
                    i++
                }
            }
        }
        return out
    }

    companion object {
        private const val PREFIX = "/routes/forge1182to1165"
        val INSTANCE: Forge1182ToForge1165Mappings by lazy { load() }

        /** Unambiguous 1-to-1 reverse package relocations (merged 1.18.2 packages like material/animal/protocol.game are strictly excluded). */
        internal val WILDCARD_REVERSE_PACKAGE_MOVES = mapOf(
            "net.minecraft.advancements.critereon" to "net.minecraft.advancements.criterion",
            "net.minecraft.world.level.block" to "net.minecraft.block",
            "net.minecraft.client.gui.screens" to "net.minecraft.client.gui.screen",
            "net.minecraft.client.gui.screens.inventory" to "net.minecraft.client.gui.screen.inventory",
            "net.minecraft.client.gui.components" to "net.minecraft.client.gui.widget",
            "net.minecraft.client.model" to "net.minecraft.client.renderer.entity.model",
            "net.minecraft.client.resources.model" to "net.minecraft.client.renderer.model",
            "net.minecraft.world.entity" to "net.minecraft.entity",
            "net.minecraft.world.entity.ai.attributes" to "net.minecraft.entity.ai.attributes",
            "net.minecraft.world.entity.ai.brain" to "net.minecraft.entity.ai.brain",
            "net.minecraft.world.entity.ai.behavior" to "net.minecraft.entity.ai.brain.task",
            "net.minecraft.world.entity.ai.goal" to "net.minecraft.entity.ai.goal",
            "net.minecraft.world.entity.item" to "net.minecraft.entity.item",
            "net.minecraft.world.entity.npc" to "net.minecraft.entity.merchant.villager",
            "net.minecraft.world.entity.monster" to "net.minecraft.entity.monster",
            "net.minecraft.world.entity.player" to "net.minecraft.entity.player",
            "net.minecraft.world.entity.projectile" to "net.minecraft.entity.projectile",
            "net.minecraft.world.inventory" to "net.minecraft.inventory.container",
            "net.minecraft.world.item" to "net.minecraft.item",
            "net.minecraft.world.item.crafting" to "net.minecraft.item.crafting",
            "net.minecraft.world.level.storage.loot" to "net.minecraft.loot",
            "net.minecraft.core.particles" to "net.minecraft.particles",
            "net.minecraft.world.effect" to "net.minecraft.potion",
            "net.minecraft.world.level.block.state" to "net.minecraft.state",
            "net.minecraft.world.level.block.state.properties" to "net.minecraft.state.properties",
            "net.minecraft.world.level.block.entity" to "net.minecraft.tileentity",
            "net.minecraft.world.phys.shapes" to "net.minecraft.util.math.shapes",
            "com.mojang.math" to "net.minecraft.util.math.vector",
            "net.minecraft.network.chat" to "net.minecraft.util.text",
            "net.minecraft.world.level" to "net.minecraft.world",
            "net.minecraft.world.level.biome" to "net.minecraft.world.biome",
            "net.minecraft.world.level.levelgen" to "net.minecraft.world.gen",
            "net.minecraft.world.level.levelgen.feature" to "net.minecraft.world.gen.feature",
            "net.minecraft.world.level.levelgen.structure" to "net.minecraft.world.gen.feature.structure",
            "net.minecraft.world.level.levelgen.structure.templatesystem" to "net.minecraft.world.gen.feature.template",
            "net.minecraft.server.level" to "net.minecraft.world.server",
            "net.minecraft.world.level.saveddata" to "net.minecraft.world.storage",
            "net.minecraftforge.network" to "net.minecraftforge.fml.network",
            "net.minecraftforge.network.simple" to "net.minecraftforge.fml.network.simple",
            "net.minecraftforge.server" to "net.minecraftforge.fml.server",
        )

        /** Verified, uniquely invertible Forge API class relocations from 1.18.2 -> 1.16.5. */
        internal val FORGE_REVERSE_CLASS_MOVES = mapOf(
            "net.minecraft.MethodsReturnNonnullByDefault" to "mcp.MethodsReturnNonnullByDefault",
            "net.minecraftforge.event.entity.EntityTeleportEvent" to "net.minecraftforge.event.entity.living.EntityTeleportEvent",
            "net.minecraftforge.fml.javafmlmod.AutomaticEventSubscriber" to "net.minecraftforge.fml.AutomaticEventSubscriber",
            "net.minecraftforge.internal.BrandingControl" to "net.minecraftforge.fml.BrandingControl",
            "net.minecraftforge.logging.CrashReportExtender" to "net.minecraftforge.fml.CrashReportExtender",
            "net.minecraftforge.data.loading.DatagenModLoader" to "net.minecraftforge.fml.DatagenModLoader",
            "net.minecraftforge.common.ForgeI18n" to "net.minecraftforge.fml.ForgeI18n",
            "net.minecraftforge.common.util.LogicalSidedProvider" to "net.minecraftforge.fml.LogicalSidedProvider",
            "net.minecraftforge.common.util.MavenVersionStringHelper" to "net.minecraftforge.fml.MavenVersionStringHelper",
            "net.minecraftforge.registries.RegistryObject" to "net.minecraftforge.fml.RegistryObject",
            "net.minecraftforge.internal.TextComponentMessageFormatHandler" to "net.minecraftforge.fml.TextComponentMessageFormatHandler",
            "net.minecraftforge.client.loading.ClientModLoader" to "net.minecraftforge.fml.client.ClientModLoader",
            "net.minecraftforge.client.ConfigGuiHandler" to "net.minecraftforge.fml.client.ConfigGuiHandler",
            "net.minecraftforge.client.loading.EarlyLoaderGUI" to "net.minecraftforge.fml.client.EarlyLoaderGUI",
            "net.minecraftforge.client.ExtendedServerListData" to "net.minecraftforge.fml.client.ExtendedServerListData",
            "net.minecraftforge.client.gui.GuiUtils" to "net.minecraftforge.fml.client.gui.GuiUtils",
            "net.minecraftforge.client.gui.LoadingErrorScreen" to "net.minecraftforge.fml.client.gui.screen.LoadingErrorScreen",
            "net.minecraftforge.client.gui.ModListScreen" to "net.minecraftforge.fml.client.gui.screen.ModListScreen",
            "net.minecraftforge.client.gui.widget.ExtendedButton" to "net.minecraftforge.fml.client.gui.widget.ExtendedButton",
            "net.minecraftforge.client.gui.widget.ModListWidget" to "net.minecraftforge.fml.client.gui.widget.ModListWidget",
            "net.minecraftforge.client.gui.widget.Slider" to "net.minecraftforge.fml.client.gui.widget.Slider",
            "net.minecraftforge.client.gui.widget.UnicodeGlyphButton" to "net.minecraftforge.fml.client.gui.widget.UnicodeGlyphButton",
            "net.minecraftforge.client.ClientRegistry" to "net.minecraftforge.fml.client.registry.ClientRegistry",
            "net.minecraftforge.network.PlayMessages" to "net.minecraftforge.fml.network.FMLPlayMessages",
            "net.minecraftforge.network.PlayMessages${'$'}SpawnEntity" to "net.minecraftforge.fml.network.FMLPlayMessages${'$'}SpawnEntity",
            "net.minecraftforge.network.PlayMessages${'$'}OpenContainer" to "net.minecraftforge.fml.network.FMLPlayMessages${'$'}OpenContainer",
            "net.minecraftforge.network.NetworkConstants" to "net.minecraftforge.fml.network.FMLNetworkConstants",
            "net.minecraftforge.server.ServerLifecycleHooks" to "net.minecraftforge.fml.server.ServerLifecycleHooks",
            "net.minecraftforge.fml.util.CertificateHelper" to "net.minecraftforge.fml.common.CertificateHelper",
            "net.minecraftforge.fml.util.EnhancedRuntimeException" to "net.minecraftforge.fml.common.EnhancedRuntimeException",
            "net.minecraftforge.fml.util.LoaderException" to "net.minecraftforge.fml.common.LoaderException",
            "net.minecraftforge.fml.util.LoaderExceptionModCrash" to "net.minecraftforge.fml.common.LoaderExceptionModCrash",
            "net.minecraftforge.fml.util.ObfuscationReflectionHelper" to "net.minecraftforge.fml.common.ObfuscationReflectionHelper",
            "net.minecraftforge.entity.IEntityAdditionalSpawnData" to "net.minecraftforge.fml.common.registry.IEntityAdditionalSpawnData",
            "net.minecraftforge.fml.util.thread.EffectiveSide" to "net.minecraftforge.fml.common.thread.EffectiveSide",
            "net.minecraftforge.fml.util.thread.SidedThreadGroup" to "net.minecraftforge.fml.common.thread.SidedThreadGroup",
            "net.minecraftforge.fml.util.thread.SidedThreadGroups" to "net.minecraftforge.fml.common.thread.SidedThreadGroups",
            "net.minecraftforge.forge.event.lifecycle.GatherDataEvent" to "net.minecraftforge.fml.event.lifecycle.GatherDataEvent",
            "net.minecraftforge.fml.event.IModBusEvent" to "net.minecraftforge.fml.event.lifecycle.IModBusEvent",
            "net.minecraftforge.event.server.ServerLifecycleEvent" to "net.minecraftforge.fml.event.server.ServerLifecycleEvent",
            "net.minecraftforge.event.server.ServerAboutToStartEvent" to "net.minecraftforge.fml.event.server.FMLServerAboutToStartEvent",
            "net.minecraftforge.event.server.ServerStartingEvent" to "net.minecraftforge.fml.event.server.FMLServerStartingEvent",
            "net.minecraftforge.event.server.ServerStartedEvent" to "net.minecraftforge.fml.event.server.FMLServerStartedEvent",
            "net.minecraftforge.event.server.ServerStoppingEvent" to "net.minecraftforge.fml.event.server.FMLServerStoppingEvent",
            "net.minecraftforge.event.server.ServerStoppedEvent" to "net.minecraftforge.fml.event.server.FMLServerStoppedEvent",
            "net.minecraftforge.network.ConnectionType" to "net.minecraftforge.fml.network.ConnectionType",
            "net.minecraftforge.network.IContainerFactory" to "net.minecraftforge.fml.network.IContainerFactory",
            "net.minecraftforge.network.ICustomPacket" to "net.minecraftforge.fml.network.ICustomPacket",
            "net.minecraftforge.network.NetworkDirection" to "net.minecraftforge.fml.network.NetworkDirection",
            "net.minecraftforge.network.NetworkEvent" to "net.minecraftforge.fml.network.NetworkEvent",
            "net.minecraftforge.network.NetworkHooks" to "net.minecraftforge.fml.network.NetworkHooks",
            "net.minecraftforge.network.NetworkInitialization" to "net.minecraftforge.fml.network.NetworkInitialization",
            "net.minecraftforge.network.NetworkInstance" to "net.minecraftforge.fml.network.NetworkInstance",
            "net.minecraftforge.network.NetworkRegistry" to "net.minecraftforge.fml.network.NetworkRegistry",
            "net.minecraftforge.network.PacketDistributor" to "net.minecraftforge.fml.network.PacketDistributor",
            "net.minecraftforge.network.event.EventNetworkChannel" to "net.minecraftforge.fml.network.event.EventNetworkChannel",
            "net.minecraftforge.network.simple.IndexedMessageCodec" to "net.minecraftforge.fml.network.simple.IndexedMessageCodec",
            "net.minecraftforge.network.simple.SimpleChannel" to "net.minecraftforge.fml.network.simple.SimpleChannel",
            "net.minecraftforge.resource.DelegatingResourcePack" to "net.minecraftforge.fml.packs.DelegatingResourcePack",
            "net.minecraftforge.resource.ResourcePackLoader" to "net.minecraftforge.fml.packs.ResourcePackLoader",
            "net.minecraftforge.server.loading.ServerModLoader" to "net.minecraftforge.fml.server.ServerModLoader",
            "net.minecraftforge.network.filters.CommandTreeCleaner" to "net.minecraftforge.network.CommandTreeCleaner",
            "net.minecraftforge.network.filters.ForgeConnectionNetworkFilter" to "net.minecraftforge.network.ForgeConnectionNetworkFilter",
            "net.minecraftforge.network.filters.NetworkFilters" to "net.minecraftforge.network.NetworkFilters",
            "net.minecraftforge.network.filters.VanillaConnectionNetworkFilter" to "net.minecraftforge.network.VanillaConnectionNetworkFilter",
            "net.minecraftforge.network.filters.VanillaPacketFilter" to "net.minecraftforge.network.VanillaPacketFilter",
            "net.minecraftforge.network.filters.VanillaPacketSplitter" to "net.minecraftforge.network.VanillaPacketSplitter",
            "net.minecraftforge.server.permission.handler.DefaultPermissionHandler" to "net.minecraftforge.server.permission.DefaultPermissionHandler",
            "net.minecraftforge.server.permission.handler.IPermissionHandler" to "net.minecraftforge.server.permission.IPermissionHandler",
            "net.minecraftforge.client.event.ScreenOpenEvent" to "net.minecraftforge.client.event.GuiOpenEvent",
            "net.minecraftforge.client.event.ScreenEvent" to "net.minecraftforge.client.event.GuiScreenEvent",
            "net.minecraftforge.client.event.ScreenEvent${'$'}InitScreenEvent" to "net.minecraftforge.client.event.GuiScreenEvent${'$'}InitGuiEvent",
            "net.minecraftforge.client.event.ScreenEvent${'$'}InitScreenEvent${'$'}Pre" to "net.minecraftforge.client.event.GuiScreenEvent${'$'}InitGuiEvent${'$'}Pre",
            "net.minecraftforge.client.event.ScreenEvent${'$'}InitScreenEvent${'$'}Post" to "net.minecraftforge.client.event.GuiScreenEvent${'$'}InitGuiEvent${'$'}Post",
            "net.minecraftforge.client.event.RenderGameOverlayEvent${'$'}PreLayer" to "net.minecraftforge.client.event.RenderGameOverlayEvent${'$'}Pre",
            "net.minecraftforge.client.event.RenderGameOverlayEvent${'$'}PostLayer" to "net.minecraftforge.client.event.RenderGameOverlayEvent${'$'}Post",
            "net.minecraftforge.client.event.ContainerScreenEvent" to "net.minecraftforge.client.event.GuiContainerEvent",
            "net.minecraftforge.client.event.RenderLevelLastEvent" to "net.minecraftforge.client.event.RenderWorldLastEvent",
            "net.minecraftforge.client.event.MovementInputUpdateEvent" to "net.minecraftforge.client.event.InputUpdateEvent",
            "net.minecraftforge.client.event.FOVModifierEvent" to "net.minecraftforge.client.event.FOVUpdateEvent",
            "net.minecraftforge.client.event.EntityViewRenderEvent${'$'}FieldOfView" to "net.minecraftforge.client.event.EntityViewRenderEvent${'$'}FOVModifier",
            "net.minecraftforge.client.extensions.IForgeKeyMapping" to "net.minecraftforge.client.extensions.IForgeKeybinding",
            "net.minecraftforge.client.extensions.IForgeVertexConsumer" to "net.minecraftforge.client.extensions.IForgeVertexBuilder",
            "net.minecraftforge.client.model.ForgeModelBakery" to "net.minecraftforge.client.model.ModelLoader",
            "net.minecraftforge.common.extensions.IForgeMenuType" to "net.minecraftforge.common.extensions.IForgeContainerType",
            "net.minecraftforge.common.extensions.IForgeBlockEntity" to "net.minecraftforge.common.extensions.IForgeTileEntity",
            "net.minecraftforge.fml.event.config.ModConfigEvent" to "net.minecraftforge.fml.config.ModConfig${'$'}ModConfigEvent",
            "net.minecraftforge.fml.event.config.ModConfigEvent${'$'}Loading" to "net.minecraftforge.fml.config.ModConfig${'$'}Loading",
            "net.minecraftforge.fml.event.config.ModConfigEvent${'$'}Reloading" to "net.minecraftforge.fml.config.ModConfig${'$'}Reloading",
            "net.minecraftforge.client.event.DrawSelectionEvent" to "net.minecraftforge.client.event.DrawHighlightEvent",
            "net.minecraftforge.client.model.CompositeModelState" to "net.minecraftforge.client.model.ModelTransformComposition",
            "net.minecraftforge.common.world.MobSpawnSettingsBuilder" to "net.minecraftforge.common.world.MobSpawnInfoBuilder",
            "net.minecraftforge.network.HandshakeHandler" to "net.minecraftforge.fml.network.FMLHandshakeHandler",
            "net.minecraftforge.network.HandshakeHandler${'$'}HandshakeConsumer" to "net.minecraftforge.fml.network.FMLHandshakeHandler${'$'}HandshakeConsumer",
            "net.minecraftforge.common.world.ForgeWorldPreset" to "net.minecraftforge.common.world.ForgeWorldType",
            "net.minecraftforge.common.world.ForgeWorldPreset${'$'}IChunkGeneratorFactory" to "net.minecraftforge.common.world.ForgeWorldType${'$'}IChunkGeneratorFactory",
            "net.minecraftforge.common.world.ForgeWorldPreset${'$'}IBasicChunkGeneratorFactory" to "net.minecraftforge.common.world.ForgeWorldType${'$'}IBasicChunkGeneratorFactory",
        )

        /** Verified strictly 1-to-1 Forge/MC field renames absent from Mojmap/MCP CSV reverse diffs. */
        internal val FORGE_REVERSE_FIELD_RENAMES = mapOf(
            ("net.minecraftforge.registries.ForgeRegistries" to "BLOCK_ENTITIES") to "TILE_ENTITIES",
            ("net.minecraftforge.registries.ForgeRegistries" to "MOB_EFFECTS") to "POTIONS",
            ("net.minecraftforge.registries.ForgeRegistries" to "MENU_TYPES") to "CONTAINERS",
            ("net.minecraft.network.chat.CommonComponents" to "GUI_BACK") to "BACK",
            ("net.minecraft.network.chat.CommonComponents" to "GUI_YES") to "YES",
            ("net.minecraft.network.chat.CommonComponents" to "GUI_NO") to "NO",
            ("net.minecraft.network.chat.CommonComponents" to "GUI_CANCEL") to "CANCEL",
            ("net.minecraft.network.chat.CommonComponents" to "GUI_DONE") to "DONE",
            ("net.minecraft.network.chat.CommonComponents" to "GUI_PROCEED") to "PROCEED",
            ("net.minecraft.client.Options" to "keyShift") to "keySneak",
            ("net.minecraft.world.level.block.Blocks" to "DIRT_PATH") to "GRASS_PATH",
            ("net.minecraft.world.level.levelgen.feature.StructureFeature" to "FORTRESS") to "NETHER_BRIDGE",
            ("net.minecraft.server.MinecraftServer" to "playerDataStorage") to "playerDataManager",
            ("net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher" to "font") to "fontRenderer",
            ("net.minecraft.world.entity.ai.control.LookControl" to "hasWanted") to "isLooking",
            ("net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen" to "doRenderEffects") to "hasActivePotionEffects",
        )

        /** Verified strictly 1-to-1 Forge/MC API method renames absent from Mojmap/MCP CSV reverse diffs (each validated in targetIndex). */
        internal val FORGE_REVERSE_METHOD_RENAMES = mapOf(
            Triple("net.minecraftforge.common.extensions.IForgeBlock", "isValidSpawn", 5) to "canCreatureSpawn",
            Triple("net.minecraftforge.common.extensions.IForgeBlockState", "isValidSpawn", 4) to "canCreatureSpawn",
            Triple("net.minecraftforge.common.extensions.IForgeBlock", "getFriction", 4) to "getSlipperiness",
            Triple("net.minecraftforge.common.extensions.IForgeBlockState", "getFriction", 3) to "getSlipperiness",
            Triple("net.minecraftforge.common.extensions.IForgeBlockState", "canRedstoneConnectTo", 3) to "canConnectRedstone",
            Triple("net.minecraftforge.common.extensions.IForgeBlock", "getLightEmission", 3) to "getLightValue",
            Triple("net.minecraftforge.common.extensions.IForgeBlockState", "getLightEmission", 2) to "getLightValue",
            Triple("net.minecraftforge.common.extensions.IForgeBlock", "getCloneItemStack", 5) to "getPickBlock",
            Triple("net.minecraftforge.common.extensions.IForgeBlockState", "getCloneItemStack", 4) to "getPickBlock",
            Triple("net.minecraftforge.common.extensions.IForgeBlock", "onDestroyedByPlayer", 6) to "removedByPlayer",
            Triple("net.minecraftforge.common.extensions.IForgeBlockState", "onDestroyedByPlayer", 5) to "removedByPlayer",
            Triple("net.minecraftforge.common.extensions.IForgeBlockState", "hasBlockEntity", 0) to "hasTileEntity",
            Triple("net.minecraft.client.gui.screens.inventory.AbstractContainerScreen", "containerTick", 0) to "tick",
            Triple("net.minecraft.server.level.ServerPlayer", "getLevel", 0) to "getServerWorld",
            Triple("net.minecraft.world.entity.Entity", "getLevel", 0) to "getEntityWorld",
            Triple("net.minecraft.world.entity.Entity", "discard", 0) to "remove",
            Triple("net.minecraftforge.client.extensions.IForgeBakedModel", "getParticleIcon", 1) to "getParticleTexture",
            Triple("net.minecraftforge.client.MinecraftForgeClient", "getRenderType", 0) to "getRenderLayer",
            Triple("net.minecraftforge.client.event.ScreenOpenEvent", "getScreen", 0) to "getGui",
            Triple("net.minecraftforge.client.event.ScreenOpenEvent", "setScreen", 1) to "setGui",
            Triple("net.minecraftforge.client.event.ScreenEvent", "getScreen", 0) to "getGui",
            Triple("net.minecraftforge.client.event.ScreenEvent${'$'}DrawScreenEvent", "getPoseStack", 0) to "getMatrixStack",
            Triple("net.minecraftforge.client.event.ScreenEvent${'$'}DrawScreenEvent", "getPartialTicks", 0) to "getRenderPartialTicks",
            Triple("net.minecraftforge.client.event.ScreenEvent${'$'}BackgroundDrawnEvent", "getPoseStack", 0) to "getMatrixStack",
            Triple("net.minecraftforge.client.event.ScreenEvent${'$'}InitScreenEvent", "getListenersList", 0) to "getWidgetList",
            Triple("net.minecraftforge.client.event.ScreenEvent${'$'}InitScreenEvent", "addListener", 1) to "addWidget",
            Triple("net.minecraftforge.client.event.ScreenEvent${'$'}InitScreenEvent", "removeListener", 1) to "removeWidget",
            Triple("net.minecraftforge.client.event.RenderGameOverlayEvent${'$'}PreLayer", "getOverlay", 0) to "getType",
            Triple("net.minecraftforge.client.event.RenderGameOverlayEvent${'$'}PostLayer", "getOverlay", 0) to "getType",
            Triple("net.minecraftforge.client.event.ContainerScreenEvent", "getContainerScreen", 0) to "getGuiContainer",
            Triple("net.minecraftforge.client.event.ContainerScreenEvent${'$'}DrawBackground", "getPoseStack", 0) to "getMatrixStack",
            Triple("net.minecraftforge.client.event.ContainerScreenEvent${'$'}DrawForeground", "getPoseStack", 0) to "getMatrixStack",
            Triple("net.minecraftforge.client.event.RenderLevelLastEvent", "getPartialTick", 0) to "getPartialTicks",
            Triple("net.minecraftforge.client.event.RenderLevelLastEvent", "getPoseStack", 0) to "getMatrixStack",
            Triple("net.minecraftforge.client.event.TextureStitchEvent", "getAtlas", 0) to "getMap",
            Triple("net.minecraftforge.client.event.EntityViewRenderEvent", "getCamera", 0) to "getInfo",
            Triple("net.minecraftforge.client.event.EntityViewRenderEvent${'$'}RenderFogEvent", "getMode", 0) to "getType",
            Triple("net.minecraftforge.client.event.DrawSelectionEvent", "getCamera", 0) to "getInfo",
            Triple("net.minecraftforge.client.event.DrawSelectionEvent", "getPoseStack", 0) to "getMatrix",
            Triple("net.minecraftforge.client.event.DrawSelectionEvent", "getMultiBufferSource", 0) to "getBuffers",
            Triple("net.minecraftforge.client.ForgeHooksClient", "getDefaultWorldPreset", 0) to "getDefaultWorldType",
            Triple("net.minecraftforge.client.ForgeHooksClient", "getPresetEditor", 2) to "getBiomeGeneratorTypeScreenFactory",
            Triple("net.minecraftforge.client.ForgeHooksClient", "hasPresetEditor", 1) to "hasBiomeGeneratorSettingsOptionsScreen",
            Triple("net.minecraftforge.client.ForgeHooksClient", "getWorldPresetFromGenerator", 1) to "getBiomeGeneratorTypeFromGenerator",
            Triple("net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties", "dynamicShape", 0) to "variableOpacity",
            Triple("net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties", "randomTicks", 0) to "tickRandomly",
            Triple("net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties", "noOcclusion", 0) to "notSolid",
            Triple("net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties", "noCollission", 0) to "doesNotBlockMovement",
            Triple("net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties", "strength", 1) to "hardnessAndResistance",
            Triple("net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties", "strength", 2) to "hardnessAndResistance",
            Triple("net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties", "lightLevel", 1) to "setLightLevel",
            Triple("net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties", "copy", 1) to "from",
            Triple("net.minecraft.world.level.block.entity.BlockEntityType${'$'}Builder", "of", 2) to "create",
            Triple("net.minecraft.client.Minecraft", "setScreen", 1) to "displayGuiScreen",
            Triple("net.minecraft.client.Minecraft", "isLocalServer", 0) to "isSingleplayer",
            Triple("net.minecraft.client.Minecraft", "updateTitle", 0) to "updateWindowTitle",
            Triple("net.minecraft.client.Camera", "getPosition", 0) to "getProjectedView",
            Triple("net.minecraft.world.entity.ai.control.LookControl", "isHasWanted", 0) to "getIsLooking",
            Triple("net.minecraft.client.renderer.entity.ItemRenderer", "getModel", 3) to "getItemModelWithOverrides",
            Triple("net.minecraft.client.renderer.blockentity.BlockEntityRenderer", "shouldRenderOffScreen", 1) to "isGlobalRenderer",
            Triple("net.minecraft.client.gui.screens.recipebook.RecipeBookComponent", "initVisuals", 1) to "initSearchBar",
            Triple("net.minecraft.client.gui.screens.Screen", "addRenderableWidget", 1) to "addButton",
            Triple("net.minecraft.client.gui.screens.Screen", "renderComponentTooltip", 4) to "func_243308_b",
            Triple("net.minecraft.client.gui.components.AbstractWidget", "isHoveredOrFocused", 0) to "isHovered",
            Triple("net.minecraft.client.KeyMapping", "getTranslatedKeyMessage", 0) to "getBoundKeyLocalizedText",
            Triple("net.minecraft.util.StringRepresentable", "getSerializedName", 0) to "getString",
            Triple("net.minecraft.core.Direction", "get2DDataValue", 0) to "getHorizontalIndex",
            Triple("net.minecraft.world.BossEvent", "setProgress", 1) to "setPercent",
            Triple("net.minecraft.world.entity.LivingEntity", "hasLineOfSight", 1) to "canSee",
            Triple("net.minecraft.world.entity.LivingEntity", "getMobType", 0) to "getCreatureAttribute",
            Triple("net.minecraft.world.entity.Mob", "getEquipmentSlotForItem", 1) to "getSlotForItemStack",
            Triple("net.minecraft.world.entity.Entity", "isCurrentlyGlowing", 0) to "isGlowing",
            Triple("net.minecraft.world.entity.Entity", "canChangeDimensions", 0) to "isNonBoss",
            Triple("net.minecraft.world.entity.Entity", "is", 1) to "isEntityEqual",
            Triple("net.minecraft.world.item.enchantment.Enchantment", "isTradeable", 0) to "canVillagerTrade",
            Triple("net.minecraft.world.item.crafting.Ingredient", "isEmpty", 0) to "hasNoMatchingItems",
            Triple("net.minecraft.client.renderer.block.BlockRenderDispatcher", "renderSingleBlock", 5) to "renderBlock",
            Triple("net.minecraft.client.renderer.block.BlockRenderDispatcher", "renderSingleBlock", 6) to "renderBlock",
            Triple("net.minecraft.world.item.Item", "getDescriptionId", 0) to "getTranslationKey",
            Triple("com.mojang.blaze3d.platform.InputConstants", "getKey", 2) to "getInputByCode",
            Triple("com.mojang.blaze3d.platform.Window", "setIcon", 2) to "setWindowIcon",
            Triple("net.minecraft.world.item.MapItem", "getSavedData", 2) to "getMapData",
            Triple("net.minecraft.world.item.crafting.ShapedRecipe", "itemStackFromJson", 1) to "deserializeItem",
            Triple("net.minecraft.world.item.ItemUtils", "startUsingInstantly", 3) to "useDrink",
            Triple("net.minecraft.nbt.DoubleTag", "valueOf", 1) to "of",
            Triple("net.minecraft.nbt.FloatTag", "valueOf", 1) to "of",
            Triple("net.minecraft.nbt.IntTag", "valueOf", 1) to "of",
            Triple("net.minecraft.nbt.LongTag", "valueOf", 1) to "of",
            Triple("net.minecraft.nbt.ShortTag", "valueOf", 1) to "of",
            Triple("net.minecraft.nbt.ByteTag", "valueOf", 1) to "of",
            Triple("net.minecraft.nbt.StringTag", "valueOf", 1) to "of",
        )

        /** 1.17/1.18-only Minecraft classes/APIs that have no lossless 1.16.5 equivalent. */
        internal val UNSUPPORTED_117_118_FEATURES = mapOf(
            "net.minecraft.tags.TagKey" to "1.18.2 TagKey API has no lossless drop-in equivalent in 1.16.5 ITag/ITag.INamedTag",
            "net.minecraft.core.Holder" to "1.18.2 Holder<T> registry indirection does not exist in Minecraft 1.16.5",
            "net.minecraft.core.HolderSet" to "1.18.2 HolderSet<T> registry indirection does not exist in Minecraft 1.16.5",
            "net.minecraft.world.entity.animal.axolotl.Axolotl" to "Axolotl entity was added in Minecraft 1.17",
            "net.minecraft.world.entity.animal.goat.Goat" to "Goat entity was added in Minecraft 1.17",
            "net.minecraft.world.entity.GlowSquid" to "Glow Squid entity was added in Minecraft 1.17",
            "net.minecraft.world.level.block.PowderSnowBlock" to "Powder Snow was added in Minecraft 1.17",
            "net.minecraft.world.level.block.LightningRodBlock" to "Lightning Rod was added in Minecraft 1.17",
            "net.minecraft.world.level.block.PointedDripstoneBlock" to "Pointed Dripstone was added in Minecraft 1.17",
            "net.minecraft.world.level.block.SculkSensorBlock" to "Sculk Sensor was added in Minecraft 1.17",
            "net.minecraft.world.level.block.CandleBlock" to "Candles were added in Minecraft 1.17",
            "net.minecraft.world.item.SpyglassItem" to "Spyglass was added in Minecraft 1.17",
            "net.minecraft.world.item.BundleItem" to "Bundle was added in Minecraft 1.17",
            "net.minecraft.world.level.LevelHeightAccessor" to "1.17/1.18 variable/negative world height API (minBuildHeight/maxBuildHeight) does not exist in 1.16.5",
            "net.minecraftforge.common.ToolAction" to "1.18.2 ToolAction capability API cannot be losslessly inverted to 1.16.5 ToolType",
            "net.minecraft.world.inventory.tooltip.TooltipComponent" to "1.17+ custom TooltipComponent API does not exist in Minecraft 1.16.5",
            "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent" to "1.17+ custom ClientTooltipComponent API does not exist in Minecraft 1.16.5",
            "net.minecraft.client.model.geom.ModelLayerLocation" to "1.17+ ModelLayerLocation / LayerDefinition model baking API does not exist in Minecraft 1.16.5",
            "net.minecraft.client.model.geom.builders.LayerDefinition" to "1.17+ LayerDefinition model builder API does not exist in Minecraft 1.16.5",
            "net.minecraft.client.model.geom.builders.MeshDefinition" to "1.17+ MeshDefinition model builder API does not exist in Minecraft 1.16.5",
            "net.minecraft.client.model.geom.builders.PartDefinition" to "1.17+ PartDefinition model builder API does not exist in Minecraft 1.16.5",
            "net.minecraft.client.model.geom.builders.CubeListBuilder" to "1.17+ CubeListBuilder model builder API does not exist in Minecraft 1.16.5",
            "net.minecraft.client.model.geom.PartPose" to "1.17+ PartPose model builder API does not exist in Minecraft 1.16.5",
            "net.minecraft.client.model.geom.builders.CubeDeformation" to "1.17+ CubeDeformation model builder API does not exist in Minecraft 1.16.5",
            "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider" to "1.17+ BlockEntityRendererProvider context API has no drop-in equivalent in 1.16.5 TileEntityRendererDispatcher",
            "net.minecraftforge.client.event.EntityRenderersEvent${'$'}RegisterLayerDefinitions" to "1.17+ EntityRenderersEvent.RegisterLayerDefinitions has no equivalent in Forge 1.16.5",
            "net.minecraft.client.gui.components.CycleButton" to "1.17+ CycleButton widget API does not exist in Minecraft 1.16.5",
            "net.minecraftforge.common.capabilities.RegisterCapabilitiesEvent" to "1.18.2 RegisterCapabilitiesEvent has no drop-in equivalent in Forge 1.16.5 (CapabilityManager.INSTANCE.register with IStorage)",
            "net.minecraftforge.common.capabilities.CapabilityToken" to "1.18.2 CapabilityToken<T> has no drop-in equivalent in Forge 1.16.5 (@CapabilityInject)",
            "net.minecraft.client.renderer.ShaderInstance" to "1.17+ Blaze3D Core Shader API (ShaderInstance) does not exist in Minecraft 1.16.5",
            "net.minecraftforge.client.event.RegisterShadersEvent" to "1.17+ Forge RegisterShadersEvent does not exist in Forge 1.16.5",
            "net.minecraft.client.renderer.RenderStateShard${'$'}ShaderStateShard" to "1.17+ Blaze3D ShaderStateShard does not exist in Minecraft 1.16.5",
            "net.minecraft.world.level.material.FogType" to "1.17+ FogType enum (including powder snow fog) does not exist in Minecraft 1.16.5",
        )

        /** 1.17/1.18-only ParticleTypes constants verified absent from Minecraft 1.16.5 SDK. */
        internal val UNSUPPORTED_117_118_PARTICLE_TYPES = setOf(
            "BLOCK_MARKER",
            "DRIPPING_DRIPSTONE_LAVA",
            "DRIPPING_DRIPSTONE_WATER",
            "DUST_COLOR_TRANSITION",
            "ELECTRIC_SPARK",
            "FALLING_DRIPSTONE_LAVA",
            "FALLING_DRIPSTONE_WATER",
            "FALLING_SPORE_BLOSSOM",
            "GLOW",
            "GLOW_SQUID_INK",
            "SCRAPE",
            "SMALL_FLAME",
            "SNOWFLAKE",
            "SPORE_BLOSSOM_AIR",
            "VIBRATION",
            "WAX_OFF",
            "WAX_ON",
        )

        /** 1.17/1.18-only vanilla resource/block/item/entity IDs checked in data & asset JSON. */
        internal val UNSUPPORTED_117_118_RESOURCE_IDS = setOf(
            "minecraft:deepslate",
            "minecraft:cobbled_deepslate",
            "minecraft:deepslate_iron_ore",
            "minecraft:deepslate_gold_ore",
            "minecraft:deepslate_diamond_ore",
            "minecraft:deepslate_copper_ore",
            "minecraft:copper_ore",
            "minecraft:copper_ingot",
            "minecraft:copper_block",
            "minecraft:raw_iron",
            "minecraft:raw_gold",
            "minecraft:raw_copper",
            "minecraft:amethyst_shard",
            "minecraft:amethyst_block",
            "minecraft:budding_amethyst",
            "minecraft:tuff",
            "minecraft:calcite",
            "minecraft:dripstone_block",
            "minecraft:pointed_dripstone",
            "minecraft:moss_block",
            "minecraft:spore_blossom",
            "minecraft:glow_lichen",
            "minecraft:powder_snow",
            "minecraft:lightning_rod",
            "minecraft:tinted_glass",
            "minecraft:spyglass",
            "minecraft:bundle",
            "minecraft:axolotl",
            "minecraft:goat",
            "minecraft:glow_squid",
            "minecraft:sculk_sensor",
        )

        private fun readLines(resource: String, gzipped: Boolean): Sequence<String> {
            val stream = requireNotNull(Forge1182ToForge1165Mappings::class.java.getResourceAsStream("$PREFIX/$resource")) {
                "Missing mapping resource $PREFIX/$resource"
            }
            val unwrapped = if (gzipped) GZIPInputStream(stream) else stream
            return BufferedReader(InputStreamReader(unwrapped, StandardCharsets.UTF_8)).lineSequence()
        }

        private fun load(): Forge1182ToForge1165Mappings {
            val classes = HashMap<String, String>(8192)
            readLines("class-renames.tsv", gzipped = false).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 2) classes[parts[0]] = parts[1]
            }
            val fields = HashMap<Pair<String, String>, ReverseMember>(32768)
            readLines("field-renames.tsv.gz", gzipped = true).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 4) {
                    fields[parts[0] to parts[1]] = ReverseMember(parts[2], parts[3])
                }
            }
            val methods = HashMap<MethodKey, ReverseMember>(65536)
            val byOwnerName = HashMap<Pair<String, String>, MutableList<Pair<String, ReverseMember>>>(32768)
            readLines("method-renames.tsv.gz", gzipped = true).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 6) {
                    val key = MethodKey(parts[0], parts[1], parts[4])
                    val rev = ReverseMember(parts[3], parts[5])
                    methods[key] = rev
                    byOwnerName.getOrPut(parts[0] to parts[1]) { mutableListOf() } += parts[4] to rev
                }
            }
            val exclusions = HashMap<String, ExclusionRecord>(64)
            readLines("ambiguous-exclusions.tsv", gzipped = false).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 4) {
                    val kind = parts[0]
                    // Only block on real MCP/class/SRG-reverse ambiguities; historical 1.16.5 SRG-only multiplicity
                    // does not make a unique 1.16.5 MCP snapshot source name ambiguous.
                    if (kind != "METHOD_SRG_CONFLICT" && kind != "FIELD_SRG_CONFLICT") {
                        exclusions[parts[1]] = ExclusionRecord(kind, parts[1], parts[2], parts[3])
                    }
                }
            }
            val srgFieldByOwner = HashMap<Pair<String, String>, SrgReverseEntry>(32768)
            val srgFieldById = HashMap<String, MutableList<SrgReverseEntry>>(32768)
            val srgMethodByOwnerDesc = HashMap<Triple<String, String, String>, SrgReverseEntry>(65536)
            val srgMethodById = HashMap<String, MutableList<SrgReverseEntry>>(65536)
            readLines("srg-1182-to-1165.tsv.gz", gzipped = true).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                when {
                    parts[0] == "F" && parts.size >= 6 -> {
                        val entry = SrgReverseEntry(parts[2], parts[3], "", parts[4], parts[5])
                        srgFieldByOwner[parts[2] to parts[1]] = entry
                        srgFieldById.getOrPut(parts[1]) { mutableListOf() } += entry
                    }
                    parts[0] == "M" && parts.size >= 7 -> {
                        val entry = SrgReverseEntry(parts[2], parts[3], parts[4], parts[5], parts[6])
                        srgMethodByOwnerDesc[Triple(parts[2], parts[1], parts[4])] = entry
                        srgMethodById.getOrPut(parts[1]) { mutableListOf() } += entry
                    }
                }
            }
            return Forge1182ToForge1165Mappings(
                classes,
                fields,
                methods,
                byOwnerName,
                exclusions,
                srgFieldByOwner,
                srgFieldById,
                srgMethodByOwnerDesc,
                srgMethodById,
            )
        }
    }
}
