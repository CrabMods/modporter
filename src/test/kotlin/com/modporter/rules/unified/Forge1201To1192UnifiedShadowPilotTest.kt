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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Wave 4 non-invasive shadow-equivalence pilot for the `forge-1.20.1-to-forge-1.19.2` backport
 * and bidirectional symmetry verification against `forge-1.19.2-to-forge-1.20.1`.
 *
 * Loads `docs/rules/unified/forge-1.20.1-to-forge-1.19.2.unified-v2.json` alongside
 * `docs/rules/unified/forge-1.19.2-to-forge-1.20.1.unified-v2.json` and verifies:
 * 1. Strict schema v2 integrity, all 12 reviewed contract links (1 forward + 11 reverse-direction),
 *    and exact bidirectional `projectReverse()` symmetry across all 11 shared type renames and
 *    all 4 paired resource rules.
 * 2. Bit-exact Java AST shadow equivalence against untouched `Forge1201ToForge1192TypedApiPass`
 *    across all 11 bidirectional contracted types (with Windows-safe synthetic SDK JARs outside `@TempDir`).
 * 3. Bit-exact resource shadow equivalence against untouched `Forge1201ToForge1192ResourcePass`
 *    on `pack.mcmeta`, `minecraft:any_of` -> `minecraft:alternative`, empty-template
 *    `minecraft:smithing_transform` -> `minecraft:smithing`, and `weather ... <N>s` -> `<N>`,
 *    plus explicit refusal parity on lossy non-empty `template` smithing_transform & `smithing_trim`.
 * 4. Negative controls: unrelated user symbols, shadowed local owner refusal parity,
 *    missing target SDK, and single-writer span conflict refusal.
 */
