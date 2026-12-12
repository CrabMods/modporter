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

internal class Forge1122ProjectStockTexturesPass(
    private val mode: String,
    private val art: String? = System.getenv(ART_ENV),
    private val clients: StockClientArchives = StockClientArchives(
        System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
        System.getenv(Forge1122ProjectVariantsPass.OLD_CLIENT),
        System.getenv(Forge1122ProjectVariantsPass.NEW_CLIENT),
    ),
) : Forge1122ProjectResourcesPass() {
    override val name = "Forge 1.12.2 stock model textures"
    override val order = 110
    override val scopes = listOf(Scope(RULE, ::prepare))

    private fun prepare(module: Path): Plan {
        require(mode == "closed") { "Set $ENV to closed to migrate stock model textures" }
        val snapshot = StockTextureSnapshot.capture(module) { StockTextureAtlas.load(clients, art) }
        if (snapshot.files.isEmpty()) return Plan.absent(snapshot::verify)
        val checked = Assets(snapshot.files, localSprites = snapshot.localSprites)
        if (snapshot.slots == 0) {
            return Plan(emptyList(), null, { _, _ -> snapshot.verify() }, { it() }, assets = checked)
        }
        val changes = snapshot.outputs.keys.map { path ->
            Change(path, 1, "Bind stock model texture slots to their verified target sprite IDs",
                "legacy stock sprite references", "target stock sprite references", Confidence.HIGH, RULE)
        }
        val note = ReportNote("Stock model textures",
            "Checked " + snapshot.slots + " direct slots by exact static PNG identity under Programmer Art. " +
                "Target default artwork may differ. The pack is not copied or enabled; rendering is not verified.")
        return Plan(changes, note, { installed, _ ->
            StockTextureAtlas.verify(clients, art)
            if (installed) snapshot.verifyInstalled() else snapshot.verify()
        }, snapshot::install, snapshot.outputs, assets = checked)
    }

    companion object {
        const val ENV = "MODPORTER_FORGE1122_STOCK_MODEL_TEXTURES"
        const val ART_ENV = "MODPORTER_FORGE1122_STOCK_PROGRAMMER_ART"
        const val RULE = "forge1122-1165.stock-model-textures"
    }
}

/** Every block model in the selected module, including nested directories and unchanged inputs. */
internal class StockTextureSnapshot private constructor(
    private val assets: Path,
    private val inputs: Map<Path, ByteArray>,
    val outputs: Map<Path, ByteArray>,
    val slots: Int,
    val localSprites: Set<Path>,
) {
    val files get() = inputs.keys
    fun verify() = verify(emptyMap())
    fun verifyInstalled() = verify(outputs)

    private fun verify(replaced: Map<Path, ByteArray>) {
        require(files(assets).toSet() == inputs.keys) { "Block model directory membership changed" }
        for ((file, before) in inputs) expect(file, replaced[file] ?: before)
    }

    fun install(finish: () -> Unit) {
        verify()
        StockResourceFiles.install("Block model", inputs, outputs) {
            verifyInstalled()
            finish()
        }
    }

    companion object {
        private const val TOTAL_LIMIT = 16 * 1024 * 1024
        private val domain = Regex("[a-z0-9_][a-z0-9_.-]+")
        private val name = Regex("[a-z0-9_][a-z0-9_.-]*")

        private fun files(assets: Path): List<Path> {
            if (Files.notExists(assets, NOFOLLOW_LINKS)) return emptyList()
            val result = mutableListOf<Path>()
            var remaining = 4096
            fun walk(dir: Path, depth: Int) {
                require(depth <= 12) { "Model directory nesting exceeds scope" }
                val entries = list(dir, remaining)
                remaining -= entries.size
                for (file in entries) {
                    val id = file.fileName.toString()
                    if (Files.isDirectory(file, NOFOLLOW_LINKS)) {
                        require(name.matches(id)) { "Unexpected model directory: $file" }
                        walk(file, depth + 1)
                    } else {
                        require(id.endsWith(".json") && name.matches(id.removeSuffix(".json")) &&
                            Files.isRegularFile(file, NOFOLLOW_LINKS) && result.size < 2048) {
                            "Unsupported or excessive block model files: $file"
                        }
                        result.add(file)
                    }
                }
            }
            for (namespace in list(assets, 256)) {
                require(!Files.isSymbolicLink(namespace)) { "Linked asset namespace: $namespace" }
                if (!Files.isDirectory(namespace, NOFOLLOW_LINKS)) continue
                val id = namespace.fileName.toString()
                val models = namespace.resolve("models")
                if (id == "minecraft") {
                    val textures = namespace.resolve("textures")
                    require(Files.notExists(models, NOFOLLOW_LINKS) && !Files.isSymbolicLink(textures) &&
                        Files.notExists(textures.resolve("blocks"), NOFOLLOW_LINKS) &&
                        Files.notExists(textures.resolve("block"), NOFOLLOW_LINKS)) {
                        "A stock model or block texture override needs independent review"
                    }
                    continue
                }
                require(!Files.isSymbolicLink(models)) { "Linked model root: $models" }
                val block = models.resolve("block")
                if (Files.notExists(block, NOFOLLOW_LINKS)) continue
                require(domain.matches(id)) { "Invalid model namespace: $id" }
                walk(block, 0)
            }
            return result
        }

        fun capture(module: Path, authority: () -> StockTextureAtlas): StockTextureSnapshot {
            val assets = module.toRealPath().resolve("src/main/resources/assets")
            val inputs = linkedMapOf<Path, ByteArray>()
            val outputs = linkedMapOf<Path, ByteArray>()
            val localSprites = linkedSetOf<Path>()
            val atlas by lazy(authority)
            var legacy: Boolean? = null
            var total = 0
            var slots = 0
            for (path in files(assets)) {
                val bytes = read(path)
                total += bytes.size
                require(total <= TOTAL_LIMIT) { "Model resource cohort exceeds size limit" }
                val relative = assets.relativize(path)
                val model = try {
                    StockModelTextures.parse(bytes.decodeToString(throwOnInvalidSequence = true),
                        relative.getName(0).toString(), atlas)
                } catch (e: Exception) {
                    throw IllegalArgumentException(relative.toString() + ": " + (e.message ?: "invalid model"), e)
                }
                val folder = assets.resolve(relative.getName(0)).resolve("textures")
                for (sprite in model.localSprites) localSprites.add(folder.resolve("$sprite.png"))
                inputs[path] = bytes
                if (model.legacy == null) continue
                require(legacy == null || legacy == model.legacy) { "Mixed old and target stock texture tables" }
                legacy = model.legacy
                slots += model.slots
                if (model.legacy) {
                    val update = model.text.encodeToByteArray()
                    require(update.size <= FILE_LIMIT) { "Migrated model exceeds size limit" }
                    outputs[path] = update
                }
            }
            return StockTextureSnapshot(assets, inputs, outputs, slots, localSprites).also { it.verify() }
        }
    }
}
