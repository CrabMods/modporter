package com.modporter.rules.unified

import java.nio.file.Path

/**
 * Exact source span and structural node identity within a project file.
 * Used by [UnifiedRulePlanner] for deterministic ordering and single-writer conflict detection.
 */
data class SourceLocation(
    val file: Path,
    val line: Int,
    val column: Int = 1,
    val startOffset: Int,
    val endOffset: Int,
    val nodeKey: String
) {
    init {
        require(line >= 1) { "line must be >= 1, got $line" }
        require(column >= 1) { "column must be >= 1, got $column" }
        require(startOffset >= 0) { "startOffset must be >= 0, got $startOffset" }
        require(endOffset >= startOffset) { "endOffset ($endOffset) must be >= startOffset ($startOffset)" }
        require(nodeKey.isNotBlank()) { "nodeKey must not be blank" }
    }

    /** True when both locations refer to the same file and either the same AST node or overlapping character spans. */
    fun overlaps(other: SourceLocation): Boolean {
        if (file.normalize() != other.file.normalize()) return false
        if (nodeKey == other.nodeKey) return true
        val thisEmpty = startOffset == endOffset
        val otherEmpty = other.startOffset == other.endOffset
        return when {
            thisEmpty && otherEmpty -> startOffset == other.startOffset
            thisEmpty -> startOffset >= other.startOffset && startOffset < other.endOffset
            otherEmpty -> other.startOffset >= startOffset && other.startOffset < endOffset
            else -> startOffset < other.endOffset && other.startOffset < endOffset
        }
    }
}

/**
 * Loader- and AST-frontend-agnostic representation of a resolved source type.
 */
data class ResolvedType(
    val qualifiedName: String,
    val namespace: String? = null,
    val isWildcard: Boolean = false,
    val declaredInSdk: Boolean = true,
    val isShadowed: Boolean = false
) {
    init {
        require(qualifiedName.isNotBlank()) { "ResolvedType.qualifiedName must not be blank" }
    }
}

/**
 * Loader- and AST-frontend-agnostic representation of a resolved source member (method, field, or constructor).
 */
data class ResolvedMember(
    val owner: ResolvedType,
    val name: String,
    val parameterTypes: List<String> = emptyList(),
    val returnType: String? = null,
    val isStatic: Boolean = false,
    val declaredInSdk: Boolean = true
) {
    init {
        require(name.isNotBlank()) { "ResolvedMember.name must not be blank" }
    }
}

/**
 * Three-valued resolution outcome:
 * - [Match]: Owner and symbol matched AND required proofs were collected.
 * - [Unrelated]: Confirmed unrelated symbol; leave source untouched.
 * - [Reject]: Relevant or unresolved/ambiguous construct; fail closed with explicit [RefusalCode].
 *
 * Unknown or unresolved ownership must NEVER be classified as [Unrelated].
 */
sealed class ResolutionStatus {
    data class Match(
        val resolvedType: ResolvedType? = null,
        val resolvedMember: ResolvedMember? = null,
        val satisfiedGuards: Set<GuardType> = emptySet(),
        val detail: String = ""
    ) : ResolutionStatus()

    data class Unrelated(
        val reason: String = ""
    ) : ResolutionStatus()

    data class Reject(
        val code: RefusalCode,
        val reason: String
    ) : ResolutionStatus() {
        init {
            require(reason.isNotBlank()) { "ResolutionStatus.Reject reason must not be blank" }
        }
    }
}

/**
 * Optional explicit refusal produced when a candidate belongs to a managed API namespace
 * (for example `cpw.mods.fml.*`) yet matches no approved rule in the [UnifiedRuleSet].
 */
data class UnmatchedRefusal(
    val ruleId: String,
    val code: RefusalCode,
    val reason: String
) {
    init {
        require(ruleId.isNotBlank()) { "UnmatchedRefusal.ruleId must not be blank" }
        require(reason.isNotBlank()) { "UnmatchedRefusal.reason must not be blank" }
    }
}

/**
 * A single source-level candidate discovered by a backend AST/file frontend.
 */
data class ResolutionCandidate(
    val location: SourceLocation,
    val beforeText: String,
    val observedSymbol: SymbolRef,
    val outputPath: Path? = null,
    val metadata: Map<String, String> = emptyMap()
)

/**
 * Clean loader- and AST-agnostic boundary between `:engine` planning and backend-specific
 * frontends (Forge JavaParser 3.26.4, NeoForge relocated JavaParser 3.28.2, Fabric Loom/Yarn).
 */
interface SymbolResolverAdapter {
    val backendId: String

    /** Verify that [target] is declared in the pinned target SDK/classpath. */
    fun isTargetSdkSymbolAvailable(target: SymbolRef): Boolean

    /** Discover candidate sites within [projectDir] relevant to [ruleSet]. */
    fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate>

    /** Resolve [candidate] against a single [rule] using three-valued semantics. */
    fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus

    /**
     * Called when no rule in [ruleSet] matched or explicitly rejected [candidate].
     * Return a non-null [UnmatchedRefusal] when the candidate still belongs to a managed
     * legacy/loader namespace that must fail closed instead of silently passing through.
     */
    fun resolveUnmatched(candidate: ResolutionCandidate, ruleSet: UnifiedRuleSet): UnmatchedRefusal? = null
}
