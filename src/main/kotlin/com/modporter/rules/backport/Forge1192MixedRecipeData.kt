package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/**
 * One local Forge registration feeds a private special helper alongside
 * shaped helpers. This is a closed source graph, not an authorization to use
 * arbitrary recipe builders without the categorized runtime. In particular,
 * even a callback which replaces the advancement id cannot repair a null
 * native result tab: 43.5 dereferences the tab *before* it calls that callback.
 */
internal object Forge1192MixedRecipeData {
    private const val recipe = "net.minecraft.data.recipes"
    private const val factory = "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer"
    private const val target = "net.minecraft.world.item.crafting.SimpleRecipeSerializer"
    private const val location = "net.minecraft.resources.ResourceLocation"
    private const val mod = "net.minecraftforge.fml.common.Mod"
    private const val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private const val event = "net.minecraftforge.data.event.GatherDataEvent"
    private const val forge = "net.minecraftforge.registries.ForgeRegistries"
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val consumer = "Consumer<FinishedRecipe>"
    private val provider = setOf(pack, "$recipe.RecipeProvider", "$recipe.FinishedRecipe", "$recipe.RecipeCategory",
        "$recipe.SpecialRecipeBuilder", "$recipe.ShapedRecipeBuilder", factory, location, forge,
        "java.util.function.Consumer", "net.minecraft.world.level.ItemLike")
    private val native = provider + setOf(target, mod, subscribe, event, generator,
        "net.minecraft.world.item.Item", "net.minecraft.world.item.CreativeModeTab",
        "net.minecraft.world.item.crafting.RecipeSerializer", "net.minecraft.world.item.crafting.CustomRecipe",
        "net.minecraft.world.item.crafting.CraftingBookCategory", "net.minecraft.world.item.ItemStack",
        "net.minecraft.core.RegistryAccess", "net.minecraft.world.inventory.CraftingContainer",
        "net.minecraftforge.registries.RegisterEvent", "net.minecraftforge.registries.RegistryObject",
        "net.minecraftforge.registries.DeferredRegister", "javax.annotation.Nonnull", "java.util.Objects",
        "java.lang.Override", "java.lang.String", "com.google.gson.JsonObject")
    private val reserved = native.map { it.substringAfterLast('.') }.toSet() + setOf("net", "com", "java")
    private val categories = mapOf("BUILDING_BLOCKS" to "building", "DECORATIONS" to "misc", "REDSTONE" to "redstone",
        "TRANSPORTATION" to "misc", "TOOLS" to "equipment", "COMBAT" to "equipment", "FOOD" to "misc",
        "BREWING" to "misc", "MISC" to "misc")

    private fun imports(unit: CompilationUnit, required: Set<String>): Boolean {
        val names = unit.imports.map { it.nameAsString }
        return unit.imports.none { it.isStatic || it.isAsterisk } &&
            names.map { it.substringAfterLast('.') }.distinct().size == names.size && names.containsAll(required) &&
            names.none { it.substringAfterLast('.') in reserved && it !in native }
    }

