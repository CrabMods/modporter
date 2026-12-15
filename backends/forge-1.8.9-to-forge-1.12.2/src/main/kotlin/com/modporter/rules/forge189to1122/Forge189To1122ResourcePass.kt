package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Normalizes 1.8.9 assets/metadata to 1.12.2 requirements (lowercase asset paths, en_us.lang, pack_format 3, mcmod.info). */
internal class Forge189To1122ResourcePass : ProjectScopedPass {
    override val name = "Forge 1.8.9 -> 1.12.2 Resource & Metadata Migration"
    override val order = 114

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    // In a 1.12.2 blockstate, the model key resolves under models/block/.
    // The built-in entity renderer is an item model parent instead.
    private fun entityInventory(json: String): Boolean {
        if ("builtin/entity" !in json) return false
        val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return false
        if (root["forge_marker"] != JsonPrimitive(1) || "defaults" in root) return false
        val inventory = (root["variants"] as? JsonObject)?.get("inventory") ?: return false
        val entry = if (inventory is JsonArray) inventory.singleOrNull() else inventory
        return entry is JsonObject && entry.size == 1 && entry["model"] == JsonPrimitive("builtin/entity")
    }

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val roots = Forge189JavaLayout.resourceRoots(project)
        val moves = loadClassMoves()

