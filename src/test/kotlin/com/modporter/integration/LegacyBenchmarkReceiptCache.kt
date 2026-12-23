package com.modporter.integration

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.HexFormat

/** Local evidence for a previously completed 1.21.1 runtime suite. */
internal class LegacyBenchmarkReceiptCache private constructor(
    private val record: Path,
    private val key: String,
    private val channel: FileChannel,
    private val lock: FileLock,
    private val requestedTasks: Set<String>,
    private val includeGameLogs: Boolean,
    private val scopeStillValid: () -> Boolean
) : AutoCloseable {
    @Serializable
    data class Verdict(
        val server: RealModBenchmarkTest.CheckResult,
        val gameTest: RealModBenchmarkTest.CheckResult,
        val client: RealModBenchmarkTest.CheckResult,
        val clientWorld: RealModBenchmarkTest.CheckResult,
        val review: StrictReviewValidationSummary,
        val capability: LegacyCapabilityNativeValidation
    )

    @Serializable
    private data class Artifact(val path: String, val sha256: String)

    @Serializable
    private data class Receipt(
        val schema: String,
        val key: String,
        val caseId: String,
        val originalReports: String,
        val originalOutput: String?,
        val evidence: Map<String, Artifact>,
        val verdict: Verdict
    )

    @Serializable
    private data class WorldReceipt(val world: String, val worldSha256: String, val serverLog: Artifact)

    private val logRoles = requestedTasks.flatMap { if (includeGameLogs) listOf(it, "$it.game") else listOf(it) }

    fun lookup(reports: Path, caseId: String, verifyLog: (Path) -> Boolean): Verdict? = runCatching {
        if (!Files.isRegularFile(record, NOFOLLOW_LINKS)) return null
        require(scopeStillValid()) { "Runtime inputs changed while waiting for the cache" }
        val prior = Json.decodeFromString<Receipt>(Files.readString(record))
        require(prior.schema == schema && prior.key == key && prior.caseId == caseId)
        require(prior.evidence.keys.containsAll(logRoles))
        for (artifact in prior.evidence.values) require(hash(Path.of(artifact.path)) == artifact.sha256)
        require(pass(prior.verdict, requestedTasks))
        require(logRoles.all { verifyLog(Path.of(prior.evidence.getValue(it).path)) })
        for (task in logRoles) {
            val file = Path.of(prior.evidence.getValue(task).path)
            Files.copy(file, reports.resolve("$caseId-$task.log"))
        }
        prior.evidence["worldOrigins"]?.let {
            Files.copy(Path.of(it.path), LegacyDimensionVisits.origins(reports.resolve("$caseId-runClientWorld.log")))
        }
        Files.copy(record, reports.resolve("$caseId-reused-runtime.json"))
        prior.verdict
    }.getOrNull()

    fun remember(reports: Path, caseId: String, verdict: Verdict, retainedOutput: Path? = null) {
        require(pass(verdict, requestedTasks))
        require(scopeStillValid()) { "Runtime inputs changed during the benchmark" }
        val evidence = linkedMapOf<String, Artifact>()
        fun add(name: String, path: Path, expected: String? = null) {
            val digest = hash(path)
            require(expected == null || digest == expected)
            evidence[name] = Artifact(path.toAbsolutePath().toString(), digest)
        }
        for (task in logRoles) add(task, reports.resolve("$caseId-$task.log"))
        val origins = LegacyDimensionVisits.origins(reports.resolve("$caseId-runClientWorld.log"))
        if ("runClientWorld" in requestedTasks && Files.isRegularFile(origins, NOFOLLOW_LINKS)) add("worldOrigins", origins)
        fun addRecorded(name: String, path: String?, digest: String?) {
            if (path != null) add(name, Path.of(path), requireNotNull(digest))
        }
        addRecorded("review", verdict.review.receiptPath, verdict.review.receiptSha256)
        addRecorded("review-wrapper", verdict.review.wrapperReceiptPath, verdict.review.wrapperReceiptSha256)
        addRecorded("capability", verdict.capability.receiptPath, verdict.capability.receiptSha256)
        addRecorded("capability-trace", verdict.capability.tracePath, verdict.capability.traceSha256)
        addRecorded("capability-wrapper", verdict.capability.wrapperReceiptPath, verdict.capability.wrapperReceiptSha256)
        if (retainedOutput != null && "runGameTestServer" in requestedTasks) {
            val fixture = reports.resolve("$caseId-gametest-world-fixture.json")
            add("gameTestFixture", fixture)
            val props = Json.parseToJsonElement(Files.readString(fixture)).jsonObject
            val script = Path.of(props.getValue("initScript").jsonPrimitive.content)
            add("gameTestInit", script)
            add("gameTestWorld", reports.resolve("$caseId-gametest-universe/world/session.lock"))
            val launcherRoot = retainedOutput.resolve("build/minecraft-mod-testing/nested-launchers")
            if (Files.isDirectory(launcherRoot)) {
                val launcher = Files.list(launcherRoot).use { files ->
                    files.filter { Files.isRegularFile(it) && Files.readString(it).contains("'runGameTestServer'") }
                        .toList().single()
                }
                add("gameTestLauncher", launcher)
            }
        }
        val temporary = Files.createTempFile(record.parent, "runtime-", ".tmp")
        try {
            Files.writeString(temporary, Json.encodeToString(Receipt(
                schema, key, caseId, reports.toAbsolutePath().toString(),
                retainedOutput?.toAbsolutePath()?.toString(), evidence, verdict
            )))
            Files.move(temporary, record, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    override fun close() {
        try {
            lock.release()
        } finally {
            channel.close()
        }
    }

    companion object {
        private const val schema = "modporter.legacy-benchmark-runtime.v3"
        private val tasks = listOf("runServer", "runGameTestServer", "runClient", "runClientWorld")

        private fun pass(verdict: Verdict, requested: Set<String>): Boolean {
            val statuses = listOf(verdict.server, verdict.gameTest, verdict.client, verdict.clientWorld)
            return tasks.zip(statuses).all { (task, check) ->
                check.status == if (task in requested) RealModBenchmarkTest.CheckStatus.PASS else RealModBenchmarkTest.CheckStatus.NOT_RUN
            } &&
                verdict.review.state != "FAILED" && verdict.review.unresolvedCount == 0 &&
                verdict.capability.state != "FAILED"
        }

        fun open(directory: Path, key: String, requested: Set<String> = tasks.toSet(), includeGameLogs: Boolean = true,
                 scopeStillValid: () -> Boolean): LegacyBenchmarkReceiptCache {
            require(key.matches(Regex("[a-f0-9]{64}")))
            require(requested.isNotEmpty() && tasks.containsAll(requested))
            Files.createDirectories(directory)
            val channel = FileChannel.open(directory.resolve("$key.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            try {
                val lock = channel.lock()
                return LegacyBenchmarkReceiptCache(directory.resolve("$key.json"), key, channel, lock, requested, includeGameLogs, scopeStillValid)
            } catch (failure: Exception) {
                channel.close()
                throw failure
            }
        }

        fun worldFixture(
            root: Path, key: String, log: Path, generate: () -> Path?, copy: (Path, Path) -> Unit
        ): Path? {
            require(key.matches(Regex("[a-f0-9]{64}")))
            Files.createDirectories(root)
            FileChannel.open(root.resolve("$key.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    val record = root.resolve("$key.json")
                    val retained = runCatching {
                        val receipt = Json.decodeFromString<WorldReceipt>(Files.readString(record))
                        val world = Path.of(receipt.world).toRealPath()
                        val sourceLog = Path.of(receipt.serverLog.path)
                        require(world.startsWith(root.toRealPath()) &&
                            treeHash(world) == receipt.worldSha256 && hash(sourceLog) == receipt.serverLog.sha256)
                        Files.copy(sourceLog, log)
                        world
                    }.getOrNull()
                    if (retained != null) return retained

                    val generated = generate() ?: return null
                    // The reusable path is canonical. Return the same path on the initial
                    // generation even when Windows supplied an 8.3 alias for the temp root.
                    val snapshot = Files.createTempDirectory(root, "world-").toRealPath()
                    val world = snapshot.resolve("world")
                    Files.createDirectory(world)
                    copy(generated, world)
                    val logCopy = snapshot.resolve("server.log")
                    Files.copy(log, logCopy)
                    val worldReceipt = WorldReceipt(world.toString(), treeHash(world), Artifact(logCopy.toString(), hash(logCopy)))
                    val pending = snapshot.resolve("receipt.json")
                    Files.writeString(pending, Json.encodeToString(worldReceipt))
                    Files.move(pending, record, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    return world
                }
            }
        }

        fun harnessHashes(harness: Path): Map<Path, String> {
            val files = Files.walk(harness).use { paths ->
                paths.filter { it.toString().endsWith(".kt") }
                    .filter { it.fileName.toString() == "RealModBenchmarkTest.kt" ||
                        !it.fileName.toString().endsWith("Test.kt") }
                    .sorted().toList()
            }
            require(harness.resolve("RealModBenchmarkTest.kt") in files)
            return files.associateWith { hash(it) }
        }

        fun hash(path: Path): String {
            require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Missing or linked cache input: $path" }
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path).use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return HexFormat.of().formatHex(digest.digest())
        }

        fun treeHash(root: Path, excluded: Set<String> = emptySet()): String {
            require(Files.isDirectory(root, NOFOLLOW_LINKS)) { "Missing or linked cache tree: $root" }
            val canonical = root.toRealPath()
            val rows = mutableListOf<String>()
            Files.walkFileTree(root, object : java.nio.file.SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                    if (dir != root && dir.fileName.toString() in excluded) return java.nio.file.FileVisitResult.SKIP_SUBTREE
                    require(dir.toRealPath() == canonical.resolve(root.relativize(dir))) { "Linked cache directory: $dir" }
                    return java.nio.file.FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                    if (file.fileName.toString() !in excluded) {
                        rows += root.relativize(file).toString().replace('\\', '/') + "\u0000" + hash(file)
                    }
                    return java.nio.file.FileVisitResult.CONTINUE
                }
            })
            return digest(rows.sorted())
        }

        fun digest(parts: List<String>): String {
            val hasher = MessageDigest.getInstance("SHA-256")
            for (part in parts) {
                val bytes = part.toByteArray(UTF_8)
                hasher.update(bytes.size.toString().toByteArray(UTF_8))
                hasher.update(0)
                hasher.update(bytes)
            }
            return HexFormat.of().formatHex(hasher.digest())
        }
    }
}
