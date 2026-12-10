package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Preserve exact Entity.field_70170_p accesses on a closed native receiver hierarchy. */
internal class ForgeEntityWorldFieldPass : Pass {
    override val name = "Forge Entity world field"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private data class Source(val file: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val lines = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun offset(range: Range): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != old.length) return null
            val i = lines.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return i.takeIf { it >= 0 && text.startsWith(old, it) }
        }
    }
    private data class Local(val source: Source, val declaration: ClassOrInterfaceDeclaration)
    private enum class Bound { ENTITY, SAFE_NON_ENTITY, UNKNOWN }
    private data class Edit(val offset: Int, val change: Change)

    private fun run(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { file ->
                    Files.isRegularFile(file, NOFOLLOW_LINKS) && file.fileName.toString().endsWith(".java") &&
                        project.relativize(file).none { it.toString() in ignored }
                }.sorted().forEach { file ->
                    val text = Files.readString(file)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(file, text, unit)
                    else skipped += "Unparsed Java prevents safe Entity field hierarchy resolution: $file"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        val types = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { Local(s, it) }
        }.groupBy { qualify(it.source.pkg, it.declaration.nameAsString) }
        val competingNative = sources.any { s ->
            s.unit.types.any { qualify(s.pkg, it.nameAsString) in platform }
        }
        if (competingNative) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a competing native Entity hierarchy owner"))

        val changes = mutableListOf<Change>()
        val indexed = mutableMapOf<String, Bound>()
        for (source in sources) {
            val edits = mutableListOf<Edit>()
            for (field in source.unit.findAll(FieldAccessExpr::class.java)) {
                if (field.nameAsString != old) continue
                val receiver = field.scope as? ThisExpr ?: continue
                if (receiver.typeName.isPresent) continue
                val type = field.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                if (type.parentNode.orElse(null) !== source.unit ||
                    generateSequence<Node>(field.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) continue
                val bound = classify(Local(source, type), types, indexed, mutableSetOf())
                if (bound != Bound.ENTITY) {
                    if (bound == Bound.UNKNOWN) skipped += "Unproven or shadowed Entity world field in ${source.file}:${field.begin.map { it.line }.orElse(0)}"
                    continue
                }
                val range = field.name.range.orElse(null) ?: continue
                val offset = source.offset(range) ?: continue
                edits += Edit(offset, Change(source.file, range.begin.line,
                    "Rename inherited native Entity.field_70170_p:Lnet/minecraft/world/World;",
                    old, target, Confidence.HIGH, "forge189-entity-world-field"))
            }
            if (write && edits.isNotEmpty()) {
                try {
                    var result = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        result = result.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.file, result)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.file}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun classify(local: Local, types: Map<String, List<Local>>, memo: MutableMap<String, Bound>,
                         active: MutableSet<String>): Bound {
        val node = local.declaration
        val fq = qualify(local.source.pkg, node.nameAsString)
        if (types[fq]?.size != 1) return Bound.UNKNOWN
        memo[fq]?.let { return it }
        if (!active.add(fq)) return Bound.UNKNOWN

        fun typeBinding(type: ClassOrInterfaceType): Bound {
            val name = resolve(local.source, type.nameWithScope, types.keys) ?: return Bound.UNKNOWN
            return platform[name] ?: types[name]?.singleOrNull()?.let { classify(it, types, memo, active) } ?: Bound.UNKNOWN
        }
        val result = when {
            node.fields.any { f -> f.variables.any { it.nameAsString == old || it.nameAsString == target } } -> Bound.UNKNOWN
            node.isInterface -> if (node.extendedTypes.all { typeBinding(it) == Bound.SAFE_NON_ENTITY }) Bound.SAFE_NON_ENTITY else Bound.UNKNOWN
            node.implementedTypes.any { typeBinding(it) != Bound.SAFE_NON_ENTITY } -> Bound.UNKNOWN
            node.extendedTypes.isEmpty() -> Bound.SAFE_NON_ENTITY
            node.extendedTypes.size == 1 -> typeBinding(node.extendedTypes.single())
            else -> Bound.UNKNOWN
        }
        active.remove(fq)
        memo[fq] = result
        return result
    }

    private fun resolve(source: Source, name: String, localTypes: Set<String>): String? {
        if (name.contains('.')) {
            val head = name.substringBefore('.')
            if (source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == head } ||
                source.unit.findAll(TypeParameter::class.java).any { it.nameAsString == head } ||
                qualify(source.pkg, head) in localTypes ||
                source.unit.imports.any { !it.isAsterisk && it.name.identifier == head }) return null
            return name.takeIf { it in localTypes || it in platform }
        }
        if (source.unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString == name && it.parentNode.orElse(null) !== source.unit
            } || source.unit.findAll(TypeParameter::class.java).any { it.nameAsString == name }) return null
        val imports = source.unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == name }
        if (imports.size == 1) return imports.single().nameAsString
        if (imports.isNotEmpty() || source.unit.imports.any { it.isAsterisk }) return null
        val inPackage = qualify(source.pkg, name)
        return when {
            inPackage in localTypes -> inPackage
            name == "Object" -> "java.lang.Object"
            else -> null
        }
    }

    private fun qualify(pkg: String, type: String) = if (pkg.isEmpty()) type else "$pkg.$type"

    private companion object {
        const val old = "worldObj"
        const val target = "world"
        val ignored = setOf(".git", ".gradle", "build")
        // Exact, audited native roots. Source-owned classes and interfaces get a recursive proof;
        // arbitrary external ancestors are not inferred by namespace or class name prefix.
        val platform = mapOf(
            "net.minecraft.entity.Entity" to Bound.ENTITY,
            "net.minecraft.entity.passive.EntityHorse" to Bound.ENTITY,
            "net.minecraft.entity.passive.EntityTameable" to Bound.ENTITY,
            "net.minecraft.entity.projectile.EntityArrow" to Bound.ENTITY,
            "net.minecraft.entity.IRangedAttackMob" to Bound.SAFE_NON_ENTITY,
            "java.lang.Object" to Bound.SAFE_NON_ENTITY
        )
    }
}
