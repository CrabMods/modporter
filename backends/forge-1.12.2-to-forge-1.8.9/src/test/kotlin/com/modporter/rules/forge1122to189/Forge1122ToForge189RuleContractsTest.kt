package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.ProjectFileJournal.Step
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.FieldInfo
import javassist.bytecode.InnerClassesAttribute
import javassist.bytecode.MethodInfo
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Forge1122ToForge189RuleContractsTest {

    private fun writeJar(jarPath: Path, specs: List<ClassSpec>): Path {
        val nestedByOuter = specs.filter { '$' in it.name }.groupBy { it.name.substringBeforeLast('$') }
        JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            for (spec in specs) {
                val cf = ClassFile(spec.isInterface, spec.name, spec.superName)
                cf.accessFlags = AccessFlag.PUBLIC or (if (spec.isInterface) AccessFlag.INTERFACE or AccessFlag.ABSTRACT else 0)
                if (spec.interfaces.isNotEmpty()) cf.interfaces = spec.interfaces.toTypedArray()
                val nested = nestedByOuter[spec.name].orEmpty()
                if (nested.isNotEmpty() || '$' in spec.name) {
                    val ica = InnerClassesAttribute(cf.constPool)
                    if ('$' in spec.name) {
                        val outer = spec.name.substringBeforeLast('$')
                        val innerSimple = spec.name.substringAfterLast('$')
                        ica.append(spec.name, outer, innerSimple, AccessFlag.PUBLIC or AccessFlag.STATIC)
                    }
                    for (child in nested) {
                        ica.append(child.name, spec.name, child.name.substringAfterLast('$'), AccessFlag.PUBLIC or AccessFlag.STATIC)
                    }
                    cf.addAttribute(ica)
                }
                for ((fname, fdesc, fflags) in spec.fields) {
                    val fi = FieldInfo(cf.constPool, fname, fdesc)
                    fi.accessFlags = fflags
                    cf.addField(fi)
                }
                for ((mname, mdesc, mflags) in spec.methods) {
                    val mi = MethodInfo(cf.constPool, mname, mdesc)
                    mi.accessFlags = mflags
                    cf.addMethod(mi)
                }
                jos.putNextEntry(ZipEntry(spec.name.replace('.', '/') + ".class"))
                cf.write(DataOutputStream(jos))
                jos.closeEntry()
            }
        }
        return jarPath
    }

    private data class ClassSpec(
        val name: String,
        val superName: String = "java.lang.Object",
        val interfaces: List<String> = emptyList(),
        val isInterface: Boolean = false,
        val fields: List<Triple<String, String, Int>> = emptyList(),
        val methods: List<Triple<String, String, Int>> = emptyList(),
    )

    private fun createSyntheticSdkPair(dir: Path): SdkPair {
        val pub = AccessFlag.PUBLIC
        val pubStat = AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL
        val srcJar = writeJar(
            dir.resolve("sdk-1.12.2.jar"),
            listOf(
                ClassSpec("net.minecraft.util.math.Vec3i", methods = listOf(
                    Triple("getDistance", "(III)D", pub),
                )),
                ClassSpec("net.minecraft.util.math.BlockPos", superName = "net.minecraft.util.math.Vec3i"),
                ClassSpec("net.minecraft.util.math.Vec3d"),
                ClassSpec("net.minecraft.util.math.ChunkPos"),
                ClassSpec("net.minecraft.util.math.RayTraceResult"),
                ClassSpec(
                    "net.minecraft.util.math.MathHelper",
                    methods = listOf(
                        Triple("clamp", "(III)I", pubStat),
                        Triple("clamp", "(FFF)F", pubStat),
                        Triple("clamp", "(DDD)D", pubStat),
                        Triple("ceil", "(F)I", pubStat),
                        Triple("ceil", "(D)I", pubStat),
                    ),
                ),
                ClassSpec("net.minecraft.util.text.ITextComponent", isInterface = true),
                ClassSpec("net.minecraft.util.text.TextComponentString", interfaces = listOf("net.minecraft.util.text.ITextComponent")),
                ClassSpec("net.minecraft.util.text.TextFormatting"),
                ClassSpec("net.minecraft.util.EnumHand", fields = listOf(
                    Triple("MAIN_HAND", "Lnet/minecraft/util/EnumHand;", pubStat),
                    Triple("OFF_HAND", "Lnet/minecraft/util/EnumHand;", pubStat),
                )),
                ClassSpec("net.minecraft.util.EnumFacing"),
                ClassSpec("net.minecraft.util.EnumActionResult"),
                ClassSpec("net.minecraft.util.ActionResult"),
                ClassSpec("net.minecraft.util.NonNullList"),
                ClassSpec("net.minecraft.util.SoundEvent"),
                ClassSpec("net.minecraft.util.SoundCategory"),
                ClassSpec("net.minecraft.init.SoundEvents", fields = listOf(
                    Triple("BLOCK_ANVIL_LAND", "Lnet/minecraft/util/SoundEvent;", pubStat),
                )),
                ClassSpec("net.minecraft.block.state.IBlockState", isInterface = true, methods = listOf(
                    Triple("getBlock", "()Lnet/minecraft/block/Block;", pub),
                    Triple("getMaterial", "()Lnet/minecraft/block/material/Material;", pub),
                )),
                ClassSpec("net.minecraft.block.material.Material", fields = listOf(
                    Triple("ROCK", "Lnet/minecraft/block/material/Material;", pubStat),
                    Triple("WATER", "Lnet/minecraft/block/material/Material;", pubStat),
                )),
                ClassSpec("net.minecraft.block.SoundType", fields = listOf(Triple("STONE", "Lnet/minecraft/block/SoundType;", pubStat))),
                ClassSpec(
                    "net.minecraft.block.Block",
                    methods = listOf(
                        Triple("setSoundType", "(Lnet/minecraft/block/SoundType;)Lnet/minecraft/block/Block;", pub),
                        Triple("onBlockActivated", "(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;Lnet/minecraft/entity/player/EntityPlayer;Lnet/minecraft/util/EnumHand;Lnet/minecraft/util/EnumFacing;FFF)Z", pub),
                    ),
                ),
                ClassSpec("net.minecraft.world.biome.Biome", fields = listOf(
                    Triple("REGISTRY", "Ljava/lang/Object;", pubStat),
                )),
                ClassSpec("net.minecraft.world.biome.Biome\$SpawnListEntry"),
                ClassSpec("net.minecraft.nbt.NBTTagCompound"),
                ClassSpec("net.minecraft.world.WorldSavedData", methods = listOf(
                    Triple("writeToNBT", "(Lnet/minecraft/nbt/NBTTagCompound;)Lnet/minecraft/nbt/NBTTagCompound;", pub),
                )),
                ClassSpec("net.minecraft.init.Biomes", fields = listOf(
                    Triple("PLAINS", "Lnet/minecraft/world/biome/Biome;", pubStat),
                    Triple("VOID", "Lnet/minecraft/world/biome/Biome;", pubStat),
                )),
                ClassSpec("net.minecraft.potion.Potion"),
                ClassSpec("net.minecraft.potion.PotionEffect", methods = listOf(
                    Triple("<init>", "(Lnet/minecraft/potion/Potion;)V", pub),
                    Triple("<init>", "(Lnet/minecraft/potion/Potion;I)V", pub),
                    Triple("<init>", "(Lnet/minecraft/potion/Potion;II)V", pub),
                    Triple("<init>", "(Lnet/minecraft/potion/Potion;IIZZ)V", pub),
                    Triple("<init>", "(Lnet/minecraft/potion/PotionEffect;)V", pub),
                )),
                ClassSpec("net.minecraft.init.MobEffects", fields = listOf(
                    Triple("SPEED", "Lnet/minecraft/potion/Potion;", pubStat),
                    Triple("LEVITATION", "Lnet/minecraft/potion/Potion;", pubStat),
                )),
                ClassSpec("net.minecraft.enchantment.Enchantment"),
                ClassSpec("net.minecraft.init.Enchantments", fields = listOf(Triple("SHARPNESS", "Lnet/minecraft/enchantment/Enchantment;", pubStat))),
                ClassSpec("net.minecraft.world.IBlockAccess", isInterface = true),
                ClassSpec(
                    "net.minecraft.world.World",
                    interfaces = listOf("net.minecraft.world.IBlockAccess"),
                    methods = listOf(
                        Triple("spawnEntity", "(Lnet/minecraft/entity/Entity;)Z", pub),
                        Triple("spawnEntity", "(Ljava/lang/String;)Z", pub),
                        Triple("getBiome", "(Lnet/minecraft/util/math/BlockPos;)Lnet/minecraft/world/biome/Biome;", pub),
                        Triple("getMinecraftServer", "()Lnet/minecraft/server/MinecraftServer;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.command.ICommandSender", isInterface = true, methods = listOf(
                    Triple("sendMessage", "(Lnet/minecraft/util/text/ITextComponent;)V", pub),
                    Triple("getServer", "()Lnet/minecraft/server/MinecraftServer;", pub),
                )),
                ClassSpec("net.minecraft.entity.Entity", fields = listOf(Triple("world", "Lnet/minecraft/world/World;", pub)), methods = listOf(
                    Triple("changeDimension", "(I)Lnet/minecraft/entity/Entity;", pub),
                    Triple("getCachedUniqueIdString", "()Ljava/lang/String;", pub),
                    Triple("getArmorInventoryList", "()Ljava/lang/Iterable;", pub),
                )),
                ClassSpec("net.minecraft.client.renderer.entity.RenderManager", methods = listOf(
                    Triple("renderEntity", "(Lnet/minecraft/entity/Entity;DDDFFZ)V", pub),
                )),
                ClassSpec("net.minecraft.client.gui.GuiShareToLan", superName = "net.minecraft.client.gui.GuiScreen", fields = listOf(
                    Triple("allowCheatsButton", "Lnet/minecraft/client/gui/GuiButton;", AccessFlag.PRIVATE),
                    Triple("gameModeButton", "Lnet/minecraft/client/gui/GuiButton;", AccessFlag.PRIVATE),
                    Triple("onlyIn1122Private", "Z", AccessFlag.PRIVATE),
                )),
                ClassSpec("net.minecraft.client.resources.ResourcePackRepository\$Entry"),
                ClassSpec("net.minecraft.client.resources.ResourcePackListEntryFound", methods = listOf(
                    Triple("getResourcePackEntry", "()Lnet/minecraft/client/resources/ResourcePackRepository\$Entry;", pub),
                )),
                ClassSpec("net.minecraft.world.Explosion"),
                ClassSpec("net.minecraftforge.event.world.ExplosionEvent", methods = listOf(
                    Triple("getWorld", "()Lnet/minecraft/world/World;", pub),
                    Triple("getExplosion", "()Lnet/minecraft/world/Explosion;", pub),
                )),
                ClassSpec("net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent", methods = listOf(
                    Triple("isDirectory", "()Z", pub),
                    Triple("getSource", "()Ljava/io/File;", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.player.PlayerInteractEvent\$EntityInteract", superName = "net.minecraftforge.event.entity.player.PlayerInteractEvent", methods = listOf(
                    Triple("getTarget", "()Lnet/minecraft/entity/Entity;", pub),
                )),
                ClassSpec("net.minecraft.network.NetHandlerPlayServer", methods = listOf(
                    Triple("disconnect", "(Lnet/minecraft/util/text/ITextComponent;)V", pub),
                )),
                ClassSpec("io.netty.buffer.ByteBuf", methods = listOf(
                    Triple("writeCharSequence", "(Ljava/lang/CharSequence;Ljava/nio/charset/Charset;)I", pub),
                )),
                ClassSpec("net.minecraftforge.server.permission.PermissionAPI"),
                ClassSpec("net.minecraft.util.ResourceLocation"),
                ClassSpec("net.minecraft.entity.item.EntityItem"),
                ClassSpec("net.minecraft.entity.EntityLivingBase", superName = "net.minecraft.entity.Entity", methods = listOf(Triple("getHeldItemOffhand", "()Lnet/minecraft/item/ItemStack;", pub))),
                ClassSpec("net.minecraft.entity.player.InventoryPlayer", methods = listOf(
                    Triple("addItemStackToInventory", "(Lnet/minecraft/item/ItemStack;)Z", pub),
                )),
                ClassSpec("net.minecraft.entity.player.EntityPlayer", superName = "net.minecraft.entity.EntityLivingBase", interfaces = listOf("net.minecraft.command.ICommandSender"), fields = listOf(
                    Triple("inventory", "Lnet/minecraft/entity/player/InventoryPlayer;", pub),
                ), methods = listOf(
                    Triple("sendStatusMessage", "(Lnet/minecraft/util/text/ITextComponent;Z)V", pub),
                    Triple("dropItem", "(Z)Lnet/minecraft/entity/item/EntityItem;", pub),
                    Triple("dropItem", "(Lnet/minecraft/item/ItemStack;Z)Lnet/minecraft/entity/item/EntityItem;", pub),
                    Triple("getArmorInventoryList", "()Ljava/lang/Iterable;", pub),
                    Triple("addItemStackToInventory", "(Lnet/minecraft/item/ItemStack;)Z", pub),
                )),
                ClassSpec("net.minecraft.util.DamageSource"),
                ClassSpec("net.minecraftforge.event.entity.living.LivingAttackEvent", superName = "net.minecraftforge.event.entity.living.LivingEvent", methods = listOf(
                    Triple("getSource", "()Lnet/minecraft/util/DamageSource;", pub),
                    Triple("getAmount", "()F", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.RenderLivingEvent", methods = listOf(
                    Triple("getEntity", "()Lnet/minecraft/entity/EntityLivingBase;", pub),
                    Triple("getX", "()D", pub),
                )),
                ClassSpec("org.apache.logging.log4j.Logger", isInterface = true, methods = listOf(
                    Triple("info", "(Ljava/lang/String;)V", pub),
                )),
                ClassSpec("net.minecraftforge.fml.common.FMLLog", fields = listOf(
                    Triple("log", "Lorg/apache/logging/log4j/Logger;", pubStat),
                ), methods = listOf(
                    Triple("info", "(Ljava/lang/String;[Ljava/lang/Object;)V", pubStat or AccessFlag.VARARGS),
                )),
                ClassSpec("net.minecraft.client.util.ITooltipFlag", isInterface = true, methods = listOf(
                    Triple("isAdvanced", "()Z", pub),
                )),
                ClassSpec("net.minecraftforge.fml.relauncher.ReflectionHelper", methods = listOf(
                    Triple("findMethod", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;", pubStat or AccessFlag.VARARGS),
                )),
                ClassSpec("net.minecraftforge.fml.common.ObfuscationReflectionHelper", methods = listOf(
                    Triple("findField", "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;", pubStat),
                )),
                ClassSpec("net.minecraft.command.CommandBase", interfaces = listOf("net.minecraft.command.ICommand"), methods = listOf(
                    Triple("notifyCommandListener", "(Lnet/minecraft/command/ICommandSender;Lnet/minecraft/command/ICommand;Ljava/lang/String;[Ljava/lang/Object;)V", pubStat or AccessFlag.VARARGS),
                    Triple("getPlayer", "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/command/ICommandSender;Ljava/lang/String;)Lnet/minecraft/entity/player/EntityPlayer;", pubStat),
                )),
                ClassSpec("net.minecraftforge.event.entity.living.LivingEvent", methods = listOf(
                    Triple("getEntityLiving", "()Lnet/minecraft/entity/EntityLivingBase;", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.living.LivingHurtEvent", superName = "net.minecraftforge.event.entity.living.LivingEvent", methods = listOf(
                    Triple("getAmount", "()F", pub),
                    Triple("setAmount", "(F)V", pub),
                )),
                ClassSpec("net.minecraftforge.event.ServerChatEvent", methods = listOf(
                    Triple("getMessage", "()Ljava/lang/String;", pub),
                    Triple("getUsername", "()Ljava/lang/String;", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.EntityViewRenderEvent", methods = listOf(
                    Triple("getState", "()Lnet/minecraft/block/state/IBlockState;", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.EntityViewRenderEvent\$CameraSetup", superName = "net.minecraftforge.client.event.EntityViewRenderEvent", methods = listOf(
                    Triple("getYaw", "()F", pub),
                    Triple("setYaw", "(F)V", pub),
                    Triple("setPitch", "(F)V", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.EntityViewRenderEvent\$FogDensity", superName = "net.minecraftforge.client.event.EntityViewRenderEvent", methods = listOf(
                    Triple("getDensity", "()F", pub),
                    Triple("setDensity", "(F)V", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.EntityViewRenderEvent\$FogColors", superName = "net.minecraftforge.client.event.EntityViewRenderEvent", methods = listOf(
                    Triple("getRed", "()F", pub),
                    Triple("setRed", "(F)V", pub),
                )),
                ClassSpec("net.minecraft.client.renderer.GlStateManager\$FogMode", superName = "java.lang.Enum", fields = listOf(
                    Triple("LINEAR", "Lnet/minecraft/client/renderer/GlStateManager\$FogMode;", pubStat or AccessFlag.ENUM),
                    Triple("EXP", "Lnet/minecraft/client/renderer/GlStateManager\$FogMode;", pubStat or AccessFlag.ENUM),
                    Triple("EXP2", "Lnet/minecraft/client/renderer/GlStateManager\$FogMode;", pubStat or AccessFlag.ENUM),
                )),
                ClassSpec("net.minecraft.client.renderer.GlStateManager\$SourceFactor", superName = "java.lang.Enum", fields = listOf(
                    Triple("ONE", "Lnet/minecraft/client/renderer/GlStateManager\$SourceFactor;", pubStat or AccessFlag.ENUM),
                    Triple("SRC_ALPHA", "Lnet/minecraft/client/renderer/GlStateManager\$SourceFactor;", pubStat or AccessFlag.ENUM),
                )),
                ClassSpec("net.minecraft.client.renderer.GlStateManager\$DestFactor", superName = "java.lang.Enum", fields = listOf(
                    Triple("ZERO", "Lnet/minecraft/client/renderer/GlStateManager\$DestFactor;", pubStat or AccessFlag.ENUM),
                    Triple("ONE_MINUS_SRC_ALPHA", "Lnet/minecraft/client/renderer/GlStateManager\$DestFactor;", pubStat or AccessFlag.ENUM),
                )),
                ClassSpec("net.minecraft.client.renderer.GlStateManager", methods = listOf(
                    Triple("setFog", "(Lnet/minecraft/client/renderer/GlStateManager\$FogMode;)V", pubStat),
                    Triple("blendFunc", "(Lnet/minecraft/client/renderer/GlStateManager\$SourceFactor;Lnet/minecraft/client/renderer/GlStateManager\$DestFactor;)V", pubStat),
                    Triple("tryBlendFuncSeparate", "(Lnet/minecraft/client/renderer/GlStateManager\$SourceFactor;Lnet/minecraft/client/renderer/GlStateManager\$DestFactor;Lnet/minecraft/client/renderer/GlStateManager\$SourceFactor;Lnet/minecraft/client/renderer/GlStateManager\$DestFactor;)V", pubStat),
                )),
                ClassSpec("net.minecraft.client.particle.Particle", fields = listOf(
                    Triple("prevPosX", "D", AccessFlag.PROTECTED),
                ), methods = listOf(
                    Triple("setExpired", "()V", pub),
                    Triple("isAlive", "()Z", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.player.PlayerEvent\$NameFormat", superName = "net.minecraftforge.event.entity.player.PlayerEvent", methods = listOf(
                    Triple("getUsername", "()Ljava/lang/String;", pub),
                    Triple("getDisplayname", "()Ljava/lang/String;", pub),
                    Triple("setDisplayname", "(Ljava/lang/String;)V", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent", methods = listOf(
                    Triple("getMouseX", "()I", pub),
                    Triple("getMouseY", "()I", pub),
                    Triple("getRenderPartialTicks", "()F", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent\$Post", superName = "net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent"),
                ClassSpec(
                    "net.minecraft.item.ItemStack",
                    fields = listOf(Triple("EMPTY", "Lnet/minecraft/item/ItemStack;", pubStat)),
                    methods = listOf(
                        Triple("isEmpty", "()Z", pub),
                        Triple("getCount", "()I", pub),
                        Triple("setCount", "(I)V", pub),
                        Triple("grow", "(I)V", pub),
                        Triple("shrink", "(I)V", pub),
                        Triple("copy", "()Lnet/minecraft/item/ItemStack;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.world.chunk.IChunkProvider", isInterface = true),
                ClassSpec("net.minecraft.world.gen.IChunkGenerator", isInterface = true),
                ClassSpec("net.minecraftforge.fml.common.IWorldGenerator", isInterface = true),
                ClassSpec("net.minecraftforge.fml.common.Mod", isInterface = true),
                ClassSpec("net.minecraft.advancements.Advancement"),
                ClassSpec("net.minecraft.world.storage.loot.LootTable"),
                ClassSpec("net.minecraft.item.ItemElytra"),
                ClassSpec("net.minecraftforge.common.config.Config", isInterface = true),
                ClassSpec("net.minecraftforge.common.config.ConfigManager", methods = listOf(
                    Triple("sync", "(Ljava/lang/String;Lnet/minecraftforge/common/config/Config\$Type;)V", pubStat),
                )),
                ClassSpec("net.minecraftforge.common.config.Configuration"),
                ClassSpec("net.minecraftforge.common.config.ConfigElement"),
                ClassSpec("net.minecraftforge.fml.common.event.FMLPreInitializationEvent", methods = listOf(
                    Triple("getSuggestedConfigurationFile", "()Ljava/io/File;", pub),
                    Triple("getModConfigurationDirectory", "()Ljava/io/File;", pub),
                    Triple("getSide", "()Lnet/minecraftforge/fml/relauncher/Side;", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.EntityTravelToDimensionEvent", methods = listOf(
                    Triple("getDimension", "()I", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.player.FillBucketEvent", methods = listOf(
                    Triple("getEmptyBucket", "()Lnet/minecraft/item/ItemStack;", pub),
                    Triple("getWorld", "()Lnet/minecraft/world/World;", pub),
                    Triple("getTarget", "()Lnet/minecraft/util/math/RayTraceResult;", pub),
                    Triple("getFilledBucket", "()Lnet/minecraft/item/ItemStack;", pub),
                    Triple("setFilledBucket", "(Lnet/minecraft/item/ItemStack;)V", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.MouseEvent", methods = listOf(
                    Triple("getButton", "()I", pub),
                    Triple("isButtonstate", "()Z", pub),
                )),
                ClassSpec("net.minecraftforge.fml.common.network.FMLNetworkEvent", methods = listOf(
                    Triple("getManager", "()Ljava/lang/Object;", pub),
                )),
                ClassSpec(
                    "net.minecraftforge.common.config.Property",
                    methods = listOf(
                        Triple("getComment", "()Ljava/lang/String;", pub),
                        Triple("setComment", "(Ljava/lang/String;)V", pub),
                    ),
                ),
                ClassSpec(
                    "net.minecraftforge.fml.client.event.ConfigChangedEvent",
                    methods = listOf(Triple("getModID", "()Ljava/lang/String;", pub)),
                ),
                ClassSpec(
                    "net.minecraftforge.fml.client.event.ConfigChangedEvent\$OnConfigChangedEvent",
                    superName = "net.minecraftforge.fml.client.event.ConfigChangedEvent",
                ),
                ClassSpec(
                    "net.minecraftforge.event.entity.player.ItemTooltipEvent",
                    methods = listOf(
                        Triple("getItemStack", "()Lnet/minecraft/item/ItemStack;", pub),
                        Triple("getToolTip", "()Ljava/util/List;", pub),
                        Triple("getFlags", "()Lnet/minecraft/client/util/ITooltipFlag;", pub),
                    ),
                ),
                ClassSpec(
                    "net.minecraft.world.WorldProvider",
                    methods = listOf(
                        Triple("getDimension", "()I", pub),
                        Triple("getBiomeForCoords", "(Lnet/minecraft/util/math/BlockPos;)Lnet/minecraft/world/biome/Biome;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.entity.EntityList", methods = listOf(
                    Triple("getKey", "(Lnet/minecraft/entity/Entity;)Ljava/lang/Object;", pubStat),
                )),
                ClassSpec("net.minecraft.item.Item", methods = listOf(
                    Triple("getCreatorModId", "(Lnet/minecraft/item/ItemStack;)Ljava/lang/String;", pub),
                    Triple("getRegistryName", "()Lnet/minecraft/util/ResourceLocation;", pub),
                )),
                ClassSpec("net.minecraft.server.management.PlayerList"),
                ClassSpec("net.minecraft.command.ServerCommandManager"),
                ClassSpec(
                    "net.minecraft.server.MinecraftServer",
                    fields = listOf(
                        Triple("commandManager", "Lnet/minecraft/command/ServerCommandManager;", pub),
                    ),
                    methods = listOf(
                        Triple("getPlayerList", "()Lnet/minecraft/server/management/PlayerList;", pub),
                        Triple("createCommandManager", "()Lnet/minecraft/command/ServerCommandManager;", pub),
                    ),
                ),
                ClassSpec("net.minecraftforge.fml.common.eventhandler.SubscribeEvent", isInterface = true),
                ClassSpec("net.minecraftforge.event.entity.player.PlayerEvent", methods = listOf(
                    Triple("getEntityPlayer", "()Lnet/minecraft/entity/player/EntityPlayer;", pub),
                )),
                ClassSpec(
                    "net.minecraftforge.event.entity.player.PlayerInteractEvent",
                    superName = "net.minecraftforge.event.entity.player.PlayerEvent",
                    methods = listOf(
                        Triple("getWorld", "()Lnet/minecraft/world/World;", pub),
                        Triple("getPos", "()Lnet/minecraft/util/math/BlockPos;", pub),
                    ),
                ),
                ClassSpec(
                    "net.minecraftforge.event.entity.player.PlayerInteractEvent\$RightClickBlock",
                    superName = "net.minecraftforge.event.entity.player.PlayerInteractEvent",
                    methods = listOf(Triple("getHand", "()Lnet/minecraft/util/EnumHand;", pub)),
                ),
                ClassSpec(
                    "net.minecraftforge.event.entity.player.PlayerInteractEvent\$RightClickItem",
                    superName = "net.minecraftforge.event.entity.player.PlayerInteractEvent",
                ),
                ClassSpec(
                    "net.minecraftforge.event.entity.player.PlayerInteractEvent\$RightClickEmpty",
                    superName = "net.minecraftforge.event.entity.player.PlayerInteractEvent",
                ),
                ClassSpec("net.minecraftforge.fml.relauncher.IFMLLoadingPlugin", isInterface = true),
                ClassSpec("net.minecraft.command.ICommand", isInterface = true, methods = listOf(
                    Triple("getName", "()Ljava/lang/String;", pub),
                    Triple("execute", "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/command/ICommandSender;[Ljava/lang/String;)V", pub),
                    Triple("checkPermission", "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/command/ICommandSender;)Z", pub),
                )),
                ClassSpec("net.minecraft.client.gui.FontRenderer"),
                ClassSpec("net.minecraft.client.gui.GuiScreen", fields = listOf(
                    Triple("selectedButton", "Lnet/minecraft/client/gui/GuiButton;", pub),
                    Triple("fontRenderer", "Lnet/minecraft/client/gui/FontRenderer;", AccessFlag.PROTECTED),
                )),
                ClassSpec("net.minecraft.client.Minecraft"),
                ClassSpec(
                    "net.minecraft.client.gui.GuiButton",
                    fields = listOf(Triple("BUTTON_TEXTURES", "Lnet/minecraft/util/ResourceLocation;", pubStat)),
                    methods = listOf(Triple("drawButton", "(Lnet/minecraft/client/Minecraft;IIF)V", pub)),
                ),
                ClassSpec("net.minecraft.client.settings.GameSettings\$Options"),
                ClassSpec(
                    "net.minecraft.client.gui.GuiOptionsRowList",
                    methods = listOf(
                        Triple(
                            "createButton",
                            "(Lnet/minecraft/client/Minecraft;IILnet/minecraft/client/settings/GameSettings\$Options;)Lnet/minecraft/client/gui/GuiButton;",
                            AccessFlag.PRIVATE,
                        ),
                    ),
                ),
                ClassSpec("net.minecraft.client.gui.GuiListExtended\$IGuiListEntry", isInterface = true, methods = listOf(
                    Triple("drawEntry", "(IIIIIIIZF)V", pub),
                )),
                ClassSpec("net.minecraft.client.gui.GuiSlot", methods = listOf(
                    Triple("drawSlot", "(IIIIIIF)V", AccessFlag.PROTECTED or AccessFlag.ABSTRACT),
                )),
                ClassSpec(
                    "net.minecraftforge.client.event.GuiOpenEvent",
                    methods = listOf(
                        Triple("getGui", "()Lnet/minecraft/client/gui/GuiScreen;", pub),
                        Triple("setGui", "(Lnet/minecraft/client/gui/GuiScreen;)V", pub),
                    ),
                ),
                ClassSpec("net.minecraftforge.fml.client.IModGuiFactory", isInterface = true),
                ClassSpec("mcp.MethodsReturnNonnullByDefault", isInterface = true),
                ClassSpec("net.minecraft.network.datasync.DataParameter"),
                ClassSpec("net.minecraft.potion.PotionUtils"),
                ClassSpec("net.minecraftforge.client.settings.KeyConflictContext"),
                ClassSpec("net.minecraftforge.event.RegistryEvent"),
                ClassSpec("net.minecraftforge.energy.IEnergyStorage", isInterface = true),
                ClassSpec("net.minecraftforge.fluids.capability.CapabilityFluidHandler"),
            ),
        )
        val tgtJar = writeJar(
            dir.resolve("sdk-1.8.9.jar"),
            listOf(
                ClassSpec("net.minecraft.util.Vec3i", methods = listOf(
                    Triple("distanceSq", "(DDD)D", pub),
                )),
                ClassSpec("net.minecraft.util.BlockPos", superName = "net.minecraft.util.Vec3i"),
                ClassSpec("net.minecraft.util.Vec3"),
                ClassSpec("net.minecraft.world.ChunkCoordIntPair"),
                ClassSpec("net.minecraft.util.MovingObjectPosition"),
                ClassSpec(
                    "net.minecraft.util.MathHelper",
                    methods = listOf(
                        Triple("clamp_int", "(III)I", pubStat),
                        Triple("clamp_float", "(FFF)F", pubStat),
                        Triple("clamp_double", "(DDD)D", pubStat),
                        Triple("ceiling_float_int", "(F)I", pubStat),
                        Triple("ceiling_double_int", "(D)I", pubStat),
                    ),
                ),
                ClassSpec("net.minecraft.util.IChatComponent", isInterface = true),
                ClassSpec("net.minecraft.util.ChatComponentText", interfaces = listOf("net.minecraft.util.IChatComponent")),
                ClassSpec("net.minecraft.util.EnumChatFormatting"),
                ClassSpec("net.minecraft.util.EnumFacing"),
                ClassSpec("net.minecraft.block.state.IBlockState", isInterface = true),
                ClassSpec("net.minecraft.block.material.Material", fields = listOf(
                    Triple("rock", "Lnet/minecraft/block/material/Material;", pubStat),
                    Triple("water", "Lnet/minecraft/block/material/Material;", pubStat),
                )),
                ClassSpec(
                    "net.minecraft.block.Block",
                    fields = listOf(Triple("soundTypePiston", "Lnet/minecraft/block/Block\$SoundType;", pubStat)),
                    methods = listOf(
                        Triple("setStepSound", "(Lnet/minecraft/block/Block\$SoundType;)Lnet/minecraft/block/Block;", pub),
                        Triple("onBlockActivated", "(Lnet/minecraft/world/World;Lnet/minecraft/util/BlockPos;Lnet/minecraft/block/state/IBlockState;Lnet/minecraft/entity/player/EntityPlayer;Lnet/minecraft/util/EnumFacing;FFF)Z", pub),
                        Triple("getMaterial", "()Lnet/minecraft/block/material/Material;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.world.biome.BiomeGenBase", fields = listOf(Triple("plains", "Lnet/minecraft/world/biome/BiomeGenBase;", pubStat))),
                ClassSpec("net.minecraft.world.biome.BiomeGenBase\$SpawnListEntry"),
                ClassSpec("net.minecraft.nbt.NBTTagCompound"),
                ClassSpec("net.minecraft.world.WorldSavedData", methods = listOf(
                    Triple("writeToNBT", "(Lnet/minecraft/nbt/NBTTagCompound;)V", pub),
                )),
                ClassSpec("net.minecraft.server.management.ServerConfigurationManager"),
                ClassSpec("net.minecraft.command.ServerCommandManager"),
                ClassSpec(
                    "net.minecraft.server.MinecraftServer",
                    fields = listOf(
                        Triple("commandManager", "Lnet/minecraft/command/ServerCommandManager;", AccessFlag.PROTECTED),
                    ),
                    methods = listOf(
                        Triple("getServer", "()Lnet/minecraft/server/MinecraftServer;", pubStat),
                        Triple("getConfigurationManager", "()Lnet/minecraft/server/management/ServerConfigurationManager;", pub),
                        Triple("createNewCommandManager", "()Lnet/minecraft/command/ServerCommandManager;", AccessFlag.PROTECTED),
                    ),
                ),
                ClassSpec("net.minecraftforge.fml.common.eventhandler.SubscribeEvent", isInterface = true),
                ClassSpec("net.minecraftforge.event.entity.player.PlayerEvent", fields = listOf(
                    Triple("entityPlayer", "Lnet/minecraft/entity/player/EntityPlayer;", pub),
                )),
                ClassSpec(
                    "net.minecraftforge.event.entity.player.PlayerInteractEvent",
                    superName = "net.minecraftforge.event.entity.player.PlayerEvent",
                    fields = listOf(
                        Triple("action", "Ljava/lang/Object;", pub),
                        Triple("world", "Lnet/minecraft/world/World;", pub),
                        Triple("pos", "Lnet/minecraft/util/BlockPos;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.potion.Potion", fields = listOf(Triple("moveSpeed", "Lnet/minecraft/potion/Potion;", pubStat)), methods = listOf(
                    Triple("getId", "()I", pub),
                )),
                ClassSpec("net.minecraft.potion.PotionEffect", methods = listOf(
                    Triple("<init>", "(II)V", pub),
                    Triple("<init>", "(III)V", pub),
                    Triple("<init>", "(IIIZZ)V", pub),
                    Triple("<init>", "(Lnet/minecraft/potion/PotionEffect;)V", pub),
                )),
                ClassSpec("net.minecraft.enchantment.Enchantment", fields = listOf(Triple("sharpness", "Lnet/minecraft/enchantment/Enchantment;", pubStat))),
                ClassSpec("net.minecraft.world.IBlockAccess", isInterface = true),
                ClassSpec(
                    "net.minecraft.world.World",
                    interfaces = listOf("net.minecraft.world.IBlockAccess"),
                    methods = listOf(
                        Triple("spawnEntityInWorld", "(Lnet/minecraft/entity/Entity;)Z", pub),
                        Triple("spawnEntity", "(Ljava/lang/String;)Z", pub),
                        Triple("getBiomeGenForCoords", "(Lnet/minecraft/util/BlockPos;)Lnet/minecraft/world/biome/BiomeGenBase;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.command.ICommandSender", isInterface = true, methods = listOf(Triple("addChatMessage", "(Lnet/minecraft/util/IChatComponent;)V", pub))),
                ClassSpec("net.minecraft.entity.Entity", fields = listOf(
                    Triple("worldObj", "Lnet/minecraft/world/World;", pub),
                    Triple("prevPosX", "D", pub),
                ), methods = listOf(
                    Triple("dropItem", "(Lnet/minecraft/item/Item;I)Lnet/minecraft/entity/item/EntityItem;", pub),
                    Triple("travelToDimension", "(I)V", pub),
                    Triple("getUniqueID", "()Ljava/util/UUID;", pub),
                    Triple("setDead", "()V", pub),
                    Triple("isEntityAlive", "()Z", pub),
                )),
                ClassSpec("net.minecraft.client.particle.EntityFX", superName = "net.minecraft.entity.Entity"),
                ClassSpec("net.minecraft.client.renderer.GlStateManager", methods = listOf(
                    Triple("setFog", "(I)V", pubStat),
                    Triple("blendFunc", "(II)V", pubStat),
                    Triple("tryBlendFuncSeparate", "(IIII)V", pubStat),
                )),
                ClassSpec("net.minecraft.client.renderer.entity.RenderManager", methods = listOf(
                    Triple("doRenderEntity", "(Lnet/minecraft/entity/Entity;DDDFFZ)Z", pub),
                )),
                ClassSpec("net.minecraft.client.gui.GuiShareToLan", superName = "net.minecraft.client.gui.GuiScreen", fields = listOf(
                    Triple("field_146596_f", "Lnet/minecraft/client/gui/GuiButton;", AccessFlag.PRIVATE),
                    Triple("field_146597_g", "Lnet/minecraft/client/gui/GuiButton;", AccessFlag.PRIVATE),
                )),
                ClassSpec("net.minecraft.client.resources.ResourcePackRepository\$Entry"),
                ClassSpec("net.minecraft.client.resources.ResourcePackListEntryFound", methods = listOf(
                    Triple("func_148318_i", "()Lnet/minecraft/client/resources/ResourcePackRepository\$Entry;", pub),
                )),
                ClassSpec("net.minecraft.world.Explosion"),
                ClassSpec("net.minecraftforge.event.world.ExplosionEvent", fields = listOf(
                    Triple("world", "Lnet/minecraft/world/World;", pub),
                    Triple("explosion", "Lnet/minecraft/world/Explosion;", pub),
                )),
                ClassSpec("net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent", fields = listOf(
                    Triple("isDirectory", "Z", pub),
                    Triple("source", "Ljava/io/File;", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.player.EntityInteractEvent", superName = "net.minecraftforge.event.entity.player.PlayerEvent", fields = listOf(
                    Triple("target", "Lnet/minecraft/entity/Entity;", pub),
                )),
                ClassSpec("net.minecraft.network.NetHandlerPlayServer", methods = listOf(
                    Triple("kickPlayerFromServer", "(Ljava/lang/String;)V", pub),
                )),
                ClassSpec("io.netty.buffer.ByteBuf", methods = listOf(
                    Triple("writeBytes", "([B)Lio/netty/buffer/ByteBuf;", pub),
                )),
                ClassSpec("net.minecraft.util.ResourceLocation"),
                ClassSpec("net.minecraft.entity.item.EntityItem"),
                ClassSpec("net.minecraft.entity.EntityLivingBase", superName = "net.minecraft.entity.Entity"),
                ClassSpec("net.minecraft.entity.player.InventoryPlayer", methods = listOf(
                    Triple("addItemStackToInventory", "(Lnet/minecraft/item/ItemStack;)Z", pub),
                )),
                ClassSpec("net.minecraft.entity.player.EntityPlayer", superName = "net.minecraft.entity.EntityLivingBase", interfaces = listOf("net.minecraft.command.ICommandSender"), fields = listOf(
                    Triple("inventory", "Lnet/minecraft/entity/player/InventoryPlayer;", pub),
                ), methods = listOf(
                    Triple("getCurrentEquippedItem", "()Lnet/minecraft/item/ItemStack;", pub),
                    Triple("dropOneItem", "(Z)Lnet/minecraft/entity/item/EntityItem;", pub),
                    Triple("dropPlayerItemWithRandomChoice", "(Lnet/minecraft/item/ItemStack;Z)Lnet/minecraft/entity/item/EntityItem;", pub),
                    Triple("getInventory", "()[Lnet/minecraft/item/ItemStack;", pub),
                )),
                ClassSpec("net.minecraft.util.DamageSource"),
                ClassSpec("net.minecraftforge.event.entity.living.LivingAttackEvent", superName = "net.minecraftforge.event.entity.living.LivingEvent", fields = listOf(
                    Triple("source", "Lnet/minecraft/util/DamageSource;", pub),
                    Triple("ammount", "F", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.RenderLivingEvent", fields = listOf(
                    Triple("entity", "Lnet/minecraft/entity/EntityLivingBase;", pub),
                    Triple("x", "D", pub),
                )),
                ClassSpec("org.apache.logging.log4j.Logger", isInterface = true, methods = listOf(
                    Triple("info", "(Ljava/lang/String;)V", pub),
                )),
                ClassSpec("net.minecraftforge.fml.common.FMLLog", methods = listOf(
                    Triple("getLogger", "()Lorg/apache/logging/log4j/Logger;", pubStat),
                    Triple("info", "(Ljava/lang/String;[Ljava/lang/Object;)V", pubStat or AccessFlag.VARARGS),
                )),
                ClassSpec("net.minecraftforge.fml.relauncher.ReflectionHelper", methods = listOf(
                    Triple("findMethod", "(Ljava/lang/Class;Ljava/lang/Object;[Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;", pubStat or AccessFlag.VARARGS),
                    Triple("findField", "(Ljava/lang/Class;[Ljava/lang/String;)Ljava/lang/reflect/Field;", pubStat or AccessFlag.VARARGS),
                )),
                ClassSpec("net.minecraftforge.fml.common.ObfuscationReflectionHelper", methods = listOf(
                    Triple("remapFieldNames", "(Ljava/lang/String;[Ljava/lang/String;)[Ljava/lang/String;", pubStat or AccessFlag.VARARGS),
                )),
                ClassSpec("net.minecraft.command.CommandBase", interfaces = listOf("net.minecraft.command.ICommand"), methods = listOf(
                    Triple("notifyOperators", "(Lnet/minecraft/command/ICommandSender;Lnet/minecraft/command/ICommand;Ljava/lang/String;[Ljava/lang/Object;)V", pubStat or AccessFlag.VARARGS),
                    Triple("getPlayer", "(Lnet/minecraft/command/ICommandSender;Ljava/lang/String;)Lnet/minecraft/entity/player/EntityPlayer;", pubStat),
                )),
                ClassSpec("net.minecraftforge.event.entity.living.LivingEvent", fields = listOf(
                    Triple("entityLiving", "Lnet/minecraft/entity/EntityLivingBase;", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.living.LivingHurtEvent", superName = "net.minecraftforge.event.entity.living.LivingEvent", fields = listOf(
                    Triple("ammount", "F", pub),
                )),
                ClassSpec("net.minecraftforge.event.ServerChatEvent", fields = listOf(
                    Triple("message", "Ljava/lang/String;", pub),
                    Triple("username", "Ljava/lang/String;", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.EntityViewRenderEvent", fields = listOf(
                    Triple("block", "Lnet/minecraft/block/Block;", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.EntityViewRenderEvent\$CameraSetup", superName = "net.minecraftforge.client.event.EntityViewRenderEvent", fields = listOf(
                    Triple("yaw", "F", pub),
                    Triple("pitch", "F", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.EntityViewRenderEvent\$FogDensity", superName = "net.minecraftforge.client.event.EntityViewRenderEvent", fields = listOf(
                    Triple("density", "F", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.EntityViewRenderEvent\$FogColors", superName = "net.minecraftforge.client.event.EntityViewRenderEvent", fields = listOf(
                    Triple("red", "F", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.player.PlayerEvent\$NameFormat", superName = "net.minecraftforge.event.entity.player.PlayerEvent", fields = listOf(
                    Triple("username", "Ljava/lang/String;", pub),
                    Triple("displayname", "Ljava/lang/String;", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent", fields = listOf(
                    Triple("mouseX", "I", pub),
                    Triple("mouseY", "I", pub),
                    Triple("renderPartialTicks", "F", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent\$Post", superName = "net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent"),
                ClassSpec("net.minecraft.entity.EntityList"),
                ClassSpec("net.minecraft.item.ItemStack", fields = listOf(Triple("stackSize", "I", pub)), methods = listOf(
                    Triple("copy", "()Lnet/minecraft/item/ItemStack;", pub),
                )),
                ClassSpec("net.minecraft.world.chunk.IChunkProvider", isInterface = true),
                ClassSpec("net.minecraftforge.fml.common.IWorldGenerator", isInterface = true),
                ClassSpec("net.minecraftforge.fml.common.Mod", isInterface = true),
                ClassSpec(
                    "net.minecraftforge.common.config.Configuration",
                    methods = listOf(
                        Triple("load", "()V", pub),
                        Triple("save", "()V", pub),
                        Triple("hasChanged", "()Z", pub),
                        Triple("getBoolean", "(Ljava/lang/String;Ljava/lang/String;ZLjava/lang/String;)Z", pub),
                        Triple("getInt", "(Ljava/lang/String;Ljava/lang/String;IIILjava/lang/String;)I", pub),
                        Triple("getFloat", "(Ljava/lang/String;Ljava/lang/String;FFFLjava/lang/String;)F", pub),
                        Triple("getString", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", pub),
                        Triple("getStringList", "(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;Ljava/lang/String;)[Ljava/lang/String;", pub),
                    ),
                ),
                ClassSpec("net.minecraftforge.common.config.ConfigElement"),
                ClassSpec(
                    "net.minecraftforge.fml.common.eventhandler.EventBus",
                    methods = listOf(Triple("register", "(Ljava/lang/Object;)V", pub)),
                ),
                ClassSpec(
                    "net.minecraftforge.common.MinecraftForge",
                    fields = listOf(Triple("EVENT_BUS", "Lnet/minecraftforge/fml/common/eventhandler/EventBus;", pubStat)),
                ),
                ClassSpec("net.minecraftforge.fml.common.event.FMLPreInitializationEvent", methods = listOf(
                    Triple("getSuggestedConfigurationFile", "()Ljava/io/File;", pub),
                    Triple("getModConfigurationDirectory", "()Ljava/io/File;", pub),
                    Triple("getSide", "()Lnet/minecraftforge/fml/relauncher/Side;", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.EntityTravelToDimensionEvent", fields = listOf(
                    Triple("dimension", "I", pub),
                )),
                ClassSpec("net.minecraftforge.event.entity.player.FillBucketEvent", fields = listOf(
                    Triple("current", "Lnet/minecraft/item/ItemStack;", pub),
                    Triple("world", "Lnet/minecraft/world/World;", pub),
                    Triple("target", "Lnet/minecraft/util/MovingObjectPosition;", pub),
                    Triple("result", "Lnet/minecraft/item/ItemStack;", pub),
                )),
                ClassSpec("net.minecraftforge.client.event.MouseEvent", fields = listOf(
                    Triple("button", "I", pub),
                    Triple("buttonstate", "Z", pub),
                )),
                ClassSpec("net.minecraftforge.fml.common.network.FMLNetworkEvent", fields = listOf(
                    Triple("manager", "Ljava/lang/Object;", pub),
                )),
                ClassSpec(
                    "net.minecraftforge.common.config.Property",
                    fields = listOf(Triple("comment", "Ljava/lang/String;", pub)),
                ),
                ClassSpec(
                    "net.minecraftforge.fml.client.event.ConfigChangedEvent",
                    fields = listOf(Triple("modID", "Ljava/lang/String;", pub)),
                ),
                ClassSpec(
                    "net.minecraftforge.fml.client.event.ConfigChangedEvent\$OnConfigChangedEvent",
                    superName = "net.minecraftforge.fml.client.event.ConfigChangedEvent",
                ),
                ClassSpec(
                    "net.minecraftforge.event.entity.player.ItemTooltipEvent",
                    fields = listOf(
                        Triple("itemStack", "Lnet/minecraft/item/ItemStack;", pub),
                        Triple("toolTip", "Ljava/util/List;", pub),
                        Triple("showAdvancedItemTooltips", "Z", pub),
                    ),
                ),
                ClassSpec(
                    "net.minecraft.world.WorldProvider",
                    methods = listOf(
                        Triple("getDimensionId", "()I", pub),
                        Triple("getBiomeGenForCoords", "(Lnet/minecraft/util/BlockPos;)Lnet/minecraft/world/biome/BiomeGenBase;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.item.Item", methods = listOf(
                    Triple("getRegistryName", "()Ljava/lang/String;", pub),
                )),
                ClassSpec("net.minecraftforge.fml.common.registry.GameRegistry\$UniqueIdentifier", fields = listOf(Triple("modId", "Ljava/lang/String;", pub))),
                ClassSpec("net.minecraftforge.fml.common.registry.GameRegistry", methods = listOf(
                    Triple("findUniqueIdentifierFor", "(Lnet/minecraft/item/Item;)Lnet/minecraftforge/fml/common/registry/GameRegistry\$UniqueIdentifier;", pubStat),
                )),
                ClassSpec("net.minecraft.command.ICommand", isInterface = true, methods = listOf(
                    Triple("getCommandName", "()Ljava/lang/String;", pub),
                    Triple("canCommandSenderUseCommand", "(Lnet/minecraft/command/ICommandSender;)Z", pub),
                )),
                ClassSpec("net.minecraft.client.gui.FontRenderer"),
                ClassSpec("net.minecraft.client.gui.GuiScreen", fields = listOf(
                    Triple("selectedButton", "Lnet/minecraft/client/gui/GuiButton;", AccessFlag.PRIVATE),
                    Triple("fontRendererObj", "Lnet/minecraft/client/gui/FontRenderer;", AccessFlag.PROTECTED),
                )),
                ClassSpec("net.minecraft.client.Minecraft"),
                ClassSpec(
                    "net.minecraft.client.gui.GuiButton",
                    fields = listOf(Triple("buttonTextures", "Lnet/minecraft/util/ResourceLocation;", pubStat)),
                    methods = listOf(Triple("drawButton", "(Lnet/minecraft/client/Minecraft;II)V", pub)),
                ),
                ClassSpec("net.minecraft.client.settings.GameSettings\$Options"),
                ClassSpec(
                    "net.minecraft.client.gui.GuiOptionsRowList",
                    methods = listOf(
                        Triple(
                            "func_148182_a",
                            "(Lnet/minecraft/client/Minecraft;IILnet/minecraft/client/settings/GameSettings\$Options;)Lnet/minecraft/client/gui/GuiButton;",
                            AccessFlag.PRIVATE,
                        ),
                    ),
                ),
                ClassSpec("net.minecraft.client.gui.GuiListExtended\$IGuiListEntry", isInterface = true, methods = listOf(
                    Triple("drawEntry", "(IIIIIIIZ)V", pub),
                )),
                ClassSpec("net.minecraft.client.gui.GuiSlot", methods = listOf(
                    Triple("drawSlot", "(IIIIII)V", AccessFlag.PROTECTED or AccessFlag.ABSTRACT),
                )),
                ClassSpec(
                    "net.minecraftforge.client.event.GuiOpenEvent",
                    fields = listOf(Triple("gui", "Lnet/minecraft/client/gui/GuiScreen;", pub)),
                ),
                ClassSpec("net.minecraftforge.fml.client.IModGuiFactory", isInterface = true, methods = listOf(
                    Triple("mainConfigGuiClass", "()Ljava/lang/Class;", pub),
                )),
            ),
        )
        fun sha256(p: Path): String =
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        val lock = dir.resolve("sdk.json")
        Files.writeString(
            lock,
            """{"schema":"modporter.sdk-pair.v1","route":"forge-1.12.2-to-forge-1.8.9","source":{"path":"${srcJar.fileName}","sha256":"${sha256(srcJar)}"},"target":{"path":"${tgtJar.fileName}","sha256":"${sha256(tgtJar)}"},"sourceClasspath":[],"targetClasspath":[]}""",
            UTF_8,
        )
        val route = assertNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.8.9"))
        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        return assertNotNull(SdkPair.resolve(lock, MigrationEngine.context(plan, allowExperimental = true)))
    }

    @Test
    fun `route registration enforces experimental flag and sdk-pair requirement`() {
        val route = assertNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.8.9"))
        assertEquals(PlatformCoordinate("forge", "1.12.2"), route.source)
        assertEquals(PlatformCoordinate("forge", "1.8.9"), route.target)
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        assertTrue(RulePacks.descriptor("forge1122-forge189").requiresSdkPair)

        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        assertEquals(1, plan.steps.size)
        assertFailsWith<IllegalArgumentException> {
            MigrationEngine.context(plan, allowExperimental = false)
        }
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        assertFailsWith<IllegalArgumentException> {
            SdkPair.resolve(null, ctx)
        }
    }

    @Test
    fun `all rename tables are injective have full JVM descriptors and zero anonymous classes`() {
        val mappings = Forge1122BackportMappings.INSTANCE
        val anonRe = Regex("""\$\d+(?:$|\$)""")
        val fullMethodDesc = Regex("""^\([^)]*\)(?:V|\[*(?:[BCDFIJSZ]|L[^;]+;))$""")
        val fieldDesc = Regex("""^\[*(?:[BCDFIJSZ]|L[^;]+;)$""")

        assertTrue(mappings.classRenames.size >= 300, "Expected verified injective class rename table")
        assertEquals(mappings.classRenames.size, mappings.classRenames.values.toSet().size, "Targets must be unique (injective)")
        assertTrue(mappings.classRenames.keys.none { anonRe.containsMatchIn(it) })
        assertTrue(mappings.classRenames.values.none { anonRe.containsMatchIn(it) })
        assertFalse("net.minecraft.client.gui.inventory.GuiEditStructure" in mappings.classRenames)

        assertTrue(mappings.fieldRenames.size >= 600, "Expected verified field rename table")
        assertTrue(mappings.fieldRenames.values.none { anonRe.containsMatchIn(it.owner1122) })
        assertTrue(mappings.fieldRenames.values.all { fieldDesc.matches(it.descriptor1122) })

        val allMethods = mappings.methodRenames.values.flatten()
        assertTrue(allMethods.size >= 500, "Expected verified method rename table")
        assertTrue(allMethods.none { anonRe.containsMatchIn(it.owner1122) }, "Anonymous inner classes forbidden in method-renames")
        assertTrue(allMethods.all { fullMethodDesc.matches(it.descriptor1122) && fullMethodDesc.matches(it.descriptor189) })

        assertTrue(mappings.srgToMcpFields.size >= 4000, "Expected pinned MCP stable_22 SRG->MCP field map")
        assertTrue(mappings.srgToMcpMethods.size >= 4000, "Expected pinned MCP stable_22 SRG->MCP method map")
        assertEquals("selectedButton", mappings.srgToMcpFields["field_146290_a"])
    }

    @Test
    fun `gradle build pass rewrites clean FG3 builds preserves AT and refuses kts unmapped deps and repos atomically`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val pass = Forge1122ToForge189GradleBuildPass(ctx)

        // 1. Clean standalone FG3 build with AT declaration
        val fg3Project = tmp.resolve("fg3")
        Files.createDirectories(fg3Project.resolve("gradle/wrapper"))
        Files.writeString(
            fg3Project.resolve("build.gradle"),
            """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net/' }
        mavenCentral()
    }
    dependencies {
        classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197'
    }
}
plugins {
    id "com.matthewprenger.cursegradle" version "1.4.0"
}
apply plugin: 'net.minecraftforge.gradle'
apply from: 'https://raw.githubusercontent.com/MinecraftModDevelopment/Gradle-Collection/abc/generic/secrets.gradle'
archivesBaseName = 'demo-1.12.2'
// Keep note about original 1.12.2 source intact
minecraft {
    mappings channel: 'snapshot', version: '20171003-1.12'
    accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')
}
dependencies {
    minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860'
}
curseforge {
    apiKey = 0
    project { id = '12345' }
}
task genGitChangelog() {
    exec {
        commandLine 'git', 'log', '-n', '1'
    }
}
task sourceJar(type: Jar) {
    classifier = 'sources'
}
java.toolchain.languageVersion = JavaLanguageVersion.of(8)
sourceSets.all { it.output.resourcesDir = it.output.classesDirs.getFiles().iterator().next() }
sourceSets.each {
    def dir = layout.buildDirectory.file("sourcesSets/${'$'}it.name").get().asFile
    it.output.resourcesDir = dir
    it.java.outputDir = dir
}
""",
            UTF_8,
        )
        Files.writeString(
            fg3Project.resolve("gradle.properties"),
            "minecraft_version=1.12.2\nmcversion=1.12.2\nforge_version=14.23.5.2860\nforgeversion=14.23.5.2860\nmappings_version=snapshot_20171003\n",
            UTF_8,
        )
        Files.writeString(
            fg3Project.resolve("gradle/wrapper/gradle-wrapper.properties"),
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-4.9-bin.zip\n",
            UTF_8,
        )

        val res = pass.apply(fg3Project)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val valRes = Forge1122ToForge189ValidationPass(ctx).apply(fg3Project)
        assertEquals(0, valRes.errorCount, "Validation refusals: ${valRes.refusals}")

        val build = Files.readString(fg3Project.resolve("build.gradle"), UTF_8)
        assertTrue("ForgeGradle:2.1-20211118.174922-42" in build)
        assertTrue("apply plugin: 'net.minecraftforge.gradle.forge'" in build)
        assertTrue("version = '1.8.9-11.15.1.2318-1.8.9'" in build)
        assertTrue("mappings = 'stable_22'" in build)
        assertFalse("accessTransformer =" in build, "FG3 accessTransformer must be lowered out of minecraft block for FG 2.1")
        assertTrue("attributes 'FMLAT': 'accesstransformer.cfg'" in build, "AT declaration must be lowered to FG 2.1 FMLAT manifest")
        assertTrue("archivesBaseName = 'demo-1.8.9'" in build)
        assertTrue("// Keep note about original 1.12.2 source intact" in build, "Must not blindly replace 1.12.2 globally")
        assertTrue("jar.finalizedBy('reobfJar')" in build)
        assertTrue("options.encoding = 'UTF-8'" in build)
        assertFalse("net.minecraftforge:forge:1.12.2" in build)
        assertFalse("cursegradle" in build.lowercase(), "Optional CurseGradle plugin must be stripped")
        assertFalse("curseforge {" in build, "Optional curseforge block must be stripped")
        assertFalse("secrets.gradle" in build, "Optional remote secrets.gradle must be stripped")
        assertTrue("task genGitChangelog() {\n    doLast {" in build, "Configuration-time git exec task must be deferred to doLast")
        assertTrue("sourceJar {\n    classifier = 'sources'" in build, "Built-in FG 2.1 sourceJar must be configured rather than redeclared")
        assertFalse("classesDirs" in build, "FG3/FG5 MDK sourceSets.all merge block must be stripped for Gradle 2.14")
        assertFalse("layout.buildDirectory" in build, "FG3/FG5 MDK sourceSets.each merge block must be stripped for Gradle 2.14")
        assertFalse("java.toolchain.languageVersion" in build, "Java 8 Gradle 6+ toolchain directive must be stripped for Gradle 2.14")

        // Negative: non-Java-8 toolchain must refuse fail-closed
        val java17Proj = tmp.resolve("java17-proj")
        Files.createDirectories(java17Proj)
        val java17Build = "apply plugin: 'net.minecraftforge.gradle'\njava.toolchain.languageVersion = JavaLanguageVersion.of(17)\n"
        Files.writeString(java17Proj.resolve("build.gradle"), java17Build, UTF_8)
        val java17Res = pass.apply(java17Proj)
        assertTrue(java17Res.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_DEP })
        assertEquals(java17Build, Files.readString(java17Proj.resolve("build.gradle"), UTF_8))

        // Negative: local applied dependencies.gradle and Mixin/LiteLoader plugins must refuse fail-closed with zero disk mutation
        val localDepProj = tmp.resolve("local-dep")
        Files.createDirectories(localDepProj)
        val localBuild = "apply plugin: 'net.minecraftforge.gradle.forge'\napply from: 'dependencies.gradle'\n"
        Files.writeString(localDepProj.resolve("build.gradle"), localBuild, UTF_8)
        Files.writeString(localDepProj.resolve("dependencies.gradle"), "dependencies {\n    deobfCompile 'jei:jei_1.12.2:4.8.5.157'\n}\n", UTF_8)
        val localDepRes = pass.apply(localDepProj)
        assertTrue(localDepRes.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_DEP })
        assertEquals(localBuild, Files.readString(localDepProj.resolve("build.gradle"), UTF_8))

        val mixinProj = tmp.resolve("mixin-proj")
        Files.createDirectories(mixinProj)
        val mixinBuild = "plugins {\n    id 'org.ajoberstar.grgit' version '1.3.2'\n}\napply plugin: 'net.minecraftforge.gradle.liteloader'\napply plugin: 'org.spongepowered.mixin'\n"
        Files.writeString(mixinProj.resolve("build.gradle"), mixinBuild, UTF_8)
        val mixinRes = pass.apply(mixinProj)
        assertTrue(mixinRes.refusals.size >= 3, "Expected refusals for grgit, liteloader, and mixin: ${mixinRes.refusals}")
        assertTrue(mixinRes.refusals.any { "org.ajoberstar.grgit" in it.reason })
        assertEquals(mixinBuild, Files.readString(mixinProj.resolve("build.gradle"), UTF_8))

        // Negative: unknown remote apply script must refuse fail-closed
        val remoteScriptProj = tmp.resolve("remote-script")
        Files.createDirectories(remoteScriptProj)
        val remoteOrig = "apply plugin: 'net.minecraftforge.gradle'\napply from: 'https://example.invalid/custom-build.gradle'\n"
        Files.writeString(remoteScriptProj.resolve("build.gradle"), remoteOrig, UTF_8)
        val remoteRes = pass.apply(remoteScriptProj)
        assertTrue(remoteRes.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_REPO })
        assertEquals(remoteOrig, Files.readString(remoteScriptProj.resolve("build.gradle"), UTF_8))

        val props = Files.readString(fg3Project.resolve("gradle.properties"), UTF_8)
        assertTrue("minecraft_version=1.8.9" in props)
        assertTrue("mcversion=1.8.9" in props)
        assertTrue("forgeversion=11.15.1.2318-1.8.9" in props)
        assertTrue("mappings_version=stable_22" in props)

        val wrapper = Files.readString(fg3Project.resolve("gradle/wrapper/gradle-wrapper.properties"), UTF_8)
        assertTrue("gradle-2.14-bin.zip" in wrapper)
        assertTrue(Forge1122ToForge189GradleBuildPass.GRADLE_214_SHA256 in wrapper)

        // 2. Negative: settings.gradle.kts AND build.gradle.kts refused
        val settingsKts = tmp.resolve("settings-kts")
        Files.createDirectories(settingsKts)
        Files.writeString(settingsKts.resolve("settings.gradle.kts"), "rootProject.name = \"demo\"\n", UTF_8)
        Files.writeString(settingsKts.resolve("build.gradle"), "apply plugin: 'net.minecraftforge.gradle'\n", UTF_8)
        val settingsKtsRes = pass.apply(settingsKts)
        assertTrue(settingsKtsRes.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_KTS_REFUSAL })
        assertEquals("apply plugin: 'net.minecraftforge.gradle'\n", Files.readString(settingsKts.resolve("build.gradle"), UTF_8))

        // 3. Negative: fg.deobf + unmapped 3rd-party dependency + unmapped repo refused with ZERO disk mutation
        val badDepProj = tmp.resolve("bad-dep")
        Files.createDirectories(badDepProj.resolve("gradle/wrapper"))
        val origBuild = """buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net/' } }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197' }
}
apply plugin: 'net.minecraftforge.gradle'
repositories { maven { url = 'https://maven.blamejared.com' } }
minecraft { mappings channel: 'snapshot', version: '20171003-1.12' }
dependencies {
    minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860'
    implementation fg.deobf('mezz.jei:jei_1.12.2:4.16.1.302')
}
"""
        val origProps = "minecraft_version=1.12.2\n"
        val origWrap = "distributionUrl=https\\://services.gradle.org/distributions/gradle-4.9-bin.zip\n"
        Files.writeString(badDepProj.resolve("build.gradle"), origBuild, UTF_8)
        Files.writeString(badDepProj.resolve("gradle.properties"), origProps, UTF_8)
        Files.writeString(badDepProj.resolve("gradle/wrapper/gradle-wrapper.properties"), origWrap, UTF_8)

        val badDepRes = pass.apply(badDepProj)
        assertTrue(badDepRes.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_DEP })
        assertTrue(badDepRes.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_REPO })
        // Zero pre-refusal disk mutation across ALL files
        assertEquals(origBuild, Files.readString(badDepProj.resolve("build.gradle"), UTF_8))
        assertEquals(origProps, Files.readString(badDepProj.resolve("gradle.properties"), UTF_8))
        assertEquals(origWrap, Files.readString(badDepProj.resolve("gradle/wrapper/gradle-wrapper.properties"), UTF_8))
    }

    @Test
    fun `resource pass updates clean resources and refuses 1122-only JSON data with zero disk mutation`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val pass = Forge1122ToForge189ResourcePass(ctx)

        val ok = tmp.resolve("res-ok")
        val resRoot = ok.resolve("src/main/resources")
        Files.createDirectories(resRoot.resolve("assets/demo/lang"))
        Files.createDirectories(resRoot.resolve("META-INF"))
        Files.writeString(resRoot.resolve("mcmod.info"), """[{"modid":"demo","mcversion":"1.12.2","requiredMods":["forge@[14.23.5.2860,)"]}]""", UTF_8)
        Files.writeString(resRoot.resolve("pack.mcmeta"), """{"pack":{"pack_format":3}}""", UTF_8)
        Files.writeString(resRoot.resolve("assets/demo/lang/en_us.lang"), "key=val\n", UTF_8)
        Files.writeString(resRoot.resolve("META-INF/demo_at.cfg"), "public net.minecraft.util.math.BlockPos\n", UTF_8)

        val res = pass.apply(ok)
        assertEquals(0, res.errorCount)
        assertEquals(0, Forge1122ToForge189ValidationPass(ctx).apply(ok).errorCount)
        val mcmodOut = Files.readString(resRoot.resolve("mcmod.info"), UTF_8)
        assertTrue("1.8.9" in mcmodOut)
        assertTrue("\"Forge@[11.15.1.2318,)\"" in mcmodOut, "Case-sensitive Forge modid and version bound must be normalized: $mcmodOut")
        assertTrue("\"pack_format\":2" in Files.readString(resRoot.resolve("pack.mcmeta"), UTF_8))
        assertLanguageNames(resRoot.resolve("assets/demo/lang"), "en_US.lang")
        assertTrue("public net.minecraft.util.BlockPos" in Files.readString(resRoot.resolve("META-INF/demo_at.cfg"), UTF_8))

        // Negative: mixed project with valid mcmod/pack/lang + forbidden advancements/loot_tables/recipes -> ZERO disk mutation!
        val bad = tmp.resolve("res-bad")
        val badRoot = bad.resolve("src/main/resources")
        val badAssets = badRoot.resolve("assets/demo")
        Files.createDirectories(badAssets.resolve("lang"))
        Files.createDirectories(badAssets.resolve("advancements"))
        Files.createDirectories(badAssets.resolve("loot_tables"))
        Files.createDirectories(badAssets.resolve("recipes"))
        val origMcmod = """[{"modid":"demo","mcversion":"1.12.2"}]"""
        val origPack = """{"pack":{"pack_format":3}}"""
        Files.writeString(badRoot.resolve("mcmod.info"), origMcmod, UTF_8)
        Files.writeString(badRoot.resolve("pack.mcmeta"), origPack, UTF_8)
        Files.writeString(badAssets.resolve("lang/en_us.lang"), "key=val\n", UTF_8)
        Files.writeString(badAssets.resolve("advancements/root.json"), "{}", UTF_8)
        Files.writeString(badAssets.resolve("loot_tables/chest.json"), "{}", UTF_8)
        Files.writeString(badAssets.resolve("recipes/gear.json"), "{}", UTF_8)

        val badOut = pass.apply(bad)
        assertTrue(badOut.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_ADVANCEMENTS })
        assertTrue(badOut.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_LOOT_TABLES })
        assertTrue(badOut.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_JSON_RECIPES })
        // Zero pre-refusal disk mutation
        assertEquals(origMcmod, Files.readString(badRoot.resolve("mcmod.info"), UTF_8))
        assertEquals(origPack, Files.readString(badRoot.resolve("pack.mcmeta"), UTF_8))
        assertLanguageNames(badAssets.resolve("lang"), "en_us.lang")
    }

    @Test
    fun `typed api pass rewrites descriptor-verified 1122 APIs and leaves non-matching overloads untouched`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val proj = tmp.resolve("mod-ok")
        val pkg = proj.resolve("src/main/java/com/example")
        Files.createDirectories(pkg)
        Files.writeString(
            pkg.resolve("DemoMod.java"),
            """package com.example;

import java.util.Random;
import net.minecraft.block.Block;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Biomes;
import net.minecraft.init.Enchantments;
import net.minecraft.init.MobEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraftforge.fml.common.IWorldGenerator;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.ConfigElement;

@Mod(modid = "demo", acceptedMinecraftVersions = "[1.12.2]", dependencies = "required-after:forge@[14.23.0.2500,);")
public class DemoMod extends Block implements IWorldGenerator {
    public Configuration cfg;
    public ConfigElement cfgElem;
    public DemoMod() {
        super(Material.ROCK);
        this.setSoundType(SoundType.STONE);
    }

    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state, EntityPlayer player,
                                    EnumHand hand, EnumFacing side, float hitX, float hitY, float hitZ) {
        Biome b = world.getBiome(pos);
        Potion p = MobEffects.SPEED;
        Enchantment e = Enchantments.SHARPNESS;
        if (b == Biomes.PLAINS && p != null && e != null) {
            player.sendMessage(new TextComponentString(TextFormatting.GOLD + "ok"));
        }
        return true;
    }

    public int work(ItemStack stack, Entity entity) {
        if (!stack.isEmpty()) {
            stack.grow(2);
            stack.shrink(1);
            stack.setCount(3);
            entity.world.spawnEntity(entity);
            entity.world.spawnEntity("not-an-entity-overload");
            return stack.getCount();
        }
        ItemStack empty = ItemStack.EMPTY;
        int clampedI = MathHelper.clamp(5, 0, 10);
        float clampedF = MathHelper.clamp(0.5f, 0.0f, 1.0f);
        double clampedD = MathHelper.clamp(0.5, 0.0, 1.0);
        int ceilF = MathHelper.ceil(1.5f);
        int ceilD = MathHelper.ceil(1.5);
        return empty == null ? clampedI + ceilF + ceilD + (int) clampedF + (int) clampedD : 1;
    }

    @Override
    public void generate(Random rand, int cx, int cz, World world, IChunkGenerator gen, IChunkProvider prov) {}
}
""",
            UTF_8,
        )
        Files.writeString(
            pkg.resolve("ChatComponentText.java"),
            "package com.example;\npublic class ChatComponentText {}\n",
            UTF_8,
        )
        Files.writeString(
            pkg.resolve("UserHelper.java"),
            """package com.example;

import net.minecraft.util.text.TextComponentString;

public class UserHelper {
    public static final int ROCK = 42;
    public boolean isEmpty() { return false; }
    public int getCount() { return ROCK; }
    public void sendMessage(String s) {}
    public Object makeMcText() { return new TextComponentString("hi"); }
}
""",
            UTF_8,
        )

        val out = typedPass.apply(proj)
        assertEquals(0, out.errorCount, "Unexpected errors/refusals: ${out.errors} ${out.refusals}")
        val valOut = valPass.apply(proj)
        assertEquals(0, valOut.errorCount, "Validation refusals: ${valOut.refusals}")

        val demo = Files.readString(pkg.resolve("DemoMod.java"), UTF_8)
        assertTrue("acceptedMinecraftVersions = \"[1.8.9]\"" in demo)
        assertTrue("dependencies = \"required-after:Forge@[11.15.1.2318,);\"" in demo, "Case-sensitive Forge modid required in 1.8.9: $demo")
        assertTrue("Material.rock" in demo)
        assertTrue("this.setStepSound(Block.soundTypePiston)" in demo)
        assertTrue("import net.minecraft.util.BlockPos;" in demo)
        assertTrue("onBlockActivated(World world, BlockPos pos" in demo)
        assertTrue("BiomeGenBase b = world.getBiomeGenForCoords(pos)" in demo)
        assertTrue("BiomeGenBase.plains" in demo)
        assertTrue("Potion.moveSpeed" in demo)
        assertTrue("Enchantment.sharpness" in demo)
        assertTrue("player.addChatMessage(" in demo)
        assertTrue("net.minecraft.util.ChatComponentText" in demo)
        assertTrue("EnumChatFormatting.GOLD" in demo)
        assertTrue("(stack != null)" in demo)
        assertTrue("stack.stackSize += 2" in demo)
        assertTrue("stack.stackSize -= 1" in demo)
        assertTrue("stack.stackSize = 3" in demo)
        assertTrue("entity.worldObj.spawnEntityInWorld(entity)" in demo, "Matching (Entity) overload must rename")
        assertTrue("entity.worldObj.spawnEntity(\"not-an-entity-overload\")" in demo, "Non-matching (String) overload must stay untouched")
        assertTrue("return stack.stackSize;" in demo)
        assertTrue("ItemStack empty = null;" in demo)
        assertTrue("MathHelper.clamp_int(5, 0, 10)" in demo, "int overload must pick clamp_int without ambiguity")
        assertTrue("MathHelper.clamp_float(0.5f, 0.0f, 1.0f)" in demo, "float overload must pick clamp_float")
        assertTrue("MathHelper.clamp_double(0.5, 0.0, 1.0)" in demo, "double overload must pick clamp_double")
        assertTrue("MathHelper.ceiling_float_int(1.5f)" in demo, "float overload must pick ceiling_float_int")
        assertTrue("MathHelper.ceiling_double_int(1.5)" in demo, "double overload must pick ceiling_double_int")
        assertTrue("IChunkProvider gen, IChunkProvider prov" in demo)
        assertFalse("EnumHand" in demo)

        val helper = Files.readString(pkg.resolve("UserHelper.java"), UTF_8)
        assertTrue("public static final int ROCK = 42;" in helper)
        assertTrue("public boolean isEmpty()" in helper)
        assertTrue("public int getCount()" in helper)
        assertTrue("public void sendMessage(String s)" in helper)
        assertTrue("new net.minecraft.util.ChatComponentText(\"hi\")" in helper)
    }

    @Test
    fun `explicit fail-closed refusals catch FQN wildcards static imports and leave all disk files untouched`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val proj = tmp.resolve("mod-refuse")
        val pkg = proj.resolve("src/main/java/com/example")
        Files.createDirectories(pkg)

        // Clean sibling file that MUST NOT be mutated on disk because another file has refusals
        val goodSrc = """package com.example;
import net.minecraft.util.math.BlockPos;
public class GoodFile { public BlockPos p; }
"""
        Files.writeString(pkg.resolve("GoodFile.java"), goodSrc, UTF_8)

        // FQN-only (ZERO imports!) + wildcard imports + unmapped/shadowed static imports
        val fqnBadSrc = """package com.example;

import net.minecraft.util.*;
import net.minecraft.init.*;
import static net.minecraft.init.Biomes.VOID;
import static net.minecraft.init.Biomes.PLAINS;

@net.minecraftforge.common.config.Config(modid = "demo")
public class FqnAndWildcardRefuse {
    public net.minecraft.advancements.Advancement adv;
    public net.minecraft.world.storage.loot.LootTable loot;
    public net.minecraft.item.ItemElytra elytra;
    public net.minecraft.network.datasync.DataParameter dataParam;
    public net.minecraft.potion.PotionUtils potionUtils;
    public net.minecraftforge.client.settings.KeyConflictContext keyCtx;
    public net.minecraftforge.energy.IEnergyStorage energy;
    public net.minecraftforge.event.RegistryEvent reg;
    public net.minecraftforge.fluids.capability.CapabilityFluidHandler fluid;
    public SoundEvent wildcardSound;
    public NonNullList wildcardList;
    public Object wildcardSoundEvent = SoundEvents.BLOCK_ANVIL_LAND;
    public Object wildcardOffhand = EnumHand.OFF_HAND;
    public Object unmappedStatic = VOID;
    public Object shadowedStatic(int net) { return PLAINS; }
}
"""
        Files.writeString(pkg.resolve("FqnAndWildcardRefuse.java"), fqnBadSrc, UTF_8)

        val out = typedPass.apply(proj)
        val byRule = out.refusals.map { it.ruleId }.toSet()
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_ADVANCEMENTS in byRule, "FQN Advancement must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_LOOT_TABLES in byRule, "FQN LootTable must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REMOVED_VANILLA in byRule, "FQN ItemElytra must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_FORGE_ENERGY in byRule, "FQN IEnergyStorage must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION in byRule, "FQN @Config must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT in byRule, "FQN RegistryEvent must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_FLUID_CAPABILITY in byRule, "FQN CapabilityFluidHandler must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_SOUND_EVENTS in byRule, "Wildcard SoundEvent/SoundEvents must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_NON_NULL_LIST in byRule, "Wildcard NonNullList must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_OFFHAND in byRule, "Wildcard EnumHand.OFF_HAND must refuse")
        assertTrue(
            out.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_BIOME_CONSTANT && "[MISSING_TARGET_SDK]" in it.reason },
            "Unmapped static import Biomes.VOID must emit MISSING_TARGET_SDK refusal",
        )
        assertTrue(
            out.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_BIOME_CONSTANT && "[SHADOWED_OWNER]" in it.reason },
            "Shadowed static import Biomes.PLAINS must emit SHADOWED_OWNER refusal",
        )

        // Zero pre-refusal disk mutation across ALL project files
        assertEquals(goodSrc, Files.readString(pkg.resolve("GoodFile.java"), UTF_8))
        assertEquals(fqnBadSrc, Files.readString(pkg.resolve("FqnAndWildcardRefuse.java"), UTF_8))

        // ValidationPass must ALSO catch residual FQN and wildcard-imported 1.12.2 APIs directly!
        val valOut = valPass.apply(proj)
        assertTrue(valOut.refusals.size >= 8, "ValidationPass must catch residual FQN & wildcard 1.12.2 APIs, got: ${valOut.refusals}")
    }

    @Test
    fun `m2 generic rules backport getters-to-fields generics ICommand IModGuiFactory and refuse non-lossless variants`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val okProj = tmp.resolve("m2-ok")
        val pkg = okProj.resolve("src/main/java/com/example")
        Files.createDirectories(pkg)
        Files.writeString(
            pkg.resolve("package-info.java"),
            "@MethodsReturnNonnullByDefault\npackage com.example;\nimport mcp.MethodsReturnNonnullByDefault;\n",
            UTF_8,
        )
        Files.writeString(
            pkg.resolve("M2Clean.java"),
            """package com.example;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiListExtended;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldSavedData;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.common.config.Property;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fml.client.IModGuiFactory;
import net.minecraftforge.fml.client.event.ConfigChangedEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

public class M2Clean extends GuiButton implements ICommand, IModGuiFactory, GuiListExtended.IGuiListEntry {
    public EnumSet<TextFormatting> colors = EnumSet.allOf(TextFormatting.class);
    public Biome.SpawnListEntry spawnEntry;

    public static class SavedDataDemo extends WorldSavedData {
        @Override
        public NBTTagCompound writeToNBT(NBTTagCompound compound) {
            return compound;
        }
    }

    @SubscribeEvent
    public void onRightClick(PlayerInteractEvent.RightClickBlock event) {
        World w = event.getWorld();
        BlockPos p = event.getPos();
        double d = p.getDistance(1, 2, 3);
        Object pl = w.getMinecraftServer().getPlayerList();
        if (d > 0 && pl != null && event.getEntityPlayer() != null) {}
    }

    public String handleEvents(ConfigChangedEvent.OnConfigChangedEvent cfgEv, ItemTooltipEvent tipEv,
                               GuiOpenEvent guiEv, Minecraft mc, GuiButton btn,
                               Property prop, WorldProvider wp, EntityPlayer player, Item item, ItemStack stack) {
        prop.setComment("hello");
        List<String> tip = tipEv.getToolTip();
        ItemStack s = tipEv.getItemStack();
        GuiScreen g = guiEv.getGui();
        guiEv.setGui(g);
        btn.drawButton(mc, 1, 2, 0.0F);
        int dim = wp.getDimension();
        Biome b = wp.getBiomeForCoords(new BlockPos());
        player.sendStatusMessage(new TextComponentString("dim=" + dim + b), false);
        String creator = item.getCreatorModId(s);
        return cfgEv.getModID() + prop.getComment() + tip.size() + creator + BUTTON_TEXTURES;
    }

    public void drawEntry(int a, int b, int c, int d, int e, int f, int g, boolean h) {}
    @Override public void drawEntry(int a, int b, int c, int d, int e, int f, int g, boolean h, float pt) {
        drawEntry(a, b, c, d, e, f, g, h);
    }

    public String getCommandName() { return "m2"; }
    public void processCommand(ICommandSender sender, String[] args) {}
    @Override public String getName() { return getCommandName(); }
    @Override public void execute(MinecraftServer srv, ICommandSender sender, String[] args) { processCommand(sender, args); }

    @Override public boolean hasConfigGui() { return true; }
    @Override public GuiScreen createConfigGui(GuiScreen parent) { return new GuiScreen(parent); }
    @Override public Set<RuntimeOptionCategoryElement> runtimeGuiCategories() { return null; }
}
""",
            UTF_8,
        )

        val out = typedPass.apply(okProj)
        assertEquals(0, out.errorCount, "Unexpected refusals: ${out.refusals}")
        val valOut = valPass.apply(okProj)
        assertEquals(0, valOut.errorCount, "Validation refusals: ${valOut.refusals}")

        val pkgInfo = Files.readString(pkg.resolve("package-info.java"), UTF_8)
        assertFalse("MethodsReturnNonnullByDefault" in pkgInfo)
        val clean = Files.readString(pkg.resolve("M2Clean.java"), UTF_8)
        assertTrue("EnumSet<EnumChatFormatting>" in clean, "Generic type argument must be renamed: $clean")
        assertTrue("BiomeGenBase.SpawnListEntry spawnEntry;" in clean, "Nested outer class qualifier must be renamed: $clean")
        assertTrue("public void writeToNBT(NBTTagCompound compound)" in clean, "WorldSavedData#writeToNBT must lower to void: $clean")
        assertTrue("public void onRightClick(PlayerInteractEvent event)" in clean, "RightClickBlock must lower to PlayerInteractEvent: $clean")
        assertTrue("Action.RIGHT_CLICK_BLOCK" in clean, "RightClickBlock action guard required: $clean")
        assertTrue("Math.sqrt(p.distanceSq(1, 2, 3))" in clean, "Vec3i#getDistance must lower to Math.sqrt(distanceSq): $clean")
        assertTrue("MinecraftServer.getServer().getConfigurationManager()" in clean, "getMinecraftServer().getPlayerList() must lower cleanly: $clean")
        assertTrue("prop.comment = \"hello\";" in clean)
        assertTrue("tipEv.toolTip" in clean)
        assertTrue("tipEv.itemStack" in clean)
        assertTrue("wp.getDimensionId()" in clean)
        assertTrue("wp.getBiomeGenForCoords(" in clean, "WorldProvider#getBiomeForCoords must rename to getBiomeGenForCoords: $clean")
        assertTrue("player.addChatMessage(new ChatComponentText(\"dim=\" + dim + b))" in clean)
        assertTrue("GameRegistry.findUniqueIdentifierFor(item)" in clean)
        assertTrue("cfgEv.modID" in clean)
        assertTrue("prop.comment" in clean)
        assertTrue("guiEv.gui" in clean)
        assertTrue("guiEv.gui = g;" in clean)
        assertTrue("btn.drawButton(mc, 1, 2);" in clean)
        assertTrue("buttonTextures" in clean, "Inherited unqualified field BUTTON_TEXTURES must rename to buttonTextures")
        assertFalse("float pt" in clean, "Redundant 9-arg IGuiListEntry#drawEntry bridge must be pruned")
        assertFalse("public String getName()" in clean, "Redundant ICommand getName bridge must be pruned")
        assertFalse("public void execute(" in clean, "Redundant ICommand execute bridge must be pruned")
        assertTrue("mainConfigGuiClass()" in clean && "return GuiScreen.class;" in clean)
        assertTrue("getHandlerFor(RuntimeOptionCategoryElement element)" in clean)

        // Negative: sendStatusMessage(true), side-effecting getCreatorModId receiver, and ICommand using MinecraftServer must refuse!
        val badProj = tmp.resolve("m2-bad")
        val badPkg = badProj.resolve("src/main/java/com/example")
        Files.createDirectories(badPkg)
        val badSrc = """package com.example;

import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.WorldSavedData;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;

public class M2Bad extends WorldSavedData implements ICommand, IFMLLoadingPlugin {
    Item fetchItem() { return null; }
    public String bad(EntityPlayer p, ItemStack s) {
        p.sendStatusMessage(new TextComponentString("hud"), true);
        return fetchItem().getCreatorModId(s);
    }
    @SubscribeEvent public void badInteract(PlayerInteractEvent.RightClickBlock e) {
        e.getHand();
    }
    @Override public void execute(MinecraftServer srv, ICommandSender sender, String[] args) {
        srv = null;
    }
    @Override public NBTTagCompound writeToNBT(NBTTagCompound compound) {
        return new NBTTagCompound();
    }
}
"""
        Files.writeString(badPkg.resolve("M2Bad.java"), badSrc, UTF_8)
        val badOut = typedPass.apply(badProj)
        val badRules = badOut.refusals.map { it.ruleId }.toSet()
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_PLAYER_SEND_MESSAGE in badRules, "actionBar=true must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_ITEM_CREATOR_MODID in badRules, "side-effecting receiver must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_ICOMMAND_BRIDGE in badRules, "reassigned MinecraftServer param must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_NBT_WRITE_VOID in badRules, "writeToNBT returning new tag must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_PLAYER_INTERACT_SUBEVENT in badRules, "RightClickBlock#getHand must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_ASM_COREMOD in badRules, "IFMLLoadingPlugin ASM coremod must refuse")
        assertEquals(badSrc, Files.readString(badPkg.resolve("M2Bad.java"), UTF_8), "Zero disk mutation on refusal")

        // Positive + Negative AT-widened private method visibility check (GuiOptionsRowList#createButton -> func_148182_a)
        val atSrc = """package com.example;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiOptionsRowList;
import net.minecraft.client.settings.GameSettings;

public class CustomOptionsList extends GuiOptionsRowList {
    public GuiButton func_148182_a(Minecraft mc, int a, int b, GameSettings.Options opt) {
        return super.createButton(mc, a, b, opt);
    }
}
"""
        val withAtProj = tmp.resolve("with-at")
        val withAtPkg = withAtProj.resolve("src/main/java/com/example")
        val withAtMeta = withAtProj.resolve("src/main/resources/META-INF")
        Files.createDirectories(withAtPkg)
        Files.createDirectories(withAtMeta)
        Files.writeString(withAtPkg.resolve("CustomOptionsList.java"), atSrc, UTF_8)
        Files.writeString(
            withAtMeta.resolve("demo_at.cfg"),
            "public net.minecraft.client.gui.GuiOptionsRowList func_148182_a(Lnet/minecraft/client/Minecraft;IILnet/minecraft/client/settings/GameSettings\$Options;)Lnet/minecraft/client/gui/GuiButton;\n",
            UTF_8,
        )
        val withAtOut = typedPass.apply(withAtProj)
        assertEquals(0, withAtOut.errorCount, "AT-opened method should migrate cleanly: ${withAtOut.refusals}")
        assertEquals(0, valPass.apply(withAtProj).errorCount)
        assertTrue(
            "super.func_148182_a(" in Files.readString(withAtPkg.resolve("CustomOptionsList.java"), UTF_8),
            "AT-widened private target method must rewrite super.createButton -> super.func_148182_a",
        )

        val noAtProj = tmp.resolve("no-at")
        val noAtPkg = noAtProj.resolve("src/main/java/com/example")
        Files.createDirectories(noAtPkg)
        Files.writeString(noAtPkg.resolve("CustomOptionsList.java"), atSrc, UTF_8)
        val noAtOut = typedPass.apply(noAtProj)
        assertTrue(
            noAtOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_METHOD_RENAME && "[MISSING_TARGET_SDK]" in it.reason },
            "Private target method without Access Transformer must emit fail-closed refusal: ${noAtOut.refusals}",
        )
        valPass.apply(noAtProj)
        assertEquals(atSrc, Files.readString(noAtPkg.resolve("CustomOptionsList.java"), UTF_8), "Zero disk mutation on inaccessible target method refusal")
    }

    @Test
    fun `cross pass atomic staging prevents all disk mutations when Pass 2, Pass 3, or Pass 4 refuses and validates dry run`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        fun runPipeline(project: Path, apply: Boolean): List<com.modporter.core.pipeline.PassResult> {
            val passes = listOf(
                Forge1122ToForge189GradleBuildPass(ctx),
                Forge1122ToForge189ResourcePass(ctx),
                Forge1122ToForge189TypedApiPass(ctx),
                Forge1122ToForge189ValidationPass(ctx),
            )
            return passes.map { if (apply) it.apply(project) else it.analyze(project) }
        }

        val cleanBuild = """buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net/' } }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197' }
}
apply plugin: 'net.minecraftforge.gradle'
minecraft { mappings channel: 'snapshot', version: '20171003-1.12' }
dependencies { minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860' }
"""
        val cleanMcmod = """[{"modid":"demo","mcversion":"1.12.2"}]"""
        val cleanJava = "package com.example;\nimport net.minecraft.util.math.BlockPos;\npublic class Ok { BlockPos p; }\n"

        fun seedBaseProject(dir: Path) {
            Files.createDirectories(dir.resolve("src/main/java/com/example"))
            Files.createDirectories(dir.resolve("src/main/resources/assets/demo/lang"))
            Files.writeString(dir.resolve("build.gradle"), cleanBuild, UTF_8)
            Files.writeString(dir.resolve("src/main/resources/mcmod.info"), cleanMcmod, UTF_8)
            Files.writeString(dir.resolve("src/main/resources/assets/demo/lang/en_us.lang"), "k=v\n", UTF_8)
            Files.writeString(dir.resolve("src/main/java/com/example/Ok.java"), cleanJava, UTF_8)
        }

        // 1. Pass 2 refusal (JSON recipe) -> Pass 1 build.gradle must remain 100% untouched on disk!
        val pass2Fail = tmp.resolve("atomic-pass2")
        seedBaseProject(pass2Fail)
        Files.createDirectories(pass2Fail.resolve("src/main/resources/assets/demo/recipes"))
        Files.writeString(pass2Fail.resolve("src/main/resources/assets/demo/recipes/item.json"), "{}", UTF_8)
        val r2 = runPipeline(pass2Fail, apply = true)
        assertTrue(r2[1].refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_JSON_RECIPES })
        assertEquals(cleanBuild, Files.readString(pass2Fail.resolve("build.gradle"), UTF_8), "Pass 1 must not flush to disk when Pass 2 refuses")
        assertEquals(cleanMcmod, Files.readString(pass2Fail.resolve("src/main/resources/mcmod.info"), UTF_8))
        assertLanguageNames(pass2Fail.resolve("src/main/resources/assets/demo/lang"), "en_us.lang")
        assertEquals(cleanJava, Files.readString(pass2Fail.resolve("src/main/java/com/example/Ok.java"), UTF_8))

        // 2. Pass 3 refusal (IFMLLoadingPlugin) -> Pass 1 build.gradle & Pass 2 resources/lang must remain untouched on disk!
        val pass3Fail = tmp.resolve("atomic-pass3")
        seedBaseProject(pass3Fail)
        val badPlugin = "package com.example;\nimport net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;\npublic class Core implements IFMLLoadingPlugin {}\n"
        Files.writeString(pass3Fail.resolve("src/main/java/com/example/Core.java"), badPlugin, UTF_8)
        val r3 = runPipeline(pass3Fail, apply = true)
        assertTrue(r3[2].refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_REFUSE_ASM_COREMOD })
        assertEquals(cleanBuild, Files.readString(pass3Fail.resolve("build.gradle"), UTF_8), "Pass 1 must not flush when Pass 3 refuses")
        assertEquals(cleanMcmod, Files.readString(pass3Fail.resolve("src/main/resources/mcmod.info"), UTF_8), "Pass 2 must not flush when Pass 3 refuses")
        assertLanguageNames(pass3Fail.resolve("src/main/resources/assets/demo/lang"), "en_us.lang")
        assertEquals(cleanJava, Files.readString(pass3Fail.resolve("src/main/java/com/example/Ok.java"), UTF_8))

        // 3. Pass 4 (ValidationPass) refusal (unrewritten PlayerInteractEvent.RightClickEmpty) -> ALL files untouched on disk!
        val pass4Fail = tmp.resolve("atomic-pass4")
        seedBaseProject(pass4Fail)
        val residual = "package com.example;\nimport net.minecraftforge.event.entity.player.PlayerInteractEvent;\npublic class Bad4 { PlayerInteractEvent.RightClickEmpty e; }\n"
        Files.writeString(pass4Fail.resolve("src/main/java/com/example/Bad4.java"), residual, UTF_8)
        val r4 = runPipeline(pass4Fail, apply = true)
        assertTrue(r4[3].refusals.any { it.ruleId == Forge1122ToForge189ValidationPass.RULE_RESIDUAL_1122_IMPORT })
        assertEquals(cleanBuild, Files.readString(pass4Fail.resolve("build.gradle"), UTF_8), "Pass 1 must not flush when Pass 4 refuses")
        assertEquals(cleanMcmod, Files.readString(pass4Fail.resolve("src/main/resources/mcmod.info"), UTF_8), "Pass 2 must not flush when Pass 4 refuses")
        assertEquals(cleanJava, Files.readString(pass4Fail.resolve("src/main/java/com/example/Ok.java"), UTF_8), "Pass 3 must not flush when Pass 4 refuses")

        // 4. Dry-run analyze() validates staged build.gradle & Java cleanly with ZERO disk mutation, then apply() commits once!
        val cleanProj = tmp.resolve("atomic-clean")
        seedBaseProject(cleanProj)
        val dry = runPipeline(cleanProj, apply = false)
        assertTrue(dry.all { it.refusals.isEmpty() && it.errors.isEmpty() }, "Dry run must pass all 4 passes including staged build validation: $dry")
        assertEquals(cleanBuild, Files.readString(cleanProj.resolve("build.gradle"), UTF_8), "Dry run must never write disk")
        assertEquals(cleanJava, Files.readString(cleanProj.resolve("src/main/java/com/example/Ok.java"), UTF_8))

        val applied = runPipeline(cleanProj, apply = true)
        assertTrue(applied.all { it.refusals.isEmpty() && it.errors.isEmpty() }, "Apply run must pass: $applied")
        assertTrue("ForgeGradle:2.1-20211118.174922-42" in Files.readString(cleanProj.resolve("build.gradle"), UTF_8))
        assertLanguageNames(cleanProj.resolve("src/main/resources/assets/demo/lang"), "en_US.lang")
        assertTrue("import net.minecraft.util.BlockPos;" in Files.readString(cleanProj.resolve("src/main/java/com/example/Ok.java"), UTF_8))
    }

    @Test
    fun `carbon m2 hardening and m3 variadic and event getter contracts`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        // 1. Positive: early return super.writeToNBT inside braced/unbraced if + block-lambda return + RightClickItem guard +
        //    GuiButton 4-arg override (unused partialTicks) + ICommand FQN MinecraftServer + variadic notifyCommandListener +
        //    LivingEvent/LivingHurtEvent/ServerChatEvent getters + public AT at resource root
        val okProj = tmp.resolve("m3-ok")
        val okPkg = okProj.resolve("src/main/java/com/example")
        val okRes = okProj.resolve("src/main/resources")
        Files.createDirectories(okPkg)
        Files.createDirectories(okRes)
        Files.writeString(
            okRes.resolve("root_at.cfg"),
            "public net.minecraft.client.gui.GuiOptionsRowList func_148182_a(Lnet/minecraft/client/Minecraft;IILnet/minecraft/client/settings/GameSettings\$Options;)Lnet/minecraft/client/gui/GuiButton;\n",
            UTF_8,
        )
        Files.writeString(
            okPkg.resolve("M3Good.java"),
            """package com.example;

import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiOptionsRowList;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldSavedData;
import net.minecraftforge.client.event.EntityViewRenderEvent;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

public class M3Good extends CommandBase {
    public static class SavedEarly extends WorldSavedData {
        boolean flag;
        @Override
        public NBTTagCompound writeToNBT(NBTTagCompound compound) {
            Supplier<String> s = () -> { return "lambda"; };
            if (flag) return super.writeToNBT(compound);
            if (s.get() == null) {
                return super.writeToNBT(compound);
            }
            return compound;
        }
    }

    public static class CustomBtn extends GuiButton {
        @Override
        public void drawButton(Minecraft mc, int mouseX, int mouseY, float partialTicks) {
            super.drawButton(mc, mouseX, mouseY, partialTicks);
        }
    }

    public static class RootAtList extends GuiOptionsRowList {
        public GuiButton func_148182_a(Minecraft mc, int a, int b, GameSettings.Options opt) {
            return super.createButton(mc, a, b, opt);
        }
    }

    @SubscribeEvent
    public void onUseItem(PlayerInteractEvent.RightClickItem e) {
        if (e.getEntityPlayer() != null) {}
    }

    public void onEvents(LivingHurtEvent hurt, ServerChatEvent chat, EntityViewRenderEvent.CameraSetup cam,
                         PlayerEvent.NameFormat nf, GuiScreenEvent.DrawScreenEvent.Post drawPost) {
        if (hurt.getEntityLiving() != null) {
            hurt.setAmount(hurt.getAmount() + 1.0f);
        }
        cam.setYaw(cam.getYaw() + 1.0f);
        cam.setPitch(0.0f);
        nf.setDisplayname(nf.getUsername() + nf.getDisplayname());
        int mx = drawPost.getMouseX() + drawPost.getMouseY();
        String msg = chat.getMessage() + chat.getUsername() + mx;
        if (msg.isEmpty()) {}
    }

    @Override
    public void execute(MinecraftServer srv, ICommandSender sender, String[] args) {
        Object pl = srv.getPlayerList();
        if (pl != null) {
            notifyCommandListener(sender, this, "cmd.reset");
            notifyCommandListener(sender, this, "cmd.player", args[0]);
        }
    }
}
""",
            UTF_8,
        )
        val okOut = typedPass.apply(okProj)
        assertEquals(0, okOut.errorCount, "Unexpected refusals: ${okOut.refusals}")
        assertEquals(0, valPass.apply(okProj).errorCount)
        val outSrc = Files.readString(okPkg.resolve("M3Good.java"), UTF_8)
        assertTrue("if (flag) {" in outSrc && "super.writeToNBT(compound);" in outSrc && "return;" in outSrc, "Early unbraced return super.writeToNBT must preserve return: $outSrc")
        assertTrue("return \"lambda\";" in outSrc, "Block-lambda return inside writeToNBT must stay intact: $outSrc")
        assertTrue("public void drawButton(Minecraft mc, int mouseX, int mouseY)" in outSrc, "GuiButton 4-arg override with unused partialTicks must lower to 3-arg: $outSrc")
        assertTrue("super.func_148182_a(" in outSrc, "Public AT at resource root must open visibility: $outSrc")
        assertTrue("getCurrentEquippedItem() == null" in outSrc, "RightClickItem must include non-empty-hand guard: $outSrc")
        assertTrue("hurt.entityLiving" in outSrc && "hurt.ammount = hurt.ammount + 1.0f;" in outSrc, "LivingHurtEvent getters/setters must map to ammount/entityLiving: $outSrc")
        assertTrue("chat.message + chat.username" in outSrc, "ServerChatEvent getters must map to message/username: $outSrc")
        assertTrue("cam.yaw = cam.yaw + 1.0f;" in outSrc && "cam.pitch = 0.0f;" in outSrc, "CameraSetup getters/setters must map to yaw/pitch: $outSrc")
        assertTrue("nf.displayname = nf.username + nf.displayname;" in outSrc, "PlayerEvent.NameFormat getters/setters must map to username/displayname: $outSrc")
        assertTrue("drawPost.mouseX + drawPost.mouseY" in outSrc, "GuiScreenEvent.DrawScreenEvent.Post must inherit mouseX/mouseY fields: $outSrc")
        assertTrue("net.minecraft.server.MinecraftServer.getServer()" in outSrc, "ICommand must use FQN MinecraftServer.getServer(): $outSrc")
        assertTrue("notifyOperators(sender, this, \"cmd.reset\")" in outSrc, "0-vararg notifyCommandListener must rename to notifyOperators: $outSrc")
        assertTrue("notifyOperators(sender, this, \"cmd.player\", args[0])" in outSrc, "1-vararg notifyCommandListener must rename to notifyOperators: $outSrc")

        // 2. Negative: impure getCreatorModId arg, escaping PlayerInteractEvent param, value-consuming writeToNBT call,
        //    used partialTicks in GuiButton#drawButton override, anonymous IModGuiFactory subclass, protected-only AT!
        val badProj = tmp.resolve("m3-bad")
        val badPkg = badProj.resolve("src/main/java/com/example")
        val badMeta = badProj.resolve("src/main/resources/META-INF")
        Files.createDirectories(badPkg)
        Files.createDirectories(badMeta)
        Files.writeString(
            badMeta.resolve("prot_at.cfg"),
            "protected net.minecraft.client.gui.GuiOptionsRowList func_148182_a(Lnet/minecraft/client/Minecraft;IILnet/minecraft/client/settings/GameSettings\$Options;)Lnet/minecraft/client/gui/GuiButton;\n",
            UTF_8,
        )
        val badSrc = """package com.example;

import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiOptionsRowList;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.WorldSavedData;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fml.client.IModGuiFactory;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

public class M3Bad implements IModGuiFactory {
    ItemStack makeStack() { return null; }
    void helper(Object o) {}

    public String impureArg(Item item, WorldSavedData data) {
        NBTTagCompound consumed = data.writeToNBT(new NBTTagCompound());
        return item.getCreatorModId(makeStack()) + consumed;
    }

    @SubscribeEvent
    public void escapingInteract(PlayerInteractEvent.RightClickBlock e) {
        helper(e);
    }

    public static class UsesPtBtn extends GuiButton {
        float lastPt;
        @Override
        public void drawButton(Minecraft mc, int x, int y, float pt) {
            this.lastPt = pt;
        }
    }

    public static class ProtAtList extends GuiOptionsRowList {
        public GuiButton func_148182_a(Minecraft mc, int a, int b, GameSettings.Options opt) {
            return super.createButton(mc, a, b, opt);
        }
    }

    @Override public boolean hasConfigGui() { return true; }
    @Override public GuiScreen createConfigGui(GuiScreen parent) { return new GuiScreen(parent) {}; }
    @Override public Set<RuntimeOptionCategoryElement> runtimeGuiCategories() { return null; }
}
"""
        Files.writeString(badPkg.resolve("M3Bad.java"), badSrc, UTF_8)
        val badOut = typedPass.apply(badProj)
        val badRules = badOut.refusals.map { it.ruleId }.toSet()
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_ITEM_CREATOR_MODID in badRules, "Impure ItemStack arg to getCreatorModId must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_NBT_WRITE_VOID in badRules, "Value-consuming writeToNBT call site must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_PLAYER_INTERACT_SUBEVENT in badRules, "Escaping PlayerInteractEvent param must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_GUI_WIDGET_SIGNATURES in badRules, "GuiButton#drawButton override using partialTicks must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_MOD_GUI_FACTORY in badRules, "Anonymous subclass in createConfigGui must refuse")
        valPass.apply(badProj)
        assertEquals(badSrc, Files.readString(badPkg.resolve("M3Bad.java"), UTF_8), "Zero disk mutation on refusal")

        // Also verify protected-only AT does NOT rewrite super.createButton even in an otherwise clean project
        val protAtSrc = """package com.example;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiOptionsRowList;
import net.minecraft.client.settings.GameSettings;

public class CustomOptionsList extends GuiOptionsRowList {
    public GuiButton func_148182_a(Minecraft mc, int a, int b, GameSettings.Options opt) {
        return super.createButton(mc, a, b, opt);
    }
}
"""
        val protOnlyProj = tmp.resolve("prot-only")
        val protPkg = protOnlyProj.resolve("src/main/java/com/example")
        val protMeta = protOnlyProj.resolve("src/main/resources/META-INF")
        Files.createDirectories(protPkg)
        Files.createDirectories(protMeta)
        Files.writeString(protMeta.resolve("prot_at.cfg"), "protected net.minecraft.client.gui.GuiOptionsRowList func_148182_a\n", UTF_8)
        Files.writeString(protPkg.resolve("CustomOptionsList.java"), protAtSrc, UTF_8)
        val protOut = typedPass.apply(protOnlyProj)
        assertTrue(
            protOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_METHOD_RENAME && "[MISSING_TARGET_SDK]" in it.reason },
            "protected-only AT on private target method must emit fail-closed refusal: ${protOut.refusals}",
        )
        valPass.apply(protOnlyProj)
        assertEquals(protAtSrc, Files.readString(protPkg.resolve("CustomOptionsList.java"), UTF_8), "Zero disk mutation on protected-only AT refusal")

        // JLS §6.6.2 protected target member check: external receiver refuses fail-closed; subclass access succeeds!
        val extProtProj = tmp.resolve("ext-protected")
        val extProtPkg = extProtProj.resolve("src/main/java/com/example")
        Files.createDirectories(extProtPkg)
        val extProtSrc = """package com.example;

import net.minecraft.command.ServerCommandManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.biome.Biome;

public class ExternalCaller {
    public Object call(MinecraftServer srv, Entity ent) {
        Object r = Biome.REGISTRY;
        Object cm = srv.commandManager;
        Object ek = EntityList.getKey(ent);
        return srv.createCommandManager() != null ? (ek != null ? r : ek) : cm;
    }
}
"""
        Files.writeString(extProtPkg.resolve("ExternalCaller.java"), extProtSrc, UTF_8)
        val extProtOut = typedPass.apply(extProtProj)
        assertTrue(
            extProtOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_METHOD_RENAME && "createNewCommandManager" in it.reason },
            "External call to protected 1.8.9 MinecraftServer#createNewCommandManager must refuse fail-closed: ${extProtOut.refusals}",
        )
        assertTrue(
            extProtOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_FIELD_RENAME && "commandManager" in it.reason },
            "External access to unrenamed protected 1.8.9 MinecraftServer#commandManager must refuse fail-closed: ${extProtOut.refusals}",
        )
        assertTrue(
            extProtOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_FIELD_RENAME && "REGISTRY" in it.reason },
            "Access to 1.12.2-only Biome#REGISTRY absent on 1.8.9 BiomeGenBase must refuse fail-closed: ${extProtOut.refusals}",
        )
        assertTrue(
            extProtOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_METHOD_RENAME && "EntityList#getKey" in it.reason },
            "Call to 1.12.2-only EntityList#getKey absent on 1.8.9 must refuse fail-closed: ${extProtOut.refusals}",
        )
        valPass.apply(extProtProj)
        assertEquals(extProtSrc, Files.readString(extProtPkg.resolve("ExternalCaller.java"), UTF_8), "Zero disk mutation on protected external call refusal")

        val subProtProj = tmp.resolve("sub-protected")
        val subProtPkg = subProtProj.resolve("src/main/java/com/example")
        Files.createDirectories(subProtPkg)
        Files.writeString(
            subProtPkg.resolve("SubServer.java"),
            """package com.example;

import net.minecraft.command.ServerCommandManager;
import net.minecraft.server.MinecraftServer;

public class SubServer extends MinecraftServer {
    public ServerCommandManager buildMgr() {
        return this.commandManager != null ? this.commandManager : this.createCommandManager();
    }
}
""",
            UTF_8,
        )
        val subProtOut = typedPass.apply(subProtProj)
        assertEquals(0, subProtOut.errorCount, "Subclass access to protected 1.8.9 member must succeed: ${subProtOut.refusals}")
        assertEquals(0, valPass.apply(subProtProj).errorCount)
        assertTrue(
            "this.createNewCommandManager()" in Files.readString(subProtPkg.resolve("SubServer.java"), UTF_8),
            "Subclass access to protected 1.8.9 method must rewrite cleanly",
        )

        // SRG-named Forge 1.8.9 Access Transformer resolution (pinned MCP stable_22 table; never trusts AT comments!)
        val srgAtOkProj = tmp.resolve("srg-at-ok")
        val srgAtOkPkg = srgAtOkProj.resolve("src/main/java/com/example")
        val srgAtOkMeta = srgAtOkProj.resolve("src/main/resources/META-INF")
        Files.createDirectories(srgAtOkPkg)
        Files.createDirectories(srgAtOkMeta)
        Files.writeString(srgAtOkMeta.resolve("controlling_at.cfg"), "public net.minecraft.client.gui.GuiScreen field_146290_a\n", UTF_8)
        Files.writeString(
            srgAtOkPkg.resolve("ScreenSub.java"),
            """package com.example;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

public class ScreenSub extends GuiScreen {
    public GuiButton pick() { return this.selectedButton; }
}
""",
            UTF_8,
        )
        val srgAtOkOut = typedPass.apply(srgAtOkProj)
        assertEquals(0, srgAtOkOut.errorCount, "Public SRG AT field_146290_a must widen GuiScreen#selectedButton: ${srgAtOkOut.refusals}")
        assertEquals(0, valPass.apply(srgAtOkProj).errorCount)

        val srgAtBogusProj = tmp.resolve("srg-at-bogus")
        val srgAtBogusPkg = srgAtBogusProj.resolve("src/main/java/com/example")
        val srgAtBogusMeta = srgAtBogusProj.resolve("src/main/resources/META-INF")
        Files.createDirectories(srgAtBogusPkg)
        Files.createDirectories(srgAtBogusMeta)
        Files.writeString(srgAtBogusMeta.resolve("bogus_at.cfg"), "public net.minecraft.client.gui.GuiScreen field_999999_z # selectedButton\n", UTF_8)
        val bogusSrc = """package com.example;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

public class ScreenSub extends GuiScreen {
    public GuiButton pick() { return this.selectedButton; }
}
"""
        Files.writeString(srgAtBogusPkg.resolve("ScreenSub.java"), bogusSrc, UTF_8)
        val srgAtBogusOut = typedPass.apply(srgAtBogusProj)
        assertTrue(
            srgAtBogusOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_FIELD_RENAME && "selectedButton" in it.reason },
            "Bogus SRG AT with lying '# selectedButton' comment must refuse fail-closed: ${srgAtBogusOut.refusals}",
        )
        valPass.apply(srgAtBogusProj)
        assertEquals(bogusSrc, Files.readString(srgAtBogusPkg.resolve("ScreenSub.java"), UTF_8), "Zero disk mutation on bogus SRG AT refusal")

        // @Mod(modid) template-token & mcmod.info contract (catches unexpanded @id@/${modid} and mcmod.info conflicts atomically!)
        val buildPass = Forge1122ToForge189GradleBuildPass(ctx)
        val resPass = Forge1122ToForge189ResourcePass(ctx)

        // 1. Positive: exact case-sensitive `replace '@ID@'` in build.gradle matches `Reference.MOD_ID = "@ID@"`
        val tokOkProj = tmp.resolve("mod-tok-ok")
        val tokOkPkg = tokOkProj.resolve("src/main/java/com/example")
        val tokOkRes = tokOkProj.resolve("src/main/resources")
        Files.createDirectories(tokOkPkg)
        Files.createDirectories(tokOkRes)
        Files.writeString(
            tokOkProj.resolve("build.gradle"),
            """buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net' } }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-20211118.174922-42' }
}
apply plugin: 'net.minecraftforge.gradle.forge'
minecraft {
    version = '1.8.9-11.15.1.2318-1.8.9'
    mappings = 'stable_22'
    runDir = 'run'
    replace '@ID@', 'cleanmod'
}
tasks.withType(JavaCompile) { options.encoding = 'UTF-8' }
jar.finalizedBy('reobfJar')
""",
            UTF_8,
        )
        Files.writeString(tokOkRes.resolve("mcmod.info"), """[{"modid":"cleanmod","mcversion":"1.12.2"}]""", UTF_8)
        Files.writeString(tokOkPkg.resolve("Ref.java"), "package com.example;\npublic class Ref { public static final String MOD_ID = \"@ID@\"; }\n", UTF_8)
        Files.writeString(tokOkPkg.resolve("CleanMod.java"), "package com.example;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(modid = Ref.MOD_ID)\npublic class CleanMod {}\n", UTF_8)
        assertEquals(0, buildPass.apply(tokOkProj).errorCount)
        assertEquals(0, resPass.apply(tokOkProj).errorCount)
        assertEquals(0, typedPass.apply(tokOkProj).errorCount)
        assertEquals(0, valPass.apply(tokOkProj).errorCount, "Matched case-sensitive @ID@ token replacement must pass")

        // 2. Negative (a): unexpanded lowercase `@id@` when build.gradle only replaces `@ID@` (exact EofitgTweaks failure mode)
        val tokCaseProj = tmp.resolve("mod-tok-case-mismatch")
        val tokCasePkg = tokCaseProj.resolve("src/main/java/com/example")
        val tokCaseRes = tokCaseProj.resolve("src/main/resources")
        Files.createDirectories(tokCasePkg)
        Files.createDirectories(tokCaseRes)
        val tokCaseBuild = """buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net' } }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:3.+' }
}
apply plugin: 'net.minecraftforge.gradle'
minecraft { mappings channel: 'stable', version: '39-1.12' }
task modporterPrepareReplacedSources {
    doLast { content = content.replace('@ID@', 'eofitgtweaks') }
}
"""
        val tokCaseMcmod = """[{"modid":"eofitgtweaks","mcversion":"1.12.2"}]"""
        Files.writeString(tokCaseProj.resolve("build.gradle"), tokCaseBuild, UTF_8)
        Files.writeString(tokCaseRes.resolve("mcmod.info"), tokCaseMcmod, UTF_8)
        Files.writeString(tokCasePkg.resolve("Ref.java"), "package com.example;\npublic class Ref { public static final String MOD_ID = \"@id@\"; }\n", UTF_8)
        Files.writeString(tokCasePkg.resolve("BrokenMod.java"), "package com.example;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(modid = Ref.MOD_ID)\npublic class BrokenMod {}\n", UTF_8)
        buildPass.apply(tokCaseProj)
        resPass.apply(tokCaseProj)
        typedPass.apply(tokCaseProj)
        val tokCaseOut = valPass.apply(tokCaseProj)
        assertTrue(
            tokCaseOut.refusals.any { it.ruleId == Forge1122ToForge189ValidationPass.RULE_MOD_METADATA_CONTRACT && "@id@" in it.reason },
            "Unexpanded @id@ token without case-sensitive build replacement must refuse fail-closed: ${tokCaseOut.refusals}",
        )
        assertEquals(tokCaseBuild, Files.readString(tokCaseProj.resolve("build.gradle"), UTF_8), "Zero disk mutation on Pass 4 @id@ refusal")
        assertEquals(tokCaseMcmod, Files.readString(tokCaseRes.resolve("mcmod.info"), UTF_8), "Zero disk mutation on mcmod.info when Pass 4 refuses")

        // 3. Negative (b): literal `${modid}` placeholder without replacement + conflicting `mcmod.info`
        val conflictProj = tmp.resolve("mod-meta-conflict")
        val conflictPkg = conflictProj.resolve("src/main/java/com/example")
        val conflictRes = conflictProj.resolve("src/main/resources")
        Files.createDirectories(conflictPkg)
        Files.createDirectories(conflictRes)
        val conflictBuild = """buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net' } }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:3.+' }
}
apply plugin: 'net.minecraftforge.gradle'
minecraft { mappings channel: 'stable', version: '39-1.12' }
"""
        val conflictMcmod = """[{"modid":"differentmod","mcversion":"1.12.2"}]"""
        Files.writeString(conflictProj.resolve("build.gradle"), conflictBuild, UTF_8)
        Files.writeString(conflictRes.resolve("mcmod.info"), conflictMcmod, UTF_8)
        Files.writeString(conflictPkg.resolve("ModA.java"), "package com.example;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(modid = \"realmod\")\npublic class ModA {}\n", UTF_8)
        Files.writeString(conflictPkg.resolve("ModB.java"), "package com.example;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(modid = \"\${modid}\")\npublic class ModB {}\n", UTF_8)
        buildPass.apply(conflictProj)
        resPass.apply(conflictProj)
        typedPass.apply(conflictProj)
        val conflictOut = valPass.apply(conflictProj)
        assertTrue(
            conflictOut.refusals.any { it.ruleId == Forge1122ToForge189ValidationPass.RULE_MOD_METADATA_CONTRACT && "conflicts with mcmod.info" in it.reason },
            "@Mod(modid) vs mcmod.info conflict must refuse fail-closed: ${conflictOut.refusals}",
        )
        assertTrue(
            conflictOut.refusals.any { it.ruleId == Forge1122ToForge189ValidationPass.RULE_MOD_METADATA_CONTRACT && "\${modid}" in it.reason },
            "Unexpanded \${modid} in @Mod(modid) must refuse fail-closed: ${conflictOut.refusals}",
        )
        assertEquals(conflictBuild, Files.readString(conflictProj.resolve("build.gradle"), UTF_8), "Zero disk mutation on metadata conflict refusal")
        assertEquals(conflictMcmod, Files.readString(conflictRes.resolve("mcmod.info"), UTF_8), "Zero disk mutation on mcmod.info conflict refusal")
    }

    @Test
    fun `m5 annotation config event bus subscriber and event getter rules with fail closed refusals`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val buildPass = Forge1122ToForge189GradleBuildPass(ctx)
        val resPass = Forge1122ToForge189ResourcePass(ctx)
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val validBuild = """buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net' } }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:3.+' }
}
apply plugin: 'net.minecraftforge.gradle'
minecraft { mappings channel: 'stable', version: '39-1.12' }
"""

        // 1. Positive: `@Config` (with nested category class, `@Config.LangKey`, `@Config.RangeInt`, String[])
        //    + `ConfigManager.sync` + `@Mod.EventBusSubscriber` (top-level + `private static` inner + `@SideOnly(Side.CLIENT)`)
        //    + `EntityTravelToDimensionEvent` + `FillBucketEvent`
        val okProj = tmp.resolve("m5-config-eb-ok")
        val okPkg = okProj.resolve("src/main/java/com/example")
        val okRes = okProj.resolve("src/main/resources")
        Files.createDirectories(okPkg)
        Files.createDirectories(okRes)
        Files.writeString(okProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(okRes.resolve("mcmod.info"), """[{"modid":"demo","mcversion":"1.12.2"}]""", UTF_8)
        Files.writeString(
            okPkg.resolve("DemoMod.java"),
            """package com.example;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
@Mod(modid = "demo", name = "Demo", version = "1.0")
public class DemoMod {
    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent ev) {
        System.out.println("ok");
    }
}
""",
            UTF_8,
        )
        Files.writeString(
            okPkg.resolve("DemoConfig.java"),
            """package com.example;
import net.minecraftforge.common.config.Config;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.fml.client.event.ConfigChangedEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

@Config(modid = "demo", name = "demo_custom")
@Config.LangKey("demo.config.title")
public class DemoConfig {
    public static final String CONST_ID = "demo";
    @Config.Name("Enabled")
    @Config.Comment({"Enable feature", "Second line"})
    public static boolean enabled = true;
    @Config.RangeInt(min = 0, max = 64)
    public static int limit = 16;
    public static String[] entries = new String[] { "a", "b" };
    public static final ServerConfig server = new ServerConfig();

    @Config.LangKey("demo.config.server")
    public static class ServerConfig {
        public boolean guardPortal = true;
    }

    @Mod.EventBusSubscriber(modid = "demo")
    private static class EventHandler {
        @SubscribeEvent
        private static void onChanged(ConfigChangedEvent.OnConfigChangedEvent event) {
            if (event.getModID().equals("demo")) {
                ConfigManager.sync("demo", Config.Type.INSTANCE);
            }
        }
    }
}
""",
            UTF_8,
        )
        Files.writeString(
            okPkg.resolve("DemoHandlers.java"),
            """package com.example;
import net.minecraft.item.ItemStack;
import net.minecraftforge.event.entity.EntityTravelToDimensionEvent;
import net.minecraftforge.event.entity.player.FillBucketEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

@Mod.EventBusSubscriber(modid = "demo")
public class DemoHandlers {
    @SubscribeEvent
    public static void onTravel(EntityTravelToDimensionEvent e) {
        int dim = e.getDimension();
        if (dim == 1) { System.out.println(dim); }
    }
    @SubscribeEvent
    public static void onBucket(FillBucketEvent e) {
        ItemStack stack = e.getEmptyBucket();
        if (e.getTarget() != null && e.getWorld() != null) {
            e.setFilledBucket(stack);
        }
    }
    @SideOnly(Side.CLIENT)
    @Mod.EventBusSubscriber(modid = "demo")
    public static class ClientOnlySub {
        @SubscribeEvent
        public static void onClientBucket(FillBucketEvent e) {
            ItemStack cur = e.getFilledBucket();
            System.out.println(cur);
        }
    }
}
""",
            UTF_8,
        )

        assertEquals(0, buildPass.apply(okProj).errorCount)
        assertEquals(0, resPass.apply(okProj).errorCount)
        val typedOk = typedPass.apply(okProj)
        assertTrue(typedOk.refusals.isEmpty(), "Expected 0 refusals, got: ${typedOk.refusals}")
        val valOk = valPass.apply(okProj)
        assertTrue(valOk.refusals.isEmpty(), "Expected 0 validation refusals, got: ${valOk.refusals}")

        val modOut = Files.readString(okPkg.resolve("DemoMod.java"), UTF_8)
        assertTrue("com.example.DemoConfig.modporterInitConfig(new java.io.File(ev.getModConfigurationDirectory(), \"demo_custom.cfg\"));" in modOut, modOut)
        assertTrue("net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(new com.example.DemoConfig.ModPorterEventBridge_EventHandler());" in modOut, modOut)
        assertTrue("net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(new com.example.DemoHandlers.ModPorterEventBridge_DemoHandlers());" in modOut, modOut)
        assertTrue("if (ev.getSide() == net.minecraftforge.fml.relauncher.Side.CLIENT)" in modOut && "ModPorterEventBridge_ClientOnlySub" in modOut, modOut)

        val cfgOut = Files.readString(okPkg.resolve("DemoConfig.java"), UTF_8)
        assertTrue("public static void modporterInitConfig(java.io.File file)" in cfgOut, cfgOut)
        assertTrue("public static void modporterSyncConfig()" in cfgOut, cfgOut)
        assertTrue("com.example.DemoConfig.modporterSyncConfig();" in cfgOut, cfgOut)
        assertTrue("event.modID.equals(\"demo\")" in cfgOut, cfgOut)
        assertFalse("@Config" in cfgOut, cfgOut)
        assertFalse("ConfigManager" in cfgOut, cfgOut)
        assertFalse("EventBusSubscriber" in cfgOut, cfgOut)

        val hOut = Files.readString(okPkg.resolve("DemoHandlers.java"), UTF_8)
        assertTrue("int dim = e.dimension;" in hOut, hOut)
        assertTrue("ItemStack stack = e.current;" in hOut, hOut)
        assertTrue("e.result = stack;" in hOut, hOut)
        assertTrue("ItemStack cur = e.result;" in hOut, hOut)
        assertFalse("EventBusSubscriber" in hOut, hOut)

        // 1b. Positive: MouseEvent + FMLNetworkEvent getters + JLS §6.6.2 qualified OuterSubclass.this.protectedField
        //     + FQN static call owner rename (`net.minecraft.util.math.MathHelper.clamp`) + `CommandBase.getPlayer(server, sender, name)`
        //     + JitPack FG2.1 fork classpath rewrite
        val guiProj = tmp.resolve("m5-mouse-protected-ok")
        val guiPkg = guiProj.resolve("src/main/java/com/example")
        Files.createDirectories(guiPkg)
        Files.writeString(
            guiProj.resolve("build.gradle"),
            """buildscript {
    repositories { mavenCentral(); gradlePluginPortal(); maven { url = "https://maven.minecraftforge.net/" } }
    dependencies { classpath "com.github.Debuggingss:ForgeGradle:1d22621a6b" }
}
apply plugin: "net.minecraftforge.gradle.forge"
minecraft { version = "1.12.2-14.23.5.2859"; mappings = "stable_39" }
sourceSets { main { output.resourcesDir = java.outputDir } }
""",
            UTF_8,
        )
        Files.writeString(
            guiPkg.resolve("OuterGui.java"),
            """package com.example;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiSlot;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.client.event.MouseEvent;
import net.minecraftforge.fml.common.ObfuscationReflectionHelper;
import net.minecraftforge.fml.common.network.FMLNetworkEvent;
import net.minecraftforge.fml.relauncher.ReflectionHelper;
public class OuterGui extends GuiScreen {
    public class InnerSlot extends GuiSlot {
        public Object readFr() { return OuterGui.this.fontRenderer; }
        @Override
        protected void drawSlot(int id, int x, int y, int h, int mx, int my, float pt) {
            readFr();
        }
    }
    public int readMouse(MouseEvent e, FMLNetworkEvent n, MinecraftServer srv, ICommandSender sender, EntityPlayer pl, ItemStack st) {
        Object m = n.getManager();
        Object p = CommandBase.getPlayer(srv, sender, "alex");
        pl.dropItem(st, false);
        pl.dropItem(true);
        Object meth = ReflectionHelper.findMethod(GuiScreen.class, "setChatLine", "func_146237_a", int.class);
        Object fld = ObfuscationReflectionHelper.findField(GuiScreen.class, "field_146290_a");
        int c = net.minecraft.util.math.MathHelper.clamp(e.getButton(), 0, 2);
        return e.isButtonstate() ? c : (m != null && p != null && meth != null && fld != null ? 1 : 0);
    }
}
""",
            UTF_8,
        )
        assertEquals(0, buildPass.apply(guiProj).errorCount)
        assertEquals(0, resPass.apply(guiProj).errorCount)
        val guiTyped = typedPass.apply(guiProj)
        assertTrue(guiTyped.refusals.isEmpty(), "Expected 0 refusals for OuterGui.this.fontRenderer + MouseEvent + FQN MathHelper + CommandBase.getPlayer + dropItem + ReflectionHelper: ${guiTyped.refusals}")
        val guiVal = valPass.apply(guiProj)
        assertTrue(guiVal.refusals.isEmpty(), "Expected 0 validation refusals: ${guiVal.refusals}")
        val guiBuildOut = Files.readString(guiProj.resolve("build.gradle"), UTF_8)
        assertFalse("gradlePluginPortal()" in guiBuildOut, guiBuildOut)
        assertTrue("https://plugins.gradle.org/m2/" in guiBuildOut, guiBuildOut)
        assertFalse("java.outputDir" in guiBuildOut, guiBuildOut)
        assertFalse("output.resourcesDir" in guiBuildOut, guiBuildOut)
        val guiOut = Files.readString(guiPkg.resolve("OuterGui.java"), UTF_8)
        assertTrue("OuterGui.this.fontRendererObj" in guiOut, guiOut)
        assertTrue("protected void drawSlot(int id, int x, int y, int h, int mx, int my)" in guiOut, guiOut)
        assertTrue("Object m = n.manager;" in guiOut, guiOut)
        assertTrue("CommandBase.getPlayer(sender, \"alex\")" in guiOut, guiOut)
        assertTrue("pl.dropPlayerItemWithRandomChoice(st, false);" in guiOut, guiOut)
        assertTrue("pl.dropOneItem(true);" in guiOut, guiOut)
        assertTrue("ReflectionHelper.findMethod(GuiScreen.class, null, new String[] { \"setChatLine\", \"func_146237_a\" }, int.class)" in guiOut, guiOut)
        assertTrue("ObfuscationReflectionHelper.remapFieldNames(GuiScreen.class.getName(), \"field_146290_a\", \"selectedButton\")" in guiOut, guiOut)
        assertTrue("net.minecraft.util.MathHelper.clamp_int(e.button, 0, 2)" in guiOut, guiOut)
        assertTrue("e.buttonstate ? c" in guiOut, guiOut)

        // 2. Negative (a): `@Config` with `public static final Map<String, Integer>` must refuse fail-closed with zero disk mutation
        val mapProj = tmp.resolve("m5-config-map-refuse")
        val mapPkg = mapProj.resolve("src/main/java/com/example")
        Files.createDirectories(mapPkg)
        Files.writeString(mapProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(mapPkg.resolve("DemoMod.java"), "package com.example;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(modid=\"demo\") public class DemoMod {}\n", UTF_8)
        val mapCfgSrc = """package com.example;
import java.util.HashMap;
import java.util.Map;
import net.minecraftforge.common.config.Config;
@Config(modid = "demo")
public class MapConfig {
    public static final Map<String, Integer> VALUES = new HashMap<>();
}
"""
        Files.writeString(mapPkg.resolve("MapConfig.java"), mapCfgSrc, UTF_8)
        buildPass.apply(mapProj)
        resPass.apply(mapProj)
        val mapOut = typedPass.apply(mapProj)
        assertTrue(mapOut.refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION }, "Map @Config must refuse: ${mapOut.refusals}")
        valPass.apply(mapProj)
        assertEquals(validBuild, Files.readString(mapProj.resolve("build.gradle"), UTF_8), "Zero disk mutation on Map @Config refusal")
        assertEquals(mapCfgSrc, Files.readString(mapPkg.resolve("MapConfig.java"), UTF_8))

        // 3. Negative (b): `@Config(type = Config.Type.CLASS)` must refuse with zero disk mutation
        val typeProj = tmp.resolve("m5-config-type-refuse")
        val typePkg = typeProj.resolve("src/main/java/com/example")
        Files.createDirectories(typePkg)
        Files.writeString(typeProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(typePkg.resolve("DemoMod.java"), "package com.example;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(modid=\"demo\") public class DemoMod {}\n", UTF_8)
        Files.writeString(typePkg.resolve("BadTypeConfig.java"), "package com.example;\nimport net.minecraftforge.common.config.Config;\n@Config(modid = \"demo\", type = Config.Type.CLASS)\npublic class BadTypeConfig { public static boolean ok = true; }\n", UTF_8)
        buildPass.apply(typeProj)
        resPass.apply(typeProj)
        val typeOut = typedPass.apply(typeProj)
        assertTrue(typeOut.refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION && "Config.Type.INSTANCE" in it.reason })
        valPass.apply(typeProj)
        assertEquals(validBuild, Files.readString(typeProj.resolve("build.gradle"), UTF_8))

        // 4. Negative (c): `@Mod.EventBusSubscriber` with non-static `@SubscribeEvent` OR `RegistryEvent` must refuse with zero disk mutation
        val subProj = tmp.resolve("m5-eb-refuse")
        val subPkg = subProj.resolve("src/main/java/com/example")
        Files.createDirectories(subPkg)
        Files.writeString(subProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(subPkg.resolve("DemoMod.java"), "package com.example;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(modid=\"demo\") public class DemoMod {}\n", UTF_8)
        Files.writeString(
            subPkg.resolve("BadSub.java"),
            """package com.example;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
@Mod.EventBusSubscriber(modid = "demo")
public class BadSub {
    @SubscribeEvent public void nonStatic(Object o) {}
    @SubscribeEvent public static void onReg(RegistryEvent event) {}
}
""",
            UTF_8,
        )
        buildPass.apply(subProj)
        resPass.apply(subProj)
        val subOut = typedPass.apply(subProj)
        assertTrue(subOut.refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT && "Non-static" in it.reason })
        assertTrue(subOut.refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT && "RegistryEvent" in it.reason })
        valPass.apply(subProj)
        assertEquals(validBuild, Files.readString(subProj.resolve("build.gradle"), UTF_8))

        // 5. Negative (d): `ConfigManager.sync` without any `@Config` class must refuse with zero disk mutation
        val syncProj = tmp.resolve("m5-sync-refuse")
        val syncPkg = syncProj.resolve("src/main/java/com/example")
        Files.createDirectories(syncPkg)
        Files.writeString(syncProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(syncPkg.resolve("DemoMod.java"), "package com.example;\nimport net.minecraftforge.common.config.Config;\nimport net.minecraftforge.common.config.ConfigManager;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(modid=\"demo\") public class DemoMod { void f() { ConfigManager.sync(\"demo\", Config.Type.INSTANCE); } }\n", UTF_8)
        buildPass.apply(syncProj)
        resPass.apply(syncProj)
        val syncOut = typedPass.apply(syncProj)
        assertTrue(syncOut.refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION && "no lowered @Config" in it.reason })
        valPass.apply(syncProj)
        assertEquals(validBuild, Files.readString(syncProj.resolve("build.gradle"), UTF_8))

        // 6. Negative (e): `CommandBase.getPlayer` with impure MinecraftServer arg must refuse EVALUATION_ORDER_UNSAFE with zero disk mutation
        val impureCmdProj = tmp.resolve("m5-impure-cmd-refuse")
        val impureCmdPkg = impureCmdProj.resolve("src/main/java/com/example")
        Files.createDirectories(impureCmdPkg)
        Files.writeString(impureCmdProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            impureCmdPkg.resolve("ImpureCmd.java"),
            """package com.example;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
public class ImpureCmd {
    MinecraftServer fetchSrv() { return null; }
    Object run(ICommandSender s) { return CommandBase.getPlayer(fetchSrv(), s, "a"); }
}
""",
            UTF_8,
        )
        buildPass.apply(impureCmdProj)
        resPass.apply(impureCmdProj)
        val impureCmdOut = typedPass.apply(impureCmdProj)
        assertTrue(
            impureCmdOut.refusals.any {
                it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_ICOMMAND_BRIDGE && "[EVALUATION_ORDER_UNSAFE]" in it.reason
            },
            "Impure CommandBase.getPlayer server arg must refuse EVALUATION_ORDER_UNSAFE: ${impureCmdOut.refusals}",
        )
        valPass.apply(impureCmdProj)
        assertEquals(validBuild, Files.readString(impureCmdProj.resolve("build.gradle"), UTF_8))

        // 7. Negative (f): ReflectionHelper.findMethod / ObfuscationReflectionHelper.findField with unverified 1.12.2-only SRG names must refuse fail-closed
        val badReflProj = tmp.resolve("m5-bad-refl-refuse")
        val badReflPkg = badReflProj.resolve("src/main/java/com/example")
        Files.createDirectories(badReflPkg)
        Files.writeString(badReflProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            badReflPkg.resolve("BadRefl.java"),
            """package com.example;
import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.fml.common.ObfuscationReflectionHelper;
import net.minecraftforge.fml.relauncher.ReflectionHelper;
public class BadRefl {
    Object m() { return ReflectionHelper.findMethod(GuiScreen.class, "onlyIn1122", "func_999999_z"); }
    Object f() { return ObfuscationReflectionHelper.findField(GuiScreen.class, "field_999999_z"); }
}
""",
            UTF_8,
        )
        buildPass.apply(badReflProj)
        resPass.apply(badReflProj)
        val badReflOut = typedPass.apply(badReflProj)
        assertEquals(
            2,
            badReflOut.refusals.count { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_REFLECTION_HELPER },
            "Unverified 1.12.2-only SRG names in ReflectionHelper/ObfuscationReflectionHelper must refuse fail-closed: ${badReflOut.refusals}",
        )
        valPass.apply(badReflProj)
        assertEquals(validBuild, Files.readString(badReflProj.resolve("build.gradle"), UTF_8))

        // 8. Negative (g): Unmapped `testCompile` dependency must refuse fail-closed with zero disk mutation
        val testDepProj = tmp.resolve("m5-test-dep-refuse")
        Files.createDirectories(testDepProj)
        val testDepBuild = validBuild + "\ndependencies {\n    testCompile 'junit:junit:4.12'\n}\n"
        Files.writeString(testDepProj.resolve("build.gradle"), testDepBuild, UTF_8)
        val testDepOut = buildPass.apply(testDepProj)
        assertTrue(
            testDepOut.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_DEP && "junit:junit:4.12" in it.reason },
            "Unmapped testCompile dependency must refuse fail-closed: ${testDepOut.refusals}",
        )
        valPass.apply(testDepProj)
        assertEquals(testDepBuild, Files.readString(testDepProj.resolve("build.gradle"), UTF_8))

        // 9. Negative (h): `GuiSlot#drawSlot` that uses `partialTicks` must refuse NON_LOSSLESS_FEATURE with zero disk mutation
        val badSlotProj = tmp.resolve("m5-bad-guislot-refuse")
        val badSlotPkg = badSlotProj.resolve("src/main/java/com/example")
        Files.createDirectories(badSlotPkg)
        Files.writeString(badSlotProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            badSlotPkg.resolve("BadSlot.java"),
            """package com.example;
import net.minecraft.client.gui.GuiSlot;
public class BadSlot extends GuiSlot {
    @Override protected void drawSlot(int id, int x, int y, int h, int mx, int my, float pt) {
        System.out.println(pt);
    }
}
""",
            UTF_8,
        )
        buildPass.apply(badSlotProj)
        resPass.apply(badSlotProj)
        val badSlotOut = typedPass.apply(badSlotProj)
        assertTrue(
            badSlotOut.refusals.any {
                it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_GUI_WIDGET_SIGNATURES && "GuiSlot#drawSlot" in it.reason
            },
            "GuiSlot#drawSlot using partialTicks must refuse NON_LOSSLESS_FEATURE: ${badSlotOut.refusals}",
        )
        valPass.apply(badSlotProj)
        assertEquals(validBuild, Files.readString(badSlotProj.resolve("build.gradle"), UTF_8))
    }

    @Test
    fun `m6 expanded stable22 srg tables, gradle 4_9+ tasks_register refusal, private AT field check, changeDimension and RenderManager renderEntity contracts`(@TempDir tmp: Path) {
        val mappings = Forge1122BackportMappings.INSTANCE
        assertTrue(mappings.fieldRenames.size >= 1700, "Expected expanded bytecode-verified field table: ${mappings.fieldRenames.size}")
        assertTrue(mappings.methodRenames.values.flatten().size >= 1300, "Expected expanded bytecode-verified method table")
        assertEquals("field_146596_f", mappings.fieldRenames["net.minecraft.client.gui.GuiShareToLan" to "allowCheatsButton"]?.toName)
        assertEquals("field_146597_g", mappings.fieldRenames["net.minecraft.client.gui.GuiShareToLan" to "gameModeButton"]?.toName)
        assertTrue(
            mappings.methodRenames[Triple("net.minecraft.client.resources.ResourcePackListEntryFound", "getResourcePackEntry", 0)]
                ?.any { it.toName == "func_148318_i" } == true,
        )

        val sdkDir = tmp.resolve("sdk")
        Files.createDirectories(sdkDir)
        val sdkPair = createSyntheticSdkPair(sdkDir)
        val ctx = Forge1122BackportSdkContext(sdkPair)
        val buildPass = Forge1122ToForge189GradleBuildPass(ctx)
        val resPass = Forge1122ToForge189ResourcePass(ctx)
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val validBuild = """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' }
            }
            apply plugin: 'net.minecraftforge.gradle.forge'
            minecraft { version = '1.12.2-14.23.5.2860'; mappings = 'snapshot_20171003'; runDir = 'run' }
        """.trimIndent() + "\n"

        // 1. Positive: public AT unlocks GuiShareToLan -> stable_22 SRG field_146596_f/field_146597_g;
        //    ResourcePackListEntryFound -> func_148318_i; statement-position Entity#changeDimension(int) -> travelToDimension(int);
        //    RenderManager#renderEntity(7 args) -> doRenderEntity(7 args).
        val okProj = tmp.resolve("m6-positive")
        val okPkg = okProj.resolve("src/main/java/com/example")
        val okRes = okProj.resolve("src/main/resources")
        Files.createDirectories(okPkg)
        Files.createDirectories(okRes)
        Files.writeString(okProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            okRes.resolve("demo_at.cfg"),
            "public net.minecraft.client.gui.GuiShareToLan field_146596_f\npublic net.minecraft.client.gui.GuiShareToLan field_146597_g\n",
            UTF_8,
        )
        Files.writeString(
            okPkg.resolve("M6Demo.java"),
            """package com.example;
import net.minecraft.client.gui.GuiShareToLan;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.resources.ResourcePackListEntryFound;
import net.minecraft.entity.Entity;
import net.minecraftforge.fml.common.Mod;

@Mod(modid = "m6demo", version = "1.0")
public class M6Demo {
    Object run(GuiShareToLan lan, ResourcePackListEntryFound rp, Entity e, RenderManager rm) {
        Object a = lan.allowCheatsButton;
        Object b = lan.gameModeButton;
        e.changeDimension(-1);
        rm.renderEntity(e, 0.0, 0.0, 0.0, 0.2f, 0.2f, false);
        return a != null && b != null ? rp.getResourcePackEntry() : null;
    }
}
""",
            UTF_8,
        )
        // Same-arity project overloads must survive, including a consumed local return value.
        // Real inherited SDK calls in the same subclasses must still migrate.
        val overloadFile = okPkg.resolve("Overloads.java")
        Files.writeString(
            overloadFile,
            """package com.example;
import net.minecraft.entity.Entity;
import net.minecraft.client.renderer.entity.RenderManager;
class Overloads {
    static class LocalEntity extends Entity {
        String changeDimension(String text) { return text; }
        String check() {
            changeDimension("local");
            this.changeDimension("qualified");
            changeDimension(1);
            return changeDimension("value");
        }
    }
    static class LocalRenderer extends RenderManager {
        void renderEntity(String text, double x, double y, double z, float a, float b, boolean flag) {}
        void check(Entity e) {
            renderEntity("local", 0d, 0d, 0d, 0f, 0f, false);
            this.renderEntity("qualified", 0d, 0d, 0d, 0f, 0f, false);
            renderEntity(e, 0d, 0d, 0d, 0f, 0f, false);
        }
    }
}
""",
            UTF_8,
        )
        assertEquals(0, buildPass.apply(okProj).errorCount)
        assertEquals(0, resPass.apply(okProj).errorCount)
        val okTyped = typedPass.apply(okProj)
        assertTrue(okTyped.refusals.isEmpty(), "Expected 0 refusals: ${okTyped.refusals}")
        val okVal = valPass.apply(okProj)
        assertTrue(okVal.refusals.isEmpty(), "Expected 0 validation refusals: ${okVal.refusals}")
        val okSrc = Files.readString(okPkg.resolve("M6Demo.java"), UTF_8)
        assertTrue("lan.field_146596_f" in okSrc, okSrc)
        assertTrue("lan.field_146597_g" in okSrc, okSrc)
        assertTrue("e.travelToDimension(-1);" in okSrc, okSrc)
        assertTrue("rm.doRenderEntity(e, 0.0, 0.0, 0.0, 0.2f, 0.2f, false);" in okSrc, okSrc)
        assertTrue("rp.func_148318_i()" in okSrc, okSrc)
        val overloadSrc = Files.readString(overloadFile, UTF_8)
        assertTrue("""changeDimension("local");""" in overloadSrc, overloadSrc)
        assertTrue("""this.changeDimension("qualified");""" in overloadSrc, overloadSrc)
        assertTrue("""return changeDimension("value");""" in overloadSrc, overloadSrc)
        assertTrue("travelToDimension(1);" in overloadSrc, overloadSrc)
        assertTrue("""renderEntity("local", 0d, 0d, 0d, 0f, 0f, false);""" in overloadSrc, overloadSrc)
        assertTrue("""this.renderEntity("qualified", 0d, 0d, 0d, 0f, 0f, false);""" in overloadSrc, overloadSrc)
        assertTrue("doRenderEntity(e, 0d, 0d, 0d, 0f, 0f, false);" in overloadSrc, overloadSrc)

        // 2. Negative (a): GuiShareToLan#allowCheatsButton WITHOUT public AT refuses fail-closed with zero disk mutation
        val noAtProj = tmp.resolve("m6-no-at-refuse")
        val noAtPkg = noAtProj.resolve("src/main/java/com/example")
        Files.createDirectories(noAtPkg)
        Files.writeString(noAtProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            noAtPkg.resolve("NoAt.java"),
            "package com.example;\nimport net.minecraft.client.gui.GuiShareToLan;\npublic class NoAt { Object f(GuiShareToLan lan) { return lan.allowCheatsButton; } }\n",
            UTF_8,
        )
        buildPass.apply(noAtProj)
        resPass.apply(noAtProj)
        val noAtOut = typedPass.apply(noAtProj)
        assertTrue(
            noAtOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_FIELD_RENAME && "field_146596_f" in it.reason },
            "Private target field without public AT must refuse: ${noAtOut.refusals}",
        )
        valPass.apply(noAtProj)
        assertEquals(validBuild, Files.readString(noAtProj.resolve("build.gradle"), UTF_8))

        // 3. Negative (b): Unrenamed private 1.12.2-only field on SDK receiver refuses fail-closed with zero disk mutation
        val privAbsentProj = tmp.resolve("m6-priv-absent-refuse")
        val privAbsentPkg = privAbsentProj.resolve("src/main/java/com/example")
        Files.createDirectories(privAbsentPkg)
        Files.writeString(privAbsentProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            privAbsentPkg.resolve("PrivAbsent.java"),
            "package com.example;\nimport net.minecraft.client.gui.GuiShareToLan;\npublic class PrivAbsent { boolean f(GuiShareToLan lan) { return lan.onlyIn1122Private; } }\n",
            UTF_8,
        )
        buildPass.apply(privAbsentProj)
        resPass.apply(privAbsentProj)
        val privAbsentOut = typedPass.apply(privAbsentProj)
        assertTrue(
            privAbsentOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_FIELD_RENAME && "onlyIn1122Private" in it.reason },
            "Absent private SDK field must refuse fail-closed: ${privAbsentOut.refusals}",
        )
        valPass.apply(privAbsentProj)
        assertEquals(validBuild, Files.readString(privAbsentProj.resolve("build.gradle"), UTF_8))

        // 4. Negative (c): Value-consuming Entity#changeDimension(int) refuses NON_LOSSLESS_FEATURE with zero disk mutation
        val valDimProj = tmp.resolve("m6-change-dim-val-refuse")
        val valDimPkg = valDimProj.resolve("src/main/java/com/example")
        Files.createDirectories(valDimPkg)
        Files.writeString(valDimProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            valDimPkg.resolve("ValDim.java"),
            "package com.example;\nimport net.minecraft.entity.Entity;\npublic class ValDim { Entity f(Entity e) { return e.changeDimension(0); } }\n",
            UTF_8,
        )
        buildPass.apply(valDimProj)
        resPass.apply(valDimProj)
        val valDimOut = typedPass.apply(valDimProj)
        assertTrue(
            valDimOut.refusals.any {
                it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_ENTITY_CHANGE_DIMENSION && "[NON_LOSSLESS_FEATURE]" in it.reason
            },
            "Value-consuming Entity#changeDimension(int) must refuse NON_LOSSLESS_FEATURE: ${valDimOut.refusals}",
        )
        valPass.apply(valDimProj)
        assertEquals(validBuild, Files.readString(valDimProj.resolve("build.gradle"), UTF_8))

        // 5. Negative (d): Gradle 4.9+ `tasks.register(...)` refuses UNSUPPORTED_LOADER_API with zero disk mutation
        val regTaskProj = tmp.resolve("m6-tasks-register-refuse")
        Files.createDirectories(regTaskProj)
        val regTaskBuild = validBuild + "\ntasks.register('customTask') { doLast { println 'hi' } }\n"
        Files.writeString(regTaskProj.resolve("build.gradle"), regTaskBuild, UTF_8)
        val regTaskOut = buildPass.apply(regTaskProj)
        assertTrue(
            regTaskOut.refusals.any {
                it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_DEP && "tasks.register" in it.reason
            },
            "Gradle 4.9+ tasks.register must refuse fail-closed: ${regTaskOut.refusals}",
        )
        valPass.apply(regTaskProj)
        assertEquals(regTaskBuild, Files.readString(regTaskProj.resolve("build.gradle"), UTF_8))
    }

    @Test
    fun `m7 empty config category, EntityInteractEvent, ExplosionEvent and FMLFingerprint getters, NetHandlerPlayServer disconnect, ByteBuf writeCharSequence, and soundness guards`(@TempDir tmp: Path) {
        val sdkDir = tmp.resolve("sdk")
        Files.createDirectories(sdkDir)
        val sdkPair = createSyntheticSdkPair(sdkDir)
        val ctx = Forge1122BackportSdkContext(sdkPair)
        val buildPass = Forge1122ToForge189GradleBuildPass(ctx)
        val resPass = Forge1122ToForge189ResourcePass(ctx)
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val validBuild = """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' }
            }
            apply plugin: 'net.minecraftforge.gradle.forge'
            minecraft { version = '1.12.2-14.23.5.2860'; mappings = 'snapshot_20171003'; runDir = 'run' }
        """.trimIndent() + "\n"

        // 1. Positive: all M7 lossless rules together
        val okProj = tmp.resolve("m7-positive")
        val okPkg = okProj.resolve("src/main/java/com/example")
        Files.createDirectories(okPkg)
        Files.writeString(okProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            okPkg.resolve("M7Mod.java"),
            """package com.example;
import io.netty.buffer.ByteBuf;
import java.nio.charset.StandardCharsets;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.Explosion;
import net.minecraft.world.World;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.world.ExplosionEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

@Mod(modid = "m7demo", version = "1.0")
public class M7Mod {
    @SubscribeEvent
    public void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        EntityPlayer p = event.getEntityPlayer();
        Entity t = event.getTarget();
        World w = event.getWorld();
        if (p != null && t != null && w != null) {}
    }

    @SubscribeEvent
    public void onExplosion(ExplosionEvent event) {
        Explosion ex = event.getExplosion();
        World w = event.getWorld();
        if (ex != null && w != null) {}
    }

    public Object onFingerprint(FMLFingerprintViolationEvent event) {
        return event.isDirectory() ? null : event.getSource();
    }

    public void kickAndWrite(NetHandlerPlayServer conn, ByteBuf buf, String addr, CharSequence cs, Entity e, net.minecraft.command.ICommand cmd, net.minecraft.server.MinecraftServer srv, net.minecraft.command.ICommandSender sender) {
        conn.disconnect(new TextComponentString("kicked"));
        buf.writeCharSequence(addr, StandardCharsets.UTF_8);
        buf.writeCharSequence(cs, StandardCharsets.UTF_8);
        String uid = e.getCachedUniqueIdString();
        if (uid != null && cmd.checkPermission(srv, sender)) {}
    }
}
""",
            UTF_8,
        )
        Files.writeString(
            okPkg.resolve("M7Config.java"),
            """package com.example;
import net.minecraftforge.common.config.Config;

@Config(modid = "m7demo", category = "")
public class M7Config {
    @Config.Name("Restrictions")
    public static Restrictions restrictions = new Restrictions();

    public static class Restrictions {
        @Config.Name("Range")
        public int range = 100;
    }
}
""",
            UTF_8,
        )
        assertEquals(0, buildPass.apply(okProj).errorCount)
        assertEquals(0, resPass.apply(okProj).errorCount)
        val okTyped = typedPass.apply(okProj)
        assertTrue(okTyped.refusals.isEmpty(), "Expected 0 typed refusals: ${okTyped.refusals}")
        val okVal = valPass.apply(okProj)
        assertTrue(okVal.refusals.isEmpty(), "Expected 0 validation refusals: ${okVal.refusals}")

        val modSrc = Files.readString(okPkg.resolve("M7Mod.java"), UTF_8)
        assertTrue("onEntityInteract(EntityInteractEvent event)" in modSrc, modSrc)
        assertTrue("event.entityPlayer" in modSrc, modSrc)
        assertTrue("event.target" in modSrc, modSrc)
        assertTrue("event.entityPlayer.worldObj" in modSrc, modSrc)
        assertTrue("event.explosion" in modSrc, modSrc)
        assertTrue("event.world" in modSrc, modSrc)
        assertTrue("event.isDirectory" in modSrc, modSrc)
        assertTrue("event.source" in modSrc, modSrc)
        assertTrue("""conn.kickPlayerFromServer("kicked");""" in modSrc, modSrc)
        assertTrue("buf.writeBytes((addr).getBytes(StandardCharsets.UTF_8));" in modSrc, modSrc)
        assertTrue("buf.writeBytes((cs).toString().getBytes(StandardCharsets.UTF_8));" in modSrc, modSrc)
        assertTrue("e.getUniqueID().toString()" in modSrc, modSrc)
        assertTrue("cmd.canCommandSenderUseCommand(sender)" in modSrc, modSrc)

        val cfgSrc = Files.readString(okPkg.resolve("M7Config.java"), UTF_8)
        assertTrue("\"restrictions\"" in cfgSrc, cfgSrc)
        assertFalse("\".restrictions\"" in cfgSrc, "Leading-dot category must not be generated: $cfgSrc")

        // 2. Negative (a): Non-literal ITextComponent in NetHandlerPlayServer#disconnect refuses fail-closed
        val discProj = tmp.resolve("m7-disconnect-refuse")
        val discPkg = discProj.resolve("src/main/java/com/example")
        Files.createDirectories(discPkg)
        Files.writeString(discProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            discPkg.resolve("BadDisc.java"),
            "package com.example;\nimport net.minecraft.network.NetHandlerPlayServer;\nimport net.minecraft.util.text.ITextComponent;\npublic class BadDisc { void f(NetHandlerPlayServer c, ITextComponent msg) { c.disconnect(msg); } }\n",
            UTF_8,
        )
        buildPass.apply(discProj); resPass.apply(discProj)
        val discOut = typedPass.apply(discProj)
        assertTrue(
            discOut.refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_NET_HANDLER_DISCONNECT && "[NON_LOSSLESS_FEATURE]" in it.reason },
            "Arbitrary ITextComponent disconnect must refuse: ${discOut.refusals}",
        )
        valPass.apply(discProj)
        assertEquals(validBuild, Files.readString(discProj.resolve("build.gradle"), UTF_8))

        // 3. Negative (b): Value-consuming ByteBuf#writeCharSequence refuses fail-closed
        val bufProj = tmp.resolve("m7-bytebuf-refuse")
        val bufPkg = bufProj.resolve("src/main/java/com/example")
        Files.createDirectories(bufPkg)
        Files.writeString(bufProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            bufPkg.resolve("BadBuf.java"),
            "package com.example;\nimport io.netty.buffer.ByteBuf;\nimport java.nio.charset.StandardCharsets;\npublic class BadBuf { int f(ByteBuf b, String s) { return b.writeCharSequence(s, StandardCharsets.UTF_8); } }\n",
            UTF_8,
        )
        buildPass.apply(bufProj); resPass.apply(bufProj)
        val bufOut = typedPass.apply(bufProj)
        assertTrue(
            bufOut.refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_BYTEBUF_WRITE_CHAR_SEQUENCE && "[NON_LOSSLESS_FEATURE]" in it.reason },
            "Value-consuming writeCharSequence must refuse: ${bufOut.refusals}",
        )
        valPass.apply(bufProj)
        assertEquals(validBuild, Files.readString(bufProj.resolve("build.gradle"), UTF_8))

        // 4. Negative (c): Same-name SDK method with incompatible return type (Item#getRegistryName: ResourceLocation -> String) refuses fail-closed
        val regProj = tmp.resolve("m7-ret-mismatch-refuse")
        val regPkg = regProj.resolve("src/main/java/com/example")
        Files.createDirectories(regPkg)
        Files.writeString(regProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            regPkg.resolve("BadReg.java"),
            "package com.example;\nimport net.minecraft.item.Item;\nimport net.minecraft.util.ResourceLocation;\npublic class BadReg { ResourceLocation f(Item item) { return item.getRegistryName(); } }\n",
            UTF_8,
        )
        buildPass.apply(regProj); resPass.apply(regProj)
        val regOut = typedPass.apply(regProj)
        assertTrue(
            regOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_METHOD_RENAME && "getRegistryName" in it.reason && "[NON_LOSSLESS_FEATURE]" in it.reason },
            "Incompatible return-type SDK method must refuse: ${regOut.refusals}",
        )
        valPass.apply(regProj)
        assertEquals(validBuild, Files.readString(regProj.resolve("build.gradle"), UTF_8))

        // 5. Negative (d): Unresolved non-snapshot_20171003 method call on pure SDK receiver (stable_39 World#getChunk) refuses fail-closed
        val s39Proj = tmp.resolve("m7-stable39-refuse")
        val s39Pkg = s39Proj.resolve("src/main/java/com/example")
        Files.createDirectories(s39Pkg)
        Files.writeString(s39Proj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            s39Pkg.resolve("BadStable39.java"),
            "package com.example;\nimport net.minecraft.util.math.BlockPos;\nimport net.minecraft.world.World;\npublic class BadStable39 { Object f(World w, BlockPos p) { return w.getChunk(p); } }\n",
            UTF_8,
        )
        buildPass.apply(s39Proj); resPass.apply(s39Proj)
        val s39Out = typedPass.apply(s39Proj)
        assertTrue(
            s39Out.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_METHOD_RENAME && "getChunk" in it.reason && "[MISSING_TARGET_SDK]" in it.reason },
            "Unresolved stable_39 SDK call must refuse: ${s39Out.refusals}",
        )
        valPass.apply(s39Proj)
        assertEquals(validBuild, Files.readString(s39Proj.resolve("build.gradle"), UTF_8))

        // 6. Negative (e): 1.12.2-only Forge SDK class absent from target 1.8.9 SDK (PermissionAPI) refuses in ValidationPass with zero disk mutation
        val permProj = tmp.resolve("m7-absent-forge-type-refuse")
        val permPkg = permProj.resolve("src/main/java/com/example")
        Files.createDirectories(permPkg)
        Files.writeString(permProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            permPkg.resolve("BadPerm.java"),
            "package com.example;\nimport net.minecraftforge.server.permission.PermissionAPI;\npublic class BadPerm extends PermissionAPI {}\n",
            UTF_8,
        )
        buildPass.apply(permProj); resPass.apply(permProj); typedPass.apply(permProj)
        val permVal = valPass.apply(permProj)
        assertTrue(
            permVal.refusals.any { it.ruleId == Forge1122ToForge189ValidationPass.RULE_RESIDUAL_1122_IMPORT && "PermissionAPI" in it.reason },
            "1.12.2-only Forge SDK class must refuse fail-closed: ${permVal.refusals}",
        )
        assertEquals(validBuild, Files.readString(permProj.resolve("build.gradle"), UTF_8))

        // 7. Negative (f): Impure MinecraftServer arg in ICommand#checkPermission refuses EVALUATION_ORDER_UNSAFE with zero disk mutation
        val impureProj = tmp.resolve("m7-impure-checkperm-refuse")
        val impurePkg = impureProj.resolve("src/main/java/com/example")
        Files.createDirectories(impurePkg)
        Files.writeString(impureProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            impurePkg.resolve("BadPermCall.java"),
            "package com.example;\nimport net.minecraft.command.ICommand;\nimport net.minecraft.command.ICommandSender;\nimport net.minecraft.server.MinecraftServer;\npublic class BadPermCall { MinecraftServer sideEffect() { return null; } boolean f(ICommand c, ICommandSender s) { return c.checkPermission(sideEffect(), s); } }\n",
            UTF_8,
        )
        buildPass.apply(impureProj); resPass.apply(impureProj)
        val impureOut = typedPass.apply(impureProj)
        assertTrue(
            impureOut.refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_ICOMMAND_BRIDGE && "[EVALUATION_ORDER_UNSAFE]" in it.reason },
            "Impure server arg in checkPermission must refuse EVALUATION_ORDER_UNSAFE: ${impureOut.refusals}",
        )
        valPass.apply(impureProj)
        assertEquals(validBuild, Files.readString(impureProj.resolve("build.gradle"), UTF_8))
    }

    @Test
    fun `m8 LivingAttackEvent, RenderLivingEvent, EntityPlayer armor and inventory rules, ItemTooltipEvent getFlags, FMLLog getLogger, and Gradle apply plugin guard`(@TempDir tmp: Path) {
        val sdkDir = tmp.resolve("sdk")
        Files.createDirectories(sdkDir)
        val sdkPair = createSyntheticSdkPair(sdkDir)
        val ctx = Forge1122BackportSdkContext(sdkPair)
        val buildPass = Forge1122ToForge189GradleBuildPass(ctx)
        val resPass = Forge1122ToForge189ResourcePass(ctx)
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val validBuild = """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' }
            }
            apply plugin: 'net.minecraftforge.gradle.forge'
            minecraft { version = '1.12.2-14.23.5.2860'; mappings = 'snapshot_20171003'; runDir = 'run' }
        """.trimIndent() + "\n"

        // 1. Positive: all M8 lossless rules together
        val okProj = tmp.resolve("m8-positive")
        val okPkg = okProj.resolve("src/main/java/com/example")
        Files.createDirectories(okPkg)
        Files.writeString(okProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            okPkg.resolve("M8Mod.java"),
            """package com.example;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.MobEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.PotionEffect;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.fml.common.FMLLog;
import net.minecraftforge.fml.common.Mod;

@Mod(modid = "m8demo", version = "1.0")
public class M8Mod {
    public boolean check(LivingAttackEvent atk, RenderLivingEvent ren, ItemTooltipEvent tip, EntityPlayer player, ItemStack stack, boolean flag) {
        FMLLog.log.info("hello");
        FMLLog.info("static-ok");
        boolean added = player.addItemStackToInventory(stack);
        Iterable<ItemStack> armor = player.getArmorInventoryList();
        PotionEffect e2 = new PotionEffect(MobEffects.SPEED, 200);
        PotionEffect e5 = new PotionEffect(flag ? MobEffects.SPEED : MobEffects.SPEED, 200, 1, false, true);
        PotionEffect copy = new PotionEffect(e2);
        return added && armor != null && e5 != null && copy != null && atk.getSource() != null && atk.getAmount() > 0f && ren.getEntity() != null && ren.getX() >= 0.0 && tip.getFlags().isAdvanced();
    }
}
""",
            UTF_8,
        )
        assertEquals(0, buildPass.apply(okProj).errorCount)
        assertEquals(0, resPass.apply(okProj).errorCount)
        val okTyped = typedPass.apply(okProj)
        assertTrue(okTyped.refusals.isEmpty(), "Expected 0 typed refusals: ${okTyped.refusals}")
        val okVal = valPass.apply(okProj)
        assertTrue(okVal.refusals.isEmpty(), "Expected 0 validation refusals: ${okVal.refusals}")

        val src = Files.readString(okPkg.resolve("M8Mod.java"), UTF_8)
        assertTrue("""FMLLog.getLogger().info("hello");""" in src, src)
        assertTrue("""FMLLog.info("static-ok");""" in src, src)
        assertTrue("player.inventory.addItemStackToInventory(stack)" in src, src)
        assertTrue("java.util.Arrays.asList(player.getInventory())" in src, src)
        assertTrue("atk.source" in src, src)
        assertTrue("atk.ammount" in src, src)
        assertTrue("ren.entity" in src, src)
        assertTrue("ren.x" in src, src)
        assertTrue("tip.showAdvancedItemTooltips" in src, src)
        assertTrue("new PotionEffect(Potion.moveSpeed.getId(), 200)" in src, src)
        assertTrue("new PotionEffect((flag ? Potion.moveSpeed : Potion.moveSpeed).getId(), 200, 1, false, true)" in src, src)
        assertTrue("new PotionEffect(e2)" in src, src)

        // 2. Negative (a): Non-player Entity#getArmorInventoryList() must NOT rewrite and must refuse fail-closed
        val nonPlayerProj = tmp.resolve("m8-nonplayer-armor-refuse")
        val nonPlayerPkg = nonPlayerProj.resolve("src/main/java/com/example")
        Files.createDirectories(nonPlayerPkg)
        Files.writeString(nonPlayerProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            nonPlayerPkg.resolve("BadArmor.java"),
            "package com.example;\nimport net.minecraft.entity.Entity;\npublic class BadArmor { Iterable<?> f(Entity e) { return e.getArmorInventoryList(); } }\n",
            UTF_8,
        )
        buildPass.apply(nonPlayerProj); resPass.apply(nonPlayerProj)
        val nonPlayerOut = typedPass.apply(nonPlayerProj)
        assertTrue(
            nonPlayerOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_METHOD_RENAME && "getArmorInventoryList" in it.reason },
            "Non-player Entity#getArmorInventoryList must refuse fail-closed: ${nonPlayerOut.refusals}",
        )
        valPass.apply(nonPlayerProj)
        assertEquals(validBuild, Files.readString(nonPlayerProj.resolve("build.gradle"), UTF_8))

        // 3. Negative (b): Standalone ItemTooltipEvent#getFlags() (escaping ITooltipFlag) must refuse fail-closed
        val flagProj = tmp.resolve("m8-tooltip-flag-refuse")
        val flagPkg = flagProj.resolve("src/main/java/com/example")
        Files.createDirectories(flagPkg)
        Files.writeString(flagProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            flagPkg.resolve("BadFlag.java"),
            "package com.example;\nimport net.minecraftforge.event.entity.player.ItemTooltipEvent;\npublic class BadFlag { Object f(ItemTooltipEvent e) { return e.getFlags(); } }\n",
            UTF_8,
        )
        buildPass.apply(flagProj); resPass.apply(flagProj)
        val flagOut = typedPass.apply(flagProj)
        assertTrue(
            flagOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_METHOD_RENAME && "getFlags" in it.reason },
            "Standalone ItemTooltipEvent#getFlags() must refuse fail-closed: ${flagOut.refusals}",
        )
        valPass.apply(flagProj)
        assertEquals(validBuild, Files.readString(flagProj.resolve("build.gradle"), UTF_8))

        // 4. Negative (c): Unmapped `apply plugin: 'net.cazzar.gradle.modsio'` refuses UNSUPPORTED_LOADER_API with zero disk mutation
        val plugProj = tmp.resolve("m8-apply-plugin-refuse")
        Files.createDirectories(plugProj)
        val badPlugBuild = validBuild + "\napply plugin: 'net.cazzar.gradle.modsio'\n"
        Files.writeString(plugProj.resolve("build.gradle"), badPlugBuild, UTF_8)
        val plugOut = buildPass.apply(plugProj)
        assertTrue(
            plugOut.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_DEP && "net.cazzar.gradle.modsio" in it.reason },
            "Unmapped apply plugin must refuse fail-closed: ${plugOut.refusals}",
        )
        valPass.apply(plugProj)
        assertEquals(badPlugBuild, Files.readString(plugProj.resolve("build.gradle"), UTF_8))

        // 5. Negative (d): 1-arg PotionEffect(Potion) has no 1-arg (int) ctor on 1.8.9 and refuses fail-closed with zero disk mutation
        val potProj = tmp.resolve("m8-potion-1arg-refuse")
        val potPkg = potProj.resolve("src/main/java/com/example")
        Files.createDirectories(potPkg)
        Files.writeString(potProj.resolve("build.gradle"), validBuild, UTF_8)
        Files.writeString(
            potPkg.resolve("BadPot.java"),
            "package com.example;\nimport net.minecraft.init.MobEffects;\nimport net.minecraft.potion.PotionEffect;\npublic class BadPot { PotionEffect f() { return new PotionEffect(MobEffects.SPEED); } }\n",
            UTF_8,
        )
        buildPass.apply(potProj); resPass.apply(potProj)
        val potOut = typedPass.apply(potProj)
        assertTrue(
            potOut.refusals.any { it.ruleId == Forge1122GameplayAndFmlRewriters.RULE_POTION_EFFECT_CTOR && "[MISSING_TARGET_SDK]" in it.reason },
            "1-arg PotionEffect(Potion) must refuse fail-closed: ${potOut.refusals}",
        )
        valPass.apply(potProj)
        assertEquals(validBuild, Files.readString(potProj.resolve("build.gradle"), UTF_8))
    }

    @Test
    fun `m9 EntityViewRenderEvent FogDensity and state, GlStateManager FogMode, Particle lifecycle, unused ConfigManager import, publishing and unused Maven repos, and local files dep guard`(@TempDir tmp: Path) {
        val sdkDir = tmp.resolve("sdk")
        Files.createDirectories(sdkDir)
        val sdkPair = createSyntheticSdkPair(sdkDir)
        val ctx = Forge1122BackportSdkContext(sdkPair)
        val buildPass = Forge1122ToForge189GradleBuildPass(ctx)
        val resPass = Forge1122ToForge189ResourcePass(ctx)
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val unusedRepoBuild = """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net' } }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.3-SNAPSHOT' }
            }
            apply plugin: 'net.minecraftforge.gradle.forge'
            repositories {
                maven { url = 'https://maven.mcmoddev.com' }
            }
            minecraft { version = '1.12.2-14.23.5.2860'; mappings = 'snapshot_20171003'; runDir = 'run' }
            dependencies {
                compile fileTree(dir: 'libs', include: ['*.jar'])
            }
            publishing {
                repositories {
                    maven { url "https://maven.saps.dev/minecraft" }
                }
            }
        """.trimIndent() + "\n"

        // 1. Positive: all M9 lossless rules together
        val okProj = tmp.resolve("m9-positive")
        val okPkg = okProj.resolve("src/main/java/com/example")
        Files.createDirectories(okPkg)
        Files.writeString(okProj.resolve("build.gradle"), unusedRepoBuild, UTF_8)
        Files.writeString(
            okPkg.resolve("M9Cfg.java"),
            """package com.example;
import net.minecraftforge.common.config.Config;
@Config(modid = "m9demo")
public class M9Cfg {
    public static boolean enabled = true;
}
""",
            UTF_8,
        )
        Files.writeString(
            okPkg.resolve("M9Mod.java"),
            """package com.example;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraftforge.client.event.EntityViewRenderEvent;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.fml.common.Mod;

@Mod(modid = "m9demo", version = "1.0")
public class M9Mod {
    public boolean handle(EntityViewRenderEvent.FogDensity fd, EntityViewRenderEvent.FogColors fc, Particle p) {
        if (M9Cfg.enabled && fd.getState().getMaterial() == Material.WATER) {
            GlStateManager.setFog(GlStateManager.FogMode.EXP);
            GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
            fd.setDensity(fd.getDensity() * 0.5f);
        }
        Block b = fd.getState().getBlock();
        fc.setRed(fc.getRed());
        if (p.isAlive()) {
            p.setExpired();
        }
        return b != null;
    }
}
""",
            UTF_8,
        )
        assertEquals(0, buildPass.apply(okProj).errorCount)
        assertEquals(0, resPass.apply(okProj).errorCount)
        val okTyped = typedPass.apply(okProj)
        assertTrue(okTyped.refusals.isEmpty(), "Expected 0 typed refusals: ${okTyped.refusals}")
        val okVal = valPass.apply(okProj)
        assertTrue(okVal.refusals.isEmpty(), "Expected 0 validation refusals: ${okVal.refusals}")

        val outBuild = Files.readString(okProj.resolve("build.gradle"), UTF_8)
        assertFalse("maven.mcmoddev.com" in outBuild, "Unused 3rd-party Maven repo must be stripped: $outBuild")
        assertFalse("maven.saps.dev" in outBuild, "Publishing block must be stripped: $outBuild")

        val outMod = Files.readString(okPkg.resolve("M9Mod.java"), UTF_8)
        assertFalse("ConfigManager" in outMod, "Unused ConfigManager import must be cleaned up: $outMod")
        assertTrue("fd.block.getMaterial()" in outMod, outMod)
        assertTrue("Block b = fd.block;" in outMod, outMod)
        assertTrue("GlStateManager.setFog(2048)" in outMod, outMod)
        assertTrue("GlStateManager.blendFunc(770, 771)" in outMod, outMod)
        assertTrue("GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0)" in outMod, outMod)
        assertTrue("fd.density = fd.density * 0.5f;" in outMod, outMod)
        assertTrue("fc.red = fc.red;" in outMod, outMod)
        assertTrue("EntityFX p" in outMod && "p.isEntityAlive()" in outMod && "p.setDead()" in outMod, outMod)

        // 2. Negative (a): Standalone EntityViewRenderEvent#getState() refuses fail-closed
        val stateProj = tmp.resolve("m9-evre-state-refuse")
        val statePkg = stateProj.resolve("src/main/java/com/example")
        Files.createDirectories(statePkg)
        Files.writeString(stateProj.resolve("build.gradle"), unusedRepoBuild, UTF_8)
        Files.writeString(
            statePkg.resolve("BadState.java"),
            "package com.example;\nimport net.minecraft.block.state.IBlockState;\nimport net.minecraftforge.client.event.EntityViewRenderEvent;\npublic class BadState { IBlockState f(EntityViewRenderEvent e) { return e.getState(); } }\n",
            UTF_8,
        )
        buildPass.apply(stateProj); resPass.apply(stateProj)
        val stateOut = typedPass.apply(stateProj)
        assertTrue(
            stateOut.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_METHOD_RENAME && "getState" in it.reason },
            "Standalone EntityViewRenderEvent#getState() must refuse: ${stateOut.refusals}",
        )
        valPass.apply(stateProj)
        assertEquals(unusedRepoBuild, Files.readString(stateProj.resolve("build.gradle"), UTF_8))

        // 3. Negative (b): Escaping GlStateManager.FogMode field refuses fail-closed
        val fogProj = tmp.resolve("m9-fogmode-refuse")
        val fogPkg = fogProj.resolve("src/main/java/com/example")
        Files.createDirectories(fogPkg)
        Files.writeString(fogProj.resolve("build.gradle"), unusedRepoBuild, UTF_8)
        Files.writeString(
            fogPkg.resolve("BadFog.java"),
            "package com.example;\nimport net.minecraft.client.renderer.GlStateManager;\npublic class BadFog { GlStateManager.FogMode mode = GlStateManager.FogMode.EXP; }\n",
            UTF_8,
        )
        buildPass.apply(fogProj); resPass.apply(fogProj); typedPass.apply(fogProj)
        val fogVal = valPass.apply(fogProj)
        assertTrue(
            fogVal.refusals.any { it.ruleId == Forge1122ToForge189ValidationPass.RULE_RESIDUAL_1122_IMPORT && "FogMode" in it.reason },
            "Escaping GlStateManager.FogMode must refuse fail-closed: ${fogVal.refusals}",
        )
        assertEquals(unusedRepoBuild, Files.readString(fogProj.resolve("build.gradle"), UTF_8))

        // 4. Negative (c): Local `compile files('libs/SomeMod-1.12.2.jar')` refuses UNSUPPORTED_LOADER_API with zero disk mutation
        val filesProj = tmp.resolve("m9-files-dep-refuse")
        Files.createDirectories(filesProj)
        val badFilesBuild = unusedRepoBuild.replace("compile fileTree(dir: 'libs', include: ['*.jar'])", "compile files('libs/SomeMod-1.12.2.jar')")
        Files.writeString(filesProj.resolve("build.gradle"), badFilesBuild, UTF_8)
        val filesOut = buildPass.apply(filesProj)
        assertTrue(
            filesOut.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_DEP && "files(" in it.reason },
            "Local files() dependency must refuse: ${filesOut.refusals}",
        )
        assertTrue(
            filesOut.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_REPO && "maven.mcmoddev.com" in it.reason },
            "Unmapped repo must STILL refuse when a 3rd-party dependency is present: ${filesOut.refusals}",
        )
        valPass.apply(filesProj)
        assertEquals(badFilesBuild, Files.readString(filesProj.resolve("build.gradle"), UTF_8))

        // 5. Negative (d): Populated `libs/*.jar` with `compile fileTree(dir: 'libs', include: ['*.jar'])` refuses fail-closed
        val popLibsProj = tmp.resolve("m9-populated-libs-refuse")
        Files.createDirectories(popLibsProj.resolve("libs"))
        Files.writeString(popLibsProj.resolve("build.gradle"), unusedRepoBuild, UTF_8)
        Files.write(popLibsProj.resolve("libs/dep-1.12.2.jar"), byteArrayOf(0x50, 0x4B, 0x05, 0x06))
        val popOut = buildPass.apply(popLibsProj)
        assertTrue(
            popOut.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_DEP && "fileTree(" in it.reason },
            "Populated libs/ fileTree must refuse fail-closed: ${popOut.refusals}",
        )
        valPass.apply(popLibsProj)
        assertEquals(unusedRepoBuild, Files.readString(popLibsProj.resolve("build.gradle"), UTF_8))

        // 6. Positive (b): Forward-materialized 1.12.2 SDK jar in `libs/` (exact SHA-256 match to sdkPair.source) is allowed and its fileTree stripped cleanly
        val sdkLibsProj = tmp.resolve("m9-sdk-materialized-libs-ok")
        Files.createDirectories(sdkLibsProj.resolve("libs"))
        Files.writeString(sdkLibsProj.resolve("build.gradle"), unusedRepoBuild, UTF_8)
        Files.copy(sdkPair.source, sdkLibsProj.resolve("libs/001-sdk-copy.jar"))
        assertEquals(0, buildPass.apply(sdkLibsProj).errorCount)
        assertEquals(0, resPass.apply(sdkLibsProj).errorCount)
        assertEquals(0, typedPass.apply(sdkLibsProj).errorCount)
        assertEquals(0, valPass.apply(sdkLibsProj).errorCount)
        assertFalse("fileTree(" in Files.readString(sdkLibsProj.resolve("build.gradle"), UTF_8))

        // 7. Positive (c): Redundant 1.12.2-only AT line for a field already public on 1.8.9 (Particle#prevPosX -> EntityFX) is stripped cleanly;
        //    identical-body colliding override (getName() + getCommandName() returning same literal) drops the redundant duplicate cleanly.
        val atDupProj = tmp.resolve("m9-at-and-dup-override-ok")
        val atDupPkg = atDupProj.resolve("src/main/java/com/example")
        val atDupMeta = atDupProj.resolve("src/main/resources/META-INF")
        Files.createDirectories(atDupPkg)
        Files.createDirectories(atDupMeta)
        Files.writeString(atDupProj.resolve("build.gradle"), unusedRepoBuild, UTF_8)
        Files.writeString(
            atDupMeta.resolve("particle_at.cfg"),
            "public net.minecraft.client.particle.Particle field_187123_c # prevPosX\n",
            UTF_8,
        )
        Files.writeString(
            atDupPkg.resolve("DupCmd.java"),
            """package com.example;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
public class DupCmd extends CommandBase {
    public String getCommandName() { return "demo"; }
    @Override public String getName() { return "demo"; }
    @Override public String getUsage(ICommandSender s) { return "/demo"; }
    @Override public void execute(MinecraftServer srv, ICommandSender s, String[] a) {}
}
""",
            UTF_8,
        )
        assertEquals(0, buildPass.apply(atDupProj).errorCount)
        assertEquals(0, resPass.apply(atDupProj).errorCount)
        assertEquals(0, typedPass.apply(atDupProj).errorCount)
        assertEquals(0, valPass.apply(atDupProj).errorCount)
        assertTrue("# modporter: redundant on Forge 1.8.9 (already public)" in Files.readString(atDupMeta.resolve("particle_at.cfg"), UTF_8))
        val dupOut = Files.readString(atDupPkg.resolve("DupCmd.java"), UTF_8)
        assertFalse("getName()" in dupOut, dupOut)
        assertTrue("getCommandName()" in dupOut, dupOut)

        // 8. Negative (e): Unmapped 1.12.2-only AT SRG for a non-public field refuses fail-closed with zero disk mutation
        val badAtProj = tmp.resolve("m9-bad-at-srg-refuse")
        val badAtMeta = badAtProj.resolve("src/main/resources/META-INF")
        Files.createDirectories(badAtMeta)
        Files.writeString(badAtProj.resolve("build.gradle"), unusedRepoBuild, UTF_8)
        val badAtText = "public net.minecraft.client.gui.GuiScreen field_999999_z # selectedButton\n"
        Files.writeString(badAtMeta.resolve("bad_at.cfg"), badAtText, UTF_8)
        buildPass.apply(badAtProj)
        val badAtRes = resPass.apply(badAtProj)
        assertTrue(
            badAtRes.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_AT_RELOCATE && "field_999999_z" in it.reason },
            "Non-1.8.9 AT SRG for non-public field must refuse fail-closed: ${badAtRes.refusals}",
        )
        valPass.apply(badAtProj)
        assertEquals(unusedRepoBuild, Files.readString(badAtProj.resolve("build.gradle"), UTF_8))
        assertEquals(badAtText, Files.readString(badAtMeta.resolve("bad_at.cfg"), UTF_8))
    }

    private fun assertLanguageNames(directory: Path, vararg expected: String) {
        val names = Files.list(directory).use { entries ->
            entries.filter { it.fileName.toString().endsWith(".lang") }
                .map { it.fileName.toString() }.sorted().toList()
        }
        assertEquals(expected.sorted(), names)
        for (name in expected) assertTrue(Files.isRegularFile(directory.resolve(name)))
    }

    @Test
    fun `language move publishes the exact spelling once without recoding bytes`(@TempDir root: Path) {
        val bytes = byteArrayOf(0, -1, 13, 10)
        val src = Files.write(root.resolve("en_us.lang"), bytes)
        val dst = root.resolve("en_US.lang")
        val staging = Forge1122BackportSdkContext.CrossPassStaging(root)
        staging.stageMove(src, dst)
        assertTrue(staging.exists(dst))
        assertFalse(staging.exists(src))
        assertFailsWith<IllegalArgumentException> { staging.stageMove(src, dst) }
        assertLanguageNames(root, "en_us.lang")
        assertEquals(0, staging.flushToDisk())
        assertLanguageNames(root, "en_US.lang")
        assertTrue(bytes.contentEquals(Files.readAllBytes(dst)))
    }

    @Test
    fun `a separate language destination with identical bytes blocks the entire resource pass`(@TempDir root: Path) {
        val resources = root.resolve("src/main/resources")
        val lang = Files.createDirectories(resources.resolve("assets/demo/lang"))
        val source = Files.writeString(lang.resolve("en_us.lang"), "key=value")
        val target = lang.resolve("en_US.lang")
        assumeTrue(Files.notExists(target), "Requires distinct case-sensitive entries")
        Files.copy(source, target)
        val pack = Files.writeString(resources.resolve("pack.mcmeta"), """{"pack":{"pack_format":3}}""")
        val sdk = Forge1122BackportSdkContext()
        val result = Forge1122ToForge189ResourcePass(sdk).apply(root)
        assertTrue(result.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_LANG_CASE })
        assertTrue(result.changes.isEmpty())
        assertFailsWith<IllegalStateException> { sdk.stagingFor(root).flushToDisk() }
        assertLanguageNames(lang, "en_us.lang", "en_US.lang")
        assertEquals("key=value", Files.readString(source))
        assertEquals("key=value", Files.readString(target))
        assertEquals("""{"pack":{"pack_format":3}}""", Files.readString(pack))
    }

    @Test
    fun `a newly occupied case destination cannot inherit a staged rename`(@TempDir root: Path) {
        val source = Files.writeString(root.resolve("en_us.lang"), "original")
        val target = root.resolve("en_US.lang")
        val staging = Forge1122BackportSdkContext.CrossPassStaging(root)
        staging.stageMove(source, target)
        val saved = if (Files.exists(target)) Files.move(source, root.resolve("saved")) else source
        Files.writeString(target, "foreign", java.nio.file.StandardOpenOption.CREATE_NEW)
        assertFailsWith<IllegalArgumentException> { staging.flushToDisk() }
        assertEquals("foreign", Files.readString(target))
        assertEquals("original", Files.readString(saved))
    }

    @Test
    fun `second language install failure restores the first spelling and contents`(@TempDir root: Path) {
        val first = Files.writeString(root.resolve("en_us.lang"), "first")
        val second = Files.writeString(root.resolve("zh_cn.lang"), "second")
        val staging = Forge1122BackportSdkContext.CrossPassStaging(root)
        staging.stageMove(first, root.resolve("en_US.lang"))
        staging.stageMove(second, root.resolve("zh_CN.lang"))
        assertFailsWith<java.io.IOException> {
            staging.flushToDisk { step, path ->
                if (step == Step.INSTALL && path.fileName.toString().equals("zh_CN.lang", ignoreCase = true)) {
                    assertLanguageNames(root, "en_US.lang", "zh_cn.lang")
                    throw java.io.IOException("second language install")
                }
            }
        }
        assertLanguageNames(root, "en_us.lang", "zh_cn.lang")
        assertEquals("first", Files.readString(first))
        assertEquals("second", Files.readString(second))
        assertEquals(2L, Files.list(root).use { it.count() })
    }

    @Test
    fun `Windows alias requires the single original spelling before a no-replace rename`(@TempDir root: Path) {
        val source = Files.writeString(root.resolve("en_us.lang"), "original")
        val target = root.resolve("en_US.lang")
        assumeTrue(source == target && Files.isRegularFile(target), "Requires a case-insensitive Windows directory")
        assertTrue(Forge1122LanguageFile.available(source, target))
        Forge1122LanguageFile.recase(source, target)
        assertLanguageNames(root, "en_US.lang")
        assertEquals("original", Files.readString(target))
        assertFalse(Forge1122LanguageFile.available(source, target))
        assertFailsWith<IllegalArgumentException> { Forge1122LanguageFile.recase(source, target) }
    }

    @Test
    fun `language publication faults never displace the original or retain earlier edits`(@TempDir tmp: Path) {
        for (phase in listOf(Step.INSTALL, Step.DELETE)) {
            val root = Files.createDirectory(tmp.resolve(phase.name))
            val edited = Files.writeString(root.resolve("pack.mcmeta"), "original")
            val src = Files.write(root.resolve("en_us.lang"), byteArrayOf(0, -1, 10))
            // Exercise the two-entry install/delete protocol even on case-insensitive hosts.
            val dst = Files.createDirectory(root.resolve("target")).resolve("en_US.lang")
            val staging = Forge1122BackportSdkContext.CrossPassStaging(root)
            assertEquals("original", staging.readUtf8(edited))
            staging.stageWrite(edited, "changed")
            staging.stageMove(src, dst)
            assertFailsWith<java.io.IOException> {
                staging.flushToDisk { step, path ->
                    if (step == phase && path == (if (phase == Step.INSTALL) dst else src)) {
                        assertEquals("changed", Files.readString(edited))
                        assertTrue(Files.isRegularFile(src))
                        if (step == Step.DELETE) assertEquals(-1L, Files.mismatch(src, dst))
                        throw java.io.IOException("injected move failure")
                    }
                }
            }
            assertEquals("original", Files.readString(edited))
            assertTrue(Files.readAllBytes(src).contentEquals(byteArrayOf(0, -1, 10)))
            assertFalse(Files.exists(dst))
            assertEquals(0L, Files.list(dst.parent).use { it.count() })
            assertEquals(3L, Files.list(root).use { it.count() })
        }
    }

    @Test
    fun `source links and a destination ancestor swapped during install are refused`(@TempDir tmp: Path) {
        val root = Files.createDirectory(tmp.resolve("project"))
        val outside = Files.createDirectory(tmp.resolve("outside"))
        val external = Files.writeString(outside.resolve("Example.java"), "class Example {}")
        val sources = Files.createDirectories(root.resolve("src/main/java"))
        val alias = Files.createSymbolicLink(sources.resolve("Example.java"), external)
        assertFailsWith<IllegalArgumentException> { Forge1122BackportJavaLayout.javaFiles(root) }
        Files.delete(alias)
        val linked = Files.createSymbolicLink(root.resolve("java"), outside)
        assertFailsWith<IllegalArgumentException> { Forge1122BackportJavaLayout.javaFiles(root) }
        Files.delete(linked)
        val staging = Forge1122BackportSdkContext.CrossPassStaging(root)
        val src = Files.writeString(root.resolve("en_us.lang"), "key=source")
        val target = Files.createDirectory(root.resolve("target"))
        val dst = target.resolve("en_US.lang")
        assertFailsWith<IllegalArgumentException> { staging.stageMove(src, outside.resolve("unowned.lang")) }
        staging.stageMove(src, dst)
        assertFailsWith<IllegalArgumentException> {
            staging.flushToDisk { step, path ->
                if (step == Step.INSTALL && path == dst) {
                    Files.move(target, root.resolve("saved"))
                    Files.createSymbolicLink(target, outside)
                }
            }
        }
        assertEquals("key=source", Files.readString(src))
        assertEquals("class Example {}", Files.readString(external))
        assertEquals(1L, Files.list(outside).use { it.count() })
    }

    @Test
    fun `malformed UTF8 is refused and a valid BOM round trips`(@TempDir tmp: Path) {
        val file = Files.write(tmp.resolve("Example.java"), byteArrayOf(0xc3.toByte(), 0x28))
        assertFailsWith<java.nio.charset.CharacterCodingException> { Forge1122BackportJavaLayout.readUtf8(file) }
        Files.writeString(file, "\uFEFFclass Example {}")
        val staging = Forge1122BackportSdkContext.CrossPassStaging(tmp)
        assertEquals("class Example {}", staging.readUtf8(file))
        staging.stageWrite(file, "class Updated {}")
        assertEquals(0, staging.flushToDisk())
        assertEquals("\uFEFFclass Updated {}", Files.readString(file))
    }

    @Test
    fun `only exact MDK assignments are removed within their declaring source sets`() {
        val pass = Forge1122ToForge189GradleBuildPass(Forge1122BackportSdkContext())
        val direct = "output.resourcesDir = java.outputDir"
        val merge = "it.output.resourcesDir = it.output.classesDirs.getFiles().iterator().next()"
        val script = """
            // $direct
            def message = '$merge'
            sourceSets.all { $merge; java.srcDir 'keep'; nested { $direct } }
            sourceSets { main { $direct; resources.srcDir 'keep' } }
            sourceSets.each { it.output.resourcesDir = custom(classesDirs) }
            someTask { $direct }
        """.trimIndent()
        val expected = script.replace("$merge; java.srcDir", "; java.srcDir")
            .replace("$direct; resources.srcDir", "; resources.srcDir")
        assertEquals(expected, pass.stripFg3SourceSetMergeBlocks(script))
        val shared = """
            sourceSets.each {
                def dir = layout.buildDirectory.file("sourcesSets/${'$'}it.name").get().asFile
                it.output.resourcesDir = dir
                it.java.outputDir = dir
                println dir
            }
        """.trimIndent()
        assertFailsWith<IllegalArgumentException> { pass.stripFg3SourceSetMergeBlocks(shared) }
    }
}
