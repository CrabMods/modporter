package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeDirectPlaceLevelUseTest {
    @TempDir lateinit var root: Path
    private val source = """
        package orchard;
        import net.minecraftforge.event.world.BlockEvent.EntityPlaceEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.level.LevelAccessor;
        import net.minecraft.world.level.block.entity.BlockEntity;

        @EventBusSubscriber(modid = "orchard")
        public class PlaceHooks {
            private static BlockEntity found;

            @SubscribeEvent
            public static void readPlace(EntityPlaceEvent event) {
                LevelAccessor level = event.getWorld();
                if (event.getEntity() instanceof Player) {
                    found = level.getBlockEntity(event.getPos());
                }
            }
        }
    """.trimIndent() + "\n"

    private fun check(text: String = source, accept: Boolean, peer: Pair<String, String>? = null) {
        fun write(rel: String, body: String): Path {
            val f = root.resolve(rel)
            Files.createDirectories(f.parent)
            return Files.writeString(f, body)
        }
        val rel = "src/main/java/orchard/PlaceHooks.java"
        val file = write(rel, text)
        val extra = peer?.let { write(it.first, it.second) }
        val pass = ForgeEventAccessors()
        val result = pass.analyze(root)
        assertEquals(text, Files.readString(file))
        assertEquals(0, result.errorCount)
        assertEquals(result, pass.apply(root))
        if (accept) {
            assertEquals(2, result.changes.size)
            assertTrue(result.skipped.isEmpty())
            assertEquals(text.replace(".event.world.BlockEvent.", ".event.level.BlockEvent.")
                .replace("event.getWorld()", "event.getLevel()"), Files.readString(file))
        } else {
            assertTrue(result.changes.isEmpty())
            assertEquals(1, result.skipped.size)
            assertTrue(result.skipped.single().startsWith("$rel:"))
            assertEquals(text, Files.readString(file))
        }
        if (extra != null) assertEquals(requireNotNull(peer).second, Files.readString(extra))
    }

    @Test fun typedLevelPlayerGateAndPositionKeepPlacementOrder() = check(accept = true)

    @Test fun otherUnprovedPayloadHoldsTheWholeFile() =
        check(source.replace("found = level.getBlockEntity(event.getPos());",
            "if (event.getPlacedBlock().isAir()) return; found = level.getBlockEntity(event.getPos());"), false)

    @Test fun anotherLevelReceiverDoesNotProvideEvidence() =
        check(source.replace("level.getBlockEntity(event.getPos())", "elsewhere.getBlockEntity(event.getPos())"), false)

    @Test fun deferredReadKeepsOriginalUnit() =
        check(source.replace("found = level.getBlockEntity(event.getPos());",
            "Runnable deferred = () -> { found = level.getBlockEntity(event.getPos()); };"), false)

    @Test fun generatedLevelAccessorIsNotStock() = check(accept = false, peer =
        "src/generated/java/net/minecraft/world/level/LevelAccessor.java" to
            "package net.minecraft.world.level; public interface LevelAccessor {}")

    @Test fun additionalConsumerInSiblingRemainsUnchanged() = check(accept = false, peer =
        "src/main/java/orchard/Manual.java" to
            "package orchard; public class Manual { java.util.function.Consumer<net.minecraftforge.event.world.BlockEvent.EntityPlaceEvent> cb = PlaceHooks::readPlace; }")

    @Test fun multiPlacementSubtypeIsNotExtrapolated() = check(accept = false, peer =
        "src/main/java/orchard/Extra.java" to
            "package orchard; public abstract class Extra extends net.minecraftforge.event.world.BlockEvent.EntityMultiPlaceEvent {}")

    @Test fun separateAuthoredPlacementIsNotStockDispatchEvidence() = check(accept = false, peer =
        "src/main/java/orchard/Manual.java" to
            "package orchard; public class Manual { Object event = new net.minecraftforge.event.world.BlockEvent.EntityPlaceEvent(null, null, null); }")

    @Test fun nondefaultMarkerIsNotRewritten() =
        check(source.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)"), false)
}
