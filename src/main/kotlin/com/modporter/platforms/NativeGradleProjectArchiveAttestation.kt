package com.modporter.platforms

import com.modporter.core.io.FileKey
import com.modporter.core.io.PhysicalFileIdentity
import com.modporter.core.io.PhysicalFileIdentityException
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.ObservedGradleModuleSelection.Selection
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat
import java.util.zip.ZipFile

/**
 * Binds a selected Gradle project artifact to bytes produced and consumed in one native launch.
 * Task/classpath observations must come from the current internal native listener, not a CLI receipt.
 * A portable file dependency cannot stand in for an identified project archive.
 */
class NativeGradleProjectArchiveAttestation private constructor(
    private val root: Path,
    private val platform: PlatformCoordinate,
    private val selection: Selection,
    private val boundInputs: String,
    private val verifyInputs: () -> String,
    private val placements: Map<Archive, Path>,
    private val expectedConsumers: Set<ConsumerTask>,
    val nonce: String,
    private val fileIdentity: PhysicalFileIdentity,
) {
    enum class TaskOutcome { EXECUTED_SUCCESS, SKIPPED, UP_TO_DATE, FROM_CACHE, FAILED }
    data class BuildIdentity(val nonce: String, val root: Path, val platform: PlatformCoordinate)
    data class Task(val build: BuildIdentity, val module: String, val taskPath: String, val outcome: TaskOutcome)
    /** Internal listener obtains the component's build identity and full Gradle project path, not its filename. */
    data class ProjectComponent(val build: BuildIdentity, val module: String, val file: Path)
    data class ConsumerTask(val module: String, val sourceSet: String, val taskPath: String)
    data class Consumer(val task: ConsumerTask, val components: List<ProjectComponent>)
    data class LinkedArchive(val edge: Archive, val byteCount: Long, val sha256: String)
    data class LinkReceipt(val module: String, val sourceSet: String, val taskPath: String, val archives: List<LinkedArchive>)

    private data class Seal(val key: FileKey, val size: Long, val sha256: String)
    private data class GuardedRead(val expected: Map<Archive, Seal>, val actualComponentPaths: Map<Archive, Path>)
    private val producerInFlight = linkedSetOf<Archive>()
    private val produced = linkedMapOf<Archive, Seal>()
    private val inFlight = linkedMapOf<ConsumerTask, GuardedRead>()
    private val finished = linkedMapOf<ConsumerTask, LinkReceipt>()
    private var sealedSession = false

    fun identity(): BuildIdentity = BuildIdentity(nonce, root, platform)

    /** Immediately before the real producer task begins; only fresh task outputs are admitted. */
    @Synchronized
    fun beforeProducer(build: BuildIdentity, module: String, task: String, archive: Archive) {
        guard(build)
        val output = placements[archive] ?: error("Gradle archive was not admitted by the active graph")
        require(module == archive.producerModule && task == archive.taskPath &&
                freshPath(output) && archive !in produced && producerInFlight.add(archive)) {
            "Native producer identity or output freshness could not be proved"
        }
    }

    /** Called after the actual native producer task succeeds, before its dependent consumer is allowed to run. */
    @Synchronized
    fun produced(task: Task, archive: Archive, reportedOutput: Path): LinkedArchive {
        guard(task.build)
        require(task.outcome == TaskOutcome.EXECUTED_SUCCESS &&
                archive.producerModule == task.module && archive.taskPath == task.taskPath) {
            "No fresh successful task event for this Gradle archive"
        }
        val expected = placements[archive] ?: error("Gradle archive was not admitted by the active graph")
        require(regularPath(reportedOutput, fileIdentity) == expected && archive !in produced && producerInFlight.remove(archive)) { "Incorrect or duplicate Gradle producer output" }
        val seal = scan(expected, checkArchive = true, fileIdentity = fileIdentity)
        produced[archive] = seal
        return LinkedArchive(archive, seal.size, seal.sha256)
    }

    /**
     * Called by the native listener once the actual task classpath resolves and before its action starts.
     * The caller must bind the consumer task path to that native source set; this layer does not guess task names.
     */
    @Synchronized
    fun beforeConsumer(build: BuildIdentity, c: Consumer) {
        guard(build)
        val key = c.task
        require(key in expectedConsumers && key !in inFlight && key !in finished) {
            "Unplanned or duplicate Gradle consumer task lifecycle"
        }
        val expectedArchives = selection.dependencyFirst.singleOrNull { it.module.path == key.module }
            ?.module?.sourceSets?.singleOrNull { it.name == key.sourceSet }
            ?.projectArchives ?: error("Unknown Gradle project source set")
        require(expectedArchives.isNotEmpty() && c.components.size == expectedArchives.size) {
            "Observed project archive component set differs from the verified graph"
        }
        val paths = linkedMapOf<Archive, Path>()
        val ensured = linkedMapOf<Archive, Seal>()
        for (component in c.components) {
            guard(component.build)
            val input = regularPath(component.file, fileIdentity)
            val edge = expectedArchives.singleOrNull { it.producerModule == component.module && placements[it] == input }
                ?: error("Consumer classpath archive does not come from the selected Gradle producer")
            val seal = produced[edge] ?: error("Current launch has no successful producer archive event")
            require(paths.put(edge, input) == null && scan(input, checkArchive = false, fileIdentity = fileIdentity) == seal) {
                "Consumer project archive changed after the observed producer task"
            }
            ensured[edge] = seal
        }
        require(ensured.keys == expectedArchives.toSet()) { "Consumer classpath lost a verified project dependency" }
        inFlight[key] = GuardedRead(ensured, paths)
    }

    /** Called after the real native consumer action: a failed/cache-skipped run is not acceptance. */
    @Synchronized
    fun afterConsumer(task: Task, sourceSet: String) {
        guard(task.build)
        val key = ConsumerTask(task.module, sourceSet, task.taskPath)
        val slot = inFlight.remove(key) ?: error("Gradle consumer had no matching pre-action artifact proof")
        require(key !in finished && task.outcome == TaskOutcome.EXECUTED_SUCCESS) {
            "No fresh successful Gradle consumer task"
        }
        val linked = slot.expected.map { (archive, seal) ->
            val observed = scan(slot.actualComponentPaths.getValue(archive), checkArchive = false, fileIdentity = fileIdentity)
            require(observed == seal) { "Gradle producer archive changed during the consumer action" }
            LinkedArchive(archive, seal.size, seal.sha256)
        }
        finished[key] = LinkReceipt(task.module, sourceSet, task.taskPath, linked)
    }

    /** Call on the current native process exit. Seals evidence only; not an overall migration or strict result. */
    @Synchronized
    fun completeNativeLaunch(build: BuildIdentity, exitCode: Int): List<LinkReceipt> {
        guard(build)
        if (exitCode != 0) {
            abort()
            error("Native Gradle launch did not finish successfully")
        }
        require(inFlight.isEmpty() && producerInFlight.isEmpty() && finished.keys == expectedConsumers) {
            "Current native Gradle launch did not complete the admitted producer/consumer tasks"
        }
        produced.forEach { (edge, seal) ->
            require(scan(placements.getValue(edge), checkArchive = false, fileIdentity = fileIdentity) == seal) {
                "Gradle producer output changed before native completion"
            }
        }
        val receipts = finished.values.toList()
        abort()
        return receipts
    }

    /** A command/process failure must call abort; no proof from that launch may be used by a later launch. */
    @Synchronized
    fun abort() {
        sealedSession = true
        producerInFlight.clear()
        produced.clear()
        inFlight.clear()
        finished.clear()
    }

    private fun guard(build: BuildIdentity) {
        require(!sealedSession && build.nonce == nonce && build.root == root && build.platform == platform) {
            "Stale, foreign, or cross-platform native Gradle observation"
        }
        require(verifyInputs() == boundInputs) { "Build scripts or bound source inputs changed during native Gradle launch" }
    }

    companion object {
        private val taskPath = Regex("(?:[:][A-Za-z0-9_.-]+)+")
        private val hexSha = Regex("[0-9a-f]{64}")
        private val hex = HexFormat.of()
        /** Fresh namespace; there is no delete/reuse fallback if an expected output already exists. */
        fun open(
            root: Path,
            platform: PlatformCoordinate,
            selection: Selection,
            placements: Map<Archive, Path>,
            expectedConsumers: Set<ConsumerTask>,
            verifyInputs: () -> String,
        ): NativeGradleProjectArchiveAttestation =
            open(root, platform, selection, placements, expectedConsumers, PhysicalFileIdentity.Default, verifyInputs)

        internal fun open(
            root: Path,
            platform: PlatformCoordinate,
            selection: Selection,
            placements: Map<Archive, Path>,
            expectedConsumers: Set<ConsumerTask>,
            fileIdentity: PhysicalFileIdentity,
            verifyInputs: () -> String,
        ): NativeGradleProjectArchiveAttestation {
            val canonical = try {
                root.toRealPath()
            } catch (e: IOException) {
                throw IllegalArgumentException("Native worktree must be canonical", e)
            }
            require(canonical == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Native worktree must be canonical" }
            try {
                fileIdentity.requireDirectory(canonical)
            } catch (e: PhysicalFileIdentityException) {
                throw IllegalArgumentException(e.message ?: "Native worktree must be canonical", e)
            }
            val fingerprint = verifyInputs()
            require(fingerprint.matches(hexSha)) { "Missing native launch input fingerprint" }
            // Every placement is an actual structured Gradle output, not copied from a guessed archive basename.
            val scopes = selection.dependencyFirst
            require(platform == selection.source && scopes.isNotEmpty() &&
                    scopes.any { it.module.path == selection.producerModule }) {
                "Gradle archive launch platform differs from its observed module graph"
            }
            require(scopes.all {
                val moduleDir = canonical.resolve(it.module.relativeDirectory).normalize()
                it.directory == moduleDir && moduleDir.startsWith(canonical) && moduleDir.toRealPath() == moduleDir
            }) { "Gradle archive launch root differs from its observed module graph" }
            require(expectedConsumers.isNotEmpty() && expectedConsumers.all {
                it.taskPath.matches(taskPath) && it.taskPath.substringBeforeLast(':').ifEmpty { ":" } == it.module
            }) { "Native consumer task paths are not bound to their admitted modules" }
            val required = expectedConsumers.flatMap { c ->
                val edgeSet = scopes.singleOrNull { it.module.path == c.module }?.module?.sourceSets
                    ?.singleOrNull { it.name == c.sourceSet }?.projectArchives
                    ?: error("Expected Gradle consumer source set is not in the admitted graph")
                require(edgeSet.isNotEmpty()) { "Expected Gradle consumer has no admitted project archive edge" }
                edgeSet
            }.toSet()
            require(required.isNotEmpty() && placements.keys == required && placements.values.toSet().size == placements.size) {
                "Native archive placements do not match the selected Gradle archive edge set"
            }
            placements.forEach { (edge, output) ->
                val producer = scopes.single { it.module.path == edge.producerModule }.module
                require(edge in producer.producedArchives)
                val ownerDir = canonical.resolve(producer.relativeDirectory).normalize()
                require(output.isAbsolute && output == canonical.resolve(edge.relativeOutput).normalize() &&
                        output.startsWith(ownerDir) &&
                        output.fileName.toString().endsWith(".jar") &&
                        scopes.none {
                            it.module.path != producer.path &&
                                canonical.resolve(it.module.relativeDirectory).normalize().startsWith(ownerDir) &&
                                output.startsWith(canonical.resolve(it.module.relativeDirectory).normalize())
                        }) { "Producer archive path leaves its owning project" }
                require(freshPath(output)) { "Native archive placement is aliased or not fresh" }
            }
            val session = ByteArray(16).also(SecureRandom()::nextBytes)
            return NativeGradleProjectArchiveAttestation(canonical, platform, selection, fingerprint, verifyInputs,
                placements.toMap(), expectedConsumers.toSet(), hex.formatHex(session), fileIdentity)
        }

        private fun freshPath(output: Path): Boolean {
            val nearestOwnedParent = generateSequence(output.parent) { it.parent }
                .firstOrNull { Files.exists(it, NOFOLLOW_LINKS) }
            return nearestOwnedParent != null && nearestOwnedParent.toRealPath() == nearestOwnedParent &&
                !Files.exists(output, NOFOLLOW_LINKS)
        }

        private fun regularPath(path: Path, fileIdentity: PhysicalFileIdentity): Path {
            try {
                fileIdentity.requireRegularFile(path)
            } catch (e: PhysicalFileIdentityException) {
                throw IllegalArgumentException(e.message ?: "Native project archive must be a canonical regular file", e)
            }
            return path
        }

        private fun scan(path: Path, checkArchive: Boolean, fileIdentity: PhysicalFileIdentity): Seal {
            val digest = MessageDigest.getInstance("SHA-256")
            val verified = try {
                fileIdentity.readVerifiedStream(
                    path = path,
                    postReadVerify = { if (checkArchive) verifyZipDirectory(it) },
                ) { stream ->
                    val data = ByteArray(65536)
                    while (true) {
                        val count = stream.read(data)
                        if (count < 0) break
                        if (count > 0) digest.update(data, 0, count)
                    }
                }
            } catch (e: PhysicalFileIdentityException) {
                throw IllegalArgumentException(e.message ?: "Native archive changed while calculating its digest", e)
            }
            return Seal(verified.key, verified.size, hex.formatHex(digest.digest()))
        }

        private fun verifyZipDirectory(file: Path) {
            try {
                ZipFile(file.toFile()).use { jar ->
                    val names = hashSetOf<String>()
                    var hasCompiledClass = false
                    jar.entries().asSequence().forEach { entry ->
                        require(names.add(entry.name)) { "Duplicate native archive entry" }
                        if (!entry.isDirectory && entry.name.endsWith(".class")) {
                            jar.getInputStream(entry).use {
                                require(it.readNBytes(4).contentEquals(byteArrayOf(0xca.toByte(), 0xfe.toByte(), 0xba.toByte(), 0xbe.toByte()))) {
                                    "Invalid class bytes in native project archive"
                                }
                            }
                            hasCompiledClass = true
                        }
                    }
                    require(hasCompiledClass) { "Native compile archive contains no class records" }
                }
            } catch (e: IOException) {
                throw IllegalArgumentException("Native project archive is unreadable", e)
            }
        }
    }
}
