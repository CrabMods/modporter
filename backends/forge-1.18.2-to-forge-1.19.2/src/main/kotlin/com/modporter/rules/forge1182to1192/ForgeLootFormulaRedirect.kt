package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** A bound redirect and its native handler are migrated together or left untouched. */
internal class ForgeLootFormulaRedirect : Pass {
    private var output: ProjectCopy.PortOutput? = null

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput): ForgeLootFormulaRedirect {
        output = files
        return this
    }

    override val name = "Forge native loot formula redirect"
    override val order = 22
    private val bonus = "net.minecraft.world.level.storage.loot.functions.ApplyBonusCount"
    private val random = "java.util.Random"
    private val targetType = "net.minecraft.util.RandomSource"
    private val oldDescriptor = "L" + bonus.replace('.', '/') + "\$Formula;calculateNewCount(Ljava/util/Random;II)I"
    private val newDescriptor = oldDescriptor.replace("Ljava/util/Random;", "Lnet/minecraft/util/RandomSource;")
    private val requiredImports = setOf(
        "org.spongepowered.asm.mixin.Mixin",
        "org.spongepowered.asm.mixin.injection.At",
        "org.spongepowered.asm.mixin.injection.Redirect",
    )
    private data class Edit(val from: Int, val end: Int, val next: String, val change: Change)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val roots = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = roots.last()
        if (roots.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val changes = mutableListOf<Change>()
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val source = Files.readString(file)
                if (oldDescriptor !in source || bonus !in source || Regex("\\r(?!\\n)").containsMatchIn(source)) continue
                val parsed = parser.parse(source)
                if (!parsed.isSuccessful) continue
                val unit = parsed.result.orElseThrow()
                val declared = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                if (declared.any { it in setOf("net", "ApplyBonusCount", "Random", "Mixin", "At", "Redirect") }) continue
                if (unit.imports.any { it.isAsterisk }) continue
                val imports = unit.imports.filter { !it.isStatic }.groupBy { it.name.identifier }
                if (!(requiredImports + bonus + random).all {
                        imports[it.substringAfterLast('.')]?.singleOrNull()?.nameAsString == it
                    } || unit.imports.any { it.isStatic && it.name.identifier in setOf("Mixin", "At", "Redirect", "net") }) continue
                fun offset(line: Int, col: Int): Int {
                    var at = 0
                    repeat(line - 1) { at = source.indexOf('\n', at) + 1 }
                    return at + col - 1
                }
                fun edit(node: Node, before: String, next: String, rule: String): Edit? {
                    val range = node.range.orElseThrow()
                    val from = offset(range.begin.line, range.begin.column)
                    val until = offset(range.end.line, range.end.column) + 1
                    if (source.substring(from, until) != before) return null
                    return Edit(from, until, next, Change(file, range.begin.line,
                        "Retain the same native loot formula redirection", before, next, Confidence.MEDIUM, rule))
                }
                val edits = mutableListOf<Edit>()
                for (method in unit.findAll(MethodDeclaration::class.java)) {
                    val declaration = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                    if (declaration.parentNode.orElse(null) !== unit || declaration.isInterface || method.isStatic ||
                        declaration.methods.count { it.nameAsString == method.nameAsString } != 1) continue
                    val mixin = declaration.annotations.singleOrNull { it.nameAsString == "Mixin" } as? SingleMemberAnnotationExpr ?: continue
                    val target = mixin.memberValue as? ClassExpr ?: continue
                    if (target.type.asString() != "ApplyBonusCount") continue
                    val redirect = method.annotations.singleOrNull { it.nameAsString == "Redirect" } as? NormalAnnotationExpr ?: continue
                    if (redirect.pairs.size != 2) continue
                    val args = redirect.pairs.associate { it.nameAsString to it.value }
                    if ((args["method"] as? StringLiteralExpr)?.asString() != "run") continue
                    val at = args["at"] as? NormalAnnotationExpr ?: continue
                    if (at.nameAsString != "At" || at.pairs.size != 2) continue
                    val atArgs = at.pairs.associate { it.nameAsString to it.value }
                    if ((atArgs["value"] as? StringLiteralExpr)?.asString() != "INVOKE") continue
                    val token = atArgs["target"] as? StringLiteralExpr ?: continue
                    if (token.asString() != oldDescriptor || method.typeAsString != "int" ||
                        method.parameters.map { it.typeAsString } != listOf("ApplyBonusCount.Formula", "Random", "int", "int") ||
                        method.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() } ||
                        method.typeParameters.isNotEmpty()) continue
                    val body = method.body.orElse(null) ?: continue
                    val formula = method.parameters[0].nameAsString
                    val entropy = method.parameters[1].nameAsString
                    val bound = setOf(formula, entropy)
                    if (body.findAll(VariableDeclarator::class.java).any { it.nameAsString in bound } ||
                        body.findAll(Parameter::class.java).any { it.nameAsString in bound }) continue
                    val borrowed = body.findAll(NameExpr::class.java).filter { it.nameAsString == entropy }
                    if (borrowed.isEmpty() || borrowed.any { use ->
                            val call = use.parentNode.orElse(null) as? MethodCallExpr
                            call == null || call.nameAsString != "calculateNewCount" || call.typeArguments.isPresent ||
                                (call.scope.orElse(null) as? NameExpr)?.nameAsString != formula ||
                                call.arguments.size != 3 || call.arguments[0] !== use ||
                                call.findAncestor(MethodDeclaration::class.java).orElse(null) !== method
                        }) continue
                    if (body.findAll(NameExpr::class.java).filter { it.nameAsString == formula }.any { use ->
                            val call = use.parentNode.orElse(null) as? MethodCallExpr
                            call == null || call.scope.orElse(null) !== use || call.nameAsString != "calculateNewCount" ||
                                call.arguments.size != 3 || (call.arguments[0] as? NameExpr)?.nameAsString != entropy
                        }) continue
                    val typeEdit = edit(method.parameters[1].type, "Random", targetType, "forge-loot-formula-redirect-parameter") ?: continue
                    val descriptorEdit = edit(token, "\"$oldDescriptor\"", "\"$newDescriptor\"", "forge-loot-formula-redirect-descriptor") ?: continue
                    edits += descriptorEdit
                    edits += typeEdit
                }
                if (apply && edits.isNotEmpty()) {
                    val text = edits.sortedByDescending(Edit::from).fold(source) { before, edit ->
                        before.replaceRange(edit.from, edit.end, edit.next)
                    }
                    val sink = output
                    if (sink == null) Files.writeString(file, text) else sink.writeString(file, text)
                }
                changes += edits.map(Edit::change)
            }
        }
        return PassResult(name, changes)
    }
}
