package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.modporter.platforms.SourceMask

/** Compare executable structure and comment contents independently of parser attachment. */
internal object Neo2612PrintedSource {
    fun verify(unit: CompilationUnit, printed: String, parser: JavaParser) {
        val reparsed = parser.parse(printed)
        require(reparsed.isSuccessful) { "Printed target does not parse as Java 25" }
        // Canonical parsing normalizes empty optional constructor containers.
        val planned = parser.parse(unit.toString())
        require(planned.isSuccessful) { "Planned target does not parse as Java 25" }
        val expected = planned.result.orElseThrow()
        val actual = reparsed.result.orElseThrow()
        fun comments(value: CompilationUnit): List<String> {
            // JavaParser can expose the same literal comment twice through a
            // field's shared/phantom type. Distinct source ranges retain genuine
            // repeated comments while counting each lexical comment once.
            val ranges = mutableSetOf<String>()
            return value.allContainedComments.filter {
                it.range.isEmpty || ranges.add("${it.range.orElseThrow()}|${it.javaClass.simpleName}|${it.content}")
            }.map { it.javaClass.simpleName + ":" + it.content }.sorted()
        }
        // Field variable types can be phantom nodes outside child traversal.
        // Reparse comment-masked Java so those nodes cannot retain attachments.
        fun structure(value: String) = parser.parse(SourceMask.mask(value, literals = false)).let {
            require(it.isSuccessful) { "Comment-masked target does not parse" }
            it.result.orElseThrow()
        }
        require(structure(unit.toString()) == structure(printed) && comments(unit) == comments(actual)) {
            val expectedLines = expected.toString().lines()
            val actualLines = actual.toString().lines()
            val index = (0 until maxOf(expectedLines.size, actualLines.size))
                .firstOrNull { expectedLines.getOrNull(it) != actualLines.getOrNull(it) }
            "Printed target differs from the planned AST or comment contents; source was not changed. " +
                "First canonical difference at ${index?.plus(1)}: " +
                "expected=${index?.let { expectedLines.getOrNull(it) }}; printed=${index?.let { actualLines.getOrNull(it) }}"
        }
    }
}
