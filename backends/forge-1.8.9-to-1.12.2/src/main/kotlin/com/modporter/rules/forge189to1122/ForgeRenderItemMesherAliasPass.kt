package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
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

/** Import relocation for one closed native RenderItem local; never move reflective/escaping renderer identity. */
internal class ForgeRenderItemMesherAliasPass : Pass {
    override val name = "Forge native RenderItem mesher local"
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
                    else skipped += "Unparsed Java prevents safe RenderItem owner resolution: $path"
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
                qualify(s.pkg, it.nameAsString) in setOf(owner, target, minecraftOwner)
            } }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing RenderItem/Minecraft owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner ||
                unit.imports.count { !it.isAsterisk && !it.isStatic && it.name.identifier == minecraftSimple } != 1 ||
                unit.imports.none { !it.isAsterisk && !it.isStatic && it.nameAsString == minecraftOwner } ||
                unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier in setOf(ownerSimple, minecraftSimple)) }) continue

            val oldUses = unit.findAll(SimpleName::class.java).filter { it.identifier == ownerSimple }
            val aliasType = oldUses.singleOrNull()?.parentNode?.orElse(null) as? ClassOrInterfaceType ?: continue
            if (aliasType.scope.isPresent || aliasType.typeArguments.isPresent) continue
            val alias = aliasType.parentNode.orElse(null) as? VariableDeclarator ?: continue
            if (alias.type !== aliasType || alias.parentNode.orElse(null) !is VariableDeclarationExpr ||
                !nativeInitializer(alias.initializer.orElse(null) as? MethodCallExpr)) continue
            val method = alias.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val decl = alias.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            if (decl.parentNode.orElse(null) !== unit || method.parentNode.orElse(null) !== decl ||
                method.ancestorsHaveAnonymousClass(alias) || !safeHierarchy(TypeScope(source, decl), classes, mutableSetOf()) ||
                !closedReaders(method, alias)) continue
            val range = imports.single().name.range.orElse(null) ?: continue
            val offset = source.offset(range, owner) ?: continue
            val edits = listOf(Edit(offset, Change(source.path, range.begin.line,
                "Relocate closed native renderer local with exact mesher getter",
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

    private fun MethodDeclaration.ancestorsHaveAnonymousClass(node: Node): Boolean =
        generateSequence<Node>(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .takeWhile { it !== this }
            .any { it is TypeDeclaration<*> || (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }

    private fun zero(call: MethodCallExpr?, name: String): Boolean =
        call != null && call.nameAsString == name && call.arguments.isEmpty() && !call.typeArguments.isPresent

    private fun nativeInitializer(call: MethodCallExpr?): Boolean {
        if (!zero(call, "getRenderItem")) return false
        val minecraft = call?.scope?.orElse(null) as? MethodCallExpr ?: return false
        return zero(minecraft, "getMinecraft") &&
            (minecraft.scope.orElse(null) as? NameExpr)?.nameAsString == minecraftSimple
    }

    private fun closedReaders(method: MethodDeclaration, alias: VariableDeclarator): Boolean {
        val name = alias.nameAsString
        if (method.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } != 1 ||
            method.findAll(Parameter::class.java).any { it.nameAsString == name }) return false
        val reads = method.findAll(NameExpr::class.java).filter { it.nameAsString == name }
        return reads.isNotEmpty() && reads.all {
            val reader = it.parentNode.orElse(null) as? MethodCallExpr
            zero(reader, "getItemModelMesher") && reader?.scope?.orElse(null) === it &&
                !method.ancestorsHaveAnonymousClass(it)
        }
    }

    private fun hasCompetingName(node: Node): Boolean =
        node.findAll(SimpleName::class.java).any {
            it.identifier == minecraftSimple && it.parentNode.orElse(null) !is NameExpr &&
                it.parentNode.orElse(null) !is ClassOrInterfaceType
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
        const val owner = "net.minecraft.client.renderer.entity.RenderItem"
        const val target = "net.minecraft.client.renderer.RenderItem"
        const val ownerSimple = "RenderItem"
        const val minecraftOwner = "net.minecraft.client.Minecraft"
        const val minecraftSimple = "Minecraft"
        const val rule = "forge189-render-item-mesher-alias"
        val ignored = setOf(".git", ".gradle", "build")
        val knownPlatformRoots = setOf("java.lang.Object")
    }
}
