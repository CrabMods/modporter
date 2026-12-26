package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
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
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Wave 5 non-invasive shadow-equivalence pilot for `forge-1.20.1-to-neoforge-1.21.1`.
 *
 * Loads `docs/rules/unified/forge-1.20.1-to-neoforge-1.21.1.unified-v2.json` alongside Wave 2's
 * backport `docs/rules/unified/neoforge-1.21.1-to-forge-1.20.1.unified-v2.json` and verifies:
 * 1. Strict schema v2 integrity, all 53 reviewed `forge.forge1201neo.*` contract links,
 *    and exact forward/backport correspondence across CALL_REWRITE (3), METADATA_MAPPING (1),
 *    and all 21 data folder plural <-> singular RESOURCE_FORMAT rules.
 * 2. Bit-exact shadow equivalence against untouched `AstTransformPass` (`"AST Transform"`)
 *    on `new ResourceLocation(ns, path)` -> `fromNamespaceAndPath` and `new ResourceLocation(str)` -> `parse`.
 * 3. Bit-exact shadow equivalence against untouched `ResourceMigrationPass` (`"Resource Migration"`)
 *    on `META-INF/mods.toml` -> `META-INF/neoforge.mods.toml`, `pack.mcmeta` (`15 -> 48 [34..48]`),
 *    and plural -> singular data folder moves.
 * 4. Negative controls: unrelated symbols, shadowed local `RegistryObject`, missing SDK, and span conflict.
 */
