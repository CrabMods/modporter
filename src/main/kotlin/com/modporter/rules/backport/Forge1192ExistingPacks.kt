package com.modporter.rules.backport

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * A nested generated resource directory is not a standalone pack. Forge 43 reads
 * its missing pack.mcmeta twice when given --existing, once per pack type.
 * Use the already merged mod file only for a proven single, unfiltered source set.
 * This recognizes a declarative Groovy subset; it never evaluates the user's build.
 */
internal object Forge1192ExistingPacks {
    private const val MAIN = "src/main/resources"
    private const val GENERATED = "src/generated/resources"
    private val modName = Regex("[a-z][a-z0-9_]{1,63}")
    private val property = Regex("""([A-Za-z][A-Za-z0-9_.-]*)[ \t]*=[ \t]*(.*)""")
    private val archive = Regex("""archivesBaseName\s*=\s*(.+)""")
    private val runHead = Regex("""args\s+['"]--mod['"]\s*,\s*([^,]+?)\s*,\s*['"]--all['"]\s*,""")
    private val fileArg = Regex("""(['"])(--existing|--output)\1\s*,\s*('"'[ \t]*\+[ \t]*)?((?:project\.)?file\((['"])(src/(?:main|generated)/resources)/?\5\))([ \t]*\+[ \t]*'"')?(,?)""")
    fun plan(root: Path, script: String, props: String, offset: Int): Triple<IntRange, String, String>? {
        if ("--existing" !in script || GENERATED !in script) return null
        val existing = Regex("""['"]--existing['"]""")
        if (script.lineSequence().none { !it.trimStart().startsWith("//") && existing.containsMatchIn(it) }) return null
        val tree = Forge1192GroovyLayout.validated(script, offset)
        val key = identity(props)
        val id = key.second
        val sets = tree.one("sourceSets.main.resources")
        sets.only()
        require(sets.lines.singleOrNull()?.text?.matches(Regex("""srcDir\s+(['"])src/generated/resources/?\1""")) == true)
        val mc = tree.one("minecraft")
        mc.only("runs")
        require(mc.lines.all { it.shape == "copyIdeResources = true" ||
            it.shape.matches(Regex("""mappings channel: project\.[a-zA-Z_]+, version: project\.[a-zA-Z_]+""")) })
        val runs = mc.one("runs")
        runs.only("client", "server", "gameTestServer", "data")
        require(runs.lines.isEmpty())
        val data = runs.one("data")
        for (run in runs.children) {
            run.only("mods")
            val mods = run.one("mods")
            val source = requireNotNull(mods.children.singleOrNull())
            require(mods.lines.isEmpty() && modName.matches(source.head) && source.children.isEmpty())
            require(source.lines.map { it.text } == listOf("source sourceSets.main"))
            if (run == data) require(source.head == id) { "Different data source owner" }
            else require(run.lines.all { Forge1192GroovyLayout.runSetting(it, key.first) })
        }
        val argsAt = data.lines.indexOfFirst { !Forge1192GroovyLayout.runSetting(it, key.first) }
        require(argsAt >= 0 && data.lines.size - argsAt <= 7)
        val arg = data.lines.drop(argsAt)
        // The layout reader separates nested closures from lines. Only join
        // physical comma continuations, not unrelated code on either side.
        for ((a, b) in arg.zipWithNext()) {
            require(a.text.endsWith(',') &&
                script.substring(a.start + a.text.length, b.start).matches(Regex("""[ \t]*\r?\n[ \t]*""")))
        }
        val call = arg.joinToString(" ") { it.text }
        val head = requireNotNull(runHead.matchAt(call, 0))
        val selected = head.groupValues[1]
        val assign = tree.lines.mapNotNull { archive.matchEntire(it.text)?.groupValues?.get(1) }
        require(assign.size <= 1)
        val owners = setOf(key.first, "project." + key.first, "\"\${" + key.first + "}\"", "'$id'", "\"$id\"")
        if (selected == "archivesBaseName") require(assign.singleOrNull() in owners &&
            tree.lines.single { archive.matches(it.text) }.start < mc.start)
        else require(selected in owners)
        if (existing.findAll(call).take(2).count() == 1) {
            singlePack(call.substring(head.range.last + 1).trimStart())
            require(module(root, id, generatedOptional = true))
            return null
        }
        require(arg.size == 4 && runHead.matches(arg[0].text))
        require(module(root, id)) { "Data run does not own exactly one unfiltered resource pack" }
        val pieces = arg.drop(1).map { requireNotNull(fileArg.matchEntire(it.text)).groupValues }
        for ((i, fields) in pieces.withIndex()) {
            require(fields[3].isEmpty() == fields[7].isEmpty())
            require(fields[2] == if (i == 2) "--output" else "--existing")
            require(fields[6] == if (i == 0) MAIN else GENERATED)
            require(fields[8] == if (i == 2) "" else ",")
        }
        val left = arg[1].start
        val right = arg[3].start + arg[3].text.length
        val between = script.substring(left + arg[1].text.length, arg[2].start)
        require(between.matches(Regex("""[ \t]*\r?\n[ \t]*""")) &&
            script.substring(arg[2].start + arg[2].text.length, arg[3].start) == between)
        val out = "'--existing-mod', $selected,$between'--output', " + pieces.last()[4]
        return Triple(left until right, out, "datagen-existing-mod")
    }

