package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/**
 * Single-type imports only, in the direction opposite api-types.json.
 * The two exact cart classes are also referenced in the stock transfer and
 * cart-factory templates. Do not treat that as proof for the transfer API.
 * This is deliberately not a package-wide rename or a renderer rewrite.
 */
internal object NeoBackportNativeImports {
    const val SECTION = "backport-native-same-name-imports"
    const val POLICY = "Move exact same-name imports only: cart class comparisons, " +
        "a top-level arrow type bound, or an otherwise unused imported type. " +
        "Do not infer member, provider, inheritance, rendering, loader or runtime compatibility."

    private const val VEHICLE = "net.minecraft.world.entity.vehicle"
    private const val ARROW = "net.minecraft.world.entity.projectile"
    private const val RENDER = "net.minecraft.client.renderer"
    private const val TRIGGER = "net.minecraft.advancements"
    private val moves = mapOf(
        "$VEHICLE.minecart.MinecartChest" to "$VEHICLE.MinecartChest",
        "$VEHICLE.minecart.MinecartHopper" to "$VEHICLE.MinecartHopper",
        "$ARROW.arrow.AbstractArrow" to "$ARROW.AbstractArrow",
        "$TRIGGER.criterion.InventoryChangeTrigger" to "$TRIGGER.critereon.InventoryChangeTrigger",
        "$RENDER.rendertype.RenderType" to "$RENDER.RenderType",
    )

    fun candidate(source: String): Boolean = moves.keys.any { it in source } && "\\u" !in source

    private fun cartTest(type: ClassOrInterfaceType, owner: ClassOrInterfaceDeclaration): Boolean {
        val token = type.parentNode.orElse(null) as? ClassExpr ?: return false
        val comparison = token.parentNode.orElse(null) as? BinaryExpr ?: return false
        if (comparison.operator != BinaryExpr.Operator.EQUALS || comparison.right !== token) return false
        val call = comparison.left as? MethodCallExpr ?: return false
        val subject = call.scope.orElse(null)?.takeIf { it.isNameExpr }?.asNameExpr() ?: return false
        if (call.nameAsString != "getClass" || call.arguments.isNotEmpty() || call.typeArguments.isPresent) return false
        var expression = comparison
        while (true) {
            val next = expression.parentNode.orElse(null) as? BinaryExpr ?: break
            if (next.operator != BinaryExpr.Operator.OR) return false
            expression = next
        }
        val statement = expression.parentNode.orElse(null) as? IfStmt ?: return false
        if (statement.condition !== expression) return false
        val body = statement.parentNode.orElse(null) ?: return false
        val method = body.parentNode.orElse(null) as? MethodDeclaration ?: return false
        return method.parentNode.orElse(null) === owner && method.isStatic && method.body.orElse(null) === body &&
            method.parameters.singleOrNull { it.nameAsString == subject.nameAsString } != null
    }

    private fun bound(type: ClassOrInterfaceType, owner: ClassOrInterfaceDeclaration): Boolean {
        val param = type.parentNode.orElse(null) as? TypeParameter ?: return false
        // JLS 6.3: inherited member types are in scope in the class body,
        // not the type parameter list of a top-level class or interface.
        return param.parentNode.orElse(null) === owner && param.typeBound.singleOrNull() === type
    }

    private fun exactImport(unit: CompilationUnit, type: String) = unit.imports.singleOrNull {
        !it.isStatic && !it.isAsterisk && it.nameAsString == type
    } != null

    private fun knownParents(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): Boolean {
        if (owner.implementedTypes.isNotEmpty()) return false
        if (owner.extendedTypes.isEmpty()) return true
        if (!owner.isInterface) return false
        // These stock interfaces have no inherited cart/member types in the
        // source SDK. A user superclass/interface could hide a direct import.
        return owner.extendedTypes.all { parent ->
            val expected = when (parent.nameAsString) {
                "IItemHandler" -> "net.neoforged.neoforge.items.IItemHandler"
                "ResourceHandler" -> "net.neoforged.neoforge.transfer.ResourceHandler"
                else -> return false
            }
            parent.nameWithScope == expected ||
                !parent.scope.isPresent && exactImport(unit, expected)
        }
    }

    private fun use(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, entry: ImportDeclaration): Boolean {
        val id = entry.name.identifier
        if (unit.imports.any { it !== entry && (it.name.identifier == id ||
                it.nameAsString.startsWith(entry.nameAsString + ".") ||
                it.nameAsString.startsWith(moves.getValue(entry.nameAsString) + ".")) }) return false
        val uses = unit.findAll(SimpleName::class.java).filter { it.identifier == id }
        // No additional qualified Names, nested imports, package paths or
        // non-type references. Comments and string contents are not identifiers.
        if (unit.tokenRange.orElseThrow().count { it.text == id } != uses.size + 1) return false
        if (uses.isEmpty()) return true
        if (unit.imports.any { it.isAsterisk || it.name.identifier == "net" }) return false
        if (uses.any { n ->
                val t = n.parentNode.orElse(null) as? ClassOrInterfaceType
                t == null || t.name !== n || t.scope.isPresent || t.annotations.isNotEmpty() || t.typeArguments.isPresent ||
                    when (id) {
                        "MinecartChest", "MinecartHopper" -> !cartTest(t, owner)
                        "AbstractArrow" -> !bound(t, owner)
                        else -> true
                    }
            }) return false
        return id == "AbstractArrow" || knownParents(unit, owner)
    }

    fun edits(root: Path, file: Path, source: String, unit: CompilationUnit, starts: List<Int>,
              project: () -> Map<Path, CompilationUnit>): List<NeoBackportItemPredicateOwner.Edit> {
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString in moves }
        if (imports.isEmpty() || unit.imports.any { it.isStatic || it.isAsterisk &&
                moves.any { (from, to) -> it.nameAsString == from.substringBeforeLast('.') ||
                    it.nameAsString == to.substringBeforeLast('.') } }) return emptyList()
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val selected = imports.filter { use(unit, owner, it) }
        if (selected.isEmpty()) return emptyList()
        val guarded = selected.map { it.name.identifier }.toSet() + setOf("IItemHandler", "ResourceHandler", "net")
        val all = project()
        NeoBackportModelLight.requireModelSources(root, all)
        if (all[file]?.tokenRange?.orElseThrow()?.toString() != source ||
            all.values.any { u ->
                val pkg = u.packageDeclaration.orElse(null)?.nameAsString
                pkg == null || pkg == "net" || pkg == "net.minecraft" || pkg.startsWith("net.minecraft.") ||
                    pkg == "net.neoforged" || pkg.startsWith("net.neoforged.") ||
                    u.findAll(TypeDeclaration::class.java).any { it.nameAsString in guarded } ||
                    u.tokenRange.orElseThrow().any { t -> "\\u" in t.text || t.text.any(Character::isIdentifierIgnorable) }
            } || unit.findAll(TypeParameter::class.java).any { it.nameAsString in guarded }) return emptyList()
        return selected.mapNotNull {
            val pos = it.name.range.orElseThrow()
            val at = starts[pos.begin.line - 1] + pos.begin.column - 1
            val end = starts[pos.end.line - 1] + pos.end.column
            val old = it.nameAsString
            if (end - at != old.length || !source.startsWith(old, at)) return@mapNotNull null
            NeoBackportItemPredicateOwner.Edit(at, old, moves.getValue(old))
        }
    }
}
