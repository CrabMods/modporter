package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.BodyDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import java.nio.file.Path

/** Native recipe constructors, codecs, and displays migrated by structural shape. */
internal class Neo2612LegacyCraftingRecipes(private val project: Path? = null) {
    private fun modId(unit: CompilationUnit): String {
        project?.let { Neo2612ModMetadata.modIdOrNull(it) }?.let { return it }
        val generatedImport = unit.imports.firstOrNull { it.nameAsString.startsWith("com.modporter.generated.") }
        if (generatedImport != null) {
            return generatedImport.nameAsString.removePrefix("com.modporter.generated.").substringBefore('.')
        }
        return "legacy"
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val actions = mutableListOf<() -> Unit>()
        if (isProcessingOutput(owner)) actions += deferProcessingOutput(unit, owner)
        if (isTransitionalSequencedRecipe(owner)) actions += transitionalIngredient(owner)
        if (isMechanicalShapedRecipe(owner)) actions += mechanical(unit, owner)
        if (isProcessingRecipeBase(owner)) actions += processingRegistry(owner)
        if (isDummyCraftingContainer(owner)) actions += dummyContents(unit, owner)
        actions += crushingAndMillingConditions(owner)
        actions += paletteTag(owner)
        actions += campfireInsert(unit, owner)
        actions += toolboxDyeRecipes(owner)
        actions += condensedStonecutterDisplays(owner)
        actions += strippingTooltip(owner)
        return actions
    }

    private fun isProcessingOutput(owner: ClassOrInterfaceDeclaration): Boolean {
        val stack = owner.getFieldByName("stack").orElse(null)?.variables?.singleOrNull() ?: return false
        val getter = owner.getMethodsByName("getStack").singleOrNull()?.body?.orElse(null) ?: return false
        val deserialize = owner.getMethodsByName("deserialize").singleOrNull() ?: return false
        val deserializeStmts = deserialize.body.orElse(null)?.statements ?: return false
        if (stack.typeAsString != "ItemStack" || owner.constructors.size < 2 ||
            getter.statements.singleOrNull()?.toString() != "return stack;" ||
            deserialize.parameters.singleOrNull()?.toString() != "JsonElement je" ||
            deserializeStmts.lastOrNull()?.toString() != "return new ${owner.nameAsString}(itemstack, chance);") return false
        val assignments = owner.constructors.mapNotNull { ctor ->
            ctor.findAll(AssignExpr::class.java).singleOrNull { it.target.toString() == "this.stack" }
        }
        return assignments.size == owner.constructors.size &&
            assignments.map { it.value.toString() } == listOf("stack", "ItemStack.EMPTY") &&
            owner.getMethodsByName("rollOutput").size == 1 &&
            owner.getMethodsByName("serialize").size == 1
    }

