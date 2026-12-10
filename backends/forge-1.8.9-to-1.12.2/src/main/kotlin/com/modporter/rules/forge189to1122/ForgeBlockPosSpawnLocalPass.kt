package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Move only a native spawn-position local whose identity and concrete type never escape. */
internal class ForgeBlockPosSpawnLocalPass : Pass {
    override val name = "Forge native spawn position scalar local"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = process(projectDir, false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()

        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) return null
            val start = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(token, it) }
        }
    }
    private data class TypeScope(val source: Source, val type: ClassOrInterfaceDeclaration)
    private data class Edit(val offset: Int, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { path ->
                    Files.isRegularFile(path, NOFOLLOW_LINKS) && path.fileName.toString().endsWith(".java") &&
                        project.relativize(path).none { it.toString() in ignored }
                }.sorted().forEach { path ->
                    val text = Files.readString(path)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(path, text, unit)
                    else skipped += "Unparsed Java prevents safe BlockPos spawn owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        if (sources.any { s -> s.unit.types.any {
                qualify(s.pkg, it.nameAsString) in nativeTypes
            } }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing BlockPos spawn owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner ||
                unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier in protectedNames) }) continue
            val names = unit.findAll(SimpleName::class.java)
            val oldUse = names.filter { it.identifier == ownerSimple }.singleOrNull() ?: continue
            val type = oldUse.parentNode.orElse(null) as? ClassOrInterfaceType ?: continue
            val alias = type.parentNode.orElse(null) as? VariableDeclarator ?: continue
            val method = alias.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val declaring = alias.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                ?: continue
            if (type.scope.isPresent || type.typeArguments.isPresent || alias.type !== type ||
                alias.parentNode.orElse(null) !is VariableDeclarationExpr || declaring.parentNode.orElse(null) !== unit ||
                method.parentNode.orElse(null) !== declaring || !lexicallyDirect(alias, method) ||
                !safeHierarchy(TypeScope(source, declaring), classes, mutableSetOf()) ||
                !isNativeProducer(unit, method, alias.initializer.orElse(null)) ||
                !closedAliases(unit, method, alias)) continue

            val range = imports.single().name.range.orElse(null) ?: continue
            val offset = source.offset(range, owner) ?: continue
            val edits = listOf(Edit(offset, Change(source.path, range.begin.line,
                "Relocate native BlockPos used solely as a coordinate/null-tested spawn local",
                owner, target, Confidence.HIGH, rule)))
            if (write && edits.isNotEmpty()) {
                try {
                    var result = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        result = result.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.path, result)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.path}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun lexicallyDirect(node: Node, method: MethodDeclaration): Boolean =
        generateSequence<Node>(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .takeWhile { it !== method }
            .none { it is TypeDeclaration<*> || (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) ||
                it is com.github.javaparser.ast.expr.LambdaExpr }

    private fun isNativeProducer(unit: CompilationUnit, method: MethodDeclaration, raw: Node?): Boolean {
        val call = raw as? MethodCallExpr ?: return false
        if (call.typeArguments.isPresent) return false
        val actor = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val param = method.parameters.singleOrNull { it.nameAsString == actor } ?: return false
        if (param.isVarArgs || method.findAll(VariableDeclarator::class.java).any { it.nameAsString == actor } ||
            method.findAll(Parameter::class.java).count { it.nameAsString == actor } != 1) return false
        val simple = when (call.nameAsString) {
            "getBedLocation" -> {
                if (call.arguments.size != 1 || (call.arguments[0] as? IntegerLiteralExpr)?.value != "0") return false
                "EntityPlayer"
            }
            "getSpawnPoint" -> {
                if (call.arguments.isNotEmpty()) return false
                "World"
            }
            else -> return false
        }
        val expected = if (simple == "World") nativeWorld else nativePlayer
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == simple }
        return param.type.asString() == simple && imports.size == 1 && imports.single().nameAsString == expected
    }

    private fun closedAliases(unit: CompilationUnit, method: MethodDeclaration, alias: VariableDeclarator): Boolean {
        val name = alias.nameAsString
        if (method.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } != 1 ||
            method.findAll(Parameter::class.java).any { it.nameAsString == name }) return false
        val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == name }
        return uses.isNotEmpty() && uses.all { use ->
            if (!lexicallyDirect(use, method)) return@all false
            var expr: Node = use
            var parent = expr.parentNode.orElse(null)
            while (parent is EnclosedExpr) {
                expr = parent
                parent = expr.parentNode.orElse(null)
            }
            when (parent) {
                is MethodCallExpr -> parent.scope.orElse(null) === expr && parent.nameAsString in getters &&
                    parent.arguments.isEmpty() && !parent.typeArguments.isPresent
                is AssignExpr -> parent.target === expr && parent.operator == AssignExpr.Operator.ASSIGN &&
                    (parent.parentNode.orElse(null) as? ExpressionStmt)?.expression === parent &&
                    isNativeProducer(unit, method, parent.value)
                is BinaryExpr -> parent.operator in nullChecks &&
                    ((parent.left === expr && parent.right is NullLiteralExpr) ||
                     (parent.right === expr && parent.left is NullLiteralExpr))
                else -> false
            }
        }
    }

    private fun hasCompetingName(node: Node): Boolean =
        node.findAll(SimpleName::class.java).any {
            it.identifier in protectedNames && it.parentNode.orElse(null) !is ClassOrInterfaceType &&
                it.parentNode.orElse(null) !is NameExpr
        }

    private fun safeHierarchy(scope: TypeScope, classes: Map<String, List<TypeScope>>, chain: MutableSet<String>): Boolean {
        val fq = qualify(scope.source.pkg, scope.type.nameAsString)
        if (!chain.add(fq)) return false
        val result = !hasCompetingName(scope.type) && (scope.type.extendedTypes + scope.type.implementedTypes).all { parent ->
            val resolved = boundParent(scope.source, parent, classes) ?: return@all false
            val local = classes[resolved]
            if (local != null) local.size == 1 && safeHierarchy(local.single(), classes, chain)
            else resolved in knownPlatformRoots
        }
        chain.remove(fq)
        return result
    }

    private fun boundParent(source: Source, type: ClassOrInterfaceType, classes: Map<String, List<TypeScope>>): String? {
        val name = type.nameWithScope
        if (name.contains('.')) {
            val first = name.substringBefore('.')
            if (source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == first } ||
                source.unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString == first } ||
                qualify(source.pkg, first) in classes ||
                source.unit.imports.any { !it.isAsterisk && it.name.identifier == first }) return null
            return name.takeIf { it in classes || it in knownPlatformRoots }
        }
        if (source.unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString == name && it.parentNode.orElse(null) !== source.unit
            }) return null
        val imports = source.unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == name }
        if (imports.size == 1) return imports.single().nameAsString
        if (imports.isNotEmpty()) return null
        if (source.unit.imports.any { it.isAsterisk && !it.isStatic }) return null
        val local = qualify(source.pkg, name)
        return when {
            local in classes -> local
            name == "Object" -> "java.lang.Object"
            else -> null
        }
    }

    private fun qualify(pkg: String, simple: String) = if (pkg.isEmpty()) simple else "$pkg.$simple"

    private companion object {
        const val owner = "net.minecraft.util.BlockPos"
        const val target = "net.minecraft.util.math.BlockPos"
        const val ownerSimple = "BlockPos"
        const val nativeWorld = "net.minecraft.world.World"
        const val nativePlayer = "net.minecraft.entity.player.EntityPlayer"
        const val rule = "forge189-blockpos-spawn-local"
        val nativeTypes = setOf(owner, target, nativeWorld, nativePlayer)
        val protectedNames = setOf(ownerSimple, "World", "EntityPlayer")
        val getters = setOf("getX", "getY", "getZ")
        val nullChecks = setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS)
        val ignored = setOf(".git", ".gradle", "build")
        val knownPlatformRoots = setOf("java.lang.Object")
    }
}
