package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Wave 5 non-invasive shadow-equivalence pilot for `neoforge-1.21.1-to-neoforge-26.1.2`.
 *
 * Strictly honors the isolated shadowed component boundary (`backend-neoforge-2612`):
 * ZERO direct imports of internal `com.modporter.rules.neoforge1211to2612.*` classes —
 * authoritative passes are resolved solely through `RulePacks.create("neoforge1211-neoforge2612", ...)`.
 */
class Neo1211To2612UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        private const val UNIFIED_REL = "docs/rules/unified/neoforge-1.21.1-to-neoforge-26.1.2.unified-v2.json"
        private val prettyJson = Json { prettyPrint = true }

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
    }

    private fun neo2612Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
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
    fun `unified-v2 json covers 360 rules 183 contracts and nbt append`() {
        val ruleSet = loadRuleSet()

        assertEquals("neoforge-1.21.1-to-neoforge-26.1.2.unified-v2", ruleSet.id)
        assertEquals("neoforge-1.21.1-to-neoforge-26.1.2", ruleSet.routeId)
        assertEquals("neoforge@1.21.1", ruleSet.from)
        assertEquals("neoforge@26.1.2", ruleSet.to)
        assertEquals("neoforge1211-neoforge2612", ruleSet.packId)
        assertEquals(360, ruleSet.rules.size)
        assertEquals(352, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(2, ruleSet.rules.count { it.kind == RuleKind.CALL_APPEND_LITERAL })
        assertEquals(6, ruleSet.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val byContract = ruleSet.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(183, byContract.size)
        assertEquals("net.minecraft.resources.Identifier", byContract.getValue("minecraft.resource-location").target?.owner)
        assertEquals("net.minecraft.world.inventory.ContainerInput", byContract.getValue("minecraft.neo2612.container-input").target?.owner)

        val toolMaterial = byContract.getValue("minecraft.tool-material")
        assertEquals(Reversibility.ONE_WAY, toolMaterial.reversibility)
        assertEquals(
            setOf("net.minecraft.world.item.Tier", "net.minecraft.world.item.Tiers"),
            setOf(toolMaterial.source.owner) + toolMaterial.additionalSources.map { it.owner },
        )
        assertIs<ReverseProjection.Refused>(toolMaterial.projectReverse())

        val nbtRead = byContract.getValue("minecraft.nbt.compound.read-string")
        assertEquals(RuleKind.CALL_APPEND_LITERAL, nbtRead.kind)
        assertEquals("getString", nbtRead.source.member)
        assertEquals("getStringOr", nbtRead.target?.member)
        assertEquals("", nbtRead.literal?.value)
        val nbtReverse = assertIs<ReverseProjection.Projected>(nbtRead.projectReverse()).rule
        assertEquals(RuleKind.CALL_REMOVE_LITERAL, nbtReverse.kind)
        assertEquals("getStringOr", nbtReverse.source.member)
        assertEquals("getString", nbtReverse.target?.member)
        assertTrue(GuardType.EXACT_TRAILING_LITERAL in nbtReverse.guards)

        val projections = ruleSet.projectReverse()
        assertEquals(204, projections.count { it is ReverseProjection.Projected })
        assertEquals(150, projections.count { it is ReverseProjection.Refused })
        assertEquals(6, projections.count { it is ReverseProjection.PairedRequired })
    }

    @Test
    fun `shadow matches isolated Neo2612ResourcesPass bit-exact`() {
        val fullSet = loadRuleSet()
        val resSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                fullSet.copy(
                    id = "neo2612-resources-shadow",
                    rules = fullSet.rules.filter { it.kind == RuleKind.RESOURCE_FORMAT },
                ),
            ),
        )
        assertEquals(6, resSet.rules.size)

        // Resolve live pass strictly via RulePacks.create (isolated shadowed component).
        val authPass = RulePacks.create("neoforge1211-neoforge2612", neo2612Context(), PipelineOptions(offline = true))
            .single { it.name == "NeoForge 26.1.2 resources" }

        val shadowAdapter = buildResourceShadowAdapter(resSet)

        val blockModel = "{\n  \"parent\": \"minecraft:block/block\",\n  \"textures\": {\n    \"chain\": \"minecraft:block/chain\",\n    \"links\": \"block/chain\",\n    \"particle\": \"#chain\"\n  }\n}\n"
        val positiveFiles = mapOf(
            "gradle.properties" to "mod_id=example\n",
            "src/main/resources/pack.mcmeta" to "{\"pack\":{\"description\":\"Example\",\"pack_format\":48}}\n",
            "src/main/resources/data/example/tags/item/keep.json" to "{\"values\":[]}\n",
            "src/main/resources/assets/example/models/block/hanger.json" to blockModel,
            "src/main/resources/assets/example/blockstates/nest.json" to "{\"variants\":{\"\":{\"model\":\"minecraft:block/bee_nest\"}}}\n",
            "src/main/resources/assets/example/models/item/hanger.json" to "{\"parent\":\"minecraft:item/chain\"}\n",
            "src/main/resources/assets/example/items/hanger.json" to "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"example:item/hanger\"}}\n",
            "src/main/resources/assets/example/models/block/wing.json" to "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"minecraft:item/broken_elytra\"}}\n",
        )
        val (posAuth, posShadow) = seedPair("neo2612-res-pos", positiveFiles)
        val posCmp = UnifiedRuleShadowComparator.compareApply(authPass, shadowAdapter, posAuth, posShadow)
        assertTrue(posCmp.equivalent, "Isolated Neo2612 resources drift:\n${posCmp.diffs.joinToString("\n")}")
        assertEquals(5, posCmp.authoritativeResult.changes.size)
        assertTrue("minecraft:block/iron_chain" in posShadow.resolve("src/main/resources/assets/example/models/block/hanger.json").readText())
        assertTrue("minecraft:item/iron_chain" in posShadow.resolve("src/main/resources/assets/example/models/item/hanger.json").readText())
        assertTrue("minecraft:item/elytra_broken" in posShadow.resolve("src/main/resources/assets/example/models/block/wing.json").readText())
        assertTrue("minecraft:block/bee_nest_empty" in posShadow.resolve("src/main/resources/assets/example/blockstates/nest.json").readText())
        assertTrue("min_format" in posShadow.resolve("src/main/resources/pack.mcmeta").readText())

        // Atomic refusal parity on pack.mcmeta overlays.
        val overlayFiles = mapOf(
            "gradle.properties" to "mod_id=example\n",
            "src/main/resources/pack.mcmeta" to "{\"pack\":{\"description\":\"Example\",\"pack_format\":48},\"overlays\":{\"entries\":[]}}\n",
        )
        val (ovAuth, ovShadow) = seedPair("neo2612-res-overlay", overlayFiles)
        val ovCmp = UnifiedRuleShadowComparator.compareApply(authPass, shadowAdapter, ovAuth, ovShadow)
        assertTrue(ovCmp.equivalent, "Overlay refusal drift:\n${ovCmp.diffs.joinToString("\n")}")
        assertTrue(ovCmp.authoritativeResult.errors.isNotEmpty())
        assertTrue(ovCmp.shadowResult.refusals.isNotEmpty())

        // Atomic refusal parity on unproven vanilla template_spawn_egg reference.
        val eggFiles = mapOf(
            "gradle.properties" to "mod_id=example\n",
            "src/main/resources/assets/example/models/item/egg.json" to "{\"parent\":\"minecraft:item/template_spawn_egg\"}\n",
        )
        val (eggAuth, eggShadow) = seedPair("neo2612-res-egg", eggFiles)
        val eggCmp = UnifiedRuleShadowComparator.compareApply(authPass, shadowAdapter, eggAuth, eggShadow)
        assertTrue(eggCmp.equivalent, "Unproven vanilla id refusal drift:\n${eggCmp.diffs.joinToString("\n")}")
        assertTrue(eggCmp.authoritativeResult.errors.isNotEmpty())
        assertTrue(eggCmp.shadowResult.refusals.isNotEmpty())
        assertFalse(eggShadow.resolve("src/main/resources/assets/example/items/egg.json").exists())
    }

    @Test
    fun `nbt append-literal type rename and negative controls`() {
        val fullSet = loadRuleSet()
        val subset = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                fullSet.copy(
                    id = "neo2612-java-subset",
                    rules = fullSet.rules.filter {
                        it.contractId in setOf(
                            "minecraft.resource-location",
                            "minecraft.neo2612.container-input",
                            "minecraft.nbt.compound.read-string",
                        )
                    },
                ),
            ),
        )
        assertEquals(3, subset.rules.size)

        // 1. Positive AST execution for TYPE_RENAME + CALL_APPEND_LITERAL.
        val posDir = tempDir.resolve("neo-java-pos").createDirectories()
        val posFile = posDir.resolve("src/main/java/com/example/Sample.java").also { it.parent.createDirectories() }
        posFile.writeText(
            """
            package com.example;

            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.inventory.ClickType;

            public class Sample {
                public String read(CompoundTag tag, ResourceLocation id, ClickType click) {
                    return tag.getString("label");
                }
            }
            """.trimIndent() + "\n",
        )
        val posRes = buildJavaShadowAdapter(subset, sdkAvailable = { true }).apply(posDir)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.joinToString())
        assertEquals(3, posRes.changes.size)
        val out = posFile.readText()
        assertTrue("import net.minecraft.resources.Identifier;" in out)
        assertTrue("import net.minecraft.world.inventory.ContainerInput;" in out)
        assertTrue("Identifier id, ContainerInput click" in out)
        assertTrue("""tag.getStringOr("label", "")""" in out)

        // 2. Shadowed local ResourceLocation refuses with SHADOWED_OWNER and zero writes.
        val shDir = tempDir.resolve("neo-java-shadow").createDirectories()
        val shFile = shDir.resolve("src/main/java/com/example/Shadowed.java").also { it.parent.createDirectories() }
        val shSrc = """
            package com.example;
            import net.minecraft.resources.ResourceLocation;
            public class Shadowed {
                static class ResourceLocation {}
                ResourceLocation local;
            }
        """.trimIndent() + "\n"
        shFile.writeText(shSrc)
        val shRes = buildJavaShadowAdapter(subset, sdkAvailable = { true }).apply(shDir)
        assertTrue(shRes.changes.isEmpty() && shRes.refusals.any { it.reason.contains(RefusalCode.SHADOWED_OWNER.name) })
        assertEquals(shSrc, shFile.readText())

        // 3. Comment-bearing CALL_APPEND_LITERAL argument refuses with EVALUATION_ORDER_UNSAFE.
        val cmtDir = tempDir.resolve("neo-java-comment").createDirectories()
        val cmtFile = cmtDir.resolve("src/main/java/com/example/Commented.java").also { it.parent.createDirectories() }
        val cmtSrc = """
            package com.example;
            import net.minecraft.nbt.CompoundTag;
            public class Commented {
                String read(CompoundTag tag) {
                    return tag.getString(/* keep */ "label");
                }
            }
        """.trimIndent() + "\n"
        cmtFile.writeText(cmtSrc)
        val cmtRes = buildJavaShadowAdapter(subset, sdkAvailable = { true }).apply(cmtDir)
        assertTrue(cmtRes.changes.isEmpty() && cmtRes.refusals.any { it.reason.contains(RefusalCode.EVALUATION_ORDER_UNSAFE.name) })
        assertEquals(cmtSrc, cmtFile.readText())

        // 4. Missing target SDK refuses with MISSING_TARGET_SDK.
        val msDir = tempDir.resolve("neo-java-missing-sdk").createDirectories()
        val msFile = msDir.resolve("src/main/java/com/example/Missing.java").also { it.parent.createDirectories() }
        val msSrc = "package com.example;\nimport net.minecraft.world.inventory.ClickType;\npublic class Missing { ClickType c; }\n"
        msFile.writeText(msSrc)
        val msRes = buildJavaShadowAdapter(subset, sdkAvailable = { false }).apply(msDir)
        assertTrue(msRes.changes.isEmpty() && msRes.refusals.any { it.reason.contains(RefusalCode.MISSING_TARGET_SDK.name) })
        assertEquals(msSrc, msFile.readText())
    }

    private fun buildResourceShadowAdapter(resSet: UnifiedRuleSet): UnifiedRulePassAdapter {
        val resolver = object : SymbolResolverAdapter {
            override val backendId = "neo2612-resources-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true

            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val resRoot = projectDir.resolve("src/main/resources")
                if (!resRoot.isDirectory()) return emptyList()
                val out = mutableListOf<ResolutionCandidate>()
                val hasAssets = resRoot.resolve("assets").isDirectory()
                val hasData = resRoot.resolve("data").isDirectory()
                val packFile = resRoot.resolve("pack.mcmeta")
                if (packFile.isRegularFile()) {
                    val text = packFile.readText()
                    val doc = Json.parseToJsonElement(text).jsonObject
                    val hasOverlays = "overlays" in doc
                    val resFmt = buildJsonArray { add(JsonPrimitive(84)); add(JsonPrimitive(0)) }
                    val dataFmt = buildJsonArray { add(JsonPrimitive(101)); add(JsonPrimitive(1)) }
                    val packObj = doc.getValue("pack").jsonObject
                    val migratedPack = JsonObject(
                        packObj.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") } +
                            mapOf(
                                "min_format" to if (hasAssets || !hasData) resFmt else dataFmt,
                                "max_format" to if (hasData) dataFmt else resFmt,
                            ),
                    )
                    val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(doc + ("pack" to migratedPack))) + "\n"
                    out += ResolutionCandidate(
                        SourceLocation(packFile, 1, 1, 0, text.length, "pack"),
                        text,
                        SymbolRef("pack.mcmeta", namespace = "neoforge-resource"),
                        metadata = mapOf("after" to after, "refuse" to if (hasOverlays) "overlays" else ""),
                    )
                }
                val assets = resRoot.resolve("assets")
                if (assets.isDirectory()) {
                    Files.walk(assets).use { stream ->
                        stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".json") }.sorted().forEach { file ->
                            val rel = assets.relativize(file).toString().replace('\\', '/')
                            val text = file.readText()
                            if ("minecraft:item/template_spawn_egg" in text) {
                                out += ResolutionCandidate(
                                    SourceLocation(file, 1, 1, 0, text.length, "unproven:$rel"),
                                    text,
                                    SymbolRef("minecraft:item/chain", namespace = "vanilla-texture"),
                                    metadata = mapOf("refuse" to "template_spawn_egg"),
                                )
                                return@forEach
                            }
                            if ("/models/item/" in "/$rel") {
                                val ns = rel.substringBefore('/')
                                val itemName = rel.substringAfter("models/item/").removeSuffix(".json")
                                val itemOut = assets.resolve("$ns/items/$itemName.json")
                                if (!itemOut.exists()) {
                                    val def = buildJsonObject {
                                        put("model", buildJsonObject {
                                            put("type", JsonPrimitive("minecraft:model"))
                                            put("model", JsonPrimitive("$ns:item/$itemName"))
                                        })
                                    }
                                    val defText = prettyJson.encodeToString(JsonObject.serializer(), def) + "\n"
                                    out += ResolutionCandidate(
                                        SourceLocation(itemOut, 1, 1, 0, 0, "itemdef:$rel"),
                                        "",
                                        SymbolRef("assets/*/models/item/*.json", namespace = "neoforge-assets"),
                                        metadata = mapOf("after" to defText),
                                    )
                                }
                            }
                            when {
                                "\"minecraft:block/chain\"" in text || "\"block/chain\"" in text -> {
                                    val after = text
                                        .replace("\"minecraft:block/chain\"", "\"minecraft:block/iron_chain\"")
                                        .replace("\"block/chain\"", "\"minecraft:block/iron_chain\"")
                                    out += ResolutionCandidate(
                                        SourceLocation(file, 1, 1, 0, text.length, "v-block-chain:$rel"),
                                        text,
                                        SymbolRef("minecraft:block/chain", namespace = "vanilla-texture"),
                                        metadata = mapOf("after" to after),
                                    )
                                }
                                "\"minecraft:item/chain\"" in text -> {
                                    val after = text.replace("\"minecraft:item/chain\"", "\"minecraft:item/iron_chain\"")
                                    out += ResolutionCandidate(
                                        SourceLocation(file, 1, 1, 0, text.length, "v-item-chain:$rel"),
                                        text,
                                        SymbolRef("minecraft:item/chain", namespace = "vanilla-texture"),
                                        metadata = mapOf("after" to after),
                                    )
                                }
                                "\"minecraft:item/broken_elytra\"" in text -> {
                                    val after = text.replace("\"minecraft:item/broken_elytra\"", "\"minecraft:item/elytra_broken\"")
                                    out += ResolutionCandidate(
                                        SourceLocation(file, 1, 1, 0, text.length, "v-elytra:$rel"),
                                        text,
                                        SymbolRef("minecraft:item/broken_elytra", namespace = "vanilla-texture"),
                                        metadata = mapOf("after" to after),
                                    )
                                }
                                "\"minecraft:block/bee_nest\"" in text -> {
                                    val after = text.replace("\"minecraft:block/bee_nest\"", "\"minecraft:block/bee_nest_empty\"")
                                    out += ResolutionCandidate(
                                        SourceLocation(file, 1, 1, 0, text.length, "v-bee-nest:$rel"),
                                        text,
                                        SymbolRef("minecraft:block/bee_nest", namespace = "vanilla-model"),
                                        metadata = mapOf("after" to after),
                                    )
                                }
                            }
                        }
                    }
                }
                return out
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                if (candidate.observedSymbol.owner != rule.source.owner) return ResolutionStatus.Unrelated()
                val refuse = candidate.metadata["refuse"].orEmpty()
                if (refuse.isNotEmpty()) {
                    return ResolutionStatus.Reject(RefusalCode.NON_LOSSLESS_FEATURE, "Refused Neo2612 resource contract: $refuse")
                }
                return ResolutionStatus.Match(
                    resolvedType = ResolvedType(rule.source.owner, rule.source.namespace),
                    satisfiedGuards = rule.guards.toSet(),
                )
            }
        }

        return UnifiedRulePassAdapter(
            name = "NeoForge 26.1.2 resources (Unified v2 Shadow)",
            order = 3,
            ruleSet = resSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { _, plan ->
                val changes = plan.edits.map { e ->
                    val after = e.candidate.metadata.getValue("after")
                    e.candidate.location.file.parent.createDirectories()
                    e.candidate.location.file.writeText(after)
                    Change(e.candidate.location.file, 1, "Update resource contract for neoforge@26.1.2", e.candidate.beforeText, after, Confidence.HIGH, e.rule.id)
                }
                UnifiedExecutionOutcome(changes)
            },
        )
    }

    private fun buildJavaShadowAdapter(
        ruleSet: UnifiedRuleSet,
        sdkAvailable: (SymbolRef) -> Boolean,
    ): UnifiedRulePassAdapter {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val typeOwners = ruleSet.rules.filter { it.kind == RuleKind.TYPE_RENAME }.map { it.source.owner }.toSet()
        val resolver = object : SymbolResolverAdapter {
            override val backendId = "neo2612-java-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable(target)

            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val out = mutableListOf<ResolutionCandidate>()
                val javaRoot = projectDir.resolve("src/main/java")
                if (!javaRoot.isDirectory()) return out
                Files.walk(javaRoot).use { stream ->
                    stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".java") }.sorted().forEach { file ->
                        val src = file.readText()
                        val cu = parser.parse(src).result.orElseThrow()
                        val starts = computeLineStarts(src)
                        val locals = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                        val hasCompoundTagImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.nbt.CompoundTag" }

                        cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in typeOwners }.forEachIndexed { idx, imp ->
                            val r = imp.range.orElseThrow()
                            val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                            val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                            val simple = imp.nameAsString.substringAfterLast('.')
                            out += ResolutionCandidate(
                                SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "imp:$idx"),
                                imp.nameAsString,
                                SymbolRef(imp.nameAsString, namespace = "mojang"),
                                metadata = mapOf("shadowed" to (simple in locals).toString()),
                            )
                        }
                        if (hasCompoundTagImport) {
                            cu.findAll(MethodCallExpr::class.java)
                                .filter { it.nameAsString == "getString" && it.arguments.size == 1 }
                                .forEachIndexed { idx, mc ->
                                    val r = mc.range.orElseThrow()
                                    val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                                    val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                                    val hasComment = mc.getArgument(0).comment.isPresent || mc.allContainedComments.isNotEmpty()
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "call:$idx"),
                                        mc.toString(),
                                        SymbolRef("net.minecraft.nbt.CompoundTag", "getString", listOf("java.lang.String"), namespace = "mojang"),
                                        metadata = mapOf("unsafeComment" to hasComment.toString()),
                                    )
                                }
                        }
                    }
                }
                return out
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                return when (rule.kind) {
                    RuleKind.TYPE_RENAME -> {
                        if (candidate.observedSymbol.member != null || candidate.observedSymbol.owner != rule.source.owner) {
                            return ResolutionStatus.Unrelated()
                        }
                        if (candidate.metadata["shadowed"] == "true") {
                            return ResolutionStatus.Reject(RefusalCode.SHADOWED_OWNER, "Local type shadows ${rule.source.owner}")
                        }
                        ResolutionStatus.Match(
                            resolvedType = ResolvedType(rule.source.owner, "mojang"),
                            satisfiedGuards = rule.guards.toSet(),
                        )
                    }
                    RuleKind.CALL_APPEND_LITERAL -> {
                        if (candidate.observedSymbol.owner != rule.source.owner ||
                            candidate.observedSymbol.member != rule.source.member ||
                            candidate.observedSymbol.parameters != rule.source.parameters
                        ) return ResolutionStatus.Unrelated()
                        if (candidate.metadata["unsafeComment"] == "true") {
                            return ResolutionStatus.Reject(RefusalCode.EVALUATION_ORDER_UNSAFE, "Cannot discard comments around getString argument")
                        }
                        ResolutionStatus.Match(
                            resolvedMember = ResolvedMember(
                                owner = ResolvedType(rule.source.owner, "mojang"),
                                name = rule.source.member!!,
                                parameterTypes = rule.source.parameters,
                            ),
                            satisfiedGuards = rule.guards.toSet(),
                        )
                    }
                    else -> ResolutionStatus.Unrelated()
                }
            }
        }

        return UnifiedRulePassAdapter(
            name = "NeoForge 26.1.2 Java (Unified v2 Shadow)",
            order = 1,
            ruleSet = ruleSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { projectDir, plan ->
                val changes = mutableListOf<Change>()
                for ((file, fileEdits) in plan.edits.groupBy { it.candidate.location.file }.toSortedMap()) {
                    val cu = parser.parse(file.readText()).result.orElseThrow()
                    LexicalPreservingPrinter.setup(cu)
                    val byKey = fileEdits.associateBy { it.candidate.location.nodeKey }
                    val simpleRenames = mutableMapOf<String, String>()
                    cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in typeOwners }.forEachIndexed { idx, imp ->
                        val edit = byKey["imp:$idx"] ?: return@forEachIndexed
                        val oldFqn = imp.nameAsString
                        val newFqn = edit.rule.target!!.owner
                        imp.setName(newFqn)
                        simpleRenames[oldFqn.substringAfterLast('.')] = newFqn.substringAfterLast('.')
                        changes += Change(projectDir.relativize(file), edit.candidate.location.line, edit.rule.description, oldFqn, newFqn, Confidence.HIGH, edit.rule.id)
                    }
                    if (simpleRenames.isNotEmpty()) {
                        cu.findAll(ClassOrInterfaceType::class.java).forEach { t ->
                            simpleRenames[t.nameAsString]?.let { t.setName(it) }
                        }
                    }
                    cu.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "getString" && it.arguments.size == 1 }
                        .forEachIndexed { idx, mc ->
                            val edit = byKey["call:$idx"] ?: return@forEachIndexed
                            val before = mc.toString()
                            mc.setName(edit.rule.target!!.member!!)
                            mc.addArgument(StringLiteralExpr(edit.rule.literal!!.value))
                            changes += Change(projectDir.relativize(file), edit.candidate.location.line, edit.rule.description, before, mc.toString(), Confidence.HIGH, edit.rule.id)
                        }
                    file.writeText(LexicalPreservingPrinter.print(cu))
                }
                UnifiedExecutionOutcome(changes)
            },
        )
    }
}
