package com.modporter.registry

import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Per-invocation SDK bindings. An explicit lock never reads the workstation classpath. */
class SdkPair private constructor(
    val source: Path,
    val target: Path,
    val sourceClasspath: List<Path>,
    val targetClasspath: List<Path>
) {
    @Serializable private data class Artifact(val path: String, val sha256: String)
    @Serializable private data class Lock(
        val schema: String, val route: String, val source: Artifact, val target: Artifact,
        val sourceClasspath: List<Artifact>, val targetClasspath: List<Artifact>
    )

    companion object {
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
                val lockPath = file.toAbsolutePath().normalize()
                require(file.none { it.toString() == ".." } && Files.isRegularFile(lockPath, NOFOLLOW_LINKS) &&
                    lockPath.toRealPath() == lockPath) { "Unsafe SDK lock path" }
                val lock = Files.newInputStream(lockPath, NOFOLLOW_LINKS).use {
                    Json.decodeFromString<Lock>(it.readBytes().decodeToString(throwOnInvalidSequence = true))
                }
                require(lock.schema == "modporter.sdk-pair.v1" && lock.route == route) {
                    "SDK lock schema or route mismatch"
                }
                val base = lockPath.parent
                val verified = mutableMapOf<Path, String>()
                fun verify(entry: Artifact): Path {
                    val name = entry.path
                    val relative = Path.of(name)
                    require(!relative.isAbsolute && name.endsWith(".jar") &&
                        relative.none { it.toString() == ".." || it.toString() == "." } && entry.sha256.matches(Regex("[a-f0-9]{64}"))) {
                        "Expected a relative JAR path and lower-case SHA-256: $name"
                    }
                    val jar = base.resolve(relative)
                    require(jar.startsWith(base) && jar.toRealPath() == jar && Files.isRegularFile(jar, NOFOLLOW_LINKS)) { "SDK artifact outside the lock directory" }
                    val actual = verified.getOrPut(jar) {
                        val digest = MessageDigest.getInstance("SHA-256")
                        DigestInputStream(Files.newInputStream(jar, NOFOLLOW_LINKS), digest).use { it.transferTo(java.io.OutputStream.nullOutputStream()) }
                        JarFile(jar.toFile()).use { require(it.size() > 0) { "Empty SDK archive: $name" } }
                        HexFormat.of().formatHex(digest.digest())
                    }
                    require(actual == entry.sha256) { "SDK SHA-256 mismatch for $name" }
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
                return SdkPair(source, target, old, new)
            } catch (e: java.io.IOException) {
                throw IllegalArgumentException("Cannot verify SDK lock: " + e.message, e)
            }
        }
    }
}
