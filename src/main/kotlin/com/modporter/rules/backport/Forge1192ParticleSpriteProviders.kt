package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.UnknownType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Restore the Forge 43 sprite-set overload, not the separate non-JSON provider overload. */
internal object Forge1192ParticleSpriteProviders : Pass {
    override val name = "Forge 1.19.2 particle sprite providers"
    override val order = 44

    private const val event = "net.minecraftforge.client.event.RegisterParticleProvidersEvent"
    private const val eventName = "RegisterParticleProvidersEvent"
    private const val methodName = "registerSpriteSet"

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun containingMethod(call: MethodCallExpr): MethodDeclaration? {
        var node: Node? = call.parentNode.orElse(null)
        while (node != null) {
            when (node) {
                is MethodDeclaration -> return node
                is LambdaExpr, is TypeDeclaration<*>, is EnumConstantDeclaration -> return null
                is ObjectCreationExpr -> if (node.anonymousClassBody.isPresent) return null
            }
            node = node.parentNode.orElse(null)
        }
        return null
    }

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val source = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val changes = mutableListOf<Change>()
        val outputs = linkedMapOf<Path, String>()
        Files.walk(source).use { files ->
            for (path in files.filter {
                Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(".java")
            }.sorted().toList()) {
                val original = path.readText()
                if (eventName !in original || methodName !in original) continue
                val parsed = parser.parse(original)
                fun fail(line: Int = 1) = PassResult(name, emptyList(),
                    errors = listOf("Unproved Forge sprite-set registration in $path:$line"))
                if (!parsed.isSuccessful || parsed.result.isEmpty) return fail()
                val unit = parsed.result.get()
                val ownerImports = unit.imports.filter {
                    !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == eventName
                }
                val exactImport = ownerImports.size == 1 && ownerImports.single().nameAsString == event
                val typeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                val plans = mutableListOf<Pair<MethodCallExpr, LambdaExpr?>>()
                for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == methodName }) {
                    val receiver = call.scope.orElse(null) as? NameExpr ?: continue
                    val method = containingMethod(call) ?: continue
                    val param = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: continue
                    val paramType = param.type as? ClassOrInterfaceType ?: continue
                    val scope = paramType.nameWithScope
                    if (scope != event && (scope != eventName || !exactImport)) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    val ownerProved = if (scope == event) {
                        "net" !in typeNames && unit.imports.none {
                            it.isAsterisk || it.nameAsString.substringAfterLast('.') == "net"
                        }
                    } else eventName !in typeNames
                    if (!ownerProved || param.isVarArgs || paramType.typeArguments.isPresent ||
                        call.typeArguments.isPresent || call.arguments.size != 2) return fail(line)
                    val callback = call.arguments[1]
                    when (callback) {
                        is LambdaExpr -> {
                            if (callback.parameters.size != 1) return fail(line)
                            plans += call to null
                        }
                        is MethodReferenceExpr -> {
                            val factory = (callback.scope as? TypeExpr)?.type as? ClassOrInterfaceType ?: return fail(line)
                            if (callback.identifier != "new" || callback.typeArguments.isPresent ||
                                factory.findAll(ClassOrInterfaceType::class.java).any { it.typeArguments.isPresent } ||
                                factory.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).isNotEmpty()
                            ) return fail(line)
                            // An explicit one-argument lambda selects SpriteParticleRegistration,
                            // even if a factory has other constructors matching ParticleProvider.
                            val occupied = method.findAll(SimpleName::class.java).mapTo(hashSetOf()) { it.identifier }
                            val sprite = generateSequence(0) { it + 1 }.map {
                                if (it == 0) "spriteSet" else "spriteSet${it}"
                            }.first { it !in occupied }
                            val create = ObjectCreationExpr().setType(factory.clone())
                                .setArguments(NodeList(NameExpr(sprite)))
                            plans += call to LambdaExpr(NodeList(Parameter(UnknownType(), sprite)),
                                ExpressionStmt(create), false)
                        }
                        else -> return fail(line)
                    }
                }
                if (plans.isEmpty()) continue
                val starts = listOf(0) + original.indices.filter { original[it] == '\n' }.map { it + 1 }
                fun span(node: Node): IntRange? {
                    val range = node.range.orElse(null) ?: return null
                    val begin = (starts.getOrNull(range.begin.line - 1) ?: return null) + range.begin.column - 1
                    val end = (starts.getOrNull(range.end.line - 1) ?: return null) + range.end.column
                    return if (begin in 0 until end && end <= original.length) begin until end else null
                }
                val edits = mutableListOf<Pair<IntRange, String>>()
                for ((call, lambda) in plans) {
                    val line = call.begin.map { it.line }.orElse(1)
                    val nameSpan = span(call.name) ?: return fail(line)
                    if (original.substring(nameSpan) != methodName) return fail(line)
                    edits += nameSpan to "register"
                    val before = call.toString()
                    if (lambda != null) {
                        val ref = call.arguments[1] as MethodReferenceExpr
                        val callbackSpan = span(ref) ?: return fail(line)
                        // Do not drop a comment embedded in a constructor reference.
                        val raw = original.substring(callbackSpan).filterNot(Char::isWhitespace)
                        if (raw != ref.toString().filterNot(Char::isWhitespace) || '/' in raw) return fail(line)
                        edits += callbackSpan to lambda.toString()
                        call.setArgument(1, lambda)
                    }
                    call.setName("register")
                    changes += Change(path, line, "Restore native Forge sprite-set provider overload",
                        before, call.toString(), Confidence.HIGH, "forge1192-particle-sprite-providers")
                }
                val output = StringBuilder(original)
                var next = original.length
                for ((span, replacement) in edits.sortedByDescending { it.first.first }) {
                    if (span.last >= next) return fail()
                    output.replace(span.first, span.last + 1, replacement)
                    next = span.first
                }
                outputs[path] = output.toString()
            }
        }
        if (write) outputs.forEach { (path, result) -> path.writeText(result) }
        return PassResult(name, changes)
    }
}
