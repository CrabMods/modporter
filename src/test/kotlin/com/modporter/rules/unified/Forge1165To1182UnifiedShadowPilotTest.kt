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
 * Wave 3 non-invasive shadow-equivalence pilot for `forge-1.16.5-to-forge-1.18.2`.
 *
 * Loads the committed additive Unified Rule IR v2 definition
 * `docs/rules/unified/forge-1.16.5-to-forge-1.18.2.unified-v2.json` and verifies:
 * 1. Strict schema v2 integrity, all 31 reviewed contract links (with `SOURCE_NAMESPACE`),
 *    cross-namespace MCP+Official merge rules, and collision-free reverse projections.
 * 2. Bit-exact Java AST shadow equivalence against untouched `Forge1165To1182TypedApiPass`
 *    (with Windows-safe synthetic SDK JARs kept outside JUnit `@TempDir`) plus zero errors
 *    from untouched `Forge1165To1182FmlValidationPass`.
 * 3. Bit-exact resource shadow equivalence against untouched `Forge1165To1182ResourcePass`
 *    for `pack.mcmeta`, loot table `copy_nbt` upgrades, and Patchouli book namespace qualification.
 * 4. Negative controls: unrelated user symbols, unmigrated stale 1.16.5 imports, missing target SDK,
 *    shadowed local owner, and single-writer span conflict refusal.
 */
