package com.modporter.core.pipeline

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.DosFileAttributeView
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat

/** Observed live file state recorded before staging edits so concurrent external changes are never clobbered. */
sealed interface FileBaseline {
    data object Absent : FileBaseline
    data class Present(val sha256: String) : FileBaseline
}

/** Complete ordered file publication plan executed atomically with reverse-order rollback on fault. */
data class FilePublishPlan(
    val root: Path,
    val writes: Map<Path, ByteArray>,
    val deletes: Set<Path> = emptySet(),
    val executables: Set<Path> = emptySet(),
    val expectedBaselines: Map<Path, FileBaseline> = emptyMap(),
    val cleanupEmptyDirs: Set<Path> = emptySet(),
)

/**
 * Transactional filesystem publisher:
 * 1. Preflights every target, parent directory, link, writability, and baseline BEFORE any mutation.
 * 2. Takes recoverable byte + mode backups outside the project before mutating each file.
 * 3. Protects concurrent external edits before mutating AND before rolling back.
 * 4. Rolls back every completed directory creation, add, modification, delete, and mode change in reverse order on fault.
 * 5. On rollback failure, retains the recovery backup directory with a JSON manifest, preserves the primary exception,
 *    records every rollback failure and recovery location, and reports PARTIAL_OR_UNKNOWN.
 */
