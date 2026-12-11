package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeEntityEventGetterPassTest {
    @TempDir lateinit var temp: Path
    private val pass = ForgeEntityEventGetterPass()

    @Test
    fun `typed living subscriber preserves independent entity changes but holds the live drops list`() {
        val pre = handler("forest.growth", "LivingDropsEvent", "net.minecraftforge.event.entity.living.LivingDropsEvent",
            "Object a = evt.entity; Object b = evt.entityLiving; evt.drops.clear();\n" +
                "// evt.entity or evt.drops\nString literal = \"evt.entity\";")
            .replace("\n", "\r\n")
        val file = put(temp, "Handlers.java", pre)
        val analyzed = pass.analyze(temp)
        assertEquals(2, analyzed.changeCount)
        assertEquals(1, analyzed.skipped.count { "LivingDropsEvent.drops" in it })
        assertEquals(pre, Files.readString(file))
        val result = pass.apply(temp)
        assertEquals(2, result.changeCount)
        assertTrue(result.skipped.single().contains(ForgeTypedLegacyLivingDropsRuntime.profile))
        val expected = pre.replace("evt.entity;", "evt.getEntity();")
            .replace("evt.entityLiving;", "evt.getEntityLiving();")
        assertEquals(expected, Files.readString(file))
        assertEquals(0, pass.apply(temp).changeCount)
    }

    @Test
    fun `the living drops hold does not rewrite any neighboring subtype or unrelated fields`() {
        val original = handler("storage.drops", "LivingDropsEvent", "net.minecraftforge.event.entity.living.LivingDropsEvent",
            "use(evt.source, evt.recentlyHit, evt.lootingLevel, evt.drops);")
        val player = handler("storage.player", "PlayerDropsEvent", "net.minecraftforge.event.entity.player.PlayerDropsEvent",
            "use(evt.source, evt.recentlyHit, evt.lootingLevel, evt.drops);")
        val a = put(temp.resolve("living"), "Handlers.java", original)
        val b = put(temp.resolve("player"), "Handlers.java", player)
        val result = pass.apply(temp)
        assertEquals(1, result.changeCount)
        assertEquals(1, result.skipped.size)
        assertTrue("LivingDropsEvent.drops" in result.skipped.single())
        assertEquals(original, Files.readString(a))
        assertEquals(player.replace("evt.drops", "evt.getDrops()"), Files.readString(b))
    }

    @Test
    fun `nested Clone type and FQN annotation hold both nonvirtual roles`() {
        val pre = handler("ritual.state", "PlayerEvent.Clone", "net.minecraftforge.event.entity.player.PlayerEvent",
            "Object old = evt.original; Object now = evt.entityPlayer;",
            annotation = "@net.minecraftforge.fml.common.eventhandler.SubscribeEvent")
        val file = put(temp, "Handlers.java", pre)
        val analyzed = pass.analyze(temp)
        assertEquals(0, analyzed.changeCount)
        assertEquals(2, analyzed.skipped.size)
        assertEquals(pre, Files.readString(file))
        val result = pass.apply(temp)
        assertEquals(0, result.changeCount)
        assertEquals(2, result.skipped.size)
        assertTrue(result.skipped.any { "Clone.original" in it && ForgeTypedLegacyPlayerCloneRuntime.profile in it })
        assertTrue(result.skipped.any { "Clone.entityPlayer" in it && ForgeTypedLegacyPlayerCloneRuntime.profile in it })
        assertEquals(pre, Files.readString(file))
    }

    @Test
    fun `constructing owner and clone death accessor preserve typed callbacks in independent namespaces`() {
        val create = handler("storage.birth", "EntityConstructing", "net.minecraftforge.event.entity.EntityEvent.EntityConstructing",
            "Object actor = evt.entity; register(actor);\n// do not move old entity property registration")
        val clone = handler("travel.restore", "PlayerEvent.Clone", "net.minecraftforge.event.entity.player.PlayerEvent",
            "if (evt.wasDeath) copy(evt.original, evt.entityPlayer);")
        val a = put(temp.resolve("first"), "Handlers.java", create)
        val b = put(temp.resolve("second"), "Handlers.java", clone)
        val analyzed = pass.analyze(temp)
        assertEquals(2, analyzed.changeCount)
        assertEquals(2, analyzed.skipped.size)
        val result = pass.apply(temp)
        assertEquals(2, result.changeCount)
        assertEquals(2, result.skipped.size)
        assertEquals(create.replace("evt.entity;", "evt.getEntity();"), Files.readString(a))
        assertEquals(clone.replace("evt.wasDeath", "evt.isWasDeath()"), Files.readString(b))
        assertEquals(0, pass.apply(temp).changeCount)
    }

    @Test
    fun `clone accessor moves only verified native fields and never writes`() {
        val foreign = handler("separate.foreign", "Clone", "another.PlayerEvent.Clone",
            "boolean keep = evt.wasDeath; Object owner = evt.original;")
        val write = handler("state.invalid", "Clone", "net.minecraftforge.event.entity.player.PlayerEvent.Clone",
            "evt.wasDeath = true;")
        val a = put(temp.resolve("foreign"), "Handlers.java", foreign)
        val b = put(temp.resolve("bad"), "Handlers.java", write)
        assertEquals(0, pass.apply(temp).changeCount)
        assertEquals(foreign, Files.readString(a))
        assertEquals(write, Files.readString(b))
    }

    @Test
    fun `unrelated doubtful or already valid event usages remain byte identical`() {
        val join = "net.minecraftforge.event.entity.EntityJoinWorldEvent"
        val cases = listOf(
            handler("neutral.test", "EntityJoinWorldEvent", "custom.EntityJoinWorldEvent", "Object a = evt.entity;"),
            handler("neutral.test", "EntityJoinWorldEvent", "net.minecraftforge.event.entity.*", "Object a = evt.entity;"),
            handler("neutral.test", "EntityJoinWorldEvent", join, "Object a = evt.entity;", annotation = "@custom.SubscribeEvent"),
            handler("neutral.test", "PlayerTickEvent", "net.minecraftforge.fml.common.gameevent.TickEvent.PlayerTickEvent", "Object p = evt.player;"),
            handler("neutral.test", "EntityJoinWorldEvent", join, "evt.entity = null;"),
            handler("neutral.test", "EntityJoinWorldEvent", join, "evt = null; Object x = evt.entity;"),
            handler("neutral.test", "EntityJoinWorldEvent", join, "Object x = another.entity;"),
            handler("neutral.test", "EntityJoinWorldEvent", join, "Object x = evt.getEntity();")
        )
        cases.forEachIndexed { n, pre ->
            val folder = temp.resolve("neg$n")
            val path = put(folder, "Handlers.java", pre)
            assertEquals(0, pass.apply(folder).changeCount)
            assertEquals(pre, Files.readString(path))
        }
    }

    @Test
    fun `a declared conflicting Forge owner is rejected`() {
        val pre = handler("neutral.test", "EntityJoinWorldEvent", "net.minecraftforge.event.entity.EntityJoinWorldEvent",
            "Object a = evt.entity;")
        put(temp, "EntityJoinWorldEvent.java",
            "package net.minecraftforge.event.entity; public class EntityJoinWorldEvent { public Object entity; }")
        val file = put(temp, "Handlers.java", pre)
        val result = pass.apply(temp)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.any { "competing native Forge" in it })
        assertEquals(pre, Files.readString(file))
    }

    @Test
    fun `custom virtual getter is rejected rather than changing field behavior`() {
        val pre = handler("neutral.test", "EntityJoinWorldEvent", "net.minecraftforge.event.entity.EntityJoinWorldEvent",
            "Object value = evt.entity;")
        put(temp, "Derived.java",
            "package neutral.test; class Derived extends net.minecraftforge.event.entity.EntityJoinWorldEvent { public net.minecraft.entity.Entity getEntity() { return null; } }")
        val file = put(temp, "Handlers.java", pre)
        val result = pass.apply(temp)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.any { "getEntity" in it })
        assertEquals(pre, Files.readString(file))
    }

    @Test
    fun `both exact join field reads stay nonvirtual without changing another native event`() {
        val join = handler("neutral.join", "EntityJoinWorldEvent", "net.minecraftforge.event.entity.EntityJoinWorldEvent",
            "Object world = evt.world; Object entity = evt.entity;")
        val nearby = handler("neutral.other", "LivingUpdateEvent", "net.minecraftforge.event.entity.living.LivingEvent.LivingUpdateEvent",
            "Object entity = evt.entityLiving;")
        val joinFile = put(temp, "Join.java", join)
        val nearbyFile = put(temp, "Nearby.java", nearby)
        for (report in listOf(pass.analyze(temp), pass.apply(temp))) {
            assertEquals(1, report.changeCount)
            assertEquals(2, report.refusals.size)
            assertTrue(report.refusals.all { it.file == joinFile && "external subtype" in it.reason })
            assertEquals(join, Files.readString(joinFile))
        }
        assertEquals(nearby.replace("evt.entityLiving","evt.getEntityLiving()"), Files.readString(nearbyFile))
    }

    private fun put(dir: Path, name: String, body: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), body)
    }

    private fun handler(pkg: String, type: String, event: String, body: String,
                        annotation: String = "@SubscribeEvent") = """
        package $pkg;
        import $event;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        class Handlers {
            $annotation void hook($type evt) {
                $body
            }
        }
    """.trimIndent()
}
