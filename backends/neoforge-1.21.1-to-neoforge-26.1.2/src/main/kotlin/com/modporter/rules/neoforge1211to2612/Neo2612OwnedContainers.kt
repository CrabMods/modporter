package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** VanillaContainerWrapper journals only containers which own their slots.
 * Do not infer ownership from implementing Container or extending InvWrapper. */
internal class Neo2612OwnedContainers(private val units: List<CompilationUnit>) {
    companion object {
        const val WRAPPER = "net.neoforged.neoforge.items.wrapper.InvWrapper"
        private const val RANDOMIZABLE = "net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity"
        private const val ENTITY_TYPE = "net.minecraft.world.level.block.entity.BlockEntityType"
    }

    private fun ClassOrInterfaceDeclaration.only(name: String) = getMethodsByName(name).singleOrNull()
    private fun MethodDeclaration.returnValue() =
        (body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
    private fun fieldName(value: Expression?): String? = when (value) {
        is NameExpr -> value.nameAsString
        is FieldAccessExpr -> value.nameAsString.takeIf { value.scope is ThisExpr }
        else -> null
    }

    fun ownedFactory(creation: ObjectCreationExpr): ClassOrInterfaceDeclaration? {
        val body = creation.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val factory = body.parentNode.orElse(null) as? LambdaExpr ?: return null
        val call = factory.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.nameAsString != "registerBlockEntity" || call.arguments.size != 3 || call.getArgument(2) !== factory ||
            factory.parameters.size != 2 || (creation.arguments.singleOrNull() as? NameExpr)?.nameAsString != factory.getParameter(0).nameAsString ||
            creation.anonymousClassBody.isPresent || creation.scope.isPresent) return null
        val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val registered = runCatching { call.getArgument(1).calculateResolvedType().asReferenceType() }.getOrNull() ?: return null
        if (registered.qualifiedName != ENTITY_TYPE || registered.typeParametersValues().singleOrNull()?.describe() != owner.fullyQualifiedName.orElse(null) ||
            runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != "net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent" ||
            runCatching { owner.extendedTypes.single().resolve().asReferenceType().qualifiedName }.getOrNull() != RANDOMIZABLE ||
            owner.getMethodsByName("getItem").isNotEmpty()) return null
        val slots = fieldName(owner.only("getItems")?.returnValue()) ?: return null
        val field = owner.fields.singleOrNull { it.isPrivate && !it.isStatic && it.variables.singleOrNull()?.nameAsString == slots } ?: return null
        val storage = field.variables.single()
        val init = storage.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (init.nameAsString != "withSize" ||
            runCatching { init.resolve().declaringType().qualifiedName }.getOrNull() != "net.minecraft.core.NonNullList" ||
            runCatching { storage.type.resolve().describe() }.getOrNull() != "net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack>") return null
        val setter = owner.only("setItems") ?: return null
        val parameter = setter.parameters.singleOrNull()?.nameAsString ?: return null
        if (setter.body.orElse(null) != StaticJavaParser.parseBlock("{ this.$slots = $parameter; }") &&
            (parameter == slots || setter.body.orElse(null) != StaticJavaParser.parseBlock("{ $slots = $parameter; }"))) return null
        for (set in owner.getMethodsByName("setItem")) {
            if (set.parameters.size != 2) return null
            val index = set.getParameter(0).nameAsString
            val stack = set.getParameter(1).nameAsString
            val expected = StaticJavaParser.parseBlock("""{
                this.unpackLootTable(null);
                this.getItems().set($index, $stack);
                if ($stack.getCount() > this.getMaxStackSize()) { $stack.setCount(this.getMaxStackSize()); }
            }""")
            if (set.body.orElse(null) != expected) return null
        }
        return owner
    }

    /** A custom insert which delegates storage exactly once and updates a
     * counter after success. Only the counter write waits for root commit. */
    fun planSubclass(type: ClassOrInterfaceDeclaration, base: ClassOrInterfaceType, pkg: String,
                     actions: MutableList<() -> Unit>): Boolean {
        if (base.resolve().asReferenceType().qualifiedName != WRAPPER || type.methods.size != 1) return false
        val field = type.fields.singleOrNull()?.takeIf { it.isFinal && !it.isStatic } ?: return false
        val container = field.variables.singleOrNull()?.nameAsString ?: return false
        val constructor = type.constructors.singleOrNull() ?: return false
        val arg = constructor.parameters.singleOrNull()?.nameAsString ?: return false
        val statements = constructor.body.statements
        if (statements.size != 2 || statements[0].toString() != "super($arg);" ||
            statements[1] != StaticJavaParser.parseStatement("this.$container = $arg;")) return false
        val name = type.fullyQualifiedName.orElse(null) ?: return false
        val factories = units.flatMap { it.findAll(ObjectCreationExpr::class.java) }.filter {
            it.type.nameAsString == type.nameAsString && runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() == name
        }
        val owner = factories.singleOrNull()?.let(::ownedFactory) ?: return false
        val insert = type.only("insertItem") ?: return false
        if (insert.parameters.size != 3 || insert.isStatic || !insert.isPublic ||
            insert.parameters.map { it.type.resolve().describe() } != listOf("int", "net.minecraft.world.item.ItemStack", "boolean")) return false
        val (slot, stack, simulate) = insert.parameters.map { it.nameAsString }
        val locals = insert.findAll(VariableDeclarator::class.java)
        if (locals.size != 2) return false
        val (empty, count) = locals.map { it.nameAsString }
        val calls = insert.findAll(MethodCallExpr::class.java).filter { (it.scope.orElse(null) as? NameExpr)?.nameAsString == container }
        if (calls.size != 3) return false
        val condition = calls[1].nameAsString
        val notify = calls.last()
        val ticks = notify.arguments.singleOrNull() as? IntegerLiteralExpr ?: return false
        val update = owner.only(notify.nameAsString) ?: return false
        val value = update.parameters.singleOrNull()?.nameAsString ?: return false
        val predicate = owner.only(condition)?.returnValue() as? BinaryExpr ?: return false
        val counter = fieldName(predicate.left) ?: return false
        if (predicate.operator != BinaryExpr.Operator.GREATER || predicate.right != ticks ||
            owner.fields.none { it.isPrivate && !it.isStatic && it.variables.singleOrNull()?.nameAsString == counter && it.elementType.asString() == "int" } ||
            update.body.orElse(null) != StaticJavaParser.parseBlock("{ this.$counter = $value; }")) return false
        val expected = StaticJavaParser.parseBlock("""{
            if ($simulate) { return super.insertItem($slot, $stack, true); }
            else {
                boolean $empty = $container.isEmpty();
                int $count = $stack.getCount();
                $stack = super.insertItem($slot, $stack, false);
                if ($empty && $count > $stack.getCount()) {
                    if (!$container.$condition()) { $notify; }
                }
                return $stack;
            }
        }""")
        if (insert.body.orElse(null) != expected) return false
        actions += {
            val bridge = "$pkg.LegacyItemHandler"
            check(base.replace(StaticJavaParser.parseClassOrInterfaceType("$bridge.OwnedContainer")))
            check(notify.replace(StaticJavaParser.parseExpression<Expression>("$bridge.afterCommit(() -> $notify)")))
        }
        return true
    }
}
