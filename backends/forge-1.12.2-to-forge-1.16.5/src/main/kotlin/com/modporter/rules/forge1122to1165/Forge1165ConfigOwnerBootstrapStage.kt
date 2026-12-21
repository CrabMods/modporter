package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.HexFormat

/** Stages one verified reusable source unit; never edits or claims migration of the source project. */
internal class Forge1165ConfigOwnerBootstrapStage(private val targetAbi: Path, private val output: Path) : ProjectScopedPass {
    override val name = "Forge config owner bootstrap source staging"
    override val order = 0
    override val migratesBuildRoot = true
    override fun analyze(projectDir: Path) = stage(projectDir, false)
    override fun apply(projectDir: Path) = stage(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun stage(projectDir: Path, produce: Boolean): PassResult = try {
        val source = projectDir.toRealPath()
        val out = output
        require(out.isAbsolute && out.normalize()==out && out.parent.toRealPath()==out.parent &&
            !out.startsWith(source) && !Files.exists(out,NOFOLLOW_LINKS)) {
            "Owner bootstrap destination must be a new external directory with a canonical existing parent"
        }
        val generated = Forge1165ConfigOwnerBootstrapSource.generate(targetAbi)
        val unit = out.resolve(generated.relativePath)
        val receipt = out.resolve("OWNER-BOOTSTRAP.tsv")
        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(generated.body.toByteArray(Charsets.UTF_8)))
        if (produce) {
            val writes=ConfigBootstrapOwnedWrites()
            try {
                // Acquire the planned root atomically; never replace a pre-existing destination.
                writes.createDirectory(out)
                var parent=out
                for (component in out.relativize(unit.parent)) {
                    parent=parent.resolve(component)
                    writes.createDirectory(parent)
                }
                writes.createText(unit,generated.body)
                writes.createText(receipt,"CONFIG_OWNER_BOOTSTRAP_SOURCE_V1\n" +
                    "target_forge_runtime_abi_sha256\t${generated.targetAbiSha256}\n" +
                    "source_sha256\t$digest\nsource_path\t${generated.relativePath}\n" +
                    "owner_runtime_binding\tHELD\n")
            } catch (failure: Exception) {
                writes.rollback(failure)
                throw failure
            }
        }
        PassResult(name,listOf(Change(unit,1,"Verified Forge startup guard (unbound source fragment)",
            "", "SHA-256 $digest", Confidence.HIGH,"forge1122-1165.config-owner-bootstrap-fragment")),
            notes=listOf(
                ReportNote("Config owner bootstrap", "${if (produce) "Staged" else "Planned"} one verified Java owner guard " +
                    "using the published target Forge runtime ABI ${generated.targetAbiSha256}. No existing project was copied or rewritten."),
                ReportNote("Config owner bootstrap", "owner_runtime_binding=HELD. This successful source stage does not " +
                    "authorize the original config, GUI, external callbacks or whole-project migration.")))
    } catch (failure: Exception) {
        PassResult(name, emptyList(), errors=listOf(failure.message ?: failure.javaClass.simpleName))
    }
}


/** Record only successful creations. On Windows NTFS where fileKey() is null, verify canonical path, creation time, and content digest. */
internal class ConfigBootstrapOwnedWrites {
    private data class WindowsOwnedIdentity(
        val realPath: Path,
        val directory: Boolean,
        val creationTime: FileTime,
        val size: Long,
        val sha256: String?,
    )
    private data class Entry(val path: Path, val directory: Boolean, val identity: Any)
    private val created=mutableListOf<Entry>()

    fun createDirectory(path: Path) {
        checkParent(path)
        Files.createDirectory(path)
        remember(path,true,null)
    }

    fun createText(path: Path, body: String) {
        checkParent(path)
        val bytes = body.toByteArray(Charsets.UTF_8)
        Files.newOutputStream(path,CREATE_NEW,WRITE,NOFOLLOW_LINKS).use { output ->
            output.write(bytes)
        }
        remember(path,false,bytes)
    }

    private fun checkParent(path: Path) {
        require(path.parent.toRealPath()==path.parent && created.filter { it.directory && path.startsWith(it.path) }.all(::same)) {
            "Owned stage path changed while creating an artifact"
        }
    }

    private fun remember(path: Path,directory: Boolean,writtenBytes: ByteArray?) {
        val attr=Files.readAttributes(path,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        require(!attr.isSymbolicLink && !attr.isOther && (if (directory) attr.isDirectory else attr.isRegularFile)) {
            "Owner stage path changed during creation"
        }
        val identity = attr.fileKey() ?: WindowsOwnedIdentity(
            realPath = path.toRealPath(NOFOLLOW_LINKS),
            directory = directory,
            creationTime = attr.creationTime(),
            size = if (directory) 0L else writtenBytes!!.size.toLong(),
            sha256 = writtenBytes?.let { HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(it)) },
        )
        created += Entry(path,directory,identity)
    }

    private fun same(entry: Entry): Boolean =
        try {
            val attr=Files.readAttributes(entry.path,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
            if (attr.isSymbolicLink || attr.isOther || (if (entry.directory) !attr.isDirectory else !attr.isRegularFile)) {
                false
            } else {
                when (val expected = entry.identity) {
                    is WindowsOwnedIdentity -> entry.path.toRealPath(NOFOLLOW_LINKS) == expected.realPath &&
                        attr.creationTime() == expected.creationTime &&
                        (entry.directory || (attr.size() == expected.size &&
                            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(entry.path))) == expected.sha256))
                    else -> attr.fileKey() == expected
                }
            }
        } catch (_: NoSuchFileException) { false }

    fun rollback(failure: Exception) = rollback(failure) {}

    fun rollback(failure: Exception, verifyFile: (Path) -> Unit) {
        for (entry in created.asReversed()) {
            try {
                // Do not traverse a changed directory, or remove a replaced file or nonempty directory.
                val intact=created.filter { it.directory && it.path!=entry.path && entry.path.startsWith(it.path) }.all(::same)
                if (intact && entry.path.parent.toRealPath()==entry.path.parent && same(entry)) {
                    if (!entry.directory) verifyFile(entry.path)
                    if (same(entry)) Files.deleteIfExists(entry.path)
                }
            } catch (_: DirectoryNotEmptyException) {
                // Another writer's artifact is not ours to remove.
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
        }
    }
}