class Forge1201To1192UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        // Forge1201BackportSdkContext opens JarTypeSolver handles; keep synthetic SDK JARs outside @TempDir on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-unified-f1201-backport-sdk-").also { it.toFile().deleteOnExit() }

        private const val BACKPORT_REL = "docs/rules/unified/forge-1.20.1-to-forge-1.19.2.unified-v2.json"
        private const val FORWARD_REL = "docs/rules/unified/forge-1.19.2-to-forge-1.20.1.unified-v2.json"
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

        private fun loadBackportRuleSet(): UnifiedRuleSet = UnifiedRuleLoader.load(resolveRepoFile(BACKPORT_REL))
        private fun loadForwardRuleSet(): UnifiedRuleSet = UnifiedRuleLoader.load(resolveRepoFile(FORWARD_REL))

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
                "JDK compiler required for synthetic Forge 1.20.1/1.19.2 SDK compilation"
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
            val dir = sdkTempRoot.resolve("paired-backport-sdk").createDirectories()
            val srcJar = compileStubJar(
                dir.resolve("src-1.20.1"),
                dir.resolve("forge-1.20.1.jar"),
                mapOf(
                    "org/joml/Matrix3f.java" to "package org.joml; public class Matrix3f {}",
                    "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f {}",
                    "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf {}",
                    "org/joml/Vector3d.java" to "package org.joml; public class Vector3d {}",
                    "org/joml/Vector3f.java" to "package org.joml; public class Vector3f {}",
                    "org/joml/Vector4f.java" to "package org.joml; public class Vector4f {}",
                    "net/minecraft/client/telemetry/ClientTelemetryManager.java" to "package net.minecraft.client.telemetry; public class ClientTelemetryManager {}",
                    "net/minecraft/client/gui/components/Renderable.java" to "package net.minecraft.client.gui.components; public interface Renderable {}",
                    "net/minecraft/client/resources/model/AtlasSet.java" to "package net.minecraft.client.resources.model; public class AtlasSet {}",
                    "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { GUI }",
                    "net/minecraft/world/level/material/MapColor.java" to "package net.minecraft.world.level.material; public class MapColor {}",
                    "net/minecraftforge/common/extensions/IForgeTransformation.java" to "package net.minecraftforge.common.extensions; public interface IForgeTransformation {}",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.19.2"),
                dir.resolve("forge-1.19.2.jar"),
                mapOf(
                    "com/mojang/math/Matrix3f.java" to "package com.mojang.math; public class Matrix3f {}",
                    "com/mojang/math/Matrix4f.java" to "package com.mojang.math; public class Matrix4f {}",
                    "com/mojang/math/Quaternion.java" to "package com.mojang.math; public class Quaternion {}",
                    "com/mojang/math/Vector3d.java" to "package com.mojang.math; public class Vector3d {}",
                    "com/mojang/math/Vector3f.java" to "package com.mojang.math; public class Vector3f {}",
                    "com/mojang/math/Vector4f.java" to "package com.mojang.math; public class Vector4f {}",
                    "net/minecraft/client/ClientTelemetryManager.java" to "package net.minecraft.client; public class ClientTelemetryManager {}",
                    "net/minecraft/client/gui/components/Widget.java" to "package net.minecraft.client.gui.components; public interface Widget {}",
                    "net/minecraft/client/renderer/texture/AtlasSet.java" to "package net.minecraft.client.renderer.texture; public class AtlasSet {}",
                    "net/minecraft/client/renderer/block/model/ItemTransforms.java" to "package net.minecraft.client.renderer.block.model; public class ItemTransforms { public enum TransformType { GUI } }",
                    "net/minecraft/world/level/material/MaterialColor.java" to "package net.minecraft.world.level.material; public class MaterialColor {}",
                    "net/minecraftforge/client/extensions/IForgeTransformation.java" to "package net.minecraftforge.client.extensions; public interface IForgeTransformation {}",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.20.1-to-forge-1.19.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent() + "\n",
            )
            val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.20.1"), PlatformCoordinate("forge", "1.19.2"))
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

    private fun forge1201BackportContext() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.20.1"), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )

    @Test
    fun `unified-v2 backport proves bidirectional symmetry with 1_19_2`() {
        val backport = loadBackportRuleSet()
        val forward = loadForwardRuleSet()

        assertEquals("forge-1.20.1-to-forge-1.19.2.unified-v2", backport.id)
        assertEquals("forge-1.20.1-to-forge-1.19.2", backport.routeId)
        assertEquals("forge@1.20.1", backport.from)
        assertEquals("forge@1.19.2", backport.to)
        assertEquals("forge1201-forge1192", backport.packId)
        assertEquals(16, backport.rules.size)
        assertEquals(12, backport.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(4, backport.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val backportContracts = backport.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(12, backportContracts.size)
        assertEquals(
            "net.minecraft.client.renderer.block.model.ItemTransforms\$TransformType",
            backportContracts.getValue("minecraft.item-display-context").target?.owner,
        )
        assertTrue(GuardType.SHARED_ENUM_DOMAIN in backportContracts.getValue("minecraft.item-display-context").guards)

        val projections = backport.projectReverse()
        assertEquals(12, projections.count { it is ReverseProjection.Projected })
        assertEquals(0, projections.count { it is ReverseProjection.Refused })
        assertEquals(4, projections.count { it is ReverseProjection.PairedRequired })

        // Verify exact bidirectional symmetry across all 11 shared GUARDED TYPE_RENAME rules.
        val fwdById = forward.rules.associateBy { it.id }
        val revById = backport.rules.associateBy { it.id }
        val pairedTypeRules = forward.rules.filter { it.kind == RuleKind.TYPE_RENAME && it.reverseRuleId != null }
        assertEquals(11, pairedTypeRules.size)
        for (fwdRule in pairedTypeRules) {
            val partnerId = assertNotNull(fwdRule.reverseRuleId)
            val revRule = assertNotNull(revById[partnerId], "Missing backport partner $partnerId")
            assertEquals(fwdRule.id, revRule.reverseRuleId)
            assertEquals(fwdRule.contractId, revRule.contractId)

            val fwdProjected = assertIs<ReverseProjection.Projected>(fwdRule.projectReverse()).rule
            assertEquals(revRule.id, fwdProjected.id)
            assertEquals(revRule.source.owner, fwdProjected.source.owner)
            assertEquals(revRule.target?.owner, fwdProjected.target?.owner)

            val revProjected = assertIs<ReverseProjection.Projected>(revRule.projectReverse()).rule
            assertEquals(fwdRule.id, revProjected.id)
            assertEquals(fwdRule.source.owner, revProjected.source.owner)
            assertEquals(fwdRule.target?.owner, revProjected.target?.owner)
        }

        // Verify exact bidirectional symmetry across all 4 PAIRED RESOURCE_FORMAT rules.
        val pairedResourceRules = backport.rules.filter { it.kind == RuleKind.RESOURCE_FORMAT }
        assertEquals(4, pairedResourceRules.size)
        for (revRes in pairedResourceRules) {
            val fwdPartnerId = assertNotNull(revRes.reverseRuleId)
            val fwdRes = assertNotNull(fwdById[fwdPartnerId], "Missing forward resource partner $fwdPartnerId")
            assertEquals(revRes.id, fwdRes.reverseRuleId)
            val revProj = assertIs<ReverseProjection.PairedRequired>(revRes.projectReverse())
            assertEquals(fwdPartnerId, revProj.reverseRuleId)
            val fwdProj = assertIs<ReverseProjection.PairedRequired>(fwdRes.projectReverse())
            assertEquals(revRes.id, fwdProj.reverseRuleId)
        }

        // Route applicability scoping.
        val adapter = UnifiedRulePassAdapter(
            "Forge 1.20.1 Backport Scope Check", 30, backport,
            object : SymbolResolverAdapter {
                override val backendId = "scope-only"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = emptyList<ResolutionCandidate>()
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) = ResolutionStatus.Unrelated()
            },
            UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )
        assertEquals(16, adapter.registeredRuleIds.size)
        assertTrue(adapter.isApplicable(tempDir, forge1201BackportContext()))
        val otherCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        assertFalse(adapter.isApplicable(tempDir, otherCtx))
    }

    @Test
    fun `typed AST shadow matches Forge1201ToForge1192TypedApiPass`() {
        val ruleSet = loadBackportRuleSet()
        val typeRulesBySource = ruleSet.rules
            .filter { it.kind == RuleKind.TYPE_RENAME }
            .flatMap { r -> r.allSources.map { it.owner to r } }
            .toMap()

        val packPasses = RulePacks.create(
            "forge1201-forge1192", forge1201BackportContext(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        )
        val authoritative: Pass = packPasses.single { it.name == "Forge 1.20.1 -> 1.19.2 typed SDK-verified API migration" }
        val validationPass: Pass = packPasses.single { it.name == "Forge 1.20.1 -> 1.19.2 validation & generated JSON/AT emitter" }

        fun buildTypedShadow(targetAvailable: (SymbolRef) -> Boolean = { true }): UnifiedRulePassAdapter {
            val parser = JavaParser(
                ParserConfiguration().setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1201-backport-typed-shadow-jp326"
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
                                        beforeText = t.nameAsString,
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
                            "Local type declaration shadows Forge 1.20.1 symbol ${candidate.observedSymbol.owner}",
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
                        val orig = imp.nameAsString
                        val targetFqn = edit.rule.target!!.owner.replace('$', '.')
                        imp.setName(targetFqn)
                        changes += Change(
                            projectDir.relativize(file), pos.line,
                            "Rename import $orig -> $targetFqn",
                            orig, targetFqn, Confidence.HIGH, edit.rule.id,
                        )
                    }

                    for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                        val parent = t.parentNode.orElse(null)
                        if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === t) continue
                        val pos = t.range.orElse(null)?.begin ?: continue
                        val edit = typeEdits[pos.line to pos.column] ?: continue
                        val oldSimple = t.nameAsString
                        val newSimple = edit.rule.target!!.owner.replace('$', '.').substringAfterLast('.')
                        t.setName(newSimple)
                        changes += Change(
                            projectDir.relativize(file), pos.line,
                            "Rename type $oldSimple -> $newSimple",
                            oldSimple, newSimple, Confidence.HIGH, edit.rule.id,
                        )
                    }

                    val after = cu.toString()
                    if (after != before) {
                        Files.writeString(file, after, UTF_8)
                    }
                }
                UnifiedExecutionOutcome(changes)
            }

            return UnifiedRulePassAdapter("Shadow Forge 1.20.1 -> 1.19.2 Typed API", 30, ruleSet, resolver, executor)
        }

        val shadow = buildTypedShadow()
        val positiveFiles = mapOf(
            "src/main/java/com/example/contract/ElevenBidirectionalContracts.java" to """
                package com.example.contract;

                import net.minecraft.client.gui.components.Renderable;
                import net.minecraft.client.resources.model.AtlasSet;
                import net.minecraft.client.telemetry.ClientTelemetryManager;
                import net.minecraft.world.level.material.MapColor;
                import net.minecraftforge.common.extensions.IForgeTransformation;
                import org.joml.Matrix3f;
                import org.joml.Matrix4f;
                import org.joml.Quaternionf;
                import org.joml.Vector3d;
                import org.joml.Vector3f;
                import org.joml.Vector4f;

                public class ElevenBidirectionalContracts implements Renderable, IForgeTransformation {
                    public Matrix3f m3;
                    public Matrix4f m4;
                    public Quaternionf q;
                    public Vector3d v3d;
                    public Vector3f v3f;
                    public Vector4f v4f;
                    public ClientTelemetryManager telemetry;
                    public AtlasSet atlas;
                    public MapColor color;
                }
            """.trimIndent() + "\n",
        )
        val (posAuth, posShadow) = seedPair("forge1201-typed-positive", positiveFiles)
        val posReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posReport.equivalent, "Typed AST shadow drift: ${posReport.diffs}")
        // 11 imports + 3 simple-name rewrites (Renderable, Quaternionf, MapColor).
        assertEquals(14, posReport.shadowResult.changeCount)
        assertEquals(14, posReport.shadowResult.acceptedMatches.size)
        assertTrue(validationPass.analyze(posAuth).errors.isEmpty())
        assertTrue(validationPass.analyze(posShadow).errors.isEmpty())

        // Idempotent rerun after applying.
        val posRerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posRerun.equivalent, "Typed AST idempotency drift: ${posRerun.diffs}")
        assertEquals(0, posRerun.shadowResult.changeCount)

        // Unrelated user classes with identical simple names stay untouched.
        val unrelatedFiles = mapOf(
            "src/main/java/com/example/custom/MapColor.java" to "package com.example.custom; public class MapColor {}\n",
            "src/main/java/com/example/custom/Renderable.java" to "package com.example.custom; public interface Renderable {}\n",
            "src/main/java/com/example/custom/Quaternionf.java" to "package com.example.custom; public class Quaternionf {}\n",
            "src/main/java/com/example/use/UnrelatedUser.java" to """
                package com.example.use;

                import com.example.custom.MapColor;
                import com.example.custom.Quaternionf;
                import com.example.custom.Renderable;

                public class UnrelatedUser implements Renderable {
                    public MapColor color;
                    public Quaternionf q;
                }
            """.trimIndent() + "\n",
        )
        val (unrelAuth, unrelShadow) = seedPair("forge1201-typed-unrelated", unrelatedFiles)
        val unrelReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, unrelAuth, unrelShadow)
        assertTrue(unrelReport.equivalent, "Unrelated symbol drift: ${unrelReport.diffs}")
        assertEquals(0, unrelReport.shadowResult.changeCount)

        // Negative control 1: Shadowed local `MapColor` refuses closed with 0 writes on BOTH authoritative and shadow.
        val (shAuth, shShadow) = seedPair(
            "forge1201-typed-shadowed",
            mapOf(
                "src/main/java/com/example/shadow/MapColor.java" to
                    "package com.example.shadow;\nimport net.minecraft.world.level.material.MapColor;\npublic class MapColor { public MapColor self; }\n",
            ),
        )
        val shReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, shAuth, shShadow)
        assertTrue(shReport.equivalent, "Shadowed owner refusal drift: ${shReport.diffs}")
        assertTrue(shReport.authoritativeResult.errorCount > 0)
        assertTrue(shReport.shadowResult.refusals.any { "[SHADOWED_OWNER]" in it.reason })

        // Negative control 2: Missing target SDK refuses closed with zero writes.
        val (_, missingDir) = seedPair(
            "forge1201-typed-missing-sdk",
            mapOf(
                "src/main/java/com/example/missing/Sample.java" to
                    "package com.example.missing;\nimport net.minecraft.world.level.material.MapColor;\npublic class Sample { public MapColor color; }\n",
            ),
        )
        val missingRes = buildTypedShadow(targetAvailable = { false }).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })

        // Negative control 3: Single-writer overlapping span conflict refuses closed with [CONFLICTING_RULE].
        val conflictDir = tempDir.resolve("forge1201-span-conflict").createDirectories()
        val conflictFile = conflictDir.resolve("src/main/java/Overlap.java").apply {
            parent.createDirectories()
            writeText("import net.minecraft.world.level.material.MapColor;\n")
        }
        val conflictAdapter = UnifiedRulePassAdapter(
            "Forge 1.20.1 Backport Conflict Check", 30, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "overlap-injector"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 8, 7, 49, "node-a"),
                        "net.minecraft.world.level.material.MapColor",
                        SymbolRef("net.minecraft.world.level.material.MapColor", namespace = "mojang-mapped"),
                    ),
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 12, 11, 49, "node-b"),
                        "org.joml.Quaternionf",
                        SymbolRef("org.joml.Quaternionf", namespace = "mojang-mapped"),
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
    fun `resource shadow matches Forge1201ToForge1192ResourcePass`() {
        val ruleSet = loadBackportRuleSet()
        val authoritative: Pass = RulePacks.create(
            "forge1201-forge1192", forge1201BackportContext(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        ).single { it.name == "Forge 1.20.1 -> 1.19.2 resource & datapack JSON migration" }

        fun rewritePackMcmeta(before: String): String {
            val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: return before
            val packObj = parsed["pack"] as? JsonObject ?: return before
            val curPackFmt = (packObj["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            val curResFmt = (packObj["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            val curDataFmt = (packObj["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            val curServerDataFmt = (packObj["forge:server_data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            var changed = false
            val newPack = LinkedHashMap<String, JsonElement>(packObj)
            if (curPackFmt == null || curPackFmt != 9) {
                newPack["pack_format"] = JsonPrimitive(9)
                changed = true
            }
            if (curResFmt != null && curResFmt != 9) {
                newPack["forge:resource_pack_format"] = JsonPrimitive(9)
                changed = true
            }
            if (curDataFmt == null || curDataFmt != 10) {
                newPack["forge:data_pack_format"] = JsonPrimitive(10)
                changed = true
            }
            if (curServerDataFmt != null) {
                newPack.remove("forge:server_data_pack_format")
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

        fun rewriteAnyOf(value: JsonElement): Pair<JsonElement, String?> {
            var err: String? = null
            fun walk(el: JsonElement): JsonElement = when (el) {
                is JsonArray -> JsonArray(el.map(::walk))
                is JsonObject -> {
                    val cond = (el["condition"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    if (cond == "minecraft:any_of" || cond == "any_of") {
                        val terms = el["terms"] as? JsonArray
                        val validTerms = terms != null && terms.all {
                            it is JsonObject && (it["condition"] as? JsonPrimitive)?.takeIf { p -> p.isString }?.content != null
                        }
                        if (el.keys != setOf("condition", "terms") || !validTerms) {
                            err = "malformed $cond loot condition"
                            el
                        } else {
                            val targetCond = if (cond.startsWith("minecraft:")) "minecraft:alternative" else "alternative"
                            JsonObject(el.mapValues { (k, v) -> if (k == "condition") JsonPrimitive(targetCond) else walk(v) })
                        }
                    } else JsonObject(el.mapValues { (_, v) -> walk(v) })
                }
                else -> el
            }
            return walk(value) to err
        }

        fun buildResourceShadow(sdkAvailable: Boolean = true): UnifiedRulePassAdapter {
            val weatherRe = Regex("""(?m)^([ \t]*(?:minecraft:)?weather[ \t]+(?:clear|rain|thunder))[ \t]+([0-9]{1,7})s[ \t]*(?=\r?$)""")
            val lootRe = Regex("""data/[^/]+/(loot_tables|loot_modifiers|predicates)/.+\.json""")
            val fnRe = Regex("""data/[^/]+/functions/.+\.mcfunction""")

            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1201-backport-resource-shadow"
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
                                metadata = mapOf("after" to after, "changeAfter" to after.trim()),
                            )
                        }
                    }

                    Files.walk(resRoot).use { stream ->
                        stream.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                            val rel = resRoot.relativize(file).toString().replace('\\', '/')
                            val before = Files.readString(file, UTF_8)
                            when {
                                "/recipes/" in "/$rel" && rel.endsWith(".json") && ("smithing_transform" in before || "smithing_trim" in before) -> {
                                    val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull()
                                    val typeStr = (parsed?.get("type") as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    if (parsed != null && (typeStr == "minecraft:smithing_trim" || typeStr == "smithing_trim")) {
                                        out += ResolutionCandidate(
                                            SourceLocation(file, 1, 1, 0, before.length, "smithing-trim:$rel"),
                                            beforeText = before.trim(),
                                            observedSymbol = SymbolRef("data/*/recipes/*.json#minecraft:smithing_transform", namespace = "forge-data"),
                                            metadata = mapOf("rejectReason" to "$typeStr has no lossless Forge 1.19.2 smithing equivalent"),
                                        )
                                    } else if (parsed != null && (typeStr == "minecraft:smithing_transform" || typeStr == "smithing_transform")) {
                                        val tmpl = parsed["template"]
                                        val isEmptyTemplate = tmpl == null || (tmpl is JsonArray && tmpl.isEmpty())
                                        if (!isEmptyTemplate) {
                                            out += ResolutionCandidate(
                                                SourceLocation(file, 1, 1, 0, before.length, "smithing-lossy:$rel"),
                                                beforeText = before.trim(),
                                                observedSymbol = SymbolRef("data/*/recipes/*.json#minecraft:smithing_transform", namespace = "forge-data"),
                                                metadata = mapOf("rejectReason" to "non-empty template in minecraft:smithing_transform cannot be dropped losslessly"),
                                            )
                                        } else {
                                            val entries = LinkedHashMap<String, JsonElement>(parsed)
                                            entries["type"] = JsonPrimitive("minecraft:smithing")
                                            entries.remove("template")
                                            val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(entries)) + "\n"
                                            out += ResolutionCandidate(
                                                SourceLocation(file, 1, 1, 0, before.length, "smithing:$rel"),
                                                beforeText = before.trim(),
                                                observedSymbol = SymbolRef("data/*/recipes/*.json#minecraft:smithing_transform", namespace = "forge-data"),
                                                metadata = mapOf("after" to after, "changeAfter" to after.trim()),
                                            )
                                        }
                                    }
                                }
                                lootRe.matches(rel) && "any_of" in before -> {
                                    val parsed = runCatching { prettyJson.parseToJsonElement(before) }.getOrNull()
                                    if (parsed != null) {
                                        val (updated, err) = rewriteAnyOf(parsed)
                                        if (err != null) {
                                            out += ResolutionCandidate(
                                                SourceLocation(file, 1, 1, 0, before.length, "loot-bad:$rel"),
                                                beforeText = before.trim(),
                                                observedSymbol = SymbolRef("data/*/(loot_tables|loot_modifiers|predicates)/*.json#minecraft:any_of", namespace = "forge-data"),
                                                metadata = mapOf("rejectReason" to err),
                                            )
                                        } else if (updated != parsed) {
                                            val after = prettyJson.encodeToString(JsonElement.serializer(), updated) + "\n"
                                            out += ResolutionCandidate(
                                                SourceLocation(file, 1, 1, 0, before.length, "loot:$rel"),
                                                beforeText = before.trim(),
                                                observedSymbol = SymbolRef("data/*/(loot_tables|loot_modifiers|predicates)/*.json#minecraft:any_of", namespace = "forge-data"),
                                                metadata = mapOf("after" to after, "changeAfter" to after.trim()),
                                            )
                                        }
                                    }
                                }
                                fnRe.matches(rel) -> {
                                    val after = weatherRe.replace(before) { m ->
                                        val (cmd, raw) = m.destructured
                                        val s = raw.toInt()
                                        if (s in 1..1_000_000) "$cmd $s" else m.value
                                    }
                                    if (after != before) {
                                        out += ResolutionCandidate(
                                            SourceLocation(file, 1, 1, 0, before.length, "fn:$rel"),
                                            beforeText = before.trim(),
                                            observedSymbol = SymbolRef("data/*/functions/*.mcfunction#weather-seconds", namespace = "forge-data"),
                                            metadata = mapOf("after" to after, "changeAfter" to after.trim()),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    return out
                }

                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule): ResolutionStatus {
                    if (candidate.observedSymbol != rule.source) return ResolutionStatus.Unrelated()
                    val rejectReason = candidate.metadata["rejectReason"]
                    if (rejectReason != null) {
                        return ResolutionStatus.Reject(RefusalCode.NON_LOSSLESS_FEATURE, rejectReason)
                    }
                    return ResolutionStatus.Match(satisfiedGuards = rule.guards.toSet())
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

            return UnifiedRulePassAdapter("Shadow Forge 1.20.1 -> 1.19.2 Resources", 20, ruleSet, resolver, executor)
        }

        val shadow = buildResourceShadow()
        val cases = linkedMapOf(
            "forge1201-res-positive" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Demo", "pack_format": 15, "forge:server_data_pack_format": 15}}""" + "\n",
                "src/main/resources/data/demo/loot_tables/blocks/test.json" to
                    """{"pools": [{"entries": [{"type": "minecraft:item", "conditions": [{"condition": "minecraft:any_of", "terms": [{"condition": "minecraft:survives_explosion"}]}]}]}]}""" + "\n",
                "src/main/resources/data/demo/recipes/ok.json" to
                    """{"type": "minecraft:smithing_transform", "template": [], "base": {"item": "minecraft:diamond_sword"}, "addition": {"item": "minecraft:netherite_ingot"}, "result": {"item": "minecraft:netherite_sword"}}""" + "\n",
                "src/main/resources/data/demo/functions/w.mcfunction" to "weather rain 60s\n",
            ),
            "forge1201-res-already-1192" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Current", "pack_format": 9, "forge:data_pack_format": 10}}""" + "\n",
                "src/main/resources/data/demo/functions/w.mcfunction" to "weather rain 60\n",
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

        // Negative control 1: Lossy non-empty smithing template refuses closed on BOTH authoritative and shadow.
        val (lossyAuth, lossyShadow) = seedPair(
            "forge1201-res-lossy-smithing",
            mapOf(
                "src/main/resources/data/demo/recipes/bad.json" to
                    """{"type": "minecraft:smithing_transform", "template": {"item": "minecraft:netherite_upgrade_smithing_template"}, "base": {"item": "minecraft:diamond_sword"}, "addition": {"item": "minecraft:netherite_ingot"}, "result": {"item": "minecraft:netherite_sword"}}""" + "\n",
            ),
        )
        val lossyReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, lossyAuth, lossyShadow)
        assertTrue(lossyReport.equivalent, "Lossy smithing refusal drift: ${lossyReport.diffs}")
        assertTrue(lossyReport.authoritativeResult.errorCount > 0)
        assertTrue(lossyReport.shadowResult.refusals.any { "[NON_LOSSLESS_FEATURE]" in it.reason })

        // Negative control 2: smithing_trim refuses closed on BOTH authoritative and shadow.
        val (trimAuth, trimShadow) = seedPair(
            "forge1201-res-lossy-trim",
            mapOf(
                "src/main/resources/data/demo/recipes/trim.json" to
                    """{"type": "minecraft:smithing_trim", "template": {"item": "minecraft:sentry_armor_trim_smithing_template"}, "base": {"tag": "minecraft:trimmable_armor"}, "addition": {"tag": "minecraft:trim_materials"}}""" + "\n",
            ),
        )
        val trimReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, trimAuth, trimShadow)
        assertTrue(trimReport.equivalent, "Lossy trim refusal drift: ${trimReport.diffs}")
        assertTrue(trimReport.authoritativeResult.errorCount > 0)
        assertTrue(trimReport.shadowResult.refusals.any { "[NON_LOSSLESS_FEATURE]" in it.reason })

        // Negative control 3: Missing target SDK contract blocks all resource writes.
        val (_, missingDir) = seedPair(
            "forge1201-res-missing-sdk",
            mapOf("src/main/resources/pack.mcmeta" to """{"pack": {"description": "Demo", "pack_format": 15}}""" + "\n"),
        )
        val missingRes = buildResourceShadow(sdkAvailable = false).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.single().reason.contains("[MISSING_TARGET_SDK]"))
        assertTrue("\"pack_format\": 15" in missingDir.resolve("src/main/resources/pack.mcmeta").readText())
    }
}
