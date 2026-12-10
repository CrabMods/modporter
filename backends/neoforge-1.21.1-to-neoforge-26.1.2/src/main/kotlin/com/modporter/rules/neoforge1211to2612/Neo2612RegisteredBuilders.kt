package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt

/**
 * The registry key of an `EntityType.Builder#build(String)` result, proven from a builder's registration flow (the shape
 * of a builder library such as Registrate's `EntityBuilder#createEntry`, decided from source shape only).
 *
 * A build call is accepted when every link below holds in the project source:
 * 1. it is the only return value of a no-argument instance method `M` of a builder class `C`;
 * 2. its argument is a no-argument getter call (`getName()`) whose body returns a final String field `name` of the
 *    builder base class `D`;
 * 3. `M` implements an abstract method of a project ancestor of `C`, no project code calls `M` directly, and every
 *    reference to it is `this::M` passed in one call `callback.m(..., name, registry, ..., this::M, ...)` with the
 *    builder's own `name` and `registry` fields, `callback` being a final field of `D` typed with a project interface `I`;
 * 4. every constructor of `C` passes `Registries.ENTITY_TYPE` to the `D` constructor parameter that `registry` is
 *    assigned from;
 * 5. the owner type `R` returned by `D`'s owner getter implements `I`'s method with a method that builds the registration
 *    id as `ResourceLocation.fromNamespaceAndPath(namespace, <its name parameter>)`, `namespace` being a final String
 *    field of `R` that a getter of `R` returns.
 * The key is then `ResourceKey(ENTITY_TYPE, fromNamespaceAndPath(owner.getter(), name))`. A callback installed by code
 * outside the project (the interface is public) is not visible here, so the generated `LegacyEntityTypeKeys` also checks
 * at registration that the type is registered under exactly this key, and stops the game otherwise.
 */
internal class Neo2612RegisteredBuilders(private val units: List<CompilationUnit>) {
    /** The namespace expression (owner getter chain) and path getter of a proven key. */
    class Key(val namespace: String, val path: String)

    private val classes by lazy {
        units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { it.fullyQualifiedName.isPresent }
            .associateBy { it.fullyQualifiedName.get() }
    }

