package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest

/** A single source graph for subscribers and other opt-in Java roles that own complete files. */
internal class NativeSubscriptionCohort(
    private val root: Path,
    verifyInputs: () -> Unit,
) {
    private val pins = mutableListOf(verifyInputs)
    private val originals = linkedMapOf<Path, ByteArray>()
    private val outputs = linkedMapOf<Path, ByteArray>()
    val paths = members()
    // Freeze the whole graph before any owner check or lazily resolved source lookup.
    // A file first read after resolution must not supply a different witness.
    private val witnesses = paths.associateWith { digest(Files.readAllBytes(it)) }
    private val inspected = linkedSetOf<Path>()
    val changes = mutableListOf<Change>()
    val held = mutableListOf<String>()

    private var readOnly = false
    private val projectionChecks = linkedMapOf<String, (Map<Path, String>) -> Unit>()

    fun onProjection(rule: String, check: (Map<Path, String>) -> Unit) {
        require(projectionChecks.put(rule, check) == null)
    }

    /** All disjoint Java transforms are visible to both target compilers, before any installation. */
    fun verifyProjection(select: (String) -> Unit) {
        if (projectionChecks.isEmpty()) return
        val sources = compilerInputs().toMutableMap()
        for ((path, bytes) in outputs) sources[path] = bytes.decodeToString(throwOnInvalidSequence = true)
        for ((rule, check) in projectionChecks) {
            select(rule)
            check(sources)
        }
        verify(false)
    }

    fun freezeAsCaller() {
        require(outputs.isEmpty() && held.isEmpty())
        readOnly = true
    }

    fun verifySuccessor(successor: Path) {
        val expected = paths.map { successor.resolve(root.relativize(it)) }
        require(outputs.isNotEmpty() && expected == members(successor)) {
            "Missing translation projection or different successor membership"
        }
        for ((index, path) in paths.withIndex()) {
            val sha = outputs[path]?.let(::digest) ?: witnesses.getValue(path)
            require(digest(Files.readAllBytes(expected[index])).contentEquals(sha)) {
                "External translation source is not the exact projected successor: " + root.relativize(path)
            }
        }
    }

    fun compilerInputs(): Map<Path, String> {
        require(paths.size in 1..512)
        var total = 0L
        return paths.associateWith { file ->
            val bytes = Files.readAllBytes(file)
            total += bytes.size
            require(total <= 8L * StockResourceFiles.FILE_LIMIT && bytes.size <= StockResourceFiles.FILE_LIMIT &&
                digest(bytes).contentEquals(witnesses.getValue(file))) {
                "Oversized or changed Java compiler input: $file"
            }
            bytes.decodeToString(throwOnInvalidSequence = true)
        }
    }

    private fun members(root: Path = this.root): List<Path> {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS))
        return Files.walk(root).use { files ->
            files.filter { path ->
                require(!Files.isSymbolicLink(path)) { "Linked Java source: $path" }
                val java = !Files.isDirectory(path, NOFOLLOW_LINKS) && path.fileName.toString().endsWith(".java")
                if (java) require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path)
                java
            }.sorted().toList()
        }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun read(path: Path): ByteArray {
        val bytes = Files.readAllBytes(path)
        require(inspected.add(path) && digest(bytes).contentEquals(witnesses.getValue(path))) {
            "Java source changed during attribution: $path"
        }
        return bytes
    }

    fun stage(path: Path, bytes: ByteArray, after: String, edits: List<Change>) {
        require(!readOnly) { "The verified external caller must remain unmodified" }
        val result = after.encodeToByteArray()
        require(bytes.size in 1..StockResourceFiles.FILE_LIMIT && result.size in 1..StockResourceFiles.FILE_LIMIT) {
            "Java source exceeds the transactional size limit: $path"
        }
        require(edits.isNotEmpty() && edits.all { it.file == path } && !bytes.contentEquals(result))
        require(path in inspected && digest(bytes).contentEquals(witnesses.getValue(path)))
        require(originals.put(path, bytes) == null)
        outputs[path] = result
        changes += edits
    }

    /**
     * Joint project roles must see exactly the same preimage. Share only their disjoint
     * byte replacements and input guards, never their rule reports or acceptance counts.
     */
    fun include(other: NativeSubscriptionCohort) {
        require(other !== this && root == other.root && paths == other.paths &&
            paths.all { witnesses.getValue(it).contentEquals(other.witnesses.getValue(it)) }) {
            "Java roles have different source preimages"
        }
        require(held.isEmpty() && other.held.isEmpty() && inspected.toList() == paths &&
            other.inspected.toList() == paths && other.outputs.keys.none(outputs::containsKey)) {
            "Incomplete or conflicting Java roles"
        }
        if (readOnly || other.readOnly) {
            require(outputs.isEmpty() && other.outputs.isEmpty()) {
                "A linked caller cannot share a graph with unverified Java writes"
            }
            readOnly = true
        }
        originals.putAll(other.originals)
        outputs.putAll(other.outputs)
        pins.addAll(other.pins)
        for ((id, check) in other.projectionChecks) onProjection(id, check)
    }

    fun verify(installed: Boolean) {
        pins.forEach { it() }
        require(paths == members() && inspected.toList() == paths) { "Java source membership changed" }
        for ((file, before) in witnesses) {
            val replacement = if (installed) outputs[file] else null
            val expected = replacement?.let(::digest) ?: before
            require(digest(Files.readAllBytes(file)).contentEquals(expected)) { "Java source changed: $file" }
        }
    }

    fun install(finish: () -> Unit) {
        require(held.isEmpty()) { "A held Java role blocks this source graph" }
        verify(false)
        StockResourceFiles.install("Project Java source", originals, outputs) {
            verify(true)
            finish()
        }
    }
}

/** When both are selected, keep Java writes inside the existing resource undo scope. */
internal class SubscriptionProjectRole(
    private val pass: Forge1122NativeEventAnnotationPass,
) : Forge1122ProjectResourcesPass() {
    override val name = pass.name
    // Run the joint decision after the ordinary Java passes, never ahead of their diagnostics.
    override val order = 108
    override val scopes = listOf(Scope(Forge1122NativeEventAnnotationPass.RULE, "src/main/java", ::prepare))

    private fun prepare(module: Path): Plan {
        val batch = pass.prepare(module)
        require(batch.held.isEmpty()) { batch.held.joinToString("; ") }
        return Plan.sources(batch, ReportNote("Subscription annotations",
            "Verified subscription metadata and the Java graph; event payloads and registration are separate."))
    }
}
