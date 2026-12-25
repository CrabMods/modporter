package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Files
import java.nio.file.Path

/**
 * A raw scalar read on one concrete vanilla tag. This is NOT a generic NumericTag
 * conversion. In particular, ByteTag -> getAsByte and no other numeric source;
 * StringTag -> getAsString returns the raw payload rather than SNBT.
 */
internal object NeoBackportTagScalar {
    const val SECTION = "backport-native-tag-scalar"
    const val POLICY = "Keep one raw scalar load, at the original argument position and primitive width, " +
        "on an unmodified concrete native tag. No numeric coercion, serialization or factory change. " +
        "Does not cover replacement classes, external weaving, lists, compound views or runtime loading."
    const val MIXED = "Native ListTag.addAndUnwrap requires live heterogeneous element and empty-key semantics; " +
        "ordinary ListTag.add is not equivalent"

    private const val NBT = "net.minecraft.nbt."
    private val getters = listOf("Byte", "Short", "Int", "Long", "Float", "Double", "String")
        .associate { it + "Tag" to "getAs" + it }

    fun candidate(text: String): Boolean = "value" in text && getters.keys.any { NBT + it in text }

    private fun explicit(unit: CompilationUnit, type: String) =
        unit.imports.any { !it.isAsterisk && !it.isStatic && it.nameAsString == NBT + type }

    fun usesUnwrap(unit: CompilationUnit): Boolean {
        if (!explicit(unit, "ListTag")) return false
        // Do not copy a legacy implementation from a different release: add can
        // silently reject a child. This gate remains even if all scalar reads bind.
        return unit.findAll(MethodDeclaration::class.java).any { method ->
            val lists = method.findAll(VariableDeclarator::class.java).filter { decl ->
                decl.typeAsString == "ListTag" && decl.initializer.orElse(null)?.let {
                    it.isObjectCreationExpr && it.asObjectCreationExpr().typeAsString == "ListTag"
                } == true
            }.map { it.nameAsString }
            lists.isNotEmpty() && method.findAll(MethodCallExpr::class.java).any { call ->
                call.nameAsString == "addAndUnwrap" && call.scope.orElse(null)?.let {
                    it.isNameExpr && it.asNameExpr().nameAsString in lists
                } == true
            }
        }
    }

    private fun unrelatedLiteral(value: Expression, owners: Set<String>): Boolean = when {
        value.isArrayInitializerExpr -> value.asArrayInitializerExpr().values.let { values ->
            values.isNotEmpty() && values.all { unrelatedLiteral(it, owners) }
        }
        value.isClassExpr -> value.asClassExpr().type.asString().substringAfterLast('.') !in owners
        else -> false
    }

    private fun unrelatedTarget(annotation: AnnotationExpr, owners: Set<String>): Boolean = when {
        annotation.isSingleMemberAnnotationExpr ->
            unrelatedLiteral(annotation.asSingleMemberAnnotationExpr().memberValue, owners)
        annotation.isNormalAnnotationExpr -> annotation.asNormalAnnotationExpr().pairs
            .filter { it.nameAsString in setOf("value", "targets") }
            .singleOrNull()?.let { it.nameAsString == "value" && unrelatedLiteral(it.value, owners) } == true
        else -> false
    }

