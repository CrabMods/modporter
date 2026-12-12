package com.modporter.rules.legacy

/**
 * Typed migration table for one SDK pair. Every entry is keyed by a resolved source-SDK member, never by a
 * mod's own names. File format: sections that start with `== kind key [flag ...]`, followed by a body.
 *
 *  - `type OLD` / `package OLD.`: the binary name (or package prefix) that replaces a source type.
 *  - `superclass OLD`: a compatible base for mod classes extending OLD, leaving references typed as OLD.
 *  - `argument OLD#FORMAL`: adapt a resolved argument of type OLD to a changed source formal type FORMAL.
 *  - `call KEY [super|nonsuper]`, `get KEY`, `set KEY`, `new KEY`: an expression template over the receiver
 *    `$r`, the arguments `$0`..`$9` and, for writes, the value `$v`.
 *  - `override KEY [retain] [rename=NAME]`: what a mod method overriding KEY becomes. The body declares bridge
 *    members in target terms; `$self(...)` calls the retained legacy method.
 *  - `inherit OWNER [always] [used=KEY;KEY]`: a legacy member the source SDK class OWNER provided by
 *    inheritance, declared again on each topmost mod subclass that needs it.
 *  - `inherit-implements OWNER [always] [used=...]`: an interface those topmost subclasses implement.
 *  - `implements OWNER`: a member every topmost mod implementation of OWNER needs on the target.
 *  - `switch ENUM`: the int selector (over `$r`) for switches on a source enum the target maps with a null value;
 *    case labels become the source enum's ordinals.
 *
 * A `get`/`call` body may end with a `-- nonnull` section used when the receiver is provably a real value: an
 * enum constant without a rule, a for-each variable over a `nonnull-elements` array, an element of one, or a
 * `keepsnonnull` call on such a receiver.
 *
 * `$C` names the generated compatibility package of the mod being ported. Keys use binary type names and Java
 * parameter syntax: `net.minecraft.world.World#getBlock(int,int,int)`, `pkg.Type#field`, `pkg.Type(int)`.
 */
internal class LegacyApiRules private constructor(val entries: List<Entry>) {
    /** [nonnull], when present, replaces [body] where the receiver is provably not the source's null-mapped value. */
    data class Entry(val kind: String, val key: String, val flags: Map<String, String>, val body: String, val line: Int,
                     val nonnull: String? = null) {
        val owner get() = key.substringBefore('#').substringBefore('(')
        fun flag(name: String) = name in flags
    }

    private val byKind = entries.groupBy { it.kind }
    private val keyed = entries.filter { it.kind in setOf("call", "get", "set", "new", "override") }
        .groupBy { it.kind + " " + normalizeKey(it.key) }

    val types: Map<String, String> = byKind["type"].orEmpty().associate { it.key to it.body.trim() }
    val superclasses: Map<String, String> = byKind["superclass"].orEmpty().associate { it.key to it.body.trim() }
    val checkedCompatTypes: Set<String> = byKind["type"].orEmpty().filter { it.flag("checked") }
        .mapTo(HashSet()) { it.key }
    val packages: List<Pair<String, String>> = byKind["package"].orEmpty().map { it.key to it.body.trim() }
        .sortedByDescending { it.first.length }
    val inherits: List<Entry> = byKind["inherit"].orEmpty() + byKind["inherit-implements"].orEmpty()
    val implementations: List<Entry> = byKind["implements"].orEmpty()
    val argumentTargets: Set<String> = byKind["argument"].orEmpty().mapTo(HashSet()) { it.key.substringAfter('#') }
    val libraryOverrideOwners: Set<String> = byKind["override"].orEmpty().filter { it.flag("library") }
        .mapTo(HashSet()) { it.owner }
    val historicalFields: Set<String> = byKind["get"].orEmpty().filter { it.flag("historical") }
        .mapTo(HashSet()) { it.key.substringAfter('#') }
    private val arguments = byKind["argument"].orEmpty().associateBy { it.key }
    private val bytecodeLinks = byKind["bytecode-link"].orEmpty().associateBy { it.key }
    private val switches: Map<String, Entry> = byKind["switch"].orEmpty().associateBy { it.key }

