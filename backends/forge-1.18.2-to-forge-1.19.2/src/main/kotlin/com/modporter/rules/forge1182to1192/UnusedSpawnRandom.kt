package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Keeps an exact spawn callback's ABI when no downstream operation consumes the old entropy. */
internal class UnusedSpawnRandom : Pass {
    private var output: ProjectCopy.PortOutput? = null

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput): UnusedSpawnRandom {
        output = files
        return this
    }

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
    private data class Edit(val start: Int, val end: Int, val line: Int, val before: String, val after: String, val delegation: Boolean = false)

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
                it in knownNativeNames && type in setOf("EntityType", "MobSpawnType", "Mob", "PathfinderMob") ||
                it in packages && "$it.$type" !in classes
            }
        }
        fun offset(unit: UnitFile, line: Int, column: Int): Int {
            var start = 0
            repeat(line - 1) { start = unit.text.indexOf('\n', start) + 1 }
            return start + column - 1
        }
        fun edit(unit: UnitFile, node: Node, replacement: String, delegation: Boolean = false): Edit {
            val range = node.range.orElseThrow()
            val start = offset(unit, range.begin.line, range.begin.column)
            val end = offset(unit, range.end.line, range.end.column) + 1
            return Edit(start, end, range.begin.line, unit.text.substring(start, end), replacement, delegation)
        }
        val skipped = linkedSetOf<String>()
        fun nativeMobDelegation(source: UnitFile, declaration: ClassOrInterfaceDeclaration,
                                method: MethodDeclaration): Edit? {
            val nativeMob = "net.minecraft.world.entity.Mob"
            val oldCallback = "checkMobSpawnRules"
            if (source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == "net" } ||
                source.unit.findAll(TypeParameter::class.java).any { it.nameAsString == "net" } ||
                source.unit.imports.any { !it.isAsterisk && it.name.identifier == "net" } ||
                "${source.pkg}.net" in classes) return null
            val body = method.body.orElse(null) ?: return null
            val statement = body.statements.singleOrNull() as? ReturnStmt ?: return null
            val call = statement.expression.orElse(null) as? MethodCallExpr ?: return null
            if (call.nameAsString != oldCallback || call.typeArguments.isPresent || call.arguments.size != 5 ||
                call.arguments.zip(method.parameters).any { (arg, p) -> (arg as? NameExpr)?.nameAsString != p.nameAsString })
                return null
            val scope = call.scope.orElse(null)?.toString()
            if (scope == null) {
                val parent = declaration.extendedTypes.singleOrNull()?.nameWithScope ?: return null
                if (!exactNative(source, parent, nativeMob) &&
                    !exactNative(source, parent, "net.minecraft.world.entity.PathfinderMob")) return null
                if (declaration.methods.any { it.nameAsString == oldCallback } ||
                    source.unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == oldCallback) }) return null
            } else {
                if (!exactNative(source, scope, nativeMob)) return null
                if (source.unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == scope.substringBefore('.') } ||
                    source.unit.findAll(Parameter::class.java).any { it.nameAsString == scope.substringBefore('.') })
                    return null
                if (hasUnprovedInheritedQualifier(call)) {
                    skipped += "${project.relativize(source.file)}:${call.begin.orElseThrow().line}: " +
                        "Mob spawn forwarder expression may resolve to an inherited value"
                    return null
                }
            }
            val argument = call.arguments[4]
            return edit(source, argument, "(net.minecraft.util.RandomSource) null", delegation = true)
                .takeIf { it.before == method.parameters[4].nameAsString }
        }
        val planned = mutableMapOf<UnitFile, MutableList<Edit>>()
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
                if (!typed) continue
                val reads = body.findAll(SimpleName::class.java).any { it.asString() == method.parameters[4].nameAsString }
                val forwarding = if (reads) nativeMobDelegation(source, declaration, method) ?: continue else null
                val invocation = "$receiver.${ref.identifier}(${names.take(4).joinToString(", ")}, (java.util.Random) null)"
                val out = "(${names.joinToString(", ")}) -> $invocation"
                val replacement = edit(unit, ref, out)
                if (replacement.before != "$receiver::${ref.identifier}") continue
                // An inherited field with the same spelling can own this expression despite the Forge import.
                if (hasUnprovedInheritedQualifier(call)) {
                    skipped += "${project.relativize(unit.file)}:${replacement.line}: " +
                        "SpawnPlacements expression may resolve to an inherited registration value"
                    continue
                }
                planned.getOrPut(unit, ::mutableListOf).add(replacement)
                if (forwarding != null) planned.getOrPut(source, ::mutableListOf).add(forwarding)
            }
        }
        val changes = mutableListOf<Change>()
        val writes = linkedMapOf<Path, Pair<String, String>>()
        for ((unit, edits) in planned) {
            val unique = edits.distinct().sortedByDescending(Edit::start)
            if (apply) writes[unit.file] = unit.text to unique.fold(unit.text) { before, edit ->
                before.replaceRange(edit.start, edit.end, edit.after)
            }
            changes += unique.map { Change(unit.file, it.line,
                if (it.delegation) "Keep the native spawn branching without passing unused entropy"
                else "Preserve the old spawn callback that ignores entropy",
                it.before, it.after, Confidence.MEDIUM,
                if (it.delegation) "forge-native-unused-mob-random" else "forge-native-unused-spawn-random") }
        }
        if (apply && writes.isNotEmpty()) {
            val sink = output
            val grouped = sink != null && writes.size > 1 && sink.replaceCopiedGroup(java, writes) {
                val root = java.toAbsolutePath().normalize()
                val graph = OriginalRegistrySourceFingerprint.fromExactSnapshots(root, valid.associate {
                    it.file to HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(it.text.toByteArray()))
                })
                val pending = writes.map { (path, text) ->
                    AtomicOldSourceWrites.Pending(root.relativize(path), text.first, text.second)
                }
                val receipt = AtomicOldSourceWrites.commit(root, pending, graph)
                check(receipt.failures().isEmpty() && receipt.installed() == pending.map { it.relative() }) {
                    "Spawn source transaction did not finish: ${receipt.failures().joinToString()}"
                }
            }
            if (!grouped) for ((path, text) in writes) {
                if (sink == null) Files.writeString(path, text.second) else sink.writeString(path, text.second)
            }
        }
        return PassResult(name, changes, skipped = skipped.toList())
    }
}
