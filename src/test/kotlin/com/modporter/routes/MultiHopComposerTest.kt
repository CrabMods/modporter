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
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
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
}
