package com.modporter.rules.forge1122to1165

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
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

/**
 * Expanded synthetic-SDK positive and negative contract suite for declarative rule contracts
 * under `docs/rules/contracts/` on `forge-1.12.2-to-forge-1.16.5`.
 *
 * Keeps all compiled SDK JARs under a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles do not break Windows cleanup.
 */
class Forge1122To1165ExpandedRuleContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `class-renames table binds all 95 expanded Forge and Minecraft 1_12_2 to 1_16_5 contracts`() {
        val renames = Forge1122TypeAndMemberMap.fqnRenames
        val expected = mapOf(
            // Forge loader, events, lifecycle, network, fluids
            "net.minecraftforge.fml.common.eventhandler.EventPriority" to "net.minecraftforge.eventbus.api.EventPriority",
            "net.minecraftforge.fml.common.eventhandler.Cancelable" to "net.minecraftforge.eventbus.api.Cancelable",
            "net.minecraftforge.fml.common.eventhandler.IEventListener" to "net.minecraftforge.eventbus.api.IEventListener",
            "net.minecraftforge.fml.common.gameevent.TickEvent" to "net.minecraftforge.event.TickEvent",
            "net.minecraftforge.fml.common.gameevent.PlayerEvent" to "net.minecraftforge.event.entity.player.PlayerEvent",
            "net.minecraftforge.fml.common.gameevent.InputEvent" to "net.minecraftforge.client.event.InputEvent",
            "net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder" to "net.minecraftforge.registries.ObjectHolder",
            "net.minecraftforge.fml.common.event.FMLLoadCompleteEvent" to "net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent",
            "net.minecraftforge.fml.common.event.FMLServerAboutToStartEvent" to "net.minecraftforge.fml.event.server.FMLServerAboutToStartEvent",
            "net.minecraftforge.fml.common.event.FMLServerStartingEvent" to "net.minecraftforge.fml.event.server.FMLServerStartingEvent",
            "net.minecraftforge.fml.common.event.FMLServerStartedEvent" to "net.minecraftforge.fml.event.server.FMLServerStartedEvent",
            "net.minecraftforge.fml.common.event.FMLServerStoppingEvent" to "net.minecraftforge.fml.event.server.FMLServerStoppingEvent",
            "net.minecraftforge.fml.common.event.FMLServerStoppedEvent" to "net.minecraftforge.fml.event.server.FMLServerStoppedEvent",
            "net.minecraftforge.fml.common.ModContainer" to "net.minecraftforge.fml.ModContainer",
            "net.minecraftforge.fml.common.network.NetworkRegistry" to "net.minecraftforge.fml.network.NetworkRegistry",
            "net.minecraftforge.fml.common.network.simpleimpl.MessageContext" to "net.minecraftforge.fml.network.NetworkEvent.Context",
            "net.minecraftforge.client.model.ModelBakeEvent" to "net.minecraftforge.client.event.ModelBakeEvent",
            "net.minecraftforge.client.event.DrawBlockHighlightEvent" to "net.minecraftforge.client.event.DrawHighlightEvent",
            "net.minecraftforge.common.IShearable" to "net.minecraftforge.common.IForgeShearable",
            "net.minecraftforge.fluids.FluidTank" to "net.minecraftforge.fluids.capability.templates.FluidTank",
            // Blocks, states, properties, tile entities
            "net.minecraft.block.state.BlockStateContainer" to "net.minecraft.state.StateContainer",
            "net.minecraft.block.BlockHorizontal" to "net.minecraft.block.HorizontalBlock",
            "net.minecraft.block.BlockDirectional" to "net.minecraft.block.DirectionalBlock",
            "net.minecraft.block.BlockSlab" to "net.minecraft.block.SlabBlock",
            "net.minecraft.block.BlockStairs" to "net.minecraft.block.StairsBlock",
            "net.minecraft.block.BlockFence" to "net.minecraft.block.FenceBlock",
            "net.minecraft.block.BlockWall" to "net.minecraft.block.WallBlock",
            "net.minecraft.block.BlockDoor" to "net.minecraft.block.DoorBlock",
            "net.minecraft.block.BlockTrapDoor" to "net.minecraft.block.TrapDoorBlock",
            "net.minecraft.block.BlockBush" to "net.minecraft.block.BushBlock",
            "net.minecraft.block.BlockCrops" to "net.minecraft.block.CropsBlock",
            "net.minecraft.block.BlockLeaves" to "net.minecraft.block.LeavesBlock",
            "net.minecraft.block.BlockChest" to "net.minecraft.block.ChestBlock",
            "net.minecraft.block.BlockFurnace" to "net.minecraft.block.FurnaceBlock",
            "net.minecraft.block.BlockDispenser" to "net.minecraft.block.DispenserBlock",
            "net.minecraft.block.BlockFalling" to "net.minecraft.block.FallingBlock",
            "net.minecraft.block.properties.IProperty" to "net.minecraft.state.Property",
            "net.minecraft.block.properties.PropertyBool" to "net.minecraft.state.BooleanProperty",
            "net.minecraft.block.properties.PropertyInteger" to "net.minecraft.state.IntegerProperty",
            "net.minecraft.block.properties.PropertyEnum" to "net.minecraft.state.EnumProperty",
            "net.minecraft.block.properties.PropertyDirection" to "net.minecraft.state.DirectionProperty",
            "net.minecraft.tileentity.TileEntityChest" to "net.minecraft.tileentity.ChestTileEntity",
            "net.minecraft.tileentity.TileEntityFurnace" to "net.minecraft.tileentity.FurnaceTileEntity",
            "net.minecraft.tileentity.TileEntityHopper" to "net.minecraft.tileentity.HopperTileEntity",
            "net.minecraft.util.ITickable" to "net.minecraft.tileentity.ITickableTileEntity",
            // Items, tools, armor, enums, math, text, network, NBT, loot
            "net.minecraft.item.Item.ToolMaterial" to "net.minecraft.item.ItemTier",
            "net.minecraft.item.ItemArmor.ArmorMaterial" to "net.minecraft.item.ArmorMaterial",
            "net.minecraft.item.ItemSword" to "net.minecraft.item.SwordItem",
            "net.minecraft.item.ItemPickaxe" to "net.minecraft.item.PickaxeItem",
            "net.minecraft.item.ItemAxe" to "net.minecraft.item.AxeItem",
            "net.minecraft.item.ItemSpade" to "net.minecraft.item.ShovelItem",
            "net.minecraft.item.ItemHoe" to "net.minecraft.item.HoeItem",
            "net.minecraft.item.ItemArmor" to "net.minecraft.item.ArmorItem",
            "net.minecraft.item.ItemBow" to "net.minecraft.item.BowItem",
            "net.minecraft.item.ItemBucket" to "net.minecraft.item.BucketItem",
            "net.minecraft.item.ItemShield" to "net.minecraft.item.ShieldItem",
            "net.minecraft.inventory.EntityEquipmentSlot" to "net.minecraft.inventory.EquipmentSlotType",
            "net.minecraft.item.EnumAction" to "net.minecraft.item.UseAction",
            "net.minecraft.item.EnumDyeColor" to "net.minecraft.item.DyeColor",
            "net.minecraft.util.BlockRenderLayer" to "net.minecraft.client.renderer.RenderType",
            "net.minecraft.util.EnumParticleTypes" to "net.minecraft.particles.ParticleTypes",
            "net.minecraft.util.math.Vec3d" to "net.minecraft.util.math.vector.Vector3d",
            "net.minecraft.util.math.Vec3i" to "net.minecraft.util.math.vector.Vector3i",
            "net.minecraft.util.text.TextComponentString" to "net.minecraft.util.text.StringTextComponent",
            "net.minecraft.util.text.TextComponentTranslation" to "net.minecraft.util.text.TranslationTextComponent",
            "net.minecraft.network.Packet" to "net.minecraft.network.IPacket",
            "net.minecraft.network.NetHandlerPlayServer" to "net.minecraft.network.play.ServerPlayNetHandler",
            "net.minecraft.client.network.NetHandlerPlayClient" to "net.minecraft.client.network.play.ClientPlayNetHandler",
            "net.minecraft.nbt.NBTTagString" to "net.minecraft.nbt.StringNBT",
            "net.minecraft.nbt.NBTTagInt" to "net.minecraft.nbt.IntNBT",
            "net.minecraft.nbt.NBTBase" to "net.minecraft.nbt.INBT",
            "net.minecraft.world.storage.loot.LootPool" to "net.minecraft.loot.LootPool",
            "net.minecraft.world.storage.loot.LootTable" to "net.minecraft.loot.LootTable",
            // Entities, AI, inventory, GUI, rendering, init
            "net.minecraft.entity.EntityLiving" to "net.minecraft.entity.MobEntity",
            "net.minecraft.entity.EntityCreature" to "net.minecraft.entity.CreatureEntity",
            "net.minecraft.entity.player.EntityPlayerMP" to "net.minecraft.entity.player.ServerPlayerEntity",
            "net.minecraft.client.entity.EntityPlayerSP" to "net.minecraft.client.entity.player.ClientPlayerEntity",
            "net.minecraft.entity.ai.EntityAIBase" to "net.minecraft.entity.ai.goal.Goal",
            "net.minecraft.entity.ai.EntityAITasks" to "net.minecraft.entity.ai.goal.GoalSelector",
            "net.minecraft.pathfinding.PathNavigate" to "net.minecraft.pathfinding.PathNavigator",
            "net.minecraft.entity.player.InventoryPlayer" to "net.minecraft.entity.player.PlayerInventory",
            "net.minecraft.inventory.Slot" to "net.minecraft.inventory.container.Slot",
            "net.minecraft.client.gui.inventory.GuiContainer" to "net.minecraft.client.gui.screen.inventory.ContainerScreen",
            "net.minecraft.client.gui.GuiButton" to "net.minecraft.client.gui.widget.button.Button",
            "net.minecraft.client.gui.GuiTextField" to "net.minecraft.client.gui.widget.TextFieldWidget",
            "net.minecraft.client.renderer.RenderGlobal" to "net.minecraft.client.renderer.WorldRenderer",
            "net.minecraft.client.renderer.EntityRenderer" to "net.minecraft.client.renderer.GameRenderer",
            "net.minecraft.client.renderer.texture.TextureMap" to "net.minecraft.client.renderer.texture.AtlasTexture",
            "net.minecraft.client.renderer.entity.Render" to "net.minecraft.client.renderer.entity.EntityRenderer",
            "net.minecraft.client.model.ModelBase" to "net.minecraft.client.renderer.entity.model.EntityModel",
            "net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer" to "net.minecraft.client.renderer.tileentity.TileEntityRenderer",
            "net.minecraft.potion.Potion" to "net.minecraft.potion.Effect",
            "net.minecraft.init.Blocks" to "net.minecraft.block.Blocks",
            "net.minecraft.init.Items" to "net.minecraft.item.Items",
            "net.minecraft.init.MobEffects" to "net.minecraft.potion.Effects",
        )
        assertEquals(95, expected.size)
        for ((from, to) in expected) {
            assertEquals(to, renames[from], "Expected exact 1.12.2 -> 1.16.5 rename for $from")
        }
    }

    @Test
    fun `rewrites expanded 1_12_2 Forge, block, item, NBT, entity, AI, GUI, and rendering contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("expanded-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/expanded").createDirectories()

        val forgeBlocksFile = pkg.resolve("ForgeAndBlocksContracts.java")
        forgeBlocksFile.writeText(
            """
            package com.example.expanded;

            import net.minecraft.block.BlockBush;
            import net.minecraft.block.BlockChest;
            import net.minecraft.block.BlockCrops;
            import net.minecraft.block.BlockDirectional;
            import net.minecraft.block.BlockDispenser;
            import net.minecraft.block.BlockDoor;
            import net.minecraft.block.BlockFalling;
            import net.minecraft.block.BlockFence;
            import net.minecraft.block.BlockFurnace;
            import net.minecraft.block.BlockHorizontal;
            import net.minecraft.block.BlockLeaves;
            import net.minecraft.block.BlockSlab;
            import net.minecraft.block.BlockStairs;
            import net.minecraft.block.BlockTrapDoor;
            import net.minecraft.block.BlockWall;
            import net.minecraft.block.properties.IProperty;
            import net.minecraft.block.properties.PropertyBool;
            import net.minecraft.block.properties.PropertyDirection;
            import net.minecraft.block.properties.PropertyEnum;
            import net.minecraft.block.properties.PropertyInteger;
            import net.minecraft.block.state.BlockStateContainer;
            import net.minecraft.tileentity.TileEntityChest;
            import net.minecraft.tileentity.TileEntityFurnace;
            import net.minecraft.tileentity.TileEntityHopper;
            import net.minecraft.util.ITickable;
            import net.minecraftforge.client.event.DrawBlockHighlightEvent;
            import net.minecraftforge.client.model.ModelBakeEvent;
            import net.minecraftforge.common.IShearable;
            import net.minecraftforge.fluids.FluidTank;
            import net.minecraftforge.fml.common.ModContainer;
            import net.minecraftforge.fml.common.event.FMLLoadCompleteEvent;
            import net.minecraftforge.fml.common.event.FMLServerAboutToStartEvent;
            import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
            import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
            import net.minecraftforge.fml.common.event.FMLServerStoppedEvent;
            import net.minecraftforge.fml.common.event.FMLServerStoppingEvent;
            import net.minecraftforge.fml.common.eventhandler.Cancelable;
            import net.minecraftforge.fml.common.eventhandler.EventPriority;
            import net.minecraftforge.fml.common.eventhandler.IEventListener;
            import net.minecraftforge.fml.common.gameevent.InputEvent;
            import net.minecraftforge.fml.common.gameevent.PlayerEvent;
            import net.minecraftforge.fml.common.gameevent.TickEvent;
            import net.minecraftforge.fml.common.network.NetworkRegistry;

            public class ForgeAndBlocksContracts {
                public EventPriority priority;
                public Cancelable cancelable;
                public IEventListener listener;
                public TickEvent tickEvent;
                public PlayerEvent playerEvent;
                public InputEvent inputEvent;
                public FMLLoadCompleteEvent loadComplete;
                public FMLServerAboutToStartEvent serverAboutToStart;
                public FMLServerStartingEvent serverStarting;
                public FMLServerStartedEvent serverStarted;
                public FMLServerStoppingEvent serverStopping;
                public FMLServerStoppedEvent serverStopped;
                public ModContainer modContainer;
                public NetworkRegistry networkRegistry;
                public ModelBakeEvent modelBakeEvent;
                public DrawBlockHighlightEvent drawHighlight;
                public IShearable shearable;
                public FluidTank fluidTank;
                public BlockStateContainer stateContainer;
                public BlockHorizontal horizontal;
                public BlockDirectional directional;
                public BlockSlab slab;
                public BlockStairs stairs;
                public BlockFence fence;
                public BlockWall wall;
                public BlockDoor door;
                public BlockTrapDoor trapDoor;
                public BlockBush bush;
                public BlockCrops crops;
                public BlockLeaves leaves;
                public BlockChest chest;
                public BlockFurnace furnace;
                public BlockDispenser dispenser;
                public BlockFalling falling;
                public IProperty<?> prop;
                public PropertyBool boolProp;
                public PropertyInteger intProp;
                public PropertyEnum<?> enumProp;
                public PropertyDirection dirProp;
                public TileEntityChest chestTe;
                public TileEntityFurnace furnaceTe;
                public TileEntityHopper hopperTe;
                public ITickable tickable;
            }
            """.trimIndent() + "\n",
        )

        val itemsEntitiesFile = pkg.resolve("ItemsAndEntitiesContracts.java")
        itemsEntitiesFile.writeText(
            """
            package com.example.expanded;

            import net.minecraft.client.entity.EntityPlayerSP;
            import net.minecraft.client.gui.GuiButton;
            import net.minecraft.client.gui.GuiTextField;
            import net.minecraft.client.gui.inventory.GuiContainer;
            import net.minecraft.client.network.NetHandlerPlayClient;
            import net.minecraft.client.renderer.EntityRenderer;
            import net.minecraft.entity.EntityCreature;
            import net.minecraft.entity.EntityLiving;
            import net.minecraft.entity.ai.EntityAIBase;
            import net.minecraft.entity.ai.EntityAITasks;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.entity.player.InventoryPlayer;
            import net.minecraft.inventory.EntityEquipmentSlot;
            import net.minecraft.inventory.Slot;
            import net.minecraft.item.EnumAction;
            import net.minecraft.item.EnumDyeColor;
            import net.minecraft.item.ItemArmor;
            import net.minecraft.item.ItemAxe;
            import net.minecraft.item.ItemBow;
            import net.minecraft.item.ItemBucket;
            import net.minecraft.item.ItemHoe;
            import net.minecraft.item.ItemPickaxe;
            import net.minecraft.item.ItemShield;
            import net.minecraft.item.ItemSpade;
            import net.minecraft.item.ItemSword;
            import net.minecraft.nbt.NBTBase;
            import net.minecraft.nbt.NBTTagInt;
            import net.minecraft.nbt.NBTTagString;
            import net.minecraft.network.NetHandlerPlayServer;
            import net.minecraft.network.Packet;
            import net.minecraft.pathfinding.PathNavigate;
            import net.minecraft.potion.Potion;
            import net.minecraft.util.BlockRenderLayer;
            import net.minecraft.util.EnumParticleTypes;
            import net.minecraft.util.math.Vec3d;
            import net.minecraft.util.math.Vec3i;
            import net.minecraft.util.text.TextComponentString;
            import net.minecraft.util.text.TextComponentTranslation;
            import net.minecraft.world.storage.loot.LootPool;
            import net.minecraft.world.storage.loot.LootTable;

            public class ItemsAndEntitiesContracts {
                public ItemSword sword;
                public ItemPickaxe pickaxe;
                public ItemAxe axe;
                public ItemSpade spade;
                public ItemHoe hoe;
                public ItemArmor armor;
                public ItemBow bow;
                public ItemBucket bucket;
                public ItemShield shield;
                public EntityEquipmentSlot slotType;
                public EnumAction useAction;
                public EnumDyeColor dyeColor;
                public BlockRenderLayer renderLayer;
                public EnumParticleTypes particleTypes;
                public Vec3d vec3d;
                public Vec3i vec3i;
                public TextComponentString textString;
                public TextComponentTranslation textTrans;
                public Packet<?> packet;
                public NetHandlerPlayServer serverNet;
                public NetHandlerPlayClient clientNet;
                public NBTTagString nbtString;
                public NBTTagInt nbtInt;
                public NBTBase nbtBase;
                public LootPool lootPool;
                public LootTable lootTable;
                public EntityLiving mob;
                public EntityCreature creature;
                public EntityPlayerMP serverPlayer;
                public EntityPlayerSP clientPlayer;
                public EntityAIBase goal;
                public EntityAITasks goals;
                public PathNavigate navigator;
                public InventoryPlayer playerInv;
                public Slot invSlot;
                public GuiContainer guiContainer;
                public GuiButton guiButton;
                public GuiTextField guiTextField;
                public EntityRenderer gameRenderer;
                public Potion potionEffect;
            }
            """.trimIndent() + "\n",
        )

        val clientInitFile = pkg.resolve("ClientRenderAndInitContracts.java")
        clientInitFile.writeText(
            """
            package com.example.expanded;

            import net.minecraft.client.model.ModelBase;
            import net.minecraft.client.renderer.RenderGlobal;
            import net.minecraft.client.renderer.entity.Render;
            import net.minecraft.client.renderer.texture.TextureMap;
            import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
            import net.minecraft.init.Blocks;
            import net.minecraft.init.Items;
            import net.minecraft.init.MobEffects;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemArmor;
            import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
            import net.minecraftforge.fml.common.registry.GameRegistry;

            public class ClientRenderAndInitContracts {
                public RenderGlobal worldRenderer;
                public TextureMap atlasTexture;
                public Render<?> entityRenderer;
                public ModelBase entityModel;
                public TileEntitySpecialRenderer<?> teRenderer;
                public Blocks blocks;
                public Items items;
                public MobEffects effects;
                public Item.ToolMaterial toolMat;
                public ItemArmor.ArmorMaterial armorMat;
                public MessageContext msgContext;
                public GameRegistry.ObjectHolder objectHolder;
            }
            """.trimIndent() + "\n",
        )

        val pass = Forge1122To1165TypedApiPass(Forge1122SdkContext(syntheticSdkPair))
        val result = pass.apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))
        assertTrue(result.changes.isNotEmpty(), "Expected typed API rewrites for expanded 1.12.2 contracts")
        assertTrue(result.changes.all { it.ruleId in pass.registeredRuleIds }, result.changes.map { it.ruleId }.toString())

        val forgeBlocks = forgeBlocksFile.readText()
        assertTrue("import net.minecraftforge.eventbus.api.EventPriority;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.eventbus.api.Cancelable;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.eventbus.api.IEventListener;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.event.TickEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.event.entity.player.PlayerEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.client.event.InputEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.fml.event.server.FMLServerAboutToStartEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.fml.event.server.FMLServerStartingEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.fml.event.server.FMLServerStartedEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.fml.event.server.FMLServerStoppingEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.fml.event.server.FMLServerStoppedEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.fml.ModContainer;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.fml.network.NetworkRegistry;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.client.event.ModelBakeEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.client.event.DrawHighlightEvent;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.common.IForgeShearable;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraftforge.fluids.capability.templates.FluidTank;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.state.StateContainer;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.HorizontalBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.DirectionalBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.SlabBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.StairsBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.FenceBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.WallBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.DoorBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.TrapDoorBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.BushBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.CropsBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.LeavesBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.ChestBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.FurnaceBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.DispenserBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.block.FallingBlock;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.state.Property;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.state.BooleanProperty;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.state.IntegerProperty;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.state.EnumProperty;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.state.DirectionProperty;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.tileentity.ChestTileEntity;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.tileentity.FurnaceTileEntity;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.tileentity.HopperTileEntity;" in forgeBlocks, forgeBlocks)
        assertTrue("import net.minecraft.tileentity.ITickableTileEntity;" in forgeBlocks, forgeBlocks)
        assertFalse("net.minecraftforge.fml.common.eventhandler." in forgeBlocks, forgeBlocks)
        assertFalse("net.minecraft.block.properties." in forgeBlocks, forgeBlocks)
        assertFalse("public BlockSlab slab;" in forgeBlocks, forgeBlocks)
        assertFalse("public ITickable tickable;" in forgeBlocks, forgeBlocks)

        val itemsEntities = itemsEntitiesFile.readText()
        assertTrue("import net.minecraft.item.SwordItem;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.PickaxeItem;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.AxeItem;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.ShovelItem;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.HoeItem;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.ArmorItem;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.BowItem;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.BucketItem;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.ShieldItem;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.inventory.EquipmentSlotType;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.UseAction;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.item.DyeColor;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.client.renderer.RenderType;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.particles.ParticleTypes;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.util.math.vector.Vector3d;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.util.math.vector.Vector3i;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.util.text.StringTextComponent;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.util.text.TranslationTextComponent;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.network.IPacket;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.network.play.ServerPlayNetHandler;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.client.network.play.ClientPlayNetHandler;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.nbt.StringNBT;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.nbt.IntNBT;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.nbt.INBT;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.loot.LootPool;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.loot.LootTable;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.entity.MobEntity;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.entity.CreatureEntity;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.entity.player.ServerPlayerEntity;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.client.entity.player.ClientPlayerEntity;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.entity.ai.goal.Goal;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.entity.ai.goal.GoalSelector;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.pathfinding.PathNavigator;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.entity.player.PlayerInventory;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.inventory.container.Slot;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.client.gui.screen.inventory.ContainerScreen;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.client.gui.widget.button.Button;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.client.gui.widget.TextFieldWidget;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.client.renderer.GameRenderer;" in itemsEntities, itemsEntities)
        assertTrue("import net.minecraft.potion.Effect;" in itemsEntities, itemsEntities)
        assertFalse("public ItemPickaxe pickaxe;" in itemsEntities, itemsEntities)
        assertFalse("public Vec3d vec3d;" in itemsEntities, itemsEntities)
        assertFalse("public EntityAIBase goal;" in itemsEntities, itemsEntities)
        assertFalse("public Potion potionEffect;" in itemsEntities, itemsEntities)

        val clientInit = clientInitFile.readText()
        assertTrue("import net.minecraft.client.renderer.WorldRenderer;" in clientInit, clientInit)
        assertTrue("import net.minecraft.client.renderer.texture.AtlasTexture;" in clientInit, clientInit)
        assertTrue("import net.minecraft.client.renderer.entity.EntityRenderer;" in clientInit, clientInit)
        assertTrue("import net.minecraft.client.renderer.entity.model.EntityModel;" in clientInit, clientInit)
        assertTrue("import net.minecraft.client.renderer.tileentity.TileEntityRenderer;" in clientInit, clientInit)
        assertTrue("import net.minecraft.block.Blocks;" in clientInit, clientInit)
        assertTrue("import net.minecraft.item.Items;" in clientInit, clientInit)
        assertTrue("import net.minecraft.potion.Effects;" in clientInit, clientInit)
        assertTrue("ItemTier" in clientInit, clientInit)
        assertTrue("ArmorMaterial" in clientInit, clientInit)
        assertTrue("NetworkEvent.Context" in clientInit || "import net.minecraftforge.fml.network.NetworkEvent.Context;" in clientInit, clientInit)
        assertTrue("ObjectHolder" in clientInit, clientInit)
        assertFalse("import net.minecraft.init.Blocks;" in clientInit, clientInit)
        assertFalse("import net.minecraft.init.Items;" in clientInit, clientInit)
        assertFalse("import net.minecraft.init.MobEffects;" in clientInit, clientInit)
        assertFalse("public RenderGlobal worldRenderer;" in clientInit, clientInit)
        assertFalse("public TextureMap atlasTexture;" in clientInit, clientInit)
    }

    @Test
    fun `leaves unrelated custom symbols sharing 1_12_2 simple names untouched with paired synthetic SDK`() {
        val modDir = temp.resolve("expanded-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        customPkg.resolve("EventPriority.java").writeText("package com.example.custom; public enum EventPriority { NORMAL }\n")
        customPkg.resolve("FluidTank.java").writeText("package com.example.custom; public class FluidTank {}\n")
        customPkg.resolve("BlockSlab.java").writeText("package com.example.custom; public class BlockSlab {}\n")
        customPkg.resolve("TileEntityChest.java").writeText("package com.example.custom; public class TileEntityChest {}\n")
        customPkg.resolve("ItemPickaxe.java").writeText("package com.example.custom; public class ItemPickaxe {}\n")
        customPkg.resolve("NBTTagString.java").writeText("package com.example.custom; public class NBTTagString {}\n")
        customPkg.resolve("Vec3d.java").writeText("package com.example.custom; public class Vec3d {}\n")
        customPkg.resolve("EntityLiving.java").writeText("package com.example.custom; public class EntityLiving {}\n")
        customPkg.resolve("EntityAIBase.java").writeText("package com.example.custom; public class EntityAIBase {}\n")
        customPkg.resolve("GuiButton.java").writeText("package com.example.custom; public class GuiButton {}\n")
        customPkg.resolve("TextureMap.java").writeText("package com.example.custom; public class TextureMap {}\n")
        customPkg.resolve("Potion.java").writeText("package com.example.custom; public class Potion {}\n")

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("UnrelatedExpanded.java")
        unrelatedFile.writeText(
            """
            package com.example.use;

            import com.example.custom.BlockSlab;
            import com.example.custom.EntityAIBase;
            import com.example.custom.EntityLiving;
            import com.example.custom.EventPriority;
            import com.example.custom.FluidTank;
            import com.example.custom.GuiButton;
            import com.example.custom.ItemPickaxe;
            import com.example.custom.NBTTagString;
            import com.example.custom.Potion;
            import com.example.custom.TextureMap;
            import com.example.custom.TileEntityChest;
            import com.example.custom.Vec3d;

            public class UnrelatedExpanded {
                public EventPriority priority = EventPriority.NORMAL;
                public FluidTank tank;
                public BlockSlab slab;
                public TileEntityChest chest;
                public ItemPickaxe pickaxe;
                public NBTTagString tagString;
                public Vec3d vec;
                public EntityLiving mob;
                public EntityAIBase goal;
                public GuiButton button;
                public TextureMap map;
                public Potion potion;
            }
            """.trimIndent() + "\n",
        )

        val pass = Forge1122To1165TypedApiPass(Forge1122SdkContext(syntheticSdkPair))
        val result = pass.apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val unrelated = unrelatedFile.readText()
        assertTrue("import com.example.custom.EventPriority;" in unrelated, unrelated)
        assertTrue("import com.example.custom.FluidTank;" in unrelated, unrelated)
        assertTrue("import com.example.custom.BlockSlab;" in unrelated, unrelated)
        assertTrue("import com.example.custom.TileEntityChest;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ItemPickaxe;" in unrelated, unrelated)
        assertTrue("import com.example.custom.NBTTagString;" in unrelated, unrelated)
        assertTrue("import com.example.custom.Vec3d;" in unrelated, unrelated)
        assertTrue("import com.example.custom.EntityLiving;" in unrelated, unrelated)
        assertTrue("import com.example.custom.EntityAIBase;" in unrelated, unrelated)
        assertTrue("import com.example.custom.GuiButton;" in unrelated, unrelated)
        assertTrue("import com.example.custom.TextureMap;" in unrelated, unrelated)
        assertTrue("import com.example.custom.Potion;" in unrelated, unrelated)
        assertFalse("net.minecraftforge.eventbus.api." in unrelated, unrelated)
        assertFalse("capability.templates.FluidTank" in unrelated, unrelated)
        assertFalse("SlabBlock" in unrelated, unrelated)
        assertFalse("ChestTileEntity" in unrelated, unrelated)
        assertFalse("PickaxeItem" in unrelated, unrelated)
        assertFalse("StringNBT" in unrelated, unrelated)
        assertFalse("Vector3d" in unrelated, unrelated)
        assertFalse("MobEntity" in unrelated, unrelated)
        assertFalse("net.minecraft.entity.ai.goal." in unrelated, unrelated)
        assertFalse("AtlasTexture" in unrelated, unrelated)
        assertFalse("net.minecraft.potion.Effect" in unrelated, unrelated)
    }

    companion object {
        // Forge1122SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f1122-expanded-contracts-sdk-").also { it.toFile().deleteOnExit() }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val srcJar = compileStubJar(
                dir.resolve("src-1.12.2"),
                dir.resolve("forge-1.12.2.jar"),
                mapOf(
                    "net/minecraftforge/fml/common/eventhandler/EventPriority.java" to "package net.minecraftforge.fml.common.eventhandler; public enum EventPriority { NORMAL }",
                    "net/minecraftforge/fml/common/eventhandler/Cancelable.java" to "package net.minecraftforge.fml.common.eventhandler; public @interface Cancelable {}",
                    "net/minecraftforge/fml/common/eventhandler/IEventListener.java" to "package net.minecraftforge.fml.common.eventhandler; public interface IEventListener {}",
                    "net/minecraftforge/fml/common/gameevent/TickEvent.java" to "package net.minecraftforge.fml.common.gameevent; public class TickEvent {}",
                    "net/minecraftforge/fml/common/gameevent/PlayerEvent.java" to "package net.minecraftforge.fml.common.gameevent; public class PlayerEvent {}",
                    "net/minecraftforge/fml/common/gameevent/InputEvent.java" to "package net.minecraftforge.fml.common.gameevent; public class InputEvent {}",
                    "net/minecraftforge/fml/common/registry/GameRegistry.java" to "package net.minecraftforge.fml.common.registry; public class GameRegistry { public @interface ObjectHolder { String value(); } }",
                    "net/minecraftforge/fml/common/event/FMLLoadCompleteEvent.java" to "package net.minecraftforge.fml.common.event; public class FMLLoadCompleteEvent {}",
                    "net/minecraftforge/fml/common/event/FMLServerAboutToStartEvent.java" to "package net.minecraftforge.fml.common.event; public class FMLServerAboutToStartEvent {}",
                    "net/minecraftforge/fml/common/event/FMLServerStartingEvent.java" to "package net.minecraftforge.fml.common.event; public class FMLServerStartingEvent {}",
                    "net/minecraftforge/fml/common/event/FMLServerStartedEvent.java" to "package net.minecraftforge.fml.common.event; public class FMLServerStartedEvent {}",
                    "net/minecraftforge/fml/common/event/FMLServerStoppingEvent.java" to "package net.minecraftforge.fml.common.event; public class FMLServerStoppingEvent {}",
                    "net/minecraftforge/fml/common/event/FMLServerStoppedEvent.java" to "package net.minecraftforge.fml.common.event; public class FMLServerStoppedEvent {}",
                    "net/minecraftforge/fml/common/ModContainer.java" to "package net.minecraftforge.fml.common; public interface ModContainer {}",
                    "net/minecraftforge/fml/common/network/NetworkRegistry.java" to "package net.minecraftforge.fml.common.network; public class NetworkRegistry {}",
                    "net/minecraftforge/fml/common/network/simpleimpl/MessageContext.java" to "package net.minecraftforge.fml.common.network.simpleimpl; public class MessageContext {}",
                    "net/minecraftforge/client/model/ModelBakeEvent.java" to "package net.minecraftforge.client.model; public class ModelBakeEvent {}",
                    "net/minecraftforge/client/event/DrawBlockHighlightEvent.java" to "package net.minecraftforge.client.event; public class DrawBlockHighlightEvent {}",
                    "net/minecraftforge/common/IShearable.java" to "package net.minecraftforge.common; public interface IShearable {}",
                    "net/minecraftforge/fluids/FluidTank.java" to "package net.minecraftforge.fluids; public class FluidTank {}",
                    "net/minecraft/block/state/BlockStateContainer.java" to "package net.minecraft.block.state; public class BlockStateContainer {}",
                    "net/minecraft/block/BlockHorizontal.java" to "package net.minecraft.block; public abstract class BlockHorizontal {}",
                    "net/minecraft/block/BlockDirectional.java" to "package net.minecraft.block; public abstract class BlockDirectional {}",
                    "net/minecraft/block/BlockSlab.java" to "package net.minecraft.block; public abstract class BlockSlab {}",
                    "net/minecraft/block/BlockStairs.java" to "package net.minecraft.block; public class BlockStairs {}",
                    "net/minecraft/block/BlockFence.java" to "package net.minecraft.block; public class BlockFence {}",
                    "net/minecraft/block/BlockWall.java" to "package net.minecraft.block; public class BlockWall {}",
                    "net/minecraft/block/BlockDoor.java" to "package net.minecraft.block; public class BlockDoor {}",
                    "net/minecraft/block/BlockTrapDoor.java" to "package net.minecraft.block; public class BlockTrapDoor {}",
                    "net/minecraft/block/BlockBush.java" to "package net.minecraft.block; public class BlockBush {}",
                    "net/minecraft/block/BlockCrops.java" to "package net.minecraft.block; public class BlockCrops {}",
                    "net/minecraft/block/BlockLeaves.java" to "package net.minecraft.block; public abstract class BlockLeaves {}",
                    "net/minecraft/block/BlockChest.java" to "package net.minecraft.block; public class BlockChest {}",
                    "net/minecraft/block/BlockFurnace.java" to "package net.minecraft.block; public class BlockFurnace {}",
                    "net/minecraft/block/BlockDispenser.java" to "package net.minecraft.block; public class BlockDispenser {}",
                    "net/minecraft/block/BlockFalling.java" to "package net.minecraft.block; public class BlockFalling {}",
                    "net/minecraft/block/properties/IProperty.java" to "package net.minecraft.block.properties; public interface IProperty<T extends Comparable<T>> {}",
                    "net/minecraft/block/properties/PropertyBool.java" to "package net.minecraft.block.properties; public class PropertyBool {}",
                    "net/minecraft/block/properties/PropertyInteger.java" to "package net.minecraft.block.properties; public class PropertyInteger {}",
                    "net/minecraft/block/properties/PropertyEnum.java" to "package net.minecraft.block.properties; public class PropertyEnum<T extends Enum<T>> {}",
                    "net/minecraft/block/properties/PropertyDirection.java" to "package net.minecraft.block.properties; public class PropertyDirection {}",
                    "net/minecraft/tileentity/TileEntityChest.java" to "package net.minecraft.tileentity; public class TileEntityChest {}",
                    "net/minecraft/tileentity/TileEntityFurnace.java" to "package net.minecraft.tileentity; public class TileEntityFurnace {}",
                    "net/minecraft/tileentity/TileEntityHopper.java" to "package net.minecraft.tileentity; public class TileEntityHopper {}",
                    "net/minecraft/util/ITickable.java" to "package net.minecraft.util; public interface ITickable {}",
                    "net/minecraft/item/Item.java" to "package net.minecraft.item; public class Item { public enum ToolMaterial { IRON } }",
                    "net/minecraft/item/ItemArmor.java" to "package net.minecraft.item; public class ItemArmor { public enum ArmorMaterial { IRON } }",
                    "net/minecraft/item/ItemSword.java" to "package net.minecraft.item; public class ItemSword {}",
                    "net/minecraft/item/ItemPickaxe.java" to "package net.minecraft.item; public class ItemPickaxe {}",
                    "net/minecraft/item/ItemAxe.java" to "package net.minecraft.item; public class ItemAxe {}",
                    "net/minecraft/item/ItemSpade.java" to "package net.minecraft.item; public class ItemSpade {}",
                    "net/minecraft/item/ItemHoe.java" to "package net.minecraft.item; public class ItemHoe {}",
                    "net/minecraft/item/ItemBow.java" to "package net.minecraft.item; public class ItemBow {}",
                    "net/minecraft/item/ItemBucket.java" to "package net.minecraft.item; public class ItemBucket {}",
                    "net/minecraft/item/ItemShield.java" to "package net.minecraft.item; public class ItemShield {}",
                    "net/minecraft/inventory/EntityEquipmentSlot.java" to "package net.minecraft.inventory; public enum EntityEquipmentSlot { MAINHAND }",
                    "net/minecraft/item/EnumAction.java" to "package net.minecraft.item; public enum EnumAction { NONE }",
                    "net/minecraft/item/EnumDyeColor.java" to "package net.minecraft.item; public enum EnumDyeColor { WHITE }",
                    "net/minecraft/util/BlockRenderLayer.java" to "package net.minecraft.util; public enum BlockRenderLayer { SOLID }",
                    "net/minecraft/util/EnumParticleTypes.java" to "package net.minecraft.util; public enum EnumParticleTypes { FLAME }",
                    "net/minecraft/util/math/Vec3d.java" to "package net.minecraft.util.math; public class Vec3d {}",
                    "net/minecraft/util/math/Vec3i.java" to "package net.minecraft.util.math; public class Vec3i {}",
                    "net/minecraft/util/text/TextComponentString.java" to "package net.minecraft.util.text; public class TextComponentString {}",
                    "net/minecraft/util/text/TextComponentTranslation.java" to "package net.minecraft.util.text; public class TextComponentTranslation {}",
                    "net/minecraft/network/Packet.java" to "package net.minecraft.network; public interface Packet<T> {}",
                    "net/minecraft/network/NetHandlerPlayServer.java" to "package net.minecraft.network; public class NetHandlerPlayServer {}",
                    "net/minecraft/client/network/NetHandlerPlayClient.java" to "package net.minecraft.client.network; public class NetHandlerPlayClient {}",
                    "net/minecraft/nbt/NBTTagString.java" to "package net.minecraft.nbt; public class NBTTagString {}",
                    "net/minecraft/nbt/NBTTagInt.java" to "package net.minecraft.nbt; public class NBTTagInt {}",
                    "net/minecraft/nbt/NBTBase.java" to "package net.minecraft.nbt; public abstract class NBTBase {}",
                    "net/minecraft/world/storage/loot/LootPool.java" to "package net.minecraft.world.storage.loot; public class LootPool {}",
                    "net/minecraft/world/storage/loot/LootTable.java" to "package net.minecraft.world.storage.loot; public class LootTable {}",
                    "net/minecraft/entity/EntityLiving.java" to "package net.minecraft.entity; public abstract class EntityLiving {}",
                    "net/minecraft/entity/EntityCreature.java" to "package net.minecraft.entity; public abstract class EntityCreature {}",
                    "net/minecraft/entity/player/EntityPlayerMP.java" to "package net.minecraft.entity.player; public class EntityPlayerMP {}",
                    "net/minecraft/client/entity/EntityPlayerSP.java" to "package net.minecraft.client.entity; public class EntityPlayerSP {}",
                    "net/minecraft/entity/ai/EntityAIBase.java" to "package net.minecraft.entity.ai; public abstract class EntityAIBase {}",
                    "net/minecraft/entity/ai/EntityAITasks.java" to "package net.minecraft.entity.ai; public class EntityAITasks {}",
                    "net/minecraft/pathfinding/PathNavigate.java" to "package net.minecraft.pathfinding; public abstract class PathNavigate {}",
                    "net/minecraft/entity/player/InventoryPlayer.java" to "package net.minecraft.entity.player; public class InventoryPlayer {}",
                    "net/minecraft/inventory/Slot.java" to "package net.minecraft.inventory; public class Slot {}",
                    "net/minecraft/client/gui/inventory/GuiContainer.java" to "package net.minecraft.client.gui.inventory; public abstract class GuiContainer {}",
                    "net/minecraft/client/gui/GuiButton.java" to "package net.minecraft.client.gui; public class GuiButton {}",
                    "net/minecraft/client/gui/GuiTextField.java" to "package net.minecraft.client.gui; public class GuiTextField {}",
                    "net/minecraft/client/renderer/RenderGlobal.java" to "package net.minecraft.client.renderer; public class RenderGlobal {}",
                    "net/minecraft/client/renderer/EntityRenderer.java" to "package net.minecraft.client.renderer; public class EntityRenderer {}",
                    "net/minecraft/client/renderer/texture/TextureMap.java" to "package net.minecraft.client.renderer.texture; public class TextureMap {}",
                    "net/minecraft/client/renderer/entity/Render.java" to "package net.minecraft.client.renderer.entity; public abstract class Render<T> {}",
                    "net/minecraft/client/model/ModelBase.java" to "package net.minecraft.client.model; public abstract class ModelBase {}",
                    "net/minecraft/client/renderer/tileentity/TileEntitySpecialRenderer.java" to "package net.minecraft.client.renderer.tileentity; public abstract class TileEntitySpecialRenderer<T> {}",
                    "net/minecraft/potion/Potion.java" to "package net.minecraft.potion; public class Potion {}",
                    "net/minecraft/init/Blocks.java" to "package net.minecraft.init; public class Blocks {}",
                    "net/minecraft/init/Items.java" to "package net.minecraft.init; public class Items {}",
                    "net/minecraft/init/MobEffects.java" to "package net.minecraft.init; public class MobEffects {}",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.16.5"),
                dir.resolve("forge-1.16.5.jar"),
                mapOf(
                    "net/minecraftforge/eventbus/api/EventPriority.java" to "package net.minecraftforge.eventbus.api; public enum EventPriority { NORMAL }",
                    "net/minecraftforge/eventbus/api/Cancelable.java" to "package net.minecraftforge.eventbus.api; public @interface Cancelable {}",
                    "net/minecraftforge/eventbus/api/IEventListener.java" to "package net.minecraftforge.eventbus.api; public interface IEventListener {}",
                    "net/minecraftforge/event/TickEvent.java" to "package net.minecraftforge.event; public class TickEvent {}",
                    "net/minecraftforge/event/entity/player/PlayerEvent.java" to "package net.minecraftforge.event.entity.player; public class PlayerEvent {}",
                    "net/minecraftforge/client/event/InputEvent.java" to "package net.minecraftforge.client.event; public class InputEvent {}",
                    "net/minecraftforge/registries/ObjectHolder.java" to "package net.minecraftforge.registries; public @interface ObjectHolder { String value(); }",
                    "net/minecraftforge/fml/event/lifecycle/FMLLoadCompleteEvent.java" to "package net.minecraftforge.fml.event.lifecycle; public class FMLLoadCompleteEvent {}",
                    "net/minecraftforge/fml/event/server/FMLServerAboutToStartEvent.java" to "package net.minecraftforge.fml.event.server; public class FMLServerAboutToStartEvent {}",
                    "net/minecraftforge/fml/event/server/FMLServerStartingEvent.java" to "package net.minecraftforge.fml.event.server; public class FMLServerStartingEvent {}",
                    "net/minecraftforge/fml/event/server/FMLServerStartedEvent.java" to "package net.minecraftforge.fml.event.server; public class FMLServerStartedEvent {}",
                    "net/minecraftforge/fml/event/server/FMLServerStoppingEvent.java" to "package net.minecraftforge.fml.event.server; public class FMLServerStoppingEvent {}",
                    "net/minecraftforge/fml/event/server/FMLServerStoppedEvent.java" to "package net.minecraftforge.fml.event.server; public class FMLServerStoppedEvent {}",
                    "net/minecraftforge/fml/ModContainer.java" to "package net.minecraftforge.fml; public abstract class ModContainer {}",
                    "net/minecraftforge/fml/network/NetworkRegistry.java" to "package net.minecraftforge.fml.network; public class NetworkRegistry {}",
                    "net/minecraftforge/fml/network/NetworkEvent.java" to "package net.minecraftforge.fml.network; public class NetworkEvent { public static class Context {} }",
                    "net/minecraftforge/client/event/ModelBakeEvent.java" to "package net.minecraftforge.client.event; public class ModelBakeEvent {}",
                    "net/minecraftforge/client/event/DrawHighlightEvent.java" to "package net.minecraftforge.client.event; public class DrawHighlightEvent {}",
                    "net/minecraftforge/common/IForgeShearable.java" to "package net.minecraftforge.common; public interface IForgeShearable {}",
                    "net/minecraftforge/fluids/capability/templates/FluidTank.java" to "package net.minecraftforge.fluids.capability.templates; public class FluidTank {}",
                    "net/minecraft/state/StateContainer.java" to "package net.minecraft.state; public class StateContainer<O, S> {}",
                    "net/minecraft/block/HorizontalBlock.java" to "package net.minecraft.block; public abstract class HorizontalBlock {}",
                    "net/minecraft/block/DirectionalBlock.java" to "package net.minecraft.block; public abstract class DirectionalBlock {}",
                    "net/minecraft/block/SlabBlock.java" to "package net.minecraft.block; public class SlabBlock {}",
                    "net/minecraft/block/StairsBlock.java" to "package net.minecraft.block; public class StairsBlock {}",
                    "net/minecraft/block/FenceBlock.java" to "package net.minecraft.block; public class FenceBlock {}",
                    "net/minecraft/block/WallBlock.java" to "package net.minecraft.block; public class WallBlock {}",
                    "net/minecraft/block/DoorBlock.java" to "package net.minecraft.block; public class DoorBlock {}",
                    "net/minecraft/block/TrapDoorBlock.java" to "package net.minecraft.block; public class TrapDoorBlock {}",
                    "net/minecraft/block/BushBlock.java" to "package net.minecraft.block; public class BushBlock {}",
                    "net/minecraft/block/CropsBlock.java" to "package net.minecraft.block; public class CropsBlock {}",
                    "net/minecraft/block/LeavesBlock.java" to "package net.minecraft.block; public class LeavesBlock {}",
                    "net/minecraft/block/ChestBlock.java" to "package net.minecraft.block; public class ChestBlock {}",
                    "net/minecraft/block/FurnaceBlock.java" to "package net.minecraft.block; public class FurnaceBlock {}",
                    "net/minecraft/block/DispenserBlock.java" to "package net.minecraft.block; public class DispenserBlock {}",
                    "net/minecraft/block/FallingBlock.java" to "package net.minecraft.block; public class FallingBlock {}",
                    "net/minecraft/state/Property.java" to "package net.minecraft.state; public abstract class Property<T extends Comparable<T>> {}",
                    "net/minecraft/state/BooleanProperty.java" to "package net.minecraft.state; public class BooleanProperty {}",
                    "net/minecraft/state/IntegerProperty.java" to "package net.minecraft.state; public class IntegerProperty {}",
                    "net/minecraft/state/EnumProperty.java" to "package net.minecraft.state; public class EnumProperty<T extends Enum<T>> {}",
                    "net/minecraft/state/DirectionProperty.java" to "package net.minecraft.state; public class DirectionProperty {}",
                    "net/minecraft/tileentity/ChestTileEntity.java" to "package net.minecraft.tileentity; public class ChestTileEntity {}",
                    "net/minecraft/tileentity/FurnaceTileEntity.java" to "package net.minecraft.tileentity; public class FurnaceTileEntity {}",
                    "net/minecraft/tileentity/HopperTileEntity.java" to "package net.minecraft.tileentity; public class HopperTileEntity {}",
                    "net/minecraft/tileentity/ITickableTileEntity.java" to "package net.minecraft.tileentity; public interface ITickableTileEntity {}",
                    "net/minecraft/item/ItemTier.java" to "package net.minecraft.item; public enum ItemTier { IRON }",
                    "net/minecraft/item/ArmorMaterial.java" to "package net.minecraft.item; public enum ArmorMaterial { IRON }",
                    "net/minecraft/item/SwordItem.java" to "package net.minecraft.item; public class SwordItem {}",
                    "net/minecraft/item/PickaxeItem.java" to "package net.minecraft.item; public class PickaxeItem {}",
                    "net/minecraft/item/AxeItem.java" to "package net.minecraft.item; public class AxeItem {}",
                    "net/minecraft/item/ShovelItem.java" to "package net.minecraft.item; public class ShovelItem {}",
                    "net/minecraft/item/HoeItem.java" to "package net.minecraft.item; public class HoeItem {}",
                    "net/minecraft/item/ArmorItem.java" to "package net.minecraft.item; public class ArmorItem {}",
                    "net/minecraft/item/BowItem.java" to "package net.minecraft.item; public class BowItem {}",
                    "net/minecraft/item/BucketItem.java" to "package net.minecraft.item; public class BucketItem {}",
                    "net/minecraft/item/ShieldItem.java" to "package net.minecraft.item; public class ShieldItem {}",
                    "net/minecraft/inventory/EquipmentSlotType.java" to "package net.minecraft.inventory; public enum EquipmentSlotType { MAINHAND }",
                    "net/minecraft/item/UseAction.java" to "package net.minecraft.item; public enum UseAction { NONE }",
                    "net/minecraft/item/DyeColor.java" to "package net.minecraft.item; public enum DyeColor { WHITE }",
                    "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public abstract class RenderType {}",
                    "net/minecraft/particles/ParticleTypes.java" to "package net.minecraft.particles; public class ParticleTypes {}",
                    "net/minecraft/util/math/vector/Vector3d.java" to "package net.minecraft.util.math.vector; public class Vector3d {}",
                    "net/minecraft/util/math/vector/Vector3i.java" to "package net.minecraft.util.math.vector; public class Vector3i {}",
                    "net/minecraft/util/text/StringTextComponent.java" to "package net.minecraft.util.text; public class StringTextComponent {}",
                    "net/minecraft/util/text/TranslationTextComponent.java" to "package net.minecraft.util.text; public class TranslationTextComponent {}",
                    "net/minecraft/network/IPacket.java" to "package net.minecraft.network; public interface IPacket<T> {}",
                    "net/minecraft/network/play/ServerPlayNetHandler.java" to "package net.minecraft.network.play; public class ServerPlayNetHandler {}",
                    "net/minecraft/client/network/play/ClientPlayNetHandler.java" to "package net.minecraft.client.network.play; public class ClientPlayNetHandler {}",
                    "net/minecraft/nbt/StringNBT.java" to "package net.minecraft.nbt; public class StringNBT {}",
                    "net/minecraft/nbt/IntNBT.java" to "package net.minecraft.nbt; public class IntNBT {}",
                    "net/minecraft/nbt/INBT.java" to "package net.minecraft.nbt; public interface INBT {}",
                    "net/minecraft/loot/LootPool.java" to "package net.minecraft.loot; public class LootPool {}",
                    "net/minecraft/loot/LootTable.java" to "package net.minecraft.loot; public class LootTable {}",
                    "net/minecraft/entity/MobEntity.java" to "package net.minecraft.entity; public abstract class MobEntity {}",
                    "net/minecraft/entity/CreatureEntity.java" to "package net.minecraft.entity; public abstract class CreatureEntity {}",
                    "net/minecraft/entity/player/ServerPlayerEntity.java" to "package net.minecraft.entity.player; public class ServerPlayerEntity {}",
                    "net/minecraft/client/entity/player/ClientPlayerEntity.java" to "package net.minecraft.client.entity.player; public class ClientPlayerEntity {}",
                    "net/minecraft/entity/ai/goal/Goal.java" to "package net.minecraft.entity.ai.goal; public abstract class Goal {}",
                    "net/minecraft/entity/ai/goal/GoalSelector.java" to "package net.minecraft.entity.ai.goal; public class GoalSelector {}",
                    "net/minecraft/pathfinding/PathNavigator.java" to "package net.minecraft.pathfinding; public abstract class PathNavigator {}",
                    "net/minecraft/entity/player/PlayerInventory.java" to "package net.minecraft.entity.player; public class PlayerInventory {}",
                    "net/minecraft/inventory/container/Slot.java" to "package net.minecraft.inventory.container; public class Slot {}",
                    "net/minecraft/client/gui/screen/inventory/ContainerScreen.java" to "package net.minecraft.client.gui.screen.inventory; public abstract class ContainerScreen<T> {}",
                    "net/minecraft/client/gui/widget/button/Button.java" to "package net.minecraft.client.gui.widget.button; public class Button {}",
                    "net/minecraft/client/gui/widget/TextFieldWidget.java" to "package net.minecraft.client.gui.widget; public class TextFieldWidget {}",
                    "net/minecraft/client/renderer/WorldRenderer.java" to "package net.minecraft.client.renderer; public class WorldRenderer {}",
                    "net/minecraft/client/renderer/GameRenderer.java" to "package net.minecraft.client.renderer; public class GameRenderer {}",
                    "net/minecraft/client/renderer/texture/AtlasTexture.java" to "package net.minecraft.client.renderer.texture; public class AtlasTexture {}",
                    "net/minecraft/client/renderer/entity/EntityRenderer.java" to "package net.minecraft.client.renderer.entity; public abstract class EntityRenderer<T> {}",
                    "net/minecraft/client/renderer/entity/model/EntityModel.java" to "package net.minecraft.client.renderer.entity.model; public abstract class EntityModel<T> {}",
                    "net/minecraft/client/renderer/tileentity/TileEntityRenderer.java" to "package net.minecraft.client.renderer.tileentity; public abstract class TileEntityRenderer<T> {}",
                    "net/minecraft/potion/Effect.java" to "package net.minecraft.potion; public class Effect {}",
                    "net/minecraft/block/Blocks.java" to "package net.minecraft.block; public class Blocks {}",
                    "net/minecraft/item/Items.java" to "package net.minecraft.item; public class Items {}",
                    "net/minecraft/potion/Effects.java" to "package net.minecraft.potion; public class Effects {}",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.12.2-to-forge-1.16.5",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.12.2"),
                PlatformCoordinate("forge", "1.16.5"),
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
            assertTrue(ok, "Synthetic Forge 1.12.2/1.16.5 SDK stub compilation failed for $outJar")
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
