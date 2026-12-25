package com.modporter.rules.unified

import com.modporter.platforms.PlatformCoordinate
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

class UnifiedRuleValidationException(
    val code: RefusalCode,
    val ruleId: String? = null,
    message: String,
    cause: Throwable? = null
) : IllegalArgumentException(
    buildString {
        append('[')
        append(code.name)
        append(']')
        if (!ruleId.isNullOrBlank()) {
            append(" [")
            append(ruleId)
            append(']')
        }
        append(' ')
        append(message)
    },
    cause
)

/**
 * Strict JSON v2 loader and validator for [UnifiedRuleSet].
 *
 * Rejects unknown fields, duplicate JSON object keys, duplicate rule IDs,
 * colliding source or target keys (never last-writer-wins), missing mandatory guards,
 * and empty refusal reasons.
 */
object UnifiedRuleLoader {
    private val sha256Pattern = Regex("^[0-9a-f]{64}$")
    private val semanticCodeKinds = setOf(
        RuleKind.TYPE_RENAME,
        RuleKind.MEMBER_RENAME,
        RuleKind.CALL_APPEND_LITERAL,
        RuleKind.CALL_REMOVE_LITERAL,
        RuleKind.CALL_REWRITE,
        RuleKind.CUSTOM_AST
    )
    private val collisionCheckedTargetKinds = setOf(
        RuleKind.TYPE_RENAME,
        RuleKind.MEMBER_RENAME,
        RuleKind.CALL_APPEND_LITERAL,
        RuleKind.CALL_REMOVE_LITERAL
    )

    private val strictJson = Json {
        ignoreUnknownKeys = false
        isLenient = false
        allowStructuredMapKeys = false
        allowSpecialFloatingPointValues = false
        encodeDefaults = true
        prettyPrint = true
    }

    fun load(jsonText: String): UnifiedRuleSet {
        if (jsonText.isBlank()) {
            throw UnifiedRuleValidationException(RefusalCode.CORRUPT_TABLE, message = "Unified rule JSON is empty")
        }
        rejectDuplicateJsonKeys(jsonText)
        val decoded = try {
            strictJson.decodeFromString(UnifiedRuleSet.serializer(), jsonText)
        } catch (e: SerializationException) {
            throw UnifiedRuleValidationException(
                RefusalCode.CORRUPT_TABLE,
                message = "Invalid unified-v2 JSON schema: ${e.message}",
                cause = e
            )
        } catch (e: IllegalArgumentException) {
            throw UnifiedRuleValidationException(
                RefusalCode.CORRUPT_TABLE,
                message = "Invalid unified-v2 field value: ${e.message}",
                cause = e
            )
        }
        return validate(decoded)
    }

    fun load(path: Path): UnifiedRuleSet {
        if (!Files.isRegularFile(path)) {
            throw UnifiedRuleValidationException(
                RefusalCode.CORRUPT_TABLE,
                message = "Unified rule file does not exist: $path"
            )
        }
        return load(Files.readString(path))
    }

    fun loadResource(resourcePath: String, classLoader: ClassLoader = UnifiedRuleLoader::class.java.classLoader): UnifiedRuleSet {
        val normalized = resourcePath.removePrefix("/")
        val stream = classLoader.getResourceAsStream(normalized)
            ?: throw UnifiedRuleValidationException(
                RefusalCode.CORRUPT_TABLE,
                message = "Unified rule resource not found: $resourcePath"
            )
        return load(stream.bufferedReader().use { it.readText() })
    }

    fun encode(ruleSet: UnifiedRuleSet): String {
        validate(ruleSet)
        return strictJson.encodeToString(ruleSet)
    }

