package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Retire the old tick imports only when no Java type or type-qualified expression needs them. */
internal object LegacyLivingTickImports {
    private const val OLD = "net.minecraftforge.event.entity.living.LivingEvent"
    private const val TARGET = "net.neoforged.neoforge.event.entity.living.LivingEvent"
    private val imports = setOf(OLD, TARGET, "$OLD.LivingTickEvent", "$TARGET.LivingTickEvent")
    private val javaEscape = Regex("""\\u+[0-9a-fA-F]{4}""")

    fun cleanup(source: String): String {
        if (listOf("LivingEvent","LivingTickEvent").none(source::contains) ||
            listOf("net.minecraftforge.event.entity.living","net.neoforged.neoforge.event.entity.living").none(source::contains) ||
            javaEscape.containsMatchIn(source)) return source
        val parsed = JavaParser(ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
            .setPreprocessUnicodeEscapes(false)
            .setTabSize(1)).parse(source)
        if (!parsed.isSuccessful) return source
        val unit = parsed.result.orElse(null) ?: return source
        val candidates = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString in imports }
        if (candidates.isEmpty()) return source

        // For X.Inner only X can be imported; a qualified terminal X cannot. Conservatively
        // retain possible root expression uses whose binding is not determined here.
        val referencedRoots = buildSet {
            // Annotation names are Name nodes, not ClassOrInterfaceType nodes.
            unit.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java)
                .forEach { add(it.nameAsString.substringBefore('.')) }
            unit.findAll(ClassOrInterfaceType::class.java).filter { !it.scope.isPresent }
                .forEach { add(it.nameAsString) }
            unit.findAll(NameExpr::class.java).forEach { add(it.nameAsString) }
        }
        val starts = buildList {
            add(0)
            source.forEachIndexed { i,c ->
                if (c == '\n' || c == '\r' && source.getOrNull(i+1) != '\n') add(i+1)
            }
        }
        fun offset(p: Position): Int? {
            val begin = starts.getOrNull(p.line-1) ?: return null
            val end = starts.getOrNull(p.line) ?: source.length
            return (begin+p.column-1).takeIf { it in begin until end }
        }

        val edits = mutableListOf<Pair<Int,Int>>()
        for (candidate in candidates) {
            if (candidate.name.identifier in referencedRoots) continue
            val range = candidate.range.orElse(null) ?: continue
            val from = offset(range.begin) ?: continue
            val until = (offset(range.end) ?: continue)+1
            // Refuse multiline/commented imports rather than changing user-owned trivia.
            val raw = source.substring(from,until)
            if (!Regex("import[ \\t]+" + Regex.escape(candidate.nameAsString) + "[ \\t]*;").matches(raw)) continue
            val lineStart = starts.getOrNull(range.begin.line-1) ?: continue
            val nextLine = starts.getOrNull(range.end.line) ?: source.length
            val lineOwned = source.substring(lineStart,from).all { it == ' ' || it == '\t' } &&
                source.substring(until,nextLine).all { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
            edits += if (lineOwned) lineStart to nextLine else from to until
        }
        if (edits.isEmpty()) return source
        var changed = source
        for ((from,until) in edits.sortedByDescending { it.first }) {
            changed = changed.removeRange(from,until)
        }
        return changed
    }
}
