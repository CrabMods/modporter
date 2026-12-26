package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Wave 2 non-invasive shadow-equivalence pilot for `neoforge-1.21.1-to-forge-1.20.1`.
 *
 * Loads the committed additive Unified Rule IR v2 definition
 * `docs/rules/unified/neoforge-1.21.1-to-forge-1.20.1.unified-v2.json` and exercises
 * the isolated `backend-neoforge-1211-to-forge-1201` strictly through `RulePacks.create(...)`
 * (zero production backend edits, zero compile-time backend coupling):
 * 1. Strict schema v2 integrity (595 rules, 0 collisions) and reversibility projections.
 * 2. Bit-exact shadow equivalence against untouched `Neo1211ToForge1201ApiPass` across
 *    dual-SDK type renames, `ResourceLocation` factories, unrelated user symbols, and
 *    explicit refusals (`DataComponentType`, `CustomPacketPayload`, `AttachmentType`,
 *    shadowed owners, missing target SDK).
 * 3. Bit-exact shadow equivalence against untouched `Neo1211ToForge1201MetadataPass`
 *    (`neoforge.mods.toml -> mods.toml` + `type="incompatible"`, missing mixin, and
 *    existing target collision refusals).
 * 4. Bit-exact shadow equivalence against untouched `Neo1211ToForge1201ResourcesPass`
 *    (`pack.mcmeta`, 21 `resource-renames.json` data folders, recipe `result.id -> result.item`,
 *    plus `result.components` and destination-folder collision refusals).
 */
