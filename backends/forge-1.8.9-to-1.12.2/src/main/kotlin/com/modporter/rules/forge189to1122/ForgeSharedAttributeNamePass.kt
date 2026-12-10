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
import com.github.javaparser.ast.expr.MethodCallExpr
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

/** Exact shared singleton name lookup, never infer dynamic IAttribute dispatch. */
internal class ForgeSharedAttributeNamePass : Pass {
    override val name = "Forge native shared attribute name accessor"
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
                    else skipped += "Unparsed Java prevents safe attribute owner resolution: $path"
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
            s.pkg == "net.minecraft.entity" && s.unit.types.any { it.nameAsString == ownerSimple }
        }
        if (projectOwner) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a competing Minecraft SharedMonsterAttributes owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner) continue
            val calls = unit.findAll(MethodCallExpr::class.java).filter { call ->
                val access = call.scope.orElse(null) as? FieldAccessExpr ?: return@filter false
                val ownerRef = access.scope as? NameExpr ?: return@filter false
                ownerRef.nameAsString == ownerSimple && access.nameAsString in fields &&
                    call.nameAsString == oldMethod && call.arguments.isEmpty() && !call.typeArguments.isPresent
            }
            if (calls.isEmpty()) continue
            // Deliberately require an explicit owner import. Mixed wildcard/static or lexical shadowing
            // is otherwise possible even when the text lexes as SharedMonsterAttributes.field.
            if (unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == ownerSimple) } ||
                hasCompetingName(unit)) {
                skipped += "Ambiguous attribute qualifier in ${source.path}; kept unchanged"
                continue
            }
            val edits = mutableListOf<Edit>()
            for (call in calls) {
                val decl = call.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                if (decl == null || decl.parentNode.orElse(null) !== unit ||
                    generateSequence<Node>(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } ||
                    !safeHierarchy(TypeScope(source, decl), classes, mutableSetOf())) {
                    skipped += "Unresolved or shadowed native shared attribute qualifier in ${source.path}:${call.begin.map { it.line }.orElse(0)}"
                    continue
                }
                val access = call.scope.orElse(null) as FieldAccessExpr
                val old = access.nameAsString
                val field = fields.getValue(old)
                val fieldRange = access.name.range.orElse(null) ?: continue
                val methodRange = call.name.range.orElse(null) ?: continue
                val fieldOffset = source.offset(fieldRange, old) ?: continue
                val methodOffset = source.offset(methodRange, oldMethod) ?: continue
                edits += Edit(fieldOffset, Change(source.path, fieldRange.begin.line,
                    "Keep exact vanilla shared attribute singleton ${field.srg}:${field.descriptor}",
                    old, field.target, Confidence.HIGH, rule))
                edits += Edit(methodOffset, Change(source.path, methodRange.begin.line,
                    "Migrate vanilla IAttribute name accessor func_111108_a()Ljava/lang/String;",
                    oldMethod, "getName", Confidence.HIGH, rule))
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
        const val owner = "net.minecraft.entity.SharedMonsterAttributes"
        const val ownerSimple = "SharedMonsterAttributes"
        val ignored = setOf(".git", ".gradle", "build")
        const val oldMethod = "getAttributeUnlocalizedName"
        const val rule = "forge189-shared-attribute-name"
        val knownPlatformRoots = setOf("java.lang.Object", "net.minecraft.item.ItemSword")
        private const val attributeDescriptor = "Lnet/minecraft/entity/ai/attributes/IAttribute;"
        val fields = mapOf(
            "followRange" to Field("FOLLOW_RANGE", "field_111265_b", attributeDescriptor),
            "knockbackResistance" to Field("KNOCKBACK_RESISTANCE", "field_111266_c", attributeDescriptor),
            "movementSpeed" to Field("MOVEMENT_SPEED", "field_111263_d", attributeDescriptor),
            "attackDamage" to Field("ATTACK_DAMAGE", "field_111264_e", attributeDescriptor)
        )
    }
}
