package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ReportNote
import com.modporter.rules.forge1122to1165.StockResourceFiles.expect
import com.modporter.rules.forge1122to1165.StockResourceFiles.read
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Bind one literal client pack to its checked resources. Never advertise a partial resource migration. */
internal class Forge1122ProjectPackMetadataPass(
    private val mode: String,
    private val clients: StockClientArchives = StockClientArchives(
        System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
        System.getenv(Forge1122ProjectVariantsPass.OLD_CLIENT),
        System.getenv(Forge1122ProjectVariantsPass.NEW_CLIENT),
    ),
) : Forge1122ProjectResourcesPass() {
    override val name = "Forge 1.12.2 closed client pack metadata"
    override val order = 112
    override val scopes = listOf(Scope(RULE, "src/main/resources/pack.mcmeta", ::prepare))

    private fun prepare(module: Path): Plan {
        require(mode == "closed") { "Set $ENV to closed for client pack metadata" }
        val root = module.toRealPath().resolve("src/main/resources")
        val path = root.resolve("pack.mcmeta")
        val before = read(path)
        val after = LiteralPackMetadata.migrate(before)
        val updated = !before.contentEquals(after)
        val changes = if (!updated) emptyList() else listOf(Change(path, 1,
            "Bind the client pack format to the selected target resource reader", "3", "6", Confidence.HIGH, RULE))
        val initial = members(root)
        val sounds = ClientSoundAssets.capture(root, initial)
        val items = InventoryModelBindings.capture(root, initial, clients,
            System.getenv(Forge1122ProjectStockTexturesPass.ART_ENV))
        val note = ReportNote("Client pack metadata", "Literal description retained. Format is checked against " +
            "the selected client resource root, not generated resources, data packs, load order or rendering." +
            items.summary + sounds.summary)
        val sprites = linkedMapOf<Path, ByteArray>()

        fun check(roles: List<Assets>, installed: Boolean) {
            val expected = linkedSetOf(path)
            val required = linkedSetOf<Path>()
            for (role in roles) {
                require(role.inputs.all(expected::add)) { "Overlapping client asset owners" }
                if (installed) require(role.additions.all(expected::add)) { "Overlapping new client assets" }
                required.addAll(role.localSprites)
            }
            items.include(expected, required)
            sounds.include(expected)
            require(expected.size > 1) { "No selected resource reader covers the client pack" }
            require(required.all(expected::add) && required.size <= 2048) { "Invalid sprite ownership" }
            val found = members(root)
            // Metadata is owned only through a referenced PNG. A loose sidecar,
            // a late insertion or a disappearing pair must not be silently admitted.
            val companions = linkedMapOf<Path, Path>()
            for (file in required) {
                val metadata = file.resolveSibling(file.fileName.toString() + ".mcmeta")
                if (metadata in found) {
                    require(expected.add(metadata)) { "Overlapping animation owners" }
                    companions[file] = metadata
                }
            }
            require(found == expected) {
                val extra = (found - expected).firstOrNull()
                if (extra != null) "No selected reader covers client pack member: " + root.relativize(extra)
                else "Missing client resource: " + root.relativize((expected - found).first())
            }
            if (installed) {
                require(sprites.keys == required + companions.values) { "Local sprite set changed" }
                sprites.forEach(::expect)
            } else {
                var remaining = 16 * 1024 * 1024
                var decoded = 64 * 1024 * 1024
                for (file in required) {
                    val bytes = read(file)
                    val metadata = companions[file]?.let { path -> read(path).also { sprites[path] = it } }
                    remaining -= bytes.size + (metadata?.size ?: 0)
                    require(remaining >= 0) { "Local sprite cohort exceeds budget" }
                    try {
                        decoded -= ClientSprite.verify(bytes, metadata, decoded)
                    } catch (e: Exception) {
                        throw IllegalArgumentException(root.relativize(file).toString() + ": " +
                            (e.message ?: "Invalid client sprite"), e)
                    }
                    sprites[file] = bytes
                }
            }
        }

        return Plan(changes, note, { installed, _ ->
            clients.verify()
            expect(path, if (installed) after else before)
        }, { finish ->
            StockResourceFiles.install("Client pack metadata", mapOf(path to before), mapOf(path to after), finish)
        }, checkPack = ::check)
    }

    private fun members(root: Path): Set<Path> {
        val found = linkedSetOf<Path>()
        Files.walk(root, 24).use { stream ->
            var count = 0
            stream.forEach { file ->
                require(++count <= 8192 && root.relativize(file).nameCount < 24 &&
                    !Files.isSymbolicLink(file) && file.toRealPath() == file) { "Unsafe client pack member: $file" }
                if (!Files.isDirectory(file, NOFOLLOW_LINKS)) {
                    require(Files.isRegularFile(file, NOFOLLOW_LINKS) && found.add(file)) {
                        "Unsupported client pack member: " + root.relativize(file)
                    }
                }
            }
        }
        return found
    }

    companion object {
        const val ENV = "MODPORTER_FORGE1122_PACK_METADATA"
        const val RULE = "forge1122-1165.closed-pack-metadata"
    }
}

/** A deliberately small JSON grammar. Replace the single numeric span, not description or comment text. */
internal object LiteralPackMetadata {
    fun migrate(bytes: ByteArray): ByteArray {
        require(bytes.size in 1..65536) { "Unexpected pack metadata size" }
        val s = bytes.decodeToString(throwOnInvalidSequence = true)
        var i = 0
        fun peek(): Char? {
            while (i < s.length && s[i] in " \n\t\r") i++
            return s.getOrNull(i)
        }
        fun take(c: Char) {
            require(peek() == c) { "Expected literal pack metadata at $i" }
            i++
        }
        fun literal(): String {
            take('"')
            val start = i
            while (i < s.length && s[i] != '"') {
                require(s[i] >= ' ' && s[i] != '\\') { "Escaped or control characters in pack metadata" }
                i++
            }
            val value = s.substring(start, i)
            take('"')
            return value
        }
        take('{')
        require(literal() == "pack") { "Expected a single pack section" }
        take(':')
        take('{')
        val fields = mutableSetOf<String>()
        var at = -1
        do {
            if (fields.isNotEmpty()) take(',')
            val key = literal()
            require(fields.add(key)) { "Duplicate pack field: $key" }
            take(':')
            when (key) {
                "pack_format" -> {
                    val c = peek()
                    require(c == '3' || c == '6') { "Expected literal client pack format 3 or 6" }
                    at = i++
                }
                "description", "_comment" -> {
                    val text = literal()
                    require(text.isNotBlank() && '$' !in text && !Regex("@[A-Za-z0-9_.-]+@").containsMatchIn(text)) {
                        "Expected literal metadata without build substitutions"
                    }
                }
                else -> error("Unhandled client pack field: $key")
            }
        } while (peek() != '}')
        take('}')
        take('}')
        require(peek() == null && at >= 0 && "description" in fields) { "Incomplete or trailing pack metadata" }
        return s.replaceRange(at, at + 1, "6").encodeToByteArray()
    }
}
