package com.modporter.rules.unified

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Path

/**
 * A single validated, conflict-free edit emitted by [UnifiedRulePlanner].
 */
data class PlannedRuleEdit(
    val rule: UnifiedRule,
    val candidate: ResolutionCandidate,
    val afterText: String,
    val description: String = rule.description,
    val outputPath: Path? = candidate.outputPath
)

/**
 * A blocking refusal produced during planning, either by the resolver, guard enforcement,
 * target SDK verification, or single-writer conflict detection.
 */
data class PlannedRefusal(
    val ruleId: String,
    val code: RefusalCode,
    val location: SourceLocation,
    val reason: String
) {
    init {
        require(ruleId.isNotBlank()) { "PlannedRefusal.ruleId must not be blank" }
        require(reason.isNotBlank()) { "PlannedRefusal.reason must not be blank" }
    }

    fun formattedReason(): String = "[${code.name}] $reason"
}

/**
 * Complete deterministic planning output prior to any filesystem mutation.
 */
data class UnifiedPlan(
    val ruleSetId: String,
    val routeId: String,
    val edits: List<PlannedRuleEdit>,
    val refusals: List<PlannedRefusal>,
    val registeredRuleIds: Set<String>
) {
    val hasBlockingFindings: Boolean get() = refusals.isNotEmpty()

    /**
     * Materializes this plan as a [PassResult] integrated with [RuleExecution].
     * When [applied] is true and [hasBlockingFindings] is true, emits zero changes (fail closed).
     */
    fun toPassResult(passName: String, projectDir: Path, applied: Boolean): PassResult {
        val execution = RuleExecution()
        val changes = mutableListOf<Change>()
        val emitChanges = !applied || !hasBlockingFindings

        if (emitChanges) {
            for (edit in edits) {
                val rel = relativizeSafe(projectDir, edit.candidate.location.file)
                val match = execution.match(edit.rule.id, rel, edit.candidate.location.line)
                match.accept()
                changes += Change(
                    file = rel,
                    line = edit.candidate.location.line,
                    description = edit.description,
                    before = edit.candidate.beforeText,
                    after = edit.afterText,
                    confidence = edit.rule.confidence,
                    ruleId = edit.rule.id
                )
            }
        }

        for (refusal in refusals) {
            val rel = relativizeSafe(projectDir, refusal.location.file)
            val match = execution.match(refusal.ruleId, rel, refusal.location.line)
            match.refuse(refusal.formattedReason())
        }

        return execution.recordIn(
            PassResult(
                passName = passName,
                changes = changes,
                registeredRuleIds = registeredRuleIds
            )
        )
    }

    companion object {
        internal fun relativizeSafe(projectDir: Path, file: Path): Path {
            val normProject = projectDir.toAbsolutePath().normalize()
            val normFile = if (file.isAbsolute) file.normalize() else normProject.resolve(file).normalize()
            return if (normFile.startsWith(normProject)) normProject.relativize(normFile) else file.normalize()
        }
    }
}

/**
 * Computes the replacement preview text for a matched [UnifiedRule] and [ResolutionCandidate].
 */
fun interface UnifiedEditRenderer {
    fun renderAfterText(
        rule: UnifiedRule,
        candidate: ResolutionCandidate,
        match: ResolutionStatus.Match
    ): String
}

object DefaultUnifiedEditRenderer : UnifiedEditRenderer {
    override fun renderAfterText(
        rule: UnifiedRule,
        candidate: ResolutionCandidate,
        match: ResolutionStatus.Match
    ): String = when (rule.kind) {
        RuleKind.TYPE_RENAME -> rule.target!!.displayName()
        RuleKind.MEMBER_RENAME -> {
            val target = rule.target!!
            if ('#' in candidate.beforeText || '.' in candidate.beforeText && candidate.beforeText.contains(rule.source.owner)) {
                target.displayName()
            } else {
                target.member!!
            }
        }
        RuleKind.CALL_APPEND_LITERAL -> {
            val target = rule.target!!
            val literal = rule.literal!!
            rule.rewriteTemplate ?: "${target.member}(..., ${formatLiteral(literal)})"
        }
        RuleKind.CALL_REMOVE_LITERAL -> {
            val target = rule.target!!
            rule.rewriteTemplate ?: "${target.member}(...)"
        }
        RuleKind.CALL_REWRITE, RuleKind.METADATA_MAPPING, RuleKind.RESOURCE_FORMAT, RuleKind.CUSTOM_AST ->
            rule.rewriteTemplate ?: rule.target?.displayName() ?: candidate.beforeText
    }

    private fun formatLiteral(literal: LiteralValue): String =
        if (literal.type == "java.lang.String") "\"${literal.value}\"" else literal.value
}

