package com.modporter.resources

import com.modporter.core.pipeline.*
import kotlinx.serialization.json.*
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.*

/**
 * Explicit user choices for optional biome music. 1.20.1 can ignore an undecodable
 * optional field that 1.21.1 rejects. There is no general way to infer the track.
 * Validate the entire selection against the source bytes before changing any file.
 */
class BiomeMusicChoicesPass(private val manifest: Path) : Pass {
    override val name = "Selected biome music"
    override val order = 5

    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class Edit(val file: Path, val original: String, val result: String, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        val edits = try {
            require(manifest.isRegularFile(NOFOLLOW_LINKS)) { "Missing or linked biome music manifest" }
            val lines = manifest.readLines()
            require(lines.size > 1 && lines.first() == "file\tsha256Lf\tfrom\tto") { "Expected a biome music selection TSV" }
            val seen = hashSetOf<Path>()
            val root = project.toAbsolutePath().normalize()
            lines.drop(1).mapIndexed { index, row ->
                val fields = row.split('\t')
                require(fields.size == 4) { "Expected four fields at line ${index + 2}" }
                val (path, sha, from, to) = fields
                require(path.matches(Regex("""src/(main|generated)/resources/data/[a-z0-9_.-]+/worldgen/biome/[a-z0-9_./-]+\.json""")) &&
                    path.split('/').none { it.isEmpty() || it == "." || it == ".." }) { "Not an owned biome path: $path" }
                val file = root.resolve(path)
                require(seen.add(file) && file.isRegularFile(NOFOLLOW_LINKS) &&
                    file.toRealPath() == root.toRealPath().resolve(path)) { "Missing, linked or duplicate biome: $path" }
                require(sha.matches(Regex("[a-f0-9]{64}")) && from != to &&
                    listOf(from, to).all { it.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) }) {
                    "Invalid sound identifiers or source hash for $path"
                }
                bind(file, sha, from, to)
            }.filterNotNull()
        } catch (problem: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Biome music selection refused: ${problem.message}"))
        }
        if (write) {
            if (edits.any { it.file.readText() != it.original }) {
                return PassResult(name, emptyList(), errors = listOf("Biome music input changed after validation"))
            }
            edits.forEach { it.file.writeText(it.result) }
        }
        return PassResult(name, edits.map { it.change })
    }

    private fun bind(file: Path, expected: String, from: String, to: String): Edit? {
        val before = file.readText()
        val root = Json.parseToJsonElement(before).jsonObject
        val effects = root.getValue("effects").jsonObject
        val music = effects.getValue("music").jsonObject
        val value = music.getValue("sound").jsonPrimitive
        require(value.isString && value.content in setOf(from, to)) { "Unexpected effects.music.sound in $file" }
        // Preserve whitespace, delay values, ordering and every other resource field.
        val token = requireNotNull(Regex(""""sound"\s*:\s*"(${Regex.escape(value.content)})"""")
            .findAll(before).singleOrNull()?.groups?.get(1)) { "Ambiguous sound literal in $file" }
        val original = before.replaceRange(token.range, from).replace("\r\n", "\n")
        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original.toByteArray()))
        require(digest == expected) { "Biome source hash changed: $file" }
        if (value.content == to) return null
        val after = before.replaceRange(token.range, to)
        val desired = JsonObject(root + ("effects" to JsonObject(effects +
            ("music" to JsonObject(music + ("sound" to JsonPrimitive(to)))))))
        require(Json.parseToJsonElement(after) == desired) { "Music edit escaped its field: $file" }
        return Edit(file, before, after, Change(file, 1 + before.take(token.range.first).count { it == '\n' },
            "Apply explicit biome music choice for effects.music.sound", from, to, Confidence.HIGH,
            "res-selected-biome-music"))
    }
}
