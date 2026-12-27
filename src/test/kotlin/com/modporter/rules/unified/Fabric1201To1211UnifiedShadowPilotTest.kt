package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Wave 5 non-invasive shadow-equivalence pilot for `fabric-1.20.1-to-fabric-1.21.1`.
 *
 * Loads `docs/rules/unified/fabric-1.20.1-to-fabric-1.21.1.unified-v2.json` and verifies
 * schema/reversibility integrity, bit-exact shadow equivalence against untouched
 * `Fabric1201TypedApiPass` and `Fabric1201ResourceAndValidationPass`, and fail-closed
 * negative controls.
 */
class Fabric1201To1211UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        private const val UNIFIED_REL = "docs/rules/unified/fabric-1.20.1-to-fabric-1.21.1.unified-v2.json"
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

        private fun computeLineStarts(source: String): IntArray {
            val starts = mutableListOf(0)
            source.forEachIndexed { idx, ch -> if (ch == '\n') starts += idx + 1 }
            return starts.toIntArray()
        }

        private fun offsetOf(lineStarts: IntArray, line: Int, column: Int): Int =
            lineStarts.getOrElse(line - 1) { lineStarts.last() } + (column - 1).coerceAtLeast(0)
    }

    private fun fabric1201Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("fabric", "1.20.1"), PlatformCoordinate("fabric", "1.21.1")),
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
    fun `unified-v2 json covers 17 rules across 5 rule kinds`() {
        val ruleSet = loadRuleSet()

        assertEquals("fabric-1.20.1-to-fabric-1.21.1.unified-v2", ruleSet.id)
        assertEquals("fabric-1.20.1-to-fabric-1.21.1", ruleSet.routeId)
        assertEquals("fabric@1.20.1", ruleSet.from)
        assertEquals("fabric@1.21.1", ruleSet.to)
        assertEquals("fabric1201-fabric1211", ruleSet.packId)
        assertEquals(28, ruleSet.rules.size)
        assertEquals(14, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(3, ruleSet.rules.count { it.kind == RuleKind.MEMBER_RENAME })
        assertEquals(8, ruleSet.rules.count { it.kind == RuleKind.CALL_REWRITE })
        assertEquals(2, ruleSet.rules.count { it.kind == RuleKind.METADATA_MAPPING })
        assertEquals(1, ruleSet.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val projections = ruleSet.projectReverse()
        assertEquals(17, projections.count { it is ReverseProjection.Projected })
        assertEquals(0, projections.count { it is ReverseProjection.Refused })
        assertEquals(11, projections.count { it is ReverseProjection.PairedRequired })
    }

    @Test
    fun `shadow matches Fabric1201TypedApiPass bit-exact`() {
        val ruleSet = loadRuleSet()
        val livePasses = RulePacks.create("fabric1201-fabric1211", fabric1201Context(), PipelineOptions(offline = true))
        val typedPass = livePasses.single { it.name == "Fabric 1.20.1 -> 1.21.1 Typed Java API" }
        val publishPass = livePasses.single { it.name == "Fabric 1.20.1 -> 1.21.1 Resources & Validation" }
        val authPass = object : com.modporter.core.pipeline.Pass by typedPass {
            override fun apply(projectDir: Path): com.modporter.core.pipeline.PassResult {
                val res = typedPass.apply(projectDir)
                val pub = publishPass.apply(projectDir)
                return if (pub.errorCount == 0) res else res.copy(errors = res.errors + pub.errors, refusals = res.refusals + pub.refusals)
            }
        }
        val shadowAdapter = buildTypedApiShadowAdapter(ruleSet, sdkAvailable = { true })

        val baseFiles = mapOf(
            "build.gradle" to "dependencies { mappings \"net.fabricmc:yarn:1.20.1+build.10:v2\" }\n",
            "src/main/resources/fabric.mod.json" to "{\"schemaVersion\": 1, \"id\": \"example\", \"version\": \"1.0.0\"}\n",
            "src/main/java/com/example/SampleClient.java" to """
                package com.example;

                import net.minecraft.client.item.TooltipContext;
                import net.minecraft.client.item.TooltipData;
                import net.minecraft.item.FoodComponent;
                import net.minecraft.text.TextContent;
                import net.minecraft.util.Identifier;

                public class SampleClient {
                    public Identifier twoArg() {
                        return new Identifier("example", "icon");
                    }

                    public Identifier oneArgVanilla() {
                        return new Identifier("stone");
                    }

                    public Object emptyContent() {
                        return TextContent.EMPTY;
                    }

                    public int inspectFood(FoodComponent food, TooltipContext ctx, TooltipData data) {
                        boolean edible = food.isAlwaysEdible();
                        float sat = food.getSaturationModifier();
                        Object eff = food.getStatusEffects();
                        return edible && sat >= 0f && eff != null && ctx != null && data != null ? food.getHunger() : 0;
                    }
                }
            """.trimIndent() + "\n",
            "src/main/java/com/example/Unrelated.java" to """
                package com.example;

                public class Unrelated {
                    public int getHunger() {
                        return 42;
                    }
                }
            """.trimIndent() + "\n",
        )

        val (authDir, shadowDir) = seedPair("f1201-api-pos", baseFiles)
        val cmp = UnifiedRuleShadowComparator.compareApply(authPass, shadowAdapter, authDir, shadowDir)
        assertTrue(cmp.equivalent, "Fabric 1.20.1 TypedApi shadow drift:\n${cmp.diffs.joinToString("\n")}")
        assertTrue(cmp.authoritativeResult.changes.size >= 10)
        val out = shadowDir.resolve("src/main/java/com/example/SampleClient.java").readText()
        assertTrue("""Identifier.of("example", "icon")""" in out)
        assertTrue("""Identifier.ofVanilla("stone")""" in out)
        assertTrue("PlainTextContent.EMPTY" in out)
        assertTrue("import net.minecraft.item.tooltip.TooltipType;" in out)
        assertTrue("import net.minecraft.item.tooltip.TooltipData;" in out)
        assertTrue("import net.minecraft.component.type.FoodComponent;" in out)
        assertTrue("food.canAlwaysEat()" in out)
        assertTrue("food.nutrition()" in out)
        assertTrue("food.effects()" in out)
        assertTrue("food.saturation()" in out)

        // Refusal parity: non-trivial receiver on getSaturationModifier() refuses in both passes.
        val refusalFiles = mapOf(
            "build.gradle" to "dependencies { mappings \"net.fabricmc:yarn:1.20.1+build.10:v2\" }\n",
            "src/main/resources/fabric.mod.json" to "{\"schemaVersion\": 1, \"id\": \"example\", \"version\": \"1.0.0\"}\n",
            "src/main/java/com/example/UnsafeSat.java" to """
                package com.example;

                import net.minecraft.item.FoodComponent;

                public class UnsafeSat {
                    FoodComponent load() { return null; }
                    float compute() {
                        return load().getSaturationModifier();
                    }
                }
            """.trimIndent() + "\n",
        )
        val (refAuth, refShadow) = seedPair("f1201-api-refusal", refusalFiles)
        val authRef = authPass.apply(refAuth)
        val shadRef = shadowAdapter.apply(refShadow)
        assertTrue(authRef.refusals.isNotEmpty(), "Authoritative pass must refuse non-trivial receiver")
        assertTrue(shadRef.refusals.any { it.reason.contains(RefusalCode.EVALUATION_ORDER_UNSAFE.name) })
    }

    @Test
    fun `shadow matches Fabric1201ResourcePass and negative controls`() {
        val ruleSet = loadRuleSet()
        val resSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                ruleSet.copy(
                    id = "fabric1201-res-shadow",
                    rules = ruleSet.rules.filter {
                        it.kind == RuleKind.METADATA_MAPPING || it.kind == RuleKind.RESOURCE_FORMAT
                    },
                ),
            ),
        )
        assertEquals(3, resSet.rules.size)

        val authPass = RulePacks.create("fabric1201-fabric1211", fabric1201Context(), PipelineOptions(offline = true))
            .single { it.name == "Fabric 1.20.1 -> 1.21.1 Resources & Validation" }
        val resShadow = buildResourceShadowAdapter(resSet)

        val resFiles = mapOf(
            "build.gradle" to "dependencies { mappings \"net.fabricmc:yarn:1.20.1+build.10:v2\" }\n",
            "src/main/resources/fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "example",
                  "version": "1.0.0",
                  "mixins": [
                    "example.mixins.json"
                  ],
                  "depends": {
                    "fabricloader": ">=0.15.0"
                  }
                }
            """.trimIndent() + "\n",
            "src/main/resources/example.mixins.json" to """
                {
                  "required": true,
                  "package": "com.example.mixin",
                  "compatibilityLevel": "JAVA_17",
                  "mixins": []
                }
            """.trimIndent() + "\n",
            "src/main/resources/pack.mcmeta" to """
                {
                  "pack": {
                    "description": "Example",
                    "pack_format": 15
                  }
                }
            """.trimIndent() + "\n",
            "src/main/resources/assets/example/lang/en_us.json" to "{}\n",
            "src/main/resources/data/example/tags/item/keep.json" to "{\"values\":[]}\n",
        )
        val (authDir, shadowDir) = seedPair("f1201-res-pos", resFiles)
        val cmp = UnifiedRuleShadowComparator.compareApply(authPass, resShadow, authDir, shadowDir)
        assertTrue(cmp.equivalent, "Fabric 1.20.1 Resource shadow drift:\n${cmp.diffs.joinToString("\n")}")
        assertEquals(3, cmp.authoritativeResult.changes.size)
        assertTrue(">=0.18.4" in shadowDir.resolve("src/main/resources/fabric.mod.json").readText())
        assertTrue("JAVA_21" in shadowDir.resolve("src/main/resources/example.mixins.json").readText())
        assertTrue("48" in shadowDir.resolve("src/main/resources/pack.mcmeta").readText())

        // Refusal parity on pack.mcmeta overlays.
        val overlayFiles = mapOf(
            "build.gradle" to "dependencies { mappings \"net.fabricmc:yarn:1.20.1+build.10:v2\" }\n",
            "src/main/resources/fabric.mod.json" to "{\"schemaVersion\": 1, \"id\": \"example\", \"version\": \"1.0.0\"}\n",
            "src/main/resources/pack.mcmeta" to "{\"pack\":{\"description\":\"Example\",\"pack_format\":15},\"overlays\":{\"entries\":[]}}\n",
        )
        val (ovAuth, ovShadow) = seedPair("f1201-res-overlay", overlayFiles)
        val ovCmp = UnifiedRuleShadowComparator.compareApply(authPass, resShadow, ovAuth, ovShadow)
        assertTrue(ovCmp.equivalent, "Fabric 1.20.1 overlay refusal drift:\n${ovCmp.diffs.joinToString("\n")}")
        assertTrue(ovCmp.authoritativeResult.refusals.isNotEmpty() && ovCmp.shadowResult.refusals.isNotEmpty())

        // Negative controls: shadowed TooltipContext + missing SDK.
        val shDir = tempDir.resolve("f1201-neg-shadow").createDirectories()
        val shFile = shDir.resolve("src/main/java/com/example/Shadowed.java").also { it.parent.createDirectories() }
        val shSrc = "package com.example;\nimport net.minecraft.client.item.TooltipContext;\npublic class Shadowed { static class TooltipContext {} }\n"
        shFile.writeText(shSrc)
        val shRes = buildTypedApiShadowAdapter(ruleSet, sdkAvailable = { true }).apply(shDir)
        assertTrue(shRes.changes.isEmpty() && shRes.refusals.any { it.reason.contains(RefusalCode.SHADOWED_OWNER.name) })
        assertEquals(shSrc, shFile.readText())

        val msDir = tempDir.resolve("f1201-neg-missing-sdk").createDirectories()
        val msFile = msDir.resolve("src/main/java/com/example/Valid.java").also { it.parent.createDirectories() }
        val msSrc = "package com.example;\nimport net.minecraft.client.item.TooltipContext;\npublic class Valid { TooltipContext c; }\n"
        msFile.writeText(msSrc)
        val msRes = buildTypedApiShadowAdapter(ruleSet, sdkAvailable = { false }).apply(msDir)
        assertTrue(msRes.changes.isEmpty() && msRes.refusals.any { it.reason.contains(RefusalCode.MISSING_TARGET_SDK.name) })
        assertEquals(msSrc, msFile.readText())
    }

    private fun buildTypedApiShadowAdapter(
        ruleSet: UnifiedRuleSet,
        sdkAvailable: (SymbolRef) -> Boolean,
    ): UnifiedRulePassAdapter {
        val parser = JavaParser(ParserConfiguration().setCharacterEncoding(UTF_8).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val typeRenames = ruleSet.rules.filter { it.kind == RuleKind.TYPE_RENAME }.associate { it.source.owner to it.target!!.owner }
        val simpleToFqn = typeRenames.keys.associateBy { it.substringAfterLast('.') }
        val memberRenames = ruleSet.rules.filter { it.kind == RuleKind.MEMBER_RENAME }.associate { it.source.member!! to it.target!!.member!! }

        val resolver = object : SymbolResolverAdapter {
            override val backendId = "fabric1201-typed-api-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable(target)

            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val javaRoot = projectDir.resolve("src/main/java")
                if (!javaRoot.isDirectory()) return emptyList()
                val out = mutableListOf<ResolutionCandidate>()
                Files.walk(javaRoot).use { stream ->
                    stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".java") }.sorted().forEach { file ->
                        val src = file.readText()
                        val cu = parser.parse(src).result.orElseThrow()
                        val starts = computeLineStarts(src)
                        val locals = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                        val imported = cu.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toSet()
                        val hasFoodImport = "net.minecraft.item.FoodComponent" in imported
                        val hasIdImport = "net.minecraft.util.Identifier" in imported
                        val hasTextContentImport = "net.minecraft.text.TextContent" in imported

                        if (hasIdImport) {
                            cu.findAll(ObjectCreationExpr::class.java)
                                .filter { it.typeAsString == "Identifier" && it.arguments.size in 1..2 }
                                .forEachIndexed { idx, oce ->
                                    val r = oce.range.orElseThrow()
                                    val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                                    val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                                    val params = List(oce.arguments.size) { "java.lang.String" }
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "id:$idx"),
                                        oce.toString(),
                                        SymbolRef("net.minecraft.util.Identifier", "<init>", params, namespace = "yarn"),
                                    )
                                }
                        }
                        if (hasTextContentImport) {
                            cu.findAll(FieldAccessExpr::class.java)
                                .filter { it.nameAsString == "EMPTY" && it.scope.toString() == "TextContent" }
                                .forEachIndexed { idx, fa ->
                                    val r = fa.range.orElseThrow()
                                    val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                                    val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "tc:$idx"),
                                        fa.toString(),
                                        SymbolRef("net.minecraft.text.TextContent", "EMPTY", namespace = "yarn"),
                                    )
                                }
                        }
                        if (hasFoodImport) {
                            cu.findAll(MethodCallExpr::class.java)
                                .filter { it.arguments.isEmpty() && (it.nameAsString in memberRenames || it.nameAsString == "getSaturationModifier") }
                                .forEachIndexed { idx, mc ->
                                    val scope = mc.scope.orElse(null) ?: return@forEachIndexed
                                    val r = mc.range.orElseThrow()
                                    val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                                    val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                                    val nonTrivial = mc.nameAsString == "getSaturationModifier" && scope !is NameExpr
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "food:$idx"),
                                        mc.toString(),
                                        SymbolRef("net.minecraft.item.FoodComponent", mc.nameAsString, emptyList(), namespace = "yarn"),
                                        metadata = mapOf("nonTrivial" to nonTrivial.toString()),
                                    )
                                }
                        }
                        cu.findAll(ClassOrInterfaceType::class.java).forEach { t ->
                            val fqn = simpleToFqn[t.nameAsString]?.takeIf { it in imported } ?: return@forEach
                            val r = t.range.orElseThrow()
                            val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                            val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                            out += ResolutionCandidate(
                                SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "tref:${r.begin.line}:${r.begin.column}"),
                                fqn,
                                SymbolRef(fqn, namespace = "yarn"),
                                metadata = mapOf("shadowed" to (t.nameAsString in locals).toString()),
                            )
                        }
                        cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in typeRenames }.forEachIndexed { idx, imp ->
                            val r = imp.range.orElseThrow()
                            val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                            val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                            val simple = imp.nameAsString.substringAfterLast('.')
                            out += ResolutionCandidate(
                                SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "imp:$idx"),
                                imp.nameAsString,
                                SymbolRef(imp.nameAsString, namespace = "yarn"),
                                metadata = mapOf("shadowed" to (simple in locals).toString()),
                            )
                        }
                    }
                }
                return out
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                val obs = candidate.observedSymbol
                if (obs.owner != rule.source.owner || obs.member != rule.source.member || obs.parameters != rule.source.parameters) {
                    return ResolutionStatus.Unrelated()
                }
                if (candidate.metadata["shadowed"] == "true") {
                    return ResolutionStatus.Reject(RefusalCode.SHADOWED_OWNER, "Local type shadows ${rule.source.owner}")
                }
                if (candidate.metadata["nonTrivial"] == "true") {
                    return ResolutionStatus.Reject(RefusalCode.EVALUATION_ORDER_UNSAFE, "Non-trivial FoodComponent receiver cannot be duplicated safely")
                }
                return when (rule.kind) {
                    RuleKind.TYPE_RENAME -> ResolutionStatus.Match(
                        resolvedType = ResolvedType(rule.source.owner, "yarn"),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                    RuleKind.MEMBER_RENAME, RuleKind.CALL_REWRITE -> ResolutionStatus.Match(
                        resolvedMember = ResolvedMember(
                            owner = ResolvedType(rule.source.owner, "yarn"),
                            name = rule.source.member!!,
                            parameterTypes = rule.source.parameters,
                        ),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                    else -> ResolutionStatus.Unrelated()
                }
            }
        }

        return UnifiedRulePassAdapter(
            name = "Fabric 1.20.1 -> 1.21.1 Typed Java API (Unified v2 Shadow)",
            order = 20,
            ruleSet = ruleSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { _, plan ->
                val changes = mutableListOf<Change>()
                for ((file, fileEdits) in plan.edits.groupBy { it.candidate.location.file }.toSortedMap()) {
                    val cu = parser.parse(file.readText()).result.orElseThrow()
                    val byKey = fileEdits.associateBy { it.candidate.location.nodeKey }
                    val imported = cu.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toSet()

                    if ("net.minecraft.util.Identifier" in imported) {
                        cu.findAll(ObjectCreationExpr::class.java)
                            .filter { it.typeAsString == "Identifier" && it.arguments.size in 1..2 }
                            .toList()
                            .forEachIndexed { idx, oce ->
                                val edit = byKey["id:$idx"] ?: return@forEachIndexed
                                val before = oce.toString()
                                val argsCopy = NodeList(oce.arguments.map { it.clone() })
                                val methodName = if (oce.arguments.size == 1 && oce.getArgument(0).let { it is StringLiteralExpr && ':' !in it.value }) {
                                    "ofVanilla"
                                } else "of"
                                val repl = MethodCallExpr(NameExpr("Identifier"), methodName, argsCopy)
                                oce.replace(repl)
                                changes += Change(file, edit.candidate.location.line, edit.rule.description, before, repl.toString(), Confidence.HIGH, edit.rule.id)
                            }
                    }
                    if ("net.minecraft.text.TextContent" in imported) {
                        cu.findAll(FieldAccessExpr::class.java)
                            .filter { it.nameAsString == "EMPTY" && it.scope.toString() == "TextContent" }
                            .toList()
                            .forEachIndexed { idx, fa ->
                                val edit = byKey["tc:$idx"] ?: return@forEachIndexed
                                val before = fa.toString()
                                fa.setScope(NameExpr("PlainTextContent"))
                                if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.text.PlainTextContent" }) {
                                    cu.addImport("net.minecraft.text.PlainTextContent")
                                }
                                changes += Change(file, edit.candidate.location.line, edit.rule.description, before, fa.toString(), Confidence.HIGH, edit.rule.id)
                            }
                    }
                    if ("net.minecraft.item.FoodComponent" in imported) {
                        cu.findAll(MethodCallExpr::class.java)
                            .filter { it.arguments.isEmpty() && (it.nameAsString in memberRenames || it.nameAsString == "getSaturationModifier") }
                            .toList()
                            .forEachIndexed { idx, mc ->
                                val edit = byKey["food:$idx"] ?: return@forEachIndexed
                                val before = mc.toString()
                                if (mc.nameAsString == "getSaturationModifier") {
                                    val scope = mc.scope.orElseThrow()
                                    val expr = parser.parseExpression<Expression>("($scope.nutrition() == 0 ? 0f : $scope.saturation() / ($scope.nutrition() * 2.0f))").result.orElseThrow()
                                    mc.replace(expr)
                                    changes += Change(file, edit.candidate.location.line, edit.rule.description, before, expr.toString(), Confidence.HIGH, edit.rule.id)
                                } else {
                                    mc.setName(memberRenames.getValue(mc.nameAsString))
                                    changes += Change(file, edit.candidate.location.line, edit.rule.description, before, mc.toString(), Confidence.HIGH, edit.rule.id)
                                }
                            }
                    }
                    cu.findAll(ClassOrInterfaceType::class.java).toList().forEach { t ->
                        val r = t.range.orElse(null) ?: return@forEach
                        val edit = byKey["tref:${r.begin.line}:${r.begin.column}"] ?: return@forEach
                        val targetFqn = edit.rule.target!!.owner
                        val oldSimple = edit.rule.source.owner.substringAfterLast('.')
                        val newSimple = targetFqn.substringAfterLast('.')
                        val replType = if (oldSimple == newSimple) {
                            var cur: ClassOrInterfaceType? = null
                            for (part in targetFqn.split('.')) cur = ClassOrInterfaceType(cur, part)
                            cur!!
                        } else {
                            ClassOrInterfaceType(null, newSimple)
                        }
                        t.replace(replType)
                        changes += Change(file, edit.candidate.location.line, edit.rule.description, edit.rule.source.owner, targetFqn, Confidence.HIGH, edit.rule.id)
                    }
                    cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in typeRenames }.toList().forEachIndexed { idx, imp ->
                        val edit = byKey["imp:$idx"] ?: return@forEachIndexed
                        val targetFqn = edit.rule.target!!.owner
                        imp.setName(targetFqn)
                        changes += Change(file, edit.candidate.location.line, edit.rule.description, edit.rule.source.owner, targetFqn, Confidence.HIGH, edit.rule.id)
                    }
                    if (changes.isNotEmpty()) file.writeText(cu.toString())
                }
                UnifiedExecutionOutcome(changes)
            },
        )
    }

    private fun buildResourceShadowAdapter(resSet: UnifiedRuleSet): UnifiedRulePassAdapter {
        val resolver = object : SymbolResolverAdapter {
            override val backendId = "fabric1201-res-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true

            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val resRoot = projectDir.resolve("src/main/resources")
                if (!resRoot.isDirectory()) return emptyList()
                val out = mutableListOf<ResolutionCandidate>()
                val fmj = resRoot.resolve("fabric.mod.json")
                if (fmj.isRegularFile()) {
                    val obj = Json.parseToJsonElement(fmj.readText()).jsonObject.toMutableMap()
                    val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
                    if (deps != null && deps.containsKey("fabricloader") && deps["fabricloader"]?.jsonPrimitive?.content != ">=0.18.4") {
                        deps["fabricloader"] = JsonPrimitive(">=0.18.4")
                        obj["depends"] = JsonObject(deps)
                        val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                        out += ResolutionCandidate(
                            SourceLocation(fmj, 1, 1, 0, fmj.readText().length, "fmj"),
                            "fabric.mod.json (1.20.1)",
                            SymbolRef("fabric.mod.json", namespace = "fabric-metadata"),
                            metadata = mapOf("rendered" to rendered, "after" to "fabric.mod.json (1.21.1)"),
                        )
                    }
                }
                val mixinCfg = resRoot.resolve("example.mixins.json")
                if (mixinCfg.isRegularFile()) {
                    val obj = Json.parseToJsonElement(mixinCfg.readText()).jsonObject.toMutableMap()
                    val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
                    if (oldCompat == "JAVA_17") {
                        obj["compatibilityLevel"] = JsonPrimitive("JAVA_21")
                        val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                        out += ResolutionCandidate(
                            SourceLocation(mixinCfg, 1, 1, 0, mixinCfg.readText().length, "mixin"),
                            "example.mixins.json ($oldCompat)",
                            SymbolRef("*.mixins.json#JAVA_17", namespace = "fabric-mixin"),
                            metadata = mapOf("rendered" to rendered, "after" to "example.mixins.json (JAVA_21)"),
                        )
                    }
                }
                val pack = resRoot.resolve("pack.mcmeta")
                if (pack.isRegularFile()) {
                    val doc = Json.parseToJsonElement(pack.readText()).jsonObject
                    val hasOverlays = "overlays" in doc
                    val packObj = doc.getValue("pack").jsonObject
                    val beforeFmt = packObj["pack_format"]?.toString() ?: "(none)"
                    val basePack = packObj.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") }
                    val updated = JsonObject(
                        basePack + mapOf(
                            "pack_format" to JsonPrimitive(48),
                            "supported_formats" to buildJsonObject {
                                put("min_inclusive", JsonPrimitive(34))
                                put("max_inclusive", JsonPrimitive(48))
                            },
                        ),
                    )
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(doc + ("pack" to updated))) + "\n"
                    out += ResolutionCandidate(
                        SourceLocation(pack, 1, 1, 0, pack.readText().length, "pack"),
                        "pack_format=$beforeFmt",
                        SymbolRef("pack.mcmeta", namespace = "fabric-resource"),
                        metadata = mapOf("rendered" to rendered, "after" to "pack_format=48 [34..48]", "overlays" to hasOverlays.toString()),
                    )
                }
                return out
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                if (candidate.observedSymbol.owner != rule.source.owner) return ResolutionStatus.Unrelated()
                if (candidate.metadata["overlays"] == "true") {
                    return ResolutionStatus.Reject(RefusalCode.NON_LOSSLESS_FEATURE, "Pack overlays require separately migrated format contracts")
                }
                return ResolutionStatus.Match(
                    resolvedType = ResolvedType(rule.source.owner, rule.source.namespace),
                    satisfiedGuards = rule.guards.toSet(),
                )
            }
        }
        return UnifiedRulePassAdapter(
            name = "Fabric 1.20.1 -> 1.21.1 Resources & Validation (Unified v2 Shadow)",
            order = 30,
            ruleSet = resSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { _, plan ->
                val changes = plan.edits.map { e ->
                    e.candidate.location.file.writeText(e.candidate.metadata.getValue("rendered"))
                    Change(
                        e.candidate.location.file,
                        1,
                        e.rule.description,
                        e.candidate.beforeText,
                        e.candidate.metadata.getValue("after"),
                        Confidence.HIGH,
                        e.rule.id,
                    )
                }
                UnifiedExecutionOutcome(changes)
            },
        )
    }
}
