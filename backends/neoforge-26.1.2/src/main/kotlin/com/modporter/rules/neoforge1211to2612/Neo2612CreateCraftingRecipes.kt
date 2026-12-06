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

/** Native recipe constructors, codecs, and displays for the audited Create snapshot. */
internal class Neo2612CreateCraftingRecipes(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        return when (owner.fullyQualifiedName.orElse("")) {
            "com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe" -> listOf(mechanical(owner))
            "com.simibubi.create.content.processing.recipe.ProcessingOutput" -> listOf(deferProcessingOutput(owner))
            "com.simibubi.create.content.processing.sequenced.SequencedRecipe" -> listOf(transitionalIngredient(owner))
            "com.simibubi.create.content.processing.recipe.ProcessingRecipe" -> listOf(processingRegistry(owner))
            "com.simibubi.create.foundation.recipe.DummyCraftingContainer" -> listOf(dummyContents(unit, owner))
            "com.simibubi.create.api.data.recipe.CrushingRecipeGen" -> listOf(crushingConditions(owner))
            "com.simibubi.create.api.data.recipe.MillingRecipeGen" -> listOf(millingCondition(owner))
            "com.simibubi.create.content.decoration.palettes.PalettesVariantEntry" -> listOf(paletteTag(owner))
            "com.simibubi.create.content.kinetics.mechanicalArm.AllArmInteractionPointTypes" -> listOf(campfireInsert(unit, owner))
            "com.simibubi.create.compat.jei.ToolboxColoringRecipeMaker" -> listOf(toolbox(owner))
            "com.simibubi.create.compat.jei.category.BlockCuttingCategory" -> listOf(condensed(owner))
            "com.simibubi.create.foundation.data.recipe.LogStrippingFakeRecipes" -> listOf(stripping(owner))
            else -> emptyList()
        }
    }

    private fun deferProcessingOutput(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val stack = owner.getFieldByName("stack").orElseThrow().variables.single()
        val constructors = owner.constructors.toList()
        val assignments = constructors.map { constructor ->
            constructor.findAll(AssignExpr::class.java).single { it.target.toString() == "this.stack" }
        }
        val getter = owner.getMethodsByName("getStack").single().body.orElseThrow()
        val deserialize = owner.getMethodsByName("deserialize").single()
        require(stack.typeAsString == "ItemStack" && assignments.map { it.value.toString() } == listOf("stack", "ItemStack.EMPTY") &&
            getter.statements.single().toString() == "return stack;" && deserialize.parameters.single().toString() == "JsonElement je" &&
            deserialize.body.orElseThrow().statements.last().toString() == "return new ProcessingOutput(itemstack, chance);")
        val readers = listOf("rollOutput", "serialize").map { owner.getMethodsByName(it).single().body.orElseThrow() }
        val supplier = "java.util.function.Supplier<ItemStack>"
        val deferred = bodyDeclaration("""
            private ProcessingOutput(DecodedOutput decoded, float chance) {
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
                        return com.modporter.generated.create.v2612.recipes.LegacyEmptyIngredient.EMPTY;
                    var patch = net.minecraft.core.component.DataComponentPatch.builder();
                    if (applyCustomData) {
                        if (tag == null) patch.remove(DataComponents.CUSTOM_DATA);
                        else patch.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
                    }
                    var template = new $TEMPLATE(item, count, patch.build());
                    return com.modporter.generated.create.v2612.recipes.LegacyIngredientStacks.ofTemplate(template);
                }
            }
        """.trimIndent())
        val ingredient = methodDeclaration("""
            public net.minecraft.world.item.crafting.Ingredient modporterTransitionalIngredient() {
                return decoded == null
                    ? com.modporter.generated.create.v2612.recipes.LegacyIngredientStacks.of(getStack())
                    : decoded.ingredient();
            }
        """.trimIndent())
        val body = block("""
            {
                if (!je.isJsonObject())
                    throw new JsonSyntaxException("ProcessingOutput must be a json object");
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
                        parsedTag = com.modporter.generated.create.v2612.nbt.LegacyRecipeSnbt.parseTag(
                            element.isJsonObject() ? Create.GSON.toJson(element) : GsonHelper.convertToString(element, "nbt"));
                        updateCustomData = true;
                    } catch (CommandSyntaxException e) {
                        e.printStackTrace();
                    }
                }
                return new ProcessingOutput(new DecodedOutput(item, count, updateCustomData, parsedTag), chance);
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

    private fun transitionalIngredient(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val transit = owner.getMethodsByName("fromJson").single().findAll(VariableDeclarator::class.java)
            .single { it.nameAsString == "transit" }
        require(transit.initializer.orElseThrow().toString() == "Ingredient.of(parent.getTransitionalItem())")
        return {
            // The nested recipe is assembled during reload, before a real transitional stack can exist.
            transit.setInitializer(expression("parent.transitionalItem.modporterTransitionalIngredient()"))
        }
    }

    private fun mechanical(owner: ClassOrInterfaceDeclaration): () -> Unit {
        require(owner.extendedTypes.single().nameAsString == "ShapedRecipe")
        val pattern = owner.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "ShapedRecipePattern" }
        require(pattern.arguments.map(Any::toString) ==
            listOf("recipeWidthIn", "recipeHeightIn", "recipeItemsIn", "java.util.Optional.empty()"))
        val constructor = owner.findAll(ExplicitConstructorInvocationStmt::class.java).single { !it.isThis }
        require(constructor.arguments.map(Any::toString) == listOf("groupIn", "category", "pattern", "recipeOutputIn"))
        val native = owner.constructors.single { it.body.statements.first() === constructor }
        require(native.getParameter(3).toString() == "ItemStack recipeOutputIn")
        val compatible = bodyDeclaration("""
            public MechanicalCraftingRecipe(${native.parameters.joinToString(", ")}) {
                this(groupIn, category, pattern, $TEMPLATE.fromNonEmptyStack(recipeOutputIn), acceptMirrored);
            }
        """.trimIndent())
        val decode = owner.getMethodsByName("fromShaped").single().findAll(ObjectCreationExpr::class.java).single()
        require(decode.getArgument(3).toString() == "recipe.getResultItem(null)")
        val group = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getGroup" && it.scope.orElseThrow().toString() == "recipe"
        }
        val mapCodec = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "codec" && it.scope.orElse(null)?.toString() == "RecipeSerializer.SHAPED_RECIPE"
        }
        val wireCodecs = owner.findAll(FieldAccessExpr::class.java).filter {
            it.nameAsString == "STREAM_CODEC" && it.scope.toString() == "ShapedRecipe.Serializer"
        }
        require(wireCodecs.size == 2)
        return {
            pattern.setArgument(2, expression("recipeItemsIn.stream().map(ingredient -> $EMPTY.isEmpty(ingredient) " +
                "? java.util.Optional.<Ingredient>empty() : java.util.Optional.of(ingredient)).toList()"))
            constructor.setArgument(0, expression("new $CRAFTING.Recipe.CommonInfo(true)"))
            constructor.setArgument(1, expression("new $CRAFTING.CraftingRecipe.CraftingBookInfo(category, groupIn)"))
            native.setPublic(false).setPrivate(true).getParameter(3).setType(TEMPLATE)
            // Recipe reload decodes before the item components bind. Transport the template without creating a stack.
            decode.setArgument(3, expression("((com.modporter.generated.create.v2612.mixin.LegacyShapedRecipeResult) (Object) recipe).modporter${'$'}result()"))
            owner.addMember(compatible)
            group.setName("group")
            owner.getMethodsByName("getType").single().setType("RecipeType<$CRAFTING.CraftingRecipe>")
            // The erased method still returns Create's registered serializer, while the native base fixes its generic bound.
            owner.getMethodsByName("getSerializer").single().setType("RecipeSerializer<ShapedRecipe>")
            check(mapCodec.replace(expression("ShapedRecipe.MAP_CODEC")))
            wireCodecs.forEach { it.setScope(NameExpr("ShapedRecipe")) }
        }
    }

    private fun processingRegistry(owner: ClassOrInterfaceDeclaration): () -> Unit {
        require(owner.typeParameters.single().nameAsString == "T")
        val bindings = listOf("getSerializer" to "serializer", "getType" to "type").map { (name, field) ->
            val getter = owner.getMethodsByName(name).single()
            val value = getter.body.orElseThrow().statements.single().asReturnStmt()
            require(getter.parameters.isEmpty() && value.expression.orElseThrow().toString() == field &&
                owner.getFieldByName(field).orElseThrow().variables.single().typeAsString == "${getter.typeAsString}")
            getter to value
        }
        return {
            // The registry metadata is shared across processing recipes. The target getter bounds its generic
            // return by the same recipe input T, with the erased registered serializer and type kept intact.
            for ((getter, value) in bindings) {
                val target = "${getter.typeAsString.substringBefore('<')}<? extends $CRAFTING.Recipe<T>>"
                getter.addAnnotation(StaticJavaParser.parseAnnotation("@SuppressWarnings(\"unchecked\")"))
                value.setExpression(CastExpr(StaticJavaParser.parseType(target), value.expression.orElseThrow().clone()))
            }
        }
    }

    private fun dummyContents(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val source = "net.minecraft.world.entity.player.StackedContents"
        val target = "net.minecraft.world.entity.player.StackedItemContents"
        val fill = owner.getMethodsByName("fillStackedContents").single()
        val parameter = fill.parameters.single()
        require(owner.extendedTypes.single().nameAsString == "TransientCraftingContainer" &&
            parameter.type.resolve().describe() == source && fill.body.orElseThrow().statements.isEmpty())
        val imported = unit.imports.single { it.nameAsString == source }
        return { parameter.setType(target); check(imported.remove()) }
    }

    private fun crushingConditions(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val sites = owner.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "TagEmptyCondition" }
        require(sites.size == 2 && sites.map { it.arguments.single().toString() }.toSet() ==
            setOf("tag.location()", "material.location()"))
        return {
            for (condition in sites) {
                val tag = condition.getArgument(0).asMethodCallExpr().scope.orElseThrow()
                replaceTagCondition(condition, tag.toString())
            }
        }
    }

    private fun millingCondition(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val condition = owner.getMethodsByName("metalOre").single().findAll(ObjectCreationExpr::class.java).single {
            it.type.nameAsString == "TagEmptyCondition"
        }
        require(condition.arguments.map(Any::toString) == listOf("\"c\"", "\"ores/\" + name"))
        return {
            replaceTagCondition(condition,
                "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, " +
                    "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"c\", \"ores/\" + name))")
        }
    }

    private fun replaceTagCondition(condition: ObjectCreationExpr, tag: String) {
        check(condition.replace(expression("new TagEmptyCondition<>($tag)")))
    }

    private fun paletteTag(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val add = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "add" && it.scope.orElse(null)?.toString() == "p.addTag(paletteStoneVariants.materialTag)" &&
                it.arguments.map(Any::toString) == listOf("baseBlock.get().asItem()")
        }
        return { add.setArgument(0, expression("baseBlock.get().asItem().builtInRegistryHolder().key()")) }
    }

    private fun campfireInsert(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val point = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "CampfirePoint" }
        val insert = point.getMethodsByName("insert").single()
        val lookup = insert.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getCookableRecipe" }
        val place = insert.findAll(MethodCallExpr::class.java).single { it.nameAsString == "placeFood" }
        require(insert.parameters.map { it.nameAsString } == listOf("stack", "simulate") &&
            lookup.scope.orElseThrow().toString() == "campfireBE" && lookup.arguments.map(Any::toString) == listOf("stack") &&
            place.scope.orElseThrow().toString() == "campfireBE" &&
            place.arguments.map(Any::toString) == listOf("null", "remainder", "recipe.get().getCookingTime()"))
        return {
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

    private fun toolbox(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val recipe = owner.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "ShapelessRecipe" }
        require(recipe.arguments.map(Any::toString) == listOf("group", "CraftingBookCategory.MISC", "output", "inputs"))
        val dye = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "byColor" && it.scope.orElseThrow().toString() == "DyeItem" &&
                it.arguments.map(Any::toString) == listOf("color")
        }
        return {
            recipe.setArgument(0, expression("new $CRAFTING.Recipe.CommonInfo(true)"))
            recipe.setArgument(1, expression("new $CRAFTING.CraftingRecipe.CraftingBookInfo(CraftingBookCategory.MISC, group)"))
            recipe.setArgument(2, expression("$TEMPLATE.fromNonEmptyStack(output)"))
            check(dye.replace(expression("(DyeItem) net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(" +
                "net.minecraft.resources.Identifier.withDefaultNamespace(color.getSerializedName() + \"_dye\"))")))
        }
    }

    private fun condensed(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val display = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "CondensedBlockCuttingRecipe" }
        val constructor = display.findAll(ExplicitConstructorInvocationStmt::class.java).single()
        require(display.extendedTypes.single().nameAsString == "StonecutterRecipe" && !constructor.isThis &&
            constructor.arguments.map(Any::toString) == listOf("\"\"", "ingredient", "ItemStack.EMPTY"))
        return {
            constructor.setArgument(0, expression("new $CRAFTING.Recipe.CommonInfo(true)"))
            // This JEI-only grouping has multiple previews and an empty single result.
            constructor.setArgument(2, NullLiteralExpr())
            display.addMember(methodDeclaration(
                "@Override public ItemStack assemble($CRAFTING.SingleRecipeInput input) { return ItemStack.EMPTY; }"))
            display.addMember(methodDeclaration(
                "@Override public $CRAFTING.display.SlotDisplay resultDisplay() { return $CRAFTING.display.SlotDisplay.Empty.INSTANCE; }"))
        }
    }

    private fun stripping(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val tooltip = owner.findAll(MethodCallExpr::class.java).single { it.nameAsString == "withTooltip" }
        val call = tooltip.parentNode.orElseThrow() as MethodCallExpr
        require(call.nameAsString == "set" && call.scope.orElseThrow().toString() == "axe" &&
            call.getArgument(0).toString() == "DataComponents.ATTRIBUTE_MODIFIERS" &&
            tooltip.arguments.map(Any::toString) == listOf("false"))
        return {
            call.setArgument(0, expression("DataComponents.TOOLTIP_DISPLAY"))
            call.setArgument(1, expression("axe.getOrDefault(DataComponents.TOOLTIP_DISPLAY, " +
                "net.minecraft.world.item.component.TooltipDisplay.DEFAULT).withHidden(DataComponents.ATTRIBUTE_MODIFIERS, true)"))
        }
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
        const val EMPTY = "com.modporter.generated.create.v2612.recipes.LegacyEmptyIngredient"
    }
}
