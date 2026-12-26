package com.modporter.rules.unified

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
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
 * Wave 2 non-invasive shadow-equivalence pilot for `forge-1.8.9-to-forge-1.12.2`.
 *
 * Loads the committed additive Unified Rule IR v2 definition
 * `docs/rules/unified/forge-1.8.9-to-forge-1.12.2.unified-v2.json` and verifies:
 * 1. Strict schema v2 integrity, all 30 reviewed contract links, and collision-free reverse projections.
 * 2. Bit-exact Java AST shadow equivalence against untouched `Forge189To1122TypedApiPass`
 *    (with Windows-safe synthetic SDK JARs kept outside JUnit `@TempDir`).
 * 3. Bit-exact resource & metadata shadow equivalence against untouched `Forge189To1122ResourcePass`
 *    for `mcmod.info`, `pack.mcmeta`, and Access Transformer class/descriptor relocations.
 * 4. Negative controls: unrelated user symbols, missing paired SDK, shadowed local owner,
 *    and single-writer span conflict refusal.
 */
class Forge189To1122UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        // Forge189TypedEngine holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-unified-f189-sdk-").also { it.toFile().deleteOnExit() }

        private const val UNIFIED_REL = "docs/rules/unified/forge-1.8.9-to-forge-1.12.2.unified-v2.json"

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
                "JDK compiler required for synthetic Forge 1.8.9/1.12.2 SDK compilation"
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
                dir.resolve("src-1.8.9"),
                dir.resolve("forge-1.8.9.jar"),
                mapOf(
                    "net/minecraft/block/Block.java" to "package net.minecraft.block; public class Block { public static class SoundType {} }",
                    "net/minecraft/client/renderer/WorldRenderer.java" to "package net.minecraft.client.renderer; public class WorldRenderer {}",
                    "net/minecraft/util/AxisAlignedBB.java" to "package net.minecraft.util; public class AxisAlignedBB {}",
                    "net/minecraft/util/BlockPos.java" to "package net.minecraft.util; public class BlockPos {}",
                    "net/minecraft/util/IChatComponent.java" to "package net.minecraft.util; public interface IChatComponent {}",
                    "net/minecraft/util/MovingObjectPosition.java" to "package net.minecraft.util; public class MovingObjectPosition {}",
                    "net/minecraft/util/Vec3.java" to "package net.minecraft.util; public class Vec3 {}",
                    "net/minecraft/world/biome/BiomeGenBase.java" to "package net.minecraft.world.biome; public class BiomeGenBase {}",
                    "net/minecraftforge/client/model/TRSRTransformation.java" to "package net.minecraftforge.client.model; public class TRSRTransformation {}",
                    "net/minecraftforge/event/entity/player/PlayerUseItemEvent.java" to "package net.minecraftforge.event.entity.player; public class PlayerUseItemEvent {}",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.12.2"),
                dir.resolve("forge-1.12.2.jar"),
                mapOf(
                    "net/minecraft/block/Block.java" to "package net.minecraft.block; public class Block {}",
                    "net/minecraft/block/SoundType.java" to "package net.minecraft.block; public class SoundType {}",
                    "net/minecraft/client/renderer/BufferBuilder.java" to "package net.minecraft.client.renderer; public class BufferBuilder {}",
                    "net/minecraft/util/math/AxisAlignedBB.java" to "package net.minecraft.util.math; public class AxisAlignedBB {}",
                    "net/minecraft/util/math/BlockPos.java" to "package net.minecraft.util.math; public class BlockPos {}",
                    "net/minecraft/util/text/ITextComponent.java" to "package net.minecraft.util.text; public interface ITextComponent {}",
                    "net/minecraft/util/math/RayTraceResult.java" to "package net.minecraft.util.math; public class RayTraceResult {}",
                    "net/minecraft/util/math/Vec3d.java" to "package net.minecraft.util.math; public class Vec3d {}",
                    "net/minecraft/world/biome/Biome.java" to "package net.minecraft.world.biome; public class Biome {}",
                    "net/minecraftforge/common/model/TRSRTransformation.java" to "package net.minecraftforge.common.model; public class TRSRTransformation {}",
                    "net/minecraftforge/event/entity/living/LivingEntityUseItemEvent.java" to "package net.minecraftforge.event.entity.living; public class LivingEntityUseItemEvent {}",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.8.9-to-forge-1.12.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent() + "\n",
            )
            val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.8.9"), PlatformCoordinate("forge", "1.12.2"))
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

    private fun forge189Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.8.9"), PlatformCoordinate("forge", "1.12.2")),
        allowExperimental = true,
    )

    @Test
    fun `unified-v2 definition loads strictly, links all 130 forge-1_8_9 contracts, and projects reversibility cleanly`() {
        val ruleSet = loadRuleSet()
        assertEquals("forge-1.8.9-to-forge-1.12.2.unified-v2", ruleSet.id)
        assertEquals("forge-1.8.9-to-forge-1.12.2", ruleSet.routeId)
        assertEquals("forge@1.8.9", ruleSet.from)
        assertEquals("forge@1.12.2", ruleSet.to)
        assertEquals("forge189-forge1122", ruleSet.packId)
        assertEquals(392, ruleSet.rules.size)
        assertEquals(389, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(1, ruleSet.rules.count { it.kind == RuleKind.METADATA_MAPPING })
        assertEquals(2, ruleSet.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val contracted = ruleSet.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(130, contracted.size)
        assertEquals("net.minecraft.util.math.BlockPos", contracted.getValue("minecraft.block-position").target?.owner)
        assertEquals("net.minecraft.client.renderer.BufferBuilder", contracted.getValue("minecraft.forge189.buffer-builder").target?.owner)
        assertEquals("net.minecraft.block.SoundType", contracted.getValue("minecraft.forge189.sound-type").target?.owner)
        assertTrue(GuardType.SHARED_ENUM_DOMAIN in contracted.getValue("minecraft.forge189.ray-trace-type").guards)
        assertTrue(GuardType.LOADER_API in contracted.getValue("forge.forge189.living-use-item-event").guards)
        assertTrue(GuardType.LOADER_API in contracted.getValue("forge.forge189.trsr-transformation").guards)

        // Parameterized AttachCapabilitiesEvent specializations remain strictly ONE_WAY with LOADER_API.
        for (srcOwner in listOf(
            "net.minecraftforge.event.AttachCapabilitiesEvent\$Entity",
            "net.minecraftforge.event.AttachCapabilitiesEvent\$Item",
            "net.minecraftforge.event.AttachCapabilitiesEvent\$TileEntity",
        )) {
            val attachRule = ruleSet.rules.single { it.source.owner == srcOwner }
            assertEquals(Reversibility.ONE_WAY, attachRule.reversibility, srcOwner)
            assertTrue(GuardType.LOADER_API in attachRule.guards, srcOwner)
            assertIs<ReverseProjection.Refused>(attachRule.projectReverse())
        }

        // Four-source IBakedModel consolidation is ONE_WAY and refuses inverse projection with AMBIGUOUS_TARGET.
        val bakedModel = ruleSet.rules.single {
            it.kind == RuleKind.TYPE_RENAME && it.target?.owner == "net.minecraft.client.renderer.block.model.IBakedModel"
        }
        assertEquals(Reversibility.ONE_WAY, bakedModel.reversibility)
        assertEquals(4, bakedModel.allSources.size)
        val bakedInv = assertIs<ReverseProjection.Refused>(bakedModel.projectReverse())
        assertEquals(RefusalCode.AMBIGUOUS_TARGET, bakedInv.code)

        // Generated compat helper target is ONE_WAY with GENERATED_PROVENANCE and refuses inverse projection.
        val achievement = ruleSet.rules.single { it.source.owner == "net.minecraft.stats.Achievement" }
        assertEquals(Reversibility.ONE_WAY, achievement.reversibility)
        assertTrue(GuardType.GENERATED_PROVENANCE in achievement.guards)
        val achInv = assertIs<ReverseProjection.Refused>(achievement.projectReverse())
        assertEquals(RefusalCode.NON_LOSSLESS_FEATURE, achInv.code)

        // Full rule-set reverse projection has zero collisions across all 359 GUARDED TYPE_RENAME rules.
        val projections = ruleSet.projectReverse()
        assertEquals(359, projections.count { it is ReverseProjection.Projected })
        assertEquals(30, projections.count { it is ReverseProjection.Refused })
        assertEquals(3, projections.count { it is ReverseProjection.PairedRequired })

        // Pass adapter route applicability scoping.
        val adapter = UnifiedRulePassAdapter(
            "Forge 1.8.9 Scope Check", 117, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "scope-only"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = emptyList<ResolutionCandidate>()
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) = ResolutionStatus.Unrelated()
            },
            UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )
        assertEquals(392, adapter.registeredRuleIds.size)
        assertTrue(adapter.isApplicable(tempDir, forge189Context()))
        val otherCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.7.10"), PlatformCoordinate("forge", "1.8.9")),
            allowExperimental = true,
        )
        assertFalse(adapter.isApplicable(tempDir, otherCtx))
    }

    @Test
    fun `typed Java AST shadow pilot matches untouched Forge189To1122TypedApiPass across 10 contracted types, unrelated symbols, and refusals`() {
        val ruleSet = loadRuleSet()
        val typeRulesBySource = ruleSet.rules
            .filter { it.kind == RuleKind.TYPE_RENAME }
            .flatMap { r -> r.allSources.map { it.owner to r } }
            .toMap()

        val authoritative: Pass = RulePacks.create(
            "forge189-forge1122", forge189Context(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        ).single { it.name == "Forge 1.8.9 -> 1.12.2 typed API migration" }

        fun buildTypedShadow(targetAvailable: (SymbolRef) -> Boolean = { true }): UnifiedRulePassAdapter {
            val parser = JavaParser(
                ParserConfiguration().setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            )
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge189-typed-shadow-jp326"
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
                                        beforeText = fqn,
                                        observedSymbol = SymbolRef(fqn, namespace = "mcp-srg"),
                                        metadata = mapOf("kind" to "import", "shadowed" to shadowed.toString()),
                                    )
                                }

                                cu.findAll(ClassOrInterfaceType::class.java).forEachIndexed { idx, t ->
                                    val parent = t.parentNode.orElse(null)
                                    if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === t) return@forEachIndexed
                                    val nameWithScope = t.nameWithScope
                                    val binary = if (t.scope.isPresent) {
                                        val outerSimple = generateSequence(t) { it.scope.orElse(null) }.last().nameAsString
                                        val outerFqn = importedBySimple[outerSimple] ?: return@forEachIndexed
                                        val tail = nameWithScope.removePrefix("$outerSimple.").replace('.', '$')
                                        "$outerFqn$$tail"
                                    } else {
                                        importedBySimple[nameWithScope] ?: return@forEachIndexed
                                    }
                                    val rule = typeRulesBySource[binary] ?: return@forEachIndexed
                                    val mapped = rule.target!!.owner
                                    val oldSimple = binary.substringAfterLast('$').substringAfterLast('.')
                                    val newSimple = mapped.substringAfterLast('$').substringAfterLast('.')
                                    val nestedOuterMatches = '$' !in binary ||
                                        ('$' in mapped && typeRulesBySource[binary.substringBeforeLast('$')]?.target?.owner == mapped.substringBeforeLast('$'))
                                    // Match Forge189TypedEngine.planType: imported same-simple top-level types only rewrite import.
                                    if ('<' !in mapped && !t.scope.isPresent && oldSimple == newSimple && nestedOuterMatches) {
                                        return@forEachIndexed
                                    }
                                    val r = t.range.orElseThrow()
                                    val off = offsetOf(lineStarts, r.begin.line, r.begin.column)
                                    val end = offsetOf(lineStarts, r.end.line, r.end.column) + 1
                                    val shadowed = oldSimple in declaredNames
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, off, end.coerceAtLeast(off), "type:$idx"),
                                        beforeText = nameWithScope,
                                        observedSymbol = SymbolRef(binary, namespace = "mcp-srg"),
                                        metadata = mapOf(
                                            "kind" to "type",
                                            "shadowed" to shadowed.toString(),
                                            "simpleUsable" to (!t.scope.isPresent && !shadowed).toString(),
                                        ),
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
                            "Local type declaration shadows Forge 1.8.9 symbol ${candidate.observedSymbol.owner}",
                        )
                    }
                    return ResolutionStatus.Match(
                        resolvedType = ResolvedType(candidate.observedSymbol.owner, namespace = "mcp-srg", isShadowed = false),
                        satisfiedGuards = rule.guards.toSet(),
                    )
                }
            }

            val executor = UnifiedRuleExecutor { projectDir, plan ->
                val changes = mutableListOf<Change>()
                for ((file, fileEdits) in plan.edits.groupBy { it.candidate.location.file.normalize() }) {
                    val cu = parser.parse(Files.readString(file, UTF_8)).result.orElseThrow()
                    LexicalPreservingPrinter.setup(cu)
                    val typeEdits = fileEdits.filter { it.candidate.metadata["kind"] == "type" }
                        .associateBy { it.candidate.location.line to it.candidate.location.column }
                    val impEdits = fileEdits.filter { it.candidate.metadata["kind"] == "import" }
                        .associateBy { it.candidate.location.line to it.candidate.location.column }

                    for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                        val parent = t.parentNode.orElse(null)
                        if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === t) continue
                        val pos = t.range.orElse(null)?.begin ?: continue
                        val edit = typeEdits[pos.line to pos.column] ?: continue
                        val canonical = edit.rule.target!!.owner.replace('$', '.')
                        val written = if (edit.candidate.metadata["simpleUsable"] == "true") {
                            canonical.substringAfterLast('.')
                        } else canonical
                        val replacement = StaticJavaParser.parseClassOrInterfaceType(written)
                        val token = t.name.tokenRange.orElse(null)?.begin
                        if ('<' !in written && t.scope.isEmpty && replacement.scope.isEmpty && token != null) {
                            token.setText(replacement.nameAsString)
                            t.name.setIdentifier(replacement.nameAsString)
                        } else {
                            t.replace(replacement)
                        }
                        changes += Change(
                            projectDir.relativize(file), pos.line,
                            "Migrate resolved 1.8.9 SDK reference to 1.12.2",
                            edit.candidate.beforeText, canonical, Confidence.HIGH, edit.rule.id,
                        )
                    }
                    for (imp in cu.imports.toList()) {
                        val pos = imp.range.orElse(null)?.begin ?: continue
                        val edit = impEdits[pos.line to pos.column] ?: continue
                        val canonical = edit.rule.target!!.owner.replace('$', '.')
                        imp.setName(canonical)
                        changes += Change(
                            projectDir.relativize(file), pos.line,
                            "Migrate resolved 1.8.9 SDK reference to 1.12.2",
                            edit.candidate.beforeText, canonical, Confidence.HIGH, edit.rule.id,
                        )
                    }
                    Files.writeString(file, LexicalPreservingPrinter.print(cu), UTF_8)
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.8.9 -> 1.12.2 Typed API", 117, ruleSet, resolver, executor)
        }

        val shadow = buildTypedShadow()
        val positiveFiles = mapOf(
            "src/main/java/com/example/contract/ContractTypes.java" to """
                package com.example.contract;

                import net.minecraft.block.Block;
                import net.minecraft.client.renderer.WorldRenderer;
                import net.minecraft.util.AxisAlignedBB;
                import net.minecraft.util.BlockPos;
                import net.minecraft.util.IChatComponent;
                import net.minecraft.util.MovingObjectPosition;
                import net.minecraft.util.Vec3;
                import net.minecraft.world.biome.BiomeGenBase;
                import net.minecraftforge.client.model.TRSRTransformation;
                import net.minecraftforge.event.entity.player.PlayerUseItemEvent;

                public class ContractTypes {
                    public BlockPos pos;
                    public AxisAlignedBB box;
                    public Vec3 vec;
                    public MovingObjectPosition hit;
                    public BiomeGenBase biome;
                    public IChatComponent chat;
                    public WorldRenderer renderer;
                    public Block.SoundType sound;
                    public PlayerUseItemEvent useEvent;
                    public TRSRTransformation transform;
                }
            """.trimIndent() + "\n",
        )
        val (posAuth, posShadow) = seedPair("forge189-typed-positive", positiveFiles)
        val posReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posReport.equivalent, "Typed AST shadow drift: ${posReport.diffs}")
        assertEquals(16, posReport.shadowResult.changeCount)
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("blockpos") })
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("soundtype") })
        // Idempotent rerun after applying.
        val posRerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posRerun.equivalent, "Typed AST idempotency drift: ${posRerun.diffs}")
        assertEquals(0, posRerun.shadowResult.changeCount)

        // Unrelated user classes with identical simple names stay untouched in both authoritative and shadow.
        val unrelatedFiles = mapOf(
            "src/main/java/com/example/custom/BlockPos.java" to "package com.example.custom; public class BlockPos {}\n",
            "src/main/java/com/example/custom/BiomeGenBase.java" to "package com.example.custom; public class BiomeGenBase {}\n",
            "src/main/java/com/example/custom/WorldRenderer.java" to "package com.example.custom; public class WorldRenderer {}\n",
            "src/main/java/com/example/custom/PlayerUseItemEvent.java" to "package com.example.custom; public class PlayerUseItemEvent {}\n",
            "src/main/java/com/example/use/UnrelatedUser.java" to """
                package com.example.use;

                import com.example.custom.BiomeGenBase;
                import com.example.custom.BlockPos;
                import com.example.custom.PlayerUseItemEvent;
                import com.example.custom.WorldRenderer;

                public class UnrelatedUser {
                    public BlockPos pos;
                    public BiomeGenBase biome;
                    public WorldRenderer renderer;
                    public PlayerUseItemEvent event;
                }
            """.trimIndent() + "\n",
        )
        val (unrelAuth, unrelShadow) = seedPair("forge189-typed-unrelated", unrelatedFiles)
        val unrelReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, unrelAuth, unrelShadow)
        assertTrue(unrelReport.equivalent, "Unrelated symbol drift: ${unrelReport.diffs}")
        assertEquals(0, unrelReport.shadowResult.changeCount)

        // Negative control 1: Missing paired SDK refuses closed with zero writes on BOTH authoritative and shadow.
        val authMissingSdk: Pass = RulePacks.create(
            "forge189-forge1122", forge189Context(), PipelineOptions(offline = true, sdkPair = null)
        ).single { it.name == "Forge 1.8.9 -> 1.12.2 typed API migration" }
        val shadowMissingSdk = buildTypedShadow(targetAvailable = { false })
        val missingInput = mapOf(
            "src/main/java/com/example/missing/Sample.java" to
                "package com.example.missing;\nimport net.minecraft.util.BlockPos;\npublic class Sample { public BlockPos pos; }\n",
        )
        val (missAuth, missShadow) = seedPair("forge189-typed-missing-sdk", missingInput)
        val missReport = UnifiedRuleShadowComparator.compareApply(authMissingSdk, shadowMissingSdk, missAuth, missShadow)
        assertTrue(missReport.equivalent, "Missing SDK refusal drift: ${missReport.diffs}")
        assertTrue(missReport.authoritativeResult.errorCount > 0)
        assertTrue(missReport.shadowResult.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })

        // Negative control 2: Local type shadowing `BlockPos` fails closed with [SHADOWED_OWNER] and zero writes.
        val (_, shadowOwnerDir) = seedPair(
            "forge189-typed-shadowed",
            mapOf(
                "src/main/java/com/example/shadow/BlockPos.java" to
                    "package com.example.shadow;\nimport net.minecraft.util.BlockPos;\npublic class BlockPos { public BlockPos self; }\n",
            ),
        )
        val shadowedRes = shadow.apply(shadowOwnerDir)
        assertEquals(0, shadowedRes.changeCount)
        assertTrue(shadowedRes.refusals.any { "[SHADOWED_OWNER]" in it.reason })
        assertTrue("import net.minecraft.util.BlockPos;" in shadowOwnerDir.resolve("src/main/java/com/example/shadow/BlockPos.java").readText())

        // Negative control 3: Single-writer overlapping span conflict refuses closed with [CONFLICTING_RULE].
        val conflictDir = tempDir.resolve("forge189-span-conflict").createDirectories()
        val conflictFile = conflictDir.resolve("src/main/java/Overlap.java").apply {
            parent.createDirectories()
            writeText("import net.minecraft.util.BlockPos;\n")
        }
        val conflictAdapter = UnifiedRulePassAdapter(
            "Forge 1.8.9 Conflict Check", 117, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "overlap-injector"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 8, 7, 34, "node-a"),
                        "net.minecraft.util.BlockPos", SymbolRef("net.minecraft.util.BlockPos", namespace = "mcp-srg"),
                    ),
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 12, 11, 34, "node-b"),
                        "net.minecraft.util.Vec3", SymbolRef("net.minecraft.util.Vec3", namespace = "mcp-srg"),
                    ),
                )
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus =
                    if (rule.kind == RuleKind.TYPE_RENAME && candidate.observedSymbol.owner == rule.source.owner) {
                        ResolutionStatus.Match(
                            resolvedType = ResolvedType(rule.source.owner, namespace = "mcp-srg"),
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
    fun `resource and metadata shadow pilot matches untouched Forge189To1122ResourcePass on mcmod_info, pack_mcmeta, and Access Transformers`() {
        val ruleSet = loadRuleSet()
        val moves = ruleSet.rules
            .filter { it.kind == RuleKind.TYPE_RENAME && !it.target!!.owner.startsWith("\$C.") && '<' !in it.target!!.owner }
            .flatMap { r -> r.allSources.map { it.owner to r.target!!.owner } }
            .toMap()

        val authoritative: Pass = RulePacks.create("forge189-forge1122", forge189Context(), PipelineOptions(offline = true))
            .single { it.name == "Forge 1.8.9 -> 1.12.2 Resource & Metadata Migration" }

        fun rewriteAt(before: String): String =
            before.lineSequence().joinToString("\n") { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) line
                else {
                    val parts = line.split(Regex("\\s+"), limit = 3)
                    if (parts.size >= 2) {
                        val mapped = moves[parts[1]] ?: parts[1]
                        var out = if (mapped != parts[1]) line.replaceFirst(parts[1], mapped) else line
                        if (parts.size == 3) {
                            val remappedRest = Regex("""L([^;]+);""").replace(parts[2]) { m ->
                                val bin = m.groupValues[1].replace('/', '.')
                                "L" + (moves[bin] ?: bin).replace('.', '/') + ";"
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

        fun buildResourceShadow(sdkAvailable: Boolean = true): UnifiedRulePassAdapter {
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge189-resource-shadow"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable

                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                    val resRoot = projectDir.resolve("src/main/resources")
                    if (!Files.isDirectory(resRoot)) return emptyList()
                    val out = mutableListOf<ResolutionCandidate>()

                    val mcmod = resRoot.resolve("mcmod.info")
                    if (Files.isRegularFile(mcmod)) {
                        val before = Files.readString(mcmod, UTF_8)
                        var after = before.replace(Regex("""("mcversion"\s*:\s*")1\.8\.9(")"""), "${'$'}11.12.2${'$'}2")
                        after = Regex("""("modid"\s*:\s*")([^"]+)(")""").replace(after) { m ->
                            "${m.groupValues[1]}${m.groupValues[2].lowercase()}${m.groupValues[3]}"
                        }
                        if (after != before) {
                            out += ResolutionCandidate(
                                SourceLocation(mcmod, 1, 1, 0, before.length, "mcmod-info"),
                                beforeText = "1.8.9 / mixed-case modid",
                                observedSymbol = SymbolRef("mcmod.info", namespace = "forge-metadata"),
                                metadata = mapOf("after" to after, "changeAfter" to "1.12.2 / lowercase modid"),
                            )
                        }
                    }

                    val mcmeta = resRoot.resolve("pack.mcmeta")
                    if (Files.isRegularFile(mcmeta)) {
                        val before = Files.readString(mcmeta, UTF_8)
                        val after = before.replace(Regex("""("pack_format"\s*:\s*)[12]\b"""), "${'$'}13")
                        if (after != before) {
                            out += ResolutionCandidate(
                                SourceLocation(mcmeta, 1, 1, 0, before.length, "pack-mcmeta"),
                                beforeText = "1/2",
                                observedSymbol = SymbolRef("pack.mcmeta", namespace = "forge-resource"),
                                metadata = mapOf("after" to after, "changeAfter" to "3"),
                            )
                        }
                    }

                    val atDirs = listOf(resRoot, resRoot.resolve("META-INF")).filter { Files.isDirectory(it) }
                    for (dir in atDirs) {
                        Files.list(dir).use { stream ->
                            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith("_at.cfg") }
                                .sorted()
                                .forEach { atFile ->
                                    val before = Files.readString(atFile, UTF_8)
                                    val after = rewriteAt(before)
                                    if (after != before) {
                                        out += ResolutionCandidate(
                                            SourceLocation(atFile, 1, 1, 0, before.length, "at:${atFile.fileName}"),
                                            beforeText = "1.8.9 classes",
                                            observedSymbol = SymbolRef("*_at.cfg", namespace = "forge-at"),
                                            metadata = mapOf("after" to after, "changeAfter" to "1.12.2 classes"),
                                        )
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

            return UnifiedRulePassAdapter("Shadow Forge 1.8.9 -> 1.12.2 Resources", 114, ruleSet, resolver, executor)
        }

        val shadow = buildResourceShadow()
        val cases = linkedMapOf(
            "forge189-res-full-positive" to mapOf(
                "src/main/resources/mcmod.info" to """[{"modid": "MixedCaseMod", "mcversion": "1.8.9"}]""" + "\n",
                "src/main/resources/pack.mcmeta" to """{"pack": {"pack_format": 1, "description": "Demo"}}""" + "\n",
                "src/main/resources/META-INF/example_at.cfg" to "# keep comment\npublic net.minecraft.util.BlockPos field_12345_a\n",
                "src/main/resources/legacy_top_at.cfg" to
                    "public net.minecraft.client.resources.model.ModelBakery func_177578_a(Lnet/minecraft/client/renderer/block/model/ModelBlock;Lnet/minecraft/client/resources/model/ModelRotation;Z)Lnet/minecraft/client/resources/model/IBakedModel;\n",
            ),
            "forge189-res-already-1122" to mapOf(
                "src/main/resources/mcmod.info" to """[{"modid": "lowercasemod", "mcversion": "1.12.2"}]""" + "\n",
                "src/main/resources/pack.mcmeta" to """{"pack": {"pack_format": 3, "description": "Current"}}""" + "\n",
                "src/main/resources/META-INF/custom_at.cfg" to "public com.example.custom.MyBlock field_custom\n",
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
            "forge189-res-missing-sdk",
            mapOf("src/main/resources/pack.mcmeta" to """{"pack": {"pack_format": 1, "description": "Demo"}}""" + "\n"),
        )
        val missingRes = buildResourceShadow(sdkAvailable = false).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.single().reason.contains("[MISSING_TARGET_SDK]"))
        assertTrue("\"pack_format\": 1" in missingDir.resolve("src/main/resources/pack.mcmeta").readText())
    }
}