    private fun shield(unit: CompilationUnit, names: Set<String>): Boolean =
        unit.findAll(TypeDeclaration::class.java).size == 1 && unit.findAll(TypeParameter::class.java).isEmpty() &&
            unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in names } &&
            unit.findAll(Parameter::class.java).none { it.nameAsString in names }

    fun plan(root: Path, files: Map<Path, String>, file: Path, registration: Path,
             serializer: String, field: String): Map<Path, String>? {
        with(Forge1192ProviderClosurePass) {
            if (requested(System.getenv(BUNDLE), System.getenv(BUNDLE_SHA)) ||
                requested(System.getenv(OLD_JAR), System.getenv(OLD_SHA))) return null
        }
        if (!Forge1192SpecialRecipeData.closedRoot(root) ||
            Forge1192NativeOwnerCensus.conflict(root, native, closedJavaTree = true) != null) return null
        val java = root.resolve("src/main/java")
        val leaf = Forge1192RecipeProviderEdge.parse(java, file, files.getValue(file)) ?: return null
        val name = leaf.type.nameAsString
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val units = files.mapValues { (path, text) ->
            if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return null
            if (path == file) leaf.unit else {
                val result = parser.parse(text)
                if (!result.isSuccessful) return null
                result.result.orElse(null) ?: return null
            }
        }
        val allTypes = units.values.flatMap { unit ->
            unit.types.map { unit.packageDeclaration.orElse(null)?.nameAsString + "." + it.nameAsString }
        }
        if (allTypes.distinct().size != allTypes.size || allTypes.any { it.substringAfterLast('.') in reserved }) return null
        val registry = units.getValue(registration)
        val registrar = registry.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val reg = registrar.nameAsString
        val regFqn = registry.packageDeclaration.orElseThrow().nameAsString + "." + reg
        if (registration != java.resolve(regFqn.replace('.', '/') + ".java") ||
            !imports(registry, setOf(forge, mod, subscribe, "net.minecraftforge.registries.RegisterEvent")) ||
            !imports(leaf.unit, provider + setOf(serializer, regFqn)) ||
            !shield(leaf.unit, reserved + setOf(reg, serializer.substringAfterLast('.'))) ||
            !shield(registry, reserved)) return null
        val decl = Forge1192SpecialRecipeConsumers.soleField(registry, serializer, field) ?: return null
        val registrationCall = decl.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val key = (registrationCall.arguments.firstOrNull() as? StringLiteralExpr)?.value ?: return null
        val listener = decl.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (!listener.isStatic || listener.annotations.singleOrNull()?.toString() != "@SubscribeEvent") return null
        val subscriber = registrar.annotations.singleOrNull() as? NormalAnnotationExpr ?: return null
        val namespace = subscriber.pairs.singleOrNull { it.nameAsString == "modid" }?.value as? FieldAccessExpr ?: return null
        if (subscriber.nameAsString != "Mod.EventBusSubscriber" || subscriber.pairs.size != 2 ||
            subscriber.pairs.singleOrNull { it.nameAsString == "bus" }?.value.toString() != "Mod.EventBusSubscriber.Bus.MOD")
            return null
        val namespaceOwner = namespace.scope as? NameExpr ?: return null
        val owner = registry.imports.singleOrNull { it.name.identifier == namespaceOwner.nameAsString }?.nameAsString ?: return null
        val main = units[java.resolve(owner.replace('.', '/') + ".java")] ?: return null
        val entry = main.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val constant = entry.fields.singleOrNull { it.variables.singleOrNull()?.nameAsString == namespace.nameAsString } ?: return null
        val modId = (constant.variables.single().initializer.orElse(null) as? StringLiteralExpr)?.value ?: return null
        if (!imports(main, setOf(location, mod)) || !imports(leaf.unit, setOf(owner)) ||
            main.packageDeclaration.orElseThrow().nameAsString + "." + entry.nameAsString != owner ||
            !constant.isStatic || !constant.isFinal || constant.variables.single().typeAsString != "String" ||
            !Forge1192SpecialRecipeData.acceptedId("$modId:$key") ||
            entry.annotations.singleOrNull()?.toString() != "@Mod($namespace)" ||
            !shield(leaf.unit, setOf(entry.nameAsString))) return null

        // Both declarations may be public in a mod. Prove every actual source
        // use rather than assuming a tiny project or silently ignoring a peer.
        val owners = units.filterKeys { it != file }.filterValues { u ->
            u.findAll(SimpleName::class.java).any { it.identifier == name } ||
                u.imports.any { it.nameAsString.substringAfterLast('.') == name }
        }
        val launch = owners.entries.singleOrNull() ?: return null
        for ((path, u) in units) {
            if (path != file && u.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString in setOf("RecipeProvider", "SimpleCraftingRecipeSerializer") &&
                        !(it.nameAsString == "SimpleCraftingRecipeSerializer" &&
                            path == java.resolve(serializer.replace('.', '/') + ".java"))
                }) return null
            if (path != launch.key && u.findAll(Parameter::class.java).any { it.typeAsString == "GatherDataEvent" }) return null
            if (u.findAll(MethodCallExpr::class.java).any { it.nameAsString in setOf("buildRecipes", "buildCraftingRecipes") } ||
                u.findAll(MethodReferenceExpr::class.java).any { it.identifier in setOf("buildRecipes", "buildCraftingRecipes") })
                return null
        }
        val launcher = launch.value
        val host = launcher.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val hostFqn = launcher.packageDeclaration.orElseThrow().nameAsString + "." + host.nameAsString
        val eventMethod = host.methods.singleOrNull() ?: return null
        if (!imports(launcher, setOf(pack, generator, event, subscribe, mod)) || !shield(launcher, reserved + name) ||
            launch.key != java.resolve(hostFqn.replace('.', '/') + ".java") ||
            host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() || host.members.size != 1 ||
            host.annotations.singleOrNull()?.toString() != "@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.MOD)" ||
            !eventMethod.isStatic || !eventMethod.type.isVoidType ||
            eventMethod.annotations.singleOrNull()?.toString() != "@SubscribeEvent" ||
            launcher.findAll(SimpleName::class.java).count { it.identifier == name } != 1) return null
        val after = Forge1192VerifiedDatagenLauncherEdge.rewriteMixedServer(files.getValue(launch.key), leaf.fqn, allTypes.toSet())
            ?: return null
        if ("PackOutput" in after || "getPackOutput" in after) return null
        val type = leaf.type
        val ctor = type.constructors.singleOrNull() ?: return null
        val input = ctor.parameters.singleOrNull() ?: return null
        val callback = type.getMethodsByName("buildRecipes").singleOrNull() ?: return null
        val out = callback.parameters.singleOrNull() ?: return null
        if (type.extendedTypes.singleOrNull()?.asString() != "RecipeProvider" ||
            type.members.size != type.methods.size + 1 || input.typeAsString != "PackOutput" || input.isVarArgs ||
            ctor.body.statements.singleOrNull()?.toString() != "super(" + input.nameAsString + ");" ||
            callback.annotations.singleOrNull()?.toString() != "@Override" || !callback.isProtected || callback.isStatic ||
            !callback.type.isVoidType || out.typeAsString != consumer || out.isVarArgs ||
            out.annotations.any { it.toString() != "@Nonnull" || !imports(leaf.unit, setOf("javax.annotation.Nonnull")) }) return null
        val helpers = type.methods.filter { it !== callback }
        if (helpers.any { !it.isPrivate || !it.type.isVoidType || it.annotations.isNotEmpty() ||
                it.thrownExceptions.isNotEmpty() || it.parameters.any { p -> p.isVarArgs || p.annotations.isNotEmpty() } ||
                it.parameters.firstOrNull()?.typeAsString != consumer || it.nameAsString in setOf("buildCraftingRecipes",
                    "modporterSpecial", "modporterShaped", "inventoryTrigger", "getName", "run", "saveAdvancement") }) return null
        val special = helpers.singleOrNull { it.parameters.getOrNull(1)?.typeAsString == "SimpleCraftingRecipeSerializer<?>" }
            ?: return null
        val ref = Forge1192SpecialRecipeConsumers.soleField(leaf.unit, serializer, field) ?: return null
        val edits = mutableListOf<Pair<Node, String>>()
        val called = mutableSetOf<String>()
        val items = linkedSetOf<String>()
        for (statement in callback.body.orElse(null)?.statements ?: return null) {
            val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            val helper = helpers.singleOrNull { it.nameAsString == call.nameAsString } ?: return null
            if (call.scope.isPresent || call.typeArguments.isPresent || call.arguments.size != helper.parameters.size ||
                call.arguments.firstOrNull()?.toString() != out.nameAsString || call.arguments.size < 2) return null
            called.add(helper.nameAsString)
            if (helper === special) {
                if (call.arguments[1] !== ref) return null
            } else {
                val get = call.arguments[1] as? MethodCallExpr ?: return null
                val member = get.scope.orElse(null) as? FieldAccessExpr ?: return null
                if (member.scope.toString() != reg || get.nameAsString != "get" || get.arguments.isNotEmpty() ||
                    get.typeArguments.isPresent || !items.add(member.nameAsString)) return null
            }
        }
        if (items.isEmpty() || called.size != helpers.size || callback.findAll(NameExpr::class.java)
                .count { it.nameAsString == out.nameAsString } != callback.body.orElseThrow().statements.size) return null
        val registered = Forge1192CreativeTabMembership.nativeResults(units.values, registry, items, namespace.toString()) ?: return null
        val dynamicId = specialKey(special, entry, namespace.nameAsString, key, edits) ?: return null
        if (dynamicId in registered.values) return null
        for (helper in helpers) if (helper !== special && !shaped(helper, edits)) return null
        edits += leaf.unit.imports.single { it.nameAsString == factory }.name to target
        edits += leaf.unit.imports.single { it.nameAsString == "$recipe.RecipeCategory" }.name to
            "net.minecraft.world.item.crafting.RecipeSerializer"
        edits += callback.annotations.single() to adapter(leaf.text)
        val edge = Forge1192RecipeProviderEdge.Edge(leaf, callback, out, launch.key, after)
        val result = Forge1192RecipeProviderEdge.emit(java, edge, leaf, edits) ?: return null
        if (listOf("RecipeCategory", "SimpleCraftingRecipeSerializer", "PackOutput").any { it in result.getValue(file) }) return null
        return result
    }

    private fun specialKey(helper: MethodDeclaration, entry: ClassOrInterfaceDeclaration, namespace: String,
                           key: String, edits: MutableList<Pair<Node, String>>): String? {
        val body = helper.body.orElse(null)?.statements ?: return null
        if (body.size != 2 || helper.parameters.size != 2) return null
        val field = helper.parameters[1]
        val decl = (body[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return null
        val id = decl.variables.singleOrNull() ?: return null
        if (id.typeAsString != "ResourceLocation" ||
            id.initializer.orElse(null)?.toString() != "ForgeRegistries.RECIPE_SERIALIZERS.getKey(" + field.nameAsString + ")")
            return null
        val save = (body[1] as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        if (save.nameAsString != "save" || save.arguments.size != 2 || save.typeArguments.isPresent ||
            save.scope.orElse(null)?.toString() != "SpecialRecipeBuilder.special(" + field.nameAsString + ")" ||
            save.arguments[0].toString() != helper.parameters[0].nameAsString) return null
        val string = save.arguments[1] as? MethodCallExpr ?: return null
        val make = string.scope.orElse(null) as? MethodCallExpr ?: return null
        val path = make.arguments.singleOrNull() as? BinaryExpr ?: return null
        val prefix = (path.left as? StringLiteralExpr)?.value ?: return null
        if (string.nameAsString != "toString" || string.arguments.isNotEmpty() || string.typeArguments.isPresent ||
            make.scope.orElse(null)?.toString() != entry.nameAsString || make.typeArguments.isPresent ||
            path.operator != BinaryExpr.Operator.PLUS || path.right.toString() != id.nameAsString + ".getPath()" ||
            !Forge1192SpecialRecipeData.acceptedId("test:" + prefix + key)) return null
        val factory = entry.getMethodsByName(make.nameAsString).singleOrNull() ?: return null
        val input = factory.parameters.singleOrNull() ?: return null
        val result = factory.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        if (!factory.isStatic || factory.typeAsString != "ResourceLocation" || input.typeAsString != "String" ||
            input.isVarArgs || input.nameAsString == namespace ||
            result.expression.orElse(null)?.toString() != "new ResourceLocation($namespace, " + input.nameAsString + ")")
            return null
        edits += field.type.asClassOrInterfaceType().name to "SimpleRecipeSerializer"
        edits += save.arguments[0] to "modporterSpecial(" + helper.parameters[0].nameAsString + ")"
        return prefix + key
    }

    private fun shaped(helper: MethodDeclaration, edits: MutableList<Pair<Node, String>>): Boolean {
        val output = helper.parameters.first().nameAsString
        val result = helper.parameters.getOrNull(1) ?: return false
        val only = helper.body.orElse(null)?.statements?.singleOrNull() as? ExpressionStmt ?: return false
        val save = only.expression as? MethodCallExpr ?: return false
        if (result.typeAsString != "ItemLike" || save.nameAsString != "save" || save.typeArguments.isPresent ||
            save.arguments.singleOrNull()?.toString() != output || helper.findAll(NameExpr::class.java)
                .count { it.nameAsString == output || it.nameAsString == result.nameAsString } != 2) return false
        var call = save.scope.orElse(null) as? MethodCallExpr ?: return false
        val seen = mutableSetOf<String>()
        while (call.nameAsString != "shaped") {
            if (call.typeArguments.isPresent) return false
            when (call.nameAsString) {
                "define" -> if (call.arguments.size != 2 || !call.arguments[0].isCharLiteralExpr ||
                    !call.arguments[1].isFieldAccessExpr) return false
                "pattern" -> if (call.arguments.singleOrNull()?.isStringLiteralExpr != true) return false
                "unlockedBy" -> {
                    if (call.arguments.size != 2 || !call.arguments[0].isStringLiteralExpr) return false
                    val trigger = call.arguments[1] as? MethodCallExpr ?: return false
                    if (trigger.scope.isPresent || trigger.typeArguments.isPresent || trigger.nameAsString != "inventoryTrigger" ||
                        trigger.arguments.singleOrNull()?.isFieldAccessExpr != true) return false
                }
                else -> return false
            }
            seen += call.nameAsString
            call = call.scope.orElse(null) as? MethodCallExpr ?: return false
        }
        if (seen.size != 3 || call.scope.orElse(null)?.toString() != "ShapedRecipeBuilder" ||
            call.typeArguments.isPresent || call.arguments.size != 2 || call.arguments[1].toString() != result.nameAsString)
            return false
        val category = call.arguments[0] as? FieldAccessExpr ?: return false
        val group = categories[category.nameAsString] ?: return false
        if (category.scope.toString() != "RecipeCategory") return false
        val folder = category.nameAsString.lowercase()
        edits += call to "ShapedRecipeBuilder.shaped(" + result.nameAsString + ")"
        edits += save.arguments.single() to "modporterShaped($output, \"$group\", \"$folder\")"
        return true
    }

    /** Keep native validation, ingredient order, recipe rewards and the untouched special serializer. */
    private fun adapter(source: String): String {
        val body = """
            private static Consumer<FinishedRecipe> modporterShaped(
                    Consumer<FinishedRecipe> sink, String category, String folder) {
                    return original -> sink.accept(new FinishedRecipe() {
                        @Override public void serializeRecipeData(com.google.gson.JsonObject data) {
                            original.serializeRecipeData(data);
                            data.addProperty("category", category);
                            data.addProperty("show_notification", true);
                        }
                        @Override public ResourceLocation getId() { return original.getId(); }
                        @Override public RecipeSerializer<?> getType() { return original.getType(); }
                        @Override public com.google.gson.JsonObject serializeAdvancement() {
                            com.google.gson.JsonObject advancement = original.serializeAdvancement();
                            if (advancement != null) advancement.addProperty("sends_telemetry_event", false);
                            return advancement;
                        }
                        @Override public ResourceLocation getAdvancementId() {
                            ResourceLocation id = original.getId();
                            return java.util.Objects.requireNonNull(ResourceLocation.tryBuild(
                                id.getNamespace(), "recipes/" + folder + "/" + id.getPath()));
                        }
                    });
                }

        """.trimIndent() + "\n    "
        return (if ("\r\n" in source) body.replace("\n", "\r\n") else body) +
            Forge1192SpecialRecipeData.adapter(source)
    }
}
