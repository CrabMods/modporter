package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Adapts an exact spawn callback's ignored last argument, without changing its declared ABI. */
internal class UnusedSpawnRandom : Pass {
    override val name = "Forge unused spawn random callback"
    override val order = 21
    private val owner = "net.minecraft.world.entity.SpawnPlacements"
    private val types = listOf(
        "net.minecraft.world.entity.EntityType",
        "net.minecraft.world.level.LevelAccessor",
        "net.minecraft.world.entity.MobSpawnType",
        "net.minecraft.core.BlockPos",
        "java.util.Random",
    )
    private val knownNativeNames = setOf("net.minecraft.world.entity", "net.minecraft.world.entity.ai.goal", "java.util")
    private data class UnitFile(val file: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
    }
    private data class Edit(val start: Int, val end: Int, val line: Int, val before: String, val after: String)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val roots = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = roots.last()
        val symlink = "Java source root is a symbolic link"
        if (roots.any(Files::isSymbolicLink)) return PassResult(name, emptyList(), skipped = listOf(symlink))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val units = Files.walk(java).use { paths ->
            paths.sorted().filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java") }
                .map { file ->
                    val text = Files.readString(file)
                    val parsed = parser.parse(text)
                    if (parsed.isSuccessful && !Regex("\\r(?!\\n)").containsMatchIn(text))
                        UnitFile(file, text, parsed.result.orElseThrow()) else null
                }.toList()
        }
        // No full project symbol index when any unit is malformed.
        if (units.any { it == null }) return PassResult(name, emptyList())
        val valid = units.filterNotNull()
        val packages = valid.groupBy(UnitFile::pkg)
        val classes = valid.flatMap { unit -> unit.unit.types.map { ("${unit.pkg}.${it.nameAsString}") to (unit to it) } }
            .groupBy({ it.first }, { it.second })
        fun exactNative(unit: UnitFile, type: String, native: String): Boolean {
            if (type == native) return true
            if (type != native.substringAfterLast('.')) return false
            val ast = unit.unit
            val local = (ast.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                ast.findAll(TypeParameter::class.java).map { it.nameAsString })
            if (type in local) return false
            val imports = ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == type }
            if (imports.isNotEmpty()) return imports.singleOrNull()?.nameAsString == native
            if ("${unit.pkg}.$type" in classes) return false
            val required = native.substringBeforeLast('.')
            val stars = ast.imports.filter { it.isAsterisk && !it.isStatic }.map { it.nameAsString }
            return required in stars && stars.all { it == required ||
                it in knownNativeNames && type in setOf("EntityType", "MobSpawnType") ||
                it in packages && "$it.$type" !in classes
            }
        }
        val changes = mutableListOf<Change>()
        for (unit in valid) {
            val ast = unit.unit
            if (owner !in unit.text || "::" !in unit.text || ast.imports.any { it.isStatic && it.isAsterisk }) continue
            val local = ast.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
                ast.findAll(Parameter::class.java).map { it.nameAsString } +
                ast.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                ast.findAll(TypeParameter::class.java).map { it.nameAsString }
            if ("SpawnPlacements" in local || "java" in local || "net" in local) continue
            val identifiers = ast.findAll(SimpleName::class.java).map { it.asString() }.toSet()
            val names = (0..99).map { "modporterSpawnArg$it" }.filter { it !in identifiers }.take(5)
            if (names.size < 5) continue
            fun offset(line: Int, column: Int): Int {
                var start = 0
                repeat(line - 1) { start = unit.text.indexOf('\n', start) + 1 }
                return start + column - 1
            }
            val edits = mutableListOf<Edit>()
            for (call in ast.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "register" || call.arguments.size != 4 || call.typeArguments.isPresent) continue
                val scope = call.scope.orElse(null)?.toString() ?: continue
                if (!exactNative(unit, scope, owner)) continue
                val ref = call.arguments[3] as? MethodReferenceExpr ?: continue
                if (ref.typeArguments.isPresent) continue
                val receiver = ref.scope.toString()
                if (!receiver.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*"))) continue
                if (receiver.substringBefore('.') in local) continue
                val candidates = when {
                    '.' in receiver -> listOf(receiver)
                    else -> {
                        val named = ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == receiver }
                        if (named.isNotEmpty()) named.map { it.nameAsString }
                        else {
                            val star = ast.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
                            if (star.any { it !in packages && it != "java.util" }) continue
                            (star + unit.pkg).distinct().map { "$it.$receiver" }.filter { it in classes }
                        }
                    }
                }
                val (source, cls) = classes[candidates.singleOrNull() ?: continue]?.singleOrNull() ?: continue
                val declaration = cls as? ClassOrInterfaceDeclaration ?: continue
                if (declaration.isInterface || !declaration.isPublic) continue
                val method = declaration.methods.singleOrNull { it.nameAsString == ref.identifier } ?: continue
                if (!method.isPublic || !method.isStatic || !method.type.isPrimitiveType || method.typeAsString != "boolean" ||
                    method.parameters.size != 5 || method.typeParameters.isNotEmpty() || method.parameters.any { it.isVarArgs }) continue
                val body = method.body.orElse(null) ?: continue
                val typed = method.parameters.zip(types).withIndex().all { (i, pair) ->
                    val (parameter, expected) = pair
                    val type = parameter.type as? ClassOrInterfaceType ?: return@all false
                    if (i == 0 && type.typeArguments.orElse(null)?.size != 1 ||
                        i != 0 && type.typeArguments.isPresent) return@all false
                    exactNative(source, type.nameWithScope, expected) ||
                        (i == 1 && exactNative(source, type.nameWithScope, "net.minecraft.world.level.ServerLevelAccessor"))
                }
                if (!typed || body.findAll(SimpleName::class.java).any { it.asString() == method.parameters[4].nameAsString }) continue
                val range = ref.range.orElseThrow()
                val from = offset(range.begin.line, range.begin.column)
                val end = offset(range.end.line, range.end.column) + 1
                val before = unit.text.substring(from, end)
                if (before != "$receiver::${ref.identifier}") continue
                val invocation = "$receiver.${ref.identifier}(${names.take(4).joinToString(", ")}, (java.util.Random) null)"
                val out = "(${names.joinToString(", ")}) -> $invocation"
                edits += Edit(from, end, range.begin.line, before, out)
            }
            if (apply && edits.isNotEmpty()) Files.writeString(unit.file, edits.sortedByDescending(Edit::start)
                .fold(unit.text) { before, edit -> before.replaceRange(edit.start, edit.end, edit.after) })
            changes += edits.map { Change(unit.file, it.line, "Preserve the old spawn callback that ignores entropy",
                it.before, it.after, Confidence.MEDIUM, "forge-native-unused-spawn-random") }
        }
        return PassResult(name, changes)
    }
}
