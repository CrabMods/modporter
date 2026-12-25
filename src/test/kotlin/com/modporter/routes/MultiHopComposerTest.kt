package com.modporter.routes

import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.modporter.cli.MultiHopCommand
import com.modporter.cli.PortCommand
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfile
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.rules.RulePackDescriptor
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class MultiHopComposerTest {

    @TempDir
    lateinit var tempDir: Path

    private val f1710 = PlatformCoordinate("forge", "1.7.10")
    private val f1165 = PlatformCoordinate("forge", "1.16.5")
    private val f1182 = PlatformCoordinate("forge", "1.18.2")
    private val f1192 = PlatformCoordinate("forge", "1.19.2")
    private val f1201 = PlatformCoordinate("forge", "1.20.1")
    private val neo1211 = PlatformCoordinate("neoforge", "1.21.1")
    private val neo2612 = PlatformCoordinate("neoforge", "26.1.2")
    private val fab1201 = PlatformCoordinate("fabric", "1.20.1")
    private val fab2612 = PlatformCoordinate("fabric", "26.1.2")

    private fun createValidJar(path: Path, entryName: String, content: String): Path {
        path.parent.createDirectories()
        ZipOutputStream(Files.newOutputStream(path)).use { zip ->
            zip.putNextEntry(ZipEntry(entryName))
            zip.write(content.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return path
    }

    private fun createProducerJar(name: String = "modporter-test-all.jar"): Pair<Path, String> {
        val jar = createValidJar(tempDir.resolve(name), "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
        return jar to MultiHopComposer.sha256File(jar)
    }

    private fun createSdkLock(dirName: String, routeId: String): Path {
        val dir = tempDir.resolve(dirName).createDirectories()
        val srcJar = createValidJar(dir.resolve("source.jar"), "src/Marker.txt", "src-$routeId")
        val tgtJar = createValidJar(dir.resolve("target.jar"), "tgt/Marker.txt", "tgt-$routeId")
        val libJar = createValidJar(dir.resolve("lib.jar"), "lib/Marker.txt", "lib-$routeId")
        val srcSha = MultiHopComposer.sha256File(srcJar)
        val tgtSha = MultiHopComposer.sha256File(tgtJar)
        val libSha = MultiHopComposer.sha256File(libJar)
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "$routeId",
              "source": { "path": "source.jar", "sha256": "$srcSha" },
              "target": { "path": "target.jar", "sha256": "$tgtSha" },
              "sourceClasspath": [ { "path": "lib.jar", "sha256": "$libSha" } ],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        return lock
    }

    private fun writeSdkLockMap(name: String, entries: Map<String, Path>): Path {
        val mapFile = tempDir.resolve(name)
        val relEntries = entries.mapValues { (_, path) ->
            mapFile.parent.relativize(path).toString().replace('\\', '/')
        }
        mapFile.writeText(Json.encodeToString(relEntries))
        return mapFile
    }

    private fun createSampleMod(name: String, mcVersion: String, stage: String): Path {
        val root = tempDir.resolve(name).createDirectories()
        root.resolve("gradle.properties").writeText("minecraft_version=$mcVersion\n")
        root.resolve(".git").writeText("gitdir: /ignored\n")
        val javaFile = root.resolve("src/main/java/com/example/SampleMod.java")
        javaFile.parent.createDirectories()
        javaFile.writeText(
            """
            package com.example;
            import net.minecraftforge.common.MinecraftForge;
            public class SampleMod {
                public static final String STAGE = "$stage";
                void init() { MinecraftForge.EVENT_BUS.register(this); }
            }
            """.trimIndent() + "\n"
        )
        return root
    }

    private fun snapshot(root: Path): Map<String, String> = Files.walk(root).use { stream ->
        stream.filter { it.isRegularFile() }.toList()
            .associate { root.relativize(it).toString().replace('\\', '/') to it.readText() }
    }

    private fun syntheticTransformingRunner(
        invokedEdges: MutableList<String> = mutableListOf(),
        failOnEdge: String? = null,
        failureMode: String = "refusal"
    ): MultiHopRunner {
        return MultiHopRunner(
            registeredRoutes = MigrationRoutes.all,
            profileLookup = PlatformProfiles::get,
            rulePackLookup = RulePacks::descriptor,
            sdkResolver = SdkPair::resolve,
            hopExecutor = { projectDir, context, options ->
                invokedEdges += context.route.id
                val requiresSdk = context.route.rulePacks.any { RulePacks.descriptor(it).requiresSdkPair }
                if (requiresSdk) assertNotNull(options.sdkPair, "Expected verified SdkPair for ${context.route.id}")

                if (context.route.id == failOnEdge) {
                    val javaFile = projectDir.resolve("src/main/java/com/example/SampleMod.java")
                    when (failureMode) {
                        "exception" -> throw IllegalStateException("Synthetic pass explosion on ${context.route.id}")
                        "skipped" -> return@MultiHopRunner PipelineResult(
                            passResults = listOf(
                                PassResult(
                                    passName = "Synthetic ${context.route.id}",
                                    changes = emptyList(),
                                    skipped = listOf("$javaFile: unsupported syntax")
                                )
                            ),
                            dryRun = false,
                            pipelineName = context.route.id,
                            migrationContext = context
                        )
                        else -> return@MultiHopRunner PipelineResult(
                            passResults = listOf(
                                PassResult(
                                    passName = "Synthetic ${context.route.id}",
                                    changes = emptyList(),
                                    refusals = listOf(
                                        RuleRefusal(
                                            ruleId = "synthetic.unmapped.api",
                                            file = javaFile,
                                            line = 4,
                                            reason = "Target SDK lacks lossless mapping for ${context.route.id}"
                                        )
                                    )
                                )
                            ),
                            dryRun = false,
                            pipelineName = context.route.id,
                            migrationContext = context
                        )
                    }
                }

                val javaFile = projectDir.resolve("src/main/java/com/example/SampleMod.java")
                val before = javaFile.readText()
                val after = before.replace(
                    Regex("""STAGE = "[^"]+""""),
                    """STAGE = "${context.target.platform}""""
                )
                javaFile.writeText(after)
                projectDir.resolve("gradle.properties").writeText("minecraft_version=${context.target.coordinate.minecraft}\n")
                projectDir.resolve("hop-marker-${context.route.id}.txt").writeText("applied ${context.route.id}\n")

                PipelineResult(
                    passResults = listOf(
                        PassResult(
                            passName = "Synthetic ${context.route.id}",
                            changes = listOf(
                                Change(
                                    file = javaFile,
                                    line = 4,
                                    description = "Advance stage to ${context.target.platform}",
                                    before = "STAGE",
                                    after = context.target.platform,
                                    confidence = Confidence.HIGH,
                                    ruleId = "synthetic.stage.advance"
                                )
                            )
                        )
                    ),
                    dryRun = false,
                    pipelineName = context.route.id,
                    migrationContext = context
                )
            }
        )
    }

    @Test
    fun `positive 2-hop synthetic chain isolates intermediates binds SDK locks and verifies receipt`() {
        val src = createSampleMod("mod-2hop-src", "1.18.2", "forge@1.18.2")
        val srcBefore = snapshot(src)
        val (producerJar, producerSha) = createProducerJar("producer-2hop.jar")
        val lock1 = createSdkLock("sdk-1182-1192", "forge-1.18.2-to-forge-1.19.2")
        val lock2 = createSdkLock("sdk-1192-1201", "forge-1.19.2-to-forge-1.20.1")
        val lockMap = writeSdkLockMap(
            "locks-2hop.json",
            mapOf(
                "forge-1.18.2-to-forge-1.19.2" to lock1,
                "forge-1.19.2-to-forge-1.20.1" to lock2
            )
        )

        val invoked = mutableListOf<String>()
        val runner = syntheticTransformingRunner(invoked)
        val plan = runner.planShortest(f1182, f1201, allowExperimental = true)
        assertEquals(listOf("forge-1.18.2-to-forge-1.19.2", "forge-1.19.2-to-forge-1.20.1"), plan.steps.map { it.id })

        val intermediateRoot = tempDir.resolve("inter-2hop")
        val finalOut = tempDir.resolve("out-2hop")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = intermediateRoot,
                plan = plan,
                finalOutputDir = finalOut,
                sdkLockMapFile = lockMap,
                producerJar = producerJar,
                offline = true
            )
        )

        assertEquals(listOf("forge-1.18.2-to-forge-1.19.2", "forge-1.19.2-to-forge-1.20.1"), invoked)
        assertEquals(srcBefore, snapshot(src), "Source project must never be mutated")

        val hop1Dir = intermediateRoot.resolve("hop-01-forge-1.18.2-to-forge-1.19.2/project")
        val hop2Dir = intermediateRoot.resolve("hop-02-forge-1.19.2-to-forge-1.20.1/project")
        assertTrue(hop1Dir.resolve("src/main/java/com/example/SampleMod.java").readText().contains("forge@1.19.2"))
        assertFalse(hop1Dir.resolve("hop-marker-forge-1.19.2-to-forge-1.20.1.txt").exists(), "Hop 1 dir must not be overwritten by Hop 2")
        assertTrue(hop2Dir.resolve("src/main/java/com/example/SampleMod.java").readText().contains("forge@1.20.1"))
        assertTrue(hop2Dir.resolve("hop-marker-forge-1.18.2-to-forge-1.19.2.txt").exists())
        assertTrue(hop2Dir.resolve("hop-marker-forge-1.19.2-to-forge-1.20.1.txt").exists())
        assertEquals(snapshot(hop2Dir), snapshot(finalOut))

        val receipt = outcome.receipt
        assertEquals(MultiHopComposer.RECEIPT_SCHEMA, receipt.schema)
        assertEquals(MultiHopComposer.STATUS_COMPLETED, receipt.status)
        assertEquals(producerSha, receipt.producerSha256)
        assertEquals(2, receipt.hops.size)
        assertEquals(receipt.sourceInventorySha256, receipt.hops[0].inputInventorySha256)
        assertEquals(receipt.hops[0].outputInventorySha256, receipt.hops[1].inputInventorySha256)
        assertEquals(receipt.hops[1].outputInventorySha256, receipt.finalOutputInventorySha256)
        assertNotEquals(receipt.hops[0].inputInventorySha256, receipt.hops[0].outputInventorySha256)
        assertEquals(MultiHopComposer.sha256File(lock1), receipt.hops[0].sdkLockSha256)
        assertEquals(MultiHopComposer.sha256File(lock2), receipt.hops[1].sdkLockSha256)
        assertEquals(mapOf("forge1182-forge1192" to RulePacks.descriptor("forge1182-forge1192").revision), receipt.hops[0].rulePackRevisions)
        assertEquals(mapOf("forge1192-forge1201" to RulePacks.descriptor("forge1192-forge1201").revision), receipt.hops[1].rulePackRevisions)
        assertTrue(receipt.hops.all { it.status == MultiHopComposer.HOP_STATUS_PASSED && it.errorCount == 0 && it.refusalCount == 0 && it.changeCount == 1 })

        val verified = MultiHopComposer.verifyReceipt(outcome.receiptPath, expectedProducerSha256 = producerSha)
        assertEquals(2, verified.verifiedHops)

        // Verify via CLI --verify-multihop-receipt too.
        MultiHopCommand().parse(
            listOf(
                "--verify-multihop-receipt", outcome.receiptPath.toString(),
                "--expected-producer-sha256", producerSha
            )
        )
    }

    @Test
    fun `positive 3-hop synthetic chain succeeds via shortest and explicit edge sequences`() {
        val src = createSampleMod("mod-3hop-src", "1.16.5", "forge@1.16.5")
        val srcBefore = snapshot(src)
        val (producerJar, producerSha) = createProducerJar("producer-3hop.jar")
        val lock1 = createSdkLock("sdk3-1165-1182", "forge-1.16.5-to-forge-1.18.2")
        val lock2 = createSdkLock("sdk3-1182-1192", "forge-1.18.2-to-forge-1.19.2")
        val lock3 = createSdkLock("sdk3-1192-1201", "forge-1.19.2-to-forge-1.20.1")
        val lockMap = writeSdkLockMap(
            "locks-3hop.json",
            mapOf(
                "forge-1.16.5-to-forge-1.18.2" to lock1,
                "forge-1.18.2-to-forge-1.19.2" to lock2,
                "forge-1.19.2-to-forge-1.20.1" to lock3
            )
        )

        val expectedEdges = listOf(
            "forge-1.16.5-to-forge-1.18.2",
            "forge-1.18.2-to-forge-1.19.2",
            "forge-1.19.2-to-forge-1.20.1"
        )
        val shortestPlan = MultiHopComposer.planShortest(f1165, f1201, allowExperimental = true)
        val explicitPlan = MultiHopComposer.planExplicit(expectedEdges, f1165, f1201, allowExperimental = true)
        assertEquals(expectedEdges, shortestPlan.steps.map { it.id })
        assertEquals(shortestPlan, explicitPlan)

        val invoked = mutableListOf<String>()
        val runner = syntheticTransformingRunner(invoked)
        val intermediateRoot = tempDir.resolve("inter-3hop")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = intermediateRoot,
                plan = explicitPlan,
                sdkLockMapFile = lockMap,
                producerJar = producerJar,
                offline = true
            )
        )

        assertEquals(expectedEdges, invoked)
        assertEquals(srcBefore, snapshot(src))
        assertEquals(3, outcome.receipt.hops.size)
        assertNull(outcome.receipt.finalOutputDir)
        assertEquals(outcome.receipt.hops[0].outputInventorySha256, outcome.receipt.hops[1].inputInventorySha256)
        assertEquals(outcome.receipt.hops[1].outputInventorySha256, outcome.receipt.hops[2].inputInventorySha256)
        assertTrue(outcome.finalProjectDir.resolve("src/main/java/com/example/SampleMod.java").readText().contains("forge@1.20.1"))

        val verified = MultiHopComposer.verifyReceipt(outcome.receiptPath, expectedProducerSha256 = producerSha)
        assertEquals(3, verified.verifiedHops)
    }

    @Test
    fun `rejects skipped Minecraft versions unregistered edges disabled routes cycles and non-experimental`() {
        val base = assertNotNull(MigrationRoutes.get("forge-1.18.2-to-forge-1.19.2"))
        val skipEdge = base.copy(
            id = "forge-1.18.2-to-forge-1.20.1-skip",
            from = "forge@1.18.2",
            to = "forge@1.20.1",
            status = RouteStatus.AVAILABLE,
            aliases = emptyList()
        )
        val nextEdge = assertNotNull(MigrationRoutes.get("forge-1.20.1-to-neoforge-1.21.1"))
        val plannedEdge = base.copy(
            id = "forge-1.19.2-to-forge-1.20.1-planned",
            from = "forge@1.19.2",
            to = "forge@1.20.1",
            status = RouteStatus.PLANNED,
            aliases = emptyList()
        )
        val syntheticCatalog = listOf(skipEdge, nextEdge, base.copy(status = RouteStatus.AVAILABLE), plannedEdge)
        val customRunner = MultiHopRunner(
            registeredRoutes = syntheticCatalog,
            profileLookup = PlatformProfiles::get,
            rulePackLookup = RulePacks::descriptor,
            sdkResolver = { _, _ -> null },
            hopExecutor = { _, _, _ -> error("must not execute") }
        )

        // Skipped version rejected in direct plan, shortest search, and explicit edge list.
        val skipError = assertFailsWith<IllegalArgumentException> {
            customRunner.planExplicit(listOf(skipEdge.id, nextEdge.id), f1182, neo1211, allowExperimental = true)
        }
        assertTrue(skipError.message!!.contains("skips Minecraft versions"), skipError.message)

        val shortestSkipError = assertFailsWith<IllegalArgumentException> {
            customRunner.planShortest(f1182, neo1211, allowExperimental = true)
        }
        assertTrue(
            shortestSkipError.message!!.contains("disabled/planned") || shortestSkipError.message!!.contains("version-skipping"),
            shortestSkipError.message
        )

        // Catalog with ONLY skipping edge -> specifically calls out version-skipping.
        val skipOnlyRunner = MultiHopRunner(
            registeredRoutes = listOf(skipEdge, nextEdge),
            profileLookup = PlatformProfiles::get,
            rulePackLookup = RulePacks::descriptor,
            sdkResolver = { _, _ -> null },
            hopExecutor = { _, _, _ -> error("must not execute") }
        )
        val skipOnlyError = assertFailsWith<IllegalArgumentException> {
            skipOnlyRunner.planShortest(f1182, neo1211, allowExperimental = true)
        }
        assertTrue(skipOnlyError.message!!.contains("version-skipping"), skipOnlyError.message)

        // Unregistered edge rejected.
        val unregError = assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.planExplicit(listOf("forge-1.18.2-to-forge-1.19.2", "does-not-exist"), allowExperimental = true)
        }
        assertTrue(unregError.message!!.contains("Unregistered"), unregError.message)

        // Disabled / PLANNED edge rejected.
        val plannedError = assertFailsWith<IllegalArgumentException> {
            customRunner.planExplicit(listOf(base.id, plannedEdge.id), allowExperimental = true)
        }
        assertTrue(plannedError.message!!.contains("Disabled/planned"), plannedError.message)

        // Non-experimental refusal on real chain forge@1.20.1 -> neoforge@26.1.2.
        val expError = assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.planShortest(f1201, neo2612, allowExperimental = false)
        }
        assertTrue(expError.message!!.contains("--experimental"), expError.message)

        val expExplicitError = assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.planExplicit(
                listOf("forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.1.2"),
                allowExperimental = false
            )
        }
        assertTrue(expExplicitError.message!!.contains("--experimental"), expExplicitError.message)

        // Cycles rejected (real registered 1.19.2 <-> 1.20.1 bidirectional cycle).
        val cycle2Error = assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.planExplicit(
                listOf("forge-1.19.2-to-forge-1.20.1", "forge-1.20.1-to-forge-1.19.2"),
                allowExperimental = true
            )
        }
        assertTrue(cycle2Error.message!!.contains("identical") || cycle2Error.message!!.contains("Cycle"), cycle2Error.message)

        val cycle3Error = assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.planExplicit(
                listOf(
                    "forge-1.18.2-to-forge-1.19.2",
                    "forge-1.19.2-to-forge-1.20.1",
                    "forge-1.20.1-to-forge-1.19.2"
                ),
                allowExperimental = true
            )
        }
        assertTrue(cycle3Error.message!!.contains("Cycle"), cycle3Error.message)

        // Discontiguous chain rejected.
        val discontigError = assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.planExplicit(
                listOf("forge-1.16.5-to-forge-1.18.2", "forge-1.19.2-to-forge-1.20.1"),
                allowExperimental = true
            )
        }
        assertTrue(discontigError.message!!.contains("Discontiguous"), discontigError.message)

        // Shortest-path search over real cyclic graph (1.19.2 <-> 1.20.1) still resolves acyclic path cleanly.
        val acyclicPlan = MultiHopComposer.planShortest(f1182, neo1211, allowExperimental = true)
        assertEquals(
            listOf("forge-1.18.2-to-forge-1.19.2", "forge-1.19.2-to-forge-1.20.1", "forge-1.20.1-to-neoforge-1.21.1"),
            acyclicPlan.steps.map { it.id }
        )
    }

    @Test
    fun `missing or invalid SDK lock fails upfront before Hop 1 starts`() {
        val src = createSampleMod("mod-sdk-check", "1.18.2", "forge@1.18.2")
        val (producerJar, _) = createProducerJar("producer-sdk.jar")
        val lock1 = createSdkLock("sdk-only-hop1", "forge-1.18.2-to-forge-1.19.2")
        val partialLockMap = writeSdkLockMap("locks-partial.json", mapOf("forge-1.18.2-to-forge-1.19.2" to lock1))
        val wrongRouteMap = writeSdkLockMap(
            "locks-wrong-route.json",
            mapOf(
                "forge-1.18.2-to-forge-1.19.2" to lock1,
                "forge-1.19.2-to-forge-1.20.1" to lock1 // wrong route field inside sdk.json!
            )
        )

        val invoked = mutableListOf<String>()
        val runner = syntheticTransformingRunner(invoked)
        val plan = runner.planShortest(f1182, f1201, allowExperimental = true)

        // 1. Omitting --sdk-lock-map completely fails upfront.
        val interNoMap = tempDir.resolve("inter-no-map")
        val err1 = assertFailsWith<IllegalArgumentException> {
            runner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = interNoMap,
                    plan = plan,
                    producerJar = producerJar
                )
            )
        }
        assertTrue(err1.message!!.contains("--sdk-lock-map"), err1.message)
        assertTrue(invoked.isEmpty(), "No hop may execute when SDK lock map is missing")
        assertFalse(interNoMap.exists(), "Intermediate root must not be created before upfront validation passes")

        // 2. Missing Hop 2 entry in --sdk-lock-map fails upfront before Hop 1 runs.
        val interPartial = tempDir.resolve("inter-partial-map")
        val err2 = assertFailsWith<IllegalArgumentException> {
            runner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = interPartial,
                    plan = plan,
                    sdkLockMapFile = partialLockMap,
                    producerJar = producerJar
                )
            )
        }
        assertTrue(err2.message!!.contains("forge-1.19.2-to-forge-1.20.1"), err2.message)
        assertTrue(invoked.isEmpty(), "Hop 1 must not execute when Hop 2 lacks an SDK lock")
        assertFalse(interPartial.exists())

        // 3. Mismatched route inside Hop 2's sdk.json fails upfront before Hop 1 runs.
        val interWrong = tempDir.resolve("inter-wrong-route")
        assertFailsWith<IllegalArgumentException> {
            runner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = interWrong,
                    plan = plan,
                    sdkLockMapFile = wrongRouteMap,
                    producerJar = producerJar
                )
            )
        }
        assertTrue(invoked.isEmpty(), "Hop 1 must not execute when Hop 2's SDK lock is invalid")
        assertFalse(interWrong.exists())

        // 4. Providing an SDK lock for a route that does NOT require one fails upfront.
        val nonSdkPlan = runner.planShortest(f1201, neo2612, allowExperimental = true)
        val unexpectedLock = createSdkLock("sdk-unexpected", "forge-1.20.1-to-neoforge-1.21.1")
        val unexpectedMap = writeSdkLockMap("locks-unexpected.json", mapOf("forge-1.20.1-to-neoforge-1.21.1" to unexpectedLock))
        val interUnexpected = tempDir.resolve("inter-unexpected")
        val err4 = assertFailsWith<IllegalArgumentException> {
            runner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = interUnexpected,
                    plan = nonSdkPlan,
                    sdkLockMapFile = unexpectedMap,
                    producerJar = producerJar
                )
            )
        }
        assertTrue(err4.message!!.contains("does not consume an SDK lock"), err4.message)
        assertTrue(invoked.isEmpty())
    }

    @Test
    fun `hop refusal failure stops chain immediately preserves intermediates writes partial receipt and verifier rejects it`() {
        val src = createSampleMod("mod-fail-hop2", "1.16.5", "forge@1.16.5")
        val srcBefore = snapshot(src)
        val (producerJar, _) = createProducerJar("producer-fail.jar")
        val lock1 = createSdkLock("sdkf-1", "forge-1.16.5-to-forge-1.18.2")
        val lock2 = createSdkLock("sdkf-2", "forge-1.18.2-to-forge-1.19.2")
        val lock3 = createSdkLock("sdkf-3", "forge-1.19.2-to-forge-1.20.1")
        val lockMap = writeSdkLockMap(
            "locks-fail.json",
            mapOf(
                "forge-1.16.5-to-forge-1.18.2" to lock1,
                "forge-1.18.2-to-forge-1.19.2" to lock2,
                "forge-1.19.2-to-forge-1.20.1" to lock3
            )
        )

        val invoked = mutableListOf<String>()
        val runner = syntheticTransformingRunner(invoked, failOnEdge = "forge-1.18.2-to-forge-1.19.2", failureMode = "refusal")
        val plan = runner.planShortest(f1165, f1201, allowExperimental = true)
        val intermediateRoot = tempDir.resolve("inter-fail")
        val finalOut = tempDir.resolve("out-fail-must-not-exist")

        val failure = assertFailsWith<MultiHopExecutionException> {
            runner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = intermediateRoot,
                    plan = plan,
                    finalOutputDir = finalOut,
                    sdkLockMapFile = lockMap,
                    producerJar = producerJar
                )
            )
        }

        // Hop 3 must NEVER start, final output must NOT exist, source must be untouched.
        assertEquals(listOf("forge-1.16.5-to-forge-1.18.2", "forge-1.18.2-to-forge-1.19.2"), invoked)
        assertFalse(intermediateRoot.resolve("hop-03-forge-1.19.2-to-forge-1.20.1").exists())
        assertFalse(finalOut.exists())
        assertEquals(srcBefore, snapshot(src))

        // Hop 1 & Hop 2 intermediate directories and partial failure receipt are preserved.
        assertTrue(intermediateRoot.resolve("hop-01-forge-1.16.5-to-forge-1.18.2/project").exists())
        assertTrue(intermediateRoot.resolve("hop-02-forge-1.18.2-to-forge-1.19.2/project").exists())
        assertTrue(failure.receiptPath.exists())
        assertEquals(MultiHopComposer.STATUS_FAILED, failure.receipt.status)
        assertEquals(2, failure.receipt.failedAtHopIndex)
        assertEquals(3, failure.receipt.plannedEdges.size)
        assertEquals(2, failure.receipt.hops.size)
        assertEquals(MultiHopComposer.HOP_STATUS_PASSED, failure.receipt.hops[0].status)
        assertEquals(MultiHopComposer.HOP_STATUS_FAILED, failure.receipt.hops[1].status)
        assertEquals(1, failure.receipt.hops[1].errorCount)
        assertEquals(1, failure.receipt.hops[1].refusalCount)

        // Verifier must reject partial failure receipts.
        val verifyError = assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(failure.receiptPath)
        }
        assertTrue(verifyError.message!!.contains("not COMPLETED"), verifyError.message)
    }

    @Test
    fun `hop exception aborts chain and writes partial failure receipt`() {
        val src = createSampleMod("mod-fail-exc", "1.18.2", "forge@1.18.2")
        val (producerJar, _) = createProducerJar("producer-exc.jar")
        val lock1 = createSdkLock("sdke-1", "forge-1.18.2-to-forge-1.19.2")
        val lock2 = createSdkLock("sdke-2", "forge-1.19.2-to-forge-1.20.1")
        val lockMap = writeSdkLockMap(
            "locks-exc.json",
            mapOf(
                "forge-1.18.2-to-forge-1.19.2" to lock1,
                "forge-1.19.2-to-forge-1.20.1" to lock2
            )
        )
        val invoked = mutableListOf<String>()
        val runner = syntheticTransformingRunner(invoked, failOnEdge = "forge-1.18.2-to-forge-1.19.2", failureMode = "exception")
        val plan = runner.planShortest(f1182, f1201, allowExperimental = true)
        val intermediateRoot = tempDir.resolve("inter-exc")

        val failure = assertFailsWith<MultiHopExecutionException> {
            runner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = intermediateRoot,
                    plan = plan,
                    sdkLockMapFile = lockMap,
                    producerJar = producerJar
                )
            )
        }
        assertEquals(listOf("forge-1.18.2-to-forge-1.19.2"), invoked)
        assertEquals(1, failure.receipt.failedAtHopIndex)
        assertEquals(1, failure.receipt.hops.size)
        assertEquals(1, failure.receipt.hops[0].errorCount)
        assertFalse(intermediateRoot.resolve("hop-02-forge-1.19.2-to-forge-1.20.1").exists())
    }

    @Test
    fun `receipt verifier rejects tampered intermediates broken chain links missing hops and wrong producer`() {
        val src = createSampleMod("mod-tamper", "1.18.2", "forge@1.18.2")
        val (producerJar, producerSha) = createProducerJar("producer-tamper.jar")
        val lock1 = createSdkLock("sdkt-1", "forge-1.18.2-to-forge-1.19.2")
        val lock2 = createSdkLock("sdkt-2", "forge-1.19.2-to-forge-1.20.1")
        val lockMap = writeSdkLockMap(
            "locks-tamper.json",
            mapOf(
                "forge-1.18.2-to-forge-1.19.2" to lock1,
                "forge-1.19.2-to-forge-1.20.1" to lock2
            )
        )

        val runner = syntheticTransformingRunner()
        val plan = runner.planShortest(f1182, f1201, allowExperimental = true)
        val intermediateRoot = tempDir.resolve("inter-tamper")
        val finalOut = tempDir.resolve("out-tamper")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = intermediateRoot,
                plan = plan,
                finalOutputDir = finalOut,
                sdkLockMapFile = lockMap,
                producerJar = producerJar
            )
        )
        val receipt = outcome.receipt
        val receiptDir = outcome.receiptPath.parent

        // 1. Wrong expected producer SHA-256
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(outcome.receiptPath, expectedProducerSha256 = "a".repeat(64))
        }.also { assertTrue(it.message!!.contains("Producer JAR SHA-256 mismatch"), it.message) }

        // 2. Missing hop in receipt JSON
        val missingHopFile = receiptDir.resolve("missing-hop.json")
        missingHopFile.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(hops = receipt.hops.take(1))
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(missingHopFile)
        }.also { assertTrue(it.message!!.contains("Missing or extra hops"), it.message) }

        // 3. Broken chain link (hop[1].inputInventorySha256 != hop[0].outputInventorySha256)
        val brokenChainFile = receiptDir.resolve("broken-chain.json")
        brokenChainFile.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(
                    hops = listOf(
                        receipt.hops[0],
                        receipt.hops[1].copy(inputInventorySha256 = "b".repeat(64))
                    )
                )
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(brokenChainFile)
        }.also { assertTrue(it.message!!.contains("Broken chain link"), it.message) }

        // 4. Non-experimental receipt containing experimental edge
        val nonExpFile = receiptDir.resolve("non-exp.json")
        nonExpFile.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(allowExperimental = false)
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(nonExpFile)
        }.also { assertTrue(it.message!!.contains("allowExperimental=false"), it.message) }

        // 5. Missing sdkLockSha256 on SDK-locked hop
        val missingSdkShaFile = receiptDir.resolve("missing-sdk-sha.json")
        missingSdkShaFile.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(hops = listOf(receipt.hops[0].copy(sdkLockSha256 = null), receipt.hops[1]))
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(missingSdkShaFile)
        }.also { assertTrue(it.message!!.contains("sdkLockSha256"), it.message) }

        // 6. Overlapping hop output directory
        val overlapFile = receiptDir.resolve("overlap-dir.json")
        overlapFile.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(hops = listOf(receipt.hops[0], receipt.hops[1].copy(outputDir = receipt.hops[0].outputDir)))
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(overlapFile)
        }.also { assertTrue(it.message!!.contains("overlaps"), it.message) }

        // 7. Tampered intermediate directory (added file, then restored)
        val hop1Extra = intermediateRoot.resolve("hop-01-forge-1.18.2-to-forge-1.19.2/project/tampered.txt")
        hop1Extra.writeText("evil\n")
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(outcome.receiptPath)
        }.also { assertTrue(it.message!!.contains("Tampered intermediate inventory at hop 1"), it.message) }
        hop1Extra.deleteExisting()

        // 8. Tampered report file (then restored)
        val hop1Report = intermediateRoot.resolve("hop-01-forge-1.18.2-to-forge-1.19.2/report.md")
        val origReport = hop1Report.readText()
        hop1Report.writeText(origReport + "\ntampered\n")
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(outcome.receiptPath)
        }.also { assertTrue(it.message!!.contains("Tampered hop[1].report"), it.message) }
        hop1Report.writeText(origReport)

        // 9. Tampered final output directory (then restored)
        val finalExtra = finalOut.resolve("tampered.txt")
        finalExtra.writeText("evil\n")
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(outcome.receiptPath)
        }.also { assertTrue(it.message!!.contains("Tampered final output inventory"), it.message) }
        finalExtra.deleteExisting()

        // 10. Tampered source directory
        val srcExtra = src.resolve("tampered.txt")
        srcExtra.writeText("evil\n")
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(outcome.receiptPath)
        }.also { assertTrue(it.message!!.contains("Source directory inventory tampered"), it.message) }
        srcExtra.deleteExisting()

        // Clean baseline still verifies once all tampers are reverted.
        assertEquals(2, MultiHopComposer.verifyReceipt(outcome.receiptPath, producerSha).verifiedHops)
    }

    @Test
    fun `path isolation rejects overlapping or non-empty intermediate roots and CLI option conflicts`() {
        val src = createSampleMod("mod-iso", "1.20.1", "forge@1.20.1")
        val (producerJar, _) = createProducerJar("producer-iso.jar")
        val runner = syntheticTransformingRunner()
        val plan = runner.planShortest(f1201, neo2612, allowExperimental = true)

        // Intermediate root inside source rejected.
        assertFailsWith<IllegalArgumentException> {
            runner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = src.resolve("nested-inter"),
                    plan = plan,
                    producerJar = producerJar
                )
            )
        }

        // Non-empty intermediate root rejected so earlier hops are never overwritten.
        val nonEmpty = tempDir.resolve("non-empty-inter").createDirectories()
        nonEmpty.resolve("existing.txt").writeText("keep me\n")
        assertFailsWith<IllegalArgumentException> {
            runner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = nonEmpty,
                    plan = plan,
                    producerJar = producerJar
                )
            )
        }.also { assertTrue(it.message!!.contains("must be empty"), it.message) }

        // CLI rejects combining --verify-multihop-receipt with --src.
        val dummyReceipt = tempDir.resolve("dummy-receipt.json").apply { writeText("{}") }
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(listOf("--verify-multihop-receipt", dummyReceipt.toString(), "--src", src.toString()))
        }

        // CLI refuses non-experimental multi-hop chain before creating intermediate root.
        val refusedInter = tempDir.resolve("cli-refused-inter")
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(
                listOf(
                    "--src", src.toString(),
                    "--from", "forge@1.20.1",
                    "--to", "neoforge@26.1.2",
                    "--intermediate-root", refusedInter.toString()
                )
            )
        }
        assertFalse(refusedInter.exists())
    }

    @Test
    fun `single-hop MigrationEngine and PortCommand default behavior remains completely unchanged`() {
        // 1. MigrationEngine single-hop still works and multi-hop is still refused.
        val singlePlan = MigrationRoutes.planner.plan(f1201, neo1211)
        val singleCtx = MigrationEngine.context(singlePlan)
        assertEquals("forge-1.20.1-to-neoforge-1.21.1", singleCtx.route.id)

        val multiPlan = MigrationRoutes.planner.plan(f1201, neo2612)
        assertEquals(2, multiPlan.steps.size)
        val multiErr = assertFailsWith<IllegalArgumentException> {
            MigrationEngine.context(multiPlan, allowExperimental = true)
        }
        assertTrue(multiErr.message!!.contains("intermediate-artifact executor"), multiErr.message)

        // 2. MultiHopComposer rejects 1-hop plans and directs callers to single-hop port.
        val oneHopErr = assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.planShortest(f1201, neo1211)
        }
        assertTrue(oneHopErr.message!!.contains("at least 2 hops"), oneHopErr.message)

        // 3. PortCommand still executes single-hop cleanly and refuses multi-hop without opt-in.
        val src = createSampleMod("mod-single-reg", "1.20.1", "forge@1.20.1")
        val singleOut = tempDir.resolve("mod-single-out")
        PortCommand().parse(
            listOf(
                "--src", src.toString(),
                "--out", singleOut.toString(),
                "--from", "forge@1.20.1",
                "--to", "neoforge@1.21.1",
                "--offline"
            )
        )
        assertTrue(singleOut.resolve("src/main/java/com/example/SampleMod.java").readText().contains("NeoForge.EVENT_BUS"))

        val multiOut = tempDir.resolve("mod-port-multi-out")
        assertFailsWith<UsageError> {
            PortCommand().parse(
                listOf(
                    "--src", src.toString(),
                    "--out", multiOut.toString(),
                    "--from", "forge@1.20.1",
                    "--to", "neoforge@26.1.2",
                    "--experimental",
                    "--offline"
                )
            )
        }
        assertFalse(multiOut.exists(), "Default PortCommand must not create outputs for a refused multi-hop plan")
    }

    private fun createFabricMod(name: String, mcVersion: String, stage: String): Path {
        val root = tempDir.resolve(name).createDirectories()
        root.resolve("gradle.properties").writeText("minecraft_version=$mcVersion\n")
        root.resolve("build.gradle").writeText("plugins { id 'fabric-loom' version '1.8.13' }\n")
        val javaFile = root.resolve("src/main/java/com/example/SampleMod.java")
        javaFile.parent.createDirectories()
        javaFile.writeText(
            """
            package com.example;
            import net.fabricmc.api.ModInitializer;
            public class SampleMod implements ModInitializer {
                public static final String STAGE = "$stage";
                public void onInitialize() {}
            }
            """.trimIndent() + "\n"
        )
        return root
    }

    @Test
    fun `plan-json emits structured hops SDK lock keys transitions and refusal codes without touching src`() {
        val src = createSampleMod("mod-plan-json-1165", "1.16.5", "forge@1.16.5")
        val srcBefore = snapshot(src)
        val untouchedInter = tempDir.resolve("plan-json-must-not-exist")
        val planOutFile = tempDir.resolve("plans/five-hop-refused.json")

        // 1. 5-hop forge@1.16.5 -> neoforge@26.1.2 WITHOUT --experimental or --sdk-lock-map:
        //    emits complete JSON, refuses upfront with exit code 1, leaves --src untouched & never creates --intermediate-root.
        val refusedExit = assertFailsWith<ProgramResult> {
            MultiHopCommand().parse(
                listOf(
                    "--plan-json",
                    "--plan-out", planOutFile.toString(),
                    "--src", src.toString(),
                    "--intermediate-root", untouchedInter.toString(),
                    "--from", "forge@1.16.5",
                    "--to", "neoforge@26.1.2"
                )
            )
        }
        assertEquals(1, refusedExit.statusCode)
        assertEquals(srcBefore, snapshot(src), "--plan-json must never mutate --src")
        assertFalse(untouchedInter.exists(), "--plan-json must never create --intermediate-root")
        assertTrue(planOutFile.exists())

        val refusedReport = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopPlanReport.serializer(),
            planOutFile.readText()
        )
        assertEquals(MultiHopComposer.PLAN_SCHEMA, refusedReport.schema)
        assertTrue(refusedReport.dryRun)
        assertFalse(refusedReport.executable)
        assertEquals("forge@1.16.5", refusedReport.resolvedFrom)
        assertEquals("neoforge@26.1.2", refusedReport.resolvedTo)
        assertEquals(
            listOf(
                "forge-1.16.5-to-forge-1.18.2",
                "forge-1.18.2-to-forge-1.19.2",
                "forge-1.19.2-to-forge-1.20.1",
                "forge-1.20.1-to-neoforge-1.21.1",
                "neoforge-1.21.1-to-neoforge-26.1.2"
            ),
            refusedReport.hops.map { it.edgeId }
        )
        assertEquals(
            listOf(
                "forge-1.16.5-to-forge-1.18.2",
                "forge-1.18.2-to-forge-1.19.2",
                "forge-1.19.2-to-forge-1.20.1"
            ),
            refusedReport.requiredSdkLockKeys
        )
        // Cross-loader transition happens strictly at hop 4 (forge -> neoforge).
        assertEquals(listOf(4), refusedReport.loaderTransitions.filter { it.changed }.map { it.hopIndex })
        // Mapping transitions happen at hop 1 (mcp-srg -> mojang-mapped) and hop 5 (mojang-mapped -> unobfuscated).
        assertEquals(listOf(1, 5), refusedReport.mappingTransitions.filter { it.changed }.map { it.hopIndex })
        assertEquals("mcp-srg", refusedReport.mappingTransitions[0].from)
        assertEquals("mojang-mapped", refusedReport.mappingTransitions[0].to)
        assertEquals("mojang-mapped", refusedReport.mappingTransitions[4].from)
        assertEquals("unobfuscated", refusedReport.mappingTransitions[4].to)
        // Java transitions: 8->17 (hop 1), 17->21 (hop 4), 21->25 (hop 5).
        assertEquals(listOf(1, 4, 5), refusedReport.javaTransitions.filter { it.changed }.map { it.hopIndex })

        val refusalCodes = refusedReport.refusals.map { it.code }.toSet()
        assertTrue(MultiHopRefusalCode.EXPERIMENTAL_FLAG_REQUIRED in refusalCodes)
        assertTrue(MultiHopRefusalCode.MISSING_SDK_LOCK_MAP in refusalCodes)
        // Hop 4 (forge-1.20.1-to-neoforge-1.21.1) is AVAILABLE, so it must NOT trigger EXPERIMENTAL_FLAG_REQUIRED.
        val expEdges = refusedReport.refusals
            .filter { it.code == MultiHopRefusalCode.EXPERIMENTAL_FLAG_REQUIRED }
            .map { it.edgeId }
        assertFalse("forge-1.20.1-to-neoforge-1.21.1" in expEdges)
        assertEquals(4, expEdges.size)

        // 2. With --experimental and verified 3-entry --sdk-lock-map, CLI --plan-json succeeds (exit 0)!
        val lock1 = createSdkLock("p-sdk-1165", "forge-1.16.5-to-forge-1.18.2")
        val lock2 = createSdkLock("p-sdk-1182", "forge-1.18.2-to-forge-1.19.2")
        val lock3 = createSdkLock("p-sdk-1192", "forge-1.19.2-to-forge-1.20.1")
        val lockMap = writeSdkLockMap(
            "p-locks-5hop.json",
            mapOf(
                "forge-1.16.5-to-forge-1.18.2" to lock1,
                "forge-1.18.2-to-forge-1.19.2" to lock2,
                "forge-1.19.2-to-forge-1.20.1" to lock3
            )
        )
        val okPlanOut = tempDir.resolve("plans/five-hop-ok.json")
        MultiHopCommand().parse(
            listOf(
                "--plan-json",
                "--plan-out", okPlanOut.toString(),
                "--src", src.toString(),
                "--from", "forge@1.16.5",
                "--to", "neoforge@26.1.2",
                "--sdk-lock-map", lockMap.toString(),
                "--experimental"
            )
        )
        val okReport = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopPlanReport.serializer(),
            okPlanOut.readText()
        )
        assertTrue(okReport.executable)
        assertTrue(okReport.refusals.isEmpty())
        assertEquals(
            listOf(
                MultiHopComposer.SDK_STATUS_VERIFIED,
                MultiHopComposer.SDK_STATUS_VERIFIED,
                MultiHopComposer.SDK_STATUS_VERIFIED,
                MultiHopComposer.SDK_STATUS_NOT_REQUIRED,
                MultiHopComposer.SDK_STATUS_NOT_REQUIRED
            ),
            okReport.hops.map { it.sdkLockStatus }
        )
        assertEquals(srcBefore, snapshot(src))

        // 3. --plan-out inside --src must be rejected.
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(
                listOf(
                    "--plan-json",
                    "--plan-out", src.resolve("plan.json").toString(),
                    "--src", src.toString(),
                    "--from", "forge@1.16.5",
                    "--to", "neoforge@26.1.2",
                    "--experimental"
                )
            )
        }
        assertFalse(src.resolve("plan.json").exists())
    }

    @Test
    fun `registered legacy 3-hop Forge 1_7_10 to 1_16_5 chain plans executes and verifies`() {
        val src = createSampleMod("mod-1710-src", "1.7.10", "forge@1.7.10")
        val srcBefore = snapshot(src)
        val (producerJar, producerSha) = createProducerJar("producer-1710.jar")
        val lock1 = createSdkLock("sdk-1710-189", "forge-1.7.10-to-forge-1.8.9")
        val lock2 = createSdkLock("sdk-189-1122", "forge-1.8.9-to-forge-1.12.2")
        val lock3 = createSdkLock("sdk-1122-1165", "forge-1.12.2-to-forge-1.16.5")
        val lockMap = writeSdkLockMap(
            "locks-legacy-3hop.json",
            mapOf(
                "forge-1.7.10-to-forge-1.8.9" to lock1,
                "forge-1.8.9-to-forge-1.12.2" to lock2,
                "forge-1.12.2-to-forge-1.16.5" to lock3
            )
        )

        val planReport = MultiHopComposer.planJson(
            MultiHopPlanRequest(
                from = f1710,
                to = f1165,
                allowExperimental = true,
                sdkLockMapFile = lockMap
            )
        )
        assertTrue(planReport.executable, "Expected executable legacy 3-hop plan: ${planReport.refusals}")
        assertEquals(
            listOf("forge-1.7.10-to-forge-1.8.9", "forge-1.8.9-to-forge-1.12.2", "forge-1.12.2-to-forge-1.16.5"),
            planReport.hops.map { it.edgeId }
        )
        assertEquals(planReport.hops.map { it.edgeId }, planReport.requiredSdkLockKeys)
        assertTrue(planReport.loaderTransitions.none { it.changed })
        assertTrue(planReport.mappingTransitions.all { it.from == "mcp-srg" && it.to == "mcp-srg" && !it.changed })
        assertTrue(planReport.javaTransitions.all { it.from == "8" && it.to == "8" && !it.changed })

        val invoked = mutableListOf<String>()
        val runner = syntheticTransformingRunner(invoked)
        val plan = runner.planShortest(f1710, f1165, allowExperimental = true)
        val inter = tempDir.resolve("inter-legacy-3hop")
        val out = tempDir.resolve("out-legacy-3hop")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                plan = plan,
                finalOutputDir = out,
                sdkLockMapFile = lockMap,
                producerJar = producerJar
            )
        )
        assertEquals(planReport.hops.map { it.edgeId }, invoked)
        assertEquals(srcBefore, snapshot(src))
        assertEquals(3, MultiHopComposer.verifyReceipt(outcome.receiptPath, producerSha).verifiedHops)
        assertTrue(out.resolve("src/main/java/com/example/SampleMod.java").readText().contains("forge@1.16.5"))

        // Tamper Hop 2 intermediate -> CLI verifier fails loudly.
        val tamper = inter.resolve("hop-02-forge-1.8.9-to-forge-1.12.2/project/tamper.txt")
        tamper.writeText("tampered\n")
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(listOf("--verify-multihop-receipt", outcome.receiptPath.toString()))
        }
        tamper.deleteExisting()
        MultiHopCommand().parse(
            listOf("--verify-multihop-receipt", outcome.receiptPath.toString(), "--expected-producer-sha256", producerSha)
        )
    }

    @Test
    fun `registered 5-hop Forge 1_16_5 to NeoForge 26_1_2 chain executes end-to-end and verifies`() {
        val src = createSampleMod("mod-5hop-src", "1.16.5", "forge@1.16.5")
        val srcBefore = snapshot(src)
        val (producerJar, producerSha) = createProducerJar("producer-5hop.jar")
        val lock1 = createSdkLock("sdk5-1", "forge-1.16.5-to-forge-1.18.2")
        val lock2 = createSdkLock("sdk5-2", "forge-1.18.2-to-forge-1.19.2")
        val lock3 = createSdkLock("sdk5-3", "forge-1.19.2-to-forge-1.20.1")
        val lockMap = writeSdkLockMap(
            "locks-5hop-exec.json",
            mapOf(
                "forge-1.16.5-to-forge-1.18.2" to lock1,
                "forge-1.18.2-to-forge-1.19.2" to lock2,
                "forge-1.19.2-to-forge-1.20.1" to lock3
            )
        )

        val invoked = mutableListOf<String>()
        val runner = syntheticTransformingRunner(invoked)
        val plan = runner.planShortest(f1165, neo2612, allowExperimental = true)
        assertEquals(
            listOf(
                "forge-1.16.5-to-forge-1.18.2",
                "forge-1.18.2-to-forge-1.19.2",
                "forge-1.19.2-to-forge-1.20.1",
                "forge-1.20.1-to-neoforge-1.21.1",
                "neoforge-1.21.1-to-neoforge-26.1.2"
            ),
            plan.steps.map { it.id }
        )

        val inter = tempDir.resolve("inter-5hop")
        val out = tempDir.resolve("out-5hop")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                plan = plan,
                finalOutputDir = out,
                sdkLockMapFile = lockMap,
                producerJar = producerJar
            )
        )
        assertEquals(5, invoked.size)
        assertEquals(srcBefore, snapshot(src))
        assertEquals(5, outcome.receipt.hops.size)
        assertNotNull(outcome.receipt.hops[0].sdkLockSha256)
        assertNotNull(outcome.receipt.hops[1].sdkLockSha256)
        assertNotNull(outcome.receipt.hops[2].sdkLockSha256)
        assertNull(outcome.receipt.hops[3].sdkLockSha256)
        assertNull(outcome.receipt.hops[4].sdkLockSha256)
        for (i in 0 until 4) {
            assertEquals(outcome.receipt.hops[i].outputInventorySha256, outcome.receipt.hops[i + 1].inputInventorySha256)
        }
        assertTrue(out.resolve("src/main/java/com/example/SampleMod.java").readText().contains("neoforge@26.1.2"))
        assertEquals(5, MultiHopComposer.verifyReceipt(outcome.receiptPath, producerSha).verifiedHops)

        // Tamper Hop 3 intermediate -> verifyReceipt rejects!
        val hop3Tamper = inter.resolve("hop-03-forge-1.19.2-to-forge-1.20.1/project/tamper.txt")
        hop3Tamper.writeText("tampered\n")
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(outcome.receiptPath, producerSha)
        }.also { assertTrue(it.message!!.contains("Tampered intermediate inventory at hop 3"), it.message) }
        hop3Tamper.deleteExisting()
    }

    @Test
    fun `registered 2-hop Fabric 1_20_1 to 26_1_2 chain plans executes and verifies`() {
        val src = createFabricMod("mod-fabric-src", "1.20.1", "fabric@1.20.1")
        val srcBefore = snapshot(src)
        val (producerJar, producerSha) = createProducerJar("producer-fabric.jar")
        val lock1 = createSdkLock("sdk-fab-1", "fabric-1.20.1-to-fabric-1.21.1")
        val lock2 = createSdkLock("sdk-fab-2", "fabric-1.21.1-to-fabric-26.1.2")
        val lockMap = writeSdkLockMap(
            "locks-fabric-2hop.json",
            mapOf(
                "fabric-1.20.1-to-fabric-1.21.1" to lock1,
                "fabric-1.21.1-to-fabric-26.1.2" to lock2
            )
        )

        val refusedPlan = MultiHopComposer.planJson(
            MultiHopPlanRequest(from = fab1201, to = fab2612, allowExperimental = false)
        )
        assertFalse(refusedPlan.executable)
        assertEquals(
            listOf("fabric-1.20.1-to-fabric-1.21.1", "fabric-1.21.1-to-fabric-26.1.2"),
            refusedPlan.requiredSdkLockKeys
        )
        assertEquals("yarn", refusedPlan.mappingTransitions[0].from)
        assertEquals("yarn", refusedPlan.mappingTransitions[0].to)
        assertFalse(refusedPlan.mappingTransitions[0].changed)
        assertEquals("yarn", refusedPlan.mappingTransitions[1].from)
        assertEquals("unobfuscated", refusedPlan.mappingTransitions[1].to)
        assertTrue(refusedPlan.mappingTransitions[1].changed)
        assertTrue(refusedPlan.refusals.any { it.code == MultiHopRefusalCode.EXPERIMENTAL_FLAG_REQUIRED })
        assertTrue(refusedPlan.refusals.any { it.code == MultiHopRefusalCode.MISSING_SDK_LOCK_MAP })

        val readyPlanOut = tempDir.resolve("plans/fabric-ok.json")
        MultiHopCommand().parse(
            listOf(
                "--plan-json",
                "--plan-out", readyPlanOut.toString(),
                "--src", src.toString(),
                "--from", "fabric@1.20.1",
                "--to", "fabric@26.1.2",
                "--sdk-lock-map", lockMap.toString(),
                "--experimental"
            )
        )
        val readyPlan = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopPlanReport.serializer(),
            readyPlanOut.readText()
        )
        assertTrue(readyPlan.executable)
        assertTrue(readyPlan.refusals.isEmpty())

        val invoked = mutableListOf<String>()
        val runner = syntheticTransformingRunner(invoked)
        val plan = runner.planShortest(fab1201, fab2612, allowExperimental = true)
        val inter = tempDir.resolve("inter-fabric-2hop")
        val out = tempDir.resolve("out-fabric-2hop")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                plan = plan,
                finalOutputDir = out,
                sdkLockMapFile = lockMap,
                producerJar = producerJar
            )
        )
        assertEquals(listOf("fabric-1.20.1-to-fabric-1.21.1", "fabric-1.21.1-to-fabric-26.1.2"), invoked)
        assertEquals(srcBefore, snapshot(src))
        assertEquals(2, MultiHopComposer.verifyReceipt(outcome.receiptPath, producerSha).verifiedHops)
        assertTrue(out.resolve("src/main/java/com/example/SampleMod.java").readText().contains("fabric@26.1.2"))
    }

    @Test
    fun `round-trip forge 1_19_2 to 1_20_1 to 1_19_2 and upfront plan-json refusal codes fail cleanly with exit 1`() {
        val src1192 = createSampleMod("mod-rt-1192", "1.19.2", "forge@1.19.2")
        val srcBefore = snapshot(src1192)
        val untouchedInter = tempDir.resolve("inter-rt-must-not-exist")
        val rtPlanFile = tempDir.resolve("plans/roundtrip-refused.json")

        // 1. Round-trip forge@1.19.2 -> 1.20.1 -> 1.19.2 via CLI --plan-json emits CYCLE_DETECTED + IDENTICAL_ENDPOINTS and exits 1.
        val rtExit = assertFailsWith<ProgramResult> {
            MultiHopCommand().parse(
                listOf(
                    "--plan-json",
                    "--plan-out", rtPlanFile.toString(),
                    "--src", src1192.toString(),
                    "--intermediate-root", untouchedInter.toString(),
                    "--edges", "forge-1.19.2-to-forge-1.20.1,forge-1.20.1-to-forge-1.19.2",
                    "--experimental"
                )
            )
        }
        assertEquals(1, rtExit.statusCode)
        assertEquals(srcBefore, snapshot(src1192))
        assertFalse(untouchedInter.exists())

        val rtReport = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopPlanReport.serializer(),
            rtPlanFile.readText()
        )
        assertFalse(rtReport.executable)
        assertEquals(
            listOf("forge-1.19.2-to-forge-1.20.1", "forge-1.20.1-to-forge-1.19.2"),
            rtReport.hops.map { it.edgeId }
        )
        assertEquals(
            listOf("forge-1.19.2-to-forge-1.20.1", "forge-1.20.1-to-forge-1.19.2"),
            rtReport.requiredSdkLockKeys
        )
        val rtCodes = rtReport.refusals.map { it.code }.toSet()
        assertTrue(MultiHopRefusalCode.CYCLE_DETECTED in rtCodes, "Expected CYCLE_DETECTED in $rtCodes")
        assertTrue(MultiHopRefusalCode.IDENTICAL_ENDPOINTS in rtCodes, "Expected IDENTICAL_ENDPOINTS in $rtCodes")

        // Reverse round-trip forge@1.20.1 -> 1.19.2 -> 1.20.1 is also refused with CYCLE_DETECTED.
        val revRtReport = MultiHopComposer.planJson(
            MultiHopPlanRequest(
                explicitEdgeIds = listOf("forge-1.20.1-to-forge-1.19.2", "forge-1.19.2-to-forge-1.20.1"),
                allowExperimental = true
            )
        )
        assertFalse(revRtReport.executable)
        assertTrue(revRtReport.refusals.any { it.code == MultiHopRefusalCode.CYCLE_DETECTED })

        // 2. Single-hop plan-json refusal -> SINGLE_HOP_ONLY with exit code 1.
        val singlePlanFile = tempDir.resolve("plans/single-hop.json")
        val singleExit = assertFailsWith<ProgramResult> {
            MultiHopCommand().parse(
                listOf(
                    "--plan-json",
                    "--plan-out", singlePlanFile.toString(),
                    "--from", "forge@1.20.1",
                    "--to", "neoforge@1.21.1"
                )
            )
        }
        assertEquals(1, singleExit.statusCode)
        val singleReport = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopPlanReport.serializer(),
            singlePlanFile.readText()
        )
        assertFalse(singleReport.executable)
        assertTrue(singleReport.refusals.any { it.code == MultiHopRefusalCode.SINGLE_HOP_ONLY })

        // 3. Source inspection conflict in --plan-json -> SOURCE_INSPECTION_CONFLICT with exit code 1.
        val conflictPlanFile = tempDir.resolve("plans/conflict.json")
        val conflictExit = assertFailsWith<ProgramResult> {
            MultiHopCommand().parse(
                listOf(
                    "--plan-json",
                    "--plan-out", conflictPlanFile.toString(),
                    "--src", src1192.toString(),
                    "--from", "forge@1.20.1",
                    "--to", "neoforge@26.1.2",
                    "--experimental"
                )
            )
        }
        assertEquals(1, conflictExit.statusCode)
        val conflictReport = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopPlanReport.serializer(),
            conflictPlanFile.readText()
        )
        assertFalse(conflictReport.executable)
        assertTrue(conflictReport.refusals.any { it.code == MultiHopRefusalCode.SOURCE_INSPECTION_CONFLICT })
        assertEquals(srcBefore, snapshot(src1192))

        // 4. Partial & invalid SDK lock entries in --plan-json -> MISSING_SDK_LOCK_ENTRY / UNEXPECTED_SDK_LOCK.
        val lock1 = createSdkLock("p-partial-1", "forge-1.18.2-to-forge-1.19.2")
        val partialMap = writeSdkLockMap("p-partial.json", mapOf("forge-1.18.2-to-forge-1.19.2" to lock1))
        val partialReport = MultiHopComposer.planJson(
            MultiHopPlanRequest(
                from = f1182,
                to = f1201,
                allowExperimental = true,
                sdkLockMapFile = partialMap
            )
        )
        assertFalse(partialReport.executable)
        assertEquals(MultiHopComposer.SDK_STATUS_VERIFIED, partialReport.hops[0].sdkLockStatus)
        assertEquals(MultiHopComposer.SDK_STATUS_MISSING, partialReport.hops[1].sdkLockStatus)
        assertTrue(partialReport.refusals.any { it.code == MultiHopRefusalCode.MISSING_SDK_LOCK_ENTRY && it.edgeId == "forge-1.19.2-to-forge-1.20.1" })

        // 5. Synthetic version-skipping edge in --plan-json -> VERSION_SKIP_REJECTED.
        val base = assertNotNull(MigrationRoutes.get("forge-1.18.2-to-forge-1.19.2"))
        val skipEdge = base.copy(id = "forge-1.18.2-to-forge-1.20.1-skip", from = "forge@1.18.2", to = "forge@1.20.1", status = RouteStatus.AVAILABLE, aliases = emptyList())
        val nextEdge = assertNotNull(MigrationRoutes.get("forge-1.20.1-to-neoforge-1.21.1"))
        val skipRunner = MultiHopRunner(
            registeredRoutes = listOf(skipEdge, nextEdge),
            profileLookup = PlatformProfiles::get,
            rulePackLookup = RulePacks::descriptor,
            sdkResolver = { _, _ -> null },
            hopExecutor = { _, _, _ -> error("dry-run only") }
        )
        val skipReport = skipRunner.buildPlanReport(
            MultiHopPlanRequest(from = f1182, to = neo1211, allowExperimental = true)
        )
        assertFalse(skipReport.executable)
        assertTrue(skipReport.refusals.any { it.code == MultiHopRefusalCode.VERSION_SKIP_REJECTED })
    }

    private fun wave3TestContext(): Triple<List<MigrationRoute>, (PlatformCoordinate) -> PlatformProfile, (String) -> RulePackDescriptor> {
        val neo262Coord = PlatformCoordinate("neoforge", "26.2")
        val fab262Coord = PlatformCoordinate("fabric", "26.2")
        val neo262Profile = PlatformProfiles.get(neo2612).copy(platform = neo262Coord.toString())
        val fab262Profile = PlatformProfiles.get(fab2612).copy(platform = fab262Coord.toString())
        val extraProfiles = mapOf(
            neo262Coord to neo262Profile,
            fab262Coord to fab262Profile
        )
        val profileLookup: (PlatformCoordinate) -> PlatformProfile = { coord ->
            extraProfiles[coord] ?: PlatformProfiles.get(coord)
        }

        val extraPacks = mapOf(
            "neoforge1211-fabric1211" to RulePackDescriptor(
                id = "neoforge1211-fabric1211",
                revision = 1,
                from = "neoforge@1.21.1",
                to = "fabric@1.21.1",
                requiresSdkPair = false
            ),
            "fabric1211-neoforge1211" to RulePackDescriptor(
                id = "fabric1211-neoforge1211",
                revision = 1,
                from = "fabric@1.21.1",
                to = "neoforge@1.21.1",
                requiresSdkPair = false
            ),
            "neoforge2612-neoforge262" to RulePackDescriptor(
                id = "neoforge2612-neoforge262",
                revision = 1,
                from = "neoforge@26.1.2",
                to = "neoforge@26.2",
                requiresSdkPair = false
            ),
            "fabric2612-fabric262" to RulePackDescriptor(
                id = "fabric2612-fabric262",
                revision = 1,
                from = "fabric@26.1.2",
                to = "fabric@26.2",
                requiresSdkPair = false
            ),
            "neoforge1211-neoforge262-skip" to RulePackDescriptor(
                id = "neoforge1211-neoforge262-skip",
                revision = 1,
                from = "neoforge@1.21.1",
                to = "neoforge@26.2",
                requiresSdkPair = false
            )
        )
        val packLookup: (String) -> RulePackDescriptor = { id ->
            extraPacks[id] ?: RulePacks.descriptor(id)
        }

        val extraRoutes = listOf(
            MigrationRoute(
                id = "neoforge-1.21.1-to-fabric-1.21.1",
                from = "neoforge@1.21.1",
                to = "fabric@1.21.1",
                rulePacks = listOf("neoforge1211-fabric1211"),
                validationProfile = "fabric-1.21.1",
                status = RouteStatus.EXPERIMENTAL
            ),
            MigrationRoute(
                id = "fabric-1.21.1-to-neoforge-1.21.1",
                from = "fabric@1.21.1",
                to = "neoforge@1.21.1",
                rulePacks = listOf("fabric1211-neoforge1211"),
                validationProfile = "neoforge-1.21.1-strict11",
                status = RouteStatus.EXPERIMENTAL
            ),
            MigrationRoute(
                id = "neoforge-26.1.2-to-neoforge-26.2",
                from = "neoforge@26.1.2",
                to = "neoforge@26.2",
                rulePacks = listOf("neoforge2612-neoforge262"),
                validationProfile = "neoforge-26.2",
                status = RouteStatus.EXPERIMENTAL
            ),
            MigrationRoute(
                id = "fabric-26.1.2-to-fabric-26.2",
                from = "fabric@26.1.2",
                to = "fabric@26.2",
                rulePacks = listOf("fabric2612-fabric262"),
                validationProfile = "fabric-26.2",
                status = RouteStatus.EXPERIMENTAL
            )
        )
        return Triple(MigrationRoutes.all + extraRoutes, profileLookup, packLookup)
    }

    private fun wave3Runner(
        routes: List<MigrationRoute>,
        profileLookup: (PlatformCoordinate) -> PlatformProfile,
        packLookup: (String) -> RulePackDescriptor,
        invoked: MutableList<String> = mutableListOf()
    ): MultiHopRunner {
        return MultiHopRunner(
            registeredRoutes = routes,
            profileLookup = profileLookup,
            rulePackLookup = packLookup,
            sdkResolver = { lock, ctx ->
                val requiresSdk = ctx.route.rulePacks.any { packLookup(it).requiresSdkPair }
                if (!requiresSdk) {
                    require(lock == null) { "Route ${ctx.route.id} does not consume --sdk-lock" }
                    null
                } else {
                    SdkPair.resolve(lock, ctx)
                }
            },
            hopExecutor = { projectDir, context, _ ->
                invoked += context.route.id
                val javaFile = projectDir.resolve("src/main/java/com/example/SampleMod.java")
                val before = javaFile.readText()
                val after = before.replace(
                    Regex("""STAGE = "[^"]+""""),
                    """STAGE = "${context.target.platform}""""
                )
                javaFile.writeText(after)
                projectDir.resolve("gradle.properties").writeText("minecraft_version=${context.target.coordinate.minecraft}\n")
                projectDir.resolve("hop-marker-${context.route.id}.txt").writeText("applied ${context.route.id}\n")
                PipelineResult(
                    passResults = listOf(
                        PassResult(
                            passName = "Synthetic ${context.route.id}",
                            changes = listOf(
                                Change(
                                    file = javaFile,
                                    line = 4,
                                    description = "Advance stage to ${context.target.platform}",
                                    before = "STAGE",
                                    after = context.target.platform,
                                    confidence = Confidence.HIGH,
                                    ruleId = "synthetic.wave3.advance"
                                )
                            )
                        )
                    ),
                    dryRun = false,
                    pipelineName = context.route.id,
                    migrationContext = context
                )
            },
            reportWriter = { result, reportPath, ruleReportPath ->
                reportPath.writeText("# ${result.pipelineName}\nchanges=${result.totalChanges}\n")
                ruleReportPath.writeText("""{"schemaVersion":1,"route":"${result.migrationContext?.route?.id}"}""" + "\n")
            }
        )
    }

    @Test
    fun `version ladder supports 26_2 and same-version cross-loader adjacency while rejecting skips and self-loops`() {
        val neo262 = PlatformCoordinate("neoforge", "26.2")
        val fab1211 = PlatformCoordinate("fabric", "1.21.1")
        val fab262 = PlatformCoordinate("fabric", "26.2")

        assertEquals(8, MinecraftVersionLadder.stepIndex("26.1.2"))
        assertEquals(9, MinecraftVersionLadder.stepIndex("26.2"))
        assertTrue(MinecraftVersionLadder.STEPS.any { "26.2" in it })

        // Positive: adjacent 26.1.2 <-> 26.2
        assertTrue(MinecraftVersionLadder.isAdjacent(neo2612, neo262))
        assertTrue(MinecraftVersionLadder.isAdjacent(neo262, neo2612))
        assertTrue(MinecraftVersionLadder.isAdjacent(fab2612, fab262))

        // Positive: same-version cross-loader transitions on registered ladder versions
        assertTrue(MinecraftVersionLadder.isAdjacent(neo1211, fab1211))
        assertTrue(MinecraftVersionLadder.isAdjacent(fab1211, neo1211))
        assertTrue(MinecraftVersionLadder.isAdjacent(f1201, fab1201))
        assertTrue(MinecraftVersionLadder.isAdjacent(neo262, fab262))

        // Negative: self-loops, same-step distinct versions, skips to 26.2, unknown versions
        assertFalse(MinecraftVersionLadder.isAdjacent(neo1211, neo1211))
        assertFalse(MinecraftVersionLadder.isAdjacent(neo262, neo262))
        assertFalse(MinecraftVersionLadder.isAdjacent(PlatformCoordinate("forge", "1.18.1"), PlatformCoordinate("forge", "1.18.2")))
        assertFalse(MinecraftVersionLadder.isAdjacent(PlatformCoordinate("forge", "1.18.1"), PlatformCoordinate("fabric", "1.18.2")))
        assertFalse(MinecraftVersionLadder.isAdjacent(neo1211, neo262))
        assertFalse(MinecraftVersionLadder.isAdjacent(fab1211, fab262))
        assertFalse(MinecraftVersionLadder.isAdjacent(f1201, fab262))
        assertFalse(MinecraftVersionLadder.isAdjacent(PlatformCoordinate("forge", "99.0"), PlatformCoordinate("fabric", "99.0")))
    }

    @Test
    fun `wave3 cross-loader chain forge 1_20_1 to neoforge 1_21_1 to fabric 1_21_1 plans executes verifies and catches tampering`() {
        val (routes, profileLookup, packLookup) = wave3TestContext()
        val fab1211 = PlatformCoordinate("fabric", "1.21.1")
        val invoked = mutableListOf<String>()
        val runner = wave3Runner(routes, profileLookup, packLookup, invoked)

        val planReport = runner.buildPlanReport(
            MultiHopPlanRequest(from = f1201, to = fab1211, allowExperimental = true)
        )
        assertTrue(planReport.executable, "Expected executable cross-loader plan: ${planReport.refusals}")
        assertEquals(
            listOf("forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-fabric-1.21.1"),
            planReport.hops.map { it.edgeId }
        )
        assertEquals(listOf(1, 2), planReport.loaderTransitions.filter { it.changed }.map { it.hopIndex })
        assertEquals("neoforge", planReport.loaderTransitions[1].from)
        assertEquals("fabric", planReport.loaderTransitions[1].to)
        assertEquals("mojang-mapped", planReport.mappingTransitions[1].from)
        assertEquals("yarn", planReport.mappingTransitions[1].to)
        assertTrue(planReport.mappingTransitions[1].changed)
        assertFalse(planReport.javaTransitions[1].changed)

        val src = createSampleMod("mod-wave3-xloader", "1.20.1", "forge@1.20.1")
        val srcBefore = snapshot(src)
        val (producerJar, producerSha) = createProducerJar("producer-wave3-xloader.jar")
        val plan = runner.planShortest(f1201, fab1211, allowExperimental = true)
        val inter = tempDir.resolve("inter-wave3-xloader")
        val out = tempDir.resolve("out-wave3-xloader")

        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                plan = plan,
                finalOutputDir = out,
                producerJar = producerJar
            )
        )
        assertEquals(listOf("forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-fabric-1.21.1"), invoked)
        assertEquals(srcBefore, snapshot(src))
        assertTrue(out.resolve("src/main/java/com/example/SampleMod.java").readText().contains("fabric@1.21.1"))
        assertEquals(2, runner.verifyReceipt(outcome.receiptPath, producerSha).verifiedHops)

        // Tamper Hop 2 intermediate directory -> rejected.
        val tamper = inter.resolve("hop-02-neoforge-1.21.1-to-fabric-1.21.1/project/tamper.txt")
        tamper.writeText("evil\n")
        assertFailsWith<IllegalArgumentException> {
            runner.verifyReceipt(outcome.receiptPath, producerSha)
        }.also { assertTrue(it.message!!.contains("Tampered intermediate inventory at hop 2"), it.message) }
        tamper.deleteExisting()
        assertEquals(2, runner.verifyReceipt(outcome.receiptPath, producerSha).verifiedHops)
    }

    @Test
    fun `wave3 26_2 chains execute verify and reject skips cycles and tampered receipts`() {
        val (routes, profileLookup, packLookup) = wave3TestContext()
        val neo262 = PlatformCoordinate("neoforge", "26.2")
        val fab262 = PlatformCoordinate("fabric", "26.2")
        val invoked = mutableListOf<String>()
        val runner = wave3Runner(routes, profileLookup, packLookup, invoked)

        // 1. Positive 2-hop: neoforge@1.21.1 -> neoforge@26.1.2 -> neoforge@26.2
        val planReport262 = runner.buildPlanReport(
            MultiHopPlanRequest(from = neo1211, to = neo262, allowExperimental = true)
        )
        assertTrue(planReport262.executable, "Expected executable 26.2 plan: ${planReport262.refusals}")
        assertEquals(
            listOf("neoforge-1.21.1-to-neoforge-26.1.2", "neoforge-26.1.2-to-neoforge-26.2"),
            planReport262.hops.map { it.edgeId }
        )
        assertEquals("mojang-mapped", planReport262.mappingTransitions[0].from)
        assertEquals("unobfuscated", planReport262.mappingTransitions[0].to)
        assertEquals("unobfuscated", planReport262.mappingTransitions[1].from)
        assertEquals("unobfuscated", planReport262.mappingTransitions[1].to)
        assertFalse(planReport262.mappingTransitions[1].changed)

        val src = createSampleMod("mod-wave3-262", "1.21.1", "neoforge@1.21.1")
        val srcBefore = snapshot(src)
        val (producerJar, producerSha) = createProducerJar("producer-wave3-262.jar")
        val plan262 = runner.planShortest(neo1211, neo262, allowExperimental = true)
        val inter = tempDir.resolve("inter-wave3-262")
        val out = tempDir.resolve("out-wave3-262")

        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                plan = plan262,
                finalOutputDir = out,
                producerJar = producerJar
            )
        )
        assertEquals(listOf("neoforge-1.21.1-to-neoforge-26.1.2", "neoforge-26.1.2-to-neoforge-26.2"), invoked)
        assertEquals(srcBefore, snapshot(src))
        assertTrue(out.resolve("src/main/java/com/example/SampleMod.java").readText().contains("neoforge@26.2"))
        assertEquals(2, runner.verifyReceipt(outcome.receiptPath, producerSha).verifiedHops)

        // Broken chain link in 26.2 receipt -> rejected.
        val brokenChainFile = outcome.receiptPath.parent.resolve("broken-262.json")
        brokenChainFile.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                outcome.receipt.copy(
                    hops = listOf(
                        outcome.receipt.hops[0],
                        outcome.receipt.hops[1].copy(inputInventorySha256 = "d".repeat(64))
                    )
                )
            )
        )
        assertFailsWith<IllegalArgumentException> {
            runner.verifyReceipt(brokenChainFile, producerSha)
        }.also { assertTrue(it.message!!.contains("Broken chain link"), it.message) }

        // 2. Positive 3-hop combined cross-loader + 26.2: neoforge@1.21.1 -> fabric@1.21.1 -> fabric@26.1.2 -> fabric@26.2
        val combinedPlan = runner.planExplicit(
            listOf(
                "neoforge-1.21.1-to-fabric-1.21.1",
                "fabric-1.21.1-to-fabric-26.1.2",
                "fabric-26.1.2-to-fabric-26.2"
            ),
            neo1211,
            fab262,
            allowExperimental = true
        )
        assertEquals(3, combinedPlan.steps.size)

        // 3. Negative: cross-loader cycles refused!
        val xloaderCycle2 = runner.buildPlanReport(
            MultiHopPlanRequest(
                explicitEdgeIds = listOf("neoforge-1.21.1-to-fabric-1.21.1", "fabric-1.21.1-to-neoforge-1.21.1"),
                allowExperimental = true
            )
        )
        assertFalse(xloaderCycle2.executable)
        assertTrue(xloaderCycle2.refusals.any { it.code == MultiHopRefusalCode.CYCLE_DETECTED })
        assertTrue(xloaderCycle2.refusals.any { it.code == MultiHopRefusalCode.IDENTICAL_ENDPOINTS })

        assertFailsWith<IllegalArgumentException> {
            runner.planExplicit(
                listOf(
                    "forge-1.20.1-to-neoforge-1.21.1",
                    "neoforge-1.21.1-to-fabric-1.21.1",
                    "fabric-1.21.1-to-neoforge-1.21.1"
                ),
                allowExperimental = true
            )
        }.also { assertTrue(it.message!!.contains("Cycle"), it.message) }

        // 4. Negative: non-adjacent skip directly to 26.2 (neoforge@1.21.1 -> neoforge@26.2) refused!
        val skipTo262Edge = MigrationRoute(
            id = "neoforge-1.21.1-to-neoforge-26.2-skip",
            from = "neoforge@1.21.1",
            to = "neoforge@26.2",
            rulePacks = listOf("neoforge1211-neoforge262-skip"),
            validationProfile = "neoforge-26.2",
            status = RouteStatus.AVAILABLE
        )
        val skipTo262Runner = wave3Runner(
            routes = listOf(
                assertNotNull(MigrationRoutes.get("forge-1.20.1-to-neoforge-1.21.1")),
                skipTo262Edge
            ),
            profileLookup = profileLookup,
            packLookup = packLookup
        )
        val skipTo262Err = assertFailsWith<IllegalArgumentException> {
            skipTo262Runner.planShortest(f1201, neo262, allowExperimental = true)
        }
        assertTrue(skipTo262Err.message!!.contains("version-skipping"), skipTo262Err.message)
        val skipTo262Report = skipTo262Runner.buildPlanReport(
            MultiHopPlanRequest(from = f1201, to = neo262, allowExperimental = true)
        )
        assertFalse(skipTo262Report.executable)
        assertTrue(skipTo262Report.refusals.any { it.code == MultiHopRefusalCode.VERSION_SKIP_REJECTED })
    }

    @Test
    fun `explain-plan and MultiHopComposer plan emit deterministic dry-run JSON with componentStatus adjacencyProof and PLANNED or missing refusals`() {
        // 1. Direct MultiHopComposer.plan(from, to) determinism & field verification on 5-hop chain.
        val reportA = MultiHopComposer.plan("forge@1.16.5", "neoforge@26.1.2", allowExperimental = true)
        val reportB = MultiHopComposer.plan(f1165, neo2612, allowExperimental = true)
        assertEquals(reportA, reportB)
        assertEquals(
            MultiHopComposer.formatPlanJson(reportA),
            MultiHopComposer.formatPlanJson(reportB),
            "MultiHopComposer.plan JSON output must be byte-for-byte deterministic"
        )
        assertTrue(reportA.dryRun)
        assertEquals(5, reportA.hops.size)
        assertEquals(
            listOf(
                MultiHopComposer.COMPONENT_STATUS_EXPERIMENTAL,
                MultiHopComposer.COMPONENT_STATUS_EXPERIMENTAL,
                MultiHopComposer.COMPONENT_STATUS_EXPERIMENTAL,
                MultiHopComposer.COMPONENT_STATUS_STABLE,
                MultiHopComposer.COMPONENT_STATUS_EXPERIMENTAL
            ),
            reportA.hops.map { it.componentStatus }
        )
        assertEquals(reportA.hops.map { it.edgeId }, reportA.hops.map { it.routeId })
        assertEquals(listOf(true, true, true, false, false), reportA.hops.map { it.requiresSdkPair })
        assertTrue(reportA.hops.all { it.adjacencyProof.valid && it.adjacencyProof.kind == MinecraftVersionLadder.KIND_ADJACENT_VERSION_STEP && it.adjacencyProof.stepDelta == 1 })
        assertEquals(listOf(3, 4, 5, 6, 7), reportA.hops.map { it.adjacencyProof.fromStepIndex })
        assertEquals(listOf(4, 5, 6, 7, 8), reportA.hops.map { it.adjacencyProof.toStepIndex })

        // 2. CLI --explain-plan on executable 2-hop chain exits 0 with zero execution (--src untouched, --intermediate-root not created).
        val src1201 = createSampleMod("mod-explain-exec", "1.20.1", "forge@1.20.1")
        val srcBefore = snapshot(src1201)
        val untouchedInter = tempDir.resolve("explain-must-not-exist")
        val explainOut1 = tempDir.resolve("plans/explain-ok-1.json")
        val explainOut2 = tempDir.resolve("plans/explain-ok-2.json")
        for (outPath in listOf(explainOut1, explainOut2)) {
            MultiHopCommand().parse(
                listOf(
                    "--explain-plan",
                    "--plan-out", outPath.toString(),
                    "--src", src1201.toString(),
                    "--intermediate-root", untouchedInter.toString(),
                    "--from", "forge@1.20.1",
                    "--to", "neoforge@26.1.2",
                    "--experimental"
                )
            )
        }
        assertEquals(explainOut1.readText(), explainOut2.readText(), "--explain-plan JSON must be deterministic")
        assertEquals(srcBefore, snapshot(src1201), "--explain-plan must never mutate --src")
        assertFalse(untouchedInter.exists(), "--explain-plan must never create --intermediate-root")

        val decodedExec = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopPlanReport.serializer(),
            explainOut1.readText()
        )
        assertTrue(decodedExec.executable)
        assertEquals(
            listOf(MultiHopComposer.COMPONENT_STATUS_STABLE, MultiHopComposer.COMPONENT_STATUS_EXPERIMENTAL),
            decodedExec.hops.map { it.componentStatus }
        )
        assertEquals(
            listOf("forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.1.2"),
            decodedExec.hops.map { it.routeId }
        )

        // 3. CLI --explain-plan on missing route (fabric@1.20.1 -> forge@1.7.10) emits explicit NO_REGISTERED_PATH refusal & exits 1.
        val missingOut = tempDir.resolve("plans/explain-missing.json")
        val missingExit = assertFailsWith<ProgramResult> {
            MultiHopCommand().parse(
                listOf(
                    "--explain-plan",
                    "--plan-out", missingOut.toString(),
                    "--from", "fabric@1.20.1",
                    "--to", "forge@1.7.10",
                    "--experimental"
                )
            )
        }
        assertEquals(1, missingExit.statusCode)
        val missingReport = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopPlanReport.serializer(),
            missingOut.readText()
        )
        assertFalse(missingReport.executable)
        assertTrue(missingReport.hops.isEmpty())
        assertTrue(missingReport.refusals.any { it.code == MultiHopRefusalCode.NO_REGISTERED_PATH })

        // 4. PLANNED hop emits componentStatus=PLANNED + PLANNED_EDGE_DISABLED refusal with zero execution!
        val (wave3Routes, profileLookup, packLookup) = wave3TestContext()
        val plannedEdge = MigrationRoute(
            id = "neoforge-26.1.2-to-neoforge-26.2-planned",
            from = "neoforge@26.1.2",
            to = "neoforge@26.2",
            rulePacks = listOf("neoforge2612-neoforge262"),
            validationProfile = "neoforge-26.2",
            status = RouteStatus.PLANNED
        )
        val invoked = mutableListOf<String>()
        val plannedRunner = MultiHopRunner(
            registeredRoutes = listOf(
                assertNotNull(MigrationRoutes.get("neoforge-1.21.1-to-neoforge-26.1.2")),
                plannedEdge
            ),
            profileLookup = profileLookup,
            rulePackLookup = packLookup,
            sdkResolver = { _, _ -> null },
            hopExecutor = { _, ctx, _ ->
                invoked += ctx.route.id
                error("dry-run explain-plan must never execute")
            }
        )
        val plannedReport = plannedRunner.buildPlanReport(
            MultiHopPlanRequest(from = neo1211, to = PlatformCoordinate("neoforge", "26.2"), allowExperimental = true)
        )
        assertTrue(invoked.isEmpty(), "Dry-run plan must never invoke hopExecutor")
        assertFalse(plannedReport.executable)
        assertEquals(2, plannedReport.hops.size)
        assertEquals(MultiHopComposer.COMPONENT_STATUS_PLANNED, plannedReport.hops[1].componentStatus)
        assertEquals(MinecraftVersionLadder.KIND_ADJACENT_VERSION_STEP, plannedReport.hops[1].adjacencyProof.kind)
        assertTrue(plannedReport.hops[1].adjacencyProof.valid)
        assertTrue(
            plannedReport.refusals.any {
                it.code == MultiHopRefusalCode.PLANNED_EDGE_DISABLED &&
                    it.edgeId == "neoforge-26.1.2-to-neoforge-26.2-planned"
            }
        )

        // 5. Cross-loader adjacency proof verification on wave3 routes (SAME_VERSION_CROSS_LOADER).
        val xlRunner = wave3Runner(wave3Routes, profileLookup, packLookup)
        val xlReport = xlRunner.buildPlanReport(
            MultiHopPlanRequest(from = f1201, to = PlatformCoordinate("fabric", "1.21.1"), allowExperimental = true)
        )
        assertTrue(xlReport.executable)
        assertEquals(MinecraftVersionLadder.KIND_ADJACENT_VERSION_STEP, xlReport.hops[0].adjacencyProof.kind)
        assertEquals(MinecraftVersionLadder.KIND_SAME_VERSION_CROSS_LOADER, xlReport.hops[1].adjacencyProof.kind)
        assertEquals(7, xlReport.hops[1].adjacencyProof.fromStepIndex)
        assertEquals(7, xlReport.hops[1].adjacencyProof.toStepIndex)
        assertEquals(0, xlReport.hops[1].adjacencyProof.stepDelta)
        assertTrue(xlReport.hops[1].adjacencyProof.sameVersionCrossLoader)
        assertTrue(xlReport.hops[1].adjacencyProof.valid)

        // 6. CLI rejects --explain-plan combined with --verify-multihop-receipt.
        val dummyReceipt = tempDir.resolve("dummy-explain-conflict.json").apply { writeText("{}") }
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(listOf("--verify-multihop-receipt", dummyReceipt.toString(), "--explain-plan"))
        }
    }

    @Test
    fun `strict chain-reopen invalidates downstream hops fail-closed when intermediate producerSha256 sdkLockSha256 or inventory changes`() {
        val src = createSampleMod("mod-reopen-3hop", "1.16.5", "forge@1.16.5")
        val (producerJar, producerSha) = createProducerJar("producer-reopen-3hop.jar")
        val lock1 = createSdkLock("sdkr-1165", "forge-1.16.5-to-forge-1.18.2")
        val lock2 = createSdkLock("sdkr-1182", "forge-1.18.2-to-forge-1.19.2")
        val lock3 = createSdkLock("sdkr-1192", "forge-1.19.2-to-forge-1.20.1")
        val lock1Sha = MultiHopComposer.sha256File(lock1)
        val lock2Sha = MultiHopComposer.sha256File(lock2)
        val lock3Sha = MultiHopComposer.sha256File(lock3)
        val lockMap = writeSdkLockMap(
            "locks-reopen-3hop.json",
            mapOf(
                "forge-1.16.5-to-forge-1.18.2" to lock1,
                "forge-1.18.2-to-forge-1.19.2" to lock2,
                "forge-1.19.2-to-forge-1.20.1" to lock3
            )
        )

        val runner = syntheticTransformingRunner()
        val plan = runner.planShortest(f1165, f1201, allowExperimental = true)
        val inter = tempDir.resolve("inter-reopen-3hop")
        val out = tempDir.resolve("out-reopen-3hop")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                plan = plan,
                finalOutputDir = out,
                sdkLockMapFile = lockMap,
                producerJar = producerJar
            )
        )
        val receipt = outcome.receipt
        val receiptDir = outcome.receiptPath.parent

        // Baseline: every hop binds per-hop producerSha256, sdkLockPath, and chained provenance hashes.
        assertEquals(3, receipt.hops.size)
        assertTrue(receipt.hops.all { it.producerSha256 == producerSha && it.sdkLockPath != null && it.hopProvenanceSha256 != null })
        assertEquals(receipt.sourceInventorySha256, receipt.hops[0].previousHopProvenanceSha256)
        assertEquals(receipt.hops[0].hopProvenanceSha256, receipt.hops[1].previousHopProvenanceSha256)
        assertEquals(receipt.hops[1].hopProvenanceSha256, receipt.hops[2].previousHopProvenanceSha256)

        val expectedLocks = mapOf(
            "forge-1.16.5-to-forge-1.18.2" to lock1Sha,
            "forge-1.18.2-to-forge-1.19.2" to lock2Sha,
            "forge-1.19.2-to-forge-1.20.1" to lock3Sha
        )
        assertEquals(3, MultiHopComposer.verifyChainReopen(outcome.receiptPath, producerSha, expectedLocks).verifiedHops)

        // Attack 1a: Changing intermediate Hop 2's producerSha256 invalidates the chain fail-closed.
        val badHop2Prod = receiptDir.resolve("reopen-bad-hop2-producer.json")
        badHop2Prod.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(
                    hops = listOf(
                        receipt.hops[0],
                        receipt.hops[1].copy(producerSha256 = "1".repeat(64)),
                        receipt.hops[2]
                    )
                )
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyChainReopen(badHop2Prod, producerSha, expectedLocks)
        }.also { assertTrue(it.message!!.contains("producerSha256 mismatch"), it.message) }

        // Attack 1b: Even if an attacker swaps Hop 1's producerSha256 AND recomputes Hop 1's provenance hash,
        // Hop 1 fails producer binding AND Hop 2's previousHopProvenanceSha256 is invalidated!
        val fakeProd = "2".repeat(64)
        val forgedHop1Prov = MultiHopComposer.computeHopProvenanceSha256(
            hopIndex = 1,
            edgeId = receipt.hops[0].edgeId,
            from = receipt.hops[0].from,
            to = receipt.hops[0].to,
            producerSha256 = fakeProd,
            sdkLockSha256 = receipt.hops[0].sdkLockSha256,
            rulePackRevisions = receipt.hops[0].rulePackRevisions,
            inputInventorySha256 = receipt.hops[0].inputInventorySha256,
            outputInventorySha256 = receipt.hops[0].outputInventorySha256,
            previousHopProvenanceSha256 = receipt.sourceInventorySha256
        )
        assertNotEquals(receipt.hops[0].hopProvenanceSha256, forgedHop1Prov)
        val forgedHop1File = receiptDir.resolve("reopen-forged-hop1-prov.json")
        forgedHop1File.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(
                    hops = listOf(
                        receipt.hops[0].copy(hopProvenanceSha256 = forgedHop1Prov),
                        receipt.hops[1],
                        receipt.hops[2]
                    )
                )
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyChainReopen(forgedHop1File, producerSha, expectedLocks)
        }.also { assertTrue(it.message!!.contains("Provenance hash mismatch"), it.message) }

        // Attack 1c: Stripping per-hop provenance from Hop 2 while Hop 1 has it fails closed.
        val strippedProvFile = receiptDir.resolve("reopen-stripped-prov.json")
        strippedProvFile.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(
                    hops = listOf(
                        receipt.hops[0],
                        receipt.hops[1].copy(previousHopProvenanceSha256 = null, hopProvenanceSha256 = null),
                        receipt.hops[2]
                    )
                )
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyChainReopen(strippedProvFile, producerSha, expectedLocks)
        }.also { assertTrue(it.message!!.contains("Inconsistent provenance chain binding"), it.message) }

        // Attack 2a: Modifying Hop 2's on-disk sdk.json invalidates chain reopen fail-closed!
        val origLock2Text = lock2.readText()
        lock2.writeText(origLock2Text + "\n")
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyChainReopen(outcome.receiptPath, producerSha, expectedLocks)
        }.also { assertTrue(it.message!!.contains("Tampered or changed SDK lock at hop 2"), it.message) }
        lock2.writeText(origLock2Text)

        // Attack 2b: Reopening with a changed expected sdkLockSha256 for intermediate Hop 2 fails closed!
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyChainReopen(
                outcome.receiptPath,
                producerSha,
                expectedLocks + ("forge-1.18.2-to-forge-1.19.2" to "3".repeat(64))
            )
        }.also { assertTrue(it.message!!.contains("Chain reopen SDK lock mismatch at hop 2"), it.message) }

        // Attack 2c: Mutating Hop 1's sdkLockSha256 in receipt (with sdkLockPath stripped) STILL fails provenance chain at Hop 1 / Hop 2!
        val forgedSdkSha = "4".repeat(64)
        val mutatedSdkFile = receiptDir.resolve("reopen-mutated-sdk-prov.json")
        val recomputedHop1WithFakeSdk = MultiHopComposer.computeHopProvenanceSha256(
            hopIndex = 1,
            edgeId = receipt.hops[0].edgeId,
            from = receipt.hops[0].from,
            to = receipt.hops[0].to,
            producerSha256 = producerSha,
            sdkLockSha256 = forgedSdkSha,
            rulePackRevisions = receipt.hops[0].rulePackRevisions,
            inputInventorySha256 = receipt.hops[0].inputInventorySha256,
            outputInventorySha256 = receipt.hops[0].outputInventorySha256,
            previousHopProvenanceSha256 = receipt.sourceInventorySha256
        )
        mutatedSdkFile.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(
                    hops = listOf(
                        receipt.hops[0].copy(
                            sdkLockPath = null,
                            sdkLockSha256 = forgedSdkSha,
                            hopProvenanceSha256 = recomputedHop1WithFakeSdk
                        ),
                        receipt.hops[1],
                        receipt.hops[2]
                    )
                )
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyReceipt(mutatedSdkFile, producerSha)
        }.also { assertTrue(it.message!!.contains("Broken provenance chain at hop 2"), it.message) }

        // Attack 3a: Mutating a file in Hop 1's intermediate inventory invalidates downstream reopen fail-closed.
        val hop1File = inter.resolve("hop-01-forge-1.16.5-to-forge-1.18.2/project/src/main/java/com/example/SampleMod.java")
        val origHop1Java = hop1File.readText()
        hop1File.writeText(origHop1Java + "// mutated intermediate\n")
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyChainReopen(outcome.receiptPath, producerSha, expectedLocks)
        }.also { assertTrue(it.message!!.contains("Tampered intermediate inventory at hop 1"), it.message) }

        // Attack 3b: Even if an attacker updates BOTH hop[0].outputInventorySha256 AND hop[1].inputInventorySha256
        // AND recomputes hop[0].hopProvenanceSha256 to match the mutated disk tree, downstream hop[1] STILL fails closed!
        val mutatedHop1DiskSha = MultiHopComposer.hashDirectoryInventory(
            inter.resolve("hop-01-forge-1.16.5-to-forge-1.18.2/project"),
            excludeProjectCopyIgnored = false
        )
        val forgedHop1InvProv = MultiHopComposer.computeHopProvenanceSha256(
            hopIndex = 1,
            edgeId = receipt.hops[0].edgeId,
            from = receipt.hops[0].from,
            to = receipt.hops[0].to,
            producerSha256 = producerSha,
            sdkLockSha256 = receipt.hops[0].sdkLockSha256,
            rulePackRevisions = receipt.hops[0].rulePackRevisions,
            inputInventorySha256 = receipt.hops[0].inputInventorySha256,
            outputInventorySha256 = mutatedHop1DiskSha,
            previousHopProvenanceSha256 = receipt.sourceInventorySha256
        )
        val forgedInvChainFile = receiptDir.resolve("reopen-forged-inv-chain.json")
        forgedInvChainFile.writeText(
            MultiHopComposer.prettyJson.encodeToString(
                MultiHopReceipt.serializer(),
                receipt.copy(
                    hops = listOf(
                        receipt.hops[0].copy(
                            outputInventorySha256 = mutatedHop1DiskSha,
                            hopProvenanceSha256 = forgedHop1InvProv
                        ),
                        receipt.hops[1].copy(inputInventorySha256 = mutatedHop1DiskSha),
                        receipt.hops[2]
                    )
                )
            )
        )
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.verifyChainReopen(forgedInvChainFile, producerSha, expectedLocks)
        }.also { assertTrue(it.message!!.contains("Broken provenance chain at hop 2"), it.message) }

        // Revert disk mutation -> chain reopen succeeds again cleanly!
        hop1File.writeText(origHop1Java)
        assertEquals(3, MultiHopComposer.verifyChainReopen(outcome.receiptPath, producerSha, expectedLocks).verifiedHops)
    }
}
