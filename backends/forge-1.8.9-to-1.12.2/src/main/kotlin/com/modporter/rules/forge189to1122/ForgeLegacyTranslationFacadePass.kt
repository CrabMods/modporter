package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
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

/** Move the native common translation facade without changing keys, format arguments, resources, or GUI locale. */
internal class ForgeLegacyTranslationFacadePass : Pass {
    override val name = "Forge common legacy translation facade"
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
                    else skipped += "Unparsed Java prevents safe translation facade owner resolution: $path"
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
                qualify(s.pkg, it.nameAsString) in setOf(owner, target)
            } }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing common translation facade owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner ||
                unit.imports.any { (!it.isAsterisk && it.name.identifier == targetSimple) ||
                    (it.isStatic && (it.isAsterisk || it.name.identifier in protectedNames)) } ||
                hasCompetingName(unit)) continue
            val uses = unit.findAll(SimpleName::class.java).filter { it.identifier == ownerSimple }
            if (uses.isEmpty() || !uses.all { symbol ->
                val expr = symbol.parentNode.orElse(null) as? NameExpr ?: return@all false
                val call = expr.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
                val decl = expr.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                    ?: return@all false
                call.scope.orElse(null) === expr && !call.typeArguments.isPresent && exactSignature(call) &&
                    decl.parentNode.orElse(null) === unit &&
                    generateSequence<Node>(expr.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .none { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } &&
                    safeHierarchy(TypeScope(source, decl), classes, mutableSetOf())
            }) continue

            val range = imports.single().name.range.orElse(null) ?: continue
            val offset = source.offset(range, owner) ?: continue
            val edits = mutableListOf(Edit(offset, Change(source.path, range.begin.line,
                "Relocate native common translation facade (not client resources I18n)",
                owner, target, Confidence.HIGH, rule)))
            for (symbol in uses) {
                val sr = symbol.range.orElse(null) ?: break
                val so = source.offset(sr, ownerSimple) ?: break
                edits += Edit(so, Change(source.path, sr.begin.line, "Keep exact native translation call",
                    ownerSimple, targetSimple, Confidence.HIGH, rule))
            }
            if (edits.size != uses.size + 1) continue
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

    private fun exactSignature(call: MethodCallExpr): Boolean = when (call.nameAsString) {
        "translateToLocal", "translateToFallback", "canTranslate" -> call.arguments.size == 1
        "translateToLocalFormatted" -> call.arguments.isNotEmpty()
        else -> false
    }

    private fun hasCompetingName(node: Node): Boolean =
        node.findAll(SimpleName::class.java).any {
            it.identifier == targetSimple ||
                (it.identifier == ownerSimple && it.parentNode.orElse(null) !is NameExpr)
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
        const val owner = "net.minecraft.util.StatCollector"
        const val target = "net.minecraft.util.text.translation.I18n"
        const val ownerSimple = "StatCollector"
        const val targetSimple = "I18n"
        const val rule = "forge189-common-translation-facade"
        val protectedNames = setOf(ownerSimple, targetSimple)
        val ignored = setOf(".git", ".gradle", "build")
        val knownPlatformRoots = setOf("java.lang.Object", "net.minecraft.item.Item", "net.minecraft.item.ItemArmor",
            "net.minecraft.client.gui.Gui", "net.minecraft.client.gui.GuiButton", "net.minecraft.client.gui.GuiScreen",
            "net.minecraft.client.gui.inventory.GuiContainer", "net.minecraft.creativetab.CreativeTabs")
    }
}
