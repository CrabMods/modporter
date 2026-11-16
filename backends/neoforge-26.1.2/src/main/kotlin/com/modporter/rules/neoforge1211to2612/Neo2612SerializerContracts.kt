package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** Bind custom serializers across source units before changing their SDK representation. */
class Neo2612SerializerContracts(private val project: Path, units: List<CompilationUnit>) {
    private val sdk = "net.minecraft.world.item.crafting.RecipeSerializer"
    private val bridge by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes.LegacyRecipeBindings" }
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private data class Helper(val type: ClassOrInterfaceDeclaration, val factory: String, val recipe: String)
    private data class Registration(val sourceType: ClassOrInterfaceType)
    private val helpers = linkedMapOf<String, Helper>()

    init {
        fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val contract = type.implementedTypes.singleOrNull { it.nameAsString == "RecipeSerializer" && it.resolve().asReferenceType().qualifiedName == sdk } ?: continue
            require(!type.isInterface && type.extendedTypes.isEmpty() && type.implementedTypes.size == 1) {
                "Custom serializer inheritance needs a source-bound target contract: ${type.nameAsString}"
            }
            val getters = listOf("codec", "streamCodec").map { name ->
                val method = type.getMethodsByName(name).singleOrNull()
                    ?: throw IllegalArgumentException("Custom serializer must own one $name getter: ${type.nameAsString}")
                val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                val field = when (returned) {
                    is NameExpr -> returned.resolve()
                    is FieldAccessExpr -> if (returned.scope.isThisExpr) returned.resolve() else null
                    else -> null
                }
                require(method.isPublic && !method.isStatic && method.parameters.isEmpty() && field?.isField == true &&
                    field.asField().declaringType().qualifiedName == type.resolve().qualifiedName &&
                    type.fields.any { declaration -> declaration.isFinal && !declaration.isStatic && declaration.variables.any { it.nameAsString == field.name } }) {
                    "Custom serializer codec getter needs immutable source field ownership: $method"
                }
                method
            }
            val recipe = contract.typeArguments.orElseThrow().single().resolve().describe()
            require(getters[0].type.resolve().asReferenceType().qualifiedName == "com.mojang.serialization.MapCodec" &&
                getters[1].type.resolve().asReferenceType().qualifiedName == "net.minecraft.network.codec.StreamCodec") {
                "Custom serializer getters do not implement the source codec contracts: ${type.nameAsString}"
            }
            var factory = "modporterNativeSerializer"
            var index = 0
            while (type.members.any { member -> member is MethodDeclaration && member.nameAsString == factory }) factory = "modporterNativeSerializer${++index}"
            helpers[type.resolve().qualifiedName] = Helper(type, factory, recipe)
            val factoryName = factory
            add(unit) {
                contract.remove()
                getters.forEach { it.annotations.removeIf { annotation -> annotation.nameAsString == "Override" || annotation.nameAsString == "java.lang.Override" } }
                type.addMember(StaticJavaParser.parseMethodDeclaration("public $sdk<$recipe> $factoryName() { return $bridge.bind(new $sdk<>(codec(), streamCodec()), this); }"))
            }
        }
        val allowed = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        val registrations = linkedMapOf<String, Registration>()
        for (unit in units) for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val helper = helpers.values.singleOrNull { creation.type.nameAsString == it.type.nameAsString && creation.type.resolve().asReferenceType().qualifiedName == it.type.resolve().qualifiedName } ?: continue
            require(creation.anonymousClassBody.isEmpty) { "Custom serializer anonymous subclass needs codec dispatch transport: $creation" }
            val expression = creation.parentNode.orElse(null) as? ExpressionStmt
            val lambda = expression?.parentNode?.orElse(null) as? LambdaExpr
            val register = lambda?.parentNode?.orElse(null) as? MethodCallExpr
            val variable = register?.parentNode?.orElse(null) as? VariableDeclarator
            require(lambda != null && lambda.parameters.isEmpty() && register != null && register.nameAsString == "register" && register.arguments.size == 2 &&
                register.getArgument(1) === lambda && register.resolve().declaringType().qualifiedName == "net.neoforged.neoforge.registries.DeferredRegister" &&
                variable != null && variable.initializer.orElse(null) === register && variable.parentNode.orElse(null) is com.github.javaparser.ast.body.FieldDeclaration) {
                "Custom serializer construction needs a directly registered source factory: $creation"
            }
            val holder = variable.type as? ClassOrInterfaceType
            require(holder != null && holder.resolve().asReferenceType().qualifiedName == "net.neoforged.neoforge.registries.DeferredHolder" && holder.typeArguments.orElseThrow().size == 2) {
                "Custom serializer holder needs an explicit source result type: $variable"
            }
            val holderType = requireNotNull(holder)
            val resultType = holderType.typeArguments.orElseThrow()[1] as? ClassOrInterfaceType
            require(resultType != null && resultType.resolve().asReferenceType().qualifiedName == helper.type.resolve().qualifiedName &&
                holderType.typeArguments.orElseThrow()[0].resolve().asReferenceType().qualifiedName == sdk) {
                "Custom serializer holder does not preserve the source registry bound: $variable"
            }
            val result = requireNotNull(resultType)
            allowed += creation.type; allowed += result
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve().qualifiedName
            require(registrations.put("$owner.${variable.nameAsString}", Registration(
                StaticJavaParser.parseClassOrInterfaceType(result.resolve().describe()))) == null)
            val projected = holderType.clone()
            val native = StaticJavaParser.parseClassOrInterfaceType(sdk)
            if (result.typeArguments.isPresent) {
                // A helper may be non-generic; obtain the recipe parameter from its implemented contract.
                require(helper.type.typeParameters.size == result.typeArguments.orElseThrow().size) { "Custom serializer generic recipe projection is not bound: $result" }
            }
            val recipe = if (helper.type.typeParameters.isEmpty()) helper.recipe else {
                val parameters = helper.type.typeParameters.map { it.nameAsString }
                val parsed = StaticJavaParser.parseType(helper.recipe)
                for (reference in parsed.findAll(ClassOrInterfaceType::class.java)) {
                    val parameterIndex = parameters.indexOf(reference.nameAsString)
                    if (parameterIndex >= 0 && reference.scope.isEmpty) reference.replace(result.typeArguments.orElseThrow()[parameterIndex].clone())
                }
                // A type parameter can itself be the root type and has no replaceable parent.
                if (helper.recipe in parameters) result.typeArguments.orElseThrow()[parameters.indexOf(helper.recipe)].toString() else parsed.toString()
            }
            native.setTypeArguments(StaticJavaParser.parseType(recipe))
            projected.typeArguments.orElseThrow()[1] = native
            add(unit) {
                variable.setType(projected)
                creation.replace(MethodCallExpr(creation.clone(), helper.factory))
            }
        }
        for (unit in units) {
            for (reference in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (reference.nameAsString !in helpers.values.map { it.type.nameAsString }) continue
                val qualified = reference.resolve().asReferenceType().qualifiedName
                require(qualified !in helpers || reference in allowed || allowed.any {
                    it.range.isPresent && it.range == reference.range && it.findCompilationUnit().orElse(null) === unit
                }) { "Custom serializer source type escapes the registered adapter: $reference" }
            }
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "get" && it.arguments.isEmpty() && it.scope.isPresent }) {
                val declaration = when (val scope = call.scope.orElseThrow()) {
                    is NameExpr -> runCatching { scope.resolve() }.getOrNull()
                    is FieldAccessExpr -> runCatching { scope.resolve() }.getOrNull()
                    else -> null
                } ?: continue
                if (!declaration.isField) continue
                val field = declaration.asField()
                val registration = registrations["${field.declaringType().qualifiedName}.${field.name}"] ?: continue
                val parent = call.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === call) {
                    val method = parent.resolve()
                    require(method.declaringType().qualifiedName in helpers) { "Custom serializer identity method needs explicit target semantics: $parent" }
                    add(unit) {
                        val original = registration.sourceType.clone().setScope(StaticJavaParser.parseClassOrInterfaceType(method.declaringType().qualifiedName.substringBeforeLast('.')))
                        parent.setScope(MethodCallExpr(StaticJavaParser.parseExpression(bridge), "source")
                            .setTypeArguments(NodeList<com.github.javaparser.ast.type.Type>(original)).addArgument(call.clone()))
                    }
                } else {
                    val returned = parent as? ReturnStmt
                    val method = returned?.findAncestor(MethodDeclaration::class.java)?.orElse(null)
                    require(method != null && method.type.resolve().asReferenceType().qualifiedName == sdk) {
                        "Custom serializer value escapes its native registry return: $call"
                    }
                }
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun generated(): Map<Path, String> {
        if (helpers.isEmpty()) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRecipeBindings.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", bridge.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${bridge.replace('.', '/')}.java") to source)
    }
}
