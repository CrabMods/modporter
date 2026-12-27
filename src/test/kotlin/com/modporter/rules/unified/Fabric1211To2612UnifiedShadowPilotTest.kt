package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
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
import kotlinx.serialization.json.buildJsonArray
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
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Wave 5 non-invasive shadow-equivalence pilot for `fabric-1.21.1-to-fabric-26.1.2`.
 *
 * Loads `docs/rules/unified/fabric-1.21.1-to-fabric-26.1.2.unified-v2.json` and verifies
 * schema/reversibility integrity (including all 5 Yarn+Official convergence merges),
 * bit-exact shadow equivalence against untouched `Fabric2612YarnToOfficialPass`,
 * `Fabric2612VanillaAndFabricApiPass`, and `Fabric2612GradleAndResourcePass`,
 * and fail-closed negative controls.
 */
class Fabric1211To2612UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        private const val UNIFIED_REL = "docs/rules/unified/fabric-1.21.1-to-fabric-26.1.2.unified-v2.json"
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
    }

    private fun fabric2612Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("fabric", "1.21.1"), PlatformCoordinate("fabric", "26.1.2")),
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
    fun `unified-v2 json covers 74 rules and 5 yarn-official merges`() {
        val ruleSet = loadRuleSet()

        assertEquals("fabric-1.21.1-to-fabric-26.1.2.unified-v2", ruleSet.id)
        assertEquals("fabric-1.21.1-to-fabric-26.1.2", ruleSet.routeId)
        assertEquals("fabric@1.21.1", ruleSet.from)
        assertEquals("fabric@26.1.2", ruleSet.to)
        assertEquals("fabric1211-fabric2612", ruleSet.packId)
        assertEquals(74, ruleSet.rules.size)
        assertEquals(63, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(4, ruleSet.rules.count { it.kind == RuleKind.MEMBER_RENAME })
        assertEquals(4, ruleSet.rules.count { it.kind == RuleKind.CALL_REWRITE })
        assertEquals(2, ruleSet.rules.count { it.kind == RuleKind.METADATA_MAPPING })
        assertEquals(1, ruleSet.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val oneWayTargets = ruleSet.rules
            .filter { it.reversibility == Reversibility.ONE_WAY }
            .mapNotNull { it.target?.owner }
            .toSet()
        assertEquals(
            setOf(
                "net.minecraft.client.gui.GuiGraphicsExtractor",
                "org.joml.Matrix3x2fStack",
                "net.minecraft.world.level.gamerules.GameRules",
                "net.minecraft.server.level.progress.LevelLoadListener",
                "net.minecraft.resources.Identifier",
            ),
            oneWayTargets,
        )

        val guiMerge = ruleSet.rules.single { it.target?.owner == "net.minecraft.client.gui.GuiGraphicsExtractor" }
        assertIs<ReverseProjection.Refused>(guiMerge.projectReverse())

        val projections = ruleSet.projectReverse()
        assertEquals(62, projections.count { it is ReverseProjection.Projected })
        assertEquals(5, projections.count { it is ReverseProjection.Refused })
        assertEquals(7, projections.count { it is ReverseProjection.PairedRequired })
    }

    private fun stagedFullPipelineAdapter(targetPassName: String, preserveBuildGradle: Boolean = false): com.modporter.core.pipeline.Pass {
        val livePasses = RulePacks.create("fabric1211-fabric2612", fabric2612Context(), PipelineOptions(offline = true))
        val targetPass = livePasses.single { it.name == targetPassName }
        return object : com.modporter.core.pipeline.Pass by targetPass {
            override fun apply(projectDir: Path): com.modporter.core.pipeline.PassResult {
                val buildGradle = projectDir.resolve("build.gradle")
                val origBuild = if (preserveBuildGradle && buildGradle.isRegularFile()) buildGradle.readText() else null
                val result = com.modporter.core.pipeline.Pipeline(livePasses).run(projectDir)
                if (origBuild != null) buildGradle.writeText(origBuild)
                val targetRes = result.passResults.single { it.passName == targetPassName }
                val extraErrors = result.passResults.filter { it.passName != targetPassName }.flatMap { it.errors }
                val extraRefusals = result.passResults.filter { it.passName != targetPassName }.flatMap { it.refusals }
                return if (extraErrors.isEmpty() && extraRefusals.isEmpty()) targetRes
                else targetRes.copy(errors = targetRes.errors + extraErrors, refusals = targetRes.refusals + extraRefusals)
            }
        }
    }

    @Test
    fun `shadow matches Fabric2612 API passes bit-exact`() {
        val ruleSet = loadRuleSet()
        val authYarnPass = stagedFullPipelineAdapter("Fabric 1.21.1 Yarn -> Official Normalization", preserveBuildGradle = true)
        val authApiPass = stagedFullPipelineAdapter("Fabric 1.21.1 -> 26.1.2 Vanilla & Fabric API", preserveBuildGradle = true)

        // 1. Yarn -> Official normalization bit-exact shadow check.
        val yarnFiles = mapOf(
            "build.gradle" to "dependencies { mappings \"net.fabricmc:yarn:1.21.1+build.3:v2\" }\n",
            "src/main/resources/fabric.mod.json" to "{\"schemaVersion\": 1, \"id\": \"example\", \"version\": \"1.0.0\"}\n",
            "src/main/java/com/example/YarnSample.java" to """
                package com.example;

                import net.minecraft.item.tooltip.TooltipType;
                import net.minecraft.text.Text;

                public class YarnSample {
                    public Text label(TooltipType flag, Text input) {
                        return flag != null ? input : null;
                    }
                }
            """.trimIndent() + "\n",
        )
        val (yAuth, yShadow) = seedPair("f2612-yarn", yarnFiles)
        val yCmp = UnifiedRuleShadowComparator.compareApply(authYarnPass, buildYarnShadowAdapter(ruleSet), yAuth, yShadow)
        assertTrue(yCmp.equivalent, "Fabric 26.1.2 Yarn shadow drift:\n${yCmp.diffs.joinToString("\n")}")
        val yOut = yShadow.resolve("src/main/java/com/example/YarnSample.java").readText()
        assertTrue("import net.minecraft.network.chat.Component;" in yOut)
        assertTrue("import net.minecraft.world.item.TooltipFlag;" in yOut)
        assertTrue("public Component label(TooltipFlag flag, Component input)" in yOut)

        // 2. Official 1.21.1 -> 26.1.2 Vanilla & Fabric API bit-exact shadow check.
        val offFiles = mapOf(
            "build.gradle" to "dependencies { mappings loom.officialMojangMappings() }\n",
            "src/main/resources/fabric.mod.json" to "{\"schemaVersion\": 1, \"id\": \"example\", \"version\": \"1.0.0\"}\n",
            "src/main/java/com/example/IdsSample.java" to """
                package com.example;

                import net.minecraft.resources.ResourceLocation;

                public class IdsSample {
                    public ResourceLocation a() {
                        return ResourceLocation.of("example", "icon");
                    }

                    public ResourceLocation b() {
                        return ResourceLocation.of("example:other");
                    }
                }
            """.trimIndent() + "\n",
            "src/main/java/com/example/PayloadSample.java" to """
                package com.example;

                import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

                public class PayloadSample {
                    public Object channel() {
                        return PayloadTypeRegistry.playS2C();
                    }
                }
            """.trimIndent() + "\n",
            "src/main/java/com/example/ConfigSample.java" to """
                package com.example;

                import me.shedaniel.autoconfig.AutoConfig;

                public class ConfigSample {
                    public Object screen(Class<?> cfg, Object parent) {
                        return AutoConfig.getConfigScreen(cfg, parent);
                    }
                }
            """.trimIndent() + "\n",
            "src/main/java/com/example/StackKeep.java" to """
                package com.example;

                import java.util.Stack;

                public class StackKeep {
                    public String top(Stack<String> s) {
                        return s.pop();
                    }
                }
            """.trimIndent() + "\n",
        )
        val (oAuth, oShadow) = seedPair("f2612-api", offFiles)
        val oCmp = UnifiedRuleShadowComparator.compareApply(authApiPass, buildVanillaApiShadowAdapter(ruleSet, sdkAvailable = { true }), oAuth, oShadow)
        assertTrue(oCmp.equivalent, "Fabric 26.1.2 API shadow drift:\n${oCmp.diffs.joinToString("\n")}")
        assertEquals(3, oCmp.authoritativeResult.changes.size)
        assertTrue("""Identifier.fromNamespaceAndPath("example", "icon")""" in oShadow.resolve("src/main/java/com/example/IdsSample.java").readText())
        assertTrue("""Identifier.parse("example:other")""" in oShadow.resolve("src/main/java/com/example/IdsSample.java").readText())
        assertTrue("PayloadTypeRegistry.clientboundPlay()" in oShadow.resolve("src/main/java/com/example/PayloadSample.java").readText())
        assertTrue("AutoConfigClient.getConfigScreen(cfg, parent)" in oShadow.resolve("src/main/java/com/example/ConfigSample.java").readText())
        assertEquals(offFiles.getValue("src/main/java/com/example/StackKeep.java"), oShadow.resolve("src/main/java/com/example/StackKeep.java").readText())
    }

    @Test
    fun `shadow matches Fabric2612ResourcePass and negative controls`() {
        val ruleSet = loadRuleSet()
        val resSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                ruleSet.copy(
                    id = "fabric2612-res-shadow",
                    rules = ruleSet.rules.filter {
                        it.kind == RuleKind.METADATA_MAPPING || it.kind == RuleKind.RESOURCE_FORMAT
                    },
                ),
            ),
        )
        assertEquals(3, resSet.rules.size)

        val authPass = stagedFullPipelineAdapter("Fabric 1.21.1 -> 26.1.2 Gradle & Resources")
        val resShadow = buildResourceShadowAdapter(resSet)

        val resFiles = mapOf(
            "build.gradle" to "// fabric resource fixture\n",
            "src/main/resources/fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "example",
                  "version": "1.0.0",
                  "mixins": [
                    "example.mixins.json"
                  ],
                  "depends": {
                    "fabricloader": ">=0.16.0",
                    "minecraft": "~1.21.1",
                    "java": ">=21"
                  }
                }
            """.trimIndent() + "\n",
            "src/main/resources/example.mixins.json" to """
                {
                  "required": true,
                  "package": "com.example.mixin",
                  "compatibilityLevel": "JAVA_21",
                  "mixins": []
                }
            """.trimIndent() + "\n",
            "src/main/resources/pack.mcmeta" to """
                {
                  "pack": {
                    "description": "Example",
                    "pack_format": 48
                  }
                }
            """.trimIndent() + "\n",
            "src/main/resources/assets/example/lang/en_us.json" to "{}\n",
            "src/main/resources/data/example/tags/item/keep.json" to "{\"values\":[]}\n",
        )
        val (authDir, shadowDir) = seedPair("f2612-res-pos", resFiles)
        val cmp = UnifiedRuleShadowComparator.compareApply(authPass, resShadow, authDir, shadowDir)
        assertTrue(cmp.equivalent, "Fabric 26.1.2 Resource shadow drift:\n${cmp.diffs.joinToString("\n")}")
        assertEquals(3, cmp.authoritativeResult.changes.size)
        val fmjOut = shadowDir.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(">=0.19.5" in fmjOut && "~26.1.2" in fmjOut && ">=25" in fmjOut)
        assertTrue("JAVA_25" in shadowDir.resolve("src/main/resources/example.mixins.json").readText())
        assertTrue("min_format" in shadowDir.resolve("src/main/resources/pack.mcmeta").readText())

        // Refusal parity on pack.mcmeta overlays.
        val overlayFiles = mapOf(
            "build.gradle" to "// fabric resource fixture\n",
            "src/main/resources/fabric.mod.json" to "{\"schemaVersion\": 1, \"id\": \"example\", \"version\": \"1.0.0\"}\n",
            "src/main/resources/pack.mcmeta" to "{\"pack\":{\"description\":\"Example\",\"pack_format\":48},\"overlays\":{\"entries\":[]}}\n",
        )
        val (ovAuth, ovShadow) = seedPair("f2612-res-overlay", overlayFiles)
        val ovCmp = UnifiedRuleShadowComparator.compareApply(authPass, resShadow, ovAuth, ovShadow)
        assertTrue(ovCmp.equivalent, "Fabric 26.1.2 overlay refusal drift:\n${ovCmp.diffs.joinToString("\n")}")
        assertTrue(ovCmp.authoritativeResult.refusals.isNotEmpty() && ovCmp.shadowResult.refusals.isNotEmpty())

        // Negative controls: shadowed ResourceLocation + missing target SDK.
        val shDir = tempDir.resolve("f2612-neg-shadow").createDirectories()
        val shFile = shDir.resolve("src/main/java/com/example/Shadowed.java").also { it.parent.createDirectories() }
        val shSrc = "package com.example;\nimport net.minecraft.resources.ResourceLocation;\npublic class Shadowed { static class ResourceLocation {} }\n"
        shFile.writeText(shSrc)
        val shRes = buildVanillaApiShadowAdapter(ruleSet, sdkAvailable = { true }).apply(shDir)
        assertTrue(shRes.changes.isEmpty() && shRes.refusals.any { it.reason.contains(RefusalCode.SHADOWED_OWNER.name) })
        assertEquals(shSrc, shFile.readText())

        val msDir = tempDir.resolve("f2612-neg-missing-sdk").createDirectories()
        val msFile = msDir.resolve("src/main/java/com/example/Missing.java").also { it.parent.createDirectories() }
        val msSrc = "package com.example;\nimport net.minecraft.resources.ResourceLocation;\npublic class Missing { ResourceLocation id; }\n"
        msFile.writeText(msSrc)
        val msRes = buildVanillaApiShadowAdapter(ruleSet, sdkAvailable = { false }).apply(msDir)
        assertTrue(msRes.changes.isEmpty() && msRes.refusals.any { it.reason.contains(RefusalCode.MISSING_TARGET_SDK.name) })
        assertEquals(msSrc, msFile.readText())
    }

    private fun buildYarnShadowAdapter(ruleSet: UnifiedRuleSet): UnifiedRulePassAdapter {
        val parser = JavaParser(ParserConfiguration().setCharacterEncoding(UTF_8).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val typeMap = ruleSet.rules
            .filter { it.kind == RuleKind.TYPE_RENAME && it.reversibility == Reversibility.GUARDED }
            .associate { it.source.owner to it.target!!.owner }
        val resolver = object : SymbolResolverAdapter {
            override val backendId = "fabric2612-yarn-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val javaRoot = projectDir.resolve("src/main/java")
                if (!javaRoot.isDirectory()) return emptyList()
                val out = mutableListOf<ResolutionCandidate>()
                Files.walk(javaRoot).use { stream ->
                    stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".java") }.sorted().forEach { file ->
                        val src = file.readText()
                        val cu = parser.parse(src).result.orElseThrow()
                        val firstHit = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString in typeMap } ?: return@forEach
                        out += ResolutionCandidate(
                            SourceLocation(file, 1, 1, 0, src.length, "yarn-file"),
                            "Yarn 1.21.1",
                            SymbolRef(firstHit.nameAsString, namespace = "fabric-1.21.1"),
                        )
                    }
                }
                return out
            }
            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                if (rule.kind == RuleKind.TYPE_RENAME && candidate.observedSymbol.owner == rule.source.owner) {
                    ResolutionStatus.Match(
                        resolvedType = ResolvedType(rule.source.owner, "fabric-1.21.1"),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                } else ResolutionStatus.Unrelated()
        }
        return UnifiedRulePassAdapter(
            name = "Fabric 1.21.1 Yarn -> Official Normalization (Unified v2 Shadow)",
            order = 10,
            ruleSet = ruleSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { _, plan ->
                val changes = plan.edits.map { edit ->
                    val file = edit.candidate.location.file
                    val cu = parser.parse(file.readText()).result.orElseThrow()
                    val simpleRenames = mutableMapOf<String, String>()
                    for (imp in cu.imports.toList()) {
                        if (imp.isStatic || imp.isAsterisk) continue
                        val target = typeMap[imp.nameAsString] ?: continue
                        simpleRenames[imp.nameAsString.substringAfterLast('.')] = target.substringAfterLast('.')
                        imp.setName(target)
                    }
                    cu.findAll(ClassOrInterfaceType::class.java).forEach { t ->
                        simpleRenames[t.nameAsString]?.let { t.setName(it) }
                    }
                    file.writeText(cu.toString())
                    Change(file, 1, "Normalize Yarn 1.21.1 symbols to Official 1.21.1", "Yarn 1.21.1", "Official 1.21.1", Confidence.HIGH, edit.rule.id)
                }
                UnifiedExecutionOutcome(changes)
            },
        )
    }

    private fun buildVanillaApiShadowAdapter(
        ruleSet: UnifiedRuleSet,
        sdkAvailable: (SymbolRef) -> Boolean,
    ): UnifiedRulePassAdapter {
        val parser = JavaParser(ParserConfiguration().setCharacterEncoding(UTF_8).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val resolver = object : SymbolResolverAdapter {
            override val backendId = "fabric2612-vanilla-api-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable(target)

            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val javaRoot = projectDir.resolve("src/main/java")
                if (!javaRoot.isDirectory()) return emptyList()
                val out = mutableListOf<ResolutionCandidate>()
                Files.walk(javaRoot).use { stream ->
                    stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".java") }.sorted().forEach { file ->
                        val src = file.readText()
                        val cu = parser.parse(src).result.orElseThrow()
                        val locals = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                        val imported = cu.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toSet()
                        when {
                            "net.minecraft.resources.ResourceLocation" in imported -> {
                                out += ResolutionCandidate(
                                    SourceLocation(file, 1, 1, 0, src.length, "rl-file"),
                                    file.fileName.toString(),
                                    SymbolRef("net.minecraft.resources.ResourceLocation", namespace = "fabric-1.21.1"),
                                    metadata = mapOf(
                                        "mode" to "rl",
                                        "after" to "fabric.h2.resource-location-to-identifier",
                                        "shadowed" to ("ResourceLocation" in locals).toString(),
                                    ),
                                )
                            }
                            "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry" in imported &&
                                cu.findAll(MethodCallExpr::class.java).any { it.nameAsString == "playS2C" } -> {
                                out += ResolutionCandidate(
                                    SourceLocation(file, 1, 1, 0, src.length, "payload-file"),
                                    file.fileName.toString(),
                                    SymbolRef("net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry", "playS2C", emptyList(), namespace = "fabric-1.21.1"),
                                    metadata = mapOf("mode" to "payload", "after" to "fabric.h2.payload-type-registry"),
                                )
                            }
                            "me.shedaniel.autoconfig.AutoConfig" in imported &&
                                cu.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getConfigScreen" } -> {
                                out += ResolutionCandidate(
                                    SourceLocation(file, 1, 1, 0, src.length, "autoconfig-file"),
                                    file.fileName.toString(),
                                    SymbolRef("me.shedaniel.autoconfig.AutoConfig", "getConfigScreen", namespace = "fabric-1.21.1"),
                                    metadata = mapOf("mode" to "autoconfig", "after" to "fabric.h2.cloth-autoconfig-client"),
                                )
                            }
                        }
                    }
                }
                return out
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                val obs = candidate.observedSymbol
                val matched = rule.allSources.any { s ->
                    s.owner == obs.owner && s.member == obs.member && s.parameters == obs.parameters
                }
                if (!matched) return ResolutionStatus.Unrelated()
                if (candidate.metadata["shadowed"] == "true") {
                    return ResolutionStatus.Reject(RefusalCode.SHADOWED_OWNER, "Local type shadows ${obs.owner}")
                }
                return when (rule.kind) {
                    RuleKind.TYPE_RENAME -> ResolutionStatus.Match(
                        resolvedType = ResolvedType(obs.owner, "fabric-1.21.1"),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                    RuleKind.MEMBER_RENAME, RuleKind.CALL_REWRITE -> ResolutionStatus.Match(
                        resolvedMember = ResolvedMember(
                            owner = ResolvedType(obs.owner, "fabric-1.21.1"),
                            name = obs.member!!,
                            parameterTypes = obs.parameters,
                        ),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                    else -> ResolutionStatus.Unrelated()
                }
            }
        }

        return UnifiedRulePassAdapter(
            name = "Fabric 1.21.1 -> 26.1.2 Vanilla & Fabric API (Unified v2 Shadow)",
            order = 20,
            ruleSet = ruleSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { _, plan ->
                val changes = plan.edits.map { edit ->
                    val file = edit.candidate.location.file
                    val cu = parser.parse(file.readText()).result.orElseThrow()
                    when (edit.candidate.metadata.getValue("mode")) {
                        "rl" -> {
                            cu.findAll(MethodCallExpr::class.java)
                                .filter { it.nameAsString == "of" && it.scope.map { s -> s.toString() == "ResourceLocation" }.orElse(false) }
                                .forEach { mc ->
                                    mc.setScope(NameExpr("Identifier"))
                                    mc.setName(if (mc.arguments.size == 2) "fromNamespaceAndPath" else "parse")
                                }
                            cu.findAll(ClassOrInterfaceType::class.java)
                                .filter { it.nameAsString == "ResourceLocation" }
                                .forEach { it.setName("Identifier") }
                            cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.resources.ResourceLocation" }
                                .forEach { it.setName("net.minecraft.resources.Identifier") }
                        }
                        "payload" -> {
                            cu.findAll(MethodCallExpr::class.java)
                                .filter { it.nameAsString == "playS2C" && it.arguments.isEmpty() }
                                .forEach { it.setName("clientboundPlay") }
                        }
                        "autoconfig" -> {
                            cu.findAll(MethodCallExpr::class.java)
                                .filter { it.nameAsString == "getConfigScreen" }
                                .forEach { it.setScope(NameExpr("AutoConfigClient")) }
                            if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == "me.shedaniel.autoconfig.AutoConfigClient" }) {
                                cu.addImport("me.shedaniel.autoconfig.AutoConfigClient")
                            }
                        }
                    }
                    file.writeText(cu.toString())
                    Change(
                        file,
                        1,
                        edit.rule.description,
                        edit.candidate.beforeText,
                        edit.candidate.metadata.getValue("after"),
                        Confidence.HIGH,
                        edit.rule.id,
                    )
                }
                UnifiedExecutionOutcome(changes)
            },
        )
    }

    private fun buildResourceShadowAdapter(resSet: UnifiedRuleSet): UnifiedRulePassAdapter {
        val resolver = object : SymbolResolverAdapter {
            override val backendId = "fabric2612-res-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true

            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val resRoot = projectDir.resolve("src/main/resources")
                if (!resRoot.isDirectory()) return emptyList()
                val out = mutableListOf<ResolutionCandidate>()
                val fmj = resRoot.resolve("fabric.mod.json")
                if (fmj.isRegularFile()) {
                    val obj = Json.parseToJsonElement(fmj.readText()).jsonObject.toMutableMap()
                    val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
                    if (deps != null) {
                        var changed = false
                        if (deps.containsKey("fabricloader") && deps["fabricloader"]?.jsonPrimitive?.content != ">=0.19.5") {
                            deps["fabricloader"] = JsonPrimitive(">=0.19.5")
                            changed = true
                        }
                        if (deps["minecraft"]?.jsonPrimitive?.content == "~1.21.1") {
                            deps["minecraft"] = JsonPrimitive("~26.1.2")
                            changed = true
                        }
                        if (deps["java"]?.jsonPrimitive?.content == ">=21") {
                            deps["java"] = JsonPrimitive(">=25")
                            changed = true
                        }
                        if (changed) {
                            obj["depends"] = JsonObject(deps)
                            val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                            out += ResolutionCandidate(
                                SourceLocation(fmj, 1, 1, 0, fmj.readText().length, "fmj"),
                                "fabric.mod.json (1.21.1)",
                                SymbolRef("fabric.mod.json", namespace = "fabric-metadata"),
                                metadata = mapOf("rendered" to rendered, "after" to "fabric.mod.json (26.1.2)"),
                            )
                        }
                    }
                }
                val mixinCfg = resRoot.resolve("example.mixins.json")
                if (mixinCfg.isRegularFile()) {
                    val obj = Json.parseToJsonElement(mixinCfg.readText()).jsonObject.toMutableMap()
                    if (obj["compatibilityLevel"]?.jsonPrimitive?.content != "JAVA_25") {
                        obj["compatibilityLevel"] = JsonPrimitive("JAVA_25")
                        val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                        out += ResolutionCandidate(
                            SourceLocation(mixinCfg, 1, 1, 0, mixinCfg.readText().length, "mixin"),
                            "example.mixins.json",
                            SymbolRef("*.mixins.json#JAVA_21", namespace = "fabric-mixin"),
                            metadata = mapOf("rendered" to rendered, "after" to "JAVA_25"),
                        )
                    }
                }
                val pack = resRoot.resolve("pack.mcmeta")
                if (pack.isRegularFile()) {
                    val doc = Json.parseToJsonElement(pack.readText()).jsonObject
                    val hasOverlays = "overlays" in doc
                    val packObj = doc.getValue("pack").jsonObject
                    val minFmt = buildJsonArray { add(JsonPrimitive(84)); add(JsonPrimitive(0)) }
                    val maxFmt = buildJsonArray { add(JsonPrimitive(101)); add(JsonPrimitive(1)) }
                    val migratedPack = JsonObject(
                        packObj.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") } +
                            mapOf("min_format" to minFmt, "max_format" to maxFmt),
                    )
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(doc + ("pack" to migratedPack))) + "\n"
                    out += ResolutionCandidate(
                        SourceLocation(pack, 1, 1, 0, pack.readText().length, "pack"),
                        "pack.mcmeta (1.21.1)",
                        SymbolRef("pack.mcmeta", namespace = "fabric-resource"),
                        metadata = mapOf("rendered" to rendered, "after" to "min_format=$minFmt max_format=$maxFmt", "overlays" to hasOverlays.toString()),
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
            name = "Fabric 1.21.1 -> 26.1.2 Gradle & Resources (Unified v2 Shadow)",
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
