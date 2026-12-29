package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Wave 5 non-invasive shadow-equivalence pilot for `forge-1.7.10-to-forge-1.8.9`.
 *
 * Loads `docs/rules/unified/forge-1.7.10-to-forge-1.8.9.unified-v2.json` (410 rules:
 * 34 API DSL type renames + 374 approved FML public owner relocations + 2 direction call rewrites)
 * and verifies schema/contract integrity, bit-exact shadow equivalence against untouched
 * `Forge1710To189FmlPass`, and fail-closed negative controls.
 */
class Forge1710To189UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        private const val UNIFIED_REL = "docs/rules/unified/forge-1.7.10-to-forge-1.8.9.unified-v2.json"
        private const val OLD_FML_PREFIX = "cpw.mods.fml."
        private const val NEW_FML_PREFIX = "net.minecraftforge.fml."

        private fun resolveRepoFile(relPath: String): Path {
            var cur: Path? = Path.of("").toAbsolutePath().normalize()
            while (cur != null) {
                val cand = cur.resolve(relPath)
                if (cand.isRegularFile()) return cand
                cur = cur.parent
            }
            error("Unable to locate repository file: $relPath")
        }

        private fun loadRuleSet(): UnifiedRuleSet = UnifiedRuleLoader.load(resolveRepoFile(UNIFIED_REL))

        private fun computeLineStarts(source: String): IntArray {
            val starts = mutableListOf(0)
            source.forEachIndexed { idx, ch -> if (ch == '\n') starts += idx + 1 }
            return starts.toIntArray()
        }

        private fun offsetOf(lineStarts: IntArray, line: Int, column: Int): Int =
            lineStarts.getOrElse(line - 1) { lineStarts.last() } + (column - 1).coerceAtLeast(0)

        private fun discoverJavaFiles(projectDir: Path): List<Path> {
            val files = mutableListOf<Path>()
            for (rootName in listOf("src/main/java", "src/api/java")) {
                val root = projectDir.resolve(rootName)
                if (!Files.isDirectory(root)) continue
                Files.walk(root).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }
                        .forEach { files.add(it) }
                }
            }
            return files.sorted()
        }
    }

    private fun forge1710Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.7.10"), PlatformCoordinate("forge", "1.8.9")),
        allowExperimental = true,
    )

    private fun seedPair(caseName: String, files: Map<String, String>): Pair<Path, Path> {
        val authDir = tempDir.resolve("$caseName-authoritative").createDirectories()
        val shadowDir = tempDir.resolve("$caseName-shadow").createDirectories()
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
    fun `unified-v2 json covers 410 rules and 301 contracts`() {
        val ruleSet = loadRuleSet()

        assertEquals("forge-1.7.10-to-forge-1.8.9.unified-v2", ruleSet.id)
        assertEquals("forge-1.7.10-to-forge-1.8.9", ruleSet.routeId)
        assertEquals("forge@1.7.10", ruleSet.from)
        assertEquals("forge@1.8.9", ruleSet.to)
        assertEquals("forge1710-forge189", ruleSet.packId)
        assertEquals(410, ruleSet.rules.size)
        assertEquals(408, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(2, ruleSet.rules.count { it.kind == RuleKind.CALL_REWRITE })
        assertEquals(372, ruleSet.rules.count { it.source.namespace == "forge-fml" })

        val byContract = ruleSet.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(301, byContract.size)
        assertEquals("net.minecraft.util.EnumFacing", byContract.getValue("forge.direction").target?.owner)
        assertTrue(GuardType.SHARED_ENUM_DOMAIN in byContract.getValue("forge.direction").guards)
        assertEquals("net.minecraft.client.entity.EntityPlayerSP", byContract.getValue("minecraft.forge1710.client-player").target?.owner)
        assertEquals("net.minecraft.inventory.SlotFurnaceOutput", byContract.getValue("minecraft.forge1710.slot-furnace-output").target?.owner)
        assertEquals("net.minecraft.util.ITickable", byContract.getValue("minecraft.forge1710.tickable").target?.owner)

        val projections = ruleSet.projectReverse()
        assertEquals(388, projections.count { it is ReverseProjection.Projected })
        assertEquals(20, projections.count { it is ReverseProjection.Refused })
        assertEquals(2, projections.count { it is ReverseProjection.PairedRequired })

        val iiconRule = ruleSet.rules.single { it.source.owner == "net.minecraft.util.IIcon" }
        assertEquals(Reversibility.ONE_WAY, iiconRule.reversibility)
        assertIs<ReverseProjection.Refused>(iiconRule.projectReverse())
    }

    @Test
    fun `shadow matches Forge1710To189FmlPass bit-exact`() {
        val fullSet = loadRuleSet()
        val fmlSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                fullSet.copy(
                    id = "forge1710-189-fml-committed-slice",
                    rules = fullSet.rules.filter { it.source.namespace == "forge-fml" },
                ),
            ),
        )
        assertEquals(372, fmlSet.rules.size)

        val authPass = RulePacks.create("forge1710-forge189", forge1710Context(), PipelineOptions(offline = true))
            .single { it.name == "Legacy Forge FML import relocation" }
        val shadowAdapter = buildFmlShadowAdapter(fmlSet)

        val positiveFiles = mapOf(
            "src/main/java/com/example/SampleMod.java" to """
                package com.example;

                import cpw.mods.fml.common.FMLCommonHandler;
                import cpw.mods.fml.common.Mod.EventHandler;
                import cpw.mods.fml.common.event.FMLPreInitializationEvent;
                import cpw.mods.fml.relauncher.Side;
                import cpw.mods.fml.relauncher.SideOnly;
                import java.util.List;

                @cpw.mods.fml.common.Mod(modid = "example", version = "1.0")
                public class SampleMod {
                    @EventHandler
                    public void preInit(FMLPreInitializationEvent event) {
                        FMLCommonHandler.instance();
                    }

                    @SideOnly(Side.CLIENT)
                    public List<String> labels() {
                        return java.util.Collections.emptyList();
                    }
                }
            """.trimIndent() + "\n",
            "src/main/java/com/example/UnrelatedHelper.java" to """
                package com.example;

                import java.util.ArrayList;

                public class UnrelatedHelper {
                    public ArrayList<String> items() {
                        return new ArrayList<String>();
                    }
                }
            """.trimIndent() + "\n",
        )
        val (posAuth, posShadow) = seedPair("fml-positive", positiveFiles)
        val posCompare = UnifiedRuleShadowComparator.compareApply(authPass, shadowAdapter, posAuth, posShadow)
        assertTrue(posCompare.equivalent, "Shadow drift:\n${posCompare.diffs.joinToString("\n")}")
        assertEquals(6, posCompare.authoritativeResult.changes.size)
        val rewritten = posShadow.resolve("src/main/java/com/example/SampleMod.java").readText()
        assertTrue("import net.minecraftforge.fml.common.Mod.EventHandler;" in rewritten)
        assertTrue("@net.minecraftforge.fml.common.Mod(" in rewritten)
        assertFalse(OLD_FML_PREFIX in rewritten)

        // Transactional refusal parity on unsupported legacy FML owner (ISimpleBlockRenderingHandler).
        val refusalFiles = mapOf(
            "src/main/java/com/example/BrokenLegacyMod.java" to """
                package com.example;

                import cpw.mods.fml.common.Mod;
                import cpw.mods.fml.client.registry.ISimpleBlockRenderingHandler;

                @Mod(modid = "broken", version = "1.0")
                public class BrokenLegacyMod {
                    Object ref = ISimpleBlockRenderingHandler.class;
                }
            """.trimIndent() + "\n",
        )
        val (refAuth, refShadow) = seedPair("fml-refusal", refusalFiles)
        val refCompare = UnifiedRuleShadowComparator.compareApply(authPass, shadowAdapter, refAuth, refShadow)
        assertTrue(refCompare.equivalent, "Refusal shadow drift:\n${refCompare.diffs.joinToString("\n")}")
        assertTrue(refCompare.authoritativeResult.errors.isNotEmpty())
        assertTrue(refCompare.shadowResult.refusals.any { it.reason.contains("ISimpleBlockRenderingHandler") })
        assertEquals(
            refusalFiles.getValue("src/main/java/com/example/BrokenLegacyMod.java"),
            refShadow.resolve("src/main/java/com/example/BrokenLegacyMod.java").readText(),
        )
    }

    @Test
    fun `negative controls refuse shadowed missing sdk and conflicts`() {
        val fullSet = loadRuleSet()
        val apiTypeSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                fullSet.copy(
                    id = "forge1710-189-api-negatives",
                    rules = fullSet.rules.filter {
                        it.kind == RuleKind.TYPE_RENAME && it.source.owner in setOf(
                            "net.minecraftforge.common.util.ForgeDirection",
                            "net.minecraft.client.entity.EntityClientPlayerMP",
                        )
                    },
                ),
            ),
        )

        // 1. Unrelated symbol untouched.
        val unrelatedDir = tempDir.resolve("neg-unrelated").createDirectories()
        val unrelatedFile = unrelatedDir.resolve("src/main/java/com/example/UserDir.java")
        unrelatedFile.parent.createDirectories()
        val unrelatedSrc = "package com.example;\npublic class UserDir { public enum ForgeDirection { UP } }\n"
        unrelatedFile.writeText(unrelatedSrc)
        val unrelatedRes = buildApiShadowAdapter(apiTypeSet, sdkAvailable = { true }).apply(unrelatedDir)
        assertTrue(unrelatedRes.changes.isEmpty() && unrelatedRes.refusals.isEmpty())
        assertEquals(unrelatedSrc, unrelatedFile.readText())

        // 2. Shadowed local ForgeDirection refuses with SHADOWED_OWNER and zero writes.
        val shadowDir = tempDir.resolve("neg-shadow").createDirectories()
        val shadowFile = shadowDir.resolve("src/main/java/com/example/Shadowed.java")
        shadowFile.parent.createDirectories()
        val shadowSrc = """
            package com.example;
            import net.minecraftforge.common.util.ForgeDirection;
            public class Shadowed {
                static class ForgeDirection {}
                ForgeDirection dir;
            }
        """.trimIndent() + "\n"
        shadowFile.writeText(shadowSrc)
        val shadowRes = buildApiShadowAdapter(apiTypeSet, sdkAvailable = { true }).apply(shadowDir)
        assertTrue(shadowRes.changes.isEmpty())
        assertTrue(shadowRes.refusals.any { it.reason.contains(RefusalCode.SHADOWED_OWNER.name) })
        assertEquals(shadowSrc, shadowFile.readText())

        // 3. Missing target SDK refuses with MISSING_TARGET_SDK and zero writes.
        val missingDir = tempDir.resolve("neg-missing-sdk").createDirectories()
        val missingFile = missingDir.resolve("src/main/java/com/example/ValidUse.java")
        missingFile.parent.createDirectories()
        val validSrc = """
            package com.example;
            import net.minecraft.client.entity.EntityClientPlayerMP;
            public class ValidUse {
                EntityClientPlayerMP player;
            }
        """.trimIndent() + "\n"
        missingFile.writeText(validSrc)
        val missingRes = buildApiShadowAdapter(apiTypeSet, sdkAvailable = { false }).apply(missingDir)
        assertTrue(missingRes.changes.isEmpty())
        assertTrue(missingRes.refusals.any { it.reason.contains(RefusalCode.MISSING_TARGET_SDK.name) })
        assertEquals(validSrc, missingFile.readText())

        // 4. Single-writer span conflict refuses with CONFLICTING_RULE.
        val conflictDir = tempDir.resolve("neg-conflict").createDirectories()
        val conflictFile = conflictDir.resolve("src/main/java/com/example/Conflict.java")
        conflictFile.parent.createDirectories()
        conflictFile.writeText(validSrc)
        val duplicateCandidateResolver = object : SymbolResolverAdapter {
            override val backendId = "forge1710-conflict-probe"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val loc = SourceLocation(conflictFile, 2, 1, 20, 68, "dup-span")
                val sym = SymbolRef(owner = "net.minecraft.client.entity.EntityClientPlayerMP", namespace = "mcp-srg")
                return listOf(
                    ResolutionCandidate(loc, sym.owner, sym),
                    ResolutionCandidate(loc, sym.owner, sym),
                )
            }
            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                if (candidate.observedSymbol.owner == rule.source.owner) {
                    ResolutionStatus.Match(
                        resolvedType = ResolvedType(candidate.observedSymbol.owner, "mcp-srg"),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                } else ResolutionStatus.Unrelated()
        }
        val conflictAdapter = UnifiedRulePassAdapter(
            name = "Forge 1.7.10 conflict probe",
            order = 120,
            ruleSet = apiTypeSet,
            resolver = duplicateCandidateResolver,
            executor = UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )
        val conflictRes = conflictAdapter.apply(conflictDir)
        assertTrue(conflictRes.changes.isEmpty())
        assertTrue(conflictRes.refusals.any { it.reason.contains(RefusalCode.CONFLICTING_RULE.name) })
    }

    private fun buildFmlShadowAdapter(fmlSet: UnifiedRuleSet): UnifiedRulePassAdapter {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val resolver = object : SymbolResolverAdapter {
            override val backendId = "forge-1.7.10-fml-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true

            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val candidates = mutableListOf<ResolutionCandidate>()
                for (file in discoverJavaFiles(projectDir)) {
                    val source = Files.readString(file)
                    if (OLD_FML_PREFIX !in source) continue
                    val unit = parser.parse(source).result.orElseThrow()
                    val starts = computeLineStarts(source)
                    unit.imports.filter { it.nameAsString.startsWith(OLD_FML_PREFIX) }.forEachIndexed { idx, decl ->
                        val r = decl.range.orElseThrow()
                        val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                        val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                        candidates += ResolutionCandidate(
                            location = SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "imp:$idx"),
                            beforeText = decl.nameAsString,
                            observedSymbol = SymbolRef(owner = decl.nameAsString, namespace = "forge-fml", wildcard = decl.isAsterisk),
                            metadata = mapOf("nodeKind" to "import", "isStatic" to decl.isStatic.toString(), "isAsterisk" to decl.isAsterisk.toString()),
                        )
                    }
                    unit.findAll(AnnotationExpr::class.java).filter { it.nameAsString.startsWith(OLD_FML_PREFIX) }.forEachIndexed { idx, ann ->
                        val r = ann.range.orElseThrow()
                        val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                        val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                        candidates += ResolutionCandidate(
                            location = SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "ann:$idx"),
                            beforeText = ann.nameAsString,
                            observedSymbol = SymbolRef(owner = ann.nameAsString, namespace = "forge-fml", wildcard = false),
                            metadata = mapOf("nodeKind" to "annotation"),
                        )
                    }
                }
                return candidates
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                val obs = candidate.observedSymbol
                val isStatic = candidate.metadata["isStatic"] == "true"
                val isWild = candidate.metadata["isAsterisk"] == "true"
                val ownerKey = if (isStatic && !isWild) obs.owner.substringBeforeLast('.') else obs.owner
                if (rule.source.owner == ownerKey && rule.source.wildcard == isWild) {
                    return ResolutionStatus.Match(
                        resolvedType = ResolvedType(obs.owner, "forge-fml", isWildcard = isWild),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                }
                return ResolutionStatus.Unrelated()
            }

            override fun resolveUnmatched(candidate: ResolutionCandidate, ruleSet: UnifiedRuleSet): UnmatchedRefusal? {
                val owner = candidate.observedSymbol.owner
                if (!owner.startsWith(OLD_FML_PREFIX)) return null
                return UnmatchedRefusal(
                    ruleId = ruleSet.id,
                    code = RefusalCode.UNSUPPORTED_LOADER_API,
                    reason = "Unsupported legacy FML symbol $owner",
                )
            }
        }
        return UnifiedRulePassAdapter(
            name = "Legacy Forge FML relocation (Unified v2 Shadow)",
            order = 165,
            ruleSet = fmlSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { projectDir, plan ->
                val changes = mutableListOf<Change>()
                for ((file, fileEdits) in plan.edits.groupBy { it.candidate.location.file }.toSortedMap()) {
                    val source = Files.readString(file)
                    val unit = parser.parse(source).result.orElseThrow()
                    LexicalPreservingPrinter.setup(unit)
                    val relative = projectDir.relativize(file)
                    val byKey = fileEdits.associateBy { it.candidate.location.nodeKey }
                    unit.imports.filter { it.nameAsString.startsWith(OLD_FML_PREFIX) }.forEachIndexed { idx, decl ->
                        val edit = byKey["imp:$idx"] ?: return@forEachIndexed
                        val oldName = decl.nameAsString
                        val newName = NEW_FML_PREFIX + oldName.removePrefix(OLD_FML_PREFIX)
                        decl.setName(newName)
                        changes += Change(relative, edit.candidate.location.line, "Relocate FML type", oldName, newName, Confidence.HIGH, edit.rule.id)
                    }
                    unit.findAll(AnnotationExpr::class.java).filter { it.nameAsString.startsWith(OLD_FML_PREFIX) }.forEachIndexed { idx, ann ->
                        val edit = byKey["ann:$idx"] ?: return@forEachIndexed
                        val oldName = ann.nameAsString
                        val newName = NEW_FML_PREFIX + oldName.removePrefix(OLD_FML_PREFIX)
                        ann.setName(newName)
                        changes += Change(relative, edit.candidate.location.line, "Relocate FML type", oldName, newName, Confidence.HIGH, edit.rule.id)
                    }
                    Files.writeString(file, LexicalPreservingPrinter.print(unit))
                }
                UnifiedExecutionOutcome(changes)
            },
        )
    }

    private fun buildApiShadowAdapter(
        apiSet: UnifiedRuleSet,
        sdkAvailable: (SymbolRef) -> Boolean,
    ): UnifiedRulePassAdapter {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val owners = apiSet.rules.map { it.source.owner }.toSet()
        val resolver = object : SymbolResolverAdapter {
            override val backendId = "forge-1.7.10-api-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable(target)
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val out = mutableListOf<ResolutionCandidate>()
                for (file in discoverJavaFiles(projectDir)) {
                    val src = Files.readString(file)
                    val unit = parser.parse(src).result.orElseThrow()
                    val starts = computeLineStarts(src)
                    val localTypeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in owners }.forEachIndexed { idx, imp ->
                        val r = imp.range.orElseThrow()
                        val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                        val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                        val simple = imp.nameAsString.substringAfterLast('.')
                        out += ResolutionCandidate(
                            location = SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "api:$idx"),
                            beforeText = imp.nameAsString,
                            observedSymbol = SymbolRef(owner = imp.nameAsString, namespace = "mcp-srg"),
                            metadata = mapOf("shadowed" to (simple in localTypeNames).toString()),
                        )
                    }
                }
                return out
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                if (candidate.observedSymbol.owner != rule.source.owner) return ResolutionStatus.Unrelated()
                if (candidate.metadata["shadowed"] == "true") {
                    return ResolutionStatus.Reject(RefusalCode.SHADOWED_OWNER, "Local class shadows ${rule.source.owner}")
                }
                return ResolutionStatus.Match(
                    resolvedType = ResolvedType(rule.source.owner, "mcp-srg"),
                    satisfiedGuards = rule.guards.toSet(),
                )
            }
        }
        return UnifiedRulePassAdapter(
            name = "Legacy Forge API types (Unified v2 Shadow)",
            order = 118,
            ruleSet = apiSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { projectDir, plan ->
                val changes = plan.edits.map { e ->
                    Change(
                        projectDir.relativize(e.candidate.location.file),
                        e.candidate.location.line,
                        e.rule.description,
                        e.candidate.beforeText,
                        e.afterText,
                        Confidence.HIGH,
                        e.rule.id,
                    )
                }
                UnifiedExecutionOutcome(changes)
            },
        )
    }
}
