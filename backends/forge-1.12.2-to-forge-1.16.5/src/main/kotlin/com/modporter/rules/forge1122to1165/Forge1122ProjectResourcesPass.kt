package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Path

/**
 * Project assets form one write boundary, not a sequence of independently committed passes.
 * Prepare every selected role first. Keep each writer's undo scope open around the next writer
 * and the final checks, including unchanged inputs, previously installed files and absent roles.
 * This coordinates ordinary exceptions, not process crashes or arbitrary concurrent writes.
 */
internal abstract class Forge1122ProjectResourcesPass : OutcomeGatePass {
    protected class Scope private constructor(
        val id: String,
        val anchor: String,
        val prepare: (Path, StableProjectAttribution.Session) -> Plan,
    ) {
        constructor(id: String, anchor: String, prepare: (Path) -> Plan) :
            this(id, anchor, { module, _ -> prepare(module) })
        constructor(id: String, prepare: (Path) -> Plan) : this(id, "src/main/resources/assets", prepare)

        companion object {
            fun attributed(id: String, anchor: String, prepare: (Path, StableProjectAttribution.Session) -> Plan) =
                Scope(id, anchor, prepare)
        }
    }
    /** Paths proved by a reader, distinct from paths changed by a writer. */
    protected class Assets(
        val inputs: Set<Path>,
        val additions: Set<Path> = emptySet(),
        val localSprites: Set<Path> = emptySet(),
    )
    protected class Plan(
        val changes: List<Change>,
        val note: ReportNote?,
        val verify: (installed: Boolean, modelEdits: Map<Path, ByteArray>) -> Unit,
        val install: (finish: () -> Unit) -> Unit,
        // The variant role reads companion models. Only an explicit model writer can
        // declare their exact post-install bytes; membership checks remain in force.
        val modelEdits: Map<Path, ByteArray> = emptyMap(),
        val assets: Assets? = null,
        val checkPack: ((List<Assets>, installed: Boolean) -> Unit)? = null,
        val sourceGraph: NativeSubscriptionCohort? = null,
    ) {
        companion object {
            fun observedSources(graph: NativeSubscriptionCohort, note: ReportNote): Plan {
                graph.freezeAsCaller()
                return Plan(emptyList(), note, { installed, _ -> graph.verify(installed) },
                    graph::install, sourceGraph = graph)
            }

            fun sources(graph: NativeSubscriptionCohort, note: ReportNote): Plan {
                require(graph.held.isEmpty()) { graph.held.joinToString("; ") }
                return Plan(graph.changes.toList(), note.takeIf { graph.changes.isNotEmpty() },
                    { installed, _ -> graph.verify(installed) }, graph::install, sourceGraph = graph)
            }

            fun absent(verify: () -> Unit) = Plan(emptyList(), null, { _, _ -> verify() }, { it() })
        }
    }

    protected fun directionAccess(module: Path): Plan {
        val directive = StockDirectionDirective(module)
        val file = directive.file
        val changes = if (directive.present) emptyList() else listOf(
            Change(file, 1, "Expose the target native ordinal array, retaining static and final",
                "absent", StockDirectionDirective.TEXT.trim(), Confidence.HIGH, StockDirectionDirective.RULE),
        )
        val assets = if (directive.present) Assets(setOf(file)) else Assets(emptySet(), setOf(file))
        return Plan(changes, ReportNote("Shared direction table access",
            "Use this exact access transformer in ForgeGradle as well as the packaged META-INF resource. " +
                "This does not modify the build script or prove patched Forge linkage."),
            { installed, _ -> directive.verify(installed) }, directive::install, assets = assets,
            checkPack = { _, installed -> directive.verify(installed) })
    }

    protected abstract val scopes: List<Scope>
    final override val registeredRuleIds get() = scopes.map { it.id }.toSet()
    final override fun analyze(projectDir: Path) = analyze(projectDir, emptyList())
    final override fun apply(projectDir: Path) = apply(projectDir, emptyList())
    final override fun analyze(projectDir: Path, precedingResults: List<PassResult>) =
        run(projectDir, precedingResults, false)
    final override fun apply(projectDir: Path, precedingResults: List<PassResult>) =
        run(projectDir, precedingResults, true)

