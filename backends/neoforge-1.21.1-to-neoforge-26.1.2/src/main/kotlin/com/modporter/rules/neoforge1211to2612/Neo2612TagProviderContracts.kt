package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CharLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path
import kotlin.io.path.*
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Keep tag values and copy dependencies while dropping only inert obsolete validation parameters. */
class Neo2612TagProviderContracts {
    private var itemTags = false
    private val optionalEntries = mapOf("addOptional" to "optionalElement", "addOptionalTag" to "optionalTag")
    private val legacyGlassTags = linkedSetOf<String>()
    private val commonGlassTags = mapOf("forge:glass" to "c:glass_blocks", "forge:glass_panes" to "c:glass_panes")
    private val populatedItemTags = linkedSetOf<String>()
    private val recipeItemTags = linkedSetOf<String>()
    private data class ShapedTag(val result: String, val pattern: List<String>, val symbol: String, val tag: String)
    private val sourceShapedTags = linkedSetOf<ShapedTag>()
    private val shapedTagsByProject = mutableMapOf<Path, List<ShapedTag>>()
    private val populatedTagsByProject = mutableMapOf<Path, Set<String>>()

    fun reset() {
        itemTags = false
        legacyGlassTags.clear()
        populatedItemTags.clear()
        recipeItemTags.clear()
        sourceShapedTags.clear()
    }

    /**
     * Collect project-defined TagKey<Item> fields referenced inside RecipeProvider subclasses that are not
     * populated by any project TagsProvider#tag(...) builder. In 1.21.1, Ingredient.TagValue allowed unpopulated
     * non-vanilla tags to resolve to 0 items; in 26.1.2 HolderSetCodec refuses missing item tags during recipe load.
     */
    fun prepare(units: List<CompilationUnit>, types: TypeSolver) {
        populatedItemTags.clear()
        recipeItemTags.clear()
        sourceShapedTags.clear()

        val stringConstants = linkedMapOf<Pair<String, String>, String>()
        for (unit in units) {
            for (field in unit.findAll(FieldDeclaration::class.java)) {
                if (!field.isStatic || !field.isFinal) continue
                val owner = runCatching { field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.resolve()?.qualifiedName }.getOrNull()
                    ?: field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)
                    ?: continue
                for (variable in field.variables) {
                    val init = variable.initializer.orElse(null) as? StringLiteralExpr ?: continue
                    stringConstants[owner to variable.nameAsString] = init.asString()
                }
            }
        }

