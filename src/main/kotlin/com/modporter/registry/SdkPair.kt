package com.modporter.registry

import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePacks
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.HexFormat
import java.util.jar.JarFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Per-invocation SDK bindings. An explicit lock never reads the workstation classpath. */
class SdkPair private constructor(
    val source: Path,
    val target: Path,
    sourceClasspath: List<Path>,
    targetClasspath: List<Path>,
    private val verified: Map<Path, VerifiedArtifact>,
    val lockSha256: String,
    val sourceMappings: SourceMappings?
) {
    val sourceClasspath: List<Path> = Collections.unmodifiableList(sourceClasspath)
    val targetClasspath: List<Path> = Collections.unmodifiableList(targetClasspath)

    /** The text is an immutable snapshot of the exact bytes checked against the recipe pin. */
    data class SourceMappings(val intermediary: Path, val yarn: Path, val mojang: String)

    // Windows JDK 21 returns null from fileKey(). Timestamps and size then detect metadata
    // changes only. Identical bytes and preserved timestamps do not prove physical identity.
    // SHA-256 remains mandatory, and concurrent aliases are compared with Files.isSameFile.
    private data class Identity(val key: Any?, val created: FileTime, val modified: FileTime, val size: Long)
    private data class VerifiedArtifact(val sha256: String, val identity: Identity, val originalDirectory: Path)

    /** Original location for diagnostics only. Providers consume the immutable sourceMappings. */
    fun originalDirectory(artifact: Path): Path = verified.getValue(artifact).originalDirectory

    /** Recheck all distinct SDK and classpath files against the original lock, never a reread lock. */
    fun verifyUnchanged() {
        rejectPhysicalAliases(verified)
        for ((path, expected) in verified) verifyUnchanged(path, expected, null)
    }

    /**
     * Providers may reopen JARs many times. Give them private copies of exactly the bytes hashed
     * here, so replacing an original after this check cannot change what attribution consumes.
     * The paths are valid only for the duration of [run], including pass cleanup.
     */
    fun <T> withVerifiedSnapshot(run: (SdkPair) -> T): T {
        val temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath()
        val scratch = Files.createTempDirectory(temp, "modporter-sdk-")
        return withSnapshotDirectory(scratch) {
            rejectPhysicalAliases(verified)
            val copies = mutableMapOf<Path, Path>()
            val artifacts = mutableMapOf<Path, VerifiedArtifact>()
            for ((path, expected) in verified) {
                // Separate directories preserve filenames even for duplicate basenames in a lock.
                val copy = Files.createDirectory(scratch.resolve(copies.size.toString())).resolve(path.fileName)
                verifyUnchanged(path, expected, copy)
                copies[path] = copy
                artifacts[copy] = expected.copy(identity = identity(copy))
            }
            val mappings = sourceMappings?.let {
                it.copy(intermediary = copies.getValue(it.intermediary), yarn = copies.getValue(it.yarn))
            }
            run(SdkPair(copies.getValue(source), copies.getValue(target),
                sourceClasspath.map(copies::getValue), targetClasspath.map(copies::getValue),
                artifacts, lockSha256, mappings))
        }
    }

    private fun verifyUnchanged(path: Path, expected: VerifiedArtifact, copy: Path?) {
        try {
            require(identity(path) == expected.identity) { "SDK artifact identity changed: $path" }
            require(digest(path, copy) == expected.sha256) { "SDK SHA-256 mismatch for $path" }
            require(identity(path) == expected.identity) { "SDK artifact changed during verification: $path" }
        } catch (e: IOException) {
            throw IllegalArgumentException("Cannot reverify SDK artifact: $path", e)
        }
    }

    @Serializable private data class Artifact(val path: String, val sha256: String)
    @Serializable private data class Lock(
        val schema: String, val route: String, val source: Artifact, val target: Artifact,
        val sourceClasspath: List<Artifact>, val targetClasspath: List<Artifact>
    )

    companion object {
        internal fun <T> withSnapshotDirectory(
            scratch: Path,
            delete: (Path) -> Unit = { Files.deleteIfExists(it) },
            run: () -> T
        ): T {
            var primary: Throwable? = null
            try {
                return run()
            } catch (failure: Throwable) {
                primary = failure
                throw failure
            } finally {
                var cleanup: Throwable? = null
                fun record(failure: Throwable) {
                    val previous = primary ?: cleanup
                    if (previous == null) cleanup = failure
                    else if (previous !== failure) previous.addSuppressed(failure)
                }
                try {
                    Files.walk(scratch).use { paths ->
                        paths.sorted(Comparator.reverseOrder()).forEach {
                            try {
                                delete(it)
                            } catch (failure: Throwable) {
                                record(failure)
                            }
                        }
                    }
                } catch (failure: Throwable) {
                    record(failure)
                }
                cleanup?.let { throw it }
            }
        }

        // Equal content alone is legal. Compare same-digest paths before copying breaks
        // hard links, including on file systems that do not expose a file key.
        private fun rejectPhysicalAliases(artifacts: Map<Path, VerifiedArtifact>) {
            val byDigest = mutableMapOf<String, MutableList<Path>>()
            for ((path, artifact) in artifacts) {
                val peers = byDigest.getOrPut(artifact.sha256) { mutableListOf() }
                for (peer in peers) {
                    val same = try {
                        Files.isSameFile(path, peer)
                    } catch (e: IOException) {
                        throw IllegalArgumentException("Cannot compare SDK artifacts: $path and $peer", e)
                    }
                    require(!same) { "SDK physical alias refused: $path and $peer" }
                }
                peers.add(path)
            }
        }

        private fun sha256(bytes: ByteArray): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        private fun identity(path: Path): Identity {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(attrs.isRegularFile && path.toRealPath() == path) { "Expected a canonical SDK file: $path" }
            return Identity(attrs.fileKey(), attrs.creationTime(), attrs.lastModifiedTime(), attrs.size())
        }

        private fun digest(path: Path, copy: Path?): String {
            val hash = MessageDigest.getInstance("SHA-256")
            DigestInputStream(Files.newInputStream(path, NOFOLLOW_LINKS), hash).use { input ->
                val output = if (copy == null) OutputStream.nullOutputStream() else Files.newOutputStream(copy, CREATE_NEW)
                output.use { input.transferTo(it) }
            }
            return HexFormat.of().formatHex(hash.digest())
        }

        private const val MOJANG_1211 = "mojang-client-mappings-1.21.1.txt"
        private const val MOJANG_1211_SHA256 = "140c47931cccc8fc9e4c22d7603e2d714d1a953a146f51ea7397d95c955536ec"

        private fun mappings(source: Path, libraries: List<Path>, pin: String): SourceMappings? {
            val jars = libraries + listOf(source)
            fun mappingJar(prefix: String, exact: String): Path? {
                val candidates = jars.filter { it.fileName.toString().startsWith(prefix) }
                if (candidates.isEmpty()) return null
                val jar = candidates.singleOrNull()
                require(jar != null && jar.fileName.toString() == exact) { "Expected exactly one locked $exact" }
                return jar
            }
            val inter = mappingJar("intermediary-1.21.1", "intermediary-1.21.1-v2.jar")
            val yarn = mappingJar("yarn-1.21.1", "yarn-1.21.1+build.3-v2.jar")
            // An SDK with no Tiny inputs has no mapping join. Never accept a partial join.
            if (inter == null && yarn == null) return null
            require(inter != null && yarn != null) { "Incomplete locked Fabric mapping JAR pair" }
            val candidates = jars.map { it.parent }.distinct().map { it.resolve(MOJANG_1211) }
                .filterNot { Files.notExists(it, NOFOLLOW_LINKS) }
            val path = requireNotNull(candidates.singleOrNull()) { "Expected exactly one $MOJANG_1211" }
            val before = identity(path)
            require(path.toRealPath().fileName.toString() == MOJANG_1211) { "Incorrect mapping filename: $path" }
            // NTFS link counts await shared PhysicalFileIdentity integration. On every platform
            // the pinned SHA-256 covers the exact bytes decoded into the immutable mapping string.
            if ("unix" in path.fileSystem.supportedFileAttributeViews()) {
                require(Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) == 1) { "Linked SDK mapping: $path" }
            }
            val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
            require(identity(path) == before && sha256(bytes) == pin) { "SDK mapping SHA-256 or identity mismatch: $path" }
            return SourceMappings(inter, yarn, bytes.decodeToString(throwOnInvalidSequence = true))
        }

        fun resolve(file: Path?, context: MigrationContext): SdkPair? =
            resolveWithMappingPin(file, context, MOJANG_1211_SHA256)

        /** Embedded callers supply their trusted recipe digest independently of the lock and SDK files. */
        fun resolveWithMappingPin(file: Path?, context: MigrationContext, mappingSha256: String): SdkPair? {
            val route = context.route.id
            if (!RulePacks.requiresSdkPair(context)) {
                require(file == null) { "Route $route does not consume --sdk-lock" }
                return null
            }
            requireNotNull(file) {
                "Route $route requires --sdk-lock. See README.md for the route's SDK preparation guide."
            }
            try {
                val lockBytes = Files.readAllBytes(file)
                val lock = Json.decodeFromString<Lock>(lockBytes.decodeToString(throwOnInvalidSequence = true))
                require(lock.schema == "modporter.sdk-pair.v1" && lock.route == route) {
                    "SDK lock schema or route mismatch"
                }
                val base = file.toRealPath().parent
                val verified = mutableMapOf<Path, VerifiedArtifact>()
                fun verify(entry: Artifact): Path {
                    val name = entry.path
                    val relative = Path.of(name)
                    require(relative.root == null && name.endsWith(".jar") &&
                        relative.none { it.toString() == ".." } && entry.sha256.matches(Regex("[a-f0-9]{64}"))) {
                        "Expected a relative JAR path and lower-case SHA-256: $name"
                    }
                    val jar = base.resolve(relative).normalize()
                    require(jar.startsWith(base)) { "SDK artifact outside the lock directory" }
                    val actual = verified.getOrPut(jar) {
                        val before = identity(jar)
                        val sha256 = digest(jar, null)
                        require(sha256 == entry.sha256) { "SDK SHA-256 mismatch for $name" }
                        JarFile(jar.toFile()).use { require(it.size() > 0) { "Empty SDK archive: $name" } }
                        require(identity(jar) == before) { "SDK artifact changed during resolution: $name" }
                        VerifiedArtifact(sha256, before, jar.parent)
                    }
                    require(actual.sha256 == entry.sha256) { "SDK SHA-256 mismatch for $name" }
                    return jar
                }
                require(lock.source.sha256 != lock.target.sha256) { "Source and target SDKs must be distinct" }
                val source = verify(lock.source)
                val target = verify(lock.target)
                val old = lock.sourceClasspath.map(::verify)
                val new = lock.targetClasspath.map(::verify)
                require(listOf(old, new).all { it.distinct().size == it.size && source !in it && target !in it }) {
                    "SDK classpath contains duplicate libraries or an SDK"
                }
                rejectPhysicalAliases(verified)
                val sourceMappings = if (context.source.platform == "fabric@1.21.1") {
                    mappings(source, old, mappingSha256)
                } else null
                return SdkPair(source, target, old, new, verified, sha256(lockBytes), sourceMappings)
            } catch (e: java.io.IOException) {
                throw IllegalArgumentException("Cannot verify SDK lock: " + e.message, e)
            }
        }
    }
}