    private fun run(module: Path, prior: List<PassResult>, write: Boolean): PassResult {
        if (prior.any { it.errorCount != 0 || it.skipped.isNotEmpty() }) {
            return PassResult(name, emptyList(), notes = listOf(ReportNote("Project resources",
                "Not run: an earlier migration reported errors, refusals or skipped source shapes.")))
        }
        val execution = RuleExecution()
        fun anchor(id: String) = module.resolve(scopes.single { it.id == id }.anchor)
        val prepared = linkedMapOf<String, Plan>()
        var current = scopes.first().id
        try {
            val modelEdits = linkedMapOf<Path, ByteArray>()
            val owners = mutableSetOf<Path>()
            var javaOwner: String? = null
            // The pack format speaks for the whole selected resource root, not just
            // the files that happened to need textual changes in this invocation.
            fun checkPack(installed: Boolean) {
                for ((id, plan) in prepared) {
                    val check = plan.checkPack ?: continue
                    current = id
                    check(prepared.values.mapNotNull { it.assets }, installed)
                }
            }
            // No AST or file manager escapes preview/apply. Close before the first write,
            // including when a consumer, a binary witness or the target compiler refuses.
            StableProjectAttribution.Session().use { session ->
                for (scope in scopes) {
                    current = scope.id
                    val plan = scope.prepare(module, session)
                    prepared[current] = plan
                    plan.verify(false, emptyMap())
                    plan.sourceGraph?.let { graph ->
                        val primary = javaOwner
                        if (primary == null) javaOwner = current
                        else requireNotNull(prepared.getValue(primary).sourceGraph).include(graph)
                    }
                    val paths = plan.changes.map { it.file }.toSet()
                    require(paths.all(owners::add)) { "Conflicting project resource writers" }
                    if (plan.modelEdits.isNotEmpty()) {
                        require(current == Forge1122ProjectStockTexturesPass.RULE && paths == plan.modelEdits.keys) {
                            "Unbound model replacements"
                        }
                        modelEdits.putAll(plan.modelEdits)
                    }
                }
                checkPack(false)
                javaOwner?.let { id ->
                    requireNotNull(prepared.getValue(id).sourceGraph).verifyProjection { current = it }
                }
            }
            // The Java graph has one installer even if its first reader had no edits.
            val javaWrites = prepared.values.any { it.sourceGraph != null && it.changes.isNotEmpty() }
            val writes = prepared.entries.filter { (id, plan) ->
                if (plan.sourceGraph == null) plan.changes.isNotEmpty() else id == javaOwner && javaWrites
            }
            fun install(index: Int) {
                if (index < writes.size) {
                    val entry = writes[index]
                    current = entry.key
                    entry.value.install { install(index + 1) }
                } else {
                    for ((id, plan) in prepared) {
                        current = id
                        if (plan.sourceGraph == null) plan.verify(true, modelEdits)
                    }
                    checkPack(true)
                    // A later resource verifier can observe (or cause) a changed read-only Java
                    // peer. Recheck the unified graph at the boundary, with every undo still open.
                    javaOwner?.let { id ->
                        current = id
                        prepared.getValue(id).verify(true, modelEdits)
                    }
                }
            }
            if (write && writes.isNotEmpty()) install(0)
        } catch (e: Exception) {
            val reason = e.message?.takeIf { it.isNotBlank() } ?: "Cannot verify the project resource transaction"
            execution.match(current, anchor(current), 1).refuse(reason)
            for ((id, plan) in prepared) {
                if (id != current && plan.note != null) {
                    execution.match(id, anchor(id), 1).refuse("Resource transaction blocked by $current")
                }
            }
            return execution.recordIn(PassResult(name, emptyList()))
        }
        for ((id, plan) in prepared) {
            if (plan.note != null) execution.match(id, anchor(id), 1).accept()
        }
        return execution.recordIn(PassResult(name, prepared.values.flatMap { it.changes },
            notes = prepared.values.mapNotNull { it.note }))
    }

    companion object {
        fun combine(passes: List<Forge1122ProjectResourcesPass>): Forge1122ProjectResourcesPass {
            require(passes.isNotEmpty())
            if (passes.size == 1) return passes.single()
            val ordered = passes.sortedBy { it.order }
            val roles = ordered.flatMap { it.scopes }
            require(roles.distinctBy { it.id }.size == roles.size) { "Duplicate project resource role" }
            return object : Forge1122ProjectResourcesPass() {
                override val name = "Forge 1.12.2 coordinated project resources"
                override val order = ordered.first().order
                override val scopes = roles
            }
        }
    }
}