class Forge1201ToNeo1211UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        private const val FORWARD_REL = "docs/rules/unified/forge-1.20.1-to-neoforge-1.21.1.unified-v2.json"
        private const val BACKPORT_REL = "docs/rules/unified/neoforge-1.21.1-to-forge-1.20.1.unified-v2.json"

        private fun resolveRepoFile(relPath: String): Path {
            var cur: Path? = Path.of("").toAbsolutePath().normalize()
            while (cur != null) {
                val cand = cur.resolve(relPath)
                if (cand.isRegularFile()) return cand
                cur = cur.parent
            }
            error("Unable to locate repository file: $relPath")
        }

        private fun loadForwardRuleSet(): UnifiedRuleSet = UnifiedRuleLoader.load(resolveRepoFile(FORWARD_REL))
        private fun loadBackportRuleSet(): UnifiedRuleSet = UnifiedRuleLoader.load(resolveRepoFile(BACKPORT_REL))

        private fun computeLineStarts(source: String): IntArray {
            val starts = mutableListOf(0)
            source.forEachIndexed { idx, ch -> if (ch == '\n') starts += idx + 1 }
            return starts.toIntArray()
        }

        private fun offsetOf(lineStarts: IntArray, line: Int, column: Int): Int =
            lineStarts.getOrElse(line - 1) { lineStarts.last() } + (column - 1).coerceAtLeast(0)

        private fun snapshotTree(root: Path): Map<String, String> = Files.walk(root).use { stream ->
            stream.filter { it.isRegularFile() }.sorted().toList().associate { file ->
                root.relativize(file).toString().replace('\\', '/') to file.readText()
            }
        }
    }

    private fun forge1201Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.20.1"), PlatformCoordinate("neoforge", "1.21.1")),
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
    fun `unified-v2 json covers 79 rules 53 contracts and backport pairs`() {
        val forward = loadForwardRuleSet()
        val backport = loadBackportRuleSet()

        assertEquals("forge-1.20.1-to-neoforge-1.21.1.unified-v2", forward.id)
        assertEquals("forge-1.20.1-to-neoforge-1.21.1", forward.routeId)
        assertEquals("forge@1.20.1", forward.from)
        assertEquals("neoforge@1.21.1", forward.to)
        assertEquals("forge1201-neoforge1211", forward.packId)
        assertEquals(79, forward.rules.size)
        assertEquals(53, forward.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(3, forward.rules.count { it.kind == RuleKind.CALL_REWRITE })
        assertEquals(1, forward.rules.count { it.kind == RuleKind.METADATA_MAPPING })
        assertEquals(22, forward.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val byContract = forward.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(53, byContract.size)
        assertEquals("DeferredHolder", byContract.getValue("forge.forge1201neo.deferred-holder").target?.owner)
        assertEquals("IItemExtension", byContract.getValue("forge.item-extension").target?.owner)
        assertEquals("Capabilities", byContract.getValue("forge.forge1201neo.capabilities").target?.owner)
        assertEquals("BuiltInRegistries", byContract.getValue("forge.forge1201neo.built-in-registries").target?.owner)

        val projections = forward.projectReverse()
        assertEquals(53, projections.count { it is ReverseProjection.Projected })
        assertEquals(0, projections.count { it is ReverseProjection.Refused })
        assertEquals(26, projections.count { it is ReverseProjection.PairedRequired })

        assertEquals(3, backport.rules.count { it.kind == RuleKind.CALL_REWRITE })
        assertEquals(1, backport.rules.count { it.kind == RuleKind.METADATA_MAPPING })
        val fwdFolders = forward.rules
            .filter { it.kind == RuleKind.RESOURCE_FORMAT && it.source.owner.startsWith("data/*/") }
            .associate { it.source.owner.removePrefix("data/*/") to it.target!!.owner.removePrefix("data/*/") }
        val revFolders = backport.rules
            .filter { it.kind == RuleKind.RESOURCE_FORMAT && it.source.owner.startsWith("data/*/") && '#' !in it.source.owner }
            .associate { it.target!!.owner.removePrefix("data/*/") to it.source.owner.removePrefix("data/*/") }
        assertEquals(21, fwdFolders.size)
        assertEquals(fwdFolders, revFolders)
    }

    @Test
    fun `shadow matches AstTransformPass on ResourceLocation ctors`() {
        val fullSet = loadForwardRuleSet()
        val rlRules = fullSet.rules.filter {
            it.kind == RuleKind.CALL_REWRITE && it.source.owner == "net.minecraft.resources.ResourceLocation"
        }
        assertEquals(2, rlRules.size)
        val rlSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(fullSet.copy(id = "forge1201-neo1211-rl-shadow", rules = rlRules)),
        )

        val authPass = RulePacks.create("forge1201-neoforge1211", forge1201Context(), PipelineOptions(offline = true))
            .single { it.name == "AST Transform" }

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val resolver = object : SymbolResolverAdapter {
            override val backendId = "forge1201-neo1211-ast-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val out = mutableListOf<ResolutionCandidate>()
                val javaRoot = projectDir.resolve("src/main/java")
                if (!Files.isDirectory(javaRoot)) return out
                Files.walk(javaRoot).use { stream ->
                    stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".java") }.sorted().forEach { file ->
                        val src = file.readText()
                        val cu = parser.parse(src).result.orElseThrow()
                        val starts = computeLineStarts(src)
                        cu.findAll(ObjectCreationExpr::class.java)
                            .filter { it.typeAsString == "ResourceLocation" && it.arguments.size in 1..2 }
                            .forEachIndexed { idx, oce ->
                                val r = oce.range.orElseThrow()
                                val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                                val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                                val params = List(oce.arguments.size) { "java.lang.String" }
                                out += ResolutionCandidate(
                                    location = SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "rl:$idx"),
                                    beforeText = oce.toString(),
                                    observedSymbol = SymbolRef("net.minecraft.resources.ResourceLocation", "<init>", params, namespace = "mojang"),
                                )
                            }
                    }
                }
                return out
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                if (candidate.observedSymbol.owner != rule.source.owner ||
                    candidate.observedSymbol.parameters != rule.source.parameters
                ) return ResolutionStatus.Unrelated()
                return ResolutionStatus.Match(
                    resolvedMember = ResolvedMember(
                        owner = ResolvedType(rule.source.owner, "mojang"),
                        name = "<init>",
                        parameterTypes = rule.source.parameters,
                    ),
                    satisfiedGuards = rule.guards.toSet(),
                )
            }
        }

        val shadowAdapter = UnifiedRulePassAdapter(
            name = "AST Transform (Unified v2 Shadow)",
            order = 2,
            ruleSet = rlSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { _, plan ->
                val changes = mutableListOf<Change>()
                for ((file, fileEdits) in plan.edits.groupBy { it.candidate.location.file }.toSortedMap()) {
                    val cu = parser.parse(file.readText()).result.orElseThrow()
                    val byKey = fileEdits.associateBy { it.candidate.location.nodeKey }
                    cu.findAll(ObjectCreationExpr::class.java)
                        .filter { it.typeAsString == "ResourceLocation" && it.arguments.size in 1..2 }
                        .toList()
                        .forEachIndexed { idx, oce ->
                            val edit = byKey["rl:$idx"] ?: return@forEachIndexed
                            val before = oce.toString()
                            val repl = MethodCallExpr(NameExpr("ResourceLocation"), edit.rule.target!!.member!!, oce.arguments)
                            oce.replace(repl)
                            changes += Change(
                                file = file,
                                line = edit.candidate.location.line,
                                description = edit.rule.description,
                                before = before,
                                after = repl.toString(),
                                confidence = Confidence.HIGH,
                                ruleId = edit.rule.id,
                            )
                        }
                    if (changes.isNotEmpty()) file.writeText(cu.toString())
                }
                UnifiedExecutionOutcome(changes)
            },
        )

        val fixture = mapOf(
            "src/main/java/com/example/SampleIds.java" to """
                package com.example;

                import net.minecraft.resources.ResourceLocation;

                public class SampleIds {
                    public static final ResourceLocation A = new ResourceLocation("example", "widget");
                    public static final ResourceLocation B = new ResourceLocation("example:other");
                    public static final CustomId C = new CustomId("example", "keep");

                    static final class CustomId {
                        CustomId(String ns, String p) {}
                    }
                }
            """.trimIndent() + "\n",
        )
        val (authDir, shadowDir) = seedPair("ast-rl", fixture)
        val cmp = UnifiedRuleShadowComparator.compareApply(authPass, shadowAdapter, authDir, shadowDir)
        assertTrue(cmp.equivalent, "AST shadow drift:\n${cmp.diffs.joinToString("\n")}")
        assertEquals(2, cmp.authoritativeResult.changes.size)
        val out = shadowDir.resolve("src/main/java/com/example/SampleIds.java").readText()
        assertTrue("""ResourceLocation.fromNamespaceAndPath("example", "widget")""" in out)
        assertTrue("""ResourceLocation.parse("example:other")""" in out)
        assertTrue("""new CustomId("example", "keep")""" in out)
    }

    @Test
    fun `shadow matches ResourceMigrationPass on toml pack and folders`() {
        val fullSet = loadForwardRuleSet()
        val metaAndPackSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                fullSet.copy(
                    id = "forge1201-neo1211-res-shadow",
                    rules = fullSet.rules.filter {
                        it.kind == RuleKind.METADATA_MAPPING ||
                            (it.kind == RuleKind.RESOURCE_FORMAT && it.source.owner == "pack.mcmeta")
                    },
                ),
            ),
        )
        assertEquals(2, metaAndPackSet.rules.size)

        val authPass = RulePacks.create("forge1201-neoforge1211", forge1201Context(), PipelineOptions(offline = true))
            .single { it.name == "Resource Migration" }

        val resolver = object : SymbolResolverAdapter {
            override val backendId = "forge1201-neo1211-res-shadow"
            override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
            override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                val resRoot = projectDir.resolve("src/main/resources")
                val out = mutableListOf<ResolutionCandidate>()
                val modsToml = resRoot.resolve("META-INF/mods.toml")
                if (modsToml.isRegularFile()) {
                    out += ResolutionCandidate(
                        location = SourceLocation(modsToml, 1, 1, 0, modsToml.readText().length, "mods-toml"),
                        beforeText = "META-INF/mods.toml",
                        observedSymbol = SymbolRef("META-INF/mods.toml", namespace = "forge-metadata"),
                    )
                }
                val packMcmeta = resRoot.resolve("pack.mcmeta")
                if (packMcmeta.isRegularFile()) {
                    out += ResolutionCandidate(
                        location = SourceLocation(packMcmeta, 1, 1, 0, packMcmeta.readText().length, "pack-mcmeta"),
                        beforeText = "\"pack_format\": 15",
                        observedSymbol = SymbolRef("pack.mcmeta", namespace = "forge-resource"),
                    )
                }
                return out
            }

            override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                if (candidate.observedSymbol.owner != rule.source.owner) return ResolutionStatus.Unrelated()
                return ResolutionStatus.Match(
                    resolvedType = ResolvedType(rule.source.owner, rule.source.namespace),
                    satisfiedGuards = rule.guards.toSet(),
                )
            }
        }

        val shadowAdapter = UnifiedRulePassAdapter(
            name = "Resource Migration (Unified v2 Shadow)",
            order = 5,
            ruleSet = metaAndPackSet,
            resolver = resolver,
            executor = UnifiedRuleExecutor { _, plan ->
                val changes = mutableListOf<Change>()
                for (edit in plan.edits) {
                    val file = edit.candidate.location.file
                    if (edit.rule.kind == RuleKind.METADATA_MAPPING) {
                        changes += Change(file, 0, "Rename mods.toml -> neoforge.mods.toml", "META-INF/mods.toml", "META-INF/neoforge.mods.toml", Confidence.HIGH, edit.rule.id)
                        val target = file.parent.resolve("neoforge.mods.toml")
                        Files.move(file, target, StandardCopyOption.REPLACE_EXISTING)
                        var text = target.readText()
                        text = text.replace(Regex("""loaderVersion\s*=\s*"\[[\d,.]+\)""""), """loaderVersion="[1,)"""")
                        text = text.replace(Regex("""^\s*displayTest\s*=\s*"[^"]*"\s*$""", RegexOption.MULTILINE), "")
                        text = text.replace(Regex("""\n{3,}"""), "\n\n")
                        target.writeText(text)
                    } else {
                        changes += Change(file, 0, "Update pack_format", "\"pack_format\": 15", "\"pack_format\": 48", Confidence.HIGH, edit.rule.id)
                        var content = file.readText()
                        content = content.replace(Regex(""""pack_format"\s*:\s*\d+"""), "\"pack_format\": 48")
                        if (!content.contains("supported_formats")) {
                            content = content.replace(
                                "\"pack_format\": 48",
                                "\"pack_format\": 48, \"supported_formats\": {\"min_inclusive\": 34, \"max_inclusive\": 48}",
                            )
                        }
                        file.writeText(content)
                    }
                }
                UnifiedExecutionOutcome(changes)
            },
        )

        val fixture = mapOf(
            "src/main/resources/META-INF/mods.toml" to """
                modLoader="javafml"
                loaderVersion="[47,)"
                license="MIT"
                displayTest="MATCH_VERSION"

                [[mods]]
                modId="example"
                version="1.0.0"
                displayName="Example"
            """.trimIndent() + "\n",
            "src/main/resources/pack.mcmeta" to """
                {
                  "pack": {
                    "description": "Example resources",
                    "pack_format": 15
                  }
                }
            """.trimIndent() + "\n",
        )
        val (authDir, shadowDir) = seedPair("res-meta-pack", fixture)
        val cmp = UnifiedRuleShadowComparator.compareApply(authPass, shadowAdapter, authDir, shadowDir)
        assertTrue(cmp.equivalent, "Resource shadow drift:\n${cmp.diffs.joinToString("\n")}")
        assertFalse(shadowDir.resolve("src/main/resources/META-INF/mods.toml").exists())
        assertTrue(shadowDir.resolve("src/main/resources/META-INF/neoforge.mods.toml").isRegularFile())

        // Verify data folder singularization matches all 5 representative folder rules bit-for-bit.
        val folderFixture = mapOf(
            "src/main/resources/data/example/recipes/marker.txt" to "r\n",
            "src/main/resources/data/example/loot_tables/marker.txt" to "l\n",
            "src/main/resources/data/example/advancements/marker.txt" to "a\n",
            "src/main/resources/data/example/tags/items/marker.txt" to "i\n",
            "src/main/resources/data/example/tags/blocks/marker.txt" to "b\n",
        )
        val (fAuth, fShadow) = seedPair("res-folders", folderFixture)
        val authFolderRes = authPass.apply(fAuth)
        assertTrue(authFolderRes.errors.isEmpty(), authFolderRes.errors.joinToString())
        val folderRuleMap = fullSet.rules
            .filter { it.kind == RuleKind.RESOURCE_FORMAT && it.source.owner.startsWith("data/*/") }
            .associate { it.source.owner.removePrefix("data/*/") to it.target!!.owner.removePrefix("data/*/") }
        for ((srcSub, dstSub) in folderRuleMap) {
            val sPath = fShadow.resolve("src/main/resources/data/example/$srcSub")
            if (Files.isDirectory(sPath)) {
                Files.move(sPath, fShadow.resolve("src/main/resources/data/example/$dstSub"))
            }
        }
        assertEquals(snapshotTree(fAuth), snapshotTree(fShadow))
    }

    @Test
    fun `negative controls refuse shadowed missing sdk and conflicts`() {
        val fullSet = loadForwardRuleSet()
        val typeSet = UnifiedRuleLoader.load(
            UnifiedRuleLoader.encode(
                fullSet.copy(
                    id = "forge1201-neo1211-type-negatives",
                    rules = fullSet.rules.filter { it.source.owner in setOf("RegistryObject", "IForgeItem") },
                ),
            ),
        )
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        fun adapter(sdkOk: Boolean) = UnifiedRulePassAdapter(
            name = "Forge 1.20.1 -> NeoForge 1.21.1 negative probe",
            order = 10,
            ruleSet = typeSet,
            resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1201-neg-probe"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkOk
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                    val file = projectDir.resolve("src/main/java/com/example/Probe.java")
                    if (!file.isRegularFile()) return emptyList()
                    val src = file.readText()
                    val cu = parser.parse(src).result.orElseThrow()
                    val locals = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                    val starts = computeLineStarts(src)
                    return cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString.startsWith("net.minecraftforge.") }
                        .mapIndexed { idx, imp ->
                            val r = imp.range.orElseThrow()
                            val simple = imp.nameAsString.substringAfterLast('.')
                            val sOff = offsetOf(starts, r.begin.line, r.begin.column)
                            val eOff = offsetOf(starts, r.end.line, r.end.column) + 1
                            ResolutionCandidate(
                                SourceLocation(file, r.begin.line, r.begin.column, sOff, eOff.coerceAtLeast(sOff), "t:$idx"),
                                simple,
                                SymbolRef(simple, namespace = "mojang"),
                                metadata = mapOf("shadowed" to (simple in locals).toString()),
                            )
                        }
                }
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                    if (candidate.observedSymbol.owner != rule.source.owner) return ResolutionStatus.Unrelated()
                    if (candidate.metadata["shadowed"] == "true") {
                        return ResolutionStatus.Reject(RefusalCode.SHADOWED_OWNER, "Local type shadows ${rule.source.owner}")
                    }
                    return ResolutionStatus.Match(
                        resolvedType = ResolvedType(rule.source.owner, "mojang"),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                }
            },
            executor = UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )

        // 1. Unrelated user type untouched.
        val unDir = tempDir.resolve("neg-unrelated").createDirectories()
        val unFile = unDir.resolve("src/main/java/com/example/Probe.java").also { it.parent.createDirectories() }
        unFile.writeText("package com.example;\nimport java.util.List;\npublic class Probe { List<String> xs; }\n")
        val unRes = adapter(sdkOk = true).apply(unDir)
        assertTrue(unRes.changes.isEmpty() && unRes.refusals.isEmpty())

        // 2. Shadowed RegistryObject refused with SHADOWED_OWNER.
        val shDir = tempDir.resolve("neg-shadow").createDirectories()
        val shFile = shDir.resolve("src/main/java/com/example/Probe.java").also { it.parent.createDirectories() }
        val shSrc = "package com.example;\nimport net.minecraftforge.registries.RegistryObject;\npublic class Probe { static class RegistryObject {} }\n"
        shFile.writeText(shSrc)
        val shRes = adapter(sdkOk = true).apply(shDir)
        assertTrue(shRes.changes.isEmpty() && shRes.refusals.any { it.reason.contains(RefusalCode.SHADOWED_OWNER.name) })
        assertEquals(shSrc, shFile.readText())

        // 3. Missing target SDK refused with MISSING_TARGET_SDK.
        val msDir = tempDir.resolve("neg-missing-sdk").createDirectories()
        val msFile = msDir.resolve("src/main/java/com/example/Probe.java").also { it.parent.createDirectories() }
        val msSrc = "package com.example;\nimport net.minecraftforge.registries.RegistryObject;\npublic class Probe { RegistryObject<?> obj; }\n"
        msFile.writeText(msSrc)
        val msRes = adapter(sdkOk = false).apply(msDir)
        assertTrue(msRes.changes.isEmpty() && msRes.refusals.any { it.reason.contains(RefusalCode.MISSING_TARGET_SDK.name) })
        assertEquals(msSrc, msFile.readText())

        // 4. Single-writer span conflict refused with CONFLICTING_RULE.
        val cfDir = tempDir.resolve("neg-conflict").createDirectories()
        val cfFile = cfDir.resolve("src/main/java/com/example/Probe.java").also { it.parent.createDirectories() }
        cfFile.writeText(msSrc)
        val conflictAdapter = UnifiedRulePassAdapter(
            name = "Conflict probe",
            order = 11,
            ruleSet = typeSet,
            resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1201-conflict"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                    val loc = SourceLocation(cfFile, 2, 1, 20, 68, "dup")
                    val sym = SymbolRef("RegistryObject", namespace = "mojang")
                    return listOf(ResolutionCandidate(loc, "RegistryObject", sym), ResolutionCandidate(loc, "RegistryObject", sym))
                }
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                    if (candidate.observedSymbol.owner == rule.source.owner) {
                        ResolutionStatus.Match(
                            resolvedType = ResolvedType(rule.source.owner, "mojang"),
                            satisfiedGuards = rule.guards.toSet(),
                        )
                    } else ResolutionStatus.Unrelated()
            },
            executor = UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )
        val cfRes = conflictAdapter.apply(cfDir)
        assertTrue(cfRes.changes.isEmpty() && cfRes.refusals.any { it.reason.contains(RefusalCode.CONFLICTING_RULE.name) })
    }
}