    internal fun verifyOwners(root: Path, path: Path, source: String, owner: String,
                              project: Map<Path, CompilationUnit>, guarded: Set<String>) {
        NeoBackportModelLight.requireModelSources(root, project)
        require(project[path]?.tokenRange?.orElseThrow()?.toString() == source) { "Unaccounted NBT source" }
        val owners = guarded + setOf("Tag", "NumericTag", owner)
        for ((file, unit) in project) {
            val raw = unit.tokenRange.orElseThrow().toString()
            val pkg = unit.packageDeclaration.orElseThrow().nameAsString
            require(("MatchException" !in guarded || pkg != "java" && !pkg.startsWith("java.")) &&
                pkg != "net" && pkg != "net.minecraft" && !pkg.startsWith("net.minecraft.") &&
                "\\u" !in raw && raw.none(Character::isIdentifierIgnorable) &&
                unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in setOf("net", "java") ||
                    it.nameAsString == owner && file != path }) { "Ambiguous native NBT ownership" }
            if ("Mixin" in raw) require(unit.findAll(AnnotationExpr::class.java)
                .filter { it.name.identifier == "Mixin" }.all { unrelatedTarget(it, owners) }) {
                "Native NBT target may be rewritten by a project Mixin"
            }
        }
        Files.walk(root.resolve("src")).use { paths ->
            require(paths.noneMatch { file ->
                val name = file.fileName.toString().lowercase()
                name.endsWith(".accesswidener") || name.endsWith(".classtweaker") ||
                    name == "coremods.json" || name == "accesstransformer.cfg" ||
                    (name == "neoforge.mods.toml" && (Files.size(file) > 1_048_576 ||
                        "accessTransformers" in Files.readString(file)))
            }) { "Native NBT binding requires unmodified native owners" }
        }
    }

    private fun directBody(method: MethodDeclaration, param: String): MethodCallExpr? {
        val statement = method.body.orElse(null)?.statements?.singleOrNull() ?: return null
        if (!statement.isReturnStmt) return null
        val result = statement.asReturnStmt().expression.orElse(null) as? MethodCallExpr ?: return null
        val call = if (result.arguments.isEmpty()) result else {
            val scope = result.scope.orElse(null) ?: return null
            if (!scope.isNameExpr || scope.asNameExpr().nameAsString == param ||
                result.typeArguments.isPresent) return null
            result.arguments.singleOrNull() as? MethodCallExpr ?: return null
        }
        val receiver = call.scope.orElse(null) ?: return null
        return call.takeIf {
            it.nameAsString == "value" && !it.typeArguments.isPresent && it.arguments.isEmpty() &&
                receiver.isNameExpr && receiver.asNameExpr().nameAsString == param
        }
    }

    fun edits(root: Path, path: Path, source: String, unit: CompilationUnit, starts: List<Int>,
              project: () -> Map<Path, CompilationUnit>): List<NeoBackportItemPredicateOwner.Edit> {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (owner.isInterface || !owner.isFinal || owner.extendedTypes.isNotEmpty() ||
            owner.implementedTypes.isNotEmpty() || owner.typeParameters.isNotEmpty() ||
            owner.annotations.isNotEmpty() || unit.imports.any { it.isStatic || it.isAsterisk }) return emptyList()
        val edits = mutableListOf<NeoBackportItemPredicateOwner.Edit>()
        for (method in owner.methods) {
            val param = method.parameters.singleOrNull() ?: continue
            val type = param.typeAsString
            val replacement = getters[type] ?: continue
            if (!method.isStatic || method.typeParameters.isNotEmpty() || method.annotations.isNotEmpty() ||
                method.receiverParameter.isPresent || param.isVarArgs || param.annotations.isNotEmpty() ||
                !explicit(unit, type)) continue
            val call = directBody(method, param.nameAsString) ?: continue
            require(unit.imports.count { it.nameAsString.substringAfterLast('.') == type } == 1 &&
                unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == type } &&
                unit.findAll(TypeParameter::class.java).none { it.nameAsString == type }) {
                "Native scalar type is ambiguous"
            }
            val start = call.name.range.orElseThrow().begin
            val offset = starts[start.line - 1] + start.column - 1
            require(source.startsWith("value", offset)) { "Scalar tag token moved" }
            edits += NeoBackportItemPredicateOwner.Edit(offset, "value", replacement)
        }
        if (edits.isNotEmpty()) verifyOwners(root, path, source, owner.nameAsString, project(), getters.keys)
        return edits
    }
}
