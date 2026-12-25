package com.modporter.rules.fabric1211to2612

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.util.jar.JarFile
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Shared, exact Tiny v2 (Intermediary + Yarn 1.21.1) <-> Mojang ProGuard 1.21.1 mapping join,
 * plus verified Official 1.21.1 -> unobfuscated Fabric 26.1.2 class/package renames.
 *
 * All member lookups fail closed on ambiguity: `(owner, yarnName, arity)` only returns a target
 * when every matching overload maps to the exact same official member name.
 */
internal class Fabric2612Mappings(
    val yarnToOfficialClass: Map<String, String>,
    val yarnToOfficialClassInternal: Map<String, String>,
    val yarnToOfficialFieldByOwner: Map<Pair<String, String>, String>,
    val yarnToOfficialFieldByOwnerDesc: Map<Triple<String, String, String>, String>,
    val yarnToOfficialMethodByOwnerArity: Map<Triple<String, String, Int>, String>,
    val yarnToOfficialMethodByOwnerDesc: Map<Triple<String, String, String>, String>,
    val yarnFieldTypeByOwner: Map<Pair<String, String>, String> = emptyMap(),
    val yarnMethodReturnTypeByOwnerArity: Map<Triple<String, String, Int>, String> = emptyMap(),
    val yarnMethodOverloadsByOwnerArity: Map<Triple<String, String, Int>, List<Pair<List<String>, String>>> = emptyMap(),
    val yarnVarargsMethodByOwner: Map<Pair<String, String>, Pair<Int, String>> = emptyMap(),
) {
    val isLoaded: Boolean get() = yarnToOfficialClass.isNotEmpty()

    fun lookupField(
        ownerFqn: String,
        yarnFieldName: String,
        parentsOf: (String) -> Iterable<String>,
    ): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(ownerFqn.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val hit = yarnToOfficialFieldByOwner[cur to yarnFieldName]
            if (hit == AMBIGUOUS) return null
            if (hit != null) return hit
            for (parent in parentsOf(cur)) queue.add(parent.replace('$', '.'))
        }
        return null
    }

    fun lookupFieldType(
        ownerFqn: String,
        yarnFieldName: String,
        parentsOf: (String) -> Iterable<String>,
    ): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(ownerFqn.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val hit = yarnFieldTypeByOwner[cur to yarnFieldName]
            if (hit == AMBIGUOUS) return null
            if (hit != null) return hit
            for (parent in parentsOf(cur)) queue.add(parent.replace('$', '.'))
        }
        return null
    }

    fun lookupMethodReturnType(
        ownerFqn: String,
        yarnMethodName: String,
        arity: Int,
        parentsOf: (String) -> Iterable<String>,
    ): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(ownerFqn.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val hit = yarnMethodReturnTypeByOwnerArity[Triple(cur, yarnMethodName, arity)]
            if (hit == AMBIGUOUS) return null
            if (hit != null) return hit
            for (parent in parentsOf(cur)) queue.add(parent.replace('$', '.'))
        }
        return null
    }

    fun lookupMethod(
        ownerFqn: String,
        yarnMethodName: String,
        arity: Int,
        parentsOf: (String) -> Iterable<String>,
    ): String? = lookupMethod(ownerFqn, yarnMethodName, arity, parentsOf, emptyList(), null)

    fun lookupMethod(
        ownerFqn: String,
        yarnMethodName: String,
        arity: Int,
        parentsOf: (String) -> Iterable<String>,
        argTypes: List<String?>,
        isSubtypeOf: ((String, String) -> Boolean)? = null,
    ): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        val hierarchyOrder = mutableListOf<String>()
        queue.add(ownerFqn.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            hierarchyOrder.add(cur)
            val key = Triple(cur, yarnMethodName, arity)
            val hit = yarnToOfficialMethodByOwnerArity[key]
            val overloads = yarnMethodOverloadsByOwnerArity[key].orEmpty()
            val hasArgTypes = argTypes.size == arity && argTypes.any { it != null }
            if (overloads.isNotEmpty() && hasArgTypes) {
                val compatible = overloads.filter { (params, _) ->
                    params.size == arity && params.indices.all { i ->
                        val actual = argTypes[i] ?: return@all true
                        isArgCompatible(actual, params[i], isSubtypeOf)
                    }
                }
                if (compatible.isNotEmpty()) {
                    val names = compatible.map { it.second }.distinct()
                    return if (names.size == 1) names.single() else null
                }
                // None of cur's declared overloads accept argTypes; continue walking superclasses
                // (e.g. ServerPlayerEntity declares an unrelated 1-arg overload while Entity declares setOnGround(boolean)).
            } else {
                if (hit == AMBIGUOUS) return null
                if (hit != null) return hit
            }
            for (parent in parentsOf(cur)) queue.add(parent.replace('$', '.'))
        }
        // Fail-closed varargs fallback when no fixed-arity overload matched anywhere in the hierarchy
        for (cur in hierarchyOrder) {
            val va = yarnVarargsMethodByOwner[cur to yarnMethodName] ?: continue
            if (va.second == AMBIGUOUS) return null
            if (arity >= va.first) return va.second
        }
        return null
    }

    private fun isArgCompatible(
        actualRaw: String,
        paramRaw: String,
        isSubtypeOf: ((String, String) -> Boolean)?,
    ): Boolean {
        val actual = Fabric2612AstResolver.stripGenerics(actualRaw).replace('$', '.')
        val param = Fabric2612AstResolver.stripGenerics(paramRaw).replace('$', '.')
        if (actual == param) return true
        val actualNorm = yarnToOfficialClass[actual] ?: actual
        val paramNorm = yarnToOfficialClass[param] ?: param
        if (actualNorm == paramNorm) return true
        if (actual == "<null>" || actual.startsWith("<typevar>:")) return param !in PRIMITIVE_TYPES
        if (param == "java.lang.Object") return true
        if (BOXING_MAP[actual] == param || BOXING_MAP[param] == actual) return true
        if (actual in WIDENING_ORDER && param in WIDENING_ORDER &&
            WIDENING_ORDER.indexOf(actual) <= WIDENING_ORDER.indexOf(param)
        ) return true
        if (isSubtypeOf != null && isSubtypeOf(actual, param)) return true
        return false
    }

    fun lookupFieldExact(yarnOwnerInternal: String, yarnFieldName: String, yarnDesc: String): String? =
        yarnToOfficialFieldByOwnerDesc[Triple(yarnOwnerInternal, yarnFieldName, yarnDesc)]

    fun lookupMethodExact(yarnOwnerInternal: String, yarnMethodName: String, yarnDesc: String): String? =
        yarnToOfficialMethodByOwnerDesc[Triple(yarnOwnerInternal, yarnMethodName, yarnDesc)]

    fun dotToYarnInternal(fqnDot: String): String {
        val slash = fqnDot.replace('.', '/')
        if (slash in yarnToOfficialClassInternal) return slash
        // Handle inner classes (e.g. a/b/Outer.Inner -> a/b/Outer$Inner)
        var cur = slash
        while (true) {
            val lastSlash = cur.lastIndexOf('/')
            if (lastSlash <= 0) break
            cur = cur.substring(0, lastSlash) + '$' + cur.substring(lastSlash + 1)
            if (cur in yarnToOfficialClassInternal) return cur
        }
        return slash
    }

    fun lookupMethodExactWithSuper(
        yarnOwnerDot: String,
        yarnMethodName: String,
        yarnDesc: String,
        parentsOf: (String) -> Iterable<String>,
    ): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(yarnOwnerDot.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val internal = dotToYarnInternal(cur)
            val hit = yarnToOfficialMethodByOwnerDesc[Triple(internal, yarnMethodName, yarnDesc)]
            if (hit != null) return hit
            for (parent in parentsOf(cur)) queue.add(parent.replace('$', '.'))
        }
        return null
    }

    fun lookupFieldExactWithSuper(
        yarnOwnerDot: String,
        yarnFieldName: String,
        yarnDesc: String,
        parentsOf: (String) -> Iterable<String>,
    ): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(yarnOwnerDot.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val internal = dotToYarnInternal(cur)
            val hit = yarnToOfficialFieldByOwnerDesc[Triple(internal, yarnFieldName, yarnDesc)]
            if (hit != null) return hit
            for (parent in parentsOf(cur)) queue.add(parent.replace('$', '.'))
        }
        return null
    }

    fun lookupMethodNameUnambiguous(
        yarnOwnerDot: String,
        yarnMethodName: String,
        parentsOf: (String) -> Iterable<String>,
    ): String? {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(yarnOwnerDot.replace('$', '.'))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val matches = yarnToOfficialMethodByOwnerArity.entries
                .filter { it.key.first == cur && it.key.second == yarnMethodName }
                .map { it.value }
            if (matches.isNotEmpty()) {
                if (matches.any { it == AMBIGUOUS }) return null
                val distinct = matches.distinct()
                return if (distinct.size == 1) distinct.single() else null
            }
            for (parent in parentsOf(cur)) queue.add(parent.replace('$', '.'))
        }
        return null
    }

    /**
     * Remaps a Yarn 1.21.1 Mixin target/method/accessor/invoker string literal to Official 1.21.1
     * using exact Tiny v2 <-> ProGuard joins (fails closed on overload ambiguity).
     */
    fun remapMixinTargetString(
        raw: String,
        mixinTargetsDot: Set<String>,
        isAccessor: Boolean,
        isMethodAttr: Boolean,
        parentsOf: (String) -> Iterable<String>,
        fallbackClassInternal: Map<String, String> = emptyMap(),
    ): String {
        fun mapCls(clsInternal: String): String =
            yarnToOfficialClassInternal[clsInternal] ?: fallbackClassInternal[clsInternal] ?: clsInternal

        fun mapDesc(desc: String): String = remapInternalDescriptor(desc, ::mapCls)

        // 1. Full JVM method reference: Lowner;name(params)ret
        FULL_METHOD_REF_RX.matchEntire(raw)?.let { m ->
            val yOwner = m.groupValues[1]
            val yName = m.groupValues[2]
            val yDesc = m.groupValues[3]
            val oOwner = mapCls(yOwner)
            val oName = if (yName == "<init>" || yName == "<clinit>") yName else {
                lookupMethodExactWithSuper(yOwner.replace('/', '.').replace('$', '.'), yName, yDesc, parentsOf) ?: yName
            }
            return "L$oOwner;$oName${mapDesc(yDesc)}"
        }

        // 2. Full JVM field reference: Lowner;name:desc
        FULL_FIELD_REF_RX.matchEntire(raw)?.let { m ->
            val yOwner = m.groupValues[1]
            val yName = m.groupValues[2]
            val yDesc = m.groupValues[3]
            val oOwner = mapCls(yOwner)
            val oName = lookupFieldExactWithSuper(yOwner.replace('/', '.').replace('$', '.'), yName, yDesc, parentsOf) ?: yName
            return "L$oOwner;$oName:${mapDesc(yDesc)}"
        }

        // 3. Owner-implicit method + descriptor: name(params)ret
        IMPLICIT_METHOD_REF_RX.matchEntire(raw)?.let { m ->
            val yName = m.groupValues[1]
            val yDesc = m.groupValues[2]
            val oName = if (yName == "<init>" || yName == "<clinit>") {
                yName
            } else {
                val resolved = mixinTargetsDot.mapNotNull { tgt ->
                    lookupMethodExactWithSuper(tgt, yName, yDesc, parentsOf)
                }.distinct()
                if (resolved.size == 1) resolved.single() else yName
            }
            return "$oName${mapDesc(yDesc)}"
        }

        // 4. Bare method or field name (strictly gated on attribute kind & non-keyword)
        if (BARE_IDENT_RX.matches(raw) && raw !in MIXIN_KEYWORDS) {
            if (isAccessor) {
                val resolved = mixinTargetsDot.mapNotNull { tgt ->
                    lookupField(tgt, raw, parentsOf)
                }.distinct()
                if (resolved.size == 1) return resolved.single()
            } else if (isMethodAttr) {
                val resolved = mixinTargetsDot.mapNotNull { tgt ->
                    lookupMethodNameUnambiguous(tgt, raw, parentsOf)
                }.distinct()
                if (resolved.size == 1) return resolved.single()
            }
        }

        // 5. Fallback: remap any L...; descriptors present in the literal
        return if (raw.contains('L') && raw.contains(';')) mapDesc(raw) else raw
    }

    fun remapInternalDescriptor(desc: String, mapInternal: (String) -> String): String =
        DESC_TYPE_RX.replace(desc) { m -> "L${mapInternal(m.groupValues[1])};" }

    companion object {
        private const val AMBIGUOUS = "\u0000AMBIGUOUS"
        private val DESC_TYPE_RX = Regex("""L([^;]+);""")
        private val FULL_METHOD_REF_RX = Regex("""^L([A-Za-z0-9_/$]+);([A-Za-z0-9_$<>]+)(\([^)]*\).+)$""")
        private val FULL_FIELD_REF_RX = Regex("""^L([A-Za-z0-9_/$]+);([A-Za-z0-9_$]+):(.+)$""")
        private val IMPLICIT_METHOD_REF_RX = Regex("""^([A-Za-z0-9_$<>]+)(\([^)]*\).+)$""")
        private val BARE_IDENT_RX = Regex("""^[A-Za-z_][A-Za-z0-9_$]*$""")
        private val MIXIN_KEYWORDS = setOf(
            "HEAD", "TAIL", "RETURN", "INVOKE", "INVOKE_ASSIGN", "INVOKE_STRING",
            "FIELD", "NEW", "CONSTANT", "JUMP", "STORE", "LOAD",
            "BEFORE", "AFTER", "SHIFT", "BY", "NONE", "ALL", "DEFAULT",
        )

        /** Official 1.21.1 -> unobfuscated Fabric 26.1.2 dotted class renames (single source of truth). */
        val OFFICIAL_1211_TO_2612_CLASSES: Map<String, String> = linkedMapOf(
            "net.minecraft.resources.ResourceLocation" to "net.minecraft.resources.Identifier",
            "net.minecraft.client.gui.GuiGraphics" to "net.minecraft.client.gui.GuiGraphicsExtractor",
            "net.minecraft.client.renderer.RenderType" to "net.minecraft.client.renderer.rendertype.RenderType",
            "com.mojang.blaze3d.vertex.PoseStack" to "org.joml.Matrix3x2fStack",
            "net.minecraft.world.level.GameRules" to "net.minecraft.world.level.gamerules.GameRules",
            "net.minecraft.server.level.progress.ChunkProgressListenerFactory" to "net.minecraft.server.level.progress.LevelLoadListener",
            "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry" to "net.fabricmc.fabric.api.client.rendering.v1.SpriteSourceRegistry",
            "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents" to "net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents",
            "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup" to "net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab",
            "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries" to "net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTabOutput",
        )

        val OFFICIAL_1211_TO_2612_INTERNAL: Map<String, String> = OFFICIAL_1211_TO_2612_CLASSES.entries.associate { (k, v) ->
            k.replace('.', '/') to v.replace('.', '/')
        }

        val EMPTY = Fabric2612Mappings(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap())

        fun load(sdk: Fabric2612SdkContext): Fabric2612Mappings {
            val pair = sdk.sdkPair ?: return EMPTY
            val interJar = pair.sourceClasspath.firstOrNull { it.fileName.toString().startsWith("intermediary-1.21.1") }
            val yarnJar = pair.sourceClasspath.firstOrNull { it.fileName.toString().startsWith("yarn-1.21.1") }
            val mojangTxt = pair.sourceClasspath.mapNotNull { it.parent }.distinct()
                .map { it.resolve("mojang-client-mappings-1.21.1.txt") }
                .firstOrNull { it.isRegularFile() }
            if (interJar == null || yarnJar == null || mojangTxt == null) return EMPTY
            return loadFromFiles(interJar, yarnJar, mojangTxt)
        }

        fun loadFromFiles(interJar: Path, yarnJar: Path, mojangTxt: Path): Fabric2612Mappings {
            // 1. Intermediary Tiny v2: obf -> intermediary (for classes, fields, methods)
            val interToObfClass = mutableMapOf<String, String>()
            val obfToInterClass = mutableMapOf<String, String>()
            val interFieldToObf = mutableMapOf<Triple<String, String, String>, Pair<String, String>>() // (interOwner, interName, obfDesc?) -> (obfOwner, obfName)
            val interMethodToObf = mutableMapOf<Triple<String, String, String>, Pair<String, String>>() // (interOwner, interName, interDesc) -> (obfOwner, obfName)
            val obfFieldToInter = mutableMapOf<Triple<String, String, String>, String>() // (obfOwner, obfName, obfDesc) -> interName
            val obfMethodToInter = mutableMapOf<Triple<String, String, String>, String>() // (obfOwner, obfName, obfDesc) -> interName

            JarFile(interJar.toFile()).use { jf ->
                val text = jf.getInputStream(jf.getJarEntry("mappings/mappings.tiny")).bufferedReader(UTF_8).use { it.readText() }
                var curObfClass: String? = null
                var curInterClass: String? = null
                val interFieldsPending = mutableListOf<Pair<String, Triple<String, String, String>>>() // interOwner, (obfDesc, obfName, interName)
                val interMethodsPending = mutableListOf<Pair<String, Triple<String, String, String>>>()
                for (line in text.lineSequence()) {
                    if (line.startsWith("c\t")) {
                        val parts = line.split('\t')
                        if (parts.size >= 3) {
                            curObfClass = parts[1]
                            curInterClass = parts[2]
                            interToObfClass[curInterClass] = curObfClass
                            obfToInterClass[curObfClass] = curInterClass
                        }
                    } else if (curObfClass != null && curInterClass != null) {
                        if (line.startsWith("\tf\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5 && parts[4].isNotEmpty()) {
                                obfFieldToInter[Triple(curObfClass, parts[3], parts[2])] = parts[4]
                                interFieldsPending.add(curInterClass to Triple(parts[2], parts[3], parts[4]))
                            }
                        } else if (line.startsWith("\tm\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5 && parts[4].isNotEmpty()) {
                                obfMethodToInter[Triple(curObfClass, parts[3], parts[2])] = parts[4]
                                interMethodsPending.add(curInterClass to Triple(parts[2], parts[3], parts[4]))
                            }
                        }
                    } else if (line.startsWith("CLASS\t")) {
                        val parts = line.split('\t')
                        if (parts.size >= 3 && parts[2].isNotEmpty()) {
                            interToObfClass[parts[2]] = parts[1]
                            obfToInterClass[parts[1]] = parts[2]
                        }
                    } else if (line.startsWith("FIELD\t")) {
                        val parts = line.split('\t')
                        if (parts.size >= 5 && parts[4].isNotEmpty()) {
                            val obfCls = parts[1]
                            val interCls = obfToInterClass[obfCls]
                            obfFieldToInter[Triple(obfCls, parts[3], parts[2])] = parts[4]
                            if (interCls != null) {
                                interFieldsPending.add(interCls to Triple(parts[2], parts[3], parts[4]))
                            }
                        }
                    } else if (line.startsWith("METHOD\t")) {
                        val parts = line.split('\t')
                        if (parts.size >= 5 && parts[4].isNotEmpty()) {
                            val obfCls = parts[1]
                            val interCls = obfToInterClass[obfCls]
                            obfMethodToInter[Triple(obfCls, parts[3], parts[2])] = parts[4]
                            if (interCls != null) {
                                interMethodsPending.add(interCls to Triple(parts[2], parts[3], parts[4]))
                            }
                        }
                    }
                }
                fun obfDescToInter(desc: String): String = DESC_TYPE_RX.replace(desc) { m ->
                    "L${obfToInterClass[m.groupValues[1]] ?: m.groupValues[1]};"
                }
                for ((interOwner, entry) in interFieldsPending) {
                    val (obfDesc, obfName, interName) = entry
                    val interDesc = obfDescToInter(obfDesc)
                    interFieldToObf[Triple(interOwner, interName, interDesc)] = obfDesc to obfName
                }
                for ((interOwner, entry) in interMethodsPending) {
                    val (obfDesc, obfName, interName) = entry
                    val interDesc = obfDescToInter(obfDesc)
                    interMethodToObf[Triple(interOwner, interName, interDesc)] = obfDesc to obfName
                }
            }

            // 2. Mojang ProGuard client mappings: obf -> official
            val obfToMojClass = mutableMapOf<String, String>()
            val mojToObfClass = mutableMapOf<String, String>()
            val mojLines = mojangTxt.readText().lines()
            for (line in mojLines) {
                if (line.isEmpty() || line.startsWith("#") || line[0].isWhitespace()) continue
                val parts = line.split(" -> ")
                if (parts.size == 2) {
                    val moj = parts[0].replace('.', '/')
                    val obf = parts[1].trimEnd(':').replace('.', '/')
                    obfToMojClass[obf] = moj
                    mojToObfClass[moj] = obf
                }
            }
            fun mojTypeToObfDesc(raw: String): String {
                var t = raw.trim()
                var dims = 0
                while (t.endsWith("[]")) {
                    dims++
                    t = t.removeSuffix("[]").trim()
                }
                val base = when (t) {
                    "boolean" -> "Z"
                    "byte" -> "B"
                    "short" -> "S"
                    "char" -> "C"
                    "int" -> "I"
                    "long" -> "J"
                    "float" -> "F"
                    "double" -> "D"
                    "void" -> "V"
                    else -> {
                        val internal = t.replace('.', '/')
                        "L${mojToObfClass[internal] ?: internal};"
                    }
                }
                return "[".repeat(dims) + base
            }

            val obfFieldToMoj = mutableMapOf<Triple<String, String, String>, String>() // (obfOwner, obfName, obfDesc) -> mojName
            val obfMethodToMoj = mutableMapOf<Triple<String, String, String>, String>() // (obfOwner, obfName, obfDesc) -> mojName
            var curObfOwner: String? = null
            for (line in mojLines) {
                if (line.isEmpty() || line.startsWith("#")) continue
                if (!line[0].isWhitespace()) {
                    val parts = line.split(" -> ")
                    curObfOwner = if (parts.size == 2) parts[1].trimEnd(':').replace('.', '/') else null
                    continue
                }
                val owner = curObfOwner ?: continue
                val trimmed = line.trim()
                val arrow = trimmed.indexOf(" -> ")
                if (arrow <= 0) continue
                val obfName = trimmed.substring(arrow + 4).trim()
                var lhs = trimmed.substring(0, arrow).trim()
                // Strip optional line-number prefix: e.g. 12:34:ret method(args)
                lhs = LINE_PREFIX_RX.replace(lhs, "")
                val paren = lhs.indexOf('(')
                if (paren >= 0 && lhs.endsWith(')')) {
                    val retAndName = lhs.substring(0, paren).trim()
                    val sp = retAndName.lastIndexOf(' ')
                    if (sp <= 0) continue
                    val retType = retAndName.substring(0, sp).trim()
                    val mojName = retAndName.substring(sp + 1).trim()
                    if (mojName == "<init>" || mojName == "<clinit>") continue
                    val argsStr = lhs.substring(paren + 1, lhs.length - 1).trim()
                    val argsDesc = if (argsStr.isEmpty()) "" else argsStr.split(',').joinToString("") { mojTypeToObfDesc(it) }
                    val obfDesc = "($argsDesc)${mojTypeToObfDesc(retType)}"
                    obfMethodToMoj[Triple(owner, obfName, obfDesc)] = mojName
                } else {
                    val sp = lhs.lastIndexOf(' ')
                    if (sp <= 0) continue
                    val fieldType = lhs.substring(0, sp).trim()
                    val mojName = lhs.substring(sp + 1).trim()
                    val obfDesc = mojTypeToObfDesc(fieldType)
                    obfFieldToMoj[Triple(owner, obfName, obfDesc)] = mojName
                }
            }

            // 3. Yarn Tiny v2: intermediary -> yarn, then join intermediary -> obf -> moj
            val yarnToMojInternal = mutableMapOf<String, String>()
            val yarnToMojDot = mutableMapOf<String, String>()
            val interToYarnClass = mutableMapOf<String, String>()
            val yarnFieldEntries = mutableListOf<List<String>>() // interOwner, interDesc, interName, yarnName
            val yarnMethodEntries = mutableListOf<List<String>>() // interOwner, interDesc, interName, yarnName

            JarFile(yarnJar.toFile()).use { jf ->
                val text = jf.getInputStream(jf.getJarEntry("mappings/mappings.tiny")).bufferedReader(UTF_8).use { it.readText() }
                var curInterClass: String? = null
                for (line in text.lineSequence()) {
                    if (line.startsWith("c\t")) {
                        val parts = line.split('\t')
                        if (parts.size >= 3) {
                            val ic = parts[1]
                            curInterClass = ic
                            val yarn = parts[2]
                            interToYarnClass[ic] = yarn
                            val obf = interToObfClass[ic] ?: continue
                            val moj = obfToMojClass[obf] ?: continue
                            yarnToMojInternal[yarn] = moj
                            yarnToMojDot[yarn.replace('/', '.').replace('$', '.')] = moj.replace('/', '.').replace('$', '.')
                        }
                    } else {
                        val ic = curInterClass ?: continue
                        if (line.startsWith("\tf\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5 && parts[4].isNotEmpty()) {
                                yarnFieldEntries.add(listOf(ic, parts[2], parts[3], parts[4]))
                            }
                        } else if (line.startsWith("\tm\t")) {
                            val parts = line.split('\t')
                            if (parts.size >= 5 && parts[4].isNotEmpty()) {
                                yarnMethodEntries.add(listOf(ic, parts[2], parts[3], parts[4]))
                            }
                        }
                    }
                }
            }

            fun interDescToYarn(desc: String): String = DESC_TYPE_RX.replace(desc) { m ->
                "L${interToYarnClass[m.groupValues[1]] ?: m.groupValues[1]};"
            }

            val fieldByOwner = mutableMapOf<Pair<String, String>, String>()
            val fieldByOwnerDesc = mutableMapOf<Triple<String, String, String>, String>()
            val fieldTypeByOwner = mutableMapOf<Pair<String, String>, String>()
            for ((interOwner, interDesc, interName, yarnName) in yarnFieldEntries) {
                val yarnOwner = interToYarnClass[interOwner] ?: continue
                val yarnDesc = interDescToYarn(interDesc)
                val ownerDot = yarnOwner.replace('/', '.').replace('$', '.')
                val key = ownerDot to yarnName
                val fType = parseFieldTypeDot(yarnDesc)
                if (fType != null) {
                    val prevT = fieldTypeByOwner[key]
                    if (prevT == null) fieldTypeByOwner[key] = fType
                    else if (prevT != fType) fieldTypeByOwner[key] = AMBIGUOUS
                }
                val obfOwner = interToObfClass[interOwner] ?: continue
                val (obfDesc, obfName) = interFieldToObf[Triple(interOwner, interName, interDesc)] ?: continue
                val mojName = obfFieldToMoj[Triple(obfOwner, obfName, obfDesc)] ?: continue
                if (mojName != yarnName) {
                    fieldByOwnerDesc[Triple(yarnOwner, yarnName, yarnDesc)] = mojName
                }
                val prev = fieldByOwner[key]
                if (prev == null) fieldByOwner[key] = mojName
                else if (prev != mojName) fieldByOwner[key] = AMBIGUOUS
            }

            val methodByOwnerArity = mutableMapOf<Triple<String, String, Int>, String>()
            val methodByOwnerDesc = mutableMapOf<Triple<String, String, String>, String>()
            val methodReturnByOwnerArity = mutableMapOf<Triple<String, String, Int>, String>()
            val methodOverloadsByOwnerArity = mutableMapOf<Triple<String, String, Int>, MutableList<Pair<List<String>, String>>>()
            val varargsMethodByOwner = mutableMapOf<Pair<String, String>, Pair<Int, String>>()
            for ((interOwner, interDesc, interName, yarnName) in yarnMethodEntries) {
                val yarnOwner = interToYarnClass[interOwner] ?: continue
                val yarnDesc = interDescToYarn(interDesc)
                val ownerDot = yarnOwner.replace('/', '.').replace('$', '.')
                val paramsDot = parseParamTypesDot(yarnDesc)
                val arity = paramsDot.size
                val key = Triple(ownerDot, yarnName, arity)
                val retType = parseReturnTypeDot(yarnDesc)
                if (retType != null) {
                    val prevR = methodReturnByOwnerArity[key]
                    if (prevR == null) methodReturnByOwnerArity[key] = retType
                    else if (prevR != retType) methodReturnByOwnerArity[key] = AMBIGUOUS
                }
                val obfOwner = interToObfClass[interOwner] ?: continue
                val (obfDesc, obfName) = interMethodToObf[Triple(interOwner, interName, interDesc)] ?: continue
                val mojName = obfMethodToMoj[Triple(obfOwner, obfName, obfDesc)] ?: continue
                if (mojName != yarnName) {
                    methodByOwnerDesc[Triple(yarnOwner, yarnName, yarnDesc)] = mojName
                }
                methodOverloadsByOwnerArity.computeIfAbsent(key) { mutableListOf() }.add(paramsDot to mojName)
                val prev = methodByOwnerArity[key]
                if (prev == null) methodByOwnerArity[key] = mojName
                else if (prev != mojName) methodByOwnerArity[key] = AMBIGUOUS
                if (paramsDot.isNotEmpty() && paramsDot.last().endsWith("[]")) {
                    val vaKey = ownerDot to yarnName
                    val minArity = paramsDot.size - 1
                    val prevVa = varargsMethodByOwner[vaKey]
                    if (prevVa == null) varargsMethodByOwner[vaKey] = minArity to mojName
                    else if (prevVa.second != mojName || prevVa.first != minArity) varargsMethodByOwner[vaKey] = -1 to AMBIGUOUS
                }
            }

            return Fabric2612Mappings(
                yarnToOfficialClass = yarnToMojDot,
                yarnToOfficialClassInternal = yarnToMojInternal,
                yarnToOfficialFieldByOwner = fieldByOwner,
                yarnToOfficialFieldByOwnerDesc = fieldByOwnerDesc,
                yarnToOfficialMethodByOwnerArity = methodByOwnerArity,
                yarnToOfficialMethodByOwnerDesc = methodByOwnerDesc,
                yarnFieldTypeByOwner = fieldTypeByOwner,
                yarnMethodReturnTypeByOwnerArity = methodReturnByOwnerArity,
                yarnMethodOverloadsByOwnerArity = methodOverloadsByOwnerArity,
                yarnVarargsMethodByOwner = varargsMethodByOwner,
            )
        }

        private fun parseSingleType(desc: String, startIdx: Int): Pair<String, Int>? {
            if (startIdx >= desc.length) return null
            var i = startIdx
            var dims = 0
            while (i < desc.length && desc[i] == '[') {
                dims++
                i++
            }
            if (i >= desc.length) return null
            val (base, nextIdx) = when (desc[i]) {
                'Z' -> "boolean" to (i + 1)
                'B' -> "byte" to (i + 1)
                'S' -> "short" to (i + 1)
                'C' -> "char" to (i + 1)
                'I' -> "int" to (i + 1)
                'J' -> "long" to (i + 1)
                'F' -> "float" to (i + 1)
                'D' -> "double" to (i + 1)
                'V' -> "void" to (i + 1)
                'L' -> {
                    val semi = desc.indexOf(';', i + 1)
                    if (semi < 0) return null
                    desc.substring(i + 1, semi).replace('/', '.').replace('$', '.') to (semi + 1)
                }
                else -> return null
            }
            return (base + "[]".repeat(dims)) to nextIdx
        }

        fun parseFieldTypeDot(desc: String): String? =
            parseSingleType(desc, 0)?.first?.takeIf { it != "void" }

        fun parseParamTypesDot(desc: String): List<String> {
            val start = desc.indexOf('(')
            val end = desc.indexOf(')')
            if (start < 0 || end <= start) return emptyList()
            val out = mutableListOf<String>()
            var i = start + 1
            while (i < end) {
                val parsed = parseSingleType(desc, i) ?: break
                out.add(parsed.first)
                i = parsed.second
            }
            return out
        }

        fun parseReturnTypeDot(desc: String): String? {
            val end = desc.indexOf(')')
            if (end < 0 || end + 1 >= desc.length) return null
            return parseSingleType(desc, end + 1)?.first?.takeIf { it != "void" }
        }

        fun countParams(desc: String): Int = parseParamTypesDot(desc).size

        private val PRIMITIVE_TYPES = setOf("boolean", "byte", "short", "char", "int", "long", "float", "double")
        private val WIDENING_ORDER = listOf("byte", "short", "int", "long", "float", "double")
        private val BOXING_MAP = mapOf(
            "boolean" to "java.lang.Boolean",
            "byte" to "java.lang.Byte",
            "short" to "java.lang.Short",
            "char" to "java.lang.Character",
            "int" to "java.lang.Integer",
            "long" to "java.lang.Long",
            "float" to "java.lang.Float",
            "double" to "java.lang.Double",
        )
        private val LINE_PREFIX_RX = Regex("""^(?:\d+:)+""")
    }
}
