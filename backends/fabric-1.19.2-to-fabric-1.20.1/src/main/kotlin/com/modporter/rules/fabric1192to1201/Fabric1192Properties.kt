package com.modporter.rules.fabric1192to1201

import java.util.Properties

/** Use the JDK's logical keys, escapes, continuations and separators. Only edit
 * a unique physical assignment that agrees with the full effective document. */
internal class Fabric1192Properties(private val text: String) {
    private val counts = mutableMapOf<String, Int>()
    private val values = object : Properties() {
        override fun put(key: Any, value: Any): Any? {
            counts.merge(key.toString(), 1, Int::plus)
            return super.put(key, value)
        }
    }.apply { load(text.reader()) }

    val effective = values.stringPropertyNames().associateWith { values.getProperty(it) }
    private val lines = text.lines().toMutableList()
    private val slots = mutableMapOf<String, Pair<Int, String>>()

    init {
        var continuing = false
        for ((i, raw) in lines.withIndex()) {
            val line = raw.trimStart(' ', '\t', '\u000c')
            if (!continuing && (line.isEmpty() || line.startsWith('#') || line.startsWith('!'))) continue
            val previous = continuing
            continuing = raw.takeLastWhile { it == '\\' }.length % 2 != 0
            if (previous || continuing) continue
            val equals = raw.indexOf('=')
            if (equals < 0) continue
            val key = raw.substring(0, equals).trim(' ', '\t', '\u000c')
            if (counts[key] != 1) continue
            val value = raw.substring(equals + 1).trimStart(' ', '\t', '\u000c')
            if (Properties().apply { load(raw.reader()) }.getProperty(key) == effective[key] && key in effective) {
                slots[key] = i to raw.dropLast(value.length)
            }
        }
    }

    fun literal(key: String): String? {
        val (index, prefix) = slots[key] ?: return null
        return effective[key]?.takeIf { it.isNotEmpty() && lines[index].removePrefix(prefix) == it }
    }

    fun index(key: String) = slots[key]?.first

    fun update(key: String, value: String) {
        val (i, prefix) = slots.getValue(key)
        lines[i] = prefix + value
    }

    fun render(): String = buildString {
        var offset = 0
        for ((i, line) in lines.withIndex()) {
            append(line)
            if (i != lines.lastIndex) {
                while (text[offset] != '\r' && text[offset] != '\n') offset++
                val ch = text[offset++]
                append(ch)
                if (ch == '\r' && text.getOrNull(offset) == '\n') append(text[offset++])
            }
        }
    }
}
