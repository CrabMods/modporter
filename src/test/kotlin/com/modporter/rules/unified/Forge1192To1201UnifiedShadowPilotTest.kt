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
import kotlinx.serialization.json.buildJsonArray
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
import kotlin.test.assertTrue

/**
 * Wave 4 non-invasive shadow-equivalence pilot for `forge-1.19.2-to-forge-1.20.1`.
 *
 * Loads the committed additive Unified Rule IR v2 definition
 * `docs/rules/unified/forge-1.19.2-to-forge-1.20.1.unified-v2.json` and verifies:
 * 1. Strict schema v2 integrity, all 12 reviewed contract links, symmetric `reverseRuleId` bindings
 *    with `forge-1.20.1-to-forge-1.19.2`, and collision-free reverse projections.
 * 2. Bit-exact Java AST shadow equivalence against untouched `Forge1192ToForge1201TypedApiPass`
 *    across all 12 contracted types (with Windows-safe synthetic SDK JARs kept outside `@TempDir`).
 * 3. Bit-exact resource shadow equivalence against untouched `Forge1192ToForge1201ResourcePass`
 *    for `pack.mcmeta`, smithing recipes, `minecraft:alternative` -> `minecraft:any_of`,
 *    `forge:separate-perspective` -> `forge:separate_transforms`, and weather durations.
 * 4. Negative controls: unrelated user symbols, missing target SDK classes (zero writes on both
 *    authoritative and shadow), shadowed local owner, and single-writer span conflict refusal.
 */
class Forge1192To1201UnifiedShadowPilotTest {
    @TempDir
    lateinit var tempDir: Path

