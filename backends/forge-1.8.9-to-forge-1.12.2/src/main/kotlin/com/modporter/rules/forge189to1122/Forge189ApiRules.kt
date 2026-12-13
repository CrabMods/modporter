package com.modporter.rules.forge189to1122

/**
 * Typed migration table for Forge 1.8.9 -> Forge 1.12.2.
 * Keys name source SDK declarations; explicit rules override class moves and auto-generated rules.
 */
internal class Forge189ApiRules private constructor(val entries: List<Entry>) {
    data class Entry(
        val kind: String,
        val key: String,
        val flags: Map<String, String>,
        val body: String,
        val line: Int,
        val nonnull: String? = null
    ) {
        val owner get() = key.substringBefore('#').substringBefore('(')
        fun flag(name: String) = name in flags
    }

    private val byKind = entries.groupBy { it.kind }
    private val keyed = entries.filter { it.kind in setOf("call", "get", "set", "new", "override") }
        .groupBy { it.kind + " " + normalizeKey(it.key) }

    // Explicit rules declared later win over earlier class-move/auto entries via associate
    val types: Map<String, String> = byKind["type"].orEmpty().associate { it.key to it.body.trim() }
    val superclasses: Map<String, String> = byKind["superclass"].orEmpty().associate { it.key to it.body.trim() }
    val packages: List<Pair<String, String>> = byKind["package"].orEmpty().map { it.key to it.body.trim() }
        .sortedByDescending { it.first.length }
    val inherits: List<Entry> = byKind["inherit"].orEmpty() + byKind["inherit-implements"].orEmpty()
    val implementations: List<Entry> = byKind["implements"].orEmpty()
    val argumentTargets: Set<String> = byKind["argument"].orEmpty().mapTo(HashSet()) { it.key.substringAfter('#') }
    private val arguments = byKind["argument"].orEmpty().associateBy { it.key }
    private val switches: Map<String, Entry> = byKind["switch"].orEmpty().associateBy { it.key }
    private val callsByOwnerAndName: Map<Pair<String, String>, List<Pair<String, Entry>>> =
        byKind["call"].orEmpty()
            .mapNotNull { entry ->
                val norm = normalizeKey(entry.key)
                val hash = norm.indexOf('#')
                val paren = norm.indexOf('(', hash + 1)
                if (hash < 0 || paren < 0) null
                else (norm.substring(0, hash) to norm.substring(hash + 1, paren)) to (norm.substring(paren) to entry)
            }
            .groupBy({ it.first }, { it.second })

    fun callsFor(owner: String, methodName: String, superCall: Boolean): List<Pair<String, Entry>> =
        callsByOwnerAndName[owner to methodName].orEmpty().filter { (_, e) ->
            if (superCall) !e.flag("nonsuper") else !e.flag("super")
        }

    fun call(key: String, superCall: Boolean): Entry? = keyed["call $key"].orEmpty().lastOrNull {
        if (superCall) !it.flag("nonsuper") else !it.flag("super")
    }

    fun get(key: String) = keyed["get $key"]?.lastOrNull()
    fun set(key: String) = keyed["set $key"]?.lastOrNull()
    fun construct(key: String, superCall: Boolean = false) = keyed["new $key"]?.lastOrNull { it.flag("super") == superCall }
    fun argument(actual: String, formal: String) = arguments["$actual#$formal"]
    fun override(key: String) = keyed["override $key"]?.lastOrNull()
    fun inheritsFor(owner: String) = inherits.filter { it.owner == owner }
    fun switchRule(type: String) = switches[type]