class Forge1165To1182UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        // Forge1165SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-unified-f1165-sdk-").also { it.toFile().deleteOnExit() }

        private const val UNIFIED_REL = "docs/rules/unified/forge-1.16.5-to-forge-1.18.2.unified-v2.json"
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
                "JDK compiler required for synthetic Forge 1.16.5/1.18.2 SDK compilation"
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
                dir.resolve("src-1.16.5"),
                dir.resolve("forge-1.16.5.jar"),
                mapOf(
                    "com/mojang/blaze3d/matrix/MatrixStack.java" to "package com.mojang.blaze3d.matrix; public class MatrixStack {}",
                    "com/mojang/blaze3d/vertex/IVertexBuilder.java" to "package com.mojang.blaze3d.vertex; public interface IVertexBuilder {}",
                    "net/minecraft/inventory/container/Container.java" to "package net.minecraft.inventory.container; public abstract class Container {}",
                    "net/minecraft/nbt/CompoundNBT.java" to "package net.minecraft.nbt; public class CompoundNBT {}",
                    "net/minecraft/nbt/ListNBT.java" to "package net.minecraft.nbt; public class ListNBT {}",
                    "net/minecraft/tileentity/TileEntity.java" to "package net.minecraft.tileentity; public class TileEntity {}",
                    "net/minecraft/util/Direction.java" to "package net.minecraft.util; public enum Direction { NORTH }",
                    "net/minecraft/util/Hand.java" to "package net.minecraft.util; public enum Hand { MAIN_HAND }",
                    "net/minecraft/util/math/BlockPos.java" to "package net.minecraft.util.math; public class BlockPos {}",
                    "net/minecraft/util/text/ITextComponent.java" to "package net.minecraft.util.text; public interface ITextComponent {}",
                    "net/minecraft/world/World.java" to "package net.minecraft.world; public class World {}",
                    "net/minecraft/world/server/ServerWorld.java" to "package net.minecraft.world.server; public class ServerWorld extends net.minecraft.world.World {}",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.18.2"),
                dir.resolve("forge-1.18.2.jar"),
                mapOf(
                    "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
                    "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
                    "net/minecraft/world/inventory/AbstractContainerMenu.java" to "package net.minecraft.world.inventory; public abstract class AbstractContainerMenu {}",
                    "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag {}",
                    "net/minecraft/nbt/ListTag.java" to "package net.minecraft.nbt; public class ListTag {}",
                    "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
                    "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { NORTH }",
                    "net/minecraft/world/InteractionHand.java" to "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }",
                    "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
                    "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component {}",
                    "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
                    "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.16.5-to-forge-1.18.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent() + "\n",
            )
            val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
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

    private fun forge1165Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")),
        allowExperimental = true,
    )

    @Test
    fun `unified-v2 definition loads strictly, links all 2293 forge-1_16_5 contracts, and projects reversibility cleanly`() {
        val ruleSet = loadRuleSet()
        assertEquals("forge-1.16.5-to-forge-1.18.2.unified-v2", ruleSet.id)
        assertEquals("forge-1.16.5-to-forge-1.18.2", ruleSet.routeId)
        assertEquals("forge@1.16.5", ruleSet.from)
        assertEquals("forge@1.18.2", ruleSet.to)
        assertEquals("forge1165-forge1182", ruleSet.packId)
        assertEquals(4571, ruleSet.rules.size)
        assertEquals(4568, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(3, ruleSet.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val contracted = ruleSet.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(2293, contracted.size)
        assertEquals(2269, contracted.values.count { it.reversibility == Reversibility.GUARDED })
        assertEquals(24, contracted.values.count { it.reversibility == Reversibility.ONE_WAY })
        for ((cid, rule) in contracted) {
            if (rule.allSources.size > 1) {
                assertEquals(Reversibility.ONE_WAY, rule.reversibility, cid)
                assertIs<ReverseProjection.Refused>(rule.projectReverse())
            } else {
                assertEquals(Reversibility.GUARDED, rule.reversibility, cid)
            }
            assertTrue(GuardType.SOURCE_NAMESPACE in rule.guards, "Missing SOURCE_NAMESPACE on $cid")
            assertTrue(GuardType.TYPE_REFERENCE_ONLY in rule.guards, "Missing TYPE_REFERENCE_ONLY on $cid")
        }
        assertEquals("net.minecraft.nbt.CompoundTag", contracted.getValue("minecraft.compound-tag").target?.owner)
        assertEquals("net.minecraft.world.level.Level", contracted.getValue("minecraft.forge1165.level").target?.owner)
        assertEquals("net.minecraft.world.level.block.entity.BlockEntity", contracted.getValue("minecraft.forge1165.block-entity").target?.owner)
        assertEquals("com.mojang.blaze3d.vertex.PoseStack", contracted.getValue("minecraft.forge1165.pose-stack").target?.owner)
        assertEquals("net.minecraft.world.InteractionHand", contracted.getValue("minecraft.forge1165.interaction-hand").target?.owner)

        // Cross-namespace MCP + Official 1.16.5 -> Mojang 1.18.2 merges are ONE_WAY and refuse inverse projection.
        val intRangeMerge = ruleSet.rules.single {
            it.kind == RuleKind.TYPE_RENAME && it.target?.owner == "net.minecraft.world.level.storage.loot.IntRange"
        }
        assertEquals(Reversibility.ONE_WAY, intRangeMerge.reversibility)
        assertEquals(2, intRangeMerge.allSources.size)
        val mergeInv = assertIs<ReverseProjection.Refused>(intRangeMerge.projectReverse())
        assertEquals(RefusalCode.AMBIGUOUS_TARGET, mergeInv.code)

        // Full rule-set reverse projection has zero collisions across all 4536 GUARDED TYPE_RENAME rules.
        val projections = ruleSet.projectReverse()
        assertEquals(4536, projections.count { it is ReverseProjection.Projected })
        assertEquals(32, projections.count { it is ReverseProjection.Refused })
        assertEquals(3, projections.count { it is ReverseProjection.PairedRequired })

        // Pass adapter route applicability scoping.
        val adapter = UnifiedRulePassAdapter(
            "Forge 1.16.5 Scope Check", 30, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "scope-only"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = emptyList<ResolutionCandidate>()
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) = ResolutionStatus.Unrelated()
            },
            UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )
        assertEquals(ruleSet.rules.size, adapter.registeredRuleIds.size)
        assertTrue(adapter.isApplicable(tempDir, forge1165Context()))
        val otherCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.12.2"), PlatformCoordinate("forge", "1.16.5")),
            allowExperimental = true,
        )
        assertFalse(adapter.isApplicable(tempDir, otherCtx))
    }

    @Test
    fun `typed Java AST shadow pilot matches untouched Forge1165To1182TypedApiPass across 12 contracted types, unrelated symbols, validation, and refusals`() {
        val ruleSet = loadRuleSet()
        val typeRulesBySource = ruleSet.rules
            .filter { it.kind == RuleKind.TYPE_RENAME }
            .flatMap { r -> r.allSources.map { it.owner to r } }
            .toMap()

        val packPasses = RulePacks.create(
            "forge1165-forge1182", forge1165Context(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        )
        val authoritative: Pass = packPasses.single { it.name == "Forge 1.16.5 -> 1.18.2 typed API migration" }
        val validationPass: Pass = packPasses.single { it.name == "Forge 1.16.5 -> 1.18.2 FML tags, AT & validation" }

        fun buildTypedShadow(targetAvailable: (SymbolRef) -> Boolean = { true }): UnifiedRulePassAdapter {
            val parser = JavaParser(
                ParserConfiguration().setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1165-typed-shadow-jp326"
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
                                    val rule = typeRulesBySource[fqn] ?: return@forEachIndexed
                                    if (rule.target?.owner == fqn) return@forEachIndexed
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
                                    if (t.scope.isPresent) return@forEachIndexed
                                    val fqn = importedBySimple[t.nameAsString] ?: return@forEachIndexed
                                    val rule = typeRulesBySource[fqn] ?: return@forEachIndexed
                                    val dst = rule.target!!.owner
                                    if (dst == fqn) return@forEachIndexed
                                    val oldSimple = fqn.substringAfterLast('.')
                                    val newSimple = dst.substringAfterLast('.')
                                    if (oldSimple == newSimple) return@forEachIndexed
                                    val r = t.range.orElseThrow()
                                    val off = offsetOf(lineStarts, r.begin.line, r.begin.column)
                                    val end = offsetOf(lineStarts, r.end.line, r.end.column) + 1
                                    val shadowed = oldSimple in declaredNames
                                    out += ResolutionCandidate(
                                        SourceLocation(file, r.begin.line, r.begin.column, off, end.coerceAtLeast(off), "type:$idx"),
                                        beforeText = t.nameAsString,
                                        observedSymbol = SymbolRef(fqn, namespace = "mcp-srg"),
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
                            "Local type declaration shadows Forge 1.16.5 symbol ${candidate.observedSymbol.owner}",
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
                    val before = Files.readString(file, UTF_8)
                    val cu = parser.parse(before).result.orElseThrow()
                    val impEdits = fileEdits.filter { it.candidate.metadata["kind"] == "import" }
                        .associateBy { it.candidate.location.line to it.candidate.location.column }
                    val typeEdits = fileEdits.filter { it.candidate.metadata["kind"] == "type" }
                        .associateBy { it.candidate.location.line to it.candidate.location.column }

                    val seenImports = linkedSetOf<String>()
                    for (imp in cu.imports.toList()) {
                        val pos = imp.range.orElse(null)?.begin ?: continue
                        val edit = impEdits[pos.line to pos.column]
                        if (edit != null) {
                            val targetFqn = edit.rule.target!!.owner.replace('$', '.')
                            if (seenImports.add(targetFqn)) {
                                imp.setName(targetFqn)
                            } else {
                                imp.remove()
                            }
                        } else if (!imp.isStatic && !imp.isAsterisk) {
                            seenImports += imp.nameAsString
                        }
                    }

                    for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                        val parent = t.parentNode.orElse(null)
                        if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === t) continue
                        val pos = t.range.orElse(null)?.begin ?: continue
                        val edit = typeEdits[pos.line to pos.column] ?: continue
                        val targetFqn = edit.rule.target!!.owner.replace('$', '.')
                        t.setName(targetFqn.substringAfterLast('.'))
                    }

                    val after = cu.toString()
                    if (after != before) {
                        Files.writeString(file, after, UTF_8)
                        changes += Change(
                            projectDir.relativize(file), 1,
                            "Migrate Forge 1.16.5 Java types, members & APIs to Forge 1.18.2",
                            "1.16.5 API", "1.18.2 Mojmap API", Confidence.HIGH, fileEdits.first().rule.id,
                        )
                    }
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.16.5 -> 1.18.2 Typed API", 30, ruleSet, resolver, executor)
        }

        val shadow = buildTypedShadow()
        val positiveFiles = mapOf(
            "src/main/java/com/example/contract/ContractTypes.java" to """
                package com.example.contract;

                import com.mojang.blaze3d.matrix.MatrixStack;
                import com.mojang.blaze3d.vertex.IVertexBuilder;
                import net.minecraft.inventory.container.Container;
                import net.minecraft.nbt.CompoundNBT;
                import net.minecraft.nbt.ListNBT;
                import net.minecraft.tileentity.TileEntity;
                import net.minecraft.util.Direction;
                import net.minecraft.util.Hand;
                import net.minecraft.util.math.BlockPos;
                import net.minecraft.util.text.ITextComponent;
                import net.minecraft.world.World;
                import net.minecraft.world.server.ServerWorld;

                public class ContractTypes {
                    public World world;
                    public ServerWorld serverWorld;
                    public TileEntity tile;
                    public BlockPos pos;
                    public CompoundNBT tag;
                    public ListNBT list;
                    public ITextComponent text;
                    public Container menu;
                    public MatrixStack pose;
                    public IVertexBuilder consumer;
                    public Direction dir;
                    public Hand hand;
                }
            """.trimIndent() + "\n",
        )
        val (posAuth, posShadow) = seedPair("forge1165-typed-positive", positiveFiles)
        val posReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posReport.equivalent, "Typed AST shadow drift: ${posReport.diffs}")
        assertEquals(1, posReport.shadowResult.changeCount)
        // 12 imports + 10 simple-name rewrites (Direction and BlockPos keep simple names).
        assertEquals(22, posReport.shadowResult.acceptedMatches.size)
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("compoundtag") })
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("posestack") })

        // Both authoritative and shadow outputs pass untouched Forge1165To1182FmlValidationPass with 0 errors.
        assertTrue(validationPass.analyze(posAuth).errors.isEmpty())
        assertTrue(validationPass.analyze(posShadow).errors.isEmpty())

        // Idempotent rerun after applying.
        val posRerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posRerun.equivalent, "Typed AST idempotency drift: ${posRerun.diffs}")
        assertEquals(0, posRerun.shadowResult.changeCount)

        // Unrelated user classes with identical simple names stay untouched in both authoritative and shadow.
        val unrelatedFiles = mapOf(
            "src/main/java/com/example/custom/CompoundNBT.java" to "package com.example.custom; public class CompoundNBT {}\n",
            "src/main/java/com/example/custom/TileEntity.java" to "package com.example.custom; public class TileEntity {}\n",
            "src/main/java/com/example/custom/World.java" to "package com.example.custom; public class World {}\n",
            "src/main/java/com/example/custom/MatrixStack.java" to "package com.example.custom; public class MatrixStack {}\n",
            "src/main/java/com/example/use/UnrelatedUser.java" to """
                package com.example.use;

                import com.example.custom.CompoundNBT;
                import com.example.custom.MatrixStack;
                import com.example.custom.TileEntity;
                import com.example.custom.World;

                public class UnrelatedUser {
                    public CompoundNBT tag;
                    public TileEntity tile;
                    public World world;
                    public MatrixStack stack;
                }
            """.trimIndent() + "\n",
        )
        val (unrelAuth, unrelShadow) = seedPair("forge1165-typed-unrelated", unrelatedFiles)
        val unrelReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, unrelAuth, unrelShadow)
        assertTrue(unrelReport.equivalent, "Unrelated symbol drift: ${unrelReport.diffs}")
        assertEquals(0, unrelReport.shadowResult.changeCount)

        // Negative control 1: Missing target SDK refuses closed with zero writes; stale imports caught by validation pass.
        val (_, missingDir) = seedPair(
            "forge1165-typed-missing-sdk",
            mapOf(
                "src/main/java/com/example/stale/Stale.java" to
                    "package com.example.stale;\nimport net.minecraft.nbt.CompoundNBT;\nimport net.minecraft.world.World;\npublic class Stale { public CompoundNBT tag; public World world; }\n",
            ),
        )
        val missingRes = buildTypedShadow(targetAvailable = { false }).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })
        val valErrors = validationPass.analyze(missingDir).errors
        assertTrue(valErrors.any { "CompoundNBT" in it }, valErrors.toString())
        assertTrue(valErrors.any { "net.minecraft.world.World" in it }, valErrors.toString())

        // Negative control 2: Local type shadowing `CompoundNBT` fails closed with [SHADOWED_OWNER] and zero writes.
        val (_, shadowOwnerDir) = seedPair(
            "forge1165-typed-shadowed",
            mapOf(
                "src/main/java/com/example/shadow/CompoundNBT.java" to
                    "package com.example.shadow;\nimport net.minecraft.nbt.CompoundNBT;\npublic class CompoundNBT { public CompoundNBT self; }\n",
            ),
        )
        val shadowedRes = shadow.apply(shadowOwnerDir)
        assertEquals(0, shadowedRes.changeCount)
        assertTrue(shadowedRes.refusals.any { "[SHADOWED_OWNER]" in it.reason })
        assertTrue("import net.minecraft.nbt.CompoundNBT;" in shadowOwnerDir.resolve("src/main/java/com/example/shadow/CompoundNBT.java").readText())

        // Negative control 3: Single-writer overlapping span conflict refuses closed with [CONFLICTING_RULE].
        val conflictDir = tempDir.resolve("forge1165-span-conflict").createDirectories()
        val conflictFile = conflictDir.resolve("src/main/java/Overlap.java").apply {
            parent.createDirectories()
            writeText("import net.minecraft.nbt.CompoundNBT;\n")
        }
        val conflictAdapter = UnifiedRulePassAdapter(
            "Forge 1.16.5 Conflict Check", 30, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "overlap-injector"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 8, 7, 36, "node-a"),
                        "net.minecraft.nbt.CompoundNBT", SymbolRef("net.minecraft.nbt.CompoundNBT", namespace = "mcp-srg"),
                    ),
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 12, 11, 36, "node-b"),
                        "net.minecraft.world.World", SymbolRef("net.minecraft.world.World", namespace = "mcp-srg"),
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
    fun `resource shadow pilot matches untouched Forge1165To1182ResourcePass on pack_mcmeta, loot copy_nbt, Patchouli books, and refusals`() {
        val ruleSet = loadRuleSet()
        val authoritative: Pass = RulePacks.create(
            "forge1165-forge1182", forge1165Context(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        ).single { it.name == "Forge 1.16.5 -> 1.18.2 Resource & Data JSON Migration" }

        fun rewritePackMcmeta(source: String): String {
            val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull() ?: return source
            val pack = parsed["pack"] as? JsonObject ?: return source
            val newPack = LinkedHashMap<String, JsonElement>(pack)
            var changed = false
            val pf = (pack["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (pf == null || pf < 8) {
                newPack["pack_format"] = JsonPrimitive(8)
                changed = true
            }
            val rf = (pack["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (rf != null && rf < 8) {
                newPack["forge:resource_pack_format"] = JsonPrimitive(8)
                changed = true
            }
            val df = (pack["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (df == null || df < 9) {
                newPack["forge:data_pack_format"] = JsonPrimitive(9)
                changed = true
            }
            if (!changed) return source
            return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(parsed + ("pack" to JsonObject(newPack)))) + "\n"
        }

        fun rewriteLootCopyNbt(source: String): String {
            val parsed = runCatching { Json.parseToJsonElement(source) }.getOrNull() ?: return source
            var modified = false
            fun transform(el: JsonElement): JsonElement = when (el) {
                is JsonArray -> JsonArray(el.map(::transform))
                is JsonObject -> {
                    val map = LinkedHashMap<String, JsonElement>()
                    for ((k, v) in el) map[k] = transform(v)
                    val fn = (map["function"] as? JsonPrimitive)?.content
                    if (fn == "minecraft:copy_nbt" || fn == "copy_nbt") {
                        val src = map["source"]
                        if (src is JsonPrimitive && src.isString) {
                            modified = true
                            map["source"] = JsonObject(mapOf("type" to JsonPrimitive("minecraft:context"), "target" to src))
                        }
                    }
                    JsonObject(map)
                }
                else -> el
            }
            val transformed = transform(parsed)
            if (!modified) return source
            return prettyJson.encodeToString(JsonElement.serializer(), transformed) + "\n"
        }

        fun rewritePatchouli(source: String, relDataPath: String): String {
            val normalized = relDataPath.replace('\\', '/').trimStart('/')
            if ("/patchouli_books/" !in "/$normalized") return source
            val namespace = normalized.substringBefore('/')
            if (namespace.isBlank() || namespace == normalized) return source
            val targetKey = when {
                "/entries/" in "/$normalized" -> "category"
                "/categories/" in "/$normalized" -> "parent"
                else -> return source
            }
            val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull() ?: return source
            val value = (parsed[targetKey] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return source
            if (value.isBlank() || ':' in value) return source
            val updated = LinkedHashMap<String, JsonElement>(parsed)
            updated[targetKey] = JsonPrimitive("$namespace:$value")
            return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updated)) + "\n"
        }

        fun buildResourceShadow(sdkAvailable: Boolean = true): UnifiedRulePassAdapter {
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1165-resource-shadow"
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
                                    if ("/loot_tables/" in "/$rel") {
                                        val after = rewriteLootCopyNbt(before)
                                        if (after != before) {
                                            out += ResolutionCandidate(
                                                SourceLocation(file, 1, 1, 0, before.length, "loot:$rel"),
                                                beforeText = "1.16.5 loot",
                                                observedSymbol = SymbolRef("data/*/loot_tables/**/*.json#copy_nbt.source", namespace = "forge-data"),
                                                metadata = mapOf("after" to after, "changeAfter" to "1.18.2 loot"),
                                            )
                                        }
                                    } else if ("/patchouli_books/" in "/$rel") {
                                        val after = rewritePatchouli(before, rel)
                                        if (after != before) {
                                            out += ResolutionCandidate(
                                                SourceLocation(file, 1, 1, 0, before.length, "patchouli:$rel"),
                                                beforeText = "unqualified",
                                                observedSymbol = SymbolRef("data/*/patchouli_books/**/*.json", namespace = "forge-data"),
                                                metadata = mapOf("after" to after, "changeAfter" to "namespaced"),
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

            return UnifiedRulePassAdapter("Shadow Forge 1.16.5 -> 1.18.2 Resources", 20, ruleSet, resolver, executor)
        }

        val shadow = buildResourceShadow()
        val cases = linkedMapOf(
            "forge1165-res-positive" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Demo", "pack_format": 6}}""" + "\n",
                "src/main/resources/data/demo/loot_tables/blocks/crate.json" to """
                    {
                      "type": "minecraft:block",
                      "pools": [
                        {
                          "rolls": 1,
                          "entries": [
                            {
                              "type": "minecraft:item",
                              "name": "demo:crate",
                              "functions": [
                                {
                                  "function": "minecraft:copy_nbt",
                                  "source": "block_entity",
                                  "ops": [{"source": "Items", "target": "BlockEntityTag.Items", "op": "replace"}]
                                }
                              ]
                            }
                          ]
                        }
                      ]
                    }
                """.trimIndent() + "\n",
                "src/main/resources/data/demo/patchouli_books/guide/en_us/entries/intro.json" to
                    """{"name": "Intro", "category": "basics", "icon": "demo:crate"}""" + "\n",
                "src/main/resources/data/demo/patchouli_books/guide/en_us/categories/basics.json" to
                    """{"name": "Basics", "parent": "root", "icon": "demo:crate"}""" + "\n",
            ),
            "forge1165-res-already-1182" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Current", "pack_format": 8, "forge:data_pack_format": 9}}""" + "\n",
                "src/main/resources/data/demo/patchouli_books/guide/en_us/entries/intro.json" to
                    """{"name": "Intro", "category": "demo:basics", "icon": "demo:crate"}""" + "\n",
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
            "forge1165-res-missing-sdk",
            mapOf("src/main/resources/pack.mcmeta" to """{"pack": {"description": "Demo", "pack_format": 6}}""" + "\n"),
        )
        val missingRes = buildResourceShadow(sdkAvailable = false).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.single().reason.contains("[MISSING_TARGET_SDK]"))
        assertTrue("\"pack_format\": 6" in missingDir.resolve("src/main/resources/pack.mcmeta").readText())
    }
}
