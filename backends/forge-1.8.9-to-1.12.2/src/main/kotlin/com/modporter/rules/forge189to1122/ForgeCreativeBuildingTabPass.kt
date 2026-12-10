package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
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

/** SRG-identical static-final field transit for an explicitly bound Minecraft CreativeTabs owner. */
internal class ForgeCreativeBuildingTabPass : Pass {
    override val name = "Forge vanilla building blocks creative tab"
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
                    else skipped += "Unparsed Java prevents safe CreativeTabs owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        val projectOwner = sources.any { s ->
            s.pkg == "net.minecraft.creativetab" && s.unit.types.any { it.nameAsString == ownerSimple }
        }
        if (projectOwner) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a competing Minecraft CreativeTabs owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner) continue
            val accesses = unit.findAll(FieldAccessExpr::class.java).filter {
                val scope = it.scope as? NameExpr
                scope?.nameAsString == ownerSimple && it.nameAsString in fields && !isWrite(it) && provenRead(it)
            }
            if (accesses.isEmpty()) continue
            // Deliberately require an explicit owner import. Mixed wildcard/static or lexical shadowing
            // is otherwise possible even when the text lexes as CreativeTabs.field.
            if (unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == ownerSimple) } ||
                hasCompetingName(unit)) {
                skipped += "Ambiguous CreativeTabs qualifier in ${source.path}; kept unchanged"
                continue
            }
            val edits = mutableListOf<Edit>()
            for (access in accesses) {
                val decl = access.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                if (decl == null || decl.parentNode.orElse(null) !== unit ||
                    generateSequence<Node>(access.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } ||
                    !safeHierarchy(TypeScope(source, decl), classes, mutableSetOf()) ||
                    !nativeBlockSetter(source, decl, classes, access)) {
                    skipped += "Unresolved or shadowed CreativeTabs qualifier in ${source.path}:${access.begin.map { it.line }.orElse(0)}"
                    continue
                }
                val old = access.nameAsString
                val field = fields.getValue(old)
                val range = access.name.range.orElse(null) ?: continue
                val offset = source.offset(range, old) ?: continue
                edits += Edit(offset, Change(source.path, range.begin.line,
                    "Rename $owner static field with unchanged ${field.srg}:${field.descriptor}",
                    old, field.target, Confidence.HIGH, "forge189-building-creative-tab"))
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

    // Only the verified native Block setter, not arbitrary creative-tab mutation/escape.
    private fun provenRead(field: FieldAccessExpr): Boolean {
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val receiver = call.scope.orElse(null) as? ThisExpr ?: return false
        return !receiver.typeName.isPresent && call.arguments.size == 1 && call.arguments[0] === field &&
            !call.typeArguments.isPresent && call.nameAsString == "setCreativeTab"
    }

    private fun nativeBlockSetter(source: Source, type: ClassOrInterfaceDeclaration,
                                  classes: Map<String, List<TypeScope>>, access: FieldAccessExpr): Boolean {
        val constructor = access.findAncestor(ConstructorDeclaration::class.java).orElse(null) ?: return false
        if (constructor.parentNode.orElse(null) !== type ||
            type.findAll(MethodDeclaration::class.java).any { it.nameAsString == "setCreativeTab" }) return false
        val parent = type.extendedTypes.singleOrNull() ?: return false
        return boundParent(source, parent, classes) == blockOwner && blockOwner !in classes
    }

    private fun isWrite(field: FieldAccessExpr): Boolean {
        var expr: Node = field
        var parent = expr.parentNode.orElse(null)
        while (parent is EnclosedExpr) {
            expr = parent
            parent = expr.parentNode.orElse(null)
        }
        return (parent is AssignExpr && parent.target === expr) ||
            (parent is UnaryExpr && parent.operator in increments)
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
        const val owner = "net.minecraft.creativetab.CreativeTabs"
        const val ownerSimple = "CreativeTabs"
        val ignored = setOf(".git", ".gradle", "build")
        val increments = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
        const val blockOwner = "net.minecraft.block.Block"
        val knownPlatformRoots = setOf("java.lang.Object", blockOwner)
        private const val descriptor = "Lnet/minecraft/creativetab/CreativeTabs;"
        val fields = mapOf("tabBlock" to Field("BUILDING_BLOCKS", "field_78030_b", descriptor))
    }
}
