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
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** SRG-identical static-final field transit for an explicitly bound Minecraft Items owner. */
internal class ForgeItemsStaticFieldPass : Pass {
    override val name = "Forge vanilla Items fields"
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
                    else skipped += "Unparsed Java prevents safe Items owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        val projectItems = sources.any { s ->
            s.pkg == "net.minecraft.init" && s.unit.types.any { it.nameAsString == ownerSimple }
        }
        if (projectItems) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a competing Minecraft Items owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner) continue
            val accesses = unit.findAll(FieldAccessExpr::class.java).filter {
                val scope = it.scope as? NameExpr
                scope?.nameAsString == ownerSimple && it.nameAsString in fields && !isWrite(it)
            }
            if (accesses.isEmpty()) continue
            // Deliberately require an explicit owner import. Mixed wildcard/static or lexical shadowing
            // is otherwise possible even when the text lexes as Items.field.
            if (unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == ownerSimple) } ||
                hasCompetingName(unit)) {
                skipped += "Ambiguous Items qualifier in ${source.path}; kept unchanged"
                continue
            }
            val edits = mutableListOf<Edit>()
            for (access in accesses) {
                val decl = access.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                if (decl == null || decl.parentNode.orElse(null) !== unit ||
                    generateSequence<Node>(access.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } ||
                    !safeHierarchy(TypeScope(source, decl), classes, mutableSetOf())) {
                    skipped += "Unresolved or shadowed Items qualifier in ${source.path}:${access.begin.map { it.line }.orElse(0)}"
                    continue
                }
                val old = access.nameAsString
                val field = fields.getValue(old)
                val range = access.name.range.orElse(null) ?: continue
                val offset = source.offset(range, old) ?: continue
                edits += Edit(offset, Change(source.path, range.begin.line,
                    "Rename $owner static field with unchanged ${field.srg}:${field.descriptor}",
                    old, field.target, Confidence.HIGH, "forge189-minecraft-items-field"))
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

    private fun isWrite(field: FieldAccessExpr): Boolean {
        var node: Node = field
        var parent = node.parentNode.orElse(null)
        while (parent is EnclosedExpr) {
            node = parent
            parent = node.parentNode.orElse(null)
        }
        return (parent is AssignExpr && parent.target === node) ||
            (parent is UnaryExpr && parent.operator in setOf(
                UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT
            ))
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
            val head = name.substringBefore('.')
            if (source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == head } ||
                source.unit.findAll(TypeParameter::class.java).any { it.nameAsString == head } ||
                qualify(source.pkg, head) in classes ||
                source.unit.imports.any { !it.isAsterisk && it.name.identifier == head }) return null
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
        const val owner = "net.minecraft.init.Items"
        const val ownerSimple = "Items"
        val ignored = setOf(".git", ".gradle", "build")
        // Checked against old API hierarchy: no mapped field or nested class named Items.
        val knownPlatformRoots = setOf("java.lang.Object", "net.minecraft.entity.passive.EntityTameable",
            "net.minecraft.entity.IRangedAttackMob", "net.minecraft.item.Item",
            "net.minecraft.item.crafting.IRecipe", "net.minecraft.client.renderer.entity.layers.LayerRenderer")
        val fields = mapOf(
            "arrow" to Field("ARROW", "field_151032_g", "Lnet/minecraft/item/Item;"),
            "bow" to Field("BOW", "field_151031_f", "Lnet/minecraft/item/ItemBow;"),
            "stick" to Field("STICK", "field_151055_y", "Lnet/minecraft/item/Item;"),
            "apple" to Field("APPLE", "field_151034_e", "Lnet/minecraft/item/Item;"),
            "bone" to Field("BONE", "field_151103_aS", "Lnet/minecraft/item/Item;"),
            "redstone" to Field("REDSTONE", "field_151137_ax", "Lnet/minecraft/item/Item;"),
            "gunpowder" to Field("GUNPOWDER", "field_151016_H", "Lnet/minecraft/item/Item;"),
            "glowstone_dust" to Field("GLOWSTONE_DUST", "field_151114_aO", "Lnet/minecraft/item/Item;"),
            "stone_sword" to Field("STONE_SWORD", "field_151052_q", "Lnet/minecraft/item/Item;"),
            "golden_sword" to Field("GOLDEN_SWORD", "field_151010_B", "Lnet/minecraft/item/Item;"),
            "leather" to Field("LEATHER", "field_151116_aA", "Lnet/minecraft/item/Item;"),
            "diamond" to Field("DIAMOND", "field_151045_i", "Lnet/minecraft/item/Item;"),
            "iron_ingot" to Field("IRON_INGOT", "field_151042_j", "Lnet/minecraft/item/Item;"),
            "water_bucket" to Field("WATER_BUCKET", "field_151131_as", "Lnet/minecraft/item/Item;")
        )
    }
}
