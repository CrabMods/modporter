package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import kotlinx.serialization.json.*
import java.nio.file.Path

/** Source recipe serializers may decode mutable result stacks before native default components are bound. */
internal class Neo2612RecipeStacks(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver,
                                  private val mixins: Neo2612GeneratedMixins) {
    private val serializerTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.mapNotNull { type ->
        val contract = runCatching {
            type.resolve().allAncestors.singleOrNull { it.qualifiedName == "net.minecraft.world.item.crafting.RecipeSerializer" }
        }.getOrNull() ?: return@mapNotNull null
        val recipe = runCatching { contract.typeParametersValues().singleOrNull()?.asReferenceType()?.qualifiedName }.getOrNull()
        type to recipe
    }
    private val serializers = serializerTypes.mapTo(hashSetOf()) { it.first }
    private val serializedRecipes = serializerTypes.mapNotNullTo(hashSetOf()) { it.second }
    private var used = false
    private val installed = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
    private val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes"
    private val helper = "$pkg.LegacyRecipeStacks"
    private val stackCodecFields = setOf("CODEC", "STRICT_CODEC")
    private val codecFieldTypes = setOf(
        "com.mojang.serialization.Codec",
        "com.mojang.serialization.MapCodec",
        "net.minecraft.network.codec.StreamCodec"
    )
    private val codecMethods = setOf(
        "decode", "parse", "encode", "encodeStart",
        "fieldOf", "optionalFieldOf", "lenientOptionalFieldOf",
        "listOf", "xmap", "flatXmap", "comapFlatMap", "validate"
    )
    private val projectCodecFields: Map<Pair<String, String>, VariableDeclarator> = buildMap {
        for (unit in units) {
            for (typeDecl in unit.findAll(TypeDeclaration::class.java)) {
                val fqn = typeDecl.fullyQualifiedName.orElse(null) ?: continue
                for (fieldDecl in typeDecl.fields) {
                    if (!fieldDecl.isStatic || !fieldDecl.isFinal) continue
                    for (variable in fieldDecl.variables) {
                        val resolvedType = runCatching { variable.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        if (resolvedType in codecFieldTypes) put(fqn to variable.nameAsString, variable)
                    }
                }
            }
        }
    }
    private val helperFieldRoots: java.util.IdentityHashMap<VariableDeclarator, LinkedHashSet<ClassOrInterfaceDeclaration>> =
        java.util.IdentityHashMap<VariableDeclarator, LinkedHashSet<ClassOrInterfaceDeclaration>>().also { rootsMap ->
            val queue = ArrayDeque<VariableDeclarator>()
            fun addRoot(target: VariableDeclarator, root: ClassOrInterfaceDeclaration) {
                if (rootsMap.getOrPut(target) { linkedSetOf() }.add(root)) queue.addLast(target)
            }
            for (serializer in serializers) {
                for (target in referencedCodecFields(serializer)) addRoot(target, serializer)
            }
            for (variable in projectCodecFields.values) {
                val declaration = variable.parentNode.orElse(null) as? FieldDeclaration ?: continue
                val owner = declaration.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                if (owner.fullyQualifiedName.orElse(null) !in serializedRecipes) continue
                for (target in referencedCodecFields(variable)) addRoot(target, owner)
            }
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                val roots = rootsMap[current].orEmpty().toList()
                for (next in referencedCodecFields(current)) {
                    for (root in roots) addRoot(next, root)
                }
            }
        }
    private val helperInstallRoots: Set<ClassOrInterfaceDeclaration> =
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>()).also { installRoots ->
            for ((helperVar, roots) in helperFieldRoots) {
                val usesStackCodec = helperVar.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString in codecMethods }
                    .any { call -> call.scope.orElse(null)?.let(::isStackCodecRef) == true } ||
                    helperVar.findAll(FieldAccessExpr::class.java).any(::isStackCodecRef)
                if (usesStackCodec) installRoots.addAll(roots)
            }
        }

    private fun referencedCodecFields(node: Node): List<VariableDeclarator> {
        val result = mutableListOf<VariableDeclarator>()
        for (expr in node.findAll(FieldAccessExpr::class.java)) {
            val resolved = runCatching { Neo2612Resolution.field(expr, types) }.getOrNull() ?: continue
            if (!resolved.isField) continue
            projectCodecFields[resolved.asField().declaringType().qualifiedName to resolved.name]?.let { result += it }
        }
        for (expr in node.findAll(NameExpr::class.java)) {
            if ((expr.parentNode.orElse(null) as? FieldAccessExpr)?.scope === expr) continue
            val resolved = runCatching { expr.resolve() }.getOrNull() ?: continue
            if (!resolved.isField) continue
            projectCodecFields[resolved.asField().declaringType().qualifiedName to resolved.name]?.let { result += it }
        }
        return result
    }

    private fun isStackCodecRef(expr: Expression): Boolean {
        val resolved = runCatching {
            when (expr) {
                is FieldAccessExpr -> Neo2612Resolution.field(expr, types)
                is NameExpr -> expr.resolve()
                else -> null
            }
        }.getOrNull() ?: return false
        return resolved.isField &&
            resolved.asField().declaringType().qualifiedName == "net.minecraft.world.item.ItemStack" &&
            resolved.name in stackCodecFields
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (root in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (root !in helperInstallRoots) continue
            require(!root.isInterface) { "Recipe stack codec needs a concrete source serializer initializer: ${root.nameAsString}" }
            use()
            if (installed.add(root)) actions += { root.addStaticInitializer().addStatement(StaticJavaParser.parseStatement("$helper.install();")) }
        }
        val callScopes = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Expression, Boolean>())
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in codecMethods }) {
            val owners = codecOwners(call)
            if (owners.isEmpty()) continue
            val field = call.scope.orElse(null) ?: continue
            val resolved = runCatching {
                when (field) {
                    is FieldAccessExpr -> Neo2612Resolution.field(field, types)
                    is NameExpr -> field.resolve()
                    else -> null
                }
            }.getOrNull() ?: continue
            if (!resolved.isField || resolved.asField().declaringType().qualifiedName != "net.minecraft.world.item.ItemStack" || resolved.name !in stackCodecFields) continue
            val fieldName = resolved.name
            require(field is NameExpr || field.toString() in setOf("ItemStack.$fieldName", "net.minecraft.world.item.ItemStack.$fieldName")) {
                "Recipe ItemStack codec qualifier needs evaluation-preserving transport: $field"
            }
            owners.forEach { owner ->
                require(!owner.isInterface) { "Recipe stack codec needs a concrete source serializer initializer: ${owner.nameAsString}" }
            }
            callScopes.add(field)
            use()
            for (owner in owners) {
                if (owner.findCompilationUnit().orElse(null) === unit && installed.add(owner)) {
                    actions += { owner.addStaticInitializer().addStatement(StaticJavaParser.parseStatement("$helper.install();")) }
                }
            }
            actions += { call.setScope(StaticJavaParser.parseExpression("$helper.$fieldName")) }
        }
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field in callScopes) continue
            val owners = codecOwners(field)
            if (owners.isEmpty()) continue
            if ((field.parentNode.orElse(null) as? MethodCallExpr)?.scope?.orElse(null) === field) continue
            val resolved = runCatching { Neo2612Resolution.field(field, types) }.getOrNull() ?: continue
            if (!resolved.isField || resolved.asField().declaringType().qualifiedName != "net.minecraft.world.item.ItemStack" || resolved.name !in stackCodecFields) continue
            val fieldName = resolved.name
            require(field.toString() in setOf("ItemStack.$fieldName", "net.minecraft.world.item.ItemStack.$fieldName")) {
                "Recipe stack codec qualifier needs evaluation-preserving transport: $field"
            }
            owners.forEach { owner ->
                require(!owner.isInterface) { "Recipe stack codec needs a concrete source serializer initializer: ${owner.nameAsString}" }
            }
            use()
            for (owner in owners) {
                if (owner.findCompilationUnit().orElse(null) === unit && installed.add(owner)) {
                    actions += { owner.addStaticInitializer().addStatement(StaticJavaParser.parseStatement("$helper.install();")) }
                }
            }
            actions += { field.replace(StaticJavaParser.parseExpression("$helper.$fieldName")) }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val owner = creation.ancestorClasses().firstOrNull(::isLegacyRecipeCodecs) ?: continue
            if (creation.anonymousClassBody.isPresent || creation.scope.isPresent || creation.arguments.size !in 1..2) continue
            val createdType = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdType != "net.minecraft.world.item.ItemStack") continue
            val itemArgType = runCatching { creation.arguments[0].calculateResolvedType().asReferenceType() }.getOrNull() ?: continue
            val isItemLike = itemArgType.qualifiedName == "net.minecraft.world.level.ItemLike" ||
                runCatching { itemArgType.allAncestors.any { it.qualifiedName == "net.minecraft.world.level.ItemLike" } }.getOrDefault(false)
            if (!isItemLike) continue
            if (creation.arguments.size == 2) {
                val countType = runCatching { creation.arguments[1].calculateResolvedType() }.getOrNull() ?: continue
                val isInt = (countType.isPrimitive && countType.asPrimitive().name == "INT") ||
                    (countType.isReferenceType && countType.asReferenceType().qualifiedName == "java.lang.Integer")
                if (!isInt) continue
            }
            require(!owner.isInterface) { "Recipe stack codec needs a concrete source serializer initializer: ${owner.nameAsString}" }
            use()
            if (owner.findCompilationUnit().orElse(null) === unit && installed.add(owner)) {
                actions += { owner.addStaticInitializer().addStatement(StaticJavaParser.parseStatement("$helper.install();")) }
            }
            val countArg = if (creation.arguments.size == 2) creation.arguments[1].toString() else "1"
            val itemArg = creation.arguments[0].toString()
            actions += { creation.replace(StaticJavaParser.parseExpression("$helper.create($itemArg, $countArg)")) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "set" && it.arguments.size == 2 }) {
            val owner = call.ancestorClasses().firstOrNull(::isLegacyRecipeCodecs) ?: continue
            val scope = call.scope.orElse(null) ?: continue
            val receiverType = runCatching { scope.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (receiverType != "net.minecraft.world.item.ItemStack") continue
            val keyType = runCatching { call.arguments[0].calculateResolvedType().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (keyType != "net.minecraft.core.component.DataComponentType") continue
            require(!owner.isInterface) { "Recipe stack codec needs a concrete source serializer initializer: ${owner.nameAsString}" }
            use()
            if (owner.findCompilationUnit().orElse(null) === unit && installed.add(owner)) {
                actions += { owner.addStaticInitializer().addStatement(StaticJavaParser.parseStatement("$helper.install();")) }
            }
            val args0 = call.arguments[0].toString()
            val args1 = call.arguments[1].toString()
            actions += { call.replace(StaticJavaParser.parseExpression("$helper.set($scope, $args0, $args1)")) }
        }
        return actions
    }
    private fun isLegacyRecipeCodecs(type: ClassOrInterfaceDeclaration): Boolean {
        val fqn = type.fullyQualifiedName.orElse(null) ?: return false
        return fqn.startsWith("com.modporter.generated.") && fqn.endsWith(".compat.LegacyRecipeCodecs")
    }

    private fun codecOwners(expression: Expression): List<ClassOrInterfaceDeclaration> {
        expression.ancestorClasses().firstOrNull { it in serializers || isLegacyRecipeCodecs(it) }?.let { return listOf(it) }
        val variable = expression.findAncestor(VariableDeclarator::class.java).orElse(null) ?: return emptyList()
        val declaration = variable.parentNode.orElse(null) as? FieldDeclaration ?: return emptyList()
        if (!declaration.isStatic || !declaration.isFinal) return emptyList()
        val classOwner = declaration.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        if (classOwner != null && classOwner.fullyQualifiedName.orElse(null) in serializedRecipes) {
            val type = runCatching { variable.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (type in codecFieldTypes) return listOf(classOwner)
        }
        return helperFieldRoots[variable]?.toList().orEmpty()
    }

    private fun com.github.javaparser.ast.Node.ancestorClasses(): Sequence<ClassOrInterfaceDeclaration> = generateSequence(parentNode.orElse(null)) { it.parentNode.orElse(null) }
        .filterIsInstance<ClassOrInterfaceDeclaration>()
    private fun use() {
        if (used) return
        used = true
        val hooks = Json.parseToJsonElement(resource("recipe-stack-hooks.json")).jsonObject
        for ((name, value) in hooks) {
            val contract = value.jsonObject
            mixins.register(project, Neo2612GeneratedMixins.Mixin(name,
                expand(resource("$name.java.template"), "@PACKAGE@", helper, mixins.packageName(project)),
                contract.getValue("target").jsonPrimitive.content, contract.getValue("source").jsonPrimitive.content,
                contract.getValue("sha256").jsonPrimitive.content, family = "recipe stack binding fence"))
        }
    }
    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyRecipeStacks.java") to supportSource(project))

    companion object {
        private fun resource(name: String) = requireNotNull(Neo2612RecipeStacks::class.java.getResourceAsStream("/rules/neoforge1211to2612/$name"))
            .bufferedReader().use { it.readText() }
        private fun expand(text: String, pkg: String, helper: String, mixins: String) = text.replace("@PACKAGE@", pkg)
            .replace("@CONSTRUCTOR@", "$mixins.LegacyRecipeStackConstructor").replace("@MAP_ACCESS@", "$mixins.LegacyRecipeComponentMapAccess").replace("@HELPER@", helper)
        fun supportSource(project: Path): String {
            val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes"
            return expand(resource("LegacyRecipeStacks.java.template"), pkg, "$pkg.LegacyRecipeStacks", Neo2612GeneratedMixins().packageName(project))
        }
    }
}