    companion object {
        private val primitives = mapOf(
            "int" to "I", "long" to "J", "short" to "S", "byte" to "B", "char" to "C",
            "boolean" to "Z", "float" to "F", "double" to "D", "void" to "V"
        )

        fun loadAll(classMovesTsv: String, autoEventsRules: String, apiRules: String): Forge189ApiRules {
            val entries = mutableListOf<Entry>()
            classMovesTsv.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.forEachIndexed { i, line ->
                val parts = line.split('\t')
                if (parts.size >= 2) entries += Entry("type", parts[0], emptyMap(), parts[1], i + 1)
            }
            parseRules(autoEventsRules, entries)
            parseRules(apiRules, entries)
            return Forge189ApiRules(entries)
        }

        fun load(text: String): Forge189ApiRules {
            val entries = mutableListOf<Entry>()
            parseRules(text, entries)
            return Forge189ApiRules(entries)
        }

        private fun parseRules(text: String, entries: MutableList<Entry>) {
            var header: List<String>? = null
            var headerLine = 0
            val body = StringBuilder()
            fun flush() {
                val parts = header ?: return
                require(parts.size >= 2) { "Rule header at line $headerLine needs a kind and a key" }
                val flags = parts.drop(2).associate { it.substringBefore('=') to it.substringAfter('=', "") }
                val full = body.toString()
                val split = Regex("(?m)^-- nonnull\\s*$").find(full)
                val main = if (split == null) full else full.substring(0, split.range.first)
                val alternative = split?.let { full.substring(it.range.last + 1).trim() }
                entries += Entry(parts[0], parts[1], flags, main.trimEnd(), headerLine, alternative)
                body.clear()
            }
            text.lineSequence().forEachIndexed { index, raw ->
                if (raw.startsWith("== ")) {
                    flush()
                    header = raw.removePrefix("== ").trim().split(Regex("\\s+"))
                    headerLine = index + 1
                } else if (header != null && !raw.trimStart().startsWith("#")) {
                    body.appendLine(raw)
                }
            }
            flush()
        }

        fun descriptor(type: String): String {
            var name = type.trim()
            var prefix = ""
            if (name.endsWith("...")) { prefix += "["; name = name.removeSuffix("...") }
            while (name.endsWith("[]")) { prefix += "["; name = name.removeSuffix("[]") }
            return prefix + (primitives[name] ?: ("L" + name.replace('.', '/') + ";"))
        }

        fun normalizeKey(key: String): String {
            val open = key.indexOf('(')
            if (open < 0) return key
            val params = key.substring(open + 1, key.lastIndexOf(')'))
            val desc = if (params.isBlank()) "" else params.split(',').joinToString("") { descriptor(it) }
            return key.substring(0, open) + "(" + desc + ")"
        }
    }
}

/** Member renames and visibility-narrowed SRG tables derived from the paired 1.8.9 / 1.12.2 SDKs. */
internal class Forge189MemberRenames private constructor(
    private val methods: Map<String, String>,
    private val fields: Map<String, String>,
    private val hiddenFields: Map<String, String>,
    private val hiddenMethods: Map<String, String>
) {
    fun method(key: String): String? = methods[key]
    fun field(key: String): String? = fields[key]
    fun hiddenField(key: String): String? = hiddenFields[key]
    fun hiddenMethod(key: String): String? = hiddenMethods[key]

    companion object {
        fun load(renamesText: String, hiddenFieldsText: String = "", hiddenMethodsText: String = ""): Forge189MemberRenames {
            val methods = HashMap<String, String>()
            val fields = HashMap<String, String>()
            renamesText.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
                val p = line.split('\t')
                when (p[0]) {
                    "M" -> methods["${p[1]}#${p[2]}${p[3]}"] = p[4]
                    "F" -> fields["${p[1]}#${p[2]}"] = p[3]
                }
            }
            val hf = hiddenFieldsText.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }
                .map { it.split('\t') }.associate { "${it[0]}#${it[1]}" to it[2] }
            val hm = hiddenMethodsText.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }
                .map { it.split('\t') }.associate { "${it[0]}#${it[1]}${it[2]}" to it[3] }
            return Forge189MemberRenames(methods, fields, hf, hm)
        }
    }
}
