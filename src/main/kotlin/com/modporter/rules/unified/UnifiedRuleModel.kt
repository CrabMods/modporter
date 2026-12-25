package com.modporter.rules.unified

import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.PlatformCoordinate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

const val UNIFIED_RULE_SCHEMA_ID = "modporter.unified-rules.v2"
const val UNIFIED_RULE_SCHEMA_VERSION = 2

/**
 * Serializer bridging [Confidence] into the additive unified-v2 JSON schema
 * without modifying [com.modporter.core.pipeline.Pass].
 */
object ConfidenceSerializer : KSerializer<Confidence> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.modporter.core.pipeline.Confidence", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Confidence) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): Confidence {
        val raw = decoder.decodeString()
        return Confidence.entries.firstOrNull { it.name == raw }
            ?: throw IllegalArgumentException("Unknown Confidence value: $raw")
    }
}

@Serializable
enum class RuleKind {
    TYPE_RENAME,
    MEMBER_RENAME,
    CALL_APPEND_LITERAL,
    CALL_REMOVE_LITERAL,
    CALL_REWRITE,
    METADATA_MAPPING,
    RESOURCE_FORMAT,
    CUSTOM_AST
}

@Serializable
enum class Reversibility {
    EXACT,
    GUARDED,
    PAIRED,
    ONE_WAY,
    UNKNOWN
}

@Serializable
enum class GuardType(val wireName: String) {
    RESOLVED_OWNER("resolved-owner"),
    TARGET_SDK("target-sdk"),
    TYPE_REFERENCE_ONLY("type-reference-only"),
    SHARED_ENUM_DOMAIN("shared-enum-domain"),
    SOURCE_NAMESPACE("source-namespace"),
    LOADER_API("loader-api"),
    EXACT_OVERLOAD("exact-overload"),
    ORDINARY_PARAMETER("ordinary-parameter"),
    PRESERVE_EVALUATION("preserve-evaluation"),
    PRESERVE_COMMENTS("preserve-comments"),
    EXACT_TRAILING_LITERAL("exact-trailing-literal"),
    NON_NULL_RECEIVER("non-null-receiver"),
    GENERATED_PROVENANCE("generated-provenance");

    companion object {
        private val byWireName = entries.associateBy { it.wireName }
        fun fromWireName(name: String): GuardType? = byWireName[name]
    }
}

@Serializable
enum class RefusalCode {
    SHADOWED_OWNER,
    MISSING_TARGET_SDK,
    AMBIGUOUS_TARGET,
    NON_LOSSLESS_FEATURE,
    UNSUPPORTED_LOADER_API,
    EVALUATION_ORDER_UNSAFE,
    CONFLICTING_RULE,
    CORRUPT_TABLE
}

@Serializable
data class SymbolRef(
    val owner: String,
    val member: String? = null,
    val parameters: List<String> = emptyList(),
    val returnType: String? = null,
    val namespace: String? = null,
    val wildcard: Boolean = false
) {
    /** Canonical collision-detection key preserving owner, member, arity/parameter types, wildcard, and namespace. */
    fun signatureKey(): String = buildString {
        if (!namespace.isNullOrBlank()) {
            append(namespace)
            append(':')
        }
        append(owner)
        if (wildcard) append(".*")
        if (member != null) {
            append('#')
            append(member)
            append('(')
            append(parameters.joinToString(","))
            append(')')
        }
    }

    /** Qualified textual rendering for default edits and diagnostics. */
    fun displayName(): String = buildString {
        append(owner)
        if (wildcard) append(".*")
        if (member != null) {
            append('#')
            append(member)
            if (parameters.isNotEmpty()) {
                append('(')
                append(parameters.joinToString(", "))
                append(')')
            }
        }
    }
}

@Serializable
data class LiteralValue(
    val type: String,
    val value: String
)

@Serializable
data class EvidenceRef(
    val kind: String,
    val location: String,
    val sha256: String? = null,
    val note: String? = null
)

sealed class ReverseProjection {
    data class Projected(val rule: UnifiedRule) : ReverseProjection()
    data class PairedRequired(
        val sourceRuleId: String,
        val reverseRuleId: String?,
        val reason: String
    ) : ReverseProjection()
    data class Refused(
        val sourceRuleId: String,
        val code: RefusalCode,
        val reason: String
    ) : ReverseProjection()
}