class FilePublishTransaction private constructor(
    private val backupParentDir: Path?,
    private val stepObserver: ((StepKind, Path) -> Unit)?,
) {
    constructor(backupParentDir: Path? = null) : this(backupParentDir, null)

    internal enum class StepKind {
        BEFORE_WRITE,
        AFTER_OPEN_WRITE,
        BEFORE_DELETE,
        BEFORE_EXECUTABLE,
        BEFORE_ROLLBACK,
    }
    private sealed interface AppliedAction {
        val relPath: String

        data class CreatedDir(val dir: Path, override val relPath: String) : AppliedAction

        data class AddedFile(
            val file: Path,
            override val relPath: String,
            var writtenSha256: String?,
            var partiallyWritten: Boolean,
        ) : AppliedAction

        data class ModifiedFile(
            val file: Path,
            override val relPath: String,
            val backupFile: Path,
            val originalSha256: String,
            val originalPosixModes: Set<PosixFilePermission>?,
            val originalDosReadOnly: Boolean?,
            var writtenSha256: String?,
            var partiallyWritten: Boolean,
        ) : AppliedAction

        data class DeletedFile(
            val file: Path,
            override val relPath: String,
            val backupFile: Path,
            val originalSha256: String,
            val originalPosixModes: Set<PosixFilePermission>?,
            val originalDosReadOnly: Boolean?,
        ) : AppliedAction

        data class ChangedPermissions(
            val file: Path,
            override val relPath: String,
            val expectedSha256: String,
            val originalPosixModes: Set<PosixFilePermission>?,
            val originalExecutable: Boolean,
        ) : AppliedAction
    }

    @Serializable
    private data class BackupEntry(
        val relPath: String,
        val action: String,
        val backupFile: String?,
        val originalSha256: String?,
        val originalPosixMode: String?,
        val writtenSha256: String?,
    )

    @Serializable
    private data class RecoveryManifest(
        val schema: String = "modporter.tx-recovery.v1",
        val primaryError: String,
        val rollbackFailures: List<String>,
        val entries: List<BackupEntry>,
    )

    private data class PreflightSnapshot(
        val base: Path,
        val writes: LinkedHashMap<Path, ByteArray>,
        val deletes: LinkedHashSet<Path>,
        val executables: LinkedHashSet<Path>,
        val baselines: Map<Path, FileBaseline>,
        val cleanupEmptyDirs: LinkedHashSet<Path>,
    )

    fun execute(plan: FilePublishPlan): PublishOutcome {
        val (snapshot, preflightError) = inspectPreflight(plan)
        if (preflightError != null || snapshot == null) {
            return PublishOutcome.Discarded(preflightError ?: "Invalid publication plan.")
        }
        if (snapshot.writes.isEmpty() && snapshot.deletes.isEmpty() &&
            snapshot.executables.isEmpty() && snapshot.cleanupEmptyDirs.isEmpty()
        ) {
            return PublishOutcome.Committed
        }

        val tmpRoot = try {
            (backupParentDir ?: Path.of(System.getProperty("java.io.tmpdir"))).toAbsolutePath().normalize().toRealPath()
        } catch (e: IOException) {
            return PublishOutcome.Discarded("Cannot resolve transaction backup directory: ${e.javaClass.simpleName}")
        }
        val backupDir = try {
            Files.createTempDirectory(tmpRoot, "modporter-recovery-")
        } catch (e: IOException) {
            return PublishOutcome.Discarded("Cannot create transaction backup directory: ${e.javaClass.simpleName}")
        }
        val backupFilesDir = backupDir.resolve("files")
        val journal = mutableListOf<AppliedAction>()
        val manifestEntries = mutableListOf<BackupEntry>()
        val writtenHashes = linkedMapOf<Path, String>()
        var backupCounter = 0

        try {
            Files.createDirectories(backupFilesDir)
            for ((path, newBytes) in snapshot.writes) {
                val writtenSha = applyWriteOperation(
                    base = snapshot.base,
                    path = path,
                    newBytes = newBytes,
                    expectedBaseline = snapshot.baselines[path],
                    backupFilesDir = backupFilesDir,
                    nextBackupName = { "item-${++backupCounter}.bak" },
                    journal = journal,
                    manifestEntries = manifestEntries,
                )
                writtenHashes[path] = writtenSha
            }
            for (path in snapshot.deletes) {
                applyDeleteOperation(
                    base = snapshot.base,
                    path = path,
                    expectedBaseline = snapshot.baselines[path],
                    backupFilesDir = backupFilesDir,
                    nextBackupName = { "item-${++backupCounter}.bak" },
                    journal = journal,
                    manifestEntries = manifestEntries,
                )
            }
            for (path in snapshot.executables) {
                val expectedSha = writtenHashes[path]
                    ?: (snapshot.baselines[path] as? FileBaseline.Present)?.sha256
                    ?: throw IOException("Missing verified content baseline for executable ${rel(snapshot.base, path)}")
                applyExecutableOperation(
                    base = snapshot.base,
                    path = path,
                    expectedSha256 = expectedSha,
                    journal = journal,
                    manifestEntries = manifestEntries,
                )
            }
            for (dir in snapshot.cleanupEmptyDirs) {
                pruneEmptyDirectories(snapshot.base, dir)
            }
            deleteDirectoryTree(backupDir)
            return PublishOutcome.Committed
        } catch (primary: Throwable) {
            val isHandledPublishError = primary is IOException || primary is SecurityException
            val hadMutations = journal.isNotEmpty()
            val rollbackFailures = rollback(snapshot.base, journal, primary, backupDir, tmpRoot)
            val primarySummary = sanitizeError(primary, snapshot.base, backupDir, tmpRoot)
            if (rollbackFailures.isEmpty()) {
                runCatching { deleteDirectoryTree(backupDir) }
                if (!isHandledPublishError) throw primary
                return if (!hadMutations) {
                    PublishOutcome.Discarded("Publishing edits failed before mutation ($primarySummary).")
                } else {
                    PublishOutcome.RolledBack(
                        "Publishing edits failed ($primarySummary). All completed writes were rolled back cleanly."
                    )
                }
            }
            val manifestWriteError = runCatching {
                writeRecoveryManifest(backupDir, primarySummary, rollbackFailures, manifestEntries)
            }.exceptionOrNull()
            if (manifestWriteError != null) {
                primary.addSuppressed(manifestWriteError)
                rollbackFailures.add("Failed to write recovery manifest (${manifestWriteError.javaClass.simpleName}).")
            }
            if (!isHandledPublishError) {
                primary.addSuppressed(
                    IOException(
                        "Rollback failed; recovery backup retained at $backupDir: ${rollbackFailures.joinToString("; ")}"
                    )
                )
                throw primary
            }
            val errors = buildList {
                add("Publishing edits failed ($primarySummary).")
                add("Rollback did not complete cleanly: ${rollbackFailures.joinToString("; ")}")
                add(
                    "Recovery backup retained at <tmpdir>/${backupDir.fileName} " +
                        "(contains manifest.json and original file copies)."
                )
            }
            return PublishOutcome.PartialOrUnknown(errors, recoveryBackupDir = backupDir)
        }
    }

    private fun applyWriteOperation(
        base: Path,
        path: Path,
        newBytes: ByteArray,
        expectedBaseline: FileBaseline?,
        backupFilesDir: Path,
        nextBackupName: () -> String,
        journal: MutableList<AppliedAction>,
        manifestEntries: MutableList<BackupEntry>,
    ): String {
        val relPath = rel(base, path)
        stepObserver?.invoke(StepKind.BEFORE_WRITE, path)
        ensureParentDirectories(base, path.parent, journal)
        val existed = !Files.notExists(path, NOFOLLOW_LINKS)
        val newSha = sha256(newBytes)
        if (existed) {
            if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                throw IOException("Destination is linked or not a regular file: $relPath")
            }
            val origBytes = Files.readAllBytes(path)
            val origSha = sha256(origBytes)
            when (expectedBaseline) {
                FileBaseline.Absent -> throw IOException("Concurrent creation detected on $relPath")
                is FileBaseline.Present -> if (origSha != expectedBaseline.sha256) {
                    throw IOException("Concurrent modification detected on $relPath")
                }
                null -> Unit
            }
            if (!Files.isWritable(path)) {
                throw AccessDeniedException(relPath)
            }
            val origPosix = readPosixPermissions(path)
            val origDos = readDosReadOnly(path)
            val backupName = nextBackupName()
            val backupFile = backupFilesDir.resolve(backupName)
            Files.write(backupFile, origBytes)
            val out = Files.newOutputStream(path, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            val entry = AppliedAction.ModifiedFile(
                file = path,
                relPath = relPath,
                backupFile = backupFile,
                originalSha256 = origSha,
                originalPosixModes = origPosix,
                originalDosReadOnly = origDos,
                writtenSha256 = null,
                partiallyWritten = true,
            )
            journal.add(entry)
            manifestEntries.add(
                BackupEntry(
                    relPath = relPath,
                    action = "MODIFY",
                    backupFile = "files/$backupName",
                    originalSha256 = origSha,
                    originalPosixMode = origPosix?.let { PosixFilePermissions.toString(it) },
                    writtenSha256 = newSha,
                )
            )
            out.use { stream ->
                stepObserver?.invoke(StepKind.AFTER_OPEN_WRITE, path)
                stream.write(newBytes)
                stream.flush()
            }
            entry.writtenSha256 = newSha
            entry.partiallyWritten = false
            return newSha
        } else {
            if (expectedBaseline is FileBaseline.Present) {
                throw IOException("Concurrent deletion detected on $relPath")
            }
            val out = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            val entry = AppliedAction.AddedFile(
                file = path,
                relPath = relPath,
                writtenSha256 = null,
                partiallyWritten = true,
            )
            journal.add(entry)
            manifestEntries.add(
                BackupEntry(
                    relPath = relPath,
                    action = "ADD",
                    backupFile = null,
                    originalSha256 = null,
                    originalPosixMode = null,
                    writtenSha256 = newSha,
                )
            )
            out.use { stream ->
                stepObserver?.invoke(StepKind.AFTER_OPEN_WRITE, path)
                stream.write(newBytes)
                stream.flush()
            }
            entry.writtenSha256 = newSha
            entry.partiallyWritten = false
            return newSha
        }
    }

    private fun applyDeleteOperation(
        base: Path,
        path: Path,
        expectedBaseline: FileBaseline?,
        backupFilesDir: Path,
        nextBackupName: () -> String,
        journal: MutableList<AppliedAction>,
        manifestEntries: MutableList<BackupEntry>,
    ) {
        val relPath = rel(base, path)
        stepObserver?.invoke(StepKind.BEFORE_DELETE, path)
        if (Files.notExists(path, NOFOLLOW_LINKS)) {
            if (expectedBaseline is FileBaseline.Present) {
                throw IOException("Concurrent deletion detected on $relPath")
            }
            return
        }
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) {
            throw IOException("Delete target is linked or not a regular file: $relPath")
        }
        val origBytes = Files.readAllBytes(path)
        val origSha = sha256(origBytes)
        if (expectedBaseline is FileBaseline.Present && origSha != expectedBaseline.sha256) {
            throw IOException("Concurrent modification detected on $relPath")
        }
        val origPosix = readPosixPermissions(path)
        val origDos = readDosReadOnly(path)
        val backupName = nextBackupName()
        val backupFile = backupFilesDir.resolve(backupName)
        Files.write(backupFile, origBytes)
        Files.delete(path)
        journal.add(
            AppliedAction.DeletedFile(
                file = path,
                relPath = relPath,
                backupFile = backupFile,
                originalSha256 = origSha,
                originalPosixModes = origPosix,
                originalDosReadOnly = origDos,
            )
        )
        manifestEntries.add(
            BackupEntry(
                relPath = relPath,
                action = "DELETE",
                backupFile = "files/$backupName",
                originalSha256 = origSha,
                originalPosixMode = origPosix?.let { PosixFilePermissions.toString(it) },
                writtenSha256 = null,
            )
        )
    }

    private fun applyExecutableOperation(
        base: Path,
        path: Path,
        expectedSha256: String,
        journal: MutableList<AppliedAction>,
        manifestEntries: MutableList<BackupEntry>,
    ) {
        val relPath = rel(base, path)
        stepObserver?.invoke(StepKind.BEFORE_EXECUTABLE, path)
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) {
            throw IOException("Executable target is missing, linked, or not a regular file: $relPath")
        }
        val liveSha = sha256(Files.readAllBytes(path))
        if (liveSha != expectedSha256) {
            throw IOException("Concurrent modification detected on $relPath")
        }
        val view = Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
        if (view != null) {
            val origPerms = view.readAttributes().permissions().toSet()
            if (PosixFilePermission.OWNER_EXECUTE !in origPerms) {
                val updated = origPerms.toMutableSet().apply {
                    add(PosixFilePermission.OWNER_EXECUTE)
                    add(PosixFilePermission.GROUP_EXECUTE)
                    add(PosixFilePermission.OTHERS_EXECUTE)
                }
                Files.setPosixFilePermissions(path, updated)
                journal.add(
                    AppliedAction.ChangedPermissions(
                        file = path,
                        relPath = relPath,
                        expectedSha256 = expectedSha256,
                        originalPosixModes = origPerms,
                        originalExecutable = false,
                    )
                )
                manifestEntries.add(
                    BackupEntry(
                        relPath = relPath,
                        action = "CHMOD",
                        backupFile = null,
                        originalSha256 = expectedSha256,
                        originalPosixMode = PosixFilePermissions.toString(origPerms),
                        writtenSha256 = expectedSha256,
                    )
                )
            }
        } else if (!Files.isExecutable(path)) {
            if (!path.toFile().setExecutable(true, false)) {
                throw IOException("Cannot set launcher execute permission: $relPath")
            }
            journal.add(
                AppliedAction.ChangedPermissions(
                    file = path,
                    relPath = relPath,
                    expectedSha256 = expectedSha256,
                    originalPosixModes = null,
                    originalExecutable = false,
                )
            )
            manifestEntries.add(
                BackupEntry(
                    relPath = relPath,
                    action = "CHMOD",
                    backupFile = null,
                    originalSha256 = expectedSha256,
                    originalPosixMode = null,
                    writtenSha256 = expectedSha256,
                )
            )
        }
    }

    private fun ensureParentDirectories(base: Path, targetDir: Path, journal: MutableList<AppliedAction>) {
        if (targetDir == base) return
        var current = base
        for (part in base.relativize(targetDir)) {
            current = current.resolve(part)
            if (Files.notExists(current, NOFOLLOW_LINKS)) {
                Files.createDirectory(current)
                journal.add(AppliedAction.CreatedDir(current, rel(base, current)))
            } else if (Files.isSymbolicLink(current) || !Files.isDirectory(current, NOFOLLOW_LINKS)) {
                throw IOException("Blocked or linked parent directory: ${rel(base, current)}")
            }
        }
    }

    private fun rollback(
        base: Path,
        journal: List<AppliedAction>,
        primary: Throwable,
        backupDir: Path?,
        tmpRoot: Path?,
    ): MutableList<String> {
        val failures = mutableListOf<String>()
        for (action in journal.asReversed()) {
            try {
                val targetPath = when (action) {
                    is AppliedAction.ChangedPermissions -> action.file
                    is AppliedAction.DeletedFile -> action.file
                    is AppliedAction.ModifiedFile -> action.file
                    is AppliedAction.AddedFile -> action.file
                    is AppliedAction.CreatedDir -> action.dir
                }
                stepObserver?.invoke(StepKind.BEFORE_ROLLBACK, targetPath)
                when (action) {
                    is AppliedAction.ChangedPermissions -> rollbackPermissions(action, failures)
                    is AppliedAction.DeletedFile -> rollbackDelete(action, failures)
                    is AppliedAction.ModifiedFile -> rollbackModify(action, failures)
                    is AppliedAction.AddedFile -> rollbackAdd(action, failures)
                    is AppliedAction.CreatedDir -> rollbackDir(action, failures)
                }
            } catch (re: Exception) {
                primary.addSuppressed(re)
                failures.add("Failed to roll back ${action.relPath} (${sanitizeError(re, base, backupDir, tmpRoot)})")
            }
        }
        return failures
    }

    private fun rollbackPermissions(action: AppliedAction.ChangedPermissions, failures: MutableList<String>) {
        if (Files.isSymbolicLink(action.file) || !Files.isRegularFile(action.file, NOFOLLOW_LINKS)) {
            failures.add("Cannot restore permissions on ${action.relPath}: file missing or replaced externally")
            return
        }
        val liveSha = sha256(Files.readAllBytes(action.file))
        if (liveSha != action.expectedSha256) {
            failures.add("Concurrent external edit detected on ${action.relPath}; refused to alter permissions during rollback")
            return
        }
        if (action.originalPosixModes != null) {
            Files.setPosixFilePermissions(action.file, action.originalPosixModes)
        } else if (!action.file.toFile().setExecutable(action.originalExecutable, false)) {
            failures.add("Cannot restore executable flag on ${action.relPath}")
        }
    }

    private fun rollbackDelete(action: AppliedAction.DeletedFile, failures: MutableList<String>) {
        val originalBytes = Files.readAllBytes(action.backupFile)
        if (Files.notExists(action.file, NOFOLLOW_LINKS)) {
            Files.newOutputStream(action.file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use {
                it.write(originalBytes)
                it.flush()
            }
            restoreAttributes(action.file, action.originalPosixModes, action.originalDosReadOnly)
            return
        }
        if (!Files.isSymbolicLink(action.file) && Files.isRegularFile(action.file, NOFOLLOW_LINKS)) {
            val liveSha = sha256(Files.readAllBytes(action.file))
            if (liveSha == action.originalSha256) {
                restoreAttributes(action.file, action.originalPosixModes, action.originalDosReadOnly)
                return
            }
        }
        failures.add("Concurrent creation detected on ${action.relPath}; refused to clobber live file during rollback")
    }

    private fun rollbackModify(action: AppliedAction.ModifiedFile, failures: MutableList<String>) {
        if (Files.isSymbolicLink(action.file) || !Files.isRegularFile(action.file, NOFOLLOW_LINKS)) {
            failures.add("Cannot restore ${action.relPath}: file missing, linked, or replaced externally")
            return
        }
        val liveBytes = Files.readAllBytes(action.file)
        val liveSha = sha256(liveBytes)
        if (liveSha == action.originalSha256) {
            restoreAttributes(action.file, action.originalPosixModes, action.originalDosReadOnly)
            return
        }
        if (!action.partiallyWritten && liveSha != action.writtenSha256) {
            failures.add("Concurrent external edit detected on ${action.relPath}; refused to clobber live file during rollback")
            return
        }
        val originalBytes = Files.readAllBytes(action.backupFile)
        Files.newOutputStream(action.file, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use {
            it.write(originalBytes)
            it.flush()
        }
        restoreAttributes(action.file, action.originalPosixModes, action.originalDosReadOnly)
        val restoredSha = sha256(Files.readAllBytes(action.file))
        if (restoredSha != action.originalSha256) {
            failures.add("Restored bytes verification failed on ${action.relPath}")
        }
    }

    private fun rollbackAdd(action: AppliedAction.AddedFile, failures: MutableList<String>) {
        if (Files.notExists(action.file, NOFOLLOW_LINKS)) return
        if (Files.isSymbolicLink(action.file) || !Files.isRegularFile(action.file, NOFOLLOW_LINKS)) {
            failures.add("Added file ${action.relPath} was replaced externally; refused to delete during rollback")
            return
        }
        val liveSha = sha256(Files.readAllBytes(action.file))
        if (!action.partiallyWritten && liveSha != action.writtenSha256) {
            failures.add("Concurrent external edit detected on newly added ${action.relPath}; refused to delete during rollback")
            return
        }
        Files.delete(action.file)
    }

    private fun rollbackDir(action: AppliedAction.CreatedDir, failures: MutableList<String>) {
        if (Files.notExists(action.dir, NOFOLLOW_LINKS)) return
        if (Files.isSymbolicLink(action.dir) || !Files.isDirectory(action.dir, NOFOLLOW_LINKS)) {
            failures.add("Created directory ${action.relPath} was replaced externally; refused to remove during rollback")
            return
        }
        val empty = Files.list(action.dir).use { it.findAny().isEmpty }
        if (!empty) {
            failures.add("Created directory ${action.relPath} is no longer empty; preserved to avoid clobbering concurrent files")
            return
        }
        Files.delete(action.dir)
    }

    private fun writeRecoveryManifest(
        backupDir: Path,
        primaryError: String,
        rollbackFailures: List<String>,
        entries: List<BackupEntry>,
    ) {
        val json = Json { prettyPrint = true; encodeDefaults = true }
        val manifest = RecoveryManifest(
            primaryError = primaryError,
            rollbackFailures = rollbackFailures,
            entries = entries,
        )
        Files.writeString(backupDir.resolve("manifest.json"), json.encodeToString(RecoveryManifest.serializer(), manifest) + "\n", UTF_8)
    }

    companion object {
        internal fun withObserver(
            backupParentDir: Path? = null,
            observer: (StepKind, Path) -> Unit,
        ): FilePublishTransaction = FilePublishTransaction(backupParentDir, observer)

        fun sha256(bytes: ByteArray): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        fun preflight(plan: FilePublishPlan): String? = inspectPreflight(plan).second

        private fun inspectPreflight(plan: FilePublishPlan): Pair<PreflightSnapshot?, String?> {
            val base = plan.root.toAbsolutePath().normalize()
            if (Files.isSymbolicLink(base) || !Files.isDirectory(base, NOFOLLOW_LINKS)) {
                return null to "Linked or missing project root cannot be published."
            }
            val realBase = try {
                base.toRealPath()
            } catch (_: IOException) {
                return null to "Project root cannot be resolved."
            }
            if (realBase != base) return null to "Linked project root cannot be published."

            val writes = linkedMapOf<Path, ByteArray>()
            for ((raw, bytes) in plan.writes) {
                writes[raw.toAbsolutePath().normalize()] = bytes
            }
            val deletes = linkedSetOf<Path>()
            for (raw in plan.deletes) {
                deletes.add(raw.toAbsolutePath().normalize())
            }
            val executables = linkedSetOf<Path>()
            for (raw in plan.executables) {
                executables.add(raw.toAbsolutePath().normalize())
            }
            val expected = mutableMapOf<Path, FileBaseline>()
            for ((raw, state) in plan.expectedBaselines) {
                expected[raw.toAbsolutePath().normalize()] = state
            }
            val cleanupEmptyDirs = linkedSetOf<Path>()
            for (raw in plan.cleanupEmptyDirs) {
                val dir = raw.toAbsolutePath().normalize()
                if (!dir.startsWith(base) || dir == base) {
                    return null to "Planned cleanup directory escapes the project."
                }
                if (Files.isSymbolicLink(dir)) {
                    return null to "Cannot clean up linked directory: ${rel(base, dir)}"
                }
                cleanupEmptyDirs.add(dir)
            }

            val overlap = (writes.keys intersect deletes) + (deletes intersect executables)
            if (overlap.isNotEmpty()) {
                return null to "Conflicting write/delete/executable operations for ${overlap.first().fileName}."
            }

            val targets = writes.keys + deletes + executables
            val baselines = linkedMapOf<Path, FileBaseline>()

            for (path in targets) {
                if (!path.startsWith(base) || path == base) {
                    return null to "Planned destination escapes the project."
                }
                fun blocked(reason: String) = "Cannot publish ${rel(base, path)}: $reason"

                val parentDir = path.parent ?: return null to blocked("missing parent directory")
                if (parentDir == base) {
                    if (!Files.isWritable(base)) return null to blocked("parent is not writable")
                } else {
                    var cursor = base
                    for (part in base.relativize(parentDir)) {
                        val next = cursor.resolve(part)
                        if (next in targets) return null to blocked("blocked or linked parent")
                        if (Files.notExists(next, NOFOLLOW_LINKS)) {
                            if (Files.isDirectory(cursor, NOFOLLOW_LINKS) && !Files.isWritable(cursor)) {
                                return null to blocked("parent is not writable")
                            }
                        } else {
                            if (Files.isSymbolicLink(next) || !Files.isDirectory(next, NOFOLLOW_LINKS)) {
                                return null to blocked("blocked or linked parent")
                            }
                            if (!Files.isWritable(next)) {
                                return null to blocked("parent is not writable")
                            }
                        }
                        cursor = next
                    }
                }

                val existed = !Files.notExists(path, NOFOLLOW_LINKS)
                val priorBaseline = expected[path]
                if (path in writes) {
                    if (!existed) {
                        if (priorBaseline is FileBaseline.Present) {
                            return null to blocked("concurrent deletion detected")
                        }
                        baselines[path] = FileBaseline.Absent
                    } else {
                        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, NOFOLLOW_LINKS) ||
                            !Files.isReadable(path) || !Files.isWritable(path)
                        ) {
                            return null to blocked("destination is linked, obstructed or not writable")
                        }
                        val liveSha = try {
                            sha256(Files.readAllBytes(path))
                        } catch (_: IOException) {
                            return null to blocked("destination is not readable")
                        }
                        when (priorBaseline) {
                            FileBaseline.Absent -> return null to blocked("concurrent creation detected")
                            is FileBaseline.Present -> if (liveSha != priorBaseline.sha256) {
                                return null to blocked("concurrent modification detected")
                            }
                            null -> Unit
                        }
                        baselines[path] = FileBaseline.Present(liveSha)
                    }
                } else if (path in deletes) {
                    if (!existed) {
                        if (priorBaseline is FileBaseline.Present) {
                            return null to blocked("concurrent deletion detected")
                        }
                        baselines[path] = FileBaseline.Absent
                    } else {
                        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, NOFOLLOW_LINKS) ||
                            !Files.isReadable(path) || !Files.isWritable(parentDir)
                        ) {
                            return null to blocked("destination is linked, obstructed or not writable")
                        }
                        val liveSha = try {
                            sha256(Files.readAllBytes(path))
                        } catch (_: IOException) {
                            return null to blocked("destination is not readable")
                        }
                        if (priorBaseline is FileBaseline.Present && liveSha != priorBaseline.sha256) {
                            return null to blocked("concurrent modification detected")
                        }
                        baselines[path] = FileBaseline.Present(liveSha)
                    }
                } else if (path in executables) {
                    if (!existed) {
                        return null to blocked("missing executable")
                    }
                    if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, NOFOLLOW_LINKS) ||
                        !Files.isReadable(path)
                    ) {
                        return null to blocked("destination is linked, obstructed or not writable")
                    }
                    val liveSha = try {
                        sha256(Files.readAllBytes(path))
                    } catch (_: IOException) {
                        return null to blocked("destination is not readable")
                    }
                    if (priorBaseline is FileBaseline.Present && liveSha != priorBaseline.sha256) {
                        return null to blocked("concurrent modification detected")
                    }
                    baselines[path] = FileBaseline.Present(liveSha)
                }
            }

            return PreflightSnapshot(base, writes, deletes, executables, baselines, cleanupEmptyDirs) to null
        }

        private fun pruneEmptyDirectories(base: Path, dir: Path) {
            if (!dir.startsWith(base) || dir == base) return
            if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, NOFOLLOW_LINKS)) return
            runCatching {
                Files.walk(dir).use { stream ->
                    stream.sorted(Comparator.reverseOrder()).forEach { p ->
                        if (p.startsWith(base) && p != base && !Files.isSymbolicLink(p) &&
                            Files.isDirectory(p, NOFOLLOW_LINKS) &&
                            Files.list(p).use { it.findAny().isEmpty }
                        ) {
                            Files.deleteIfExists(p)
                        }
                    }
                }
            }
        }

        private fun rel(base: Path, path: Path): String =
            base.relativize(path).toString().replace('\\', '/')

        private fun readPosixPermissions(path: Path): Set<PosixFilePermission>? =
            Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
                ?.readAttributes()?.permissions()?.toSet()

        private fun readDosReadOnly(path: Path): Boolean? =
            Files.getFileAttributeView(path, DosFileAttributeView::class.java, NOFOLLOW_LINKS)
                ?.readAttributes()?.isReadOnly

        private fun restoreAttributes(
            path: Path,
            posixModes: Set<PosixFilePermission>?,
            dosReadOnly: Boolean?,
        ) {
            if (posixModes != null) {
                Files.setPosixFilePermissions(path, posixModes)
            } else if (dosReadOnly != null) {
                Files.getFileAttributeView(path, DosFileAttributeView::class.java, NOFOLLOW_LINKS)
                    ?.setReadOnly(dosReadOnly)
            }
        }

        private fun deleteDirectoryTree(root: Path) {
            if (Files.notExists(root, NOFOLLOW_LINKS)) return
            Files.walk(root).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }

        private fun sanitizeError(e: Throwable, base: Path, backupDir: Path?, tmpRoot: Path?): String {
            val kind = e.javaClass.simpleName
            if (e is FileSystemException) {
                val primary = e.file?.let { sanitizePathString(it, base, backupDir, tmpRoot) }
                val other = e.otherFile?.let { sanitizePathString(it, base, backupDir, tmpRoot) }
                val reason = e.reason?.let { sanitizeFreeText(it, base, backupDir, tmpRoot) }
                val detail = listOfNotNull(
                    primary,
                    other?.let { "-> $it" },
                    reason?.let { "($it)" },
                ).joinToString(" ")
                return if (detail.isBlank()) kind else "$kind: $detail"
            }
            val msg = e.message?.let { sanitizeFreeText(it, base, backupDir, tmpRoot) }
            return if (msg.isNullOrBlank()) kind else "$kind: $msg"
        }

        private fun sanitizePathString(raw: String, base: Path, backupDir: Path?, tmpRoot: Path?): String {
            val p = runCatching { Path.of(raw).normalize() }.getOrNull() ?: return sanitizeFreeText(raw, base, backupDir, tmpRoot)
            if (p.isAbsolute) {
                if (p.startsWith(base)) return rel(base, p).ifEmpty { "." }
                if (backupDir != null && p.startsWith(backupDir)) {
                    val sub = backupDir.relativize(p).toString().replace('\\', '/')
                    return if (sub.isEmpty()) "<tmpdir>/${backupDir.fileName}" else "<tmpdir>/${backupDir.fileName}/$sub"
                }
                if (tmpRoot != null && p.startsWith(tmpRoot)) {
                    return "<tmpdir>/" + tmpRoot.relativize(p).toString().replace('\\', '/')
                }
                return "<external>/${p.fileName ?: "path"}"
            }
            return raw.replace('\\', '/')
        }

        private fun sanitizeFreeText(raw: String, base: Path, backupDir: Path?, tmpRoot: Path?): String {
            var out = raw
            if (backupDir != null) {
                out = out.replace(backupDir.toString(), "<tmpdir>/${backupDir.fileName}")
            }
            if (tmpRoot != null) {
                out = out.replace(tmpRoot.toString(), "<tmpdir>")
            }
            val baseStr = base.toString()
            out = out.replace(baseStr + java.io.File.separator, "")
            out = out.replace(baseStr, ".")
            return out.replace('\\', '/')
        }
    }
}
