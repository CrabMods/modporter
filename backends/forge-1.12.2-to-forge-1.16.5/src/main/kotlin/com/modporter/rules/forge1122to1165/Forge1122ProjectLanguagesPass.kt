package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile

/** The normal Analyze/Port endpoint, after the earlier Java rules have accepted the module. */
internal class Forge1122ProjectLanguagesPass(
    private val mode: String,
    private val sourceAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
) : Forge1122ProjectResourcesPass() {
    override val name = "Forge 1.12.2 project language resources"
    override val order = 111
    override val scopes = listOf(Scope(RULE, ::prepare))

    private fun prepare(module: Path): Plan {
        require(mode == "closed") { "Set $ENV to closed for project language migration" }
        val snapshot = Forge1122LanguageSnapshot.capture(module)
        if (snapshot.empty) return Plan.absent(snapshot::verify)
        val changes = snapshot.missing.map { path ->
            Change(path, 1, "Add a JSON translation resource without replacing its legacy source",
                path.fileName.toString().removeSuffix(".json") + ".lang", path.fileName.toString(),
                Confidence.HIGH, RULE)
        }
        val note = ReportNote("Language resources",
            "Original .lang files retained. This checks resource values, not pack order, custom loaders or key renames.")
        return Plan(changes, note, { installed, _ ->
            verifySource()
            if (installed) snapshot.verifyInstalled() else snapshot.verify()
        }, snapshot::install, assets = Assets(snapshot.files, snapshot.missing.toSet()))
    }

    private fun verifySource() {
        // verifyAbi also accepts a different historical Forge build. Limit this rule to the
        // reader implementations actually checked against Forge 14.23.5.2859.
        JarFile(Forge1122StatePropertiesPass.verifyAbi(sourceAbi).toFile()).use { jar ->
            for ((entry, expected) in READERS) {
                val file = requireNotNull(jar.getJarEntry(entry)) { "Missing Forge 2859 language reader: $entry" }
                val digest = jar.getInputStream(file).use { MessageDigest.getInstance("SHA-256").digest(it.readBytes()) }
                require(HexFormat.of().formatHex(digest) == expected) { "Unverified Forge 2859 language reader: $entry" }
            }
        }
    }

    companion object {
        const val ENV = "MODPORTER_FORGE1122_LANGUAGE_RESOURCES"
        const val RULE = "forge1122-1165.project-language-resources"
        private val READERS = mapOf(
            "net/minecraftforge/fml/common/FMLCommonHandler.class" to
                "d4283b9521ca2cbd0d6289b61c510144a7d95d243e8fdb0ca56cdaec5032f15d",
            "net/minecraft/util/text/translation/LanguageMap.class" to
                "bf3b34f14778f45d377dd45cbc557ef0110fa2297c500ed93fc4204f0c376877",
        )
    }
}

