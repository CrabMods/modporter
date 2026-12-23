"""Generate verified Forge 1.18.2 (Official) -> Forge 1.19.2 (Official/SRG) mapping tables from paired SDKs."""
from __future__ import annotations

import argparse
import gzip
from pathlib import Path
import re
import struct
import zipfile

PRIMITIVES = {
    "void": "V", "boolean": "Z", "byte": "B", "char": "C", "short": "S",
    "int": "I", "long": "J", "float": "F", "double": "D",
}

# Verified Forge 1.18.2 -> Forge 1.19.2 class moves/renames checked against target SDK classes.
CURATED_CLASS_RENAMES = {
    "net.minecraft.network.chat.BaseComponent": "net.minecraft.network.chat.MutableComponent",
    "net.minecraft.server.level.ServerLevel$EntityCallbacks": "net.minecraft.server.level.ServerLevel$EntityCallbacks",
    "net.minecraftforge.event.world.WorldEvent": "net.minecraftforge.event.level.LevelEvent",
    "net.minecraftforge.event.world.WorldEvent$Load": "net.minecraftforge.event.level.LevelEvent$Load",
    "net.minecraftforge.event.world.WorldEvent$Unload": "net.minecraftforge.event.level.LevelEvent$Unload",
    "net.minecraftforge.event.world.WorldEvent$Save": "net.minecraftforge.event.level.LevelEvent$Save",
    "net.minecraftforge.event.world.WorldEvent$CreateSpawnPosition": "net.minecraftforge.event.level.LevelEvent$CreateSpawnPosition",
    "net.minecraftforge.event.world.WorldEvent$PotentialSpawns": "net.minecraftforge.event.level.LevelEvent$PotentialSpawns",
    "net.minecraftforge.event.world.ChunkEvent": "net.minecraftforge.event.level.ChunkEvent",
    "net.minecraftforge.event.world.ChunkEvent$Load": "net.minecraftforge.event.level.ChunkEvent$Load",
    "net.minecraftforge.event.world.ChunkEvent$Unload": "net.minecraftforge.event.level.ChunkEvent$Unload",
    "net.minecraftforge.event.world.ChunkDataEvent": "net.minecraftforge.event.level.ChunkDataEvent",
    "net.minecraftforge.event.world.ChunkDataEvent$Load": "net.minecraftforge.event.level.ChunkDataEvent$Load",
    "net.minecraftforge.event.world.ChunkDataEvent$Save": "net.minecraftforge.event.level.ChunkDataEvent$Save",
    "net.minecraftforge.event.world.ChunkWatchEvent": "net.minecraftforge.event.level.ChunkWatchEvent",
    "net.minecraftforge.event.world.ChunkWatchEvent$Watch": "net.minecraftforge.event.level.ChunkWatchEvent$Watch",
    "net.minecraftforge.event.world.ChunkWatchEvent$UnWatch": "net.minecraftforge.event.level.ChunkWatchEvent$UnWatch",
    "net.minecraftforge.event.world.ChunkTicketLevelUpdatedEvent": "net.minecraftforge.event.level.ChunkTicketLevelUpdatedEvent",
    "net.minecraftforge.event.world.BlockEvent": "net.minecraftforge.event.level.BlockEvent",
    "net.minecraftforge.event.world.BlockEvent$BreakEvent": "net.minecraftforge.event.level.BlockEvent$BreakEvent",
    "net.minecraftforge.event.world.BlockEvent$EntityPlaceEvent": "net.minecraftforge.event.level.BlockEvent$EntityPlaceEvent",
    "net.minecraftforge.event.world.BlockEvent$EntityMultiPlaceEvent": "net.minecraftforge.event.level.BlockEvent$EntityMultiPlaceEvent",
    "net.minecraftforge.event.world.BlockEvent$FluidPlaceBlockEvent": "net.minecraftforge.event.level.BlockEvent$FluidPlaceBlockEvent",
    "net.minecraftforge.event.world.BlockEvent$CropGrowEvent": "net.minecraftforge.event.level.BlockEvent$CropGrowEvent",
    "net.minecraftforge.event.world.BlockEvent$CropGrowEvent$Pre": "net.minecraftforge.event.level.BlockEvent$CropGrowEvent$Pre",
    "net.minecraftforge.event.world.BlockEvent$CropGrowEvent$Post": "net.minecraftforge.event.level.BlockEvent$CropGrowEvent$Post",
    "net.minecraftforge.event.world.BlockEvent$FarmlandTrampleEvent": "net.minecraftforge.event.level.BlockEvent$FarmlandTrampleEvent",
    "net.minecraftforge.event.world.BlockEvent$PortalSpawnEvent": "net.minecraftforge.event.level.BlockEvent$PortalSpawnEvent",
    "net.minecraftforge.event.world.BlockEvent$NeighborNotifyEvent": "net.minecraftforge.event.level.BlockEvent$NeighborNotifyEvent",
    "net.minecraftforge.event.world.BlockEvent$BlockToolModificationEvent": "net.minecraftforge.event.level.BlockEvent$BlockToolModificationEvent",
    "net.minecraftforge.event.world.ExplosionEvent": "net.minecraftforge.event.level.ExplosionEvent",
    "net.minecraftforge.event.world.ExplosionEvent$Start": "net.minecraftforge.event.level.ExplosionEvent$Start",
    "net.minecraftforge.event.world.ExplosionEvent$Detonate": "net.minecraftforge.event.level.ExplosionEvent$Detonate",
    "net.minecraftforge.event.world.NoteBlockEvent": "net.minecraftforge.event.level.NoteBlockEvent",
    "net.minecraftforge.event.world.NoteBlockEvent$Play": "net.minecraftforge.event.level.NoteBlockEvent$Play",
    "net.minecraftforge.event.world.NoteBlockEvent$Change": "net.minecraftforge.event.level.NoteBlockEvent$Change",
    "net.minecraftforge.event.world.PistonEvent": "net.minecraftforge.event.level.PistonEvent",
    "net.minecraftforge.event.world.PistonEvent$Pre": "net.minecraftforge.event.level.PistonEvent$Pre",
    "net.minecraftforge.event.world.PistonEvent$Post": "net.minecraftforge.event.level.PistonEvent$Post",
    "net.minecraftforge.event.world.SaplingGrowTreeEvent": "net.minecraftforge.event.level.SaplingGrowTreeEvent",
    "net.minecraftforge.event.world.SleepFinishedTimeEvent": "net.minecraftforge.event.level.SleepFinishedTimeEvent",
    "net.minecraftforge.event.world.SleepLocationCheckEvent": "net.minecraftforge.event.entity.player.SleepingLocationCheckEvent",
    "net.minecraftforge.event.TickEvent$WorldTickEvent": "net.minecraftforge.event.TickEvent$LevelTickEvent",
    "net.minecraftforge.event.entity.EntityJoinWorldEvent": "net.minecraftforge.event.entity.EntityJoinLevelEvent",
    "net.minecraftforge.event.entity.EntityLeaveWorldEvent": "net.minecraftforge.event.entity.EntityLeaveLevelEvent",
    "net.minecraftforge.event.entity.living.LivingEvent$LivingUpdateEvent": "net.minecraftforge.event.entity.living.LivingEvent$LivingTickEvent",
    "net.minecraftforge.event.entity.living.PotionEvent$PotionAddedEvent": "net.minecraftforge.event.entity.living.MobEffectEvent$Added",
    "net.minecraftforge.event.entity.living.PotionEvent$PotionRemoveEvent": "net.minecraftforge.event.entity.living.MobEffectEvent$Remove",
    "net.minecraftforge.event.entity.living.PotionEvent$PotionExpiryEvent": "net.minecraftforge.event.entity.living.MobEffectEvent$Expired",
    "net.minecraftforge.event.entity.living.PotionEvent$PotionApplicableEvent": "net.minecraftforge.event.entity.living.MobEffectEvent$Applicable",
    "net.minecraftforge.event.entity.player.PlayerContainerEvent": "net.minecraftforge.event.entity.player.PlayerContainerEvent",
    "net.minecraftforge.event.RegistryEvent$MissingMappings": "net.minecraftforge.registries.MissingMappingsEvent",
    "net.minecraftforge.client.event.ColorHandlerEvent": "net.minecraftforge.client.event.RegisterColorHandlersEvent",
    "net.minecraftforge.client.event.ColorHandlerEvent$Block": "net.minecraftforge.client.event.RegisterColorHandlersEvent$Block",
    "net.minecraftforge.client.event.ColorHandlerEvent$Item": "net.minecraftforge.client.event.RegisterColorHandlersEvent$Item",
    "net.minecraftforge.client.event.ParticleFactoryRegisterEvent": "net.minecraftforge.client.event.RegisterParticleProvidersEvent",
    "net.minecraftforge.client.event.ClientPlayerNetworkEvent$LoggedInEvent": "net.minecraftforge.client.event.ClientPlayerNetworkEvent$LoggingIn",
    "net.minecraftforge.client.event.ClientPlayerNetworkEvent$LoggedOutEvent": "net.minecraftforge.client.event.ClientPlayerNetworkEvent$LoggingOut",
    "net.minecraftforge.client.event.ClientPlayerNetworkEvent$RespawnEvent": "net.minecraftforge.client.event.ClientPlayerNetworkEvent$Clone",
    "net.minecraftforge.client.event.RenderGameOverlayEvent": "net.minecraftforge.client.event.RenderGuiOverlayEvent",
    "net.minecraftforge.client.event.RenderGameOverlayEvent$Pre": "net.minecraftforge.client.event.RenderGuiOverlayEvent$Pre",
    "net.minecraftforge.client.event.RenderGameOverlayEvent$Post": "net.minecraftforge.client.event.RenderGuiOverlayEvent$Post",
    "net.minecraftforge.client.event.RenderGameOverlayEvent$Chat": "net.minecraftforge.client.event.CustomizeGuiOverlayEvent$Chat",
    "net.minecraftforge.client.event.RenderGameOverlayEvent$Text": "net.minecraftforge.client.event.CustomizeGuiOverlayEvent$DebugText",
    "net.minecraftforge.client.event.RenderGameOverlayEvent$BossInfo": "net.minecraftforge.client.event.CustomizeGuiOverlayEvent$BossEventProgress",
    "net.minecraftforge.client.event.RenderNameplateEvent": "net.minecraftforge.client.event.RenderNameTagEvent",
    "net.minecraftforge.client.event.EntityViewRenderEvent": "net.minecraftforge.client.event.ViewportEvent",
    "net.minecraftforge.client.event.EntityViewRenderEvent$CameraSetup": "net.minecraftforge.client.event.ViewportEvent$ComputeCameraAngles",
    "net.minecraftforge.client.event.EntityViewRenderEvent$FOVModifier": "net.minecraftforge.client.event.ViewportEvent$ComputeFov",
    "net.minecraftforge.client.event.EntityViewRenderEvent$FogColors": "net.minecraftforge.client.event.ViewportEvent$ComputeFogColor",
    "net.minecraftforge.client.event.EntityViewRenderEvent$RenderFogEvent": "net.minecraftforge.client.event.ViewportEvent$RenderFog",
    "net.minecraftforge.client.event.DrawSelectionEvent": "net.minecraftforge.client.event.RenderHighlightEvent",
    "net.minecraftforge.client.event.DrawSelectionEvent$HighlightBlock": "net.minecraftforge.client.event.RenderHighlightEvent$Block",
    "net.minecraftforge.client.event.DrawSelectionEvent$HighlightEntity": "net.minecraftforge.client.event.RenderHighlightEvent$Entity",
    "net.minecraftforge.client.event.InputEvent$KeyInputEvent": "net.minecraftforge.client.event.InputEvent$Key",
    "net.minecraftforge.client.event.InputEvent$RawMouseEvent": "net.minecraftforge.client.event.InputEvent$MouseButton$Pre",
    "net.minecraftforge.client.event.InputEvent$MouseInputEvent": "net.minecraftforge.client.event.InputEvent$MouseButton$Post",
    "net.minecraftforge.client.event.InputEvent$MouseScrollEvent": "net.minecraftforge.client.event.InputEvent$MouseScrollingEvent",
    "net.minecraftforge.client.event.ScreenEvent$DrawScreenEvent": "net.minecraftforge.client.event.ScreenEvent$Render",
    "net.minecraftforge.client.event.ScreenEvent$DrawScreenEvent$Pre": "net.minecraftforge.client.event.ScreenEvent$Render$Pre",
    "net.minecraftforge.client.event.ScreenEvent$DrawScreenEvent$Post": "net.minecraftforge.client.event.ScreenEvent$Render$Post",
    "net.minecraftforge.client.event.ScreenEvent$InitScreenEvent": "net.minecraftforge.client.event.ScreenEvent$Init",
    "net.minecraftforge.client.event.ScreenEvent$InitScreenEvent$Pre": "net.minecraftforge.client.event.ScreenEvent$Init$Pre",
    "net.minecraftforge.client.event.ScreenEvent$InitScreenEvent$Post": "net.minecraftforge.client.event.ScreenEvent$Init$Post",
    "net.minecraftforge.client.event.ScreenEvent$MouseClickedEvent": "net.minecraftforge.client.event.ScreenEvent$MouseButtonPressed",
    "net.minecraftforge.client.event.ScreenEvent$MouseClickedEvent$Pre": "net.minecraftforge.client.event.ScreenEvent$MouseButtonPressed$Pre",
    "net.minecraftforge.client.event.ScreenEvent$MouseClickedEvent$Post": "net.minecraftforge.client.event.ScreenEvent$MouseButtonPressed$Post",
    "net.minecraftforge.client.event.ScreenEvent$MouseReleasedEvent": "net.minecraftforge.client.event.ScreenEvent$MouseButtonReleased",
    "net.minecraftforge.client.event.ScreenEvent$MouseReleasedEvent$Pre": "net.minecraftforge.client.event.ScreenEvent$MouseButtonReleased$Pre",
    "net.minecraftforge.client.event.ScreenEvent$MouseReleasedEvent$Post": "net.minecraftforge.client.event.ScreenEvent$MouseButtonReleased$Post",
    "net.minecraftforge.client.event.ScreenEvent$MouseDragEvent": "net.minecraftforge.client.event.ScreenEvent$MouseDragged",
    "net.minecraftforge.client.event.ScreenEvent$MouseDragEvent$Pre": "net.minecraftforge.client.event.ScreenEvent$MouseDragged$Pre",
    "net.minecraftforge.client.event.ScreenEvent$MouseDragEvent$Post": "net.minecraftforge.client.event.ScreenEvent$MouseDragged$Post",
    "net.minecraftforge.client.event.ScreenEvent$MouseScrollEvent": "net.minecraftforge.client.event.ScreenEvent$MouseScrolled",
    "net.minecraftforge.client.event.ScreenEvent$MouseScrollEvent$Pre": "net.minecraftforge.client.event.ScreenEvent$MouseScrolled$Pre",
    "net.minecraftforge.client.event.ScreenEvent$MouseScrollEvent$Post": "net.minecraftforge.client.event.ScreenEvent$MouseScrolled$Post",
    "net.minecraftforge.client.event.ScreenEvent$KeyboardKeyPressedEvent": "net.minecraftforge.client.event.ScreenEvent$KeyPressed",
    "net.minecraftforge.client.event.ScreenEvent$KeyboardKeyPressedEvent$Pre": "net.minecraftforge.client.event.ScreenEvent$KeyPressed$Pre",
    "net.minecraftforge.client.event.ScreenEvent$KeyboardKeyPressedEvent$Post": "net.minecraftforge.client.event.ScreenEvent$KeyPressed$Post",
    "net.minecraftforge.client.event.ScreenEvent$KeyboardKeyReleasedEvent": "net.minecraftforge.client.event.ScreenEvent$KeyReleased",
    "net.minecraftforge.client.event.ScreenEvent$KeyboardKeyReleasedEvent$Pre": "net.minecraftforge.client.event.ScreenEvent$KeyReleased$Pre",
    "net.minecraftforge.client.event.ScreenEvent$KeyboardKeyReleasedEvent$Post": "net.minecraftforge.client.event.ScreenEvent$KeyReleased$Post",
    "net.minecraftforge.client.event.ScreenEvent$KeyboardCharTypedEvent": "net.minecraftforge.client.event.ScreenEvent$CharacterTyped",
    "net.minecraftforge.client.event.ScreenEvent$KeyboardCharTypedEvent$Pre": "net.minecraftforge.client.event.ScreenEvent$CharacterTyped$Pre",
    "net.minecraftforge.client.event.ScreenEvent$KeyboardCharTypedEvent$Post": "net.minecraftforge.client.event.ScreenEvent$CharacterTyped$Post",
    "net.minecraftforge.client.event.FOVModifierEvent": "net.minecraftforge.client.event.ComputeFovModifierEvent",
    "net.minecraftforge.client.event.EntityRenderersEvent$RegisterRenderers": "net.minecraftforge.client.event.EntityRenderersEvent$RegisterRenderers",
    "net.minecraftforge.client.IItemRenderProperties": "net.minecraftforge.client.extensions.common.IClientItemExtensions",
    "net.minecraftforge.client.RenderProperties": "net.minecraftforge.client.extensions.common.IClientItemExtensions",
    "net.minecraftforge.client.model.data.IModelData": "net.minecraftforge.client.model.data.ModelData",
    "net.minecraftforge.client.model.data.ModelDataMap": "net.minecraftforge.client.model.data.ModelData",
    "net.minecraftforge.client.model.data.EmptyModelData": "net.minecraftforge.client.model.data.ModelData",
    "net.minecraftforge.client.model.ForgeModelDataManager": "net.minecraftforge.client.model.data.ModelDataManager",
    "net.minecraftforge.client.model.data.ModelProperty": "net.minecraftforge.client.model.data.ModelProperty",
    "net.minecraftforge.client.model.pipeline.QuadBakingVertexConsumer": "net.minecraftforge.client.model.pipeline.QuadBakingVertexConsumer",
    "net.minecraftforge.fluids.FluidAttributes": "net.minecraftforge.fluids.FluidType",
    "net.minecraftforge.common.data.ForgeBiomeTagsProvider": "net.minecraftforge.common.data.ForgeBiomeTagsProvider",
    "net.minecraftforge.server.permission.events.PermissionGatherEvent": "net.minecraftforge.server.permission.events.PermissionGatherEvent",
    "net.minecraft.world.level.levelgen.structure.StructurePiece": "net.minecraft.world.level.levelgen.structure.StructurePiece",
    "net.minecraft.world.level.levelgen.feature.StructureFeature": "net.minecraft.world.level.levelgen.structure.Structure",
    "net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature": "net.minecraft.world.level.levelgen.structure.Structure",
    "net.minecraft.world.level.biome.Biome$BiomeCategory": "net.minecraft.tags.BiomeTags",
}

