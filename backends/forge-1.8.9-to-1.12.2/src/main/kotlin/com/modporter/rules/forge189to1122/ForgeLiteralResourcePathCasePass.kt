package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Report literal path drift; no arbitrary naming, file renaming, or source rewriting. */
internal class ForgeLiteralResourcePathCasePass : Pass {
    override val name = "Forge legacy literal resource path case hold"
    override val order = 1
    override val registeredRuleIds = setOf(rule)
    override fun apply(projectDir: Path) = analyze(projectDir)

    override fun analyze(projectDir: Path): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val inputs = mutableListOf<Pair<Path, CompilationUnit>>()
        try {
            Files.walk(projectDir).use { entries ->
                entries.filter { file ->
                    Files.isRegularFile(file, NOFOLLOW_LINKS) && file.fileName.toString().endsWith(".java") &&
                        projectDir.relativize(file).none { it.toString() in ignored }
                }.sorted().forEach { file ->
                    val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(maxBytes + 1) }
                    if (bytes.size > maxBytes) return@forEach
                    val source = bytes.toString(Charsets.UTF_8)
                    if ('\uFFFD' in source || !source.contains(shortName)) return@forEach
                    val parsed = parser.parse(source)
                    if (parsed.isSuccessful) parsed.result.ifPresent { inputs += file to it }
                }
            }
        } catch (err: IOException) {
            return PassResult(name, emptyList(), errors = listOf("Could not inspect literal resource paths: ${err.javaClass.simpleName}"))
        }
        if (inputs.any { (_, unit) ->
                unit.packageDeclaration.orElse(null)?.nameAsString == nativePackage &&
                    unit.types.any { it.nameAsString == shortName }
            }) return PassResult(name, emptyList())

        val decisions = RuleExecution()
        for ((file, unit) in inputs) {
            val localNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
                unit.findAll(TypeParameter::class.java).map { it.nameAsString }
            val explicitImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == owner }
            for (site in unit.findAll(ObjectCreationExpr::class.java)) {
                if (site.anonymousClassBody.isPresent || site.scope.isPresent) continue
                val type = site.type.nameWithScope
                if (type == owner) {
                    if ("net" in localNames) continue
                } else if (type != shortName || !explicitImport || shortName in localNames) continue
                val path = when (site.arguments.size) {
                    1 -> literal(site.arguments[0])?.substringAfter(':') ?: continue
                    2 -> {
                        if (literal(site.arguments[0]) == null) continue
                        literal(site.arguments[1]) ?: continue
                    }
                    else -> continue
                }
                if (path.any { it.code !in 0x20..0x7E } || path.none { it in 'A'..'Z' }) continue
                val line = site.begin.orElse(null)?.line ?: continue
                decisions.match(rule, file, line).refuse(
                    "Possible native ResourceLocation case drift: Forge 2318 preserves the literal path spelling; " +
                        "Forge 2859 lowercases it. Verify actual resource lookup and case collisions before accepting. " +
                        "No Java literal or asset was renamed.")
            }
        }
        return decisions.recordIn(PassResult(name, emptyList()))
    }

    private fun literal(expr: Expression): String? {
        var unwrapped = expr
        while (unwrapped is EnclosedExpr) unwrapped = unwrapped.inner
        return (unwrapped as? StringLiteralExpr)?.asString()
    }

    companion object {
        const val rule = "forge189-literal-resource-path-case-hold"
        private const val nativePackage = "net.minecraft.util"
        private const val shortName = "ResourceLocation"
        private const val owner = "$nativePackage.$shortName"
        private const val maxBytes = 1_048_576
        private val ignored = setOf(".git", ".gradle", "build", "out")
    }
}
