package com.modporter.rules.neoforge2612to1211

import com.modporter.rules.neoforge2612to1211.NeoBackportRecipeIngredients.Edit
import com.modporter.rules.neoforge2612to1211.NeoBackportRecipeIngredients.readObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText

/** Rebase a numeric delta to vanilla Looting. The two item tags are NOT aliases. */
internal object NeoBackportEnchantment {
    private const val SOURCE = "#minecraft:enchantable/melee_weapon"
    private const val TARGET = "#minecraft:enchantable/sword"
    private const val LOOTING = "data/minecraft/enchantment/looting.json"
    private val enchantment = Regex("data/[^/]+/enchantment/.+[.]json")
    private val relevantTag = Regex("data/minecraft/tags/item/(swords|spears|enchantable/(melee_weapon|sword))[.]json")

    // 26.1.2 adds spears and a copper sword. On the common vanilla registry
    // both versions of Looting admit exactly the six pre-copper swords.
    private val stock = readObject("""
        {
          "anvil_cost":4, "description":{"translate":"enchantment.minecraft.looting"},
          "effects":{"minecraft:equipment_drops":[{
            "effect":{"type":"minecraft:add","value":{"type":"minecraft:linear","base":0.01,"per_level_above_first":0.01}},
            "enchanted":"attacker",
            "requirements":{"condition":"minecraft:entity_properties","entity":"attacker","predicate":{"type":"minecraft:player"}}
          }]},
          "max_cost":{"base":65,"per_level_above_first":9}, "max_level":3,
          "min_cost":{"base":15,"per_level_above_first":9}, "slots":["mainhand"],
          "supported_items":"$SOURCE", "weight":2
        }
    """, "stock Looting")

    fun plan(project: Path): Edit? {
        val src = project.resolve("src")
        if (!Files.exists(src)) return null
        val definitions = mutableListOf<Path>()
        val conflicts = mutableListOf<Path>()
        Files.list(src).use { sets ->
            for (set in sets.toList()) {
                val resources = set.resolve("resources")
                val data = resources.resolve("data")
                if (!Files.isDirectory(data)) continue
                require(!Files.isSymbolicLink(src) && !Files.isSymbolicLink(set) &&
                    !Files.isSymbolicLink(resources) && !Files.isSymbolicLink(data)) { "Linked enchantment source" }
                Files.walk(data).use { paths ->
                    paths.forEach { path ->
                        val id = resources.relativize(path).invariantSeparatorsPathString
                        if (relevantTag.matches(id) || Files.isSymbolicLink(path)) conflicts.add(path)
                        if (enchantment.matches(id)) definitions.add(path)
                    }
                }
            }
        }
        val main = src.resolve("main/resources/$LOOTING")
        var edit: Edit? = null
        for (file in definitions) {
            require(!Files.isSymbolicLink(file) && Files.isRegularFile(file)) { "Linked or non-regular enchantment" }
            val before = file.readText()
            if ("melee_weapon" !in before && "\\u" !in before) continue
            val root = readObject(before, "enchantment")
            val selectors = listOfNotNull(root["supported_items"], root["primary_items"])
            if (selectors.none { "\"$SOURCE\"" in it.toString() || "\"#enchantable/melee_weapon\"" in it.toString() }) continue
            require(file == main && definitions.count { it.endsWith(LOOTING) } == 1 && conflicts.isEmpty()) {
                "Unproved $SOURCE ownership or conflicting item tags"
            }
            val rate = root.getAsJsonObject("effects")?.getAsJsonArray("minecraft:equipment_drops")
                ?.singleOrNull()?.asJsonObject?.getAsJsonObject("effect")?.getAsJsonObject("value")
                ?: error("Missing vanilla Looting equipment drop effect for $SOURCE")
            for (name in listOf("base", "per_level_above_first")) {
                val number = rate.getAsJsonPrimitive(name)
                require(number != null && number.isNumber && number.asFloat.isFinite()) { "Invalid Looting rate" }
                rate.addProperty(name, 0.01)
            }
            val token = "\"$SOURCE\""
            require(root == stock && token in before && before.indexOf(token) == before.lastIndexOf(token)) {
                "Only rate changes to vanilla Looting can project $SOURCE"
            }
            edit = Edit(file, before, before.replace(token, "\"$TARGET\""))
        }
        return edit
    }
}