CURATED_FIELD_RENAMES = [
    ("net.minecraftforge.registries.ForgeRegistries", "ENTITIES", "ENTITY_TYPES"),
    ("net.minecraftforge.registries.ForgeRegistries", "BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES"),
    ("net.minecraftforge.registries.ForgeRegistries", "CONTAINERS", "MENU_TYPES"),
    ("net.minecraftforge.registries.ForgeRegistries", "PROFESSIONS", "VILLAGER_PROFESSIONS"),
    ("net.minecraftforge.registries.ForgeRegistries", "WORLD_CARVERS", "WORLD_CARVERS"),
    ("net.minecraftforge.registries.ForgeRegistries", "FEATURES", "FEATURES"),
    ("net.minecraftforge.registries.ForgeRegistries$Keys", "ENTITIES", "ENTITY_TYPES"),
    ("net.minecraftforge.registries.ForgeRegistries$Keys", "BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES"),
    ("net.minecraftforge.registries.ForgeRegistries$Keys", "CONTAINERS", "MENU_TYPES"),
    ("net.minecraftforge.registries.ForgeRegistries$Keys", "PROFESSIONS", "VILLAGER_PROFESSIONS"),
]

# (target_1192_owner, old_method_name, arity, new_method_name)
CURATED_METHOD_RENAMES = [
    ("net.minecraftforge.event.entity.EntityEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.entity.EntityJoinLevelEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.entity.EntityLeaveLevelEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.level.LevelEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.level.BlockEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.level.ChunkEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.level.ExplosionEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.level.NoteBlockEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.level.PistonEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.level.SaplingGrowTreeEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.level.SleepFinishedTimeEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.entity.player.BonemealEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.entity.player.FillBucketEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.entity.player.PlayerInteractEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.entity.player.PlayerEvent", "getPlayer", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingDeathEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingHurtEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingAttackEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingHealEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingFallEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingKnockBackEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingDropsEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingExperienceDropEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingSpawnEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.LivingSpawnEvent", "getWorld", 0, "getLevel"),
    ("net.minecraftforge.event.entity.living.MobEffectEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.living.PotionColorCalculationEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.item.ItemEvent", "getEntityItem", 0, "getEntity"),
    ("net.minecraftforge.event.entity.player.EntityItemPickupEvent", "getPlayer", 0, "getEntity"),
    ("net.minecraftforge.event.entity.player.PlayerXpEvent", "getPlayer", 0, "getEntity"),
    ("net.minecraftforge.event.entity.player.AnvilRepairEvent", "getEntityLiving", 0, "getEntity"),
    ("net.minecraftforge.event.entity.player.AnvilRepairEvent", "getPlayer", 0, "getEntity"),
    ("net.minecraftforge.event.entity.player.ItemTooltipEvent", "getPlayer", 0, "getEntity"),
    ("net.minecraftforge.common.extensions.IForgeItem", "getContainerItem", 1, "getCraftingRemainingItem"),
    ("net.minecraftforge.common.extensions.IForgeItem", "hasContainerItem", 1, "hasCraftingRemainingItem"),
    ("net.minecraftforge.common.extensions.IForgeItemStack", "getContainerItem", 0, "getCraftingRemainingItem"),
    ("net.minecraftforge.common.extensions.IForgeItemStack", "hasContainerItem", 0, "hasCraftingRemainingItem"),
    ("net.minecraft.world.item.Item", "getCraftingRemainingItem", 0, "getCraftingRemainingItem"),
    ("net.minecraft.world.item.Item", "getContainerItem", 0, "getCraftingRemainingItem"),
    ("net.minecraft.world.item.Item", "hasContainerItem", 0, "hasCraftingRemainingItem"),
    ("net.minecraftforge.network.NetworkHooks", "openGui", 2, "openScreen"),
    ("net.minecraftforge.network.NetworkHooks", "openGui", 3, "openScreen"),
    ("net.minecraftforge.client.gui.OverlayRegistry", "registerOverlayAbove", 3, "registerAbove"),
    ("net.minecraftforge.client.gui.OverlayRegistry", "registerOverlayBelow", 3, "registerBelow"),
    ("net.minecraftforge.client.gui.OverlayRegistry", "registerOverlayTop", 2, "registerAboveAll"),
    ("net.minecraft.world.level.block.state.BlockBehaviour", "getExpDrop", 5, "getExpDrop"),
]


def _read_cp_entry(buf: memoryview, pos: int, tag: int):
    if tag == 1:
        length = struct.unpack_from(">H", buf, pos)[0]
        raw = bytes(buf[pos + 2 : pos + 2 + length]).decode("utf-8", errors="replace")
        return pos + 2 + length, raw
    if tag in (3, 4):
        return pos + 4, None
    if tag in (5, 6):
        return pos + 8, None
    if tag in (7, 8, 16, 19, 20):
        idx = struct.unpack_from(">H", buf, pos)[0]
        return pos + 2, idx
    if tag in (9, 10, 11, 12, 17, 18):
        return pos + 4, None
    if tag == 15:
        return pos + 3, None
    raise ValueError(f"Unknown constant pool tag {tag} at {pos}")


def index_sdk_jar(jar_path: Path):
    classes: set[str] = set()
    fields: dict[str, set[str]] = {}
    methods: dict[str, set[tuple[str, str]]] = {}
    with zipfile.ZipFile(jar_path) as zf:
        for info in zf.infolist():
            if not info.filename.endswith(".class"):
                continue
            data = zf.read(info.filename)
            buf = memoryview(data)
            if len(buf) < 12 or struct.unpack_from(">I", buf, 0)[0] != 0xCAFEBABE:
                continue
            cp_count = struct.unpack_from(">H", buf, 8)[0]
            cp: list[object] = [None] * cp_count
            pos = 10
            idx = 1
            while idx < cp_count:
                tag = buf[pos]
                pos += 1
                pos, val = _read_cp_entry(buf, pos, tag)
                cp[idx] = val
                idx += 2 if tag in (5, 6) else 1

            this_idx = struct.unpack_from(">H", buf, pos + 2)[0]
            class_internal = cp[cp[this_idx]] if isinstance(cp[this_idx], int) else info.filename[:-6]
            class_fqn = str(class_internal).replace("/", ".")
            classes.add(class_fqn)

            iface_count = struct.unpack_from(">H", buf, pos + 6)[0]
            pos += 8 + iface_count * 2

            def skip_attributes(p: int) -> int:
                attr_count = struct.unpack_from(">H", buf, p)[0]
                p += 2
                for _ in range(attr_count):
                    attr_len = struct.unpack_from(">I", buf, p + 2)[0]
                    p += 6 + attr_len
                return p

            f_count = struct.unpack_from(">H", buf, pos)[0]
            pos += 2
            cls_fields = fields.setdefault(class_fqn, set())
            for _ in range(f_count):
                name_idx, _desc_idx = struct.unpack_from(">HH", buf, pos + 2)
                cls_fields.add(str(cp[name_idx]))
                pos = skip_attributes(pos + 6)

            m_count = struct.unpack_from(">H", buf, pos)[0]
            pos += 2
            cls_methods = methods.setdefault(class_fqn, set())
            for _ in range(m_count):
                name_idx, desc_idx = struct.unpack_from(">HH", buf, pos + 2)
                cls_methods.add((str(cp[name_idx]), str(cp[desc_idx])))
                pos = skip_attributes(pos + 6)
    return classes, fields, methods


def descriptor_arity(desc: str) -> int:
    if not desc.startswith("(") or ")" not in desc:
        return 0
    params = desc[1 : desc.index(")")]
    count = 0
    i = 0
    while i < len(params):
        ch = params[i]
        if ch == "[":
            i += 1
            continue
        if ch == "L":
            i = params.index(";", i) + 1
            count += 1
        else:
            i += 1
            count += 1
    return count


def parse_srg_to_official_1192(path: Path):
    """Parse either SRG (CL:/FD:/MD:) or TSRG2 output.srg into (rows, field_srg, method_srg)."""
    srg_rows: list[tuple[str, str, str, str, str]] = []
    field_srg: dict[tuple[str, str], str] = {}
    method_srg: dict[tuple[str, str, str], str] = {}
    cur_moj: str | None = None
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("tsrg2"):
            continue
        if line.startswith("FD: "):
            parts = line.split()
            if len(parts) >= 3:
                left, right = parts[1], parts[2]
                srg = left.rsplit("/", 1)[-1]
                owner, moj = right.rsplit("/", 1)
                owner_fqn = owner.replace("/", ".")
                if srg != moj:
                    srg_rows.append(("F", owner_fqn, moj, "", srg))
                    field_srg[(owner_fqn, moj)] = srg
            continue
        if line.startswith("MD: "):
            parts = line.split()
            if len(parts) >= 5:
                srg_full, _srg_desc, moj_full, moj_desc = parts[1], parts[2], parts[3], parts[4]
                srg = srg_full.rsplit("/", 1)[-1]
                owner, moj = moj_full.rsplit("/", 1)
                owner_fqn = owner.replace("/", ".")
                if srg != moj and not moj.startswith("<"):
                    srg_rows.append(("M", owner_fqn, moj, moj_desc, srg))
                    method_srg[(owner_fqn, moj, moj_desc)] = srg
            continue
        if line.startswith("CL: ") or line.startswith("PK: "):
            continue
        if not line.startswith("\t"):
            parts = line.split()
            if len(parts) >= 2:
                cur_moj = parts[1].replace("/", ".")
            continue
        if cur_moj is None or line.startswith("\t\t"):
            continue
        parts = line.strip().split()
        if len(parts) == 2:
            srg, moj = parts
            if srg != moj:
                srg_rows.append(("F", cur_moj, moj, "", srg))
                field_srg[(cur_moj, moj)] = srg
        elif len(parts) == 3:
            srg, desc, moj = parts
            if srg != moj and not moj.startswith("<"):
                srg_rows.append(("M", cur_moj, moj, desc, srg))
                method_srg[(cur_moj, moj, desc)] = srg
    return srg_rows, field_srg, method_srg


def _same_domain_move(old_cls: str, new_cls: str) -> bool:
    if old_cls == "net.minecraft.tags.Tag" and new_cls == "net.minecraft.nbt.Tag":
        return False
    old_pkg = old_cls.rsplit(".", 1)[0].split(".")
    new_pkg = new_cls.rsplit(".", 1)[0].split(".")
    common = 0
    for a, b in zip(old_pkg, new_pkg):
        if a != b:
            break
        common += 1
    if common >= 3:
        return True
    return common >= 2 and old_pkg[0] == "net" and old_pkg[1] == "minecraftforge"


def generate(
    *,
    sdk_1182_jar: Path,
    sdk_1192_jar: Path,
    srg_official_1192: Path,
    out_dir: Path,
) -> dict[str, int]:
    out_dir.mkdir(parents=True, exist_ok=True)
    src_classes, src_fields, src_methods = index_sdk_jar(sdk_1182_jar)
    dst_classes, dst_fields, dst_methods = index_sdk_jar(sdk_1192_jar)
    srg_rows_1192, field_srg_1192, method_srg_1192 = parse_srg_to_official_1192(srg_official_1192)

    by_simple_1192: dict[str, list[str]] = {}
    for cls in dst_classes:
        by_simple_1192.setdefault(cls.split(".")[-1], []).append(cls)

    class_renames: dict[str, str] = {}
    for old_cls, new_cls in CURATED_CLASS_RENAMES.items():
        if old_cls != new_cls and new_cls in dst_classes:
            class_renames[old_cls] = new_cls

    # Auto-detect unambiguous package moves across identical simple class names inside net.minecraft/net.minecraftforge
    for old_cls in sorted(src_classes):
        if old_cls in dst_classes or old_cls in class_renames:
            continue
        if not (old_cls.startswith("net.minecraft.") or old_cls.startswith("net.minecraftforge.")):
            continue
        if "$" in old_cls and re.search(r"\$\d+$", old_cls):
            continue
        simple = old_cls.split(".")[-1]
        cands = [
            c for c in by_simple_1192.get(simple, [])
            if (c.startswith("net.minecraft.") or c.startswith("net.minecraftforge.")) and _same_domain_move(old_cls, c)
        ]
        if len(cands) == 1:
            class_renames[old_cls] = cands[0]

    field_rows: set[tuple[str, str, str, str]] = set()
    for owner, old_f, new_f in CURATED_FIELD_RENAMES:
        if owner in dst_classes and new_f in dst_fields.get(owner, set()) and old_f != new_f:
            new_srg = field_srg_1192.get((owner, new_f), "")
            field_rows.add((owner, old_f, new_f, new_srg))

    method_rows: set[tuple[str, str, str, str, str, str]] = set()
    for owner, old_m, arity, new_m in CURATED_METHOD_RENAMES:
        if owner not in dst_classes:
            continue
        matches = [(n, d) for (n, d) in dst_methods.get(owner, set()) if n == new_m and descriptor_arity(d) == arity]
        if not matches and new_m == old_m:
            continue
        for _n, desc in matches:
            new_srg = method_srg_1192.get((owner, new_m, desc), "")
            method_rows.add((owner, old_m, str(arity), new_m, desc, new_srg))

    class_lines = [f"{k}\t{v}\n" for k, v in sorted(class_renames.items())]
    (out_dir / "class-renames.tsv").write_text("".join(class_lines), encoding="utf-8", newline="\n")

    with gzip.open(out_dir / "field-renames.tsv.gz", "wt", encoding="utf-8", newline="\n") as fh:
        for row in sorted(field_rows):
            fh.write("\t".join(row) + "\n")

    with gzip.open(out_dir / "method-renames.tsv.gz", "wt", encoding="utf-8", newline="\n") as fh:
        for row in sorted(method_rows):
            fh.write("\t".join(row) + "\n")

    verified_srg_rows = [
        row for row in sorted(set(srg_rows_1192))
        if (row[0] == "F" and row[2] in dst_fields.get(row[1], set()))
        or (row[0] == "M" and (row[2], row[3]) in dst_methods.get(row[1], set()))
    ]
    with gzip.open(out_dir / "srg-1192.tsv.gz", "wt", encoding="utf-8", newline="\n") as fh:
        for row in verified_srg_rows:
            fh.write("\t".join(row) + "\n")

    return {
        "src_classes": len(src_classes),
        "dst_classes": len(dst_classes),
        "class_renames": len(class_lines),
        "field_renames": len(field_rows),
        "method_renames": len(method_rows),
        "srg_1192_rows": len(verified_srg_rows),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk-1182-jar", type=Path, required=True)
    parser.add_argument("--sdk-1192-jar", type=Path, required=True)
    parser.add_argument("--srg-official-1192", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, required=True)
    args = parser.parse_args()
    stats = generate(
        sdk_1182_jar=args.sdk_1182_jar,
        sdk_1192_jar=args.sdk_1192_jar,
        srg_official_1192=args.srg_official_1192,
        out_dir=args.out_dir,
    )
    for k, v in stats.items():
        print(f"{k}={v}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
