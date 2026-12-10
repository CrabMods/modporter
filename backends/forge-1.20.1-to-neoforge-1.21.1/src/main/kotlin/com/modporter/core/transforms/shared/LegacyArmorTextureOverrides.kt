package com.modporter.core.transforms.shared

import com.modporter.core.transforms.util.JavaSourceText

/**
 * Forge 1.20.1 `IForgeItem#getArmorTexture(ItemStack, Entity, EquipmentSlot, String type)` overrides become NeoForge
 * 21.1 `IItemExtension#getArmorTexture(ItemStack, Entity, EquipmentSlot, ArmorMaterial.Layer, boolean innerModel)`
 * overrides returning a `ResourceLocation`. The body keeps reading the legacy `type` with its exact 1.20.1 value:
 *
 * ```java
 * String type = layer.texture(innerModel).getPath().endsWith("_overlay.png") ? "overlay" : null;
 * ```
 *
 * Why this is the 1.20.1 value (Forge 47.3.0 and NeoForge 21.1.230 sources):
 *
 * - 1.20.1 `HumanoidArmorLayer#renderArmorPiece` (Forge patch) renders every armor item once with `type == null` and a
 *   `DyeableLeatherItem` a second, untinted time with `type == "overlay"`; `getArmorResource` hands that `type` to
 *   `ForgeHooksClient#getArmorTexture`, the only caller of `IForgeItem#getArmorTexture` ("can be null or "overlay"").
 * - 1.21.1 `HumanoidArmorLayer#renderArmorPiece` renders once per `ArmorMaterial.Layer` of the item's material and
 *   hands each layer to `ClientHooks#getArmorTexture`, the only caller of `IItemExtension#getArmorTexture`. Vanilla
 *   leather moved its overlay pass to `Layer(leather, "_overlay", false)`; every other vanilla layer is
 *   `Layer(id, "", dyeable)`. The porter's materials follow the same split (`Layer(texture, "", dyeable)` for the base
 *   pass, `Layer(texture, "_overlay", false)` for the overlay pass of a 1.20.1 dyeable item, `Layer(texture, "_dyed",
 *   true)` for a dyed base pass).
 * - `Layer#texture(inner)` is `textures/models/armor/<id path>_layer_<1|2><suffix>.png`. A digit precedes an empty
 *   suffix, so the path ends with `_overlay.png` exactly when the suffix ends with `_overlay`: the overlay layer.
 *
 * So String concatenation, `String.format`, null checks and `"overlay".equals(type)` in the body keep their 1.20.1
 * meaning without being rewritten one by one. The binding is added only when the body reads the parameter; otherwise
 * the layer parameter keeps a legacy name (or [rewrite]'s `unusedLayerName`). Fresh parameter names never occur in
 * the method, so no field or local is shadowed.
 *
 * Fails closed (IllegalStateException) on a call of the four-argument legacy hook inside an override: its 1.21.1 form
 * takes a layer and returns a `ResourceLocation`, so the `String` it returned has no exact value there.
 */
internal object LegacyArmorTextureOverrides {
    /** The 1.21.1 expression of the legacy `type` for [layer] and [innerModel] parameter names. */
    fun legacyTypeExpression(layer: String, innerModel: String): String =
        "$layer.texture($innerModel).getPath().endsWith(\"_overlay.png\") ? \"overlay\" : null"

    data class Result(val source: String, val methods: List<IntRange>)

    private const val ID = """[A-Za-z_$][\w$]*"""
    private const val MODIFIER = """(?:final\s+|synchronized\s+|@[A-Za-z_$][\w$.]*(?:\s*\([^()]*\))?\s+)"""
    private val HEADER = Regex("""\bpublic\s+$MODIFIER*((?:java\.lang\.)?String)\s+getArmorTexture\s*\(""")
    private val PARAMETER = Regex("""^((?:final\s+|@[A-Za-z_$][\w$.]*(?:\s*\([^()]*\))?\s+)*)([A-Za-z_$][\w$.]*)\s+($ID)$""")
    private val LEGACY_PARAMETER_TYPES = listOf(
        setOf("ItemStack", "net.minecraft.world.item.ItemStack"),
        setOf("Entity", "net.minecraft.world.entity.Entity"),
        setOf("EquipmentSlot", "net.minecraft.world.entity.EquipmentSlot"),
        setOf("String", "java.lang.String"),
    )
    private val LAYER_NAMES = listOf("layer", "armorLayer", "legacyArmorLayer")
    private val INNER_MODEL_NAMES = listOf("innerModel", "innerArmorModel", "useInnerModel")