@Serializable
data class UnifiedRule(
    val id: String,
    val contractId: String? = null,
    val kind: RuleKind,
    val reversibility: Reversibility,
    val priority: Int = 0,
    @Serializable(with = ConfidenceSerializer::class)
    val confidence: Confidence = Confidence.HIGH,
    val source: SymbolRef,
    val additionalSources: List<SymbolRef> = emptyList(),
    val target: SymbolRef? = null,
    val literal: LiteralValue? = null,
    val rewriteTemplate: String? = null,
    val guards: List<GuardType>,
    val refusalPolicies: Map<RefusalCode, String>,
    val reverseRuleId: String? = null,
    val reverseRefusalReason: String? = null,
    val evidence: List<EvidenceRef> = emptyList(),
    val description: String
) {
    val allSources: List<SymbolRef>
        get() = listOf(source) + additionalSources

    /**
     * Pure review/projection inverse for this rule. Never registers or enables a route.
     * ONE_WAY and UNKNOWN rules always emit an explicit refusal instead of inventing a target.
     */
    fun projectReverse(): ReverseProjection = when (reversibility) {
        Reversibility.ONE_WAY -> ReverseProjection.Refused(
            sourceRuleId = id,
            code = if (additionalSources.isNotEmpty()) RefusalCode.AMBIGUOUS_TARGET else RefusalCode.NON_LOSSLESS_FEATURE,
            reason = reverseRefusalReason ?: "One-way rule $id has no proven inverse"
        )
        Reversibility.UNKNOWN -> ReverseProjection.Refused(
            sourceRuleId = id,
            code = RefusalCode.NON_LOSSLESS_FEATURE,
            reason = reverseRefusalReason ?: "Rule $id has unknown reversibility and cannot be inverted"
        )
        Reversibility.PAIRED -> ReverseProjection.PairedRequired(
            sourceRuleId = id,
            reverseRuleId = reverseRuleId,
            reason = "Paired rule $id requires its dedicated reverse implementation"
        )
        Reversibility.EXACT, Reversibility.GUARDED -> projectInvertibleRule()
    }

    private fun projectInvertibleRule(): ReverseProjection {
        val dst = target ?: return ReverseProjection.Refused(
            sourceRuleId = id,
            code = RefusalCode.NON_LOSSLESS_FEATURE,
            reason = "Rule $id has no concrete target symbol to invert"
        )
        if (additionalSources.isNotEmpty()) {
            return ReverseProjection.Refused(
                sourceRuleId = id,
                code = RefusalCode.AMBIGUOUS_TARGET,
                reason = "Many-to-one rule $id cannot be inverted unambiguously"
            )
        }
        return when (kind) {
            RuleKind.TYPE_RENAME, RuleKind.MEMBER_RENAME -> ReverseProjection.Projected(
                copy(
                    id = reverseRuleId ?: "$id.reverse",
                    source = dst,
                    additionalSources = emptyList(),
                    target = source,
                    reverseRuleId = id,
                    description = "Reverse of $id: ${dst.displayName()} -> ${source.displayName()}"
                )
            )
            RuleKind.CALL_APPEND_LITERAL -> {
                val lit = literal ?: return ReverseProjection.Refused(
                    id, RefusalCode.CORRUPT_TABLE, "Rule $id missing literal for inversion"
                )
                val reverseGuards = (guards + listOf(
                    GuardType.EXACT_TRAILING_LITERAL,
                    GuardType.PRESERVE_EVALUATION,
                    GuardType.PRESERVE_COMMENTS
                )).distinct()
                ReverseProjection.Projected(
                    copy(
                        id = reverseRuleId ?: "$id.reverse",
                        kind = RuleKind.CALL_REMOVE_LITERAL,
                        source = dst,
                        additionalSources = emptyList(),
                        target = source,
                        literal = lit,
                        guards = reverseGuards,
                        reverseRuleId = id,
                        description = "Reverse of $id: remove proven trailing literal ${lit.value} (${dst.displayName()} -> ${source.displayName()})"
                    )
                )
            }
            RuleKind.CALL_REMOVE_LITERAL -> {
                val lit = literal ?: return ReverseProjection.Refused(
                    id, RefusalCode.CORRUPT_TABLE, "Rule $id missing literal for inversion"
                )
                val reverseGuards = guards.filterNot { it == GuardType.EXACT_TRAILING_LITERAL }
                ReverseProjection.Projected(
                    copy(
                        id = reverseRuleId ?: "$id.reverse",
                        kind = RuleKind.CALL_APPEND_LITERAL,
                        source = dst,
                        additionalSources = emptyList(),
                        target = source,
                        literal = lit,
                        guards = reverseGuards,
                        reverseRuleId = id,
                        description = "Reverse of $id: append literal ${lit.value} (${dst.displayName()} -> ${source.displayName()})"
                    )
                )
            }
            RuleKind.CALL_REWRITE, RuleKind.METADATA_MAPPING, RuleKind.RESOURCE_FORMAT, RuleKind.CUSTOM_AST ->
                ReverseProjection.Refused(
                    sourceRuleId = id,
                    code = RefusalCode.NON_LOSSLESS_FEATURE,
                    reason = "Rule kind $kind cannot be auto-inverted; declare PAIRED with a dedicated reverse rule"
                )
        }
    }
}

@Serializable
data class UnifiedRuleSet(
    val schema: String = UNIFIED_RULE_SCHEMA_ID,
    val schemaVersion: Int = UNIFIED_RULE_SCHEMA_VERSION,
    val id: String,
    val routeId: String,
    val from: String,
    val to: String,
    val packId: String,
    val rules: List<UnifiedRule>
) {
    val sourceCoordinate: PlatformCoordinate get() = PlatformCoordinate.parse(from)
    val targetCoordinate: PlatformCoordinate get() = PlatformCoordinate.parse(to)

    /**
     * Projects every rule in this set into its reverse review projection, detecting any
     * reverse source collisions across projected rules instead of allowing last-writer-wins.
     */
    fun projectReverse(): List<ReverseProjection> {
        val raw = rules.map { it.projectReverse() }
        val projectedCounts = raw.filterIsInstance<ReverseProjection.Projected>()
            .groupingBy { it.rule.kind to it.rule.source.signatureKey() }
            .eachCount()
        return raw.map { projection ->
            if (projection is ReverseProjection.Projected) {
                val key = projection.rule.kind to projection.rule.source.signatureKey()
                if ((projectedCounts[key] ?: 0) > 1) {
                    ReverseProjection.Refused(
                        sourceRuleId = projection.rule.reverseRuleId ?: projection.rule.id,
                        code = RefusalCode.AMBIGUOUS_TARGET,
                        reason = "Reverse projection collision on ${projection.rule.kind} ${projection.rule.source.signatureKey()}"
                    )
                } else {
                    projection
                }
            } else {
                projection
            }
        }
    }
}
