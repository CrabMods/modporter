package com.modporter.resources

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt

/**
 * Resolves an item's untyped legacy BlockEntityTag through the source registries.
 * The item factory must forward its block holders to a native block-item constructor and
 * one BlockEntityType registration must name those same holders.
 */
internal class LegacyMuseumItemRegistry(sources: List<String>) {
    private data class Registration(val owner: ClassOrInterfaceDeclaration, val id: String, val value: Expression)

    private val types: Map<String, ClassOrInterfaceDeclaration>
    private val items: List<Registration>
    private val blockEntities: List<Registration>

    init {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        types = sources.asSequence()
            .filter { source ->
                "DeferredRegister" in source || "BlockItem" in source || ("static" in source && "final" in source && "String" in source)
            }
            .mapNotNull { parser.parse(it).takeIf { result -> result.isSuccessful }?.result?.orElse(null) }
            .flatMap { it.types.filterIsInstance<ClassOrInterfaceDeclaration>().asSequence() }
            .mapNotNull { type -> type.fullyQualifiedName.orElse(null)?.let { it to type } }
            .groupBy({ it.first }, { it.second })
            .mapNotNull { (name, declarations) -> declarations.singleOrNull()?.let { name to it } }
            .toMap()
        items = registrations("ITEM")
        blockEntities = registrations("BLOCK_ENTITY_TYPE")
    }

    fun blockEntityType(itemId: String): String? {
        val item = items.singleOrNull { it.id == itemId } ?: return null
        val itemCreation = item.value as? ObjectCreationExpr ?: return null
        val count = blockArgumentCount(item, itemCreation) ?: return null
        if (itemCreation.arguments.size < count) return null
        val blocks = itemCreation.arguments.take(count).map { holder(it, item.owner) ?: return null }.toSet()
        return blockEntities.mapNotNull { registration ->
            val build = registration.value as? MethodCallExpr ?: return@mapNotNull null
            if (build.nameAsString != "build") return@mapNotNull null
            val builder = build.scope.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            if (builder.nameAsString != "of" || qualify(registration.owner, builder.scope.orElse(null)?.toString() ?: return@mapNotNull null) !=
                "net.minecraft.world.level.block.entity.BlockEntityType.Builder") return@mapNotNull null
            val validBlocks = builder.arguments.drop(1).mapNotNull { holder(it, registration.owner) }.toSet()
            registration.id.takeIf { blocks.isNotEmpty() && validBlocks.containsAll(blocks) }
        }.distinct().singleOrNull()
    }

    private fun registrations(registry: String): List<Registration> = types.values.flatMap { owner ->
        val receivers = owner.fields.flatMap { it.variables }.mapNotNull { variable ->
            val create = variable.initializer.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            if (create.nameAsString != "create" || create.arguments.size != 2 ||
                qualify(owner, create.scope.orElse(null)?.toString() ?: return@mapNotNull null) !=
                "net.neoforged.neoforge.registries.DeferredRegister") return@mapNotNull null
            val kind = create.getArgument(0) as? FieldAccessExpr ?: return@mapNotNull null
            if (kind.nameAsString != registry || qualify(owner, kind.scope.toString()) !=
                "net.minecraft.core.registries.Registries") return@mapNotNull null
            val namespace = stringConstant(create.getArgument(1), owner) ?: return@mapNotNull null
            variable.nameAsString to namespace
        }.toMap()
        owner.fields.flatMap { it.variables }.mapNotNull { variable ->
            val register = variable.initializer.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            if (register.nameAsString != "register" || register.arguments.size != 2) return@mapNotNull null
            val receiver = register.scope.orElse(null) as? NameExpr ?: return@mapNotNull null
            val namespace = receivers[receiver.nameAsString] ?: return@mapNotNull null
            val name = (register.getArgument(0) as? StringLiteralExpr)?.asString() ?: return@mapNotNull null
            val supplier = register.getArgument(1) as? LambdaExpr ?: return@mapNotNull null
            val value = (supplier.body as? ExpressionStmt)?.expression ?: return@mapNotNull null
            Registration(owner, "$namespace:$name", value)
        }
    }

    private fun blockArgumentCount(item: Registration, creation: ObjectCreationExpr): Int? {
        fun count(qualified: String) = when (qualified) {
            "net.minecraft.world.item.BlockItem" -> 1
            "net.minecraft.world.item.StandingAndWallBlockItem" -> 2
            else -> null
        }
        val name = qualify(item.owner, creation.type.nameWithScope)
        count(name)?.let { return it }
        val type = types[name] ?: return null
        val parent = type.extendedTypes.singleOrNull() ?: return null
        val count = count(qualify(type, parent.nameWithScope)) ?: return null
        val constructor = type.constructors.singleOrNull { it.parameters.size == creation.arguments.size } ?: return null
        val call = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return null
        if (call.isThis || call.arguments.size < count) return null
        return count.takeIf {
            call.arguments.take(count).map { (it as? NameExpr)?.nameAsString } ==
                constructor.parameters.take(count).map { it.nameAsString }
        }
    }

    private fun holder(expression: Expression, owner: ClassOrInterfaceDeclaration): String? {
        val get = expression as? MethodCallExpr ?: return null
        if (get.nameAsString != "get" || get.arguments.isNotEmpty()) return null
        val field = get.scope.orElse(null) as? FieldAccessExpr ?: return null
        val typeName = qualify(owner, field.scope.toString())
        val type = types[typeName] ?: return null
        if (type.getFieldByName(field.nameAsString).map { it.isStatic && it.isFinal }.orElse(false).not()) return null
        return "$typeName.${field.nameAsString}"
    }

    private fun stringConstant(expression: Expression, owner: ClassOrInterfaceDeclaration): String? {
        if (expression is StringLiteralExpr) return expression.asString()
        val (type, name) = when (expression) {
            is NameExpr -> owner to expression.nameAsString
            is FieldAccessExpr -> (types[qualify(owner, expression.scope.toString())] ?: return null) to expression.nameAsString
            else -> return null
        }
        val field = type.getFieldByName(name).orElse(null) ?: return null
        if (!field.isStatic || !field.isFinal) return null
        return (field.variables.singleOrNull { it.nameAsString == name }?.initializer?.orElse(null) as? StringLiteralExpr)?.asString()
    }

    private fun qualify(owner: ClassOrInterfaceDeclaration, name: String): String {
        val unit: CompilationUnit = owner.findCompilationUnit().orElseThrow()
        val first = name.substringBefore('.')
        val suffix = name.removePrefix(first)
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == first }
        imports.singleOrNull()?.let { return it.nameAsString + suffix }
        val localPackage = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val local = "$localPackage.$name".trimStart('.')
        val imported = unit.imports.filter { !it.isStatic && it.isAsterisk }.map { "${it.nameAsString}.$name" }
            .filter { it in types || it in NATIVE_TYPES }
        return (listOf(local).filter { it in types } + imported).distinct().singleOrNull() ?: name
    }

    private companion object {
        val NATIVE_TYPES = setOf(
            "net.minecraft.world.item.BlockItem", "net.minecraft.world.item.StandingAndWallBlockItem",
            "net.minecraft.world.level.block.entity.BlockEntityType.Builder", "net.minecraft.core.registries.Registries",
            "net.neoforged.neoforge.registries.DeferredRegister"
        )
    }
}
