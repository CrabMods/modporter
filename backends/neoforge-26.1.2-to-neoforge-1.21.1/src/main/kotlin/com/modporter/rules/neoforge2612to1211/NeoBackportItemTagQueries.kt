package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SimpleName
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit

/** Preserve a named membership test, never infer the members of a missing vanilla tag. */
internal object NeoBackportItemTagQueries {
    const val SECTION = "backport-item-tag-query"
    private const val TAGS = "net.minecraft.tags.ItemTags"
    private const val KEY = "net.minecraft.tags.TagKey"
    private const val STACK = "net.minecraft.world.item.ItemStack"

    fun edits(
        source: String,
        unit: CompilationUnit,
        starts: List<Int>,
        project: () -> Collection<CompilationUnit>
    ): List<Edit> {
        if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == TAGS }) return emptyList()
        val edits = mutableListOf<Edit>()
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString != "SPEARS" || !field.scope.isNameExpr ||
                field.scope.asNameExpr().nameAsString != "ItemTags") continue
            val call = field.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (call.nameAsString != "is" || call.arguments.singleOrNull() !== field ||
                !call.scope.isPresent || call.typeArguments.isPresent) continue

            // Leave all other uses to the normal missing-field gate. In particular a
            // value, method reference or foreign overload needs a different contract.
            val binding = field.resolve().asField()
            if (binding.declaringType().qualifiedName != TAGS) continue
            require(binding.isStatic && binding.type.describe() == "$KEY<net.minecraft.world.item.Item>" &&
                call.scope.get().calculateResolvedType().describe() == STACK) { "Unproved item tag query receiver" }
            val method = call.resolve()
            require(method.declaringType().qualifiedName == "net.minecraft.core.TypedInstance" &&
                method.numberOfParams == 1 && method.getParam(0).type.asReferenceType().qualifiedName == KEY &&
                method.returnType.describe() == "boolean" && !method.isStatic) { "Unproved item tag membership overload" }

            // The inserted package root must not resolve to a local or inherited value.
            val owner = unit.types.singleOrNull()
            require((owner is ClassOrInterfaceDeclaration && owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty() ||
                owner is EnumDeclaration && owner.implementedTypes.isEmpty()) &&
                unit.findAll(TypeDeclaration::class.java).size == 1 &&
                unit.findAll(SimpleName::class.java).none { it.identifier == "net" } &&
                unit.imports.none { it.isStatic || it.name.identifier == "net" ||
                    it.isAsterisk && it.nameAsString != "net.minecraft.world.item" } &&
                project().none { other ->
                    val pkg = other.packageDeclaration.map { it.nameAsString }.orElse("")
                    pkg == "net.minecraft" || pkg.startsWith("net.minecraft.") ||
                        other.types.any { it.nameAsString == "net" }
                }) { "Ambiguous package root for item tag query" }

            val pos = field.name.begin.orElseThrow()
            val offset = starts[pos.line - 1] + pos.column - 1
            require(source.startsWith("SPEARS", offset)) { "Item tag token drift" }
            edits += Edit(offset, "SPEARS", "create(net.minecraft.resources.ResourceLocation.withDefaultNamespace(\"spears\"))")
        }
        return edits
    }
}