        fun resolveString(expr: Expression, bindings: Map<String, String> = emptyMap()): String? = when (expr) {
            is EnclosedExpr -> resolveString(expr.inner, bindings)
            is StringLiteralExpr -> expr.asString()
            is NameExpr -> bindings[expr.nameAsString] ?: runCatching {
                val resolved = expr.resolve()
                if (resolved.isField) {
                    val field = resolved.asField()
                    stringConstants[field.declaringType().qualifiedName to field.name]
                } else null
            }.getOrNull()
            is FieldAccessExpr -> runCatching {
                val resolved = Neo2612Resolution.field(expr, types)
                if (resolved.isField) {
                    val field = resolved.asField()
                    stringConstants[field.declaringType().qualifiedName to field.name]
                } else null
            }.getOrNull()
            is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.PLUS) {
                val left = resolveString(expr.left, bindings)
                val right = resolveString(expr.right, bindings)
                if (left != null && right != null) left + right else null
            } else null
            else -> null
        }

        fun resolveResourceLocation(expr: Expression, bindings: Map<String, String>): String? = when (expr) {
            is EnclosedExpr -> resolveResourceLocation(expr.inner, bindings)
            is MethodCallExpr -> {
                val owner = runCatching { Neo2612Resolution.method(expr, types).declaringType().qualifiedName }.getOrNull()
                if (owner != "net.minecraft.resources.ResourceLocation") null
                else when (expr.nameAsString) {
                    "parse", "tryParse", "withDefaultNamespace" -> if (expr.arguments.size == 1) {
                        resolveString(expr.getArgument(0), bindings)?.let { raw -> if (':' in raw) raw else "minecraft:$raw" }
                    } else null
                    "fromNamespaceAndPath", "of" -> if (expr.arguments.size == 2) {
                        val ns = resolveString(expr.getArgument(0), bindings)
                        val path = resolveString(expr.getArgument(1), bindings)
                        if (ns != null && path != null) "$ns:$path" else null
                    } else null
                    else -> null
                }
            }
            is ObjectCreationExpr -> {
                val owner = runCatching { expr.type.resolve().describe() }.getOrNull()
                if (owner != "net.minecraft.resources.ResourceLocation") null
                else when (expr.arguments.size) {
                    1 -> resolveString(expr.getArgument(0), bindings)?.let { raw -> if (':' in raw) raw else "minecraft:$raw" }
                    2 -> {
                        val ns = resolveString(expr.getArgument(0), bindings)
                        val path = resolveString(expr.getArgument(1), bindings)
                        if (ns != null && path != null) "$ns:$path" else null
                    }
                    else -> null
                }
            }
            else -> null
        }

        fun directItemTag(expr: Expression, bindings: Map<String, String> = emptyMap()): String? {
            if (expr !is MethodCallExpr) return null
            val resolved = runCatching { Neo2612Resolution.method(expr, types) }.getOrNull() ?: return null
            val owner = resolved.declaringType().qualifiedName
            return when {
                owner == "net.minecraft.tags.ItemTags" && expr.nameAsString == "create" && expr.arguments.size == 1 ->
                    resolveResourceLocation(expr.getArgument(0), bindings)
                owner == "net.minecraft.tags.TagKey" && expr.nameAsString == "create" && expr.arguments.size == 2 -> {
                    val reg = runCatching {
                        val arg = expr.getArgument(0)
                        val v = when (arg) {
                            is FieldAccessExpr -> Neo2612Resolution.field(arg, types)
                            is NameExpr -> arg.resolve()
                            else -> null
                        }
                        if (v != null && v.isField) v.asField().declaringType().qualifiedName to v.asField().name else null
                    }.getOrNull()
                    if (reg == "net.minecraft.core.registries.Registries" to "ITEM") {
                        resolveResourceLocation(expr.getArgument(1), bindings)
                    } else null
                }
                else -> null
            }
        }

        val tagHelpers = linkedMapOf<String, MethodDeclaration>()
        for (unit in units) {
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (method.parameters.size != 1) continue
                val paramDesc = runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull()
                if (paramDesc != "java.lang.String") continue
                val ret = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: continue
                val retExpr = ret.expression.orElse(null) ?: continue
                if (directItemTag(retExpr, mapOf(method.getParameter(0).nameAsString to "__probe__")) == null) continue
                val sig = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: continue
                tagHelpers[sig] = method
            }
        }

        fun resolveProjectItemTagCreation(expr: Expression): String? {
            directItemTag(expr)?.let { return it }
            if (expr is MethodCallExpr && expr.arguments.size == 1) {
                val sig = runCatching { Neo2612Resolution.method(expr, types).qualifiedSignature }.getOrNull()
                val helper = sig?.let(tagHelpers::get)
                val argValue = resolveString(expr.getArgument(0))
                if (helper != null && argValue != null) {
                    val retExpr = (helper.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    if (retExpr != null) {
                        return directItemTag(retExpr, mapOf(helper.getParameter(0).nameAsString to argValue))
                    }
                }
            }
            return null
        }

        val projectTagFields = linkedMapOf<Pair<String, String>, String>()
        for (unit in units) {
            for (field in unit.findAll(FieldDeclaration::class.java)) {
                if (!field.isStatic || !field.isFinal) continue
                val owner = runCatching { field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.resolve()?.qualifiedName }.getOrNull()
                    ?: field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)
                    ?: continue
                for (variable in field.variables) {
                    val init = variable.initializer.orElse(null) ?: continue
                    val id = resolveProjectItemTagCreation(init) ?: continue
                    projectTagFields[owner to variable.nameAsString] = id
                }
            }
        }

        fun resolveReferencedItemTag(expr: Expression): String? {
            resolveProjectItemTagCreation(expr)?.let { return it }
            val resolved = when (expr) {
                is FieldAccessExpr -> runCatching { Neo2612Resolution.field(expr, types) }.getOrNull()
                is NameExpr -> runCatching { expr.resolve() }.getOrNull()
                else -> null
            }
            if (resolved != null && resolved.isField) {
                val field = resolved.asField()
                return projectTagFields[field.declaringType().qualifiedName to field.name]
            }
            return null
        }

        fun hasAncestor(declaration: ClassOrInterfaceDeclaration, qualifiedName: String): Boolean = runCatching {
            val resolved = declaration.resolve()
            resolved.qualifiedName == qualifiedName || resolved.allAncestors.any { it.qualifiedName == qualifiedName }
        }.getOrDefault(false)

        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (hasAncestor(type, "net.minecraft.data.tags.TagsProvider")) {
                    for (call in type.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString != "tag" || call.arguments.isEmpty()) continue
                        call.arguments.forEach { arg -> resolveReferencedItemTag(arg)?.let { populatedItemTags += it } }
                    }
                }
                if (hasAncestor(type, "net.minecraft.data.recipes.RecipeProvider")) {
                    type.findAll(MethodCallExpr::class.java).forEach { call ->
                        resolveProjectItemTagCreation(call)?.let { recipeItemTags += it }
                        if (call.nameAsString != "define" || call.arguments.size != 2) return@forEach
                        val key = (call.getArgument(0) as? CharLiteralExpr)?.asChar()?.toString() ?: return@forEach
                        val tag = resolveReferencedItemTag(call.getArgument(1))?.takeIf { it.startsWith("forge:") } ?: return@forEach
                        val chain = generateSequence(call.scope.orElse(null) as? MethodCallExpr) {
                            it.scope.orElse(null) as? MethodCallExpr
                        }.toList()
                        val factory = chain.lastOrNull()?.takeIf { it.nameAsString == "shaped" && it.arguments.size >= 2 } ?: return@forEach
                        if (runCatching { Neo2612Resolution.method(factory, types).declaringType().qualifiedName }.getOrNull()
                            != "net.minecraft.data.recipes.ShapedRecipeBuilder") return@forEach
                        val getter = factory.getArgument(1) as? MethodCallExpr ?: return@forEach
                        if (getter.nameAsString != "get" || getter.arguments.isNotEmpty()) return@forEach
                        val field = getter.scope.orElse(null) as? FieldAccessExpr ?: return@forEach
                        val declaration = runCatching { Neo2612Resolution.field(field, types).toAst().orElse(null) }.getOrNull()
                            ?: return@forEach
                        val variable = declaration.findAll(VariableDeclarator::class.java)
                            .singleOrNull { it.nameAsString == field.nameAsString } ?: return@forEach
                        val register = variable.initializer.orElse(null) as? MethodCallExpr ?: return@forEach
                        if (register.nameAsString !in setOf("register", "registerItem", "registerSimpleItem") ||
                            runCatching { Neo2612Resolution.method(register, types).declaringType().qualifiedName }
                                .getOrNull()?.startsWith("net.neoforged.neoforge.registries.DeferredRegister") != true) return@forEach
                        val id = (register.arguments.firstOrNull() as? StringLiteralExpr)?.asString() ?: return@forEach
                        val patternCalls = chain.asReversed().filter { it.nameAsString == "pattern" }
                        val pattern = patternCalls.mapNotNull { (it.arguments.singleOrNull() as? StringLiteralExpr)?.asString() }
                        if (pattern.isNotEmpty() && pattern.size == patternCalls.size) sourceShapedTags += ShapedTag(id, pattern, key, tag)
                    }
                    type.findAll(FieldAccessExpr::class.java).forEach { access ->
                        resolveReferencedItemTag(access)?.let { recipeItemTags += it }
                    }
                    type.findAll(NameExpr::class.java).forEach { name ->
                        val parent = name.parentNode.orElse(null)
                        if (parent is FieldAccessExpr && parent.name === name.name) return@forEach
                        resolveReferencedItemTag(name)?.let { recipeItemTags += it }
                    }
                }
            }
        }
    }

    /** Keep a registered generator's tag at its exact checked-in recipe symbol when the first hop renamed only the JSON. */
    fun reconcileShapedRecipe(project: Path, roots: List<Path>, file: Path, recipe: JsonObject): JsonObject {
        val witnesses = shapedTagsByProject[project.toAbsolutePath().normalize()].orEmpty()
        if (witnesses.isEmpty() || recipe["type"] !in setOf(JsonPrimitive("minecraft:crafting_shaped"), JsonPrimitive("crafting_shaped"))) return recipe
        val result = ((recipe["result"] as? JsonObject)?.get("id") as? JsonPrimitive)?.content ?: return recipe
        val mod = Neo2612ModMetadata.modIdOrNull(project) ?: return recipe
        val path = file.nameWithoutExtension
        if (result != "$mod:$path") return recipe
        val rows = recipe["pattern"] as? JsonArray ?: return recipe
        val pattern = rows.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return recipe }
        val key = recipe["key"] as? JsonObject ?: return recipe
        val replacements = linkedMapOf<String, JsonElement>()
        for ((symbol, candidates) in witnesses.filter { it.result == path && it.pattern == pattern }.groupBy { it.symbol }) {
            val tag = candidates.map { it.tag }.distinct().singleOrNull() ?: continue
            val suffix = tag.substringAfter(':')
            if (key[symbol] != JsonPrimitive("#c:$suffix") || suffix.split('/').any { it in setOf("", ".", "..") }) continue
            if (roots.any { it.resolve("data/c/tags/item/$suffix.json").isRegularFile() }) continue
            if ((roots + listOf(project.resolve(Neo2612RetainedResources.ROOT))).none {
                it.resolve("data/forge/tags/item/$suffix.json").isRegularFile()
            }) continue
            replacements[symbol] = JsonPrimitive("#$tag")
        }
        return if (replacements.isEmpty()) recipe else JsonObject(recipe + ("key" to JsonObject(key + replacements)))
    }

    /** Bind the literal IDs in ItemTags.create(ResourceLocation.parse(...)), leaving the Java tag identity intact. */
    private fun collectLegacyGlassTags(unit: CompilationUnit) {
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "create" && it.arguments.size == 1 }) {
            val location = call.getArgument(0) as? MethodCallExpr ?: continue
            if (location.nameAsString != "parse" || location.arguments.size != 1) continue
            val id = (location.getArgument(0) as? StringLiteralExpr)?.asString()?.takeIf { it in commonGlassTags } ?: continue
            val locationOwner = runCatching { location.resolve().declaringType().qualifiedName }.getOrNull()
            if (locationOwner != "net.minecraft.resources.ResourceLocation") continue
            val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
            if (owner == "net.minecraft.tags.ItemTags") legacyGlassTags += id
        }
    }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        collectLegacyGlassTags(unit)
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ItemTagsProvider" &&
                it.resolve().asReferenceType().qualifiedName == "net.minecraft.data.tags.ItemTagsProvider" }) itemTags = true
        val providers = setOf("net.neoforged.neoforge.common.data.BlockTagsProvider", "net.minecraft.data.tags.FluidTagsProvider",
            "net.minecraft.data.tags.BiomeTagsProvider", "net.minecraft.data.tags.EntityTypeTagsProvider", "net.minecraft.data.tags.TagsProvider",
            "net.minecraft.data.tags.IntrinsicHolderTagsProvider")
        for (call in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (call.isThis) continue
            val base = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.extendedTypes?.singleOrNull()
            if (base == null || base.resolve().asReferenceType().qualifiedName !in providers) continue
            val resolved = call.resolve()
            if (resolved.declaringType().qualifiedName !in providers) continue
            if (resolved.numberOfParams == 0 || resolved.getParam(resolved.numberOfParams - 1).type.describe() != "net.neoforged.neoforge.common.data.ExistingFileHelper") continue
            val helper = call.arguments.last()
            val parameter = if (helper.isNameExpr) call.findAncestor(ConstructorDeclaration::class.java).orElseThrow()
                .parameters.singleOrNull { it.nameAsString == helper.asNameExpr().nameAsString } else null
            require(helper.isNullLiteralExpr || parameter?.type?.resolve()?.describe() == "net.neoforged.neoforge.common.data.ExistingFileHelper") {
                "Obsolete tag validation helper has evaluation effects needing explicit transport: $call"
            }
            require(call.arguments.size == resolved.numberOfParams)
            actions += { call.arguments.removeLast() }
        }
        // 1.21.1 TagsProvider.TagAppender#addOptional(ResourceLocation) and #addOptionalTag(ResourceLocation)
        // wrote TagBuilder#addOptionalElement/#addOptionalTag. The 26.1.2 appender keeps those raw entries
        // only through ITagAppenderExtension#add(TagEntry), whose optional factories write the same entry.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in optionalEntries || call.arguments.size != 1 || !call.scope.isPresent) continue
            val resolved = call.resolve()
            if (resolved.declaringType().qualifiedName != "net.minecraft.data.tags.TagsProvider.TagAppender" ||
                resolved.numberOfParams != 1 || resolved.getParam(0).type.describe() != "net.minecraft.resources.ResourceLocation") continue
            val factory = optionalEntries.getValue(call.nameAsString)
            actions += {
                val entry = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                    "net.minecraft.tags.TagEntry.$factory(${call.getArgument(0)})")
                call.setName("add")
                call.setArgument(0, entry)
            }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            for (base in type.extendedTypes) {
                if (base.resolve().asReferenceType().qualifiedName != "net.minecraft.data.tags.TagsProvider") continue
                actions += {
                    val target = base.clone().setName("KeyTagProvider").setScope(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.data.tags"))
                    base.replace(StaticJavaParser.parseClassOrInterfaceType(target.toString()))
                }
            }
        }
        return actions
    }
    fun populatedTags(project: Path): Set<String> = populatedTagsByProject[project.toAbsolutePath().normalize()].orEmpty()

    fun generated(project: Path): Map<Path, String> {
        val normalized = project.toAbsolutePath().normalize()
        shapedTagsByProject[normalized] = sourceShapedTags.toList()
        populatedTagsByProject[normalized] = populatedItemTags.toSet()
        val files = linkedMapOf<Path, String>()
        // Expanding the native tag graphs gives the exact same membership: Forge 47.2.20 (18 and 17 items,
        // fd09878e0da99957d3e868270685524876b3c67d6cfd1bd7efca0b1883921868), NeoForge 26.1.2.126
        // (6d480a6b83d279b85b8e8069a05528c4f69e9bee6b67e72358efa035ee47cedf). Authored definitions win.
        for (id in legacyGlassTags) {
            val path = "data/forge/tags/item/${id.substringAfter(':')}.json"
            if (listOf("src/main/resources", "src/generated/resources").any { project.resolve(it).resolve(path).exists() }) continue
            files[project.resolve(Neo2612RetainedResources.ROOT).resolve(path)] =
                "{\n  \"replace\": false,\n  \"values\": [\"#${commonGlassTags.getValue(id)}\"]\n}\n"
        }
        val tagPattern = Regex("""[a-z0-9_.-]+:[a-z0-9_./-]+""")
        for (id in (recipeItemTags - populatedItemTags - commonGlassTags.keys)) {
            if (id.startsWith("minecraft:")) continue
            val namespace = id.substringBefore(':')
            val segments = id.substringAfter(':').split('/')
            require(tagPattern.matches(id) && namespace !in setOf(".", "..") && segments.none { it in setOf("", ".", "..") }) {
                "Unsupported fallback recipe item tag id: $id"
            }
            val path = "data/$namespace/tags/item/${id.substringAfter(':')}.json"
            if (listOf("src/main/resources", "src/generated/resources", Neo2612RetainedResources.ROOT)
                    .any { project.resolve(it).resolve(path).exists() }) continue
            val out = project.resolve(Neo2612RetainedResources.ROOT).resolve(path)
            if (out in files) continue
            files[out] = "{\n  \"replace\": false,\n  \"values\": []\n}\n"
        }
        if (!itemTags) return files
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.datagen"
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemTagsProvider.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        files[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemTagsProvider.java")] = text
        return files
    }
}