    fun validate(ruleSet: UnifiedRuleSet): UnifiedRuleSet {
        checkTable(ruleSet.schema == UNIFIED_RULE_SCHEMA_ID) {
            "Expected schema '$UNIFIED_RULE_SCHEMA_ID', got '${ruleSet.schema}'"
        }
        checkTable(ruleSet.schemaVersion == UNIFIED_RULE_SCHEMA_VERSION) {
            "Expected schemaVersion $UNIFIED_RULE_SCHEMA_VERSION, got ${ruleSet.schemaVersion}"
        }
        checkTable(ruleSet.id.isNotBlank()) { "Rule set id must not be blank" }
        checkTable(ruleSet.routeId.isNotBlank()) { "Rule set routeId must not be blank" }
        checkTable(ruleSet.packId.isNotBlank()) { "Rule set packId must not be blank" }

        val fromCoord = parseCoordinate(ruleSet.from, "from")
        val toCoord = parseCoordinate(ruleSet.to, "to")
        checkTable(fromCoord != toCoord) {
            "Rule set endpoints must be distinct, got ${ruleSet.from} -> ${ruleSet.to}"
        }
        checkTable(ruleSet.rules.isNotEmpty()) {
            "Rule set '${ruleSet.id}' must declare at least one rule"
        }

        val seenRuleIds = linkedSetOf<String>()
        val sourceOwners = linkedMapOf<Pair<RuleKind, String>, String>()
        val targetOwners = linkedMapOf<Pair<RuleKind, String>, String>()

        for (rule in ruleSet.rules) {
            if (rule.id.isBlank()) {
                throw UnifiedRuleValidationException(RefusalCode.CORRUPT_TABLE, message = "Rule id must not be blank")
            }
            if (!seenRuleIds.add(rule.id)) {
                throw UnifiedRuleValidationException(
                    RefusalCode.CONFLICTING_RULE,
                    ruleId = rule.id,
                    message = "Duplicate rule id '${rule.id}' in rule set '${ruleSet.id}'"
                )
            }
            validateRule(rule)

            val seenLocalSources = linkedSetOf<String>()
            for (src in rule.allSources) {
                val srcSig = src.signatureKey()
                if (!seenLocalSources.add(srcSig)) {
                    throw UnifiedRuleValidationException(
                        RefusalCode.CONFLICTING_RULE,
                        ruleId = rule.id,
                        message = "Duplicate source symbol '$srcSig' within rule '${rule.id}'"
                    )
                }
                val sourceKey = rule.kind to srcSig
                val previous = sourceOwners.putIfAbsent(sourceKey, rule.id)
                if (previous != null) {
                    throw UnifiedRuleValidationException(
                        RefusalCode.CONFLICTING_RULE,
                        ruleId = rule.id,
                        message = "Competing rules '$previous' and '${rule.id}' match the same ${rule.kind} source '$srcSig'"
                    )
                }
            }

            if (rule.kind in collisionCheckedTargetKinds && rule.target != null) {
                val dstSig = rule.target.signatureKey()
                val targetKey = rule.kind to dstSig
                val previous = targetOwners.putIfAbsent(targetKey, rule.id)
                if (previous != null) {
                    throw UnifiedRuleValidationException(
                        RefusalCode.AMBIGUOUS_TARGET,
                        ruleId = rule.id,
                        message = "Colliding target '$dstSig' across rules '$previous' and '${rule.id}' (last-writer-wins is forbidden; declare a single ONE_WAY merge rule if intentional)"
                    )
                }
            }
        }

        return ruleSet
    }