    // A generated output does not make the main input a generated pack.
    // Both options must bind literal paths; never infer roles from a line.
    private fun singlePack(tail: String) {
        val first = requireNotNull(fileArg.matchAt(tail, 0))
        val second = requireNotNull(fileArg.matchEntire(tail.substring(first.range.last + 1).trimStart()))
        val fields = listOf(first.groupValues, second.groupValues)
        require(fields[0][8] == "," && fields[1][8].isEmpty())
        require(fields.all { it[3].isEmpty() == it[7].isEmpty() })
        require(fields.map { it[2] to it[6] }.toSet() == setOf("--existing" to MAIN, "--output" to GENERATED))
    }

    private fun identity(props: String): Pair<String, String> {
        require('\\' !in props)
        val values = mutableMapOf<String, String>()
        for (line in props.lineSequence().map(String::trim)) {
            if (line.isBlank() || line[0] in "#!") continue
            val pair = requireNotNull(property.matchEntire(line)).groupValues
            require(values.put(pair[1], pair[2]) == null)
        }
        require("archivesBaseName" !in values && "sourceSets" !in values)
        val owner = requireNotNull(values.entries.singleOrNull { it.key in setOf("modid", "mod_id") })
        require(modName.matches(owner.value))
        return owner.key to owner.value
    }

    private fun module(root: Path, id: String, generatedOptional: Boolean = false): Boolean {
        if (!Forge1192GroovyLayout.singleProject(root)) return false
        val seen = mutableSetOf<String>()
        folders@ for (folder in listOf(MAIN, GENERATED)) {
            val optional = generatedOptional && folder == GENERATED
            var path = root
            for (part in folder.split('/')) {
                path = path.resolve(part)
                if (optional && Files.notExists(path, NOFOLLOW_LINKS)) continue@folders
                if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return false
            }
            var count = 0
            Files.walk(path).use { stream ->
                for (entry in stream.iterator()) {
                    if (Files.isDirectory(entry, NOFOLLOW_LINKS)) continue
                    if (!Files.isRegularFile(entry, NOFOLLOW_LINKS)) return false
                    val name = path.relativize(entry).joinToString("/")
                    if (folder == GENERATED && !name.startsWith("assets/") && !name.startsWith("data/")) return false
                    if (!seen.add(name.lowercase())) return false
                    count++
                }
            }
            if (count == 0 && !optional) return false
        }
        val base = root.resolve(MAIN)
        val mcmeta = base.resolve("pack.mcmeta")
        val toml = base.resolve("META-INF/mods.toml")
        if (!Files.isRegularFile(mcmeta, NOFOLLOW_LINKS) || !Files.isRegularFile(toml, NOFOLLOW_LINKS)) return false
        val raw = mcmeta.readText()
        val top = Json.parseToJsonElement(raw) as? JsonObject ?: return false
        val pack = top["pack"] as? JsonObject ?: return false
        val fmt = pack["pack_format"] as? JsonPrimitive ?: return false
        if ("\\u" in raw || top.keys != setOf("pack") || fmt.isString || fmt.intOrNull !in setOf(15, 9) || "overlays" in pack ||
            "supported_formats" in pack || Regex(""""pack_format"\s*:""").findAll(raw).count() != 1) return false
        return ownsMetadata(toml.readText(), id)
    }

    // Ignore dependency IDs and never mistake lines of a long description for a real table.
    private fun ownsMetadata(text: String, id: String): Boolean {
        var table = ""
        var found = false
        var description = false
        for (row in text.lineSequence().map(String::trim)) {
            if (description) {
                if (row == "'''") description = false
                else if ("'''" in row) return false
                continue
            }
            if (row.isEmpty() || row.startsWith("#")) continue
            if (row.matches(Regex("""description\s*=\s*'''"""))) {
                description = true
            } else if (row.startsWith("[")) {
                if (row == "[[mods]]" && table.isEmpty()) table = "mods"
                else if (row == "[[dependencies.$id]]" && found) table = "dependency"
                else return false
            } else if (row.matches(Regex("""modId\s*=\s*(['"])[a-z][a-z0-9_]{1,63}\1"""))) {
                if (table == "mods" && !found) {
                    if (row.substringAfter('=').trim().drop(1).dropLast(1) != id) return false
                    found = true
                } else if (table != "dependency") return false
            } else if (!row.matches(Regex("""(?!modId\b)[A-Za-z][A-Za-z0-9]*\s*=\s*(?:"[^"\\]*"|'[^'\\]*'|true|false)"""))) return false
        }
        return found && !description
    }
}
