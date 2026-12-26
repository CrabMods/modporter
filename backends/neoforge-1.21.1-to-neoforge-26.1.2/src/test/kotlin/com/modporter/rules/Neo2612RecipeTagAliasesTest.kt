// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeTagAliases
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecipeTagAliasesTest {
    @TempDir lateinit var project: Path

    @Test fun `an original common ingredient tag retains defaults and respects an explicit override`() {
        val main = project.resolve("src/main/resources")
        val file = main.resolve("data/c/tags/item/slimeballs.json")
        file.parent.createDirectories()
        val alias = Neo2612RecipeTagAliases.legacyTag("#c:slimeballs")
        assertEquals("c:slimeballs", alias)
        assertNull(Neo2612RecipeTagAliases.legacyTag("#c:slime_balls"))
        val tags = setOf(requireNotNull(alias))
        fun plan() = Neo2612RecipeTagAliases.plan(project, listOf(main), tags) { it.readText() }
        assertEquals(Json.parseToJsonElement("""{"values":["minecraft:slime_ball"]}"""), plan().getValue(file))
        file.writeText("""{"values":["example:resin"]}""")
        assertEquals(Json.parseToJsonElement("""{"values":["minecraft:slime_ball","example:resin"]}"""), plan().getValue(file))
        file.writeText("""{"replace":true,"values":["example:resin"]}""")
        assertTrue(plan().isEmpty())
    }

    @Test fun `external serializer recipes preserve removed common tags without synthesizing empty convention tags`() {
        val main = project.resolve("src/main/resources")
        val externalRecipe = main.resolve("data/example/recipe/cooking/soup.json")
        externalRecipe.parent.createDirectories()
        val originalJson = """
            {
              "type": "external:cooking",
              "ingredients": [
                {"tag": "c:slimeballs"},
                {"tag": "c:mushrooms"},
                {"tag": "c:salad_ingredients"},
                {"tag": "c:pasta"},
                {"tag": "example:local"}
              ],
              "result": {"id": "example:soup"}
            }
        """.trimIndent()
        externalRecipe.writeText(originalJson)

        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val pass = Neo2612ResourcesPass(context)
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        assertEquals(originalJson, externalRecipe.readText())
        assertEquals(
            Json.parseToJsonElement("""{"values":["minecraft:slime_ball"]}"""),
            Json.parseToJsonElement(main.resolve("data/c/tags/item/slimeballs.json").readText())
        )
        assertFalse(main.resolve("data/c/tags/item/salad_ingredients.json").exists())
        assertFalse(main.resolve("data/c/tags/item/pasta.json").exists())
        assertFalse(main.resolve("data/c/tags/item/mushrooms.json").exists())
        assertFalse(main.resolve("data/example/tags/item/local.json").exists())
        assertEquals(0, pass.apply(project).changeCount)
    }
}
