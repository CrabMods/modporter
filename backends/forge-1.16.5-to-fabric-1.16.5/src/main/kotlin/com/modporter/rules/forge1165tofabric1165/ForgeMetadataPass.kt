package com.modporter.rules.forge1165tofabric1165

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal data class ModMetadata(
    val id: String,
    val version: String,
    val license: String,
    val displayName: String?,
    val description: String?,
    val authors: String?,
    val credits: String?,
    val displayUrl: String?,
    val issueTrackerUrl: String?,
    val logoFile: String?,
    val clientDependencies: Boolean,
    val preservedComments: List<String>
)

/** Literal TOML subset with proven processResources expansion and verbatim comment preservation. */
internal object ForgeMetadataPass {
    private val MOD_ID_REGEX = Regex("""[a-z][a-z0-9_]{1,63}""")
    // One numeric Maven restriction. Omitted minor/patch components compare as zero.
    private val numeric = Regex("""(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){0,2}""")

    private fun includes(range: String, version: String): Boolean {
        fun parts(value: String): List<Int> {
            require(value.matches(numeric)) { "Unsupported numeric version" }
            return value.split('.').map { it.toInt() }
        }
        val source = parts(version)
        fun compare(bound: String): Int {
            val limit = parts(bound)
            for (index in 0..2) {
                val order = (source.getOrElse(index) { 0 }).compareTo(limit.getOrElse(index) { 0 })
                if (order != 0) return order
            }
            return 0
        }
        if (range.length < 3 || range.first() !in "[(" || range.last() !in "])") return false
        val bounds = range.substring(1, range.lastIndex).split(',')
        if (bounds.size == 1) return range.first() == '[' && range.last() == ']' && compare(bounds.single()) == 0
        if (bounds.size != 2 || bounds.all { it.isEmpty() }) return false
        val (lower, upper) = bounds
        if (lower.isEmpty() && range.first() != '(') return false
        if (lower.isNotEmpty() && compare(lower) < (if (range.first() == '[') 0 else 1)) return false
        // Forge MDKs use both "[36,]" and "[36,)" for an unbounded upper endpoint.
        return upper.isEmpty() || compare(upper) <= (if (range.last() == ']') 0 else -1)
    }

    private val KEY_EQ = Regex("""^([a-zA-Z][a-zA-Z0-9_]*)\s*=\s*(.*)$""")
    private val HEADER_TABLE = Regex("""^\[\[([a-zA-Z0-9_.-]+)]]$""")

    private fun stripComment(line: String, comments: MutableList<String>): String {
        var inDouble = false
        var inSingle = false
        var escaped = false
        for (i in line.indices) {
            val ch = line[i]
            when {
                escaped -> escaped = false
                inDouble && ch == '\\' -> escaped = true
                !inSingle && ch == '"' -> inDouble = !inDouble
                !inDouble && ch == '\'' -> inSingle = !inSingle
                !inDouble && !inSingle && ch == '#' -> {
                    val comment = line.substring(i)
                    comments.add(comment)
                    return line.substring(0, i).trim()
                }
            }
        }
        return line.trim()
    }

