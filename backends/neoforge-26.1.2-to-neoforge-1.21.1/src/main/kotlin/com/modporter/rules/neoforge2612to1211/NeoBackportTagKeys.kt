package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/**
 * CompoundTag#getAllKeys was renamed to keySet in 1.21.5. Rebind only a local
 * read/collect loop on a stock tag. Never sort or copy the keys: the old
 * accessor exposes the map's view, and the result may retain encounter order.
 * A returned, aliased, explicitly modified or re-used view is outside this rule.
 */
internal object NeoBackportTagKeys {
    const val SECTION = "backport-native-compound-iteration"
    const val POLICY = "Use the native CompoundTag key view once in a direct get-by-key collection loop. " +
        "Keep the target map's iteration order, collector calls and argument evaluation in place. " +
        "No promise of matching hash order across versions, escape/mutation of the view, " +
        "external subclasses, custom remapping, concurrent writes, heterogeneous lists or game loading."

    private const val TAG = "net.minecraft.nbt.CompoundTag"
    fun candidate(text: String) = TAG in text && "keySet" in text && "java.util.Set" in text &&
        "\\u" !in text

    private fun local(statement: Statement): VariableDeclarator? {
        if (!statement.isExpressionStmt) return null
        val declaration = statement.asExpressionStmt().expression as? VariableDeclarationExpr ?: return null
        return declaration.variables.singleOrNull()?.takeIf { declaration.annotations.isEmpty() }
    }

    private fun Expression.names(id: String) = isNameExpr && asNameExpr().nameAsString == id

    private fun MethodCallExpr.hasReceiver(id: String) = !typeArguments.isPresent &&
        scope.orElse(null)?.names(id) == true

    private fun view(method: MethodDeclaration): MethodCallExpr? {
        val input = method.parameters.singleOrNull() ?: return null
        if (!method.isStatic || method.receiverParameter.isPresent || method.annotations.isNotEmpty() ||
            input.isVarArgs || input.annotations.isNotEmpty() || input.typeAsString != "CompoundTag") return null
        val body = method.body.orElse(null)?.statements ?: return null
        if (body.size != 4 || !body[2].isForEachStmt || !body[3].isReturnStmt) return null
        val keys = local(body[0]) ?: return null
        val collector = local(body[1]) ?: return null
        val loop = body[2].asForEachStmt()
        val key = loop.variable.variables.singleOrNull() ?: return null
        val ids = setOf(input.nameAsString, keys.nameAsString, collector.nameAsString, key.nameAsString)
        if (ids.size != 4 || keys.typeAsString != "Set<String>" || key.typeAsString != "String" ||
            !loop.iterable.names(keys.nameAsString) || !loop.body.isBlockStmt) return null

        val call = keys.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (!call.hasReceiver(input.nameAsString) || call.nameAsString != "keySet" ||
            call.arguments.isNotEmpty()) return null
        // Neither setup nor finish can reference a local key set, the original
        // tag or a captured local. Method and collector names are not triggers.
        val setup = collector.initializer.orElse(null) as? MethodCallExpr ?: return null
        val factory = setup.scope.orElse(null) ?: return null
        if (!factory.isNameExpr || factory.asNameExpr().nameAsString in ids ||
            setup.typeArguments.isPresent || setup.arguments.isNotEmpty()) return null
        val finish = body[3].asReturnStmt().expression.orElse(null) as? MethodCallExpr ?: return null
        if (!finish.hasReceiver(collector.nameAsString) || finish.arguments.isNotEmpty()) return null

        val step = loop.body.asBlockStmt().statements.singleOrNull() ?: return null
        if (!step.isExpressionStmt) return null
        val add = step.asExpressionStmt().expression as? MethodCallExpr ?: return null
        if (!add.hasReceiver(collector.nameAsString) || add.arguments.size != 2 ||
            !add.arguments[0].names(key.nameAsString)) return null
        val convert = add.arguments[1] as? MethodCallExpr ?: return null
        if (convert.scope.isPresent || convert.typeArguments.isPresent) return null
        val read = convert.arguments.singleOrNull() as? MethodCallExpr ?: return null
        if (!read.hasReceiver(input.nameAsString) || read.nameAsString != "get" ||
            read.arguments.singleOrNull()?.names(key.nameAsString) != true) return null
        return call
    }

    fun edits(root: Path, file: Path, source: String, unit: CompilationUnit, starts: List<Int>,
              project: () -> Map<Path, CompilationUnit>): List<NeoBackportItemPredicateOwner.Edit> {
        if (!candidate(source) || unit.imports.any { it.isStatic || it.isAsterisk }) return emptyList()
        val imports = unit.imports.groupBy { it.name.identifier }
        if (imports["CompoundTag"]?.singleOrNull()?.nameAsString != TAG ||
            imports["Set"]?.singleOrNull()?.nameAsString != "java.util.Set" ||
            "String" in imports) return emptyList()
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val guarded = setOf("CompoundTag", "Set", "String")
        if (owner.isInterface || !owner.isFinal || owner.annotations.isNotEmpty() ||
            owner.nameAsString in guarded || owner.extendedTypes.isNotEmpty() ||
            owner.implementedTypes.isNotEmpty() || unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(TypeParameter::class.java).isNotEmpty()) return emptyList()
        val out = owner.methods.mapNotNull { method ->
            val call = view(method) ?: return@mapNotNull null
            val position = call.name.range.orElseThrow().begin
            val offset = starts[position.line - 1] + position.column - 1
            require(source.startsWith("keySet", offset)) { "Compound tag key token moved" }
            NeoBackportItemPredicateOwner.Edit(offset, "keySet", "getAllKeys")
        }
        if (out.isEmpty()) return emptyList()
        val all = project()
        NeoBackportTagScalar.verifyOwners(root, file, source, owner.nameAsString, all, guarded)
        val pkg = unit.packageDeclaration.orElseThrow().nameAsString
        for (other in all.values) {
            val namespace = other.packageDeclaration.orElseThrow().nameAsString
            require(namespace != "java" && !namespace.startsWith("java.") &&
                !(namespace == pkg && other.types.any { it.nameAsString == "String" }) &&
                other.findAll(ClassOrInterfaceDeclaration::class.java).none { decl ->
                    decl.extendedTypes.any { it.nameAsString == "CompoundTag" }
                } && other.findAll(ObjectCreationExpr::class.java).none {
                    it.anonymousClassBody.isPresent && it.type.nameAsString == "CompoundTag"
                }) { "Compound tag iteration requires stock receiver and collection types" }
        }
        return out
    }
}
