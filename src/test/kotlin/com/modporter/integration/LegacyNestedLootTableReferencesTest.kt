package com.modporter.integration

import com.modporter.mapping.MappingDatabase
import com.modporter.resources.ResourceMigrationPass
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class LegacyNestedLootTableReferencesTest {
    private val rule = "res-loot-table-unqualified-entry-name-to-value"

    @Test fun editsOnlyNativeEntrySlotsAndPreservesAllOtherBytes() {
        withLinkSandbox("modporter-bare-loot-entry-", ::verify)
    }

    internal fun verify(project: Path) {
        val root = project.resolve("src/main/resources/data")
        val pass = ResourceMigrationPass(MappingDatabase.load("/mappings/forge2neo"))
        fun file(path: String, source: String): Path = root.resolve(path).also {
            Files.createDirectories(it.parent)
            Files.writeString(it, source)
        }
        val oldDirect = """"name"  :  "example:items/first""""
        val oldAlt = """"name":"minecraft:chests/second""""
        val oldSequence = """"\u006eame" : "chests\/third""""
        val oldGroup = """"name" : "example:fourth""""
        val oldEscaped = """"name" : "example:last""""
        val oldQualified = """{"pools":[{"rolls":1,"entries":[{"type":"minecraft:loot_table","name":"example:already-covered","weight":3},{"type":"item","name":"minecraft:stick"}]}]}"""
        val complexLF = """
            {
              "type":"minecraft:entity",
              "conditions":[{"condition":"custom:filter","hint":{"type":"loot_table","name":"example:top-predicate"}}],
              "functions":[{"function":"custom:transform","description":"A literal \"name\" and \\ preserved", "hint":{"type":"loot_table","name":"example:top-function"}}],
              "pools":[
                {"name": "keep-neoforge-pool-name", "rolls":1.50e+1,"bonus_rolls":0,
                 "conditions":[{"condition":"custom:filter","hint":{"type":"loot_table","name":"example:pool-predicate"}}],
                 "functions":[{"function":"custom:transform","hint":{"type":"loot_table","name":"example:pool-function"}}],
                 "entries":[
                   {"type":"loot_table", $oldDirect,"weight":9,"quality":-1,
                    "conditions":[{"condition":"custom:filter","hint":{"type":"loot_table","name":"example:entry-predicate"}}],
                    "functions":[{"function":"custom:transform","hint":{"type":"loot_table","name":"example:entry-function"}}]},
                   {"children":[
                     {"type":"loot_table",$oldAlt},
                     {"type":"minecraft:sequence","children":[
                       {"type":"loot_table",$oldSequence},
                       {"type":"group","children":[{"type":"loot_table",$oldGroup},{"type":"item","name":"minecraft:apple"}]}
                     ]},
                     {"type":"custom:composite","children":[{"type":"loot_table","name":"example:unproven-custom"}]},
                     {"type":"loot_table","name":"example:old","value":"example:new"},
                     {"type":"loot_table","name":"example:null-value","value":null},
                     {"type":"loot_table","name":"example:same","value":"example:same"},
                     {"type":"loot_table","value":{"pools":[{"entries":[{"type":"loot_table","name":"example:opaque-inline"}]}]}},
                     {"type":"tag","name":"minecraft:planks","expand":true}
                   ], "type":"alternatives"}
                 ]},
                {"entries":[{"type":"lo\u006ft_table",$oldEscaped},{"type":"item","name":"example:unrelated"}],"rolls":2}
              ],
              "opaque":{"name":"🐟","type":"loot_table","pools":[{"entries":[{"type":"loot_table","name":"example:not-a-pool"}]}]}
            }
        """.trimIndent() + "\n"
        val complex = complexLF.replace("\n", "\r\n")
        val expected = listOf(oldDirect, oldAlt, oldSequence, oldGroup, oldEscaped).fold(complex) { s, old ->
            assertEquals(1, s.split(old).size - 1, old)
            s.replace(old, "\"value\"" + old.substringAfter('"').substringAfter('"'))
        }
        val simple = """{"pools":[{"entries":[{"type":"loot_table","name":"chests/pick"}]}]}"""
        val simpleUpdated = """{"pools":[{"entries":[{"type":"loot_table","value":"chests/pick"}]}]}"""
        val bare = """{"type":"loot_table","name":"example:valid"}"""
        val outside = listOf(
            "neutral/tags/item/loot_table/odd.json", "neutral/recipe/loot_table/same-segment.json",
            "loot_table/metadata/fake-namespace.json", "neutral/loot_table_meta/odd.json"
        )
        val shapes = listOf(
            """{"pools":[{"entries":[{"type":"custom:loot_table","name":"example:unknown"}]}]}""",
            """{"pools":[{"entries":[{"type":false,"name":"example:unknown"}]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":false}]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":"#example:tag"}]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":"example:"}]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":"example:Uppercase"}]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":"turn:left:right"}]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":"example:old","value":{}}]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":"example:old","value":null}]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":"example:x","name":"example:y"},$bare]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":"example:x","\u006eame":"example:y"},$bare]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","ty\u0070e":"custom:x","name":"example:y"},$bare]}]}""",
            """{"pools":[{"entries":[{"type":"loot_table","name":"example:x","value":"example:y","value":"example:z"},$bare]}]}""",
            """{"pools":[{"entries":[$bare]}],"extension":{"label":1,"label":2}}""",
            """{"pools":[{"entries":[$bare]}], "caption": "invalid\qescape"}""",
            """{"pools":[{"entries":[$bare]}], "caption": "invalid\u0q10escape"}""",
            """{"pools":[{"entries":[$bare],}]}""",
            """{"pools":[{"entries":[$bare]}],"bad_number":+1}""",
            """{"pools":[{"entries":[$bare]}],"bad_number":01}""",
            """{"pools":[{"entries":[$bare]}],"bad_literal":True}""",
            """{"pools":[{"entries":[$bare]}],"bad_comment":/*not JSON*/1}""",
            """{"pools":[{"entries":[$bare]}]}{}""",
            """{"pools":{"entries":[$bare]}}""",
            """{"pools":[[{"entries":[$bare]}]]}""",
            """{"pools":[{"entries":$bare}]}""",
            """{"pools":[{"entries":[[$bare]]}]}""",
            """{"pools":[{"entries":[{"type":"item","children":[$bare]}]}]}""",
            """{"pools":[{"entries":[{"type":"group","children":$bare}]}]}""",
            """{"pools":[{"entries":[{"type":"custom:fake","children":[$bare]}]}]}""",
            """{"pools":[{"entries":[{"children":[$bare]}]}]}""",
            """{"pools":[{"entries":[$bare]}], "oversized":""" + "[".repeat(129) + "null" + "]".repeat(129) + "}"
        )
        val observed = file("neutral/loot_table/entities/control.json", complex)
        val fromOldFolder = file("neutral/loot_tables/chests/old-folder.json", simple)
        val qualified = file("neutral/loot_table/qualified.json", oldQualified)
        val negatives = linkedMapOf<Path, String>()
        shapes.forEachIndexed { i, source ->
            negatives[file("neutral/loot_table/negative-$i.json", source)] = source
        }
        outside.forEach { path -> negatives[file(path, simple)] = simple }
        val linkedFile = root.resolve("neutral/loot_table/leaf-link.json")
        val linkTarget = project.resolve("synthetic-local-target.txt")
        Files.writeString(linkTarget, simple)
        val linkedCreated = try {
            Files.createSymbolicLink(linkedFile, linkTarget.toAbsolutePath())
            true
        } catch (_: Exception) {
            false
        }
        val dry = pass.analyze(project)
        assertEquals(emptyList<String>(), dry.errors)
        assertEquals(complex, Files.readString(observed))
        assertEquals(simple, Files.readString(fromOldFolder))
        val first = pass.apply(project)
        assertEquals(emptyList<String>(), first.errors)
        assertEquals(setOf("control.json", "old-folder.json"),
            first.changes.filter { it.ruleId == rule }.map { it.file.fileName.toString() }.toSet())
        assertEquals(1, first.changes.count { it.ruleId == "res-loot-table-entry-name-to-value" })
        assertEquals(expected, Files.readString(observed))
        assertEquals(simpleUpdated, Files.readString(root.resolve("neutral/loot_table/chests/old-folder.json")))
        assertEquals(true, Files.readString(qualified).contains(""""value": "example:already-covered""""))
        assertEquals(true, Files.readString(qualified).contains(""""name": "minecraft:stick""""))
        negatives.forEach { (path, source) -> assertEquals(source, Files.readString(path), path.toString()) }
        if (linkedCreated) assertEquals(true, Files.isSymbolicLink(linkedFile))
        assertEquals(simple, Files.readString(linkTarget))
        val stable = pass.apply(project)
        assertEquals(emptyList<String>(), stable.errors)
        assertEquals(false, stable.changes.any { it.ruleId == rule })
        assertEquals(expected, Files.readString(observed))
    }

    @Test fun doesNotTraverseLinkedDataOrResourceDirectories() {
        withLinkSandbox("modporter-bare-loot-links-", ::verifyLinkedRoots)
    }

    internal fun verifyLinkedRoots(sandbox: Path) {
        val pass = ResourceMigrationPass(MappingDatabase.load("/mappings/forge2neo"))
        val document = """{"pools":[{"entries":[{"type":"loot_table","name":"example:nested"}]}]}"""
        for (kind in listOf("data", "loot_table", "resources")) {
            val home = sandbox.resolve(kind)
            val project = home.resolve("project")
            val source = project.resolve("src/main/resources")
            val target = if (kind == "resources") project.resolve("physical")
                else home.resolve("arena")
            val (link, table) = when (kind) {
                "data" -> source.resolve("data") to target.resolve("neutral/loot_table/entry.json")
                "loot_table" -> source.resolve("data/neutral/loot_table") to target.resolve("entry.json")
                else -> source to target.resolve("data/neutral/loot_table/entry.json")
            }
            Files.createDirectories(table.parent)
            Files.createDirectories(link.parent)
            Files.writeString(table, document)
            try {
                Files.createSymbolicLink(link, target.toAbsolutePath())
            } catch (e: Exception) {
                org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic-link creation unavailable: ${e.message}")
                return
            }
            val result = pass.apply(project)
            assertEquals(emptyList<String>(), result.errors, kind)
            assertEquals(false, result.changes.any { it.ruleId == rule }, kind)
            assertEquals(document, Files.readString(table), kind)
            assertEquals(true, Files.isSymbolicLink(link), kind)
        }
    }
}
