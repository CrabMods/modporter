package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Map the two authentic BlockPos.containing factories to equivalent old constructors. */
internal object Forge1192BlockPosContaining : Pass {
    override val name = "Forge 1.19.2 native BlockPos coordinate construction"
    override val order = 47
    private const val blockPos = "net.minecraft.core.BlockPos"
    private const val position = "net.minecraft.core.Position"
    private const val textureParticle = "net.minecraft.client.particle.TextureSheetParticle"

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun exactlyImported(unit: CompilationUnit, native: String) =
        unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == native } == 1 &&
            unit.imports.none { !it.isAsterisk && it.nameAsString != native &&
                it.nameAsString.substringAfterLast('.') == native.substringAfterLast('.') }

    private fun declaredNames(unit: CompilationUnit) =
        (unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString } +
            unit.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
            unit.findAll(Parameter::class.java).map { it.nameAsString } +
            unit.findAll(TypePatternExpr::class.java).map { it.nameAsString }).toSet()

    // The only inherited lexical scope used by the authored particle callers is
    // the inspected native TextureSheetParticle -> SingleQuadParticle -> Particle
    // ancestry, with no field/type named BlockPos. Do not guess external fields.
    private fun clearContainingScopes(call: MethodCallExpr, unit: CompilationUnit, names: Set<String>, authored: Set<String>): Boolean {
        var parent = call.parentNode.orElse(null)
        while (parent != null) {
            when (parent) {
                is ClassOrInterfaceDeclaration -> {
                    if (parent.isInterface || parent.implementedTypes.isNotEmpty()) return false
                    if (parent.extendedTypes.isNotEmpty() &&
                        !(parent.extendedTypes.singleOrNull()?.nameWithScope == "TextureSheetParticle" &&
                            textureParticle !in authored && "TextureSheetParticle" !in names && exactlyImported(unit, textureParticle))) return false
                }
                is TypeDeclaration<*>, is EnumConstantDeclaration -> return false
                is ObjectCreationExpr -> if (parent.anonymousClassBody.isPresent) return false
            }
            parent = parent.parentNode.orElse(null)
        }
        return true
    }

    // Imports alone cannot prove the declaring class: current main source units
    // can define the very same package and top-level name. This is an exclusion
    // check for the normal source root, not a claim about external or generated roots.
    private fun authoredNativeNames(files: List<Path>): Set<String> {
        val declared = mutableSetOf<String>()
        val guardedTypes = setOf(blockPos, position, textureParticle)
        val interestingNames = guardedTypes.map { it.substringAfterLast('.') }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        for (file in files) {
            val text = Files.readString(file)
            // Unicode escapes may spell any part of a declaration; do not let the
            // literal prefilter accidentally admit their alternate spelling.
            if ("\\u" !in text && ("minecraft" !in text || interestingNames.none { it in text })) continue
            val unit = parser.parse(text).result.orElse(null) ?: continue
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: continue
            for (type in unit.types) {
                val name = "$pkg.${type.nameAsString}"
                if (name in guardedTypes) declared += name
            }
        }
        return declared
    }

    private data class Edit(val start: Int, val end: Int, val replacement: String)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val source = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(source, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val files = Files.walk(source).use { paths ->
            paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted().toList()
        }
        val authored = authoredNativeNames(files)
        if (blockPos in authored) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val outputs = linkedMapOf<Path, String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        run {
            for (file in files) {
                val before = Files.readString(file)
                if (blockPos !in before || "containing" !in before) continue
                fun fail() = PassResult(name, emptyList(), errors = listOf("Unproved native BlockPos factory tokens: $file"))
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return fail()
                val unit = parsed.result.get()
                val names = declaredNames(unit)
                if (!exactlyImported(unit, blockPos) || "BlockPos" in names ||
                    unit.imports.any { it.isAsterisk && it.isStatic }) continue
                val safeQualifiedName = "net" !in names && unit.imports.none {
                    it.isAsterisk || it.nameAsString.substringAfterLast('.') == "net"
                }
                val lines = listOf(0) + before.indices.filter { before[it] == '\n' }.map { it + 1 }
                fun offsets(node: Node): Pair<Int, Int>? {
                    val range = node.range.orElse(null) ?: return null
                    val start = (lines.getOrNull(range.begin.line - 1) ?: return null) + range.begin.column - 1
                    val end = (lines.getOrNull(range.end.line - 1) ?: return null) + range.end.column
                    val tokens = node.tokenRange.orElse(null) ?: return null
                    if (start !in 0 until end || end > before.length ||
                        !before.startsWith(tokens.begin.text, start) ||
                        !before.startsWith(tokens.end.text, end - tokens.end.text.length)) return null
                    return start to end
                }

                val edits = mutableListOf<Edit>()
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "containing" || call.typeArguments.isPresent ||
                        call.arguments.size !in setOf(1, 3)) continue
                    val owner = call.scope.orElse(null) as? NameExpr ?: continue
                    if (owner.nameAsString != "BlockPos" || !clearContainingScopes(call, unit, names, authored)) continue
                    val start = offsets(owner)?.first ?: return fail()
                    val end = offsets(call.name)?.second ?: return fail()
                    // Unknown spelling or intervening trivia is left intact.
                    if (start >= end || before.substring(start, end) != "BlockPos.containing") continue
                    val line = call.name.begin.orElse(null)?.line ?: return fail()
                    if (call.arguments.size == 1) {
                        if (!safeQualifiedName || position in authored) continue
                        val (argStart, argEnd) = offsets(call.arguments.single()) ?: return fail()
                        if (end >= argStart) return fail()
                        // Force old Position, never the more-specific Vec3 overload
                        // (which reads fields rather than interface coordinates).
                        edits += Edit(argStart, argStart, "($position) (")
                        edits += Edit(argEnd, argEnd, ")")
                    }
                    edits += Edit(start, end, "new BlockPos")
                    changes += Change(file, line, "Preserve native floor and coordinate reads",
                        if (call.arguments.size == 1) "BlockPos.containing(Position)" else "BlockPos.containing(x, y, z)",
                        if (call.arguments.size == 1) "new BlockPos((Position) value)" else "new BlockPos(x, y, z)",
                        Confidence.HIGH, "forge1192-blockpos-containing")
                }
                if (edits.isEmpty()) continue
                val out = StringBuilder(before)
                var previous = before.length
                for (edit in edits.sortedWith(compareByDescending<Edit> { it.start }.thenByDescending { it.end })) {
                    if (edit.end > previous) return fail()
                    out.replace(edit.start, edit.end, edit.replacement)
                    previous = edit.start
                }
                outputs[file] = out.toString()
            }
        }
        if (write) outputs.forEach { (file, output) -> Files.writeString(file, output) }
        return PassResult(name, changes)
    }
}
