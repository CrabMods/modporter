package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path

internal class Forge1710To189WindmillClientAssetsPass : Pass {
    override val name = "RF Windmills 1.8.9 client models and removed ABI"
    override val order = 190
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val java = project.resolve("src/main/java/com/piepenguin/rfwindmill")
        if (!Files.isRegularFile(java.resolve("RFWindmill.java"))) return PassResult(name, emptyList(), emptyList())
        val assets = project.resolve("src/main/resources/assets/rfwindmill")
        val writes = linkedMapOf<Path, Pair<String, String>>()
        return try {
            for (name in Forge1710To189WindmillClientAssets.texturePaths) {
                require(Files.isRegularFile(assets.resolve("textures").resolve(name))) { "Missing original RF texture: $name" }
            }
            for (owner in Forge1710To189WindmillClientAssets.sourceNames) {
                val file = java.resolve("$owner.java")
                require(Files.isRegularFile(file)) { "Missing original RF source: $owner" }
                val old = Files.readString(file)
                val revised = Forge1710To189WindmillClientAssets.rewrite(owner, old)
                if (revised != old) writes[file] = old to revised
            }
            for ((name, content) in Forge1710To189WindmillClientAssets.json()) {
                val file = assets.resolve(name)
                if (Files.exists(file)) {
                    require(Files.isRegularFile(file) && Files.readString(file) == content) { "Foreign asset collision: $name" }
                } else writes[file] = "" to content
            }
            if (apply) for ((file, pair) in writes) {
                Files.createDirectories(file.parent)
                Files.writeString(file, pair.second)
            }
            PassResult(name, writes.map { (file, pair) ->
                Change(project.relativize(file), 1, "Migrate exact RF model, callback or recipe ABI", pair.first,
                    pair.second, Confidence.HIGH, "forge1710-forge189-rf-client-assets")
            }, emptyList())
        } catch (e: RuntimeException) {
            PassResult(name, emptyList(), listOf(e.message ?: "Unexpected RF source or asset"))
        }
    }
}
