package com.modporter.resources

/**
 * Migrate the name of an unqualified, named vanilla loot-table reference.
 *
 * A bare loot entry type belongs to minecraft, not the containing pack. Only the
 * entry slots defined by LootTable/LootPool and the three stock composites are
 * followed. Conditions, functions, other entry types and inline tables are
 * intentionally opaque. Do not round-trip a data pack through a JSON writer:
 * replace the member token in place and leave authored ordering and text alone.
 */
internal object LegacyNestedLootTableReferences {
    private val resourceLocation = Regex("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+")
    private val number = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

    fun migrate(source: String): String {
        val members = try {
            Scanner(source).scan()
        } catch (_: UnsupportedJson) {
            return source
        }
        if (members.isEmpty()) return source
        val result = StringBuilder(source)
        for (member in members.sortedByDescending { it.start }) {
            result.replace(member.start, member.end, "\"value\"")
        }
        return result.toString()
    }

    private enum class Slot {
        TABLE, POOLS, POOL, ENTRIES, ENTRY, OPAQUE
    }

    private data class Token(val start: Int, val end: Int, val text: String?)
    private class UnsupportedJson : RuntimeException(null, null, false, false)

    private class Scanner(private val input: String) {
        private var at = 0
        private val edits = mutableListOf<Token>()

        fun scan(): List<Token> {
            value(Slot.TABLE, 0)
            whitespace()
            if (at != input.length) reject()
            return edits
        }

        private fun value(slot: Slot, depth: Int, captureString: Boolean = false): String? {
            // Deep or malformed documents are left for the native loader, not partially edited.
            if (depth > 128) reject()
            whitespace()
            when (input.getOrNull(at)) {
                '{' -> objectValue(slot, depth)
                '[' -> arrayValue(slot, depth)
                '"' -> return string(captureString).text
                null -> reject()
                else -> scalar()
            }
            return null
        }

        private fun objectValue(slot: Slot, depth: Int) {
            expect('{')
            val siblings = edits.size
            val keys = HashSet<String>()
            var type: String? = null
            var name: Token? = null
            var reference: String? = null
            if (take('}')) return
            do {
                whitespace()
                val member = string(capture = true)
                val key = member.text ?: reject()
                // A collapsed duplicate could hide type/name/value or alter unrelated payload.
                if (!keys.add(key)) reject()
                expect(':')
                val next = when (slot) {
                    Slot.TABLE -> if (key == "pools") Slot.POOLS else Slot.OPAQUE
                    Slot.POOL -> if (key == "entries") Slot.ENTRIES else Slot.OPAQUE
                    Slot.ENTRY -> if (key == "children") Slot.ENTRIES else Slot.OPAQUE
                    else -> Slot.OPAQUE
                }
                val read = value(next, depth + 1, slot == Slot.ENTRY && (key == "type" || key == "name"))
                if (slot == Slot.ENTRY) {
                    if (key == "type") type = read
                    if (key == "name") {
                        name = member
                        reference = read
                    }
                }
            } while (take(','))
            expect('}')
            if (slot != Slot.ENTRY) return
            when (type) {
                "alternatives", "minecraft:alternatives",
                "group", "minecraft:group",
                "sequence", "minecraft:sequence" -> return
            }
            // 'type' can follow 'children'. A custom/unknown entry is not a native composite.
            edits.subList(siblings, edits.size).clear()
            if (type == "loot_table" && name != null && reference != null &&
                resourceLocation.matches(reference) && "value" !in keys
            ) {
                edits.add(name)
            }
        }

        private fun arrayValue(slot: Slot, depth: Int) {
            expect('[')
            val child = when (slot) {
                Slot.POOLS -> Slot.POOL
                Slot.ENTRIES -> Slot.ENTRY
                else -> Slot.OPAQUE
            }
            if (take(']')) return
            do {
                value(child, depth + 1)
            } while (take(','))
            expect(']')
        }

        private fun scalar() {
            val start = at
            while (at < input.length && input[at] !in " \t\r\n,]}") at++
            val token = input.substring(start, at)
            if (token != "true" && token != "false" && token != "null" && !number.matches(token)) reject()
        }

        private fun string(capture: Boolean): Token {
            val start = at
            if (input.getOrNull(at++) != '"') reject()
            val decoded = if (capture) StringBuilder() else null
            while (at < input.length) {
                val ch = input[at++]
                when {
                    ch == '"' -> return Token(start, at, decoded?.toString())
                    ch < ' ' -> reject()
                    ch != '\\' -> decoded?.append(ch)
                    else -> {
                        val escaped = when (input.getOrNull(at++)) {
                            '"', '\\', '/' -> input[at - 1]
                            'b' -> '\b'
                            'f' -> '\u000c'
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            'u' -> {
                                var code = 0
                                repeat(4) {
                                    val c = input.getOrNull(at++) ?: reject()
                                    val digit = when (c) {
                                        in '0'..'9' -> c - '0'
                                        in 'A'..'F' -> c - 'A' + 10
                                        in 'a'..'f' -> c - 'a' + 10
                                        else -> reject()
                                    }
                                    code = code * 16 + digit
                                }
                                code.toChar()
                            }
                            else -> reject()
                        }
                        decoded?.append(escaped)
                    }
                }
            }
            reject()
        }

        private fun whitespace() {
            while (at < input.length && input[at] in " \t\r\n") at++
        }

        private fun take(ch: Char): Boolean {
            whitespace()
            if (input.getOrNull(at) != ch) return false
            at++
            return true
        }

        private fun expect(ch: Char) {
            if (!take(ch)) reject()
        }

        private fun reject(): Nothing = throw UnsupportedJson()
    }
}
