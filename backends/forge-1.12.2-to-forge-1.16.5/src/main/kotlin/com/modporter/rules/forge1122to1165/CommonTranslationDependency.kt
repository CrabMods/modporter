package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Two independently pinned, disjoint source graphs. Never copy or modify an external tree. */
internal class CommonTranslationDependency(before: String?, after: String?, module: Path) {
    private class Manifest(setting: String?) {
        private val file = Path.of(requireNotNull(setting) { "Both translation source manifests are required" })
        private fun bytes(): ByteArray {
            require(file.isAbsolute && file.toRealPath() == file && Files.isRegularFile(file, NOFOLLOW_LINKS)) {
                "Expected a canonical common translation manifest"
            }
            return Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(32769) }
                .also { require(it.size in 1..32768) { "Invalid common translation manifest size" } }
        }
        private val original = bytes()
        private val pin = PinnedSourceRoots.read(file.toString()).singleOrNull()
            ?: error("Expected exactly one external common translation source root")
        val root get() = pin.root

        fun verify() {
            require(original.contentEquals(bytes())) { "Translation source manifest changed: $file" }
            pin.verify()
        }
    }

    private val source = Manifest(before)
    private val target = Manifest(after)
    val legacyRoot get() = source.root

    init {
        val roots = listOf(module.toRealPath(), source.root, target.root)
        for ((index, root) in roots.withIndex()) require(roots.drop(index + 1).none {
            root.startsWith(it) || it.startsWith(root)
        }) { "Overlapping consumer or translation source roots" }
        verify()
    }

    fun verify() {
        source.verify()
        target.verify()
    }

    fun bind(old: Path, producer: NativeSubscriptionCohort, caller: NativeSubscriptionCohort): Int {
        require(caller.changes.isEmpty()) { "Local and externally owned forwarders need separate migration scopes" }
        producer.verify(false)
        caller.verify(false)
        producer.verifySuccessor(target.root)
        val sites = CommonTranslationCallers.inspect(old, producer.compilerInputs(),
            producer.changes.map { it.file }.toSet(), caller.compilerInputs())
        verify()
        return sites
    }

    companion object {
        const val ENV = "MODPORTER_FORGE1165_TRANSLATION_SOURCES"
    }
}
