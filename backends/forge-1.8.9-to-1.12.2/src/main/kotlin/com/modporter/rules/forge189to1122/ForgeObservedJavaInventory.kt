package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Read-only comparison for a caller-supplied JavaCompile inventory.
 * No Gradle invocation and no new compiler authority are implied by a receipt.
 */
internal object ForgeObservedJavaInventory {
    private const val schema = "modporter.observed-java-inputs.v1"
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val pathSegment = Regex("[A-Za-z0-9_.-]+")
    internal val controlNames = setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
        "gradle.properties", "gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.properties", "gradle/wrapper/gradle-wrapper.jar")

    data class Proof(
        val sources: List<Path>,
        val roots: List<Path>,
        val controlHashes: Map<Path, String>,
        val sourceHashes: Map<Path, String>
    )

    fun compare(root: Path, receipt: String, files: Map<Path, String>, controls: Map<Path, String>): Proof {
        require(root.isAbsolute && root.toRealPath() == root) { "Observed Java inventory needs a physical project root" }
        require(receipt.length <= 262144 && receipt.endsWith('\n') && '\r' !in receipt) {
            "Observed Java inventory needs bounded canonical LF lines"
        }
        val rows = receipt.removeSuffix("\n").split('\n')
        require(rows.firstOrNull() == schema) { "Unknown observed Java inventory schema" }
        require(rows.size in 4..1024) { "Observed Java inventory is missing roots, build preimages, or source units" }
        val data = rows.drop(1)
        require(data == data.sorted()) { "Observed Java inventory records must be canonically sorted" }
        fun local(s: String): Path {
            val segments = s.split('/')
            require(segments.none { it == "." || it == ".." || !pathSegment.matches(it) }) {
                "Noncanonical or external path in observed Java inventory: $s"
            }
            val p = root.resolve(s)
            require(p.startsWith(root) && p.normalize() == p) { "Observed Java inventory path is not inside this project" }
            return p
        }

        val roots = mutableListOf<Path>()
        val sourceHashes = linkedMapOf<Path,String>()
        val controlHashes = linkedMapOf<Path,String>()
        for (line in data) {
            val seq = line.split('\t')
            when (seq[0]) {
                "root" -> {
                    require(seq.size == 2 && seq[1].startsWith("src/")) { "Nonlocal observed Java source root" }
                    roots.add(local(seq[1]))
                }
                "build", "unit" -> {
                    require(seq.size == 3 && hashPattern.matches(seq[1])) { "Invalid observed Java inventory SHA record" }
                    val path = local(seq[2])
                    val index = if (seq[0] == "build") {
                        require(seq[2] in controlNames) {
                            "Unsupported observed Gradle build metadata path"
                        }
                        controlHashes
                    } else {
                        require(path.fileName.toString().endsWith(".java")) { "Observed Java inventory contains a non-Java compilation unit" }
                        sourceHashes
                    }
                    require(index.putIfAbsent(path, seq[1]) == null) { "Duplicate observed Java inventory path" }
                }
                else -> throw IllegalArgumentException("Unknown observed Java inventory record: " + seq[0])
            }
        }

        require(roots.isNotEmpty() && roots.distinct().size == roots.size &&
            roots.none { a -> roots.any { b -> a != b && a.startsWith(b) } }) {
            "Duplicate or overlapping observed Java source roots"
        }
        require(controlHashes.isNotEmpty() && sourceHashes.isNotEmpty()) { "Observed Java inventory lacks complete preimages" }
        for (dir in roots) {
            require(Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.toRealPath() == dir) {
                "Nonphysical observed Java root: $dir"
            }
        }
        require(sourceHashes.keys.all { file -> roots.any(file::startsWith) }) {
            "Observed Java inventory includes sources outside its roots"
        }
        require(controls.keys == controlHashes.keys && files.keys == sourceHashes.keys) {
            "Observed Java inventory does not cover the complete independently found build and Java inputs"
        }
        require(controlHashes.keys.count { it == root.resolve("build.gradle") || it == root.resolve("build.gradle.kts") } == 1 &&
            controlHashes.keys.count { it == root.resolve("settings.gradle") || it == root.resolve("settings.gradle.kts") } <= 1) {
            "Observed Java inventory needs one build preimage and no duplicate settings"
        }
        for ((path,digest) in controlHashes + sourceHashes) {
            require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
                "Nonphysical file in observed Java inventory: $path"
            }
            val actual = controls[path] ?: sha256(files.getValue(path).toByteArray(Charsets.UTF_8))
            require(actual == digest) { "Observed Java input preimage changed: ${root.relativize(path)}" }
        }
        return Proof(sourceHashes.keys.toList(), roots, controlHashes, sourceHashes)
    }

    fun sha256(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
