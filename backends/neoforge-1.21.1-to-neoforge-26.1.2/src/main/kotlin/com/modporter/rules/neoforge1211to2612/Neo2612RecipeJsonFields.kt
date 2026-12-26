package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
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
    data class Contract(val single: List<String>, val list: List<String>, val legacyIngredientFields: Set<String> = emptySet(),
                        val stacks: List<String> = emptyList(), val stackLists: List<String> = emptyList(),
                        val map: List<String> = emptyList(), val mixedLists: Map<String, Set<String>> = emptyMap())

    /** Recipe type id -> ingredient keys. */
    val contracts = linkedMapOf<String, Contract>()
    /** Project recipe type ids whose serializer shape binds no ingredient keys, with the reason. */
    val unbound = linkedMapOf<String, String>()
    val blockTagIngredients: Set<String> by lazy { bindBlockTagIngredients() }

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
        bindEnumSerializers(registers)
    }

    /** An enum whose constructors register their supplier under the lowercased entry name. */
    private fun bindEnumSerializers(registers: Map<String, String>) {
        for (unit in units) for (owner in unit.findAll(EnumDeclaration::class.java)) {
            val namespaces = owner.constructors.flatMap { constructor ->
                val supplier = constructor.parameters.firstOrNull() ?: return@flatMap emptyList()
                if (!supplier.type.asString().contains("Supplier<RecipeSerializer<")) return@flatMap emptyList()
                constructor.body.findAll(MethodCallExpr::class.java).mapNotNull { register ->
                    val namespace = registers[register.scope.orElse(null)?.toString()] ?: return@mapNotNull null
                    if (register.nameAsString != "register" || register.arguments.size != 2 ||
                        (register.getArgument(1) as? NameExpr)?.nameAsString != supplier.nameAsString) return@mapNotNull null
                    val name = register.getArgument(0) as? NameExpr ?: return@mapNotNull null
                    val initializer = constructor.body.findAll(VariableDeclarator::class.java)
                        .singleOrNull { it.nameAsString == name.nameAsString }?.initializer?.orElse(null) as? MethodCallExpr
                        ?: return@mapNotNull null
                    val lang = "net.createmod.catnip.api.lang.Lang"
                    if (initializer.nameAsString == "asId" && initializer.arguments.singleOrNull()?.toString() == "name()" &&
                        initializer.scope.orElse(null)?.let { it.toString() == lang || isType(it, lang) } == true) namespace else null
                }
            }.distinct()
            val namespace = namespaces.singleOrNull() ?: continue
            val factoryConstructors = owner.constructors.mapNotNull { constructor ->
                val param = constructor.parameters.singleOrNull() ?: return@mapNotNull null
                val delegation = constructor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt ?: return@mapNotNull null
                val serializer = delegation.arguments.singleOrNull()?.takeIf { delegation.isThis }?.let(::suppliedSerializer)
                    ?: return@mapNotNull null
                if ((serializer.arguments.singleOrNull() as? NameExpr)?.nameAsString != param.nameAsString) return@mapNotNull null
                resolveType(unit, owner, serializer.type.nameWithScope)?.let(::mixedIngredientContract)
            }.distinct()
            val mixed = factoryConstructors.singleOrNull()
            for (entry in owner.entries) {
                if (!entry.nameAsString.matches(Regex("[A-Z][A-Z0-9_]*"))) continue
                val argument = entry.arguments.firstOrNull() ?: continue
                val contract = when (argument) {
                    is LambdaExpr -> suppliedSerializer(argument)?.let { creation ->
                        resolveType(unit, owner, creation.type.nameWithScope)?.let(::codecContract) as? Contract
                    }
                    is MethodReferenceExpr -> mixed?.takeIf { argument.identifier == "new" &&
                        resolveType(unit, owner, argument.scope.toString()) != null }
                    else -> null
                } ?: continue
                val id = "$namespace:${entry.nameAsString.lowercase(Locale.ROOT)}"
                require(contracts.putIfAbsent(id, contract)?.let { it == contract } != false) {
                    "Conflicting JSON serializer contracts for $id"
                }
            }
        }
    }

    private fun suppliedSerializer(argument: Expression): ObjectCreationExpr? {
        val lambda = argument as? LambdaExpr ?: return null
        if (lambda.parameters.isNotEmpty()) return null
        val body = (lambda.body as? ExpressionStmt)?.expression ?: return null
        return body as? ObjectCreationExpr ?: (body as? MethodCallExpr)?.takeIf {
            it.arguments.isEmpty() && it.nameAsString.matches(Regex("modporterNativeSerializer\\d*"))
        }?.scope?.orElse(null) as? ObjectCreationExpr
    }

    /** Prove that the generated ingredient bridge still forwards the source block tag as its only data field. */
    private fun bindBlockTagIngredients(): Set<String> = buildSet {
        val mod = Neo2612ModMetadata.modIdOrNull(project) ?: return@buildSet
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "register" || call.arguments.size != 3 ||
                call.getArgument(0).toString() != "net.neoforged.neoforge.registries.NeoForgeRegistries.Keys.INGREDIENT_TYPES") continue
            val name = call.getArgument(1) as? MethodCallExpr ?: continue
            val path = (name.arguments.singleOrNull() as? StringLiteralExpr)?.asString() ?: continue
            val factory = name.scope.orElse(null)?.let { resolveType(unit, call, it.toString()) } ?: continue
            val resource = factory.getMethodsByName(name.nameAsString).singleOrNull { it.isStatic && it.parameters.size == 1 } ?: continue
            val returned = (resource.body.orElse(null)?.statements?.singleOrNull()
                as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: continue
            if (returned.nameAsString != "fromNamespaceAndPath" || returned.arguments.size != 2 ||
                returned.scope.orElse(null)?.let { isType(it, "net.minecraft.resources.Identifier") } != true ||
                constant(returned.getArgument(0)) != mod || returned.getArgument(1).toString() != resource.getParameter(0).nameAsString) continue
            val supplier = call.getArgument(2) as? LambdaExpr ?: continue
            val field = (supplier.body as? ExpressionStmt)?.expression as? FieldAccessExpr ?: continue
            if (supplier.parameters.isNotEmpty() || field.nameAsString != "modporterIngredientType") continue
            val ingredient = resolveType(unit, call, field.scope.toString()) ?: continue
            if (ingredient.fields.none { it.variables.any { variable -> variable.nameAsString == field.nameAsString } }) continue
            val serializer = ingredient.members.filterIsInstance<ClassOrInterfaceDeclaration>().singleOrNull { it.nameAsString == "Serializer" } ?: continue
            val parser = serializer.getMethodsByName("parse").singleOrNull {
                it.parameters.size == 1 && it.getParameter(0).type.asString() == "JsonObject"
            } ?: continue
            val lookups = parser.findAll(MethodCallExpr::class.java).filter { it.nameAsString.startsWith("getAs") }
            val lookup = lookups.singleOrNull() ?: continue
            if (lookup.nameAsString == "getAsString" && lookup.arguments.size == 2 &&
                lookup.getArgument(0).toString() == parser.getParameter(0).nameAsString &&
                (lookup.getArgument(1) as? StringLiteralExpr)?.asString() == "tag" &&
                parser.findAll(MethodCallExpr::class.java).any { it.nameAsString == "create" &&
                    it.scope.orElse(null)?.toString() == "TagKey" && it.arguments.firstOrNull()?.toString() == "Registries.BLOCK" }) {
                add("$mod:$path")
            }
        }
    }

    /** A mixed JSON array whose alternate arm proves exactly which object keys belong to a fluid. */
    private fun mixedIngredientContract(serializer: ClassOrInterfaceDeclaration): Contract? {
        val bridge = emptyBridge ?: return null
        val unit = serializer.findCompilationUnit().orElseThrow()
        for (loop in serializer.findAll(ForEachStmt::class.java)) {
            val iterable = loop.iterable as? MethodCallExpr ?: continue
            val field = (iterable.arguments.getOrNull(1) as? StringLiteralExpr)?.asString() ?: continue
            if (iterable.nameAsString != "getAsJsonArray" || iterable.arguments.size != 2 ||
                iterable.scope.orElse(null)?.let { isType(it, "net.minecraft.util.GsonHelper") } != true) continue
            val item = loop.variable.variables.singleOrNull()?.nameAsString ?: continue
            val body = if (loop.body.isBlockStmt) loop.body.asBlockStmt().statements.singleOrNull() else loop.body
            val branch = body as? IfStmt ?: continue
            val fluid = branch.condition as? MethodCallExpr ?: continue
            if (fluid.arguments.singleOrNull()?.toString() != item) continue
            val fluidType = fluid.scope.orElse(null)?.let { resolveType(unit, serializer, it.toString()) } ?: continue
            val discriminator = fluidType.getMethodsByName(fluid.nameAsString).singleOrNull { it.isStatic && it.parameters.size == 1 } ?: continue
            val keys = discriminator.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "has" }.mapNotNull {
                (it.arguments.singleOrNull() as? StringLiteralExpr)?.asString()
            }.toSet()
            if (keys != setOf("fluid", "fluidTag")) continue
            if (branch.elseStmt.orElse(null)?.findAll(MethodCallExpr::class.java)?.singleOrNull {
                it.nameAsString == "parse" && it.arguments.size == 2 && jsonOps(it.getArgument(0)) &&
                    it.getArgument(1).toString() == item && it.scope.orElse(null)?.toString() == "$bridge.CODEC_NONEMPTY"
            } == null) continue
            return Contract(emptyList(), emptyList(), mixedLists = mapOf(field to keys))
        }
        return null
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
        if (groups.isEmpty()) return legacyJsonReaderContract(serializer, chain)
            ?: "serializer has neither a recipe class literal nor a RecordCodecBuilder.mapCodec group"
        val singles = mutableListOf<String>()
        val lists = mutableListOf<String>()
        val stacks = mutableListOf<String>()
        val stackLists = mutableListOf<String>()
        val maps = mutableListOf<String>()
        val legacyIngredientFields = linkedSetOf<String>()
        val singleIngredientBases = setOf(
            "Ingredient.CODEC", "Ingredient.CODEC_NONEMPTY", "Ingredient.MAP_CODEC_NONEMPTY",
            "$INGREDIENT.CODEC", "$INGREDIENT.CODEC_NONEMPTY", "$INGREDIENT.MAP_CODEC_NONEMPTY"
        )
        val emptyIngredientBases = emptyBridge?.let { setOf("$it.CODEC", "$it.CODEC_NONEMPTY", "$it.MAP_CODEC_NONEMPTY") }.orEmpty()
        val listIngredientBases = setOf(
            "Ingredient.LIST_CODEC", "Ingredient.LIST_CODEC_NONEMPTY",
            "$INGREDIENT.LIST_CODEC", "$INGREDIENT.LIST_CODEC_NONEMPTY"
        )
        val emptyIngredientListBases = emptyBridge?.let { setOf("$it.LIST_CODEC", "$it.LIST_CODEC_NONEMPTY") }.orEmpty()
        val bareIngredientWord = Regex("""\b(?:Ingredient|LegacyEmptyIngredient)\b""")
        val codecCombinators = setOf("xmap", "flatXmap", "comapFlatMap", "flatComapMap", "validate", "orElse", "orElseGet")
        val mapCodecCombinators = codecCombinators + "forGetter"
        fun unwrapCombinators(expression: Expression, combinators: Set<String>): Expression {
            var current = expression
            while (true) {
                val call = current as? MethodCallExpr ?: return current
                if (call.nameAsString !in combinators || call.scope.isEmpty) return current
                current = call.scope.orElseThrow()
            }
        }
        fun unwrapSingleBase(expression: Expression): String {
            var current = unwrapCombinators(expression, codecCombinators)
            while (true) {
                val call = current as? MethodCallExpr ?: break
                if (call.nameAsString != "codec" || call.arguments.isNotEmpty() || call.scope.isEmpty) break
                current = unwrapCombinators(call.scope.orElseThrow(), codecCombinators)
            }
            return current.toString().trim()
        }
        fun listElementExpr(expression: Expression): Expression? {
            val initial = unwrapCombinators(expression, codecCombinators)
            val unwrapped = (initial as? MethodCallExpr)?.takeIf {
                it.nameAsString == "nonEmptyList" && it.arguments.size == 1 &&
                    it.scope.map { scope -> scope.toString().substringAfterLast('.') == "ExtraCodecs" }.orElse(false)
            }?.let { unwrapCombinators(it.getArgument(0), codecCombinators) } ?: initial
            val call = unwrapped as? MethodCallExpr ?: return null
            return when {
                call.nameAsString == "listOf" && call.arguments.isEmpty() && call.scope.isPresent ->
                    call.scope.orElseThrow()
                call.nameAsString == "codecOf" && call.arguments.size == 1 &&
                    call.scope.map { it.toString() in setOf("NonNullList", "net.minecraft.core.NonNullList") }.orElse(false) ->
                    call.getArgument(0)
                call.nameAsString == "list" && call.arguments.size == 1 &&
                    call.scope.map { it.toString() in setOf("Codec", "com.mojang.serialization.Codec") }.orElse(false) ->
                    call.getArgument(0)
                else -> null
            }
        }
        for (group in groups) for (entry in group.arguments) {
            val codecExpr = unwrapCombinators(entry, mapCodecCombinators)
            if (codecExpr is FieldAccessExpr && codecExpr.nameAsString == "MAP_CODEC" &&
                isType(codecExpr.scope, "net.minecraft.world.item.crafting.ShapedRecipe")) {
                maps += "key"
                stacks += "result"
                continue
            }
            if (codecExpr.toString() in setOf("ShapedRecipePattern.MAP_CODEC", "net.minecraft.world.item.crafting.ShapedRecipePattern.MAP_CODEC")) {
                maps += "key"
                continue
            }
            if (codecExpr is MethodCallExpr && codecExpr.nameAsString in setOf("fieldOf", "optionalFieldOf", "lenientOptionalFieldOf") && codecExpr.arguments.isNotEmpty()) {
                val key = (codecExpr.getArgument(0) as? StringLiteralExpr)?.asString()
                    ?: return "non-literal codec field in $codecExpr"
                val scopeExpr = codecExpr.scope.orElse(null)
                val unwrappedScope = scopeExpr?.let { unwrapCombinators(it, codecCombinators) }
                val base = unwrappedScope?.let(::unwrapSingleBase).orEmpty()
                val rawBase = scopeExpr?.toString().orEmpty()
                val unbounded = (unwrappedScope as? MethodCallExpr)?.takeIf {
                    it.nameAsString == "unboundedMap" && it.arguments.size == 2 &&
                        it.scope.map { s -> s.toString() in setOf("Codec", "com.mojang.serialization.Codec") }.orElse(false) &&
                        it.getArgument(0).toString().trim() in setOf("Codec.STRING", "com.mojang.serialization.Codec.STRING")
                }
                val mapValue = unbounded?.getArgument(1)?.let(::unwrapSingleBase)
                val listElemBase = unwrappedScope?.let(::listElementExpr)?.let(::unwrapSingleBase)
                when {
                    base in singleIngredientBases -> singles += key
                    base in emptyIngredientBases -> {
                        singles += key
                        legacyIngredientFields += key
                    }
                    base in listIngredientBases -> lists += key
                    base in emptyIngredientListBases -> {
                        lists += key
                        legacyIngredientFields += key
                    }
                    mapValue != null && mapValue in singleIngredientBases -> maps += key
                    mapValue != null && mapValue in emptyIngredientBases -> {
                        maps += key
                        legacyIngredientFields += key
                    }
                    listElemBase != null && listElemBase in emptyIngredientBases -> {
                        lists += key
                        legacyIngredientFields += key
                    }
                    listElemBase != null && listElemBase in singleIngredientBases -> lists += key
                    bareIngredientWord.containsMatchIn(codecExpr.toString()) -> return "unrecognized Ingredient codec in $codecExpr"
                    codecExpr.toString().contains("ItemStack") || (stackBridge != null && (codecExpr.toString().contains("$stackBridge.CODEC") || codecExpr.toString().contains("$stackBridge.STRICT_CODEC"))) ->
                        if (listElemBase != null || rawBase.contains("listOf") || rawBase.contains("codecOf")) stackLists += key else stacks += key
                }
            } else if (bareIngredientWord.containsMatchIn(codecExpr.toString())) {
                return "unrecognized Ingredient codec entry $codecExpr"
            }
        }
        return Contract(singles, lists, legacyIngredientFields, stacks, stackLists, maps)
    }

    /**
     * Codec contract for hop-1 generated `LegacyRecipeCodecs.codec(this::fromJson, ...)` serializers whose reader
     * binds literal `GsonHelper` JSON keys directly or through a 1-arg `JsonArray` helper.
     */
    private fun legacyJsonReaderContract(
        serializer: ClassOrInterfaceDeclaration,
        chain: List<ClassOrInterfaceDeclaration>
    ): Any? {
        val mod = Neo2612ModMetadata.modIdOrNull(project) ?: return null
        val ops = opsBridge ?: return null
        val codecMethod = chain.firstNotNullOfOrNull { decl ->
            decl.getMethodsByName("codec").singleOrNull { it.parameters.isEmpty() }
        } ?: return null
        val codecUnit = codecMethod.findCompilationUnit().orElse(null) ?: return null
        val returnStmt = codecMethod.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        val call = returnStmt.expression.orElse(null) as? MethodCallExpr ?: return null
        if (call.nameAsString != "codec" || call.arguments.size != 2) return null
        val callScope = call.scope.orElse(null) ?: return null
        val codecsClass = resolveType(codecUnit, call, callScope.toString()) ?: return null
        val codecsUnit = codecsClass.findCompilationUnit().orElse(null) ?: return null
        if (codecsClass.nameAsString != "LegacyRecipeCodecs" ||
            codecsUnit.packageDeclaration.map { it.nameAsString }.orElse("") != "com.modporter.generated.$mod.compat"
        ) return null
        val codecsSource = codecsClass.toString()
        if ("$ops.push(ops)" !in codecsSource || "reader.read(" !in codecsSource) return null

        val methodRef = call.getArgument(0) as? MethodReferenceExpr ?: return null
        val refScope = methodRef.scope
        val chainNames = chain.map { it.nameAsString }.toSet()
        if (refScope !is ThisExpr && refScope.toString() !in chainNames) return null
        val reader = chain.firstNotNullOfOrNull { decl ->
            decl.getMethodsByName(methodRef.identifier).singleOrNull {
                it.parameters.size == 2 && it.getParameter(1).type.asString().substringAfterLast('.') == "JsonObject"
            }
        } ?: return null
        val jsonParam = reader.getParameter(1).nameAsString

        fun isLegacyIngredientCodec(scope: Expression): Boolean {
            val bridge = emptyBridge ?: return false
            val text = scope.toString().trim()
            return text in setOf("$bridge.CODEC", "$bridge.CODEC_NONEMPTY") ||
                (text in setOf("LegacyEmptyIngredient.CODEC", "LegacyEmptyIngredient.CODEC_NONEMPTY") && imports(scope, bridge))
        }

        fun isNativeIngredientCodec(scope: Expression): Boolean {
            val text = scope.toString().trim()
            return text in setOf(
                "Ingredient.CODEC", "Ingredient.CODEC_NONEMPTY",
                "$INGREDIENT.CODEC", "$INGREDIENT.CODEC_NONEMPTY"
            )
        }

        fun gsonArrayKey(expr: Expression): String? {
            val m = expr as? MethodCallExpr ?: return null
            if (m.nameAsString != "getAsJsonArray" || m.arguments.size != 2) return null
            val sc = m.scope.orElse(null) ?: return null
            if (!isType(sc, "net.minecraft.util.GsonHelper")) return null
            if ((m.getArgument(0) as? NameExpr)?.nameAsString != jsonParam) return null
            return (m.getArgument(1) as? StringLiteralExpr)?.asString()
        }

        fun gsonElementKey(expr: Expression): String? {
            val m = expr as? MethodCallExpr ?: return null
            return when {
                m.nameAsString in setOf("getAsJsonObject", "getNonNull") && m.arguments.size == 2 &&
                    m.scope.orElse(null)?.let { isType(it, "net.minecraft.util.GsonHelper") } == true &&
                    (m.getArgument(0) as? NameExpr)?.nameAsString == jsonParam ->
                    (m.getArgument(1) as? StringLiteralExpr)?.asString()
                m.nameAsString == "get" && m.arguments.size == 1 &&
                    (m.scope.orElse(null) as? NameExpr)?.nameAsString == jsonParam ->
                    (m.getArgument(0) as? StringLiteralExpr)?.asString()
                else -> null
            }
        }

        val assignedNames = reader.findAll(AssignExpr::class.java)
            .mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet()
        val arrayVars = linkedMapOf<String, String>()
        val elementVars = linkedMapOf<String, String>()
        for (decl in reader.findAll(VariableDeclarator::class.java)) {
            if (decl.nameAsString in assignedNames) continue
            val init = decl.initializer.orElse(null) ?: continue
            gsonArrayKey(init)?.let { arrayVars[decl.nameAsString] = it }
            gsonElementKey(init)?.let { elementVars[decl.nameAsString] = it }
        }

        fun loopArrayKey(expr: NameExpr, keyForIterable: (Expression) -> String?): String? {
            var node = expr.parentNode.orElse(null)
            while (node != null && node !== reader) {
                if (node is ForEachStmt) {
                    val loopVar = node.variable.variables.singleOrNull()?.nameAsString
                    if (loopVar == expr.nameAsString) {
                        return keyForIterable(node.iterable)
                    }
                }
                node = node.parentNode.orElse(null)
            }
            return null
        }

        val singles = linkedSetOf<String>()
        val lists = linkedSetOf<String>()
        val legacyFields = linkedSetOf<String>()
        val boundCalls = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

        // Direct parse/decode calls inside reader.
        for (c in reader.findAll(MethodCallExpr::class.java)) {
            if (c.nameAsString !in setOf("parse", "decode") || c.arguments.size != 2) continue
            val scope = c.scope.orElse(null) ?: continue
            val legacy = isLegacyIngredientCodec(scope)
            val native = isNativeIngredientCodec(scope)
            if (!legacy && !native) continue
            if (!jsonOps(c.getArgument(0))) {
                return "LegacyRecipeCodecs reader decodes ingredient without JsonOps/LegacyRecipeOps: $c"
            }
            val arg1 = c.getArgument(1)
            val arrayKey = when (arg1) {
                is MethodCallExpr -> if (arg1.nameAsString == "get" && arg1.arguments.size == 1) {
                    (arg1.scope.orElse(null) as? NameExpr)?.let { arrayVars[it.nameAsString] }
                } else null
                is NameExpr -> loopArrayKey(arg1) { iter ->
                    (iter as? NameExpr)?.let { arrayVars[it.nameAsString] } ?: gsonArrayKey(iter)
                }
                else -> null
            }
            if (arrayKey != null) {
                lists += arrayKey
                if (legacy) legacyFields += arrayKey
                boundCalls += c
                continue
            }
            val singleKey = gsonElementKey(arg1) ?: (arg1 as? NameExpr)?.let { elementVars[it.nameAsString] }
            if (singleKey != null) {
                singles += singleKey
                if (legacy) legacyFields += singleKey
                boundCalls += c
                continue
            }
            return "cannot bind JSON key for ingredient decode in LegacyRecipeCodecs reader: $c"
        }

        // Build helper search hierarchy: serializer chain + enclosing recipe class and its source superclasses.
        fun hierarchyOf(start: ClassOrInterfaceDeclaration?): List<ClassOrInterfaceDeclaration> {
            val list = mutableListOf<ClassOrInterfaceDeclaration>()
            val seen = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
            var cur = start
            while (cur != null && seen.add(cur)) {
                list += cur
                val u = cur.findCompilationUnit().orElse(null)
                val next = cur.extendedTypes.firstOrNull()?.nameWithScope
                cur = if (u != null && next != null) resolveType(u, cur, next) else null
            }
            return list
        }
        val helperHierarchy = mutableListOf<ClassOrInterfaceDeclaration>()
        val seenDecls = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        (chain.flatMap(::hierarchyOf) + hierarchyOf(serializer.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)).forEach {
            if (seenDecls.add(it)) helperHierarchy += it
        }

        val readerUnit = reader.findCompilationUnit().orElse(null) ?: return null
        for (helperCall in reader.findAll(MethodCallExpr::class.java)) {
            if (helperCall.arguments.size != 1) continue
            val key = gsonArrayKey(helperCall.getArgument(0))
                ?: (helperCall.getArgument(0) as? NameExpr)?.let { arrayVars[it.nameAsString] }
                ?: continue
            val searchTargets = helperCall.scope.orElse(null)?.takeIf { it !is ThisExpr }?.let { sc ->
                hierarchyOf(resolveType(readerUnit, helperCall, sc.toString()))
            } ?: helperHierarchy
            val helper = searchTargets.firstNotNullOfOrNull { decl ->
                decl.getMethodsByName(helperCall.nameAsString).singleOrNull {
                    it.parameters.size == 1 && it.getParameter(0).type.asString().substringAfterLast('.') == "JsonArray"
                }
            } ?: continue
            val helperDecodes = helper.findAll(MethodCallExpr::class.java).filter { c ->
                if (c.nameAsString !in setOf("parse", "decode") || c.arguments.size != 2) return@filter false
                val sc = c.scope.orElse(null) ?: return@filter false
                isLegacyIngredientCodec(sc) || isNativeIngredientCodec(sc)
            }
            if (helperDecodes.isEmpty()) continue
            val arrParam = helper.getParameter(0).nameAsString
            var sawLegacy = false
            var sawNative = false
            for (c in helperDecodes) {
                if (!jsonOps(c.getArgument(0))) {
                    return "cannot bind JsonArray helper ${helper.nameAsString} ingredient decode: $c"
                }
                val arg1 = c.getArgument(1)
                val readsParam = (arg1 is MethodCallExpr && arg1.nameAsString == "get" && arg1.arguments.size == 1 &&
                    (arg1.scope.orElse(null) as? NameExpr)?.nameAsString == arrParam) ||
                    (arg1 is NameExpr && run {
                        var node = arg1.parentNode.orElse(null)
                        var ok = false
                        while (node != null && node !== helper) {
                            val currentNode = node
                            if (currentNode is ForEachStmt &&
                                currentNode.variable.variables.singleOrNull()?.nameAsString == arg1.nameAsString &&
                                (currentNode.iterable as? NameExpr)?.nameAsString == arrParam
                            ) { ok = true; break }
                            node = currentNode.parentNode.orElse(null)
                        }
                        ok
                    })
                if (!readsParam) return "cannot bind JsonArray helper ${helper.nameAsString} ingredient decode: $c"
                if (isLegacyIngredientCodec(c.scope.orElseThrow())) sawLegacy = true else sawNative = true
            }
            if (sawLegacy && sawNative) {
                return "cannot bind JsonArray helper ${helper.nameAsString}: mixes legacy and native ingredient codecs"
            }
            lists += key
            if (sawLegacy) legacyFields += key
        }

        // Fail closed on any remaining unbound Ingredient/LegacyEmptyIngredient parse/decode/fromJson call in reader.
        for (c in reader.findAll(MethodCallExpr::class.java)) {
            if (c in boundCalls) continue
            if (c.nameAsString !in setOf("parse", "decode", "fromJson")) continue
            val scText = c.scope.map { it.toString() }.orElse("")
            if (Regex("""\b(?:Ingredient|LegacyEmptyIngredient)\b""").containsMatchIn(scText)) {
                return "unbound Ingredient call in LegacyRecipeCodecs reader: $c"
            }
        }
        if (singles.isEmpty() && lists.isEmpty()) return null
        return Contract(singles.toList(), lists.toList(), legacyFields)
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
        return Contract(singles, lists, if (legacyIngredients) (singles + lists).toSet() else emptySet(), stacks, stackLists)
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
