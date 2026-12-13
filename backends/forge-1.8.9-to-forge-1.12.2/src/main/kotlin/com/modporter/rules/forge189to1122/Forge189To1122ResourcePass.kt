package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Normalizes 1.8.9 assets/metadata to 1.12.2 requirements (lowercase asset paths, en_us.lang, pack_format 3, mcmod.info). */
internal class Forge189To1122ResourcePass : ProjectScopedPass {
    override val name = "Forge 1.8.9 -> 1.12.2 Resource & Metadata Migration"
    override val order = 114

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val roots = Forge189JavaLayout.resourceRoots(project)
        val moves = loadClassMoves()

        for (root in roots) {
            // 1. mcmod.info version update
            val mcmod = root.resolve("mcmod.info")
            if (Files.isRegularFile(mcmod)) {
                val before = Files.readString(mcmod)
                val after = before.replace(Regex("""("mcversion"\s*:\s*")1\.8\.9(")"""), "${'$'}11.12.2${'$'}2")
                if (after != before) {
                    changes += Change(project.relativize(mcmod), 1, "Update mcmod.info mcversion to 1.12.2", "1.8.9", "1.12.2",
                        Confidence.HIGH, "forge189-1122-mcmod-info")
                    if (apply) Files.writeString(mcmod, after, StandardCharsets.UTF_8)
                }
            }

            // 2. pack.mcmeta pack_format 3
            val mcmeta = root.resolve("pack.mcmeta")
            if (Files.isRegularFile(mcmeta)) {
                val before = Files.readString(mcmeta)
                val after = before.replace(Regex("""("pack_format"\s*:\s*)[12]\b"""), "${'$'}13")
                if (after != before) {
                    changes += Change(project.relativize(mcmeta), 1, "Update pack_format to 3 for 1.12.2 resources", "1/2", "3",
                        Confidence.HIGH, "forge189-1122-pack-mcmeta")
                    if (apply) Files.writeString(mcmeta, after, StandardCharsets.UTF_8)
                }
            }

            // 3. Lowercase asset files & JSON asset references under assets/
            val assetsDir = root.resolve("assets")
            if (Files.isDirectory(assetsDir)) {
                val allFiles = Files.walk(assetsDir).use { s -> s.filter { Files.isRegularFile(it) }.sorted().toList() }
                for (file in allFiles) {
                    val relToAssets = assetsDir.relativize(file)
                    val loweredRel = relToAssets.toString().replace('\\', '/').lowercase()
                    val targetFile = assetsDir.resolve(loweredRel)
                    if (file.fileName.toString().endsWith(".json")) {
                        val beforeJson = Files.readString(file)
                        var afterJson = lowercaseJsonAssetRefs(beforeJson)
                        if (afterJson != beforeJson) {
                            changes += Change(project.relativize(file), 1, "Lowercase asset path references in model/blockstate JSON",
                                "", loweredRel, Confidence.HIGH, "forge189-1122-json-asset-case")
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
                if (apply) pruneEmptyDirectories(assetsDir)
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
        }
        return PassResult(name, changes)
    }

    private fun lowercaseJsonAssetRefs(json: String): String =
        Regex(""""([a-z0-9_.-]+:[A-Za-z0-9_./-]+)"""").replace(json) { m ->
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

    private fun loadClassMoves(): Map<String, String> {
        val text = Forge189To1122ResourcePass::class.java
            .getResourceAsStream("/routes/forge189to1122/forge189-1122-class-moves.tsv")
            ?.use { String(it.readAllBytes(), StandardCharsets.UTF_8) } ?: return emptyMap()
        return text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { val p = it.split('\t'); p[0] to p[1] }
    }
}
