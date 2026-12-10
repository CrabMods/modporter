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
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Keep exact NetHandlerPlayServer.field_147369_b; do not guess from field or method spelling. */
internal class ForgeServerHandlerPlayerFieldPass : Pass {
    override val name = "Forge network server handler player field"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private data class Source(val file: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun offset(range: Range): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != old.length) return null
            val start = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(old, it) }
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
                    else skipped += "Unparsed Java prevents safe native network-owner binding: $file"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        val packages = sources.groupBy { it.pkg }.mapValues { (_, group) ->
            group.flatMap { it.unit.types.map { t -> t.nameAsString } }.toSet()
        }
        if (listOf(handlerOwner, contextOwner).any { it.substringAfterLast('.') in packages[it.substringBeforeLast('.')].orEmpty() }) {
            return PassResult(name, emptyList(), skipped = listOf("Project declares a competing native network type"))
        }
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val shadows = packages.getValue(source.pkg) + unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                unit.findAll(TypeParameter::class.java).map { it.nameAsString }
            val edits = mutableListOf<Edit>()
            for (access in unit.findAll(FieldAccessExpr::class.java)) {
                if (access.nameAsString != old) continue
                val host = access.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                // Avoid shadow member types inherited from an unresolved Java superclass/interface.
                if (host.parentNode.orElse(null) !== unit || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty()) continue
                val anonymous = generateSequence<Node>(access.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                    .filterIsInstance<ObjectCreationExpr>().filter { it.anonymousClassBody.isPresent }.toList()
                val scope = unwrap(access.scope)
                val method = access.findAncestor(MethodDeclaration::class.java).orElse(null)
                val direct = method?.parentNode?.orElse(null) === host && anonymous.isEmpty()
                val bound = when (scope) {
                    is CastExpr -> anonymous.all {
                        exactType(it.type, "java.lang.Runnable", unit, shadows, implicitJavaLang = true)
                    } && exactType(scope.type, handlerOwner, unit, shadows)
                    is NameExpr -> direct && boundParameter(scope, method, handlerOwner, unit, shadows)
                    is MethodCallExpr -> {
                        val receiver = scope.scope.orElse(null)?.let(::unwrap) as? NameExpr
                        direct && scope.nameAsString == "getServerHandler" &&
                            scope.arguments.isEmpty() && !scope.typeArguments.isPresent &&
                            receiver != null && boundParameter(receiver, method, contextOwner, unit, shadows)
                    }
                    else -> false
                }
                if (!bound) continue
                val range = access.name.range.orElse(null) ?: continue
                val offset = source.offset(range) ?: continue
                edits += Edit(offset, Change(source.file, range.begin.line,
                    "Rename exact NetHandlerPlayServer.field_147369_b:Lnet/minecraft/entity/player/EntityPlayerMP;",
                    old, target, Confidence.HIGH, "forge189-server-handler-player"))
            }
            if (write && edits.isNotEmpty()) {
                try {
                    var next = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        next = next.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.file, next)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.file}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun boundParameter(ref: NameExpr, method: MethodDeclaration, owner: String, unit: CompilationUnit,
                               shadows: Set<String>): Boolean {
        val name = ref.nameAsString
        val p = method.parameters.singleOrNull { it.nameAsString == name } ?: return false
        return !p.isVarArgs && exactType(p.type, owner, unit, shadows) &&
            method.findAll(VariableDeclarator::class.java).none { it.nameAsString == name } &&
            method.findAll(Parameter::class.java).none { it !== p && it.nameAsString == name }
    }

    private fun unwrap(e: Expression): Expression = if (e is EnclosedExpr) unwrap(e.inner) else e

    private fun exactType(type: Type, owner: String, unit: CompilationUnit, shadows: Set<String>, implicitJavaLang: Boolean = false): Boolean {
        if (!type.isClassOrInterfaceType) return false
        val ast = type.asClassOrInterfaceType()
        if (ast.typeArguments.isPresent) return false
        val spelling = ast.nameWithScope
        if (spelling == owner) { val prefix = owner.substringBefore('.'); return prefix !in shadows && unit.imports.none { !it.isAsterisk && it.name.identifier == prefix } }
        if (spelling != owner.substringAfterLast('.') || spelling in shadows) return false
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == spelling }
        return if (imports.isEmpty() && implicitJavaLang) {
            owner == "java.lang.Runnable" && unit.imports.none { it.isAsterisk }
        } else imports.size == 1 && imports.single().nameAsString == owner
    }

    private companion object {
        const val old = "playerEntity"
        const val target = "player"
        const val handlerOwner = "net.minecraft.network.NetHandlerPlayServer"
        const val contextOwner = "net.minecraftforge.fml.common.network.simpleimpl.MessageContext"
        val ignored = setOf(".git", ".gradle", "build")
    }
}
