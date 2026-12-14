package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import kotlin.io.path.invariantSeparatorsPathString

/**
 * H1 byte identity, separate from [H1JavaFml]'s structural test. This is an
 * observation of a trusted pinned Gradle build, NOT independent compilation,
 * authentication of arbitrary build scripts, linkage, or runtime evidence.
 */
internal object H1JavaOrigin {
    private const val MIB = 1_048_576
    private const val RESOURCE = "/rules/backport/H1JavaOrigin.init.gradle"
    private const val ORIGIN = ".modporter/h1-java-origin.tsv"
    private const val ARCHIVE = ".modporter/h1-java-archive.tsv"
    private val hex = Regex("[0-9a-f]{64}")
    private val states = setOf("EXECUTED", "CACHE", "CURRENT")

    private fun sha(data: ByteArray) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))

    private fun read(path: Path, bound: Int): ByteArray {
        require(path.toRealPath() == path && Files.isRegularFile(path, NOFOLLOW_LINKS)) {
            "Linked or missing H1 producer file"
        }
        val size = Files.size(path)
        require(size in 0..bound.toLong()) { "Unbounded H1 producer file" }
        return Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(size.toInt() + 1) }
            .also { require(it.size.toLong() == size) { "Unstable H1 producer file" } }
    }

    private fun safe(name: String): String {
        require(name.length in 1..1024 && name.none { it.isISOControl() || it == '\\' || it == ':' } &&
            name.split('/').none { it == "" || it == "." || it == ".." }) { "Ambiguous H1 producer path" }
        return name
    }

    private fun inventory(stage: Path, name: String, java: Boolean): Map<String, String> {
        val directory = stage.resolve(safe(name))
        require(directory.toRealPath() == directory && Files.isDirectory(directory, NOFOLLOW_LINKS)) {
            "Unbound H1 producer directory"
        }
        val max = if (java) 8192 else 65536
        val paths = Files.walk(directory).use { it.limit(max + 1L).toList() }
        require(paths.size <= max && paths.none(Files::isSymbolicLink)) { "Unbounded or linked H1 producer tree" }
        var remaining = 64 * MIB
        val files = mutableMapOf<String, String>()
        for (path in paths) {
            if (Files.isDirectory(path, NOFOLLOW_LINKS) || (java && !path.toString().endsWith(".java"))) continue
            require(java || path.toString().endsWith(".class")) { "Additional main compiler output requires a producer" }
            val bytes = read(path, minOf(MIB, remaining))
            remaining -= bytes.size
            val key = safe(stage.relativize(path).invariantSeparatorsPathString)
            require(files.put(key, sha(bytes)) == null)
        }
        require(files.size in 1..(if (java) 8192 else 32768)) { "Empty or oversized main producer inventory" }
        return files
    }

    internal class Plan(
        val stage: Path, val script: Path, val scriptHash: String, val sources: Map<String, String>
    ) {
        // Never select a compiler, archive or observer by name.
        fun arguments() = listOf("--init-script", script.toString(), ":build")
    }

    /** Build exactly once. Unavailable observation never permits a candidate,
     * even if a pre-existing report happens to look valid. Keep cancellation
     * and the caller's earlier hard source, staging and execution checks intact. */
    internal class Observation(val plan: Plan?, val unavailable: String? = null) {
        fun arguments() = plan?.arguments() ?: listOf(":build")
        fun verify(jar: Path, digest: String) =
            verify(requireNotNull(plan) { "Java producer UNBOUND: $unavailable" }, jar, digest)
    }

    internal fun observe(stage: Path, workspace: Path): Observation = try {
        Observation(prepare(stage, workspace))
    } catch (failure: Exception) {
        if (failure is InterruptedException || failure is java.util.concurrent.CancellationException ||
            failure is java.io.InterruptedIOException || failure is java.nio.channels.ClosedByInterruptException ||
            Thread.currentThread().isInterrupted) throw failure
        Observation(null, (failure.message ?: failure.javaClass.simpleName)
            .replace(Regex("""\p{C}"""), " ").take(320))
    }

    internal fun prepare(stage: Path, workspace: Path): Plan {
        require(stage.toRealPath() == stage && workspace.toRealPath() == workspace && stage.parent == workspace)
        val folder = stage.resolve(".modporter")
        require(Files.isDirectory(folder, NOFOLLOW_LINKS) && !Files.exists(stage.resolve(ORIGIN), NOFOLLOW_LINKS) &&
            !Files.exists(stage.resolve(ARCHIVE), NOFOLLOW_LINKS)) { "Reserved H1 producer evidence path already in use" }
        val sources = inventory(stage, "src/main/java", true)
        val script = Files.createTempDirectory(workspace, ".h1-observer-").resolve("origin.init.gradle")
        val payload = requireNotNull(javaClass.getResourceAsStream(RESOURCE)) { "Missing H1 origin observer" }
            .use { it.readNBytes(MIB + 1) }
        require(payload.size in 1..MIB)
        Files.write(script, payload, CREATE_NEW)
        return Plan(stage, script, sha(payload), sources)
    }

    private fun lines(data: ByteArray, limit: Int): List<List<String>> {
        val text = data.decodeToString(throwOnInvalidSequence = true)
        require(text.endsWith('\n') && '\r' !in text) { "Unterminated H1 producer evidence" }
        return text.dropLast(1).split('\n', limit = limit + 1).also {
            require(it.size <= limit) { "Oversized H1 producer inventory" }
        }.map { it.split('\t', limit = 7) }
    }

    /** Call after the structural archive gate, inside the same before/after JAR hash check. */
    internal fun verify(plan: Plan, jar: Path, jarHash: String): String {
        val stage = plan.stage
        require(stage.toRealPath() == stage && jar.toRealPath() == jar && jar.startsWith(stage) &&
            Files.isRegularFile(jar, NOFOLLOW_LINKS) && Files.size(jar) in 1..512L*MIB &&
            hex.matches(jarHash) && sha(read(plan.script, MIB)) == plan.scriptHash) {
            "Unstable H1 producer or observer"
        }
        val archiveName = safe(stage.relativize(jar).invariantSeparatorsPathString)
        require(Files.isRegularFile(stage.resolve(ORIGIN), NOFOLLOW_LINKS) &&
            Files.isRegularFile(stage.resolve(ARCHIVE), NOFOLLOW_LINKS)) {
            "Direct Java producer not observed; see Gradle log for unsupported graph or missing evidence"
        }
        val before = read(stage.resolve(ORIGIN), 16 * MIB)
        val after = read(stage.resolve(ARCHIVE), 4096)
        val snapshotHash = sha(before)
        val seal = lines(after, 1).single()
        require(seal.size == 6 && seal[2] in states && seal == listOf(
            "H1-ARCHIVE-1", ":jar", seal[2], snapshotHash, jarHash, archiveName
        )) { "Main archive does not match the observed Gradle producer" }

        val rows = lines(before, 40964)
        val header = rows.first()
        require(rows.size >= 6 && header.size == 6 && header[5] in states && header == listOf(
            "H1-ORIGIN-1", "8.14.4", ":build", ":compileJava", ":jar", header[5]
        ) && rows[1].size == 2 && rows[1][0] == "DIR" && rows[2] == listOf("JAR", archiveName) &&
            rows.last() == listOf("END")) { "Missing or ambiguous H1 producer relationship" }
        val directory = safe(rows[1][1])
        require(!archiveName.startsWith("$directory/") && !directory.startsWith("$archiveName/")) {
            "Nested producer paths require a separate contract"
        }
        val prefix = "$directory/"
        val sources = mutableMapOf<String, String>()
        val classes = mutableMapOf<String, String>()
        for (row in rows.subList(3, rows.lastIndex)) {
            require(row.size == 3 && hex.matches(row[1])) { "Invalid H1 producer record" }
            val name = safe(row[2])
            val target = when (row[0]) {
                "SRC" -> {
                    require(classes.isEmpty() && name.startsWith("src/main/java/") && name.endsWith(".java"))
                    sources
                }
                "CLS" -> {
                    require(name.startsWith(prefix) && name.endsWith(".class"))
                    classes
                }
                else -> error("Unexpected H1 producer record")
            }
            require(target.put(name, row[1]) == null) { "Duplicate H1 producer record" }
        }
        require(sources == plan.sources && sources == inventory(stage, "src/main/java", true)) {
            "Main Java task inputs differ from the staged translation"
        }
        require(classes == inventory(stage, directory, false)) { "Main Java outputs changed after compilation" }

        val pending = classes.toMutableMap()
        var budget = 64L * MIB
        JarFile(jar.toFile(), false).use { file ->
            for (entry in file.entries().asSequence()) {
                if (entry.isDirectory || !entry.name.endsWith(".class")) continue
                val name = safe(entry.name)
                val expected = pending.remove(prefix + name)
                require(expected != null && entry.size in 1..MIB.toLong() && entry.size <= budget) {
                    "Missing, duplicate or unexpected H1 class producer: $name"
                }
                budget -= entry.size
                val data = file.getInputStream(entry).use { it.readNBytes(entry.size.toInt() + 1) }
                require(data.size.toLong() == entry.size && sha(data) == expected) {
                    "Class bytes differ from main Java output: $name"
                }
            }
        }
        require(pending.isEmpty()) { "JAR omitted H1 main Java outputs" }
        return "H1 direct Java producer: sourceCount=" + sources.size + ", classCount=" + classes.size +
            ", compileJava=" + header[5] + ", jar=" + seal[2] + ", directory=" + directory +
            "; observer SHA-256 " + plan.scriptHash + "; $ORIGIN SHA-256 " + snapshotHash +
            "; $ARCHIVE SHA-256 " + sha(after) + ". Output identity only; not a launch."
    }
}
