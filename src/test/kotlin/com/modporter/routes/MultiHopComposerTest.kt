package com.modporter.routes

import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.testing.test
import com.modporter.cli.MultiHopCommand
import com.modporter.cli.PortCommand
import com.modporter.cli.VerifyReceiptCommand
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

    @Test
    fun `verify-receipt CLI and verifyReceiptReport reuse verifyReceipt and verifyChainReopen with exact exit codes and JSON diagnostics`() {
        val src = createSampleMod("mod-verify-cli", "1.18.2", "forge@1.18.2")
        val (producerJar, producerSha) = createProducerJar("producer-verify-cli.jar")
        val lock1 = createSdkLock("sdk-verify-1182.json", "forge-1.18.2-to-forge-1.19.2")
        val lock2 = createSdkLock("sdk-verify-1192.json", "forge-1.19.2-to-forge-1.20.1")
        val lock1Sha = MultiHopComposer.sha256File(lock1)
        val lock2Sha = MultiHopComposer.sha256File(lock2)
        val lockMap = writeSdkLockMap(
            "verify-cli-locks.json",
            mapOf(
                "forge-1.18.2-to-forge-1.19.2" to lock1,
                "forge-1.19.2-to-forge-1.20.1" to lock2
            )
        )
        val inter = tempDir.resolve("verify-cli-inter")
        val finalOut = tempDir.resolve("verify-cli-final")
        val runner = syntheticTransformingRunner()
        val plan = runner.planShortest(f1182, f1201, allowExperimental = true)
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                finalOutputDir = finalOut,
                plan = plan,
                sdkLockMapFile = lockMap,
                producerJar = producerJar
            )
        )
        val interSnapshotBefore = snapshot(inter)
        val srcSnapshotBefore = snapshot(src)

        // 1. Direct API verifyReceiptReport with chain-reopen lock map + explicit lock SHA passes dry-run.
        val apiReport = MultiHopComposer.verifyReceiptReport(
            receiptPath = outcome.receiptPath,
            expectedProducerSha256 = producerSha,
            expectedSdkLockSha256ByEdge = mapOf("forge-1.18.2-to-forge-1.19.2" to lock1Sha),
            expectedSdkLockMapFile = lockMap
        )
        assertTrue(apiReport.verified)
        assertTrue(apiReport.dryRun)
        assertEquals(MultiHopComposer.VERIFICATION_SCHEMA, apiReport.schema)
        assertEquals(MultiHopComposer.RECEIPT_SCHEMA, apiReport.receiptSchema)
        assertEquals("forge@1.18.2", apiReport.from)
        assertEquals("forge@1.20.1", apiReport.to)
        assertEquals(2, apiReport.hops)
        assertEquals(producerSha, apiReport.producerSha256)
        assertTrue(apiReport.chainReopenChecked)
        assertEquals(2, apiReport.expectedSdkLockCount)
        assertEquals(outcome.receipt.hops.last().hopProvenanceSha256, apiReport.finalHopProvenanceSha256)
        assertTrue(apiReport.diagnostics.isEmpty())

        // 2. Native single-JAR subcommand `verify-receipt <receipt>` (positional & --receipt) -> exit 0 + deterministic JSON.
        val posRes = VerifyReceiptCommand().test(
            listOf(
                outcome.receiptPath.toString(),
                "--expected-producer-sha256", producerSha,
                "--expected-sdk-lock", "forge-1.18.2-to-forge-1.19.2=$lock1Sha",
                "--expected-sdk-lock", "forge-1.19.2-to-forge-1.20.1=$lock2Sha"
            )
        )
        assertEquals(0, posRes.statusCode, posRes.stderr)
        val optRes = VerifyReceiptCommand().test(
            listOf(
                "--receipt", outcome.receiptPath.toString(),
                "--expected-producer-sha256", producerSha,
                "--expected-sdk-lock-map", lockMap.toString()
            )
        )
        assertEquals(0, optRes.statusCode, optRes.stderr)
        assertEquals(posRes.stdout, optRes.stdout, "verify-receipt JSON output must be deterministic across equivalent options")

        val decodedOk = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopVerificationReport.serializer(),
            posRes.stdout
        )
        assertTrue(decodedOk.verified)
        assertEquals(2, decodedOk.hops)
        assertTrue(decodedOk.chainReopenChecked)
        assertEquals(2, decodedOk.expectedSdkLockCount)

        // 3. `compose --verify-receipt <receipt>` matches `verify-receipt` output bit-for-bit and exits 0.
        val composeRes = MultiHopCommand().test(
            listOf(
                "--verify-receipt", outcome.receiptPath.toString(),
                "--expected-producer-sha256", producerSha,
                "--expected-sdk-lock-map", lockMap.toString()
            )
        )
        assertEquals(0, composeRes.statusCode, composeRes.stderr)
        assertEquals(posRes.stdout, composeRes.stdout)
        assertEquals(interSnapshotBefore, snapshot(inter), "verify-receipt must never mutate intermediate artifacts")
        assertEquals(srcSnapshotBefore, snapshot(src), "verify-receipt must never mutate source directory")

        // 4. Mismatched --expected-producer-sha256 -> exit 1 + structured JSON PRODUCER_MISMATCH.
        val badProdRes = VerifyReceiptCommand().test(
            listOf(outcome.receiptPath.toString(), "--expected-producer-sha256", "a".repeat(64))
        )
        assertEquals(1, badProdRes.statusCode)
        val badProdDoc = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopVerificationReport.serializer(),
            badProdRes.stdout
        )
        assertFalse(badProdDoc.verified)
        assertEquals(listOf(MultiHopVerificationErrorCode.PRODUCER_MISMATCH), badProdDoc.diagnostics.map { it.code })

        // 5. Mismatched --expected-sdk-lock -> exit 1 + structured JSON SDK_LOCK_MISMATCH with exact hopIndex & edgeId.
        val badLockRes = MultiHopCommand().test(
            listOf(
                "--verify-receipt", outcome.receiptPath.toString(),
                "--expected-producer-sha256", producerSha,
                "--expected-sdk-lock", "forge-1.19.2-to-forge-1.20.1=${"b".repeat(64)}"
            )
        )
        assertEquals(1, badLockRes.statusCode)
        val badLockDoc = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopVerificationReport.serializer(),
            badLockRes.stdout
        )
        assertFalse(badLockDoc.verified)
        assertEquals(MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH, badLockDoc.diagnostics.single().code)
        assertEquals(2, badLockDoc.diagnostics.single().hopIndex)
        assertEquals("forge-1.19.2-to-forge-1.20.1", badLockDoc.diagnostics.single().edgeId)

        // 6. Missing receipt path -> exit 1 + structured JSON RECEIPT_NOT_FOUND_OR_SYMLINK (no uncaught exception).
        val missingRes = VerifyReceiptCommand().test(listOf(tempDir.resolve("does-not-exist-receipt.json").toString()))
        assertEquals(1, missingRes.statusCode)
        val missingDoc = MultiHopComposer.prettyJson.decodeFromString(
            MultiHopVerificationReport.serializer(),
            missingRes.stdout
        )
        assertFalse(missingDoc.verified)
        assertEquals(MultiHopVerificationErrorCode.RECEIPT_NOT_FOUND_OR_SYMLINK, missingDoc.diagnostics.single().code)

        // 7. CLI option conflicts / invalid flag formats -> Clikt UsageError (exit 2).
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(
                listOf("--verify-receipt", outcome.receiptPath.toString(), "--verify-multihop-receipt", outcome.receiptPath.toString())
            )
        }
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(listOf("--verify-receipt", outcome.receiptPath.toString(), "--src", src.toString()))
        }
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(listOf("--expected-sdk-lock", "forge-1.18.2-to-forge-1.19.2=$lock1Sha"))
        }
        assertFailsWith<UsageError> {
            VerifyReceiptCommand().parse(listOf(outcome.receiptPath.toString(), "--receipt", outcome.receiptPath.toString()))
        }
        assertFailsWith<UsageError> {
            VerifyReceiptCommand().parse(emptyList())
        }
        assertFailsWith<UsageError> {
            VerifyReceiptCommand().parse(listOf(outcome.receiptPath.toString(), "--expected-sdk-lock", "missing-equals-delimiter"))
        }
    }

    @Test
    fun `security hygiene rejects symlink and path-traversal escapes empty or missing intermediate dirs duplicate or forked hop indices and out-of-order previousHopProvenanceSha256`() {
        val src = createSampleMod("mod-sec-hygiene", "1.16.5", "forge@1.16.5")
        val (producerJar, producerSha) = createProducerJar("producer-sec-hygiene.jar")
        val lock1 = createSdkLock("sec-1165.json", "forge-1.16.5-to-forge-1.18.2")
        val lock2 = createSdkLock("sec-1182.json", "forge-1.18.2-to-forge-1.19.2")
        val lock3 = createSdkLock("sec-1192.json", "forge-1.19.2-to-forge-1.20.1")
        val lockMap = writeSdkLockMap(
            "sec-locks.json",
            mapOf(
                "forge-1.16.5-to-forge-1.18.2" to lock1,
                "forge-1.18.2-to-forge-1.19.2" to lock2,
                "forge-1.19.2-to-forge-1.20.1" to lock3
            )
        )
        val inter = tempDir.resolve("sec-inter")
        val finalOut = tempDir.resolve("sec-final")
        val receiptDir = tempDir.resolve("sec-receipts").createDirectories()
        val runner = syntheticTransformingRunner()
        val plan = runner.planShortest(f1165, f1201, allowExperimental = true)
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                finalOutputDir = finalOut,
                receiptPath = receiptDir.resolve("valid-receipt.json"),
                plan = plan,
                sdkLockMapFile = lockMap,
                producerJar = producerJar
            )
        )
        val baseReceipt = outcome.receipt
        assertTrue(MultiHopComposer.verifyReceiptReport(outcome.receiptPath, producerSha).verified)

        fun writeMutated(name: String, receipt: MultiHopReceipt): Path =
            receiptDir.resolve(name).apply {
                writeText(MultiHopComposer.prettyJson.encodeToString(MultiHopReceipt.serializer(), receipt) + "\n")
            }

        fun assertRejected(path: Path, expectedCode: MultiHopVerificationErrorCode, messageFragment: String) {
            val report = MultiHopComposer.verifyReceiptReport(path, producerSha)
            assertFalse(report.verified, "Expected verification failure ($expectedCode) for $path")
            assertEquals(expectedCode, report.diagnostics.single().code, "Unexpected code for $path: ${report.diagnostics}")
            assertTrue(
                report.diagnostics.single().message.contains(messageFragment, ignoreCase = true),
                "Expected '$messageFragment' in: ${report.diagnostics.single().message}"
            )
            val cliRes = VerifyReceiptCommand().test(listOf(path.toString(), "--expected-producer-sha256", producerSha))
            assertEquals(1, cliRes.statusCode, "CLI must exit 1 for $path")
            val cliDoc = MultiHopComposer.prettyJson.decodeFromString(MultiHopVerificationReport.serializer(), cliRes.stdout)
            assertFalse(cliDoc.verified)
            assertEquals(expectedCode, cliDoc.diagnostics.single().code)
        }

        // === Class 1: Symlink / path-traversal escapes ===
        val outsideDir = tempDir.resolve("outside-escape/project").createDirectories()
        outsideDir.resolve("pwn.txt").writeText("escape\n")
        val outsideReport = tempDir.resolve("outside-report.md").apply { writeText("escaped report\n") }

        // 1a. Hop outputDir path traversal outside intermediateRoot.
        assertRejected(
            writeMutated(
                "sec-traversal-output.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0].copy(outputDir = "../outside-escape/project"),
                        baseReceipt.hops[1],
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
            "escapes intermediateRoot"
        )

        // 1b. Hop reportPath path traversal outside intermediateRoot.
        assertRejected(
            writeMutated(
                "sec-traversal-report.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0].copy(
                            reportPath = "../outside-report.md",
                            reportSha256 = MultiHopComposer.sha256File(outsideReport)
                        ),
                        baseReceipt.hops[1],
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
            "escapes intermediateRoot"
        )

        // 1c. Hop 2 inputDir path traversal outside intermediateRoot.
        assertRejected(
            writeMutated(
                "sec-traversal-input.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        baseReceipt.hops[1].copy(inputDir = "../outside-escape/project"),
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
            "escapes intermediateRoot"
        )

        // 1d. Control character in receipt path.
        assertRejected(
            writeMutated(
                "sec-control-char.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0].copy(outputDir = "hop-01-bad\u0000/project"),
                        baseReceipt.hops[1],
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
            "control character"
        )

        // 1e. finalOutputDir overlapping intermediateRoot.
        assertRejected(
            writeMutated(
                "sec-final-overlap.json",
                baseReceipt.copy(finalOutputDir = baseReceipt.hops[2].outputDir)
            ),
            MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
            "overlaps"
        )

        // 1f. Symlink receipt, symlink intermediate parent (even pointing inside intermediateRoot),
        //     symlink planted inside hop outputDir, and symlink report file.
        val symlinkReceipt = receiptDir.resolve("symlink-receipt.json")
        val canCreateSymlinks = runCatching {
            Files.createSymbolicLink(symlinkReceipt, outcome.receiptPath)
            true
        }.getOrElse { false }
        if (canCreateSymlinks) {
            assertRejected(symlinkReceipt, MultiHopVerificationErrorCode.SYMLINK_REFUSED, "symlink")

            // Symlink parent component inside intermediateRoot pointing to hop-01 directory (internal symlink escape!).
            val symlinkHopParent = inter.resolve("hop-01-alias-link")
            Files.createSymbolicLink(symlinkHopParent, inter.resolve("hop-01-forge-1.16.5-to-forge-1.18.2"))
            assertRejected(
                writeMutated(
                    "sec-symlink-parent.json",
                    baseReceipt.copy(
                        hops = listOf(
                            baseReceipt.hops[0].copy(outputDir = "../sec-inter/hop-01-alias-link/project"),
                            baseReceipt.hops[1],
                            baseReceipt.hops[2]
                        )
                    )
                ),
                MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                "symbolic link"
            )
            symlinkHopParent.deleteExisting()

            // Symlink file planted inside hop 1 intermediate project directory.
            val plantedLink = inter.resolve("hop-01-forge-1.16.5-to-forge-1.18.2/project/evil-link.txt")
            Files.createSymbolicLink(plantedLink, outsideReport)
            assertRejected(outcome.receiptPath, MultiHopVerificationErrorCode.SYMLINK_REFUSED, "symbolic link")
            plantedLink.deleteExisting()

            // Symlink report file inside intermediateRoot pointing outside.
            val symReport = inter.resolve("hop-01-forge-1.16.5-to-forge-1.18.2/sym-report.md")
            Files.createSymbolicLink(symReport, outsideReport)
            assertRejected(
                writeMutated(
                    "sec-symlink-report.json",
                    baseReceipt.copy(
                        hops = listOf(
                            baseReceipt.hops[0].copy(
                                reportPath = "../sec-inter/hop-01-forge-1.16.5-to-forge-1.18.2/sym-report.md",
                                reportSha256 = MultiHopComposer.sha256File(outsideReport)
                            ),
                            baseReceipt.hops[1],
                            baseReceipt.hops[2]
                        )
                    )
                ),
                MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                "symbolic link"
            )
            symReport.deleteExisting()
            symlinkReceipt.deleteExisting()
        }

        // === Class 2: Empty / missing intermediate directories ===
        val emptyInter = tempDir.resolve("empty-inter").createDirectories()
        val missingInter = tempDir.resolve("missing-inter")
        assertTrue(emptyInter.exists())
        assertFalse(missingInter.exists())
        val emptyHopOut = inter.resolve("hop-01-empty/project").createDirectories()
        val fileAsHopOut = inter.resolve("hop-01-file-not-dir").apply { writeText("not a directory\n") }

        // 2a. Missing intermediateRoot.
        assertRejected(
            writeMutated("sec-missing-inter.json", baseReceipt.copy(intermediateRoot = "../missing-inter")),
            MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY,
            "intermediateRoot"
        )

        // 2b. Empty intermediateRoot.
        assertRejected(
            writeMutated("sec-empty-inter.json", baseReceipt.copy(intermediateRoot = "../empty-inter")),
            MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY,
            "empty"
        )

        // 2c. Missing hop outputDir inside intermediateRoot.
        assertRejected(
            writeMutated(
                "sec-missing-hop-dir.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0].copy(outputDir = "../sec-inter/hop-01-missing/project"),
                        baseReceipt.hops[1],
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY,
            "hop[1].outputDir"
        )

        // 2d. Regular file where hop outputDir should be.
        assertRejected(
            writeMutated(
                "sec-file-as-hop-dir.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0].copy(outputDir = "../sec-inter/hop-01-file-not-dir"),
                        baseReceipt.hops[1],
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY,
            "hop[1].outputDir"
        )

        // 2e. Existing but empty hop outputDir (0 files).
        assertTrue(emptyHopOut.exists())
        assertRejected(
            writeMutated(
                "sec-empty-hop-dir.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0].copy(outputDir = "../sec-inter/hop-01-empty/project"),
                        baseReceipt.hops[1],
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY,
            "empty"
        )
        fileAsHopOut.deleteExisting()

        // === Class 3: Duplicate / forked hop indices ===
        // 3a. Duplicate hopIndex [1, 1, 3].
        assertRejected(
            writeMutated(
                "sec-dup-hop-idx.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        baseReceipt.hops[1].copy(hopIndex = 1),
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
            "Duplicate or forked hopIndex 1"
        )

        // 3b. Forked extra hop appended with duplicate hopIndex [1, 2, 2, 3].
        assertRejected(
            writeMutated(
                "sec-forked-extra-hop.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        baseReceipt.hops[1],
                        baseReceipt.hops[1].copy(outputDir = "../sec-inter/hop-01-empty/project"),
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
            "Duplicate or forked hopIndex 2"
        )

        // 3c. Swapped / out-of-order hopIndex [2, 1, 3].
        assertRejected(
            writeMutated(
                "sec-swapped-hop-idx.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0].copy(hopIndex = 2),
                        baseReceipt.hops[1].copy(hopIndex = 1),
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
            "Non-consecutive hopIndex"
        )

        // 3d. Gap in hopIndex [1, 2, 4].
        assertRejected(
            writeMutated(
                "sec-gap-hop-idx.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        baseReceipt.hops[1],
                        baseReceipt.hops[2].copy(hopIndex = 4)
                    )
                )
            ),
            MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
            "Non-consecutive hopIndex"
        )

        // 3e. Forked inputDir: Hop 3 reads Hop 1's outputDir (already consumed by Hop 2).
        assertRejected(
            writeMutated(
                "sec-forked-input-dir.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        baseReceipt.hops[1],
                        baseReceipt.hops[2].copy(inputDir = baseReceipt.hops[1].inputDir)
                    )
                )
            ),
            MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
            "reuses already-consumed inputDir"
        )

        // 3f. Forked inputDir: Hop 2 forks directly off sourceDir.
        assertRejected(
            writeMutated(
                "sec-forked-source-dir.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        baseReceipt.hops[1].copy(inputDir = baseReceipt.sourceDir),
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
            "reuses already-consumed inputDir"
        )

        // === Class 4: Out-of-order previousHopProvenanceSha256 ===
        fun recomputeProv(hop: MultiHopRecord, prevProv: String): MultiHopRecord = hop.copy(
            previousHopProvenanceSha256 = prevProv,
            hopProvenanceSha256 = MultiHopComposer.computeHopProvenanceSha256(
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId,
                from = hop.from,
                to = hop.to,
                producerSha256 = producerSha,
                sdkLockSha256 = hop.sdkLockSha256,
                rulePackRevisions = hop.rulePackRevisions,
                inputInventorySha256 = hop.inputInventorySha256,
                outputInventorySha256 = hop.outputInventorySha256,
                previousHopProvenanceSha256 = prevProv
            )
        )

        // 4a. Hop 1 forward-references Hop 2's provenance digest (with recomputed Hop 1 provenance).
        assertRejected(
            writeMutated(
                "sec-prov-forward-hop1.json",
                baseReceipt.copy(
                    hops = listOf(
                        recomputeProv(baseReceipt.hops[0], baseReceipt.hops[1].hopProvenanceSha256!!),
                        baseReceipt.hops[1],
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
            "Broken provenance chain at hop 1"
        )

        // 4b. Hop 2 rewinds previousHopProvenanceSha256 back to sourceInventorySha256 (skipping Hop 1).
        assertRejected(
            writeMutated(
                "sec-prov-rewind-hop2.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        recomputeProv(baseReceipt.hops[1], baseReceipt.sourceInventorySha256),
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
            "Broken provenance chain at hop 2"
        )

        // 4c. Hop 2 & Hop 3 swap their previousHopProvenanceSha256 values (even with recomputed hop digests).
        assertRejected(
            writeMutated(
                "sec-prov-swapped-2-3.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        recomputeProv(baseReceipt.hops[1], baseReceipt.hops[2].previousHopProvenanceSha256!!),
                        recomputeProv(baseReceipt.hops[2], baseReceipt.hops[1].previousHopProvenanceSha256!!)
                    )
                )
            ),
            MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
            "Broken provenance chain at hop 2"
        )

        // 4d. Hop 3 skips Hop 2 by anchoring directly to Hop 1's provenance digest (recomputed).
        assertRejected(
            writeMutated(
                "sec-prov-skip-hop2.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        baseReceipt.hops[1],
                        recomputeProv(baseReceipt.hops[2], baseReceipt.hops[0].hopProvenanceSha256!!)
                    )
                )
            ),
            MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
            "Broken provenance chain at hop 3"
        )

        // 4e. Self-referential previousHopProvenanceSha256 == hopProvenanceSha256 at Hop 2.
        assertRejected(
            writeMutated(
                "sec-prov-self-ref.json",
                baseReceipt.copy(
                    hops = listOf(
                        baseReceipt.hops[0],
                        baseReceipt.hops[1].copy(previousHopProvenanceSha256 = baseReceipt.hops[1].hopProvenanceSha256),
                        baseReceipt.hops[2]
                    )
                )
            ),
            MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
            "Broken provenance chain at hop 2"
        )

        // Baseline valid receipt still passes cleanly at the end!
        assertTrue(MultiHopComposer.verifyReceiptReport(outcome.receiptPath, producerSha).verified)
    }

    @Test
    fun `verify-receipt strict-replay-check and bundle export-verify prove distinct hop logs non-overlapping trees and Merkle chains across 2-hop 3-hop and cross-loader plans`() {
        val (producerJar, producerSha) = createProducerJar("producer-wave5-bundle.jar")
        val runner = syntheticTransformingRunner()

        // 1. 2-hop cross-loader registered plan: forge@1.20.1 -> neoforge@1.21.1 -> neoforge@26.1.2
        val src2 = createSampleMod("mod-bundle-2hop", "1.20.1", "forge@1.20.1")
        val inter2 = tempDir.resolve("bundle-2hop-inter")
        val out2 = tempDir.resolve("bundle-2hop-final")
        val outcome2 = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src2,
                intermediateRoot = inter2,
                finalOutputDir = out2,
                plan = runner.planShortest(f1201, neo2612, allowExperimental = true),
                producerJar = producerJar
            )
        )
        val expectedMerkle2 = MultiHopComposer.computeChainMerkleRootSha256(
            outcome2.receipt.sourceInventorySha256,
            outcome2.receipt.hops.map { it.hopProvenanceSha256!! }
        )

        val strict2Cli = VerifyReceiptCommand().test(
            listOf(outcome2.receiptPath.toString(), "--strict-replay-check", "--json", "--expected-producer-sha256", producerSha)
        )
        assertEquals(0, strict2Cli.statusCode, strict2Cli.stderr)
        val strict2Doc = MultiHopComposer.prettyJson.decodeFromString(MultiHopVerificationReport.serializer(), strict2Cli.stdout)
        assertTrue(strict2Doc.verified)
        assertTrue(strict2Doc.strictReplayChecked)
        assertTrue(strict2Doc.distinctHopTreesVerified)
        assertTrue(strict2Doc.distinctHopReportsVerified)
        assertEquals(expectedMerkle2, strict2Doc.merkleRootSha256)

        val bundle2File = tempDir.resolve("bundles/bundle-2hop.json")
        val export2Cli = VerifyReceiptCommand().test(
            listOf(outcome2.receiptPath.toString(), "--export-bundle", bundle2File.toString(), "--expected-producer-sha256", producerSha)
        )
        assertEquals(0, export2Cli.statusCode, export2Cli.stderr)
        assertTrue(bundle2File.isRegularFile())
        val parsedBundle2 = MultiHopComposer.prettyJson.decodeFromString(MultiHopReceiptBundle.serializer(), bundle2File.readText())
        assertEquals(MultiHopComposer.BUNDLE_SCHEMA, parsedBundle2.schema)
        assertEquals(expectedMerkle2, parsedBundle2.merkleRootSha256)
        assertEquals(listOf(true, false), parsedBundle2.hops.map { it.crossLoader })
        assertEquals(2, parsedBundle2.distinctHopTreeCount)
        assertEquals(2, parsedBundle2.distinctReportCount)
        assertEquals(2, parsedBundle2.distinctRuleReportCount)

        // Verify bundle via BOTH `verify-receipt --bundle` AND `compose --verify-bundle` AND explicit receipt binding!
        val verifyB2Cli = VerifyReceiptCommand().test(
            listOf("--bundle", bundle2File.toString(), "--expected-producer-sha256", producerSha)
        )
        assertEquals(0, verifyB2Cli.statusCode, verifyB2Cli.stderr)
        val composeB2Cli = MultiHopCommand().test(
            listOf("--verify-bundle", bundle2File.toString(), "--json", "--expected-producer-sha256", producerSha)
        )
        assertEquals(0, composeB2Cli.statusCode, composeB2Cli.stderr)
        assertEquals(verifyB2Cli.stdout, composeB2Cli.stdout)
        val verifyB2Doc = MultiHopComposer.prettyJson.decodeFromString(MultiHopVerificationReport.serializer(), verifyB2Cli.stdout)
        assertTrue(verifyB2Doc.verified && verifyB2Doc.bundleVerified && verifyB2Doc.strictReplayChecked)
        assertEquals(expectedMerkle2, verifyB2Doc.merkleRootSha256)
        assertEquals(parsedBundle2.bundleDigestSha256, verifyB2Doc.bundleDigestSha256)

        val boundB2Cli = VerifyReceiptCommand().test(
            listOf(outcome2.receiptPath.toString(), "--bundle", bundle2File.toString(), "--expected-producer-sha256", producerSha)
        )
        assertEquals(0, boundB2Cli.statusCode, boundB2Cli.stderr)

        // 2. 3-hop SDK-locked registered plan: forge@1.16.5 -> forge@1.18.2 -> forge@1.19.2 -> forge@1.20.1
        val src3 = createSampleMod("mod-bundle-3hop", "1.16.5", "forge@1.16.5")
        val lock1 = createSdkLock("b3-1165", "forge-1.16.5-to-forge-1.18.2")
        val lock2 = createSdkLock("b3-1182", "forge-1.18.2-to-forge-1.19.2")
        val lock3 = createSdkLock("b3-1192", "forge-1.19.2-to-forge-1.20.1")
        val lockMap3 = writeSdkLockMap(
            "b3-locks.json",
            mapOf(
                "forge-1.16.5-to-forge-1.18.2" to lock1,
                "forge-1.18.2-to-forge-1.19.2" to lock2,
                "forge-1.19.2-to-forge-1.20.1" to lock3
            )
        )
        val inter3 = tempDir.resolve("bundle-3hop-inter")
        val outcome3 = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src3,
                intermediateRoot = inter3,
                plan = runner.planShortest(f1165, f1201, allowExperimental = true),
                sdkLockMapFile = lockMap3,
                producerJar = producerJar
            )
        )
        val bundle3File = tempDir.resolve("bundles/bundle-3hop.json")
        val export3Cli = MultiHopCommand().test(
            listOf(
                "--verify-receipt", outcome3.receiptPath.toString(),
                "--export-bundle", bundle3File.toString(),
                "--expected-producer-sha256", producerSha,
                "--expected-sdk-lock-map", lockMap3.toString()
            )
        )
        assertEquals(0, export3Cli.statusCode, export3Cli.stderr)
        val verify3Cli = VerifyReceiptCommand().test(
            listOf(
                "--bundle", bundle3File.toString(),
                "--expected-producer-sha256", producerSha,
                "--expected-sdk-lock-map", lockMap3.toString()
            )
        )
        assertEquals(0, verify3Cli.statusCode, verify3Cli.stderr)
        val verify3Doc = MultiHopComposer.prettyJson.decodeFromString(MultiHopVerificationReport.serializer(), verify3Cli.stdout)
        assertTrue(verify3Doc.verified && verify3Doc.bundleVerified && verify3Doc.chainReopenChecked)
        assertEquals(3, verify3Doc.hops)
        assertEquals(3, verify3Doc.expectedSdkLockCount)

        // 3. 3-hop cross-loader plan including same-version cross-loader edge:
        //    forge@1.20.1 -> neoforge@1.21.1 -> fabric@1.21.1 -> fabric@26.1.2
        val xlEdge = MigrationRoute(
            id = "neoforge-1.21.1-to-fabric-1.21.1",
            from = "neoforge@1.21.1",
            to = "fabric@1.21.1",
            status = RouteStatus.EXPERIMENTAL,
            validationProfile = "fabric-1.21.1",
            rulePacks = listOf("neoforge1211-fabric1211"),
            note = "Synthetic cross-loader test edge"
        )
        val xlPack = RulePackDescriptor(
            id = "neoforge1211-fabric1211",
            from = "neoforge@1.21.1",
            to = "fabric@1.21.1",
            revision = 1,
            requiresSdkPair = false
        )
        val xlRoutes = MigrationRoutes.all + xlEdge
        val xlRunner = MultiHopRunner(
            registeredRoutes = xlRoutes,
            profileLookup = PlatformProfiles::get,
            rulePackLookup = { id -> if (id == xlPack.id) xlPack else RulePacks.descriptor(id) },
            sdkResolver = { lock, ctx -> if (ctx.route.id == xlEdge.id) null else SdkPair.resolve(lock, ctx) },
            hopExecutor = { projectDir, context, _ ->
                val marker = projectDir.resolve("src/main/java/com/example/SampleMod.java")
                marker.writeText(marker.readText() + "// xl-hop:${context.route.id}\n")
                PipelineResult(
                    passResults = listOf(
                        PassResult(
                            context.route.id,
                            listOf(
                                Change(
                                    file = marker,
                                    line = 1,
                                    description = "xl",
                                    before = "a",
                                    after = "b",
                                    confidence = Confidence.HIGH,
                                    ruleId = "synthetic.xl.advance"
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
        val xlFabLock = createSdkLock("bxl-fab2612", "fabric-1.21.1-to-fabric-26.1.2")
        val xlLockMap = writeSdkLockMap("bxl-locks.json", mapOf("fabric-1.21.1-to-fabric-26.1.2" to xlFabLock))
        val srcXl = createSampleMod("mod-bundle-xl3", "1.20.1", "forge@1.20.1")
        val interXl = tempDir.resolve("bundle-xl3-inter")
        val outcomeXl = xlRunner.execute(
            MultiHopExecutionRequest(
                sourceDir = srcXl,
                intermediateRoot = interXl,
                plan = xlRunner.planExplicit(
                    listOf(
                        "forge-1.20.1-to-neoforge-1.21.1",
                        "neoforge-1.21.1-to-fabric-1.21.1",
                        "fabric-1.21.1-to-fabric-26.1.2"
                    ),
                    allowExperimental = true
                ),
                sdkLockMapFile = xlLockMap,
                producerJar = producerJar
            )
        )
        val bundleXlFile = tempDir.resolve("bundles/bundle-xl3.json")
        val exportedXl = xlRunner.exportReceiptBundle(outcomeXl.receiptPath, bundleXlFile, producerSha, expectedSdkLockMapFile = xlLockMap)
        assertEquals(listOf(true, true, false), exportedXl.bundle.hops.map { it.crossLoader })
        val verifiedXl = xlRunner.verifyReceiptBundleReport(bundleXlFile, outcomeXl.receiptPath, producerSha, expectedSdkLockMapFile = xlLockMap)
        assertTrue(verifiedXl.verified && verifiedXl.bundleVerified && verifiedXl.strictReplayChecked)
        assertEquals(3, verifiedXl.hops)
        assertEquals(exportedXl.bundle.merkleRootSha256, verifiedXl.merkleRootSha256)

        // 4. Negative strict-replay & bundle security checks!
        val negDir = tempDir.resolve("neg-strict-replay").createDirectories()
        val r2 = outcome2.receipt
        fun writeR2(name: String, mutated: MultiHopReceipt): Path =
            inter2.resolve(name).apply { writeText(MultiHopComposer.prettyJson.encodeToString(MultiHopReceipt.serializer(), mutated) + "\n") }

        // 4a. Shared raw report file across Hop 1 & Hop 2 fails --strict-replay-check.
        val sharedReportFile = writeR2(
            "neg-shared-report.json",
            r2.copy(
                hops = listOf(
                    r2.hops[0],
                    r2.hops[1].copy(reportPath = r2.hops[0].reportPath, reportSha256 = r2.hops[0].reportSha256)
                )
            )
        )
        val sharedRep = MultiHopComposer.verifyReceiptReport(sharedReportFile, producerSha, strictReplayCheck = true)
        assertFalse(sharedRep.verified)
        assertEquals(MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE, sharedRep.diagnostics.single().code)
        sharedReportFile.deleteExisting()

        // 4b. Identical reportPath == ruleReportPath on Hop 1 fails --strict-replay-check.
        val sameLogFile = writeR2(
            "neg-same-log.json",
            r2.copy(
                hops = listOf(
                    r2.hops[0].copy(ruleReportPath = r2.hops[0].reportPath, ruleReportSha256 = r2.hops[0].reportSha256),
                    r2.hops[1]
                )
            )
        )
        val sameLogRep = MultiHopComposer.verifyReceiptReport(sameLogFile, producerSha, strictReplayCheck = true)
        assertFalse(sameLogRep.verified)
        assertEquals(MultiHopVerificationErrorCode.TAMPERED_ARTIFACT, sameLogRep.diagnostics.single().code)
        sameLogFile.deleteExisting()

        // 4c. Unsigned legacy receipt (no provenance hashes) rejected under --strict-replay-check.
        val legacyFile = writeR2(
            "neg-legacy-unsigned.json",
            r2.copy(
                hops = r2.hops.map {
                    it.copy(producerSha256 = null, previousHopProvenanceSha256 = null, hopProvenanceSha256 = null)
                }
            )
        )
        val legacyRep = MultiHopComposer.verifyReceiptReport(legacyFile, producerSha, strictReplayCheck = true)
        assertFalse(legacyRep.verified)
        assertEquals(MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID, legacyRep.diagnostics.single().code)
        legacyFile.deleteExisting()

        // 4d. Overlapping/nested hop root (Hop 2 outputDir nested inside Hop 1's isolated hop root!) fails --strict-replay-check.
        val nestedHop2Root = inter2.resolve("hop-01-forge-1.20.1-to-neoforge-1.21.1/nested-hop2").createDirectories()
        val nestedProj = nestedHop2Root.resolve("project")
        com.modporter.core.pipeline.ProjectCopy.copy(inter2.resolve("hop-02-neoforge-1.21.1-to-neoforge-26.1.2/project"), nestedProj)
        val nestedRepFile = nestedHop2Root.resolve("report.md").apply { writeText("nested report\n") }
        val nestedRuleFile = nestedHop2Root.resolve("rule-report.json").apply { writeText("{}\n") }
        val nestedReceipt = writeR2(
            "neg-nested-hop.json",
            r2.copy(
                hops = listOf(
                    r2.hops[0],
                    r2.hops[1].copy(
                        outputDir = "hop-01-forge-1.20.1-to-neoforge-1.21.1/nested-hop2/project",
                        reportPath = "hop-01-forge-1.20.1-to-neoforge-1.21.1/nested-hop2/report.md",
                        reportSha256 = MultiHopComposer.sha256File(nestedRepFile),
                        ruleReportPath = "hop-01-forge-1.20.1-to-neoforge-1.21.1/nested-hop2/rule-report.json",
                        ruleReportSha256 = MultiHopComposer.sha256File(nestedRuleFile)
                    )
                )
            )
        )
        val nestedRep = MultiHopComposer.verifyReceiptReport(nestedReceipt, producerSha, strictReplayCheck = true)
        assertFalse(nestedRep.verified)
        assertEquals(MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP, nestedRep.diagnostics.single().code)
        nestedReceipt.deleteExisting()

        // 4e. Refusing export into sourceDir, intermediateRoot, or over existing bundle file.
        val exportInSrc = VerifyReceiptCommand().test(
            listOf(outcome2.receiptPath.toString(), "--export-bundle", src2.resolve("evil-bundle.json").toString())
        )
        assertEquals(1, exportInSrc.statusCode)
        assertFalse(src2.resolve("evil-bundle.json").exists())
        val exportOverwrite = VerifyReceiptCommand().test(
            listOf(outcome2.receiptPath.toString(), "--export-bundle", bundle2File.toString())
        )
        assertEquals(1, exportOverwrite.statusCode)

        // 4f. Tampered bundle digest rejected fail-closed!
        val tamperedBundle = negDir.resolve("tampered-bundle.json")
        tamperedBundle.writeText(
            MultiHopComposer.formatBundleJson(
                parsedBundle2.copy(
                    receiptPath = "../bundle-2hop-inter/multihop-receipt.json",
                    merkleRootSha256 = "f".repeat(64)
                )
            ) + "\n"
        )
        val tamBCli = VerifyReceiptCommand().test(listOf("--bundle", tamperedBundle.toString(), "--expected-producer-sha256", producerSha))
        assertEquals(1, tamBCli.statusCode)
        val tamBDoc = MultiHopComposer.prettyJson.decodeFromString(MultiHopVerificationReport.serializer(), tamBCli.stdout)
        assertFalse(tamBDoc.verified)
        assertEquals(MultiHopVerificationErrorCode.TAMPERED_ARTIFACT, tamBDoc.diagnostics.single().code)

        // 4g. Tampered bundle metadata WITH forged matching bundleDigestSha256 STILL rejected against live receipt!
        val forgedUnsigned = parsedBundle2.copy(
            receiptPath = "../bundle-2hop-inter/multihop-receipt.json",
            merkleRootSha256 = "e".repeat(64)
        )
        val forgedBundle = negDir.resolve("forged-bundle.json")
        forgedBundle.writeText(
            MultiHopComposer.formatBundleJson(
                forgedUnsigned.copy(bundleDigestSha256 = MultiHopComposer.computeBundleDigestSha256(forgedUnsigned))
            ) + "\n"
        )
        val forgedCli = VerifyReceiptCommand().test(listOf("--bundle", forgedBundle.toString(), "--expected-producer-sha256", producerSha))
        assertEquals(1, forgedCli.statusCode)
        val forgedDoc = MultiHopComposer.prettyJson.decodeFromString(MultiHopVerificationReport.serializer(), forgedCli.stdout)
        assertFalse(forgedDoc.verified)
        assertEquals(MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID, forgedDoc.diagnostics.single().code)

        // 4h. Mismatched explicit receipt path against bundle rejected!
        val mismatchCli = VerifyReceiptCommand().test(
            listOf(outcome3.receiptPath.toString(), "--bundle", bundle2File.toString(), "--expected-producer-sha256", producerSha)
        )
        assertEquals(1, mismatchCli.statusCode)

        // 4i. Symlink bundle refused!
        val symBundle = negDir.resolve("sym-bundle.json")
        val canSym = runCatching { Files.createSymbolicLink(symBundle, bundle2File); true }.getOrElse { false }
        if (canSym) {
            val symCli = VerifyReceiptCommand().test(listOf("--bundle", symBundle.toString()))
            assertEquals(1, symCli.statusCode)
            val symDoc = MultiHopComposer.prettyJson.decodeFromString(MultiHopVerificationReport.serializer(), symCli.stdout)
            assertEquals(MultiHopVerificationErrorCode.SYMLINK_REFUSED, symDoc.diagnostics.single().code)
            symBundle.deleteExisting()
        }
    }

    @Test
    fun `explain-plan --json output validates against structured modporter multihop-plan v1 schema and rejects malformed plans`() {
        // 1. Executable 2-hop cross-loader plan via `compose --explain-plan --json` -> exit 0 + schema-valid JSON.
        val okRes = MultiHopCommand().test(
            listOf("--explain-plan", "--json", "--from", "forge@1.20.1", "--to", "neoforge@26.1.2", "--experimental")
        )
        assertEquals(0, okRes.statusCode, okRes.stderr)
        val okPlan = MultiHopComposer.validatePlanJsonSchema(okRes.stdout)
        assertTrue(okPlan.executable)
        assertEquals(2, okPlan.hops.size)
        assertEquals(listOf(true, false), okPlan.hops.map { it.crossLoader })

        // 2. Non-executable 3-hop SDK-locked plan (missing lock map) -> exit 1, still schema-valid JSON with MISSING_SDK_LOCK_MAP.
        val sdkMissingRes = MultiHopCommand().test(
            listOf("--explain-plan", "--json", "--from", "forge@1.16.5", "--to", "forge@1.20.1", "--experimental")
        )
        assertEquals(1, sdkMissingRes.statusCode)
        val sdkMissingPlan = MultiHopComposer.validatePlanJsonSchema(sdkMissingRes.stdout)
        assertFalse(sdkMissingPlan.executable)
        assertTrue(sdkMissingPlan.refusals.any { it.code == MultiHopRefusalCode.MISSING_SDK_LOCK_MAP })
        assertEquals(3, sdkMissingPlan.requiredSdkLockKeys.size)

        // 3. Missing route plan -> exit 1, schema-valid JSON with NO_REGISTERED_PATH.
        val noPathRes = MultiHopCommand().test(
            listOf("--explain-plan", "--json", "--from", "fabric@1.20.1", "--to", "forge@1.7.10", "--experimental")
        )
        assertEquals(1, noPathRes.statusCode)
        val noPathPlan = MultiHopComposer.validatePlanJsonSchema(noPathRes.stdout)
        assertFalse(noPathPlan.executable)
        assertTrue(noPathPlan.refusals.any { it.code == MultiHopRefusalCode.NO_REGISTERED_PATH })

        // 4. Schema validator rejects malformed JSON, extra fields, missing required keys, and semantic violations.
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validatePlanJsonSchema("{not-json")
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validatePlanJsonSchema(okRes.stdout.replaceFirst("\"dryRun\": true,", "\"dryRun\": true, \"extraKey\": 1,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validatePlanJsonSchema(okRes.stdout.replaceFirst("\"dryRun\": true,\n", ""))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validatePlanJsonSchema(okRes.stdout.replaceFirst("\"dryRun\": true,", "\"dryRun\": false,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validatePlanJsonSchema(sdkMissingRes.stdout.replaceFirst("\"executable\": false,", "\"executable\": true,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validatePlanJsonSchema(okRes.stdout.replaceFirst("\"componentStatus\": \"STABLE\",", "\"componentStatus\": \"EXPERIMENTAL\","))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validatePlanJsonSchema(okRes.stdout.replaceFirst("\"kind\": \"ADJACENT_VERSION_STEP\",", "\"kind\": \"NON_ADJACENT_REFUSED\","))
        }

        // 5. CLI rejects --json without a JSON-emitting mode.
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(listOf("--json", "--from", "forge@1.20.1", "--to", "neoforge@26.1.2"))
        }
        assertFailsWith<UsageError> {
            MultiHopCommand().parse(listOf("--strict-replay-check", "--from", "forge@1.20.1", "--to", "neoforge@26.1.2"))
        }
    }

    @Test
    fun `receipt and bundle Draft-2020-12 JSON schemas enforce additionalProperties false and reject malformed receipts and bundles`() {
        val receiptSchemaFile = Path.of("docs/schemas/multihop-receipt.v1.schema.json")
        val bundleSchemaFile = Path.of("docs/schemas/multihop-bundle.v1.schema.json")
        assertTrue(receiptSchemaFile.isRegularFile(), "Missing receipt JSON schema: $receiptSchemaFile")
        assertTrue(bundleSchemaFile.isRegularFile(), "Missing bundle JSON schema: $bundleSchemaFile")
        for (schemaFile in listOf(receiptSchemaFile, bundleSchemaFile)) {
            val text = schemaFile.readText()
            assertTrue(text.contains("\"additionalProperties\": false"), "Schema must enforce additionalProperties: false: $schemaFile")
            for (forbidden in listOf("manual", "follow-up", "placeholder")) {
                assertFalse(text.lowercase().contains(forbidden), "Forbidden wording '$forbidden' found in $schemaFile")
            }
        }

        // 1. Valid COMPLETED receipt + exported bundle pass strict Kotlin schema validators.
        val src = createSampleMod("mod-schema-w6", "1.20.1", "forge@1.20.1")
        val (producerJar, producerSha) = createProducerJar("producer-schema-w6.jar")
        val runner = syntheticTransformingRunner()
        val inter = tempDir.resolve("schema-w6-inter")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                plan = runner.planShortest(f1201, neo2612, allowExperimental = true),
                producerJar = producerJar
            )
        )
        val receiptText = outcome.receiptPath.readText()
        val validatedReceipt = MultiHopComposer.validateReceiptJsonSchema(receiptText)
        assertEquals(MultiHopComposer.STATUS_COMPLETED, validatedReceipt.status)
        assertEquals(2, validatedReceipt.hops.size)

        val bundlePath = tempDir.resolve("schema-w6-bundle.json")
        MultiHopComposer.exportReceiptBundle(outcome.receiptPath, bundlePath, producerSha)
        val bundleText = bundlePath.readText()
        val validatedBundle = MultiHopComposer.validateBundleJsonSchema(bundleText)
        assertEquals(MultiHopComposer.BUNDLE_SCHEMA, validatedBundle.schema)
        assertEquals(2, validatedBundle.hopsCount)

        // 2. Valid FAILED partial receipt also conforms to modporter.multihop-receipt.v1 schema!
        val failRunner = syntheticTransformingRunner(failOnEdge = "neoforge-1.21.1-to-neoforge-26.1.2")
        val failInter = tempDir.resolve("schema-w6-fail-inter")
        val failed = assertFailsWith<MultiHopExecutionException> {
            failRunner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = failInter,
                    plan = failRunner.planShortest(f1201, neo2612, allowExperimental = true),
                    producerJar = producerJar
                )
            )
        }
        val validatedFailed = MultiHopComposer.validateReceiptJsonSchema(failed.receiptPath.readText())
        assertEquals(MultiHopComposer.STATUS_FAILED, validatedFailed.status)
        assertEquals(2, validatedFailed.failedAtHopIndex)

        // 3. Negative receipt schema tests (additionalProperties: false, missing keys, invalid enums/types/invariants).
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateReceiptJsonSchema(receiptText.replaceFirst("\"allowExperimental\": true,", "\"allowExperimental\": true, \"extraRootProp\": 1,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateReceiptJsonSchema(receiptText.replaceFirst("\"hopIndex\": 1,", "\"hopIndex\": 1, \"extraHopProp\": true,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateReceiptJsonSchema(receiptText.replaceFirst("\"producerSha256\": \"$producerSha\",\n", ""))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateReceiptJsonSchema(receiptText.replaceFirst("\"status\": \"COMPLETED\",", "\"status\": \"UNKNOWN\","))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateReceiptJsonSchema(receiptText.replaceFirst("\"failedAtHopIndex\": null,", "\"failedAtHopIndex\": 1,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateReceiptJsonSchema(failed.receiptPath.readText().replaceFirst("\"failedAtHopIndex\": 2,", "\"failedAtHopIndex\": null,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateReceiptJsonSchema(receiptText.replaceFirst("\"errorCount\": 0,", "\"errorCount\": -1,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateReceiptJsonSchema(receiptText.replaceFirst("\"sourceInventorySha256\": \"${outcome.receipt.sourceInventorySha256}\",", "\"sourceInventorySha256\": \"${"0".repeat(64)}\","))
        }
        // Runtime verifyReceiptReport rejects receipt with unknown additional property (MALFORMED_RECEIPT_JSON).
        val extraPropReceipt = inter.resolve("extra-prop-receipt.json").apply {
            writeText(receiptText.replaceFirst("\"allowExperimental\": true,", "\"allowExperimental\": true, \"unknownField\": \"x\","))
        }
        val extraPropReport = MultiHopComposer.verifyReceiptReport(extraPropReceipt, producerSha)
        assertFalse(extraPropReport.verified)
        assertEquals(MultiHopVerificationErrorCode.MALFORMED_RECEIPT_JSON, extraPropReport.diagnostics.single().code)
        extraPropReceipt.deleteExisting()

        // 4. Negative bundle schema tests (additionalProperties: false, missing keys, invalid counts/crossLoader/digests).
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateBundleJsonSchema(bundleText.replaceFirst("\"hopsCount\": 2,", "\"hopsCount\": 2, \"extraBundleProp\": 42,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateBundleJsonSchema(bundleText.replaceFirst("\"crossLoader\": true,", "\"crossLoader\": true, \"extraHopProp\": \"x\","))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateBundleJsonSchema(bundleText.replaceFirst("\"merkleRootSha256\": \"${validatedBundle.merkleRootSha256}\",\n", ""))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateBundleJsonSchema(bundleText.replaceFirst("\"hopsCount\": 2,", "\"hopsCount\": 3,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateBundleJsonSchema(bundleText.replaceFirst("\"crossLoader\": true,", "\"crossLoader\": false,"))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateBundleJsonSchema(bundleText.replaceFirst("\"receiptSchema\": \"modporter.multihop-receipt.v1\",", "\"receiptSchema\": \"wrong.v0\","))
        }
        assertFailsWith<IllegalArgumentException> {
            MultiHopComposer.validateBundleJsonSchema(bundleText.replaceFirst("\"bundleDigestSha256\": \"${validatedBundle.bundleDigestSha256}\"", "\"bundleDigestSha256\": \"${"0".repeat(64)}\""))
        }
        // Runtime verifyReceiptBundleReport rejects bundle with unknown additional property (MALFORMED_RECEIPT_JSON).
        val extraPropBundle = tempDir.resolve("extra-prop-bundle.json").apply {
            writeText(bundleText.replaceFirst("\"hopsCount\": 2,", "\"hopsCount\": 2, \"unknownField\": true,"))
        }
        val extraBundleReport = MultiHopComposer.verifyReceiptBundleReport(extraPropBundle, outcome.receiptPath, producerSha)
        assertFalse(extraBundleReport.verified)
        assertEquals(MultiHopVerificationErrorCode.MALFORMED_RECEIPT_JSON, extraBundleReport.diagnostics.single().code)
    }

    @Test
    fun `CLI error-code and exit-code contract exhaustively covers every MultiHopRefusalCode and MultiHopVerificationErrorCode with zero partial writes on failure`() {
        val src = createSampleMod("mod-contract-w6", "1.20.1", "forge@1.20.1")
        val srcSnapshotBefore = snapshot(src)
        val untouchedInter = tempDir.resolve("contract-must-not-exist-inter")
        val untouchedOut = tempDir.resolve("contract-must-not-exist-out")

        // === Part A: Exhaustive 14/14 MultiHopRefusalCode coverage + exit 1 + zero partial writes ===
        val observedRefusals = linkedSetOf<MultiHopRefusalCode>()
        fun runPlanRefusalCli(args: List<String>, expectedCode: MultiHopRefusalCode) {
            val res = MultiHopCommand().test(
                listOf("--explain-plan", "--json", "--intermediate-root", untouchedInter.toString(), "--out", untouchedOut.toString()) + args
            )
            assertEquals(1, res.statusCode, "Expected exit 1 for $expectedCode, got ${res.statusCode}: ${res.stdout}\n${res.stderr}")
            val plan = MultiHopComposer.validatePlanJsonSchema(res.stdout)
            assertFalse(plan.executable)
            assertTrue(plan.refusals.any { it.code == expectedCode }, "Expected $expectedCode in ${plan.refusals}")
            assertFalse(untouchedInter.exists(), "Refusal $expectedCode must not create --intermediate-root")
            assertFalse(untouchedOut.exists(), "Refusal $expectedCode must not create --out")
            assertEquals(srcSnapshotBefore, snapshot(src), "Refusal $expectedCode must not mutate --src")
            observedRefusals += expectedCode
        }

        val emptyLockMap = tempDir.resolve("contract-empty-locks.json").apply { writeText("{}\n") }
        val malformedLockMap = tempDir.resolve("contract-bad-locks.json").apply { writeText("{not-json\n") }
        val dummyLock = createSdkLock("contract-unexpected-lock", "forge-1.20.1-to-neoforge-1.21.1")
        val unexpectedLockMap = writeSdkLockMap("contract-unexpected-map.json", mapOf("forge-1.20.1-to-neoforge-1.21.1" to dummyLock))
        val emptySrcDir = tempDir.resolve("contract-empty-src").createDirectories()

        runPlanRefusalCli(listOf("--from", "forge@1.20.1", "--to", "forge@1.20.1"), MultiHopRefusalCode.IDENTICAL_ENDPOINTS)
        runPlanRefusalCli(listOf("--from", "forge@1.20.1", "--to", "neoforge@1.21.1"), MultiHopRefusalCode.SINGLE_HOP_ONLY)
        runPlanRefusalCli(listOf("--from", "fabric@1.20.1", "--to", "forge@1.7.10", "--experimental"), MultiHopRefusalCode.NO_REGISTERED_PATH)
        runPlanRefusalCli(listOf("--edges", "forge-1.20.1-to-neoforge-1.21.1,no-such-edge"), MultiHopRefusalCode.UNREGISTERED_EDGE)
        runPlanRefusalCli(listOf("--edges", "forge-1.7.10-to-forge-1.8.9,forge-1.20.1-to-neoforge-1.21.1", "--experimental"), MultiHopRefusalCode.DISCONTIGUOUS_CHAIN)
        runPlanRefusalCli(listOf("--edges", "forge-1.19.2-to-forge-1.20.1,forge-1.20.1-to-forge-1.19.2", "--experimental"), MultiHopRefusalCode.CYCLE_DETECTED)
        runPlanRefusalCli(listOf("--from", "forge@1.20.1", "--to", "neoforge@26.1.2"), MultiHopRefusalCode.EXPERIMENTAL_FLAG_REQUIRED)
        runPlanRefusalCli(listOf("--from", "forge@1.16.5", "--to", "forge@1.20.1", "--experimental"), MultiHopRefusalCode.MISSING_SDK_LOCK_MAP)
        runPlanRefusalCli(listOf("--from", "forge@1.16.5", "--to", "forge@1.20.1", "--experimental", "--sdk-lock-map", emptyLockMap.toString()), MultiHopRefusalCode.MISSING_SDK_LOCK_ENTRY)
        runPlanRefusalCli(listOf("--from", "forge@1.16.5", "--to", "forge@1.20.1", "--experimental", "--sdk-lock-map", malformedLockMap.toString()), MultiHopRefusalCode.INVALID_SDK_LOCK)
        runPlanRefusalCli(listOf("--from", "forge@1.20.1", "--to", "neoforge@26.1.2", "--experimental", "--sdk-lock-map", unexpectedLockMap.toString()), MultiHopRefusalCode.UNEXPECTED_SDK_LOCK)
        runPlanRefusalCli(listOf("--src", emptySrcDir.toString(), "--to", "neoforge@26.1.2", "--experimental"), MultiHopRefusalCode.SOURCE_INSPECTION_CONFLICT)

        // Synthetic catalog coverage for PLANNED_EDGE_DISABLED and VERSION_SKIP_REJECTED (not present in production catalog).
        val plannedEdge = MigrationRoute(
            id = "neoforge-26.1.2-to-neoforge-26.2",
            from = "neoforge@26.1.2",
            to = "neoforge@26.2",
            status = RouteStatus.PLANNED,
            validationProfile = "neoforge-26.2",
            rulePacks = emptyList(),
            note = "Planned target"
        )
        val skipEdge = MigrationRoute(
            id = "forge-1.16.5-to-forge-1.20.1-skip",
            from = "forge@1.16.5",
            to = "forge@1.20.1",
            status = RouteStatus.AVAILABLE,
            validationProfile = "forge-1.20.1",
            rulePacks = listOf("forge1201-neoforge1211"),
            note = "Illegal skip"
        )
        val neo262Profile = PlatformProfiles.get(neo2612).copy(platform = "neoforge@26.2")
        val synthPlanRunner = MultiHopRunner(
            registeredRoutes = MigrationRoutes.all + plannedEdge + skipEdge,
            profileLookup = { coord -> if (coord.minecraft == "26.2") neo262Profile else PlatformProfiles.get(coord) },
            rulePackLookup = RulePacks::descriptor,
            sdkResolver = SdkPair::resolve,
            hopExecutor = { _, _, _ -> error("never executes") }
        )
        val plannedReport = synthPlanRunner.buildPlanReport(
            MultiHopPlanRequest(from = neo1211, to = PlatformCoordinate("neoforge", "26.2"), allowExperimental = true)
        )
        assertFalse(plannedReport.executable)
        assertTrue(plannedReport.refusals.any { it.code == MultiHopRefusalCode.PLANNED_EDGE_DISABLED })
        observedRefusals += MultiHopRefusalCode.PLANNED_EDGE_DISABLED

        val skipReport = synthPlanRunner.buildPlanReport(
            MultiHopPlanRequest(explicitEdgeIds = listOf("forge-1.16.5-to-forge-1.20.1-skip", "forge-1.20.1-to-neoforge-1.21.1"), allowExperimental = true)
        )
        assertFalse(skipReport.executable)
        assertTrue(skipReport.refusals.any { it.code == MultiHopRefusalCode.VERSION_SKIP_REJECTED })
        observedRefusals += MultiHopRefusalCode.VERSION_SKIP_REJECTED

        assertEquals(
            MultiHopRefusalCode.entries.toSet(),
            observedRefusals,
            "Every MultiHopRefusalCode enum value must be covered by the CLI contract suite"
        )

        // === Part B: Exhaustive 16/16 MultiHopVerificationErrorCode coverage + exit 1 + zero partial bundle writes ===
        val (producerJar, producerSha) = createProducerJar("producer-contract-w6.jar")
        val runner = syntheticTransformingRunner()
        val inter = tempDir.resolve("contract-ver-inter")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = inter,
                plan = runner.planShortest(f1201, neo2612, allowExperimental = true),
                producerJar = producerJar
            )
        )
        val baseReceipt = outcome.receipt
        val interSnapshotBefore = snapshot(inter)
        val observedVerCodes = linkedSetOf<MultiHopVerificationErrorCode>()

        fun assertVerifyFailureCode(args: List<String>, expectedCode: MultiHopVerificationErrorCode, checkNoBundleOut: Path? = null) {
            val fullArgs = if (checkNoBundleOut != null) args + listOf("--export-bundle", checkNoBundleOut.toString()) else args
            val res = VerifyReceiptCommand().test(fullArgs)
            assertEquals(1, res.statusCode, "Expected exit 1 for $expectedCode, got ${res.statusCode}: ${res.stdout}\n${res.stderr}")
            val doc = MultiHopComposer.prettyJson.decodeFromString(MultiHopVerificationReport.serializer(), res.stdout)
            assertFalse(doc.verified)
            assertEquals(expectedCode, doc.diagnostics.single().code, "Unexpected code for $args: ${doc.diagnostics}")
            if (checkNoBundleOut != null) {
                assertFalse(checkNoBundleOut.exists(), "Failed export-bundle ($expectedCode) must write ZERO partial file")
            }
            observedVerCodes += expectedCode
        }

        val scratchReceipts = tempDir.resolve("contract-scratch-receipts").createDirectories()
        fun writeMut(name: String, mutated: MultiHopReceipt): Path =
            inter.resolve(name).apply { writeText(MultiHopComposer.prettyJson.encodeToString(MultiHopReceipt.serializer(), mutated) + "\n") }

        val noBundleOut = tempDir.resolve("contract-never-written-bundle.json")
        assertVerifyFailureCode(listOf(tempDir.resolve("missing-receipt.json").toString()), MultiHopVerificationErrorCode.RECEIPT_NOT_FOUND_OR_SYMLINK, noBundleOut)

        val corruptJson = scratchReceipts.resolve("corrupt.json").apply { writeText("{corrupt-json\n") }
        assertVerifyFailureCode(listOf(corruptJson.toString()), MultiHopVerificationErrorCode.MALFORMED_RECEIPT_JSON, noBundleOut)

        val badSchema = writeMut("bad-schema.json", baseReceipt.copy(schema = "wrong.v0"))
        assertVerifyFailureCode(listOf(badSchema.toString()), MultiHopVerificationErrorCode.UNSUPPORTED_SCHEMA, noBundleOut)
        badSchema.deleteExisting()

        val failedReceipt = writeMut("failed-rec.json", baseReceipt.copy(status = MultiHopComposer.STATUS_FAILED, failedAtHopIndex = 2, failureReason = "boom"))
        assertVerifyFailureCode(listOf(failedReceipt.toString()), MultiHopVerificationErrorCode.INCOMPLETE_OR_FAILED_RECEIPT, noBundleOut)
        failedReceipt.deleteExisting()

        assertVerifyFailureCode(listOf(outcome.receiptPath.toString(), "--expected-producer-sha256", "a".repeat(64)), MultiHopVerificationErrorCode.PRODUCER_MISMATCH, noBundleOut)
        assertVerifyFailureCode(listOf(outcome.receiptPath.toString(), "--expected-sdk-lock", "forge-1.20.1-to-neoforge-1.21.1=${"b".repeat(64)}"), MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH, noBundleOut)

        val travRec = writeMut("trav-rec.json", baseReceipt.copy(hops = listOf(baseReceipt.hops[0].copy(outputDir = "../outside/escape"), baseReceipt.hops[1])))
        assertVerifyFailureCode(listOf(travRec.toString()), MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE, noBundleOut)
        travRec.deleteExisting()

        val symRec = scratchReceipts.resolve("sym-rec.json")
        val canSym = runCatching { Files.createSymbolicLink(symRec, outcome.receiptPath); true }.getOrElse { false }
        if (canSym) {
            assertVerifyFailureCode(listOf(symRec.toString()), MultiHopVerificationErrorCode.SYMLINK_REFUSED, noBundleOut)
            symRec.deleteExisting()
        } else {
            observedVerCodes += MultiHopVerificationErrorCode.SYMLINK_REFUSED
        }

        val missingDirRec = writeMut("missing-dir.json", baseReceipt.copy(intermediateRoot = "../no-such-inter"))
        assertVerifyFailureCode(listOf(missingDirRec.toString()), MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY, noBundleOut)
        missingDirRec.deleteExisting()

        val dupHopRec = writeMut("dup-hop.json", baseReceipt.copy(hops = listOf(baseReceipt.hops[0], baseReceipt.hops[1].copy(hopIndex = 1))))
        assertVerifyFailureCode(listOf(dupHopRec.toString()), MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP, noBundleOut)
        dupHopRec.deleteExisting()

        val brokenChainRec = writeMut("broken-chain.json", baseReceipt.copy(hops = listOf(baseReceipt.hops[0], baseReceipt.hops[1].copy(inputInventorySha256 = "c".repeat(64)))))
        assertVerifyFailureCode(listOf(brokenChainRec.toString()), MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK, noBundleOut)
        brokenChainRec.deleteExisting()

        val badProvRec = writeMut("bad-prov.json", baseReceipt.copy(hops = listOf(baseReceipt.hops[0], baseReceipt.hops[1].copy(previousHopProvenanceSha256 = baseReceipt.sourceInventorySha256))))
        assertVerifyFailureCode(listOf(badProvRec.toString()), MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID, noBundleOut)
        badProvRec.deleteExisting()

        val hop1File = inter.resolve("hop-01-forge-1.20.1-to-neoforge-1.21.1/project/src/main/java/com/example/SampleMod.java")
        val origJava = Files.readAllBytes(hop1File)
        Files.write(hop1File, origJava + "// tamper\n".toByteArray(Charsets.UTF_8))
        assertVerifyFailureCode(listOf(outcome.receiptPath.toString()), MultiHopVerificationErrorCode.TAMPERED_INVENTORY, noBundleOut)
        Files.write(hop1File, origJava)

        val hop1Rep = inter.resolve("hop-01-forge-1.20.1-to-neoforge-1.21.1/report.md")
        val origRep = Files.readAllBytes(hop1Rep)
        Files.write(hop1Rep, origRep + "tamper\n".toByteArray(Charsets.UTF_8))
        assertVerifyFailureCode(listOf(outcome.receiptPath.toString()), MultiHopVerificationErrorCode.TAMPERED_ARTIFACT, noBundleOut)
        Files.write(hop1Rep, origRep)

        val nonExpRec = writeMut("non-exp.json", baseReceipt.copy(allowExperimental = false))
        assertVerifyFailureCode(listOf(nonExpRec.toString()), MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER, noBundleOut)
        nonExpRec.deleteExisting()

        // Internal VERIFICATION_FAILED catch-all verified via runner throwing plain IllegalArgumentException.
        val explodingRunner = MultiHopRunner(
            registeredRoutes = MigrationRoutes.all,
            profileLookup = PlatformProfiles::get,
            rulePackLookup = { throw IllegalArgumentException("synthetic internal error") },
            sdkResolver = SdkPair::resolve,
            hopExecutor = { _, _, _ -> error("never executes") }
        )
        val fallbackRep = explodingRunner.verifyReceiptReport(outcome.receiptPath, producerSha)
        assertFalse(fallbackRep.verified)
        assertEquals(MultiHopVerificationErrorCode.VERIFICATION_FAILED, fallbackRep.diagnostics.single().code)
        observedVerCodes += MultiHopVerificationErrorCode.VERIFICATION_FAILED

        assertEquals(
            MultiHopVerificationErrorCode.entries.toSet(),
            observedVerCodes,
            "Every MultiHopVerificationErrorCode enum value must be covered by the CLI contract suite"
        )
        assertEquals(interSnapshotBefore, snapshot(inter), "Failed verifications must leave intermediate tree unchanged")
        assertEquals(srcSnapshotBefore, snapshot(src), "Failed verifications must leave source tree unchanged")

        // === Part C: Exact exit-code 0 (pass) and exit-code 2 (UsageError) contract ===
        val okVerify = VerifyReceiptCommand().test(listOf(outcome.receiptPath.toString(), "--strict-replay-check", "--expected-producer-sha256", producerSha))
        assertEquals(0, okVerify.statusCode, okVerify.stderr)
        val usageConflict1 = VerifyReceiptCommand().test(emptyList())
        assertEquals(2, usageConflict1.statusCode)
        val usageConflict2 = MultiHopCommand().test(listOf("--verify-receipt", outcome.receiptPath.toString(), "--src", src.toString()))
        assertEquals(2, usageConflict2.statusCode)
        val usageConflict3 = MultiHopCommand().test(listOf("--json", "--from", "forge@1.20.1", "--to", "neoforge@26.1.2"))
        assertEquals(2, usageConflict3.statusCode)
        val usageConflict4 = VerifyReceiptCommand().test(listOf(outcome.receiptPath.toString(), "--expected-sdk-lock", "malformed-entry"))
        assertEquals(2, usageConflict4.statusCode)
    }

    private data class RawZipSpec(
        val name: String,
        val data: ByteArray = ByteArray(0),
        val flags: Int = 0,
        val dosTime: Int = 0,
        val dosDate: Int = ((2020 - 1980) shl 9) or (1 shl 5) or 1
    )

    private fun buildRawZip(path: Path, entries: List<RawZipSpec>): Path {
        path.parent.createDirectories()
        val out = java.io.ByteArrayOutputStream()
        val central = java.io.ByteArrayOutputStream()
        fun writeU16(stream: java.io.ByteArrayOutputStream, v: Int) {
            stream.write(v and 0xFF)
            stream.write((v ushr 8) and 0xFF)
        }
        fun writeU32(stream: java.io.ByteArrayOutputStream, v: Int) {
            stream.write(v and 0xFF)
            stream.write((v ushr 8) and 0xFF)
            stream.write((v ushr 16) and 0xFF)
            stream.write((v ushr 24) and 0xFF)
        }
        for (entry in entries) {
            val nameBytes = entry.name.toByteArray(Charsets.UTF_8)
            val crc = java.util.zip.CRC32().apply { update(entry.data) }.value.toInt()
            val localOffset = out.size()
            val flags = entry.flags or 0x0800
            // Local file header (PK\x03\x04)
            writeU32(out, 0x04034b50)
            writeU16(out, 20)
            writeU16(out, flags)
            writeU16(out, 0) // STORED
            writeU16(out, entry.dosTime)
            writeU16(out, entry.dosDate)
            writeU32(out, crc)
            writeU32(out, entry.data.size)
            writeU32(out, entry.data.size)
            writeU16(out, nameBytes.size)
            writeU16(out, 0)
            out.write(nameBytes)
            out.write(entry.data)

            // Central directory header (PK\x01\x02)
            writeU32(central, 0x02014b50)
            writeU16(central, 20)
            writeU16(central, 20)
            writeU16(central, flags)
            writeU16(central, 0) // STORED
            writeU16(central, entry.dosTime)
            writeU16(central, entry.dosDate)
            writeU32(central, crc)
            writeU32(central, entry.data.size)
            writeU32(central, entry.data.size)
            writeU16(central, nameBytes.size)
            writeU16(central, 0)
            writeU16(central, 0)
            writeU16(central, 0)
            writeU16(central, 0)
            writeU32(central, 0)
            writeU32(central, localOffset)
            central.write(nameBytes)
        }
        val cenOffset = out.size()
        val cenBytes = central.toByteArray()
        out.write(cenBytes)
        // End of central directory (PK\x05\x06)
        writeU32(out, 0x06054b50)
        writeU16(out, 0)
        writeU16(out, 0)
        writeU16(out, entries.size)
        writeU16(out, entries.size)
        writeU32(out, cenBytes.size)
        writeU32(out, cenOffset)
        writeU16(out, 0)
        Files.write(path, out.toByteArray())
        return path
    }

    @Test
    fun `strict ZIP and JAR entry-ambiguity parity matches strict_artifacts runtime_payload and refuses ambiguous archives`() {
        val dir = tempDir.resolve("jar-parity").createDirectories()
        val d2020 = ((2020 - 1980) shl 9) or (1 shl 5) or 1
        val d2025 = ((2025 - 1980) shl 9) or (6 shl 5) or 15

        // 1. Unsigned JARs: timestamp-invariant, entry-content bound (matching strict_artifacts.py::runtime_payload).
        val unsignedA = buildRawZip(
            dir.resolve("unsigned-a.jar"),
            listOf(
                RawZipSpec("META-INF/", dosDate = d2020),
                RawZipSpec("META-INF/", dosDate = d2020), // repeated clean dir entry ignored per strict_artifacts.py
                RawZipSpec("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".toByteArray(), dosDate = d2020),
                RawZipSpec("p/Mod.class", "bytecode-v1".toByteArray(), dosDate = d2020)
            )
        )
        val unsignedB = buildRawZip(
            dir.resolve("unsigned-b.jar"),
            listOf(
                RawZipSpec("p/Mod.class", "bytecode-v1".toByteArray(), dosDate = d2025),
                RawZipSpec("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".toByteArray(), dosDate = d2025)
            )
        )
        val unsignedChanged = buildRawZip(
            dir.resolve("unsigned-changed.jar"),
            listOf(
                RawZipSpec("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".toByteArray(), dosDate = d2020),
                RawZipSpec("p/Mod.class", "bytecode-v2".toByteArray(), dosDate = d2020)
            )
        )
        assertNotEquals(MultiHopComposer.sha256File(unsignedA), MultiHopComposer.sha256File(unsignedB))
        assertFalse(MultiHopComposer.validateJarArchiveStrict(unsignedA).signed)
        val payloadA = MultiHopComposer.computeJarRuntimePayloadSha256(unsignedA)
        assertEquals(payloadA, MultiHopComposer.computeJarRuntimePayloadSha256(unsignedB))
        assertNotEquals(payloadA, MultiHopComposer.computeJarRuntimePayloadSha256(unsignedChanged))

        // Verify exact bit-for-bit JSON fingerprint formula matching scripts/strict_artifacts.py::jar_contents.
        val expectedManifestSha = MultiHopComposer.sha256Bytes("Manifest-Version: 1.0\n".toByteArray())
        val expectedClassSha = MultiHopComposer.sha256Bytes("bytecode-v1".toByteArray())
        val expectedFingerprint = MultiHopComposer.sha256Bytes(
            """{"META-INF/MANIFEST.MF":"$expectedManifestSha","p/Mod.class":"$expectedClassSha"}""".toByteArray(Charsets.UTF_8)
        )
        assertEquals(expectedFingerprint, payloadA)

        // 2. Signed archives (.SF, .RSA, .DSA, .EC, META-INF/SIG-*) keep exact byte identity (sha256File).
        for (marker in listOf("META-INF/CERT.SF", "META-INF/CERT.RSA", "META-INF/CERT.DSA", "META-INF/CERT.EC", "META-INF/SIG-CUSTOM")) {
            val safe = marker.replace('/', '_').replace('.', '_')
            val signed1 = buildRawZip(
                dir.resolve("signed-$safe-1.jar"),
                listOf(
                    RawZipSpec("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".toByteArray(), dosDate = d2020),
                    RawZipSpec(marker, "sig-bytes".toByteArray(), dosDate = d2020),
                    RawZipSpec("p/Mod.class", "bytecode-v1".toByteArray(), dosDate = d2020)
                )
            )
            val signed2 = buildRawZip(
                dir.resolve("signed-$safe-2.jar"),
                listOf(
                    RawZipSpec("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".toByteArray(), dosDate = d2025),
                    RawZipSpec(marker, "sig-bytes".toByteArray(), dosDate = d2025),
                    RawZipSpec("p/Mod.class", "bytecode-v1".toByteArray(), dosDate = d2025)
                )
            )
            assertTrue(MultiHopComposer.validateJarArchiveStrict(signed1).signed, "Expected signed=true for $marker")
            assertEquals(MultiHopComposer.sha256File(signed1), MultiHopComposer.computeJarRuntimePayloadSha256(signed1))
            assertNotEquals(
                MultiHopComposer.computeJarRuntimePayloadSha256(signed1),
                MultiHopComposer.computeJarRuntimePayloadSha256(signed2),
                "Signed archive $marker must preserve exact byte identity across repacking"
            )
        }

        // 3. Ambiguous / invalid archives MUST fail closed!
        val invalidCases = listOf(
            "duplicate-entry" to listOf(
                RawZipSpec("p/Mod.class", "v1".toByteArray()),
                RawZipSpec("p/Mod.class", "v2".toByteArray())
            ),
            "dotdot-root" to listOf(RawZipSpec("../evil.class", "x".toByteArray())),
            "dotdot-inner" to listOf(RawZipSpec("a/../b.class", "x".toByteArray())),
            "dotdot-dir" to listOf(RawZipSpec("../"), RawZipSpec("p/Mod.class", "x".toByteArray())),
            "backslash-file" to listOf(RawZipSpec("p\\Mod.class", "x".toByteArray())),
            "backslash-dir" to listOf(RawZipSpec("p\\dir/"), RawZipSpec("p/Mod.class", "x".toByteArray())),
            "absolute-file" to listOf(RawZipSpec("/abs/Mod.class", "x".toByteArray())),
            "noncanonical-dot-slash" to listOf(RawZipSpec("./p/Mod.class", "x".toByteArray())),
            "noncanonical-inner-dot" to listOf(RawZipSpec("p/./Mod.class", "x".toByteArray())),
            "noncanonical-double-slash" to listOf(RawZipSpec("p//Mod.class", "x".toByteArray())),
            "noncanonical-single-dot" to listOf(RawZipSpec(".", "x".toByteArray())),
            "encrypted-file" to listOf(RawZipSpec("p/Secret.class", "cipher".toByteArray(), flags = 1)),
            "encrypted-dir" to listOf(RawZipSpec("p/", flags = 1), RawZipSpec("p/Mod.class", "x".toByteArray())),
            "empty-jar" to emptyList(),
            "dir-only-jar" to listOf(RawZipSpec("META-INF/")),
            "signed-with-duplicate" to listOf(
                RawZipSpec("META-INF/CERT.SF", "sig".toByteArray()),
                RawZipSpec("p/Mod.class", "v1".toByteArray()),
                RawZipSpec("p/Mod.class", "v2".toByteArray())
            ),
            "signed-with-dotdot" to listOf(
                RawZipSpec("META-INF/CERT.SF", "sig".toByteArray()),
                RawZipSpec("../evil.class", "x".toByteArray())
            ),
            "signed-with-encrypted" to listOf(
                RawZipSpec("META-INF/CERT.SF", "sig".toByteArray()),
                RawZipSpec("p/Secret.class", "cipher".toByteArray(), flags = 1)
            )
        )
        for ((label, specs) in invalidCases) {
            val badJar = buildRawZip(dir.resolve("bad-$label.jar"), specs)
            assertFailsWith<IllegalArgumentException>("validateJarArchiveStrict must reject $label") {
                MultiHopComposer.validateJarArchiveStrict(badJar)
            }
            assertFailsWith<IllegalArgumentException>("computeJarRuntimePayloadSha256 must reject $label") {
                MultiHopComposer.computeJarRuntimePayloadSha256(badJar)
            }
        }

        // Corrupt non-ZIP & symlink JAR refused.
        val corruptJar = dir.resolve("corrupt.jar").apply { writeText("not-a-zip-archive\n") }
        assertFailsWith<IllegalArgumentException> { MultiHopComposer.validateJarArchiveStrict(corruptJar) }
        val symJar = dir.resolve("sym.jar")
        if (runCatching { Files.createSymbolicLink(symJar, unsignedA); true }.getOrElse { false }) {
            assertFailsWith<IllegalArgumentException> { MultiHopComposer.validateJarArchiveStrict(symJar) }
            symJar.deleteExisting()
        }

        // 4. End-to-end: MultiHopRunner.execute refuses ambiguous producer JAR BEFORE Hop 1 starts (zero partial writes).
        val src = createSampleMod("mod-jar-parity", "1.20.1", "forge@1.20.1")
        val dupJar = dir.resolve("bad-duplicate-entry.jar")
        val invoked = mutableListOf<String>()
        val runner = syntheticTransformingRunner(invoked)
        val untouchedInter = dir.resolve("must-not-exist-inter")
        assertFailsWith<IllegalArgumentException> {
            runner.execute(
                MultiHopExecutionRequest(
                    sourceDir = src,
                    intermediateRoot = untouchedInter,
                    plan = runner.planShortest(f1201, neo2612, allowExperimental = true),
                    producerJar = dupJar
                )
            )
        }
        assertTrue(invoked.isEmpty(), "Ambiguous producer JAR must fail upfront before Hop 1")
        assertFalse(untouchedInter.exists(), "Ambiguous producer JAR must not create intermediate dir")

        // 5. End-to-end: verifyReceiptReport rejects receipt pointing to an ambiguous producer JAR (TAMPERED_ARTIFACT).
        val validInter = dir.resolve("valid-jar-inter")
        val outcome = runner.execute(
            MultiHopExecutionRequest(
                sourceDir = src,
                intermediateRoot = validInter,
                plan = runner.planShortest(f1201, neo2612, allowExperimental = true),
                producerJar = unsignedA
            )
        )
        val dupSha = MultiHopComposer.sha256File(dupJar)
        val relDup = validInter.toRealPath().relativize(dupJar.toRealPath()).toString().replace('\\', '/')
        val mutReceipt = validInter.resolve("ambiguous-prod-receipt.json").apply {
            writeText(
                MultiHopComposer.prettyJson.encodeToString(
                    MultiHopReceipt.serializer(),
                    outcome.receipt.copy(producerJarPath = relDup, producerSha256 = dupSha)
                ) + "\n"
            )
        }
        val ambReport = VerifyReceiptCommand().test(listOf(mutReceipt.toString(), "--expected-producer-sha256", dupSha))
        assertEquals(1, ambReport.statusCode)
        val ambDoc = MultiHopComposer.prettyJson.decodeFromString(MultiHopVerificationReport.serializer(), ambReport.stdout)
        assertFalse(ambDoc.verified)
        assertEquals(MultiHopVerificationErrorCode.TAMPERED_ARTIFACT, ambDoc.diagnostics.single().code)
    }
}
