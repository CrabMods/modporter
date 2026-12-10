package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Move a direct native XP callback whose old context is entirely unused. */
internal class ForgeBlockExpDropOverridePass : Pass {
    override val name = "Forge native Block XP callback"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = process(projectDir, false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()

        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) return null
            val start = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(token, it) }
        }
    }
    private data class Edit(val offset: Int, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { path ->
                    Files.isRegularFile(path, NOFOLLOW_LINKS) && path.fileName.toString().endsWith(".java") &&
                        project.relativize(path).none { it.toString() in ignored }
                }.sorted().forEach { path ->
                    val text = Files.readString(path)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(path, text, unit)
                    else skipped += "Unparsed Java prevents safe XP callback owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        if (sources.any { s -> s.unit.types.any {
                val fq = if (s.pkg.isEmpty()) it.nameAsString else "${s.pkg}.${it.nameAsString}"
                fq in nativeOwnerNames
            } }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing native XP callback owner"))
        // A descriptor edit is not a call-site rewrite. Unknown authored calls/references hold this narrow route.
        if (sources.any { s ->
                s.unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == callback } ||
                    s.unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == callback }
            }) return PassResult(name, emptyList(), skipped = listOf("Source calls or references native XP callback; kept unchanged"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val blocks = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
            val decl = blocks.singleOrNull() ?: continue
            if (unit.types.size != 1 || decl.isInterface || decl.extendedTypes.size != 1 ||
                decl.extendedTypes.single().nameWithScope != "Block" || decl.extendedTypes.single().typeArguments.isPresent ||
                decl.implementedTypes.isNotEmpty() || !exactImport(unit, "Block", blockOwner) ||
                !exactImport(unit, "IBlockState", stateOwner) || !exactImport(unit, "BlockPos", oldPos) ||
                unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier in protectedNames) }) continue
            if (sources.any { other -> other !== source &&
                    other.unit.findAll(ClassOrInterfaceDeclaration::class.java).any { t ->
                        t.extendedTypes.any { p -> p.nameWithScope.substringAfterLast('.') == decl.nameAsString }
                    } }) continue
            if (unit.imports.any { !it.isAsterisk && it.name.identifier == "Override" &&
                    it.nameAsString != "java.lang.Override" } ||
                sources.any { s -> s.pkg == source.pkg && s.unit.types.any { it.nameAsString == "Override" } }) continue

            val method = decl.getMethodsByName(callback).singleOrNull() ?: continue
            if (!method.isPublic || method.isStatic || method.typeParameters.isNotEmpty() ||
                method.type.asString() != "int" || method.parameters.size != 3 ||
                method.annotations.none { it.nameAsString in setOf("Override", "java.lang.Override") } ||
                method.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() || it.modifiers.isNotEmpty() }) continue
            val body = method.body.orElse(null) ?: continue
            val params = method.parameters
            val worldType = params[0].type.asString()
            if (worldType != worldOwner && (worldType != "IBlockAccess" || !exactImport(unit, "IBlockAccess", worldOwner)))
                continue
            val pos = params[1].type as? ClassOrInterfaceType ?: continue
            if (pos.scope.isPresent || pos.typeArguments.isPresent || pos.nameAsString != "BlockPos" ||
                params[2].type.asString() != "int") continue
            val allSymbols = unit.findAll(SimpleName::class.java)
            if (allSymbols.filter { it.identifier == "BlockPos" }.singleOrNull() !== pos.name ||
                allSymbols.any { n -> n.identifier in protectedNames &&
                    n.parentNode.orElse(null) !is ClassOrInterfaceType }) continue
            val names = params.map { it.nameAsString }.toSet()
            if (body.findAll(SimpleName::class.java).any { it.identifier in names }) continue
            val used = allSymbols.map { it.identifier }.toSet()
            val fresh = generateSequence(0) { it + 1 }.map { if (it == 0) "modporterBlockState" else "modporterBlockState$it" }
                .first { it !in used }
            val imp = unit.imports.single { !it.isAsterisk && !it.isStatic && it.nameAsString == oldPos }
            val ir = imp.name.range.orElse(null) ?: continue
            val pr = params[0].type.range.orElse(null) ?: continue
            val io = source.offset(ir, oldPos) ?: continue
            val po = source.offset(pr, worldType) ?: continue
            val edits = listOf(
                Edit(io, Change(source.path, ir.begin.line, "Relocate native callback context position", oldPos, newPos,
                    Confidence.HIGH, rule)),
                Edit(po, Change(source.path, pr.begin.line, "Add fresh unused native IBlockState formal",
                    worldType, "IBlockState $fresh, $worldType", Confidence.HIGH, rule))
            )
            if (write && edits.isNotEmpty()) {
                try {
                    var result = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        result = result.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.path, result)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.path}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun exactImport(unit: CompilationUnit, simple: String, want: String): Boolean {
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == simple }
        return imports.size == 1 && imports.single().nameAsString == want
    }

    private companion object {
        const val blockOwner = "net.minecraft.block.Block"
        const val stateOwner = "net.minecraft.block.state.IBlockState"
        const val worldOwner = "net.minecraft.world.IBlockAccess"
        const val oldPos = "net.minecraft.util.BlockPos"
        const val newPos = "net.minecraft.util.math.BlockPos"
        const val callback = "getExpDrop"
        const val rule = "forge189-native-block-exp-drop-override"
        val protectedNames = setOf("Block", "IBlockAccess", "IBlockState", "BlockPos")
        val nativeOwnerNames = setOf(blockOwner, stateOwner, worldOwner, oldPos, newPos, "java.lang.Override")
        val ignored = setOf(".git", ".gradle", "build")
    }
}