    private fun expandProven(raw: String, build: BuildPlan, allowJarVersion: Boolean): String {
        if ('$' !in raw) return raw
        val sb = StringBuilder()
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '$') {
                require(i + 1 < raw.length && raw[i + 1] == '{') { "Unsupported template syntax in mods.toml" }
                val close = raw.indexOf('}', i + 2)
                require(close > i + 2) { "Unclosed template placeholder in mods.toml" }
                val key = raw.substring(i + 2, close)
                val replacement = when (key) {
                    "file.jarVersion" -> {
                        require(allowJarVersion && build.jarVersionBound) {
                            "Unbound \${file.jarVersion} without proven jar/processResources version binding"
                        }
                        build.version
                    }
                    else -> requireNotNull(build.resourceExpansions[key]) {
                        "Unproven mods.toml template placeholder \${$key}"
                    }
                }
                sb.append(replacement)
                i = close + 1
            } else {
                sb.append(raw[i])
                i++
            }
        }
        require('$' !in sb) { "Nested template placeholder in mods.toml" }
        return sb.toString()
    }

    fun parse(text: String, build: BuildPlan): ModMetadata {
        val header = linkedMapOf<String, String>()
        val mod = linkedMapOf<String, String>()
        val dependencies = mutableListOf<MutableMap<String, String>>()
        val depSectionIds = mutableListOf<String>()
        val comments = mutableListOf<String>()

        var table: MutableMap<String, String> = header
        val rawLines = text.replace("\r\n", "\n").split('\n')
        var idx = 0
        while (idx < rawLines.size) {
            val rawLine = rawLines[idx]
            val trimmedRaw = rawLine.trim(' ', '\t')
            if (trimmedRaw.isEmpty()) {
                idx++
                continue
            }
            if (trimmedRaw.startsWith('#')) {
                comments.add(trimmedRaw)
                idx++
                continue
            }

            // Handle multiline triple-single-quoted strings ('''...''') before stripping comments inside them.
            val mEq = KEY_EQ.matchEntire(trimmedRaw)
            if (mEq != null && mEq.groupValues[2].startsWith("'''")) {
                val key = mEq.groupValues[1]
                val afterOpen = mEq.groupValues[2].removePrefix("'''")
                val body = StringBuilder()
                val closeSame = afterOpen.indexOf("'''")
                if (closeSame >= 0) {
                    body.append(afterOpen.substring(0, closeSame))
                    val tail = afterOpen.substring(closeSame + 3).trim()
                    if (tail.isNotEmpty()) {
                        require(tail.startsWith('#')) { "Unexpected trailing text after multiline string at line ${idx + 1}" }
                        comments.add(tail)
                    }
                } else {
                    if (afterOpen.isNotEmpty()) body.append(afterOpen).append('\n')
                    var closed = false
                    idx++
                    while (idx < rawLines.size) {
                        val next = rawLines[idx]
                        val closeIdx = next.indexOf("'''")
                        if (closeIdx >= 0) {
                            body.append(next.substring(0, closeIdx))
                            val tail = next.substring(closeIdx + 3).trim()
                            if (tail.isNotEmpty()) {
                                require(tail.startsWith('#')) { "Unexpected trailing text after multiline string at line ${idx + 1}" }
                                comments.add(tail)
                            }
                            closed = true
                            break
                        } else {
                            body.append(next).append('\n')
                            idx++
                        }
                    }
                    require(closed) { "Unclosed multiline string in mods.toml" }
                }
                require(key !in table) { "Duplicate TOML key $key" }
                table[key] = body.toString().trim()
                idx++
                continue
            }

            val line = stripComment(trimmedRaw, comments)
            if (line.isEmpty()) {
                idx++
                continue
            }
            val expandedLine = if (line.startsWith("[[") && line.endsWith("]]")) {
                expandProven(line, build, allowJarVersion = false)
            } else line

            val secMatch = HEADER_TABLE.matchEntire(expandedLine)
            when {
                secMatch != null && secMatch.groupValues[1] == "mods" && table === header -> table = mod
                secMatch != null && secMatch.groupValues[1].startsWith("dependencies.") && table !== header -> {
                    depSectionIds.add(secMatch.groupValues[1].removePrefix("dependencies."))
                    table = linkedMapOf()
                    dependencies.add(table)
                }
                else -> {
                    val eq = requireNotNull(KEY_EQ.matchEntire(line)) { "Unsupported mods.toml line ${idx + 1}" }
                    val key = eq.groupValues[1]
                    val rhs = eq.groupValues[2].trim()
                    val value = when {
                        rhs == "true" || rhs == "false" -> {
                            require(key == "mandatory") { "Unexpected boolean key $key" }
                            rhs
                        }
                        rhs.length >= 2 && rhs.startsWith('"') && rhs.endsWith('"') -> {
                            require(key != "mandatory") { "Expected boolean for mandatory" }
                            val inner = rhs.substring(1, rhs.length - 1)
                            require(inner.none { it == '"' || it == '\\' || it.isISOControl() }) {
                                "Unsupported string escape in mods.toml line ${idx + 1}"
                            }
                            inner
                        }
                        else -> error("Unsupported TOML value on line ${idx + 1}")
                    }
                    require(key !in table) { "Duplicate TOML key $key" }
                    table[key] = value
                }
            }
            idx++
        }

        val expandedHeader = header.mapValues { (_, v) -> expandProven(v, build, allowJarVersion = false) }
        val allowedHeaderKeys = setOf("modLoader", "loaderVersion", "license", "issueTrackerURL")
        require(expandedHeader.keys.all { it in allowedHeaderKeys } &&
            expandedHeader["modLoader"] == "javafml" &&
            build.forgeVersions.all { includes(expandedHeader.getValue("loaderVersion"), it) } &&
            expandedHeader["license"]?.isNotBlank() == true) {
            "Expected javafml 36 and explicit license"
        }

        val expandedMod = mod.mapValues { (k, v) -> expandProven(v, build, allowJarVersion = (k == "version")) }
        val modId = requireNotNull(expandedMod["modId"]) { "Missing modId in mods.toml" }
        require(modId.matches(MOD_ID_REGEX) && modId !in setOf("minecraft", "forge", "fabric", "fabricloader", "java")) {
            "Invalid modId $modId"
        }
        if (build.id != null) require(modId == build.id) { "Mismatched modId between build and mods.toml" }
        val allowedModKeys = setOf("modId", "version", "displayName", "description", "authors", "credits", "displayURL", "logoFile")
        require(expandedMod["version"] == build.version &&
            expandedMod.keys.all { it in allowedModKeys } &&
            expandedMod.values.none { it.isBlank() }) {
            "Expected one matching literal mod, version and supported metadata"
        }
        expandedMod["logoFile"]?.let { logo ->
            require(logo.matches(Regex("""[A-Za-z0-9_.-]+\.png"""))) { "Unsupported logoFile path $logo" }
        }

        require(depSectionIds.all { it == modId }) { "Dependency section targets foreign mod id" }
        val seen = mutableSetOf<String>()
        val sides = mutableSetOf<String>()
        for (dep in dependencies) {
            val expDep = dep.mapValues { (_, v) -> expandProven(v, build, allowJarVersion = false) }
            val id = expDep.getValue("modId")
            val side = expDep.getValue("side")
            require(seen.add(id) && expDep.keys == setOf("modId", "mandatory", "versionRange", "ordering", "side") &&
                expDep["mandatory"] == "true" && expDep["ordering"] == "NONE" &&
                side in setOf("BOTH", "CLIENT") &&
                when (id) {
                    "forge" -> build.forgeVersions.all { includes(expDep.getValue("versionRange"), it) }
                    "minecraft" -> includes(expDep.getValue("versionRange"), "1.16.5")
                    else -> false
                }) { "Unsupported dependency $id or constraint" }
            sides.add(side)
        }
        require(seen == setOf("forge", "minecraft")) { "Expected explicit Forge and Minecraft constraints" }
        require(sides.size == 1) { "Conflicting or mixed dependency sides in mods.toml" }

        return ModMetadata(
            id = modId,
            version = expandedMod.getValue("version"),
            license = expandedHeader.getValue("license"),
            displayName = expandedMod["displayName"],
            description = expandedMod["description"],
            authors = expandedMod["authors"],
            credits = expandedMod["credits"],
            displayUrl = expandedMod["displayURL"],
            issueTrackerUrl = expandedHeader["issueTrackerURL"],
            logoFile = expandedMod["logoFile"],
            clientDependencies = sides.single() == "CLIENT",
            preservedComments = comments
        )
    }

    fun render(mod: ModMetadata, result: JavaMigration.Result, hasServerData: Boolean): String {
        val main = result.main()
        val client = result.client()
        require(!mod.clientDependencies || (result.provenClientOnly() && !hasServerData)) {
            "Client-sided dependencies require client subscribers and no common initialization or server data"
        }
        require(main.isNotEmpty())
        fun strings(values: List<String>) = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }
        return buildJsonObject {
            put("schemaVersion", 1)
            put("id", mod.id)
            put("version", mod.version)
            put("license", mod.license)
            if (mod.clientDependencies) put("environment", "client")
            mod.displayName?.let { put("name", it) }
            mod.description?.let { put("description", it) }
            mod.authors?.let { put("authors", strings(listOf(it))) }
            mod.credits?.let { put("contributors", strings(listOf(it))) }
            if (mod.displayUrl != null || mod.issueTrackerUrl != null) {
                putJsonObject("contact") {
                    mod.displayUrl?.let { put("homepage", it) }
                    mod.issueTrackerUrl?.let { put("issues", it) }
                }
            }
            mod.logoFile?.let { put("icon", it) }
            putJsonObject("entrypoints") {
                put("main", strings(main))
                if (client.isNotEmpty()) put("client", strings(client))
            }
            putJsonObject("depends") {
                put("minecraft", "1.16.5")
                put("java", ">=8")
                put("fabricloader", ">=${ForgeGradlePass.LOADER}")
                put("fabric", ForgeGradlePass.FABRIC)
            }
            if (mod.preservedComments.isNotEmpty()) {
                putJsonObject("custom") {
                    put("modporter:source_comments", strings(mod.preservedComments))
                }
            }
        }.toString() + "\n"
    }
}