    /** Every legacy override of [source] rewritten; [Result.methods] are their ranges in the rewritten source. */
    fun rewrite(source: String, unusedLayerName: String? = null): Result {
        val masked = JavaSourceText.maskCommentsAndLiterals(source)
        val newline = if (source.contains("\r\n")) "\r\n" else "\n"
        val output = StringBuilder(source.length + 256)
        val methods = mutableListOf<IntRange>()
        var cursor = 0
        for (header in HEADER.findAll(masked)) {
            if (header.range.first < cursor) continue
            val open = header.range.last
            val close = JavaSourceText.matchingParen(masked, open)
            if (close < 0) continue
            val parameterRanges = topLevelRanges(masked, open + 1, close, typeArguments = true)
            if (parameterRanges.size != 4) continue
            val parameters = parameterRanges.map { range -> PARAMETER.find(masked.substring(range.first, range.last + 1).trim()) }
            if (parameters.any { it == null } ||
                parameters.withIndex().any { (index, match) -> match!!.groupValues[2] !in LEGACY_PARAMETER_TYPES[index] }) continue
            val legacyType = parameters[3]!!
            val legacyName = legacyType.groupValues[3]
            val legacyFinal = Regex("""(?:^|\s)final\s""").containsMatchIn(legacyType.groupValues[1])

            var next = close + 1
            while (next < masked.length && masked[next].isWhitespace()) next++
            val terminator = masked.getOrNull(next)
            check(terminator == '{' || terminator == ';') {
                "getArmorTexture override at line ${JavaSourceText.lineNumberAt(source, header.range.first)} has an " +
                    "unexpected declaration shape after its parameters; no exact 1.21.1 IItemExtension#getArmorTexture form"
            }
            val bodyClose = if (terminator == '{') JavaSourceText.matchingBrace(masked, next) else next
            check(bodyClose >= 0) { "unbalanced getArmorTexture override body at line ${JavaSourceText.lineNumberAt(source, header.range.first)}" }
            val methodMasked = masked.substring(header.range.first, bodyClose + 1)
            val bodyMasked = if (terminator == '{') masked.substring(next + 1, bodyClose) else ""
            failOnLegacyHookCalls(bodyMasked, source, next + 1)

            val readsLegacyType = readsVariable(bodyMasked, legacyName)
            val layerName = when {
                readsLegacyType -> freshName(LAYER_NAMES, methodMasked)
                unusedLayerName != null && isFresh(unusedLayerName, methodMasked) -> unusedLayerName
                else -> legacyName
            }
            val innerModelName = freshName(INNER_MODEL_NAMES, methodMasked)

            val stringType = header.groups[1]!!.range
            output.append(source, cursor, header.range.first)
            val methodStart = output.length
            output.append(source, header.range.first, stringType.first)
            output.append("ResourceLocation")
            output.append(source, stringType.last + 1, open + 1)
            output.append(parameterRanges.take(3).joinToString(", ") { source.substring(it.first, it.last + 1).trim() })
            output.append(", ArmorMaterial.Layer ").append(layerName).append(", boolean ").append(innerModelName)
            output.append(source, close, next + 1)
            if (terminator == '{' && readsLegacyType) {
                output.append(newline)
                    .append(statementIndent(source, header.range.first, next))
                    .append(if (legacyFinal) "final " else "")
                    .append("String ").append(legacyName).append(" = ")
                    .append(legacyTypeExpression(layerName, innerModelName)).append(';')
            }
            output.append(source, next + 1, bodyClose + 1)
            methods += methodStart until output.length
            cursor = bodyClose + 1
        }
        if (methods.isEmpty()) return Result(source, emptyList())
        output.append(source, cursor, source.length)
        return Result(output.toString(), methods)
    }

    /**
     * The `ResourceLocation` an override returns for a legacy `String` return [expression]. 1.20.1's
     * `ForgeHooksClient#getArmorTexture` used the default texture for a null result and `HumanoidArmorLayer` parsed
     * any other (`new ResourceLocation(String)`); 1.21.1's `ClientHooks#getArmorTexture` uses the layer texture for a
     * null result. A literal `null` therefore stays null, also as a branch of a conditional (`ResourceLocation.parse`
     * of null would throw); every other value is parsed.
     */
    fun resourceLocationReturn(expression: String): String {
        val trimmed = expression.trim()
        if (isNullLiteral(trimmed) || trimmed.startsWith("ResourceLocation.")) return trimmed
        val masked = JavaSourceText.maskCommentsAndLiterals(trimmed)
        if (masked.startsWith("(") && JavaSourceText.matchingParen(masked, 0) == masked.length - 1) {
            val inner = trimmed.substring(1, trimmed.length - 1)
            val converted = resourceLocationReturn(inner)
            if (!converted.startsWith("ResourceLocation.parse(")) return "($converted)"
        }
        val conditional = topLevelConditional(masked)
        if (conditional != null) {
            val (question, colon) = conditional
            val whenTrue = trimmed.substring(question + 1, colon)
            val whenFalse = trimmed.substring(colon + 1)
            if (isNullLiteral(whenTrue) || isNullLiteral(whenFalse)) {
                return "${trimmed.substring(0, question).trim()} ? ${resourceLocationReturn(whenTrue)} : ${resourceLocationReturn(whenFalse)}"
            }
        }
        return "ResourceLocation.parse($trimmed)"
    }

