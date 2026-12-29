package com.modporter.registry

import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePacks
import java.nio.file.Files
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
    val targetClasspath: List<Path>,
    val lockPath: Path,
    val lockIdentity: Any,
    val lockDocument: String,
    val verifiedDigests: Map<Path, String>,
    val verifiedIdentities: Map<Path, Any>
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
                val path = file.toAbsolutePath().normalize()
                require(path == file.toRealPath()) { "Indirect SDK lock" }
                val identity = PhysicalIdentity.key(path)
                val document = Files.readString(path)
                val lock = Json.decodeFromString<Lock>(document)
                require(lock.schema == "modporter.sdk-pair.v1" && lock.route == route) {
                    "SDK lock schema or route mismatch"
                }
                val base = path.parent
                val identities = mutableMapOf<Path, Any>()
                val verified = mutableMapOf<Path, String>()
                fun verify(entry: Artifact): Path {
                    val name = entry.path
                    val relative = Path.of(name)
                    require(!relative.isAbsolute && name.endsWith(".jar") &&
                        relative.none { it.toString() == ".." } && entry.sha256.matches(Regex("[a-f0-9]{64}"))) {
                        "Expected a relative JAR path and lower-case SHA-256: $name"
                    }
                    val jar = base.resolve(relative).toRealPath()
                    require(jar.startsWith(base) && Files.isRegularFile(jar)) { "SDK artifact outside the lock directory" }
                    val actual = verified.getOrPut(jar) {
                        val before = PhysicalIdentity.key(jar)
                        val digest = MessageDigest.getInstance("SHA-256")
                        DigestInputStream(Files.newInputStream(jar), digest).use { it.transferTo(java.io.OutputStream.nullOutputStream()) }
                        JarFile(jar.toFile()).use { require(it.size() > 0) { "Empty SDK archive: $name" } }
                        require(PhysicalIdentity.key(jar) == before) { "SDK changed during resolution" }
                        identities[jar] = before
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
                require(PhysicalIdentity.key(path) == identity && Files.readString(path) == document) {
                    "SDK lock changed during resolution"
                }
                return SdkPair(source, target, java.util.List.copyOf(old), java.util.List.copyOf(new),
                    path, identity, document, java.util.Map.copyOf(verified), java.util.Map.copyOf(identities))
            } catch (e: java.io.IOException) {
                throw IllegalArgumentException("Cannot verify SDK lock: " + e.message, e)
            }
        }
    }
}
