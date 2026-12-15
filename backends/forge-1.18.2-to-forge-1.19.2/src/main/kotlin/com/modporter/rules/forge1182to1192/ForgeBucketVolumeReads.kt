package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.ReturnStmt
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Both Forge releases declare the same public static final int constant.
 * Move only its type qualifier. A value-qualified field access may evaluate
 * user code even when the field is a constant, and is not this contract.
 */
internal class ForgeBucketVolumeReads private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeBucketVolumeReads? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeBucketVolumeReads(output)
        }
    }

    override val name = "Forge bucket volume constants"
    override val order = 28
    private val rule = "forge-native-bucket-volume-constant"
    override val registeredRuleIds = setOf(rule)
    private val before = "FluidAttributes"
    private val after = "FluidType"
    private val field = "BUCKET_VOLUME"
    private val source = "net.minecraftforge.fluids.$before"
    private val target = "net.minecraftforge.fluids.$after"
    private val reserved = setOf(before, after, field)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val java = project.resolve("src/main/java")
        if (listOf(project.resolve("src"), java.parent, java).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1))
        val owners by lazy { collectOwners(project, java) }
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(java).use { paths ->
            for (path in paths.sorted().toList()) {
                if (!path.fileName.toString().endsWith(".java") || !Files.isRegularFile(path, NOFOLLOW_LINKS)) continue
                val text = Files.readString(path)
                if (source !in text || field !in text) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    skipped += "${project.relativize(path)}: invalid bucket volume source"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                if (unit.imports.none { it.nameAsString == source || it.nameAsString == "$source.$field" }) continue
                val plan = plan(path, text, unit, owners)
                if (plan == null) {
                    skipped += "${project.relativize(path)}: unproved Forge bucket volume binding"
                    continue
                }
                if (apply) output.writeString(path, plan.first)
                changes += plan.second
            }
        }
        return PassResult(name, changes, skipped = skipped, acceptedMatches = changes.map { it.ruleId })
    }

    private fun collectOwners(project: Path, java: Path): Set<String>? {
        val generated = project.resolve("src/generated/java")
        val src = project.resolve("src")
        val unknown = try {
            Files.walk(src).use { paths ->
                paths.anyMatch { path ->
                    if (path.startsWith(src.resolve("test")) || path.startsWith(src.resolve("main/resources")) ||
                        path.startsWith(src.resolve("generated/resources"))) return@anyMatch false
                    Files.isSymbolicLink(path) || when (path.fileName.toString().substringAfterLast('.', "")) {
                        "java" -> !path.startsWith(java) && !path.startsWith(generated)
                        "kt", "kts", "groovy", "scala", "class" -> true
                        else -> false
                    }
                }
            }
        } catch (_: Exception) {
            return null
        }
        if (unknown) return null
        return sourceDeclaredOwners(project, java)?.mapTo(mutableSetOf()) { it.javaLookupKey() }
    }

    private fun plan(
        path: Path, text: String, unit: CompilationUnit, owners: Set<String>?,
    ): Pair<String, List<Change>>? {
        if (owners == null || sourceOwnsQualifiedType(owners, source) || sourceOwnsQualifiedType(owners, target) ||
            !unambiguousRoot(unit, text, owners, "net", true)) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() ||
            owner.typeParameters.isNotEmpty() || unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            unit.findAll(AnnotationExpr::class.java).isNotEmpty()) return null
        val selected = unit.imports.singleOrNull {
            !it.isAsterisk && (if (it.isStatic) it.nameAsString == "$source.$field" else it.nameAsString == source)
        } ?: return null
        if (unit.imports.any { it !== selected && it.isStatic }) return null
        val root = if (selected.isStatic) {
            selected.name.qualifier.orElse(null) ?: return null
        } else selected.name
        for (part in unit.findAll(Name::class.java)) {
            if (part.identifier.javaLookupKey() in reserved && part !== selected.name && part !== root) return null
        }
        val positions = mutableListOf<Node>(root)
        var uses = 0
        for (id in unit.findAll(SimpleName::class.java)) {
            val key = id.identifier.javaLookupKey()
            if (key !in reserved) continue
            if (key != id.identifier) return null
            val parent = id.parentNode.orElse(null)
            if (selected.isStatic) {
                if (key != field || parent !is NameExpr || !plainValue(parent)) return null
                uses++
            } else if (key == before && parent is NameExpr) {
                val read = parent.parentNode.orElse(null) as? FieldAccessExpr ?: return null
                if (read.scope !== parent || read.nameAsString != field || read.typeArguments.isPresent ||
                    !plainValue(read)) return null
                positions += id
                uses++
            } else {
                if (key != field || parent !is FieldAccessExpr ||
                    (parent.scope as? NameExpr)?.nameAsString != before) return null
            }
        }
        if (uses == 0) return null

        val offsets = mutableListOf(0)
        text.forEachIndexed { index, ch -> if (ch == '\n') offsets += index + 1 }
        val changes = sortedMapOf<Int, Change>()
        for (node in positions) {
            val end = node.end.orElse(null) ?: return null
            val line = offsets.getOrNull(end.line - 1) ?: return null
            val at = line + end.column - before.length
            if (at < line || at in changes || !text.startsWith(before, at)) return null
            changes[at] = Change(path, end.line, "Keep the native Forge bucket volume constant",
                before, after, Confidence.HIGH, rule)
        }
        val revised = StringBuilder(text)
        for (at in changes.keys.reversed()) revised.replace(at, at + before.length, after)
        return revised.toString() to changes.values.toList()
    }

    private fun plainValue(expression: Expression): Boolean {
        var value = expression
        while (true) {
            when (val parent = value.parentNode.orElse(null)) {
                is EnclosedExpr -> value = parent
                is ReturnStmt -> return parent.expression.orElse(null) === value
                is VariableDeclarator -> return parent.initializer.orElse(null) === value
                is BinaryExpr -> return parent.left === value || parent.right === value
                is ConditionalExpr -> return parent.thenExpr === value || parent.elseExpr === value
                is MethodCallExpr -> return parent.arguments.any { it === value }
                is ObjectCreationExpr -> return parent.arguments.any { it === value }
                else -> return false
            }
        }
    }
}
