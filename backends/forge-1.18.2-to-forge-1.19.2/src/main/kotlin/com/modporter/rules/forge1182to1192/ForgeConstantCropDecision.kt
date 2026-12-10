package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** A native bonemeal decision that returns a literal and draws no random values. */
internal class ForgeConstantCropDecision : Pass {
    override val name = "Forge constant crop bonemeal decision"
    override val order = 11
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private val crop = "net.minecraft.world.level.block.CropBlock"
    private val modernRandom = "net.minecraft.util.RandomSource"
    private val oldParams = listOf(
        "net.minecraft.world.level.Level",
        "java.util.Random",
        "net.minecraft.core.BlockPos",
        "net.minecraft.world.level.block.state.BlockState",
    )
    private val callback = "isBonemealSuccess"
    private fun descriptor(types: List<String>) =
        types.joinToString("", "(", ")Z") { "L" + it.replace('.', '/') + ";" }
    private val descriptors = setOf(
        descriptor(oldParams), descriptor(oldParams.map { if (it == "java.util.Random") modernRandom else it }),
    )

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val dirs = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val root = dirs.last()
        if (dirs.any(Files::isSymbolicLink) || !Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val ancestry by lazy { SourceClassAncestry.fromProperty() }
        val changes = mutableListOf<Change>()
        Files.walk(root).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val before = Files.readString(file)
                if (callback !in before || "java.util.Random" !in before || Regex("\r(?!\n)").containsMatchIn(before)) continue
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
                val methods = type.getMethodsByName(callback)
                val method = methods.singleOrNull() ?: continue
                if (!method.isPublic || method.isStatic || method.isNative || method.type.asString() != "boolean" ||
                    method.annotations.none { it.nameAsString in setOf("Override", "java.lang.Override") } ||
                    method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty()) continue
                val params = method.parameters.map {
                    if (it.isVarArgs || !it.type.isClassOrInterfaceType) null else imported(it.type.asClassOrInterfaceType().nameWithScope)
                }
                if (params != oldParams) continue
                val result = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: continue
                if (result.expression.orElse(null) !is BooleanLiteralExpr) continue
                if (base != crop && ancestry?.inheritsUntouchedNativeMethod(base, crop, descriptors) { parentPkg ->
                        val dir = root.resolve(parentPkg.replace('.', '/'))
                        Files.isDirectory(dir, NOFOLLOW_LINKS) || Files.isSymbolicLink(dir)
                    } != true) continue
                val range = method.parameters[1].type.range.orElseThrow()
                fun offset(line: Int, column: Int): Int {
                    var start = 0
                    repeat(line - 1) { start = before.indexOf('\n', start) + 1 }
                    return start + column - 1
                }
                val lo = offset(range.begin.line, range.begin.column)
                val hi = offset(range.end.line, range.end.column) + 1
                val old = before.substring(lo, hi)
                if (old !in setOf("Random", "java.util.Random")) continue
                if (apply) Files.writeString(file, before.replaceRange(lo, hi, modernRandom))
                changes += Change(file, range.begin.line, "Keep the native constant crop decision without drawing RNG",
                    old, modernRandom, Confidence.MEDIUM, "forge-constant-native-bonemeal-decision")
            }
        }
        return PassResult(name, changes)
    }
}
