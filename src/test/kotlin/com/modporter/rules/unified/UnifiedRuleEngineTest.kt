package com.modporter.rules.unified

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pipeline
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UnifiedRuleEngineTest {
    @TempDir
    lateinit var tempDir: Path

    private val defaultEvidence = listOf(
        EvidenceRef(
            kind = "contract",
            location = "docs/rules/contracts/minecraft.resource-location.json",
            sha256 = "a".repeat(64)
        )
    )

    private fun typeRenameRule(
        id: String = "neo.resource-location",
        fromOwner: String = "net.minecraft.resources.ResourceLocation",
        toOwner: String = "net.minecraft.resources.Identifier",
        priority: Int = 0,
        reversibility: Reversibility = Reversibility.GUARDED,
        additionalSources: List<SymbolRef> = emptyList(),
        reverseRefusalReason: String? = null
    ) = UnifiedRule(
        id = id,
        contractId = "minecraft.resource-location",
        kind = RuleKind.TYPE_RENAME,
        reversibility = reversibility,
        priority = priority,
        confidence = Confidence.HIGH,
        source = SymbolRef(owner = fromOwner, namespace = "mojang"),
        additionalSources = additionalSources,
        target = SymbolRef(owner = toOwner, namespace = "unobfuscated"),
        guards = listOf(GuardType.RESOLVED_OWNER, GuardType.TARGET_SDK, GuardType.TYPE_REFERENCE_ONLY),
        refusalPolicies = mapOf(
            RefusalCode.SHADOWED_OWNER to "Owner is shadowed by a local or conflicting declaration",
            RefusalCode.MISSING_TARGET_SDK to "Target SDK does not declare destination type",
            RefusalCode.AMBIGUOUS_TARGET to "Multiple source types map to the same destination"
        ),
        reverseRefusalReason = reverseRefusalReason,
        evidence = defaultEvidence,
        description = "Rename $fromOwner to $toOwner"
    )

    private fun appendLiteralRule(id: String = "neo.nbt.get-string") = UnifiedRule(
        id = id,
        contractId = "minecraft.nbt.compound.read-string",
        kind = RuleKind.CALL_APPEND_LITERAL,
        reversibility = Reversibility.GUARDED,
        priority = 10,
        confidence = Confidence.HIGH,
        source = SymbolRef(
            owner = "net.minecraft.nbt.CompoundTag",
            member = "getString",
            parameters = listOf("java.lang.String"),
            returnType = "java.lang.String"
        ),
        target = SymbolRef(
            owner = "net.minecraft.nbt.CompoundTag",
            member = "getStringOr",
            parameters = listOf("java.lang.String", "java.lang.String"),
            returnType = "java.lang.String"
        ),
        literal = LiteralValue(type = "java.lang.String", value = ""),
        guards = listOf(
            GuardType.RESOLVED_OWNER,
            GuardType.TARGET_SDK,
            GuardType.EXACT_OVERLOAD,
            GuardType.PRESERVE_EVALUATION,
            GuardType.PRESERVE_COMMENTS
        ),
        refusalPolicies = mapOf(
            RefusalCode.SHADOWED_OWNER to "CompoundTag receiver is shadowed or unresolved",
            RefusalCode.MISSING_TARGET_SDK to "Target SDK missing CompoundTag.getStringOr",
            RefusalCode.EVALUATION_ORDER_UNSAFE to "Argument evaluation or comments cannot be preserved"
        ),
        evidence = listOf(
            EvidenceRef(kind = "contract", location = "docs/rules/contracts/minecraft.nbt.compound.read-string.json")
        ),
        description = "Migrate CompoundTag.getString(key) to CompoundTag.getStringOr(key, \"\")"
    )

    private fun sampleRuleSet(
        rules: List<UnifiedRule> = listOf(typeRenameRule()),
        routeId: String = "neoforge-1.21.1-to-neoforge-26.1.2",
        from: String = "neoforge@1.21.1",
        to: String = "neoforge@26.1.2",
        packId: String = "neoforge1211-neoforge2612"
    ) = UnifiedRuleSet(
        id = "neo-pilot-v2",
        routeId = routeId,
        from = from,
        to = to,
        packId = packId,
        rules = rules
    )

    @Test
    fun `valid rule set loads, encodes round-trip, and executes cleanly through Pass and Pipeline`() {
        val original = sampleRuleSet(listOf(appendLiteralRule(), typeRenameRule()))
        val json = UnifiedRuleLoader.encode(original)
        val reloaded = UnifiedRuleLoader.load(json)
        assertEquals(original, reloaded)

        val javaFile = tempDir.resolve("src/main/java/example/Demo.java")
        javaFile.parent.createDirectories()
        javaFile.writeText("import net.minecraft.resources.ResourceLocation;\nclass Demo {}\n")

        val resolver = object : SymbolResolverAdapter {
            override val backendId = "test-resolver"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> =
                listOf(
                    ResolutionCandidate(
                        location = SourceLocation(javaFile, line = 1, column = 8, startOffset = 7, endOffset = 47, nodeKey = "import:1"),
                        beforeText = "net.minecraft.resources.ResourceLocation",
                        observedSymbol = SymbolRef("net.minecraft.resources.ResourceLocation", namespace = "mojang")
                    )
                )

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                if (rule.id == "neo.resource-location") {
                    ResolutionStatus.Match(
                        resolvedType = ResolvedType("net.minecraft.resources.ResourceLocation", namespace = "mojang"),
                        satisfiedGuards = rule.guards.toSet()
                    )
                } else {
                    ResolutionStatus.Unrelated("Different symbol")
                }
        }

        var executorCalls = 0
        val adapter = UnifiedRulePassAdapter(
            name = "Unified NeoForge Pilot",
            order = 50,
            ruleSet = reloaded,
            resolver = resolver,
            executor = { projectDir, plan ->
                executorCalls++
                val updated = javaFile.readText().replace(
                    "net.minecraft.resources.ResourceLocation",
                    "net.minecraft.resources.Identifier"
                )
                javaFile.writeText(updated)
                val changes = plan.edits.map { edit ->
                    Change(
                        file = projectDir.relativize(edit.candidate.location.file),
                        line = edit.candidate.location.line,
                        description = edit.description,
                        before = edit.candidate.beforeText,
                        after = edit.afterText,
                        confidence = edit.rule.confidence,
                        ruleId = edit.rule.id
                    )
                }
                UnifiedExecutionOutcome(changes)
            }
        )

        // Registered rule IDs are exposed in deterministic (priority, id) order.
        assertEquals(listOf("neo.resource-location", "neo.nbt.get-string"), adapter.registeredRuleIds.toList())

        // Analyze does not invoke executor or mutate files.
        val dryResult = adapter.analyze(tempDir)
        assertEquals(0, executorCalls)
        assertEquals(1, dryResult.changeCount)
        assertEquals(0, dryResult.errorCount)
        assertEquals(emptyList(), dryResult.fallbacks)
        assertTrue(javaFile.readText().contains("ResourceLocation"))

        // Route scoping via MigrationContext rejects mismatched routes and accepts exact route.
        val matchingPlan = MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"),
            PlatformCoordinate("neoforge", "26.1.2")
        )
        val matchingContext = MigrationEngine.context(matchingPlan, allowExperimental = true)
        assertTrue(adapter.isApplicable(tempDir, matchingContext))

        val otherPlan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.7.10"),
            PlatformCoordinate("forge", "1.8.9")
        )
        val otherContext = MigrationEngine.context(otherPlan, allowExperimental = true)
        assertFalse(adapter.isApplicable(tempDir, otherContext))

        // Execute through standard Pipeline without any change to Pipeline or Pass.
        val pipelineResult = Pipeline(
            passes = listOf(adapter),
            dryRun = false,
            pipelineName = "UnifiedTest",
            migrationContext = matchingContext
        ).run(tempDir)
        assertEquals(1, executorCalls)
        assertEquals(0, pipelineResult.totalErrors)
        assertEquals(1, pipelineResult.totalChanges)
        assertTrue(javaFile.readText().contains("net.minecraft.resources.Identifier"))

        val outcomes = pipelineResult.passResults.single().ruleOutcomes().associateBy { it.ruleId }
        assertEquals(1, outcomes.getValue("neo.resource-location").accepted)
        assertEquals(1, outcomes.getValue("neo.resource-location").changes)
        assertEquals(0, outcomes.getValue("neo.resource-location").refused)
        assertEquals(0, outcomes.getValue("neo.resource-location").fallbacks)
        assertTrue(outcomes.getValue("neo.nbt.get-string").registered)
        assertEquals(0, outcomes.getValue("neo.nbt.get-string").changes)
    }

    @Test
    fun `unrelated symbols are untouched with zero changes and zero refusals`() {
        val javaFile = tempDir.resolve("src/main/java/example/UserType.java")
        javaFile.parent.createDirectories()
        val original = "package example;\nclass ResourceLocation {}\n"
        javaFile.writeText(original)

        val resolver = object : SymbolResolverAdapter {
            override val backendId = "unrelated-test"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                ResolutionCandidate(
                    location = SourceLocation(javaFile, 2, 7, 23, 39, "type:2"),
                    beforeText = "example.ResourceLocation",
                    observedSymbol = SymbolRef("example.ResourceLocation")
                )
            )

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) =
                ResolutionStatus.Unrelated("User-defined class example.ResourceLocation")
        }

        var executorCalled = false
        val pass = UnifiedRulePassAdapter(
            name = "Unrelated Test",
            order = 10,
            ruleSet = sampleRuleSet(),
            resolver = resolver,
            executor = { _, _ ->
                executorCalled = true
                UnifiedExecutionOutcome(emptyList())
            }
        )

        val result = pass.apply(tempDir)
        assertFalse(executorCalled)
        assertEquals(0, result.changeCount)
        assertEquals(0, result.errorCount)
        assertEquals(original, javaFile.readText())
    }

    @Test
    fun `shadowed owner and missing target SDK refuse explicitly and write zero files`() {
        val javaFile = tempDir.resolve("src/main/java/example/Shadowed.java")
        javaFile.parent.createDirectories()
        val original = "import net.minecraft.resources.ResourceLocation;\nclass Shadowed { class ResourceLocation {} }\n"
        javaFile.writeText(original)

        // Case 1: Resolver marks ResolvedType.isShadowed = true inside Match -> planner still refuses!
        val shadowedResolver = object : SymbolResolverAdapter {
            override val backendId = "shadowed-test"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                ResolutionCandidate(
                    location = SourceLocation(javaFile, 1, 8, 7, 47, "import:1"),
                    beforeText = "net.minecraft.resources.ResourceLocation",
                    observedSymbol = SymbolRef("net.minecraft.resources.ResourceLocation")
                )
            )

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) =
                ResolutionStatus.Match(
                    resolvedType = ResolvedType("net.minecraft.resources.ResourceLocation", isShadowed = true),
                    satisfiedGuards = rule.guards.toSet()
                )
        }

        var writes = 0
        val shadowedPass = UnifiedRulePassAdapter(
            name = "Shadowed Pass",
            order = 10,
            ruleSet = sampleRuleSet(),
            resolver = shadowedResolver,
            executor = { _, _ -> writes++; UnifiedExecutionOutcome(emptyList()) }
        )

        val shadowedResult = shadowedPass.apply(tempDir)
        assertEquals(0, writes)
        assertEquals(0, shadowedResult.changeCount)
        assertEquals(1, shadowedResult.refusals.size)
        assertTrue(shadowedResult.refusals.single().reason.contains("[SHADOWED_OWNER]"))
        assertEquals(original, javaFile.readText())

        // Case 2: Target SDK lacks destination symbol -> planner refuses MISSING_TARGET_SDK!
        val missingSdkResolver = object : SymbolResolverAdapter {
            override val backendId = "missing-sdk-test"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = false
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                ResolutionCandidate(
                    location = SourceLocation(javaFile, 1, 8, 7, 47, "import:1"),
                    beforeText = "net.minecraft.resources.ResourceLocation",
                    observedSymbol = SymbolRef("net.minecraft.resources.ResourceLocation")
                )
            )

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) =
                ResolutionStatus.Match(
                    resolvedType = ResolvedType("net.minecraft.resources.ResourceLocation"),
                    satisfiedGuards = rule.guards.toSet()
                )
        }

        val missingSdkPass = UnifiedRulePassAdapter(
            name = "Missing SDK Pass",
            order = 10,
            ruleSet = sampleRuleSet(),
            resolver = missingSdkResolver,
            executor = { _, _ -> writes++; UnifiedExecutionOutcome(emptyList()) }
        )

        val sdkResult = missingSdkPass.apply(tempDir)
        assertEquals(0, writes)
        assertEquals(0, sdkResult.changeCount)
        assertEquals(1, sdkResult.refusals.size)
        assertTrue(sdkResult.refusals.single().reason.contains("[MISSING_TARGET_SDK]"))

        // Case 3: Missing evaluation-order guard refuses EVALUATION_ORDER_UNSAFE rather than weakening!
        val missingGuardResolver = object : SymbolResolverAdapter {
            override val backendId = "missing-guard-test"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                ResolutionCandidate(
                    location = SourceLocation(javaFile, 2, 1, 50, 70, "call:2"),
                    beforeText = "tag.getString(k)",
                    observedSymbol = SymbolRef("net.minecraft.nbt.CompoundTag", "getString", listOf("java.lang.String"))
                )
            )

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) =
                ResolutionStatus.Match(
                    resolvedMember = ResolvedMember(
                        owner = ResolvedType("net.minecraft.nbt.CompoundTag"),
                        name = "getString",
                        parameterTypes = listOf("java.lang.String")
                    ),
                    // Omit PRESERVE_EVALUATION intentionally
                    satisfiedGuards = rule.guards.filterNot { it == GuardType.PRESERVE_EVALUATION }.toSet()
                )
        }

        val guardPass = UnifiedRulePassAdapter(
            name = "Missing Guard Pass",
            order = 10,
            ruleSet = sampleRuleSet(listOf(appendLiteralRule())),
            resolver = missingGuardResolver,
            executor = { _, _ -> writes++; UnifiedExecutionOutcome(emptyList()) }
        )

        val guardResult = guardPass.apply(tempDir)
        assertEquals(0, writes)
        assertEquals(1, guardResult.refusals.size)
        assertTrue(guardResult.refusals.single().reason.contains("[EVALUATION_ORDER_UNSAFE]"))
    }

    @Test
    fun `single-writer conflicts on same node, overlapping span, and duplicate output path fail closed before writes`() {
        val fileA = tempDir.resolve("src/main/java/example/Conflict.java")
        val fileB = tempDir.resolve("src/main/java/example/Second.java")
        fileA.parent.createDirectories()
        fileA.writeText("class Conflict {}\n")
        fileB.writeText("class Second {}\n")

        val rule1 = typeRenameRule(id = "rule-alpha", fromOwner = "a.Alpha", toOwner = "b.Alpha2")
        val rule2 = typeRenameRule(id = "rule-beta", fromOwner = "a.Beta", toOwner = "b.Beta2")
        val ruleSet = sampleRuleSet(listOf(rule1, rule2))

        // 1. Two rules matching the exact same candidate.
        val sameCandidateResolver = object : SymbolResolverAdapter {
            override val backendId = "conflict-same-node"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                ResolutionCandidate(
                    location = SourceLocation(fileA, 1, 1, 0, 10, "node:1"),
                    beforeText = "a.Alpha",
                    observedSymbol = SymbolRef("a.Alpha")
                )
            )

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) =
                ResolutionStatus.Match(satisfiedGuards = rule.guards.toSet())
        }
        var executed = false
        val sameNodeRes = UnifiedRulePassAdapter(
            "Same Node Conflict", 10, ruleSet, sameCandidateResolver,
            executor = { _, _ -> executed = true; UnifiedExecutionOutcome(emptyList()) }
        ).apply(tempDir)
        assertFalse(executed)
        assertEquals(0, sameNodeRes.changeCount)
        assertEquals(2, sameNodeRes.refusals.size)
        assertTrue(sameNodeRes.refusals.all { "[CONFLICTING_RULE]" in it.reason })

        // 2. Overlapping AST character spans in the same file.
        val overlappingSpanResolver = object : SymbolResolverAdapter {
            override val backendId = "conflict-overlap-span"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                ResolutionCandidate(
                    location = SourceLocation(fileA, 1, 1, 10, 30, "outer:1"),
                    beforeText = "a.Alpha",
                    observedSymbol = SymbolRef("a.Alpha")
                ),
                ResolutionCandidate(
                    location = SourceLocation(fileA, 1, 15, 20, 40, "inner:1"),
                    beforeText = "a.Beta",
                    observedSymbol = SymbolRef("a.Beta")
                )
            )

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                if (candidate.observedSymbol.owner == rule.source.owner) {
                    ResolutionStatus.Match(satisfiedGuards = rule.guards.toSet())
                } else {
                    ResolutionStatus.Unrelated()
                }
        }
        val overlapRes = UnifiedRulePassAdapter(
            "Overlap Conflict", 10, ruleSet, overlappingSpanResolver,
            executor = { _, _ -> executed = true; UnifiedExecutionOutcome(emptyList()) }
        ).apply(tempDir)
        assertFalse(executed)
        assertEquals(0, overlapRes.changeCount)
        assertEquals(2, overlapRes.refusals.size)
        assertTrue(overlapRes.refusals.all { "[CONFLICTING_RULE]" in it.reason })

        // 3. Duplicate emitted outputPath across different source files.
        val sharedOut = tempDir.resolve("src/main/resources/assets/mod/models/item/shared.json")
        val dupOutputResolver = object : SymbolResolverAdapter {
            override val backendId = "conflict-dup-output"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                ResolutionCandidate(
                    location = SourceLocation(fileA, 1, 1, 0, 5, "a:1"),
                    beforeText = "a.Alpha",
                    observedSymbol = SymbolRef("a.Alpha"),
                    outputPath = sharedOut
                ),
                ResolutionCandidate(
                    location = SourceLocation(fileB, 1, 1, 0, 5, "b:1"),
                    beforeText = "a.Beta",
                    observedSymbol = SymbolRef("a.Beta"),
                    outputPath = sharedOut
                )
            )

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                if (candidate.observedSymbol.owner == rule.source.owner) {
                    ResolutionStatus.Match(satisfiedGuards = rule.guards.toSet())
                } else {
                    ResolutionStatus.Unrelated()
                }
        }
        val dupOutRes = UnifiedRulePassAdapter(
            "Duplicate Output Conflict", 10, ruleSet, dupOutputResolver,
            executor = { _, _ -> executed = true; UnifiedExecutionOutcome(emptyList()) }
        ).apply(tempDir)
        assertFalse(executed)
        assertEquals(0, dupOutRes.changeCount)
        assertEquals(2, dupOutRes.refusals.size)
        assertTrue(dupOutRes.refusals.all { "[CONFLICTING_RULE]" in it.reason && "shared.json" in it.reason })
    }

    @Test
    fun `round-trip reversibility projects invertible rules and refuses ONE_WAY, UNKNOWN, and PAIRED auto-inversion`() {
        val rename = typeRenameRule()
        val renameRev = assertIs<ReverseProjection.Projected>(rename.projectReverse()).rule
        assertEquals(rename.target, renameRev.source)
        assertEquals(rename.source, renameRev.target)
        val renameBack = assertIs<ReverseProjection.Projected>(renameRev.projectReverse()).rule
        assertEquals(rename.source, renameBack.source)
        assertEquals(rename.target, renameBack.target)

        // CALL_APPEND_LITERAL <-> CALL_REMOVE_LITERAL round-trip
        val append = appendLiteralRule()
        val remove = assertIs<ReverseProjection.Projected>(append.projectReverse()).rule
        assertEquals(RuleKind.CALL_REMOVE_LITERAL, remove.kind)
        assertEquals(append.target, remove.source)
        assertEquals(append.source, remove.target)
        assertEquals(append.literal, remove.literal)
        assertTrue(GuardType.EXACT_TRAILING_LITERAL in remove.guards)
        // Projected reverse rule must itself pass strict UnifiedRuleLoader validation!
        UnifiedRuleLoader.validate(
            sampleRuleSet(
                rules = listOf(remove),
                routeId = "neoforge-26.1.2-to-neoforge-1.21.1",
                from = "neoforge@26.1.2",
                to = "neoforge@1.21.1"
            )
        )
        val roundTripped = assertIs<ReverseProjection.Projected>(remove.projectReverse()).rule
        assertEquals(RuleKind.CALL_APPEND_LITERAL, roundTripped.kind)
        assertEquals(append.source, roundTripped.source)
        assertEquals(append.target, roundTripped.target)
        assertEquals(append.literal, roundTripped.literal)
        assertFalse(GuardType.EXACT_TRAILING_LITERAL in roundTripped.guards)

        // ONE_WAY many-to-one merge (Tier + Tiers -> ToolMaterial) refuses inversion with AMBIGUOUS_TARGET
        val oneWayMerge = typeRenameRule(
            id = "neo.tool-material",
            fromOwner = "net.minecraft.world.item.Tier",
            toOwner = "net.minecraft.world.item.ToolMaterial",
            reversibility = Reversibility.ONE_WAY,
            additionalSources = listOf(SymbolRef("net.minecraft.world.item.Tiers", namespace = "mojang")),
            reverseRefusalReason = "Both Tier and Tiers collapse into ToolMaterial; inverse is ambiguous"
        )
        val mergeProjection = assertIs<ReverseProjection.Refused>(oneWayMerge.projectReverse())
        assertEquals(RefusalCode.AMBIGUOUS_TARGET, mergeProjection.code)

        // PAIRED requires dedicated reverse implementation
        val paired = typeRenameRule(
            id = "neo.paired",
            fromOwner = "a.SourcePaired",
            toOwner = "b.TargetPaired",
            reversibility = Reversibility.PAIRED
        ).copy(reverseRuleId = "neo.paired.backport")
        val pairedProjection = assertIs<ReverseProjection.PairedRequired>(paired.projectReverse())
        assertEquals("neo.paired.backport", pairedProjection.reverseRuleId)

        // UNKNOWN refuses inversion
        val unknown = typeRenameRule(
            id = "neo.unknown",
            fromOwner = "a.SourceUnknown",
            toOwner = "b.TargetUnknown",
            reversibility = Reversibility.UNKNOWN,
            reverseRefusalReason = "Reverse semantics not yet proven"
        )
        val unknownProjection = assertIs<ReverseProjection.Refused>(unknown.projectReverse())
        assertEquals(RefusalCode.NON_LOSSLESS_FEATURE, unknownProjection.code)
    }

    @Test
    fun `loader rejects ambiguous target collisions, duplicate rule IDs, duplicate JSON keys, unknown fields, and corrupt schemas`() {
        // 1. Ambiguous target collision across two rules (never last-writer-wins!)
        val collidingTargets = sampleRuleSet(
            listOf(
                typeRenameRule(id = "r1", fromOwner = "net.minecraft.world.item.Tier", toOwner = "net.minecraft.world.item.ToolMaterial"),
                typeRenameRule(id = "r2", fromOwner = "net.minecraft.world.item.Tiers", toOwner = "net.minecraft.world.item.ToolMaterial")
            )
        )
        val collisionEx = assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.validate(collidingTargets)
        }
        assertEquals(RefusalCode.AMBIGUOUS_TARGET, collisionEx.code)

        // 2. Duplicate rule IDs
        val dupIds = sampleRuleSet(listOf(typeRenameRule(id = "dup"), typeRenameRule(id = "dup", fromOwner = "a.B", toOwner = "b.B")))
        assertEquals(RefusalCode.CONFLICTING_RULE, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.validate(dupIds)
        }.code)

        // 3. Competing rules matching the same source
        val dupSources = sampleRuleSet(
            listOf(
                typeRenameRule(id = "s1", fromOwner = "a.Same", toOwner = "b.One"),
                typeRenameRule(id = "s2", fromOwner = "a.Same", toOwner = "b.Two")
            )
        )
        assertEquals(RefusalCode.CONFLICTING_RULE, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.validate(dupSources)
        }.code)

        // 4. Unknown JSON field rejected
        val validJson = UnifiedRuleLoader.encode(sampleRuleSet())
        val unknownFieldJson = validJson.replace("\"schemaVersion\": 2,", "\"schemaVersion\": 2, \"fallback\": true,")
        assertEquals(RefusalCode.CORRUPT_TABLE, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.load(unknownFieldJson)
        }.code)

        // 5. Duplicate JSON object key rejected (never last-writer-wins!)
        val duplicateKeyJson = validJson.replace("\"packId\": \"neoforge1211-neoforge2612\",", "\"packId\": \"a\", \"packId\": \"neoforge1211-neoforge2612\",")
        assertEquals(RefusalCode.CORRUPT_TABLE, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.load(duplicateKeyJson)
        }.code)

        // 6. Wrong schema version rejected
        val wrongVersionJson = validJson.replace("\"schemaVersion\": 2,", "\"schemaVersion\": 1,")
        assertEquals(RefusalCode.CORRUPT_TABLE, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.load(wrongVersionJson)
        }.code)

        // 7. Missing mandatory guards rejected
        val missingGuard = sampleRuleSet(listOf(typeRenameRule().copy(guards = listOf(GuardType.RESOLVED_OWNER))))
        assertEquals(RefusalCode.CORRUPT_TABLE, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.validate(missingGuard)
        }.code)

        // 8. Blank refusal reason rejected
        val blankRefusal = sampleRuleSet(
            listOf(typeRenameRule().copy(refusalPolicies = mapOf(
                RefusalCode.SHADOWED_OWNER to "   ",
                RefusalCode.MISSING_TARGET_SDK to "missing",
                RefusalCode.AMBIGUOUS_TARGET to "ambiguous"
            )))
        )
        assertEquals(RefusalCode.CORRUPT_TABLE, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.validate(blankRefusal)
        }.code)

        // 9. Generated helper target claiming GUARDED reversibility rejected
        val generatedTarget = sampleRuleSet(
            listOf(typeRenameRule(toOwner = "com.modporter.generated.LegacyHelper", reversibility = Reversibility.GUARDED))
        )
        assertEquals(RefusalCode.NON_LOSSLESS_FEATURE, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.validate(generatedTarget)
        }.code)

        // 10. Multi-source merge claiming GUARDED reversibility rejected
        val multiSourceGuarded = sampleRuleSet(
            listOf(typeRenameRule(
                reversibility = Reversibility.GUARDED,
                additionalSources = listOf(SymbolRef("net.minecraft.world.item.Tiers"))
            ))
        )
        assertEquals(RefusalCode.AMBIGUOUS_TARGET, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.validate(multiSourceGuarded)
        }.code)

        // 11. Empty evidence rejected
        val noEvidence = sampleRuleSet(listOf(typeRenameRule().copy(evidence = emptyList())))
        assertEquals(RefusalCode.CORRUPT_TABLE, assertFailsWith<UnifiedRuleValidationException> {
            UnifiedRuleLoader.validate(noEvidence)
        }.code)
    }

    @Test
    fun `planner orders edits deterministically by file, offset, priority, and rule id regardless of discovery order`() {
        val file = tempDir.resolve("src/main/java/example/Ordered.java")
        file.parent.createDirectories()
        file.writeText("class Ordered {}\n")

        val rHigh = typeRenameRule(id = "z-first-by-priority", fromOwner = "a.Z", toOwner = "b.Z", priority = -5)
        val rLow = typeRenameRule(id = "a-second-by-priority", fromOwner = "a.A", toOwner = "b.A", priority = 5)
        val ruleSet = sampleRuleSet(listOf(rLow, rHigh))

        val resolver = object : SymbolResolverAdapter {
            override val backendId = "order-test"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                ResolutionCandidate(SourceLocation(file, 10, 1, 100, 105, "n2"), "a.A", SymbolRef("a.A")),
                ResolutionCandidate(SourceLocation(file, 2, 1, 10, 15, "n1"), "a.Z", SymbolRef("a.Z"))
            )

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                if (candidate.observedSymbol.owner == rule.source.owner) {
                    ResolutionStatus.Match(satisfiedGuards = rule.guards.toSet())
                } else {
                    ResolutionStatus.Unrelated()
                }
        }

        val plan = UnifiedRulePlanner().plan(tempDir, ruleSet, resolver)
        assertFalse(plan.hasBlockingFindings)
        assertEquals(listOf("z-first-by-priority", "a-second-by-priority"), plan.registeredRuleIds.toList())
        assertEquals(listOf("z-first-by-priority", "a-second-by-priority"), plan.edits.map { it.rule.id })
        assertEquals(listOf(2, 10), plan.edits.map { it.candidate.location.line })
    }
}
