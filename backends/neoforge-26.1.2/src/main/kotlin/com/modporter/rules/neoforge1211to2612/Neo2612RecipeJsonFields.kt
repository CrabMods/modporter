package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.isRegularFile

/**
 * Ingredient-bearing JSON keys of the project's own recipe types, derived from their serializers.
 *
 * Bound shape: a recipe serializer registered as `REGISTER.register("name", () -> new Serializer<..>(Recipe.class))` on a
 * `DeferredRegister.create(Registries.RECIPE_SERIALIZER, namespace)`, whose class decodes the recipe with a Gson
 * instance built in its own body: `registerTypeHierarchyAdapter|registerTypeAdapter(Ingredient.class, new A())`
 * where A#deserialize decodes its JSON argument with `Ingredient.CODEC.decode|parse(JsonOps.INSTANCE, json)`, and
 * for list fields `registerTypeAdapter(new TypeToken<NonNullList<Ingredient>>(){}.getType(), new B())` where
 * B#deserialize reads each element through `context.deserialize(element, Ingredient.class)`. The recipe class (and its
 * source superclasses) then names the keys: a field of type Ingredient or NonNullList<Ingredient>, exposed (when the
 * Gson builder calls excludeFieldsWithoutExposeAnnotation) under its @SerializedName or field name. Such a key holds
 * exactly what Ingredient.CODEC reads, so Neo2612RecipeData#ingredient rewrites it to the 26.1.2 grammar that the same
 * code decodes to the same ingredient.
 */
internal class Neo2612RecipeJsonFields(private val project: Path) {
    data class Contract(val single: List<String>, val list: List<String>, val legacyIngredients: Boolean = false,
                        val stacks: List<String> = emptyList(), val stackLists: List<String> = emptyList(),
                        val map: List<String> = emptyList())

    /** Recipe type id -> ingredient keys. */
    val contracts = linkedMapOf<String, Contract>()
    /** Project recipe type ids whose serializer shape binds no ingredient keys, with the reason. */
    val unbound = linkedMapOf<String, String>()

    private val units: List<CompilationUnit>
    private val types: Map<String, ClassOrInterfaceDeclaration>
    private val nestedTypes: Map<String, ClassOrInterfaceDeclaration>
    /** Only the exact generated bridge is equivalent for nonempty ingredient JSON; a similarly named codec is not. */
    private val emptyBridge by lazy {
        val mod = Neo2612ModMetadata.modIdOrNull(project)
        if (mod == null) null else {
            val name = "com.modporter.generated.$mod.v2612.recipes.LegacyEmptyIngredient"
            val file = project.resolve("src/main/java/${name.replace('.', '/')}.java")
            val expected = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyEmptyIngredient.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", name.substringBeforeLast('.')).replace("@MODID@", mod)
            name.takeIf { file.isRegularFile() && file.readText() == expected }
        }
    }
    private val opsBridge by lazy {
        val mod = Neo2612ModMetadata.modIdOrNull(project)
        if (mod == null) null else {
            val name = "com.modporter.generated.$mod.v2612.recipes.LegacyRecipeOps"
            val file = project.resolve("src/main/java/${name.replace('.', '/')}.java")
            val expected = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRecipeOps.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", name.substringBeforeLast('.'))
            name.takeIf { file.isRegularFile() && file.readText() == expected }
        }
    }
    private val stackBridge by lazy {
        Neo2612ModMetadata.modIdOrNull(project)?.let { mod ->
            val name = "com.modporter.generated.$mod.v2612.recipes.LegacyRecipeStacks"
            val file = project.resolve("src/main/java/${name.replace('.', '/')}.java")
            name.takeIf { file.isRegularFile() && file.readText() == Neo2612RecipeStacks.supportSource(project) }
        }
    }
    private fun jsonOps(expression: Expression): Boolean = expression.toString().endsWith("JsonOps.INSTANCE") ||
        expression is MethodCallExpr && expression.nameAsString == "context" && expression.arguments.size == 1 &&
        expression.scope.orElse(null)?.toString() == opsBridge && expression.getArgument(0).toString().endsWith("JsonOps.INSTANCE")

