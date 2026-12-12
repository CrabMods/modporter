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
    fun `typed living subscriber refuses all three virtual aliases without altering CRLF comments or strings`() {
        val pre = handler("forest.growth", "LivingDropsEvent", "net.minecraftforge.event.entity.living.LivingDropsEvent",
            "Object a = evt.entity; Object b = evt.entityLiving; evt.drops.clear();\n" +
                "// evt.entity or evt.drops\nString literal = \"evt.entity\";")
            .replace("\n", "\r\n")
        val file = put(temp, "Handlers.java", pre)
        for (report in listOf(pass.analyze(temp), pass.apply(temp), pass.apply(temp))) {
            assertEquals(0, report.changeCount)
            assertEquals(3, report.refusals.size)
            assertTrue(report.refusals.all { it.file == file && "external subtype" in it.reason })
            val drops = report.refusals.single { "LivingDropsEvent.drops" in it.reason }
            assertTrue("original non-virtual list read" in drops.reason && ForgeNativeEventSlots.profile in drops.reason)
            assertEquals(pre, Files.readString(file))
        }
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
        assertEquals(0, result.changeCount)
        assertEquals(2, result.refusals.size)
        assertTrue("LivingDropsEvent.drops" in result.refusals.single { it.file == a }.reason)
        assertTrue("PlayerDropsEvent.drops" in result.refusals.single { it.file == b }.reason)
        assertEquals(original, Files.readString(a))
        assertEquals(player, Files.readString(b))
    }

    @Test
    fun `nested Clone type and FQN annotation hold both nonvirtual roles`() {
        val pre = handler("ritual.state", "PlayerEvent.Clone", "net.minecraftforge.event.entity.player.PlayerEvent",
            "Object old = evt.original; Object now = evt.entityPlayer;",
            annotation = "@net.minecraftforge.fml.common.eventhandler.SubscribeEvent")
        val file = put(temp, "Handlers.java", pre)
        for (report in listOf(pass.analyze(temp), pass.apply(temp))) {
            assertEquals(0, report.changeCount)
            assertEquals(2, report.refusals.size)
            assertTrue(report.refusals.any { "Clone.original" in it.reason && ForgeNativeEventSlots.profile in it.reason })
            assertTrue(report.refusals.any { "Clone.entityPlayer" in it.reason && ForgeNativeEventSlots.profile in it.reason })
            assertEquals(pre, Files.readString(file))
        }
    }

    @Test
    fun `separate namespaces retain constructing and clone slots even without a local subclass`() {
        val create = handler("storage.birth", "EntityConstructing", "net.minecraftforge.event.entity.EntityEvent.EntityConstructing",
            "Object actor = evt.entity; register(actor);\n// do not move old entity property registration")
        val clone = handler("travel.restore", "PlayerEvent.Clone", "net.minecraftforge.event.entity.player.PlayerEvent",
            "if (evt.wasDeath) copy(evt.original, evt.entityPlayer);")
        val a = put(temp.resolve("first"), "Handlers.java", create)
        val b = put(temp.resolve("second"), "Handlers.java", clone)
        for (report in listOf(pass.analyze(temp), pass.apply(temp), pass.apply(temp))) {
            assertEquals(0, report.changeCount)
            assertEquals(4, report.refusals.size)
            assertTrue("getEntity()" in report.refusals.single { it.file == a }.reason)
            assertTrue("isWasDeath()" in report.refusals.single { "wasDeath" in it.reason }.reason)
            assertEquals(2, report.refusals.count { ForgeNativeEventSlots.profile in it.reason })
            assertEquals(create, Files.readString(a))
            assertEquals(clone, Files.readString(b))
        }
    }

    @Test
    fun `unrelated clone and writes are not reported as virtual reads`() {
        val foreign = handler("separate.foreign", "Clone", "another.PlayerEvent.Clone",
            "boolean keep = evt.wasDeath; Object owner = evt.original;")
        val write = handler("state.invalid", "Clone", "net.minecraftforge.event.entity.player.PlayerEvent.Clone",
            "evt.wasDeath = true;")
        val a = put(temp.resolve("foreign"), "Handlers.java", foreign)
        val b = put(temp.resolve("bad"), "Handlers.java", write)
        val result = pass.apply(temp)
        assertEquals(0, result.changeCount)
        assertTrue(result.refusals.isEmpty())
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
            val result = pass.apply(folder)
            assertEquals(0, result.changeCount)
            assertTrue(result.refusals.isEmpty())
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
        assertTrue("Project event subtype already defines getEntity()" in result.refusals.single().reason)
        assertEquals(pre, Files.readString(file))
    }

    @Test
    fun `join and neighboring native reads all require nonvirtual dispatch`() {
        val join = handler("neutral.join", "EntityJoinWorldEvent", "net.minecraftforge.event.entity.EntityJoinWorldEvent",
            "Object world = evt.world; Object entity = evt.entity;")
        val nearby = handler("neutral.other", "LivingUpdateEvent", "net.minecraftforge.event.entity.living.LivingEvent.LivingUpdateEvent",
            "Object entity = evt.entityLiving;")
        val joinFile = put(temp, "Join.java", join)
        val nearbyFile = put(temp, "Nearby.java", nearby)
        for (report in listOf(pass.analyze(temp), pass.apply(temp))) {
            assertEquals(0, report.changeCount)
            assertEquals(3, report.refusals.size)
            assertEquals(2, report.refusals.count { it.file == joinFile && "external subtype" in it.reason })
            assertTrue("getEntityLiving()" in report.refusals.single { it.file == nearbyFile }.reason)
            assertEquals(join, Files.readString(joinFile))
            assertEquals(nearby, Files.readString(nearbyFile))
        }
    }

    @Test
    fun `all published subscriber owners retain each direct slot without needing a visible subtype`() {
        val entity = mapOf("entity" to "getEntity")
        val living = entity + ("entityLiving" to "getEntityLiving")
        val player = living + ("entityPlayer" to "getEntityPlayer")
        val item = entity + ("entityItem" to "getEntityItem")
        val roles = mapOf(
            "EntityEvent" to entity,
            "EntityEvent.EntityConstructing" to entity,
            "EntityJoinWorldEvent" to entity + ("world" to "getWorld"),
            "EntityTravelToDimensionEvent" to entity,
            "living.LivingEvent" to living,
            "living.LivingEvent.LivingUpdateEvent" to living,
            "living.LivingEvent.LivingJumpEvent" to living,
            "living.LivingAttackEvent" to living,
            "living.LivingHurtEvent" to living,
            "living.LivingDeathEvent" to living,
            "living.LivingSetAttackTargetEvent" to living,
            "living.LivingDropsEvent" to living + ("drops" to "getDrops"),
            "player.PlayerEvent" to player,
            "player.PlayerEvent.Clone" to player + mapOf("original" to "getOriginal", "wasDeath" to "isWasDeath"),
            "player.PlayerDropsEvent" to player + ("drops" to "getDrops"),
            "player.ArrowLooseEvent" to player,
            "player.ArrowNockEvent" to player,
            "item.ItemEvent" to item,
            "item.ItemTossEvent" to item + ("player" to "getPlayer")
        )
        val expected = roles.entries.mapIndexed { index, (event, slots) ->
            val body = slots.keys.joinToString("\n") { "accept(evt.$it);" }
            val text = handler("open.case$index", event.substringAfterLast('.'),
                "net.minecraftforge.event.entity.$event", body)
                .replace("hook(", "hook(final ")
            val file = put(temp.resolve("case$index"), "Handlers.java", text)
            file to (text to slots)
        }.toMap()
        for (report in listOf(pass.analyze(temp), pass.apply(temp))) {
            assertTrue(report.errors.isEmpty() && report.skipped.isEmpty())
            assertTrue(report.fallbacks.isEmpty() && report.acceptedMatches.isEmpty())
            assertEquals(0, report.changeCount)
            assertEquals(45, report.refusals.size)
            for ((file, pair) in expected) {
                val (text, slots) = pair
                assertEquals(text, Files.readString(file))
                for ((slot, getter) in slots) {
                    val line = text.lines().indexOfFirst { "accept(evt.$slot);" in it } + 1
                    val refusal = report.refusals.single { it.file == file && it.line == line }
                    assertEquals("forge189-entity-event-getter", refusal.ruleId)
                    assertTrue(".$slot is a non-virtual field read" in refusal.reason)
                    assertTrue("target $getter() may dispatch to an external subtype" in refusal.reason)
                }
            }
        }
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
