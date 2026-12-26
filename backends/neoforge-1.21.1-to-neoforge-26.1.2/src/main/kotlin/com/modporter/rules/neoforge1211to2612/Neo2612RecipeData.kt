package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*

/**
 * Recipe JSON ingredients in the 26.1.2 grammar.
 *
 * 1.21.1 (NeoForge CraftingHelper#makeIngredientCodec): an ingredient is either a list of map ingredients, read as
 * their union (CompoundIngredient#of), or one map ingredient. A map ingredient with a `type` key dispatches to a
 * NeoForge ingredient type; otherwise it is exactly one of `{"item": id}` (ItemStack.SIMPLE_ITEM_CODEC, other keys
 * ignored) or `{"tag": id}` (NeoForgeExtraCodecs#xor). `Ingredient.CODEC` also accepts `[]` as the empty ingredient.
 *
 * 26.1.2 (Ingredient.CODEC = IngredientCodecs#codec over HolderSetCodec, non-empty, non-air): either a custom ingredient
 * object keyed by `neoforge:ingredient_type`, or a holder set written as `"#tag"`, `"item"` or a homogeneous list of
 * item ids. There is no empty ingredient. The old decoder made every multi-child array custom, so those arrays become
 * `neoforge:compound` even for homogeneous items. Its `children` (alias `ingredients`) are ingredients in both versions, as are
 * `neoforge:difference` (`base`, `subtracted`) and `neoforge:intersection` (`children`).
 */
internal object Neo2612RecipeData {
    private const val TYPE_KEY = "neoforge:ingredient_type"
    // 26.1.2 DataFixers.java:1616, ItemRenameFix v4541. Keep tag and non-vanilla identifiers intact.
    internal val itemRenames = mapOf("minecraft:chain" to "minecraft:iron_chain")

    internal fun itemId(id: String): String = itemRenames[if (':' in id) id else "minecraft:$id"] ?: id

    /** Ingredient-bearing fields of the vanilla recipe serializers, identical in both versions' codecs. */
    private val vanilla = mapOf(
        "minecraft:crafting_shaped" to Fields(map = listOf("key")),
        "minecraft:crafting_shapeless" to Fields(list = listOf("ingredients")),
        "minecraft:smelting" to Fields(single = listOf("ingredient")),
        "minecraft:blasting" to Fields(single = listOf("ingredient")),
        "minecraft:smoking" to Fields(single = listOf("ingredient")),
        "minecraft:campfire_cooking" to Fields(single = listOf("ingredient")),
        "minecraft:stonecutting" to Fields(single = listOf("ingredient")),
        // 26.1.2 SmithingTransformRecipe reads template/addition with optionalFieldOf: the 1.21.1 empty ingredient
        // (Ingredient.CODEC accepted []) is the absent field.
        "minecraft:smithing_transform" to Fields(single = listOf("base"), optional = listOf("template", "addition")),
        "minecraft:smithing_trim" to Fields(single = listOf("template", "base", "addition")))

    /** [nullable]: a Gson field, absent or JSON null when the recipe leaves it unset; [list] elements may be null there too. */
    private data class Fields(val single: List<String> = emptyList(), val list: List<String> = emptyList(),
                              val map: List<String> = emptyList(), val optional: List<String> = emptyList(),
                              val nullable: List<String> = emptyList())

    private val standardIngredientFields = Fields(
        map = listOf("key"),
        optional = listOf("ingredients", "ingredient", "base", "template", "addition")
    )