    private fun deferProcessingOutput(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val stack = owner.getFieldByName("stack").orElseThrow().variables.single()
        val constructors = owner.constructors.toList()
        val assignments = constructors.map { constructor ->
            constructor.findAll(AssignExpr::class.java).single { it.target.toString() == "this.stack" }
        }
        val getter = owner.getMethodsByName("getStack").single().body.orElseThrow()
        val deserialize = owner.getMethodsByName("deserialize").single()
        val readers = listOf("rollOutput", "serialize").map { owner.getMethodsByName(it).single().body.orElseThrow() }
        val mod = modId(unit)
        val recipesPkg = "com.modporter.generated.$mod.v2612.recipes"
        val nbtPkg = "com.modporter.generated.$mod.v2612.nbt"
        val supplier = "java.util.function.Supplier<ItemStack>"
        val className = owner.nameAsString
        val deferred = bodyDeclaration("""
            private $className(DecodedOutput decoded, float chance) {
                this.decoded = decoded;
                this.stack = com.google.common.base.Suppliers.memoize(decoded::materialize);
                this.chance = chance;
            }
        """.trimIndent())
        val decoded = bodyDeclaration("""
            private record DecodedOutput(net.minecraft.world.item.Item item, int count, boolean applyCustomData,
                                         net.minecraft.nbt.CompoundTag tag) {
                ItemStack materialize() {
                    ItemStack output = new ItemStack(item, count);
                    if (applyCustomData) {
                        if (tag == null) output.remove(DataComponents.CUSTOM_DATA);
                        else output.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
                    }
                    return output;
                }

                net.minecraft.world.item.crafting.Ingredient ingredient() {
                    if (item == net.minecraft.world.item.Items.AIR || count <= 0)
                        return $recipesPkg.LegacyEmptyIngredient.EMPTY;
                    var patch = net.minecraft.core.component.DataComponentPatch.builder();
                    if (applyCustomData) {
                        if (tag == null) patch.remove(DataComponents.CUSTOM_DATA);
                        else patch.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
                    }
                    var template = new $TEMPLATE(item, count, patch.build());
                    return $recipesPkg.LegacyIngredientStacks.ofTemplate(template);
                }
            }
        """.trimIndent())
        val ingredient = methodDeclaration("""
            public net.minecraft.world.item.crafting.Ingredient modporterTransitionalIngredient() {
                return decoded == null
                    ? $recipesPkg.LegacyIngredientStacks.of(getStack())
                    : decoded.ingredient();
            }
        """.trimIndent())
        val body = block("""
            {
                if (!je.isJsonObject())
                    throw new JsonSyntaxException("$className must be a json object");
                JsonObject json = je.getAsJsonObject();
                String itemId = GsonHelper.getAsString(json, "item");
                int count = GsonHelper.getAsInt(json, "count", 1);
                float chance = GsonHelper.isValidNode(json, "chance") ? GsonHelper.getAsFloat(json, "chance") : 1;
                var item = BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.parse(itemId));
                net.minecraft.nbt.CompoundTag parsedTag = null;
                boolean updateCustomData = false;
                if (GsonHelper.isValidNode(json, "nbt")) {
                    try {
                        JsonElement element = json.get("nbt");
                        parsedTag = $nbtPkg.LegacyRecipeSnbt.parseTag(
                            element.isJsonObject() ? element.toString() : GsonHelper.convertToString(element, "nbt"));
                        updateCustomData = true;
                    } catch (CommandSyntaxException e) {
                        e.printStackTrace();
                    }
                }
                return new $className(new DecodedOutput(item, count, updateCustomData, parsedTag), chance);
            }
        """.trimIndent())
        return {
            // Recipe data is read before defaults bind. Keep the JSON checks eager and materialize the same stack on first use.
            stack.setType(supplier)
            assignments.forEach { it.setValue(expression("() -> ${it.value}")) }
            constructors.forEach { it.body.addStatement("this.decoded = null;") }
            getter.setStatement(0, StaticJavaParser.parseStatement("return stack.get();"))
            readers.forEach { it.statements.addFirst(StaticJavaParser.parseStatement("ItemStack stack = getStack();")) }
            deserialize.setBody(body)
            owner.addMember(bodyDeclaration("private final DecodedOutput decoded;"))
            owner.addMember(deferred)
            owner.addMember(ingredient)
            owner.addMember(decoded)
        }
    }

    private fun isTransitionalSequencedRecipe(owner: ClassOrInterfaceDeclaration): Boolean {
        val fromJson = owner.getMethodsByName("fromJson").singleOrNull() ?: return false
        return fromJson.findAll(VariableDeclarator::class.java).any {
            it.nameAsString == "transit" &&
                it.initializer.orElse(null)?.toString() == "Ingredient.of(parent.getTransitionalItem())"
        }
    }

    private fun transitionalIngredient(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val transit = owner.getMethodsByName("fromJson").single().findAll(VariableDeclarator::class.java)
            .single { it.nameAsString == "transit" }
        return {
            // The nested recipe is assembled during reload, before a real transitional stack can exist.
            transit.setInitializer(expression("parent.transitionalItem.modporterTransitionalIngredient()"))
        }
    }

    private fun isMechanicalShapedRecipe(owner: ClassOrInterfaceDeclaration): Boolean {
        if (owner.extendedTypes.singleOrNull()?.nameAsString != "ShapedRecipe") return false
        val fromShaped = owner.getMethodsByName("fromShaped").singleOrNull() ?: return false
        val decode = fromShaped.findAll(ObjectCreationExpr::class.java).singleOrNull() ?: return false
        val pattern = owner.findAll(ObjectCreationExpr::class.java).singleOrNull { it.type.nameAsString == "ShapedRecipePattern" } ?: return false
        val constructor = owner.findAll(ExplicitConstructorInvocationStmt::class.java).singleOrNull { !it.isThis } ?: return false
        val native = owner.constructors.singleOrNull { it.body.statements.firstOrNull() === constructor } ?: return false
        return pattern.arguments.map(Any::toString) == listOf("recipeWidthIn", "recipeHeightIn", "recipeItemsIn", "java.util.Optional.empty()") &&
            constructor.arguments.map(Any::toString) == listOf("groupIn", "category", "pattern", "recipeOutputIn") &&
            native.getParameter(3).toString() == "ItemStack recipeOutputIn" &&
            decode.arguments.getOrNull(3)?.toString() == "recipe.getResultItem(null)" &&
            owner.findAll(FieldAccessExpr::class.java).count { it.nameAsString == "STREAM_CODEC" && it.scope.toString() == "ShapedRecipe.Serializer" } == 2
    }

