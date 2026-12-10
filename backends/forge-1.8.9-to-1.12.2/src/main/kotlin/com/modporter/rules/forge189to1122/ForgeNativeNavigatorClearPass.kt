package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Same mapped PathNavigate path clear for a closed native navigator receiver. */
internal class ForgeNativeNavigatorClearPass : Pass {
    override val name = "Forge native entity navigation clear"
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
                    else skipped += "Unparsed Java prevents safe native navigator resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        if (sources.any { s -> s.unit.types.any { qualify(s.pkg, it.nameAsString) in protectedTypes } }) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a competing Minecraft entity owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val calls = unit.findAll(MethodCallExpr::class.java).filter { call ->
                val access = call.scope.orElse(null) as? FieldAccessExpr ?: return@filter false
                val receiver = access.scope as? ThisExpr ?: return@filter false
                !receiver.typeName.isPresent && access.nameAsString == navigator &&
                    call.nameAsString == oldMethod && call.arguments.isEmpty() && !call.typeArguments.isPresent
            }
            if (calls.isEmpty()) continue
            val edits = mutableListOf<Edit>()
            for (call in calls) {
                val decl = call.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                if (decl == null || decl.parentNode.orElse(null) !== unit ||
                    generateSequence<Node>(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } ||
                    !safeHierarchy(TypeScope(source, decl), classes, mutableSetOf()) ||
                    !hasNativeEntityRoot(TypeScope(source, decl), classes, mutableSetOf())) {
                    skipped += "Unresolved or shadowed native navigation receiver in ${source.path}:${call.begin.map { it.line }.orElse(0)}"
                    continue
                }
                val range = call.name.range.orElse(null) ?: continue
                val offset = source.offset(range, oldMethod) ?: continue
                edits += Edit(offset, Change(source.path, range.begin.line,
                    "Keep native PathNavigate clear func_75499_g()V on field_70699_by",
                    oldMethod, "clearPath", Confidence.HIGH, rule))
            }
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

    private fun hasCompetingName(node: Node): Boolean =
        node.findAll(FieldDeclaration::class.java).any { d -> d.variables.any { it.nameAsString == navigator } } ||
        node.findAll(MethodDeclaration::class.java).any { it.nameAsString in factoryNames } ||
        node.findAll(AssignExpr::class.java).any { a -> when (val expr = a.target) {
            is NameExpr -> expr.nameAsString == navigator
            is FieldAccessExpr -> expr.nameAsString == navigator
            else -> false
        } }

    private fun hasNativeEntityRoot(scope: TypeScope, classes: Map<String, List<TypeScope>>, chain: MutableSet<String>): Boolean {
        val name = qualify(scope.source.pkg, scope.type.nameAsString)
        if (!chain.add(name)) return false
        val parent = scope.type.extendedTypes.singleOrNull() ?: return false
        val resolved = boundParent(scope.source, parent, classes) ?: return false
        if (resolved in nativeEntityTypes) return true
        val local = classes[resolved]?.singleOrNull() ?: return false
        return hasNativeEntityRoot(local, classes, chain)
    }

    private fun safeHierarchy(scope: TypeScope, classes: Map<String, List<TypeScope>>, chain: MutableSet<String>): Boolean {
        val fq = qualify(scope.source.pkg, scope.type.nameAsString)
        if (!chain.add(fq)) return false
        val result = !hasCompetingName(scope.type) && (scope.type.extendedTypes + scope.type.implementedTypes).all { parent ->
            val resolved = boundParent(scope.source, parent, classes) ?: return@all false
            val local = classes[resolved]
            if (local != null) local.size == 1 && safeHierarchy(local.single(), classes, chain)
            else resolved in platformTypes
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
            return name.takeIf { it in classes || it in platformTypes }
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
        const val navigator = "navigator"
        const val oldMethod = "clearPathEntity"
        const val rule = "forge189-native-navigator-clear"
        val ignored = setOf(".git", ".gradle", "build")
        val factoryNames = setOf("getNewNavigator", "createNavigator")
        val nativeEntityTypes = setOf("net.minecraft.entity.passive.EntityTameable", "net.minecraft.entity.passive.EntityAnimal",
            "net.minecraft.entity.EntityAgeable", "net.minecraft.entity.EntityCreature", "net.minecraft.entity.EntityLiving")
        val platformTypes = nativeEntityTypes + "java.lang.Object"
        val protectedTypes = platformTypes + setOf("net.minecraft.pathfinding.PathNavigate",
            "net.minecraft.pathfinding.PathNavigateGround", "net.minecraft.pathfinding.PathNavigateClimber",
            "net.minecraft.pathfinding.PathNavigateSwimmer", "net.minecraft.pathfinding.PathNavigateFlying")
    }
}