    /** Holder-set tag references in source-bound ingredient fields, including both version encodings. */
    fun referencedTags(
        recipe: JsonObject,
        custom: Neo2612RecipeJsonFields? = null,
        includeExternalStandard: Boolean = false
    ): List<JsonPrimitive> {
        val raw = (recipe["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return emptyList()
        val type = if (':' in raw) raw else "minecraft:$raw"
        val fields = vanilla[type]
            ?: custom?.contracts?.get(type)?.let { Fields(nullable = it.single, list = it.list, map = it.map) }
            ?: if (includeExternalStandard && custom?.unbound?.containsKey(type) != true) standardIngredientFields else return emptyList()
        fun from(value: JsonElement): List<JsonPrimitive> = when (value) {
            is JsonPrimitive -> listOfNotNull(value.takeIf { it.isString && it.content.startsWith('#') })
            is JsonArray -> value.flatMap(::from)
            is JsonObject -> {
                val tag = (value["tag"] as? JsonPrimitive)?.takeIf { it.isString }
                if (value.keys == setOf("tag") && tag != null) listOf(JsonPrimitive("#" + tag.content))
                else when ((value[TYPE_KEY] ?: value["type"]) as? JsonPrimitive) {
                    JsonPrimitive("neoforge:compound"), JsonPrimitive("neoforge:intersection") ->
                        listOfNotNull(value["children"] ?: value["ingredients"]).flatMap(::from)
                    JsonPrimitive("neoforge:difference") -> listOfNotNull(value["base"], value["subtracted"]).flatMap(::from)
                    JsonPrimitive("neoforge:components") -> listOfNotNull(value["items"]).flatMap(::from)
                    else -> emptyList()
                }
            }
        }
        val containers = (fields.single + fields.list + fields.optional + fields.nullable).mapNotNull(recipe::get)
        val mapped = fields.map.flatMap { (recipe[it] as? JsonObject)?.values.orEmpty() }
        return (containers + mapped).flatMap(::from)
    }

    /** A 1.21.1-only ingredient value object anywhere in [value]: exactly one `item` or `tag` key. */
    private fun legacyIngredient(value: JsonElement): Boolean = when (value) {
        is JsonObject -> (value.keys == setOf("item") || value.keys == setOf("tag")) || value.values.any(::legacyIngredient)
        is JsonArray -> value.any(::legacyIngredient)
        else -> false
    }

    /**
     * The migrated recipe, or null when its type has no source-bound ingredient field contract here. [custom] binds the
     * project's own recipe types (Neo2612RecipeJsonFields); a project type it cannot bind refuses when its JSON still
     * holds a 1.21.1 `{"item": ...}` / `{"tag": ...}` ingredient object.
     */
    fun migrate(recipe: JsonObject, where: String, custom: Neo2612RecipeJsonFields? = null, trimPatterns: Neo2612TrimPatterns? = null): JsonObject? {
        val raw = recipe["type"]?.jsonPrimitive?.contentOrNull ?: return null
        val type = if (':' in raw) raw else "minecraft:$raw"
        custom?.unbound?.get(type)?.let { reason ->
            require(!legacyIngredient(recipe)) { "Recipe type $type holds 1.21.1 ingredient JSON but its serializer binds no ingredient keys ($reason): $where" }
        }
        val contract = custom?.contracts?.get(type)
        val fields = vanilla[type] ?: contract?.let { Fields(nullable = it.single, list = it.list, map = it.map) } ?: return null
        val result = recipe.toMutableMap()
        if (type == "minecraft:smithing_trim") {
            val patterns = trimPatterns ?: throw IllegalArgumentException("Smithing trim recipe needs a source-bound trim pattern: $where")
            val expected = JsonPrimitive(patterns.pattern(recipe["template"] ?: throw IllegalArgumentException("Smithing trim recipe lacks template: $where"), where))
            require(result["pattern"] == null || result["pattern"] == expected) { "Smithing trim explicit pattern contradicts its source template: $where" }
            result["pattern"] = expected
        }
        fun customIngredient(name: String, value: JsonElement, location: String) =
            if (name in contract?.legacyIngredientFields.orEmpty()) value else ingredient(value, location)
        for (name in fields.single) result[name] = ingredient(recipe[name] ?: throw IllegalArgumentException("Recipe lacks ingredient $name: $where"), "$where#$name")
        for (name in fields.nullable) {
            val value = recipe[name] ?: continue
            if (value !is JsonNull) result[name] = customIngredient(name, value, "$where#$name")
        }
        for (name in fields.list) {
            // A Gson list field may be absent or null; a vanilla list is required.
            if (vanilla[type] == null) {
                val value = recipe[name]
                if (value == null || value is JsonNull) continue
            }
            val values = recipe[name] as? JsonArray ?: throw IllegalArgumentException("Recipe $name is not an ingredient list: $where")
            result[name] = JsonArray(values.mapIndexed { index, value -> if (value is JsonNull && vanilla[type] == null) value else customIngredient(name, value, "$where#$name[$index]") })
        }
        for (name in fields.map) {
            val values = recipe[name] as? JsonObject ?: throw IllegalArgumentException("Recipe $name is not an ingredient map: $where")
            result[name] = JsonObject(values.mapValues { (key, value) -> customIngredient(name, value, "$where#$name.$key") })
        }
        for (name in fields.optional) {
            val value = recipe[name] ?: continue
            if (value is JsonArray && value.isEmpty()) result.remove(name) else result[name] = ingredient(value, "$where#$name")
        }
        for ((name, fluidKeys) in contract?.mixedLists.orEmpty()) {
            val values = recipe[name] as? JsonArray ?: throw IllegalArgumentException("Recipe $name is not a mixed ingredient list: $where")
            result[name] = JsonArray(values.mapIndexed { index, value ->
                if (value is JsonObject && value.keys.any { it in fluidKeys }) value
                else if (value is JsonObject && value.keys == setOf("type", "tag") &&
                    (value["type"] as? JsonPrimitive)?.contentOrNull in custom?.blockTagIngredients.orEmpty()) {
                    JsonObject(value - "type" + (TYPE_KEY to value.getValue("type")))
                } else ingredient(value, "$where#$name[$index]")
            })
        }
        if (type in vanilla && type != "minecraft:smithing_trim") {
            val stack = recipe["result"] as? JsonObject
            val id = stack?.get("id") as? JsonPrimitive
            if (stack != null && id?.isString == true && itemId(id.content) != id.content) {
                result["result"] = JsonObject(stack + ("id" to JsonPrimitive(itemId(id.content))))
            }
        }
        for (name in contract?.stacks.orEmpty()) recipe[name]?.let { result[name] = itemStack(it, "$where#$name") }
        for (name in contract?.stackLists.orEmpty()) recipe[name]?.let { values ->
            if (values !is JsonNull) {
                require(values is JsonArray) { "Custom recipe $name is not an item stack list: $where" }
                result[name] = JsonArray(values.mapIndexed { index, value -> itemStack(value, "$where#$name[$index]") })
            }
        }
        return JsonObject(result)
    }

    /** Exact source alias normalizer bound by Neo2612RecipeStackFields, followed by ItemStack.CODEC's count default. */
    private fun itemStack(value: JsonElement, where: String): JsonElement {
        if (value is JsonNull) return value
        val map: MutableMap<String, JsonElement> = when (value) {
            is JsonPrimitive -> { require(value.isString) { "Item stack is not a string or object: $where" }; mutableMapOf("id" to value) }
            is JsonObject -> if ("item" in value && "id" !in value) {
                val out = mutableMapOf<String, JsonElement>("id" to value.getValue("item"))
                listOf("count", "components").forEach { key -> value[key]?.let { out[key] = it } }
                value["nbt"]?.let { nbt ->
                    val components = (out["components"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
                    components["minecraft:custom_data"] = nbt
                    out["components"] = JsonObject(components)
                }
                out
            } else value.toMutableMap()
            else -> throw IllegalArgumentException("Item stack is not a string or object: $where")
        }
        val id = map["id"] as? JsonPrimitive
        if (id?.isString == true) map["id"] = JsonPrimitive(itemId(id.content))
        if ("count" !in map) map["count"] = JsonPrimitive(1)
        return JsonObject(map)
    }

    /** One 1.21.1 ingredient in its 26.1.2 form; an already migrated form is kept. */
    fun ingredient(value: JsonElement, where: String): JsonElement = when (value) {
        is JsonArray -> {
            require(value.isNotEmpty()) { "Empty ingredient has no 26.1.2 form: $where" }
            if (value.all { it is JsonPrimitive && it.isString && !it.content.startsWith("#") }) value
            else {
                val children = value.mapIndexed { index, child ->
                    require(child is JsonObject) { "1.21.1 ingredient lists hold map ingredients only: $where[$index]" }
                    ingredient(child, "$where[$index]")
                }
                union(children)
            }
        }
        is JsonObject -> mapIngredient(value, where)
        // A string is already the 26.1.2 holder-set form; 1.21.1 had no string ingredient.
        is JsonPrimitive -> { require(value.isString) { "Ingredient is not a string, list or object: $where" }; value }
    }

    private fun mapIngredient(value: JsonObject, where: String): JsonElement {
        if (TYPE_KEY in value) return value
        value["type"]?.let { typeElement ->
            val type = typeElement.jsonPrimitive.content
            val fields = value - "type"
            val (targetType, converted) = when (type) {
                "neoforge:compound" -> {
                    val key = listOf("children", "ingredients").singleOrNull { it in fields }
                        ?: throw IllegalArgumentException("Compound ingredient needs one children list: $where")
                    type to mapOf("children" to children(fields.getValue(key), "$where.$key"))
                }
                "neoforge:intersection" -> type to mapOf(
                    "children" to children(fields["children"] ?: throw IllegalArgumentException("Intersection needs children: $where"), "$where.children"))
                "neoforge:difference" -> type to mapOf(
                    "base" to ingredient(fields["base"] ?: throw IllegalArgumentException("Difference needs base: $where"), "$where.base"),
                    "subtracted" to ingredient(fields["subtracted"] ?: throw IllegalArgumentException("Difference needs subtracted: $where"), "$where.subtracted"))
                "neoforge:components" -> {
                    // 1.21.1 DataComponentIngredient: items.contains && DataComponentPredicate.test. 26.1.2:
                    // items.contains && DataComponentPatch entry equality. Strict=true changed from comparing a stack
                    // with item defaults to requiring an exhaustive patch; only proved non-strict component codecs
                    // (custom_data object, non-negative integer damage, potion_contents without custom_effects/custom_name) pass.
                    require(fields["strict"] == null || (fields["strict"] as? JsonPrimitive)?.booleanOrNull == false) {
                        "Strict component ingredient needs an item-default field contract: $where"
                    }
                    val components = fields["components"] as? JsonObject
                        ?: throw IllegalArgumentException("Component ingredient needs a components object field contract: $where")
                    require(components.all { (id, v) -> validComponentEntry(id, v) }) {
                        "Component ingredient needs a component-value codec field contract: $where"
                    }
                    val items = fields["items"] ?: throw IllegalArgumentException("Component ingredient needs its items field: $where")
                    type to (fields + mapOf("items" to componentItems(items, "$where.items")))
                }
                "neoforge:nbt", "neoforge:partial_nbt", "forge:nbt", "forge:partial_nbt" -> {
                    require(fields.keys.all { it in setOf("item", "items", "nbt", "strict") }) {
                        "Custom ingredient type $type has unsupported fields: $where"
                    }
                    require(fields["strict"] == null || (fields["strict"] as? JsonPrimitive)?.booleanOrNull == false) {
                        "Strict NBT ingredient needs an item-default field contract: $where"
                    }
                    require((fields["item"] == null) != (fields["items"] == null)) {
                        "NBT ingredient needs exactly one of item or items: $where"
                    }
                    val nbt = fields["nbt"] as? JsonObject
                        ?: throw IllegalArgumentException("NBT ingredient needs a JSON object nbt field contract: $where")
                    require(nbt.isNotEmpty()) { "Empty NBT ingredient needs a field contract: $where" }
                    val components = linkedMapOf<String, JsonElement>()
                    val customData = linkedMapOf<String, JsonElement>()
                    for ((key, entryValue) in nbt) {
                        when (key) {
                            "Damage" -> {
                                val primitive = entryValue as? JsonPrimitive
                                require(primitive != null && !primitive.isString && primitive.intOrNull?.let { it >= 0 } == true) {
                                    "NBT ingredient Damage needs a non-negative integer field contract: $where"
                                }
                                components["minecraft:damage"] = entryValue
                            }
                            "Potion" -> {
                                val primitive = entryValue as? JsonPrimitive
                                require(primitive != null && primitive.isString && primitive.content.isNotBlank()) {
                                    "NBT ingredient Potion needs a string id field contract: $where"
                                }
                                components["minecraft:potion_contents"] = JsonObject(mapOf("potion" to entryValue))
                            }
                            else -> customData[key] = entryValue
                        }
                    }
                    if (customData.isNotEmpty()) {
                        components["minecraft:custom_data"] = JsonObject(customData)
                    }
                    val resolvedItems = componentItems(fields["items"] ?: fields.getValue("item"), "$where.items")
                    val migratedFields = linkedMapOf<String, JsonElement>(
                        "items" to resolvedItems,
                        "components" to JsonObject(components)
                    )
                    if ("strict" in fields) migratedFields["strict"] = JsonPrimitive(false)
                    "neoforge:components" to migratedFields
                }
                else -> throw IllegalArgumentException("Custom ingredient type $type needs a 26.1.2 field contract: $where")
            }
            return JsonObject(mapOf(TYPE_KEY to JsonPrimitive(targetType)) + converted)
        }
        val item = value["item"]
        val tag = value["tag"]
        require((item == null) != (tag == null)) { "1.21.1 ingredient value needs exactly one of item or tag: $where" }
        if (tag != null) return JsonPrimitive("#" + tag.jsonPrimitive.content)
        return JsonPrimitive(nonAirItem(item!!.jsonPrimitive.content, where))
    }

    private fun nonAirItem(id: String, where: String): String {
        require(id.substringAfter(':', id) != "air" || (':' in id && !id.startsWith("minecraft:"))) { "Air ingredient has no 26.1.2 form: $where" }
        return itemId(id)
    }

    private fun componentItems(items: JsonElement, where: String): JsonElement = when (items) {
        is JsonPrimitive -> {
            require(items.isString) { "Component ingredient item must be a string: $where" }
            if (items.content.startsWith('#')) items else JsonPrimitive(nonAirItem(items.content, where))
        }
        is JsonArray -> {
            require(items.isNotEmpty()) { "Empty component ingredient items list: $where" }
            JsonArray(items.mapIndexed { index, element ->
                val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("Component ingredient item is not a string: $where[$index]")
                require(!text.startsWith('#')) { "Component ingredient items list cannot hold tag $text: $where[$index]" }
                JsonPrimitive(nonAirItem(text, "$where[$index]"))
            })
        }
        else -> throw IllegalArgumentException("Component ingredient items must be an item id, #tag, or item id list: $where")
    }

    private fun validComponentEntry(id: String, value: JsonElement): Boolean {
        if (id.startsWith('!')) return false
        val key = if (':' in id) id else "minecraft:$id"
        return when (key) {
            "minecraft:custom_data" -> value is JsonObject
            "minecraft:damage" -> value is JsonPrimitive && !value.isString && value.intOrNull?.let { it >= 0 } == true
            "minecraft:potion_contents" -> when (value) {
                is JsonPrimitive -> value.isString && value.content.isNotBlank()
                is JsonObject -> value.keys.all { it in setOf("potion", "custom_color") } &&
                    (value["potion"] == null || (value["potion"] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true) &&
                    (value["custom_color"] == null || (value["custom_color"] as? JsonPrimitive)?.let { !it.isString && it.intOrNull != null } == true)
                else -> false
            }
            else -> false
        }
    }

    private fun children(value: JsonElement, where: String): JsonArray {
        val list = value as? JsonArray ?: throw IllegalArgumentException("Ingredient children are not a list: $where")
        require(list.isNotEmpty()) { "Empty ingredient children have no 26.1.2 form: $where" }
        return JsonArray(list.mapIndexed { index, child -> ingredient(child, "$where[$index]") })
    }

    /** A singleton is the child itself. 1.21.1 CompoundIngredient.of keeps any multi-child array custom. */
    private fun union(children: List<JsonElement>): JsonElement {
        if (children.size == 1) return children.single()
        return JsonObject(mapOf(TYPE_KEY to JsonPrimitive("neoforge:compound"), "children" to JsonArray(children)))
    }
}