    private fun validateRule(rule: UnifiedRule) {
        val id = rule.id
        checkRule(rule.description.isNotBlank(), id) { "Rule description must not be blank" }
        rule.contractId?.let {
            checkRule(it.isNotBlank(), id) { "contractId must not be blank when provided" }
        }
        rule.reverseRuleId?.let {
            checkRule(it.isNotBlank(), id) { "reverseRuleId must not be blank when provided" }
        }

        validateSymbolRef(rule.source, id, "source")
        rule.additionalSources.forEachIndexed { idx, ref ->
            validateSymbolRef(ref, id, "additionalSources[$idx]")
        }
        rule.target?.let { validateSymbolRef(it, id, "target") }

        // Evidence provenance
        checkRule(rule.evidence.isNotEmpty(), id) { "Rule must provide at least one EvidenceRef" }
        for (ev in rule.evidence) {
            checkRule(ev.kind.isNotBlank() && ev.location.isNotBlank(), id) {
                "EvidenceRef kind and location must not be blank"
            }
            ev.sha256?.let { digest ->
                checkRule(sha256Pattern.matches(digest), id) {
                    "EvidenceRef sha256 must be 64 lowercase hex characters, got '$digest'"
                }
            }
        }

        // Guards validation
        checkRule(rule.guards.isNotEmpty(), id) { "Rule must declare at least one guard" }
        checkRule(rule.guards.distinct().size == rule.guards.size, id) { "Rule contains duplicate guards" }
        val guardSet = rule.guards.toSet()

        if (rule.kind in semanticCodeKinds) {
            checkRule(GuardType.RESOLVED_OWNER in guardSet, id) {
                "Semantic rule kind ${rule.kind} requires guard RESOLVED_OWNER"
            }
            checkRule(GuardType.TARGET_SDK in guardSet, id) {
                "Semantic rule kind ${rule.kind} requires guard TARGET_SDK"
            }
        }

        // Refusal policy validation
        checkRule(rule.refusalPolicies.isNotEmpty(), id) {
            "Rule must declare non-empty refusalPolicies"
        }
        for ((code, reason) in rule.refusalPolicies) {
            checkRule(reason.isNotBlank(), id) {
                "Refusal policy for ${code.name} must have a non-blank reason"
            }
        }
        if (rule.kind in semanticCodeKinds) {
            checkRule(RefusalCode.SHADOWED_OWNER in rule.refusalPolicies, id) {
                "Semantic rule kind ${rule.kind} must declare a SHADOWED_OWNER refusal policy"
            }
            checkRule(RefusalCode.MISSING_TARGET_SDK in rule.refusalPolicies, id) {
                "Semantic rule kind ${rule.kind} must declare a MISSING_TARGET_SDK refusal policy"
            }
        }

        // Reversibility constraints
        if (rule.additionalSources.isNotEmpty() && rule.reversibility != Reversibility.ONE_WAY) {
            throw UnifiedRuleValidationException(
                RefusalCode.AMBIGUOUS_TARGET,
                ruleId = id,
                message = "Many-to-one rule with additionalSources must declare reversibility ONE_WAY, got ${rule.reversibility}"
            )
        }
        if (rule.reversibility == Reversibility.ONE_WAY || rule.reversibility == Reversibility.UNKNOWN) {
            checkRule(!rule.reverseRefusalReason.isNullOrBlank(), id) {
                "Rule with reversibility ${rule.reversibility} must provide a non-blank reverseRefusalReason"
            }
        }
        if ((rule.reversibility == Reversibility.EXACT || rule.reversibility == Reversibility.GUARDED) &&
            rule.target != null && isGeneratedHelperTarget(rule.target.owner)
        ) {
            throw UnifiedRuleValidationException(
                RefusalCode.NON_LOSSLESS_FEATURE,
                ruleId = id,
                message = "Generated compatibility helper target '${rule.target.owner}' cannot claim ${rule.reversibility} reversibility"
            )
        }

        // Kind-specific contracts
        when (rule.kind) {
            RuleKind.TYPE_RENAME -> {
                val target = rule.target
                checkRule(target != null, id) { "TYPE_RENAME requires a target SymbolRef" }
                checkRule(rule.source.member == null && rule.additionalSources.all { it.member == null }, id) {
                    "TYPE_RENAME sources must not declare member names"
                }
                checkRule(target!!.member == null, id) { "TYPE_RENAME target must not declare a member name" }
                checkRule(rule.source.wildcard == target.wildcard, id) {
                    "TYPE_RENAME source and target wildcard flags must match"
                }
                checkRule(rule.literal == null, id) { "TYPE_RENAME must not specify a literal" }
                checkRule(RefusalCode.AMBIGUOUS_TARGET in rule.refusalPolicies, id) {
                    "TYPE_RENAME must declare an AMBIGUOUS_TARGET refusal policy"
                }
                if (rule.reversibility == Reversibility.EXACT || rule.reversibility == Reversibility.GUARDED) {
                    checkRule(GuardType.TYPE_REFERENCE_ONLY in guardSet, id) {
                        "Reversible TYPE_RENAME requires guard TYPE_REFERENCE_ONLY (no member inference)"
                    }
                }
            }
            RuleKind.MEMBER_RENAME -> {
                val target = rule.target
                checkRule(target != null, id) { "MEMBER_RENAME requires a target SymbolRef" }
                checkRule(!rule.source.member.isNullOrBlank(), id) { "MEMBER_RENAME source requires member" }
                checkRule(!target!!.member.isNullOrBlank(), id) { "MEMBER_RENAME target requires member" }
                checkRule(rule.literal == null, id) { "MEMBER_RENAME must not specify a literal" }
                checkRule(RefusalCode.AMBIGUOUS_TARGET in rule.refusalPolicies, id) {
                    "MEMBER_RENAME must declare an AMBIGUOUS_TARGET refusal policy"
                }
            }
            RuleKind.CALL_APPEND_LITERAL -> {
                val target = rule.target
                val literal = rule.literal
                checkRule(target != null && !target.member.isNullOrBlank(), id) {
                    "CALL_APPEND_LITERAL requires target with member"
                }
                checkRule(!rule.source.member.isNullOrBlank(), id) { "CALL_APPEND_LITERAL requires source member" }
                checkRule(literal != null && literal.type.isNotBlank(), id) {
                    "CALL_APPEND_LITERAL requires literal with non-blank type"
                }
                val expectedTargetParams = rule.source.parameters + literal!!.type
                checkRule(target!!.parameters == expectedTargetParams, id) {
                    "CALL_APPEND_LITERAL target parameters must equal source parameters + [${literal.type}], got ${target.parameters}"
                }
                val required = setOf(
                    GuardType.EXACT_OVERLOAD,
                    GuardType.PRESERVE_EVALUATION,
                    GuardType.PRESERVE_COMMENTS
                )
                checkRule(required.all { it in guardSet }, id) {
                    "CALL_APPEND_LITERAL requires guards $required"
                }
                checkRule(RefusalCode.EVALUATION_ORDER_UNSAFE in rule.refusalPolicies, id) {
                    "CALL_APPEND_LITERAL must declare an EVALUATION_ORDER_UNSAFE refusal policy"
                }
            }
            RuleKind.CALL_REMOVE_LITERAL -> {
                val target = rule.target
                val literal = rule.literal
                checkRule(target != null && !target.member.isNullOrBlank(), id) {
                    "CALL_REMOVE_LITERAL requires target with member"
                }
                checkRule(!rule.source.member.isNullOrBlank(), id) { "CALL_REMOVE_LITERAL requires source member" }
                checkRule(literal != null && literal.type.isNotBlank(), id) {
                    "CALL_REMOVE_LITERAL requires literal with non-blank type"
                }
                val expectedSourceParams = target!!.parameters + literal!!.type
                checkRule(rule.source.parameters == expectedSourceParams, id) {
                    "CALL_REMOVE_LITERAL source parameters must equal target parameters + [${literal.type}], got ${rule.source.parameters}"
                }
                val required = setOf(
                    GuardType.EXACT_OVERLOAD,
                    GuardType.EXACT_TRAILING_LITERAL,
                    GuardType.PRESERVE_EVALUATION,
                    GuardType.PRESERVE_COMMENTS
                )
                checkRule(required.all { it in guardSet }, id) {
                    "CALL_REMOVE_LITERAL requires guards $required"
                }
                checkRule(RefusalCode.EVALUATION_ORDER_UNSAFE in rule.refusalPolicies, id) {
                    "CALL_REMOVE_LITERAL must declare an EVALUATION_ORDER_UNSAFE refusal policy"
                }
            }
            RuleKind.CALL_REWRITE -> {
                checkRule(!rule.source.member.isNullOrBlank(), id) { "CALL_REWRITE requires source member" }
                checkRule(!rule.rewriteTemplate.isNullOrBlank(), id) { "CALL_REWRITE requires non-blank rewriteTemplate" }
                checkRule(GuardType.PRESERVE_EVALUATION in guardSet, id) {
                    "CALL_REWRITE requires guard PRESERVE_EVALUATION"
                }
            }
            RuleKind.METADATA_MAPPING, RuleKind.RESOURCE_FORMAT, RuleKind.CUSTOM_AST -> {
                checkRule(rule.target != null || !rule.rewriteTemplate.isNullOrBlank(), id) {
                    "${rule.kind} requires either target or rewriteTemplate"
                }
            }
        }
    }