        val itemModels = mutableSetOf<String>()
        val entityModels = linkedMapOf<String, Path>()
        for (root in roots) {
            // 1. mcmod.info version and lowercase modid update
            val mcmod = root.resolve("mcmod.info")
            if (Files.isRegularFile(mcmod)) {
                val before = Files.readString(mcmod)
                var after = before.replace(Regex("""("mcversion"\s*:\s*")1\.8\.9(")"""), "${'$'}11.12.2${'$'}2")
                after = Regex("""("modid"\s*:\s*")([^"]+)(")""").replace(after) { m ->
                    "${m.groupValues[1]}${m.groupValues[2].lowercase()}${m.groupValues[3]}"
                }
                if (after != before) {
                    changes += Change(project.relativize(mcmod), 1, "Update mcmod.info mcversion to 1.12.2 and lowercase modid", "1.8.9 / mixed-case modid", "1.12.2 / lowercase modid",
                        Confidence.HIGH, "forge189-1122-mcmod-info")
                    if (apply) Files.writeString(mcmod, after, StandardCharsets.UTF_8)
                }
            }

            // 2. pack.mcmeta pack_format 3
            val assetsDir = root.resolve("assets")
            val mcmeta = root.resolve("pack.mcmeta")
            if (Files.isRegularFile(mcmeta)) {
                val before = Files.readString(mcmeta)
                val after = before.replace(Regex("""("pack_format"\s*:\s*)[12]\b"""), "${'$'}13")
                if (after != before) {
                    changes += Change(project.relativize(mcmeta), 1, "Update pack_format to 3 for 1.12.2 resources", "1/2", "3",
                        Confidence.HIGH, "forge189-1122-pack-mcmeta")
                    if (apply) Files.writeString(mcmeta, after, StandardCharsets.UTF_8)
                }
            } else if (Files.isDirectory(assetsDir)) {
                changes += Change(project.relativize(mcmeta), 1, "Create pack.mcmeta with pack_format 3 for 1.12.2 resources", "", "3",
                    Confidence.HIGH, "forge189-1122-pack-mcmeta")
                if (apply) {
                    Files.writeString(
                        mcmeta,
                        """
                        {
                          "pack": {
                            "pack_format": 3,
                            "description": "Mod resources"
                          }
                        }
                        """.trimIndent() + "\n",
                        StandardCharsets.UTF_8
                    )
                }
            }

            // 3. Lowercase asset files & JSON asset references under assets/
            if (Files.isDirectory(assetsDir)) {
                val allFiles = Files.walk(assetsDir).use { s -> s.filter { Files.isRegularFile(it) }.sorted().toList() }
                for (file in allFiles) {
                    val relToAssets = assetsDir.relativize(file)
                    val loweredRel = relToAssets.toString().replace('\\', '/').lowercase()
                    val targetFile = assetsDir.resolve(loweredRel)
                    if ("/models/item/" in loweredRel) itemModels += loweredRel
                    if (file.fileName.toString().endsWith(".json")) {
                        val beforeJson = Files.readString(file)
                        var afterJson = normalizeLenientJson(beforeJson)
                        if (afterJson != beforeJson) {
                            changes += Change(project.relativize(file), 1, "Normalize 1.8.9 lenient JSON syntax to strict JSON for 1.12.2",
                                "lenient JSON", "strict JSON", Confidence.HIGH, "forge189-1122-json-strict")
                        }
                        val lowercasedJson = lowercaseJsonAssetRefs(afterJson)
                        if (lowercasedJson != afterJson) {
                            changes += Change(project.relativize(file), 1, "Lowercase asset path references in model/blockstate JSON",
                                "", loweredRel, Confidence.HIGH, "forge189-1122-json-asset-case")
                            afterJson = lowercasedJson
                        }
                        if (relToAssets.nameCount >= 3 && relToAssets.getName(1).toString().equals("models", ignoreCase = true)) {
                            val rewrittenParents = rewriteVanillaModelParents(afterJson)
                            if (rewrittenParents != afterJson) {
                                changes += Change(project.relativize(file), 1, "Rewrite 1.8.9 vanilla model parent references to 1.12.2 names",
                                    "1.8.9 vanilla parent", "1.12.2 vanilla parent", Confidence.HIGH, "forge189-1122-vanilla-model-parent")
                                afterJson = rewrittenParents
                            }
                        }
                        if (relToAssets.nameCount == 2 && relToAssets.getName(1).toString().equals("sounds.json", ignoreCase = true)) {
                            val ns = relToAssets.getName(0).toString().lowercase()
                            val qualifiedJson = qualifySoundsJsonPaths(afterJson, ns)
                            if (qualifiedJson != afterJson) {
                                changes += Change(project.relativize(file), 1, "Qualify bare sound paths with $ns namespace in sounds.json",
                                    "bare sound paths", "$ns:<sound>", Confidence.HIGH, "forge189-1122-sounds-json-namespace")
                                afterJson = qualifiedJson
                            }
                        }
                        if (relToAssets.nameCount >= 3 && relToAssets.getName(1).toString().equals("blockstates", ignoreCase = true)) {
                            if (entityInventory(afterJson)) {
                                val item = loweredRel.replaceFirst("/blockstates/", "/models/item/")
                                entityModels.putIfAbsent(item, assetsDir.resolve(item))
                            }
                            val sanitizedBlockstate = sanitizeBlockstateJsonKeys(afterJson)
                            if (sanitizedBlockstate != afterJson) {
                                changes += Change(project.relativize(file), 1, "Sanitize blockstate property/variant names for 1.12.2",
                                    "", loweredRel, Confidence.HIGH, "forge189-1122-blockstate-property-name")
                                afterJson = sanitizedBlockstate
                            }
                        }
                        if (afterJson != beforeJson && apply) {
                            Files.writeString(file, afterJson, StandardCharsets.UTF_8)
                        }
                    }
                    if (relToAssets.toString().replace('\\', '/') != loweredRel) {
                        changes += Change(project.relativize(file), 1, "Lowercase resource file path for 1.12.2 pack_format 3",
                            relToAssets.toString().replace('\\', '/'), loweredRel, Confidence.HIGH, "forge189-1122-lowercase-asset")
                        if (apply) {
                            Files.createDirectories(targetFile.parent)
                            if (!Files.exists(targetFile) || Files.isSameFile(file, targetFile)) {
                                // Windows case-only rename goes through temp file
                                val temp = Files.createTempFile(targetFile.parent, "modporter-rename-", ".tmp")
                                Files.move(file, temp, StandardCopyOption.REPLACE_EXISTING)
                                Files.move(temp, targetFile, StandardCopyOption.REPLACE_EXISTING)
                            }
                        }
                    }
                }
                if (apply) {
                    pruneEmptyDirectories(assetsDir)
                    lowercaseDirectories(assetsDir)
                }
            }

            // 4. Existing Forge AT config class-move updates (both root-level and META-INF *_at.cfg)
            val atDirs = listOf(root, root.resolve("META-INF")).filter { Files.isDirectory(it) }
            for (atDir in atDirs) {
                Files.list(atDir).use { list ->
                    list.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith("_at.cfg") }.forEach { atFile ->
                        val before = Files.readString(atFile)
                        val after = rewriteAtFile(before, moves)
                        if (after != before) {
                            changes += Change(project.relativize(atFile), 1, "Relocate 1.8.9 class names in Access Transformer",
                                "1.8.9 classes", "1.12.2 classes", Confidence.HIGH, "forge189-1122-at-relocate")
                            if (apply) Files.writeString(atFile, after, StandardCharsets.UTF_8)
                        }
                    }
                }
            }

