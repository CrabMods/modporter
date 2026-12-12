package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile

/**
 * Forge AT outputs contain creation times. Authenticate the entire named member set,
 * then freeze the exact local bytes across attribution and installation.
 */
internal class StockDirectionAccess private constructor(val path: Path, private val bytes: String) {
    fun verify() {
        StockResourceFiles.checked(path.toString(), bytes, "direction AT projection during migration")
    }

    companion object {
        const val CLIENT = "MODPORTER_FORGE1165_DIRECTION_AT_CLIENT"
        const val SERVER = "MODPORTER_FORGE1165_DIRECTION_AT_SERVER"
        private const val CLIENT_MEMBERS = "c8434301cb39fa56e19ba5ee9ed8b644cfdc3dbb680359fcf319353edbd8ab97"
        private const val SERVER_MEMBERS = "a581ed007f6b44e25d535d2317627e7a79cbc3385afd4bcfa2756c863ad056bc"

        fun capture(client: String?, server: String?) = listOf(
            inspect(client, CLIENT, CLIENT_MEMBERS, 15090), inspect(server, SERVER, SERVER_MEMBERS, 25833),
        )

        private fun inspect(setting: String?, role: String, expected: String, count: Int): StockDirectionAccess {
            val file = Path.of(requireNotNull(setting) { "Missing $role" })
            require(file.isAbsolute && file.toRealPath() == file && Files.isRegularFile(file, NOFOLLOW_LINKS) &&
                Files.size(file) in 1L..(128L * 1024 * 1024)) { "Noncanonical $role" }
            val sha = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65536)
            Files.newInputStream(file, NOFOLLOW_LINKS).use { stream ->
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    sha.update(buffer, 0, n)
                }
            }
            val checked = StockDirectionAccess(file, HexFormat.of().formatHex(sha.digest()))
            val entrySha = MessageDigest.getInstance("SHA-256")
            JarFile(file.toFile(), false).use { archive ->
                require(archive.size() == count) { "Different member count for $role" }
                val entries = archive.entries().asSequence().sortedBy { it.name }.toList()
                var prior: String? = null
                var budget = 112L * 1024 * 1024
                for (entry in entries) {
                    require(entry.name != prior && entry.name.length in 1..512 && '\u0000' !in entry.name &&
                        entry.size in 0..1_048_576L) { "Unbounded or ambiguous $role entry" }
                    prior = entry.name
                    budget -= entry.size
                    require(budget >= 0)
                    var remaining = entry.size
                    archive.getInputStream(entry).use { stream ->
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            remaining -= n
                            require(remaining >= 0)
                            entrySha.update(buffer, 0, n)
                        }
                    }
                    require(remaining == 0L)
                    sha.update(entry.name.encodeToByteArray())
                    sha.update(0.toByte())
                    sha.update(entrySha.digest())
                }
            }
            require(HexFormat.of().formatHex(sha.digest()) == expected) { "Unverified complete $role member set" }
            checked.verify()
            return checked
        }
    }
}

/** A new declaration is never merged into an unverified or already customized AT. */
internal class StockDirectionDirective(root: Path, val profile: Profile) {
    constructor(root: Path) : this(root, Profile.DIRECTIONS)

    enum class Profile(val declaration: String) {
        DIRECTIONS(TEXT), STRINGS(STRING_TEXT), BOTH(TEXT + STRING_TEXT)
    }

    private val resources = root.toRealPath().resolve("src/main/resources")
    private val folder = resources.resolve("META-INF")
    val file: Path = folder.resolve("accesstransformer.cfg")
    private val existed = Files.exists(folder, NOFOLLOW_LINKS)
    val present = Files.exists(file, NOFOLLOW_LINKS)

    init { verify(false) }

    fun verify(installed: Boolean) {
        require(Files.isDirectory(resources, NOFOLLOW_LINKS) && resources.toRealPath() == resources)
        Files.list(resources).use { paths ->
            require(paths.noneMatch {
                val name = it.fileName.toString()
                name.equals("META-INF", true) && it != folder || name.endsWith("_at.cfg", true)
            }) { "A differently named access transformer must be reviewed" }
        }
        if (!installed && !existed) {
            require(Files.notExists(folder, NOFOLLOW_LINKS)) { "META-INF changed before installation" }
            return
        }
        require(Files.isDirectory(folder, NOFOLLOW_LINKS) && folder.toRealPath() == folder)
        Files.list(folder).use { paths ->
            require(paths.noneMatch {
                val name = it.fileName.toString()
                name.equals("accesstransformer.cfg", true) && it != file || name.endsWith("_at.cfg", true)
            }) { "A conflicting transform declaration needs an explicit merge" }
        }
        if (installed || present) StockResourceFiles.expect(file, profile.declaration.encodeToByteArray())
        else require(Files.notExists(file, NOFOLLOW_LINKS)) { "A new access transformer appeared during planning" }
    }

    fun install(finish: () -> Unit) {
        verify(false)
        require(!present)
        val owned = ConfigBootstrapOwnedWrites()
        var complete = false
        try {
            if (!existed) owned.createDirectory(folder)
            owned.createText(file, profile.declaration)
            complete = true
            verify(true)
            finish()
        } catch (e: Exception) {
            val prior = e.suppressed.size
            owned.rollback(e) { if (complete) StockResourceFiles.expect(it, profile.declaration.encodeToByteArray()) }
            if (prior != e.suppressed.size) {
                throw IllegalStateException("Native access rollback incomplete; inspect the migrated tree", e)
            }
            throw e
        }
    }

    companion object {
        const val TEXT = "public net.minecraft.util.Direction field_82609_l\n"
        const val RULE = "forge1122-1165.shared-direction-access"
        private const val STRING_TEXT = "public net.minecraft.nbt.StringNBT <init>(Ljava/lang/String;)V\n"
        const val STRING_RULE = "forge1122-1165.shared-string-access"
    }
}
