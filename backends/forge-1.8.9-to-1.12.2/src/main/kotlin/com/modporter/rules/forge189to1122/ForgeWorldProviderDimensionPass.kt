package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Reads the actual WorldProvider dimension assigned by Forge, not the registry ID of its type. */
internal class ForgeWorldProviderDimensionPass : Pass {
    override val name = "Forge WorldProvider dimension accessor"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun offset(r: Range): Int? {
            if (r.begin.line != r.end.line || r.end.column - r.begin.column + 1 != old.length) return null
            val i = starts.getOrNull(r.begin.line - 1)?.plus(r.begin.column - 1) ?: return null
            return i.takeIf { it >= 0 && text.startsWith(old, it) }
        }
    }
    private data class Edit(val offset: Int, val change: Change)

    private fun run(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val errors = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { file ->
                    Files.isRegularFile(file, NOFOLLOW_LINKS) && file.fileName.toString().endsWith(".java") &&
                        project.relativize(file).none { it.toString() in ignored }
                }.sorted().forEach { file ->
                    val text = Files.readString(file)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(file, text, unit)
                    else skipped += "Unparsed Java prevents safe WorldProvider binding: $file"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        val top = sources.groupBy { it.pkg }.mapValues { (_, list) ->
            list.flatMap { it.unit.types.map { type -> type.nameAsString } }.toSet()
        }
        if (top["net.minecraft.world"].orEmpty().any { it == "World" || it == "WorldProvider" } ||
            "IWorldGenerator" in top["net.minecraftforge.fml.common"].orEmpty()) {
            return PassResult(name, emptyList(), skipped = listOf("Project declares a competing native world type"))
        }
        // An unknown superclass may be a custom provider. Do not migrate its virtual call sites
        // while a project declaration of either zero-arg name could retain different dispatch.
        if (sources.any { source -> source.unit.findAll(ClassOrInterfaceDeclaration::class.java).any { d ->
                d.extendedTypes.isNotEmpty() && d.methods.any {
                    it.nameAsString in setOf(old, target) && it.parameters.isEmpty()
                }
            } }) return PassResult(name, emptyList(), skipped = listOf("Project may override native dimension accessor"))

        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val shadows = top.getValue(source.pkg) + unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                unit.findAll(TypeParameter::class.java).map { it.nameAsString }
            val edits = mutableListOf<Edit>()
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != old || call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
                val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val host = call.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                if (method.parentNode.orElse(null) !== host || host.parentNode.orElse(null) !== unit ||
                    host.extendedTypes.isNotEmpty() || host.implementedTypes.any { !isExact(it, worldGenerator, unit, shadows) } ||
                    generateSequence<Node>(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) continue

                fun localOrCapturedName(name: String): Boolean =
                    method.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
                        method.findAll(Parameter::class.java).any { m ->
                            m.nameAsString == name && method.parameters.none { it === m }
                        }
                fun formal(node: Expression, owner: String): Boolean {
                    val ref = unparen(node) as? NameExpr ?: return false
                    val n = ref.nameAsString
                    val p = method.parameters.singleOrNull { it.nameAsString == n } ?: return false
                    return !p.isVarArgs && !localOrCapturedName(n) && isExact(p.type, owner, unit, shadows)
                }
                fun privateWorld(name: String): Boolean = host.fields.filter { it.isPrivate && !it.isStatic }
                    .flatMap { it.variables }.singleOrNull { it.nameAsString == name }
                    ?.let { isExact(it.type, world, unit, shadows) } == true
                fun typedWorld(exp: Expression): Boolean = when (val w = unparen(exp)) {
                    is NameExpr -> formal(w, world) || (!method.isStatic &&
                        method.parameters.none { it.nameAsString == w.nameAsString } &&
                        !localOrCapturedName(w.nameAsString) && privateWorld(w.nameAsString))
                    is FieldAccessExpr -> {
                        val owner = unparen(w.scope) as? ThisExpr
                        method.isStatic.not() && owner != null && !owner.typeName.isPresent && privateWorld(w.nameAsString)
                    }
                    else -> false
                }
                val receiver = unparen(call.scope.orElse(null) ?: continue)
                val bound = formal(receiver, provider) ||
                    (receiver is FieldAccessExpr && receiver.nameAsString == "provider" && typedWorld(receiver.scope))
                if (!bound) continue

                val range = call.name.range.orElse(null) ?: continue
                val offset = source.offset(range) ?: continue
                edits += Edit(offset, Change(source.path, range.begin.line,
                    "Read the same assigned runtime WorldProvider dimension through Forge getDimension()I",
                    old, target, Confidence.HIGH, "forge189-world-provider-dimension"))
            }
            if (write && edits.isNotEmpty()) {
                try {
                    var next = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        next = next.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.path, next)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.path}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun isExact(type: Type, owner: String, unit: CompilationUnit, shadows: Set<String>): Boolean {
        if (!type.isClassOrInterfaceType) return false
        val ast = type.asClassOrInterfaceType()
        if (ast.typeArguments.isPresent) return false
        val n = ast.nameWithScope
        if (n == owner) return "net" !in shadows && unit.imports.none { !it.isAsterisk && it.name.identifier == "net" }
        if (n != owner.substringAfterLast('.') || n in shadows) return false
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == n }
        return imports.size == 1 && imports.single().nameAsString == owner
    }

    private fun unparen(expr: Expression): Expression = if (expr is EnclosedExpr) unparen(expr.inner) else expr

    private companion object {
        const val old = "getDimensionId"
        const val target = "getDimension"
        const val world = "net.minecraft.world.World"
        const val provider = "net.minecraft.world.WorldProvider"
        const val worldGenerator = "net.minecraftforge.fml.common.IWorldGenerator"
        val ignored = setOf(".git", ".gradle", "build")
    }
}