    private fun mechanical(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val mod = modId(unit)
        val emptyFqn = "com.modporter.generated.$mod.v2612.recipes.LegacyEmptyIngredient"
        val mixinPkg = "com.modporter.generated.$mod.v2612.mixin"
        val pattern = owner.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "ShapedRecipePattern" }
        val constructor = owner.findAll(ExplicitConstructorInvocationStmt::class.java).single { !it.isThis }
        val native = owner.constructors.single { it.body.statements.first() === constructor }
        val compatible = bodyDeclaration("""
            public ${owner.nameAsString}(${native.parameters.joinToString(", ")}) {
                this(groupIn, category, pattern, $TEMPLATE.fromNonEmptyStack(recipeOutputIn), acceptMirrored);
            }
        """.trimIndent())
        val decode = owner.getMethodsByName("fromShaped").single().findAll(ObjectCreationExpr::class.java).single()
        val group = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getGroup" && it.scope.orElseThrow().toString() == "recipe"
        }
        val mapCodec = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "codec" && it.scope.orElse(null)?.toString() == "RecipeSerializer.SHAPED_RECIPE"
        }
        val wireCodecs = owner.findAll(FieldAccessExpr::class.java).filter {
            it.nameAsString == "STREAM_CODEC" && it.scope.toString() == "ShapedRecipe.Serializer"
        }
        return {
            pattern.setArgument(2, expression("recipeItemsIn.stream().map(ingredient -> $emptyFqn.isEmpty(ingredient) " +
                "? java.util.Optional.<Ingredient>empty() : java.util.Optional.of(ingredient)).toList()"))
            constructor.setArgument(0, expression("new $CRAFTING.Recipe.CommonInfo(true)"))
            constructor.setArgument(1, expression("new $CRAFTING.CraftingRecipe.CraftingBookInfo(category, groupIn)"))
            constructor.setArgument(3, NameExpr(native.getParameter(3).nameAsString))
            native.setPublic(false).setPrivate(true).getParameter(3).setType(TEMPLATE)
            // Recipe reload decodes before the item components bind. Transport the template without creating a stack.
            decode.setArgument(3, expression("(($mixinPkg.LegacyShapedRecipeResult) (Object) recipe).modporter${'$'}result()"))
            owner.addMember(compatible)
            group.setName("group")
            owner.getMethodsByName("getType").single().setType("RecipeType<$CRAFTING.CraftingRecipe>")
            // The erased method still returns the registered serializer, while the native base fixes its generic bound.
            owner.getMethodsByName("getSerializer").single().setType("RecipeSerializer<ShapedRecipe>")
            check(mapCodec.replace(expression("ShapedRecipe.MAP_CODEC")))
            wireCodecs.forEach { it.setScope(NameExpr("ShapedRecipe")) }
        }
    }

    private fun isProcessingRecipeBase(owner: ClassOrInterfaceDeclaration): Boolean {
        if (owner.typeParameters.singleOrNull()?.nameAsString != "T") return false
        return listOf("getSerializer" to "serializer", "getType" to "type").all { (name, field) ->
            val getter = owner.getMethodsByName(name).singleOrNull() ?: return@all false
            val value = getter.body.orElse(null)?.statements?.singleOrNull()?.let { it as? com.github.javaparser.ast.stmt.ReturnStmt }
                ?: return@all false
            val f = owner.getFieldByName(field).orElse(null)?.variables?.singleOrNull() ?: return@all false
            getter.parameters.isEmpty() && value.expression.orElse(null)?.toString() == field && f.typeAsString == getter.typeAsString
        }
    }

    private fun processingRegistry(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val bindings = listOf("getSerializer" to "serializer", "getType" to "type").map { (name, _) ->
            val getter = owner.getMethodsByName(name).single()
            val value = getter.body.orElseThrow().statements.single().asReturnStmt()
            getter to value
        }
        return {
            for ((getter, value) in bindings) {
                val rawOwner = getter.typeAsString.substringBefore('<')
                val target = "$rawOwner<? extends $CRAFTING.Recipe<T>>"
                if (getter.typeAsString.replace(" ", "") != target.replace(" ", "")) {
                    getter.setType(target)
                }
                if (getter.annotations.none { it.nameAsString in setOf("SuppressWarnings", "java.lang.SuppressWarnings") }) {
                    getter.addAnnotation(StaticJavaParser.parseAnnotation("@SuppressWarnings(\"unchecked\")"))
                }
                val current = value.expression.orElseThrow()
                if (current !is CastExpr || current.type.toString().replace(" ", "") != target.replace(" ", "")) {
                    val widened = CastExpr(
                        StaticJavaParser.parseType("$rawOwner<?>"),
                        com.github.javaparser.ast.expr.EnclosedExpr(current.clone())
                    )
                    value.setExpression(CastExpr(StaticJavaParser.parseType(target), widened))
                }
            }
        }
    }

    private fun isDummyCraftingContainer(owner: ClassOrInterfaceDeclaration): Boolean {
        if (owner.extendedTypes.singleOrNull()?.nameAsString != "TransientCraftingContainer") return false
        val fill = owner.getMethodsByName("fillStackedContents").singleOrNull() ?: return false
        val parameter = fill.parameters.singleOrNull() ?: return false
        return runCatching { parameter.type.resolve().describe() }.getOrNull() == "net.minecraft.world.entity.player.StackedContents" &&
            fill.body.orElse(null)?.statements?.isEmpty() == true
    }

    private fun dummyContents(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val source = "net.minecraft.world.entity.player.StackedContents"
        val target = "net.minecraft.world.entity.player.StackedItemContents"
        val fill = owner.getMethodsByName("fillStackedContents").single()
        val parameter = fill.parameters.single()
        val imported = unit.imports.single { it.nameAsString == source }
        return { parameter.setType(target); check(imported.remove()) }
    }

    private fun crushingAndMillingConditions(owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (condition in owner.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "TagEmptyCondition" }) {
            if (condition.arguments.size == 1 && condition.getArgument(0).let {
                    it is MethodCallExpr && it.nameAsString == "location" && it.arguments.isEmpty() && it.scope.isPresent
                }) {
                val tag = condition.getArgument(0).asMethodCallExpr().scope.orElseThrow().toString()
                actions += { check(condition.replace(expression("new TagEmptyCondition<>($tag)"))) }
            } else if (condition.arguments.size == 2 &&
                condition.findAncestor(MethodDeclaration::class.java).map { it.nameAsString == "metalOre" }.orElse(false)) {
                val ns = condition.getArgument(0)
                val path = condition.getArgument(1)
                actions += {
                    check(condition.replace(expression("new TagEmptyCondition<>(net.minecraft.tags.TagKey.create(" +
                        "net.minecraft.core.registries.Registries.ITEM, " +
                        "net.minecraft.resources.Identifier.fromNamespaceAndPath($ns, $path)))")))
                }
            }
        }
        return actions
    }

    private fun paletteTag(owner: ClassOrInterfaceDeclaration): List<() -> Unit> =
        owner.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "add" && it.scope.orElse(null)?.toString() == "p.addTag(paletteStoneVariants.materialTag)" &&
                it.arguments.map(Any::toString) == listOf("baseBlock.get().asItem()")
        }.map { add ->
            { add.setArgument(0, expression("baseBlock.get().asItem().builtInRegistryHolder().key()")) }
        }

    private fun campfireInsert(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (point in owner.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val insert = point.getMethodsByName("insert").singleOrNull() ?: continue
            val lookup = insert.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "getCookableRecipe" } ?: continue
            val place = insert.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "placeFood" } ?: continue
            if (insert.parameters.map { it.nameAsString } != listOf("stack", "simulate") ||
                lookup.scope.orElse(null)?.toString() != "campfireBE" ||
                lookup.arguments.map(Any::toString) != listOf("stack") ||
                place.scope.orElse(null)?.toString() != "campfireBE" ||
                place.arguments.map(Any::toString) != listOf("null", "remainder", "recipe.get().getCookingTime()")) continue
            actions += {
                insert.setBody(block("""
                    {
                        BlockEntity blockEntity = level.getBlockEntity(pos);
                        if (!(blockEntity instanceof CampfireBlockEntity))
                            return stack;
                        if (!(level instanceof net.minecraft.server.level.ServerLevel))
                            return stack;
                        CampfireBlockEntity campfireBE = (CampfireBlockEntity) blockEntity;
                        net.minecraft.server.level.ServerLevel serverLevel = (net.minecraft.server.level.ServerLevel) level;

                        if (simulate) {
                            if (campfireBE.getItems().stream().noneMatch(ItemStack::isEmpty))
                                return stack;
                            if (serverLevel.recipeAccess().getRecipeFor(
                                    net.minecraft.world.item.crafting.RecipeType.CAMPFIRE_COOKING,
                                    new net.minecraft.world.item.crafting.SingleRecipeInput(stack), serverLevel).isEmpty())
                                return stack;
                            ItemStack remainder = stack.copy();
                            remainder.shrink(1);
                            return remainder;
                        }

                        ItemStack remainder = stack.copy();
                        return campfireBE.placeFood(serverLevel, null, remainder) ? remainder : stack;
                    }
                """.trimIndent()))
                unit.imports.removeIf { it.nameAsString in setOf("net.minecraft.world.item.crafting.CampfireCookingRecipe",
                    "net.minecraft.world.item.crafting.RecipeHolder", "java.util.Optional") }
            }
        }
        return actions
    }

    private fun toolboxDyeRecipes(owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val recipe = owner.findAll(ObjectCreationExpr::class.java).singleOrNull {
            it.type.nameAsString == "ShapelessRecipe" &&
                it.arguments.map(Any::toString) == listOf("group", "CraftingBookCategory.MISC", "output", "inputs")
        } ?: return emptyList()
        val dye = owner.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "byColor" && it.scope.orElse(null)?.toString() == "DyeItem" &&
                it.arguments.map(Any::toString) == listOf("color")
        } ?: return emptyList()
        return listOf({
            recipe.setArgument(0, expression("new $CRAFTING.Recipe.CommonInfo(true)"))
            recipe.setArgument(1, expression("new $CRAFTING.CraftingRecipe.CraftingBookInfo(CraftingBookCategory.MISC, group)"))
            recipe.setArgument(2, expression("$TEMPLATE.fromNonEmptyStack(output)"))
            check(dye.replace(expression("(DyeItem) net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(" +
                "net.minecraft.resources.Identifier.withDefaultNamespace(color.getSerializedName() + \"_dye\"))")))
        })
    }

    private fun condensedStonecutterDisplays(owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (display in owner.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (display.extendedTypes.singleOrNull()?.nameAsString != "StonecutterRecipe") continue
            val constructor = display.findAll(ExplicitConstructorInvocationStmt::class.java).singleOrNull() ?: continue
            if (constructor.isThis || constructor.arguments.map(Any::toString) != listOf("\"\"", "ingredient", "ItemStack.EMPTY")) continue
            actions += {
                constructor.setArgument(0, expression("new $CRAFTING.Recipe.CommonInfo(true)"))
                // Display grouping has multiple previews and an empty single result.
                constructor.setArgument(2, NullLiteralExpr())
                display.addMember(methodDeclaration(
                    "@Override public ItemStack assemble($CRAFTING.SingleRecipeInput input) { return ItemStack.EMPTY; }"))
                display.addMember(methodDeclaration(
                    "@Override public $CRAFTING.display.SlotDisplay resultDisplay() { return $CRAFTING.display.SlotDisplay.Empty.INSTANCE; }"))
            }
        }
        return actions
    }

    private fun strippingTooltip(owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (tooltip in owner.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "withTooltip" }) {
            val call = tooltip.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (call.nameAsString == "set" && call.scope.orElse(null)?.toString() == "axe" &&
                call.getArgument(0).toString() == "DataComponents.ATTRIBUTE_MODIFIERS" &&
                tooltip.arguments.map(Any::toString) == listOf("false")) {
                actions += {
                    call.setArgument(0, expression("DataComponents.TOOLTIP_DISPLAY"))
                    call.setArgument(1, expression("axe.getOrDefault(DataComponents.TOOLTIP_DISPLAY, " +
                        "net.minecraft.world.item.component.TooltipDisplay.DEFAULT).withHidden(DataComponents.ATTRIBUTE_MODIFIERS, true)"))
                }
            }
        }
        return actions
    }

    private val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))

    private fun bodyDeclaration(source: String): BodyDeclaration<*> =
        parser.parseBodyDeclaration<BodyDeclaration<*>>(source).also { check(it.isSuccessful) { it.problems.joinToString("\n") } }.result.orElseThrow()

    private fun methodDeclaration(source: String): MethodDeclaration =
        parser.parseMethodDeclaration(source).also { check(it.isSuccessful) { it.problems.joinToString("\n") } }.result.orElseThrow()

    private fun block(source: String): BlockStmt =
        parser.parseBlock(source).also { check(it.isSuccessful) { it.problems.joinToString("\n") } }.result.orElseThrow()

    private fun expression(source: String): Expression = StaticJavaParser.parseExpression(source)

    private companion object {
        const val CRAFTING = "net.minecraft.world.item.crafting"
        const val TEMPLATE = "net.minecraft.world.item.ItemStackTemplate"
    }
}
