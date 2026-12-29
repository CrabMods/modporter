package com.modporter.rules.neoforge262tofabric262

import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.Statement

private const val REGISTRIES = "net.neoforged.neoforge.registries"
private const val ITEM = "net.minecraft.world.item.Item"
private const val KEY = "net.minecraft.resources.ResourceKey"
private const val IDENTIFIER = "net.minecraft.resources.Identifier"

/** A private, single-bus register of simple items. No eager static item construction. */
internal class RegistryPass(private val file: JavaSource, private val mod: ModInfo) {
    fun migrate(ctor: ConstructorDeclaration, bus: Parameter, listeners: List<Statement>) {
        val fields = file.owner.fields
        val register = fields.singleOrNull { field -> field.variables.any { it.typeAsString == "DeferredRegister.Items" } }
        file.locate(Rule.REGISTRY, ctor)
        require(register != null) { "Expected one DeferredRegister.Items field for the mod bus" }
        val group = privateField(register)
        file.bind("$REGISTRIES.DeferredRegister", register)
        file.locate(Rule.REGISTRY, register)
        val create = group.initializer.get().unwrap().asMethodCallExpr()
        require(create.nameAsString == "createItems" && create.scope.get().toString() == "DeferredRegister" &&
            !create.typeArguments.isPresent && file.id(create.arguments.single()) == mod.id) { "Unproven item namespace" }
        file.edit(register, "", Rule.REGISTRY)

        val registerStmt = ctor.body.statements.first()
        val call = registerStmt.asExpressionStmt().expression.asMethodCallExpr()
        val groupUse = call.scope.get().unwrap().asNameExpr()
        val busUse = call.arguments.single().unwrap().asNameExpr()
        require(call.nameAsString == "register" && !call.typeArguments.isPresent &&
            groupUse.nameAsString == group.nameAsString && busUse.nameAsString == bus.nameAsString &&
            ctor.body.findAll(SimpleName::class.java).none { it.identifier == bus.nameAsString && it !== busUse.name }) {
            "The first constructor statement must bind the register exactly once and consume the entire bus"
        }
        file.unshadowed(group.nameAsString, groupUse, group)
        file.unshadowed(bus.nameAsString, busUse, bus)
        val consumed = mutableListOf(groupUse)
        val paths = mutableSetOf<String>()
        val registrations = mutableListOf<String>()
        val factories = mutableListOf(register)
        var readsHolder = false
        for (field in fields) {
            if (field.variables.none { it.typeAsString == "DeferredItem<Item>" }) continue
            val holder = privateField(field)
            factories.add(field)
            file.bind("$REGISTRIES.DeferredItem", holder)
            file.bind(ITEM, holder)
            file.locate(Rule.REGISTRY, holder)
            val expression = holder.initializer.get().unwrap().asMethodCallExpr()
            val receiver = expression.scope.get().unwrap().asNameExpr()
            val id = expression.arguments.single().unwrap().asStringLiteralExpr().asString()
            require(field.range.get().begin.isAfter(register.range.get().end) &&
                receiver.nameAsString == group.nameAsString && expression.nameAsString == "registerSimpleItem" &&
                !expression.typeArguments.isPresent && id.matches(Regex("[a-z0-9_./-]+")) && paths.add(id)) {
                "Unsupported factory, duplicate item or unproven registration order"
            }
            file.unshadowed(group.nameAsString, receiver, group)
            consumed.add(receiver)
            val name = holder.nameAsString
            file.unshadowed(name, call, holder)
            val key = "$KEY.create(net.minecraft.core.registries.Registries.ITEM, " +
                "$IDENTIFIER.fromNamespaceAndPath(\"${mod.id}\", \"$id\"))"
            // One key object per registration, shared by the item properties and Registry.register.
            val local = "mpKey_$name"
            require(file.unit.findAll(SimpleName::class.java).none { it.identifier == local }) { "Key variable collision" }
            registrations.add("$KEY<$ITEM> $local = $key;\n" +
                "$name = net.minecraft.core.Registry.register(net.minecraft.core.registries.BuiltInRegistries.ITEM, " +
                "$local, new $ITEM(new $ITEM.Properties().setId($local)));")
            file.edit(field, "private static $ITEM $name;", Rule.REGISTRY)
            for (use in references(holder)) {
                file.unshadowed(name, use, holder)
                val get = use.parentNode.orElse(null) as? MethodCallExpr
                val method = use.findAncestor(MethodDeclaration::class.java).orElse(null)
                file.locate(Rule.REGISTRY, use)
                require(get != null && get.scope.orElse(null) === use && get.nameAsString == "get" &&
                    get.arguments.isEmpty() && !get.typeArguments.isPresent &&
                    method != null && !method.isStatic && method.parentNode.orElse(null) === file.owner) {
                    "Deferred holder read requires a direct instance method"
                }
                get.requireValueContext()
                readsHolder = true
                file.edit(get, name, Rule.REGISTRY)
            }
        }
        file.locate(Rule.REGISTRY, group)
        require(registrations.isNotEmpty() && references(group).all { use -> consumed.any { it === use } }) {
            "Escaped register or incomplete set of item factories"
        }
        if (readsHolder) {
            // register(bus) schedules a later event. Until then no project code may
            // obtain the instance, invoke a helper or observe an unbound holder.
            // Only listener references already verified by EventPass may escape.
            for (statement in ctor.body.statements.drop(1)) {
                file.locate(Rule.REGISTRY, statement)
                require(listeners.any { it === statement }) { "Unproven call before the registration event" }
            }
            for (member in file.owner.members) {
                file.locate(Rule.REGISTRY, member)
                require(member !is InitializerDeclaration) { "Unproven initializer before registration" }
                if (member is FieldDeclaration && factories.none { it === member }) {
                    require(member.variables.all { variable ->
                        !variable.initializer.isPresent || variable.initializer.get().unwrap() is LiteralExpr
                    }) { "Unproven field initialization before registration" }
                }
            }
        }
        file.locate(Rule.SDK, group)
        val sdk = file.plan.sdk
        sdk.source("$REGISTRIES.DeferredRegister\$Items")
        val item = "Lnet/minecraft/world/item/Item;"
        val registry = "Lnet/minecraft/core/Registry"
        val key = "Lnet/minecraft/resources/ResourceKey"
        val identifier = "Lnet/minecraft/resources/Identifier;"
        val properties = "Lnet/minecraft/world/item/Item\$Properties;"
        sdk.genericSubinterface("net.minecraft.core.DefaultedRegistry", "net.minecraft.core.Registry")
        sdk.target("net.minecraft.core.registries.Registries", "ITEM", "$key;", true,
            "$key<$registry<$item>;>;")
        sdk.target("net.minecraft.core.registries.BuiltInRegistries", "ITEM", "Lnet/minecraft/core/DefaultedRegistry;", true,
            "Lnet/minecraft/core/DefaultedRegistry<$item>;")
        sdk.target("$ITEM\$Properties", "<init>", "()V")
        sdk.target(IDENTIFIER, "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)$identifier", true)
        sdk.target(KEY, "create", "($key;$identifier)$key;", true,
            "<T:Ljava/lang/Object;>($key<+$registry<TT;>;>;$identifier)$key<TT;>;")
        sdk.target("net.minecraft.core.Registry", "register",
            "($registry;$key;Ljava/lang/Object;)Ljava/lang/Object;", true,
            "<V:Ljava/lang/Object;T:TV;>($registry<TV;>;$key<TV;>;TT;)TT;")
        sdk.target("$ITEM\$Properties", "setId", "($key;)$properties", signature = "($key<$item>;)$properties")
        sdk.target(ITEM, "<init>", "(Lnet/minecraft/world/item/Item\$Properties;)V")
        file.edit(registerStmt, registrations.joinToString("\n"), Rule.REGISTRY)
    }

    private fun privateField(field: FieldDeclaration): VariableDeclarator {
        file.locate(Rule.REGISTRY, field)
        require(field.isPrivate && field.isStatic && field.isFinal && field.annotations.isEmpty() && field.modifiers.size == 3) {
            "Only closed, private static final register fields can change representation"
        }
        return field.variables.single()
    }

    private fun references(field: VariableDeclarator): List<NameExpr> {
        val name = field.nameAsString
        require(file.unit.findAll(FieldAccessExpr::class.java).none { it.nameAsString == name } &&
            file.unit.findAll(MethodReferenceExpr::class.java).none { it.scope.toString() == name }) {
            "Qualified or indirect reference to $name"
        }
        return file.unit.findAll(NameExpr::class.java).filter { it.nameAsString == name }
    }
}