/**
 * Deterministic planner with strict guard enforcement, target SDK verification,
 * and single-writer conflict detection across candidates, source AST spans, and output paths.
 */
class UnifiedRulePlanner(
    private val renderer: UnifiedEditRenderer = DefaultUnifiedEditRenderer
) {
    fun plan(
        projectDir: Path,
        ruleSet: UnifiedRuleSet,
        resolver: SymbolResolverAdapter
    ): UnifiedPlan {
        val validated = UnifiedRuleLoader.validate(ruleSet)
        val sortedRules = validated.rules.sortedWith(compareBy<UnifiedRule>({ it.priority }, { it.id }))
        val registeredIds = sortedRules.mapTo(linkedSetOf()) { it.id }

        val candidates = resolver.discoverCandidates(projectDir, validated).sortedWith(
            compareBy<ResolutionCandidate>(
                { UnifiedPlan.relativizeSafe(projectDir, it.location.file).toString().replace('\\', '/') },
                { it.location.startOffset },
                { it.location.endOffset },
                { it.location.line },
                { it.location.column },
                { it.location.nodeKey }
            )
        )

        val tentativeEdits = mutableListOf<PlannedRuleEdit>()
        val refusals = mutableListOf<PlannedRefusal>()

        for (candidate in candidates) {
            val candidateMatches = mutableListOf<PlannedRuleEdit>()
            var explicitRejectSeen = false

            for (rule in sortedRules) {
                when (val status = resolver.resolve(candidate, rule)) {
                    is ResolutionStatus.Unrelated -> Unit
                    is ResolutionStatus.Reject -> {
                        explicitRejectSeen = true
                        refusals += PlannedRefusal(
                            ruleId = rule.id,
                            code = status.code,
                            location = candidate.location,
                            reason = status.reason
                        )
                    }
                    is ResolutionStatus.Match -> {
                        val guardFailure = verifyMatchContracts(rule, candidate, status, resolver)
                        if (guardFailure != null) {
                            explicitRejectSeen = true
                            refusals += guardFailure
                        } else {
                            val afterText = renderer.renderAfterText(rule, candidate, status)
                            candidateMatches += PlannedRuleEdit(
                                rule = rule,
                                candidate = candidate,
                                afterText = afterText,
                                description = rule.description,
                                outputPath = candidate.outputPath
                            )
                        }
                    }
                }
            }

            when {
                candidateMatches.size > 1 -> {
                    val competing = candidateMatches.joinToString(", ") { it.rule.id }
                    for (edit in candidateMatches) {
                        refusals += PlannedRefusal(
                            ruleId = edit.rule.id,
                            code = RefusalCode.CONFLICTING_RULE,
                            location = candidate.location,
                            reason = "Single-writer conflict at ${candidate.location.nodeKey}: competing rules [$competing]"
                        )
                    }
                }
                candidateMatches.size == 1 -> {
                    tentativeEdits += candidateMatches.single()
                }
                !explicitRejectSeen -> {
                    val unmatched = resolver.resolveUnmatched(candidate, validated)
                    if (unmatched != null) {
                        refusals += PlannedRefusal(
                            ruleId = unmatched.ruleId,
                            code = unmatched.code,
                            location = candidate.location,
                            reason = unmatched.reason
                        )
                    }
                }
            }
        }

        // Single-writer conflict detection across AST spans and duplicate output paths.
        val conflictedIndices = linkedSetOf<Int>()

        // 1. Overlapping source spans or duplicate AST node keys within the same file.
        val byFile = tentativeEdits.withIndex().groupBy { (_, edit) ->
            UnifiedPlan.relativizeSafe(projectDir, edit.candidate.location.file).normalize()
        }
        for ((_, fileEdits) in byFile) {
            for (i in fileEdits.indices) {
                for (j in i + 1 until fileEdits.size) {
                    val first = fileEdits[i]
                    val second = fileEdits[j]
                    if (first.value.candidate.location.overlaps(second.value.candidate.location)) {
                        conflictedIndices += first.index
                        conflictedIndices += second.index
                        refusals += PlannedRefusal(
                            ruleId = first.value.rule.id,
                            code = RefusalCode.CONFLICTING_RULE,
                            location = first.value.candidate.location,
                            reason = "Single-writer span conflict with rule '${second.value.rule.id}' at ${second.value.candidate.location.nodeKey}"
                        )
                        refusals += PlannedRefusal(
                            ruleId = second.value.rule.id,
                            code = RefusalCode.CONFLICTING_RULE,
                            location = second.value.candidate.location,
                            reason = "Single-writer span conflict with rule '${first.value.rule.id}' at ${first.value.candidate.location.nodeKey}"
                        )
                    }
                }
            }
        }

        // 2. Duplicate emitted output paths across edits.
        val byOutputPath = tentativeEdits.withIndex()
            .filter { it.value.outputPath != null }
            .groupBy { (_, edit) ->
                UnifiedPlan.relativizeSafe(projectDir, edit.outputPath!!).normalize()
            }
        for ((outputPath, writers) in byOutputPath) {
            if (writers.size > 1) {
                val competing = writers.joinToString(", ") { it.value.rule.id }
                for (writer in writers) {
                    conflictedIndices += writer.index
                    refusals += PlannedRefusal(
                        ruleId = writer.value.rule.id,
                        code = RefusalCode.CONFLICTING_RULE,
                        location = writer.value.candidate.location,
                        reason = "Single-writer output conflict on '$outputPath': competing rules [$competing]"
                    )
                }
            }
        }

        val cleanEdits = tentativeEdits.withIndex()
            .filter { it.index !in conflictedIndices }
            .map { it.value }
            .sortedWith(
                compareBy<PlannedRuleEdit>(
                    { UnifiedPlan.relativizeSafe(projectDir, it.candidate.location.file).toString().replace('\\', '/') },
                    { it.candidate.location.startOffset },
                    { it.candidate.location.line },
                    { it.rule.priority },
                    { it.rule.id }
                )
            )

        val sortedRefusals = refusals.distinct().sortedWith(
            compareBy<PlannedRefusal>(
                { UnifiedPlan.relativizeSafe(projectDir, it.location.file).toString().replace('\\', '/') },
                { it.location.startOffset },
                { it.location.line },
                { it.ruleId },
                { it.code.name },
                { it.reason }
            )
        )

        return UnifiedPlan(
            ruleSetId = validated.id,
            routeId = validated.routeId,
            edits = cleanEdits,
            refusals = sortedRefusals,
            registeredRuleIds = registeredIds
        )
    }

    private fun verifyMatchContracts(
        rule: UnifiedRule,
        candidate: ResolutionCandidate,
        match: ResolutionStatus.Match,
        resolver: SymbolResolverAdapter
    ): PlannedRefusal? {
        val shadowed = match.resolvedType?.isShadowed == true || match.resolvedMember?.owner?.isShadowed == true
        if (shadowed) {
            val policy = rule.refusalPolicies[RefusalCode.SHADOWED_OWNER]
                ?: "Resolved symbol owner is shadowed"
            return PlannedRefusal(rule.id, RefusalCode.SHADOWED_OWNER, candidate.location, policy)
        }

        val missingGuards = rule.guards.filter { it !in match.satisfiedGuards }
        if (missingGuards.isNotEmpty()) {
            val code = refusalCodeForMissingGuard(missingGuards.first())
            val policy = rule.refusalPolicies[code]
                ?: "Required guards not proven: ${missingGuards.joinToString { it.name }}"
            return PlannedRefusal(
                ruleId = rule.id,
                code = code,
                location = candidate.location,
                reason = "$policy (missing guards: ${missingGuards.joinToString { it.wireName }})"
            )
        }

        if (GuardType.TARGET_SDK in rule.guards && rule.target != null && !resolver.isTargetSdkSymbolAvailable(rule.target)) {
            val policy = rule.refusalPolicies[RefusalCode.MISSING_TARGET_SDK]
                ?: "Target SDK symbol '${rule.target.displayName()}' is unavailable"
            return PlannedRefusal(
                ruleId = rule.id,
                code = RefusalCode.MISSING_TARGET_SDK,
                location = candidate.location,
                reason = "$policy (${rule.target.displayName()})"
            )
        }

        return null
    }

    private fun refusalCodeForMissingGuard(guard: GuardType): RefusalCode = when (guard) {
        GuardType.RESOLVED_OWNER -> RefusalCode.SHADOWED_OWNER
        GuardType.TARGET_SDK -> RefusalCode.MISSING_TARGET_SDK
        GuardType.LOADER_API -> RefusalCode.UNSUPPORTED_LOADER_API
        GuardType.PRESERVE_EVALUATION, GuardType.PRESERVE_COMMENTS -> RefusalCode.EVALUATION_ORDER_UNSAFE
        GuardType.TYPE_REFERENCE_ONLY,
        GuardType.SHARED_ENUM_DOMAIN,
        GuardType.SOURCE_NAMESPACE,
        GuardType.EXACT_OVERLOAD,
        GuardType.ORDINARY_PARAMETER,
        GuardType.EXACT_TRAILING_LITERAL,
        GuardType.NON_NULL_RECEIVER,
        GuardType.GENERATED_PROVENANCE -> RefusalCode.NON_LOSSLESS_FEATURE
    }
}
