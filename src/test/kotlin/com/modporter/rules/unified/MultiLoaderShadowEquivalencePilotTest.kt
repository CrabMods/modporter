package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Multi-loader non-invasive shadow-equivalence pilots across 4 additional untouched routes:
 * 1. `forge-1.8.9-to-forge-1.12.2` (Legacy Forge forward)
 * 2. `forge-1.16.5-to-forge-1.18.2` (Modern Forge MCP -> Mojang forward)
 * 3. `forge-1.20.1-to-forge-1.19.2` (Modern Forge backport)
 * 4. `fabric-1.20.1-to-fabric-1.21.1` (Fabric Yarn)
 *
 * Keeps every production backend 100% untouched and authoritative while proving:
 * - Strict JSON v2 `UnifiedRuleSet` extraction + reversibility projection with zero collisions
 * - Bit-exact file output, blocking-outcome, and change-site equivalence against real
 *   passes resolved directly via `RulePacks.create(...)`
 * - Positive, unrelated-symbol, shadowed-owner, evaluation-order, and missing-SDK controls.
 */
class MultiLoaderShadowEquivalencePilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        private val prettyJson = Json { prettyPrint = true }

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun slug(raw: String): String =
            raw.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "rule" }

        /**
         * Generic declarative extractor for 2-column `old\tnew` TSV type-move tables,
         * grouping any many-to-one target collisions into explicit ONE_WAY merges.
         */
        fun extractTypePairsRuleSet(
            resourcePath: String,
            repoLocationPrefix: String,
            setId: String,
            routeId: String,
            from: String,
            to: String,
            packId: String,
            srcNamespace: String,
            dstNamespace: String,
            contractMap: Map<String, Pair<String, List<GuardType>>> = emptyMap(),
        ): UnifiedRuleSet {
            val rawBytes = checkNotNull(javaClass.classLoader.getResourceAsStream(resourcePath)) {
                "Missing untouched backend resource: $resourcePath"
            }.use { it.readBytes() }
            val digest = sha256Hex(rawBytes)
            val bySource = linkedMapOf<String, Pair<String, Int>>()
            rawBytes.decodeToString().lineSequence().forEachIndexed { idx, raw ->
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed
                val parts = trimmed.split('\t')
                require(parts.size == 2) { "Expected 2 columns at $resourcePath:${idx + 1}" }
                bySource.putIfAbsent(parts[0], parts[1] to (idx + 1))
            }
            val byTarget = linkedMapOf<String, MutableList<Pair<String, Int>>>()
            for ((src, pair) in bySource) {
                byTarget.getOrPut(pair.first) { mutableListOf() }.add(src to pair.second)
            }
            val usedIds = linkedSetOf<String>()
            val rules = mutableListOf<UnifiedRule>()
            for ((dst, entries) in byTarget.entries.sortedBy { it.key }) {
                val sorted = entries.sortedBy { it.first }
                val sources = sorted.map { it.first }
                val isMerge = sources.size > 1
                val isGenerated = dst.startsWith("\$C.") || dst.startsWith("com.modporter.generated.")
                val reversibility = if (isMerge || isGenerated) Reversibility.ONE_WAY else Reversibility.GUARDED
                val contractInfo = if (!isMerge) contractMap[sources.first()] else null
                val guards = buildList {
                    add(GuardType.RESOLVED_OWNER)
                    add(GuardType.TARGET_SDK)
                    if (reversibility == Reversibility.GUARDED) add(GuardType.TYPE_REFERENCE_ONLY)
                    if (isGenerated) add(GuardType.GENERATED_PROVENANCE)
                    contractInfo?.second?.forEach { g -> if (g !in this) add(g) }
                }
                var rid = "$routeId.type.${slug("${sources.first()}-to-$dst")}"
                var n = 2
                while (!usedIds.add(rid)) {
                    rid = "$routeId.type.${slug("${sources.first()}-to-$dst")}-${n++}"
                }
                rules += UnifiedRule(
                    id = rid,
                    contractId = contractInfo?.first,
                    kind = RuleKind.TYPE_RENAME,
                    reversibility = reversibility,
                    confidence = Confidence.HIGH,
                    source = SymbolRef(owner = sources.first(), namespace = srcNamespace),
                    additionalSources = sources.drop(1).map { SymbolRef(owner = it, namespace = srcNamespace) },
                    target = SymbolRef(owner = dst, namespace = dstNamespace),
                    guards = guards,
                    refusalPolicies = mapOf(
                        RefusalCode.SHADOWED_OWNER to "Local or conflicting declaration shadows ${sources.first()}",
                        RefusalCode.MISSING_TARGET_SDK to "Target SDK missing $dst",
                        RefusalCode.AMBIGUOUS_TARGET to "Multiple source types map to $dst",
                    ),
                    reverseRefusalReason = if (reversibility == Reversibility.ONE_WAY) {
                        "Non-invertible type merge or compat target for $dst"
                    } else null,
                    evidence = sorted.map { (_, lineNo) ->
                        EvidenceRef(kind = "table-row", location = "$repoLocationPrefix$resourcePath#$lineNo", sha256 = digest)
                    },
                    description = "Relocate ${sources.joinToString(", ")} to $dst",
                )
            }
            val rawSet = UnifiedRuleSet(
                id = setId,
                routeId = routeId,
                from = from,
                to = to,
                packId = packId,
                rules = rules,
            )
            return UnifiedRuleLoader.load(UnifiedRuleLoader.encode(rawSet))
        }

        private fun compileStubJar(workDir: Path, jarPath: Path, sources: Map<String, String>) {
            val compiler = checkNotNull(ToolProvider.getSystemJavaCompiler()) {
                "JDK compiler required for synthetic SDK stub compilation"
            }
            val srcRoot = workDir.resolve("src").createDirectories()
            val classesRoot = workDir.resolve("classes").createDirectories()
            val javaFiles = sources.map { (fqn, body) ->
                val rel = fqn.replace('.', '/') + ".java"
                val file = srcRoot.resolve(rel)
                file.parent.createDirectories()
                file.writeText(body)
                file.toFile()
            }
            val fm = compiler.getStandardFileManager(null, null, UTF_8)
            fm.use { manager ->
                val units = manager.getJavaFileObjectsFromFiles(javaFiles)
                val ok = compiler.getTask(null, manager, null, listOf("-d", classesRoot.toString()), null, units).call()
                check(ok) { "Synthetic SDK stub compilation failed for $jarPath" }
            }
            jarPath.parent.createDirectories()
            JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
                Files.walk(classesRoot).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        val entryName = classesRoot.relativize(cls).toString().replace('\\', '/')
                        jos.putNextEntry(JarEntry(entryName))
                        jos.write(Files.readAllBytes(cls))
                        jos.closeEntry()
                    }
                }
            }
        }

        private fun createSyntheticSdkPair(
            root: Path,
            routeId: String,
            from: PlatformCoordinate,
            to: PlatformCoordinate,
            sourceStubs: Map<String, String>,
            targetStubs: Map<String, String>,
        ): SdkPair {
            val lockDir = root.resolve("sdk-$routeId").createDirectories()
            val srcJar = lockDir.resolve("source.jar")
            val dstJar = lockDir.resolve("target.jar")
            compileStubJar(lockDir.resolve("src-build"), srcJar, sourceStubs)
            compileStubJar(lockDir.resolve("dst-build"), dstJar, targetStubs)
            val srcSha = sha256Hex(Files.readAllBytes(srcJar))
            val dstSha = sha256Hex(Files.readAllBytes(dstJar))
            val lockFile = lockDir.resolve("sdk.json")
            lockFile.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "$routeId",
                  "source": {"path": "source.jar", "sha256": "$srcSha"},
                  "target": {"path": "target.jar", "sha256": "$dstSha"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent() + "\n"
            )
            val plan = MigrationRoutes.planner.plan(from, to)
            val ctx = MigrationEngine.context(plan, allowExperimental = true)
            return checkNotNull(SdkPair.resolve(lockFile, ctx))
        }

        private fun computeLineStarts(source: String): IntArray {
            val starts = mutableListOf(0)
            source.forEachIndexed { idx, ch -> if (ch == '\n') starts += idx + 1 }
            return starts.toIntArray()
        }

        private fun offsetOf(lineStarts: IntArray, line: Int, column: Int): Int =
            lineStarts.getOrElse(line - 1) { lineStarts.last() } + (column - 1).coerceAtLeast(0)
    }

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

    // =========================================================================
    // Pilot 1: forge-1.8.9-to-forge-1.12.2 (Legacy Forge forward)
    // =========================================================================

    @Test
    fun `forge-1_8_9-to-1_12_2 shadow pilot matches untouched ResourcePass AT class moves with zero drift`() {
        val ruleSet = extractTypePairsRuleSet(
            resourcePath = "routes/forge189to1122/forge189-1122-class-moves.tsv",
            repoLocationPrefix = "backends/forge-1.8.9-to-forge-1.12.2/src/main/resources/",
            setId = "forge189-1122-class-moves-shadow-pilot",
            routeId = "forge-1.8.9-to-forge-1.12.2",
            from = "forge@1.8.9",
            to = "forge@1.12.2",
            packId = "forge189-forge1122",
            srcNamespace = "mcp-srg",
            dstNamespace = "mcp-srg",
            contractMap = mapOf("net.minecraft.util.BlockPos" to ("minecraft.block-position" to emptyList())),
        )
        assertTrue(ruleSet.rules.size >= 300, "Expected full 1.8.9->1.12.2 class-moves extraction, got ${ruleSet.rules.size}")
        val bpRule = ruleSet.rules.single { it.contractId == "minecraft.block-position" }
        assertEquals("net.minecraft.util.math.BlockPos", bpRule.target?.owner)
        assertIs<ReverseProjection.Projected>(bpRule.projectReverse())

        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.8.9"), PlatformCoordinate("forge", "1.12.2")),
            allowExperimental = true,
        )
        val authoritative: Pass = RulePacks.create("forge189-forge1122", ctx, PipelineOptions(offline = true))
            .single { it.name == "Forge 1.8.9 -> 1.12.2 Resource & Metadata Migration" }

        fun buildShadow(sdkAvailable: (SymbolRef) -> Boolean = { true }): UnifiedRulePassAdapter {
            val rulesBySource = ruleSet.rules.flatMap { r -> r.allSources.map { it.owner to r } }.toMap()
            val descRegex = Regex("""L([^;]+);""")

            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge189-at-shadow"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable(target)
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                    val resRoot = projectDir.resolve("src/main/resources")
                    val dirs = listOf(resRoot, resRoot.resolve("META-INF")).filter { Files.isDirectory(it) }
                    val out = mutableListOf<ResolutionCandidate>()
                    for (dir in dirs) {
                        Files.list(dir).use { stream ->
                            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith("_at.cfg") }
                                .sorted()
                                .forEach { file ->
                                    val text = Files.readString(file)
                                    val lineStarts = computeLineStarts(text)
                                    text.lineSequence().forEachIndexed { idx, line ->
                                        val lineNo = idx + 1
                                        val trimmed = line.trim()
                                        if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed
                                        val parts = line.split(Regex("\\s+"), limit = 3)
                                        if (parts.size < 2) return@forEachIndexed
                                        val ownerCol = line.indexOf(parts[1])
                                        if (ownerCol >= 0) {
                                            val off = offsetOf(lineStarts, lineNo, ownerCol + 1)
                                            out += ResolutionCandidate(
                                                location = SourceLocation(file, lineNo, ownerCol + 1, off, off + parts[1].length, "at-owner:$lineNo:$ownerCol"),
                                                beforeText = parts[1],
                                                observedSymbol = SymbolRef(parts[1], namespace = "mcp-srg"),
                                                metadata = mapOf("kind" to "owner"),
                                            )
                                        }
                                        if (parts.size == 3) {
                                            val restIdx = line.indexOf(parts[2])
                                            if (restIdx >= 0) {
                                                for (m in descRegex.findAll(parts[2])) {
                                                    val binary = m.groupValues[1].replace('/', '.')
                                                    val off = offsetOf(lineStarts, lineNo, restIdx + m.range.first + 1)
                                                    out += ResolutionCandidate(
                                                        location = SourceLocation(file, lineNo, restIdx + m.range.first + 1, off, off + m.value.length, "at-desc:$lineNo:${restIdx + m.range.first}"),
                                                        beforeText = m.value,
                                                        observedSymbol = SymbolRef(binary, namespace = "mcp-srg"),
                                                        metadata = mapOf("kind" to "descriptor"),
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
                    val expected = rulesBySource[candidate.observedSymbol.owner] ?: return ResolutionStatus.Unrelated()
                    if (expected.id != rule.id) return ResolutionStatus.Unrelated()
                    return ResolutionStatus.Match(
                        resolvedType = ResolvedType(candidate.observedSymbol.owner, namespace = "mcp-srg"),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                }
            }

            val executor = UnifiedRuleExecutor { projectDir, plan ->
                val moves = ruleSet.rules.flatMap { r -> r.allSources.map { it.owner to r.target!!.owner } }.toMap()
                val changes = mutableListOf<Change>()
                for ((file, _) in plan.edits.groupBy { it.candidate.location.file.normalize() }) {
                    val before = Files.readString(file)
                    val after = before.lineSequence().joinToString("\n") { line ->
                        val trimmed = line.trim()
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) line
                        else {
                            val parts = line.split(Regex("\\s+"), limit = 3)
                            if (parts.size >= 2) {
                                val mapped = moves[parts[1]] ?: parts[1]
                                var out = if (mapped != parts[1]) line.replaceFirst(parts[1], mapped) else line
                                if (parts.size == 3) {
                                    val remappedRest = descRegex.replace(parts[2]) { m ->
                                        val binary = m.groupValues[1].replace('/', '.')
                                        "L" + (moves[binary] ?: binary).replace('.', '/') + ";"
                                    }
                                    if (remappedRest != parts[2]) {
                                        val idx = out.indexOf(parts[2])
                                        if (idx >= 0) out = out.substring(0, idx) + remappedRest + out.substring(idx + parts[2].length)
                                    }
                                }
                                out
                            } else line
                        }
                    }
                    if (after != before) {
                        Files.writeString(file, after, UTF_8)
                        changes += Change(
                            projectDir.relativize(file), 1,
                            "Relocate 1.8.9 class names in Access Transformer",
                            "1.8.9 classes", "1.12.2 classes", Confidence.HIGH, "forge189-1122-at-relocate",
                        )
                    }
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.8.9 -> 1.12.2 AT Moves", 114, ruleSet, resolver, executor)
        }

        val shadow = buildShadow()
        val cases = linkedMapOf(
            "forge189-at-positive" to mapOf(
                "src/main/resources/META-INF/example_at.cfg" to "# keep comment\npublic net.minecraft.util.BlockPos field_12345_a\n",
                "src/main/resources/legacy_top_at.cfg" to
                    "public net.minecraft.client.resources.model.ModelBakery func_177578_a(Lnet/minecraft/client/renderer/block/model/ModelBlock;Lnet/minecraft/client/resources/model/ModelRotation;Z)Lnet/minecraft/client/resources/model/IBakedModel; # bakeModel\n",
            ),
            "forge189-at-unrelated" to mapOf(
                "src/main/resources/META-INF/custom_at.cfg" to "public com.example.custom.MyBlock field_custom\n",
            ),
        )
        for ((name, files) in cases) {
            val (authDir, shadowDir) = seedPair(name, files)
            val report = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(report.equivalent, "Shadow drift in $name: ${report.diffs}")
            val rerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(rerun.equivalent, "Idempotency drift in $name: ${rerun.diffs}")
            assertEquals(0, rerun.shadowResult.changeCount)
        }

        // Negative control: missing target SDK refuses closed with zero disk mutations.
        val (_, missingDir) = seedPair(
            "forge189-at-missing-sdk",
            mapOf("src/main/resources/META-INF/example_at.cfg" to "public net.minecraft.util.BlockPos field_1\n"),
        )
        val missingRes = buildShadow(sdkAvailable = { false }).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.single().reason.contains("[MISSING_TARGET_SDK]"))
        assertTrue("net.minecraft.util.BlockPos" in missingDir.resolve("src/main/resources/META-INF/example_at.cfg").readText())
    }

    // =========================================================================
    // Pilot 2: forge-1.16.5-to-forge-1.18.2 (Modern Forge MCP -> Mojang forward)
    // =========================================================================

    @Test
    fun `forge-1_16_5-to-1_18_2 shadow pilot extracts class-renames and matches ResourcePass with zero drift`() {
        // 1. Declarative extraction of untouched 4,570-row class-renames.tsv into strict JSON v2.
        val classRuleSet = extractTypePairsRuleSet(
            resourcePath = "routes/forge1165to1182/class-renames.tsv",
            repoLocationPrefix = "backends/forge-1.16.5-to-forge-1.18.2/src/main/resources/",
            setId = "forge1165-1182-class-renames-shadow-pilot",
            routeId = "forge-1.16.5-to-forge-1.18.2",
            from = "forge@1.16.5",
            to = "forge@1.18.2",
            packId = "forge1165-forge1182",
            srcNamespace = "mcp-srg",
            dstNamespace = "mojang-mapped",
            contractMap = mapOf(
                "net.minecraft.nbt.CompoundNBT" to ("minecraft.compound-tag" to listOf(GuardType.SOURCE_NAMESPACE))
            ),
        )
        assertTrue(classRuleSet.rules.size >= 4000, "Expected full 1.16.5->1.18.2 class-renames extraction, got ${classRuleSet.rules.size}")
        val compoundRule = classRuleSet.rules.single { it.contractId == "minecraft.compound-tag" }
        assertEquals("net.minecraft.nbt.CompoundTag", compoundRule.target?.owner)
        assertIs<ReverseProjection.Projected>(compoundRule.projectReverse())

        // 2. Declarative RESOURCE_FORMAT UnifiedRuleSet shadowed against untouched Forge1165To1182ResourcePass.
        val resourceRuleSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                UnifiedRuleSet(
                    id = "forge1165-1182-resource-shadow-pilot",
                    routeId = "forge-1.16.5-to-forge-1.18.2",
                    from = "forge@1.16.5",
                    to = "forge@1.18.2",
                    packId = "forge1165-forge1182",
                    rules = listOf(
                        UnifiedRule(
                            id = "forge1165-1182.pack-mcmeta",
                            kind = RuleKind.RESOURCE_FORMAT,
                            reversibility = Reversibility.PAIRED,
                            source = SymbolRef("pack.mcmeta", namespace = "forge-resource"),
                            target = SymbolRef("pack.mcmeta#format-8-9", namespace = "forge-resource"),
                            rewriteTemplate = "pack_format=8,forge:data_pack_format=9",
                            guards = listOf(GuardType.TARGET_SDK),
                            refusalPolicies = mapOf(
                                RefusalCode.MISSING_TARGET_SDK to "Target Forge 1.18.2 pack format contract unavailable",
                            ),
                            evidence = listOf(
                                EvidenceRef("source-file", "backends/forge-1.16.5-to-forge-1.18.2/src/main/kotlin/com/modporter/rules/forge1165to1182/Forge1165To1182ResourcePass.kt")
                            ),
                            description = "Update pack.mcmeta to resource pack_format 8 and data pack format 9",
                        ),
                        UnifiedRule(
                            id = "forge1165-1182.patchouli-book-json",
                            kind = RuleKind.RESOURCE_FORMAT,
                            reversibility = Reversibility.ONE_WAY,
                            source = SymbolRef("data/*/patchouli_books/*/*.json", namespace = "forge-data"),
                            target = SymbolRef("data/*/patchouli_books/*/*.json#namespaced", namespace = "forge-data"),
                            rewriteTemplate = "qualify-namespace",
                            guards = listOf(GuardType.TARGET_SDK),
                            refusalPolicies = mapOf(
                                RefusalCode.MISSING_TARGET_SDK to "Target Patchouli 1.18.2 ResourceLocation contract unavailable",
                            ),
                            reverseRefusalReason = "Cannot distinguish originally bare vs explicitly namespaced Patchouli links on inversion",
                            evidence = listOf(
                                EvidenceRef("source-file", "backends/forge-1.16.5-to-forge-1.18.2/src/main/kotlin/com/modporter/rules/forge1165to1182/Forge1165To1182ResourcePass.kt")
                            ),
                            description = "Qualify Patchouli book category/parent ResourceLocation with book namespace for 1.18.2",
                        ),
                    ),
                )
            )
        )

        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
            allowExperimental = true,
        )
        val sdkPair1165 = createSyntheticSdkPair(
            root = tempDir,
            routeId = "forge-1.16.5-to-forge-1.18.2",
            from = PlatformCoordinate("forge", "1.16.5"),
            to = PlatformCoordinate("forge", "1.18.2"),
            sourceStubs = mapOf("net.minecraft.nbt.CompoundNBT" to "package net.minecraft.nbt; public class CompoundNBT {}"),
            targetStubs = mapOf("net.minecraft.nbt.CompoundTag" to "package net.minecraft.nbt; public class CompoundTag {}"),
        )
        val authoritative: Pass = RulePacks.create("forge1165-forge1182", ctx, PipelineOptions(offline = true, sdkPair = sdkPair1165))
            .single { it.name == "Forge 1.16.5 -> 1.18.2 Resource & Data JSON Migration" }

        fun rewritePackMcmeta(source: String): String {
            val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull() ?: return source
            val pack = parsed["pack"] as? JsonObject ?: return source
            val newPack = LinkedHashMap<String, JsonElement>(pack)
            var changed = false
            val pf = (pack["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (pf == null || pf < 8) { newPack["pack_format"] = JsonPrimitive(8); changed = true }
            val rf = (pack["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (rf != null && rf < 8) { newPack["forge:resource_pack_format"] = JsonPrimitive(8); changed = true }
            val df = (pack["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (df == null || df < 9) { newPack["forge:data_pack_format"] = JsonPrimitive(9); changed = true }
            if (!changed) return source
            return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(parsed + ("pack" to JsonObject(newPack)))) + "\n"
        }

        fun rewritePatchouli(source: String, relDataPath: String): String {
            val normalized = relDataPath.replace('\\', '/').trimStart('/')
            if ("/patchouli_books/" !in "/$normalized") return source
            val namespace = normalized.substringBefore('/')
            val targetKey = when {
                "/entries/" in "/$normalized" -> "category"
                "/categories/" in "/$normalized" -> "parent"
                else -> return source
            }
            val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull() ?: return source
            val value = (parsed[targetKey] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return source
            if (value.isBlank() || ':' in value) return source
            val updatedMap = LinkedHashMap<String, JsonElement>(parsed)
            updatedMap[targetKey] = JsonPrimitive("$namespace:$value")
            return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updatedMap)) + "\n"
        }

        fun buildShadow(sdkAvailable: Boolean = true): UnifiedRulePassAdapter {
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1165-resource-shadow"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                    val resRoot = projectDir.resolve("src/main/resources")
                    val out = mutableListOf<ResolutionCandidate>()
                    val mcmeta = resRoot.resolve("pack.mcmeta")
                    if (Files.isRegularFile(mcmeta)) {
                        val before = Files.readString(mcmeta, UTF_8)
                        val after = rewritePackMcmeta(before)
                        if (after != before) {
                            out += ResolutionCandidate(
                                SourceLocation(mcmeta, 1, 1, 0, before.length, "pack-mcmeta"),
                                beforeText = "6",
                                observedSymbol = SymbolRef("pack.mcmeta", namespace = "forge-resource"),
                                metadata = mapOf("after" to after, "changeAfter" to "8 / 9"),
                            )
                        }
                    }
                    val dataDir = resRoot.resolve("data")
                    if (Files.isDirectory(dataDir)) {
                        Files.walk(dataDir).use { stream ->
                            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                                .sorted()
                                .forEach { file ->
                                    val rel = dataDir.relativize(file).toString().replace('\\', '/')
                                    val before = Files.readString(file, UTF_8)
                                    val after = rewritePatchouli(before, rel)
                                    if (after != before) {
                                        out += ResolutionCandidate(
                                            SourceLocation(file, 1, 1, 0, before.length, "patchouli:$rel"),
                                            beforeText = "unqualified",
                                            observedSymbol = SymbolRef("data/*/patchouli_books/*/*.json", namespace = "forge-data"),
                                            metadata = mapOf("after" to after, "changeAfter" to "namespaced"),
                                        )
                                    }
                                }
                        }
                    }
                    return out
                }

                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                    if (candidate.observedSymbol.owner == rule.source.owner) {
                        ResolutionStatus.Match(satisfiedGuards = rule.guards.toSet())
                    } else {
                        ResolutionStatus.Unrelated()
                    }
            }

            val executor = UnifiedRuleExecutor { projectDir, plan ->
                val changes = plan.edits.map { edit ->
                    val file = edit.candidate.location.file
                    Files.writeString(file, edit.candidate.metadata.getValue("after"), UTF_8)
                    Change(
                        projectDir.relativize(file), 1, edit.description,
                        edit.candidate.beforeText, edit.candidate.metadata.getValue("changeAfter"),
                        edit.rule.confidence, edit.rule.id,
                    )
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.16.5 -> 1.18.2 Resources", 20, resourceRuleSet, resolver, executor)
        }

        val shadow = buildShadow()
        val cases = linkedMapOf(
            "forge1165-res-positive" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Sample", "pack_format": 6}}""",
                "src/main/resources/data/demo/patchouli_books/guide/en_us/entries/first.json" to
                    """{"name":"First","category":"basics","icon":"minecraft:book"}""",
                "src/main/resources/data/demo/patchouli_books/guide/en_us/categories/sub.json" to
                    """{"name":"Sub","parent":"basics"}""",
            ),
            "forge1165-res-unrelated-already-valid" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Current", "pack_format": 8, "forge:data_pack_format": 9}}""",
                "src/main/resources/data/demo/patchouli_books/guide/en_us/entries/ok.json" to
                    """{"name":"Ok","category":"demo:basics"}""",
            ),
        )
        for ((name, files) in cases) {
            val (authDir, shadowDir) = seedPair(name, files)
            val report = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(report.equivalent, "Shadow drift in $name: ${report.diffs}")
            val rerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(rerun.equivalent, "Idempotency drift in $name: ${rerun.diffs}")
            assertEquals(0, rerun.shadowResult.changeCount)
        }

        // Negative control: missing target SDK contract refuses cleanly without touching pack.mcmeta.
        val (_, missingDir) = seedPair(
            "forge1165-res-missing-sdk",
            mapOf("src/main/resources/pack.mcmeta" to """{"pack": {"description": "Sample", "pack_format": 6}}"""),
        )
        val missingRes = buildShadow(sdkAvailable = false).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.single().reason.contains("[MISSING_TARGET_SDK]"))
        assertTrue("\"pack_format\": 6" in missingDir.resolve("src/main/resources/pack.mcmeta").readText())
    }

    // =========================================================================
    // Pilot 3: forge-1.20.1-to-forge-1.19.2 (Modern Forge backport)
    // =========================================================================

    @Test
    fun `forge-1_20_1-to-1_19_2 backport shadow pilot matches untouched TypedApiPass with zero drift`() {
        val ruleSet = extractTypePairsRuleSet(
            resourcePath = "routes/forge1201to1192/class-renames.tsv",
            repoLocationPrefix = "backends/forge-1.20.1-to-forge-1.19.2/src/main/resources/",
            setId = "forge1201-1192-backport-shadow-pilot",
            routeId = "forge-1.20.1-to-forge-1.19.2",
            from = "forge@1.20.1",
            to = "forge@1.19.2",
            packId = "forge1201-forge1192",
            srcNamespace = "mojang-mapped",
            dstNamespace = "mojang-mapped",
            contractMap = mapOf(
                "net.minecraft.world.level.material.MapColor" to ("minecraft.map-color" to emptyList()),
                "net.minecraft.client.gui.components.Renderable" to ("minecraft.gui-renderable" to emptyList()),
                "net.minecraftforge.common.extensions.IForgeTransformation" to ("forge.transformation-extension" to listOf(GuardType.LOADER_API)),
            ),
        )
        assertEquals(12, ruleSet.rules.size)
        assertEquals(3, ruleSet.rules.count { it.contractId != null })
        assertTrue(ruleSet.projectReverse().all { it is ReverseProjection.Projected })

        val fullSdkPair = createSyntheticSdkPair(
            root = tempDir,
            routeId = "forge-1.20.1-to-forge-1.19.2",
            from = PlatformCoordinate("forge", "1.20.1"),
            to = PlatformCoordinate("forge", "1.19.2"),
            sourceStubs = mapOf(
                "net.minecraft.world.level.material.MapColor" to
                    "package net.minecraft.world.level.material; public class MapColor { public static final MapColor STONE = new MapColor(); }",
                "net.minecraft.client.gui.components.Renderable" to
                    "package net.minecraft.client.gui.components; public interface Renderable {}",
                "net.minecraftforge.common.extensions.IForgeTransformation" to
                    "package net.minecraftforge.common.extensions; public interface IForgeTransformation {}",
            ),
            targetStubs = mapOf(
                "net.minecraft.world.level.material.MaterialColor" to
                    "package net.minecraft.world.level.material; public class MaterialColor { public static final MaterialColor STONE = new MaterialColor(); }",
                "net.minecraft.client.gui.components.Widget" to
                    "package net.minecraft.client.gui.components; public interface Widget {}",
                "net.minecraftforge.client.extensions.IForgeTransformation" to
                    "package net.minecraftforge.client.extensions; public interface IForgeTransformation {}",
            ),
        )

        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.20.1"), PlatformCoordinate("forge", "1.19.2")),
            allowExperimental = true,
        )
        val authoritative: Pass = RulePacks.create(
            "forge1201-forge1192", ctx, PipelineOptions(offline = true, sdkPair = fullSdkPair)
        ).single { it.name == "Forge 1.20.1 -> 1.19.2 typed SDK-verified API migration" }

        fun buildBackportShadow(targetAvailable: (SymbolRef) -> Boolean = { true }): UnifiedRulePassAdapter {
            val parser = JavaParser(
                ParserConfiguration().setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)
            )
            val rulesBySource = ruleSet.rules.associateBy { it.source.owner }

            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1201-backport-shadow-jp326"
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
                                val declaredTypeNames = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                                val activeSimpleToFqn = linkedMapOf<String, String>()

                                cu.imports.filter { !it.isStatic && !it.isAsterisk }.forEachIndexed { idx, imp ->
                                    val fqn = imp.nameAsString
                                    if (fqn !in rulesBySource) return@forEachIndexed
                                    val simple = fqn.substringAfterLast('.')
                                    val range = imp.range.orElseThrow()
                                    val off = offsetOf(lineStarts, range.begin.line, range.begin.column)
                                    val end = offsetOf(lineStarts, range.end.line, range.end.column) + 1
                                    val shadowed = simple in declaredTypeNames
                                    if (!shadowed) activeSimpleToFqn[simple] = fqn
                                    out += ResolutionCandidate(
                                        SourceLocation(file, range.begin.line, range.begin.column, off, end.coerceAtLeast(off), "imp:$idx"),
                                        beforeText = fqn,
                                        observedSymbol = SymbolRef(fqn, namespace = "mojang-mapped"),
                                        metadata = mapOf("kind" to "import", "shadowed" to shadowed.toString()),
                                    )
                                }

                                cu.findAll(ClassOrInterfaceType::class.java).forEachIndexed { idx, t ->
                                    if (t.scope.isPresent) return@forEachIndexed
                                    val fqn = activeSimpleToFqn[t.nameAsString] ?: return@forEachIndexed
                                    val targetSimple = rulesBySource.getValue(fqn).target!!.owner.substringAfterLast('.')
                                    if (targetSimple == t.nameAsString) return@forEachIndexed
                                    val range = t.range.orElseThrow()
                                    val off = offsetOf(lineStarts, range.begin.line, range.begin.column)
                                    val end = offsetOf(lineStarts, range.end.line, range.end.column) + 1
                                    out += ResolutionCandidate(
                                        SourceLocation(file, range.begin.line, range.begin.column, off, end.coerceAtLeast(off), "type:$idx"),
                                        beforeText = t.nameAsString,
                                        observedSymbol = SymbolRef(fqn, namespace = "mojang-mapped"),
                                        metadata = mapOf("kind" to "type", "shadowed" to "false"),
                                    )
                                }

                                cu.findAll(NameExpr::class.java).forEachIndexed { idx, ne ->
                                    val fqn = activeSimpleToFqn[ne.nameAsString] ?: return@forEachIndexed
                                    val targetSimple = rulesBySource.getValue(fqn).target!!.owner.substringAfterLast('.')
                                    if (targetSimple == ne.nameAsString) return@forEachIndexed
                                    val range = ne.range.orElseThrow()
                                    val off = offsetOf(lineStarts, range.begin.line, range.begin.column)
                                    val end = offsetOf(lineStarts, range.end.line, range.end.column) + 1
                                    out += ResolutionCandidate(
                                        SourceLocation(file, range.begin.line, range.begin.column, off, end.coerceAtLeast(off), "name:$idx"),
                                        beforeText = ne.nameAsString,
                                        observedSymbol = SymbolRef(fqn, namespace = "mojang-mapped"),
                                        metadata = mapOf("kind" to "name", "shadowed" to "false"),
                                    )
                                }
                            }
                    }
                    return out
                }

                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                    if (candidate.observedSymbol.owner != rule.source.owner) return ResolutionStatus.Unrelated()
                    val shadowed = candidate.metadata["shadowed"] == "true"
                    if (shadowed) {
                        return ResolutionStatus.Reject(
                            RefusalCode.SHADOWED_OWNER,
                            "Source type ${rule.source.owner.substringAfterLast('.')} is shadowed by a top-level project declaration",
                        )
                    }
                    return ResolutionStatus.Match(
                        resolvedType = ResolvedType(rule.source.owner, namespace = "mojang-mapped", isShadowed = false),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                }
            }

            val executor = UnifiedRuleExecutor { projectDir, plan ->
                val changes = mutableListOf<Change>()
                for ((file, fileEdits) in plan.edits.groupBy { it.candidate.location.file.normalize() }) {
                    val cu = parser.parse(Files.readString(file, UTF_8)).result.orElseThrow()
                    val impEdits = fileEdits.filter { it.candidate.metadata["kind"] == "import" }
                        .associateBy { it.candidate.location.line to it.candidate.location.column }
                    val typeEdits = fileEdits.filter { it.candidate.metadata["kind"] == "type" }
                        .associateBy { it.candidate.location.line to it.candidate.location.column }
                    val nameEdits = fileEdits.filter { it.candidate.metadata["kind"] == "name" }
                        .associateBy { it.candidate.location.line to it.candidate.location.column }

                    for (imp in cu.imports.toList()) {
                        val pos = imp.range.orElseThrow().begin.let { it.line to it.column }
                        val edit = impEdits[pos] ?: continue
                        val dst = edit.rule.target!!.owner
                        imp.setName(dst)
                        changes += Change(projectDir.relativize(file), edit.candidate.location.line, edit.description,
                            edit.candidate.beforeText, dst, edit.rule.confidence, edit.rule.id)
                    }
                    for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                        val pos = t.range.orElseThrow().begin.let { it.line to it.column }
                        val edit = typeEdits[pos] ?: continue
                        val dstSimple = edit.rule.target!!.owner.substringAfterLast('.')
                        t.setName(dstSimple)
                        changes += Change(projectDir.relativize(file), edit.candidate.location.line, edit.description,
                            edit.candidate.beforeText, dstSimple, edit.rule.confidence, edit.rule.id)
                    }
                    for (ne in cu.findAll(NameExpr::class.java).toList()) {
                        val pos = ne.range.orElseThrow().begin.let { it.line to it.column }
                        val edit = nameEdits[pos] ?: continue
                        val dstSimple = edit.rule.target!!.owner.substringAfterLast('.')
                        ne.setName(dstSimple)
                        changes += Change(projectDir.relativize(file), edit.candidate.location.line, edit.description,
                            edit.candidate.beforeText, dstSimple, edit.rule.confidence, edit.rule.id)
                    }
                    Files.writeString(file, cu.toString(), UTF_8)
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.20.1 -> 1.19.2 Backport", 30, ruleSet, resolver, executor)
        }

        val shadow = buildBackportShadow()
        val cases = linkedMapOf(
            "forge1201-backport-positive" to mapOf(
                "src/main/java/test/Sample.java" to """
                    package test;
                    import net.minecraft.world.level.material.MapColor;
                    import net.minecraft.client.gui.components.Renderable;
                    import net.minecraftforge.common.extensions.IForgeTransformation;
                    public class Sample implements Renderable, IForgeTransformation {
                        MapColor color = MapColor.STONE;
                    }
                """.trimIndent() + "\n"
            ),
            "forge1201-backport-unrelated" to mapOf(
                "src/main/java/test/Other.java" to """
                    package test;
                    import com.example.custom.MapColor;
                    public class Other {
                        MapColor c = MapColor.RED;
                    }
                """.trimIndent() + "\n"
            ),
            "forge1201-backport-shadowed-refuse" to mapOf(
                "src/main/java/test/MapColor.java" to """
                    package test;
                    import net.minecraft.world.level.material.MapColor;
                    public class MapColor {
                        public static MapColor STONE = new MapColor();
                    }
                """.trimIndent() + "\n"
            ),
        )
        for ((name, files) in cases) {
            val (authDir, shadowDir) = seedPair(name, files)
            val report = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(report.equivalent, "Shadow drift in $name: ${report.diffs}")
            if (report.authoritativeResult.errorCount == 0) {
                val rerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
                assertTrue(rerun.equivalent, "Idempotency drift in $name: ${rerun.diffs}")
                assertEquals(0, rerun.shadowResult.changeCount)
            } else {
                assertTrue(report.shadowResult.refusals.any { "[SHADOWED_OWNER]" in it.reason })
            }
        }

        // Negative control: missing target SDK symbol refuses cleanly.
        val (_, missingDir) = seedPair(
            "forge1201-backport-missing-sdk",
            mapOf("src/main/java/test/Sample.java" to "package test;\nimport net.minecraft.world.level.material.MapColor;\npublic class Sample { MapColor c = MapColor.STONE; }\n"),
        )
        val missingRes = buildBackportShadow(targetAvailable = { false }).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })
    }

    // =========================================================================
    // Pilot 4: fabric-1.20.1-to-fabric-1.21.1 (Fabric Yarn)
    // =========================================================================

    @Test
    fun `fabric-1_20_1-to-1_21_1 Yarn shadow pilot matches untouched Fabric1201TypedApiPass with zero drift`() {
        val ruleSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                UnifiedRuleSet(
                    id = "fabric1201-1211-yarn-shadow-pilot",
                    routeId = "fabric-1.20.1-to-fabric-1.21.1",
                    from = "fabric@1.20.1",
                    to = "fabric@1.21.1",
                    packId = "fabric1201-fabric1211",
                    rules = listOf(
                        UnifiedRule(
                            id = "fabric.h1.tooltip-context",
                            kind = RuleKind.TYPE_RENAME,
                            reversibility = Reversibility.GUARDED,
                            source = SymbolRef("net.minecraft.client.item.TooltipContext", namespace = "yarn"),
                            target = SymbolRef("net.minecraft.item.tooltip.TooltipType", namespace = "yarn"),
                            guards = listOf(GuardType.RESOLVED_OWNER, GuardType.TARGET_SDK, GuardType.TYPE_REFERENCE_ONLY, GuardType.SOURCE_NAMESPACE),
                            refusalPolicies = mapOf(
                                RefusalCode.SHADOWED_OWNER to "Local class shadows Yarn TooltipContext",
                                RefusalCode.MISSING_TARGET_SDK to "Target Fabric 1.21.1 Yarn SDK missing TooltipType",
                                RefusalCode.AMBIGUOUS_TARGET to "Ambiguous TooltipType target",
                            ),
                            evidence = listOf(EvidenceRef("source-file", "backends/fabric-1.20.1-to-fabric-1.21.1/src/main/kotlin/com/modporter/rules/fabric1201to1211/Fabric1201TypedApiPass.kt")),
                            description = "Migrate net.minecraft.client.item.TooltipContext reference to net.minecraft.item.tooltip.TooltipType",
                        ),
                        UnifiedRule(
                            id = "fabric.h1.tooltip-data",
                            kind = RuleKind.TYPE_RENAME,
                            reversibility = Reversibility.GUARDED,
                            source = SymbolRef("net.minecraft.client.item.TooltipData", namespace = "yarn"),
                            target = SymbolRef("net.minecraft.item.tooltip.TooltipData", namespace = "yarn"),
                            guards = listOf(GuardType.RESOLVED_OWNER, GuardType.TARGET_SDK, GuardType.TYPE_REFERENCE_ONLY, GuardType.SOURCE_NAMESPACE),
                            refusalPolicies = mapOf(
                                RefusalCode.SHADOWED_OWNER to "Local class shadows Yarn TooltipData",
                                RefusalCode.MISSING_TARGET_SDK to "Target Fabric 1.21.1 Yarn SDK missing TooltipData",
                                RefusalCode.AMBIGUOUS_TARGET to "Ambiguous TooltipData target",
                            ),
                            evidence = listOf(EvidenceRef("source-file", "backends/fabric-1.20.1-to-fabric-1.21.1/src/main/kotlin/com/modporter/rules/fabric1201to1211/Fabric1201TypedApiPass.kt")),
                            description = "Migrate net.minecraft.client.item.TooltipData reference to net.minecraft.item.tooltip.TooltipData",
                        ),
                        UnifiedRule(
                            id = "fabric.h1.food-component.type",
                            kind = RuleKind.TYPE_RENAME,
                            reversibility = Reversibility.GUARDED,
                            source = SymbolRef("net.minecraft.item.FoodComponent", namespace = "yarn"),
                            target = SymbolRef("net.minecraft.component.type.FoodComponent", namespace = "yarn"),
                            guards = listOf(GuardType.RESOLVED_OWNER, GuardType.TARGET_SDK, GuardType.TYPE_REFERENCE_ONLY, GuardType.SOURCE_NAMESPACE),
                            refusalPolicies = mapOf(
                                RefusalCode.SHADOWED_OWNER to "Local class shadows Yarn FoodComponent",
                                RefusalCode.MISSING_TARGET_SDK to "Target Fabric 1.21.1 Yarn SDK missing component.type.FoodComponent",
                                RefusalCode.AMBIGUOUS_TARGET to "Ambiguous FoodComponent target",
                            ),
                            evidence = listOf(EvidenceRef("source-file", "backends/fabric-1.20.1-to-fabric-1.21.1/src/main/kotlin/com/modporter/rules/fabric1201to1211/Fabric1201TypedApiPass.kt")),
                            description = "Migrate net.minecraft.item.FoodComponent reference to net.minecraft.component.type.FoodComponent",
                        ),
                        UnifiedRule(
                            id = "fabric.h1.food-component.always-edible",
                            kind = RuleKind.MEMBER_RENAME,
                            reversibility = Reversibility.GUARDED,
                            source = SymbolRef("net.minecraft.item.FoodComponent", member = "isAlwaysEdible", namespace = "yarn"),
                            target = SymbolRef("net.minecraft.component.type.FoodComponent", member = "canAlwaysEat", namespace = "yarn"),
                            guards = listOf(GuardType.RESOLVED_OWNER, GuardType.TARGET_SDK, GuardType.SOURCE_NAMESPACE),
                            refusalPolicies = mapOf(
                                RefusalCode.SHADOWED_OWNER to "Receiver is not proven Yarn FoodComponent",
                                RefusalCode.MISSING_TARGET_SDK to "Target FoodComponent.canAlwaysEat missing",
                                RefusalCode.AMBIGUOUS_TARGET to "Ambiguous FoodComponent member target",
                            ),
                            evidence = listOf(EvidenceRef("source-file", "backends/fabric-1.20.1-to-fabric-1.21.1/src/main/kotlin/com/modporter/rules/fabric1201to1211/Fabric1201TypedApiPass.kt")),
                            description = "Replace FoodComponent.isAlwaysEdible() with canAlwaysEat()",
                        ),
                        UnifiedRule(
                            id = "fabric.h1.food-component.hunger",
                            kind = RuleKind.MEMBER_RENAME,
                            reversibility = Reversibility.GUARDED,
                            source = SymbolRef("net.minecraft.item.FoodComponent", member = "getHunger", namespace = "yarn"),
                            target = SymbolRef("net.minecraft.component.type.FoodComponent", member = "nutrition", namespace = "yarn"),
                            guards = listOf(GuardType.RESOLVED_OWNER, GuardType.TARGET_SDK, GuardType.SOURCE_NAMESPACE),
                            refusalPolicies = mapOf(
                                RefusalCode.SHADOWED_OWNER to "Receiver is not proven Yarn FoodComponent",
                                RefusalCode.MISSING_TARGET_SDK to "Target FoodComponent.nutrition missing",
                                RefusalCode.AMBIGUOUS_TARGET to "Ambiguous FoodComponent member target",
                            ),
                            evidence = listOf(EvidenceRef("source-file", "backends/fabric-1.20.1-to-fabric-1.21.1/src/main/kotlin/com/modporter/rules/fabric1201to1211/Fabric1201TypedApiPass.kt")),
                            description = "Replace FoodComponent.getHunger() with nutrition()",
                        ),
                        UnifiedRule(
                            id = "fabric.h1.food-component.saturation",
                            kind = RuleKind.CALL_REWRITE,
                            reversibility = Reversibility.ONE_WAY,
                            source = SymbolRef("net.minecraft.item.FoodComponent", member = "getSaturationModifier", namespace = "yarn"),
                            target = SymbolRef("net.minecraft.component.type.FoodComponent", member = "saturation", namespace = "yarn"),
                            rewriteTemplate = "(\$r.nutrition() == 0 ? 0f : \$r.saturation() / (\$r.nutrition() * 2.0f))",
                            guards = listOf(GuardType.RESOLVED_OWNER, GuardType.TARGET_SDK, GuardType.PRESERVE_EVALUATION, GuardType.SOURCE_NAMESPACE),
                            refusalPolicies = mapOf(
                                RefusalCode.SHADOWED_OWNER to "Receiver is not proven Yarn FoodComponent",
                                RefusalCode.MISSING_TARGET_SDK to "Target FoodComponent.saturation missing",
                                RefusalCode.EVALUATION_ORDER_UNSAFE to "Cannot safely duplicate non-trivial receiver expression when converting getSaturationModifier()",
                            ),
                            reverseRefusalReason = "Floating-point inverse expression is non-canonical on inversion",
                            evidence = listOf(EvidenceRef("source-file", "backends/fabric-1.20.1-to-fabric-1.21.1/src/main/kotlin/com/modporter/rules/fabric1201to1211/Fabric1201TypedApiPass.kt")),
                            description = "Convert FoodComponent.getSaturationModifier() to exact inverse of 1.21.1 saturation() amount",
                        ),
                        UnifiedRule(
                            id = "fabric.h1.text-empty",
                            kind = RuleKind.MEMBER_RENAME,
                            reversibility = Reversibility.GUARDED,
                            source = SymbolRef("net.minecraft.text.TextContent", member = "EMPTY", namespace = "yarn"),
                            target = SymbolRef("net.minecraft.text.PlainTextContent", member = "EMPTY", namespace = "yarn"),
                            guards = listOf(GuardType.RESOLVED_OWNER, GuardType.TARGET_SDK, GuardType.SOURCE_NAMESPACE),
                            refusalPolicies = mapOf(
                                RefusalCode.SHADOWED_OWNER to "TextContent is shadowed",
                                RefusalCode.MISSING_TARGET_SDK to "Target PlainTextContent.EMPTY missing",
                                RefusalCode.AMBIGUOUS_TARGET to "Ambiguous PlainTextContent.EMPTY target",
                            ),
                            evidence = listOf(EvidenceRef("source-file", "backends/fabric-1.20.1-to-fabric-1.21.1/src/main/kotlin/com/modporter/rules/fabric1201to1211/Fabric1201TypedApiPass.kt")),
                            description = "Replace TextContent.EMPTY with PlainTextContent.EMPTY",
                        ),
                        UnifiedRule(
                            id = "fabric.h1.identifier",
                            kind = RuleKind.CALL_REWRITE,
                            reversibility = Reversibility.PAIRED,
                            source = SymbolRef("net.minecraft.util.Identifier", member = "<init>", namespace = "yarn"),
                            target = SymbolRef("net.minecraft.util.Identifier", member = "of", namespace = "yarn"),
                            rewriteTemplate = "Identifier.of/ofVanilla",
                            guards = listOf(GuardType.RESOLVED_OWNER, GuardType.TARGET_SDK, GuardType.PRESERVE_EVALUATION, GuardType.SOURCE_NAMESPACE),
                            refusalPolicies = mapOf(
                                RefusalCode.SHADOWED_OWNER to "Identifier is shadowed",
                                RefusalCode.MISSING_TARGET_SDK to "Target Identifier.of/ofVanilla missing",
                                RefusalCode.EVALUATION_ORDER_UNSAFE to "Cannot preserve Identifier constructor evaluation",
                            ),
                            evidence = listOf(EvidenceRef("source-file", "backends/fabric-1.20.1-to-fabric-1.21.1/src/main/kotlin/com/modporter/rules/fabric1201to1211/Fabric1201TypedApiPass.kt")),
                            description = "Replace Identifier constructor with Identifier.of/ofVanilla",
                        ),
                    ),
                )
            )
        )
        assertEquals(8, ruleSet.rules.size)
        // Verify reversibility projections: 6 GUARDED -> Projected, 1 ONE_WAY -> Refused, 1 PAIRED -> PairedRequired
        val projections = ruleSet.projectReverse()
        assertEquals(6, projections.count { it is ReverseProjection.Projected })
        assertEquals(1, projections.count { it is ReverseProjection.Refused })
        assertEquals(1, projections.count { it is ReverseProjection.PairedRequired })

        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("fabric", "1.20.1"), PlatformCoordinate("fabric", "1.21.1")),
            allowExperimental = true,
        )
        val livePasses = RulePacks.create("fabric1201-fabric1211", ctx, PipelineOptions(offline = true))
        val typedPass = livePasses.single { it.name == "Fabric 1.20.1 -> 1.21.1 Typed Java API" }
        val publishPass = livePasses.single { it.name == "Fabric 1.20.1 -> 1.21.1 Resources & Validation" }
        val authoritative: Pass = object : Pass by typedPass {
            override fun apply(projectDir: Path): com.modporter.core.pipeline.PassResult {
                val res = typedPass.apply(projectDir)
                val pub = publishPass.apply(projectDir)
                return if (pub.errorCount == 0) res else res.copy(errors = res.errors + pub.errors, refusals = res.refusals + pub.refusals)
            }
        }

        fun fabricScaffold(javaRel: String, javaSource: String): Map<String, String> = mapOf(
            "gradle.properties" to "minecraft_version=1.20.1\nyarn_mappings=1.20.1+build.10\nloader_version=0.16.10\nfabric_version=0.92.6+1.20.1\n",
            "build.gradle" to """
                plugins { id 'fabric-loom' version '1.8-SNAPSHOT' }
                dependencies {
                    minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                    mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                    modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                }
            """.trimIndent() + "\n",
            "src/main/resources/fabric.mod.json" to """{"schemaVersion":1,"id":"synthdemo","version":"1.0.0"}""" + "\n",
            "src/main/java/$javaRel" to javaSource,
        )

        fun buildFabricShadow(sdkAvailable: Boolean = true): UnifiedRulePassAdapter {
            val parser = JavaParser(
                ParserConfiguration().setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val typeRenameRules = ruleSet.rules.filter { it.kind == RuleKind.TYPE_RENAME }.associateBy { it.source.owner }

            val resolver = object : SymbolResolverAdapter {
                override val backendId = "fabric1201-yarn-shadow-jp326"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable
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
                                val imports = cu.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toSet()
                                val declaredNames = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                                fun importedFqn(simple: String): String? {
                                    if (simple in declaredNames) return null
                                    return imports.firstOrNull { it.substringAfterLast('.') == simple }
                                }
                                fun varTypeFqn(name: String): String? {
                                    val param = cu.findAll(Parameter::class.java).firstOrNull { it.nameAsString == name }
                                    if (param != null) return importedFqn(param.typeAsString)
                                    val v = cu.findAll(VariableDeclarator::class.java).firstOrNull { it.nameAsString == name }
                                    if (v != null) return importedFqn(v.typeAsString)
                                    return null
                                }

                                // 1. new Identifier(...)
                                cu.findAll(ObjectCreationExpr::class.java).forEachIndexed { idx, oce ->
                                    val resolved = if (oce.type.scope.isPresent) oce.type.toString() else importedFqn(oce.type.nameAsString)
                                    if (resolved != "net.minecraft.util.Identifier" || oce.arguments.size !in 1..2) return@forEachIndexed
                                    val r = oce.range.orElseThrow()
                                    val off = offsetOf(lineStarts, r.begin.line, r.begin.column)
                                    val end = offsetOf(lineStarts, r.end.line, r.end.column) + 1
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, off, end.coerceAtLeast(off), "id-ctor:$idx"),
                                        beforeText = oce.toString(),
                                        observedSymbol = SymbolRef("net.minecraft.util.Identifier", member = "<init>", namespace = "yarn"),
                                        metadata = mapOf("kind" to "id-ctor"),
                                    )
                                }

                                // 2. TextContent.EMPTY
                                cu.findAll(FieldAccessExpr::class.java).forEachIndexed { idx, fa ->
                                    if (fa.nameAsString != "EMPTY") return@forEachIndexed
                                    val scopeName = (fa.scope as? NameExpr)?.nameAsString ?: return@forEachIndexed
                                    if (importedFqn(scopeName) != "net.minecraft.text.TextContent") return@forEachIndexed
                                    val r = fa.range.orElseThrow()
                                    val off = offsetOf(lineStarts, r.begin.line, r.begin.column)
                                    val end = offsetOf(lineStarts, r.end.line, r.end.column) + 1
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, off, end.coerceAtLeast(off), "text-empty:$idx"),
                                        beforeText = fa.toString(),
                                        observedSymbol = SymbolRef("net.minecraft.text.TextContent", member = "EMPTY", namespace = "yarn"),
                                        metadata = mapOf("kind" to "text-empty"),
                                    )
                                }

                                // 3. FoodComponent calls (isAlwaysEdible, getHunger, getSaturationModifier)
                                cu.findAll(MethodCallExpr::class.java).forEachIndexed { idx, mc ->
                                    if (mc.nameAsString !in setOf("isAlwaysEdible", "getHunger", "getSaturationModifier")) return@forEachIndexed
                                    val scope = mc.scope.orElse(null) ?: return@forEachIndexed
                                    val trivialName = (scope as? NameExpr)?.nameAsString
                                    val provenFood = when {
                                        trivialName != null -> varTypeFqn(trivialName) == "net.minecraft.item.FoodComponent"
                                        scope is MethodCallExpr && "net.minecraft.item.FoodComponent" in imports ->
                                            cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)
                                                .any { it.nameAsString == scope.nameAsString && it.typeAsString == "FoodComponent" }
                                        else -> false
                                    }
                                    if (!provenFood) return@forEachIndexed
                                    val r = mc.range.orElseThrow()
                                    val off = offsetOf(lineStarts, r.begin.line, r.begin.column)
                                    val end = offsetOf(lineStarts, r.end.line, r.end.column) + 1
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, off, end.coerceAtLeast(off), "food-call:$idx"),
                                        beforeText = mc.toString(),
                                        observedSymbol = SymbolRef("net.minecraft.item.FoodComponent", member = mc.nameAsString, namespace = "yarn"),
                                        metadata = mapOf(
                                            "kind" to "food-call",
                                            "trivialReceiver" to (scope is NameExpr).toString(),
                                        ),
                                    )
                                }

                                // 4. Type references (TooltipContext -> TooltipType, TooltipData, FoodComponent) & Imports
                                cu.findAll(ClassOrInterfaceType::class.java).forEachIndexed { idx, t ->
                                    if (t.scope.isPresent) return@forEachIndexed
                                    val fqn = importedFqn(t.nameAsString) ?: return@forEachIndexed
                                    if (fqn !in typeRenameRules) return@forEachIndexed
                                    val r = t.range.orElseThrow()
                                    val off = offsetOf(lineStarts, r.begin.line, r.begin.column)
                                    val end = offsetOf(lineStarts, r.end.line, r.end.column) + 1
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, off, end.coerceAtLeast(off), "type-ref:$idx"),
                                        beforeText = fqn,
                                        observedSymbol = SymbolRef(fqn, namespace = "yarn"),
                                        metadata = mapOf("kind" to "type-ref"),
                                    )
                                }
                                cu.imports.filter { !it.isStatic && !it.isAsterisk }.forEachIndexed { idx, imp ->
                                    val fqn = imp.nameAsString
                                    if (fqn !in typeRenameRules) return@forEachIndexed
                                    val r = imp.range.orElseThrow()
                                    val off = offsetOf(lineStarts, r.begin.line, r.begin.column)
                                    val end = offsetOf(lineStarts, r.end.line, r.end.column) + 1
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, off, end.coerceAtLeast(off), "imp:$idx"),
                                        beforeText = fqn,
                                        observedSymbol = SymbolRef(fqn, namespace = "yarn"),
                                        metadata = mapOf("kind" to "import"),
                                    )
                                }
                            }
                    }
                    return out
                }

                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                    if (candidate.observedSymbol != rule.source) return ResolutionStatus.Unrelated()
                    if (rule.id == "fabric.h1.food-component.saturation" && candidate.metadata["trivialReceiver"] != "true") {
                        return ResolutionStatus.Reject(
                            RefusalCode.EVALUATION_ORDER_UNSAFE,
                            "Cannot safely duplicate non-trivial receiver expression when converting getSaturationModifier()",
                        )
                    }
                    return ResolutionStatus.Match(
                        resolvedType = ResolvedType(rule.source.owner, namespace = "yarn"),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                }
            }

            val executor = UnifiedRuleExecutor { projectDir, plan ->
                val changes = mutableListOf<Change>()
                for ((file, fileEdits) in plan.edits.groupBy { it.candidate.location.file.normalize() }) {
                    val cu = parser.parse(Files.readString(file, UTF_8)).result.orElseThrow()
                    val byKindPos = fileEdits.associateBy {
                        Triple(it.candidate.metadata["kind"]!!, it.candidate.location.line, it.candidate.location.column)
                    }

                    for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                        val pos = oce.range.orElse(null)?.begin ?: continue
                        val edit = byKindPos[Triple("id-ctor", pos.line, pos.column)] ?: continue
                        val argsCopy = NodeList(oce.arguments.map { it.clone() })
                        val methodName = if (oce.arguments.size == 1 && oce.getArgument(0) is StringLiteralExpr &&
                            !(oce.getArgument(0) as StringLiteralExpr).value.contains(':')
                        ) "ofVanilla" else "of"
                        val call = MethodCallExpr(NameExpr("Identifier"), methodName, argsCopy)
                        oce.replace(call)
                        changes += Change(projectDir.relativize(file), pos.line, edit.description,
                            edit.candidate.beforeText, call.toString(), edit.rule.confidence, edit.rule.id)
                    }
                    for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                        val pos = fa.range.orElse(null)?.begin ?: continue
                        val edit = byKindPos[Triple("text-empty", pos.line, pos.column)] ?: continue
                        fa.setScope(NameExpr("PlainTextContent"))
                        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.text.PlainTextContent" }) {
                            cu.addImport("net.minecraft.text.PlainTextContent")
                        }
                        changes += Change(projectDir.relativize(file), pos.line, edit.description,
                            edit.candidate.beforeText, fa.toString(), edit.rule.confidence, edit.rule.id)
                    }
                    for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                        val pos = mc.range.orElse(null)?.begin ?: continue
                        val edit = byKindPos[Triple("food-call", pos.line, pos.column)] ?: continue
                        when (edit.rule.source.member) {
                            "isAlwaysEdible" -> {
                                mc.setName("canAlwaysEat")
                                changes += Change(projectDir.relativize(file), pos.line, edit.description,
                                    edit.candidate.beforeText, mc.toString(), edit.rule.confidence, edit.rule.id)
                            }
                            "getHunger" -> {
                                mc.setName("nutrition")
                                changes += Change(projectDir.relativize(file), pos.line, edit.description,
                                    edit.candidate.beforeText, mc.toString(), edit.rule.confidence, edit.rule.id)
                            }
                            "getSaturationModifier" -> {
                                val scope = mc.scope.orElseThrow()
                                val expr = parser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                                    "($scope.nutrition() == 0 ? 0f : $scope.saturation() / ($scope.nutrition() * 2.0f))"
                                ).result.orElseThrow()
                                mc.replace(expr)
                                changes += Change(projectDir.relativize(file), pos.line, edit.description,
                                    edit.candidate.beforeText, expr.toString(), edit.rule.confidence, edit.rule.id)
                            }
                        }
                    }
                    for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                        val pos = t.range.orElse(null)?.begin ?: continue
                        val edit = byKindPos[Triple("type-ref", pos.line, pos.column)] ?: continue
                        val dst = edit.rule.target!!.owner
                        val dstSimple = dst.substringAfterLast('.')
                        if (dstSimple == t.nameAsString) {
                            var qualified: ClassOrInterfaceType? = null
                            for (part in dst.split('.')) {
                                qualified = ClassOrInterfaceType(qualified, part)
                            }
                            t.replace(qualified!!)
                        } else {
                            t.replace(ClassOrInterfaceType(null, dstSimple))
                        }
                        changes += Change(projectDir.relativize(file), pos.line, edit.description,
                            edit.candidate.beforeText, dst, edit.rule.confidence, edit.rule.id)
                    }
                    for (imp in cu.imports.toList()) {
                        val pos = imp.range.orElse(null)?.begin ?: continue
                        val edit = byKindPos[Triple("import", pos.line, pos.column)] ?: continue
                        val dst = edit.rule.target!!.owner
                        imp.setName(dst)
                        changes += Change(projectDir.relativize(file), pos.line, edit.description,
                            edit.candidate.beforeText, dst, edit.rule.confidence, edit.rule.id)
                    }
                    Files.writeString(file, cu.toString(), UTF_8)
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Fabric 1.20.1 -> 1.21.1 Yarn API", 20, ruleSet, resolver, executor)
        }

        val shadow = buildFabricShadow()
        val cases = linkedMapOf(
            "fabric1201-yarn-positive" to fabricScaffold(
                "com/synth/demo/DemoYarn.java",
                """
                    package com.synth.demo;
                    import net.minecraft.client.item.TooltipContext;
                    import net.minecraft.client.item.TooltipData;
                    import net.minecraft.item.FoodComponent;
                    import net.minecraft.text.TextContent;
                    import net.minecraft.util.Identifier;
                    public class DemoYarn {
                        public static final Identifier CHANNEL = new Identifier("synthdemo", "sync");
                        public static final Identifier VANILLA = new Identifier("textures/gui/widgets.png");
                        public static float score(FoodComponent fc, TooltipContext ctx, TooltipData data) {
                            if (TextContent.EMPTY == null || !ctx.isAdvanced() || data == null) return 0f;
                            return fc.isAlwaysEdible() ? fc.getSaturationModifier() : fc.getHunger();
                        }
                    }
                """.trimIndent() + "\n"
            ),
            "fabric1201-yarn-unrelated" to fabricScaffold(
                "com/synth/demo/UserYarn.java",
                """
                    package com.synth.demo;
                    import com.example.custom.Identifier;
                    import com.example.custom.TooltipContext;
                    import com.example.custom.TextContent;
                    public class UserYarn {
                        public static final Identifier ID = new Identifier("demo", "x");
                        public static boolean ok(TooltipContext ctx) { return TextContent.EMPTY != null && ctx != null; }
                    }
                """.trimIndent() + "\n"
            ),
            "fabric1201-yarn-eval-order-refuse" to fabricScaffold(
                "com/synth/demo/UnsafeFood.java",
                """
                    package com.synth.demo;
                    import net.minecraft.item.FoodComponent;
                    public class UnsafeFood {
                        static FoodComponent getFood() { return null; }
                        public static float bad() { return getFood().getSaturationModifier(); }
                    }
                """.trimIndent() + "\n"
            ),
        )

        for ((name, files) in cases) {
            val (authDir, shadowDir) = seedPair(name, files)
            if (name == "fabric1201-yarn-eval-order-refuse") {
                // Both authoritative and shadow must explicitly refuse non-trivial receiver getSaturationModifier().
                val authRes = authoritative.apply(authDir)
                val shadowRes = shadow.apply(shadowDir)
                assertTrue(authRes.refusals.isNotEmpty(), "Expected authoritative refusal for $name")
                assertTrue(shadowRes.refusals.any { "[EVALUATION_ORDER_UNSAFE]" in it.reason },
                    "Expected EVALUATION_ORDER_UNSAFE shadow refusal for $name, got ${shadowRes.refusals}")
                assertEquals(0, shadowRes.changeCount)
                assertEquals(files.getValue("src/main/java/com/synth/demo/UnsafeFood.java"),
                    shadowDir.resolve("src/main/java/com/synth/demo/UnsafeFood.java").readText())
            } else {
                val report = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
                assertTrue(report.equivalent, "Shadow drift in $name: ${report.diffs}")
                val rerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
                assertTrue(rerun.equivalent, "Idempotency drift in $name: ${rerun.diffs}")
                assertEquals(0, rerun.shadowResult.changeCount)
            }
        }

        // Negative control: missing target Fabric 1.21.1 SDK refuses cleanly with zero disk writes.
        val (_, missingDir) = seedPair(
            "fabric1201-yarn-missing-sdk",
            fabricScaffold(
                "com/synth/demo/OnlyId.java",
                "package com.synth.demo;\nimport net.minecraft.util.Identifier;\npublic class OnlyId { Identifier id = new Identifier(\"a\", \"b\"); }\n"
            ),
        )
        val missingRes = buildFabricShadow(sdkAvailable = false).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })
    }
}
