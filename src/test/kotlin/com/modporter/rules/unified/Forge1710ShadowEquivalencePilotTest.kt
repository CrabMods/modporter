package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Non-invasive shadow-equivalence pilot against the untouched `forge-1.7.10-to-forge-1.8.9` backend.
 *
 * Proves:
 * 1. Declarative `UnifiedRuleSet` (JSON v2) extraction directly from untouched legacy backend resources
 *    (`fml-public-owners-1710-to-189.txt` and `forge1710-189-api.rules`) passes strict schema validation
 *    with zero collisions and exact provenance digests.
 * 2. Running `UnifiedRulePassAdapter` in read-only shadow comparison against the authoritative
 *    `Forge1710To189FmlPass` (obtained untouched via `RulePacks.create`) produces ZERO output drift,
 *    identical change sites, and identical fail-closed transactional refusal outcomes across positive,
 *    negative, wildcard, nested-type, package-annotation, and unrelated-symbol cases.
 */
class Forge1710ShadowEquivalencePilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        private const val ROUTE_ID = "forge-1.7.10-to-forge-1.8.9"
        private const val FROM_PLATFORM = "forge@1.7.10"
        private const val TO_PLATFORM = "forge@1.8.9"
        private const val PACK_ID = "forge1710-forge189"
        private const val OLD_FML_PREFIX = "cpw.mods.fml."
        private const val NEW_FML_PREFIX = "net.minecraftforge.fml."
        private const val FML_RESOURCE = "routes/legacy/fml-public-owners-1710-to-189.txt"
        private const val API_RULES_RESOURCE = "routes/legacy/forge1710-189-api.rules"
        private const val BACKEND_RES_PREFIX = "backends/forge-1.7.10-to-forge-1.8.9/src/main/resources/"

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /**
         * Declaratively extracts all approved FML type & wildcard package relocations from the
         * untouched `forge-1.7.10-to-forge-1.8.9` resource table into a validated JSON v2 [UnifiedRuleSet].
         */
        fun extractFmlUnifiedRuleSet(): UnifiedRuleSet {
            val stream = checkNotNull(javaClass.classLoader.getResourceAsStream(FML_RESOURCE)) {
                "Expected untouched legacy resource $FML_RESOURCE on test classpath"
            }
            val rawBytes = stream.use { it.readBytes() }
            val digest = sha256Hex(rawBytes)
            val rules = mutableListOf<UnifiedRule>()

            rawBytes.decodeToString().lineSequence().forEachIndexed { index, rawLine ->
                val lineNo = index + 1
                val entry = rawLine.trim()
                if (entry.isEmpty() || entry.startsWith("#")) return@forEachIndexed
                val isWildcard = entry.endsWith(".*")
                val baseRel = if (isWildcard) entry.removeSuffix(".*") else entry
                val oldOwner = OLD_FML_PREFIX + baseRel
                val newOwner = NEW_FML_PREFIX + baseRel
                val ruleSlug = baseRel.lowercase().replace('.', '-') + if (isWildcard) "-wildcard" else ""
                rules += UnifiedRule(
                    id = "forge1710-189.fml.$ruleSlug",
                    kind = RuleKind.TYPE_RENAME,
                    reversibility = Reversibility.GUARDED,
                    priority = if (isWildcard) 10 else 0,
                    confidence = Confidence.HIGH,
                    source = SymbolRef(owner = oldOwner, namespace = "forge-fml", wildcard = isWildcard),
                    target = SymbolRef(owner = newOwner, namespace = "forge-fml", wildcard = isWildcard),
                    guards = listOf(
                        GuardType.RESOLVED_OWNER,
                        GuardType.TARGET_SDK,
                        GuardType.TYPE_REFERENCE_ONLY,
                        GuardType.LOADER_API
                    ),
                    refusalPolicies = mapOf(
                        RefusalCode.SHADOWED_OWNER to "Local or conflicting import shadows legacy FML owner",
                        RefusalCode.MISSING_TARGET_SDK to "Target Forge 1.8.9 SDK does not declare $newOwner",
                        RefusalCode.AMBIGUOUS_TARGET to "Target FML owner maps from more than one source owner",
                        RefusalCode.UNSUPPORTED_LOADER_API to "Legacy FML symbol has no approved Forge 1.8.9 equivalent"
                    ),
                    evidence = listOf(
                        EvidenceRef(
                            kind = "table-row",
                            location = "$BACKEND_RES_PREFIX$FML_RESOURCE#$lineNo",
                            sha256 = digest
                        )
                    ),
                    description = "Relocate FML type"
                )
            }

            val rawSet = UnifiedRuleSet(
                id = "forge1710-189-fml-shadow-pilot",
                routeId = ROUTE_ID,
                from = FROM_PLATFORM,
                to = TO_PLATFORM,
                packId = PACK_ID,
                rules = rules
            )
            // Enforce strict JSON v2 serialization and reload validation.
            val encoded = UnifiedRuleLoader.encode(rawSet)
            return UnifiedRuleLoader.load(encoded)
        }

        /**
         * Declaratively extracts every `== type OLD` declaration from the untouched
         * `forge1710-189-api.rules` DSL table into a validated JSON v2 [UnifiedRuleSet].
         */
        fun extractApiTypeUnifiedRuleSet(): UnifiedRuleSet {
            val stream = checkNotNull(javaClass.classLoader.getResourceAsStream(API_RULES_RESOURCE)) {
                "Expected untouched legacy resource $API_RULES_RESOURCE on test classpath"
            }
            val rawBytes = stream.use { it.readBytes() }
            val digest = sha256Hex(rawBytes)
            val lines = rawBytes.decodeToString().lines()
            val rules = mutableListOf<UnifiedRule>()

            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (line.startsWith("== type ")) {
                    val headerLine = i + 1
                    val parts = line.removePrefix("== ").trim().split(Regex("\\s+"))
                    val oldType = parts[1]
                    val bodyLines = mutableListOf<String>()
                    var j = i + 1
                    while (j < lines.size && !lines[j].startsWith("== ")) {
                        val b = lines[j].trim()
                        if (b.isNotEmpty() && !b.startsWith("#")) bodyLines += b
                        j++
                    }
                    val targetType = bodyLines.joinToString("\n").trim()
                    val isGenerated = targetType.startsWith("\$C.") || targetType.startsWith("com.modporter.generated.")
                    val isDirection = oldType == "net.minecraftforge.common.util.ForgeDirection"
                    val guards = buildList {
                        add(GuardType.RESOLVED_OWNER)
                        add(GuardType.TARGET_SDK)
                        if (!isGenerated) add(GuardType.TYPE_REFERENCE_ONLY)
                        if (isDirection) add(GuardType.SHARED_ENUM_DOMAIN)
                        if (isGenerated) add(GuardType.GENERATED_PROVENANCE)
                    }
                    rules += UnifiedRule(
                        id = "forge1710-189.api-type.${oldType.lowercase().replace('.', '-').replace('$', '-')}",
                        contractId = if (isDirection) "forge.direction" else null,
                        kind = RuleKind.TYPE_RENAME,
                        reversibility = if (isGenerated) Reversibility.ONE_WAY else Reversibility.GUARDED,
                        confidence = Confidence.HIGH,
                        source = SymbolRef(owner = oldType, namespace = "mcp-srg"),
                        target = SymbolRef(owner = targetType, namespace = "mcp-srg"),
                        guards = guards,
                        refusalPolicies = mapOf(
                            RefusalCode.SHADOWED_OWNER to "Local declaration shadows $oldType",
                            RefusalCode.MISSING_TARGET_SDK to "Target SDK missing $targetType",
                            RefusalCode.AMBIGUOUS_TARGET to "Multiple legacy types target $targetType"
                        ),
                        reverseRefusalReason = if (isGenerated) {
                            "Target $targetType is a ModPorter generated compatibility shim and has no native inverse"
                        } else null,
                        evidence = listOf(
                            EvidenceRef(
                                kind = "table-row",
                                location = "$BACKEND_RES_PREFIX$API_RULES_RESOURCE#$headerLine",
                                sha256 = digest
                            )
                        ),
                        description = "Migrate legacy type $oldType to $targetType"
                    )
                    i = j
                } else {
                    i++
                }
            }

            val rawSet = UnifiedRuleSet(
                id = "forge1710-189-api-types-shadow-pilot",
                routeId = ROUTE_ID,
                from = FROM_PLATFORM,
                to = TO_PLATFORM,
                packId = PACK_ID,
                rules = rules
            )
            return UnifiedRuleLoader.load(UnifiedRuleLoader.encode(rawSet))
        }

        private fun discoverJavaFiles(projectDir: Path): List<Path> {
            val files = mutableListOf<Path>()
            for (rootName in listOf("src/main/java", "src/api/java")) {
                val root = projectDir.resolve(rootName)
                if (!Files.isDirectory(root)) continue
                Files.walk(root).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }
                        .forEach { path -> files.add(path) }
                }
            }
            return files.sorted()
        }

        private fun computeLineStarts(source: String): IntArray {
            val starts = mutableListOf(0)
            source.forEachIndexed { idx, ch ->
                if (ch == '\n') starts += idx + 1
            }
            return starts.toIntArray()
        }

        private fun offsetOf(lineStarts: IntArray, line: Int, column: Int): Int {
            val lineStart = lineStarts.getOrElse(line - 1) { lineStarts.last() }
            return lineStart + (column - 1).coerceAtLeast(0)
        }
    }

    /**
     * JavaParser 3.26.4 resolver adapter implementing the exact loader-agnostic
     * [SymbolResolverAdapter] contract for Forge 1.7.10 -> 1.8.9 FML imports & annotations.
     */
    private class Forge1710FmlShadowResolver(
        private val targetSdkAvailable: (SymbolRef) -> Boolean = { true }
    ) : SymbolResolverAdapter {
        override val backendId = "forge-1.7.10-shadow-javaparser-3.26.4"

        private val parser = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        )

        override fun isTargetSdkSymbolAvailable(target: SymbolRef): Boolean = targetSdkAvailable(target)

        override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
            val candidates = mutableListOf<ResolutionCandidate>()
            for (file in discoverJavaFiles(projectDir)) {
                val source = Files.readString(file)
                if (OLD_FML_PREFIX !in source) continue
                val parsed = parser.parse(source)
                require(parsed.isSuccessful) { "Cannot parse Java 8 source: ${parsed.problems.joinToString()}" }
                val unit = parsed.result.orElseThrow()
                val lineStarts = computeLineStarts(source)

                unit.imports.filter { it.nameAsString.startsWith(OLD_FML_PREFIX) }.forEachIndexed { idx, decl ->
                    val range = decl.range.orElseThrow()
                    val startOffset = offsetOf(lineStarts, range.begin.line, range.begin.column)
                    val endOffset = offsetOf(lineStarts, range.end.line, range.end.column) + 1
                    candidates += ResolutionCandidate(
                        location = SourceLocation(
                            file = file,
                            line = range.begin.line,
                            column = range.begin.column,
                            startOffset = startOffset,
                            endOffset = endOffset.coerceAtLeast(startOffset),
                            nodeKey = "import:$idx:${range.begin.line}:${range.begin.column}"
                        ),
                        beforeText = decl.nameAsString,
                        observedSymbol = SymbolRef(
                            owner = decl.nameAsString,
                            namespace = "forge-fml",
                            wildcard = decl.isAsterisk
                        ),
                        metadata = mapOf(
                            "nodeKind" to "import",
                            "isStatic" to decl.isStatic.toString(),
                            "isAsterisk" to decl.isAsterisk.toString()
                        )
                    )
                }

                unit.findAll(AnnotationExpr::class.java)
                    .filter { it.nameAsString.startsWith(OLD_FML_PREFIX) }
                    .forEachIndexed { idx, ann ->
                        val range = ann.range.orElseThrow()
                        val startOffset = offsetOf(lineStarts, range.begin.line, range.begin.column)
                        val endOffset = offsetOf(lineStarts, range.end.line, range.end.column) + 1
                        candidates += ResolutionCandidate(
                            location = SourceLocation(
                                file = file,
                                line = range.begin.line,
                                column = range.begin.column,
                                startOffset = startOffset,
                                endOffset = endOffset.coerceAtLeast(startOffset),
                                nodeKey = "annotation:$idx:${range.begin.line}:${range.begin.column}"
                            ),
                            beforeText = ann.nameAsString,
                            observedSymbol = SymbolRef(
                                owner = ann.nameAsString,
                                namespace = "forge-fml",
                                wildcard = false
                            ),
                            metadata = mapOf("nodeKind" to "annotation", "isStatic" to "false", "isAsterisk" to "false")
                        )
                    }
            }
            return candidates
        }

        override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
            val obs = candidate.observedSymbol
            val isStatic = candidate.metadata["isStatic"] == "true"
            if (obs.owner != rule.source.owner || obs.wildcard != rule.source.wildcard) {
                return ResolutionStatus.Unrelated("Candidate ${obs.displayName()} does not match ${rule.source.displayName()}")
            }
            if (isStatic) {
                return ResolutionStatus.Reject(
                    RefusalCode.UNSUPPORTED_LOADER_API,
                    "Static legacy FML import static ${obs.displayName()} is not supported"
                )
            }
            return ResolutionStatus.Match(
                resolvedType = ResolvedType(
                    qualifiedName = obs.owner,
                    namespace = "forge-fml",
                    isWildcard = obs.wildcard,
                    declaredInSdk = true,
                    isShadowed = false
                ),
                satisfiedGuards = setOf(
                    GuardType.RESOLVED_OWNER,
                    GuardType.TARGET_SDK,
                    GuardType.TYPE_REFERENCE_ONLY,
                    GuardType.LOADER_API
                )
            )
        }

        override fun resolveUnmatched(candidate: ResolutionCandidate, ruleSet: UnifiedRuleSet): UnmatchedRefusal {
            val isStatic = candidate.metadata["isStatic"] == "true"
            val label = (if (isStatic) "static " else "") + candidate.observedSymbol.displayName()
            return UnmatchedRefusal(
                ruleId = "forge1710-forge189-fml-import-unsupported",
                code = RefusalCode.UNSUPPORTED_LOADER_API,
                reason = "unsupported legacy FML import $label"
            )
        }
    }

    /**
     * LexicalPreservingPrinter executor applying validated FML edits and verifying reparse.
     */
    private class Forge1710FmlShadowExecutor : UnifiedRuleExecutor {
        private val parser = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        )

        override fun apply(projectDir: Path, plan: UnifiedPlan): UnifiedExecutionOutcome {
            val editsByFile = plan.edits.groupBy { it.candidate.location.file.normalize() }
            val writes = linkedMapOf<Path, String>()
            val changes = mutableListOf<Change>()
            val errors = mutableListOf<String>()

            for ((file, fileEdits) in editsByFile) {
                val original = Files.readString(file)
                val parsed = parser.parse(original)
                if (!parsed.isSuccessful) {
                    errors += "${projectDir.relativize(file)}: cannot parse Java 8 source"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                LexicalPreservingPrinter.setup(unit)

                val importEditsByPos = fileEdits.filter { it.candidate.metadata["nodeKind"] == "import" }
                    .associateBy { it.candidate.location.line to it.candidate.location.column }
                val annEditsByPos = fileEdits.filter { it.candidate.metadata["nodeKind"] == "annotation" }
                    .associateBy { it.candidate.location.line to it.candidate.location.column }

                val rewrittenImportOldOwners = mutableSetOf<String>()
                val rewrittenAnnOldOwners = mutableSetOf<String>()

                for (decl in unit.imports) {
                    val pos = decl.range.orElseThrow().begin.let { it.line to it.column }
                    val planned = importEditsByPos[pos] ?: continue
                    val targetOwner = planned.rule.target!!.owner
                    rewrittenImportOldOwners += decl.nameAsString
                    decl.setName(targetOwner)
                    changes += Change(
                        file = projectDir.relativize(file),
                        line = planned.candidate.location.line,
                        description = planned.description,
                        before = planned.candidate.beforeText,
                        after = targetOwner,
                        confidence = planned.rule.confidence,
                        ruleId = planned.rule.id
                    )
                }

                for (ann in unit.findAll(AnnotationExpr::class.java)) {
                    val pos = ann.range.orElseThrow().begin.let { it.line to it.column }
                    val planned = annEditsByPos[pos] ?: continue
                    val targetOwner = planned.rule.target!!.owner
                    rewrittenAnnOldOwners += ann.nameAsString
                    ann.setName(targetOwner)
                    changes += Change(
                        file = projectDir.relativize(file),
                        line = planned.candidate.location.line,
                        description = planned.description,
                        before = planned.candidate.beforeText,
                        after = targetOwner,
                        confidence = planned.rule.confidence,
                        ruleId = planned.rule.id
                    )
                }

                val generated = LexicalPreservingPrinter.print(unit)
                val verified = parser.parse(generated)
                val verifiedUnit = verified.result.orElse(null)
                if (!verified.isSuccessful || verifiedUnit == null ||
                    verifiedUnit.imports.any { it.nameAsString in rewrittenImportOldOwners } ||
                    verifiedUnit.findAll(AnnotationExpr::class.java).any { it.nameAsString in rewrittenAnnOldOwners }
                ) {
                    errors += "${projectDir.relativize(file)}: generated Forge FML names did not reparse cleanly"
                } else if (generated != original) {
                    writes[file] = generated
                }
            }

            if (errors.isEmpty()) {
                writes.forEach { (file, text) -> Files.writeString(file, text) }
            }
            return UnifiedExecutionOutcome(
                changes = if (errors.isEmpty()) changes.sortedWith(compareBy({ it.file.toString() }, { it.line })) else emptyList(),
                errors = errors
            )
        }
    }

    private fun authoritativeLegacyFmlPass(): Pass {
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.7.10"),
            PlatformCoordinate("forge", "1.8.9")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val passes = RulePacks.create(PACK_ID, context, PipelineOptions(offline = true))
        return passes.single { it.name == "Legacy Forge FML import relocation" }
    }

    private fun buildShadowPass(
        ruleSet: UnifiedRuleSet = extractFmlUnifiedRuleSet(),
        targetSdkAvailable: (SymbolRef) -> Boolean = { true }
    ): UnifiedRulePassAdapter = UnifiedRulePassAdapter(
        name = "Shadow Unified FML import relocation",
        order = 120,
        ruleSet = ruleSet,
        resolver = Forge1710FmlShadowResolver(targetSdkAvailable),
        executor = Forge1710FmlShadowExecutor(),
        planner = UnifiedRulePlanner(renderer = UnifiedEditRenderer { rule, _, _ -> rule.target!!.owner })
    )

    private fun seedPair(caseName: String, files: Map<String, String>): Pair<Path, Path> {
        val authDir = tempDir.resolve("$caseName-authoritative")
        val shadowDir = tempDir.resolve("$caseName-shadow")
        for ((rel, content) in files) {
            for (root in listOf(authDir, shadowDir)) {
                val target = root.resolve(rel)
                target.parent.createDirectories()
                target.writeText(content)
            }
        }
        return authDir to shadowDir
    }

    @Test
    fun `extracted declarative UnifiedRuleSets from untouched forge-1710 resources pass strict v2 schema and reversibility checks`() {
        val fmlSet = extractFmlUnifiedRuleSet()
        assertTrue(fmlSet.rules.size >= 370, "Expected full FML owner + wildcard extraction, got ${fmlSet.rules.size}")
        assertTrue(fmlSet.rules.any { it.source.owner == "cpw.mods.fml.common.Mod" && !it.source.wildcard })
        assertTrue(fmlSet.rules.any { it.source.owner == "cpw.mods.fml.common.event" && it.source.wildcard })
        // Every retained FML rule projects cleanly in reverse with zero target collisions.
        val fmlProjections = fmlSet.projectReverse()
        assertEquals(fmlSet.rules.size, fmlProjections.size)
        assertTrue(fmlProjections.all { it is ReverseProjection.Projected })

        val apiTypeSet = extractApiTypeUnifiedRuleSet()
        assertTrue(apiTypeSet.rules.size >= 9, "Expected legacy API type entries, got ${apiTypeSet.rules.size}")
        val directionRule = apiTypeSet.rules.single { it.contractId == "forge.direction" }
        assertEquals("net.minecraftforge.common.util.ForgeDirection", directionRule.source.owner)
        assertEquals("net.minecraft.util.EnumFacing", directionRule.target?.owner)
        assertTrue(GuardType.SHARED_ENUM_DOMAIN in directionRule.guards)
        val directionRev = assertIs<ReverseProjection.Projected>(directionRule.projectReverse())
        assertEquals("net.minecraft.util.EnumFacing", directionRev.rule.source.owner)
        assertEquals("net.minecraftforge.common.util.ForgeDirection", directionRev.rule.target?.owner)

        // Generated $C.* compat shims remain ONE_WAY and explicitly refuse auto-inversion.
        val compatRules = apiTypeSet.rules.filter { it.target?.owner?.startsWith("\$C.") == true }
        assertTrue(compatRules.isNotEmpty())
        for (rule in compatRules) {
            assertEquals(Reversibility.ONE_WAY, rule.reversibility)
            val refused = assertIs<ReverseProjection.Refused>(rule.projectReverse())
            assertEquals(RefusalCode.NON_LOSSLESS_FEATURE, refused.code)
        }
    }

    @Test
    fun `shadow-equivalence pilot exhibits zero output drift against untouched Forge1710To189FmlPass across all representative cases`() {
        val authoritative = authoritativeLegacyFmlPass()
        val fmlRuleSet = extractFmlUnifiedRuleSet()
        val shadow = buildShadowPass(fmlRuleSet)

        val representativeCases = linkedMapOf(
            "exact-owners-comments-literals" to mapOf(
                "src/main/java/example/Demo.java" to """
                    package example;
                    // import cpw.mods.fml.common.Mod;
                    import cpw.mods.fml.common.Mod;
                    import cpw.mods.fml.common.event.FMLInitializationEvent;
                    @Mod(modid = "demo")
                    class Demo {
                        String docs = "cpw.mods.fml.common.Mod";
                        @Mod.EventHandler void init(FMLInitializationEvent event) {}
                    }
                """.trimIndent()
            ),
            "nested-types-and-networking" to mapOf(
                "src/main/java/example/NetMod.java" to """
                    import cpw.mods.fml.common.Mod.EventHandler;
                    import cpw.mods.fml.common.gameevent.TickEvent.PlayerTickEvent;
                    import cpw.mods.fml.common.registry.LanguageRegistry;
                    import cpw.mods.fml.common.network.simpleimpl.IMessage;
                    class NetMod {}
                """.trimIndent()
            ),
            "qualified-package-annotation" to mapOf(
                "src/main/java/example/api/package-info.java" to """
                    @cpw.mods.fml.common.API(owner = "cpw.mods.fml.common.API", provides = "sample", apiVersion = "1")
                    package example.api;
                """.trimIndent()
            ),
            "approved-wildcards" to mapOf(
                "src/main/java/example/Wildcards.java" to """
                    import cpw.mods.fml.common.event.*;
                    import cpw.mods.fml.relauncher.*;
                    class Wildcards {}
                """.trimIndent()
            ),
            "unrelated-user-symbols" to mapOf(
                "src/main/java/example/UserOnly.java" to """
                    package example;
                    import java.util.List;
                    import net.minecraft.block.Block;
                    import com.example.custom.Mod;
                    class UserOnly {}
                """.trimIndent()
            ),
            "unapproved-and-static-wildcards-refuse-closed" to mapOf(
                "src/main/java/example/MixedWildcards.java" to """
                    import cpw.mods.fml.common.event.*;
                    import cpw.mods.fml.common.registry.*;
                    import static cpw.mods.fml.common.event.Bare.*;
                    class MixedWildcards {}
                """.trimIndent()
            ),
            "removed-api-transactional-rollback" to mapOf(
                "src/main/java/example/Demo.java" to "import cpw.mods.fml.common.Mod; class Demo {}\n",
                "src/api/java/example/Legacy.java" to "import cpw.mods.fml.client.registry.ISimpleBlockRenderingHandler; class Legacy {}\n"
            )
        )

        for ((caseName, files) in representativeCases) {
            val (authDir, shadowDir) = seedPair(caseName, files)
            val report = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(report.equivalent, "Shadow drift in case '$caseName': ${report.diffs}")

            // Idempotency check on passing cases: second run produces zero changes and stays equivalent.
            if (report.authoritativeResult.errorCount == 0) {
                val rerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
                assertTrue(rerun.equivalent, "Idempotency drift in case '$caseName': ${rerun.diffs}")
                assertEquals(0, rerun.authoritativeResult.changeCount, "Expected idempotent authoritative pass for $caseName")
                assertEquals(0, rerun.shadowResult.changeCount, "Expected idempotent shadow pass for $caseName")
                assertEquals(emptyList(), rerun.shadowResult.fallbacks)
            } else {
                // Refusal cases must emit explicit RuleRefusal entries with UNSUPPORTED_LOADER_API and zero disk mutations.
                assertTrue(report.shadowResult.refusals.isNotEmpty(), "Expected explicit RuleRefusal in $caseName")
                assertTrue(
                    report.shadowResult.refusals.all { "[UNSUPPORTED_LOADER_API]" in it.reason },
                    "Unexpected refusal codes in $caseName: ${report.shadowResult.refusals}"
                )
                for ((rel, originalContent) in files) {
                    assertEquals(originalContent, shadowDir.resolve(rel).readText(), "Transactional rollback violated for $caseName/$rel")
                }
            }
        }
    }

    @Test
    fun `shadow pass explicitly refuses when pinned target SDK omits destination FML symbol`() {
        val dir = tempDir.resolve("missing-sdk-case")
        val demo = dir.resolve("src/main/java/example/Demo.java")
        demo.parent.createDirectories()
        val original = "import cpw.mods.fml.common.Mod;\nclass Demo {}\n"
        demo.writeText(original)

        val shadowMissingSdk = buildShadowPass(targetSdkAvailable = { false })
        val result = shadowMissingSdk.apply(dir)
        assertEquals(0, result.changeCount)
        assertEquals(1, result.refusals.size)
        assertTrue("[MISSING_TARGET_SDK]" in result.refusals.single().reason)
        assertEquals(original, demo.readText())
    }
}