    companion object {
        // Forge1192SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-unified-f1192-sdk-").also { it.toFile().deleteOnExit() }

        private const val UNIFIED_REL = "docs/rules/unified/forge-1.19.2-to-forge-1.20.1.unified-v2.json"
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
                "JDK compiler required for synthetic Forge 1.19.2/1.20.1 SDK compilation"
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

        private fun buildSdkPair(name: String, includeTargets: Boolean): SdkPair {
            val dir = sdkTempRoot.resolve(name).createDirectories()
            val srcJar = compileStubJar(
                dir.resolve("src-1.19.2"),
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
                    "net/minecraft/data/BuiltinRegistries.java" to "package net.minecraft.data; public class BuiltinRegistries {}",
                    "net/minecraft/world/level/material/MaterialColor.java" to "package net.minecraft.world.level.material; public class MaterialColor {}",
                    "net/minecraftforge/client/extensions/IForgeTransformation.java" to "package net.minecraftforge.client.extensions; public interface IForgeTransformation {}",
                ),
            )
            val dstSources = if (includeTargets) {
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
                    "net/minecraft/core/registries/BuiltInRegistries.java" to "package net.minecraft.core.registries; public class BuiltInRegistries {}",
                    "net/minecraft/world/level/material/MapColor.java" to "package net.minecraft.world.level.material; public class MapColor {}",
                    "net/minecraftforge/common/extensions/IForgeTransformation.java" to "package net.minecraftforge.common.extensions; public interface IForgeTransformation {}",
                )
            } else {
                mapOf("net/minecraft/Marker.java" to "package net.minecraft; public class Marker {}")
            }
            val dstJar = compileStubJar(dir.resolve("dst-1.20.1"), dir.resolve("forge-1.20.1.jar"), dstSources)
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.19.2-to-forge-1.20.1",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent() + "\n",
            )
            val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1"))
            val ctx = MigrationEngine.context(plan, allowExperimental = true)
            return checkNotNull(SdkPair.resolve(lock, ctx))
        }

        private val sharedSdkPair: SdkPair by lazy { buildSdkPair("paired-contracts-sdk", includeTargets = true) }
        private val missingTargetSdkPair: SdkPair by lazy { buildSdkPair("missing-target-sdk", includeTargets = false) }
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

    private fun forge1192Context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
        allowExperimental = true,
    )

    @Test
    fun `unified-v2 definition links all 12 forge-1_19_2 contracts`() {
        val ruleSet = loadRuleSet()
        assertEquals("forge-1.19.2-to-forge-1.20.1.unified-v2", ruleSet.id)
        assertEquals("forge-1.19.2-to-forge-1.20.1", ruleSet.routeId)
        assertEquals("forge@1.19.2", ruleSet.from)
        assertEquals("forge@1.20.1", ruleSet.to)
        assertEquals("forge1192-forge1201", ruleSet.packId)
        assertEquals(17, ruleSet.rules.size)
        assertEquals(12, ruleSet.rules.count { it.kind == RuleKind.TYPE_RENAME })
        assertEquals(5, ruleSet.rules.count { it.kind == RuleKind.RESOURCE_FORMAT })

        val contracted = ruleSet.rules.filter { it.contractId != null }.associateBy { it.contractId!! }
        assertEquals(12, contracted.size)
        assertEquals("org.joml.Quaternionf", contracted.getValue("mojang.quaternion").target?.owner)
        assertEquals("net.minecraft.world.level.material.MapColor", contracted.getValue("minecraft.map-color").target?.owner)
        assertEquals("net.minecraft.client.gui.components.Renderable", contracted.getValue("minecraft.gui-renderable").target?.owner)
        assertEquals("net.minecraft.core.registries.BuiltInRegistries", contracted.getValue("minecraft.builtin-registries").target?.owner)
        assertTrue(GuardType.LOADER_API in contracted.getValue("forge.transformation-extension").guards)
        // 11 bidirectional TYPE_RENAME + 4 bidirectional PAIRED RESOURCE_FORMAT link cleanly via reverseRuleId.
        assertEquals(15, ruleSet.rules.count { it.reverseRuleId != null })

        val projections = ruleSet.projectReverse()
        assertEquals(12, projections.count { it is ReverseProjection.Projected })
        assertEquals(0, projections.count { it is ReverseProjection.Refused })
        assertEquals(5, projections.count { it is ReverseProjection.PairedRequired })

        // Pass adapter route applicability scoping.
        val adapter = UnifiedRulePassAdapter(
            "Forge 1.19.2 Scope Check", 30, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "scope-only"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = emptyList<ResolutionCandidate>()
                override fun resolve(candidate: ResolutionCandidate, rule: UnifiedRule) = ResolutionStatus.Unrelated()
            },
            UnifiedRuleExecutor { _, _ -> UnifiedExecutionOutcome(emptyList()) },
        )
        assertEquals(17, adapter.registeredRuleIds.size)
        assertTrue(adapter.isApplicable(tempDir, forge1192Context()))
        val otherCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.20.1"), PlatformCoordinate("forge", "1.19.2")),
            allowExperimental = true,
        )
        assertFalse(adapter.isApplicable(tempDir, otherCtx))
    }

    @Test
    fun `typed AST shadow matches Forge1192ToForge1201TypedApiPass`() {
        val ruleSet = loadRuleSet()
        val typeRulesBySource = ruleSet.rules
            .filter { it.kind == RuleKind.TYPE_RENAME }
            .flatMap { r -> r.allSources.map { it.owner to r } }
            .toMap()

        val packPasses = RulePacks.create(
            "forge1192-forge1201", forge1192Context(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        )
        val authoritative: Pass = packPasses.single { it.name == "Forge 1.19.2 -> 1.20.1 typed Java AST migration" }
        val validationPass: Pass = packPasses.single { it.name == "Forge 1.19.2 -> 1.20.1 validation & generated JSON/AT emitter" }

        fun buildTypedShadow(targetAvailable: (SymbolRef) -> Boolean = { true }): UnifiedRulePassAdapter {
            val parser = JavaParser(
                ParserConfiguration().setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1192-typed-shadow-jp326"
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
                            "Local type declaration shadows Forge 1.19.2 symbol ${candidate.observedSymbol.owner}",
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
                            "Remap class import $orig -> $targetFqn",
                            orig, targetFqn, Confidence.HIGH, edit.rule.id,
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
                            "Remap type reference $beforeType -> $newSimple",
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

            return UnifiedRulePassAdapter("Shadow Forge 1.19.2 -> 1.20.1 Typed API", 30, ruleSet, resolver, executor)
        }

        val shadow = buildTypedShadow()
        val positiveFiles = mapOf(
            "src/main/java/com/example/contract/AllTwelveContracts.java" to """
                package com.example.contract;

                import com.mojang.math.Matrix3f;
                import com.mojang.math.Matrix4f;
                import com.mojang.math.Quaternion;
                import com.mojang.math.Vector3d;
                import com.mojang.math.Vector3f;
                import com.mojang.math.Vector4f;
                import net.minecraft.client.ClientTelemetryManager;
                import net.minecraft.client.gui.components.Widget;
                import net.minecraft.client.renderer.texture.AtlasSet;
                import net.minecraft.data.BuiltinRegistries;
                import net.minecraft.world.level.material.MaterialColor;
                import net.minecraftforge.client.extensions.IForgeTransformation;

                public class AllTwelveContracts implements Widget, IForgeTransformation {
                    public Matrix3f m3;
                    public Matrix4f m4;
                    public Quaternion q;
                    public Vector3d v3d;
                    public Vector3f v3f;
                    public Vector4f v4f;
                    public ClientTelemetryManager telemetry;
                    public AtlasSet atlas;
                    public BuiltinRegistries registries;
                    public MaterialColor color;
                }
            """.trimIndent() + "\n",
        )
        val (posAuth, posShadow) = seedPair("forge1192-typed-positive", positiveFiles)
        val posReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posReport.equivalent, "Typed AST shadow drift: ${posReport.diffs}")
        // 12 imports + 4 simple-name type rewrites (Widget, Quaternion, BuiltinRegistries, MaterialColor).
        assertEquals(16, posReport.shadowResult.changeCount)
        assertEquals(16, posReport.shadowResult.acceptedMatches.size)
        assertTrue(validationPass.analyze(posAuth).errors.isEmpty())
        assertTrue(validationPass.analyze(posShadow).errors.isEmpty())

        // Idempotent rerun after applying.
        val posRerun = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, posAuth, posShadow)
        assertTrue(posRerun.equivalent, "Typed AST idempotency drift: ${posRerun.diffs}")
        assertEquals(0, posRerun.shadowResult.changeCount)

        // Unrelated user classes with identical simple names stay untouched.
        val unrelatedFiles = mapOf(
            "src/main/java/com/example/custom/MaterialColor.java" to "package com.example.custom; public class MaterialColor {}\n",
            "src/main/java/com/example/custom/Widget.java" to "package com.example.custom; public interface Widget {}\n",
            "src/main/java/com/example/custom/Quaternion.java" to "package com.example.custom; public class Quaternion {}\n",
            "src/main/java/com/example/use/UnrelatedUser.java" to """
                package com.example.use;

                import com.example.custom.MaterialColor;
                import com.example.custom.Quaternion;
                import com.example.custom.Widget;

                public class UnrelatedUser implements Widget {
                    public MaterialColor color;
                    public Quaternion q;
                }
            """.trimIndent() + "\n",
        )
        val (unrelAuth, unrelShadow) = seedPair("forge1192-typed-unrelated", unrelatedFiles)
        val unrelReport = UnifiedRuleShadowComparator.compareApply(authoritative, shadow, unrelAuth, unrelShadow)
        assertTrue(unrelReport.equivalent, "Unrelated symbol drift: ${unrelReport.diffs}")
        assertEquals(0, unrelReport.shadowResult.changeCount)

        // Negative control 1: Missing target SDK classes refuse rewrites with zero file writes on both sides.
        val authMissingTarget: Pass = RulePacks.create(
            "forge1192-forge1201", forge1192Context(), PipelineOptions(offline = true, sdkPair = missingTargetSdkPair)
        ).single { it.name == "Forge 1.19.2 -> 1.20.1 typed Java AST migration" }
        val (missAuth, missShadow) = seedPair(
            "forge1192-typed-missing-sdk",
            mapOf(
                "src/main/java/com/example/missing/MissingTarget.java" to
                    "package com.example.missing;\nimport net.minecraft.world.level.material.MaterialColor;\npublic class MissingTarget { public MaterialColor color; }\n",
            ),
        )
        val authMissRes = authMissingTarget.apply(missAuth)
        val shadowMissRes = buildTypedShadow(targetAvailable = { false }).apply(missShadow)
        assertEquals(0, authMissRes.changeCount)
        assertEquals(0, shadowMissRes.changeCount)
        assertTrue(shadowMissRes.refusals.any { "[MISSING_TARGET_SDK]" in it.reason })
        assertEquals(
            missAuth.resolve("src/main/java/com/example/missing/MissingTarget.java").readText(),
            missShadow.resolve("src/main/java/com/example/missing/MissingTarget.java").readText(),
        )

        // Negative control 2: Local type shadowing `MaterialColor` fails closed with [SHADOWED_OWNER] and zero writes.
        val (_, shadowOwnerDir) = seedPair(
            "forge1192-typed-shadowed",
            mapOf(
                "src/main/java/com/example/shadow/MaterialColor.java" to
                    "package com.example.shadow;\nimport net.minecraft.world.level.material.MaterialColor;\npublic class MaterialColor { public MaterialColor self; }\n",
            ),
        )
        val shadowedRes = shadow.apply(shadowOwnerDir)
        assertEquals(0, shadowedRes.changeCount)
        assertTrue(shadowedRes.refusals.any { "[SHADOWED_OWNER]" in it.reason })
        assertTrue("import net.minecraft.world.level.material.MaterialColor;" in shadowOwnerDir.resolve("src/main/java/com/example/shadow/MaterialColor.java").readText())

        // Negative control 3: Single-writer overlapping span conflict refuses closed with [CONFLICTING_RULE].
        val conflictDir = tempDir.resolve("forge1192-span-conflict").createDirectories()
        val conflictFile = conflictDir.resolve("src/main/java/Overlap.java").apply {
            parent.createDirectories()
            writeText("import net.minecraft.world.level.material.MaterialColor;\n")
        }
        val conflictAdapter = UnifiedRulePassAdapter(
            "Forge 1.19.2 Conflict Check", 30, ruleSet,
            object : SymbolResolverAdapter {
                override val backendId = "overlap-injector"
                override fun isTargetSdkSymbolAvailable(target: SymbolRef) = true
                override fun discoverCandidates(projectDir: Path, ruleSet: UnifiedRuleSet) = listOf(
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 8, 7, 54, "node-a"),
                        "net.minecraft.world.level.material.MaterialColor",
                        SymbolRef("net.minecraft.world.level.material.MaterialColor", namespace = "mojang-mapped"),
                    ),
                    ResolutionCandidate(
                        SourceLocation(conflictFile, 1, 12, 11, 54, "node-b"),
                        "com.mojang.math.Quaternion",
                        SymbolRef("com.mojang.math.Quaternion", namespace = "mojang-mapped"),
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
    fun `resource shadow matches Forge1192ToForge1201ResourcePass`() {
        val ruleSet = loadRuleSet()
        val authoritative: Pass = RulePacks.create(
            "forge1192-forge1201", forge1192Context(), PipelineOptions(offline = true, sdkPair = sharedSdkPair)
        ).single { it.name == "Forge 1.19.2 -> 1.20.1 resource & datapack JSON migration" }

        fun rewritePackMcmeta(before: String): String {
            val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: return before
            val packObj = parsed["pack"] as? JsonObject ?: return before
            val curPackFmt = (packObj["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            val curResFmt = (packObj["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            val curDataFmt = (packObj["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            val curServerDataFmt = (packObj["forge:server_data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            var changed = false
            val newPack = LinkedHashMap<String, JsonElement>(packObj)
            if (curPackFmt == null || curPackFmt < 15) {
                newPack["pack_format"] = JsonPrimitive(15)
                changed = true
            }
            if (curResFmt != null && curResFmt < 15) {
                newPack["forge:resource_pack_format"] = JsonPrimitive(15)
                changed = true
            }
            if (curDataFmt != null && curDataFmt < 15) {
                newPack["forge:data_pack_format"] = JsonPrimitive(15)
                changed = true
            }
            if (curServerDataFmt != null && curServerDataFmt < 15) {
                newPack["forge:server_data_pack_format"] = JsonPrimitive(15)
                changed = true
            }
            if (curDataFmt == null && curServerDataFmt == null) {
                newPack["forge:server_data_pack_format"] = JsonPrimitive(15)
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

        fun rewriteConditions(value: JsonElement): JsonElement = when (value) {
            is JsonArray -> JsonArray(value.map(::rewriteConditions))
            is JsonObject -> JsonObject(value.mapValues { (key, child) ->
                if (key == "condition" && child == JsonPrimitive("minecraft:alternative") && value["terms"] is JsonArray) {
                    JsonPrimitive("minecraft:any_of")
                } else rewriteConditions(child)
            })
            else -> value
        }

        fun buildResourceShadow(sdkAvailable: Boolean = true): UnifiedRulePassAdapter {
            val weatherRe = Regex("""(?m)^([ \t]*(?:minecraft:)?weather[ \t]+(?:clear|rain|thunder))[ \t]+([0-9]{1,7})[ \t]*(?=\r?$)""")
            val lootRe = Regex("""data/[^/]+/(loot_tables|loot_modifiers|predicates)/.+\.json""")
            val modelRe = Regex("""assets/[^/]+/models/.+\.json""")
            val fnRe = Regex("""data/[^/]+/functions/.+\.mcfunction""")

            val resolver = object : SymbolResolverAdapter {
                override val backendId = "forge1192-resource-shadow"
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
                                "/recipes/" in "/$rel" && rel.endsWith(".json") -> {
                                    val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull()
                                    val typeStr = (parsed?.get("type") as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    if (parsed != null && (typeStr == "minecraft:smithing" || typeStr == "smithing")) {
                                        val entries = LinkedHashMap<String, JsonElement>(parsed)
                                        entries["type"] = JsonPrimitive("minecraft:smithing_transform")
                                        if (!entries.containsKey("template")) entries["template"] = buildJsonArray { }
                                        val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(entries)) + "\n"
                                        if (after != before) {
                                            out += ResolutionCandidate(
                                                SourceLocation(file, 1, 1, 0, before.length, "smithing:$rel"),
                                                beforeText = before.trim(),
                                                observedSymbol = SymbolRef("data/*/recipes/*.json#minecraft:smithing", namespace = "forge-data"),
                                                metadata = mapOf("after" to after, "changeAfter" to after.trim()),
                                            )
                                        }
                                    }
                                }
                                lootRe.matches(rel) && "minecraft:alternative" in before -> {
                                    val parsed = runCatching { prettyJson.parseToJsonElement(before) }.getOrNull()
                                    val updated = parsed?.let(::rewriteConditions)
                                    if (parsed != null && updated != null && parsed != updated) {
                                        val after = prettyJson.encodeToString(JsonElement.serializer(), updated) + "\n"
                                        out += ResolutionCandidate(
                                            SourceLocation(file, 1, 1, 0, before.length, "loot:$rel"),
                                            beforeText = before.trim(),
                                            observedSymbol = SymbolRef("data/*/(loot_tables|loot_modifiers|predicates)/*.json#minecraft:alternative", namespace = "forge-data"),
                                            metadata = mapOf("after" to after, "changeAfter" to after.trim()),
                                        )
                                    }
                                }
                                modelRe.matches(rel) && "forge:separate-perspective" in before -> {
                                    val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull()
                                    if (parsed != null && parsed["loader"] == JsonPrimitive("forge:separate-perspective") &&
                                        parsed["base"] is JsonObject && parsed["perspectives"] is JsonObject
                                    ) {
                                        val updated = JsonObject(parsed + ("loader" to JsonPrimitive("forge:separate_transforms")))
                                        val after = prettyJson.encodeToString(JsonElement.serializer(), updated) + "\n"
                                        out += ResolutionCandidate(
                                            SourceLocation(file, 1, 1, 0, before.length, "model:$rel"),
                                            beforeText = before.trim(),
                                            observedSymbol = SymbolRef("assets/*/models/*.json#forge:separate-perspective", namespace = "forge-resource"),
                                            metadata = mapOf("after" to after, "changeAfter" to after.trim()),
                                        )
                                    }
                                }
                                fnRe.matches(rel) -> {
                                    val after = weatherRe.replace(before) { m ->
                                        val (cmd, raw) = m.destructured
                                        when (val s = raw.toInt()) {
                                            0 -> cmd
                                            in 1..1_000_000 -> "$cmd ${s}s"
                                            else -> m.value
                                        }
                                    }
                                    if (after != before) {
                                        out += ResolutionCandidate(
                                            SourceLocation(file, 1, 1, 0, before.length, "fn:$rel"),
                                            beforeText = before.trim(),
                                            observedSymbol = SymbolRef("data/*/functions/*.mcfunction#weather", namespace = "forge-data"),
                                            metadata = mapOf("after" to after, "changeAfter" to after.trim()),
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

            return UnifiedRulePassAdapter("Shadow Forge 1.19.2 -> 1.20.1 Resources", 20, ruleSet, resolver, executor)
        }

        val shadow = buildResourceShadow()
        val cases = linkedMapOf(
            "forge1192-res-positive" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Demo", "pack_format": 9, "forge:data_pack_format": 10}}""" + "\n",
                "src/main/resources/data/demo/recipes/upgrade.json" to
                    """{"type": "minecraft:smithing", "base": {"item": "minecraft:diamond_sword"}, "addition": {"item": "minecraft:netherite_ingot"}, "result": {"item": "minecraft:netherite_sword"}}""" + "\n",
                "src/main/resources/data/demo/loot_tables/blocks/crate.json" to
                    """{"pools": [{"entries": [{"type": "minecraft:item", "conditions": [{"condition": "minecraft:alternative", "terms": [{"condition": "minecraft:survives_explosion"}]}]}]}]}""" + "\n",
                "src/main/resources/assets/demo/models/item/lens.json" to
                    """{"loader": "forge:separate-perspective", "base": {"parent": "minecraft:item/generated"}, "perspectives": {"gui": {"parent": "minecraft:item/generated"}}}""" + "\n",
                "src/main/resources/data/demo/functions/weather.mcfunction" to "weather rain 60\nweather clear 0\n",
            ),
            "forge1192-res-already-1201" to mapOf(
                "src/main/resources/pack.mcmeta" to """{"pack": {"description": "Current", "pack_format": 15, "forge:server_data_pack_format": 15}}""" + "\n",
                "src/main/resources/data/demo/functions/weather.mcfunction" to "weather rain 60s\n",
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
            "forge1192-res-missing-sdk",
            mapOf("src/main/resources/pack.mcmeta" to """{"pack": {"description": "Demo", "pack_format": 9}}""" + "\n"),
        )
        val missingRes = buildResourceShadow(sdkAvailable = false).apply(missingDir)
        assertEquals(0, missingRes.changeCount)
        assertTrue(missingRes.refusals.single().reason.contains("[MISSING_TARGET_SDK]"))
        assertTrue("\"pack_format\": 9" in missingDir.resolve("src/main/resources/pack.mcmeta").readText())
    }
}
