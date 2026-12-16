package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Report an observed legacy source binding, not a replacement or a runtime finding. */
internal class ForgeLegacyBiomeDictionaryNotice private constructor() : Pass {
    companion object {
        fun select(context: MigrationContext, claimed: Boolean): ForgeLegacyBiomeDictionaryNotice? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeLegacyBiomeDictionaryNotice()
        }
    }

    override val name = "Forge legacy biome category diagnosis"
    override val order = 15
    override val registeredRuleIds = setOf("forge-native-legacy-biome-dictionary")
    private val dictionary = "net.minecraftforge.common.BiomeDictionary"

    override fun analyze(projectDir: Path): PassResult {
        val src = projectDir.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink) || !Files.isDirectory(main, NOFOLLOW_LINKS))
            return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val owners by lazy { sourceOwnersWithCallbackUses(projectDir, main, null, mutableSetOf()) }
        val notes = mutableListOf<String>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val input = Files.readString(file)
                if (dictionary !in input || "getType" !in input || "getBiomes" !in input) continue
                val parsed = parser.parse(input)
                if (!parsed.isSuccessful) continue
                val unit = parsed.result.orElseThrow()
                if (!ForgeJavaLexicalLayout.stableEscapeLayout(input, unit) || !hasBinding(unit)) continue
                val found = owners?.mapTo(mutableSetOf()) { it.javaLookupKey() } ?: continue
                if (sourceOwnsQualifiedType(found, dictionary)) continue
                notes += "${projectDir.relativize(file)}: stock legacy BiomeDictionary category expansion needs reviewed Forge 1.19.2 biome tag membership and load timing; source retained"
            }
        }
        return PassResult(name, emptyList(), skipped = notes)
    }

    override fun apply(projectDir: Path): PassResult = analyze(projectDir)

    private fun hasBinding(unit: CompilationUnit): Boolean {
        val short = "BiomeDictionary"
        if (unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == dictionary } != 1 ||
            unit.imports.count { it.name.identifier == short } != 1 || unit.imports.any { it.isAsterisk && it.isStatic })
            return false
        if (unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString.javaLookupKey() == short || it !is ClassOrInterfaceDeclaration ||
                    it.isInterface || it.extendedTypes.isNotEmpty() || it.implementedTypes.isNotEmpty()
            } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString.javaLookupKey() == short } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString.javaLookupKey() == short } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString.javaLookupKey() == short }) return false
        for (block in unit.findAll(BlockStmt::class.java)) {
            for ((first, second) in block.statements.zipWithNext()) {
                val lhs = first.toExpressionStmt().orElse(null)?.expression
                    ?.toVariableDeclarationExpr()?.orElse(null)?.variables?.singleOrNull() ?: continue
                val type = lhs.type as? ClassOrInterfaceType ?: continue
                if (type.toString() != "$short.Type") continue
                val getType = lhs.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (!getType.call("getType", "$short.Type")) continue
                val rhs = second.toExpressionStmt().orElse(null)?.expression
                    ?.toVariableDeclarationExpr()?.orElse(null)?.variables?.singleOrNull() ?: continue
                val getBiomes = rhs.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (!getBiomes.call("getBiomes", short)) continue
                if (getBiomes.arguments.single().toNameExpr().orElse(null)?.nameAsString == lhs.nameAsString)
                    return true
            }
        }
        return false
    }

    private fun MethodCallExpr.call(method: String, owner: String): Boolean =
        nameAsString == method && scope.orElse(null)?.toString() == owner &&
            typeArguments.isEmpty() && arguments.size == 1
}
