package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile

/** Distinct pinned roles; a server export is never evidence of client resource behavior. */
internal class StockClientArchives(
    private val abi: String?,
    private val legacy: String?,
    private val target: String?,
) {
    fun verify(stock: Set<StockBlockModel> = emptySet()): Pair<Path, Path> {
        // The server and the earlier historical source export are not evidence of the client
        // reader used here. The old and target vanilla resource indexes are separate roles.
        checked(abi, ABI_SHA, "named Forge 14.23.5.2859 client ABI")
        val old = checked(legacy, OLD_SHA, "official 1.12.2 client (${Forge1122ProjectVariantsPass.OLD_CLIENT})")
        val next = checked(target, NEW_SHA, "official 1.16.5 client (${Forge1122ProjectVariantsPass.NEW_CLIENT})")
        if (stock.isEmpty()) return old to next
        for (client in listOf(old, next)) {
            JarFile(client.toFile()).use { jar ->
                for (model in stock) {
                    require(jar.getJarEntry(model.entry)?.size?.let { it > 0 } == true &&
                        model.alternatives.none { jar.getJarEntry(it) != null }) {
                        "Missing or ambiguous stock model in a client pack: " + model.id
                    }
                }
            }
        }
        return old to next
    }

    fun checked(setting: String?, expected: String, role: String): Path =
        StockResourceFiles.checked(setting, expected, role)

    companion object {
        private const val ABI_SHA = "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val OLD_SHA = "8ada07da5ee77dad3527bd7278fbd05ee1fc8a597813b216a871a2d7d64cc64f"
        private const val NEW_SHA = "00b5ebbc33e95ea88c1ab80601599c9827e9aa861d93ccc2cfcbbfd996e86263"
    }
}

/** Per-file replacement with a shared undo scope for project resource roles. */
internal object StockResourceFiles {
    const val FILE_LIMIT = 1024 * 1024

    fun checked(setting: String?, expected: String, role: String): Path {
        val path = Path.of(requireNotNull(setting) { "Expected $role" })
        require(path.isAbsolute && Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
            "Expected a canonical $role"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, NOFOLLOW_LINKS).use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        require(HexFormat.of().formatHex(digest.digest()) == expected) { "Unverified $role" }
        return path
    }

    fun install(role: String, inputs: Map<Path, ByteArray>, outputs: Map<Path, ByteArray>, finish: () -> Unit) {
        val written = mutableListOf<Path>()
        try {
            for ((file, bytes) in outputs) {
                replace(file, inputs.getValue(file), bytes)
                written.add(file)
            }
            finish()
        } catch (failure: Exception) {
            val beforeRollback = failure.suppressed.size
            for (path in written.asReversed()) {
                try {
                    // Never clobber a subsequent edit made by another owner.
                    replace(path, outputs.getValue(path), inputs.getValue(path))
                } catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                }
            }
            if (failure.suppressed.size != beforeRollback) {
                throw IllegalStateException("$role rollback incomplete; inspect the migrated tree", failure)
            }
            throw failure
        }
    }

    private fun replace(file: Path, expected: ByteArray, update: ByteArray) {
        expect(file, expected)
        val tmp = Files.createTempFile(file.parent, ".resource-", ".tmp")
        var moved = false
        try {
            Files.write(tmp, update)
            expect(tmp, update)
            Files.getFileAttributeView(file, java.nio.file.attribute.PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
                ?.let { view -> Files.setPosixFilePermissions(tmp, view.readAttributes().permissions()) }
            expect(file, expected)
            Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING)
            moved = true
        } finally {
            if (!moved) Files.deleteIfExists(tmp)
        }
    }

    fun read(file: Path): ByteArray {
        require(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file) {
            "Missing or noncanonical resource: $file"
        }
        val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(FILE_LIMIT + 1) }
        require(bytes.size in 1..FILE_LIMIT) { "Empty or oversized resource: $file" }
        return bytes
    }

    fun expect(file: Path, expected: ByteArray) {
        require(read(file).contentEquals(expected)) { "Resource changed: $file" }
    }

    fun list(dir: Path, limit: Int): List<Path> {
        require(Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.toRealPath() == dir) {
            "Noncanonical asset directory: $dir"
        }
        return Files.list(dir).use { stream -> stream.limit(limit + 1L).sorted().toList() }
            .also { require(it.size <= limit) { "Too many resources in $dir" } }
    }
}
