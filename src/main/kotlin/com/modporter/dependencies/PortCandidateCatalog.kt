package com.modporter.dependencies

import com.modporter.platforms.PlatformCoordinate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

@Serializable
data class PortCandidate(
    val sourceModule: String,
    val targetPlatform: String,
    val coordinate: String,
    val repository: String,
    val sha256: String,
    val upstreamUrl: String,
    val sourceRevision: String,
    val license: String,
    val packagePrefixes: List<String>,
    val validationReceipt: String,
    val validationReceiptSha256: String,
    val producer: String = "ModPorter",
    val transitive: Boolean = true,
    val mavenRepositories: List<String> = emptyList(),
    val sourceAliases: List<String> = emptyList(),
    val apiInMainArtifact: Boolean = false
) {
    fun sourceModules(): List<String> = listOf(sourceModule) + sourceAliases
    fun matchesSourceModule(module: String): Boolean = module == sourceModule || module in sourceAliases
}

@Serializable
private data class CandidateFile(val schemaVersion: Int, val candidates: List<PortCandidate>)

data class PinnedPortCandidate(val entry: PortCandidate, val repository: Path, val artifact: Path, val receipt: Path) {
    fun verify() {
        require(hash(artifact).equals(entry.sha256, ignoreCase = true)) { "Port candidate JAR hash mismatch: $artifact" }
        require(hash(receipt).equals(entry.validationReceiptSha256, ignoreCase = true)) {
            "Port candidate validation receipt hash mismatch: $receipt"
        }
    }

    private fun hash(file: Path): String {
        require(Files.isRegularFile(file)) { "Missing pinned port candidate file: $file" }
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Explicit local Maven pins for our generated ports, separate from upstream dependency mappings. */
class PortCandidateCatalog private constructor(private val entries: List<PinnedPortCandidate>) {
    fun find(sourceModule: String, target: PlatformCoordinate): PinnedPortCandidate? =
        entries.singleOrNull { it.entry.matchesSourceModule(sourceModule) && it.entry.targetPlatform == target.toString() }
            ?.also { it.verify() }

    fun verifyFor(target: PlatformCoordinate): List<PinnedPortCandidate> =
        entries.filter { it.entry.targetPlatform == target.toString() }.onEach { it.verify() }

    companion object {
        val EMPTY = PortCandidateCatalog(emptyList())

        fun load(file: Path): PortCandidateCatalog {
            val document = Json.decodeFromString<CandidateFile>(Files.readString(file))
            require(document.schemaVersion == 1) { "Unsupported port candidate catalog schema" }
            val keys = document.candidates.flatMap { entry ->
                entry.sourceModules().map { it to entry.targetPlatform }
            }
            require(keys.distinct().size == keys.size) { "Ambiguous port candidate pins for the same module/platform" }
            val moduleRegex = Regex("[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+")
            val base = file.toAbsolutePath().normalize().parent
            val entries = document.candidates.map { entry ->
                PlatformCoordinate.parse(entry.targetPlatform)
                require(entry.sourceModule.matches(moduleRegex))
                require(entry.sourceAliases.all { it.matches(moduleRegex) }) {
                    "Port candidate sourceAlias is not group:artifact: ${entry.sourceAliases}"
                }
                require(entry.coordinate.matches(Regex("[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+"))) {
                    "Port candidate requires a literal group:artifact:version"
                }
                require(entry.coordinate.split(':').none { it == "." || it == ".." })
                require(entry.sha256.matches(Regex("[0-9a-fA-F]{64}")) &&
                    entry.validationReceiptSha256.matches(Regex("[0-9a-fA-F]{64}")))
                require(entry.sourceRevision.matches(Regex("[0-9a-fA-F]{40,64}")))
                require(entry.producer == "ModPorter" && entry.license.isNotBlank() && entry.upstreamUrl.startsWith("https://"))
                require(entry.packagePrefixes.isNotEmpty() && entry.packagePrefixes.distinct().size == entry.packagePrefixes.size &&
                    entry.packagePrefixes.all { it.matches(Regex("[A-Za-z_$][A-Za-z0-9_$.]*\\.")) }) {
                    "Candidate package ownership must be explicit: ${entry.sourceModule}"
                }
                val repository = base.resolve(entry.repository).normalize().toAbsolutePath()
                val (group, artifact, version) = entry.coordinate.split(':')
                val jar = repository.resolve("${group.replace('.', '/')}/$artifact/$version/$artifact-$version.jar").normalize()
                require(jar.startsWith(repository))
                PinnedPortCandidate(entry, repository, jar, base.resolve(entry.validationReceipt).normalize())
            }
            return PortCandidateCatalog(entries)
        }
    }
}
