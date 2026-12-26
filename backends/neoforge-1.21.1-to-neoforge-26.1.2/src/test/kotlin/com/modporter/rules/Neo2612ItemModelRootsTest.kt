package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612ItemModelRoots
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ItemModelRootsTest {
    @TempDir lateinit var temp: Path
    private fun rule(): Neo2612ItemModelRoots {
        temp.resolve("gradle.properties").writeText("mod_id=example\n")
        return Neo2612ItemModelRoots(temp)
    }
    @Test fun `new definitions retain source registry root identity and their exact child properties`() {
        val rule = rule()
        val file = temp.resolve("src/main/resources/assets/example/items/food/variant.json")
        val original = Json.parseToJsonElement("""{"model":{"type":"minecraft:model","model":"example:item/food/variant","tints":[{"type":"minecraft:constant","value":-1}]},"hand_animation_on_swap":false}""").jsonObject
        val after = Json.parseToJsonElement(rule.definition(file, original.toString())).jsonObject
        assertEquals(original - "model", after - "model")
        val root = after.getValue("model").jsonObject
        assertEquals("example:modporter_legacy_registered_item", root.getValue("type").jsonPrimitive.content)
        assertEquals("example:food/variant", root.getValue("item").jsonPrimitive.content)
        assertEquals(original["model"], root["model"])
        assertEquals(after, Json.parseToJsonElement(rule.definition(file, after.toString())))
        val generated = rule.generated()
        assertEquals(setOf("LegacyRegisteredItemModel.java", "LegacyPredicateItemModel.java"), generated.keys.map { it.fileName.toString() }.toSet())
        val support = generated.entries.single { it.key.fileName.toString() == "LegacyRegisteredItemModel.java" }.value
        assertTrue(support.contains("BuiltInRegistries.ITEM.containsKey(item)"))
        assertTrue(support.contains("if (registered()) model.resolveDependencies(resolver);"))
    }
    @Test fun `authored native definitions and ordinary resources keep their schema`() {
        val rule = rule()
        val file = temp.resolve("src/main/resources/assets/example/items/variant.json")
        file.parent.createDirectories(); file.writeText("""{"model":{"type":"minecraft:empty"}}""")
        assertEquals(file.readText(), rule.definition(file, file.readText()))
        assertEquals("native source", rule.definition(temp.resolve("src/main/java/example/Main.java"), "native source"))
        assertTrue(rule.generated().isEmpty())
    }
    @Test fun `datagen consumers without committed models still register their native model codec`() {
        val rule = rule()
        val file = temp.resolve("src/main/java/example/Models.java")
        file.parent.createDirectories(); file.writeText("class Models extends com.modporter.generated.library.datagen.LegacyItemModelProvider {}")
        assertEquals(2, rule.generated().size)
    }

    @Test fun `standalone patchouli book models stay unwrapped while registered items wrap normally`() {
        val bookJson = temp.resolve("src/main/resources/data/example/patchouli_books/guide/book.json")
        bookJson.parent.createDirectories()
        bookJson.writeText("""{"model":"example:guide_book"}""")
        val badBookJson = temp.resolve("src/main/resources/assets/example/patchouli_books/broken/book.json")
        badBookJson.parent.createDirectories()
        badBookJson.writeText("{not-json")
        val rule = rule()

        val bookDef = """{"model":{"type":"minecraft:model","model":"example:item/guide_book"}}"""
        val bookFile = temp.resolve("src/main/resources/assets/example/items/guide_book.json")
        assertEquals(bookDef, rule.definition(bookFile, bookDef))

        val normalDef = """{"model":{"type":"minecraft:model","model":"example:item/wand"}}"""
        val normalFile = temp.resolve("src/main/resources/assets/example/items/wand.json")
        val wrapped = Json.parseToJsonElement(rule.definition(normalFile, normalDef)).jsonObject
        assertEquals("example:modporter_legacy_registered_item", wrapped.getValue("model").jsonObject.getValue("type").jsonPrimitive.content)
    }
}
