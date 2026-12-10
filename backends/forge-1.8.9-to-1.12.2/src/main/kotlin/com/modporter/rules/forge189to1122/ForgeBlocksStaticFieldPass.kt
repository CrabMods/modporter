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

/** SRG-identical static-final field transit for an explicitly bound Minecraft Blocks owner. */
internal class ForgeBlocksStaticFieldPass : Pass {
    override val name = "Forge vanilla Blocks fields"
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
    private data class Field(val target: String, val srg: String, val descriptor: String)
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
                    else skipped += "Unparsed Java prevents safe Blocks owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        val projectBlocks = sources.any { s ->
            s.pkg == "net.minecraft.init" && s.unit.types.any { it.nameAsString == ownerSimple }
        }
        if (projectBlocks) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a competing Minecraft Blocks owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner) continue
            val accesses = unit.findAll(FieldAccessExpr::class.java).filter {
                val scope = it.scope as? NameExpr
                scope?.nameAsString == ownerSimple && it.nameAsString in fields
            }
            if (accesses.isEmpty()) continue
            // Deliberately require an explicit owner import. Mixed wildcard/static or lexical shadowing
            // is otherwise possible even when the text lexes as Blocks.field.
            if (unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == ownerSimple) } ||
                hasCompetingName(unit)) {
                skipped += "Ambiguous Blocks qualifier in ${source.path}; kept unchanged"
                continue
            }
            val edits = mutableListOf<Edit>()
            for (access in accesses) {
                val decl = access.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                if (decl == null || decl.parentNode.orElse(null) !== unit ||
                    generateSequence<Node>(access.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } ||
                    !safeHierarchy(TypeScope(source, decl), classes, mutableSetOf())) {
                    skipped += "Unresolved or shadowed Blocks qualifier in ${source.path}:${access.begin.map { it.line }.orElse(0)}"
                    continue
                }
                val old = access.nameAsString
                val field = fields.getValue(old)
                val range = access.name.range.orElse(null) ?: continue
                val offset = source.offset(range, old) ?: continue
                edits += Edit(offset, Change(source.path, range.begin.line,
                    "Rename $owner static field with unchanged ${field.srg}:${field.descriptor}",
                    old, field.target, Confidence.HIGH, "forge189-minecraft-blocks-field"))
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
        node.findAll(SimpleName::class.java).any {
            it.identifier == ownerSimple && it.parentNode.orElse(null) !is NameExpr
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
        if (name.contains('.')) return name.takeIf { it in classes || it in knownPlatformRoots }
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
        const val owner = "net.minecraft.init.Blocks"
        const val ownerSimple = "Blocks"
        val ignored = setOf(".git", ".gradle", "build")
        // Checked against old API hierarchy: no mapped field or nested class named Blocks.
        val knownPlatformRoots = setOf("java.lang.Object", "net.minecraft.world.gen.feature.WorldGenerator",
            "net.minecraftforge.fml.common.IWorldGenerator")
        val fields = mapOf(
            "air" to Field("AIR", "field_150350_a", "Lnet/minecraft/block/Block;"),
            "log" to Field("LOG", "field_150364_r", "Lnet/minecraft/block/Block;"),
            "leaves" to Field("LEAVES", "field_150362_t", "Lnet/minecraft/block/BlockLeaves;"),
            "netherrack" to Field("NETHERRACK", "field_150424_aL", "Lnet/minecraft/block/Block;")
        )
    }
}
