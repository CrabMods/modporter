package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Expanded synthetic-SDK positive and negative contract suite for declarative rule contracts
 * under `docs/rules/contracts/` on `forge-1.18.2-to-forge-1.19.2`.
 *
 * Keeps all compiled SDK JARs under a process-scoped temp directory (never `@TempDir`) so
 * Windows cleanup never fails on open ZIP handles.
 */
class Forge1182ToForge1192ExpandedRuleContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `rewrites expanded structure piece, chat, client, screen, and world event contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("expanded-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/expanded").createDirectories()
        val structuresFile = pkg.resolve("StructureAndChatContracts.java")
        structuresFile.writeText(
            """
            package com.example.expanded;

            import net.minecraft.client.gui.chat.ChatListener;
            import net.minecraft.network.chat.TranslatableFormatException;
            import net.minecraft.world.level.levelgen.structure.BuriedTreasurePieces;
            import net.minecraft.world.level.levelgen.structure.DesertPyramidPiece;
            import net.minecraft.world.level.levelgen.structure.EndCityPieces;
            import net.minecraft.world.level.levelgen.structure.IglooPieces;
            import net.minecraft.world.level.levelgen.structure.NetherFossilPieces;
            import net.minecraft.world.level.levelgen.structure.OceanMonumentPieces;
            import net.minecraft.world.level.levelgen.structure.OceanRuinPieces;
            import net.minecraft.world.level.levelgen.structure.RuinedPortalPiece;
            import net.minecraft.world.level.levelgen.structure.ShipwreckPieces;
            import net.minecraft.world.level.levelgen.structure.StrongholdPieces;
            import net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces;

            public class StructureAndChatContracts {
                public ChatListener listener;
                public TranslatableFormatException error;
                public BuriedTreasurePieces treasure;
                public DesertPyramidPiece pyramid;
                public EndCityPieces endCity;
                public IglooPieces igloo;
                public NetherFossilPieces fossil;
                public OceanMonumentPieces monument;
                public OceanRuinPieces oceanRuin;
                public RuinedPortalPiece ruinedPortal;
                public ShipwreckPieces shipwreck;
                public StrongholdPieces stronghold;
                public WoodlandMansionPieces mansion;
            }
            """.trimIndent() + "\n",
        )
        val eventsFile = pkg.resolve("ExpandedEventContracts.java")
        eventsFile.writeText(
            """
            package com.example.expanded;

            import net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedInEvent;
            import net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedOutEvent;
            import net.minecraftforge.client.event.ClientPlayerNetworkEvent.RespawnEvent;
            import net.minecraftforge.client.event.ColorHandlerEvent.Item;
            import net.minecraftforge.client.event.DrawSelectionEvent.HighlightBlock;
            import net.minecraftforge.client.event.EntityViewRenderEvent.CameraSetup;
            import net.minecraftforge.client.event.EntityViewRenderEvent.FogColors;
            import net.minecraftforge.client.event.InputEvent.KeyInputEvent;
            import net.minecraftforge.client.event.InputEvent.MouseScrollEvent;
            import net.minecraftforge.client.event.RenderGameOverlayEvent.BossInfo;
            import net.minecraftforge.client.event.ScreenEvent.InitScreenEvent;
            import net.minecraftforge.client.event.ScreenEvent.MouseClickedEvent;
            import net.minecraftforge.client.gui.ScrollPanel;
            import net.minecraftforge.client.model.data.IDynamicBakedModel;
            import net.minecraftforge.common.model.TransformationHelper;
            import net.minecraftforge.event.entity.living.PotionEvent.PotionExpiryEvent;
            import net.minecraftforge.event.world.BlockEvent.BreakEvent;
            import net.minecraftforge.event.world.ChunkEvent.Load;
            import net.minecraftforge.event.world.ChunkTicketLevelUpdatedEvent;
            import net.minecraftforge.event.world.ChunkWatchEvent;
            import net.minecraftforge.event.world.ExplosionEvent.Detonate;
            import net.minecraftforge.event.world.NoteBlockEvent;
            import net.minecraftforge.event.world.SleepFinishedTimeEvent;
            import net.minecraftforge.event.world.SleepLocationCheckEvent;
            import net.minecraftforge.event.world.WorldEvent.Unload;

            public class ExpandedEventContracts {
                public LoggedInEvent loggedIn;
                public LoggedOutEvent loggedOut;
                public RespawnEvent respawn;
                public Item itemColors;
                public HighlightBlock highlightBlock;
                public CameraSetup cameraSetup;
                public FogColors fogColors;
                public KeyInputEvent keyInput;
                public MouseScrollEvent mouseScroll;
                public BossInfo bossInfo;
                public InitScreenEvent initScreen;
                public MouseClickedEvent mouseClicked;
                public ScrollPanel scrollPanel;
                public IDynamicBakedModel bakedModel;
                public TransformationHelper transformHelper;
                public PotionExpiryEvent potionExpiry;
                public BreakEvent blockBreak;
                public Load chunkLoad;
                public ChunkTicketLevelUpdatedEvent ticketUpdated;
                public ChunkWatchEvent chunkWatch;
                public Detonate explosionDetonate;
                public NoteBlockEvent noteBlock;
                public SleepFinishedTimeEvent sleepFinished;
                public SleepLocationCheckEvent sleepLocation;
                public Unload levelUnload;
            }
            """.trimIndent() + "\n",
        )

        val ctx = Forge1182SdkContext(syntheticSdkPair)
        val result = Forge1182ToForge1192TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val structures = structuresFile.readText()
        assertTrue("import net.minecraft.client.multiplayer.chat.ChatListener;" in structures, structures)
        assertTrue("import net.minecraft.network.chat.contents.TranslatableFormatException;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidPiece;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.EndCityPieces;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.IglooPieces;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.NetherFossilPieces;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.OceanRuinPieces;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalPiece;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.ShipwreckPieces;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;" in structures, structures)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces;" in structures, structures)
        assertFalse("net.minecraft.client.gui.chat.ChatListener" in structures, structures)

        val events = eventsFile.readText()
        assertTrue("import net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn;" in events, events)
        assertTrue("import net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut;" in events, events)
        assertTrue("import net.minecraftforge.client.event.ClientPlayerNetworkEvent.Clone;" in events, events)
        assertTrue("import net.minecraftforge.client.event.RegisterColorHandlersEvent.Item;" in events, events)
        assertTrue("import net.minecraftforge.client.event.RenderHighlightEvent.Block;" in events, events)
        assertTrue("import net.minecraftforge.client.event.ViewportEvent.ComputeCameraAngles;" in events, events)
        assertTrue("import net.minecraftforge.client.event.ViewportEvent.ComputeFogColor;" in events, events)
        assertTrue("import net.minecraftforge.client.event.InputEvent.Key;" in events, events)
        assertTrue("import net.minecraftforge.client.event.InputEvent.MouseScrollingEvent;" in events, events)
        assertTrue("import net.minecraftforge.client.event.CustomizeGuiOverlayEvent.BossEventProgress;" in events, events)
        assertTrue("import net.minecraftforge.client.event.ScreenEvent.Init;" in events, events)
        assertTrue("import net.minecraftforge.client.event.ScreenEvent.MouseButtonPressed;" in events, events)
        assertTrue("import net.minecraftforge.client.gui.widget.ScrollPanel;" in events, events)
        assertTrue("import net.minecraftforge.client.model.IDynamicBakedModel;" in events, events)
        assertTrue("import net.minecraftforge.common.util.TransformationHelper;" in events, events)
        assertTrue("import net.minecraftforge.event.entity.living.MobEffectEvent.Expired;" in events, events)
        assertTrue("import net.minecraftforge.event.level.BlockEvent.BreakEvent;" in events, events)
        assertTrue("import net.minecraftforge.event.level.ChunkEvent.Load;" in events, events)
        assertTrue("import net.minecraftforge.event.level.ChunkTicketLevelUpdatedEvent;" in events, events)
        assertTrue("import net.minecraftforge.event.level.ChunkWatchEvent;" in events, events)
        assertTrue("import net.minecraftforge.event.level.ExplosionEvent.Detonate;" in events, events)
        assertTrue("import net.minecraftforge.event.level.NoteBlockEvent;" in events, events)
        assertTrue("import net.minecraftforge.event.level.SleepFinishedTimeEvent;" in events, events)
        assertTrue("import net.minecraftforge.event.entity.player.SleepingLocationCheckEvent;" in events, events)
        assertTrue("import net.minecraftforge.event.level.LevelEvent.Unload;" in events, events)
        assertFalse("net.minecraftforge.event.world." in events, events)
        assertFalse("EntityViewRenderEvent" in events, events)

        val valRes = Forge1182ToForge1192ValidationPass(ctx).analyze(modDir)
        assertEquals(0, valRes.errors.size, valRes.errors.joinToString("\n"))
    }

    @Test
    fun `leaves unrelated custom symbols untouched, guards shadowed target names, and refuses forbidden 1_18_2 imports`() {
        val modDir = temp.resolve("expanded-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        customPkg.resolve("StrongholdPieces.java").writeText("package com.example.custom; public class StrongholdPieces {}\n")
        customPkg.resolve("ScrollPanel.java").writeText("package com.example.custom; public class ScrollPanel {}\n")
        customPkg.resolve("TransformationHelper.java").writeText("package com.example.custom; public class TransformationHelper {}\n")
        customPkg.resolve("NoteBlockEvent.java").writeText("package com.example.custom; public class NoteBlockEvent {}\n")
        customPkg.resolve("SleepLocationCheckEvent.java").writeText("package com.example.custom; public class SleepLocationCheckEvent {}\n")
        customPkg.resolve("ChatListener.java").writeText("package com.example.custom; public class ChatListener {}\n")

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("UnrelatedExpanded.java")
        unrelatedFile.writeText(
            """
            package com.example.use;

            import com.example.custom.ChatListener;
            import com.example.custom.NoteBlockEvent;
            import com.example.custom.ScrollPanel;
            import com.example.custom.SleepLocationCheckEvent;
            import com.example.custom.StrongholdPieces;
            import com.example.custom.TransformationHelper;

            public class UnrelatedExpanded {
                public ChatListener listener;
                public StrongholdPieces stronghold;
                public ScrollPanel panel;
                public TransformationHelper helper;
                public NoteBlockEvent note;
                public SleepLocationCheckEvent sleep;
            }
            """.trimIndent() + "\n",
        )
        val shadowedFile = usePkg.resolve("ShadowedSleepEvent.java")
        shadowedFile.writeText(
            """
            package com.example.use;

            import net.minecraftforge.event.world.SleepLocationCheckEvent;

            public class ShadowedSleepEvent {
                public static class SleepingLocationCheckEvent {
                    public final int localId = 1;
                }
                public SleepingLocationCheckEvent ownEvent;
                public SleepLocationCheckEvent forgeEvent;
            }
            """.trimIndent() + "\n",
        )

        val ctx = Forge1182SdkContext(syntheticSdkPair)
        val result = Forge1182ToForge1192TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val unrelated = unrelatedFile.readText()
        assertTrue("import com.example.custom.ChatListener;" in unrelated, unrelated)
        assertTrue("import com.example.custom.StrongholdPieces;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ScrollPanel;" in unrelated, unrelated)
        assertTrue("import com.example.custom.TransformationHelper;" in unrelated, unrelated)
        assertTrue("import com.example.custom.NoteBlockEvent;" in unrelated, unrelated)
        assertTrue("import com.example.custom.SleepLocationCheckEvent;" in unrelated, unrelated)
        assertFalse("SleepingLocationCheckEvent" in unrelated, unrelated)
        assertFalse("net.minecraftforge.client.gui.widget.ScrollPanel" in unrelated, unrelated)

        val shadowed = shadowedFile.readText()
        assertTrue("public static class SleepingLocationCheckEvent" in shadowed, shadowed)
        assertTrue("public SleepingLocationCheckEvent ownEvent;" in shadowed, shadowed)
        assertTrue("net.minecraftforge.event.entity.player.SleepingLocationCheckEvent forgeEvent;" in shadowed, shadowed)

        val forbiddenDir = temp.resolve("expanded-refuse").createDirectories()
        val refusePkg = forbiddenDir.resolve("src/main/java/com/example/refuse").createDirectories()
        refusePkg.resolve("Forbidden1182.java").writeText(
            """
            package com.example.refuse;

            import net.minecraftforge.client.ClientRegistry;
            import net.minecraftforge.common.BiomeDictionary;
            import net.minecraftforge.event.world.BiomeLoadingEvent;

            public class Forbidden1182 {}
            """.trimIndent() + "\n",
        )
        val valRes = Forge1182ToForge1192ValidationPass(ctx).analyze(forbiddenDir)
        assertTrue(valRes.errors.any { "ClientRegistry" in it }, valRes.errors.toString())
        assertTrue(valRes.errors.any { "BiomeDictionary" in it }, valRes.errors.toString())
        assertTrue(valRes.errors.any { "BiomeLoadingEvent" in it }, valRes.errors.toString())
    }

    companion object {
        // Keep compiled SDK JARs outside @TempDir for Windows file-handle safety.
        private val sdkTempRoot: Path = Files.createTempDirectory("modporter-forge1182-expanded-sdk-").also {
            it.toFile().deleteOnExit()
        }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val srcJar = compileStubJar(
                dir.resolve("src-1.18.2"),
                dir.resolve("forge-1.18.2.jar"),
                mapOf(
                    "net/minecraft/client/gui/chat/ChatListener.java" to "package net.minecraft.client.gui.chat; public interface ChatListener {}",
                    "net/minecraft/network/chat/TranslatableFormatException.java" to "package net.minecraft.network.chat; public class TranslatableFormatException extends IllegalArgumentException {}",
                    "net/minecraft/world/level/levelgen/structure/BuriedTreasurePieces.java" to "package net.minecraft.world.level.levelgen.structure; public class BuriedTreasurePieces {}",
                    "net/minecraft/world/level/levelgen/structure/DesertPyramidPiece.java" to "package net.minecraft.world.level.levelgen.structure; public class DesertPyramidPiece {}",
                    "net/minecraft/world/level/levelgen/structure/EndCityPieces.java" to "package net.minecraft.world.level.levelgen.structure; public class EndCityPieces {}",
                    "net/minecraft/world/level/levelgen/structure/IglooPieces.java" to "package net.minecraft.world.level.levelgen.structure; public class IglooPieces {}",
                    "net/minecraft/world/level/levelgen/structure/NetherFossilPieces.java" to "package net.minecraft.world.level.levelgen.structure; public class NetherFossilPieces {}",
                    "net/minecraft/world/level/levelgen/structure/OceanMonumentPieces.java" to "package net.minecraft.world.level.levelgen.structure; public class OceanMonumentPieces {}",
                    "net/minecraft/world/level/levelgen/structure/OceanRuinPieces.java" to "package net.minecraft.world.level.levelgen.structure; public class OceanRuinPieces {}",
                    "net/minecraft/world/level/levelgen/structure/RuinedPortalPiece.java" to "package net.minecraft.world.level.levelgen.structure; public class RuinedPortalPiece {}",
                    "net/minecraft/world/level/levelgen/structure/ShipwreckPieces.java" to "package net.minecraft.world.level.levelgen.structure; public class ShipwreckPieces {}",
                    "net/minecraft/world/level/levelgen/structure/StrongholdPieces.java" to "package net.minecraft.world.level.levelgen.structure; public class StrongholdPieces {}",
                    "net/minecraft/world/level/levelgen/structure/WoodlandMansionPieces.java" to "package net.minecraft.world.level.levelgen.structure; public class WoodlandMansionPieces {}",
                    "net/minecraftforge/client/event/ClientPlayerNetworkEvent.java" to "package net.minecraftforge.client.event; public class ClientPlayerNetworkEvent { public static class LoggedInEvent {} public static class LoggedOutEvent {} public static class RespawnEvent {} }",
                    "net/minecraftforge/client/event/ColorHandlerEvent.java" to "package net.minecraftforge.client.event; public class ColorHandlerEvent { public static class Block {} public static class Item {} }",
                    "net/minecraftforge/client/event/DrawSelectionEvent.java" to "package net.minecraftforge.client.event; public class DrawSelectionEvent { public static class HighlightBlock {} public static class HighlightEntity {} }",
                    "net/minecraftforge/client/event/EntityViewRenderEvent.java" to "package net.minecraftforge.client.event; public class EntityViewRenderEvent { public static class CameraSetup {} public static class FogColors {} }",
                    "net/minecraftforge/client/event/InputEvent.java" to "package net.minecraftforge.client.event; public class InputEvent { public static class KeyInputEvent {} public static class MouseScrollEvent {} }",
                    "net/minecraftforge/client/event/RenderGameOverlayEvent.java" to "package net.minecraftforge.client.event; public class RenderGameOverlayEvent { public static class BossInfo {} public static class Chat {} public static class Text {} }",
                    "net/minecraftforge/client/event/ScreenEvent.java" to "package net.minecraftforge.client.event; public class ScreenEvent { public static class InitScreenEvent {} public static class MouseClickedEvent {} }",
                    "net/minecraftforge/client/gui/ScrollPanel.java" to "package net.minecraftforge.client.gui; public abstract class ScrollPanel {}",
                    "net/minecraftforge/client/model/data/IDynamicBakedModel.java" to "package net.minecraftforge.client.model.data; public interface IDynamicBakedModel {}",
                    "net/minecraftforge/common/model/TransformationHelper.java" to "package net.minecraftforge.common.model; public class TransformationHelper {}",
                    "net/minecraftforge/event/entity/living/PotionEvent.java" to "package net.minecraftforge.event.entity.living; public class PotionEvent { public static class PotionExpiryEvent {} public static class PotionRemoveEvent {} }",
                    "net/minecraftforge/event/world/BlockEvent.java" to "package net.minecraftforge.event.world; public class BlockEvent { public static class BreakEvent {} }",
                    "net/minecraftforge/event/world/ChunkEvent.java" to "package net.minecraftforge.event.world; public class ChunkEvent { public static class Load {} }",
                    "net/minecraftforge/event/world/ChunkTicketLevelUpdatedEvent.java" to "package net.minecraftforge.event.world; public class ChunkTicketLevelUpdatedEvent {}",
                    "net/minecraftforge/event/world/ChunkWatchEvent.java" to "package net.minecraftforge.event.world; public class ChunkWatchEvent {}",
                    "net/minecraftforge/event/world/ExplosionEvent.java" to "package net.minecraftforge.event.world; public class ExplosionEvent { public static class Detonate {} }",
                    "net/minecraftforge/event/world/NoteBlockEvent.java" to "package net.minecraftforge.event.world; public class NoteBlockEvent {}",
                    "net/minecraftforge/event/world/SleepFinishedTimeEvent.java" to "package net.minecraftforge.event.world; public class SleepFinishedTimeEvent {}",
                    "net/minecraftforge/event/world/SleepLocationCheckEvent.java" to "package net.minecraftforge.event.world; public class SleepLocationCheckEvent {}",
                    "net/minecraftforge/event/world/WorldEvent.java" to "package net.minecraftforge.event.world; public class WorldEvent { public static class Unload {} }",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.19.2"),
                dir.resolve("forge-1.19.2.jar"),
                mapOf(
                    "net/minecraft/client/multiplayer/chat/ChatListener.java" to "package net.minecraft.client.multiplayer.chat; public interface ChatListener {}",
                    "net/minecraft/network/chat/contents/TranslatableFormatException.java" to "package net.minecraft.network.chat.contents; public class TranslatableFormatException extends IllegalArgumentException {}",
                    "net/minecraft/world/level/levelgen/structure/structures/BuriedTreasurePieces.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class BuriedTreasurePieces {}",
                    "net/minecraft/world/level/levelgen/structure/structures/DesertPyramidPiece.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class DesertPyramidPiece {}",
                    "net/minecraft/world/level/levelgen/structure/structures/EndCityPieces.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class EndCityPieces {}",
                    "net/minecraft/world/level/levelgen/structure/structures/IglooPieces.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class IglooPieces {}",
                    "net/minecraft/world/level/levelgen/structure/structures/NetherFossilPieces.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class NetherFossilPieces {}",
                    "net/minecraft/world/level/levelgen/structure/structures/OceanMonumentPieces.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class OceanMonumentPieces {}",
                    "net/minecraft/world/level/levelgen/structure/structures/OceanRuinPieces.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class OceanRuinPieces {}",
                    "net/minecraft/world/level/levelgen/structure/structures/RuinedPortalPiece.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class RuinedPortalPiece {}",
                    "net/minecraft/world/level/levelgen/structure/structures/ShipwreckPieces.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class ShipwreckPieces {}",
                    "net/minecraft/world/level/levelgen/structure/structures/StrongholdPieces.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class StrongholdPieces {}",
                    "net/minecraft/world/level/levelgen/structure/structures/WoodlandMansionPieces.java" to "package net.minecraft.world.level.levelgen.structure.structures; public class WoodlandMansionPieces {}",
                    "net/minecraftforge/client/event/ClientPlayerNetworkEvent.java" to "package net.minecraftforge.client.event; public class ClientPlayerNetworkEvent { public static class LoggingIn {} public static class LoggingOut {} public static class Clone {} }",
                    "net/minecraftforge/client/event/RegisterColorHandlersEvent.java" to "package net.minecraftforge.client.event; public class RegisterColorHandlersEvent { public static class Block {} public static class Item {} }",
                    "net/minecraftforge/client/event/RenderHighlightEvent.java" to "package net.minecraftforge.client.event; public class RenderHighlightEvent { public static class Block {} public static class Entity {} }",
                    "net/minecraftforge/client/event/ViewportEvent.java" to "package net.minecraftforge.client.event; public class ViewportEvent { public static class ComputeCameraAngles {} public static class ComputeFogColor {} }",
                    "net/minecraftforge/client/event/InputEvent.java" to "package net.minecraftforge.client.event; public class InputEvent { public static class Key {} public static class MouseScrollingEvent {} }",
                    "net/minecraftforge/client/event/CustomizeGuiOverlayEvent.java" to "package net.minecraftforge.client.event; public class CustomizeGuiOverlayEvent { public static class BossEventProgress {} public static class Chat {} public static class DebugText {} }",
                    "net/minecraftforge/client/event/ScreenEvent.java" to "package net.minecraftforge.client.event; public class ScreenEvent { public static class Init {} public static class MouseButtonPressed {} }",
                    "net/minecraftforge/client/gui/widget/ScrollPanel.java" to "package net.minecraftforge.client.gui.widget; public abstract class ScrollPanel {}",
                    "net/minecraftforge/client/model/IDynamicBakedModel.java" to "package net.minecraftforge.client.model; public interface IDynamicBakedModel {}",
                    "net/minecraftforge/common/util/TransformationHelper.java" to "package net.minecraftforge.common.util; public class TransformationHelper {}",
                    "net/minecraftforge/event/entity/living/MobEffectEvent.java" to "package net.minecraftforge.event.entity.living; public class MobEffectEvent { public static class Expired {} public static class Remove {} }",
                    "net/minecraftforge/event/level/BlockEvent.java" to "package net.minecraftforge.event.level; public class BlockEvent { public static class BreakEvent {} }",
                    "net/minecraftforge/event/level/ChunkEvent.java" to "package net.minecraftforge.event.level; public class ChunkEvent { public static class Load {} }",
                    "net/minecraftforge/event/level/ChunkTicketLevelUpdatedEvent.java" to "package net.minecraftforge.event.level; public class ChunkTicketLevelUpdatedEvent {}",
                    "net/minecraftforge/event/level/ChunkWatchEvent.java" to "package net.minecraftforge.event.level; public class ChunkWatchEvent {}",
                    "net/minecraftforge/event/level/ExplosionEvent.java" to "package net.minecraftforge.event.level; public class ExplosionEvent { public static class Detonate {} }",
                    "net/minecraftforge/event/level/NoteBlockEvent.java" to "package net.minecraftforge.event.level; public class NoteBlockEvent {}",
                    "net/minecraftforge/event/level/SleepFinishedTimeEvent.java" to "package net.minecraftforge.event.level; public class SleepFinishedTimeEvent {}",
                    "net/minecraftforge/event/entity/player/SleepingLocationCheckEvent.java" to "package net.minecraftforge.event.entity.player; public class SleepingLocationCheckEvent {}",
                    "net/minecraftforge/event/level/LevelEvent.java" to "package net.minecraftforge.event.level; public class LevelEvent { public static class Unload {} }",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.18.2-to-forge-1.19.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.18.2"),
                PlatformCoordinate("forge", "1.19.2"),
            )
            val ctx = MigrationEngine.context(plan, allowExperimental = true)
            requireNotNull(SdkPair.resolve(lock, ctx))
        }

        private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
            val classesDir = srcRoot.resolve("classes").createDirectories()
            val javaFiles = sources.map { (rel, body) ->
                val p = srcRoot.resolve("src/$rel")
                p.parent.createDirectories()
                p.writeText(body)
                p
            }
            val javac = ToolProvider.getSystemJavaCompiler()
            val fm = javac.getStandardFileManager(null, null, null)
            val ok = javac.getTask(
                null,
                fm,
                null,
                listOf("-d", classesDir.toString()),
                null,
                fm.getJavaFileObjectsFromPaths(javaFiles),
            ).call()
            fm.close()
            assertTrue(ok, "Synthetic Forge 1.18.2/1.19.2 SDK stub compilation failed for $outJar")
            JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                        jar.write(Files.readAllBytes(cls))
                        jar.closeEntry()
                    }
                }
            }
            return outJar
        }

        private fun sha256(path: Path): String =
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                .joinToString("") { "%02x".format(it) }
    }
}