    private fun validateSymbolRef(ref: SymbolRef, ruleId: String, label: String) {
        checkRule(ref.owner.isNotBlank(), ruleId) { "$label.owner must not be blank" }
        ref.member?.let {
            checkRule(it.isNotBlank(), ruleId) { "$label.member must not be blank when present" }
        }
        checkRule(ref.parameters.all { it.isNotBlank() }, ruleId) { "$label.parameters must not contain blank entries" }
        ref.returnType?.let {
            checkRule(it.isNotBlank(), ruleId) { "$label.returnType must not be blank when present" }
        }
        ref.namespace?.let {
            checkRule(it.isNotBlank(), ruleId) { "$label.namespace must not be blank when present" }
        }
        if (ref.wildcard) {
            checkRule(ref.member == null, ruleId) { "$label wildcard SymbolRef cannot also specify a member" }
        }
    }

    private fun parseCoordinate(raw: String, field: String): PlatformCoordinate = try {
        PlatformCoordinate.parse(raw)
    } catch (e: IllegalArgumentException) {
        throw UnifiedRuleValidationException(
            RefusalCode.CORRUPT_TABLE,
            message = "Invalid PlatformCoordinate for '$field': '$raw'",
            cause = e
        )
    }

    private fun isGeneratedHelperTarget(owner: String): Boolean =
        owner.startsWith("\$C.") || owner.startsWith("com.modporter.generated.")

    private fun checkTable(condition: Boolean, message: () -> String) {
        if (!condition) {
            throw UnifiedRuleValidationException(RefusalCode.CORRUPT_TABLE, message = message())
        }
    }

    private fun checkRule(condition: Boolean, ruleId: String, message: () -> String) {
        if (!condition) {
            throw UnifiedRuleValidationException(RefusalCode.CORRUPT_TABLE, ruleId = ruleId, message = message())
        }
    }

