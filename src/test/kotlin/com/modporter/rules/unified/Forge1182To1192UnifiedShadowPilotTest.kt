package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.TypeDeclaration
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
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
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Wave 4 non-invasive shadow-equivalence pilot for `forge-1.18.2-to-forge-1.19.2`.
 *
 * Loads the committed additive Unified Rule IR v2 definition
 * `docs/rules/unified/forge-1.18.2-to-forge-1.19.2.unified-v2.json` and verifies:
 * 1. Strict schema v2 integrity, all 28 reviewed contract links (24 guarded + 4 one-way merges),
 *    and collision-free reverse projections.
 * 2. Bit-exact Java AST shadow equivalence against untouched `Forge1182ToForge1192TypedApiPass`
 *    (with Windows-safe synthetic SDK JARs kept outside JUnit `@TempDir`) plus zero errors
 *    from untouched `Forge1182ToForge1192ValidationPass`.
 * 3. Bit-exact resource shadow equivalence against untouched `Forge1182ToForge1192ResourcePass`
 *    for `pack.mcmeta`, `global_loot_modifiers.json`, and worldgen structure tag relocation.
 * 4. Negative controls: unrelated user symbols, forbidden surviving 1.18.2 imports,
 *    missing target SDK, shadowed local owner, and single-writer span conflict refusal.
 */
