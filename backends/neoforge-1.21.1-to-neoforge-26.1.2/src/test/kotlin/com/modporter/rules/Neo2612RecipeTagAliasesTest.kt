// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612RecipeTagAliases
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
}