    init {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        units = Neo2612SourceSets.conventionalJavaRoots(project).take(1).flatMap { Neo2612SourceSets.javaFiles(it) }
            .mapNotNull { file -> parser.parse(file.readText()).result.orElse(null) }
        val allDecls = units.flatMap { u -> u.findAll(ClassOrInterfaceDeclaration::class.java).map { u to it } }
        types = allDecls.map { it.second }.groupBy { it.nameAsString }
            .filterValues { it.size == 1 }.mapValues { it.value.single() }
        val byQualified = mutableMapOf<String, MutableList<ClassOrInterfaceDeclaration>>()
        for ((unit, decl) in allDecls) {
            val chain = generateSequence(decl) { it.parentNode.orElse(null) as? ClassOrInterfaceDeclaration }
                .toList().asReversed().joinToString(".") { it.nameAsString }
            byQualified.getOrPut(chain) { mutableListOf() } += decl
            unit.packageDeclaration.ifPresent { pkg ->
                byQualified.getOrPut("${pkg.nameAsString}.$chain") { mutableListOf() } += decl
            }
        }
        nestedTypes = byQualified.filterValues { it.size == 1 }.mapValues { it.value.single() }
        bind()
    }

    private fun resolveType(unit: CompilationUnit, context: com.github.javaparser.ast.Node, raw: String): ClassOrInterfaceDeclaration? {
        val clean = raw.substringBefore('<').trim()
        val outer = clean.substringBefore('.')
        val pkgPrefix = unit.packageDeclaration.orElse(null)?.nameAsString?.let { "$it." } ?: ""
        var encl = context.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        while (encl != null) {
            val enclChain = generateSequence(encl) { it.parentNode.orElse(null) as? ClassOrInterfaceDeclaration }
                .toList().asReversed().joinToString(".") { it.nameAsString }
            nestedTypes["$pkgPrefix$enclChain.$clean"]?.let { return it }
            nestedTypes["$enclChain.$clean"]?.let { return it }
            encl = encl.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        }
        val fromExplicitImport = unit.imports.firstNotNullOfOrNull { imp ->
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString.endsWith(".$outer")) {
                nestedTypes["${imp.nameAsString.substringBeforeLast('.')}.$clean"]
            } else null
        }
        if (fromExplicitImport != null) return fromExplicitImport
        val fromWildcard = unit.imports.firstNotNullOfOrNull { imp ->
            if (!imp.isStatic && imp.isAsterisk) nestedTypes["${imp.nameAsString}.$clean"] else null
        }
        if (fromWildcard != null) return fromWildcard
        return nestedTypes["$pkgPrefix$clean"] ?: nestedTypes[clean] ?: types[clean]
    }

    private fun imports(node: com.github.javaparser.ast.Node, qualified: String): Boolean {
        val unit = node.findCompilationUnit().orElse(null) ?: return false
        val simple = qualified.substringAfterLast('.')
        return unit.imports.any { !it.isStatic && ((!it.isAsterisk && it.nameAsString == qualified) ||
            (it.isAsterisk && it.nameAsString == qualified.substringBeforeLast('.'))) } ||
            unit.packageDeclaration.map { it.nameAsString == qualified.substringBeforeLast('.') }.orElse(false) && types[simple] != null
    }

    private fun isType(type: Expression, qualified: String): Boolean = when (type) {
        is NameExpr -> type.nameAsString == qualified.substringAfterLast('.') && imports(type, qualified)
        is FieldAccessExpr -> type.toString() == qualified
        else -> false
    }

    private fun constant(expression: Expression): String? = when (expression) {
        is StringLiteralExpr -> expression.asString()
        is NameExpr -> expression.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { field(it, expression.nameAsString) }
        is FieldAccessExpr -> (expression.scope as? NameExpr)?.let { types[it.nameAsString] }?.let { field(it, expression.nameAsString) }
        else -> null
    }

    private fun field(owner: ClassOrInterfaceDeclaration, name: String): String? = owner.fields.firstNotNullOfOrNull { declaration ->
        if (!declaration.isStatic || !declaration.isFinal) null
        else declaration.variables.singleOrNull { it.nameAsString == name }?.initializer?.orElse(null)?.let(::constant)
    }

    private fun bind() {
        val registers = linkedMapOf<String, String>()
        for (unit in units) for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) for (declaration in owner.fields) {
            for (variable in declaration.variables) {
                val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (call.nameAsString != "create" || call.arguments.size != 2 || call.scope.map { it.toString().substringAfterLast('.') }.orElse("") != "DeferredRegister") continue
                if (!call.getArgument(0).toString().endsWith("RECIPE_SERIALIZER")) continue
                val namespace = constant(call.getArgument(1)) ?: continue
                registers[variable.nameAsString] = namespace
                registers["${owner.nameAsString}.${variable.nameAsString}"] = namespace
            }
        }
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "register" && it.arguments.size == 2 }) {
            val namespace = call.scope.orElse(null)?.toString()?.let { registers[it] } ?: continue
            val name = constant(call.getArgument(0)) ?: continue
            val id = "$namespace:$name"
            val factoryArg = call.getArgument(1)
            val supplied = ((factoryArg as? LambdaExpr)?.takeIf { it.parameters.isEmpty() }?.body
                as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression
            // Neo2612SerializerContracts adapts `new Serializer(...)` to its native record through `.modporterNativeSerializer()`.
            val creation = (supplied as? MethodCallExpr)?.takeIf { it.arguments.isEmpty() && it.nameAsString.matches(Regex("modporterNativeSerializer\\d*")) }
                ?.scope?.orElse(null) as? ObjectCreationExpr ?: supplied as? ObjectCreationExpr
            val recipe = (creation?.arguments?.singleOrNull() as? ClassExpr)?.type as? ClassOrInterfaceType
            if (creation != null && recipe != null) {
                val serializer = resolveType(unit, call, creation.type.nameWithScope) ?: run { unbound[id] = "serializer class is not a source type"; null } ?: continue
                val recipeType = resolveType(unit, call, recipe.nameWithScope) ?: run { unbound[id] = "recipe class is not a source type"; null } ?: continue
                val reason = contract(serializer, recipeType)
                if (reason is String) unbound[id] = reason else contracts[id] = reason as Contract
                continue
            }
            val codecSerializerName = when {
                factoryArg is MethodReferenceExpr && factoryArg.identifier == "new" -> factoryArg.scope.toString()
                creation != null && creation.arguments.isEmpty() -> creation.type.nameWithScope
                else -> null
            }
            val codecSerializer = codecSerializerName?.let { resolveType(unit, call, it) }
            if (codecSerializer != null) {
                val reason = codecContract(codecSerializer)
                if (reason is String) unbound[id] = reason else contracts[id] = reason as Contract
                continue
            }
            unbound[id] = "serializer is not constructed from one recipe class literal"
        }
    }

    /** Codec contract of a 0-arg `RecipeSerializer` using `RecordCodecBuilder.mapCodec(...)`, or failure reason. */
    private fun codecContract(serializer: ClassOrInterfaceDeclaration): Any {
        val chain = mutableListOf<ClassOrInterfaceDeclaration>()
        val seen = mutableSetOf<ClassOrInterfaceDeclaration>()
        var current: ClassOrInterfaceDeclaration? = serializer
        while (current != null && seen.add(current)) {
            chain += current
            val unit = current.findCompilationUnit().orElse(null)
            val nextName = current.extendedTypes.firstOrNull()?.nameWithScope
            current = if (unit != null && nextName != null) resolveType(unit, current, nextName) else null
        }
        val mapCodecs = chain.flatMap { decl ->
            decl.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "mapCodec" && call.arguments.size == 1 &&
                    call.scope.map { it.toString().substringAfterLast('.') == "RecordCodecBuilder" }.orElse(false)
            }
        }
        val codecFactories = mapCodecs.ifEmpty { listOfNotNull(enclosingCodecFactory(serializer)) }
        val groups = codecFactories.flatMap { mc ->
            mc.findAll(MethodCallExpr::class.java).filter { g ->
                g.nameAsString == "group" && (g.parentNode.orElse(null) as? MethodCallExpr)?.nameAsString == "apply"
            }
        }
        if (groups.isEmpty()) return "serializer has neither a recipe class literal nor a RecordCodecBuilder.mapCodec group"
        val singles = mutableListOf<String>()
        val lists = mutableListOf<String>()
        val stacks = mutableListOf<String>()
        val stackLists = mutableListOf<String>()
        val maps = mutableListOf<String>()
        var legacyIngredients = false
        val singleIngredientBases = setOf(
            "Ingredient.CODEC", "Ingredient.CODEC_NONEMPTY",
            "$INGREDIENT.CODEC", "$INGREDIENT.CODEC_NONEMPTY"
        )
        val emptyIngredientBases = emptyBridge?.let { setOf("$it.CODEC", "$it.CODEC_NONEMPTY") }.orEmpty()
        val bareIngredientWord = Regex("""\b(?:Ingredient|LegacyEmptyIngredient)\b""")
        val standaloneIngredientCodec = Regex("""\bIngredient\.CODEC(?:_NONEMPTY)?\b""")
        for (group in groups) for (entry in group.arguments) {
            val codecExpr = (entry as? MethodCallExpr)?.takeIf { it.nameAsString == "forGetter" && it.arguments.size == 1 }
                ?.scope?.orElse(null) ?: entry
            if (codecExpr.toString() in setOf("ShapedRecipePattern.MAP_CODEC", "net.minecraft.world.item.crafting.ShapedRecipePattern.MAP_CODEC")) {
                maps += "key"
                continue
            }
            if (codecExpr is MethodCallExpr && codecExpr.nameAsString in setOf("fieldOf", "optionalFieldOf") && codecExpr.arguments.isNotEmpty()) {
                val key = (codecExpr.getArgument(0) as? StringLiteralExpr)?.asString()
                    ?: return "non-literal codec field in $codecExpr"
                val scopeExpr = codecExpr.scope.orElse(null)
                val base = scopeExpr?.toString().orEmpty()
                val unbounded = (scopeExpr as? MethodCallExpr)?.takeIf {
                    it.nameAsString == "unboundedMap" && it.arguments.size == 2 &&
                        it.scope.map { s -> s.toString() in setOf("Codec", "com.mojang.serialization.Codec") }.orElse(false) &&
                        it.getArgument(0).toString().trim() in setOf("Codec.STRING", "com.mojang.serialization.Codec.STRING")
                }
                val mapValue = unbounded?.getArgument(1)?.toString()?.trim()
                when {
                    base in singleIngredientBases -> singles += key
                    base in emptyIngredientBases -> {
                        singles += key
                        legacyIngredients = true
                    }
                    mapValue != null && mapValue in singleIngredientBases -> maps += key
                    mapValue != null && mapValue in emptyIngredientBases -> {
                        maps += key
                        legacyIngredients = true
                    }
                    (base.endsWith(".listOf()") || base.startsWith("NonNullList.codecOf(") || base.startsWith("net.minecraft.core.NonNullList.codecOf(")) &&
                        emptyBridge != null && base.contains("$emptyBridge.CODEC") -> {
                        lists += key
                        legacyIngredients = true
                    }
                    (base.endsWith(".listOf()") || base.startsWith("NonNullList.codecOf(") || base.startsWith("net.minecraft.core.NonNullList.codecOf(")) &&
                        standaloneIngredientCodec.containsMatchIn(base) -> lists += key
                    bareIngredientWord.containsMatchIn(codecExpr.toString()) -> return "unrecognized Ingredient codec in $codecExpr"
                    codecExpr.toString().contains("ItemStack") || (stackBridge != null && codecExpr.toString().contains("$stackBridge.CODEC")) ->
                        if (base.contains("listOf") || base.contains("codecOf")) stackLists += key else stacks += key
                }
            } else if (bareIngredientWord.containsMatchIn(codecExpr.toString())) {
                return "unrecognized Ingredient codec entry $codecExpr"
            }
        }
        return Contract(singles, lists, legacyIngredients, stacks, stackLists, maps)
    }

    /** A nested serializer can return a single static codec field of its enclosing recipe class. */
    private fun enclosingCodecFactory(serializer: ClassOrInterfaceDeclaration): MethodCallExpr? {
        val owner = serializer.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (!serializer.isStatic || serializer.extendedTypes.isNotEmpty() || serializer.implementedTypes.isNotEmpty()) return null
        val codec = serializer.getMethodsByName("codec").singleOrNull()?.takeIf { it.parameters.isEmpty() } ?: return null
        val statement = codec.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        val name = (statement.expression.orElse(null) as? NameExpr)?.nameAsString ?: return null
        if (serializer.fields.any { field -> field.variables.any { it.nameAsString == name } }) return null

        val declaration = owner.fields.singleOrNull { field -> field.variables.any { it.nameAsString == name } } ?: return null
        if (!declaration.isStatic || !declaration.isFinal) return null
        val variable = declaration.variables.singleOrNull { it.nameAsString == name } ?: return null
        val type = codec.type as? ClassOrInterfaceType ?: return null
        if (variable.type != type || type.typeArguments.orElse(null)?.singleOrNull()?.asString() != owner.nameAsString ||
            (type.nameWithScope != MAP_CODEC && (type.nameWithScope != "MapCodec" || !imports(type, MAP_CODEC)))) return null
        val init = variable.initializer.orElse(null) as? MethodCallExpr ?: return null
        val builder = init.scope.orElse(null) ?: return null
        return init.takeIf {
            it.nameAsString == "mapCodec" && it.arguments.size == 1 && isType(builder, "com.mojang.serialization.codecs.RecordCodecBuilder")
        }
    }

    /** The Gson contract of [serializer] for [recipe], or the reason it does not bind. */
    private fun contract(serializer: ClassOrInterfaceDeclaration, recipe: ClassOrInterfaceDeclaration): Any {
        val registrations = serializer.findAll(MethodCallExpr::class.java)
            .filter { it.nameAsString in setOf("registerTypeHierarchyAdapter", "registerTypeAdapter") && it.arguments.size == 2 }
        fun adapter(call: MethodCallExpr): ClassOrInterfaceDeclaration? =
            (call.getArgument(1) as? ObjectCreationExpr)?.takeIf { it.arguments.isEmpty() && it.anonymousClassBody.isEmpty }?.let { types[it.type.nameAsString] }
        fun deserialize(adapter: ClassOrInterfaceDeclaration): MethodDeclaration? = adapter.getMethodsByName("deserialize").singleOrNull { it.parameters.size == 3 }
        val single = registrations.filter { (it.getArgument(0) as? ClassExpr)?.type?.let { type -> type.asString() == "Ingredient" && imports(it, INGREDIENT) } == true }
            .mapNotNull(::adapter).singleOrNull() ?: return "no source Ingredient adapter"
        val read = deserialize(single) ?: return "Ingredient adapter has no deserialize method"
        val json = read.getParameter(0).nameAsString
        val decodes = read.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString in setOf("decode", "parse") && call.arguments.size == 2 && call.scope.map { isType(it, "$INGREDIENT.CODEC") ||
                (it is FieldAccessExpr && it.nameAsString == "CODEC" && isType(it.scope, INGREDIENT)) ||
                emptyBridge?.let { bridge -> it.toString() == "$bridge.CODEC" } == true }.orElse(false) &&
                jsonOps(call.getArgument(0)) && (call.getArgument(1) as? NameExpr)?.nameAsString == json
        }
        if (decodes.isEmpty()) return "Ingredient adapter does not decode its JSON with Ingredient.CODEC"
        val legacyIngredients = decodes.all { it.scope.orElse(null)?.toString() == emptyBridge?.let { bridge -> "$bridge.CODEC" } }
        val listAdapter = registrations.filter { call ->
            val token = (call.getArgument(0) as? MethodCallExpr)?.takeIf { it.nameAsString == "getType" }?.scope?.orElse(null) as? ObjectCreationExpr
            token != null && token.type.nameAsString == "TypeToken" && token.type.typeArguments.map { it.singleOrNull()?.asString() == "NonNullList<Ingredient>" }.orElse(false)
        }.mapNotNull(::adapter).singleOrNull()
        val listReads = listAdapter?.let(::deserialize)?.findAll(MethodCallExpr::class.java)?.any { call ->
            call.nameAsString == "deserialize" && call.arguments.size == 2 && (call.getArgument(1) as? ClassExpr)?.type?.asString() == "Ingredient"
        } == true
        val stack = registrations.filter { (it.getArgument(0) as? ClassExpr)?.type?.asString() == "ItemStack" && imports(it, ITEM_STACK) }
            .mapNotNull(::adapter).singleOrNull()
        val stackReads = stack != null && Neo2612RecipeStackFields.binds(serializer, stack, ::jsonOps, stackBridge)
        val stackList = registrations.filter { call ->
            val token = (call.getArgument(0) as? MethodCallExpr)?.takeIf { it.nameAsString == "getType" }?.scope?.orElse(null) as? ObjectCreationExpr
            token != null && token.type.nameAsString == "TypeToken" && token.type.typeArguments.map { it.singleOrNull()?.asString() == "NonNullList<ItemStack>" }.orElse(false)
        }.mapNotNull(::adapter).singleOrNull()
        val stackListReads = stackList?.let(::deserialize)?.findAll(MethodCallExpr::class.java)?.any { call ->
            call.nameAsString == "deserialize" && call.arguments.size == 2 && (call.getArgument(1) as? ClassExpr)?.type?.asString() == "ItemStack"
        } == true
        val exposedOnly = serializer.findAll(MethodCallExpr::class.java).any { it.nameAsString == "excludeFieldsWithoutExposeAnnotation" }
        val singles = mutableListOf<String>()
        val lists = mutableListOf<String>()
        val stacks = mutableListOf<String>()
        val stackLists = mutableListOf<String>()
        var current: ClassOrInterfaceDeclaration? = recipe
        val seen = mutableSetOf<String>()
        while (current != null && seen.add(current.nameAsString)) {
            for (declaration in current.fields) {
                if (declaration.isStatic || declaration.isTransient) continue
                if (exposedOnly && declaration.annotations.none { it.nameAsString == "Expose" }) continue
                val serialized = declaration.annotations.firstOrNull { it.nameAsString == "SerializedName" }
                    ?.let { (it as? SingleMemberAnnotationExpr)?.memberValue as? StringLiteralExpr }?.asString()
                for (variable in declaration.variables) {
                    val key = serialized ?: variable.nameAsString
                    val type = variable.type.asString()
                    when {
                        type == "ItemStack" && imports(declaration, ITEM_STACK) ->
                            if (stackReads) stacks += key else return "item stack field $key has no bound source alias reader/native codec writer"
                        type == "NonNullList<ItemStack>" && imports(declaration, ITEM_STACK) ->
                            if (stackReads && stackListReads) stackLists += key else return "item stack list field $key has no bound source alias reader/native codec writer"
                        type == "Ingredient" && imports(declaration, INGREDIENT) -> singles += key
                        type == "NonNullList<Ingredient>" && imports(declaration, INGREDIENT) ->
                            if (listReads) lists += key else return "ingredient list field $key has no element-wise Ingredient adapter"
                        itemIngredients(type) && imports(declaration, INGREDIENT) -> return "field $key nests ingredients in $type"
                        // A source class read by Gson reflection (no adapter of its own) carries its item-ingredient fields along.
                        types[type.substringBefore('<')]?.takeIf { nested -> !adapted(registrations, nested.nameAsString) }?.let { nested ->
                            nested.fields.any { field -> field.variables.any { itemIngredients(it.type.asString()) && imports(field, INGREDIENT) } } } == true ->
                            return "field $key nests ingredients in $type"
                    }
                }
            }
            current = current.extendedTypes.singleOrNull()?.let { types[it.nameAsString] }
        }
        return Contract(singles, lists, legacyIngredients, stacks, stackLists)
    }

    /** A type name that holds item ingredients: Ingredient itself or a generic/array over it. */
    private fun itemIngredients(type: String): Boolean = Regex("(^|[<, ])Ingredient([>\\[, ]|$)").containsMatchIn(type)

    /** Whether the Gson builder registers its own adapter for the source class [simple]. */
    private fun adapted(registrations: List<MethodCallExpr>, simple: String): Boolean =
        registrations.any { (it.getArgument(0) as? ClassExpr)?.type?.asString() == simple }

    private companion object {
        const val MAP_CODEC = "com.mojang.serialization.MapCodec"
        const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
    }
}
