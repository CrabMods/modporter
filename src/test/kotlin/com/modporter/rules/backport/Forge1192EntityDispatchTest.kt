package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192EntityDispatchTest {
    @TempDir lateinit var dir: Path
    private val rule = Forge1192EntityLevelAccess
    private val item = "net.minecraft.world.item.Item"
    private val dragon = "net.minecraft.world.entity.boss.enderdragon.EnderDragon"
    private val base = "net.minecraft.world.entity.Entity"
    private val panel = """
        package example;
        import $item;
        import net.minecraft.server.level.ServerPlayer;
        import $dragon;
        class Case extends Item {
            Object read(ServerPlayer player) { return player /* comment */ .level(); }
            Object narrow(Object value) {
                if (value instanceof EnderDragon current && current.level() != null) return current.level();
                return null;
            }
        }
    """.trimIndent()
    private fun source(name: String, content: String) = dir.resolve("src/main/java/example/$name.java").also {
        it.parent.createDirectories()
        it.writeText(content.trimIndent())
    }

    @Test fun nativeItemIsALexicalScopeOnly() {
        val body = panel.replace("\n}", "\n    void wrong(Item other) { this.level(); other.level(); }\n}")
        val file = source("Case", body)
        val expected = body.replace("player /* comment */ .level()", "(($base) player) /* comment */ .getLevel()")
            .replace("current.level()", "current.getLevel()")
        val dry = rule.analyze(dir)
        assertEquals(3, dry.changeCount)
        assertEquals(body, file.readText())
        assertEquals(dry, rule.apply(dir))
        assertEquals(expected, file.readText())
        assertEquals(0, rule.apply(dir).changeCount)
    }

    @Test fun qualifiedNativeParentAndDragonReturnGuard() {
        val file = source("Case", """
            package example;
            class Case extends $item {
                Object read(Object value) {
                    if (!(value instanceof $dragon current)) return null;
                    return current.level();
                }
            }
        """)
        val original = file.readText()
        assertEquals(1, rule.apply(dir).changeCount)
        assertEquals(original.replace("current.level()", "current.getLevel()"), file.readText())
    }

    @Test fun inheritedOrReplacedParentsRemainUnproven() {
        val file = source("Case", panel)
        for (body in listOf(
            panel.replace(item, "other.Item"),
            panel.replace(item, "net.minecraft.world.item.*"),
            panel.replace("extends Item", "extends Item<Foreign>"),
            panel.replace("extends Item", "extends Item implements Side"),
            panel.replace("class Case", "class Case<Item>"),
            panel.replace("class Case extends Item", "class Case<net> extends $item"),
        )) {
            file.writeText(body)
            val dry = rule.analyze(dir)
            assertEquals(dry, rule.apply(dir))
            assertEquals(0, dry.changeCount)
            assertEquals(body, file.readText())
        }
        file.writeText(panel)
        for (owner in listOf(item, dragon)) {
            source("Alias", "package ${owner.substringBeforeLast('.')}; class ${owner.substringAfterLast('.')} {}")
            val result = rule.apply(dir)
            assertTrue(result.refusals.single().reason.contains(owner), result.toString())
            assertEquals(panel, file.readText())
        }
    }

    @Test fun directIndirectAnonymousAndUnlistedNativeSubclassesRefuseWholeGraph() {
        val file = source("Case", panel)
        val body = "package example; import $base; class Caller { Object read(Entity x) { return x.level(); } }"
        val ordinary = source("Caller", body)
        for (override in listOf(
            "abstract class Other extends Entity { public Level getLevel() { return null; } }",
            "abstract class Other extends LivingEntity { public Level level() { return null; } }",
            "class Other extends Cow { public Level getLevel() { return null; } }",
            "class Other extends EnderDragon { public Level level() { return null; } }",
            "class Parent extends Cow {} class Other extends Parent { public Level getLevel() { return null; } }",
            "class More { Object value = new Cow() { public Level level() { return null; } }; }",
            "class More extends Entity { public Level g\\u0065tLevel() { return null; } }",
        )) {
            source("Other", "package example; $override")
            val dry = rule.analyze(dir)
            assertEquals(dry, rule.apply(dir))
            assertEquals(0, dry.changeCount)
            assertTrue(dry.refusals.single().reason.contains("override"), dry.toString())
            assertEquals(panel, file.readText())
            assertEquals(body, ordinary.readText())
        }
    }

    @Test fun thisDispatchIncludesOwnDescendantsButNotSiblings() {
        val main = "package example; import $base; class View extends Entity { Object read() { return this.level(); } }"
        val file = source("View", main)
        val other = source("Other", "package example; class More extends View { public Level getLevel() { return null; } }")
        assertEquals(1, rule.apply(dir).refusals.size)
        assertEquals(main, file.readText())
        other.writeText("package example; class More extends Entity { public Level getLevel() { return null; } }")
        assertEquals(1, rule.apply(dir).changeCount)
        assertEquals(main.replace("this.level()", "this.getLevel()"), file.readText())
    }

    @Test fun unknownDragonAndWrongArmDoNotProveTheReceiver() {
        val file = source("Case", """
            package example;
            import $dragon;
            class Case {
                Other current;
                void read(boolean flag, Object input) {
                    if (flag || input instanceof EnderDragon current) current.level();
                    if (input instanceof EnderDragon current) accept(current); else current.level();
                    current.level();
                }
            }
        """)
        val foreign = source("Other", panel.replace(dragon, "foreign.EnderDragon")
            .replace("return player /* comment */ .level();", "return player;"))
        val before = listOf(file.readText(), foreign.readText())
        assertEquals(0, rule.apply(dir).changeCount)
        assertEquals(before, listOf(file.readText(), foreign.readText()))
    }
}
