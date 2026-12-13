package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Preserve the native source of entropy at specifically verified CropBlock callback slots. */
internal class ForgeNativeCropRandom : Pass {
    private var output: ProjectCopy.PortOutput? = null

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput): ForgeNativeCropRandom {
        output = files
        return this
    }

    override val name = "Forge native crop callback entropy"
    override val order = 11
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private val crop = "net.minecraft.world.level.block.CropBlock"
    private val modernRandom = "net.minecraft.util.RandomSource"
    private data class Callback(
        val member: String, val result: String, val parameters: List<String>, val entropyIndex: Int,
        val rule: String, val label: String,
    ) {
        fun descriptor(random: String) = parameters.mapIndexed { n, arg -> if (n == entropyIndex) random else arg }
            .joinToString("", "(", if (result == "boolean") ")Z" else ")V") {
                "L" + it.replace('.', '/') + ";"
            }
    }

    private val javaRandom = "java.util.Random"
    private val state = "net.minecraft.world.level.block.state.BlockState"
    private val pos = "net.minecraft.core.BlockPos"
    private val callbacks = listOf(
        Callback("isBonemealSuccess", "boolean", listOf("net.minecraft.world.level.Level", javaRandom, pos, state), 1,
            "forge-constant-native-bonemeal-decision", "Keep the native constant crop decision without drawing RNG"),
        Callback("randomTick", "void", listOf(state, "net.minecraft.server.level.ServerLevel", pos, javaRandom), 3,
            "forge-native-crop-single-bounded-tick", "Keep the single bounded draw on the native world tick stream"),
    )

    private fun certifiedBody(method: MethodDeclaration, callback: Callback): Boolean {
        val body = method.body.orElse(null) ?: return false
        if (callback.result == "boolean") {
            val result = body.statements.singleOrNull() as? ReturnStmt ?: return false
            return result.expression.orElse(null) is BooleanLiteralExpr
        }
        val name = method.parameters[callback.entropyIndex].nameAsString
        if (body.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            body.findAll(VariableDeclarator::class.java).any { it.nameAsString == name }) return false
        val use = body.findAll(NameExpr::class.java).filter { it.nameAsString == name }.singleOrNull() ?: return false
        if (use.findAncestor(LambdaExpr::class.java).isPresent ||
            use.findAncestor(MethodDeclaration::class.java).orElse(null) !== method) return false
        val draw = use.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (draw.scope.orElse(null) !== use || draw.nameAsString != "nextInt" || draw.typeArguments.isPresent) return false
        val bound = draw.arguments.singleOrNull() ?: return false
        return positiveJavaIntBound(bound)
    }

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val dirs = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val root = dirs.last()
        if (dirs.any(Files::isSymbolicLink) || !Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val ancestry by lazy { SourceClassAncestry.fromProperty() }
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(root).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val before = Files.readString(file)
                if (callbacks.none { it.member in before } || "java.util.Random" !in before || Regex("\r(?!\n)").containsMatchIn(before)) continue
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful) continue
                val unit = parsed.result.orElseThrow()
                val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: continue
                if (root.resolve(pkg.replace('.', '/')) != file.parent ||
                    unit.imports.any { it.isStatic && it.isAsterisk } ||
                    Files.isDirectory(root.resolve("net/minecraft/world/level/block"), NOFOLLOW_LINKS)) continue
                val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
                if (type.isInterface || type.implementedTypes.isNotEmpty()) continue
                val names = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                if ("net" in names || unit.imports.any { it.name.identifier == "net" }) continue
                fun imported(spelling: String): String? {
                    if (spelling.substringBefore('.') in names) return null
                    val first = spelling.substringBefore('.')
                    val exact = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == first }
                        ?: return spelling.takeIf { it.startsWith("net.minecraft.") || it == "java.util.Random" }
                    return exact.nameAsString + spelling.removePrefix(first)
                }
                val base = type.extendedTypes.singleOrNull()?.nameWithScope?.let(::imported) ?: continue
                // A direct caller on this declaration may still construct a legacy Random.
                // Require the other argument types too: a sibling's call is not evidence.
                fun directLegacyCaller(callback: Callback): MethodCallExpr? {
                    if (base != crop) return null
                    for (caller in type.methods) {
                        if (caller.isStatic || (callback.member == "isBonemealSuccess" && caller.type.asString() != "boolean")) continue
                        val body = caller.body.orElse(null) ?: continue
                        val types = mutableMapOf<String, String>()
                        for (param in caller.parameters) {
                            if (param.isVarArgs || !param.type.isClassOrInterfaceType) continue
                            val declared = param.type.asClassOrInterfaceType()
                            if (declared.typeArguments.isPresent) continue
                            types[param.nameAsString] = imported(declared.nameWithScope) ?: continue
                        }
                        calls@ for (statement in body.statements) {
                            val expression = when (callback.member) {
                                "randomTick" -> (statement as? ExpressionStmt)?.expression
                                "isBonemealSuccess" -> (statement as? ReturnStmt)?.expression?.orElse(null)
                                else -> null
                            }
                            val call = expression as? MethodCallExpr ?: continue
                            val self = call.scope.orElse(null) as? ThisExpr ?: continue
                            if (self.typeName.isPresent || call.typeArguments.isPresent ||
                                call.nameAsString != callback.member || call.arguments.size != callback.parameters.size) continue
                            val created = call.arguments[callback.entropyIndex] as? ObjectCreationExpr ?: continue
                            if (created.scope.isPresent || created.typeArguments.isPresent ||
                                created.anonymousClassBody.isPresent || created.type.typeArguments.isPresent ||
                                imported(created.type.nameWithScope) != javaRandom) continue
                            for (i in callback.parameters.indices) {
                                if (i == callback.entropyIndex) continue
                                val actual = call.arguments[i] as? NameExpr ?: continue@calls
                                if (types[actual.nameAsString] != callback.parameters[i]) continue@calls
                            }
                            return call
                        }
                    }
                    return null
                }
                val edits = mutableListOf<Pair<IntRange, String>>()
                fun offset(line: Int, column: Int): Int {
                    var start = 0
                    repeat(line - 1) { start = before.indexOf('\n', start) + 1 }
                    return start + column - 1
                }
                for (callback in callbacks) {
                    val method = type.getMethodsByName(callback.member).singleOrNull() ?: continue
                    if (!method.isPublic || method.isStatic || method.isNative || method.type.asString() != callback.result ||
                        method.annotations.none { it.nameAsString in setOf("Override", "java.lang.Override") } ||
                        method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty()) continue
                    val params = method.parameters.map {
                        if (it.isVarArgs || !it.type.isClassOrInterfaceType) null
                        else imported(it.type.asClassOrInterfaceType().nameWithScope)
                    }
                    if (params != callback.parameters || !certifiedBody(method, callback)) continue
                    val descriptors = setOf(callback.descriptor(javaRandom), callback.descriptor(modernRandom))
                    if (base != crop && ancestry?.inheritsUntouchedNativeMethod(base, crop, descriptors) { parentPkg ->
                            val dir = root.resolve(parentPkg.replace('.', '/'))
                            Files.isDirectory(dir, NOFOLLOW_LINKS) || Files.isSymbolicLink(dir)
                        } != true) continue
                    val range = method.parameters[callback.entropyIndex].type.range.orElseThrow()
                    val lo = offset(range.begin.line, range.begin.column)
                    val hi = offset(range.end.line, range.end.column) + 1
                    val old = before.substring(lo, hi)
                    if (old !in setOf("Random", javaRandom)) continue
                    val legacyCall = directLegacyCaller(callback)
                    if (legacyCall != null) {
                        skipped += "${project.relativize(file)}:${legacyCall.begin.orElseThrow().line}: " +
                            "explicit this.${callback.member} passes java.util.Random; keep caller and callback together"
                        continue
                    }
                    edits += (lo until hi) to modernRandom
                    changes += Change(file, range.begin.line, callback.label,
                        old, modernRandom, Confidence.MEDIUM, callback.rule)
                }
                if (apply && edits.isNotEmpty()) {
                    var after = before
                    for ((span, replacement) in edits.sortedByDescending { it.first.first })
                        after = after.replaceRange(span.first, span.last + 1, replacement)
                    val sink = output
                    if (sink == null) Files.writeString(file, after) else sink.writeString(file, after)
                }
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }
}