    fun call(key: String, superCall: Boolean): Entry? = keyed["call $key"].orEmpty().firstOrNull {
        if (superCall) !it.flag("nonsuper") else !it.flag("super")
    }
    fun get(key: String) = keyed["get $key"]?.firstOrNull()
    fun set(key: String) = keyed["set $key"]?.firstOrNull()
    fun construct(key: String, superCall: Boolean = false) = keyed["new $key"]?.firstOrNull { it.flag("super") == superCall }
    fun argument(actual: String, formal: String) = arguments["$actual#$formal"]
    fun bytecodeLink(owner: String, name: String, descriptor: String) = bytecodeLinks["$owner#$name#$descriptor"]
    fun override(key: String) = keyed["override $key"]?.firstOrNull()
    fun inheritsFor(owner: String) = inherits.filter { it.owner == owner }
    /** How a `switch` over the source enum [type] selects its cases when the target cannot switch on it directly. */
    fun switchRule(type: String) = switches[type]

    companion object {
        private val primitives = mapOf("int" to "I", "long" to "J", "short" to "S", "byte" to "B", "char" to "C",
            "boolean" to "Z", "float" to "F", "double" to "D", "void" to "V")

        fun load(text: String): LegacyApiRules {
            val entries = mutableListOf<Entry>()
            var header: List<String>? = null
            var headerLine = 0
            val body = StringBuilder()
            fun flush() {
                val parts = header ?: return
                require(parts.size >= 2) { "Rule header at line $headerLine needs a kind and a key" }
                val flags = parts.drop(2).associate { it.substringBefore('=') to it.substringAfter('=', "") }
                val text = body.toString()
                val split = Regex("(?m)^-- nonnull\\s*$").find(text)
                val main = if (split == null) text else text.substring(0, split.range.first)
                val alternative = split?.let { text.substring(it.range.last + 1).trim() }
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
            return LegacyApiRules(entries)
        }

        fun descriptor(type: String): String {
            var name = type.trim()
            var prefix = ""
            if (name.endsWith("...")) { prefix += "["; name = name.removeSuffix("...") }
            while (name.endsWith("[]")) { prefix += "["; name = name.removeSuffix("[]") }
            return prefix + (primitives[name] ?: ("L" + name.replace('.', '/') + ";"))
        }

        /** `owner#name(int,pkg.Type[])` becomes `owner#name(I[Lpkg/Type;)`; field keys stay unchanged. */
        fun normalizeKey(key: String): String {
            val open = key.indexOf('(')
            if (open < 0) return key
            val params = key.substring(open + 1, key.lastIndexOf(')'))
            val desc = if (params.isBlank()) "" else params.split(',').joinToString("") { descriptor(it) }
            return key.substring(0, open) + "(" + desc + ")"
        }
    }
}

/** Member renames between the two SDKs, derived from the shared SRG identifiers of both MCP releases. */
internal class LegacyRenames private constructor(
    private val methods: Map<String, String>,
    private val fields: Map<String, String>,
    private val hidden: Map<String, String> = emptyMap()
) {
    /** `owner#name(params)` with descriptor params, as the engine keys members. */
    fun method(key: String): String? = methods[key]
    fun field(key: String): String? = fields[key]
    /** The production (SRG) name of a target field `owner#name` that the source SDK exposed and the target hides. */
    fun hidden(key: String): String? = hidden[key]

    companion object {
        fun load(text: String, hiddenFields: String = ""): LegacyRenames {
            val hidden = hiddenFields.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }
                .map { it.split('\t') }.associate { "${it[0]}#${it[1]}" to it[2] }
            return load(text).let { LegacyRenames(it.methods, it.fields, hidden) }
        }

        private fun load(text: String): LegacyRenames {
            val methods = HashMap<String, String>()
            val fields = HashMap<String, String>()
            text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
                val p = line.split('\t')
                when (p[0]) {
                    "M" -> methods["${p[1]}#${p[2]}${p[3]}"] = p[4]
                    "F" -> fields["${p[1]}#${p[2]}"] = p[3]
                }
            }
            return LegacyRenames(methods, fields)
        }
    }
}
