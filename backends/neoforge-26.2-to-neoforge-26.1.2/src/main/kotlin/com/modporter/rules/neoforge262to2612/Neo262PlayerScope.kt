package com.modporter.rules.neoforge262to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * The holders are different. Only a render proxy with a private cache and no
 * attribute observers may use the common zero-distance operation. Account for
 * references outside the constructor, including other compilation units.
 */
internal class Neo262PlayerScope(private val project: Path, private val parser: JavaParser) {
    fun isRenderOnly(file: Path, field: FieldAccessExpr): Boolean {
        val owner = field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        if (owner.constructors.size != 1 || owner.implementedTypes.isNotEmpty() ||
            owner.members.any { member ->
                when (member) {
                    is ConstructorDeclaration -> false
                    is FieldDeclaration -> !member.isPrivate || !member.isFinal ||
                        member.variables.any { !it.type.isPrimitiveType || it.initializer.isPresent }
                    is MethodDeclaration -> member.nameAsString !in setOf("getId", "isSpectator", "isModelPartShown") ||
                        !member.type.isPrimitiveType || member.body.orElse(null)?.statements?.singleOrNull()?.isReturnStmt != true
                    else -> true
                }
            }
        ) return false
        if (owner.findAll(ThisExpr::class.java).any { self ->
                val access = self.parentNode.orElse(null) as? FieldAccessExpr
                access == null || access.scope !== self || owner.getFieldByName(access.nameAsString).isEmpty
            } || owner.findAll(MethodReferenceExpr::class.java).isNotEmpty()
        ) return false
        val calls = owner.findAll(MethodCallExpr::class.java)
        if (calls.count { it.nameAsString == "getAttributes" } != 1 ||
            calls.any { it.nameAsString !in allowedCalls } ||
            owner.findAll(NameExpr::class.java).any { it.nameAsString == "attributes" }
        ) return false

        var consumers = 0
        val inputs = Files.walk(project).use { files ->
            files.filter { it.isRegularFile() && it.extension in setOf("java", "kt", "scala", "groovy") }.toList()
        }
        for (input in inputs) {
            if (input.extension != "java") return false
            val parsed = parser.parse(input.readText())
            if (!parsed.isSuccessful) return false
            val unit = parsed.result.orElse(null) ?: return false
            val names = unit.findAll(SimpleName::class.java)
            if (names.count { it.identifier == "getAttributes" } != (if (input == file) 1 else 0) ||
                unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "getAttributes" }) return false
            val uses = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == owner.nameAsString }
            if (uses.isEmpty()) continue
            if (input == file || !renderConsumer(unit, uses)) return false
            consumers++
        }
        return !owner.isPublic || consumers > 0
    }

    private fun renderConsumer(unit: CompilationUnit, uses: List<ClassOrInterfaceType>): Boolean {
        // The only supported references are the cache value type, the factory
        // constructor and one local consumed exactly once by a renderer.
        if (uses.size != 3) return false
        val cache = uses.mapNotNull { it.parentNode.orElse(null) as? ClassOrInterfaceType }.singleOrNull() ?: return false
        val cacheVar = cache.parentNode.orElse(null) as? VariableDeclarator ?: return false
        val declaration = cacheVar.parentNode.orElse(null) as? FieldDeclaration ?: return false
        val imports = unit.imports.filterNot { it.isAsterisk || it.isStatic }.map { it.nameAsString }
        if (!declaration.isPrivate || !declaration.isFinal || cache.nameAsString != "CachedMap" ||
            "de.maxhenkel.corelib.CachedMap" !in imports) return false
        val local = uses.mapNotNull { it.parentNode.orElse(null) as? VariableDeclarator }.singleOrNull() ?: return false
        if (local.parentNode.orElse(null) !is VariableDeclarationExpr || cacheVar.initializer.isPresent) return false
        val get = local.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (get.nameAsString != "get" || get.scope.orElse(null)?.toString() != cacheVar.nameAsString ||
            get.arguments.size != 2 || !get.arguments[1].isLambdaExpr) return false
        val creation = uses.mapNotNull { it.parentNode.orElse(null) as? ObjectCreationExpr }.singleOrNull() ?: return false
        if (creation.anonymousClassBody.isPresent || get.arguments[1].asLambdaExpr().expressionBody.orElse(null) !== creation) return false
        val names = unit.findAll(NameExpr::class.java)
        fun initializesCache(expr: Expression): Boolean {
            val assignment = expr.parentNode.orElse(null) as? AssignExpr ?: return false
            val creationExpr = assignment.value as? ObjectCreationExpr ?: return false
            return assignment.target === expr && assignment.operator == AssignExpr.Operator.ASSIGN &&
                creationExpr.type.nameWithScope == "CachedMap" && creationExpr.anonymousClassBody.isEmpty &&
                assignment.findAncestor(ConstructorDeclaration::class.java).isPresent
        }
        val references = names.filter { it.nameAsString == cacheVar.nameAsString && it !== get.scope.orElse(null) } +
            unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == cacheVar.nameAsString }
        val init = references.singleOrNull() ?: return false
        if ((init is FieldAccessExpr && init.scope !is ThisExpr) || !initializesCache(init)) return false
        val use = names.singleOrNull { it.nameAsString == local.nameAsString } ?: return false
        val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val receiver = call.scope.orElse(null) ?: return false
        return when (call.nameAsString) {
            "extractEntityInInventoryFollowsMouse" -> receiver.toString() == "InventoryScreen" &&
                "net.minecraft.client.gui.screens.inventory.InventoryScreen" in imports &&
                call.arguments.size == 10 && call.arguments.lastOrNull() === use
            "extractRenderState" -> receiver is EnclosedExpr && (receiver.inner as? CastExpr)?.type?.asString() == "AvatarRenderer" &&
                "net.minecraft.client.renderer.entity.player.AvatarRenderer" in imports &&
                call.arguments.size == 3 && call.arguments.firstOrNull() === use
            else -> false
        }
    }

    private val allowedCalls = setOf(
        "getAttributes", "getInstance", "setBaseValue", "setItemSlot", "setPos", "getMask",
        "get", "entrySet", "getKey", "getValue",
    )
}