            // 5. Strip obsolete 1.8.x DepLoader manifests so ported 1.12.2 JARs do not download legacy 1.8.x libs at startup
            for (depName in listOf("dependencies.info", "dependancies.info")) {
                val depFile = root.resolve(depName)
                if (Files.isRegularFile(depFile)) {
                    val content = Files.readString(depFile).trim()
                    val lower = content.lowercase()
                    if ((content.startsWith("{") || content.startsWith("[")) && ".jar" in lower && "1.8" in lower) {
                        changes += Change(project.relativize(depFile), 1, "Remove obsolete 1.8.x DepLoader manifest",
                            depName, "", Confidence.HIGH, "forge189-1122-legacy-deploader")
                        if (apply) Files.deleteIfExists(depFile)
                    }
                }
            }
        }
        for ((resource, output) in entityModels) {
            if (resource in itemModels || Files.exists(output)) continue
            val model = """{"parent":"builtin/entity"}"""
            changes += Change(project.relativize(output), 1, "Preserve a built-in entity inventory renderer",
                "", model, Confidence.HIGH, "forge189-1122-inventory-entity-parent")
            if (apply) {
                Files.createDirectories(output.parent)
                Files.writeString(output, model + "\n", StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW)
            }
        }
        return PassResult(name, changes)
    }

    private fun normalizeLenientJson(json: String): String {
        val len = json.length
        val sb = StringBuilder(len + 32)
        var i = 0
        var changed = false

        fun skipWsAndComments(startIdx: Int): Int {
            var k = startIdx
            while (k < len) {
                val ch = json[k]
                if (ch.isWhitespace()) {
                    k++
                } else if (ch == '/' && k + 1 < len && json[k + 1] == '/') {
                    k += 2
                    while (k < len && json[k] != '\n' && json[k] != '\r') k++
                } else if (ch == '/' && k + 1 < len && json[k + 1] == '*') {
                    k += 2
                    while (k + 1 < len && !(json[k] == '*' && json[k + 1] == '/')) k++
                    k = if (k + 1 < len) k + 2 else len
                } else {
                    break
                }
            }
            return k
        }

        while (i < len) {
            val c = json[i]
            when {
                c == '"' -> {
                    val start = i
                    i++
                    while (i < len) {
                        val sc = json[i]
                        if (sc == '\\' && i + 1 < len) {
                            i += 2
                        } else if (sc == '"') {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                    sb.append(json, start, i)
                }
                c == '/' && i + 1 < len && json[i + 1] == '/' -> {
                    changed = true
                    i += 2
                    while (i < len && json[i] != '\n' && json[i] != '\r') i++
                }
                c == '/' && i + 1 < len && json[i + 1] == '*' -> {
                    changed = true
                    i += 2
                    while (i + 1 < len && !(json[i] == '*' && json[i + 1] == '/')) i++
                    i = if (i + 1 < len) i + 2 else len
                }
                c == ',' -> {
                    val nextNonWs = skipWsAndComments(i + 1)
                    if (nextNonWs < len && (json[nextNonWs] == '}' || json[nextNonWs] == ']')) {
                        changed = true
                        i++
                    } else {
                        sb.append(c)
                        i++
                    }
                }
                (c in '0'..'9') || (c == '-' && i + 1 < len && json[i + 1] in '0'..'9') -> {
                    val start = i
                    if (c == '-') i++
                    while (i < len && json[i] in '0'..'9') i++
                    if (i < len && json[i] == '.') {
                        i++
                        while (i < len && json[i] in '0'..'9') i++
                    }
                    if (i < len && (json[i] == 'e' || json[i] == 'E')) {
                        i++
                        if (i < len && (json[i] == '+' || json[i] == '-')) i++
                        while (i < len && json[i] in '0'..'9') i++
                    }
                    sb.append(json, start, i)
                }
                (c in 'A'..'Z') || (c in 'a'..'z') || c == '_' -> {
                    fun isIdentChar(ch: Char) =
                        (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') || ch == '_' || ch == '.' || ch == '/' || ch == '-'
                    val start = i
                    i++
                    while (i < len) {
                        val bc = json[i]
                        if (isIdentChar(bc) || (bc == ':' && i + 1 < len && isIdentChar(json[i + 1]))) {
                            i++
                        } else {
                            break
                        }
                    }
                    val word = json.substring(start, i)
                    if (word == "true" || word == "false" || word == "null") {
                        sb.append(word)
                    } else {
                        sb.append('"').append(word).append('"')
                        changed = true
                    }
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return if (changed) sb.toString() else json
    }

    private fun rewriteVanillaModelParents(json: String): String =
        Regex("""("parent"\s*:\s*"(?:minecraft:)?)block/tallgrass(")""").replace(json, "${'$'}1block/tall_grass${'$'}2")

    private fun lowercaseJsonAssetRefs(json: String): String =
        Regex(""""([A-Za-z0-9_.-]+:(?!//)[A-Za-z0-9_./-]+)"""").replace(json) { m ->
            "\"" + m.groupValues[1].lowercase() + "\""
        }

    /** Prefixes bare sound paths inside assets/<namespace>/sounds.json `"sounds": [...]` arrays with `<namespace>:`. */
    private fun qualifySoundsJsonPaths(json: String, namespace: String): String {
        val sb = StringBuilder(json.length + 128)
        var i = 0
        var braceDepth = 0
        var bracketDepth = 0
        var inSoundsArray = false
        var soundsArrayDepth = 0
        var lastKey: String? = null
        var expectingValue = false

        while (i < json.length) {
            val c = json[i]
            if (c == '"') {
                val start = i
                i++
                val content = StringBuilder()
                while (i < json.length) {
                    val sc = json[i]
                    if (sc == '\\' && i + 1 < json.length) {
                        content.append(sc).append(json[i + 1])
                        i += 2
                    } else if (sc == '"') {
                        i++
                        break
                    } else {
                        content.append(sc)
                        i++
                    }
                }
                val rawValue = content.toString()
                var j = i
                while (j < json.length && json[j].isWhitespace()) j++
                val isKey = j < json.length && json[j] == ':'

                val shouldQualify = inSoundsArray && !isKey && rawValue.isNotEmpty() && ':' !in rawValue &&
                    ((bracketDepth == soundsArrayDepth && !expectingValue) ||
                        (bracketDepth == soundsArrayDepth && expectingValue && lastKey == "name"))

                if (shouldQualify) {
                    sb.append('"').append(namespace).append(':').append(rawValue.lowercase()).append('"')
                } else {
                    sb.append(json, start, i)
                }

                if (isKey) {
                    lastKey = rawValue
                    expectingValue = false
                } else {
                    expectingValue = false
                }
                continue
            }

            when (c) {
                '{' -> {
                    braceDepth++
                    expectingValue = false
                    lastKey = null
                }
                '}' -> {
                    if (braceDepth > 0) braceDepth--
                    expectingValue = false
                    lastKey = null
                }
                '[' -> {
                    bracketDepth++
                    if (!inSoundsArray && expectingValue && lastKey == "sounds") {
                        inSoundsArray = true
                        soundsArrayDepth = bracketDepth
                    }
                    expectingValue = false
                }
                ']' -> {
                    if (inSoundsArray && bracketDepth == soundsArrayDepth) {
                        inSoundsArray = false
                    }
                    if (bracketDepth > 0) bracketDepth--
                    expectingValue = false
                }
                ':' -> expectingValue = true
                ',' -> {
                    expectingValue = false
                    lastKey = null
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun sanitizeStateName(raw: String): String =
        raw.lowercase(java.util.Locale.ENGLISH).replace(Regex("[^a-z0-9_]"), "_")

    /** Sanitizes blockstate variant property names and values to match 1.12.2 `^[a-z0-9_]+$`. */
    private fun sanitizeBlockstateJsonKeys(json: String): String {
        val modelKeys = setOf(
            "model", "textures", "x", "y", "z", "uvlock", "transform",
            "submodel", "custom", "smooth_lighting", "gui3d", "weight",
            "ambientocclusion", "elements", "display"
        )
        val sb = StringBuilder(json.length)
        var i = 0
        var braceDepth = 0
        var bracketDepth = 0
        var inVariants = false
        var variantsDepth = 0
        var lastKey: String? = null
        var expectingValue = false

        while (i < json.length) {
            val c = json[i]
            if (c == '"') {
                val start = i
                i++
                val content = StringBuilder()
                while (i < json.length) {
                    val sc = json[i]
                    if (sc == '\\' && i + 1 < json.length) {
                        content.append(sc).append(json[i + 1])
                        i += 2
                    } else if (sc == '"') {
                        i++
                        break
                    } else {
                        content.append(sc)
                        i++
                    }
                }
                val rawValue = content.toString()
                var j = i
                while (j < json.length && json[j].isWhitespace()) j++
                val isKey = j < json.length && json[j] == ':'

                val replacementKey = if (isKey && inVariants && bracketDepth == 0) {
                    when (braceDepth) {
                        2 -> if ('=' in rawValue) {
                            rawValue.split(',').joinToString(",") { part ->
                                val eq = part.indexOf('=')
                                if (eq >= 0) "${sanitizeStateName(part.substring(0, eq))}=${sanitizeStateName(part.substring(eq + 1))}"
                                else sanitizeStateName(part)
                            }
                        } else if (rawValue !in setOf("normal", "inventory")) {
                            sanitizeStateName(rawValue)
                        } else null
                        3 -> if (rawValue !in modelKeys) sanitizeStateName(rawValue) else null
                        else -> null
                    }
                } else null

                if (replacementKey != null && replacementKey != rawValue) {
                    sb.append('"').append(replacementKey).append('"')
                } else {
                    sb.append(json, start, i)
                }

                if (isKey) {
                    lastKey = rawValue
                    expectingValue = false
                } else {
                    expectingValue = false
                }
                continue
            }

            when (c) {
                '{' -> {
                    braceDepth++
                    if (!inVariants && braceDepth == 2 && expectingValue && lastKey == "variants") {
                        inVariants = true
                        variantsDepth = braceDepth
                    }
                    expectingValue = false
                    lastKey = null
                }
                '}' -> {
                    if (inVariants && braceDepth == variantsDepth) {
                        inVariants = false
                    }
                    if (braceDepth > 0) braceDepth--
                    expectingValue = false
                    lastKey = null
                }
                '[' -> {
                    bracketDepth++
                    expectingValue = false
                }
                ']' -> {
                    if (bracketDepth > 0) bracketDepth--
                    expectingValue = false
                }
                ':' -> expectingValue = true
                ',' -> {
                    expectingValue = false
                    lastKey = null
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun rewriteAtFile(text: String, moves: Map<String, String>): String =
        text.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) line
            else {
                val parts = line.split(Regex("\\s+"), limit = 3)
                if (parts.size >= 2) {
                    val mapped = moves[parts[1]] ?: parts[1]
                    var out = if (mapped != parts[1]) line.replaceFirst(parts[1], mapped) else line
                    if (parts.size == 3) {
                        val remappedRest = Regex("""L([^;]+);""").replace(parts[2]) { m ->
                            val binary = m.groupValues[1].replace('/', '.')
                            val movedBinary = moves[binary] ?: binary
                            "L" + movedBinary.replace('.', '/') + ";"
                        }
                        if (remappedRest != parts[2]) {
                            val idx = out.indexOf(parts[2])
                            if (idx >= 0) {
                                out = out.substring(0, idx) + remappedRest + out.substring(idx + parts[2].length)
                            }
                        }
                    }
                    out
                } else line
            }
        }

    private fun pruneEmptyDirectories(root: Path) {
        val dirs = Files.walk(root).use { s -> s.filter { Files.isDirectory(it) }.sorted(Comparator.reverseOrder()).toList() }
        for (dir in dirs) {
            if (dir != root && Files.list(dir).use { !it.findFirst().isPresent }) {
                Files.deleteIfExists(dir)
            }
        }
    }

    private fun lowercaseDirectories(assetsRoot: Path) {
        val dirs = Files.walk(assetsRoot).use { s ->
            s.filter { Files.isDirectory(it) && it != assetsRoot }
                .sorted(compareByDescending<Path> { it.nameCount }.thenByDescending { it.toString() })
                .toList()
        }
        for (dir in dirs) {
            if (!Files.exists(dir)) continue
            val name = dir.fileName.toString()
            val lowered = name.lowercase(java.util.Locale.ENGLISH)
            if (name == lowered) continue
            val target = dir.parent.resolve(lowered)
            if (!Files.exists(target) || Files.isSameFile(dir, target)) {
                val temp = dir.parent.resolve("modporter-dir-rename-${java.util.UUID.randomUUID()}")
                Files.move(dir, temp)
                Files.move(temp, target)
            } else {
                val files = Files.walk(dir).use { s -> s.filter { Files.isRegularFile(it) }.toList() }
                for (f in files) {
                    val dst = target.resolve(dir.relativize(f))
                    Files.createDirectories(dst.parent)
                    if (!Files.exists(dst)) {
                        Files.move(f, dst)
                    }
                }
                pruneEmptyDirectories(dir)
                if (Files.isDirectory(dir) && Files.list(dir).use { !it.findFirst().isPresent }) {
                    Files.deleteIfExists(dir)
                }
            }
        }
    }

    private fun loadClassMoves(): Map<String, String> {
        val text = Forge189To1122ResourcePass::class.java
            .getResourceAsStream("/routes/forge189to1122/forge189-1122-class-moves.tsv")
            ?.use { String(it.readAllBytes(), StandardCharsets.UTF_8) } ?: return emptyMap()
        return text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { val p = it.split('\t'); p[0] to p[1] }
    }
}
