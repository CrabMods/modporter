package com.modporter.core.pipeline

/**
 * Strict, span-preserving subset of the default libs catalog. No general TOML evaluation:
 * a line must match a complete supported production, including any trailing comment.
 */
internal class GradleDslCatalog(source: String) {
    data class Value(val text: String, val span: GradleDslSpan)
    private data class Plugin(val id: String, val version: Value?, val ref: String?)

    private val plugins = mutableMapOf<String, Plugin>()
    private val versions = mutableMapOf<String, Value>()
    private val libraryRefs = mutableSetOf<String>()

    fun pluginId(accessor: String): String = requireNotNull(plugins[accessor]) { "Unknown libs.plugins.$accessor" }.id

    fun versionAccessor(span: GradleDslSpan): String? = versions.entries.singleOrNull { it.value.span == span }?.key

    fun pluginVersion(accessor: String): Value {
        val plugin = plugins.getValue(accessor)
        return plugin.version ?: version(requireNotNull(plugin.ref).accessor(), plugin.id)
    }

    fun version(accessor: String, pluginId: String): Value {
        val value = requireNotNull(versions[accessor]) { "Unknown libs.versions.$accessor" }
        require(libraryRefs.none { it.accessor() == accessor } &&
            plugins.values.none { it.ref?.accessor() == accessor && it.id != pluginId }) {
            "Shared catalog version libs.versions.$accessor"
        }
        return value
    }

    private fun String.accessor() = replace('-', '.').replace('_', '.')

    init {
        val tables = mutableSetOf<String>()
        val keys = mutableSetOf<Pair<String, String>>()
        val versionKeys = mutableSetOf<String>()
        var section = ""
        var offset = 0
        for ((index, raw) in source.split('\n').withIndex()) {
            val start = offset
            offset += raw.length + 1
            val line = raw.removeSuffix("\r")
            val location = "$PATH:${index + 1}"
            val text = line.trim()
            if (text.isEmpty() || text.startsWith('#')) continue
            val header = HEADER.matchEntire(line)
            if (header != null) {
                section = header.groupValues[1]
                require(tables.add(section)) { "Duplicate [$section] at $location" }
                continue
            }
            val entry = requireNotNull(ENTRY.matchEntire(line)) { "Unsupported catalog entry at $location" }
            val key = entry.groupValues[1]
            require(keys.add(section to key.accessor())) { "Duplicate catalog accessor $key at $location" }
            val rhs = requireNotNull(entry.groups[2])
            val base = start + rhs.range.first
            fun value(group: MatchGroup): Value {
                val content = group.value.drop(1).dropLast(1)
                require(content.isNotBlank()) { "Empty catalog value at $location" }
                return Value(content, GradleDslSpan(base + group.range.first + 1, base + group.range.last))
            }
            val scalar = SCALAR.matchEntire(rhs.value)?.groups?.get(1)?.let(::value)
            when (section) {
                "versions" -> {
                    versions[key.accessor()] = requireNotNull(scalar) { "Unsupported version at $location" }
                    versionKeys += key
                }
                "plugins", "libraries" -> {
                    if (scalar != null) {
                        if (section == "plugins") {
                            val parts = scalar.text.split(':')
                            require(parts.size == 2 && parts.all { it.isNotBlank() }) { "Invalid plugin at $location" }
                            val span = GradleDslSpan(scalar.span.endOffset - parts[1].length, scalar.span.endOffset)
                            plugins[key.accessor()] = Plugin(parts[0], Value(parts[1], span), null)
                        } else {
                            require(scalar.text.split(':').size == 3) { "Invalid library at $location" }
                        }
                        continue
                    }
                    val fields = mutableMapOf<String, Value>()
                    require(rhs.value.startsWith('{')) { "Expected inline table at $location" }
                    var at = 1
                    do {
                        val field = requireNotNull(FIELD.matchAt(rhs.value, at)) { "Invalid inline table at $location" }
                        val name = field.groupValues[1]
                        require(fields.put(name, value(requireNotNull(field.groups[2]))) == null) {
                            "Duplicate $name at $location"
                        }
                        at = field.range.last + 1
                        if (rhs.value.getOrNull(at) != ',') break
                        at++
                    } while (true)
                    require(END.matches(rhs.value.substring(at))) { "Malformed inline table at $location" }
                    val version = fields["version"]
                    val ref = fields["version.ref"]?.text
                    require(version == null || ref == null) { "Conflicting version and version.ref at $location" }
                    if (section == "plugins") {
                        require(fields.keys == setOf("id", if (ref == null) "version" else "version.ref")) {
                            "Expected id and one plugin version at $location"
                        }
                        plugins[key.accessor()] = Plugin(fields.getValue("id").text, version, ref)
                    } else {
                        require((fields.keys - setOf("version", "version.ref")) in LIBRARY_KEYS) {
                            "Unsupported library at $location"
                        }
                        if (ref != null) libraryRefs += ref
                    }
                }
                "bundles" -> require(BUNDLE.matches(rhs.value)) { "Unsupported bundle at $location" }
                else -> throw IllegalArgumentException("Missing catalog table at $location")
            }
        }
        for (key in libraryRefs + plugins.values.mapNotNull { it.ref }) {
            require(key in versionKeys) { "Unknown version.ref '$key' in $PATH" }
        }
    }

    companion object {
        const val PATH = "gradle/libs.versions.toml"
        private val LIBRARY_KEYS = setOf(setOf("module"), setOf("group", "name"))
        private const val STRING = """(?:"[^"\\]*"|'[^']*')"""
        private val HEADER = Regex("""\s*\[(versions|plugins|libraries|bundles)]\s*(?:#.*)?\s*""")
        private val ENTRY = Regex("""\s*([A-Za-z0-9]+(?:[-_][A-Za-z0-9]+)*)\s*=\s*(.+)""")
        private val SCALAR = Regex("""($STRING)\s*(?:#.*)?\s*""")
        private val FIELD = Regex("""\s*(id|version\.ref|version|module|group|name)\s*=\s*($STRING)\s*""")
        private val END = Regex("""}\s*(?:#.*)?\s*""")
        private val BUNDLE = Regex("""\[\s*(?:$STRING(?:\s*,\s*$STRING)*)?\s*]\s*(?:#.*)?\s*""")
    }
}
