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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Wave 3 non-invasive shadow-equivalence pilot for `forge-1.12.2-to-forge-1.16.5`.
 *
 * Loads the committed additive Unified Rule IR v2 definition
 * `docs/rules/unified/forge-1.12.2-to-forge-1.16.5.unified-v2.json` and verifies:
 * 1. Strict schema v2 integrity, all 38 reviewed contract links (27 guarded + 11 one-way merges),
 *    and collision-free reverse projections.
 * 2. Bit-exact Java AST shadow equivalence against untouched `Forge1122To1165TypedApiPass`
 *    (with Windows-safe synthetic SDK JARs kept outside JUnit `@TempDir`).
 * 3. Bit-exact resource shadow equivalence against untouched `Forge1122To1165ResourcesAndDatapackPass`
 *    for `.lang` -> `.json` key upgrades and singular texture path relocation.
 * 4. Negative controls: unrelated user symbols, missing target SDK, shadowed local owner,
 *    and single-writer span conflict refusal.
 */
class Forge1122To1165UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        // Forge1122SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-unified-f1122-sdk-").also { it.toFile().deleteOnExit() }

        private const val UNIFIED_REL = "docs/rules/unified/forge-1.12.2-to-forge-1.16.5.unified-v2.json"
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
                "JDK compiler required for synthetic Forge 1.12.2/1.16.5 SDK compilation"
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
                dir.resolve("src-1.12.2"),
                dir.resolve("forge-1.12.2.jar"),
                mapOf(
                    "net/minecraft/block/state/IBlockState.java" to "package net.minecraft.block.state; public interface IBlockState {}",
                    "net/minecraft/block/BlockLog.java" to "package net.minecraft.block; public class BlockLog {}",
                    "net/minecraft/block/BlockLiquid.java" to "package net.minecraft.block; public class BlockLiquid {}",
                    "net/minecraft/entity/EntityLivingBase.java" to "package net.minecraft.entity; public class EntityLivingBase {}",
                    "net/minecraft/entity/player/EntityPlayer.java" to "package net.minecraft.entity.player; public class EntityPlayer extends net.minecraft.entity.EntityLivingBase {}",
                    "net/minecraft/nbt/NBTTagCompound.java" to "package net.minecraft.nbt; public class NBTTagCompound {}",
                    "net/minecraft/nbt/NBTTagList.java" to "package net.minecraft.nbt; public class NBTTagList {}",
                    "net/minecraft/util/EnumFacing.java" to "package net.minecraft.util; public enum EnumFacing { NORTH }",
                    "net/minecraft/util/EnumHand.java" to "package net.minecraft.util; public enum EnumHand { MAIN_HAND }",
                    "net/minecraftforge/fml/relauncher/Side.java" to "package net.minecraftforge.fml.relauncher; public enum Side { CLIENT, SERVER }",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.16.5"),
                dir.resolve("forge-1.16.5.jar"),
                mapOf(
                    "net/minecraft/block/BlockState.java" to "package net.minecraft.block; public class BlockState {}",
                    "net/minecraft/block/RotatedPillarBlock.java" to "package net.minecraft.block; public class RotatedPillarBlock {}",
                    "net/minecraft/block/FlowingFluidBlock.java" to "package net.minecraft.block; public class FlowingFluidBlock {}",
                    "net/minecraft/entity/LivingEntity.java" to "package net.minecraft.entity; public class LivingEntity {}",
                    "net/minecraft/entity/player/PlayerEntity.java" to "package net.minecraft.entity.player; public class PlayerEntity extends net.minecraft.entity.LivingEntity {}",
                    "net/minecraft/nbt/CompoundNBT.java" to "package net.minecraft.nbt; public class CompoundNBT {}",
                    "net/minecraft/nbt/ListNBT.java" to "package net.minecraft.nbt; public class ListNBT {}",
                    "net/minecraft/util/Direction.java" to "package net.minecraft.util; public enum Direction { NORTH }",
                    "net/minecraft/util/Hand.java" to "package net.minecraft.util; public enum Hand { MAIN_HAND }",
                    "net/minecraftforge/api/distmarker/Dist.java" to "package net.minecraftforge.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.12.2-to-forge-1.16.5",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent() + "\n",
            )
            val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.12.2"), PlatformCoordinate("forge", "1.16.5"))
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

    private fun forge1122Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.12.2"), PlatformCoordinate("forge", "1.16.5")),
        allowExperimental = true,
    )

    @Test
    fun `unified-v2 definition loads strictly, links all 133 forge-1_12_2 contracts, and projects reversibility cleanly`() {
        val ruleSet = loadRuleSet()
        assertEquals("forge-1.12.2-to-forge-1.16.5.unified-v2", ruleSet.id)
        assertEquals("forge-1.12.2-to-forge-1.16.5", ruleSet.routeId)
        assertEquals("forge@1.12.2", ruleSet.from)
        assertEquals("forge@1.16.5", ruleSet.to)
        assertEquals("forge1122-forge1165", ruleSet.packId)
        assertEquals(587, ruleSet.rules.size)
        assertEquals(582, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(1, ruleSet.rules.count { it.kind == RuleKind.METADATA_MAPPING })
        assertEquals(4, ruleSet.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val contracted = ruleSet.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(133, contracted.size)
        assertEquals(122, contracted.values.count { it.reversibility == Reversibility.GUARDED })
        assertEquals(11, contracted.values.count { it.reversibility == Reversibility.ONE_WAY })

        assertEquals("net.minecraft.block.BlockState", contracted.getValue("minecraft.block-state").target?.owner)
        assertEquals("net.minecraft.nbt.CompoundNBT", contracted.getValue("minecraft.nbt-tag-compound").target?.owner)
        assertEquals("net.minecraft.util.Direction", contracted.getValue("minecraft.forge1122.direction").target?.owner)
        assertEquals("net.minecraftforge.api.distmarker.Dist", contracted.getValue("forge.forge1122.side-to-dist").target?.owner)
        assertTrue(GuardType.LOADER_API in contracted.getValue("forge.forge1122.side-to-dist").guards)

        // One-way many-to-one merge contracts refuse inverse projection with AMBIGUOUS_TARGET.
        for (mergeId in listOf(
            "forge.forge1122.common-setup-event",
            "forge.forge1122.registries",
            "minecraft.rotated-pillar-block",
            "minecraft.forge1122.flowing-fluid-block",
        )) {
            val mergeRule = contracted.getValue(mergeId)
            assertEquals(Reversibility.ONE_WAY, mergeRule.reversibility)
            assertTrue(mergeRule.allSources.size >= 3, mergeId)
            val inv = assertIs<ReverseProjection.Refused>(mergeRule.projectReverse())
            assertEquals(RefusalCode.AMBIGUOUS_TARGET, inv.code)
        }

        // Full rule-set reverse projection has zero collisions across all 556 GUARDED TYPE_RENAME rules.
        val projections = ruleSet.projectReverse()
        assertEquals(556, projections.count { it is ReverseProjection.Projected })
        assertEquals(26, projections.count { it is ReverseProjection.Refused })
        assertEquals(5, projections.count { it is ReverseProjection.PairedRequired })

        // Pass adapter route applicability scoping.
        val adapter = UnifiedRulePassAdapter(
            "Forge 1.12.2 Scope Check", 30, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "scope-only"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = emptyList<ResolutionCandidate>()
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) = ResolutionStatus.Unrelated()
            },
            UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )
        assertEquals(ruleSet.rules.size, adapter.registeredRuleIds.size)
        assertTrue(adapter.isApplicable(tempDir, forge1122Context()))
        val otherCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.8.9"), PlatformCoordinate("forge", "1.12.2")),
            allowExperimental = true,
        )
        assertFalse(adapter.isApplicable(tempDir, otherCtx))
    }

    @Test
    fun `typed Java AST shadow pilot matches untouched Forge1122To1165TypedApiPass across guarded and merged contracts, unrelated symbols, and refusals`() {
        val ruleSet = loadRuleSet()
        val typeRulesBySource = ruleSet.rules
            .filter { it.kind == RuleKind.TYPE_RENAME }
            .flatMap { r -> r.allSources.map { it.owner to r } }
            .toMap()

        val authoritative: Pass = RulePacks.create(
            "forge1122-forge1165", forge1122Context(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        ).single { it.name == "Forge 1.12.2 to 1.16.5 typed API migration" }

        fun buildTypedShadow(targetAvailable: (SymbolRef) -> Boolean = { true }): UnifiedRulePassAdapter {
            val parser = JavaParser(
                ParserConfiguration().setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            )
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1122-typed-shadow-jp326"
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
                            "Local type declaration shadows Forge 1.12.2 symbol ${candidate.observedSymbol.owner}",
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
                            "Migrate 1.12.2 API types and contracts to 1.16.5",
                            before, after, Confidence.HIGH, fileEdits.first().rule.id,
                        )
                    }
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.12.2 -> 1.16.5 Typed API", 30, ruleSet, resolver, executor)
        }

        val shadow = buildTypedShadow()
        val positiveFiles = mapOf(
            "src/main/java/com/example/contracts/OwnedContracts.java" to """
                package com.example.contracts;

                import net.minecraft.block.BlockLiquid;
                import net.minecraft.block.BlockLog;
                import net.minecraft.block.state.IBlockState;
                import net.minecraft.entity.EntityLivingBase;
                import net.minecraft.entity.player.EntityPlayer;
                import net.minecraft.nbt.NBTTagCompound;
                import net.minecraft.nbt.NBTTagList;
                import net.minecraft.util.EnumFacing;
                import net.minecraft.util.EnumHand;
                import net.minecraftforge.fml.relauncher.Side;

                public class OwnedContracts {
                    public IBlockState state;
                    public BlockLog log;
                    public BlockLiquid liquid;
                    public NBTTagCompound tag;
                    public NBTTagList list;
                    public EnumFacing facing;
                    public EnumHand hand;
                    public EntityLivingBase living;
                    public EntityPlayer player;
                    public Side side;
                }
            """.trimIndent() + "\n",
        )
        val (posAuth, posShadow) = seedPair("forge1122-typed-positive", positiveFiles)
        val posReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posReport.equivalent, "Typed AST shadow drift: ${posReport.diffs}")
        assertEquals(1, posReport.shadowResult.changeCount)
        assertEquals(20, posReport.shadowResult.acceptedMatches.size)
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("blockstate") })
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("rotatedpillarblock") })
        assertTrue(posReport.shadowResult.acceptedMatches.any { it.contains("flowingfluidblock") })

        // Idempotent rerun after applying.
        val posRerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posRerun.equivalent, "Typed AST idempotency drift: ${posRerun.diffs}")
        assertEquals(0, posRerun.shadowResult.changeCount)

        // Unrelated user classes with identical simple names stay untouched in both authoritative and shadow.
        val unrelatedFiles = mapOf(
            "src/main/java/com/example/custom/IBlockState.java" to "package com.example.custom; public interface IBlockState {}\n",
            "src/main/java/com/example/custom/NBTTagCompound.java" to "package com.example.custom; public class NBTTagCompound {}\n",
            "src/main/java/com/example/custom/EnumFacing.java" to "package com.example.custom; public enum EnumFacing { NORTH }\n",
            "src/main/java/com/example/custom/BlockLog.java" to "package com.example.custom; public class BlockLog {}\n",
            "src/main/java/com/example/use/UnrelatedContracts.java" to """
                package com.example.use;

                import com.example.custom.BlockLog;
                import com.example.custom.EnumFacing;
                import com.example.custom.IBlockState;
                import com.example.custom.NBTTagCompound;

                public class UnrelatedContracts {
                    public IBlockState state;
                    public NBTTagCompound tag;
                    public EnumFacing facing;
                    public BlockLog log;
                }
            """.trimIndent() + "\n",
        )
        val (unrelAuth, unrelShadow) = seedPair("forge1122-typed-unrelated", unrelatedFiles)
        val unrelReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, unrelAuth, unrelShadow)
        assertTrue(unrelReport.equivalent, "Unrelated symbol drift: ${unrelReport.diffs}")
        assertEquals(0, unrelReport.shadowResult.changeCount)

        // Negative control 1: Missing target SDK refuses closed with zero writes.
        val (_, missingDir) = seedPair(
            "forge1122-typed-missing-sdk",
            mapOf(
                "src/main/java/com/example/missing/Sample.java" to
                    "package com.example.missing;\nimport net.minecraft.nbt.NBTTagCompound;\npublic class Sample { public NBTTagCompound tag; }\n",
            ),
        )
        val missingRes = buildTypedShadow(targetAvailable = { false }).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })
        assertTrue("import net.minecraft.nbt.NBTTagCompound;" in missingDir.resolve("src/main/java/com/example/missing/Sample.java").readText())

        // Negative control 2: Local type shadowing `NBTTagCompound` fails closed with [SHADOWED_OWNER] and zero writes.
        val (_, shadowOwnerDir) = seedPair(
            "forge1122-typed-shadowed",
            mapOf(
                "src/main/java/com/example/shadow/NBTTagCompound.java" to
                    "package com.example.shadow;\nimport net.minecraft.nbt.NBTTagCompound;\npublic class NBTTagCompound { public NBTTagCompound self; }\n",
            ),
        )
        val shadowedRes = shadow.apply(shadowOwnerDir)
        assertEquals(0, shadowedRes.changeCount)
        assertTrue(shadowedRes.refusals.any { "[SHADOWED_OWNER]" in it.reason })
        assertTrue("import net.minecraft.nbt.NBTTagCompound;" in shadowOwnerDir.resolve("src/main/java/com/example/shadow/NBTTagCompound.java").readText())

        // Negative control 3: Single-writer overlapping span conflict refuses closed with [CONFLICTING_RULE].
        val conflictDir = tempDir.resolve("forge1122-span-conflict").createDirectories()
        val conflictFile = conflictDir.resolve("src/main/java/Overlap.java").apply {
            parent.createDirectories()
            writeText("import net.minecraft.nbt.NBTTagCompound;\n")
        }
        val conflictAdapter = UnifiedRulePassAdapter(
            "Forge 1.12.2 Conflict Check", 30, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "overlap-injector"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 8, 7, 39, "node-a"),
                        "net.minecraft.nbt.NBTTagCompound", SymbolRef("net.minecraft.nbt.NBTTagCompound", namespace = "mcp-srg"),
                    ),
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 12, 11, 39, "node-b"),
                        "net.minecraft.util.EnumFacing", SymbolRef("net.minecraft.util.EnumFacing", namespace = "mcp-srg"),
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
    fun `resource shadow pilot matches untouched Forge1122To1165ResourcesAndDatapackPass on lang JSON conversion, texture singularization, and refusals`() {
        val ruleSet = loadRuleSet()
        val authoritative: Pass = RulePacks.create(
            "forge1122-forge1165", forge1122Context(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        ).single { it.name == "Forge 1.12.2 to 1.16.5 resources and datapack" }

        fun convertLangToJson(raw: String, ns: String): String {
            val out = buildJsonObject {
                raw.lineSequence().forEach { line ->
                    if (!line.startsWith('#')) {
                        val eq = line.indexOf('=')
                        if (eq >= 0) {
                            val k = line.substring(0, eq)
                            val v = line.substring(eq + 1)
                            val upgraded = when {
                                k.startsWith("item.") && k.endsWith(".name") -> {
                                    val mid = k.removePrefix("item.").removeSuffix(".name")
                                    if ('.' !in mid) "item.$ns.${mid.lowercase()}" else k
                                }
                                k.startsWith("tile.") && k.endsWith(".name") -> {
                                    val mid = k.removePrefix("tile.").removeSuffix(".name")
                                    if ('.' !in mid) "block.$ns.${mid.lowercase()}" else k
                                }
                                k.startsWith("entity.") && k.endsWith(".name") -> {
                                    val mid = k.removePrefix("entity.").removeSuffix(".name").substringAfter('.')
                                    "entity.$ns.${mid.lowercase()}"
                                }
                                else -> k
                            }
                            put(upgraded, JsonPrimitive(v))
                        }
                    }
                }
            }
            return prettyJson.encodeToString(JsonObject.serializer(), out) + "\n"
        }

        fun buildResourceShadow(sdkAvailable: Boolean = true): UnifiedRulePassAdapter {
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1122-resource-shadow"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = sdkAvailable

                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet): List<ResolutionCandidate> {
                    val assetsRoot = projectDir.resolve("src/main/resources/assets")
                    if (!assetsRoot.isDirectory()) return emptyList()
                    val out = mutableListOf<ResolutionCandidate>()
                    val namespaces = Files.list(assetsRoot).use { s ->
                        s.filter { Files.isDirectory(it) }.sorted().toList()
                    }
                    for (nsDir in namespaces) {
                        val ns = nsDir.fileName.toString().lowercase()
                        val texRoot = nsDir.resolve("textures")
                        for ((legacySub, modernSub) in listOf("blocks" to "block", "items" to "item")) {
                            val oldDir = texRoot.resolve(legacySub)
                            if (!oldDir.isDirectory()) continue
                            Files.walk(oldDir).use { stream ->
                                stream.filter { Files.isRegularFile(it) }.sorted().forEach { oldFile ->
                                    val rel = oldDir.relativize(oldFile).toString().replace('\\', '/').lowercase()
                                    val newFile = texRoot.resolve(modernSub).resolve(rel)
                                    out += ResolutionCandidate(
                                        SourceLocation(oldFile, 1, 1, 0, 1, "tex:$legacySub:$rel"),
                                        beforeText = oldFile.toString(),
                                        observedSymbol = SymbolRef("assets/*/textures/{blocks,items}/*", namespace = "forge-resource"),
                                        outputPath = newFile,
                                        metadata = mapOf("op" to "move", "dest" to newFile.toString()),
                                    )
                                }
                            }
                        }

                        val langDir = nsDir.resolve("lang")
                        if (langDir.isDirectory()) {
                            Files.list(langDir).use { stream ->
                                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".lang", ignoreCase = true) }
                                    .sorted()
                                    .forEach { langFile ->
                                        val before = Files.readString(langFile, UTF_8)
                                        val jsonName = langFile.fileName.toString().removeSuffix(".lang").lowercase() + ".json"
                                        val targetJson = langFile.resolveSibling(jsonName)
                                        val body = convertLangToJson(before, ns)
                                        out += ResolutionCandidate(
                                            SourceLocation(langFile, 1, 1, 0, before.length, "lang:$ns:$jsonName"),
                                            beforeText = langFile.toString(),
                                            observedSymbol = SymbolRef("assets/*/lang/*.lang", namespace = "forge-resource"),
                                            outputPath = targetJson,
                                            metadata = mapOf("op" to "lang", "dest" to targetJson.toString(), "body" to body),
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
                    val src = edit.candidate.location.file
                    val dst = Path.of(edit.candidate.metadata.getValue("dest"))
                    dst.parent?.let { Files.createDirectories(it) }
                    when (edit.candidate.metadata.getValue("op")) {
                        "move" -> {
                            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
                            Change(projectDir.relativize(dst), 1, edit.description, src.toString(), dst.toString(), edit.rule.confidence, edit.rule.id)
                        }
                        "lang" -> {
                            val body = edit.candidate.metadata.getValue("body")
                            Files.writeString(dst, body, UTF_8)
                            if (src != dst) Files.deleteIfExists(src)
                            Change(projectDir.relativize(dst), 1, edit.description, src.toString(), body, edit.rule.confidence, edit.rule.id)
                        }
                        else -> error("Unsupported resource op: ${edit.candidate.metadata["op"]}")
                    }
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.12.2 -> 1.16.5 Resources", 40, ruleSet, resolver, executor)
        }

        val shadow = buildResourceShadow()
        val cases = linkedMapOf(
            "forge1122-res-positive" to mapOf(
                "src/main/resources/assets/demo/lang/en_us.lang" to
                    "item.ruby.name=Ruby\ntile.ruby_ore.name=Ruby Ore\nentity.demo.golem.name=Ruby Golem\n",
                "src/main/resources/assets/demo/textures/blocks/ruby_ore.png" to "png-block-bytes",
                "src/main/resources/assets/demo/textures/items/ruby.png" to "png-item-bytes",
            ),
            "forge1122-res-already-1165" to mapOf(
                "src/main/resources/assets/demo/lang/en_us.json" to "{\n    \"item.demo.ruby\": \"Ruby\"\n}\n",
                "src/main/resources/assets/demo/textures/block/ruby_ore.png" to "png-block-bytes",
                "src/main/resources/assets/demo/textures/item/ruby.png" to "png-item-bytes",
            ),
        )
        fun normalizeChangeSites(root: Path, changes: List<Change>): List<List<String>> {
            val prefix = root.toAbsolutePath().normalize().toString()
            return changes.map { ch ->
                listOf(
                    UnifiedPlan.relativizeSafe(root, ch.file).toString().replace('\\', '/'),
                    ch.line.toString(),
                    ch.before.replace(prefix, "<project>").replace('\\', '/'),
                    ch.after.replace(prefix, "<project>").replace('\\', '/'),
                )
            }.sortedBy { it.joinToString("|") }
        }

        for ((name, files) in cases) {
            val (authDir, shadowDir) = seedPair(name, files)
            val report = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            // Untouched Forge1122To1165ResourcesAndDatapackPass embeds absolute temp root paths in Change.before/after;
            // assert zero file-tree/content/blocking diffs and exact equality after normalizing project roots.
            val nonPathDiffs = report.diffs.filterNot { it.startsWith("Change-site mismatch:") }
            assertTrue(nonPathDiffs.isEmpty(), "Resource file/content shadow drift in $name: $nonPathDiffs")
            assertEquals(
                normalizeChangeSites(authDir, report.authoritativeResult.changes),
                normalizeChangeSites(shadowDir, report.shadowResult.changes),
                "Normalized ChangeSite drift in $name",
            )
            val rerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, authDir, shadowDir)
            assertTrue(rerun.equivalent, "Resource idempotency drift in $name: ${rerun.diffs}")
            assertEquals(0, rerun.shadowResult.changeCount)
        }

        // Negative control: missing target SDK contract blocks all resource writes.
        val (_, missingDir) = seedPair(
            "forge1122-res-missing-sdk",
            mapOf("src/main/resources/assets/demo/lang/en_us.lang" to "item.ruby.name=Ruby\n"),
        )
        val missingRes = buildResourceShadow(sdkAvailable = false).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.single().reason.contains("[MISSING_TARGET_SDK]"))
        assertTrue(missingDir.resolve("src/main/resources/assets/demo/lang/en_us.lang").isRegularFile())
        assertFalse(missingDir.resolve("src/main/resources/assets/demo/lang/en_us.json").isRegularFile())
    }
}