class Neo1211ToForge1201UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        private const val UNIFIED_REL = "docs/rules/unified/neoforge-1.21.1-to-forge-1.20.1.unified-v2.json"

        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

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

        private fun computeLineStarts(text: String): IntArray {
            val starts = mutableListOf(0)
            for (i in text.indices) {
                if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n')) starts += i + 1
            }
            return starts.toIntArray()
        }

        private fun bounds(node: Node, lineStarts: IntArray): Pair<Int, Int> {
            val r = node.range.orElseThrow()
            return (lineStarts[r.begin.line - 1] + r.begin.column - 1) to
                (lineStarts[r.end.line - 1] + r.end.column)
        }
    }

    private data class SpanEdit(val start: Int, val before: String, val after: String)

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

    private fun neoBackportContext() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("forge", "1.20.1")),
        allowExperimental = true,
    )

    private fun authoritativePasses(): List<Pass> =
        RulePacks.create("neoforge1211-forge1201", neoBackportContext(), PipelineOptions(offline = true))

    @Test
    fun `unified-v2 definition loads strictly with 595 rules, zero collisions, and exact reversibility projections`() {
        val ruleSet = loadRuleSet()
        assertEquals("neoforge-1.21.1-to-forge-1.20.1.unified-v2", ruleSet.id)
        assertEquals("neoforge-1.21.1-to-forge-1.20.1", ruleSet.routeId)
        assertEquals("neoforge@1.21.1", ruleSet.from)
        assertEquals("forge@1.20.1", ruleSet.to)
        assertEquals("neoforge1211-forge1201", ruleSet.packId)
        assertEquals(595, ruleSet.rules.size)
        assertEquals(568, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(3, ruleSet.rules.count { it.kind == RuleKind.CALL_REWRITE })
        assertEquals(1, ruleSet.rules.count { it.kind == RuleKind.METADATA_MAPPING })
        assertEquals(23, ruleSet.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val contracted = ruleSet.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(183, contracted.size)
        assertEquals(
            "com.mojang.blaze3d.vertex.BufferBuilder.RenderedBuffer",
            contracted.getValue("minecraft.neo1211backport.rendered-buffer").target?.owner,
        )
        assertEquals(
            "net.minecraftforge.common.capabilities.ForgeCapabilities",
            contracted.getValue("neoforge.neo1211backport.forge-capabilities").target?.owner,
        )

        val typeBySource = ruleSet.rules.filter { it.kind == RuleKind.TYPE_RENAME }.associateBy { it.source.owner }
        assertEquals(
            "net.minecraftforge.common.extensions.IForgeItem",
            typeBySource.getValue("net.neoforged.neoforge.common.extensions.IItemExtension").target?.owner,
        )
        assertEquals(
            "net.minecraftforge.common.capabilities.ForgeCapabilities",
            typeBySource.getValue("net.neoforged.neoforge.capabilities.Capabilities").target?.owner,
        )
        assertEquals(
            "net.minecraftforge.common.MinecraftForge",
            typeBySource.getValue("net.neoforged.neoforge.common.NeoForge").target?.owner,
        )
        assertEquals(
            "net.minecraft.world.level.pathfinder.BlockPathTypes",
            typeBySource.getValue("net.minecraft.world.level.pathfinder.PathType").target?.owner,
        )
        assertEquals(
            "net.minecraft.world.level.block.EnchantmentTableBlock",
            typeBySource.getValue("net.minecraft.world.level.block.EnchantingTableBlock").target?.owner,
        )
        assertTrue(
            GuardType.LOADER_API in typeBySource.getValue("net.neoforged.neoforge.common.extensions.IItemExtension").guards
        )

        val projections = ruleSet.projectReverse()
        assertEquals(568, projections.count { it is ReverseProjection.Projected })
        assertEquals(27, projections.count { it is ReverseProjection.PairedRequired })
        assertEquals(0, projections.count { it is ReverseProjection.Refused })

        val adapter = UnifiedRulePassAdapter(
            "NeoForge 1.21.1 Backport Scope Check", 5, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "scope-only"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = emptyList<ResolutionCandidate>()
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) = ResolutionStatus.Unrelated()
            },
            UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )
        assertEquals(595, adapter.registeredRuleIds.size)
        assertTrue(adapter.isApplicable(tempDir, neoBackportContext()))
        val reverseCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.20.1"), PlatformCoordinate("neoforge", "1.21.1")),
            allowExperimental = true,
        )
        assertFalse(adapter.isApplicable(tempDir, reverseCtx))
    }

    @Test
    fun `Java API shadow pilot matches untouched Neo1211ToForge1201ApiPass across type renames, ResourceLocation factories, unrelated symbols, and refusals`() {
        val ruleSet = loadRuleSet()
        val typeRulesBySource = ruleSet.rules
            .filter { it.kind == RuleKind.TYPE_RENAME }
            .associateBy { it.source.owner }
        val rlRulesByMember = ruleSet.rules
            .filter { it.kind == RuleKind.CALL_REWRITE && it.source.owner == "net.minecraft.resources.ResourceLocation" }
            .associateBy { it.source.member!! }

        val authoritative = authoritativePasses().single {
            it.name == "Backport NeoForge 1.21.1 Java APIs to Forge 1.20.1"
        }

        val unprovableImports = mapOf(
            "net.minecraft.core.component.DataComponentType" to
                (RefusalCode.NON_LOSSLESS_FEATURE to "Unprovable custom DataComponentType has no lossless automatic Forge 1.20.1 NBT equivalent"),
            "net.minecraft.network.protocol.common.custom.CustomPacketPayload" to
                (RefusalCode.UNSUPPORTED_LOADER_API to "CustomPacketPayload / RegisterPayloadHandlersEvent requires explicit SimpleChannel contract proof"),
            "net.neoforged.neoforge.attachment.AttachmentType" to
                (RefusalCode.NON_LOSSLESS_FEATURE to "NeoForge AttachmentType has no lossless automatic Forge 1.20.1 Capability equivalent"),
        )

        fun buildApiShadow(targetAvailable: (SymbolRef) -> Boolean = { true }): UnifiedRulePassAdapter {
            val parser = JavaParser(
                ParserConfiguration().setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            )
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "neo1211-api-shadow-jp326"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = targetAvailable(target)

                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                    val javaRoot = projectDir.resolve("src/main/java")
                    if (!Files.isDirectory(javaRoot)) return emptyList()
                    val out = mutableListOf<ResolutionCandidate>()
                    Files.walk(javaRoot).use { stream ->
                        stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }
                            .sorted()
                            .forEach { file ->
                                val source = Files.readString(file, UTF_8)
                                val cu = parser.parse(source).result.orElseThrow()
                                val lineStarts = computeLineStarts(source)
                                val declaredTypes = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                                val typeParams = cu.findAll(TypeParameter::class.java).map { it.nameAsString }.toSet()
                                val hasRlImport = cu.imports.any {
                                    !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.resources.ResourceLocation"
                                }

                                // 1. Unprovable 1.21.1-only constructs -> discovered for explicit resolveUnmatched refusal.
                                cu.imports.filter { !it.isStatic && !it.isAsterisk }.forEachIndexed { idx, imp ->
                                    val fq = imp.nameAsString
                                    if (fq in unprovableImports) {
                                        val (s, e) = bounds(imp.name, lineStarts)
                                        val r = imp.range.orElseThrow()
                                        out += ResolutionCandidate(
                                            SourceLocation(file, r.begin.line, r.begin.column, s, e, "unprovable:$idx"),
                                            beforeText = fq,
                                            observedSymbol = SymbolRef(fq, namespace = "mojang-mapped"),
                                            metadata = mapOf("kind" to "unprovable"),
                                        )
                                    }
                                }

                                // 2. ResourceLocation factory calls (fromNamespaceAndPath, withDefaultNamespace, parse).
                                cu.findAll(MethodCallExpr::class.java).forEachIndexed { idx, call ->
                                    val scopeStr = call.scope.orElse(null)?.toString() ?: return@forEachIndexed
                                    val isRl = scopeStr == "net.minecraft.resources.ResourceLocation" ||
                                        (hasRlImport && scopeStr == "ResourceLocation")
                                    if (!isRl || call.nameAsString !in rlRulesByMember) return@forEachIndexed
                                    val expectedArity = rlRulesByMember.getValue(call.nameAsString).source.parameters.size
                                    if (call.arguments.size != expectedArity) return@forEachIndexed
                                    val (cs, ce) = bounds(call, lineStarts)
                                    val r = call.range.orElseThrow()
                                    val after = when (call.nameAsString) {
                                        "fromNamespaceAndPath" -> {
                                            val (a0s, a0e) = bounds(call.getArgument(0), lineStarts)
                                            val (a1s, a1e) = bounds(call.getArgument(1), lineStarts)
                                            "new $scopeStr(${source.substring(a0s, a0e)}, ${source.substring(a1s, a1e)})"
                                        }
                                        "withDefaultNamespace" -> {
                                            val (a0s, a0e) = bounds(call.getArgument(0), lineStarts)
                                            "new $scopeStr(\"minecraft\", ${source.substring(a0s, a0e)})"
                                        }
                                        "parse" -> {
                                            val (a0s, a0e) = bounds(call.getArgument(0), lineStarts)
                                            "new $scopeStr(${source.substring(a0s, a0e)})"
                                        }
                                        else -> return@forEachIndexed
                                    }
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, cs, ce, "rl-call:$idx"),
                                        beforeText = source.substring(cs, ce),
                                        observedSymbol = SymbolRef(
                                            "net.minecraft.resources.ResourceLocation",
                                            member = call.nameAsString,
                                            parameters = rlRulesByMember.getValue(call.nameAsString).source.parameters,
                                            namespace = "mojang-mapped",
                                        ),
                                        metadata = mapOf("kind" to "span", "after" to after),
                                    )
                                }

                                // 3. Dual-SDK verified TYPE_RENAME imports + simple-name type/field/call/method-ref uses.
                                val renamedSimple = linkedMapOf<String, Pair<String, String>>()
                                cu.imports.filter { !it.isStatic && !it.isAsterisk }.forEachIndexed { idx, imp ->
                                    val fq = imp.nameAsString
                                    val rule = typeRulesBySource[fq] ?: return@forEachIndexed
                                    val target = rule.target!!.owner
                                    val srcSimple = fq.substringAfterLast('.')
                                    val dstSimple = target.substringAfterLast('.')
                                    val shadowed = srcSimple in declaredTypes || dstSimple in declaredTypes ||
                                        srcSimple in typeParams || dstSimple in typeParams ||
                                        cu.imports.any {
                                            it !== imp && !it.isStatic && !it.isAsterisk &&
                                                it.nameAsString.substringAfterLast('.') == dstSimple && it.nameAsString != target
                                        }
                                    val (s, e) = bounds(imp.name, lineStarts)
                                    val r = imp.name.range.orElseThrow()
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, s, e, "imp:$idx"),
                                        beforeText = fq,
                                        observedSymbol = SymbolRef(fq, namespace = "mojang-mapped"),
                                        metadata = mapOf("kind" to "span", "after" to target, "shadowed" to shadowed.toString()),
                                    )
                                    if (!shadowed && srcSimple != dstSimple) {
                                        renamedSimple[srcSimple] = fq to dstSimple
                                    }
                                }

                                for ((srcSimple, pair) in renamedSimple) {
                                    val (fq, dstSimple) = pair
                                    val valueShadow = cu.findAll(SimpleName::class.java).any {
                                        it.asString() in setOf(srcSimple, dstSimple) && it.parentNode.orElse(null).let { p ->
                                            p is VariableDeclarator || p is Parameter || p is EnumConstantDeclaration
                                        }
                                    }
                                    cu.findAll(ClassOrInterfaceType::class.java).forEachIndexed { idx, t ->
                                        if (t.nameWithScope == srcSimple) {
                                            val (s, e) = bounds(t.name, lineStarts)
                                            val r = t.name.range.orElseThrow()
                                            out += ResolutionCandidate(
                                                SourceLocation(file, r.begin.line, r.begin.column, s, e, "type:$srcSimple:$idx"),
                                                beforeText = srcSimple,
                                                observedSymbol = SymbolRef(fq, namespace = "mojang-mapped"),
                                                metadata = mapOf("kind" to "span", "after" to dstSimple, "shadowed" to "false"),
                                            )
                                        }
                                    }
                                    if (!valueShadow) {
                                        cu.findAll(FieldAccessExpr::class.java).forEachIndexed { idx, fa ->
                                            if (fa.scope.toString() == srcSimple) {
                                                val (s, e) = bounds(fa.scope, lineStarts)
                                                val r = fa.scope.range.orElseThrow()
                                                out += ResolutionCandidate(
                                                    SourceLocation(file, r.begin.line, r.begin.column, s, e, "field:$srcSimple:$idx"),
                                                    beforeText = srcSimple,
                                                    observedSymbol = SymbolRef(fq, namespace = "mojang-mapped"),
                                                    metadata = mapOf("kind" to "span", "after" to dstSimple, "shadowed" to "false"),
                                                )
                                            }
                                        }
                                        cu.findAll(MethodCallExpr::class.java).forEachIndexed { idx, mc ->
                                            val sc = mc.scope.orElse(null) ?: return@forEachIndexed
                                            if (sc.toString() == srcSimple) {
                                                val (s, e) = bounds(sc, lineStarts)
                                                val r = sc.range.orElseThrow()
                                                out += ResolutionCandidate(
                                                    SourceLocation(file, r.begin.line, r.begin.column, s, e, "call:$srcSimple:$idx"),
                                                    beforeText = srcSimple,
                                                    observedSymbol = SymbolRef(fq, namespace = "mojang-mapped"),
                                                    metadata = mapOf("kind" to "span", "after" to dstSimple, "shadowed" to "false"),
                                                )
                                            }
                                        }
                                        cu.findAll(MethodReferenceExpr::class.java).forEachIndexed { idx, mr ->
                                            if (mr.scope.toString() == srcSimple) {
                                                val (s, e) = bounds(mr.scope, lineStarts)
                                                val r = mr.scope.range.orElseThrow()
                                                out += ResolutionCandidate(
                                                    SourceLocation(file, r.begin.line, r.begin.column, s, e, "mref:$srcSimple:$idx"),
                                                    beforeText = srcSimple,
                                                    observedSymbol = SymbolRef(fq, namespace = "mojang-mapped"),
                                                    metadata = mapOf("kind" to "span", "after" to dstSimple, "shadowed" to "false"),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                    }
                    return out
                }

                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                    if (candidate.metadata["kind"] == "unprovable") return ResolutionStatus.Unrelated()
                    if (candidate.observedSymbol != rule.source) return ResolutionStatus.Unrelated()
                    if (candidate.metadata["shadowed"] == "true") {
                        return ResolutionStatus.Reject(
                            RefusalCode.SHADOWED_OWNER,
                            "Local or conflicting declaration shadows NeoForge 1.21.1 type ${rule.source.owner}",
                        )
                    }
                    return ResolutionStatus.Match(
                        resolvedType = ResolvedType(rule.source.owner, namespace = "mojang-mapped", isShadowed = false),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                }

                override fun resolveUnmatched(candidate: ResolutionCandidate, ruleSet: UnifiedRuleSet): UnmatchedRefusal? {
                    if (candidate.metadata["kind"] != "unprovable") return null
                    val (code, reason) = unprovableImports[candidate.observedSymbol.owner] ?: return null
                    return UnmatchedRefusal(
                        ruleId = "neoforge-1.21.1-to-forge-1.20.1.refuse.${candidate.observedSymbol.owner.substringAfterLast('.').lowercase()}",
                        code = code,
                        reason = reason,
                    )
                }
            }

            val executor = UnifiedRuleExecutor { _, plan ->
                val changes = mutableListOf<Change>()
                for ((file, fileEdits) in plan.edits.groupBy { it.candidate.location.file.normalize() }) {
                    val before = Files.readString(file, UTF_8)
                    val spans = fileEdits.map { e ->
                        SpanEdit(
                            start = e.candidate.location.startOffset,
                            before = e.candidate.beforeText,
                            after = e.candidate.metadata.getValue("after"),
                        )
                    }.distinctBy { Triple(it.start, it.before, it.after) }.sortedByDescending { it.start }
                    val out = StringBuilder(before)
                    for (sp in spans) {
                        out.replace(sp.start, sp.start + sp.before.length, sp.after)
                    }
                    val after = out.toString()
                    if (after != before) {
                        Files.writeString(file, after, UTF_8)
                        changes += Change(
                            file, 1,
                            "Backport NeoForge 1.21.1 APIs to Forge 1.20.1",
                            before, after, Confidence.HIGH, "backport-neo1211-forge1201-api",
                        )
                    }
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow NeoForge 1.21.1 -> Forge 1.20.1 API", 5, ruleSet, resolver, executor)
        }

        val shadow = buildApiShadow()

        // 1. Positive case: dual-SDK type renames + NeoForge.EVENT_BUS + ResourceLocation factories.
        val positiveFiles = mapOf(
            "src/main/java/com/example/BackportSample.java" to """
                package com.example;

                import net.minecraft.core.dispenser.BlockSource;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.level.block.EnchantingTableBlock;
                import net.minecraft.world.level.chunk.status.ChunkStatus;
                import net.minecraft.world.level.pathfinder.PathType;
                import net.neoforged.neoforge.capabilities.Capabilities;
                import net.neoforged.neoforge.common.NeoForge;
                import net.neoforged.neoforge.common.extensions.IItemExtension;
                import net.neoforged.neoforge.event.server.ServerStartingEvent;

                public class BackportSample implements IItemExtension {
                    public static final ResourceLocation CUSTOM = ResourceLocation.fromNamespaceAndPath("demo", "stone");
                    public static final ResourceLocation VANILLA = ResourceLocation.withDefaultNamespace("dirt");
                    public static final ResourceLocation PARSED = ResourceLocation.parse("demo:oak");
                    public BlockSource source;
                    public Capabilities capabilities;
                    public EnchantingTableBlock table;
                    public ChunkStatus status;
                    public PathType path = PathType.OPEN;

                    public void wire() {
                        NeoForge.EVENT_BUS.addListener(this::onStart);
                    }

                    private void onStart(ServerStartingEvent event) {}
                }
            """.trimIndent() + "\n",
        )
        val (posAuth, posShadow) = seedPair("neo1211-api-positive", positiveFiles)
        val posReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posReport.equivalent, "NeoForge 1.21.1 API shadow drift: ${posReport.diffs}")
        assertEquals(1, posReport.shadowResult.changeCount)
        assertTrue(posReport.shadowResult.acceptedMatches.size >= 10)
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("iitemextension") })
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("resource-location-from-namespace-and-path") })
        val posRerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posRerun.equivalent, "NeoForge 1.21.1 API idempotency drift: ${posRerun.diffs}")
        assertEquals(0, posRerun.shadowResult.changeCount)

        // 2. Unrelated user types with identical simple names remain untouched.
        val unrelatedFiles = mapOf(
            "src/main/java/com/example/UserTypes.java" to """
                package com.example;

                import com.example.custom.Capabilities;
                import com.example.custom.PathType;
                import com.example.custom.ResourceLocation;

                public class UserTypes {
                    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("user", "x");
                    public PathType kind;
                    public Capabilities caps;
                }
            """.trimIndent() + "\n",
        )
        val (unrelAuth, unrelShadow) = seedPair("neo1211-api-unrelated", unrelatedFiles)
        val unrelReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, unrelAuth, unrelShadow)
        assertTrue(unrelReport.equivalent, "NeoForge 1.21.1 unrelated symbol drift: ${unrelReport.diffs}")
        assertEquals(0, unrelReport.shadowResult.changeCount)

        // 3. Explicit unprovable construct refusals: BOTH authoritative and shadow fail closed with zero mutations.
        val refusalCases = linkedMapOf(
            "neo1211-refuse-data-component-type" to (
                "[NON_LOSSLESS_FEATURE]" to mapOf(
                    "src/main/java/com/example/Dc.java" to
                        "package com.example;\nimport net.minecraft.core.component.DataComponentType;\npublic class Dc { public DataComponentType<String> t; }\n",
                )
            ),
            "neo1211-refuse-custom-payload" to (
                "[UNSUPPORTED_LOADER_API]" to mapOf(
                    "src/main/java/com/example/Net.java" to
                        "package com.example;\nimport net.minecraft.network.protocol.common.custom.CustomPacketPayload;\npublic interface Net extends CustomPacketPayload {}\n",
                )
            ),
            "neo1211-refuse-attachment-type" to (
                "[NON_LOSSLESS_FEATURE]" to mapOf(
                    "src/main/java/com/example/Att.java" to
                        "package com.example;\nimport net.neoforged.neoforge.attachment.AttachmentType;\npublic class Att { public AttachmentType<String> a; }\n",
                )
            ),
        )
        for ((name, spec) in refusalCases) {
            val (expectedTag, files) = spec
            val (authDir, shadowDir) = seedPair(name, files)
            val report = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(report.equivalent, "Refusal shadow drift in $name: ${report.diffs}")
            assertTrue(report.authoritativeResult.errorCount > 0, "Expected authoritative error in $name")
            assertTrue(report.shadowResult.refusals.any { expectedTag in it.reason },
                "Expected $expectedTag in $name, got ${report.shadowResult.refusals}")
            assertEquals(0, report.shadowResult.changeCount)
        }

        // 4. Shadowed-owner negative control on UnifiedRulePassAdapter.
        val (_, shadowedDir) = seedPair(
            "neo1211-api-shadowed",
            mapOf(
                "src/main/java/com/example/Capabilities.java" to
                    "package com.example;\nimport net.neoforged.neoforge.capabilities.Capabilities;\npublic class Capabilities {}\n",
            ),
        )
        val shadowedRes = shadow.apply(shadowedDir)
        assertEquals(0, shadowedRes.changeCount)
        assertTrue(shadowedRes.refusals.any { "[SHADOWED_OWNER]" in it.reason })

        // 5. Missing target Forge 1.20.1 SDK negative control.
        val (_, missingSdkDir) = seedPair("neo1211-api-missing-sdk", positiveFiles)
        val missingRes = buildApiShadow(targetAvailable = { false }).apply(missingSdkDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })
        assertTrue("IItemExtension" in missingSdkDir.resolve("src/main/java/com/example/BackportSample.java").readText())
    }

    @Test
    fun `metadata shadow pilot matches untouched Neo1211ToForge1201MetadataPass on neoforge_mods_toml translation and refusals`() {
        val ruleSet = loadRuleSet()
        val authoritative = authoritativePasses().single {
            it.name == "Backport NeoForge 1.21.1 mod metadata to Forge 1.20.1"
        }

        fun translateToml(input: String, project: Path): Result<String> = runCatching {
            val nl = if ("\r\n" in input) "\r\n" else "\n"
            var inDep = false
            var inMixins = false
            var depModId: String? = null
            val outLines = mutableListOf<String>()
            for (rawLine in input.split(Regex("\r?\n"))) {
                val trimmed = rawLine.trim()
                when {
                    Regex("""^\[\[mixins]]""").containsMatchIn(trimmed) -> {
                        inDep = false; inMixins = true; depModId = null
                    }
                    inMixins && Regex("""^config[ \t]*=[ \t]*["']([^"']+)["']""").containsMatchIn(trimmed) -> {
                        val cfg = Regex("""^config[ \t]*=[ \t]*["']([^"']+)["']""").find(trimmed)!!.groupValues[1]
                        require(
                            project.resolve("src/main/resources/$cfg").isRegularFile(NOFOLLOW_LINKS) ||
                                project.resolve("src/main/templates/$cfg").isRegularFile(NOFOLLOW_LINKS)
                        ) { "MISSING_MIXIN:$cfg" }
                    }
                    inMixins && (trimmed.isEmpty() || trimmed.startsWith('#')) -> Unit
                    inMixins && !trimmed.startsWith("[[") && !trimmed.startsWith("[") ->
                        throw IllegalArgumentException("UNSUPPORTED_MIXIN:$trimmed")
                    trimmed.startsWith("[[dependencies.") -> {
                        inMixins = false; inDep = true; depModId = null; outLines += rawLine
                    }
                    trimmed.startsWith("[[") -> {
                        inMixins = false; inDep = false; depModId = null; outLines += rawLine
                    }
                    trimmed.startsWith("[") -> {
                        inMixins = false; outLines += rawLine
                    }
                    Regex("""^loaderVersion[ \t]*=""").containsMatchIn(trimmed) -> outLines += "loaderVersion=\"[47,)\""
                    inDep && Regex("""^modId[ \t]*=[ \t]*["']neoforge["']""").containsMatchIn(trimmed) -> {
                        depModId = "neoforge"
                        outLines += rawLine.replace(Regex("""(["'])neoforge\1"""), "\"forge\"")
                    }
                    inDep && Regex("""^modId[ \t]*=[ \t]*["']minecraft["']""").containsMatchIn(trimmed) -> {
                        depModId = "minecraft"
                        outLines += rawLine
                    }
                    inDep && Regex("""^type[ \t]*=[ \t]*["']required["']""").containsMatchIn(trimmed) -> {
                        val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                        outLines += "${indent}mandatory=true"
                    }
                    inDep && Regex("""^type[ \t]*=[ \t]*["']optional["']""").containsMatchIn(trimmed) -> {
                        val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                        outLines += "${indent}mandatory=false"
                    }
                    inDep && Regex("""^type[ \t]*=[ \t]*["'](?:incompatible|discouraged)["']""").containsMatchIn(trimmed) ->
                        throw IllegalArgumentException("UNSUPPORTED_DEP:$trimmed")
                    inDep && depModId == "neoforge" && Regex("""^versionRange[ \t]*=""").containsMatchIn(trimmed) -> {
                        val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                        outLines += "${indent}versionRange=\"[47,)\""
                    }
                    inDep && depModId == "minecraft" && Regex("""^versionRange[ \t]*=""").containsMatchIn(trimmed) -> {
                        val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                        outLines += "${indent}versionRange=\"[1.20.1,1.21)\""
                    }
                    else -> outLines += rawLine
                }
            }
            outLines.joinToString(nl)
        }

        val resolver = object : SymbolResolverAdapter {
            override val backendId = "neo1211-metadata-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val src = projectDir.resolve("src/main/resources/META-INF/neoforge.mods.toml")
                if (!Files.exists(src, NOFOLLOW_LINKS)) return emptyList()
                val dst = src.resolveSibling("mods.toml")
                val before = src.readText()
                val meta = mutableMapOf<String, String>()
                if (Files.exists(dst, NOFOLLOW_LINKS)) {
                    meta["errorCode"] = RefusalCode.CONFLICTING_RULE.name
                    meta["errorReason"] = "Target META-INF/mods.toml already exists"
                } else {
                    val translated = translateToml(before, projectDir)
                    if (translated.isSuccess) {
                        meta["after"] = translated.getOrThrow()
                    } else {
                        val msg = translated.exceptionOrNull()?.message.orEmpty()
                        val code = when {
                            msg.startsWith("MISSING_MIXIN:") -> RefusalCode.MISSING_TARGET_SDK
                            msg.startsWith("UNSUPPORTED_MIXIN:") -> RefusalCode.UNSUPPORTED_LOADER_API
                            else -> RefusalCode.NON_LOSSLESS_FEATURE
                        }
                        meta["errorCode"] = code.name
                        meta["errorReason"] = msg
                    }
                }
                return listOf(
                    ResolutionCandidate(
                        location = SourceLocation(src, 1, 1, 0, before.length, "neoforge-mods-toml"),
                        beforeText = before,
                        observedSymbol = SymbolRef("META-INF/neoforge.mods.toml", namespace = "neoforge-metadata"),
                        outputPath = dst,
                        metadata = meta,
                    )
                )
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                if (rule.kind != RuleKind.METADATA_MAPPING || candidate.observedSymbol != rule.source) {
                    return ResolutionStatus.Unrelated()
                }
                val errCode = candidate.metadata["errorCode"]
                if (errCode != null) {
                    return ResolutionStatus.Reject(RefusalCode.valueOf(errCode), candidate.metadata.getValue("errorReason"))
                }
                return ResolutionStatus.Match(satisfiedGuards = rule.guards.toSet())
            }
        }

        val executor = UnifiedRuleExecutor { _, plan ->
            val changes = plan.edits.map { edit ->
                val src = edit.candidate.location.file
                val dst = edit.outputPath!!
                val after = edit.candidate.metadata.getValue("after")
                dst.writeText(after)
                Files.delete(src)
                Change(
                    dst, 1, edit.description, edit.candidate.beforeText, after,
                    edit.rule.confidence, edit.rule.id,
                )
            }
            UnifiedExecutionOutcome(changes)
        }

        val shadow = UnifiedRulePassAdapter("Shadow NeoForge 1.21.1 Metadata", 19, ruleSet, resolver, executor)

        val positiveFiles = mapOf(
            "src/main/resources/demo.mixins.json" to """{"required":true,"package":"com.example.mixin","mixins":[]}""",
            "src/main/resources/META-INF/neoforge.mods.toml" to """
                modLoader="javafml"
                loaderVersion="[4,)"
                license="MIT"
                [[mods]]
                modId="demo"
                version="1.0.0"
                [[mixins]]
                config="demo.mixins.json"
                [[dependencies.demo]]
                modId="neoforge"
                type="required"
                versionRange="[21.1,)"
                [[dependencies.demo]]
                modId="minecraft"
                type="required"
                versionRange="[1.21.1]"
                [[dependencies.demo]]
                modId="jei"
                type="optional"
                versionRange="[19,)"
            """.trimIndent() + "\n",
        )
        val (posAuth, posShadow) = seedPair("neo1211-meta-positive", positiveFiles)
        val posReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posReport.equivalent, "Metadata shadow drift: ${posReport.diffs}")
        assertFalse(Files.exists(posShadow.resolve("src/main/resources/META-INF/neoforge.mods.toml")))
        assertTrue(Files.isRegularFile(posShadow.resolve("src/main/resources/META-INF/mods.toml")))
        val rerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(rerun.equivalent, "Metadata idempotency drift: ${rerun.diffs}")
        assertEquals(0, rerun.shadowResult.changeCount)

        // Refusal 1: incompatible dependency type
        val (incAuth, incShadow) = seedPair(
            "neo1211-meta-incompatible",
            mapOf(
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader="javafml"
                    loaderVersion="[4,)"
                    license="MIT"
                    [[dependencies.demo]]
                    modId="conflictmod"
                    type="incompatible"
                    versionRange="[1,)"
                """.trimIndent() + "\n",
            ),
        )
        val incReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, incAuth, incShadow)
        assertTrue(incReport.equivalent, "Incompatible dep refusal drift: ${incReport.diffs}")
        assertTrue(incReport.shadowResult.refusals.any { "[NON_LOSSLESS_FEATURE]" in it.reason })

        // Refusal 2: missing mixin config JSON
        val (mxAuth, mxShadow) = seedPair(
            "neo1211-meta-missing-mixin",
            mapOf(
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader="javafml"
                    loaderVersion="[4,)"
                    license="MIT"
                    [[mixins]]
                    config="absent.mixins.json"
                """.trimIndent() + "\n",
            ),
        )
        val mxReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, mxAuth, mxShadow)
        assertTrue(mxReport.equivalent, "Missing mixin refusal drift: ${mxReport.diffs}")
        assertTrue(mxReport.shadowResult.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })

        // Refusal 3: target mods.toml already exists
        val (colAuth, colShadow) = seedPair(
            "neo1211-meta-existing-mods-toml",
            mapOf(
                "src/main/resources/META-INF/neoforge.mods.toml" to "modLoader=\"javafml\"\nloaderVersion=\"[4,)\"\n",
                "src/main/resources/META-INF/mods.toml" to "modLoader=\"javafml\"\nloaderVersion=\"[47,)\"\n",
            ),
        )
        val colReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, colAuth, colShadow)
        assertTrue(colReport.equivalent, "Existing mods.toml collision drift: ${colReport.diffs}")
        assertTrue(colReport.shadowResult.refusals.any { "[CONFLICTING_RULE]" in it.reason })
    }

    @Test
    fun `resources shadow pilot matches untouched Neo1211ToForge1201ResourcesPass on pack_mcmeta, 21 data folders, recipes, and refusals`() {
        val ruleSet = loadRuleSet()
        val folderRules = ruleSet.rules
            .filter { it.kind == RuleKind.RESOURCE_FORMAT && it.rewriteTemplate?.startsWith("rename-folder:") == true }
            .map { rule ->
                val pair = rule.rewriteTemplate!!.removePrefix("rename-folder:").split("->")
                Triple(pair[0], pair[1], rule)
            }
            .sortedByDescending { it.first.length }
        assertEquals(21, folderRules.size)

        val authoritative = authoritativePasses().single {
            it.name == "Backport NeoForge 1.21.1 pack metadata, data folders, and recipes to Forge 1.20.1"
        }

        fun convertPackMcmeta(input: String): String {
            val root = Json.parseToJsonElement(input).jsonObject
            val pack = root["pack"]?.jsonObject ?: return input
            val fmt = (pack["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
                ?: throw IllegalArgumentException("Missing integer pack_format in pack.mcmeta")
            require(fmt in setOf(34, 48, 15)) { "Unexpected pack_format $fmt" }
            val updatedPack = buildJsonObject {
                for ((k, v) in pack) {
                    when (k) {
                        "supported_formats", "min_format", "max_format" -> Unit
                        "pack_format" -> put("pack_format", JsonPrimitive(15))
                        else -> put(k, v)
                    }
                }
            }
            val updatedRoot = JsonObject(root.toMutableMap().apply { put("pack", updatedPack) })
            return prettyJson.encodeToString(JsonObject.serializer(), updatedRoot) + "\n"
        }

        fun convertRecipe(input: String): String {
            val obj = Json.parseToJsonElement(input).jsonObject
            val resultEl = obj["result"] as? JsonObject ?: return input
            require("components" !in resultEl) {
                "Recipe result contains 1.21.1 data components with no lossless Forge 1.20.1 NBT equivalent"
            }
            if ("id" !in resultEl) return input
            require("item" !in resultEl) { "Recipe result contains both 'id' and 'item' keys" }
            val newResult = buildJsonObject {
                for ((k, v) in resultEl) {
                    if (k == "id") put("item", v) else put(k, v)
                }
            }
            val next = buildJsonObject {
                for ((k, v) in obj) {
                    if (k == "result") put("result", newResult) else put(k, v)
                }
            }
            return prettyJson.encodeToString(JsonObject.serializer(), next) + "\n"
        }

        val resolver = object : SymbolResolverAdapter {
            override val backendId = "neo1211-resources-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val out = mutableListOf<ResolutionCandidate>()
                val resRoot = projectDir.resolve("src/main/resources")

                val packFile = resRoot.resolve("pack.mcmeta")
                if (Files.isRegularFile(packFile, NOFOLLOW_LINKS)) {
                    val before = packFile.readText()
                    val conv = runCatching { convertPackMcmeta(before) }
                    if (conv.isFailure) {
                        out += ResolutionCandidate(
                            SourceLocation(packFile, 1, 1, 0, before.length, "pack-mcmeta"),
                            before, SymbolRef("pack.mcmeta", namespace = "neoforge-resource"),
                            metadata = mapOf("errorCode" to RefusalCode.NON_LOSSLESS_FEATURE.name, "errorReason" to conv.exceptionOrNull()!!.message!!),
                        )
                    } else if (conv.getOrThrow() != before) {
                        out += ResolutionCandidate(
                            SourceLocation(packFile, 1, 1, 0, before.length, "pack-mcmeta"),
                            before, SymbolRef("pack.mcmeta", namespace = "neoforge-resource"),
                            metadata = mapOf("kind" to "write", "after" to conv.getOrThrow()),
                        )
                    }
                }

                val dataRoot = resRoot.resolve("data")
                if (dataRoot.isDirectory(NOFOLLOW_LINKS)) {
                    Files.list(dataRoot).use { namespaces ->
                        for (ns in namespaces.sorted().toList()) {
                            if (!ns.isDirectory(NOFOLLOW_LINKS)) continue
                            for ((fromRel, toRel, rule) in folderRules) {
                                val srcFolder = ns.resolve(fromRel)
                                if (!srcFolder.isDirectory(NOFOLLOW_LINKS)) continue
                                val dstFolder = ns.resolve(toRel)
                                val meta = mutableMapOf("kind" to "move", "fromRel" to fromRel, "toRel" to toRel)
                                if (Files.exists(dstFolder, NOFOLLOW_LINKS)) {
                                    meta["errorCode"] = RefusalCode.CONFLICTING_RULE.name
                                    meta["errorReason"] = "Target plural folder already exists: $toRel"
                                }
                                out += ResolutionCandidate(
                                    SourceLocation(srcFolder, 1, 1, 0, 0, "dir:${ns.fileName}:$fromRel"),
                                    fromRel, rule.source, outputPath = dstFolder, metadata = meta,
                                )
                            }
                            for (recipeDirName in listOf("recipe", "recipes")) {
                                val rDir = ns.resolve(recipeDirName)
                                if (!rDir.isDirectory(NOFOLLOW_LINKS)) continue
                                Files.walk(rDir).use { stream ->
                                    stream.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.toString().endsWith(".json") }
                                        .sorted()
                                        .forEach { file ->
                                            val before = file.readText()
                                            val conv = runCatching { convertRecipe(before) }
                                            val targetFile = if (recipeDirName == "recipe") {
                                                ns.resolve("recipes").resolve(rDir.relativize(file))
                                            } else file
                                            if (conv.isFailure) {
                                                val msg = conv.exceptionOrNull()!!.message!!
                                                val code = if ("both 'id' and 'item'" in msg) RefusalCode.CONFLICTING_RULE else RefusalCode.NON_LOSSLESS_FEATURE
                                                out += ResolutionCandidate(
                                                    SourceLocation(file, 1, 1, 0, before.length, "recipe:${file.fileName}"),
                                                    before, SymbolRef("data/*/recipe/*.json#result.id", namespace = "neoforge-data"),
                                                    metadata = mapOf("errorCode" to code.name, "errorReason" to msg),
                                                )
                                            } else if (conv.getOrThrow() != before) {
                                                out += ResolutionCandidate(
                                                    SourceLocation(file, 1, 1, 0, before.length, "recipe:${file.fileName}"),
                                                    before, SymbolRef("data/*/recipe/*.json#result.id", namespace = "neoforge-data"),
                                                    outputPath = targetFile,
                                                    metadata = mapOf("kind" to "recipe", "after" to conv.getOrThrow()),
                                                )
                                            }
                                        }
                                }
                            }
                        }
                    }
                }
                return out
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                if (rule.kind != RuleKind.RESOURCE_FORMAT || candidate.observedSymbol != rule.source) {
                    return ResolutionStatus.Unrelated()
                }
                val errCode = candidate.metadata["errorCode"]
                if (errCode != null) {
                    return ResolutionStatus.Reject(RefusalCode.valueOf(errCode), candidate.metadata.getValue("errorReason"))
                }
                return ResolutionStatus.Match(satisfiedGuards = rule.guards.toSet())
            }
        }

        val executor = UnifiedRuleExecutor { _, plan ->
            val changes = mutableListOf<Change>()
            // 1. Write pack.mcmeta
            for (edit in plan.edits.filter { it.candidate.metadata["kind"] == "write" }) {
                val file = edit.candidate.location.file
                val after = edit.candidate.metadata.getValue("after")
                file.writeText(after)
                changes += Change(file, 1, edit.description, edit.candidate.beforeText, after, edit.rule.confidence, edit.rule.id)
            }
            // 2. Move singular folders to plural folders (deepest path first, matching Neo1211ToForge1201ResourcesPass)
            for (edit in plan.edits.filter { it.candidate.metadata["kind"] == "move" }
                .sortedByDescending { it.candidate.metadata.getValue("fromRel").length }) {
                val src = edit.candidate.location.file
                val dst = edit.outputPath!!
                dst.parent?.let { Files.createDirectories(it) }
                Files.move(src, dst)
                changes += Change(
                    src, 1, edit.description,
                    edit.candidate.metadata.getValue("fromRel"),
                    edit.candidate.metadata.getValue("toRel"),
                    edit.rule.confidence, edit.rule.id,
                )
            }
            // 3. Rewrite recipes at their post-move destination path
            for (edit in plan.edits.filter { it.candidate.metadata["kind"] == "recipe" }) {
                val dst = edit.outputPath!!
                val after = edit.candidate.metadata.getValue("after")
                dst.writeText(after)
                changes += Change(dst, 1, edit.description, edit.candidate.beforeText, after, edit.rule.confidence, edit.rule.id)
            }
            UnifiedExecutionOutcome(changes)
        }

        val shadow = UnifiedRulePassAdapter("Shadow NeoForge 1.21.1 Resources", 15, ruleSet, resolver, executor)

        val positiveFiles = mapOf(
            "src/main/resources/pack.mcmeta" to
                """{"pack":{"description":"demo","pack_format":34,"supported_formats":{"min_inclusive":34,"max_inclusive":48}}}""",
            "src/main/resources/data/demo/recipe/torch.json" to
                """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:stick"}],"result":{"id":"minecraft:torch","count":1}}""",
            "src/main/resources/data/demo/tags/block/mineable.json" to """{"replace":false,"values":["minecraft:stone"]}""",
            "src/main/resources/data/demo/tags/item/gems.json" to """{"replace":false,"values":["minecraft:diamond"]}""",
            "src/main/resources/data/demo/advancement/root.json" to """{"criteria":{"tick":{"trigger":"minecraft:tick"}}}""",
            "src/main/resources/data/demo/loot_table/blocks/ore.json" to """{"type":"minecraft:block","pools":[]}""",
        )
        val (posAuth, posShadow) = seedPair("neo1211-res-positive", positiveFiles)
        val posReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posReport.equivalent, "Resources shadow drift: ${posReport.diffs}")
        assertTrue(Files.isRegularFile(posShadow.resolve("src/main/resources/data/demo/recipes/torch.json")))
        assertTrue(Files.isRegularFile(posShadow.resolve("src/main/resources/data/demo/tags/blocks/mineable.json")))
        assertTrue(Files.isRegularFile(posShadow.resolve("src/main/resources/data/demo/loot_tables/blocks/ore.json")))
        val rerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(rerun.equivalent, "Resources idempotency drift: ${rerun.diffs}")
        assertEquals(0, rerun.shadowResult.changeCount)

        // Refusal 1: recipe result.components has no lossless Forge 1.20.1 NBT equivalent.
        val (compAuth, compShadow) = seedPair(
            "neo1211-res-components-refuse",
            mapOf(
                "src/main/resources/data/demo/recipes/custom.json" to
                    """{"type":"minecraft:crafting_shapeless","ingredients":[],"result":{"id":"minecraft:stick","components":{"minecraft:custom_name":"\"hi\""}}}""",
            ),
        )
        val compReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, compAuth, compShadow)
        assertTrue(compReport.equivalent, "Recipe components refusal drift: ${compReport.diffs}")
        assertTrue(compReport.shadowResult.refusals.any { "[NON_LOSSLESS_FEATURE]" in it.reason })

        // Refusal 2: destination plural folder already exists alongside singular folder.
        val (colAuth, colShadow) = seedPair(
            "neo1211-res-folder-collision",
            mapOf(
                "src/main/resources/data/demo/recipe/a.json" to """{"type":"minecraft:crafting_shapeless","ingredients":[],"result":{"item":"minecraft:stick"}}""",
                "src/main/resources/data/demo/recipes/b.json" to """{"type":"minecraft:crafting_shapeless","ingredients":[],"result":{"item":"minecraft:torch"}}""",
            ),
        )
        val colReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, colAuth, colShadow)
        assertTrue(colReport.equivalent, "Folder collision refusal drift: ${colReport.diffs}")
        assertTrue(colReport.shadowResult.refusals.any { "[CONFLICTING_RULE]" in it.reason })
    }
}