    private fun isNullLiteral(expression: String): Boolean =
        expression.trim().removePrefix("(").removeSuffix(")").trim() == "null"

    /** Indices of the `?` and its `:` of a top-level conditional in [masked], or null. */
    private fun topLevelConditional(masked: String): Pair<Int, Int>? {
        var depth = 0
        var question = -1
        var nested = 0
        for (index in masked.indices) {
            when (masked[index]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                '?' -> if (depth == 0) {
                    if (question < 0) question = index else nested++
                }
                ':' -> if (depth == 0 && question >= 0 &&
                    masked.getOrNull(index + 1) != ':' && masked.getOrNull(index - 1) != ':') {
                    if (nested > 0) nested-- else return question to index
                }
            }
        }
        return null
    }

    /**
     * Ranges of the top-level comma-separated parts of masked[from, until); [typeArguments] also nests `<...>` (a
     * parameter list, where `<` and `>` only delimit type arguments).
     */
    private fun topLevelRanges(masked: String, from: Int, until: Int, typeArguments: Boolean = false): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var depth = 0
        var start = from
        for (index in from until until) {
            val char = masked[index]
            when {
                char == '(' || char == '[' || char == '{' || (typeArguments && char == '<') -> depth++
                char == ')' || char == ']' || char == '}' || (typeArguments && char == '>') -> depth--
                char == ',' -> if (depth == 0) {
                    ranges += start until index
                    start = index + 1
                }
            }
        }
        if (masked.substring(start, until).isNotBlank()) ranges += start until until
        return ranges
    }

    /** True when [name] is read as a simple name in [masked] (member selects, method names and references excluded). */
    private fun readsVariable(masked: String, name: String): Boolean =
        Regex("""(?<![\w$])${Regex.escape(name)}(?![\w$])""").findAll(masked).any { match ->
            val before = masked.substring(0, match.range.first).trimEnd()
            val after = masked.substring(match.range.last + 1).trimStart()
            !before.endsWith(".") && !before.endsWith("::") && !after.startsWith("(")
        }

    private fun isFresh(name: String, masked: String): Boolean =
        !Regex("""(?<![\w$])${Regex.escape(name)}(?![\w$])""").containsMatchIn(masked)

    private fun freshName(candidates: List<String>, masked: String): String =
        candidates.firstOrNull { isFresh(it, masked) }
            ?: generateSequence(2) { it + 1 }.map { "${candidates.first()}$it" }.first { isFresh(it, masked) }

    private fun failOnLegacyHookCalls(bodyMasked: String, source: String, bodyOffset: Int) {
        for (call in Regex("""\bgetArmorTexture\s*\(""").findAll(bodyMasked)) {
            val open = call.range.last
            val close = JavaSourceText.matchingParen(bodyMasked, open)
            if (close < 0) continue
            val arguments = topLevelRanges(bodyMasked, open + 1, close)
            check(arguments.size != 4) {
                "getArmorTexture override calls the Forge 1.20.1 four-argument getArmorTexture at line " +
                    "${JavaSourceText.lineNumberAt(source, bodyOffset + call.range.first)}: its 1.21.1 form takes an " +
                    "ArmorMaterial.Layer and returns a ResourceLocation, so the String it returned has no exact 1.21.1 value"
            }
        }
    }

    /** The indentation of the body's first statement, else the declaration's own plus one step. */
    private fun statementIndent(source: String, declaration: Int, bodyOpen: Int): String {
        var index = bodyOpen + 1
        var lineStart = -1
        while (index < source.length && source[index].isWhitespace()) {
            if (source[index] == '\n') lineStart = index + 1
            index++
        }
        if (lineStart >= 0 && index < source.length && source[index] != '}') return source.substring(lineStart, index)
        val declarationLine = source.lastIndexOf('\n', declaration).let { if (it < 0) 0 else it + 1 }
        val indent = source.substring(declarationLine).takeWhile { it == ' ' || it == '\t' }
        return indent + if (indent.contains('\t') || indent.isEmpty()) "\t" else "    "
    }
}