class Forge1182To1192UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        // Forge1182SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-unified-f1182-sdk-").also { it.toFile().deleteOnExit() }

        private const val UNIFIED_REL = "docs/rules/unified/forge-1.18.2-to-forge-1.19.2.unified-v2.json"
        private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }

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

        private fun sha256(path: Path): String =
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                .joinToString("") { "%02x".format(it) }

        private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
            val classesDir = srcRoot.resolve("classes").createDirectories()
            val javaFiles = sources.map { (rel, body) ->
                val p = srcRoot.resolve("src/$rel")
                p.parent.createDirectories()
                p.writeText(body)
                p
            }
            val javac = checkNotNull(ToolProvider.getSystemJavaCompiler()) {
                "JDK compiler required for synthetic Forge 1.18.2/1.19.2 SDK compilation"
            }
            javac.getStandardFileManager(null, null, UTF_8).use { fm ->
                val ok = javac.getTask(
                    null, fm, null, listOf("-d", classesDir.toString()), null, fm.getJavaFileObjectsFromPaths(javaFiles)
                ).call()
                check(ok) { "Synthetic SDK stub compilation failed for $outJar" }
            }
            outJar.parent.createDirectories()
            JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                        jar.write(Files.readAllBytes(cls))
                        jar.closeEntry()
                    }
                }
            }
            return outJar
        }

        private val sharedSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("paired-contracts-sdk").createDirectories()
            val srcJar = compileStubJar(
                dir.resolve("src-1.18.2"),
                dir.resolve("forge-1.18.2.jar"),
                mapOf(
                    "net/minecraftforge/client/event/RenderNameplateEvent.java" to "package net.minecraftforge.client.event; public class RenderNameplateEvent {}",
                    "net/minecraftforge/client/event/ColorHandlerEvent.java" to "package net.minecraftforge.client.event; public class ColorHandlerEvent {}",
                    "net/minecraftforge/client/event/ParticleFactoryRegisterEvent.java" to "package net.minecraftforge.client.event; public class ParticleFactoryRegisterEvent {}",
                    "net/minecraftforge/client/event/RenderGameOverlayEvent.java" to "package net.minecraftforge.client.event; public class RenderGameOverlayEvent {}",
                    "net/minecraftforge/client/model/ForgeModelDataManager.java" to "package net.minecraftforge.client.model; public class ForgeModelDataManager {}",
                    "net/minecraftforge/client/model/data/IModelData.java" to "package net.minecraftforge.client.model.data; public interface IModelData {}",
                    "net/minecraftforge/event/entity/EntityJoinWorldEvent.java" to "package net.minecraftforge.event.entity; public class EntityJoinWorldEvent {}",
                    "net/minecraftforge/event/entity/EntityLeaveWorldEvent.java" to "package net.minecraftforge.event.entity; public class EntityLeaveWorldEvent {}",
                    "net/minecraftforge/event/world/WorldEvent.java" to "package net.minecraftforge.event.world; public class WorldEvent {}",
                    "net/minecraftforge/fluids/FluidAttributes.java" to "package net.minecraftforge.fluids; public class FluidAttributes {}",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.19.2"),
                dir.resolve("forge-1.19.2.jar"),
                mapOf(
                    "net/minecraftforge/client/event/RenderNameTagEvent.java" to "package net.minecraftforge.client.event; public class RenderNameTagEvent {}",
                    "net/minecraftforge/client/event/RegisterColorHandlersEvent.java" to "package net.minecraftforge.client.event; public class RegisterColorHandlersEvent {}",
                    "net/minecraftforge/client/event/RegisterParticleProvidersEvent.java" to "package net.minecraftforge.client.event; public class RegisterParticleProvidersEvent {}",
                    "net/minecraftforge/client/event/RenderGuiOverlayEvent.java" to "package net.minecraftforge.client.event; public class RenderGuiOverlayEvent {}",
                    "net/minecraftforge/client/model/data/ModelDataManager.java" to "package net.minecraftforge.client.model.data; public class ModelDataManager {}",
                    "net/minecraftforge/client/model/data/ModelData.java" to "package net.minecraftforge.client.model.data; public class ModelData {}",
                    "net/minecraftforge/event/entity/EntityJoinLevelEvent.java" to "package net.minecraftforge.event.entity; public class EntityJoinLevelEvent {}",
                    "net/minecraftforge/event/entity/EntityLeaveLevelEvent.java" to "package net.minecraftforge.event.entity; public class EntityLeaveLevelEvent {}",
                    "net/minecraftforge/event/level/LevelEvent.java" to "package net.minecraftforge.event.level; public class LevelEvent {}",
                    "net/minecraftforge/fluids/FluidType.java" to "package net.minecraftforge.fluids; public class FluidType {}",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.18.2-to-forge-1.19.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent() + "\n",
            )
            val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
            val ctx = MigrationEngine.context(plan, allowExperimental = true)
            checkNotNull(SdkPair.resolve(lock, ctx))
        }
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

    private fun forge1182Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )

    @Test
    fun `unified-v2 definition links 190 forge-1_18_2 contracts`() {
        val ruleSet = loadRuleSet()
        assertEquals("forge-1.18.2-to-forge-1.19.2.unified-v2", ruleSet.id)
        assertEquals("forge-1.18.2-to-forge-1.19.2", ruleSet.routeId)
        assertEquals("forge@1.18.2", ruleSet.from)
        assertEquals("forge@1.19.2", ruleSet.to)
        assertEquals("forge1182-forge1192", ruleSet.packId)
        assertEquals(194, ruleSet.rules.size)
        assertEquals(191, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(3, ruleSet.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val contracted = ruleSet.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(190, contracted.size)
        assertEquals(185, contracted.values.count { it.reversibility == Reversibility.GUARDED })
        assertEquals(5, contracted.values.count { it.reversibility == Reversibility.ONE_WAY })

        assertEquals("net.minecraft.client.multiplayer.chat.ChatListener", contracted.getValue("minecraft.forge1182.chat-listener").target?.owner)
        assertEquals("net.minecraft.network.chat.MutableComponent", contracted.getValue("minecraft.mutable-component").target?.owner)
        assertEquals("net.minecraftforge.event.entity.EntityJoinLevelEvent", contracted.getValue("forge.entity-join-level-event").target?.owner)
        assertEquals("net.minecraftforge.fluids.FluidType", contracted.getValue("forge.forge1182.fluid-type").target?.owner)
        assertTrue(GuardType.LOADER_API in contracted.getValue("forge.entity-join-level-event").guards)

        // All 5 ONE_WAY many-to-one merge contracts refuse inverse projection with AMBIGUOUS_TARGET.
        for (mergeId in listOf(
            "minecraft.mutable-component",
            "minecraft.structure",
            "forge.client-item-extensions",
            "forge.forge1182.model-data-manager",
            "forge.forge1182.model-data",
        )) {
            val mergeRule = contracted.getValue(mergeId)
            assertEquals(Reversibility.ONE_WAY, mergeRule.reversibility, mergeId)
            assertTrue(mergeRule.allSources.size >= 2, mergeId)
            val inv = assertIs<ReverseProjection.Refused>(mergeRule.projectReverse())
            assertEquals(RefusalCode.AMBIGUOUS_TARGET, inv.code)
        }

        val projections = ruleSet.projectReverse()
        assertEquals(186, projections.count { it is ReverseProjection.Projected })
        assertEquals(5, projections.count { it is ReverseProjection.Refused })
        assertEquals(3, projections.count { it is ReverseProjection.PairedRequired })

        // Pass adapter route applicability scoping.
        val adapter = UnifiedRulePassAdapter(
            "Forge 1.18.2 Scope Check", 30, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "scope-only"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = emptyList<ResolutionCandidate>()
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) = ResolutionStatus.Unrelated()
            },
            UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )
        assertEquals(194, adapter.registeredRuleIds.size)
        assertTrue(adapter.isApplicable(tempDir, forge1182Context()))
        val otherCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        assertFalse(adapter.isApplicable(tempDir, otherCtx))
    }

    @Test
    fun `typed AST shadow matches Forge1182ToForge1192TypedApiPass`() {
        val ruleSet = loadRuleSet()
        val typeRulesBySource = ruleSet.rules
            .filter { it.kind == RuleKind.TYPE_RENAME }
            .flatMap { r -> r.allSources.map { it.owner to r } }
            .toMap()

        val packPasses = RulePacks.create(
            "forge1182-forge1192", forge1182Context(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        )
        val authoritative: Pass = packPasses.single { it.name == "Forge 1.18.2 -> 1.19.2 typed Java AST migration" }
        val validationPass: Pass = packPasses.single { it.name == "Forge 1.18.2 -> 1.19.2 validation & generated datapack/AT emitter" }

        fun buildTypedShadow(targetAvailable: (SymbolRef) -> Boolean = { true }): UnifiedRulePassAdapter {
            val parser = JavaParser(
                ParserConfiguration().setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1182-typed-shadow-jp326"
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
                                val declaredNames = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                                val importedBySimple = linkedMapOf<String, String>()

                                cu.imports.filter { !it.isStatic && !it.isAsterisk }.forEachIndexed { idx, imp ->
                                    val fqn = imp.nameAsString
                                    val simple = fqn.substringAfterLast('.')
                                    importedBySimple[simple] = fqn
                                    if (fqn !in typeRulesBySource) return@forEachIndexed
                                    val r = imp.range.orElseThrow()
                                    val off = offsetOf(lineStarts, r.begin.line, r.begin.column)
                                    val end = offsetOf(lineStarts, r.end.line, r.end.column) + 1
                                    val shadowed = simple in declaredNames
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, off, end.coerceAtLeast(off), "imp:$idx"),
                                        beforeText = imp.toString().trim(),
                                        observedSymbol = SymbolRef(fqn, namespace = "mojang-mapped"),
                                        metadata = mapOf("kind" to "import", "shadowed" to shadowed.toString()),
                                    )
                                }

                                cu.findAll(ClassOrInterfaceType::class.java).forEachIndexed { idx, t ->
                                    val parent = t.parentNode.orElse(null)
                                    if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === t) return@forEachIndexed
                                    if (t.scope.isPresent) return@forEachIndexed
                                    val fqn = importedBySimple[t.nameAsString] ?: return@forEachIndexed
                                    val rule = typeRulesBySource[fqn] ?: return@forEachIndexed
                                    val dst = rule.target!!.owner.replace('$', '.')
                                    val oldSimple = fqn.substringAfterLast('.')
                                    val newSimple = dst.substringAfterLast('.')
                                    if (oldSimple == newSimple) return@forEachIndexed
                                    val r = t.range.orElseThrow()
                                    val off = offsetOf(lineStarts, r.begin.line, r.begin.column)
                                    val end = offsetOf(lineStarts, r.end.line, r.end.column) + 1
                                    val shadowed = oldSimple in declaredNames
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, off, end.coerceAtLeast(off), "type:$idx"),
                                        beforeText = t.toString(),
                                        observedSymbol = SymbolRef(fqn, namespace = "mojang-mapped"),
                                        metadata = mapOf("kind" to "type", "shadowed" to shadowed.toString()),
                                    )
                                }
                            }
                    }
                    return out
                }

                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                    if (rule.kind != RuleKind.TYPE_RENAME) return ResolutionStatus.Unrelated()
                    if (candidate.observedSymbol.owner !in rule.allSources.map { it.owner }) return ResolutionStatus.Unrelated()
                    if (candidate.metadata["shadowed"] == "true") {
                        return ResolutionStatus.Reject(
                            RefusalCode.SHADOWED_OWNER,
                            "Local type declaration shadows Forge 1.18.2 symbol ${candidate.observedSymbol.owner}",
                        )
                    }
                    return ResolutionStatus.Match(
                        resolvedType = ResolvedType(candidate.observedSymbol.owner, namespace = "mojang-mapped", isShadowed = false),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                }
            }

            val executor = UnifiedRuleExecutor { projectDir, plan ->
                val changes = mutableListOf<Change>()
                for ((file, fileEdits) in plan.edits.groupBy { it.candidate.location.file.normalize() }) {
                    val before = Files.readString(file, UTF_8)
                    val cu = parser.parse(before).result.orElseThrow()
                    val impEdits = fileEdits.filter { it.candidate.metadata["kind"] == "import" }
                        .associateBy { it.candidate.location.line to it.candidate.location.column }
                    val typeEdits = fileEdits.filter { it.candidate.metadata["kind"] == "type" }
                        .associateBy { it.candidate.location.line to it.candidate.location.column }

                    for (imp in cu.imports.toList()) {
                        val pos = imp.range.orElse(null)?.begin ?: continue
                        val edit = impEdits[pos.line to pos.column] ?: continue
                        val beforeImp = imp.toString().trim()
                        val targetFqn = edit.rule.target!!.owner.replace('$', '.')
                        imp.setName(targetFqn)
                        changes += Change(
                            projectDir.relativize(file), pos.line,
                            "Remap import ${edit.candidate.observedSymbol.owner} -> $targetFqn",
                            beforeImp, imp.toString().trim(), Confidence.HIGH, edit.rule.id,
                        )
                    }

                    for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                        val parent = t.parentNode.orElse(null)
                        if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === t) continue
                        val pos = t.range.orElse(null)?.begin ?: continue
                        val edit = typeEdits[pos.line to pos.column] ?: continue
                        val beforeType = t.toString()
                        val newSimple = edit.rule.target!!.owner.replace('$', '.').substringAfterLast('.')
                        t.setName(newSimple)
                        changes += Change(
                            projectDir.relativize(file), pos.line,
                            "Update renamed type $beforeType -> $newSimple",
                            beforeType, t.toString(), Confidence.HIGH, edit.rule.id,
                        )
                    }

                    val after = cu.toString()
                    if (after != before) {
                        Files.writeString(file, after, UTF_8)
                    }
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.18.2 -> 1.19.2 Typed API", 30, ruleSet, resolver, executor)
        }

        val shadow = buildTypedShadow()
        val positiveFiles = mapOf(
            "src/main/java/com/example/contract/ContractTypes.java" to """
                package com.example.contract;

                import net.minecraftforge.client.event.ColorHandlerEvent;
                import net.minecraftforge.client.event.ParticleFactoryRegisterEvent;
                import net.minecraftforge.client.event.RenderGameOverlayEvent;
                import net.minecraftforge.client.event.RenderNameplateEvent;
                import net.minecraftforge.client.model.ForgeModelDataManager;
                import net.minecraftforge.client.model.data.IModelData;
                import net.minecraftforge.event.entity.EntityJoinWorldEvent;
                import net.minecraftforge.event.entity.EntityLeaveWorldEvent;
                import net.minecraftforge.event.world.WorldEvent;
                import net.minecraftforge.fluids.FluidAttributes;

                public class ContractTypes {
                    public RenderNameplateEvent nameplateEv;
                    public EntityJoinWorldEvent joinEv;
                    public EntityLeaveWorldEvent leaveEv;
                    public WorldEvent worldEv;
                    public FluidAttributes fluid;
                    public IModelData modelData;
                    public ForgeModelDataManager dataMgr;
                    public RenderGameOverlayEvent overlayEv;
                    public ColorHandlerEvent colorEv;
                    public ParticleFactoryRegisterEvent particleEv;
                }
            """.trimIndent() + "\n",
        )
        val (posAuth, posShadow) = seedPair("forge1182-typed-positive", positiveFiles)
        val posReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posReport.equivalent, "Typed AST shadow drift: ${posReport.diffs}")
        assertEquals(20, posReport.shadowResult.changeCount)
        assertEquals(20, posReport.shadowResult.acceptedMatches.size)
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("rendernametagevent") })
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("modeldata") })
        assertTrue(validationPass.analyze(posAuth).errors.isEmpty())
        assertTrue(validationPass.analyze(posShadow).errors.isEmpty())

        // Idempotent rerun after applying.
        val posRerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posRerun.equivalent, "Typed AST idempotency drift: ${posRerun.diffs}")
        assertEquals(0, posRerun.shadowResult.changeCount)

        // Unrelated user classes with identical simple names stay untouched.
        val unrelatedFiles = mapOf(
            "src/main/java/com/example/custom/WorldEvent.java" to "package com.example.custom; public class WorldEvent {}\n",
            "src/main/java/com/example/custom/FluidAttributes.java" to "package com.example.custom; public class FluidAttributes {}\n",
            "src/main/java/com/example/custom/IModelData.java" to "package com.example.custom; public interface IModelData {}\n",
            "src/main/java/com/example/custom/EntityLeaveWorldEvent.java" to "package com.example.custom; public class EntityLeaveWorldEvent {}\n",
            "src/main/java/com/example/use/UnrelatedUser.java" to """
                package com.example.use;

                import com.example.custom.EntityLeaveWorldEvent;
                import com.example.custom.FluidAttributes;
                import com.example.custom.IModelData;
                import com.example.custom.WorldEvent;

                public class UnrelatedUser {
                    public WorldEvent worldEv;
                    public FluidAttributes fluid;
                    public IModelData data;
                    public EntityLeaveWorldEvent leaveEv;
                }
            """.trimIndent() + "\n",
        )
        val (unrelAuth, unrelShadow) = seedPair("forge1182-typed-unrelated", unrelatedFiles)
        val unrelReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, unrelAuth, unrelShadow)
        assertTrue(unrelReport.equivalent, "Unrelated symbol drift: ${unrelReport.diffs}")
        assertEquals(0, unrelReport.shadowResult.changeCount)

        // Negative control 1: Missing target SDK refuses closed with zero writes; stale imports caught by validation pass.
        val (_, missingDir) = seedPair(
            "forge1182-typed-missing-sdk",
            mapOf(
                "src/main/java/com/example/stale/Stale.java" to
                    "package com.example.stale;\nimport net.minecraft.network.chat.BaseComponent;\nimport net.minecraftforge.event.RegistryEvent;\npublic class Stale { public BaseComponent text; }\n",
            ),
        )
        val missingRes = buildTypedShadow(targetAvailable = { false }).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })
        val valErrors = validationPass.analyze(missingDir).errors
        assertTrue(valErrors.any { "BaseComponent" in it }, valErrors.toString())
        assertTrue(valErrors.any { "RegistryEvent" in it }, valErrors.toString())

        // Negative control 2: Local type shadowing `BaseComponent` fails closed with [SHADOWED_OWNER] and zero writes.
        val (_, shadowOwnerDir) = seedPair(
            "forge1182-typed-shadowed",
            mapOf(
                "src/main/java/com/example/shadow/BaseComponent.java" to
                    "package com.example.shadow;\nimport net.minecraft.network.chat.BaseComponent;\npublic class BaseComponent { public BaseComponent self; }\n",
            ),
        )
        val shadowedRes = shadow.apply(shadowOwnerDir)
        assertEquals(0, shadowedRes.changeCount)
        assertTrue(shadowedRes.refusals.any { "[SHADOWED_OWNER]" in it.reason })
        assertTrue("import net.minecraft.network.chat.BaseComponent;" in shadowOwnerDir.resolve("src/main/java/com/example/shadow/BaseComponent.java").readText())

        // Negative control 3: Single-writer overlapping span conflict refuses closed with [CONFLICTING_RULE].
        val conflictDir = tempDir.resolve("forge1182-span-conflict").createDirectories()
        val conflictFile = conflictDir.resolve("src/main/java/Overlap.java").apply {
            parent.createDirectories()
            writeText("import net.minecraft.network.chat.BaseComponent;\n")
        }
        val conflictAdapter = UnifiedRulePassAdapter(
            "Forge 1.18.2 Conflict Check", 30, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "overlap-injector"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 8, 7, 46, "node-a"),
                        "net.minecraft.network.chat.BaseComponent", SymbolRef("net.minecraft.network.chat.BaseComponent", namespace = "mojang-mapped"),
                    ),
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 12, 11, 46, "node-b"),
                        "net.minecraftforge.fluids.FluidAttributes", SymbolRef("net.minecraftforge.fluids.FluidAttributes", namespace = "mojang-mapped"),
                    ),
                )
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                    if (rule.kind == RuleKind.TYPE_RENAME && candidate.observedSymbol.owner == rule.source.owner) {
                        ResolutionStatus.Match(
                            resolvedType = ResolvedType(rule.source.owner, namespace = "mojang-mapped"),
                            satisfiedGuards = rule.guards.toSet(),
                        )
                    } else ResolutionStatus.Unrelated()
            },
            UnifiedRuleExecutor { _, _ -> error("Executor must never run on single-writer span conflict") },
        )
        val conflictRes = conflictAdapter.apply(conflictDir)
        assertEquals(0, conflictRes.changeCount)
        assertTrue(conflictRes.refusals.any { "[CONFLICTING_RULE]" in it.reason })
    }

    @Test
    fun `resource shadow matches Forge1182ToForge1192ResourcePass`() {
        val ruleSet = loadRuleSet()
        val authoritative: Pass = RulePacks.create(
            "forge1182-forge1192", forge1182Context(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        ).single { it.name == "Forge 1.18.2 -> 1.19.2 resource & datapack JSON migration" }

        fun rewritePackMcmeta(before: String): String {
            val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: return before
            val packObj = parsed["pack"] as? JsonObject ?: return before
            val curPackFmt = (packObj["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            val curResFmt = (packObj["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            val curDataFmt = (packObj["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            var changed = false
            val newPack = LinkedHashMap<String, JsonElement>(packObj)
            if (curPackFmt == null || curPackFmt < 9) {
                newPack["pack_format"] = JsonPrimitive(9)
                changed = true
            }
            if (curResFmt != null && curResFmt < 9) {
                newPack["forge:resource_pack_format"] = JsonPrimitive(9)
                changed = true
            }
            if (curDataFmt != null && curDataFmt < 10) {
                newPack["forge:data_pack_format"] = JsonPrimitive(10)
                changed = true
            } else if (curDataFmt == null && !newPack.containsKey("forge:data_pack_format")) {
                newPack["forge:data_pack_format"] = JsonPrimitive(10)
                changed = true
            }
            if (!changed) return before
            val updatedRoot = buildJsonObject {
                for ((k, v) in parsed) {
                    if (k == "pack") put("pack", JsonObject(newPack)) else put(k, v)
                }
            }
            return prettyJson.encodeToString(JsonObject.serializer(), updatedRoot) + "\n"
        }

        fun rewriteGlm(before: String): String {
            val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: return before
            if (parsed["replace"] is JsonPrimitive) return before
            val entries = parsed["entries"] as? JsonArray ?: return before
            if (entries.isEmpty()) return before
            val updated = buildJsonObject {
                put("replace", JsonPrimitive(false))
                for ((k, v) in parsed) {
                    if (k != "replace") put(k, v)
                }
            }
            return prettyJson.encodeToString(JsonObject.serializer(), updated) + "\n"
        }

        fun buildResourceShadow(sdkAvailable: Boolean = true): UnifiedRulePassAdapter {
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1182-resource-shadow"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable

                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                    val resRoot = projectDir.resolve("src/main/resources")
                    if (!Files.isDirectory(resRoot)) return emptyList()
                    val out = mutableListOf<ResolutionCandidate>()

                    val mcmeta = resRoot.resolve("pack.mcmeta")
                    if (Files.isRegularFile(mcmeta)) {
                        val before = Files.readString(mcmeta, UTF_8)
                        val after = rewritePackMcmeta(before)
                        if (after != before) {
                            out += ResolutionCandidate(
                                SourceLocation(mcmeta, 1, 1, 0, before.length, "pack-mcmeta"),
                                beforeText = before.trim(),
                                observedSymbol = SymbolRef("pack.mcmeta", namespace = "forge-resource"),
                                metadata = mapOf("op" to "write", "after" to after, "changeAfter" to after.trim()),
                            )
                        }
                    }

                    val glm = resRoot.resolve("data/forge/loot_modifiers/global_loot_modifiers.json")
                    if (Files.isRegularFile(glm)) {
                        val before = Files.readString(glm, UTF_8)
                        val after = rewriteGlm(before)
                        if (after != before) {
                            out += ResolutionCandidate(
                                SourceLocation(glm, 1, 1, 0, before.length, "glm"),
                                beforeText = before.trim(),
                                observedSymbol = SymbolRef("data/forge/loot_modifiers/global_loot_modifiers.json", namespace = "forge-data"),
                                metadata = mapOf("op" to "write", "after" to after, "changeAfter" to after.trim()),
                            )
                        }
                    }

                    val dataDir = resRoot.resolve("data")
                    if (Files.isDirectory(dataDir)) {
                        Files.walk(dataDir).use { stream ->
                            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                                .sorted()
                                .forEach { file ->
                                    val rel = resRoot.relativize(file).toString().replace('\\', '/')
                                    if ("/tags/worldgen/configured_structure_feature/" in rel) {
                                        val targetRel = rel.replace("/tags/worldgen/configured_structure_feature/", "/tags/worldgen/structure/")
                                        val targetFile = resRoot.resolve(targetRel)
                                        if (!Files.exists(targetFile)) {
                                            val content = Files.readString(file, UTF_8)
                                            out += ResolutionCandidate(
                                                SourceLocation(file, 1, 1, 0, content.length, "wg:$rel"),
                                                beforeText = rel,
                                                observedSymbol = SymbolRef("data/*/tags/worldgen/configured_structure_feature/*.json", namespace = "forge-data"),
                                                outputPath = targetFile,
                                                metadata = mapOf("op" to "relocate", "dest" to targetFile.toString(), "content" to content, "changeAfter" to targetRel),
                                            )
                                        }
                                    }
                                }
                        }
                    }
                    return out
                }

                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                    if (candidate.observedSymbol == rule.source) {
                        ResolutionStatus.Match(satisfiedGuards = rule.guards.toSet())
                    } else ResolutionStatus.Unrelated()
            }

            val executor = UnifiedRuleExecutor { projectDir, plan ->
                val changes = plan.edits.map { edit ->
                    val src = edit.candidate.location.file
                    when (edit.candidate.metadata.getValue("op")) {
                        "write" -> {
                            Files.writeString(src, edit.candidate.metadata.getValue("after"), UTF_8)
                            Change(
                                projectDir.relativize(src), 1, edit.description,
                                edit.candidate.beforeText, edit.candidate.metadata.getValue("changeAfter"),
                                edit.rule.confidence, edit.rule.id,
                            )
                        }
                        "relocate" -> {
                            val dst = Path.of(edit.candidate.metadata.getValue("dest"))
                            Files.createDirectories(dst.parent)
                            Files.writeString(dst, edit.candidate.metadata.getValue("content"), UTF_8)
                            Files.deleteIfExists(src)
                            Change(
                                projectDir.relativize(dst), 1, edit.description,
                                edit.candidate.beforeText, edit.candidate.metadata.getValue("changeAfter"),
                                edit.rule.confidence, edit.rule.id,
                            )
                        }
                        else -> error("Unsupported op")
                    }
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.18.2 -> 1.19.2 Resources", 20, ruleSet, resolver, executor)
        }

        val shadow = buildResourceShadow()
        val cases = linkedMapOf(
            "forge1182-res-positive" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Demo", "pack_format": 8, "forge:data_pack_format": 9}}""" + "\n",
                "src/main/resources/data/forge/loot_modifiers/global_loot_modifiers.json" to
                    """{"entries": ["demo:bonus_drops"]}""" + "\n",
                "src/main/resources/data/demo/tags/worldgen/configured_structure_feature/citadel.json" to
                    """{"replace": false, "values": ["demo:citadel"]}""" + "\n",
            ),
            "forge1182-res-already-1192" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Current", "pack_format": 9, "forge:data_pack_format": 10}}""" + "\n",
                "src/main/resources/data/forge/loot_modifiers/global_loot_modifiers.json" to
                    """{"replace": false, "entries": ["demo:bonus_drops"]}""" + "\n",
                "src/main/resources/data/demo/tags/worldgen/structure/citadel.json" to
                    """{"replace": false, "values": ["demo:citadel"]}""" + "\n",
            ),
        )
        for ((name, files) in cases) {
            val (authDir, shadowDir) = seedPair(name, files)
            val report = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(report.equivalent, "Resource shadow drift in $name: ${report.diffs}")
            val rerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(rerun.equivalent, "Resource idempotency drift in $name: ${rerun.diffs}")
            assertEquals(0, rerun.shadowResult.changeCount)
        }

        // Negative control: missing target SDK contract blocks all resource writes.
        val (_, missingDir) = seedPair(
            "forge1182-res-missing-sdk",
            mapOf("src/main/resources/pack.mcmeta" to """{"pack": {"description": "Demo", "pack_format": 8}}""" + "\n"),
        )
        val missingRes = buildResourceShadow(sdkAvailable = false).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.single().reason.contains("[MISSING_TARGET_SDK]"))
        assertTrue("\"pack_format\": 8" in missingDir.resolve("src/main/resources/pack.mcmeta").readText())
    }
}
