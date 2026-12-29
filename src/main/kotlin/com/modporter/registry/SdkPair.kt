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
    private val verified: Map<Path, VerifiedArtifact>
) {
    val sourceClasspath: List<Path> = Collections.unmodifiableList(sourceClasspath)
    val targetClasspath: List<Path> = Collections.unmodifiableList(targetClasspath)

    private data class Identity(val key: Any?, val created: FileTime, val modified: FileTime, val size: Long)
    private data class VerifiedArtifact(val sha256: String, val identity: Identity, val originalDirectory: Path)

    /** Directory for adjacent non-JAR inputs, e.g. mapping text, even during a scoped snapshot. */
    fun originalDirectory(artifact: Path): Path = verified.getValue(artifact).originalDirectory

    /** Recheck all distinct SDK and classpath files against the original lock, never a reread lock. */
    fun verifyUnchanged() {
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
        try {
            val copies = mutableMapOf<Path, Path>()
            val artifacts = mutableMapOf<Path, VerifiedArtifact>()
            for ((path, expected) in verified) {
                // Separate directories preserve filenames even for duplicate basenames in a lock.
                val copy = Files.createDirectory(scratch.resolve(copies.size.toString())).resolve(path.fileName)
                verifyUnchanged(path, expected, copy)
                copies[path] = copy
                artifacts[copy] = expected.copy(identity = identity(copy))
            }
            return run(SdkPair(copies.getValue(source), copies.getValue(target),
                sourceClasspath.map(copies::getValue), targetClasspath.map(copies::getValue), artifacts))
        } finally {
            Files.walk(scratch).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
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

        fun resolve(file: Path?, context: MigrationContext): SdkPair? {
            val route = context.route.id
            if (context.route.rulePacks.none { RulePacks.descriptor(it).requiresSdkPair }) {
                require(file == null) { "Route $route does not consume --sdk-lock" }
                return null
            }
            requireNotNull(file) {
                "Route $route requires --sdk-lock. See README.md for the route's SDK preparation guide."
            }
            try {
                val lock = Json.decodeFromString<Lock>(Files.readString(file))
                require(lock.schema == "modporter.sdk-pair.v1" && lock.route == route) {
                    "SDK lock schema or route mismatch"
                }
                val base = file.toRealPath().parent
                val verified = mutableMapOf<Path, VerifiedArtifact>()
                fun verify(entry: Artifact): Path {
                    val name = entry.path
                    val relative = Path.of(name)
                    require(!relative.isAbsolute && name.endsWith(".jar") &&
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
                return SdkPair(source, target, old, new, verified)
            } catch (e: java.io.IOException) {
                throw IllegalArgumentException("Cannot verify SDK lock: " + e.message, e)
            }
        }
    }
}