    fun prove(call: MethodCallExpr): Key {
        val ret = call.parentNode.orElse(null) as? ReturnStmt ?: fail("the built type is not returned directly", call)
        val method = ret.findAncestor(MethodDeclaration::class.java).orElse(null)
        check(method != null && !method.isStatic && method.parameters.isEmpty() && !ret.findAncestor(LambdaExpr::class.java).isPresent &&
            method.findAll(ReturnStmt::class.java).size == 1, call) { "it is not the only return of a no-argument instance method" }
        val builder = method!!.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        check(builder != null && builder.fullyQualifiedName.isPresent, call) { "its builder class is not a named project class" }
        val chain = ancestry(builder!!)
        // 2. path: the builder's final name field read through its getter.
        val pathCall = call.getArgument(0) as? MethodCallExpr
        check(pathCall != null && pathCall.arguments.isEmpty() && (pathCall.scope.isEmpty || pathCall.scope.get() is ThisExpr), call) {
            "its name is not a no-argument getter of the builder"
        }
        val (base, nameField) = chain.firstNotNullOfOrNull { type -> getterField(type, pathCall!!.nameAsString)?.let { type to it } }
            ?: fail("the name getter ${pathCall!!.nameAsString}() does not return a final field of the builder", call)
        check(isFinalField(base, nameField, "String"), call) { "the builder name $nameField is not a final String field" }
        // 3. the built value is only the creator handed to the registration callback with the builder's name and registry.
        val abstractOwner = chain.drop(1).firstOrNull { type ->
            type.methods.any { it.nameAsString == method.nameAsString && it.parameters.isEmpty() && it.isAbstract }
        } ?: fail("${method.nameAsString}() does not implement an abstract method of a project builder base", call)
        var registration: MethodCallExpr? = null
        for (unit in units) {
            for (direct in unit.findAll(MethodCallExpr::class.java)) {
                check(!(direct.nameAsString == method.nameAsString && direct.arguments.isEmpty()), call) {
                    "${method.nameAsString}() is called directly at ${where(direct)}, outside the registration callback"
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == method.nameAsString }) {
                val use = reference.parentNode.orElse(null) as? MethodCallExpr
                check(reference.scope is ThisExpr && use != null && use.arguments.any { it === reference } &&
                    reference.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === abstractOwner && registration == null, call) {
                    "${method.nameAsString} is referenced outside one this::${method.nameAsString} registration call: ${where(reference)}"
                }
                registration = use
            }
        }
        val register = registration ?: fail("no registration call hands ${method.nameAsString} to a callback", call)
        check(register.arguments.count { fieldName(it) == nameField } == 1, call) { "the registration call does not pass the builder name $nameField: $register" }
        val registryField = register.arguments.mapNotNull { fieldName(it) }.singleOrNull { it != nameField && isFinalField(base, it, null) }
            ?: fail("the registration call does not pass one final registry field of the builder: $register", call)
        val callbackField = register.scope.orElse(null)?.let { fieldName(it) }
        check(callbackField != null && isFinalField(base, callbackField, null), call) { "the registration callback is not a final field of the builder: $register" }
        val callbackType = fieldType(base, callbackField!!)
        val callbackInterface = classes.values.singleOrNull { it.isInterface && it.nameAsString == callbackType }
            ?: fail("the callback type $callbackType is not one project interface", call)
        val callbackMethod = callbackInterface.methods.filter { !it.isDefault && !it.isStatic && it.nameAsString == register.nameAsString }
            .singleOrNull() ?: fail("${callbackInterface.nameAsString} has no single abstract ${register.nameAsString}", call)
        check(classes.values.none { type -> type.implementedTypes.any { it.nameAsString == callbackInterface.nameAsString } }, call) {
            "a project class implements ${callbackInterface.nameAsString}, so its registration id is not the owner's"
        }
        // 4. every constructor of the builder passes Registries.ENTITY_TYPE to the base constructor parameter of the registry field.
        val registryParameter = constructorParameter(base, registryField)
            ?: fail("the registry field $registryField is not assigned from one base constructor parameter", call)
        val constructors = builder.findAll(ConstructorDeclaration::class.java).filter { it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === builder }
        check(base !== builder && constructors.isNotEmpty() && constructors.all { constructor ->
            val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            invocation != null && !invocation.isThis && invocation.arguments.size > registryParameter &&
                invocation.arguments[registryParameter].toString().removePrefix("net.minecraft.core.registries.") == "Registries.ENTITY_TYPE" &&
                base === chain[1]
        }, call) { "a constructor of ${builder.nameAsString} does not pass Registries.ENTITY_TYPE to ${base.nameAsString}" }
        // 5. the owner's own callback implementation registers under fromNamespaceAndPath(namespace field, name parameter).
        fun owners(getter: MethodDeclaration) = classes.values.filter { it.nameAsString == getter.type.asString().substringBefore('<') && !it.isInterface }
        val ownerGetter = base.methods.filter { it.parameters.isEmpty() && !it.isStatic && getterField(base, it.nameAsString) != null }
            .singleOrNull { owners(it).size == 1 } ?: fail("the builder base has no single owner getter", call)
        val owner = owners(ownerGetter).single()
        val implementation = owner.methods.singleOrNull { it.nameAsString == callbackMethod.nameAsString && it.parameters.size == callbackMethod.parameters.size }
            ?: fail("${owner.nameAsString} does not implement ${callbackInterface.nameAsString}#${callbackMethod.nameAsString}", call)
        val nameParameter = implementation.getParameter(0).nameAsString
        val ids = implementation.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "fromNamespaceAndPath" && it.arguments.size == 2 }
        val namespaceField = ids.singleOrNull()?.takeIf { (it.getArgument(1) as? NameExpr)?.nameAsString == nameParameter }?.let { fieldName(it.getArgument(0)) }
        check(namespaceField != null && isFinalField(owner, namespaceField, "String"), call) {
            "${owner.nameAsString}#${implementation.nameAsString} does not register under fromNamespaceAndPath(<namespace field>, $nameParameter)"
        }
        val namespaceGetter = owner.methods.singleOrNull { it.parameters.isEmpty() && !it.isStatic && getterField(owner, it.nameAsString) == namespaceField }
            ?: fail("${owner.nameAsString} has no getter of its namespace $namespaceField", call)
        check(owner.findAll(MethodReferenceExpr::class.java).any { it.scope is ThisExpr && it.identifier == implementation.nameAsString }, call) {
            "${owner.nameAsString} never hands this::${implementation.nameAsString} to its builders"
        }
        return Key("${ownerGetter.nameAsString}().${namespaceGetter.nameAsString}()", "${pathCall!!.nameAsString}()")
    }

    /** [type] and its project superclasses, nearest first. */
    private fun ancestry(type: ClassOrInterfaceDeclaration): List<ClassOrInterfaceDeclaration> {
        val result = mutableListOf(type)
        var current = type
        while (true) {
            val parent = current.extendedTypes.firstOrNull() ?: break
            val resolved = runCatching { parent.resolve().asReferenceType().qualifiedName }.getOrNull() ?: break
            current = classes[resolved] ?: break
            if (current in result) break
            result += current
        }
        return result
    }

    /** The field a no-argument getter named [name] of [type] returns (`return f;` / `return this.f;`), or null. */
    private fun getterField(type: ClassOrInterfaceDeclaration, name: String): String? {
        val getter = type.methods.singleOrNull { it.nameAsString == name && it.parameters.isEmpty() && !it.isStatic } ?: return null
        val statement = getter.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        return statement.expression.orElse(null)?.let { fieldName(it) }?.takeIf { field -> type.getFieldByName(field).isPresent }
    }

    private fun fieldName(expression: Expression): String? = when (expression) {
        is NameExpr -> expression.nameAsString
        is FieldAccessExpr -> expression.nameAsString.takeIf { expression.scope is ThisExpr }
        else -> null
    }

    private fun isFinalField(type: ClassOrInterfaceDeclaration, name: String, simpleType: String?): Boolean {
        val field: FieldDeclaration = type.getFieldByName(name).orElse(null) ?: return false
        return field.isFinal && !field.isStatic && (simpleType == null || field.elementType.asString().substringAfterLast('.') == simpleType)
    }

    private fun fieldType(type: ClassOrInterfaceDeclaration, name: String): String =
        type.getFieldByName(name).get().elementType.asString().substringBefore('<').substringAfterLast('.')

    /** The index of the constructor parameter of [type] that every constructor assigns to field [name]. */
    private fun constructorParameter(type: ClassOrInterfaceDeclaration, name: String): Int? {
        val indexes = type.constructors.map { constructor ->
            val assignment = constructor.body.statements.mapNotNull { (it as? ExpressionStmt)?.expression as? AssignExpr }
                .singleOrNull { fieldName(it.target) == name } ?: return null
            val parameter = (assignment.value as? NameExpr)?.nameAsString ?: return null
            constructor.parameters.indexOfFirst { it.nameAsString == parameter }.takeIf { it >= 0 } ?: return null
        }
        return indexes.distinct().singleOrNull()
    }

    private fun where(node: Node): String {
        val type = node.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?")
        return "$type:${node.begin.map { it.line }.orElse(0)}"
    }

    private inline fun check(value: Boolean, call: MethodCallExpr, reason: () -> String) {
        if (!value) fail(reason(), call)
    }

    private fun fail(reason: String, call: MethodCallExpr): Nothing = throw IllegalArgumentException(
        "26.1.2 EntityType.Builder#build takes the registry key the type is registered under (EntityType.java:1834, its description id " +
            "and loot table); the key of this builder's registration flow is not proven: $reason: $call")
}
