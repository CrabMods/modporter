package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Updates actual old vanilla animateTick overrides without adapting arbitrary Random instances. */
internal class BlockTickRandomSource : Pass {
    override val name = "Forge block animation RandomSource"
    override val order = 11

    private val target = "net.minecraft.util.RandomSource"
    private val signature = mapOf(
        "BlockState" to "net.minecraft.world.level.block.state.BlockState",
        "Level" to "net.minecraft.world.level.Level",
        "BlockPos" to "net.minecraft.core.BlockPos",
        "Random" to "java.util.Random",
    )
    // Each class below inherits vanilla Block.animateTick with this descriptor.
    private val allowedBases = setOf("Block", "BaseEntityBlock", "FlowerBlock")
    private val supportedCalls = mapOf(
        "nextInt" to setOf(0, 1), "nextLong" to setOf(0), "nextBoolean" to setOf(0),
        "nextDouble" to setOf(0), "nextFloat" to setOf(0), "nextGaussian" to setOf(0),
    )

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val ancestors = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = ancestors.last()
        if (ancestors.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val source = Files.readString(file)
                if ("animateTick" !in source || "java.util.Random" !in source) continue
                val parsed = parser.parse(source)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(source)) {
                    skipped += "${project.relativize(file)}: cannot resolve callback in invalid or unsupported Java"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
                val declaredNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                fun exactImport(simple: String, qualified: String) =
                    simple !in declaredNames && imports[simple]?.singleOrNull()?.nameAsString == qualified
                if ("net" in declaredNames || !signature.all { (simple, qualified) -> exactImport(simple, qualified) }) continue
                val edits = mutableListOf<Pair<Int, Int>>()
                for (method in unit.findAll(MethodDeclaration::class.java)) {
                    if (method.nameAsString != "animateTick" ||
                        method.parameters.map { it.typeAsString } != signature.keys.toList()) continue
                    val declaration = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                    val base = declaration.extendedTypes.singleOrNull()?.nameWithScope ?: continue
                    if (base !in allowedBases || !exactImport(base, "net.minecraft.world.level.block.$base")) continue
                    val parameter = method.parameters.last()
                    val rnd = parameter.nameAsString
                    val body = method.body.orElse(null)
                    val compatible = body != null && method.isPublic && !method.isStatic && method.type.isVoidType &&
                        parameter.annotations.isEmpty() && !parameter.isVarArgs &&
                        declaration.methods.none { it !== method && it.nameAsString == method.nameAsString } &&
                        body.findAll(VariableDeclarator::class.java).none { it.nameAsString == rnd } &&
                        body.findAll(Parameter::class.java).none { it.nameAsString == rnd } &&
                        body.findAll(NameExpr::class.java).filter { it.nameAsString == rnd }.all { use ->
                            val call = use.parentNode.orElse(null) as? MethodCallExpr
                            call != null && call.scope.orElse(null) === use &&
                                call.arguments.size in supportedCalls[call.nameAsString].orEmpty()
                        }
                    if (!compatible) {
                        skipped += "${project.relativize(file)}: ambiguous or unsupported native animation random usage"
                        continue
                    }
                    val range = parameter.type.range.orElseThrow()
                    // A single original token, rather than rendering the source AST back out.
                    var lineStart = 0
                    repeat(range.begin.line - 1) { lineStart = source.indexOf('\n', lineStart) + 1 }
                    val start = lineStart + range.begin.column - 1
                    if (source.getOrNull(start) == null || !source.startsWith("Random", start)) continue
                    edits += start to start + "Random".length
                    changes += Change(file, range.begin.line, "Use target native animateTick random type",
                        "Random", target, Confidence.MEDIUM, "forge-block-animate-tick-random-source")
                }
                if (apply && edits.isNotEmpty()) {
                    val updated = edits.sortedByDescending { it.first }.fold(source) { content, (start, end) ->
                        content.replaceRange(start, end, target)
                    }
                    Files.writeString(file, updated)
                }
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }
}
