package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ReportNote
import com.modporter.rules.forge1122to1165.StockResourceFiles.FILE_LIMIT
import com.modporter.rules.forge1122to1165.StockResourceFiles.expect
import com.modporter.rules.forge1122to1165.StockResourceFiles.list
import com.modporter.rules.forge1122to1165.StockResourceFiles.read
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** One opt-in transaction for the selected module's stock blockstate tables. */
internal class Forge1122ProjectVariantsPass(
    private val mode: String,
    private val abi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val legacy: String? = System.getenv(OLD_CLIENT),
    private val target: String? = System.getenv(NEW_CLIENT),
) : Forge1122ProjectResourcesPass() {
    override val name = "Forge 1.12.2 closed stock blockstate variants"
    override val order = 109
    override val scopes = listOf(Scope(RULE, ::prepare))

    private fun prepare(module: Path): Plan {
        require(mode == "closed") { "Set $ENV to closed to migrate stock blockstate variants" }
        val snapshot = StockVariantSnapshot.capture(module)
        if (snapshot.variants == 0) return Plan.absent(snapshot::verify)
        val changes = snapshot.outputs.keys.map { path ->
            Change(path, 1, "Bind legacy selectors and model locations to their target resource IDs",
                "1.12 variants", "1.16 variants", Confidence.HIGH, RULE)
        }
        val note = ReportNote("Blockstate variants",
            "Checked " + snapshot.variants + " stock variants and their direct model files. " +
                "Not a proof of block registration, custom loaders, texture baking or in-game rendering.")
        val clients = StockClientArchives(abi, legacy, target)
        return Plan(changes, note, { installed, models ->
            clients.verify(snapshot.vanilla)
            if (installed) snapshot.verifyInstalled(models) else snapshot.verify()
        }, { finish -> snapshot.install({}, finish) }, assets = Assets(snapshot.files))
    }

    companion object {
        const val ENV = "MODPORTER_FORGE1122_BLOCKSTATE_VARIANTS"
        const val OLD_CLIENT = "MODPORTER_FORGE1122_BLOCKSTATE_LEGACY_CLIENT"
        const val NEW_CLIENT = "MODPORTER_FORGE1122_BLOCKSTATE_TARGET_CLIENT"
        const val RULE = "forge1122-1165.stock-blockstate-variants"
    }
}

/** Snapshot the whole cohort and direct local model dependencies, not just the first match. */
internal class StockVariantSnapshot private constructor(
    private val assets: Path,
    private val inputs: Map<Path, ByteArray>,
    private val models: Map<Path, ByteArray>,
    private val absent: Set<Path>,
    val outputs: Map<Path, ByteArray>,
    val vanilla: Set<StockBlockModel>,
    val variants: Int,
) {
    val files get() = inputs.keys
    fun verify() = verify(emptyMap())
    fun verifyInstalled(modelEdits: Map<Path, ByteArray> = emptyMap()) = verify(outputs, modelEdits)

    private fun verify(replaced: Map<Path, ByteArray>, modelEdits: Map<Path, ByteArray> = emptyMap()) {
        require(files(assets).toSet() == inputs.keys) { "Blockstate directory membership changed" }
        for ((path, before) in inputs) expect(path, replaced[path] ?: before)
        for ((path, before) in models) expect(path, modelEdits[path] ?: before)
        for (path in absent) require(Files.notExists(path, NOFOLLOW_LINKS)) {
            "An alternative model location or stock override is present: $path"
        }
    }

    fun install(verifyClients: () -> Unit) = install(verifyClients) {}

    fun install(verifyClients: () -> Unit, finish: () -> Unit) {
        verify()
        StockResourceFiles.install("Blockstate", inputs, outputs) {
            verifyClients()
            verifyInstalled()
            finish()
        }
    }

    companion object {
        private const val TOTAL_LIMIT = 16 * 1024 * 1024
        private val domain = Regex("[a-z0-9_][a-z0-9_.-]+")
        private val fileName = Regex("[a-z0-9_][a-z0-9_.-]*[.]json")

        private fun files(assets: Path): List<Path> {
            if (Files.notExists(assets, NOFOLLOW_LINKS)) return emptyList()
            val states = mutableListOf<Path>()
            for (namespace in list(assets, 256)) {
                require(!Files.isSymbolicLink(namespace)) { "Linked asset namespace: $namespace" }
                if (!Files.isDirectory(namespace, NOFOLLOW_LINKS)) continue
                val dir = namespace.resolve("blockstates")
                if (Files.notExists(dir, NOFOLLOW_LINKS)) continue
                val id = namespace.fileName.toString()
                require(domain.matches(id) && id != "minecraft") { "Invalid or reserved blockstate namespace: $id" }
                for (file in list(dir, 2048 - states.size)) {
                    require(fileName.matches(file.fileName.toString())) { "Unknown entry in stock blockstates: $file" }
                    states.add(file)
                }
            }
            return states
        }

        fun capture(module: Path): StockVariantSnapshot {
            val root = module.toRealPath().resolve("src/main/resources")
            val assets = root.resolve("assets")
            val inputs = linkedMapOf<Path, ByteArray>()
            val outputs = linkedMapOf<Path, ByteArray>()
            val models = linkedMapOf<Path, ByteArray>()
            val absent = mutableSetOf<Path>()
            val stock = mutableSetOf<StockBlockModel>()
            var total = 0
            var count = 0
            var legacy: Boolean? = null
            fun bounded(path: Path) = read(path).also { bytes ->
                total += bytes.size
                require(total <= TOTAL_LIMIT) { "Blockstate cohort exceeds resource budget" }
            }
            for (path in files(assets)) {
                val bytes = bounded(path)
                val ns = path.parent.parent.fileName.toString()
                val table = try {
                    StockVariantTable.parse(bytes.decodeToString(throwOnInvalidSequence = true), ns)
                } catch (e: Exception) {
                    throw IllegalArgumentException(assets.relativize(path).toString() + ": " +
                        (e.message ?: "invalid blockstate"), e)
                }
                require(legacy == null || legacy == table.legacy) { "Mixed legacy and target blockstate files" }
                legacy = table.legacy
                inputs[path] = bytes
                count += table.variants
                if (table.legacy) {
                    val target = table.text.encodeToByteArray()
                    require(target.size <= FILE_LIMIT) { "Migrated blockstate exceeds size limit" }
                    outputs[path] = target
                }
                for (model in table.models) {
                    if (model.domain == "minecraft") {
                        stock.add(model)
                        // An unrelated stock texture or language override does not
                        // own a model. A project-provided stock model tree still needs review.
                        absent.add(assets.resolve("minecraft/models"))
                    } else {
                        models.getOrPut(root.resolve(model.entry)) { bounded(root.resolve(model.entry)) }
                        for (other in model.alternatives) absent.add(root.resolve(other))
                    }
                }
            }
            return StockVariantSnapshot(assets, inputs, models, absent, outputs, stock, count).also { it.verify() }
        }
    }
}