/** A single transaction covers every selected namespace in the chosen main source set. */
internal class Forge1122LanguageSnapshot private constructor(
    private val assets: Path,
    private val originals: Map<Path, ByteArray>,
    private val targets: Map<Path, String>,
    private val present: Set<Path>,
) {
    val files get() = originals.keys + present
    val empty get() = originals.isEmpty()
    val missing get() = targets.keys.filterNot { it in present }

    fun verify() = verify(present)
    fun verifyInstalled() = verify(targets.keys)

    private fun verify(expectedJson: Set<Path>) {
        val files = inventory(assets)
        require(files.toSet() == originals.keys + expectedJson) { "Language directory membership changed" }
        for ((source, bytes) in originals) {
            require(Forge1122LegacyLangResourceStage.read(source).contentEquals(bytes)) {
                "Original translation changed: " + assets.relativize(source)
            }
        }
        expectedJson.forEach(::verifyJson)
    }

    private fun verifyJson(file: Path) {
        val bytes = targets.getValue(file).encodeToByteArray()
        val actual = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(bytes.size + 1) }
        require(bytes.contentEquals(actual)) {
            "Conflicting translation JSON must be reconciled: " + assets.relativize(file)
        }
    }

    fun install(finish: () -> Unit = {}) {
        verify()
        val owned = ConfigBootstrapOwnedWrites()
        val completed = mutableSetOf<Path>()
        try {
            for (file in missing) {
                owned.createText(file, targets.getValue(file))
                completed.add(file)
            }
            verifyInstalled()
            finish()
        } catch (e: Exception) {
            val beforeRollback = e.suppressed.size
            // A peer may have edited generated text in-place without changing the file key.
            owned.rollback(e) { file -> if (file in completed) verifyJson(file) }
            if (e.suppressed.size != beforeRollback) {
                throw IllegalStateException("Language rollback incomplete; inspect the migrated tree", e)
            }
            throw e
        }
    }

    companion object {
        private fun entries(dir: Path, limit: Int): List<Path> {
            require(Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.toRealPath() == dir) {
                "Non-canonical language resource directory: $dir"
            }
            return Files.list(dir).use { it.limit(limit + 1L).sorted().toList() }.also {
                require(it.size <= limit) { "Too many resource entries in $dir" }
            }
        }

        private fun inventory(assets: Path): List<Path> {
            if (Files.notExists(assets, NOFOLLOW_LINKS)) return emptyList()
            val result = mutableListOf<Path>()
            for (namespace in entries(assets, 256)) {
                require(!Files.isSymbolicLink(namespace)) { "Linked asset namespace: $namespace" }
                if (!Files.isDirectory(namespace, NOFOLLOW_LINKS)) continue
                val dir = namespace.resolve("lang")
                if (Files.notExists(dir, NOFOLLOW_LINKS)) continue
                val files = entries(dir, Forge1122LegacyLangResourceStage.MAX_LOCALES * 2)
                val sources = files.filter { it.fileName.toString().endsWith(".lang", ignoreCase = true) }
                if (sources.isEmpty()) continue
                require(Forge1122LegacyLangResourceStage.namespace.matches(namespace.fileName.toString()) &&
                    sources.all { Forge1122LegacyLangResourceStage.locale.matches(it.fileName.toString()) }) {
                    "Noncanonical namespace or locale name: $dir"
                }
                val allowed = sources.toSet() + sources.map { it.resolveSibling(Forge1122LegacyLangResourceStage.jsonName(it)) }
                require(files.all { it in allowed && Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toRealPath() == it }) {
                    "Unknown, linked or nonregular file in selected language directory: $dir"
                }
                result.addAll(files)
                require(result.size <= Forge1122LegacyLangResourceStage.MAX_LOCALES * 2) {
                    "Too many selected language files"
                }
            }
            return result
        }

        fun capture(module: Path): Forge1122LanguageSnapshot {
            val assets = module.toRealPath().resolve("src/main/resources/assets")
            val originals = linkedMapOf<Path, ByteArray>()
            val targets = linkedMapOf<Path, String>()
            val present = mutableSetOf<Path>()
            var total = 0
            for (file in inventory(assets)) {
                if (file.fileName.toString().endsWith(".json")) {
                    present.add(file)
                    continue
                }
                val bytes = Forge1122LegacyLangResourceStage.read(file)
                total += bytes.size
                require(total <= Forge1122LegacyLangResourceStage.MAX_GROUP &&
                    originals.size < Forge1122LegacyLangResourceStage.MAX_LOCALES) {
                    "Module exceeds the selected language scope"
                }
                originals[file] = bytes
                val json = file.resolveSibling(Forge1122LegacyLangResourceStage.jsonName(file))
                targets[json] = try {
                    Forge1122LegacyLangResourceStage.parse(bytes, allowEnhanced = true)
                } catch (e: Exception) {
                    throw IllegalArgumentException(assets.relativize(file).toString() + ": " +
                        (e.message ?: "invalid translation data"), e)
                }
            }
            return Forge1122LanguageSnapshot(assets, originals, targets, present)
        }
    }
}