    /**
     * Strict recursive-descent JSON parser checking solely for duplicate object keys
     * and syntax errors prior to kotlinx.serialization decoding (which would otherwise
     * apply last-writer-wins to repeated JSON keys).
     */
    internal fun rejectDuplicateJsonKeys(input: String) {
        var pos = 0
        val len = input.length

        fun skipWs() {
            while (pos < len && (input[pos] == ' ' || input[pos] == '\t' || input[pos] == '\r' || input[pos] == '\n')) {
                pos++
            }
        }

        fun fail(msg: String): Nothing = throw UnifiedRuleValidationException(
            RefusalCode.CORRUPT_TABLE,
            message = "JSON syntax/integrity error at offset $pos: $msg"
        )

        fun parseString(): String {
            if (pos >= len || input[pos] != '"') fail("Expected string opening quote")
            pos++
            val sb = StringBuilder()
            while (pos < len) {
                val ch = input[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= len) fail("Unterminated escape sequence")
                        when (val esc = input[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > len) fail("Incomplete unicode escape")
                                val hex = input.substring(pos, pos + 4)
                                val codePoint = hex.toIntOrNull(16) ?: fail("Invalid unicode escape \\u$hex")
                                sb.append(codePoint.toChar())
                                pos += 4
                            }
                            else -> fail("Invalid escape character '\\$esc'")
                        }
                    }
                    ch.code < 0x20 -> fail("Unescaped control character in string")
                    else -> sb.append(ch)
                }
            }
            fail("Unterminated string literal")
        }

        fun parseValue() {
            skipWs()
            if (pos >= len) fail("Unexpected end of JSON input")
            when (input[pos]) {
                '{' -> {
                    pos++
                    skipWs()
                    val keys = HashSet<String>()
                    if (pos < len && input[pos] == '}') {
                        pos++
                        return
                    }
                    while (true) {
                        skipWs()
                        val key = parseString()
                        if (!keys.add(key)) {
                            throw UnifiedRuleValidationException(
                                RefusalCode.CORRUPT_TABLE,
                                message = "Duplicate JSON key '$key' detected (last-writer-wins is forbidden)"
                            )
                        }
                        skipWs()
                        if (pos >= len || input[pos] != ':') fail("Expected ':' after key '$key'")
                        pos++
                        parseValue()
                        skipWs()
                        if (pos >= len) fail("Unterminated JSON object")
                        when (input[pos]) {
                            ',' -> pos++
                            '}' -> {
                                pos++
                                return
                            }
                            else -> fail("Expected ',' or '}' in object")
                        }
                    }
                }
                '[' -> {
                    pos++
                    skipWs()
                    if (pos < len && input[pos] == ']') {
                        pos++
                        return
                    }
                    while (true) {
                        parseValue()
                        skipWs()
                        if (pos >= len) fail("Unterminated JSON array")
                        when (input[pos]) {
                            ',' -> pos++
                            ']' -> {
                                pos++
                                return
                            }
                            else -> fail("Expected ',' or ']' in array")
                        }
                    }
                }
                '"' -> parseString()
                't' -> {
                    if (!input.startsWith("true", pos)) fail("Invalid literal")
                    pos += 4
                }
                'f' -> {
                    if (!input.startsWith("false", pos)) fail("Invalid literal")
                    pos += 5
                }
                'n' -> {
                    if (!input.startsWith("null", pos)) fail("Invalid literal")
                    pos += 4
                }
                '-', in '0'..'9' -> {
                    val start = pos
                    if (input[pos] == '-') pos++
                    if (pos >= len || input[pos] !in '0'..'9') fail("Invalid number")
                    if (input[pos] == '0') pos++ else while (pos < len && input[pos] in '0'..'9') pos++
                    if (pos < len && input[pos] == '.') {
                        pos++
                        if (pos >= len || input[pos] !in '0'..'9') fail("Invalid fractional number")
                        while (pos < len && input[pos] in '0'..'9') pos++
                    }
                    if (pos < len && (input[pos] == 'e' || input[pos] == 'E')) {
                        pos++
                        if (pos < len && (input[pos] == '+' || input[pos] == '-')) pos++
                        if (pos >= len || input[pos] !in '0'..'9') fail("Invalid exponent")
                        while (pos < len && input[pos] in '0'..'9') pos++
                    }
                    if (pos == start) fail("Empty number")
                }
                else -> fail("Unexpected token '${input[pos]}'")
            }
        }

        parseValue()
        skipWs()
        if (pos != len) fail("Unexpected trailing characters after JSON document")
    }
}
